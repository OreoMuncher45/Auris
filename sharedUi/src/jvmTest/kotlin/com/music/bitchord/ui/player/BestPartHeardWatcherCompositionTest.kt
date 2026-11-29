package com.music.bitchord.ui.player

import androidx.compose.runtime.AbstractApplier
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Composition
import androidx.compose.runtime.Recomposer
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
 * The composed [BestPartHeardWatcher], hosted the way the now-playing screen
 * hosts it while lyrics cover the artwork: the pill is not composed at all,
 * only the watcher. A crossing, Repeat One, and a second crossing on the new
 * play must each be seen by the one composition.
 */
class BestPartHeardWatcherCompositionTest {

    /** Nothing to draw: the watcher emits no nodes, only an effect. */
    private object NoNodes : AbstractApplier<Unit>(Unit) {
        override fun insertTopDown(index: Int, instance: Unit) = Unit
        override fun insertBottomUp(index: Int, instance: Unit) = Unit
        override fun remove(index: Int, count: Int) = Unit
        override fun move(from: Int, to: Int, count: Int) = Unit
        override fun onClear() = Unit
    }

    @Test
    fun theComposedWatcherSeesACrossingRepeatOneAndTheNextCrossingWithLyricsOpen() {
        val clock = BroadcastFrameClock()
        runBlocking(clock) {
            val recomposer = Recomposer(coroutineContext)
            val loop = launch { recomposer.runRecomposeAndApplyChanges() }
            var frame = 0L
            suspend fun settle() {
                repeat(5) {
                    Snapshot.sendApplyNotifications()
                    clock.sendFrame(frame)
                    frame += 16_000_000L
                    delay(5)
                }
            }
            suspend fun awaitHeard(heard: Boolean) =
                withTimeout(3_000) { while (isBestPartHeard("best-i") != heard) settle() }

            bestPartTrackChanged("best-i")
            rememberBestPartTarget("best-i", 60_000L)
            val position = PlaybackPosition()
            val composition = Composition(NoNodes, recomposer)
            // Lyrics open: the screen's watcher, no pill.
            composition.setContent { BestPartHeardWatcher("best-i", position) }
            try {
                settle()
                position.report(30_000L)
                settle()
                assertFalse(isBestPartHeard("best-i"), "still ahead")

                position.report(61_000L)
                awaitHeard(true)

                // Repeat One: the track starts over as a new play.
                position.report(0L)
                bestPartPlayedAgain("best-i")
                settle()
                assertFalse(isBestPartHeard("best-i"), "offered again on the repeat")

                // The second play's crossing, still with lyrics open.
                position.report(62_000L)
                awaitHeard(true)

                // A seek back within that play keeps it heard.
                position.report(5_000L)
                settle()
                assertTrue(isBestPartHeard("best-i"))
            } finally {
                composition.dispose()
                recomposer.cancel()
                loop.cancel()
            }
        }
    }
}
