/**
 * Pagaska Music Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.ui.screens.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import com.metrolist.music.LocalPlayerAwareWindowInsets
import com.metrolist.music.R
import com.metrolist.music.ui.component.IconButton
import com.metrolist.music.ui.component.PagaskaBridgeSourceDialog
import com.metrolist.music.ui.component.PlaylistFileImportHost
import com.metrolist.music.ui.component.rememberPlaylistFileImportState
import com.metrolist.music.ui.menu.ExternalPlaylistImportDialog
import com.metrolist.music.ui.theme.NeoBrutalismMetrics
import com.metrolist.music.ui.theme.NeoBrutalismPalette
import com.metrolist.music.ui.theme.neoClickable
import com.metrolist.music.ui.theme.neoPanel
import com.metrolist.music.ui.theme.neoPrimaryTextColor
import com.metrolist.music.ui.utils.backToMain
import androidx.compose.foundation.interaction.MutableInteractionSource

private data class TopFeature(
    val icon: Int,
    val title: Int,
    val description: Int,
    val accent: Color,
    val route: String? = null,
    val opensBridge: Boolean = false,
)

/**
 * Top Feature: one labeled door to Pagaska's standout features.
 * Several of them used to be undiscoverable (buried settings groups,
 * unlabeled icons, off-by-default toggles), so this screen documents
 * each one in plain words and jumps to its settings or screen where
 * a route exists. Features that only exist inside the playing song
 * (lyric image/photo sharing) are documented honestly without a
 * shortcut. Pagaska Bridge opens its import dialog directly here,
 * reusing the same hosts as the Library card.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TopFeatureScreen(
    navController: NavController,
) {
    val windowInsets = LocalPlayerAwareWindowInsets.current
    var showBridgeSourceDialog by rememberSaveable { mutableStateOf(false) }
    var showExternalPlaylistImportDialog by rememberSaveable { mutableStateOf(false) }
    var externalImportPlaceholderUrl by rememberSaveable {
        mutableStateOf("https://open.spotify.com/playlist/...")
    }
    val playlistFileImportState = rememberPlaylistFileImportState()

    PagaskaBridgeSourceDialog(
        isVisible = showBridgeSourceDialog,
        onDismiss = { showBridgeSourceDialog = false },
        onSpotify = {
            showBridgeSourceDialog = false
            externalImportPlaceholderUrl = "https://open.spotify.com/playlist/..."
            showExternalPlaylistImportDialog = true
        },
        onAppleMusic = {
            showBridgeSourceDialog = false
            externalImportPlaceholderUrl = "https://music.apple.com/playlist/..."
            showExternalPlaylistImportDialog = true
        },
        onCsvFile = {
            showBridgeSourceDialog = false
            playlistFileImportState.importCsvFile()
        },
        onM3uFile = {
            showBridgeSourceDialog = false
            playlistFileImportState.importM3uFile()
        },
    )

    PlaylistFileImportHost(
        state = playlistFileImportState,
        onImported = { playlistId -> navController.navigate("local_playlist/$playlistId") },
    )

    if (showExternalPlaylistImportDialog) {
        ExternalPlaylistImportDialog(
            isVisible = true,
            placeholderUrl = externalImportPlaceholderUrl,
            onDismiss = { showExternalPlaylistImportDialog = false },
            onImported = { playlistId ->
                showExternalPlaylistImportDialog = false
                navController.navigate("local_playlist/$playlistId")
            },
        )
    }

    val features = listOf(
        TopFeature(
            icon = R.drawable.fullscreen,
            title = R.string.top_feature_island,
            description = R.string.top_feature_island_desc,
            accent = NeoBrutalismPalette.Yellow,
            route = "settings/appearance?highlight=island",
        ),
        TopFeature(
            icon = R.drawable.playlist_add,
            title = R.string.pagaska_bridge,
            description = R.string.top_feature_bridge_desc,
            accent = NeoBrutalismPalette.Lime,
            opensBridge = true,
        ),
        TopFeature(
            icon = R.drawable.library_music,
            title = R.string.dokter_taksaka,
            description = R.string.top_feature_dokter_taksaka_desc,
            accent = NeoBrutalismPalette.Pink,
            route = "dokter_taksaka",
        ),
        TopFeature(
            icon = R.drawable.lock,
            title = R.string.top_feature_lockscreen_lyrics,
            description = R.string.top_feature_lockscreen_lyrics_desc,
            accent = NeoBrutalismPalette.Pink,
            route = "settings/content?highlight=lockscreen",
        ),
        TopFeature(
            icon = R.drawable.mic,
            title = R.string.top_feature_recognition,
            description = R.string.top_feature_recognition_desc,
            accent = NeoBrutalismPalette.Yellow,
            route = "recognition",
        ),
        TopFeature(
            icon = R.drawable.equalizer,
            title = R.string.top_feature_equalizer,
            description = R.string.top_feature_equalizer_desc,
            accent = NeoBrutalismPalette.Lime,
            route = "equalizer",
        ),
        TopFeature(
            icon = R.drawable.trending_up,
            title = R.string.top_feature_wrapped,
            description = R.string.top_feature_wrapped_desc,
            accent = NeoBrutalismPalette.Pink,
            route = "wrapped",
        ),
        TopFeature(
            icon = R.drawable.history,
            title = R.string.recap_title,
            description = R.string.top_feature_recap_desc,
            accent = NeoBrutalismPalette.Lime,
            route = "recap",
        ),
        TopFeature(
            icon = R.drawable.replay,
            title = R.string.memory_title,
            description = R.string.top_feature_memory_desc,
            accent = NeoBrutalismPalette.Pink,
            route = "memory",
        ),
        TopFeature(
            icon = R.drawable.person,
            title = R.string.profile_title,
            description = R.string.top_feature_profile_desc,
            accent = NeoBrutalismPalette.Yellow,
            route = "profile",
        ),
        TopFeature(
            icon = R.drawable.stats,
            title = R.string.top_feature_stats,
            description = R.string.top_feature_stats_desc,
            accent = NeoBrutalismPalette.Yellow,
            route = "stats",
        ),
        TopFeature(
            icon = R.drawable.bedtime,
            title = R.string.top_feature_alarm_sleep,
            description = R.string.top_feature_alarm_sleep_desc,
            accent = NeoBrutalismPalette.Lime,
            route = "settings/player?highlight=alarm_sleep",
        ),
        TopFeature(
            icon = R.drawable.share,
            title = R.string.top_feature_share_lyrics,
            description = R.string.top_feature_share_lyrics_desc,
            accent = NeoBrutalismPalette.Pink,
        ),
        TopFeature(
            icon = R.drawable.translate,
            title = R.string.top_feature_lyrics_language,
            description = R.string.top_feature_lyrics_language_desc,
            accent = NeoBrutalismPalette.Yellow,
            route = "settings/ai?highlight=lyrics_language",
        ),
        TopFeature(
            icon = R.drawable.lyrics,
            title = R.string.top_feature_word_lyrics,
            description = R.string.top_feature_word_lyrics_desc,
            accent = NeoBrutalismPalette.Lime,
            route = "settings/appearance?highlight=word_lyrics",
        ),
        TopFeature(
            icon = R.drawable.sliders,
            title = R.string.top_feature_wavy_slider,
            description = R.string.top_feature_wavy_slider_desc,
            accent = NeoBrutalismPalette.Pink,
            route = "settings/appearance?highlight=wavy_slider",
        ),
        TopFeature(
            icon = R.drawable.group,
            title = R.string.top_feature_listen_together,
            description = R.string.top_feature_listen_together_desc,
            accent = NeoBrutalismPalette.Yellow,
            route = "listen_together_from_topbar",
        ),
        TopFeature(
            icon = R.drawable.palette,
            title = R.string.top_feature_neo_brutalism,
            description = R.string.top_feature_neo_brutalism_desc,
            accent = NeoBrutalismPalette.Lime,
            route = "settings/appearance/theme?highlight=neo_theme",
        ),
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .windowInsetsPadding(
                windowInsets.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom),
            ),
    ) {
        Spacer(Modifier.windowInsetsPadding(windowInsets.only(WindowInsetsSides.Top)))
        TopAppBar(
            title = { Text(stringResource(R.string.top_feature)) },
            navigationIcon = {
                IconButton(
                    onClick = navController::navigateUp,
                    onLongClick = navController::backToMain,
                ) {
                    Icon(
                        painterResource(R.drawable.arrow_back),
                        contentDescription = null,
                    )
                }
            },
        )
        Column(
            modifier = Modifier
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = stringResource(R.string.top_feature_intro),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            features.forEach { feature ->
                TopFeatureCard(
                    feature = feature,
                    onClick = {
                        when {
                            feature.opensBridge -> showBridgeSourceDialog = true
                            feature.route != null -> navController.navigate(feature.route)
                        }
                    },
                )
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun TopFeatureCard(
    feature: TopFeature,
    onClick: () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val clickable = feature.route != null || feature.opensBridge
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 112.dp)
            .neoPanel(interactionSource = if (clickable) interactionSource else null)
            .then(
                if (clickable) {
                    Modifier.neoClickable(interactionSource = interactionSource, onClick = onClick)
                } else {
                    Modifier
                },
            )
            .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(44.dp)
                .clip(RoundedCornerShape(NeoBrutalismMetrics.Corner))
                .background(feature.accent)
                .border(
                    width = NeoBrutalismMetrics.Border,
                    color = NeoBrutalismPalette.Ink,
                    shape = RoundedCornerShape(NeoBrutalismMetrics.Corner),
                ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painter = painterResource(feature.icon),
                contentDescription = null,
                tint = NeoBrutalismPalette.Ink,
                modifier = Modifier.size(24.dp),
            )
        }
        Spacer(Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(feature.title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = stringResource(feature.description),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                // Reserve two lines so short and long descriptions
                // produce cards of the same height.
                minLines = 2,
            )
            Spacer(Modifier.height(6.dp))
            if (clickable) {
                Text(
                    text = stringResource(R.string.top_feature_open),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = neoPrimaryTextColor(),
                )
            } else {
                // Not a dead card: say where the feature lives instead
                // of looking identical to the tappable cards.
                Text(
                    text = "In the player",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
