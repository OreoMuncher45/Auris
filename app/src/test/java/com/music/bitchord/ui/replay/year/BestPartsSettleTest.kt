package com.music.bitchord.ui.replay.year

import com.music.bitchord.data.model.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A pick is kept for the rest of the process only once the curve request has
 * answered. A stale curve returned because its refresh failed is used for this
 * call but must be asked for again, so restored connectivity brings a refresh.
 */
class BestPartsSettleTest {

    @Test
    fun `a stale curve whose refresh failed is not kept`() {
        assertFalse(BestParts.settles(BestPartStart.Source.HEATMAP, heatAnswered = false, lengthKnown = true))
    }

    @Test
    fun `an answered curve or chorus is kept`() {
        assertTrue(BestParts.settles(BestPartStart.Source.HEATMAP, heatAnswered = true, lengthKnown = true))
        assertTrue(BestParts.settles(BestPartStart.Source.LYRICS, heatAnswered = true, lengthKnown = true))
    }

    @Test
    fun `a chorus picked without the curve is not kept`() {
        assertFalse(BestParts.settles(BestPartStart.Source.LYRICS, heatAnswered = false, lengthKnown = true))
    }

    /**
     * With no length the 30 s tail can't be excluded, so a chorus near the end
     * may be picked. Kept, it would be served to a later call that knows the
     * track is 120 s long.
     */
    @Test
    fun `a pick made without the track's length is not kept`() {
        assertFalse(BestParts.settles(BestPartStart.Source.LYRICS, heatAnswered = true, lengthKnown = false))
        assertFalse(BestParts.settles(BestPartStart.Source.HEATMAP, heatAnswered = true, lengthKnown = false))
    }

    /**
     * A start kept from a call that knew a longer length must not be served
     * to one that knows the track is shorter, where it would fall in the tail.
     */
    @Test
    fun `a kept start is reused only outside the new length's tail`() {
        val kept = BestPartStart(100_000, BestPartStart.Source.HEATMAP)
        assertTrue(BestParts.fits(kept, durationMs = 0))
        assertTrue(BestParts.fits(kept, durationMs = 130_000))
        assertTrue(BestParts.fits(kept, durationMs = 200_000))
        assertFalse(BestParts.fits(kept, durationMs = 120_000))
    }

    /**
     * With no length from the caller, the song's own "2:00" still holds a
     * kept 100 s start out of the last half minute.
     */
    @Test
    fun `the song's own length checks a kept start when the caller has none`() {
        val song = Song(videoId = "abcdefghijk", title = "t", artist = "a", thumbnailUrl = null, durationText = "2:00")
        assertEquals(120_000L, BestParts.knownLength(song, durationMs = 0))
        assertEquals(200_000L, BestParts.knownLength(song, durationMs = 200_000))
        assertEquals(0L, BestParts.knownLength(song.copy(durationText = null), durationMs = 0))
        assertFalse(BestParts.fits(BestPartStart(100_000, BestPartStart.Source.HEATMAP), BestParts.knownLength(song, 0)))
    }

    /** A fresh pick for a track under a minute is the zero fallback, so a kept start is too. */
    @Test
    fun `a kept start is not reused for a track too short to have a best part`() {
        val kept = BestPartStart(9_750, BestPartStart.Source.LYRICS)
        assertFalse(BestParts.fits(kept, durationMs = 50_000))
        assertTrue(BestParts.fits(kept, durationMs = BestPart.MIN_SONG_MS))
    }
}
