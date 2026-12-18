package com.metrolist.music.utils

import com.metrolist.innertube.models.Album
import com.metrolist.innertube.models.Artist
import com.metrolist.innertube.models.SongItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaylistTrackMatcherTest {
    private fun entry(
        title: String = "Membasuh",
        artist: String = "Hindia",
        album: String = "Menari dengan Bayangan",
        durationSeconds: Long? = 371,
    ) = PlaylistImportEntry(
        sourceIndex = 0,
        title = title,
        artist = artist,
        album = album,
        durationSeconds = durationSeconds,
    )

    private fun song(
        id: String,
        title: String,
        artists: List<String>,
        album: String? = null,
        duration: Int? = 371,
    ) = SongItem(
        id = id,
        title = title,
        artists = artists.map { Artist(name = it, id = null) },
        album = album?.let { Album(name = it, id = "album-$id") },
        duration = duration,
        thumbnail = "",
    )

    @Test
    fun exactMatchIsAccepted() {
        val result = PlaylistTrackMatcher.evaluate(
            entry(),
            listOf(song("aaaaaaaaaaa", "Membasuh", listOf("Hindia"), "Menari dengan Bayangan")),
            BridgeMatchMethod.SEARCH,
        )
        assertEquals(BridgeMatchStatus.MATCHED, result.status)
        assertEquals("aaaaaaaaaaa", result.song?.id)
    }

    @Test
    fun karaokeVersionIsRejected() {
        val result = PlaylistTrackMatcher.evaluate(
            entry(),
            listOf(song("bbbbbbbbbbb", "Membasuh (Karaoke Version)", listOf("Hindia"))),
            BridgeMatchMethod.SEARCH,
        )
        assertEquals(BridgeMatchStatus.BELOW_THRESHOLD, result.status)
        assertNull(result.song)
    }

    @Test
    fun requestedLiveVersionIsNotPenalized() {
        val result = PlaylistTrackMatcher.evaluate(
            entry(title = "Membasuh (Live)"),
            listOf(song("ccccccccccc", "Membasuh (Live)", listOf("Hindia"))),
            BridgeMatchMethod.SEARCH,
        )
        assertEquals(BridgeMatchStatus.MATCHED, result.status)
    }

    @Test
    fun sameTitleDifferentArtistIsRejected() {
        val result = PlaylistTrackMatcher.evaluate(
            entry(),
            listOf(song("ddddddddddd", "Membasuh", listOf("Someone Else"), duration = 200)),
            BridgeMatchMethod.SEARCH,
        )
        assertEquals(BridgeMatchStatus.BELOW_THRESHOLD, result.status)
    }

    @Test
    fun emptyCandidatesAreNotFound() {
        val result = PlaylistTrackMatcher.evaluate(
            entry(),
            emptyList(),
            BridgeMatchMethod.SEARCH,
        )
        assertEquals(BridgeMatchStatus.NOT_FOUND, result.status)
    }

    @Test
    fun tiedCandidatesAreAmbiguous() {
        val result = PlaylistTrackMatcher.evaluate(
            entry(),
            listOf(
                song("eeeeeeeeeee", "Membasuh", listOf("Hindia"), "Menari dengan Bayangan"),
                song("fffffffffff", "Membasuh", listOf("Hindia"), "Menari dengan Bayangan"),
            ),
            BridgeMatchMethod.SEARCH,
        )
        assertEquals(BridgeMatchStatus.AMBIGUOUS, result.status)
        assertNull(result.song)
    }

    @Test
    fun albumBreaksTieBetweenCloseCandidates() {
        val withAlbum = song("ggggggggggg", "Membasuh", listOf("Hindia"), "Menari dengan Bayangan")
        val withoutAlbum = song("hhhhhhhhhhh", "Membasuh", listOf("Hindia"), "Album Lain")
        assertTrue(
            PlaylistTrackMatcher.scoreCandidate(entry(), withAlbum) >
                PlaylistTrackMatcher.scoreCandidate(entry(), withoutAlbum),
        )
    }

    @Test
    fun collaborationArtistsAreMatchedPerName() {
        val result = PlaylistTrackMatcher.evaluate(
            entry(title = "Lagu Kita", artist = "Hindia, Nadin Amizah", album = "", durationSeconds = 240),
            listOf(
                song(
                    "iiiiiiiiiii",
                    "Lagu Kita",
                    listOf("Hindia", "Nadin Amizah"),
                    duration = 240,
                ),
            ),
            BridgeMatchMethod.SEARCH,
        )
        assertEquals(BridgeMatchStatus.MATCHED, result.status)
    }

    @Test
    fun versionSubstringInsideWordIsNotPenalized() {
        // "live" inside "Alive" must not count as a live version.
        val result = PlaylistTrackMatcher.evaluate(
            entry(title = "Alive", artist = "Pearl Jam", album = "", durationSeconds = 340),
            listOf(song("lllllllllll", "Alive", listOf("Pearl Jam"), duration = 340)),
            BridgeMatchMethod.SEARCH,
        )
        assertEquals(BridgeMatchStatus.MATCHED, result.status)
    }

    @Test
    fun slowedDownCountsAsOneVersionToken() {
        val slowed = PlaylistTrackMatcher.scoreCandidate(
            entry(),
            song("mmmmmmmmmmm", "Membasuh (Slowed Down)", listOf("Hindia")),
        )
        val karaoke = PlaylistTrackMatcher.scoreCandidate(
            entry(),
            song("nnnnnnnnnnn", "Membasuh (Karaoke)", listOf("Hindia")),
        )
        // Both carry exactly one extra version token, so scores are close;
        // a double-counted "slowed down" + "slowed" would be far lower.
        assertTrue(kotlin.math.abs(slowed - karaoke) < 0.1)
    }

    @Test
    fun farDurationLowersScore() {
        val close = PlaylistTrackMatcher.scoreCandidate(
            entry(),
            song("jjjjjjjjjjj", "Membasuh", listOf("Hindia"), duration = 371),
        )
        val far = PlaylistTrackMatcher.scoreCandidate(
            entry(),
            song("kkkkkkkkkkk", "Membasuh", listOf("Hindia"), duration = 120),
        )
        assertTrue(close > far)
    }

    @Test
    fun titleOnlySourceCanMatchOnTitleAlone() {
        val result = PlaylistTrackMatcher.evaluate(
            entry(artist = "", album = "", durationSeconds = null),
            listOf(song("eeeeeeeeeee", "Membasuh", listOf("Hindia"), duration = null)),
            BridgeMatchMethod.SEARCH,
        )
        assertEquals(BridgeMatchStatus.MATCHED, result.status)
    }

    @Test
    fun titleOnlyKaraokeIsStillRejected() {
        val result = PlaylistTrackMatcher.evaluate(
            entry(artist = "", album = "", durationSeconds = null),
            listOf(song("fffffffffff", "Membasuh (Karaoke Version)", listOf("Hindia"), duration = null)),
            BridgeMatchMethod.SEARCH,
        )
        assertEquals(BridgeMatchStatus.BELOW_THRESHOLD, result.status)
    }
}
