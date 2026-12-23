/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.widget

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader

/**
 * Cheap blurred cover-art background for widgets: downscale hard, then a few
 * box-blur passes. The result sits under a mostly-opaque panel scrim, so it
 * only needs to carry the cover's colours, not detail. No RenderScript /
 * RenderEffect, so it works on every supported Android version and stays
 * small enough for RemoteViews bitmap limits.
 */
internal fun blurredWidgetBackground(source: Bitmap): Bitmap {
    val width = 48
    val height = (48f * source.height / source.width).toInt().coerceIn(24, 48)
    var bitmap = Bitmap.createScaledBitmap(source, width, height, true)
    repeat(3) {
        bitmap = boxBlurPass(bitmap, horizontal = true)
        bitmap = boxBlurPass(bitmap, horizontal = false)
    }
    // Clip the corners to the panel/scrim radius so the square blur does
    // not poke out past the rounded scrim once the scrim is thin enough
    // for the cover colours to show.
    val output = Bitmap.createBitmap(bitmap.width, bitmap.height, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(output)
    val paint = Paint().apply {
        isAntiAlias = true
        isFilterBitmap = true
        shader = BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
    }
    val radius = 2f
    canvas.drawRoundRect(
        RectF(0f, 0f, bitmap.width.toFloat(), bitmap.height.toFloat()),
        radius,
        radius,
        paint,
    )
    return output
}

private fun boxBlurPass(source: Bitmap, horizontal: Boolean): Bitmap {
    val width = source.width
    val height = source.height
    val pixels = IntArray(width * height)
    source.getPixels(pixels, 0, width, 0, 0, width, height)
    val out = IntArray(width * height)
    val radius = 4
    for (y in 0 until height) {
        for (x in 0 until width) {
            var r = 0
            var g = 0
            var b = 0
            var count = 0
            for (offset in -radius..radius) {
                val sx = if (horizontal) (x + offset).coerceIn(0, width - 1) else x
                val sy = if (horizontal) y else (y + offset).coerceIn(0, height - 1)
                val pixel = pixels[sy * width + sx]
                r += (pixel shr 16) and 0xFF
                g += (pixel shr 8) and 0xFF
                b += pixel and 0xFF
                count++
            }
            out[y * width + x] =
                (0xFF shl 24) or ((r / count) shl 16) or ((g / count) shl 8) or (b / count)
        }
    }
    return Bitmap.createBitmap(out, width, height, Bitmap.Config.ARGB_8888)
}
