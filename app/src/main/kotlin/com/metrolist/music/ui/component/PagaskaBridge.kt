/**
 * Pagaska Music Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 *
 * Pagaska Bridge: the labeled entry point for importing playlists from
 * other music apps. The import flows themselves already existed (Spotify /
 * Apple Music link import, CSV and M3U file import) but were undiscoverable:
 * an unlabeled header icon in the library and two rows buried in
 * Settings > Backup & restore. This file only adds the front door and
 * hosts the CSV/M3U orchestration so the library and the settings screen
 * share one copy of it. Since Tingkat 1 slice 2 the file flows run on the
 * same BridgeImportEngine as link imports (score threshold, source order,
 * atomic save, manifest); the old first-result import is retired.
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.metrolist.music.R
import com.metrolist.music.ui.menu.BridgeFileImportDialog
import com.metrolist.music.ui.menu.BridgeImportViewModel
import com.metrolist.music.ui.menu.CsvColumnMappingDialog
import com.metrolist.music.ui.theme.NeoBrutalismPalette
import com.metrolist.music.ui.theme.NeoCornerAccent
import com.metrolist.music.ui.theme.neoCard
import com.metrolist.music.ui.theme.neoClickable
import com.metrolist.music.ui.theme.neoPanel
import com.metrolist.music.utils.BridgeCsvPreview
import com.metrolist.music.utils.BridgeFileError
import com.metrolist.music.utils.BridgeFileException
import com.metrolist.music.utils.BridgeFileImporter
import com.metrolist.music.utils.BridgeFileKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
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
 * Shared CSV / M3U import orchestration for Library (Pagaska Bridge) and
 * Settings > Backup & restore: pick a file, read it bounded on IO, review
 * the CSV column mapping when needed, then hand the parsed source to the
 * same BridgeImportEngine that runs Spotify/Apple link imports.
 *
 * Every state can be left: reading can be cancelled, the mapping dialog
 * can be dismissed, empty/corrupt/oversized files land in an error dialog
 * with a close button, and the import dialog itself is driven by engine
 * state held in a ViewModel (rotation-safe, Idle hides it).
 */
@Composable
fun PlaylistFileImportHost(
    state: PlaylistFileImportState,
    onImported: (String) -> Unit = {},
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    // Distinct key from the link-import dialog's ViewModel: both live on
    // the Library screen and must never share one engine/state.
    val bridgeViewModel: BridgeImportViewModel = viewModel(key = "bridge-file-import")
    val engine = bridgeViewModel.engine

    var reading by remember { mutableStateOf(false) }
    var readJob by remember { mutableStateOf<Job?>(null) }
    var csvPreview by remember { mutableStateOf<BridgeCsvPreview?>(null) }
    var fileError by remember { mutableStateOf<BridgeFileError?>(null) }

    fun runFileStep(block: suspend () -> Unit) {
        readJob?.cancel()
        reading = true
        lateinit var job: Job
        job = coroutineScope.launch {
            try {
                block()
            } catch (cancelled: CancellationException) {
                // User cancelled the read; nothing was started.
            } catch (exception: BridgeFileException) {
                fileError = exception.error
            } catch (exception: Exception) {
                fileError = BridgeFileError.UNREADABLE
            } finally {
                if (readJob == job) reading = false
            }
        }
        readJob = job
    }

    val importCsvLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri == null) return@rememberLauncherForActivityResult
            runFileStep {
                val content = BridgeFileImporter.readPlaylistFile(context, uri, BridgeFileKind.CSV)
                csvPreview = BridgeFileImporter.previewCsv(content)
            }
        }
    val importM3uLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri == null) return@rememberLauncherForActivityResult
            runFileStep {
                val content = BridgeFileImporter.readPlaylistFile(context, uri, BridgeFileKind.M3U)
                val source = BridgeFileImporter.m3uSource(content)
                engine.preview(source, BridgeFileImporter.defaultImportName(source))
            }
        }

    SideEffect {
        // MIME types for .csv/.m3u are unreliable across file managers
        // (the old audio/* filter hid .m3u files entirely), so the picker
        // shows everything and BridgeFileImporter checks the extension.
        state.launchCsv = { importCsvLauncher.launch(arrayOf("*/*")) }
        state.launchM3u = { importM3uLauncher.launch(arrayOf("*/*")) }
    }

    if (reading) {
        AlertDialog(
            onDismissRequest = {
                readJob?.cancel()
                reading = false
            },
            title = { Text(stringResource(R.string.pagaska_bridge)) },
            text = {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    CircularProgressIndicator()
                    Text(stringResource(R.string.pagaska_bridge_reading_file))
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(
                    onClick = {
                        readJob?.cancel()
                        reading = false
                    },
                ) {
                    Text(stringResource(android.R.string.cancel))
                }
            },
        )
    }

    csvPreview?.let { preview ->
        CsvColumnMappingDialog(
            isVisible = true,
            preview = preview,
            onDismiss = { csvPreview = null },
            onConfirm = { mapping, hasHeader ->
                csvPreview = null
                runFileStep {
                    val source = BridgeFileImporter.csvSource(preview, mapping, hasHeader)
                    engine.preview(source, BridgeFileImporter.defaultImportName(source))
                }
            },
        )
    }

    fileError?.let { error ->
        AlertDialog(
            onDismissRequest = { fileError = null },
            title = { Text(stringResource(R.string.pagaska_bridge)) },
            text = {
                Text(
                    text = stringResource(
                        when (error) {
                            BridgeFileError.EMPTY -> R.string.pagaska_bridge_file_empty
                            BridgeFileError.TOO_LARGE -> R.string.pagaska_bridge_file_too_large
                            BridgeFileError.UNSUPPORTED -> R.string.pagaska_bridge_file_unsupported
                            BridgeFileError.UNREADABLE -> R.string.pagaska_bridge_file_unreadable
                            BridgeFileError.NO_TRACKS -> R.string.pagaska_bridge_file_no_tracks
                            BridgeFileError.TOO_MANY_COLUMNS ->
                                R.string.pagaska_bridge_file_too_many_columns
                        },
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                )
            },
            confirmButton = {
                TextButton(onClick = { fileError = null }) {
                    Text(stringResource(R.string.pagaska_bridge_close))
                }
            },
        )
    }

    BridgeFileImportDialog(engine = engine, onImported = onImported)
}
