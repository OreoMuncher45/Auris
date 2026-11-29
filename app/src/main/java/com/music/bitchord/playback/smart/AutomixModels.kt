package com.music.bitchord.playback.smart

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.music.bitchord.data.Http
import com.music.bitchord.data.settings.AppSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import okhttp3.Request
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/**
 * Automix's two ONNX models, fetched once from a release instead of riding in
 * every APK.
 *
 * They are 32 MB between them, and most installs never turn Automix on. They
 * are fetched the first time Automix is switched on (or at launch, if it
 * already is) into the same `filesDir` paths older versions unpacked them to
 * from the APK, so anyone who had Automix running before keeps their copies
 * and downloads nothing.
 *
 * A fetch nobody tapped for follows the Wi-Fi-only download setting and
 * offline mode, and waits for a connection they allow. A tap on Download or
 * Retry in settings is the listener asking for it now, so only offline mode
 * holds that back.
 *
 * Until both are on disk the trackers simply find no model, and Automix falls
 * back to plain crossfades, exactly as it does for any other analysis failure.
 * Ported from BitChord's AutomixModels.
 */
object AutomixModels {

    class Model(val fileName: String, val bytes: Long, val sha256: String)

    /**
     * Where the weights come from: each is attached to this release as
     * `model_<file>`. Pinned to BitChord v1.10, whose files match the sizes and
     * SHA-256 below, rather than to its latest release, whose assets could
     * change under an installed app. Point this at Auris's own release once
     * one is public. A copy is only kept if it matches the size and hash, so
     * new weights need a new app version, not just new assets.
     */
    private const val RELEASE_URL =
        "https://github.com/kushagrasinghx/BitChord/releases/download/v1.10/model_"

    val BEAT = Model(
        BeatTracker.MODEL_ASSET,
        23_138_816,
        "7801f9c1adfd5ff193f37ececa3320bf1fda1ddee2bf7de341cea4c25ffd0acd",
    )
    val VOCALS = Model(
        VocalTracker.MODEL_ASSET,
        9_054_206,
        "a2be987b55a29bc149d3a6ae99b08175d81f85ee292a8ea21f96c3a473bc94cb",
    )
    private val ALL = listOf(BEAT, VOCALS)

    /** Both models together, for the settings line that says what is being fetched. */
    val totalBytes: Long = ALL.sumOf { it.bytes }

    sealed interface State {
        data object Ready : State
        /** Not on disk, and nothing fetching them: Automix is off, or has not asked yet. */
        data object Missing : State
        /** [bytes] is this transfer's size: only what is missing, so a Retry after one model landed is smaller. */
        data class Downloading(val fraction: Float, val bytes: Long) : State
        data object Failed : State
        /** A Delete left part of the models on disk; they still take space and Delete can be tried again. */
        data object DeleteFailed : State
    }

    private val _state = MutableStateFlow<State>(State.Missing)
    val state: StateFlow<State> = _state.asStateFlow()

    private const val TAG = "AutomixModels"

    /** After a failed fetch, how long an analysis pass waits before trying again on its own. */
    private const val RETRY_AFTER_MS = 2 * 60_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()
    @Volatile private var filesDir: File? = null
    private var job: Job? = null
    private var failedAt = 0L

    /** The one fetch attempt waiting for a failure's cooldown to run out. */
    private var retryJob: Job? = null

    /** A request kept while a transfer ran: merged flags, and the [generation] it was asked in. */
    private data class PendingRequest(val force: Boolean, val explicit: Boolean, val generation: Int)

    /**
     * A request that came in while a transfer was running, merged: run once
     * the transfer ends, so one that ended early (offline mode, a failure) is
     * asked about again rather than dropped — unless a Delete came since.
     */
    private var pendingRequest: PendingRequest? = null

    /**
     * Called once at launch. Settles whether the models are already here and,
     * whenever Automix is (or becomes) on without them, starts fetching them
     * as soon as the connection allows it.
     */
    fun install(context: Context) {
        synchronized(lock) {
            if (filesDir != null) return
            filesDir = context.applicationContext.filesDir
        }
        scope.launch {
            // An older build that unpacked the models from the APK left a digest
            // beside each, and could stop mid-copy and leave its staging file
            // behind; nothing writes or reads either now.
            filesDir?.let { deleteAll(extractorLeftovers(it)) }
            // Off the main thread (install runs from Application.onCreate): the
            // first check of each model hashes it. Published under the lock
            // delete() holds, after checking again: a delete during the hash
            // has emptied the disk and set Missing, which a stale Ready must not
            // overwrite. The recheck is two stats per model, the hashes cached.
            if (ALL.all(::isPresent)) {
                synchronized(lock) { if (ALL.all(::isPresent)) _state.value = State.Ready }
            }
            var wasOn = false
            combine(
                AppSettings.smartFadeEnabled,
                AppSettings.meteredConnection,
                AppSettings.wifiOnlyDownloads,
                AppSettings.effectiveOffline,
            ) { on, _, _, offline -> on to offline }.collect { (on, offline) ->
                // Switching Automix on is the user asking for it now, so a
                // recent failure does not hold this attempt back; a change of
                // connection is not, so it keeps the retry spacing. A Download
                // the listener tapped that offline mode cut short is still
                // theirs: it carries on once the connection is back, AutoMix
                // on or off.
                resumeRequest(on, wasOn, offline, resumeExplicit)?.let { (force, explicit) ->
                    request(force = force, explicit = explicit)
                }
                wasOn = on
            }
        }
    }

    /**
     * The path of [model] on disk, for a tracker about to open it.
     *
     * Throws [FileNotFoundException] while it, or the other model, is not there — the trackers treat
     * that like any unreadable model and produce nothing — and makes sure a
     * fetch is under way (when the connection allows one) so a later pass
     * finds it.
     */
    fun path(model: Model): String {
        val file = fileFor(model) ?: throw FileNotFoundException("AutomixModels.install was never called")
        // Both or neither: a beat grid from one model beside a heuristic vocal
        // mask is a result the analyser would only have to measure again.
        if (ALL.all(::isPresent)) return file.absolutePath
        // A pair that was ready and no longer checks out (a file truncated or
        // removed behind the app's back) stops being ready now, whether or not
        // a download may run: a pass that saw Ready on both sides of this
        // would otherwise save its model-less result as final. The generation
        // moves too, so a repair before the pass ends cannot hide the loss.
        synchronized(lock) {
            if (_state.value == State.Ready) {
                generation++
                _state.value = State.Missing
            }
        }
        request(force = false, explicit = false)
        throw FileNotFoundException("${model.fileName} has not been downloaded yet")
    }

    /** Settings' Download / Retry: fetch whatever is missing now, whether or not Automix is on. */
    fun download() = request(force = true, explicit = true)

    /**
     * Bumped each time the models are deleted. A pass that reads the models as
     * ready before and after but saw this change in between ran (part of the
     * way) without them, and is treated as model-less.
     */
    @Volatile
    var generation: Int = 0
        private set

    /** Whether both models are ready, and in which [generation]: one coherent reading. */
    data class Readiness(val ready: Boolean, val generation: Int)

    /** [state] and [generation] read together; [delete] changes both under the same lock. */
    fun readiness(): Readiness = synchronized(lock) {
        Readiness(readyFor(_state.value, survivorsUsable), generation)
    }

    /**
     * After a Delete that could not remove everything: whether what stayed is
     * still the whole, verified pair, which the trackers can go on opening
     * while the row reports the failed delete.
     */
    private var survivorsUsable = false

    /** Whether the models count as ready in [state]: Ready, or a failed Delete that left both intact. */
    internal fun readyFor(state: State, survivorsUsable: Boolean): Boolean =
        state == State.Ready || (state == State.DeleteFailed && survivorsUsable)

    /** What [delete] did. */
    enum class DeleteOutcome {
        /** A transfer was running; nothing was touched and [delete]'s callback did not run. */
        REFUSED,
        DELETED,
        /** Some of the files could not be removed; the row offers Delete again. */
        INCOMPLETE,
    }

    /**
     * Settings' Delete: removes both models (and any half-finished download)
     * to free the space. Refused while a download is running. The caller turns
     * Automix off first; with it off, only Download / Retry fetches them again
     * (see [fetchGate]).
     */
    fun delete(onAccepted: () -> Unit = {}): DeleteOutcome {
        val left = synchronized(lock) {
            // The check and the acceptance are one step: no transfer can start
            // in between, and [onAccepted] (Settings turns AutoMix off there)
            // runs only for a Delete that goes ahead. Requests it sets off wait
            // on this lock and find AutoMix off.
            if (job?.isActive == true) return DeleteOutcome.REFUSED
            onAccepted()
            generation++
            resumeExplicit = false
            val targets = ALL.flatMap { model ->
                listOfNotNull(fileFor(model), fileFor(model)?.let { File(it.parentFile, "${model.fileName}.part") })
            } + (filesDir?.let(::extractorLeftovers) ?: emptyList())
            val left = deleteAll(targets)
            failedAt = 0L
            retryJob?.cancel()
            // Only what went is forgotten: a file Delete could not remove is
            // unchanged, and its known hash still vouches for it.
            targets.filterNot(left::contains).forEach(verified::forget)
            // A Delete that left anything behind says so, even when what stayed
            // is still the whole pair: the trackers may go on using it
            // ([readiness]), but the space was not freed. Read from known
            // hashes only: Delete is a tap, so nothing is hashed here.
            survivorsUsable = left.isNotEmpty() && ALL.all(::knownPresent)
            _state.value = if (left.isNotEmpty()) State.DeleteFailed else State.Missing
            left
        }
        if (left.isNotEmpty()) {
            Log.w(TAG, "Automix models not fully deleted: ${left.joinToString { it.name }} remain")
            return DeleteOutcome.INCOMPLETE
        }
        Log.i(TAG, "Automix models deleted")
        return DeleteOutcome.DELETED
    }

    /** Deletes [files]; returns those still there afterwards. One already absent counts as removed. */
    internal fun deleteAll(files: List<File>): List<File> = files.filter { file -> !file.delete() && file.exists() }

    private fun fileFor(model: Model): File? = filesDir?.let { File(it, model.fileName) }

    /**
     * What an older build's APK extractor left in [dir]: staging copies
     * (`<model>.unpack-<n>`) from a copy it stopped mid-way, and the
     * `<model>.sha256` digest it recorded beside each model. Never a model file.
     */
    internal fun extractorLeftovers(dir: File): List<File> =
        dir.listFiles { file ->
            ALL.any { file.name.startsWith("${it.fileName}.unpack-") || file.name == "${it.fileName}.sha256" }
        }?.toList().orEmpty()

    /**
     * Whether any model file is on disk, whole or not — a finished model, or
     * the `.part` of one a stopped process was still writing: Delete still
     * has something to free.
     */
    fun anyOnDisk(): Boolean = filesDir?.let(::anyOnDiskIn) ?: false

    internal fun anyOnDiskIn(dir: File): Boolean = ALL.any { model ->
        File(dir, model.fileName).exists() || File(dir, "${model.fileName}.part").exists()
    }

    /** Where an extracted model records the digest of the weights it was unpacked from. */
    private fun digestFileOf(file: File): File = File(file.parentFile, "${file.name}.sha256")

    /**
     * Whether [file] is [model] as this build ships it. The size alone is not
     * enough: an update can ship new weights of the same size, and the stale
     * extracted file was kept. So the digest recorded beside it has to match
     * the bundled model's too.
     */
    internal fun extractedIsCurrent(file: File, model: Model): Boolean {
        if (file.length() != model.bytes) return false
        val recorded = digestFileOf(file)
        return recorded.isFile && runCatching { recorded.readText().trim() }.getOrNull() == model.sha256
    }

    private val verified = VerifiedFiles()

    /**
     * Whether [model] is on disk and intact: the right size and SHA-256. A
     * file damaged after it was put in place (storage corruption, a partial
     * restore) can keep its size. The digest is worked out once per change of
     * the file and remembered, so repeat calls cost two stats; the first one
     * reads the whole file, so it is only ever made off the main thread.
     */
    private fun isPresent(model: Model): Boolean {
        val file = fileFor(model) ?: return false
        return verified.matches(file, model.bytes, model.sha256)
    }

    /**
     * [isPresent] from what is already known, never hashing: for [request],
     * which a tap reaches on the main thread. Unknown counts as not yet: the
     * fetch job then checks properly, off it.
     */
    private fun knownPresent(model: Model): Boolean {
        val file = fileFor(model) ?: return false
        return verified.known(file, model.bytes, model.sha256) == true
    }

    /**
     * Starts a fetch of whatever is missing. [explicit] is a tap in settings,
     * which only offline mode refuses; anything else needs Automix on and
     * waits for a connection the Wi-Fi-only download setting allows.
     */
    private fun request(force: Boolean, explicit: Boolean) {
        synchronized(lock) {
            if (filesDir == null) return
            if (job?.isActive == true) {
                val kept = pendingRequest
                pendingRequest = PendingRequest(
                    force = force || kept?.force == true,
                    explicit = explicit || kept?.explicit == true,
                    generation = generation,
                )
                return
            }
            if (ALL.all(::knownPresent)) {
                _state.value = State.Ready
                return
            }
            when (
                fetchGate(
                    explicit = explicit,
                    automixOn = AppSettings.smartFadeEnabled.value,
                    // The manual switch read directly as well: it is restored
                    // as AppSettings starts, but [AppSettings.effectiveOffline]
                    // reads false until its combine first runs, and the
                    // install-time request at launch came in before that and
                    // fetched the models with offline mode on.
                    offline = offlineNow(),
                    downloadsAllowedNow = { AppSettings.downloadsAllowedNow },
                )
            ) {
                FetchGate.OFFLINE -> {
                    _state.value = State.Failed
                    return
                }
                FetchGate.HOLD -> return
                FetchGate.FETCH -> Unit
            }
            if (!force) {
                val wait = cooldownLeft(failedAt, SystemClock.elapsedRealtime())
                if (wait > 0) {
                    // Nothing else is sure to ask again once it runs out: a
                    // track with a usable DSP-only result never opens a
                    // tracker. So one attempt waits for it; [request] then
                    // rechecks AutoMix, the connection and what is missing.
                    if (retryJob?.isActive != true) {
                        retryJob = scope.launch {
                            delay(wait)
                            request(force = false, explicit = false)
                        }
                    }
                    return
                }
            }
            // Started only once it is [job], so its `finally` can never run
            // before the assignment and see a job that is not itself.
            val transfer = scope.launch(start = CoroutineStart.LAZY) {
                try {
                    fetchMissing(explicit)
                } finally {
                    // Under the lock, in one step: the transfer stops counting
                    // as running, and the request kept meanwhile is taken and
                    // run. A request after this sees no transfer and starts its
                    // own; none can land in between and be left behind, and no
                    // Delete can slip in before the replay. One kept from
                    // before a Delete is dropped: the models were removed on
                    // purpose. (The lock is reentrant, so [request] may take it.)
                    synchronized(lock) {
                        job = null
                        val next = pendingRequest
                        pendingRequest = null
                        if (next != null && next.generation == generation) {
                            request(force = next.force, explicit = next.explicit)
                        }
                    }
                }
            }
            job = transfer
            transfer.start()
        }
    }

    /** How long a failure at [failedAt] still holds back a fetch nobody tapped for; 0 once it does not. */
    internal fun cooldownLeft(failedAt: Long, now: Long): Long =
        if (failedAt == 0L) 0L else (RETRY_AFTER_MS - (now - failedAt)).coerceAtLeast(0L)

    internal enum class FetchGate { FETCH, HOLD, OFFLINE }

    /**
     * Whether a [request] may start a fetch. Only a tap on Download / Retry or
     * Automix being on asks for the models: a tracker that finds none while
     * Automix is off (an analysis already queued when it was switched off, or
     * one after Delete) must not fetch the 32 MB the listener just removed.
     */
    internal fun fetchGate(
        explicit: Boolean,
        automixOn: Boolean,
        offline: Boolean,
        downloadsAllowedNow: () -> Boolean,
    ): FetchGate = when {
        explicit -> if (offline) FetchGate.OFFLINE else FetchGate.FETCH
        !automixOn -> FetchGate.HOLD
        // Offline mode holds a fetch nobody tapped for, even on a connection
        // [downloadsAllowedNow] would allow: at launch the manual switch is on
        // before [AppSettings.effectiveOffline] has caught up.
        offline -> FetchGate.HOLD
        !downloadsAllowedNow() -> FetchGate.HOLD
        else -> FetchGate.FETCH
    }

    private fun fetchMissing(explicit: Boolean) {
        val missing = ALL.filterNot(::isPresent)
        // All there once hashed: nothing to fetch, and no Downloading to show.
        if (missing.isEmpty()) {
            _state.value = State.Ready
            return
        }
        val total = missing.sumOf { it.bytes }.toFloat()
        var done = 0L
        val bytes = missing.sumOf { it.bytes }
        _state.value = State.Downloading(0f, bytes)
        try {
            for (model in missing) {
                fetch(model, explicit) { read ->
                    _state.value = State.Downloading(((done + read) / total).coerceIn(0f, 1f), bytes)
                }
                done += model.bytes
            }
            synchronized(lock) {
                failedAt = 0L
                resumeExplicit = false
            }
            _state.value = State.Ready
            Log.i(TAG, "Automix models ready")
        } catch (e: OfflineStop) {
            // Not a failure: no cooldown and no retry timer. Turning offline
            // mode off again asks for the models through [install]'s collector,
            // which carries a tapped Download on even with AutoMix off.
            Log.i(TAG, "Automix model download stopped: offline mode on")
            if (explicit) resumeExplicit = true
            _state.value = if (ALL.all(::isPresent)) State.Ready else State.Missing
        } catch (e: HeldStop) {
            // An automatic fetch the connection no longer allows (Wi-Fi only,
            // now on a metered network): stopped, not failed. What finished
            // stays; the collector asks again when the connection allows it.
            Log.i(TAG, "Automix model download held: the connection no longer allows it")
            _state.value = if (ALL.all(::isPresent)) State.Ready else State.Missing
        } catch (e: Exception) {
            resumeExplicit = false
            Log.w(TAG, "Automix model download failed", e)
            synchronized(lock) {
                failedAt = SystemClock.elapsedRealtime()
                // The retry is armed here, from the failure, for the end of its
                // cooldown: nothing else is sure to ask again. One timer, for
                // the latest failure; [request] rechecks the gate when it runs.
                retryJob?.cancel()
                retryJob = scope.launch {
                    delay(RETRY_AFTER_MS)
                    request(force = false, explicit = false)
                }
            }
            _state.value = State.Failed
        }
    }

    /** Offline mode as [request] reads it: the manual switch, or the effective state once it has caught up. */
    private fun offlineNow(): Boolean = AppSettings.offlineMode.value || AppSettings.effectiveOffline.value

    /** A transfer stopped because offline mode came on; the partial file goes like any other. */
    internal class OfflineStop : IOException("offline mode turned on")

    /** An automatic transfer stopped because the connection no longer allows it; not a failure. */
    internal class HeldStop : IOException("automatic download no longer allowed on this connection")

    /**
     * A tapped Download that offline mode cut short: resumed by [install]'s
     * collector once the connection is back. Cleared by a finished or failed
     * transfer and by [delete].
     */
    @Volatile private var resumeExplicit = false

    /**
     * What [install]'s collector asks for on a change of AutoMix or the
     * connection, as (force, explicit), or nothing. AutoMix switched on forces
     * past a recent failure; a tapped Download that was interrupted is asked
     * for again as explicit, with AutoMix on or off, once not offline.
     */
    internal fun resumeRequest(on: Boolean, wasOn: Boolean, offline: Boolean, resumeExplicit: Boolean): Pair<Boolean, Boolean>? =
        when {
            on -> (!wasOn || (resumeExplicit && !offline)) to (resumeExplicit && !offline)
            resumeExplicit && !offline -> true to true
            else -> null
        }

    /** Whether an automatic fetch may still go out now; an explicit one keeps the metered-connection override. */
    private fun automaticStillAllowed(): Boolean =
        fetchGate(
            explicit = false,
            automixOn = AppSettings.smartFadeEnabled.value,
            offline = offlineNow(),
            downloadsAllowedNow = { AppSettings.downloadsAllowedNow },
        ) == FetchGate.FETCH

    private fun fetch(model: Model, explicit: Boolean, progress: (Long) -> Unit) {
        val target = fileFor(model) ?: return
        val part = File(target.parentFile, "${model.fileName}.part")
        val url = RELEASE_URL + model.fileName
        val request = Request.Builder().url(url).build()
        // Before the request as well as between reads: a model that starts
        // after offline mode came on is not fetched at all.
        if (offlineNow()) throw OfflineStop()
        // And the connection policy, for each model of an automatic fetch: one
        // admitted on Wi-Fi may find the phone on mobile data by the next.
        if (!explicit && !automaticStillAllowed()) throw HeldStop()
        Log.i(TAG, "Fetching $url")
        try {
            Http.client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) throw IOException("HTTP ${response.code} for ${model.fileName}")
                val body = response.body ?: throw IOException("Empty body for ${model.fileName}")
                val digest = MessageDigest.getInstance("SHA-256")
                var read = 0L
                body.byteStream().use { input ->
                    part.outputStream().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        var lastReport = 0L
                        while (true) {
                            // Offline mode turned on mid-transfer: stop here,
                            // between reads, rather than finish a download the
                            // listener has just said not to make.
                            if (offlineNow()) throw OfflineStop()
                            val n = input.read(buffer)
                            if (n < 0) break
                            output.write(buffer, 0, n)
                            digest.update(buffer, 0, n)
                            read += n
                            if (read > model.bytes) throw IOException("${model.fileName} is larger than expected")
                            if (read - lastReport >= 256 * 1024) {
                                lastReport = read
                                progress(read)
                            }
                        }
                    }
                }
                val hash = digest.digest().joinToString("") { "%02x".format(it) }
                if (read != model.bytes || hash != model.sha256) {
                    throw IOException("${model.fileName} failed verification ($read bytes, sha256 $hash)")
                }
            }
        } catch (e: Throwable) {
            // A stream that broke off, or ran past the published size, leaves a
            // partial file behind; only a verified model is ever kept.
            part.delete()
            throw e
        }
        if (!part.renameTo(target)) {
            part.delete()
            throw IOException("Could not move ${model.fileName} into place")
        }
        // Just verified while streaming: no second read of the whole file.
        verified.record(target, model.sha256)
        progress(model.bytes)
    }
}

private fun ByteArray.toHex(): String {
    val digits = "0123456789abcdef"
    val out = CharArray(size * 2)
    for (i in indices) {
        val b = this[i].toInt() and 0xff
        out[i * 2] = digits[b ushr 4]
        out[i * 2 + 1] = digits[b and 0x0f]
    }
    return String(out)
}

/** The SHA-256 of [file], hex, read in 64 KB blocks. */
internal fun sha256Of(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            digest.update(buffer, 0, n)
        }
    }
    return digest.digest().toHex()
}

/**
 * Which files have been checked against which SHA-256, keyed by path, length
 * and modification time, so a file is hashed once per change rather than on
 * every check. A failed check is remembered too: a damaged copy is not read
 * again on every analysis pass, only once it changes (a fresh download).
 */
internal class VerifiedFiles(private val hash: (File) -> String = ::sha256Of) {
    private class Entry(val length: Long, val lastModified: Long, val sha256: String, val ok: Boolean)

    private val entries = ConcurrentHashMap<String, Entry>()

    /** Blocking: on first sight of [file] (or after it changed) this reads it whole. */
    fun matches(file: File, bytes: Long, sha256: String): Boolean {
        val length = file.length()
        // Missing or the wrong size: no read needed, nothing worth remembering.
        if (length != bytes) return false
        val lastModified = file.lastModified()
        val path = file.absolutePath
        entries[path]?.let { cached ->
            if (cached.length == length && cached.lastModified == lastModified && cached.sha256 == sha256) return cached.ok
        }
        val ok = runCatching { hash(file) }.getOrNull() == sha256
        // Keyed by the stat taken before the read: a change during it shows up
        // as a new key on the next check, never as a stale pass.
        entries[path] = Entry(length, lastModified, sha256, ok)
        return ok
    }

    /** What is known of [file] without reading it: the remembered result for it as it is now, or null. */
    fun known(file: File, bytes: Long, sha256: String): Boolean? {
        val length = file.length()
        if (length != bytes) return false
        val cached = entries[file.absolutePath] ?: return null
        return if (cached.length == length && cached.lastModified == file.lastModified() && cached.sha256 == sha256) cached.ok else null
    }

    /** Forgets [file]: it was removed or replaced, so what was known of it no longer holds. */
    fun forget(file: File) {
        entries.remove(file.absolutePath)
    }

    /** [file] was just written and verified as [sha256] by its writer. */
    fun record(file: File, sha256: String) {
        entries[file.absolutePath] = Entry(file.length(), file.lastModified(), sha256, ok = true)
    }

    fun clear() = entries.clear()
}
