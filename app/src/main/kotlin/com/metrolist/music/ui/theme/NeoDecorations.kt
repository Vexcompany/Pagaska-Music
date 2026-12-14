/**
 * Pagaska Music Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 *
 * Abstract Neo Brutalism decorations: thin grid patterns, corner sparkles,
 * zigzag scribbles and diagonal strips. All of them draw with the existing
 * [NeoBrutalismPalette] tokens only, sit behind content (never over text or
 * buttons), and are static — none of them animate or follow scroll.
 *
 * Every decoration is automatically disabled in pure-black mode (see
 * [isNeoDecorationsEnabled]): on a pure-black background the extra shapes
 * would only add visual noise, so the composables draw nothing at all.
 */
package com.metrolist.music.ui.theme

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * True unless the app is in pure-black mode. Pure black is exposed by
 * [LocalPagaskaPureBlack] (provided by MetrolistTheme); a null value means
 * this composable is outside the theme, in which case decorations stay
 * enabled.
 */
@Composable
fun isNeoDecorationsEnabled(): Boolean = LocalPagaskaPureBlack.current != true

/**
 * Thin grid pattern drawn with [Canvas]. The caller decides the area via
 * [modifier] (typically `fillMaxWidth()` + a fixed height, or
 * `matchParentSize()` inside a header [androidx.compose.foundation.layout.Box]).
 * Draws nothing when [isNeoDecorationsEnabled] is false.
 */
@Composable
fun NeoGridPattern(modifier: Modifier = Modifier) {
    if (!isNeoDecorationsEnabled()) return
    val darkTheme = isPagaskaDarkTheme()
    val lineColor = if (darkTheme) NeoBrutalismPalette.OnDark else NeoBrutalismPalette.Ink
    Canvas(modifier = modifier) {
        val spacing = 24.dp.toPx()
        val lineAlpha = 0.07f
        var x = 0f
        while (x <= size.width) {
            drawLine(
                color = lineColor,
                start = Offset(x, 0f),
                end = Offset(x, size.height),
                strokeWidth = 1.dp.toPx(),
                alpha = lineAlpha,
            )
            x += spacing
        }
        var y = 0f
        while (y <= size.height) {
            drawLine(
                color = lineColor,
                start = Offset(0f, y),
                end = Offset(size.width, y),
                strokeWidth = 1.dp.toPx(),
                alpha = lineAlpha,
            )
            y += spacing
        }
    }
}

/**
 * One small shape for an empty card corner (a four-point sparkle star with
 * an ink outline). Place it in a corner that holds no text, e.g. with
 * `Modifier.align(Alignment.TopEnd).padding(12.dp).size(28.dp)`.
 * Draws nothing when [isNeoDecorationsEnabled] is false.
 */
@Composable
fun NeoCornerAccent(
    modifier: Modifier = Modifier,
    color: Color = NeoBrutalismPalette.Yellow,
) {
    if (!isNeoDecorationsEnabled()) return
    Canvas(modifier = modifier) {
        val radius = min(size.width, size.height) / 2f
        val center = Offset(size.width / 2f, size.height / 2f)
        val star = Path().apply { addSparkle(center, radius, radius * 0.28f) }
        drawPath(path = star, color = color)
        drawPath(
            path = star,
            color = NeoBrutalismPalette.Ink,
            style = Stroke(width = 1.5f.dp.toPx()),
        )
    }
}

/**
 * A zigzag scribble with a small pink star at its end, for empty and error
 * screens. The caller decides the size, e.g. `Modifier.size(120.dp, 24.dp)`.
 * Draws nothing when [isNeoDecorationsEnabled] is false.
 */
@Composable
fun NeoZigzagAccent(modifier: Modifier = Modifier) {
    if (!isNeoDecorationsEnabled()) return
    val darkTheme = isPagaskaDarkTheme()
    val lineColor = if (darkTheme) NeoBrutalismPalette.OnDark else NeoBrutalismPalette.Ink
    Canvas(modifier = modifier) {
        val zigzagWidth = size.width * 0.72f
        val teeth = 5
        val stepX = zigzagWidth / teeth
        val topY = size.height * 0.25f
        val bottomY = size.height * 0.75f
        val zigzag = Path().apply {
            moveTo(0f, bottomY)
            for (i in 1..teeth) {
                lineTo(stepX * i, if (i % 2 == 1) topY else bottomY)
            }
        }
        drawPath(
            path = zigzag,
            color = lineColor,
            style = Stroke(
                width = 2.5f.dp.toPx(),
                cap = StrokeCap.Round,
                join = StrokeJoin.Round,
            ),
        )
        val starRadius = min(size.width * 0.14f, size.height * 0.45f)
        val starCenter = Offset(size.width - starRadius, size.height / 2f)
        val star = Path().apply { addSparkle(starCenter, starRadius, starRadius * 0.28f) }
        drawPath(path = star, color = NeoBrutalismPalette.Pink)
        drawPath(
            path = star,
            color = NeoBrutalismPalette.Ink,
            style = Stroke(width = 1.5f.dp.toPx()),
        )
    }
}

/**
 * Diagonal stripes for an edge or divider (yellow / lime bands on
 * transparent). The caller decides the size via [modifier].
 * Draws nothing when [isNeoDecorationsEnabled] is false.
 *
 * Used on Player (below the transport row) and MiniPlayer (top edge of the
 * card): keep it on an edge with clear space so it never covers text or
 * controls.
 */
@Composable
fun NeoDiagonalStrip(modifier: Modifier = Modifier) {
    if (!isNeoDecorationsEnabled()) return
    Canvas(modifier = modifier) {
        val stripeWidth = 10.dp.toPx()
        val gap = 10.dp.toPx()
        val step = stripeWidth + gap
        val colors = listOf(NeoBrutalismPalette.Yellow, NeoBrutalismPalette.Lime)
        // 45-degree bands: each band runs from the bottom edge to the top
        // edge, so bands cover the area for any width/height.
        val span = size.width + size.height
        var offset = -size.height
        var index = 0
        while (offset < span) {
            val color = colors[index % colors.size]
            drawLine(
                color = color,
                start = Offset(offset, size.height),
                end = Offset(offset + size.height, 0f),
                strokeWidth = stripeWidth,
            )
            offset += step
            index++
        }
    }
}

/** Adds a four-point sparkle star centered at [center] to this path. */
private fun Path.addSparkle(center: Offset, outerRadius: Float, innerRadius: Float) {
    // 8 vertices: outer, inner, outer, inner... starting straight up.
    for (i in 0 until 8) {
        val radius = if (i % 2 == 0) outerRadius else innerRadius
        val angle = -PI / 2 + i * PI / 4
        val point = Offset(
            x = center.x + (radius * cos(angle)).toFloat(),
            y = center.y + (radius * sin(angle)).toFloat(),
        )
        if (i == 0) moveTo(point.x, point.y) else lineTo(point.x, point.y)
    }
    close()
}
