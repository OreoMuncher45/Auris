package com.music.bitchord

import com.music.bitchord.data.MonotonicClock
import com.music.bitchord.data.sources.SourceResolver
import com.music.bitchord.data.sources.SourceStream
import com.music.bitchord.data.sources.StreamFormat
import com.music.bitchord.data.sources.StreamRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A capped request (the analyser's light read) holds an answer to its ceiling. */
class StreamCeilingTest {

    private val capped = StreamRequest.Capped(192)

    private fun stream(codec: String, kbps: Int?) = SourceStream("https://x", format = StreamFormat(codec = codec, kbps = kbps))

    @Test
    fun aLossyAnswerAtOrUnderTheCapFits() {
        assertTrue(SourceResolver.withinCeiling(stream("opus", 160), capped))
        assertTrue(SourceResolver.withinCeiling(stream("aac", 192), capped))
    }

    @Test
    fun aRateAboveTheCapDoesNot() {
        // What JioSaavn hands back whatever is asked for.
        assertFalse(SourceResolver.withinCeiling(stream("aac", 320), capped))
    }

    @Test
    fun aLosslessAnswerNeverFitsACap() {
        assertFalse(SourceResolver.withinCeiling(stream("flac", null), capped))
    }

    @Test
    fun anUncappedRequestHasNoCeilingToBreak() {
        assertTrue(SourceResolver.withinCeiling(stream("flac", null), StreamRequest.Lossless))
        assertTrue(SourceResolver.withinCeiling(stream("aac", 320), StreamRequest.Best))
    }

    @Test
    fun theFallbackSearchFitsInsideTheCallersDeadline() {
        val previous = MonotonicClock.nowMs
        MonotonicClock.nowMs = { 1_000_000L }
        try {
            // Plenty of time left: the fallback's own 20 s bound.
            assertEquals(20_000L, SourceResolver.fallbackWaitMs(1_000_000L + 120_000L))
            // The pinned answer came 110 s into a 120 s resolve: 8 s, ending 2 s before the deadline.
            assertEquals(8_000L, SourceResolver.fallbackWaitMs(1_000_000L + 10_000L))
            // Inside the margin: the held answer goes back at once.
            assertTrue(SourceResolver.fallbackWaitMs(1_000_000L + 1_000L) <= 0L)
            // No deadline: no limit beyond the fallback's own.
            assertEquals(20_000L, SourceResolver.fallbackWaitMs(Long.MAX_VALUE))
            assertEquals(Long.MAX_VALUE, SourceResolver.timeLeft(Long.MAX_VALUE))
        } finally {
            MonotonicClock.nowMs = previous
        }
    }
}
