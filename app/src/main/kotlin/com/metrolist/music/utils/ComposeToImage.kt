/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.utils

import android.content.ContentValues
import android.app.WallpaperManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.graphics.createBitmap
import androidx.core.graphics.drawable.toBitmap
import androidx.core.graphics.withClip
import androidx.core.graphics.withTranslation
import androidx.palette.graphics.Palette
import coil3.ImageLoader
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.toBitmap
import com.metrolist.music.R
import com.metrolist.music.ui.component.LyricsBackgroundStyle
import com.metrolist.music.ui.component.LyricsPhotoTransform
import com.metrolist.music.ui.component.LyricsShareCardRatio
import com.metrolist.music.ui.component.LyricsShareTextStyle
import com.metrolist.music.ui.component.clampedFor
import com.metrolist.music.ui.component.lyricsPhotoDisplayFractions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import kotlin.math.abs
import kotlin.math.roundToInt

object ComposeToImage {
    suspend fun createLyricsImage(
        context: Context,
        coverArtUrl: String?,
        songTitle: String,
        artistName: String,
        lyrics: String,
        width: Int,
        height: Int,
        backgroundColor: Int? = null,
        backgroundStyle: LyricsBackgroundStyle = LyricsBackgroundStyle.SOLID,
        textColor: Int? = null,
        secondaryTextColor: Int? = null,
        lyricsAlignment: Layout.Alignment = Layout.Alignment.ALIGN_CENTER,
        photoBitmap: Bitmap? = null,
        photoTransform: LyricsPhotoTransform = LyricsPhotoTransform(),
        photoDimAlpha: Float = 0f,
        photoTextStyle: LyricsShareTextStyle = LyricsShareTextStyle.POETIC,
        cardRatio: LyricsShareCardRatio = LyricsShareCardRatio.SQUARE,
    ): Bitmap =
        withContext(Dispatchers.Default) {
            // Fixed high resolution regardless of device screen: 2160x2160
            // for the square card, 1215x2160 for the 9:16 story card.
            val imageWidth = cardRatio.exportWidth
            val imageHeight = cardRatio.exportHeight

            val bitmap = createBitmap(imageWidth, imageHeight)
            val canvas = Canvas(bitmap)
            val backgroundRect = RectF(0f, 0f, imageWidth.toFloat(), imageHeight.toFloat())

            // Base scale on width relative to the reference design (340dp)
            // 2160 / 340 ≈ 6.35
            val scale = imageWidth / 340f
            val cornerRadius = 20f * scale
            val exportPath =
                Path().apply {
                    addRoundRect(backgroundRect, cornerRadius, cornerRadius, Path.Direction.CW)
                }
            canvas.clipPath(exportPath)

            val defaultBackgroundColor = 0xFF121212.toInt()
            val defaultTextColor = 0xFFFFFFFF.toInt()
            val defaultSecondaryTextColor = 0xB3FFFFFF.toInt()

            val bgColor = backgroundColor ?: defaultBackgroundColor
            // On a user photo, credit and brand sit on the dimmed photo and
            // always use cream; the cover color picks do not apply.
            val mainTextColor = if (photoBitmap != null) 0xFFF8F6E9.toInt() else textColor ?: defaultTextColor
            val secondaryTxtColor =
                if (photoBitmap != null) 0xD9F8F6E9.toInt() else secondaryTextColor ?: defaultSecondaryTextColor

            // Pre-load cover art if needed for Blur/Gradient or just for the header
            var coverArtBitmap: Bitmap? = null
            if (coverArtUrl != null) {
                try {
                    val imageLoader = ImageLoader(context)
                    val request =
                        ImageRequest
                            .Builder(context)
                            .data(coverArtUrl)
                            .size(1024)
                            .allowHardware(false)
                            .build()
                    val result = imageLoader.execute(request)
                    coverArtBitmap = result.image?.toBitmap()
                } catch (_: Exception) {
                }
            }

            // Draw Background
            val backgroundPaint =
                Paint().apply {
                    isAntiAlias = true
                }

            if (photoBitmap != null) {
                // The photo is drawn onto this fresh bitmap; the source file
                // is never copied, so its EXIF metadata cannot leak.
                backgroundPaint.color = 0xFF000000.toInt()
                canvas.drawRect(backgroundRect, backgroundPaint)
                val clamped =
                    photoTransform.clampedFor(photoBitmap.width, photoBitmap.height, cardRatio.aspectRatio)
                val (widthFraction, heightFraction) =
                    lyricsPhotoDisplayFractions(
                        photoBitmap.width,
                        photoBitmap.height,
                        cardRatio.aspectRatio,
                        clamped.zoom,
                    )
                val destWidth = imageWidth * widthFraction
                val destHeight = imageHeight * heightFraction
                val destLeft = imageWidth / 2f + clamped.offsetX * imageWidth - destWidth / 2f
                val destTop = imageHeight / 2f + clamped.offsetY * imageHeight - destHeight / 2f
                val photoPaint = Paint().apply { isFilterBitmap = true }
                canvas.drawBitmap(
                    photoBitmap,
                    null,
                    RectF(destLeft, destTop, destLeft + destWidth, destTop + destHeight),
                    photoPaint,
                )
                if (photoDimAlpha > 0f) {
                    val dimPaint =
                        Paint().apply {
                            color = 0xFF000000.toInt()
                            alpha = (photoDimAlpha.coerceIn(0f, 0.9f) * 255).toInt()
                        }
                    canvas.drawRect(backgroundRect, dimPaint)
                }
            } else when (backgroundStyle) {
                LyricsBackgroundStyle.SOLID -> {
                    backgroundPaint.color = bgColor
                    canvas.drawRect(backgroundRect, backgroundPaint)
                }

                LyricsBackgroundStyle.BLUR -> {
                    // Draw black base
                    backgroundPaint.color = 0xFF000000.toInt()
                    canvas.drawRect(backgroundRect, backgroundPaint)

                    if (coverArtBitmap != null) {
                        try {
                            // Create a scaled down version for blurring (performance)
                            val scaledBitmap = Bitmap.createScaledBitmap(coverArtBitmap, imageWidth / 10, imageHeight / 10, true)
                            val blurredBitmap = fastBlur(scaledBitmap, 1f, 20) // Radius 20 on small image is large blur

                            if (blurredBitmap != null) {
                                val blurRect = RectF(0f, 0f, imageWidth.toFloat(), imageHeight.toFloat())
                                canvas.drawBitmap(blurredBitmap, null, blurRect, null)

                                // Dark overlay for readability
                                val overlayPaint =
                                    Paint().apply {
                                        color = 0x4D000000 // 30% black overlay
                                    }
                                canvas.drawRect(blurRect, overlayPaint)
                            }
                        } catch (e: Exception) {
                            // Fallback to solid
                            backgroundPaint.color = bgColor
                            canvas.drawRect(backgroundRect, backgroundPaint)
                        }
                    } else {
                        backgroundPaint.color = bgColor
                        canvas.drawRect(backgroundRect, backgroundPaint)
                    }
                }

                LyricsBackgroundStyle.GRADIENT -> {
                    if (coverArtBitmap != null) {
                        val palette = Palette.from(coverArtBitmap).generate()
                        val vibrant = palette.getVibrantColor(bgColor)
                        val darkVibrant = palette.getDarkVibrantColor(bgColor)

                        val gradient =
                            LinearGradient(
                                0f,
                                0f,
                                imageWidth.toFloat(),
                                imageHeight.toFloat(),
                                intArrayOf(vibrant, darkVibrant),
                                null,
                                Shader.TileMode.CLAMP,
                            )
                        backgroundPaint.shader = gradient
                        canvas.drawRect(backgroundRect, backgroundPaint)
                    } else {
                        backgroundPaint.color = bgColor
                        canvas.drawRect(backgroundRect, backgroundPaint)
                    }
                }
            }

            // Draw inner border
            val borderPaint =
                Paint().apply {
                    color = mainTextColor
                    alpha = (255 * 0.09).toInt()
                    style = Paint.Style.STROKE
                    strokeWidth = 1f * scale
                    isAntiAlias = true
                }
            canvas.drawRoundRect(backgroundRect, cornerRadius, cornerRadius, borderPaint)

            val padding = 28f * scale

            // --- Header Section ---
            val coverArtSize = 64f * scale
            val headerBottomPadding = 12f * scale

            val coverCornerRadius = 3f * scale
            coverArtBitmap?.let {
                val rect = RectF(padding, padding, padding + coverArtSize, padding + coverArtSize)
                val path =
                    Path().apply {
                        addRoundRect(rect, coverCornerRadius, coverCornerRadius, Path.Direction.CW)
                    }

                // Draw border for cover art
                val coverBorderPaint =
                    Paint().apply {
                        color = mainTextColor
                        alpha = (255 * 0.16).toInt()
                        style = Paint.Style.STROKE
                        strokeWidth = 1f * scale
                        isAntiAlias = true
                    }

                canvas.withClip(path) {
                    drawBitmap(it, null, rect, null)
                }
                canvas.drawRoundRect(rect, coverCornerRadius, coverCornerRadius, coverBorderPaint)
            }

            val textStartX = padding + coverArtSize + (16f * scale)
            val textMaxWidth = imageWidth - textStartX - padding

            val titlePaint =
                TextPaint().apply {
                    color = mainTextColor
                    textSize = 20f * scale
                    typeface = Typeface.DEFAULT_BOLD
                    isAntiAlias = true
                }

            val artistPaint =
                TextPaint().apply {
                    color = secondaryTxtColor
                    textSize = 16f * scale
                    typeface = Typeface.DEFAULT
                    isAntiAlias = true
                }

            val titleLayout =
                StaticLayout.Builder
                    .obtain(songTitle, 0, songTitle.length, titlePaint, textMaxWidth.toInt())
                    .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                    .setMaxLines(1)
                    .setEllipsize(android.text.TextUtils.TruncateAt.END)
                    .build()

            val artistLayout =
                StaticLayout.Builder
                    .obtain(artistName, 0, artistName.length, artistPaint, textMaxWidth.toInt())
                    .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                    .setMaxLines(1)
                    .setEllipsize(android.text.TextUtils.TruncateAt.END)
                    .build()

            // Vertically align text block with cover art
            val headerTextHeight = titleLayout.height + artistLayout.height + (2f * scale) // +2dp padding between title and artist
            val headerCenterY = padding + coverArtSize / 2f
            val titleY = headerCenterY - headerTextHeight / 2f

            canvas.save()
            canvas.translate(textStartX, titleY)
            titleLayout.draw(canvas)
            canvas.translate(0f, titleLayout.height.toFloat() + (2f * scale))
            artistLayout.draw(canvas)
            canvas.restore()

            // --- Footer Section ---
            val logoBoxSize = 22f * scale
            val logoIconSize = 16f * scale
            val footerY = imageHeight - padding - logoBoxSize

            // Draw Logo Background Box
            val logoBgPaint =
                Paint().apply {
                    color = secondaryTxtColor
                    isAntiAlias = true
                }
            val logoBoxRect = RectF(padding, footerY, padding + logoBoxSize, footerY + logoBoxSize)
            // Since it's a circle in preview: .clip(RoundedCornerShape(50)) which is usually circle for square box
            canvas.drawOval(logoBoxRect, logoBgPaint)

            // Draw Logo Icon
            val rawLogo = ContextCompat.getDrawable(context, R.drawable.small_icon)?.toBitmap()
            rawLogo?.let {
                val logoPaint =
                    Paint().apply {
                        isAntiAlias = true
                    }

                // Center logo in box
                val logoOffset = (logoBoxSize - logoIconSize) / 2f
                val logoRect =
                    RectF(
                        padding + logoOffset,
                        footerY + logoOffset,
                        padding + logoBoxSize - logoOffset,
                        footerY + logoBoxSize - logoOffset,
                    )
                canvas.drawBitmap(it, null, logoRect, logoPaint)
            }

            // Draw App Name
            val appName = context.getString(R.string.share_lyrics_brand)
            val appNamePaint =
                TextPaint().apply {
                    color = secondaryTxtColor
                    textSize = 14f * scale
                    typeface = Typeface.DEFAULT_BOLD
                    isAntiAlias = true
                }

            val appNameX = padding + logoBoxSize + (8f * scale)
            // Center text vertically relative to logo box
            val appNameY = footerY + logoBoxSize / 2f - (appNamePaint.descent() + appNamePaint.ascent()) / 2f
            canvas.drawText(appName, appNameX, appNameY, appNamePaint)

            // --- Lyrics Section ---
            // Calculate available space
            val lyricsTop = padding + coverArtSize + headerBottomPadding
            val lyricsBottom = footerY - (12f * scale) // Add some padding above footer
            val lyricsHeight = lyricsBottom - lyricsTop
            val lyricsWidth = imageWidth - (padding * 2)

            val isPhotoCard = photoBitmap != null
            val lyricsPaint =
                TextPaint().apply {
                    color =
                        when {
                            isPhotoCard && photoTextStyle == LyricsShareTextStyle.NEO_STICKER -> 0xFF111111.toInt()
                            else -> mainTextColor
                        }
                    typeface =
                        when {
                            isPhotoCard && photoTextStyle == LyricsShareTextStyle.POETIC ->
                                Typeface.create(Typeface.SERIF, Typeface.BOLD_ITALIC)
                            else -> Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                        }
                    isAntiAlias = true
                    letterSpacing = 0.005f
                    if (isPhotoCard && photoTextStyle == LyricsShareTextStyle.POETIC) {
                        setShadowLayer(6f * scale, 0f, 2f * scale, 0x8C000000.toInt())
                    }
                }
            val effectiveLyricsAlignment =
                if (isPhotoCard) Layout.Alignment.ALIGN_CENTER else lyricsAlignment
            // The sticker panel needs horizontal room inside the lyrics area.
            val stickerPanelPadding = if (isPhotoCard && photoTextStyle == LyricsShareTextStyle.NEO_STICKER) 16f * scale else 0f

            // Adaptive font size calculation
            // Start with a large size (e.g. 50sp equivalent) and scale down until it fits
            var lyricsTextSize = 50f * scale
            val minLyricsSize = 13f * scale
            var lyricsLayout: StaticLayout
            var lyricsOverflow = false

            while (lyricsTextSize > minLyricsSize) {
                lyricsPaint.textSize = lyricsTextSize
                lyricsLayout =
                    StaticLayout.Builder
                        .obtain(lyrics, 0, lyrics.length, lyricsPaint, (lyricsWidth - stickerPanelPadding * 2).toInt())
                        .setAlignment(effectiveLyricsAlignment)
                        .setLineSpacing(0f, 1.2f)
                        .setIncludePad(false)
                        .build()

                lyricsOverflow = lyricsLayout.height > lyricsHeight
                if (!lyricsOverflow) {
                    break
                }

                lyricsTextSize -= 1f * scale // Decrease by ~1sp equivalent steps
            }

            // One final rebuild with the determined size. If the text still
            // does not fit at the minimum size, cap the line count and
            // ellipsize instead of silently overflowing the card.
            lyricsPaint.textSize = lyricsTextSize
            val finalBuilder =
                StaticLayout.Builder
                    .obtain(lyrics, 0, lyrics.length, lyricsPaint, (lyricsWidth - stickerPanelPadding * 2).toInt())
                    .setAlignment(effectiveLyricsAlignment)
                    .setLineSpacing(0f, 1.2f)
                    .setIncludePad(false)
            if (lyricsOverflow) {
                val maxLines = (lyricsHeight / (lyricsTextSize * 1.2f)).toInt().coerceAtLeast(1)
                finalBuilder
                    .setMaxLines(maxLines)
                    .setEllipsize(android.text.TextUtils.TruncateAt.END)
            }
            lyricsLayout = finalBuilder.build()

            // Center vertically in the available space
            val lyricsContentHeight = lyricsLayout.height
            val lyricsY =
                if (lyricsContentHeight < lyricsHeight) {
                    lyricsTop + (lyricsHeight - lyricsContentHeight) / 2f
                } else {
                    lyricsTop
                }

            if (isPhotoCard && photoTextStyle == LyricsShareTextStyle.NEO_STICKER) {
                // Neo Brutalism sticker panel sized to the widest lyric line:
                // pink hard shadow, yellow panel, ink border, slight tilt.
                var widestLine = 0f
                for (line in 0 until lyricsLayout.lineCount) {
                    widestLine = maxOf(widestLine, lyricsLayout.getLineWidth(line))
                }
                val panelWidth = widestLine + stickerPanelPadding * 2
                val panelHeight = lyricsLayout.height + 12f * scale * 2
                val panelLeft = (imageWidth - panelWidth) / 2f
                val panelTop = lyricsY - 12f * scale
                val panelRect = RectF(panelLeft, panelTop, panelLeft + panelWidth, panelTop + panelHeight)
                val panelCorner = 3f * scale
                canvas.save()
                canvas.rotate(-2f, imageWidth / 2f, panelTop + panelHeight / 2f)
                val shadowPaint =
                    Paint().apply {
                        color = 0xFFFF70A6.toInt()
                        isAntiAlias = true
                    }
                val shadowOffset = 4f * scale
                canvas.drawRoundRect(
                    RectF(
                        panelRect.left + shadowOffset,
                        panelRect.top + shadowOffset,
                        panelRect.right + shadowOffset,
                        panelRect.bottom + shadowOffset,
                    ),
                    panelCorner,
                    panelCorner,
                    shadowPaint,
                )
                val panelPaint =
                    Paint().apply {
                        color = 0xFFF5E84B.toInt()
                        isAntiAlias = true
                    }
                canvas.drawRoundRect(panelRect, panelCorner, panelCorner, panelPaint)
                val panelBorderPaint =
                    Paint().apply {
                        color = 0xFF111111.toInt()
                        style = Paint.Style.STROKE
                        strokeWidth = 2f * scale
                        isAntiAlias = true
                    }
                canvas.drawRoundRect(panelRect, panelCorner, panelCorner, panelBorderPaint)
                canvas.translate(panelLeft + stickerPanelPadding, lyricsY)
                lyricsLayout.draw(canvas)
                canvas.restore()
            } else {
                canvas.withTranslation(padding + stickerPanelPadding, lyricsY) {
                    lyricsLayout.draw(this)
                }
            }

            return@withContext bitmap
        }

    // Stack Blur v1.0 from http://www.quasimondo.com/StackBlurForCanvas/StackBlurDemo.html
    // Java Author: Mario Klingemann <mario at quasimondo.com>
    // http://incubator.quasimondo.com
    //
    // created Feburary 29, 2004
    // Android port : Yahel Bouaziz <yahel at kayenko.com>
    // http://www.kayenko.com
    // ported to Kotlin and adapted
    private fun fastBlur(
        sentBitmap: Bitmap,
        scale: Float,
        radius: Int,
    ): Bitmap? {
        val width = (sentBitmap.width * scale).roundToInt()
        val height = (sentBitmap.height * scale).roundToInt()

        if (width <= 0 || height <= 0) return null

        val bitmap = Bitmap.createScaledBitmap(sentBitmap, width, height, false)
        val w = bitmap.width
        val h = bitmap.height
        val pix = IntArray(w * h)
        bitmap.getPixels(pix, 0, w, 0, 0, w, h)
        val wm = w - 1
        val hm = h - 1
        val wh = w * h
        val div = radius + radius + 1
        val r = IntArray(wh)
        val g = IntArray(wh)
        val b = IntArray(wh)
        var rsum: Int
        var gsum: Int
        var bsum: Int
        var x: Int
        var y: Int
        var i: Int
        var p: Int
        var yp: Int
        var yi: Int
        var yw: Int
        val vmin = IntArray(Math.max(w, h))
        var divsum = div + 1 shr 1
        divsum *= divsum
        val dv = IntArray(256 * divsum)
        i = 0
        while (i < 256 * divsum) {
            dv[i] = i / divsum
            i++
        }
        yw = 0
        yi = 0
        val stack = Array(div) { IntArray(3) }
        var stackpointer: Int
        var stackstart: Int
        var sir: IntArray
        var rbs: Int
        var r1 = radius + 1
        var routsum: Int
        var goutsum: Int
        var boutsum: Int
        var rinsum: Int
        var ginsum: Int
        var binsum: Int
        y = 0
        while (y < h) {
            bsum = 0
            gsum = 0
            rsum = 0
            boutsum = 0
            goutsum = 0
            routsum = 0
            binsum = 0
            ginsum = 0
            rinsum = 0
            i = -radius
            while (i <= radius) {
                p = pix[yi + Math.min(wm, Math.max(i, 0))]
                sir = stack[i + radius]
                sir[0] = p and 0xff0000 shr 16
                sir[1] = p and 0x00ff00 shr 8
                sir[2] = p and 0x0000ff
                rbs = r1 - Math.abs(i)
                rsum += sir[0] * rbs
                gsum += sir[1] * rbs
                bsum += sir[2] * rbs
                if (i > 0) {
                    rinsum += sir[0]
                    ginsum += sir[1]
                    binsum += sir[2]
                } else {
                    routsum += sir[0]
                    goutsum += sir[1]
                    boutsum += sir[2]
                }
                i++
            }
            stackpointer = radius
            x = 0
            while (x < w) {
                r[yi] = dv[rsum]
                g[yi] = dv[gsum]
                b[yi] = dv[bsum]
                rsum -= routsum
                gsum -= goutsum
                bsum -= boutsum
                stackstart = stackpointer - radius + div
                sir = stack[stackstart % div]
                routsum -= sir[0]
                goutsum -= sir[1]
                boutsum -= sir[2]
                if (y == 0) {
                    vmin[x] = Math.min(x + radius + 1, wm)
                }
                p = pix[yw + vmin[x]]
                sir[0] = p and 0xff0000 shr 16
                sir[1] = p and 0x00ff00 shr 8
                sir[2] = p and 0x0000ff
                rinsum += sir[0]
                ginsum += sir[1]
                binsum += sir[2]
                rsum += rinsum
                gsum += ginsum
                bsum += binsum
                stackpointer = (stackpointer + 1) % div
                sir = stack[stackpointer % div]
                routsum += sir[0]
                goutsum += sir[1]
                boutsum += sir[2]
                rinsum -= sir[0]
                ginsum -= sir[1]
                binsum -= sir[2]
                yi++
                x++
            }
            yw += w
            y++
        }
        x = 0
        while (x < w) {
            bsum = 0
            gsum = 0
            rsum = 0
            boutsum = 0
            goutsum = 0
            routsum = 0
            binsum = 0
            ginsum = 0
            rinsum = 0
            yp = -radius * w
            i = -radius
            while (i <= radius) {
                yi = Math.max(0, yp) + x
                sir = stack[i + radius]
                sir[0] = r[yi]
                sir[1] = g[yi]
                sir[2] = b[yi]
                rbs = r1 - Math.abs(i)
                rsum += sir[0] * rbs
                gsum += sir[1] * rbs
                bsum += sir[2] * rbs
                if (i > 0) {
                    rinsum += sir[0]
                    ginsum += sir[1]
                    binsum += sir[2]
                } else {
                    routsum += sir[0]
                    goutsum += sir[1]
                    boutsum += sir[2]
                }
                if (i < hm) {
                    yp += w
                }
                i++
            }
            yi = x
            stackpointer = radius
            y = 0
            while (y < h) {
                pix[yi] = -0x1000000 or (dv[rsum] shl 16) or (dv[gsum] shl 8) or dv[bsum]
                rsum -= routsum
                gsum -= goutsum
                bsum -= boutsum
                stackstart = stackpointer - radius + div
                sir = stack[stackstart % div]
                routsum -= sir[0]
                goutsum -= sir[1]
                boutsum -= sir[2]
                if (x == 0) {
                    vmin[y] = Math.min(y + r1, hm) * w
                }
                p = x + vmin[y]
                sir[0] = r[p]
                sir[1] = g[p]
                sir[2] = b[p]
                rinsum += sir[0]
                ginsum += sir[1]
                binsum += sir[2]
                rsum += rinsum
                gsum += ginsum
                bsum += binsum
                stackpointer = (stackpointer + 1) % div
                sir = stack[stackpointer % div]
                routsum += sir[0]
                goutsum += sir[1]
                boutsum += sir[2]
                rinsum -= sir[0]
                ginsum -= sir[1]
                binsum -= sir[2]
                yi += w
                y++
            }
            x++
        }
        bitmap.setPixels(pix, 0, w, 0, 0, w, h)
        return bitmap
    }

    /**
     * Best-effort read of the phone's current wallpaper as a bitmap for
     * the share-lyrics card background. Android guards the wallpaper
     * bitmap behind the media/storage permission on most versions, and
     * Pagaska deliberately does not request it (the lock screen shows
     * the wallpaper through FLAG_SHOW_WALLPAPER instead of reading it).
     * Returns null when the system refuses, so callers can fall back to
     * the photo picker with an honest message instead of a dead button.
     */
    suspend fun loadDeviceWallpaperBitmap(context: Context): Bitmap? =
        withContext(Dispatchers.IO) {
            runCatching {
                val drawable =
                    WallpaperManager.getInstance(context).drawable ?: return@runCatching null
                val width = drawable.intrinsicWidth.takeIf { it > 0 } ?: 1080
                val height = drawable.intrinsicHeight.takeIf { it > 0 } ?: 1920
                val scale = minOf(1f, 2160f / maxOf(width, height))
                drawable.toBitmap(
                    width = (width * scale).toInt().coerceAtLeast(1),
                    height = (height * scale).toInt().coerceAtLeast(1),
                )
            }.getOrNull()
        }

    fun saveBitmapAsFile(
        context: Context,
        bitmap: Bitmap,
        fileName: String,
    ): Uri =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val contentValues =
                ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, "$fileName.png")
                    put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
                    put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Pagaska Music")
                }
            val uri =
                context.contentResolver.insert(
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                    contentValues,
                ) ?: throw IllegalStateException("Failed to create new MediaStore record")

            val written =
                context.contentResolver.openOutputStream(uri)?.use { outputStream ->
                    bitmap.compress(Bitmap.CompressFormat.PNG, 100, outputStream)
                } ?: false
            if (!written) {
                // Never leave an empty gallery entry behind a success toast.
                runCatching { context.contentResolver.delete(uri, null, null) }
                throw IllegalStateException("Failed to write image to gallery")
            }
            uri
        } else {
            val cachePath = File(context.cacheDir, "images")
            cachePath.mkdirs()
            val imageFile = File(cachePath, "$fileName.png")
            FileOutputStream(imageFile).use { outputStream ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, outputStream)
            }
            FileProvider.getUriForFile(
                context,
                "${context.packageName}.FileProvider",
                imageFile,
            )
        }

    /**
     * Writes a bitmap PNG to the app cache for sharing only — never to the gallery.
     *
     * Sharing must not silently write to the user's photos, so the share flow uses this
     * instead of [saveBitmapAsFile]: the file lives under `cacheDir/shared_images/` and is
     * exposed through the FileProvider already registered in AndroidManifest.xml
     * (provider_paths.xml exposes the whole cache dir). The system may clear it.
     */
    fun saveBitmapToCacheForShare(
        context: Context,
        bitmap: Bitmap,
        fileName: String,
    ): Uri {
        val cachePath = File(context.cacheDir, "shared_images")
        cachePath.mkdirs()
        val imageFile = File(cachePath, "$fileName.png")
        FileOutputStream(imageFile).use { outputStream ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, outputStream)
        }
        return FileProvider.getUriForFile(
            context,
            "${context.packageName}.FileProvider",
            imageFile,
        )
    }
}
