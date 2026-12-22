/**
 * Pagaska Music Project (C) 2026
 * Licensed under GPL-3.0
 *
 * Customisable background for the lock screen lyrics (released from the
 * 16 Dec hold by Vex on 20 Dec 2026):
 * - BLACK: the original plain near-black.
 * - WALLPAPER: the phone's own lock screen wallpaper shows through a
 *   transparent window (FLAG_SHOW_WALLPAPER, set in LockScreenActivity).
 *   The app never reads the wallpaper bitmap, so no storage/media
 *   permission is needed — WallpaperManager.getDrawable() would need
 *   READ_EXTERNAL_STORAGE / READ_MEDIA_IMAGES, which is exactly the
 *   dangerous permission this avoids.
 * - PHOTO: a photo the user picked (photo picker / camera, same pattern
 *   as Bagikan Lirik Foto), cropped 9:16 and stored as a fresh JPEG in
 *   filesDir/lockscreen_background.jpg. Decoding reuses
 *   decodeLyricsSharePhoto (only the EXIF orientation tag is read) and
 *   the saved file is re-encoded from the cropped bitmap, so no EXIF
 *   location/camera metadata is carried over.
 * - COVER: the current song's cover art, blurred the same way the
 *   player blur background does it.
 *
 * Readability: a dark layer always sits over photo/wallpaper/cover. Its
 * alpha is max(automatic floor from the image luminance, user slider),
 * capped at 0.85, so a bright or busy photo can never wash the lyrics
 * out and the user can always darken further. For WALLPAPER the image
 * luminance is unknown (we never read it), so the floor is a fixed
 * 0.45.
 */

package com.metrolist.music.ui.screens.lockscreen

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.allowHardware
import com.metrolist.music.R
import com.metrolist.music.constants.LockScreenBackgroundMode
import com.metrolist.music.ui.component.DefaultDialog
import com.metrolist.music.ui.component.LyricsPhotoTransform
import com.metrolist.music.ui.component.PagaskaTextButton
import com.metrolist.music.ui.component.clampedFor
import com.metrolist.music.ui.component.lyricsPhotoAverageLuminance
import com.metrolist.music.ui.component.lyricsPhotoDisplayFractions
import com.metrolist.music.ui.theme.NeoBrutalismPalette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import kotlin.math.max
import kotlin.math.roundToInt

/** Portrait crop window for the lock screen photo (width / height). */
const val LOCK_SCREEN_PHOTO_ASPECT = 9f / 16f

/** Longest edge of the saved lock screen photo; plenty for a phone screen. */
private const val LOCK_SCREEN_PHOTO_MAX_DIMENSION = 1440

fun lockScreenPhotoFile(context: Context): File =
    File(context.filesDir, "lockscreen_background.jpg")

fun hasLockScreenPhoto(context: Context): Boolean =
    lockScreenPhotoFile(context).let { it.isFile && it.length() > 0L }

fun deleteLockScreenPhoto(context: Context) {
    runCatching { lockScreenPhotoFile(context).delete() }
}

/**
 * Automatic dark-layer floor for an image of the given mean luminance.
 * Lyrics sit directly on the image, so bright photos get a strong veil:
 * 0.35 on a black photo up to 0.75 on a white one.
 */
fun lockScreenAutoDimAlpha(luminance: Float): Float =
    0.35f + 0.40f * luminance.coerceIn(0f, 1f)

/** Effective dark-layer alpha: automatic floor, user slider can only add. */
fun lockScreenEffectiveDimAlpha(
    autoAlpha: Float,
    userDim: Float,
): Float = max(autoAlpha, userDim.coerceIn(0f, 0.8f)).coerceAtMost(0.85f)

/**
 * Crops [bitmap] to the 9:16 window described by [transform] (same
 * cover-fill geometry as the share-lyrics photo) and writes it as a fresh
 * JPEG. Write-to-temp then rename, so a failure leaves the previous
 * photo untouched.
 */
suspend fun saveLockScreenPhoto(
    context: Context,
    bitmap: Bitmap,
    transform: LyricsPhotoTransform,
): Boolean =
    withContext(Dispatchers.IO) {
        runCatching {
            val clamped = transform.clampedFor(bitmap.width, bitmap.height, LOCK_SCREEN_PHOTO_ASPECT)
            val (widthFraction, heightFraction) =
                lyricsPhotoDisplayFractions(
                    bitmap.width,
                    bitmap.height,
                    LOCK_SCREEN_PHOTO_ASPECT,
                    clamped.zoom,
                )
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
            if (longest > LOCK_SCREEN_PHOTO_MAX_DIMENSION) {
                val scale = LOCK_SCREEN_PHOTO_MAX_DIMENSION.toFloat() / longest.toFloat()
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

            val target = lockScreenPhotoFile(context)
            val temp = File(target.parentFile, "${target.name}.tmp")
            val written =
                FileOutputStream(temp).use { out ->
                    cropped.compress(Bitmap.CompressFormat.JPEG, 88, out)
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

/** Loads the saved lock screen photo downsampled, or null when absent. */
suspend fun loadLockScreenPhoto(context: Context): Bitmap? =
    withContext(Dispatchers.IO) {
        runCatching {
            val file = lockScreenPhotoFile(context)
            if (!file.isFile || file.length() == 0L) return@runCatching null
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null
            var sampleSize = 1
            while (max(bounds.outWidth, bounds.outHeight) / sampleSize > LOCK_SCREEN_PHOTO_MAX_DIMENSION) {
                sampleSize *= 2
            }
            BitmapFactory.decodeFile(
                file.absolutePath,
                BitmapFactory.Options().apply {
                    inSampleSize = sampleSize
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                },
            )
        }.getOrNull()
    }

/**
 * The background layer behind the lock screen content, including the
 * dark readability layer and the quiet Neo Brutalism decorations
 * (B Rapi: two accent squares and a lime dot, nothing that fights the
 * lyrics). WALLPAPER draws no image at all — the system wallpaper shows
 * through the transparent window — only the dark layer and decorations.
 * Any missing image falls back to plain near-black, never a crash or a
 * white flash.
 */
@Composable
fun LockScreenBackgroundLayer(
    mode: LockScreenBackgroundMode,
    userDim: Float,
    coverUrl: String?,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var photoBitmap by remember(mode) { mutableStateOf<Bitmap?>(null) }
    var photoLuminance by remember(mode) { mutableStateOf<Float?>(null) }

    LaunchedEffect(mode) {
        if (mode == LockScreenBackgroundMode.PHOTO) {
            val bitmap = loadLockScreenPhoto(context)
            photoBitmap = bitmap
            photoLuminance = bitmap?.let { lyricsPhotoAverageLuminance(it) }
        }
    }

    val autoAlpha =
        when (mode) {
            LockScreenBackgroundMode.BLACK -> 0f
            // Wallpaper luminance is unknown by design (never read).
            LockScreenBackgroundMode.WALLPAPER -> 0.45f
            LockScreenBackgroundMode.PHOTO ->
                photoLuminance?.let { lockScreenAutoDimAlpha(it) } ?: 0.55f
            // Cover art is blurred and already darkened by the blur pass;
            // a mid floor keeps white covers readable.
            LockScreenBackgroundMode.COVER -> 0.50f
        }
    val dimAlpha =
        if (mode == LockScreenBackgroundMode.BLACK) {
            0f
        } else {
            lockScreenEffectiveDimAlpha(autoAlpha, userDim)
        }

    Box(modifier = modifier.fillMaxSize()) {
        when (mode) {
            LockScreenBackgroundMode.BLACK -> {
                Box(
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .background(Color(0xFF121212)),
                )
            }

            LockScreenBackgroundMode.WALLPAPER -> {
                // Nothing to draw: FLAG_SHOW_WALLPAPER + transparent
                // window (LockScreenActivity) shows the system wallpaper.
            }

            LockScreenBackgroundMode.PHOTO -> {
                val bitmap = photoBitmap
                if (bitmap != null) {
                    Image(
                        bitmap = bitmap.asImageBitmap(),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    Box(
                        modifier =
                            Modifier
                                .fillMaxSize()
                                .background(Color(0xFF121212)),
                    )
                }
            }

            LockScreenBackgroundMode.COVER -> {
                if (coverUrl != null) {
                    AsyncImage(
                        model =
                            ImageRequest
                                .Builder(context)
                                .data(coverUrl)
                                .size(100, 100)
                                .allowHardware(false)
                                .build(),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier =
                            Modifier
                                .fillMaxSize()
                                .blur(120.dp),
                    )
                } else {
                    Box(
                        modifier =
                            Modifier
                                .fillMaxSize()
                                .background(Color(0xFF121212)),
                    )
                }
            }
        }

        if (dimAlpha > 0f) {
            Box(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = dimAlpha)),
            )
        }

        // Quiet Neo Brutalism decorations (density B Rapi): a pink square
        // top-left, a lime dot top-right, a yellow square bottom-right.
        // Small and in the corners so they never sit behind lyric lines.
        Box(
            modifier =
                Modifier
                    .align(androidx.compose.ui.Alignment.TopStart)
                    .size(14.dp)
                    .background(NeoBrutalismPalette.Pink),
        )
        Box(
            modifier =
                Modifier
                    .align(androidx.compose.ui.Alignment.TopEnd)
                    .size(10.dp)
                    .background(NeoBrutalismPalette.Lime),
        )
        Box(
            modifier =
                Modifier
                    .align(androidx.compose.ui.Alignment.BottomEnd)
                    .size(12.dp)
                    .background(NeoBrutalismPalette.Yellow),
        )
    }
}

/**
 * 9:16 crop for the lock screen photo: drag to pan, pinch to zoom
 * (1-4x cover-fill, clamped). Same interaction as the playlist cover
 * crop, portrait window. Content-sized so it fits 360dp/split-screen.
 */
@Composable
fun LockScreenPhotoCropDialog(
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
                text = stringResource(R.string.lock_screen_background_crop),
                style = MaterialTheme.typography.headlineSmall,
            )
        },
        buttons = {
            PagaskaTextButton(onClick = onDismiss) {
                Text(text = stringResource(android.R.string.cancel))
            }
            PagaskaTextButton(onClick = { onConfirm(transform) }) {
                Text(text = stringResource(R.string.lock_screen_background_use_photo))
            }
        },
    ) {
        Text(
            text = stringResource(R.string.lock_screen_background_crop_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f),
        )
        Box(
            modifier =
                Modifier
                    .widthIn(max = 270.dp)
                    .fillMaxWidth()
                    .aspectRatio(LOCK_SCREEN_PHOTO_ASPECT)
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
                                    ).clampedFor(bitmap.width, bitmap.height, LOCK_SCREEN_PHOTO_ASPECT)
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
