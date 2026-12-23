// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.pairing

import gg.neighbor.musedive.core.link.MuseApi
import gg.neighbor.musedive.core.link.MuseHttp
import gg.neighbor.musedive.core.link.RefreshVerdict
import gg.neighbor.musedive.core.muse.MusePairingRecord
import gg.neighbor.musedive.core.muse.MuseVmSelector

/**
 * Checks a pairing with Muse itself before it is saved: `/fetch_vms`, refreshing the device token on 401.
 * Once a refresh succeeds the old refresh token is dead, so every result after it carries the rotated record
 * ([Result.rotated]) for the caller to keep.
 */
object PairingCheck {
    sealed class Result {
        abstract val rotated: MusePairingRecord?

        /** [record] carries rotated tokens when a refresh was needed; [vmName] is shown to the owner. */
        data class Ok(val record: MusePairingRecord, val vmName: String, override val rotated: MusePairingRecord? = null) : Result()
        data class AuthFailed(override val rotated: MusePairingRecord? = null) : Result()
        data class NoNetwork(override val rotated: MusePairingRecord? = null) : Result()
    }

    // A transient failure after Bluetooth setup must not replay a single-use refresh.
    fun retryReads(http: MuseHttp) = MuseHttp { request ->
        var reply = http.send(request)
        if (request.method == "GET") {
            for (wait in listOf(400L, 1200L)) {
                if (reply != null && reply.status !in 502..504) break
                kotlinx.coroutines.delay(wait)
                reply = http.send(request)
            }
            if (reply?.status in 502..504) reply = null
        }
        reply
    }

    suspend fun verify(record: MusePairingRecord, appVersion: String, http: MuseHttp): Result {
        val agent = MuseApi.userAgent(appVersion)
        var current = record
        var rotated: MusePairingRecord? = null
        var reply = http.send(MuseApi.fetchVmsRequest(current, agent)) ?: return Result.NoNetwork()
        if (reply.status == 401) {
            when (val verdict = RefreshVerdict.of(http.send(MuseApi.refreshRequest(current, agent)))) {
                is RefreshVerdict.Rotated -> {
                    current = current.copy(accessToken = verdict.accessToken, refreshToken = verdict.refreshToken)
                    rotated = current
                }
                RefreshVerdict.Refused -> return Result.AuthFailed()
                RefreshVerdict.NoAnswer -> return Result.NoNetwork()
            }
            reply = http.send(MuseApi.fetchVmsRequest(current, agent)) ?: return Result.NoNetwork(rotated)
        }
        if (reply.status != 200) return Result.AuthFailed(rotated)
        val vms = MuseApi.parseVms(reply.body).orEmpty()
        val vm = MuseVmSelector.select(vms, current.preferredVmId)?.first ?: return Result.AuthFailed(rotated)
        return Result.Ok(current, vm.vmName.ifEmpty { vm.vmId }, rotated)
    }
}
