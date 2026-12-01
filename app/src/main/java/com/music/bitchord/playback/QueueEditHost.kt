package com.music.bitchord.playback

import android.os.Bundle
import androidx.media3.common.Player
import androidx.media3.session.SessionResult
import com.google.common.util.concurrent.ListenableFuture
import com.music.bitchord.data.model.Song
import com.music.bitchord.ui.player.QueueEditing
import com.music.bitchord.ui.player.QueueUndoKind
import com.music.bitchord.ui.player.QueueUndoNotice
import java.util.concurrent.Executor

/**
 * The app's side of [QueueEditing]: every queue edit the screen asks for is
 * decided here by [QueueEditGate.verdict], against one [QueueEditGate.Ctx]
 * snapshot taken on the main thread, and carried out by the service
 * ([ACTION_QUEUE_EDIT]). What its answer says was done — never the
 * controller's masked timeline — goes through [QueueEditGate.outcome] to the
 * Undo notice and the selection, compare-and-act against the generation the
 * edit started in.
 *
 * Plain, so tests can drive it with a real player and a direct [send].
 */
class QueueEditHost(
    private val editing: QueueEditing,
    /** The controller (or, in tests, a player) the screen reads the queue from. */
    private val player: () -> Player?,
    /** Sends a request to the service; null when there is no controller. */
    private val send: (Bundle) -> ListenableFuture<SessionResult>?,
    private val locked: () -> Boolean,
    private val inParty: () -> Boolean,
    private val swipeToPlayNext: () -> Boolean,
    private val onRefusedByHost: () -> Unit,
    private val onQueueFull: () -> Unit,
    /** Where answers are handled: the main thread. */
    private val executor: Executor,
    private val newNoticeId: () -> Long = System::nanoTime,
) {
    /** [QueueEditGate.Ctx] now, from the controller's queue and the screen's state. */
    fun ctx(undoSupported: Boolean = true): QueueEditGate.Ctx {
        val c = player()
        val ui = editing.ui()
        val count = c?.mediaItemCount ?: 0
        val current = c?.currentMediaItemIndex ?: 0
        val notice = editing.undo
        // Read once per edit, and only when a target asks: the live queue as songs.
        var live: List<Song>? = null
        fun live(): List<Song> = live ?: List(count) { c!!.getMediaItemAt(it).toSong() }.also { live = it }
        return QueueEditGate.Ctx(
            locked = locked(),
            lockEpoch = editing.lockEpoch,
            phase = ui.phase,
            opening = ui.opening,
            selecting = ui.selecting,
            holding = ui.holding,
            extendedEditing = true,
            undoSupported = undoSupported,
            inParty = inParty(),
            upcoming = (count - (current + 1)).coerceAtLeast(0),
            playerEmpty = c == null || count == 0,
            currentNoticeId = notice?.id,
            noticeBelongs = { notice?.removal?.let { r -> c?.removalBelongs(r) } ?: true },
            restoreInserts = { notice?.removal?.let { r -> c?.restoreInserts(r) } ?: 0 },
            resolve = { t ->
                if (c == null) {
                    null
                } else {
                    val songs = live()
                    QueueEdits.resolveStrict(listOf(t), songs) { QueueEdits.queueVersionOf(songs) }?.firstOrNull()
                }
            },
            eligible = { it > current && it < count },
        )
    }

    /**
     * One edit from the screen. True when the gate applied it: the request is
     * then on its way, and its answer settles the notice and the selection.
     */
    fun submit(edit: QueueEditGate.Edit): Boolean {
        assertQueueEditOnMainThread()
        // An Undo already sent for this notice, until its answer: a second tap does nothing.
        if (edit is QueueEditGate.Undo && editing.undoPending == edit.noticeId) return false
        val verdict = QueueEditGate.verdict(edit, ctx())
        return when (verdict) {
            QueueEditGate.RefuseHost -> { onRefusedByHost(); false }
            QueueEditGate.RefuseFull -> { onQueueFull(); false }
            is QueueEditGate.RefuseStale -> {
                // Compare-and-withdraw: only the Undo that was tapped, if still up.
                if (verdict.withdrawNotice && edit is QueueEditGate.Undo && editing.undo?.id == edit.noticeId) {
                    editing.undo = null
                }
                false
            }
            // An Undo that fits only partly goes out as is: the service restores the rows
            // that fit, and its answer says so (the toast is said there, as for a shrink race).
            is QueueEditGate.ApplyPartial -> if (edit is QueueEditGate.Undo) {
                execute(edit, QueueEditGate.Apply(QueueEditGate.UndoEffect.NONE))
                true
            } else {
                false
            }
            QueueEditGate.RefuseGesture, QueueEditGate.Ignore -> false
            is QueueEditGate.Apply -> { execute(edit, verdict); true }
        }
    }

    private fun execute(edit: QueueEditGate.Edit, verdict: QueueEditGate.Apply) {
        val notice = editing.undo
        val op = QueueEditGate.Operation(
            edit,
            verdict,
            editing.gen(),
            notice = (edit as? QueueEditGate.Undo)?.let { u -> notice?.takeIf { it.id == u.noticeId }?.removal },
        )
        if (verdict.undo == QueueEditGate.UndoEffect.SATISFIED) {
            // Everything is back already: no player call (row 15c).
            apply(op, QueueEditGate.Satisfied)
            return
        }
        val targets = verdict.targets
        val request = when (edit) {
            is QueueEditGate.SwipeCommit -> if (edit.dir == QueueEditGate.Dir.REMOVE) {
                QueueEditWire.remove(targets)
            } else {
                // Swipe-to-queue honours the Play next setting.
                QueueEditWire.move(targets, toHead = swipeToPlayNext())
            }
            is QueueEditGate.RowRemove, is QueueEditGate.BulkRemove -> QueueEditWire.remove(targets)
            // Bulk Play next always goes to the head: its button says Play next.
            is QueueEditGate.BulkPlayNext -> QueueEditWire.move(targets, toHead = true, after = edit.after)
            QueueEditGate.Clear -> QueueEditWire.clear()
            is QueueEditGate.Undo -> op.notice?.let(QueueEditWire::restore)
            else -> null
        }
        val future = request?.let(send)
        if (future == null) {
            apply(op, QueueEditGate.Failed)
            return
        }
        // The notice's expiry waits for this answer too (see QueueEditing.undoPending).
        if (edit is QueueEditGate.Undo) editing.undoPending = edit.noticeId
        editing.inOperation++
        future.addListener({
            val result = try {
                QueueEditWire.resultFrom(future.get().extras, targets)
            } catch (_: Exception) {
                QueueEditGate.Failed
            }
            try {
                apply(op, result)
            } finally {
                if (edit is QueueEditGate.Undo && editing.undoPending == edit.noticeId) editing.undoPending = null
                editing.inOperation--
                if (editing.inOperation == 0) checkOwnership()
            }
        }, executor)
    }

    /** [QueueEditGate.outcome] of [result], acted on against the generation now. */
    private fun apply(op: QueueEditGate.Operation, result: QueueEditGate.Result) {
        assertQueueEditOnMainThread()
        val outcome = QueueEditGate.outcome(op, result, editing.gen())
        // Rows left out by the party's limit: the same toast as a refused Undo; the notice shows what remains.
        if (op.edit is QueueEditGate.Undo && result is QueueEditGate.Restore && result.capped) onQueueFull()
        when (val n = outcome.notice) {
            QueueEditGate.NoticeEffect.Keep -> Unit
            is QueueEditGate.NoticeEffect.Offer -> editing.undo = notice(n.removal, cleared = op.edit == QueueEditGate.Clear)
            QueueEditGate.NoticeEffect.Consume -> if (editing.undo?.id == op.gen.noticeId) editing.undo = null
            is QueueEditGate.NoticeEffect.Reoffer -> if (editing.undo?.id == op.gen.noticeId) {
                editing.undo = notice(n.removal, cleared = false)
            }
        }
        when (val sel = outcome.selection) {
            QueueEditGate.SelectionEffect.Keep -> Unit
            QueueEditGate.SelectionEffect.Clear -> {
                editing.selection?.clear()
                editing.retryAfter = null
            }
            is QueueEditGate.SelectionEffect.Narrow -> editing.selection?.let { selection ->
                selection.narrow(sel.targets)
                editing.retryAfter = sel.after?.let { selection.version to it }
            }
        }
    }

    /** At rest, once: an Undo notice whose queue was replaced while edits were out goes now. */
    private fun checkOwnership() {
        val notice = editing.undo ?: return
        val removal = notice.removal ?: return
        val c = player() ?: return
        if (!c.removalBelongs(removal) && editing.undo === notice) editing.undo = null
    }

    private fun notice(removal: QueueEdits.Removal, cleared: Boolean): QueueUndoNotice {
        val kind = when {
            cleared -> QueueUndoKind.Cleared
            removal.rows.size == 1 -> QueueUndoKind.RemovedOne(removal.rows.first().song.title)
            else -> QueueUndoKind.RemovedMany(removal.rows.size)
        }
        val id = newNoticeId()
        // Answered later: the notice stays up until the restore's answer settles it.
        return QueueUndoNotice(id, kind, removal) { submit(QueueEditGate.Undo(id)); false }
    }

    /**
     * Play next / Add to queue of [rows] songs (or one queue [row]): the
     * verdict, with the host-only and queue-full toasts said here. The caller
     * adds on [QueueEditGate.Apply], or the first [QueueEditGate.ApplyPartial.count].
     */
    fun addVerdict(rows: Int, at: QueueEditGate.At, row: QueueEdits.Target? = null): QueueEditGate.Verdict {
        assertQueueEditOnMainThread()
        val verdict = QueueEditGate.verdict(QueueEditGate.Add(rows, at, row), ctx())
        when (verdict) {
            QueueEditGate.RefuseHost -> onRefusedByHost()
            QueueEditGate.RefuseFull -> onQueueFull()
            else -> Unit
        }
        return verdict
    }
}
