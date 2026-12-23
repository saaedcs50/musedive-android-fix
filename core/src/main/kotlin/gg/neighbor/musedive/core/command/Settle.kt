// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.command

/**
 * When the screen is still enough to read after an action, from the time of the latest accessibility event (the
 * iPhone's `ActionSettle`, which watches video frames instead). Values are the iPhone's, to be re-measured on
 * Android phones.
 */
object Settle {
    enum class Decision { WAITING, SETTLED, CAPPED }

    /** How long a still screen may take to start answering an action (quiet < this < cap). */
    const val FIRST_CHANGE_MS = 600L
    /** Event-free time that ends an animation. */
    const val QUIET_MS = 250L
    /** Upper bound for continuous motion. */
    const val CAP_MS = 2_500L
    const val POLL_MS = 50L

    fun decision(actionMs: Long, latestMs: Long, nowMs: Long, verified: Boolean = false): Decision {
        val ready = if (verified || latestMs > actionMs) latestMs + QUIET_MS else actionMs + FIRST_CHANGE_MS
        val deadline = actionMs + CAP_MS
        if (ready <= nowMs && ready < deadline) return Decision.SETTLED
        return if (nowMs >= deadline) Decision.CAPPED else Decision.WAITING
    }

    /** Waits until the screen settles or the cap passes; true when it settled. */
    suspend fun waitForQuiet(phone: PhoneActions, clock: Clock, actionMs: Long, verified: Boolean = false): Boolean {
        while (true) {
            when (decision(actionMs, phone.lastEventMs(), clock.nowMs(), verified)) {
                Decision.SETTLED -> return true
                Decision.CAPPED -> return false
                Decision.WAITING -> clock.sleep(POLL_MS)
            }
        }
    }
}
