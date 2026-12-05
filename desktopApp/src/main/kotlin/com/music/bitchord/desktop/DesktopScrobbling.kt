package com.music.bitchord.desktop

import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.durationMillis
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * Scrobbling to ListenBrainz.
 *
 * The token comes from [DesktopScrobbleSettings], with an environment variable
 * available for headless use.
 */
object DesktopScrobbling {
    private const val LISTENBRAINZ_ENDPOINT = "https://api.listenbrainz.org/1/submit-listens"

    private val client = HttpClient(CIO) {
        install(ContentNegotiation) { json(Json { ignoreUnknownKeys = true }) }
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var activeSongId: String? = null
    private var activeStartedAtMs = 0L

    val listenBrainzConfigured: Boolean
        get() = listenBrainzToken() != null && DesktopScrobbleSettings.listenBrainzEnabled.value

    private fun listenBrainzToken(): String? =
        DesktopScrobbleSettings.listenBrainzToken.value.takeIf(String::isNotBlank)
            ?: env("BITCHORD_LISTENBRAINZ_TOKEN")

    suspend fun updateNowPlaying(song: Song): Result<Unit> = runCatching {
        if (listenBrainzConfigured) {
            submitListenBrainz(song, "playing_now", 0L, song.durationMillis(), 0L)
        }
    }

    suspend fun scrobble(song: Song): Result<Unit> = runCatching {
        if (listenBrainzConfigured) {
            val timestamp = System.currentTimeMillis() / 1_000L
            submitListenBrainz(song, "single", activeStartedAtMs, song.durationMillis(), timestamp)
        }
    }

    /** Tracks the current song's start time for ListenBrainz submissions. */
    @Synchronized
    fun onPlaybackStateChanged(state: DesktopPlaybackState) {
        val song = state.song ?: return
        if (song.videoId != activeSongId) {
            activeSongId = song.videoId
            activeStartedAtMs = System.currentTimeMillis()
        }
    }

    /** Sends ListenBrainz's finished listen. */
    fun onPlaybackEnded(song: Song) {
        val startedAt = synchronized(this) {
            activeStartedAtMs.takeIf { activeSongId == song.videoId } ?: System.currentTimeMillis()
        }
        scope.launch {
            if (listenBrainzConfigured) {
                submitListenBrainz(song, "single", startedAt, song.durationMillis(), System.currentTimeMillis() / 1_000L)
            }
        }
    }

    private fun String.forListenBrainz(): String =
        if (DesktopScrobbleSettings.listenBrainzPrimaryArtistOnly.value) primaryArtist() else this

    private suspend fun submitListenBrainz(
        song: Song,
        listenType: String,
        startMs: Long,
        durationMs: Long,
        timestamp: Long,
    ) {
        val isPlayingNow = listenType == "playing_now"
        val response = client.post(LISTENBRAINZ_ENDPOINT) {
            header("Authorization", "Token ${listenBrainzToken()!!}")
            contentType(ContentType.Application.Json)
            setBody(
                buildJsonObject {
                    put("listen_type", listenType)
                    putJsonArray("payload") {
                        add(
                            buildJsonObject {
                                if (!isPlayingNow) put("listened_at", timestamp)
                                putJsonObject("track_metadata") {
                                    put("artist_name", song.artist.forListenBrainz())
                                    put("track_name", song.title)
                                    song.albumName?.let { put("release_name", it) }
                                    putJsonObject("additional_info") {
                                        put("submission_client", "BitChord")
                                        if (isPlayingNow) {
                                            put("position_ms", 0L)
                                            if (durationMs > 0) put("duration_ms", durationMs)
                                        } else {
                                            put("start_ms", startMs)
                                            put("end_ms", durationMs)
                                            if (durationMs > 0) put("duration_ms", durationMs)
                                        }
                                    }
                                }
                            },
                        )
                    }
                },
            )
        }
        check(response.status.value in 200..299) { "ListenBrainz returned HTTP ${response.status.value}" }
    }

    private fun env(name: String): String? = System.getenv(name)?.trim()?.takeIf(String::isNotBlank)
}
