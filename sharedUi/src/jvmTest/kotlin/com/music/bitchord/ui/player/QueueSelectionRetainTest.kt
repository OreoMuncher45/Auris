package com.music.bitchord.ui.player

import com.music.bitchord.data.model.Song
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** A tick on a row without an entry id stays with that row, not its key. */
class QueueSelectionRetainTest {

    private fun song(id: String, entry: String? = null) =
        Song(videoId = id, title = id, artist = "a", thumbnailUrl = null, queueEntryId = entry)

    @Test
    fun aTickOnAnEntryLessCopyIsDroppedWhenAnEarlierCopyLeaves() {
        val selection = QueueSelectionState()
        selection.start()
        // Two copies of "x" with no entry ids: keys x#0 and x#1. The second is ticked.
        val second = QueueTrack(5, song("x"), "c_x#1")
        selection.toggle(second)
        // The first copy leaves; the old second copy is now x#0 at index 4,
        // and a third copy further down takes over the key x#1.
        selection.retain(listOf(QueueTrack(4, song("x"), "c_x#0"), QueueTrack(8, song("x"), "c_x#1")))
        assertTrue(selection.keys.isEmpty(), "the tick did not move to the copy below")
    }

    @Test
    fun aTickOnARowWithAnEntryIdSurvivesAMove() {
        val selection = QueueSelectionState()
        selection.start()
        selection.toggle(QueueTrack(5, song("x", "e1"), "c_e1"))
        val moved = QueueTrack(2, song("x", "e1"), "c_e1")
        selection.retain(listOf(moved))
        assertEquals(1, selection.keys.size)
        assertTrue(selection.isTicked(moved))
    }

    @Test
    fun aTickStaysWithAnEntryThatMovesFromContextToNextInQueue() {
        val selection = QueueSelectionState()
        selection.start()
        selection.toggle(QueueTrack(3, song("x", "e1"), "context_e1"))
        // Same entry, now in Next in queue: a different layout key.
        val moved = QueueTrack(1, song("x", "e1"), "user_e1")
        selection.retain(listOf(moved))
        assertTrue(selection.isTicked(moved))
        assertEquals(listOf(moved), selection.selected(listOf(moved)))
    }

    @Test
    fun aTickOnAnEntrylessCopyEndsWhenTheQueueChangesEvenIfEveryCopyLooksTheSame() {
        // [Now, A1, A2, A3], no entry ids; A2 ticked.
        val selection = QueueSelectionState()
        selection.start()
        val before = splitQueue(listOf(song("now", "e0"), song("a"), song("a"), song("a")), 0)
        selection.toggle(before.context[1])
        // A1 leaves and A4 is added: A3 now has A2's key, place and copy count.
        val after = splitQueue(listOf(song("now", "e0"), song("a"), song("a"), song("a")), 0)
        assertEquals(before.context[1].key, after.context[1].key)
        assertTrue(selection.selected(after.context).isEmpty())
        selection.retain(after.context)
        assertTrue(selection.keys.isEmpty())
        // Within one state of the queue the tick holds.
        selection.toggle(after.context[1])
        assertEquals(listOf(after.context[1]), selection.selected(after.context))
    }

    @Test
    fun aTickDoesNotPassToALaterCopyThatTakesBothItsKeyAndItsPlace() {
        // [Now, A1, A2, A3], no entry ids; A2 ticked.
        val selection = QueueSelectionState()
        selection.start()
        selection.toggle(QueueTrack(2, song("a"), "c_a#1", copies = 3))
        // A1 leaves: A3 is now a#1 at index 2, the ticked row's key and place.
        val after = listOf(QueueTrack(1, song("a"), "c_a#0", copies = 2), QueueTrack(2, song("a"), "c_a#1", copies = 2))
        // Bulk actions see no tick even before retain has run...
        assertTrue(selection.selected(after).isEmpty())
        // ...and retain drops it.
        selection.retain(after)
        assertTrue(selection.keys.isEmpty())
    }

    @Test
    fun aPartialPlayNextKeepsTheEntrylessRowItLeftBehindTickedForTheRetry() {
        // [Now, B, X, A]: X and entry-less A ticked; Play next moves X and stops before A.
        val selection = QueueSelectionState()
        selection.start()
        val before = splitQueue(listOf(song("now", "e0"), song("b", "eB"), song("x", "eX"), song("a")), 0)
        val x = before.context.first { it.song.videoId == "x" }
        val a = before.context.first { it.song.videoId == "a" }
        selection.toggle(x)
        selection.toggle(a)
        selection.narrow(listOf(a.toTarget()))
        // The queue the move left: [Now, X (queued), B, A]. A is read from a new snapshot.
        val moved = listOf(song("now", "e0"), song("x", "eX").copy(queueTier = com.music.bitchord.data.model.QueueTier.USER_QUEUE), song("b", "eB"), song("a"))
        val after = splitQueue(moved, 0)
        val rows = after.user + after.context
        selection.retain(rows)
        val aAfter = after.context.first { it.song.videoId == "a" }
        assertEquals(listOf(aAfter), selection.selected(rows))
        assertTrue(selection.isTicked(aAfter))
        // Re-pinned there: a later change to the queue is checked as strictly as before.
        val changed = splitQueue(moved + song("a"), 0)
        selection.retain(changed.user + changed.context)
        assertTrue(selection.keys.isEmpty())
    }
}
