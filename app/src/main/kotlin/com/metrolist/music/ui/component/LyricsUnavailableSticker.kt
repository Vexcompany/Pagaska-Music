/**
 * Pagaska Music Project (C) 2026
 * Licensed under GPL-3.0
 */

package com.metrolist.music.ui.component

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.metrolist.music.R
import com.metrolist.music.ui.theme.NeoBrutalismMetrics
import com.metrolist.music.ui.theme.NeoBrutalismPalette
import com.metrolist.music.ui.theme.neoPanel

/**
 * Empty-lyrics sticker: "Lyrics unavailable" over "Pagaska Music" on a
 * yellow Neo Brutalism panel (2dp ink border, 4dp hard shadow, 3dp corner,
 * slight tilt), with a small pink square / lime circle accent row attached
 * to the content (B Rapi density — decoration hugs the sticker, nothing is
 * positioned absolutely).
 *
 * Replaces the old faint alpha-0.5 "Lyrics not found" text. The yellow
 * surface with ink text reads clearly in light, dark and pure-black themes
 * and over the lockscreen's plain background, so one component serves the
 * player (InlineLyricsView, OriginalLyrics, ExperimentalLyrics) and the
 * lockscreen, which reuses InlineLyricsView.
 *
 * Responsive: the panel wraps its content and only caps itself with
 * horizontal padding from the caller-visible modifier, so it fits 360dp
 * widths and split-screen windows; long translations wrap and stay
 * centered instead of clipping.
 */
@Composable
fun LyricsUnavailableSticker(modifier: Modifier = Modifier) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
        modifier =
            modifier
                .padding(horizontal = 24.dp)
                .rotate(-2f)
                .neoPanel(surface = NeoBrutalismPalette.Yellow, outline = NeoBrutalismPalette.Ink)
                .padding(horizontal = 20.dp, vertical = 14.dp),
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier =
                    Modifier
                        .size(10.dp)
                        .background(NeoBrutalismPalette.Pink)
                        .border(NeoBrutalismMetrics.Border, NeoBrutalismPalette.Ink),
            )
            Box(
                modifier =
                    Modifier
                        .size(10.dp)
                        .background(NeoBrutalismPalette.Lime, CircleShape)
                        .border(NeoBrutalismMetrics.Border, NeoBrutalismPalette.Ink, CircleShape),
            )
        }
        Text(
            text = stringResource(R.string.lyrics_unavailable),
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
            color = NeoBrutalismPalette.Ink,
            textAlign = TextAlign.Center,
        )
        Text(
            text = stringResource(R.string.lyrics_unavailable_brand),
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Bold,
            color = NeoBrutalismPalette.Ink,
            textAlign = TextAlign.Center,
        )
    }
}
