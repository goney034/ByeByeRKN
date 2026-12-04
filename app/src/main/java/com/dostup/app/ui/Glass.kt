package com.dostup.app.ui

import androidx.compose.foundation.border
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp

/**
 * Fork: "glass" look for buttons: a see-through fill that is lighter at the top, and a thin edge that
 * catches the light on one corner. Compose cannot blur what is behind a view on every Android version,
 * so the glass is made of translucency and edge light only, which looks the same everywhere.
 *
 * @param focused a remote or keyboard is on it: the edge turns brand colour.
 * @param tint a colour that washes the glass, for the selected or the main button.
 */
fun Modifier.glass(shape: Shape, focused: Boolean = false, tint: Color? = null): Modifier =
    this
        .clip(shape)
        .drawBehind {
            val dark = AppTheme.isDark
            val top = if (dark) Color.White.copy(alpha = 0.16f) else Color.White.copy(alpha = 0.90f)
            val bottom = if (dark) Color.White.copy(alpha = 0.05f) else Color.White.copy(alpha = 0.50f)
            drawRect(Brush.verticalGradient(listOf(top, bottom)))
            if (tint != null) drawRect(tint.copy(alpha = if (dark) 0.16f else 0.14f))
            // A faint shine in the upper part, like light on a glass edge.
            drawRect(
                Brush.verticalGradient(
                    0f to Color.White.copy(alpha = if (dark) 0.10f else 0.35f),
                    0.5f to Color.Transparent,
                    startY = 0f,
                    endY = size.height,
                ),
            )
        }
        .border(
            if (focused) 2.dp else 1.dp,
            if (focused) Brush.linearGradient(listOf(Palette.brand, Palette.brand)) else edgeBrush(),
            shape,
        )

private fun edgeBrush(): Brush {
    val dark = AppTheme.isDark
    val light = if (dark) Color.White.copy(alpha = 0.38f) else Color.White
    val shade = if (dark) Color.White.copy(alpha = 0.06f) else Color.Black.copy(alpha = 0.10f)
    return Brush.linearGradient(listOf(light, shade), start = Offset.Zero, end = Offset(300f, 300f))
}
