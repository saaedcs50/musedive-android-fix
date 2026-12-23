// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.setup

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AccessibilityServicesTest {
    private val ours = "gg.neighbor.musedive/gg.neighbor.musedive.a11y.PilotAccessibilityService"

    @Test
    fun addsWithoutDroppingOtherServices() {
        assertEquals(ours, AccessibilityServices.with(null, ours))
        assertEquals(ours, AccessibilityServices.with("", ours))
        assertEquals(ours, AccessibilityServices.with("null", ours))
        assertEquals("com.example/com.example.Service:$ours", AccessibilityServices.with("com.example/com.example.Service", ours))
    }

    @Test
    fun alreadyEnabledWritesNothing() {
        assertNull(AccessibilityServices.with(ours, ours))
        assertNull(AccessibilityServices.with("com.example/com.example.Service:$ours", ours))
    }

    @Test
    fun validatesShellArguments() {
        assertTrue(AccessibilityServices.looksLikeComponent(ours))
        assertFalse(AccessibilityServices.looksLikeComponent("$ours;rm -rf /"))
        assertTrue(AccessibilityServices.looksLikePackage("gg.neighbor.musedive"))
        assertFalse(AccessibilityServices.looksLikePackage("gg.neighbor.musedive;id"))
        assertFalse(AccessibilityServices.looksLikePackage("musedive"))
    }
}
