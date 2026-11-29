package com.music.bitchord.ui.player

import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import com.music.bitchord.playback.PlaybackPosition
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * [watchBestPartHeardWhilePlaying], the app root's watcher, with no player
 * screen composed at all: the player was closed before the crossing, so only
 * this one sees it, and the pill must stay down when the player reopens.
 */
class BestPartHeardWhilePlayingTest {

    @Test
    fun aBestPartHeardWhileThePlayerIsClosedStaysHeard() = runBlocking {
        val playing = mutableStateOf<String?>("best-root")
        val position = PlaybackPosition()
        bestPartTrackChanged("best-root")
        // The pill found the target while the player was open, at 60 s.
        rememberBestPartTarget("best-root", 60_000L)
        position.report(30_000L)
        Snapshot.sendApplyNotifications()

        val watcher = launch { watchBestPartHeardWhilePlaying({ playing.value }, position) }
        try {
            delay(50)
            assertFalse(isBestPartHeard("best-root"), "still ahead when the player closes")

            // Listened through the best part with the player closed.
            position.report(61_000L)
            Snapshot.sendApplyNotifications()
            withTimeout(3_000) { while (!isBestPartHeard("best-root")) { Snapshot.sendApplyNotifications(); delay(10) } }

            // On to 90 s, then the player reopens and the listener seeks back to 5 s.
            position.report(90_000L)
            position.report(5_000L)
            Snapshot.sendApplyNotifications()
            delay(50)
            assertTrue(isBestPartHeard("best-root"), "the pill stays down after the crossing it missed")
        } finally {
            watcher.cancel()
        }
    }

    /**
     * The idle cost, counted as playhead reads over a minute of the player's
     * 500 ms updates (120 of them): none with no target for the track, none
     * once heard, and one per update only while a target is pending.
     */
    @Test
    fun theWatcherReadsThePlayheadOnlyWhileATargetIsPending() = runBlocking {
        suspend fun readsOverAMinute(id: String, arrange: () -> Unit): Int {
            val position = PlaybackPosition()
            var reads = 0
            bestPartTrackChanged(id)
            arrange()
            position.report(10_000L)
            Snapshot.sendApplyNotifications()
            val watcher = launch {
                watchBestPartHeardWhilePlaying({ id }) { reads++; position.positionMs }
            }
            try {
                delay(50)
                reads = 0
                repeat(120) { tick ->
                    position.report(10_000L + 500L * (tick + 1))
                    Snapshot.sendApplyNotifications()
                    delay(2)
                }
                delay(50)
            } finally {
                watcher.cancel()
            }
            println("BEST_PART_READS_PER_MINUTE[$id]=$reads")
            return reads
        }

        val noTarget = readsOverAMinute("idle-none") { }
        val heard = readsOverAMinute("idle-heard") {
            rememberBestPartTarget("idle-heard", 200_000L)
            markBestPartHeard("idle-heard")
        }
        val pending = readsOverAMinute("idle-pending") { rememberBestPartTarget("idle-pending", 200_000L) }

        assertTrue(noTarget == 0, "no target: $noTarget reads")
        assertTrue(heard == 0, "heard: $heard reads")
        assertTrue(pending in 60..121, "pending: $pending reads")
    }
}
