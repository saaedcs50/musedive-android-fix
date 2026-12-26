package gg.neighbor.musedive.bridge

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import gg.neighbor.musedive.a11y.PilotAccessibilityService

class BridgeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == WAKE_OFF) {
            context.getSharedPreferences("bridge", Context.MODE_PRIVATE).edit()
                .putBoolean("wake_enabled", false).commit()
            context.stopService(Intent(context, WakeWordService::class.java))
            WakeDiag.stage(context, "WAKE_OFF received")
            return
        }
        if (intent.action == WAKE) {
            // Wake phrase heard in the isolated :wake process; launch Muse here,
            // from the accessibility service when it is running. The owner's
            // wake_action setting decides what opens: the app, the assistant
            // ready for voice input (default), or a voice call. ACTION_ASSIST
            // is the public route to the default assistant's surface; there is
            // no public intent that starts Muse listening or in a call, so
            // voice/call then tap the matching Muse button via accessibility
            // (best effort, logged in WakeDiag).
            val launcher: Context = PilotAccessibilityService.current ?: context
            val action = context.getSharedPreferences("bridge", Context.MODE_PRIVATE)
                .getString("wake_action", "voice") ?: "voice"
            WakeDiag.stage(context, "wake action=$action")
            fun openApp() {
                context.packageManager.getLaunchIntentForPackage(WakeForeground.MUSE_PACKAGE)
                    ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    ?.let { runCatching { launcher.startActivity(it) } }
            }
            if (action == "app") { openApp(); return }
            val assist = Intent(Intent.ACTION_ASSIST)
                .setPackage(WakeForeground.MUSE_PACKAGE)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            try { launcher.startActivity(assist) } catch (e: Exception) {
                WakeDiag.stage(context, "ACTION_ASSIST failed: ${e.javaClass.simpleName}; opening app")
                openApp()
            }
            val labels = if (action == "call") CALL_LABELS else VOICE_LABELS
            val handler = android.os.Handler(android.os.Looper.getMainLooper())
            val delays = listOf(700L, 1400L, 2200L, 3200L)
            delays.forEachIndexed { index, delay ->
                handler.postDelayed({
                    val service = PilotAccessibilityService.current
                    val tapped = service?.let { runCatching { it.tapMuseButton(labels) }.getOrNull() }
                    if (tapped != null) {
                        WakeDiag.stage(context, "wake $action: tapped '$tapped'")
                        handler.removeCallbacksAndMessages(null)
                    } else if (index == delays.lastIndex) {
                        WakeDiag.stage(context, "wake $action: no button found; assistant left open")
                    }
                }, delay)
            }
            return
        }
        val stopped = when (intent.action) {
            STOP -> true
            RESUME -> false
            else -> return
        }
        val bridge = PilotAccessibilityService.current?.bridge
        if (bridge != null) {
            bridge.setStopped(stopped)
        } else {
            context.getSharedPreferences("bridge", Context.MODE_PRIVATE).edit().putBoolean("stopped", stopped).commit()
            if (stopped) {
                // Stop must silence the microphone even when the bridge is not running.
                context.getSharedPreferences("bridge", Context.MODE_PRIVATE).edit().putBoolean("wake_enabled", false).commit()
                context.stopService(Intent(context, WakeWordService::class.java))
            }
        }
    }

    companion object {
        const val STOP = "gg.neighbor.musedive.bridge.STOP"
        const val RESUME = "gg.neighbor.musedive.bridge.RESUME"
        const val WAKE = "gg.neighbor.musedive.bridge.WAKE"
        const val WAKE_OFF = "gg.neighbor.musedive.bridge.WAKE_OFF"

        // Muse UI labels, English and Arabic, most specific first.
        private val VOICE_LABELS = listOf(
            "Voice input", "Voice message", "إدخال صوتي", "رسالة صوتية",
            "Talk", "تحدث", "Microphone", "ميكروفون",
        )
        private val CALL_LABELS = listOf(
            "Start voice call", "Voice call", "مكالمة صوتية", "اتصال صوتي", "Call",
        )
    }
}
