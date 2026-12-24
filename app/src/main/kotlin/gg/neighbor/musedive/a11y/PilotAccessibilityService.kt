// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.a11y

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import gg.neighbor.musedive.link.MuseLinkService
import gg.neighbor.musedive.museDive
import gg.neighbor.musedive.talk.TalkActivity
import gg.neighbor.musedive.talk.TalkTrigger

/**
 * MuseDive's hands and eyes on Android. It watches for payment windows and times the settle wait; reading and
 * acting happen in [AccessibilityPhone] when a Muse command asks for it. No accessibility button is requested:
 * on Nubia/RedMagic that flag makes Settings hide the service's Use switch (see accessibility_service_config.xml).
 */
class PilotAccessibilityService : AccessibilityService() {
    val cursor = MuseCursor(this)
    var bridge: gg.neighbor.musedive.bridge.Bridge? = null
        private set
    private var companionFace: MuseCompanion? = null
    @Volatile var lastEventMs: Long = 0
        private set


    override fun onServiceConnected() {
        super.onServiceConnected()
        PaymentStop.dismiss(this)
        current = this
        bridge?.stop()
        bridge = gg.neighbor.musedive.bridge.Bridge(this).also { it.start() }
        companionFace?.stop()
        companionFace = MuseCompanion(this).also { it.start() }
        lastEventMs = SystemClock.uptimeMillis()
        // Accessibility services are started by the system after a reboot and may start the link from the background.
        val prefs = museDive.prefs
        if (prefs.agreed.value && prefs.shouldRun && !MuseLinkService.running.value && !MuseLinkService.start(this, withMicrophone = false)) {
            // Android refused the background start: an accessibility service may open an activity, and the
            // invisible TalkActivity starts the link from the foreground.
            runCatching {
                startActivity(TalkTrigger.intent(this).putExtra(TalkActivity.EXTRA_START_ONLY, true))
            }
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        lastEventMs = SystemClock.uptimeMillis()
        if (current === this && event != null) recordForeground(event)
        if (current !== this || event == null || !PaymentStop.matches(event.eventType, event.packageName)) return
        // Preserve shouldRun so the owner can restart the link by re-enabling accessibility.
        disableSelf()
        clear()
        stopService(Intent(this, MuseLinkService::class.java))
        runCatching { PaymentStop.remind(this) }
    }

    private var lastForegroundPkg: String? = null
    private var lastForegroundTitle: String? = null
    private var lastForegroundTs: Long = 0

    /**
     * Context Collector: foreground app + window title on meaningful changes, throttled.
     * Only the event's window title is taken — never node text, never password fields — and
     * blocked apps (banking, Vodafone Cash) contribute their package name only, no title.
     */
    private fun recordForeground(event: AccessibilityEvent) {
        if (event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = event.packageName?.toString() ?: return
        if (pkg == packageName || pkg == "com.android.systemui") return
        val blocked = museDive.prefs.policy.value.blockedPackages
        val title = if (pkg in blocked) null
        else event.text?.joinToString(" ") { it.toString() }?.trim()?.takeIf { it.isNotEmpty() }
            ?.take(200)
        val now = System.currentTimeMillis()
        if (!gg.neighbor.musedive.context.ContextLogic.shouldRecordForeground(
                lastForegroundPkg, lastForegroundTitle, lastForegroundTs, pkg, title, now,
            )
        ) return
        lastForegroundPkg = pkg
        lastForegroundTitle = title
        lastForegroundTs = now
        gg.neighbor.musedive.context.ContextCollector.record(
            this, gg.neighbor.musedive.context.ContextPrefs.FOREGROUND, "foreground",
            pkg = pkg, title = title, ts = now,
        )
    }

    override fun onInterrupt() = cursor.clear()

    override fun onUnbind(intent: Intent?): Boolean {
        clear()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        clear()
        super.onDestroy()
    }

    private fun clear() {
        bridge?.stop()
        bridge = null
        companionFace?.stop()
        companionFace = null
        cursor.clear()
        if (current === this) current = null
    }

    companion object {
        /** The connected service, or null while the owner has it turned off. */
        @Volatile var current: PilotAccessibilityService? = null
            private set
    }
}
