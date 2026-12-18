/**
 * Pagaska Music Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 *
 * Pagaska Bridge: the labeled entry point for importing playlists from
 * other music apps. The import flows themselves already existed (Spotify /
 * Apple Music link import, CSV and M3U file import) but were undiscoverable:
 * an unlabeled header icon in the library and two rows buried in
 * Settings > Backup & restore. This file only adds the front door and
 * extracts the CSV/M3U orchestration so the library and the settings screen
 * share one copy of it; matching and import logic are untouched.
 */
package com.metrolist.music.ui.component

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.metrolist.music.R
import com.metrolist.music.db.entities.Song
import com.metrolist.music.ui.menu.AddToPlaylistDialogOnline
import com.metrolist.music.ui.menu.CsvColumnMappingDialog
import com.metrolist.music.ui.menu.CsvImportProgressDialog
import com.metrolist.music.ui.menu.LoadingScreen
import com.metrolist.music.ui.theme.NeoBrutalismPalette
import com.metrolist.music.ui.theme.NeoCornerAccent
import com.metrolist.music.ui.theme.neoCard
import com.metrolist.music.ui.theme.neoClickable
import com.metrolist.music.ui.theme.neoPanel
import com.metrolist.music.viewmodels.BackupRestoreViewModel
import com.metrolist.music.viewmodels.ConvertedSongLog
import com.metrolist.music.viewmodels.CsvImportState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Labeled Bridge entry card for Library > Playlists. Yellow sticker surface
 * with ink text in both themes (like Pagaska Island), pressed state sinks
 * the hard shadow from 4dp to 1dp via [neoPanel] + [neoClickable] sharing
 * one interaction source. Attached to the playlist content flow, so it
 * scrolls with the list and stays responsive at 360dp and in split screen.
 */
@Composable
fun PagaskaBridgeCard(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interactionSource = remember { MutableInteractionSource() }
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .neoPanel(
                surface = NeoBrutalismPalette.Yellow,
                outline = NeoBrutalismPalette.Ink,
                shadow = NeoBrutalismPalette.Ink,
                interactionSource = interactionSource,
            )
            .neoClickable(interactionSource = interactionSource, onClick = onClick),
    ) {
        NeoCornerAccent(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(6.dp)
                .size(18.dp),
            color = NeoBrutalismPalette.Pink,
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .neoCard(
                        surface = NeoBrutalismPalette.Panel,
                        outline = NeoBrutalismPalette.Ink,
                        shadow = NeoBrutalismPalette.Ink,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painter = painterResource(R.drawable.playlist_add),
                    contentDescription = null,
                    tint = NeoBrutalismPalette.Ink,
                    modifier = Modifier.size(26.dp),
                )
            }
            Spacer(Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.pagaska_bridge),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = NeoBrutalismPalette.Ink,
                )
                Text(
                    text = stringResource(R.string.pagaska_bridge_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = NeoBrutalismPalette.Ink,
                )
            }
            Icon(
                painter = painterResource(R.drawable.arrow_forward),
                contentDescription = null,
                tint = NeoBrutalismPalette.Ink,
                modifier = Modifier.size(22.dp),
            )
        }
    }
}

/**
 * Source picker shown when the Bridge card is tapped: the four import
 * sources that already exist, in one place. Spotify and Apple Music both
 * open the existing link import dialog; CSV and M3U open the existing file
 * flows through [PlaylistFileImportHost].
 */
@Composable
fun PagaskaBridgeSourceDialog(
    isVisible: Boolean,
    onDismiss: () -> Unit,
    onSpotify: () -> Unit,
    onAppleMusic: () -> Unit,
    onCsvFile: () -> Unit,
    onM3uFile: () -> Unit,
) {
    if (!isVisible) return

    DefaultDialog(
        onDismiss = onDismiss,
        title = { Text(stringResource(R.string.pagaska_bridge)) },
        buttons = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(android.R.string.cancel))
            }
        },
        horizontalAlignment = Alignment.Start,
    ) {
        Text(
            text = stringResource(R.string.pagaska_bridge_subtitle),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.size(16.dp))
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            BridgeSourceRow(
                iconRes = R.drawable.link,
                titleRes = R.string.pagaska_bridge_spotify,
                descriptionRes = R.string.pagaska_bridge_public_link,
                onClick = onSpotify,
            )
            BridgeSourceRow(
                iconRes = R.drawable.link,
                titleRes = R.string.pagaska_bridge_apple_music,
                descriptionRes = R.string.pagaska_bridge_public_link,
                onClick = onAppleMusic,
            )
            BridgeSourceRow(
                iconRes = R.drawable.upload,
                titleRes = R.string.pagaska_bridge_csv_file,
                descriptionRes = R.string.pagaska_bridge_file_description,
                onClick = onCsvFile,
            )
            BridgeSourceRow(
                iconRes = R.drawable.upload,
                titleRes = R.string.pagaska_bridge_m3u_file,
                descriptionRes = R.string.pagaska_bridge_file_description,
                onClick = onM3uFile,
            )
        }
    }
}

@Composable
private fun BridgeSourceRow(
    iconRes: Int,
    titleRes: Int,
    descriptionRes: Int,
    onClick: () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .neoCard(interactionSource = interactionSource)
            .neoClickable(interactionSource = interactionSource, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            painter = painterResource(iconRes),
            contentDescription = null,
            modifier = Modifier.size(24.dp),
        )
        Spacer(Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(titleRes),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
            )
            Text(
                text = stringResource(descriptionRes),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Icon(
            painter = painterResource(R.drawable.arrow_forward),
            contentDescription = null,
            modifier = Modifier.size(20.dp),
        )
    }
}

/**
 * Handle for starting the CSV / M3U file import flows from anywhere on a
 * screen that hosts [PlaylistFileImportHost]. The launchers themselves live
 * in the host; this state only forwards the tap.
 */
class PlaylistFileImportState {
    internal var launchCsv: () -> Unit = {}
    internal var launchM3u: () -> Unit = {}

    fun importCsvFile() = launchCsv()

    fun importM3uFile() = launchM3u()
}

@Composable
fun rememberPlaylistFileImportState(): PlaylistFileImportState =
    remember { PlaylistFileImportState() }

/**
 * Shared CSV / M3U import orchestration, extracted unchanged from
 * Settings > Backup & restore so Library (Pagaska Bridge) and settings run
 * the exact same flow: file picker, CSV column mapping, progress, then the
 * existing choose-playlist dialog. All parsing and matching stays in
 * [BackupRestoreViewModel]; nothing here reimplements import logic.
 *
 * One deliberate fix over the settings copy: the CSV progress dialog is
 * always closed when the import finishes, even when no song could be read.
 * The old flow only closed it on a non-empty result, leaving a progress
 * dialog that could not be dismissed.
 */
@Composable
fun PlaylistFileImportHost(
    state: PlaylistFileImportState,
    viewModel: BackupRestoreViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()

    val importedSongs = remember { mutableStateListOf<Song>() }
    var showChoosePlaylistDialogOnline by rememberSaveable { mutableStateOf(false) }
    var currentImportSong by rememberSaveable { mutableStateOf("") }
    var isProgressStarted by rememberSaveable { mutableStateOf(false) }
    var progressPercentage by rememberSaveable { mutableIntStateOf(0) }

    var csvImportState by remember { mutableStateOf<CsvImportState?>(null) }
    var showCsvColumnMapping by rememberSaveable { mutableStateOf(false) }
    var showCsvImportProgress by rememberSaveable { mutableStateOf(false) }
    var csvImportProgress by rememberSaveable { mutableIntStateOf(0) }
    val csvRecentLogs = remember { mutableStateListOf<ConvertedSongLog>() }
    var pendingCsvUri by remember { mutableStateOf<android.net.Uri?>(null) }

    val importPlaylistFromCsv =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri == null) return@rememberLauncherForActivityResult
            pendingCsvUri = uri
            val previewState = viewModel.previewCsvFile(context, uri)
            csvImportState = previewState
            showCsvColumnMapping = true
        }
    val importM3uLauncherOnline =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri == null) return@rememberLauncherForActivityResult
            val result = viewModel.loadM3UOnline(context, uri)
            importedSongs.clear()
            importedSongs.addAll(result)

            if (importedSongs.isNotEmpty()) {
                showChoosePlaylistDialogOnline = true
            }
        }

    SideEffect {
        state.launchCsv = {
            importPlaylistFromCsv.launch(
                arrayOf("text/csv", "text/comma-separated-values", "application/csv", "text/plain"),
            )
        }
        state.launchM3u = {
            importM3uLauncherOnline.launch(arrayOf("audio/*"))
        }
    }

    AddToPlaylistDialogOnline(
        isVisible = showChoosePlaylistDialogOnline,
        allowSyncing = false,
        initialTextFieldValue = "",
        songs = importedSongs,
        onDismiss = { showChoosePlaylistDialogOnline = false },
        onProgressStart = { newVal -> isProgressStarted = newVal },
        onPercentageChange = { newPercentage -> progressPercentage = newPercentage },
        onSongChange = { currentImportSong = it },
    )

    LoadingScreen(
        isVisible = isProgressStarted,
        value = progressPercentage,
        songTitle = currentImportSong,
    )

    csvImportState?.let { csvState ->
        CsvColumnMappingDialog(
            isVisible = showCsvColumnMapping,
            csvState = csvState,
            onDismiss = {
                showCsvColumnMapping = false
                csvImportState = null
            },
            onConfirm = { mappingState ->
                showCsvColumnMapping = false
                csvImportState = mappingState
                pendingCsvUri?.let { uri ->
                    showCsvImportProgress = true
                    coroutineScope.launch(Dispatchers.Default) {
                        try {
                            val result =
                                viewModel.importPlaylistFromCsv(
                                    context,
                                    uri,
                                    mappingState,
                                    onProgress = { progress ->
                                        csvImportProgress = progress
                                    },
                                    onLogUpdate = { logs ->
                                        csvRecentLogs.clear()
                                        csvRecentLogs.addAll(logs)
                                    },
                                )
                            importedSongs.clear()
                            importedSongs.addAll(result)
                            if (result.isNotEmpty()) {
                                showChoosePlaylistDialogOnline = true
                            }
                        } finally {
                            // Always close the progress dialog, also when
                            // nothing could be read or the import failed;
                            // it cannot be dismissed by the user.
                            showCsvImportProgress = false
                            csvImportProgress = 0
                            csvRecentLogs.clear()
                        }
                    }
                }
            },
        )
    }

    CsvImportProgressDialog(
        isVisible = showCsvImportProgress,
        progress = csvImportProgress,
        recentLogs = csvRecentLogs.toList(),
        onDismiss = {
            // Cannot dismiss while importing
        },
    )
}
