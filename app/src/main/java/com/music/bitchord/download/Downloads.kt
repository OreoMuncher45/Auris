package com.music.bitchord.download

import android.content.Context
import android.os.SystemClock
import android.content.Intent
import android.content.SharedPreferences
import android.media.MediaMetadataRetriever
import android.net.Uri
import com.music.bitchord.data.DebugLog as Log
import androidx.core.content.ContextCompat
import com.music.bitchord.data.YtMusicRepository
import com.music.bitchord.data.innertube.StreamResolver
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.data.settings.DownloadQuality
import com.music.bitchord.data.sources.SourceRegistry
import com.music.bitchord.data.sources.SourceResolver
import com.music.bitchord.data.sources.SourceStream
import com.music.bitchord.data.sources.StreamFormat
import com.music.bitchord.data.sources.TrackMatcher
import com.music.bitchord.playback.AudioCache
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import java.io.OutputStream
import java.io.File
import java.util.Locale

/** Where a track is between "not on this device" and "on it". */
sealed interface DownloadState {

    /** Accepted, waiting for the one in front of it. */
    data object Queued : DownloadState

    /** [fraction] is 0f until the length is known, which is the first thing asked for. */
    data class Running(val fraction: Float) : DownloadState

    /**
     * [generation] makes every failure its own value: two failures with the
     * same [reason] still compare unequal, so clearing the one a row showed
     * (see [Downloads.dismissFailure]) can never clear a later one, even
     * through the state flow's equality-based compare-and-set.
     */
    data class Failed(
        val reason: String,
        val generation: Long = failureGenerations.incrementAndGet(),
    ) : DownloadState
}

private val failureGenerations = java.util.concurrent.atomic.AtomicLong()

/**
 * [active] without [shown], if [shown] is still the entry for [videoId];
 * otherwise [active] unchanged, so a retry or a newer failure stays.
 */
internal fun withoutShownFailure(
    active: Map<String, DownloadState>,
    videoId: String,
    shown: DownloadState.Failed,
): Map<String, DownloadState> = if (active[videoId] == shown) active - videoId else active

/**
 * The download queue, and the record of what came out of it.
 *
 * Split deliberately into two pieces of state that look similar and behave
 * nothing alike:
 *
 *  - [active] is what is happening now — queued, running, just failed. It lives
 *    in memory, is driven by [DownloadService], and is empty on a cold start
 *    because a download interrupted by the process dying did not happen.
 *  - [saved] is what exists on disk, keyed by videoId and remembered across
 *    launches. It is the only way the app can answer "do I already have this?"
 *    without a media-store query per row, and the only way it knows *which*
 *    file a track corresponds to when asked to delete it.
 *
 * [saved] is a claim about a folder this app does not own. The user is expected
 * to manage Downloads with a file manager, so an entry here can outlive the
 * file it names — which is why every read of it goes through [savedUri], and
 * why that verifies before it answers.
 */
object Downloads {

    private const val TAG = "BitChord"
    private const val KEY_SAVED_METADATA = "downloaded_tracks_metadata"
    private const val KEY_SAVED_COLLECTIONS = "downloaded_collections"

    /**
     * The index lives here, not in the settings file.
     *
     * See [migrateLegacy]. The only thing worth keeping on disk that is not
     * rewritten on every download is the record of which downloads exist.
     */
    private const val PREFS_FILE = "bitchord_downloads"

    /** Where it lived until this release; read once, then cleared. */
    private const val LEGACY_PREFS_FILE = "bitchord_settings"

    /**
     * Bumped when a blob's shape changes. A future field that cannot be
     * defaulted should refuse to load loudly rather than silently emptying a
     * library that exists on disk.
     */
    private const val INDEX_VERSION = 1
    private const val KEY_INDEX_VERSION = "downloaded_index_version"

    private lateinit var prefs: SharedPreferences

    /**
     * Set in [init] so the *synchronous* existence check can verify a
     * `content://` record without a [Context] in hand — see [existsFor]. The
     * app is single-process, so this is set before anything can ask.
     */
    private lateinit var appContext: Context

    /**
     * Whether a recorded uri still resolves to a file, remembered for the life
     * of a playback decision.
     *
     * Verifying a `content://` download costs a binder round trip, which is why
     * [isMissingLocalFile] used to refuse to answer for anything but `file://`
     * and leave `content://` records permanently unverified — one code path
     * checking, four others not, so the same track could be reported as
     * downloaded by the song sheet and unplayable by the player. The check is
     * cheap enough once per uri, so the refusal is not needed: answer it, and
     * remember the answer.
     *
     * Invalidated wholesale by any mutation of the record ([record], [forget],
     * [recordCollections]) and by [invalidateExistence], so a file deleted
     * behind the app's back is re-checked on the next play. Bounded, and
     * cleared rather than evicted, because a library is small enough that the
     * whole working set fits and a partial eviction buys nothing.
     */
    private val existsMemo = ConcurrentHashMap<String, Boolean>()

    /** Drops every remembered existence answer. Forgets are rare; this is cheap. */
    fun invalidateExistence() = existsMemo.clear()

    private const val EXISTS_MEMO_LIMIT = 8_000
    private val json = Json { ignoreUnknownKeys = true }
    private val serializer = MapSerializer(String.serializer(), String.serializer())
    private val metadataSerializer = MapSerializer(String.serializer(), SavedSongMetadata.serializer())
    private val collectionSerializer = MapSerializer(String.serializer(), SavedCollection.serializer())

    /** The list of tracks deleted by hand; a plain list of ids. */
    private val deletedSerializer = kotlinx.serialization.builtins.ListSerializer(String.serializer())

    private val _active = MutableStateFlow<Map<String, DownloadState>>(emptyMap())
    val active: StateFlow<Map<String, DownloadState>> = _active.asStateFlow()

    /**
     * Ids asked for as part of a release's own download tap, by the browseId
     * that was tapped.
     *
     * [active] is one flat map for the whole app — a track queued from one
     * release is still the same row if it happens to sit in another release
     * too, and correctly so. But that means a release page can't tell "one of
     * my tracks is queued" apart from "one of my tracks is queued *because I
     * was asked for*" just by scanning [active] for its own ids: two releases
     * that happen to share a track would both read as downloading the moment
     * either one is. This is what lets a release's header ask the narrower
     * question instead — never pruned explicitly, since a stale id here is
     * harmless once it drops out of [active].
     */
    private val _requested = MutableStateFlow<Map<String, Set<String>>>(emptyMap())
    val requested: StateFlow<Map<String, Set<String>>> = _requested.asStateFlow()

    /** Record that [videoIds] were asked for as [browseId]'s own release. */
    fun markRequested(browseId: String, videoIds: Collection<String>) {
        if (videoIds.isEmpty()) return
        _requested.update { it + (browseId to (it[browseId].orEmpty() + videoIds)) }
    }

    private val _saved = MutableStateFlow<Map<String, String>>(emptyMap())

    /** videoId to the uri of the file saved for it. */
    val saved: StateFlow<Map<String, String>> = _saved.asStateFlow()

    private val _savedMetadata = MutableStateFlow<Map<String, SavedSongMetadata>>(emptyMap())

    /**
     * The same records with their display metadata — title, artist, artwork,
     * format. Read for the Liked cache join, which needs a row's file *and* its
     * badge from one map rather than two.
     */
    internal val savedMetadata: Map<String, SavedSongMetadata> get() = _savedMetadata.value

    private val _collections = MutableStateFlow<Map<String, SavedCollection>>(emptyMap())

    /**
     * The releases that were downloaded *as* releases, by the id they were asked
     * for under.
     *
     * Read by the Downloads page so a batch download reads back as the thing
     * that was tapped. Exposed rather than kept private because the page is a
     * snapshot and has to be retaken when this changes — see
     * [collectionsAmong], which is what turns it into something drawable.
     */
    val collections: StateFlow<Map<String, SavedCollection>> = _collections.asStateFlow()

    /**
     * The tracks the listener deleted by hand, and nothing else.
     *
     * A deletion is an instruction, and the only kind that outranks every
     * automatic path in the app: the played-song download, the
     * downloaded-playlist sync, anything else that would put the file back.
     * Without a record of it, the next pass over the playlist fetched the
     * track again — which is the exact complaint this exists to answer.
     *
     * Written down rather than remembered in memory, because the paths that
     * would act on it are the ones that run when the app was not looking: the
     * sync's pass happens half an hour later, and a fresh process knows
     * nothing.
     *
     * Cleared when the listener asks for the track again by hand. The later
     * instruction wins.
     */
    private val _deletedByHand = MutableStateFlow<Set<String>>(emptySet())

    /**
     * Whether [videoId] was deleted by the listener, and must not come back on
     * its own.
     */
    fun deletedByHand(videoId: String): Boolean = videoId in _deletedByHand.value

    /** The ids themselves, for callers that ask about a whole batch. */
    fun deletedByHandIds(): Set<String> = _deletedByHand.value

    /** Guards the mark-and-write pair, so two deletions cannot race. */
    private val deletedLock = Any()

    /**
     * Records that the listener deleted [videoId] by hand.
     *
     * Called from [delete] — the one door every explicit deletion comes
     * through, whether it was one track or a whole release — so no path can
     * delete a file and leave the app free to fetch it again.
     *
     * Committed rather than applied: a mark that is still in memory when the
     * process dies is a mark that is gone, and the thing it protects is a
     * file the listener asked not to have.
     */
    fun markDeletedByHand(videoId: String) {
        if (videoId.isBlank()) return
        synchronized(deletedLock) {
            val updated = _deletedByHand.value + videoId
            _deletedByHand.value = updated
            persistDeletedByHand(updated)
        }
    }

    /**
     * Forgets the mark on [videoId], because the listener asked for it again.
     *
     * The later instruction wins: a track deleted by hand and then downloaded
     * by hand is a track they want.
     */
    fun clearDeletedByHand(videoId: String) {
        if (videoId.isBlank()) return
        synchronized(deletedLock) {
            val current = _deletedByHand.value
            if (videoId !in current) return
            val updated = current - videoId
            _deletedByHand.value = updated
            persistDeletedByHand(updated)
        }
    }

    /**
     * [clearDeletedByHand] for a whole batch, with one write.
     *
     * Re-downloading a release the listener had deleted cleared each track's
     * mark on its own, and each clear is a synchronous `commit()` — an fsync
     * per track, on the main thread that the download button runs on.
     */
    fun clearDeletedByHand(videoIds: Collection<String>) {
        synchronized(deletedLock) {
            val current = _deletedByHand.value
            val updated = current - videoIds.filterTo(HashSet()) { it.isNotBlank() }
            if (updated.size == current.size) return
            _deletedByHand.value = updated
            persistDeletedByHand(updated)
        }
    }

    /** Writes the marks down. Called with the lock held. */
    private fun persistDeletedByHand(ids: Set<String>) {
        if (!::prefs.isInitialized) return
        prefs.edit()
            .putString(KEY_DELETED_BY_HAND, json.encodeToString(deletedSerializer, ids.toList()))
            .commit()
    }

    /** Reads the marks back. A blob that will not parse means no marks. */
    private fun readDeletedByHand(): Set<String> {
        if (!::prefs.isInitialized) return emptySet()
        val raw = prefs.getString(KEY_DELETED_BY_HAND, null) ?: return emptySet()
        return runCatching { json.decodeFromString(deletedSerializer, raw).toSet() }
            .getOrElse {
                Log.w(TAG, "the deleted-by-hand list is unreadable (${it.message}); treating it as empty")
                emptySet()
            }
    }

    /** Waiting, in the order asked for. Guarded by [lock]. */
    private val pending = LinkedHashMap<String, Song>()

    private val lock = Any()

    /**
     * The tracks taken off the queue and not yet finished, to the job fetching
     * each — null in the gap between a worker claiming a track and its job
     * existing.
     *
     * A map rather than the single slot this used to be, because several
     * downloads run at once now. That plurality is the only reason it is here:
     * [cancel] has to find *this* track's job among several, and a worker
     * claiming the next track must not be able to step on another worker's.
     * Guarded by [lock].
     */
    private val running = LinkedHashMap<String, Job?>()

    /**
     * Which claim each [running] entry is: a number [takeNextClaim] hands the
     * worker, so its [onRunning] and [onIdle] act only on its own claim. A
     * cancelled track asked for again can be claimed by another worker before
     * the first one reports; the job alone can't tell the two apart in the gap
     * before a job is attached. Same keys as [running]. Under [lock].
     */
    private val claims = HashMap<String, Long>()
    private var claimCounter = 0L

    /**
     * Which ask each track's progress row belongs to: stamped, under [lock],
     * by every ask that publishes one (a fresh admission, or a refusal), and
     * read by a worker when it claims the track. A cancelled job clears the
     * row only while the stamp is still the one it claimed under, so a newer
     * ask's row (queued, running or failed) is never erased by an older job's
     * late cleanup; see [clearCancelled]. Kept as long as the track's
     * [admissions] entry, and dropped with it in [dropUnderLock]: a row a
     * finished worker left (its failure, say) still belongs to the ask that
     * stamped it, until a newer ask stamps over it.
     *
     * The one ownership rule, for [withdraw] and [clearCancelled] alike: a
     * row is the ask's whose stamp is current. [withdraw] takes a track back
     * only while its admission is the pass's own, nobody joined it, and its
     * stamp is still the current one; a cancelled run clears only while the
     * stamp it claimed under is current. The states it covers are pinned in
     * `DownloadClaimsTest`'s state table.
     * Under [lock].
     */
    private val rowStamps = HashMap<String, Long>()
    private var rowStampCounter = 0L

    /** A new ask is about to publish [id]'s row. Under [lock]. */
    private fun stampRow(id: String) {
        rowStamps[id] = ++rowStampCounter
    }

    /**
     * A track a worker took off the queue: which claim on it is the worker's,
     * and the row stamp it was claimed under.
     */
    internal class Claim(val song: Song, val number: Long, val rowStamp: Long?)

    /**
     * Queued tracks whose service start is still unanswered, to how many
     * enqueue calls are waiting on that answer. Guarded by [lock].
     *
     * A track here is in [pending] only provisionally: if every caller's
     * start fails it is taken back off the queue. So a second caller does not
     * count it as already queued — it joins the wait and starts the service
     * too, and only a start that succeeds makes it real for either of them.
     */
    private val starting = HashMap<String, StartAttempt>()

    /**
     * One track's unanswered service start: which attempt it is, and how many
     * enqueue calls wait on it. A [cancel] ends the attempt, so a start that
     * answers afterwards (or a retry that queued the track again) can never be
     * settled against the wrong one.
     */
    private class StartAttempt(val generation: Long, var waiters: Int)

    /** The attempt a successful start last confirmed for each queued id, so its joined waiters see it. Under [lock]. */
    private val confirmed = HashMap<String, Long>()
    private var startGeneration = 0L

    /**
     * Ids a worker took off the queue while their start was still unanswered,
     * to that attempt. A file already on disk can be prepared and finished
     * before the start returns, leaving the id in neither [pending] nor
     * [running]; it was admitted all the same. Under [lock].
     */
    private val takenWhileStarting = HashMap<String, Long>()

    /**
     * Each id's latest admission: the attempt that put it on the queue afresh
     * ([waitOnStart] with `fresh`), and whether any other call has asked for
     * it since. [withdraw] takes a track back only while its admission is
     * still the withdrawing call's own and no one else has joined it, so a
     * listener's newer ask for the same track — after a [cancel], or joined
     * onto the queued one — is never undone by a sync pass's rollback.
     *
     * Replaced by the next fresh admission and dropped by [cancel], with the
     * same lifetime as [confirmed]; one small entry per id. Under [lock].
     */
    private val admissions = HashMap<String, Admission>()

    /**
     * [rowStamp] is the row stamp ([rowStamps]) this admission published
     * under: once another ask has published a row for the track (a refusal
     * after this one's download finished, say), the row is no longer this
     * admission's to take back.
     */
    private class Admission(val token: Long, val rowStamp: Long) {
        var adopted = false
    }

    /** Another call asked for [id] while it was queued, running or starting. Under [lock]. */
    private fun adopt(id: String) {
        admissions[id]?.adopted = true
    }

    /** Whether [id] counts as admitted under [generation]. Under [lock]. */
    private fun admittedUnder(id: String, generation: Long): Boolean =
        id in pending || id in running || takenWhileStarting[id] == generation

    /** Joins [id]'s unanswered start, or begins one; returns the attempt waited on. Under [lock]. */
    private fun waitOnStart(id: String, fresh: Boolean): Long {
        val attempt = starting[id]
        if (!fresh && attempt != null) {
            attempt.waiters++
            adopt(id)
            return attempt.generation
        }
        val created = StartAttempt(++startGeneration, 1)
        starting[id] = created
        takenWhileStarting.remove(id)
        stampRow(id)
        admissions[id] = Admission(created.generation, rowStampCounter)
        return created.generation
    }

    /**
     * Settle the service start [ids] were waiting on, under [lock].
     *
     * A start that worked confirms them all. A failed one takes back each id
     * no other caller is still waiting on and no successful start has already
     * confirmed. Returns the ids that are now really queued or running, and
     * the ids this failure took off the queue.
     */
    private fun settleStart(attempts: Map<String, Long>, started: Boolean): Pair<Set<String>, List<String>> =
        synchronized(lock) {
            val dropped = ArrayList<String>()
            val kept = HashSet<String>()
            for ((id, generation) in attempts) {
                // Cancelled, or replaced by a newer attempt: not this answer's to
                // settle, and not this caller's to report as admitted either; a
                // replacement that started is its own caller's.
                val attempt = starting[id]?.takeIf { it.generation == generation }
                if (attempt == null) {
                    // Already confirmed by another waiter's successful answer to this
                    // same attempt: admitted, whatever this call's own start did,
                    // as long as [confirmed] still records this attempt for the id.
                    if (confirmed[id] == generation && admittedUnder(id, generation)) kept += id
                    continue
                }
                if (started) {
                    starting.remove(id)
                    confirmed[id] = generation
                    if (admittedUnder(id, generation)) kept += id
                } else if (attempt.waiters > 1) {
                    attempt.waiters--
                    // A worker already took it off the queue: it is downloading,
                    // whatever the other waiters' starts answer.
                    if (id !in pending && admittedUnder(id, generation)) kept += id
                } else {
                    starting.remove(id)
                    when {
                        pending.remove(id) != null -> dropped += id
                        // Claimed by a worker already running before this start
                        // failed: it is downloading, so it was admitted.
                        admittedUnder(id, generation) -> kept += id
                    }
                }
            }
            // The failures are published here, under the lock, while their
            // rows are still these asks': a re-ask after the drop publishes
            // after, and this can't overwrite it. One copy of the map and one
            // manager update for the whole batch: per track, a failed start
            // for a large batch copied the map once per track, all under the lock.
            if (dropped.isNotEmpty()) {
                val failure = DownloadState.Failed(START_REFUSAL)
                _active.update { current -> current + dropped.associateWith { failure } }
                DownloadSession.failedAll(dropped, START_REFUSAL)
            }
            kept to dropped
        }

    /**
     * Completed once the index has been read off disk.
     *
     * The read happens on a background thread, so for a moment after [init]
     * the live flows are empty even though a library is on the device. Anything
     * that asks "what has been downloaded?" in that window is told "nothing" —
     * which is the one answer that must never be wrong. The downloaded-playlist
     * sync asked it and then went away for two hours; see
     * [com.music.bitchord.download.DownloadedPlaylistSync].
     */
    private val indexReady = CompletableDeferred<Unit>()

    /** Suspends until the download index has been read off disk. */
    suspend fun awaitIndexReady() {
        indexReady.await()
    }

    fun init(context: Context) {
        appContext = context.applicationContext
        prefs = context.getSharedPreferences(PREFS_FILE, Context.MODE_PRIVATE)
        val legacy = context.getSharedPreferences(LEGACY_PREFS_FILE, Context.MODE_PRIVATE)
        // The marks are read here rather than with the rest of the index: they
        // are small, and they have to be known before the first track is
        // played — the played-song download asks about them the moment a
        // track starts.
        _deletedByHand.value = readDeletedByHand()
        // Moved out of the shared settings file. It was three JSON blobs, the
        // largest of which reached ~700 KB for a 1,600-track library, living in
        // the same XML as every setting the app has — so each completed download
        // rewrote the entire settings file atomically, temp file and fsync and
        // all, carrying the whole library with it, four times over on a batch.
        migrateLegacy(legacy)
        // These blobs reach hundreds of kilobytes for a large library, and
        // parsing them ran before the first frame. Loaded off the main thread
        // and merged *under* the live flows, so an edit that somehow lands
        // first wins instead of being overwritten by this snapshot.
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            val saved = decode(KEY_SAVED, serializer) { prefs.getString(it, null) }
            val metadata = decode(KEY_SAVED_METADATA, metadataSerializer) { prefs.getString(it, null) }
            val collections = decode(KEY_SAVED_COLLECTIONS, collectionSerializer) { prefs.getString(it, null) }
            // Metadata first, for the reason given in [record].
            _savedMetadata.updateAndGet { metadata + it }
            _saved.updateAndGet { saved + it }
            _collections.updateAndGet { collections + it }
            // Opened last, and opened whatever happened above: a decode failure
            // is logged and treated as an empty library, and the waiter still
            // has to be let go — it is waiting on an answer, not on a
            // successful read.
            indexReady.complete(Unit)
        }
    }

    /**
     * Carry the index across from the shared settings file, once.
     *
     * Copy-then-clear, and the clear only happens after the copy has been
     * committed — a half-finished migration that emptied the record would look
     * exactly like a library the user never downloaded, and there is no backup
     * of this index anywhere. Leaving the old keys in place instead of erasing
     * them is deliberately not done: they would keep costing a rewrite of the
     * settings file on every single setting change.
     */
    private fun migrateLegacy(legacy: SharedPreferences) {
        if (prefs.getString(KEY_INDEX_VERSION, null) != null) return
        val moves: List<Pair<String, (String) -> Map<String, *>>> = listOf(
            KEY_SAVED to { raw: String -> json.decodeFromString(serializer, raw) },
            KEY_SAVED_METADATA to { raw: String -> json.decodeFromString(metadataSerializer, raw) },
            KEY_SAVED_COLLECTIONS to { raw: String -> json.decodeFromString(collectionSerializer, raw) },
        )
        val editor = prefs.edit()
        var moved = 0
        for ((key, decodeFn) in moves) {
            val raw = legacy.getString(key, null) ?: continue
            editor.putString(key, raw)
            moved++
            // A blob that will not parse is left where it is rather than
            // carried over as "{}": an unreadable record is worth keeping for a
            // future hand, and is reported below.
            runCatching { decodeFn(raw) }.onFailure {
                Log.w(TAG, "legacy $key unreadable, left in place: ${it.message}")
            }
        }
        if (moved == 0) {
            editor.putString(KEY_INDEX_VERSION, INDEX_VERSION.toString())
            editor.commit()
            return
        }
        if (!editor.commit()) {
            Log.w(TAG, "download index migration did not commit; keeping the legacy keys")
            return
        }
        val clear = legacy.edit()
        moves.forEach { (key, _) -> clear.remove(key) }
        clear.commit()
        editor.putString(KEY_INDEX_VERSION, INDEX_VERSION.toString()).commit()
        Log.i(TAG, "moved $moved download index blobs into $PREFS_FILE")
    }

    /**
     * Parse one blob, or report the failure and answer empty.
     *
     * The silent `.getOrDefault(emptyMap())` this replaced turned a corrupt or
     * schema-broken record into a library that had mysteriously never been
     * downloaded — the app then streamed every one of those tracks and offered
     * to download them all again. A decode failure is now logged at warning
     * level with the key named, which is the difference between a bug report
     * that can be acted on and one that cannot.
     */
    private fun <T> decode(key: String, serializer: KSerializer<Map<String, T>>, read: (String) -> String?): Map<String, T> {
        val raw = read(key) ?: return emptyMap()
        return runCatching { json.decodeFromString(serializer, raw) }
            .getOrElse {
                Log.w(TAG, "download index '$key' unreadable (${it.message}); treating as empty")
                emptyMap()
            }
    }

    // ---- Asking -------------------------------------------------------------

    /**
     * Queue [song], and make sure something is draining the queue.
     *
     * A track already saved, queued or running is left alone rather than
     * doubled — the menu row shows which of those it is, but a second tap
     * before the sheet updates should still be a no-op.
     *
     * The Wi-Fi-only check is here rather than only at the tap because this is
     * the one door into the queue, and a setting that can be bypassed by a
     * caller that forgot about it is not a setting. Callers that can say
     * something better than a failed row — a single toast for a whole album, say
     * — check [AppSettings.downloadsAllowedNow] themselves first; this is what
     * catches the rest.
     *
     * @param from what release this track was asked for as part of, when it was
     *   one of many. Carried no further than [DownloadSession], which is the
     *   only thing that has to say *why* forty tracks are in the queue.
     * @param automatic whether this is the app asking rather than the listener.
     *   An automatic ask never clears a [deletedByHand] mark: the listener
     *   deleted the track, and the app noticing that the track is playing is
     *   not permission to put it back.
     */
    fun enqueue(context: Context, song: Song, from: String? = null, automatic: Boolean = false) {
        val id = song.videoId
        if (!automatic) clearDeletedByHand(id)
        // A copy straight out of the song cache spends no data, so the Wi-Fi
        // rule has nothing to say about it — see [fromCache].
        if (!AppSettings.downloadsAllowedNow && id !in fromCache) {
            // Distinct from the duplicate-tap no-op below: nothing is in flight
            // here to leave alone, and a refusal nobody is told about reads as a
            // dead button. A download already queued, starting or running
            // started on a connection that allowed it and is none of this
            // check's business, but this ask still joins it, as [enqueueBatch]
            // has it, so a sync pass's rollback can't take it back.
            // The refusal's row is published under the lock with its stamp, as
            // every row write is: see [publishIfClaimed].
            synchronized(lock) {
                if (id in pending || id in running || id in starting) {
                    adopt(id)
                } else {
                    stampRow(id)
                    DownloadSession.queued(song, from)
                    _active.update { it + (id to DownloadState.Failed(WIFI_ONLY_REFUSAL)) }
                    DownloadSession.failed(id, WIFI_ONLY_REFUSAL)
                }
            }
            return
        }
        var attempt = 0L
        val joined = synchronized(lock) {
            when {
                // Another call's start is still unanswered: wait on it too,
                // and start the service from here as well. See [starting].
                id in starting -> {
                    attempt = waitOnStart(id, fresh = false)
                    true
                }
                id in pending || id in running -> {
                    adopt(id)
                    return
                }
                else -> {
                    pending[id] = song
                    attempt = waitOnStart(id, fresh = true)
                    // Published with the admission, under the lock: a cancel
                    // or rollback landing next can't be undone by a late write.
                    _active.update { it + (id to DownloadState.Queued) }
                    DownloadSession.queued(song, from)
                    false
                }
            }
        }

        val app = context.applicationContext
        val started = runCatching {
            ContextCompat.startForegroundService(app, Intent(app, DownloadService::class.java))
        }.onFailure {
            // Refused only when the app has no window and no exemption, which
            // means the queue has nothing to drain it and would sit there
            // looking accepted forever.
            Log.w(TAG, "could not start the download service: ${it.message}")
        }.isSuccess
        settleStart(mapOf(id to attempt), started)
    }

    /**
     * A batch of tracks, queued in one go.
     *
     * The loop this replaces did three expensive things per track: it started
     * the foreground service again for every one of them, it copied the whole
     * progress map and the whole session list once per track, and it did all
     * of that on the thread that asked — the thread drawing the screen.
     * Three hundred tracks is three hundred binder calls and thirty thousand
     * map entries copied on the main thread, which is what the system's
     * "app has stopped responding" dialog was about.
     *
     * The service is started once, the maps are copied once, and the work
     * happens where it should: off the screen.
     *
     * @param automatic whether this is the app asking rather than the listener.
     *   See [enqueue]: an automatic ask never clears a [deletedByHand] mark.
     * @return the ids that are queued or already downloading after the call.
     *   A song refused by Wi-Fi only, or dropped because the service could not
     *   start, is left out, so a caller keeping a record can try it again.
     */
    fun enqueueAll(context: Context, songs: List<Song>, from: String? = null, automatic: Boolean = false): Set<String> =
        enqueueBatch(context, songs, from, automatic).admitted

    /**
     * What one [enqueueBatch] call did: [admitted] is [enqueueAll]'s answer,
     * and [queuedHere] the part of it this call put on the queue itself — not
     * a track already queued or running, nor one another call was starting.
     */
    internal class Enqueued(
        val admitted: Set<String>,
        private val accepted: List<Song>,
        private val kept: Set<String>,
        /** The attempt each asked id was admitted or waited on under: its [Admission.token]. */
        internal val tokens: Map<String, Long>,
    ) {
        /** Worked out only when asked for: almost every caller never does. */
        val queuedHere: List<String> get() = accepted.mapNotNull { song -> song.videoId.takeIf { it in kept } }
    }

    /** [enqueueAll], also saying which tracks this call queued; see [withdraw]. */
    internal fun enqueueBatch(context: Context, songs: List<Song>, from: String? = null, automatic: Boolean = false): Enqueued {
        if (songs.isEmpty()) return Enqueued(emptySet(), emptyList(), emptySet(), emptyMap())
        val app = context.applicationContext
        val accepted = mutableListOf<Song>()
        val refused = mutableListOf<Song>()
        val already = mutableSetOf<String>()
        // Queued by another call whose service start is still unanswered.
        val joined = mutableListOf<String>()
        val attempts = HashMap<String, Long>()
        if (!automatic) clearDeletedByHand(songs.map { it.videoId })
        synchronized(lock) {
            // One ask per track: a list that names a track twice would
            // otherwise admit the first copy and count the second as already
            // queued — by this very call.
            for (song in songs.distinctBy { it.videoId }) {
                val id = song.videoId
                if (id in starting) {
                    // Not admitted yet, only provisionally queued: see [starting].
                    attempts[id] = waitOnStart(id, fresh = false)
                    joined += id
                    continue
                }
                if (id in pending || id in running) {
                    adopt(id)
                    already += id
                    continue
                }
                // Read here, under the queue's lock, rather than trusted from
                // the caller's earlier read: a track the listener deleted
                // while a sync pass was browsing must not come back.
                if (automatic && id in _deletedByHand.value) continue
                if (!AppSettings.downloadsAllowedNow && id !in fromCache) {
                    stampRow(id)
                    refused += song
                    continue
                }
                pending[id] = song
                attempts[id] = waitOnStart(id, fresh = true)
                accepted += song
            }
            // Published inside the lock with the admissions, as every row write
            // is: a cancel or rollback right after can't be undone by these.
            if (accepted.isNotEmpty()) {
                // One copy of the map for the whole batch, not one per track: the
                // per-track `next + entry` copied the whole map each time, which is
                // quadratic in the size of the batch.
                _active.update { current -> current + accepted.map { it.videoId to DownloadState.Queued } }
                DownloadSession.queuedAll(accepted, from)
            }
            if (refused.isNotEmpty()) {
                // Each refused track is still owed a row saying why, but in one
                // copy of the map and two of the list for the whole batch: queuing
                // and failing them one at a time scanned and copied both per track,
                // which is quadratic in the size of the batch — and had the batch go
                // quiet once per track rather than once, after its last.
                val failures = LinkedHashMap<String, DownloadState>(refused.size * 2)
                for (song in refused) failures[song.videoId] = DownloadState.Failed(WIFI_ONLY_REFUSAL)
                DownloadSession.queuedAll(refused, from)
                _active.update { it + failures }
                DownloadSession.failedAll(failures.keys, WIFI_ONLY_REFUSAL)
            }
        }
        if (accepted.isEmpty() && joined.isEmpty()) return Enqueued(already, emptyList(), emptySet(), emptyMap())
        val started = runCatching {
            ContextCompat.startForegroundService(app, Intent(app, DownloadService::class.java))
        }.onFailure {
            Log.w(TAG, "could not start the download service: ${it.message}")
        }.isSuccess
        // Only what a successful start confirmed counts as admitted: a track
        // a failed start took back off the queue is left for the caller to
        // try again, whichever call first queued it.
        val (kept, _) = settleStart(attempts, started)
        return Enqueued(already + kept, accepted, kept, attempts)
    }

    /**
     * Tracks asked for from the Cached songs folder, which are saved from the
     * cache's own complete copy when it holds one — see [AudioCache.completeCopyOf].
     *
     * Kept apart from every other download on purpose. Anywhere else the
     * listener is asking for the Download quality setting, which can be a
     * lossless file a source holds; from the folder they are asking for the
     * song they already have, and taking that copy is instant and works
     * offline. Any download still falls back to the cache when the network
     * route fails — see [prepare].
     *
     * Membership is all the enqueue path asks, so the Wi-Fi rule is waived
     * with a set lookup on the caller's thread. Whether the cache can really
     * serve the track — an index scan and a read of the file's first bytes —
     * is settled in [prepare], on IO, which refuses the network route there
     * when Wi-Fi only still applies.
     */
    private val fromCache = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    /** Marks [videoIds] as wanted from the song cache; see [fromCache]. Call before [enqueue]. */
    fun preferCachedCopy(videoIds: Collection<String>) {
        fromCache += videoIds
    }

    /** Undoes [preferCachedCopy] alone, leaving the queue as it is: for tests of the Wi-Fi rule. */
    @androidx.annotation.VisibleForTesting
    internal fun forgetCachedCopyPreference(videoIds: Collection<String>) {
        fromCache.removeAll(videoIds.toSet())
    }

    /** Whether [videoId] was asked for from the song cache; a set lookup, safe on the main thread. */
    fun wantsCachedCopy(videoId: String): Boolean = videoId in fromCache

    /**
     * Drop [videoId] from the queue, or stop it if it is one of the ones
     * running.
     *
     * Dropping it from [running] is what makes this safe in the gap between a
     * track being dequeued and its job existing: a cancel landing in that
     * window finds no job to stop, but [onRunning] then finds the id it was
     * told to run is no longer wanted, and stops it on arrival.
     */
    fun cancel(videoId: String) {
        fromCache.remove(videoId)
        // Ends its unanswered start too: a retry queues afresh, and the old
        // start's answer settles nothing.
        // The row and the manager entry go under the lock, with the drop: a
        // re-ask admits only after this, so its new Queued row is published
        // after, never erased by this cancel. A download the user called off
        // is not something they need reminding to check on, so it leaves the
        // manager rather than sitting in it as a permanent "cancelled" row.
        val job = synchronized(lock) {
            dropUnderLock(videoId).also { unpublish(setOf(videoId)) }
        }
        job?.cancel()
    }

    /**
     * Take back the tracks an [enqueueBatch] call itself queued ([Enqueued.queuedHere])
     * — for a sync pass that finds, after enqueuing, that an opt-out landed
     * while it did. Unlike [cancel] it undoes this ask and nothing else: it
     * leaves [fromCache] alone, and takes a track back only while its
     * [admissions] entry is still the one [enqueued] made and no other call
     * has joined it. A listener who cancelled and asked again, or asked while
     * the pass's track was queued or starting, keeps their download. One copy
     * of the progress map and of the session list, however many there are.
     */
    internal fun withdraw(enqueued: Enqueued) {
        val ours = enqueued.queuedHere
        if (ours.isEmpty()) return
        val gone = HashSet<String>(ours.size * 2)
        val jobs = synchronized(lock) {
            val jobs = ours.mapNotNull { id ->
                val admission = admissions[id]
                // The row is the pass's only while its stamp is current: see [rowStamps].
                if (admission == null || admission.adopted || admission.token != enqueued.tokens[id] ||
                    rowStamps[id] != admission.rowStamp
                ) {
                    return@mapNotNull null
                }
                gone += id
                dropUnderLock(id)
            }
            // The rows go under the same lock: a fresh ask for one of these
            // admits it only after this, and its Queued row and session entry
            // are published after its admission, so this can't erase them.
            unpublish(gone)
            jobs
        }
        jobs.forEach { it.cancel() }
    }

    /**
     * [cancel] for each of [videoIds], whoever asked for them, in one go: one
     * copy of the progress map and of the session list.
     */
    internal fun cancelAll(videoIds: Collection<String>) {
        if (videoIds.isEmpty()) return
        val gone = videoIds.toHashSet()
        fromCache.removeAll(gone)
        val jobs = synchronized(lock) {
            gone.mapNotNull { dropUnderLock(it) }.also { unpublish(gone) }
        }
        jobs.forEach { it.cancel() }
    }

    /** Takes [id] off the queue and out of every start's books; its job, if one is running. Under [lock]. */
    private fun dropUnderLock(id: String): Job? {
        pending.remove(id)
        starting.remove(id)
        confirmed.remove(id)
        takenWhileStarting.remove(id)
        admissions.remove(id)
        claims.remove(id)
        rowStamps.remove(id)
        return if (id in running) running.remove(id) else null
    }

    /**
     * Drops [gone]'s progress rows and session entries. Under [lock], with the
     * drop that took them off the queue: see [withdraw]. Both are lock-free
     * state updates, one copy each, and call nothing that takes [lock].
     */
    private fun unpublish(gone: Set<String>) {
        if (gone.isEmpty()) return
        _active.update { it - gone }
        DownloadSession.forgetAll(gone)
    }

    // ---- The record ---------------------------------------------------------

    /**
     * The file saved for [videoId], or null — pruning the record if the file
     * has been deleted from under it.
     *
     * Touches the filesystem, so call it off the main thread.
     */
    suspend fun savedUri(context: Context, videoId: String): Uri? =
        resolveLocal(context, videoId)

    /**
     * The single answer to "is this track on the device, and where".
     *
     * There used to be five: a `file://`-only stat in [verifiedSavedUri], the
     * verifying [savedUri], bare record membership read straight out of
     * [saved], the unverified [snapshotSongs], and
     * [PlaybackService.isLocalPlayback]'s own guess. They disagreed — most
     * visibly for `content://` downloads, which the stat path could never
     * check — so the song sheet would say "saved" about a file the player had
     * already failed to open. Everything that needs the answer now comes here,
     * so the UI, the queue builder and the player's own recovery cannot
     * contradict each other.
     *
     * Verifies, and prunes a record it has just disproved, so a claim that has
     * been shown false is not kept around to be shown false again.
     */
    suspend fun resolveLocal(context: Context, videoId: String): Uri? = withContext(Dispatchers.IO) {
        val recorded = _saved.value[videoId] ?: return@withContext null
        val uri = recorded.toUri()
        // Remembered per uri, so asking for a track twice in a queue build
        // costs one check rather than two.
        if (existsRemembered(context, recorded, uri)) return@withContext uri
        Log.d(TAG, "$videoId was downloaded but the file is gone; forgetting it")
        forget(videoId)
        null
    }

    /**
     * [DownloadStore.exists], answered through the memo.
     *
     * Every verification pass this file runs — the whole-library scan and the
     * per-collection one — already opens each recorded file once. Routing those
     * answers through [existsMemo] hands them to playback for free, which is
     * what makes [verifiedSavedUri] affordable on a `content://` library: the
     * binder round trip has already been paid by whoever opened the Downloads
     * page, instead of once per row of every queue built afterwards.
     */
    private fun existsRemembered(context: Context, uriString: String, uri: Uri): Boolean {
        existsMemo[uriString]?.let { return it }
        val answer = DownloadStore.exists(context, uri)
        if (existsMemo.size >= EXISTS_MEMO_LIMIT) existsMemo.clear()
        existsMemo[uriString] = answer
        return answer
    }

    /**
     * Whether [uriString] resolves to a file right now, or null when this
     * answer cannot be had (unparseable, or a `content://` record asked before
     * [init] captured the app context).
     *
     * `file://` is answered by a `stat`, which is safe at the rate
     * [Song.toMediaItem] asks — once per item, for a whole queue. Anything else
     * needs the content resolver, so it goes through [existsMemo] and costs one
     * binder round trip per uri rather than per question.
     */
    private fun existsFor(uriString: String): Boolean? {
        if (uriString.startsWith("file://")) {
            val path = runCatching { uriString.toUri().path }.getOrNull() ?: return null
            return File(path).exists()
        }
        if (!::appContext.isInitialized) return null
        return existsRemembered(appContext, uriString, uriString.toUri())
    }

    /**
     * True only when [uriString] is known to be gone.
     *
     * "I could not tell" is false, never true: the caller drops a uri on a
     * true here, so an unanswerable question must not cost the user their
     * file. Stale records that do answer true are pruned by
     * [verifiedSavedUri], and the player's recovery catches whatever slips past.
     */
    fun isMissingLocalFile(uriString: String): Boolean = existsFor(uriString) == false

    /**
     * As [savedUri], but synchronous and without a [Context] parameter — for
     * [Song.toMediaItem], which builds a [MediaItem] on whatever thread that
     * happens to run on and has neither a suspend context nor a [Context] in
     * hand to reach [DownloadStore.exists] with.
     *
     * Without this, a record surviving the file it names — deleted by a file
     * manager, or a folder wiped out from under the app — sent the player a
     * `file://` uri to a path that is simply not there. Nothing downstream
     * checks that either: [AudioCache.playbackFactory] hands `file://` and
     * `content://` uris straight to [androidx.media3.datasource.FileDataSource],
     * which fails with `ERROR_CODE_IO_FILE_NOT_FOUND` — retried a handful of
     * times and then given up on, so the track just refuses to play, with
     * nothing to say why.
     *
     * Prunes the record on the way past, the same as [savedUri]: a claim that
     * has just been shown to be false is not worth keeping to be shown false
     * again on the next play.
     */
    fun verifiedSavedUri(videoId: String): String? {
        val recorded = _saved.value[videoId] ?: return null
        if (!isMissingLocalFile(recorded)) return recorded
        Log.d(TAG, "$videoId was downloaded but the file is gone; forgetting it")
        forget(videoId)
        return null
    }

    /**
     * The quality badge recorded when [videoId] was saved ("FLAC",
     * "AAC · 320 kbps", …), or null when unknown. Synchronous for
     * [Song.toMediaItem][com.music.bitchord.playback.toMediaItem], which
     * decides file-vs-stream on the calling thread.
     */
    fun savedFormat(videoId: String): String? = _savedMetadata.value[videoId]?.downloadFormat

    /** Delete the file saved for [videoId] and forget it. */
    suspend fun delete(context: Context, videoId: String): Boolean = withContext(Dispatchers.IO) {
        val uri = _saved.value[videoId]?.toUri() ?: return@withContext false
        val deleted = DownloadStore.delete(context, uri)
        // The mark is written even when the file was already gone: the
        // listener asked for this track not to be here, and that is worth
        // remembering whether or not there was anything left to remove.
        markDeletedByHand(videoId)
        forget(videoId)
        deleted
    }

    private fun forget(videoId: String) {
        record(saved = { it - videoId }, meta = { it - videoId })
        // The generation just moved, so a stale cache cannot survive this —
        // patch the rows and re-stamp rather than pay a rescan for one id.
        // Called for aliases too, so only the named id leaves; the scan that
        // found a file missing rebuilds the rest on its own pass.
        val cached = allSongsCache.get() ?: return
        allSongsCache.set(
            listingGeneration.get() to cached.second.filterNot { it.videoId == videoId },
        )
    }

    /**
     * Drop the record for [videoId] because a read of the file it names has
     * just failed.
     *
     * The public counterpart to [forget], for [PlaybackService.recoverFrom] —
     * the one caller that does not need to check anything first, because the
     * player has already done better than a check: it opened the file and got
     * `ENOENT`. That covers the `content://` records [isMissingLocalFile]
     * deliberately declines to answer for, which is the whole reason this is
     * reachable from outside.
     *
     * Named for what it asserts rather than what it does, so a caller that has
     * *not* established the file is missing has no business calling it.
     */
    fun forgetMissing(videoId: String) {
        if (videoId !in _saved.value) return
        Log.d(TAG, "$videoId could not be opened; forgetting the download")
        forget(videoId)
    }

    // ---- Releases -----------------------------------------------------------

    /**
     * Remember that [songs] were asked for as one release rather than one at a
     * time.
     *
     * The reason this exists at all: a batch download used to be indistinguishable
     * from forty separate ones the moment it finished. What reached the Downloads
     * page was forty rows, and the only thing that could group them back up was
     * whatever album tag each row happened to carry — which an album page's rows
     * don't carry at all (the release is billed once, in the header) and a
     * playlist's rows *never* can, because a playlist is not an album and its
     * tracks are off forty different ones. So the thing the user tapped was the
     * one thing not written down anywhere.
     *
     * Recorded at the tap rather than on completion, and keyed by the id that
     * was tapped, so re-downloading the same release updates one entry instead
     * of accumulating near-duplicates. The order is the running order the page
     * had, which is what makes the entry read back as the release rather than as
     * a bag of tracks.
     *
     * Nothing here asserts the files exist. That is deliberate and matches
     * [saved]: this is a record of what was *asked* for, and which of those
     * tracks is actually on disk is answered where it is read — see
     * [collectionsAmong].
     */
    fun rememberCollection(
        target: DownloadTarget,
        songs: List<Song>,
        keepSwitch: Boolean = false,
        switchOn: () -> Boolean = { true },
        askedByListener: Boolean = true,
    ) {
        if (songs.isEmpty()) return
        val ids = songs.map { it.videoId }.distinct()
        // Liked Music downloaded with the page's own button: the listener
        // asked for it kept, which the sync reads from the setting. Only a
        // listener's ask writes it: the sync's own fill never does, or an
        // Off made while it ran could be turned back On.
        if (askedByListener && !keepSwitch && switchOn() && samePlaylist(target.id, YtMusicRepository.LIKED_MUSIC) &&
            !AppSettings.downloadLikedSongs.value
        ) {
            AppSettings.setDownloadLikedSongs(true)
        }
        recordCollections { current ->
            val existing = current[target.id]
            // The sync only grows a record that is still there: one deleted
            // while its pass was reading stays deleted. The sync's first fill
            // passes keepSwitch = false, since it is the one creating it.
            if (keepSwitch && existing == null) return@recordCollections current
            val record = SavedCollection(
                id = target.id,
                title = target.title,
                subtitle = target.subtitle,
                // Once the remote cover has been cached, do not replace it with
                // the YouTube URL when the same collection is downloaded again.
                thumbnailUrl = existing?.thumbnailUrl?.takeIf(::isLocalArtwork)
                    ?: target.thumbnailUrl
                    ?: existing?.thumbnailUrl,
                playlist = target.playlist,
                // A release fetched in pages can be downloaded twice from two
                // different depths of the same page, so the two asks are merged
                // rather than the second replacing the first — but the new order
                // leads, since it is the one just seen on screen.
                videoIds = (ids + (existing?.videoIds ?: emptyList())).distinct(),
                // The sync passes [keepSwitch]: a switch turned off while its
                // pass was reading must not come back on with the record. A
                // record it creates reads [switchOn] here, under the record's
                // lock, so a setting turned off mid-pass is the one it gets.
                autoDownload = if (keepSwitch) existing?.autoDownload ?: true else switchOn(),
            )
            current + (target.id to record)
        }
    }

    /** Replace a collection's remote artwork URL with its durable local copy. */
    fun rememberCollectionArtwork(id: String, thumbnailUrl: String) {
        recordCollections { current ->
            val existing = current[id] ?: return@recordCollections current
            if (existing.thumbnailUrl == thumbnailUrl) current
            else current + (id to existing.copy(thumbnailUrl = thumbnailUrl))
        }
    }

    private fun isLocalArtwork(url: String): Boolean =
        url.startsWith("file:") || url.startsWith("content:")

    /** Drop a release from the record without touching the files under it. */
    fun forgetCollection(id: String) {
        if (id !in _collections.value) return
        recordCollections { it - id }
    }

    /**
     * Whether [id] is a release that was downloaded whole.
     *
     * The question the downloaded-playlist sync asks before it spends a walk
     * on a playlist: there is no promise to keep about a release that was
     * never downloaded, and fetching it would be a request for nothing.
     */
    fun isDownloadedCollection(id: String): Boolean = id in _collections.value

    /**
     * Delete every file downloaded for release [id] and drop the record of it.
     *
     * The counterpart to [forgetCollection]: that one is for a record whose
     * files are already gone, this one is what actually takes them off the
     * device — the "delete download" a whole album or playlist card offers,
     * where a single track only ever offers [delete].
     */
    suspend fun deleteCollection(context: Context, id: String): Boolean {
        if (id !in _collections.value) return false
        // Deleting the liked songs while they are kept downloaded would have
        // the next pass fetch every one of them again. Taking them off the
        // device says the listener no longer wants that, so it ends here.
        if (samePlaylist(id, YtMusicRepository.LIKED_MUSIC)) AppSettings.setDownloadLikedSongs(false)
        // The switch goes off before any file does, under the lock a sync
        // pass admits and records under (see [withCollectionsHeld]): a pass
        // either finished first, and what it queued is in this snapshot, or it
        // runs after and finds the switch off.
        val record = synchronized(collectionLock) {
            val current = _collections.value[id] ?: return false
            setAutoDownloadNewSongs(id, false)
            current
        }
        // A track still downloading has no file to delete yet, and would
        // arrive after the release is gone.
        // Its job is waited out after the cancel: a worker already past its
        // last suspension point still commits, and would record a file the
        // deletes below had not found yet.
        val (inFlight, jobs) = synchronized(lock) {
            val ids = record.videoIds.filter { it in pending || it in running }
            ids to ids.mapNotNull { running[it] }
        }
        inFlight.forEach(::cancel)
        kotlinx.coroutines.withTimeoutOrNull(FINISHING_JOIN_MS) { jobs.forEach { it.join() } }
        var any = false
        record.videoIds.forEach { videoId -> if (delete(context, videoId)) any = true }
        forgetCollection(id)
        return any
    }

    /**
     * Whether [videoId]'s saved file exists right now, asked of the store
     * afresh rather than through the existence memo: for a caller about to
     * record the track as already here, a file deleted a moment ago must
     * read as gone.
     */
    internal suspend fun stillOnDisk(context: Context, videoId: String): Boolean = withContext(Dispatchers.IO) {
        val uriString = _saved.value[videoId] ?: _savedMetadata.value[videoId]?.uri ?: return@withContext false
        DownloadStore.exists(context, uriString.toUri())
    }

    /** How long [deleteCollection] waits for a cancelled download to wind down. */
    private const val FINISHING_JOIN_MS = 5_000L

    /**
     * How one downloaded playlist is addressed as a page of its own.
     *
     * Under `local:` deliberately: that prefix is how the rest of the app asks
     * "is this already on the device?", and it is what keeps the download button
     * off such a page's header and out of its menu. What it must not be taken
     * for is one of the two device *folders* — `local:downloads` and `local:all`
     * open the tabbed Songs / Artists / Albums view, and this opens a plain
     * track listing — so it gets a segment of its own rather than an id in the
     * same namespace.
     *
     * Built for playlists, which is why the word is in the prefix: a playlist's
     * tracks are off forty different releases and no tag on any of them names
     * it, so it is the one that needs a page. A downloaded album opens through
     * it as well, from its card on the Library's On Device shelf — the record
     * is the same either way — though the Albums tab still groups one up on
     * its own.
     */
    const val PLAYLIST_PREFIX = "local:playlist:"

    /** The page id for the release recorded under [id]. */
    fun pageIdFor(id: String): String = PLAYLIST_PREFIX + id

    /**
     * The release [pageIdFor] built [browseId] from, or null if it didn't.
     *
     * A page under the prefix that is not a download record — one of the
     * listener's own local playlists or folders, which live in the same
     * namespace — has no record behind it, and is not one.
     */
    fun recordIdOf(browseId: String): String? =
        browseId.removePrefix(PLAYLIST_PREFIX)
            .takeIf { it != browseId && it.isNotEmpty() && !it.startsWith("sp_local_") && !it.startsWith("sp_folder_") }

    /**
     * The playlists and albums downloaded whole, in name order, without their
     * tracks.
     *
     * What the Library page's On Device shelf draws a card from. Unlike
     * [collectionsAmong] there is no track list here to prune against — that
     * page never reads the folder — so this prunes against [onDisk] instead,
     * which drops a playlist once the last file recorded for it has been deleted
     * *through this app* and keeps the rest. That is the same claim [saved] makes
     * everywhere else, and opening the card is what settles it either way.
     *
     * It is also what keeps a playlist off the shelf between the tap that queues
     * it and the first track landing: [rememberCollection] writes the record at
     * the tap, and a playlist with nothing downloaded yet is not on the device.
     *
     * [onDisk] is a parameter for the same reason [collectionsAmong] takes its
     * songs: the rule is worth stating on a known folder rather than only on
     * whatever this process happens to have recorded.
     */
    fun savedReleases(onDisk: Map<String, String> = _saved.value): List<SavedCollection> {
        if (_collections.value.isEmpty()) return emptyList()
        return _collections.value.values
            // The record is written at the tap, before a byte has been fetched,
            // and it is never rewritten afterwards: it names every track the
            // collection had when it was asked for, and the ones that were
            // never downloaded are in it too. Left that way the card counts
            // tracks that are not there, and opening it lands on a playlist
            // with holes in it.
            //
            // So the record is brought up to what is on the disk now, and a
            // collection with nothing left on the disk is not a collection.
            .map { record -> record.copy(videoIds = record.videoIds.filter { it in onDisk }) }
            .filter { record -> record.videoIds.isNotEmpty() }
            .sortedBy { it.title.lowercase(Locale.ROOT) }
    }

    /**
     * The downloaded playlists whose switch is on: the ones the sync keeps
     * whole.
     *
     * Deliberately not [savedReleases]. That one prunes each record to the
     * files still on the disk, which is right for a shelf and wrong for a
     * promise: a playlist the listener cleared by hand would drop out of it
     * entirely, and the next song they add would never be noticed. Here the
     * record is read as written, and what is actually on the disk is a
     * separate question the sync asks about each track.
     *
     * Albums are left out on purpose: an album is a fixed release that never
     * gains a track, so there is nothing to keep up with.
     */
    fun syncableCollections(): List<SavedCollection> =
        _collections.value.values.filter { it.autoDownload && isMovingCollection(it) }

    /**
     * Whether a collection can gain tracks: a playlist, or Liked Music, which
     * is an auto-playlist under another id.
     *
     * An album cannot — it is a fixed release — so it has nothing to keep up
     * with and is left alone.
     */
    fun isMovingCollection(record: SavedCollection): Boolean =
        record.playlist || record.id == YtMusicRepository.LIKED_MUSIC

    /**
     * The record a page id names, whether it is the downloaded playlist's own
     * page (`local:playlist:<id>`) or the catalogue page it was downloaded
     * from.
     *
     * The two differ by the `VL` YouTube puts on a playlist's page id and the
     * record does not always carry, so the comparison ignores it — the same
     * rule [DownloadedPlaylistSync] uses to match a refresh request.
     */
    fun collectionFor(
        browseId: String,
        collections: Map<String, SavedCollection> = _collections.value,
    ): SavedCollection? {
        recordIdOf(browseId)?.let { id -> collections[id]?.let { return it } }
        val bare = browseId.removePrefix("VL")
        return collections.values.firstOrNull { it.id.removePrefix("VL") == bare }
    }

    /**
     * Turns the per-playlist switch on [id].
     *
     * Written down with the record: the sync runs in a later process than the
     * tap, and a switch that lived only in memory would be off again by then.
     * Switching it off leaves the files where they are; switching it on makes
     * the next pass fetch what was added while it was off.
     */
    fun setAutoDownloadNewSongs(id: String, enabled: Boolean) {
        recordCollections { current ->
            val record = current[id] ?: return@recordCollections current
            if (record.autoDownload == enabled) current
            else current + (id to record.copy(autoDownload = enabled))
        }
    }

    /**
     * The releases at least one of [songs] belongs to, each with its own tracks
     * picked out of that list.
     *
     * Given the page's own songs rather than reading the disk itself, because
     * the page has already done that work — every row in it is a file that was
     * there when it was taken — and a release is only worth drawing for the
     * tracks that survived. A release whose files have all been deleted from a
     * file manager therefore disappears from the page without anything having to
     * notice it went.
     *
     * The lookup goes through [saved] as well as by id because one file answers
     * to two of them: a music video is swapped for its catalogue track on the
     * way down (see [remember]) and the page keeps whichever of the pair it
     * listed first, which is not necessarily the id the release named.
     */
    fun collectionsAmong(songs: List<Song>): List<DownloadedCollection> {
        if (songs.isEmpty() || _collections.value.isEmpty()) return emptyList()
        val byId = songs.associateBy { it.videoId }
        val byUri = songs.mapNotNull { song -> song.localUri?.let { it to song } }.toMap()
        val uris = _saved.value
        return _collections.value.values
            .mapNotNull { record ->
                val tracks = record.videoIds
                    .mapNotNull { id -> byId[id] ?: uris[id]?.let(byUri::get) }
                    .distinctBy { it.localUri ?: it.videoId }
                if (tracks.isEmpty()) {
                    null
                } else {
                    DownloadedCollection(
                        id = record.id,
                        title = record.title,
                        subtitle = record.subtitle,
                        thumbnailUrl = record.thumbnailUrl ?: tracks.firstNotNullOfOrNull { it.thumbnailUrl },
                        playlist = record.playlist,
                        songs = tracks,
                    )
                }
            }
            .sortedBy { it.title.lowercase(Locale.ROOT) }
    }

    private fun recordCollections(update: (Map<String, SavedCollection>) -> Map<String, SavedCollection>) {
        synchronized(collectionLock) {
            val before = _collections.value
            val map = update(before)
            // A declined update writes nothing, here or to disk.
            if (map === before) return
            _collections.value = map
            dropChangedCollectionListings(before, map)
            if (::prefs.isInitialized) {
                synchronized(recordLock) {
                    persistLocked(
                        mapOf(KEY_SAVED_COLLECTIONS to json.encodeToString(collectionSerializer, map)),
                    )
                }
            }
        }
    }

    private val collectionLock = Any()

    /** Whether a collection's tracks or their order differ; by reference first, as most records are untouched. */
    internal fun collectionListingChanged(old: List<String>?, new: List<String>?): Boolean = old !== new && old != new

    /**
     * Forget the cached song list of each collection whose tracks or order
     * changed. That cache is keyed by [listingGeneration], which moves only
     * with the files: a record that gained a track already on disk would go
     * on reading back the old list. Compares lists by reference first, so an
     * update that touched one record costs one comparison per other record.
     */
    private fun dropChangedCollectionListings(before: Map<String, SavedCollection>, after: Map<String, SavedCollection>) {
        if (collectionSongsCache.isEmpty()) return
        for (id in collectionSongsCache.keys) {
            val old = before[id]?.videoIds
            val new = after[id]?.videoIds
            if (collectionListingChanged(old, new)) collectionSongsCache.remove(id)
        }
    }

    /**
     * Runs [block] with the collection records held still: no switch change,
     * deletion or other record write lands while it runs.
     *
     * For the sync pass, whose last check that a release is still wanted, its
     * enqueue and its record write must be one step — see [deleteCollection]
     * and [DownloadedPlaylistSync.setKeepLiked]. [block] must not suspend.
     */
    internal fun <T> withCollectionsHeld(block: () -> T): T = synchronized(collectionLock, block)

    /**
     * Record one file under every id it could be asked about.
     *
     * [asked] is the row the user tapped and [fetched] is what was actually
     * downloaded, and for a music video those are two different tracks. Filing
     * it under both is what lets the same song, found later through search,
     * still know it is already on the device. A stale id costs nothing: the
     * verification in [savedUri] prunes whichever one stops resolving.
     */
    private fun remember(
        asked: Song,
        fetched: Song,
        uri: Uri,
        downloadFormat: String? = null,
        artworkUri: String? = null,
    ) {
        val ids = setOf(asked.videoId, fetched.videoId)
        // MediaStore supplies this for exported downloads, but app-private and
        // legacy file:// downloads never pass through that index. Keep the
        // creation time in our own record so "Date added" remains stable if a
        // file is subsequently retagged or otherwise modified. An adopted file
        // predating this field falls back to its last-modified time.
        val fileModifiedMillis = uri.takeIf { it.scheme == "file" }
            ?.path
            ?.let(::File)
            ?.lastModified()
            ?.takeIf { it > 0 }
        val existingAdded = ids.firstNotNullOfOrNull { _savedMetadata.value[it]?.dateAddedSeconds }
        val dateAddedSeconds = resolvedDownloadDates(existingAdded, fileModifiedMillis).first
            ?: System.currentTimeMillis() / 1_000
        // HLS packages cannot carry MP4 tags. Point the app's own metadata at
        // the cover saved beside their playlist so Downloads remains fully
        // offline even though another player cannot open that package.
        val savedArtwork = uri.takeIf { it.scheme == "file" && it.lastPathSegment == "playlist.m3u8" }
            ?.path?.let(::File)?.parentFile
            ?.listFiles()?.firstOrNull { it.nameWithoutExtension == "cover" }
            ?.let(Uri::fromFile)?.toString()
        // Either row may be the one that knew the release: a music video is
        // swapped for the catalogue track before this, and it is the catalogue
        // row that usually carries the album — but a search hit tapped directly
        // is both, and an album page's rows are neither.
        val album = fetched.albumName?.takeIf { it.isNotBlank() }
            ?: asked.albumName?.takeIf { it.isNotBlank() }
        val metaAsked = SavedSongMetadata(
            videoId = asked.videoId,
            title = asked.title,
            artist = asked.artist,
            thumbnailUrl = savedArtwork ?: artworkUri ?: asked.thumbnailUrl,
            durationText = asked.durationText,
            albumName = album,
            uri = uri.toString(),
            downloadFormat = downloadFormat,
            dateAddedSeconds = dateAddedSeconds,
        )
        val metaFetched = SavedSongMetadata(
            videoId = fetched.videoId,
            title = fetched.title,
            artist = fetched.artist,
            thumbnailUrl = savedArtwork ?: artworkUri ?: fetched.thumbnailUrl,
            durationText = fetched.durationText,
            albumName = album,
            uri = uri.toString(),
            downloadFormat = downloadFormat,
            dateAddedSeconds = dateAddedSeconds,
        )
        record(
            saved = { it + ids.associateWith { id -> uri.toString() } },
            meta = {
                it + mapOf(asked.videoId to metaAsked, fetched.videoId to metaFetched)
            },
        )
        patchCacheFor(asked.videoId, fetched.videoId)
    }

    /**
     * Folds freshly recorded ids into the memoized listing without a rescan.
     *
     * The file was just written by this device, so no existence check is
     * owed: the row is built from the record exactly as the verifier would
     * build it. New ids land at the end, matching date-added order.
     */
    private fun patchCacheFor(vararg videoIds: String) {
        val cached = allSongsCache.get() ?: return
        val metaMap = _savedMetadata.value
        val rows = videoIds.mapNotNull { id ->
            metaMap[id]?.let { meta ->
                Song(
                    videoId = meta.videoId,
                    title = meta.title,
                    artist = meta.artist,
                    thumbnailUrl = meta.thumbnailUrl,
                    durationText = meta.durationText,
                    albumName = meta.albumName,
                    localUri = meta.uri,
                    downloadFormat = meta.downloadFormat,
                    localDateAddedSeconds = meta.dateAddedSeconds,
                    localDateModifiedSeconds = null,
                )
            }
        }.associateBy { it.videoId }
        if (rows.isEmpty()) return
        allSongsCache.set(
            listingGeneration.get() to (cached.second.filterNot { it.videoId in rows } + rows.values),
        )
    }

    /**
     * Apply [saved] and [meta] to the two records and write the result down.
     *
     * Takes transforms rather than finished maps because several downloads
     * finish at once now, and "read the map, add my track, store it back" run
     * from two threads loses one of the two tracks — silently, and permanently,
     * since this is the only record that a file was written. Both flows are
     * updated compare-and-set, and the persist is serialised so the copy that
     * reaches disk is never older than one already written.
     *
     * The metadata is updated before [saved], every time. [saved] is the flow
     * the app watches, and what reacts to it (the Downloads page retaking
     * itself, Quick Picks offline) reads the rows off [savedMetadata]: set the
     * other way round, a collector that runs between the two writes sees the
     * new file without its row, and nothing tells it to look again, so the
     * last file of a batch could be missing from the page.
     */
    private fun record(
        saved: (Map<String, String>) -> Map<String, String>,
        meta: (Map<String, SavedSongMetadata>) -> Map<String, SavedSongMetadata>,
    ) {
        if (!::prefs.isInitialized) {
            // Nothing to write to yet: keep the in-memory update, which the
            // next init will not know about, but do not pretend it was saved.
            _savedMetadata.updateAndGet(meta)
            _saved.updateAndGet(saved)
            return
        }
        // The lock covers the read as well as the write. It used to start after
        // both snapshots were taken, which is precisely the window the comment
        // above this function claimed to close: two downloads finishing together
        // could each build a complete map, and whichever wrote last won — so the
        // other track's row reached neither the file nor the next launch, while
        // memory kept claiming it was downloaded. Four download workers made it
        // routine. That is the "sometimes it streams a song I downloaded"
        // report, and it survives every fix that only touches playback policy.
        synchronized(recordLock) {
            listingGeneration.incrementAndGet()
            invalidateExistence()
            // One entry per collection opened, never removed. Cheap to keep
            // until the generation moves, which is every mutation.
            collectionSongsCache.clear()
            val metaMap = _savedMetadata.updateAndGet(meta)
            val savedMap = _saved.updateAndGet(saved)
            persistLocked(
                buildMap {
                    put(KEY_SAVED, json.encodeToString(serializer, savedMap))
                    put(KEY_SAVED_METADATA, json.encodeToString(metadataSerializer, metaMap))
                },
            )
        }
    }

    /**
     * The single write path.
     *
     * Coalesced and *committed*, not applied. `apply()` hands the write to
     * `QueuedWork`, which a force-stop, a low-memory kill or a crash between
     * the call and the write discards — and this index is the only record that
     * a file was ever downloaded, so losing its tail means re-downloading a
     * library the user is told they have. Committing off the calling thread
     * costs a synchronous write but never lies about durability.
     *
     * Coalescing matters more than it looks: a batch download finishes dozens of
     * tracks in a row, and each one used to encode and write the entire library
     * on its own. Now the pending payload is replaced rather than queued, so a
     * burst costs one write of the final state.
     */
    private val indexWriter = CoalescingWriter { payload ->
        prefs.edit().apply {
            payload.forEach { (key, value) -> putString(key, value) }
        }.commit()
    }

    private fun persistLocked(payload: Map<String, String>) = indexWriter.submit(payload)

    private val recordLock = Any()

    /**
     * Mutation counter for everything below that reads the disk. Verifying
     * every recorded file means opening every one of them — a 1,600-track
     * folder costs ten seconds of file opens — so verified listings are
     * memoized per generation: reopening is instant, and any mutation
     * (save, delete, prune) transparently rebuilds on next read. Single-song
     * mutations additionally patch the cache in place (see [remember] and
     * [forget]) so one new like never costs a rescan.
     */
    private val listingGeneration = AtomicInteger(0)
    private val allSongsCache = AtomicReference<Pair<Int, List<Song>>?>(null)
    private val collectionSongsCache = CollectionListingCache()

    /** Chunk size for progressive verification; see [verifiedDownloadedSongs]. */
    private const val VERIFY_CHUNK_SIZE = 200

    /** Returns all downloaded songs whose files still exist on disk. */
    suspend fun getDownloadedSongs(context: Context): List<Song> = withContext(Dispatchers.IO) {
        // Captured before the work and stamped with *that*, not with whatever
        // the counter happens to say afterwards. Reading it after meant a
        // download finishing mid-scan was recorded as already included, and the
        // result was then served as fresh for the rest of the process — a
        // listing that silently never gains a track.
        val gen = listingGeneration.get()
        allSongsCache.get()?.takeIf { it.first == gen }?.let { return@withContext it.second }
        verifiedDownloadedSongs(context).also { allSongsCache.set(gen to it) }
    }

    /**
     * Rows straight from the record, no disk I/O.
     *
     * Instant on any size of library — including a cold start, where the
     * record is already on disk from the last session. A file deleted behind
     * the app's back can linger here until the background verification pass
     * corrects it; that pass runs on every cold open, so the window is one
     * screen, not one session.
     */
    fun snapshotSongs(): List<Song> {
        val metaMap = _savedMetadata.value
        val seenUris = mutableSetOf<String>()
        return metaMap.values.mapNotNull { meta ->
            if (!seenUris.add(meta.uri)) return@mapNotNull null
            Song(
                videoId = meta.videoId,
                title = meta.title,
                artist = meta.artist,
                thumbnailUrl = meta.thumbnailUrl,
                durationText = meta.durationText,
                albumName = meta.albumName,
                localUri = meta.uri,
                downloadFormat = meta.downloadFormat,
                localDateAddedSeconds = meta.dateAddedSeconds,
                localDateModifiedSeconds = null,
            )
        }
    }

    private suspend fun verifiedDownloadedSongs(
        context: Context,
        onChunk: ((List<Song>) -> Unit)? = null,
    ): List<Song> = withContext(Dispatchers.IO) {
        var sinceChunk = 0
        val metaMap = _savedMetadata.value
        val result = mutableListOf<Song>()
        val seenUris = mutableSetOf<String>()
        val migratedAddedByUri = mutableMapOf<String, Long>()
        val migratedFormatByUri = mutableMapOf<String, String>()

        for ((_, meta) in metaMap) {
            // A downloaded music video and the catalogue track it resolved to
            // are deliberately recorded as two ids for one file. Verify and
            // materialise that file once, not once per alias.
            if (!seenUris.add(meta.uri)) continue
            val uri = meta.uri.toUri()
            if (existsRemembered(context, meta.uri, uri)) {
                val fileModifiedMillis = uri.takeIf { it.scheme == "file" }
                    ?.path
                    ?.let(::File)
                    ?.lastModified()
                    ?.takeIf { it > 0 }
                val (dateAddedSeconds, dateModifiedSeconds) = resolvedDownloadDates(
                    persistedAddedSeconds = meta.dateAddedSeconds,
                    fileModifiedMillis = fileModifiedMillis,
                )
                if (meta.dateAddedSeconds == null && dateAddedSeconds != null) {
                    migratedAddedByUri[meta.uri] = dateAddedSeconds
                }
                val downloadFormat = meta.downloadFormat
                    ?: legacyYoutubeDownloadBadge(context, uri)?.also {
                        migratedFormatByUri[meta.uri] = it
                    }
                result.add(
                    Song(
                        videoId = meta.videoId,
                        title = meta.title,
                        artist = meta.artist,
                        thumbnailUrl = meta.thumbnailUrl,
                        durationText = meta.durationText,
                        albumName = meta.albumName,
                        localUri = meta.uri,
                        downloadFormat = downloadFormat,
                        localDateAddedSeconds = dateAddedSeconds,
                        localDateModifiedSeconds = dateModifiedSeconds,
                    )
                )
            } else {
                // Clear every id for the shared file. Leaving its second alias
                // behind would make a later menu claim the missing download
                // still exists.
                metaMap.filterValues { it.uri == meta.uri }.keys.forEach(::forget)
            }
            if (++sinceChunk >= VERIFY_CHUNK_SIZE) {
                sinceChunk = 0
                onChunk?.invoke(result.toList())
            }
        }
        onChunk?.invoke(result.toList())
        if (migratedAddedByUri.isNotEmpty() || migratedFormatByUri.isNotEmpty()) {
            record(
                saved = { it },
                meta = { current ->
                    current.mapValues { (_, saved) ->
                        saved.copy(
                            dateAddedSeconds = saved.dateAddedSeconds
                                ?: migratedAddedByUri[saved.uri],
                            downloadFormat = saved.downloadFormat
                                ?: migratedFormatByUri[saved.uri],
                        )
                    }
                },
            )
        }
        result
    }

    /**
     * Returns the available files for one downloaded collection, in its saved
     * running order.
     *
     * Opening one downloaded playlist used to call [getDownloadedSongs] and
     * then build every saved collection merely to discard all but this one.
     * That makes the cost of opening a ten-track playlist proportional to the
     * listener's entire Downloads folder, including a ContentResolver open for
     * every recorded id.  The collection record already says exactly which
     * files can belong here, so only those files need to be verified.
     */
    /**
     * One collection, straight from the record, no disk I/O.
     *
     * The Downloads page opens instantly because [snapshotSongs] exists. A
     * downloaded *playlist* had no equivalent, so opening one waited on
     * [getCollectionSongs] — a content-resolver open per track, for every
     * track in the collection — before it painted anything at all. On a big
     * collection that is the minute-long wait, and it repeated on every cold
     * start because the memo behind that path is in memory only: backing out
     * and in again was instant, which is exactly the difference between the
     * first open and every later one.
     *
     * Same trade as [snapshotSongs] and for the same reason — the record is a
     * claim about files, and the verified pass that follows this settles it.
     * Rows whose file has since been deleted come off the list when it lands.
     */
    fun snapshotCollectionSongs(collectionId: String): List<Song> {
        val record = _collections.value[collectionId] ?: return emptyList()
        val meta = _savedMetadata.value
        val seen = HashSet<String>()
        return record.videoIds.mapNotNull { videoId ->
            val row = meta[videoId] ?: return@mapNotNull null
            if (!seen.add(row.uri)) return@mapNotNull null
            Song(
                videoId = row.videoId,
                title = row.title,
                artist = row.artist,
                thumbnailUrl = row.thumbnailUrl,
                durationText = row.durationText,
                albumName = row.albumName,
                localUri = row.uri,
                downloadFormat = row.downloadFormat,
                localDateAddedSeconds = row.dateAddedSeconds,
                localDateModifiedSeconds = null,
            )
        }
    }

    suspend fun getCollectionSongs(context: Context, collectionId: String): List<Song> =
        withContext(Dispatchers.IO) {
            val gen = listingGeneration.get()
            // The record this scan is for: a cached list is good only for the
            // same files (generation) and the same tracks (the record's list).
            val ids = _collections.value[collectionId]?.videoIds
            // The scan walks exactly the list captured here, never a second
            // read of the record, so what is cached is what was scanned.
            collectionSongsCache.scanAndCache(
                id = collectionId,
                generation = gen,
                ids = ids,
                currentIds = { _collections.value[collectionId]?.videoIds },
            ) { scanned -> verifiedCollectionSongs(context, scanned) }
        }

    private suspend fun verifiedCollectionSongs(context: Context, videoIds: List<String>): List<Song> =
        withContext(Dispatchers.IO) {
            val metadata = _savedMetadata.value
            val saved = _saved.value
            val metadataByUri = metadata.values.associateBy { it.uri }
            val seenUris = HashSet<String>()

            videoIds.mapNotNull { videoId ->
                val uriString = saved[videoId] ?: metadata[videoId]?.uri ?: return@mapNotNull null
                if (!seenUris.add(uriString)) return@mapNotNull null
                val uri = uriString.toUri()
                if (!existsRemembered(context, uriString, uri)) {
                    // Both a video id and its catalogue replacement can name
                    // this file. Prune every alias now that the one disk check
                    // has established that the shared file is gone.
                    saved.filterValues { it == uriString }.keys.forEach(::forget)
                    return@mapNotNull null
                }

                val meta = metadata[videoId] ?: metadataByUri[uriString] ?: return@mapNotNull null
                val fileModifiedMillis = uri.takeIf { it.scheme == "file" }
                    ?.path
                    ?.let(::File)
                    ?.lastModified()
                    ?.takeIf { it > 0 }
                val (dateAddedSeconds, dateModifiedSeconds) = resolvedDownloadDates(
                    persistedAddedSeconds = meta.dateAddedSeconds,
                    fileModifiedMillis = fileModifiedMillis,
                )
                Song(
                    videoId = videoId,
                    title = meta.title,
                    artist = meta.artist,
                    thumbnailUrl = meta.thumbnailUrl,
                    durationText = meta.durationText,
                    albumName = meta.albumName,
                    localUri = uriString,
                    downloadFormat = meta.downloadFormat ?: legacyYoutubeDownloadBadge(context, uri),
                    localDateAddedSeconds = dateAddedSeconds,
                    localDateModifiedSeconds = dateModifiedSeconds,
                )
            }
        }

    private fun String.toUri(): Uri = Uri.parse(this)

    // ---- Driven by DownloadService -----------------------------------------

    /**
     * The next track to fetch, or null when the queue is empty.
     *
     * Claims it as running under the same lock that removed it, so there is no
     * instant where a track is in neither the queue nor the running slot and a
     * [cancel] for it would quietly do nothing.
     */
    internal fun takeNext(): Song? = takeNextClaim()?.song

    /** [takeNext], with the claim number the worker passes to [onRunning] and [onIdle]. */
    internal fun takeNextClaim(): Claim? = synchronized(lock) {
        val entry = pending.entries.firstOrNull() ?: return null
        pending.remove(entry.key)
        running[entry.key] = null
        val number = ++claimCounter
        claims[entry.key] = number
        starting[entry.key]?.let { takenWhileStarting[entry.key] = it.generation }
        Claim(entry.value, number, rowStamps[entry.key])
    }

    /** Whether [claim] is [videoId]'s current claim; null matches any. Under [lock]. */
    private fun holds(videoId: String, claim: Long?): Boolean =
        videoId in running && (claim == null || claims[videoId] == claim)

    /**
     * Attach the job fetching [videoId], unless it has been cancelled
     * meanwhile, or claimed again by another worker since [claim] was made.
     */
    internal fun onRunning(videoId: String, job: Job, claim: Long? = null) {
        val cancelled = synchronized(lock) {
            if (!holds(videoId, claim)) return@synchronized true
            running[videoId] = job
            false
        }
        if (cancelled) job.cancel()
    }

    /**
     * [videoId] is finished, one way or another, and no longer holds a worker.
     *
     * Clears the entry only while it is still [claim]: a cancelled track can
     * be asked for again and claimed by another worker before this worker's
     * join returns, and that replacement's claim is not this one to clear.
     */
    internal fun onIdle(videoId: String, claim: Long? = null) {
        synchronized(lock) {
            if (holds(videoId, claim)) {
                running.remove(videoId)
                claims.remove(videoId)
            }
        }
    }

    /** Whether [videoId] is queued or downloading. */
    internal fun isInFlight(videoId: String): Boolean = synchronized(lock) { videoId in pending || videoId in running }

    /** Whether anything is still queued or in flight — see [DownloadService]'s workers. */
    internal fun busy(): Boolean = synchronized(lock) { pending.isNotEmpty() || running.isNotEmpty() }

    /**
     * The service is gone, so nothing is running any more.
     *
     * Distinct from [onIdle], which is one worker reporting one finished track.
     * This is the whole drain going away at once — every claim in [running] is
     * void, and leaving one behind would have [enqueue] refuse that track
     * forever as already in flight.
     */
    internal fun onStopped() {
        synchronized(lock) {
            running.clear()
            claims.clear()
        }
    }

    /**
     * Fetch one track, start to finish.
     *
     * Two halves, and the split is what lets a queue go at any speed: [prepare]
     * decides where the bytes come from and [transfer] moves them. Everything
     * that can go wrong past the point of reserving a destination has to
     * unreserve it — a cancelled or failed download must not leave a partial
     * file behind pretending to be a whole one, which is what
     * [DownloadStore.Pending] exists to make hard to get wrong.
     *
     * Pinned to [Dispatchers.IO] here rather than trusted to arrive on it.
     * Resolving a stream blocks on HTTP and runs YouTube's player JavaScript
     * through Rhino, and [DownloadService] drives this from a main-thread scope
     * so its notification work stays where it belongs — inheriting that would
     * put every network call in the resolve on the main thread, where they
     * don't fail loudly so much as fail *uniformly*: `NetworkOnMainThreadException`
     * is caught by the same per-client `runCatching` that exists to tolerate a
     * client being turned away, so every client appears to be refused and the
     * whole thing reads as a network outage.
     *
     * Several of these run at once — see [DownloadService]. Nothing in here is
     * shared between them but the two state flows, and both are written through
     * atomic updates for exactly that reason.
     */
    /**
     * Progress, at a rate a screen can take.
     *
     * Every callback below fires per chunk written, and each one copies the
     * whole progress map and the whole session list: with several downloads in
     * flight that is thousands of copies a second, each of which the screen
     * then redraws for. A bar that moves in steps of a quarter of a percent is
     * the same bar, and the app keeps answering the system.
     */
    @androidx.annotation.VisibleForTesting
    internal fun publishProgress(id: String, fraction: Float, claim: Claim?) {
        val now = SystemClock.elapsedRealtime()
        val last = lastProgressAt.getOrPut(id) { 0L }
        if (now - last < PROGRESS_INTERVAL_MS) return
        lastProgressAt[id] = now
        // Only while the run's claim holds, as its first Running row is: a
        // cancel clears the row under the lock, and a transfer still writing
        // its last chunk must not paint Running back over it (or over a newer
        // ask's row), where nothing would clear it again.
        synchronized(lock) {
            if (claim != null && !holds(id, claim.number)) return
            _active.update { it + (id to DownloadState.Running(fraction)) }
            DownloadSession.running(id, fraction)
        }
    }

    /** When each track's progress was last published; see [publishProgress]. */
    private val lastProgressAt = ConcurrentHashMap<String, Long>()

    /** How often a download's progress reaches the screen. */
    private const val PROGRESS_INTERVAL_MS = 250L

    internal suspend fun run(context: Context, song: Song, claim: Claim? = null) = withContext(Dispatchers.IO) {
        val id = song.videoId
        // Set before the lookup, not after it. Resolving where a lossless track
        // comes from is the long part of a download, and leaving the row on
        // "Queued" for all of it reads as a queue that has stopped rather than
        // one that is working.
        // Published only while the worker's claim still holds, checked under
        // the lock with the publication: a claim withdrawn before [onRunning]
        // attached this job would otherwise paint "Running" over a newer ask's
        // row, which nothing then clears. [onRunning] stops such a job.
        val ours = synchronized(lock) {
            (claim == null || holds(id, claim.number)).also { ours ->
                if (ours) {
                    _active.update { it + (id to DownloadState.Running(0f)) }
                    DownloadSession.running(id, 0f)
                }
            }
        }
        if (!ours) return@withContext

        try {
            beforePrepareForTest?.invoke(id)
            val plan = prepare(context, song)
            // The manager is showing the row that was tapped, which for a music
            // video is the wrong title and the wrong cover for the file actually
            // being written. Corrected here rather than left to disagree with
            // the notification and with the Downloads page afterwards.
            retitleIfClaimed(id, plan.track, claim)
            transfer(context, song, plan, claim)
        } catch (e: CancellationException) {
            clearCancelled(id, claim?.rowStamp)
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "download failed for $id: ${e.message}", e)
            publishIfClaimed(id, claim) {
                _active.update { it + (id to DownloadState.Failed(e.friendly())) }
                DownloadSession.failed(id, e.friendly())
            }
        }
    }

    /**
     * Everything that has to be known before a byte can be asked for, and
     * nothing that touches the destination.
     *
     * Split out of [run] so it *can* be done ahead of time. Nothing does yet —
     * [DownloadService] still calls it inline, and the overlap that used to be
     * the point of the split is bought by running four workers instead. Kept
     * apart anyway, because the split is what makes the expensive half
     * separately measurable and separately cancellable.
     *
     * On a lossless queue this is the expensive half by a wide margin: a module
     * search fans out across a whole index and then a stream endpoint is
     * opened, tens of seconds against the few the transfer itself takes on a
     * fast connection. Run between transfers, as it used to be, that time was
     * simply the connection standing idle once per track, which is what a long
     * queue spent most of its life doing.
     *
     * Nothing here writes to [_active] or to [DownloadSession]. It may be
     * running for a track that is still queued — or for one that gets cancelled
     * before its turn — and a preparation is not a download.
     */
    internal suspend fun prepare(context: Context, song: Song): Prepared = withContext(Dispatchers.IO) {
        // Downloads preserve the exact item the listener picked. Catalogue
        // matching is a manual playback action and must not silently change a
        // download or its filename.
        val track = song
        // Read once, here, for the whole of this track. Both routes below
        // and the re-resolve inside [Downloader.fetch] have to agree on
        // which rung they are fetching, and re-reading the setting per call
        // would let a change made mid-download splice two renditions into
        // one file.
        val quality = AppSettings.downloadQuality.value

        // Asked before the lookup rather than after it, unlike the check on the
        // route's own filename below. A file already sitting in Music under a
        // lossless extension is the answer to the whole question, and spending
        // a twenty-second module search to arrive at a name we could have
        // guessed is the difference between re-running a 300-track queue in
        // seconds and re-running it in hours. Only the extensions that can only
        // be lossless are worth guessing at: an `.m4a` may be this app's ALAC
        // or its AAC, and adopting the wrong one would quietly answer a request
        // for lossless with a transcode.
        if (quality.keepsLossless) {
            LOSSLESS_EXTENSIONS.firstNotNullOfOrNull { extension ->
                DownloadStore.existing(context, DownloadStore.fileNameFor(track, extension))
            }?.let { uri ->
                return@withContext Prepared(song.videoId, track, route = null, alreadyAt = uri)
            }
        }

        // Asked for from the Cached songs folder: the copy already on disk is
        // the answer, if it is whole. See [fromCache].
        if (fromCache.remove(song.videoId)) {
            AudioCache.completeCopyOf(song.videoId)?.let(::cachedRoute)?.let { route ->
                Log.d(TAG, "downloading ${song.videoId} from the song cache as .${route.extension}")
                return@withContext Prepared(song.videoId, track, route = route, alreadyAt = null)
            }
            // The Wi-Fi rule was waived at enqueue for a copy that needs no
            // network. There is no such copy, so it applies after all.
            if (!AppSettings.downloadsAllowedNow) error(WIFI_ONLY_REFUSAL)
        }
        val route = try {
            routeFor(context, track, quality)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // No connection, or nothing would resolve. A complete copy in the
            // song cache is still the song, and better saved than refused.
            AudioCache.completeCopyOf(song.videoId)?.let(::cachedRoute)
                ?.also { Log.w(TAG, "${song.videoId} could not be fetched (${e.message}); saving the cached copy") }
                ?: throw e
        }
        Log.d(TAG, "downloading ${song.videoId} as .${route.extension} (${route.describe}, ${quality.label})")
        Prepared(song.videoId, track, route = route, alreadyAt = null)
    }

    /**
     * What [prepare] worked out, ready for a transfer to be run against it.
     *
     * [videoId] rides along so a look-ahead can be checked against the track
     * actually taken off the queue: the two diverge whenever something is
     * cancelled while its route is being resolved, and a plan applied to the
     * wrong track would write one song's bytes under another's name.
     */
    internal class Prepared(
        val videoId: String,
        /** The catalogue track behind the row, which may not be the row. */
        val track: Song,
        /** Null when [alreadyAt] answered the question instead. */
        val route: Route?,
        /** A file already in Music that is this download, if there is one. */
        val alreadyAt: Uri?,
    )

    /**
     * Fetch the bytes [plan] points at and publish them.
     *
     * Owns the destination from end to end: every exit out of here either
     * commits or aborts, so a caller is free to call it a second time with a
     * freshly resolved plan without the first attempt leaving anything behind.
     */
    private suspend fun transfer(context: Context, song: Song, plan: Prepared, claim: Claim? = null) {
        val id = song.videoId
        val track = plan.track

        // Already there from a previous run the record lost track of — adopt it
        // rather than writing a second copy beside it.
        plan.alreadyAt?.let { uri ->
            remember(song, track, uri)
            publishIfClaimed(id, claim) {
                DownloadSession.done(id)
                _active.update { it - id }
            }
            return
        }
        val route = plan.route ?: error("Nothing to download")

        var pending: DownloadStore.Pending? = null
        var lyrics: Deferred<LyricsTag.Embeddable?>? = null
        var artwork: Deferred<MediaTagger.Artwork?>? = null
        try {
            coroutineScope {
                // Started before the transfer rather than after it, so four lyric
                // services are being raced while the bytes are already moving. Done
                // after the commit instead, every download would pay the slowest of
                // them in dead time — and it is a *suspending* wait, so it would sit
                // in the one stretch of this function that has no way back: past the
                // commit, [pending] is null and a cancellation there would abandon a
                // finished file that nothing has recorded yet. Awaited below while
                // there is still a pending destination to abort.
                //
                // [LyricsTag.forTrack] is contracted not to throw for anything but
                // cancellation, and that contract is load-bearing here: this is a
                // plain child of the scope, so a failure inside it would cancel the
                // download it was only meant to decorate.
                // HLS has no tag container, but its private offline package has
                // sidecars for exactly the same lyrics and full-resolution cover.
                if (route.taggable && (route.offlineHls != null || MediaTagger.carriesTags(route.extension))) {
                    // Not every tagged file wants lyrics — see [Route.lyrics].
                    if (route.lyrics) lyrics = async { LyricsTag.forTrack(track) }
                    artwork = async { MediaTagger.artworkFor(context, track) }
                }

                val name = DownloadStore.fileNameFor(track, route.extension)
                val alreadyThere = DownloadStore.existing(context, name)
                if (alreadyThere != null) {
                    Log.d(TAG, "$name is already in Music; adopting it")
                    remember(song, track, alreadyThere)
                    publishIfClaimed(id, claim) {
                        DownloadSession.done(id)
                        _active.update { it - id }
                    }
                    return@coroutineScope
                }

                val manifest = route.offlineHls
                if (manifest != null) {
                    val onSegment: (Long, Long) -> Unit = { written, total ->
                        val fraction = written.toFloat() / total
                        publishProgress(id, fraction, claim)
                    }
                    val savedUri = if (manifest.dash) {
                        OfflineDash.save(
                            context = context,
                            id = id,
                            url = manifest.url,
                            headers = manifest.headers,
                            onProgress = onSegment,
                            lyrics = lyrics?.await(),
                            artwork = artwork?.await(),
                        )
                    } else {
                        OfflineHls.save(
                            context = context,
                            id = id,
                            url = manifest.url,
                            headers = manifest.headers,
                            onProgress = onSegment,
                            lyrics = lyrics?.await(),
                            artwork = artwork?.await(),
                        )
                    }
                    remember(song, track, savedUri, route.downloadFormat)
                    publishIfClaimed(id, claim) {
                        DownloadSession.done(id)
                        _active.update { it - id }
                    }
                    Log.d(TAG, "saved offline ${if (manifest.dash) "DASH" else "HLS"} package for $name")
                    return@coroutineScope
                }

                val destination = DownloadStore.begin(context, name, route.mimeType)
                pending = destination
                destination.openStream().use { sink ->
                    route.write(sink) { written, total ->
                        val fraction = written.toFloat() / total
                        publishProgress(id, fraction, claim)
                    }
                }
                val words = lyrics?.await()
                val cover = artwork?.await()
                // Publish only after metadata is part of the file. This keeps
                // concurrent album workers from exposing untagged tracks.
                MediaTagger.embed(context, destination.tagUri, track, route.extension, words, cover)
                val artworkUri = MediaTagger.persistArtwork(context, track.thumbnailUrl, cover)
                // Tagging and the commit do not suspend, so a cancel that came
                // while they ran (a release being deleted, whose wait for this
                // job may already have given up) is honoured here: the catch
                // below aborts the file instead of it being published.
                val savedUri = publishUnlessCancelled(currentCoroutineContext()) { destination.commit() }
                pending = null
                remember(song, track, savedUri, route.downloadFormat, artworkUri)
                publishIfClaimed(id, claim) {
                    DownloadSession.done(id)
                    _active.update { it - id }
                }
                Log.d(TAG, "saved $name")
            }
        } catch (e: Throwable) {
            pending?.abort()
            throw e
        } finally {
            // Every exit needs this, not just the failing ones: the adopt-it
            // path above returns with the lookup still in flight, and
            // [coroutineScope] does not return while a child of it is running —
            // so an unwaited job would hold the whole queue up for the length of
            // a lyrics search per already-downloaded track.
            lyrics?.cancel()
            artwork?.cancel()
        }
    }

    /**
     * One resolved download: what to call the file, what to tell the store it
     * is, and how to fill it.
     *
     * Exists so [run] has one linear body rather than two nearly-identical
     * ones. Everything after the bytes are chosen — the duplicate check, the
     * pending row, the commit, the tagging, the abort on failure — is the same
     * work whichever server the audio came from, and the two routes differ only
     * in these four answers.
     */
    internal class Route(
        val extension: String,
        val mimeType: String,
        /** For the log line, so a download's provenance is on the record. */
        val describe: String,
        /** Short premium-rendition badge shown only in BitChord's Downloads list. */
        val downloadFormat: String? = null,
        val taggable: Boolean = true,
        /**
         * Whether to go looking for lyrics for this file.
         *
         * A song has a title and an artist that a lyrics service can match
         * against a catalogue. A podcast episode called "The End" does not:
         * the search finds a song called "The End", and the episode is then
         * saved wearing somebody else's words. See [directRoute].
         */
        val lyrics: Boolean = true,
        val offlineHls: Manifest? = null,
        val write: suspend (OutputStream, (written: Long, total: Long) -> Unit) -> Unit,
    )

    /**
     * A stream that arrived as an index rather than as audio, and which of the
     * two index formats it is. Both are saved into the same offline package —
     * see [OfflineDash] — so [dash] only decides who does the parsing.
     */
    internal class Manifest(
        val url: String,
        val headers: Map<String, String>,
        val dash: Boolean = false,
    )

    /**
     * Where this download's bytes are coming from.
     *
     * A configured source gets asked first, and YouTube is what happens when
     * none of them can serve it — see [SourceResolver.forDownload] for what
     * "can" means, which is narrower here than it is for playback.
     *
     * @param quality read once by the caller and passed down, so that a setting
     *   changed while this track is in the queue applies to the next one rather
     *   than to the middle of this one. [Downloader.fetch] resolves again after
     *   a mid-download refusal and has to ask for the same rung it started on.
     */
    private suspend fun routeFor(context: Context, track: Song, quality: DownloadQuality): Route {
        // A podcast episode and an audiobook chapter are not catalogue tracks:
        // their id *is* the address of the recording, put there by the feed.
        // There is nothing to match against a catalogue and nothing to resolve
        // — the bytes are at the other end of that address, and the feed has
        // already said which address.
        directRoute(track)?.let { return it }
        fromSources(track, quality)?.let { (stream, storable) ->
            // A manifest is an index, not audio. Whichever kind it is, fetching
            // it as a file writes the index into something named `.flac` —
            // which is exactly what a `.mpd` did until [OfflineDash] existed:
            // a 2.7 KB download that reported success and could never play.
            // Read off the URL rather than off `stream.format`, which describes
            // the audio inside and says nothing about the envelope.
            val dash = OfflineDash.handles(stream.url)
            val hls = stream.url.substringBefore('?').endsWith(".m3u8", ignoreCase = true)
            val packaged = hls || dash
            // A manifest's segments are joined back into one ordinary file —
            // see [ManifestFile] — exported or not, so a lossless download is
            // a `.flac` wherever it lands. Exports used to decline manifests
            // instead, which meant YouTube: Tidal serves every lossless tier
            // as a manifest, so an exporting user heard FLAC and saved 131kbps
            // AAC. Only a codec the assembler can't file falls through to the
            // package (in-app) or YouTube (export) below.
            if (packaged && storable.extension in ManifestFile.EXTENSIONS) {
                return Route(
                    extension = storable.extension,
                    mimeType = storable.mimeType,
                    describe = "${stream.format.summary} (assembled from ${if (dash) "DASH" else "HLS"})",
                    downloadFormat = stream.format.downloadBadge(),
                    write = { sink, onProgress ->
                        ManifestFile.write(
                            context.cacheDir, stream.url, stream.headers, dash,
                            storable.extension, sink, onProgress,
                        )
                    },
                )
            }
            // An encrypted answer is fetched whole and decrypted once it has
            // landed — the player decrypts as it reads, but a file on disk has
            // to be clear. FLAC is written back out as a plain `.flac` (see
            // [CencFlacFile]); any other encrypted codec would need an MP4
            // writer this app does not have, so it is not filed from here.
            if (stream.encrypted && !packaged) {
                if (storable.extension != "flac") {
                    Log.d(TAG, "can't file an encrypted .${storable.extension} yet; taking YouTube for ${track.videoId}")
                    return@let
                }
                return Route(
                    extension = storable.extension,
                    mimeType = storable.mimeType,
                    describe = "${stream.format.summary} (decrypted)",
                    downloadFormat = stream.format.downloadBadge(),
                    taggable = true,
                    write = { sink, onProgress ->
                        val encrypted = java.io.File.createTempFile("cenc-", ".mp4", context.cacheDir)
                        try {
                            encrypted.outputStream().buffered().use { out ->
                                Downloader.fetchDirect(stream.url, stream.headers, out, onProgress)
                            }
                            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                com.music.bitchord.playback.cenc.CencFlacFile.write(encrypted, sink)
                            }
                        } finally {
                            encrypted.delete()
                        }
                    },
                )
            }
            if (packaged && AppSettings.exportDownloads.value) {
                Log.d(TAG, "can't export a .${storable.extension} manifest; taking YouTube for ${track.videoId}")
                return@let
            }
            return Route(
                // DASH is saved *as* HLS — see [OfflineDash] for why — so both
                // kinds land as the same package and are named for what was
                // written rather than for what was fetched.
                extension = if (packaged) "m3u8" else storable.extension,
                mimeType = if (packaged) "application/vnd.apple.mpegurl" else storable.mimeType,
                describe = stream.format.summary,
                downloadFormat = stream.format.downloadBadge(),
                taggable = true,
                offlineHls = Manifest(stream.url, stream.headers, dash = dash).takeIf { packaged },
                write = { sink, onProgress ->
                    Downloader.fetchDirect(stream.url, stream.headers, sink, onProgress)
                },
            )
        }
        // MediaStore.Audio refuses audio/webm on affected Android versions.
        // Keep Opus for app-private downloads, but pin exported downloads to
        // AAC-in-MP4 for both the initial resolve and any mid-transfer retry.
        val requireM4a = AppSettings.exportDownloads.value
        // The route below files YouTube's own bytes. With YouTube switched off
        // there is no such file to file, and saving one anyway would be the
        // same broken promise the sources screen's switch exists to fix.
        if (!SourceRegistry.youtubeEnabled()) {
            error("YouTube Music is turned off; this track can't be downloaded from your sources")
        }
        val stream = StreamResolver.resolveForDownload(track.videoId, quality.maxKbps, requireM4a)
        return Route(
            extension = stream.downloadExtension,
            mimeType = stream.downloadMimeType,
            describe = "${stream.kbps}kbps ${stream.mimeType}",
            downloadFormat = youtubeDownloadBadge(stream.downloadExtension, stream.kbps),
            write = { sink, onProgress ->
                Downloader.fetch(track.videoId, stream, quality.maxKbps, requireM4a, sink, onProgress)
            },
        )
    }

    /**
     * A route that copies [copy] out of the song cache instead of fetching
     * anything, or null when it cannot be filed where downloads go: exported
     * downloads are pinned away from WebM for the same MediaStore reason
     * [routeFor] asks YouTube for M4A when exporting.
     */
    private fun cachedRoute(copy: AudioCache.CompleteCopy): Route? {
        if (copy.extension == "webm" && AppSettings.exportDownloads.value) return null
        return Route(
            extension = copy.extension,
            mimeType = copy.mimeType,
            describe = "song cache, ${copy.length} bytes",
            downloadFormat = if (copy.extension == "flac") "FLAC" else null,
            write = { sink, onProgress -> AudioCache.copyOut(copy, sink, onProgress) },
        )
    }

    /**
     * The route for a recording that already knows its own address.
     *
     * A podcast episode arrives from an RSS feed with an enclosure URL, and
     * an audiobook chapter arrives from an archive with a file URL. Both are
     * carried as the track's own id — see `ItunesPodcasts` — so a download of
     * one is not a catalogue lookup at all: it is a fetch of the address the
     * feed gave, with no matching, no source search, and no quality ladder to
     * climb. The feed's file is the recording.
     *
     * The extension is read off the URL so the file is named and typed for
     * what it is. A feed that serves its audio without an extension in the
     * path is served as an mp3, which is what the overwhelming majority of
     * them are.
     *
     * Lyrics are not looked for: an episode titled "The End" is not a song
     * titled "The End", and a lyrics service that cannot tell the difference
     * would save the episode wearing a stranger's words.
     */
    private fun directRoute(track: Song): Route? {
        val url = track.videoId.trim()
        if (!url.startsWith("http://", ignoreCase = true) && !url.startsWith("https://", ignoreCase = true)) {
            return null
        }
        val path = url.substringBefore('?').substringBefore('#')
        val fromPath = path.substringAfterLast('.', "")
            .lowercase(Locale.ROOT)
            .takeIf { it in DIRECT_EXTENSIONS }
        val extension = fromPath ?: DEFAULT_DIRECT_EXTENSION
        return Route(
            extension = extension,
            mimeType = DIRECT_MIME_TYPES[extension] ?: "audio/mpeg",
            describe = "direct file",
            lyrics = false,
            write = { sink, onProgress ->
                Downloader.fetchDirect(url, emptyMap(), sink, onProgress)
            },
        )
    }

    /**
     * The stream to keep for [track] from a configured source, with how to file
     * it — or null, which is not a failure, just YouTube's turn.
     *
     * Usually a bit-exact one; not always. [SourceResolver.forDownload] falls
     * back to the best lossy copy any enabled source holds when nothing has the
     * recording losslessly, and only gives up on the sources entirely when what
     * they offer would not beat YouTube's own AAC. Which of those happened is
     * the resolver's business — from here it is a URL and a codec either way.
     *
     * Bounded, because a module search waits on every backend it has (see
     * `ModuleSource.SEARCH_PATIENT_MS`) and does that once per query the matcher
     * offers. For a track no module holds, that is the whole queue stopped for
     * the better part of a minute on the way to a download that was always
     * going to be YouTube's. `SUBSTITUTE_TIMEOUT_MS` bounds the
     * same search for the same reason.
     *
     * The [DownloadStore.storable] check belongs here rather than inside the
     * resolver: the resolver's job is finding the best audio, and whether this
     * device will keep a file of that codec is a question about Android.
     *
     * @param quality pinned by [run] for the whole of this track. Passed on to
     *   the resolver rather than left to it, so that the twenty seconds this may
     *   spend searching cannot be a window in which the setting changes and the
     *   two halves of one decision disagree.
     */
    private suspend fun fromSources(
        track: Song,
        quality: DownloadQuality,
    ): Pair<SourceStream, DownloadStore.Storable>? {
        // Wrapped so the two ways this can come back empty stay apart in the
        // log. `withTimeoutOrNull` collapses them into one null, and the
        // difference is the whole diagnosis: "no enabled source holds this
        // recording" is a fact about the track, and "the clock ran out" is a
        // fact about [SOURCE_LOOKUP_MS] — which is what silently sent a whole
        // Lossless queue to YouTube's AAC while the log said nothing at all.
        var timedOut = true
        val stream = withTimeoutOrNull(SOURCE_LOOKUP_MS) {
            try {
                SourceResolver.forDownload(
                    TrackMatcher.targetOf(track),
                    SourceResolver.requestForDownload(quality),
                    // A premium claim is read against the stream's own init
                    // segment before it wins: a source labelling AAC as
                    // lossless is refused and the walk moves on, rather than
                    // the claim reaching [ManifestFile.assemble] and failing
                    // the whole download there.
                    verify = ManifestFile::verified,
                    // A premium answer this device cannot file must not end
                    // the walk — the next source may hold a FLAC.
                    fileable = { DownloadStore.storable(it.codec) != null },
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "source lookup failed for ${track.videoId}: ${e.message}")
                null
            }.also { timedOut = false }
        }
        if (stream == null) {
            if (timedOut) {
                Log.w(
                    TAG,
                    "source lookup for ${track.videoId} ran past ${SOURCE_LOOKUP_MS}ms; " +
                        "downloading it from YouTube instead of ${quality.label}",
                )
            }
            return null
        }

        val storable = DownloadStore.storable(stream.format.codec)
        if (storable == null) {
            Log.d(TAG, "nothing to file a '${stream.format.codec}' as; taking YouTube for ${track.videoId}")
            return null
        }
        return stream to storable
    }


    /**
     * A cancelled [run]'s cleanup: its row goes, unless a newer ask has
     * published one since. A [withdraw] or [cancel] releases the lock before
     * the job sees its cancellation, and an ask in between publishes its own
     * row (queued, or failed when its start or the Wi-Fi rule refuses it);
     * this job's late clear would erase that. The ask stamps the row under
     * [lock] before publishing ([rowStamps]), and this checks the stamp the
     * job claimed under ([rowStamp]) and clears under the same lock, so a
     * newer ask either is seen here or publishes after the clear.
     *
     * With no stamp to compare (a run nobody claimed) the row is cleared.
     */
    /**
     * Runs [publish], a run's write to [videoId]'s row and manager entry,
     * under the lock and only while [claim] still holds: the one ownership
     * check every row write by a run goes through (its first Running row,
     * progress, failure and success), so a run that was cancelled, withdrawn
     * or replaced never writes over a newer ask's row. With no claim (a run
     * nobody claimed) it always runs.
     */
    private inline fun publishIfClaimed(videoId: String, claim: Claim?, publish: () -> Unit) {
        synchronized(lock) { if (claim == null || holds(videoId, claim.number)) publish() }
    }

    /**
     * A run's correction of its manager entry's title and cover, written only
     * while its claim holds, as every row write is: a cancelled run's late
     * lookup must not retitle a newer ask's entry.
     */
    internal fun retitleIfClaimed(videoId: String, track: Song, claim: Claim?) {
        publishIfClaimed(videoId, claim) { DownloadSession.retitle(videoId, track) }
    }

    internal fun clearCancelled(videoId: String, rowStamp: Long?) {
        synchronized(lock) {
            if (rowStamp == null || rowStamps[videoId] == rowStamp) _active.update { it - videoId }
        }
    }

    /** A pause between a run's start and its lookup, for tests that cancel a run mid-flight. */
    @androidx.annotation.VisibleForTesting
    @Volatile
    internal var beforePrepareForTest: (suspend (String) -> Unit)? = null


    /**
     * A failure a user can read. The message on an [error] raised in this
     * package is already written for them; anything else is a network fault
     * with a class name for a message.
     *
     * [IllegalArgumentException] is in here because of one that wasn't: the
     * media store throws it for a MIME type it won't accept, and for a while
     * every download on this device failed that way and reported itself as a
     * connection problem. The message it carries is not written for a user, but
     * `Unsupported MIME type audio/webm` at least sends someone looking in the
     * right direction.
     */
    private fun Exception.friendly(): String = when {
        (this is IllegalStateException || this is IllegalArgumentException) &&
            !message.isNullOrBlank() -> message!!
        else -> "Download failed — check your connection"
    }

    /**
     * How long the source lookup may hold a download up before it goes to
     * YouTube regardless.
     *
     * **This has to clear `ModuleSource.SEARCH_PATIENT_MS`, and for a long time
     * it didn't.** It was 20s against a patient window of 25s, which made the
     * arithmetic decide the outcome: [SourceResolver.forDownload] asks every
     * source with `waitForAll = true`, that flag buys each module the full 25s
     * patient window, and this timeout fired five seconds before the window it
     * was waiting on could even close. Every track whose modules were not
     * unusually quick came back null — not "no source has it", but "nobody was
     * asked for long enough" — and null here means YouTube. So a Lossless
     * setting reliably produced YouTube's AAC, and it looked like a bulk-only
     * fault because it *was* one: a single download runs with the engines to
     * itself and lands inside 20s, while four workers sharing three interpreter
     * engines per module (`QuickJsExecutor.ENGINES_PER_MODULE`) do not.
     *
     * Sized off what it actually bounds, therefore, rather than off the playback
     * timeout it used to be matched to. One patient search is 25s, the matcher
     * offers up to three queries (`TrackMatcher.queries` — the third only for a
     * kana title, in the other script), and [streamBest] may then open up to
     * `STREAM_ATTEMPTS` stream endpoints on the winner. Eighty-five seconds
     * covers a slow-but-working index; it is still finite, because the
     * alternative is the queue stalled per track on modules that simply do not
     * have the recording.
     *
     * The comparison with playback is no longer the right one and is worth
     * stating plainly: `SUBSTITUTE_TIMEOUT_MS` is short because
     * a listener is staring at a paused player. Nothing is waiting here, the
     * answer becomes a permanent file, and re-fetching it later costs the whole
     * download again.
     *
     * It bounds the lossy half of that lookup too, which is why
     * [SourceResolver.forDownload] runs both halves at once rather than in
     * turn: a fast source queued behind a slow one would spend this budget
     * waiting for a module and never be asked.
     */
    private const val SOURCE_LOOKUP_MS = 85_000L

    /**
     * The extensions a file in Music can carry that say, on their own, that a
     * lossless request has already been answered.
     *
     * `m4a` is deliberately absent even though [DownloadStore.storable] files
     * ALAC as one: an `.m4a` in this folder is just as likely to be the AAC a
     * download at the High rung wrote, and there is nothing in the name to
     * separate them. Guessing wrong there would answer a request for lossless
     * with a transcode and never fetch the real thing.
     */
    private val LOSSLESS_EXTENSIONS = listOf("flac", "wav")

    /**
     * The container types a podcast feed or an audiobook archive is allowed to
     * hand over, and what the file is called and typed as once it has.
     *
     * Only the ones Android's audio collection will accept: `webm` is refused
     * by the media store on affected versions, which is the same reason the
     * YouTube route pins an exported Opus download to AAC in MP4.
     */
    private val DIRECT_EXTENSIONS = setOf("mp3", "m4a", "mp4", "aac", "ogg", "oga", "opus")
    private const val DEFAULT_DIRECT_EXTENSION = "mp3"
    private val DIRECT_MIME_TYPES = mapOf(
        "mp3" to "audio/mpeg",
        "m4a" to "audio/mp4",
        "mp4" to "audio/mp4",
        "aac" to "audio/aac",
        "ogg" to "audio/ogg",
        "oga" to "audio/ogg",
        "opus" to "audio/ogg",
    )

    /**
     * Why a download didn't start, when the reason is a setting rather than a
     * fault.
     *
     * Names the switch, because a refusal that only says no leaves the user
     * looking for a network problem that isn't there. Shared with the callers
     * that show it as a toast so the two cannot drift apart.
     */
    internal const val WIFI_ONLY_REFUSAL = "Downloads are set to Wi-Fi only"

    /** A failed start's row, when the service couldn't be started to drain the queue. */
    private const val START_REFUSAL = "Downloads can't start right now"

    /**
     * Drops [shown], the failure a row displayed, once that row goes away; a
     * failure is worth showing once. Nothing newer is dropped: a later failure
     * for the same track is a different instance and stays to be seen.
     */
    fun dismissFailure(videoId: String, shown: DownloadState.Failed) {
        // Checked and removed in one update, and every failure is unequal to
        // every other (see DownloadState.Failed.generation): a retry or a newer
        // failure that lands in between, even one with the same reason, stays.
        _active.update { withoutShownFailure(it, videoId, shown) }
    }

    private const val KEY_SAVED = "downloaded_tracks"

    /** The tracks the listener deleted by hand; see [deletedByHand]. */
    private const val KEY_DELETED_BY_HAND = "deleted_by_hand"
}

@kotlinx.serialization.Serializable
internal data class SavedSongMetadata(
    val videoId: String,
    val title: String,
    val artist: String,
    val thumbnailUrl: String? = null,
    val durationText: String? = null,
    /**
     * What release this track is off, when the row it was downloaded from knew.
     *
     * Added after the fact and defaulted, so a record written before it existed
     * still decodes — those entries come back with a null album and are filled
     * in from the file's own tags instead, see LocalMediaRepository.
     */
    val albumName: String? = null,
    val uri: String,
    val downloadFormat: String? = null,
    /** Stable creation time for downloads that MediaStore does not index. */
    val dateAddedSeconds: Long? = null,
)

/**
 * Dates for a downloaded file-backed row.
 *
 * Old metadata has no persisted creation time, so the file timestamp is the
 * only honest migration value. From then on the persisted value stays fixed,
 * while modified time continues to follow the file on disk.
 */
internal fun resolvedDownloadDates(
    persistedAddedSeconds: Long?,
    fileModifiedMillis: Long?,
): Pair<Long?, Long?> {
    val modifiedSeconds = fileModifiedMillis?.takeIf { it > 0 }?.div(1_000)
    return (persistedAddedSeconds ?: modifiedSeconds) to modifiedSeconds
}


/** Premium source labels used in BitChord's Downloads list. */
private fun StreamFormat.downloadBadge(): String? = when {
    isDolbyAtmos -> "DOLBY"
    codec.equals("flac", ignoreCase = true) || codec.equals("x-flac", ignoreCase = true) -> "FLAC"
    else -> null
}

/**
 * YouTube does not expose a named quality tier once the resolved file has been
 * saved, so retain the concrete codec/container choice and bitrate alongside
 * the download. This is display metadata only: the bytes are still the exact
 * WebM/Opus or MP4/AAC rendition returned by YouTube.
 */
internal fun youtubeDownloadBadge(extension: String, kbps: Int): String? {
    if (kbps <= 0) return null
    val codec = if (extension.equals("m4a", ignoreCase = true)) "AAC" else "OPUS"
    return "$codec · $kbps kbps"
}

/** Recover display metadata for private YouTube downloads made before it was persisted. */
private fun legacyYoutubeDownloadBadge(context: Context, uri: Uri): String? {
    if (!uri.lastPathSegment.orEmpty().substringBefore('?').endsWith(".webm", ignoreCase = true)) {
        return null
    }
    val bitsPerSecond = runCatching {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, uri)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toLongOrNull()
        } finally {
            retriever.release()
        }
    }.getOrNull() ?: return null
    val kbps = ((bitsPerSecond + 500L) / 1_000L).toInt()
    return youtubeDownloadBadge("webm", kbps)
}

/**
 * What a batch download was asked for as a whole.
 *
 * Built by whichever surface the tap came from — a release page's own download
 * button, a shelf card's menu — because that surface is the only thing that
 * knows the answer, and by the time the tracks reach the queue they are forty
 * unrelated rows. Null everywhere a single track is downloaded on its own,
 * which is the honest answer there: one song off an album is not the album.
 */
data class DownloadTarget(
    /**
     * What this release is filed under: its browse id where it has one, so the
     * same album downloaded twice is one entry rather than two.
     */
    val id: String,
    val title: String,
    val subtitle: String = "",
    val thumbnailUrl: String? = null,
    /** Playlists and albums are grouped alike but not billed alike. */
    val playlist: Boolean = false,
)

/**
 * A release the record says was downloaded whole, as it is written down.
 *
 * Only the tracks' ids, not the tracks: a [Song] is a wide row full of things
 * that go stale — like state, autoplay provenance, a resolved local path — and
 * a second copy of one per release is a second copy to keep in step. The songs
 * are looked up out of what the Downloads page already read off disk instead;
 * see [Downloads.collectionsAmong].
 */
@kotlinx.serialization.Serializable
data class SavedCollection(
    val id: String,
    val title: String,
    val subtitle: String = "",
    val thumbnailUrl: String? = null,
    val playlist: Boolean = false,
    /** In the order the page listed them, which is the order to play them in. */
    val videoIds: List<String> = emptyList(),
    /**
     * Whether songs added to this playlist are downloaded too.
     *
     * The switch the listener sets, per playlist, when they ask for a playlist
     * to live on the device. On by default: downloading a playlist whole is a
     * promise about a moving thing, and the point of it is that the copy keeps
     * up. Records written before this existed read as on, which is what those
     * playlists were already being kept to — see [Downloads.syncableCollections].
     *
     * It says nothing about the files already here. Switching it off stops the
     * next song from arriving; it does not delete anything.
     */
    val autoDownload: Boolean = true,
)

/** A [SavedCollection] with its surviving tracks attached, ready to draw. */
data class DownloadedCollection(
    val id: String,
    val title: String,
    val subtitle: String,
    val thumbnailUrl: String?,
    val playlist: Boolean,
    val songs: List<Song>,
)

/**
 * The one write path for the download index.
 *
 * Two jobs, both learned the hard way.
 *
 * **Coalesce.** A batch download finishes dozens of tracks in a row, and each
 * completion used to encode the entire library and write it. Now a payload that
 * arrives while a write is in flight is merged into the pending one, key by
 * key with the newer value winning, instead of queueing behind it, so a burst
 * costs one write of the final state — which is the only state anyone will
 * ever read.
 *
 * **Never lose the last one.** [drain] reads the pending payload until there is
 * none, and re-checks for a late arrival before clearing [draining]. A payload
 * submitted in the window between that last read and the flag going down used to
 * be dropped, which on this index means a track the app had already told the
 * user it downloaded stops being one after a restart.
 *
 * Calls are serialised on [lock] and never block the caller; the sink runs on
 * [scope]. [Downloads] holds its own lock across *building* the payload, so the
 * bytes handed to [submit] are always a complete, current snapshot.
 */
internal class CoalescingWriter(
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val sink: (Map<String, String>) -> Unit,
) {
    private val lock = Any()
    private var pending: Map<String, String>? = null
    private var draining = false

    fun submit(payload: Map<String, String>) {
        val start = synchronized(lock) {
            // Merged by key, newest value winning: a payload carries only the
            // keys it changed, so a collection write landing on a pending
            // saved-track write must not replace it.
            pending = pending?.let { it + payload } ?: payload
            if (draining) return
            draining = true
            true
        }
        if (start) scope.launch { drain() }
    }

    private suspend fun drain() {
        try {
            while (true) {
                val next = synchronized(lock) { pending.also { pending = null } } ?: break
                sink(next)
            }
        } finally {
            // Either a payload landed while the last one was being written — go
            // round again — or there is nothing left and the next [submit] starts
            // its own drain.
            val missed = synchronized(lock) {
                if (pending == null) draining = false
                pending != null
            }
            if (missed) scope.launch { drain() }
        }
    }
}

/**
 * Runs [publish] unless [context]'s job was cancelled first. For work whose
 * last steps do not suspend: a cancel that arrived during them is honoured
 * before the result becomes visible, instead of after.
 */
internal inline fun <T> publishUnlessCancelled(context: kotlin.coroutines.CoroutineContext, publish: () -> T): T {
    context.ensureActive()
    return publish()
}

/**
 * A downloaded collection's verified song list, cached per collection and
 * good only for the files it was checked against ([Downloads]'s listing
 * generation) and the record's track list it was scanned from.
 */
internal class CollectionListingCache {
    private class Entry(val generation: Int, val ids: List<String>?, val songs: List<Song>)

    private val entries = ConcurrentHashMap<String, Entry>()

    fun get(id: String, generation: Int, ids: List<String>?): List<Song>? =
        entries[id]?.takeIf { it.generation == generation && !Downloads.collectionListingChanged(it.ids, ids) }?.songs

    /**
     * The cached list for [ids], or a scan of exactly [ids] (published only
     * while [currentIds] still lists them). An empty record scans nothing.
     */
    suspend fun scanAndCache(
        id: String,
        generation: Int,
        ids: List<String>?,
        currentIds: () -> List<String>?,
        scan: suspend (List<String>) -> List<Song>,
    ): List<Song> {
        get(id, generation, ids)?.let { return it }
        if (ids == null) return emptyList()
        return scan(ids).also { put(id, generation, ids, it, currentIds) }
    }

    /** Stores [songs] only while [currentIds] still lists what was scanned. */
    fun put(id: String, generation: Int, ids: List<String>?, songs: List<Song>, currentIds: () -> List<String>?) {
        if (Downloads.collectionListingChanged(ids, currentIds())) return
        entries[id] = Entry(generation, ids, songs)
    }

    fun remove(id: String) {
        entries.remove(id)
    }

    fun clear() = entries.clear()

    fun isEmpty(): Boolean = entries.isEmpty()

    val keys: Set<String> get() = entries.keys
}

