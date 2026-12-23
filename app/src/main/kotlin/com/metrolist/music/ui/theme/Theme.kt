/**
 * Pagaska Music Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.ui.theme

import android.graphics.Bitmap
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.SaverScope
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import androidx.palette.graphics.Palette
import com.materialkolor.PaletteStyle
import com.materialkolor.dynamiccolor.ColorSpec
import com.materialkolor.rememberDynamicColorScheme
import com.materialkolor.score.Score

val DefaultThemeColor = NeoBrutalismPalette.Yellow

/**
 * Tema gelap/terang yang benar-benar dipakai aplikasi, seperti yang dihitung
 * MainActivity dari pengaturan DarkMode pengguna (AUTO = ikut sistem,
 * ON/OFF = dipaksa). Nilai ini yang diteruskan ke MetrolistTheme.
 *
 * JANGAN pakai isSystemInDarkTheme untuk memilih warna permukaan di
 * komponen: saat pengguna memaksa tema terang sementara sistem HP gelap (atau
 * sebaliknya), nilai sistem berbeda dari tema yang sedang tampil — permukaan
 * jadi gelap (#242424) sementara warna teksnya dari skema terang (Ink),
 * sehingga teks hitam di atas permukaan gelap dan tidak terbaca. Komponen
 * Neo Brutalism membaca nilai ini lewat isPagaskaDarkTheme.
 *
 * Nilai null berarti tidak ada MetrolistTheme di atas composable ini
 * (mis. overlay di luar Activity); pemakai boleh fallback ke sistem.
 */
val LocalPagaskaDarkTheme = compositionLocalOf<Boolean?> { null }

/**
 * Whether the pure-black theme variant is active, as passed to
 * MetrolistTheme ([pureBlack]). Read by the decoration agent to switch off
 * decorative elements on pure black, where extra shapes would only add
 * noise. Null means no MetrolistTheme above this composable, same fallback
 * rule as [LocalPagaskaDarkTheme].
 */
val LocalPagaskaPureBlack = compositionLocalOf<Boolean?> { null }

@Composable
fun MetrolistTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    pureBlack: Boolean = false,
    themeColor: Color = DefaultThemeColor,
    content: @Composable () -> Unit,
) {
    val baseColorScheme = rememberDynamicColorScheme(
        seedColor = themeColor,
        isDark = darkTheme,
        specVersion = ColorSpec.SpecVersion.SPEC_2025,
        style = PaletteStyle.TonalSpot,
    )

    // Pagaska's Neo Brutalism palette is intentionally independent of wallpaper
    // colors. System mode changes only the light/dark surface treatment.
    val brutalScheme = remember(baseColorScheme, darkTheme) {
        baseColorScheme.copy(
            primary = NeoBrutalismPalette.Yellow,
            onPrimary = NeoBrutalismPalette.Ink,
            primaryContainer = NeoBrutalismPalette.YellowDark,
            onPrimaryContainer = NeoBrutalismPalette.Ink,
            secondary = NeoBrutalismPalette.Lime,
            onSecondary = NeoBrutalismPalette.Ink,
            secondaryContainer = NeoBrutalismPalette.LimeDark,
            onSecondaryContainer = NeoBrutalismPalette.Ink,
            tertiary = NeoBrutalismPalette.Pink,
            onTertiary = NeoBrutalismPalette.Ink,
            // The 12 tokens below used to leak through from the dynamic
            // seed (cover art / user-picked color), so chips, CSV cells,
            // error cards and snackbars changed color with the song.
            // Pin every one of them to the Neo palette in both themes.
            // Accent containers keep Ink text (7.3:1 on Pink), matching
            // primaryContainer/secondaryContainer above.
            tertiaryContainer = NeoBrutalismPalette.Pink,
            onTertiaryContainer = NeoBrutalismPalette.Ink,
            surfaceVariant = if (darkTheme) NeoBrutalismPalette.MutedDark else NeoBrutalismPalette.Muted,
            error = if (darkTheme) Color(0xFFFF8FAB) else Color(0xFFC21847),
            onError = if (darkTheme) NeoBrutalismPalette.Ink else NeoBrutalismPalette.White,
            errorContainer = if (darkTheme) Color(0xFF5F0F2A) else Color(0xFFFFD9E3),
            onErrorContainer = if (darkTheme) Color(0xFFFFD9E3) else Color(0xFF5F0F2A),
            inverseSurface = if (darkTheme) NeoBrutalismPalette.OnDark else NeoBrutalismPalette.Ink,
            inverseOnSurface = if (darkTheme) NeoBrutalismPalette.Ink else NeoBrutalismPalette.Paper,
            inversePrimary = if (darkTheme) NeoBrutalismPalette.YellowTextLight else NeoBrutalismPalette.Yellow,
            surfaceTint = Color.Transparent,
            scrim = NeoBrutalismPalette.Ink,
            surface = if (darkTheme) NeoBrutalismPalette.PaperDark else NeoBrutalismPalette.White,
            surfaceDim = if (darkTheme) Color(0xFF101010) else NeoBrutalismPalette.Muted,
            surfaceBright = if (darkTheme) Color(0xFF292929) else NeoBrutalismPalette.White,
            surfaceContainerLowest = if (darkTheme) Color(0xFF0B0B0B) else NeoBrutalismPalette.Panel,
            surfaceContainerLow = if (darkTheme) Color(0xFF141414) else Color(0xFFF8F5EA),
            surfaceContainer = if (darkTheme) Color(0xFF1B1B1B) else Color(0xFFF1EEE3),
            surfaceContainerHigh = if (darkTheme) NeoBrutalismPalette.PanelDark else Color(0xFFEAE7DC),
            surfaceContainerHighest = if (darkTheme) NeoBrutalismPalette.MutedDark else Color(0xFFE2DFD4),
            background = if (darkTheme) Color(0xFF101010) else NeoBrutalismPalette.Paper,
            onSurface = if (darkTheme) Color(0xFFF8F6E9) else NeoBrutalismPalette.Ink,
            onSurfaceVariant = if (darkTheme) Color(0xFFD0CEC5) else Color(0xFF45443F),
            onBackground = if (darkTheme) Color(0xFFF8F6E9) else NeoBrutalismPalette.Ink,
            outline = if (darkTheme) Color(0xFFB8B5AA) else NeoBrutalismPalette.Ink,
            outlineVariant = if (darkTheme) Color(0xFF55534C) else Color(0xFF77746B),
        )
    }

    // Apply pureBlack modification if needed, similar to original logic
    val colorScheme = remember(brutalScheme, pureBlack, darkTheme) {
        if (darkTheme && pureBlack) brutalScheme.pureBlack(true) else brutalScheme
    }

    // Use standard MaterialTheme instead of MaterialExpressiveTheme
    CompositionLocalProvider(
        LocalPagaskaDarkTheme provides darkTheme,
        LocalPagaskaPureBlack provides pureBlack,
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = AppTypography,
            shapes = Shapes(
                extraSmall = androidx.compose.foundation.shape.RoundedCornerShape(2.dp),
                small = androidx.compose.foundation.shape.RoundedCornerShape(2.dp),
                medium = androidx.compose.foundation.shape.RoundedCornerShape(3.dp),
                large = androidx.compose.foundation.shape.RoundedCornerShape(4.dp),
                extraLarge = androidx.compose.foundation.shape.RoundedCornerShape(6.dp),
            ),
            content = content
        )
    }
}

fun Bitmap.extractThemeColor(): Color {
    val colorsToPopulation = Palette.from(this)
        .maximumColorCount(8)
        .generate()
        .swatches
        .associate { it.rgb to it.population }
    val rankedColors = Score.score(colorsToPopulation)
    return Color(rankedColors.first())
}

fun Bitmap.extractGradientColors(): List<Color> {
    val extractedColors = Palette.from(this)
        .maximumColorCount(64)
        .generate()
        .swatches
        .associate { it.rgb to it.population }

    val orderedColors = Score.score(extractedColors, 2, 0xff4285f4.toInt(), true)
        .sortedByDescending { Color(it).luminance() }

    return if (orderedColors.size >= 2)
        listOf(Color(orderedColors[0]), Color(orderedColors[1]))
    else
        listOf(Color(0xFF595959), Color(0xFF0D0D0D))
}

fun ColorScheme.pureBlack(apply: Boolean) =
    if (apply) copy(
        surface = Color.Black,
        background = Color.Black
    ) else this

val ColorSaver = object : Saver<Color, Int> {
    override fun restore(value: Int): Color = Color(value)
    override fun SaverScope.save(value: Color): Int = value.toArgb()
}
