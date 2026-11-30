/*
 * Modeled on Orchard's own TrackAnalyzer (https://github.com/SFG5453/Orchard).
 * Phase 1 was the DSP-only pass (native/analyzer/audio_analysis.cpp); Phase 2
 * adds the Beat This! ONNX model (see [BeatTracker]) and Phase 3 the
 * open-unmix vocal mask (see [VocalTracker]), both over the head and tail of
 * the track, which is the only part a transition ever reads.
 *
 * Copyright (C) 2026 Kushagra Singh
 *
 * This program is free software: you can redistribute it and/or modify it
 * under the terms of the GNU General Public License as published by the
 * Free Software Foundation, either version 3 of the License, or (at your
 * option) any later version.
 *
 * This program is distributed in the hope that it will be useful, but
 * WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the GNU General
 * Public License for more details.
 *
 * You should have received a copy of the GNU General Public License along
 * with this program. If not, see <https://www.gnu.org/licenses/>.
 */

package com.music.bitchord.playback.smart

import android.content.Context
import android.media.MediaDataSource
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.util.Log
import androidx.media3.common.util.UnstableApi
import com.music.bitchord.data.YtMusicRepository
import com.music.bitchord.data.listentogether.ListenTogether
import com.music.bitchord.data.model.SearchFilter
import com.music.bitchord.data.model.SearchResult
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.data.settings.AutomixPerformanceMode
import com.music.bitchord.data.sources.SourceResolver
import com.music.bitchord.data.sources.TrackMatcher
import com.music.bitchord.playback.AudioCache
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import java.util.Locale

/**
 * Produces [TrackAnalysis] for tracks that are about to be mixed, and hands it
 * to [TransitionPlanner].
 *
 * [analysisFor] is called from the crossfade watcher every tick, so it never
 * blocks or computes: it returns what is already known, and an unanalysed
 * track simply reads as no evidence, which the policy ladder answers with a
 * plain fade.
 */
@UnstableApi
class TrackAnalyzer(private val context: Context, private val cache: AudioCache) {

    // Downloaded on first use by [AutomixModels]. Until both arrive these
    // throw, and the trackers answer with no evidence.
    /**
     * Sessions that could not be opened, ever. A model can go and come back
     * between [AutomixModels.path] and the tracker opening it; both readiness
     * readings then agree, but the pass ran without it. A pass that saw this
     * move is classified as model-less ([withModels]).
     */
    private val modelOpenFailures = java.util.concurrent.atomic.AtomicInteger()

    /**
     * The vocal model's failures, counted apart: the beat grid comes from the
     * beat model alone, so a vocal failure costs the pass its vocal mask (and
     * its place in the store), not its beat match.
     */
    private val vocalOpenFailures = java.util.concurrent.atomic.AtomicInteger()

    private val tracker = BeatTracker(
        modelPath = {
            java.io.File(context.filesDir, BeatTracker.RETIRED_MODEL_ASSET).delete()
            // At first use rather than at construction: this class is built
            // before the service has a base context to ask for anything.
            AutomixModels.install(context)
            AutomixModels.path(AutomixModels.BEAT)
        },
        inferenceThreads = { AppSettings.automixPerformanceMode.value.inferenceThreads },
        onUnavailable = { modelOpenFailures.incrementAndGet() },
    )
    private val vocals = VocalTracker(
        modelPath = {
            AutomixModels.install(context)
            AutomixModels.path(AutomixModels.VOCALS)
        },
        inferenceThreads = { AppSettings.automixPerformanceMode.value.inferenceThreads },
        onUnavailable = { vocalOpenFailures.incrementAndGet() },
    )

    init {
        // The shared trackers report model failures and their timings through
        // this; with no sink they went nowhere on the phone, which is how a
        // beat model that found nothing went unnoticed.
        AnalysisLog.install { message, error -> Log.w(TAG, message, error) }
    }

    /**
     * Whether analysis is switched off entirely right now.
     *
     * A party never mixes — [com.music.bitchord.playback.CrossfadeController]
     * refuses to plan a transition while one is running, because every member
     * would start the next track at a moment their own copy of the audio
     * decided on. Measuring for a transition that cannot happen is then pure
     * cost, and not a small one: a whole-track decode, two ONNX passes, and for
     * an uncached track a megabyte fetched over the same connection the party's
     * own sync is sharing.
     *
     * Read fresh at every entry point and between the stages of a pass in
     * flight, rather than latched when the party starts, so joining one stops
     * the work already running instead of only the work not yet queued.
     */
    private val stopped: Boolean get() = released || ListenTogether.state.value.inParty || decoderHeld

    /**
     * Set by [release]. Read through [stopped], so a pass still running when
     * the analyser is torn down abandons its decode, and checked again before
     * anything is published or stored: shutting the executors down does not
     * wait for a pass in flight, which could otherwise refill the state that
     * was just cleared.
     */
    @Volatile private var released = false

    /** Taken by every publish and by [release]; see the publish in [request]. */
    private val publishing = Any()

    /** How many times each track has been re-measured for a window it lost to memory. */
    private val incompleteRetries = ConcurrentHashMap<String, Int>()

    /**
     * When the player's own decoder was taken away by the system, the analyser
     * gives the codec back.
     *
     * The platform's decoders are a shared, finite resource: on a device whose
     * codec service allows one instance of a decoder at a time, a second
     * instance — the analyser's, decoding the very track the player is playing
     * — takes the resources away from the first, and the player is left with
     * `ERROR_CODE_DECODING_RESOURCES_RECLAIMED` and a track that stops and
     * starts again.
     *
     * So the player says so, and the pass in flight gives the decoder up at
     * once — every decode polls [stopped] — and no new pass starts until the
     * player has had the codec to itself for a few seconds. What is lost is a
     * measurement; what is saved is the track the listener is hearing.
     */
    @Volatile private var decoderYieldUntil = 0L

    /** Gives the platform's decoder to the player, for [durationMs]. */
    fun yieldDecoderToPlayer(durationMs: Long = DECODER_YIELD_MS) {
        decoderYieldUntil = SystemClock.elapsedRealtime() + durationMs
        Log.w(TAG, "the player needs the decoder; the analyser stands down for ${durationMs}ms")
    }

    /** Whether the analyser is standing down so the player can have the codec. */
    private val decoderHeld: Boolean
        get() = SystemClock.elapsedRealtime() < decoderYieldUntil

    /** The last thermal status the system reported; see [overheated]. */
    @Volatile private var thermalStatus = 0

    /**
     * Registered on first use rather than at construction, for the reason
     * [resolver] gives: there is no base context to ask for a service yet.
     */
    private val thermalWatch by lazy {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            context.getSystemService(PowerManager::class.java)?.let { power ->
                thermalStatus = power.currentThermalStatus
                val listener = PowerManager.OnThermalStatusChangedListener { thermalStatus = it }
                power.addThermalStatusListener(Runnable::run, listener)
                thermalUnwatch = { power.removeThermalStatusListener(listener) }
            }
        }
    }

    /**
     * Undoes [thermalWatch]'s registration. The listener holds this analyser,
     * so left registered a recreated service keeps the old one, and everything
     * it measured, alive.
     */
    @Volatile private var thermalUnwatch: (() -> Unit)? = null

    /**
     * Whether the phone has asked apps to shed load. No new pass is started
     * while it has: a pass is tens of seconds of decoding and inference, and
     * started on a phone already throttled to half its clocks it is the load
     * that keeps it there — measured, a session of back-to-back analyses held
     * a phone at SEVERE with every frame of the UI missing its vsync. A track
     * left unmeasured gets a plain crossfade, and is measured on a later tick
     * once the phone has cooled. A pass already running finishes.
     */
    private val overheated: Boolean
        get() {
            thermalWatch
            return thermalStatus >= PowerManager.THERMAL_STATUS_SEVERE
        }

    /**
     * Resolved on first use, not at construction, for the reason [AnalysisStore]
     * documents about its own directory: this class is a field initializer on
     * the playback service, which runs before the service has a base context
     * attached, and asking a context for anything there returns null.
     */
    private val resolver by lazy { context.contentResolver }

    private val results = AnalysisResultCache(ANALYSIS_MEMORY_MAX) { evicted -> forget(evicted) }

    /**
     * When the system asks for memory back, keep only the newest few results.
     * The rest are on disk and are restored when a track comes round again,
     * as after an ordinary eviction. Unregistered in [release].
     */
    private val onMemoryPressure: () -> Unit = { results.trimTo(PRESSURE_MEMORY_MAX, ::inFlight) }

    init {
        com.music.bitchord.util.MemoryPressure.register(onMemoryPressure)
    }

    /** Publishes [analysis] for [trackId], keeping the in-memory results bounded. */
    private fun remember(trackId: String, analysis: TrackAnalysis) {
        // Every result write (a pass, a restore, a failure record) shares the
        // release guard: nothing is written once [release] has cleared the
        // state. Re-entrant for the publish that already holds it.
        synchronized(publishing) {
            if (released) return
            results.put(trackId, analysis, ::inFlight)
        }
    }

    /** [remember], unless a result is already there; returns whichever is cached. */
    private fun rememberIfAbsent(trackId: String, analysis: TrackAnalysis): TrackAnalysis =
        synchronized(publishing) {
            if (released) return analysis
            results.putIfAbsent(trackId, analysis, ::inFlight).first
        }

    /**
     * Lets go of what was kept beside evicted results. The once-guard on the
     * disk lookup is lifted so a track that comes round again is restored
     * rather than measured again; a head-only result was never stored, so its
     * provisional mark and copy go with it.
     */
    private fun forget(evicted: List<String>) {
        for (trackId in evicted) {
            restoreAttempted.remove(trackId)
            provisional.remove(trackId)
            measuredCopies.remove(trackId)
            // A model-less result was never stored, so nothing restores it;
            // its record goes with it rather than pinning its curves in memory.
            modelless.release(trackId, headAttempts) { results[it] }
            // A head result measured with the models gives its prefix claim
            // back too, so the same prefix can rebuild it.
            headClaims.release(trackId, headAttempts)
        }
    }

    /**
     * The [headAttempts] key for [trackId]'s head attempts on [renditionKey].
     * Per track as well as per copy: two source rows matched to one YouTube
     * video share its copy, and a claim on the copy alone kept the second row
     * from measuring a prefix only the first could use the result of.
     */
    private fun attemptKey(trackId: String, renditionKey: String): String = headAttemptKey(trackId, renditionKey)

    /** The head claim each published head result was measured under. */
    private val headClaims = HeadClaims()

    /**
     * This result as planning should see one measured without the models: its
     * grid is a DSP estimate, and AutoMix without its models plays plain
     * crossfades ([TrackAnalysis.modelless]), so it never clears the beat-match bar.
     */
    private fun TrackAnalysis.withoutBeatMatch(): TrackAnalysis =
        copy(beatConfidence = minOf(beatConfidence, MODELLESS_CONFIDENCE), modelless = true)
    private val running = ConcurrentHashMap.newKeySet<String>()
    private val sourceAnalysisUris = ConcurrentHashMap<String, Uri>()

    /** The source's own audio, read while a failing YouTube search backs off; see [analysisUriFor]. */
    private val sourceFallbackUris = ConcurrentHashMap<String, Uri>()
    private val sourceResolutions = ConcurrentHashMap.newKeySet<String>()
    private val sourceResolutionAttempted = ConcurrentHashMap.newKeySet<String>()

    /** Failed catalogue searches per track, and when the next may run ([SystemClock.elapsedRealtime]). */
    private val sourceResolutionFailures = ConcurrentHashMap<String, Int>()
    private val sourceResolutionRetryAt = ConcurrentHashMap<String, Long>()
    private val sourceResolutionScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * The rendition each track's published grid was measured on, by track id,
     * so [loopRegion] cuts its deck from the same bytes. Set when an analysis
     * of this session is published; a result restored from an earlier session
     * has none, and reads the copy [copyToRead] picks.
     */
    private val measuredCopies = ConcurrentHashMap<String, String>()

    /** The copy [analyze] read, handed to the publish in [request]. */
    private val analysedCopies = ConcurrentHashMap<String, String>()

    /** Tracks whose result came from [analyzeHead] and is waiting to be superseded. */
    private val provisional = ConcurrentHashMap.newKeySet<String>()

    /**
     * Cached prefix size, in bytes, at the last head attempt on each
     * *rendition*. See [headWorthTrying].
     *
     * Keyed by rendition rather than by track because the growth guard is
     * asking "have I already decoded roughly this much of this copy", and a
     * track can move between copies: a first attempt on a half-cached lossless
     * rendition recorded six megabytes, and a much lighter Opus head arriving
     * afterwards — the one that would actually have produced a result — was then
     * refused for being smaller than a number belonging to a different file.
     */
    private val headAttempts = ConcurrentHashMap<String, Long>()

    /**
     * Track-and-rendition pairs that have already reported waiting for a head,
     * so the tick doesn't spam. Not keyed by track alone: a track that gains a
     * second copy of itself is in a genuinely new situation, and the first
     * version of this hid exactly that.
     */
    private val headSkipLogged = ConcurrentHashMap.newKeySet<String>()

    /**
     * How many times each track's whole-track pass has been refused for
     * decoding short. Counted rather than flagged so a rendition still filling
     * in its holes gets a few more chances, while one that is genuinely
     * truncated stops being re-decoded on every tick.
     */
    private val shortDecodes = ConcurrentHashMap<String, Int>()

    /** Tracks already looked for on disk this session; see [restoreOnce]. */
    private val restoreAttempted = ConcurrentHashMap.newKeySet<String>()

    /** Results that survive the process, so a track is measured once and stays measured. */
    private val store = AnalysisStore { AutomixMigration.analysisHome(context.filesDir) }

    /**
     * Cache keys of renditions that decoded short despite the cache calling them
     * complete. Keyed by rendition rather than by track, because the point is to
     * send the next attempt at the *same* track to a different copy of it.
     */
    private val badRenditions = ConcurrentHashMap.newKeySet<String>()

    /**
     * Renditions turned away for one track because their length disagreed with
     * it, as `trackId|cacheKey`. Kept apart from [badRenditions], which is about
     * the bytes themselves: two source-backed tracks can resolve to the same
     * YouTube video, and a copy that is the wrong length for the one is exactly
     * right for the other.
     */
    private val wrongLength = ConcurrentHashMap.newKeySet<String>()

    /**
     * Whether [rendition] holds everything a whole-track pass reads: all of
     * it, or, for a track past [MAX_WHOLE_TRACK_SECONDS] (measured on its head
     * and tail windows alone), both ends of a copy too long to fetch whole.
     * See [AudioCache.coversHeadAndTail].
     */
    private fun wholeEnough(rendition: AudioCache.Rendition, durationSeconds: Double): Boolean =
        rendition.isComplete ||
            (durationSeconds > MAX_WHOLE_TRACK_SECONDS && cache.coversHeadAndTail(rendition))

    /** Whether [key] is not to be read for [trackId]. */
    private fun rejected(trackId: String, key: String): Boolean =
        key in badRenditions || "$trackId|$key" in wrongLength

    /**
     * Cache keys already put through the whole-track pass, whatever came of it.
     *
     * What reopens a track that was written off: a copy of it nobody has read
     * yet. Without this the write-off is final for the session, and a rendition
     * that arrives seconds later — a quality upgrade, or the head fetch the
     * analyzer itself asked for — is never looked at. Measured, a track was
     * given up on at 22:09:24 and its `#hifi` copy finished downloading at
     * 22:09:41.
     */
    private val triedRenditions = ConcurrentHashMap.newKeySet<String>()

    /**
     * How many times each rendition has been thrown off disk for being
     * undecodable, so a clean slate stays a one-off.
     *
     * The refetch that follows a discard is not guaranteed to be any better —
     * a source can serve the same broken file twice — and without a bound the
     * two halves feed each other: refuse, delete, refetch, refuse, delete, on a
     * 250ms tick, spending the listener's data in a loop. One clean-slate retry
     * is enough for the case this exists for, which is an entry spliced from two
     * different encodings and unrecoverable only because nothing would ever
     * overwrite it.
     */
    private val discarded = ConcurrentHashMap<String, Int>()

    /**
     * Whole-track results measured while the models were not on disk yet: DSP
     * estimates only. Never persisted, and dropped — along with their copy in
     * [triedRenditions] — once [AutomixModels] reports them ready, so each
     * such track is measured again the next time it is asked for.
     */
    private val modelless = ModellessResults()

    private fun discardsOf(key: String): Int = discarded[key] ?: 0

    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "bitchord-smart-analysis").apply {
            isDaemon = true
            priority = Thread.NORM_PRIORITY
        }
    }

    /**
     * Restores get a lane of their own. Reading a stored result is a file read;
     * queued behind another track's whole-track pass it waited out that pass's
     * seconds of decoding, and the transition in between read the track as
     * unmeasured.
     */
    private val restoreExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "bitchord-smart-restore").apply {
            isDaemon = true
            priority = Thread.NORM_PRIORITY
        }
    }

    /**
     * What is known about [trackId] right now: never a computation, never a
     * block. Returns an empty analysis for anything not yet finished, which
     * [assessTransitionTier] reads as no evidence rather than as a failure.
     */
    fun analysisFor(trackId: String): TrackAnalysis {
        val cached = results[scoped(trackId)] ?: return TrackAnalysis(trackId = trackId)
        // Filed under the rendition-scoped id, handed out under the track's
        // own: the planner checks an analysis against the track it plans
        // (`analysisReadyForTrack`), and `video#premium` read as another song's,
        // so a measured track got the not-ready crossfade. A copy only under a
        // rendition, and a shallow one.
        return if (cached.trackId == trackId) cached else cached.copy(trackId = trackId)
    }

    /**
     * [trackId] as the analyser files it: scoped to the rendition the resolver
     * serves now, so each rendition keeps its own result (in memory and on
     * disk) and never reads another's. Applied once, at every public entry;
     * everything inside works on the scoped id. See
     * [AutomixAnalysisSource.rendition].
     */
    private fun scoped(trackId: String): String = AutomixAnalysisSource.scopedTrackId(trackId)

    /** Whether a pass for the already-[scoped] [id] is in flight. */
    private fun inFlight(id: String): Boolean = id in running

    /**
     * Looks [trackId] up on disk, once, off the playback thread.
     *
     * Deliberately not folded into [analysisFor], which is called several times
     * per tick from the playback thread and must never touch the filesystem.
     * The result lands in [results] a tick or two later, which is immaterial
     * against the seconds a real analysis takes — and against the alternative,
     * which is not having it at all.
     */
    private fun restoreOnce(trackId: String) {
        if (results.containsKey(trackId)) return
        // The set doubles as the once-guard: add() is true only for the first
        // caller, so a track with nothing stored is looked for once per session
        // rather than on every tick.
        if (!restoreAttempted.add(trackId)) return
        restoreExecutor.execute {
            val entry = store.loadEntry(trackId) ?: return@execute
            if (released) return@execute
            val stored = entry.analysis
            Log.d(TAG, "Restored analysis for $trackId: bpm=${stored.bpm} conf=${stored.beatConfidence}")
            restoreCopy(trackId, entry, rememberIfAbsent(trackId, stored))
        }
    }

    /**
     * [whole], keeping the opening grid of the provisional head result it
     * replaces when the whole-track pass found too few beats in the head
     * window to have one. Without this the measured head grid was lost for
     * the session and the incoming side could not be beatmatched.
     *
     * Only a grid measured on the same copy is carried over: grids from two
     * renditions are not interchangeable, even at one length.
     */
    private fun keepHeadGrid(trackId: String, whole: TrackAnalysis, measuredOn: String?): TrackAnalysis =
        withCarriedHead(
            whole,
            cachedHead = results[trackId],
            provisional = trackId in provisional,
            sameCopy = measuredOn != null && measuredCopies[trackId] == measuredOn,
        )

    /**
     * Remembers which copy a restored result was measured on, if it is the
     * result now cached. See [loopCopy].
     */
    private fun restoreCopy(trackId: String, entry: AnalysisStore.Entry, cached: TrackAnalysis) {
        if (cached !== entry.analysis) return
        entry.measuredOn?.let { measuredCopies.putIfAbsent(trackId, it) }
    }

    /** True once [trackId] has a result, including a failure. Nothing more will arrive. */
    fun isAnalysed(trackId: String): Boolean = results.containsKey(scoped(trackId))

    /**
     * True while a decode and inference for [trackId] is actually in flight.
     *
     * Distinct from "not analysed": a track waiting on bytes and a track being
     * worked on right now are the same absence of a result, and the difference
     * is the difference between something being wrong and something simply
     * taking the several seconds it takes.
     */
    fun isAnalysing(trackId: String): Boolean = scoped(trackId) in running

    /** True while [trackId]'s result is a head-only one the whole-track pass has yet to replace. */
    fun isProvisional(trackId: String): Boolean = scoped(trackId) in provisional

    /**
     * Queues [trackId] (playing at [uri]) for analysis if it is not already
     * done or in flight. Cheap to call repeatedly; callers re-request as
     * caching progresses.
     *
     * Runs in up to two passes, because waiting for a full cache is what kept
     * the *incoming* track of every transition unanalysed. A track only
     * finishes downloading once it is already playing, so the whole-track pass
     * lands in time to describe a track's own mix-out and never in time to
     * describe its entry — which is the half the listener hears at the moment
     * of the blend.
     *
     * So a track with enough of a head on disk gets [analyzeHead] first: beat
     * grid only, over the opening window, which is all the incoming side is
     * read for. That result is provisional and is replaced by the whole-track
     * [analyze] as soon as the remaining bytes arrive.
     *
     * None of that applies to a track playing off the device, which goes
     * straight to [analyze] on the first tick that reaches it — there is nothing
     * to wait for and nothing to escalate through. See [LocalAudioSource] for
     * why that needed saying at all.
     */
    fun request(trackId: String, uri: Uri, durationSeconds: Double) = requestScoped(scoped(trackId), uri, durationSeconds)

    private fun requestScoped(trackId: String, uri: Uri, durationSeconds: Double) {
        if (trackId.isBlank()) return
        // Before anything else this would spend: [analysisUriFor] alone can put
        // a catalogue match on the network for a track the party will never
        // mix. See [stopped].
        if (stopped) return
        if (trackId in running) return
        // Cheap enough for every tick: an empty-map check, then a StateFlow
        // read. Dropping only makes the tracks unmeasured; each is re-analysed
        // when it is next requested, so the usual demand limits apply.
        // Readiness, not the row's state: an intact pair a failed Delete left is
        // usable while the row still reports the Delete.
        // The lock only when something could go: results a model failed on in
        // the current generation stay, and must not cost a lock every tick.
        val outside = AutomixModels.readiness()
        if (outside.ready && modelless.hasDroppable(outside.generation)) {
            // Under the publish guard: a replacement published between the
            // removal and the provisional clear would lose its mark. The
            // generation is read again under it, so a model-failed result
            // published in a newer one is never swept with an older reading.
            synchronized(publishing) {
                val readiness = AutomixModels.readiness()
                if (readiness.ready) {
                    modelless.drop(
                        results, triedRenditions, measuredCopies, provisional, headAttempts, incompleteRetries,
                        generation = readiness.generation,
                    )
                }
            }
        }
        // A track measured in an earlier session costs nothing to restore, so
        // only the work below waits for the phone to cool. Queued before the
        // cache is even consulted, and before a source-backed track's catalogue
        // match, so a track measured in an earlier session short-circuits the
        // whole path rather than being re-earned from audio the cache may since
        // have evicted, or waiting on a lookup that is still out or has failed.
        restoreOnce(trackId)
        // Already measured, and not a head-only placeholder: nothing below
        // would replace it, so the catalogue search [analysisUriFor] can start
        // is not worth starting either.
        results[trackId]?.let { recorded ->
            // A result read off a fallback still lets the search run again
            // once its backoff ends; see [analysisUriFor].
            if (recorded.isUsable && trackId !in provisional) {
                if (sourceFallbackUris.containsKey(trackId)) analysisUriFor(trackId, uri)
                return
            }
        }
        if (overheated) return
        // Only the canonical YouTube rendition of this recording will do, not
        // the source substitute the player happens to be on: see
        // [chooseRendition]. Waiting on the live URI is what made analysis
        // arrive after the transition that needed it.
        val analysisUri = analysisUriFor(trackId, uri) ?: return

        // A track playing off the device is not a download in progress. Every
        // byte of it is already there, and none of those bytes are in the cache:
        // local URIs are routed past it rather than written into it a second
        // time. So everything below answers "nothing on disk" for a track that
        // is entirely on disk, and the head fetch that answer falls back to is a
        // no-op for anything without a YouTube id — which is why a local file
        // was never queued for analysis at all. See [LocalAudioSource].
        val local = LocalAudioSource.isLocal(analysisUri)

        // Complete *and* not already written off. A copy that decoded to
        // nothing is not a copy worth routing to: counting it as "fully cached"
        // sent this down the whole-track path on every tick with nothing left
        // for that path to read, and each of those empty passes was then
        // counted as a failed decode.
        //
        // Not asked of a local file, whose bytes the cache has never seen and
        // whose completeness is not a question: it is whole from the first tick.
        val complete = if (local) {
            emptyList()
        } else {
            cache.renditionsOf(analysisUri)
                .filter { readable(analysisUri, it, durationSeconds) }
                .filter { wholeEnough(it, durationSeconds) && !rejected(trackId, it.key) }
        }
        val usableComplete = local || complete.isNotEmpty()

        val recorded = results[trackId]
        // Two things are worth superseding, and nothing else is. A provisional
        // head result, because replacing it with the whole-track pass is the
        // entire point of it — and a recorded failure, but only once a copy of
        // the track nobody has read yet turns up. Re-deciding a failure against
        // the same renditions that produced it would just spend the decode
        // again for the same answer.
        //
        // A local file is its own single copy, keyed by URI — see [copyToRead] —
        // so a failure there is read once and stays read, which is correct: no
        // second copy of it is ever going to arrive.
        val untried = if (local) {
            uri.toString() !in triedRenditions
        } else {
            complete.any { it.key !in triedRenditions }
        }
        val supersedable = when {
            recorded == null -> false
            trackId in provisional -> usableComplete
            else -> !recorded.isUsable && untried
        }
        if (recorded != null && !supersedable) {
            // One exception to returning empty-handed. A provisional result is a
            // placeholder, not an answer — it says the opening decoded, not that
            // the track is measured — and the thing that supersedes it is bytes.
            // Without this nudge the byte escalation stops at whatever the first
            // successful head happened to cost, nothing else ever asks for the
            // rest, and a queued track reaches its own transition carrying an
            // entry-only estimate: no content end, no mix-out anchor, no vocal
            // mask, which is most of what the outgoing half of a blend reads.
            if (trackId in provisional && !usableComplete) cache.requestAnalysisHead(analysisUri)
            return
        }
        // The strike count belongs to the attempt that was given up on, not to
        // the track for the rest of the session; a reopened track starts level.
        if (recorded != null && !recorded.isUsable) shortDecodes.remove(trackId)
        // One head attempt per track: a partial container that will not parse
        // now is unlikely to parse ten ticks later, and retrying a decode every
        // 250ms would cost more than the analysis it is trying to bring
        // forward. Skipped entirely for a local file, which is `usableComplete`
        // from the first tick: the head pass exists to get ahead of a download,
        // and there is no download to get ahead of.
        // A borrowed recording (a source track's matched YouTube copy) is
        // measured only against a known length: with none, its head could be a
        // different cut, so the head pass waits until the track's duration is
        // known. Checked before anything is claimed or queued, so the wait costs
        // the tick nothing. See [borrowedHeadAllowed].
        if (!usableComplete && !borrowedHeadAllowed(analysisUri.toString(), uri.toString(), durationSeconds)) {
            cache.requestAnalysisHead(analysisUri)
            return
        }
        val headRendition = if (usableComplete) null else headWorthTrying(trackId, analysisUri, durationSeconds)
        if (!usableComplete && headRendition == null) {
            // Nothing on disk worth decoding, so ask for something. Every other
            // writer either fetches this track's opening too late to matter or
            // never fetches it at all — see [AudioCache.requestAnalysisHead],
            // which is a no-op after the first call and for anything that isn't
            // a YouTube-backed track.
            cache.requestAnalysisHead(analysisUri)
            return
        }
        if (!running.add(trackId)) return

        executor.execute {
            try {
                // Efficient mode yields to decoding and playback rather than
                // competing for a core. Thread count remains the speed knob.
                Process.setThreadPriority(
                    if (AppSettings.automixPerformanceMode.value == AutomixPerformanceMode.EFFICIENT) {
                        Process.THREAD_PRIORITY_BACKGROUND
                    } else {
                        Process.THREAD_PRIORITY_DEFAULT
                    },
                )
                // [restoreOnce] runs on its own lane, so a stored result for
                // this track may not have landed yet — the decision to get here
                // was taken a tick earlier, when it had not. The store is asked
                // directly (a miss is remembered, so it costs nothing twice).
                // Without this check a track measured in an earlier session is
                // restored and then immediately spends seven seconds
                // recomputing the identical numbers. A provisional result is
                // exempt: superseding one is the whole point of it.
                val landed = results[trackId] ?: store.loadEntry(trackId)?.let { entry ->
                    rememberIfAbsent(trackId, entry.analysis).also { restoreCopy(trackId, entry, it) }
                }
                if (landed != null && landed.isUsable && trackId !in provisional) {
                    // A restore made the queued head decode unnecessary: its
                    // claim was taken when it was queued, and nothing else would
                    // give the unchanged prefix back if the result is lost.
                    headRendition?.let { headAttempts.remove(attemptKey(trackId, it.key), it.cachedPrefix) }
                    return@execute
                }
                // The queue this task sat in is single-threaded, so a party
                // started while the track ahead of it was being measured. Every
                // task behind that one turns into this return, which drains the
                // backlog without needing to reach into the executor's queue.
                if (stopped) {
                    // Never reached the decoder: the head it claimed is still untried.
                    headRendition?.let { headAttempts.remove(attemptKey(trackId, it.key), it.cachedPrefix) }
                    return@execute
                }
                if (usableComplete) {
                    val outcome = analyze(trackId, analysisUri, durationSeconds)
                    val measuredOn = analysedCopies.remove(trackId)
                    // The copy travels inside the result, so no reader sees the
                    // new grid with the old copy's key or the other way round.
                    val whole = outcome.analysis?.let { keepHeadGrid(trackId, it, measuredOn) }
                        ?.copy(measuredOn = measuredOn)
                        ?.let { if (outcome.withoutModels && !outcome.keepsBeatMatch) it.withoutBeatMatch() else it }
                    if (whole != null) {
                        // The release check and the publish are one step that
                        // release() also takes, so nothing is published once it
                        // has cleared the state. The disk write stays outside, so
                        // a release on the main thread never waits on it.
                        val stored = synchronized(publishing) {
                        if (released) return@execute
                        if (measuredOn != null) measuredCopies[trackId] = measuredOn
                        headClaims.drop(trackId)
                        remember(trackId, whole)
                        shortDecodes.remove(trackId)
                        // A pass missing a window it ran out of memory on is an
                        // interim answer: kept as provisional, so a later tick
                        // measures the track again (twice at most), and never
                        // stored as complete.
                        // Measured off an address that is no longer the settled one
                        // (a fallback, with a YouTube match found while it ran):
                        // an interim answer too, superseded by the match's copy.
                        // Read under the same guard the match is recorded under.
                        val settled = sourceAnalysisUris[trackId]
                        val superseded = settled?.let { it != analysisUri } == true
                        if (superseded ||
                            (outcome.incomplete && incompleteRetries.merge(trackId, 1, Int::plus)!! <= MAX_INCOMPLETE_RETRIES)
                        ) {
                            provisional.add(trackId)
                        } else {
                            provisional.remove(trackId)
                        }
                        // Only the whole-track pass is persisted. A head result
                        // is missing everything past its window — the outro, the
                        // mix-out anchor, the energy curve — and storing one
                        // would freeze a deliberately partial answer in place of
                        // the complete one that supersedes it minutes later.
                        // Not a deliberately partial answer: see [WholeTrack.persist].
                        // Without the files: redone once they are ready. A model
                        // that failed on intact files: redone in the next model
                        // generation (a delete, a loss, a new download), not on
                        // every request in this one.
                        if (outcome.withoutModels) {
                            modelless.record(trackId, whole, measuredOn, outcome.failedIn)
                        } else {
                            modelless.forget(trackId)
                        }
                        // Not stored while it was measured off a fallback during a
                        // failed search's backoff: restored after a restart it
                        // would look settled, and the search would never run
                        // again. A confirmed no-match is settled and is stored.
                        // Nor once a match superseded it mid-pass: restored after a
                        // restart, either would look settled and stop the search
                        // (or skip the match) for good. See [persistableSourceResult].
                        val transientFallback = sourceFallbackUris[trackId]?.let { it == analysisUri } == true
                        whole.takeIf {
                            persistableSourceResult(outcome.persist, analysisUri, settled, transientFallback)
                        }
                        }
                        stored?.let { if (!released) store.save(trackId, it, measuredOn) }
                        restoreAttempted.add(trackId)
                    } else if (outcome.decodedShort &&
                        shortDecodes.merge(trackId, 1, Int::plus)!! >= MAX_SHORT_DECODE_ATTEMPTS
                    ) {
                        // Bounded, so a container that is genuinely truncated
                        // isn't re-decoded on every tick for the rest of the
                        // session. Any provisional head result already published
                        // stays: a partial analysis beats an empty one.
                        Log.w(TAG, "Giving up on $trackId after $MAX_SHORT_DECODE_ATTEMPTS short decodes")
                        if (trackId !in provisional) {
                            remember(
                                trackId,
                                TrackAnalysis(
                                    status = TrackAnalysis.STATUS_READY,
                                    trackId = trackId,
                                    duration = durationSeconds,
                                ),
                            )
                        }
                    }
                } else {
                    // Marked before it is published, so a reader on the playback
                    // thread can never see a provisional result that is not
                    // flagged as one.
                    // Read on both sides, as in [analyze]: a head measured
                    // without the beat model is a DSP estimate that must give
                    // way to a model pass on the same bytes once they arrive.
                    val modelsBefore = modelReadiness()
                    val opensBefore = modelOpenFailures.get()
                    val vocalOpensBefore = vocalOpenFailures.get()
                    val head = analyzeHead(trackId, analysisUri, durationSeconds, headRendition!!, playingUri = uri)
                    if (head != null) {
                        // Classified before the lock: it may read a model file
                        // that changed, and a playback request waits on the lock.
                        val models = passModels(modelsBefore, opensBefore, vocalOpensBefore)
                        // The beat model ran: a vocal failure alone keeps the grid's beat match.
                        val beatModel = models == PassModels.WITH || models == PassModels.VOCAL_FAILED
                        synchronized(publishing) {
                            if (released) return@execute
                            provisional.add(trackId)
                            measuredCopies[trackId] = headRendition.key
                            // The very object published, so the model-less record's
                            // identity check matches what the cache holds.
                            val published = head.copy(measuredOn = headRendition.key)
                                .let { if (beatModel) it else it.withoutBeatMatch() }
                            // Its claim, so an eviction can hand it back: see [forget].
                            headClaims.record(trackId, attemptKey(trackId, headRendition.key), headRendition.cachedPrefix)
                            remember(trackId, published)
                            // Redone once the models arrive when it ran without them;
                            // one a model failed on (to open or to run) in the next
                            // model generation, not on every request in this one.
                            when (models) {
                                PassModels.WITHOUT_FILES ->
                                    modelless.recordHead(trackId, published, headRendition.key, headRendition.cachedPrefix)
                                PassModels.MODEL_FAILED, PassModels.VOCAL_FAILED ->
                                    modelless.recordHead(
                                        trackId, published, headRendition.key, headRendition.cachedPrefix,
                                        // The generation the pass was classified in.
                                        failedIn = modelsBefore.generation,
                                    )
                                PassModels.WITH -> modelless.forget(trackId)
                            }
                        }
                    } else if (stopped) {
                        // Given up for the player (or a party), not failed: the
                        // same prefix gets another go once the decoder is free.
                        headAttempts.remove(attemptKey(trackId, headRendition.key), headRendition.cachedPrefix)
                    }
                }
            } catch (error: Throwable) {
                // Throwable, not Exception: decode leans on MediaCodec, and an
                // OOM or a codec-level Error uncaught on a pool thread that is
                // nobody's parent takes the whole app down for work whose
                // entire failure mode is meant to be "this track goes
                // unanalysed".
                Log.w(TAG, "Analysis of $trackId failed", error)
                // A failed head pass records nothing: the whole-track pass reads
                // a different, complete file and deserves its own attempt.
                // [headWorthTrying] has already made sure the head is not tried
                // twice, so this cannot spin.
                if (usableComplete) {
                    // Recorded as ready-but-empty so a track that cannot be
                    // analysed is not retried on every tick for the rest of the
                    // session.
                    remember(
                        trackId,
                        TrackAnalysis(
                            status = TrackAnalysis.STATUS_READY,
                            trackId = trackId,
                            duration = durationSeconds,
                        ),
                    )
                    provisional.remove(trackId)
                }
            } finally {
                running.remove(trackId)
                // Unpinned now: a result published while every resident was in
                // flight left the cache over its bound until the next write.
                results.trimTo(ANALYSIS_MEMORY_MAX, ::inFlight)
                // The session holds the model's arena and a parsed ONNX graph in native heap for
                // as long as it is open, which a backgrounded music player cannot justify between
                // transitions. Released the moment nothing is in flight; reloading costs under a
                // second against an analysis that already takes several.
                if (running.isEmpty()) {
                    tracker.release()
                    vocals.release()
                }
            }
        }
    }

    /**
     * Whether enough of [uri]'s head is on disk to be worth a decode, claiming
     * the attempt if so.
     *
     * The byte threshold is derived from the rendition's own average bitrate
     * where the duration is known, because "30 seconds of audio" is a wildly
     * different number of bytes at 96 kbps and at lossless.
     * [HEAD_BYTES_MARGIN] covers the container header and the fact that a
     * track's opening is rarely at its own average bitrate.
     *
     * Where the duration isn't known — which is the common case, since callers
     * request analysis before anything has read the container — the estimate is
     * unavailable and [MIN_HEAD_BYTES] stands in. That is about 30 s of a
     * typical stream but only a few seconds of lossless, so a single attempt
     * gated on it would be spent on too little audio for exactly the tracks
     * that carry the most bytes per second.
     *
     * Hence retrying on growth rather than attempting once: an attempt is
     * allowed again only when the cached prefix has [HEAD_RETRY_GROWTH]-fold
     * grown since the last one. A track therefore gets a handful of tries
     * spread across its download instead of either one try or one per tick.
     */
    private fun headWorthTrying(
        trackId: String,
        uri: Uri,
        durationSeconds: Double,
    ): AudioCache.Rendition? {
        // Across every rendition of the recording, not just the one the player
        // happens to be on. The same track can be part-downloaded under a
        // sibling cache key, and the live URI's own copy is frequently the one
        // holding nothing — a track that reported six megabytes cached twenty
        // minutes earlier reported zero here, because the question was being
        // asked of the wrong copy of it.
        val candidate = cache.renditionsOf(uri)
            .filter { readable(uri, it, durationSeconds) }
            .filter { it.cachedPrefix > 0L && !rejected(trackId, it.key) }
            // The growth guard, applied as a filter rather than to the winner.
            // Applied afterwards it did not skip a copy, it ended the search: the
            // single best candidate was chosen, refused for not having grown, and
            // the second-best — frequently the one that would have worked — was
            // never reached. A track therefore got exactly one head attempt ever,
            // against whichever copy of it happened to rank highest at the time.
            .filter { rendition ->
                val previous = headAttempts[attemptKey(trackId, rendition.key)] ?: return@filter true
                rendition.cachedPrefix >= previous * HEAD_RETRY_GROWTH
            }
            // Most *audio*, not most bytes: renditions differ in bitrate, so the
            // largest prefix is not necessarily the longest playable head.
            .maxByOrNull { headSecondsOf(it, durationSeconds) }
            ?: return null

        val prefix = candidate.cachedPrefix
        val total = candidate.contentLength
        val needed = if (durationSeconds.isFinite() && durationSeconds > MIN_HEAD_SECONDS && total > 0) {
            val bytesPerSecond = total / durationSeconds
            // Sized to [MIN_HEAD_SECONDS] — the shortest decode [analyzeHead]
            // will accept — not to the model's full window. Gating on the full
            // window meant demanding two and a half times the input the analysis
            // would actually settle for: a lossless rendition needs nine
            // megabytes on disk for thirty seconds of audio, and a track sitting
            // at six was refused outright despite holding twice what was needed
            // to produce a result. Whatever *is* cached still gets decoded — the
            // read simply runs out — so a larger prefix is used when there is
            // one, and [HEAD_RETRY_GROWTH] comes back for a better look as the
            // rest arrives.
            (MIN_HEAD_SECONDS * bytesPerSecond * HEAD_BYTES_MARGIN).toLong()
                .coerceAtLeast(MIN_HEAD_BYTES)
                .coerceAtMost(total)
        } else {
            MIN_HEAD_BYTES
        }
        if (prefix < needed) {
            // Once per track, not per tick: a head pass that never fires is
            // invisible otherwise, which is exactly how the first version of
            // this shipped doing nothing at all.
            if (headSkipLogged.add("$trackId@${candidate.key}")) {
                Log.d(
                    TAG,
                    "Head pass for $trackId waiting: ${prefix / 1024}kB cached of " +
                        "${needed / 1024}kB needed (rendition ${candidate.key})",
                )
            }
            return null
        }

        headAttempts[attemptKey(trackId, candidate.key)] = prefix
        return candidate
    }

    /**
     * Roughly how many seconds of audio a rendition's cached prefix holds.
     *
     * The ranking this feeds used to be `cachedPrefix / contentLength`, which
     * answers zero whenever the length is unknown — and the length is unknown
     * for precisely the entry that matters most, the head
     * [AudioCache.requestAnalysisHead] just fetched, because a bounded request
     * gets a bounded answer. A megabyte of freshly downloaded opening therefore
     * scored below a sibling holding eight unusable kilobytes, and the analyzer
     * spent its one attempt on the wrong copy.
     *
     * [ASSUMED_BYTES_PER_SECOND] stands in where the length still isn't known.
     * It only has to be the right order of magnitude: this decides which copy to
     * read first, not whether the result is trusted.
     */
    private fun headSecondsOf(rendition: AudioCache.Rendition, durationSeconds: Double): Double =
        if (rendition.contentLength > 0 && durationSeconds.isFinite() && durationSeconds > 0) {
            rendition.cachedPrefix * durationSeconds / rendition.contentLength
        } else {
            rendition.cachedPrefix / ASSUMED_BYTES_PER_SECOND
        }

    /**
     * The opening window only: a beat grid, and nothing that would need the rest
     * of the file.
     *
     * Runs [TrackFeatures] over the head, but copies across only the fields
     * that describe an *entry*: where the file starts making sound, the pickup,
     * the end of the intro, and the mix-in candidates. Those are all measured
     * within the opening seconds, so a head-only pass measures them exactly as
     * a whole-track pass would.
     *
     * Everything that describes the rest of the track is dropped on the floor —
     * content end, outro, mix-out anchors, the energy curve. Over a 30 s head
     * that pass does not fail, it answers confidently about a track that is
     * mostly missing, and the planner has no way to tell the difference. Left at
     * their defaults they read as "no evidence": [contentEndTime] falls back to
     * the real duration and the mix-out list ranks as empty.
     *
     * The energy curve is dropped for the same reason even though it is
     * genuinely measured here: the policy indexes the vocal mask against it and
     * counts audible seconds from it, and a curve that stops at 30 s would have
     * this track's *outgoing* half scored against a window it does not cover.
     * A vocal mask therefore cannot come from this pass either, and waits for
     * the whole-track one.
     */
    private fun analyzeHead(
        trackId: String,
        uri: Uri,
        durationSeconds: Double,
        rendition: AudioCache.Rendition,
        playingUri: Uri = uri,
    ): TrackAnalysis? {
        fun openSource(): MediaDataSource? = cache.renditionDataSource(uri, rendition)

        // Same guard the whole-track pass applies, for the same reason: a
        // sibling rendition can be a different cut, and a beat grid borrowed
        // across that would put every anchor seconds out. Skipped for the
        // player's own copy, which is the track by definition. A header that
        // will not parse yet is not held against the rendition — more bytes may
        // well fix it — but a length that genuinely disagrees is.
        val expected = durationSeconds.takeIf { it.isFinite() && it > 0 }
        // The analyser's own copy — the head its fetch is filling — is not a
        // sibling: a header that will not parse yet is no reason to skip it,
        // and the one head attempt it gets would otherwise be spent here.
        // A length that is readable and disagrees still turns it away.
        // The analyser's own copy of the recording that plays, not of a matched
        // one: a source track's matched YouTube copy is a borrowed recording,
        // and decoding it with no readable duration would publish a grid for a
        // cut nobody checked.
        val ownCopy = uri == playingUri && uri.getQueryParameter("v")
            ?.let { rendition.key == AutomixAnalysisSource.analysisCacheKey(it) } == true
        // Exempt only the player's own copy, decided from the address that
        // plays, not the matched analysis address: a matched YouTube copy of a
        // source track is a borrowed one, can be seconds longer (the matcher
        // allows 30), and is held to the same length check the whole-track
        // pass applies to it.
        if (expected != null && (uri != playingUri || rendition.key != cache.cacheKeyOf(uri))) {
            val length = openSource()?.use(AudioDecoder::containerDurationSeconds)
            if ((length == null || length <= 0) && ownCopy) {
                Log.d(TAG, "Head rendition ${rendition.key} for $trackId has no readable duration yet; decoding anyway")
            } else if (length == null || length <= 0) {
                // Logged rather than returned quietly. This is the likeliest way
                // for a head pass to do nothing — a partial container the
                // extractor will not read a duration out of — and while it was
                // silent the whole path looked like it had never run.
                Log.d(TAG, "Head rendition ${rendition.key} for $trackId has no readable duration yet")
                return null
            }
            if (length != null && length > 0 && abs(length - expected) > RENDITION_DURATION_TOLERANCE) {
                Log.d(
                    TAG,
                    "Head rendition ${rendition.key} rejected for $trackId: " +
                        "${"%.1f".format(Locale.ROOT, length)}s against ${"%.1f".format(Locale.ROOT, expected)}s expected",
                )
                wrongLength.add("$trackId|${rendition.key}")
                return null
            }
        }

        val window = BeatTracker.WINDOW_SECONDS
        val abort = AbortLatch { stopped }
        val head = region(::openSource, 0.0, window, features = null, deriveFeatures = true, abort = abort::poll)
        // An abandoned decode comes back the same way a broken one does, and
        // only one of the two is worth a warning: see [stopped]. Latched, since
        // [stopped] can clear before the caller reads it, and then the head
        // claim stayed taken for a prefix that was never actually decoded. It is
        // released here, so the same prefix gets another go once the decoder is
        // free.
        if (abort.tripped) {
            headAttempts.remove(attemptKey(trackId, rendition.key), rendition.cachedPrefix)
            return null
        }
        if (head == null) {
            Log.d(TAG, "Head pass for $trackId could not decode rendition ${rendition.key}")
            return null
        }
        // What was decoded, not what was asked for: the source stops where the
        // cache does. A tempo read off a few seconds is not a weaker measurement
        // than one read off thirty, it is a different and much more credulous
        // one, and the planner cannot see the difference — so it is refused here
        // and the next attempt gets more of the file.
        if (head.seconds < MIN_HEAD_SECONDS) {
            Log.d(TAG, "Head pass for $trackId decoded only ${"%.1f".format(Locale.ROOT, head.seconds)}s; too short")
            return null
        }
        val grid = head.grid
        val entry = head.features
        if (grid == null && entry == null) {
            Log.d(TAG, "Head pass for $trackId produced nothing usable")
            return null
        }

        Log.d(
            TAG,
            "Analysed head of $trackId: bpm=${grid?.bpm ?: entry?.bpm} " +
                "conf=${grid?.beatConfidence ?: entry?.beatConfidence} " +
                "audibleStart=${entry?.audibleStartTime} pickup=${entry?.pickupTime} " +
                "introEnd=${entry?.introEndTime} mixInCandidates=${entry?.mixInCandidates?.size ?: 0} " +
                "over ${"%.1f".format(Locale.ROOT, head.seconds)}s",
        )

        return TrackAnalysis(
            status = TrackAnalysis.STATUS_READY,
            trackId = trackId,
            duration = durationSeconds,
            bpm = grid?.bpm ?: entry?.bpm ?: 0.0,
            beatInterval = grid?.beatInterval ?: entry?.beatInterval ?: 0.0,
            beatConfidence = grid?.beatConfidence ?: entry?.beatConfidence ?: 0.0,
            downbeats = grid?.downbeats ?: entry?.downbeats.orEmpty(),
            firstBeat = grid?.firstBeat ?: entry?.firstBeat ?: 0.0,
            key = entry?.key.orEmpty(),
            keyConfidence = entry?.keyConfidence ?: 0.0,
            audibleStartTime = entry?.audibleStartTime,
            pickupTime = entry?.pickupTime,
            introEndTime = entry?.introEndTime ?: 0.0,
            mixInTime = entry?.mixInTime ?: 0.0,
            mixInCandidates = entry?.mixInCandidates.orEmpty(),
            headBeats = grid?.let { BeatSide(it.beats, it.downbeats, it.bpm, it.beatConfidence) },
        )
    }

    /**
     * Picks which rendition of [uri]'s recording to analyse: the lightest one
     * that is both complete and the same cut as the track being played.
     *
     * A recording can be on disk two or three times over — the Opus stream
     * YouTube served, a substituted source's copy, a later quality upgrade — and
     * they hold the same music, so an analysis of any of them describes all of
     * them. Analysing the smallest is not merely cheaper: it is the one that
     * finished downloading first, and a lossless upgrade can take most of a
     * track's play time to arrive. Waiting for it is why analysis was landing
     * seconds *after* the transition it was meant to inform.
     *
     * The duration check is what makes the sharing safe. A `#alt` rendition
     * comes from an entirely different source and may be a different cut —
     * a radio edit, a version with a longer intro — and a beat grid borrowed
     * across that difference would put every downbeat and both mix anchors
     * seconds out. Comparing container durations catches exactly that, and
     * costs a header parse per candidate.
     */
    /**
     * Whether the analyser may read [rendition] for [uri]. A canonical YouTube
     * copy always — judged by the entry's recorded origin as well as its key,
     * since the player's plain entry can hold a pinned substitute's bytes; the
     * analysis round's substitute fallback only when the track's length is
     * known, so the duration check that catches a different cut of the song
     * can run on it. See [AutomixAnalysisSource.isAnalysisRendition].
     */
    private fun readable(uri: Uri, rendition: AudioCache.Rendition, durationSeconds: Double): Boolean {
        val videoId = uri.getQueryParameter("v")
        val key = rendition.key
        if (AutomixAnalysisSource.isCanonicalYouTubeRendition(videoId, key, rendition.servedByYouTube)) return true
        return durationSeconds.isFinite() && durationSeconds > 0 &&
            AutomixAnalysisSource.isAnalysisSubstitute(videoId, key)
    }

    private fun chooseRendition(
        trackId: String,
        uri: Uri,
        durationSeconds: Double,
    ): AudioCache.Rendition? {
        val complete = cache.renditionsOf(uri)
            .filter { readable(uri, it, durationSeconds) }
            .filter { wholeEnough(it, durationSeconds) && !rejected(trackId, it.key) }
            // A canonical copy before the analysis round's substitute, however
            // light the substitute is; the sort is stable, so size order holds
            // within each.
            .sortedBy { AutomixAnalysisSource.isAnalysisSubstitute(uri.getQueryParameter("v"), it.key) }
            // Renditions already read go last, ahead of every other order: a
            // failed analysis is reopened for a copy nobody has read yet, and
            // choosing the one that already failed spent the pass on the same
            // answer while the new copy stayed unread. Stable, so the orders
            // above hold within each half.
            .sortedBy { it.key in triedRenditions }
        if (complete.isEmpty()) return null

        val expected = durationSeconds.takeIf { it.isFinite() && it > 0 }
        // Without a length to check a sibling against, sharing would be a guess,
        // so only the rendition actually being played can be trusted.
        if (expected == null) {
            val own = cache.cacheKeyOf(uri)
            complete.firstOrNull { it.key == own }?.let { return it }
            // Nothing to cross-check against — but one copy is not ambiguous
            // either, and refusing it outright is a dead end rather than a
            // safeguard. [cacheKeyOf] answers with whichever rendition the key
            // factory resolves to *now*, which with substitution on is the `#alt`
            // entry; the copy actually on disk is routinely the plain one, so
            // this asked for a rendition that did not exist and returned null on
            // every tick, silently, for as long as the track stayed queued.
            //
            // The risk the duration check exists to catch is borrowing a beat
            // grid across two different cuts of a song. That needs two copies to
            // choose wrongly between. With exactly one there is no choice being
            // made, and the worst case degrades from "never analysed" to "a grid
            // measured off the only audio we have".
            return complete.singleOrNull()?.also {
                Log.d(
                    TAG,
                    "Analysing $trackId from its only cached rendition ${it.key}; " +
                        "no duration to check it against",
                )
            }
        }

        for (candidate in complete) {
            val length = cache.renditionDataSource(uri, candidate)
                .use(AudioDecoder::containerDurationSeconds)
            if (length == null || length <= 0) {
                // A complete candidate gets no more bytes to make its header
                // readable, so it is remembered for the reason below. A long
                // track's head-and-tail copy (see [wholeEnough]) is not
                // complete, and is only skipped: the rest of it may still come.
                if (candidate.isComplete) badRenditions.add(candidate.key)
                continue
            }
            if (abs(length - expected) > RENDITION_DURATION_TOLERANCE) {
                Log.d(
                    TAG,
                    "Rendition ${candidate.key} rejected for $trackId: " +
                        "${"%.1f".format(Locale.ROOT, length)}s against ${"%.1f".format(Locale.ROOT, expected)}s expected",
                )
                // Remembered, as the head pass remembers its own rejections. A
                // cut that is the wrong length now is the wrong length on the
                // next tick too, and while it counted as complete [request]
                // queued a pass on every one of them — reopening and parsing the
                // same file four times a second for as long as the track played.
                // For this track only: see [wrongLength].
                wrongLength.add("$trackId|${candidate.key}")
                continue
            }
            if (candidate.key != cache.cacheKeyOf(uri)) {
                Log.d(
                    TAG,
                    "Analysing $trackId from lighter rendition ${candidate.key} " +
                        "(${candidate.contentLength / 1024}kB)",
                )
            }
            return candidate
        }
        return null
    }

    /**
     * Where a whole-track pass reads its audio from, and the identity the retry
     * bookkeeping keys off.
     *
     * Two kinds of copy exist and they are not interchangeable. A **cached
     * rendition** is one of several copies of a streamed recording: chosen
     * between by [chooseRendition], cross-checked for being the same cut, and —
     * when it turns out undecodable — thrown off disk so a clean one can replace
     * it. A **local file** is the track itself: exactly one of it, complete from
     * the moment it exists, nothing to choose between, and not ours to delete.
     *
     * [rendition] is what tells the two apart. Null means the audio is a file on
     * the device, which is why the blame-and-discard half of [structure] is
     * conditional on it rather than on a flag.
     */
    private class Copy(
        val key: String,
        val rendition: AudioCache.Rendition?,
        val open: () -> MediaDataSource?,
    )

    /**
     * Which copy of [trackId]'s audio to read, or null when there isn't a usable
     * one yet.
     *
     * A local URI short-circuits the entire rendition search: none of what that
     * search decides between applies to a file the user already has, and asking
     * the cache about one only ever produced the empty answer that kept Automix
     * from analysing local tracks at all. The URI stands in as the cache key,
     * which is what [request]'s `untried` check reads so a file that will not
     * decode is not re-decoded on every tick for the rest of the session.
     */
    private fun copyToRead(trackId: String, uri: Uri, durationSeconds: Double): Copy? {
        if (LocalAudioSource.isLocal(uri)) {
            return Copy(key = uri.toString(), rendition = null) { LocalAudioSource.open(resolver, uri) }
        }
        val rendition = chooseRendition(trackId, uri, durationSeconds) ?: return null
        return Copy(key = rendition.key, rendition = rendition) { cache.renditionDataSource(uri, rendition) }
    }

    /**
     * Source-backed playback URIs (JioSaavn, module/lossless, etc.) carry the
     * same title/artist/runtime matching hints as a YouTube item. Resolve that
     * identity once, then keep playback on its original URI while analysis
     * fills and reads the separately pinned YouTube Opus entry.
     *
     * A recording with no YouTube match is measured on its own audio, read
     * through the analyser's own light copy of it (see
     * [AudioCache.requestAnalysisHead]), rather than left unmeasured for the
     * session: every track is analysed. So is one whose search keeps failing,
     * after [SOURCE_SEARCH_ATTEMPTS] tries.
     */
    private fun analysisUriFor(trackId: String, playbackUri: Uri): Uri? {
        if (playbackUri.getQueryParameter("v") != null || playbackUri.authority != "source") return playbackUri
        // Settled answers: a YouTube match, or a confirmed no-match (the source's
        // own audio). A fallback taken after failed searches is not one: it is
        // read meanwhile, and the search is asked again once its backoff ends.
        sourceAnalysisUris[trackId]?.let { return it }
        val fallback = sourceFallbackUris[trackId]
        if (trackId in sourceResolutionAttempted) return fallback
        sourceResolutionRetryAt[trackId]?.let { if (SystemClock.elapsedRealtime() < it) return fallback }
        if (!sourceResolutions.add(trackId)) return fallback
        // Checked again now the claim is held: a search finishing between the
        // checks above and the claim has recorded its answer (or its backoff)
        // and let go, and starting another would ask the catalogue twice.
        sourceAnalysisUris[trackId]?.let { found ->
            sourceResolutions.remove(trackId)
            return found
        }
        val retryAt = sourceResolutionRetryAt[trackId]
        if (trackId in sourceResolutionAttempted || (retryAt != null && SystemClock.elapsedRealtime() < retryAt)) {
            sourceResolutions.remove(trackId)
            return fallback
        }
        val target = SourceResolver.targetIn(playbackUri)
        sourceResolutionScope.launch {
            // Only a search that answered counts as an attempt. One that failed
            // (offline, a refused request) is tried again later, backing off.
            var answered = false
            try {
                val match = findYouTubeMatch(target)
                answered = true
                if (match != null) {
                    // Under the publish guard: a fallback pass publishing at the
                    // same moment sees the match and stays provisional.
                    synchronized(publishing) {
                        sourceAnalysisUris[trackId] = Uri.parse(AutomixAnalysisSource.opusUri(match.videoId))
                        // A result measured on the fallback meanwhile is an interim
                        // one now: superseded by the match's copy once it is whole.
                        if (sourceFallbackUris.remove(trackId) != null && results[trackId] != null) provisional.add(trackId)
                    }
                    Log.d(TAG, "Automix analysis for $trackId will use YouTube Opus ${match.videoId}")
                } else {
                    sourceAnalysisUris[trackId] = playbackUri
                    Log.d(TAG, "No YouTube match for $trackId; analysing its own audio")
                }
            } catch (error: Throwable) {
                if (error is CancellationException) throw error
                Log.d(TAG, "YouTube match failed for Automix analysis of $trackId: ${error.message}")
            } finally {
                if (answered) {
                    sourceResolutionAttempted.add(trackId)
                    sourceResolutionFailures.remove(trackId)
                    sourceResolutionRetryAt.remove(trackId)
                } else {
                    val failures = sourceResolutionFailures.merge(trackId, 1, Int::plus)!!
                    if (failures >= SOURCE_SEARCH_ATTEMPTS) {
                        // Still asked for later; measured on its own audio meanwhile.
                        sourceFallbackUris.putIfAbsent(trackId, playbackUri)
                    }
                    val delayMs = (SOURCE_RETRY_BASE_MS shl (failures - 1).coerceAtMost(5))
                    sourceResolutionRetryAt[trackId] = SystemClock.elapsedRealtime() + delayMs
                }
                sourceResolutions.remove(trackId)
            }
        }
        return fallback
    }

    private suspend fun findYouTubeMatch(target: TrackMatcher.Target): com.music.bitchord.data.model.Song? {
        if (target.title.isBlank()) return null
        for (query in TrackMatcher.queries(target)) {
            // A failed search throws, so the caller can tell it from "no match".
            val candidates = YtMusicRepository.search(query, SearchFilter.SONGS)
                .getOrThrow()
                .filterIsInstance<SearchResult.Track>()
                .map { it.song }
            // Another artist's same-title upload would be measured as this track.
            TrackMatcher.bestSharingArtist(candidates, target)?.let { return it }
        }
        return null
    }

    /**
     * What a whole-track pass came back with.
     *
     * [decodedShort] is the difference between "this copy is broken, strike it"
     * and "there was no copy to read", which the caller counts very differently:
     * three strikes writes a track off for the session. Conflating the two spent
     * all three in 922ms on a track whose only complete copy had just been
     * rejected — the following two attempts decoded nothing because there was
     * nothing left to decode, and were counted as though they had tried.
     */
    private class WholeTrack(
        val analysis: TrackAnalysis?,
        val decodedShort: Boolean = false,
        /**
         * False for an answer that is deliberately less than a whole-track one
         * — see [Structural.outOfMemory] — and must not be frozen in the store
         * in place of the complete answer a later session can still get.
         */
        val persist: Boolean = true,
        /**
         * Pass 2 ran without the models on disk, so the grid and vocal mask are
         * DSP estimates. Never persisted; see [modelless].
         */
        val withoutModels: Boolean = false,
        /**
         * With [withoutModels]: the files were missing or changed, so it is redone
         * as soon as they are ready. Not when a model failed to open or run on
         * intact files, which would only fail again on every request.
         */
        val redoWhenReady: Boolean = false,
        /**
         * A model failed on intact files: the generation the pass was classified
         * in (not the one when it is published, which a new pair may have moved).
         */
        val failedIn: Int? = null,
        /** With [withoutModels]: only the vocal model failed, so the beat model's grid keeps its beat match. */
        val keepsBeatMatch: Boolean = false,
        /** A window of the model pass ran out of memory: the result lacks what it would have measured. */
        val incomplete: Boolean = false,
    )

    /**
     * What Pass 1 came back with.
     *
     * [decodedShort] has to survive the return rather than collapsing into a null [features]: it is
     * the same distinction [WholeTrack.decodedShort] draws, between a broken copy and no copy, and
     * only one of the two is a strike.
     */
    private class Structural(
        val features: TrackFeatures.Features?,
        val decodedShort: Boolean = false,
        /**
         * Pass 1 ran out of heap. Not a broken copy and not a strike: the bytes
         * are fine and the phone was short of memory, so the track is measured
         * the way one over [MAX_WHOLE_TRACK_SECONDS] is — head and tail only —
         * rather than written off with nothing.
         */
        val outOfMemory: Boolean = false,
        /**
         * The decode stopped because its abort poll said so. Recorded where it
         * happened rather than read back off [stopped] afterwards: that is a
         * clock check, and a hold that ran out during codec cleanup made an
         * aborted decode read as an unreadable copy and stored it as one.
         */
        val aborted: Boolean = false,
    )

    /**
     * Decodes the whole track and reduces it to DSP features.
     *
     * A method rather than a block in [analyze] for a reason that is about memory, not tidiness —
     * see the call site. Everything it decodes is dead by the time it returns, and returning is
     * what makes that true of the heap as well as of the program.
     */
    private fun structure(
        trackId: String,
        uri: Uri,
        copy: Copy,
        effectiveDuration: Double,
    ): Structural = try {
        structureOf(trackId, uri, copy, effectiveDuration)
    } catch (error: OutOfMemoryError) {
        // Caught here, around Pass 1 alone, rather than by the pool thread's
        // catch-all: that one writes the track off as ready-but-empty for the
        // session, for a track whose only fault was arriving while the heap was
        // full. Everything Pass 1 allocated is unreachable once this frame is
        // gone, so Pass 2's windows still have room.
        Log.w(TAG, "Pass 1 of $trackId ran out of memory; measuring head and tail only", error)
        Structural(null, outOfMemory = true)
    }

    private fun structureOf(
        trackId: String,
        uri: Uri,
        copy: Copy,
        effectiveDuration: Double,
    ): Structural {
        // Resampled to the analyser's rate as it decodes rather than after: the
        // track is never held at the container's own rate, which for a long or
        // hi-res file was a single buffer bigger than the heap could give. See
        // [AudioDecoder.decodeRegionResampled].
        var aborted = false
        val decoded = copy.open()?.use {
            AudioDecoder.decodeRegionResampled(
                it,
                0.0,
                effectiveDuration,
                outputRate = TrackFeatures.sampleRate.toInt(),
                resample = TrackFeatures::resample,
            ) { stopped.also { stop -> if (stop) aborted = true } }
        } ?: return Structural(null, aborted = aborted)
        val (pcm, _) = decoded

        // A decode that stops early is indistinguishable, downstream, from a
        // track that simply goes quiet: [TrackFeatures] is handed the
        // container's full duration alongside a short buffer, reads the
        // difference as trailing silence, and puts the mix-out anchor where the
        // bytes ran out. Nothing about the result looks wrong — it is a complete
        // analysis with a plausible contentEnd — and the audible symptom is the
        // track being faded out minutes early. Refused outright rather than
        // published, because a missing analysis degrades to a plain crossfade
        // while a confidently wrong one does not degrade at all.
        val decodedSeconds = if (pcm.sampleRate > 0) pcm.samples.size / pcm.sampleRate else 0.0
        if (decodedSeconds < effectiveDuration * MIN_DECODED_FRACTION) {
            Log.w(
                TAG,
                "Analysis of $trackId refused: ${copy.key} decoded " +
                    "${"%.1f".format(Locale.ROOT, decodedSeconds)}s of a " +
                    "${"%.1f".format(Locale.ROOT, effectiveDuration)}s " +
                    // The two causes are different enough to be worth naming. A
                    // cached rendition stops at the first hole read-ahead left in
                    // it; a file on the device has no holes, so a short decode
                    // there means the container itself is truncated or damaged.
                    if (copy.rendition != null) "container — cached with holes?" else "container — truncated file?",
            )
            // Both halves of this are about *renditions*, so both are conditional
            // on there being one. A local file has no sibling copy to be routed to
            // instead and is not ours to delete either way; the three-strike count
            // in [request] is the whole bound there, and it is enough, because a
            // file on disk that decodes short will decode short again.
            copy.rendition?.let { rendition ->
                // Remembered, so the retry reaches for a *different* rendition. This
                // is the whole reason the lightest one is only a preference: a
                // rendition the cache index calls complete can still decode short if
                // it was written badly, and without this the retries would pick the
                // same broken copy three times over and give up on a track whose
                // heavier rendition would have analysed perfectly well.
                badRenditions.add(rendition.key)
                // And thrown off disk, not merely remembered. A file the cache calls
                // complete and the decoder gives up on partway is not going to
                // improve: nothing else will ever write to it, because as far as the
                // cache is concerned it is finished. Remembering it only helps for as
                // long as this process lives — a restart clears the set, the same
                // bytes are read again, and the same seconds are spent reaching the
                // same conclusion. Deleting it is what lets a clean copy be fetched.
                // Skipped for whatever the player is reading from; see
                // [AudioCache.discardBadRendition].
                if (rendition.isComplete && discardsOf(rendition.key) < MAX_RENDITION_DISCARDS &&
                    cache.discardBadRendition(uri, rendition.key)
                ) {
                    // Every memory of that copy goes with the bytes. Deleting the
                    // file and then still refusing its key is the worst of both: the
                    // clean copy [AudioCache.requestAnalysisHead] fetches in its place
                    // is filtered straight back out by [badRenditions], the track is
                    // written off for the session anyway, and the download was spent
                    // on nothing. The strike count goes too — the next attempt reads
                    // genuinely different bytes, so it starts level.
                    discarded.merge(rendition.key, 1, Int::plus)
                    badRenditions.remove(rendition.key)
                    triedRenditions.remove(rendition.key)
                    shortDecodes.remove(trackId)
                }
            }
            return Structural(null, decodedShort = true)
        }

        // Already at the analyser's rate, or within a hertz of it, which is
        // what the resample used to be skipped for too.
        return Structural(TrackFeatures.analyze(pcm.samples, effectiveDuration))
    }

    /**
     * The whole-track pass. A null [WholeTrack.analysis] means "not now, try
     * again"; see the short-decode guard below, which is the one condition that
     * produces a confident-looking analysis that is wrong by minutes rather than
     * merely absent, and the only one that counts as a strike.
     */
    private fun analyze(trackId: String, uri: Uri, durationSeconds: Double): WholeTrack {
        val copy = copyToRead(trackId, uri, durationSeconds) ?: return WholeTrack(null)
        // Recorded before the outcome is known, because what this gates is
        // whether a *written-off* track is worth reopening, and the answer is
        // only ever "yes" for a copy that has not been read yet. Recording it on
        // success alone would leave a failure looking permanently reopenable and
        // re-decode the same file on every tick.
        triedRenditions.add(copy.key)
        analysedCopies[trackId] = copy.key
        val openSource = copy.open
        // Given up for the player or a party, not failed: the copy has not
        // really been read, so it stays one that can reopen a written-off track.
        fun interrupted(): WholeTrack {
            triedRenditions.remove(copy.key)
            return WholeTrack(null)
        }

        var effectiveDuration = durationSeconds
        if (!effectiveDuration.isFinite() || effectiveDuration <= 0) {
            effectiveDuration = openSource()?.use(AudioDecoder::containerDurationSeconds) ?: 0.0
        }
        if (effectiveDuration <= 0) {
            Log.d(TAG, "Skipping $trackId: ${copy.key} has no readable duration")
            return WholeTrack(empty(trackId, 0.0))
        }

        // Pass 1 (Phase 1, DSP-only): the analyzer needs the whole track — the energy curve,
        // phrase structure and mix-out anchor all read the tail, not just a window of it — at its
        // own low sample rate, so this is a much smaller decode than a full-rate pass would be.
        //
        // In a frame of its own, and handing back only the features, because of what it allocates
        // to get them: the whole track at the analyser's rate (2.6 MB a minute; it is resampled as
        // it decodes, so it is never held at the container's own rate). It is not touched again
        // after this line, but a local holding it stays reachable to the end of the method, and
        // the rest of the method is Pass 2 — the most allocation-heavy part of the analysis.
        // Returning is what releases it — a `val` cannot be nulled, and a narrower scope alone
        // does not make ART treat one as dead.
        //
        // Not for a track over [MAX_WHOLE_TRACK_SECONDS]: an hour-long mix is still 160 MB at the
        // analyser's rate, more than many heaps allow altogether. Such a track is measured head and
        // tail only, which is what a transition reads anyway.
        val wholeTrack = effectiveDuration <= MAX_WHOLE_TRACK_SECONDS
        val structural = if (wholeTrack) {
            structure(trackId, uri, copy, effectiveDuration)
        } else {
            Log.i(TAG, "Not analysing $trackId whole: ${"%.0f".format(Locale.ROOT, effectiveDuration)}s is over the ${MAX_WHOLE_TRACK_SECONDS}s cap")
            Structural(null)
        }
        // A party started while Pass 1 was decoding. Dropped as "no result"
        // rather than as a failure — the track was never measured, so nothing
        // should be recorded against it and nothing should stop it being
        // measured properly once the party ends.
        //
        // Read *before* the two lines below, not after, because an abort comes
        // back from [structure] as a decode that produced nothing, and that is
        // exactly what those lines write a permanent "cannot be analysed" for.
        if (stopped || structural.aborted) return interrupted()
        if (structural.decodedShort) return WholeTrack(null, decodedShort = true)
        val outOfMemory = structural.outOfMemory
        // A track over the cap, or one Pass 1 ran out of memory on, has no
        // features: the windows below are read without them, the way the head
        // pass reads them. Any other missing features mean an unreadable copy.
        val features = structural.features
        if (features == null && wholeTrack && !outOfMemory) return WholeTrack(empty(trackId, effectiveDuration))

        // Pass 2 (Phases 2 and 3, models): the Beat This! grid and the open-unmix vocal mask, over
        // the opening and the ending only. A transition only ever reads the tail of the outgoing
        // track and the head of the incoming one, and a track is both of those at different
        // moments, so the middle is never decoded for this. Both models read the same decoded
        // window, so its stereo buffer is paid for once. The spans match the loop mix's searches:
        // its incoming loop is looked for in the first 45 s, its outgoing one in the last 60.
        val span = modelWindowSeconds()
        // Spans that the windows tile exactly, overlaps included: one window more
        // here is a whole extra pass of both models.
        val headEnd = minOf(effectiveDuration, HEAD_MODEL_WINDOWS * span - (HEAD_MODEL_WINDOWS - 1) * WINDOW_OVERLAP_SECONDS)
        val tailStart = max(0.0, effectiveDuration - (TAIL_MODEL_WINDOWS * span - (TAIL_MODEL_WINDOWS - 1) * WINDOW_OVERLAP_SECONDS))
        // Read before and after the windows: models that arrive or go mid-pass
        // leave some windows without them.
        val modelsBefore = modelReadiness()
        val opensBefore = modelOpenFailures.get()
        val vocalOpensBefore = vocalOpenFailures.get()
        val regions = ArrayList<Region>()
        // Latched, like Pass 1's: [stopped] clears again once the player has the
        // codec back, so read afterwards it can say "not stopped" about a window
        // whose decode it did abort.
        val abort = AbortLatch { stopped }
        var windowOutOfMemory = false
        val partialCopy = copy.rendition?.isComplete == false
        for ((from, to) in modelWindows(headEnd, tailStart, effectiveDuration, span)) {
            // Checked between windows: an abort leaves a window missing, which
            // is indistinguishable from one the models found nothing in — and
            // that would be published, and persisted, with the DSP estimate
            // standing in. A result assembled out of a half-finished analysis
            // is worse than none.
            if (abort.poll()) return interrupted()
            val window = region(openSource, from, to, features, abort = abort::poll, onOutOfMemory = { windowOutOfMemory = true })
            // On a copy held only at its two ends (a long track's head-and-tail
            // copy), a window that decodes short or not at all has bytes
            // missing, not an empty passage: the result lacks that evidence and
            // is treated as incomplete, like a window lost to memory.
            if (partialCopy && (window == null || window.seconds < (to - from) - PARTIAL_WINDOW_SLACK_SECONDS)) {
                windowOutOfMemory = true
            }
            window?.let(regions::add)
        }
        if (abort.poll()) return interrupted()
        // A delete and a fresh download inside the pass read as ready on both
        // sides; the generation says the windows between ran without them.
        val models = passModels(modelsBefore, opensBefore, vocalOpensBefore)
        val withoutModels = models != PassModels.WITH
        val keepsBeatMatch = models == PassModels.VOCAL_FAILED
        val redoWhenReady = models == PassModels.WITHOUT_FILES
        // A failure needs the same generation before and after the pass.
        val failedIn = if (models == PassModels.MODEL_FAILED || models == PassModels.VOCAL_FAILED) modelsBefore.generation else null

        val beats = seamBeats(regions)
        val headSide = beatSide(beats, 0.0, headEnd)
        val tailSide = beatSide(beats, tailStart, effectiveDuration)
        val headGrid = headSide?.toGrid()
        val tailGrid = tailSide?.toGrid()

        // The tail governs where the outgoing track is mixed out, so it takes precedence; the
        // head is what a track uses when it is the *incoming* side of a different transition.
        val leading = tailGrid ?: headGrid

        // Head and tail only: the model's grid and nothing the whole-track pass would have added.
        // Published so the pair still beatmatches, and kept out of the store after an OOM, which a
        // later session with more room can still answer in full.
        if (features == null) {
            // Retried like a partial grid when memory took every window, not
            // when the windows ran and found no beats.
            val grid = leading ?: return WholeTrack(
                empty(trackId, effectiveDuration),
                persist = !outOfMemory && !windowOutOfMemory && !withoutModels,
                withoutModels = withoutModels,
                redoWhenReady = redoWhenReady,
                failedIn = failedIn,
                keepsBeatMatch = keepsBeatMatch,
                incomplete = windowOutOfMemory,
            )
            Log.d(TAG, "Analysed $trackId head and tail only: bpm=${grid.bpm} conf=${grid.beatConfidence}")
            return WholeTrack(
                TrackAnalysis(
                    status = TrackAnalysis.STATUS_READY,
                    trackId = trackId,
                    duration = effectiveDuration,
                    contentEndTime = effectiveDuration,
                    bpm = grid.bpm,
                    beatInterval = grid.beatInterval,
                    beatConfidence = grid.beatConfidence,
                    downbeats = (headGrid?.downbeats.orEmpty() + tailGrid?.downbeats.orEmpty()).sorted().distinct(),
                    firstBeat = headGrid?.firstBeat ?: grid.firstBeat,
                    headBeats = headSide,
                    tailBeats = tailSide,
                    vocalWindows = regions.mapNotNull { it.vocalWindow },
                    levelWindows = regions.mapNotNull { it.levelWindow },
                ),
                // Nor after a window ran out of memory: what it would have
                // measured is missing, and a later session with more room can
                // still answer in full. Kept for this session meanwhile.
                persist = !outOfMemory && !windowOutOfMemory && !withoutModels,
                withoutModels = withoutModels,
                redoWhenReady = redoWhenReady,
                failedIn = failedIn,
                keepsBeatMatch = keepsBeatMatch,
                incomplete = windowOutOfMemory,
            )
        }

        Log.d(
            TAG,
            "Analysed $trackId: bpm=${leading?.bpm ?: features.bpm} " +
                "conf=${leading?.beatConfidence ?: features.beatConfidence} " +
                "key=${features.key} contentEnd=${features.contentEndTime} " +
                "mixOutCandidates=${features.mixOutCandidates.size} " +
                "grid=${if (leading != null) "model" else "dsp"} " +
                "beats=${headGrid?.beats?.size ?: 0}+${tailGrid?.beats?.size ?: 0} " +
                "downbeats=${headGrid?.downbeats?.size ?: 0}+${tailGrid?.downbeats?.size ?: 0} " +
                "vocalMask=${if (regions.any { it.vocalMask != null }) "model" else "dsp"} " +
                "windows=${regions.size} vocalWindows=${regions.count { it.vocalWindow != null }}",
        )

        return WholeTrack(
                TrackAnalysis(
                    status = TrackAnalysis.STATUS_READY,
                    trackId = trackId,
                    duration = effectiveDuration,
                    contentEndTime = features.contentEndTime.takeIf { it > 0 } ?: effectiveDuration,
                    bpm = leading?.bpm ?: features.bpm,
                beatInterval = leading?.beatInterval ?: features.beatInterval,
                beatConfidence = leading?.beatConfidence ?: features.beatConfidence,
                // Where the two sides overlap (a short track) both hold the same
                // downbeats; published once each.
                downbeats = (headGrid?.downbeats.orEmpty() + tailGrid?.downbeats.orEmpty())
                    .ifEmpty { features.downbeats }
                    .sorted()
                    .distinct(),
                firstBeat = headGrid?.firstBeat ?: features.firstBeat,
                phraseBoundaries = features.phraseBoundaries,
                key = features.key,
                keyConfidence = features.keyConfidence,
                audibleStartTime = features.audibleStartTime,
                pickupTime = features.pickupTime,
                introEndTime = features.introEndTime,
                outroStartTime = features.outroStartTime,
                mixInTime = features.mixInTime,
                mixOutTime = features.mixOutTime,
                mixInCandidates = features.mixInCandidates,
                mixOutCandidates = features.mixOutCandidates,
                energyCurve = features.energyCurve,
                lowEnergyCurve = features.lowEnergyCurve,
                // The model's mask where it ran, the DSP heuristic's where it didn't. Falling back to
                // the heuristic rather than to nothing matters because the policy reads an
                // absent mask and a neutral one identically — as "no evidence" — so a failed model
                // pass would otherwise silently discard the estimate Phase 1 already had.
                // Per point, not all or nothing: a head window that ran and a
                // tail one that failed leaves the tail on the heuristic too.
                vocalActivityMask = mergeVocalMasks(
                    features.energyCurve.size,
                    features.vocalActivityMask.map(::heuristicVocalOnModelScale),
                    regions.mapNotNull { it.vocalMask },
                    NEUTRAL_VOCAL,
                ) ?: features.vocalActivityMask.map(::heuristicVocalOnModelScale),
                vocalProbability = features.vocalProbability,
                headBeats = headSide,
                tailBeats = tailSide,
                vocalWindows = regions.mapNotNull { it.vocalWindow },
                levelWindows = regions.mapNotNull { it.levelWindow },
            ),
            persist = !windowOutOfMemory && !withoutModels,
            withoutModels = withoutModels,
            redoWhenReady = redoWhenReady,
            failedIn = failedIn,
            keepsBeatMatch = keepsBeatMatch,
            incomplete = windowOutOfMemory,
        )
    }

    /**
     * Whether a pass that read [before] and [opensBefore] when it started ran
     * with the models throughout: ready at both ends in the same generation,
     * and no model session failed to open while it ran.
     */
    private fun passModels(before: AutomixModels.Readiness, opensBefore: Int, vocalOpensBefore: Int): PassModels =
        classifyPass(
            before, confirmedModelReadiness(), opensBefore, modelOpenFailures.get(),
            vocalFailuresBefore = vocalOpensBefore, vocalFailuresAfter = vocalOpenFailures.get(),
        )

    /**
     * The reading a finished pass is classified by: the pair checked on disk
     * first, so a model that went after its tracker's [AutomixModels.path]
     * counts as a loss here rather than passing for the models' own result.
     */
    private fun confirmedModelReadiness(): AutomixModels.Readiness {
        AutomixModels.install(context)
        return AutomixModels.confirmedReadiness()
    }

    /** Readiness and generation read as one, so a Delete cannot land between them. */
    private fun modelReadiness(): AutomixModels.Readiness {
        // Settles the state on first use; a no-op once the app has done it.
        AutomixModels.install(context)
        return AutomixModels.readiness()
    }

    /**
     * Everything a decoded region contributes, once its audio has been let go
     * of. [seconds] is what was actually decoded, which for a partially cached
     * file is not what was asked for.
     */
    private class Region(
        val grid: BeatTracker.Grid?,
        val vocalMask: DoubleArray?,
        val seconds: Double,
        /** Only populated when the caller asked for it; see [region]'s `deriveFeatures`. */
        val features: TrackFeatures.Features? = null,
        /** Where the decode really began (the extractor seeks to a sync sample at or before the ask). */
        val start: Double = 0.0,
        /** The vocal model's raw output over this window, for the loop mix's vocal check. */
        val vocalWindow: CurveWindow? = null,
        /** RMS level over this window, for the loop mix's loudness check. */
        val levelWindow: CurveWindow? = null,
    )

    /**
     * Seconds of audio one model window covers: the vocal model's fixed input,
     * which is the shorter of the two models' (the beat model's 1500 frames run
     * to ~30 s). One window is then exactly one inference of each.
     */
    private fun modelWindowSeconds(): Double =
        if (VocalSpectrogram.available) {
            (VocalTracker.FIXED_FRAMES - 2) * VocalSpectrogram.hop / VocalSpectrogram.sampleRate
        } else {
            BeatTracker.WINDOW_SECONDS
        }

    /**
     * The windows the models run over: [HEAD_MODEL_WINDOWS] from the start and
     * [TAIL_MODEL_WINDOWS] up to the end, each [span] long and overlapping its
     * neighbour by [WINDOW_OVERLAP_SECONDS] so the beat at a seam is seen from
     * both sides. A short track, where the two spans meet, is covered once.
     */
    private fun modelWindows(headEnd: Double, tailStart: Double, duration: Double, span: Double): List<Pair<Double, Double>> {
        val spans = if (tailStart <= headEnd) {
            listOf(0.0 to duration)
        } else {
            listOf(0.0 to headEnd, tailStart to duration)
        }
        val windows = ArrayList<Pair<Double, Double>>()
        for ((from, to) in spans) {
            val length = to - from
            if (length < 1.0) continue
            if (length <= span) {
                windows += from to to
                continue
            }
            // As few windows as cover the span with at least the overlap between
            // neighbours, spread evenly from its start to its end.
            // At least two: a span a hair over one window rounds down to one
            // here, and one window has no stride to spread by.
            val count = ceil((length - WINDOW_OVERLAP_SECONDS) / (span - WINDOW_OVERLAP_SECONDS) - 1e-6).toInt()
                .coerceAtLeast(2)
            val stride = (length - span) / (count - 1)
            for (index in 0 until count) {
                val start = from + index * stride
                windows += start to minOf(to, start + span)
            }
        }
        return windows
    }

    /** One beat list across the windows: at each overlap, the earlier window's beats before its midpoint, the later's after. */
    private class Beats(
        val beats: List<Double>,
        val downbeats: List<Double>,
        /** The grid confidence of the window each of [beats] was kept from, in the same order. */
        val beatConfidences: List<Double>,
        val confidence: Double,
    )

    private fun seamBeats(regions: List<Region>): Beats {
        val graded = regions.filter { it.grid != null }.sortedBy { it.start }
        if (graded.isEmpty()) return Beats(emptyList(), emptyList(), emptyList(), 0.0)
        val beats = ArrayList<Pair<Double, Double>>()
        val downbeats = ArrayList<Double>()
        var weighted = 0.0
        var count = 0
        for ((index, region) in graded.withIndex()) {
            val grid = region.grid!!
            val previous = graded.getOrNull(index - 1)
            val next = graded.getOrNull(index + 1)
            val from = previous?.let { (it.start + it.seconds + region.start) / 2 }
                ?.takeIf { it > region.start } ?: Double.NEGATIVE_INFINITY
            val until = next?.let { (region.start + region.seconds + it.start) / 2 }
                ?.takeIf { it < region.start + region.seconds } ?: Double.POSITIVE_INFINITY
            val kept = grid.beats.filter { it >= from && it < until }
            kept.mapTo(beats) { it to grid.beatConfidence }
            downbeats += grid.downbeats.filter { it >= from && it < until }
            weighted += grid.beatConfidence * kept.size
            count += kept.size
        }
        beats.sortBy { it.first }
        // Two windows can each estimate the same beat or bar line on opposite
        // sides of their overlap's midpoint, and both used to stay: loop
        // planning counts bars by list index, so one extra downbeat shifted the
        // count by a bar and every loop across it was refused. Estimates closer
        // than half a beat are one line; the first is kept, and the beat list
        // with it.
        val tolerance = seamTolerance(beats.map { it.first })
        val keptBeats = ArrayList<Pair<Double, Double>>(beats.size)
        for (beat in beats) {
            if (keptBeats.isNotEmpty() && beat.first - keptBeats.last().first < tolerance) continue
            keptBeats += beat
        }
        return Beats(
            keptBeats.map { it.first },
            collapseSeam(downbeats.sorted(), tolerance),
            keptBeats.map { it.second },
            if (count > 0) weighted / count else 0.0,
        )
    }

    /** The model's grid over [from]..[to], or null where it found too few beats there. */
    private fun beatSide(all: Beats, from: Double, to: Double): BeatSide? {
        val inside = all.beats.indices.filter { all.beats[it] >= from && all.beats[it] <= to }
        val beats = inside.map { all.beats[it] }
        val bpm = BeatTracker.tempoFromBeats(beats)
        if (bpm <= 0) return null
        return BeatSide(
            beats = beats,
            downbeats = all.downbeats.filter { it >= from && it <= to },
            bpm = bpm,
            // This side's own beats only: pooled across the track, a long
            // confident tail made a weak head look reliable, and the reverse.
            confidence = inside.sumOf { all.beatConfidences[it] } / inside.size,
        )
    }

    private fun BeatSide.toGrid() = BeatTracker.Grid(
        beats = beats,
        downbeats = downbeats,
        bpm = bpm,
        beatInterval = 60 / bpm,
        firstBeat = beats.first(),
        beatConfidence = confidence,
    )

    /**
     * Decodes one stereo region and runs both models over it, returning only their results.
     *
     * The point of the function boundary is the audio: the stereo buffer, its mono mix and the
     * resampled copies are all local, so they become collectible the moment this returns rather
     * than staying live until the whole analysis finishes. A 30 s stereo region is several
     * megabytes before either model's own working set is counted.
     *
     * Null, or a null field, means "no model evidence for this window" — a codec that will not
     * configure, a region too short, a missing model — which [analyze] already falls back on.
     *
     * The extractor seeks to a sync sample at or before what was asked for, so the region's real
     * start (not [startSeconds]) is what its beat times must be stated against.
     */
    private fun region(
        openSource: () -> MediaDataSource?,
        startSeconds: Double,
        endSeconds: Double,
        features: TrackFeatures.Features?,
        deriveFeatures: Boolean = false,
        abort: () -> Boolean = { stopped },
        onOutOfMemory: () -> Unit = {},
    ): Region? = try {
        regionOf(openSource, startSeconds, endSeconds, features, deriveFeatures, abort)
    } catch (error: OutOfMemoryError) {
        onOutOfMemory()
        // The same degradation as everywhere else a window yields nothing: no
        // model evidence for it, and the DSP estimate or a plain fade standing
        // in. A half-built region is never returned.
        Log.w(TAG, "Region [$startSeconds, $endSeconds) ran out of memory", error)
        null
    }

    private fun regionOf(
        openSource: () -> MediaDataSource?,
        startSeconds: Double,
        endSeconds: Double,
        features: TrackFeatures.Features?,
        deriveFeatures: Boolean,
        abort: () -> Boolean,
    ): Region? {
        val decoded = openSource()?.use { AudioDecoder.decodeRegionStereo(it, startSeconds, endSeconds, abort) }
            ?: run {
                // The two ways this comes back empty mean opposite things and
                // were reported identically, which cost a round of guessing:
                // this one is the extractor refusing the container outright, so
                // the bytes are wrong or not enough of them are there to parse.
                Log.d(TAG, "Region [$startSeconds, $endSeconds) would not open")
                return null
            }
        val (stereo, actualStart) = decoded
        if (stereo.left.size < stereo.sampleRate) {
            // And this one is a container that parsed fine and yielded under a
            // second of audio — a decode that started and ran out, not one that
            // never started.
            Log.d(TAG, "Region [$startSeconds, $endSeconds) decoded ${stereo.left.size} frames; too few")
            return null
        }

        val seconds = stereo.left.size / stereo.sampleRate
        // In a frame of its own so the full-rate mono downmix is released before either model runs.
        // It is 23 MB for this window at 48 kHz — the same size as each of the two channels it
        // averages — and it is read exactly twice, to make the resampled model input and the DSP
        // one. As a local it would nonetheless stay reachable through `tracker.track` and
        // `vocalMask` below, which is where the analysis allocates most heavily and where the
        // process was dying. Same reasoning [derived] already had, one level further out.
        val inputs = regionInputs(stereo, seconds, deriveFeatures)

        // Window-local evidence (the vocal curve and the level curve) needs
        // only this window's PCM, so a whole-track pass's windows keep it even
        // without whole-track features: a track over the whole-track cap, or
        // one Pass 1 ran out of memory on. Without it the loop mix found no
        // vocal coverage and turned every candidate down. Only the projection
        // onto the whole-track curve waits on [features]. The head pass, which
        // derives its own features, measures the grid alone as before.
        val windowEvidence = features != null || !deriveFeatures
        val vocal = if (windowEvidence) vocalValues(stereo, actualStart, startSeconds) else null
        return Region(
            grid = inputs.forModel?.let { tracker.track(it, offsetSeconds = actualStart) },
            vocalMask = if (features != null && vocal != null) vocalMask(vocal.values, features, vocal.origin) else null,
            seconds = seconds,
            features = inputs.derived,
            start = actualStart,
            vocalWindow = vocal?.let { CurveWindow(it.origin, VocalSpectrogram.frameRate, it.values) },
            levelWindow = if (windowEvidence) levelCurve(stereo, actualStart) else null,
        )
    }

    /**
     * RMS of the stereo mix in frames of 1 / [LEVEL_FRAME_RATE] s, on the
     * [levelFromRms] scale (stored in hundredths, so it has to fit 0..1). Every
     * fourth sample: plenty for a level, and a quarter of the reads.
     */
    private fun levelCurve(stereo: AudioDecoder.StereoPcm, actualStart: Double): CurveWindow? {
        val frame = (stereo.sampleRate / LEVEL_FRAME_RATE).toInt()
        if (frame <= 0) return null
        val count = stereo.left.size / frame
        if (count <= 0) return null
        val values = FloatArray(count)
        for (index in 0 until count) {
            var sum = 0.0
            var n = 0
            var sample = index * frame
            val end = sample + frame
            while (sample < end) {
                val mixed = (stereo.left[sample] + stereo.right[sample]) * 0.5f
                sum += mixed * mixed
                n++
                sample += 4
            }
            values[index] = levelFromRms(kotlin.math.sqrt(sum / n)).toFloat()
        }
        return CurveWindow(actualStart, LEVEL_FRAME_RATE, values)
    }

    /** A region's model input, and its DSP features when the caller asked for them. */
    private class RegionInputs(val forModel: FloatArray?, val derived: TrackFeatures.Features?)

    /**
     * Reduces a decoded region to the buffers the models and the DSP actually read.
     *
     * Both come off one full-rate mono downmix, which is why they are made together rather than on
     * demand: that downmix is the largest single allocation in the analysis, and returning is the
     * only way to be rid of it before the models run.
     */
    private fun regionInputs(
        stereo: AudioDecoder.StereoPcm,
        seconds: Double,
        deriveFeatures: Boolean,
    ): RegionInputs {
        val mono = FloatArray(stereo.left.size) { index -> (stereo.left[index] + stereo.right[index]) * 0.5f }
        val forModel = if (abs(stereo.sampleRate - MelSpectrogram.sampleRate) > 1.0) {
            MelSpectrogram.resample(mono, stereo.sampleRate, MelSpectrogram.sampleRate)
        } else {
            mono
        }

        // Derived here rather than by the caller so the mono buffer is still
        // live: handing it back would keep several megabytes reachable for the
        // rest of the analysis, which is the one thing this function exists to
        // avoid.
        val derived = if (deriveFeatures) {
            val forFeatures = if (abs(stereo.sampleRate - TrackFeatures.sampleRate) > 1.0) {
                TrackFeatures.resample(mono, stereo.sampleRate, TrackFeatures.sampleRate)
            } else {
                mono
            }
            forFeatures?.let { TrackFeatures.analyze(it, seconds) }
        } else {
            null
        }

        return RegionInputs(forModel, derived)
    }

    /**
     * A vocal-presence value for every point on the energy curve, filled only where the model
     * actually ran.
     *
     * The policy indexes the mask against energy-curve sample times and requires the two to be the
     * same length, but the model's window is fixed at about 22 seconds, far less than a track. So
     * the mask is built at full length and filled only over this region.
     *
     * Everywhere else is left NaN, and [mergeVocalMasks] fills it from the DSP heuristic, or
     * [NEUTRAL_VOCAL] where there is none. That is not a guess dressed up as data: it sits below
     * the policy's own VOCAL_ACTIVE_THRESHOLD, so unmeasured material can never trip vocal logic in
     * either direction.
     */
    /** The vocal model's curve for a window, and the time its first frame stands for. */
    private class VocalSlice(val values: FloatArray, val origin: Double)

    private fun vocalValues(
        stereo: AudioDecoder.StereoPcm,
        actualStart: Double,
        requestedStart: Double,
    ): VocalSlice? {
        if (!VocalSpectrogram.available) return null
        val (from, count) = vocalSpan(
            size = stereo.left.size,
            sampleRate = stereo.sampleRate,
            actualStart = actualStart,
            requestedStart = requestedStart,
            maxSeconds = (VocalTracker.FIXED_FRAMES - 2) * VocalSpectrogram.hop / VocalSpectrogram.sampleRate,
        ) ?: return null
        val left = if (from == 0 && count == stereo.left.size) stereo.left else stereo.left.copyOfRange(from, from + count)
        val right = if (from == 0 && count == stereo.right.size) stereo.right else stereo.right.copyOfRange(from, from + count)
        val values = vocals.track(left, right, stereo.sampleRate) ?: return null
        return VocalSlice(values, actualStart + from / stereo.sampleRate)
    }

    private fun vocalMask(
        values: FloatArray,
        features: TrackFeatures.Features,
        actualStart: Double,
    ): DoubleArray? {
        val curve = features.energyCurve
        if (curve.isEmpty()) return null

        // NaN where the model's window did not reach: see [mergeVocalMasks].
        val mask = DoubleArray(curve.size) { Double.NaN }
        for (index in curve.indices) {
            // Checked before the conversion: toInt() truncates a point just
            // before the window to frame 0, which the model never measured.
            val offset = curve[index].time - actualStart
            if (offset < 0) continue
            val frame = (offset * VocalSpectrogram.frameRate).toInt()
            if (frame in values.indices) mask[index] = values[frame].toDouble()
        }
        return mask
    }

    /** Recorded ready-but-empty so a track that cannot be decoded is not retried every tick. */
    private fun empty(trackId: String, durationSeconds: Double) = TrackAnalysis(
        status = TrackAnalysis.STATUS_READY,
        trackId = trackId,
        duration = durationSeconds,
    )

    /**
     * Stereo audio of [fromSeconds]..[toSeconds] of [trackId] at [sampleRate],
     * for a loop mix deck, read off the copy analysis measured (so the deck's
     * loop is cut from the same audio its downbeats were found in). Null for a
     * source-backed track: its analysis reads a matched YouTube recording, not
     * what the player plays, and a deck spliced in from another master would
     * land off the song it takes over from. Blocking — call it off the main
     * thread.
     *
     * [plannedOn] is the [TrackAnalysis.measuredOn] of the analysis the loop
     * was planned from. When given, the deck is cut only if the current result
     * still names that copy; a newer result measured elsewhere gets the
     * ordinary blend instead.
     */
    fun loopRegion(
        track: String,
        uri: Uri,
        durationSeconds: Double,
        fromSeconds: Double,
        toSeconds: Double,
        sampleRate: Int,
        plannedOn: String? = null,
    ): com.music.bitchord.playback.loopmix.LoopRegion? {
        val trackId = scoped(track)
        if (uri.getQueryParameter("v") == null && uri.authority == "source") return null
        val began = SystemClock.elapsedRealtime()
        val copy = runCatching { loopCopy(trackId, uri, durationSeconds, plannedOn) }.getOrNull() ?: return null
        val (stereo, start) = copy.open()?.use { source ->
            AudioDecoder.decodeRegionStereo(source, max(0.0, fromSeconds), toSeconds) { stopped }
        } ?: return null
        if (stereo.left.isEmpty()) return null
        val rate = sampleRate.toDouble()
        val left: FloatArray
        val right: FloatArray
        if (abs(stereo.sampleRate - rate) > 0.5) {
            left = MelSpectrogram.resample(stereo.left, stereo.sampleRate, rate) ?: return null
            right = MelSpectrogram.resample(stereo.right, stereo.sampleRate, rate) ?: return null
        } else {
            left = stereo.left
            right = stereo.right
        }
        Log.d(
            TAG,
            "Loop region $trackId from ${copy.key}: asked ${"%.2f".format(Locale.ROOT, fromSeconds)}s, " +
                "got ${"%.3f".format(Locale.ROOT, start)}s + ${"%.2f".format(Locale.ROOT, left.size / rate)}s " +
                "at ${stereo.sampleRate.toInt()}->$sampleRate Hz in ${SystemClock.elapsedRealtime() - began}ms",
        )
        return com.music.bitchord.playback.loopmix.LoopRegion(left, right, start)
    }

    /**
     * The copy a loop deck is cut from: the rendition the track's grid was
     * measured on, never another one — a copy of the same length is not the
     * same timing. Null when that rendition has gone, so the pair gets an
     * ordinary blend. A grid restored from an earlier session names the copy
     * it was stored with; one stored before that was recorded names none and
     * gets the blend too, since nothing can show which copy it came from.
     */
    private fun loopCopy(trackId: String, uri: Uri, durationSeconds: Double, plannedOn: String?): Copy? {
        if (LocalAudioSource.isLocal(uri)) {
            // A local file is its own copy, keyed by its address; a plan made
            // on another address is not cut from this one.
            if (plannedOn != null && plannedOn != uri.toString()) return null
            return copyToRead(trackId, uri, durationSeconds)
        }
        // Read off the published result itself, so the key is the one that
        // came with the grid rather than one written beside it.
        val decision = loopDeckCopy(
            measured = results[trackId]?.measuredOn,
            // What the player's open is bound to; recomputed under the current
            // settings only when it has not opened the track this session.
            playing = cache.boundKeyOf(uri) ?: cache.cacheKeyOf(uri),
            plannedOn = plannedOn,
            videoId = uri.getQueryParameter("v"),
            servedByYouTube = cache::servedByYouTube,
        )
        val measured = decision.key ?: run {
            Log.d(TAG, "No loop region for $trackId: ${decision.refusal}")
            return null
        }
        return measuredCopy(trackId, uri, measured)
    }

    /** The rendition [measured] of [uri], or null (logged) when it has gone. */
    private fun measuredCopy(trackId: String, uri: Uri, measured: String): Copy? {
        val rendition = cache.renditionsOf(uri).firstOrNull { it.key == measured && it.key !in badRenditions }
        if (rendition == null) {
            Log.d(TAG, "No measured copy for $trackId: the copy its grid was measured on ($measured) is gone")
            return null
        }
        return Copy(key = rendition.key, rendition = rendition) { cache.renditionDataSource(uri, rendition) }
    }

    /**
     * A three-band waveform of [fromSeconds]..[toSeconds] of [trackId], for the
     * Automix popup, read off the same copy analysis measured; null when there
     * is no such copy to read. Blocking — call it off the main thread.
     */
    fun mixWaveform(
        track: String,
        uri: Uri,
        durationSeconds: Double,
        fromSeconds: Double,
        toSeconds: Double,
        bins: Int,
    ): MixWaveform.Bands? {
        val trackId = scoped(track)
        // Read once: the address and the copy have to come from the same
        // result, and a publish between two reads could pair them across two.
        val published = results[trackId]
        // Not [analysisUriFor]: that starts a catalogue search, and this only
        // wants whatever analysis already settled on.
        val analysisUri = if (uri.getQueryParameter("v") != null || uri.authority != "source") {
            uri
        } else {
            // The published result's own copy first: the search maps can already
            // point at a newer match whose analysis is not published yet, and the
            // waveform must come from the copy the markers were measured on.
            // The maps answer only when the result names no copy.
            published?.measuredOn?.let { key ->
                when {
                    // Measured on the source's own audio (a recording with no
                    // YouTube match): the source address is the copy's address.
                    '|' in key -> uri
                    // A bare video id is the canonical copy too.
                    else -> (AutomixAnalysisSource.videoIdOfAnalysisKey(key) ?: key.takeIf(BARE_VIDEO_ID::matches))
                        ?.let { Uri.parse(AutomixAnalysisSource.opusUri(it)) }
                }
            }
                ?: sourceAnalysisUris[trackId]
                ?: sourceFallbackUris[trackId]
                ?: return null
        }
        val began = SystemClock.elapsedRealtime()
        // Off the copy the markers were measured on, when that is known: a
        // later canonical copy can sit on a different timeline from the
        // substitute the grid came from. Gone, the waveform is left out rather
        // than drawn from another copy.
        val measured = published?.measuredOn?.takeUnless { LocalAudioSource.isLocal(analysisUri) }
        val copy = runCatching {
            if (measured != null) {
                measuredCopy(trackId, analysisUri, measured)
            } else {
                copyToRead(trackId, analysisUri, durationSeconds)
            }
        }.getOrNull() ?: return null
        val chosen = SystemClock.elapsedRealtime()
        val bands = copy.open()?.use { source ->
            MixWaveform.build(source, fromSeconds, toSeconds, bins) { stopped }
        }
        Log.d(
            TAG,
            "Mix waveform $trackId: copy ${chosen - began}ms, decode ${SystemClock.elapsedRealtime() - chosen}ms, " +
                "asked ${"%.1f".format(Locale.ROOT, fromSeconds)}s, decoder started " +
                "${bands?.decodedFrom?.let { "%.1f".format(Locale.ROOT, it) } ?: "-"}s",
        )
        return bands
    }

    fun release() {
        synchronized(publishing) { released = true }
        thermalUnwatch?.let { runCatching(it) }
        thermalUnwatch = null
        com.music.bitchord.util.MemoryPressure.unregister(onMemoryPressure)
        executor.shutdownNow()
        restoreExecutor.shutdownNow()
        sourceResolutionScope.cancel()
        sourceAnalysisUris.clear()
        sourceFallbackUris.clear()
        sourceResolutions.clear()
        sourceResolutionAttempted.clear()
        sourceResolutionFailures.clear()
        sourceResolutionRetryAt.clear()
        headAttempts.clear()
        headSkipLogged.clear()
        provisional.clear()
        incompleteRetries.clear()
        headClaims.clear()
        restoreAttempted.clear()
        shortDecodes.clear()
        badRenditions.clear()
        wrongLength.clear()
        triedRenditions.clear()
        discarded.clear()
        modelless.clear()
        tracker.release()
        vocals.release()
    }

    private companion object {
        const val TAG = "BitChordTrackAnalyzer"

        /** A YouTube video id on its own: how a canonical copy's key reads. */
        val BARE_VIDEO_ID = Regex("[A-Za-z0-9_-]{11}")

        /** First wait before a failed catalogue search is retried; doubles per failure, to 16 minutes. */
        const val SOURCE_RETRY_BASE_MS = 30_000L

        /** Failed searches after which a source track is measured on its own audio. */
        const val SOURCE_SEARCH_ATTEMPTS = 3

        /** Where a model-less result's confidence is capped: under [MIN_BEATMATCH_CONFIDENCE]. */
        const val MODELLESS_CONFIDENCE = MIN_BEATMATCH_CONFIDENCE - 0.05

        /** How much shorter than asked a window on a partial copy may decode before it counts as missing bytes. */
        const val PARTIAL_WINDOW_SLACK_SECONDS = 1.0

        /** Re-measurements a pass that lost a window to memory gets: see the publish in [request]. */
        const val MAX_INCOMPLETE_RETRIES = 2

        /**
         * What an unmeasured instant reads as. Below the policy's VOCAL_ACTIVE_THRESHOLD by
         * design, so absence of measurement is never mistaken for absence of a vocal, or for the
         * presence of one.
         */
        const val NEUTRAL_VOCAL = 0.2

        /** Model windows over the opening (~45 s) and the ending (~68 s); see [modelWindowSeconds]. */
        const val HEAD_MODEL_WINDOWS = 2

        /** How many analyses stay in memory; the rest are restored from disk on demand. */
        const val ANALYSIS_MEMORY_MAX = 24

        /** [ANALYSIS_MEMORY_MAX] while the system is short of memory. */
        const val PRESSURE_MEMORY_MAX = 4
        const val TAIL_MODEL_WINDOWS = 3

        /** Overlap between neighbouring model windows, so a beat on a seam is seen from both sides. */
        const val WINDOW_OVERLAP_SECONDS = 1.0

        /**
         * How much more than the average-bitrate estimate of the opening window
         * to insist on before decoding it. Covers the container header and the
         * fact that a track's opening is rarely at its own average bitrate.
         */
        const val HEAD_BYTES_MARGIN = 1.35

        /**
         * Floor under the computed threshold, and the whole requirement when the
         * duration is unknown. Roughly fifteen seconds at 128 kbps — a little
         * over [MIN_HEAD_SECONDS], so it guarantees a parsable container and a
         * usable decode without quietly reinstating the thirty-second demand the
         * bitrate estimate was just lowered away from.
         */
        const val MIN_HEAD_BYTES = 256L * 1024L

        /**
         * How much of the container's stated duration must actually decode
         * before the whole-track pass is trusted. Not 1.0: a decoder legitimately
         * comes up a frame or two short of the container's rounding, and
         * refusing over that would refuse everything.
         */
        const val MIN_DECODED_FRACTION = 0.95

        /** Refusals before a track is written off as truncated rather than still filling in. */
        const val MAX_SHORT_DECODE_ATTEMPTS = 3

        /**
         * The longest track the whole-track pass is run on. Past it — a DJ mix,
         * an audiobook chapter — the whole track at the analyser's rate is more
         * PCM than a phone's heap allows, and the track is measured head and
         * tail only.
         */
        const val MAX_WHOLE_TRACK_SECONDS = 10 * 60.0

        /** How long the analyser stands down after the player lost its decoder. */
        const val DECODER_YIELD_MS = 8_000L

        /**
         * Clean-slate retries per rendition. One: a discard is worth doing when
         * the bytes on disk are unrecoverable and nothing would otherwise
         * overwrite them, and worth doing exactly once, because a second identical
         * answer means the source is serving that file rather than the cache
         * having mangled it.
         */
        const val MAX_RENDITION_DISCARDS = 1

        /**
         * How far two renditions' container durations may differ and still count
         * as the same cut. Generous enough for codec padding and the player's own
         * rounding, tight enough that a different edit of the same song — where a
         * borrowed beat grid would be useless — is rejected.
         */
        const val RENDITION_DURATION_TOLERANCE = 1.0

        /**
         * Stand-in bitrate for a rendition whose real length isn't recorded yet,
         * used only to rank copies against each other in [headSecondsOf]. About
         * 160kbps, the middle of what the streams in play here run at.
         */
        const val ASSUMED_BYTES_PER_SECOND = 20_000.0

        /**
         * The least decoded audio a head-only tempo estimate is allowed to rest
         * on. Twelve seconds is around 24 beats at 120 bpm — enough for the
         * grid's own confidence measure to mean something.
         */
        const val MIN_HEAD_SECONDS = 12.0

        /**
         * How much more of the file has to be cached before the head is worth
         * decoding again. Doubling bounds the attempts to a handful over a whole
         * download while still catching up quickly on a high-bitrate rendition
         * whose first attempt covered only a few seconds.
         */
        const val HEAD_RETRY_GROWTH = 2
    }
}

/**
 * Overlays the model's masks (NaN wherever a window did not reach) onto [fallback], one value per
 * energy-curve point; null when no model window ran, which the caller answers by keeping the DSP
 * heuristic. Coverage is read from the NaNs, never from a value: the model can legitimately answer
 * anything, the neutral value included. Points [fallback] does not reach read as [neutral].
 */
internal fun mergeVocalMasks(
    size: Int,
    fallback: List<Double>,
    masks: List<DoubleArray>,
    neutral: Double,
): List<Double>? {
    if (size <= 0 || masks.isEmpty()) return null
    val merged = DoubleArray(size) { fallback.getOrNull(it) ?: neutral }
    for (source in masks) {
        for (index in merged.indices) {
            if (index < source.size && !source[index].isNaN()) merged[index] = source[index]
        }
    }
    return merged.toList()
}

/**
 * Results measured without the models, with the copy each was read from, so
 * both can be forgotten once the models arrive. See [TrackAnalyzer.request].
 */
/**
 * The [TrackAnalyzer] head-attempt key for [trackId]'s attempts on the copy
 * [renditionKey]: per track as well as per copy, since two source rows can
 * share one matched YouTube copy.
 */
internal fun headAttemptKey(trackId: String, renditionKey: String): String = "$trackId|$renditionKey"

internal class ModellessResults {
    /**
     * [headPrefix] is set for a head result: the prefix [TrackAnalyzer]'s head claim holds.
     * [replacedHead] is the claim (attempt key, prefix) of a model-less head result this
     * one replaced: given back with it, or that head stays claimed once both are gone.
     * [failedIn] is set for a result a model failed on (intact files, but a session
     * would not open or run): the model generation it failed in. It is not redone
     * while that generation stands, which would only fail again on every request,
     * but is once the pair is deleted, lost or downloaded anew.
     */
    private class Entry(
        val analysis: TrackAnalysis,
        val copyKey: String?,
        val headPrefix: Long? = null,
        val replacedHead: Pair<String, Long>? = null,
        val failedIn: Int? = null,
    )

    private val entries = ConcurrentHashMap<String, Entry>()

    fun isEmpty(): Boolean = entries.isEmpty()

    /** Whether [drop] in [generation] would take anything: all but results a model failed on in it. */
    fun hasDroppable(generation: Int): Boolean = entries.values.any { it.failedIn != generation }

    fun record(trackId: String, analysis: TrackAnalysis, copyKey: String?, failedIn: Int? = null) {
        entries.compute(trackId) { _, old ->
            // A model-less head result replaced by this whole-track one hands
            // its claim on: given back when this one goes.
            val head = old?.let { prior ->
                if (prior.headPrefix != null && prior.copyKey != null) {
                    headAttemptKey(trackId, prior.copyKey) to prior.headPrefix
                } else {
                    prior.replacedHead
                }
            }
            Entry(analysis, copyKey, replacedHead = head, failedIn = failedIn)
        }
    }

    /** A provisional head result read off [copyKey]'s first [prefix] bytes. */
    fun recordHead(trackId: String, analysis: TrackAnalysis, copyKey: String, prefix: Long, failedIn: Int? = null) {
        entries[trackId] = Entry(analysis, copyKey, prefix, failedIn = failedIn)
    }

    fun forget(trackId: String) {
        entries.remove(trackId)
    }

    /**
     * Forgets [trackId]'s record once [cached] no longer holds the result it
     * describes: after an eviction. A newer record whose result is still
     * cached is kept.
     */
    fun release(
        trackId: String,
        headAttempts: MutableMap<String, Long>? = null,
        cached: (String) -> TrackAnalysis?,
    ) {
        entries.computeIfPresent(trackId) { _, entry ->
            if (cached(trackId) === entry.analysis) return@computeIfPresent entry
            // An evicted head result gives its prefix claim back too (only that
            // exact claim, never a newer one), or the unchanged prefix that
            // produced it would have to grow before it may be tried again.
            if (entry.headPrefix != null && entry.copyKey != null) {
                headAttempts?.remove(headAttemptKey(trackId, entry.copyKey), entry.headPrefix)
            }
            entry.replacedHead?.let { (key, prefix) -> headAttempts?.remove(key, prefix) }
            null
        }
    }

    fun clear() = entries.clear()

    /**
     * Removes each recorded result from [results], leaving alone anything that
     * has since been replaced. A whole-track result also gives up its copy in
     * [tried] and [measured]; a head result gives up its [provisional] mark,
     * its copy in [measured] and its claim in [headAttempts], so the same
     * prefix gets one more attempt without having to grow.
     */
    fun drop(
        results: AnalysisResultCache,
        tried: MutableSet<String>,
        measured: MutableMap<String, String>,
        provisional: MutableSet<String>,
        headAttempts: MutableMap<String, Long>,
        /**
         * The incomplete-window retries spent: a model-less result's go with it,
         * so the first pass with the models gets the whole budget. A newer
         * result the identity check leaves in place keeps its count.
         */
        retries: MutableMap<String, Int> = mutableMapOf(),
        /** The model generation now: a result a model failed on in this one stays. */
        generation: Int? = null,
    ) {
        for ((trackId, entry) in entries) {
            if (entry.failedIn != null && entry.failedIn == generation) continue
            if (!entries.remove(trackId, entry)) continue
            if (!results.remove(trackId, entry.analysis)) continue
            retries.remove(trackId)
            // Whatever kind of result it was, the provisional mark went with
            // it: a whole-track result can carry one too.
            provisional.remove(trackId)
            // And a model-less head result it replaced gives its claim back.
            entry.replacedHead?.let { (key, prefix) -> headAttempts.remove(key, prefix) }
            val key = entry.copyKey ?: continue
            measured.remove(trackId, key)
            if (entry.headPrefix != null) {
                headAttempts.remove(headAttemptKey(trackId, key), entry.headPrefix)
            } else {
                tried.remove(key)
            }
        }
    }
}

/** How a pass stood with the models; see [classifyPass]. */
internal enum class PassModels {
    WITH,
    /** Not ready at one end, or a new generation: redone once the models are ready. */
    WITHOUT_FILES,
    /** The files were there, but the beat model would not open or its inference threw. */
    MODEL_FAILED,
    /**
     * Only the vocal model failed: the grid is the beat model's and keeps its
     * beat match, but the vocal mask is the DSP estimate, so it is not stored
     * and is redone in the next model generation, like [MODEL_FAILED].
     */
    VOCAL_FAILED,
}

/**
 * How a pass ran: with the models (ready when it started and still, in the
 * same generation, and no model failure in between), without the files, or
 * with a model that failed on intact files (including one that went and came
 * back between `path()` and its open).
 */
internal fun classifyPass(
    before: AutomixModels.Readiness,
    after: AutomixModels.Readiness,
    failuresBefore: Int,
    failuresAfter: Int,
    vocalFailuresBefore: Int = 0,
    vocalFailuresAfter: Int = vocalFailuresBefore,
): PassModels = when {
    !(before.ready && after == before) -> PassModels.WITHOUT_FILES
    failuresAfter != failuresBefore -> PassModels.MODEL_FAILED
    vocalFailuresAfter != vocalFailuresBefore -> PassModels.VOCAL_FAILED
    else -> PassModels.WITH
}

/**
 * [whole] with the opening grid a provisional head left on the same copy, when
 * the whole pass found none of its own. Never one from a model-less head: its
 * grid was measured without the models, and carried into a model-backed result
 * it would be saved as if it were the models' own.
 */
internal fun withCarriedHead(whole: TrackAnalysis, cachedHead: TrackAnalysis?, provisional: Boolean, sameCopy: Boolean): TrackAnalysis {
    if (whole.headBeats != null || !provisional || !sameCopy) return whole
    if (cachedHead == null || cachedHead.modelless) return whole
    val head = cachedHead.headBeats ?: return whole
    return whole.copy(headBeats = head)
}

/**
 * An abort poll that remembers it fired.
 *
 * [TrackAnalyzer]'s stop condition is transient: it clears once the player has
 * the codec back or a party ends. A decode it aborted comes back looking like
 * one that found nothing, and reading the condition afterwards can then say
 * "not stopped" — so the half-finished pass was published as if complete.
 */
internal class AbortLatch(private val condition: () -> Boolean) {
    @Volatile
    var tripped: Boolean = false
        private set

    fun poll(): Boolean {
        if (tripped) return true
        return condition().also { if (it) tripped = true }
    }
}

/**
 * Which samples of a decoded window the vocal model reads: the first sample
 * index and how many, or null when nothing is left.
 *
 * The extractor seeks to a sync sample at or before [requestedStart], so the
 * decode can begin up to a frame or so early. That preroll is skipped first,
 * then the rest is capped at [maxSeconds]: [VocalTracker.track] refuses
 * anything wider than its graph. Capping first sent the preroll to the model
 * and cut the end of the window that was asked for. A decode that began on
 * time is read from its first sample, as before.
 */
internal fun vocalSpan(
    size: Int,
    sampleRate: Double,
    actualStart: Double,
    requestedStart: Double,
    maxSeconds: Double,
): Pair<Int, Int>? {
    val preroll = ((requestedStart - actualStart) * sampleRate).toInt().coerceIn(0, size)
    val count = (maxSeconds * sampleRate).toInt().coerceAtMost(size - preroll)
    if (count <= 0) return null
    return preroll to count
}

/** Which copy a loop deck is cut from, or why none: see [loopDeckCopy]. */
internal class LoopDeckCopy(val key: String?, val refusal: String?)

/**
 * The copy a loop deck may be cut from.
 *
 * - [measured], the copy the current result's grid came from, must be known.
 * - [playing], the copy the player reads now, must share its timeline: the
 *   same entry, or both YouTube's own recording by origin ([servedByYouTube])
 *   as well as by key. An upgrade or a substitute the player moved to after
 *   the measurement can sit elsewhere — a pinned substitute even under the
 *   plain key — and the loop would start off the beat and jump at takeover.
 * - [plannedOn], the measured copy of the analysis the loop was planned from,
 *   must still be [measured]: a result published after the plan, measured on
 *   another copy, must not supply the plan's decks.
 */
internal fun loopDeckCopy(
    measured: String?,
    playing: String,
    plannedOn: String?,
    videoId: String?,
    servedByYouTube: (String) -> Boolean,
): LoopDeckCopy {
    if (measured == null) return LoopDeckCopy(null, "its grid does not say which copy it was measured on")
    val sameTimeline = playing == measured ||
        (AutomixAnalysisSource.isCanonicalYouTubeRendition(videoId, playing, servedByYouTube(playing)) &&
            AutomixAnalysisSource.isCanonicalYouTubeRendition(videoId, measured, servedByYouTube(measured)))
    if (!sameTimeline) return LoopDeckCopy(null, "measured on $measured, playing $playing")
    if (plannedOn != null && plannedOn != measured) {
        return LoopDeckCopy(null, "planned on $plannedOn, now measured on $measured")
    }
    return LoopDeckCopy(measured, null)
}

/**
 * The prefix claim each published head result was measured under, so an
 * eviction can hand it back: a claim left held after its result is gone keeps
 * the head pass from rebuilding it until the prefix grows.
 */
internal class HeadClaims {
    private val claims = ConcurrentHashMap<String, Pair<String, Long>>()

    fun record(trackId: String, copyKey: String, prefix: Long) {
        claims[trackId] = copyKey to prefix
    }

    /** Gives [trackId]'s claim back to [headAttempts]: only that exact claim, never a newer one. */
    fun release(trackId: String, headAttempts: MutableMap<String, Long>) {
        claims.remove(trackId)?.let { (key, prefix) -> headAttempts.remove(key, prefix) }
    }

    /** A result that superseded the head: nothing to give back. */
    fun drop(trackId: String) {
        claims.remove(trackId)
    }

    fun clear() = claims.clear()
}

/**
 * How close two seam estimates must be to count as one beat or bar line: half
 * the median gap between [beats] (sorted), or a tenth of a second when there
 * are too few beats to say.
 */
internal fun seamTolerance(beats: List<Double>): Double {
    if (beats.size < 3) return 0.1
    val gaps = beats.zipWithNext { a, b -> b - a }.filter { it > 0 }.sorted()
    if (gaps.isEmpty()) return 0.1
    return gaps[gaps.size / 2] / 2
}

/** [times] (sorted) with every estimate closer than [tolerance] to the one kept before it dropped. */
internal fun collapseSeam(times: List<Double>, tolerance: Double): List<Double> {
    val kept = ArrayList<Double>(times.size)
    for (time in times) {
        if (kept.isNotEmpty() && time - kept.last() < tolerance) continue
        kept += time
    }
    return kept
}

/**
 * Whether a whole-track result of a source-backed track may be stored: its
 * pass allowed it ([persist]), and it was measured on the settled address.
 * Not while [settled] names another address (a YouTube match found while the
 * pass ran), and not when the pass read a fallback during a failed search's
 * backoff with nothing settled ([transientFallback]): restored after a
 * restart, either would look settled and keep the track off its match. A
 * confirmed no-match settles on the source's own address, which was what was
 * analysed, and is stored. Tracks with nothing to settle ([settled] null, not
 * a fallback) are stored as before.
 */
internal fun persistableSourceResult(
    persist: Boolean,
    analysed: Any,
    settled: Any?,
    transientFallback: Boolean,
): Boolean {
    if (!persist) return false
    if (settled != null) return settled == analysed
    return !transientFallback
}

/**
 * Whether the head pass may read [analysisUri] for the track playing at
 * [playingUri]: always for the track's own audio, and for a borrowed recording
 * (a matched copy, another address) only once [durationSeconds] is known, so
 * the copy's length can be checked against it.
 */
internal fun borrowedHeadAllowed(analysisUri: String, playingUri: String, durationSeconds: Double): Boolean =
    analysisUri == playingUri || (durationSeconds.isFinite() && durationSeconds > 0)
