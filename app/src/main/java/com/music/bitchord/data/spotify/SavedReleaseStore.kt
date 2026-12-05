package com.music.bitchord.data.spotify

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/**
 * A catalogue release the listener saved to their Auris library without
 * downloading it.
 *
 * Saving a playlist or an album is not the same act as keeping its files, and
 * it does not have to go through a download: an Apple or Spotify release is
 * catalogue metadata the app can open again by its own browse id. Storing the
 * pointer is enough — the Library draws a card, tapping it opens the release
 * again, and nothing lands in the On Device folder unless the listener also
 * downloads it.
 *
 * YouTube's own releases do not need this: their save is the account's save,
 * and the library feed already carries the card. This store is for the
 * catalogues whose save lives in this app instead.
 */
data class SavedRelease(
    val browseId: String,
    val title: String,
    val subtitle: String,
    val thumbnailUrl: String?,
    val isAlbum: Boolean,
)

object SavedReleaseStore {
    private const val PREF_NAME = "bitchord_saved_releases"
    private const val KEY_RELEASES = "releases_json"

    private lateinit var prefs: SharedPreferences

    private val _releases = MutableStateFlow<List<SavedRelease>>(emptyList())
    val releases: StateFlow<List<SavedRelease>> = _releases.asStateFlow()

    fun init(context: Context) {
        prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        load()
    }

    private fun load() {
        if (!this::prefs.isInitialized) return
        val raw = prefs.getString(KEY_RELEASES, null) ?: return
        runCatching {
            val array = JSONArray(raw)
            val list = mutableListOf<SavedRelease>()
            for (i in 0 until array.length()) {
                val obj = array.getJSONObject(i)
                val id = obj.optString("browseId").takeIf { it.isNotBlank() } ?: continue
                list += SavedRelease(
                    browseId = id,
                    title = obj.optString("title"),
                    subtitle = obj.optString("subtitle"),
                    thumbnailUrl = obj.optString("thumbnailUrl", null)
                        ?.takeIf { it.isNotBlank() && it != "null" },
                    isAlbum = obj.optBoolean("isAlbum", false),
                )
            }
            _releases.value = list
        }
    }

    private fun persist() {
        if (!this::prefs.isInitialized) return
        val array = JSONArray()
        _releases.value.forEach { release ->
            array.put(
                JSONObject()
                    .put("browseId", release.browseId)
                    .put("title", release.title)
                    .put("subtitle", release.subtitle)
                    .put("thumbnailUrl", release.thumbnailUrl)
                    .put("isAlbum", release.isAlbum),
            )
        }
        prefs.edit().putString(KEY_RELEASES, array.toString()).apply()
    }

    /** Whether [browseId] is already on the Auris library. */
    fun contains(browseId: String): Boolean =
        _releases.value.any { it.browseId == browseId }

    /** The saved card for [browseId], when there is one. */
    fun release(browseId: String): SavedRelease? =
        _releases.value.firstOrNull { it.browseId == browseId }

    /**
     * Saves [release], or updates the card in place.
     *
     * Saves are idempotent: the same release saved twice is one card. The
     * release is put first because a save is the newest thing the listener
     * did, and the Playlists/Albums shelves lead with it.
     */
    fun save(release: SavedRelease): SavedRelease {
        val updated = listOf(release) + _releases.value.filterNot { it.browseId == release.browseId }
        _releases.value = updated
        persist()
        return release
    }

    /** Takes a saved release out; returns whether it was there. */
    fun remove(browseId: String): Boolean {
        val updated = _releases.value.filterNot { it.browseId == browseId }
        if (updated.size == _releases.value.size) return false
        _releases.value = updated
        persist()
        return true
    }

    /** The saved releases of one kind, newest first. */
    fun ofKind(album: Boolean): List<SavedRelease> =
        _releases.value.filter { it.isAlbum == album }
}
