// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.link

import gg.neighbor.musedive.core.muse.MusePairingRecord
import gg.neighbor.musedive.core.muse.MuseServerHosts

/**
 * Where a link goes: the REST root (`/fetch_vms`, `/device_token/refresh`) and the root of the Noise WebSocket.
 * Release builds only ever use [of]; debug builds may point an emulator test's link at a fake Muse instead.
 */
class MuseEndpoints(val apiRoot: String, val noiseRoot: String) {
    fun noiseUrl(sessionId: String): String = MuseApi.noiseUrlAt(noiseRoot, sessionId)

    override fun toString() = "MuseEndpoints(apiRoot=$apiRoot, noiseRoot=$noiseRoot)"

    companion object {
        /** The pairing's servers when they are on the protocol's own list, else the defaults; always over TLS. */
        fun of(record: MusePairingRecord) =
            MuseEndpoints(MuseServerHosts.apiRoot(record.apiUrlV2), "wss://" + MuseServerHosts.noiseHost(record.noiseHost))
    }
}
