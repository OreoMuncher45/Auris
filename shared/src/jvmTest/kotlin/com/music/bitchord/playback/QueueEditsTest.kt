package com.music.bitchord.playback

import com.music.bitchord.data.model.QueueTier
import com.music.bitchord.data.model.Song
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class QueueEditsTest {
    private fun song(id: String, tier: QueueTier = QueueTier.CONTEXT) =
        Song(videoId = id, title = id, artist = "", thumbnailUrl = null, queueTier = tier, queueEntryId = "q-$id")

    private fun ids(list: List<Song>) = list.map { it.videoId }

    private fun apply(timeline: List<Song>, plan: List<Pair<Int, Song>>): List<Song> =
        timeline.toMutableList().apply { plan.forEach { (at, s) -> add(at, s) } }

    private fun remove(timeline: List<Song>, indices: Collection<Int>): List<Song> =
        timeline.filterIndexed { i, _ -> i !in indices }

    @Test
    fun undoPutsOneRowBackWhereItWas() {
        val timeline = listOf(song("a"), song("b"), song("c"), song("d"))
        val removal = QueueEdits.capture(timeline, listOf(2))
        val after = remove(timeline, listOf(2))
        assertEquals(listOf("a", "b", "c", "d"), ids(apply(after, QueueEdits.restorePlan(removal, after, 0))))
    }

    @Test
    fun undoRestoresScatteredRowsInOrder() {
        val timeline = listOf("a", "b", "c", "d", "e", "f").map { song(it) }
        val picked = listOf(4, 1, 2)
        val removal = QueueEdits.capture(timeline, picked)
        val after = remove(timeline, picked)
        assertEquals(ids(timeline), ids(apply(after, QueueEdits.restorePlan(removal, after, 0))))
    }

    @Test
    fun undoFollowsTheNextRowWhenTheQueueMoved() {
        val timeline = listOf("a", "b", "c", "d").map { song(it) }
        val removal = QueueEdits.capture(timeline, listOf(2))
        // Removed c, then a new song went in at the head of the queue.
        val after = listOf(song("a"), song("x"), song("b"), song("d"))
        assertEquals(listOf("a", "x", "b", "c", "d"), ids(apply(after, QueueEdits.restorePlan(removal, after, 0))))
    }

    @Test
    fun undoNeverRestoresIntoHistory() {
        val timeline = listOf("a", "b", "c", "d").map { song(it) }
        val removal = QueueEdits.capture(timeline, listOf(1))
        // Playback has since moved on to d; c, b's anchor, is history now.
        val after = listOf(song("a"), song("c"), song("d"))
        val plan = QueueEdits.restorePlan(removal, after, 2)
        assertEquals(listOf(3), plan.map { it.first })
    }

    @Test
    fun removalRunsAreLastFirstAndContiguous() {
        assertEquals(listOf(7..8, 4..4, 1..2), QueueEdits.removalRuns(listOf(1, 2, 4, 7, 8)))
    }

    @Test
    fun clearTakesOnlyUpcomingQueuedRows() {
        val timeline = listOf(
            song("p", QueueTier.USER_QUEUE),
            song("now"),
            song("u1", QueueTier.USER_QUEUE),
            song("u2", QueueTier.USER_QUEUE),
            song("c1"),
            song("auto", QueueTier.AUTOPLAY),
        )
        assertEquals(listOf(2, 3), QueueEdits.userQueueIndices(timeline, 1))
    }

    @Test
    fun playNextMovesRowsToTheHeadAsQueued() {
        val timeline = listOf(
            song("now"),
            song("u1", QueueTier.USER_QUEUE),
            song("c1"),
            song("c2"),
            song("auto", QueueTier.AUTOPLAY),
        )
        val move = QueueEdits.moveToUserQueue(timeline, 0, listOf(4, 2), toHead = true)!!
        assertEquals(listOf(2, 4), move.remove)
        assertEquals(1, move.insertAt)
        assertEquals(listOf("c1", "auto"), ids(move.songs))
        assertEquals(listOf(QueueTier.USER_QUEUE, QueueTier.USER_QUEUE), move.songs.map { it.queueTier })
        assertEquals(listOf("q-c1", "q-auto"), move.songs.map { it.queueEntryId })
    }

    @Test
    fun addToQueueMovesARowToTheEndOfTheQueue() {
        val timeline = listOf(song("now"), song("u1", QueueTier.USER_QUEUE), song("c1"), song("c2"))
        val move = QueueEdits.moveToUserQueue(timeline, 0, listOf(3), toHead = false)!!
        // Removing c2 leaves [now, u1, c1]; the queue's end is before c1.
        assertEquals(2, move.insertAt)
    }

    @Test
    fun moveIsNullWhenTheRowIsAlreadyThere() {
        val timeline = listOf(song("now"), song("u1", QueueTier.USER_QUEUE), song("c1"))
        assertNull(QueueEdits.moveToUserQueue(timeline, 0, listOf(1), toHead = true))
        assertNull(QueueEdits.moveToUserQueue(timeline, 0, listOf(0), toHead = true))
    }

    @Test
    fun aContextRowAtTheHeadIsStillRetagged() {
        val timeline = listOf(song("now"), song("c1"), song("c2"))
        val move = QueueEdits.moveToUserQueue(timeline, 0, listOf(1), toHead = true)!!
        assertEquals(1, move.insertAt)
        assertEquals(QueueTier.USER_QUEUE, move.songs.single().queueTier)
    }

    // ---- Edits planned from a stale snapshot are resolved against the live queue by entry ----

    private fun bare(id: String) =
        Song(videoId = id, title = id, artist = "", thumbnailUrl = null, queueEntryId = null)

    @Test
    fun aRowIsFoundAfterTheQueueGrewInFrontOfIt() {
        val snapshot = listOf("now", "a", "b", "c").map { song(it) }
        // A song went in at the head of the queue, and AutoPlay appended one.
        val live = listOf("now", "x", "a", "b", "c", "auto").map { song(it) }
        val targets = QueueEdits.targetsAt(snapshot, listOf(2))
        assertEquals(listOf(3), QueueEdits.resolve(targets, live))
    }

    @Test
    fun aRowIsFoundAfterTheQueueShrankAndARemovedRowIsDropped() {
        val snapshot = listOf("now", "a", "b", "c", "d").map { song(it) }
        // a and c have gone (a crossfade handoff moved past a; c was taken out).
        val live = listOf("now", "b", "d").map { song(it) }
        val targets = QueueEdits.targetsAt(snapshot, listOf(1, 2, 3, 4))
        assertEquals(listOf(1, 2), QueueEdits.resolve(targets, live))
    }

    @Test
    fun theSameLengthWithDifferentRowsEditsNothingByMistake() {
        val snapshot = listOf("now", "a", "b", "c").map { song(it) }
        // An Auto continuation replaced the upcoming rows; the length is the same.
        val live = listOf("now", "p", "q", "r").map { song(it) }
        assertEquals(emptyList(), QueueEdits.resolve(QueueEdits.targetsAt(snapshot, listOf(1, 3)), live))
        // Reordered but the same rows: each is found where it is now.
        val reordered = listOf("now", "c", "a", "b").map { song(it) }
        assertEquals(listOf(1, 3), QueueEdits.resolve(QueueEdits.targetsAt(snapshot, listOf(2, 3)), reordered))
    }

    @Test
    fun indicesOutsideTheSnapshotAreIgnored() {
        val snapshot = listOf(song("now"), song("a"))
        assertEquals(emptyList(), QueueEdits.targetsAt(snapshot, listOf(-1, 2, 9)))
    }

    @Test
    fun aRowWithoutAnEntryIdIsTakenOnlyWhereItWasSeen() {
        val snapshot = listOf(bare("now"), bare("a"), bare("b"), bare("a"))
        assertEquals(listOf(3), QueueEdits.resolve(QueueEdits.targetsAt(snapshot, listOf(3)), snapshot))
        // Shifted by one: which "a" was meant can't be told, so neither is touched.
        val shifted = listOf(bare("now"), bare("x"), bare("a"), bare("b"), bare("a"))
        assertEquals(emptyList(), QueueEdits.resolve(QueueEdits.targetsAt(snapshot, listOf(3)), shifted))
        // The picked (last) "a" was removed: the other copy is not it.
        val removed = listOf(bare("now"), bare("a"), bare("b"))
        assertEquals(emptyList(), QueueEdits.resolve(QueueEdits.targetsAt(snapshot, listOf(3)), removed))
        // A row with an entry id at that index is a different row.
        val replaced = listOf(bare("now"), song("a"), bare("b"))
        assertEquals(emptyList(), QueueEdits.resolve(QueueEdits.targetsAt(snapshot, listOf(1)), replaced))
    }

    @Test
    fun multiSelectRemovalOnAStaleSnapshotRemovesOnlyTheTickedRows() {
        val snapshot = listOf("now", "a", "b", "c", "d", "e").map { song(it) }
        // Two songs were queued at the head and AutoPlay appended one since the ticks.
        val live = listOf("now", "x", "y", "a", "b", "c", "d", "e", "auto").map { song(it) }
        val picked = QueueEdits.resolve(QueueEdits.targetsAt(snapshot, listOf(1, 2, 4)), live)
        assertEquals(listOf(3, 4, 6), picked)
        val removal = QueueEdits.capture(live, picked)
        val after = remove(live, picked)
        assertEquals(listOf("now", "x", "y", "c", "e", "auto"), ids(after))
        assertEquals(ids(live), ids(apply(after, QueueEdits.restorePlan(removal, after, 0))))
    }

    @Test
    fun undoRestoresByIdentityAfterTheQueueChangedAgain() {
        val live = listOf("now", "a", "b", "c", "d", "e").map { song(it) }
        val removal = QueueEdits.capture(live, listOf(1, 2, 4))
        // After the removal: [now, c, e]; then two songs went in at the head
        // and AutoPlay appended one — the same queue length as before by chance.
        val after = listOf("now", "x", "y", "c", "e", "auto").map { song(it) }
        val restored = apply(after, QueueEdits.restorePlan(removal, after, 0))
        assertEquals(listOf("now", "x", "y", "a", "b", "c", "d", "e", "auto"), ids(restored))
    }

    @Test
    fun undoDoesNotAddAnEntryThatIsAlreadyBack() {
        val live = listOf("now", "a", "b", "c").map { song(it) }
        val removal = QueueEdits.capture(live, listOf(1, 2))
        // a came back by some other path before Undo.
        val after = listOf("now", "a", "c").map { song(it) }
        val plan = QueueEdits.restorePlan(removal, after, 0)
        assertEquals(listOf("b"), plan.map { it.second.videoId })
        assertEquals(listOf("now", "a", "b", "c"), ids(apply(after, plan)))
    }

    @Test
    fun undoKeepsTheRowsInOrderWhenTheirAnchorsMoved() {
        val live = listOf("now", "a", "b", "c", "d").map { song(it) }
        // a and c are removed; a's anchor is b, c's is d.
        val removal = QueueEdits.capture(live, listOf(1, 3))
        // d was moved ahead of b since: a still goes in front of b, and c,
        // whose anchor is now earlier, follows a rather than jumping ahead of it.
        val after = listOf("now", "d", "b").map { song(it) }
        val restored = ids(apply(after, QueueEdits.restorePlan(removal, after, 0)))
        assertEquals(listOf("now", "d", "a", "c", "b"), restored)
    }

    @Test
    fun undoOfAThousandRowsIsPlannedInOnePass() {
        val live = (0 until 5000).map { song("s$it") }
        val picked = (1 until 5000 step 2).toList()
        val removal = QueueEdits.capture(live, picked)
        val after = remove(live, picked)
        assertEquals(ids(live), ids(apply(after, QueueEdits.restorePlan(removal, after, 0))))
    }

    @Test
    fun undoKeepsConsecutiveRowsInOrderWhenTheirAnchorIsHistory() {
        val live = listOf("now", "a", "b", "c", "d").map { song(it) }
        val removal = QueueEdits.capture(live, listOf(1, 2))
        // Playback moved on to c, the rows' anchor: both fall back to their
        // old positions, clamped after the playhead, and stay a then b.
        val after = listOf("now", "c", "d").map { song(it) }
        assertEquals(listOf("now", "c", "a", "b", "d"), ids(apply(after, QueueEdits.restorePlan(removal, after, 1))))
    }

    @Test
    fun eachRemovedRowIsAnchoredOnTheRowAfterItsRun() {
        val timeline = listOf("a", "b", "c", "d", "e", "f").map { song(it) }
        val removal = QueueEdits.capture(timeline, listOf(1, 2, 3, 5))
        // b, c and d all follow e, the first kept row after their run; f is last.
        val e = QueueEdits.identity(timeline[4])
        assertEquals(listOf(e, e, e, null), removal.rows.map { it.anchor })
    }

    @Test
    fun undoBetweenTwoCopiesWithoutEntryIdsKeepsTheOrder() {
        // [now, X, A1, B, A2]: B's anchor is "an A", which could be either copy.
        val timeline = listOf(bare("now"), bare("x"), bare("a"), bare("b"), bare("a"))
        val removal = QueueEdits.capture(timeline, listOf(3))
        val after = remove(timeline, listOf(3))
        assertEquals(listOf("now", "x", "a", "b", "a"), ids(apply(after, QueueEdits.restorePlan(removal, after, 0))))
    }

    @Test
    fun anAnchorWithAnEntryIdStillFollowsItsRowAfterItMoved() {
        val timeline = listOf("now", "a", "b", "c").map { song(it) }
        val removal = QueueEdits.capture(timeline, listOf(2))
        // c moved to the front of the upcoming rows since.
        val after = listOf("now", "c", "a").map { song(it) }
        assertEquals(listOf("now", "b", "c", "a"), ids(apply(after, QueueEdits.restorePlan(removal, after, 0))))
    }

    @Test
    fun anUndoBelongsToItsQueueUntilThatQueueIsReplaced() {
        val timeline = listOf("now", "a", "b", "c", "d").map { song(it) }
        val removal = QueueEdits.capture(timeline, listOf(2))
        // An ordinary edit to the same queue: one witness is gone, one stays.
        assertEquals(true, removal.belongsTo(listOf("now", "a", "d").map { QueueEdits.identity(song(it)) }))
        // A new queue: fresh entries throughout, even for the same tracks.
        val replaced = listOf("now", "a", "c").map { QueueEdits.identity(it, "new-$it") }
        assertEquals(false, removal.belongsTo(replaced))
        // Rows without entry ids: told by the rows around them instead. The
        // same queue keeps the offer; one without what was playing ends it.
        val bareRemoval = QueueEdits.capture(listOf(bare("now"), bare("a")), listOf(1))
        assertEquals(true, bareRemoval.belongsTo(listOf(QueueEdits.identity(bare("now")))))
        assertEquals(false, bareRemoval.belongsTo(emptyList()))
    }

    @Test
    fun aRowAlreadyBackStillBoundsTheRowsRemovedBeforeIt() {
        val timeline = listOf("now", "a", "b", "c").map { song(it) }
        val removal = QueueEdits.capture(timeline, listOf(1, 2))
        // b came back on its own before Undo.
        val after = listOf("now", "b", "c").map { song(it) }
        assertEquals(listOf("now", "a", "b", "c"), ids(apply(after, QueueEdits.restorePlan(removal, after, 0))))
    }

    @Test
    fun aNextInQueueRowGoesBackAheadOfTheContextRows() {
        val u = song("u", QueueTier.USER_QUEUE)
        val timeline = listOf(song("now"), u, song("c1"), song("c2"))
        val removal = QueueEdits.capture(timeline, listOf(1))
        // c2 was dragged ahead of c1 since: u's anchor c1 now sits behind c2.
        val after = listOf(song("now"), song("c2"), song("c1"))
        assertEquals(listOf("now", "u", "c2", "c1"), ids(apply(after, QueueEdits.restorePlan(removal, after, 0))))
    }

    @Test
    fun aContextRowGoesBackBehindTheNextInQueueBlock() {
        val timeline = listOf(song("now"), song("c1"), song("c2"))
        val removal = QueueEdits.capture(timeline, listOf(1))
        // A row was queued by hand since; c1 must not jump ahead of it.
        val after = listOf(song("now"), song("u", QueueTier.USER_QUEUE), song("c2"))
        assertEquals(listOf("now", "u", "c1", "c2"), ids(apply(after, QueueEdits.restorePlan(removal, after, 0))))
    }

    @Test
    fun anUndoSurvivesHistoryTrimmingButNotAStationReplacingTheTail() {
        val timeline = listOf("h1", "h2", "now", "a", "b", "c").map { song(it) }
        val removal = QueueEdits.capture(timeline, listOf(3))
        // History trimmed, and playback moved on a row: the rows after the removal are all still there.
        assertEquals(true, removal.belongsTo(listOf("now", "b", "c").map { QueueEdits.identity(song(it)) }))
        // A station keeps what is playing and its history, and replaces everything after it.
        val station = listOf("h1", "h2", "now").map { QueueEdits.identity(song(it)) } +
            listOf("r1", "r2").map { QueueEdits.identity(it, "new-$it") }
        assertEquals(false, removal.belongsTo(station))
    }

    @Test
    fun anUndoOfEverythingUpcomingEndsWhenAStationRefillsTheTailButNotForHandQueuedOrAutoplayRows() {
        val timeline = listOf("h1", "now", "a", "b").map { song(it) }
        val removal = QueueEdits.capture(timeline, listOf(2, 3))
        val kept = listOf("h1", "now").map { QueueEdits.identity(song(it)) }
        // A station keeps what is playing and its history; only its new Context rows tell it apart.
        val station = listOf("r1", "r2").map { QueueEdits.identity(it, "new-$it") }
        assertEquals(false, removal.belongsTo(kept + station) { station })
        // The same queue with a row queued by hand, or autoplay's, since: no new Context row.
        val queued = QueueEdits.identity("u", "new-u")
        assertEquals(true, removal.belongsTo(kept + queued) { emptyList() })
        // Undo's own rows coming back are not new.
        val back = listOf("a", "b").map { QueueEdits.identity(song(it)) }
        assertEquals(true, removal.belongsTo(kept + back) { back })
    }

    @Test
    fun anUndoInAQueueWithoutEntryIdsEndsWhenTheQueueIsReplaced() {
        fun bare(id: String) = Song(videoId = id, title = id, artist = "", thumbnailUrl = null, queueTier = QueueTier.CONTEXT, queueEntryId = null)
        val timeline = listOf("now", "a", "b", "c").map(::bare)
        val removal = QueueEdits.capture(timeline, listOf(1))
        val same = listOf("now", "b", "c").map { QueueEdits.identity(bare(it)) }
        // Another edit to the same queue: c removed too.
        assertEquals(true, removal.belongsTo(same.dropLast(1)) { listOf(QueueEdits.identity(bare("b"))) })
        // A new queue in its place.
        val replaced = listOf("x", "y", "z").map { QueueEdits.identity(bare(it)) }
        assertEquals(false, removal.belongsTo(replaced) { replaced.drop(1) })
    }

    @Test
    fun anUndoInAQueueWithoutEntryIdsEndsWhenOneSongIsPlayedOnItsOwnInItsPlace() {
        fun bare(id: String) = Song(videoId = id, title = id, artist = "", thumbnailUrl = null, queueTier = QueueTier.CONTEXT, queueEntryId = null)
        val timeline = listOf("h1", "now", "a", "b").map(::bare)
        val removal = QueueEdits.capture(timeline, listOf(2))
        // A one-off replacement: one song, no upcoming Context rows at all.
        assertEquals(false, removal.belongsTo(listOf(QueueEdits.identity(bare("x")))) { emptyList() })
        // Playback moved on in the same queue: what was playing is history now, still there.
        val same = listOf("h1", "now", "b").map { QueueEdits.identity(bare(it)) }
        assertEquals(true, removal.belongsTo(same) { listOf(QueueEdits.identity(bare("b"))) })
    }

    @Test
    fun anUndoOfTheLastRowKeepsTheContextRowsAheadOfIt() {
        val timeline = listOf("now", "a", "b").map { song(it) }
        val removal = QueueEdits.capture(timeline, listOf(2))
        val live = listOf("now", "a").map { QueueEdits.identity(song(it)) }
        assertEquals(true, removal.belongsTo(live) { listOf(QueueEdits.identity(song("a"))) })
        // A station keeps what is playing and replaces every upcoming row: its fresh rows end it.
        val station = QueueEdits.identity("r1", "new-r1")
        val now = QueueEdits.identity(song("now"))
        assertEquals(false, removal.belongsTo(listOf(now, station)) { listOf(station) })
    }

    @Test
    fun anUndoSurvivesAContinuationExtendingTheSameQueue() {
        // An Auto folder: b removed while a is still the last queued row.
        val timeline = listOf("now", "a", "b").map { song(it) }
        val removal = QueueEdits.capture(timeline, listOf(2))
        // The folder's next page appends c after a: the same queue, continued.
        val a = QueueEdits.identity(song("a"))
        val c = QueueEdits.identity("c", "page2-c")
        val live = listOf(QueueEdits.identity(song("now")), a, c)
        assertEquals(true, removal.belongsTo(live) { listOf(a, c) })
        // A new row ahead of every captured upcoming row is not a continuation.
        assertEquals(false, removal.belongsTo(live) { listOf(c, a) })
        // Rows without entry ids can't vouch for it either.
        fun bare(id: String) = Song(videoId = id, title = id, artist = "", thumbnailUrl = null, queueTier = QueueTier.CONTEXT, queueEntryId = null)
        val bareRemoval = QueueEdits.capture(listOf("now", "a", "b").map(::bare), listOf(2))
        val bareA = QueueEdits.identity(bare("a"))
        assertEquals(false, bareRemoval.belongsTo(listOf(QueueEdits.identity(bare("now")), bareA, c)) { listOf(bareA, c) })
    }

    @Test
    fun aBulkTargetThatOnlyMatchesByIndexIsRefusedWhenTheEntrylessCopyShifted() {
        // The user ticked the first bare "a" (index 3) with a keyed "a" ahead of it.
        val seen = listOf(song("now"), song("a"), song("x"), bare("a"), bare("a"))
        val ticked = QueueEdits.Target(3, seen[3], occurrence = 0)
        // The keyed copy left before the screen updated: the second bare "a" now sits at 3.
        val live = listOf(song("now"), song("x"), bare("a"), bare("a"))
        assertNull(QueueEdits.resolveStrict(listOf(ticked, QueueEdits.Target(2, seen[2])), live))
        assertEquals(emptyList(), QueueEdits.resolve(listOf(ticked), live))
    }

    @Test
    fun aBulkTargetStillResolvesWhenTheQueueIsUnchanged() {
        val seen = listOf(song("now"), song("a"), song("x"), bare("a"), bare("a"))
        val targets = listOf(QueueEdits.Target(2, seen[2]), QueueEdits.Target(4, seen[4], occurrence = 1))
        assertEquals(listOf(2, 4), QueueEdits.resolveStrict(targets, seen))
    }

    @Test
    fun aStrictResolveRefusesWhenAKeyedTargetHasLeftTheQueue() {
        val seen = listOf(song("now"), song("a"), song("b"), song("c"))
        val targets = listOf(QueueEdits.Target(1, seen[1]), QueueEdits.Target(2, seen[2]))
        // "a" left the queue before the edit arrived.
        val live = listOf(song("now"), song("b"), song("c"))
        assertNull(QueueEdits.resolveStrict(targets, live))
        assertEquals(listOf(1), QueueEdits.resolve(targets, live))
        // A keyed row that only moved still resolves, to its new index.
        val moved = listOf(song("now"), song("c"), song("a"), song("b"))
        assertEquals(listOf(2, 3), QueueEdits.resolveStrict(targets, moved))
    }
}
