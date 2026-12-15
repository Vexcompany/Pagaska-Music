/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.ui.component

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.metrolist.music.R
import com.metrolist.music.ui.theme.NeoBrutalismMetrics
import com.metrolist.music.ui.theme.NeoBrutalismPalette

@Composable
fun NavigationTitle(
    title: String,
    modifier: Modifier = Modifier,
    label: String? = null,
    thumbnail: (@Composable () -> Unit)? = null,
    onClick: (() -> Unit)? = null,
    onPlayAllClick: (() -> Unit)? = null,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier = modifier
            .fillMaxWidth()
            .windowInsetsPadding(WindowInsets.systemBars.only(WindowInsetsSides.Horizontal))
            .clickable(enabled = onClick != null) {
                onClick?.invoke()
            }
            .padding(horizontal = 12.dp, vertical = 12.dp)
    ) {
        thumbnail?.invoke()

        Column(
            verticalArrangement = Arrangement.Center,
            modifier = Modifier.weight(1f)
        ) {
            label?.let { label ->
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelLarge,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            // Judul kuning (primary fill di kedua mode) dengan stroke tinta:
            // kuning polos di tema terang kontrasnya hanya ~1,3:1, jadi huruf
            // display besar ini dilapisi dua Text — lapisan stroke Ink di
            // belakang, lapisan fill kuning di depan menutup separuh dalam
            // stroke, tersisa outline tinta ~2dp yang membuat huruf terbaca
            // di terang dan tetap Neo Brutalism. Di gelap outline Ink nyaris
            // tak terlihat di atas permukaan gelap dan kuningnya memang sudah
            // terbaca, jadi kode yang sama aman untuk kedua mode. Strip
            // kuning di bawah judul tidak lagi dipakai: identitas kuning
            // sudah di judulnya sendiri.
            val titleStyle = MaterialTheme.typography.titleLarge
            val density = LocalDensity.current
            Box {
                Text(
                    text = title,
                    style = titleStyle.copy(
                        drawStyle = Stroke(
                            width = with(density) { 4.dp.toPx() },
                            join = StrokeJoin.Round,
                        ),
                    ),
                    fontWeight = FontWeight.Bold,
                    color = NeoBrutalismPalette.Ink,
                    overflow = TextOverflow.Ellipsis,
                    maxLines = 1,
                    // Lapisan dekoratif: TalkBack cukup membaca lapisan fill.
                    modifier = Modifier.clearAndSetSemantics {},
                )
                Text(
                    text = title,
                    style = titleStyle,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary,
                    overflow = TextOverflow.Ellipsis,
                    maxLines = 1,
                )
            }
        }

        onPlayAllClick?.let { playAllClick ->
            OutlinedButton(
                onClick = playAllClick,
                shape = RoundedCornerShape(12.dp),
                // Fill kuning + teks Ink (onPrimary) + border tinta
                // (onSurface = Ink di terang, krem di gelap agar terlihat).
                border = BorderStroke(
                    NeoBrutalismMetrics.Border,
                    MaterialTheme.colorScheme.onSurface,
                ),
                colors = ButtonDefaults.outlinedButtonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                ),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 2.dp),
                modifier = Modifier
                    .height(24.dp)
            ) {
                Text(
                    text = stringResource(R.string.play_all),
                    style = MaterialTheme.typography.labelSmall
                )
            }
        }

        if (onClick != null) {
            Icon(
                painter = painterResource(R.drawable.arrow_forward),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurface
            )
        }
    }
}
