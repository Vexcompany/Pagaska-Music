/**
 * Pagaska Music Project (C) 2026
 * Licensed under GPL-3.0
 */

package com.metrolist.music.ui.component

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.min

/** Where the share-lyrics card background comes from. Persisted by name. */
enum class LyricsShareBackgroundSource {
    COVER,
    PHOTO,
    CAMERA,
}

/** Card aspect ratios offered by the share-lyrics dialog. */
enum class LyricsShareCardRatio(
    val exportWidth: Int,
    val exportHeight: Int,
) {
    SQUARE(2160, 2160),
    STORY(1215, 2160),
    ;

    val aspectRatio: Float get() = exportWidth.toFloat() / exportHeight.toFloat()
}

/** Text styles available on top of a user photo. */
enum class LyricsShareTextStyle {
    NEO_STICKER,
    POETIC,
}

/**
 * Pan/zoom state for the photo background, in card-relative units so the
 * on-screen preview and the exported bitmap use identical geometry:
 * [zoom] multiplies the cover-fill scale (1 = photo exactly fills the card),
 * [offsetX]/[offsetY] shift the photo centre as a fraction of card
 * width/height. Rotating the photo rotates the decoded bitmap itself, so
 * rendering never has to deal with a rotated destination rectangle.
 */
data class LyricsPhotoTransform(
    val zoom: Float = 1f,
    val offsetX: Float = 0f,
    val offsetY: Float = 0f,
)

/** Longest edge a decoded user photo may have; the card export is 2160 px. */
const val LYRICS_PHOTO_MAX_DIMENSION = 2160

/**
 * Displayed photo size as a fraction of the card, for cover-fill at [zoom].
 * Returns (widthFraction, heightFraction); both are >= zoom, so the card is
 * always fully covered and no empty edge can appear.
 */
fun lyricsPhotoDisplayFractions(
    photoWidth: Int,
    photoHeight: Int,
    cardAspectRatio: Float,
    zoom: Float,
): Pair<Float, Float> {
    if (photoWidth <= 0 || photoHeight <= 0) return 1f to 1f
    val photoAspect = photoWidth.toFloat() / photoHeight.toFloat()
    val widthFraction = zoom * max(1f, photoAspect / cardAspectRatio)
    val heightFraction = zoom * max(1f, cardAspectRatio / photoAspect)
    return widthFraction to heightFraction
}

/** Clamps zoom to a sane range and offsets so the photo still covers the card. */
fun LyricsPhotoTransform.clampedFor(
    photoWidth: Int,
    photoHeight: Int,
    cardAspectRatio: Float,
): LyricsPhotoTransform {
    val clampedZoom = zoom.coerceIn(1f, 4f)
    val (widthFraction, heightFraction) =
        lyricsPhotoDisplayFractions(photoWidth, photoHeight, cardAspectRatio, clampedZoom)
    val maxOffsetX = (widthFraction - 1f) / 2f
    val maxOffsetY = (heightFraction - 1f) / 2f
    return copy(
        zoom = clampedZoom,
        offsetX = offsetX.coerceIn(-maxOffsetX, maxOffsetX),
        offsetY = offsetY.coerceIn(-maxOffsetY, maxOffsetY),
    )
}

/**
 * Decodes a user photo (photo picker or camera file) downsampled so its
 * longest edge is at most [LYRICS_PHOTO_MAX_DIMENSION] px, applying the EXIF
 * orientation so portrait photos are not sideways.
 *
 * Only the orientation tag is read. The returned bitmap is a fresh decode and
 * the exported card is rendered onto a new Canvas bitmap, so no EXIF metadata
 * (location, camera, timestamps) can leak into the shared image; the source
 * file itself is never copied to the output.
 */
suspend fun decodeLyricsSharePhoto(
    context: Context,
    uri: Uri,
): Bitmap? =
    withContext(Dispatchers.IO) {
        runCatching {
            val orientation =
                context.contentResolver.openInputStream(uri)?.use { stream ->
                    ExifInterface(stream).getAttributeInt(
                        ExifInterface.TAG_ORIENTATION,
                        ExifInterface.ORIENTATION_NORMAL,
                    )
                } ?: ExifInterface.ORIENTATION_NORMAL

            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, bounds)
            }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null

            var sampleSize = 1
            while (max(bounds.outWidth, bounds.outHeight) / sampleSize > LYRICS_PHOTO_MAX_DIMENSION) {
                sampleSize *= 2
            }
            val options =
                BitmapFactory.Options().apply {
                    inSampleSize = sampleSize
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                }
            var bitmap =
                context.contentResolver.openInputStream(uri)?.use { stream ->
                    BitmapFactory.decodeStream(stream, null, options)
                } ?: return@runCatching null

            // Power-of-two sampling can still leave an edge above the cap when
            // the other edge forced a smaller sample; scale the remainder down.
            val longestEdge = max(bitmap.width, bitmap.height)
            if (longestEdge > LYRICS_PHOTO_MAX_DIMENSION) {
                val scale = LYRICS_PHOTO_MAX_DIMENSION.toFloat() / longestEdge.toFloat()
                val scaled =
                    Bitmap.createScaledBitmap(
                        bitmap,
                        (bitmap.width * scale).toInt().coerceAtLeast(1),
                        (bitmap.height * scale).toInt().coerceAtLeast(1),
                        true,
                    )
                if (scaled !== bitmap) bitmap.recycle()
                bitmap = scaled
            }

            val matrix =
                Matrix().apply {
                    when (orientation) {
                        ExifInterface.ORIENTATION_ROTATE_90 -> postRotate(90f)
                        ExifInterface.ORIENTATION_ROTATE_180 -> postRotate(180f)
                        ExifInterface.ORIENTATION_ROTATE_270 -> postRotate(270f)
                        ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> postScale(-1f, 1f)
                        ExifInterface.ORIENTATION_FLIP_VERTICAL -> postScale(1f, -1f)
                        ExifInterface.ORIENTATION_TRANSPOSE -> {
                            postRotate(90f)
                            postScale(-1f, 1f)
                        }
                        ExifInterface.ORIENTATION_TRANSVERSE -> {
                            postRotate(270f)
                            postScale(-1f, 1f)
                        }
                        else -> Unit
                    }
                }
            if (!matrix.isIdentity) {
                val oriented = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
                if (oriented !== bitmap) bitmap.recycle()
                bitmap = oriented
            }
            bitmap
        }.getOrNull()
    }

/** Mean relative luminance (0 = black, 1 = white) sampled on a coarse grid. */
fun lyricsPhotoAverageLuminance(bitmap: Bitmap): Float {
    val columns = min(32, bitmap.width)
    val rows = min(32, bitmap.height)
    if (columns <= 0 || rows <= 0) return 0.5f
    var total = 0.0
    for (row in 0 until rows) {
        val y = (row * bitmap.height / rows).coerceIn(0, bitmap.height - 1)
        for (column in 0 until columns) {
            val x = (column * bitmap.width / columns).coerceIn(0, bitmap.width - 1)
            val pixel = bitmap.getPixel(x, y)
            val red = ((pixel shr 16) and 0xFF) / 255.0
            val green = ((pixel shr 8) and 0xFF) / 255.0
            val blue = (pixel and 0xFF) / 255.0
            total += 0.2126 * red + 0.7152 * green + 0.0722 * blue
        }
    }
    return (total / (columns * rows)).toFloat().coerceIn(0f, 1f)
}

/**
 * Default dark-overlay alpha for a photo of the given luminance. Poetic text
 * sits directly on the photo, so bright photos get a stronger overlay; the
 * Neo sticker has its own opaque panel and needs only a light veil so the
 * header/footer credit stays readable. The user can override with a slider.
 */
fun lyricsPhotoAutoDimAlpha(
    luminance: Float,
    textStyle: LyricsShareTextStyle,
): Float =
    when (textStyle) {
        LyricsShareTextStyle.POETIC -> 0.18f + 0.47f * luminance.coerceIn(0f, 1f)
        LyricsShareTextStyle.NEO_STICKER -> 0.08f + 0.27f * luminance.coerceIn(0f, 1f)
    }
