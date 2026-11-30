package com.music.bitchord.ui.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AutoMixRevealClockTest {
    @Test
    fun theClockStopsOnceSamplesStopArriving() {
        val sampled = 1_000_000_000L
        // Playing: the next sample is due within ~30 ms, well inside the idle span.
        assertFalse(AutoMixRevealClock.stale(sampled, sampled + 40_000_000L))
        // Paused mid-reveal: no new sample, so the frames stop.
        assertTrue(AutoMixRevealClock.stale(sampled, sampled + 300_000_000L))
        // No sample time at all (off-device): never counted stale.
        assertFalse(AutoMixRevealClock.stale(0L, Long.MAX_VALUE))
    }

    @Test
    fun aFrameTimeOnAnotherClockFallsBackToNanoTime() {
        val system = 50_000_000_000L
        // Same base, a few ms apart: the frame time is used as-is.
        assertEquals(system - 8_000_000L, AutoMixRevealClock.sameClock(system - 8_000_000L, system))
        // A different base (seconds apart): the nanoTime sample is used instead.
        assertEquals(system, AutoMixRevealClock.sameClock(3_000_000_000L, system))
        assertEquals(system, AutoMixRevealClock.sameClock(system + 5_000_000_000L, system))
    }
}
