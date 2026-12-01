package com.music.bitchord

import com.music.bitchord.data.LocalMediaRepository
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.settings.LocalMusicSort
import com.music.bitchord.ui.screens.effectiveLibrarySort
import com.music.bitchord.ui.screens.sortedForLibrary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Local Music's Track number sort, and the tags it reads. */
class LocalTrackNumberSortTest {

    private fun song(id: String, title: String, album: String? = "Album", track: Int? = null, disc: Int? = null) =
        Song(
            videoId = id,
            title = title,
            artist = "Artist",
            thumbnailUrl = null,
            albumName = album,
            trackNumber = track,
            discNumber = disc,
        )

    @Test
    fun mediaStoreUnpacksDiscPrefix() {
        assertEquals(3, LocalMediaRepository.trackNumberFromMediaStore(3))
        assertEquals(3, LocalMediaRepository.trackNumberFromMediaStore(1003))
        assertEquals(1, LocalMediaRepository.trackNumberFromMediaStore(2001))
        assertNull(LocalMediaRepository.trackNumberFromMediaStore(0))
        assertNull(LocalMediaRepository.trackNumberFromMediaStore(-1))
        assertNull(LocalMediaRepository.trackNumberFromMediaStore(null))
        assertNull(LocalMediaRepository.discNumberFromMediaStore(3))
        assertEquals(1, LocalMediaRepository.discNumberFromMediaStore(1003))
        assertEquals(2, LocalMediaRepository.discNumberFromMediaStore(2001))
    }

    @Test
    fun tagParsesHeadOfTotal() {
        assertEquals(3, LocalMediaRepository.numberFromTag("3"))
        assertEquals(3, LocalMediaRepository.numberFromTag("3/12"))
        assertEquals(7, LocalMediaRepository.numberFromTag(" 7 / 10 "))
        assertNull(LocalMediaRepository.numberFromTag(null))
        assertNull(LocalMediaRepository.numberFromTag("abc"))
        assertNull(LocalMediaRepository.numberFromTag("0"))
    }

    @Test
    fun sortsEachAlbumByDiscThenTrack() {
        val songs = listOf(
            song("b2", "A", album = "B", track = 2),
            song("a-d2t1", "Z", track = 1, disc = 2),
            song("a-t2", "Y", track = 2, disc = 1),
            song("b1", "B", album = "b", track = 1),
            song("a-t1", "X", track = 1),
        )
        assertEquals(
            listOf("a-t1", "a-t2", "a-d2t1", "b1", "b2"),
            songs.sortedForLibrary(LocalMusicSort.TRACK_NUMBER).map { it.videoId },
        )
    }

    @Test
    fun untaggedRowsFollowTheTaggedOnesAndNoAlbumGoesLast() {
        val songs = listOf(
            song("none", "A", album = null, track = 1),
            song("untagged", "B"),
            song("t1", "C", track = 1),
        )
        assertEquals(
            listOf("t1", "untagged", "none"),
            songs.sortedForLibrary(LocalMusicSort.TRACK_NUMBER).map { it.videoId },
        )
    }

    @Test
    fun twoReleasesSharingANameDoNotInterleave() {
        fun at(id: String, folder: String, track: Int) =
            song(id, id, album = "Greatest Hits", track = track).copy(localPath = "/music/$folder/$id.mp3")
        val songs = listOf(at("a1", "A", 1), at("b1", "B", 1), at("a2", "A", 2), at("b2", "B", 2))
        assertEquals(
            listOf("a1", "a2", "b1", "b2"),
            songs.sortedForLibrary(LocalMusicSort.TRACK_NUMBER).map { it.videoId },
        )
    }

    @Test
    fun anUntaggedTrackGoesAfterTaggedOnesAcrossDiscs() {
        // MediaStore 1000 and 2001: (disc 1, no track) and (disc 2, track 1).
        val songs = listOf(song("untagged", "U", disc = 1), song("d2t1", "T", track = 1, disc = 2))
        assertEquals(
            listOf("d2t1", "untagged"),
            songs.sortedForLibrary(LocalMusicSort.TRACK_NUMBER).map { it.videoId },
        )
    }

    @Test
    fun unnumberedTracksSortByTitleRegardlessOfDisc() {
        // MediaStore 1001, 1000 and 2000: T (disc 1, track 1), Z (disc 1, none), A (disc 2, none).
        val songs = listOf(
            song("z", "Z", disc = 1),
            song("a", "A", disc = 2),
            song("t", "T", track = 1, disc = 1),
        )
        assertEquals(
            listOf("t", "a", "z"),
            songs.sortedForLibrary(LocalMusicSort.TRACK_NUMBER).map { it.videoId },
        )
    }

    @Test
    fun discsInTheirOwnFoldersSortAsOneReleaseByDisc() {
        fun at(id: String, disc: Int, track: Int, folder: String) =
            song(id, id, track = track, disc = disc).copy(localPath = "/music/Album/$folder/$id.mp3")
        // "Disc 10" sorts before "Disc 2" as a folder name; by disc it comes last.
        val songs = listOf(at("d10t1", 10, 1, "Disc 10"), at("d2t1", 2, 1, "Disc 2"), at("d1t1", 1, 1, "CD1"))
        assertEquals(
            listOf("d1t1", "d2t1", "d10t1"),
            songs.sortedForLibrary(LocalMusicSort.TRACK_NUMBER).map { it.videoId },
        )
    }

    @Test
    fun discFoldersOrderDiscsWhenTheTagsHaveNone() {
        fun at(id: String, track: Int, folder: String) =
            song(id, id, track = track).copy(localPath = "/music/Album/$folder/$id.mp3")
        val songs = listOf(at("cd2t1", 1, "CD2"), at("cd1t2", 2, "CD1"), at("cd2t2", 2, "CD2"), at("cd1t1", 1, "CD1"))
        assertEquals(
            listOf("cd1t1", "cd1t2", "cd2t1", "cd2t2"),
            songs.sortedForLibrary(LocalMusicSort.TRACK_NUMBER).map { it.videoId },
        )
    }

    @Test
    fun trackNumberFallsBackToTitleWhenNoTagsAreShown() {
        assertEquals(LocalMusicSort.TITLE_ASC, effectiveLibrarySort(LocalMusicSort.TRACK_NUMBER, hasTrackNumbers = false))
        assertEquals(LocalMusicSort.TRACK_NUMBER, effectiveLibrarySort(LocalMusicSort.TRACK_NUMBER, hasTrackNumbers = true))
        assertEquals(LocalMusicSort.DATE_ADDED, effectiveLibrarySort(LocalMusicSort.DATE_ADDED, hasTrackNumbers = false))
    }

    @Test
    fun songsCarryingTheirFolderKeepCdFoldersApart() {
        fun at(id: String, track: Int, folder: String) =
            song(id, id, track = track).copy(localPath = "Music/BitChord/Album/$folder/$id.mp3")
        val songs = listOf(at("cd2t1", 1, "CD2"), at("cd1t1", 1, "CD1"), at("cd2t2", 2, "CD2"), at("cd1t2", 2, "CD1"))
        assertEquals(
            listOf("cd1t1", "cd1t2", "cd2t1", "cd2t2"),
            songs.sortedForLibrary(LocalMusicSort.TRACK_NUMBER).map { it.videoId },
        )
    }
}
