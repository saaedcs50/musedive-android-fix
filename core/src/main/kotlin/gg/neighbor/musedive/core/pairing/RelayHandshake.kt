// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.pairing

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * The borrowed-phone relay connects over the local network, so unlike the USB Mac pipe it must prove the
 * owner sent it: the host phone shows a one-time six-digit code and the relay presents it before any
 * pairing packet flows. The code never leaves the two phones and dies with the setup window.
 */
object RelayHandshake {
    private const val MAGIC = 0x4d445231 // "MDR1"
    const val CODE_DIGITS = 6
    const val MAX_ATTEMPTS = 5

    fun newCode(random: SecureRandom = SecureRandom()): String =
        (random.nextInt(900_000) + 100_000).toString()

    fun isCode(value: String): Boolean = value.length == CODE_DIGITS && value.all { it.isDigit() }

    /** Relay side: present the code, then wait for the host's MD01 stream header. */
    fun present(output: OutputStream, code: String) {
        require(isCode(code)) { "relay code" }
        val writer = DataOutputStream(output)
        writer.writeInt(MAGIC)
        writer.write(code.toByteArray(Charsets.US_ASCII))
        writer.flush()
    }

    /** Host side: true only for the exact code; anything else ends the attempt. */
    fun verify(input: InputStream, expected: String): Boolean {
        val reader = DataInputStream(input)
        if (reader.readInt() != MAGIC) return false
        val presented = ByteArray(CODE_DIGITS).also { reader.readFully(it) }
        return MessageDigest.isEqual(presented, expected.toByteArray(Charsets.US_ASCII))
    }
}
