package com.music.bitchord.download

import android.content.Context
import android.net.Uri
import com.music.bitchord.data.Http
import com.music.bitchord.data.lyrics.WORD_LYRICS_FIELD
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.Request
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.File

/**
 * An offline copy of an unencrypted HLS media playlist.  This deliberately
 * keeps fMP4 samples untouched: Media3's HLS reader is the same one that
 * plays the network stream, and therefore supports codecs MediaMuxer cannot
 * put in a fresh MP4 (notably FLAC and Dolby variants).
 *
 * A master playlist is followed to its audio rendition (or best variant)
 * first — see [HlsIndex] — so the package holds one media playlist rather
 * than a list of other playlists. A classic MPEG-TS media playlist has no
 * initialisation segment and is kept whole: its fragments already carry their
 * own headers, and Media3 plays them from the local playlist.
 */
internal object OfflineHls {
    suspend fun save(
        context: Context,
        id: String,
        url: String,
        headers: Map<String, String>,
        onProgress: (Long, Long) -> Unit,
        lyrics: LyricsTag.Embeddable?,
        artwork: MediaTagger.Artwork?,
    ): Uri = withContext(Dispatchers.IO) {
        val root = File(File(context.filesDir, "offline-hls"), id.hashCode().toUInt().toString(16))
        root.deleteRecursively()
        if (!root.mkdirs()) error("Could not create offline HLS package")
        try {
            fun request(target: String) = Request.Builder().url(target).apply {
                headers.forEach { (name, value) -> header(name, value) }
            }.build()
            fun fetch(target: String): String =
                Http.client.newCall(request(target)).execute().use { response ->
                    if (!response.isSuccessful) error("HLS playlist failed (HTTP ${response.code})")
                    response.body?.string() ?: error("Empty HLS playlist")
                }
            var base = url.toHttpUrlOrNull() ?: error("Invalid HLS URL")
            var playlist = fetch(url)
            repeat(MAX_MASTER_DEPTH) {
                val variant = HlsIndex.masterVariant(playlist) ?: return@repeat
                base = base.resolve(variant) ?: error("Invalid HLS variant")
                playlist = fetch(base.toString())
            }
            val (init, segments) = HlsIndex.media(playlist)
            val references = buildList {
                init?.let(::add)
                addAll(segments)
            }
            if (references.isEmpty()) error("HLS playlist has no fragments")
            val localNames = linkedMapOf<String, String>()
            references.distinct().forEachIndexed { index, remote ->
                coroutineContext.ensureActive()
                val target = base.resolve(remote)?.toString() ?: error("Invalid HLS fragment")
                // Keep the fragment's own container: an fMP4 segment is .m4s
                // and a transport-stream one is .ts. Media3 reads the playlist
                // rather than the names, but a package whose extensions lie is
                // a package nothing else on the device can make sense of.
                val suffix = remote.substringBefore('?').substringAfterLast('.', "")
                    .lowercase()
                    .takeIf { it in SEGMENT_EXTENSIONS }
                    ?: "m4s"
                val local = "segment-${index.toString().padStart(5, '0')}.$suffix"
                Http.client.newCall(request(target)).execute().use { response ->
                    if (!response.isSuccessful) error("HLS fragment failed (HTTP ${response.code})")
                    response.body?.byteStream()?.use { input -> File(root, local).outputStream().use(input::copyTo) }
                        ?: error("Empty HLS fragment")
                }
                localNames[remote] = local
                onProgress((index + 1).toLong(), references.distinct().size.toLong())
            }
            val localPlaylist = playlist
                // Quoted and unquoted URI attributes both occur in the wild.
                .replace(Regex("""(URI=")([^"]+)(")""")) { match ->
                    match.groupValues[1] + (localNames[match.groupValues[2]] ?: match.groupValues[2]) + match.groupValues[3]
                }
                .replace(Regex("""(URI=)([^",\s]+)""")) { match ->
                    match.groupValues[1] + (localNames[match.groupValues[2]] ?: match.groupValues[2])
                }
                .lineSequence().joinToString("\n") { line -> localNames[line.trim()] ?: line }
            File(root, "playlist.m3u8").writeText(localPlaylist)
            lyrics?.let { File(root, "lyrics.lrc").writeText(it.enhanced ?: it.plain.orEmpty()) }
            artwork?.let { File(root, "cover.${if (it.mime.contains("png")) "png" else "jpg"}").writeBytes(it.bytes) }
            Uri.fromFile(File(root, "playlist.m3u8"))
        } catch (e: Throwable) {
            root.deleteRecursively()
            throw e
        }
    }

    /** Master playlists nesting more deeply than this are refused. */
    private const val MAX_MASTER_DEPTH = 4

    /** Fragment containers worth keeping in the package's file names. */
    private val SEGMENT_EXTENSIONS = setOf("ts", "m4s", "mp4", "m4a", "aac", "cmfv", "cmfa")
}
