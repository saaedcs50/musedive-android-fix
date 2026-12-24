// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.context

import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import androidx.core.app.NotificationManagerCompat
import gg.neighbor.musedive.a11y.PilotAccessibilityService
import java.text.DateFormat
import java.util.Date

/**
 * Owner controls for the Context Collector: per-source switches, stop-all, queue counters,
 * missing-permission shortcuts, clear data, upload now. Collection only; nothing is sent to
 * or replied to anyone from here.
 */
class ContextActivity : Activity() {
    private lateinit var status: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 120, 48, 48)
        }
        layout.addView(TextView(this).apply {
            text = "مراقبة السياق (Context Collector)\n" +
                "موافقة مستقلة: مفيش جمع ولا رفع قبل ما توافق هنا صراحة، وكل المصادر مقفولة افتراضيًا.\n" +
                "لو وافقت وفعّلت مصدر: بيجمع إشعاراتك (بعد شيل أكواد التحقق وكلمات السر وأرقام البطاقات)، " +
                "واستخدام التطبيقات، والتطبيق الحالي (اسم التطبيق بس، من غير نصوص شاشة)، وحالة الموبايل " +
                "(بطارية/شبكة/ميديا/منطقة تقريبية حوالي 1 كم، من غير إحداثيات دقيقة). " +
                "البيانات بتتخزن مشفرة على الموبايل وبترفع كل ساعة للـWorker بتاعك، وبتتمسح بعد 7 أيام. " +
                "تطبيقات البنوك والمحافظ والمصادقة والتطبيقات المحظورة في Details مستثناة تمامًا. " +
                "زرار الإيقاف العام بيوقف الجمع والرفع فورًا."
            textSize = 16f
        })
        layout.addView(Button(this).apply {
            text = "أوافق على مراقبة السياق وأفعّلها"
            setOnClickListener {
                ContextPrefs.setOptedIn(this@ContextActivity, true)
                ContextCollector.schedule(this@ContextActivity)
                refresh()
            }
        })
        layout.addView(Button(this).apply {
            text = "إلغاء موافقة مراقبة السياق (إيقاف كل الجمع)"
            setOnClickListener {
                ContextPrefs.setOptedIn(this@ContextActivity, false)
                ContextCollector.schedule(this@ContextActivity)
                refresh()
            }
        })

        fun source(label: String, key: String) = Switch(this).apply {
            text = label
            isChecked = ContextPrefs.enabled(this@ContextActivity, key)
            setOnCheckedChangeListener { _, value ->
                ContextPrefs.setEnabled(this@ContextActivity, key, value)
                refresh()
            }
        }
        val switches = listOf(
            source("الإشعارات (كلها، بما فيها واتساب)", ContextPrefs.NOTIFICATIONS),
            source("استخدام التطبيقات (وقت وفتحات)", ContextPrefs.USAGE),
            source("التطبيق الحالي (اسم التطبيق بس)", ContextPrefs.FOREGROUND),
            source("حالة الموبايل (بطارية/شبكة/ميديا/منطقة تقريبية)", ContextPrefs.STATE),
        )
        switches.forEach { layout.addView(it) }

        layout.addView(Button(this).apply {
            text = "إيقاف الجمع كله"
            setOnClickListener {
                ContextPrefs.setAll(this@ContextActivity, false)
                switches.forEach { it.isChecked = false }
                refresh()
            }
        })
        layout.addView(Button(this).apply {
            text = "تشغيل الجمع كله"
            setOnClickListener {
                ContextPrefs.setAll(this@ContextActivity, true)
                switches.forEach { it.isChecked = true }
                ContextCollector.schedule(this@ContextActivity)
                refresh()
            }
        })

        status = TextView(this)
        layout.addView(status)

        layout.addView(Button(this).apply {
            text = "صلاحية الإشعارات (Notification Access)"
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            }
        })
        layout.addView(Button(this).apply {
            text = "صلاحية استخدام التطبيقات (Usage Access)"
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
            }
        })
        layout.addView(Button(this).apply {
            text = "صلاحية الموقع (آخر مكان معروف بس)"
            setOnClickListener {
                requestPermissions(
                    arrayOf(
                        android.Manifest.permission.ACCESS_COARSE_LOCATION,
                        android.Manifest.permission.ACCESS_FINE_LOCATION,
                    ), 4713,
                )
            }
        })
        layout.addView(Button(this).apply {
            text = "إعدادات إمكانية الوصول (التطبيق الحالي)"
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
        })
        layout.addView(Button(this).apply {
            text = "ارفع دفعة دلوقتي"
            setOnClickListener {
                status.text = "بيرفع…"
                Thread {
                    val result = ContextCollector.upload(this@ContextActivity, force = true)
                    runOnUiThread { status.text = "نتيجة الرفع: $result"; refresh() }
                }.start()
            }
        })
        layout.addView(Switch(this).apply {
            text = "الرفع للـWorker (منفصل عن الجمع)"
            isChecked = ContextPrefs.uploadEnabled(this@ContextActivity)
            setOnCheckedChangeListener { _, value ->
                ContextPrefs.setUploadEnabled(this@ContextActivity, value)
                refresh()
            }
        })
        layout.addView(Button(this).apply {
            text = "امسح البيانات من الموبايل بس"
            setOnClickListener {
                ContextCollector.store(this@ContextActivity).clear()
                refresh()
            }
        })
        layout.addView(Button(this).apply {
            text = "امسح البيانات من الـWorker"
            setOnClickListener {
                status.text = "بيمسح من الـWorker…"
                Thread {
                    val result = ContextCollector.deleteOnWorker(this@ContextActivity)
                    runOnUiThread { status.text = "نتيجة مسح الـWorker: $result"; refresh() }
                }.start()
            }
        })
        layout.addView(TextView(this).apply {
            text = "ملحوظة: اللي اتسحب قبل كده لمحادثة Muse له عمر منفصل وبيتدار من المحادثة نفسها."
            textSize = 13f
        })
        setContentView(ScrollView(this).apply { addView(layout) })
        ContextCollector.schedule(this)
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun refresh() {
        if (!::status.isInitialized) return
        val store = ContextCollector.store(this)
        val notificationsOn = NotificationManagerCompat.getEnabledListenerPackages(this)
            .contains(packageName)
        val usageOn = ContextCollector.usageAccessGranted(this)
        val locationOn = checkSelfPermission(android.Manifest.permission.ACCESS_COARSE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        val a11yOn = PilotAccessibilityService.current != null
        val last = ContextPrefs.lastUpload(this)
        val lastText = if (last > 0) {
            DateFormat.getDateTimeInstance().format(Date(last)) +
                " (" + ContextPrefs.lastUploadStatus(this) + ")"
        } else "لسة ما رفعش"
        status.text = buildString {
            appendLine("أحداث معلقة للرفع: ${store.count(pendingOnly = true)}")
            appendLine("إجمالي الأحداث المحفوظة (7 أيام): ${store.count(pendingOnly = false)}")
            appendLine("آخر رفع: $lastText")
            appendLine("موافقة مراقبة السياق: ${if (ContextPrefs.optedIn(this@ContextActivity)) "مفعّلة" else "مش مفعّلة (مفيش جمع ولا رفع)"}")
            appendLine("الرفع للـWorker: ${if (ContextPrefs.uploadEnabled(this@ContextActivity)) "مفعّل" else "واقف"}")
            appendLine("الإيقاف العام: ${if (ContextPrefs.stopped(this@ContextActivity)) "شغال (الجمع واقف)" else "مش شغال"}")
            appendLine("الصلاحيات الناقصة:")
            if (!notificationsOn) appendLine("• Notification Access — فعّل MuseDive من الزرار اللي تحت")
            if (!usageOn) appendLine("• Usage Access — فعّل MuseDive من الزرار اللي تحت")
            if (!locationOn) appendLine("• الموقع — اختياري، لآخر مكان معروف")
            if (!a11yOn) appendLine("• إمكانية الوصول — شغّل خدمة MuseDive")
            if (notificationsOn && usageOn && locationOn && a11yOn) appendLine("• مفيش، كله تمام")
        }
    }
}
