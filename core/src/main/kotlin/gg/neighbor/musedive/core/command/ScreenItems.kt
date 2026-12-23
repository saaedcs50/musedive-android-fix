// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.command

import kotlin.math.roundToInt
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/** One text on the screen, its box in dp (origin top-left of the whole display). [ref] is the app's node handle. */
data class ScreenItem(
    val text: String,
    val left: Double,
    val top: Double,
    val right: Double,
    val bottom: Double,
    val editable: Boolean = false,
    val focused: Boolean = false,
    val checked: Boolean = false,
    val selected: Boolean = false,
    val hint: Boolean = false,
    val password: Boolean = false,
    val ref: Any? = null,
    /** The package of the window the text is in, when known. */
    val app: String? = null,
) {
    val centerX get() = (left + right) / 2
    val centerY get() = (top + bottom) / 2
    val width get() = right - left
    val height get() = bottom - top
}

/** What the screen shows right now, in dp. [packageName] is the active window's app; [visiblePackages] every window's. */
data class ScreenSnapshot(
    val width: Double,
    val height: Double,
    val items: List<ScreenItem>,
    val packageName: String? = null,
    val keyboardVisible: Boolean = false,
    val visiblePackages: Set<String> = setOfNotNull(packageName),
)

/** Turns the reader's raw nodes into the `texts` Muse gets: the iPhone's `{text, x, y, w, h}` shape and order. */
object ScreenItems {
    const val MAX_ITEMS = 300
    const val MAX_CHARS = 200
    const val PASSWORD_TEXT = "[password field]"
    /** Texts whose centres are within this share of the screen height count as one row (the iPhone's 0.015). */
    const val ROW_SHARE = 0.015

    fun arrange(raw: List<ScreenItem>, width: Double, height: Double): List<ScreenItem> {
        val cleaned = raw.mapNotNull { clip(it, width, height) }
            .map { if (it.password) it.copy(text = PASSWORD_TEXT) else it }
            .map { it.copy(text = shortened(it.text.trim())) }
            .filter { it.text.isNotEmpty() }
        return ordered(withoutRepeats(cleaned), height).take(MAX_ITEMS)
    }

    fun toJson(items: List<ScreenItem>): JsonArray = JsonArray(items.map(::entry))

    fun entry(item: ScreenItem): JsonObject = buildJsonObject {
        put("text", JsonPrimitive(item.text))
        put("x", JsonPrimitive(item.centerX.roundToInt()))
        put("y", JsonPrimitive(item.centerY.roundToInt()))
        put("w", JsonPrimitive(item.width.roundToInt()))
        put("h", JsonPrimitive(item.height.roundToInt()))
        if (item.editable) put("editable", JsonPrimitive(true))
        if (item.focused) put("focused", JsonPrimitive(true))
        if (item.checked) put("checked", JsonPrimitive(true))
        if (item.selected) put("selected", JsonPrimitive(true))
        if (item.hint) put("hint", JsonPrimitive(true))
        if (item.password) put("password", JsonPrimitive(true))
    }

    private fun shortened(text: String) = if (text.length > MAX_CHARS) text.take(MAX_CHARS - 1) + "…" else text

    private fun clip(item: ScreenItem, width: Double, height: Double): ScreenItem? {
        val l = item.left.coerceIn(0.0, width)
        val r = item.right.coerceIn(0.0, width)
        val t = item.top.coerceIn(0.0, height)
        val b = item.bottom.coerceIn(0.0, height)
        if (r - l < 1 || b - t < 1) return null
        return item.copy(left = l, top = t, right = r, bottom = b)
    }

    /** A container repeating a text inside its own box adds nothing: the innermost box stays (first one on a tie). */
    private fun withoutRepeats(items: List<ScreenItem>): List<ScreenItem> = items.filterIndexed { i, outer ->
        items.withIndex().none { (j, inner) ->
            j != i && inner.text == outer.text &&
                outer.left <= inner.left && outer.top <= inner.top && outer.right >= inner.right && outer.bottom >= inner.bottom &&
                (inner.width < outer.width || inner.height < outer.height || j < i)
        }
    }

    /**
     * Top to bottom, then left to right within a row. Rows are formed by walking down from the topmost text, so
     * the order is total (a pairwise "close enough" comparison is not transitive and breaks sorting).
     */
    private fun ordered(items: List<ScreenItem>, height: Double): List<ScreenItem> {
        val band = height * ROW_SHARE
        val byY = items.sortedWith(compareBy<ScreenItem> { it.centerY }.thenBy { it.centerX })
        val rows = mutableListOf<MutableList<ScreenItem>>()
        for (item in byY) {
            val row = rows.lastOrNull()
            if (row != null && item.centerY - row.first().centerY <= band) row += item else rows += mutableListOf(item)
        }
        return rows.flatMap { row -> row.sortedBy { it.centerX } }
    }
}

/** A fingerprint of what is on the screen, to tell whether an action changed it. */
object TreeSignature {
    fun of(snapshot: ScreenSnapshot): Int = snapshot.items.map {
        listOf(it.text, it.left.roundToInt(), it.top.roundToInt(), it.right.roundToInt(), it.bottom.roundToInt(),
            it.checked, it.selected, it.focused)
    }.hashCode() * 31 + (snapshot.packageName?.hashCode() ?: 0)
}
