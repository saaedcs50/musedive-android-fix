// Portions translated from the Muse Gadget SDK (linux/src/musegadget/muse_api.py and link_client.py, commit 6a1630e),
// Copyright (c) Meta Platforms, Inc. and affiliates. Licensed under the Apache License, Version 2.0.
// Modified for MuseDive for Android. See NOTICE and THIRD_PARTY_NOTICES.md.
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.link

import gg.neighbor.musedive.core.muse.MusePairingRecord
import gg.neighbor.musedive.core.muse.MuseVmSelector
import gg.neighbor.musedive.core.muse.X25519KeySource
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject

/** Where the link is, for the app's status line and notification. */
sealed class LinkState {
    data object CheckingVm : LinkState()
    data object RefreshingToken : LinkState()
    data class Connecting(val sessionId: String) : LinkState()
    data object Connected : LinkState()
    data class Retrying(val reason: String, val delayMs: Long) : LinkState()
}

/** Why [GadgetConnection.run] stopped: the owner has to pair again either way. */
enum class LinkEnd { UNPAIRED, PAIR_AGAIN }

/** What a `/device_token/refresh` reply means for the pairing. */
sealed class RefreshVerdict {
    data class Rotated(val accessToken: String, val refreshToken: String) : RefreshVerdict()
    /** Muse said no (400, 401, 403) or answered 200 with something unreadable: the tokens are gone. */
    data object Refused : RefreshVerdict()
    /** No reply, a server error or rate limiting: try again later with the same tokens. */
    data object NoAnswer : RefreshVerdict()

    companion object {
        fun of(reply: HttpReply?): RefreshVerdict = when (reply?.status) {
            null -> NoAnswer
            200 -> MuseApi.parseRefresh(reply.body)?.let { Rotated(it.first, it.second) } ?: Refused
            400, 401, 403 -> Refused
            else -> NoAnswer
        }
    }
}

/** Waits between attempts: 2 s doubling to 20 s, back to 2 s after a success or when the network returns. */
class Backoff(private val startMs: Long = 2_000, private val maxMs: Long = 20_000) {
    @Volatile var currentMs = startMs
        private set

    fun next(): Long = currentMs.also { currentMs = minOf(it * 2, maxMs) }

    fun reset() {
        currentMs = startMs
    }
}

/**
 * Keeps this phone registered with the owner's Muse VM: `/fetch_vms` (refreshing the device token on 401), VM
 * selection, one [GadgetSession] at a time, and backoff between attempts. Rotated tokens go to [onRecordChanged]
 * at once, because the old refresh token stops working as soon as the new one is issued.
 */
class GadgetConnection(
    record: MusePairingRecord,
    private val http: MuseHttp,
    private val sockets: LinkSocketFactory,
    private val appVersion: String,
    private val onInvoke: suspend (command: String, params: JsonObject) -> JsonObject,
    private val onState: (LinkState) -> Unit = {},
    private val onRecordChanged: (MusePairingRecord) -> Unit = {},
    private val keys: X25519KeySource = X25519KeySource.Random,
    private val endpoints: (MusePairingRecord) -> MuseEndpoints = MuseEndpoints::of,
) {
    var record: MusePairingRecord = record
        private set

    /** The live session (for uploads and voice turns), or null between connections. */
    @Volatile var session: GadgetSession? = null
        private set

    private val backoff = Backoff()
    private val wake = Channel<Unit>(Channel.CONFLATED)
    @Volatile private var reopenNow = false

    /** Cuts the current wait short, e.g. when a network comes up. */
    fun reconnectNow() {
        backoff.reset()
        wake.trySend(Unit)
    }

    /**
     * The phone moved to another network ([DefaultNetwork]): the live link is closed and opened again at once,
     * without a backoff or a problem to show.
     */
    fun networkChanged() {
        reopenNow = true
        reconnectNow()
        session?.close()
    }

    suspend fun run(): LinkEnd {
        val userAgent = MuseApi.userAgent(appVersion)
        var rejectedInARow = 0
        var refreshedJustNow = false
        while (true) {
            onState(LinkState.CheckingVm)
            val where = endpoints(record)
            val reply = http.send(MuseApi.fetchVmsRequest(record, userAgent, where.apiRoot))
            if (reply?.status == 401) {
                // Refreshing again at once would spin, rotating the tokens on every turn.
                if (refreshedJustNow) pause("Muse refused the new token")
                onState(LinkState.RefreshingToken)
                val refresh = http.send(MuseApi.refreshRequest(record, userAgent, where.apiRoot))
                refreshedJustNow = false
                when (val verdict = RefreshVerdict.of(refresh)) {
                    is RefreshVerdict.Rotated -> {
                        record = record.copy(accessToken = verdict.accessToken, refreshToken = verdict.refreshToken)
                        onRecordChanged(record)
                        refreshedJustNow = true
                    }
                    RefreshVerdict.Refused -> return LinkEnd.PAIR_AGAIN
                    // The refresh token may still be good: losing the pairing over a dropped reply would force a re-pair.
                    RefreshVerdict.NoAnswer -> pause("token refresh: ${refresh?.let { "HTTP ${it.status}" } ?: "network"}")
                }
                continue
            }
            refreshedJustNow = false
            val vms = reply?.takeIf { it.status == 200 }?.let { MuseApi.parseVms(it.body) }.orEmpty()
            val selected = MuseVmSelector.select(vms, record.preferredVmId)
            if (selected == null) {
                pause(if (reply == null) "network" else "no Muse VM (HTTP ${reply.status})")
                continue
            }
            val (vm, sessionId) = selected
            onState(LinkState.Connecting(sessionId))
            // Wakes and switches from before this link are settled by opening it; they must not cut its next wait.
            wake.tryReceive()
            reopenNow = false
            val socket = sockets.open(where.noiseUrl(sessionId), MuseApi.noiseHeaders(vm.vmAuthToken, userAgent))
            val current = GadgetSession(
                socket = socket,
                registerParams = MuseApi.registerParams(record.nodeId, appVersion),
                onInvoke = onInvoke,
                onRegistered = {
                    backoff.reset()
                    onState(LinkState.Connected)
                },
                keys = keys,
            )
            session = current
            val outcome = try {
                current.run()
            } finally {
                session = null
            }
            if (reopenNow) {
                rejectedInARow = 0
                continue
            }
            when (outcome) {
                GadgetSession.Outcome.Unpaired -> return LinkEnd.UNPAIRED
                // A stale VM token: fetch a fresh one at once, but do not spin if the VM keeps refusing.
                GadgetSession.Outcome.AuthRejected -> if (++rejectedInARow > 1) pause("VM token refused")
                GadgetSession.Outcome.Forbidden -> pause("refused by Muse")
                is GadgetSession.Outcome.Closed -> pause(outcome.reason)
            }
            if (outcome != GadgetSession.Outcome.AuthRejected) rejectedInARow = 0
        }
    }

    private suspend fun pause(reason: String) {
        val ms = backoff.next()
        onState(LinkState.Retrying(reason, ms))
        withTimeoutOrNull(ms) { wake.receive() }
    }
}
