/**
 * Pagaska Music Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 *
 * Shared visual language for Pagaska's Neo Brutalism interface.
 * Keep these tokens independent from wallpaper/system dynamic colors.
 */
package com.metrolist.music.ui.theme

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.SliderColors
import androidx.compose.material3.SliderDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

object NeoBrutalismPalette {
    /** Canonical ink. Use this everywhere instead of hardcoding #111111, #171717 or Color.Black. */
    val Ink = Color(0xFF111111)
    val Paper = Color(0xFFFFFDF5)
    val PaperDark = Color(0xFF171717)
    val Panel = Color(0xFFFFFFFF)
    val PanelDark = Color(0xFF242424)
    val Muted = Color(0xFFECE9DF)
    val MutedDark = Color(0xFF303030)
    val Yellow = Color(0xFFF5E84B)
    val YellowDark = Color(0xFFE6D82F)
    val Lime = Color(0xFFB8F35A)
    val LimeDark = Color(0xFF9BD83D)
    val Pink = Color(0xFFFF70A6)
    /** Optional accents, not part of the core yellow / lime / pink trio. */
    val Blue = Color(0xFF83C9FF)
    val Orange = Color(0xFFFFA45B)
    val White = Color(0xFFFFFEF8)
    /** Text and outlines on dark surfaces. */
    val OnDark = Color(0xFFF8F6E9)
    val OnDarkMuted = Color(0xFFD0CEC5)
}

object NeoBrutalismMetrics {
    val Border: Dp = 2.dp
    val StrongBorder: Dp = 3.dp
    val ShadowOffset: Dp = 4.dp
    val SmallShadowOffset: Dp = 2.dp
    val Corner = 3.dp
    val PanelPadding = 16.dp
    val ElementGap = 12.dp
}

/**
 * Draws a crisp, unblurred offset shadow, then a flat bordered surface.
 * Use on cards, panels and tactile controls; avoid applying it to every row.
 *
 * Dark-mode aware: when no explicit colors are given, the surface becomes
 * [NeoBrutalismPalette.PanelDark], the outline becomes light so the border
 * stays visible, and the hard shadow stays [NeoBrutalismPalette.Ink].
 * Existing call sites keep working: all color parameters are optional and
 * keep their previous names.
 */
@Composable
fun Modifier.neoPanel(
    surface: Color? = null,
    outline: Color? = null,
    shadow: Color? = null,
    shadowOffset: Dp = NeoBrutalismMetrics.ShadowOffset,
    borderWidth: Dp = NeoBrutalismMetrics.Border,
    cornerRadius: Dp = NeoBrutalismMetrics.Corner,
): Modifier {
    val darkTheme = isSystemInDarkTheme()
    val resolvedSurface = surface ?: if (darkTheme) NeoBrutalismPalette.PanelDark else NeoBrutalismPalette.Panel
    val resolvedOutline = outline ?: if (darkTheme) NeoBrutalismPalette.OnDark else NeoBrutalismPalette.Ink
    val resolvedShadow = shadow ?: NeoBrutalismPalette.Ink
    val shape = RoundedCornerShape(cornerRadius)
    return this
        .drawBehind {
            val offset = shadowOffset.toPx()
            drawRoundRect(
                color = resolvedShadow,
                topLeft = Offset(offset, offset),
                size = size,
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(cornerRadius.toPx())
            )
        }
        .clip(shape)
        .background(resolvedSurface, shape)
        .border(borderWidth, resolvedOutline, shape)
}

/** Lighter card variant of [neoPanel]: same border, smaller hard shadow. */
@Composable
fun Modifier.neoCard(
    surface: Color? = null,
    outline: Color? = null,
    shadow: Color? = null,
    borderWidth: Dp = NeoBrutalismMetrics.Border,
    cornerRadius: Dp = NeoBrutalismMetrics.Corner,
): Modifier = neoPanel(
    surface = surface,
    outline = outline,
    shadow = shadow,
    shadowOffset = NeoBrutalismMetrics.SmallShadowOffset,
    borderWidth = borderWidth,
    cornerRadius = cornerRadius,
)

/** Tactile button: accent surface, ink border, small hard shadow. */
@Composable
fun Modifier.neoButton(
    surface: Color = NeoBrutalismPalette.Yellow,
    outline: Color? = null,
    shadow: Color? = null,
    borderWidth: Dp = NeoBrutalismMetrics.Border,
    cornerRadius: Dp = NeoBrutalismMetrics.Corner,
): Modifier = neoPanel(
    surface = surface,
    outline = outline,
    shadow = shadow,
    shadowOffset = NeoBrutalismMetrics.SmallShadowOffset,
    borderWidth = borderWidth,
    cornerRadius = cornerRadius,
)

/** Selectable chip: accent surface when selected, panel surface otherwise. */
@Composable
fun Modifier.neoChip(
    selected: Boolean,
    outline: Color? = null,
    shadow: Color? = null,
    borderWidth: Dp = NeoBrutalismMetrics.Border,
    cornerRadius: Dp = NeoBrutalismMetrics.Corner,
): Modifier {
    val darkTheme = isSystemInDarkTheme()
    val surface = if (selected) {
        NeoBrutalismPalette.Yellow
    } else if (darkTheme) {
        NeoBrutalismPalette.PanelDark
    } else {
        NeoBrutalismPalette.Panel
    }
    return neoPanel(
        surface = surface,
        outline = outline,
        shadow = shadow,
        shadowOffset = if (selected) NeoBrutalismMetrics.SmallShadowOffset else 0.dp,
        borderWidth = borderWidth,
        cornerRadius = cornerRadius,
    )
}

/** Dialog surface: strong border with the full hard shadow. */
@Composable
fun Modifier.neoDialog(
    surface: Color? = null,
    outline: Color? = null,
    shadow: Color? = null,
    cornerRadius: Dp = NeoBrutalismMetrics.Corner,
): Modifier = neoPanel(
    surface = surface,
    outline = outline,
    shadow = shadow,
    shadowOffset = NeoBrutalismMetrics.ShadowOffset,
    borderWidth = NeoBrutalismMetrics.StrongBorder,
    cornerRadius = cornerRadius,
)

/** Text field surface: bordered panel without the offset shadow. */
@Composable
fun Modifier.neoTextField(
    surface: Color? = null,
    outline: Color? = null,
    borderWidth: Dp = NeoBrutalismMetrics.Border,
    cornerRadius: Dp = NeoBrutalismMetrics.Corner,
): Modifier = neoPanel(
    surface = surface,
    outline = outline,
    shadow = NeoBrutalismPalette.Ink,
    shadowOffset = 0.dp,
    borderWidth = borderWidth,
    cornerRadius = cornerRadius,
)

/** Slider colors matching the Neo Brutalism palette. */
@Composable
fun neoSliderColors(): SliderColors {
    val darkTheme = isSystemInDarkTheme()
    return SliderDefaults.colors(
        thumbColor = NeoBrutalismPalette.Yellow,
        activeTrackColor = if (darkTheme) NeoBrutalismPalette.OnDark else NeoBrutalismPalette.Ink,
        inactiveTrackColor = if (darkTheme) NeoBrutalismPalette.MutedDark else NeoBrutalismPalette.Muted,
    )
}
