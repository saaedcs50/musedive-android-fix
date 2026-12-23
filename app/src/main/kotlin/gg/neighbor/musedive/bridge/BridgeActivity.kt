package gg.neighbor.musedive.bridge

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.widget.*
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
        fun show() { state.text = "Status: " + prefs.getString("status", "not configured") }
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
                state.text = label
            }
        }
        fun slider(label: String, key: String, min: Int, max: Int, def: Int): LinearLayout {
            val title = TextView(this).apply { text = "$label: " + prefs.getInt(key, def) }
            val bar = SeekBar(this).apply {
                this.max = max - min; progress = prefs.getInt(key, def) - min
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(sb: SeekBar?, v: Int, fromUser: Boolean) {
                        title.text = "$label: " + (v + min)
                        prefs.edit().putInt(key, v + min).apply()
                    }
                    override fun onStartTrackingTouch(sb: SeekBar?) {}
                    override fun onStopTrackingTouch(sb: SeekBar?) {
                        PilotAccessibilityService.current?.let { it.bridge?.start() }
                    }
                })
            }
            return LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; addView(title); addView(bar) }
        }
        val sizeSlider = slider("حجم الزرار", "fab_size", 40, 84, 54)
        val opacitySlider = slider("شفافية الزرار", "fab_opacity", 35, 100, 96)
        val halt = control("إيقاف", BridgeReceiver.STOP)
        val resume = control("استئناف", BridgeReceiver.RESUME)
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 160, 48, 48)
            listOf(url, key, save, refresh, sizeSlider, opacitySlider, halt, resume, state).forEach { addView(it) }
        })
        show()
    }
}
