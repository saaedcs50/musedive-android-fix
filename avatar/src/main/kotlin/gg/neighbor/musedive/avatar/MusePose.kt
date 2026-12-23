// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.avatar

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/** The avatar's modes, numbered as the renderer's `muse_mode_t`. */
enum class MuseMode { BOOT, IDLE, LISTENING, THINKING, SPEAKING, ERROR, OFF }

/**
 * What the app wants Muse to show. [working] (Muse busy on the phone) only counts while [mode] is THINKING;
 * [level] (0–1, voice or reply loudness) only while listening or speaking. Without a measured level the clock
 * moves the mouth at the pace of speech and lets the listening rings breathe.
 */
data class MuseLook(val mode: MuseMode, val working: Boolean = false, val level: Float? = null)

/** One frame's input for the renderer (`muse_pose_t`). Times are seconds. */
data class MusePose(
    val mode: MuseMode,
    val time: Float,
    val modeTime: Float,
    val level: Float,
    val happy: Float,
    val working: Boolean,
) {
    companion object {
        /** Skips the gadget's power-down wave: here OFF only means "not ready yet". */
        internal const val OFF_HEAD_START_S = 2f

        /** A portrait for still frames: a few seconds into the mode, at a middling level. */
        fun still(look: MuseLook, happy: Float = 0f) = MusePose(
            mode = look.mode,
            time = 20f,
            modeTime = 3f + headStart(look.mode),
            level = if (look.mode == MuseMode.SPEAKING) 0.7f else 0.5f,
            happy = happy,
            working = worksIn(look),
        )

        internal fun headStart(mode: MuseMode) = if (mode == MuseMode.OFF) OFF_HEAD_START_S else 0f

        internal fun worksIn(look: MuseLook) = look.working && look.mode == MuseMode.THINKING

        internal fun levelIn(look: MuseLook, time: Double): Float = when (look.mode) {
            MuseMode.LISTENING -> look.level ?: (0.45 + 0.15 * sin(time * 2 * PI * BREATHS_PER_S)).toFloat()
            MuseMode.SPEAKING -> look.level ?: (0.2 + 0.7 * abs(sin(time * PI * FLAPS_PER_S))).toFloat()
            else -> 0f
        }.coerceIn(0f, 1f)

        /** Mouth flaps per second while speaking: about the syllable rate of brisk Japanese (as on the iPhone). */
        private const val FLAPS_PER_S = 4.5
        private const val BREATHS_PER_S = 0.8
    }
}
