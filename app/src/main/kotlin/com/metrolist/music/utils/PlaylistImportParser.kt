package com.metrolist.music.utils

/**
 * Platform-neutral parsers for playlist interchange formats.
 * Parsing deliberately does not resolve or persist tracks: callers can review/match
 * entries first and preserve [PlaylistImportEntry.sourceIndex] when saving.
 *
 * Pagaska Bridge slice 2 makes this the production parser for CSV/M3U file
 * import: comma/semicolon/tab delimiters, BOM, quoted multiline cells,
 * header inference, and videoId extraction from YouTube/Pagaska links and
 * the #YTM: marker are all handled here instead of in the old per-line
 * import code.
 */
data class PlaylistImportEntry(
    val sourceIndex: Int,
    val title: String,
    val artist: String = "",
    val album: String = "",
    val durationSeconds: Long? = null,
    val sourceUrl: String? = null,
    val sourceId: String? = null,
    // Pagaska Bridge unified source model: ISRC and an already-known
    // YouTube videoId outrank text search during matching.
    val isrc: String? = null,
    val videoId: String? = null,
)

data class CsvColumnMapping(
    val titleColumn: Int,
    val artistColumn: Int = -1,
    val albumColumn: Int = -1,
    val urlColumn: Int = -1,
    val durationColumn: Int = -1,
    val durationInMs: Boolean = false,
    val isrcColumn: Int = -1,
)

data class ParsedCsv(
    val headers: List<String>,
    val rows: List<List<String>>,
    val delimiter: Char = ',',
)

object PlaylistImportParser {
    /** Durations past a day are corrupt data, not tracks. */
    private const val MAX_DURATION_SECONDS = 86_400L

    /**
     * Best-effort header mapping; ambiguous or missing fields remain unset.
     * Terms are tried in priority order (exact before contains) so a header
     * like "Album Name" can never steal the title column from "Track Name",
     * and Pagaska's own export (Title,Artist,Album,YouTube Video ID) maps
     * correctly with no manual fixing.
     */
    fun inferCsvColumnMapping(headers: List<String>): CsvColumnMapping {
        val normalized = headers.map { it.lowercase().replace(Regex("[^a-z0-9]"), "") }
        fun find(vararg terms: String): Int {
            for (term in terms) {
                val exact = normalized.indexOfFirst { it == term }
                if (exact >= 0) return exact
            }
            for (term in terms) {
                val contains = normalized.indexOfFirst { it.contains(term) }
                if (contains >= 0) return contains
            }
            return -1
        }
        val title = find("title", "trackname", "songname", "tracktitle", "songtitle", "name")
        val artist = find("artist", "artists", "artistname", "artistnames", "performer")
            .takeIf { it != title } ?: -1
        val album = find("album", "albumname", "release")
            .takeIf { it != title && it != artist } ?: -1
        // Deliberately no bare "trackid": Spotify/Apple track ids are not
        // YouTube videoIds and must not be treated as links.
        val url = find("youtubevideoid", "videoid", "youtubeurl", "youtube", "url", "link")
            .takeIf { it != title && it != artist && it != album } ?: -1
        val duration = find("durationms", "durationmillis", "duration", "length", "runtime")
            .takeIf { it != title && it != artist && it != album && it != url } ?: -1
        val isrc = find("isrc")
            .takeIf { it != title && it != artist && it != album && it != url && it != duration } ?: -1
        return CsvColumnMapping(
            titleColumn = title,
            artistColumn = artist,
            albumColumn = album,
            urlColumn = url,
            durationColumn = duration,
            durationInMs = duration >= 0 &&
                (normalized[duration].contains("ms") || normalized[duration].contains("milli")),
            isrcColumn = isrc,
        )
    }

    /** True when the first row reads like a header rather than a track. */
    fun looksLikeCsvHeader(firstRow: List<String>): Boolean {
        val known = setOf(
            "title", "trackname", "songname", "tracktitle", "songtitle", "name",
            "artist", "artists", "artistname", "artistnames", "performer",
            "album", "albumname", "duration", "durationms", "isrc", "url",
            "link", "youtubevideoid", "videoid",
        )
        return firstRow.any { cell ->
            cell.lowercase().replace(Regex("[^a-z0-9]"), "") in known
        }
    }

    /** True when the required title column exists and optional columns are in range and distinct. */
    fun isValidCsvColumnMapping(mapping: CsvColumnMapping, columnCount: Int): Boolean {
        if (columnCount <= 0 || mapping.titleColumn !in 0 until columnCount) return false
        val optional = listOf(
            mapping.artistColumn, mapping.albumColumn, mapping.urlColumn,
            mapping.durationColumn, mapping.isrcColumn,
        )
        if (optional.any { it != -1 && it !in 0 until columnCount }) return false
        val selected = listOf(mapping.titleColumn) + optional.filter { it >= 0 }
        return selected.distinct().size == selected.size
    }

    /**
     * Delimiter sniffing over the first non-blank lines, counting only
     * separators outside quotes. Semicolon (European Excel) and tab
     * (TSV exports) files would otherwise parse as one giant column.
     */
    fun detectCsvDelimiter(input: String): Char {
        val candidates = listOf(',', ';', '\t')
        val counts = candidates.associateWith { 0 }.toMutableMap()
        var quoted = false
        var cellEmpty = true
        var linesSeen = 0
        val content = input.removePrefix("\uFEFF")
        var i = 0
        while (i < content.length && linesSeen < 5) {
            val c = content[i]
            when {
                c == '"' && quoted && i + 1 < content.length && content[i + 1] == '"' -> i++
                // A quote only opens a quoted cell at the cell start, so an
                // unquoted title like 12" Remix cannot swallow the file.
                c == '"' && (quoted || cellEmpty) -> {
                    quoted = !quoted
                    cellEmpty = false
                }
                !quoted && c in counts -> {
                    counts[c] = counts.getValue(c) + 1
                    cellEmpty = true
                }
                !quoted && c == '\n' -> {
                    linesSeen++
                    cellEmpty = true
                }
                else -> cellEmpty = false
            }
            i++
        }
        // Comma wins ties: it is the historical default.
        return candidates.maxByOrNull { counts.getValue(it) } ?: ','
    }

    /** Parse a CSV file into its first row (headers) and remaining data rows. */
    fun parseCsvDocument(input: String, hasHeader: Boolean = true): ParsedCsv {
        val delimiter = detectCsvDelimiter(input)
        val rows = parseCsv(input, delimiter)
        return ParsedCsv(
            headers = if (hasHeader) rows.firstOrNull().orEmpty().map(String::trim) else emptyList(),
            rows = if (hasHeader) rows.drop(1) else rows,
            delimiter = delimiter,
        )
    }

    /** RFC-4180-style CSV parser supporting escaped quotes and multiline cells. */
    fun parseCsv(input: String): List<List<String>> = parseCsv(input, detectCsvDelimiter(input))

    private fun parseCsv(input: String, delimiter: Char): List<List<String>> {
        val content = input.removePrefix("\uFEFF")
        val rows = mutableListOf<List<String>>()
        val row = mutableListOf<String>()
        val cell = StringBuilder()
        var quoted = false
        var i = 0

        while (i < content.length) {
            val c = content[i]
            when {
                quoted && c == '"' && i + 1 < content.length && content[i + 1] == '"' -> {
                    cell.append('"')
                    i++
                }
                c == '"' && (quoted || cell.isEmpty()) -> quoted = !quoted
                c == '"' -> cell.append(c)
                !quoted && c == delimiter -> {
                    row += cell.toString()
                    cell.setLength(0)
                }
                !quoted && (c == '\n' || c == '\r') -> {
                    row += cell.toString()
                    cell.setLength(0)
                    if (row.any { it.isNotBlank() }) rows += row.toList()
                    row.clear()
                    if (c == '\r' && i + 1 < content.length && content[i + 1] == '\n') i++
                }
                else -> cell.append(c)
            }
            i++
        }
        row += cell.toString()
        if (row.any { it.isNotBlank() }) rows += row.toList()
        return rows
    }

    /** Convert CSV rows using a previously reviewed column mapping. */
    fun csvToEntries(
        input: String,
        hasHeader: Boolean,
        mapping: CsvColumnMapping,
        maxEntries: Int = Int.MAX_VALUE,
    ): List<PlaylistImportEntry> {
        require(mapping.titleColumn >= 0) { "Title column must be selected" }
        val dataRows = parseCsvDocument(input, hasHeader).rows
        return dataRows.take(maxEntries).mapIndexed { index, row ->
            val title = row.getOrNull(mapping.titleColumn)?.trim().orEmpty()
            val url = row.getOrNull(mapping.urlColumn)?.trim()?.takeIf(String::isNotEmpty)
            PlaylistImportEntry(
                sourceIndex = index,
                title = title,
                artist = row.getOrNull(mapping.artistColumn)?.trim().orEmpty(),
                album = row.getOrNull(mapping.albumColumn)?.trim().orEmpty(),
                durationSeconds = parseDurationSeconds(
                    row.getOrNull(mapping.durationColumn)?.trim(),
                    mapping.durationInMs,
                ),
                sourceUrl = url,
                sourceId = extractYouTubeId(url),
                isrc = row.getOrNull(mapping.isrcColumn)?.trim()?.takeIf(String::isNotEmpty),
                videoId = extractYouTubeId(url),
            )
        }
    }

    fun csvToEntries(
        input: String,
        hasHeader: Boolean,
        titleColumn: Int,
        artistColumn: Int = -1,
        albumColumn: Int = -1,
        urlColumn: Int = -1,
    ): List<PlaylistImportEntry> = csvToEntries(
        input = input,
        hasHeader = hasHeader,
        mapping = CsvColumnMapping(
            titleColumn = titleColumn,
            artistColumn = artistColumn,
            albumColumn = albumColumn,
            urlColumn = urlColumn,
        ),
    )

    /** Accepts plain seconds, milliseconds (when flagged), and m:ss / h:mm:ss. */
    private fun parseDurationSeconds(raw: String?, inMs: Boolean): Long? {
        if (raw.isNullOrBlank()) return null
        if (raw.contains(':')) {
            val parts = raw.split(':').map { it.trim().toLongOrNull() ?: return null }
            if (parts.any { it < 0 }) return null
            return parts.fold(0L) { acc, part -> acc * 60 + part }
                .takeIf { it in 1..MAX_DURATION_SECONDS }
        }
        val value = raw.toDoubleOrNull() ?: return null
        if (value <= 0) return null
        val seconds = if (inMs) (value / 1000).toLong() else value.toLong()
        return seconds.takeIf { it in 1..MAX_DURATION_SECONDS }
    }

    data class ParsedM3u(
        val entries: List<PlaylistImportEntry>,
        val totalCount: Int,
    )

    /** Parses #EXTINF M3U entries and Pagaska's #YTM:<videoId> export markers. */
    fun parseM3u(input: String): List<PlaylistImportEntry> = parseM3uDocument(input).entries

    /**
     * Like [parseM3u] but retains at most [maxEntries] entries while still
     * counting every track, so a huge file cannot exhaust memory before
     * the session cap is applied.
     */
    fun parseM3uDocument(input: String, maxEntries: Int = Int.MAX_VALUE): ParsedM3u {
        val result = mutableListOf<PlaylistImportEntry>()
        var totalCount = 0
        var pendingTitle = ""
        var pendingDuration: Long? = null
        var pendingUrl: String? = null

        fun addEntry() {
            val titleLine = pendingTitle
            val url = pendingUrl
            val id = extractYouTubeId(url)
            val parsed = splitArtistTitle(titleLine)
            if (titleLine.isNotBlank() || !url.isNullOrBlank()) {
                if (totalCount < maxEntries) {
                    result += PlaylistImportEntry(
                        sourceIndex = totalCount,
                        title = parsed.second.ifBlank {
                            // Plain-URL / local-path M3U: search by file
                            // name rather than by the whole path or link.
                            id ?: url?.substringAfterLast('/')?.substringBeforeLast('.')
                                ?.takeIf(String::isNotBlank) ?: url.orEmpty()
                        },
                        artist = parsed.first,
                        durationSeconds = pendingDuration,
                        sourceUrl = url?.takeUnless { it.startsWith("#YTM:", ignoreCase = true) },
                        sourceId = id,
                        videoId = id?.takeIf { it.matches(Regex("[A-Za-z0-9_-]{11}")) },
                    )
                }
                totalCount++
            }
            pendingTitle = ""
            pendingDuration = null
            pendingUrl = null
        }

        input.removePrefix("\uFEFF").lineSequence().map(String::trim).filter(String::isNotEmpty).forEach { line ->
            when {
                line.startsWith("#EXTINF:", ignoreCase = true) -> {
                    // Do not silently overwrite metadata if a malformed file omits its URL.
                    if (pendingTitle.isNotBlank() || pendingDuration != null || pendingUrl != null) {
                        addEntry()
                    }
                    val payload = line.substringAfter(':')
                    val durationText = payload.substringBefore(',').trim()
                    pendingDuration = durationText.toDoubleOrNull()
                        ?.takeIf { it > 0 && it <= MAX_DURATION_SECONDS }?.toLong()
                    pendingTitle = payload.substringAfter(',', "").trim()
                }
                line.startsWith("#YTM:", ignoreCase = true) -> {
                    pendingUrl = line
                    addEntry()
                }
                line.startsWith("#") -> Unit
                else -> {
                    pendingUrl = line
                    addEntry()
                }
            }
        }
        if (pendingTitle.isNotBlank() || pendingDuration != null || pendingUrl != null) addEntry()
        return ParsedM3u(entries = result, totalCount = totalCount)
    }

    private fun splitArtistTitle(value: String): Pair<String, String> {
        val separator = value.indexOf(" - ")
        return if (separator > 0) value.substring(0, separator).trim() to value.substring(separator + 3).trim()
        else "" to value.trim()
    }

    private fun extractYouTubeId(url: String?): String? {
        if (url.isNullOrBlank()) return null
        val value = url.trim()
        if (value.startsWith("#YTM:", ignoreCase = true)) {
            return value.substringAfter(':').trim()
                .takeIf { it.matches(Regex("[A-Za-z0-9_-]{11}")) }
        }
        // Pagaska's own CSV export carries a bare videoId column, and its
        // share links carry the id in the path.
        if (value.matches(Regex("[A-Za-z0-9_-]{11}"))) return value
        val patterns = listOf(
            // The negative lookahead keeps a 12+ character token from
            // being truncated into a plausible but wrong videoId.
            Regex(
                """music\.pagaska\.my\.id/song/([A-Za-z0-9_-]{11})(?![A-Za-z0-9_-])""",
                RegexOption.IGNORE_CASE,
            ),
            Regex(
                """(?:youtube\.com/(?:watch\?[^#]*v=|shorts/|embed/|live/)|youtu\.be/)([A-Za-z0-9_-]{11})(?![A-Za-z0-9_-])""",
                RegexOption.IGNORE_CASE,
            ),
        )
        return patterns.firstNotNullOfOrNull { it.find(value)?.groupValues?.getOrNull(1) }
    }
}
