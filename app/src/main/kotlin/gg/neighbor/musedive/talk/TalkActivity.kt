// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.talk

import android.Manifest
import android.app.Activity
import android.app.role.RoleManager
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import gg.neighbor.musedive.link.MuseLinkService
import gg.neighbor.musedive.museDive
import gg.neighbor.musedive.ui.MainActivity

/**
 * An invisible activity that exists for one moment: Android lets a foreground service take the microphone only
 * while its app is on screen, so the talk press passes through here after a reboot, from the notification and
 * from the Assist gesture (DESIGN.md 8.2; the gesture arrives through the exported AssistEntry alias). It closes
 * as soon as the service holds the microphone.
 */
class TalkActivity : Activity() {
    private val handler = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val viaAssist = intent?.component?.className == ASSIST_ENTRY
        val ready = museDive.prefs.agreed.value && museDive.pairing.paired.value &&
            checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (!ready || (viaAssist && !assistAllowed())) {
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            finish()
            return
        }
        val startOnly = !viaAssist && intent?.getBooleanExtra(EXTRA_START_ONLY, false) == true
        if (!MuseLinkService.start(this, withMicrophone = true, talk = !startOnly)) {
            finish()
            return
        }
        val deadline = System.currentTimeMillis() + HOLD_MS
        handler.post(object : Runnable {
            override fun run() {
                if (MuseLinkService.micReady.value || System.currentTimeMillis() >= deadline) finish() else handler.postDelayed(this, POLL_MS)
            }
        })
    }

    /**
     * The exported Assist entry talks only when MuseDive is the owner's assistant and the owner has not quit the
     * link: anything else could start it with an explicit intent.
     */
    private fun assistAllowed(): Boolean {
        if (intent?.action != Intent.ACTION_ASSIST || !museDive.prefs.shouldRun) return false
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return true
        return getSystemService(RoleManager::class.java)?.isRoleHeld(RoleManager.ROLE_ASSISTANT) == true
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    companion object {
        /** Starts the link (with the microphone) without a talk turn: used after a reboot. */
        const val EXTRA_START_ONLY = "start_only"
        /** The manifest's activity-alias for the Assist gesture. */
        private const val ASSIST_ENTRY = "gg.neighbor.musedive.talk.AssistEntry"
        /** Longest time the invisible activity stays, should the service be slow to start. */
        private const val HOLD_MS = 1_500L
        private const val POLL_MS = 50L
    }
}
