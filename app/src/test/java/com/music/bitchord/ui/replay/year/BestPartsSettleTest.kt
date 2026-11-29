package com.music.bitchord.ui.replay.year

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
}
