package com.music.bitchord.playback

/**
 * The upcoming rows a Listen Together party queue holds at most. The server
 * keeps the same cap; every add, Undo and published queue stops here, on the
 * phone and the desktop alike.
 */
const val PARTY_UPCOMING_LIMIT = 25

/**
 * The one verdict every user-facing queue edit goes through: swipes and their
 * accessibility actions, the row's ✕, Clear, the selection bar's Remove and
 * Play next, Undo, the menu adds and each step of a drag.
 *
 * Pure: [verdict] authorizes an edit against a [Ctx] snapshot taken once on
 * the main thread, and [outcome] decides what a carried-out edit does to the
 * Undo notice and the selection, from the result the player confirmed. Callers
 * act only on [Apply] and [ApplyPartial]; every refusal has one defined user
 * outcome (see [Verdict]). Nothing here runs per frame or per recomposition:
 * only when an edit is asked for.
 *
 * Rows are evaluated top to bottom and the first match wins; the row numbers
 * in the comments are the design table's (PR #107, v2 to v6).
 */
object QueueEditGate {

    /** Whether the queue is open: the sleeve drag shows it before its opening has committed. */
    enum class Phase { OPEN, OPENING, CLOSED }

    /** Which way a row was swiped: towards the start removes, towards the end queues. */
    enum class Dir { REMOVE, QUEUE }

    /** Where an add lands in Next in queue. */
    enum class At { HEAD, END }

    /** What a carried-out edit does to the Undo notice. */
    enum class UndoEffect {
        /** A new notice for what was removed, replacing the current one. */
        OFFER,

        /** No new notice; the current one stays. A late swipe never replaces a newer notice. */
        KEEP_EXISTING,

        /** No Undo involvement. */
        NONE,

        /** Undo with nothing left to insert: no player call, the notice is consumed. */
        SATISFIED,
    }

    sealed interface Edit

    /** A finger starting a swipe on a row; [pendingOnRow] when its last swipe is still being handed over. */
    data class SwipeStart(val pendingOnRow: Boolean = false) : Edit

    /**
     * A released swipe, or (with [releasedIn] null) the row's accessibility
     * action. [lockEpochAtStart] is the lock epoch when the swipe started.
     */
    data class SwipeCommit(
        val dir: Dir,
        val target: QueueEdits.Target,
        val releasedIn: Int?,
        val lockEpochAtStart: Int,
        val pendingOnRow: Boolean = false,
    ) : Edit

    /** The row's ✕ (a host without the extended editing). */
    data class RowRemove(val target: QueueEdits.Target) : Edit

    /** Clear: the upcoming Next in queue rows. */
    data object Clear : Edit

    data class BulkRemove(val targets: List<QueueEdits.Target>) : Edit

    /**
     * Always to the head of Next in queue: the button says Play next. A retry
     * of the rows a partial move left behind goes [after] the last row that
     * moved instead.
     */
    data class BulkPlayNext(val targets: List<QueueEdits.Target>, val after: QueueEdits.Target? = null) : Edit

    /** The Undo notice [noticeId]'s button. */
    data class Undo(val noticeId: Long) : Edit

    /**
     * Play next / Add to queue: [rows] songs, or one queue [row] (resolved
     * strictly; the song is then the player's live item).
     */
    data class Add(val rows: Int, val at: At, val row: QueueEdits.Target? = null) : Edit

    /** One step of a drag: [held] trades places with [to], the live row at the drop slot. */
    data class DragMove(val held: QueueEdits.Target, val to: QueueEdits.Target, val toInHeldSection: Boolean) : Edit

    /**
     * What the gate reads, snapshotted once per edit on the main thread.
     * [resolve] is the target's live index or null (an entry id is followed
     * anywhere; an entry-less row only at its seen index, occurrence and queue
     * version). [eligible] is whether an index is after the playhead.
     * [noticeBelongs] and [restoreInserts] are asked for only by [Undo].
     */
    class Ctx(
        val locked: Boolean = false,
        val lockEpoch: Int = 0,
        val phase: Phase = Phase.OPEN,
        val opening: Int = 0,
        val selecting: Boolean = false,
        val holding: Boolean = false,
        val extendedEditing: Boolean = true,
        val undoSupported: Boolean = true,
        val inParty: Boolean = false,
        val upcoming: Int = 0,
        val playerEmpty: Boolean = false,
        val currentNoticeId: Long? = null,
        val noticeBelongs: () -> Boolean = { true },
        val restoreInserts: () -> Int = { 0 },
        val resolve: (QueueEdits.Target) -> Int? = { it.index },
        val eligible: (Int) -> Boolean = { true },
    )

    sealed interface Verdict

    /** Nothing to do (an empty add or selection): no toast, nothing changes. */
    data object Ignore : Verdict

    /** The host-only toast; nothing changes; selection and notice kept. */
    data object RefuseHost : Verdict

    /** The party-queue-full toast; nothing changes; notice kept. */
    data object RefuseFull : Verdict

    /**
     * Silent; nothing changes; selection kept. [withdrawNotice]: the Undo
     * tapped belongs to a queue that has been replaced, so it goes too.
     */
    data class RefuseStale(val withdrawNotice: Boolean = false) : Verdict

    /** Silent; the gesture doesn't start, the row springs back or the drag ends. */
    data object RefuseGesture : Verdict

    /**
     * Carry the edit out on [targets] (resolved, eligible, in timeline order;
     * their live [indices] alongside), with [undo] deciding the notice.
     */
    data class Apply(
        val undo: UndoEffect,
        val targets: List<QueueEdits.Target> = emptyList(),
        val indices: List<Int> = emptyList(),
    ) : Verdict

    /**
     * An [Add] that fits only partly in a party queue: add the first [count] rows, in list order.
     * For an [Undo]: restore the first [count] rows of the plan (the service
     * caps it against the live queue); the notice then offers the rest again.
     */
    data class ApplyPartial(val count: Int) : Verdict

    private val STALE = RefuseStale(false)
    private val APPLY_NONE = Apply(UndoEffect.NONE)

    /**
     * Whether a swipe may not start (row 3): also the accessibility actions'
     * rule. Allocation-free, so the queue can ask it as it composes.
     */
    fun swipeStartRefused(
        locked: Boolean,
        extendedEditing: Boolean,
        phase: Phase,
        selecting: Boolean,
        holding: Boolean,
        pendingOnRow: Boolean = false,
    ): Boolean = locked || !extendedEditing || phase != Phase.OPEN || selecting || holding || pendingOnRow

    fun verdict(edit: Edit, ctx: Ctx): Verdict {
        // 0: nothing asked for.
        when (edit) {
            is Add -> if (edit.rows <= 0) return Ignore
            is BulkRemove -> if (edit.targets.isEmpty()) return Ignore
            is BulkPlayNext -> if (edit.targets.isEmpty()) return Ignore
            else -> Unit
        }
        // 1: the lock is re-checked at every edit; only a swipe's start is silent.
        if (edit !is SwipeStart && ctx.locked) return RefuseHost
        when (edit) {
            // 3, 4
            is SwipeStart -> return if (
                swipeStartRefused(ctx.locked, ctx.extendedEditing, ctx.phase, ctx.selecting, ctx.holding, edit.pendingOnRow)
            ) RefuseGesture else APPLY_NONE
            is SwipeCommit -> {
                if (edit.releasedIn != null) {
                    // 2: the lock went on and off since the swipe started.
                    if (edit.lockEpochAtStart != ctx.lockEpoch) return STALE
                } else if (
                    // 3: an accessibility action follows the swipe start's rules.
                    swipeStartRefused(ctx.locked, ctx.extendedEditing, ctx.phase, ctx.selecting, ctx.holding, edit.pendingOnRow)
                ) {
                    return RefuseGesture
                }
                val at = resolveSingle(edit.target, ctx) ?: return STALE // 7, 8
                val undo = when {
                    edit.dir == Dir.QUEUE -> UndoEffect.NONE // 13
                    // 11c: row 3 already guaranteed the current opening.
                    edit.releasedIn == null -> if (ctx.undoSupported) UndoEffect.OFFER else UndoEffect.NONE
                    // 11
                    ctx.undoSupported && ctx.phase == Phase.OPEN && edit.releasedIn == ctx.opening -> UndoEffect.OFFER
                    else -> UndoEffect.KEEP_EXISTING // 12
                }
                return Apply(undo, listOf(edit.target), listOf(at))
            }
            // 6, 13
            is DragMove -> {
                val held = ctx.resolve(edit.held)
                if (ctx.phase != Phase.OPEN || ctx.selecting || held == null || ctx.resolve(edit.to) == null ||
                    !edit.toInHeldSection || !ctx.eligible(held)
                ) return RefuseGesture
                return Apply(UndoEffect.NONE, listOf(edit.held), listOf(held))
            }
            is RowRemove -> {
                val at = resolveSingle(edit.target, ctx) ?: return STALE // 7, 8
                // 11b, 12
                val undo = if (ctx.undoSupported && ctx.phase == Phase.OPEN) UndoEffect.OFFER else UndoEffect.KEEP_EXISTING
                return Apply(undo, listOf(edit.target), listOf(at))
            }
            is BulkRemove -> return bulk(edit.targets, ctx, if (ctx.undoSupported) UndoEffect.OFFER else UndoEffect.NONE) // 7, 9, 10
            is BulkPlayNext -> return bulk(edit.targets, ctx, UndoEffect.NONE) // 7, 9, 10b
            // 14
            Clear -> return Apply(if (ctx.undoSupported) UndoEffect.OFFER else UndoEffect.NONE)
            is Undo -> {
                // 15: not the notice up now; a newer notice is left alone.
                if (edit.noticeId != ctx.currentNoticeId) return STALE
                // 15b: its queue was replaced.
                if (!ctx.noticeBelongs()) return RefuseStale(withdrawNotice = true)
                val inserts = ctx.restoreInserts()
                if (inserts == 0) return Apply(UndoEffect.SATISFIED) // 15c
                if (ctx.inParty) {
                    val free = PARTY_UPCOMING_LIMIT - ctx.upcoming
                    if (free <= 0) return RefuseFull // 16
                    // 16b: the rows that fit go back; the service caps again against the live queue.
                    if (inserts > free) return ApplyPartial(free)
                }
                return APPLY_NONE // 17
            }
            is Add -> {
                var single: Int? = null
                if (edit.row != null) single = resolveSingle(edit.row, ctx) ?: return STALE // 7, 8
                // The first row into an empty player starts it; the rest count.
                val upcoming = if (ctx.playerEmpty) -1 else ctx.upcoming
                val free = PARTY_UPCOMING_LIMIT - upcoming
                if (ctx.inParty && free <= 0) return RefuseFull // 18
                if (ctx.inParty && edit.rows > free) return ApplyPartial(free) // 19
                return if (single == null) APPLY_NONE else Apply(UndoEffect.NONE, listOf(edit.row!!), listOf(single)) // 20
            }
        }
    }

    /** Rows 7 and 8 for one target: its live index, or null when it is gone or not upcoming. */
    private fun resolveSingle(target: QueueEdits.Target, ctx: Ctx): Int? =
        ctx.resolve(target)?.takeIf(ctx.eligible)

    /** Rows 7, 9 and 10: all-or-nothing identity, then the eligible targets only. */
    private fun bulk(targets: List<QueueEdits.Target>, ctx: Ctx, undo: UndoEffect): Verdict {
        val resolved = ArrayList<Pair<Int, QueueEdits.Target>>(targets.size)
        for (t in targets) {
            val at = ctx.resolve(t) ?: return STALE
            if (ctx.eligible(at)) resolved += at to t
        }
        if (resolved.isEmpty()) return STALE
        resolved.sortBy { it.first }
        return Apply(undo, resolved.map { it.second }, resolved.map { it.first })
    }

    // ---- After execution ----

    /** What [outcome] compares against: a transition between apply and outcome drops its effects. */
    data class Gen(val opening: Int, val lockEpoch: Int, val noticeId: Long?, val selectionVersion: Int)

    /** An applied edit, as it stood when it was applied. [notice] is the Undo's own removal, for a partial restore. */
    class Operation(
        val edit: Edit,
        val verdict: Verdict,
        val gen: Gen,
        val notice: QueueEdits.Removal? = null,
    )

    /** What the player confirmed was done. */
    sealed interface Result

    /** [rows] went; [removal] is what Undo needs for a remove. */
    data class Applied(val rows: Int, val removal: QueueEdits.Removal? = null) : Result

    /** A multi-call edit stopped at its first failure; [removal] covers the [applied] rows only. */
    data class Partial(val applied: Int, val removal: QueueEdits.Removal? = null) : Result

    /** A move: every row is present either way; [moved] went and were retagged, [notMoved] stayed. */
    data class Move(val moved: List<QueueEdits.Target>, val notMoved: List<QueueEdits.Target>) : Result

    /**
     * An Undo: [inserted] are indices into the notice's [QueueEdits.Removal.rows].
     * [capped]: the party's upcoming limit left rows out (not a failed insert).
     */
    data class Restore(val inserted: Set<Int>, val total: Int, val capped: Boolean = false) : Result

    /** Nothing to do at execution: an empty Clear, a move already in place, every row gone. */
    data object NoOp : Result

    /** No player, or the first call failed. */
    data object Failed : Result

    /** An Undo with everything already back. */
    data object Satisfied : Result

    sealed interface NoticeEffect {
        data object Keep : NoticeEffect

        /** Put up a new notice for [removal]. */
        data class Offer(val removal: QueueEdits.Removal) : NoticeEffect

        /** The Undo's own notice is used up. */
        data object Consume : NoticeEffect

        /** A partial restore: the Undo's notice is replaced by one for what is still out. */
        data class Reoffer(val removal: QueueEdits.Removal) : NoticeEffect
    }

    sealed interface SelectionEffect {
        data object Keep : SelectionEffect
        data object Clear : SelectionEffect

        /** Only [targets] stay ticked; a retry places them after [after], the last row that moved. */
        data class Narrow(val targets: List<QueueEdits.Target>, val after: QueueEdits.Target?) : SelectionEffect
    }

    data class Outcome(val notice: NoticeEffect, val selection: SelectionEffect) {
        companion object {
            val NOTHING = Outcome(NoticeEffect.Keep, SelectionEffect.Keep)
        }
    }

    /**
     * What [result] does to the notice and the selection. Every effect is
     * compare-and-act against [Operation.gen]: [now] is the generation when
     * the result arrived, and an effect whose generation moved on is dropped.
     */
    fun outcome(op: Operation, result: Result, now: Gen = op.gen): Outcome {
        val sameGen = now == op.gen
        val sameNotice = now.noticeId == op.gen.noticeId
        val sameSelection = now.selectionVersion == op.gen.selectionVersion
        val bulk = op.edit is BulkRemove || op.edit is BulkPlayNext
        val undo = (op.verdict as? Apply)?.undo ?: UndoEffect.NONE
        if (op.edit is Undo) {
            val notice = when (result) {
                is Applied, Satisfied -> if (sameNotice) NoticeEffect.Consume else NoticeEffect.Keep
                is Restore -> when {
                    !sameNotice || result.inserted.isEmpty() -> NoticeEffect.Keep
                    result.inserted.size >= result.total -> NoticeEffect.Consume
                    else -> op.notice?.let { removal ->
                        NoticeEffect.Reoffer(removal.copy(rows = removal.rows.filterIndexed { i, _ -> i !in result.inserted }))
                    } ?: NoticeEffect.Consume
                }
                else -> NoticeEffect.Keep
            }
            return Outcome(notice, SelectionEffect.Keep)
        }
        return when (result) {
            is Move -> {
                val selection = when {
                    !bulk || result.moved.isEmpty() || !sameSelection -> SelectionEffect.Keep
                    result.notMoved.isEmpty() -> if (sameGen) SelectionEffect.Clear else SelectionEffect.Keep
                    else -> SelectionEffect.Narrow(result.notMoved, result.moved.last())
                }
                Outcome(NoticeEffect.Keep, selection)
            }
            is Applied -> if (result.rows <= 0) Outcome.NOTHING else Outcome(
                offer(undo, result.removal, sameGen),
                if (bulk && sameSelection) SelectionEffect.Clear else SelectionEffect.Keep,
            )
            is Partial -> if (result.applied <= 0) Outcome.NOTHING else Outcome(
                offer(undo, result.removal, sameGen),
                if (bulk && sameSelection) SelectionEffect.Clear else SelectionEffect.Keep,
            )
            else -> Outcome.NOTHING
        }
    }

    private fun offer(undo: UndoEffect, removal: QueueEdits.Removal?, sameGen: Boolean): NoticeEffect =
        if (undo == UndoEffect.OFFER && sameGen && removal != null && removal.rows.isNotEmpty()) {
            NoticeEffect.Offer(removal)
        } else {
            NoticeEffect.Keep
        }
}
