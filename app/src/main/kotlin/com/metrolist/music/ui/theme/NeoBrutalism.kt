/**
 * Pagaska Music Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 *
 * Shared visual language for Pagaska's Neo Brutalism interface.
 * Keep these tokens independent from wallpaper/system dynamic colors.
 */
package com.metrolist.music.ui.theme

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.SliderColors
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SwitchColors
import androidx.compose.material3.SwitchDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Tema gelap/terang efektif aplikasi: nilai yang disediakan MetrolistTheme
 * (mengikuti pengaturan DarkMode pengguna), bukan tema sistem HP.
 * Di luar MetrolistTheme (mis. overlay), fallback ke tema sistem seperti
 * perilaku sebelumnya. Lihat LocalPagaskaDarkTheme di Theme.kt.
 */
@Composable
fun isPagaskaDarkTheme(): Boolean =
    LocalPagaskaDarkTheme.current ?: isSystemInDarkTheme()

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
    /** Shadow offset while the element is pressed: the panel sinks into its shadow. */
    val PressedShadowOffset: Dp = 1.dp
    val Corner = 3.dp
    val PanelPadding = 16.dp
    val ElementGap = 12.dp
}

/**
 * Draws a crisp, unblurred offset shadow, then a flat bordered surface.
 * Use on cards, panels and tactile controls; list rows use the lighter
 * [neoCard] (same border, smaller shadow).
 *
 * Dark-mode aware: when no explicit colors are given, the surface becomes
 * [NeoBrutalismPalette.PanelDark], the outline becomes light so the border
 * stays visible, and the hard shadow stays [NeoBrutalismPalette.Ink].
 * Existing call sites keep working: all color parameters are optional and
 * keep their previous names.
 *
 * Pressed state: pass the [interactionSource] that the element's click
 * handler uses (see [neoClickable]). While pressed, the shadow shrinks to
 * [pressedShadowOffset] and the panel sinks towards it, the classic
 * Neo Brutalism "pressed-in" feedback. Without a source the panel is static.
 */
@Composable
fun Modifier.neoPanel(
    surface: Color? = null,
    outline: Color? = null,
    shadow: Color? = null,
    shadowOffset: Dp = NeoBrutalismMetrics.ShadowOffset,
    pressedShadowOffset: Dp = NeoBrutalismMetrics.PressedShadowOffset,
    interactionSource: InteractionSource? = null,
    borderWidth: Dp = NeoBrutalismMetrics.Border,
    cornerRadius: Dp = NeoBrutalismMetrics.Corner,
): Modifier {
    val darkTheme = isPagaskaDarkTheme()
    val resolvedSurface = surface ?: if (darkTheme) NeoBrutalismPalette.PanelDark else NeoBrutalismPalette.Panel
    val resolvedOutline = outline ?: if (darkTheme) NeoBrutalismPalette.OnDark else NeoBrutalismPalette.Ink
    val resolvedShadow = shadow ?: NeoBrutalismPalette.Ink
    val shape = RoundedCornerShape(cornerRadius)
    val pressed = if (interactionSource != null) {
        interactionSource.collectIsPressedAsState().value
    } else {
        false
    }
    val animatedShadowOffset by animateDpAsState(
        targetValue = if (pressed) pressedShadowOffset else shadowOffset,
        animationSpec = tween(durationMillis = 90),
        label = "neoPanelShadow",
    )
    return this
        .drawWithContent {
            val offset = animatedShadowOffset.toPx()
            drawRoundRect(
                color = resolvedShadow,
                topLeft = Offset(offset, offset),
                size = size,
                cornerRadius = CornerRadius(cornerRadius.toPx())
            )
            // The shadow stays put while the panel sinks into it.
            val sink = (shadowOffset - animatedShadowOffset).toPx()
            translate(left = sink, top = sink) {
                this@drawWithContent.drawContent()
            }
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
    interactionSource: InteractionSource? = null,
    borderWidth: Dp = NeoBrutalismMetrics.Border,
    cornerRadius: Dp = NeoBrutalismMetrics.Corner,
): Modifier = neoPanel(
    surface = surface,
    outline = outline,
    shadow = shadow,
    shadowOffset = NeoBrutalismMetrics.SmallShadowOffset,
    interactionSource = interactionSource,
    borderWidth = borderWidth,
    cornerRadius = cornerRadius,
)

/** Tactile button: accent surface, ink border, small hard shadow. */
@Composable
fun Modifier.neoButton(
    surface: Color = NeoBrutalismPalette.Yellow,
    outline: Color? = null,
    shadow: Color? = null,
    interactionSource: InteractionSource? = null,
    borderWidth: Dp = NeoBrutalismMetrics.Border,
    cornerRadius: Dp = NeoBrutalismMetrics.Corner,
): Modifier = neoPanel(
    surface = surface,
    outline = outline,
    shadow = shadow,
    shadowOffset = NeoBrutalismMetrics.SmallShadowOffset,
    interactionSource = interactionSource,
    borderWidth = borderWidth,
    cornerRadius = cornerRadius,
)

/** Selectable chip: accent surface when selected, panel surface otherwise. */
@Composable
fun Modifier.neoChip(
    selected: Boolean,
    outline: Color? = null,
    shadow: Color? = null,
    interactionSource: InteractionSource? = null,
    borderWidth: Dp = NeoBrutalismMetrics.Border,
    cornerRadius: Dp = NeoBrutalismMetrics.Corner,
): Modifier {
    val darkTheme = isPagaskaDarkTheme()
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
        interactionSource = interactionSource,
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
    interactionSource: InteractionSource? = null,
    cornerRadius: Dp = NeoBrutalismMetrics.Corner,
): Modifier = neoPanel(
    surface = surface,
    outline = outline,
    shadow = shadow,
    shadowOffset = NeoBrutalismMetrics.ShadowOffset,
    interactionSource = interactionSource,
    borderWidth = NeoBrutalismMetrics.StrongBorder,
    cornerRadius = cornerRadius,
)

/** Text field surface: bordered panel without the offset shadow. */
@Composable
fun Modifier.neoTextField(
    surface: Color? = null,
    outline: Color? = null,
    interactionSource: InteractionSource? = null,
    borderWidth: Dp = NeoBrutalismMetrics.Border,
    cornerRadius: Dp = NeoBrutalismMetrics.Corner,
): Modifier = neoPanel(
    surface = surface,
    outline = outline,
    shadow = NeoBrutalismPalette.Ink,
    shadowOffset = 0.dp,
    interactionSource = interactionSource,
    borderWidth = borderWidth,
    cornerRadius = cornerRadius,
)

/**
 * Clickable without the Material ripple that shares its [interactionSource]
 * with a [neoPanel] / [neoCard] so the press-in effect tracks the finger.
 * Pass the same source to both this modifier and the panel modifier.
 */
@Composable
fun Modifier.neoClickable(
    interactionSource: MutableInteractionSource,
    enabled: Boolean = true,
    onLongClick: (() -> Unit)? = null,
    onClick: () -> Unit,
): Modifier = this.combinedClickable(
    interactionSource = interactionSource,
    indication = null,
    enabled = enabled,
    onLongClick = onLongClick,
    onClick = onClick,
)

/** Switch colors matching the Neo Brutalism palette: yellow track, ink thumb. */
@Composable
fun neoSwitchColors(): SwitchColors {
    val darkTheme = isPagaskaDarkTheme()
    return SwitchDefaults.colors(
        checkedThumbColor = NeoBrutalismPalette.Ink,
        checkedTrackColor = NeoBrutalismPalette.Yellow,
        checkedBorderColor = NeoBrutalismPalette.Ink,
        checkedIconColor = NeoBrutalismPalette.Yellow,
        uncheckedThumbColor = if (darkTheme) NeoBrutalismPalette.OnDark else NeoBrutalismPalette.Panel,
        uncheckedTrackColor = if (darkTheme) NeoBrutalismPalette.MutedDark else NeoBrutalismPalette.Muted,
        uncheckedBorderColor = NeoBrutalismPalette.Ink,
        uncheckedIconColor = NeoBrutalismPalette.Ink,
    )
}

/** Slider colors matching the Neo Brutalism palette. */
@Composable
fun neoSliderColors(): SliderColors {
    val darkTheme = isPagaskaDarkTheme()
    return SliderDefaults.colors(
        thumbColor = NeoBrutalismPalette.Yellow,
        activeTrackColor = if (darkTheme) NeoBrutalismPalette.OnDark else NeoBrutalismPalette.Ink,
        inactiveTrackColor = if (darkTheme) NeoBrutalismPalette.MutedDark else NeoBrutalismPalette.Muted,
    )
}
