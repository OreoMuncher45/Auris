package com.music.bitchord.playback.smart

import android.content.Context
import android.content.res.AssetManager
import android.os.SystemClock
import android.util.Log
import com.music.bitchord.data.Http
import com.music.bitchord.data.settings.AppSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import okhttp3.Request
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/**
 * Where Automix's two ONNX models come from.
 *
 * Today they ride in the APK and are unpacked into `filesDir` the first time a
 * tracker asks for one: ONNX Runtime wants a file it can memory-map, and an
 * asset inside the APK is not one.
 *
 * BitChord fetches them once from a release instead, the first time Automix
 * is switched on, so the APK is about 30 MB lighter for the many installs that
 * never use Automix. That path is here, behind [DOWNLOAD], and off until the
 * download source is decided: with it on, the copies land at the same
 * `filesDir` paths the APK unpacks to, so an install that had the bundled
 * models keeps them and downloads nothing. Turning it on also means setting
 * [RELEASE_URL] and leaving the `.onnx` assets out of the APK.
 *
 * Until a model is on disk the trackers simply find none, and Automix falls
 * back to plain crossfades, exactly as it does for any other analysis failure.
 */
object AutomixModels {

    /**
     * The one switch: false reads the models bundled in the APK, true fetches
     * them from [RELEASE_URL] on first use.
     */
    const val DOWNLOAD = false

    /**
     * The release the weights are fetched from, each attached as
     * `model_<file>`, or blank while the source is undecided. A copy is only
     * kept if it matches the size and SHA-256 below, so new weights need a new
     * app version, not just new assets.
     */
    private const val RELEASE_URL = ""

    class Model(val fileName: String, val bytes: Long, val sha256: String)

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

    /** Both models together, for a line that says what is being fetched. */
    val totalBytes: Long = ALL.sumOf { it.bytes }

    sealed interface State {
        data object Ready : State
        /** Not on disk, and nothing fetching them: Automix is off, or has not asked yet. */
        data object Missing : State
        data class Downloading(val fraction: Float) : State
        data object Failed : State
    }

    private val _state = MutableStateFlow<State>(if (DOWNLOAD) State.Missing else State.Ready)
    val state: StateFlow<State> = _state.asStateFlow()

    private const val TAG = "AutomixModels"

    /** After a failed fetch, how long an analysis pass waits before trying again on its own. */
    private const val RETRY_AFTER_MS = 2 * 60_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()
    @Volatile private var filesDir: File? = null
    @Volatile private var assets: AssetManager? = null
    private var job: Job? = null
    private var failedAt = 0L

    /**
     * Records where the models live. With [DOWNLOAD] on it also settles whether
     * they are already here and, whenever Automix is (or becomes) on without
     * them, starts fetching them.
     */
    fun install(context: Context) {
        synchronized(lock) {
            if (filesDir != null) return
            filesDir = context.applicationContext.filesDir
            assets = context.applicationContext.assets
        }
        if (!DOWNLOAD) return
        scope.launch {
            // Off the main thread (install runs from Application.onCreate): the
            // first check of each model hashes it.
            if (ALL.all(::isPresent)) {
                // Published under the lock delete() holds while it removes the
                // files and sets Missing, after checking again: a delete that
                // ran during the hash above has emptied the disk, so it is not
                // overwritten by a stale Ready. The recheck is two stats per
                // model, since the hashes were just cached.
                synchronized(lock) {
                    if (ALL.all(::isPresent)) _state.value = State.Ready
                }
            }
            AppSettings.smartFadeEnabled.collect { on ->
                // Switching Automix on is the user asking for it now, so a
                // recent failure does not hold this attempt back.
                if (on) request(force = true)
            }
        }
    }

    /**
     * The path of [model] on disk, for a tracker about to open it.
     *
     * Bundled, unpacked from the APK the first time it is asked for. Downloaded,
     * throws [FileNotFoundException] while it is not there yet — the trackers
     * treat that like any unreadable model and produce nothing — and makes sure
     * a fetch is under way so a later pass finds it.
     */
    fun path(model: Model): String {
        val file = fileFor(model) ?: throw FileNotFoundException("AutomixModels.install was never called")
        if (!DOWNLOAD) return unpacked(model, file)
        if (isPresent(model)) return file.absolutePath
        request(force = false)
        throw FileNotFoundException("${model.fileName} has not been downloaded yet")
    }

    /** A Download / Retry action: fetch whatever is missing now, whether or not Automix is on. */
    fun download() {
        if (DOWNLOAD) request(force = true)
    }

    /**
     * A Delete action: removes both models (and any half-finished download) to
     * free the space. Refused while a download is running, and with nothing to
     * delete while the models are bundled. The caller turns Automix off first,
     * or the next analysis pass would fetch them straight back.
     */
    fun delete(): Boolean {
        if (!DOWNLOAD) return false
        synchronized(lock) {
            if (job?.isActive == true) return false
            for (model in ALL) {
                fileFor(model)?.let { file ->
                    file.delete()
                    File(file.parentFile, "${model.fileName}.part").delete()
                }
            }
            verified.clear()
            failedAt = 0L
            _state.value = State.Missing
        }
        Log.i(TAG, "Automix models deleted")
        return true
    }

    private fun fileFor(model: Model): File? = filesDir?.let { File(it, model.fileName) }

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

    /** The bundled copy, unpacked once; a copy cut short by a crash is the wrong size and unpacked again. */
    private fun unpacked(model: Model, file: File): String {
        synchronized(model) {
            // One extraction per model at a time, so the stages found here are no
            // other caller's: a stage left by a process killed mid-copy (up to the
            // model's whole size) is removed before anything is checked, and never
            // piles up across launches.
            file.parentFile?.listFiles { stage -> stage.name.startsWith("${model.fileName}.unpack-") }
                ?.forEach { it.delete() }
            if (!extractedIsCurrent(file, model)) {
                // Gone before the new file goes in: a kill part way leaves no
                // record claiming the old file is current.
                digestFileOf(file).delete()
                val source = assets ?: throw FileNotFoundException("AutomixModels.install was never called")
                // Unpacked aside and renamed into place, so a reader opening the
                // model while another call unpacks it sees the old whole file or
                // the new one, never one being truncated and rewritten.
                val staging = File(file.parentFile, "${model.fileName}.unpack-${System.nanoTime()}")
                try {
                    source.open(model.fileName).use { input ->
                        staging.outputStream().use { output -> input.copyTo(output) }
                    }
                    if (staging.renameTo(file)) {
                        // Only once these weights are the file in place: written
                        // after a failed move, the new digest would vouch for the
                        // old weights of the same size, and they would never be
                        // unpacked again.
                        digestFileOf(file).writeText(model.sha256)
                    } else if (!extractedIsCurrent(file, model)) {
                        // A failed move leaves the old file, which may be the old
                        // weights at the same size: returned only if the file in
                        // place is this build's (another caller's install), never
                        // just because its size matches.
                        throw java.io.IOException("could not move ${model.fileName} into place")
                    }
                } finally {
                    staging.delete()
                }
            }
            return file.absolutePath
        }
    }

    private val verified = VerifiedFiles()

    /**
     * Whether the downloaded copy of [model] is on disk and intact: the right
     * size and SHA-256. A file damaged after it was put in place (storage
     * corruption, a partial restore) can keep its size. The digest is worked
     * out once per change of the file and remembered, so repeat calls cost two
     * stat calls; the first one reads the whole file, so callers stay off the
     * main thread.
     */
    private fun isPresent(model: Model): Boolean {
        val file = fileFor(model) ?: return false
        return verified.matches(file, model.bytes, model.sha256)
    }

    private fun request(force: Boolean) {
        synchronized(lock) {
            if (filesDir == null || job?.isActive == true) return
            if (!force && failedAt != 0L && SystemClock.elapsedRealtime() - failedAt < RETRY_AFTER_MS) return
            // The presence check hashes on first sight of a file, so it runs in
            // the job, never on the caller's thread (download() is a UI action).
            job = scope.launch {
                if (ALL.all(::isPresent)) _state.value = State.Ready else fetchMissing()
            }
        }
    }

    private fun fetchMissing() {
        val missing = ALL.filterNot(::isPresent)
        val total = missing.sumOf { it.bytes }.toFloat()
        var done = 0L
        _state.value = State.Downloading(0f)
        try {
            for (model in missing) {
                fetch(model) { read ->
                    _state.value = State.Downloading(((done + read) / total).coerceIn(0f, 1f))
                }
                done += model.bytes
            }
            synchronized(lock) { failedAt = 0L }
            _state.value = State.Ready
            Log.i(TAG, "Automix models ready")
        } catch (e: Exception) {
            Log.w(TAG, "Automix model download failed", e)
            synchronized(lock) { failedAt = SystemClock.elapsedRealtime() }
            _state.value = State.Failed
        }
    }

    private fun fetch(model: Model, progress: (Long) -> Unit) {
        val target = fileFor(model) ?: return
        if (RELEASE_URL.isBlank()) throw IOException("No download source for ${model.fileName}")
        val part = File(target.parentFile, "${model.fileName}.part")
        val url = RELEASE_URL + model.fileName
        val request = Request.Builder().url(url).build()
        Log.i(TAG, "Fetching $url")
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
            val hash = digest.digest().toHex()
            if (read != model.bytes || hash != model.sha256) {
                part.delete()
                throw IOException("${model.fileName} failed verification ($read bytes, sha256 $hash)")
            }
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

    /** [file] was just written and verified as [sha256] by its writer. */
    fun record(file: File, sha256: String) {
        entries[file.absolutePath] = Entry(file.length(), file.lastModified(), sha256, ok = true)
    }

    fun clear() = entries.clear()
}
