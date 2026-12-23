/**
 * Pagaska Music Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 *
 * Pagaska Bridge import engine + playlist.json manifest (Tingkat 1, slices
 * 1-2: Spotify / Apple Music links and CSV / M3U files). One engine for
 * every source: fetch, preview with an
 * editable name, fail-closed matching with per-track progress and cancel,
 * a per-track failure report with retry, one atomic save in source order,
 * and a manifest that records where every track came from and what it was
 * matched to. The database schema is untouched; the manifest joins by
 * playlistId from filesDir/bridge/<playlistId>/playlist.json.
 */
package com.metrolist.music.utils

import android.content.Context
import com.metrolist.innertube.YouTube
import com.metrolist.innertube.models.SongItem
import com.metrolist.music.db.MusicDatabase
import com.metrolist.music.db.entities.Playlist
import com.metrolist.music.db.entities.PlaylistEntity
import com.metrolist.music.db.entities.SongEntity
import com.metrolist.music.models.toMediaMetadata
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Per-track outcome, persisted verbatim in the manifest. */
enum class BridgeMatchStatus(val manifestValue: String) {
    MATCHED("matched"),
    MATCHED_LINK("matched_link"),
    MATCHED_ISRC("matched_isrc"),
    NOT_FOUND("not_found"),
    BELOW_THRESHOLD("below_threshold"),
    AMBIGUOUS("ambiguous"),

    // Only a wrong-version candidate (slowed/reverb/nightcore/sped-up/
    // karaoke/cover/instrumental) was found for a source that is not that
    // version; rejected per track without failing the whole import.
    VERSION_REJECTED("version_rejected"),
    FAILED_NETWORK("failed_network"),
    FAILED_RATE_LIMITED("failed_rate_limited"),
    TIMEOUT("timeout"),
    SKIPPED_DUPLICATE("skipped_duplicate"),
    ;

    val isMatched: Boolean
        get() = this == MATCHED || this == MATCHED_LINK || this == MATCHED_ISRC

    /**
     * Failures a retry can plausibly fix. Deterministic outcomes
     * (not found, below threshold, ambiguous, wrong version, duplicate)
     * would repeat the identical search and get the identical answer, so
     * they are never offered or run as a retry.
     */
    val isRetryable: Boolean
        get() = this == FAILED_NETWORK || this == FAILED_RATE_LIMITED || this == TIMEOUT
}

enum class BridgeMatchMethod(val manifestValue: String) {
    LINK("link"),
    ISRC("isrc"),
    SEARCH("search"),
}

data class BridgeTrackResult(
    val entry: PlaylistImportEntry,
    val song: SongItem?,
    val status: BridgeMatchStatus,
    val method: BridgeMatchMethod,
    val score: Double,
)

@Serializable
data class BridgeManifestTrack(
    val index: Int,
    val sourceTitle: String,
    val sourceArtist: String,
    val sourceAlbum: String? = null,
    val sourceDurationSeconds: Long? = null,
    val sourceTrackId: String? = null,
    val isrc: String? = null,
    val status: String,
    val matchMethod: String,
    val score: Double? = null,
    val videoId: String? = null,
    val matchedTitle: String? = null,
    val matchedArtist: String? = null,
    val pagaskaUrl: String? = null,
)

@Serializable
data class BridgePlaylistManifest(
    val schemaVersion: Int = 1,
    val kind: String = "pagaska-bridge-playlist",
    val playlistId: String,
    val sourceApp: String,
    val sourceUrl: String? = null,
    val sourcePlaylistId: String? = null,
    val sourceName: String,
    val importedName: String,
    val artworkUrl: String? = null,
    val importedAt: String,
    val updatedAt: String,
    val totalSourceTracks: Int? = null,
    val truncated: Boolean = false,
    val importedCount: Int,
    val failedCount: Int,
    val tracks: List<BridgeManifestTrack>,
)

object BridgeManifestStore {
    private val json = Json {
        ignoreUnknownKeys = true
        prettyPrint = true
        // The manifest must carry its own schemaVersion/kind as evidence.
        encodeDefaults = true
    }

    fun manifestFile(context: Context, playlistId: String): File =
        File(File(File(context.filesDir, "bridge"), playlistId), "playlist.json")

    /**
     * Atomic write: tmp file in the same folder, then rename over.
     * [folderId] defaults to the playlist id; Liked Songs imports pass a
     * unique folder per import so each import keeps its own manifest
     * instead of overwriting the previous one under LP_LIKED.
     */
    suspend fun write(
        context: Context,
        manifest: BridgePlaylistManifest,
        folderId: String = manifest.playlistId,
    ) {
        withContext(Dispatchers.IO) {
            val file = manifestFile(context, folderId)
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, "playlist.json.tmp")
            tmp.writeText(json.encodeToString(manifest))
            if (!tmp.renameTo(file)) {
                tmp.copyTo(file, overwrite = true)
                tmp.delete()
            }
        }
    }

    suspend fun read(context: Context, playlistId: String): BridgePlaylistManifest? =
        withContext(Dispatchers.IO) {
            val file = manifestFile(context, playlistId)
            if (!file.isFile) {
                null
            } else {
                runCatching { json.decodeFromString<BridgePlaylistManifest>(file.readText()) }.getOrNull()
            }
        }

    /**
     * Copy of the manifest in cacheDir for sharing/saving, so the
     * FileProvider surface does not need a files-path entry.
     */
    suspend fun exportCopy(context: Context, playlistId: String, displayName: String): File? =
        withContext(Dispatchers.IO) {
            val source = manifestFile(context, playlistId)
            if (!source.isFile) return@withContext null
            val dir = File(context.cacheDir, "bridge-export").apply { mkdirs() }
            val safeName = displayName.replace(Regex("[^A-Za-z0-9._-]+"), "_").trim('_')
                .ifBlank { "pagaska-bridge" }
            val target = File(dir, "$safeName-playlist.json")
            source.copyTo(target, overwrite = true)
            target
        }

    suspend fun delete(context: Context, playlistId: String) {
        withContext(Dispatchers.IO) {
            manifestFile(context, playlistId).parentFile?.deleteRecursively()
        }
    }
}

/**
 * Unified source model every Bridge import runs on, whatever produced it:
 * a fetched Spotify/Apple playlist or a parsed CSV/M3U file. [sourceApp]
 * is the manifest value ("spotify", "apple_music", "csv", "m3u").
 */
data class BridgeImportSource(
    val sourceApp: String,
    val sourceName: String,
    val entries: List<PlaylistImportEntry>,
    val sourceUrl: String? = null,
    val sourcePlaylistId: String? = null,
    val artworkUrl: String? = null,
    val totalTracks: Int? = null,
    val truncated: Boolean = false,
)

/**
 * Where a finished import lands. Each import is its own local playlist by
 * default; Liked Songs is the legacy alternative and is idempotent
 * ("make sure it is liked", never a toggle).
 */
enum class BridgeImportDestination { NEW_PLAYLIST, LIKED_SONGS }

sealed interface BridgeImportState {
    data object Idle : BridgeImportState

    data object Fetching : BridgeImportState

    data class Preview(
        val source: BridgeImportSource,
        val name: String,
        val destination: BridgeImportDestination = BridgeImportDestination.NEW_PLAYLIST,
    ) : BridgeImportState

    data class Matching(
        val source: BridgeImportSource,
        val name: String,
        val done: Int,
        val total: Int,
        val destination: BridgeImportDestination = BridgeImportDestination.NEW_PLAYLIST,
    ) : BridgeImportState

    data class Report(
        val source: BridgeImportSource,
        val name: String,
        val results: List<BridgeTrackResult>,
        val destination: BridgeImportDestination = BridgeImportDestination.NEW_PLAYLIST,
    ) : BridgeImportState {
        val matchedCount: Int get() = results.count { it.status.isMatched }
        val failed: List<BridgeTrackResult> get() = results.filter { !it.status.isMatched }

        /**
         * Failed tracks a retry can actually re-match: only transient
         * network / rate-limit / timeout failures. Deterministic misses
         * are not retried; the same search would answer the same way.
         */
        val retryableFailed: List<BridgeTrackResult>
            get() = failed.filter { it.status.isRetryable }
    }

    data class Saving(
        val source: BridgeImportSource,
        val name: String,
        val results: List<BridgeTrackResult>,
        val destination: BridgeImportDestination = BridgeImportDestination.NEW_PLAYLIST,
    ) : BridgeImportState

    data class Done(
        val playlistId: String,
        val source: BridgeImportSource,
        val name: String,
        val results: List<BridgeTrackResult>,
        val manifestWritten: Boolean,
        val destination: BridgeImportDestination = BridgeImportDestination.NEW_PLAYLIST,
        /** Liked Songs only: how many were not already liked. */
        val newlyLikedCount: Int = 0,
    ) : BridgeImportState {
        val importedCount: Int get() = results.count { it.status.isMatched }
        val failed: List<BridgeTrackResult> get() = results.filter { !it.status.isMatched }
    }

    data class Failed(val message: String) : BridgeImportState

    data object Cancelled : BridgeImportState
}

/**
 * Orchestrates one Bridge import. Held by a ViewModel so rotation keeps the
 * state; [cancel] stops fetch or matching, and a cancelled match never
 * creates a playlist.
 */
class BridgeImportEngine {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var job: Job? = null

    // Incremented on every new operation/reset so a superseded job that
    // finishes late (blocking fetches cannot always be interrupted) can
    // never overwrite the state of its successor.
    private var generation = 0

    private val _state = MutableStateFlow<BridgeImportState>(BridgeImportState.Idle)
    val state: StateFlow<BridgeImportState> = _state.asStateFlow()

    fun fetch(context: Context, url: String) {
        job?.cancel()
        val gen = ++generation
        _state.value = BridgeImportState.Fetching
        job = scope.launch {
            try {
                val playlist = PlaylistLinkFetcher.fetch(context.applicationContext, url)
                if (gen == generation) {
                    _state.value = BridgeImportState.Preview(
                        playlist.toBridgeSource(),
                        defaultName(playlist),
                    )
                }
            } catch (timeout: TimeoutCancellationException) {
                if (gen == generation) {
                    _state.value = BridgeImportState.Failed(
                        "Fetching this playlist timed out. Check the link and try again.",
                    )
                }
            } catch (cancelled: CancellationException) {
                if (gen == generation) _state.value = BridgeImportState.Cancelled
            } catch (exception: Exception) {
                if (gen == generation) {
                    _state.value = BridgeImportState.Failed(
                        exception.message ?: "Could not fetch this playlist.",
                    )
                }
            }
        }
    }

    /** Source metadata name, with a dated generic fallback. */
    private fun defaultName(playlist: ExternalPlaylist): String {
        val generic = when (playlist.source) {
            ExternalPlaylistSource.SPOTIFY -> "Spotify Playlist"
            ExternalPlaylistSource.APPLE_MUSIC -> "Apple Music Playlist"
        }
        if (playlist.title.isNotBlank() && playlist.title != generic) return playlist.title
        val date = java.time.LocalDate.now()
            .format(DateTimeFormatter.ofPattern("d MMM yyyy", java.util.Locale.ENGLISH))
        val label = when (playlist.source) {
            ExternalPlaylistSource.SPOTIFY -> "Spotify playlist"
            ExternalPlaylistSource.APPLE_MUSIC -> "Apple Music playlist"
        }
        return "$label · $date"
    }

    fun setName(name: String) {
        _state.value = when (val current = _state.value) {
            is BridgeImportState.Preview -> current.copy(name = name)
            is BridgeImportState.Report -> current.copy(name = name)
            else -> current
        }
    }

    /**
     * Enter preview for an already-parsed source (CSV/M3U file). The file
     * was read and parsed by the caller on IO/Default; matching, saving,
     * and the manifest run through this same engine from here.
     */
    fun preview(source: BridgeImportSource, name: String) {
        generation++
        job?.cancel()
        _state.value = BridgeImportState.Preview(source, name)
    }

    fun setDestination(destination: BridgeImportDestination) {
        _state.value = when (val current = _state.value) {
            is BridgeImportState.Preview -> current.copy(destination = destination)
            is BridgeImportState.Report -> current.copy(destination = destination)
            else -> current
        }
    }

    fun startMatching() {
        val preview = _state.value as? BridgeImportState.Preview ?: return
        matchEntries(
            preview.source,
            preview.name,
            preview.source.entries,
            emptyList(),
            preview.destination,
        )
    }

    /**
     * Re-match only transient failures (network / rate-limit / timeout).
     * Matched tracks and deterministic misses are kept as they are, so a
     * retry never drops a reported miss or repeats a settled search.
     */
    fun retryFailed() {
        val report = _state.value as? BridgeImportState.Report ?: return
        val retryEntries = report.retryableFailed.map { it.entry }
        if (retryEntries.isEmpty()) return
        val retryIndexes = retryEntries.map { it.sourceIndex }.toSet()
        val kept = report.results.filter { it.entry.sourceIndex !in retryIndexes }
        matchEntries(report.source, report.name, retryEntries, kept, report.destination)
    }

    private fun matchEntries(
        source: BridgeImportSource,
        name: String,
        entries: List<PlaylistImportEntry>,
        kept: List<BridgeTrackResult>,
        destination: BridgeImportDestination,
    ) {
        job?.cancel()
        val gen = ++generation
        _state.value = BridgeImportState.Matching(source, name, 0, entries.size, destination)
        job = scope.launch {
            try {
                val fresh = PlaylistTrackMatcher.matchEntries(entries) { done, total ->
                    if (gen == generation) {
                        _state.value = BridgeImportState.Matching(source, name, done, total, destination)
                    }
                }
                if (gen == generation) {
                    val merged = dedupFirstWins(
                        (kept + fresh).sortedBy { it.entry.sourceIndex },
                    )
                    _state.value = BridgeImportState.Report(source, name, merged, destination)
                }
            } catch (cancelled: CancellationException) {
                if (gen == generation) _state.value = BridgeImportState.Cancelled
            } catch (exception: Exception) {
                if (gen == generation) {
                    _state.value = BridgeImportState.Failed(
                        exception.message ?: "Matching failed.",
                    )
                }
            }
        }
    }

    /**
     * First occurrence wins, applied when the report is formed so report,
     * button, saved playlist, and manifest numbers always agree.
     */
    private fun dedupFirstWins(results: List<BridgeTrackResult>): List<BridgeTrackResult> {
        val seen = mutableSetOf<String>()
        return results.map { result ->
            val song = result.song
            if (result.status.isMatched && song != null && !seen.add(song.id)) {
                result.copy(song = null, status = BridgeMatchStatus.SKIPPED_DUPLICATE)
            } else {
                result
            }
        }
    }

    fun save(context: Context, database: MusicDatabase) {
        val report = _state.value as? BridgeImportState.Report ?: return
        job?.cancel()
        val gen = ++generation
        _state.value = BridgeImportState.Saving(
            report.source, report.name, report.results, report.destination,
        )
        job = scope.launch {
            try {
                val finalResults = report.results
                val importedSongs = finalResults
                    .filter { it.status.isMatched }
                    .mapNotNull { it.song }
                    .map { it.toMediaMetadata() }
                val liked = report.destination == BridgeImportDestination.LIKED_SONGS
                val entity = if (liked) {
                    null
                } else {
                    PlaylistEntity(
                        name = report.name.ifBlank { report.source.sourceName },
                        thumbnailUrl = report.source.artworkUrl,
                        bookmarkedAt = LocalDateTime.now(),
                        isEditable = true,
                    )
                }
                val playlistId = entity?.id ?: PlaylistEntity.LIKED_PLAYLIST_ID
                val importedName = entity?.name ?: "Liked Songs"
                val newlyLikedIds = mutableListOf<String>()
                withContext(Dispatchers.IO) {
                    database.withTransaction {
                        if (entity != null) {
                            insert(entity)
                            importedSongs.forEach(::insert)
                            // The new playlist is filled in the same
                            // transaction, in source order; the old file
                            // import created the playlist and dropped the
                            // songs because its callback was never wired.
                            addSongsToPlaylist(
                                Playlist(
                                    playlist = entity,
                                    songCount = 0,
                                    songThumbnails = emptyList(),
                                ),
                                importedSongs.map { it.id to it.setVideoId },
                            )
                        } else {
                            // Idempotent "make sure it is liked": insert is
                            // IGNORE-on-conflict, and only a song that is
                            // not liked yet is flipped to liked. A song the
                            // user already liked stays liked (the old flow
                            // toggled it off).
                            // Stagger likedDate by source position so
                            // Liked Songs date order keeps source order.
                            val baseTime = LocalDateTime.now()
                                .minusSeconds(importedSongs.size.toLong())
                            importedSongs.forEachIndexed { index, metadata ->
                                insert(metadata)
                                val existing: SongEntity? =
                                    getSongByIdBlocking(metadata.id)?.song
                                if (existing != null && !existing.liked) {
                                    val likedAt = baseTime.plusSeconds(index.toLong())
                                    update(
                                        existing.copy(
                                            liked = true,
                                            likedDate = likedAt,
                                            inLibrary = existing.inLibrary ?: likedAt,
                                        ),
                                    )
                                    newlyLikedIds += metadata.id
                                }
                            }
                        }
                    }
                }
                // Mirror toggleLike()'s remote sync, only for songs this
                // import actually flipped; failures stay local-only.
                newlyLikedIds.forEach { videoId ->
                    // Engine scope, not the save job: closing the dialog
                    // (reset) must not cancel the remote like.
                    scope.launch(Dispatchers.IO) { YouTube.likeVideo(videoId, true) }
                }
                // One manifest folder per import: a new playlist uses its
                // own id, Liked Songs gets a unique folder per import
                // (the manifest itself still records playlistId LP_LIKED).
                val manifestFolderId = if (liked) {
                    PlaylistEntity.LIKED_PLAYLIST_ID + "-" + java.util.UUID.randomUUID()
                } else {
                    playlistId
                }
                val manifestWritten = try {
                    BridgeManifestStore.write(
                        context.applicationContext,
                        buildManifest(playlistId, report.source, importedName, finalResults),
                        folderId = manifestFolderId,
                    )
                    true
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (exception: Exception) {
                    false
                }
                if (gen == generation) {
                    _state.value = BridgeImportState.Done(
                        // For Liked Songs this is the manifest folder id,
                        // used only for playlist.json export; the open-
                        // playlist action is hidden for that destination.
                        playlistId = manifestFolderId,
                        source = report.source,
                        name = importedName,
                        results = finalResults,
                        manifestWritten = manifestWritten,
                        destination = report.destination,
                        newlyLikedCount = newlyLikedIds.size,
                    )
                }
            } catch (cancelled: CancellationException) {
                if (gen == generation) _state.value = BridgeImportState.Cancelled
            } catch (exception: Exception) {
                if (gen == generation) {
                    _state.value = BridgeImportState.Failed(
                        exception.message ?: "Could not save this playlist.",
                    )
                }
            }
        }
    }

    fun cancel() {
        generation++
        job?.cancel()
        if (_state.value is BridgeImportState.Fetching || _state.value is BridgeImportState.Matching) {
            _state.value = BridgeImportState.Cancelled
        }
    }

    fun reset() {
        generation++
        job?.cancel()
        _state.value = BridgeImportState.Idle
    }

    fun close() {
        generation++
        job?.cancel()
    }

    private fun buildManifest(
        playlistId: String,
        source: BridgeImportSource,
        importedName: String,
        results: List<BridgeTrackResult>,
    ): BridgePlaylistManifest {
        val now = OffsetDateTime.now(ZoneId.systemDefault())
            .format(DateTimeFormatter.ISO_OFFSET_DATE_TIME)
        return BridgePlaylistManifest(
            playlistId = playlistId,
            sourceApp = source.sourceApp,
            sourceUrl = source.sourceUrl,
            sourcePlaylistId = source.sourcePlaylistId,
            sourceName = source.sourceName,
            importedName = importedName,
            artworkUrl = source.artworkUrl,
            importedAt = now,
            updatedAt = now,
            totalSourceTracks = source.totalTracks,
            truncated = source.truncated,
            importedCount = results.count { it.status.isMatched },
            failedCount = results.count { !it.status.isMatched },
            tracks = results.map { result ->
                BridgeManifestTrack(
                    index = result.entry.sourceIndex,
                    sourceTitle = result.entry.title,
                    sourceArtist = result.entry.artist,
                    sourceAlbum = result.entry.album.takeIf(String::isNotBlank),
                    sourceDurationSeconds = result.entry.durationSeconds,
                    sourceTrackId = result.entry.sourceId,
                    isrc = result.entry.isrc,
                    status = result.status.manifestValue,
                    matchMethod = result.method.manifestValue,
                    score = result.score,
                    videoId = result.song?.id,
                    matchedTitle = result.song?.title,
                    matchedArtist = result.song?.artists?.joinToString { it.name },
                    pagaskaUrl = result.song?.let { "https://music.pagaska.my.id/song/${it.id}" },
                )
            },
        )
    }
}

/** External tracks in the unified source model, source order preserved. */
fun ExternalPlaylist.entries(): List<PlaylistImportEntry> =
    tracks.mapIndexed { index, track ->
        PlaylistImportEntry(
            sourceIndex = index,
            title = track.title,
            artist = track.artist,
            album = track.album.orEmpty(),
            durationSeconds = track.durationMs?.div(1000),
            sourceId = track.sourceTrackId,
            isrc = track.isrc,
        )
    }

/** Fetched Spotify/Apple playlist in the unified source model. */
fun ExternalPlaylist.toBridgeSource(): BridgeImportSource = BridgeImportSource(
    sourceApp = when (source) {
        ExternalPlaylistSource.SPOTIFY -> "spotify"
        ExternalPlaylistSource.APPLE_MUSIC -> "apple_music"
    },
    sourceName = title,
    entries = entries(),
    sourceUrl = sourceUrl,
    sourcePlaylistId = sourcePlaylistId,
    artworkUrl = artworkUrl,
    totalTracks = totalTracks,
    truncated = truncated,
)
