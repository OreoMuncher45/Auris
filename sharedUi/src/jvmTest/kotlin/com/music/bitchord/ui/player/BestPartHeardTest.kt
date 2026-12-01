package com.music.bitchord.ui.player

import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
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

    @Test
    fun aLockedPartyHidesThePillWithoutMarkingItHeard() {
        bestPartTrackChanged("best-d")
        assertFalse(bestPartOffered(found = true, ahead = true, heard = isBestPartHeard("best-d"), mixing = false, locked = true))
        assertFalse(isBestPartHeard("best-d"))
    }

    @Test
    fun liftingTheLockOffersItAgainWhileStillAhead() {
        bestPartTrackChanged("best-e")
        val heard = isBestPartHeard("best-e")
        assertFalse(bestPartOffered(found = true, ahead = true, heard = heard, mixing = false, locked = true))
        assertTrue(bestPartOffered(found = true, ahead = true, heard = heard, mixing = false, locked = false))
        // Played through while locked: heard, and gone for the rest of the track.
        markBestPartHeard("best-e")
        assertFalse(bestPartOffered(found = true, ahead = true, heard = isBestPartHeard("best-e"), mixing = false, locked = false))
    }

    @Test
    fun aTapDuringTheLockFadeOutIsRefused() {
        // Locked: no longer offered, but still composed while it fades out.
        assertFalse(bestPartOffered(found = true, ahead = true, heard = false, mixing = false, locked = true))
        assertFalse(bestPartTappable(interactive = true, locked = true))
        assertTrue(bestPartTappable(interactive = true, locked = false))
        assertFalse(bestPartTappable(interactive = false, locked = false))
    }

    /**
     * The crossing is marked from the playhead alone, not by the pill, which
     * leaves composition under a panel: a natural crossing heard with lyrics
     * open still puts the pill away.
     */
    @Test
    fun aCrossingMadeWhileThePillIsAwayStillCountsAsHeard() {
        bestPartTrackChanged("best-p")
        rememberBestPartTarget("best-p", 60_000L)
        bestPartPositionAt("best-p", 30_000L)
        assertFalse(isBestPartHeard("best-p"), "still ahead")
        bestPartPositionAt("best-p", 61_000L)
        assertTrue(isBestPartHeard("best-p"), "crossed")
    }

    @Test
    fun aSkipPastTheBestPartIsNotAHearing() {
        bestPartTrackChanged("best-q")
        rememberBestPartTarget("best-q", 60_000L)
        bestPartPositionAt("best-q", 200_000L)
        assertFalse(isBestPartHeard("best-q"))
    }

    @Test
    fun repeatOneOffersTheBestPartAgainButASeekBackDoesNot() {
        bestPartTrackChanged("best-r")
        markBestPartHeard("best-r")
        // A seek back is the same play: same track reported, still heard.
        bestPartTrackChanged("best-r")
        assertTrue(isBestPartHeard("best-r"))
        // Repeat One starts a new play of the same track.
        bestPartPlayedAgain("best-r")
        assertFalse(isBestPartHeard("best-r"))
    }

    @Test
    fun aTapWhileTheTransportIsLockedNeitherSeeksNorHidesThePill() {
        bestPartTrackChanged("best-s")
        val seeks = mutableListOf<Long>()
        assertFalse(bestPartTapped("best-s", 60_000L, locked = true, onSeek = { seeks += it }))
        assertTrue(seeks.isEmpty())
        assertFalse(isBestPartHeard("best-s"))
        assertTrue(bestPartTapped("best-s", 60_000L, locked = false, onSeek = { seeks += it }))
        assertEquals(listOf(60_000L), seeks)
        assertTrue(isBestPartHeard("best-s"))
    }

    /**
     * The watcher as the screen runs it, across Repeat One with the player left
     * open: the second play's crossing is marked too, and a seek back after it
     * does not bring the pill back.
     */
    @Test
    fun theWatcherRearmsForEachRepeatedPlay() = runBlocking {
        bestPartTrackChanged("best-h")
        val position = mutableStateOf(0L)
        fun at(ms: Long) {
            position.value = ms
            Snapshot.sendApplyNotifications()
        }
        val watcher = launch(Dispatchers.Default) { watchBestPartHeard("best-h", 60_000L) { position.value } }
        try {
            at(61_000L)
            awaitHeard("best-h", true)
            // Repeat One: the track starts over, a new play of the same item.
            at(0L)
            bestPartPlayedAgain("best-h")
            Snapshot.sendApplyNotifications()
            at(10_000L)
            delay(50)
            assertFalse(isBestPartHeard("best-h"), "offered again on the new play")
            at(62_000L)
            awaitHeard("best-h", true)
            // A seek back within that play keeps it heard.
            at(5_000L)
            delay(50)
            assertTrue(isBestPartHeard("best-h"))
        } finally {
            watcher.cancel()
        }
    }

    private suspend fun awaitHeard(id: String, heard: Boolean) {
        withTimeout(2_000) { while (isBestPartHeard(id) != heard) delay(10) }
    }

    @Test
    fun theLandscapePillTakesNoTapsOnceDockingHasFadedItOut() {
        assertFalse(dockedPillTakesTaps(0f), "faded out with the stats layer")
        assertTrue(dockedPillTakesTaps(0.4f), "still visible while fading")
        assertTrue(dockedPillTakesTaps(1f))
    }

    @Test
    fun thePillTakesNoTapsOnceItStartsFadingOut() {
        assertTrue(bestPartPillShown(hasTarget = true, ahead = true, heard = false, mixing = false))
        // Each of these starts the exit fade, so the still-drawn pill must not seek.
        assertFalse(bestPartPillShown(hasTarget = true, ahead = false, heard = false, mixing = false), "passed")
        assertFalse(bestPartPillShown(hasTarget = true, ahead = true, heard = true, mixing = false), "heard")
        assertFalse(bestPartPillShown(hasTarget = true, ahead = true, heard = false, mixing = true), "mixing")
        assertFalse(bestPartPillShown(hasTarget = false, ahead = true, heard = false, mixing = false), "no target")
    }

    @Test
    fun thePortraitPillTakesNoTapsUnderAPanelOrWhileCollapsing() {
        assertTrue(portraitPillTakesTaps(chromeAlpha = 1f, dockFade = 1f, panelUp = false, collapsing = false))
        assertFalse(portraitPillTakesTaps(chromeAlpha = 0f, dockFade = 1f, panelUp = false, collapsing = false), "chrome hidden")
        assertFalse(portraitPillTakesTaps(chromeAlpha = 1f, dockFade = 1f, panelUp = true, collapsing = false), "panel up")
        assertFalse(portraitPillTakesTaps(chromeAlpha = 1f, dockFade = 1f, panelUp = false, collapsing = true), "collapsing")
    }

    /**
     * Docking keeps the portrait pill composed at a near-invisible alpha floor.
     * With no Spotify canvas the chrome alpha stays 1, so the dock's fade has
     * to stop the taps itself, as it does in landscape.
     */
    @Test
    fun thePortraitPillTakesNoTapsOnceDockingHasFadedItOut() {
        assertFalse(portraitPillTakesTaps(chromeAlpha = 1f, dockFade = 0f, panelUp = false, collapsing = false), "docked")
        assertTrue(portraitPillTakesTaps(chromeAlpha = 1f, dockFade = 0.4f, panelUp = false, collapsing = false), "still fading")
    }

    @Test
    fun aTapWhileLockedDoesNothingAndATapWhileShownSeeks() {
        bestPartTrackChanged("best-t")
        val seeks = mutableListOf<Long>()
        val shown = bestPartOffered(found = true, ahead = true, heard = false, mixing = false, locked = false)
        // Locked: the pill takes no tap, and a tap that got through would neither seek nor mark it heard.
        assertFalse(bestPartTappable(interactive = shown, locked = true))
        assertFalse(bestPartTapped("best-t", 60_000L, locked = true, onSeek = { seeks += it }))
        assertTrue(seeks.isEmpty())
        // Shown and unlocked: it takes the tap, which seeks.
        assertTrue(bestPartTappable(interactive = shown, locked = false))
        assertTrue(bestPartTapped("best-t", 60_000L, locked = false, onSeek = { seeks += it }))
        assertEquals(listOf(60_000L), seeks)
    }
}
