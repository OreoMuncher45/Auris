package com.music.bitchord.playback

import com.music.bitchord.data.model.QueueTier
import com.music.bitchord.data.model.Song

/**
 * The queue screen's edits — remove with Undo, and moving rows to the head
 * (or the end) of Next in queue — worked out on a plain timeline, so the
 * player only ever sees ordinary removes and inserts.
 *
 * Written for BitChord's queue swipe, Undo and multi-select (9ce299497,
 * bcc743d49, dfa2940a1, 3f5d80c3d, 5c772d635). BitChord does this in its
 * service because its controllers see a window of the queue; Auris's
 * controller sees the whole timeline, so the same edits are planned here.
 */
object QueueEdits {

    /** How an [identity] made from an entry id begins; one made from a video id alone does not. */
    private const val ENTRY_PREFIX = "e:"

    /** How many kept rows after a removal witness its queue; see [capture]. */
    private const val UNDO_WITNESSES = 8

    /** One removed row, and the row that followed it, so Undo can put it back in its place. */
    data class Removed(val originalIndex: Int, val song: Song, val anchor: String?)

    /**
     * What a removal took out, oldest position first. [witnesses] are entry
     * identities of the rows around it that stayed: a queue still holding one
     * of them is the queue the rows came from ([belongsTo]).
     */
    data class Removal(
        val rows: List<Removed>,
        val witnesses: Set<String> = emptySet(),
        /**
         * Set when no kept row after the removal could witness it: the
         * witness is the row before it (what is playing, after a removal of
         * everything upcoming) or there is none (rows without entry ids). A
         * station keeps that row and its history, so then the rows the queue
         * held are what tell the queues apart: these — every row there was,
         * kept or removed — and nothing else, from the same context.
         */
        val upcomingAtCapture: Set<String>? = null,
        /**
         * With [upcomingAtCapture]: the rows just before the removal (what
         * was playing, and its history nearest first), entry ids or not. A
         * replacement that brings no Context rows at all — one song played on
         * its own — still drops them all.
         */
        val behindAtCapture: Set<String> = emptySet(),
    ) {
        /**
         * Whether [live] (identities of the rows now in the queue) is still
         * the queue this came out of. A replaced queue's rows carry new entry
         * ids, so none of the witnesses is there; an edit to the same queue
         * leaves at least one.
         *
         * Without a witness after the removal ([upcomingAtCapture]), a Context
         * row that was not there then — a station or a new queue — ends it as
         * well; [upcomingContext] gives the identities of the upcoming Context
         * rows in queue order, asked for only then. Rows queued by hand and
         * autoplay's keep it.
         *
         * Unless the new rows come after an upcoming Context row of the
         * captured queue, by entry id: then they continue that queue (the
         * next page of an Auto folder), which a station never does — it keeps
         * what is playing and replaces every upcoming row.
         */
        fun belongsTo(live: Collection<String>, upcomingContext: () -> Collection<String> = { emptyList() }): Boolean {
            if (witnesses.isNotEmpty() && witnesses.none { it in live }) return false
            val seen = upcomingAtCapture ?: return true
            if (behindAtCapture.isNotEmpty() && behindAtCapture.none { it in live }) return false
            var continued = false
            for (id in upcomingContext()) {
                if (id in seen) {
                    if (id.startsWith(ENTRY_PREFIX)) continued = true
                } else if (!continued) {
                    return false
                }
            }
            return true
        }
    }

    /** How a row is found again after the timeline has moved on. */
    fun identity(song: Song): String = identity(song.videoId, song.queueEntryId)

    /** [identity] from a row's raw ids, for callers that have not built a [Song]. */
    fun identity(videoId: String, queueEntryId: String?): String =
        queueEntryId?.let { "$ENTRY_PREFIX$it" } ?: "v:$videoId"

    /**
     * A row as the screen saw it: where it was, and which entry it was.
     * [occurrence], for a row without an entry id, is how many entry-less
     * copies of its track came before it in the queue the screen drew. When
     * given, the row is taken only where the live queue has the same copy at
     * the same place; a track that merely matches at that index is not it.
     */
    data class Target(
        val index: Int,
        val song: Song,
        val occurrence: Int? = null,
        /**
         * [queueVersion] of the queue the screen drew the row from. An
         * entry-less row given one is taken only from a queue with the same
         * version: the same copy at the same place in the same queue.
         */
        val queueVersion: Long? = null,
    )

    /**
     * A version of a queue, from its rows' identities in order: equal for the
     * same queue, different once any row came, went or moved. Worked out from
     * content, so the screen, the controller and the service all reach the
     * same number for the same queue without sharing a counter. Only edits
     * ask for it, never a frame.
     */
    fun queueVersion(identities: List<String>): Long {
        var h = -0x340d631b7bdddcdbL // FNV-1a offset basis
        for (id in identities) {
            for (c in id) {
                h = h xor c.code.toLong()
                h *= 0x100000001b3L
            }
            h = h xor 0x1fL
            h *= 0x100000001b3L
        }
        return h
    }

    /** [queueVersion] of a queue of songs. */
    fun queueVersionOf(queue: List<Song>): Long = queueVersion(queue.map(::identity))

    /**
     * The row at [index] of the [queue] the screen drew, as an edit names it:
     * an entry-less row with which copy of its track it is and the queue's
     * version, so only that copy in that queue is taken.
     */
    fun drawnTarget(queue: List<Song>, index: Int): Target? {
        val song = queue.getOrNull(index) ?: return null
        if (song.queueEntryId != null) return Target(index, song)
        var occurrence = 0
        for (i in 0 until index) if (queue[i].queueEntryId == null && queue[i].videoId == song.videoId) occurrence++
        return Target(index, song, occurrence, queueVersionOf(queue))
    }

    /** The rows at [indices] of the [snapshot] the screen drew them from. */
    fun targetsAt(snapshot: List<Song>, indices: Collection<Int>): List<Target> =
        indices.mapNotNull { i -> snapshot.getOrNull(i)?.let { Target(i, it) } }

    /**
     * Where [targets] are in the [live] queue now, ascending and distinct.
     *
     * Rows are followed by their entry id, never by index: the queue may have
     * grown, shrunk or been rebuilt since the screen drew it. A row that is no
     * longer there is dropped rather than replaced by whatever took its place.
     *
     * A row without an entry id can't be told apart from another copy of the
     * same track (the copy picked may be the one since removed, and an equal
     * one elsewhere is not it), so it is taken only where the screen saw it.
     *
     * One pass to index [live], then one lookup per target.
     */
    fun resolve(targets: Collection<Target>, live: List<Song>): List<Int> = resolveOrRefuse(targets, live, strict = false) ?: emptyList()

    /**
     * [resolve] for an edit that must not act on a row nobody picked: null
     * when any target is no longer in the live queue: a keyed target whose
     * entry has left it, or one without an entry id that is not the copy the
     * screen showed (see [Target.occurrence]). The whole edit is then
     * refused, not carried out on the targets that did match.
     */
    fun resolveStrict(targets: Collection<Target>, live: List<Song>): List<Int>? = resolveOrRefuse(targets, live, strict = true)

    /**
     * [resolveStrict], also refusing an entry-less target whose
     * [Target.queueVersion] is not [liveVersion] (worked out only when such a
     * target is there to ask).
     */
    fun resolveStrict(targets: Collection<Target>, live: List<Song>, liveVersion: () -> Long): List<Int>? {
        var version: Long? = null
        for (t in targets) {
            val wanted = t.queueVersion ?: continue
            if (t.song.queueEntryId != null) continue
            val v = version ?: liveVersion().also { version = it }
            if (v != wanted) return null
        }
        return resolveOrRefuse(targets, live, strict = true)
    }

    private fun resolveOrRefuse(targets: Collection<Target>, live: List<Song>, strict: Boolean): List<Int>? {
        if (targets.isEmpty()) return emptyList()
        val byEntry = HashMap<String, Int>(live.size * 2)
        live.forEachIndexed { i, song -> song.queueEntryId?.let { byEntry.putIfAbsent(it, i) } }
        // Entry-less copies counted only when a target says which copy it is.
        var occurrences: IntArray? = null
        fun occurrenceAt(index: Int): Int {
            val counts = occurrences ?: run {
                val seen = HashMap<String, Int>()
                IntArray(live.size) { i ->
                    if (live[i].queueEntryId != null) 0 else (seen[live[i].videoId] ?: 0).also { seen[live[i].videoId] = it + 1 }
                }.also { occurrences = it }
            }
            return counts[index]
        }
        val found = java.util.TreeSet<Int>()
        for (target in targets) {
            val entry = target.song.queueEntryId
            if (entry != null) {
                val at = byEntry[entry]
                if (at != null) found += at else if (strict) return null
            } else {
                val there = live.getOrNull(target.index)
                val same = there != null && there.queueEntryId == null && there.videoId == target.song.videoId &&
                    (target.occurrence == null || occurrenceAt(target.index) == target.occurrence)
                if (same) found += target.index else if (strict) return null
            }
        }
        return found.toList()
    }

    /**
     * The rows at [indices] (any order, duplicates ignored), each with the
     * identity of the next row that is *not* being removed.
     */
    fun capture(timeline: List<Song>, indices: Collection<Int>): Removal {
        val removed = indices.filter { it in timeline.indices }.toSortedSet().toList()
        // Walked from the end, so each run's survivor is found once rather
        // than walked to from every row of the run.
        val anchors = arrayOfNulls<Int>(removed.size)
        for (i in removed.indices.reversed()) {
            val index = removed[i]
            anchors[i] = if (i + 1 < removed.size && removed[i + 1] == index + 1) anchors[i + 1] else index + 1
        }
        val rows = removed.mapIndexed { i, index ->
            Removed(index, timeline[index], anchors[i]?.let { timeline.getOrNull(it) }?.let(::identity))
        }
        // The kept rows after the removal, by entry id only (a bare video id
        // could as well be a copy in a new queue): a few, nearest first. They
        // are what a replaced queue — or a station replacing its tail — takes
        // away, and history trimming never reaches them in an Undo's
        // lifetime. Only a removal at the very end falls back to the row
        // before it.
        val removedSet = removed.toHashSet()
        val witnesses = LinkedHashSet<String>()
        val first = removed.firstOrNull()
        if (first != null) {
            var i = first + 1
            while (i < timeline.size && witnesses.size < UNDO_WITNESSES) {
                if (i !in removedSet) timeline[i].queueEntryId?.let { witnesses += identity(timeline[i]) }
                i++
            }
            if (witnesses.isEmpty()) {
                timeline.getOrNull(first - 1)?.queueEntryId?.let { witnesses += identity(timeline[first - 1]) }
                // Every row, kept ones before the removal too: a Context row
                // that stays ahead of a removed tail is the same queue's.
                val upcoming = HashSet<String>(timeline.size * 2)
                for (song in timeline) upcoming += identity(song)
                val behind = LinkedHashSet<String>()
                var k = first - 1
                while (k >= 0 && behind.size < UNDO_WITNESSES) behind += identity(timeline[k--])
                return Removal(rows, witnesses, upcoming, behind)
            }
        }
        return Removal(rows, witnesses)
    }

    /**
     * Contiguous runs of [indices], last run first, as inclusive ranges — the
     * order to remove them in so the earlier indices stay valid, and one call
     * per run rather than one per row.
     */
    fun removalRuns(indices: Collection<Int>): List<IntRange> {
        val sorted = indices.toSortedSet().toList()
        val runs = ArrayList<IntRange>()
        var end = sorted.size
        while (end > 0) {
            var start = end - 1
            while (start > 0 && sorted[start - 1] == sorted[start] - 1) start--
            runs += sorted[start]..sorted[end - 1]
            end = start
        }
        return runs
    }

    /**
     * Where each removed row goes back, as (index, song) pairs to insert one
     * after another into [timeline] as it is now.
     *
     * A row returns in front of the row that followed it when that row is
     * still upcoming; otherwise at its old position. Either way never before
     * what is playing now — Undo restores upcoming songs, it does not rewrite
     * history — and the rows keep their order among themselves. A row whose
     * entry is already back in the queue is not added twice.
     */
    fun restorePlan(removal: Removal, timeline: List<Song>, currentIndex: Int): List<Pair<Int, Song>> =
        restorePlanByIdentity(removal, timeline.map(::identity), currentIndex, userQueueEnd(timeline.map { it.queueTier }, currentIndex))

    /**
     * Where the upcoming Next in queue block ends in a queue with these
     * [tiers]: the first upcoming row that is not queued by hand. Only the
     * block is walked.
     */
    fun userQueueEnd(tiers: List<QueueTier?>, currentIndex: Int): Int {
        var end = (currentIndex + 1).coerceIn(0, tiers.size)
        while (end < tiers.size && tiers[end] == QueueTier.USER_QUEUE) end++
        return end
    }

    /**
     * [restorePlan] against the live queue's identities alone, so the player
     * does not have to rebuild every row as a [Song] to Undo.
     *
     * Linear: the live queue is indexed once, and each row's slot is worked
     * out against it rather than against a list grown one insert at a time.
     */
    fun restorePlanByIdentity(
        removal: Removal,
        live: List<String>,
        currentIndex: Int,
        /** [userQueueEnd] of the live queue: Next in queue rows go back inside that block, other rows after it. */
        userEnd: Int = (currentIndex + 1).coerceIn(0, live.size),
    ): List<Pair<Int, Song>> = restorePlanRows(removal, live, currentIndex, userEnd).map { (at, row) -> at to removal.rows[row].song }

    /**
     * [restorePlanByIdentity] as (insert index, index into [Removal.rows])
     * pairs, so a partial restore can say exactly which rows went back. A row
     * without an entry id is never "already back": only an insert satisfies it.
     */
    fun restorePlanRows(
        removal: Removal,
        live: List<String>,
        currentIndex: Int,
        userEnd: Int = (currentIndex + 1).coerceIn(0, live.size),
    ): List<Pair<Int, Int>> {
        val floor = (currentIndex + 1).coerceIn(0, live.size)
        val firstAt = HashMap<String, Int>(live.size * 2)
        // Anchors only count when upcoming, so only upcoming rows are indexed;
        // the first occurrence wins, as a scan from the playhead would find.
        for (i in live.size - 1 downTo floor) firstAt[live[i]] = i
        val present = live.toHashSet()
        // A removed row that is already back (its entry id in the queue again)
        // stays where it is, and still bounds the rows around it: the ones
        // before it in the removal go in front of it, the ones after behind.
        val backAt = arrayOfNulls<Int>(removal.rows.size)
        removal.rows.forEachIndexed { i, row ->
            if (row.song.queueEntryId != null) backAt[i] = firstAt[identity(row.song)]
        }
        val ceilingFrom = IntArray(removal.rows.size + 1) { live.size }
        for (i in removal.rows.indices.reversed()) {
            ceilingFrom[i] = minOf(ceilingFrom[i + 1], backAt[i] ?: live.size)
        }
        val boundary = userEnd.coerceIn(floor, live.size)
        val plan = ArrayList<Pair<Int, Int>>(removal.rows.size)
        var lastSlot = floor
        for ((i, row) in removal.rows.withIndex()) {
            val key = identity(row.song)
            if (row.song.queueEntryId != null && key in present) {
                backAt[i]?.let { lastSlot = maxOf(lastSlot, it + 1) }
                continue
            }
            val restored = plan.size
            // A slot is a position in [live]; the rows already restored sit
            // in front of it, which is what turns it into an insert index.
            // Only an entry id names one row: an anchor known by its video id
            // alone may be another copy of the track, so the old position is
            // the better guess.
            val wanted = (row.anchor?.takeIf { it.startsWith(ENTRY_PREFIX) }?.let(firstAt::get) ?: (row.originalIndex - restored))
                .coerceIn(floor, live.size)
                .coerceAtMost(ceilingFrom[i + 1])
            // Next in queue plays before the rest: a row queued by hand goes
            // back inside that block, any other row after it.
            val slot = (if (row.song.queueTier == QueueTier.USER_QUEUE) wanted.coerceAtMost(boundary) else wanted.coerceAtLeast(boundary))
                .coerceAtLeast(lastSlot)
            lastSlot = slot
            plan += (slot + restored) to i
        }
        return plan
    }

    /**
     * The removal's rows that are already back in [live] (by entry id), which
     * a restore leaves where they are.
     */
    fun alreadyBack(removal: Removal, live: Collection<String>): Set<Int> {
        val present = live as? Set<String> ?: live.toHashSet()
        val back = HashSet<Int>()
        removal.rows.forEachIndexed { i, row ->
            if (row.song.queueEntryId != null && identity(row.song) in present) back += i
        }
        return back
    }

    /** The upcoming Next in queue rows, which Clear takes out. */
    fun userQueueIndices(timeline: List<Song>, currentIndex: Int): List<Int> =
        ((currentIndex + 1) until timeline.size).filter { timeline[it].queueTier == QueueTier.USER_QUEUE }

    /**
     * The row a move into Next in queue places its first row after: what is
     * playing for Play next, else the last row of the Next in queue block as
     * it stands without the [picked] rows (so the result matches taking them
     * all out and inserting them together, [moveToUserQueue]).
     */
    fun moveAnchor(tiers: List<QueueTier?>, currentIndex: Int, picked: Set<Int>, toHead: Boolean): Int {
        if (toHead) return currentIndex
        var anchor = currentIndex
        var i = currentIndex + 1
        while (i < tiers.size) {
            if (i !in picked) {
                if (tiers[i] != QueueTier.USER_QUEUE) break
                anchor = i
            }
            i++
        }
        return anchor
    }

    /** A move of rows into Next in queue: what to remove, where they land, and as what. */
    data class Move(val remove: List<Int>, val insertAt: Int, val songs: List<Song>)

    /**
     * Moves the upcoming rows at [indices] into Next in queue — to its head
     * when [toHead], to its end otherwise — keeping their order and their
     * entry ids, retagged as queued by hand. Null when there is nothing to do:
     * nothing upcoming was picked, or the one row is already where it would go.
     */
    fun moveToUserQueue(timeline: List<Song>, currentIndex: Int, indices: Collection<Int>, toHead: Boolean): Move? {
        val picked = indices.filter { it > currentIndex && it in timeline.indices }.toSortedSet().toList()
        if (picked.isEmpty()) return null
        val pickedSet = picked.toHashSet()
        // Every picked row is after the playhead, so the playhead keeps its index.
        val remaining = timeline.filterIndexed { i, _ -> i !in pickedSet }
        val insertAt = QueueTimeline.findUserQueueInsertionIndex(remaining, currentIndex, isNext = toHead)
        val songs = picked.map { timeline[it].copy(queueTier = QueueTier.USER_QUEUE) }
        // Already there, already queued by hand: the move would change nothing.
        val unchanged = picked.withIndex().all { (k, index) ->
            index == insertAt + k && timeline[index].queueTier == QueueTier.USER_QUEUE
        }
        if (unchanged) return null
        return Move(picked, insertAt, songs)
    }
}
