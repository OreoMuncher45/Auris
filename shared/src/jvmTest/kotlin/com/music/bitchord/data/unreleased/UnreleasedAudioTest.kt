package com.music.bitchord.data.unreleased

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Which tracker links the app can play.
 *
 * A tracker row is a row in a sheet, and its links are whatever the uploader
 * had that day: a file host, a YouTube upload, a news article, a screenshot.
 * The mapping here is what decides whether tapping a row starts a track or
 * opens a browser, so each host is spelled out.
 */
class UnreleasedAudioTest {

    @Test
    fun pillowsFilePagesBecomeTheirStreamingUrl() {
        val audio = audioLink("https://pillows.su/f/47bf0495be0f1af721cfb718834c48f3")
        assertEquals(
            UnreleasedAudio.File("https://api.pillows.su/api/get/47bf0495be0f1af721cfb718834c48f3"),
            audio,
        )
    }

    @Test
    fun pillowsApiUrlsAreAcceptedAsTheyAre() {
        assertEquals(
            UnreleasedAudio.File("https://api.pillows.su/api/get/abc123"),
            audioLink("https://api.pillows.su/api/get/abc123"),
        )
        assertEquals(
            UnreleasedAudio.File("https://api.pillows.su/api/get/abc123"),
            audioLink("https://pillows.su/api/download/abc123"),
        )
    }

    @Test
    fun pillowsSomethingElseIsNotAudio() {
        assertNull(audioLink("https://pillows.su/"))
        assertNull(audioLink("https://pillows.su/f/"))
        assertNull(audioLink("https://pillows.su/about"))
    }

    @Test
    fun youTubeLinksBecomeTheirVideoId() {
        assertEquals(
            UnreleasedAudio.YouTube("tPH7LFNtCys"),
            audioLink("https://www.youtube.com/watch?v=tPH7LFNtCys"),
        )
        assertEquals(
            UnreleasedAudio.YouTube("2UEfFTspAvo"),
            audioLink("https://youtu.be/2UEfFTspAvo?t=1306"),
        )
        // A watch URL with other parameters before `v` still names a video.
        assertEquals(
            UnreleasedAudio.YouTube("tPH7LFNtCys"),
            audioLink("https://music.youtube.com/watch?list=RDAMVM&v=tPH7LFNtCys"),
        )
    }

    @Test
    fun aYouTubeUrlWithoutAVideoIsNotAudio() {
        assertNull(audioLink("https://www.youtube.com/channel/UC123"))
        assertNull(audioLink("https://youtu.be/"))
        assertNull(audioLink("https://www.youtube.com/watch?v=short"))
    }

    @Test
    fun aDirectFileLinkIsPlayedAsItLies() {
        assertEquals(
            UnreleasedAudio.File("https://files.catbox.moe/abcdef.flac"),
            audioLink("https://files.catbox.moe/abcdef.flac"),
        )
        assertEquals(
            UnreleasedAudio.File("https://example.com/a/b.opus?token=1"),
            audioLink("https://example.com/a/b.opus?token=1"),
        )
    }

    @Test
    fun pixeldrainShareLinksBecomeTheFileApi() {
        assertEquals(
            UnreleasedAudio.File("https://pixeldrain.com/api/file/abc123?download"),
            audioLink("https://pixeldrain.com/u/abc123"),
        )
    }

    @Test
    fun articlesAndPicturesStayLinks() {
        assertNull(audioLink("https://www.complex.com/music/2019/07/kanye-west-go-getters-90s-chicago-rap-group-story"))
        assertNull(audioLink("https://i.ibb.co/Y4Spr3q1/Screenshot-20250722-174147-Chrome.jpg"))
        assertNull(audioLink("https://twitter.com/ComplexMusic/status/169163507533750272"))
        assertNull(audioLink("not a url"))
    }

    @Test
    fun theFirstPlayableLinkWins() {
        val track = track(
            links = listOf(
                "https://i.ibb.co/Y4Spr3q1/cover.jpg",
                "https://pillows.su/f/abc123",
                "https://youtu.be/2UEfFTspAvo",
            ),
        )
        assertEquals(
            UnreleasedAudio.File("https://api.pillows.su/api/get/abc123"),
            track.playableAudio(),
        )
    }

    @Test
    fun aRowWithoutAudioHasNoSong() {
        val track = track(links = listOf("https://www.complex.com/some-article"))
        assertNull(track.toSong("Kanye West"))
    }

    @Test
    fun aRowWithAudioBecomesAQueueSong() {
        val song = track(
            title = "Hell Of A Life [V2]",
            length = "5:31",
            era = "My Beautiful Dark Twisted Fantasy",
            eraCover = "https://example.com/mbdtf.jpg",
            links = listOf("https://pillows.su/f/abc123"),
        ).toSong("Kanye West")

        assertEquals("https://api.pillows.su/api/get/abc123", song?.videoId)
        assertEquals("Hell Of A Life [V2]", song?.title)
        assertEquals("Kanye West", song?.artist)
        assertEquals("5:31", song?.durationText)
        assertEquals("My Beautiful Dark Twisted Fantasy", song?.albumName)
        assertEquals("https://example.com/mbdtf.jpg", song?.thumbnailUrl)
        assertEquals(UNRELEASED_PLAYBACK_SOURCE, song?.playbackSource)
    }

    @Test
    fun aRuntimeTheSheetDoesNotStateIsNotADuration() {
        assertEquals(null, track(length = "N/A").toSong("Kanye West")?.durationText)
        assertEquals(null, track(length = "?:??").toSong("Kanye West")?.durationText)
        assertEquals(null, track(length = null).toSong("Kanye West")?.durationText)
    }

    @Test
    fun aTrackMatchesItsTitleItsCreditsAndItsEra() {
        val track = track(
            title = "Hell Of A Life [V2]",
            credits = listOf("(feat. Nicki Minaj)"),
            era = "My Beautiful Dark Twisted Fantasy",
        )
        assertTrue(track.matches("hell of a life"))
        assertTrue(track.matches("HELL"))
        assertTrue(track.matches("nicki"))
        assertTrue(track.matches("twisted fantasy"))
        assertFalse(track.matches("heaven and hell"))
        assertFalse(track.matches("   "))
    }

    private fun track(
        title: String = "10 in a Benz",
        credits: List<String> = emptyList(),
        length: String? = "4:14",
        era: String? = null,
        eraCover: String? = null,
        links: List<String> = emptyList(),
    ) = UnreleasedTrack(
        title = title,
        credits = credits,
        notes = null,
        length = length,
        leakDate = null,
        type = null,
        availableLength = "Full",
        quality = "High Quality",
        links = links,
        era = era,
        eraCover = eraCover,
    )
}
