package com.music.bitchord.ui.player

import com.music.bitchord.data.model.Song
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

class QueueSwipeStartTest {
    private val song = Song(videoId = "a", title = "a", artist = "", thumbnailUrl = null, queueEntryId = null)

    @Test
    fun aSwipeCaughtOnItsWayBackTakesTheRowAsItIsNowAndKeepsOnlyItsOffset() {
        // A short swipe on the row at index 2 springs back; meanwhile an earlier row leaves.
        val returning = SwipeMotion(QueueTrack(2, song, "context_a#0", copies = 1))
        returning.offset = 40f
        val now = QueueTrack(1, song, "context_a#0", copies = 1)
        val started = startSwipe(returning, now)
        assertSame(now, started.track)
        assertEquals(40f, started.offset)
    }

    @Test
    fun aCommittingOrOtherRowsMotionLeavesNothingBehind() {
        val now = QueueTrack(1, song, "context_a#0", copies = 1)
        val other = SwipeMotion(QueueTrack(3, song, "context_a#1", copies = 2)).apply { offset = 30f }
        assertEquals(0f, startSwipe(other, now).offset)
        val committing = SwipeMotion(now).apply { offset = 30f; committing = true }
        assertEquals(0f, startSwipe(committing, now).offset)
    }
}
