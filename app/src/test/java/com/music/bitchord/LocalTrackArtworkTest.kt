package com.music.bitchord

import com.music.bitchord.data.LocalArtworkFallback
import com.music.bitchord.data.LocalMediaRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LocalTrackArtworkTest {

    @Test
    fun artwork_isReadOffTheTrackItself() {
        assertEquals(
            "content://media/external/audio/media/2787/albumart",
            LocalMediaRepository.trackArtworkUrl("content://media/external/audio/media/2787"),
        )
    }

    @Test
    fun tracksOfOneUntaggedFolder_keepTheirOwnCovers() {
        // Both of these sit in MediaStore's catch-all "Music" album; each still
        // has to point at its own picture rather than the album's one.
        assertNotEquals(
            LocalMediaRepository.trackArtworkUrl("content://media/external/audio/media/2787"),
            LocalMediaRepository.trackArtworkUrl("content://media/external/audio/media/2799"),
        )
    }

    @Test
    fun aTracksOwnCoverUrl_namesTheTrackItIsFor() {
        val track = "content://media/external/audio/media/2787"
        assertEquals(track, LocalMediaRepository.trackOfArtworkUrl(LocalMediaRepository.trackArtworkUrl(track)))
    }

    @Test
    fun otherCoverUrls_areNotTakenForATracksOwn() {
        assertNull(LocalMediaRepository.trackOfArtworkUrl("content://media/external/audio/albumart/12"))
        assertNull(LocalMediaRepository.trackOfArtworkUrl("https://i.ytimg.com/vi/abc/hqdefault.jpg"))
        assertNull(LocalMediaRepository.trackOfArtworkUrl("content://media/external/audio/media/x/albumart"))
        assertNull(LocalMediaRepository.trackOfArtworkUrl("content://com.example/audio/media/1/albumart"))
    }

    @Test
    fun theAlbumFallback_isTheAlbumCoverOnTheTracksVolume() {
        assertEquals(
            "content://media/external/audio/albumart/42",
            LocalMediaRepository.albumArtworkUrl("content://media/external/audio/media/2787", 42),
        )
        assertEquals(
            "content://media/external_primary/audio/albumart/42",
            LocalMediaRepository.albumArtworkUrl("content://media/external_primary/audio/media/2787", 42),
        )
    }

    @Test
    fun aTrackWithNoAlbum_hasNoFallback() {
        assertNull(LocalMediaRepository.albumArtworkUrl("content://media/external/audio/media/2787", 0))
    }

    @Test
    fun anAlbumLookup_answersTheAlbumCover() {
        assertEquals(
            "content://media/external/audio/albumart/42",
            LocalArtworkFallback.answerOf("content://media/external/audio/media/2787", Result.success(42L)),
        )
    }

    @Test
    fun aLookupThatFoundNoAlbum_isRememberedAsNone() {
        val track = "content://media/external/audio/media/2787"
        assertEquals(LocalArtworkFallback.NONE, LocalArtworkFallback.answerOf(track, Result.success(0L)))
        assertEquals(LocalArtworkFallback.NONE, LocalArtworkFallback.answerOf(track, Result.success(null)))
    }

    @Test
    fun aLookupThatFailed_isNoAnswer() {
        // Not NONE: a failed query is asked again, not cached as "no album".
        assertNull(
            LocalArtworkFallback.answerOf(
                "content://media/external/audio/media/2787",
                Result.failure(SecurityException("provider unavailable")),
            ),
        )
    }
}
