// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.muse

import kotlin.test.Test
import kotlin.test.assertEquals

class MuseBleConstantsTest {
    @Test
    fun advertisedNameUsesTheNodeIdSuffix() {
        assertEquals("MuseGadget-1A2B3C", MuseBleConstants.advertisedName("gadget-1a2b3c"))
        assertEquals("MuseGadget-000000", MuseBleConstants.advertisedName("gadget-nope"))
        assertEquals("MuseGadget-000000", MuseBleConstants.advertisedName(""))
    }

    @Test
    fun linkSetupFlagsMarkAnUnpairedBleGadget() {
        assertEquals(0xFFFF, MuseBleConstants.LINK_SETUP_COMPANY_ID)
        assertEquals(0x02.toByte(), MuseBleConstants.LINK_ADV_BLE_GADGET)
    }
}
