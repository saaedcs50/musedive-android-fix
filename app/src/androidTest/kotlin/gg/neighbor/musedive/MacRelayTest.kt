// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive

import android.net.LocalSocket
import androidx.test.core.app.ActivityScenario
import gg.neighbor.musedive.debug.TestTargetActivity
import gg.neighbor.musedive.pairing.PairingService
import android.net.LocalSocketAddress
import androidx.test.platform.app.InstrumentationRegistry
import gg.neighbor.musedive.pairing.MacPipe
import gg.neighbor.musedive.core.pairing.MacRelay
import gg.neighbor.musedive.core.pairing.PairingResponder
import gg.neighbor.musedive.pairing.MacPairing
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class MacRelayTest {
    @Test(timeout = 12000) fun pairingStaysForegroundUntilCancelled() = runBlocking {
        ActivityScenario.launch(TestTargetActivity::class.java).use { target ->
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val job = launch(Dispatchers.Main) {
                PairingService.duringSetup(context) { awaitCancellation() }
            }
            try {
                withTimeout(3000) { while (!PairingService.active) delay(50) }
                target.onActivity { it.moveTaskToBack(true) }
                delay(5500)
                assertTrue(PairingService.active)
            } finally {
                job.cancelAndJoin()
            }
            withTimeout(2000) { while (PairingService.active) delay(50) }
        }
    }

    @Test fun rejectsAppPeer() {
        MacPipe().use { pipe ->
            LocalSocket().use { client ->
                client.connect(LocalSocketAddress(MacPipe.NAME))
                assertFalse(pipe.acceptShell())
            }
        }
    }

    @Test(timeout = 8000) fun cancellingTheWaitReleasesTheSocket() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val job = launch(Dispatchers.Default) {
            MacPairing(context).run("mgst_fake_token") { error("unexpected state") }
        }
        withTimeout(3000) {
            while (true) {
                val connected = runCatching {
                    LocalSocket().use { it.connect(LocalSocketAddress(MacPipe.NAME)) }
                }.isSuccess
                if (connected) break
                delay(50)
            }
        }
        delay(100)
        job.cancelAndJoin()
        MacPipe().use { assertNotNull(it) }
    }

    @Test fun hostDiscovery() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("macRelay") == "true")
        MacPipe().use { pipe ->
            assertTrue(pipe.acceptShell())
            val fake = "mgst_fake_token"
            var ready = false
            try {
                runBlocking {
                    MacRelay(PairingResponder(PairingResponder.newSession(fake, "1.0"), fake))
                        .serve(pipe.socket.inputStream, pipe.socket.outputStream, { ready = true }, { error("unexpected") })
                }
            } catch (_: java.io.EOFException) {
                assertTrue(ready)
            }
        }
    }
}
