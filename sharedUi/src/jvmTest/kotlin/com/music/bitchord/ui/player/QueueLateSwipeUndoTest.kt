package com.music.bitchord.ui.player

import com.music.bitchord.data.model.Song
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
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

    @Test
    fun aSwipeReleasedBeforeACloseOffersNoUndoEvenIfTheQueueReopensBeforeItLands() {
        // Released in opening 0; the queue closed (opening 1) and is open again.
        assertFalse(swipeUndoBelongsHere(open = true, releasedIn = 0, opening = 1))
        assertFalse(swipeUndoBelongsHere(open = false, releasedIn = 0, opening = 0))
        assertTrue(swipeUndoBelongsHere(open = true, releasedIn = 1, opening = 1))
        val (editing, _) = editing()
        editing.removeBySwipe(2, song, stillOpen = swipeUndoBelongsHere(open = true, releasedIn = 0, opening = 1))
        assertNull(editing.undo)
    }

    @Test
    fun aSwipeReleasedBeforeTheQueueLeftCompositionOffersNoUndoWhenItLandsAfter() {
        // Released in opening 0 with the queue open; leaving composition ends that opening.
        val openings = intArrayOf(0)
        val releasedIn = openings[0]
        openings[0]++
        val (editing, removed) = editing()
        editing.removeBySwipe(2, song, stillOpen = swipeUndoBelongsHere(open = true, releasedIn = releasedIn, opening = openings[0]))
        assertEquals(1, removed[0])
        assertNull(editing.undo)
    }

    @Test
    fun aLateSwipeLeavesANewerUndoNoticeInPlace() {
        val (editing, removed) = editing()
        val clear = QueueUndoNotice(99L, QueueUndoKind.RemovedOne("cleared")) { true }
        editing.undo = clear
        assertTrue(editing.removeBySwipe(2, song, stillOpen = false))
        assertEquals(1, removed[0])
        assertTrue(editing.undo === clear)
    }

    @Test
    fun aSwipeInItsOwnOpeningStillReplacesTheNotice() {
        val (editing, _) = editing()
        val clear = QueueUndoNotice(99L, QueueUndoKind.RemovedOne("cleared")) { true }
        editing.undo = clear
        assertTrue(editing.removeBySwipe(2, song, stillOpen = true))
        assertNotNull(editing.undo)
        assertFalse(editing.undo === clear)
    }

    @Test
    fun rowsStartNoSwipeUntilTheQueueOpeningHasCommitted() {
        // The sleeve drag shows the queue while it is not yet open.
        assertFalse(queueSwipesEnabled(hasEditing = true, controlsLocked = false, selecting = false, holdingRow = false, open = false))
        assertTrue(queueSwipesEnabled(hasEditing = true, controlsLocked = false, selecting = false, holdingRow = false, open = true))
        assertFalse(queueSwipesEnabled(hasEditing = false, controlsLocked = false, selecting = false, holdingRow = false, open = true))
        assertFalse(queueSwipesEnabled(hasEditing = true, controlsLocked = true, selecting = false, holdingRow = false, open = true))
        assertFalse(queueSwipesEnabled(hasEditing = true, controlsLocked = false, selecting = true, holdingRow = false, open = true))
        assertFalse(queueSwipesEnabled(hasEditing = true, controlsLocked = false, selecting = false, holdingRow = true, open = true))
    }

    @Test
    fun aReleasedSwipeStillCommitsAfterTheQueueClosed() {
        // Closing ends the start gate, not a swipe already released.
        assertFalse(queueSwipesEnabled(hasEditing = true, controlsLocked = false, selecting = false, holdingRow = false, open = false))
        assertTrue(queueSwipeMayCommit(hasEditing = true, controlsLocked = false))
        // The host lock and a missing host still refuse it.
        assertFalse(queueSwipeMayCommit(hasEditing = true, controlsLocked = true))
        assertFalse(queueSwipeMayCommit(hasEditing = false, controlsLocked = false))
        // The edit lands, only without an Undo.
        val (editing, removed) = editing()
        assertTrue(editing.removeBySwipe(2, song, stillOpen = swipeUndoBelongsHere(open = false, releasedIn = 0, opening = 1)))
        assertEquals(1, removed[0])
        assertNull(editing.undo)
    }
}
