package com.music.bitchord.ui.player

import com.music.bitchord.data.model.Song
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class QueueLateSwipeUndoTest {
    private val song = Song(videoId = "a", title = "a", artist = "", thumbnailUrl = null, queueEntryId = "e1")

    private fun editing(): Pair<QueueEditing, IntArray> {
        val removed = IntArray(1)
        val editing = QueueEditing()
        editing.onSwipeRemove = { _, s ->
            removed[0]++
            editing.undo = QueueUndoNotice(removed[0].toLong(), QueueUndoKind.RemovedOne(s.title)) { true }
            true
        }
        return editing to removed
    }

    @Test
    fun aSwipeLandingAfterTheQueueClosedRemovesTheRowButOffersNoUndo() {
        val (editing, removed) = editing()
        assertTrue(editing.removeBySwipe(2, song, stillOpen = false))
        assertEquals(1, removed[0])
        assertNull(editing.undo)
    }

    @Test
    fun aSwipeLandingWhileOpenKeepsItsUndo() {
        val (editing, _) = editing()
        assertTrue(editing.removeBySwipe(2, song, stillOpen = true))
        assertNotNull(editing.undo)
    }
}
