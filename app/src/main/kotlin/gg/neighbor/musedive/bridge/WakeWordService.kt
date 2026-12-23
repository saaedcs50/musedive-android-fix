package gg.neighbor.musedive.bridge

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import gg.neighbor.musedive.a11y.PilotAccessibilityService
import gg.neighbor.musedive.core.wake.PhraseMatcher

/**
 * Hands-free wake phrase: listens on-device (offline recognizer preferred)
 * for the exact phrase the owner typed in Bridge settings, then opens the
 * default assistant (Muse). Nothing is recorded or sent anywhere; partial
 * results are matched locally and discarded.
 */
class WakeWordService : Service(), RecognitionListener {
    private var recognizer: SpeechRecognizer? = null
    private val handler = Handler(Looper.getMainLooper())
    private var listening = false
    private var lastTrigger = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            getSharedPreferences("bridge", MODE_PRIVATE).edit().putBoolean("wake_enabled", false).apply()
            stopSelf(); return START_NOT_STICKY
        }
        val prefs = getSharedPreferences("bridge", MODE_PRIVATE)
        if (!prefs.getBoolean("wake_enabled", false) || prefs.getBoolean("stopped", false)) {
            stopSelf(); return START_NOT_STICKY
        }
        val phrase = phrase(this)
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Wake phrase", NotificationManager.IMPORTANCE_LOW))
        val stop = PendingIntent.getService(
            this, 0, Intent(this, WakeWordService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val notification: Notification = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("بيسمع: «$phrase»")
            .setContentText("قولها عشان تنده لانا. الصوت بيتحلل على الموبايل بس.")
            .addAction(Notification.Action.Builder(null, "إيقاف السمع", stop).build())
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else startForeground(NOTIF_ID, notification)
        startListening()
        return START_STICKY
    }

    private fun startListening() {
        if (listening) return
        // Stay out of the way during calls / recordings.
        val audio = getSystemService(AudioManager::class.java)
        if (audio.mode != AudioManager.MODE_NORMAL) { handler.postDelayed({ startListening() }, 3000); return }
        // Privacy rule: audio must not leave the phone. On-device only, no fallback.
        if (Build.VERSION.SDK_INT < 31 || !SpeechRecognizer.isOnDeviceRecognitionAvailable(this)) {
            getSharedPreferences("bridge", MODE_PRIVATE).edit()
                .putString("wake_status", "on-device recognition unavailable").apply()
            stopSelf(); return
        }
        if (recognizer == null) {
            recognizer = SpeechRecognizer.createOnDeviceSpeechRecognizer(this)
                .also { it.setRecognitionListener(this) }
        }
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ar-EG")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
        }
        listening = true
        recognizer?.startListening(intent)
    }

    private fun restart(delayMs: Long = 400) {
        listening = false
        handler.postDelayed({ startListening() }, delayMs)
    }

    private fun check(results: Bundle?) {
        val texts = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION) ?: return
        if (texts.any { PhraseMatcher.matches(it, phrase(this)) }) {
            val now = System.currentTimeMillis()
            if (now - lastTrigger < 30000) return
            lastTrigger = now
            listening = false
            recognizer?.cancel()
            handler.postDelayed({ startListening() }, 30000)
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
    }

    override fun onPartialResults(partialResults: Bundle?) = check(partialResults)
    override fun onResults(results: Bundle?) { check(results); restart() }
    override fun onError(error: Int) = restart(if (error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY) 1500 else 600)
    override fun onReadyForSpeech(params: Bundle?) {}
    override fun onBeginningOfSpeech() {}
    override fun onRmsChanged(rmsdB: Float) {}
    override fun onBufferReceived(buffer: ByteArray?) {}
    override fun onEndOfSpeech() {}
    override fun onEvent(eventType: Int, params: Bundle?) {}

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        recognizer?.destroy(); recognizer = null
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "wake-phrase"
        private const val NOTIF_ID = 4712
        const val ACTION_STOP = "gg.neighbor.musedive.WAKE_STOP"
        fun phrase(context: Context): String =
            context.getSharedPreferences("bridge", Context.MODE_PRIVATE)
                .getString("wake_phrase", "يا لانا") ?: "يا لانا"
        fun normalize(text: String): String = text.lowercase()
            .replace(Regex("[ًٌٍَُِّْٰ]"), "")
            .replace('إ', 'ا').replace('أ', 'ا').replace('آ', 'ا')
            .replace('ى', 'ي').replace('ة', 'ه')
            .replace(Regex("[^\\p{L}\\p{N} ]"), " ")
            .replace(Regex("\\s+"), " ").trim()
    }
}
