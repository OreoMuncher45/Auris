package com.music.bitchord.data.unreleased

import android.content.Context
import android.content.SharedPreferences
import com.music.bitchord.data.model.Song
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/**
 * The listener's own catalogue of unreleased tracks.
 *
 * A tracker is somebody else's sheet, read over the network and changing
 * under the listener's feet. This is the app's own answer to "keep this one":
 * the row is written to the device with the sheet it came from, so it can be
 * found again in the Library without the tracker being read a second time,
 * and it can be removed when the listener says so.
 *
 * What is kept is the row, not the file. The file stays where its uploader
 * put it; the catalogue keeps the link, and the link plays as long as the host
 * serves it. (A finished download is a different thing — that one keeps the
 * bytes, and the Downloads page is where it lives.)
 */
object UnreleasedCatalogue {

    private const val PREF_NAME = "bitchord_unreleased_catalogue"
    private const val KEY_ENTRIES = "entries_json"

    private lateinit var prefs: SharedPreferences

    private val _entries = MutableStateFlow<List<UnreleasedSavedTrack>>(emptyList())

    /** The saved rows, newest first. */
    val entries: StateFlow<List<UnreleasedSavedTrack>> = _entries.asStateFlow()

    /** Reads the catalogue off the device. Called once, when the app starts. */
    fun init(context: Context) {
        prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        load()
    }

    /** Whether the track with this id is already saved. */
    fun isSaved(id: String): Boolean = _entries.value.any { it.id == id }

    /**
     * Saves the track, or takes it back out.
     *
     * Returns true when the track is saved afterwards, so the caller can say
     * which of the two happened.
     */
    fun toggle(song: Song): Boolean {
        if (isSaved(song.videoId)) {
            remove(song.videoId)
            return false
        }
        val meta = UnreleasedSongs.metaFor(song.videoId)
        val entry = UnreleasedSavedTrack(
            id = song.videoId,
            title = song.title,
            artist = song.artist,
            tracker = meta?.tracker,
            trackerId = meta?.trackerId,
            era = song.albumName ?: meta?.era,
            coverUrl = song.thumbnailUrl ?: meta?.coverUrl,
            durationText = song.durationText,
            savedAt = System.currentTimeMillis(),
        )
        _entries.value = listOf(entry) + _entries.value
        persist()
        return true
    }

    /** Takes a saved row out of the catalogue. */
    fun remove(id: String) {
        val before = _entries.value
        if (before.none { it.id == id }) return
        _entries.value = before.filterNot { it.id == id }
        persist()
    }

    /** Empties the catalogue. */
    fun clear() {
        if (_entries.value.isEmpty()) return
        _entries.value = emptyList()
        persist()
    }

    private fun load() {
        val raw = prefs.getString(KEY_ENTRIES, null) ?: return
        runCatching {
            val array = JSONArray(raw)
            val entries = mutableListOf<UnreleasedSavedTrack>()
            for (i in 0 until array.length()) {
                val obj = array.getJSONObject(i)
                val id = obj.optString("id").takeIf { it.isNotBlank() } ?: continue
                entries += UnreleasedSavedTrack(
                    id = id,
                    title = obj.optString("title"),
                    artist = obj.optString("artist"),
                    tracker = obj.optString("tracker").takeIf { it.isNotBlank() },
                    trackerId = obj.optString("trackerId").takeIf { it.isNotBlank() },
                    era = obj.optString("era").takeIf { it.isNotBlank() },
                    coverUrl = obj.optString("coverUrl").takeIf { it.isNotBlank() },
                    durationText = obj.optString("durationText").takeIf { it.isNotBlank() },
                    savedAt = obj.optLong("savedAt"),
                )
            }
            _entries.value = entries
        }
    }

    private fun persist() {
        if (!this::prefs.isInitialized) return
        val array = JSONArray()
        _entries.value.forEach { entry ->
            array.put(
                JSONObject().apply {
                    put("id", entry.id)
                    put("title", entry.title)
                    put("artist", entry.artist)
                    put("tracker", entry.tracker ?: "")
                    put("trackerId", entry.trackerId ?: "")
                    put("era", entry.era ?: "")
                    put("coverUrl", entry.coverUrl ?: "")
                    put("durationText", entry.durationText ?: "")
                    put("savedAt", entry.savedAt)
                },
            )
        }
        prefs.edit().putString(KEY_ENTRIES, array.toString()).apply()
    }
}
