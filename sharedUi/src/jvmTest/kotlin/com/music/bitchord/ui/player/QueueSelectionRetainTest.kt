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
        selection.retain(listOf(QueueTrack(2, song("x", "e1"), "c_e1")))
        assertEquals(setOf("c_e1"), selection.keys.toSet())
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
}
