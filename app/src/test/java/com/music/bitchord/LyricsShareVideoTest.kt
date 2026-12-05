package com.music.bitchord

import com.music.bitchord.ui.player.LyricsShareLine
import com.music.bitchord.ui.player.shareLinesWithInstrumentals
import com.music.bitchord.ui.player.shareTimeline
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The lyrics share video's clock: which stretches of the track play, and where
 * an instrumental break sits in the result. "Play instrumental breaks" is the
 * difference between cutting the break and playing it through — the marker row
 * is folded into the line before it by [shareLinesWithInstrumentals], and the
 * timeline then lays the two down as one stretch.
 */
class LyricsShareVideoTest {

    private fun line(start: Long, end: Long) =
        LyricsShareLine(text = "words", subText = null, startMs = start, endMs = end)

    private val gap = LyricsShareLine(text = "", subText = null, isGap = true, isInstrumental = true)

    /** Two sung lines with an instrumental break between them. */
    private val lines = listOf(line(1_000, 2_000), gap, line(5_000, 6_000))

    @Test fun withoutInstrumentalsTheBreakIsCut() {
        val timeline = requireNotNull(shareTimeline(lines))
        assertEquals(listOf(1_000L to 2_000L, 5_000L to 6_000L), timeline.segments)
        assertEquals(2_000L, timeline.durationMs)
    }

    @Test fun withInstrumentalsTheBreakIsPlayedThrough() {
        val played = shareLinesWithInstrumentals(lines, play = true)
        val timeline = requireNotNull(shareTimeline(played))
        assertEquals(listOf(1_000L to 6_000L), timeline.segments)
        assertEquals(5_000L, timeline.durationMs)
    }

    @Test fun theOutputClockMapsBackOntoTheTrack() {
        val timeline = requireNotNull(shareTimeline(lines))
        // The first second of the result is the first second of the first line.
        assertEquals(1_000L, timeline.trackMsAt(0))
        assertEquals(1_500L, timeline.trackMsAt(500_000))
        // Past the first stretch, the result is the second line.
        assertEquals(5_000L, timeline.trackMsAt(1_000_000))
    }

    @Test fun unsyncedLinesHaveNoTimeline() {
        val plain = LyricsShareLine(text = "words", subText = null)
        assertNull(shareTimeline(listOf(plain)))
        assertNull(shareTimeline(shareLinesWithInstrumentals(listOf(plain), play = true)))
    }
}
