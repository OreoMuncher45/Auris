package com.music.bitchord.data.unreleased

import android.content.Context
import android.content.SharedPreferences
import com.music.bitchord.data.model.Song
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject

/**
 * The device's copy of the listener's unreleased catalogue.
 *
 * The catalogue itself — what is kept, what a toggle does — is
 * [UnreleasedCatalogue], which has no storage behind it and is shared with
 * the desktop. This is the half that survives the app closing: the rows are
 * written to the device as one JSON document and read back when the app
 * starts.
 */
object UnreleasedCatalogueStore {

    private const val PREF_NAME = "bitchord_unreleased_catalogue"
    private const val KEY_ENTRIES = "entries_json"

    private lateinit var prefs: SharedPreferences

    private val catalogue = UnreleasedCatalogue()

    /** The saved rows, newest first. */
    val entries: StateFlow<List<UnreleasedSavedTrack>> = catalogue.entries

    /** Reads the catalogue off the device. Called once, when the app starts. */
    fun init(context: Context) {
        prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        catalogue.replace(decode(prefs.getString(KEY_ENTRIES, null)))
    }

    /** Whether the track with this id is already kept. */
    fun isSaved(id: String): Boolean = catalogue.isSaved(id)

    /**
     * Keeps the track, or takes it back out.
     *
     * Returns true when the track is kept afterwards, so the caller can say
     * which of the two happened.
     */
    fun toggle(song: Song): Boolean {
        val kept = catalogue.toggle(song)
        persist()
        return kept
    }

    /** Takes a saved row out of the catalogue. */
    fun remove(id: String) {
        catalogue.remove(id)
        persist()
    }

    /** Empties the catalogue. */
    fun clear() {
        catalogue.clear()
        persist()
    }

    /** The rows a stored catalogue holds, and nothing else. */
    fun decode(raw: String?): List<UnreleasedSavedTrack> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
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
            entries
        }.getOrDefault(emptyList())
    }

    /** The stored form of the catalogue. */
    fun encode(entries: List<UnreleasedSavedTrack>): String {
        val array = JSONArray()
        entries.forEach { entry ->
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
        return array.toString()
    }

    private fun persist() {
        if (!this::prefs.isInitialized) return
        prefs.edit().putString(KEY_ENTRIES, encode(catalogue.entries.value)).apply()
    }
}
