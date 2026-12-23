// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.pairing

import android.content.Context
import gg.neighbor.musedive.BuildConfig
import gg.neighbor.musedive.core.pairing.MacRelay
import gg.neighbor.musedive.core.pairing.PairingResponder
import kotlinx.coroutines.*

class MacPairing(context: Context) {
    private val provisioner = PairingProvisioner(context)
    sealed class State {
        data object Waiting : State()
        data object Advertising : State()
        data object Checking : State()
        data class Paired(val vm: String) : State()
        data object Failed : State()
        data object Rejected : State()
        data class Offline(val reason: String) : State()
        data object Storage : State()
    }

    suspend fun run(token: String, update: (State) -> Unit) {
        try {
            var reason = "HTTP"
            withTimeout(300_000) {
                MacPipe().use { pipe ->
                    // Closing the socket unblocks accept/read even when the owner leaves or cancels.
                    val closer = launch(start = CoroutineStart.UNDISPATCHED) {
                        try { awaitCancellation() } finally { pipe.close() }
                    }
                    try {
                        val result = withContext(Dispatchers.IO) {
                            while (!pipe.acceptShell()) ensureActive()
                            val peer = PairingResponder(PairingResponder.newSession(token, BuildConfig.VERSION_NAME), token)
                            val socket = pipe.socket
                            MacRelay(peer).serve(socket.inputStream, socket.outputStream, {
                                update(State.Advertising)
                            }) { record ->
                                update(State.Checking)
                                val result = provisioner.provision(record) { update(State.Paired(it)) }
                                reason = provisioner.offlineReason
                                result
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
            }
        } catch (_: TimeoutCancellationException) {
            update(State.Failed)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            update(State.Failed)
        }
    }
}
