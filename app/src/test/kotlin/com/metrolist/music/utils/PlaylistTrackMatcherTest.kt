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
        musicVideoType: String? = null,
    ) = SongItem(
        id = id,
        title = title,
        artists = artists.map { Artist(name = it, id = null) },
        album = album?.let { Album(name = it, id = "album-$id") },
        duration = duration,
        musicVideoType = musicVideoType,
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
        assertEquals(BridgeMatchStatus.VERSION_REJECTED, result.status)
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
        assertEquals(BridgeMatchStatus.VERSION_REJECTED, result.status)
    }

    @Test
    fun slowedReverbNeverMatchesOriginal() {
        // Exact title, artist, album, and duration: the old capped penalty
        // still passed this at 0.72. It must be rejected per track.
        val result = PlaylistTrackMatcher.evaluate(
            entry(),
            listOf(
                song(
                    "ooooooooooo",
                    "Membasuh (slowed + reverb)",
                    listOf("Hindia"),
                    "Menari dengan Bayangan",
                ),
            ),
            BridgeMatchMethod.SEARCH,
        )
        assertEquals(BridgeMatchStatus.VERSION_REJECTED, result.status)
        assertNull(result.song)
        assertTrue(
            PlaylistTrackMatcher.scoreCandidate(
                entry(),
                song("ooooooooooo", "Membasuh (slowed + reverb)", listOf("Hindia")),
            ) < 0.70,
        )
    }

    @Test
    fun slowedSourceMatchesSlowedCandidate() {
        val result = PlaylistTrackMatcher.evaluate(
            entry(title = "Membasuh (Slowed Down)"),
            listOf(song("ppppppppppp", "Membasuh (slowed + reverb)", listOf("Hindia"))),
            BridgeMatchMethod.SEARCH,
        )
        assertEquals(BridgeMatchStatus.MATCHED, result.status)
    }

    @Test
    fun clearWinnerIsNotAmbiguous() {
        // Perfect album match vs a near-perfect re-release: a clear winner,
        // not an ambiguity, even though the gap is under the old 0.03.
        val result = PlaylistTrackMatcher.evaluate(
            entry(),
            listOf(
                song("qqqqqqqqqqq", "Membasuh", listOf("Hindia"), "Menari dengan Bayangan"),
                song("rrrrrrrrrrr", "Membasuh", listOf("Hindia"), "Menari dengan"),
            ),
            BridgeMatchMethod.SEARCH,
        )
        assertEquals(BridgeMatchStatus.MATCHED, result.status)
        assertEquals("qqqqqqqqqqq", result.song?.id)
    }

    @Test
    fun isrcTieIsNotAmbiguous() {
        val result = PlaylistTrackMatcher.evaluate(
            entry(),
            listOf(
                song("sssssssssss", "Membasuh", listOf("Hindia"), "Menari dengan Bayangan"),
                song("ttttttttttt", "Membasuh", listOf("Hindia"), "Menari dengan Bayangan"),
            ),
            BridgeMatchMethod.ISRC,
        )
        assertEquals(BridgeMatchStatus.MATCHED, result.status)
    }

    @Test
    fun videoUploadIsFallbackAndAudioWinsTies() {
        val video = song(
            "uuuuuuuuuuu",
            "Membasuh",
            listOf("Hindia - Topic"),
            "Menari dengan Bayangan",
            musicVideoType = "MUSIC_VIDEO_TYPE_OMV",
        )
        val alone = PlaylistTrackMatcher.evaluate(entry(), listOf(video), BridgeMatchMethod.SEARCH)
        assertEquals(BridgeMatchStatus.MATCHED, alone.status)

        val audio = song("vvvvvvvvvvv", "Membasuh", listOf("Hindia"), "Menari dengan Bayangan")
        val both = PlaylistTrackMatcher.evaluate(
            entry(),
            listOf(video, audio),
            BridgeMatchMethod.SEARCH,
        )
        assertEquals(BridgeMatchStatus.MATCHED, both.status)
        assertEquals("vvvvvvvvvvv", both.song?.id)
    }
}
