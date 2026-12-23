package gg.neighbor.musedive.bridge

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.widget.*
import androidx.core.content.ContextCompat
import gg.neighbor.musedive.a11y.PilotAccessibilityService

class BridgeActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = getSharedPreferences("bridge", Context.MODE_PRIVATE)
        val url = EditText(this).apply { hint = "Worker URL (https://...)"; setText(prefs.getString("url", "")) }
        val key = EditText(this).apply {
            hint = "PHONE_KEY"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setText(prefs.getString("key", ""))
        }
        val state = TextView(this)
        fun show(stopped: Boolean = prefs.getBoolean("stopped", false)) {
            state.text = "Status: " + prefs.getString("status", "not configured") +
                if (stopped) "\nمتوقف: Muse مش هيقدر يتحكم. اضغط استئناف" else ""
        }
        val save = Button(this).apply {
            text = "Save and connect"
            setOnClickListener {
                prefs.edit().putString("url", url.text.toString()).putString("key", key.text.toString()).commit()
                val service = PilotAccessibilityService.current
                if (service == null) state.text = "Saved. Turn on MuseDive accessibility." else service.bridge?.start()
            }
        }
        val refresh = Button(this).apply { text = "Refresh status"; setOnClickListener { show() } }
        // Same switch as the notification, for when notifications are off or dismissed.
        fun control(label: String, action: String) = Button(this).apply {
            text = label
            setOnClickListener {
                sendBroadcast(Intent(this@BridgeActivity, BridgeReceiver::class.java).setAction(action))
                show(stopped = action == BridgeReceiver.STOP) // the broadcast is handled later
            }
        }
        val halt = control("إيقاف", BridgeReceiver.STOP)
        // Wake phrase: owner types the exact words to listen for.
        val wakePhrase = EditText(this).apply {
            hint = "كلمة النداء (مثال: يا لانا)"
            setText(prefs.getString("wake_phrase", "يا لانا"))
        }
        val wakeOn = Button(this).apply {
            text = "تشغيل السمع لكلمة النداء"
            setOnClickListener {
                prefs.edit().putString("wake_phrase", wakePhrase.text.toString().trim()).putBoolean("wake_enabled", true).commit()
                ContextCompat.startForegroundService(
                    this@BridgeActivity, Intent(this@BridgeActivity, WakeWordService::class.java))
                state.text = "بيسمع دلوقتي: «" + wakePhrase.text.toString().trim() + "»"
            }
        }
        val wakeOff = Button(this).apply {
            text = "إيقاف السمع"
            setOnClickListener {
                prefs.edit().putBoolean("wake_enabled", false).commit()
                stopService(Intent(this@BridgeActivity, WakeWordService::class.java))
                state.text = "السمع وقف."
            }
        }
        val resume = control("استئناف", BridgeReceiver.RESUME)
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 160, 48, 48)
            listOf(url, key, save, refresh, halt, resume, wakePhrase, wakeOn, wakeOff, state).forEach { addView(it) }
        })
        show()
    }
}
