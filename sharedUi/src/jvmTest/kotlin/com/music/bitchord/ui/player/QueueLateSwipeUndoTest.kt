package com.music.bitchord.ui.player

import com.music.bitchord.data.model.Song
import com.music.bitchord.playback.QueueEditGate
import com.music.bitchord.playback.QueueEdits
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The queue screen's side of [QueueEditGate]: the swipe start gate, the lock
 * transition, and a drag's held row following its own steps.
 */
class QueueLateSwipeUndoTest {
    private fun song(id: String, entry: String? = "e-$id") =
        Song(videoId = id, title = id, artist = "", thumbnailUrl = null, queueEntryId = entry)

    @Test
    fun rowsStartNoSwipeUntilTheQueueOpeningHasCommitted() {
        // The sleeve drag shows the queue while it is not yet open.
        assertFalse(queueSwipesEnabled(hasEditing = true, controlsLocked = false, selecting = false, holdingRow = false, open = false))
        assertTrue(queueSwipesEnabled(hasEditing = true, controlsLocked = false, selecting = false, holdingRow = false, open = true))
        assertFalse(queueSwipesEnabled(hasEditing = false, controlsLocked = false, selecting = false, holdingRow = false, open = true))
        assertFalse(queueSwipesEnabled(hasEditing = true, controlsLocked = true, selecting = false, holdingRow = false, open = true))
        assertFalse(queueSwipesEnabled(hasEditing = true, controlsLocked = false, selecting = true, holdingRow = false, open = true))
        assertFalse(queueSwipesEnabled(hasEditing = true, controlsLocked = false, selecting = false, holdingRow = true, open = true))
    }

    @Test
    fun theSwipeStartGateIsTheGatesRowThree() {
        for (locked in listOf(false, true)) for (editing in listOf(false, true)) for (open in listOf(false, true)) {
            for (selecting in listOf(false, true)) for (holding in listOf(false, true)) {
                val gate = QueueEditGate.verdict(
                    QueueEditGate.SwipeStart(),
                    QueueEditGate.Ctx(
                        locked = locked, extendedEditing = editing, phase = queuePhase(open),
                        selecting = selecting, holding = holding,
                    ),
                )
                assertEquals(gate is QueueEditGate.Apply, queueSwipesEnabled(editing, locked, selecting, holding, open))
            }
        }
    }

    @Test
    fun aReleasedSwipeStillCommitsAfterTheQueueClosedWithoutAnUndo() {
        // Closing ends the start gate, not a swipe already released: the gate
        // applies it (row 12) and offers no Undo of its own.
        assertTrue(queueSwipeMayCommit(hasEditing = true, controlsLocked = false))
        assertFalse(queueSwipeMayCommit(hasEditing = true, controlsLocked = true))
        val verdict = QueueEditGate.verdict(
            QueueEditGate.SwipeCommit(QueueEditGate.Dir.REMOVE, QueueEdits.Target(2, song("a")), releasedIn = 0, lockEpochAtStart = 0),
            QueueEditGate.Ctx(phase = QueueEditGate.Phase.CLOSED, opening = 1),
        )
        assertEquals(QueueEditGate.UndoEffect.KEEP_EXISTING, (verdict as QueueEditGate.Apply).undo)
    }

    @Test
    fun lockOnWithdrawsTheNoticeEndsTheSelectionAndMovesTheEpoch() {
        val editing = QueueEditing()
        val selection = QueueSelectionState().apply { start() }
        editing.selection = selection
        editing.undo = QueueUndoNotice(1L, QueueUndoKind.Cleared) { true }
        val before = editing.lockEpoch
        editing.onLockChanged(true)
        assertNull(editing.undo)
        assertFalse(selection.active)
        assertEquals(before + 1, editing.lockEpoch)
        // Lock off: only the epoch moves, so a swipe started before is stale (row 2).
        editing.undo = QueueUndoNotice(2L, QueueUndoKind.Cleared) { true }
        editing.onLockChanged(false)
        assertEquals(2L, editing.undo?.id)
        assertEquals(before + 2, editing.lockEpoch)
    }

    @Test
    fun theSelectionVersionMovesWithEveryChangeAndNarrowKeepsTheRest() {
        val selection = QueueSelectionState()
        val tracks = splitQueue(listOf(song("now"), song("a"), song("b"), song("c")), 0)
        selection.start()
        val v0 = selection.version
        tracks.context.forEach(selection::toggle)
        assertTrue(selection.version > v0)
        val v1 = selection.version
        selection.narrow(listOf(tracks.context[2].toTarget()))
        assertTrue(selection.version > v1)
        assertEquals(setOf("e:e-c"), selection.keys.toSet())
    }

    @Test
    fun twoConsecutiveMovesOfAnEntrylessRowAreFollowed() {
        val a = song("a", entry = null)
        val q0 = listOf(song("now"), song("x"), a, song("y"))
        val q1 = listOf(song("now"), a, song("x"), song("y"))
        assertTrue(followsOwnMove(q0, from = 2, to = 1, after = q1))
        // The second step from where the first left it.
        val q1b = listOf(song("now"), song("x"), a, song("y"))
        assertTrue(followsOwnMove(q1, from = 1, to = 2, after = q1b))
        // A move that was not the one sent is not followed.
        assertFalse(followsOwnMove(q1, from = 1, to = 3, after = q1b))
    }

    @Test
    fun anUnrelatedMutationMidDragLetsGoOfAnEntrylessRow() {
        val a = song("a", entry = null)
        val q0 = listOf(song("now"), song("x"), a)
        // AutoPlay appended alongside the step: not the step alone.
        val q1 = listOf(song("now"), a, song("x"), song("auto"))
        assertFalse(followsOwnMove(q0, from = 2, to = 1, after = q1))
        // And the gate refuses the held row once it no longer resolves (row 6).
        val verdict = QueueEditGate.verdict(
            QueueEditGate.DragMove(QueueEdits.Target(2, a), QueueEdits.Target(1, song("x")), toInHeldSection = true),
            QueueEditGate.Ctx(holding = true, resolve = { if (it.song.queueEntryId == null) null else it.index }, eligible = { it > 0 }),
        )
        assertEquals(QueueEditGate.RefuseGesture, verdict)
    }

    @Test
    fun anEntrylessDuplicateReplacedAtTheSameIndexIsNotTheRowTheScreenDrew() {
        val a1 = song("a", entry = null)
        val drawn = splitQueue(listOf(song("now"), a1, song("b")), 0).context[0]
        // The copy removed and an equal copy put back at the same place: a new queue.
        val live = splitQueue(listOf(song("now"), song("a", entry = null), song("b")), 0).context[0]
        assertEquals(drawn.key, live.key)
        assertFalse(sameEntrylessRow(drawn, live))
        // Its target names the queue it was drawn from.
        assertEquals(QueueEdits.queueVersionOf(listOf(song("now"), a1, song("b"))), drawn.toTarget().queueVersion)
    }
}
