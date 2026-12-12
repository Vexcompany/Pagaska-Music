/*
 * Pagaska Music Project (C) 2026
 * Licensed under GPL-3.0
 */
package com.metrolist.music.playback

import android.content.Context
import android.graphics.Rect
import android.os.Build
import android.view.View
import android.view.WindowManager

/**
 * Display geometry shared by the island and its floating bubble.
 *
 * WindowMetrics is used on Android 11+; older versions fall back to the
 * current resource metrics and attached-window cutout information where
 * Android exposes it.
 */
internal data class PagaskaIslandDisplayArea(
    val widthPx: Int,
    val heightPx: Int,
    val topCutout: Rect?,
    /**
     * Jarak dari tepi atas layar sampai area aman (safe area), dalam px.
     * Diambil dari [android.view.DisplayCutout.safeInsetTop]: pada HP
     * bercutout (mis. punch-hole Realme) nilainya kira-kira sama dengan
     * tinggi cutout / tinggi status bar. Sebelumnya nilai ini hanya dipakai
     * sebagai ambang filter di [PagaskaIslandGeometry.read] lalu dibuang,
     * sehingga kartu Island tidak tahu seberapa jauh ia harus turun.
     */
    val safeInsetTop: Int = 0,
    /**
     * Tepi bawah cutout teratas ([Rect.bottom] dari [topCutout]), dalam px.
     * 0 bila tidak ada cutout di tepi atas. Disimpan bersama [safeInsetTop]
     * karena keduanya sama-sama menandai "di bawah inilah layar aman" —
     * dipakai nilai yang terbesar agar Island tidak menimpa status bar
     * maupun punch-hole, apa pun yang lebih besar di HP tersebut.
     */
    val cutoutBottom: Int = 0,
) {
    /**
     * Jarak minimum posisi Y (tepi atas) Island/bubble dari tepi atas layar,
     * dalam px: di bawah status bar dan di bawah cutout, ditambah [marginPx].
     */
    fun topClearancePx(marginPx: Int): Int =
        maxOf(safeInsetTop, cutoutBottom) + marginPx
}

internal object PagaskaIslandGeometry {
    fun read(
        context: Context,
        windowManager: WindowManager,
        attachedView: View? = null,
    ): PagaskaIslandDisplayArea {
        val width: Int
        val height: Int
        val cutout = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val metrics = windowManager.currentWindowMetrics
            width = metrics.bounds.width()
            height = metrics.bounds.height()
            metrics.windowInsets.displayCutout
        } else {
            val metrics = context.resources.displayMetrics
            width = metrics.widthPixels
            height = metrics.heightPixels
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                attachedView?.rootWindowInsets?.displayCutout
            } else {
                null
            }
        }

        // safeInsetTop sebelumnya hanya dipakai di filter ini lalu dibuang;
        // sekarang disimpan di PagaskaIslandDisplayArea agar posisi Y Island
        // bisa dihitung dari nilai ini (lihat topClearancePx).
        val safeInsetTop = cutout?.safeInsetTop ?: 0
        val topRect = cutout?.boundingRects
            ?.asSequence()
            ?.filter { rect -> rect.top <= maxOf(safeInsetTop, 48) }
            ?.maxByOrNull { rect -> rect.width() }
            ?.let(::Rect)

        return PagaskaIslandDisplayArea(
            widthPx = width.coerceAtLeast(1),
            heightPx = height.coerceAtLeast(1),
            topCutout = topRect,
            safeInsetTop = safeInsetTop,
            cutoutBottom = topRect?.bottom ?: 0,
        )
    }
}
