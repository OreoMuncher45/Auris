package com.music.bitchord.download

import android.content.Context
import android.util.Log
import androidx.annotation.VisibleForTesting
import com.music.bitchord.R
import com.music.bitchord.data.YtMusicRepository
import com.music.bitchord.data.innertube.Innertube
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.settings.AppSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock as withHeld

/**
 * Keeps a downloaded playlist whole.
 *
 * A playlist downloaded whole is a promise about a *moving* thing. The
 * listener likes another song, or adds one to a playlist, and the copy on the
 * device is now short of what the playlist is. Nothing noticed, because
 * nothing looked: the download was a one-off event, and the record it left
 * behind said which tracks it had — not that it should go on having them.
 *
 * So this looks, and takes what is missing.
 *
 * ## The switch is per playlist
 *
 * Downloading a playlist is what turns this on for it — see
 * [SavedCollection.autoDownload], which is written with the record and shown as
 * a switch on the playlist's own page. A playlist with the switch off is not
 * walked at all: the listener said "these files, not this feed", and a sync
 * that went looking anyway would be answering a question they had already
 * answered. Switching it back on fetches everything added in the meantime,
 * because the walk compares the playlist with the disk rather than with a
 * memory of where it left off.
 *
 * Liked Music is the same thing under another id: `VLLM` is the auto-playlist
 * the Liked Songs page *is*, and downloading it records a collection under
 * that id like any other, so the newest like is picked up by exactly the same
 * walk.
 *
 * It can also be asked for without the tap: [AppSettings.downloadLikedSongs]
 * stands in for downloading the page, so the first pass allowed to download
 * fetches the whole of it and files it as that collection — see
 * [collectionsToSync] and [setKeepLiked].
 *
 * ## Why it has to be told when to look
 *
 * A song added to a playlist is *appended* to it, so it sits past the first
 * page of a hundred rows — finding it means following the playlist's
 * continuations to the end. That walk is a handful of requests per playlist,
 * and doing it whenever the app so much as started would be a machine
 * hammering YouTube's API rather than a person using an app. So:
 *
 *  - The walk is throttled by a cooldown that is **written down**, not held in
 *    memory, so a cold start does not re-walk every playlist the listener
 *    owns. The old in-memory timer reset on every process start, which meant
 *    every launch paid for a full walk of everything.
 *  - The walk is also *event-driven*: [refresh] is called the moment the app
 *    itself changes a playlist, so the common case — the listener adds a song
 *    in Auris and expects it to land on the device — does not wait for a
 *    timer at all.
 *
 * ## What it does not do
 *
 * It never deletes. A song taken *out* of a playlist stays on the device: the
 * listener asked for that file to be here, and a playlist's contents are not
 * the listener's filing system. Only additions are acted on.
 *
 * It never brings back a track the listener deleted by hand. That deletion is
 * the more specific instruction and it was made later, so it outranks this
 * path — see [Downloads.deletedByHand] and [missingFromPlaylist].
 *
 * It never runs offline. A sync is a network walk, and the whole point of
 * the offline switch is that nothing goes out — see
 * [com.music.bitchord.data.NetworkPolicy], which is where that promise is
 * kept.
 */
object DownloadedPlaylistSync {

    private const val TAG = "BitChord"

    /** Where the cooldown is written down, so it survives the process. */
    private const val PREFS = "bitchord_playlist_sync"
    private const val KEY_LAST_PASS = "last_pass_at"

    /**
     * How long between passes.
     *
     * Long enough that a listener who opens the app twenty times a day is not
     * walked twenty times, and short enough that a song added this morning is
     * on the device by the time they look. It used to be half an hour, which
     * with a persisted clock meant a song added just after a pass waited until
     * the next one — the whole of the "new songs never arrive" complaint.
     */
    private const val PERIOD_MS = 5 * 60 * 1000L

    /**
     * How long one playlist is left alone after it has been looked at.
     *
     * The walk to the end of a playlist is a handful of requests, so it is not
     * something to do every time a page is opened. The global pass picks the
     * rest up within [PERIOD_MS].
     */
    private const val REFRESH_COOLDOWN_MS = 2 * 60 * 1000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** One pass at a time: two walks would fetch the same pages twice. */
    private val mutex = Mutex()

    /**
     * Runs a pass, if one is due and the device is allowed to talk to the
     * network.
     *
     * Cheap to call from anywhere: the throttling and the offline check are
     * both here, so no caller has to remember them.
     */
    fun schedule(context: Context) {
        val app = context.applicationContext
        scope.launch {
            if (AppSettings.effectiveOffline.value) return@launch
            if (!AppSettings.downloadsAllowedNow) return@launch
            mutex.withLock {
                if (!passDue(app)) return@withLock
                markPass(app)
                runCatching { sync(app) }
                    .onFailure { Log.w(TAG, "the downloaded-playlist sync failed: ${it.message}") }
            }
        }
    }

    /**
     * Looks at one playlist now, because the app knows it changed.
     *
     * Skips the *global* cooldown: the caller is not guessing — it has just
     * added a track, or opened a page whose contents moved — and waiting half
     * an hour for a thing that already happened is what made this feel broken.
     *
     * A playlist that was never downloaded whole is not walked: there is no
     * promise to keep, and fetching it would be a request for nothing. Neither
     * is one whose switch is off — see [Downloads.syncableCollections].
     *
     * [force] is for the caller that knows the playlist changed *just now* —
     * a track added through the app's own picker. A page merely being opened
     * is not that: a listener flicking between playlists must not turn into a
     * machine walking each one to its end, so an unforced refresh is held to
     * [REFRESH_COOLDOWN_MS] per playlist.
     */
    fun refresh(context: Context, playlistId: String, force: Boolean = false) {
        val app = context.applicationContext
        scope.launch {
            if (AppSettings.effectiveOffline.value) return@launch
            // Wi-Fi only on mobile data: [Downloads.enqueueAll] would refuse
            // every track, and the pass would still write them into the
            // record as asked for, so the next pass on Wi-Fi took them for
            // handled and they never arrived. Left for that pass instead.
            if (!AppSettings.downloadsAllowedNow) return@launch
            if (!force && !refreshDue(playlistId)) return@launch
            mutex.withLock {
                if (!force && !refreshDue(playlistId)) return@withLock
                markRefresh(playlistId)
                runCatching { sync(app, only = playlistId) }
                    .onFailure { Log.w(TAG, "the playlist refresh failed: ${it.message}") }
            }
        }
    }

    /**
     * Turns "keep liked songs downloaded" on or off, from Settings or from the
     * Liked Music page's own switch, so the two never disagree.
     *
     * On, the first fill starts now if downloads are allowed, and otherwise
     * waits for the next pass that is. Off, nothing already here is deleted:
     * the next like simply stops arriving, as with any playlist's switch.
     */
    fun setKeepLiked(context: Context, on: Boolean) {
        // Called on the main thread, so it never waits on a lock: the choice is
        // published at once (see [keepLikedNow]), and a pass admitting right
        // now re-reads it at its commit point and takes back what it queued
        // (see [admit]). The setting itself is written here unless the
        // reconcile holds [likedSwitchLock] for its few reads and writes, in
        // which case that holder writes it the moment it lets go.
        pendingKeepLiked.set(on)
        applyPendingKeepLiked()
        // The saved Liked Music record only exists once the download index has
        // loaded; set before that, the load would bring back its old switch.
        // Applied from the preference as it stands then, so quick toggles end
        // where the last one left it. Under the collections lock, so this runs
        // after any pass admitting when the toggle landed: a record switch that
        // pass left On is turned back Off here.
        scope.launch {
            Downloads.awaitIndexReady()
            // Read and written under the collections lock, so two quick toggles
            // can't each act on the other's stale reading.
            Downloads.withCollectionsHeld {
                val wanted = keepLikedNow()
                Downloads.collectionFor(YtMusicRepository.LIKED_MUSIC)
                    ?.takeIf { it.autoDownload != wanted }
                    ?.let { Downloads.setAutoDownloadNewSongs(it.id, wanted) }
            }
        }
        if (on) refresh(context, YtMusicRepository.LIKED_MUSIC, force = true)
    }

    /**
     * Bring the Liked Music record's switch and [AppSettings.downloadLikedSongs]
     * back into agreement before the setting decides this pass.
     *
     * The Settings row and the Liked Music page show the switch On when the
     * record is On, so a record On with the setting Off was a switch that
     * looked On while every pass refused it. See [likedSwitchReconciliation].
     */
    private fun reconcileLikedSwitch() {
        Downloads.withCollectionsHeld {
            val record = Downloads.collectionFor(YtMusicRepository.LIKED_MUSIC) ?: return@withCollectionsHeld
            // The setting is read and written under [likedSwitchLock], so an
            // explicit toggle from [setKeepLiked] is either seen here (as
            // chosen, with its value) or written after this lets go.
            likedSwitchLock.withHeld {
                when (
                    likedSwitchReconciliation(
                        recordOn = record.autoDownload,
                        settingOn = keepLikedNow(),
                        settingChosen = AppSettings.downloadLikedSongsChosen || pendingKeepLiked.get() != null,
                    )
                ) {
                    LikedSwitchFix.SETTING_ON -> AppSettings.setDownloadLikedSongs(true)
                    LikedSwitchFix.RECORD_OFF -> Downloads.setAutoDownloadNewSongs(record.id, false)
                    LikedSwitchFix.RECORD_ON -> Downloads.setAutoDownloadNewSongs(record.id, true)
                    LikedSwitchFix.NONE -> Unit
                }
            }
            // A toggle that found the lock held left its write to the holder.
            applyPendingKeepLiked()
        }
    }

    /**
     * Orders the reconcile's read-and-write of the keep-liked setting against
     * an explicit toggle's write in [setKeepLiked], which never waits for it:
     * the toggle only ever *tries* the lock, and when it is held leaves its
     * choice in [pendingKeepLiked] for the holder to write after it lets go
     * (see [applyPendingKeepLiked]). So the reconcile's write of the setting
     * can never land after, and undo, the listener's.
     *
     * Held only by the reconcile, for a few in-memory reads and writes, and by
     * [applyPendingKeepLiked] for one setting write; never by a Liked Music
     * pass's enqueue. Lock order: the listener's session lock
     * ([Innertube.whileListener]), then the collections lock
     * ([Downloads.withCollectionsHeld]), then this one, then the record's own
     * locks inside [Downloads].
     */
    private val likedSwitchLock = ReentrantLock()

    /**
     * The listener's last keep-liked toggle while it is not yet written to
     * [AppSettings.downloadLikedSongs], else null. Set before the write, so
     * [keepLikedNow] answers with the toggle from the moment it is made.
     */
    private val pendingKeepLiked = AtomicReference<Boolean?>(null)

    /**
     * Whether Liked Music is to be kept downloaded right now, counting a toggle
     * not yet written to the setting. Lock-free; this is what every pass check
     * reads.
     */
    private fun keepLikedNow(): Boolean = pendingKeepLiked.get() ?: AppSettings.downloadLikedSongs.value

    /**
     * Writes [pendingKeepLiked] to the setting if [likedSwitchLock] is free;
     * if not, the holder calls this again once it lets go. Never blocks.
     *
     * The pending choice is cleared only after it is written, and only if no
     * newer toggle replaced it meanwhile, so [keepLikedNow] never reads the
     * old setting in between.
     */
    private fun applyPendingKeepLiked() {
        while (pendingKeepLiked.get() != null && likedSwitchLock.tryLock()) {
            try {
                val choice = pendingKeepLiked.get() ?: continue
                AppSettings.setDownloadLikedSongs(choice)
                pendingKeepLiked.compareAndSet(choice, null)
            } finally {
                likedSwitchLock.unlock()
            }
        }
    }

    /** When each playlist was last looked at, so one is not walked twice. */
    private val refreshedAt = ConcurrentHashMap<String, Long>()

    /** Whether this playlist was looked at recently enough to skip it. */
    private fun refreshDue(playlistId: String): Boolean {
        val last = refreshedAt[playlistId] ?: return true
        return System.currentTimeMillis() - last >= REFRESH_COOLDOWN_MS
    }

    /** Writes down that this playlist was just looked at. */
    private fun markRefresh(playlistId: String) {
        refreshedAt[playlistId] = System.currentTimeMillis()
    }

    /**
     * The pass itself: every downloaded playlist whose switch is on, looked
     * at, and what is missing taken.
     *
     * @param only one playlist to look at, or null for all of them.
     */
    suspend fun sync(context: Context, only: String? = null) {
        // The index is read off disk on a background thread, and until it is
        // there the app answers "nothing has been downloaded" — which is
        // exactly the answer that makes this pass a no-op. So the pass waits
        // for the answer it is going to act on.
        Downloads.awaitIndexReady()
        reconcileLikedSwitch()
        val collections = collectionsToSync(
            syncable = Downloads.syncableCollections(),
            all = Downloads.collections.value,
            keepLiked = keepLikedNow(),
            likedTitle = context.getString(R.string.auto_liked),
        ).filter { only == null || samePlaylist(it.id, only) }
        if (collections.isEmpty()) return
        // What is really on the disk, not what the record claims: a file
        // deleted from a file manager leaves its record behind, and a track
        // whose file is gone must be fetched again rather than counted as
        // already here.
        val onDisk = Downloads.getDownloadedSongs(context).map { it.videoId }.toSet()
        // The tracks the listener deleted by hand. They are not missing — they
        // were asked for and taken away again — and a sync that put them back
        // would be undoing a decision the listener made on purpose.
        val deleted = Downloads.deletedByHandIds()
        for (collection in collections) {
            // Liked Music is the listener's own: admitted only for the listener
            // (and generation) it was read for. A candidate under validation is
            // never in the shared session, so this is the whole check.
            val readFor = Innertube.listenerStamp()
            val result = YtMusicRepository.browseSongsPaged(collection.id)
            val remote = result.getOrNull()
            if (remote.isNullOrEmpty()) {
                // Named, not swallowed: an empty answer and a failed request
                // both mean "nothing to do", and the difference is the whole
                // of whether the next report can be acted on.
                Log.w(
                    TAG,
                    "could not read ${collection.title}: " +
                        (result.exceptionOrNull()?.message ?: "the playlist is empty"),
                )
                continue
            }
            val recorded = collection.videoIds.toSet()
            val missing = missingFromPlaylist(remote, onDisk, deleted, recorded)
            // Tracks of the playlist that are on the device but not in its
            // record — one the queue refused on an earlier pass and that
            // arrived by another path since. Not fetched, but filed, so the
            // record says what the release really holds.
            // `onDisk` was read before the playlist request, which can take
            // seconds: a file deleted meanwhile must not be filed as here, or
            // no later pass would fetch it. Checked afresh, track by track,
            // and only for the few this would record without downloading.
            val candidates = onDiskNotRecorded(remote, onDisk, deleted, recorded)
            val unrecorded = stillOnDisk(candidates) { Downloads.stillOnDisk(context, it) }
            // Read as on disk, but gone by now: filed by no path, the first
            // fill included, so a later pass fetches them.
            val vanished = candidates.mapTo(HashSet()) { it.videoId } - unrecorded.mapTo(HashSet()) { it.videoId }
            // Liked Music kept by the setting, with no record yet: the first
            // fill. Filed whole, like a tap on the page's download button, so
            // the liked songs already on the device are in it too.
            val liked = samePlaylist(collection.id, YtMusicRepository.LIKED_MUSIC)
            val target = DownloadTarget(
                id = collection.id,
                title = collection.title,
                subtitle = collection.subtitle,
                thumbnailUrl = collection.thumbnailUrl,
                playlist = collection.playlist,
            )
            // The last check that the release is still wanted, the enqueue and
            // the record write are one step under the record's lock. A switch
            // turned off or a release deleted while this pass was reading then
            // either lands first and is seen here, or lands after and finds
            // what this step queued in the record. See [Downloads.deleteCollection]
            // and [setKeepLiked].
            // Liked Music is admitted while the session it was read for is still
            // current, held there for the check and the enqueue together: an
            // account switch can't land between them (see [admitForListener]).
            val admitted = admitForListener(liked, readFor, Innertube::whileListener) {
                Downloads.withCollectionsHeld {
                    admit(context, collection.id, collection.title, liked, target, remote, missing, unrecorded, vanished)
                }
            }
            if (!admitted) Log.w(TAG, "Liked Music was read for another listener; not admitted")
        }
    }

    /**
     * Test hook: runs in [admit] for Liked Music after the still-wanted check
     * and before the enqueue — the point an opt-out used to slip into.
     */
    @VisibleForTesting
    @Volatile
    internal var beforeLikedEnqueue: (() -> Unit)? = null

    /**
     * Queue [missing] for one release and grow its record — with what it
     * queued and with [unrecorded], the playlist's tracks already on the
     * device — if the release is still wanted. Called under
     * [Downloads.withCollectionsHeld].
     *
     * For Liked Music the setting is the check, and [setKeepLiked] changes it
     * without any lock this holds, so the main thread never waits on an
     * enqueue. An Off landing between the check and the enqueue used to let
     * this pass queue liked songs after the opt-out; it is now caught by the
     * second check, after the enqueue, which takes back what this call
     * queued.
     */
    @VisibleForTesting
    internal fun admit(
        context: Context,
        id: String,
        title: String,
        liked: Boolean,
        target: DownloadTarget,
        remote: List<Song>,
        missing: List<Song>,
        unrecorded: List<Song>,
        vanished: Set<String>,
    ) {
        val firstFill = liked && id !in Downloads.collections.value
        val keepLiked = { liked && keepLikedNow() }
        // Switched off, or the download deleted, while this pass was reading.
        // For Liked Music the setting is the listener's word: [setKeepLiked]
        // turns it off first and reconciles the record's switch later, so a
        // pass reading the record in between must not take it for On.
        val stillWanted = if (liked) keepLiked() else Downloads.collections.value[id]?.autoDownload == true
        if (!stillWanted) return
        if (missing.isEmpty() && unrecorded.isEmpty() && !firstFill) return
        if (liked) beforeLikedEnqueue?.invoke()
        val asked = missing.map { it.videoId }
        val enqueued = if (missing.isNotEmpty()) {
            Log.i(TAG, "$title: ${missing.size} new track(s) to download")
            Downloads.enqueueBatch(context, missing, title, automatic = true)
        } else {
            null
        }
        // The commit point for Liked Music. An Off is published before
        // anything else it does (see [setKeepLiked]), so one that landed after
        // the first check is read here, and what this call queued is taken
        // back before anything is marked or recorded: nothing it queued
        // outlives an Off made while it ran. Only what this pass alone asked
        // for: a track the listener asked for meanwhile, by joining this
        // pass's ask or by cancelling and asking again, is theirs to keep
        // (see [Downloads.withdraw]). One landing after this read finds
        // the tracks queued before it, as with a delete; the record switch this
        // step leaves reads the setting under the record's lock, and if it was
        // still On then, the toggle's own follow-up turns it Off once this step
        // lets go of the collections lock.
        if (liked && !keepLikedNow()) {
            enqueued?.let(Downloads::withdraw)
            return
        }
        var refused = emptySet<String>()
        if (enqueued != null) {
            val admitted = enqueued.admitted
            Downloads.markRequested(id, asked.filter { it in admitted })
            refused = asked.toSet() - admitted
        }
        // The record grows with what was asked for, so the next pass knows
        // these are not new any more — whether or not the download itself
        // finished. A song the queue turned away (Wi-Fi only came back on,
        // or the service could not start) is left out, so the next pass
        // still sees it as missing.
        Downloads.rememberCollection(
            target,
            recordOrder(
                remote = remote,
                recorded = Downloads.collections.value[id]?.videoIds.orEmpty(),
                added = filedThisPass(firstFill, remote, missing, unrecorded, vanished),
                refused = refused,
            ),
            // Grow the record only if it is still there; the first fill is
            // what creates it, with the switch the setting has right now.
            keepSwitch = !firstFill,
            switchOn = keepLiked,
            // The pass's own fill never writes the keep-liked setting.
            askedByListener = false,
        )
    }

    /** Whether the last pass was long enough ago to do another one. */
    private fun passDue(context: Context): Boolean {
        val last = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getLong(KEY_LAST_PASS, 0L)
        return System.currentTimeMillis() - last >= PERIOD_MS
    }

    /** Writes down that a pass has just happened, so the next one waits. */
    private fun markPass(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putLong(KEY_LAST_PASS, System.currentTimeMillis())
            .apply()
    }
}

/**
 * The tracks of [remote] that are not on the device yet and may be fetched.
 *
 * Three rules, and each one is a complaint:
 *
 *  - A track already on the disk is not fetched again.
 *  - A track of the listener's own is not fetched at all: their own music is
 *    already on the device, which is what "local" means.
 *  - A track they deleted by hand is never fetched again, however clearly the
 *    playlist still names it. The deletion is the more specific instruction
 *    and it came later, so it wins over "this playlist is downloaded whole".
 *
 * What the collection already asked for also counts, and this is the rule
 * that stopped the queue refilling itself: the on-disk set is a projection,
 * and it is not complete. A cold start can read it before the index is ready,
 * and a file saved under a fetched id does not necessarily list the id the
 * playlist asked for. Judged on disk alone, every one of those tracks looked
 * new again on the next launch, so completed downloads — and ones the
 * listener had cleared from the queue — were re-enqueued on every restart.
 * [alreadyRequested] is the collection's own record, which survives a restart
 * and says these were already taken care of. A hand-deleted track is still
 * covered by [deletedByHand], which is the more specific instruction.
 *
 * Split out as plain arguments so the rules can be tested without a device, a
 * network or a playlist: they are the whole of what makes this correct.
 */
/**
 * What a pass hands the record: the tracks it adds ([added], less [refused]),
 * set in the playlist's own order among those already [recorded]. The record
 * puts the list it is given first, so handing it only the new tracks filed a
 * song refused on the first fill and admitted later ahead of the rest.
 */
internal fun recordOrder(
    remote: List<Song>,
    recorded: List<String>,
    added: List<Song>,
    refused: Set<String>,
): List<Song> {
    val adding = added.mapTo(HashSet()) { it.videoId } - refused
    if (adding.isEmpty()) return emptyList()
    val keep = recorded.toHashSet() + adding
    return remote.filter { it.videoId in keep }.distinctBy { it.videoId }
}

/**
 * The tracks of [remote] that are on the device but missing from the release's
 * record ([alreadyRecorded]): filed without being fetched. The same exclusions
 * as [missingFromPlaylist] hold — a track the listener deleted by hand, or a
 * file of their own, is never claimed for the release.
 */
internal fun onDiskNotRecorded(
    remote: List<Song>,
    onDisk: Set<String>,
    deletedByHand: Set<String>,
    alreadyRecorded: Set<String>,
): List<Song> = remote.filter { song ->
    song.videoId in onDisk &&
        song.videoId !in deletedByHand &&
        song.videoId !in alreadyRecorded &&
        !song.isDeviceFile()
}

internal fun missingFromPlaylist(
    remote: List<Song>,
    onDisk: Set<String>,
    deletedByHand: Set<String>,
    alreadyRequested: Set<String> = emptySet(),
): List<Song> = remote.filter { song ->
    song.videoId !in onDisk &&
        song.videoId !in deletedByHand &&
        song.videoId !in alreadyRequested &&
        !song.isDeviceFile()
}

/**
 * What a pass walks: the downloaded playlists whose switch is on, and Liked
 * Music while [keepLiked] says to keep it downloaded.
 *
 * With [keepLiked] and no record of Liked Music yet, an empty one stands in for
 * it, named [likedTitle]. The walk then finds every liked song missing, and
 * writing down what it asked for is what files the collection — the same
 * record a tap on the page's download button would have left. With a record
 * already on file that one is walked, whatever its own switch says, since
 * [keepLiked] is the listener's later word on it.
 */
internal fun collectionsToSync(
    syncable: List<SavedCollection>,
    all: Map<String, SavedCollection>,
    keepLiked: Boolean,
    likedTitle: String,
): List<SavedCollection> {
    if (!keepLiked) return syncable
    val liked = all.values.firstOrNull { samePlaylist(it.id, YtMusicRepository.LIKED_MUSIC) }
        ?: SavedCollection(id = YtMusicRepository.LIKED_MUSIC, title = likedTitle, playlist = true)
    return syncable.filterNot { samePlaylist(it.id, liked.id) } + liked
}

/** Whether two ids name the same playlist, with or without YouTube's `VL`. */
internal fun samePlaylist(a: String, b: String): Boolean = a.removePrefix("VL") == b.removePrefix("VL")

/** Whether this song is a file of the listener's own rather than a track to fetch. */
internal fun Song.isDeviceFile(): Boolean =
    videoId.startsWith("file://") || videoId.startsWith("content://")


/**
 * Runs [admit] for a sync pass's read: directly for a public playlist, and for
 * Liked Music only inside [whileListener] for the session it was read for, so
 * the stamp check and the enqueue are one step no account switch can split.
 * False when Liked Music was read for a session that is no longer current.
 */
internal fun <S> admitForListener(
    liked: Boolean,
    readFor: S,
    whileListener: (S, () -> Unit) -> Unit?,
    admit: () -> Unit,
): Boolean {
    if (!liked) {
        admit()
        return true
    }
    return whileListener(readFor, admit) != null
}

/** What [likedSwitchReconciliation] changes so the record and the setting agree. */
internal enum class LikedSwitchFix { NONE, SETTING_ON, RECORD_OFF, RECORD_ON }

/**
 * How a Liked Music record's switch and the keep-liked setting are brought into
 * agreement when they differ.
 *
 * The setting is the listener's word once they have set it: [setKeepLiked]
 * writes it first and the record after, so a record left On under an explicit
 * Off is an Off whose second half never landed, and is finished. A setting
 * never chosen leaves the record's switch as the only choice made, so it wins.
 * A setting On over a record Off is an On whose record update never landed
 * (the process ended in between): the record follows it, or the page would
 * show Off and its tap could only ask for On again.
 */
internal fun likedSwitchReconciliation(recordOn: Boolean, settingOn: Boolean, settingChosen: Boolean): LikedSwitchFix =
    when {
        recordOn == settingOn -> LikedSwitchFix.NONE
        settingOn -> LikedSwitchFix.RECORD_ON
        settingChosen -> LikedSwitchFix.RECORD_OFF
        else -> LikedSwitchFix.SETTING_ON
    }

/**
 * The tracks of [candidates] whose files [exists] still finds. A track whose
 * file is gone is left out, so it stays unrecorded and a later pass can
 * download it again.
 */
internal suspend fun stillOnDisk(candidates: List<Song>, exists: suspend (String) -> Boolean): List<Song> =
    if (candidates.isEmpty()) candidates else candidates.filter { exists(it.videoId) }

/**
 * The tracks a pass files in the record. A first fill files the whole
 * playlist, like a tap on the page's download button, except tracks read as
 * on disk whose files are gone by now ([vanished]): those stay out, so a
 * later pass sees them as missing and fetches them. Any other pass files what
 * it asked for and what it found still on disk.
 */
internal fun filedThisPass(
    firstFill: Boolean,
    remote: List<Song>,
    missing: List<Song>,
    unrecorded: List<Song>,
    vanished: Set<String>,
): List<Song> = if (firstFill) remote.filter { it.videoId !in vanished } else missing + unrecorded

