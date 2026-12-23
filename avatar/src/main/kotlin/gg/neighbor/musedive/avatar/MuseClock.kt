// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.avatar

/**
 * Turns looks into poses at the gadget's frame rate: one pose per 1/25 s, the time spent in the current mode,
 * and a short hop after [cheer].
 */
class MuseClock {
    private var mode: MuseMode? = null
    private var since = 0.0
    private var pulse = Double.NEGATIVE_INFINITY
    private var previous: Pair<Double, MusePose>? = null

    fun hasFrame(time: Double): Boolean = previous?.let { slot(it.first) == slot(time) } ?: false

    /** A hop of joy: a press on the display, or Muse's work done. */
    fun cheer(time: Double) {
        pulse = time
        previous = null
    }

    fun pose(look: MuseLook, time: Double): MusePose {
        previous?.let { (at, pose) -> if (slot(at) == slot(time)) return pose }
        if (mode != look.mode) {
            mode = look.mode
            since = time
        }
        val pose = MusePose(
            mode = look.mode,
            time = time.toFloat(),
            modeTime = (time - since).toFloat() + MusePose.headStart(look.mode),
            level = MusePose.levelIn(look, time),
            happy = (1 - (time - pulse) / HAPPY_S).coerceIn(0.0, 1.0).toFloat(),
            working = MusePose.worksIn(look),
        )
        previous = time to pose
        return pose
    }

    private fun slot(time: Double) = (time * FPS).toLong()

    companion object {
        /** The gadget's own frame rate. */
        const val FPS = 25
        private const val HAPPY_S = 0.9
    }
}
