// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.ui.theme

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection

/**
 * A rounded rectangle whose corners ease into the edges (no jump in curvature), like the iPhone app's continuous
 * corners; plain circular corners look stiff on keys and the display.
 */
class ContinuousShape(private val radius: Dp) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val r = minOf(with(density) { radius.toPx() }, minOf(size.width, size.height) / 2 / REACH)
        val (w, h) = size
        val path = Path()
        path.moveTo(REACH * r, 0f)
        // Clockwise from the top-right. For each corner: where it is, and how the distances along the edge it leaves
        // (u) and the edge it meets (v) map to x and y.
        corner(path, r) { u, v -> Offset(w - u, v) }
        corner(path, r) { u, v -> Offset(w - v, h - u) }
        corner(path, r) { u, v -> Offset(u, h - v) }
        corner(path, r) { u, v -> Offset(v, u) }
        path.close()
        return Outline.Generic(path)
    }

    private fun corner(path: Path, r: Float, at: (Float, Float) -> Offset) {
        fun point(i: Int) = at(CORNER[i].first * r, CORNER[i].second * r)
        val start = point(0)
        path.lineTo(start.x, start.y)
        for (i in 1 until CORNER.size step 3) {
            val (c1, c2, end) = Triple(point(i), point(i + 1), point(i + 2))
            path.cubicTo(c1.x, c1.y, c2.x, c2.y, end.x, end.y)
        }
    }

    override fun equals(other: Any?) = other is ContinuousShape && other.radius == radius
    override fun hashCode() = radius.hashCode()

    private companion object {
        /** How far along each edge a corner reaches, in radii. */
        const val REACH = 1.52866483f

        /**
         * One corner in radii as (u, v): the start, then control, control, end for each curve. Where a control
         * repeats the previous end, the piece is straight.
         */
        val CORNER = listOf(
            REACH to 0f,
            1.08849323f to 0f, 0.86840689f to 0f, 0.66993427f to 0.06549600f,
            0.66993427f to 0.06549600f, 0.63149399f to 0.07491100f, 0.63149399f to 0.07491100f,
            0.37282392f to 0.16905899f, 0.16905899f to 0.37282392f, 0.07491100f to 0.63149399f,
            0.07491100f to 0.63149399f, 0.06549600f to 0.66993427f, 0.06549600f to 0.66993427f,
            0f to 0.86840689f, 0f to 1.08849323f, 0f to REACH,
        )
    }
}
