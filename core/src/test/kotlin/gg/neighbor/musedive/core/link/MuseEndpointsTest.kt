// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.link

import gg.neighbor.musedive.core.muse.MusePairingRecord
import kotlin.test.Test
import kotlin.test.assertEquals

class MuseEndpointsTest {
    private val record = MusePairingRecord("gadget-abc123", "fake-access", "fake-refresh")

    @Test
    fun aPairingOnlyEverReachesTheProtocolsOwnServersOverTls() {
        val plain = MuseEndpoints.of(record)
        assertEquals("https://api.muse.ai", plain.apiRoot)
        assertEquals("wss://hatch.metaaivm.com/v1/noise?vm_id=vm-1", plain.noiseUrl("vm-1"))
        assertEquals("https://hatch-api.meta.ai", MuseEndpoints.of(record.copy(apiUrlV2 = "https://hatch-api.meta.ai")).apiRoot)
        for (evil in listOf("http://127.0.0.1:18765", "https://evil.example", "http://api.muse.ai")) {
            assertEquals("https://api.muse.ai", MuseEndpoints.of(record.copy(apiUrlV2 = evil)).apiRoot, evil)
        }
        for (evil in listOf("127.0.0.1:18765", "evil.example", "hatch.metaaivm.com.evil.example")) {
            assertEquals("wss://hatch.metaaivm.com", MuseEndpoints.of(record.copy(noiseHost = evil)).noiseRoot, evil)
        }
    }

    @Test
    fun requestsAndUrlsFollowTheEndpoints() {
        val fake = MuseEndpoints("http://127.0.0.1:18765", "ws://127.0.0.1:18765")
        assertEquals("http://127.0.0.1:18765/fetch_vms", MuseApi.fetchVmsRequest(record, "ua", fake.apiRoot).url)
        assertEquals("http://127.0.0.1:18765/device_token/refresh", MuseApi.refreshRequest(record, "ua", fake.apiRoot).url)
        assertEquals("ws://127.0.0.1:18765/v1/noise?vm_id=a+b%2Fc", fake.noiseUrl("a b/c"))
        assertEquals("https://api.muse.ai/fetch_vms", MuseApi.fetchVmsRequest(record, "ua").url, "the default stays the pairing's")
    }
}
