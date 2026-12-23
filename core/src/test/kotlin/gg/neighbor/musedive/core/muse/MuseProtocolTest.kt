// Test vectors copied from the Muse Gadget SDK (link_pairing_v5.json, vm-select-v1.json, commit 6a1630e),
// Copyright (c) Meta Platforms, Inc. and affiliates. Licensed under the Apache License, Version 2.0.
// Ported from MuseDive for iPhone's Tests/MuseProtocolTests.swift. See NOTICE and THIRD_PARTY_NOTICES.md.
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.muse

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

class MuseProtocolTest {
    private val mobilePub = "BGsX0fLhLEJH-Lzm5WOkQPJ3A32BLeszoPShOUXYmMKWT-NC4v4af5uO5-tKfA-eFivOM1drMV7Oy7ZAaDe_UfU"
    private val mobileNonce = "AAECAwQFBgcICQoLDA0ODw"
    private val deviceNonce = MuseBase64Url.decode("EBESExQVFhcYGRobHB0eHw")

    private fun vectorSession() = MusePairingSession(
        nodeId = "homelink-000001",
        deviceId = "hatch-link:02:00:00:00:00:01",
        mac = "02:00:00:00:00:01",
        firmwareVersion = "1.0.0",
        sdkToken = "mgst_testtoken",
    )

    private fun hello(version: Any = 5) = buildJsonObject {
        put("action", JsonPrimitive("pairing_client_hello"))
        when (version) {
            is Int -> put("version", JsonPrimitive(version))
            is Boolean -> put("version", JsonPrimitive(version))
            else -> put("version", JsonPrimitive(version.toString()))
        }
        put("pairing_auth", JsonPrimitive("none"))
        put("pairing_policy", JsonPrimitive("confirm_app"))
        put("mobile_pub", JsonPrimitive(mobilePub))
        put("mobile_nonce", JsonPrimitive(mobileNonce))
    }

    private val devicePriv = P256KeyPair.fromPrivateScalar(hex("0000000000000000000000000000000000000000000000000000000000000002"))

    private val clientFinished = buildJsonObject {
        put("type", JsonPrimitive("pairing_encrypted"))
        put("session_id", JsonPrimitive("z0eNLGw5mczvD4a1F2ubSQ"))
        put("counter", JsonPrimitive("0"))
        put("ciphertext", JsonPrimitive("uwNX3KEkix5T6nWce3s2SKPPh-5E31x-UIHFSK6MpMUg562B"))
        put("tag", JsonPrimitive("zT4kU6XK-rM7rvt3VEITLg"))
    }

    @Test
    fun pairingV5CommunityAppVector() {
        val session = vectorSession()
        val ready = session.handleHello(hello(), devicePriv, deviceNonce)
        assertEquals("BHzyexiNA09-ilI4AwS1GsPAiWnid_IbNaYLSPxHZpl4B3dVENuO0EApPZrGn3Qw27p9reY86YIpngS3nSJ4c9E", ready.string("device_pub"))
        assertEquals("18Rs196tzddPGuj18pZ8rWObWYpwoDUIwocjnUASj_0", ready.string("transcript_hash"))
        assertEquals("z0eNLGw5mczvD4a1F2ubSQ", ready.string("session_id"))
        assertEquals("pairing_ready", ready.string("type"))

        val keys = MusePairingSession.deriveSessionKeys(
            ecdhSecret = hex("7cf27b188d034f7e8a52380304b51ac3c08969e277f21b35a60b48fc47669978"),
            mobileNonce = MuseBase64Url.decode(mobileNonce),
            deviceNonce = deviceNonce,
            transcriptHash = MuseBase64Url.decode("18Rs196tzddPGuj18pZ8rWObWYpwoDUIwocjnUASj_0"),
        )
        assertEquals("ee25e7f1eb3c05cc8465634e5f634deed858862b1c4c35fa434dc926f7facaeb", keys.mobileTx.toHex())
        assertEquals("9abb2954b05e2f5f7112e9bfd41fd970602e27ed07453c1cff51f575de5d0b4e", keys.mobileRx.toHex())

        val decrypted = session.decrypt(clientFinished)
        assertEquals("{\"action\":\"pairing_client_finished\"}", decrypted)
        assertTrue(session.handleClientFinished(MuseJson.parseObject(decrypted)!!))
        assertTrue(session.isConfirmed)

        val confirmed = assertNotNull(session.encryptStatus("pairing_confirmed"))
        val ct = MuseBase64Url.decode(confirmed.string("ciphertext"))
        val tag = MuseBase64Url.decode(confirmed.string("tag"))
        val plain = MuseCrypto.aesGcmOpen(keys.mobileRx, MusePairingSession.recordNonce(1, 0), ct + tag,
            MusePairingSession.recordAad("z0eNLGw5mczvD4a1F2ubSQ", 1, 0))
        val obj = MuseJson.parseObject(plain)!!
        assertEquals("pairing_confirmed", obj.string("status"))
        assertEquals("mgst_testtoken", obj.string("sdk_token"))
        assertEquals("0", confirmed.string("counter"))
        assertEquals("1", session.encryptStatus("wifi_connected")!!.string("counter"), "device counter counts up")
    }

    @Test
    fun ecdhOfTheVectorKeysMatchesTheSdk() {
        assertEquals("7cf27b188d034f7e8a52380304b51ac3c08969e277f21b35a60b48fc47669978",
            devicePriv.agree(MuseBase64Url.decode(mobilePub)).toHex())
    }

    @Test
    fun helloIsRefusedUnlessItIsVersion5CommunityConfirmApp() {
        for (bad in listOf<Any>(4, true, "5")) {
            val e = assertFailsWith<MusePairingException> { vectorSession().handleHello(hello(bad), devicePriv, deviceNonce) }
            assertEquals("error_pairing_invalid_hello", e.status)
        }
        val shortKey = JsonObject(hello() + ("mobile_pub" to JsonPrimitive(mobilePub.dropLast(4))))
        assertFailsWith<MusePairingException> { vectorSession().handleHello(shortKey, devicePriv, deviceNonce) }
        val padded = JsonObject(hello() + ("mobile_nonce" to JsonPrimitive("$mobileNonce==")))
        assertFailsWith<MusePairingException> { vectorSession().handleHello(padded, devicePriv, deviceNonce) }
        val offCurve = MuseBase64Url.decode(mobilePub).also { it[64] = (it[64] + 1).toByte() }
        val bogus = JsonObject(hello() + ("mobile_pub" to JsonPrimitive(MuseBase64Url.encode(offCurve))))
        assertFailsWith<MusePairingException> { vectorSession().handleHello(bogus, devicePriv, deviceNonce) }
    }

    @Test
    fun recordsOutOfOrderOrTamperedResetTheSession() {
        val replay = vectorSession()
        replay.handleHello(hello(), devicePriv, deviceNonce)
        replay.decrypt(clientFinished)
        assertFailsWith<MusePairingException> { replay.decrypt(clientFinished) }
        assertEquals(MusePairingSession.State.IDLE, replay.state, "a replayed counter resets")

        val tampered = vectorSession()
        tampered.handleHello(hello(), devicePriv, deviceNonce)
        val badTag = JsonObject(clientFinished + ("tag" to JsonPrimitive("AT4kU6XK-rM7rvt3VEITLg")))
        assertFailsWith<MusePairingException> { tampered.decrypt(badTag) }
        assertNull(tampered.encryptStatus("x"), "nothing is sealed after a reset")

        val early = vectorSession()
        assertFalse(early.handleClientFinished(MuseJson.parseObject("{\"action\":\"pairing_client_finished\"}")!!))
        assertFalse(early.markProvisioning(), "no provisioning before confirmation")
    }

    @Test
    fun bleChunkFramingRoundTrip() {
        val payload = ByteArray(400) { (it and 0xFF).toByte() }
        val chunks = MuseBleFraming.encodeChunks(payload, mtu = 23)
        assertTrue(chunks.size > 10, "multiple chunks at mtu 23")
        assertTrue(chunks.all { it.size <= 20 })
        val asm = MuseBleChunkAssembler()
        var result: ByteArray? = null
        for (pkt in chunks) result = asm.feed(pkt)
        assertContentEquals(payload, result)

        assertContentEquals(byteArrayOf(0xFE.toByte(), 0, 1), MuseBleFraming.encodeChunks(ByteArray(0)).single())
        assertContentEquals("{}".encodeToByteArray(), asm.feed("{}".encodeToByteArray()), "an unframed write is a whole message")
        assertNull(asm.feed(chunks[1]), "a chunk out of order drops the message")
        assertFailsWith<MusePairingException> { MuseBleFraming.encodeChunks(ByteArray(255 * 17 + 1), mtu = 23) }
    }

    @Test
    fun vmSelectionVectors() {
        val vms = listOf(
            MuseVm("default", "Primary", "wss://default.example/", "t1", true),
            MuseVm("", "Kitchen", "wss://vm-two.example/", "t2", false),
        )
        val sel1 = MuseVmSelector.select(vms, "vm-two")
        assertEquals("Kitchen", sel1?.first?.vmName, "vm-select url label match")
        assertEquals("vm-two", sel1?.second)
        val sel2 = MuseVmSelector.select(vms, "Kitchen")
        assertEquals("Primary", sel2?.first?.vmName, "vm name is not id")
        assertEquals("default", sel2?.second, "vm fallback to default")
        assertEquals("Primary", MuseVmSelector.select(vms, "gone")?.first?.vmName)
        assertNull(MuseVmSelector.select(listOf(MuseVm("", "x", "wss://bad_label.example/", "t", true)), ""))
        assertEquals("", MuseVmSelector.sanitizePreferredVm("has space"))
        assertEquals("", MuseVmSelector.sanitizePreferredVm("x".repeat(65)))
        assertEquals("vm-1", MuseVmSelector.sanitizePreferredVm("vm-1"))
    }

    @Test
    fun noiseHandshakeTransportAndControlRoundTrip() {
        val initiator = MuseNoiseXXInitiator()
        val responder = MuseNoiseXXResponder()
        initiator.initialize()
        responder.initialize()
        val msg1 = initiator.writeMessage1()
        assertEquals(32, msg1.size, "message 1 is the ephemeral key alone")
        responder.readMessage1(msg1)
        val msg2 = responder.writeMessage2("hi-gadget".encodeToByteArray())
        assertEquals("hi-gadget", initiator.readMessage2(msg2).decodeToString())
        responder.readMessage3(initiator.writeMessage3())
        assertContentEquals(initiator.handshakeHash, responder.handshakeHash)

        val (iSend, iRecv) = initiator.split()
        val (rSend, rRecv) = responder.split()
        val client = MuseNoiseTransport(iSend, iRecv)

        val opened = client.startStreamRequest("POST", "/api/gadget/control", MuseServiceType.GADGET)
        assertEquals(1L, opened.streamId, "first stream id is 1")
        assertEquals(1, opened.frames.size)
        val assembled = MuseNoiseFrameDecoder().decode(rRecv.decrypt(ByteArray(0), opened.frames[0]))!!
        val svcReq = MuseServiceRequest.decode(assembled)
        assertEquals(MuseServiceType.GADGET, svcReq.service)
        val sf = MuseServiceFrame.decode(svcReq.payload)
        assertEquals(1L, sf.streamId)
        val appReq = assertIs<MuseServiceFrame.Payload.Request>(sf.payload).request
        assertEquals("POST", appReq.verb)
        assertEquals("/api/gadget/control", appReq.path)
        assertFalse(appReq.endBody, "stream open")

        val big = MuseControlFraming.encode(buildJsonObject {
            put("method", JsonPrimitive("link.result"))
            put("id", JsonPrimitive("inv1"))
            put("ok", JsonPrimitive(true))
            put("payload", buildJsonObject { put("data", JsonPrimitive("A".repeat(80_000))) })
        })
        assertEquals(2, client.encryptBodyChunk(opened.streamId, big, MuseServiceType.GADGET).size, "80 KB splits into 2 Noise chunks")

        val invoke = MuseControlFraming.encode(buildJsonObject {
            put("method", JsonPrimitive("link.invoke"))
            put("id", JsonPrimitive("inv-9"))
            put("command", JsonPrimitive("phone.screen"))
            put("params", JsonObject(emptyMap()))
        })
        val resp = MuseServiceFrame(opened.streamId, MuseServiceFrame.Payload.Response(MuseApplicationResponse(200, body = invoke)))
        val wire = MuseNoiseFrame.split(MuseServiceResponse(resp.encode()).encode()).map { rSend.encrypt(ByteArray(0), it) }
        var decoded: MuseServiceFrame? = null
        for (w in wire) decoded = client.decryptFrame(w)
        val appResp = assertIs<MuseServiceFrame.Payload.Response>(decoded?.payload).response
        assertEquals(200, appResp.status)
        val msgs = MuseControlDecoder().feed(appResp.body)
        assertEquals(1, msgs.size)
        assertEquals("link.invoke", msgs[0].string("method"))
        assertEquals("phone.screen", msgs[0].string("command"))
    }

    @Test
    fun transportRejectsRequestsFromTheServerAndStaysDead() {
        val (client, rSend) = connectedPair()
        val req = MuseServiceFrame(5, MuseServiceFrame.Payload.Request(MuseApplicationRequest("GET", "/x")))
        val wire = MuseNoiseFrame.split(MuseServiceResponse(req.encode()).encode()).map { rSend.encrypt(ByteArray(0), it) }
        assertFailsWith<MuseNoiseException.Protocol> { client.decryptFrame(wire.single()) }
        assertFailsWith<MuseNoiseException.Poisoned> { client.encryptReset(1) }
    }

    private fun connectedPair(): Pair<MuseNoiseTransport, MuseCipherState> {
        val initiator = MuseNoiseXXInitiator()
        val responder = MuseNoiseXXResponder()
        initiator.initialize()
        responder.initialize()
        responder.readMessage1(initiator.writeMessage1())
        initiator.readMessage2(responder.writeMessage2())
        responder.readMessage3(initiator.writeMessage3())
        val (iSend, iRecv) = initiator.split()
        return MuseNoiseTransport(iSend, iRecv) to responder.split().first
    }
}
