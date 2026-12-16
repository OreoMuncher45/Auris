package com.music.bitchord.data.unreleased

import com.music.bitchord.data.model.Song
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The listener's own catalogue of unreleased tracks: the list itself.
 *
 * A tracker is somebody else's sheet, read over the network and changing
 * under the listener's feet. This is the app's answer to "keep this one": the
 * row is kept with the sheet it came from, so it can be found again without
 * the tracker being read a second time, and it can be removed when the
 * listener says so.
 *
 * What is kept is the row, not the file. The file stays where its uploader
 * put it; the catalogue keeps the link, and the link plays as long as the host
 * serves it. (A finished download is a different thing — that one keeps the
 * bytes, and the Downloads page is where it lives.)
 *
 * The list, with no storage behind it: the device's copy of it is the app's
 * store, which reads and writes this. Keeping the rules here means they can
 * be read — and tested — on their own.
 */
class UnreleasedCatalogue {

    private val _entries = MutableStateFlow<List<UnreleasedSavedTrack>>(emptyList())

    /** The saved rows, newest first. */
    val entries: StateFlow<List<UnreleasedSavedTrack>> = _entries.asStateFlow()

    /** Whether the track with this id is already kept. */
    fun isSaved(id: String): Boolean = _entries.value.any { it.id == id }

    /**
     * Keeps the track, or takes it back out.
     *
     * Returns true when the track is kept afterwards, so the caller can say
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
        return true
    }

    /** Takes a saved row out of the catalogue. */
    fun remove(id: String) {
        val before = _entries.value
        if (before.none { it.id == id }) return
        _entries.value = before.filterNot { it.id == id }
    }

    /** Puts the catalogue back to what it was — the rows read off the device. */
    fun replace(entries: List<UnreleasedSavedTrack>) {
        _entries.value = entries
    }

    /** Empties the catalogue. */
    fun clear() {
        if (_entries.value.isEmpty()) return
        _entries.value = emptyList()
    }
}
