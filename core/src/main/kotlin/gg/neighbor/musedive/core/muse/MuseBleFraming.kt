// Portions translated from the Muse Gadget SDK (linux/src/musegadget/ble_framing.py, commit 6a1630e),
// Copyright (c) Meta Platforms, Inc. and affiliates. Licensed under the Apache License, Version 2.0.
// Modified for MuseDive for Android. See NOTICE and THIRD_PARTY_NOTICES.md.
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.muse

import java.io.ByteArrayOutputStream

/** BLE chunks: `0xFE`, index, total, then the fragment. */
object MuseBleFraming {
    const val CHUNK_MAGIC: Byte = 0xFE.toByte()
    const val HEADER_BYTES = 3
    const val MAX_PACKET_BYTES = 160
    const val MAX_CHUNKS = 255
    const val MAX_MESSAGE_BYTES = 8192

    fun encodeChunks(data: ByteArray, mtu: Int = 23): List<ByteArray> {
        val notifyMax = minOf(if (mtu > 3) mtu - 3 else 20, MAX_PACKET_BYTES)
        val usable = maxOf(1, notifyMax - HEADER_BYTES)
        if (data.isEmpty()) return listOf(byteArrayOf(CHUNK_MAGIC, 0, 1))
        val total = (data.size + usable - 1) / usable
        if (total > MAX_CHUNKS) throw MusePairingException("error_payload_too_large")
        return (0 until total).map { i ->
            val start = i * usable
            val end = minOf(start + usable, data.size)
            byteArrayOf(CHUNK_MAGIC, i.toByte(), total.toByte()) + data.copyOfRange(start, end)
        }
    }
}

/**
 * Reassembles BLE chunks. A packet without the chunk header is a whole message on its own; out-of-order or
 * oversized input drops what was gathered.
 */
class MuseBleChunkAssembler(private val maxBytes: Int = MuseBleFraming.MAX_MESSAGE_BYTES) {
    private var buf = ByteArrayOutputStream()
    private var total = 0
    private var next = 0

    fun reset() {
        buf = ByteArrayOutputStream()
        total = 0
        next = 0
    }

    fun feed(packet: ByteArray): ByteArray? {
        if (packet.size < MuseBleFraming.HEADER_BYTES || packet[0] != MuseBleFraming.CHUNK_MAGIC) return packet
        val index = packet[1].toInt() and 0xFF
        val tot = packet[2].toInt() and 0xFF
        val fragment = packet.copyOfRange(MuseBleFraming.HEADER_BYTES, packet.size)
        if (tot == 0) {
            reset()
            return null
        }
        if (index == 0 || tot != total) {
            reset()
            total = tot
        }
        if (index != next || index >= total) {
            reset()
            return null
        }
        if (buf.size() + fragment.size > maxBytes) {
            reset()
            return null
        }
        buf.write(fragment)
        next = index + 1
        if (next < total) return null
        val message = buf.toByteArray()
        reset()
        return message
    }
}
