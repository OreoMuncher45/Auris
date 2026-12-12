package com.music.bitchord.data.unreleased

import com.music.bitchord.data.model.SearchResult
import com.music.bitchord.data.model.Song
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * When a query asks for tracks, and whose trackers it asks.
 *
 * The distinction is the whole cost of the feature: an artist search is a
 * directory lookup, a track search reads a sheet of ten thousand rows. The
 * wrong answer either wastes that read or answers "no artists" about a song.
 */
class UnreleasedSearchTest {

    private val kanye = UnreleasedArtist("Kanye West", "kanye", linksWork = true, updated = true, best = true)
    private val carti = UnreleasedArtist("Playboi Carti", "carti", linksWork = true, updated = true, best = false)

    @Test
    fun anArtistsOwnNameIsNotATrackSearch() {
        assertFalse(UnreleasedTrackSearch.readsTracks(listOf(kanye), "Kanye West"))
        assertFalse(UnreleasedTrackSearch.readsTracks(listOf(kanye), "kanye west"))
    }

    @Test
    fun aPartialArtistNameIsAnArtistSearch() {
        assertFalse(UnreleasedTrackSearch.readsTracks(listOf(kanye), "kanye"))
    }

    @Test
    fun aTrackTitleReadsTheTrackers() {
        assertTrue(UnreleasedTrackSearch.readsTracks(emptyList(), "Hell Of A Life"))
        assertTrue(UnreleasedTrackSearch.readsTracks(listOf(kanye), "Hell Of A Life"))
        // A title with no space in it still reads them when no artist answers.
        assertTrue(UnreleasedTrackSearch.readsTracks(emptyList(), "CARNIVAL"))
    }

    @Test
    fun youtubesBylineIsSplitIntoTheArtistsTheDirectoryFiles() {
        val rows = listOf(
            SearchResult.Track(song("Hell Of A Life", "Kanye West")),
            SearchResult.Track(song("Another One", "Kanye West, JAY-Z")),
            SearchResult.Track(song("A Third", "Someone Else feat. Kanye West")),
        )

        val names = UnreleasedTrackSearch.artistNames(rows)

        assertEquals(listOf("Kanye West", "JAY-Z", "Someone Else"), names)
        assertEquals(listOf("kanye"), names.mapNotNull { UnreleasedDirectory.match(listOf(kanye, carti), it)?.trackerId })
    }

    @Test
    fun nonSongRowsContributeNoArtist() {
        assertTrue(UnreleasedTrackSearch.artistNames(emptyList()).isEmpty())
    }

    private fun song(title: String, artist: String) = Song(
        videoId = title.filter { it.isLetterOrDigit() },
        title = title,
        artist = artist,
        thumbnailUrl = null,
    )
}
