// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.pairing

import gg.neighbor.musedive.core.link.HttpReply
import gg.neighbor.musedive.core.link.HttpRequest
import gg.neighbor.musedive.core.link.MuseHttp
import gg.neighbor.musedive.core.muse.MusePairingRecord
import gg.neighbor.musedive.core.pairing.PairingCheck.Result
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlinx.coroutines.test.runTest

/** Fake tokens only. */
class PairingCheckTest {
    private val record = MusePairingRecord("gadget-abc123", "fake-access-1", "hatch_refresh:fake-refresh-1")
    private val vmList = """{"vm_list":[{"vm_id":"vm-a","vm_name":"Home","vm_ws_url":"wss://vm-a.example/","vm_auth_token":"t","default":true}]}"""
    private val rotatedBody = """{"access_token":"fake-access-2","refresh_token":"fake-refresh-2"}"""

    private fun http(vararg replies: HttpReply?): MuseHttp {
        val queue = ArrayDeque(replies.toList())
        return MuseHttp { _: HttpRequest -> queue.removeFirst() }
    }

    private fun reply(status: Int, body: String = "") = HttpReply(status, body.encodeToByteArray())

    private suspend fun check(vararg replies: HttpReply?) = PairingCheck.verify(record, "0.1.0", http(*replies))

    @Test
    fun retryOnlyReadsAndKeepRotatedCredentials() = runTest {
        val calls = mutableListOf<String>()
        val replies = ArrayDeque(listOf(null, reply(401), reply(200, rotatedBody), reply(503), reply(200, vmList)))
        val transport = PairingCheck.retryReads(MuseHttp {
            calls += it.method
            replies.removeFirst()
        })
        val ok = assertIs<Result.Ok>(PairingCheck.verify(record, "test", transport))
        assertEquals("fake-access-2", ok.record.accessToken)
        assertEquals(listOf("GET", "GET", "POST", "GET", "GET"), calls)
    }

    @Test
    fun boundedReadsAndNoRefreshReplay() = runTest {
        for (answers in listOf(listOf(null, null, null), listOf(reply(401), null))) {
            val transport = PairingCheck.retryReads(http(*answers.toTypedArray()))
            assertIs<Result.NoNetwork>(PairingCheck.verify(record, "test", transport))
        }
    }

    @Test
    fun aWorkingPairingNamesItsVm() = runTest {
        val ok = assertIs<Result.Ok>(check(reply(200, vmList)))
        assertEquals("Home", ok.vmName)
        assertEquals(record, ok.record)
    }

    @Test
    fun rotatedTokensSurviveEveryLaterFailure() = runTest {
        for (second in listOf(null, reply(500), reply(200, """{"vm_list":[]}"""))) {
            val result = check(reply(401), reply(200, rotatedBody), second)
            assertEquals("fake-refresh-2", result.rotated?.refreshToken, "after $second")
        }
        assertEquals("fake-refresh-2", assertIs<Result.Ok>(check(reply(401), reply(200, rotatedBody), reply(200, vmList))).record.refreshToken)
    }

    @Test
    fun aRefreshWithoutAnAnswerIsANetworkProblem() = runTest {
        assertIs<Result.NoNetwork>(check(reply(401), null))
        assertIs<Result.NoNetwork>(check(reply(401), reply(503)))
        val refused = assertIs<Result.AuthFailed>(check(reply(401), reply(401)))
        assertNull(refused.rotated)
    }
}
