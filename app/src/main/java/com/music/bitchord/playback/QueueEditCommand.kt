package com.music.bitchord.playback

import android.os.Bundle
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import com.music.bitchord.BuildConfig
import com.music.bitchord.data.model.QueueTier
import com.music.bitchord.data.model.Song

/**
 * Session command carrying one queue-screen edit — a remove, Clear, a move
 * into Next in queue or an Undo — to the service, which carries it out on its
 * own player in one main-thread turn and answers with what was done.
 *
 * A command rather than the controller's own player calls for two reasons.
 * The controller masks its state: after a call it already shows the edit,
 * whether or not the service took it, so the screen could only ever confirm
 * its own guess. And the items a controller can see have lost their playback
 * uris on the way out to it, so a row it moved would go back without one. The
 * service re-checks the lock and each row's identity against the queue it
 * holds, applies the edit with lossless calls, and the [QueueEditGate.Result]
 * it returns is what the screen's Undo notice and selection follow.
 *
 * Drag-reorder is not sent this way: see `onMoveInQueue` in MainActivity.
 */
const val ACTION_QUEUE_EDIT = "com.music.bitchord.action.QUEUE_EDIT"

/**
 * Whether a controller may send [ACTION_QUEUE_EDIT]: only this app's own,
 * by package and uid both. The service is exported for Android Auto and media
 * browsers, and any of them could otherwise remove, move or restore rows.
 */
internal fun isQueueEditCaller(callerPackage: String, callerUid: Int, ownPackage: String, ownUid: Int): Boolean =
    callerUid == ownUid && callerPackage == ownPackage

/** The wire format of [ACTION_QUEUE_EDIT]: requests one way, results the other. */
object QueueEditWire {
    const val OP = "bitchord.queueEdit.op"
    const val OP_REMOVE = "remove"
    const val OP_CLEAR = "clear"
    const val OP_MOVE = "move"
    const val OP_RESTORE = "restore"

    private const val TARGETS = "bitchord.queueEdit.targets"
    private const val AFTER = "bitchord.queueEdit.after"
    private const val TO_HEAD = "bitchord.queueEdit.toHead"
    private const val REMOVAL = "bitchord.queueEdit.removal"

    private const val KIND = "bitchord.queueEdit.kind"
    private const val ROWS = "bitchord.queueEdit.rows"
    private const val MOVED = "bitchord.queueEdit.moved"
    private const val NOT_MOVED = "bitchord.queueEdit.notMoved"
    private const val INSERTED = "bitchord.queueEdit.inserted"
    private const val TOTAL = "bitchord.queueEdit.total"
    private const val CAPPED = "bitchord.queueEdit.capped"

    private const val K_APPLIED = "applied"
    private const val K_PARTIAL = "partial"
    private const val K_MOVE = "move"
    private const val K_RESTORE = "restore"
    private const val K_NOOP = "noop"
    private const val K_FAILED = "failed"
    private const val K_SATISFIED = "satisfied"

    fun remove(targets: List<QueueEdits.Target>): Bundle = Bundle().apply {
        putString(OP, OP_REMOVE)
        putParcelableArrayList(TARGETS, targets.mapTo(ArrayList()) { target(it) })
    }

    fun clear(): Bundle = Bundle().apply { putString(OP, OP_CLEAR) }

    fun move(targets: List<QueueEdits.Target>, toHead: Boolean, after: QueueEdits.Target? = null): Bundle = Bundle().apply {
        putString(OP, OP_MOVE)
        putParcelableArrayList(TARGETS, targets.mapTo(ArrayList()) { target(it) })
        putBoolean(TO_HEAD, toHead)
        after?.let { putBundle(AFTER, target(it)) }
    }

    fun restore(removal: QueueEdits.Removal): Bundle = Bundle().apply {
        putString(OP, OP_RESTORE)
        putBundle(REMOVAL, removal(removal))
    }

    @Suppress("DEPRECATION")
    fun targets(args: Bundle): List<QueueEdits.Target> =
        args.getParcelableArrayList<Bundle>(TARGETS).orEmpty().map(::target)

    fun after(args: Bundle): QueueEdits.Target? = args.getBundle(AFTER)?.let(::target)

    fun toHead(args: Bundle): Boolean = args.getBoolean(TO_HEAD, true)

    fun removal(args: Bundle): QueueEdits.Removal? = args.getBundle(REMOVAL)?.let(::removalFrom)

    private fun target(t: QueueEdits.Target): Bundle = Bundle().apply {
        putInt("index", t.index)
        putBundle("song", song(t.song))
        t.occurrence?.let { putInt("occurrence", it) }
        t.queueVersion?.let { putLong("version", it) }
    }

    private fun target(b: Bundle): QueueEdits.Target = QueueEdits.Target(
        index = b.getInt("index"),
        song = songFrom(b.getBundle("song") ?: Bundle.EMPTY),
        occurrence = if (b.containsKey("occurrence")) b.getInt("occurrence") else null,
        queueVersion = if (b.containsKey("version")) b.getLong("version") else null,
    )

    /** A song with the two queue fields [toSongBundle] leaves out. */
    private fun song(s: Song): Bundle = s.toSongBundle().apply {
        putString("queueTier", s.queueTier.name)
        s.queueEntryId?.let { putString("queueEntryId", it) }
    }

    private fun songFrom(b: Bundle): Song = songFromBundle(b).copy(
        queueTier = b.getString("queueTier")?.let { runCatching { QueueTier.valueOf(it) }.getOrNull() } ?: QueueTier.CONTEXT,
        queueEntryId = b.getString("queueEntryId"),
    )

    private fun removal(r: QueueEdits.Removal): Bundle = Bundle().apply {
        putParcelableArrayList(
            "rows",
            r.rows.mapTo(ArrayList()) { row ->
                Bundle().apply {
                    putInt("originalIndex", row.originalIndex)
                    putBundle("song", song(row.song))
                    row.anchor?.let { putString("anchor", it) }
                }
            },
        )
        putStringArrayList("witnesses", ArrayList(r.witnesses))
        r.upcomingAtCapture?.let { putStringArrayList("upcoming", ArrayList(it)) }
        putStringArrayList("behind", ArrayList(r.behindAtCapture))
    }

    @Suppress("DEPRECATION")
    private fun removalFrom(b: Bundle): QueueEdits.Removal = QueueEdits.Removal(
        rows = b.getParcelableArrayList<Bundle>("rows").orEmpty().map { row ->
            QueueEdits.Removed(row.getInt("originalIndex"), songFrom(row.getBundle("song") ?: Bundle.EMPTY), row.getString("anchor"))
        },
        // Ordered as captured: the nearest witness first.
        witnesses = LinkedHashSet(b.getStringArrayList("witnesses").orEmpty()),
        upcomingAtCapture = b.getStringArrayList("upcoming")?.toHashSet(),
        behindAtCapture = LinkedHashSet(b.getStringArrayList("behind").orEmpty()),
    )

    /** [result] for a request whose targets were [targets], as the service answers. */
    fun result(result: QueueEditGate.Result, targets: List<QueueEdits.Target> = emptyList()): Bundle = Bundle().apply {
        when (result) {
            is QueueEditGate.Applied -> {
                putString(KIND, K_APPLIED)
                putInt(ROWS, result.rows)
                result.removal?.let { putBundle(REMOVAL, removal(it)) }
            }
            is QueueEditGate.Partial -> {
                putString(KIND, K_PARTIAL)
                putInt(ROWS, result.applied)
                result.removal?.let { putBundle(REMOVAL, removal(it)) }
            }
            is QueueEditGate.Move -> {
                putString(KIND, K_MOVE)
                // Positions in the request's own list: the screen has the targets.
                putIntArray(MOVED, result.moved.map { m -> targets.indexOfFirst { it === m || it == m } }.toIntArray())
                putIntArray(NOT_MOVED, result.notMoved.map { m -> targets.indexOfFirst { it === m || it == m } }.toIntArray())
            }
            is QueueEditGate.Restore -> {
                putString(KIND, K_RESTORE)
                putIntArray(INSERTED, result.inserted.toIntArray())
                putInt(TOTAL, result.total)
                putBoolean(CAPPED, result.capped)
            }
            QueueEditGate.NoOp -> putString(KIND, K_NOOP)
            QueueEditGate.Failed -> putString(KIND, K_FAILED)
            QueueEditGate.Satisfied -> putString(KIND, K_SATISFIED)
        }
    }

    /** The service's answer, read against the [targets] the request carried. */
    fun resultFrom(b: Bundle?, targets: List<QueueEdits.Target> = emptyList()): QueueEditGate.Result {
        if (b == null) return QueueEditGate.Failed
        fun pick(key: String): List<QueueEdits.Target> {
            val positions = b.getIntArray(key) ?: return emptyList()
            val picked = ArrayList<QueueEdits.Target>(positions.size)
            for (i in positions) targets.getOrNull(i)?.let(picked::add)
            return picked
        }
        return when (b.getString(KIND)) {
            K_APPLIED -> QueueEditGate.Applied(b.getInt(ROWS), removal(b))
            K_PARTIAL -> QueueEditGate.Partial(b.getInt(ROWS), removal(b))
            K_MOVE -> QueueEditGate.Move(pick(MOVED), pick(NOT_MOVED))
            K_RESTORE -> QueueEditGate.Restore(b.getIntArray(INSERTED)?.toSet().orEmpty(), b.getInt(TOTAL), b.getBoolean(CAPPED))
            K_NOOP -> QueueEditGate.NoOp
            K_SATISFIED -> QueueEditGate.Satisfied
            else -> QueueEditGate.Failed
        }
    }
}

/**
 * Debug builds only: the queue edit's verdict, execution and outcome run on
 * the main thread, where nothing else touches the queue between their steps.
 */
internal fun assertQueueEditOnMainThread() {
    if (BuildConfig.DEBUG) {
        check(Looper.myLooper() == Looper.getMainLooper()) { "queue edits run on the main thread" }
    }
}

/**
 * [ACTION_QUEUE_EDIT] as the service carries it out, on [player] (the
 * session's player, the door every surface knocks on) and all in this one
 * main-thread turn: the lock checked once, then each row's identity and
 * eligibility re-checked against the live queue by the edit itself.
 *
 * [toItem] builds a restored row's item the way the session takes a
 * handed-back row. [onUserIntent] is the session door's own report of a
 * user's queue change, for the one step that does not go through the door:
 * a row only retagged in place. [inParty] caps an Undo at
 * [PARTY_UPCOMING_LIMIT] upcoming rows, checked against the live queue.
 */
internal fun handleQueueEdit(
    player: Player,
    args: Bundle,
    locked: () -> Boolean,
    toItem: (Song) -> MediaItem = { handedBackQueueItem(it.toMediaItem()) },
    onUserIntent: () -> Unit = {},
    inParty: () -> Boolean = { false },
): Bundle {
    assertQueueEditOnMainThread()
    val targets = QueueEditWire.targets(args)
    if (locked()) return QueueEditWire.result(QueueEditGate.Failed)
    val result = when (args.getString(QueueEditWire.OP)) {
        QueueEditWire.OP_REMOVE -> player.removeQueueRows(targets)
        QueueEditWire.OP_CLEAR -> player.clearUserQueueRows()
        QueueEditWire.OP_MOVE -> player.moveQueueRowsToUser(
            targets,
            QueueEditWire.toHead(args),
            after = QueueEditWire.after(args),
            onRetaggedInPlace = onUserIntent,
        )
        QueueEditWire.OP_RESTORE -> QueueEditWire.removal(args)?.let {
            player.restoreQueueRows(it, toItem, upcomingLimit = if (inParty()) PARTY_UPCOMING_LIMIT else null)
        } ?: QueueEditGate.Failed
        else -> QueueEditGate.Failed
    }
    return QueueEditWire.result(result, targets)
}

/** Sends one queue edit to the service; see [ACTION_QUEUE_EDIT]. */
fun androidx.media3.session.MediaController.queueEdit(
    args: Bundle,
): com.google.common.util.concurrent.ListenableFuture<androidx.media3.session.SessionResult> =
    sendCustomCommand(androidx.media3.session.SessionCommand(ACTION_QUEUE_EDIT, Bundle.EMPTY), args)
