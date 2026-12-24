package gg.neighbor.musedive.bridge

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import gg.neighbor.musedive.a11y.PilotAccessibilityService

class BridgeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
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
    }
}
