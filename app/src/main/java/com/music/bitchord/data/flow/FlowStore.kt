package com.music.bitchord.data.flow

import android.content.Context
import android.content.SharedPreferences
import com.music.bitchord.BuildConfig
import com.music.bitchord.data.flow.FlowConfig
import com.music.bitchord.data.flow.FlowMood
import com.music.bitchord.data.flow.FlowTuner
import com.music.bitchord.data.model.Song
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Flow persistence: mood, tuner, bans and skip signals.
 *
 * Own prefs file so Flow state survives AppSettings imports/exports.
 * Skips are counts (demote after 2, exclude after 3); bans are permanent
 * until unbanned from the Tuner. Capped so the files stay small.
 */
object FlowStore {

    private lateinit var prefs: SharedPreferences

    private const val FILE = "bitchord_flow"
    private const val KEY_MOOD = "flow_mood"
    private const val KEY_DISCOVERY = "flow_discovery"
    private const val KEY_MEMORY = "flow_memory"
    private const val KEY_EXCLUDED_GENRES = "flow_excluded_genres"
    private const val KEY_SIMILAR_LIKED = "flow_similar_liked"
    private const val KEY_BANNED = "flow_banned"
    private const val KEY_SKIPS = "flow_skips"
    private const val KEY_SEED_CURSOR = "flow_seed_cursor"

    private const val MAX_BANNED = 200
    private const val MAX_SKIPS = 300

    private val _mood = MutableStateFlow(FlowMood.FLOW)
    val mood: StateFlow<FlowMood> = _mood.asStateFlow()

    private val _tuner = MutableStateFlow(FlowTuner())
    val tuner: StateFlow<FlowTuner> = _tuner.asStateFlow()

    val config: FlowConfig get() = FlowConfig(_mood.value, _tuner.value)

    private val _bannedIds = MutableStateFlow<Set<String>>(emptySet())
    val bannedIds: StateFlow<Set<String>> = _bannedIds.asStateFlow()

    private val _skipCounts = MutableStateFlow<Map<String, Int>>(emptyMap())
    val skipCounts: StateFlow<Map<String, Int>> = _skipCounts.asStateFlow()

    /** Rotating radio-seed cursor for endless top-ups. */
    var seedCursor: Int = 0
        private set

    // ── Persisted queue ─────────────────────────────────────────────
    //
    // The mix itself survives restarts: videoId + display fields per
    // track, capped so the prefs file stays small. Streams are resolved
    // at play time from the id, so nothing playback needs is stored.
    // Fresh for a day; older snapshots rebuild on next use.

    private const val KEY_FLOW_SNAPSHOT = "flow_snapshot"
    private const val KEY_FLOW_SNAPSHOT_PACKED = "flow_snapshot_packed"
    private const val KEY_FLOW_BUILT_AT = "flow_built_at"
    private const val KEY_FLOW_SNAPSHOT_VERSION = "flow_snapshot_version"
    private const val KEY_FLOW_SNAPSHOT_APP = "flow_snapshot_app"
    private const val KEY_FLOW_SNAPSHOT_ALGORITHM = "flow_snapshot_algorithm"
    private const val KEY_FLOW_SNAPSHOT_LISTENER = "flow_snapshot_listener"
    private const val SNAPSHOT_FIELD_SEP = "\u001d"

    /**
     * The shape of a stored mix.
     *
     * Bumped whenever what a snapshot holds changes. A snapshot written by an
     * older build is read back as if it were current otherwise, and the mix
     * the listener sees is the one the previous build built.
     */
    private const val SNAPSHOT_VERSION = 3

    /** A snapshot older than this rebuilds instead of restoring. */
    const val FLOW_TTL_MS = 24L * 60 * 60 * 1000

    /** A mix older than this rebuilds itself in the background, hourly. */
    const val FLOW_AUTO_REFRESH_MS = 60L * 60 * 1000

    private fun snapshotOwnerDigest(listener: String?, spotifyToken: String?): String {
        val ytPart = listener?.let { "yt:$it" } ?: "yt:guest"
        val spPart = spotifyToken?.takeIf { it.isNotBlank() }?.let { "sp:$it" } ?: "sp:none"
        val raw = "$ytPart\u0000$spPart"
        return java.security.MessageDigest.getInstance("SHA-256")
            .digest(raw.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(java.util.Locale.ROOT, it) }
    }

    /** Age of the stored mix for [listener] and [spotifyToken], or null when there is none. */
    fun snapshotAgeMs(
        listener: String? = com.music.bitchord.data.innertube.Innertube.listener,
        spotifyToken: String? = com.music.bitchord.data.settings.AppSettings.spotifySessionStamp().token,
    ): Long? =
        readSnapshot(listener, spotifyToken)?.let { (_, builtAt) -> System.currentTimeMillis() - builtAt }

    fun saveSnapshot(
        songs: List<Song>,
        listener: String? = com.music.bitchord.data.innertube.Innertube.listener,
        spotifyToken: String? = com.music.bitchord.data.settings.AppSettings.spotifySessionStamp().token,
    ) {
        if (!this::prefs.isInitialized || songs.isEmpty()) return
        val builtAt = System.currentTimeMillis()
        val digest = snapshotOwnerDigest(listener, spotifyToken)
        val packed = listOf(
            SNAPSHOT_VERSION.toString(),
            FlowEngine.ALGORITHM_VERSION.toString(),
            digest,
            builtAt.toString(),
            encodeFlowSnapshot(songs),
        ).joinToString(SNAPSHOT_FIELD_SEP)
        prefs.edit()
            .putString(KEY_FLOW_SNAPSHOT_PACKED, packed)
            .remove(KEY_FLOW_SNAPSHOT)
            .remove(KEY_FLOW_BUILT_AT)
            .remove(KEY_FLOW_SNAPSHOT_VERSION)
            .remove(KEY_FLOW_SNAPSHOT_APP)
            .remove(KEY_FLOW_SNAPSHOT_ALGORITHM)
            .remove(KEY_FLOW_SNAPSHOT_LISTENER)
            .apply()
    }

    /**
     * The stored mix and when it was built, or null when there is none.
     *
     * A mix written by another build, or by another shape of mix, is not
     * restored: it is dropped, and the next use builds a fresh one. The file
     * is preferences, so it outlives an update — restoring yesterday's mix
     * after today's build is how the old layout came back with the old
     * contents.
     *
     * A mix built by another *algorithm* is dropped the same way. The shape
     * can be the same and the mix still be another build's idea of a mix: the
     * seeds, the expander and the rule about repeats all changed when the
     * algorithm changed, and a stored mix from the old one is not what this
     * build would build today.
     */
    fun readSnapshot(
        listener: String? = com.music.bitchord.data.innertube.Innertube.listener,
        spotifyToken: String? = com.music.bitchord.data.settings.AppSettings.spotifySessionStamp().token,
    ): Pair<List<Song>, Long>? {
        if (!this::prefs.isInitialized) return null
        val packed = prefs.getString(KEY_FLOW_SNAPSHOT_PACKED, null)?.takeIf { it.isNotEmpty() }
            ?: return null
        val parts = packed.split(SNAPSHOT_FIELD_SEP, limit = 5)
        if (parts.size != 5) {
            clearSnapshot()
            return null
        }
        val version = parts[0].toIntOrNull() ?: 0
        if (version != SNAPSHOT_VERSION) {
            clearSnapshot()
            return null
        }
        val algorithm = parts[1].toIntOrNull() ?: 0
        if (algorithm != FlowEngine.ALGORITHM_VERSION) {
            clearSnapshot()
            return null
        }
        val storedOwner = parts[2]
        if (storedOwner != snapshotOwnerDigest(listener, spotifyToken)) {
            return null
        }
        val builtAt = parts[3].toLongOrNull() ?: return null
        val songs = decodeFlowSnapshot(parts[4])
        if (songs.isEmpty()) return null
        return songs to builtAt
    }

    /** Forgets the stored mix, so the next use builds a fresh one. */
    fun clearSnapshot() {
        if (!this::prefs.isInitialized) return
        prefs.edit()
            .remove(KEY_FLOW_SNAPSHOT_PACKED)
            .remove(KEY_FLOW_SNAPSHOT)
            .remove(KEY_FLOW_BUILT_AT)
            .remove(KEY_FLOW_SNAPSHOT_VERSION)
            .remove(KEY_FLOW_SNAPSHOT_APP)
            .remove(KEY_FLOW_SNAPSHOT_ALGORITHM)
            .remove(KEY_FLOW_SNAPSHOT_LISTENER)
            .apply()
    }

    fun init(context: Context) {
        if (this::prefs.isInitialized) return
        prefs = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        _mood.value = runCatching { FlowMood.valueOf(prefs.getString(KEY_MOOD, null) ?: "FLOW") }
            .getOrDefault(FlowMood.FLOW)
        _tuner.value = FlowTuner(
            discovery = prefs.getFloat(KEY_DISCOVERY, 0.35f),
            memory = prefs.getFloat(KEY_MEMORY, 0.5f),
            excludedGenres = prefs.getStringSet(KEY_EXCLUDED_GENRES, emptySet()).orEmpty(),
            similarLiked = prefs.getBoolean(KEY_SIMILAR_LIKED, true),
        )
        _bannedIds.value = prefs.getStringSet(KEY_BANNED, emptySet()).orEmpty().take(MAX_BANNED).toSet()
        _skipCounts.value = readSkips()
        seedCursor = prefs.getInt(KEY_SEED_CURSOR, 0)
    }

    fun setMood(mood: FlowMood) {
        _mood.value = mood
        if (this::prefs.isInitialized) prefs.edit().putString(KEY_MOOD, mood.name).apply()
    }

    fun setDiscovery(value: Float) {
        _tuner.value = _tuner.value.withDiscovery(value)
        if (this::prefs.isInitialized) prefs.edit().putFloat(KEY_DISCOVERY, _tuner.value.discovery).apply()
    }

    fun setMemory(value: Float) {
        _tuner.value = _tuner.value.withMemory(value)
        if (this::prefs.isInitialized) prefs.edit().putFloat(KEY_MEMORY, _tuner.value.memory).apply()
    }

    /** Whether the mix is seeded from the listener's liked songs. */
    fun setSimilarLiked(value: Boolean) {
        _tuner.value = _tuner.value.withSimilarLiked(value)
        if (this::prefs.isInitialized) {
            prefs.edit().putBoolean(KEY_SIMILAR_LIKED, _tuner.value.similarLiked).apply()
        }
    }

    fun toggleGenre(genre: String, enabled: Boolean) {
        _tuner.value = _tuner.value.toggleGenre(genre, enabled)
        if (this::prefs.isInitialized) {
            prefs.edit().putStringSet(KEY_EXCLUDED_GENRES, _tuner.value.excludedGenres).apply()
        }
    }

    /** Replaces the exclusion set wholesale — used by batched Apply. */
    fun setExcludedGenres(genres: Set<String>) {
        _tuner.value = _tuner.value.copy(excludedGenres = genres.map { it.lowercase() }.toSet())
        if (this::prefs.isInitialized) {
            prefs.edit().putStringSet(KEY_EXCLUDED_GENRES, _tuner.value.excludedGenres).apply()
        }
    }

    fun ban(videoId: String) {
        if (videoId.isBlank()) return
        val next = (_bannedIds.value + videoId).toList().takeLast(MAX_BANNED).toSet()
        _bannedIds.value = next
        if (this::prefs.isInitialized) prefs.edit().putStringSet(KEY_BANNED, next).apply()
    }

    fun unban(videoId: String) {
        _bannedIds.value = _bannedIds.value - videoId
        if (this::prefs.isInitialized) prefs.edit().putStringSet(KEY_BANNED, _bannedIds.value).apply()
    }

    fun isBanned(videoId: String): Boolean = videoId in _bannedIds.value

    fun clearBans() {
        _bannedIds.value = emptySet()
        if (this::prefs.isInitialized) prefs.edit().remove(KEY_BANNED).apply()
    }

    /**
     * Record a skip: counts toward demotion/exclusion in [FlowEngine].
     * Call only for user-initiated skips (<30s into the track or Next tap),
     * not for natural track ends — the caller decides.
     */
    fun recordSkip(videoId: String) {
        if (videoId.isBlank() || videoId in _bannedIds.value) return
        val next = _skipCounts.value.toMutableMap()
        next[videoId] = (next[videoId] ?: 0) + 1
        // Evict smallest counts first when over cap.
        if (next.size > MAX_SKIPS) {
            next.entries.sortedBy { it.value }.take(next.size - MAX_SKIPS)
                .forEach { next.remove(it.key) }
        }
        _skipCounts.value = next
        if (this::prefs.isInitialized) writeSkips(next)
    }

    /** A full listen forgives one skip — the track wasn't that bad. */
    fun recordFullListen(videoId: String) {
        val cur = _skipCounts.value[videoId] ?: return
        if (cur <= 1) {
            _skipCounts.value = _skipCounts.value - videoId
        } else {
            _skipCounts.value = _skipCounts.value + (videoId to cur - 1)
        }
        if (this::prefs.isInitialized) writeSkips(_skipCounts.value)
    }

    fun advanceSeedCursor() {
        seedCursor += 1
        if (this::prefs.isInitialized) prefs.edit().putInt(KEY_SEED_CURSOR, seedCursor).apply()
    }

    private fun readSkips(): Map<String, Int> {
        val raw = prefs.getString(KEY_SKIPS, "").orEmpty()
        if (raw.isBlank()) return emptyMap()
        val out = mutableMapOf<String, Int>()
        raw.split(";").forEach { part ->
            val kv = part.split("=")
            if (kv.size != 2 || kv[0].isBlank()) return@forEach
            val count = kv[1].toIntOrNull() ?: return@forEach
            if (count > 0) out[kv[0]] = count
        }
        return out
    }

    private fun writeSkips(map: Map<String, Int>) {
        prefs.edit().putString(KEY_SKIPS, map.entries.joinToString(";") { "${it.key}=${it.value}" }).apply()
    }
}

/**
 * The persisted mix as plain text, split from the prefs IO so it unit
 * tests on the JVM: control separators can never appear in a field
 * because encoding blanks them, so splitting never misparses.
 */
fun encodeFlowSnapshot(songs: List<Song>): String =
    songs.take(200).joinToString("\u001e") { s ->
        listOf(
            s.videoId, s.title, s.artist,
            s.albumName.orEmpty(), s.thumbnailUrl.orEmpty(),
        ).joinToString("\u001f") { it.replace("\u001e", " ").replace("\u001f", " ") }
    }

/** Inverse of [encodeFlowSnapshot]: rows without an id are dropped. */
fun decodeFlowSnapshot(text: String): List<Song> {
    if (text.isBlank()) return emptyList()
    return text.split("\u001e").mapNotNull { row ->
        val f = row.split("\u001f")
        val id = f.getOrNull(0)?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
        Song(
            videoId = id,
            title = f.getOrNull(1).orEmpty(),
            artist = f.getOrNull(2).orEmpty(),
            thumbnailUrl = f.getOrNull(4)?.takeIf { it.isNotBlank() },
            albumName = f.getOrNull(3)?.takeIf { it.isNotBlank() },
        )
    }
}
