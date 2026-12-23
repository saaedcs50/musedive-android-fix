// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.muse

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/** Protobuf helpers, envelopes, Noise chunking and control framing. */
class MuseWireTest {
    @Test
    fun varintsRoundTripAndMalformedOnesFail() {
        for (v in listOf(0L, 1L, 127L, 128L, 300L, Long.MAX_VALUE, -1L)) {
            assertEquals(v, ProtoReader(MuseProto.encodeVarint(v)).readVarint())
        }
        assertEquals(10, MuseProto.encodeVarint(-1L).size, "negative int32 values are ten bytes")
        assertContentEquals(byteArrayOf(0xAC.toByte(), 0x02), MuseProto.encodeVarint(300))
        assertFailsWith<MuseNoiseException.Proto> { ProtoReader(byteArrayOf(0x80.toByte())).readVarint() }
        val elevenBytes = ByteArray(10) { 0xFF.toByte() } + byteArrayOf(0x01)
        assertFailsWith<MuseNoiseException.Proto> { ProtoReader(elevenBytes).readVarint() }
        val tenthTooBig = ByteArray(9) { 0xFF.toByte() } + byteArrayOf(0x02)
        assertFailsWith<MuseNoiseException.Proto> { ProtoReader(tenthTooBig).readVarint() }
    }

    @Test
    fun keysWithReservedFieldsOrUnknownWireTypesFail() {
        assertFailsWith<MuseNoiseException.Proto> { ProtoReader(MuseProto.encodeVarint(0L shl 3)).readKey() }
        assertFailsWith<MuseNoiseException.Proto> { ProtoReader(MuseProto.encodeVarint(19000L shl 3)).readKey() }
        assertFailsWith<MuseNoiseException.Proto> { ProtoReader(MuseProto.encodeVarint((1L shl 3) or 3)).readKey() }
        assertEquals(19999 + 1 to 2, ProtoReader(MuseProto.encodeVarint((20000L shl 3) or 2)).readKey())
        val truncated = ProtoWriter().string(1, "hello").bytes().copyOf(4)
        assertFailsWith<MuseNoiseException.Proto> { MuseHeader.decode(truncated) }
        val badUtf8 = ProtoWriter().delimited(1, byteArrayOf(0xC3.toByte())).bytes()
        assertFailsWith<MuseNoiseException.Proto> { MuseHeader.decode(badUtf8) }
    }

    @Test
    fun envelopesRoundTripAndSkipUnknownFields() {
        val req = MuseApplicationRequest("POST", "/fs/upload", listOf(MuseHeader("content-type", "x")), "b".encodeToByteArray(), true)
        val back = MuseApplicationRequest.decode(req.encode() + ProtoWriter().varint(9, 7).bytes())
        assertEquals("POST", back.verb)
        assertEquals("/fs/upload", back.path)
        assertEquals(listOf(MuseHeader("content-type", "x")), back.headers)
        assertContentEquals("b".encodeToByteArray(), back.body)
        assertEquals(true, back.endBody)

        val resp = MuseApplicationResponse.decode(MuseApplicationResponse(-1, body = byteArrayOf(1), endBody = true).encode())
        assertEquals(-1, resp.status, "a negative status survives the sign extension")
        val tooBig = ProtoWriter().varint(1, 1L shl 40).bytes()
        assertFailsWith<MuseNoiseException.Proto> { MuseApplicationResponse.decode(tooBig) }

        val reset = MuseServiceFrame.decode(MuseServiceFrame(7, MuseServiceFrame.Payload.Reset(MuseReset(MuseResetCode.TIMEOUT, "slow"))).encode())
        assertEquals(7L, reset.streamId)
        assertEquals(MuseReset(MuseResetCode.TIMEOUT, "slow"), assertIs<MuseServiceFrame.Payload.Reset>(reset.payload).reset)
        assertFailsWith<MuseNoiseException.Proto> { MuseReset.decode(ProtoWriter().varint(1, 99).bytes()) }

        assertEquals(0, MuseServiceRequest(MuseServiceType.DAEMON, ByteArray(0)).encode().size, "defaults are not written")
        assertFailsWith<MuseNoiseException.Proto> { MuseServiceRequest.decode(ProtoWriter().varint(1, 4).bytes()) }
        assertFailsWith<MuseNoiseException.Proto> { MuseHeader.decode(ProtoWriter().varint(1, 4).bytes()) }
    }

    @Test
    fun noiseFramesSplitAndReassembleInAnyOrder() {
        val data = ByteArray(MuseNoiseFrame.MAX_CHUNK_PAYLOAD * 2 + 5) { it.toByte() }
        val frames = MuseNoiseFrame.split(data, chunkId = 42)
        assertEquals(3, frames.size)
        val decoder = MuseNoiseFrameDecoder()
        assertNull(decoder.decode(frames[2]))
        assertNull(decoder.decode(frames[0]))
        assertContentEquals(data, decoder.decode(frames[1]))
        assertContentEquals(ByteArray(0), MuseNoiseFrameDecoder().decode(MuseNoiseFrame.split(ByteArray(0)).single()))
        val untotalled = ProtoWriter().delimited(4, byteArrayOf(9)).bytes()
        assertContentEquals(byteArrayOf(9), MuseNoiseFrameDecoder().decode(untotalled), "no total_chunks means one chunk")
        assertFailsWith<MuseNoiseException.PayloadTooLarge> { MuseNoiseFrame.split(ByteArray(MuseNoiseFrame.MAX_CHUNK_PAYLOAD * 256 + 1)) }
    }

    @Test
    fun noiseFrameDecoderPoisonsOnDuplicatesAndBadTotals() {
        val frames = MuseNoiseFrame.split(ByteArray(MuseNoiseFrame.MAX_CHUNK_PAYLOAD + 1), chunkId = 1)
        val dup = MuseNoiseFrameDecoder()
        dup.decode(frames[0])
        assertFailsWith<MuseNoiseException.Protocol> { dup.decode(frames[0]) }
        assertFailsWith<MuseNoiseException.Poisoned> { dup.decode(frames[1]) }

        val zeroTotal = MuseNoiseFrame(1, 0, 0, byteArrayOf(1)).encode() + ProtoWriter().varint(3, 0).bytes()
        assertFailsWith<MuseNoiseException.Protocol> { MuseNoiseFrameDecoder().decode(zeroTotal) }
        assertFailsWith<MuseNoiseException.Protocol> { MuseNoiseFrameDecoder().decode(MuseNoiseFrame(1, 3, 3, byteArrayOf(1)).encode()) }
        assertFailsWith<MuseNoiseException.Protocol> { MuseNoiseFrameDecoder().decode(MuseNoiseFrame(1, 0, 257, byteArrayOf(1)).encode()) }
    }

    @Test
    fun noiseFrameDecoderLimitsPendingAssembliesAndExpiresOldOnes() {
        var now = 0L
        val decoder = MuseNoiseFrameDecoder { now }
        for (id in 1L..16L) assertNull(decoder.decode(MuseNoiseFrame(id, 0, 2, byteArrayOf(1)).encode()))
        now = 60_001
        assertNull(decoder.decode(MuseNoiseFrame(99, 0, 2, byteArrayOf(1)).encode()), "expired assemblies make room")

        val full = MuseNoiseFrameDecoder { 0 }
        for (id in 1L..16L) full.decode(MuseNoiseFrame(id, 0, 2, byteArrayOf(1)).encode())
        assertFailsWith<MuseNoiseException.Protocol> { full.decode(MuseNoiseFrame(17, 0, 2, byteArrayOf(1)).encode()) }
    }

    @Test
    fun controlFramingIsLittleEndianWithSortedKeys() {
        val framed = MuseControlFraming.encode(buildJsonObject {
            put("z", JsonPrimitive(1))
            put("a", buildJsonObject { put("y", JsonPrimitive(true)); put("b", JsonPrimitive("x")) })
        })
        val json = """{"a":{"b":"x","y":true},"z":1}"""
        assertContentEquals(byteArrayOf(json.length.toByte(), 0, 0, 0) + json.encodeToByteArray(), framed)

        val decoder = MuseControlDecoder()
        val two = framed + MuseControlFraming.encodeRaw("[1]".encodeToByteArray()) + MuseControlFraming.encodeRaw(ByteArray(0)) +
            MuseControlFraming.encodeRaw("""{"m":2}""".encodeToByteArray())
        assertEquals(emptyList(), decoder.feed(two.copyOf(3)))
        assertEquals(emptyList(), decoder.feed(two.copyOfRange(3, 10)))
        val got = decoder.feed(two.copyOfRange(10, two.size))
        assertEquals(listOf("1", "2"), got.map { (it["z"] ?: it["m"]).toString() }, "arrays and empty messages are skipped")

        val huge = byteArrayOf(0x01, 0x00, 0x40, 0x00)
        assertFailsWith<MuseNoiseException.PayloadTooLarge> { MuseControlDecoder().feed(huge) }
    }
}
