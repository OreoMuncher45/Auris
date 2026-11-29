package com.music.bitchord.ui.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class BestPartHeardTest {
    @Test
    fun hearingATracksBestPartDoesNotHideItsPillTheNextTimeItPlays() {
        bestPartTrackChanged("best-a")
        markBestPartHeard("best-a")
        assertTrue(isBestPartHeard("best-a"))
        // A track with no best part of its own never writes the value.
        bestPartTrackChanged("best-b")
        bestPartTrackChanged("best-a")
        assertFalse(isBestPartHeard("best-a"))
    }

    @Test
    fun theSameTrackStaysHeardWhileItPlays() {
        bestPartTrackChanged("best-c")
        markBestPartHeard("best-c")
        bestPartTrackChanged("best-c")
        assertTrue(isBestPartHeard("best-c"))
    }

    /**
     * The crossing is marked from the playhead alone, not by the pill, which
     * leaves composition under a panel: a natural crossing heard with lyrics
     * open still puts the pill away.
     */
    @Test
    fun aCrossingMadeWhileThePillIsAwayStillCountsAsHeard() {
        bestPartTrackChanged("best-d")
        rememberBestPartTarget("best-d", 60_000L)
        bestPartPositionAt("best-d", 30_000L)
        assertFalse(isBestPartHeard("best-d"), "still ahead")
        bestPartPositionAt("best-d", 61_000L)
        assertTrue(isBestPartHeard("best-d"), "crossed")
    }

    @Test
    fun aSkipPastTheBestPartIsNotAHearing() {
        bestPartTrackChanged("best-e")
        rememberBestPartTarget("best-e", 60_000L)
        bestPartPositionAt("best-e", 200_000L)
        assertFalse(isBestPartHeard("best-e"))
    }

    @Test
    fun repeatOneOffersTheBestPartAgainButASeekBackDoesNot() {
        bestPartTrackChanged("best-f")
        markBestPartHeard("best-f")
        // A seek back is the same play: same track reported, still heard.
        bestPartTrackChanged("best-f")
        assertTrue(isBestPartHeard("best-f"))
        // Repeat One starts a new play of the same track.
        bestPartPlayedAgain("best-f")
        assertFalse(isBestPartHeard("best-f"))
    }

    @Test
    fun aTapWhileTheTransportIsLockedNeitherSeeksNorHidesThePill() {
        bestPartTrackChanged("best-g")
        val seeks = mutableListOf<Long>()
        assertFalse(bestPartTapped("best-g", 60_000L, locked = true, onSeek = { seeks += it }))
        assertTrue(seeks.isEmpty())
        assertFalse(isBestPartHeard("best-g"))
        assertTrue(bestPartTapped("best-g", 60_000L, locked = false, onSeek = { seeks += it }))
        assertEquals(listOf(60_000L), seeks)
        assertTrue(isBestPartHeard("best-g"))
    }
}
