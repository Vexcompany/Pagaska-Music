/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.lyrics

import android.content.Context
import android.util.LruCache
import com.metrolist.music.constants.LyricsProviderOrderKey
import com.metrolist.music.db.entities.LyricsEntity.Companion.LYRICS_NOT_FOUND
import com.metrolist.music.models.MediaMetadata
import com.metrolist.music.utils.NetworkConnectivityObserver
import com.metrolist.music.utils.dataStore
import com.metrolist.music.utils.reportException
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber
import java.io.IOException
import javax.inject.Inject

private const val MAX_LYRICS_FETCH_MS = 12000L
private const val PER_PROVIDER_TIMEOUT_MS = 3000L
private const val PROVIDER_NONE = ""

class LyricsHelper
@Inject
constructor(
    @ApplicationContext private val context: Context,
    private val networkConnectivity: NetworkConnectivityObserver,
) {
    val preferred =
        context.dataStore.data
            .map { preferences ->
                resolveLyricsProviders(preferences)
            }.distinctUntilChanged()

    private val cache = LruCache<String, List<LyricsResult>>(MAX_CACHE_SIZE)
    private var currentLyricsJob: Job? = null

    suspend fun getLyrics(mediaMetadata: MediaMetadata): LyricsWithProvider {
        currentLyricsJob?.cancel()

        val cached = cache.get(cacheKey(mediaMetadata.title, mediaMetadata.artists.joinToString { it.name }, mediaMetadata.album?.title, mediaMetadata.duration))?.firstOrNull()
        if (cached != null) {
            return LyricsWithProvider(cached.lyrics, cached.providerName)
        }

        val orderedProviders = context.dataStore.data
            .map { preferences -> resolveLyricsProviders(preferences) }
            .first()

        val isNetworkAvailable = try {
            networkConnectivity.isCurrentlyConnected()
        } catch (e: Exception) {
            true
        }

        if (!isNetworkAvailable) {
            // Offline is transient: callers must not persist this as a
            // permanent LYRICS_NOT_FOUND row.
            return LyricsWithProvider(LYRICS_NOT_FOUND, PROVIDER_NONE, isTransientFailure = true)
        }

        val result = withTimeoutOrNull(MAX_LYRICS_FETCH_MS) {
            val cleanedTitle = LyricsUtils.cleanTitleForSearch(mediaMetadata.title)
            val artistNames = mediaMetadata.artists.joinToString { it.name }
            val enabledProviders = orderedProviders.filter { it.isEnabled(context) }

            Timber.tag("LyricsHelper").d("Starting bounded provider fetch for: $cleanedTitle by $artistNames")
            Timber.tag("LyricsHelper").d("Enabled providers in order: ${enabledProviders.joinToString { it.name }}")

            val firstAttempt = fetchFromProviders(
                enabledProviders = enabledProviders,
                mediaId = mediaMetadata.id,
                title = cleanedTitle,
                artist = artistNames,
                duration = mediaMetadata.duration,
                album = mediaMetadata.album?.title,
            )
            if (firstAttempt.lyrics != LYRICS_NOT_FOUND || firstAttempt.isTransientFailure) {
                return@withTimeoutOrNull firstAttempt
            }

            // Genuine total miss. Re-uploaded songs are often titled
            // "Artist - Title" with the uploader channel read as the artist
            // (e.g. title "HIVI! - Pelangi", artist "GuanPetteson"), so every
            // provider was asked for the wrong artist. Retry exactly once
            // with the split title/artist, inside the same overall time cap.
            // Songs that already find lyrics never reach this branch, and a
            // transient failure (offline/timeout/network) does not retry:
            // splitting cannot fix a network problem and would only burn
            // the remaining budget. The retry goes through the exact same
            // provider path — same providers, same duration, same provider
            // side title/artist matching — so a split result is verified
            // exactly like a normal result; nothing is accepted more loosely.
            val split = splitArtistTitle(cleanedTitle, mediaMetadata.artists.map { it.name })
                ?: return@withTimeoutOrNull firstAttempt
            Timber.tag("LyricsHelper").d("Retrying with split title: ${split.second} by ${split.first}")
            val splitAttempt = fetchFromProviders(
                enabledProviders = enabledProviders,
                mediaId = mediaMetadata.id,
                title = split.second,
                artist = split.first,
                duration = mediaMetadata.duration,
                album = mediaMetadata.album?.title,
            )
            // A transient split failure must not downgrade the genuine miss
            // of the first attempt into a transient result (or vice versa):
            // only a found lyric replaces the first attempt's verdict.
            if (splitAttempt.lyrics != LYRICS_NOT_FOUND) splitAttempt else firstAttempt
        }

        // The overall cap expiring is also transient, not proof that the
        // song has no lyrics.
        return result ?: LyricsWithProvider(
            LYRICS_NOT_FOUND,
            PROVIDER_NONE,
            isTransientFailure = true,
        )
    }

    /**
     * One bounded round over [enabledProviders] for a single title/artist
     * pair. Providers run concurrently, each capped at
     * [PER_PROVIDER_TIMEOUT_MS]; the first success in configured priority
     * order wins. A total miss is marked transient only when every provider
     * timed out/threw or failed with a network-shaped exception (or no
     * provider is enabled) — an ordinary "no lyrics" answer is a genuine
     * miss. Extracted unchanged from getLyrics so the split-title retry
     * reuses identical verification.
     */
    private suspend fun fetchFromProviders(
        enabledProviders: List<LyricsProvider>,
        mediaId: String,
        title: String,
        artist: String,
        duration: Int,
        album: String?,
    ): LyricsWithProvider {
        val providerResults = coroutineScope {
            enabledProviders.map { provider ->
                async {
                    Timber.tag("LyricsHelper").d("Starting provider: ${provider.name}")
                    val result = try {
                        withTimeoutOrNull(PER_PROVIDER_TIMEOUT_MS) {
                            provider.getLyrics(
                                context,
                                mediaId,
                                title,
                                artist,
                                duration,
                                album,
                            )
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Timber.tag("LyricsHelper").w("${provider.name} threw: ${e.message}")
                        null
                    }
                    provider to result
                }
            }.awaitAll()
        }

        // Preserve configured provider priority even though requests run concurrently.
        for ((provider, providerResult) in providerResults) {
            if (providerResult != null && providerResult.isSuccess) {
                Timber.tag("LyricsHelper").i("Got lyrics from ${provider.name}")
                val filtered = LyricsUtils.filterLyricsCreditLines(providerResult.getOrNull()!!)
                return LyricsWithProvider(filtered, provider.name)
            } else {
                val errorMsg = providerResult?.exceptionOrNull()?.message ?: "timeout or exception"
                Timber.tag("LyricsHelper").w("${provider.name} failed: $errorMsg")
            }
        }

        // A provider that answered with an ordinary failure (for
        // example "no lyrics available") is evidence of a genuine
        // miss. If every enabled provider only timed out/threw, or
        // failed with a network-shaped exception, the miss may be
        // transient and must not poison the database permanently.
        val isTransientFailure =
            enabledProviders.isEmpty() ||
                providerResults.all { (_, providerResult) ->
                    providerResult == null ||
                        providerResult.exceptionOrNull()?.let(::isTransientLyricsFailure) == true
                }
        Timber.tag("LyricsHelper").w("No lyrics found after checking all providers")
        return LyricsWithProvider(
            LYRICS_NOT_FOUND,
            PROVIDER_NONE,
            isTransientFailure = isTransientFailure,
        )
    }

    /**
     * Splits a cleaned title of the form "Artist - Title" into
     * (artist, title) for the one-time retry after a genuine total miss,
     * or returns null when splitting would not be a meaningful new search:
     *
     * - the separator must be " - " / " – " / " — " (spaces on both sides,
     *   so hyphenated words never split), split on the FIRST separator so
     *   a trailing " - Live" stays part of the title candidate;
     * - both sides must be non-blank and the title side at least 2 chars;
     * - the artist side must differ (case-insensitive) from every artist
     *   already searched — if metadata already says the right artist, the
     *   split search would just repeat the failed one;
     * - a title side that is only a version descriptor ("Live", "Remix",
     *   "Remastered", …) means the dash separates title from version, not
     *   artist from title, so it is not split.
     */
    private fun splitArtistTitle(
        cleanedTitle: String,
        knownArtists: List<String>,
    ): Pair<String, String>? {
        val separator = listOf(" - ", " \u2013 ", " \u2014 ")
            .map { cleanedTitle.indexOf(it) to it }
            .filter { it.first >= 0 }
            .minByOrNull { it.first }
            ?: return null
        val artist = cleanedTitle.substring(0, separator.first).trim()
        val title = LyricsUtils.cleanTitleForSearch(
            cleanedTitle.substring(separator.first + separator.second.length),
        )
        if (artist.isEmpty() || title.length < 2) return null
        if (knownArtists.any { it.trim().equals(artist, ignoreCase = true) }) return null
        val descriptor = title.lowercase()
        if (VERSION_DESCRIPTORS.any { descriptor == it || descriptor.startsWith("$it ") }) return null
        return artist to title
    }

    suspend fun getAllLyrics(
        mediaId: String,
        songTitle: String,
        songArtists: String,
        duration: Int,
        album: String? = null,
        callback: (LyricsResult) -> Unit,
    ) {
        currentLyricsJob?.cancel()

        val cacheKey = cacheKey(songTitle, songArtists, album, duration)
        cache.get(cacheKey)?.let { results ->
            results.forEach { callback(it) }
            return
        }

        val isNetworkAvailable = try {
            networkConnectivity.isCurrentlyConnected()
        } catch (e: Exception) {
            true
        }

        if (!isNetworkAvailable) return

        val allResult = mutableListOf<LyricsResult>()
        currentLyricsJob = CoroutineScope(SupervisorJob()).launch {
            val cleanedTitle = LyricsUtils.cleanTitleForSearch(songTitle)
            val allProviders = context.dataStore.data
                .map { preferences -> resolveLyricsProviders(preferences) }
                .first()
            val enabledProviders = allProviders.filter { it.isEnabled(context) }

            val otherProviders = enabledProviders.filter { it.name != "LyricsPlus" }
            val lyricsPlusProvider = enabledProviders.find { it.name == "LyricsPlus" }

            val callbackMutex = Any()

            val otherJobs = otherProviders.map { provider ->
                launch {
                    try {
                        provider.getAllLyrics(context, mediaId, cleanedTitle, songArtists, duration, album) { lyrics ->
                            val filteredLyrics = LyricsUtils.filterLyricsCreditLines(lyrics)
                            val result = LyricsResult(provider.name, filteredLyrics)
                            synchronized(callbackMutex) {
                                allResult += result
                                callback(result)
                            }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        reportException(e)
                    }
                }
            }
            otherJobs.forEach { it.join() }

            val otherLyricsCount = allResult.count { it.providerName != "LyricsPlus" }
            if (lyricsPlusProvider != null && otherLyricsCount <= 2) {
                launch {
                    try {
                        lyricsPlusProvider.getAllLyrics(context, mediaId, cleanedTitle, songArtists, duration, album) { lyrics ->
                            val filteredLyrics = LyricsUtils.filterLyricsCreditLines(lyrics)
                            val result = LyricsResult(lyricsPlusProvider.name, filteredLyrics)
                            synchronized(callbackMutex) {
                                allResult += result
                                callback(result)
                            }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        reportException(e)
                    }
                }.join()
            }

            cache.put(cacheKey, allResult)
        }

        currentLyricsJob?.join()
    }

    private fun cacheKey(title: String, artist: String, album: String?, duration: Int): String =
        listOf(LyricsUtils.cleanTitleForSearch(title), artist, album.orEmpty(), duration.toString())
            .joinToString("|") { it.trim().lowercase().replace(Regex("\\s+"), " ") }

    private fun resolveLyricsProviders(preferences: androidx.datastore.preferences.core.Preferences): List<LyricsProvider> {
        val providerOrder = preferences[LyricsProviderOrderKey].orEmpty()
        if (providerOrder.isNotBlank()) {
            return LyricsProviderRegistry.getOrderedProviders(providerOrder)
        }

        return LyricsProviderRegistry.getDefaultProviderOrder()
            .mapNotNull { LyricsProviderRegistry.getProviderByName(it) }
    }

    companion object {
        private const val MAX_CACHE_SIZE = 3

        /** Right-hand sides of "Title - …" that describe a version, not a song title. */
        private val VERSION_DESCRIPTORS = listOf(
            "live", "remix", "remaster", "remastered", "acoustic", "instrumental",
            "karaoke", "sped up", "slowed", "version", "edit", "mix", "cover",
            "official", "audio", "video", "lyrics", "lyric", "mv",
        )
    }
}

data class LyricsResult(
    val providerName: String,
    val lyrics: String,
)

data class LyricsWithProvider(
    val lyrics: String,
    val provider: String,
    /**
     * True when [lyrics] is LYRICS_NOT_FOUND only because the fetch could
     * not be completed (offline, timeout, or network-shaped provider
     * failures). Callers must not upsert transient failures: doing so
     * would make a temporary problem look like a permanent "no lyrics"
     * result and block every later automatic fetch.
     */
    val isTransientFailure: Boolean = false,
)

private fun isTransientLyricsFailure(error: Throwable): Boolean {
    var cause: Throwable? = error
    while (cause != null) {
        if (cause is IOException) return true
        val name = cause.javaClass.name
        if (
            name.contains("Timeout", ignoreCase = true) ||
            name.contains("ConnectException", ignoreCase = true) ||
            name.contains("UnknownHost", ignoreCase = true)
        ) {
            return true
        }
        cause = cause.cause
    }
    return false
}
