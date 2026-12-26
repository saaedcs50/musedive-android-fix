package gg.neighbor.musedive.bridge

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.KeywordSpotter
import com.k2fsa.sherpa.onnx.KeywordSpotterConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import kotlin.concurrent.thread

/**
 * Hands-free wake phrase with sherpa-onnx keyword spotting: a ~5 MB model
 * listens on-device for "YA LANA" / "HEY LANA" (assets/kws/keywords.txt).
 * Audio never leaves the phone and is never recorded; samples are fed to
 * the spotter and discarded. On trigger, Muse's assistant surface opens.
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
            running = true; worker = thread(name = "wake-kws") { listenLoop() }
        } else WakeDiag.stage(this, "already running")
        // Not sticky: a restart from the background gets no microphone on
        // Android 11+ and would show "listening" while hearing silence.
        return START_NOT_STICKY
    }

    private fun listenLoop() {
        WakeDiag.stage(this, "worker thread entered")
        val dir = "kws"
        val config = KeywordSpotterConfig(
            featConfig = FeatureConfig(sampleRate = 16000, featureDim = 80),
            modelConfig = OnlineModelConfig(
                transducer = OnlineTransducerModelConfig(
                    encoder = "$dir/encoder-epoch-12-avg-2-chunk-16-left-64.int8.onnx",
                    decoder = "$dir/decoder-epoch-12-avg-2-chunk-16-left-64.onnx",
                    joiner = "$dir/joiner-epoch-12-avg-2-chunk-16-left-64.int8.onnx",
                ),
                tokens = "$dir/tokens.txt",
                numThreads = 1,
                provider = "cpu",
                // The library's own getKwsModelConfig() sets modelType=
                // "zipformer2" for this gigaspeech KWS model and leaves
                // modelingUnit empty. We omitted modelType: init succeeded
                // but the loop died in the first decode cycle on device
                // (test19 log: one heartbeat, then silence, no onDestroy).
                modelType = "zipformer2",
                modelingUnit = "",
                // NOT bpe.model: native bpeVocab expects the two-column text
                // vocab (token + log prob) and is only used for hotwords.
                // Feeding it the binary SentencePiece model crashed init.
                // keywords.txt is already BPE-tokenized, so leave it empty.
                bpeVocab = "",
            ),
            keywordsFile = "$dir/keywords.txt",
            keywordsScore = 1.5f,
            keywordsThreshold = 0.25f,
        )
        WakeDiag.stage(this, "creating KeywordSpotter (native lib load + model init): " +
            "encoder=${config.modelConfig.transducer.encoder} tokens=${config.modelConfig.tokens} " +
            "bpe=${config.modelConfig.bpeVocab} modelType=${config.modelConfig.modelType} " +
            "keywords=${config.keywordsFile} " +
            "score=${config.keywordsScore} threshold=${config.keywordsThreshold}")
        val spotter = try {
            KeywordSpotter(assets, config)
        } catch (e: Throwable) {
            // Native init failures (UnsatisfiedLinkError etc.) must not kill the app:
            // stay foreground with a visible error instead of dying silently.
            WakeDiag.stage(this, "FAILED KeywordSpotter: ${e.javaClass.name}: ${e.message}")
            fail("kws init failed: ${e.javaClass.simpleName}: ${e.message}")
            return
        }
        WakeDiag.stage(this, "KeywordSpotter created OK")
        var stream: com.k2fsa.sherpa.onnx.OnlineStream? = null
        var record: AudioRecord? = null
        try {
        WakeDiag.stage(this, "creating stream")
        stream = spotter.createStream()
        WakeDiag.stage(this, "stream created; AudioRecord init")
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
        val buffer = ShortArray(1600) // 0.1 s chunks
        val audio = getSystemService(AudioManager::class.java)
        var listening = false
        var yielding = false // after a trigger, while Muse has its conversation
        var yieldedAt = 0L
        var cooldownUntil = 0L // no re-trigger before this, whatever else happens
        var pauseReason = "" // last logged pause reason; log transitions only
        var museForeground = false
        var lastForegroundCheck = 0L
        var firstReadDone = false
        var firstDecodeDone = false
        var lastHeartbeat = 0L
        var iteration = 0L
        var decodeCount = 0L
        var restarts = 0
            while (running) {
                val now = SystemClock.elapsedRealtime()
                if (yielding) {
                    // Cooldown after a trigger: never re-trigger immediately.
                    // Our recording is stopped, so any active one is someone else's. Muse's spoken
                    // answer is playback, so wait for that too, but not forever (music).
                    val waited = now - yieldedAt
                    if (now >= cooldownUntil && audio.activeRecordingConfigurations.isEmpty() &&
                        (!audio.isMusicActive || waited >= 60_000)
                    ) yielding = false
                }
                // Foreground package from the accessibility service (file, throttled read).
                if (now - lastForegroundCheck >= 250) {
                    lastForegroundCheck = now
                    museForeground = WakeForeground.museInForeground(this)
                }
                // Someone else recording (dictation, voice note, another assistant):
                // our own configuration carries our AudioRecord session id
                // (getClientUid is a system API, so session id is the public route).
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
                        // Fresh stream: audio heard before the pause must not trigger after it.
                        stream!!.release(); stream = null
                        stream = spotter.createStream()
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
                    WakeDiag.stage(this, "recording started; entering read/decode loop")
                }
                iteration++
                val trace = iteration <= 10
                try {
                val n = record!!.read(buffer, 0, buffer.size)
                if (!firstReadDone) { firstReadDone = true; WakeDiag.stage(this, "first read n=$n") }
                // A dead microphone returns errors immediately: spinning on it drains the battery.
                if (n < 0) { fail("microphone read error $n"); break }
                if (n == 0) { Thread.sleep(100); continue }
                val samples = FloatArray(n) { buffer[it] / 32768f }
                if (trace) WakeDiag.stage(this, "iter $iteration: before acceptWaveform n=$n")
                stream!!.acceptWaveform(samples, 16000)
                if (trace) WakeDiag.stage(this, "iter $iteration: after acceptWaveform")
                val nowMs = SystemClock.elapsedRealtime()
                if (nowMs - lastHeartbeat >= 3000) {
                    lastHeartbeat = nowMs
                    WakeDiag.stage(this, "heartbeat: iter=$iteration decodes=$decodeCount " +
                        "lastRead=$n recordingState=${record!!.recordingState}")
                }
                var guard = 0
                while (true) {
                    val ready = spotter.isReady(stream!!)
                    if (trace) WakeDiag.stage(this, "iter $iteration: isReady=$ready")
                    if (!ready) break
                    if (++guard > 100) {
                        // isReady stuck true: never spin silently forever.
                        WakeDiag.stage(this, "FAILED: isReady stuck true at iter $iteration")
                        fail("kws decode stuck (isReady never false)"); return
                    }
                    if (trace) WakeDiag.stage(this, "iter $iteration: before decode #$guard")
                    spotter.decode(stream!!)
                    decodeCount++
                    if (!firstDecodeDone) { firstDecodeDone = true; WakeDiag.stage(this, "first decode OK") }
                    val kw = spotter.getResult(stream!!).keyword
                    if (trace) WakeDiag.stage(this, "iter $iteration: after decode, keyword='$kw'")
                    if (kw.isNotEmpty()) {
                        WakeDiag.stage(this, "KEYWORD detected: $kw")
                        spotter.reset(stream!!)
                        yielding = true
                        yieldedAt = SystemClock.elapsedRealtime()
                        cooldownUntil = yieldedAt + COOLDOWN_MS
                        WakeDiag.stage(this, "cooldown ${COOLDOWN_MS}ms after trigger")
                        onWake()
                        break
                    }
                }
                } catch (e: Throwable) {
                    // One stream restart, then a visible failure — never silent death.
                    WakeDiag.stage(this, "FAILED iter $iteration: ${e.javaClass.name}: ${e.message} (restarts=$restarts)")
                    if (restarts >= 1) { fail("kws loop failed: ${e.javaClass.simpleName}: ${e.message}"); break }
                    restarts++
                    runCatching { stream?.release() }
                    stream = spotter.createStream()
                    WakeDiag.stage(this, "stream restarted after failure")
                }
            }
        } catch (e: Throwable) {
            WakeDiag.stage(this, "FAILED loop: ${e.javaClass.name}: ${e.message}")
            fail("kws failed: ${e.javaClass.simpleName}: ${e.message}")
        } finally {
            running = false
            runCatching { record?.stop() }
            record?.release()
            stream?.release(); spotter.release()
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
        const val ACTION_STOP = "gg.neighbor.musedive.WAKE_STOP"
    }
}
