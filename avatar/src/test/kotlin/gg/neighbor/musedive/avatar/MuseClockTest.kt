// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.avatar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class MuseClockTest {
    @Test
    fun modesKeepTheRenderersNumbers() {
        assertEquals(listOf(0, 1, 2, 3, 4, 5, 6), MuseMode.entries.map { it.ordinal })
        assertEquals(
            listOf("BOOT", "IDLE", "LISTENING", "THINKING", "SPEAKING", "ERROR", "OFF"),
            MuseMode.entries.map { it.name },
        )
    }

    @Test
    fun oneFrameEveryTwentyFifthOfASecond() {
        val clock = MuseClock()
        assertFalse(clock.hasFrame(10.0))
        val first = clock.pose(MuseLook(MuseMode.IDLE), 10.0)
        assertTrue(clock.hasFrame(10.039))
        assertSame(first, clock.pose(MuseLook(MuseMode.IDLE), 10.039))
        assertFalse(clock.hasFrame(10.041))
    }

    @Test
    fun modeTimeStartsAtEachChange() {
        val clock = MuseClock()
        assertEquals(0f, clock.pose(MuseLook(MuseMode.IDLE), 10.0).modeTime, 1e-4f)
        assertEquals(0.5f, clock.pose(MuseLook(MuseMode.IDLE), 10.5).modeTime, 1e-4f)
        assertEquals(0f, clock.pose(MuseLook(MuseMode.LISTENING), 11.0).modeTime, 1e-4f)
        assertEquals(0.2f, clock.pose(MuseLook(MuseMode.LISTENING), 11.2).modeTime, 1e-4f)
    }

    @Test
    fun offSkipsThePowerDownWave() {
        val clock = MuseClock()
        assertEquals(2f, clock.pose(MuseLook(MuseMode.OFF), 4.0).modeTime, 1e-4f)
        assertEquals(5f, MusePose.still(MuseLook(MuseMode.OFF)).modeTime, 1e-4f)
        assertEquals(3f, MusePose.still(MuseLook(MuseMode.IDLE)).modeTime, 1e-4f)
    }

    @Test
    fun cheerHopsAndFadesWithinASecond() {
        val clock = MuseClock()
        clock.cheer(20.0)
        assertEquals(1f, clock.pose(MuseLook(MuseMode.IDLE), 20.0).happy, 1e-4f)
        assertEquals(0.5f, clock.pose(MuseLook(MuseMode.IDLE), 20.45).happy, 1e-3f)
        assertEquals(0f, clock.pose(MuseLook(MuseMode.IDLE), 21.0).happy, 1e-4f)
    }

    @Test
    fun levelOnlyWhileListeningOrSpeaking() {
        val clock = MuseClock()
        assertEquals(0.6f, clock.pose(MuseLook(MuseMode.LISTENING, level = 0.6f), 1.0).level, 1e-4f)
        assertEquals(0.4f, clock.pose(MuseLook(MuseMode.SPEAKING, level = 0.4f), 2.0).level, 1e-4f)
        assertEquals(0f, clock.pose(MuseLook(MuseMode.IDLE, level = 0.9f), 3.0).level, 1e-4f)
        assertEquals(1f, clock.pose(MuseLook(MuseMode.LISTENING, level = 3f), 4.0).level, 1e-4f)
    }

    @Test
    fun withoutAMeasuredLevelTheMouthFlapsAndTheRingsBreathe() {
        val clock = MuseClock()
        assertEquals(0.2f, clock.pose(MuseLook(MuseMode.SPEAKING), 0.0).level, 1e-4f)
        assertEquals(0.9f, clock.pose(MuseLook(MuseMode.SPEAKING), 1.0 / 9).level, 1e-3f)
        val breaths = (0..40).map { clock.pose(MuseLook(MuseMode.LISTENING), 10.0 + it * 0.04).level }
        assertTrue(breaths.min() >= 0.29f && breaths.max() <= 0.61f && breaths.max() - breaths.min() > 0.2f)
    }

    @Test
    fun workingOnlyWhileThinking() {
        assertTrue(MusePose.still(MuseLook(MuseMode.THINKING, working = true)).working)
        assertFalse(MusePose.still(MuseLook(MuseMode.IDLE, working = true)).working)
        assertFalse(MuseClock().pose(MuseLook(MuseMode.SPEAKING, working = true), 1.0).working)
    }

    @Test
    fun portraitsHoldAMidLevel() {
        assertEquals(0.7f, MusePose.still(MuseLook(MuseMode.SPEAKING)).level, 1e-4f)
        assertEquals(0.5f, MusePose.still(MuseLook(MuseMode.LISTENING)).level, 1e-4f)
        assertEquals(0.5f, MusePose.still(MuseLook(MuseMode.IDLE)).level, 1e-4f)
    }
}
