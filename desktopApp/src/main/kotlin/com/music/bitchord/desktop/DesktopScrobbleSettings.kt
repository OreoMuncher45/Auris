package com.music.bitchord.desktop

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * What is signed in to ListenBrainz.
 *
 * Keys and defaults are Android's, from `AppSettings`. Held outside the
 * composition because the scrobbler reads them from a background coroutine and
 * Settings writes them.
 */
internal object DesktopScrobbleSettings {

    private val persistence = DesktopPersistence()

    private fun flag(key: String, default: Boolean) =
        MutableStateFlow(persistence.boolean(key, default))

    private fun text(key: String) = MutableStateFlow(persistence.string(key, ""))

    private val _listenBrainzEnabled = flag(KEY_LISTENBRAINZ_ENABLED, false)
    private val _listenBrainzToken = text(KEY_LISTENBRAINZ_TOKEN)
    private val _listenBrainzPrimaryArtistOnly = flag(KEY_LISTENBRAINZ_PRIMARY_ARTIST, false)

    val listenBrainzEnabled: StateFlow<Boolean> = _listenBrainzEnabled
    val listenBrainzToken: StateFlow<String> = _listenBrainzToken
    val listenBrainzPrimaryArtistOnly: StateFlow<Boolean> = _listenBrainzPrimaryArtistOnly

    fun setListenBrainzEnabled(value: Boolean) = write(_listenBrainzEnabled, KEY_LISTENBRAINZ_ENABLED, value)
    fun setListenBrainzPrimaryArtistOnly(value: Boolean) =
        write(_listenBrainzPrimaryArtistOnly, KEY_LISTENBRAINZ_PRIMARY_ARTIST, value)

    fun setListenBrainzToken(value: String) {
        persistence.saveString(KEY_LISTENBRAINZ_TOKEN, value)
        _listenBrainzToken.value = value
    }

    private fun write(flow: MutableStateFlow<Boolean>, key: String, value: Boolean) {
        persistence.saveBoolean(key, value)
        flow.value = value
    }

    private const val KEY_LISTENBRAINZ_ENABLED = "listenbrainz_enabled"
    private const val KEY_LISTENBRAINZ_TOKEN = "listenbrainz_token"
    private const val KEY_LISTENBRAINZ_PRIMARY_ARTIST = "listenbrainz_primary_artist_only"
}

/**
 * The first credited artist, for services that handle joint credits badly.
 *
 * The original is kept when there is no separator, so "AC/DC" stays intact.
 */
internal fun String.primaryArtist(): String =
    split(PRIMARY_ARTIST_SEPARATOR, limit = 2).first().trim().ifBlank { this }

private val PRIMARY_ARTIST_SEPARATOR = Regex("""\s*,\s*|\s+&\s+|\s+＆\s+""")
