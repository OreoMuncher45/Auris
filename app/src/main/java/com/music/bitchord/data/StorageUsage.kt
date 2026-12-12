package com.music.bitchord.data

import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.music.bitchord.data.canvas.CanvasCache
import com.music.bitchord.download.DownloadStore
import com.music.bitchord.playback.AudioCache
import coil3.SingletonImageLoader
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

/**
 * What the app is holding on disk, for the Storage page.
 *
 * The app keeps three very different things and, until now, none of their
 * sizes was on the page. The song cache it streams into is the one the system
 * calls "Cache" and the one that grew without anybody being able to see why;
 * the smaller artwork and clip caches sit beside it; and the music it downloads
 * to the public `Music/Auris` folder never appeared in the app at all — a
 * listener with tens of gigabytes of downloads had to open a file manager to
 * find them, while the only figure on offer was the system's opaque number.
 *
 * Everything here is a plain directory walk or one media query, run off the
 * main thread; [dirBytes] is only ever pointed at directories this app owns.
 */
object StorageUsage {

    /**
     * The pieces of the cache picture, each one separately actionable.
     *
     * [songCache] lives outside `cacheDir` (see [AudioCache]), so it is *not*
     * counted in [total]; the page shows it as its own row for exactly that
     * reason.
     */
    data class CacheBreakdown(
        val songCache: Long,
        val imageCache: Long,
        val canvasClips: Long,
        val extensionFiles: Long,
        val sharedExports: Long,
        val other: Long,
        val total: Long,
    )

    /** Every file under [dir], or 0 for one that isn't there. */
    fun dirBytes(dir: File?): Long {
        if (dir == null || !dir.exists()) return 0L
        if (dir.isFile) return dir.length()
        var total = 0L
        dir.walkTopDown().forEach { if (it.isFile) total += it.length() }
        return total
    }

    /**
     * The size of the music the app downloaded, from the media store.
     *
     * Null when the permission that would let us read it isn't held, so the
     * page can say "not counted" rather than "0 B" — those are different
     * answers and the second one would be a lie.
     */
    suspend fun downloadsBytes(context: Context): Long? = withContext(Dispatchers.IO) {
        runCatching {
            val folder = "${Environment.DIRECTORY_MUSIC}/${DownloadStore.FOLDER}"
            val (selection, argument) = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                "${MediaStore.Audio.Media.RELATIVE_PATH} LIKE ?" to "$folder/%"
            } else {
                "${MediaStore.Audio.Media.DATA} LIKE ?" to "%/$folder/%"
            }
            context.contentResolver.query(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                arrayOf(MediaStore.Audio.Media.SIZE),
                selection,
                arrayOf(argument),
                null,
            )?.use { cursor ->
                var total = 0L
                while (cursor.moveToNext()) total += cursor.getLong(0)
                total
            }
        }.getOrNull()
    }

    suspend fun cacheBreakdown(context: Context): CacheBreakdown = withContext(Dispatchers.IO) {
        val cacheDir = context.cacheDir
        val image = dirBytes(File(cacheDir, IMAGE_CACHE))
        val canvas = dirBytes(File(cacheDir, CANVAS_CACHE))
        val extensions = dirBytes(File(cacheDir, EXTENSION_FILES))
        val shared = dirBytes(File(cacheDir, SHARED_EXPORTS))
        val total = dirBytes(cacheDir)
        CacheBreakdown(
            songCache = dirBytes(AudioCache.cacheDirectory(context)),
            imageCache = image,
            canvasClips = canvas,
            extensionFiles = extensions,
            sharedExports = shared,
            // Whatever is left once the named slices are taken out — the HTTP
            // cache, the lyrics-translation files, a stray temp.
            other = (total - (image + canvas + extensions + shared)).coerceAtLeast(0L),
            total = total,
        )
    }

    /**
     * Empties everything the Storage page can name, then returns.
     *
     * Song cache first, and awaited, so the row the listener is looking at
     * really does drop when the toast says it did. Artwork is Coil's; the rest
     * is [clearOwnedCaches]. The HTTP cache is a few megabytes of API
     * responses and goes through OkHttp's own eviction rather than a delete
     * under it.
     */
    suspend fun clearEverything(context: Context) {
        clearSongCache()
        withContext(Dispatchers.IO) {
            SingletonImageLoader.get(context).let { loader ->
                loader.memoryCache?.clear()
                runCatching { loader.diskCache?.clear() }
            }
            clearOwnedCaches(context)
            com.music.bitchord.data.Http.clearCache()
        }
    }

    /** Clears the song cache and suspends until it is gone. */
    private suspend fun clearSongCache() = suspendCancellableCoroutine { continuation ->
        AudioCache.clear { continuation.resumeWith(Result.success(Unit)) }
    }

    /**
     * Empties the caches the app owns inside its own cache directory.
     *
     * The song cache is left to [AudioCache.clear] and artwork to Coil, which
     * own them; this handles the folders nothing else does — extension files,
     * share exports, extracted remote artwork, translation files, a downloaded
     * update, and the loose tagging/manifest temps a killed download leaves
     * behind. Deleting the directory is safe: every one of them refills on
     * demand, and a missing file is a cache miss rather than an error.
     */
    suspend fun clearOwnedCaches(context: Context) = withContext(Dispatchers.IO) {
        val cacheDir = context.cacheDir
        listOf(
            EXTENSION_FILES,
            SHARED_EXPORTS,
            REMOTE_ART,
            LYRICS_TRANSLATION,
            "updates",
        ).forEach { File(cacheDir, it).deleteRecursively() }
        CanvasCache.clear()
        cacheDir.listFiles()?.forEach { if (it.isFile) it.delete() }
    }

    const val IMAGE_CACHE = "image_cache"
    const val CANVAS_CACHE = "canvas"
    const val EXTENSION_FILES = "sflx-files"
    const val SHARED_EXPORTS = "shared"
    private const val REMOTE_ART = "remote_art"
    private const val LYRICS_TRANSLATION = "lyrics_translation_v3"
}
