// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.pairing

import kotlin.test.Test
import kotlin.test.assertEquals

class PairingStartTest {
    @Test fun pasteOnlyAcceptsOneToken() {
        assertEquals("mgst_fake_token", PairingStart.pasted("  mgst_fake_token\n"))
        assertEquals(null, PairingStart.pasted(null))
        assertEquals(null, PairingStart.pasted("mgst_fake_token\nother content"))
        assertEquals(null, PairingStart.pasted("unrelated clipboard"))
    }

    @Test fun grantResumesWithoutSecondTap() {
        assertEquals(PairingStart.REQUEST, PairingStart.decide("mgst_fake_token", false))
        assertEquals(PairingStart.START, PairingStart.decide(" mgst_fake_token ", true, true))
    }

    @Test fun denialDoesNotLoopOrStart() {
        assertEquals(PairingStart.DENIED, PairingStart.decide("mgst_fake_token", false, true))
    }

    @Test fun missingOrLostInputNeverStarts() {
        assertEquals(PairingStart.INVALID, PairingStart.decide("", true, true))
        assertEquals(PairingStart.INVALID, PairingStart.decide("wrong", false))
    }
}
