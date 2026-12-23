// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.ui.theme

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

/**
 * A key on the instrument: a thin rim, a shadow under its lower edge, and on press it sinks 1 dp, loses the
 * shadow and ticks. [fill] makes it a coloured key (black text), for the one main action or Stop.
 */
@Composable
fun Key(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    fill: Color? = null,
    enabled: Boolean = true,
    style: TextStyle = MuseType.keySmall,
    content: @Composable RowScope.() -> Unit,
) {
    val palette = LocalPalette.current
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val down = pressed && enabled
    val haptics = LocalHapticFeedback.current
    LaunchedEffect(down) { if (down) haptics.performHapticFeedback(HapticFeedbackType.KeyboardTap) }
    val shape = ContinuousShape(Radius.key)
    val shadow = Color.Black.copy(alpha = if (palette.dark) 0.9f else 0.24f)
    Row(
        modifier
            .graphicsLayer {
                translationY = if (down) 1.dp.toPx() else 0f
                alpha = if (enabled) 1f else 0.5f
            }
            .drawBehind {
                if (down) return@drawBehind
                val outline = shape.createOutline(size, layoutDirection, this)
                translate(top = 3.dp.toPx()) { drawOutline(outline, shadow) }
                if (palette.dark) translate(top = 1.5.dp.toPx()) { drawOutline(outline, Color.White.copy(alpha = 0.24f)) }
            }
            .background(fill ?: palette.key, shape)
            .border(0.5.dp, if (fill == null) palette.hairline else Color.Black.copy(alpha = 0.12f), shape)
            .border(1.dp, Brush.verticalGradient(0f to Color.White.copy(alpha = 0.16f), 0.5f to Color.Transparent), shape)
            .clickable(source, indication = null, enabled = enabled, role = Role.Button, onClick = onClick)
            .defaultMinSize(minHeight = 44.dp)
            .padding(horizontal = Space.l, vertical = Space.s),
        horizontalArrangement = Arrangement.spacedBy(Space.s, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CompositionLocalProvider(
            LocalContentColor provides if (fill == null) palette.ink else Color.Black,
            LocalTextStyle provides style,
        ) { content() }
    }
}

@Composable
fun Key(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    fill: Color? = null,
    enabled: Boolean = true,
    style: TextStyle = MuseType.keySmall,
) = Key(onClick, modifier, fill, enabled, style) { Text(text, textAlign = TextAlign.Center) }
