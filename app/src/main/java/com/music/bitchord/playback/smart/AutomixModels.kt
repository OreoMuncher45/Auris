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

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Guards [machine], and with it every decision: see [transition]. */
    private val lock = Any()
    @Volatile private var filesDir: File? = null

    /** Every decision's state; read and replaced only inside [transition] (or [delete], under the same lock). */
    private var machine = ModelsMachine.State()
    /** AutoMix as the last settings change was applied with; see [applyLocked]. Under [lock]. */
    private var appliedAutomixOn: Boolean? = null

    /** The model request in flight, cancelled when offline mode turns on. Under [lock]. */
    private var activeCall: okhttp3.Call? = null

    /** The running transfer, for the coroutine handle only: whether one runs is [machine]'s to say. */
    private var job: Job? = null

    /** The one retry timer, armed and cancelled by [ModelsMachine.Effect]s. */
    private var retryJob: Job? = null

    /** The running transfer's progress, shown while [machine] is downloading. */
    @Volatile private var downloadFraction = 0f
    @Volatile private var downloadBytes = 0L

    /**
     * Applies [event] to [machine] under the lock, publishes the new state and
     * carries out what it asks for. The one place state changes: two events
     * never interleave, so every ordering of a stop, a tap, a change of
     * setting and a Delete is one the machine (and its test) decides.
     *
     * With [verify], each model is hashed first, before the lock and off the
     * main thread (every caller that passes it is on a worker); under the lock
     * the pair is then read from those known hashes, two stats per model, so
     * the lock is never held across a hash and a Delete in between is seen.
     */
    private fun transition(event: ModelsMachine.Event, verify: Boolean = true) {
        if (verify) ALL.forEach { isPresent(it) }
        synchronized(lock) { applyLocked(event) }
    }

    /** [transition]'s body, for a caller already holding the lock ([delete]). */
    private fun applyLocked(event: ModelsMachine.Event) {
        val env = env()
        // A settings change says what AutoMix was before it from the value the
        // last one was applied with, read in the same snapshot as this one's
        // [ModelsMachine.Env.automixOn]: a collector's own record can lag the
        // flag, and take the first activation's bypass twice.
        val applied = if (event is ModelsMachine.Event.SettingsChanged) {
            ModelsMachine.Event.SettingsChanged(wasOn = appliedAutomixOn ?: event.wasOn).also { appliedAutomixOn = env.automixOn }
        } else {
            event
        }
        val (next, effects) = ModelsMachine.reduce(machine, env, applied)
        machine = next
        publish()
        effects.forEach(::perform)
    }

    private fun env() = ModelsMachine.Env(
        automixOn = AppSettings.smartFadeEnabled.value,
        // The manual switch read directly as well: it is restored as
        // AppSettings starts, but [AppSettings.effectiveOffline] reads false
        // until its combine first runs, and the install-time request at launch
        // came in before that and fetched the models with offline mode on.
        offline = offlineNow(),
        connectionAllows = AppSettings.downloadsAllowedNow,
        verification = knownVerification(),
        now = SystemClock.elapsedRealtime(),
    )

    private fun publish() {
        _usable.value = machine.ready
        _downloadFailed.value = machine.failed && !machine.ready
        _state.value = when (machine.phase) {
            ModelsMachine.Phase.READY -> State.Ready
            ModelsMachine.Phase.MISSING -> State.Missing
            ModelsMachine.Phase.FAILED -> State.Failed
            ModelsMachine.Phase.DELETE_FAILED -> State.DeleteFailed
            ModelsMachine.Phase.DOWNLOADING -> State.Downloading(downloadFraction, downloadBytes)
        }
    }

    private fun perform(effect: ModelsMachine.Effect) {
        when (effect) {
            is ModelsMachine.Effect.StartTransfer -> startTransfer(effect.explicit, effect.token)
            is ModelsMachine.Effect.ArmRetry -> {
                retryJob?.cancel()
                retryJob = scope.launch {
                    delay(effect.delayMs)
                    transition(ModelsMachine.Event.RetryDue(effect.token))
                }
            }
            ModelsMachine.Effect.CancelRetry -> retryJob?.cancel()
            ModelsMachine.Effect.Reverify -> scope.launch { transition(ModelsMachine.Event.Launched) }
            // Answered by [delete] itself, which asked.
            ModelsMachine.Effect.DeleteFiles, ModelsMachine.Effect.RefuseDelete -> Unit
        }
    }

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
            // first check of each model hashes it.
            transition(ModelsMachine.Event.Launched)
            // What AutoMix was before each change is read under the lock
            // (see [applyLocked]); the first change finds it off.
            combine(
                AppSettings.smartFadeEnabled,
                AppSettings.meteredConnection,
                AppSettings.wifiOnlyDownloads,
                AppSettings.effectiveOffline,
                AppSettings.offlineMode,
            ) { _, _, _, _, _ -> Unit }.collect {
                // Offline mode on: the request a transfer is blocked in goes
                // now, not when its read times out (see [fetch]).
                if (offlineNow()) synchronized(lock) { activeCall }?.cancel()
                transition(ModelsMachine.Event.SettingsChanged(wasOn = false))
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
        // A pair that no longer checks out stops being usable now, in a new
        // generation, whether or not a download may run ([ModelsMachine]).
        transition(ModelsMachine.Event.Lost)
        throw FileNotFoundException("${model.fileName} has not been downloaded yet")
    }

    /** Settings' Download / Retry: fetch whatever is missing now, whether or not Automix is on. */
    fun download() {
        // A tap arrives on the main thread: the pair is checked on a worker
        // first, so a model not yet hashed this launch is not taken for missing.
        // The generation it was tapped in travels with it: a Delete that
        // gets in first makes it stale, and it is dropped.
        val asked = generation
        val offline = offlineNow()
        scope.launch {
            transition(ModelsMachine.Event.Ask(force = true, explicit = true, generation = asked, offlineAtTap = offline))
        }
    }

    /**
     * Moves on with each Delete and each confirmed loss. A pass that reads the
     * models as ready before and after but saw this change in between ran
     * (part of the way) without them, and is treated as model-less.
     */
    val generation: Int get() = synchronized(lock) { machine.generation }

    /** Whether both models are ready, and in which [generation]: one coherent reading. */
    data class Readiness(val ready: Boolean, val generation: Int)

    /** Readiness and [generation] read together, under the lock every change takes. */
    fun readiness(): Readiness = synchronized(lock) { Readiness(machine.ready, machine.generation) }

    /**
     * [readiness] after checking the pair is still on disk and intact, for an
     * analysis pass about to classify what it measured. A tracker opens its
     * model after [path] returns, so a file that went in that gap is only seen
     * here: reported as a loss (a new generation) before the reading is taken.
     * Off the main thread: stats and the hash cache, a hash only for a file
     * that changed.
     */
    fun confirmedReadiness(): Readiness {
        if (!ALL.all(::isPresent)) transition(ModelsMachine.Event.Lost)
        return readiness()
    }

    private val _downloadFailed = MutableStateFlow(false)

    /**
     * The last fetch failed and the pair is not usable: shown beside a failed
     * Delete as well, whose own message would otherwise hide it.
     */
    val downloadFailed: StateFlow<Boolean> = _downloadFailed.asStateFlow()

    private val _usable = MutableStateFlow(false)

    /** Whether the trackers may use the models now, for the settings row (which shows Download beside a failed Delete when not). */
    val usable: StateFlow<Boolean> = _usable.asStateFlow()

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
     * to free the space. Refused while a download is running. [onAccepted]
     * (Settings turns AutoMix off there) runs only for a Delete that goes
     * ahead, in the same step under the lock: requests it sets off wait and
     * find AutoMix off.
     */
    fun delete(onAccepted: () -> Unit = {}): DeleteOutcome {
        val left = synchronized(lock) {
            // Asked, refused or accepted, files removed and the result published
            // in one locked step: nothing reads or asks in between.
            val (accepted, effects) = ModelsMachine.reduce(machine, env(), ModelsMachine.Event.DeleteAsked)
            if (ModelsMachine.Effect.RefuseDelete in effects) return DeleteOutcome.REFUSED
            machine = accepted
            publish()
            effects.forEach(::perform)
            onAccepted()
            val targets = ALL.flatMap { model ->
                listOfNotNull(fileFor(model), fileFor(model)?.let { File(it.parentFile, "${model.fileName}.part") })
            } + (filesDir?.let(::extractorLeftovers) ?: emptyList())
            val left = deleteAll(targets)
            // Only what went is forgotten: a file Delete could not remove is
            // unchanged, and its known hash still vouches for it. Known hashes
            // only: Delete is a tap, so nothing is hashed here.
            targets.filterNot(left::contains).forEach(verified::forget)
            applyLocked(ModelsMachine.Event.Deleted(anyLeft = left.isNotEmpty()))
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
     * What the known hashes say of the pair, never hashing: any file known bad
     * (or absent) is NO; any changed since its hash, or never hashed, UNKNOWN.
     */
    private fun knownVerification(): ModelsMachine.Verification {
        val answers = ALL.map { model ->
            // No directory yet is a confirmed absence; a file not hashed since
            // it changed stays unknown (null), never folded into absent.
            val file = fileFor(model) ?: return@map false
            verified.known(file, model.bytes, model.sha256)
        }
        return when {
            answers.any { it == false } -> ModelsMachine.Verification.NO
            answers.any { it == null } -> ModelsMachine.Verification.UNKNOWN
            else -> ModelsMachine.Verification.YES
        }
    }


    /**
     * Runs the transfer the machine started. Its end, whatever it was, goes
     * back through [transition] as [ModelsMachine.Event.Ended] — from the
     * `finally`, so a cancelled job still ends — with the pair checked off
     * this thread.
     */
    private fun startTransfer(explicit: Boolean, token: Int) {
        // Started only once it is [job], so it can never end before the assignment.
        val transfer = scope.launch(start = CoroutineStart.LAZY) {
            var outcome = ModelsMachine.Outcome.FAILED
            try {
                outcome = fetchMissing(explicit, token)
            } finally {
                transition(ModelsMachine.Event.Ended(token, outcome))
            }
        }
        job = transfer
        transfer.start()
    }

    private fun fetchMissing(explicit: Boolean, token: Int): ModelsMachine.Outcome {
        val missing = ALL.filterNot(::isPresent)
        // All there once hashed: nothing to fetch, and no Downloading to show.
        if (missing.isEmpty()) return ModelsMachine.Outcome.SUCCESS
        val total = missing.sumOf { it.bytes }.toFloat()
        var done = 0L
        downloadBytes = missing.sumOf { it.bytes }
        downloadFraction = 0f
        transition(ModelsMachine.Event.Progress(token), verify = false)
        return try {
            for (model in missing) {
                fetch(model, explicit) { read ->
                    downloadFraction = ((done + read) / total).coerceIn(0f, 1f)
                    transition(ModelsMachine.Event.Progress(token), verify = false)
                }
                done += model.bytes
            }
            Log.i(TAG, "Automix models ready")
            ModelsMachine.Outcome.SUCCESS
        } catch (e: OfflineStop) {
            // Not a failure: no cooldown and no retry timer. The machine owes a
            // tapped Download a resume once the connection is back.
            Log.i(TAG, "Automix model download stopped: offline mode on")
            ModelsMachine.Outcome.OFFLINE_STOP
        } catch (e: HeldStop) {
            // An automatic fetch the connection no longer allows (Wi-Fi only,
            // now on a metered network): stopped, not failed. What finished
            // stays; a change of connection asks again.
            Log.i(TAG, "Automix model download held: the connection no longer allows it")
            ModelsMachine.Outcome.HELD
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            // Offline mode came on while a read was blocked and the connection
            // then broke under it: the same stop the loop's check would have
            // caught a moment later, not a failure (a tapped Download stays owed).
            if (e is IOException && offlineNow()) {
                Log.i(TAG, "Automix model download stopped mid-read: offline mode on")
                return ModelsMachine.Outcome.OFFLINE_STOP
            }
            Log.w(TAG, "Automix model download failed", e)
            ModelsMachine.Outcome.FAILED
        }
    }

    /** How long a failure at [failedAt] still holds back a fetch nobody tapped for; 0 once it does not. */
    internal fun cooldownLeft(failedAt: Long, now: Long): Long = ModelsMachine.cooldownLeft(failedAt, now)

    internal enum class FetchGate { FETCH, HOLD, OFFLINE }

    /**
     * Whether a fetch may go out: the same rules [ModelsMachine] applies, for
     * the transfer's own checks between models and reads. Only a tap on
     * Download / Retry or Automix being on asks for the models.
     */
    internal fun fetchGate(
        explicit: Boolean,
        automixOn: Boolean,
        offline: Boolean,
        downloadsAllowedNow: () -> Boolean,
    ): FetchGate = when {
        explicit -> if (offline) FetchGate.OFFLINE else FetchGate.FETCH
        !automixOn -> FetchGate.HOLD
        offline -> FetchGate.HOLD
        !downloadsAllowedNow() -> FetchGate.HOLD
        else -> FetchGate.FETCH
    }

    /** Offline mode as a fetch reads it: the manual switch, or the effective state once it has caught up. */
    private fun offlineNow(): Boolean = AppSettings.offlineMode.value || AppSettings.effectiveOffline.value

    /** A transfer stopped because offline mode came on; the partial file goes like any other. */
    internal class OfflineStop : IOException("offline mode turned on")

    /** An automatic transfer stopped because the connection no longer allows it; not a failure. */
    internal class HeldStop : IOException("automatic download no longer allowed on this connection")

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
            val call = Http.client.newCall(request)
            synchronized(lock) { activeCall = call }
            // Offline mode came on between the check above and the call being
            // held: cancelled here, as the collector would have.
            if (offlineNow()) call.cancel()
            call.execute().use { response ->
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
                            // And an automatic one the connection stopped
                            // allowing (Wi-Fi gone to metered) mid-file: a few
                            // flag reads per 64 KB, nothing more.
                            if (!explicit && !automaticStillAllowed()) throw HeldStop()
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
        } finally {
            synchronized(lock) { activeCall = null }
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
