// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.link

import gg.neighbor.musedive.core.fake.FakeMuse
import gg.neighbor.musedive.core.muse.MusePairingRecord
import gg.neighbor.musedive.core.muse.MuseReset
import gg.neighbor.musedive.core.muse.MuseResetCode
import gg.neighbor.musedive.core.muse.MuseServiceFrame
import gg.neighbor.musedive.core.muse.MuseServiceFrame.Payload
import gg.neighbor.musedive.core.muse.boolean
import gg.neighbor.musedive.core.muse.obj
import gg.neighbor.musedive.core.muse.string
import java.net.URI
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/**
 * The whole link against the fake Muse cloud, in memory and on virtual time: from a saved pairing to a registered
 * gadget, through every way Muse or the network can end a link, and back. All tokens are fake.
 */
class LinkReconnectTest {
    private class Run(val connection: GadgetConnection, val states: MutableList<LinkState>, val saved: MutableList<MusePairingRecord>)

    private fun TestScope.connect(
        muse: FakeMuse,
        record: MusePairingRecord = muse.record(),
        http: MuseHttp = muse.http,
    ): Run {
        val states = mutableListOf<LinkState>()
        val saved = mutableListOf<MusePairingRecord>()
        val connection = GadgetConnection(record, http, muse.sockets, "0.1.0",
            onInvoke = { command, _ -> LinkResult.ok(buildJsonObject { put("ran", JsonPrimitive(command)) }) },
            onState = { states += it }, onRecordChanged = { saved += it })
        backgroundScope.launch { connection.run() }
        return Run(connection, states, saved)
    }

    private fun retries(run: Run) = run.states.filterIsInstance<LinkState.Retrying>()

    @Test
    fun aPairedPhoneRegistersAndAnswersMuse() = runTest {
        val muse = FakeMuse(backgroundScope)
        val run = connect(muse)
        val link = muse.awaitRegistered(1)
        assertEquals(listOf(LinkState.CheckingVm, LinkState.Connecting("vm-fake"), LinkState.Connected), run.states)
        val result = link.invoke("phone.home")!!
        assertEquals(true, result.boolean("ok"))
        assertEquals("phone.home", result.obj("payload")!!.string("ran"))
        assertEquals(listOf("GET /fetch_vms 200"), muse.restLog)
        assertTrue(run.connection.session!!.isRegistered)
    }

    @Test
    fun museClosingOrDroppingTheLinkReconnectsAfterTwoSeconds() = runTest {
        val muse = FakeMuse(backgroundScope)
        val run = connect(muse)
        for ((n, abrupt) in listOf(false, true).withIndex()) {
            muse.awaitRegistered(n + 1).hangUp(abrupt)
            val before = testScheduler.currentTime
            val again = muse.awaitRegistered(n + 2)
            assertEquals(2_000L, testScheduler.currentTime - before, "one backoff step, reset by the registration before")
            assertEquals(true, again.invoke("device.health")!!.boolean("ok"))
        }
        assertEquals(listOf(2_000L, 2_000L), retries(run).map { it.delayMs })
    }

    @Test
    fun aResetOrEndedControlStreamReconnects() = runTest {
        val muse = FakeMuse(backgroundScope)
        val run = connect(muse)
        val first = muse.awaitRegistered(1)
        first.sendFrame(MuseServiceFrame(first.controlStreamId, Payload.Reset(MuseReset(MuseResetCode.TIMEOUT, "idle"))))
        val second = muse.awaitRegistered(2)
        second.sendFrame(MuseServiceFrame(second.controlStreamId, Payload.Body(gg.neighbor.musedive.core.muse.MuseBodyChunk(ByteArray(0), true))))
        muse.awaitRegistered(3)
        assertEquals(listOf("stream reset: idle", "control ended"), retries(run).map { it.reason })
    }

    @Test
    fun aVmThatNeverAnswersTheHandshakeIsLeftAfterTwentySeconds() = runTest {
        val muse = FakeMuse(backgroundScope)
        muse.nextLinks += FakeMuse.LinkFault.SILENT_HANDSHAKE
        val run = connect(muse)
        muse.awaitRegistered(1)
        assertEquals(GadgetSession.HANDSHAKE_TIMEOUT_MS + 2_000L, testScheduler.currentTime)
        assertEquals(listOf("handshake: no answer from Muse"), retries(run).map { it.reason })
        assertTrue(muse.links.first().gone.isCompleted, "the silent link was closed")
    }

    @Test
    fun aNewNetworkReopensTheLinkAtOnce() = runTest {
        val muse = FakeMuse(backgroundScope)
        val run = connect(muse)
        val first = muse.awaitRegistered(1)
        val before = testScheduler.currentTime
        run.connection.networkChanged()
        muse.awaitRegistered(2)
        assertEquals(before, testScheduler.currentTime, "no backoff for a network switch")
        assertTrue(first.gone.isCompleted)
        assertTrue(retries(run).isEmpty(), "a switch is not a problem to show: ${run.states}")
        assertEquals(LinkState.Connected, run.states.last())
    }

    @Test
    fun aNetworkThatReturnsCutsTheWaitShort() = runTest {
        val muse = FakeMuse(backgroundScope)
        muse.nextRest += 0
        muse.nextRest += 0
        val run = connect(muse)
        testScheduler.advanceTimeBy(100)
        assertEquals(listOf("network"), retries(run).map { it.reason })
        run.connection.reconnectNow()
        testScheduler.advanceTimeBy(100)
        assertEquals(listOf(2_000L, 2_000L), retries(run).map { it.delayMs }, "the wait was cut and the backoff reset")
        muse.awaitRegistered(1)
    }

    @Test
    fun aStaleVmTokenIsFetchedAgainAtOnceButARepeatedRefusalBacksOff() = runTest {
        val muse = FakeMuse(backgroundScope)
        muse.nextLinks += FakeMuse.LinkFault.REFUSE_401
        val run = connect(muse)
        muse.awaitRegistered(1)
        assertEquals(0L, testScheduler.currentTime)
        muse.nextLinks += FakeMuse.LinkFault.REFUSE_401
        muse.nextLinks += FakeMuse.LinkFault.REFUSE_401
        muse.live!!.hangUp()
        muse.awaitRegistered(2)
        assertEquals(listOf("closed", "VM token refused"), retries(run).map { it.reason })
        assertEquals(5, muse.restLog.count { it == "GET /fetch_vms 200" }, "one fetch per link")
    }

    @Test
    fun anExpiredAccessTokenIsRefreshedSavedAndUsed() = runTest {
        val muse = FakeMuse(backgroundScope)
        val old = muse.record()
        muse.expireAccessToken()
        val run = connect(muse, record = old)
        muse.awaitRegistered(1)
        assertEquals(listOf("GET /fetch_vms 401", "POST /device_token/refresh 200", "GET /fetch_vms 200"), muse.restLog)
        val rotated = run.saved.single()
        assertEquals(muse.accessToken, rotated.accessToken)
        assertEquals(muse.refreshToken, rotated.refreshToken.substringAfterLast(':'))
        assertEquals(rotated, run.connection.record)
    }

    @Test
    fun aTokenRefusedRightAfterItsRefreshBacksOffInsteadOfSpinning() = runTest {
        val muse = FakeMuse(backgroundScope)
        var refusals = 3
        val stubborn = MuseHttp { request ->
            if (request.url.endsWith("/fetch_vms") && refusals-- > 0) HttpReply(401, ByteArray(0)) else muse.http.send(request)
        }
        val run = connect(muse, http = stubborn)
        muse.awaitRegistered(1)
        assertEquals(3, muse.restLog.count { it == "POST /device_token/refresh 200" })
        assertEquals(listOf(2_000L, 4_000L), retries(run).map { it.delayMs }, "the first refresh is at once, repeats wait")
        assertTrue(retries(run).all { it.reason == "Muse refused the new token" })
    }

    @Test
    fun museForgettingThePhoneOrRefusingTheRefreshEndsTheLink() = runTest {
        val muse = FakeMuse(backgroundScope)
        val unpaired = async {
            GadgetConnection(muse.record(), muse.http, muse.sockets, "0.1.0", { _, _ -> LinkResult.ok(JsonObject(emptyMap())) }).run()
        }
        muse.awaitRegistered(1).sendControl(buildJsonObject { put("event", JsonPrimitive("link.unpaired")) })
        assertEquals(LinkEnd.UNPAIRED, unpaired.await())

        val stale = muse.record().copy(refreshToken = "hatch_refresh:fake-refresh-old")
        muse.expireAccessToken()
        val end = GadgetConnection(stale, muse.http, muse.sockets, "0.1.0", { _, _ -> LinkResult.ok(JsonObject(emptyMap())) }).run()
        assertEquals(LinkEnd.PAIR_AGAIN, end)
    }

    @Test
    fun retryReasonsAreShortAndNeverCarryATokenOrUrl() = runTest {
        val muse = FakeMuse(backgroundScope)
        muse.nextRest += 0
        muse.nextRest += 503
        muse.nextLinks += FakeMuse.LinkFault.REFUSE_502
        muse.nextLinks += FakeMuse.LinkFault.REFUSE_403
        muse.nextLinks += FakeMuse.LinkFault.SILENT_HANDSHAKE
        val run = connect(muse)
        muse.awaitRegistered(1).hangUp()
        muse.awaitRegistered(2)
        val reasons = retries(run).map { it.reason }
        assertEquals(listOf("network", "no Muse VM (HTTP 503)", "handshake: HTTP 502 closed", "refused by Muse",
            "handshake: no answer from Muse", "closed"), reasons)
        for (reason in reasons) {
            assertFalse("fake-" in reason || "Bearer" in reason || "://" in reason, reason)
            assertTrue(reason.length <= 80, reason)
        }
    }

    @Test
    fun theDefaultEndpointsAreTheProtocolsOwnServers() = runTest {
        val opened = mutableListOf<String>()
        val muse = FakeMuse(backgroundScope)
        val sockets = LinkSocketFactory { url, headers -> opened += url; muse.sockets.open(url, headers) }
        val seen = mutableListOf<String>()
        val http = MuseHttp { seen += it.url; muse.http.send(it) }
        backgroundScope.launch {
            GadgetConnection(muse.record().copy(apiUrlV2 = "https://evil.example", noiseHost = "evil.example"), http, sockets,
                "0.1.0", { _, _ -> LinkResult.ok(JsonObject(emptyMap())) }).run()
        }
        muse.awaitRegistered(1)
        assertEquals("https://api.muse.ai/fetch_vms", seen.single())
        assertEquals("wss://hatch.metaaivm.com/v1/noise?vm_id=vm-fake", opened.single())
    }

    @Test
    fun aTestBuildCanPointTheLinkAtAFakeMuse() = runTest {
        val muse = FakeMuse(backgroundScope)
        val opened = mutableListOf<String>()
        val seen = mutableListOf<String>()
        val fake = MuseEndpoints("http://127.0.0.1:18765", "ws://127.0.0.1:18765")
        backgroundScope.launch {
            GadgetConnection(muse.record(), { seen += it.url; muse.http.send(it) },
                { url, headers -> opened += url; muse.sockets.open(url, headers) }, "0.1.0",
                { _, _ -> LinkResult.ok(JsonObject(emptyMap())) }, endpoints = { fake }).run()
        }
        muse.awaitRegistered(1)
        assertEquals("http://127.0.0.1:18765/fetch_vms", seen.single())
        assertEquals("ws://127.0.0.1:18765/v1/noise?vm_id=vm-fake", opened.single())
        assertEquals("/v1/noise", URI(opened.single()).path)
    }
}
