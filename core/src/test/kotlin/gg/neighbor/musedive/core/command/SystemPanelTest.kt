package gg.neighbor.musedive.core.command

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SystemPanelTest {
    private val ui = "com.android.systemui"

    @Test fun panelsButNotBars() {
        assertTrue(OwnerPolicy.isSystemPanel(ui, 411.0, 914.0, 411.0))
        assertTrue(OwnerPolicy.isSystemPanel(ui, 395.0, 110.0, 411.0))
        assertFalse(OwnerPolicy.isSystemPanel(ui, 411.0, 40.0, 411.0))
        assertFalse(OwnerPolicy.isSystemPanel(ui, 48.0, 411.0, 914.0))
        assertFalse(OwnerPolicy.isSystemPanel("com.example", 411.0, 914.0, 411.0))
    }

    @Test fun hiddenOnlyWhenTheOwnerBlocksSomething() {
        val policy = OwnerPolicy(blockedPackages = setOf("self"))
        assertEquals(policy, policy.hidingPanels(emptySet()))
        assertTrue(policy.hidingPanels(setOf("bank")).blocksAny(listOf(OwnerPolicy.SYSTEM_PANEL)))
    }
}
