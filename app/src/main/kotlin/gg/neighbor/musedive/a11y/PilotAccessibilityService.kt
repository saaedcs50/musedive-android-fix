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
        if (current === this && event != null) {
            trackWakeForeground(event)
            recordForeground(event)
        }
        if (current !== this || event == null || !PaymentStop.matches(event.eventType, event.packageName)) return
        // Preserve shouldRun so the owner can restart the link by re-enabling accessibility.
        disableSelf()
        clear()
        stopService(Intent(this, MuseLinkService::class.java))
        runCatching { PaymentStop.remind(this) }
    }

    private var lastWakeForegroundPkg: String? = null

    /**
     * Wake service pause signal: the unthrottled foreground package, written
     * to a file the isolated :wake process can read. While Muse itself is in
     * the foreground the owner is talking to it, and the wake listener must
     * release the microphone instead of re-triggering on his own words
     * (test22: saying the name while dictating reopened Muse and killed the
     * recording). Package name only; systemui is ignored so shade/keyboard
     * flicker does not flap the pause.
     */
    private fun trackWakeForeground(event: AccessibilityEvent) {
        if (event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = event.packageName?.toString() ?: return
        if (pkg == "com.android.systemui" || pkg == lastWakeForegroundPkg) return
        lastWakeForegroundPkg = pkg
        gg.neighbor.musedive.bridge.WakeForeground.write(this, pkg)
    }

    private var lastForegroundPkg: String? = null
    private var lastForegroundTitle: String? = null
    private var lastForegroundTs: Long = 0

    /**
     * Context Collector: foreground app on meaningful changes, throttled. Only the app label
     * and package are taken — AccessibilityEvent.text is NOT a window title (it can carry
     * screen content), so it is never read here. Blocked/sensitive apps are excluded in
     * ContextCollector.record.
     */
    private fun recordForeground(event: AccessibilityEvent) {
        if (event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = event.packageName?.toString() ?: return
        if (pkg == packageName || pkg == "com.android.systemui") return
        val title = runCatching {
            packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
        }.getOrNull()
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

    /**
     * Best-effort tap on a Muse UI button by label, for the wake action:
     * ACTION_ASSIST opens Muse's assistant surface but does not guarantee it
     * is listening or in a call, and there is no public intent for either.
     * Only acts while Muse is the active window; exact label matches win
     * over substring matches. Returns the matched label, or null.
     */
    fun tapMuseButton(labels: List<String>): String? {
        val root = rootInActiveWindow ?: return null
        if (root.packageName?.toString() != gg.neighbor.musedive.bridge.WakeForeground.MUSE_PACKAGE) return null
        val nodes = mutableListOf<android.view.accessibility.AccessibilityNodeInfo>()
        fun collect(node: android.view.accessibility.AccessibilityNodeInfo?) {
            if (node == null) return
            nodes.add(node)
            for (i in 0 until node.childCount) collect(node.getChild(i))
        }
        collect(root)
        fun nodeLabel(node: android.view.accessibility.AccessibilityNodeInfo): String =
            listOfNotNull(node.text?.toString(), node.contentDescription?.toString())
                .joinToString(" ").trim()
        for (exact in listOf(true, false)) {
            for (label in labels) {
                for (node in nodes) {
                    val text = nodeLabel(node)
                    val hit = if (exact) text.equals(label, ignoreCase = true)
                        else text.contains(label, ignoreCase = true)
                    if (!hit) continue
                    var target: android.view.accessibility.AccessibilityNodeInfo? = node
                    while (target != null && !target.isClickable) target = target.parent
                    if (target != null &&
                        target.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK)
                    ) return label
                }
            }
        }
        return null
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
        // No foreground signal from a dead service: clear it so a stale
        // "Muse in foreground" cannot pause wake listening forever.
        lastWakeForegroundPkg = null
        gg.neighbor.musedive.bridge.WakeForeground.write(this, "")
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
