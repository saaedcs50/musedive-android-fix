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
    private var floating: gg.neighbor.musedive.bridge.SideButton? = null
    private var companionFace: MuseCompanion? = null
    @Volatile var lastEventMs: Long = 0
        private set


    override fun onServiceConnected() {
        super.onServiceConnected()
        PaymentStop.dismiss(this)
        current = this
        bridge?.stop()
        bridge = gg.neighbor.musedive.bridge.Bridge(this).also { it.start() }
        floating?.stop()
        floating = gg.neighbor.musedive.bridge.SideButton(this).also { it.start() }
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
        if (current !== this || event == null || !PaymentStop.matches(event.eventType, event.packageName)) return
        // Preserve shouldRun so the owner can restart the link by re-enabling accessibility.
        disableSelf()
        clear()
        stopService(Intent(this, MuseLinkService::class.java))
        runCatching { PaymentStop.remind(this) }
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
        floating?.stop()
        floating = null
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
