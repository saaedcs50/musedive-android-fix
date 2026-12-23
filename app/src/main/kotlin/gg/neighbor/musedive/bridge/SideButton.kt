package gg.neighbor.musedive.bridge

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.animation.OvershootInterpolator
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import kotlin.math.abs

/**
 * Edge side button with avatar, expanding in place over the current app.
 * No blur, no dim: the app behind stays sharp and interactive.
 * States: idle, dimmed, menu, composer, voice, call ringing, call minimized, call controls.
 */
class SideButton(private val service: AccessibilityService) {
    private val wm = service.getSystemService(WindowManager::class.java)
    private val prefs = service.getSharedPreferences("bridge", Context.MODE_PRIVATE)
    private val d = service.resources.displayMetrics.density
    private val handler = Handler(Looper.getMainLooper())
    private fun dp(v: Int) = (v * d).toInt()

    private val sizeDp get() = prefs.getInt("fab_size", 54)
    private val opacity get() = prefs.getInt("fab_opacity", 96) / 100f

    private enum class State { IDLE, DIMMED, MENU, COMPOSER, VOICE, CALL_RINGING, CALL_MIN, CALL_CONTROLS }
    private var state = State.IDLE
    private var callStartMs = 0L
    private var muted = false
    private var root: FrameLayout? = null
    private var tab: View? = null
    private var badge: TextView? = null
    private var panel: LinearLayout? = null
    private val params = WindowManager.LayoutParams(
        WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.RIGHT
        x = 0
        y = prefs.getInt("fab_y", dp(240))
        title = "Lana side button"
    }

    private val dimRunnable = Runnable { if (state == State.IDLE) setState(State.DIMMED) }
    private val tickRunnable = object : Runnable {
        override fun run() {
            if (state == State.CALL_MIN || state == State.CALL_CONTROLS) {
                badge?.text = if (muted) "🔇" else elapsed()
                handler.postDelayed(this, 1000)
            }
        }
    }

    private fun elapsed(): String {
        val s = (System.currentTimeMillis() - callStartMs) / 1000
        return "%d:%02d".format(s / 60, s % 60)
    }

    private fun avatarDrawable(): GradientDrawable = GradientDrawable(
        GradientDrawable.Orientation.TL_BR,
        intArrayOf(Color.rgb(255, 217, 160), Color.rgb(242, 140, 90), Color.rgb(184, 74, 110)),
    ).apply {
        shape = GradientDrawable.OVAL
        setStroke(dp(2), Color.WHITE)
    }

    private fun circle(bg: Int): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.OVAL; setColor(bg)
    }

    private fun iconButton(glyph: String, onClick: () -> Unit): TextView = TextView(service).apply {
        text = glyph; textSize = 20f; gravity = Gravity.CENTER; setTextColor(Color.rgb(28, 28, 30))
        background = circle(Color.WHITE); elevation = dp(6).toFloat()
        layoutParams = LinearLayout.LayoutParams(dp(52), dp(52)).apply {
            setMargins(dp(6), dp(6), dp(6), dp(6))
        }
        setOnClickListener { onClick() }
    }

    fun start() {
        if (root != null) return
        val frame = FrameLayout(service)
        val tabView = FrameLayout(service).apply {
            layoutParams = FrameLayout.LayoutParams(dp(sizeDp), dp(sizeDp), Gravity.RIGHT)
            alpha = opacity
        }
        val orb = View(service).apply {
            background = avatarDrawable()
            layoutParams = FrameLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
            elevation = dp(8).toFloat()
        }
        val badgeView = TextView(service).apply {
            textSize = 11f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                cornerRadius = dp(10).toFloat(); setColor(Color.rgb(34, 197, 94))
            }
            setPadding(dp(6), dp(1), dp(6), dp(1))
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.LEFT,
            )
        }
        tabView.addView(orb); tabView.addView(badgeView)
        frame.addView(tabView)
        tab = tabView; badge = badgeView; root = frame
        attachTouch(tabView)
        runCatching { wm.addView(frame, params) }
        scheduleDim()
    }

    private fun attachTouch(view: View) {
        var downX = 0f; var downY = 0f; var startY = 0; var moved = false; var downAt = 0L
        view.setOnTouchListener { v, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY; startY = params.y; moved = false
                    downAt = System.currentTimeMillis()
                    v.animate().scaleX(0.9f).scaleY(0.9f).setDuration(90).start(); true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX; val dy = e.rawY - downY
                    if (abs(dx) + abs(dy) > dp(14)) moved = true
                    if (moved && abs(dy) > abs(dx)) {
                        params.y = (startY + dy.toInt()).coerceIn(dp(60), dp(820))
                        runCatching { wm.updateViewLayout(root, params) }
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.animate().scaleX(1f).scaleY(1f).setDuration(160)
                        .setInterpolator(OvershootInterpolator(2f)).start()
                    val dx = e.rawX - downX
                    when {
                        moved && abs(dx) > dp(36) && dx < 0 -> onTap() // swipe inward opens
                        moved && abs(dx) > dp(36) && dx > 0 -> {
                            if (state != State.CALL_MIN) setState(State.DIMMED)
                        }
                        moved -> prefs.edit().putInt("fab_y", params.y).apply()
                        System.currentTimeMillis() - downAt > 450 -> { /* long press: drag handle */ }
                        else -> onTap()
                    }
                    true
                }
                MotionEvent.ACTION_OUTSIDE -> {
                    when (state) {
                        State.MENU, State.COMPOSER -> setState(State.IDLE)
                        State.CALL_CONTROLS -> setState(State.CALL_MIN)
                        else -> Unit // voice/call never dismissed by outside tap
                    }
                    true
                }
                else -> false
            }
        }
    }

    private fun onTap() {
        when (state) {
            State.DIMMED -> setState(State.IDLE)
            State.IDLE -> setState(State.MENU)
            State.MENU -> setState(State.IDLE)
            State.CALL_MIN -> setState(State.CALL_CONTROLS)
            State.CALL_CONTROLS -> setState(State.CALL_MIN)
            else -> Unit
        }
    }

    private fun scheduleDim() {
        handler.removeCallbacks(dimRunnable)
        handler.postDelayed(dimRunnable, 6000)
    }

    private fun clearPanel() {
        panel?.let { root?.removeView(it) }; panel = null
    }

    private fun showPanel(content: LinearLayout) {
        clearPanel()
        content.layoutParams = FrameLayout.LayoutParams(dp(300), FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.RIGHT).apply {
            rightMargin = dp(sizeDp + 10)
        }
        content.background = GradientDrawable().apply {
            cornerRadius = dp(28).toFloat(); setColor(Color.WHITE)
        }
        content.elevation = dp(14).toFloat()
        content.setPadding(dp(14), dp(14), dp(14), dp(14))
        content.scaleX = 0.2f; content.scaleY = 0.2f; content.alpha = 0f
        content.pivotX = dp(300).toFloat(); content.pivotY = dp(30).toFloat()
        root?.addView(content); panel = content
        content.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(320)
            .setInterpolator(OvershootInterpolator(1.4f)).start()
        params.flags = params.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv()
        runCatching { wm.updateViewLayout(root, params) }
    }

    private fun setState(next: State) {
        state = next
        handler.removeCallbacks(dimRunnable)
        val t = tab ?: return
        when (next) {
            State.IDLE -> {
                clearPanel(); badge?.visibility = View.GONE
                t.animate().translationX(0f).alpha(opacity).setDuration(200)
                    .setInterpolator(OvershootInterpolator(1.6f)).start()
                unfocus(); scheduleDim()
            }
            State.DIMMED -> {
                clearPanel()
                t.animate().translationX(dp(sizeDp) * 0.45f).alpha(opacity * 0.5f).setDuration(280).start()
                unfocus()
            }
            State.MENU -> {
                t.animate().translationX(0f).alpha(opacity).setDuration(160).start()
                val row = LinearLayout(service).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
                listOf("💬" to { setState(State.COMPOSER) }, "🎤" to { setState(State.VOICE) },
                    "📞" to { setState(State.CALL_RINGING) }).forEachIndexed { i, (g, act) ->
                    val b = iconButton(g, act)
                    b.scaleX = 0.3f; b.scaleY = 0.3f; b.alpha = 0f
                    row.addView(b)
                    b.animate().scaleX(1f).scaleY(1f).alpha(1f).setStartDelay(i * 60L).setDuration(260)
                        .setInterpolator(OvershootInterpolator(2.2f)).start()
                }
                showPanel(LinearLayout(service).apply { addView(row) })
            }
            State.COMPOSER -> showPanel(composerPanel())
            State.VOICE -> showPanel(voicePanel())
            State.CALL_RINGING -> {
                showPanel(callPanel(ringing = true))
                handler.postDelayed({
                    if (state == State.CALL_RINGING) {
                        callStartMs = System.currentTimeMillis(); muted = false
                        setState(State.CALL_MIN) // connected: shrink to original tab with live badge
                    }
                }, 2200)
            }
            State.CALL_MIN -> {
                clearPanel(); unfocus()
                badge?.visibility = View.VISIBLE
                badge?.background = GradientDrawable().apply {
                    cornerRadius = dp(10).toFloat()
                    setColor(if (muted) Color.rgb(229, 72, 77) else Color.rgb(34, 197, 94))
                }
                badge?.text = if (muted) "🔇" else elapsed()
                t.animate().translationX(0f).alpha(1f).scaleX(1f).scaleY(1f).setDuration(300)
                    .setInterpolator(OvershootInterpolator(1.5f)).start()
                handler.removeCallbacks(tickRunnable); handler.post(tickRunnable)
            }
            State.CALL_CONTROLS -> showPanel(callPanel(ringing = false))
        }
    }

    private fun unfocus() {
        params.flags = params.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        runCatching { wm.updateViewLayout(root, params) }
    }

    private fun openClaude() {
        val launch = service.packageManager.getLaunchIntentForPackage("com.facebook.aura")
        if (launch == null) Toast.makeText(service, "تطبيق Muse مش موجود", Toast.LENGTH_LONG).show()
        else service.startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    private fun composerPanel(): LinearLayout {
        val box = LinearLayout(service).apply { orientation = LinearLayout.VERTICAL }
        val input = EditText(service).apply {
            hint = "اكتب للانا…"; textSize = 16f
            background = GradientDrawable().apply {
                cornerRadius = dp(24).toFloat(); setColor(Color.rgb(244, 244, 242))
            }
            setPadding(dp(16), dp(12), dp(16), dp(12))
            minLines = 1; maxLines = 5
        }
        val row = LinearLayout(service).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
        }
        row.addView(iconButton("🎤") { setState(State.VOICE) })
        row.addView(iconButton("➤") {
            val text = input.text.toString().trim()
            if (text.isNotEmpty()) {
                prefs.edit().putString("pending_message", text).apply()
                Toast.makeText(service, "اتبعتت للانا ✓", Toast.LENGTH_SHORT).show()
                openClaude()
            }
            setState(State.IDLE)
        })
        row.addView(iconButton("✕") { setState(State.IDLE) })
        box.addView(input); box.addView(row)
        input.requestFocus()
        return box
    }

    private fun voicePanel(): LinearLayout {
        val box = LinearLayout(service).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER }
        val timer = TextView(service).apply { text = "0:00"; textSize = 26f; gravity = Gravity.CENTER }
        val wave = TextView(service).apply {
            text = "▂▅▃▇▅▂▆▅▃▇▅▂▅▃▇"; textSize = 20f; gravity = Gravity.CENTER
            setTextColor(Color.rgb(14, 122, 87))
        }
        val started = System.currentTimeMillis()
        val ticker = object : Runnable {
            override fun run() {
                if (state == State.VOICE) {
                    val s = (System.currentTimeMillis() - started) / 1000
                    timer.text = "%d:%02d".format(s / 60, s % 60)
                    handler.postDelayed(this, 500)
                }
            }
        }
        handler.post(ticker)
        val row = LinearLayout(service).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        row.addView(iconButton("🗑") { setState(State.IDLE) })
        row.addView(iconButton("➤") {
            Toast.makeText(service, "الصوت اتبعت للانا ✓", Toast.LENGTH_SHORT).show()
            openClaude(); setState(State.IDLE)
        })
        box.addView(timer); box.addView(wave); box.addView(row)
        return box
    }

    private fun callPanel(ringing: Boolean): LinearLayout {
        val box = LinearLayout(service).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER }
        val orb = View(service).apply {
            background = avatarDrawable()
            layoutParams = LinearLayout.LayoutParams(dp(84), dp(84)).apply { gravity = Gravity.CENTER }
        }
        orb.animate().scaleX(1.09f).scaleY(1.09f).setDuration(800)
            .withEndAction { orb.animate().scaleX(1f).scaleY(1f).setDuration(800).start() }.start()
        val label = TextView(service).apply {
            text = if (ringing) "جارٍ الاتصال…" else "مكالمة شغالة · ${elapsed()}"
            textSize = 17f; gravity = Gravity.CENTER
            setPadding(0, dp(10), 0, dp(6))
        }
        val row = LinearLayout(service).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        row.addView(iconButton(if (muted) "🔇" else "🎤") {
            muted = !muted
            if (state == State.CALL_CONTROLS) setState(State.CALL_CONTROLS)
        })
        row.addView(iconButton("🔊") { Toast.makeText(service, "مكبر الصوت", Toast.LENGTH_SHORT).show() })
        if (!ringing) row.addView(iconButton("⌄") { setState(State.CALL_MIN) })
        row.addView(Button(service).apply {
            text = "إنهاء"; setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                cornerRadius = dp(24).toFloat(); setColor(Color.rgb(229, 72, 77))
            }
            layoutParams = LinearLayout.LayoutParams(dp(96), dp(52)).apply {
                setMargins(dp(6), dp(6), dp(6), dp(6))
            }
            setOnClickListener {
                handler.removeCallbacks(tickRunnable)
                Toast.makeText(service, "انتهت المكالمة · ${elapsed()}", Toast.LENGTH_SHORT).show()
                setState(State.IDLE)
            }
        })
        box.addView(orb); box.addView(label); box.addView(row)
        return box
    }

    fun stop() {
        handler.removeCallbacksAndMessages(null)
        root?.let { runCatching { wm.removeView(it) } }
        root = null; tab = null; panel = null
    }
}
