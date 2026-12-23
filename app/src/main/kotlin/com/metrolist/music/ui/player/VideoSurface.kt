/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.ui.player

import android.view.TextureView
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import com.metrolist.music.LocalPlayerConnection
import com.metrolist.music.constants.PlayerHorizontalPadding
import com.metrolist.music.ui.theme.NeoBrutalismPalette

/**
 * Video surface for the Audio/Video toggle. A [TextureView] bound to the
 * service ExoPlayer: no media3-ui dependency, controls stay ours, and the
 * view clips/fades/drags with the sheet like any Compose content.
 * The binding follows `playerFlow`, so a rebuilt player instance (audio
 * params change, crossfade swap) reattaches instead of going black.
 * Screen-off keeps audio playing through the foreground service; the
 * surface simply detaches and reattaches on return.
 */
@Composable
fun VideoSurface(modifier: Modifier = Modifier) {
    val playerConnection = LocalPlayerConnection.current ?: return
    val player by playerConnection.service.playerFlow.collectAsStateWithLifecycle()

    var aspectRatio by remember { mutableFloatStateOf(16f / 9f) }
    var textureView by remember { mutableStateOf<TextureView?>(null) }

    DisposableEffect(player, textureView) {
        val currentPlayer = player
        val view = textureView
        if (currentPlayer == null || view == null) {
            return@DisposableEffect onDispose { }
        }
        val listener = object : Player.Listener {
            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.width > 0 && videoSize.height > 0) {
                    aspectRatio =
                        (videoSize.width * videoSize.pixelWidthHeightRatio) / videoSize.height
                }
            }
        }
        currentPlayer.addListener(listener)
        currentPlayer.setVideoTextureView(view)
        val current = currentPlayer.videoSize
        if (current.width > 0 && current.height > 0) {
            aspectRatio = (current.width * current.pixelWidthHeightRatio) / current.height
        }
        onDispose {
            currentPlayer.removeListener(listener)
            currentPlayer.clearVideoTextureView(view)
        }
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = PlayerHorizontalPadding)
            .aspectRatio(aspectRatio.coerceIn(0.5f, 2.4f))
            .clip(RoundedCornerShape(3.dp))
            .background(Color.Black)
            .border(2.dp, NeoBrutalismPalette.Ink, RoundedCornerShape(3.dp)),
    ) {
        AndroidView(
            factory = { context ->
                TextureView(context).also { textureView = it }
            },
            modifier = Modifier.fillMaxSize(),
            onRelease = { textureView = null },
        )
    }
}
