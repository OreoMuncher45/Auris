package com.music.bitchord.desktop

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.unreleased.UNRELEASED_PLAYBACK_SOURCE
import com.music.bitchord.data.unreleased.UnreleasedSavedTrack
import com.music.bitchord.data.unreleased.UnreleasedSongs
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/**
 * The desktop's own catalogue of unreleased tracks.
 *
 * The phone keeps the same list in its own store; both are the listener's
 * device, and a tracker row kept on one is kept on the other as far as the
 * app is concerned. What is kept is the row — with the sheet it came from —
 * not the file, which stays where its uploader put it.
 */
internal object DesktopUnreleasedCatalogue {

    private const val KEY_ENTRIES = "unreleased_catalogue_entries"

    private val json = Json { ignoreUnknownKeys = true }

    /** The kept rows, newest first. Read by the Library's segment. */
    var entries by mutableStateOf<List<UnreleasedSavedTrack>>(emptyList())
        private set

    /** Reads the catalogue off the device, once, when the window opens. */
    fun load() {
        entries = decode(DesktopPersistence().string(KEY_ENTRIES))
    }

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

    /** Whether the track with this id is already kept. */
    fun isSaved(id: String): Boolean = entries.any { it.id == id }

    /**
     * Keeps the track, or takes it back out. Returns true when the track is
     * kept afterwards.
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
        entries = listOf(entry) + entries
        persist()
        return true
    }

    /** Takes a saved row out of the catalogue. */
    fun remove(id: String) {
        if (entries.none { it.id == id }) return
        entries = entries.filterNot { it.id == id }
        persist()
    }

    private fun persist() {
        DesktopPersistence().saveString(KEY_ENTRIES, encode(entries))
    }

    /** Whether a song came from a tracker, and so has a place in the catalogue. */
    fun isUnreleased(song: Song): Boolean = song.playbackSource == UNRELEASED_PLAYBACK_SOURCE

    private fun JsonObject.string(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }

    private fun JsonObject.long(key: String): Long? =
        (this[key] as? JsonPrimitive)?.contentOrNull?.toLongOrNull()
}
