package com.music.bitchord.data.unreleased

import com.music.bitchord.data.model.PlaybackSourceType
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.durationMillis

/**
 * Where an unreleased track's audio actually is.
 *
 * A tracker is a sheet, not a music service: a row carries links, and the
 * links point at whatever the uploader used that week. Most of them are
 * [pillows.su](https://pillows.su), whose file page has a stable API in front
 * of it; some are YouTube uploads; a few are plain files on a host that
 * already serves them as they are.
 *
 * The app can hand all three to the player without a source: a direct URL is
 * opened as it lies, and a YouTube id follows the ordinary YouTube path. What
 * it cannot hand over is a link to a news article, an image or a forum post,
 * which is what most of a tracker's other links are. Those stay links.
 */
sealed interface UnreleasedAudio {
    /** The id the player keys the queue and the cache on. */
    val id: String

    /** A file served by a host, played as it lies. */
    data class File(val url: String) : UnreleasedAudio {
        override val id: String get() = url
    }

    /** A YouTube upload, played the way every other YouTube row is. */
    data class YouTube(val videoId: String) : UnreleasedAudio {
        override val id: String get() = videoId
    }
}

/** The first link of this track the app can actually play, if any. */
fun UnreleasedTrack.playableAudio(): UnreleasedAudio? =
    links.firstNotNullOfOrNull { link -> audioLink(link) }

/**
 * What [link] is, when it is audio the app can open.
 *
 * Only hosts whose file URL can be derived without a page load are here. A
 * link that needs a scrape — a forum post, a file locker with a token in the
 * page — is not something playback can wait on, so it stays a link.
 */
internal fun audioLink(link: String): UnreleasedAudio? {
    val normalized = link.trim()
    if (!normalized.startsWith("http://") && !normalized.startsWith("https://")) return null
    val host = hostOf(normalized)
    val path = pathOf(normalized)
    return when {
        host == "pillows.su" || host == "www.pillows.su" || host == "api.pillows.su" ->
            pillowsFile(path)
        host == "pixeldrain.com" || host == "www.pixeldrain.com" ->
            pixeldrainFile(path)
        host == "youtu.be" -> youtubeId(path.substringBefore('/'))
        host == "youtube.com" || host == "www.youtube.com" ||
            host == "m.youtube.com" || host == "music.youtube.com" ->
            youTubeWatchId(normalized)
        path.substringAfterLast('.', "").lowercase() in AUDIO_EXTENSIONS ->
            UnreleasedAudio.File(normalized)
        else -> null
    }
}

/**
 * The playable form of a tracker row, as a queue item.
 *
 * The title, credit, era and cover are the sheet's; the length is only used
 * when it is a real runtime, because a track's "N/A" or "?:??" is a statement
 * about the sheet rather than about the recording. [artist] is the directory's
 * name for whoever keeps the tracker.
 *
 * The row's provenance — which sheet it came from — is recorded against the
 * song's id, so the menu can save the track without being handed the row
 * again; see [UnreleasedSongs].
 */
fun UnreleasedTrack.toSong(
    artist: String,
    tracker: String? = null,
    trackerId: String? = null,
): Song? {
    val audio = playableAudio() ?: return null
    val cover = eraCover?.takeIf { it.isNotBlank() }
        ?: UnreleasedDirectory.imageUrlFor(artist)
    UnreleasedSongs.register(
        audio.id,
        UnreleasedSongMeta(
            tracker = tracker,
            trackerId = trackerId,
            era = era,
            coverUrl = cover,
        ),
    )
    return Song(
        videoId = audio.id,
        title = title,
        artist = artist,
        thumbnailUrl = cover,
        durationText = durationText(),
        albumName = era,
        playbackSource = UNRELEASED_PLAYBACK_SOURCE,
        playbackSourceType = PlaybackSourceType.SEARCH,
    )
}

/** The name a tracker row's playback is filed under in Now Playing. */
const val UNRELEASED_PLAYBACK_SOURCE: String = "Unreleased"

/** Whether [title] answers [query], for the unreleased search. */
fun UnreleasedTrack.matches(query: String): Boolean {
    val wanted = fold(query)
    if (wanted.isEmpty()) return false
    val haystack = buildString {
        append(title)
        if (credits.isNotEmpty()) append(' ').append(credits.joinToString(" "))
        era?.let { append(' ').append(it) }
    }
    return fold(haystack).contains(wanted)
}

/**
 * The comparison form of a tracker string: letters and digits, lowercased.
 *
 * Not [UnreleasedDirectory.normalize], which drops bracketed groups because a
 * directory name's brackets are a tracker note. A track's brackets are its
 * versions and features — "Hell Of A Life [V2]", "(feat. Nicki Minaj)" — and
 * they are exactly what a search is trying to reach.
 */
private fun fold(value: String): String =
    value.lowercase().filter { it.isLetterOrDigit() }

/** The row's runtime as a display string, or null when it states none. */
private fun UnreleasedTrack.durationText(): String? {
    val text = length?.trim() ?: return null
    if (text.isEmpty() || text == "N/A" || text == "?:??" || text == "-") return null
    return text.takeIf { it.durationMillis() > 0 }
}

private val AUDIO_EXTENSIONS = setOf(
    "mp3", "m4a", "aac", "flac", "wav", "wave", "ogg", "oga", "opus", "webm", "mka",
)

/** The host part of [url], without user information or a port. */
private fun hostOf(url: String): String =
    url.substringAfter("://", "")
        .substringBefore('/')
        .substringBefore('?')
        .substringBefore('#')
        .substringAfterLast('@')
        .substringBefore(':')
        .lowercase()

/** The path of [url], without its query or fragment. */
private fun pathOf(url: String): String =
    url.substringAfter("://", "")
        .substringAfter('/', "")
        .substringBefore('?')
        .substringBefore('#')

/**
 * pillows.su's file URLs.
 *
 * `/f/<id>` is the page, and the API behind it is `api.pillows.su/api/get/<id>`
 * — the streaming copy, which is what a player wants. `/api/download/<id>` is
 * the same file as an attachment, and is accepted too so a row written with
 * the API's own URL keeps working.
 */
private fun pillowsFile(path: String): UnreleasedAudio? {
    val segments = path.split('/').filter { it.isNotEmpty() }
    val id = when {
        segments.size == 2 && segments[0] == "f" -> segments[1]
        segments.size == 3 && segments[0] == "api" &&
            (segments[1] == "get" || segments[1] == "download") -> segments[2]
        else -> return null
    }
    if (id.isEmpty() || id.contains('.')) return null
    return UnreleasedAudio.File("https://api.pillows.su/api/get/$id")
}

/** pixeldrain's share links: `/u/<id>` is the page, its API is the file. */
private fun pixeldrainFile(path: String): UnreleasedAudio? {
    val segments = path.split('/').filter { it.isNotEmpty() }
    val id = when {
        segments.size == 2 && segments[0] == "u" -> segments[1]
        segments.size == 3 && segments[0] == "api" && segments[1] == "file" -> segments[2]
        else -> return null
    }
    if (id.isEmpty()) return null
    return UnreleasedAudio.File("https://pixeldrain.com/api/file/$id?download")
}

/** The `v` of a `youtube.com/watch` URL, when it names a video. */
private fun youTubeWatchId(url: String): UnreleasedAudio? {
    val query = url.substringAfter('?', "").substringBefore('#')
    val id = query.split('&')
        .firstOrNull { it.startsWith("v=") }
        ?.substringAfter("v=")
        ?.substringBefore('&')
        ?.takeIf(::looksLikeYouTubeId)
        ?: return null
    return UnreleasedAudio.YouTube(id)
}

/** A video id, as YouTube writes them: eleven characters of base64url. */
private fun youtubeId(raw: String): UnreleasedAudio? =
    raw.substringBefore('?').substringBefore('#').takeIf(::looksLikeYouTubeId)
        ?.let(UnreleasedAudio::YouTube)

private fun looksLikeYouTubeId(value: String): Boolean =
    value.length == 11 && value.all { it.isLetterOrDigit() || it == '_' || it == '-' }
