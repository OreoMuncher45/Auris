package com.music.bitchord.data

import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import coil3.intercept.Interceptor
import coil3.request.ErrorResult
import coil3.request.ImageResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Falls back to a local track's album cover when its own
 * ([LocalMediaRepository.trackArtworkUrl]) answers nothing.
 *
 * The per-track URI is what keeps untagged songs of one folder from sharing a
 * picture, so it is always asked first. Some MediaProvider versions (reported
 * on Android 12) answer it with nothing, though, and the cover went blank
 * where the album URI used to show one. Only then is the track's `ALBUM_ID`
 * looked up — one MediaStore row, off the main thread — and its album cover
 * asked for instead. The answer is remembered per URL (the last
 * [ANSWERS_KEPT]), so a cover that failed once goes straight to its album
 * cover, and one with no album is not looked up again. Every other request
 * passes through after a prefix check.
 */
class LocalArtworkFallback(context: Context) : Interceptor {
    private val resolver = context.applicationContext.contentResolver

    override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
        val request = chain.request
        val url = request.data as? String ?: return chain.proceed()
        val track = LocalMediaRepository.trackOfArtworkUrl(url) ?: return chain.proceed()
        var fallback = answers.get(url)
        if (fallback == null) {
            val result = chain.proceed()
            if (result !is ErrorResult) return result
            fallback = withContext(Dispatchers.IO) { albumCoverOf(track) } ?: NONE
            answers.put(url, fallback)
            if (fallback == NONE) return result
        } else if (fallback == NONE) {
            return chain.proceed()
        }
        return chain.withRequest(request.newBuilder().data(fallback).build()).proceed()
    }

    private fun albumCoverOf(track: String): String? = runCatching {
        resolver.query(Uri.parse(track), arrayOf(MediaStore.Audio.Media.ALBUM_ID), null, null, null)
            ?.use { cursor -> if (cursor.moveToFirst()) cursor.getLong(0) else null }
    }.getOrNull()?.let { LocalMediaRepository.albumArtworkUrl(track, it) }

    private companion object {
        const val ANSWERS_KEPT = 512

        /** Looked up, and the track has no album cover to fall back to. */
        const val NONE = ""

        val answers = RecentAnswers(ANSWERS_KEPT)
    }
}

/** The last [capacity] answers, least recently used dropped first. Thread-safe. */
internal class RecentAnswers(private val capacity: Int) {
    private val map = object : LinkedHashMap<String, String>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?) = size > capacity
    }

    @Synchronized fun get(url: String): String? = map[url]

    @Synchronized fun put(url: String, value: String) { map[url] = value }
}
