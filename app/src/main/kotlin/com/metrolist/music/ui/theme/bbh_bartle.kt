package com.metrolist.music.ui.theme

import androidx.compose.ui.text.font.FontFamily

/**
 * Single source of truth for the display face is [bbhBartle] in Font.kt.
 * This alias only exists so older call sites keep compiling.
 */
@Deprecated("Use bbhBartle instead", ReplaceWith("bbhBartle"))
val bbh_bartle: FontFamily get() = bbhBartle
