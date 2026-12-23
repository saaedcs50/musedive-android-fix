// Portions translated from the Muse Gadget SDK (linux/src/musegadget/link_client.py, commit 6a1630e),
// Copyright (c) Meta Platforms, Inc. and affiliates. Licensed under the Apache License, Version 2.0.
// Modified for MuseDive for Android. See NOTICE and THIRD_PARTY_NOTICES.md.
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.muse

import java.io.ByteArrayOutputStream
import kotlinx.serialization.json.JsonObject

/** Little-endian u32 length-prefixed JSON messages on `/api/gadget/control`. */
object MuseControlFraming {
    const val MAX_CONTROL_MESSAGE_BYTES = 256 * 1024
    const val MAX_INBOUND_MESSAGE_BYTES = 4 * 1024 * 1024

    fun encode(message: JsonObject): ByteArray = encodeRaw(MuseJson.sorted(message).encodeToByteArray())

    fun encodeRaw(json: ByteArray): ByteArray {
        val n = json.size
        return byteArrayOf(n.toByte(), (n ushr 8).toByte(), (n ushr 16).toByte(), (n ushr 24).toByte()) + json
    }
}

/** Splits the control stream back into JSON objects; a message that is not a JSON object is skipped. */
class MuseControlDecoder {
    private var buffer = ByteArrayOutputStream()

    fun feed(data: ByteArray): List<JsonObject> {
        buffer.write(data)
        var bytes = buffer.toByteArray()
        var start = 0
        val out = mutableListOf<JsonObject>()
        while (bytes.size - start >= 4) {
            val length = (bytes[start].toLong() and 0xFF) or
                ((bytes[start + 1].toLong() and 0xFF) shl 8) or
                ((bytes[start + 2].toLong() and 0xFF) shl 16) or
                ((bytes[start + 3].toLong() and 0xFF) shl 24)
            if (length > MuseControlFraming.MAX_INBOUND_MESSAGE_BYTES) {
                throw MuseNoiseException.PayloadTooLarge(length.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
            }
            if (bytes.size - start < 4 + length) break
            val raw = bytes.copyOfRange(start + 4, start + 4 + length.toInt())
            start += 4 + length.toInt()
            if (raw.isEmpty()) continue
            MuseJson.parseObject(raw)?.let(out::add)
        }
        if (start > 0) {
            bytes = bytes.copyOfRange(start, bytes.size)
            buffer = ByteArrayOutputStream().also { it.write(bytes) }
        }
        return out
    }
}
