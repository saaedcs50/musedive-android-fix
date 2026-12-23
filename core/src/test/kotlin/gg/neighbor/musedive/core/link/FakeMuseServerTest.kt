// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.link

import gg.neighbor.musedive.core.fake.FakeMuseServer
import gg.neighbor.musedive.core.muse.MuseJson
import gg.neighbor.musedive.core.muse.MusePairingRecord
import gg.neighbor.musedive.core.muse.boolean
import gg.neighbor.musedive.core.muse.obj
import gg.neighbor.musedive.core.muse.string
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * The fake Muse the emulator tests use, over real loopback sockets: OkHttp REST and WebSocket on the phone's side,
 * the `/fake/` control API on the test's side. Real time (a reconnect takes the 2 s backoff).
 */
class FakeMuseServerTest {
    private val server = FakeMuseServer.standalone()
    private val port = server.start()
    private val okhttp = JvmOkHttpLink()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @AfterTest
    fun stop() {
        scope.cancel()
        server.close()
    }

    private fun call(method: String, path: String, body: JsonObject? = null): JsonObject {
        val request = Request.Builder().url("http://127.0.0.1:$port$path")
            .method(method, if (method == "GET") null else MuseJson.sorted(body ?: JsonObject(emptyMap())).toRequestBody("application/json".toMediaType()))
            .build()
        okhttp.client.newCall(request).execute().use { return MuseJson.parseObject(it.body.bytes())!! }
    }

    private fun invoke(command: String, params: JsonObject = JsonObject(emptyMap())) =
        call("POST", "/fake/invoke", buildJsonObject {
            put("command", JsonPrimitive(command))
            put("params", params)
            put("timeout_ms", JsonPrimitive(10_000))
        }).obj("result")!!

    private fun startPhone(record: MusePairingRecord, states: MutableList<LinkState>, saved: MutableList<MusePairingRecord>) {
        val connection = GadgetConnection(record, okhttp.http, okhttp.sockets, "0.1.0",
            onInvoke = { command, params ->
                LinkResult.ok(buildJsonObject { put("ran", JsonPrimitive(command)); put("echo", params) })
            },
            onState = { synchronized(states) { states += it } }, onRecordChanged = { saved += it },
            endpoints = { MuseEndpoints(server.apiRoot, server.noiseRoot) })
        scope.launch { connection.run() }
    }

    @Test
    fun aPhoneLinksOverRealSocketsAndMuseDrivesIt() = runBlocking {
        val record = MusePairingRecord.fromJson(call("POST", "/fake/reset").obj("record")!!)!!
        val states = mutableListOf<LinkState>()
        val saved = mutableListOf<MusePairingRecord>()
        startPhone(record, states, saved)

        val registered = call("GET", "/fake/registered?count=1&timeout_ms=10000")
        assertEquals("MuseDive Android", registered.obj("params")!!.string("display_name"))
        assertEquals(GadgetTools.commands, registered.obj("params")!!.obj("commands_v2"))

        val tap = invoke("phone.tap", buildJsonObject { put("label", JsonPrimitive("設定")) })
        assertEquals(true, tap.boolean("ok"))
        assertEquals("設定", tap.obj("payload")!!.obj("echo")!!.string("label"))

        val big = "x".repeat(200_000)
        val echoed = invoke("phone.type", buildJsonObject { put("text", JsonPrimitive(big)) })
        assertEquals(big, echoed.obj("payload")!!.obj("echo")!!.string("text"), "several Noise chunks each way")

        val many = call("POST", "/fake/invoke-all", buildJsonObject {
            put("calls", JsonArray(List(8) { n -> buildJsonObject { put("command", JsonPrimitive("phone.key")); put("params", buildJsonObject { put("key", JsonPrimitive("k$n")) }) } }))
            put("timeout_ms", JsonPrimitive(10_000))
        })["results"] as JsonArray
        assertEquals((0 until 8).map { "k$it" }, many.map { (it as JsonObject).obj("payload")!!.obj("echo")!!.string("key") })

        call("POST", "/fake/expire-access")
        call("POST", "/fake/hangup", buildJsonObject { put("abrupt", JsonPrimitive(true)) })
        call("GET", "/fake/registered?count=2&timeout_ms=15000")
        assertEquals(true, invoke("device.health").boolean("ok"))
        assertEquals(1, saved.size, "the refreshed tokens were handed over to be saved")
        val rest = (call("GET", "/fake/status")["rest"] as JsonArray).map { (it as JsonPrimitive).content }
        assertEquals(listOf("GET /fetch_vms 200", "GET /fetch_vms 401", "POST /device_token/refresh 200", "GET /fetch_vms 200"), rest)
        assertTrue(synchronized(states) { states.filterIsInstance<LinkState.Retrying>().isNotEmpty() })
    }

    @Test
    fun aRefusedUpgradeCarriesItsStatusToThePhone() = runBlocking {
        val record = MusePairingRecord.fromJson(call("POST", "/fake/reset").obj("record")!!)!!
        call("POST", "/fake/next-link", buildJsonObject { put("fault", JsonPrimitive("REFUSE_403")) })
        val states = mutableListOf<LinkState>()
        startPhone(record, states, mutableListOf())
        call("GET", "/fake/registered?count=1&timeout_ms=15000")
        val reasons = synchronized(states) { states.filterIsInstance<LinkState.Retrying>().map { it.reason } }
        assertEquals(listOf("refused by Muse"), reasons)
    }
}
