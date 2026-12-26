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
            setText(runCatching { SecureKeyStore.read(this@BridgeActivity) }.getOrDefault(""))
        }
        val state = TextView(this)
        fun show(stopped: Boolean = prefs.getBoolean("stopped", false)) {
            val wake = if (prefs.getBoolean("wake_enabled", false)) "\nالسمع متفعّل." else "\nالسمع واقف."
            state.text = "Status: " + prefs.getString("status", "not configured") +
                (if (stopped) "\nمتوقف: Muse مش هيقدر يتحكم. اضغط استئناف" else "") + wake +
                "\n" + WakeDiag.summary(this@BridgeActivity)
        }
        val save = Button(this).apply {
            text = "Save and connect"
            setOnClickListener {
                prefs.edit().putString("url", url.text.toString()).commit()
                SecureKeyStore.write(this@BridgeActivity, key.text.toString())
                val service = PilotAccessibilityService.current
                if (service == null) state.text = "Saved. Turn on MuseDive accessibility." else service.bridge?.start()
            }
        }
        val refresh = Button(this).apply {
            text = "Refresh status"
            setOnClickListener {
                show()
                // Ask the Worker itself (PHONE_KEY route), not only local state.
                val base = url.text.toString().trim().trimEnd('/')
                val k = runCatching { SecureKeyStore.read(this@BridgeActivity) }.getOrDefault("")
                if (base.startsWith("https://") && k.isNotEmpty()) {
                    Thread {
                        val text = runCatching {
                            val conn = java.net.URL("$base/phone-status").openConnection() as java.net.HttpURLConnection
                            conn.setRequestProperty("Authorization", "Bearer $k")
                            conn.connectTimeout = 5000; conn.readTimeout = 5000
                            "Worker: " + conn.inputStream.bufferedReader().readText()
                        }.getOrElse { "Worker check failed: ${it.javaClass.simpleName}" }
                        runOnUiThread { state.text = state.text.toString() + "\n" + text }
                    }.start()
                }
            }
        }
        // Same switch as the notification, for when notifications are off or dismissed.
        fun control(label: String, action: String) = Button(this).apply {
            text = label
            setOnClickListener {
                sendBroadcast(Intent(this@BridgeActivity, BridgeReceiver::class.java).setAction(action))
                show(stopped = action == BridgeReceiver.STOP) // the broadcast is handled later
            }
        }
        val halt = control("إيقاف", BridgeReceiver.STOP)
        val wakeOn = Button(this).apply {
            text = "تشغيل السمع: يا لانا"
            setOnClickListener {
                if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) !=
                    android.content.pm.PackageManager.PERMISSION_GRANTED
                ) {
                    requestPermissions(arrayOf(android.Manifest.permission.RECORD_AUDIO), 4714)
                    state.text = "اسمح بالميكروفون الأول، وبعدين دوس تشغيل السمع تاني."
                    return@setOnClickListener
                }
                if (prefs.getBoolean("stopped", false)) {
                    state.text = "دوس استئناف الأول."
                    return@setOnClickListener
                }
                WakeDiag.reset(this@BridgeActivity)
                prefs.edit().putBoolean("wake_enabled", true)
                    .putString("wake_status", "starting").commit()
                // The wake service runs in its own process; even a native crash there
                // must leave this screen open with the error visible.
                runCatching {
                    ContextCompat.startForegroundService(
                        this@BridgeActivity, Intent(this@BridgeActivity, WakeWordService::class.java))
                    state.text = "بيشغّل السمع… دوس Refresh بعد ثواني للتأكد."
                }.onFailure { state.text = "السمع مشتغلش: ${it.javaClass.simpleName}: ${it.message}" }
            }
        }
        // What the wake phrase does: open the app, open the assistant ready
        // for voice input, or open a voice call. Default: voice.
        val wakeAction = Button(this).apply {
            fun label() = "لما أقول يا لانا: " + when (prefs.getString("wake_action", "voice")) {
                "app" -> "افتح التطبيق"
                "call" -> "افتح مكالمة صوتية"
                else -> "افتح المساعد جاهز للكلام"
            }
            text = label()
            setOnClickListener {
                val next = when (prefs.getString("wake_action", "voice")) {
                    "voice" -> "call"
                    "call" -> "app"
                    else -> "voice"
                }
                prefs.edit().putString("wake_action", next).commit()
                text = label()
            }
        }
        // Wake sensitivity: threshold file the :wake process re-reads every
        // few seconds (prefs are per-process cached, a file is not).
        val wakeThreshold = Button(this).apply {
            fun current() = runCatching {
                java.io.File(filesDir, "wake-threshold.txt").readText().trim().toFloat()
            }.getOrDefault(0.5f)
            fun label() = "حساسية السمع: " + when {
                current() <= 0.35f -> "عالية (تلقط أسرع، فتح غلط أكتر)"
                current() >= 0.65f -> "منخفضة (فتح غلط أقل)"
                else -> "متوسطة"
            }
            text = label()
            setOnClickListener {
                val next = when {
                    current() <= 0.35f -> 0.5f
                    current() >= 0.65f -> 0.3f
                    else -> 0.7f
                }
                runCatching { java.io.File(filesDir, "wake-threshold.txt").writeText(next.toString()) }
                text = label()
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
        val diagnose = Button(this).apply {
            text = "تشخيص السمع (نسخ تقرير)"
            setOnClickListener {
                Thread {
                    val report = WakeDiag.report(this@BridgeActivity)
                    runOnUiThread {
                        val cm = getSystemService(android.content.ClipboardManager::class.java)
                        cm.setPrimaryClip(android.content.ClipData.newPlainText("wake-diag", report))
                        state.text = "اتنسخ تقرير التشخيص. الصقه في الشات.\n" +
                            WakeDiag.summary(this@BridgeActivity)
                    }
                }.start()
            }
        }
        val contextButton = Button(this).apply {
            text = "مراقبة السياق (Context Collector)"
            setOnClickListener {
                startActivity(Intent(this@BridgeActivity, gg.neighbor.musedive.context.ContextActivity::class.java))
            }
        }
        setContentView(ScrollView(this).apply {
            addView(LinearLayout(this@BridgeActivity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(48, 160, 48, 48)
                listOf(url, key, save, refresh, halt, resume, wakeOn, wakeAction, wakeThreshold, wakeOff, diagnose, contextButton, state).forEach { addView(it) }
            })
        })
        // The listener does not survive a reboot or a process kill; opening this screen restores it.
        // It runs in the isolated :wake process and this call is guarded, so a wake
        // failure can never close the Bridge screen (the test17 regression).
        if (prefs.getBoolean("wake_enabled", false) && !prefs.getBoolean("stopped", false) &&
            checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) runCatching {
            ContextCompat.startForegroundService(this, Intent(this, WakeWordService::class.java))
        }.onFailure {
            prefs.edit().putString("wake_status", "start failed: ${it.javaClass.simpleName}").apply()
        }
        show()
    }
}
