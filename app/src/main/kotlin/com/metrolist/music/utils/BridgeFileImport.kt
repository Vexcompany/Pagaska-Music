/**
 * Pagaska Music Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 *
 * Pagaska Bridge file import (Tingkat 1, slice 2): bounded reading and
 * parsing of CSV / M3U playlist files into the unified Bridge source
 * model. Reading happens on IO with a hard size cap, parsing on Default;
 * the old flow read whole files on the main thread with no limits and
 * matched the first search result with no score. Matching, saving, and
 * the manifest are BridgeImportEngine's job, shared with link imports.
 */
package com.metrolist.music.utils

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

enum class BridgeFileKind { CSV, M3U }

enum class BridgeFileError { EMPTY, TOO_LARGE, UNSUPPORTED, UNREADABLE, NO_TRACKS, TOO_MANY_COLUMNS }

class BridgeFileException(val error: BridgeFileError) : Exception(error.name)

data class BridgeFileContent(
    val fileName: String,
    val text: String,
)

data class BridgeCsvPreview(
    val fileName: String,
    val text: String,
    /** First rows as they appear in the file, header row included. */
    val previewRows: List<List<String>>,
    val columnCount: Int,
    val dataRowCount: Int,
    val mapping: CsvColumnMapping,
    val hasHeader: Boolean,
)

object BridgeFileImporter {
    const val MAX_FILE_BYTES = 10 * 1024 * 1024

    /**
     * File imports have no fetch step, so the session cap is higher than
     * the 500-track link cap; anything past it is truncated transparently
     * (preview, report, and manifest all say so), never silently.
     */
    const val MAX_SESSION_TRACKS = 2_000

    /** Widest CSV the mapping dialog will render. */
    const val MAX_COLUMNS = 64

    private val CSV_EXTENSIONS = setOf("csv", "tsv", "txt", "text")
    private val M3U_EXTENSIONS = setOf("m3u", "m3u8", "txt", "text")

    /**
     * Read a picked file with a hard byte cap. The picker is opened with
     * */* (MIME types for .m3u/.csv are unreliable across file managers),
     * so the extension is checked here instead; a file with no extension
     * is still tried, a clearly wrong one (.mp3, .jpg, ...) is refused.
     */
    suspend fun readPlaylistFile(
        context: Context,
        uri: Uri,
        kind: BridgeFileKind,
    ): BridgeFileContent = withContext(Dispatchers.IO) {
        val fileName = displayName(context, uri)
        val extension = fileName.substringAfterLast('.', "").lowercase()
        val allowed = when (kind) {
            BridgeFileKind.CSV -> CSV_EXTENSIONS
            BridgeFileKind.M3U -> M3U_EXTENSIONS
        }
        if (extension.isNotEmpty() && extension !in allowed) {
            throw BridgeFileException(BridgeFileError.UNSUPPORTED)
        }
        val bytes = try {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                val output = ByteArrayOutputStream()
                val buffer = ByteArray(64 * 1024)
                var total = 0
                while (true) {
                    val read = stream.read(buffer)
                    if (read < 0) break
                    total += read
                    if (total > MAX_FILE_BYTES) {
                        throw BridgeFileException(BridgeFileError.TOO_LARGE)
                    }
                    output.write(buffer, 0, read)
                }
                output.toByteArray()
            } ?: throw BridgeFileException(BridgeFileError.UNREADABLE)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (exception: BridgeFileException) {
            throw exception
        } catch (exception: Exception) {
            throw BridgeFileException(BridgeFileError.UNREADABLE)
        }
        if (bytes.isEmpty()) throw BridgeFileException(BridgeFileError.EMPTY)
        val text = decode(bytes)
        if (text.isBlank()) throw BridgeFileException(BridgeFileError.EMPTY)
        BridgeFileContent(fileName = fileName, text = text)
    }

    /** UTF-8 normally; Excel "Unicode text" exports are UTF-16 with BOM. */
    private fun decode(bytes: ByteArray): String = when {
        bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte() ->
            String(bytes, StandardCharsets.UTF_16LE)
        bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte() ->
            String(bytes, StandardCharsets.UTF_16BE)
        else -> String(bytes, StandardCharsets.UTF_8)
    }

    private fun displayName(context: Context, uri: Uri): String {
        val fromProvider = runCatching {
            context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (index >= 0 && cursor.moveToFirst()) cursor.getString(index) else null
            }
        }.getOrNull()
        return fromProvider?.takeIf(String::isNotBlank)
            ?: uri.lastPathSegment?.substringAfterLast('/')?.takeIf(String::isNotBlank)
            ?: ""
    }

    /**
     * Parse enough of a CSV to review the column mapping: inferred from
     * the header when the first row looks like one (Pagaska's own export
     * maps itself), otherwise Title/Artist in the first two columns.
     */
    suspend fun previewCsv(content: BridgeFileContent): BridgeCsvPreview =
        withContext(Dispatchers.Default) {
            val rows = PlaylistImportParser.parseCsv(content.text)
            if (rows.isEmpty()) throw BridgeFileException(BridgeFileError.NO_TRACKS)
            val firstRow = rows.first().map(String::trim)
            val hasHeader = PlaylistImportParser.looksLikeCsvHeader(firstRow)
            val dataRowCount = if (hasHeader) rows.size - 1 else rows.size
            if (dataRowCount <= 0) throw BridgeFileException(BridgeFileError.NO_TRACKS)
            val columnCount = rows.maxOf { it.size }
            // A corrupt one-line file can carry millions of separators;
            // the mapping dialog renders per column, so refuse it here.
            if (columnCount > MAX_COLUMNS) {
                throw BridgeFileException(BridgeFileError.TOO_MANY_COLUMNS)
            }
            val inferred = if (hasHeader) {
                PlaylistImportParser.inferCsvColumnMapping(firstRow)
            } else {
                CsvColumnMapping(titleColumn = -1)
            }
            val mapping = if (inferred.titleColumn >= 0) {
                inferred
            } else {
                // Keep whatever inference did find (album/url/duration/
                // ISRC) instead of discarding it with the title miss.
                val title = 0
                val artist = when {
                    inferred.artistColumn >= 0 && inferred.artistColumn != title ->
                        inferred.artistColumn
                    columnCount > 1 && inferred.albumColumn != 1 && inferred.urlColumn != 1 -> 1
                    else -> -1
                }
                val taken = setOf(title, artist)
                inferred.copy(
                    titleColumn = title,
                    artistColumn = artist,
                    albumColumn = inferred.albumColumn.takeIf { it !in taken } ?: -1,
                    urlColumn = inferred.urlColumn.takeIf { it !in taken } ?: -1,
                    durationColumn = inferred.durationColumn.takeIf { it !in taken } ?: -1,
                    isrcColumn = inferred.isrcColumn.takeIf { it !in taken } ?: -1,
                )
            }
            BridgeCsvPreview(
                fileName = content.fileName,
                text = content.text,
                previewRows = rows.take(6),
                columnCount = columnCount,
                dataRowCount = dataRowCount,
                mapping = mapping,
                hasHeader = hasHeader,
            )
        }

    /** Reviewed CSV mapping -> unified source, session cap applied openly. */
    suspend fun csvSource(
        preview: BridgeCsvPreview,
        mapping: CsvColumnMapping,
        hasHeader: Boolean,
    ): BridgeImportSource = withContext(Dispatchers.Default) {
        val total = preview.dataRowCount +
            (if (preview.hasHeader) 1 else 0) - (if (hasHeader) 1 else 0)
        if (total <= 0) throw BridgeFileException(BridgeFileError.NO_TRACKS)
        val entries = PlaylistImportParser.csvToEntries(
            preview.text, hasHeader, mapping, maxEntries = MAX_SESSION_TRACKS,
        )
        if (entries.isEmpty()) throw BridgeFileException(BridgeFileError.NO_TRACKS)
        fileSource(
            sourceApp = "csv",
            fileName = preview.fileName,
            entries = entries,
            totalTracks = total,
        )
    }

    /** M3U text -> unified source; plain-URL and #YTM: files included. */
    suspend fun m3uSource(content: BridgeFileContent): BridgeImportSource =
        withContext(Dispatchers.Default) {
            val parsed = PlaylistImportParser.parseM3uDocument(
                content.text, maxEntries = MAX_SESSION_TRACKS,
            )
            if (parsed.entries.isEmpty()) throw BridgeFileException(BridgeFileError.NO_TRACKS)
            fileSource(
                sourceApp = "m3u",
                fileName = content.fileName,
                entries = parsed.entries,
                totalTracks = parsed.totalCount,
            )
        }

    private fun fileSource(
        sourceApp: String,
        fileName: String,
        entries: List<PlaylistImportEntry>,
        totalTracks: Int,
    ): BridgeImportSource = BridgeImportSource(
        sourceApp = sourceApp,
        sourceName = baseName(fileName),
        entries = entries,
        totalTracks = totalTracks,
        truncated = totalTracks > entries.size,
    )

    private fun baseName(fileName: String): String =
        fileName.substringBeforeLast('.').trim()

    /** File name as the playlist name, dated generic fallback. */
    fun defaultImportName(source: BridgeImportSource): String {
        if (source.sourceName.isNotBlank()) return source.sourceName
        val date = LocalDate.now()
            .format(DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH))
        val label = when (source.sourceApp) {
            "csv" -> "CSV playlist"
            "m3u" -> "M3U playlist"
            else -> "Imported playlist"
        }
        return "$label · $date"
    }
}
