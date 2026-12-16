package com.music.bitchord.data.unreleased

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * A saved tracker row, and what is remembered about it.
 *
 * A row is a sheet entry: a title, a credit, an era, and a link to a file
 * somebody else hosts. Keeping one keeps the row — and the sheet it came
 * from, without which "Hell Of A Life [V2]" means nothing later.
 */
class UnreleasedSavedTest {

    @Test
    fun aSavedRowPlaysAsAnOrdinarySong() {
        val song = UnreleasedSavedTrack(
            id = "https://api.pillows.su/api/get/abc123",
            title = "Hell Of A Life [V2]",
            artist = "Kanye West",
            tracker = "Copy of Suzy Tracker WE LOVE MILO",
            era = "My Beautiful Dark Twisted Fantasy",
            coverUrl = "https://example.com/cover.jpg",
            durationText = "5:31",
        ).toSong()

        assertEquals("https://api.pillows.su/api/get/abc123", song.videoId)
        assertEquals("Hell Of A Life [V2]", song.title)
        assertEquals("Kanye West", song.artist)
        assertEquals("5:31", song.durationText)
        assertEquals("My Beautiful Dark Twisted Fantasy", song.albumName)
        assertEquals("https://example.com/cover.jpg", song.thumbnailUrl)
        assertEquals(UNRELEASED_PLAYBACK_SOURCE, song.playbackSource)
    }

    @Test
    fun aTrackMadeOfATrackerRowRemembersItsSheet() {
        val track = UnreleasedTrack(
            title = "Hell Of A Life [V2]",
            credits = emptyList(),
            notes = null,
            length = "5:31",
            leakDate = null,
            type = null,
            availableLength = "Full",
            quality = "High Quality",
            links = listOf("https://pillows.su/f/abc123"),
            era = "My Beautiful Dark Twisted Fantasy",
            eraCover = null,
        )

        val song = track.toSong(
            artist = "Kanye West",
            tracker = "Copy of Suzy Tracker WE LOVE MILO",
            trackerId = "12nGHPPh5dVTfLuBLVQYzC3QgPxKfvp-jgCoNccvEasM",
        )

        assertNotNull(song)
        val meta = UnreleasedSongs.metaFor(song.videoId)
        assertNotNull(meta)
        assertEquals("Copy of Suzy Tracker WE LOVE MILO", meta.tracker)
        assertEquals("12nGHPPh5dVTfLuBLVQYzC3QgPxKfvp-jgCoNccvEasM", meta.trackerId)
        // With no cover on the row, the artist's own portrait stands in, so
        // the player and the saved catalogue have something to draw.
        assertEquals(UnreleasedDirectory.imageUrlFor("Kanye West"), song.thumbnailUrl)
    }

    @Test
    fun aTrackThatIsNotKnownSaysNothing() {
        assertNull(UnreleasedSongs.metaFor("nothing-known"))
    }
}
