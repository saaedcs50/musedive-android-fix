// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.pairing

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RelayHandshakeTest {
    @Test
    fun exactCodePassesAndWrongCodeFails() {
        val out = ByteArrayOutputStream()
        RelayHandshake.present(out, "123456")
        assertTrue(RelayHandshake.verify(ByteArrayInputStream(out.toByteArray()), "123456"))
        assertFalse(RelayHandshake.verify(ByteArrayInputStream(out.toByteArray()), "123457"))
    }

    @Test
    fun garbageFails() {
        assertFalse(RelayHandshake.verify(ByteArrayInputStream(ByteArray(10)), "123456"))
    }

    @Test
    fun codesAreSixDigits() {
        repeat(100) {
            val code = RelayHandshake.newCode()
            assertEquals(6, code.length)
            assertTrue(RelayHandshake.isCode(code))
        }
        assertFalse(RelayHandshake.isCode("12345"))
        assertFalse(RelayHandshake.isCode("12345a"))
    }
}
