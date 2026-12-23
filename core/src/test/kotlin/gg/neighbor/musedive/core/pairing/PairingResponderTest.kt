// Test vectors copied from the Muse Gadget SDK (link_pairing_v5.json, commit 6a1630e),
// Copyright (c) Meta Platforms, Inc. and affiliates. Licensed under the Apache License, Version 2.0.
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.pairing

import gg.neighbor.musedive.core.muse.MuseBase64Url
import gg.neighbor.musedive.core.muse.MuseBleFraming
import gg.neighbor.musedive.core.muse.MuseCrypto
import gg.neighbor.musedive.core.muse.MuseJson
import gg.neighbor.musedive.core.muse.MusePairingSession
import gg.neighbor.musedive.core.muse.P256KeyPair
import gg.neighbor.musedive.core.muse.hex
import gg.neighbor.musedive.core.muse.string
import gg.neighbor.musedive.core.pairing.PairingResponder.Outgoing
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/** The Muse app's side is played by the test with the v5 vector's keys; all tokens are fake. */
class PairingResponderTest {
    private val sessionId = "z0eNLGw5mczvD4a1F2ubSQ"
    private val mobileTx = hex("ee25e7f1eb3c05cc8465634e5f634deed858862b1c4c35fa434dc926f7facaeb")
    private val mobileRx = hex("9abb2954b05e2f5f7112e9bfd41fd970602e27ed07453c1cff51f575de5d0b4e")

    private fun responder() = PairingResponder(
        MusePairingSession("homelink-000001", "hatch-link:02:00:00:00:00:01", "02:00:00:00:00:01", "1.0.0", "mgst_testtoken"),
        sdkToken = "mgst_testtoken",
        deviceKey = { P256KeyPair.fromPrivateScalar(hex("0000000000000000000000000000000000000000000000000000000000000002")) },
        deviceNonce = { MuseBase64Url.decode("EBESExQVFhcYGRobHB0eHw") },
    )

    private val hello = buildJsonObject {
        put("action", JsonPrimitive("pairing_client_hello"))
        put("version", JsonPrimitive(5))
        put("pairing_auth", JsonPrimitive("none"))
        put("pairing_policy", JsonPrimitive("confirm_app"))
        put("mobile_pub", JsonPrimitive("BGsX0fLhLEJH-Lzm5WOkQPJ3A32BLeszoPShOUXYmMKWT-NC4v4af5uO5-tKfA-eFivOM1drMV7Oy7ZAaDe_UfU"))
        put("mobile_nonce", JsonPrimitive("AAECAwQFBgcICQoLDA0ODw"))
    }

    /** Writes a message the way the Muse app does: chunked at the BLE MTU, one write per chunk. */
    private fun PairingResponder.write(message: JsonObject): PairingResponder.Step {
        val chunks = MuseBleFraming.encodeChunks(MuseJson.sorted(message).encodeToByteArray(), mtu = 185)
        chunks.dropLast(1).forEach { assertTrue(receive(it).outgoing.isEmpty()) }
        return receive(chunks.last())
    }

    private fun sealed(counter: Long, plaintext: String): JsonObject {
        val box = MuseCrypto.aesGcmSeal(mobileTx, MusePairingSession.recordNonce(0, counter), plaintext.encodeToByteArray(),
            MusePairingSession.recordAad(sessionId, 0, counter))
        return buildJsonObject {
            put("action", JsonPrimitive("pairing_encrypted"))
            put("session_id", JsonPrimitive(sessionId))
            put("counter", JsonPrimitive(counter.toString()))
            put("ciphertext", JsonPrimitive(MuseBase64Url.encode(box.copyOfRange(0, box.size - 16))))
            put("tag", JsonPrimitive(MuseBase64Url.encode(box.copyOfRange(box.size - 16, box.size))))
        }
    }

    private fun opened(out: Outgoing): JsonObject {
        val env = assertIs<Outgoing.Json>(out).message
        val counter = env.string("counter")!!.toLong()
        val box = MuseBase64Url.decode(env.string("ciphertext")) + MuseBase64Url.decode(env.string("tag"))
        return MuseJson.parseObject(MuseCrypto.aesGcmOpen(mobileRx, MusePairingSession.recordNonce(1, counter), box,
            MusePairingSession.recordAad(sessionId, 1, counter)))!!
    }

    private fun PairingResponder.confirmed(): PairingResponder {
        val ready = assertIs<Outgoing.Json>(write(hello).outgoing.single()).message
        assertEquals(sessionId, ready.string("session_id"))
        val confirm = write(sealed(0, """{"action":"pairing_client_finished"}""")).outgoing.single()
        assertEquals("pairing_confirmed", opened(confirm).string("status"))
        assertEquals("mgst_testtoken", opened(confirm).string("sdk_token"), "the Muse app learns the gadget's SDK token")
        return this
    }

    private val provision = """{"action":"provision_v2","ssid":"","password":"","access_token":"fake-access","refresh_token":"fake-refresh",""" +
        """"token_type":"device","api_url_v2":"https://api.muse.ai","noise_host":"hatch.metaaivm.com","preferred_vm_id":"vm-1","username":"u"}"""

    @Test
    fun macRelayProvisionsOnlyAfterConfirmationAndVerification() = kotlinx.coroutines.runBlocking {
        for (verdict in MacRelay.Result.entries) {
            val input = java.io.ByteArrayOutputStream()
            java.io.DataOutputStream(input).use { wire ->
                wire.writeShort(0)
                for (msg in listOf(hello, sealed(0, """{"action":"pairing_client_finished"}"""), sealed(1, provision))) {
                    for (chunk in MuseBleFraming.encodeChunks(MuseJson.sorted(msg).encodeToByteArray(), 80)) {
                        wire.writeShort(chunk.size)
                        wire.writeShort(77)
                        wire.write(chunk)
                    }
                }
            }
            val output = java.io.ByteArrayOutputStream()
            val peer = responder()
            var verified = 0
            val result = MacRelay(peer).serve(input.toByteArray().inputStream(), output, {}) {
                assertTrue(peer.session.isConfirmed)
                assertEquals("fake-access", it.accessToken)
                verified++
                verdict
            }
            assertEquals(1, verified)
            assertEquals(verdict, result)
            assertEquals(verdict == MacRelay.Result.SAVED, peer.completed)
            val bytes = output.toByteArray()
            assertFalse(bytes.decodeToString().contains("mgst_"))
            assertEquals(if (peer.completed) 0 else -1, bytes.last().toInt())
        }
    }

    @Test
    fun aWholePairingWithTheMuseApp() {
        val r = responder().confirmed()
        val scan = opened(r.write(sealed(1, """{"action":"wifi_scan"}""")).outgoing.single())
        assertEquals("wifi_scan_result", scan.string("type"))

        val step = r.write(sealed(2, provision))
        assertEquals(listOf("wifi_connecting", "wifi_connected"), step.outgoing.map { opened(it).string("status") })
        val record = assertNotNull(step.provisioned)
        assertEquals("homelink-000001", record.nodeId)
        assertEquals("fake-access", record.accessToken)
        assertEquals("vm-1", record.preferredVmId)
        assertEquals("mgst_testtoken", record.sdkToken)
        assertEquals("auth_ok", opened(r.verified(true).single()).string("status"))
        assertTrue(r.completed)
        r.disconnected()
        assertTrue(r.session.isConfirmed, "a finished pairing is not undone by the disconnect that follows")
    }

    @Test
    fun sensitiveActionsNeedEncryptionAndConfirmation() {
        val r = responder()
        assertEquals(Outgoing.RawStatus("error_encryption_required"), r.write(MuseJson.parseObject(provision)!!).outgoing.single())
        val info = assertIs<Outgoing.Json>(r.write(buildJsonObject { put("action", JsonPrimitive("get_device_info")) }).outgoing.single()).message
        assertEquals("device_info", info.string("type"))
        assertEquals("confirm_app", info.string("pairing_policy"))

        r.write(hello)
        assertTrue(r.write(MuseJson.parseObject(provision)!!).outgoing.isEmpty(), "plaintext is ignored once pairing started")
        assertEquals("error_pairing_confirm_required", opened(r.write(sealed(0, provision)).outgoing.single()).string("status"))
    }

    @Test
    fun badProvisioningIsRefused() {
        val r = responder().confirmed()
        assertEquals("error_invalid_host",
            opened(r.write(sealed(1, provision.replace("hatch.metaaivm.com", "evil.example"))).outgoing.single()).string("status"))
        assertEquals("error_missing_credentials",
            opened(r.write(sealed(2, provision.replace("\"device\"", "\"user\""))).outgoing.single()).string("status"))
        val step = r.write(sealed(3, provision))
        assertNotNull(step.provisioned)
        assertEquals("error_auth_failed", opened(r.verified(false).single()).string("status"))
    }

    @Test
    fun garbageAndABadHelloAnswerRawStatuses() {
        val r = responder()
        assertEquals(Outgoing.RawStatus("error_invalid_command"), r.receive("not json".encodeToByteArray()).outgoing.single())
        val badHello = JsonObject(hello + ("version" to JsonPrimitive(4)))
        assertEquals(Outgoing.RawStatus("error_pairing_invalid_hello"), r.write(badHello).outgoing.single())
        assertNull(r.write(buildJsonObject { put("action", JsonPrimitive("dance")) }).provisioned)
    }

    @Test
    fun freshIdentitiesLookLikeTheMacScripts() {
        val s = PairingResponder.newSession("mgst_fake", "0.1.0", Random(7))
        assertTrue(Regex("gadget-[0-9a-f]{6}").matches(s.nodeId))
        assertTrue(Regex("02:ad:70:[0-9a-f]{2}:[0-9a-f]{2}:[0-9a-f]{2}").matches(s.mac))
        assertEquals("hatch-link:${s.mac}", s.deviceId)
        assertEquals(s.nodeId.removePrefix("gadget-"), s.mac.removePrefix("02:ad:70:").replace(":", ""))
        assertTrue(PairingResponder.looksLikeSdkToken(" mgst_abcdefgh "))
        assertTrue(!PairingResponder.looksLikeSdkToken("mgst_short"))
        val packets = Outgoing.RawStatus("x").packets(23)
        assertEquals("x", packets.single().decodeToString())
    }
}
