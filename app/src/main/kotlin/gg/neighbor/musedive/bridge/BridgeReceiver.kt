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
            // from the accessibility service when it is running.
            val launcher: Context = PilotAccessibilityService.current ?: context
            val assist = Intent(Intent.ACTION_ASSIST)
                .setPackage("com.facebook.aura")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            try { launcher.startActivity(assist) } catch (e: Exception) {
                context.packageManager.getLaunchIntentForPackage("com.facebook.aura")
                    ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    ?.let { runCatching { launcher.startActivity(it) } }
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
    }
}
