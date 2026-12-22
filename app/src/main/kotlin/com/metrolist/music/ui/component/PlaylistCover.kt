/**
 * Pagaska Music Project (C) 2026
 * Licensed under GPL-3.0
 */

package com.metrolist.music.ui.component

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.metrolist.music.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import kotlin.math.roundToInt

/**
 * Custom cover photo for a LOCAL playlist (browseId == null), stored as a
 * plain file: filesDir/playlist_covers/<playlistId>.jpg. The file's
 * existence is the marker — no database schema change, and the cover
 * survives cache clears (unlike the previous cacheDir URI kept in
 * thumbnailUrl). Remote/synced playlists keep the existing upload flow and
 * never read this file.
 *
 * The saved JPEG is compressed from a freshly decoded/cropped bitmap, so no
 * EXIF metadata (location, camera, timestamps) from the source photo is
 * carried over; decoding reuses [decodeLyricsSharePhoto], which only reads
 * the EXIF orientation tag.
 */
fun playlistCoverFile(
    context: Context,
    playlistId: String,
): File {
    val safeId = playlistId.replace(Regex("[^A-Za-z0-9_-]"), "_")
    return File(File(context.filesDir, "playlist_covers"), "$safeId.jpg")
}

fun hasPlaylistCover(
    context: Context,
    playlistId: String,
): Boolean = playlistCoverFile(context, playlistId).let { it.isFile && it.length() > 0L }

/**
 * Coil model for the cover, or null when there is none. The lastModified
 * query busts Coil's cache when the photo is replaced in place; the cache
 * key is pinned to this string in PlaylistThumbnail.
 */
fun playlistCoverModel(
    context: Context,
    playlistId: String,
): String? {
    val file = playlistCoverFile(context, playlistId)
    if (!file.isFile || file.length() == 0L) return null
    return "${Uri.fromFile(file)}?v=${file.lastModified()}"
}

fun deletePlaylistCover(
    context: Context,
    playlistId: String,
) {
    runCatching { playlistCoverFile(context, playlistId).delete() }
}

/** Longest edge of a saved cover; plenty for the 240dp header and grids. */
private const val PLAYLIST_COVER_MAX_DIMENSION = 1024

/**
 * Crops [bitmap] to the square window described by [transform] (same
 * cover-fill geometry as the share-lyrics photo preview, aspect 1:1),
 * scales it down and writes it as a fresh JPEG. Returns false on failure
 * and leaves any previous cover untouched (write to temp, then rename).
 */
suspend fun savePlaylistCover(
    context: Context,
    playlistId: String,
    bitmap: Bitmap,
    transform: LyricsPhotoTransform,
): Boolean =
    withContext(Dispatchers.IO) {
        runCatching {
            val clamped = transform.clampedFor(bitmap.width, bitmap.height, 1f)
            val (widthFraction, heightFraction) =
                lyricsPhotoDisplayFractions(bitmap.width, bitmap.height, 1f, clamped.zoom)
            // Visible window in source-photo fractions (see transform docs:
            // offsets shift the photo centre as a fraction of the card).
            val visibleWidth = 1f / widthFraction
            val visibleHeight = 1f / heightFraction
            val left = (0.5f - visibleWidth / 2f - clamped.offsetX / widthFraction)
                .coerceIn(0f, 1f - visibleWidth)
            val top = (0.5f - visibleHeight / 2f - clamped.offsetY / heightFraction)
                .coerceIn(0f, 1f - visibleHeight)
            val cropWidth = (bitmap.width * visibleWidth).roundToInt().coerceIn(1, bitmap.width)
            val cropHeight = (bitmap.height * visibleHeight).roundToInt().coerceIn(1, bitmap.height)
            val cropX = (bitmap.width * left).roundToInt().coerceIn(0, bitmap.width - cropWidth)
            val cropY = (bitmap.height * top).roundToInt().coerceIn(0, bitmap.height - cropHeight)

            var cropped = Bitmap.createBitmap(bitmap, cropX, cropY, cropWidth, cropHeight)
            val longest = maxOf(cropped.width, cropped.height)
            if (longest > PLAYLIST_COVER_MAX_DIMENSION) {
                val scale = PLAYLIST_COVER_MAX_DIMENSION.toFloat() / longest.toFloat()
                val scaled =
                    Bitmap.createScaledBitmap(
                        cropped,
                        (cropped.width * scale).roundToInt().coerceAtLeast(1),
                        (cropped.height * scale).roundToInt().coerceAtLeast(1),
                        true,
                    )
                if (scaled !== cropped) cropped.recycle()
                cropped = scaled
            }

            val target = playlistCoverFile(context, playlistId)
            target.parentFile?.mkdirs()
            val temp = File(target.parentFile, "${target.name}.tmp")
            val written =
                FileOutputStream(temp).use { out ->
                    cropped.compress(Bitmap.CompressFormat.JPEG, 90, out)
                }
            cropped.recycle()
            if (!written) {
                temp.delete()
                return@runCatching false
            }
            if (target.exists()) target.delete()
            temp.renameTo(target)
        }.getOrDefault(false)
    }

/**
 * Simple square crop: drag to pan, pinch to zoom (1-4x cover-fill, clamped
 * so no empty edge shows). Content-sized (max 320dp, square) so it fits
 * 360dp and split-screen widths; colours come from the theme via
 * DefaultDialog, so light/dark/pure-black all apply.
 */
@Composable
fun PlaylistCoverCropDialog(
    bitmap: Bitmap,
    onDismiss: () -> Unit,
    onConfirm: (LyricsPhotoTransform) -> Unit,
) {
    var transform by remember(bitmap) { mutableStateOf(LyricsPhotoTransform()) }
    var boxSize by remember { mutableStateOf(IntSize.Zero) }

    DefaultDialog(
        onDismiss = onDismiss,
        title = {
            Text(
                text = stringResource(R.string.playlist_cover_crop),
                style = MaterialTheme.typography.headlineSmall,
            )
        },
        buttons = {
            PagaskaTextButton(onClick = onDismiss) {
                Text(text = stringResource(android.R.string.cancel))
            }
            PagaskaTextButton(onClick = { onConfirm(transform) }) {
                Text(text = stringResource(R.string.playlist_cover_use_photo))
            }
        },
    ) {
        Text(
            text = stringResource(R.string.playlist_cover_crop_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f),
        )
        Box(
            modifier =
                Modifier
                    .widthIn(max = 320.dp)
                    .fillMaxWidth()
                    .aspectRatio(1f)
                    .clipToBounds()
                    .onSizeChanged { boxSize = it }
                    .pointerInput(bitmap) {
                        detectTransformGestures { _, pan, zoom, _ ->
                            val width = boxSize.width.coerceAtLeast(1).toFloat()
                            val height = boxSize.height.coerceAtLeast(1).toFloat()
                            transform =
                                transform
                                    .copy(
                                        zoom = transform.zoom * zoom,
                                        offsetX = transform.offsetX + pan.x / width,
                                        offsetY = transform.offsetY + pan.y / height,
                                    ).clampedFor(bitmap.width, bitmap.height, 1f)
                        }
                    },
        ) {
            Image(
                bitmap = bitmap.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier =
                    Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            scaleX = transform.zoom
                            scaleY = transform.zoom
                            translationX = transform.offsetX * boxSize.width
                            translationY = transform.offsetY * boxSize.height
                        },
            )
        }
    }
}
