package com.metrolist.music.utils

import android.content.Context
import android.webkit.JavascriptInterface
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import com.metrolist.innertube.YouTube
import com.metrolist.paxsenix.Paxsenix
import com.metrolist.innertube.models.SongItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.HttpStatusException
import org.jsoup.Jsoup
import java.net.URI
import java.text.Normalizer
import kotlin.coroutines.resume

private const val MAX_IMPORT_PAGES = 10
private const val MAX_IMPORT_ENTRIES = 500
private const val IMPORT_TIMEOUT_MS = 60_000L // Keep provider fetches bounded.

enum class ExternalPlaylistSource { SPOTIFY, APPLE_MUSIC }

data class ExternalPlaylistTrack(
    val title: String,
    val artist: String,
    val album: String? = null,
    val durationMs: Long? = null,
    val isrc: String? = null,
    val sourceTrackId: String? = null,
)

data class ExternalPlaylist(
    val source: ExternalPlaylistSource,
    val title: String,
    val artworkUrl: String?,
    val tracks: List<ExternalPlaylistTrack>,
    // Pagaska Bridge provenance: canonical source link/id plus the honest
    // session-cap accounting (total known from the source, truncated when
    // this session stopped at the cap instead of the end of the playlist).
    val sourceUrl: String? = null,
    val sourcePlaylistId: String? = null,
    val totalTracks: Int? = null,
    val truncated: Boolean = false,
)

internal data class ExternalPlaylistLink(
    val source: ExternalPlaylistSource,
    val id: String,
    val storefront: String = "us",
    val spotifyType: String = "playlist",
)

object PlaylistLinkParser {
    private val spotifyId = Regex("^[A-Za-z0-9]{22}$")
    private val appleId = Regex("^pl\\.[A-Za-z0-9.-]+$")

    internal fun parse(raw: String): ExternalPlaylistLink? {
        val value = raw.trim()
        if (value.startsWith("spotify:")) {
            val parts = value.split(":")
            if (parts.size == 3 && parts[1] in setOf("playlist", "album") && spotifyId.matches(parts[2])) {
                return ExternalPlaylistLink(ExternalPlaylistSource.SPOTIFY, parts[2], spotifyType = parts[1])
            }
        }

        val uri = runCatching { URI(value) }.getOrNull() ?: return null
        if (uri.scheme != "https" || uri.userInfo != null || uri.port !in setOf(-1, 443)) return null
        val host = uri.host?.lowercase() ?: return null
        val segments = uri.path.orEmpty().split('/').filter(String::isNotBlank)

        if (host == "open.spotify.com" || host == "www.open.spotify.com" || host == "play.spotify.com") {
            val typeIndex = segments.indexOfFirst { it == "playlist" || it == "album" }
            if (typeIndex >= 0) {
                val id = segments.getOrNull(typeIndex + 1)?.substringBefore('?') ?: return null
                if (spotifyId.matches(id)) {
                    return ExternalPlaylistLink(ExternalPlaylistSource.SPOTIFY, id, spotifyType = segments[typeIndex])
                }
            }
        }

        if (host == "music.apple.com" || host == "www.music.apple.com") {
            val id = segments.firstOrNull { appleId.matches(it) } ?: return null
            val storefront = segments.firstOrNull()?.takeIf { it.matches(Regex("^[a-z]{2}$")) } ?: "us"
            return ExternalPlaylistLink(ExternalPlaylistSource.APPLE_MUSIC, id, storefront)
        }

        return null
    }

    fun isSpotifyShortLink(raw: String): Boolean =
        runCatching {
            URI(raw.trim()).let { uri ->
                uri.scheme == "https" &&
                    uri.host?.lowercase() == "spotify.link" &&
                    uri.userInfo == null &&
                    uri.port in setOf(-1, 443)
            }
        }.getOrDefault(false)
}

object PlaylistLinkFetcher {
    suspend fun fetch(context: Context, rawUrl: String): ExternalPlaylist = withTimeout(IMPORT_TIMEOUT_MS) {
        val resolvedUrl = if (PlaylistLinkParser.isSpotifyShortLink(rawUrl)) {
            withContext(Dispatchers.IO) { resolveSpotifyShortLink(rawUrl.trim()) }
        } else {
            rawUrl.trim()
        }

        val link = PlaylistLinkParser.parse(resolvedUrl)
            ?: throw IllegalArgumentException("Link tidak dikenali. Gunakan playlist Spotify atau Apple Music publik.")

        when (link.source) {
            ExternalPlaylistSource.SPOTIFY -> fetchSpotify(context, link)
            ExternalPlaylistSource.APPLE_MUSIC -> fetchAppleMusic(context, link)
        }
    }

    private fun resolveSpotifyShortLink(rawUrl: String): String {
        var current = runCatching { URI(rawUrl) }.getOrNull()
            ?: throw IllegalArgumentException("Tautan Spotify tidak valid.")
        repeat(5) {
            if (!isTrustedSpotifyRedirectUrl(current)) {
                throw IllegalArgumentException("Pengalihan tautan Spotify tidak aman.")
            }
            val response = Jsoup.connect(current.toString())
                .userAgent(USER_AGENT)
                .timeout(10_000)
                .followRedirects(false)
                .ignoreHttpErrors(true)
                .execute()
            val status = response.statusCode()
            if (status in 300..399) {
                val location = response.header("location")
                    ?: throw IllegalStateException("Spotify tidak memberikan alamat pengalihan.")
                current = runCatching { current.resolve(location) }.getOrNull()
                    ?: throw IllegalArgumentException("Alamat pengalihan Spotify tidak valid.")
            } else {
                if (status !in 200..299) {
                    throw IllegalStateException("Spotify gagal membuka tautan (HTTP $status).")
                }
                return current.toString()
            }
        }
        throw IllegalStateException("Terlalu banyak pengalihan tautan Spotify.")
    }

    private suspend fun fetchSpotify(context: Context, link: ExternalPlaylistLink): ExternalPlaylist {
        val payload = readSpotifyEmbed(context, link)
        val json = JSONObject(payload)
        val tracksJson = json.optJSONArray("tracks") ?: JSONArray()
        val tracks = buildList {
            for (index in 0 until minOf(tracksJson.length(), MAX_IMPORT_ENTRIES)) {
                val item = tracksJson.optJSONObject(index) ?: continue
                val title = item.optString("title").trim()
                val artist = item.optString("artist").trim()
                if (title.isNotBlank() && artist.isNotBlank()) {
                    add(
                        ExternalPlaylistTrack(
                            title = title,
                            artist = artist,
                            album = item.optString("album").takeIf(String::isNotBlank),
                            durationMs = item.optLong("durationMs").takeIf { it > 0 },
                            sourceTrackId = item.optString("trackId").takeIf(String::isNotBlank)
                                ?.let { "spotify:track:$it" },
                        ),
                    )
                }
            }
        }
        require(tracks.isNotEmpty()) { "Spotify tidak mengembalikan daftar lagu. Pastikan playlist bersifat publik." }
        val totalTracks = json.optInt("totalTracks").takeIf { it > 0 }
        return ExternalPlaylist(
            source = ExternalPlaylistSource.SPOTIFY,
            title = json.optString("title").ifBlank { "Spotify Playlist" },
            artworkUrl = json.optString("artwork").takeIf(String::isNotBlank),
            tracks = tracks,
            sourceUrl = "https://open.spotify.com/" + link.spotifyType + "/" + link.id,
            sourcePlaylistId = link.id,
            totalTracks = totalTracks,
            // Hitting the session cap is reported, never silent; an exactly
            // cap-sized playlist may be flagged truncated until continued.
            truncated = totalTracks?.let { it > tracks.size } ?: (tracks.size >= MAX_IMPORT_ENTRIES),
        )
    }

    private suspend fun readSpotifyEmbed(context: Context, link: ExternalPlaylistLink): String =
        withContext(Dispatchers.Main.immediate) {
            var webView: WebView? = null
            try {
                withTimeout(IMPORT_TIMEOUT_MS) {
                    suspendCancellableCoroutine { continuation ->
                        val view = WebView(context)
                        webView = view
                        view.settings.javaScriptEnabled = true
                        view.settings.domStorageEnabled = false
                        view.settings.loadsImagesAutomatically = false
                        view.webViewClient = object : WebViewClient() {
                            override fun shouldOverrideUrlLoading(
                                view: WebView,
                                request: WebResourceRequest,
                            ): Boolean {
                                // Embed scrape stays on Spotify; anything else
                                // is blocked instead of followed.
                                val uri = request.url
                                return !(uri.scheme == "https" && uri.host == "open.spotify.com")
                            }

                            override fun onPageFinished(view: WebView, url: String) {
                                if (url.startsWith("https://open.spotify.com/")) {
                                    view.evaluateJavascript(SPOTIFY_SCRAPE_SCRIPT, null)
                                }
                            }

                            override fun onReceivedError(
                                view: WebView,
                                request: WebResourceRequest,
                                error: WebResourceError,
                            ) {
                                if (request.isForMainFrame && continuation.isActive) {
                                    continuation.resume(
                                        "{\"error\":" +
                                            JSONObject.quote("Spotify embed failed to load.") + "}",
                                    )
                                }
                            }
                        }
                        val bridge = object {
                            @JavascriptInterface
                            fun onComplete(value: String) {
                                if (continuation.isActive) continuation.resume(value)
                            }

                            @JavascriptInterface
                            fun onFailure(message: String) {
                                if (continuation.isActive) continuation.resume("""{"error":""" + JSONObject.quote(message) + "}")
                            }
                        }
                        view.addJavascriptInterface(bridge, "PagaskaSpotifyEmbed")
                        continuation.invokeOnCancellation {
                            view.post { view.stopLoading() }
                        }
                        view.loadUrl("https://open.spotify.com/embed/" + link.spotifyType + "/" + link.id)
                    }
                }
            } finally {
                webView?.let { view ->
                    view.stopLoading()
                    view.removeJavascriptInterface("PagaskaSpotifyEmbed")
                    view.destroy()
                }
            }
        }.let { payload ->
            val json = JSONObject(payload)
            if (json.has("error")) throw IllegalStateException(json.optString("error"))
            json.toString()
        }

    private suspend fun fetchAppleMusic(context: Context, link: ExternalPlaylistLink): ExternalPlaylist = withContext(Dispatchers.IO) {
        var token = Paxsenix.getAppleMusicDeveloperToken(context)

        suspend fun requestJson(url: String): JSONObject {
            fun request(bearer: String): JSONObject =
                JSONObject(
                    Jsoup.connect(url)
                        .ignoreContentType(true)
                        .userAgent(USER_AGENT)
                        .header("Authorization", "Bearer " + bearer)
                        .header("Origin", "https://music.apple.com")
                        .header("Referer", "https://music.apple.com/")
                        .followRedirects(false)
                        .timeout(20_000)
                        .execute()
                        .body(),
                )

            return try {
                request(token)
            } catch (exception: HttpStatusException) {
                when (exception.statusCode) {
                    401 -> {
                        token = Paxsenix.getAppleMusicDeveloperToken(context, forceRefresh = true)
                        try {
                            request(token)
                        } catch (retry: HttpStatusException) {
                            if (retry.statusCode == 401) {
                                throw IllegalStateException(
                                    "Apple Music access changed; this playlist cannot be fetched right now.",
                                )
                            }
                            throw retry
                        }
                    }
                    403, 404 -> throw IllegalStateException(
                        "This Apple Music playlist is private or not available in this region.",
                    )
                    429 -> throw IllegalStateException(
                        "Apple Music is rate limiting requests; try again in a moment.",
                    )
                    else -> throw exception
                }
            }
        }

        val base = "https://amp-api.music.apple.com/v1/catalog/" + link.storefront
        val metadata = requestJson(base + "/playlists/" + link.id)
            .optJSONArray("data")?.optJSONObject(0)?.optJSONObject("attributes") ?: JSONObject()
        val title = metadata.optString("name").ifBlank { "Apple Music Playlist" }
        val totalTracks = metadata.optInt("trackCount").takeIf { it > 0 }
        val artwork = metadata.optJSONObject("artwork")?.optString("url")
            ?.replace("{w}", "600")?.replace("{h}", "600")

        var nextUrl: String? = base + "/playlists/" + link.id + "/tracks?limit=100"
        val tracks = mutableListOf<ExternalPlaylistTrack>()
        var pageCount = 0
        while (nextUrl != null && pageCount < MAX_IMPORT_PAGES && tracks.size < MAX_IMPORT_ENTRIES) {
            val response = requestJson(nextUrl)
            val data = response.optJSONArray("data") ?: JSONArray()
            for (index in 0 until data.length()) {
                if (tracks.size >= MAX_IMPORT_ENTRIES) break
                val item = data.optJSONObject(index) ?: continue
                val attributes = item.optJSONObject("attributes") ?: continue
                val trackTitle = attributes.optString("name").trim()
                val artist = attributes.optString("artistName").trim()
                if (trackTitle.isNotBlank() && artist.isNotBlank()) {
                    tracks += ExternalPlaylistTrack(
                        title = trackTitle,
                        artist = artist,
                        album = attributes.optString("albumName").takeIf(String::isNotBlank),
                        durationMs = attributes.optLong("durationInMillis").takeIf { it > 0 },
                        isrc = attributes.optString("isrc").takeIf(String::isNotBlank),
                        sourceTrackId = item.optString("id").takeIf(String::isNotBlank),
                    )
                }
            }
            val next = response.optString("next").takeIf(String::isNotBlank)
            nextUrl = next?.let {
                resolveAppleMusicNextUrl(nextUrl!!, it, link.storefront, link.id)
                    ?: throw IllegalStateException("Apple Music returned an invalid pagination URL.")
            }
            pageCount++
        }

        require(tracks.isNotEmpty()) { "Playlist Apple Music kosong atau tidak dapat diakses secara publik." }
        ExternalPlaylist(
            source = ExternalPlaylistSource.APPLE_MUSIC,
            title = title,
            artworkUrl = artwork,
            tracks = tracks,
            sourceUrl = "https://music.apple.com/" + link.storefront + "/playlist/" + link.id,
            sourcePlaylistId = link.id,
            totalTracks = totalTracks,
            truncated = (totalTracks ?: 0) > tracks.size || nextUrl != null,
        )
    }

    private const val USER_AGENT =
        "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Mobile Safari/537.36"

    private val SPOTIFY_SCRAPE_SCRIPT = """
        (async function () {
          try {
            const wait = ms => new Promise(resolve => setTimeout(resolve, ms));
            const found = new Map();
            let scroller = null;
            const firstRow = document.querySelector('[data-testid="tracklist-row"]');
            for (let node = firstRow; node; node = node.parentElement) {
              const style = getComputedStyle(node);
              if ((style.overflowY === 'auto' || style.overflowY === 'scroll') &&
                  node.scrollHeight > node.clientHeight + 80) { scroller = node; break; }
            }
            scroller = scroller || document.scrollingElement || document.documentElement;
            let stable = 0;
            for (let page = 0; page < 10 && found.size < 500; page++) {
              const rows = [...document.querySelectorAll('[data-testid="tracklist-row"]')];
              const rowHeight = rows[0]?.getBoundingClientRect().height || 56;
              const base = Math.round(scroller.scrollTop / rowHeight);
              rows.forEach((row, index) => {
                const cells = [...row.querySelectorAll('[role="gridcell"]')];
                const titleLink = row.querySelector('a[data-testid="internal-track-link"]');
                const trackId = (titleLink?.getAttribute('href') || '').match(/\/track\/([A-Za-z0-9]{22})/)?.[1] || '';
                const title = (titleLink?.innerText || cells[0]?.innerText || '').trim();
                const artist = (cells[1]?.innerText || '').trim();
                const album = (cells[2]?.innerText || '').trim();
                const duration = (cells[cells.length - 1]?.innerText || '').trim();
                if (!title || !artist) return;
                const position = Number(row.getAttribute('aria-rowindex')) || base + index;
                const key = String(position);
                const match = duration.match(/^(\d+):(\d{1,2})$/);
                found.set(key, {
                  title, artist, album, trackId,
                  durationMs: match ? (Number(match[1]) * 60 + Number(match[2])) * 1000 : 0
                });
              });
              const before = found.size;
              scroller.scrollTop = Math.min(scroller.scrollTop + Math.max(400, scroller.clientHeight * 0.85), scroller.scrollHeight);
              await wait(350);
              const afterRows = document.querySelectorAll('[data-testid="tracklist-row"]').length;
              if (found.size === before && afterRows === rows.length) stable++; else stable = 0;
              if (stable >= 4 || scroller.scrollTop + scroller.clientHeight >= scroller.scrollHeight - 8) break;
            }
            const title = (document.querySelector('h1')?.innerText || document.querySelector('meta[property="og:title"]')?.content || document.title || 'Spotify Playlist').trim();
            const artwork = document.querySelector('meta[property="og:image"]')?.content || '';
            const tracks = [...found.entries()].sort((a,b) => Number(a[0]) - Number(b[0])).map(entry => entry[1]);
            if (!tracks.length) throw new Error('Spotify embed tidak menampilkan tracklist publik.');
            const totalTracks = Number(document.querySelector('[role="grid"]')?.getAttribute('aria-rowcount')) || 0;
            window.PagaskaSpotifyEmbed.onComplete(JSON.stringify({title, artwork, tracks, totalTracks}));
          } catch (error) {
            window.PagaskaSpotifyEmbed.onFailure(String(error));
          }
        })();
    """.trimIndent()
}

internal fun isTrustedSpotifyRedirectUrl(uri: URI): Boolean =
    uri.scheme == "https" &&
        uri.host?.lowercase() in setOf("spotify.link", "open.spotify.com", "www.open.spotify.com") &&
        uri.userInfo == null &&
        uri.port in setOf(-1, 443)

internal fun resolveAppleMusicNextUrl(
    currentUrl: String,
    next: String,
    storefront: String,
    playlistId: String,
): String? {
    val resolved = runCatching { URI(currentUrl).resolve(next.trim()) }.getOrNull() ?: return null
    val expectedPath = "/v1/catalog/$storefront/playlists/$playlistId/tracks"
    if (resolved.scheme != "https" ||
        resolved.host?.lowercase() != "amp-api.music.apple.com" ||
        resolved.userInfo != null ||
        resolved.port !in setOf(-1, 443) ||
        resolved.path != expectedPath
    ) {
        return null
    }
    return resolved.toASCIIString()
}

/**
 * Fail-closed track matcher v2. Decision order per track: a known videoId
 * wins without search, then ISRC (verified by score), then text search with
 * version penalties, an album tie-breaker, and an ambiguity margin. Search
 * failures are distinguished from "not found" so the report can retry only
 * what actually failed. Threshold stays 0.70.
 */
object PlaylistTrackMatcher {
    private const val ACCEPT_THRESHOLD = 0.70
    private const val AMBIGUITY_MARGIN = 0.03
    private const val TRACK_TIMEOUT_MS = 15_000L
    private val VIDEO_ID = Regex("[A-Za-z0-9_-]{11}")

    suspend fun matchEntries(
        entries: List<PlaylistImportEntry>,
        onProgress: (completed: Int, total: Int) -> Unit = { _, _ -> },
    ): List<BridgeTrackResult> {
        val semaphore = Semaphore(permits = 3)
        val completed = java.util.concurrent.atomic.AtomicInteger(0)
        return coroutineScope {
            entries.map { entry ->
                async {
                    semaphore.withPermit {
                        val result = matchEntry(entry)
                        onProgress(completed.incrementAndGet(), entries.size)
                        result
                    }
                }
            }.awaitAll()
        }.sortedBy { it.entry.sourceIndex }
    }

    private suspend fun matchEntry(entry: PlaylistImportEntry): BridgeTrackResult {
        entry.videoId?.takeIf { VIDEO_ID.matches(it) }?.let { videoId ->
            return BridgeTrackResult(
                entry = entry,
                song = SongItem(
                    id = videoId,
                    // URL-only CSV/M3U rows may carry no title/artist; never
                    // persist a blank title or a blank artist entity.
                    title = entry.title.ifBlank { videoId },
                    artists = if (entry.artist.isBlank()) {
                        emptyList()
                    } else {
                        listOf(
                            com.metrolist.innertube.models.Artist(name = entry.artist, id = null),
                        )
                    },
                    album = null,
                    duration = entry.durationSeconds?.toInt(),
                    thumbnail = "",
                ),
                status = BridgeMatchStatus.MATCHED_LINK,
                method = BridgeMatchMethod.LINK,
                score = 1.0,
            )
        }

        var lastFailure: BridgeMatchStatus? = null
        // ISRC first when the source provides one; the hit still has to pass
        // the same score bar, and a miss falls through to text search.
        entry.isrc?.takeIf(String::isNotBlank)?.let { isrc ->
            when (val outcome = search(entry, isrc)) {
                is SearchOutcome.Found -> {
                    val evaluated = evaluate(entry, outcome.candidates, BridgeMatchMethod.ISRC)
                    if (evaluated.status == BridgeMatchStatus.MATCHED) {
                        return evaluated.copy(status = BridgeMatchStatus.MATCHED_ISRC)
                    }
                }
                is SearchOutcome.Failed -> lastFailure = outcome.status
            }
        }

        if (entry.title.isBlank()) {
            // Nothing searchable (blank-title file row without a link):
            // report it honestly instead of searching the artist alone.
            return BridgeTrackResult(
                entry = entry,
                song = null,
                status = BridgeMatchStatus.NOT_FOUND,
                method = BridgeMatchMethod.SEARCH,
                score = 0.0,
            )
        }
        val query = listOf(entry.title, entry.artist).filter(String::isNotBlank).joinToString(" ")
        return when (val outcome = search(entry, query)) {
            is SearchOutcome.Found -> {
                val evaluated = evaluate(entry, outcome.candidates, BridgeMatchMethod.SEARCH)
                // An ISRC search that died on the network must not be
                // reported as a clean "not found".
                if (evaluated.status == BridgeMatchStatus.NOT_FOUND && lastFailure != null) {
                    evaluated.copy(status = lastFailure)
                } else {
                    evaluated
                }
            }
            is SearchOutcome.Failed -> BridgeTrackResult(
                entry = entry,
                song = null,
                status = outcome.status,
                method = BridgeMatchMethod.SEARCH,
                score = 0.0,
            )
        }
    }

    private sealed interface SearchOutcome {
        data class Found(val candidates: List<SongItem>) : SearchOutcome
        data class Failed(val status: BridgeMatchStatus) : SearchOutcome
    }

    /** One search, retried once with backoff on network / rate-limit errors. */
    private suspend fun search(entry: PlaylistImportEntry, query: String): SearchOutcome {
        var attempt = 0
        while (true) {
            attempt++
            try {
                val result = withTimeout(TRACK_TIMEOUT_MS) { YouTube.searchSummary(query) }
                val page = result.getOrElse { error ->
                    // searchSummary wraps its body in runCatching, which also
                    // captures cancellation: unwrap it so user cancel and the
                    // per-track timeout keep their real meaning.
                    when (error) {
                        is TimeoutCancellationException ->
                            throw SearchException(BridgeMatchStatus.TIMEOUT, error)
                        is CancellationException -> throw error
                        else -> throw SearchException(classifySearchError(error), error)
                    }
                }
                return SearchOutcome.Found(
                    page.summaries.flatMap { it.items }
                        .filterIsInstance<SongItem>()
                        .distinctBy { it.id },
                )
            } catch (timeout: TimeoutCancellationException) {
                if (!currentCoroutineContext().isActive) throw timeout
                return SearchOutcome.Failed(BridgeMatchStatus.TIMEOUT)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: SearchException) {
                if (failure.status == BridgeMatchStatus.TIMEOUT || attempt >= 2) {
                    return SearchOutcome.Failed(failure.status)
                }
                delay(if (failure.status == BridgeMatchStatus.FAILED_RATE_LIMITED) 2_000 else 800)
            } catch (exception: Exception) {
                if (attempt >= 2) {
                    return SearchOutcome.Failed(classifySearchError(exception))
                }
                delay(800)
            }
        }
    }

    private class SearchException(
        val status: BridgeMatchStatus,
        cause: Throwable,
    ) : Exception(cause)

    private fun classifySearchError(error: Throwable): BridgeMatchStatus {
        val text = generateSequence(error) { it.cause }
            .joinToString(" ") { it.message.orEmpty() }
            .lowercase()
        return if ("429" in text || "rate limit" in text || "too many" in text) {
            BridgeMatchStatus.FAILED_RATE_LIMITED
        } else {
            BridgeMatchStatus.FAILED_NETWORK
        }
    }

    /** Pure decision over scored candidates; unit-tested without network. */
    internal fun evaluate(
        entry: PlaylistImportEntry,
        candidates: List<SongItem>,
        method: BridgeMatchMethod,
    ): BridgeTrackResult {
        if (candidates.isEmpty()) {
            return BridgeTrackResult(entry, null, BridgeMatchStatus.NOT_FOUND, method, 0.0)
        }
        val scored = candidates
            .map { song -> song to scoreCandidate(entry, song) }
            .sortedByDescending { it.second }
        val (best, bestScore) = scored.first()
        if (bestScore < ACCEPT_THRESHOLD) {
            return BridgeTrackResult(
                entry, null, BridgeMatchStatus.BELOW_THRESHOLD, method, bestScore,
            )
        }
        val runnerUp = scored.getOrNull(1)
        if (runnerUp != null &&
            runnerUp.first.id != best.id &&
            runnerUp.second >= ACCEPT_THRESHOLD &&
            bestScore - runnerUp.second < AMBIGUITY_MARGIN
        ) {
            return BridgeTrackResult(entry, null, BridgeMatchStatus.AMBIGUOUS, method, bestScore)
        }
        return BridgeTrackResult(entry, best, BridgeMatchStatus.MATCHED, method, bestScore)
    }

    internal fun scoreCandidate(entry: PlaylistImportEntry, song: SongItem): Double {
        // Multi-word version phrases collapse to one token for title
        // similarity, so "Slowed Down" is not punished more than
        // "Karaoke" before the version penalty even applies.
        val titleScore = tokenSimilarity(
            collapseVersionPhrases(entry.title),
            collapseVersionPhrases(song.title),
        )
        val artistScore = artistSimilarity(entry.artist, song)
        val songDuration = song.duration
        val durationScore = if (entry.durationSeconds != null && songDuration != null) {
            val difference = kotlin.math.abs(entry.durationSeconds - songDuration)
            when {
                difference <= 3 -> 0.12
                difference <= 8 -> 0.07
                difference <= 15 -> 0.02
                else -> -0.08
            }
        } else {
            0.0
        }
        val versionPenalty = versionPenalty(entry.title, song.title)
        // A source with no artist (title-only CSV, local-path M3U) can
        // never reach 0.70 on the 0.68 title weight alone; renormalize
        // to the title instead of failing every such track.
        val weighted = if (entry.artist.isBlank()) {
            titleScore
        } else {
            titleScore * 0.68 + artistScore * 0.32
        }
        val base = weighted + durationScore - versionPenalty
        // Album only breaks ties between close candidates; it never lifts a
        // below-threshold candidate over the bar on its own.
        val songAlbum = song.album
        val albumBonus = if (entry.album.isNotBlank() && songAlbum != null) {
            tokenSimilarity(entry.album, songAlbum.name) * 0.05
        } else {
            0.0
        }
        // Cap the base at 1.0 before the album bonus so a perfect match
        // with the right album still outranks a perfect match without it;
        // capping after the bonus would flatten both to 1.0.
        val cappedBase = minOf(base, 1.0)
        val withAlbum = if (cappedBase >= ACCEPT_THRESHOLD) {
            cappedBase + albumBonus
        } else {
            minOf(cappedBase + albumBonus, ACCEPT_THRESHOLD - 0.001)
        }
        return withAlbum.coerceIn(0.0, 1.05)
    }

    private val VERSION_PHRASES = listOf(
        "sped up", "slowed down", "slowed", "nightcore", "karaoke", "live",
        "remix", "acoustic", "cover", "instrumental", "8d", "reverb",
    )

    private fun collapseVersionPhrases(title: String): String {
        var result = " " + normalize(title) + " "
        for (phrase in VERSION_PHRASES.sortedByDescending { it.length }) {
            result = result.replace(" $phrase ", " " + phrase.replace(" ", "") + " ")
        }
        return result.trim()
    }

    private fun versionPenalty(sourceTitle: String, candidateTitle: String): Double {
        val source = " " + normalize(sourceTitle) + " "
        var candidate = " " + normalize(candidateTitle) + " "
        var extra = 0
        // Longest phrases first and consumed once, so "slowed down" is one
        // token, and word boundaries keep "alive"/"discover" unpenalized.
        for (phrase in VERSION_PHRASES.sortedByDescending { it.length }) {
            val needle = " $phrase "
            if (needle in candidate && needle !in source) {
                extra++
                candidate = candidate.replace(needle, " ")
            }
        }
        return minOf(extra * 0.25, 0.4)
    }

    private fun artistSimilarity(sourceArtist: String, song: SongItem): Double {
        val sourceNames = sourceArtist.splitArtists()
        if (sourceNames.isEmpty() || song.artists.isEmpty()) return 0.0
        // Every named source artist should be accounted for; a candidate
        // crediting only one of two collaborators scores lower than both.
        return sourceNames.map { name ->
            song.artists.maxOf { tokenSimilarity(name, it.name) }
        }.average()
    }

    private fun String.splitArtists(): List<String> =
        split(Regex("""\s*(?:,|&|\bx\b|feat\.?|ft\.?)\s*""", RegexOption.IGNORE_CASE))
            .map(String::trim)
            .filter(String::isNotBlank)

    private fun normalize(value: String): String =
        Normalizer.normalize(value.lowercase(), Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "")
            .replace(Regex("[^\\p{L}\\p{N} ]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

    private fun tokenSimilarity(first: String, second: String): Double {
        fun tokens(value: String): Set<String> =
            normalize(
                value.replace(
                    Regex("\\(?\\b(feat|ft)\\.?\\b[^)]*\\)?", RegexOption.IGNORE_CASE),
                    "",
                ),
            ).split(' ')
                .filter { it.length > 1 }
                .toSet()

        val a = tokens(first)
        val b = tokens(second)
        if (a.isEmpty() || b.isEmpty()) return 0.0
        return a.intersect(b).size.toDouble() / a.union(b).size.toDouble()
    }
}
