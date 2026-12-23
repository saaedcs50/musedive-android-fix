// Portions translated from the Muse Gadget SDK (linux/src/musegadget/noise/, commit 6a1630e),
// Copyright (c) Meta Platforms, Inc. and affiliates. Licensed under the Apache License, Version 2.0.
// Modified for MuseDive for Android. See NOTICE and THIRD_PARTY_NOTICES.md.
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.muse

import java.io.ByteArrayOutputStream

/** Minimal protobuf wire helpers. Varints carry unsigned 64-bit values in a [Long]. */
object MuseProto {
    const val WIRE_VARINT = 0
    const val WIRE_FIXED64 = 1
    const val WIRE_DELIMITED = 2
    const val WIRE_FIXED32 = 5

    fun encodeVarint(value: Long): ByteArray {
        val out = ByteArrayOutputStream(10)
        var v = value
        while (true) {
            val byte = (v and 0x7F).toInt()
            v = v ushr 7
            if (v != 0L) {
                out.write(byte or 0x80)
            } else {
                out.write(byte)
                return out.toByteArray()
            }
        }
    }
}

/** Builds one message; fields are appended in call order. */
class ProtoWriter {
    private val out = ByteArrayOutputStream()

    private fun key(field: Int, wireType: Int) = out.write(MuseProto.encodeVarint(((field shl 3) or wireType).toLong()))

    fun varint(field: Int, value: Long): ProtoWriter = apply {
        key(field, MuseProto.WIRE_VARINT)
        out.write(MuseProto.encodeVarint(value))
    }

    /** Negative int32 values are sign-extended to ten bytes, as protobuf requires. */
    fun int32(field: Int, value: Int): ProtoWriter = varint(field, value.toLong())

    fun bool(field: Int, value: Boolean): ProtoWriter = varint(field, if (value) 1 else 0)

    fun delimited(field: Int, payload: ByteArray): ProtoWriter = apply {
        key(field, MuseProto.WIRE_DELIMITED)
        out.write(MuseProto.encodeVarint(payload.size.toLong()))
        out.write(payload)
    }

    fun string(field: Int, value: String): ProtoWriter = delimited(field, value.encodeToByteArray())

    fun bytes(): ByteArray = out.toByteArray()
}

/** Reads one message with an explicit cursor (the Swift port's `inout offset`). */
class ProtoReader(private val data: ByteArray) {
    var offset = 0
        private set

    val hasMore: Boolean get() = offset < data.size

    fun readVarint(): Long {
        var value = 0L
        var shift = 0
        for (i in 0 until 10) {
            if (offset >= data.size) throw MuseNoiseException.Proto("truncated varint")
            val byte = data[offset++].toInt() and 0xFF
            if (i == 9 && (byte and 0xFE) != 0) throw MuseNoiseException.Proto("malformed varint")
            value = value or ((byte and 0x7F).toLong() shl shift)
            if (byte and 0x80 == 0) return value
            shift += 7
        }
        throw MuseNoiseException.Proto("malformed varint")
    }

    /** Returns (field, wire type); rejects reserved field numbers and wire types the SDK never sends. */
    fun readKey(): Pair<Int, Int> {
        val key = readVarint()
        val field = key ushr 3
        val wire = (key and 0x07).toInt()
        if (field <= 0 || field > (1L shl 29) - 1 || field in 19000L..19999L) {
            throw MuseNoiseException.Proto("invalid field number $field")
        }
        if (wire != MuseProto.WIRE_VARINT && wire != MuseProto.WIRE_FIXED64 &&
            wire != MuseProto.WIRE_DELIMITED && wire != MuseProto.WIRE_FIXED32
        ) {
            throw MuseNoiseException.Proto("invalid wire type $wire")
        }
        return field.toInt() to wire
    }

    fun readDelimited(): ByteArray {
        val length = readVarint()
        val remaining = (data.size - offset).toLong()
        if (length < 0 || length > remaining) throw MuseNoiseException.Proto("truncated delimited field")
        val start = offset
        offset += length.toInt()
        return data.copyOfRange(start, offset)
    }

    fun readString(): String = try {
        readDelimited().decodeToString(throwOnInvalidSequence = true)
    } catch (e: CharacterCodingException) {
        throw MuseNoiseException.Proto("invalid utf-8 string")
    }

    fun readBool(): Boolean = readVarint() != 0L

    /** A varint that must fit a signed 32-bit field. */
    fun readInt32(what: String): Int {
        val raw = readVarint()
        if (raw < Int.MIN_VALUE || raw > Int.MAX_VALUE) throw MuseNoiseException.Proto("$what range")
        return raw.toInt()
    }

    /** A varint that must fit an unsigned 32-bit field. */
    fun readUInt32(what: String): Long {
        val raw = readVarint()
        if (raw < 0 || raw > 0xFFFF_FFFFL) throw MuseNoiseException.Proto("$what range")
        return raw
    }

    fun skip(wireType: Int) {
        when (wireType) {
            MuseProto.WIRE_VARINT -> readVarint()
            MuseProto.WIRE_FIXED64 -> skipBytes(8, "fixed64")
            MuseProto.WIRE_DELIMITED -> readDelimited()
            MuseProto.WIRE_FIXED32 -> skipBytes(4, "fixed32")
            else -> throw MuseNoiseException.Proto("invalid wire type")
        }
    }

    private fun skipBytes(count: Int, what: String) {
        if (offset + count > data.size) throw MuseNoiseException.Proto("truncated $what")
        offset += count
    }

    /** Fails with the field's name when it arrives with the wrong wire type. */
    fun expect(wire: Int, wanted: Int, name: String) {
        if (wire != wanted) throw MuseNoiseException.Proto(name)
    }
}
