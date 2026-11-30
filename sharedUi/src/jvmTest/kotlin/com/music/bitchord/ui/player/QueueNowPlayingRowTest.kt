package com.music.bitchord.ui.player

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class QueueNowPlayingRowTest {
    @Test
    fun aHostWithoutExtendedEditingKeepsTheCurrentSongRow() {
        assertTrue(listsNowPlaying(hasExtendedEditing = false, hasNowPlaying = true))
    }

    @Test
    fun aHostWithExtendedEditingLeavesItToThePlayer() {
        assertFalse(listsNowPlaying(hasExtendedEditing = true, hasNowPlaying = true))
    }

    @Test
    fun noCurrentSongNoRow() {
        assertFalse(listsNowPlaying(hasExtendedEditing = false, hasNowPlaying = false))
    }
}
