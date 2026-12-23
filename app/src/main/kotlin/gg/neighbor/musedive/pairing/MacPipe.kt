// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.pairing

import android.net.LocalServerSocket
import android.net.LocalSocket
import android.system.Os
import android.system.OsConstants
import java.io.Closeable

/** ADB forwarding enters as shell. A local app cannot act as the owner's Mac. */
class MacPipe : Closeable {
    private val server = LocalServerSocket(NAME)
    @Volatile private var peer: LocalSocket? = null
    val socket get() = checkNotNull(peer)

    fun acceptShell(): Boolean {
        val candidate = server.accept()
        peer = candidate
        if (candidate.peerCredentials.uid != 2000) {
            candidate.close()
            peer = null
            return false
        }
        candidate.soTimeout = 180_000
        return true
    }

    override fun close() {
        runCatching { Os.shutdown(server.fileDescriptor, OsConstants.SHUT_RDWR) }
        runCatching { server.close() }
        peer?.let {
            runCatching { it.shutdownInput() }
            runCatching { it.shutdownOutput() }
            runCatching { it.close() }
        }
    }

    companion object {
        const val NAME = "gg.neighbor.musedive.setup.v1"
    }
}
