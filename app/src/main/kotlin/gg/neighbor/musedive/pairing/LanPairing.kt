// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.pairing

import android.content.Context
import gg.neighbor.musedive.BuildConfig
import gg.neighbor.musedive.core.pairing.MacRelay
import gg.neighbor.musedive.core.pairing.PairingResponder
import gg.neighbor.musedive.core.pairing.RelayHandshake
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/**
 * Pairing through a borrowed Android phone instead of a Mac: the borrowed phone runs MuseDive in relay
 * mode, advertises the setup service over Bluetooth, and forwards packets here over the local network.
 * It needs no Muse account and no SDK token; pairing keys and the Muse check stay on this phone, exactly
 * as with the Mac relay. The one-time code shown here is what authorizes that relay for this window.
 */
class LanPairing(context: Context) {
    private val provisioner = PairingProvisioner(context)

    sealed class State {
        data class Listening(val address: String, val port: Int, val code: String) : State()
        data object Advertising : State()
        data object Checking : State()
        data class Paired(val vm: String) : State()
        data object Failed : State()
        data object Rejected : State()
        data class Offline(val reason: String) : State()
        data object Storage : State()
    }

    suspend fun run(token: String, update: (State) -> Unit) {
        var server: ServerSocket? = null
        var socket: Socket? = null
        try {
            var reason = "HTTP"
            withTimeout(300_000) {
                val code = RelayHandshake.newCode()
                val listening = ServerSocket(0).also { server = it }
                val address = localAddress() ?: throw IllegalStateException("no local address")
                update(State.Listening(address, listening.localPort, code))
                // Closing the sockets unblocks accept/read even when the owner leaves or cancels.
                val closer = launch(start = CoroutineStart.UNDISPATCHED) {
                    try { awaitCancellation() } finally {
                        runCatching { socket?.close() }
                        runCatching { listening.close() }
                    }
                }
                try {
                    val result = withContext(Dispatchers.IO) {
                        var accepted: Socket? = null
                        var attempts = 0
                        while (accepted == null) {
                            ensureActive()
                            val candidate = listening.accept()
                            candidate.soTimeout = 10_000
                            val ok = runCatching { RelayHandshake.verify(candidate.inputStream, code) }
                                .getOrDefault(false)
                            if (ok) {
                                accepted = candidate
                            } else {
                                runCatching { candidate.close() }
                                if (++attempts >= RelayHandshake.MAX_ATTEMPTS) {
                                    throw IllegalStateException("relay code attempts")
                                }
                            }
                        }
                        socket = accepted
                        accepted.soTimeout = 180_000
                        val peer = PairingResponder(
                            PairingResponder.newSession(token, BuildConfig.VERSION_NAME), token,
                        )
                        MacRelay(peer).serve(accepted.inputStream, accepted.outputStream, {
                            update(State.Advertising)
                        }) { record ->
                            update(State.Checking)
                            val provisioned = provisioner.provision(record) { update(State.Paired(it)) }
                            reason = provisioner.offlineReason
                            provisioned
                        }
                    }
                    when (result) {
                        MacRelay.Result.SAVED -> Unit
                        MacRelay.Result.REJECTED -> update(State.Rejected)
                        MacRelay.Result.OFFLINE -> update(State.Offline(reason))
                        MacRelay.Result.STORAGE_ERROR -> update(State.Storage)
                    }
                } finally {
                    closer.cancel()
                }
            }
        } catch (_: TimeoutCancellationException) {
            update(State.Failed)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            update(State.Failed)
        } finally {
            runCatching { socket?.close() }
            runCatching { server?.close() }
        }
    }

    /** The Wi-Fi/hotspot IPv4 address the borrowed phone can reach; site-local only. */
    private fun localAddress(): String? =
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.toList() }
            .filterIsInstance<Inet4Address>()
            .firstOrNull { it.isSiteLocalAddress }
            ?.hostAddress
}
