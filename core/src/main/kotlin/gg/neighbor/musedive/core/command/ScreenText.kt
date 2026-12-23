// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.command

import java.text.Normalizer
import java.util.Locale

/** Comparing screen texts with labels Muse names, as the iPhone does. */
object ScreenText {
    private val spaces = Regex("\\s+")

    /**
     * Case, width and spacing folded (the iPhone's `.caseInsensitive, .widthInsensitive` and collapsed spaces).
     * Only the half/full-width forms are normalised, so circled digits and the like stay as they are.
     */
    fun fold(text: String): String {
        val widened = buildString {
            for (c in text) {
                if (c.code in 0xFF00..0xFFEF || c == '　') append(Normalizer.normalize(c.toString(), Normalizer.Form.NFKC)) else append(c)
            }
        }
        return widened.lowercase(Locale.ROOT).split(spaces).filter { it.isNotEmpty() }.joinToString(" ")
    }

    /** Exact (folded) matches first; only when there is none, texts containing the label. */
    fun matches(items: List<ScreenItem>, label: String): List<ScreenItem> {
        val wanted = fold(label)
        if (wanted.isEmpty()) return emptyList()
        val exact = items.filter { fold(it.text) == wanted }
        return exact.ifEmpty { items.filter { fold(it.text).contains(wanted) } }
    }

    /** Exact (folded) matches of any of [labels]; plans never act on a partial match. */
    fun exactMatches(items: List<ScreenItem>, labels: List<String>): List<ScreenItem> {
        val wanted = labels.map(::fold).filter { it.isNotEmpty() }.toSet()
        return items.filter { fold(it.text) in wanted }
    }
}
