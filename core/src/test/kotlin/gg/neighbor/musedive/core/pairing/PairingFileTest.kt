// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.pairing

import gg.neighbor.musedive.core.pairing.PairingFile.Reason
import gg.neighbor.musedive.core.pairing.PairingFile.Result
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs

/** Fake values only: the shape is the Mac script's output, the tokens are made up. */
class PairingFileTest {
    private val scriptOutput = """
        {"access_token":"fake-access","api_url":"","api_url_v2":"https://api.muse.ai","node_id":"gadget-0a1b2c",
         "noise_host":"hatch.metaaivm.com","preferred_vm_id":"","refresh_token":"hatch_refresh:fake-refresh",
         "sdk_token":"mgst_fakefakefake","username":""}
    """.trimIndent()

    private fun parse(text: String) = PairingFile.parse(text.encodeToByteArray())

    @Test
    fun theMacScriptsFileImports() {
        val record = assertIs<Result.Ok>(parse(scriptOutput)).record
        assertEquals("gadget-0a1b2c", record.nodeId)
        assertEquals("fake-access", record.accessToken)
        assertEquals("hatch_refresh:fake-refresh", record.refreshToken)
        assertEquals("mgst_fakefakefake", record.sdkToken)
        assertEquals("https://api.muse.ai", record.apiUrlV2)
    }

    @Test
    fun aByteOrderMarkSurroundingSpaceAndOlderFilesWithoutOptionalKeysAreFine() {
        assertIs<Result.Ok>(PairingFile.parse(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + "\n $scriptOutput \n".encodeToByteArray()))
        val minimal = assertIs<Result.Ok>(parse("""{"node_id":"n","access_token":"a","refresh_token":"r"}""")).record
        assertEquals("hatch.metaaivm.com", minimal.noiseHost)
        assertEquals(null, minimal.sdkToken)
    }

    @Test
    fun brokenFilesAreRejectedWithoutQuotingThem() {
        assertEquals(Result.Rejected(Reason.NOT_JSON), parse("node_id=x"))
        assertEquals(Result.Rejected(Reason.NOT_JSON), parse("[1]"))
        assertEquals(Result.Rejected(Reason.MISSING_FIELD, "refresh_token"), parse("""{"node_id":"n","access_token":"a","refresh_token":""}"""))
        assertEquals(Result.Rejected(Reason.MISSING_FIELD, "node_id"), parse("""{"node_id":1,"access_token":"a","refresh_token":"r"}"""))
        assertEquals(Result.Rejected(Reason.TOO_LARGE), PairingFile.parse(ByteArray(PairingFile.MAX_BYTES + 1) { ' '.code.toByte() }))
        val rejected = parse(scriptOutput.replace("fake-access", "").replace("\"node_id\":\"gadget-0a1b2c\"", "\"node_id\":\"\""))
        assertFalse("fake" in rejected.toString())
    }

    @Test
    fun hostsOutsideTheProtocolsServerListAreRefused() {
        assertEquals(Result.Rejected(Reason.HOST_NOT_ALLOWED, "api_url_v2"),
            parse(scriptOutput.replace("\"api_url_v2\":\"https://api.muse.ai\"", "\"api_url_v2\":\"https://evil.example\"")))
        assertEquals(Result.Rejected(Reason.HOST_NOT_ALLOWED, "noise_host"),
            parse(scriptOutput.replace("hatch.metaaivm.com", "evil.example")))
        assertEquals(Result.Rejected(Reason.HOST_NOT_ALLOWED, "api_url"),
            parse(scriptOutput.replace("\"api_url\":\"\"", "\"api_url\":\"http://api.muse.ai\"")))
        assertIs<Result.Ok>(parse(scriptOutput.replace("https://api.muse.ai", "https://hatch-api.meta.ai")))
    }

    @Test
    fun aBadPreferredVmIsDroppedNotFatal() {
        val record = assertIs<Result.Ok>(parse(scriptOutput.replace("\"preferred_vm_id\":\"\"", "\"preferred_vm_id\":\"has space\""))).record
        assertEquals("", record.preferredVmId)
    }
}
