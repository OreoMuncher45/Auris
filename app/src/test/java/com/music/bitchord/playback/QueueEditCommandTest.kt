package com.music.bitchord.playback

import android.os.Bundle
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.SessionResult
import androidx.test.core.app.ApplicationProvider
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import com.music.bitchord.data.model.QueueTier
import com.music.bitchord.data.model.Song
import com.music.bitchord.ui.player.QueueEditing
import com.music.bitchord.ui.player.QueueSelectionHandle
import com.music.bitchord.ui.player.QueueUiState
import com.music.bitchord.ui.player.QueueUndoKind
import com.music.bitchord.ui.player.QueueUndoNotice
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * [ACTION_QUEUE_EDIT] as the service carries it out on a real player, and
 * [QueueEditHost] driving it: the outcome follows the service's answer, never
 * the controller's masked timeline.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class QueueEditCommandTest {

    private lateinit var exo: ExoPlayer

    /** The session's door, with calls that can be refused (a lock that went on mid-edit). */
    private inner class Door(player: Player) : ForwardingPlayer(player) {
        var movesAllowed = Int.MAX_VALUE
        var removesAllowed = Int.MAX_VALUE
        var addsAllowed = Int.MAX_VALUE
        var movesIgnored = false

        override fun moveMediaItem(currentIndex: Int, newIndex: Int) {
            if (movesIgnored || movesAllowed-- <= 0) return
            super.moveMediaItem(currentIndex, newIndex)
        }

        override fun removeMediaItem(index: Int) {
            if (removesAllowed-- <= 0) return
            super.removeMediaItem(index)
        }

        override fun removeMediaItems(fromIndex: Int, toIndex: Int) {
            if (removesAllowed-- <= 0) return
            super.removeMediaItems(fromIndex, toIndex)
        }

        override fun addMediaItem(index: Int, mediaItem: MediaItem) {
            if (addsAllowed-- <= 0) return
            super.addMediaItem(index, mediaItem)
        }

        override fun addMediaItems(index: Int, mediaItems: List<MediaItem>) {
            if (addsAllowed-- <= 0) return
            super.addMediaItems(index, mediaItems)
        }
    }

    private fun song(id: String, entry: String? = "q-$id", tier: QueueTier = QueueTier.CONTEXT) =
        Song(videoId = id, title = id, artist = "", thumbnailUrl = null, queueTier = tier, queueEntryId = entry)

    private fun load(vararg songs: Song): List<Song> {
        exo.setMediaItems(songs.map { it.toMediaItem() })
        return songs.toList()
    }

    private fun ids() = (0 until exo.mediaItemCount).map { exo.getMediaItemAt(it).mediaId }
    private fun tiers() = (0 until exo.mediaItemCount).map { exo.getMediaItemAt(it).queueTier }
    private fun target(queue: List<Song>, index: Int) = QueueEdits.drawnTarget(queue, index)!!

    private val toItem: (Song) -> MediaItem = { handedBackQueueItem(it.toMediaItem(), isMissingFile = { false }) }

    @Before
    fun setUp() {
        exo = ExoPlayer.Builder(ApplicationProvider.getApplicationContext()).build()
    }

    @After
    fun tearDown() = exo.release()

    // ---- The service's edit ----

    @Test
    fun aContextRowMoveIsRetaggedToUserQueueInTheSameTurnAndKeepsItsPayload() {
        val q = load(song("now"), song("c1"), song("c2"))
        val uri = exo.getMediaItemAt(2).localConfiguration?.uri
        val result = exo.moveQueueRowsToUser(listOf(target(q, 2)), toHead = true)
        assertEquals(QueueEditGate.Move(listOf(target(q, 2)), emptyList()), result)
        assertEquals(listOf("now", "c2", "c1"), ids())
        assertEquals(QueueTier.USER_QUEUE, exo.getMediaItemAt(1).queueTier)
        assertEquals("q-c2", exo.getMediaItemAt(1).queueEntryId)
        assertEquals(uri, exo.getMediaItemAt(1).localConfiguration?.uri)
    }

    @Test
    fun bulkPlayNextKeepsTimelineOrderWithAnInsertionCursor() {
        val q = load(song("now"), song("u1", tier = QueueTier.USER_QUEUE), song("c1"), song("c2"), song("c3"))
        val result = exo.moveQueueRowsToUser(listOf(target(q, 4), target(q, 2)), toHead = true)
        assertTrue(result is QueueEditGate.Move)
        assertEquals(listOf("now", "c1", "c3", "u1", "c2"), ids())
        assertEquals(QueueTier.USER_QUEUE, tiers()[1])
        assertEquals(QueueTier.USER_QUEUE, tiers()[2])
        assertEquals(QueueTier.CONTEXT, tiers()[4])
    }

    @Test
    fun swipeToQueueAtTheEndGoesAfterTheLastQueuedRow() {
        val q = load(song("now"), song("u1", tier = QueueTier.USER_QUEUE), song("c1"), song("c2"))
        exo.moveQueueRowsToUser(listOf(target(q, 3)), toHead = false)
        assertEquals(listOf("now", "u1", "c2", "c1"), ids())
    }

    @Test
    fun aRetryOfTheRowsLeftBehindGoesAfterTheLastRowThatMoved() {
        val q = load(song("now"), song("c1", tier = QueueTier.USER_QUEUE), song("u2", tier = QueueTier.USER_QUEUE), song("c3"))
        exo.moveQueueRowsToUser(listOf(target(q, 3)), toHead = true, after = target(q, 1))
        assertEquals(listOf("now", "c1", "c3", "u2"), ids())
    }

    @Test
    fun entrylessTargetsAreFollowedThroughTheEditsOwnMoves() {
        val a = song("a", entry = null)
        val q = load(song("now"), song("u", tier = QueueTier.USER_QUEUE), a, song("x"), a)
        val result = exo.moveQueueRowsToUser(listOf(target(q, 2), target(q, 4)), toHead = true)
        assertEquals(2, (result as QueueEditGate.Move).moved.size)
        assertEquals(listOf("now", "a", "a", "u", "x"), ids())
        assertEquals(listOf(QueueTier.CONTEXT, QueueTier.USER_QUEUE, QueueTier.USER_QUEUE, QueueTier.USER_QUEUE, QueueTier.CONTEXT), tiers())
    }

    @Test
    fun anEntrylessTargetFromAnotherVersionOfTheQueueIsRefused() {
        val a = song("a", entry = null)
        val drawn = listOf(song("now"), a, song("b"))
        load(song("now"), a, song("b"), song("auto"))
        assertEquals(QueueEditGate.Failed, exo.removeQueueRows(listOf(target(drawn, 1))))
        assertEquals(listOf("now", "a", "b", "auto"), ids())
    }

    @Test
    fun aBulkEditWhoseKeyedRowLeftAfterApprovalIsRefusedWhole() {
        val q = load(song("now"), song("a"), song("b"), song("c"))
        val targets = listOf(target(q, 1), target(q, 2))
        // b leaves between the host's verdict and the service's turn.
        exo.removeMediaItem(2)
        assertEquals(QueueEditGate.Failed, QueueEditWire.resultFrom(handleQueueEdit(exo, QueueEditWire.remove(targets), { false }, toItem), targets))
        assertEquals(QueueEditGate.Failed, QueueEditWire.resultFrom(handleQueueEdit(exo, QueueEditWire.move(targets, toHead = false), { false }, toItem), targets))
        assertEquals(listOf("now", "a", "c"), ids())
        assertEquals(QueueTier.CONTEXT, tiers()[1])
    }

    @Test
    fun aNoncontiguousMoveFailingAfterTheFirstRowLeavesEveryRowPresent() {
        val q = load(song("now"), song("c1"), song("c2"), song("c3"))
        val door = Door(exo).apply { movesAllowed = 1 }
        val result = door.moveQueueRowsToUser(listOf(target(q, 2), target(q, 3)), toHead = true) as QueueEditGate.Move
        assertEquals(listOf(target(q, 2)), result.moved)
        assertEquals(listOf(target(q, 3)), result.notMoved)
        assertEquals(listOf("now", "c2", "c1", "c3"), ids())
        // What moved is retagged; what did not, is not.
        assertEquals(QueueTier.USER_QUEUE, exo.getMediaItemAt(1).queueTier)
        assertEquals(QueueTier.CONTEXT, exo.getMediaItemAt(3).queueTier)
        // The screen narrows the selection to the rest and retries after c2.
        val op = QueueEditGate.Operation(
            QueueEditGate.BulkPlayNext(listOf(target(q, 2), target(q, 3))),
            QueueEditGate.Apply(QueueEditGate.UndoEffect.NONE),
            QueueEditGate.Gen(0, 0, null, 3),
        )
        assertEquals(
            QueueEditGate.SelectionEffect.Narrow(listOf(target(q, 3)), target(q, 2)),
            QueueEditGate.outcome(op, result).selection,
        )
        // The retry goes after c2, not to the head.
        exo.moveQueueRowsToUser(result.notMoved, toHead = true, after = result.moved.last())
        assertEquals(listOf("now", "c2", "c3", "c1"), ids())
    }

    @Test
    fun aStepConfirmationMismatchStopsTheEdit() {
        val q = load(song("now"), song("c1"), song("c2"))
        val door = Door(exo).apply { movesIgnored = true }
        assertEquals(QueueEditGate.Failed, door.moveQueueRowsToUser(listOf(target(q, 2)), toHead = true))
        assertEquals(listOf("now", "c1", "c2"), ids())
        // Not moved, so not retagged either.
        assertEquals(QueueTier.CONTEXT, exo.getMediaItemAt(2).queueTier)
    }

    @Test
    fun aPartiallyAppliedRemoveReportsOnlyTheRowsThatWent() {
        val q = load(song("now"), song("a"), song("b"), song("c"), song("d"))
        val door = Door(exo).apply { removesAllowed = 1 }
        val result = door.removeQueueRows(listOf(target(q, 1), target(q, 3))) as QueueEditGate.Partial
        // Last run first: d's neighbour c went, a stayed.
        assertEquals(1, result.applied)
        assertEquals(listOf("c"), result.removal!!.rows.map { it.song.videoId })
        assertEquals(listOf("now", "a", "b", "d"), ids())
    }

    @Test
    fun aPartialRestoreOfTwoIdenticalEntrylessRowsReoffersTheOneStillOut() {
        val a = song("a", entry = null)
        val q = load(song("now"), a, song("x"), a, song("y"))
        val removal = (exo.removeQueueRows(listOf(target(q, 1), target(q, 3))) as QueueEditGate.Applied).removal!!
        assertEquals(listOf("now", "x", "y"), ids())
        // Entry-less rows are never already back: both count.
        assertEquals(2, exo.restoreInserts(removal))
        val door = Door(exo).apply { addsAllowed = 1 }
        val result = door.restoreQueueRows(removal, toItem) as QueueEditGate.Restore
        assertEquals(setOf(0), result.inserted)
        assertEquals(4, exo.mediaItemCount)
        val op = QueueEditGate.Operation(QueueEditGate.Undo(7L), QueueEditGate.Apply(QueueEditGate.UndoEffect.NONE), QueueEditGate.Gen(0, 0, 7L, 0), removal)
        val reoffer = QueueEditGate.outcome(op, result).notice as QueueEditGate.NoticeEffect.Reoffer
        assertEquals(listOf(removal.rows[1]), reoffer.removal.rows)
    }

    @Test
    fun aPartlyRestoredUndoAtCapacityCountsOnlyTheRowNotBack() {
        // 24 upcoming, 2 removed, 1 already back: one insert, which fits.
        val rows = (1..26).map { song("s$it") }
        val q = load(song("now"), *rows.toTypedArray())
        val removal = (exo.removeQueueRows(listOf(target(q, 1), target(q, 2))) as QueueEditGate.Applied).removal!!
        exo.addMediaItem(1, q[1].toMediaItem())
        assertEquals(1, exo.restoreInserts(removal))
        val verdict = QueueEditGate.verdict(
            QueueEditGate.Undo(1L),
            QueueEditGate.Ctx(inParty = true, upcoming = 25, currentNoticeId = 1L, restoreInserts = { exo.restoreInserts(removal) }),
        )
        assertEquals(QueueEditGate.RefuseFull, verdict)
        exo.removeMediaItem(exo.mediaItemCount - 1)
        val fits = QueueEditGate.verdict(
            QueueEditGate.Undo(1L),
            QueueEditGate.Ctx(inParty = true, upcoming = 24, currentNoticeId = 1L, restoreInserts = { exo.restoreInserts(removal) }),
        )
        assertEquals(QueueEditGate.Apply(QueueEditGate.UndoEffect.NONE), fits)
    }

    @Test
    fun aCapacityRaceRestoresOnlyThePrefixThatFitsAndSaysItWasCapped() {
        // The host saw room for both rows; a party add used it before the service ran.
        val rows = (1..24).map { song("s$it") }
        val q = load(song("now"), *rows.toTypedArray())
        val removal = (exo.removeQueueRows(listOf(target(q, 1), target(q, 2))) as QueueEditGate.Applied).removal!!
        assertEquals(22, exo.mediaItemCount - 1)
        assertEquals(
            QueueEditGate.ApplyPartial(1),
            QueueEditGate.verdict(
                QueueEditGate.Undo(1L),
                QueueEditGate.Ctx(inParty = true, upcoming = 24, currentNoticeId = 1L, restoreInserts = { exo.restoreInserts(removal) }),
            ),
        )
        // Room shrank to one before the command ran.
        exo.addMediaItems(exo.mediaItemCount, listOf(song("late1").toMediaItem(), song("late2").toMediaItem()))
        val result = exo.restoreQueueRows(removal, toItem, upcomingLimit = PARTY_UPCOMING_LIMIT) as QueueEditGate.Restore
        assertEquals(setOf(0), result.inserted)
        assertTrue(result.capped)
        assertEquals(PARTY_UPCOMING_LIMIT, exo.mediaItemCount - 1)
        // No room at all: nothing goes in, still capped, still no overflow.
        val none = exo.restoreQueueRows(removal, toItem, upcomingLimit = PARTY_UPCOMING_LIMIT) as QueueEditGate.Restore
        assertEquals(setOf(0), none.inserted)
        assertTrue(none.capped)
        assertEquals(PARTY_UPCOMING_LIMIT, exo.mediaItemCount - 1)
        // The answer survives the wire.
        assertEquals(result, QueueEditWire.resultFrom(QueueEditWire.result(result)))
    }

    @Test
    fun aRetryAfterAPartialRestoreReplansTheRemainderAgainstTheChangedQueue() {
        val a = song("a", entry = null)
        val q = load(song("now"), a, song("x"), a, song("y"))
        val removal = (exo.removeQueueRows(listOf(target(q, 1), target(q, 3))) as QueueEditGate.Applied).removal!!
        // Room for one row: the first goes back, the notice keeps the second.
        exo.addMediaItems(exo.mediaItemCount, (1..22).map { song("p$it").toMediaItem() })
        val first = exo.restoreQueueRows(removal, toItem, upcomingLimit = PARTY_UPCOMING_LIMIT) as QueueEditGate.Restore
        assertEquals(setOf(0), first.inserted)
        assertTrue(first.capped)
        val op = QueueEditGate.Operation(QueueEditGate.Undo(7L), QueueEditGate.Apply(QueueEditGate.UndoEffect.NONE), QueueEditGate.Gen(0, 0, 7L, 0), removal)
        val rest = (QueueEditGate.outcome(op, first).notice as QueueEditGate.NoticeEffect.Reoffer).removal
        assertEquals(listOf(removal.rows[1]), rest.rows)
        // The anchors move: the party removes the row after which the first went, and room opens.
        val before = ids()
        exo.removeMediaItems(exo.mediaItemCount - 10, exo.mediaItemCount)
        assertEquals(before.size - 10, ids().size)
        // The entry-less twin that is back does not satisfy the remainder.
        assertEquals(1, exo.restoreInserts(rest))
        val retry = exo.restoreQueueRows(rest, toItem, upcomingLimit = PARTY_UPCOMING_LIMIT) as QueueEditGate.Restore
        assertEquals(setOf(0), retry.inserted)
        assertEquals(1, retry.total)
        assertTrue(!retry.capped)
        assertEquals(2, ids().count { it == "a" })
    }

    @Test
    fun aOneRowUndoGoesThroughTheSessionsListAddSoThePartyHearsOfIt() {
        val q = load(song("now"), song("a"), song("b"))
        val removal = (exo.removeQueueRows(listOf(target(q, 1))) as QueueEditGate.Applied).removal!!
        // Like the session's door: only the list add is overridden, and it marks user intent.
        var intents = 0
        val door = object : ForwardingPlayer(exo) {
            override fun addMediaItems(index: Int, mediaItems: List<MediaItem>) {
                intents++
                super.addMediaItems(index, mediaItems)
            }
        }
        assertEquals(QueueEditGate.Restore(setOf(0), 1), door.restoreQueueRows(removal, toItem))
        assertEquals(1, intents)
        assertEquals(listOf("now", "a", "b"), ids())
    }

    @Test
    fun aMoveOfTheSoleUndoWitnessKeepsTheNoticesQueue() {
        val q = load(song("now"), song("a"), song("b"))
        val removal = (exo.removeQueueRows(listOf(target(q, 1))) as QueueEditGate.Applied).removal!!
        assertEquals(setOf("e:q-b"), removal.witnesses)
        exo.moveQueueRowsToUser(listOf(QueueEdits.Target(1, q[2])), toHead = true)
        assertTrue(exo.removalBelongs(removal))
        assertTrue(exo.restoreQueueRows(removal, toItem) is QueueEditGate.Restore)
    }

    @Test
    fun anEmptyClearIsANoOp() {
        load(song("now"), song("c1"))
        assertEquals(QueueEditGate.NoOp, exo.clearUserQueueRows())
    }

    @Test
    fun theCommandRefusesWhileLockedAndChangesNothing() {
        val q = load(song("now"), song("a"))
        val answer = handleQueueEdit(exo, QueueEditWire.remove(listOf(target(q, 1))), locked = { true }, toItem)
        assertEquals(QueueEditGate.Failed, QueueEditWire.resultFrom(answer))
        assertEquals(listOf("now", "a"), ids())
    }

    @Test
    fun aRetagOnlyPlayNextIsReportedAsTheUsersQueueEdit() {
        // c1 already sits right after what is playing: Play next only retags it.
        val q = load(song("now"), song("c1"), song("c2"))
        val targets = listOf(target(q, 1))
        var intents = 0
        val answer = handleQueueEdit(exo, QueueEditWire.move(targets, toHead = true), { false }, toItem, onUserIntent = { intents++ })
        assertEquals(QueueEditGate.Move(targets, emptyList()), QueueEditWire.resultFrom(answer, targets))
        assertEquals(listOf("now", "c1", "c2"), ids())
        assertEquals(QueueTier.USER_QUEUE, tiers()[1])
        assertEquals(1, intents)
        // A real move reports itself through the door: no second report here.
        val q2 = listOf(song("now"), song("c1", tier = QueueTier.USER_QUEUE), song("c2"))
        load(*q2.toTypedArray())
        handleQueueEdit(exo, QueueEditWire.move(listOf(target(q2, 2)), toHead = true), { false }, toItem, onUserIntent = { intents++ })
        assertEquals(listOf("now", "c2", "c1"), ids())
        assertEquals(1, intents)
    }

    @Test
    fun aPartyUndoRestoresOnlyWhatStillFitsUnderTheUpcomingLimit() {
        // 25 upcoming; two removed (23), then the party adds a row (24) before the Undo runs.
        val q = load(song("now"), *(1..25).map { song("s$it") }.toTypedArray())
        val targets = listOf(target(q, 1), target(q, 2))
        val removal = (QueueEditWire.resultFrom(handleQueueEdit(exo, QueueEditWire.remove(targets), { false }, toItem), targets) as QueueEditGate.Applied).removal!!
        exo.addMediaItem(song("late").toMediaItem())
        val answer = handleQueueEdit(exo, QueueEditWire.restore(removal), { false }, toItem, inParty = { true })
        // One row fits: the first in plan order goes back, and only it is named.
        assertEquals(QueueEditGate.Restore(setOf(0), 2, capped = true), QueueEditWire.resultFrom(answer))
        assertEquals(PARTY_UPCOMING_LIMIT, exo.mediaItemCount - 1)
        // Full: nothing more goes in.
        val full = handleQueueEdit(exo, QueueEditWire.restore(removal), { false }, toItem, inParty = { true })
        assertEquals(QueueEditGate.Restore(setOf(0), 2, capped = true), QueueEditWire.resultFrom(full))
        assertEquals(PARTY_UPCOMING_LIMIT, exo.mediaItemCount - 1)
        // Outside a party the limit does not apply.
        handleQueueEdit(exo, QueueEditWire.restore(removal), { false }, toItem)
        assertEquals(PARTY_UPCOMING_LIMIT + 1, exo.mediaItemCount - 1)
    }

    @Test
    fun theCommandRoundTripsARemovalAndItsRestore() {
        val q = load(song("now"), song("a", tier = QueueTier.USER_QUEUE), song("b"))
        val targets = listOf(target(q, 1))
        val removed = QueueEditWire.resultFrom(handleQueueEdit(exo, QueueEditWire.remove(targets), { false }, toItem), targets)
        val removal = (removed as QueueEditGate.Applied).removal!!
        assertEquals(QueueTier.USER_QUEUE, removal.rows.single().song.queueTier)
        assertEquals("q-a", removal.rows.single().song.queueEntryId)
        val restored = QueueEditWire.resultFrom(handleQueueEdit(exo, QueueEditWire.restore(removal), { false }, toItem))
        assertEquals(QueueEditGate.Restore(setOf(0), 1), restored)
        assertEquals(listOf("now", "a", "b"), ids())
        assertEquals(QueueTier.USER_QUEUE, exo.getMediaItemAt(1).queueTier)
    }

    @Test
    fun onlyThisAppsOwnControllerMaySendAQueueEdit() {
        assertTrue(isQueueEditCaller("com.music.bitchord", 10123, "com.music.bitchord", 10123))
        // Another app, even one claiming this package name from another uid.
        assertFalse(isQueueEditCaller("com.example.other", 10456, "com.music.bitchord", 10123))
        assertFalse(isQueueEditCaller("com.music.bitchord", 10456, "com.music.bitchord", 10123))
        assertFalse(isQueueEditCaller("com.example.other", 10123, "com.music.bitchord", 10123))
    }

    // ---- The host, driving the service's edit ----

    private class Selection : QueueSelectionHandle {
        override var version = 5
        var cleared = false
        var narrowed: List<QueueEdits.Target>? = null
        override fun clear() { cleared = true; version++ }
        override fun narrow(targets: List<QueueEdits.Target>) { narrowed = targets; version++ }
    }

    private var hostRefusals = 0
    private var fullRefusals = 0

    private fun host(
        editing: QueueEditing,
        player: Player = exo,
        locked: Boolean = false,
        inParty: Boolean = false,
        send: (Bundle) -> ListenableFuture<SessionResult>? = { args ->
            Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS, handleQueueEdit(player, args, { locked }, toItem)))
        },
    ): QueueEditHost {
        var id = 100L
        editing.ui = { QueueUiState(QueueEditGate.Phase.OPEN, 0, editing.selection != null, false, editing.selection?.version ?: 0) }
        return QueueEditHost(
            editing = editing,
            player = { exo },
            send = send,
            locked = { locked },
            inParty = { inParty },
            swipeToPlayNext = { true },
            onRefusedByHost = { hostRefusals++ },
            onQueueFull = { fullRefusals++ },
            executor = { it.run() },
            newNoticeId = { ++id },
        )
    }

    private fun swipeRemove(target: QueueEdits.Target) =
        QueueEditGate.SwipeCommit(QueueEditGate.Dir.REMOVE, target, releasedIn = 0, lockEpochAtStart = 0)

    @Test
    fun aSwipeRemoveOffersUndoFromTheServicesAnswerAndUndoConsumesIt() {
        val q = load(song("now"), song("a"), song("b"))
        val editing = QueueEditing()
        val host = host(editing)
        assertTrue(host.submit(swipeRemove(target(q, 1))))
        val notice = editing.undo!!
        assertEquals(QueueUndoKind.RemovedOne("a"), notice.kind)
        assertEquals(listOf("now", "b"), ids())
        // The bar stays up until the answer: then the notice is used up.
        assertFalse(notice.onUndo())
        assertNull(editing.undo)
        assertEquals(listOf("now", "a", "b"), ids())
        assertEquals(0, editing.inOperation)
    }

    @Test
    fun theOutcomeFollowsTheServicesAnswerNotTheMaskedTimeline() {
        val q = load(song("now"), song("a"))
        val editing = QueueEditing()
        // The gate applies it; the service answers that nothing was done.
        val host = host(editing, send = { Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS, QueueEditWire.result(QueueEditGate.Failed))) })
        assertTrue(host.submit(swipeRemove(target(q, 1))))
        assertNull(editing.undo)
    }

    @Test
    fun aLockedEditSaysSoAndChangesNothing() {
        val q = load(song("now"), song("a"))
        val editing = QueueEditing()
        val host = host(editing, locked = true)
        assertFalse(host.submit(QueueEditGate.RowRemove(target(q, 1))))
        assertEquals(1, hostRefusals)
        assertEquals(listOf("now", "a"), ids())
    }

    @Test
    fun anUndoThatWouldOverfillThePartyQueueSaysSoAndKeepsTheNotice() {
        val q = load(song("now"), *(1..25).map { song("s$it") }.toTypedArray())
        val editing = QueueEditing()
        val host = host(editing, inParty = true)
        host.submit(swipeRemove(target(q, 1)))
        val notice = editing.undo!!
        exo.addMediaItem(song("late").toMediaItem())
        notice.onUndo()
        assertEquals(1, fullRefusals)
        assertTrue(editing.undo === notice)
    }

    @Test
    fun aPartialBulkPlayNextNarrowsTheSelectionAndRemembersTheRetryAnchor() {
        val q = load(song("now"), song("c1"), song("c2"), song("c3"))
        val editing = QueueEditing()
        val selection = Selection()
        editing.selection = selection
        val door = Door(exo).apply { movesAllowed = 1 }
        val host = host(editing, player = door)
        assertTrue(host.submit(QueueEditGate.BulkPlayNext(listOf(target(q, 2), target(q, 3)))))
        assertEquals(listOf(target(q, 3)), selection.narrowed)
        assertEquals(selection.version to target(q, 2), editing.retryAfter)
        assertEquals(4, exo.mediaItemCount)
    }

    @Test
    fun aBulkRemoveRefusedAsStaleKeepsTheSelection() {
        val q = load(song("now"), song("a"), song("b"))
        val editing = QueueEditing()
        val selection = Selection()
        editing.selection = selection
        val host = host(editing)
        val gone = QueueEdits.Target(5, song("gone"))
        assertFalse(host.submit(QueueEditGate.BulkRemove(listOf(target(q, 1), gone))))
        assertFalse(selection.cleared)
        assertEquals(listOf("now", "a", "b"), ids())
    }

    @Test
    fun aCloseBetweenApplyAndAnswerDropsTheOffer() {
        val q = load(song("now"), song("a"), song("b"))
        val editing = QueueEditing()
        val pending = SettableFuture.create<SessionResult>()
        var request: Bundle? = null
        val host = host(editing, send = { request = it; pending })
        assertTrue(host.submit(swipeRemove(target(q, 1))))
        assertEquals(1, editing.inOperation)
        // The queue closes before the service answers: a new opening.
        editing.ui = { QueueUiState(QueueEditGate.Phase.CLOSED, 1, false, false, 0) }
        pending.set(SessionResult(SessionResult.RESULT_SUCCESS, handleQueueEdit(exo, request!!, { false }, toItem)))
        assertNull(editing.undo)
        assertEquals(0, editing.inOperation)
        assertEquals(listOf("now", "b"), ids())
    }

    @Test
    fun aSecondUndoTapWhileTheFirstIsOutDoesNothing() {
        val q = load(song("now"), song("a"), song("b"))
        val editing = QueueEditing()
        val pending = SettableFuture.create<SessionResult>()
        var sends = 0
        var live = true
        val host = host(editing, send = { args ->
            sends++
            if (live) Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS, handleQueueEdit(exo, args, { false }, toItem))) else pending
        })
        host.submit(swipeRemove(target(q, 1)))
        val notice = editing.undo!!
        live = false
        notice.onUndo()
        notice.onUndo()
        assertEquals(2, sends)
    }

    @Test
    fun anUndoOutMarksItsNoticePendingUntilTheAnswerAndAPartialAnswerReoffersTheRest() {
        val q = load(song("now"), song("a"), song("b"), song("c"))
        val editing = QueueEditing()
        val pending = SettableFuture.create<SessionResult>()
        var request: Bundle? = null
        var live = true
        val door = Door(exo)
        val host = host(editing, send = { args ->
            if (live) {
                Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS, handleQueueEdit(exo, args, { false }, toItem)))
            } else {
                request = args
                pending
            }
        })
        assertTrue(host.submit(QueueEditGate.BulkRemove(listOf(target(q, 1), target(q, 3)))))
        val notice = editing.undo!!
        live = false
        notice.onUndo()
        // Out: the notice's expiry waits (QueueUndoBar reads this).
        assertEquals(notice.id, editing.undoPending)
        // Only one row goes back: the notice is offered again for the other.
        door.addsAllowed = 1
        pending.set(SessionResult(SessionResult.RESULT_SUCCESS, handleQueueEdit(door, request!!, { false }, toItem)))
        assertNull(editing.undoPending)
        val reoffered = editing.undo!!
        assertTrue(reoffered.id != notice.id)
        assertEquals(1, reoffered.removal!!.rows.size)
    }

    @Test
    fun theNoticeIsKeptAtRestWhenItsQueueStillHoldsItsWitnesses() {
        // A delayed timeline after the edits settle: the check reads the live queue.
        val q = load(song("now"), song("a"), song("b"), song("c"))
        val editing = QueueEditing()
        val host = host(editing)
        host.submit(swipeRemove(target(q, 1)))
        val notice = editing.undo
        assertNotNull(notice)
        host.submit(QueueEditGate.SwipeCommit(QueueEditGate.Dir.QUEUE, QueueEdits.Target(2, q[3]), releasedIn = 0, lockEpochAtStart = 0))
        assertTrue(editing.undo === notice)
        // A replaced queue, seen at rest after the next edit, withdraws it.
        exo.setMediaItems(listOf(song("x", entry = "n-x"), song("y", entry = "n-y"), song("z", entry = "n-z")).map { it.toMediaItem() })
        host.submit(QueueEditGate.SwipeCommit(QueueEditGate.Dir.QUEUE, QueueEdits.Target(2, song("z", entry = "n-z")), releasedIn = 0, lockEpochAtStart = 0))
        assertNull(editing.undo)
    }

    @Test
    fun aClearWithNothingQueuedOffersNoUndo() {
        load(song("now"), song("c1"))
        val editing = QueueEditing()
        val existing = QueueUndoNotice(1L, QueueUndoKind.Cleared) { true }
        editing.undo = existing
        assertTrue(host(editing).submit(QueueEditGate.Clear))
        assertTrue(editing.undo === existing)
    }
}
