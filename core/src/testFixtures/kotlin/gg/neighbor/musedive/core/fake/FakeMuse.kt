// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.fake

import gg.neighbor.musedive.core.link.FakeMuseVm
import gg.neighbor.musedive.core.link.HttpReply
import gg.neighbor.musedive.core.link.LinkSocketFactory
import gg.neighbor.musedive.core.link.MuseHttp
import gg.neighbor.musedive.core.muse.MuseJson
import gg.neighbor.musedive.core.muse.MusePairingRecord
import gg.neighbor.musedive.core.muse.string
import java.net.URI
import java.net.URLDecoder
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/**
 * The Muse cloud for tests: the REST API (`/fetch_vms`, `/device_token/refresh`) with rotating fake tokens, one VM,
 * and the Noise endpoint, whose links are [FakeMuseVm]s that acknowledge `link.register` and store uploads on their
 * own. [http] and [sockets] connect a gadget to it in memory; [FakeMuseServer] puts it on a real port.
 * Every token here is fake.
 */
class FakeMuse(private val scope: CoroutineScope, val nodeId: String = "gadget-e2e001") {
    /** What the next links do instead of working; each entry is used by one link. */
    enum class LinkFault { SILENT_HANDSHAKE, REFUSE_401, REFUSE_403, REFUSE_502 }

    @Volatile var accessToken = "fake-access-1"
        private set
    @Volatile var refreshToken = "fake-refresh-1"
        private set
    @Volatile var vmToken = "fake-vm-token-1"
        private set
    private var generation = 1
    private val lock = Any()

    val vmId = "vm-fake"
    val nextLinks = ConcurrentLinkedQueue<LinkFault>()
    /** Statuses for the next REST calls (0: no answer at all); used before the normal answer. */
    val nextRest = ConcurrentLinkedQueue<Int>()
    /** Every link opened, in order. */
    val links = CopyOnWriteArrayList<FakeMuseVm>()
    /** "METHOD /path status" for each REST call; never a token. */
    val restLog = CopyOnWriteArrayList<String>()
    private val registrations = MutableStateFlow(0)

    val registeredCount: Int get() = registrations.value

    /** The pairing a gadget would hold now. */
    fun record(): MusePairingRecord = synchronized(lock) {
        MusePairingRecord(nodeId, accessToken, "hatch_refresh:$refreshToken", sdkToken = "mgst_fake")
    }

    /** The access token stops working; the next `/fetch_vms` answers 401 until the gadget refreshes. */
    fun expireAccessToken() = synchronized(lock) { accessToken = "fake-access-expired-${++generation}" }

    /** The VM token rotates, so a link opened with the old one is refused with 401. */
    fun rotateVmToken() = synchronized(lock) { vmToken = "fake-vm-token-${++generation}" }

    /** Back to a fresh cloud: new tokens, no links or faults. Open links are closed. */
    fun reset() {
        synchronized(lock) {
            generation++
            accessToken = "fake-access-$generation"
            refreshToken = "fake-refresh-$generation"
            vmToken = "fake-vm-token-$generation"
        }
        nextLinks.clear()
        nextRest.clear()
        links.forEach { it.hangUp() }
        links.clear()
        restLog.clear()
        registrations.value = 0
    }

    /** The newest link whose gadget is still there. */
    val live: FakeMuseVm? get() = links.lastOrNull { !it.gone.isCompleted }

    /** Waits until [count] links in all have registered; returns the newest registered link. */
    suspend fun awaitRegistered(count: Int): FakeMuseVm {
        registrations.first { it >= count }
        return links.last { it.registered.isCompleted }
    }

    /** One REST call. [header] looks a request header up by name, ignoring case. */
    fun rest(method: String, path: String, header: (String) -> String?, body: ByteArray): HttpReply? {
        val reply = answer(method, path, header, body)
        restLog += "$method $path ${reply?.status ?: "no-answer"}"
        return reply
    }

    private fun answer(method: String, path: String, header: (String) -> String?, body: ByteArray): HttpReply? {
        nextRest.poll()?.let { return if (it == 0) null else json(it, """{"error":"injected"}""") }
        return synchronized(lock) {
            when ("$method $path") {
                "GET /fetch_vms" -> if (header("Authorization") == "Bearer $accessToken") {
                    json(200, buildJsonObject {
                        put("vm_list", JsonArray(listOf(buildJsonObject {
                            put("vm_id", JsonPrimitive(vmId))
                            put("vm_name", JsonPrimitive("Fake Muse"))
                            put("vm_ws_url", JsonPrimitive("wss://$vmId.example/"))
                            put("vm_auth_token", JsonPrimitive(vmToken))
                            put("default", JsonPrimitive(true))
                        })))
                    }.toString())
                } else {
                    json(401, """{"error":"unauthorized"}""")
                }
                "POST /device_token/refresh" -> {
                    val deviceId = MuseJson.parseObject(body)?.string("device_id")
                    if (header("Authorization") == "Bearer hatch_refresh:$refreshToken" && deviceId == nodeId) {
                        generation++
                        accessToken = "fake-access-$generation"
                        refreshToken = "fake-refresh-$generation"
                        json(200, """{"access_token":"$accessToken","refresh_token":"$refreshToken"}""")
                    } else {
                        json(401, """{"error":"refresh refused"}""")
                    }
                }
                else -> json(404, """{"error":"not found"}""")
            }
        }
    }

    /**
     * Whether the Noise endpoint takes a link: null to upgrade, else the HTTP status that refuses it. A link that
     * upgrades may still be told by [LinkFault.SILENT_HANDSHAKE] never to answer.
     */
    fun upgrade(url: String, authorization: String?): Pair<Int?, FakeMuseVm.Behaviour> {
        val fault = nextLinks.poll()
        val status = when (fault) {
            LinkFault.REFUSE_401 -> 401
            LinkFault.REFUSE_403 -> 403
            LinkFault.REFUSE_502 -> 502
            else -> when {
                authorization != "Bearer $vmToken" -> 401
                queryParam(url, "vm_id") != vmId -> 404
                else -> null
            }
        }
        val behaviour = FakeMuseVm.Behaviour(
            answerHandshake = fault != LinkFault.SILENT_HANDSHAKE, ackRegister = true, answerUploads = true,
        )
        return status to behaviour
    }

    /** Takes a new link into [links] and counts it once it registers. */
    fun adopt(vm: FakeMuseVm): FakeMuseVm {
        links += vm
        scope.launch {
            vm.registered.await()
            registrations.update { it + 1 }
        }
        return vm
    }

    /** The gadget's REST client, in memory. */
    val http = MuseHttp { request ->
        rest(request.method, URI(request.url).path, request::header, request.body ?: ByteArray(0))
    }

    /** The gadget's WebSocket factory, in memory. */
    val sockets = LinkSocketFactory { url, headers ->
        val authorization = headers.firstOrNull { it.first.equals("Authorization", ignoreCase = true) }?.second
        val (status, behaviour) = upgrade(url, authorization)
        adopt(FakeMuseVm(scope, upgradeStatus = status, behaviour = behaviour)).socket
    }

    private fun json(status: Int, text: String) = HttpReply(status, text.encodeToByteArray())

    private fun queryParam(url: String, name: String): String? =
        URI(url).rawQuery?.split('&')?.map { it.split('=', limit = 2) }
            ?.firstOrNull { it[0] == name }?.getOrNull(1)?.let { URLDecoder.decode(it, "UTF-8") }
}
