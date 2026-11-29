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
}
