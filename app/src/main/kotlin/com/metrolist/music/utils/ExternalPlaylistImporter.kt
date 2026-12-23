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

/**
 * Session cap for link imports. It is a matching-session limit, not a
 * playlist limit: anything past it is reported as truncated in preview,
 * report, done state, and the manifest, never silently dropped. File
 * imports (CSV/M3U) have their own higher cap; see BridgeFileImporter.
 */
private const val MAX_IMPORT_ENTRIES = 500
private const val IMPORT_TIMEOUT_MS = 60_000L // Keep provider fetches bounded.

// The whole fetch (short-link resolution plus the embed scrape, which now
// polls for the tracklist to render) gets more room than one provider step.
private const val FETCH_TIMEOUT_MS = 90_000L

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
    suspend fun fetch(context: Context, rawUrl: String): ExternalPlaylist = withTimeout(FETCH_TIMEOUT_MS) {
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
                        // The embed player expects web storage; without it
                        // some embeds never render the tracklist. The
                        // WebView is throwaway and destroyed below.
                        view.settings.domStorageEnabled = true
                        view.settings.loadsImagesAutomatically = false
                        view.settings.userAgentString = USER_AGENT
                        // Exactly one scrape per fetch. onPageFinished can
                        // fire again for redirects / staged embed loads,
                        // and parallel scrapes used to race: a fast failure
                        // resumed the continuation and a slower success was
                        // thrown away. The script itself polls for the
                        // tracklist to render, so one injection is enough.
                        val scrapeInjected = java.util.concurrent.atomic.AtomicBoolean(false)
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
                                if (url.startsWith("https://open.spotify.com/") &&
                                    scrapeInjected.compareAndSet(false, true)
                                ) {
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

    /**
     * Spotify embed scrape. The tracklist renders asynchronously after
     * onPageFinished, so the script first polls for rows (up to ~25s)
     * instead of scraping once and failing on a slow embed. Selectors are
     * layered: the known tracklist rows first, then ARIA rows, then plain
     * track links, so a DOM change degrades instead of breaking outright.
     * Failure messages distinguish "never rendered / blocked" from an
     * empty or private playlist as far as the page lets us tell.
     */
    private val SPOTIFY_SCRAPE_SCRIPT = """
        (async function () {
          let finished = false;
          const complete = payload => {
            if (finished) return;
            finished = true;
            window.PagaskaSpotifyEmbed.onComplete(JSON.stringify(payload));
          };
          const fail = message => {
            if (finished) return;
            finished = true;
            window.PagaskaSpotifyEmbed.onFailure(message);
          };
          try {
            const wait = ms => new Promise(resolve => setTimeout(resolve, ms));
            const parseDuration = text => {
              const match = String(text || '').trim().match(/(?:(\d+):)?(\d{1,2}):(\d{2})/);
              if (!match) return 0;
              return ((Number(match[1] || 0) * 60 + Number(match[2])) * 60 + Number(match[3])) * 1000;
            };
            const trackIdOf = row => {
              const link = row.querySelector('a[href*="/track/"]');
              return (link?.getAttribute('href') || '').match(/\/track\/([A-Za-z0-9]{22})/)?.[1] || '';
            };
            const extractRow = (row, fallbackPosition) => {
              const cells = [...row.querySelectorAll('[role="gridcell"]')];
              const titleLink = row.querySelector('a[data-testid="internal-track-link"]') ||
                row.querySelector('a[href*="/track/"]');
              const title = (titleLink?.innerText || cells[0]?.innerText || '').trim();
              const artistLinks = [...row.querySelectorAll('a[href*="/artist/"]')]
                .map(link => link.innerText.trim()).filter(Boolean);
              const artist = (artistLinks.length ? artistLinks.join(', ') :
                (cells[1]?.innerText || '')).trim();
              const albumLink = row.querySelector('a[href*="/album/"]');
              const album = (albumLink?.innerText || cells[2]?.innerText || '').trim();
              const lastCell = cells.length ? cells[cells.length - 1].innerText : '';
              const durationMs = parseDuration(lastCell) || parseDuration(row.innerText);
              if (!title || !artist) return null;
              const position = Number(row.getAttribute('aria-rowindex')) || fallbackPosition;
              return { position, title, artist, album, trackId: trackIdOf(row), durationMs };
            };
            const collectRows = base => {
              let rows = [...document.querySelectorAll('[data-testid="tracklist-row"]')];
              if (!rows.length) {
                rows = [...document.querySelectorAll('[role="row"][aria-rowindex]')]
                  .filter(row => row.querySelector('a[href*="/track/"]'));
              }
              if (rows.length) {
                return rows.map((row, index) => extractRow(row, base + index)).filter(Boolean);
              }
              // Last resort: bare track links. The row container is the
              // nearest list/row ancestor; artist links inside it (or in
              // its parent) name the artist.
              const seen = new Set();
              const found = [];
              [...document.querySelectorAll('a[href*="/track/"]')].forEach(link => {
                const container = link.closest('[role="row"], li') || link.parentElement;
                if (!container || seen.has(container)) return;
                seen.add(container);
                const item = extractRow(container, base + found.length);
                if (item) found.push(item);
              });
              return found;
            };
            const pageText = () => (document.body?.innerText || '').toLowerCase();
            // Wait for the tracklist to render. A slow embed, a consent
            // wall, or a region block all look like "no rows yet" at
            // onPageFinished; only the deadline tells them apart.
            const renderDeadline = Date.now() + 25000;
            let rendered = collectRows(0);
            while (!rendered.length && Date.now() < renderDeadline) {
              const text = pageText();
              if (text.includes('this playlist is unavailable') ||
                  text.includes('page not found') ||
                  text.includes('couldn\'t find')) {
                fail('Spotify says this playlist is unavailable. Check the link and that the playlist is public.');
                return;
              }
              await wait(400);
              rendered = collectRows(0);
            }
            if (!rendered.length) {
              const text = pageText();
              const blocked = text.includes('log in') || text.includes('sign up') ||
                text.includes('cookie') || text.includes('consent');
              fail(blocked
                ? 'The Spotify embed did not show a public tracklist (it may need sign-in or consent, or be region-blocked). Make sure the playlist is public and try again.'
                : 'The Spotify embed did not finish showing its tracklist in time. Check your connection and try again.');
              return;
            }
            const found = new Map();
            let scroller = null;
            const firstRow = document.querySelector('[data-testid="tracklist-row"]') ||
              document.querySelector('[role="row"][aria-rowindex]');
            for (let node = firstRow; node; node = node.parentElement) {
              const style = getComputedStyle(node);
              if ((style.overflowY === 'auto' || style.overflowY === 'scroll') &&
                  node.scrollHeight > node.clientHeight + 80) { scroller = node; break; }
            }
            scroller = scroller || document.scrollingElement || document.documentElement;
            let stable = 0;
            for (let page = 0; page < 40 && found.size < 500; page++) {
              const rowHeight = firstRow?.getBoundingClientRect().height || 56;
              const base = Math.round(scroller.scrollTop / rowHeight);
              collectRows(base).forEach(item => {
                // Position key keeps duplicate tracks in the playlist;
                // a trackId key would collapse them into one.
                found.set(String(item.position), item);
              });
              const before = found.size;
              scroller.scrollTop = Math.min(
                scroller.scrollTop + Math.max(400, scroller.clientHeight * 0.85),
                scroller.scrollHeight);
              window.scrollTo(0, document.documentElement.scrollHeight);
              await wait(300);
              collectRows(base).forEach(item => {
                found.set(String(item.position), item);
              });
              if (found.size === before) stable++; else stable = 0;
              const atBottom = scroller.scrollTop + scroller.clientHeight >= scroller.scrollHeight - 8;
              if (stable >= 5 || (atBottom && stable >= 2)) break;
            }
            const title = (document.querySelector('h1')?.innerText ||
              document.querySelector('meta[property="og:title"]')?.content ||
              document.title || 'Spotify Playlist').trim();
            const artwork = document.querySelector('meta[property="og:image"]')?.content || '';
            const tracks = [...found.entries()]
              .sort((a, b) => Number(a[0]) - Number(b[0]))
              .map(entry => entry[1])
              .map(({ position, ...track }) => track);
            if (!tracks.length) {
              fail('The Spotify embed showed no tracks. Make sure the playlist is public and not empty.');
              return;
            }
            let totalTracks = Number(document.querySelector('[role="grid"]')?.getAttribute('aria-rowcount')) || 0;
            if (!totalTracks) {
              const countMatch = pageText().match(/(\d[\d,]*)\s+(songs|tracks)\b/);
              if (countMatch) totalTracks = Number(countMatch[1].replace(/,/g, '')) || 0;
            }
            complete({ title, artwork, tracks, totalTracks });
          } catch (error) {
            fail('Reading the Spotify embed failed: ' + String(error));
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
 *
 * Candidates: searchSummary shelves already carry video uploads as
 * SongItem with isVideoSong (there is no separate VideoItem type), but the
 * summary only shows a few per shelf. When the summary yields no confident
 * match, a filtered song search and then a filtered video search add the
 * long tail as fallback candidates; official audio still outranks a video
 * upload of the same recording.
 */
object PlaylistTrackMatcher {
    private const val ACCEPT_THRESHOLD = 0.70

    // Ambiguity margins: a near-perfect winner (1.00 vs a 0.98 re-release)
    // is a clear winner, not an ambiguity; only a near-tie at that level
    // (< 0.01 apart, e.g. identical twins) stays ambiguous. Below the
    // clear-winner bar the wider 0.03 margin still applies. An ISRC hit
    // scoring at least 0.85 is the same recording by identity and is never
    // rejected for ambiguity.
    private const val AMBIGUITY_MARGIN = 0.03
    private const val CLEAR_WINNER_SCORE = 0.95
    private const val CLEAR_WINNER_MARGIN = 0.01
    private const val ISRC_IDENTITY_SCORE = 0.85

    // Ranking-only penalty for video uploads: official audio wins ties,
    // but a lone video candidate is judged on its raw score.
    private const val VIDEO_RANK_PENALTY = 0.06

    private const val TRACK_TIMEOUT_MS = 15_000L
    private val VIDEO_ID = Regex("[A-Za-z0-9_-]{11}")

    // Shared rate-limit cooldown: one 429 pauses every concurrent search
    // instead of three workers hammering a limiting server in parallel.
    @Volatile
    private var rateLimitCooldownUntilMs = 0L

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
            when (val outcome = search(isrc, filter = null)) {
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

        // Summary first (one request, songs + videos shelves). Only when it
        // cannot decide do the filtered searches spend more quota: songs
        // first, then videos as the fallback pool for tracks that exist
        // only as a video upload. An ambiguous summary is final; more
        // candidates cannot un-tie it.
        var candidates = emptyList<SongItem>()
        var evaluated: BridgeTrackResult? = null
        val stages = listOf(null, YouTube.SearchFilter.FILTER_SONG, YouTube.SearchFilter.FILTER_VIDEO)
        for (filter in stages) {
            when (val outcome = search(query, filter)) {
                is SearchOutcome.Found -> {
                    candidates = (candidates + outcome.candidates).distinctBy { it.id }
                    evaluated = evaluate(entry, candidates, BridgeMatchMethod.SEARCH)
                    if (evaluated.status == BridgeMatchStatus.MATCHED ||
                        evaluated.status == BridgeMatchStatus.AMBIGUOUS
                    ) {
                        return evaluated
                    }
                }
                is SearchOutcome.Failed -> lastFailure = outcome.status
            }
        }
        val result = evaluated ?: BridgeTrackResult(
            entry = entry,
            song = null,
            status = lastFailure ?: BridgeMatchStatus.NOT_FOUND,
            method = BridgeMatchMethod.SEARCH,
            score = 0.0,
        )
        // A search stage that died on the network must not be reported as a
        // clean "not found" / "no confident match": the candidate pool was
        // incomplete, so the honest, retryable status wins. A wrong-version
        // verdict stays: it is a decision about what was found.
        return if (lastFailure != null &&
            (result.status == BridgeMatchStatus.NOT_FOUND ||
                result.status == BridgeMatchStatus.BELOW_THRESHOLD)
        ) {
            result.copy(status = lastFailure)
        } else {
            result
        }
    }

    private sealed interface SearchOutcome {
        data class Found(val candidates: List<SongItem>) : SearchOutcome
        data class Failed(val status: BridgeMatchStatus) : SearchOutcome
    }

    /**
     * One search (summary when [filter] is null, filtered otherwise),
     * retried only when the failure can plausibly heal: timeout, network,
     * and rate-limit get exponential backoff with jitter; deterministic
     * failures (HTTP 4xx other than 429, unparsable responses) return at
     * once instead of burning quota on the identical request.
     */
    private suspend fun search(
        query: String,
        filter: YouTube.SearchFilter?,
    ): SearchOutcome {
        var attempt = 0
        while (true) {
            attempt++
            awaitRateLimitCooldown()
            try {
                val result = withTimeout(TRACK_TIMEOUT_MS) {
                    if (filter == null) {
                        YouTube.searchSummary(query).map { page ->
                            page.summaries.flatMap { it.items }
                        }
                    } else {
                        YouTube.search(query, filter).map { it.items }
                    }
                }
                val items = result.getOrElse { error ->
                    // The search calls wrap their body in runCatching, which
                    // also captures cancellation: unwrap it so user cancel
                    // and the per-track timeout keep their real meaning.
                    when (error) {
                        is TimeoutCancellationException ->
                            throw SearchException(BridgeMatchStatus.TIMEOUT, retryable = true, error)
                        is CancellationException -> throw error
                        else -> throw classifySearchError(error)
                    }
                }
                return SearchOutcome.Found(
                    items.filterIsInstance<SongItem>()
                        // Podcast episodes are not music tracks; a video
                        // upload (isVideoSong) stays as a fallback.
                        .filterNot { it.isEpisode }
                        .distinctBy { it.id },
                )
            } catch (timeout: TimeoutCancellationException) {
                if (!currentCoroutineContext().isActive) throw timeout
                if (attempt >= 2) return SearchOutcome.Failed(BridgeMatchStatus.TIMEOUT)
                delay(backoffMs(BridgeMatchStatus.TIMEOUT, attempt))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: SearchException) {
                if (failure.status == BridgeMatchStatus.FAILED_RATE_LIMITED) {
                    rateLimitCooldownUntilMs =
                        System.currentTimeMillis() + backoffMs(failure.status, attempt)
                }
                val maxAttempts = when (failure.status) {
                    BridgeMatchStatus.TIMEOUT -> 2
                    else -> 3
                }
                if (!failure.retryable || attempt >= maxAttempts) {
                    return SearchOutcome.Failed(failure.status)
                }
                delay(backoffMs(failure.status, attempt))
            } catch (exception: Exception) {
                val failure = classifySearchError(exception)
                if (!failure.retryable || attempt >= 3) {
                    return SearchOutcome.Failed(failure.status)
                }
                delay(backoffMs(failure.status, attempt))
            }
        }
    }

    private suspend fun awaitRateLimitCooldown() {
        val remaining = rateLimitCooldownUntilMs - System.currentTimeMillis()
        if (remaining > 0) delay(minOf(remaining, 10_000L))
    }

    /** Exponential backoff with jitter, slower for rate limits. */
    private fun backoffMs(status: BridgeMatchStatus, attempt: Int): Long {
        val base = when (status) {
            BridgeMatchStatus.FAILED_RATE_LIMITED -> 2_500L shl (attempt - 1)
            BridgeMatchStatus.TIMEOUT -> 1_000L
            else -> 800L shl (attempt - 1)
        }
        return base + kotlin.random.Random.nextLong(0, 401)
    }

    private class SearchException(
        val status: BridgeMatchStatus,
        val retryable: Boolean,
        cause: Throwable,
    ) : Exception(cause)

    private fun classifySearchError(error: Throwable): SearchException {
        val chain = generateSequence(error) { it.cause }.toList()
        val text = chain.joinToString(" ") { it.message.orEmpty() }.lowercase()
        return when {
            "429" in text || "rate limit" in text || "too many" in text ->
                SearchException(BridgeMatchStatus.FAILED_RATE_LIMITED, retryable = true, error)
            // Client errors and unparsable responses will answer the same
            // way on an identical retry; do not repeat them.
            Regex("\\b(400|401|403|404|410)\\b").containsMatchIn(text) ||
                chain.any { it is kotlinx.serialization.SerializationException } ->
                SearchException(BridgeMatchStatus.FAILED_NETWORK, retryable = false, error)
            else ->
                SearchException(BridgeMatchStatus.FAILED_NETWORK, retryable = true, error)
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
        // Wrong-version candidates never compete: a slowed+reverb upload
        // must not win, tie, or make the real recording look ambiguous.
        val (allowed, rejected) = candidates.partition { !isHardVersionMismatch(entry.title, it.title) }
        if (allowed.isEmpty()) {
            val bestRejected = rejected.maxOfOrNull { scoreCandidate(entry, it, applyHardCap = false) } ?: 0.0
            return if (bestRejected >= 0.50) {
                // Something clearly recognisable exists, but only in a
                // version the source is not. Say so per track.
                BridgeTrackResult(entry, null, BridgeMatchStatus.VERSION_REJECTED, method, bestRejected)
            } else {
                BridgeTrackResult(entry, null, BridgeMatchStatus.BELOW_THRESHOLD, method, bestRejected)
            }
        }
        val scored = allowed
            .map { song -> song to scoreCandidate(entry, song) }
            .sortedByDescending { (song, score) ->
                score - if (song.isVideoSong) VIDEO_RANK_PENALTY else 0.0
            }
        val (best, bestScore) = scored.first()
        if (bestScore < ACCEPT_THRESHOLD) {
            return BridgeTrackResult(
                entry, null, BridgeMatchStatus.BELOW_THRESHOLD, method, bestScore,
            )
        }
        val runnerUp = scored.getOrNull(1)
        if (runnerUp != null && runnerUp.first.id != best.id) {
            val bestRank = bestScore - if (best.isVideoSong) VIDEO_RANK_PENALTY else 0.0
            val runnerRank = runnerUp.second -
                if (runnerUp.first.isVideoSong) VIDEO_RANK_PENALTY else 0.0
            val margin = when {
                method == BridgeMatchMethod.ISRC && bestScore >= ISRC_IDENTITY_SCORE -> 0.0
                bestScore >= CLEAR_WINNER_SCORE -> CLEAR_WINNER_MARGIN
                else -> AMBIGUITY_MARGIN
            }
            if (runnerUp.second >= ACCEPT_THRESHOLD && bestRank - runnerRank < margin) {
                return BridgeTrackResult(entry, null, BridgeMatchStatus.AMBIGUOUS, method, bestScore)
            }
        }
        return BridgeTrackResult(entry, best, BridgeMatchStatus.MATCHED, method, bestScore)
    }

    internal fun scoreCandidate(entry: PlaylistImportEntry, song: SongItem): Double =
        scoreCandidate(entry, song, applyHardCap = true)

    private fun scoreCandidate(
        entry: PlaylistImportEntry,
        song: SongItem,
        applyHardCap: Boolean,
    ): Double {
        // Multi-word version phrases collapse to one token for title
        // similarity, so "Slowed Down" is not punished more than
        // "Karaoke" before the version penalty even applies. The
        // recognisability score (applyHardCap = false, used only to tell
        // "only a wrong version exists" from "nothing recognisable")
        // strips version phrases entirely instead.
        val titleScore = if (applyHardCap) {
            tokenSimilarity(
                collapseVersionPhrases(entry.title),
                collapseVersionPhrases(song.title),
            )
        } else {
            tokenSimilarity(stripVersionPhrases(entry.title), stripVersionPhrases(song.title))
        }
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
        val versionPenalty = if (applyHardCap) versionPenalty(entry.title, song.title) else 0.0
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
        val score = withAlbum.coerceIn(0.0, 1.05)
        // A wrong-version candidate can never reach the accept bar on
        // score alone, however exact its title, artist, and duration are:
        // 1.0 + 0.12 duration bonus - 0.4 capped penalty used to pass at
        // 0.72 for a slowed+reverb upload of an original track.
        return if (applyHardCap && isHardVersionMismatch(entry.title, song.title)) {
            minOf(score, ACCEPT_THRESHOLD - 0.01)
        } else {
            score
        }
    }

    private val VERSION_PHRASES = listOf(
        "sped up", "slowed down", "slowed", "nightcore", "karaoke", "live",
        "remix", "acoustic", "cover", "instrumental", "8d", "reverb",
    )

    /**
     * Version families that make a candidate a different recording, not a
     * worse match: present in exactly one of source/candidate title is a
     * hard mismatch. Families group spellings of the same treatment, so a
     * source "Slowed Down" still matches a candidate "slowed + reverb",
     * while an original never matches either. Live/remix/acoustic stay
     * soft penalties: they can be legitimate alternate releases.
     */
    private val HARD_VERSION_FAMILIES = listOf(
        listOf("slowed down", "slowed", "reverb"),
        listOf("sped up", "speed up", "nightcore"),
        listOf("karaoke"),
        listOf("cover"),
        listOf("instrumental"),
        listOf("8d audio", "8d"),
    )

    private fun isHardVersionMismatch(sourceTitle: String, candidateTitle: String): Boolean {
        val source = " " + normalize(sourceTitle) + " "
        val candidate = " " + normalize(candidateTitle) + " "
        return HARD_VERSION_FAMILIES.any { family ->
            val inSource = family.any { " $it " in source }
            val inCandidate = family.any { " $it " in candidate }
            inSource != inCandidate
        }
    }

    private fun collapseVersionPhrases(title: String): String {
        var result = " " + normalize(title) + " "
        // Hard families collapse to one canonical token, so a source
        // "Slowed Down" and a candidate "slowed + reverb" describe the
        // same version instead of three different tokens.
        val canonical = listOf(
            listOf("slowed down", "slowed", "reverb") to "slowedreverb",
            listOf("sped up", "speed up", "nightcore") to "spedup",
            listOf("8d audio", "8d") to "8daudio",
        )
        for ((phrases, token) in canonical) {
            for (phrase in phrases.sortedByDescending { it.length }) {
                result = result.replace(" $phrase ", " $token ")
            }
        }
        for (phrase in VERSION_PHRASES.sortedByDescending { it.length }) {
            result = result.replace(" $phrase ", " " + phrase.replace(" ", "") + " ")
        }
        return result.trim()
    }

    private fun stripVersionPhrases(title: String): String {
        var result = " " + normalize(title) + " "
        val phrases = VERSION_PHRASES + listOf("speed up", "8d audio", "version")
        for (phrase in phrases.sortedByDescending { it.length }) {
            result = result.replace(" $phrase ", " ")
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
            // A phrase from a hard family the source already belongs to
            // (source "Slowed Down", candidate "slowed + reverb") is the
            // same version, not an extra one.
            val sameFamily = HARD_VERSION_FAMILIES.any { family ->
                phrase in family && family.any { " $it " in source }
            }
            if (needle in candidate && needle !in source && !sameFamily) {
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
        // Video uploads credit channels ("Artist - Topic", "ArtistVEVO"),
        // so channel suffixes are stripped before comparing.
        return sourceNames.map { name ->
            song.artists.maxOf { tokenSimilarity(cleanArtistName(name), cleanArtistName(it.name)) }
        }.average()
    }

    private fun cleanArtistName(name: String): String =
        name.trim()
            .replace(Regex("\\s*-\\s*topic$", RegexOption.IGNORE_CASE), "")
            .replace(Regex("vevo$", RegexOption.IGNORE_CASE), "")
            .trim()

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
                // One-character tokens count: dropping them made titles
                // like "I" or "7 Years" lose their distinguishing token.
                .filter { it.isNotEmpty() }
                .toSet()

        val a = tokens(first)
        val b = tokens(second)
        if (a.isEmpty() || b.isEmpty()) return 0.0
        return a.intersect(b).size.toDouble() / a.union(b).size.toDouble()
    }
}
