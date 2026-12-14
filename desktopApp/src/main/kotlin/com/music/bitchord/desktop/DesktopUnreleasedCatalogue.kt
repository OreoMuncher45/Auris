package com.music.bitchord.desktop

import com.music.bitchord.data.model.Song
import com.music.bitchord.data.unreleased.UNRELEASED_PLAYBACK_SOURCE
import com.music.bitchord.data.unreleased.UnreleasedCatalogue
import com.music.bitchord.data.unreleased.UnreleasedSavedTrack
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/**
 * The desktop's own copy of the listener's unreleased catalogue.
 *
 * The phone keeps the same list in its own store; both are the listener's
 * device, and a tracker row kept on one is kept on the other as far as the
 * app is concerned. What is kept is the row — with the sheet it came from —
 * not the file, which stays where its uploader put it.
 *
 * The rules are the shared [UnreleasedCatalogue]'s; this is the device's copy
 * of them, written as one JSON document and read back when the window opens.
 */
internal object DesktopUnreleasedCatalogue {

    private const val KEY_ENTRIES = "unreleased_catalogue_entries"

    private val json = Json { ignoreUnknownKeys = true }

    private val catalogue = UnreleasedCatalogue()

    /** The kept rows, newest first. */
    val entries: StateFlow<List<UnreleasedSavedTrack>> = catalogue.entries

    /** Reads the catalogue off the device, once, when the window opens. */
    fun load() {
        catalogue.replace(decode(DesktopPersistence().string(KEY_ENTRIES)))
    }

    /** Whether the track with this id is already kept. */
    fun isSaved(id: String): Boolean = catalogue.isSaved(id)

    /**
     * Keeps the track, or takes it back out. Returns true when the track is
     * kept afterwards.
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

    /** Whether a song came from a tracker, and so has a place in the catalogue. */
    fun isUnreleased(song: Song): Boolean = song.playbackSource == UNRELEASED_PLAYBACK_SOURCE

    /** The rows a stored catalogue holds, and nothing else. */
    fun decode(raw: String): List<UnreleasedSavedTrack> {
        if (raw.isBlank()) return emptyList()
        return runCatching {
            val array = json.parseToJsonElement(raw) as? JsonArray ?: return@runCatching emptyList()
            array.mapNotNull { element ->
                val obj = element as? JsonObject ?: return@mapNotNull null
                val id = obj.string("id") ?: return@mapNotNull null
                UnreleasedSavedTrack(
                    id = id,
                    title = obj.string("title").orEmpty(),
                    artist = obj.string("artist").orEmpty(),
                    tracker = obj.string("tracker"),
                    trackerId = obj.string("trackerId"),
                    era = obj.string("era"),
                    coverUrl = obj.string("coverUrl"),
                    durationText = obj.string("durationText"),
                    savedAt = obj.long("savedAt") ?: 0L,
                )
            }
        }.getOrDefault(emptyList())
    }

    /** The stored form of the catalogue. */
    fun encode(entries: List<UnreleasedSavedTrack>): String = JsonArray(
        entries.map { entry ->
            buildJsonObject {
                put("id", entry.id)
                put("title", entry.title)
                put("artist", entry.artist)
                put("tracker", entry.tracker ?: "")
                put("trackerId", entry.trackerId ?: "")
                put("era", entry.era ?: "")
                put("coverUrl", entry.coverUrl ?: "")
                put("durationText", entry.durationText ?: "")
                put("savedAt", entry.savedAt)
            }
        },
    ).toString()

    private fun persist() {
        DesktopPersistence().saveString(KEY_ENTRIES, encode(catalogue.entries.value))
    }

    private fun JsonObject.string(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }

    private fun JsonObject.long(key: String): Long? =
        (this[key] as? JsonPrimitive)?.contentOrNull?.toLongOrNull()
}
