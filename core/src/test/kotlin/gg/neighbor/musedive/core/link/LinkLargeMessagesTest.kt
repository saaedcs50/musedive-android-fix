// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.link

import gg.neighbor.musedive.core.command.FakeClock
import gg.neighbor.musedive.core.command.FakePhone
import gg.neighbor.musedive.core.command.PhoneDispatcher
import gg.neighbor.musedive.core.command.Screenshot
import gg.neighbor.musedive.core.fake.FakeMuse
import gg.neighbor.musedive.core.muse.MuseBodyChunk
import gg.neighbor.musedive.core.muse.MuseControlFraming
import gg.neighbor.musedive.core.muse.MuseNoiseFrame
import gg.neighbor.musedive.core.muse.MuseServiceFrame
import gg.neighbor.musedive.core.muse.MuseServiceFrame.Payload
import gg.neighbor.musedive.core.muse.boolean
import gg.neighbor.musedive.core.muse.obj
import gg.neighbor.musedive.core.muse.string
import java.util.Base64
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/** Messages bigger than one Noise chunk (65,489 bytes) in both directions, and screenshots at the budget's edge. */
class LinkLargeMessagesTest {
    private fun jpeg(size: Int) = Random(size).nextBytes(size).also { it[0] = 0xFF.toByte(); it[1] = 0xD8.toByte() }

    private fun TestScope.linkedPhone(shot: ByteArray): Triple<FakeMuse, FakePhone, GadgetConnection> {
        val muse = FakeMuse(backgroundScope)
        val phone = FakePhone(FakeClock()).apply {
            show("Photos" to (100.0 to 100.0))
            this.shot = Screenshot.Jpeg(shot, 768, 1708)
        }
        lateinit var connection: GadgetConnection
        val dispatcher = PhoneDispatcher(phone, phone.clock, museConnected = { true },
            upload = { bytes -> connection.session?.uploadFile(GadgetTools.SCREEN_UPLOAD_PATH, bytes, "android-screen.jpg", "image/jpeg")
                ?.takeIf { it }?.let { GadgetTools.SCREEN_UPLOAD_PATH } })
        connection = GadgetConnection(muse.record(), muse.http, muse.sockets, "0.1.0", dispatcher::handle)
        backgroundScope.launch { connection.run() }
        return Triple(muse, phone, connection)
    }

    private fun params(vararg pairs: Pair<String, Any>) =
        JsonObject(pairs.associate { (k, v) -> k to if (v is Boolean) JsonPrimitive(v) else JsonPrimitive(v.toString()) })

    @Test
    fun aScreenJpegArrivesWholeAndIsUploadedToo() = runTest {
        val bytes = jpeg(150_000)
        val (muse, _, _) = linkedPhone(bytes)
        val vm = muse.awaitRegistered(1)
        val payload = vm.invoke("phone.screen", params("include_image" to true))!!.obj("payload")!!
        assertContentEquals(bytes, Base64.getDecoder().decode(payload.string("data_base64")))
        assertEquals(GadgetTools.SCREEN_UPLOAD_PATH, payload.string("vm_image_path"))
        val upload = vm.uploads.single()
        assertEquals(GadgetTools.SCREEN_UPLOAD_PATH, upload.path)
        assertContentEquals(bytes, upload.bytes)
    }

    @Test
    fun theLargestInlineCaptureStillFitsTheControlBudget() = runTest {
        val (muse, _, _) = linkedPhone(jpeg(190_000))
        val result = muse.awaitRegistered(1).invoke("camera.capture")!!
        assertEquals(true, result.boolean("ok"))
        assertEquals(190_000, Base64.getDecoder().decode(result.obj("payload")!!.string("data_base64")).size)
        assertTrue(MuseControlFraming.encode(result).size > 3 * MuseNoiseFrame.MAX_CHUNK_PAYLOAD, "it needed four Noise chunks")
    }

    @Test
    fun aScreenTooBigToSendInlineComesWithoutItsImage() = runTest {
        val (muse, _, _) = linkedPhone(jpeg(300_000))
        val payload = muse.awaitRegistered(1).invoke("phone.screen", params("upload" to false, "include_image" to true))!!.obj("payload")!!
        assertNull(payload["data_base64"])
        assertEquals("exceeded_256kb_budget", payload.string("image_omitted"))
        assertTrue("Photos" in payload["texts"].toString())
    }

    @Test
    fun aScreenStillComesBackWhenMuseNeverAnswersTheUpload() = runTest {
        val vm = FakeMuseVm(backgroundScope, behaviour = FakeMuseVm.Behaviour(ackRegister = true, answerUploads = false))
        val phone = FakePhone(FakeClock()).apply { show("Photos" to (100.0 to 100.0)) }
        lateinit var session: GadgetSession
        val dispatcher = PhoneDispatcher(phone, phone.clock,
            upload = { bytes -> if (session.uploadFile(GadgetTools.SCREEN_UPLOAD_PATH, bytes, "s.jpg", "image/jpeg")) "uploaded" else null })
        session = GadgetSession(vm.socket, MuseApi.registerParams("gadget-e2e001", "0.1.0"), dispatcher::handle)
        backgroundScope.launch { session.run() }
        vm.registered.await()
        val start = testScheduler.currentTime
        val payload = vm.invoke("phone.screen", params("include_image" to true))!!.obj("payload")!!
        assertEquals(8_000L, testScheduler.currentTime - start, "the upload wait")
        assertNull(payload["vm_image_path"])
        assertEquals("jpeg-base64", payload.string("format"))
    }

    @Test
    fun largeAndInterleavedMessagesFromMuseAreReassembled() = runTest {
        val vm = FakeMuseVm(backgroundScope, behaviour = FakeMuseVm.Behaviour(ackRegister = true))
        val typed = mutableListOf<String>()
        val session = GadgetSession(vm.socket, MuseApi.registerParams("gadget-e2e001", "0.1.0"), { _, p ->
            typed += p.string("text")!!
            LinkResult.ok(buildJsonObject { put("length", JsonPrimitive(p.string("text")!!.length)) })
        })
        val run = async { session.run() }
        vm.registered.await()
        val long = "あ".repeat(400_000)
        assertEquals(true, vm.invoke("phone.type", params("text" to long))!!.boolean("ok"))
        assertEquals(long, typed.single())

        val a = vm.expectResult("a")
        val b = vm.expectResult("b")
        fun chunk(id: String, text: String) = MuseServiceFrame(vm.controlStreamId, Payload.Body(MuseBodyChunk(
            MuseControlFraming.encode(FakeMuseVm.invokeMessage(id, "phone.type", params("text" to text))), false)))
        vm.sendInterleaved(chunk("a", "a".repeat(200_000)), chunk("b", "b".repeat(150_000)))
        assertEquals(true, a.await().boolean("ok"))
        assertEquals(true, b.await().boolean("ok"))
        assertEquals(setOf(200_000, 150_000), typed.drop(1).map { it.length }.toSet(), "the shorter one completes first")
        vm.hangUp()
        assertTrue(run.await() is GadgetSession.Outcome.Closed)
    }
}
