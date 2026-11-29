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
        assertFalse(BestParts.settles(BestPartStart.Source.HEATMAP, heatAnswered = false))
    }

    @Test
    fun `an answered curve or chorus is kept`() {
        assertTrue(BestParts.settles(BestPartStart.Source.HEATMAP, heatAnswered = true))
        assertTrue(BestParts.settles(BestPartStart.Source.LYRICS, heatAnswered = true))
    }

    @Test
    fun `a chorus picked without the curve is not kept`() {
        assertFalse(BestParts.settles(BestPartStart.Source.LYRICS, heatAnswered = false))
    }
}
