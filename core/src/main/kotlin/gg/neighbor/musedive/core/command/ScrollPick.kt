// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.command

/** Which scrollable view an up or down scroll should move. */
object ScrollPick {
    /**
     * A scrollable view in tree order (parents before children). [horizontal]: it offers sideways scrolling or
     * paging, or lays its items out in a single row; [vertical]: it offers up/down scrolling or paging.
     */
    data class Candidate(val area: Int, val horizontal: Boolean, val vertical: Boolean)

    /**
     * The largest view that may scroll vertically, the deeper one on equal size (a list inside a pager of the
     * same size). A view that only moves sideways is never chosen, as scrolling it would switch the page or tab.
     */
    fun vertical(candidates: List<Candidate>): Int? {
        var best: Int? = null
        candidates.forEachIndexed { index, c ->
            if (c.horizontal && !c.vertical) return@forEachIndexed
            if (best == null || c.area >= candidates[best!!].area) best = index
        }
        return best
    }
}
