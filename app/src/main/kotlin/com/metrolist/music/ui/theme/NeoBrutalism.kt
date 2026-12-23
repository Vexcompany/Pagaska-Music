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
import androidx.compose.material3.CheckboxColors
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.RadioButtonColors
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.SliderColors
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.TextFieldColors
import androidx.compose.material3.SwitchColors
import androidx.compose.material3.SwitchDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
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
    /**
     * Accent colors dark enough to read as small text/icons on light
     * surfaces. The bright Yellow/Lime/Pink fills measure only
     * 1.27/1.31/2.59:1 on white, and even YellowDark/LimeDark stay
     * under 1.8:1, so they must never be small foreground in light
     * theme. These keep the same hues at 6.14/6.34/6.04:1 on white
     * and still pass 4.5:1 on the darkest cream container. Use via
     * [neoPrimaryTextColor] and friends, which keep the bright
     * accents in dark theme where they already read well.
     */
    val YellowTextLight = Color(0xFF6E6216)
    val LimeTextLight = Color(0xFF3F6B00)
    val PinkTextLight = Color(0xFFBE185D)
    /**
     * Hard-shadow color in dark mode. Ink (#111111) on a dark surface
     * (#171717 / #101010 / pure black) is practically invisible, so the
     * shadow uses a darkened yellow instead: clearly visible against dark
     * and pure-black backgrounds, distinct from the cream [OnDark] border,
     * but muted enough not to glare across every card. Light mode keeps
     * the [Ink] shadow.
     */
    val ShadowDark = Color(0xFF6E6216)
    /** Optional accents, not part of the core yellow / lime / pink trio. */
    val Blue = Color(0xFF83C9FF)
    val Orange = Color(0xFFFFA45B)
    val White = Color(0xFFFFFEF8)
    /** Text and outlines on dark surfaces. */
    val OnDark = Color(0xFFF8F6E9)
    val OnDarkMuted = Color(0xFFD0CEC5)
}

/**
 * Readable accent foreground (small text and icons) for the current
 * app theme: bright Yellow in dark theme, [NeoBrutalismPalette.YellowTextLight]
 * in light theme. Fills, borders and slider tracks keep using the
 * bright palette colors; only foreground goes through here.
 */
@Composable
fun neoPrimaryTextColor(): Color =
    if (isPagaskaDarkTheme()) NeoBrutalismPalette.Yellow else NeoBrutalismPalette.YellowTextLight

/** Lime counterpart of [neoPrimaryTextColor]. */
@Composable
fun neoSecondaryTextColor(): Color =
    if (isPagaskaDarkTheme()) NeoBrutalismPalette.Lime else NeoBrutalismPalette.LimeTextLight

/** Pink counterpart of [neoPrimaryTextColor]. */
@Composable
fun neoTertiaryTextColor(): Color =
    if (isPagaskaDarkTheme()) NeoBrutalismPalette.Pink else NeoBrutalismPalette.PinkTextLight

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
 * stays visible, and the hard shadow becomes [NeoBrutalismPalette.ShadowDark]
 * (a darkened yellow) instead of [NeoBrutalismPalette.Ink] — Ink on a dark
 * surface is invisible, so the shadow keeps its offset shape in a tone that
 * reads against #171717, #101010 and pure black. Light mode keeps the Ink
 * shadow. An explicit [shadow] parameter always wins over both defaults.
 * Existing call sites keep working: all color parameters are optional and
 * keep their previous names.
 *
 * Pressed state: pass the [interactionSource] that the element's click
 * handler uses (see [neoClickable]). While pressed, the shadow shrinks to
 * [pressedShadowOffset] and the panel sinks towards it, the classic
 * Neo Brutalism "pressed-in" feedback. Without a source the panel is static.
 *
 * Disabled state: pass [enabled] = false and the whole panel (surface,
 * outline, shadow) fades to 38% opacity, mirroring how Material 3 dims a
 * disabled button's container. The content itself is dimmed by the host
 * control (e.g. Button's disabled content color).
 *
 * Transparent/translucent surfaces are safe: the shadow is clipped to the
 * area outside the panel outline, so it never shows through the panel as a
 * full shadow-colored box behind the content (the MiniPlayer action buttons
 * on a transparent surface in light theme). Opaque surfaces skip the clip
 * because the surface already covers the shadow's interior exactly.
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
    enabled: Boolean = true,
): Modifier {
    val darkTheme = isPagaskaDarkTheme()
    val resolvedSurface = surface ?: if (darkTheme) NeoBrutalismPalette.PanelDark else NeoBrutalismPalette.Panel
    val resolvedOutline = outline ?: if (darkTheme) NeoBrutalismPalette.OnDark else NeoBrutalismPalette.Ink
    val resolvedShadow = shadow ?: if (darkTheme) NeoBrutalismPalette.ShadowDark else NeoBrutalismPalette.Ink
    // A disabled panel fades as a whole so it reads as inactive instead of
    // looking like a bright, clickable control with a faded icon.
    val disabledAlpha = 0.38f
    val dimmedSurface = if (enabled) resolvedSurface else resolvedSurface.copy(alpha = disabledAlpha)
    val dimmedOutline = if (enabled) resolvedOutline else resolvedOutline.copy(alpha = disabledAlpha)
    val dimmedShadow = if (enabled) resolvedShadow else resolvedShadow.copy(alpha = disabledAlpha)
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
            // The shadow stays put while the panel sinks into it.
            val sink = (shadowOffset - animatedShadowOffset).toPx()
            // Clamp like RoundedCornerShape does, so the clip outline below
            // matches the panel outline even for an oversized corner radius.
            val radiusPx = cornerRadius.toPx()
                .coerceIn(0f, minOf(size.width, size.height) / 2f)
            val drawShadow: DrawScope.() -> Unit = {
                drawRoundRect(
                    color = dimmedShadow,
                    topLeft = Offset(offset, offset),
                    size = size,
                    cornerRadius = CornerRadius(radiusPx)
                )
            }
            if (dimmedSurface.alpha < 1f) {
                // The surface will not cover the shadow's interior, so clip
                // the shadow to outside the panel outline: only the offset
                // edge peeking out from behind the panel stays visible, and
                // a transparent panel no longer becomes a solid shadow box.
                // The panel outline sits at (sink, sink) because the content
                // below is translated by sink while pressed; clipping against
                // the untranslated rect would erase the pressed shadow edge
                // and leave a shadow strip inside the panel. The rounded
                // outline (not the bounding rect) keeps the shadow visible
                // in the corner notches, exactly as behind an opaque panel.
                val panelOutline = Path().apply {
                    addRoundRect(
                        RoundRect(
                            left = sink,
                            top = sink,
                            right = sink + size.width,
                            bottom = sink + size.height,
                            cornerRadius = CornerRadius(radiusPx),
                        )
                    )
                }
                clipPath(panelOutline, clipOp = ClipOp.Difference) {
                    drawShadow()
                }
            } else {
                // Opaque surface: the background drawn in drawContent covers
                // the shadow's interior exactly, so no clip is needed and
                // opaque cards render (and cost) exactly as before.
                drawShadow()
            }
            translate(left = sink, top = sink) {
                this@drawWithContent.drawContent()
            }
        }
        .clip(shape)
        .background(dimmedSurface, shape)
        .border(borderWidth, dimmedOutline, shape)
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

/** Radio colors: the selected dot must stay visible in light theme,
 * where the default primary yellow measures only 1.27:1 on white. */
@Composable
fun neoRadioButtonColors(): RadioButtonColors {
    val darkTheme = isPagaskaDarkTheme()
    return RadioButtonDefaults.colors(
        selectedColor = neoPrimaryTextColor(),
        unselectedColor = if (darkTheme) NeoBrutalismPalette.OnDarkMuted else NeoBrutalismPalette.Ink,
        disabledSelectedColor = neoPrimaryTextColor().copy(alpha = 0.38f),
        disabledUnselectedColor =
            (if (darkTheme) NeoBrutalismPalette.OnDarkMuted else NeoBrutalismPalette.Ink)
                .copy(alpha = 0.38f),
    )
}

/** Checkbox colors: yellow box with an Ink check, Ink/cream outline. */
@Composable
fun neoCheckboxColors(): CheckboxColors {
    val darkTheme = isPagaskaDarkTheme()
    return CheckboxDefaults.colors(
        checkedColor = NeoBrutalismPalette.Yellow,
        uncheckedColor = if (darkTheme) NeoBrutalismPalette.OnDarkMuted else NeoBrutalismPalette.Ink,
        checkmarkColor = NeoBrutalismPalette.Ink,
        disabledCheckedColor = NeoBrutalismPalette.Yellow.copy(alpha = 0.38f),
        disabledUncheckedColor =
            (if (darkTheme) NeoBrutalismPalette.OnDarkMuted else NeoBrutalismPalette.Ink)
                .copy(alpha = 0.38f),
        disabledIndeterminateColor = NeoBrutalismPalette.Yellow.copy(alpha = 0.38f),
    )
}

/**
 * Outlined text field colors for use inside [neoTextField], which already
 * draws the 2dp bordered panel: the field itself stays transparent with
 * no second outline, and focus/label/cursor use the readable accent
 * token instead of bright yellow in light theme.
 */
@Composable
fun neoOutlinedTextFieldColors(): TextFieldColors {
    val darkTheme = isPagaskaDarkTheme()
    val text = if (darkTheme) NeoBrutalismPalette.OnDark else NeoBrutalismPalette.Ink
    val muted = if (darkTheme) NeoBrutalismPalette.OnDarkMuted else Color(0xFF45443F)
    return OutlinedTextFieldDefaults.colors(
        focusedTextColor = text,
        unfocusedTextColor = text,
        disabledTextColor = text.copy(alpha = 0.38f),
        focusedContainerColor = Color.Transparent,
        unfocusedContainerColor = Color.Transparent,
        disabledContainerColor = Color.Transparent,
        cursorColor = neoPrimaryTextColor(),
        focusedBorderColor = Color.Transparent,
        unfocusedBorderColor = Color.Transparent,
        disabledBorderColor = Color.Transparent,
        focusedLabelColor = neoPrimaryTextColor(),
        unfocusedLabelColor = muted,
        disabledLabelColor = muted.copy(alpha = 0.38f),
        focusedPlaceholderColor = muted,
        unfocusedPlaceholderColor = muted,
        focusedTrailingIconColor = muted,
        unfocusedTrailingIconColor = muted,
        focusedLeadingIconColor = muted,
        unfocusedLeadingIconColor = muted,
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
