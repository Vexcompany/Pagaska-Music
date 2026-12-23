package com.metrolist.music.ui.menu

import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.metrolist.music.LocalDatabase
import com.metrolist.music.R
import com.metrolist.music.ui.component.PagaskaOutlinedButton
import com.metrolist.music.ui.component.PagaskaTextButton
import com.metrolist.music.utils.BridgeImportDestination
import com.metrolist.music.utils.BridgeImportEngine
import com.metrolist.music.utils.BridgeImportSource
import com.metrolist.music.utils.BridgeImportState
import com.metrolist.music.utils.BridgeManifestStore
import com.metrolist.music.utils.BridgeMatchStatus
import com.metrolist.music.utils.BridgeTrackResult
import com.metrolist.music.utils.getExportFileUri
import com.metrolist.music.utils.saveToPublicDocuments
import kotlinx.coroutines.launch

/** Holds the Bridge engine across rotation; cancelled when cleared. */
class BridgeImportViewModel : ViewModel() {
    val engine = BridgeImportEngine()

    override fun onCleared() {
        engine.close()
    }
}

/**
 * Pagaska Bridge link import (Spotify / Apple Music): fetch, preview with
 * an editable name and honest session-cap accounting, fail-closed matching
 * with cancel, a per-track failure report with retry, then one atomic save
 * plus the playlist.json manifest, which can be shared or saved from the
 * done state.
 */
@Composable
fun ExternalPlaylistImportDialog(
    isVisible: Boolean,
    onDismiss: () -> Unit,
    onImported: (String) -> Unit,
    // Example link shown in the empty field; Pagaska Bridge passes the
    // service the user picked (Spotify or Apple Music). Display only:
    // link parsing and matching accept both services either way.
    placeholderUrl: String = "https://open.spotify.com/playlist/...",
    viewModel: BridgeImportViewModel = viewModel(key = "bridge-link-import"),
) {
    if (!isVisible) return

    val context = LocalContext.current
    val database = LocalDatabase.current
    val coroutineScope = rememberCoroutineScope()
    val engine = viewModel.engine
    val state by engine.state.collectAsStateWithLifecycle()

    var url by remember { mutableStateOf("") }
    val busy = state is BridgeImportState.Fetching ||
        state is BridgeImportState.Matching ||
        state is BridgeImportState.Saving

    fun close() {
        engine.reset()
        onDismiss()
    }

    AlertDialog(
        onDismissRequest = { if (!busy) close() },
        title = { Text(stringResource(R.string.import_external_playlist)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                when (val current = state) {
                    BridgeImportState.Idle, BridgeImportState.Cancelled,
                    is BridgeImportState.Failed,
                    -> {
                        Text(
                            text = stringResource(R.string.external_playlist_import_description),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        OutlinedTextField(
                            value = url,
                            onValueChange = { url = it },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                            label = { Text(stringResource(R.string.playlist_link)) },
                            placeholder = { Text(placeholderUrl) },
                        )
                        if (current is BridgeImportState.Failed) {
                            Text(
                                current.message,
                                color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        if (current == BridgeImportState.Cancelled) {
                            Text(
                                text = stringResource(R.string.pagaska_bridge_import_cancelled),
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        Button(
                            onClick = { engine.fetch(context, url) },
                            enabled = url.isNotBlank(),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(stringResource(R.string.pagaska_bridge_fetch_playlist))
                        }
                    }

                    BridgeImportState.Fetching -> {
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            CircularProgressIndicator()
                            Text(stringResource(R.string.fetching_playlist))
                        }
                    }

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
                                label = { Text(stringResource(R.string.pagaska_bridge_playlist_name)) },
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
                PagaskaTextButton(onClick = ::close) {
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

/** Shared preview for link and file imports: name, destination, counts. */
@Composable
internal fun BridgeSourcePreview(
    source: BridgeImportSource,
    name: String,
    destination: BridgeImportDestination,
    onNameChange: (String) -> Unit,
    onDestinationChange: (BridgeImportDestination) -> Unit,
) {
    if (destination == BridgeImportDestination.NEW_PLAYLIST) {
        OutlinedTextField(
            value = name,
            onValueChange = onNameChange,
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            label = { Text(stringResource(R.string.pagaska_bridge_playlist_name)) },
        )
    }
    BridgeDestinationSelector(
        destination = destination,
        onDestinationChange = onDestinationChange,
    )
    Text(
        text = stringResource(
            R.string.pagaska_bridge_source_tracks,
            source.entries.size,
        ),
        style = MaterialTheme.typography.bodyMedium,
    )
    TruncationNote(source)
}

@Composable
internal fun BridgeDestinationSelector(
    destination: BridgeImportDestination,
    onDestinationChange: (BridgeImportDestination) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = stringResource(R.string.pagaska_bridge_destination),
            style = MaterialTheme.typography.titleSmall,
        )
        Row(modifier = Modifier.fillMaxWidth()) {
            RadioButton(
                selected = destination == BridgeImportDestination.NEW_PLAYLIST,
                onClick = { onDestinationChange(BridgeImportDestination.NEW_PLAYLIST) },
            )
            Text(
                text = stringResource(R.string.pagaska_bridge_destination_new_playlist),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(top = 12.dp),
            )
        }
        Row(modifier = Modifier.fillMaxWidth()) {
            RadioButton(
                selected = destination == BridgeImportDestination.LIKED_SONGS,
                onClick = { onDestinationChange(BridgeImportDestination.LIKED_SONGS) },
            )
            Column(modifier = Modifier.padding(top = 12.dp)) {
                Text(
                    text = stringResource(R.string.liked_songs),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    text = stringResource(R.string.pagaska_bridge_destination_liked_description),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** Share / save playlist.json from the done state; never throws to UI. */
@Composable
internal fun BridgeManifestExportButtons(
    playlistId: String,
    name: String,
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        PagaskaOutlinedButton(
            modifier = Modifier.fillMaxWidth(),
            onClick = {
                coroutineScope.launch {
                    runCatching {
                        val file = BridgeManifestStore.exportCopy(context, playlistId, name)
                        if (file != null) {
                            val uri = getExportFileUri(context, file)
                            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                type = "application/json"
                                putExtra(Intent.EXTRA_STREAM, uri)
                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            }
                            context.startActivity(
                                Intent.createChooser(
                                    shareIntent,
                                    context.getString(R.string.pagaska_bridge_export_manifest),
                                ),
                            )
                        }
                    }.onFailure {
                        Toast.makeText(context, R.string.export_failed, Toast.LENGTH_SHORT).show()
                    }
                }
            },
        ) {
            Text(stringResource(R.string.pagaska_bridge_share_manifest))
        }
        PagaskaOutlinedButton(
            modifier = Modifier.fillMaxWidth(),
            onClick = {
                coroutineScope.launch {
                    val file = runCatching {
                        BridgeManifestStore.exportCopy(context, playlistId, name)
                    }.getOrNull()
                    val saved = file?.let {
                        saveToPublicDocuments(context, it, "application/json")
                    }
                    Toast.makeText(
                        context,
                        if (saved?.isSuccess == true) {
                            R.string.export_success
                        } else {
                            R.string.export_failed
                        },
                        Toast.LENGTH_SHORT,
                    ).show()
                }
            },
        ) {
            Text(stringResource(R.string.pagaska_bridge_save_manifest))
        }
    }
}

@Composable
internal fun TruncationNote(source: BridgeImportSource) {
    if (!source.truncated) return
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = if (source.totalTracks != null) {
                stringResource(
                    R.string.pagaska_bridge_truncated_of_total,
                    source.entries.size,
                    source.totalTracks,
                )
            } else {
                stringResource(
                    R.string.pagaska_bridge_truncated_session,
                    source.entries.size,
                )
            },
            color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodySmall,
        )
        // The remainder is not imported and not silently discarded: say
        // what happens to it and what the honest workaround is. Link
        // imports cap at 500 tracks per session; file imports at 2,000.
        Text(
            text = stringResource(
                if (source.sourceApp == "csv" || source.sourceApp == "m3u") {
                    R.string.pagaska_bridge_truncated_file_remainder
                } else {
                    R.string.pagaska_bridge_truncated_link_remainder
                },
            ),
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

/**
 * Explains selective retry: only network / rate-limit / timeout failures
 * get a retry button, because repeating a settled search (not found, no
 * confident match, ambiguous, wrong version) would answer the same way.
 */
@Composable
internal fun BridgeRetryNote(report: BridgeImportState.Report) {
    val settled = report.failed.count {
        !it.status.isRetryable && it.status != BridgeMatchStatus.SKIPPED_DUPLICATE
    }
    if (settled == 0) return
    Text(
        text = stringResource(R.string.pagaska_bridge_retry_settled_note, settled),
        style = MaterialTheme.typography.bodySmall,
    )
}

@Composable
internal fun FailedTrackList(failed: List<BridgeTrackResult>) {
    LazyColumn(modifier = Modifier.heightIn(max = 220.dp)) {
        items(failed, key = { it.entry.sourceIndex }) { result ->
            Column(modifier = Modifier.padding(vertical = 5.dp)) {
                Text(
                    text = (result.entry.sourceIndex + 1).toString() + ". " +
                        result.entry.title + " · " + result.entry.artist,
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    text = if (result.status == BridgeMatchStatus.VERSION_REJECTED) {
                        stringResource(R.string.pagaska_bridge_status_version_rejected)
                    } else {
                        stringResource(
                            when (result.status) {
                                BridgeMatchStatus.NOT_FOUND -> R.string.pagaska_bridge_status_not_found
                                BridgeMatchStatus.BELOW_THRESHOLD ->
                                    R.string.pagaska_bridge_status_below_threshold
                                BridgeMatchStatus.AMBIGUOUS -> R.string.pagaska_bridge_status_ambiguous
                                BridgeMatchStatus.FAILED_NETWORK -> R.string.pagaska_bridge_status_network
                                BridgeMatchStatus.FAILED_RATE_LIMITED ->
                                    R.string.pagaska_bridge_status_rate_limited
                                BridgeMatchStatus.TIMEOUT -> R.string.pagaska_bridge_status_timeout
                                BridgeMatchStatus.SKIPPED_DUPLICATE ->
                                    R.string.pagaska_bridge_status_duplicate
                                else -> R.string.external_track_not_matched
                            },
                        )
                    },
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}
