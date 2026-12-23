/**
 * Pagaska Music Project (C) 2026
 * Licensed under GPL-3.0
 *
 * Lock screen UI:
 * - Customisable background (LockScreenBackgroundLayer): plain black,
 *   the phone's own wallpaper through a transparent window, a user
 *   photo, or blurred cover art — always under a dark readability
 *   layer. Released from the 16 Dec hold by Vex on 20 Dec 2026.
 * - Cover art (responsive, max 270dp) with ink border + hard shadow,
 *   synced lyrics list (auto-scroll, tap a line to seek — both come
 *   free from InlineLyricsView, the same composable the player uses,
 *   including the "lyrics unavailable" sticker), title/artist, and
 *   prev / play-pause / next in bordered Neo Brutalism panels.
 * - NO progress bar / seek bar (unchanged from the original design).
 * - Quiet Neo Brutalism (density B Rapi): cream text on the darkened
 *   background, yellow play button with ink icon, pink/lime corner
 *   accents. Colours are hardcoded dark-screen tokens, NOT the app
 *   theme — this screen must stay readable over any photo even when
 *   the app theme is light. LockScreenActivity wraps this in
 *   MetrolistTheme(darkTheme = true) so InlineLyricsView text is
 *   cream too.
 * - Swipe up (~120dp) calls onSwipeUp; the activity decides how to
 *   dismiss the keyguard. The swipe detector is attached to the cover
 *   zone and the bottom zone only — NOT to the lyrics list, so the
 *   lyrics keep their own vertical scroll.
 */

package com.metrolist.music.ui.screens.lockscreen

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.metrolist.music.R
import com.metrolist.music.constants.LockScreenBackgroundDimKey
import com.metrolist.music.db.entities.LyricsEntity
import com.metrolist.music.constants.LockScreenBackgroundKey
import com.metrolist.music.constants.LockScreenBackgroundMode
import com.metrolist.music.playback.PlayerConnection
import com.metrolist.music.ui.player.InlineLyricsView
import com.metrolist.music.ui.theme.NeoBrutalismPalette
import com.metrolist.music.ui.theme.neoClickable
import com.metrolist.music.ui.theme.neoPanel
import com.metrolist.music.utils.rememberEnumPreference
import com.metrolist.music.utils.rememberPreference
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

@Composable
fun LockScreenContent(
    playerConnection: PlayerConnection,
    positionProvider: () -> Long,
    onSwipeUp: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val mediaMetadata by playerConnection.mediaMetadata.collectAsState()
    val isPlaying by playerConnection.isPlaying.collectAsState()
    val currentLyrics by playerConnection.currentLyrics.collectAsState(initial = null)
    // Stars only when lyrics are known to be unavailable for this song
    // (not while they are still loading): a quiet starfield behind the
    // unavailable sticker, like the player's blurred-cover backdrop.
    // This is a background, not the cancelled empty-lyrics animation.
    val lyricsUnavailable =
        currentLyrics?.takeIf { it.id == mediaMetadata?.id }?.lyrics?.let { lyrics ->
            lyrics == LyricsEntity.LYRICS_NOT_FOUND || lyrics.isBlank()
        } == true

    val backgroundMode by rememberEnumPreference(
        LockScreenBackgroundKey,
        LockScreenBackgroundMode.BLACK,
    )
    val backgroundDim by rememberPreference(
        LockScreenBackgroundDimKey,
        defaultValue = 0.30f,
    )

    val density = LocalDensity.current
    val swipeThresholdPx = with(density) { 120.dp.toPx() }
    var dragOffsetY by remember { mutableFloatStateOf(0f) }

    val swipeModifier =
        Modifier.pointerInput(Unit) {
            detectVerticalDragGestures(
                onVerticalDrag = { _, dragAmount ->
                    dragOffsetY += dragAmount
                },
                onDragEnd = {
                    if (dragOffsetY < -swipeThresholdPx) {
                        onSwipeUp()
                    }
                    dragOffsetY = 0f
                },
                onDragCancel = {
                    dragOffsetY = 0f
                },
            )
        }

    val hintBob =
        rememberInfiniteTransition(label = "lockscreenHintBob").animateFloat(
            initialValue = 0f,
            targetValue = -6f,
            animationSpec =
                infiniteRepeatable(
                    animation = tween(durationMillis = 1200),
                    repeatMode = RepeatMode.Reverse,
                ),
            label = "hintBob",
        )

    Box(modifier = modifier.fillMaxSize()) {
        LockScreenBackgroundLayer(
            mode = backgroundMode,
            userDim = backgroundDim,
            coverUrl = mediaMetadata?.thumbnailUrl,
        )

        if (lyricsUnavailable) {
            LockScreenStarfield(modifier = Modifier.fillMaxSize())
        }

        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(horizontal = 24.dp, vertical = 32.dp),
        ) {
            // Swipe zone 1: cover art.
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = swipeModifier,
            ) {
                Spacer(modifier = Modifier.height(16.dp))

                // Cover art: ink border + hard shadow, sized to the
                // window so 360dp and split-screen widths never clip it.
                BoxWithConstraints {
                    val coverSize = (maxWidth - 48.dp).coerceIn(180.dp, 270.dp)
                    val thumbnailUrl = mediaMetadata?.thumbnailUrl
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier =
                            Modifier
                                .size(coverSize)
                                .neoPanel(
                                    surface = Color(0xFF1E1E1E),
                                    outline = NeoBrutalismPalette.OnDark,
                                    shadow = NeoBrutalismPalette.ShadowDark,
                                    cornerRadius = 12.dp,
                                ),
                    ) {
                        if (thumbnailUrl != null) {
                            AsyncImage(
                                model = thumbnailUrl,
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier =
                                    Modifier
                                        .fillMaxSize()
                                        .clip(RoundedCornerShape(12.dp)),
                            )
                        } else {
                            Icon(
                                painter = painterResource(R.drawable.lyrics),
                                contentDescription = null,
                                tint = NeoBrutalismPalette.OnDarkMuted,
                                modifier = Modifier.size(64.dp),
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(20.dp))
            }

            // Synced lyrics (includes the unavailable sticker). No swipe
            // detector here — the list must keep its own scroll.
            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                InlineLyricsView(
                    mediaMetadata = mediaMetadata,
                    showLyrics = true,
                    positionProvider = positionProvider,
                )
            }

            // Swipe zone 2: title + artist + controls + hint.
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = swipeModifier,
            ) {
                Spacer(modifier = Modifier.height(12.dp))

                Text(
                    text = mediaMetadata?.title.orEmpty(),
                    color = NeoBrutalismPalette.OnDark,
                    fontSize = 21.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    text = mediaMetadata?.artists?.joinToString(", ") { it.name }.orEmpty(),
                    color = NeoBrutalismPalette.OnDarkMuted,
                    fontSize = 15.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )

                Spacer(modifier = Modifier.height(14.dp))

                // Playback controls in bordered panels: cream prev/next,
                // yellow play/pause with ink icon (never white on yellow).
                Row(
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    LockScreenControlButton(
                        iconRes = R.drawable.skip_previous,
                        contentDescription = null,
                        surface = NeoBrutalismPalette.PanelDark,
                        iconTint = NeoBrutalismPalette.OnDark,
                        size = 56,
                        iconSize = 30,
                        onClick = { playerConnection.seekToPrevious() },
                    )
                    LockScreenControlButton(
                        iconRes = if (isPlaying) R.drawable.pause else R.drawable.play,
                        contentDescription =
                            stringResource(
                                if (isPlaying) R.string.pause else R.string.play,
                            ),
                        surface = NeoBrutalismPalette.Yellow,
                        iconTint = NeoBrutalismPalette.Ink,
                        size = 72,
                        iconSize = 40,
                        onClick = { playerConnection.togglePlayPause() },
                    )
                    LockScreenControlButton(
                        iconRes = R.drawable.skip_next,
                        contentDescription = null,
                        surface = NeoBrutalismPalette.PanelDark,
                        iconTint = NeoBrutalismPalette.OnDark,
                        size = 56,
                        iconSize = 30,
                        onClick = { playerConnection.seekToNext() },
                    )
                }

                Spacer(modifier = Modifier.height(18.dp))

                Text(
                    text = stringResource(R.string.lock_screen_swipe_up_hint),
                    color = NeoBrutalismPalette.OnDarkMuted,
                    fontSize = 13.sp,
                    textAlign = TextAlign.Center,
                    modifier =
                        Modifier.offset {
                            IntOffset(0, hintBob.value.roundToInt())
                        },
                )
            }
        }
    }
}

@Composable
private fun LockScreenControlButton(
    iconRes: Int,
    contentDescription: String?,
    surface: Color,
    iconTint: Color,
    size: Int,
    iconSize: Int,
    onClick: () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    Box(
        contentAlignment = Alignment.Center,
        modifier =
            Modifier
                .size(size.dp)
                .neoPanel(
                    surface = surface,
                    outline = NeoBrutalismPalette.OnDark,
                    shadow = NeoBrutalismPalette.ShadowDark,
                    cornerRadius = 10.dp,
                    interactionSource = interactionSource,
                )
                .neoClickable(
                    interactionSource = interactionSource,
                    onClick = onClick,
                ),
    ) {
        Icon(
            painter = painterResource(iconRes),
            contentDescription = contentDescription,
            tint = iconTint,
            modifier = Modifier.size(iconSize.dp),
        )
    }
}

/**
 * Quiet deterministic starfield for the lock screen when lyrics are
 * unavailable: small cream dots with a slow twinkle and a few tiny
 * four-point sparkles in the Neo accents. Positions are seeded, so the
 * sky never reshuffles between wakes; alpha stays low so the sticker,
 * cover, and controls remain the focus on any background mode.
 */
@Composable
private fun LockScreenStarfield(modifier: Modifier = Modifier) {
    val stars =
        remember {
            val random = Random(20261222)
            List(90) {
                Triple(random.nextFloat(), random.nextFloat(), random.nextFloat())
            }
        }
    val twinkle =
        rememberInfiniteTransition(label = "lockscreenStars").animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec =
                infiniteRepeatable(
                    animation = tween(durationMillis = 6000, easing = LinearEasing),
                    repeatMode = RepeatMode.Restart,
                ),
            label = "lockscreenStarsTwinkle",
        )
    Canvas(modifier = modifier) {
        stars.forEachIndexed { index, (xFraction, yFraction, phase) ->
            val center = Offset(xFraction * size.width, yFraction * size.height)
            val glow = 0.55f + 0.45f * sin((phase + twinkle.value) * 2f * Math.PI.toFloat())
            val color =
                when (index % 17) {
                    0 -> NeoBrutalismPalette.Yellow
                    8 -> NeoBrutalismPalette.Pink
                    else -> NeoBrutalismPalette.OnDark
                }
            val radius = (0.8f + phase * 1.6f) * density
            drawCircle(
                color = color.copy(alpha = 0.28f + 0.5f * glow),
                radius = radius,
                center = center,
            )
            if (index % 9 == 0) {
                val arm = radius * 3.2f
                val sparkle = color.copy(alpha = 0.35f + 0.45f * glow)
                drawLine(sparkle, Offset(center.x - arm, center.y), Offset(center.x + arm, center.y), strokeWidth = density)
                drawLine(sparkle, Offset(center.x, center.y - arm), Offset(center.x, center.y + arm), strokeWidth = density)
            }
        }
    }
}
