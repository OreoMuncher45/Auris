package com.music.bitchord.playback

import com.music.bitchord.data.lyrics.LyricLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackLyricsTest {
    private val a = listOf(LyricLine(0, "first song", timed = true))
    private val b = listOf(LyricLine(0, "second song", timed = true))

    @Test
    fun aNewTracksLookupDropsThePreviousTracksLinesAtOnce() {
        val lyrics = TrackLyrics()
        lyrics.lookUp("A")
        lyrics.publish("A", a)
        // Track change: while B's lookup runs, A's lines are not shown at B's position.
        assertTrue(lyrics.lookUp("B"))
        assertNull(lyrics.lines)
        assertTrue(lyrics.publish("B", b))
        assertEquals(b, lyrics.lines)
    }

    @Test
    fun aRepeatedLookupForTheSameTrackKeepsItsLines() {
        val lyrics = TrackLyrics()
        lyrics.lookUp("A")
        lyrics.publish("A", a)
        assertFalse(lyrics.lookUp("A"))
        assertEquals(a, lyrics.lines)
    }

    @Test
    fun aLookupThatAnswersAfterTheTrackChangedPublishesNothing() {
        val lyrics = TrackLyrics()
        lyrics.lookUp("A")
        lyrics.lookUp("B")
        assertFalse(lyrics.publish("A", a))
        assertNull(lyrics.lines)
    }

    @Test
    fun clearingDropsTheLinesAndTheOwner() {
        val lyrics = TrackLyrics()
        lyrics.lookUp("A")
        lyrics.publish("A", a)
        lyrics.clear()
        assertNull(lyrics.lines)
        assertFalse(lyrics.publish("A", a))
        assertFalse(lyrics.lookUp("A"))
    }

    @Test
    fun plainUntimedLinesArePublishedAsNoLines() {
        // Every plain line starts at 0: followed by position, the last of
        // them would sit on the lock screen for the whole track.
        val lyrics = TrackLyrics()
        lyrics.lookUp("A")
        assertTrue(lyrics.publish("A", listOf(LyricLine(0, "verse"), LyricLine(0, "chorus"))))
        assertNull(lyrics.lines)
    }

    @Test
    fun timedLinesArePublished() {
        val timed = listOf(LyricLine(0, "intro", timed = true), LyricLine(12_000, "verse"))
        val lyrics = TrackLyrics()
        lyrics.lookUp("A")
        assertTrue(lyrics.publish("A", timed))
        assertEquals(timed, lyrics.lines)
    }
}
