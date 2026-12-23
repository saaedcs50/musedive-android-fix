// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.muse

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Fake values only: nothing here is a real token. */
class MusePairingRecordTest {
    @Test
    fun optionalKeysTakeTheirDefaultsAsOnIphone() {
        val r = MusePairingRecord.fromJson(MuseJson.parseObject(
            """{"node_id":"gadget-abcdef","access_token":"fake-access","refresh_token":"fake-refresh","username":7}""",
        )!!)!!
        assertEquals("gadget-abcdef", r.nodeId)
        assertEquals("", r.username, "a wrong type is the default, as Swift's try? decode")
        assertEquals("https://api.muse.ai", r.apiUrlV2)
        assertEquals("hatch.metaaivm.com", r.noiseHost)
        assertNull(r.sdkToken)
        assertNull(MusePairingRecord.fromJson(MuseJson.parseObject("""{"node_id":"n","access_token":"a"}""")!!))
        assertNull(MusePairingRecord.fromJson(MuseJson.parseObject("""{"node_id":"n","access_token":"a","refresh_token":1}""")!!))
    }

    @Test
    fun roundTripsThroughTheSameKeys() {
        val r = MusePairingRecord("n", "fake-a", "fake-r", "u", "", "https://hatch-api.meta.ai", "hatch.metaaivm.com", "vm1", "mgst_fake")
        assertEquals(r, MusePairingRecord.fromJson(MuseJson.parseObject(MuseJson.sorted(r.toJson()))!!))
        assertEquals(
            setOf("node_id", "access_token", "refresh_token", "username", "api_url", "api_url_v2", "noise_host", "preferred_vm_id", "sdk_token"),
            r.toJson().keys,
        )
        assertFalse("sdk_token" in r.copy(sdkToken = null).toJson().keys, "no token, no key")
    }

    @Test
    fun printingARecordOrVmNeverShowsTokens() {
        val r = MusePairingRecord("n", "fake-access-secret", "fake-refresh-secret", sdkToken = "mgst_fakesecret")
        val text = r.toString()
        assertFalse("secret" in text)
        assertTrue("n" in text)
        assertFalse("fake-vm-secret" in MuseVm("v", "name", "wss://v.example/", "fake-vm-secret", true).toString())
    }

    @Test
    fun hostsOutsideTheProtocolListFallBack() {
        assertEquals("https://api.muse.ai", MuseServerHosts.apiRoot("https://evil.example"))
        assertEquals("https://hatch-api.meta.ai", MuseServerHosts.apiRoot("https://hatch-api.meta.ai"))
        assertEquals("https://api.muse.ai", MuseServerHosts.apiRoot(""))
        assertEquals("hatch.metaaivm.com", MuseServerHosts.noiseHost("evil.example"))
        assertTrue(MuseServerHosts.apiAllowed(null))
        assertFalse(MuseServerHosts.noiseAllowed("evil.example"))
    }
}
