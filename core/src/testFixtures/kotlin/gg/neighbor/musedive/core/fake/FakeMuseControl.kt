// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.fake

import gg.neighbor.musedive.core.link.FakeMuseVm
import gg.neighbor.musedive.core.muse.MuseJson
import gg.neighbor.musedive.core.muse.boolean
import gg.neighbor.musedive.core.muse.number
import gg.neighbor.musedive.core.muse.obj
import gg.neighbor.musedive.core.muse.string
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/**
 * The `/fake/` API of [FakeMuseServer]: how a test on the emulator plays Muse. Requests and answers are JSON.
 *
 * | Call | Does |
 * |---|---|
 * | `POST /fake/reset` | fresh tokens, no links; answers `{"record": <pairing>}` for the app to save |
 * | `GET /fake/registered?count=N&timeout_ms=T` | waits for the Nth `link.register`; `{"count", "params"}` |
 * | `POST /fake/invoke` `{"command", "params", "timeout_ms"}` | one `link.invoke`; `{"result": <link.result>}` |
 * | `POST /fake/invoke-all` `{"calls": [{"command", "params"}], "timeout_ms"}` | invokes in one chunk; `{"results"}` |
 * | `POST /fake/hangup` `{"abrupt"}` | Muse closes (or drops) the live link |
 * | `POST /fake/unpair` | Muse sends `link.unpaired` |
 * | `POST /fake/expire-access`, `/fake/rotate-vm-token` | the next `/fetch_vms` or link is refused with 401 |
 * | `POST /fake/next-link` `{"fault"}` | the next link fails as [FakeMuse.LinkFault] says |
 * | `GET /fake/status` | links, registrations, REST calls (no tokens) and uploads |
 *
 * Timeouts are in milliseconds; 504 means the wait ran out, 409 that no link is open.
 */
class FakeMuseControl(private val muse: FakeMuse) {
    fun handle(method: String, path: String, query: (String) -> String?, body: ByteArray): Pair<Int, String> {
        val input = MuseJson.parseObject(body) ?: JsonObject(emptyMap())
        val timeoutMs = (input.number("timeout_ms") ?: query("timeout_ms")?.toDoubleOrNull() ?: DEFAULT_WAIT_MS.toDouble()).toLong()
        return when ("$method $path") {
            "POST /fake/reset" -> {
                muse.reset()
                ok { put("record", muse.record().toJson()) }
            }
            "GET /fake/registered" -> {
                val count = query("count")?.toIntOrNull() ?: 1
                val link = runBlocking { withTimeoutOrNull(timeoutMs) { muse.awaitRegistered(count) } }
                    ?: return 504 to error("no registration #$count within $timeoutMs ms (${muse.registeredCount} so far)")
                ok {
                    put("count", JsonPrimitive(muse.registeredCount))
                    put("params", runBlocking { link.registered.await() })
                }
            }
            "POST /fake/invoke" -> withLiveLink(timeoutMs) { link ->
                val command = input.string("command") ?: return@withLiveLink 400 to error("command is required")
                val result = runBlocking { withTimeoutOrNull(timeoutMs) { link.invoke(command, input.obj("params") ?: JsonObject(emptyMap())) } }
                    ?: return@withLiveLink 504 to error("no link.result for $command within $timeoutMs ms")
                ok { put("result", result) }
            }
            "POST /fake/invoke-all" -> withLiveLink(timeoutMs) { link ->
                val calls = (input["calls"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
                    .map { (it.string("command") ?: "") to (it.obj("params") ?: JsonObject(emptyMap())) }
                val results = runBlocking { withTimeoutOrNull(timeoutMs) { link.invokeAll(calls) } }
                    ?: return@withLiveLink 504 to error("not every link.result came within $timeoutMs ms")
                ok { put("results", JsonArray(results.map { it ?: JsonNull })) }
            }
            "POST /fake/hangup" -> withLiveLink(0) { link ->
                link.hangUp(abrupt = input.boolean("abrupt") == true)
                ok {}
            }
            "POST /fake/unpair" -> withLiveLink(0) { link ->
                runBlocking { link.sendControl(buildJsonObject { put("event", JsonPrimitive("link.unpaired")) }) }
                ok {}
            }
            "POST /fake/expire-access" -> muse.expireAccessToken().let { ok {} }
            "POST /fake/rotate-vm-token" -> muse.rotateVmToken().let { ok {} }
            "POST /fake/next-link" -> {
                val fault = input.string("fault")?.let { name -> FakeMuse.LinkFault.entries.firstOrNull { it.name == name } }
                    ?: return 400 to error("fault must be one of ${FakeMuse.LinkFault.entries}")
                muse.nextLinks += fault
                ok {}
            }
            "GET /fake/status" -> ok {
                put("links", JsonPrimitive(muse.links.size))
                put("registered", JsonPrimitive(muse.registeredCount))
                put("live", JsonPrimitive(muse.live != null))
                put("rest", JsonArray(muse.restLog.map(::JsonPrimitive)))
                put("uploads", JsonArray(muse.links.flatMap { it.uploads }.map { upload ->
                    buildJsonObject {
                        put("path", JsonPrimitive(upload.path))
                        put("size", JsonPrimitive(upload.bytes.size))
                        put("jpeg", JsonPrimitive(upload.bytes.size > 3 && upload.bytes[0] == 0xFF.toByte() && upload.bytes[1] == 0xD8.toByte()))
                    }
                }))
            }
            else -> 404 to error("no such call: $method $path")
        }
    }

    private inline fun withLiveLink(waitMs: Long, block: (FakeMuseVm) -> Pair<Int, String>): Pair<Int, String> {
        val link = muse.live?.takeIf { it.registered.isCompleted }
            ?: runBlocking { withTimeoutOrNull(waitMs) { muse.awaitRegistered(muse.registeredCount.coerceAtLeast(1)) } }
                ?.takeIf { !it.gone.isCompleted }
            ?: return 409 to error("no live link")
        return block(link)
    }

    private inline fun ok(fill: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit) =
        200 to MuseJson.sorted(buildJsonObject { put("ok", JsonPrimitive(true)); fill() })

    private fun error(message: String) = MuseJson.sorted(buildJsonObject {
        put("ok", JsonPrimitive(false))
        put("error", JsonPrimitive(message))
    })

    companion object {
        const val DEFAULT_WAIT_MS = 20_000L
    }
}
