package com.music.bitchord.data.unreleased

import com.music.bitchord.data.model.Song
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The listener's own catalogue of unreleased tracks.
 *
 * The rules, with no storage behind them: what keeping a track does, what
 * keeping it twice does, and what is kept with it. The device's copy of this
 * list is the app's store, which reads and writes the same thing.
 */
class UnreleasedCatalogueTest {

    private val catalogue = UnreleasedCatalogue()

    private fun song(
        id: String = "https://api.pillows.su/api/get/abc123",
        title: String = "Hell Of A Life [V2]",
        artist: String = "Kanye West",
    ) = Song(
        videoId = id,
        title = title,
        artist = artist,
        thumbnailUrl = "https://example.com/cover.jpg",
        durationText = "5:31",
        albumName = "My Beautiful Dark Twisted Fantasy",
        playbackSource = UNRELEASED_PLAYBACK_SOURCE,
    )

    @Test
    fun keepingATrackPutsItInTheCatalogue() {
        val saved = catalogue.toggle(song())

        assertTrue(saved)
        assertEquals(1, catalogue.entries.value.size)
        val entry = catalogue.entries.value.first()
        assertEquals("Hell Of A Life [V2]", entry.title)
        assertEquals("Kanye West", entry.artist)
        assertEquals("https://example.com/cover.jpg", entry.coverUrl)
        assertEquals("5:31", entry.durationText)
        assertEquals("My Beautiful Dark Twisted Fantasy", entry.era)
    }

    @Test
    fun keepingTheSameTrackTwiceTakesItBackOut() {
        catalogue.toggle(song())
        val second = catalogue.toggle(song())

        assertFalse(second)
        assertTrue(catalogue.entries.value.isEmpty())
    }

    @Test
    fun removingATrackTakesItOut() {
        catalogue.toggle(song())
        val removed = catalogue.toggle(song())

        assertFalse(removed)
        assertTrue(catalogue.entries.value.isEmpty())
    }

    @Test
    fun theSheetTheRowCameFromIsKeptWithIt() {
        UnreleasedSongs.register(
            "https://api.pillows.su/api/get/abc123",
            UnreleasedSongMeta(
                tracker = "Copy of Suzy Tracker WE LOVE MILO",
                trackerId = "12nGHPPh5dVTfLuBLVQYzC3QgPxKfvp-jgCoNccvEasM",
                era = "My Beautiful Dark Twisted Fantasy",
            ),
        )

        catalogue.toggle(song())

        val entry = catalogue.entries.value.first()
        assertEquals("Copy of Suzy Tracker WE LOVE MILO", entry.tracker)
        assertEquals("12nGHPPh5dVTfLuBLVQYzC3QgPxKfvp-jgCoNccvEasM", entry.trackerId)
    }

    @Test
    fun theNewestRowComesFirst() {
        catalogue.toggle(song(id = "https://api.pillows.su/api/get/one", title = "One"))
        catalogue.toggle(song(id = "https://api.pillows.su/api/get/two", title = "Two"))

        assertEquals(listOf("Two", "One"), catalogue.entries.value.map { it.title })
    }
}
