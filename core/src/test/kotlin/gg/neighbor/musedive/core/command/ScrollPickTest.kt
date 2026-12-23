// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.command

import gg.neighbor.musedive.core.command.ScrollPick.Candidate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ScrollPickTest {
    @Test
    fun aListInsideAPagerOfTheSameSizeIsTheOneThatScrolls() {
        val pager = Candidate(area = 1000, horizontal = true, vertical = false)
        val list = Candidate(area = 1000, horizontal = false, vertical = false)
        assertEquals(1, ScrollPick.vertical(listOf(pager, list)))
    }

    @Test
    fun onEqualSizeTheDeeperViewWinsAndLargerStillBeatsSmaller() {
        val outer = Candidate(1000, horizontal = false, vertical = true)
        val inner = Candidate(1000, horizontal = false, vertical = true)
        val small = Candidate(200, horizontal = false, vertical = true)
        assertEquals(1, ScrollPick.vertical(listOf(outer, inner, small)))
        assertEquals(0, ScrollPick.vertical(listOf(Candidate(2000, false, false), small)))
    }

    @Test
    fun onlySidewaysViewsLeaveTheSwipeToDoIt() {
        assertNull(ScrollPick.vertical(listOf(Candidate(1000, horizontal = true, vertical = false))))
        assertEquals(0, ScrollPick.vertical(listOf(Candidate(1000, horizontal = true, vertical = true))))
    }
}
