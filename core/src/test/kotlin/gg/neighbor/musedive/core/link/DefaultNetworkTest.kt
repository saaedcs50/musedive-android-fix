// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.link

import kotlin.test.Test
import kotlin.test.assertEquals

class DefaultNetworkTest {
    @Test
    fun onlyAMoveToAnotherNetworkIsASwitch() {
        val net = DefaultNetwork()
        assertEquals(false, net.available(100), "the first report when the watch starts")
        assertEquals(false, net.available(100), "the same network again")
        assertEquals(true, net.available(200), "Wi-Fi to mobile data")
        assertEquals(true, net.available(100), "back on Wi-Fi")
        assertEquals(false, net.available(100), "the same network reported again: its link may still be good")
    }
}
