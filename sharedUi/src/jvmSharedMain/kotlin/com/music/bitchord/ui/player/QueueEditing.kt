package com.music.bitchord.ui.player

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import com.music.bitchord.playback.QueueEditGate
import com.music.bitchord.playback.QueueEdits

/** What the queue's selection bar can do to the ticked rows. */
enum class QueueBulkAction { REMOVE, PLAY_NEXT, PLAYLIST, DOWNLOAD }

/** What an Undo notice under the queue says was done. */
sealed interface QueueUndoKind {
    data class RemovedOne(val title: String) : QueueUndoKind
    data class RemovedMany(val count: Int) : QueueUndoKind
    data object Cleared : QueueUndoKind
}

/**
 * One Undo offer; a new [id] restarts its lifetime even for the same words.
 * [removal] scopes it to the queue it came from: the queue screen withdraws it
 * once that queue has been replaced.
 */
class QueueUndoNotice(
    val id: Long,
    val kind: QueueUndoKind,
    val removal: QueueEdits.Removal? = null,
    /**
     * Puts the rows back. True when they are back; false leaves the offer up
     * — refused, or sent and not yet answered, when the answer settles it.
     */
    val onUndo: () -> Boolean,
)

/** What the queue screen tells [QueueEditGate] about itself when an edit is asked for. */
class QueueUiState(
    val phase: QueueEditGate.Phase,
    val opening: Int,
    val selecting: Boolean,
    val holding: Boolean,
    val selectionVersion: Int,
)

/** The queue's selection as an edit's outcome reaches it; see [QueueEditGate.SelectionEffect]. */
interface QueueSelectionHandle {
    /** Bumps on every change of the ticked rows, not only on entering selection mode. */
    val version: Int
    fun clear()

    /** Keeps ticked only the rows [targets] name. */
    fun narrow(targets: List<QueueEdits.Target>)
}

/**
 * The queue screen's edits beyond the basics — swiping a row into Next in
 * queue, its long-press menu, multi-select and Undo — for a host that can
 * carry them out. Hosts that can't (the desktop) provide none, and the queue
 * keeps its plain remove-and-reorder behaviour.
 *
 * Every edit goes to [onEdit] as a [QueueEditGate.Edit]; the host decides it
 * with [QueueEditGate.verdict], against [ui] and its own state, and carries
 * it out. The outcome — the Undo notice, the selection — follows what the
 * player confirmed was done, compare-and-act against [gen].
 *
 * Provided through [LocalQueueEditing] rather than threaded through every
 * player layout: it is one object for the life of the player, and nothing
 * reads it but the queue. The callbacks are plain fields the host refreshes
 * as it recomposes, as [QueueDrag]'s are, so no row recomposes when they do.
 */
@Stable
class QueueEditing {
    /**
     * A queue edit: a swipe, an accessibility action, the selection bar's
     * Remove or Play next. True when the gate applied it (a swiped row then
     * stays gone); false springs the row back.
     */
    var onEdit: (QueueEditGate.Edit) -> Boolean = { false }

    /** Opens the track menu for a held row, named as the screen drew it. */
    var onSongMenu: (QueueEdits.Target) -> Unit = {}

    /**
     * The selection bar's actions that leave the queue alone (Add to
     * playlist, Download), on the ticked rows as the screen drew them.
     */
    var onBulkAction: (List<QueueEdits.Target>, QueueBulkAction) -> Unit = { _, _ -> }

    /** A drag step refused because the host has locked the queue: the host-only notice. */
    var onRefusedByHost: () -> Unit = {}

    /** The Undo offer under the queue, if one is up. */
    var undo by mutableStateOf<QueueUndoNotice?>(null)

    /**
     * The id of the notice whose Undo was sent and is not yet answered. That
     * notice does not expire meanwhile: a partial restore must still find it
     * up to offer the rest. Changes only on an Undo tap and its answer.
     */
    var undoPending by mutableStateOf<Long?>(null)

    /** The queue screen's state; closed while no queue is composed. */
    var ui: () -> QueueUiState = { CLOSED }

    /** The selection while a queue is composed. */
    var selection: QueueSelectionHandle? = null

    /**
     * Bumped on every lock transition: a swipe started before the lock went
     * on and off again is stale (row 2). Read when a swipe starts.
     */
    var lockEpoch: Int = 0
        private set

    /**
     * Edits sent and not yet answered. While any is out, the queue's
     * ownership check on the Undo notice waits: a timeline it sees then may
     * be one the edit is still producing.
     */
    var inOperation by mutableIntStateOf(0)

    /**
     * Where a retry of the rows a partial move left behind goes: after the
     * last row that moved, while the selection is still the narrowed one
     * (its [QueueSelectionHandle.version]).
     */
    var retryAfter: Pair<Int, QueueEdits.Target>? = null

    /**
     * The host's lock changed. On: the selection and the Undo notice go
     * (a drag ends in the queue itself). Either way the epoch moves on.
     */
    fun onLockChanged(locked: Boolean) {
        lockEpoch++
        if (locked) {
            undo = null
            selection?.clear()
            retryAfter = null
        }
    }

    /** The generation an edit's outcome is compared against. */
    fun gen(): QueueEditGate.Gen {
        val state = ui()
        return QueueEditGate.Gen(state.opening, lockEpoch, undo?.id, selection?.version ?: state.selectionVersion)
    }

    private companion object {
        val CLOSED = QueueUiState(QueueEditGate.Phase.CLOSED, -1, selecting = false, holding = false, selectionVersion = 0)
    }
}

val LocalQueueEditing = staticCompositionLocalOf<QueueEditing?> { null }
