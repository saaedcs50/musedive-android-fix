// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.avatar

import android.animation.ValueAnimator
import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import kotlin.math.floor

/**
 * Muse on black, drawn by the gadget's renderer and blown up in whole device pixels without smoothing. It moves
 * at 25 frames a second; [still], the system's "remove animations" setting, or a missing renderer hold a portrait
 * of the look instead. Bump [cheers] to make Muse hop.
 */
@Composable
fun MuseAvatar(look: MuseLook, modifier: Modifier = Modifier, still: Boolean = false, cheers: Int = 0) {
    val frozen = !MusePixel.available || still || !ValueAnimator.areAnimatorsEnabled()
    val bitmap = remember { Bitmap.createBitmap(MusePixel.SIZE, MusePixel.SIZE, Bitmap.Config.ARGB_8888) }
    val image = remember(bitmap) { bitmap.asImageBitmap() }
    val pixels = remember { IntArray(MusePixel.SIZE * MusePixel.SIZE) }
    var shown by remember { mutableIntStateOf(0) }
    val current by rememberUpdatedState(look)
    val clock = remember { MuseClock() }

    if (frozen) {
        val portrait = remember(look.copy(level = null)) { MuseStills.frame(look, happy = false) }
        LaunchedEffect(portrait) {
            if (portrait == null) return@LaunchedEffect
            bitmap.setPixels(portrait, 0, MusePixel.SIZE, 0, 0, MusePixel.SIZE, MusePixel.SIZE)
            shown++
        }
    } else {
        LaunchedEffect(cheers) {
            if (cheers != 0) clock.cheer(withFrameNanos { it } / NANOS)
        }
        LaunchedEffect(Unit) {
            while (true) {
                val time = withFrameNanos { it } / NANOS
                if (clock.hasFrame(time)) continue
                if (MusePixel.render(MusePixel.Renderer.LIVE, clock.pose(current, time), pixels)) {
                    bitmap.setPixels(pixels, 0, MusePixel.SIZE, 0, 0, MusePixel.SIZE, MusePixel.SIZE)
                    shown++
                }
            }
        }
    }

    Canvas(modifier) {
        drawRect(Color.Black)
        if (shown == 0) return@Canvas
        val cell = floor(minOf(size.width, size.height) / MusePixel.SIZE).coerceAtLeast(1f)
        val side = (cell * MusePixel.SIZE).toInt()
        val origin = IntOffset(((size.width - side) / 2).toInt(), ((size.height - side) / 2).toInt())
        drawImage(
            image, IntOffset.Zero, IntSize(MusePixel.SIZE, MusePixel.SIZE), origin, IntSize(side, side),
            filterQuality = FilterQuality.None,
        )
        if (cell >= GRID_FROM_CELL) drawGrid(origin, cell)
    }
}

/** The gadget's lamp colour for a look, or null when the renderer is missing. */
fun museAccent(look: MuseLook): Color? =
    MusePixel.accent(look.mode, MusePose.worksIn(look))?.let { Color(0xFF000000.toInt() or it) }

/** Thin dark seams between the cells, as on the gadget's panel. */
private fun DrawScope.drawGrid(origin: IntOffset, cell: Float) {
    val seam = Color.Black.copy(alpha = 0.14f)
    val side = cell * MusePixel.SIZE
    for (i in 1 until MusePixel.SIZE) {
        val at = i * cell
        drawLine(seam, Offset(origin.x + at, origin.y.toFloat()), Offset(origin.x + at, origin.y + side), 1f)
        drawLine(seam, Offset(origin.x.toFloat(), origin.y + at), Offset(origin.x + side, origin.y + at), 1f)
    }
}

private const val NANOS = 1_000_000_000.0
private const val GRID_FROM_CELL = 3f
