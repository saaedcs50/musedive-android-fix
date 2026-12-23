// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.avatar

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class MusePixelTest {
    @Test fun overlayHasClearBackgroundAndOpaqueCharacter() {
        org.junit.Assume.assumeTrue(MusePixel.available)
        for (mode in listOf(MuseMode.IDLE, MuseMode.LISTENING, MuseMode.THINKING, MuseMode.SPEAKING)) {
            val pose = MusePose.still(MuseLook(mode))
            val pixels = IntArray(4096)
            assertTrue(MusePixel.render(MusePixel.Renderer.OVERLAY, pose, pixels))
            assertEquals(0, pixels.first())
            assertTrue(pixels.count { it == 0 } > 500)
            assertTrue(pixels.count { it ushr 24 == 255 } > 200)
            assertTrue(MusePixel.render(MusePixel.Renderer.LIVE, pose, pixels))
            assertTrue(pixels.all { it ushr 24 == 255 })
        }
    }

    @Test fun availabilityMatchesBuild() {
        val built = File(checkNotNull(System.getProperty(MusePixel.HOST_LIBRARY_PROPERTY))).isFile
        assertEquals(built, MusePixel.available)
        if (!built) {
            assertNull(MusePixel.accent(MuseMode.IDLE, false))
            assertNull(MuseStills.frame(MuseLook(MuseMode.IDLE), false))
        }
    }

    @Test fun sdkPaletteMatchesModeOrder() {
        org.junit.Assume.assumeTrue(MusePixel.available)
        val expected = listOf(0xa9c0ff, 0xa77dff, 0x5cb8ff, 0xe07bff, 0x6ff0bf, 0xff5c5c, 0x7c72d0)
        assertEquals(expected, MuseMode.entries.map { MusePixel.accent(it, false) })
        assertEquals(0xffb54d, MusePixel.accent(MuseMode.THINKING, true))
        assertEquals(0xa77dff, MusePixel.accent(MuseMode.IDLE, true))
    }

    @Test fun portraitsContainOpaqueArtAndLiveMouthMoves() {
        org.junit.Assume.assumeTrue(MusePixel.available)
        for (mode in MuseMode.entries) {
            val pixels = checkNotNull(MuseStills.frame(MuseLook(mode), false))
            assertTrue(pixels.all { it ushr 24 == 255 })
            assertTrue(mode.name, pixels.toSet().size > 2)
        }
        val pose = MusePose.still(MuseLook(MuseMode.SPEAKING))
        fun live(level: Float) = IntArray(4096).also {
            assertTrue(MusePixel.render(MusePixel.Renderer.LIVE, pose.copy(level = level), it))
        }
        assertFalse(live(0f).contentEquals(live(1f)))
    }
}
