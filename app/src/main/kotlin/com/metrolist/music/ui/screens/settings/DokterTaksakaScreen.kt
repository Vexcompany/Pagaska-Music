/**
 * Pagaska Music Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.ui.screens.settings

import android.text.format.Formatter
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import com.metrolist.music.LocalDatabase
import com.metrolist.music.LocalPlayerAwareWindowInsets
import com.metrolist.music.LocalPlayerConnection
import com.metrolist.music.R
import com.metrolist.music.db.entities.LyricsEntity
import com.metrolist.music.db.entities.Song
import com.metrolist.music.extensions.metadata
import com.metrolist.music.extensions.toMediaItem
import com.metrolist.music.playback.queues.ListQueue
import com.metrolist.music.ui.component.IconButton
import com.metrolist.music.ui.theme.NeoBrutalismMetrics
import com.metrolist.music.ui.theme.NeoBrutalismPalette
import com.metrolist.music.ui.theme.neoClickable
import com.metrolist.music.ui.theme.neoPanel
import com.metrolist.music.ui.theme.neoPrimaryTextColor
import com.metrolist.music.ui.theme.neoSecondaryTextColor
import com.metrolist.music.ui.theme.neoTertiaryTextColor
import com.metrolist.music.ui.utils.backToMain
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.util.Locale

/** How many example rows each section lists before "+N more". */
private const val MAX_ROWS = 20

private data class CacheReport(
    val playerCacheBytes: Long,
    val downloadCacheBytes: Long,
    val playerOrphanKeys: Int,
    val downloadOrphanKeys: Int,
    /** Downloaded songs whose file is no longer in the download cache. */
    val missingDownloads: Int,
)

/**
 * Dokter Taksaka: a health check of the local library.
 *
 * Pagaska is Paskibra Gala Taksaka (SMKN 5 Kota Madiun); the doctor is
 * its mascot. This first version only *reports* — possible duplicate
 * songs, lyrics that failed or were never fetched, empty saved
 * playlists, and download/cache space including orphaned cache entries
 * (cache keys that no longer belong to any song in the database).
 * Nothing is deleted here and no schema changes are involved. The one
 * repair offered is fetching missing/failed lyrics (lyrics cache only,
 * reversible, cancellable); duplicates, playlists, downloads, and cache
 * are only ever reported. Every
 * check reuses existing DAO flows ([com.metrolist.music.db.DatabaseDao]
 * songsByNameAsc / playlistsByNameAsc / downloadedSongsByNameAsc /
 * allSongs / lyrics) plus the same player/download caches the Storage
 * settings screen already reads. Actions are limited to playing the
 * song, opening the playlist, or jumping to Storage settings, where
 * cache clearing already lives behind its own confirmation dialogs.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DokterTaksakaScreen(
    navController: NavController,
) {
    val context = LocalContext.current
    val database = LocalDatabase.current
    val playerConnection = LocalPlayerConnection.current
    val windowInsets = LocalPlayerAwareWindowInsets.current
    val queueTitle = stringResource(R.string.dokter_taksaka)

    // Null until the first emission, so "still loading" is never
    // reported as "everything is healthy".
    val librarySongs by database.songsByNameAsc()
        .collectAsStateWithLifecycle(initialValue = null)
    val playlists by database.playlistsByNameAsc()
        .collectAsStateWithLifecycle(initialValue = null)
    val downloadedSongs by database.downloadedSongsByNameAsc()
        .collectAsStateWithLifecycle(initialValue = null)
    val allSongs by database.allSongs()
        .collectAsStateWithLifecycle(initialValue = null)

    var refreshTick by remember { mutableIntStateOf(0) }

    // --- Lyrics: failed (LYRICS_NOT_FOUND / blank) vs never fetched ---
    // There is no bulk lyrics query in the DAO, so this reuses the
    // existing per-song lyrics(id) flow, batched off the main thread.
    var failedLyricIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var missingLyricIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var lyricsScanning by remember { mutableStateOf(true) }
    val libraryIdsKey = librarySongs?.joinToString(",") { it.id }
    LaunchedEffect(libraryIdsKey, refreshTick) {
        val songs = librarySongs ?: return@LaunchedEffect
        lyricsScanning = true
        val rows = withContext(Dispatchers.IO) {
            // Plain loop, not flatMap: coroutineScope is a suspend function
            // and cannot be called from flatMap's non-suspend lambda.
            buildList {
                for (chunk in songs.chunked(24)) {
                    addAll(
                        coroutineScope {
                            chunk.map { song ->
                                async { song.id to database.lyrics(song.id).first() }
                            }.awaitAll()
                        },
                    )
                }
            }
        }
        failedLyricIds = rows
            .filter { (_, row) ->
                row != null &&
                    (row.lyrics == LyricsEntity.LYRICS_NOT_FOUND || row.lyrics.isBlank())
            }
            .map { it.first }
            .toSet()
        missingLyricIds = rows.filter { it.second == null }.map { it.first }.toSet()
        lyricsScanning = false
    }

    // --- Downloads / cache size + orphaned cache entries ---
    var cacheReport by remember { mutableStateOf<CacheReport?>(null) }
    var cacheUnavailable by remember { mutableStateOf(false) }
    val knownIdsKey = allSongs?.joinToString(",") { it.id }
    val downloadedIdsKey = downloadedSongs?.joinToString(",") { it.id }
    LaunchedEffect(knownIdsKey, downloadedIdsKey, refreshTick) {
        val known = allSongs ?: return@LaunchedEffect
        val downloaded = downloadedSongs ?: return@LaunchedEffect
        val service = playerConnection?.service
        if (service == null) {
            cacheUnavailable = true
            cacheReport = null
            return@LaunchedEffect
        }
        cacheUnavailable = false
        cacheReport = withContext(Dispatchers.IO) {
            runCatching {
                val knownIds = known.mapTo(HashSet()) { it.id }
                val playerKeys = service.playerCache.keys
                val downloadKeys = service.downloadCache.keys
                CacheReport(
                    playerCacheBytes = service.playerCache.cacheSpace,
                    downloadCacheBytes = service.downloadCache.cacheSpace,
                    playerOrphanKeys = playerKeys.count { it !in knownIds },
                    downloadOrphanKeys = downloadKeys.count { it !in knownIds },
                    missingDownloads = downloaded.count { it.id !in downloadKeys },
                )
            }.getOrNull()
        }
        if (cacheReport == null) cacheUnavailable = true
    }

    val songs = librarySongs.orEmpty()
    val songsById = remember(songs) { songs.associateBy { it.id } }

    // --- Possible duplicates: same normalized title + artists ---
    // "Possible" on purpose: a live version and the studio version can
    // share a title and artist. Durations are shown so the user can
    // tell them apart; the doctor never merges or deletes anything.
    val duplicateGroups = remember(songs) {
        songs
            .groupBy { song ->
                val title = song.song.title.normalizedForDoctor()
                val artists = song.orderedArtists
                    .map { it.name.normalizedForDoctor() }
                    .sorted()
                    .joinToString(",")
                "$title|$artists"
            }
            .values
            .filter { it.size > 1 }
            .sortedByDescending { it.size }
    }

    val emptyPlaylists = playlists.orEmpty().filter { it.songCount == 0 }
    val failedLyricSongs = failedLyricIds.mapNotNull { songsById[it] }
    val missingLyricSongs = missingLyricIds.mapNotNull { songsById[it] }
    val orphanKeys = (cacheReport?.playerOrphanKeys ?: 0) +
        (cacheReport?.downloadOrphanKeys ?: 0)
    // Missing (never fetched) lyrics count too: without them the verdict
    // could say "All healthy" right above the never-fetched list.
    val issueCount = duplicateGroups.size + failedLyricSongs.size +
        missingLyricSongs.size + emptyPlaylists.size + orphanKeys +
        (cacheReport?.missingDownloads ?: 0)
    val stillChecking = librarySongs == null || playlists == null ||
        lyricsScanning || (cacheReport == null && !cacheUnavailable)

    fun playSong(song: Song) {
        playerConnection?.playQueue(
            ListQueue(title = queueTitle, items = listOf(song.toMediaItem())),
        )
    }

    // --- Safe one-tap fix: fetch missing/failed lyrics ---
    // This is the only repair Dokter performs, because it is reversible
    // and touches nothing but the lyrics cache: no song, playlist,
    // download, or cache entry is deleted or merged, ever. Fetches run
    // one at a time (gentle on providers/rate limits), transient
    // failures are not stored as permanent LYRICS_NOT_FOUND, and tapping
    // again stops the run; songs already fetched keep their lyrics.
    val fixScope = rememberCoroutineScope()
    var fixJob by remember { mutableStateOf<Job?>(null) }
    var fixProgress by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    var fixResult by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    var fixStopped by remember { mutableStateOf(false) }
    val lyricsToFix = (missingLyricSongs + failedLyricSongs).distinctBy { it.id }

    fun toggleLyricsFix() {
        val running = fixJob
        if (running?.isActive == true) {
            running.cancel()
            return
        }
        if (lyricsToFix.isEmpty()) return
        fixResult = null
        fixStopped = false
        fixProgress = 0 to lyricsToFix.size
        fixJob =
            fixScope.launch {
                var found = 0
                var stillMissing = 0
                try {
                    val lyricsHelper =
                        withContext(Dispatchers.IO) {
                            EntryPointAccessors.fromApplication(
                                context.applicationContext,
                                com.metrolist.music.di.LyricsHelperEntryPoint::class.java,
                            ).lyricsHelper()
                        }
                    lyricsToFix.forEachIndexed { index, song ->
                        val metadata = song.toMediaItem().metadata
                        val fetched =
                            runCatching {
                                withContext(Dispatchers.IO) { lyricsHelper.getLyrics(metadata) }
                            }.getOrNull()
                        if (fetched != null && !fetched.isTransientFailure) {
                            database.query {
                                upsert(
                                    LyricsEntity(metadata.id, fetched.lyrics, fetched.provider),
                                )
                            }
                            if (fetched.lyrics == LyricsEntity.LYRICS_NOT_FOUND ||
                                fetched.lyrics.isBlank()
                            ) {
                                stillMissing++
                            } else {
                                found++
                            }
                        } else {
                            stillMissing++
                        }
                        fixProgress = (index + 1) to lyricsToFix.size
                        // Small pause between songs: one-tap must not
                        // hammer lyrics providers into rate-limiting.
                        delay(250)
                    }
                    fixResult = found to stillMissing
                } catch (e: CancellationException) {
                    fixStopped = true
                    throw e
                } finally {
                    fixProgress = null
                    fixJob = null
                    // Re-scan so the lists and verdict reflect the fix.
                    refreshTick++
                }
            }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .windowInsetsPadding(
                windowInsets.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom),
            ),
    ) {
        Spacer(Modifier.windowInsetsPadding(windowInsets.only(WindowInsetsSides.Top)))
        TopAppBar(
            title = { Text(stringResource(R.string.dokter_taksaka)) },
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
            // Mascot + verdict.
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .neoPanel()
                    .padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                DokterTaksakaMascot(modifier = Modifier.size(width = 104.dp, height = 156.dp))
                Spacer(Modifier.width(14.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.dokter_taksaka_intro),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = when {
                            stillChecking ->
                                stringResource(R.string.dokter_taksaka_checking)
                            issueCount == 0 ->
                                stringResource(R.string.dokter_taksaka_healthy)
                            else -> stringResource(
                                R.string.dokter_taksaka_issues,
                                issueCount,
                            )
                        },
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = when {
                            stillChecking -> neoPrimaryTextColor()
                            issueCount == 0 -> neoSecondaryTextColor()
                            else -> neoTertiaryTextColor()
                        },
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = stringResource(
                            R.string.dokter_taksaka_library_size,
                            songs.size,
                            playlists.orEmpty().size,
                            downloadedSongs.orEmpty().size,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            DokterActionRow(
                label = stringResource(R.string.dokter_taksaka_check_again),
                accent = NeoBrutalismPalette.Lime,
                onClick = { refreshTick++ },
            )

            // Possible duplicates.
            DokterSection(
                title = stringResource(R.string.dokter_taksaka_duplicates),
                description = stringResource(R.string.dokter_taksaka_duplicates_desc),
                accent = NeoBrutalismPalette.Yellow,
            ) {
                if (duplicateGroups.isEmpty()) {
                    DokterOkLine(stringResource(R.string.dokter_taksaka_duplicates_ok))
                } else {
                    duplicateGroups.take(MAX_ROWS).forEach { group ->
                        group.forEach { song ->
                            DokterSongRow(song = song, onClick = { playSong(song) })
                        }
                        Spacer(Modifier.height(4.dp))
                    }
                    DokterMoreLine(duplicateGroups.size - MAX_ROWS)
                }
            }

            // Lyrics.
            DokterSection(
                title = stringResource(R.string.dokter_taksaka_lyrics),
                description = stringResource(R.string.dokter_taksaka_lyrics_desc),
                accent = NeoBrutalismPalette.Pink,
            ) {
                if (!lyricsScanning && lyricsToFix.isNotEmpty()) {
                    DokterCountLine(
                        stringResource(
                            R.string.dokter_taksaka_fix_lyrics_desc,
                            lyricsToFix.size,
                        ),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    DokterActionRow(
                        label =
                            fixProgress?.let { (done, total) ->
                                stringResource(
                                    R.string.dokter_taksaka_fixing_lyrics,
                                    done,
                                    total,
                                )
                            } ?: stringResource(R.string.dokter_taksaka_fix_lyrics),
                        accent = NeoBrutalismPalette.Lime,
                        onClick = { toggleLyricsFix() },
                    )
                    Spacer(Modifier.height(8.dp))
                }
                fixResult?.let { (found, stillMissing) ->
                    DokterCountLine(
                        stringResource(
                            R.string.dokter_taksaka_fix_done,
                            found,
                            stillMissing,
                        ),
                        color = neoSecondaryTextColor(),
                    )
                }
                if (fixStopped) {
                    DokterCountLine(
                        stringResource(R.string.dokter_taksaka_fix_stopped),
                        color = neoPrimaryTextColor(),
                    )
                }
                when {
                    lyricsScanning ->
                        DokterOkLine(stringResource(R.string.dokter_taksaka_checking))
                    failedLyricSongs.isEmpty() && missingLyricSongs.isEmpty() ->
                        DokterOkLine(stringResource(R.string.dokter_taksaka_lyrics_ok))
                    else -> {
                        if (failedLyricSongs.isNotEmpty()) {
                            DokterCountLine(
                                stringResource(
                                    R.string.dokter_taksaka_lyrics_failed,
                                    failedLyricSongs.size,
                                ),
                                color = neoTertiaryTextColor(),
                            )
                            failedLyricSongs.take(MAX_ROWS).forEach { song ->
                                DokterSongRow(song = song, onClick = { playSong(song) })
                            }
                            DokterMoreLine(failedLyricSongs.size - MAX_ROWS)
                        }
                        if (missingLyricSongs.isNotEmpty()) {
                            DokterCountLine(
                                stringResource(
                                    R.string.dokter_taksaka_lyrics_missing,
                                    missingLyricSongs.size,
                                ),
                                color = neoPrimaryTextColor(),
                            )
                            missingLyricSongs.take(MAX_ROWS).forEach { song ->
                                DokterSongRow(song = song, onClick = { playSong(song) })
                            }
                            DokterMoreLine(missingLyricSongs.size - MAX_ROWS)
                        }
                    }
                }
            }

            // Empty saved playlists.
            DokterSection(
                title = stringResource(R.string.dokter_taksaka_empty_playlists),
                description = stringResource(
                    R.string.dokter_taksaka_empty_playlists_desc,
                ),
                accent = NeoBrutalismPalette.Lime,
            ) {
                if (emptyPlaylists.isEmpty()) {
                    DokterOkLine(
                        stringResource(R.string.dokter_taksaka_empty_playlists_ok),
                    )
                } else {
                    emptyPlaylists.take(MAX_ROWS).forEach { playlist ->
                        DokterTextRow(
                            title = playlist.playlist.name,
                            subtitle = stringResource(
                                R.string.dokter_taksaka_open_playlist,
                            ),
                            onClick = {
                                navController.navigate(
                                    "local_playlist/${playlist.playlist.id}",
                                )
                            },
                        )
                    }
                    DokterMoreLine(emptyPlaylists.size - MAX_ROWS)
                }
            }

            // Downloads and cache.
            DokterSection(
                title = stringResource(R.string.dokter_taksaka_storage),
                description = stringResource(R.string.dokter_taksaka_storage_desc),
                accent = NeoBrutalismPalette.Yellow,
            ) {
                val report = cacheReport
                when {
                    cacheUnavailable ->
                        DokterOkLine(
                            stringResource(R.string.dokter_taksaka_storage_unavailable),
                        )
                    report == null ->
                        DokterOkLine(stringResource(R.string.dokter_taksaka_checking))
                    else -> {
                        DokterCountLine(
                            stringResource(
                                R.string.dokter_taksaka_storage_sizes,
                                Formatter.formatShortFileSize(
                                    context,
                                    report.downloadCacheBytes,
                                ),
                                Formatter.formatShortFileSize(
                                    context,
                                    report.playerCacheBytes,
                                ),
                            ),
                            color = neoPrimaryTextColor(),
                        )
                        if (orphanKeys > 0) {
                            DokterCountLine(
                                stringResource(
                                    R.string.dokter_taksaka_storage_orphans,
                                    orphanKeys,
                                ),
                                color = neoTertiaryTextColor(),
                            )
                        }
                        if (report.missingDownloads > 0) {
                            DokterCountLine(
                                stringResource(
                                    R.string.dokter_taksaka_storage_missing_downloads,
                                    report.missingDownloads,
                                ),
                                color = neoTertiaryTextColor(),
                            )
                        }
                        if (orphanKeys == 0 && report.missingDownloads == 0) {
                            DokterOkLine(
                                stringResource(R.string.dokter_taksaka_storage_ok),
                            )
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                DokterActionRow(
                    label = stringResource(R.string.dokter_taksaka_open_storage),
                    accent = NeoBrutalismPalette.Pink,
                    onClick = { navController.navigate("settings/storage") },
                )
            }

            Text(
                text = stringResource(R.string.dokter_taksaka_read_only_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(16.dp))
        }
    }
}

private fun String.normalizedForDoctor(): String =
    lowercase(Locale.ROOT)
        .replace(Regex("[^\\p{L}\\p{N} ]"), " ")
        .replace(Regex("\\s+"), " ")
        .trim()

@Composable
private fun DokterSection(
    title: String,
    description: String,
    accent: Color,
    content: @Composable () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .neoPanel()
            .padding(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(14.dp)
                    .clip(RoundedCornerShape(NeoBrutalismMetrics.Corner))
                    .background(accent)
                    .border(
                        width = NeoBrutalismMetrics.Border,
                        color = NeoBrutalismPalette.Ink,
                        shape = RoundedCornerShape(NeoBrutalismMetrics.Corner),
                    ),
            )
            Spacer(Modifier.width(10.dp))
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
        Spacer(Modifier.height(4.dp))
        Text(
            text = description,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(8.dp))
        content()
    }
}

@Composable
private fun DokterOkLine(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        fontWeight = FontWeight.Bold,
        color = neoSecondaryTextColor(),
    )
}

@Composable
private fun DokterCountLine(
    text: String,
    color: Color,
) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        fontWeight = FontWeight.Bold,
        color = color,
    )
    Spacer(Modifier.height(4.dp))
}

@Composable
private fun DokterMoreLine(remaining: Int) {
    if (remaining > 0) {
        Text(
            text = stringResource(R.string.dokter_taksaka_more, remaining),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun DokterSongRow(
    song: Song,
    onClick: () -> Unit,
) {
    val artists = song.orderedArtists.joinToString(", ") { it.name }
    val duration = song.song.duration
    val subtitle = listOf(
        artists,
        if (duration > 0) "%d:%02d".format(duration / 60, duration % 60) else "",
        if (song.song.isDownloaded) {
            stringResource(R.string.dokter_taksaka_downloaded)
        } else {
            ""
        },
    ).filter { it.isNotBlank() }.joinToString(" · ")
    DokterTextRow(
        title = song.song.title,
        subtitle = subtitle,
        onClick = onClick,
    )
}

@Composable
private fun DokterTextRow(
    title: String,
    subtitle: String,
    onClick: () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .neoClickable(interactionSource = interactionSource, onClick = onClick)
            .padding(vertical = 6.dp),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (subtitle.isNotBlank()) {
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun DokterActionRow(
    label: String,
    accent: Color,
    onClick: () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .neoPanel(interactionSource = interactionSource)
            .neoClickable(interactionSource = interactionSource, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(14.dp)
                .clip(RoundedCornerShape(NeoBrutalismMetrics.Corner))
                .background(accent)
                .border(
                    width = NeoBrutalismMetrics.Border,
                    color = NeoBrutalismPalette.Ink,
                    shape = RoundedCornerShape(NeoBrutalismMetrics.Corner),
                ),
        )
        Spacer(Modifier.width(10.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

/**
 * Dokter Taksaka mascot artwork supplied by Vex (paskibra doctor
 * saluting, red PG clipboard), shipped as a compressed transparent
 * WebP in drawable-nodpi. The yellow panel and pink/lime accents
 * behind the character keep the white uniform readable on light,
 * dark and pure-black themes alike.
 */
@Composable
private fun DokterTaksakaMascot(modifier: Modifier = Modifier) {
    Box(modifier = modifier) {
        // Neo Brutalism backdrop: yellow panel with hard ink border,
        // offset pink square and lime dot (B Rapi density).
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(start = 6.dp, top = 10.dp, end = 2.dp, bottom = 2.dp)
                .clip(RoundedCornerShape(NeoBrutalismMetrics.Corner))
                .background(NeoBrutalismPalette.Yellow)
                .border(
                    width = NeoBrutalismMetrics.Border,
                    color = NeoBrutalismPalette.Ink,
                    shape = RoundedCornerShape(NeoBrutalismMetrics.Corner),
                ),
        )
        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .size(18.dp)
                .clip(CircleShape)
                .background(NeoBrutalismPalette.Pink)
                .border(
                    width = NeoBrutalismMetrics.Border,
                    color = NeoBrutalismPalette.Ink,
                    shape = CircleShape,
                ),
        )
        Box(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .size(14.dp)
                .background(NeoBrutalismPalette.Lime)
                .border(
                    width = NeoBrutalismMetrics.Border,
                    color = NeoBrutalismPalette.Ink,
                ),
        )
        Image(
            painter = painterResource(R.drawable.dokter_taksaka),
            contentDescription = stringResource(R.string.dokter_taksaka_mascot_desc),
            contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxSize(),
        )
    }
}
