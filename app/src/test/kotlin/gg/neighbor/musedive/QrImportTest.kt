// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive

import gg.neighbor.musedive.core.pairing.PairingFile
import gg.neighbor.musedive.pairing.PairingImport
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class QrImportTest {
    @Test fun rejectsWebLinks() = rejected("https://example.org", PairingFile.Reason.NOT_JSON)

    @Test fun rejectsOtherHostsBeforeConnecting() = rejected(
        """{"node_id":"fake","access_token":"fake","refresh_token":"fake","api_url":"https://example.org"}""",
        PairingFile.Reason.HOST_NOT_ALLOWED,
    )

    private fun rejected(code: String, reason: PairingFile.Reason) = runBlocking {
        val result = PairingImport.importBytes(RuntimeEnvironment.getApplication(), code.toByteArray(), newOnly = true)
        assertEquals(reason, (result as PairingImport.Result.Rejected).reason)
    }
}
