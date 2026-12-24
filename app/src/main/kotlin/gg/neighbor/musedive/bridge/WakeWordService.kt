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
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.KeywordSpotter
import com.k2fsa.sherpa.onnx.KeywordSpotterConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import gg.neighbor.musedive.a11y.PilotAccessibilityService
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
    private var lastTrigger = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val prefs = getSharedPreferences("bridge", MODE_PRIVATE)
        if (intent?.action == ACTION_STOP) {
            prefs.edit().putBoolean("wake_enabled", false).apply()
            stopSelf(); return START_NOT_STICKY
        }
        if (!prefs.getBoolean("wake_enabled", false) || prefs.getBoolean("stopped", false)) {
            stopSelf(); return START_NOT_STICKY
        }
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
        if (!running) { running = true; worker = thread(name = "wake-kws") { listenLoop() } }
        return START_STICKY
    }

    private fun listenLoop() {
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
                modelingUnit = "bpe",
                bpeVocab = "$dir/bpe.model",
            ),
            keywordsFile = "$dir/keywords.txt",
            keywordsScore = 1.5f,
            keywordsThreshold = 0.25f,
        )
        val spotter = try {
            KeywordSpotter(assets, config)
        } catch (e: Exception) {
            getSharedPreferences("bridge", MODE_PRIVATE).edit()
                .putString("wake_status", "kws init failed: ${e.message}").apply()
            stopSelf(); return
        }
        val stream = spotter.createStream()
        val minBuf = AudioRecord.getMinBufferSize(
            16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val record = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION, 16000,
            AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
            maxOf(minBuf, 16000))
        if (record.state != AudioRecord.STATE_INITIALIZED) { stopSelf(); return }
        record.startRecording()
        val buffer = ShortArray(1600) // 0.1 s chunks
        val audio = getSystemService(AudioManager::class.java)
        try {
            while (running) {
                // Stay out of the way during calls.
                if (audio.mode != AudioManager.MODE_NORMAL) { Thread.sleep(1000); continue }
                val n = record.read(buffer, 0, buffer.size)
                if (n <= 0) continue
                val samples = FloatArray(n) { buffer[it] / 32768f }
                stream.acceptWaveform(samples, 16000)
                while (spotter.isReady(stream)) {
                    spotter.decode(stream)
                    val result = spotter.getResult(stream)
                    if (result.keyword.isNotEmpty()) {
                        spotter.reset(stream)
                        onWake()
                    }
                }
            }
        } finally {
            record.stop(); record.release()
            stream.release(); spotter.release()
        }
    }

    private fun onWake() {
        val now = System.currentTimeMillis()
        if (now - lastTrigger < 30000) return
        lastTrigger = now
        val assist = Intent(Intent.ACTION_ASSIST)
            .setPackage("com.facebook.aura")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val launcher = PilotAccessibilityService.current ?: this
        try { launcher.startActivity(assist) } catch (e: Exception) {
            packageManager.getLaunchIntentForPackage("com.facebook.aura")
                ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                ?.let { runCatching { launcher.startActivity(it) } }
        }
    }

    override fun onDestroy() {
        running = false
        worker?.join(2000)
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "wake-phrase"
        private const val NOTIF_ID = 4712
        const val ACTION_STOP = "gg.neighbor.musedive.WAKE_STOP"
    }
}
