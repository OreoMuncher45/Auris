package com.music.bitchord.playback.loopmix

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import kotlin.math.floor

class LoopReleaseOnRoundedLoopTest {

    // The renderer's Deck::sampleAt, for the incoming deck (loop, then run on).
    private fun sampleAt(unwrapped: Long, start: Long, end: Long, releaseAt: Double): Long {
        val length = end - start
        if (unwrapped < end) return unwrapped
        return if (unwrapped < floor(releaseAt).toLong()) start + (unwrapped - start) % length
        else end + (unwrapped - floor(releaseAt).toLong())
    }

    private fun assertContinuousAcrossRelease(releaseAt: Double, start: Long, end: Long) {
        val r = floor(releaseAt).toLong()
        // The last looped sample is the loop's last, the first released one the sample after the loop.
        assertEquals(end - 1, sampleAt(r - 1, start, end, releaseAt))
        assertEquals(end, sampleAt(r, start, end, releaseAt))
    }

    @Test
    fun `a release eight exact loops on lands on the rounded loop's boundary`() {
        val exactStart = 100.4
        val exactEnd = 1100.7 // 1000.3 samples; rounded 100..1101, 1001
        val exactRelease = exactStart + 8 * (exactEnd - exactStart)
        val release = LoopMixSession.releaseOnRoundedLoop(exactStart, exactEnd, exactRelease, 100, 1101)
        assertEquals(100.0 + 8 * 1001, release, 1e-9)
        assertContinuousAcrossRelease(release, 100, 1101)
    }

    @Test
    fun `the exact release, taken over unchanged, cuts the last loop short`() {
        // What the session passed before: the renderer let go mid-wrap.
        val exactRelease = 100.4 + 8 * 1000.3
        val r = floor(exactRelease).toLong()
        assertNotEquals(1100L, sampleAt(r - 1, 100, 1101, exactRelease))
    }

    @Test
    fun `beat arithmetic a hair short of the boundary still releases on it`() {
        val exactStart = 0.25
        val exactEnd = 48_000.75
        val exactRelease = exactStart + 4 * (exactEnd - exactStart) - 1e-9
        val release = LoopMixSession.releaseOnRoundedLoop(exactStart, exactEnd, exactRelease, 0, 48_001)
        assertEquals(4.0 * 48_001, release, 1e-9)
        assertContinuousAcrossRelease(release, 0, 48_001)
    }

    @Test
    fun `a release part way through a loop keeps its phase on the rounded loop`() {
        val release = LoopMixSession.releaseOnRoundedLoop(0.0, 1000.0, 2500.0, 0, 1000)
        assertEquals(2500.0, release, 1e-9)
    }

    @Test
    fun `a first-loop release a hair short of the loop end lands on the rounded end`() {
        val exactStart = 100.4
        val exactEnd = 1100.7
        val release = LoopMixSession.releaseOnRoundedLoop(exactStart, exactEnd, exactEnd - 1e-9, 100, 1101)
        assertEquals(1101.0, release, 1e-9)
        assertContinuousAcrossRelease(release, 100, 1101)
    }

    @Test
    fun `a release before the loop ends is left alone`() {
        assertEquals(500.0, LoopMixSession.releaseOnRoundedLoop(0.0, 1000.0, 500.0, 0, 1000), 1e-9)
    }
}
