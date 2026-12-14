package com.music.bitchord.data.unreleased

import com.music.bitchord.data.model.PlaybackSourceType
import com.music.bitchord.data.model.Song
import java.util.concurrent.ConcurrentHashMap

/**
 * One unreleased track the listener has saved.
 *
 * A tracker row is a sheet entry: a title, a credit, an era, and a link to a
 * file somebody else hosts. Saving one keeps the row — not the file — so the
 * catalogue says what was found and where it came from, and the link still
 * plays as long as the host serves it.
 *
 * The tracker's own name is kept because "Hell Of A Life [V2]" means nothing
 * on its own: which sheet it came from, and which artist's catalogue it
 * belongs to, is what makes a saved list readable later.
 */
data class UnreleasedSavedTrack(
    /** The id the player keys on: a direct file URL, or a YouTube video id. */
    val id: String,
    val title: String,
    val artist: String,
    /** The tracker's own name, as the sheet calls itself. */
    val tracker: String? = null,
    /** The tracker's id, so the sheet can be opened again. */
    val trackerId: String? = null,
    /** The era or album the sheet files the track under. */
    val era: String? = null,
    val coverUrl: String? = null,
    val durationText: String? = null,
    /** When the listener saved it, so the list can be read newest first. */
    val savedAt: Long = 0L,
) {
    /** The queue item this entry plays as. */
    fun toSong(): Song = Song(
        videoId = id,
        title = title,
        artist = artist,
        thumbnailUrl = coverUrl,
        durationText = durationText,
        albumName = era,
        playbackSource = UNRELEASED_PLAYBACK_SOURCE,
        playbackSourceType = PlaybackSourceType.BROWSE,
    )
}

/**
 * What is known about a track that came from a tracker.
 *
 * A [Song] carries a title, a credit and a length, but not the sheet a row
 * was read from. Saving a row needs that, so the row's own provenance is
 * kept beside it — by the id the player uses, which is the URL of the file or
 * the YouTube id.
 */
data class UnreleasedSongMeta(
    val tracker: String? = null,
    val trackerId: String? = null,
    val era: String? = null,
    val coverUrl: String? = null,
)

/**
 * The provenance of the unreleased tracks the app has made songs of.
 *
 * The app builds a [Song] out of a tracker row in three places — the search
 * section, the tracker's own card, and the saved catalogue — and each of them
 * knows which sheet the row came from. Recording it here means the menu can
 * save a track without being handed the row again.
 *
 * Small and short-lived on purpose: it holds strings for tracks the app has
 * played or shown, and nothing else.
 */
object UnreleasedSongs {

    private val metas = ConcurrentHashMap<String, UnreleasedSongMeta>()

    /** What is known about the track with this id, if anything. */
    fun metaFor(id: String): UnreleasedSongMeta? = metas[id]

    /** Records what is known about a track. */
    fun register(id: String, meta: UnreleasedSongMeta) {
        metas[id] = meta
    }

    /** Forgets a track — when the app is asked to stop remembering it. */
    fun forget(id: String) {
        metas.remove(id)
    }
}
