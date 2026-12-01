package com.music.bitchord.download

/**
 * The two shapes an HLS playlist comes in, and the one attribute that says
 * whether a media playlist can become a single ordinary file.
 *
 * A **master** playlist is an index of indexes: `EXT-X-STREAM-INF` names the
 * variants and `EXT-X-MEDIA` names alternate audio renditions. A **media**
 * playlist is the one with the fragments. Downloading used to assume the URL
 * was already a media playlist, so a master either failed as "no
 * initialisation segment" or wrote its variant playlists into a file named
 * after the audio. This reads both, and prefers an audio rendition when one is
 * offered — a variant of a master can carry video this app has no use for.
 *
 * A media playlist with `EXT-X-MAP` is fragmented MP4 and can be assembled
 * into `.m4a`/`.flac`. One without is classic MPEG-TS: it has no header
 * segment of its own, so it is kept as an offline HLS package instead.
 */
internal object HlsIndex {

    /** A master playlist's best audio source, or null when [text] is a media playlist. */
    fun masterVariant(text: String): String? {
        if (!text.startsWith("#EXTM3U")) return null
        if (!text.contains("#EXT-X-STREAM-INF") && !text.contains("#EXT-X-MEDIA:")) return null

        // An alternate audio rendition is preferable to a variant: a master
        // with separate audio usually puts the video in the variant. DEFAULT
        // wins, then the first one, which is the order the playlist itself
        // states.
        val audio = additionalAudio(text)
        if (audio.isNotEmpty()) {
            return audio.firstOrNull { it.second }?.first ?: audio.first().first
        }
        // No audio group: the highest-bandwidth variant is the best copy.
        var best: Pair<String, Long>? = null
        var bandwidth = 0L
        var pending = false
        text.lineSequence().forEach { raw ->
            val line = raw.trim()
            if (line.startsWith("#EXT-X-STREAM-INF:")) {
                bandwidth = BANDWIDTH.find(line)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
                pending = true
            } else if (pending && line.isNotEmpty() && !line.startsWith('#')) {
                if (best == null || bandwidth > best!!.second) best = line to bandwidth
                pending = false
            }
        }
        return best?.first
    }

    /** The init segment (when the playlist is fragmented MP4) and its media fragments. */
    fun media(text: String): Pair<String?, List<String>> {
        if (!text.startsWith("#EXTM3U")) error("Invalid HLS playlist")
        if (text.contains("#EXT-X-KEY:") && !text.contains("METHOD=NONE")) {
            error("Encrypted HLS cannot be saved")
        }
        // The spec allows a quoted or an unquoted URI, and servers use both.
        val map = MAP.find(text)?.let { match ->
            match.groupValues[1].ifBlank { match.groupValues[2] }
        }
        val segments = text.lineSequence().map(String::trim)
            .filter { it.isNotEmpty() && !it.startsWith('#') }
            .toList()
        if (segments.isEmpty()) error("HLS playlist has no fragments")
        return map to segments
    }

    /** `(uri, isDefault)` for each alternate audio rendition the master offers. */
    private fun additionalAudio(text: String): List<Pair<String, Boolean>> =
        text.lineSequence().map(String::trim)
            .filter { it.startsWith("#EXT-X-MEDIA:") }
            .mapNotNull { line ->
                if (!line.contains("TYPE=AUDIO")) return@mapNotNull null
                val uri = URI_ATTRIBUTE.find(line)?.let { match ->
                    match.groupValues[1].ifBlank { match.groupValues[2] }
                } ?: return@mapNotNull null
                uri to line.contains("DEFAULT=YES")
            }
            .toList()

    private val MAP = Regex("""#EXT-X-MAP:[^\n]*?URI=(?:"([^"]+)"|([^,\s]+))""")
    private val URI_ATTRIBUTE = Regex("""URI=(?:"([^"]+)"|([^,\s]+))""")
    private val BANDWIDTH = Regex("""BANDWIDTH=(\d+)""")
}
