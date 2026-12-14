package com.music.bitchord.data.unreleased

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.music.bitchord.data.model.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The listener's own catalogue of unreleased tracks.
 *
 * A tracker row is somebody else's sheet, read over the network. Keeping one
 * means writing the row to the device with the sheet it came from, so it can
 * be found again without the tracker being read a second time — and taking it
 * back out has to leave nothing behind.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class UnreleasedCatalogueTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Before
    fun clear() {
        UnreleasedCatalogue.init(context)
        UnreleasedCatalogue.clear()
    }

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
        val saved = UnreleasedCatalogue.toggle(song())

        assertTrue(saved)
        assertEquals(1, UnreleasedCatalogue.entries.value.size)
        val entry = UnreleasedCatalogue.entries.value.first()
        assertEquals("Hell Of A Life [V2]", entry.title)
        assertEquals("Kanye West", entry.artist)
        assertEquals("https://example.com/cover.jpg", entry.coverUrl)
        assertEquals("5:31", entry.durationText)
        assertEquals("My Beautiful Dark Twisted Fantasy", entry.era)
    }

    @Test
    fun keepingTheSameTrackTwiceKeepsOneRow() {
        UnreleasedCatalogue.toggle(song())
        val second = UnreleasedCatalogue.toggle(song())

        assertFalse(second)
        assertEquals(1, UnreleasedCatalogue.entries.value.size)
    }

    @Test
    fun removingATrackTakesItOut() {
        UnreleasedCatalogue.toggle(song())
        val removed = UnreleasedCatalogue.toggle(song())

        assertFalse(removed)
        assertTrue(UnreleasedCatalogue.entries.value.isEmpty())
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

        UnreleasedCatalogue.toggle(song())

        val entry = UnreleasedCatalogue.entries.value.first()
        assertEquals("Copy of Suzy Tracker WE LOVE MILO", entry.tracker)
        assertEquals("12nGHPPh5dVTfLuBLVQYzC3QgPxKfvp-jgCoNccvEasM", entry.trackerId)
    }

    @Test
    fun theCatalogueSurvivesTheAppStartingAgain() {
        UnreleasedCatalogue.toggle(song())

        // The store reads its rows off the device when it starts, so a second
        // read has to find what the first one wrote.
        UnreleasedCatalogue.init(context)

        assertEquals(1, UnreleasedCatalogue.entries.value.size)
        assertEquals("Hell Of A Life [V2]", UnreleasedCatalogue.entries.value.first().title)
    }
}
