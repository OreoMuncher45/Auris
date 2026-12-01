package com.music.bitchord.ui.player

import androidx.compose.foundation.lazy.LazyListState
import com.music.bitchord.data.model.Song
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A drag ends with the gesture that started it, even after its held row changed key. */
class QueueDragGestureTest {
    private fun song(id: String, entry: String? = null) =
        Song(videoId = id, title = id, artist = "", thumbnailUrl = null, queueEntryId = entry)

    @Test
    fun releasingTheOriginalHandleEndsADragWhoseEntrylessRowTookAnotherKey() {
        // [now, A1, B, A2]: entry-less A1 is dragged past A2.
        val before = listOf(song("now", "e0"), song("a"), song("b", "eB"), song("a"))
        val beforeTracks = splitQueue(before, 0)
        val active = ArrayList<Boolean>()
        val drag = QueueDrag(LazyListState()).apply {
            tracks = beforeTracks
            onActiveChange = { active += it }
            follow(beforeTracks)
        }
        val a1 = beforeTracks.context.first { it.timelineIndex == 1 }
        drag.begin(a1, QueueSection.CONTEXT, offset = 0, size = 10)
        drag.stepSent(a1, 1, 3)
        // The move lands: [now, B, A2, A1]. A1 is now the second copy and carries its key.
        val after = splitQueue(listOf(before[0], before[2], before[3], before[1]), 0)
        drag.tracks = after
        drag.follow(after)
        val heldNow = assertNotNull(drag.held)
        assertEquals(3, heldNow.timelineIndex)
        assertTrue(heldNow.key != a1.key)

        // The old key is no longer the held row's: ending by it does nothing (the held-row path).
        drag.end(a1.key)
        assertNotNull(drag.held)
        // Another row's gesture ending, or that row leaving the list, does not end it either.
        val bKey = after.context.first { it.song.videoId == "b" }.key
        drag.release(bKey)
        drag.leave(bKey)
        assertNotNull(drag.held)

        // The handle the finger went down on lets go: the drag ends.
        assertTrue(drag.startedOn(a1.key))
        drag.release(a1.key)
        assertNull(drag.held)
        assertFalse(drag.startedOn(a1.key))
        assertEquals(listOf(true, false), active)

        // An old handle's late release never ends a newer drag.
        val b = after.context.first { it.song.videoId == "b" }
        drag.begin(b, QueueSection.CONTEXT, offset = 0, size = 10)
        drag.release(a1.key)
        assertEquals(b.key, drag.held?.key)
    }
}
