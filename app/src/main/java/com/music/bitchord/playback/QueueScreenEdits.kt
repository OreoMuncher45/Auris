package com.music.bitchord.playback

import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import com.music.bitchord.data.model.QueueTier
import com.music.bitchord.data.model.Song
import com.music.bitchord.download.Downloads

/**
 * The queue screen's edits, carried out on the player as plain removes and
 * inserts. The plans are [QueueEdits]'; this only applies them.
 *
 * Every edit plans against the player's queue as it is at that moment, never
 * the screen's copy of it: AutoPlay, a crossfade handoff or an Auto
 * continuation can change the queue between the screen drawing a row and the
 * listener acting on it, even to a queue of the same length. The screen's rows
 * are found again by entry identity ([QueueEdits.resolve]); a row that is gone
 * is left alone rather than mistaken for whatever now sits at its index.
 */

/**
 * The player's queue now. [known] (the screen's copy) only saves rebuilding a
 * [Song] for a row whose entry and tier it already has; it never decides
 * which rows there are or where they sit. Those cached rows are good for
 * identity and tier only: rows an edit will reinsert get their payload from
 * the player through [refreshPayload].
 */
private fun Player.liveTimeline(known: List<Song>?): MutableList<Song> {
    val count = mediaItemCount
    val cache = known?.takeIf { it.isNotEmpty() }?.let { songs ->
        HashMap<String, Song>(songs.size * 2).apply { for (s in songs) put(QueueEdits.identity(s), s) }
    }
    return MutableList(count) { i ->
        val item = getMediaItemAt(i)
        val cached = cache?.get(QueueEdits.identity(item.mediaId, item.queueEntryId))
        if (cached != null && cached.queueTier == item.queueTier) cached else item.toSong()
    }
}

/**
 * The rows at [indices] rebuilt from the player's own items. The service can
 * replace a row's media in place and keep its entry id and tier (a video
 * swapped for its catalogue audio, a stream for its download), so a matching
 * id says where a row is, not that the screen's copy of it is current. Only
 * the rows being moved or captured for Undo pay for this.
 */
private fun Player.refreshPayload(live: MutableList<Song>, indices: Collection<Int>) {
    for (i in indices) live[i] = getMediaItemAt(i).toSong()
}

/** The player's queue now, as identities only: all that Undo needs to place rows. */
private fun Player.liveIdentities(): List<String> =
    List(mediaItemCount) { i -> getMediaItemAt(i).let { QueueEdits.identity(it.mediaId, it.queueEntryId) } }

/** The upcoming Context rows' identities, for [QueueEdits.Removal.belongsTo]. */
private fun Player.upcomingContextIdentities(current: Int): List<String> =
    (current + 1 until mediaItemCount).mapNotNull { i ->
        getMediaItemAt(i).takeIf { it.queueTier == QueueTier.CONTEXT }?.let { QueueEdits.identity(it.mediaId, it.queueEntryId) }
    }

/** [QueueEdits.resolveStrict] against the player's queue now, with its [QueueEdits.queueVersion]. */
private fun resolveLive(targets: List<QueueEdits.Target>, live: List<Song>): List<Int>? =
    QueueEdits.resolveStrict(targets, live) { QueueEdits.queueVersionOf(live) }

/**
 * Removes the upcoming rows the screen showed as [targets], one call per
 * contiguous run, and reports what went with what Undo needs to put it back.
 * Refused ([QueueEditGate.Failed]) when any target is not, in the live queue,
 * the row the screen showed; [QueueEditGate.NoOp] when none is upcoming. A run
 * the player did not take out stops the edit there ([QueueEditGate.Partial]).
 */
fun Player.removeQueueRows(targets: List<QueueEdits.Target>, known: List<Song>? = null): QueueEditGate.Result {
    if (targets.isEmpty()) return QueueEditGate.NoOp
    val live = liveTimeline(known)
    val current = currentMediaItemIndex
    val valid = (resolveLive(targets, live) ?: return QueueEditGate.Failed).filter { it > current }
    return removeIndices(live, valid)
}

/** Clear: the upcoming Next in queue rows, and nothing else. */
fun Player.clearUserQueueRows(known: List<Song>? = null): QueueEditGate.Result {
    val live = liveTimeline(known)
    return removeIndices(live, QueueEdits.userQueueIndices(live, currentMediaItemIndex))
}

private fun Player.removeIndices(live: MutableList<Song>, indices: List<Int>): QueueEditGate.Result {
    if (indices.isEmpty()) return QueueEditGate.NoOp
    refreshPayload(live, indices)
    val removed = ArrayList<Int>(indices.size)
    // Last run first, so earlier indices stay put; each run confirmed by the
    // count it left, since a refused call (a lock that went on) changes nothing.
    for (run in QueueEdits.removalRuns(indices)) {
        val before = mediaItemCount
        if (run.first == run.last) removeMediaItem(run.first) else removeMediaItems(run.first, run.last + 1)
        if (mediaItemCount != before - (run.last - run.first + 1)) break
        for (i in run) removed += i
    }
    return when {
        removed.isEmpty() -> QueueEditGate.Failed
        removed.size == indices.size -> QueueEditGate.Applied(removed.size, QueueEdits.capture(live, indices))
        else -> QueueEditGate.Partial(removed.size, QueueEdits.capture(live, removed))
    }
}

/** How many rows Undo of [removal] would insert into this queue now; entry-less rows always count. */
fun Player.restoreInserts(removal: QueueEdits.Removal): Int {
    val live = liveIdentities()
    val current = currentMediaItemIndex
    return QueueEdits.restorePlanRows(removal, live, current, userQueueEndIndex(current)).size
}

/** Whether [removal] still belongs to this queue ([QueueEdits.Removal.belongsTo]), read now. */
fun Player.removalBelongs(removal: QueueEdits.Removal): Boolean {
    val current = currentMediaItemIndex
    return removal.belongsTo(liveIdentities()) { upcomingContextIdentities(current) }
}

/** Walked over the Next in queue block only, not the whole queue. */
private fun Player.userQueueEndIndex(current: Int): Int {
    var userEnd = current + 1
    while (userEnd < mediaItemCount && getMediaItemAt(userEnd).queueTier == QueueTier.USER_QUEUE) userEnd++
    return userEnd
}

/**
 * Undo: the removed rows back where they were, against the queue as it is
 * now, placed by the identity of the rows that followed them. Consecutive
 * rows go in as one insert, each confirmed by the count it added; the first
 * that did not go in stops the restore, and [QueueEditGate.Restore] names the
 * rows that are back (inserted, or already there by entry id).
 *
 * [toItem] builds a row's item the way the session takes a handed-back row.
 *
 * [upcomingLimit] (a party's [PARTY_UPCOMING_LIMIT]) is checked against the
 * live queue here, in the same turn as the inserts: a row the party added
 * since the Undo was allowed may have used the room. Only the rows that still
 * fit go back, in plan order; the result names just those, so the notice is
 * offered again for the rest.
 */
fun Player.restoreQueueRows(
    removal: QueueEdits.Removal,
    toItem: (Song) -> MediaItem = { handedBackQueueItem(it.toMediaItem()) },
    upcomingLimit: Int? = null,
): QueueEditGate.Result {
    val live = liveIdentities()
    val current = currentMediaItemIndex
    // A queue replaced since: its rows are not the ones these came out of.
    if (!removal.belongsTo(live) { upcomingContextIdentities(current) }) return QueueEditGate.Failed
    val planned = QueueEdits.restorePlanRows(removal, live, current, userQueueEndIndex(current))
    if (planned.isEmpty()) return QueueEditGate.Satisfied
    // Each plan entry's index assumes the ones before it went in, so a prefix stays valid.
    val room = upcomingLimit?.let { (it - (live.size - current - 1)).coerceAtLeast(0) }
    val capped = room != null && room < planned.size
    val plan = if (capped) planned.subList(0, room!!) else planned
    val back = QueueEdits.alreadyBack(removal, live).toHashSet()
    var k = 0
    while (k < plan.size) {
        var end = k + 1
        while (end < plan.size && plan[end].first == plan[end - 1].first + 1) end++
        val at = plan[k].first.coerceIn(0, mediaItemCount)
        val before = mediaItemCount
        // Always the list call, even for one row: the session's door overrides
        // only that one, so a single addMediaItem would skip its lock check
        // and the user intent that publishes the row to a party.
        addMediaItems(at, plan.subList(k, end).map { toItem(removal.rows[it.second].song) })
        if (mediaItemCount != before + (end - k)) break
        for (j in k until end) back += plan[j].second
        k = end
    }
    // Capped only when the whole prefix that fit went in: a failed insert stays silent.
    return QueueEditGate.Restore(back, removal.rows.size, capped = capped && k == plan.size)
}

/**
 * Moves the upcoming rows the screen showed as [targets] into Next in queue —
 * the same entries, not copies — to its head when [toHead], to its end
 * otherwise; after [after] instead when that row is still upcoming (a retry
 * of the rows a partial move left behind goes after the last one that moved).
 *
 * Every step is lossless, so no row is ever out of the queue: one
 * `moveMediaItem` per row, in timeline order, each going after the row placed
 * before it, then — on the row just moved — a `replaceMediaItem` retagging the
 * live item to Next in queue (its payload kept). The move goes through the
 * session's door (lock check, user intent); the retag is forwarded straight to
 * the player and cannot be refused, so a row that moved is always retagged.
 *
 * Rows are followed through this edit's own moves by index, so an entry-less
 * row is never mistaken for another copy; each step is confirmed against the
 * live timeline, and a mismatch stops the edit there.
 *
 * [onRetaggedInPlace] runs once when a row already in its place was only
 * retagged: no move went through the session's door for it, so the caller
 * marks the user intent a move would have (a party then hears of it).
 */
fun Player.moveQueueRowsToUser(
    targets: List<QueueEdits.Target>,
    toHead: Boolean,
    known: List<Song>? = null,
    after: QueueEdits.Target? = null,
    onRetaggedInPlace: () -> Unit = {},
): QueueEditGate.Result {
    if (targets.isEmpty()) return QueueEditGate.NoOp
    val live = liveTimeline(known)
    val current = currentMediaItemIndex
    val resolved = resolveLive(targets, live) ?: return QueueEditGate.Failed
    // resolveStrict returns the indices sorted; pair them back with their targets.
    val byIndex = HashMap<Int, QueueEdits.Target>(targets.size * 2)
    for (t in targets) {
        val at = resolveLive(listOf(t), live)?.firstOrNull() ?: continue
        byIndex[at] = t
    }
    val picked = resolved.filter { it > current && it in byIndex }
    if (picked.isEmpty()) return QueueEditGate.NoOp
    val pickedSet = picked.toHashSet()
    val anchor = after?.let { a -> resolveLive(listOf(a), live)?.firstOrNull()?.takeIf { it > current && it !in pickedSet } }
        ?: QueueEdits.moveAnchor(live.map { it.queueTier }, current, pickedSet, toHead)
    // Already there, already queued by hand: nothing to do.
    if (picked.withIndex().all { (k, i) -> i == anchor + 1 + k && live[i].queueTier == QueueTier.USER_QUEUE }) {
        return QueueEditGate.NoOp
    }
    val expected = picked.map { QueueEdits.identity(live[it]) }
    // Live positions of every picked row and of the anchor, kept through this
    // edit's own moves; nothing else runs on this thread in between.
    val tracked = picked.toIntArray()
    var anchorAt = anchor
    fun shift(index: Int, from: Int, to: Int): Int = when {
        index == from -> to
        from < to && index in (from + 1)..to -> index - 1
        to < from && index in to until from -> index + 1
        else -> index
    }
    val moved = ArrayList<QueueEdits.Target>(picked.size)
    var retaggedInPlace = false
    for (k in picked.indices) {
        val from = tracked[k]
        val previous = if (k == 0) anchorAt else tracked[k - 1]
        val to = if (from > previous) previous + 1 else previous
        if (from !in 0 until mediaItemCount || to !in 0 until mediaItemCount) break
        // The player keeps an item's instance through a move, so the instance
        // confirms each step; the same instance at both ends is ambiguous, and
        // the edit stops before the move rather than guess.
        val item = getMediaItemAt(from)
        if (QueueEdits.identity(item.mediaId, item.queueEntryId) != expected[k]) break
        if (from != to) {
            if (getMediaItemAt(to) === item) break
            val count = mediaItemCount
            moveMediaItem(from, to)
            if (mediaItemCount != count || getMediaItemAt(to) !== item || getMediaItemAt(from) === item) break
            for (j in tracked.indices) tracked[j] = shift(tracked[j], from, to)
            anchorAt = shift(anchorAt, from, to)
        }
        if (item.queueTier != QueueTier.USER_QUEUE) {
            val retagged = item.withQueueTier(QueueTier.USER_QUEUE)
            replaceMediaItem(to, retagged)
            if (getMediaItemAt(to).queueTier != QueueTier.USER_QUEUE) break
            if (from == to) retaggedInPlace = true
        }
        moved += byIndex.getValue(picked[k])
    }
    if (retaggedInPlace) onRetaggedInPlace()
    if (moved.isEmpty()) return QueueEditGate.Failed
    return QueueEditGate.Move(moved, picked.drop(moved.size).map { byIndex.getValue(it) })
}

/**
 * Whether an item added through the session is one of the queue's own rows
 * handed back by a queue-screen edit (a move into Next in queue, an Undo):
 * those carry a queue entry id, or — for a restored or party row that has none
 * — a tier other than the default context one. A browse row, a search or a
 * plain track id carries neither, and keeps the service's catalogue
 * resolution. Checked after the service's own browse and folder ids.
 */
internal fun isHandedBackQueueRow(
    queueEntryId: String?,
    queueTier: QueueTier,
    searchQuery: CharSequence?,
): Boolean =
    (queueEntryId != null || queueTier != QueueTier.CONTEXT) && searchQuery.isNullOrBlank()

/**
 * A handed-back queue row as the session takes it: its own uri and
 * `localConfiguration` (a quality upgrade rides in the uri), with the metadata
 * rebuilt the way [toMediaItem] does. A uri naming a local file that has since
 * gone missing is not trusted: the row is rebuilt from its song instead, which
 * re-checks the file. [rebuilt] is that rebuild, taken lazily.
 */
internal fun handedBackQueueItem(
    item: MediaItem,
    isMissingFile: (String) -> Boolean = Downloads::isMissingLocalFile,
    rebuilt: () -> MediaItem = { item.toSong().toMediaItem() },
): MediaItem {
    val config = item.localConfiguration ?: return rebuilt()
    val uri = config.uri
    if ((uri.scheme == "file" || uri.scheme == "content") && isMissingFile(uri.toString())) return rebuilt()
    return item.buildUpon().setMediaMetadata(rebuilt().mediaMetadata).build()
}
