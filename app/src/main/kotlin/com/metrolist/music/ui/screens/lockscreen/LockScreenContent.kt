/**
 * Pagaska Music Project (C) 2026
 * Licensed under GPL-3.0
 *
 * Lock screen UI (L1/L4, research doc §2.1/§2.3):
 * - Cover art ~270dp rounded + synced lyrics list (auto-scroll, tap a
 *   line to seek — both come free from InlineLyricsView, the same
 *   composable the player uses) + title/artist + prev / play-pause / next
 *   + "Geser ke atas untuk membuka" hint.
 * - NO progress bar / seek bar: the Auvalys decompile showed none in the
 *   lock screen controls, so none is drawn here. If the phone test
 *   (TEST-CHECKLIST.md, case T-08) shows users miss it, add a slim
 *   read-only progress line — do not guess.
 * - Styling is plain dark (L4): hardcoded dark surfaces and white text,
 *   NOT MaterialTheme colours (those would go light in light mode) and
 *   NOT Neo Brutalism tokens — plain dark first by design, even though
 *   PR #25 is now merged.
 * - No refresh-rate override (L2): the display follows the system.
 * - Swipe up (~120dp) calls onSwipeUp; the activity decides how to
 *   dismiss the keyguard. The swipe detector is attached to the cover
 *   zone and the bottom zone only — NOT to the lyrics list, so the
 *   lyrics keep their own vertical scroll (a parent
 *   detectVerticalDragGestures would otherwise steal the list's scroll).
 */

package com.metrolist.music.ui.screens.lockscreen

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.metrolist.music.R
import com.metrolist.music.playback.PlayerConnection
import com.metrolist.music.ui.player.InlineLyricsView
import kotlin.math.roundToInt

// Plain dark palette (L4). Hardcoded on purpose: this screen must stay
// dark even when the app theme is light, and it must not borrow the
// Neo Brutalism tokens — plain dark first by design (L4).
private val LockScreenBackground = Color(0xFF121212)
private val LockScreenOnSurface = Color.White
private val LockScreenOnSurfaceDim = Color.White.copy(alpha = 0.7f)

@Composable
fun LockScreenContent(
    playerConnection: PlayerConnection,
    positionProvider: () -> Long,
    onSwipeUp: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // Mirrors Player.kt: mediaMetadata / isPlaying are StateFlows on
    // PlayerConnection, collected the same way the player collects them.
    // The connection is non-null by contract — LockScreenActivity only
    // composes this once the service is bound (before that it shows a
    // plain dark loading placeholder).
    val mediaMetadata by playerConnection.mediaMetadata.collectAsState()
    val isPlaying by playerConnection.isPlaying.collectAsState()

    val density = LocalDensity.current
    val swipeThresholdPx = with(density) { 120.dp.toPx() }
    var dragOffsetY by remember { mutableFloatStateOf(0f) }

    // One shared swipe handler for both swipe zones (cover zone + bottom
    // zone). Kept as a local so the two pointerInput blocks stay identical.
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

    // Gentle bob on the unlock hint (no shimmer library, no extra dep).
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

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier =
            modifier
                .fillMaxSize()
                .background(LockScreenBackground)
                .padding(horizontal = 24.dp, vertical = 32.dp),
    ) {
        // Swipe zone 1: cover art.
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = swipeModifier,
        ) {
            Spacer(modifier = Modifier.height(16.dp))

            // Cover art, ~270dp rounded (research doc §2.1).
            val thumbnailUrl = mediaMetadata?.thumbnailUrl
            if (thumbnailUrl != null) {
                AsyncImage(
                    model = thumbnailUrl,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier =
                        Modifier
                            .size(270.dp)
                            .clip(RoundedCornerShape(12.dp)),
                )
            } else {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier =
                        Modifier
                            .size(270.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color(0xFF1E1E1E)),
                ) {
                    Icon(
                        painter = painterResource(R.drawable.lyrics),
                        contentDescription = null,
                        tint = LockScreenOnSurfaceDim,
                        modifier = Modifier.size(64.dp),
                    )
                }
            }

            Spacer(modifier = Modifier.height(20.dp))
        }

        // Synced lyrics: same composable as the player. It reads
        // LocalPlayerConnection (provided by LockScreenActivity), fetches
        // missing lyrics via LyricsHelper, auto-scrolls to the active line
        // and seeks on tap. Weight(1f) so it takes the middle of the screen.
        // No swipe detector here — the list must keep its own scroll.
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

            // Title + artist (MediaMetadata.title / artists[].name, verified
            // against models/MediaMetadata.kt on main).
            Text(
                text = mediaMetadata?.title.orEmpty(),
                color = LockScreenOnSurface,
                fontSize = 20.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
            Text(
                text = mediaMetadata?.artists?.joinToString(", ") { it.name }.orEmpty(),
                color = LockScreenOnSurfaceDim,
                fontSize = 15.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )

            Spacer(modifier = Modifier.height(8.dp))

            // Playback controls: prev / play-pause / next only (no seek bar,
            // see the header note).
            Row(
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                IconButton(
                    onClick = { playerConnection.seekToPrevious() },
                    modifier = Modifier.size(56.dp),
                ) {
                    Icon(
                        painter = painterResource(R.drawable.skip_previous),
                        // Player.kt uses contentDescription = null for skip
                        // buttons too; keep the same convention.
                        contentDescription = null,
                        tint = LockScreenOnSurface,
                        modifier = Modifier.size(36.dp),
                    )
                }
                IconButton(
                    onClick = { playerConnection.togglePlayPause() },
                    modifier = Modifier.size(72.dp),
                ) {
                    Icon(
                        painter =
                            painterResource(
                                if (isPlaying) R.drawable.pause else R.drawable.play,
                            ),
                        // R.string.play / R.string.pause verified in
                        // res/values/strings.xml on main.
                        contentDescription =
                            stringResource(
                                if (isPlaying) R.string.pause else R.string.play,
                            ),
                        tint = LockScreenOnSurface,
                        modifier = Modifier.size(48.dp),
                    )
                }
                IconButton(
                    onClick = { playerConnection.seekToNext() },
                    modifier = Modifier.size(56.dp),
                ) {
                    Icon(
                        painter = painterResource(R.drawable.skip_next),
                        contentDescription = null,
                        tint = LockScreenOnSurface,
                        modifier = Modifier.size(36.dp),
                    )
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            Text(
                text = stringResource(R.string.lock_screen_swipe_up_hint),
                color = LockScreenOnSurfaceDim,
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
