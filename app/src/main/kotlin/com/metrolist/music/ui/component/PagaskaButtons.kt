/**
 * Pagaska Music Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 *
 * Pagaska text/outlined buttons. Plain Material 3 TextButton and
 * OutlinedButton take their content color from colorScheme.primary, which
 * is the bright Neo Brutalism yellow (#F5E84B, 1.27:1 on white) — unreadable
 * as small text in light theme. These wrappers route the content color
 * through [neoPrimaryTextColor] (darkened yellow in light theme, bright
 * yellow in dark/pure-black) and add the Neo Brutalism pressed feedback:
 * a 2dp ink/on-dark border with the small hard shadow that shrinks to 1dp
 * while pressed, the same [neoPanel] pattern the cards and chips use.
 *
 * Idle text buttons stay borderless so dense dialog/menu rows keep their
 * layout; the border and shadow appear on press, which is the Neo
 * Brutalism "interaction reveals an extra element" rule. Outlined buttons
 * keep a permanent 2dp border (ink in light theme, on-dark cream in dark
 * theme) plus the hard shadow.
 *
 * Destructive actions pass [destructive] = true and keep the theme error
 * color for text and border in both themes. Disabled buttons dim to the
 * Material 3 38% on-surface content color and lose the shadow.
 *
 * Call sites keep their onClick, modifier (including RowScope weight and
 * align), enabled state and content unchanged; content that sets its own
 * explicit color/tint still wins over the wrapper content color.
 */
package com.metrolist.music.ui.component

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp
import com.metrolist.music.ui.theme.NeoBrutalismMetrics
import com.metrolist.music.ui.theme.NeoBrutalismPalette
import com.metrolist.music.ui.theme.isPagaskaDarkTheme
import com.metrolist.music.ui.theme.neoPanel
import com.metrolist.music.ui.theme.neoPrimaryTextColor

/** Border color matching [neoPanel]'s default outline for the app theme. */
@Composable
private fun pagaskaButtonOutlineColor(destructive: Boolean): Color =
    when {
        destructive -> MaterialTheme.colorScheme.error
        isPagaskaDarkTheme() -> NeoBrutalismPalette.OnDark
        else -> NeoBrutalismPalette.Ink
    }

/** Readable accent content color, or the error color when destructive. */
@Composable
private fun pagaskaButtonContentColor(destructive: Boolean): Color =
    if (destructive) MaterialTheme.colorScheme.error else neoPrimaryTextColor()

/** Material 3 disabled content dimming, kept identical to the defaults. */
@Composable
private fun pagaskaButtonDisabledContentColor(): Color =
    MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)

/**
 * Borderless Pagaska text button: readable accent text in every theme,
 * Neo Brutalism border + hard shadow appearing while pressed.
 */
@Composable
fun PagaskaTextButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    destructive: Boolean = false,
    shape: Shape? = null,
    content: @Composable RowScope.() -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val outlineColor = pagaskaButtonOutlineColor(destructive)
    TextButton(
        onClick = onClick,
        modifier = modifier.neoPanel(
            surface = Color.Transparent,
            // Idle: invisible border/shadow so dialog and menu rows keep
            // their exact layout. Pressed: the Neo element pops in and
            // the panel sinks into its shadow (2dp -> 1dp) via neoPanel.
            outline = if (pressed && enabled) outlineColor else Color.Transparent,
            shadow = if (pressed && enabled) null else Color.Transparent,
            shadowOffset = NeoBrutalismMetrics.SmallShadowOffset,
            pressedShadowOffset = NeoBrutalismMetrics.PressedShadowOffset,
            interactionSource = interactionSource,
            enabled = enabled,
        ),
        enabled = enabled,
        shape = shape ?: RoundedCornerShape(NeoBrutalismMetrics.Corner),
        colors = ButtonDefaults.textButtonColors(
            contentColor = pagaskaButtonContentColor(destructive),
            disabledContentColor = pagaskaButtonDisabledContentColor(),
        ),
        interactionSource = interactionSource,
        content = content,
    )
}

/**
 * Pagaska outlined button: permanent 2dp Neo Brutalism border and hard
 * shadow (shrinking to 1dp while pressed), readable accent text.
 */
@Composable
fun PagaskaOutlinedButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    destructive: Boolean = false,
    shape: Shape? = null,
    content: @Composable RowScope.() -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val outlineColor = pagaskaButtonOutlineColor(destructive)
    OutlinedButton(
        onClick = onClick,
        modifier = modifier.neoPanel(
            surface = Color.Transparent,
            // The Material 3 border below follows the button shape exactly
            // (including caller shapes like a pill); neoPanel only adds
            // the hard shadow and the pressed sink, so its own border is
            // switched off to avoid a double outline.
            outline = Color.Transparent,
            borderWidth = 0.dp,
            shadowOffset = NeoBrutalismMetrics.SmallShadowOffset,
            pressedShadowOffset = NeoBrutalismMetrics.PressedShadowOffset,
            interactionSource = interactionSource,
            enabled = enabled,
        ),
        enabled = enabled,
        shape = shape ?: RoundedCornerShape(NeoBrutalismMetrics.Corner),
        colors = ButtonDefaults.outlinedButtonColors(
            contentColor = pagaskaButtonContentColor(destructive),
            disabledContentColor = pagaskaButtonDisabledContentColor(),
        ),
        border = BorderStroke(
            width = NeoBrutalismMetrics.Border,
            color = if (enabled) outlineColor else outlineColor.copy(alpha = 0.38f),
        ),
        interactionSource = interactionSource,
        content = content,
    )
}

/**
 * Filled Pagaska button: yellow Neo surface, Ink content, 2dp border and
 * the small hard shadow that shrinks while pressed, instead of the plain
 * Material pill. Disabled state dims to the Material 38% treatment.
 */
@Composable
fun PagaskaFilledButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: Shape? = null,
    content: @Composable RowScope.() -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    androidx.compose.material3.Button(
        onClick = onClick,
        modifier = modifier.neoPanel(
            surface = NeoBrutalismPalette.Yellow,
            outline = if (isPagaskaDarkTheme()) NeoBrutalismPalette.OnDark else NeoBrutalismPalette.Ink,
            shadowOffset = NeoBrutalismMetrics.SmallShadowOffset,
            pressedShadowOffset = NeoBrutalismMetrics.PressedShadowOffset,
            interactionSource = interactionSource,
            enabled = enabled,
        ),
        enabled = enabled,
        shape = shape ?: RoundedCornerShape(NeoBrutalismMetrics.Corner),
        colors = ButtonDefaults.buttonColors(
            containerColor = Color.Transparent,
            contentColor = NeoBrutalismPalette.Ink,
            disabledContainerColor = Color.Transparent,
            disabledContentColor = NeoBrutalismPalette.Ink.copy(alpha = 0.38f),
        ),
        elevation = ButtonDefaults.buttonElevation(
            defaultElevation = 0.dp,
            pressedElevation = 0.dp,
            disabledElevation = 0.dp,
        ),
        interactionSource = interactionSource,
        content = content,
    )
}
