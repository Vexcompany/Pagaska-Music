/**
 * Pagaska Music Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 *
 * Pagaska Bridge CSV / M3U file import (Tingkat 1, slice 2). The file was
 * already read (bounded, on IO) and parsed by PlaylistImportParser into
 * the unified source model; from preview on this is the same
 * BridgeImportEngine as Spotify/Apple link import: fail-closed matching
 * with score threshold, per-track progress and cancel, a failure report
 * with retry, one atomic save in source order (new playlist filled, or
 * Liked Songs idempotently), and the playlist.json manifest. The old
 * first-search-result flow through AddToPlaylistDialogOnline is retired
 * for imports.
 */
package com.metrolist.music.ui.menu

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.metrolist.music.LocalDatabase
import com.metrolist.music.R
import com.metrolist.music.ui.component.PagaskaOutlinedButton
import com.metrolist.music.ui.component.PagaskaTextButton
import com.metrolist.music.utils.BridgeImportDestination
import com.metrolist.music.utils.BridgeImportEngine
import com.metrolist.music.utils.BridgeImportState

/**
 * Renders the engine state for a file import. Visibility is driven by the
 * engine (Idle hides it), so rotation keeps the flow and closing always
 * resets to Idle; no state can leave a dialog stuck on screen.
 */
@Composable
fun BridgeFileImportDialog(
    engine: BridgeImportEngine,
    onImported: (String) -> Unit,
) {
    val context = LocalContext.current
    val database = LocalDatabase.current
    val state by engine.state.collectAsStateWithLifecycle()

    if (state is BridgeImportState.Idle || state is BridgeImportState.Fetching) return

    val busy = state is BridgeImportState.Matching || state is BridgeImportState.Saving
    val titleRes = when (val current = state) {
        is BridgeImportState.Preview -> titleFor(current.source.sourceApp)
        is BridgeImportState.Matching -> titleFor(current.source.sourceApp)
        is BridgeImportState.Report -> titleFor(current.source.sourceApp)
        is BridgeImportState.Saving -> titleFor(current.source.sourceApp)
        is BridgeImportState.Done -> titleFor(current.source.sourceApp)
        else -> R.string.pagaska_bridge
    }

    AlertDialog(
        onDismissRequest = { if (!busy) engine.reset() },
        title = { Text(stringResource(titleRes)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                when (val current = state) {
                    is BridgeImportState.Preview -> {
                        BridgeSourcePreview(
                            source = current.source,
                            name = current.name,
                            destination = current.destination,
                            onNameChange = engine::setName,
                            onDestinationChange = engine::setDestination,
                        )
                        Button(
                            onClick = engine::startMatching,
                            enabled = current.source.entries.isNotEmpty() &&
                                (current.destination == BridgeImportDestination.LIKED_SONGS ||
                                    current.name.isNotBlank()),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                stringResource(
                                    R.string.pagaska_bridge_match_tracks,
                                    current.source.entries.size,
                                ),
                            )
                        }
                    }

                    is BridgeImportState.Matching -> {
                        Text(current.name, style = MaterialTheme.typography.titleMedium)
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            CircularProgressIndicator()
                            Text(
                                stringResource(
                                    R.string.matching_playlist_tracks,
                                    current.done,
                                    current.total,
                                ),
                            )
                        }
                    }

                    is BridgeImportState.Report -> {
                        if (current.destination == BridgeImportDestination.NEW_PLAYLIST) {
                            OutlinedTextField(
                                value = current.name,
                                onValueChange = engine::setName,
                                modifier = Modifier.fillMaxWidth(),
                                singleLine = true,
                                label = {
                                    Text(stringResource(R.string.pagaska_bridge_playlist_name))
                                },
                            )
                        }
                        BridgeDestinationSelector(
                            destination = current.destination,
                            onDestinationChange = engine::setDestination,
                        )
                        TruncationNote(current.source)
                        Text(
                            text = stringResource(
                                R.string.external_playlist_match_summary,
                                current.matchedCount,
                                current.results.size,
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        if (current.failed.isNotEmpty()) {
                            Text(
                                text = stringResource(R.string.pagaska_bridge_failed_tracks),
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                            FailedTrackList(current.failed)
                            if (current.retryableFailed.isNotEmpty()) {
                                PagaskaOutlinedButton(
                                    onClick = engine::retryFailed,
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text(
                                        stringResource(
                                            R.string.pagaska_bridge_retry_failed,
                                            current.retryableFailed.size,
                                        ),
                                    )
                                }
                            }
                            BridgeRetryNote(current)
                        }
                    }

                    is BridgeImportState.Saving -> {
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            CircularProgressIndicator()
                            Text(stringResource(R.string.importing_playlist))
                        }
                    }

                    is BridgeImportState.Done -> {
                        Text(
                            text = if (current.destination == BridgeImportDestination.LIKED_SONGS) {
                                stringResource(
                                    R.string.pagaska_bridge_liked_done,
                                    current.importedCount,
                                    current.results.size,
                                    current.newlyLikedCount,
                                )
                            } else {
                                stringResource(
                                    R.string.pagaska_bridge_import_done,
                                    current.importedCount,
                                    current.results.size,
                                )
                            },
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        TruncationNote(current.source)
                        if (!current.manifestWritten) {
                            Text(
                                text = stringResource(R.string.pagaska_bridge_manifest_failed),
                                color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        if (current.failed.isNotEmpty()) {
                            FailedTrackList(current.failed)
                        }
                        if (current.manifestWritten) {
                            BridgeManifestExportButtons(
                                playlistId = current.playlistId,
                                name = current.name,
                            )
                        }
                    }

                    BridgeImportState.Cancelled -> {
                        Text(
                            text = stringResource(R.string.pagaska_bridge_import_cancelled),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }

                    is BridgeImportState.Failed -> {
                        Text(
                            text = current.message,
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }

                    BridgeImportState.Idle, BridgeImportState.Fetching -> Unit
                }
            }
        },
        confirmButton = {
            when (val current = state) {
                is BridgeImportState.Report -> {
                    PagaskaTextButton(
                        enabled = current.matchedCount > 0 &&
                            (current.destination == BridgeImportDestination.LIKED_SONGS ||
                                current.name.isNotBlank()),
                        onClick = { engine.save(context, database) },
                    ) {
                        Text(stringResource(R.string.import_matched_tracks, current.matchedCount))
                    }
                }

                is BridgeImportState.Done -> {
                    if (current.destination == BridgeImportDestination.NEW_PLAYLIST) {
                        PagaskaTextButton(
                            onClick = {
                                val playlistId = current.playlistId
                                engine.reset()
                                onImported(playlistId)
                            },
                        ) {
                            Text(stringResource(R.string.pagaska_bridge_open_playlist))
                        }
                    }
                }

                else -> Unit
            }
        },
        dismissButton = {
            if (busy && state !is BridgeImportState.Saving) {
                PagaskaTextButton(onClick = engine::cancel) {
                    Text(stringResource(R.string.pagaska_bridge_cancel_import))
                }
            } else if (!busy) {
                PagaskaTextButton(onClick = engine::reset) {
                    Text(
                        stringResource(
                            if (state is BridgeImportState.Done) {
                                R.string.pagaska_bridge_close
                            } else {
                                android.R.string.cancel
                            },
                        ),
                    )
                }
            }
        },
    )
}

private fun titleFor(sourceApp: String): Int = when (sourceApp) {
    "csv" -> R.string.pagaska_bridge_csv_file
    "m3u" -> R.string.pagaska_bridge_m3u_file
    else -> R.string.pagaska_bridge
}
