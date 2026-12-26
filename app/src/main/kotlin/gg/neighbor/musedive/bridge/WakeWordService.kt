package gg.neighbor.musedive.bridge

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.File
import java.nio.FloatBuffer
import kotlin.concurrent.thread

/**
 * Hands-free wake phrase with a custom openWakeWord model trained for
 * «يا لانا» (assets/wake/ya_lana.onnx, trained by us on synthetic Arabic+
 * English voices). Pipeline, all on-device: melspectrogram.onnx ->
 * embedding_model.onnx (openWakeWord pretrained front-end, CC BY-NC-SA,
 * personal non-commercial use) -> ya_lana.onnx classifier, one score
 * every 80 ms. Audio never leaves the phone and is never recorded;
 * samples are fed to the models and discarded.
 */
class WakeWordService : Service() {
    @Volatile private var running = false
    private var worker: Thread? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        WakeDiag.stage(this, "service onStartCommand action=${intent?.action}")
        // startForeground first, always: a foreground service that stops
        // without calling it crashes the whole app (and the bridge with it).
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Wake phrase", NotificationManager.IMPORTANCE_LOW))
        val stop = PendingIntent.getService(
            this, 0, Intent(this, WakeWordService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE)
        val notification: Notification = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("بيسمع: «يا لانا»")
            .setContentText("قولها عشان تنده لانا. السمع على الموبايل بس، من غير نت.")
            .addAction(Notification.Action.Builder(null, "إيقاف السمع", stop).build())
            .setOngoing(true).build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else startForeground(NOTIF_ID, notification)
        // This :wake process never touches the "bridge" preferences: its cached copy goes stale,
        // and writing it back could undo the owner's Stop. Callers start the service only while
        // enabled and not stopped, and Stop uses stopService.
        if (intent?.action == ACTION_STOP) {
            sendBroadcast(Intent(this, BridgeReceiver::class.java).setAction(BridgeReceiver.WAKE_OFF))
            running = false
            stopSelf(); return START_NOT_STICKY
        }
        WakeDiag.stage(this, "permission check")
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            WakeDiag.stage(this, "FAILED: microphone permission not granted")
            fail("microphone permission not granted")
            return START_NOT_STICKY
        }
        if (!running) {
            WakeDiag.stage(this, "starting worker thread")
            running = true; worker = thread(name = "wake-oww") { listenLoop() }
        } else WakeDiag.stage(this, "already running")
        // Not sticky: a restart from the background gets no microphone on
        // Android 11+ and would show "listening" while hearing silence.
        return START_NOT_STICKY
    }

    /** Threshold from a plain file (prefs are per-process cached; Bridge writes the file). */
    private fun readThreshold(): Float =
        runCatching { File(filesDir, "wake-threshold.txt").readText().trim().toFloat() }
            .getOrDefault(DEFAULT_THRESHOLD).coerceIn(0.05f, 0.95f)

    private fun listenLoop() {
        WakeDiag.stage(this, "worker thread entered (openWakeWord)")
        var env: OrtEnvironment? = null
        var mel: OrtSession? = null
        var emb: OrtSession? = null
        var clf: OrtSession? = null
        var record: AudioRecord? = null
        try {
            WakeDiag.stage(this, "loading ONNX models from assets/wake")
            env = OrtEnvironment.getEnvironment()
            val opts = OrtSession.SessionOptions().apply {
                setIntraOpNumThreads(1); setInterOpNumThreads(1)
            }
            fun load(name: String): OrtSession =
                env.createSession(assets.open("wake/$name").readBytes(), opts)
            mel = load("melspectrogram.onnx")
            emb = load("embedding_model.onnx")
            clf = load("ya_lana.onnx")
            var threshold = readThreshold()
            WakeDiag.stage(this, "models loaded OK, threshold=$threshold")

            val minBuf = AudioRecord.getMinBufferSize(
                16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            record = AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION, 16000,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                maxOf(minBuf, 16000))
            WakeDiag.stage(this, "AudioRecord state=${record.state} minBuf=$minBuf")
            if (record.state != AudioRecord.STATE_INITIALIZED) {
                WakeDiag.stage(this, "FAILED: AudioRecord not initialized")
                fail("microphone unavailable (permission?)"); return
            }
            val audio = getSystemService(AudioManager::class.java)
            val chunk = ShortArray(CHUNK) // 80 ms
            // Raw tail for mel context: each chunk, mel runs on the last
            // 1920 samples (640 context + 1280 new) and yields 8 new frames,
            // exactly matching full-clip mel frames (verified offline).
            val rawTail = FloatArray(1920)
            // Mel frame ring (76 frames x 32) and embedding ring (16 x 96).
            val melRing = ArrayDeque<FloatArray>()
            val embRing = ArrayDeque<FloatArray>()
            var listening = false
            var yielding = false
            var yieldedAt = 0L
            var cooldownUntil = 0L
            var pauseReason = ""
            var museForeground = false
            var lastForegroundCheck = 0L
            var lastThresholdCheck = 0L
            var firstReadDone = false
            var firstScoreDone = false
            var lastHeartbeat = 0L
            var iteration = 0L
            var scoreCount = 0L
            var consecutiveHits = 0 // require 2 hits in a row (or one >=0.95): single-window spikes are usually noise
            var maxScore = 0f
            var restarts = 0

            fun resetBuffers() {
                rawTail.fill(0f); melRing.clear(); embRing.clear()
            }

            while (running) {
                val now = SystemClock.elapsedRealtime()
                if (yielding) {
                    val waited = now - yieldedAt
                    if (now >= cooldownUntil && audio.activeRecordingConfigurations.isEmpty() &&
                        (!audio.isMusicActive || waited >= 60_000)
                    ) yielding = false
                }
                if (now - lastForegroundCheck >= 250) {
                    lastForegroundCheck = now
                    museForeground = WakeForeground.museInForeground(this)
                }
                if (now - lastThresholdCheck >= 5000) {
                    lastThresholdCheck = now
                    val t = readThreshold()
                    if (t != threshold) { threshold = t; WakeDiag.stage(this, "threshold=$threshold") }
                }
                val otherRecording = Build.VERSION.SDK_INT >= 28 &&
                    audio.activeRecordingConfigurations.any {
                        it.clientAudioSessionId != record!!.audioSessionId
                    }
                val reasons = buildList {
                    if (yielding) add("cooldown-after-trigger")
                    if (audio.mode != AudioManager.MODE_NORMAL) add("call")
                    // Talking to Muse itself: saying the name while dictating
                    // must not reopen Muse and kill the recording (test22).
                    if (museForeground) add("muse-foreground")
                    if (otherRecording) add("other-app-recording")
                }
                // Release the microphone while paused, not just ignore it.
                if (reasons.isNotEmpty()) {
                    val reason = reasons.joinToString("+")
                    if (listening) {
                        record!!.stop(); listening = false
                        resetBuffers() // audio heard before the pause must not trigger after it
                    }
                    if (reason != pauseReason) {
                        pauseReason = reason
                        WakeDiag.stage(this, "paused: $reason")
                    }
                    Thread.sleep(250); continue
                }
                if (pauseReason.isNotEmpty()) {
                    WakeDiag.stage(this, "resumed (was: $pauseReason)")
                    pauseReason = ""
                }
                if (!listening) {
                    record!!.startRecording()
                    if (record!!.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                        Thread.sleep(1000); continue
                    }
                    listening = true
                    WakeDiag.stage(this, "recording started; entering score loop")
                }
                iteration++
                try {
                    // Fill one exact 80 ms chunk.
                    var filled = 0
                    while (filled < CHUNK && running) {
                        val n = record!!.read(chunk, filled, CHUNK - filled)
                        if (n < 0) { fail("microphone read error $n"); return }
                        if (n == 0) { Thread.sleep(20); continue }
                        filled += n
                    }
                    if (!firstReadDone) { firstReadDone = true; WakeDiag.stage(this, "first read n=$CHUNK") }
                    // Shift raw tail, append chunk scaled to int16 range (mel model input).
                    System.arraycopy(rawTail, CHUNK, rawTail, 0, rawTail.size - CHUNK)
                    for (i in 0 until CHUNK) rawTail[rawTail.size - CHUNK + i] = chunk[i].toFloat()

                    val score = scoreChunk(env!!, mel!!, emb!!, clf!!, rawTail, melRing, embRing)
                    if (score != null) {
                        scoreCount++
                        if (score > maxScore) maxScore = score
                        if (!firstScoreDone) {
                            firstScoreDone = true
                            WakeDiag.stage(this, "first score=$score threshold=$threshold")
                        }
                        consecutiveHits = if (score >= threshold) consecutiveHits + 1 else 0
                        if (consecutiveHits >= 2 || score >= 0.95f) {
                            consecutiveHits = 0
                            WakeDiag.stage(this, "KEYWORD detected: ya_lana score=$score threshold=$threshold")
                            resetBuffers()
                            yielding = true
                            yieldedAt = SystemClock.elapsedRealtime()
                            cooldownUntil = yieldedAt + COOLDOWN_MS
                            WakeDiag.stage(this, "cooldown ${COOLDOWN_MS}ms after trigger")
                            onWake()
                            continue
                        }
                    }
                    val nowMs = SystemClock.elapsedRealtime()
                    if (nowMs - lastHeartbeat >= 3000) {
                        lastHeartbeat = nowMs
                        WakeDiag.stage(this, "heartbeat: iter=$iteration scores=$scoreCount " +
                            "maxScore=${"%.3f".format(maxScore)} threshold=$threshold " +
                            "recordingState=${record!!.recordingState}")
                        maxScore = 0f
                    }
                } catch (e: Throwable) {
                    WakeDiag.stage(this, "FAILED iter $iteration: ${e.javaClass.name}: ${e.message} (restarts=$restarts)")
                    if (restarts >= 1) { fail("wake loop failed: ${e.javaClass.simpleName}: ${e.message}"); break }
                    restarts++
                    resetBuffers()
                    WakeDiag.stage(this, "buffers reset after failure")
                }
            }
        } catch (e: Throwable) {
            WakeDiag.stage(this, "FAILED loop: ${e.javaClass.name}: ${e.message}")
            fail("wake failed: ${e.javaClass.simpleName}: ${e.message}")
        } finally {
            running = false
            runCatching { record?.stop() }
            record?.release()
            runCatching { clf?.close() }; runCatching { emb?.close() }; runCatching { mel?.close() }
        }
    }

    /** One 80 ms step; returns classifier score once 16 embeddings are buffered, else null. */
    private fun scoreChunk(
        env: OrtEnvironment, mel: OrtSession, emb: OrtSession, clf: OrtSession,
        rawTail: FloatArray, melRing: ArrayDeque<FloatArray>, embRing: ArrayDeque<FloatArray>,
    ): Float? {
        // Mel: [1,1920] -> [1,1,9,32]; last 8 frames are the new ones.
        OnnxTensor.createTensor(env, FloatBuffer.wrap(rawTail), longArrayOf(1, rawTail.size.toLong())).use { input ->
            mel.run(mapOf("input" to input)).use { result ->
                @Suppress("UNCHECKED_CAST")
                val out = result[0].value as Array<Array<Array<FloatArray>>>
                val frames = out[0][0] // [9][32]
                for (f in frames.size - 8 until frames.size) {
                    // openWakeWord normalisation: mel/10 + 2
                    melRing.addLast(FloatArray(32) { frames[f][it] / 10f + 2f })
                    if (melRing.size > 76) melRing.removeFirst()
                }
            }
        }
        if (melRing.size < 76) return null
        // Embedding: [1,76,32,1] -> [1,1,1,96]
        val embInput = FloatArray(76 * 32)
        melRing.forEachIndexed { i, frame -> System.arraycopy(frame, 0, embInput, i * 32, 32) }
        OnnxTensor.createTensor(env, FloatBuffer.wrap(embInput), longArrayOf(1, 76, 32, 1)).use { input ->
            emb.run(mapOf("input_1" to input)).use { result ->
                @Suppress("UNCHECKED_CAST")
                val out = result[0].value as Array<Array<Array<FloatArray>>>
                embRing.addLast(out[0][0][0].copyOf())
                if (embRing.size > 16) embRing.removeFirst()
            }
        }
        if (embRing.size < 16) return null
        // Classifier: [1,16,96] -> [1,1]
        val clfInput = FloatArray(16 * 96)
        embRing.forEachIndexed { i, e -> System.arraycopy(e, 0, clfInput, i * 96, 96) }
        OnnxTensor.createTensor(env, FloatBuffer.wrap(clfInput), longArrayOf(1, 16, 96)).use { input ->
            clf.run(mapOf("input" to input)).use { result ->
                @Suppress("UNCHECKED_CAST")
                val out = result[0].value as Array<FloatArray>
                return out[0][0]
            }
        }
    }

    /** Visible failure: persist status, update the ongoing notification, stop cleanly. */
    private fun fail(reason: String) {
        WakeDiag.stage(this, "fail(): $reason")
        running = false
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIF_ID, Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("السمع وقف: خطأ")
            .setContentText(reason)
            .setOngoing(false).build())
        stopForeground(STOP_FOREGROUND_DETACH)
        stopSelf()
    }

    private fun onWake() {
        // This service runs in the isolated :wake process, where the accessibility
        // service instance does not exist. Hand the trigger to the main process,
        // which launches Muse from the accessibility service.
        sendBroadcast(Intent(this, BridgeReceiver::class.java).setAction(BridgeReceiver.WAKE))
    }

    override fun onDestroy() {
        WakeDiag.stage(this, "service onDestroy")
        running = false
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "wake-phrase"
        private const val NOTIF_ID = 4712
        private const val COOLDOWN_MS = 20_000L
        private const val CHUNK = 1280 // 80 ms at 16 kHz
        const val DEFAULT_THRESHOLD = 0.5f
        const val ACTION_STOP = "gg.neighbor.musedive.WAKE_STOP"
    }
}
