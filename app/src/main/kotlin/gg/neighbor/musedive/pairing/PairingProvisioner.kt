// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.pairing

import android.content.Context
import gg.neighbor.musedive.BuildConfig
import gg.neighbor.musedive.core.muse.MusePairingRecord
import gg.neighbor.musedive.core.pairing.MacRelay
import gg.neighbor.musedive.core.pairing.PairingCheck
import gg.neighbor.musedive.link.MuseClient
import gg.neighbor.musedive.link.MuseLinkService
import gg.neighbor.musedive.link.OkHttpMuseHttp
import gg.neighbor.musedive.museDive
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Verifies a provisioned record against Muse and saves it; shared by the Mac and borrowed-phone relays. */
class PairingProvisioner(context: Context) {
    private val app = context.applicationContext.museDive

    /** Fixed failure category for the UI ("DNS", "TLS", …); never a request value. */
    var offlineReason = "HTTP"
        private set

    suspend fun provision(record: MusePairingRecord, onPaired: (String) -> Unit): MacRelay.Result {
        val client = MuseClient.okHttp.newBuilder()
            .callTimeout(8, TimeUnit.SECONDS)
            .followRedirects(false)
            .build()
        val http = OkHttpMuseHttp(client) { error ->
            offlineReason = when (error) {
                is java.net.UnknownHostException -> "DNS"
                is javax.net.ssl.SSLException -> "TLS"
                is java.io.InterruptedIOException -> "timeout"
                is java.net.ConnectException -> "TCP"
                else -> "I/O"
            }
        }
        return when (val checked = PairingCheck.verify(record, BuildConfig.VERSION_NAME, PairingCheck.retryReads(http))) {
            is PairingCheck.Result.NoNetwork -> MacRelay.Result.OFFLINE
            is PairingCheck.Result.AuthFailed -> MacRelay.Result.REJECTED
            is PairingCheck.Result.Ok -> {
                currentCoroutineContext().ensureActive()
                if (!runCatching { app.pairing.saveNew(checked.record) }.getOrDefault(false)) {
                    MacRelay.Result.STORAGE_ERROR
                } else {
                    onPaired(checked.vmName)
                    MuseLinkService.instance?.restartLink()
                    MacRelay.Result.SAVED
                }
            }
        }
    }
}
