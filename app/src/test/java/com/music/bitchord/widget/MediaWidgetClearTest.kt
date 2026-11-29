package com.music.bitchord.widget

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The tile and widgets stop showing the last track once the queue is empty. */
class MediaWidgetClearTest {

    @Test
    fun `an empty queue clears a shown track`() {
        assertTrue(MediaWidgetSnapshot.shouldClear(hasCurrentItem = false, queuedItems = 0, shownHasTrack = true))
    }

    @Test
    fun `a playlist being swapped in keeps what is shown`() {
        assertFalse(MediaWidgetSnapshot.shouldClear(hasCurrentItem = false, queuedItems = 12, shownHasTrack = true))
    }

    @Test
    fun `nothing to clear writes nothing`() {
        assertFalse(MediaWidgetSnapshot.shouldClear(hasCurrentItem = false, queuedItems = 0, shownHasTrack = false))
        assertFalse(MediaWidgetSnapshot.shouldClear(hasCurrentItem = true, queuedItems = 0, shownHasTrack = true))
    }
}
