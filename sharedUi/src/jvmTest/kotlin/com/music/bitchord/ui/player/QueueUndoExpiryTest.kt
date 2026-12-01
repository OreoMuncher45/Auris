package com.music.bitchord.ui.player

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertNull
import kotlin.test.assertSame

/** An Undo notice waits for its pending answer before it expires. */
@OptIn(ExperimentalCoroutinesApi::class)
class QueueUndoExpiryTest {

    @Test
    fun aNoticeWhoseUndoIsOutDoesNotExpireAndGetsAFullPeriodAfterTheAnswer() = runTest {
        val editing = QueueEditing()
        val notice = QueueUndoNotice(7L, QueueUndoKind.Cleared) { false }
        editing.undo = notice

        // Undo tapped near the deadline: the expiry is paused while it is out.
        editing.undoPending = 7L
        val paused = launch { editing.expireUndo(7L, pending = true) }
        advanceTimeBy(10_000)
        runCurrent()
        assertSame(notice, editing.undo)
        paused.cancel()

        // The answer left it up (a refused or partial restore): a new full period.
        editing.undoPending = null
        launch { editing.expireUndo(7L, pending = false) }
        advanceTimeBy(3_999)
        runCurrent()
        assertSame(notice, editing.undo)
        advanceTimeBy(2)
        runCurrent()
        assertNull(editing.undo)
    }

    @Test
    fun aTimerThatRunsOutWhileTheUndoIsOutLeavesTheNoticeUp() = runTest {
        val editing = QueueEditing()
        val notice = QueueUndoNotice(3L, QueueUndoKind.Cleared) { false }
        editing.undo = notice
        launch { editing.expireUndo(3L, pending = false) }
        advanceTimeBy(3_900)
        // Tapped just before the deadline, before the timer could be restarted.
        editing.undoPending = 3L
        advanceTimeBy(200)
        runCurrent()
        assertSame(notice, editing.undo)
    }
}
