// Portions translated from the Muse Gadget SDK (linux/src/musegadget/noise/, commit 6a1630e),
// Copyright (c) Meta Platforms, Inc. and affiliates. Licensed under the Apache License, Version 2.0.
// Modified for MuseDive for Android. See NOTICE and THIRD_PARTY_NOTICES.md.
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.muse

import gg.neighbor.musedive.core.muse.MuseProto.WIRE_DELIMITED
import gg.neighbor.musedive.core.muse.MuseProto.WIRE_VARINT
import java.io.ByteArrayOutputStream
import kotlin.random.Random

/** One chunk of a message as it travels inside a Noise transport message. u32 fields are kept in a [Long]. */
class MuseNoiseFrame(val chunkId: Long, val chunkIndex: Long, val totalChunks: Long, val payload: ByteArray) {
    fun encode(): ByteArray = ProtoWriter().apply {
        if (chunkId != 0L) varint(1, chunkId)
        if (chunkIndex != 0L) varint(2, chunkIndex)
        if (totalChunks != 0L) varint(3, totalChunks)
        if (payload.isNotEmpty()) delimited(4, payload)
    }.bytes()

    companion object {
        const val MAX_CHUNK_PAYLOAD = 65489
        const val MAX_TOTAL_CHUNKS = 256
        const val MAX_ASSEMBLY_BYTES = 16 * 1024 * 1024
        const val MAX_PENDING_ASSEMBLIES = 16
        const val ASSEMBLY_EXPIRY_MS = 60_000L

        /** A frame without `total_chunks` is a whole message, so the field defaults to 1. */
        fun decode(data: ByteArray): MuseNoiseFrame {
            var chunkId = 0L
            var chunkIndex = 0L
            var totalChunks = 1L
            var payload = ByteArray(0)
            val r = ProtoReader(data)
            while (r.hasMore) {
                val (f, w) = r.readKey()
                when (f) {
                    1 -> { r.expect(w, WIRE_VARINT, "NoiseFrame.chunk_id"); chunkId = r.readVarint() }
                    2 -> { r.expect(w, WIRE_VARINT, "NoiseFrame.chunk_index"); chunkIndex = r.readUInt32("chunk_index") }
                    3 -> { r.expect(w, WIRE_VARINT, "NoiseFrame.total_chunks"); totalChunks = r.readUInt32("total_chunks") }
                    4 -> { r.expect(w, WIRE_DELIMITED, "NoiseFrame.payload"); payload = r.readDelimited() }
                    else -> r.skip(w)
                }
            }
            return MuseNoiseFrame(chunkId, chunkIndex, totalChunks, payload)
        }

        fun split(data: ByteArray, chunkId: Long = Random.nextLong()): List<ByteArray> {
            if (data.isEmpty()) return listOf(MuseNoiseFrame(chunkId, 0, 1, ByteArray(0)).encode())
            val total = (data.size + MAX_CHUNK_PAYLOAD - 1) / MAX_CHUNK_PAYLOAD
            if (total > MAX_TOTAL_CHUNKS) throw MuseNoiseException.PayloadTooLarge(data.size)
            return (0 until total).map { i ->
                val start = i * MAX_CHUNK_PAYLOAD
                val end = minOf(start + MAX_CHUNK_PAYLOAD, data.size)
                MuseNoiseFrame(chunkId, i.toLong(), total.toLong(), data.copyOfRange(start, end)).encode()
            }
        }
    }
}

/**
 * Reassembles chunked messages. Any error poisons the decoder for good, as in the SDK: the link is torn down and
 * a fresh session starts. [nowMs] is injected so tests can age assemblies.
 */
class MuseNoiseFrameDecoder(private val nowMs: () -> Long = { System.nanoTime() / 1_000_000 }) {
    private class Assembly(val total: Long, val createdAt: Long) {
        val chunks = HashMap<Long, ByteArray>()
        var totalBytes = 0
    }

    private val pending = HashMap<Long, Assembly>()
    private var poisoned = false

    /** The whole message once its last chunk arrives, else null. */
    fun decode(frameBytes: ByteArray): ByteArray? {
        if (poisoned) throw MuseNoiseException.Poisoned()
        try {
            return assemble(MuseNoiseFrame.decode(frameBytes))
        } catch (e: Exception) {
            poisoned = true
            throw e
        }
    }

    private fun assemble(frame: MuseNoiseFrame): ByteArray? {
        if (frame.totalChunks < 1 || frame.totalChunks > MuseNoiseFrame.MAX_TOTAL_CHUNKS) {
            throw MuseNoiseException.Protocol("invalid totalChunks ${frame.totalChunks}")
        }
        if (frame.chunkIndex >= frame.totalChunks) throw MuseNoiseException.Protocol("chunkIndex out of range")
        if (frame.payload.size > MuseNoiseFrame.MAX_CHUNK_PAYLOAD) {
            throw MuseNoiseException.PayloadTooLarge(frame.payload.size)
        }
        val now = nowMs()
        pending.entries.removeAll { now - it.value.createdAt > MuseNoiseFrame.ASSEMBLY_EXPIRY_MS }

        val assembly = pending[frame.chunkId] ?: run {
            if (pending.size >= MuseNoiseFrame.MAX_PENDING_ASSEMBLIES) {
                throw MuseNoiseException.Protocol("too many pending noise assemblies")
            }
            Assembly(frame.totalChunks, now)
        }
        if (assembly.total != frame.totalChunks) {
            pending.remove(frame.chunkId)
            throw MuseNoiseException.Protocol("inconsistent totalChunks")
        }
        if (assembly.chunks.containsKey(frame.chunkIndex)) {
            pending.remove(frame.chunkId)
            throw MuseNoiseException.Protocol("duplicate chunkIndex")
        }
        assembly.totalBytes += frame.payload.size
        if (assembly.totalBytes > MuseNoiseFrame.MAX_ASSEMBLY_BYTES) {
            pending.remove(frame.chunkId)
            throw MuseNoiseException.PayloadTooLarge(assembly.totalBytes)
        }
        assembly.chunks[frame.chunkIndex] = frame.payload
        if (assembly.chunks.size < assembly.total) {
            pending[frame.chunkId] = assembly
            return null
        }
        pending.remove(frame.chunkId)
        val out = ByteArrayOutputStream(assembly.totalBytes)
        for (i in 0 until assembly.total) out.write(assembly.chunks.getValue(i))
        return out.toByteArray()
    }
}
