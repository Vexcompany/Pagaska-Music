package com.metrolist.music.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlaylistImportParserTest {
    @Test
    fun `csv document separates trimmed headers from data rows`() {
        val document = PlaylistImportParser.parseCsvDocument(
            "\uFEFF Title , Artist \n Song , Performer \n",
        )
        assertEquals(listOf("Title", "Artist"), document.headers)
        assertEquals(listOf(listOf(" Song ", " Performer ")), document.rows)
    }

    @Test
    fun `csv converts entries with inferred column mapping`() {
        val mapping = PlaylistImportParser.inferCsvColumnMapping(
            listOf("Track Name", "Artist", "Album", "YouTube URL"),
        )
        val entries = PlaylistImportParser.csvToEntries(
            "Track Name,Artist,Album,YouTube URL\nSong,A,Record,https://youtu.be/abcdefghijk",
            hasHeader = true,
            mapping = mapping,
        )
        assertEquals("Song", entries.single().title)
        assertEquals("A", entries.single().artist)
        assertEquals("Record", entries.single().album)
        assertEquals("abcdefghijk", entries.single().sourceId)
    }

    @Test
    fun `csv mapping validation rejects invalid and duplicate columns`() {
        assertEquals(
            true,
            PlaylistImportParser.isValidCsvColumnMapping(
                CsvColumnMapping(titleColumn = 0, artistColumn = 1, urlColumn = 2),
                columnCount = 3,
            ),
        )
        assertEquals(
            false,
            PlaylistImportParser.isValidCsvColumnMapping(
                CsvColumnMapping(titleColumn = 0, artistColumn = 0),
                columnCount = 2,
            ),
        )
        assertEquals(
            false,
            PlaylistImportParser.isValidCsvColumnMapping(
                CsvColumnMapping(titleColumn = 3),
                columnCount = 3,
            ),
        )
    }

    @Test
    fun `csv handles quoted commas escaped quotes and CRLF`() {
        val rows = PlaylistImportParser.parseCsv(
            "Title,Artist,Album\r\n\"Song, One\",\"A \"\"Quoted\"\" Artist\",Album\r\n",
        )
        assertEquals(listOf("Title", "Artist", "Album"), rows[0])
        assertEquals(listOf("Song, One", "A \"Quoted\" Artist", "Album"), rows[1])
    }

    @Test
    fun `csv strips utf8 bom before reading header`() {
        val entries = PlaylistImportParser.csvToEntries(
            "\uFEFFTitle,Artist\nSong,A",
            hasHeader = true,
            titleColumn = 0,
            artistColumn = 1,
        )
        assertEquals("Song", entries.single().title)
        assertEquals("A", entries.single().artist)
        assertEquals(0, entries.single().sourceIndex)
    }

    @Test
    fun `csv import keeps source order and extracts youtube id`() {
        val entries = PlaylistImportParser.csvToEntries(
            "Title,Artist,URL\nSecond,B,https://youtu.be/abcdefghijk\nFirst,A,https://youtube.com/watch?v=12345678901",
            hasHeader = true,
            titleColumn = 0,
            artistColumn = 1,
            urlColumn = 2,
        )
        assertEquals(listOf(0, 1), entries.map { it.sourceIndex })
        assertEquals(listOf("Second", "First"), entries.map { it.title })
        assertEquals(listOf("abcdefghijk", "12345678901"), entries.map { it.sourceId })
    }

    @Test
    fun `csv retains rows with blank titles for later review`() {
        val entries = PlaylistImportParser.csvToEntries(
            "Title,Artist\n,Unknown Artist\nNamed,Known Artist",
            hasHeader = true,
            titleColumn = 0,
            artistColumn = 1,
        )
        assertEquals(listOf("", "Named"), entries.map { it.title })
        assertEquals(listOf(0, 1), entries.map { it.sourceIndex })
        assertNull(entries.first().sourceId)
    }

    @Test
    fun `m3u handles extinf youtube urls and pagaska marker`() {
        val entries = PlaylistImportParser.parseM3u(
            "#EXTM3U\n#EXTINF:245,Artist - Song One\nhttps://youtube.com/watch?v=abcdefghijk\n#EXTINF:0,Artist Two - Song Two\n#YTM:12345678901\n",
        )
        assertEquals(2, entries.size)
        assertEquals(listOf(0, 1), entries.map { it.sourceIndex })
        assertEquals("Song One", entries[0].title)
        assertEquals("Artist", entries[0].artist)
        assertEquals(245L, entries[0].durationSeconds)
        assertEquals("abcdefghijk", entries[0].sourceId)
        assertEquals("Song Two", entries[1].title)
        assertEquals("12345678901", entries[1].sourceId)
        assertNull(entries[1].sourceUrl)
    }

    @Test
    fun `m3u preserves metadata when an extinf has no url before next extinf`() {
        val entries = PlaylistImportParser.parseM3u(
            "#EXTINF:120,Artist - Missing URL\n#EXTINF:245,Artist - Next Song\nhttps://youtu.be/abcdefghijk",
        )
        assertEquals(2, entries.size)
        assertEquals("Missing URL", entries[0].title)
        assertEquals(120L, entries[0].durationSeconds)
        assertEquals("Next Song", entries[1].title)
        assertEquals("abcdefghijk", entries[1].sourceId)
    }

    @Test
    fun `m3u tolerates entries without extinf`() {
        val entries = PlaylistImportParser.parseM3u("https://youtu.be/abcdefghijk\n")
        assertEquals(1, entries.size)
        assertEquals("abcdefghijk", entries[0].sourceId)
    }

    @Test
    fun `csv semicolon delimiter with bom parses as columns`() {
        val input = "\uFEFFTitle;Artist;Album\nSong One;Artist A;Record\nSong, Two;Artist B;Other"
        assertEquals(';', PlaylistImportParser.detectCsvDelimiter(input))
        val mapping = PlaylistImportParser.inferCsvColumnMapping(
            PlaylistImportParser.parseCsvDocument(input).headers,
        )
        val entries = PlaylistImportParser.csvToEntries(input, hasHeader = true, mapping = mapping)
        assertEquals(listOf("Song One", "Song, Two"), entries.map { it.title })
        assertEquals(listOf("Artist A", "Artist B"), entries.map { it.artist })
    }

    @Test
    fun `csv tab delimiter parses as columns`() {
        val input = "Title\tArtist\nSong\tPerformer"
        assertEquals('\t', PlaylistImportParser.detectCsvDelimiter(input))
        val entries = PlaylistImportParser.csvToEntries(
            input, hasHeader = true, titleColumn = 0, artistColumn = 1,
        )
        assertEquals("Song", entries.single().title)
        assertEquals("Performer", entries.single().artist)
    }

    @Test
    fun `csv quoted multiline cell stays one row`() {
        val input = "Title,Artist\n\"Song\n(Part Two)\",Artist A\nNext,Artist B"
        val entries = PlaylistImportParser.csvToEntries(
            input, hasHeader = true, titleColumn = 0, artistColumn = 1,
        )
        assertEquals(2, entries.size)
        assertEquals("Song\n(Part Two)", entries[0].title)
        assertEquals("Next", entries[1].title)
        assertEquals(listOf(0, 1), entries.map { it.sourceIndex })
    }

    @Test
    fun `pagaska own csv export infers mapping and video id`() {
        val input = "Title,Artist,Album,YouTube Video ID\nMembasuh,Hindia,Menari dengan Bayangan,BvEbvBHwgfE"
        val headers = PlaylistImportParser.parseCsvDocument(input).headers
        assertEquals(true, PlaylistImportParser.looksLikeCsvHeader(headers))
        val mapping = PlaylistImportParser.inferCsvColumnMapping(headers)
        assertEquals(0, mapping.titleColumn)
        assertEquals(1, mapping.artistColumn)
        assertEquals(2, mapping.albumColumn)
        assertEquals(3, mapping.urlColumn)
        val entry = PlaylistImportParser.csvToEntries(input, hasHeader = true, mapping = mapping).single()
        assertEquals("BvEbvBHwgfE", entry.videoId)
        assertEquals("Hindia", entry.artist)
    }

    @Test
    fun `exportify style headers infer title artist album duration isrc`() {
        val headers = listOf(
            "Track Name", "Artist Name(s)", "Album Name", "Duration (ms)", "ISRC", "Spotify Track Id",
        )
        val mapping = PlaylistImportParser.inferCsvColumnMapping(headers)
        assertEquals(0, mapping.titleColumn)
        assertEquals(1, mapping.artistColumn)
        assertEquals(2, mapping.albumColumn)
        assertEquals(3, mapping.durationColumn)
        assertEquals(true, mapping.durationInMs)
        assertEquals(4, mapping.isrcColumn)
        // A Spotify track id is not a YouTube link.
        assertEquals(-1, mapping.urlColumn)
        val input = headers.joinToString(",") + "\nSong,Artist,Record,225000,IDXXX1234567,spotifyid"
        val entry = PlaylistImportParser.csvToEntries(input, hasHeader = true, mapping = mapping).single()
        assertEquals(225L, entry.durationSeconds)
        assertEquals("IDXXX1234567", entry.isrc)
        assertNull(entry.videoId)
    }

    @Test
    fun `album name header does not steal title column`() {
        val mapping = PlaylistImportParser.inferCsvColumnMapping(
            listOf("Album Name", "Track Name", "Artist Name"),
        )
        assertEquals(1, mapping.titleColumn)
        assertEquals(2, mapping.artistColumn)
        assertEquals(0, mapping.albumColumn)
    }

    @Test
    fun `csv pagaska share link extracts video id`() {
        val entries = PlaylistImportParser.csvToEntries(
            "Title,Artist,URL\nSong,A,https://music.pagaska.my.id/song/BvEbvBHwgfE",
            hasHeader = true, titleColumn = 0, artistColumn = 1, urlColumn = 2,
        )
        assertEquals("BvEbvBHwgfE", entries.single().videoId)
    }

    @Test
    fun `empty and header only files produce no entries`() {
        assertEquals(emptyList<PlaylistImportEntry>(), PlaylistImportParser.parseM3u(""))
        assertEquals(emptyList<PlaylistImportEntry>(), PlaylistImportParser.parseM3u("\uFEFF\n\n"))
        assertEquals(
            emptyList<List<String>>(),
            PlaylistImportParser.parseCsv(""),
        )
        val headerOnly = PlaylistImportParser.csvToEntries(
            "Title,Artist\n", hasHeader = true, titleColumn = 0, artistColumn = 1,
        )
        assertEquals(emptyList<PlaylistImportEntry>(), headerOnly)
    }

    @Test
    fun `m3u bom plain urls and local paths`() {
        val entries = PlaylistImportParser.parseM3u(
            "\uFEFF\nhttps://youtu.be/abcdefghijk\n/music/Artist - Local Song.mp3\n",
        )
        assertEquals(2, entries.size)
        assertEquals("abcdefghijk", entries[0].videoId)
        assertEquals("Artist - Local Song", entries[1].title)
        assertNull(entries[1].videoId)
    }

    @Test
    fun `m3u ytm marker carries video id and duration`() {
        val entries = PlaylistImportParser.parseM3u(
            "#EXTM3U\n#EXTINF:371,Hindia - Membasuh\n#YTM:BvEbvBHwgfE\n",
        )
        val entry = entries.single()
        assertEquals("Membasuh", entry.title)
        assertEquals("Hindia", entry.artist)
        assertEquals(371L, entry.durationSeconds)
        assertEquals("BvEbvBHwgfE", entry.videoId)
    }

    @Test
    fun `overlong youtube token is not truncated into a video id`() {
        val entries = PlaylistImportParser.csvToEntries(
            "Title,Artist,URL\nSong,A,https://youtube.com/watch?v=abcdefghijkl",
            hasHeader = true, titleColumn = 0, artistColumn = 1, urlColumn = 2,
        )
        assertNull(entries.single().videoId)
    }

    @Test
    fun `unquoted inch mark in title does not swallow the file`() {
        val entries = PlaylistImportParser.csvToEntries(
            "Title,Artist\n12\" Remix,Artist A\nNext,Artist B",
            hasHeader = true, titleColumn = 0, artistColumn = 1,
        )
        assertEquals(2, entries.size)
        assertEquals("Next", entries[1].title)
    }
}
