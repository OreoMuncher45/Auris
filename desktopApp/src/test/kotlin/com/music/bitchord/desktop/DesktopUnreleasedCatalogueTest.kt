package com.music.bitchord.desktop

import com.music.bitchord.data.unreleased.UnreleasedSavedTrack
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The desktop's stored catalogue of unreleased tracks.
 *
 * The rows are written as one JSON document on the device, so what is read
 * back has to be what was written: the id the player uses, the sheet the row
 * came from, and the rest.
 */
class DesktopUnreleasedCatalogueTest {

    private val entry = UnreleasedSavedTrack(
        id = "https://api.pillows.su/api/get/abc123",
        title = "Hell Of A Life [V2]",
        artist = "Kanye West",
        tracker = "Copy of Suzy Tracker WE LOVE MILO",
        trackerId = "12nGHPPh5dVTfLuBLVQYzC3QgPxKfvp-jgCoNccvEasM",
        era = "My Beautiful Dark Twisted Fantasy",
        coverUrl = "https://example.com/cover.jpg",
        durationText = "5:31",
        savedAt = 1_700_000_000_000L,
    )

    @Test
    fun whatIsWrittenIsWhatIsReadBack() {
        val read = DesktopUnreleasedCatalogue.decode(
            DesktopUnreleasedCatalogue.encode(listOf(entry)),
        )

        assertEquals(1, read.size)
        assertEquals(entry, read.first())
    }

    @Test
    fun anEmptyStoreIsAnEmptyCatalogue() {
        assertTrue(DesktopUnreleasedCatalogue.decode("").isEmpty())
        assertTrue(DesktopUnreleasedCatalogue.decode("not json").isEmpty())
    }
}
