package com.music.bitchord.ui.player

import com.music.bitchord.data.model.Song
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class QueueEntrylessCopiesTest {
    private fun song(id: String, entry: String? = null) =
        Song(videoId = id, title = id, artist = "", thumbnailUrl = null, queueEntryId = entry)

    @Test
    fun aKeyedCopyLeavingDoesNotHandAnEntrylessRowsKeyToAnotherCopy() {
        // [Now, keyed-A, X, bare-A1, bare-A2]; the swipe started on bare-A1.
        val before = splitQueue(listOf(song("now", "e0"), song("a", "eA"), song("x", "eX"), song("a"), song("a")), 0)
        val swiped = before.context.first { it.timelineIndex == 3 }
        // keyed-A leaves: bare-A2 moves to bare-A1's index.
        val after = splitQueue(listOf(song("now", "e0"), song("x", "eX"), song("a"), song("a")), 0)
        val sameKey = after.context.firstOrNull { it.key == swiped.key }
        // The key now sits on the row at index 2, which is not the row the swipe began on.
        assertEquals(2, sameKey?.timelineIndex)
        // Either nothing holds the key any more, or what holds it is not the swiped row.
        assertFalse(sameKey != null && sameEntrylessRow(swiped, sameKey))
        // And bare-A2, now at index 3, is never taken for bare-A1.
        val bareA2 = after.context.first { it.timelineIndex == 3 }
        assertFalse(bareA2.key == swiped.key && sameEntrylessRow(swiped, bareA2))
    }

    @Test
    fun anEntrylessRowsTargetNamesWhichCopyItIs() {
        val tracks = splitQueue(listOf(song("now", "e0"), song("a"), song("a")), 0)
        assertEquals(listOf(0, 1), tracks.context.map { it.toTarget().occurrence })
        val keyed = splitQueue(listOf(song("now", "e0"), song("a", "eA")), 0)
        assertEquals(null, keyed.context.single().toTarget().occurrence)
    }
}
