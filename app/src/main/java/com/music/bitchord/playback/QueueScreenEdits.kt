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

/** One call per contiguous run, last run first, so earlier indices stay put. */
private fun Player.removeRuns(indices: Collection<Int>) {
    for (run in QueueEdits.removalRuns(indices)) {
        if (run.first == run.last) removeMediaItem(run.first) else removeMediaItems(run.first, run.last + 1)
    }
}

/**
 * Removes the upcoming rows the screen showed as [targets] and returns what
 * Undo needs to put them back, or null when none of them is still upcoming.
 */
fun Player.removeQueueRows(targets: List<QueueEdits.Target>, known: List<Song>? = null): QueueEdits.Removal? {
    if (targets.isEmpty()) return null
    val live = liveTimeline(known)
    val current = currentMediaItemIndex
    val valid = (QueueEdits.resolveStrict(targets, live) ?: return null).filter { it > current }
    if (valid.isEmpty()) return null
    refreshPayload(live, valid)
    val removal = QueueEdits.capture(live, valid)
    removeRuns(valid)
    return removal
}

/** Clear, undoably: the upcoming Next in queue rows, and nothing else. */
fun Player.clearUserQueueRows(known: List<Song>? = null): QueueEdits.Removal? {
    val live = liveTimeline(known)
    val indices = QueueEdits.userQueueIndices(live, currentMediaItemIndex)
    if (indices.isEmpty()) return null
    refreshPayload(live, indices)
    val removal = QueueEdits.capture(live, indices)
    removeRuns(indices)
    return removal
}

/** The upcoming rows a party queue holds at most; the add paths stop here too (PartySync's own cap is private). */
internal const val PARTY_UPCOMING_LIMIT = 25

/**
 * Whether Undo may put [restoring] rows back into a party queue that holds
 * [upcoming] upcoming rows without passing [PARTY_UPCOMING_LIMIT].
 */
internal fun partyRestoreFits(upcoming: Int, restoring: Int): Boolean =
    upcoming + restoring <= PARTY_UPCOMING_LIMIT

/**
 * Undo: the removed rows back where they were, against the queue as it is
 * now, placed by the identity of the rows that followed them. Consecutive
 * rows go in as one insert. False when the queue was replaced since and
 * nothing went back; true once the rows are in (or already were).
 */
fun Player.restoreQueueRows(removal: QueueEdits.Removal): Boolean {
    val live = liveIdentities()
    val current = currentMediaItemIndex
    // A queue replaced since: its rows are not the ones these came out of.
    if (!removal.belongsTo(live) { upcomingContextIdentities(current) }) return false
    // Walked over the Next in queue block only, not the whole queue.
    var userEnd = current + 1
    while (userEnd < mediaItemCount && getMediaItemAt(userEnd).queueTier == QueueTier.USER_QUEUE) userEnd++
    val plan = QueueEdits.restorePlanByIdentity(removal, live, current, userEnd)
    var k = 0
    while (k < plan.size) {
        var end = k + 1
        while (end < plan.size && plan[end].first == plan[end - 1].first + 1) end++
        val at = plan[k].first.coerceIn(0, mediaItemCount)
        if (end - k == 1) {
            addMediaItem(at, plan[k].second.toMediaItem())
        } else {
            addMediaItems(at, plan.subList(k, end).map { it.second.toMediaItem() })
        }
        k = end
    }
    return true
}

/**
 * Moves the upcoming rows the screen showed as [targets] into Next in queue —
 * the same entries, not copies — to its head when [toHead], to its end
 * otherwise. False when there was nothing to move.
 */
fun Player.moveQueueRowsToUser(
    targets: List<QueueEdits.Target>,
    toHead: Boolean,
    known: List<Song>? = null,
): Boolean {
    if (targets.isEmpty()) return false
    val live = liveTimeline(known)
    val current = currentMediaItemIndex
    val picked = (QueueEdits.resolveStrict(targets, live) ?: return false).filter { it > current }
    refreshPayload(live, picked)
    val move = QueueEdits.moveToUserQueue(live, current, picked, toHead) ?: return false
    removeRuns(move.remove)
    addMediaItems(move.insertAt.coerceIn(0, mediaItemCount), move.songs.map { it.toMediaItem() })
    return true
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
