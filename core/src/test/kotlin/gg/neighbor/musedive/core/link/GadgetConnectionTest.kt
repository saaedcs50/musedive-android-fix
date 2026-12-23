// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.link

import gg.neighbor.musedive.core.muse.MusePairingRecord
import gg.neighbor.musedive.core.muse.MuseJson
import gg.neighbor.musedive.core.muse.string
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/** Fake tokens only. */
class GadgetConnectionTest {
    private val record = MusePairingRecord("gadget-abc123", "fake-access-1", "hatch_refresh:fake-refresh-1", sdkToken = "mgst_fake")
    private val vmList = """{"vm_list":[{"vm_id":"vm-a","vm_name":"Home","vm_ws_url":"wss://vm-a.example/","vm_auth_token":"fake-vm-token","default":true}]}"""

    private class ScriptedHttp(vararg replies: HttpReply?) : MuseHttp {
        private val queue = ArrayDeque(replies.toList())
        val seen = mutableListOf<HttpRequest>()
        override suspend fun send(request: HttpRequest): HttpReply? {
            seen += request
            return queue.removeFirst()
        }
    }

    private fun reply(status: Int, body: String = "") = HttpReply(status, body.encodeToByteArray())

    /** Each opened socket is a fake VM that tells the gadget it was unpaired right after registering. */
    private fun unpairingSockets(scope: CoroutineScope, opened: MutableList<Pair<String, List<Pair<String, String>>>>) =
        LinkSocketFactory { url, headers ->
            opened += url to headers
            val vm = FakeMuseVm(scope)
            scope.launch {
                vm.control.receive()
                vm.sendControl(buildJsonObject { put("event", JsonPrimitive("node.unpaired")) })
            }
            vm.socket
        }

    private fun connection(http: MuseHttp, sockets: LinkSocketFactory, states: MutableList<LinkState>, saved: MutableList<MusePairingRecord>) =
        GadgetConnection(record, http, sockets, "0.1.0", { _, _ -> LinkResult.ok(JsonObject(emptyMap())) },
            onState = { states += it }, onRecordChanged = { saved += it })

    @Test
    fun a401RefreshesTheTokenSavesItAndConnects() = runTest {
        val http = ScriptedHttp(reply(401), reply(200, """{"payload":{"access_token":"fake-access-2","refresh_token":"fake-refresh-2"}}"""), reply(200, vmList))
        val opened = mutableListOf<Pair<String, List<Pair<String, String>>>>()
        val states = mutableListOf<LinkState>()
        val saved = mutableListOf<MusePairingRecord>()
        val end = connection(http, unpairingSockets(backgroundScope, opened), states, saved).run()

        assertEquals(LinkEnd.UNPAIRED, end)
        val refresh = http.seen[1]
        assertEquals("https://api.muse.ai/device_token/refresh", refresh.url)
        assertEquals("Bearer hatch_refresh:fake-refresh-1", refresh.header("Authorization"))
        val body = MuseJson.parseObject(refresh.body!!)!!
        assertEquals("gadget-abc123", body.string("device_id"))
        assertEquals("mgst_fake", body.string("sdk_token"))
        assertEquals(listOf("fake-access-2" to "fake-refresh-2"), saved.map { it.accessToken to it.refreshToken })
        assertEquals("Bearer fake-access-2", http.seen[2].header("Authorization"))
        assertEquals("musedive-android/0.1.0", http.seen[2].header("User-Agent"))
        assertEquals("1.0.0", http.seen[2].header("X-API-Version"))
        assertEquals("wss://hatch.metaaivm.com/v1/noise?vm_id=vm-a", opened.single().first)
        assertEquals("Bearer fake-vm-token", opened.single().second.toMap()["Authorization"])
        assertEquals(listOf(LinkState.CheckingVm, LinkState.RefreshingToken, LinkState.CheckingVm, LinkState.Connecting("vm-a")), states)
    }

    @Test
    fun aFailedRefreshAsksToPairAgain() = runTest {
        val http = ScriptedHttp(reply(401), reply(400))
        val end = connection(http, { _, _ -> error("no socket") }, mutableListOf(), mutableListOf()).run()
        assertEquals(LinkEnd.PAIR_AGAIN, end)
    }

    @Test
    fun aRefusedOrUnreadableRefreshAsksToPairAgain() = runTest {
        for (refused in listOf(reply(401), reply(403), reply(200, "not json"))) {
            val http = ScriptedHttp(reply(401), refused)
            assertEquals(LinkEnd.PAIR_AGAIN, connection(http, { _, _ -> error("no socket") }, mutableListOf(), mutableListOf()).run())
        }
    }

    @Test
    fun aRefreshWithoutAnAnswerBacksOffAndKeepsThePairing() = runTest {
        val http = ScriptedHttp(
            reply(401), null,
            reply(401), reply(503),
            reply(401), reply(429),
            reply(401), reply(200, """{"access_token":"fake-access-2","refresh_token":"fake-refresh-2"}"""),
            reply(200, vmList),
        )
        val states = mutableListOf<LinkState>()
        val saved = mutableListOf<MusePairingRecord>()
        val end = connection(http, unpairingSockets(backgroundScope, mutableListOf()), states, saved).run()
        assertEquals(LinkEnd.UNPAIRED, end, "it reached the VM instead of giving up")
        assertEquals(3, states.filterIsInstance<LinkState.Retrying>().size)
        assertTrue(states.filterIsInstance<LinkState.Retrying>().all { it.reason.startsWith("token refresh") })
        assertEquals(listOf("fake-refresh-2"), saved.map { it.refreshToken })
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun noVmOrNoNetworkBacksOffTwoFourSeconds() = runTest {
        val http = ScriptedHttp(null, reply(200, """{"vm_list":[]}"""), reply(200, vmList))
        val states = mutableListOf<LinkState>()
        val end = connection(http, unpairingSockets(backgroundScope, mutableListOf()), states, mutableListOf()).run()
        assertEquals(LinkEnd.UNPAIRED, end)
        assertEquals(listOf(2_000L, 4_000L), states.filterIsInstance<LinkState.Retrying>().map { it.delayMs })
        assertEquals(6_000L, testScheduler.currentTime, "it really waited")
    }

    @Test
    fun backoffDoublesToTwentySecondsAndResets() {
        val b = Backoff()
        assertEquals(listOf(2_000L, 4_000L, 8_000L, 16_000L, 20_000L, 20_000L), List(6) { b.next() })
        b.reset()
        assertEquals(2_000L, b.next())
    }

    @Test
    fun restRepliesAreParsedLeniently() {
        val vms = MuseApi.parseVms("""{"vm_list":[{"vm_url":"wss://x.example/","vm_auth_token":"t"},{"vm_id":"y"},3]}""".encodeToByteArray())!!
        assertEquals(1, vms.size)
        assertEquals("wss://x.example/", vms[0].vmUrl)
        assertEquals(false, vms[0].isDefault)
        assertNull(MuseApi.parseVms("[]".encodeToByteArray()))
        assertEquals("a" to "r", MuseApi.parseRefresh("""{"access_token":"a","refresh_token":"r"}""".encodeToByteArray()))
        assertNull(MuseApi.parseRefresh("""{"payload":{"access_token":"a"}}""".encodeToByteArray()))
        val plain = MuseApi.refreshRequest(record.copy(refreshToken = "plain", sdkToken = null), "ua")
        assertEquals("Bearer hatch_refresh:plain", plain.header("authorization"))
        assertEquals("""{"device_id":"gadget-abc123"}""", plain.body!!.decodeToString())
        assertEquals("wss://h/v1/noise?vm_id=a+b%2Fc", MuseApi.noiseUrl("h", "a b/c"))
    }

    @Test
    fun uploadFormIsTheIphoneMultipartLayout() {
        val form = UploadForm.build("gadget-data/android-screen.jpg", byteArrayOf(0x41), "screen.jpg", "image/jpeg", boundary = "B")
        assertEquals("multipart/form-data; boundary=B", form.contentType)
        val expected = "--B\r\nContent-Disposition: form-data; name=\"path\"\r\n\r\ngadget-data/android-screen.jpg\r\n" +
            "--B\r\nContent-Disposition: form-data; name=\"overwrite\"\r\n\r\ntrue\r\n" +
            "--B\r\nContent-Disposition: form-data; name=\"create_parent\"\r\n\r\ntrue\r\n" +
            "--B\r\nContent-Disposition: form-data; name=\"file\"; filename=\"screen.jpg\"\r\nContent-Type: image/jpeg\r\n\r\nA\r\n--B--\r\n"
        assertContentEquals(expected.encodeToByteArray(), form.body)
    }
}
