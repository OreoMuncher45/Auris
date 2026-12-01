package com.music.bitchord.playback

import com.music.bitchord.data.model.Song
import com.music.bitchord.playback.QueueEditGate.Add
import com.music.bitchord.playback.QueueEditGate.Apply
import com.music.bitchord.playback.QueueEditGate.ApplyPartial
import com.music.bitchord.playback.QueueEditGate.Applied
import com.music.bitchord.playback.QueueEditGate.At
import com.music.bitchord.playback.QueueEditGate.BulkPlayNext
import com.music.bitchord.playback.QueueEditGate.BulkRemove
import com.music.bitchord.playback.QueueEditGate.Clear
import com.music.bitchord.playback.QueueEditGate.Ctx
import com.music.bitchord.playback.QueueEditGate.Dir
import com.music.bitchord.playback.QueueEditGate.DragMove
import com.music.bitchord.playback.QueueEditGate.Edit
import com.music.bitchord.playback.QueueEditGate.Failed
import com.music.bitchord.playback.QueueEditGate.Gen
import com.music.bitchord.playback.QueueEditGate.Ignore
import com.music.bitchord.playback.QueueEditGate.Move
import com.music.bitchord.playback.QueueEditGate.NoOp
import com.music.bitchord.playback.QueueEditGate.NoticeEffect
import com.music.bitchord.playback.QueueEditGate.Operation
import com.music.bitchord.playback.QueueEditGate.Outcome
import com.music.bitchord.playback.QueueEditGate.Partial
import com.music.bitchord.playback.QueueEditGate.Phase
import com.music.bitchord.playback.QueueEditGate.RefuseFull
import com.music.bitchord.playback.QueueEditGate.RefuseGesture
import com.music.bitchord.playback.QueueEditGate.RefuseHost
import com.music.bitchord.playback.QueueEditGate.RefuseStale
import com.music.bitchord.playback.QueueEditGate.Restore
import com.music.bitchord.playback.QueueEditGate.Satisfied
import com.music.bitchord.playback.QueueEditGate.SelectionEffect
import com.music.bitchord.playback.QueueEditGate.SwipeCommit
import com.music.bitchord.playback.QueueEditGate.SwipeStart
import com.music.bitchord.playback.QueueEditGate.Undo
import com.music.bitchord.playback.QueueEditGate.UndoEffect
import com.music.bitchord.playback.QueueEditGate.Verdict
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class QueueEditGateTest {

    // ---- Helpers ----

    /** The playhead sits at index 0; upcoming rows are after it. */
    private val playhead = 0

    private fun song(id: String, entry: String? = "q-$id") =
        Song(videoId = id, title = id, artist = "", thumbnailUrl = null, queueEntryId = entry)

    private fun target(index: Int, id: String = "s$index", entry: String? = "q-$id") =
        QueueEdits.Target(index, song(id, entry))

    @Suppress("LongParameterList")
    private fun ctx(
        locked: Boolean = false,
        lockEpoch: Int = 0,
        phase: Phase = Phase.OPEN,
        opening: Int = 0,
        selecting: Boolean = false,
        holding: Boolean = false,
        extendedEditing: Boolean = true,
        undoSupported: Boolean = true,
        inParty: Boolean = false,
        upcoming: Int = 0,
        playerEmpty: Boolean = false,
        currentNoticeId: Long? = null,
        noticeBelongs: () -> Boolean = { true },
        restoreInserts: () -> Int = { 0 },
        resolve: (QueueEdits.Target) -> Int? = { it.index },
        eligible: (Int) -> Boolean = { it > playhead },
    ) = Ctx(
        locked, lockEpoch, phase, opening, selecting, holding, extendedEditing, undoSupported, inParty, upcoming,
        playerEmpty, currentNoticeId, noticeBelongs, restoreInserts, resolve, eligible,
    )

    private fun verdict(edit: Edit, ctx: Ctx = ctx()): Verdict = QueueEditGate.verdict(edit, ctx)

    private fun undoOf(v: Verdict): UndoEffect = assertIs<Apply>(v).undo

    private fun applyNone(targets: List<QueueEdits.Target> = emptyList(), indices: List<Int> = emptyList()) =
        Apply(UndoEffect.NONE, targets, indices)

    private fun gesture(
        t: QueueEdits.Target,
        dir: Dir = Dir.REMOVE,
        releasedIn: Int? = 0,
        epoch: Int = 0,
        pending: Boolean = false,
    ) = SwipeCommit(dir, t, releasedIn, epoch, pending)

    private fun accessibility(t: QueueEdits.Target, dir: Dir = Dir.REMOVE, pending: Boolean = false) =
        SwipeCommit(dir, t, releasedIn = null, lockEpochAtStart = 0, pendingOnRow = pending)

    private fun removal(vararg ids: String) = QueueEdits.Removal(
        rows = ids.mapIndexed { i, id -> QueueEdits.Removed(i + 1, song(id), null) },
    )

    private val gen = Gen(opening = 1, lockEpoch = 0, noticeId = 7L, selectionVersion = 3)

    private fun op(edit: Edit, undo: UndoEffect = UndoEffect.NONE, notice: QueueEdits.Removal? = null) =
        Operation(edit, Apply(undo), gen, notice)

    // ---- Verdict: row 0 ----

    @Test
    fun `row00_addOfZeroRowsAtTheCapIsIgnoredEvenWhenLocked`() {
        val c = ctx(locked = true, inParty = true, upcoming = PARTY_UPCOMING_LIMIT)
        assertEquals(Ignore, verdict(Add(0, At.HEAD), c))
        assertEquals(Ignore, verdict(Add(0, At.END), c))
    }

    @Test
    fun `row00_emptyBulkEditsAreIgnored`() {
        assertEquals(Ignore, verdict(BulkRemove(emptyList())))
        assertEquals(Ignore, verdict(BulkPlayNext(emptyList())))
        assertEquals(Ignore, verdict(BulkRemove(emptyList()), ctx(locked = true)))
    }

    // ---- Row 1 ----

    @Test
    fun `row01_everyEditButSwipeStartIsRefusedWhenLocked`() {
        val t = target(1)
        val c = ctx(locked = true, currentNoticeId = 1L, restoreInserts = { 1 })
        val edits = listOf(
            gesture(t),
            accessibility(t),
            RowRemove(t),
            Clear,
            BulkRemove(listOf(t)),
            BulkPlayNext(listOf(t)),
            Undo(1L),
            Add(1, At.HEAD),
            DragMove(t, target(2), toInHeldSection = true),
        )
        for (edit in edits) assertEquals(RefuseHost, verdict(edit, c), "edit=$edit")
    }

    @Test
    fun `row01_dragMoveWhenLockedIsRefusedHost`() {
        val v = verdict(DragMove(target(1), target(2), true), ctx(locked = true))
        assertEquals(RefuseHost, v)
    }

    @Test
    fun `row01_accessibilitySwipeCommitWithNullReleasedInIsRefusedHostWhenLocked`() {
        assertEquals(RefuseHost, verdict(accessibility(target(1)), ctx(locked = true)))
    }

    // ---- Row 2 ----

    @Test
    fun `row02_gestureSwipeCommitFromAnOlderLockEpochIsStale`() {
        val v = verdict(gesture(target(1), releasedIn = 0, epoch = 1), ctx(lockEpoch = 2))
        assertEquals(RefuseStale(false), v)
    }

    @Test
    fun `row02_gestureSwipeCommitFromTheSameLockEpochProceeds`() {
        val v = verdict(gesture(target(1), releasedIn = 0, epoch = 2), ctx(lockEpoch = 2))
        assertIs<Apply>(v)
    }

    // ---- Row 3 / 4 ----

    private val swipeStartCases: List<Pair<String, Ctx>> = listOf(
        "locked" to ctx(locked = true),
        "no extended editing" to ctx(extendedEditing = false),
        "opening" to ctx(phase = Phase.OPENING),
        "closed" to ctx(phase = Phase.CLOSED),
        "selecting" to ctx(selecting = true),
        "holding" to ctx(holding = true),
    )

    @Test
    fun `row03_swipeStartIsRefusedForEachBlockingCondition`() {
        for ((name, c) in swipeStartCases) assertEquals(RefuseGesture, verdict(SwipeStart(), c), name)
        assertEquals(RefuseGesture, verdict(SwipeStart(pendingOnRow = true)))
    }

    @Test
    fun `row03_accessibilitySwipeCommitIsRefusedUnderTheSameNonLockConditions`() {
        val t = target(1)
        for ((name, c) in swipeStartCases.filter { it.first != "locked" }) {
            assertEquals(RefuseGesture, verdict(accessibility(t), c), name)
        }
        assertEquals(RefuseGesture, verdict(accessibility(t, pending = true)))
    }

    @Test
    fun `row03_swipeStartRefusedHelperAgreesWithTheTable`() {
        val phases = Phase.entries
        for (locked in listOf(false, true)) for (ext in listOf(false, true)) for (phase in phases)
            for (selecting in listOf(false, true)) for (holding in listOf(false, true)) for (pending in listOf(false, true)) {
                val expected = locked || !ext || phase != Phase.OPEN || selecting || holding || pending
                assertEquals(expected, QueueEditGate.swipeStartRefused(locked, ext, phase, selecting, holding, pending))
                val c = ctx(
                    locked = locked, extendedEditing = ext, phase = phase, selecting = selecting, holding = holding,
                )
                assertEquals(
                    if (expected) RefuseGesture else applyNone(),
                    verdict(SwipeStart(pending), c),
                )
            }
    }

    @Test
    fun `row03_lockedSwipeStartIsRefuseGestureNotRefuseHost`() {
        assertEquals(RefuseGesture, verdict(SwipeStart(), ctx(locked = true)))
    }

    @Test
    fun `row04_swipeStartOtherwiseAppliesWithNoUndoEffect`() {
        assertEquals(applyNone(), verdict(SwipeStart()))
    }

    @Test
    fun `row04_swipeStartDefaultOfTheHelperIsNotPending`() {
        assertEquals(false, QueueEditGate.swipeStartRefused(false, true, Phase.OPEN, false, false))
    }

    // ---- Row 6 ----

    @Test
    fun `row06_dragMoveIsRefusedForEachBrokenCondition`() {
        val held = target(1)
        val to = target(2)
        val move = DragMove(held, to, toInHeldSection = true)
        val cases = listOf(
            "phase opening" to (move to ctx(phase = Phase.OPENING)),
            "phase closed" to (move to ctx(phase = Phase.CLOSED)),
            "selecting" to (move to ctx(selecting = true)),
            "held gone" to (move to ctx(resolve = { if (it == held) null else it.index })),
            "to gone" to (move to ctx(resolve = { if (it == to) null else it.index })),
            "not in held section" to (DragMove(held, to, toInHeldSection = false) to ctx()),
            "held not eligible" to (move to ctx(eligible = { false })),
        )
        for ((name, pair) in cases) assertEquals(RefuseGesture, verdict(pair.first, pair.second), name)
    }

    @Test
    fun `row06_dragLockRefusesHostButAStaleHeldRowRefusesGesture`() {
        val held = target(1)
        val to = target(2)
        val move = DragMove(held, to, true)
        assertEquals(RefuseHost, verdict(move, ctx(locked = true)))
        assertEquals(RefuseGesture, verdict(move, ctx(resolve = { if (it == held) null else it.index })))
    }

    // ---- Row 7 ----

    @Test
    fun `row07_aTargetThatResolvesNullIsStaleForEverySingleAndBulkEdit`() {
        val t = target(1)
        val gone = ctx(resolve = { null })
        val edits = listOf(
            gesture(t),
            accessibility(t),
            RowRemove(t),
            BulkRemove(listOf(t)),
            BulkPlayNext(listOf(t)),
            Add(1, At.HEAD, row = t),
        )
        for (edit in edits) assertEquals(RefuseStale(false), verdict(edit, gone), "edit=$edit")
    }

    @Test
    fun `row07_bulkWithAMissingKeyedTargetIsStale`() {
        val a = target(1)
        val b = target(2)
        val missing = target(3)
        val c = ctx(resolve = { if (it == missing) null else it.index })
        assertEquals(RefuseStale(false), verdict(BulkRemove(listOf(a, b, missing)), c))
        assertEquals(RefuseStale(false), verdict(BulkPlayNext(listOf(a, missing, b)), c))
    }

    @Test
    fun `row07_anEntryLessDuplicateReplacedAtTheSameIndexIsStale`() {
        val copy = target(2, id = "dup", entry = null)
        // The strict resolver found a different copy at the index, so it says null.
        val c = ctx(resolve = { null })
        assertEquals(RefuseStale(false), verdict(RowRemove(copy), c))
        assertEquals(RefuseStale(false), verdict(BulkRemove(listOf(target(1), copy)), c))
    }

    @Test
    fun `row07_aQueueRowMenuAddResolvingAReplacedRowIsStale`() {
        val row = target(2)
        assertEquals(RefuseStale(false), verdict(Add(1, At.HEAD, row = row), ctx(resolve = { null })))
    }

    // ---- Row 8 ----

    @Test
    fun `row08_aSingleTargetThatIsNotEligibleIsStale`() {
        val t = target(0)
        assertEquals(RefuseStale(false), verdict(RowRemove(t)))
        assertEquals(RefuseStale(false), verdict(gesture(t)))
        assertEquals(RefuseStale(false), verdict(accessibility(t)))
        assertEquals(RefuseStale(false), verdict(Add(1, At.END, row = t)))
    }

    @Test
    fun `row08_aTargetCrossingThePlayheadIsStaleAlone`() {
        val t = target(3)
        // It was upcoming when picked; the playhead has since moved past it.
        assertEquals(RefuseStale(false), verdict(RowRemove(t), ctx(eligible = { it > 5 })))
    }

    @Test
    fun `row08_aDesktopPlayingRowRemoveIsStale`() {
        val playing = target(0)
        val c = ctx(extendedEditing = false, undoSupported = false)
        assertEquals(RefuseStale(false), verdict(RowRemove(playing), c))
    }

    // ---- Row 9 ----

    @Test
    fun `row09_aBulkWhereNoTargetIsEligibleIsStale`() {
        val c = ctx(eligible = { false })
        assertEquals(RefuseStale(false), verdict(BulkRemove(listOf(target(1), target(2))), c))
        assertEquals(RefuseStale(false), verdict(BulkPlayNext(listOf(target(1), target(2))), c))
    }

    @Test
    fun `row09_aMixedBulkCrossingThePlayheadAppliesToTheEligibleOnly`() {
        val behind = target(1)
        val ahead = target(4)
        val c = ctx(eligible = { it > 2 })
        assertEquals(
            Apply(UndoEffect.OFFER, listOf(ahead), listOf(4)),
            verdict(BulkRemove(listOf(behind, ahead)), c),
        )
        assertEquals(
            Apply(UndoEffect.NONE, listOf(ahead), listOf(4)),
            verdict(BulkPlayNext(listOf(behind, ahead)), c),
        )
    }

    // ---- Row 10 ----

    @Test
    fun `row10_bulkRemoveOffersUndoWithEligibleTargetsInTimelineOrder`() {
        val a = target(5)
        val b = target(3)
        val c = target(4)
        val ineligible = target(0)
        // The live indices differ from the indices the screen saw.
        val live = mapOf(a to 9, b to 6, c to 7, ineligible to 0)
        val v = verdict(BulkRemove(listOf(a, ineligible, b, c)), ctx(resolve = { live[it] }))
        assertEquals(Apply(UndoEffect.OFFER, listOf(b, c, a), listOf(6, 7, 9)), v)
    }

    @Test
    fun `row10b_bulkPlayNextAppliesWithNoUndo`() {
        val a = target(4)
        val b = target(2)
        assertEquals(
            Apply(UndoEffect.NONE, listOf(b, a), listOf(2, 4)),
            verdict(BulkPlayNext(listOf(a, b))),
        )
    }

    @Test
    fun `row10_desktopBulkRemoveWithNoOfferAppliesNone`() {
        val v = verdict(BulkRemove(listOf(target(1), target(2))), ctx(undoSupported = false))
        assertEquals(Apply(UndoEffect.NONE, listOf(target(1), target(2)), listOf(1, 2)), v)
    }

    // ---- Rows 11 / 12 / 13 ----

    @Test
    fun `row11_gestureRemoveReleasedInTheCurrentOpeningOffersUndo`() {
        val v = verdict(gesture(target(1), releasedIn = 1), ctx(opening = 1))
        assertEquals(Apply(UndoEffect.OFFER, listOf(target(1)), listOf(1)), v)
    }

    @Test
    fun `row11b_rowRemoveWithUndoWhileOpenOffersUndo`() {
        val v = verdict(RowRemove(target(2)), ctx())
        assertEquals(Apply(UndoEffect.OFFER, listOf(target(2)), listOf(2)), v)
    }

    @Test
    fun `row11c_accessibilityRemoveOffersUndoWhenSupported`() {
        assertEquals(UndoEffect.OFFER, undoOf(verdict(accessibility(target(1)), ctx(undoSupported = true))))
    }

    @Test
    fun `row11c_accessibilityRemoveHasNoUndoWhenNotSupported`() {
        assertEquals(UndoEffect.NONE, undoOf(verdict(accessibility(target(1)), ctx(undoSupported = false))))
    }

    @Test
    fun `row11c_accessibilityRemoveOffersUndoAndALockedOneIsRefusedHost`() {
        assertEquals(UndoEffect.OFFER, undoOf(verdict(accessibility(target(1)))))
        assertEquals(RefuseHost, verdict(accessibility(target(1)), ctx(locked = true)))
    }

    @Test
    fun `row12_gestureRemoveReleasedInAnotherOpeningKeepsTheExistingNotice`() {
        // Closed and reopened after the release: opening moved from 0 to 1.
        val v = verdict(gesture(target(1), releasedIn = 0), ctx(opening = 1, phase = Phase.OPEN))
        assertEquals(UndoEffect.KEEP_EXISTING, undoOf(v))
    }

    @Test
    fun `row12_gestureRemoveAfterTheQueueIsDisposedKeepsTheExistingNotice`() {
        val v = verdict(gesture(target(1), releasedIn = 1), ctx(opening = 1, phase = Phase.CLOSED))
        assertEquals(UndoEffect.KEEP_EXISTING, undoOf(v))
    }

    @Test
    fun `row12_gestureRemoveWithoutUndoSupportKeepsTheExistingNotice`() {
        val v = verdict(gesture(target(1), releasedIn = 1), ctx(opening = 1, undoSupported = false))
        assertEquals(UndoEffect.KEEP_EXISTING, undoOf(v))
    }

    @Test
    fun `row12_rowRemoveWhenClosedOrWithoutUndoKeepsTheExistingNotice`() {
        assertEquals(UndoEffect.KEEP_EXISTING, undoOf(verdict(RowRemove(target(1)), ctx(phase = Phase.CLOSED))))
        assertEquals(UndoEffect.KEEP_EXISTING, undoOf(verdict(RowRemove(target(1)), ctx(undoSupported = false))))
    }

    @Test
    fun `row13_queueSwipeAppliesWithNoUndoAndNoCapCheck`() {
        val c = ctx(inParty = true, upcoming = PARTY_UPCOMING_LIMIT)
        val v = verdict(gesture(target(2), dir = Dir.QUEUE, releasedIn = 0), c)
        assertEquals(Apply(UndoEffect.NONE, listOf(target(2)), listOf(2)), v)
    }

    @Test
    fun `row13_dragMoveAppliesWithNoUndoAndNoCapCheck`() {
        val held = target(1)
        val c = ctx(inParty = true, upcoming = PARTY_UPCOMING_LIMIT)
        val v = verdict(DragMove(held, target(2), true), c)
        assertEquals(Apply(UndoEffect.NONE, listOf(held), listOf(1)), v)
    }

    // ---- Row 14 ----

    @Test
    fun `row14_clearOffersUndoWhenSupportedAndNotOtherwise`() {
        assertEquals(Apply(UndoEffect.OFFER), verdict(Clear, ctx(undoSupported = true)))
        assertEquals(Apply(UndoEffect.NONE), verdict(Clear, ctx(undoSupported = false)))
    }

    // ---- Rows 15-17 ----

    @Test
    fun `row15_undoOfAnotherNoticeIsStaleWithoutWithdrawing`() {
        assertEquals(RefuseStale(false), verdict(Undo(1L), ctx(currentNoticeId = 2L)))
        assertEquals(RefuseStale(false), verdict(Undo(1L), ctx(currentNoticeId = null)))
    }

    @Test
    fun `row15_staleNoticeAWithCurrentNoticeBIsStaleAndDoesNotWithdraw`() {
        val v = verdict(Undo(10L), ctx(currentNoticeId = 11L, noticeBelongs = { false }))
        assertEquals(RefuseStale(withdrawNotice = false), v)
    }

    @Test
    fun `row15b_noticeThatDoesNotBelongIsStaleAndWithdrawn`() {
        val v = verdict(Undo(1L), ctx(currentNoticeId = 1L, noticeBelongs = { false }, restoreInserts = { 2 }))
        assertEquals(RefuseStale(withdrawNotice = true), v)
    }

    @Test
    fun `row15c_noInsertsIsSatisfiedEvenOverTheCap`() {
        val c = ctx(currentNoticeId = 1L, inParty = true, upcoming = PARTY_UPCOMING_LIMIT, restoreInserts = { 0 })
        assertEquals(Apply(UndoEffect.SATISFIED), verdict(Undo(1L), c))
    }

    @Test
    fun `row16_undoWithNoRoomInTheFullPartyIsRefusedFull`() {
        val c = ctx(currentNoticeId = 1L, inParty = true, upcoming = PARTY_UPCOMING_LIMIT, restoreInserts = { 6 })
        assertEquals(RefuseFull, verdict(Undo(1L), c))
        assertEquals(RefuseFull, verdict(Undo(1L), ctx(currentNoticeId = 1L, inParty = true, upcoming = 40, restoreInserts = { 1 })))
    }

    @Test
    fun `row16b_undoThatFitsOnlyPartlyIsAPartialApply`() {
        val c = ctx(currentNoticeId = 1L, inParty = true, upcoming = 20, restoreInserts = { 6 })
        assertEquals(ApplyPartial(5), verdict(Undo(1L), c))
        assertEquals(ApplyPartial(1), verdict(Undo(1L), ctx(currentNoticeId = 1L, inParty = true, upcoming = 24, restoreInserts = { 2 })))
    }

    @Test
    fun `row16_undoExactlyAtThePartyCapApplies`() {
        val c = ctx(currentNoticeId = 1L, inParty = true, upcoming = 20, restoreInserts = { 5 })
        assertEquals(applyNone(), verdict(Undo(1L), c))
    }

    @Test
    fun `row16_partiallyRestoredUndoAtCapacity`() {
        // 24 upcoming; 2 removed, 1 already back: one insert fits, two do not.
        val fits = ctx(currentNoticeId = 1L, inParty = true, upcoming = 24, restoreInserts = { 1 })
        assertEquals(applyNone(), verdict(Undo(1L), fits))
        val partial = ctx(currentNoticeId = 1L, inParty = true, upcoming = 24, restoreInserts = { 2 })
        assertEquals(ApplyPartial(1), verdict(Undo(1L), partial))
        val full = ctx(currentNoticeId = 1L, inParty = true, upcoming = 25, restoreInserts = { 2 })
        assertEquals(RefuseFull, verdict(Undo(1L), full))
    }

    @Test
    fun `row17_undoOtherwiseAppliesWithNoUndoEffect`() {
        val c = ctx(currentNoticeId = 1L, restoreInserts = { 3 })
        assertEquals(applyNone(), verdict(Undo(1L), c))
        // Not in a party the cap is not asked, however big.
        val big = ctx(currentNoticeId = 1L, upcoming = 500, restoreInserts = { 50 })
        assertEquals(applyNone(), verdict(Undo(1L), big))
    }

    @Test
    fun `row15c_alreadySatisfiedUndoOverTheCapIsSatisfiedNotFull`() {
        val c = ctx(currentNoticeId = 4L, inParty = true, upcoming = 30, restoreInserts = { 0 })
        assertEquals(Apply(UndoEffect.SATISFIED), verdict(Undo(4L), c))
    }

    // ---- Rows 18-20 ----

    @Test
    fun `row18_addInAFullPartyIsRefusedFull`() {
        val c = ctx(inParty = true, upcoming = PARTY_UPCOMING_LIMIT)
        assertEquals(RefuseFull, verdict(Add(1, At.HEAD), c))
        assertEquals(RefuseFull, verdict(Add(5, At.END), ctx(inParty = true, upcoming = 40)))
    }

    @Test
    fun `row19_addBeyondTheFreeRoomIsPartial`() {
        assertEquals(ApplyPartial(5), verdict(Add(10, At.HEAD), ctx(inParty = true, upcoming = 20)))
        assertEquals(ApplyPartial(1), verdict(Add(2, At.END), ctx(inParty = true, upcoming = 24)))
    }

    @Test
    fun `row19_anEmptyPlayerBatchAddAtTheCapIsPartialWithOneExtra`() {
        val c = ctx(inParty = true, playerEmpty = true, upcoming = 0)
        assertEquals(ApplyPartial(26), verdict(Add(30, At.HEAD), c))
        assertEquals(applyNone(), verdict(Add(26, At.HEAD), c))
    }

    @Test
    fun `row20_addThatFitsApplies`() {
        assertEquals(applyNone(), verdict(Add(5, At.HEAD), ctx(inParty = true, upcoming = 20)))
        assertEquals(applyNone(), verdict(Add(1, At.END), ctx(inParty = true, upcoming = 24)))
    }

    @Test
    fun `row20_addOutsideAPartyAppliesAtAnySize`() {
        assertEquals(applyNone(), verdict(Add(500, At.HEAD), ctx(inParty = false, upcoming = 400)))
    }

    @Test
    fun `row20_addOfAQueueRowReturnsThatTarget`() {
        val row = target(3)
        assertEquals(
            Apply(UndoEffect.NONE, listOf(row), listOf(3)),
            verdict(Add(1, At.HEAD, row = row)),
        )
    }

    @Test
    fun `partyUpcomingLimitIs25`() {
        assertEquals(25, PARTY_UPCOMING_LIMIT)
    }

    // ---- Outcome ----

    @Test
    fun `outcome_appliedRemoveWithOfferOffersTheRemoval`() {
        val r = removal("a")
        val out = QueueEditGate.outcome(op(RowRemove(target(1)), UndoEffect.OFFER), Applied(1, r), gen)
        assertEquals(Outcome(NoticeEffect.Offer(r), SelectionEffect.Keep), out)
    }

    @Test
    fun `outcome_appliedKeepExistingAndNoneKeepTheNotice`() {
        val r = removal("a")
        for (undo in listOf(UndoEffect.KEEP_EXISTING, UndoEffect.NONE)) {
            val out = QueueEditGate.outcome(op(RowRemove(target(1)), undo), Applied(1, r))
            assertEquals(NoticeEffect.Keep, out.notice, "undo=$undo")
        }
    }

    @Test
    fun `outcome_appliedZeroRowsDoesNothing`() {
        val out = QueueEditGate.outcome(op(BulkRemove(listOf(target(1))), UndoEffect.OFFER), Applied(0, removal("a")))
        assertEquals(Outcome.NOTHING, out)
    }

    @Test
    fun `outcome_bulkAppliedClearsSelectionWhenItsVersionIsUnchanged`() {
        val r = removal("a", "b")
        val out = QueueEditGate.outcome(op(BulkRemove(listOf(target(1), target(2))), UndoEffect.OFFER), Applied(2, r))
        assertEquals(Outcome(NoticeEffect.Offer(r), SelectionEffect.Clear), out)
    }

    @Test
    fun `outcome_bulkAppliedKeepsSelectionWhenItsVersionChanged`() {
        val r = removal("a", "b")
        val now = gen.copy(selectionVersion = gen.selectionVersion + 1)
        val out = QueueEditGate.outcome(op(BulkRemove(listOf(target(1), target(2))), UndoEffect.OFFER), Applied(2, r), now)
        assertEquals(SelectionEffect.Keep, out.selection)
    }

    @Test
    fun `outcome_partialOffersOnlyThePartialRemovalAndClearsASelection`() {
        val r = removal("a")
        val out = QueueEditGate.outcome(op(BulkRemove(listOf(target(1), target(2))), UndoEffect.OFFER), Partial(1, r))
        assertEquals(Outcome(NoticeEffect.Offer(r), SelectionEffect.Clear), out)
    }

    @Test
    fun `outcome_partialOfZeroDoesNothing`() {
        val out = QueueEditGate.outcome(op(BulkRemove(listOf(target(1))), UndoEffect.OFFER), Partial(0, removal("a")))
        assertEquals(Outcome.NOTHING, out)
    }

    @Test
    fun `outcome_noOpAndFailedKeepNoticeAndSelection`() {
        for (result in listOf(NoOp, Failed)) {
            val out = QueueEditGate.outcome(op(BulkRemove(listOf(target(1))), UndoEffect.OFFER), result)
            assertEquals(Outcome(NoticeEffect.Keep, SelectionEffect.Keep), out, "result=$result")
        }
    }

    @Test
    fun `outcome_anEmptyClearProducesNoUndo`() {
        val out = QueueEditGate.outcome(op(Clear, UndoEffect.OFFER), NoOp)
        assertEquals(Outcome(NoticeEffect.Keep, SelectionEffect.Keep), out)
    }

    @Test
    fun `outcome_undoAppliedOrSatisfiedConsumesTheNoticeWhenItIsStillTheSame`() {
        val undo = op(Undo(7L))
        assertEquals(NoticeEffect.Consume, QueueEditGate.outcome(undo, Applied(2)).notice)
        assertEquals(NoticeEffect.Consume, QueueEditGate.outcome(undo, Satisfied).notice)
    }

    @Test
    fun `outcome_undoKeepsTheNoticeWhenANewerOneReplacedIt`() {
        val undo = op(Undo(7L))
        val now = gen.copy(noticeId = 8L)
        assertEquals(NoticeEffect.Keep, QueueEditGate.outcome(undo, Applied(2), now).notice)
        assertEquals(NoticeEffect.Keep, QueueEditGate.outcome(undo, Satisfied, now).notice)
        assertEquals(NoticeEffect.Keep, QueueEditGate.outcome(undo, Restore(setOf(0), 1), now).notice)
    }

    @Test
    fun `outcome_undoRestoringEverythingConsumesTheNotice`() {
        val out = QueueEditGate.outcome(op(Undo(7L), notice = removal("a", "b")), Restore(setOf(0, 1), 2))
        assertEquals(Outcome(NoticeEffect.Consume, SelectionEffect.Keep), out)
    }

    @Test
    fun `outcome_undoRestoringPartlyReoffersOnlyTheRowsNotInserted`() {
        val notice = removal("a", "b", "c", "d")
        val out = QueueEditGate.outcome(op(Undo(7L), notice = notice), Restore(setOf(0, 2), 4))
        val reoffer = assertIs<NoticeEffect.Reoffer>(out.notice)
        assertEquals(listOf("b", "d"), reoffer.removal.rows.map { it.song.videoId })
        assertEquals(SelectionEffect.Keep, out.selection)
    }

    @Test
    fun `outcome_undoRestoringNothingKeepsTheNotice`() {
        val out = QueueEditGate.outcome(op(Undo(7L), notice = removal("a")), Restore(emptySet(), 1))
        assertEquals(NoticeEffect.Keep, out.notice)
    }

    @Test
    fun `outcome_bulkMoveFullyMovedClearsTheSelection`() {
        val moved = listOf(target(1), target(2))
        val out = QueueEditGate.outcome(op(BulkPlayNext(moved)), Move(moved, emptyList()))
        assertEquals(Outcome(NoticeEffect.Keep, SelectionEffect.Clear), out)
    }

    @Test
    fun `outcome_bulkMovePartlyMovedNarrowsToTheRestAfterTheLastMoved`() {
        val a = target(1)
        val b = target(2)
        val c = target(3)
        val out = QueueEditGate.outcome(op(BulkPlayNext(listOf(a, b, c))), Move(listOf(a, b), listOf(c)))
        assertEquals(SelectionEffect.Narrow(listOf(c), b), out.selection)
        assertEquals(NoticeEffect.Keep, out.notice)
    }

    @Test
    fun `outcome_bulkMoveKeepsTheSelectionWhenItsVersionChanged`() {
        val moved = listOf(target(1))
        val now = gen.copy(selectionVersion = gen.selectionVersion + 1)
        assertEquals(SelectionEffect.Keep, QueueEditGate.outcome(op(BulkPlayNext(moved)), Move(moved, emptyList()), now).selection)
        assertEquals(
            SelectionEffect.Keep,
            QueueEditGate.outcome(op(BulkPlayNext(moved + target(2))), Move(moved, listOf(target(2))), now).selection,
        )
    }

    @Test
    fun `outcome_nonBulkMoveKeepsTheSelection`() {
        val held = target(1)
        val out = QueueEditGate.outcome(op(DragMove(held, target(2), true)), Move(listOf(held), emptyList()))
        assertEquals(Outcome(NoticeEffect.Keep, SelectionEffect.Keep), out)
    }

    @Test
    fun `outcome_anOfferWhoseGenerationChangedIsDropped`() {
        val r = removal("a")
        val edit = RowRemove(target(1))
        val changes = listOf(
            "opening" to gen.copy(opening = gen.opening + 1),
            "notice" to gen.copy(noticeId = 99L),
            "lockEpoch" to gen.copy(lockEpoch = gen.lockEpoch + 1),
        )
        for ((name, now) in changes) {
            val out = QueueEditGate.outcome(op(edit, UndoEffect.OFFER), Applied(1, r), now)
            assertEquals(NoticeEffect.Keep, out.notice, name)
        }
    }

    @Test
    fun `outcome_aCloseAndASelectionChangeBetweenApplyAndOutcomeOfferNothingAndTouchNothing`() {
        val now = gen.copy(opening = gen.opening + 1, selectionVersion = gen.selectionVersion + 1)
        val out = QueueEditGate.outcome(
            op(BulkRemove(listOf(target(1), target(2))), UndoEffect.OFFER),
            Applied(2, removal("a", "b")),
            now,
        )
        assertEquals(Outcome(NoticeEffect.Keep, SelectionEffect.Keep), out)
    }

    private fun RowRemove(t: QueueEdits.Target) = QueueEditGate.RowRemove(t)
}
