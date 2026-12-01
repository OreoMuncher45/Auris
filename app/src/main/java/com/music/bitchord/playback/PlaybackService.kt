package com.music.bitchord.playback

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.audiofx.AudioEffect
import android.net.Uri
import android.widget.Toast
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.music.bitchord.data.TelemetryProvenance
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import android.util.Log
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.DeviceInfo
import androidx.media3.common.FlagSet
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.core.net.toUri
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import com.music.bitchord.data.presence.AndroidPresence
import androidx.media3.common.MediaMetadata
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.SonicAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.ffmpeg.FfmpegAudioRenderer
import androidx.media3.decoder.ffmpeg.FfmpegLibrary
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.RendererCapabilities
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ShuffleOrder
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.MediaCodecAudioRenderer
import androidx.media3.exoplayer.audio.SilenceSkippingAudioProcessor
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.upstream.BandwidthMeter
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.session.CommandButton
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaConstants
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import androidx.media3.session.MediaLibraryService.LibraryParams
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import com.google.common.util.concurrent.MoreExecutors
import kotlinx.coroutines.guava.future
import com.music.bitchord.playback.audio.SleepFadeLevel
import com.music.bitchord.playback.audio.ContainerBitrate
import com.music.bitchord.playback.audio.BitPerfectMixer
import com.music.bitchord.playback.audio.ExclusiveSession
import com.music.bitchord.playback.audio.bitperfect.MixerSession
import com.music.bitchord.playback.audio.bitperfect.AAudioExclusiveSession
import com.music.bitchord.data.settings.BitPerfectPath
import com.music.bitchord.playback.audio.DspChain
import com.music.bitchord.playback.audio.JamesDspConfig
import com.music.bitchord.playback.audio.JamesDspNative
import com.music.bitchord.playback.audio.JamesDspProcessor
import com.music.bitchord.playback.audio.SimulatedAtmosProcessor
import com.music.bitchord.playback.audio.LocalBitrateReading
import com.music.bitchord.playback.audio.MeasuredBitrateMeter
import com.music.bitchord.playback.usb.ExclusiveUsbOutput
import com.music.bitchord.playback.usb.UsbDacMonitor
import com.music.bitchord.playback.cast.CastController
import com.music.bitchord.playback.cast.CastPlayback
import com.music.bitchord.playback.cast.CastSink
import com.music.bitchord.playback.cast.CastStream
import com.music.bitchord.playback.audio.PrecisionAudioSink
import com.music.bitchord.playback.dsd.DsdExtractorsFactory
import com.music.bitchord.playback.audio.DirectAudioProbe
import com.music.bitchord.playback.audio.OutputNegotiator
import com.music.bitchord.playback.audio.PcmEncoding
import com.music.bitchord.playback.audio.SourceDescriptor
import com.music.bitchord.playback.audio.bluetooth.BluetoothAudioTracker
import com.music.bitchord.playback.audio.bluetooth.BluetoothTelemetry
import com.music.bitchord.MainActivity
import com.music.bitchord.data.listentogether.ListenTogether
import com.music.bitchord.data.listentogether.partyQueueIndexOf
import com.music.bitchord.data.listentogether.partyUpcomingAfter
import com.music.bitchord.R
import com.music.bitchord.data.LocalMediaRepository
import com.music.bitchord.data.innertube.InnertubeParser
import com.music.bitchord.data.YtMusicRepository
import com.music.bitchord.data.lyrics.EmbeddedLyrics
import com.music.bitchord.data.lyrics.LyricLine
import com.music.bitchord.data.lyrics.LyricsRepository
import com.music.bitchord.data.lyrics.LyricsSource
import com.music.bitchord.data.model.NOTIFICATION_ART_PX
import com.music.bitchord.data.model.youTubeThumbnailFallback
import com.music.bitchord.data.model.SearchFilter
import com.music.bitchord.data.model.SearchResult
import com.music.bitchord.data.model.BrowseItem
import com.music.bitchord.data.model.ShelfItem
import com.music.bitchord.data.model.artworkAt
import com.music.bitchord.data.model.PlaybackSourceType
import com.music.bitchord.data.model.isUnresolvedSpotify
import com.music.bitchord.data.model.QueueTier
import com.music.bitchord.data.sources.SourceKind
import com.music.bitchord.data.sources.SourceRegistry
import com.music.bitchord.download.Downloads
import com.music.bitchord.playback.QueueCoordinator.asQueueEntry
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.atomic.AtomicLong
import com.music.bitchord.data.Http
import com.music.bitchord.data.LikeState
import com.music.bitchord.data.NerdStats
import com.music.bitchord.data.RatingTarget
import com.music.bitchord.data.TrackLog
import com.music.bitchord.data.discord.DiscordRPC
import com.music.bitchord.data.discord.discordAudioQualityLine
import com.music.bitchord.data.innertube.PlaybackTracker
import com.music.bitchord.data.stats.ListeningRecorder
import com.music.bitchord.data.innertube.PlayerClient
import com.music.bitchord.data.innertube.StreamResolver
import com.music.bitchord.data.model.LikeStatus
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.scrobbling.LastFM
import com.music.bitchord.data.scrobbling.ListenBrainzManager
import com.music.bitchord.data.scrobbling.ScrobbleManager
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.data.settings.EqualizerMode
import com.music.bitchord.data.settings.OutputPcmMode
import com.music.bitchord.data.sources.SourceResolver
import com.music.bitchord.data.sources.SourceStream
import com.music.bitchord.data.sources.StreamFormat
import com.music.bitchord.data.sources.TrackMatcher
import com.music.bitchord.data.sources.mornye.SflxCatalog
import com.music.bitchord.data.sources.mornye.SflxHost
import com.music.bitchord.playback.smart.AutomixAnalysisSource
import com.music.bitchord.playback.smart.VersionAudioAligner
import com.music.bitchord.widget.MediaWidget
import com.music.bitchord.widget.MediaWidgetSnapshot
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import com.music.bitchord.data.model.playerArtPx
import com.music.bitchord.data.remote.RemoteArtworkStore
import com.music.bitchord.ui.player.prefetchAutoMixArtwork
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit
import com.music.bitchord.data.model.BrowseType
import com.music.bitchord.data.spotify.SPOTIFY_ALBUM_PREFIX
import com.music.bitchord.data.spotify.SPOTIFY_ARTIST_PREFIX
import com.music.bitchord.data.spotify.SPOTIFY_PAGE_PREFIX
import com.music.bitchord.data.spotify.SpotifyCard
import com.music.bitchord.data.spotify.SpotifyGraphQL
import com.music.bitchord.data.spotify.SpotifyHomeFeed
import com.music.bitchord.data.spotify.SpotifyHomeFeedParser
import com.music.bitchord.data.spotify.SpotifyHomeSource
import com.music.bitchord.data.spotify.SpotifyLibrary
import com.music.bitchord.data.spotify.SpotifyPages
import com.music.bitchord.data.spotify.SpotifyPlaylist
import com.music.bitchord.data.spotify.SpotifySearch
import com.music.bitchord.data.spotify.SpotifyTrack
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException


/** Session command used by both the player UI and the media notification. */
const val ACTION_TOGGLE_AUTOPLAY = "com.music.bitchord.action.TOGGLE_AUTOPLAY"

/** Session command used to smoothly swap the current track's version (film vs release). */
const val ACTION_SWAP_VERSION = "com.music.bitchord.action.SWAP_VERSION"
const val EXTRA_SWAP_MEDIA_ITEM = "bitchord.swap.media_item"

/** Session command used by the media notification's and the 4×1 widget's Favorite button. */
const val ACTION_TOGGLE_FAVORITE = "com.music.bitchord.action.TOGGLE_FAVORITE"

/** Session command used by the media notification's and the 4×1 widget's Shuffle button. */
const val ACTION_TOGGLE_SHUFFLE = "com.music.bitchord.action.TOGGLE_SHUFFLE"

/** Session actions exposed to Android Auto for the track that is playing. */
const val ACTION_START_STATION = "com.music.bitchord.action.START_STATION"
const val ACTION_REVERT_TO_ORIGINAL = "com.music.bitchord.action.REVERT_TO_ORIGINAL"
const val ACTION_SWAP_TO_VERSION = "com.music.bitchord.action.SWAP_TO_VERSION"

/** Session commands bracketing an explicit radio queue replacement. */
const val ACTION_BEGIN_RADIO_QUEUE = "com.music.bitchord.action.BEGIN_RADIO_QUEUE"
const val ACTION_COMMIT_RADIO_QUEUE = "com.music.bitchord.action.COMMIT_RADIO_QUEUE"

/** Session command behind the player menu's "Upgrade quality". */
const val ACTION_UPGRADE_QUALITY = "com.music.bitchord.action.UPGRADE_QUALITY"

/**
 * App-side gate for explicit quality retries.
 *
 * Automatic upgrades never pass through this object. Returning the remaining
 * wait rather than a Boolean gives the log enough information to distinguish
 * a deliberate throttle from a search which failed to start.
 */
internal class ManualUpgradeThrottle(private val cooldownMs: Long) {
    private var lastAcceptedAtMs: Long? = null

    @Synchronized
    fun tryAcquire(nowMs: Long): Long {
        val previous = lastAcceptedAtMs
        if (previous != null) {
            val remaining = cooldownMs - (nowMs - previous)
            if (remaining > 0) return remaining
        }
        lastAcceptedAtMs = nowMs
        return 0L
    }
}

/**
 * Session command carrying a rearrangement of the queue worked out by a
 * controller — see [QueueShuffle.reorderFromCommand].
 *
 * A command rather than the ordinary player call because the items a controller
 * can see have had their playback URIs stripped on the way out to it. The
 * permutation travels instead, and the session applies it to the items it holds.
 */
const val ACTION_REORDER_QUEUE = "com.music.bitchord.action.REORDER_QUEUE"

/** Where the rearrangement starts, and where each slot's new occupant stands now. */
const val EXTRA_REORDER_FROM = "bitchord.reorder.from"
const val EXTRA_REORDER_ORDER = "bitchord.reorder.order"

/**
 * Session command marking the span of a queue drag in the UI — see
 * [PartySync.beginQueueDrag]. Dragging a queue row sends a [Player.moveMediaItem]
 * per neighbour it crosses, same as before; what this brackets is only the
 * party publish those moves would otherwise trigger one at a time, so a jam
 * hears about the reorder once, when the row is dropped, not mid-drag.
 */
const val ACTION_QUEUE_DRAG = "com.music.bitchord.action.QUEUE_DRAG"
const val EXTRA_QUEUE_DRAG_ACTIVE = "bitchord.queueDrag.active"

/** A full first page for an explicitly requested station. */
private const val INITIAL_STATION_TRACKS = 24

/**
 * How long a version switch will sit on a not-yet-downloaded opening before
 * it gives up on the head — [com.music.bitchord.playback.AudioCache.awaitAnalysisHead]
 * both starts the fetch and waits on it, so this is the wait a listener sees
 * with the bar running. Shared by the two heads, which are fetched in
 * parallel, so it bounds the pair rather than being paid twice.
 */
private const val ALIGNMENT_HEAD_TIMEOUT_MS = 20_000L

/**
 * How long the cross-correlation itself may take once both heads are on disk.
 * It is pure computation over two forty-five second windows, so a run that
 * takes this long has run into contention rather than hard work, and the
 * caller swaps without a shift instead of holding the track any longer.
 *
 * The margin exists because a result that arrives *after* this deadline is
 * discarded whole: the field log showed a measurement succeed 10 ms past a
 * tighter budget, and the swap still went out with no shift even though the
 * offset had been computed and cached. Better a longer bar than a wrong
 * second.
 */
private const val ALIGNMENT_MEASURE_TIMEOUT_MS = 30_000L

/**
 * How long the playing renditions get to correlate before the analysis copies
 * are tried instead.
 *
 * Short, because the usual answer here is "the target has no bytes yet" and
 * that is discovered almost at once: the reader gets an end-of-stream where
 * the disk runs out. The bound only exists so a decoder that opens but crawls
 * cannot spend the whole switch's patience on the copy that is not there.
 */
private const val ALIGNMENT_RENDITION_TIMEOUT_MS = 8_000L

private fun Song.canStartStation(): Boolean =
    videoId.isNotBlank() &&
        !videoId.startsWith("content://") &&
        !videoId.startsWith("file://")

/**
 * Background playback via Media3. A [MediaLibraryService] gives us the media
 * notification, lockscreen/Bluetooth controls, and Android Auto surface for
 * free; UI processes attach with a MediaController.
 *
 * Queue items carry a `bitchord://watch?v=<videoId>` URI. The actual stream
 * URL is resolved lazily by [ResolvingDataSource] the moment ExoPlayer opens
 * the item — stream URLs expire after a few hours, so resolving at play time
 * (on Media3's loader thread, hence runBlocking is safe) keeps queues valid.
 *
 * A single ExoPlayer owns the queue and backs the session for the service's
 * whole life; [CrossfadeController] rides on top of it as volume automation.
 */
@UnstableApi
class PlaybackService : MediaLibraryService() {

    private var mediaSession: MediaLibrarySession? = null
private enum class SearchProvider { SPOTIFY, YOUTUBE }
    private data class SpotifySearchSnapshot(
        val songs: List<Song>,
        val playlists: List<SpotifyPlaylist>,
        val albums: List<SpotifyPlaylist>,
    )
    private data class CachedSearchResponse(
        val provider: SearchProvider,
        val accountKey: String?,
        val spotifyAccountKey: String? = null,
        val spotifySessionStamp: AppSettings.SpotifySessionStamp? = null,
        val listenerStamp: ListenerStamp? = null,
        val spotify: SpotifySearchSnapshot? = null,
        val ytSongs: List<Song> = emptyList(),
        val ytBrowses: List<BrowseItem> = emptyList(),
    )
    private data class CachedSongEntry(
        val song: Song,
        val spotifySession: AppSettings.SpotifySessionStamp? = null,
    )

    private data class ScopedAutoParent(
        val parentId: String,
        val listener: ListenerStamp?,
        val spotifySession: AppSettings.SpotifySessionStamp?,
        val trackId: String? = null,
    )

    private val autoSearchCache = ConcurrentHashMap<String, CachedSearchResponse>()
    private val autoTrackParentLock = Any()
    private val autoTrackParentById = object : LinkedHashMap<String, ScopedAutoParent>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ScopedAutoParent>?): Boolean =
            size > MAX_AUTO_PARENT_CACHE_ENTRIES
    }
    private val spotifyApiJson = Json { ignoreUnknownKeys = true; isLenient = true }
    /**
     * Android Auto's search results, by query, for the session they were read
     * for: a search that lands after a switch, even away and back, is neither
     * kept nor served to the session that took over.
     */
    private val searchCache = ListenerScopedCache<ListenerStamp, Pair<List<Song>, List<BrowseItem>>>(
        MAX_AUTO_SEARCH_CACHE_ENTRIES,
    ) { listenerStamp() }
    /**
     * Songs listed to Android Auto, by video id, for resolving a row it hands
     * back. Scoped to both the Innertube listener generation and, for Spotify
     * rows, the originating Spotify session generation.
     */
    private val songCache = ListenerScopedCache<ListenerStamp, CachedSongEntry> { listenerStamp() }

    /** Caches [songs] read for [session]; dropped when that is no longer the current session. */
    private fun cacheSongs(session: ListenerStamp, songs: Iterable<Song>) =
        songCache.putAll(session, songs.map { CachedSongEntry(it) }) { it.song.videoId }

    /** Caches Spotify [songs] bound to both [session] and [spotifySession]. */
    private fun cacheSpotifySongs(
        session: ListenerStamp,
        spotifySession: AppSettings.SpotifySessionStamp,
        songs: Iterable<Song>,
    ) {
        val entries = songs.map { CachedSongEntry(it, spotifySession) }
        if (entries.isEmpty()) return
        AppSettings.whileSpotifySession(spotifySession) {
            synchronized(spotifyAccountSyncLock) {
                if (listenerStamp() != session) return@synchronized
                songCache.putAll(session, entries) { it.song.videoId }
            }
        }
    }

    private fun cachedSongEntry(mediaId: String): ListenerScopedCache.Entry<CachedSongEntry>? {
        val entry = songCache.entry(mediaId) ?: return null
        val scoped = entry.value
        if (!entry.shared && scoped.spotifySession != null && scoped.spotifySession != spotifySessionStamp()) {
            return null
        }
        return entry
    }

    private fun cachedSong(mediaId: String): Song? = cachedSongEntry(mediaId)?.value?.song

    /** [stamp] as the session layer names it, to bind a request to it. */
    private fun innertubeStamp(stamp: ListenerStamp) =
        com.music.bitchord.data.innertube.Innertube.ListenerStamp(stamp.listener, stamp.generation)

    /** Caches [songs] that belong to no account: files on the device, downloads. */
    private fun cacheSharedSongs(songs: Iterable<Song>) =
        songCache.putShared(songs.map { CachedSongEntry(it) }) { it.song.videoId }

    private fun spotifyPlaylistRowMediaId(parentId: String, trackId: String): String =
        "$AUTO_SPOTIFY_ROW_PREFIX${Uri.encode(parentId)}|${Uri.encode(trackId)}"

    private fun rememberAutoParent(
        mediaId: String,
        parentId: String,
        listener: ListenerStamp? = listenerStamp(),
        spotifySession: AppSettings.SpotifySessionStamp? = null,
        trackId: String? = null,
    ) {
        val write = {
            if (listener == null || listener == listenerStamp()) {
                synchronized(autoTrackParentLock) {
                    autoTrackParentById[mediaId] = ScopedAutoParent(parentId, listener, spotifySession, trackId)
                }
            }
        }
        if (spotifySession != null) {
            AppSettings.whileSpotifySession(spotifySession) {
                synchronized(spotifyAccountSyncLock) { write() }
            }
        } else {
            write()
        }
    }

    private fun resolveAutoParentEntry(mediaId: String): ScopedAutoParent? {
        val entry = synchronized(autoTrackParentLock) { autoTrackParentById[mediaId] } ?: return null
        if (entry.listener != null && entry.listener != listenerStamp()) {
            synchronized(autoTrackParentLock) {
                if (autoTrackParentById[mediaId] === entry) autoTrackParentById.remove(mediaId)
            }
            return null
        }
        if (entry.spotifySession != null && entry.spotifySession != spotifySessionStamp()) {
            synchronized(autoTrackParentLock) {
                if (autoTrackParentById[mediaId] === entry) autoTrackParentById.remove(mediaId)
            }
            return null
        }
        return entry
    }

    private fun resolveAutoParent(mediaId: String): String? =
        resolveAutoParentEntry(mediaId)?.parentId

    private fun clearAutoParent(mediaId: String) {
        synchronized(autoTrackParentLock) {
            autoTrackParentById.remove(mediaId)
        }
    }

    /**
     * [YtMusicRepository.home] cached briefly for Android Auto's browse tree.
     *
     * Recents and Quick Picks each read the same home feed, and Auto re-runs
     * `onGetChildren` every time either folder is opened — including just
     * backing out and back in. Without this, one glance at Quick Picks after
     * Recents paid for the full three-way home fetch twice in a row, which is
     * most of what read as lag browsing the car UI. The window is short
     * enough that a pull-to-refresh-style wait for genuinely new content
     * never has to wait this long for it.
     */
    /**
     * One account-bound Auto folder as it was fetched: when, its songs, the
     * token for its next page, and the [Innertube.listener] it was read for.
     * Kept as one object so a folder's rows, its continuation and the account
     * they are checked against all come from the same fetch, and a listing
     * read for one account or profile is never shown or played under another.
     */
    private class AutoListing(
        val at: Long,
        val songs: List<Song>,
        val listener: String?,
        val continuation: String? = null,
        val generation: Long = com.music.bitchord.data.innertube.Innertube.listenerGeneration,
    )

    private fun currentListener(): String? = com.music.bitchord.data.innertube.Innertube.listener

    /** Who is listening now, and how many account switches it took to get here. */
    private fun listenerStamp(): ListenerStamp {
        // Generation first: a switch landing between the two reads then reads
        // as stale, never as current.
        val generation = com.music.bitchord.data.innertube.Innertube.listenerGeneration
        return ListenerStamp(currentListener(), generation)
    }

    /** [listing] when it was read for the listener session now, and holds something. */
    private fun AutoListing?.forCurrentListener(): AutoListing? {
        val current = listenerStamp()
        return this?.takeIf {
            it.songs.isNotEmpty() &&
                it.listener == current.listener &&
                it.generation == current.generation
        }
    }

    /**
     * [YtMusicRepository.recents] cached for Android Auto's browse tree.
     */
    private var cachedRecents: AutoListing? = null
    private val recentsMutex = Mutex()
    private val RECENTS_CACHE_TTL_MS = 30_000L

    private suspend fun cachedRecentsSongs(): List<Song> = cachedRecentsListing()?.songs.orEmpty()

    private suspend fun cachedRecentsListing(): AutoListing? = recentsMutex.withLock {
        cachedRecents.forCurrentListener()?.let { if (isFresh(it.at, RECENTS_CACHE_TTL_MS)) return it }
        val stamp = listenerStamp()
        val listener = stamp.listener
        val songs = try {
            withTimeoutOrNull(4000L) {
                YtMusicRepository.recents().getOrNull()
            } ?: emptyList()
        } catch (_: Exception) {
            emptyList()
        }
        if (songs.isEmpty()) return null
        // Read for an account that is no longer the one listening, or across
        // a switch away and back, which can hand back the other account's rows.
        if (stamp != listenerStamp()) return null
        cacheSongs(stamp, songs)
        AutoListing(SystemClock.elapsedRealtime(), songs, listener, generation = stamp.generation).also { cachedRecents = it }
    }

    /**
     * [YtMusicRepository.quickPicks] cached for Android Auto's browse tree.
     * Excludes listening history songs to guarantee strictly unique data.
     */
    private var cachedQuickPicks: AutoListing? = null
    private val quickPicksMutex = Mutex()
    private val QUICK_PICKS_CACHE_TTL_MS = 60_000L

    private suspend fun cachedQuickPicksSongs(): List<Song> = cachedQuickPicksListing()?.songs.orEmpty()

    private suspend fun cachedQuickPicksListing(): AutoListing? = quickPicksMutex.withLock {
        cachedQuickPicks.forCurrentListener()?.let { if (isFresh(it.at, QUICK_PICKS_CACHE_TTL_MS)) return it }
        val stamp = listenerStamp()
        val listener = stamp.listener
        val recentsIds = cachedRecents.forCurrentListener()?.songs?.mapTo(HashSet()) { it.videoId } ?: emptySet()
        val songs = try {
            withTimeoutOrNull(4000L) {
                YtMusicRepository.quickPicks(excludeSongIds = recentsIds).getOrNull()
            } ?: emptyList()
        } catch (_: Exception) {
            emptyList()
        }
        if (songs.isEmpty()) return null
        // Read for an account that is no longer the one listening, or across
        // a switch away and back, which can hand back the other account's rows.
        if (stamp != listenerStamp()) return null
        cacheSongs(stamp, songs)
        AutoListing(SystemClock.elapsedRealtime(), songs, listener, generation = stamp.generation).also { cachedQuickPicks = it }
    }

    /**
     * [YtMusicRepository.browseSongs] for Liked Music cached for Android Auto's
     * browse tree, with the token for the page after its songs.
     */
    private var cachedLiked: AutoListing? = null
    private val likedMutex = Mutex()
    private val LIKED_CACHE_TTL_MS = 60_000L

    private suspend fun cachedLikedSongs(): List<Song> = cachedLikedListing()?.songs.orEmpty()

    private suspend fun cachedLikedListing(): AutoListing? = likedMutex.withLock {
        val stamp = listenerStamp()
        val listener = stamp.listener
        if (listener == null) {
            cachedLiked = null
            return null
        }
        cachedLiked.forCurrentListener()?.let { if (isFresh(it.at, LIKED_CACHE_TTL_MS)) return it }
        val page = try {
            withTimeoutOrNull(4000L) {
                YtMusicRepository.browseSongs(YtMusicRepository.LIKED_MUSIC).getOrNull()?.takeIf { it.songs.isNotEmpty() }
                    ?: YtMusicRepository.browseSongs("LM").getOrNull()?.takeIf { it.songs.isNotEmpty() }
                    ?: run {
                        val libPlaylists = YtMusicRepository.libraryPlaylists().getOrNull()
                        val likedCard = libPlaylists?.firstOrNull {
                            it.browseId == "VLLM" || it.title.contains("liked", ignoreCase = true)
                        }
                        val likedBrowseId = likedCard?.browseId
                        if (likedBrowseId != null) {
                            YtMusicRepository.browseSongs(likedBrowseId).getOrNull()?.takeIf { it.songs.isNotEmpty() }
                        } else null
                    }
                    ?: YtMusicRepository.browseSongs("FEmusic_liked_videos").getOrNull()
            }
        } catch (_: Exception) {
            null
        }
        val songs = page?.songs.orEmpty()
        if (songs.isEmpty()) return null
        // Read for an account that is no longer the one listening, across a
        // switch away and back, or while a candidate account was being
        // validated (its credentials are installed before it is accepted): not
        // this listener's likes. Checked and seeded in one step on the main
        // thread, where a candidate is installed and restored, so a rejection
        // can't land between the check and the seed.
        val ours = withContext(Dispatchers.Main.immediate) {
            (stamp == listenerStamp() && !com.music.bitchord.ui.CandidateValidation.session.active).also { current ->
                if (current) LikeState.seedLiked(songs.mapTo(HashSet()) { it.videoId })
            }
        }
        if (!ours) return null
        cacheSongs(stamp, songs)
        AutoListing(SystemClock.elapsedRealtime(), songs, listener, page?.continuation, stamp.generation).also { cachedLiked = it }
    }

    /**
     * The home feed, when it was read and the [Innertube.listener] it was read
     * for, published as one record so a reader never pairs one account's feed
     * with another's listener.
     */
    private class CachedHome(
        val at: Long,
        val feed: com.music.bitchord.data.model.HomeFeed,
        val listener: String?,
        val generation: Long = com.music.bitchord.data.innertube.Innertube.listenerGeneration,
    )
    private var cachedHome: CachedHome? = null
    private val homeMutex = Mutex()
    private val HOME_CACHE_TTL_MS = 60_000L
    private val HOME_NETWORK_TIMEOUT_MS = 2_500L

    private suspend fun cachedHomeFeed(): com.music.bitchord.data.model.HomeFeed? = homeMutex.withLock {
        val stamp = listenerStamp()
        val listener = stamp.listener
        cachedHome?.takeIf { it.listener == listener && it.generation == stamp.generation }?.let {
            if (SystemClock.elapsedRealtime() - it.at < HOME_CACHE_TTL_MS) return it.feed
        }
        val feed = try {
            withTimeoutOrNull(HOME_NETWORK_TIMEOUT_MS) {
                YtMusicRepository.home().getOrNull()
            }
        } catch (_: Exception) {
            null
        } ?: return null
        if (stamp != listenerStamp()) return null
        cachedHome = CachedHome(SystemClock.elapsedRealtime(), feed, listener, stamp.generation)
        feed
    }

    /**
     * The account's playlist cards, with when they were read, kept for the
     * session that read them: a profile switch under the same cookie (or a
     * switch away and back) empties it, and a fetch that lands after one
     * files nothing. See [ListenerScopedCache].
     */
    private val playlistCardsCache = ListenerScopedCache<ListenerStamp, Pair<Long, List<ShelfItem>>> { listenerStamp() }
    private val playlistsMutex = Mutex()
    private val PLAYLISTS_CACHE_TTL_MS = 60_000L

    /**
     * The account's playlists, as cards Android Auto can browse.
     *
     * [YtMusicRepository.userPlaylists] is the list the app's own Library
     * screen shows: the library feed followed through its continuations and
     * narrowed to the playlists on it. It is the *primary* answer here, not a
     * fallback, because it is the only one of the two that sees past the
     * first page of the feed — which is where a long playlist collection
     * lives — and because a folder that lists something different from the
     * app is a bug waiting to be reported twice.
     *
     * [YtMusicRepository.libraryPlaylists] is the raw first page of the same
     * feed, cards and all. It is still worth having: it is one request
     * instead of a walk, so it answers fast when the feed is short, and it
     * sees the cards the playlist filter drops.
     *
     * What used to be here asked for the raw page first and only fell
     * through to the playlist list when the request *failed*, because `?:`
     * fires on a null and not on an empty list. An account whose library
     * page came back without cards therefore got an empty Playlists folder
     * in Android Auto while the app showed them perfectly well.
     */
    private suspend fun fetchPlaylistCards(): List<ShelfItem> = try {
        withTimeoutOrNull(PLAYLISTS_FETCH_TIMEOUT_MS) {
            val playlists = YtMusicRepository.userPlaylists().getOrNull()
                ?.map {
                    ShelfItem(
                        title = it.title,
                        subtitle = it.subtitle,
                        thumbnailUrl = it.thumbnailUrl,
                        videoId = null,
                        browseId = "VL${it.playlistId}",
                    )
                }
                .orEmpty()
            if (playlists.isNotEmpty()) {
                playlists
            } else {
                // Nothing from the playlist list: read the raw feed instead,
                // narrowed to what can actually be browsed as a playlist.
                YtMusicRepository.libraryPlaylists().getOrNull()
                    ?.filter { it.browseId?.startsWith("VL") == true }
                    .orEmpty()
            }
        } ?: emptyList()
    } catch (_: Exception) {
        emptyList()
    }

    private suspend fun cachedPlaylistCards(): List<ShelfItem> = playlistsMutex.withLock {
        if (com.music.bitchord.data.innertube.Innertube.cookie == null) return emptyList()
        // The session the cards are read for: filed under it, or not at all.
        val owner = listenerStamp()
        playlistCardsCache[PLAYLIST_CARDS_KEY]?.let { (at, cards) ->
            if (SystemClock.elapsedRealtime() - at < PLAYLISTS_CACHE_TTL_MS && cards.isNotEmpty()) return cards
        }
        // Sent as that session only; a stale scope may refresh and retry as it.
        val cards = com.music.bitchord.data.innertube.Innertube.asListenerRecoverably(innertubeStamp(owner)) { fetchPlaylistCards() }
        // Read for a session that has since ended: neither kept nor shown.
        if (owner != listenerStamp()) return emptyList()
        if (cards.isNotEmpty()) playlistCardsCache.put(owner, PLAYLIST_CARDS_KEY, SystemClock.elapsedRealtime() to cards)
        cards
    }

    private fun snapshotRecents(): AutoListing? = cachedRecents.forCurrentListener()
    private fun snapshotQuickPicks(): AutoListing? = cachedQuickPicks.forCurrentListener()
    private fun snapshotLiked(): AutoListing? = cachedLiked.forCurrentListener()?.takeIf { it.listener != null }
    private fun snapshotPlaylistCards(): List<ShelfItem> {
        return playlistCardsCache[PLAYLIST_CARDS_KEY]?.second.orEmpty()
    }
    private fun snapshotHome(): CachedHome? {
        val current = listenerStamp()
        return cachedHome?.takeIf { it.listener == current.listener && it.generation == current.generation }
    }

    /** Every Auto folder listing a tapped row can still be played from. */
    private val autoBrowseContexts = AutoBrowseContexts()

    /** The job reading later pages of the folder Auto last started. */
    private var autoContinuationJob: Job? = null

    /**
     * The pages that job has added, in order, by queue entry. A station request
     * replays the ones added during its lookup onto the queue it started from,
     * so a folder page landing meanwhile reads as the same queue, while a user
     * edit (to any row, a page's included) still reads as one. Main thread only.
     */
    private val autoContinuationInserts = ArrayList<ContinuationInsert>()

    /** Bumped whenever [autoContinuationInserts] is cleared, so a reader can tell a new folder from a grown one. */
    private var autoContinuationEpoch = 0

    private fun clearAutoContinuation() {
        autoContinuationJob?.cancel()
        autoContinuationJob = null
        pendingAutoInstalls.following = null
        autoContinuationInserts.clear()
        autoContinuationEpoch++
    }

    /** The Auto queues handed to Media3 and not installed or refused yet; see [PendingAutoInstalls]. Main thread only. */
    private val pendingAutoInstalls = PendingAutoInstalls()

    /**
     * Whether [items] are a pending Auto queue and the session it was built
     * for is no longer the one signed in: an account switch, even one away and
     * back, landed between the build and the install. That queue is not
     * installed, and its continuation stops, so a folder listed for one
     * account never starts playing under another. A queue of no account is
     * never refused. Main thread only.
     *
     * Each queue is matched to its own record, so a second build landing
     * before the first is installed can't leave the first unchecked.
     */
    private fun refusesStaleAutoInstall(items: List<MediaItem>): Boolean {
        val entryAt = { index: Int -> items.getOrNull(index)?.queueEntryId }
        val pending = pendingAutoInstalls.refuses(items.size, entryAt, listenerStamp()) ?: return false
        Log.w("BitChord", "Auto queue not installed: the account changed after it was built")
        // Its own continuation only: a later queue's goes on.
        if (pendingAutoInstalls.refused(pending)) clearAutoContinuation()
        // The controller that asked for it hears why nothing started, as it
        // does for a row refused before the build.
        pending.onRefused()
        return true
    }

    /**
     * After a session player installed [items]: when they are a pending Auto
     * queue, its continuation learns the entries the folder was installed as
     * (a later queue carrying the same source id mints its own). Main thread
     * only.
     */
    private fun onSessionQueueSet(items: List<MediaItem>) {
        val pending = pendingAutoInstalls.installedOrNull(items.size) { items.getOrNull(it)?.queueEntryId } ?: return
        pending.installed.complete(items.mapNotNullTo(HashSet()) { it.queueEntryId }.takeIf { it.isNotEmpty() })
    }

    /**
     * [songs] as Auto rows whose ids name this very listing, so a tap plays
     * the folder from that row — see [AutoBrowseContexts].
     *
     * [listener] is the [Innertube.listener] the listing was read for — a
     * cached listing's own, not whoever is signed in now; pass null for a
     * folder that belongs to no account.
     */
    private fun autoBrowseItems(
        songs: List<Song>,
        source: QueueSource,
        listener: String?,
        continuation: String? = null,
        parentBrowseId: String? = null,
    ): List<MediaItem> {
        if (songs.isEmpty()) return emptyList()
        val token = autoBrowseContexts.register(AutoBrowseContext(songs, continuation, listener, source))
        return songs.mapIndexed { index, song ->
            song.toMediaItem(parentBrowseId = parentBrowseId).buildUpon()
                .setMediaId(AutoBrowseContexts.mediaId(token, index))
                .build()
        }
    }

    /**
     * Reads the pages of an Auto-started folder after its first one and adds
     * them behind the folder's last track in the queue, ahead of anything
     * AutoPlay has appended.
     *
     * Stops when the folder runs dry, after [AUTO_CONTINUATION_MAX_PAGES],
     * when the account changes, or once the queue no longer holds the folder
     * — the driver started something else — or the listener has played past
     * it. A later Auto start cancels it.
     *
     * Called on the main thread once the folder's queue is built, before
     * Media3 has installed it, so the queue is read only after the playlist
     * change that installs it — the one that puts [startEntryId] at
     * [startIndex] — and never as the one it replaces, whatever else edits
     * that one first.
     */
    private fun followAutoBrowseContinuation(context: AutoBrowseContext, installed: CompletableDeferred<HashSet<String>?>) {
        clearAutoContinuation()
        val first = context.continuation ?: return
        val sourceId = context.source.id ?: return
        // Installation is reported by whichever session player Media3 hands
        // the queue to (see [onSessionQueueSet]), not by a listener on the
        // player active now: a crossfade can hand off before Media3 applies it.
        autoContinuationJob = scope.launch {
            followAutoBrowsePages(context, first, sourceId, installed)
        }
    }

    private suspend fun followAutoBrowsePages(
        context: AutoBrowseContext,
        first: String,
        sourceId: String,
        installed: CompletableDeferred<HashSet<String>?>,
    ) {
        val seen = context.songs.mapTo(HashSet()) { it.videoId }
        // Any account switch from here on, even one that switches back, ends
        // the folder: a page in flight across it may be the other account's.
        // The session the folder is grown under: each page is sent bound to it,
        // so a switch after [stillOurs] says yes still can't sign it as another.
        val session = com.music.bitchord.data.innertube.Innertube.listenerStamp()
        val generation = session.generation
        val listener = session.listener
        fun stillOurs() = context.belongsTo(currentListener()) &&
            com.music.bitchord.data.innertube.Innertube.listenerGeneration == generation
        // A token handed back a second time is the feed looping back.
        val tokens = hashSetOf(first)
        var next: String? = first
        var pages = 0
        while (next != null && pages++ < AUTO_CONTINUATION_MAX_PAGES) {
            // Before every fetch, a page with nothing new included: no request
            // for a folder that is no longer this driver's to grow.
            if (!stillOurs() || castPlayback.active) return
            if (installed.isCompleted) {
                val exoPlayer = player ?: return
                val queuedSongs = (0 until exoPlayer.mediaItemCount).map { exoPlayer.getMediaItemAt(it).toSong() }
                autoContinuationInsertIndex(queuedSongs, sourceId, exoPlayer.currentMediaItemIndex, installed.await())
                    ?: return
            }
            val token: String = next
            val page = withContext(Dispatchers.IO) {
                try {
                    withTimeoutOrNull(AUTO_CONTINUATION_TIMEOUT_MS) {
                        com.music.bitchord.data.innertube.Innertube.asListener(session) {
                            YtMusicRepository.moreSongs(token).getOrNull()
                        }
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
            } ?: return
            if (!stillOurs()) return
            // Only a missing or repeated token ends the folder: a page of songs
            // already queued, or only blocked ones, can still have more after
            // it. [AUTO_CONTINUATION_MAX_PAGES] bounds a feed that never ends.
            next = page.continuation?.takeIf { tokens.add(it) }
            val fresh = page.songs
                .filter { seen.add(it.videoId) }
                .filterNot(AppSettings::isSongBlocked)
            if (fresh.isEmpty()) continue
            cacheSongs(ListenerStamp(listener, generation), fresh)
            // Until Media3 has installed the folder, the queue is the one it replaces.
            // Paired so a folder with no entry ids still reads as installed.
            val folderEntries = withTimeoutOrNull(AUTO_QUEUE_INSTALL_TIMEOUT_MS) { installed.await() to Unit }
                ?.first ?: if (installed.isCompleted) null else return
            // The wait can be long enough for the account to change.
            if (!stillOurs()) return
            // Not tied to the player it was installed on: a crossfade hands the same queue to the
            // other player. Whether the queue still holds this folder is what
            // decides, below.
            val exoPlayer = player ?: return
            if (castPlayback.active) return
            val queuedSongs = (0 until exoPlayer.mediaItemCount).map { exoPlayer.getMediaItemAt(it).toSong() }
            // Once the listener has played past the folder, behind it is history.
            val insertAt = autoContinuationInsertIndex(
                queuedSongs,
                sourceId,
                exoPlayer.currentMediaItemIndex,
                folderEntries,
            ) ?: return
            val queued = queuedSongs.mapTo(HashSet()) { it.videoId }
            val additions = fresh
                .filter { it.videoId !in queued }
                .map { song ->
                    song.copy(
                        playbackSource = context.source.title,
                        playbackSourceType = context.source.type,
                        playbackSourceId = sourceId,
                    ).asQueueEntry(QueueTier.CONTEXT).toMediaItem()
                }
            if (additions.isNotEmpty()) {
                val anchor = exoPlayer.getMediaItemAt(insertAt - 1)
                autoContinuationInserts += ContinuationInsert(anchor.queueKey(), additions.map { it.queueKey() })
                folderEntries?.let { entries -> additions.mapNotNullTo(entries) { it.queueEntryId } }
                exoPlayer.addMediaItems(insertAt, additions)
            }
        }
    }

    private fun isFresh(at: Long, ttlMs: Long): Boolean =
        SystemClock.elapsedRealtime() - at < ttlMs

   private fun isHomeFresh(): Boolean =
        snapshotHome()?.let { isFresh(it.at, HOME_CACHE_TTL_MS) } ?: false

    private data class YtScopedSongs(
        val cookie: String?,
        val fetchedAtMs: Long,
        val songs: List<Song>,
    )

    private val ytBrowseSongsCache = ConcurrentHashMap<String, YtScopedSongs>()
    @Volatile
    private var lastYtBrowseCookie: String? = null
    private val YT_BROWSE_CACHE_TTL_MS = 60_000L

    private fun syncYtBrowseCache(cookie: String?) {
        if (lastYtBrowseCookie != cookie) {
            ytBrowseSongsCache.clear()
            autoSearchCache.entries.removeIf { it.value.provider == SearchProvider.YOUTUBE }
            synchronized(autoTrackParentLock) {
                autoTrackParentById.entries.removeIf {
                    it.value.spotifySession == null &&
                        !it.value.parentId.startsWith("spotify_") &&
                        it.value.parentId != MEDIA_DOWNLOADS_ID &&
                        it.value.parentId != MEDIA_LOCAL_MUSIC_ID
                }
            }
            lastYtBrowseCookie = cookie
        }
    }
    private suspend fun loadYtBrowseSongs(parentId: String, timeoutMs: Long = 3_000L): List<Song> {
        val cookie = com.music.bitchord.data.innertube.Innertube.cookie
        syncYtBrowseCache(cookie)
        val cached = ytBrowseSongsCache[parentId]
        if (cached != null && cached.cookie == cookie && isFresh(cached.fetchedAtMs, YT_BROWSE_CACHE_TTL_MS)) {
            cached.songs.forEach { cacheSongs(listenerStamp(), listOf(it)) }
            return cached.songs
        }
        val songs = try {
            withTimeoutOrNull(timeoutMs) {
                when {
                    parentId.startsWith("playlist:") -> {
                        val playlistId = parentId.removePrefix("playlist:")
                        YtMusicRepository.browseSongs("VL$playlistId").getOrNull()?.songs?.ifEmpty { null }
                            ?: YtMusicRepository.browseSongs(playlistId).getOrNull()?.songs
                    }
                    parentId.startsWith("browse:") -> {
                        val browseId = parentId.removePrefix("browse:")
                        YtMusicRepository.browseSongs(browseId).getOrNull()?.songs
                    }
                    else -> null
                }
            } ?: emptyList()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }
        val currentCookie = com.music.bitchord.data.innertube.Innertube.cookie
        if (currentCookie != cookie) {
            syncYtBrowseCache(currentCookie)
            return emptyList()
        }
        if (songs.isNotEmpty()) {
            songs.forEach { cacheSongs(listenerStamp(), listOf(it)) }
            if (ytBrowseSongsCache.size >= 30 && !ytBrowseSongsCache.containsKey(parentId)) {
                ytBrowseSongsCache.clear()
            }
            ytBrowseSongsCache[parentId] = YtScopedSongs(
                cookie = currentCookie,
                fetchedAtMs = SystemClock.elapsedRealtime(),
                songs = songs,
            )
            return songs
        }
        return cached?.takeIf { it.cookie == currentCookie }?.songs.orEmpty()
    }

private suspend fun fetchFreshPlaylistCards(): List<ShelfItem>? = playlistsMutex.withLock {
        if (com.music.bitchord.data.innertube.Innertube.cookie == null) return null
        val owner = listenerStamp()
        val cards = com.music.bitchord.data.innertube.Innertube.asListenerRecoverably(innertubeStamp(owner)) {
            fetchPlaylistCards()
        }
        if (owner != listenerStamp() || cards.isEmpty()) return null
        playlistCardsCache.put(owner, PLAYLIST_CARDS_KEY, SystemClock.elapsedRealtime() to cards)
        cards
    }

    private suspend fun fetchFreshRecentsSongs(): List<Song>? = recentsMutex.withLock {
        val stamp = listenerStamp()
        val songs = try {
            withTimeoutOrNull(4_000L) {
                YtMusicRepository.recents().getOrNull()
            } ?: emptyList()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }
        if (songs.isNotEmpty() && stamp == listenerStamp()) {
            cachedRecents = AutoListing(SystemClock.elapsedRealtime(), songs, stamp.listener, generation = stamp.generation)
            cacheSongs(stamp, songs)
            return songs
        }
        null
    }

    private suspend fun fetchFreshQuickPicksSongs(): List<Song>? = quickPicksMutex.withLock {
        val stamp = listenerStamp()
        val recentsIds = snapshotRecents()?.songs?.mapTo(HashSet()) { it.videoId } ?: emptySet()
        val songs = try {
            withTimeoutOrNull(4_000L) {
                YtMusicRepository.quickPicks(excludeSongIds = recentsIds).getOrNull()
            } ?: emptyList()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }
        if (songs.isNotEmpty() && stamp == listenerStamp()) {
            cachedQuickPicks = AutoListing(SystemClock.elapsedRealtime(), songs, stamp.listener, generation = stamp.generation)
            cacheSongs(stamp, songs)
            return songs
        }
        null
    }

    private suspend fun fetchFreshLikedSongs(): List<Song>? = likedMutex.withLock {
        val stamp = listenerStamp()
        val listener = stamp.listener ?: return null
        val songs = try {
            withTimeoutOrNull(4_000L) {
                YtMusicRepository.browseSongs(YtMusicRepository.LIKED_MUSIC).getOrNull()?.songs?.ifEmpty { null }
                    ?: YtMusicRepository.browseSongs("LM").getOrNull()?.songs?.ifEmpty { null }
                    ?: run {
                        val libPlaylists = YtMusicRepository.libraryPlaylists().getOrNull()
                        val likedCard = libPlaylists?.firstOrNull {
                            it.browseId == "VLLM" || it.title.contains("liked", ignoreCase = true)
                        }
                        val likedBrowseId = likedCard?.browseId
                        if (likedBrowseId != null) {
                            YtMusicRepository.browseSongs(likedBrowseId).getOrNull()?.songs
                        } else null
                    }
                    ?: YtMusicRepository.browseSongs("FEmusic_liked_videos").getOrNull()?.songs
            } ?: emptyList()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }
        if (songs.isEmpty()) return null
        val ours = withContext(Dispatchers.Main.immediate) {
            (stamp == listenerStamp() && !com.music.bitchord.ui.CandidateValidation.session.active).also { current ->
                if (current) LikeState.seedLiked(songs.mapTo(HashSet()) { it.videoId })
            }
        }
        if (!ours) return null
        cacheSongs(stamp, songs)
        cachedLiked = AutoListing(SystemClock.elapsedRealtime(), songs, listener, generation = stamp.generation)
        songs
    }

    private suspend fun fetchFreshHomeFeed(): com.music.bitchord.data.model.HomeFeed? = homeMutex.withLock {
        val stamp = listenerStamp()
        val feed = try {
            withTimeoutOrNull(HOME_NETWORK_TIMEOUT_MS) {
                YtMusicRepository.home().getOrNull()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        } ?: return null
        if (stamp != listenerStamp()) return null
        cachedHome = CachedHome(SystemClock.elapsedRealtime(), feed, stamp.listener, stamp.generation)
        feed
    }
    private data class AccountScopedList<T>(
        val session: AppSettings.SpotifySessionStamp,
        val fetchedAtMs: Long,
        val items: List<T>,
        val complete: Boolean = true,
    )

    private data class AccountScopedItem<T>(
        val session: AppSettings.SpotifySessionStamp,
        val fetchedAtMs: Long,
        val item: T,
    )

    private data class InFlightSpotifyPlaylists(
        val session: AppSettings.SpotifySessionStamp,
        val deferred: Deferred<List<SpotifyPlaylist>?>,
    )

    private data class SpotifyPlaylistFetchOutcome(
        val tracks: List<SpotifyTrack>,
        val succeeded: Boolean,
        val complete: Boolean = false,
    )

    private data class InFlightSpotifyTracks(
        val session: AppSettings.SpotifySessionStamp,
        val partial: MutableStateFlow<List<SpotifyTrack>>,
        val deferred: Deferred<SpotifyPlaylistFetchOutcome>,
    )

    private data class FolderRefreshKey(
        val parentId: String,
        val listener: ListenerStamp?,
        val spotifySession: AppSettings.SpotifySessionStamp?,
    )

    @Volatile
    private var cachedSpotifyPlaylists: AccountScopedList<SpotifyPlaylist>? = null
    @Volatile
    private var spotifyPlaylistsInFlight: InFlightSpotifyPlaylists? = null
    @Volatile
    private var cachedSpotifyDaylist: AccountScopedItem<SpotifyPlaylist>? = null
    @Volatile
    private var cachedSpotifyHome: AccountScopedItem<SpotifyHomeFeed>? = null
    @Volatile
    private var lastSpotifySession: AppSettings.SpotifySessionStamp? = null
    private val spotifyAccountSyncLock = Any()
    private val spotifyPlaylistsMutex = Mutex()
    private val spotifyDaylistMutex = Mutex()
    private val spotifyHomeMutex = Mutex()
    private val spotifyPlaylistTracksMutex = Mutex()
    private val spotifyPlaylistTracksCache = ConcurrentHashMap<String, AccountScopedList<SpotifyTrack>>()
    private val spotifyPlaylistTracksInFlight = ConcurrentHashMap<String, InFlightSpotifyTracks>()
    private class PendingSpotifyQueueAppend(
        val queueToken: Long,
        val parentId: String,
        val initialRawCount: Int,
        val inFlight: InFlightSpotifyTracks,
        val owner: ListenerStamp,
        val appliedSignal: CompletableDeferred<Unit> = CompletableDeferred(),
    ) {
        @Volatile
        var applied: Boolean = false
    }

    private data class PartialSpotifySpan(
        val startOffset: Int,
        val endOffset: Int,
        val parentId: String,
        val initialRawCount: Int,
        val inFlight: InFlightSpotifyTracks,
    )

    private data class TaggedSpotifyBatch(
        val items: List<MediaItem>,
        val spotifyAccountKey: String?,
        val scheduled: List<PendingSpotifyQueueAppend>,
    )

    private val spotifyAlbumTracksCache = ConcurrentHashMap<String, AccountScopedList<SpotifyTrack>>()
    private val spotifyArtistTracksCache = ConcurrentHashMap<String, AccountScopedList<SpotifyTrack>>()
    private val activeFolderRefreshes = ConcurrentHashMap<FolderRefreshKey, Job>()
    private val spotifyQueueAppendLock = Any()
    private val spotifyQueueTokenSeq = AtomicLong(0L)
    private val pendingSpotifyQueueAppends = LinkedHashMap<PendingSpotifyQueueAppend, Job>()

    private val SPOTIFY_CACHE_TTL_MS = 60_000L
    private val SPOTIFY_DAYLIST_ID = "37i9dQZF1EP6YuccBxUcC1"
    private val SPOTIFY_DAYLIST_TTL_MS = 180_000L
    private val SPOTIFY_HOME_TTL_MS = 180_000L

    private fun spotifySessionStamp(): AppSettings.SpotifySessionStamp =
        AppSettings.spotifySessionStamp()

    private fun currentSpotifyToken(): String? =
        spotifySessionStamp().token

    private fun syncSpotifyAccountCaches(@Suppress("UNUSED_PARAMETER") session: AppSettings.SpotifySessionStamp? = null) {
        val jobsToCancel = mutableListOf<Job>()
        AppSettings.withSpotifySessionLock { liveSession ->
            synchronized(spotifyAccountSyncLock) {
                if (lastSpotifySession != liveSession) {
                    autoSearchCache.entries.removeIf {
                        it.value.spotifySessionStamp != liveSession ||
                            (it.value.provider == SearchProvider.SPOTIFY && it.value.spotifySessionStamp != liveSession)
                    }
                    synchronized(autoTrackParentLock) {
                        autoTrackParentById.entries.removeIf { (key, scoped) ->
                            (scoped.spotifySession != null && scoped.spotifySession != liveSession) ||
                                scoped.parentId.startsWith("spotify_") ||
                                key.startsWith(SpotifyHomeSource.SPOTIFY_KEY_PREFIX) ||
                                key.startsWith(AUTO_SPOTIFY_ROW_PREFIX)
                        }
                    }
                    lastSpotifySession = liveSession
                }
                jobsToCancel += detachPendingSpotifyQueueAppendsForOtherAccount(liveSession)
                if (liveSession.token == null) {
                    cachedSpotifyPlaylists = null
                    spotifyPlaylistsInFlight?.deferred?.let { jobsToCancel += it }
                    spotifyPlaylistsInFlight = null
                    cachedSpotifyDaylist = null
                    cachedSpotifyHome = null
                    spotifyPlaylistTracksCache.clear()
                    spotifyPlaylistTracksInFlight.values.forEach { jobsToCancel += it.deferred }
                    spotifyPlaylistTracksInFlight.clear()
                    spotifyAlbumTracksCache.entries.removeIf { it.value.session != liveSession }
                    spotifyArtistTracksCache.entries.removeIf { it.value.session != liveSession }
                } else {
                    if (cachedSpotifyPlaylists?.session != liveSession) cachedSpotifyPlaylists = null
                    if (spotifyPlaylistsInFlight?.session != liveSession) {
                        spotifyPlaylistsInFlight?.deferred?.let { jobsToCancel += it }
                        spotifyPlaylistsInFlight = null
                    }
                    if (cachedSpotifyDaylist?.session != liveSession) cachedSpotifyDaylist = null
                    if (cachedSpotifyHome?.session != liveSession) cachedSpotifyHome = null
                    spotifyPlaylistTracksCache.entries.removeIf { it.value.session != liveSession }
                    spotifyPlaylistTracksInFlight.entries.removeIf { (_, inFlight) ->
                        if (inFlight.session != liveSession) {
                            jobsToCancel += inFlight.deferred
                            true
                        } else {
                            false
                        }
                    }
                    spotifyAlbumTracksCache.entries.removeIf { it.value.session != liveSession }
                    spotifyArtistTracksCache.entries.removeIf { it.value.session != liveSession }
                }
            }
        }
        jobsToCancel.forEach { it.cancel() }
    }

    private suspend fun startOrJoinSpotifyPlaylistsFetch(
        session: AppSettings.SpotifySessionStamp,
    ): InFlightSpotifyPlaylists? =
        spotifyPlaylistsMutex.withLock {
            syncSpotifyAccountCaches()
            if (session.token == null) return null
            var toStart: Deferred<List<SpotifyPlaylist>?>? = null
            val target = AppSettings.whileSpotifySession(session) {
                synchronized(spotifyAccountSyncLock) {
                    val running = spotifyPlaylistsInFlight
                    if (running != null && running.session == session && !running.deferred.isCompleted) {
                        running
                    } else {
                        val deferred = scope.async(Dispatchers.IO, start = CoroutineStart.LAZY) {
                            val result = try {
                                SpotifyGraphQL.withSession(session) {
                                    SpotifyGraphQL.withCallTimeout(30_000L) {
                                        SpotifyLibrary.playlists()
                                    }
                                }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                null
                            }
                            if (!result.isNullOrEmpty()) {
                                AppSettings.whileSpotifySession(session) {
                                    synchronized(spotifyAccountSyncLock) {
                                        cachedSpotifyPlaylists = AccountScopedList(
                                            session = session,
                                            fetchedAtMs = SystemClock.elapsedRealtime(),
                                            items = result,
                                            complete = true,
                                        )
                                    }
                                    result
                                }
                            } else {
                                null
                            }
                        }
                        val created = InFlightSpotifyPlaylists(session, deferred)
                        spotifyPlaylistsInFlight = created
                        deferred.invokeOnCompletion {
                            synchronized(spotifyAccountSyncLock) {
                                if (spotifyPlaylistsInFlight === created) {
                                    spotifyPlaylistsInFlight = null
                                }
                            }
                        }
                        toStart = deferred
                        created
                    }
                }
            }
            toStart?.start()
            target
        }

    private suspend fun fetchFreshSpotifyPlaylists(
        waitTimeoutMs: Long = 30_000L,
        expectedSession: AppSettings.SpotifySessionStamp? = null,
    ): List<SpotifyPlaylist>? {
        val session = expectedSession ?: spotifySessionStamp()
        syncSpotifyAccountCaches(session)
        if (session.token == null || spotifySessionStamp() != session) return null
        val inFlight = startOrJoinSpotifyPlaylistsFetch(session) ?: return null
        val fetched = try {
            withTimeoutOrNull(waitTimeoutMs) { inFlight.deferred.await() }
        } catch (e: CancellationException) {
            if (!currentCoroutineContext().isActive) throw e
            null
        } catch (_: Exception) {
            null
        }
        val activeSession = spotifySessionStamp()
        if (activeSession != session) {
            syncSpotifyAccountCaches(activeSession)
            return null
        }
        return fetched?.takeIf { it.isNotEmpty() }
    }

    private suspend fun cachedSpotifyPlaylists(
        waitTimeoutMs: Long = 4_000L,
        expectedSession: AppSettings.SpotifySessionStamp? = null,
    ): List<SpotifyPlaylist> {
        val session = expectedSession ?: spotifySessionStamp()
        syncSpotifyAccountCaches(session)
        if (session.token == null || spotifySessionStamp() != session) return emptyList()
        val existing = cachedSpotifyPlaylists?.takeIf { it.session == session }
        if (existing != null && existing.items.isNotEmpty() && existing.complete && isFresh(existing.fetchedAtMs, SPOTIFY_CACHE_TTL_MS)) {
            return existing.items
        }
        val fresh = fetchFreshSpotifyPlaylists(waitTimeoutMs, expectedSession = session)
        if (!fresh.isNullOrEmpty()) return fresh
        if (spotifySessionStamp() != session) return emptyList()
        return cachedSpotifyPlaylists?.takeIf { it.session == session }?.items.orEmpty()
    }

    private fun snapshotSpotifyPlaylistsRecord(
        session: AppSettings.SpotifySessionStamp = spotifySessionStamp(),
    ): AccountScopedList<SpotifyPlaylist>? {
        if (session.token == null) return null
        return cachedSpotifyPlaylists?.takeIf { it.session == session }
    }

    private fun isSpotifyFresh(entry: AccountScopedList<SpotifyPlaylist>?): Boolean =
        entry != null && entry.complete && entry.items.isNotEmpty() && isFresh(entry.fetchedAtMs, SPOTIFY_CACHE_TTL_MS)

    private enum class SpotifyPlaylistLoadStatus {
        COMPLETE,
        PARTIAL,
        IN_PROGRESS,
        FAILED,
    }

    private data class SpotifyPlaylistTracksLoad(
        val tracks: List<SpotifyTrack>,
        val status: SpotifyPlaylistLoadStatus,
        val inFlight: InFlightSpotifyTracks? = null,
        val session: AppSettings.SpotifySessionStamp? = null,
    ) {
        val complete: Boolean get() = status == SpotifyPlaylistLoadStatus.COMPLETE
        val failed: Boolean get() = status == SpotifyPlaylistLoadStatus.FAILED
    }

    private suspend fun loadSpotifyPlaylistTracksWithStatus(
        playlistId: String,
        waitTimeoutMs: Long = 4_500L,
    ): SpotifyPlaylistTracksLoad {
        val session = spotifySessionStamp()
        syncSpotifyAccountCaches(session)
        if (session.token == null) {
            return SpotifyPlaylistTracksLoad(emptyList(), SpotifyPlaylistLoadStatus.FAILED, session = null)
        }
        val cached = spotifyPlaylistTracksCache[playlistId]
        if (cached != null && cached.session == session && cached.complete && cached.items.isNotEmpty()) {
            return SpotifyPlaylistTracksLoad(cached.items, SpotifyPlaylistLoadStatus.COMPLETE, session = cached.session)
        }
        var toStart: Deferred<SpotifyPlaylistFetchOutcome>? = null
        var cachedResult: SpotifyPlaylistTracksLoad? = null
        val inFlight = spotifyPlaylistTracksMutex.withLock {
            syncSpotifyAccountCaches()
            AppSettings.whileSpotifySession(session) {
                synchronized(spotifyAccountSyncLock) {
                    val refreshedCache = spotifyPlaylistTracksCache[playlistId]
                    if (refreshedCache != null && refreshedCache.session == session && refreshedCache.complete && refreshedCache.items.isNotEmpty()) {
                        cachedResult = SpotifyPlaylistTracksLoad(refreshedCache.items, SpotifyPlaylistLoadStatus.COMPLETE, session = refreshedCache.session)
                        return@synchronized null
                    }
                    val existing = spotifyPlaylistTracksInFlight[playlistId]
                    if (existing != null && existing.session == session && !existing.deferred.isCompleted) {
                        existing
                    } else {
                        val partialRef = MutableStateFlow<List<SpotifyTrack>>(emptyList())
                        val deferred = scope.async(Dispatchers.IO, start = CoroutineStart.LAZY) {
                            val result = try {
                                SpotifyGraphQL.withSession(session) {
                                    SpotifyGraphQL.withCallTimeout(25_000L) {
                                        SpotifyLibrary.tracksWithStatus(playlistId) { pageTracks ->
                                            if (pageTracks.isNotEmpty() && spotifySessionStamp() == session) {
                                                partialRef.value = pageTracks
                                            }
                                        }
                                    }
                                }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                null
                            }
                            if (result != null) {
                                AppSettings.whileSpotifySession(session) {
                                    synchronized(spotifyAccountSyncLock) {
                                        if (result.complete && result.tracks.isNotEmpty()) {
                                            spotifyPlaylistTracksCache[playlistId] = AccountScopedList(
                                                session = session,
                                                fetchedAtMs = SystemClock.elapsedRealtime(),
                                                items = result.tracks,
                                                complete = true,
                                            )
                                        }
                                    }
                                    SpotifyPlaylistFetchOutcome(
                                        tracks = result.tracks,
                                        succeeded = true,
                                        complete = result.complete,
                                    )
                                } ?: SpotifyPlaylistFetchOutcome(tracks = emptyList(), succeeded = false, complete = false)
                            } else {
                                val partial = if (spotifySessionStamp() == session) partialRef.value else emptyList()
                                SpotifyPlaylistFetchOutcome(tracks = partial, succeeded = false, complete = false)
                            }
                        }
                        val created = InFlightSpotifyTracks(session, partialRef, deferred)
                        spotifyPlaylistTracksInFlight[playlistId] = created
                        deferred.invokeOnCompletion {
                            synchronized(spotifyAccountSyncLock) {
                                spotifyPlaylistTracksInFlight.remove(playlistId, created)
                            }
                        }
                        toStart = deferred
                        created
                    }
                }
            }
        }
        toStart?.start()
        cachedResult?.let { return it }
        if (inFlight == null) {
            return SpotifyPlaylistTracksLoad(emptyList(), SpotifyPlaylistLoadStatus.FAILED, session = session)
        }
        val outcome = try {
            withTimeoutOrNull(waitTimeoutMs) { inFlight.deferred.await() }
        } catch (e: CancellationException) {
            if (!currentCoroutineContext().isActive) throw e
            SpotifyPlaylistFetchOutcome(tracks = inFlight.partial.value, succeeded = false, complete = false)
        } catch (_: Exception) {
            SpotifyPlaylistFetchOutcome(tracks = inFlight.partial.value, succeeded = false, complete = false)
        }
        val activeSession = spotifySessionStamp()
        if (activeSession != session) {
            syncSpotifyAccountCaches(activeSession)
            return SpotifyPlaylistTracksLoad(emptyList(), SpotifyPlaylistLoadStatus.FAILED, session = session)
        }
        if (outcome != null) {
            val status = when {
                outcome.succeeded && outcome.complete -> SpotifyPlaylistLoadStatus.COMPLETE
                outcome.succeeded -> SpotifyPlaylistLoadStatus.PARTIAL
                else -> SpotifyPlaylistLoadStatus.FAILED
            }
            return SpotifyPlaylistTracksLoad(outcome.tracks, status, session = inFlight.session)
        }
        val cachedAfter = spotifyPlaylistTracksCache[playlistId]
            ?.takeIf { it.session == session && it.complete && it.items.isNotEmpty() }
        if (cachedAfter != null) {
            return SpotifyPlaylistTracksLoad(cachedAfter.items, SpotifyPlaylistLoadStatus.COMPLETE, session = cachedAfter.session)
        }
        if (inFlight.deferred.isCompleted) {
            val terminal = try {
                inFlight.deferred.await()
            } catch (e: CancellationException) {
                if (!currentCoroutineContext().isActive) throw e
                null
            } catch (_: Exception) {
                null
            }
            val sessionAfter = spotifySessionStamp()
            if (sessionAfter != session) {
                syncSpotifyAccountCaches(sessionAfter)
                return SpotifyPlaylistTracksLoad(emptyList(), SpotifyPlaylistLoadStatus.FAILED, session = session)
            }
            return if (terminal != null && terminal.succeeded) {
                val status = if (terminal.complete) {
                    SpotifyPlaylistLoadStatus.COMPLETE
                } else {
                    SpotifyPlaylistLoadStatus.PARTIAL
                }
                SpotifyPlaylistTracksLoad(terminal.tracks, status, session = inFlight.session)
            } else {
                SpotifyPlaylistTracksLoad(
                    tracks = terminal?.tracks ?: inFlight.partial.value,
                    status = SpotifyPlaylistLoadStatus.FAILED,
                    session = inFlight.session,
                )
            }
        }
        val sessionBeforePartial = spotifySessionStamp()
        if (sessionBeforePartial != session) {
            syncSpotifyAccountCaches(sessionBeforePartial)
            return SpotifyPlaylistTracksLoad(emptyList(), SpotifyPlaylistLoadStatus.FAILED, session = session)
        }
        return SpotifyPlaylistTracksLoad(
            tracks = inFlight.partial.value,
            status = SpotifyPlaylistLoadStatus.IN_PROGRESS,
            inFlight = inFlight,
            session = inFlight.session,
        )
    }

    private fun JsonObject.spObj(key: String): JsonObject? =
        this[key]?.takeIf { it !is JsonNull }?.let { runCatching { it.jsonObject }.getOrNull() }

    private fun JsonObject.spArr(key: String): JsonArray? =
        this[key]?.takeIf { it !is JsonNull }?.let { runCatching { it.jsonArray }.getOrNull() }

    private fun JsonObject.spStr(key: String): String? =
        this[key]?.takeIf { it !is JsonNull }?.jsonPrimitive?.contentOrNull

    private fun JsonObject.spInt(key: String): Int? =
        this[key]?.takeIf { it !is JsonNull }?.jsonPrimitive?.intOrNull

    private suspend fun fetchFreshSpotifyDaylist(
        expectedSession: AppSettings.SpotifySessionStamp? = null,
    ): SpotifyPlaylist? = spotifyDaylistMutex.withLock {
        val session = expectedSession ?: spotifySessionStamp()
        syncSpotifyAccountCaches(session)
        if (session.token == null || spotifySessionStamp() != session) return null
        val fetched = try {
            SpotifyGraphQL.withSession(session) {
                val variables = buildJsonObject {
                    put("uri", "spotify:playlist:$SPOTIFY_DAYLIST_ID")
                    put("offset", 0)
                    put("limit", 1)
                    put("enableWatchFeedEntrypoint", false)
                }
                val data = SpotifyGraphQL.query("fetchPlaylist", variables, callTimeoutMs = 4_000L)
                val pl = data.spObj("playlistV2") ?: return@withSession null
                val name = pl.spStr("name")?.takeIf { it.isNotBlank() } ?: getString(R.string.auto_daylist)
                val img = pl.spObj("images")?.spArr("items")?.firstOrNull()
                    ?.let { runCatching { it.jsonObject }.getOrNull() }
                    ?.spArr("sources")
                    ?.mapNotNull { source ->
                        val obj = runCatching { source.jsonObject }.getOrNull() ?: return@mapNotNull null
                        val url = obj.spStr("url") ?: return@mapNotNull null
                        url to (obj.spInt("width") ?: 0)
                    }
                    ?.maxByOrNull { it.second }
                    ?.first
                SpotifyPlaylist(
                    id = SPOTIFY_DAYLIST_ID,
                    name = name,
                    owner = getString(R.string.spotify),
                    imageUrl = img,
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        if (fetched != null) {
            return AppSettings.whileSpotifySession(session) {
                synchronized(spotifyAccountSyncLock) {
                    cachedSpotifyDaylist = AccountScopedItem(
                        session = session,
                        fetchedAtMs = SystemClock.elapsedRealtime(),
                        item = fetched,
                    )
                }
                fetched
            }
        }
        null
    }

    private suspend fun cachedSpotifyDaylist(
        expectedSession: AppSettings.SpotifySessionStamp? = null,
    ): SpotifyPlaylist? {
        val session = expectedSession ?: spotifySessionStamp()
        syncSpotifyAccountCaches(session)
        if (session.token == null || spotifySessionStamp() != session) return null
        cachedSpotifyDaylist?.takeIf { it.session == session }?.let { cached ->
            if (isFresh(cached.fetchedAtMs, SPOTIFY_DAYLIST_TTL_MS)) return cached.item
        }
        return fetchFreshSpotifyDaylist(expectedSession = session)
    }

    private fun snapshotSpotifyDaylistRecord(
        session: AppSettings.SpotifySessionStamp = spotifySessionStamp(),
    ): AccountScopedItem<SpotifyPlaylist>? {
        if (session.token == null) return null
        return cachedSpotifyDaylist?.takeIf { it.session == session }
    }

    private fun isSpotifyDaylistFresh(entry: AccountScopedItem<SpotifyPlaylist>?): Boolean =
        entry != null && isFresh(entry.fetchedAtMs, SPOTIFY_DAYLIST_TTL_MS)

    private suspend fun fetchFreshSpotifyHomeFeed(
        expectedSession: AppSettings.SpotifySessionStamp? = null,
    ): SpotifyHomeFeed? = spotifyHomeMutex.withLock {
        val session = expectedSession ?: spotifySessionStamp()
        syncSpotifyAccountCaches(session)
        if (session.token == null || spotifySessionStamp() != session) return null
        val feed = try {
            SpotifyGraphQL.withSession(session) {
                SpotifyGraphQL.withCallTimeout(4_500L) {
                    val spT = com.music.bitchord.data.canvas.SpotifyToken.spToken(
                        SpotifyGraphQL.remainingCallTimeoutMs(),
                    ).orEmpty()
                    val variables = buildJsonObject {
                        put("timeZone", TimeZone.getDefault().id)
                        put("sp_t", spT)
                        put("facet", "")
                        put("sectionItemsLimit", 10)
                        put("homeEndUserIntegration", "INTEGRATION_WEB_PLAYER")
                        put("includeEpisodeContentRatingsV2", false)
                        put("includeHomeChapterVideoCards", false)
                    }
                    SpotifyHomeFeedParser.parse(SpotifyGraphQL.query("home", variables))
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        if (feed != null && feed.sections.isNotEmpty()) {
            return AppSettings.whileSpotifySession(session) {
                synchronized(spotifyAccountSyncLock) {
                    cachedSpotifyHome = AccountScopedItem(
                        session = session,
                        fetchedAtMs = SystemClock.elapsedRealtime(),
                        item = feed,
                    )
                }
                feed
            }
        }
        null
    }

    private suspend fun cachedSpotifyHomeFeed(
        expectedSession: AppSettings.SpotifySessionStamp? = null,
    ): SpotifyHomeFeed? {
        val session = expectedSession ?: spotifySessionStamp()
        syncSpotifyAccountCaches(session)
        if (session.token == null || spotifySessionStamp() != session) return null
        cachedSpotifyHome?.takeIf { it.session == session }?.let { cached ->
            if (isFresh(cached.fetchedAtMs, SPOTIFY_HOME_TTL_MS)) return cached.item
        }
        return fetchFreshSpotifyHomeFeed(expectedSession = session)
            ?: cachedSpotifyHome?.takeIf { it.session == session && spotifySessionStamp() == session }?.item
    }

    private fun snapshotSpotifyHomeRecord(
        session: AppSettings.SpotifySessionStamp = spotifySessionStamp(),
    ): AccountScopedItem<SpotifyHomeFeed>? {
        if (session.token == null) return null
        return cachedSpotifyHome?.takeIf { it.session == session }
    }

    private fun isSpotifyHomeFresh(entry: AccountScopedItem<SpotifyHomeFeed>?): Boolean =
        entry != null && isFresh(entry.fetchedAtMs, SPOTIFY_HOME_TTL_MS)

    private suspend fun loadSpotifyAlbumTracks(
        albumId: String,
        owner: ListenerStamp = listenerStamp(),
        expectedSession: AppSettings.SpotifySessionStamp? = null,
    ): List<SpotifyTrack> {
        val session = expectedSession ?: spotifySessionStamp()
        syncSpotifyAccountCaches(session)
        if (spotifySessionStamp() != session) return emptyList()
        spotifyAlbumTracksCache[albumId]?.takeIf { it.session == session && it.complete && it.items.isNotEmpty() }?.let {
            return it.items
        }
        val combined = mutableListOf<SpotifyTrack>()
        var paginationCompleted = false
        try {
            SpotifyGraphQL.withSession(session) {
                SpotifyGraphQL.withCallTimeout(6_000L) {
                    var offset = 0
                    var pages = 0
                    var reachedEnd = false
                    while (pages < 10) {
                        val variables = buildJsonObject {
                            put("uri", "spotify:album:$albumId")
                            put("locale", "")
                            put("offset", offset)
                            put("limit", 50)
                        }
                        val data = try {
                            SpotifyGraphQL.query("getAlbum", variables)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: SpotifyGraphQL.SessionChangedException) {
                            throw e
                        } catch (_: Exception) {
                            null
                        } ?: break
                        val page = runCatching { SpotifyPages.parseAlbumPage(data) }.getOrNull() ?: break
                        val tracksV2 = data.spObj("albumUnion")?.spObj("tracksV2")
                        val rawCount = tracksV2?.spArr("items")?.size ?: page.tracks.size
                        val totalCount = tracksV2?.spInt("totalCount")
                        combined += page.tracks
                        offset += rawCount
                        pages++
                        if (totalCount != null) {
                            if (offset >= totalCount) {
                                reachedEnd = true
                                break
                            }
                            if (rawCount == 0) break
                        } else if (rawCount == 0 || rawCount < 50) {
                            reachedEnd = true
                            break
                        }
                    }
                    if (combined.isNotEmpty() && reachedEnd) {
                        paginationCompleted = true
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
        }
        if (spotifySessionStamp() != session) return emptyList()
        val deduped = combined.distinctBy { it.id }
        cacheSpotifySongs(owner, session, deduped.map(SpotifyHomeSource::songFor))
        if (deduped.isNotEmpty() && paginationCompleted) {
            AppSettings.whileSpotifySession(session) {
                synchronized(spotifyAccountSyncLock) {
                    spotifyAlbumTracksCache[albumId] = AccountScopedList(
                        session = session,
                        fetchedAtMs = SystemClock.elapsedRealtime(),
                        items = deduped,
                        complete = true,
                    )
                }
            }
        }
        return deduped
    }

    private suspend fun loadSpotifyArtistTracks(
        artistId: String,
        owner: ListenerStamp = listenerStamp(),
        expectedSession: AppSettings.SpotifySessionStamp? = null,
    ): List<SpotifyTrack> {
        val session = expectedSession ?: spotifySessionStamp()
        syncSpotifyAccountCaches(session)
        if (spotifySessionStamp() != session) return emptyList()
        spotifyArtistTracksCache[artistId]?.takeIf { it.session == session && it.items.isNotEmpty() }?.let {
            return it.items
        }
        val tracks = try {
            SpotifyGraphQL.withSession(session) {
                SpotifyGraphQL.withCallTimeout(4_500L) {
                    SpotifyPages.artist(artistId).tracks
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }
        if (spotifySessionStamp() != session) return emptyList()
        val deduped = tracks.distinctBy { it.id }
        cacheSpotifySongs(owner, session, deduped.map(SpotifyHomeSource::songFor))
        if (deduped.isNotEmpty()) {
            AppSettings.whileSpotifySession(session) {
                synchronized(spotifyAccountSyncLock) {
                    spotifyArtistTracksCache[artistId] = AccountScopedList(
                        session = session,
                        fetchedAtMs = SystemClock.elapsedRealtime(),
                        items = deduped,
                        complete = true,
                    )
                }
            }
        }
        return deduped
    }

    private suspend fun fetchSpotifyTrackById(
        trackId: String,
        owner: ListenerStamp = listenerStamp(),
        expectedSession: AppSettings.SpotifySessionStamp? = null,
    ): Song? {
        val session = expectedSession ?: spotifySessionStamp()
        if (spotifySessionStamp() != session) return null
        val rowKey = "${SpotifyHomeSource.SPOTIFY_KEY_PREFIX}$trackId"
        cachedSong(rowKey)?.let { return it }
        val deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(4_000L)
        val song = try {
            withTimeoutOrNull(4_000L) {
                val accessToken = if (session.token != null) {
                    com.music.bitchord.data.canvas.SpotifyToken.accessToken()
                } else {
                    com.music.bitchord.data.canvas.SpotifyToken.anonymousToken()
                } ?: return@withTimeoutOrNull null
                if (spotifySessionStamp() != session) return@withTimeoutOrNull null
                val clientTokenRemainingMs = TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime())
                if (clientTokenRemainingMs <= 0L) return@withTimeoutOrNull null
                val clientToken = try {
                    com.music.bitchord.data.canvas.SpotifyToken.clientToken(clientTokenRemainingMs)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
                if (spotifySessionStamp() != session) return@withTimeoutOrNull null
                val remainingMs = TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime())
                if (remainingMs <= 0L) return@withTimeoutOrNull null
                val client = Http.client.newBuilder()
                    .callTimeout(remainingMs, TimeUnit.MILLISECONDS)
                    .build()
                val req = Request.Builder()
                    .url("https://api.spotify.com/v1/tracks/$trackId")
                    .header("Authorization", "Bearer $accessToken")
                    .header("Accept", "application/json")
                    .header("app-platform", "WebPlayer")
                    .header("Origin", "https://open.spotify.com")
                    .header("Referer", "https://open.spotify.com/")
                    .header("User-Agent", com.music.bitchord.data.canvas.CANVAS_UA)
                    .apply { if (!clientToken.isNullOrBlank()) header("Client-Token", clientToken) }
                    .build()
                val payload = suspendCancellableCoroutine<String?> { cont ->
                    val call = client.newCall(req)
                    cont.invokeOnCancellation { call.cancel() }
                    call.enqueue(object : Callback {
                        override fun onFailure(call: Call, e: IOException) {
                            if (cont.isActive) {
                                cont.resumeWithException(e)
                            }
                        }

                        override fun onResponse(call: Call, response: Response) {
                            if (!cont.isActive) {
                                response.close()
                                return
                            }
                            try {
                                val text = response.use { resp ->
                                    if (!resp.isSuccessful) null else resp.body?.string().orEmpty()
                                }
                                if (cont.isActive) {
                                    cont.resume(text)
                                }
                            } catch (error: Exception) {
                                if (cont.isActive) {
                                    cont.resumeWithException(error)
                                }
                            }
                        }
                    })
                } ?: return@withTimeoutOrNull null
                val obj = runCatching { spotifyApiJson.parseToJsonElement(payload).jsonObject }.getOrNull()
                    ?: return@withTimeoutOrNull null
                val title = obj.spStr("name")?.takeIf { it.isNotBlank() } ?: return@withTimeoutOrNull null
                val artist = obj.spArr("artists").orEmpty().mapNotNull { a ->
                    a.takeIf { it !is JsonNull }?.let { runCatching { it.jsonObject }.getOrNull() }?.spStr("name")
                }.joinToString(", ")
                val albumObj = obj.spObj("album")
                val imageUrl = albumObj?.spArr("images")?.firstOrNull()
                    ?.takeIf { it !is JsonNull }
                    ?.let { runCatching { it.jsonObject }.getOrNull() }
                    ?.spStr("url")
                val track = SpotifyTrack(
                    id = obj.spStr("id") ?: trackId,
                    title = title,
                    artist = artist,
                    album = albumObj?.spStr("name"),
                    durationMs = obj.spInt("duration_ms") ?: 0,
                    imageUrl = imageUrl,
                )
                SpotifyHomeSource.songFor(track)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        if (spotifySessionStamp() != session) return null
        if (song != null) {
            cacheSpotifySongs(owner, session, listOf(song))
        }
        return song
    }

    private fun refreshFolderInBackground(
        session: MediaLibrarySession,
        parentId: String,
        params: LibraryParams?,
        expectedListener: ListenerStamp? = null,
        expectedSpotifySession: AppSettings.SpotifySessionStamp? = null,
        fetch: suspend () -> Int?,
    ) {
        val job = scope.launch(Dispatchers.IO, start = CoroutineStart.LAZY) {
            try {
                val freshCount = fetch()
                if (freshCount != null && freshCount > 0) {
                    val listenerStillValid = expectedListener == null || listenerStamp() == expectedListener
                    val spotifyStillValid = expectedSpotifySession == null || spotifySessionStamp() == expectedSpotifySession
                    if (listenerStillValid && spotifyStillValid) {
                        session.notifyChildrenChanged(parentId, freshCount, params)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // The existing snapshot remains usable when revalidation fails.
            }
        }
        val refreshKey = FolderRefreshKey(parentId, expectedListener, expectedSpotifySession)
        while (true) {
            val existing = activeFolderRefreshes.putIfAbsent(refreshKey, job)
            if (existing == null) break
            if (!existing.isCompleted) {
                job.cancel()
                return
            }
            if (activeFolderRefreshes.replace(refreshKey, existing, job)) break
        }
        job.invokeOnCompletion {
            activeFolderRefreshes.remove(refreshKey, job)
        }
        job.start()
    }

    private fun spotifyAccountKey(
        session: AppSettings.SpotifySessionStamp? = spotifySessionStamp(),
    ): String? =
        session?.token?.let { raw ->
            val digest = java.security.MessageDigest.getInstance("SHA-256")
                .digest(raw.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(Locale.ROOT, it) }
            "${session.generation}:$digest"
        }

    private fun MediaItem.withAutoQueueToken(
        token: Long,
        spotifySession: AppSettings.SpotifySessionStamp? = null,
    ): MediaItem {
        val accountKey = spotifyAccountKey(spotifySession)
        val extras = Bundle(mediaMetadata.extras ?: Bundle()).apply {
            putLong(EXTRA_AUTO_QUEUE_TOKEN, token)
            if (accountKey != null) {
                putString(EXTRA_AUTO_SPOTIFY_TOKEN, accountKey)
            }
        }
        return buildUpon()
            .setMediaMetadata(mediaMetadata.buildUpon().setExtras(extras).build())
            .build()
    }

    private fun MediaItem.withAutoSpotifyAccountKey(accountKey: String?): MediaItem {
        if (accountKey == null) return this
        val extras = Bundle(mediaMetadata.extras ?: Bundle()).apply {
            putString(EXTRA_AUTO_SPOTIFY_TOKEN, accountKey)
        }
        return buildUpon()
            .setMediaMetadata(mediaMetadata.buildUpon().setExtras(extras).build())
            .build()
    }

    private fun MediaItem.withAutoSpotifySession(
        spotifySession: AppSettings.SpotifySessionStamp?,
    ): MediaItem = withAutoSpotifyAccountKey(spotifyAccountKey(spotifySession))

    private fun MediaItem.preservingAutoSpotifyAccountKey(source: MediaItem): MediaItem =
        withAutoSpotifyAccountKey(source.mediaMetadata.extras?.getString(EXTRA_AUTO_SPOTIFY_TOKEN))

    private fun hasStaleSpotifyAccountItems(mediaItems: List<MediaItem>): Boolean {
        val liveAccountKey = spotifyAccountKey()
        return mediaItems.any { item ->
            val itemAccountKey = item.mediaMetadata.extras?.getString(EXTRA_AUTO_SPOTIFY_TOKEN)
            itemAccountKey != null && itemAccountKey != liveAccountKey
        }
    }

    private fun cancelPendingSpotifyQueueAppends() {
        val jobsToCancel = synchronized(spotifyQueueAppendLock) {
            val jobs = pendingSpotifyQueueAppends.values.toList()
            pendingSpotifyQueueAppends.clear()
            jobs
        }
        jobsToCancel.forEach { it.cancel() }
    }

    private fun cancelPendingSpotifyQueueAppend(expected: PendingSpotifyQueueAppend) {
        val jobToCancel = synchronized(spotifyQueueAppendLock) {
            pendingSpotifyQueueAppends.remove(expected)
        }
        jobToCancel?.cancel()
    }

    private fun cancelPendingSpotifyQueueAppendsIn(mediaItems: List<MediaItem>) {
        val targetTokens = HashSet<Long>()
        for (item in mediaItems) {
            val token = item.mediaMetadata.extras?.getLong(EXTRA_AUTO_QUEUE_TOKEN, 0L) ?: 0L
            if (token != 0L) targetTokens += token
        }
        if (targetTokens.isEmpty()) return
        val jobsToCancel = synchronized(spotifyQueueAppendLock) {
            val removed = mutableListOf<Job>()
            val iterator = pendingSpotifyQueueAppends.entries.iterator()
            while (iterator.hasNext()) {
                val (pending, job) = iterator.next()
                if (pending.queueToken in targetTokens) {
                    iterator.remove()
                    removed += job
                }
            }
            removed
        }
        jobsToCancel.forEach { it.cancel() }
    }

    private fun cancelPendingSpotifyQueueAppendsNotIn(acceptedTokens: Set<Long>) {
        val jobsToCancel = synchronized(spotifyQueueAppendLock) {
            val removed = mutableListOf<Job>()
            val iterator = pendingSpotifyQueueAppends.entries.iterator()
            while (iterator.hasNext()) {
                val (pending, job) = iterator.next()
                if (pending.applied && pending.queueToken !in acceptedTokens) {
                    iterator.remove()
                    removed += job
                }
            }
            removed
        }
        jobsToCancel.forEach { it.cancel() }
    }

    private fun onReplacementMediaItemsApplied(mediaItems: List<MediaItem>) {
        val acceptedTokens = HashSet<Long>()
        for (item in mediaItems) {
            val token = item.mediaMetadata.extras?.getLong(EXTRA_AUTO_QUEUE_TOKEN, 0L) ?: 0L
            if (token != 0L) acceptedTokens += token
        }
        cancelPendingSpotifyQueueAppendsNotIn(acceptedTokens)
    }

    private fun detachPendingSpotifyQueueAppendsForOtherAccount(
        activeSession: AppSettings.SpotifySessionStamp,
    ): List<Job> =
        synchronized(spotifyQueueAppendLock) {
            val removed = mutableListOf<Job>()
            val iterator = pendingSpotifyQueueAppends.entries.iterator()
            while (iterator.hasNext()) {
                val (pending, job) = iterator.next()
                if (activeSession.token == null || pending.inFlight.session != activeSession) {
                    iterator.remove()
                    removed += job
                }
            }
            removed
        }

    private fun scheduleSpotifyPlaylistQueueCompletion(pending: PendingSpotifyQueueAppend) {
        val job = scope.launch(Dispatchers.IO, start = CoroutineStart.LAZY) {
            val terminal = try {
                pending.inFlight.deferred.await()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            val terminalTracks = terminal?.tracks.orEmpty()
            if (terminalTracks.size <= pending.initialRawCount || listenerStamp() != pending.owner || spotifySessionStamp() != pending.inFlight.session) {
                return@launch
            }
            val remainingRaw = terminalTracks.subList(pending.initialRawCount, terminalTracks.size)
            val remainingSongs = remainingRaw
                .map(SpotifyHomeSource::songFor)
                .filterNot(AppSettings::isSongBlocked)
            if (remainingSongs.isEmpty()) return@launch
            cacheSpotifySongs(pending.owner, pending.inFlight.session, remainingSongs)
            remainingSongs.forEach { song ->
                rememberAutoParent(
                    spotifyPlaylistRowMediaId(pending.parentId, song.videoId),
                    pending.parentId,
                    pending.owner,
                    pending.inFlight.session,
                    trackId = song.videoId,
                )
            }
            val remainingItems = remainingSongs.map { song ->
                song.toMediaItem(parentBrowseId = pending.parentId).withAutoQueueToken(pending.queueToken, pending.inFlight.session)
            }
            val applied = withTimeoutOrNull(5_000L) {
                val alreadyApplied = withContext(Dispatchers.Main) {
                    val activePlayer = player ?: return@withContext false
                    (0 until activePlayer.mediaItemCount).any { index ->
                        activePlayer.getMediaItemAt(index).mediaMetadata.extras
                            ?.getLong(EXTRA_AUTO_QUEUE_TOKEN, 0L) == pending.queueToken
                    }
                }
                if (alreadyApplied) {
                    pending.applied = true
                } else {
                    pending.appliedSignal.await()
                }
                true
            } ?: false
            if (!applied) return@launch
            withContext(Dispatchers.Main) {
                if (listenerStamp() != pending.owner || spotifySessionStamp() != pending.inFlight.session) {
                    return@withContext
                }
                val party = ListenTogether.state.value
                if (party.inParty || party.controlsLocked) return@withContext
                val stillActive = synchronized(spotifyQueueAppendLock) {
                    pendingSpotifyQueueAppends.remove(pending) != null
                }
                if (!stillActive) return@withContext
                val unblockedItems = remainingItems.filterNot { AppSettings.isSongBlocked(it.toSong()) }
                if (unblockedItems.isEmpty()) return@withContext
                val activePlayer = player ?: return@withContext
                var lastMatchingIndex = -1
                for (index in 0 until activePlayer.mediaItemCount) {
                    val extras = activePlayer.getMediaItemAt(index).mediaMetadata.extras
                    if (extras?.getLong(EXTRA_AUTO_QUEUE_TOKEN, 0L) == pending.queueToken &&
                        extras.getString(EXTRA_AUTO_PARENT) == pending.parentId
                    ) {
                        lastMatchingIndex = index
                    }
                }
                if (lastMatchingIndex < 0) return@withContext
                val currentIdx = activePlayer.currentMediaItemIndex
                val insertIndex = if (
                    currentIdx > lastMatchingIndex &&
                    currentIdx in 0 until activePlayer.mediaItemCount &&
                    (lastMatchingIndex + 1..currentIdx).all { activePlayer.getMediaItemAt(it).fromAutoplay }
                ) {
                    currentIdx + 1
                } else {
                    lastMatchingIndex + 1
                }
                val endedIndex = activePlayer.currentMediaItemIndex
                val wasEnded = activePlayer.playbackState == Player.STATE_ENDED && activePlayer.playWhenReady
                val countBefore = activePlayer.mediaItemCount
                val safeInsertIndex = insertIndex.coerceIn(0, countBefore)
                activePlayer.addMediaItems(safeInsertIndex, unblockedItems)
                val insertedAfterEnded = endedIndex >= 0 &&
                    safeInsertIndex > endedIndex &&
                    safeInsertIndex in 0 until activePlayer.mediaItemCount &&
                    activePlayer.getMediaItemAt(safeInsertIndex).mediaMetadata.extras
                        ?.getLong(EXTRA_AUTO_QUEUE_TOKEN, 0L) == pending.queueToken
                if (wasEnded && insertedAfterEnded) {
                    activePlayer.seekTo(safeInsertIndex, 0L)
                    activePlayer.prepare()
                }
            }
        }
        val registered = AppSettings.whileSpotifySession(pending.inFlight.session) {
            synchronized(spotifyAccountSyncLock) {
                synchronized(spotifyQueueAppendLock) {
                    pendingSpotifyQueueAppends[pending] = job
                }
                true
            }
        } ?: false
        if (!registered) {
            job.cancel()
            return
        }
        job.invokeOnCompletion {
            synchronized(spotifyQueueAppendLock) {
                if (pendingSpotifyQueueAppends[pending] === job) {
                    pendingSpotifyQueueAppends.remove(pending)
                }
            }
        }
        job.start()
    }

    private val audioManager by lazy { getSystemService(AudioManager::class.java) }
    private val bluetoothTracker by lazy { BluetoothAudioTracker(this) }
    /**
     * Userspace USB output, the one path that takes AudioFlinger out of the
     * signal chain rather than asking it nicely. Created lazily and shared by
     * both players' sinks.
     */
    private val exclusiveUsb by lazy { ExclusiveUsbOutput(this) }

    /** A built-in DAC's wired output, opened exclusively; see [AAudioExclusiveSession]. */
    private val aaudioSession by lazy { AAudioExclusiveSession(this) }

    /**
     * Whether a wired output is attached, kept current by [outputDeviceCallback]
     * for the same reason as [usbOutputPresent].
     */
    @Volatile private var wiredOutputPresent = false

    /** Android 14's bit-perfect mixer at integer precision; see [MixerSession]. */
    private val mixerSession by lazy {
        MixerSession(this, AUDIO_ATTRIBUTES.platformAudioAttributes)
    }

    /**
     * Whether Android lists a USB output, kept current by [outputDeviceCallback]
     * so the per-buffer [chosenExclusiveSession] never makes a binder call.
     */
    @Volatile private var usbOutputPresent = false

    private fun refreshUsbOutputPresent() {
        usbOutputPresent = BitPerfectMixer.usbOutput(audioManager) != null
        wiredOutputPresent = aaudioSession.wiredOutput() != null
    }

    /**
     * The mixer-free output bit-perfect playback should use right now, or
     * null for the ordinary path. Read per buffer by the sinks, so it only
     * looks at cached state.
     *
     * Direct USB first, when a DAC has granted access: nothing of Android's
     * is in the path at all. Then, on Android 14+, the framework's own
     * bit-perfect mixer at the track's integer precision. The built-in DAC
     * path is chosen in settings, and plays to the wired output only.
     */
    private fun chosenExclusiveSession(): ExclusiveSession? {
        if (!AppSettings.bitPerfect.value) return null
        if (AppSettings.bitPerfectPath.value == BitPerfectPath.BUILT_IN_DAC) {
            return aaudioSession.takeIf { wiredOutputPresent }
        }
        if (exclusiveUsbWanted()) return exclusiveUsb
        if (android.os.Build.VERSION.SDK_INT >= 34 && usbOutputPresent) return mixerSession
        return null
    }
    private val usbDacMonitor by lazy { UsbDacMonitor(this, scope) }
    /** Last availability line this service put in the signal-path row. */
    private var lastUsbAvailabilityDetail: String? = null
    private var currentAudioInputFormat: Format? = null
    private val outputDeviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<AudioDeviceInfo>) {
            // Plugging something in moves the music to it. Always — a choice
            // made an hour ago about the speaker is not a standing instruction
            // to ignore the headphones now going in, and there is no row in the
            // picker for "go back to following the system", so a stuck choice
            // would be a picker that had quietly broken the obvious behaviour.
            AudioRouting.forget()
            refreshUsbOutputPresent()
            requestOutputReconfiguration()
        }
        override fun onAudioDevicesRemoved(removedDevices: Array<AudioDeviceInfo>) {
            // A chosen output that has been unplugged is no longer a choice.
            // Left set, its id matches nothing — and ids are reused, so it
            // would eventually match whatever device the framework hands that
            // number to next. See [AudioRouting].
            if (removedDevices.any { it.id == AudioRouting.selectedId.value }) {
                AudioRouting.forget()
            }
            refreshUsbOutputPresent()
            requestOutputReconfiguration()
        }
    }

    /**
     * The player the session is on. Swaps with [spare] at every crossfade — see
     * [adoptPlayer] — so anything reading it must read it *now* rather than
     * capturing it.
     */
    private var player: ExoPlayer? = null

    /**
     * The idle player. Between transitions it holds nothing; to arm one,
     * [CrossfadeController] loads it with the queue positioned on the incoming
     * track.
     */
    private var spare: ExoPlayer? = null

    private var crossfade: CrossfadeController? = null

    /**
     * What the players currently in hand were built for.
     *
     * Read at construction rather than per buffer because it decides whether
     * Media3 may open a float AudioTrack at all, which cannot be changed under
     * a running renderer. Moving the setting therefore rebuilds both players.
     */
    private var configuredFloatOutput = false
    private var outputReconfigureJob: Job? = null

    /**
     * One audio-processor set per player, because both carry per-sink state — a
     * delay line, filter memory — that two sinks cannot share.
     *
     * The `A`/`B` pair is fixed to the players that own them; [activeFilter] and
     * [spareFilter] are the *roles*, and they trade places at every handoff
     * along with the players. Everything downstream talks in roles.
     */
    private val spatialAudioProcessorA = SpatialAudioProcessor()
    private val spatialAudioProcessorB = SpatialAudioProcessor()
    private val simAtmosProcessorA = SimulatedAtmosProcessor()
    private val simAtmosProcessorB = SimulatedAtmosProcessor()
    private val equalizerProcessorA = EqualizerProcessor()
    private val equalizerProcessorB = EqualizerProcessor()
    private val jamesDspProcessorA = JamesDspProcessor()
    private val jamesDspProcessorB = JamesDspProcessor()
    private val transitionFilterA = TransitionFilterProcessor()
    private val transitionFilterB = TransitionFilterProcessor()

    /**
     * Loudness normalization, one per player like the other stages — see
     * [LoudnessProcessor] for why it stopped being a single session effect.
     * Paired to the players through [activeFilter]'s role rather than tracked
     * as roles of their own: see [activeLoudness].
     */
    private val loudnessA = LoudnessProcessor().apply { gainFor = ::loudnessGainFor }
    private val loudnessB = LoudnessProcessor().apply { gainFor = ::loudnessGainFor }
    private var loudnessRetryJob: Job? = null

    /**
     * Karaoke (Sing) processors — one per player so the vocal level is
     * preserved across handoffs. The processor is cheap (single IIR notch
     * at ~2 kHz) so the overhead is negligible when disabled.
     */
    private val singProcessorA = VocalCutProcessor()
    private val singProcessorB = VocalCutProcessor()

    /** The platform audio session currently advertised to system audio tools. */
    private var advertisedAudioEffectSessionId: Int = C.AUDIO_SESSION_ID_UNSET

    /**
     * Whether the format currently arriving at the active player's decoder
     * is Dolby Atmos (E-AC-3 JOC). Widening a JOC stream would fight the
     * object-based mix Dolby already spatializes, so the effect is forced
     * off for as long as this is true — see [applySpatialAudioEnabled].
     */
    private var activeTrackIsDolbyAtmos = false

    private var activeFilter: TransitionFilterProcessor = transitionFilterA
    private var spareFilter: TransitionFilterProcessor = transitionFilterB

    /**
     * The loudness stage on the session player. Read off [activeFilter]'s role,
     * which every handoff, version swap and rebuild already keeps right, so the
     * two can never disagree about which sink is which.
     */
    private fun activeLoudness(): LoudnessProcessor =
        if (activeFilter === transitionFilterA) loudnessA else loudnessB

    private fun spareLoudness(): LoudnessProcessor =
        if (activeFilter === transitionFilterA) loudnessB else loudnessA

    /** Automix's DSP analyzer — see [com.music.bitchord.playback.smart.TrackAnalyzer]. */
    private val trackAnalyzer = com.music.bitchord.playback.smart.TrackAnalyzer(this, AudioCache)

    /** Shared with the crossfade's tail player, so both read the same disk cache. */
    private var mediaSourceFactory: DefaultMediaSourceFactory? = null

    /** Last sampled position of the playing track, in seconds. */
    private var lastPositionSeconds = 0L

    /** When the current track was chosen, for the time-to-first-audio log. */
    private var trackSelectedAt: Long? = null

    /**
     * The last track that actually made a sound, which is how [recoverFrom]
     * tells "this never started" from "this died in the middle".
     *
     * Deliberately a mediaId rather than a flag that gets cleared on every
     * transition. A retry *is* a seek, so a transition fires for it — the same
     * trap [recoveries] fell into — and a flag cleared there would make a track
     * that failed twenty seconds in look like a track that never began, which is
     * precisely the case that must not be skipped past. Holding the id instead
     * means the queue moving to a different track invalidates it for free, and
     * nothing has to be cleared anywhere.
     *
     * The one thing it is deliberately wrong about: a track played earlier in
     * the session and returned to — by repeat-one, by the previous button —
     * still counts as audible, so a later failure to start it is only retried
     * and not skipped. That errs towards leaving the listener where they are,
     * which is the safe direction for a queue.
     */
    private var audibleMediaId: String? = null

    /**
     * How many tracks in a row have been skipped for a plain playback error,
     * reset the moment anything actually plays — see [MAX_CONSECUTIVE_SKIPS].
     */
    private var consecutiveErrorSkips = 0

    private var scrobbleManager: ScrobbleManager? = null
    private var listenBrainzSong: Song? = null

    private var listenBrainzStartMs: Long = 0L

    private var listenBrainzDurationMs: Long? = null

    /**
     * The gateway connection publishing what's playing to Discord, or null when
     * the feature is off or no account is connected. See [DiscordRPC].
     */
    private var discordRpc: DiscordRPC? = null

    /**
     * The in-flight presence push. Held so the next one can cancel it: the
     * pushes hit the network — the artwork has to be mirrored onto Discord's CDN
     * before the activity can name it — and a skipped-through queue would
     * otherwise land its presences in whatever order the requests happened to
     * finish in, leaving the profile on a track the listener passed seconds ago.
     */
    private var discordUpdateJob: Job? = null

    /**
     * Whether a presence has been published and not yet taken down.
     *
     * Tracked because [KizzyRPC.close] — which is what clears the card — opens a
     * gateway connection first if one isn't already up. Clearing unconditionally
     * would therefore dial Discord for the sole purpose of sending it nothing,
     * every time playback paused without a presence ever having been set.
     */
    private var discordPresenceUp = false

    /**
     * Releases the Discord gateway when the app leaves the screen with nothing
     * playing — the pause-before-background case, which doesn't fire a playback
     * event of its own. See [clearDiscordPresence].
     */
    private val discordIdleObserver = object : DefaultLifecycleObserver {
        override fun onStop(owner: LifecycleOwner) {
            if (player?.isPlaying != true) clearDiscordPresence(releaseSocket = true)
        }
    }

    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private val localBitrateCache = ConcurrentHashMap<String, LocalBitrateReading>()

    /**
     * The true encoded bitrate, measured: decoder-input bytes accumulated
     * against the media time they cover, per track, local files and network
     * streams alike. This is the figure the owner demanded — what Poweramp
     * shows, measured from the bytes actually flowing, not the lossless
     * source's pre-made 1411 kbps claim and not a size-over-duration
     * average. See [MeasuredBitrateMeter] for how it earns the label.
     */
    private val measuredBitrate = MeasuredBitrateMeter()

    /**
     * The stream resolver the player's own data source runs, kept so a Cast
     * receiver can be handed the URL it would have produced — see
     * [resolveForCast]. Null until [onCreate] has built it.
     */
    private var streamResolver: ResolvingDataSource.Resolver? = null

    /**
     * What plays on a Cast receiver, when the music is on one. The phone's
     * player keeps the queue and is held paused; this is what the session
     * player answers with in the meantime. See [CastPlayback].
     */
    private val castPlayback = CastPlayback(
        scope = scope,
        localPlayer = { player },
        resolve = ::resolveForCast,
        say = { message -> Toast.makeText(applicationContext, message, Toast.LENGTH_SHORT).show() },
    )

    /**
     * Binds playback to a Listen Together party, when there is one.
     *
     * Here rather than in the UI because a party has to outlive the app
     * being backgrounded and the screen going off — see [PartySync].
     */
    private var partySync: PartySync? = null

    /** Commands exposed as the secondary buttons on the media notification. */
    private val favoriteCommand = SessionCommand(ACTION_TOGGLE_FAVORITE, Bundle.EMPTY)
    private val autoplayCommand = SessionCommand(ACTION_TOGGLE_AUTOPLAY, Bundle.EMPTY)
    private val shuffleCommand = SessionCommand(ACTION_TOGGLE_SHUFFLE, Bundle.EMPTY)
    private val startStationCommand = SessionCommand(ACTION_START_STATION, Bundle.EMPTY)
    private val revertToOriginalCommand = SessionCommand(ACTION_REVERT_TO_ORIGINAL, Bundle.EMPTY)
    private val swapToVersionCommand = SessionCommand(ACTION_SWAP_TO_VERSION, Bundle.EMPTY)
    private val beginRadioQueueCommand = SessionCommand(ACTION_BEGIN_RADIO_QUEUE, Bundle.EMPTY)
    private val commitRadioQueueCommand = SessionCommand(ACTION_COMMIT_RADIO_QUEUE, Bundle.EMPTY)
    private val upgradeQualityCommand = SessionCommand(ACTION_UPGRADE_QUALITY, Bundle.EMPTY)
    private val swapVersionCommand = SessionCommand(ACTION_SWAP_VERSION, Bundle.EMPTY)
    private val reorderQueueCommand = SessionCommand(ACTION_REORDER_QUEUE, Bundle.EMPTY)
    private val queueDragCommand = SessionCommand(ACTION_QUEUE_DRAG, Bundle.EMPTY)

    private var favoriteActionJob: Job? = null
    private var stationActionJob: Job? = null
    private var autoplayLoadJob: Job? = null
    /** Rate limit for listener-requested retries; automatic upgrades do not touch it. */
    private val manualUpgradeThrottle = ManualUpgradeThrottle(MANUAL_UPGRADE_COOLDOWN_MS)
    /** Catalogue lookup that decides which rendition of the next video to warm. */
    private var preferredPrefetchJob: Job? = null
    /** Logical queue request, before a video id is replaced by its audio counterpart. */
    private var preferredPrefetchRequest: Pair<Boolean, List<String>>? = null
    private var autoplaySeed: String? = null

    /** Index in the live queue represented by entry zero of the persisted window. */
    private var persistedQueueStart = 0

    /**
     * What AutoPlay had queued when repeat-all was switched on, held so
     * switching it off again puts back the same tracks rather than a fresh
     * mix.
     *
     * Repeat-all loops the queue as it stands, so AutoPlay's endless supply of
     * new tracks comes out of it first — see [onRepeatModeChanged]. Fetching a
     * replacement mix afterwards is the obvious thing to do and the wrong one:
     * the track that was queued next has usually been analysed for the
     * transition into it by then (see
     * [com.music.bitchord.playback.smart.TrackAnalyzer]), and a different track
     * in its place means that several-second decode is spent again, on a song
     * that is now much closer than it was. Turning repeat on and back off
     * should leave the queue where it found it.
     */
    private var repeatAllStash: List<MediaItem> = emptyList()

    /**
     * The track that was playing when [repeatAllStash] was taken. The stash
     * describes what came after *that* track, so it is only put back if the
     * queue has not moved on in the meantime.
     */
    private var repeatAllStashSeed: String? = null

    /**
     * The last repeat mode seen, so [onRepeatModeChanged] can tell which
     * direction the change went in: the callback reports where the player has
     * arrived, and leaving repeat-all is the half that has to restore.
     */
    private var lastRepeatMode = Player.REPEAT_MODE_OFF

    /**
     * Every song AutoPlay has offered or played this service instance, kept
     * only so "don't repeat suggestions" has something to check against once
     * a song scrolls out of the live queue or the queue itself is replaced.
     * Never persisted — a fresh process means a fresh session.
     */
    private val sessionSongHistory = mutableListOf<Song>()

    private var serviceLyricsJob: Job? = null
    private val serviceLyrics = TrackLyrics()
    private var lastPublishedSubtitle: String? = null
    private var lyricsTickerJob: Job? = null

    /**
     * Everything the service books against the player it is currently on.
     *
     * A field rather than an anonymous object registered once, because the
     * session moves between two players at every crossfade — see [adoptPlayer]
     * — and this has to move with it. It is attached to exactly one player at a
     * time: the one [player] names.
     */
    private val playbackListener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            val activePlayer = this@PlaybackService.player ?: return
            if (player === activePlayer) updateAudioEffectSession(activePlayer)
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            // The player this fired on, which is by definition the one the
            // session is currently pointed at.
            val exoPlayer = player ?: return
            // The only number that describes what a listener actually
            // waits through. Every other timing in this app measures one
            // leg of getting a track started — a resolve, a client walk, an
            // extraction — and a leg being fast has repeatedly turned out
            // to say nothing about whether sound arrived quickly, because
            // the legs that were measured were the ones running in the
            // background for tracks nobody was waiting on.
            if (isPlaying) {
                trackSelectedAt?.let {
                    TrackLog.d(
                        "BitChord",
                        "TIMING first audio: ${SystemClock.elapsedRealtime() - it}ms since track selected",
                        about = exoPlayer.currentMediaItem?.mediaId,
                    )
                    trackSelectedAt = null
                }
                // Sound is out of the speaker, so whatever happens to this track
                // from here is a failure mid-song. Also the one thing that can
                // say the queue is not simply unplayable end to end.
                audibleMediaId = exoPlayer.currentMediaItem?.mediaId
                consecutiveErrorSkips = 0
            }
            if (isPlaying) registerCurrentPlay()
            // Nothing to read ahead for while paused, and a pause is often
            // the last thing that happens before the process goes idle.
            if (isPlaying) prefetchAround(exoPlayer) else cancelPrefetch()
            if (isPlaying) lookForBetterCopy(exoPlayer)
            savePlaybackState(exoPlayer)
            // Everything the sampler records is about audible time, so its job
            // exists exactly while audio does instead of waking every five
            // seconds to rediscover a paused player.
            // While a Cast receiver is the speaker, the phone's player pauses
            // under it on purpose; the sampler then runs on the receiver's clock.
            if (isPlaying) reportProgress() else if (!castPlayback.isPlaying) stopProgressReporting()
            // Not strictly needed for the glyph — onPlayWhenReadyChanged has
            // already flipped that — but this is where hasNext/hasPrevious and
            // the artwork are known to be settled.
            publishWidgetState()

            val song = exoPlayer.currentMediaItem?.toSong()
            val durationMs = exoPlayer.duration.takeIf { it > 0 }
            scrobbleManager?.onPlayerStateChanged(isPlaying, song, durationMs)

            // The listening record has to be told a pause happened, not merely
            // stop being told about play: its sampler measures the gap between
            // ticks, and an unclosed one across a pause is an afternoon on the
            // lock screen arriving as an afternoon of listening.
            if (!isPlaying) ListeningRecorder.onStopped()

            // ListenBrainz: "now playing" on play/resume too, not just on
            // transition — a track started from idle or resumed from pause
            // otherwise stays silent on the site.
            if (isPlaying && song != null) {
                if (listenBrainzSong?.videoId != song.videoId || listenBrainzStartMs == 0L) {
                    listenBrainzSong = song
                    listenBrainzStartMs = System.currentTimeMillis()
                    listenBrainzDurationMs = durationMs
                } else if (listenBrainzDurationMs == null) {
                    listenBrainzDurationMs = durationMs
                }
                submitListenBrainzPlayingNow(song, exoPlayer.currentPosition, durationMs)
            }

            // Discord: a pause has to clear the presence, not just stop
            // refreshing it. Discord's countdown runs on its own clock from the
            // timestamps it was given, so a presence left up while paused goes
            // on advancing through a song that has stopped — and finishes it.
            if (isPlaying) {
                pushDiscordPresence(exoPlayer)
                startLyricsTicker()
            } else {
                // Released only once the app is also off screen: a pause with
                // the app still open keeps the socket for an immediate resume,
                // while a pause in the background would otherwise leave it
                // heartbeating a presence-less session until the process dies.
                clearDiscordPresence(releaseSocket = !AndroidPresence.isForeground)
                stopLyricsTicker()
            }
        }

        /**
         * The one callback the home-screen widget can be driven from.
         *
         * `onIsPlayingChanged` is too late by seconds: this app resolves a
         * stream before it can buffer one, and for a YouTube track that means a
         * NewPipe extraction, all of which happens with `isPlaying` still false.
         * A widget keyed on that answers a tap on play by leaving the play glyph
         * exactly where it was — the control reads as broken, and the obvious
         * response is to tap it again. `playWhenReady` flips on the command, not
         * on the audio, which is what the media notification shows too.
         */
        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            // The crossfade controller may use an end-of-item hold to hand off late.
            if (!playWhenReady && reason != Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM) {
                crossfade?.cancelAutoMixVisual()
            }
            // usbdevfs has no AudioTrack to pause; the writer's own gate has
            // to follow the listener's transport state. playWhenReady stays
            // true while buffering, so this does not lock out seek pre-fill.
            if (AppSettings.bitPerfect.value) {
                exclusiveUsb.setPaused(!playWhenReady)
                mixerSession.setPaused(!playWhenReady)
                aaudioSession.setPaused(!playWhenReady)
            }
            // Something started the phone's own player while a receiver is the
            // speaker — an internal path, since the session player's door
            // already sends a listener's play to the receiver. The phone goes
            // quiet again and the receiver is asked instead.
            if (playWhenReady) player?.let(castPlayback::onLocalStartedPlaying)
            publishWidgetState(playing = playWhenReady)
            // The only place the *reason* can be read. A party has to tell a
            // pause the listener asked for from one another app imposed, and
            // [Player] does not keep the answer around to be asked later.
            partySync?.onPlayWhenReadyChanged(playWhenReady, reason)
        }

        /**
         * A seek is the one change to a playing track that no other callback
         * reports, and the only one Discord cannot work out for itself: its bar
         * is drawn from two absolute instants, so moving the playhead without
         * sending new ones leaves the profile counting down from where the
         * listener no longer is.
         */
        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int,
        ) {
            val exoPlayer = player ?: return
            if (reason == Player.DISCONTINUITY_REASON_SEEK) {
                if (exoPlayer.isPlaying) pushDiscordPresence(exoPlayer)
                updateLyricSubtitle()
            }
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            // Everything below is the app's own work, and it all runs inside
            // Media3's event dispatch — see [guardPlaybackStep] for why a
            // throw in here used to cost the listener the whole app at the
            // one moment they can least afford it: the end of a track.
            guardPlaybackStep("track transition", mediaItem?.mediaId) {
            // The player this fired on, which is by definition the one the
            // session is currently pointed at.
            val exoPlayer = player ?: return
            // A quality swap replaces the playing item, which Media3
            // reports here as a playlist change — indistinguishable, from
            // this callback's point of view, from the queue moving on. It
            // is not the queue moving on: it is the same song, at the same
            // position, from a better source. Letting the bookkeeping below
            // run for it scrobbled the track twice, wrote a second history
            // entry, resubmitted it to ListenBrainz and closed out its
            // play count mid-play — all of which happened, and all of which
            // are invisible until someone reads their listening history.
            if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED &&
                mediaItem?.mediaId != null &&
                mediaItem.mediaId == swappingMediaId
            ) {
                swappingMediaId = null
                return
            }

            // A queue built before the listener marked an act as AI (or hid it)
            // would otherwise still walk straight into that track on the next
            // automatic advance. Filtering at build time cannot cover a queue
            // that is already in the player, so enforce the same rule here,
            // before anything books the track as played. The seek is posted:
            // moving the player from inside its own transition callback is
            // re-entrant, and one skip would arrive as two.
            if (!castPlayback.active && mediaItem != null &&
                AppSettings.isSongBlocked(mediaItem.toSong())
            ) {
                skipBlockedMediaItem(exoPlayer)
                return
            }

            // A receiver, if it is the speaker, is put on whatever became
            // current — or it is the one that moved, and this is the phone
            // catching up, which [CastPlayback] tells apart by track.
            castPlayback.onLocalTransition(mediaItem, reason)

            // No crossfade case to allow for here any more. A blended advance
            // never reaches this callback — the incoming track starts as the
            // *first* item of the other player — so it is booked by
            // [adoptPlayer] instead, and what is left arriving here is only ever
            // ExoPlayer moving the queue on by itself, a repeat, or a skip.
            onTrackBecameCurrent(
                mediaItem,
                previousEnded = reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO ||
                    reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT,
                reason = reason,
            )
            // Prune consumed USER_QUEUE entries when playback enters CONTEXT,
            // keeping the timeline clean and ensuring REPEAT_MODE_ALL loops only CONTEXT items.
            QueueCoordinator.consumePlayedUserQueue(exoPlayer)

            // The queue moving on by itself. Nobody pressed anything, but it
            // is still this device deciding what the party plays next, and no
            // other path reports it: an automatic advance never passes through
            // the session wrapper. A skip does pass through it, and is reported
            // there; publishing is debounced, so being told twice costs nothing.
            if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) {
                partySync?.onLocalIntent()
            }
            autoplayLoadJob?.cancel()
            autoplayLoadJob = null
            autoplaySeed = null
            loadAutoplayForCurrentTrack()
            loadLyricsForCurrentTrack()
            if (exoPlayer.isPlaying) startLyricsTicker()
            refreshCustomLayouts()
            }
        }

        /**
         * A failed stream is not a failed track: nothing else in this
         * service ever calls [Player.prepare] again, so before this
         * existed a single read error left the player in `STATE_IDLE` for
         * good. The notification kept the song on it, the play button kept
         * being pressed, and nothing happened — which is exactly what a
         * broken app looks like from the outside.
         */
        override fun onPlayerError(error: PlaybackException) {
            crossfade?.cancelAutoMixVisual()
            // The player this fired on, which is by definition the one the
            // session is currently pointed at.
            val exoPlayer = player ?: return
            recoverFrom(error, exoPlayer)
        }

        // Nothing follows the last track, so there is no transition to
        // pause on — the queue simply runs out and the timer is spent.
        override fun onPlaybackStateChanged(state: Int) {
            if (state == Player.STATE_IDLE) crossfade?.cancelAutoMixVisual()
            // The player this fired on, which is by definition the one the
            // session is currently pointed at.
            val exoPlayer = player ?: return
            if (state == Player.STATE_ENDED) {
                SleepTimer.cancel()
                // The queue ran dry, so no transition will ever close the last
                // track out. Without this its history entry keeps whatever
                // watchtime the 30-second sampler happened to have reported and
                // is never marked finished — so the one play most likely to be
                // a full, deliberate listen is the one recorded as abandoned.
                PlaybackTracker.onPlaybackFinished(lastPositionSeconds)
                lastPositionSeconds = 0
                // The last track finished with nothing after it, so no
                // transition will ever close it out. Scrobble it now.
                val lastSong = listenBrainzSong
                if (lastSong != null && listenBrainzStartMs > 0L) {
                    val lastStart = listenBrainzStartMs
                    val lastDuration = listenBrainzDurationMs
                        ?: exoPlayer.duration.takeIf { it > 0 }
                    submitListenBrainzFinished(lastSong, lastStart, lastDuration)
                }
                listenBrainzSong = null
                listenBrainzStartMs = 0L
                listenBrainzDurationMs = null
                // A missed/empty AutoPlay response can let the last queued
                // track finish before anything is appended. There will be no
                // item transition to run the ordinary refill path, so give the
                // still-enabled empty queue another chance here.
                refreshAutoplayIfQueueEmpty()
            }
        }

        override fun onRepeatModeChanged(repeatMode: Int) {
            val previous = lastRepeatMode
            lastRepeatMode = repeatMode
            castPlayback.onLocalRepeatChanged(repeatMode)
            // Repeat-one makes the "next" track this one again.
            player?.let { activeLoudness().nextMediaId = nextMediaIdOf(it) }
            // Repeat-all loops the queue as it stands; AutoPlay's tracks are the
            // opposite of that — an endless supply of new ones — so they come
            // back out first, and native REPEAT_MODE_ALL then wraps a plain
            // queue exactly as it should. [loadAutoplayForCurrentTrack] leaves
            // it alone for as long as repeat-all stays on.
            //
            // Done here rather than in the UI that used to do it because this is
            // the only place that sees the *previous* mode, and taking the
            // tracks back is only half the job: they have to go in again when
            // the loop ends, or a listener who cycles repeat on and straight
            // back off is left with a queue that simply stops after the playing
            // track.
            when {
                repeatMode == Player.REPEAT_MODE_ALL -> stashAutoplayTracks()
                previous == Player.REPEAT_MODE_ALL -> restoreAutoplayTracks()
            }
            // Turning repeat-all back off can leave the current item at the end
            // of the queue, which is the same trigger as a normal transition.
            loadAutoplayForCurrentTrack()
        }

        /**
         * AutoPlay appends to the queue after the transition that ran it
         * dry, so the track to read ahead for often only exists once the
         * timeline has changed.
         */
        override fun onTimelineChanged(timeline: Timeline, reason: Int) {
            // The player this fired on, which is by definition the one the
            // session is currently pointed at.
            val exoPlayer = player ?: return
            // Emptied while paused fires no isPlaying change: clear the widgets here.
            if (timeline.isEmpty) publishWidgetState()
            if (exoPlayer.isPlaying) prefetchAround(exoPlayer)
            // A queue edit can change what follows gaplessly, and the loudness
            // stage switches to that track on its own at the boundary.
            activeLoudness().nextMediaId = nextMediaIdOf(exoPlayer)
            if (reason == Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED) {
                val activePending = synchronized(spotifyQueueAppendLock) {
                    pendingSpotifyQueueAppends.keys.toList()
                }
                if (activePending.isNotEmpty()) {
                    val presentTokens = HashSet<Long>()
                    for (index in 0 until exoPlayer.mediaItemCount) {
                        val token = exoPlayer.getMediaItemAt(index).mediaMetadata.extras
                            ?.getLong(EXTRA_AUTO_QUEUE_TOKEN, 0L) ?: 0L
                        if (token != 0L) presentTokens += token
                    }
                    activePending.forEach { pending ->
                        if (pending.queueToken in presentTokens) {
                            pending.applied = true
                            pending.appliedSignal.complete(Unit)
                        } else if (pending.applied) {
                            cancelPendingSpotifyQueueAppend(expected = pending)
                        }
                    }
                }
                crossfade?.onQueueChanged(exoPlayer)
                castPlayback.onLocalQueueChanged()
                saveQueueSnapshot(exoPlayer)
                refreshCustomLayouts()
                // Queue edits can remove AutoPlay's whole tail while leaving
                // its old seed memoized. Detect that state at its source and
                // make the current track eligible for a fresh load.
                refreshAutoplayIfQueueEmpty()
            }
        }
    }

    /** Registered alongside [playbackListener], and moved with it. */
    private val formatListener = object : AnalyticsListener {
        override fun onAudioInputFormatChanged(
            eventTime: AnalyticsListener.EventTime,
            format: Format,
            decoderReuseEvaluation: DecoderReuseEvaluation?,
        ) {
            // Taken off the event's own window rather than off the player,
            // so it names the track this format arrived for even if the
            // queue has moved on again since. See [audioFormatFor].
            audioFormatFor = eventTime.mediaId()
            // Ground truth for a real-device listening test: this is the
            // renderer's own Format, straight off the decoder with none of
            // the app's caching/upgrade logic in between, so it's the one
            // line that can prove a "hi-res" session never quietly slid
            // onto a lower-rate stream mid-track. `adb logcat -s DECODE:I`.
            val measured = format.measure()
            val khz = measured.sampleRateHz
                ?.let { "%.1fkHz".format(Locale.ROOT, it / 1000.0) } ?: "?kHz"
            val kbps = format.bitrate.takeIf { it > 0 }
                ?.let { "${it / 1000}kbps" } ?: "bitrate n/a"
            val depth = measured.bitDepth?.let { "${it}-bit" } ?: "?-bit"
            val channels = measured.channels?.let { "${it}ch" } ?: "?ch"
            TrackLog.i(
                "DECODE",
                "$audioFormatFor <- ${format.sampleMimeType} $khz $kbps $depth $channels",
                about = audioFormatFor,
            )
            activeTrackIsDolbyAtmos = NerdStats.isDolbyAtmosMime(format.sampleMimeType)
            if (activeTrackIsDolbyAtmos) {
                // The one line that proves the immersive path end to end: the
                // decoder is being handed a Dolby bitstream, and the badge is
                // about to say so. `adb logcat -s ATMOS:I` is enough to check
                // it — the platform-vs-software line is in this tag as well.
                TrackLog.i(
                    "ATMOS",
                    "$audioFormatFor <- ${format.sampleMimeType} $khz $channels; badge=Dolby Atmos",
                    about = audioFormatFor,
                )
            }
            applySpatialAudioEnabled()
            applySimulatedAtmosEnabled()
            publishNerdStats()
            currentAudioInputFormat = format
            applyOutputRoute()
        }

        /**
         * The seam, measured rather than described. This fires when the
         * audio track starts putting samples out again after the sink was
         * flushed, which for a quality swap is the exact instant the music
         * comes back — and the gap between it and the swap is the only
         * number that says whether any of the work above paid off. Every
         * other timing here brackets a fetch, and a fetch being fast has
         * repeatedly said nothing about whether the listener heard a hole.
         */
        override fun onAudioPositionAdvancing(
            eventTime: AnalyticsListener.EventTime,
            playoutStartSystemTimeMs: Long,
        ) {
            val cutAt = swapCutAt ?: return
            swapCutAt = null
            TrackLog.d(
                "BitChord",
                "swap seam: ${SystemClock.elapsedRealtime() - cutAt}ms of silence",
                about = eventTime.mediaId(),
            )
        }

        /**
         * The three legs the seam breaks into, logged separately because
         * they have entirely different fixes: getting the new source
         * loaded and past the load control's gate, standing a decoder up,
         * and opening an audio track. Only the first is ours to shorten.
         */
        override fun onPlaybackStateChanged(eventTime: AnalyticsListener.EventTime, state: Int) {
            val cutAt = swapCutAt ?: return
            if (state == Player.STATE_READY) {
                TrackLog.d(
                    "BitChord",
                    "swap leg: ready ${SystemClock.elapsedRealtime() - cutAt}ms after the cut",
                    about = eventTime.mediaId(),
                )
            }
        }

        override fun onAudioDecoderInitialized(
            eventTime: AnalyticsListener.EventTime,
            decoderName: String,
            initializedTimestampMs: Long,
            initializationDurationMs: Long,
        ) {
            AudioOutputStatus.publishDecoder(decoderName)
            TrackLog.i(
                "AUDIO_OUT",
                "decoder=$decoderName initialized in ${initializationDurationMs}ms",
                about = eventTime.mediaId(),
            )
            val cutAt = swapCutAt ?: return
            TrackLog.d(
                "BitChord",
                "swap leg: $decoderName stood up in ${initializationDurationMs}ms, " +
                    "${SystemClock.elapsedRealtime() - cutAt}ms after the cut",
                about = eventTime.mediaId(),
            )
        }

        override fun onAudioTrackInitialized(
            eventTime: AnalyticsListener.EventTime,
            audioTrackConfig: AudioSink.AudioTrackConfig,
        ) {
            AudioOutputStatus.publishAudioTrack(
                encoding = audioTrackConfig.encoding,
                sampleRateHz = audioTrackConfig.sampleRate,
                bufferSize = audioTrackConfig.bufferSize,
            )
            TrackLog.i(
                "AUDIO_OUT",
                "AudioTrack ${audioTrackConfig.sampleRate}Hz encoding=${audioTrackConfig.encoding}",
                about = eventTime.mediaId(),
            )
        }

        /**
         * The true-bitrate feed: every completed media load adds its bytes
         * — and the stretch of the track's timeline those bytes decode to —
         * to [measuredBitrate], attributed to the track whose window the
         * load belongs to. Manifest, DRM and initialization loads are not
         * the audio and are left out.
         */
        override fun onLoadCompleted(
            eventTime: AnalyticsListener.EventTime,
            loadEventInfo: LoadEventInfo,
            mediaLoadData: MediaLoadData,
        ) {
            if (mediaLoadData.dataType != C.DATA_TYPE_MEDIA &&
                mediaLoadData.dataType != C.DATA_TYPE_MEDIA_PROGRESSIVE_LIVE
            ) {
                return
            }
            measuredBitrate.onBytesLoaded(
                mediaId = eventTime.mediaId(),
                bytes = loadEventInfo.bytesLoaded,
                mediaStartMs = mediaLoadData.mediaStartTimeMs,
                mediaEndMs = mediaLoadData.mediaEndTimeMs,
            )
        }

        /**
         * A seek lands here, and so does every other position jump: the
         * meter must not count the jumped-over stretch as played time.
         */
        override fun onPositionDiscontinuity(
            eventTime: AnalyticsListener.EventTime,
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int,
        ) {
            measuredBitrate.onDiscontinuity(eventTime.mediaId())
        }

    }

    /**
     * Which track an analytics event is about, taken off the event's own window.
     *
     * The player has moved on by the time some of these arrive — a format
     * change for the outgoing track lands after the transition — so its
     * `currentMediaItem` names the wrong one. The event carries the timeline it
     * was raised against, which does not.
     */
    private fun AnalyticsListener.EventTime.mediaId(): String? = timeline
        .takeIf { windowIndex < it.windowCount }
        ?.getWindow(windowIndex, Timeline.Window())
        ?.mediaItem
        ?.mediaId

    override fun onCreate() {
        super.onCreate()

        // The order of these steps is load-bearing: each one assumes the ones
        // above it have run. Keep it when moving anything.
        startFresh()
        installNotificationProvider()
        observeCustomLayoutInputs()
        startOutputTracking()
        installMediaSources()
        val (exoPlayer, sparePlayer) = createPlayers()

        AppSettings.audioSessionId.value = exoPlayer.audioSessionId
        applySettings(exoPlayer)
        applySettings(sparePlayer)
        observeSettings()
        observeScrobbling()
        observeDiscord()
        watchSleepTimer()
        restoreQueue(exoPlayer)
        attachPlaybackListener(exoPlayer)
        // After the player exists and before the session is built: the
        // session's wrapper reports the user's actions to it.
        partySync = PartySync(scope) { player }.also { it.start() }
        startPartyAutoplay()

        // Only the analytics listener reports the format the audio renderer was
        // configured with. Treated as a trigger rather than a source: the
        // publisher reads the format off the player, so it can't go stale
        // against the track the bitrate is looked up for.
        exoPlayer.addAnalyticsListener(formatListener)

        startMediaSession(exoPlayer)
        attachCast()

        // restoreQueue has published the widget and startMediaSession the
        // custom layout, both from these inputs; see [observeCustomLayoutInputs].
        controlsInputsAtStartup = currentControlsInputs()
    }

    /** What the notification's custom buttons and the widget are drawn from. */
    private data class ControlsInputs(
        val shuffle: Boolean,
        val mediaId: String?,
        val like: LikeStatus?,
    )

    private fun currentControlsInputs(): ControlsInputs {
        val mediaId = player?.currentMediaItem?.mediaId
        return ControlsInputs(QueueShuffle.enabled.value, mediaId, LikeState.overrides.value[mediaId])
    }

    /** The inputs [onCreate] published from. Read only by each collector's first value. */
    private var controlsInputsAtStartup: ControlsInputs? = null

    /**
     * Resets what a previous service in this process left behind and starts the
     * process-wide hooks the service depends on. First thing in [onCreate].
     */
    private fun startFresh() {
        // The Discord gateway has no playback event to key its teardown on when
        // the listener pauses and then leaves; ProcessLifecycleOwner does.
        ProcessLifecycleOwner.get().lifecycle.addObserver(discordIdleObserver)

        // Not a Keystore open, although AuthStore is the encrypted store: the
        // service shares the application's process, BitChordApplication has
        // opened this store before any service can start, and EncryptedPrefs
        // keeps one store per file per process. This is a read from that one.
        if (com.music.bitchord.data.innertube.Innertube.cookie == null) {
            com.music.bitchord.data.innertube.Innertube.cookie = com.music.bitchord.auth.AuthStore(this).cookie
        }

        // First, because everything below assumes it is standing up fresh and
        // one of the two ways this service starts does not give it that.
        //
        // A cold start runs in a new process, where the session-scoped state
        // these two hold is empty anyway. A *warm* one doesn't: closing the app
        // destroys the service while Android keeps the process to reuse, so
        // without this a second service inherits the first one's idea of what
        // was playing and what has already been asked about. That cost the
        // reported bug all three of its symptoms — a badge reading "Lossless"
        // over a player holding no bytes, and a track that had been upgraded to
        // FLAC playing its cached Opus with no second look, permanently, because
        // its id was still recorded as answered. Both are documented where the
        // state lives.
        NerdStats.forgetLastSession()
        localBitrateCache.clear()
        measuredBitrate.forget()
        QualityUpgrade.forgetLastSession()

        // A playlist downloaded whole stays whole: the songs added to it since
        // are downloaded too. Throttled inside, and never offline — see
        // [com.music.bitchord.download.DownloadedPlaylistSync]. Started here
        // as well as at startup because the service is what runs when the
        // app is being *used*, and a listener who left the app open all day
        // is the one whose playlist would otherwise go stale.
        com.music.bitchord.download.DownloadedPlaylistSync.schedule(this)
    }

    /** Sets the provider that builds the playback notification. */
    private fun installNotificationProvider() {
        setMediaNotificationProvider(
            DefaultMediaNotificationProvider.Builder(this)
                .setChannelId(CHANNEL_ID)
                .setChannelName(R.string.playback_channel_name)
                .build()
                .apply { setSmallIcon(R.drawable.ic_notification_logo) },
        )
    }

    /**
     * Keeps the notification's custom buttons and the widget in step with
     * Shuffle and the current track's like.
     */
    private fun observeCustomLayoutInputs() {
        // Both the player screen and notification route their Shuffle command
        // here. Observe its state so either surface's icon follows the queue
        // edit once that single service-side transaction has completed.
        //
        // A StateFlow hands each collector its current value first, and that
        // first value arrives just after onCreate, which has already published
        // the widget and the layout from the same inputs. Republishing it was
        // a second and third setCustomLayout to every controller and widget
        // write per service start. So each collector's first value is skipped
        // when the inputs are still the ones onCreate published from, and
        // only then: a change in the gap, even one this collector didn't see,
        // still publishes. Every later value publishes as before.
        //
        // Two things this leans on. [scope] is Dispatchers.Main, not
        // Main.immediate, so neither collector runs before onCreate has
        // recorded its inputs (if it did, it would compare against null and
        // publish, which is safe). And every writer of these inputs runs on the
        // main thread, so none can land between onCreate's publishes and the
        // moment it records them.
        scope.launch {
            val startupRepeat = StartupRepeat { controlsInputsAtStartup }
            QueueShuffle.enabled
                .collectLatest { enabled ->
                    // Controllers never hear the app's shuffle from ExoPlayer,
                    // whose own flag stays off; told before the startup skip,
                    // which is about the layouts only.
                    (mediaSession?.player as? SessionPlayer)?.onShuffleChanged(enabled)
                    if (startupRepeat.skip(currentControlsInputs())) return@collectLatest
                    refreshCustomLayouts()
                    publishWidgetState()
                }
        }
        scope.launch {
            val startupRepeat = StartupRepeat { controlsInputsAtStartup }
            LikeState.overrides
                .map { it[player?.currentMediaItem?.mediaId] }
                .distinctUntilChanged()
                .collectLatest {
                    if (startupRepeat.skip(currentControlsInputs())) return@collectLatest
                    refreshCustomLayouts()
                    publishWidgetState()
                }
        }
    }

    /** Starts [bluetoothTracker] and re-applies the output route whenever it reports. */
    private fun startOutputTracking() {
        bluetoothTracker.start()
        scope.launch {
            bluetoothTracker.telemetry.collect {
                applyOutputRoute()
            }
        }
    }

    /**
     * Builds the data-source chain every player and read-ahead loads through:
     * [PlaybackStreamResolver] at the bottom, then chunking, SMB routing and
     * [AudioCache] on top. Sets [streamResolver] and [mediaSourceFactory], both
     * of which [buildPlayer] and Cast read.
     */
    private fun installMediaSources() {
        val streamResolver = PlaybackStreamResolver(::resolveWithModulePriority)
        this.streamResolver = streamResolver

        // No user agent on the factory: the right one depends on which client
        // minted the URL, so it is set per request below. Setting it here as
        // well would not override that — OkHttpDataSource *appends* the
        // factory's agent after the request's, and the fetch would go out
        // carrying two contradictory User-Agent headers.
        val resolvingFactory = postResolutionDataSourceFactory(
            context = this,
            // Innermost for HTTP, so it chunks the real googlevideo URL the
            // resolver above has already substituted in. DefaultDataSource
            // sits between the two: scheme dispatch has to happen *after* a
            // source's file:// answer exists, not while the item still says
            // bitchord://, or OkHttp rejects a local HLS playlist as malformed.
            network = ChunkedDataSource.Factory(
                OkHttpDataSource.Factory(Http.client),
                STREAM_CHUNK_BYTES,
            ),
        ) { dataSpec ->
            // Wrapped rather than folded into the resolver above so the record
            // is made in one place for every branch of it, and made from what
            // the resolver *returned* rather than from what each branch meant
            // to return. Nothing above this line knows what is really on the
            // end of a `bitchord://` URI and nothing below it knows which
            // track's bytes it is fetching; this is the seam where both are in
            // hand. See [StreamContainer].
            streamResolver.resolveDataSpec(dataSpec).also { resolved ->
                mediaIdIn(dataSpec.uri)?.let { StreamContainer.served(it, resolved.uri.toString()) }
                // The same seam tells the cache whose file it is writing, which
                // decides whether the entry outlives the track — see
                // [AudioCache.Origin].
                AudioCache.recordServed(dataSpec, resolved.uri.toString())
            }
        }
        // Read-ahead resolves streams through the same chain the player does.
        // smb:// tracks read straight off the share below the cache (so they
        // cache and seek like HTTP); everything else flows as before, and the
        // YouTube resolver never sees a scheme it cannot answer.
        val defaultDataSourceFactory = SmbDataSource.RoutingFactory(
            DefaultDataSource.Factory(this, resolvingFactory),
        )
        AudioCache.setUpstream(defaultDataSourceFactory)
        // DsdExtractorsFactory: the stock extractors plus DSF/DFF, which Media3
        // cannot open at all. A DSD file leaves the extractor as float PCM.
        mediaSourceFactory = DefaultMediaSourceFactory(
            AudioCache.playbackFactory(defaultDataSourceFactory),
            // Common Encryption inside fragmented MP4, decrypted as it is
            // read with the key an extension handed over (see CencKeys).
            DsdExtractorsFactory(com.music.bitchord.playback.cenc.CencExtractorsFactory(DefaultExtractorsFactory())),
        )
            .setLoadErrorHandlingPolicy(PermanentAwareLoadErrorPolicy())
    }

    /**
     * Builds the active and spare players on [mediaSourceFactory], stores them in
     * [player] and [spare], shares the audio session between them and applies
     * the output route. Returns (active, spare).
     */
    private fun createPlayers(): Pair<ExoPlayer, ExoPlayer> {
        configuredFloatOutput = shouldEnableFloatOutput()
        val exoPlayer = buildPlayer(
            singProcessorA,
            spatialAudioProcessorA,
            simAtmosProcessorA,
            equalizerProcessorA,
            jamesDspProcessorA,
            transitionFilterA,
            loudnessA,
            ownsSession = true,
        )
        val sparePlayer = buildPlayer(
            singProcessorB,
            spatialAudioProcessorB,
            simAtmosProcessorB,
            equalizerProcessorB,
            jamesDspProcessorB,
            transitionFilterB,
            loudnessB,
            ownsSession = false,
        )
        player = exoPlayer
        spare = sparePlayer
        // Both sinks feed the same session id, so the system equalizer and any
        // other effect attached to the app applies to whichever player happens
        // to be audible. Without it a crossfade would audibly change EQ halfway
        // through, and again at every handoff.
        sparePlayer.audioSessionId = exoPlayer.audioSessionId
        audioManager?.registerAudioDeviceCallback(outputDeviceCallback, null)
        refreshUsbOutputPresent()
        applyOutputRoute()
        return exoPlayer to sparePlayer
    }

    /**
     * Puts back the queue a party stashed, or else the last one played, and tells
     * the widget.
     */
    private fun restoreQueue(exoPlayer: ExoPlayer) {
        val restored = if (PartyPersonalQueueStash.hasStash()) {
            val stashed = PartyPersonalQueueStash.load()
            PartyPersonalQueueStash.clear()
            if (stashed != null && stashed.songs.isNotEmpty()) {
                persistedQueueStart = 0
                exoPlayer.setMediaItems(stashed.songs.map { it.toMediaItem() }, stashed.index, stashed.positionMs)
                true
            } else {
                restoreLastQueue(exoPlayer)
            }
        } else {
            restoreLastQueue(exoPlayer)
        }
        if (restored) {
            publishWidgetState()
        } else {
            MediaWidgetSnapshot.save(this, MediaWidgetSnapshot.EMPTY)
            MediaWidget.refresh(this)
        }
    }

    /** Hooks [playbackListener] to the active player. */
    private fun attachPlaybackListener(exoPlayer: ExoPlayer) {
        // History pings fire once a track is actually audible — both when
        // playback starts and when the queue moves on while already playing.
        lastRepeatMode = exoPlayer.repeatMode
        exoPlayer.addListener(playbackListener)
    }

    /**
     * Follows the party's AutoPlay supplier election, then loads AutoPlay for
     * the restored track.
     */
    private fun startPartyAutoplay() {
        // AutoPlay has one shared supplier in a party. The host supplies it
        // while connected; if they disappear, the lowest stable connected member
        // ID takes over. That election is deterministic on every phone, so two
        // listeners never append different recommendations at once.
        scope.launch {
            ListenTogether.state
                .map { state -> Triple(state.code, state.playback.autoplayEnabled, autoplaySupplierId(state)) }
                .distinctUntilChanged()
                .collectLatest { (code, enabled, supplierId) ->
                    if (code != null && enabled && supplierId == ListenTogether.state.value.you?.memberId) {
                        autoplayLoadJob?.cancel()
                        autoplayLoadJob = null
                        autoplaySeed = null
                        loadAutoplayForCurrentTrack()
                    }
                }
        }
        loadAutoplayForCurrentTrack()
    }

    /**
     * Starts the crossfade controller and builds the media session around both.
     * From here the notification, lock screen, media buttons and Android Auto
     * can reach the player.
     */
    private fun startMediaSession(exoPlayer: ExoPlayer) {
        val controller = createCrossfadeController()
        crossfade = controller
        controller.start()

        mediaSession = MediaLibrarySession.Builder(
            this,
            newSessionPlayer(exoPlayer, controller),
            MediaLibraryCallback(),
        )
            .setId(SESSION_ID)
            .setSessionActivity(sessionActivity())
            .setSessionExtras(transportSlotReservations())
            .build()
        refreshCustomLayouts()
    }

    /** Starts Cast and adopts a receiver that outlived the app. Last in [onCreate]. */
    private fun attachCast() {
        // Last, so a receiver that outlived the app is adopted by a service
        // whose queue is already restored.
        CastController.ensureStarted(this)
        CastController.attach(castPlayback)
    }

    /**
     * Keeps Previous and Next in their places even while there is nowhere to go.
     *
     * Without these, Media3 converts the custom layout by moving its first
     * button into the Back slot when Previous is unavailable, and into the
     * Forward slot when Next is: on the last song of a queue, or a single song
     * opened from a link, that was Favorite, sitting exactly where Next was.
     * System UI follows the same two keys when it lays out the platform
     * session. Phones whose panels hold their button positions turned a tap on
     * "Next" into a Like on YouTube Music. With them set, an unavailable
     * Previous or Next just leaves its slot empty or disabled.
     *
     * Queue edits copy [MediaSession.getSessionExtras] before adding to them,
     * so these stay set for the life of the session.
     */
    private fun transportSlotReservations() = Bundle().apply {
        putBoolean(MediaConstants.EXTRAS_KEY_SLOT_RESERVATION_SEEK_TO_PREV, true)
        putBoolean(MediaConstants.EXTRAS_KEY_SLOT_RESERVATION_SEEK_TO_NEXT, true)
    }

    private fun newSessionPlayer(player: Player, crossfade: CrossfadeController) = SessionPlayer(
        player,
        crossfade,
        onUserIntent = { partySync?.onLocalIntent() },
        deferPlayToParty = { partySync?.shouldDeferPlay() == true },
        lockedTransport = { playing -> partySync?.onLockedTransport(playing) == true },
        cast = castPlayback,
        hasStaleSpotifyAccount = ::hasStaleSpotifyAccountItems,
        onRejectedMediaItems = ::cancelPendingSpotifyQueueAppendsIn,
        onReplacedMediaItems = ::onReplacementMediaItemsApplied,
        onShuffleRequest = ::toggleShuffleFromSession,
        onRemotePlaying = ::onRemotePlaying,
        refusesQueue = ::refusesStaleAutoInstall,
        onQueueSet = ::onSessionQueueSet,
    ) { lastPublishedSubtitle }

    /**
     * The stream a Cast receiver can open for [item], or null when there is none
     * it can: a file on this phone that is not a download of something it
     * can stream instead, or a source that needs headers the
     * receiver cannot send. Runs the same resolver the player's own data source
     * does, so the receiver is handed the URL the phone would have played.
     */
    private suspend fun resolveForCast(item: MediaItem): CastStream? = withContext(Dispatchers.IO) {
        val uri = item.localConfiguration?.uri ?: return@withContext null
        val resolver = streamResolver ?: return@withContext null
        // A downloaded track's item plays its own file, which the receiver
        // cannot reach. Cast the stream it would have been queued as instead,
        // built the way [swapPointFor] builds an upgrade's base, so a
        // source-backed download resolves through its source as it would
        // have before it was saved.
        //
        // Only a download qualifies. A file the listener opened from their own
        // storage has nothing online behind it; its media id is its own path,
        // so asking the resolver would only spend a lookup on a URI it cannot
        // answer. One map read, no I/O.
        val castUri = if (uri.scheme == "file" || uri.scheme == "content") {
            if (item.mediaId !in Downloads.saved.value) return@withContext null
            item.toSong().toStreamMediaItem().localConfiguration?.uri ?: return@withContext null
        } else {
            uri
        }
        val resolved = resolver.resolveDataSpec(DataSpec(castUri)).uri
        if (resolved.scheme != "http" && resolved.scheme != "https") {
            null
        } else {
            CastStream(resolved.toString(), CastPlayback.mimeTypeOf(resolved))
        }
    }

    private var autoMixArtworkJob: Job? = null
    private var autoMixArtworkGeneration: Long? = null

    private fun allowsAutoMixArtwork(generation: Long, mini: Boolean = false): Boolean =
        AppSettings.autoMixArtwork.value.allows(AppSettings.smartFadeEnabled.value, generation, mini)

    private fun allowsAnyAutoMixArtwork(generation: Long): Boolean =
        allowsAutoMixArtwork(generation) || allowsAutoMixArtwork(generation, mini = true)

    /**
     * Decodes the incoming track's cover as soon as a mix is armed, so the
     * artwork transition starts from pixels already in memory. Nothing runs
     * unless one of the two artwork switches is on. Ported from BitChord
     * (without its Canvas lookup).
     */
    private fun prefetchAutoMixIncoming(item: MediaItem) {
        autoMixArtworkJob?.cancel()
        val coverGeneration = AutoMixVisualFeed.state.value?.takeIf {
            it.phase == AutoMixVisualPhase.ARMED && allowsAnyAutoMixArtwork(it.generation)
        }?.generation
        autoMixArtworkGeneration = coverGeneration
        if (coverGeneration == null) return
        autoMixArtworkJob = scope.launch {
            try {
                val song = item.toSong()
                val artUrl = song.thumbnailUrl ?: if (
                    song.videoId.startsWith("webdav:") || song.videoId.startsWith("smb:")
                ) {
                    withContext(Dispatchers.IO) { RemoteArtworkStore.resolveArt(this@PlaybackService, song) }
                } else {
                    null
                }
                if (artUrl != null) {
                    val metrics = resources.displayMetrics
                    prefetchAutoMixArtwork(
                        this@PlaybackService,
                        artUrl,
                        // The copy the player asks for on this screen, so the
                        // prepared decode is the one it then reads.
                        playerArtPx(metrics.widthPixels / metrics.density, metrics.density),
                        coverGeneration,
                        prepareCover = { allowsAutoMixArtwork(it) },
                        prepareMiniCover = { allowsAutoMixArtwork(it, mini = true) },
                    ) { generation ->
                        AutoMixVisualFeed.pending(generation)?.phase == AutoMixVisualPhase.ARMED
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("BitChord", "Automix artwork prefetch failed", e)
            }
        }
    }

    private fun createCrossfadeController() = CrossfadeController(
            scope,
            active = { requireNotNull(player) },
            standby = { requireNotNull(spare) },
            onHandoff = ::adoptPlayer,
            analysisFor = { item -> trackAnalyzer.analysisFor(item.mediaId) },
            // The mix popup's waveforms, read off the copy analysis measured; a
            // region it can't read stays null, which the popup shows as none.
            mixWaveform = { item, durationMs, from, to, bins ->
                item.localConfiguration?.uri?.let { uri ->
                    trackAnalyzer.mixWaveform(item.mediaId, uri, durationMs / 1000.0, from, to, bins)
                }
            },
            requestAnalysis = { item, durationMs ->
                // Nothing the eye cannot see is worth a decode. Off screen, or
                // with the display off, an analysis pass is the largest thing
                // this process would otherwise do — a full decode of a track's
                // audio, competing with whatever the listener is looking at.
                // Skipped at the request rather than inside the analyser so the
                // analyser stays a plain object with no Android lifecycle in it.
                if (com.music.bitchord.perf.AppAwake.isAwake()) {
                    item.localConfiguration?.uri?.let { uri ->
                        trackAnalyzer.request(item.mediaId, uri, durationMs / 1000.0)
                    }
                }
            },
            // "Incoming" and "outgoing" here are session roles, not players:
            // the session player's sink and the spare's. The controller maps
            // its two tracks onto them according to which side of the
            // mid-blend handoff it is on — so these read the role fields fresh
            // on every call rather than closing over an instance that will
            // have changed hands.
            filters = object : TransitionFilters {
                override fun incoming(lowPassHz: Float, highPassHz: Float) =
                    activeFilter.setCutoffs(lowPassHz, highPassHz)

                override fun outgoing(lowPassHz: Float, highPassHz: Float) =
                    spareFilter.setCutoffs(lowPassHz, highPassHz)

                override fun incomingLeadMs(): Long = activeFilter.leadUs / 1000

                override fun outgoingLeadMs(): Long = spareFilter.leadUs / 1000

                override fun incomingEcho(delaySeconds: Float, send: Float, dry: Float) =
                    activeFilter.setEcho(delaySeconds, send, dry)

                override fun outgoingEcho(delaySeconds: Float, send: Float, dry: Float) =
                    spareFilter.setEcho(delaySeconds, send, dry)

                override fun parkEchoes() {
                    transitionFilterA.parkEcho()
                    transitionFilterB.parkEcho()
                }
            },
            analysisRunningFor = { item -> trackAnalyzer.isAnalysing(item.mediaId) },
            analysisProvisionalFor = { item -> trackAnalyzer.isProvisional(item.mediaId) },
            // The rule [playbackListener]'s natural advance applies (and skips by).
            rejectsAdvance = { item -> !castPlayback.active && AppSettings.isSongBlocked(item.toSong()) },
            // The standby is still the spare when this runs — it only becomes
            // the session player at the handoff — so the incoming track is
            // levelled on its own sink before it renders a frame, and the
            // outgoing track keeps its own gain for the rest of the blend.
            onArmIncoming = { item, nextId -> spareLoudness().track(item.mediaId, nextId) },
            onArmAutoMixIncoming = ::prefetchAutoMixIncoming,
            // Both sinks, not a role: the trim is about what the pair sums to.
            onBlendHeadroom = { trim ->
                loudnessA.setBlendTrim(trim)
                loudnessB.setBlendTrim(trim)
            },
            versionSwapActive = { versionSwapJob?.isActive == true || upgradeFadeActive },
            // Each sink's loop-mix port rides on its transition filter, so the
            // player and the port trade roles together at every handoff.
            loopPortOf = { target ->
                when {
                    target === player -> activeFilter.loop
                    target === spare -> spareFilter.loop
                    else -> null
                }
            },
            loopRegion = { item, durationMs, from, to, rate, plannedOn ->
                item.localConfiguration?.uri?.let { uri ->
                    trackAnalyzer.loopRegion(item.mediaId, uri, durationMs / 1000.0, from, to, rate, plannedOn)
                }
            },
            syncedLines = ::loopMixLyrics,
            loudnessGain = ::loudnessGainFor,
            onMixPositionJump = { wrapped, fromMs ->
                (mediaSession?.player as? SessionPlayer)?.announceMixPosition(wrapped, fromMs)
            },
        )

    /**
     * A track's synced lyrics for the loop mix, which lets a loop be vouched
     * instrumental by when its lines are sung rather than by the vocal model.
     * Only with synced lyrics switched on, and never for longer than
     * [LOOP_MIX_LYRICS_TIMEOUT_MS]: the mask stands in for whatever doesn't come.
     */
    private suspend fun loopMixLyrics(item: MediaItem, durationMs: Long): List<LyricLine>? {
        if (!AppSettings.syncedLyrics.value) return null
        val song = item.toSong()
        return kotlinx.coroutines.withTimeoutOrNull(LOOP_MIX_LYRICS_TIMEOUT_MS) {
            // Only timed lines say when a loop is sung; the file's plain words can't.
            song.localUri?.let { EmbeddedLyrics.forUri(this@PlaybackService, it) }
                ?.takeIf(EmbeddedLyrics::isSynced)
                ?: LyricsRepository.lyrics(
                    videoId = song.videoId,
                    title = song.title,
                    artist = song.artist,
                    durationMs = durationMs,
                    album = song.albumName,
                    sources = AppSettings.lyricsSources.value,
                    order = AppSettings.lyricsSourceOrder.value,
                )?.lines
        }
    }

    /** Favorite and Shuffle: the only actions shown on the phone notification. */
    private fun notificationButtons(): List<CommandButton> {
        val favorite = CommandButton.Builder(
            if (LikeState.overrides.value[player?.currentMediaItem?.mediaId] == LikeStatus.LIKE) {
                CommandButton.ICON_HEART_FILLED
            } else {
                CommandButton.ICON_HEART_UNFILLED
            },
        )
            .setSessionCommand(favoriteCommand)
            .setDisplayName("Favorite")
            .build()
        val shuffleEnabled = QueueShuffle.enabled.value
        val shuffle = CommandButton.Builder(
            if (shuffleEnabled) {
                CommandButton.ICON_SHUFFLE_ON
            } else {
                CommandButton.ICON_SHUFFLE_OFF
            },
        )
            .setSessionCommand(shuffleCommand)
            .setDisplayName(if (shuffleEnabled) "Shuffle off" else "Shuffle on")
            .build()
        return listOf(favorite, shuffle)
    }

    /** Adds Radio/Revert for controllers with room for them, e.g. Android Auto. */
    private fun carButtons(): List<CommandButton> {
        val current = player?.currentMediaItem?.toSong()
        val station = current
            ?.takeIf { it.canStartStation() }
            ?.let {
                CommandButton.Builder(CommandButton.ICON_RADIO)
                    .setSessionCommand(startStationCommand)
                    .setDisplayName(getString(R.string.start_radio))
                    .build()
            }
        val revert = current
            ?.takeIf {
                it.hasYouTubeOriginal() &&
                    it.localUri == null &&
                    !OriginalVersion.isPinned(it.videoId)
            }
            ?.let {
                CommandButton.Builder(CommandButton.ICON_SYNC)
                    .setSessionCommand(revertToOriginalCommand)
                    .setDisplayName(getString(R.string.revert_to_original))
                    .build()
            }
        return notificationButtons() + listOfNotNull(station, revert)
    }

    /** Android Auto / Automotive controllers currently connected to the session. */
    private val carControllers = mutableSetOf<MediaSession.ControllerInfo>()

    /**
     * Pushes the current button state to every surface: Favorite/Shuffle on
     * the phone, plus Radio/Revert while a car is connected.
     *
     * The phone's media panel, Android Auto and a car's own media centre all
     * read the platform session's custom actions, and Media3 has one slot for
     * those that both the broadcast layout and the notification controller's
     * override write into: whichever lands last wins. So both get the same
     * list. A broadcast that always carried the car buttons put Start radio
     * and Revert on the phone's panel and made its buttons flicker between
     * two and four, depending on which write a playback update caught.
     */
    private fun refreshCustomLayouts() {
        val session = mediaSession ?: return
        val buttons = if (carControllers.isEmpty()) notificationButtons() else carButtons()
        session.setCustomLayout(buttons)
        // The broadcast reaches the notification controller and the platform
        // session too, but only this per-controller call republishes the
        // platform playback state straight away.
        session.getMediaNotificationControllerInfo()?.let { session.setCustomLayout(it, buttons) }
    }

    /**
     * Replaces everything around the current track with its YouTube Music
     * radio. The playing item itself is retained, so asking from Android Auto
     * does not restart the song or lose the current position.
     */
    private fun startStationFromSession() {
        val originalPlayer = player ?: return
        val currentItem = originalPlayer.currentMediaItem ?: return
        val seed = currentItem.toSong().takeIf { it.canStartStation() } ?: return
        val originalManualQueue = (0 until originalPlayer.mediaItemCount)
            .map { originalPlayer.getMediaItemAt(it) }
            .filterNot { it.fromAutoplay }
            .map { it.queueKey() }
        // Folder pages already queued are part of what the driver sees: only
        // ones added after this point may differ without cancelling.
        val baselineContinuation = autoContinuationInserts.size
        val baselineEpoch = autoContinuationEpoch

        stationActionJob?.cancel()
        stationActionJob = scope.launch {
            val radioSeed = seed.copy(radioName = seed.title)
            val related = loadAutoplayTracks(
                existing = listOf(radioSeed),
                seedSong = radioSeed,
                limit = INITIAL_STATION_TRACKS,
            ).getOrElse {
                TrackLog.w(
                    "BitChord",
                    "Android Auto station failed: ${it.message}",
                    about = seed.videoId,
                )
                return@launch
            }
            if (related.isEmpty()) return@launch

            val activePlayer = player ?: return@launch
            val activeManualQueue = (0 until activePlayer.mediaItemCount)
                .map { activePlayer.getMediaItemAt(it) }
                .filterNot { it.fromAutoplay }
                .map { it.queueKey() }
            // A folder page added meanwhile is not the driver's edit, but
            // removing or moving any row, a page's included, is. A
            // continuation restarted since (the list cleared) is a new folder.
            val sameContinuation = autoContinuationEpoch == baselineEpoch
            val addedSince = if (sameContinuation) {
                autoContinuationInserts.subList(baselineContinuation, autoContinuationInserts.size)
            } else {
                emptyList()
            }
            // The same queue row, not the same song: a duplicate of it
            // elsewhere in the queue has its own entry id.
            if (activePlayer.currentMediaItem?.queueKey() != currentItem.queueKey() || !sameContinuation ||
                !queueOnlyGrewByContinuation(originalManualQueue, activeManualQueue, addedSince)
            ) {
                return@launch
            }

            beginRadioQueue()
            val currentIndex = activePlayer.currentMediaItemIndex
            // Station first, old tail after, so the current track is never
            // briefly last and AutoPlay does not append this radio again.
            activePlayer.addMediaItems(currentIndex + 1, related.map { it.toMediaItem() })
            val oldTail = currentIndex + 1 + related.size
            if (oldTail < activePlayer.mediaItemCount) {
                activePlayer.removeMediaItems(oldTail, activePlayer.mediaItemCount)
            }
            if (currentIndex > 0) activePlayer.removeMediaItems(0, currentIndex)
            saveQueueSnapshotImmediately(activePlayer)
        }
    }

    private var versionSwapJob: Job? = null

    /** While a version swap's own volume morph runs: the part the sleep fade waits out. */

    @Volatile

    private var versionSwapFading = false
    private var versionSwapGeneration = 0

    /**
     * Seamlessly transitions between two versions/sources of the same track
     * (e.g. switching between YouTube film/video audio and release FLAC/streaming audio)
     * using a smooth equal-power crossfade across the two ExoPlayers so there is zero
     * audible stutter, gap, pause or loading hiccup.
     */
    private fun smoothSwapCurrentTrackVersion(
        targetMediaItem: MediaItem,
        onSwapCommitted: (() -> Unit)? = null,
    ) {
        val activePlayer = player ?: return
        val currentIndex = activePlayer.currentMediaItemIndex
        if (currentIndex !in 0 until activePlayer.mediaItemCount) return
        val currentItem = activePlayer.currentMediaItem ?: return
        // Listen Together plays the one track every member has, and a version
        // swap is a purely local choice about which cut of it to hear — see
        // [ListenTogether]'s own note on why Automix stays off in a party for
        // the same reason. The toggle is hidden client-side for this, but the
        // command can still arrive from a controller that predates the hide.
        if (ListenTogether.state.value.inParty) {
            TrackLog.d("BitChord", "version swap ignored: in a Listen Together party", about = currentItem.mediaId)
            return
        }
        // Never while Automix is mid-blend: both fades share the same
        // active/standby pair, and starting a version swap here would tear
        // the standby player away from a transition already using it. The
        // reverse — Automix arming while a version swap is running — is
        // guarded symmetrically in [createCrossfadeController].
        if (crossfade?.isTransitioning() == true) {
            TrackLog.d("BitChord", "version swap deferred: Automix is mid-transition", about = currentItem.mediaId)
            return
        }
        // The same standby, for the same reason: a quality upgrade may already
        // have it loading the proved stream at the live position.
        if (upgradeFadeActive) {
            TrackLog.d("BitChord", "version swap deferred: a quality upgrade is fading", about = currentItem.mediaId)
            return
        }

        val sourceSong = currentItem.toSong()
        val targetSong = targetMediaItem.toSong()
        val smartAlignEnabled = AppSettings.smartVersionAlignment.value

        versionSwapJob?.cancel()
        val generation = ++versionSwapGeneration
        versionSwapJob = scope.launch(Dispatchers.Main) {
            val mediaId = targetMediaItem.mediaId
            swappingMediaId = mediaId
            if (smartAlignEnabled) {
                AppSettings.versionAlignmentInProgress.value = true
            }
            try {
                val startPosition = activePlayer.currentPosition
                val alignmentOffsetMs = if (smartAlignEnabled) {
                    // The files the players read, not just the analysis
                    // copies: an addon or local track may have no analysis
                    // rendition at all, and these are the bytes the fade will
                    // actually join.
                    prepareVersionAlignment(
                        sourceSong = sourceSong,
                        targetSong = targetSong,
                        currentPosMs = startPosition,
                        sourcePlaybackUri = currentItem.localConfiguration?.uri,
                        targetPlaybackUri = targetMediaItem.localConfiguration?.uri,
                        durationMs = activePlayer.duration,
                    )
                } else {
                    0L
                }

                if (player !== activePlayer ||
                    activePlayer.currentMediaItemIndex != currentIndex ||
                    activePlayer.currentMediaItem?.mediaId != sourceSong.videoId
                ) {
                    swappingMediaId = null
                    return@launch
                }

                val standbyPlayer = spare
                // Crossfade is unconditional: the setting that used to gate it
                // is gone, so the only thing that can decline the fade is having
                // no standby player to fade with.
                // Nor under the sleep timer's fade, which owns the volume: the
                // swap goes in directly and keeps the faded level.
                val canCrossfade = standbyPlayer != null && !SleepTimer.fadingOut &&
                    (activePlayer.isPlaying || activePlayer.playbackState == Player.STATE_READY)

                if (!canCrossfade || standbyPlayer == null) {
                    val pos = (activePlayer.currentPosition + alignmentOffsetMs).coerceAtLeast(0L)
                    val wasPlaying = activePlayer.playWhenReady
                    activePlayer.replaceMediaItem(currentIndex, targetMediaItem)
                    activePlayer.seekTo(currentIndex, pos)
                    if (wasPlaying) activePlayer.play()
                    onSwapCommitted?.invoke()
                    // The handover is a track change for everything the app
                    // books against the current track, even when the bytes
                    // never stop: the media id moved to the other rendition,
                    // and the quality hunt, the analysis fetch and the
                    // AutoMix re-arm are all keyed off that id. Skipping this
                    // left the swapped track with no prefetch, no second-look
                    // upgrade and no AutoMix plan — the standby path below
                    // has always made the call.
                    onTrackBecameCurrent(
                        targetMediaItem,
                        previousEnded = false,
                        reason = Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED,
                        alreadyAudible = true,
                    )
                    refreshCustomLayouts()
                    swappingMediaId = null
                    return@launch
                }

                // Build replacement playlist for standby player
                val newItems = (0 until activePlayer.mediaItemCount).map { i ->
                    if (i == currentIndex) targetMediaItem else activePlayer.getMediaItemAt(i)
                }
                val wasPlaying = activePlayer.playWhenReady
                val alignedStartPos = (activePlayer.currentPosition + alignmentOffsetMs).coerceAtLeast(0L)

            // Reset and configure standby player
            standbyPlayer.stop()
            standbyPlayer.clearMediaItems()
            standbyPlayer.skipSilenceEnabled = activePlayer.skipSilenceEnabled
            standbyPlayer.repeatMode = activePlayer.repeatMode
            standbyPlayer.shuffleModeEnabled = false
            // The listener's speed, not the active player's: straight after an
            // Advanced Automix blend the active player is still easing off its
            // beatmatch stretch, and copying that would keep it for good.
            standbyPlayer.setPlaybackSpeed(AppSettings.playbackSpeed.value)
            standbyPlayer.volume = 0f
            standbyPlayer.setMediaItems(newItems, currentIndex, alignedStartPos)
            spareLoudness().track(mediaId, nextMediaIdOf(standbyPlayer))
            standbyPlayer.playWhenReady = false
            standbyPlayer.prepare()

            // Wait for standby to buffer and reach STATE_READY in the background
            val timeoutAt = SystemClock.elapsedRealtime() + 7_000L
            var isReady = false
            while (isActive && SystemClock.elapsedRealtime() < timeoutAt) {
                if (player !== activePlayer ||
                    activePlayer.currentMediaItemIndex != currentIndex
                ) {
                    // Active player moved to another track or was changed
                    standbyPlayer.stop()
                    standbyPlayer.clearMediaItems()
                    standbyPlayer.volume = 1f
                    swappingMediaId = null
                    return@launch
                }

                if (standbyPlayer.playbackState == Player.STATE_READY) {
                    isReady = true
                    break
                }
                if (standbyPlayer.playbackState == Player.STATE_IDLE && standbyPlayer.playerError != null) {
                    break
                }
                delay(20)
            }

            if (!isReady) {
                TrackLog.w("BitChord", "version swap standby player failed to prepare, applying directly", about = mediaId)
                standbyPlayer.stop()
                standbyPlayer.clearMediaItems()
                standbyPlayer.volume = 1f
                swappingMediaId = null
                val pos = (activePlayer.currentPosition + alignmentOffsetMs).coerceAtLeast(0L)
                activePlayer.replaceMediaItem(currentIndex, targetMediaItem)
                activePlayer.seekTo(currentIndex, pos)
                if (wasPlaying) activePlayer.play()
                onSwapCommitted?.invoke()
                onTrackBecameCurrent(
                    targetMediaItem,
                    previousEnded = false,
                    reason = Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED,
                    alreadyAudible = true,
                )
                refreshCustomLayouts()
                return@launch
            }

            // Sync playback position with exact live position right before starting playback on standby
            val livePos = activePlayer.currentPosition
            val targetLivePos = (livePos + alignmentOffsetMs).coerceAtLeast(0L)
            standbyPlayer.seekTo(currentIndex, targetLivePos)

            val willPlay = wasPlaying && activePlayer.playWhenReady
            if (willPlay) {
                // Start it right away rather than waiting the seek out first:
                // the outgoing player keeps running through every one of these
                // steps, so each moment the incoming one spends frozen before
                // its audio actually starts is a moment it enters the fade
                // behind — a few hundred reads as a doubled word rather than
                // as an alignment.
                standbyPlayer.play()
                val runningTimeout = SystemClock.elapsedRealtime() + UPGRADE_FADE_START_MS
                while (isActive && !standbyPlayer.isProducingAudio() &&
                    SystemClock.elapsedRealtime() < runningTimeout
                ) {
                    delay(10)
                }
                if (standbyPlayer.isProducingAudio()) {
                    // Now that it is producing audio — still at zero volume —
                    // put it exactly where the outgoing player is *now*, in
                    // content terms. Each seek lands the incoming player at
                    // the position read a moment earlier, so it re-enters the
                    // blend by its own resume latency; [alignIncomingToLive]
                    // aims that ahead and iterates until both clocks agree
                    // instead of fading in on a doubled word.
                    alignIncomingToLive(
                        standby = standbyPlayer,
                        active = activePlayer,
                        index = currentIndex,
                        offsetMs = alignmentOffsetMs,
                        budgetMs = UPGRADE_FADE_RESYNC_MS,
                        mediaId = mediaId,
                    )
                }
            } else {
                // Paused swap: nothing is running on either side, so the first
                // seek is already exact — it only has to finish before the
                // fade adopts the player.
                val seekTimeout = SystemClock.elapsedRealtime() + 400L
                while (isActive && standbyPlayer.playbackState != Player.STATE_READY && SystemClock.elapsedRealtime() < seekTimeout) {
                    delay(10)
                }
            }

            // The track may have moved on while the standby aligned. Both
            // adoption paths below hand playback to the standby's copy of the
            // track the swap began on, so neither may run for another one: the
            // standby is retired and the active player, with whatever gain the
            // sleep fade gave it, is left alone.
            if (!versionSwapStillCurrent(
                    activeIsPlaying = player === activePlayer,
                    indexAtStart = currentIndex,
                    indexNow = activePlayer.currentMediaItemIndex,
                    mediaIdAtStart = currentItem.mediaId,
                    mediaIdNow = activePlayer.currentMediaItem?.mediaId,
                )
            ) {
                standbyPlayer.stop()
                standbyPlayer.clearMediaItems()
                standbyPlayer.volume = 1f
                swappingMediaId = null
                return@launch
            }

            // The sleep timer's fade started while the standby got ready: it
            // owns the volume now, so the swap goes in at the faded level
            // instead of morphing a full-volume copy in under it.
            if (SleepTimer.fadingOut) {
                // The fade's own gain, which adoption keeps rather than
                // resetting to full; and the listener's play intent as it is
                // now, a pause made while the standby aligned included.
                val gain = SleepTimer.handoffGain(sleepFadeGain)
                standbyPlayer.volume = gain
                standbyPlayer.playWhenReady = activePlayer.playWhenReady
                adoptPlayerForVersionSwap(outgoing = activePlayer, incoming = standbyPlayer, incomingGain = gain)
                onSwapCommitted?.invoke()
                return@launch
            }

            // Smooth equal-power crossfade transition (~550ms audio morph)
            val swapCrossfadeMs = 550L
            val fadeStart = SystemClock.elapsedRealtime()
            if (!smartAlignEnabled) {
                AppSettings.smartMixInProgress.value = true
            }

            versionSwapFading = true
            try {
                while (isActive) {
                    val elapsed = SystemClock.elapsedRealtime() - fadeStart
                    val progress = (elapsed.toFloat() / swapCrossfadeMs).coerceIn(0f, 1f)

                    if (player !== activePlayer || activePlayer.currentMediaItemIndex != currentIndex) {
                        standbyPlayer.stop()
                        standbyPlayer.clearMediaItems()
                        standbyPlayer.volume = 1f
                        activePlayer.volume = 1f
                        swappingMediaId = null
                        return@launch
                    }

                    if (standbyPlayer.playWhenReady != activePlayer.playWhenReady) {
                        standbyPlayer.playWhenReady = activePlayer.playWhenReady
                    }

                    val inGain = sin(progress * (PI / 2.0)).toFloat()
                    val outGain = cos(progress * (PI / 2.0)).toFloat()
                    standbyPlayer.volume = inGain
                    activePlayer.volume = outGain
                    // The same headroom a crossfade takes, and for the same
                    // reason — see [LoudnessProcessor]. More so here: two
                    // versions of one song line up peak for peak.
                    val swapTrim = 1f / sqrt((inGain + outGain).coerceAtLeast(1f))
                    loudnessA.setBlendTrim(swapTrim)
                    loudnessB.setBlendTrim(swapTrim)

                    if (progress >= 1f) break
                    delay(16)
                }

                // Adopt incoming player cleanly
                adoptPlayerForVersionSwap(outgoing = activePlayer, incoming = standbyPlayer)
                onSwapCommitted?.invoke()
            } finally {
                versionSwapFading = false
                loudnessA.setBlendTrim(1f)
                loudnessB.setBlendTrim(1f)
                if (!smartAlignEnabled) {
                    AppSettings.smartMixInProgress.value = false
                }
            }
            } finally {
                if (generation == versionSwapGeneration) {
                    AppSettings.versionAlignmentInProgress.value = false
                }
            }
        }
    }

    /**
     * Fetches the other cut's opening and measures its offset against the
     * playing one. Playback stays on the current version until this returns.
     *
     * Returns `0` — no shift — rather than refusing the switch: a swap landing
     * on the wrong second beats staying put. What it never does is return `0`
     * silently. [VersionAudioAligner.status] walks fetch → measure → result
     * the whole way through and stays at the result once the swap lands, so
     * stats for nerds can say which of the three happened and what the shift
     * came out as.
     */
    /**
     * One measurement per pair, shared by every caller that asks for it, and
     * launched on [scope] rather than on whichever caller asked first.
     *
     * That is the whole point: [versionSwapJob] gets cancelled every time a
     * newer switch outranks it or the listener backs out, and before this the
     * FFT pass cancelled with it — so backing out of a switch and asking for
     * it again a moment later paid for the decode and the correlation twice.
     * A caller that stops waiting now only stops *waiting*; the pass keeps
     * running here and still lands in [VersionAudioAligner]'s cache for
     * whoever asks next, including a caller that never existed yet when this
     * was started.
     */
    private val versionAlignmentMeasurements = ConcurrentHashMap<Pair<String, String>, Deferred<Long?>>()

    /**
     * Measures the shift between the two copies a version swap is about to
     * join, named by the URIs the players use rather than by song id.
     *
     * This is the measurement that works when there is no analysis rendition
     * to fall back on — an addon-only track, a local file, or a pair that is
     * the same id on both sides. It returns null quickly when either side has
     * no bytes cached at the region, which is the ordinary case for a target
     * that has never played; the caller then takes the analysis copies.
     */
    private suspend fun measureRenditionPair(
        sourceUri: Uri,
        targetUri: Uri,
        fromMs: Long,
        durationMs: Long,
        aboutId: String,
    ): Long? {
        val sourceKey = AudioCache.cacheKeyOf(sourceUri)
        val targetKey = AudioCache.cacheKeyOf(targetUri)
        if (sourceKey == targetKey) return 0L
        VersionAudioAligner.getCachedRenditionOffsetMs(sourceKey, targetKey)?.let { return it }
        return try {
            withTimeoutOrNull(ALIGNMENT_RENDITION_TIMEOUT_MS) {
                VersionAudioAligner.findRenditionOffsetMs(
                    source = VersionAudioAligner.RenditionSource(sourceUri, sourceKey),
                    target = VersionAudioAligner.RenditionSource(targetUri, targetKey),
                    fromMs = fromMs,
                    durationMs = durationMs,
                )
            }?.also { offset ->
                TrackLog.d(
                    "BitChord",
                    "version alignment measured on the playing copies: ${offset}ms " +
                        "between $sourceKey and $targetKey",
                    about = aboutId,
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            TrackLog.w("BitChord", "version alignment on the playing copies failed: ${e.message}", about = aboutId)
            null
        }
    }

    private fun measureVersionAlignmentAsync(
        sourceSong: Song,
        targetSong: Song,
        sourcePlaybackUri: Uri? = null,
        targetPlaybackUri: Uri? = null,
        currentPosMs: Long = 0L,
        durationMs: Long = 0L,
    ): Deferred<Long?> {
        val sourceId = sourceSong.videoId
        val targetId = targetSong.videoId
        val key = sourceId to targetId
        VersionAudioAligner.getCachedOffsetMs(sourceId, targetId)?.let { return CompletableDeferred(it) }
        versionAlignmentMeasurements[key]?.let { return it }
        val deferred = scope.async(Dispatchers.Main) {
            try {
                // The files the players themselves read come first. For an
                // addon or local copy the "analysis" URI below may never have
                // been fetched at all, and for a pair whose ids match it cannot
                // ask the right question — so the rendition key, which names
                // the exact bytes, is the only measurement that can answer.
                // When the target has not been played yet this finds nothing
                // quickly, and the analysis copies below still get their turn.
                if (sourcePlaybackUri != null && targetPlaybackUri != null) {
                    measureRenditionPair(
                        sourceUri = sourcePlaybackUri,
                        targetUri = targetPlaybackUri,
                        fromMs = currentPosMs,
                        durationMs = durationMs,
                        aboutId = sourceId,
                    )?.let { return@async it }
                }
                val sourceUri = Uri.parse(sourceSong.localUri ?: AutomixAnalysisSource.opusUri(sourceId))
                val targetUri = Uri.parse(targetSong.localUri ?: AutomixAnalysisSource.opusUri(targetId))
                withContext(Dispatchers.IO) {
                    // Together rather than one after the other: two independent
                    // range reads that the sequential version made the listener pay
                    // for in series, on top of a wait they were already in.
                    val sourceHead = async {
                        sourceSong.localUri != null ||
                            AudioCache.awaitAnalysisHead(sourceUri, ALIGNMENT_HEAD_TIMEOUT_MS)
                    }
                    val targetHead = async {
                        targetSong.localUri != null ||
                            AudioCache.awaitAnalysisHead(targetUri, ALIGNMENT_HEAD_TIMEOUT_MS)
                    }
                    val sourceReady = sourceHead.await()
                    val targetReady = targetHead.await()
                    if (!sourceReady || !targetReady) {
                        // Carried on to the measurement anyway: the aligner opens
                        // whatever opening is largest on disk, and a short one
                        // still correlates better than not trying at all.
                        TrackLog.w(
                            "BitChord",
                            "version alignment head short on disk (source=$sourceReady, " +
                                "target=$targetReady) for '${sourceSong.title}'",
                            sourceId,
                        )
                    }
                }
                withTimeoutOrNull(ALIGNMENT_MEASURE_TIMEOUT_MS) {
                    VersionAudioAligner.findOffsetMs(
                        context = this@PlaybackService,
                        sourceSong = sourceSong,
                        targetSong = targetSong,
                    )
                }
            } finally {
                // The cache entry [VersionAudioAligner] wrote on success is the
                // one that matters from here on; this map only exists to fold
                // concurrent askers into the one pass actually running.
                versionAlignmentMeasurements.remove(key)
            }
        }
        versionAlignmentMeasurements[key] = deferred
        return deferred
    }

    private suspend fun prepareVersionAlignment(
        sourceSong: Song,
        targetSong: Song,
        currentPosMs: Long,
        sourcePlaybackUri: Uri? = null,
        targetPlaybackUri: Uri? = null,
        durationMs: Long = 0L,
    ): Long {
        val sourceId = sourceSong.videoId
        val targetId = targetSong.videoId

        VersionAudioAligner.getCachedOffsetMs(sourceId, targetId)?.let { cached ->
            val cachedToken = VersionAudioAligner.beginAttempt(sourceId, targetId)
            VersionAudioAligner.publishPhase(
                cachedToken,
                VersionAudioAligner.CutPhase.ALIGNED,
                cached,
                fromCache = true,
            )
            return cached
        }

        val token = VersionAudioAligner.beginAttempt(sourceId, targetId)
        try {
            VersionAudioAligner.publishPhase(token, VersionAudioAligner.CutPhase.FETCHING)
            val deferred = measureVersionAlignmentAsync(
                sourceSong = sourceSong,
                targetSong = targetSong,
                sourcePlaybackUri = sourcePlaybackUri,
                targetPlaybackUri = targetPlaybackUri,
                currentPosMs = currentPosMs,
                durationMs = durationMs,
            )
            VersionAudioAligner.publishPhase(token, VersionAudioAligner.CutPhase.MEASURING)
            val measured = deferred.await()
            if (measured == null) {
                TrackLog.w(
                    "BitChord",
                    "version alignment found nothing to measure for '${sourceSong.title}'; switching with no shift",
                    sourceId,
                )
                VersionAudioAligner.publishPhase(token, VersionAudioAligner.CutPhase.FAILED)
                return 0L
            }
            VersionAudioAligner.publishPhase(token, VersionAudioAligner.CutPhase.ALIGNED, measured)
            return measured
        } catch (e: CancellationException) {
            // Outranked by a second switch, or the service went away mid-measure.
            // Left as it stands, the status line would keep reporting a swap
            // that is never going to land. The measurement itself is
            // unaffected — see [measureVersionAlignmentAsync].
            VersionAudioAligner.publishPhase(token, VersionAudioAligner.CutPhase.FAILED)
            throw e
        }
    }

    private fun adoptPlayerForVersionSwap(outgoing: ExoPlayer, incoming: ExoPlayer, incomingGain: Float = 1f) {
        setSessionOwner(outgoing, owns = false)
        setSessionOwner(incoming, owns = true)

        outgoing.removeListener(playbackListener)
        outgoing.removeAnalyticsListener(formatListener)

        player = incoming
        spare = outgoing

        val heldFilter = activeFilter
        activeFilter = spareFilter
        spareFilter = heldFilter

        incoming.addListener(playbackListener)
        incoming.addAnalyticsListener(formatListener)

        mediaSession?.player = newSessionPlayer(incoming, requireNotNull(crossfade))

        // Before the outgoing player is stopped: the controller's listener now
        // sits on the player about to be silenced, and the next arm would load
        // a queue under it.
        crossfade?.rebind()

        incoming.volume = incomingGain
        outgoing.stop()
        outgoing.clearMediaItems()
        outgoing.volume = 1f

        swappingMediaId = null
        refreshCustomLayouts()

        onTrackBecameCurrent(
            incoming.currentMediaItem,
            previousEnded = false,
            reason = Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED,
            alreadyAudible = true,
        )
    }

    /** How a proved upgrade got onto the session player. */
    private enum class UpgradeSwap { Crossfaded, Fallback, Abandoned, Failed }

    /** Ready with the clock moving: both a held buffer and an extracted frame. */
    private fun Player.isProducingAudio(): Boolean =
        playbackState == Player.STATE_READY && isPlaying

    /**
     * Returns the outgoing player to full gain over a short ramp.
     *
     * The exit from a blend that died mid-ramp: the incoming side is already
     * silent (it stalled, or the correction could not resume it), and jumping
     * the original from half volume to full in one tick is a click of its own.
     * Main thread.
     */
    private suspend fun restoreOutgoingVolume(player: Player) {
        val from = player.volume
        if (from >= 1f) return
        val restoreMs = 150L
        val startedAt = SystemClock.elapsedRealtime()
        while (currentCoroutineContext().isActive) {
            val progress = ((SystemClock.elapsedRealtime() - startedAt).toFloat() / restoreMs)
                .coerceIn(0f, 1f)
            player.volume = from + (1f - from) * progress
            if (progress >= 1f) break
            delay(8)
        }
        player.volume = 1f
    }

    /**
     * Blends the proved upgrade in on the standby player instead of cutting the
     * audio while the active one rebuilds its source.
     *
     * The audition has already filled the same on-disk cache entry this player
     * reads from and proved the decoder can open it, so what is left here is a
     * seek and a start — but both have to be *seen to work* before the original
     * gives up any volume. A standby that is merely READY can still be about to
     * re-buffer, and fading over it is how this first shipped as a fade-out
     * followed by the old 0.5s hole. The two sides then overlap for
     * [UPGRADE_CROSSFADE_MS] on equal-power curves, and the incoming player is
     * adopted without track-change bookkeeping — it is the same song.
     *
     * Every exit that is not [UpgradeSwap.Crossfaded] leaves the active player
     * exactly as it was found, so the caller's direct swap stays safe:
     * [UpgradeSwap.Fallback] means do it, [UpgradeSwap.Abandoned] means keep
     * the proved stream for later, [UpgradeSwap.Failed] means it did not open
     * on a second decoder either and should not be offered again.
     *
     * Main thread.
     */
    private suspend fun crossfadeUpgradeIn(
        mediaId: String,
        at: SwapPoint,
        upgradedItem: MediaItem,
        upgradedUri: String,
    ): UpgradeSwap {
        // The caller's direct swap reads this when the fade falls back, and a
        // figure left from the previous upgrade would land the new one seconds
        // off — including on every path that declines the fade below.
        upgradeFadeOffsetMs = 0L
        // Opt-in, off by default. See the confirmation in Settings.
        if (!AppSettings.seamlessQualityUpgrade.value) return UpgradeSwap.Fallback
        // Bit-perfect promises no stage alters the samples, and a blend of two
        // decoders is the largest alteration this app can make. The proved
        // stream still goes in; it just goes in on the direct swap.
        if (AppSettings.bitPerfect.value) return UpgradeSwap.Fallback
        // A party plays through one continuous session player — see
        // [PartySync] — so it keeps the direct swap.
        if (ListenTogether.state.value.inParty) return UpgradeSwap.Fallback
        if (castPlayback.active) return UpgradeSwap.Fallback
        // Both use the same standby pair. The caller waited these out, but the
        // two checks are cheap and neither may be armed under this fade.
        if (upgradeFadeActive || versionSwapJob?.isActive == true) return UpgradeSwap.Abandoned
        if (crossfade?.isTransitioning() == true) return UpgradeSwap.Abandoned
        // The sleep timer's fade owns the volume, so no second fade under it.
        // With smart alignment on, the direct swap would land at the old
        // timestamp unmeasured, off the passage being heard: the proved copy is
        // shelved for the next play instead. Without it, the direct swap is what
        // would happen anyway.
        if (SleepTimer.fadingOut) {
            return if (AppSettings.smartVersionAlignment.value) UpgradeSwap.Abandoned else UpgradeSwap.Fallback
        }
        if (crossfade == null) return UpgradeSwap.Fallback

        val active = player ?: return UpgradeSwap.Fallback
        val standby = spare ?: return UpgradeSwap.Fallback
        val index = active.currentMediaItemIndex
        if (index !in 0 until active.mediaItemCount || active.currentMediaItem?.mediaId != mediaId) {
            return UpgradeSwap.Abandoned
        }
        // Nothing to mask on a paused session, and a second decoder starting
        // under one is pure cost.
        if (!active.isPlaying || active.playbackState != Player.STATE_READY) return UpgradeSwap.Fallback
        if (active.playerError != null || standby.playerError != null) return UpgradeSwap.Fallback

        val items = (0 until active.mediaItemCount).map { i ->
            if (i == index) upgradedItem else active.getMediaItemAt(i)
        }
        val startPosition = active.currentPosition

        // The two copies are not necessarily the same cut at the same
        // timestamps — see [measureUpgradeAlignment]. Started here, while the
        // standby opens, so the seconds it takes are spent concurrently with
        // the prepare rather than in front of the fade.
        val alignmentJob = if (AppSettings.smartVersionAlignment.value) {
            scope.async(Dispatchers.IO) { measureUpgradeAlignment(at, upgradedUri, startPosition) }
        } else {
            null
        }
        var offsetMs = 0L

        // Held from the first touch of the standby rather than from the fade:
        // preparing takes seconds, and an Automix plan or a version switch
        // arriving in that window would load its own queue over this one.
        upgradeFadeActive = true
        var adopted = false
        try {
            standby.stop()
            standby.clearMediaItems()
            standby.skipSilenceEnabled = active.skipSilenceEnabled
            standby.repeatMode = active.repeatMode
            standby.shuffleModeEnabled = false
            // The listener's speed, not the active player's — see the same
            // line in [smoothSwapCurrentTrackVersion].
            standby.setPlaybackSpeed(AppSettings.playbackSpeed.value)
            standby.volume = 0f
            standby.setMediaItems(items, index, startPosition)
            // Before prepare(), so the DSP applies the upgraded track's gain
            // from its first frame rather than the outgoing one's.
            spareLoudness().track(mediaId, nextMediaIdOf(standby))
            standby.playWhenReady = false
            standby.prepare()

            val prepareBy = SystemClock.elapsedRealtime() + UPGRADE_FADE_PREPARE_MS
            while (currentCoroutineContext().isActive) {
                if (player !== active || active.currentMediaItemIndex != index ||
                    active.currentMediaItem?.mediaId != mediaId
                ) {
                    return UpgradeSwap.Abandoned
                }
                val error = standby.playerError
                if (error != null || standby.playbackState == Player.STATE_ENDED) {
                    TrackLog.w(
                        "BitChord",
                        "upgrade fade standby failed: ${error?.errorCodeName ?: "ended early"}",
                        about = mediaId,
                    )
                    return UpgradeSwap.Failed
                }
                if (standby.playbackState == Player.STATE_READY) break
                if (SystemClock.elapsedRealtime() >= prepareBy) {
                    // The original is still playing and has lost nothing, so
                    // this is not a failure worth cutting for. Returning it to
                    // the shelf leaves the proved bytes in the cache for the
                    // next attempt (and for the next play of the track, which
                    // adopts a cached better copy) without the silence the
                    // direct swap would have cost.
                    TrackLog.d(
                        "BitChord",
                        "upgrade fade standby not ready in ${UPGRADE_FADE_PREPARE_MS}ms; keeping the original",
                        about = mediaId,
                    )
                    return UpgradeSwap.Abandoned
                }
                delay(20)
            }
            if (!currentCoroutineContext().isActive) return UpgradeSwap.Abandoned
            // A pause during the wait has taken the audio away; the direct
            // swap is free there, and a second decoder would be pure cost.
            if (!active.isPlaying) return UpgradeSwap.Fallback

            // Now that the standby is open, the measured shift between the two
            // copies decides where it has to sit. Awaited here rather than
            // before the prepare so the decode and the open run at the same
            // time; the original plays through both.
            offsetMs = awaitUpgradeAlignment(mediaId, alignmentJob)
            // Published for the direct swap the caller may still have to make:
            // a pause during any wait below falls back to it, and the listener
            // must resume at the same *content*, not the same timestamp.
            upgradeFadeOffsetMs = offsetMs

            // The item was prepared at the position the listener held when the
            // fade was armed; the original has kept playing while it buffered.
            // Wait for the loader to cover where the listener is *now*, too —
            // including the measured shift, which can put the incoming copy
            // seconds away from the position that was prepared. A forward seek
            // past the end of the buffer is the same re-buffer the direct swap
            // used to pay, and fading the original out over it would hide
            // nothing.
            //
            // Aim the paused standby there first. The prepare opened at the
            // arm-time position and the loader walks forward from it, so a
            // large shift would otherwise have to be read through in full — and
            // stopped at the load control's buffer cap, the wait would expire
            // and give up an upgrade the connection could have served. Seeking
            // now fetches the region the blend needs instead of the gap before
            // it; the wait below then measures the same fetch.
            standby.seekTo(
                index,
                UpgradeFadeAlignment.incomingPositionMs(
                    active.currentPosition,
                    offsetMs,
                    standby.duration,
                ),
            )
            val alignBy = SystemClock.elapsedRealtime() + UPGRADE_FADE_ALIGN_MS
            while (currentCoroutineContext().isActive) {
                if (player !== active || active.currentMediaItemIndex != index ||
                    active.currentMediaItem?.mediaId != mediaId
                ) {
                    return UpgradeSwap.Abandoned
                }
                val error = standby.playerError
                if (error != null || standby.playbackState == Player.STATE_ENDED) {
                    return UpgradeSwap.Failed
                }
                // A negative buffered position means "not reported" (some
                // manifest sources); the start and advance proofs below still
                // catch a seek that has to go back to the network.
                val liveTarget = UpgradeFadeAlignment.incomingPositionMs(
                    active.currentPosition,
                    offsetMs,
                    standby.duration,
                )
                val buffered = standby.bufferedPosition
                if (buffered < 0 || buffered >= liveTarget + UPGRADE_FADE_BUFFER_AHEAD_MS) break
                if (SystemClock.elapsedRealtime() >= alignBy) {
                    TrackLog.d(
                        "BitChord",
                        "upgrade fade buffer did not reach the live position; keeping the original",
                        about = mediaId,
                    )
                    return UpgradeSwap.Abandoned
                }
                delay(20)
            }
            if (!currentCoroutineContext().isActive) return UpgradeSwap.Abandoned
            if (!active.isPlaying) return UpgradeSwap.Fallback

            // Start it muted, then put it where the listener is *now*, and
            // only accept the result while it is genuinely running. READY
            // alone is not enough — a seek can report READY and then re-buffer
            // — and a blend that starts on a silent incoming side is exactly
            // the fade-out-then-hole this path exists to remove.
            standby.seekTo(
                index,
                UpgradeFadeAlignment.incomingPositionMs(
                    active.currentPosition,
                    offsetMs,
                    standby.duration,
                ),
            )
            standby.play()
            val startBy = SystemClock.elapsedRealtime() + UPGRADE_FADE_START_MS
            while (currentCoroutineContext().isActive && !standby.isProducingAudio() &&
                SystemClock.elapsedRealtime() < startBy
            ) {
                delay(10)
            }
            if (standby.playerError != null) return UpgradeSwap.Failed
            if (!standby.isProducingAudio()) {
                TrackLog.d(
                    "BitChord",
                    "upgrade fade standby never started; keeping the original",
                    about = mediaId,
                )
                return UpgradeSwap.Abandoned
            }

            // Not merely running — running at the same point in the song. A
            // seek lands the incoming player at the position read a moment
            // earlier, so it re-enters the blend by the seek's own resume
            // latency every time; that is the doubled word the old single
            // resync still produced. The correction aims that latency ahead
            // and iterates until both clocks agree.
            var resumeLatencyMs = alignIncomingToLive(
                standby,
                active,
                index,
                offsetMs,
                UPGRADE_FADE_RESYNC_MS,
                mediaId,
            ) ?: run {
                // A pause makes the direct swap free; a running session keeps
                // the original rather than cutting it for a blend there is no
                // time left to prove.
                if (!active.isPlaying) return UpgradeSwap.Fallback
                TrackLog.d("BitChord", "upgrade fade could not align; keeping the original", about = mediaId)
                return UpgradeSwap.Abandoned
            }

            // Prove it is advancing samples, not merely flagged playing for the
            // tick before the seek's load task reports BUFFERING.
            val probeAt = standby.currentPosition
            delay(120)
            if (!standby.isProducingAudio() || standby.currentPosition <= probeAt) {
                if (!active.isPlaying) return UpgradeSwap.Fallback
                TrackLog.d(
                    "BitChord",
                    "upgrade fade standby is not advancing; keeping the original",
                    about = mediaId,
                )
                return UpgradeSwap.Abandoned
            }

            // Never blend into the track's own ending: both players would then
            // run out together and the adopt would have nothing to adopt. The
            // length is read from the player now rather than from [at]: the
            // waits above can span seconds, and a stale one would arm a blend
            // that runs past the end.
            val duration = active.duration.takeIf { it > 0 } ?: at.duration
            val remaining = if (duration > 0) duration - active.currentPosition else Long.MAX_VALUE
            if (remaining < UPGRADE_FADE_MIN_REMAINING_MS) {
                TrackLog.d(
                    "BitChord",
                    "upgrade fade skipped: ${remaining}ms left is too little to blend",
                    about = mediaId,
                )
                return UpgradeSwap.Abandoned
            }
            val fadeMs = if (remaining == Long.MAX_VALUE) {
                UPGRADE_CROSSFADE_MS
            } else {
                minOf(UPGRADE_CROSSFADE_MS, remaining - 1_000L).coerceAtLeast(400L)
            }

            TrackLog.d(
                "BitChord",
                "upgrade fade armed: standby at ${standby.currentPosition}ms, buffered through " +
                    "${standby.bufferedPosition}ms, live at ${active.currentPosition}ms, " +
                    "shift ${offsetMs}ms, resume latency ${resumeLatencyMs}ms, blend ${fadeMs}ms",
                about = mediaId,
            )

            // The first volume write is here. The sleep timer's fade, if it
            // began while the standby got ready, owns the volume: the upgrade
            // is shelved for later instead of blending under it.
            if (!SleepTimer.claimUpgradeBlend()) {
                TrackLog.d("BitChord", "upgrade fade deferred: the sleep timer is fading out", about = mediaId)
                return UpgradeSwap.Abandoned
            }
            var progress = 0f
            var lastTick = SystemClock.elapsedRealtime()
            var pausedSince: Long? = null
            var stalledSince: Long? = null
            while (currentCoroutineContext().isActive) {
                val tick = SystemClock.elapsedRealtime()
                val delta = tick - lastTick
                lastTick = tick
                if (player !== active || active.currentMediaItemIndex != index ||
                    active.currentMediaItem?.mediaId != mediaId
                ) {
                    return UpgradeSwap.Abandoned
                }
                if (standby.playerError != null) return UpgradeSwap.Failed
                if (standby.playWhenReady != active.playWhenReady) {
                    standby.playWhenReady = active.playWhenReady
                }
                val activeRunning = active.isPlaying
                val standbyRunning = standby.isProducingAudio()
                if (activeRunning && standbyRunning) {
                    pausedSince = null
                    stalledSince = null
                    // Frozen whenever either side is not running, so a pause or
                    // a re-buffer picks the blend up rather than jumping it to
                    // wherever the clock got to.
                    progress = (progress + delta.toFloat() / fadeMs).coerceAtMost(1f)
                    // A listener seek moves only the active player. Follow it
                    // rather than let the two recordings part company — and
                    // follow it in *content* terms, so the measured shift is
                    // part of the comparison and the correction, not an error
                    // the loop keeps trying to erase.
                    val drift = UpgradeFadeAlignment.driftMs(
                        active.currentPosition,
                        standby.currentPosition,
                        offsetMs,
                    )
                    if (abs(drift) > UPGRADE_FADE_MAX_DRIFT_MS) {
                        // The full loop rather than one seek: it aims the
                        // resume latency ahead and reads the result back,
                        // so a listener seek does not leave the two sides
                        // a fixed resume-time apart for the rest of the
                        // blend.
                        val corrected = alignIncomingToLive(
                            standby,
                            active,
                            index,
                            offsetMs,
                            UPGRADE_FADE_RESYNC_MS,
                            mediaId,
                        )
                        if (corrected == null) {
                            if (!active.isPlaying) return UpgradeSwap.Fallback
                            TrackLog.d(
                                "BitChord",
                                "upgrade fade lost alignment mid-blend; keeping the original",
                                about = mediaId,
                            )
                            restoreOutgoingVolume(active)
                            return UpgradeSwap.Abandoned
                        }
                        resumeLatencyMs = corrected
                        // The correction held the blend still while it
                        // sought and waited to resume; that time is not
                        // blend time.
                        lastTick = SystemClock.elapsedRealtime()
                    }
                } else if (activeRunning) {
                    // The incoming side stalled after it was proved running — a
                    // seek crossed the end of its buffer, or the network
                    // hiccupped. Hold the blend where it is instead of fading
                    // the original into silence. If it does not catch up, keep
                    // the original: swapping directly here is the choice that
                    // cuts the audio, and a proved upgrade is not worth a hole.
                    pausedSince = null
                    val since = stalledSince ?: tick.also { stalledSince = tick }
                    if (tick - since >= UPGRADE_FADE_STALL_MS) {
                        TrackLog.d("BitChord", "upgrade fade standby stalled; keeping the original", about = mediaId)
                        restoreOutgoingVolume(active)
                        return UpgradeSwap.Abandoned
                    }
                } else {
                    stalledSince = null
                    val since = pausedSince ?: tick.also { pausedSince = tick }
                    if (tick - since >= UPGRADE_FADE_PAUSE_MS) {
                        TrackLog.d("BitChord", "upgrade fade paused out; swapping directly", about = mediaId)
                        return UpgradeSwap.Fallback
                    }
                }
                val inGain = sin(progress * (PI / 2.0)).toFloat()
                val outGain = cos(progress * (PI / 2.0)).toFloat()
                standby.volume = inGain
                active.volume = outGain
                // The same headroom a crossfade takes, and for the same
                // reason — see [LoudnessProcessor].
                val trim = 1f / sqrt((inGain + outGain).coerceAtLeast(1f))
                loudnessA.setBlendTrim(trim)
                loudnessB.setBlendTrim(trim)
                if (progress >= 1f && activeRunning && standbyRunning) break
                delay(16)
            }
            if (!currentCoroutineContext().isActive) return UpgradeSwap.Abandoned

            adoptPlayerForQualityUpgrade(active, standby, fadeMs)
            adopted = true
            return UpgradeSwap.Crossfaded
        } finally {
            // A measurement that outlived the fade it was started for has no
            // reader left; cancelling it releases the decoder and the cache
            // readers rather than letting them run out their timeout.
            alignmentJob?.cancel()
            upgradeFadeActive = false
            SleepTimer.releaseUpgradeBlend()
            AppSettings.versionAlignmentInProgress.value = false
            loudnessA.setBlendTrim(1f)
            loudnessB.setBlendTrim(1f)
            // The role check guards an exception thrown *inside* the adoption,
            // after the fields have already moved: stopping `standby` there
            // would stop the new session player.
            if (!adopted && player === active) {
                standby.stop()
                standby.clearMediaItems()
                standby.playWhenReady = false
                standby.volume = 1f
                // Not under the sleep timer's fade, which owns this player's
                // volume and would hear it jump to full until its next step.
                if (SleepTimer.upgradeMayRestoreVolume) active.volume = 1f
            }
        }
    }

    /**
     * The shift between the two files a quality upgrade joins, measured on the
     * copies both players actually read.
     *
     * [VersionAudioAligner.findOffsetMs] cannot answer this: an upgrade is the
     * *same* song id on both sides, and it short-circuits those to zero. The
     * two files can still be different masters — a music video against the
     * album cut, or a catalogue that pads the opening — so the fade has to be
     * told where the same musical moment is in the incoming copy. The
     * upgrade's rendition key says which bytes to open, which is what
     * [VersionAudioAligner.findRenditionOffsetMs] takes.
     *
     * Runs beside the standby's prepare rather than in front of the fade:
     * the outgoing copy plays through all of it.
     *
     * @return the measured shift, or null when neither the openings nor the
     *   playback window correlated convincingly. Null is "no measurement",
     *   never zero — the caller fades at the same timestamp when there is no
     *   better answer, but the log says which of the two happened.
     */
    private suspend fun measureUpgradeAlignment(
        at: SwapPoint,
        upgradedUri: String,
        fromMs: Long,
    ): Long? {
        val sourceUri = Uri.parse(at.uri)
        val targetUri = Uri.parse(upgradedUri)
        val sourceKey = AudioCache.cacheKeyOf(sourceUri)
        val targetKey = AudioCache.cacheKeyOf(targetUri)
        if (sourceKey == targetKey) return 0L

        // The incoming copy is still being filled by the standby's prepare.
        // A decode that starts before the loader reaches [fromMs] reads a hole
        // and reports nothing, which is how a measurement that would have
        // worked a second later came back empty. Wait for the bytes actually
        // to be there — bounded, because this runs while the original plays
        // and nothing is audible either way.
        val cachedBy = SystemClock.elapsedRealtime() + UPGRADE_ALIGNMENT_CACHE_WAIT_MS
        while (currentCoroutineContext().isActive &&
            !AudioCache.hasCachedBytesAt(targetUri, fromMs) &&
            SystemClock.elapsedRealtime() < cachedBy
        ) {
            delay(100)
        }

        return try {
            withTimeoutOrNull(UPGRADE_FADE_ALIGNMENT_TIMEOUT_MS) {
                var attempt = 0
                while (currentCoroutineContext().isActive) {
                    val offset = VersionAudioAligner.findRenditionOffsetMs(
                        source = VersionAudioAligner.RenditionSource(sourceUri, sourceKey),
                        target = VersionAudioAligner.RenditionSource(targetUri, targetKey),
                        fromMs = fromMs,
                        durationMs = at.duration,
                        // Not cached: an upgrade's rendition key names a slot,
                        // and the next candidate to fill it is a different file.
                        cache = false,
                    )
                    // One retry, because the reader can land on the span the
                    // standby is still writing and see a hole that is a moment
                    // from closing. A second empty answer is the answer.
                    if (offset != null || attempt >= 1) return@withTimeoutOrNull offset
                    attempt++
                    delay(400)
                }
                null
            }.also { offset ->
                if (offset != null) {
                    TrackLog.d(
                        "BitChord",
                        "upgrade alignment measured: ${offset}ms between $sourceKey and $targetKey",
                        about = at.item.mediaId,
                    )
                } else {
                    TrackLog.d(
                        "BitChord",
                        "upgrade alignment found no convincing shift between $sourceKey and $targetKey",
                        about = at.item.mediaId,
                    )
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            TrackLog.w("BitChord", "upgrade alignment failed: ${e.message}", about = at.item.mediaId)
            null
        }
    }

    /**
     * Collects [measureUpgradeAlignment]'s answer before the standby is put
     * where the listener is.
     *
     * The measurement normally finishes while the standby prepares — it is
     * started first and the prepare takes seconds — so this is a wait on work
     * already in flight, not an extra stage. It is bounded on its own because
     * a stuck decoder must not hold the fade forever; past the bound the
     * original keeps playing and the blend uses the same timestamp on both
     * sides, which is what it did before alignment existed.
     */
    private suspend fun awaitUpgradeAlignment(mediaId: String, job: Deferred<Long?>?): Long {
        if (job == null) return 0L
        AppSettings.versionAlignmentInProgress.value = true
        try {
            val offset = withTimeoutOrNull(UPGRADE_FADE_ALIGNMENT_TIMEOUT_MS + 1_000L) {
                job.await()
            }
            if (offset == null) {
                TrackLog.d(
                    "BitChord",
                    "upgrade fade has no measured shift; both copies start at the same timestamp",
                    about = mediaId,
                )
            }
            return offset ?: 0L
        } finally {
            AppSettings.versionAlignmentInProgress.value = false
        }
    }

    /**
     * Puts the incoming player on the outgoing player's musical position and
     * proves it stayed there.
     *
     * A seek is not instantaneous. The player reports its target at once,
     * becomes ready a resume-time later, and resumes at that target while the
     * outgoing player has moved on by exactly the resume time — so seeking to
     * the live position re-enters the blend the same number of milliseconds
     * behind every time, which is the doubled word a "successful" fade still
     * had. [UpgradeFadeAlignment.correctionPositionMs] aims that far ahead
     * using what the previous correction measured, and this loops until the
     * clocks agree to [UpgradeFadeAlignment.FINE_DRIFT_MS] or the corrections
     * run out.
     *
     * @return the residual resume latency the blend should use for later
     *   corrections, or null when the standby never settled or the listener
     *   paused out from under it. Zero is a valid, perfectly aligned answer.
     */
    private suspend fun alignIncomingToLive(
        standby: ExoPlayer,
        active: ExoPlayer,
        index: Int,
        offsetMs: Long,
        budgetMs: Long,
        mediaId: String,
    ): Long? {
        var resumeLatencyMs = 0L
        for (attempt in 0..UpgradeFadeAlignment.MAX_CORRECTIONS) {
            if (!currentCoroutineContext().isActive) return null
            if (!active.isPlaying) return null
            val live = active.currentPosition
            val drift = UpgradeFadeAlignment.driftMs(live, standby.currentPosition, offsetMs)
            if (abs(drift) <= UpgradeFadeAlignment.FINE_DRIFT_MS) {
                TrackLog.d(
                    "BitChord",
                    "incoming player aligned after $attempt correction(s): drift ${drift}ms, shift ${offsetMs}ms",
                    about = mediaId,
                )
                return resumeLatencyMs
            }
            if (attempt == UpgradeFadeAlignment.MAX_CORRECTIONS) {
                if (abs(drift) <= UpgradeFadeAlignment.MAX_ACCEPTABLE_DRIFT_MS) {
                    TrackLog.d(
                        "BitChord",
                        "incoming player settled ${drift}ms out after " +
                            "${UpgradeFadeAlignment.MAX_CORRECTIONS} corrections; blending on that",
                        about = mediaId,
                    )
                    return resumeLatencyMs
                }
                TrackLog.d(
                    "BitChord",
                    "incoming player still ${drift}ms out after " +
                        "${UpgradeFadeAlignment.MAX_CORRECTIONS} corrections",
                    about = mediaId,
                )
                return null
            }
            standby.seekTo(
                index,
                UpgradeFadeAlignment.correctionPositionMs(live, offsetMs, resumeLatencyMs),
            )
            val resumeBy = SystemClock.elapsedRealtime() + budgetMs
            while (currentCoroutineContext().isActive && !standby.isProducingAudio() &&
                SystemClock.elapsedRealtime() < resumeBy
            ) {
                delay(10)
            }
            if (!standby.isProducingAudio()) {
                TrackLog.d("BitChord", "incoming player did not resume after a correction", about = mediaId)
                return null
            }
            // Off the seek target and back onto the clock: until a buffer or
            // two has played, currentPosition is still reporting the number the
            // seek gave it, and reading it back would measure nothing at all.
            delay(80)
            if (!standby.isProducingAudio()) {
                TrackLog.d("BitChord", "incoming player re-buffered after a correction", about = mediaId)
                return null
            }
            val residual = UpgradeFadeAlignment.driftMs(
                active.currentPosition,
                standby.currentPosition,
                offsetMs,
            )
            // The target already carried the previous estimate; only the
            // leftover is this seek's resume time. Accumulating rather than
            // replacing is what stops the correction oscillating between
            // "aimed ahead" and "aimed straight".
            resumeLatencyMs = (resumeLatencyMs + residual)
                .coerceIn(0L, UpgradeFadeAlignment.MAX_RESUME_LATENCY_MS)
        }
        return null
    }

    /**
     * [adoptPlayerForVersionSwap] for the same song at a better bitrate: the
     * roles move, but none of the track-change bookkeeping runs. Scrobbling,
     * history, ListenBrainz, sleep-after-this-song, the Autoplay refill and the
     * gain read all belong to a *different* song, and the upgrade comments in
     * [onTrackBecameCurrent] say why rerunning them here is audible: a second
     * scrobble, a second history entry, and the running upgrade job cancelled
     * by its own swap.
     */
    private fun adoptPlayerForQualityUpgrade(outgoing: ExoPlayer, incoming: ExoPlayer, fadeMs: Long) {
        setSessionOwner(outgoing, owns = false)
        setSessionOwner(incoming, owns = true)

        outgoing.removeListener(playbackListener)
        outgoing.removeAnalyticsListener(formatListener)

        player = incoming
        spare = outgoing
        val heldFilter = activeFilter
        activeFilter = spareFilter
        spareFilter = heldFilter

        incoming.addListener(playbackListener)
        incoming.addAnalyticsListener(formatListener)

        mediaSession?.player = newSessionPlayer(incoming, requireNotNull(crossfade))

        // The analytics listener was attached just now, after this player had
        // already configured its decoder as the standby, so it will not report
        // that format again. Carry the decoder's own facts across instead of
        // leaving stats naming the stream just replaced.
        currentAudioInputFormat = incoming.audioFormat ?: currentAudioInputFormat
        // The standby has only ever decoded its first item, so what its
        // renderer reports is that track's — see [audioFormatFor].
        if (incoming.audioFormat != null) audioFormatFor = incoming.currentMediaItem?.mediaId
        activeTrackIsDolbyAtmos = NerdStats.isDolbyAtmosMime(incoming.audioFormat?.sampleMimeType)
        applySpatialAudioEnabled()
        applySimulatedAtmosEnabled()
        publishNerdStats()

        // Before the outgoing player is stopped: the controller's listener now
        // sits on the player about to be silenced.
        crossfade?.rebind()

        incoming.volume = 1f
        outgoing.stop()
        outgoing.clearMediaItems()
        outgoing.volume = 1f

        // No transition will clear these: the session never changed items in
        // the player's own eyes. Left set, `swappingMediaId` would swallow the
        // next genuine queue move, and `swapCutAt` would charge an unrelated
        // restart with a seam this fade never made.
        swappingMediaId = null
        swapCutAt = null
        savePlaybackState(incoming)
        refreshCustomLayouts()
        publishWidgetState()
        TrackLog.d(
            "BitChord",
            "upgrade crossfade: ${fadeMs}ms overlap",
            about = incoming.currentMediaItem?.mediaId,
        )
    }

    /** Reopens the current song through YouTube and remembers that choice. */
    private fun revertCurrentToOriginal() {
        val activePlayer = player ?: return
        val index = activePlayer.currentMediaItemIndex
        if (index !in 0 until activePlayer.mediaItemCount) return
        val song = activePlayer.currentMediaItem?.toSong() ?: return
        if (!song.hasYouTubeOriginal() ||
            song.localUri != null ||
            OriginalVersion.isPinned(song.videoId)
        ) {
            return
        }

        OriginalVersion.pin(song.videoId)
        val position = activePlayer.currentPosition
        val wasPlaying = activePlayer.isPlaying
        swappingMediaId = song.videoId
        activePlayer.replaceMediaItem(index, song.toDirectYouTubeMediaItem())
        activePlayer.seekTo(index, position)
        if (wasPlaying) activePlayer.play()
        refreshCustomLayouts()
    }

    /**
     * Swaps the current track to an alternate version (video/audio).
     * This is called from the UI when the user wants to switch between
     * video and audio versions of a track.
     */
    private fun swapCurrentToVersion(args: Bundle) {
        val activePlayer = player ?: return
        val index = activePlayer.currentMediaItemIndex
        if (index !in 0 until activePlayer.mediaItemCount) return
        val song = activePlayer.currentMediaItem?.toSong() ?: return

        val targetVideoId = args.getString("targetVideoId")
        val targetIsVideo = args.getBoolean("targetIsVideo", false)

        if (targetVideoId == null || targetVideoId == song.videoId) return

        val position = activePlayer.currentPosition
        val wasPlaying = activePlayer.isPlaying
        // The new item has a different id, so the transition callback must be
        // told to treat it as the same listen, not a new track to record.
        swappingMediaId = targetVideoId
        PlaybackTracker.onVersionSwapped(song.videoId, targetVideoId)

        // Create the target song with the appropriate flags.
        //
        // Two flags, two questions. [Song.isVideo] says what is playing: the
        // video version plays video, the audio version does not. [Song.isVideoOrigin]
        // says where the row came from, and survives the conversion — a track
        // switched to its audio version is still a music-video row underneath,
        // and keeping that lets the UI and the matcher know it can be switched
        // back.
        val targetSong = song.copy(
            videoId = targetVideoId,
            isVideo = targetIsVideo,
            isVideoOrigin = song.isVideoOrigin || targetIsVideo,
        )

        activePlayer.replaceMediaItem(index, targetSong.toMediaItem())
        activePlayer.seekTo(index, position)
        if (wasPlaying) activePlayer.play()
        // The transition callback now passes this swap over as the same
        // listen, but the other version can be timed differently (a video's
        // intro), so its lyrics are fetched here instead.
        loadLyricsForCurrentTrack()
        refreshCustomLayouts()
    }

    private fun toggleShuffleFromSession() {
        crossfade?.cancelAutoMixVisual()
        player?.let(QueueShuffle::toggle)
        refreshCustomLayouts()
    }

    private fun toggleAutoplayFromNotification() {
        val party = ListenTogether.state.value
        val enabled = if (party.inParty) !party.playback.autoplayEnabled else !AppSettings.autoplay.value
        AppSettings.setAutoplay(enabled)
        if (party.inParty) {
            // The party owns this setting while connected. The state frame
            // wakes whichever connected member currently won the supplier
            // election, including after the host has become unreachable.
            ListenTogether.setAutoplay(enabled)
            refreshCustomLayouts()
            return
        }
        if (enabled) {
            autoplayLoadJob?.cancel()
            autoplayLoadJob = null
            autoplaySeed = null
            loadAutoplayForCurrentTrack()
        } else {
            autoplayLoadJob?.cancel()
            autoplayLoadJob = null
            autoplaySeed = null
            dropAutoplayTracksFromQueue()
            // Switching AutoPlay off is the listener saying they don't want
            // those tracks; leaving a stash behind would put them back the next
            // time repeat-all ended.
            repeatAllStash = emptyList()
            repeatAllStashSeed = null
        }
        refreshCustomLayouts()
    }

    /**
     * Tops the queue back up to [MAX_QUEUED_AUTOPLAY] AutoPlay-suggested tracks
     * ahead of whatever is currently playing. Run on every track change rather
     * than only once the queue runs dry, so a freshly played suggestion is
     * replaced by a new one appended after the ones still waiting instead of
     * everything arriving in one burst at the end of the queue.
     */
    private fun loadAutoplayForCurrentTrack() {
        val exoPlayer = player ?: return
        val party = ListenTogether.state.value
        if (!autoplayEnabled(party) ||
            exoPlayer.repeatMode == Player.REPEAT_MODE_ALL ||
            (party.inParty && autoplaySupplierId(party) != party.you?.memberId)
        ) {
            return
        }
        val current = exoPlayer.currentMediaItem?.toSong() ?: return
        if (AppSettings.dontRepeatSuggestions.value) sessionSongHistory += current
        // Offline: the suggestions come from the device, not from YouTube.
        // There is no radio to ask — the request needs the network the app
        // does not have — so the queue is topped up with what is on disk.
        if (AppSettings.effectiveOffline.value) {
            topUpOfflineAutoplay(exoPlayer, current)
            return
        }
        // In a party the server's queue is the one being topped up, and this
        // player's copy of it lags behind by however long reconcile is held off
        // — read from the copy, a batch that had already landed counted as
        // missing and the same station was sent again.
        // Counted on every track change, so playing through AutoPlay's tracks
        // moves the baseline [refreshAutoplayIfQueueEmpty] compares against
        // and is not mistaken for an edit that shrank the tail.
        val queuedAutoplay = partyAutoplayWaiting(party, current.videoId)
            ?: autoplayAheadOf(exoPlayer).also { autoplayAheadSeen = it }
        val needed = MAX_QUEUED_AUTOPLAY - queuedAutoplay
        if (needed <= 0) return
        if (autoplaySeed == current.videoId) return
        autoplaySeed = current.videoId
        autoplayLoadJob = scope.launch {
            var remaining = needed
            var emptyRefreshesRemaining = MAX_AUTOPLAY_EMPTY_REFRESHES
            while (isActive) {
                val activePlayer = player ?: return@launch
                val activeParty = ListenTogether.state.value
                if (!autoplayEnabled(activeParty) ||
                    activePlayer.repeatMode == Player.REPEAT_MODE_ALL ||
                    activePlayer.currentMediaItem?.mediaId != current.videoId ||
                    (activeParty.inParty && autoplaySupplierId(activeParty) != activeParty.you?.memberId)
                ) {
                    return@launch
                }
                val queueSongs = (0 until activePlayer.mediaItemCount)
                    .map { activePlayer.getMediaItemAt(it).toSong() } +
                    activeParty.queue.items.takeIf { activeParty.inParty }.orEmpty().map { it.toSong() }
                val existing = if (AppSettings.dontRepeatSuggestions.value) {
                    queueSongs + sessionSongHistory
                } else {
                    queueSongs
                }
                val result = loadAutoplayTracks(existing, current, remaining)
                val resolved = result.getOrElse {
                    TrackLog.w(
                        "BitChord",
                        "notification autoplay failed: ${it.message}",
                        about = current.videoId,
                    )
                    emptyList()
                }
                val latestPlayer = player ?: return@launch
                val latestParty = ListenTogether.state.value
                if (!autoplayEnabled(latestParty) ||
                    latestPlayer.repeatMode == Player.REPEAT_MODE_ALL ||
                    latestPlayer.currentMediaItem?.mediaId != current.videoId ||
                    (latestParty.inParty && autoplaySupplierId(latestParty) != latestParty.you?.memberId)
                ) {
                    return@launch
                }
                if (resolved.isNotEmpty()) {
                    if (latestParty.inParty) {
                        // Do not mutate ExoPlayer directly here. The server's
                        // state broadcast reconciles every device atomically,
                        // including this one, and keeps the AutoPlay section
                        // identical for all listeners.
                        val landed = topUpPartyAutoplay(current.videoId, resolved)
                        if (!landed) {
                            TrackLog.w(
                                "BitChord",
                                "party did not take AutoPlay's tracks; releasing the seed to retry",
                                about = current.videoId,
                            )
                            // Nothing was queued, so these are still unheard and
                            // must not be written off as already suggested.
                            autoplaySeed = null
                            return@launch
                        }
                    } else {
                        // The queue may have changed while the radio request
                        // was out — a station landing behind it is the usual
                        // case — so check against what is queued now, not the
                        // snapshot the batch was picked against.
                        val queuedNow = (0 until latestPlayer.mediaItemCount)
                            .map { latestPlayer.getMediaItemAt(it).toSong() }
                        val room = MAX_QUEUED_AUTOPLAY -
                            (latestPlayer.currentMediaItemIndex + 1 until latestPlayer.mediaItemCount)
                                .count { latestPlayer.getMediaItemAt(it).fromAutoplay }
                        val fresh = resolved
                            .filterNot { song -> queuedNow.any { QueueBuilder.isSameRecording(it, song) } }
                            .take(room.coerceAtLeast(0))
                        if (fresh.isNotEmpty()) latestPlayer.addMediaItems(fresh.map { it.toMediaItem() })
                    }
                    if (AppSettings.dontRepeatSuggestions.value) sessionSongHistory += resolved
                    return@launch
                }

                // Empty and failed responses used to leave [autoplaySeed]
                // latched to this track, suppressing every later callback and
                // leaving AutoPlay visibly on with no queue. While the current
                // item is genuinely the end of the queue, make a delayed fresh
                // request. Keep it bounded: a radio with no usable unique songs
                // must not turn into a permanent background polling loop.
                val at = latestPlayer.currentMediaItemIndex
                if (at < 0 || at != latestPlayer.mediaItemCount - 1) return@launch
                if (emptyRefreshesRemaining-- <= 0) return@launch
                delay(AUTOPLAY_EMPTY_REFRESH_DELAY_MS)
                remaining = MAX_QUEUED_AUTOPLAY
            }
        }
    }

    /**
     * Tops the queue up with the songs on this device.
     *
     * The offline version of AutoPlay. Every track on the device that is not
     * already queued and not already played this session, newest first — the
     * whole library, in the order it arrived, with the queue growing as the
     * earlier tracks are heard.
     *
     * The seed is only latched once something has actually been added: with
     * nothing left to offer, a latched seed would suppress every later
     * callback and leave AutoPlay visibly on with an empty queue.
     */
    private fun topUpOfflineAutoplay(exoPlayer: ExoPlayer, current: Song) {
        if (autoplaySeed == current.videoId) return
        val queued = (0 until exoPlayer.mediaItemCount)
            .map { exoPlayer.getMediaItemAt(it).toSong() }
            .map { it.videoId }
            .toSet()
        val played = sessionSongHistory.map { it.videoId }.toSet()
        val additions = Downloads.snapshotSongs()
            .filter { it.videoId.isNotBlank() }
            .filter { it.videoId !in queued && it.videoId !in played }
            .sortedByDescending { it.localDateAddedSeconds ?: 0L }
            .take(MAX_QUEUED_AUTOPLAY)
            .map { it.asQueueEntry(QueueTier.AUTOPLAY) }
        if (additions.isEmpty()) return
        autoplaySeed = current.videoId
        exoPlayer.addMediaItems(additions.map { it.toMediaItem() })
        if (AppSettings.dontRepeatSuggestions.value) sessionSongHistory += additions
    }

    /**
     * How many AutoPlay tracks the party already has waiting after [videoId],
     * or null outside a party or while its queue does not hold that track yet.
     */
    private fun partyAutoplayWaiting(party: ListenTogether.State, videoId: String): Int? {
        if (!party.inParty) return null
        if (partyQueueIndexOf(party.queue, party.playback, videoId) < 0) return null
        return partyUpcomingAfter(party.queue, party.playback, videoId).count { it.fromAutoplay }
    }

    /** One party top-up at a time; see [topUpPartyAutoplay]. */
    private val partyAutoplayLock = Mutex()

    /**
     * Sends [suggestions] to the party and waits for them to come back.
     *
     * A control is a request, not a write, and the server does refuse these: a
     * queue already at its upcoming limit, or a party locked to a host this
     * device is not. The refusal comes back on a frame nothing here is waiting
     * for, so the party's own copy of the queue is the only confirmation — and
     * what this returns.
     *
     * Serialised, and the send-and-wait not cancellable, because a track change
     * cancels the load in flight and starts another: the second used to read
     * the party before the first batch had echoed, find nothing waiting, and
     * send the same station again — every suggestion twice, on every device.
     * Holding the lock until the echo means the next top-up reads a queue that
     * already has these in it, and filters against it.
     */
    private suspend fun topUpPartyAutoplay(currentId: String, suggestions: List<Song>): Boolean =
        partyAutoplayLock.withLock {
            withContext(NonCancellable) {
                val party = ListenTogether.state.value
                val waiting = partyUpcomingAfter(party.queue, party.playback, currentId)
                val waitingIds = waiting.mapTo(HashSet()) { it.videoId }
                val room = MAX_QUEUED_AUTOPLAY - waiting.count { it.fromAutoplay }
                val fresh = suggestions.filterNot { it.videoId in waitingIds }.take(room.coerceAtLeast(0))
                if (fresh.isEmpty()) return@withContext true
                ListenTogether.queueAdd(fresh.map { it.toPartyTrack(0L) })
                val added = fresh.first().videoId
                withTimeoutOrNull(PARTY_QUEUE_ECHO_TIMEOUT_MS) {
                    ListenTogether.state.first { state -> state.queue.items.any { it.videoId == added } }
                } != null
            }
        }

    /**
     * AutoPlay tracks ahead of the current one when last counted, so a queue
     * edit can tell that it shrank AutoPlay's tail.
     */
    private var autoplayAheadSeen = 0

    private fun autoplayAheadOf(exoPlayer: Player): Int {
        var n = 0
        for (i in exoPlayer.currentMediaItemIndex + 1 until exoPlayer.mediaItemCount) {
            if (exoPlayer.getMediaItemAt(i).fromAutoplay) n++
        }
        return n
    }

    /** Re-arms AutoPlay when an external queue edit empties or shrinks its tail. */
    private fun refreshAutoplayIfQueueEmpty() {
        val exoPlayer = player ?: return
        val aheadBefore = autoplayAheadSeen
        val aheadNow = autoplayAheadOf(exoPlayer)
        autoplayAheadSeen = aheadNow
        if (!autoplayQueueNeedsRefresh(
                enabled = autoplayEnabled(ListenTogether.state.value),
                repeatAll = exoPlayer.repeatMode == Player.REPEAT_MODE_ALL,
                currentIndex = exoPlayer.currentMediaItemIndex,
                itemCount = exoPlayer.mediaItemCount,
                loadInProgress = autoplayLoadJob?.isActive == true,
                autoplayAhead = aheadNow,
                autoplayAheadBefore = aheadBefore,
            )
        ) {
            return
        }
        autoplayLoadJob = null
        autoplaySeed = null
        loadAutoplayForCurrentTrack()
    }

    /** @see autoplayEnabledFor — shared with the player, which draws the toggle. */
    private fun autoplayEnabled(party: ListenTogether.State): Boolean =
        autoplayEnabledFor(party, AppSettings.autoplay.value)

    /**
     * Takes back what AutoPlay queued and hasn't played yet — what switching
     * AutoPlay off means for a queue it has already been extending. Removed
     * from the bottom up so the indexes ahead of each removal still hold, and
     * handed back in queue order for the one caller that intends to put them
     * in again.
     */
    private fun dropAutoplayTracksFromQueue(): List<MediaItem> {
        val exoPlayer = player ?: return emptyList()
        val dropped = mutableListOf<MediaItem>()
        for (index in exoPlayer.mediaItemCount - 1 downTo exoPlayer.currentMediaItemIndex + 1) {
            val item = exoPlayer.getMediaItemAt(index)
            if (!item.fromAutoplay) continue
            dropped += item
            exoPlayer.removeMediaItem(index)
        }
        return dropped.reversed()
    }

    /** Clears the queue's AutoPlay tail for the duration of repeat-all, keeping it to put back. */
    private fun stashAutoplayTracks() {
        val exoPlayer = player ?: return
        // Only ever taken once per stretch of repeat-all: cycling
        // OFF -> ALL -> ONE -> OFF sets the mode three times, and the second
        // and third of those must not overwrite a full stash with the empty
        // queue tail the first one left behind.
        if (repeatAllStash.isNotEmpty()) return
        val dropped = dropAutoplayTracksFromQueue()
        if (dropped.isEmpty()) return
        repeatAllStash = dropped
        repeatAllStashSeed = exoPlayer.currentMediaItem?.mediaId
    }

    /**
     * Puts the stashed AutoPlay tracks back when repeat-all ends.
     *
     * Refused, rather than forced, in the cases where the stash no longer
     * describes the queue: AutoPlay switched off while the loop ran, or the
     * loop played on past the track the stash was taken behind. Both leave
     * [loadAutoplayForCurrentTrack] to fill the queue the ordinary way.
     */
    private fun restoreAutoplayTracks() {
        val exoPlayer = player ?: return
        val stashed = repeatAllStash
        val seed = repeatAllStashSeed
        repeatAllStash = emptyList()
        repeatAllStashSeed = null
        // The seed is stale now either way, so the queue can be topped up again
        // for this track — without this the guard in [loadAutoplayForCurrentTrack]
        // reads a track it has already loaded for and returns, which is how a
        // queue whose stash was refused ended up with nothing after it at all.
        autoplayLoadJob?.cancel()
        autoplayLoadJob = null
        autoplaySeed = null
        if (stashed.isEmpty() || !autoplayEnabled(ListenTogether.state.value)) return
        if (exoPlayer.currentMediaItem?.mediaId != seed) return
        // A track the listener queued by hand during the loop is not queued
        // twice for having been in the mix before it.
        val present = (0 until exoPlayer.mediaItemCount)
            .mapTo(mutableSetOf()) { exoPlayer.getMediaItemAt(it).mediaId }
        val restored = stashed.filter { it.mediaId !in present }
        if (restored.isEmpty()) return
        exoPlayer.addMediaItems(restored)
    }

    private fun toggleFavoriteFromNotification(videoId: String) {
        favoriteActionJob?.cancel()
        val previous = LikeState.overrides.value[videoId] ?: LikeStatus.INDIFFERENT
        val target = if (previous == LikeStatus.LIKE) {
            LikeStatus.INDIFFERENT
        } else {
            LikeStatus.LIKE
        }

        // Match the player UI: update both surfaces immediately, then reconcile
        // the optimistic state with YouTube in the background.
        LikeState.set(videoId, target)
        refreshCustomLayouts()

        // A row out of Spotify's catalogue carries a synthetic id that the
        // rating API refuses, so the notification's heart used to do nothing
        // on one. The row is resolved to the recording behind it first — the
        // same recording the player resolves it to — and the rating is
        // written against that.
        if (RatingTarget.isRowId(videoId)) {
            val song = player?.currentMediaItem?.toSong()
            favoriteActionJob = scope.launch {
                val resolved = song?.let { RatingTarget.resolve(it) }
                if (resolved == null) {
                    LikeState.set(videoId, previous)
                    refreshCustomLayouts()
                    TrackLog.w(
                        "BitChord",
                        "notification favorite: no recording behind $videoId",
                        about = videoId,
                    )
                    return@launch
                }
                LikeState.set(resolved, target)
                YtMusicRepository.rate(resolved, target)
                    .onSuccess { followLikeIntoDownloads(target) }
                    .onFailure {
                        LikeState.set(videoId, previous)
                        LikeState.set(resolved, previous)
                        refreshCustomLayouts()
                        TrackLog.w("BitChord", "notification favorite failed: ${it.message}", about = videoId)
                    }
            }
            return
        }

        favoriteActionJob = scope.launch {
            YtMusicRepository.rate(videoId, target)
                .onSuccess { followLikeIntoDownloads(target) }
                .onFailure {
                    LikeState.set(videoId, previous)
                    refreshCustomLayouts()
                    TrackLog.w("BitChord", "notification favorite failed: ${it.message}", about = videoId)
                }
        }
    }

    /**
     * A like from the notification belongs on the device when Liked Music is
     * kept downloaded, the same as one from the player — see
     * [com.music.bitchord.ui.MainViewModel]'s `writeLike`. The refresh itself
     * does nothing when it is not.
     */
    private fun followLikeIntoDownloads(target: LikeStatus) {
        if (target != LikeStatus.LIKE) return
        com.music.bitchord.download.DownloadedPlaylistSync.refresh(
            this,
            YtMusicRepository.LIKED_MUSIC,
            force = true,
        )
    }

    /**
     * Both players, built identically. Only [ownsSession] differs, and only at
     * construction — it moves at every handoff, see [setSessionOwner].
     *
     * They share the media source factory, so whichever one is arming reads from
     * the same on-disk cache the other is playing out of rather than
     * re-resolving a stream URL for audio that is already local.
     */
    private fun buildPlayer(
        sing: VocalCutProcessor,
        spatial: SpatialAudioProcessor,
        simAtmos: SimulatedAtmosProcessor,
        equalizer: EqualizerProcessor,
        jamesDsp: JamesDspProcessor,
        filter: TransitionFilterProcessor,
        loudness: LoudnessProcessor,
        ownsSession: Boolean,
    ): ExoPlayer = ExoPlayer.Builder(this)
        .setRenderersFactory(silenceSkippingRenderers(sing, spatial, simAtmos, equalizer, jamesDsp, filter, loudness))
        .setMediaSourceFactory(requireNotNull(mediaSourceFactory))
        .setLoadControl(farBufferingLoadControl())
        .setAudioAttributes(AUDIO_ATTRIBUTES, /* handleAudioFocus = */ ownsSession)
        .setHandleAudioBecomingNoisy(ownsSession)
        // Back restarts the track once you're this far into it; only a
        // press before that steps to the previous one.
        .setMaxSeekToPreviousPositionMs(BACK_RESTARTS_AFTER_MS)
        .build()

    /**
     * Moves the session onto the player the crossfade has just started the
     * incoming track on. This is the whole of the handoff: no seek, no
     * re-buffer, and no audio rendered twice.
     *
     * Order matters in one place — focus is released on the outgoing player
     * *before* the incoming one asks for it, so the app never holds two focus
     * requests at once and never briefly holds none.
     */
    private fun adoptPlayer(outgoing: ExoPlayer, incoming: ExoPlayer, late: Boolean) {
        setSessionOwner(outgoing, owns = false)
        setSessionOwner(incoming, owns = true)

        outgoing.removeListener(playbackListener)
        outgoing.removeAnalyticsListener(formatListener)
        // The fields move before the listeners are attached, so anything the
        // first callback reads already describes the new arrangement.
        player = incoming
        spare = outgoing
        val heldFilter = activeFilter
        activeFilter = spareFilter
        spareFilter = heldFilter
        incoming.addListener(playbackListener)
        incoming.addAnalyticsListener(formatListener)

        mediaSession?.player = newSessionPlayer(incoming, requireNotNull(crossfade))

        // The queue moving on used to arrive here as an item transition on the
        // one player that owned the queue. It cannot any more — the incoming
        // track started as its own player's *first* item, which fires on a
        // player nothing was listening to yet — so the bookkeeping that hung off
        // that callback is driven explicitly instead. Without this the crossfade
        // would silently stop scrobbling, stop writing history, stop honouring
        // "sleep after this song" and stop reading ahead.
        // A late handoff is the exception: the outgoing player ran on into this
        // track first, and [playbackListener] (registered before the
        // controller's, so told first) booked that advance as it happened.
        // Booking it again would submit the new song as a finished listen.
        if (HandoffBookkeeping.booksTrackChange(late)) {
            onTrackBecameCurrent(
                incoming.currentMediaItem,
                previousEnded = true,
                reason = Player.MEDIA_ITEM_TRANSITION_REASON_AUTO,
                alreadyAudible = true,
            )
        }

        // A crossfade starts the incoming item on the player that was idle, so
        // it never delivers onMediaItemTransition to playbackListener. Keep
        // AutoPlay's refill on the same track-change path as the ordinary
        // player transition: otherwise the initial suggestions are consumed
        // one by one and a long background session eventually runs dry.
        autoplayLoadJob?.cancel()
        autoplayLoadJob = null
        autoplaySeed = null
        loadAutoplayForCurrentTrack()
    }

    /**
     * Only one player may handle audio focus at a time.
     *
     * Two focus-handling players in one process fight each other: the standby
     * taking focus as it starts would have Media3 pause the player that lost it,
     * cutting the outgoing track dead instead of fading it. Focus follows the
     * session, and so does "becoming noisy" — unplugging headphones should pause
     * the song you are listening to, which is whichever one the session is on.
     */
    private fun setSessionOwner(target: ExoPlayer, owns: Boolean) {
        target.setAudioAttributes(AUDIO_ATTRIBUTES, /* handleAudioFocus = */ owns)
        target.setHandleAudioBecomingNoisy(owns)
    }

    /**
     * Publishes the standard music-session lifecycle used by system and
     * third-party audio controllers. Keep the session open while playback is
     * preparing as well as while it is audible, so an effect can attach before
     * the first decoded buffer reaches the output device.
     */
    private fun updateAudioEffectSession(activePlayer: ExoPlayer) {
        val sessionId = activePlayer.audioSessionId
        val shouldAdvertise = activePlayer.playWhenReady &&
            (activePlayer.playbackState == Player.STATE_BUFFERING ||
                activePlayer.playbackState == Player.STATE_READY) &&
            sessionId != C.AUDIO_SESSION_ID_UNSET && sessionId > 0

        if (!shouldAdvertise) {
            closeAudioEffectSession()
            return
        }
        if (advertisedAudioEffectSessionId == sessionId) return

        closeAudioEffectSession()
        advertisedAudioEffectSessionId = sessionId
        sendBroadcast(
            Intent(AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION).apply {
                putExtra(AudioEffect.EXTRA_AUDIO_SESSION, sessionId)
                putExtra(AudioEffect.EXTRA_PACKAGE_NAME, packageName)
                putExtra(AudioEffect.EXTRA_CONTENT_TYPE, AudioEffect.CONTENT_TYPE_MUSIC)
            },
        )
    }

    private fun closeAudioEffectSession() {
        val sessionId = advertisedAudioEffectSessionId
        if (sessionId == C.AUDIO_SESSION_ID_UNSET) return

        advertisedAudioEffectSessionId = C.AUDIO_SESSION_ID_UNSET
        sendBroadcast(
            Intent(AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION).apply {
                putExtra(AudioEffect.EXTRA_AUDIO_SESSION, sessionId)
                putExtra(AudioEffect.EXTRA_PACKAGE_NAME, packageName)
            },
        )
    }

    /**
     * Where a tap on the session lands. Media3 uses this both as the media
     * notification's contentIntent and as the session activity handed to the
     * platform MediaSession.
     *
     * This is not cosmetic on One UI: Samsung's Now Bar / Live Notification
     * chip is a launcher for the session, so a session that advertises nowhere
     * to go is skipped and only the plain shade notification survives. Same
     * reason the notification itself was previously un-tappable.
     */
    private fun sessionActivity(): PendingIntent = PendingIntent.getActivity(
        this,
        0,
        Intent(this, MainActivity::class.java)
            .setAction(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER)
            // MainActivity is singleTask, so this resumes the existing task
            // rather than stacking a second copy of the UI.
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun registerCurrentPlay() {
        player?.currentMediaItem?.mediaId?.let(PlaybackTracker::onPlaying)
    }

    /**
     * Everything that has to happen when a different song becomes the one
     * playing: history, scrobbles, ListenBrainz, the sleep timer, read-ahead
     * and the second look for a better copy.
     *
     * Called from two places, and it has to be, because there are now two ways
     * for the current song to change. ExoPlayer's own item transition covers
     * the ordinary ones — the queue advancing, a skip, a repeat. A crossfade
     * covers none of them: the incoming track starts life as the *first* item
     * of the other player, which fires a transition on a player nothing is
     * listening to yet, so [adoptPlayer] calls this by hand at the handoff.
     * Before that split existed this logic lived inside the callback, and
     * moving to two players would have silently stopped every crossfaded track
     * from being scrobbled, recorded, or read ahead for.
     *
     * @param previousEnded whether the song being replaced ran to its end, as
     *   opposed to being skipped past. Only an ended song is a listen.
     * @param alreadyAudible whether the track was already sounding when it
     *   became current, which is only true of a crossfade handoff.
     */
    /**
     * Runs one of this service's own bookkeeping steps, and keeps a failure
     * in it from taking the process down.
     *
     * The steps are the app's own work — scrobbling, the history, the cache,
     * the loudness, the party — and they run inside Media3's event dispatch,
     * which is the one place a throw is not survivable: it leaves as an
     * uncaught exception on the main thread, the process dies, and the queue
     * is lost with it. The music is still loaded, the listener's next track
     * is still queued, and nothing says why the app went away.
     *
     * A half-finished bookkeeping step is recoverable. A dead process is not,
     * and a crash at the end of a song is the one crash nobody can reproduce
     * on demand — so the failure is logged with the track it happened on and
     * the session carries on.
     */
    private inline fun guardPlaybackStep(what: String, mediaId: String?, block: () -> Unit) {
        try {
            block()
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            TrackLog.e("BitChord", "$what failed", t, mediaId)
        }
    }

    /**
     * A track became current, and everything the app books against that.
     *
     * Wrapped in [guardPlaybackStep]: see there for why a throw in here used
     * to cost the listener the whole app.
     */
    private fun onTrackBecameCurrent(
        mediaItem: MediaItem?,
        previousEnded: Boolean,
        reason: Int,
        alreadyAudible: Boolean = false,
    ) = guardPlaybackStep("track became current", mediaItem?.mediaId) {
        runTrackBecameCurrent(mediaItem, previousEnded, reason, alreadyAudible)
    }

    private fun runTrackBecameCurrent(
        mediaItem: MediaItem?,
        previousEnded: Boolean,
        reason: Int,
        alreadyAudible: Boolean,
    ) {
        val exoPlayer = player ?: return
        currentAudioInputFormat = null
        NerdStats.onTrackTransition()
        AudioOutputStatus.onTrackTransition()
        // The entry this track is read from now counts as played — the only
        // kind the Cached songs folder lists. See [AudioCache.Origin].
        mediaItem?.let { AudioCache.notePlayed(it.toSong(), it.localConfiguration?.uri) }
        scheduleForeignCachePurge()
        mediaItem?.mediaId?.let { id ->
            resolveLocalBitrate(id, mediaItem)
        }

        // A crossfade handoff never fires [formatListener] for the entering
        // track — [CrossfadeController] starts its decoder during ARMING,
        // while the listener is still on the outgoing player, and it isn't
        // reattached until this handoff, by which point the format has
        // already been reported once and won't be again. The claim from
        // source resolution stands in until the decoder itself confirms or
        // corrects it — see [formatListener]'s onAudioInputFormatChanged.
        activeTrackIsDolbyAtmos = NerdStats.declaredFormat(mediaItem?.mediaId)?.isDolbyAtmos == true
        applySpatialAudioEnabled()
        applySimulatedAtmosEnabled()
        // The same claim, published for the screen to read — see
        // [publishClaimedFormat].
        publishClaimedFormat(mediaItem?.mediaId)

        // A genuinely different track, so the gain is re-read for it. A
        // quality upgrade never reaches here — it returns early in
        // [Player.Listener.onMediaItemTransition] via [swappingMediaId] — which
        // is precisely what carries the applied gain across the swap.
        setupLoudness(mediaItem?.mediaId)
        scheduleLoudnessRetry(mediaItem?.mediaId)

        // Keep a real, bounded history in the player rather than merely hiding
        // old rows in Compose. MediaController mirrors the playlist across the
        // session boundary, persistence snapshots it, and crossfade duplicates
        // it onto the standby player, so letting completed entries accumulate
        // made every one of those paths progressively more expensive.
        val expiredHistory = queueHistoryTrimCount(exoPlayer.currentMediaItemIndex)
        if (expiredHistory > 0) {
            if (exoPlayer.repeatMode == Player.REPEAT_MODE_ALL) {
                // Repeat-all still means the whole queue. Rotate history that
                // has fallen out of the visible 25-song window to the end
                // instead of deleting it; it becomes upcoming again in the
                // same order and the loop can continue indefinitely.
                //
                // One range move, not one move per row: each move is its own
                // PLAYLIST_CHANGED, and every one of those ran the timeline
                // listener (queue snapshot, layouts, cast) and pushed a new
                // timeline to every controller, on the main looper at the
                // moment the track starts. Jumping deep into a long repeat-all
                // queue made hundreds of them. The resulting order is the same.
                exoPlayer.moveMediaItems(
                    0,
                    expiredHistory,
                    exoPlayer.mediaItemCount - expiredHistory,
                )
            } else {
                exoPlayer.removeMediaItems(0, expiredHistory)
            }
        }
        // A *different* track is a clean slate for [recoverFrom], and so is the
        // same track becoming current for any reason other than that method's
        // own retry. The distinction is the whole of the reported loading loop.
        //
        // This was an unconditional clear, on the reasoning that the count exists
        // to stop one broken stream looping rather than to hold a grudge for the
        // session — and that reasoning is right about the listener pressing play
        // again, which is why it is kept below. What it missed is that "a track
        // became current" is not the same event as "something other than the
        // retry happened": ExoPlayer fires a transition for PLAYLIST_CHANGED and
        // for SEEK, and [recoverFrom]'s recovery *is* a seek — so the counter was
        // reset by the very retries it was counting. The report shows four resets
        // in 2m41s, each followed by a fresh "attempt 1", eight failures against
        // a budget of two, and roughly twenty-seven full resolve walks for one
        // unplayable track. [retryingMediaId] is the one case that must not
        // reset; everything else still does.
        val becameCurrent = mediaItem?.mediaId
        if (becameCurrent == null || becameCurrent != retryingMediaId) {
            recoveries.clear()
        }
        retryingMediaId = null

        // Where the wait starts, for the log in onIsPlayingChanged — unless
        // there was no wait. A crossfaded track has been audible for as long as
        // it has been current, so `onIsPlayingChanged` will never fire for it
        // and an armed timer would sit there until some unrelated buffering
        // blip tripped it, reporting a wait of seconds for a track that started
        // instantly. Measured one at 16871ms.
        trackSelectedAt = if (alreadyAudible) null else SystemClock.elapsedRealtime()
        if (alreadyAudible) {
            TrackLog.d(
                "BitChord",
                "TIMING first audio: 0ms, the crossfade covered it",
                about = mediaItem?.mediaId,
            )
            // The other way a track becomes audible. `onIsPlayingChanged` never
            // fires across a crossfade handoff — the incoming track has been
            // sounding since before it was current — so without this a blended
            // advance would leave every track looking like it never started.
            audibleMediaId = mediaItem?.mediaId
            consecutiveErrorSkips = 0
        }
        // And the same instant on the wall clock, which is the one
        // logcat stamps its lines with — see [TrackLog].
        mediaItem?.mediaId?.let(TrackLog::onTrackStarted)
        // A play beginning is what ends the last one's upgrade verdict. Here
        // rather than in [QualityUpgrade.forget] because that runs on the
        // failure and rollback paths, where a previous "no" is exactly what
        // should be kept.
        mediaItem?.mediaId?.let {
            QualityUpgrade.onPlaybackStarted(
                it,
                mediaItem.localConfiguration?.uri?.let(QualityUpgrade::cacheTag),
            )
        }
        TrackLog.d(
            "BitChord",
            "TIMING track selected: ${mediaItem?.mediaId} (reason=$reason)",
            about = mediaItem?.mediaId,
        )

        // currentPosition already belongs to the new item by now, so
        // the outgoing track is closed out on the last sampled value.
        PlaybackTracker.onTrackChanged(lastPositionSeconds)
        lastPositionSeconds = 0

        // Scrobbling: stop old song, start new song
        scrobbleManager?.onSongStop()
        // And the local record, which needs the transition even when the track
        // id doesn't change: repeat-one plays the same song again, and without
        // this the second play through is a continuation of the first and is
        // never counted.
        ListeningRecorder.onStopped()
        val newSong = mediaItem?.toSong()
        val durationMs = exoPlayer.duration.takeIf { it > 0 }
        if (exoPlayer.isPlaying) {
            scrobbleManager?.onSongStart(newSong, durationMs)
        }

        // ListenBrainz: submit finished for old song, playing_now for new song.
        // The finished listen only counts when the track actually ended —
        // an auto-advance, a repeat, or a crossfade at the very end. A
        // manual skip (SEEK) means the song wasn't listened to, so it must
        // not be scrobbled.
        val ended = previousEnded
        val prevSong = listenBrainzSong
        val prevStart = listenBrainzStartMs
        if (prevSong != null && ended && prevStart > 0L) {
            submitListenBrainzFinished(prevSong, prevStart, listenBrainzDurationMs)
        }
        listenBrainzSong = newSong
        listenBrainzStartMs = if (exoPlayer.isPlaying) System.currentTimeMillis() else 0L
        listenBrainzDurationMs = durationMs
        if (newSong != null && exoPlayer.isPlaying) {
            submitListenBrainzPlayingNow(newSong, 0L, durationMs)
        }

        // The renderer is still configured for the track that just ended at
        // this point. Clear its measurements before Discord takes its snapshot
        // too, otherwise a new lossy track briefly inherits the previous
        // track's Lossless/Atmos line and that stale network push can win the
        // race against the decoder's correction.
        NerdStats.current.value = null

        // Discord: the whole of "live updating" for a card whose bar Discord
        // draws itself. Only a track change needs a new presence; the countdown
        // in between is Discord's own arithmetic.
        if (exoPlayer.isPlaying) pushDiscordPresence(exoPlayer)

        // "Sleep after this song": the queue moving on by itself is the
        // moment the track the user meant has finished. REPEAT counts
        // too, or the timer would never fire with repeat-one on.
        if (ended && SleepTimer.afterTrack.value) {
            exoPlayer.pause()
            SleepTimer.cancel()
        }
        if (exoPlayer.isPlaying) registerCurrentPlay()
        savePlaybackState(exoPlayer)
        prefetchAround(exoPlayer)
        // The second look belongs to the track it was started for; the
        // queue moving on ends it — unless it is already proving what it
        // found, see [cancelStaleUpgradeJob] — and starts the new
        // track's own, which nothing else here would. The
        // track arriving has usually been resolved already, by
        // ExoPlayer preparing the next item while this one played, so
        // it is pending by now; the ones that aren't are picked up by
        // the sampler in [reportProgress].
        cancelStaleUpgradeJob()
        lookForBetterCopy(exoPlayer)
        // Covers crossfades too: a blended advance never reaches
        // onMediaItemTransition, and [adoptPlayer] calls this handler by hand.
        publishWidgetState()
        loadLyricsForCurrentTrack()
        if (exoPlayer.isPlaying) startLyricsTicker()
    }

    /** The background hunt for a better copy of whatever is playing. */
    private var upgradeJob: Job? = null

    /** Which track [upgradeJob] is hunting for — see [lookForBetterCopy]. */
    private var upgradeFor: String? = null

    /**
     * Nothing is upgraded in offline mode. Every catalogue the second look
     * asks is on the other side of a connection that is not there, so the
     * hunt cannot answer — it can only time out into silence, or worse,
     * arrive *after* the connection returns and swap the track that is
     * audible by then for one that was asked for in a different world.
     * [applyOfflineFilesToQueue] has already moved the queue onto its
     * files; the upgrade question reopens with the stream.
     */
    private fun offlineBlocksUpgrades(): Boolean {
        if (!AppSettings.effectiveOffline.value) return false
        TrackLog.d("BitChord", "offline mode: skipping the second look")
        return true
    }

    /**
     * Ends [upgradeJob] because the queue has moved on — unless it has already
     * found a stream and is proving it.
     *
     * By the audition everything expensive is spent: the catalogue walk, the
     * stream lookup, and the replacement's first megabytes on disk. [swapIn]
     * knows what to do when the listener skips out from under it — see the
     * `now == null` branch there, which parks the proof with
     * [QualityUpgrade.shelve] so coming back costs nothing — and cancelling the
     * coroutine is what stopped it ever reaching that. Measured on a skip 66ms
     * into an audition: the FLAC was found, the fetch was cancelled mid-flight,
     * and the track played its 320kbps copy for the rest of the session with a
     * plain "High quality" badge over it, because [QualityUpgrade.lookAgain]
     * records a search as answered the moment it has a candidate and only
     * [QualityUpgrade.shelve] takes that back.
     *
     * A job still searching has nothing yet worth keeping, and is still cut
     * short — that is the whole of what this used to do unconditionally.
     */
    private fun cancelStaleUpgradeJob() {
        if (QualityUpgrade.isAuditioning(upgradeFor)) return
        upgradeJob?.cancel()
    }

    /**
     * How many times each track has been picked up off the floor, so a stream
     * that fails the same way every time stops rather than loops. Reset when
     * the queue genuinely moves on, not when a track merely re-prepares.
     */
    private val recoveries = mutableMapOf<String, Int>()

    /**
     * The formats whose platform decoder was lost and are handed to the bundled
     * FFmpeg from the next attempt on.
     *
     * The platform's decoders are a shared, finite resource, and they are taken
     * away: the analyser decoding the track the player is playing asks the
     * codec service for the same decoder, and on a device whose service allows
     * one instance at a time the second one takes the resources from the
     * first. The player is then left with
     * `ERROR_CODE_DECODING_RESOURCES_RECLAIMED` — a track that stops and
     * starts again, three times, before it plays at all.
     *
     * The bytes are never the problem in that case, so the fix is a different
     * decoder rather than a different stream: the bundled FFmpeg takes the
     * format, exactly as it takes ALAC. Once it has, the platform's decoder is
     * the analyser's alone and the two stop fighting over it.
     *
     * MP3 does not wait for that: it is handed over from the start, because the
     * analyser measures podcasts — which are MP3 — off the same codec, and
     * because a crossfade runs two players at once, which is two decoders of
     * the same format by design. See the renderer factory.
     */
    private val ffmpegDecoderMimes = ConcurrentHashMap.newKeySet<String>()

    /**
     * The track [recoverFrom] is about to seek-and-prepare, so that the
     * transition its own retry may fire can be told from the queue moving on or
     * the listener asking again — see [onTrackBecameCurrent]. Cleared by the
     * transition it describes, the same way [swappingMediaId] is.
     */
    private var retryingMediaId: String? = null

    /**
     * Media3's retry budget, with one thing added: a load error that cannot
     * succeed on a second attempt does not get one.
     *
     * There was no policy here at all, which meant
     * [DefaultLoadErrorHandlingPolicy] — three tries at a 1s/2s/3s backoff,
     * against *any* IOException. Stacked on top of this service's own
     * [MAX_RECOVERIES] counter and read-ahead's independent resolves, that is
     * where the "infinite loading" came from: the app logged
     * "leaving it alone" after its third attempt, and then Media3 quietly
     * started a fourth on its own schedule — visible in the report as a full
     * resolve walk beginning with no track selection before it, forty seconds
     * after the app had given up. Nothing in the log named it, because nothing
     * in the app had asked for it.
     *
     * Only [StreamResolver.PermanentlyUnplayableException] is refused, and it is
     * refused rather than delayed because the resolver has already established
     * the answer cannot change — it is the type it uses to say exactly that.
     * Everything else keeps the default behaviour, which is right: a shaped
     * response or a dropped connection is worth another go.
     */
    private class PermanentAwareLoadErrorPolicy : DefaultLoadErrorHandlingPolicy() {
        override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
            if (isPermanent(loadErrorInfo.exception)) return C.TIME_UNSET
            return super.getRetryDelayMsFor(loadErrorInfo)
        }

        private fun isPermanent(error: Throwable?): Boolean {
            var cause = error
            var depth = 0
            while (cause != null && depth++ < CAUSE_DEPTH) {
                if (cause is StreamResolver.PermanentlyUnplayableException) return true
                cause = cause.cause?.takeIf { it !== cause }
            }
            return false
        }

        private companion object {
            /** Media3 and the coroutine machinery both wrap; nothing nests deeper than this. */
            const val CAUSE_DEPTH = 8
        }
    }

    /** Counts every byte a player reads, cache or network, progressive or DASH. */
    private class CountingBandwidthMeter(private val delegate: BandwidthMeter) : BandwidthMeter by delegate {
        val bytes = AtomicLong()

        private val counter = object : TransferListener {
            override fun onTransferInitializing(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {
                delegate.transferListener?.onTransferInitializing(source, dataSpec, isNetwork)
            }

            override fun onTransferStart(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {
                delegate.transferListener?.onTransferStart(source, dataSpec, isNetwork)
            }

            override fun onBytesTransferred(
                source: DataSource,
                dataSpec: DataSpec,
                isNetwork: Boolean,
                bytesTransferred: Int,
            ) {
                bytes.addAndGet(bytesTransferred.toLong())
                delegate.transferListener?.onBytesTransferred(source, dataSpec, isNetwork, bytesTransferred)
            }

            override fun onTransferEnd(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {
                delegate.transferListener?.onTransferEnd(source, dataSpec, isNetwork)
            }
        }

        override fun getTransferListener(): TransferListener = counter
    }

    /**
     * What to tell the listener when the source serving [uri] could not answer
     * because its signed session is not in order, or null when there is
     * nothing to say.
     *
     * The extension is found through the source the track was queued from: the
     * URI names the config, the config names the package, and the package
     * knows whether its session is in order. An addon or a built-in source has
     * no package behind it, and says nothing.
     */
    private fun verificationAdviceFor(uri: Uri?): String? {
        val configId = uri?.getQueryParameter("s") ?: return null
        val config = SourceRegistry.config(configId) ?: return null
        val extensionId = SflxHost.extensionIdOf(config.baseUrl) ?: return null
        return SflxCatalog.host?.verificationAdvice(extensionId)
    }

    /**
     * Puts a track that died mid-read back on its feet.
     *
     * Two things get thrown away before trying again, because both have been
     * seen to be the actual fault and neither is visible from the exception:
     *
     *  - The cached bytes. An entry filled from two different files reads
     *    fine until playback reaches the seam and then throws forever, and no
     *    number of retries against the same entry will do anything else.
     *  - The choice of who serves the track. If the source that was picked is
     *    the one handing over something unreadable, resolving again from
     *    scratch is the only way to land anywhere else.
     *
     * The position is kept: this should look like a hiccup, not like the song
     * starting over.
     */
    private fun recoverFrom(error: PlaybackException, player: ExoPlayer) {
        val item = player.currentMediaItem ?: return
        val mediaId = item.mediaId
        val uri = item.localConfiguration?.uri
        val position = player.currentPosition.coerceAtLeast(0L)
        val attempts = recoveries.getOrDefault(mediaId, 0) + 1
        recoveries[mediaId] = attempts
        TrackLog.w(
            "BitChord",
            "playback failed for $mediaId at ${position}ms (${error.errorCodeName}), attempt $attempts",
            error,
            about = mediaId,
        )
        if (activeTrackIsDolbyAtmos) {
            // A failure here is the other end of the [ATMOS] line in
            // [formatListener]: the stream was recognised and handed to a
            // decoder, and the decoder did not carry it. Name it before the
            // recovery below rewrites the badge for a different stream.
            TrackLog.w(
                "ATMOS",
                "$mediaId failed while decoding the Dolby stream (${error.errorCodeName}); recovering",
                about = mediaId,
            )
        }
        // The source that was serving this track could not answer because its
        // signed session is not in order, and the listener is the only one who
        // can put that right.
        //
        // Said once per track: the advice is a fact about the extension rather
        // than about this attempt, so repeating it on every retry would be
        // noise, and the recovery below may well succeed on a different source
        // — in which case the listener has been told something that is still
        // true and still worth knowing.
        if (attempts == 1) {
            verificationAdviceFor(uri)?.let { advice ->
                TrackLog.w("BitChord", advice, about = mediaId)
                announce(advice)
            }
        }
        // A decoder that was taken away is not a broken stream.
        //
        // The platform's decoders are a shared resource and they are taken: the
        // analyser decoding the track the player is playing asks the codec
        // service for the same decoder, and on a device whose service allows
        // one instance at a time the second one takes the resources from the
        // first. The player is left with
        // `ERROR_CODE_DECODING_RESOURCES_RECLAIMED`, and the episode stops and
        // starts again — three attempts, and the track that finally plays is
        // the one the analyser was measuring.
        //
        // The bytes are fine. The decoder is not there any more. So the fix is
        // a different decoder rather than a different stream: the bundled
        // FFmpeg takes the format, the analyser is told to give the codec
        // back, and the track plays on from where it stopped.
        //
        // Ahead of the ladder below, because that ladder throws the bytes away
        // and asks the sources again — which is the right answer for a stream
        // that is broken and the wrong one for a stream that is fine.
        if (retryWithBundledDecoder(player, mediaId, position, error)) return
        // A local file that is not there is the one failure retrying cannot
        // touch, and the only one where the fix is to stop asking for the file.
        //
        // Everything below this point recovers a *stream*: it discards cached
        // bytes, releases the choice of who serves the track, and prepares the
        // same item again. Against `file:///…/Drake - Janice STFU.m4a` that is
        // all wasted — the uri is baked into the item already in the timeline,
        // so `prepare()` reopens the identical dead path and fails identically.
        // Observed as eight `ERROR_CODE_IO_FILE_NOT_FOUND`s in three seconds
        // against a download whose file had been deleted from a file manager,
        // ending in a track that simply refused to play.
        //
        // Rebuilding the item without its local uri is what turns that into a
        // stream, and dropping the record is what stops the next play walking
        // into the same hole. Deliberately ahead of the verdict and the attempt
        // budget below: this is not an attempt spent, it is a different source.
        if (error.errorCode == PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND &&
            restreamMissingLocalFile(player, item, uri, position)
        ) {
            return
        }
        // Offline, and there is no file behind this track: every rung of the
        // ladder below is a network lookup that cannot answer, and paying the
        // attempt budget to learn that once per song is what turned a
        // dropped connection into a queue that walks itself to a stop. A
        // downloaded track does not come down this branch — it is rescued by
        // [fallbackOnlineStreamToFile] after its stream fails — so by here the
        // verdict "not playable while offline" is already certain.
        //
        // Deliberately not run through [skipReason]: the consecutive-skip
        // floor exists to stop an offline queue from walking to its end
        // [MAX_CONSECUTIVE_SKIPS] songs deep when every failure looks like a
        // broken track. Offline skips are not failures and not guesses — the
        // connection, not the song, is the reason — so they neither spend the
        // floor nor trigger its stop. [skipPastUnplayable] still leaves the
        // item in place, and stops on the last one.
        if (AppSettings.effectiveOffline.value && Downloads.verifiedSavedUri(mediaId) == null) {
            TrackLog.d(
                "BitChord",
                "$mediaId has no downloaded copy while offline; moving down the queue",
                about = mediaId,
            )
            scope.launch(TrackLog.about(mediaId)) {
                withContext(Dispatchers.Main) {
                    skipPastUnplayable(mediaId, "offline — not downloaded")
                }
            }
            return
        }
        // A manifest read as audio is not a broken stream, and everything below
        // this line would treat it as one. Ahead of the verdict and the attempt
        // budget for the same reason as the local-file case above: this is not
        // an attempt spent on the same stream, it is the same stream opened
        // correctly for the first time.
        //
        // Ahead of the substitute fallback below as well, and that ordering is
        // the whole point. An addon's DASH/HLS rendition is served through a
        // progressive source until its type is declared, so its *first* open
        // fails as unreadable audio — and a module substitution is exactly the
        // sort of item that fallback exists for. It used to run first, so the
        // stream was rebuilt as YouTube before this could reopen it: a working
        // Atmos (or Hi-Res FLAC) rendition was never tried with the right
        // source, and on a track started from YouTube the listener got Opus
        // with no Atmos badge instead. [replayAsManifest] reopens the one
        // stream that has not actually failed yet; if it is not a manifest, or
        // is already declared and still unreadable, it returns false and the
        // substitute fallback below proceeds as before.
        if (error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED &&
            replayAsManifest(player, item, uri, position)
        ) {
            return
        }
        // An addon/JioSaavn stream gets one chance. If it fails after selection,
        // retrying the ordinary item only lets the same deterministic lookup win
        // again. Rebuild it as an explicit YouTube request instead. This also
        // clears a DASH/HLS MIME left on an upgraded item, which otherwise makes
        // Media3 parse YouTube's WebM bytes as a manifest forever.
        if (fallbackFailedAlternativeToYouTube(item, uri, position, error)) return
        // Giving up on the *retry*, not on everything below it.
        //
        // A track that has exhausted its attempts is not finished with.
        // [recoveries] is cleared the moment any track becomes current, so the
        // listener who presses play again gets a fresh count — and used to get,
        // along with it, the exact URL that had just failed three times.
        // [StreamChoice] outlives this method by [StreamChoice.TTL_MS], and the
        // resolving factory reads it *before* it resolves anything, so the
        // replay failed instantly and in silence: no resolve logged, no lookup
        // attempted, and none of the refusals recorded below ever consulted,
        // because reaching them means getting as far as resolving. Fifteen
        // minutes of a track that cannot be played and does not even try, which
        // to the listener is a track that is permanently broken. Reported as
        // "sometimes songs don't play even if I've played it before", and the
        // 1.4 log of one shows it exactly — a selection, five seconds, a 404,
        // and not one resolver line in between.
        //
        // So everything from here to the discard runs either way, and only the
        // seek-and-prepare at the end is skipped.
        //
        // A verdict counts as exhausting the attempts immediately. The resolver
        // only throws [StreamResolver.PermanentlyUnplayableException] once it has
        // established that no client, no session and no extraction can serve the
        // track, so the two further attempts this would otherwise spend are two
        // more full walks for an answer already in hand — and in the report they
        // were exactly that, at roughly seventeen youtubei requests each.
        val verdict = permanentReason(error)
        val givingUp = verdict != null || attempts > MAX_RECOVERIES
        // A track that has never made a sound has *failed to start*, whatever
        // the error was, and the queue should move past it once the attempts are
        // spent — see [skipReason]. Read here rather than after the delay below,
        // because the seek-and-prepare of an unrelated recovery could move the
        // player on in between.
        val neverStarted = audibleMediaId != mediaId
        if (verdict != null) {
            TrackLog.w("BitChord", "$mediaId cannot be played: $verdict", about = mediaId)
        } else if (givingUp) {
            TrackLog.w("BitChord", "$mediaId has failed $attempts times; leaving it alone", about = mediaId)
        }
        // The upgraded rendition goes with the cache entry it lived in, so the
        // marker on the URI would otherwise point at nothing.
        QualityUpgrade.forget(mediaId)
        // A track that died on an upgraded URI died on the *upgrade*, and it
        // must not be offered that same swap again the moment it recovers.
        // Left unrecorded, the second look starts over on the retry, finds the
        // same FLAC at the same dead URL, cuts the audio for it again, and
        // fails again — twice more before [MAX_RECOVERIES] stops it. Observed
        // on a Tidal URL answering ERROR_CODE_IO_BAD_HTTP_STATUS.
        //
        // This is also the other half of what [StreamChoice.isSubstitute]
        // cannot see below: a track that started on YouTube and swapped to a
        // module mid-song (see [QualityUpgrade]) was remembered by
        // [StreamChoice] as an *un*substituted YouTube choice — the swap
        // never went through [StreamChoice.remember] at all — so a die on
        // this URI is invisible to the `isSubstitute` check even though it is
        // exactly the same failure: a module handed over a URL it cannot
        // actually serve. Left as it was, [resolveWithModulePriority] — the
        // only place that reads [StreamChoice.substitutesRefused] — kept
        // racing the same broken module on every single retry, because
        // nothing had ever told it to stop. Observed on a Tidal DASH manifest
        // that came back malformed 23 times in two minutes, once for every
        // tap of the play button.
        val diedOnModuleStream = uri?.let(QualityUpgrade::cacheTag)
            ?.let { it == "hifi" || it.startsWith("hifi-") } == true
        if (diedOnModuleStream) {
            QualityUpgrade.refuseUpgrades(mediaId)
        }
        // Whatever failed took its claimed format with it. The stream that
        // recovers is a different one and has not promised anything yet, so
        // leaving the old claim behind is how a badge earned by a FLAC ends up
        // sitting over the Opus that replaced it.
        NerdStats.clearDeclared(mediaId)
        // A track that died on a substituted stream died on the *substitution*,
        // and the retry must not be free to make the same one again. The lookup
        // behind it is deterministic and, by the second attempt, cached — so it
        // wins the race against YouTube by the same margin it won it the first
        // time and hands back the identical dead URL, until [MAX_RECOVERIES]
        // stops trying. That is a track that never plays at all while a working
        // YouTube URL sits in [StreamResolver]'s cache, resolved and unused.
        // The same reasoning as [QualityUpgrade.refuseUpgrades] above, for the
        // substitution that happens *before* the first note rather than after.
        // Read before the forget below, which is what clears the evidence.
        //
        // The media id, not the `v` parameter: a source-backed track's URI
        // has no `v`, so its pin was never cleared here and a track that died
        // on a substituted stream kept being served the same dead URL for the
        // whole of the pin's life.
        uri?.let { mediaIdIn(it) }
            ?.takeIf { diedOnModuleStream || StreamChoice.isSubstitute(it) }
            ?.let { videoId ->
                StreamChoice.refuseSubstitutes(videoId)
                TrackLog.w(
                    "BitChord",
                    "$videoId broke on a substituted stream; YouTube serves it for now",
                    about = mediaId,
                )
                // And no swapping back to it mid-song either: the second look asks
                // the same catalogues the same question and would cut the audio that
                // just recovered to land on the same refusal.
                QualityUpgrade.refuseUpgrades(videoId)
            }
        uri?.let { mediaIdIn(it) }?.let(StreamChoice::forget)
        // Read now, not after the delay: it describes the failure, and the
        // connection may be back by then.
        val networkFault = isNetworkFault(error)
        scope.launch(TrackLog.about(mediaId)) {
            // Long enough for the released source to let go of the cache keys
            // about to be removed, short enough to read as a stutter.
            delay(RECOVERY_DELAY_MS)
            uri?.let { withContext(Dispatchers.IO) { AudioCache.discard(it, keepComplete = networkFault) } }
            // The bytes go even when nothing is going to be prepared after
            // them. A half-filled entry whose owner has just been forgotten is
            // the seam this file's [StreamChoice] note is about: the next play
            // resolves freely, lands on a different source, and streams it into
            // the middle of the last one. Releasing the choice without dropping
            // the bytes would trade one stuck track for a corrupt one.
            if (givingUp) {
                // A track nobody can play must not leave the player parked in
                // IDLE on it. Nothing else in this service calls prepare() again,
                // so before this the queue simply stopped: the notification kept
                // showing the song, the play button kept doing nothing, and from
                // the outside that is indistinguishable from a hung app — which
                // is what the report describes and what "it was stuck on my
                // phone too" means. Moving on is the only honest answer.
                skipReason(verdict, error, neverStarted, attempts)?.let { reason ->
                    withContext(Dispatchers.Main) { skipPastUnplayable(mediaId, reason) }
                }
                return@launch
            }
            withContext(Dispatchers.Main) {
                val player = this@PlaybackService.player ?: return@withContext
                if (player.currentMediaItem?.mediaId != mediaId) return@withContext
                TrackLog.d("BitChord", "retrying $mediaId from ${position}ms")
                // First failure only: a downloaded track that was playing as
                // a stream gets its file before the same dead URL is retried.
                if (attempts == 1 && fallbackOnlineStreamToFile(player, mediaId, position)) return@withContext
                // Claimed before the seek, so the transition it may fire is
                // recognised as this retry rather than read as a fresh start and
                // handed a fresh attempt budget.
                retryingMediaId = mediaId
                player.seekTo(player.currentMediaItemIndex, position)
                player.prepare()
            }
        }
    }

    /**
     * Hands a format whose platform decoder was lost to the bundled FFmpeg,
     * and puts the track back on the air.
     *
     * Returns true when it has taken the recovery over — the caller must then
     * not run the ordinary ladder, which throws the bytes away and asks the
     * sources again.
     *
     * The analyser is the other half of this. It has a decoder of its own,
     * decoding the very track the player is playing, and it is what took the
     * player's decoder away. It is told to stand down at once, so the attempt
     * below has the codec to itself; and from then on the two use different
     * decoders, so it cannot happen again.
     */
    private fun retryWithBundledDecoder(
        player: ExoPlayer,
        mediaId: String,
        position: Long,
        error: PlaybackException,
    ): Boolean {
        if (!isDecoderFailure(error)) return false
        // The analyser is told first, and every time: even when the format
        // cannot be handed to the FFmpeg, the codec the player lost is the one
        // the analyser is holding.
        trackAnalyzer.yieldDecoderToPlayer()
        // Only the reclaimed case is a decoder problem. A plain decoding
        // failure is the decoder refusing the bytes it was given, and the
        // right answer to that is the ordinary ladder below: throw the bytes
        // away and fetch them again.
        if (error.errorCode != PlaybackException.ERROR_CODE_DECODING_RESOURCES_RECLAIMED) return false
        val mime = player.audioFormat?.sampleMimeType
            ?: player.currentTracks.groups
                .asSequence()
                .flatMap { group -> (0 until group.length).asSequence().map { group.getTrackFormat(it) } }
                .firstOrNull { it.sampleMimeType != null }
                ?.sampleMimeType
            ?: return false
        if (!bundledFfmpegDecodes(mime)) return false
        // Already handed over and it still failed: the format is on the
        // bundled FFmpeg now, so this is not about the decoder any more. The
        // ordinary ladder answers that — it throws the bytes away and asks the
        // sources again.
        if (!ffmpegDecoderMimes.add(mime)) return false
        TrackLog.w(
            "BitChord",
            "$mediaId lost the platform decoder for $mime (${error.errorCodeName}); " +
                "the bundled FFmpeg takes it from here",
            about = mediaId,
        )
        scope.launch(TrackLog.about(mediaId)) {
            delay(RECOVERY_DELAY_MS)
            withContext(Dispatchers.Main) {
                val live = this@PlaybackService.player ?: return@withContext
                if (live.currentMediaItem?.mediaId != mediaId) return@withContext
                // Claimed before the rebuild, so the transition it fires is
                // recognised as this retry rather than read as a fresh start.
                retryingMediaId = mediaId
                rebuildPlayersForDecoder(mime)
                val rebuilt = this@PlaybackService.player ?: return@withContext
                if (rebuilt.currentMediaItem?.mediaId != mediaId) return@withContext
                // The rebuild carries the position across, but the failure's
                // own position is the one to resume from: the player may have
                // moved on while it was failing.
                rebuilt.seekTo(rebuilt.currentMediaItemIndex, position)
                rebuilt.prepare()
            }
        }
        return true
    }

    /**
     * Whether [error] is the platform's decoder failing rather than the stream
     * being broken.
     *
     * Both are decoding failures and neither is a network one: the resources
     * being reclaimed is the codec service handing the decoder to somebody
     * else, and a plain decoding failure is the decoder refusing the bytes it
     * was given. The bytes are worth another decoder in either case.
     */
    private fun isDecoderFailure(error: PlaybackException): Boolean =
        error.errorCode == PlaybackException.ERROR_CODE_DECODING_RESOURCES_RECLAIMED ||
            error.errorCode == PlaybackException.ERROR_CODE_DECODING_FAILED

    /**
     * Whether [error] was the connection's fault rather than the bytes': the
     * network failed or timed out, a URL had expired, or there was no
     * connection to begin with. Such a failure says nothing against what is
     * cached, so recovery keeps every complete entry — see [AudioCache.discard].
     */
    private fun isNetworkFault(error: PlaybackException): Boolean =
        error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
            error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ||
            error.errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS ||
            AudioCache.isOffline()

    /**
     * Replaces a failed addon/JioSaavn/quality-upgrade rendition with YouTube
     * audio and never offers the failed source again during this playback.
     */
    private fun fallbackFailedAlternativeToYouTube(
        item: MediaItem,
        uri: Uri?,
        position: Long,
        error: PlaybackException,
    ): Boolean {
        val playbackUri = uri ?: return false
        // The escape hatch this function builds is an explicit YouTube item.
        // With YouTube switched off there is no escape to build: the ordinary
        // recovery below asks the remaining sources again, which is the only
        // thing the switch leaves available.
        if (!SourceRegistry.youtubeEnabled()) return false
        val videoId = playbackUri.getQueryParameter("v")
        val substituted = videoId?.let(StreamChoice::isSubstitute) == true
        if (!PlaybackFallback.isAlternative(playbackUri.toString(), substituted)) return false
        val fallback = item.toYouTubeFallbackMediaItem() ?: return false
        val mediaId = item.mediaId

        QualityUpgrade.forget(mediaId)
        QualityUpgrade.refuseUpgrades(mediaId)
        videoId?.let {
            StreamChoice.refuseSubstitutes(it)
            StreamChoice.forget(it)
        }
        NerdStats.clearDeclared(mediaId)
        recoveries.remove(mediaId)
        TrackLog.w(
            "BitChord",
            "$mediaId failed on a higher-quality source; falling back to YouTube audio",
            about = mediaId,
        )

        val networkFault = isNetworkFault(error)
        scope.launch(TrackLog.about(mediaId)) {
            delay(RECOVERY_DELAY_MS)
            withContext(Dispatchers.IO) { AudioCache.discard(playbackUri, keepComplete = networkFault) }
            withContext(Dispatchers.Main) {
                val live = this@PlaybackService.player ?: return@withContext
                if (live.currentMediaItem?.mediaId != mediaId) return@withContext
                swappingMediaId = mediaId
                live.replaceMediaItem(live.currentMediaItemIndex, fallback)
                live.seekTo(live.currentMediaItemIndex, position)
                live.prepare()
            }
        }
        return true
    }

    /**
     * Swaps a track whose stream failed back onto its downloaded file, in
     * place and at the same position.
     *
     * The mirror of [restreamMissingLocalFile], and rare now: a downloaded
     * track is *built* as its file ([preferLocalFile]), so the only tracks
     * reaching here are ones queued before their download finished, or being
     * streamed from a source because a lossless copy was found for them. A
     * stream that dies must not strand a track whose file is sitting on disk
     * in either case. First failure only — a file that itself fails goes
     * through [restreamMissingLocalFile] and the ordinary retry budget from
     * there, so the two can never ping-pong.
     */
    private fun fallbackOnlineStreamToFile(player: ExoPlayer, mediaId: String, position: Long): Boolean {
        val index = player.currentMediaItemIndex
        val current = player.currentMediaItem ?: return false
        if (current.mediaId != mediaId) return false
        val scheme = current.localConfiguration?.uri?.scheme
        if (scheme == "file" || scheme == "content") return false
        if (Downloads.verifiedSavedUri(mediaId) == null) return false
        // Built from the item's own song with nothing stripped, so that a track
        // which had been streamed from a source — its item a marked
        // `bitchord://` uri — comes out as the file it was saved as.
        val fileItem = current.toSong().toMediaItem()
        val fileScheme = fileItem.localConfiguration?.uri?.scheme
        if (fileScheme != "file" && fileScheme != "content") return false
        TrackLog.w(
            "BitChord",
            "$mediaId stream failed while the file is on disk; playing the file",
            about = mediaId,
        )
        swappingMediaId = mediaId
        player.replaceMediaItem(index, fileItem)
        player.seekTo(index, position)
        player.prepare()
        return true
    }

    /**
     * Swaps a track whose downloaded file has gone missing back onto a stream,
     * in place and at the same position.
     *
     * The file was downloaded and then deleted from under the app — a file
     * manager, a cleaner, a wiped SD card — leaving [Downloads]' record pointing
     * at nothing. [Song.toMediaItem] checks that record before it builds an
     * item, but only at build time: an item already sitting in the timeline was
     * built when the file was still there can retain that stale URI while it
     * waits in the live queue. This is the other end of that, and the only one
     * that can see the file is gone rather than guess.
     *
     * The record goes first, then the item is rebuilt from its own metadata
     * with the local uri stripped. The order matters: [Song.toMediaItem] plays
     * the file whenever there is one on record ([preferLocalFile]), so it is
     * [Downloads.forgetMissing] that makes this a stream rather than the same
     * `content://` path handed straight back. Position is kept, so this reads
     * as the hiccup [recoverFrom] is written around rather than the song
     * starting over.
     *
     * @return false when this is not that situation and the caller should carry
     *   on with its ordinary stream recovery — including the case where stripping
     *   the local uri changes nothing, which is a device-library track whose
     *   mediaId *is* the missing file and for which there is no stream to fall
     *   back to. Returning true there would be a swap that fixes nothing, on a
     *   loop.
     */
    private fun restreamMissingLocalFile(
        player: ExoPlayer,
        item: MediaItem,
        uri: Uri?,
        position: Long,
    ): Boolean {
        val scheme = uri?.scheme
        if (scheme != "file" && scheme != "content") return false
        val mediaId = item.mediaId

        Downloads.forgetMissing(mediaId)
        val restreamed = item.toSong().copy(localUri = null, localPath = null).toMediaItem()
        if (restreamed.localConfiguration?.uri == uri) {
            TrackLog.w(
                "BitChord",
                "$mediaId is a local file that is gone and has no stream behind it",
                about = mediaId,
            )
            return false
        }

        TrackLog.w(
            "BitChord",
            "$mediaId was downloaded but $uri is gone; streaming it instead",
            about = mediaId,
        )
        // Not claimed as [retryingMediaId], unlike the seek-and-prepare retry
        // below: that flag exists to stop a retry against the *same* stream
        // refilling its own attempt budget, and this is a different source
        // entirely. Letting the transition clear the count is the right answer
        // here — a stream that has never been tried deserves the full budget.
        recoveries.remove(mediaId)
        player.replaceMediaItem(player.currentMediaItemIndex, restreamed)
        player.seekTo(player.currentMediaItemIndex, position)
        player.prepare()
        return true
    }

    /**
     * Reopens a track whose stream turned out to be a manifest, with the type
     * declared this time.
     *
     * The net under everything else in this file that tries not to reach a
     * manifest through a progressive source — [StreamContainer] has the full
     * account of why one cannot be played that way and how it happens anyway.
     * The live path now declines to substitute one at all, but that is only the
     * `bitchord://watch?v=…` half: a track queued from a module's own search
     * results plays through `bitchord://source?…`, is resolved by that module
     * and by nothing else, and has no YouTube copy to start on. For those there
     * is no choice to make in advance, and this is the only place that can see
     * what actually came back.
     *
     * What makes it safe to act on is that the URL is not in doubt. The
     * resolving data source records what it served ([StreamContainer.served]),
     * so this is not an inference from an error code — the error only says
     * "nothing could read these bytes", and the record says the bytes were an
     * `.mpd`. Declaring the type is then most of the fix: same resolved URL,
     * same position, a `DashMediaSource` instead of a progressive one. The
     * virtual playback URI must also differ, because Media3 otherwise updates
     * the existing progressive source in place and never asks
     * [DefaultMediaSourceFactory] to build the DASH source.
     *
     * The cached bytes go first. They are the manifest, written under the
     * track's ordinary key by the read that failed, and leaving them there
     * invites the segments that follow to be appended to an index — the seam
     * this file's [StreamChoice] note is about, reached from a new direction.
     * [StreamChoice] itself is deliberately left alone: the whole point is to
     * come back to the *same* stream, and forgetting the pin would send the
     * reopen off to race for a different one.
     *
     * @return false when this is not that situation — no record, nothing
     *   manifest-shaped, or an item that already declares its type and so has
     *   failed for some other reason — and the caller should carry on with its
     *   ordinary stream recovery.
     */
    private fun replayAsManifest(
        player: ExoPlayer,
        item: MediaItem,
        uri: Uri?,
        position: Long,
    ): Boolean {
        val mediaId = item.mediaId
        // Already declared, and still unreadable: this is a real failure and
        // re-preparing the identical item would only spend the budget on it.
        if (item.localConfiguration?.mimeType != null) return false
        val mime = StreamContainer.manifestServing(mediaId) ?: return false
        val playbackUri = uri ?: return false
        val reopenedUri = StreamContainer.markedForManifestReopen(playbackUri.toString(), mime)
        if (reopenedUri == playbackUri.toString()) return false

        TrackLog.w(
            "BitChord",
            "$mediaId was served a manifest through a progressive source; reopening it as $mime",
            about = mediaId,
        )
        // Not claimed as [retryingMediaId], on the same reasoning as
        // [restreamMissingLocalFile]: that flag stops a retry against the same
        // stream refilling its own budget, and this is the first attempt this
        // stream has had that could possibly work.
        recoveries.remove(mediaId)
        val declared = item.buildUpon()
            // MIME selects DashMediaSource/HlsMediaSource; the marker makes
            // Media3 actually rebuild rather than update ProgressiveMediaSource.
            .setUri(reopenedUri)
            .setMimeType(mime)
            .build()
        scope.launch(TrackLog.about(mediaId)) {
            withContext(Dispatchers.IO) { AudioCache.discard(playbackUri) }
            withContext(Dispatchers.Main) {
                val live = this@PlaybackService.player ?: return@withContext
                // The queue can move while the discard runs, and replacing the
                // current item then would rewrite whatever the listener skipped
                // to instead.
                if (live.currentMediaItem?.mediaId != mediaId) return@withContext
                live.replaceMediaItem(live.currentMediaItemIndex, declared)
                live.seekTo(live.currentMediaItemIndex, position)
                live.prepare()
            }
        }
        return true
    }

    /**
     * Why a track that has run out of attempts should be left behind, or null
     * to park on it as the queue used to.
     *
     * Two things get past here.
     *
     * A [verdict] always does, unconditionally and exactly as it did before this
     * function existed: the resolver has established the track cannot be served
     * by anyone, and a playlist with a run of age-gated or region-locked tracks
     * in it should walk straight through them.
     *
     * Everything else gets past only when the track never made a sound. The
     * error itself is not consulted — a 403, a dead socket, a codec that will
     * not initialise and a cache entry that will not open are all, from the
     * listener's side, the same event: they pressed play and nothing happened.
     * Waiting for a *classification* of that is what left the queue parked on
     * tracks whose only sin was an error nobody had taught the service to name.
     * What is consulted is [neverStarted], because the one failure that must not
     * move the queue is the one in the middle of a song someone is listening to:
     * the attempts are spent, the recovery has already put them back where they
     * were twice, and jumping to the next track at that point would take the
     * song away rather than rescue it.
     *
     * [MAX_CONSECUTIVE_SKIPS] is the floor under the rest. Nothing here can tell
     * a broken track from a broken network, and offline every track in the queue
     * fails identically — so without a limit a dropped connection would quietly
     * walk to the end of the queue, spending a full attempt budget per track,
     * and hand back a queue the listener no longer recognises. Stopping instead
     * leaves the error on the player, which is what puts a message on screen,
     * and leaves the queue where it was. The count only resets when something
     * actually plays, so a working track anywhere in a bad patch restores the
     * full allowance. Verdicts are exempt: they are a statement about one track
     * rather than a guess, and their skipping is behaviour that already works.
     */
    private fun skipReason(
        verdict: String?,
        error: PlaybackException,
        neverStarted: Boolean,
        attempts: Int,
    ): String? {
        if (verdict != null) return verdict
        if (!neverStarted) return null
        if (consecutiveErrorSkips >= MAX_CONSECUTIVE_SKIPS) {
            TrackLog.w(
                "BitChord",
                "$MAX_CONSECUTIVE_SKIPS tracks in a row failed to start; " +
                    "this is the queue or the connection, not the track — stopping here",
            )
            return null
        }
        consecutiveErrorSkips++
        return "failed to start after $attempts attempts (${error.errorCodeName})"
    }

    /**
     * Leave a track the resolver has ruled out and carry on down the queue.
     *
     * The item is left in place rather than removed: the listener queued it, and
     * the reason it cannot be played is usually temporary in a way this service
     * cannot see the end of — signing in clears an age gate, travelling clears a
     * region block, and a stream that 403s now resolves again in an hour.
     * Removing it would quietly rewrite a queue on the strength of a ten-minute
     * verdict.
     *
     * Whether a failure has earned this at all is [skipReason]'s decision, not
     * this method's; by here the answer is yes.
     *
     * With nothing after it there is nowhere to go, and stopping is then the
     * correct end state rather than a failure to recover: the error stays on the
     * player, which is what puts a message in front of the listener — see
     * `rememberPlayerState` in
     * [PlayerConnection][com.music.bitchord.playback.PlayerConnection].
     */
    private fun skipPastUnplayable(mediaId: String, reason: String) {
        val exoPlayer = player ?: return
        if (exoPlayer.currentMediaItem?.mediaId != mediaId) return
        if (!exoPlayer.hasNextMediaItem()) {
            TrackLog.w("BitChord", "$reason — and nothing after it in the queue", about = mediaId)
            return
        }
        TrackLog.w("BitChord", "$reason — skipping to the next track", about = mediaId)
        exoPlayer.seekToNextMediaItem()
        // No play() here: an error does not clear playWhenReady, so prepare()
        // resumes exactly as far as the listener had asked for. Calling play()
        // would un-pause a queue they had paused.
        exoPlayer.prepare()
    }

    /**
     * Why [error] means "never", or null if it only means "not just now".
     *
     * Unwrapped by hand because the classification is the resolver's and the
     * exception has been through Media3's loader by the time it arrives:
     * `ExoPlaybackException` wrapping `Loader.UnexpectedLoaderException` wrapping
     * what the resolver actually threw. A shallow `is` check sees only the
     * outermost of those three.
     */
    private fun permanentReason(error: Throwable?): String? {
        var cause = error
        var depth = 0
        while (cause != null && depth++ < PERMANENT_CAUSE_DEPTH) {
            if (cause is StreamResolver.PermanentlyUnplayableException) {
                return cause.message ?: "This track cannot be played"
            }
            cause = cause.cause?.takeIf { it !== cause }
        }
        return null
    }

    /**
     * The track whose item this service is about to replace under it, so that
     * [Player.Listener.onMediaItemTransition] can tell a quality swap from the
     * queue actually moving on. Cleared by the transition it describes.
     */
    private var swappingMediaId: String? = null

    /**
     * When the audio was last cut for a quality swap, so the analytics listener
     * can say how long it stayed cut. Null except across a swap.
     */
    private var swapCutAt: Long? = null

    /**
     * True while [crossfadeUpgradeIn] owns the standby player. Read by
     * [CrossfadeController] through [versionSwapActive] and by
     * [smoothSwapCurrentTrackVersion]: both would otherwise arm the same
     * standby under the fade.
     */
    private var upgradeFadeActive = false

    /**
     * The shift the upgrade fade measured between the playing copy and the
     * incoming one — target position = source position + this.
     *
     * Set by [crossfadeUpgradeIn] once the measurement lands and read by the
     * caller only when the fade falls back to the direct swap. Without it a
     * pause during the fade's waits resumed at the outgoing file's timestamp
     * in a file whose matching passage is somewhere else. Zero is a valid
     * value and means both copies share a timeline.
     */
    private var upgradeFadeOffsetMs = 0L

    /**
     * The track [ExoPlayer.getAudioFormat] is currently describing.
     *
     * `audioFormat` is a property of the *renderer*, not of the queue item, and
     * it keeps naming the outgoing track's codec until the renderer has read a
     * sample of the incoming one. Anything that asks "what is playing right
     * now" in the moments after a transition is therefore told about the track
     * before it, and [adoptCachedTrack] is asked exactly there — a queue
     * advance is one of the places [lookForBetterCopy] runs from.
     *
     * Observed: 'Harleys In Hawaii' came up fifteen milliseconds after the
     * queue moved onto it, twenty seconds after the previous track had been
     * upgraded to FLAC. The renderer still said `audio/flac`, so a WebM Opus
     * stream — verified by the `1A 45 DF A3` on its cache entry — was written
     * off as "already lossless from cache" and, because that verdict is
     * recorded once and for good, never offered an upgrade again for the rest
     * of the session.
     */
    private var audioFormatFor: String? = null

    /**
     * Starts the second look for the playing track, if it settled for less
     * than was asked for — see [QualityUpgrade].
     *
     * Runs at most once per track: [QualityUpgrade.lookAgain] drops the track
     * from its pending set whatever the answer, so the repeated calls this
     * gets cost nothing after the first. It needs to be called from several
     * places for that reason — a track becomes eligible at a different moment
     * depending on how it was reached. Called only from
     * `onIsPlayingChanged`, it fired for the first track of a session and for
     * nothing after it: the queue advancing while already playing is not a
     * change in `isPlaying`, so every track but the first kept a lookup that
     * had already found its FLAC and was never asked for it.
     *
     * Eligibility has two sources, because being resolved and being played are
     * not the same event. A track the resolver saw is already marked; a track
     * served from the disk cache was never resolved at all and is judged here
     * instead — see [adoptCachedTrack] and [QualityUpgrade.adoptUnresolved].
     */
    private fun lookForBetterCopy(player: ExoPlayer, byHand: Boolean = false) {
        if (offlineBlocksUpgrades()) return
        // A search and an audition pull a whole replacement stream while the
        // listener may be on mobile data with the screen off. That is the
        // listener's data and battery, so automatic hunts wait for a screen,
        // a charger or an unmetered connection. A hand-asked upgrade is an
        // explicit request and always goes ahead.
        if (!byHand && !PlaybackNetworkPolicy.allowHeavyBackgroundWork(this)) return
        val item = player.currentMediaItem ?: return
        val mediaId = item.mediaId
        val uri = item.localConfiguration?.uri
        val alreadyPending = QualityUpgrade.isPending(mediaId)
        val shelved = QualityUpgrade.shelvedFor(mediaId)
        if (shelved == null && !alreadyPending && !QualityUpgrade.couldStillUpgrade(mediaId, uri, byHand)) return
        if (upgradeJob?.isActive == true) {
            // Already hunting for this track. One left over from a track the
            // queue has moved past is a different matter: it can only come
            // back with an answer about a song nobody is listening to, and
            // until it does it holds the slot the current track needs.
            //
            // Unless it is proving a stream it already found, which
            // [cancelStaleUpgradeJob] leaves alone — the fields below are then
            // handed to this track while that one runs on unreferenced, which
            // is all it needs: it carries its own media id and ends itself by
            // shelving what it proved.
            if (upgradeFor == mediaId) return
            cancelStaleUpgradeJob()
        }
        upgradeFor = mediaId
        if (alreadyPending) {
            TrackLog.d("BitChord", "looking again for a better copy of $mediaId", about = mediaId)
        }
        upgradeJob = scope.launch(TrackLog.about(mediaId)) {
            // A previous visit to this track already did all the expensive
            // parts and lost the swap to a skip. Nothing about the answer has
            // gone stale — the stream is still parked and its bytes are still
            // on disk — so this goes straight to the swap and skips the ten
            // seconds of catalogue searching it would otherwise repeat.
            if (shelved != null) {
                TrackLog.d("BitChord", "re-offering the upgrade already proved for $mediaId")
                NerdStats.onLosslessRaceStart(mediaId)
                try {
                    swapIn(mediaId, shelved)
                } finally {
                    NerdStats.onLosslessRaceEnd(mediaId)
                }
                return@launch
            }
            // The runtime the decoder reports is the only measured evidence
            // about what is playing, and everything downstream weighs
            // candidates against it — so it is worth a short wait rather than
            // a null. It is genuinely not known yet at some of the moments
            // this is called from: a queue advance runs its transition before
            // the item it moved onto has finished preparing.
            val playingSeconds = withTimeoutOrNull(DURATION_SETTLE_MS) {
                while (true) {
                    val ms = withContext(Dispatchers.Main) {
                        this@PlaybackService.player
                            ?.takeIf { it.currentMediaItem?.mediaId == mediaId }
                            ?.duration
                            ?: 0L
                    }
                    if (ms > 0) return@withTimeoutOrNull (ms / 1000).toInt()
                    delay(UPGRADE_PROVE_STEP_MS)
                }
                @Suppress("UNREACHABLE_CODE") null
            }
            // Re-asked rather than carried down from above, because the wait
            // is long enough for the answer to have changed: the resolver runs
            // on the loader thread and marks a track pending as it opens the
            // source, which for a track being fetched is precisely what has to
            // happen before the decoder can report the runtime waited for just
            // above. Reading the flag from before the wait meant a freshly
            // resolved track arrived here looking un-resolved, was handed to
            // the cached-track path, was refused by it for being pending, and
            // lost its upgrade until the next progress sample came round.
            if (!QualityUpgrade.isPending(mediaId) &&
                (uri == null || !adoptUnresolvedTrack(mediaId, uri, playingSeconds, byHand))
            ) {
                if (byHand) announce(getString(R.string.upgrade_quality_none_found))
                return@launch
            }
            val better = withContext(Dispatchers.IO) {
                QualityUpgrade.lookAgain(mediaId, playingSeconds)
            } ?: run {
                // The search finished and nothing in it was worth the seam.
                // Said out loud, because "Upgrade quality" that finds nothing
                // and says nothing is the same as a button that is broken.
                if (byHand) announce(getString(R.string.upgrade_quality_none_found))
                return@launch
            }
            try {
                swapIn(mediaId, better)
            } finally {
                // The badge comes down when the upgrade is done, not when the
                // search that found it was — including the deliberate wait in
                // [swapIn] before the audio is allowed to be cut. See
                // [QualityUpgrade.lookAgain]. In `finally` because a queue
                // that moves on cancels this job, and a cancelled swap has to
                // put the badge out as surely as a completed one.
                NerdStats.onLosslessRaceEnd(mediaId)
            }
        }
    }

    /**
     * Goes looking for a better copy of the playing track because the listener
     * asked for one — the player menu's "Upgrade quality".
     *
     * The way back from a revert, and the only thing that clears one: a track
     * pinned to YouTube's own upload is pinned against the automatic path
     * precisely so a search cannot quietly undo what the listener chose, so the
     * request to search again has to come from the same place the revert did.
     * See [OriginalVersion].
     *
     * Nothing is replaced here, and that is the whole of the design. The
     * obvious version of this rebuilt the reverted item as the ordinary,
     * substitutable entry it would have been queued as, and let the automatic
     * path take it from there. It worked, and it cost two breaks in the audio
     * where the feature only justifies one: the rebuild stopped the track and
     * started it again on the very same YouTube stream, seconds before the
     * upgrade landed and stopped it a second time. The first of those bought
     * nothing — nothing better had even been found yet.
     *
     * So the item is left exactly as it is and the search runs under it. The
     * two things standing in the way of that are handled where they live:
     * [QualityUpgrade.askByHand] exempts a reverted item's rendition marker
     * from the rule that would otherwise read it as "already upgraded", and
     * [QualityUpgrade.upgradedUri] drops `direct_youtube` from the URI it
     * builds, so the swap — when there is something worth swapping to — is
     * served the copy that was found rather than the one being replaced. The
     * listener hears one cut, for the change they asked for.
     */
    private fun upgradeQualityNow(): UpgradeOutcome {
        val player = player ?: return UpgradeOutcome.STARTED
        if (offlineBlocksUpgrades()) return UpgradeOutcome.OFFLINE
        val mediaId = player.currentMediaItem?.mediaId ?: return UpgradeOutcome.STARTED
        // An upgrade already running for this track is not refused. The
        // listener's request makes the answer explicit, and the search that is
        // already running weighs its candidates by that rule when it gets to
        // them — so the tap joins the search rather than being thrown away.
        //
        // The cooldown is not charged for it either: this command did not ask
        // for a second search, it asked for the one in flight to be judged by
        // the listener's rules.
        if (mediaId in NerdStats.racingLossless.value ||
            (upgradeJob?.isActive == true && upgradeFor == mediaId)
        ) {
            QualityUpgrade.askByHand(mediaId)
            TrackLog.d("BitChord", "manual upgrade joined the running one for $mediaId", about = mediaId)
            return UpgradeOutcome.STARTED
        }
        val remaining = manualUpgradeThrottle.tryAcquire(SystemClock.elapsedRealtime())
        if (remaining > 0) {
            TrackLog.d(
                "BitChord",
                "manual upgrade ignored for $mediaId: ${remaining}ms cooldown remaining",
                about = mediaId,
            )
            return UpgradeOutcome.COOLDOWN
        }
        OriginalVersion.unpin(mediaId)
        // A manual retry is a request for the addon's state *now*. In
        // particular, do not replay a successful empty search cached while one
        // of the addon's upstreams was unavailable or reuse an earlier stream
        // URL. Running calls are retained and joined; only completed track
        // answers are discarded. The manifest is intentionally unaffected.
        SourceRegistry.clearCompletedAddonTrackCalls()
        QualityUpgrade.askByHand(mediaId)
        TrackLog.d("BitChord", "upgrade asked for by hand for $mediaId", about = mediaId)
        lookForBetterCopy(player, byHand = true)
        return UpgradeOutcome.STARTED
    }

    /**
     * Says something about an upgrade the listener asked for.
     *
     * A button that does nothing is a button that feels broken, and this one
     * did nothing for three separate reasons that were all invisible: the
     * search was refused, it found nothing, or the copy it found was turned
     * down by a rule the listener had never heard of. The answer is now said
     * out loud, in the player's own voice.
     */
    private fun announce(message: String) {
        Toast.makeText(applicationContext, message, Toast.LENGTH_SHORT).show()
    }

    /**
     * Decides whether a track nothing resolved is worth a second look, now that
     * the decoder has settled enough to say what it is playing.
     *
     * Two questions that need the player rather than the queue entry:
     *
     *  - **What codec is actually coming out.** A cache entry can already hold
     *    the FLAC a previous session upgraded to, and hunting a lossless copy
     *    of a track that is already lossless buys a break in the audio for
     *    nothing. An unknown codec is not read as "lossy": it means the
     *    renderer has not been configured yet, so the track is left un-adopted
     *    and the progress sampler asks again a few seconds later. A codec the
     *    renderer is reporting for *some other track* gets the same treatment,
     *    and has to, because it is indistinguishable from an answer — see
     *    [audioFormatFor] for what it cost to read one on trust.
     *  - **Whether the listener owns the file.** A downloaded track plays its
     *    own copy on disk — see [preferLocalFile] — so nothing ever resolved
     *    it and this is the only offer it gets. It is not excluded from the
     *    second look: a source that can serve a Lossless or Hi-res copy is
     *    ranked above local storage on purpose, and this is where that happens
     *    for a file. What it *is* excluded from is being replaced by anything
     *    else — see [adoptFileBackedTrack], which refuses anything a file
     *    cannot be beaten on, and a device file of the listener's own, which
     *    has no catalogue identity to search by.
     *
     * @param durationSec the runtime the decoder reports, waited for by the
     *   caller — needed here to turn the size of the cache entry into a
     *   bitrate. See [cachedFloor].
     */
    private suspend fun adoptUnresolvedTrack(
        mediaId: String,
        uri: Uri,
        durationSec: Int?,
        byHand: Boolean = false,
    ): Boolean {
        val format = withContext(Dispatchers.Main) {
            player
                ?.takeIf { it.currentMediaItem?.mediaId == mediaId && audioFormatFor == mediaId }
                ?.audioFormat
        } ?: return false
        val mime = format.sampleMimeType
        // The decoder has not said what these bytes are yet. An automatic
        // upgrade waits for the next progress sample, which will know. A
        // hand-asked one does not: the listener asked, and an undecided
        // decoder is not a reason to say nothing happened.
        if (mime == null && !byHand) return false
        // The file the listener saved, playing as itself. This is the track
        // every other part of the app already believes is on disk — and now
        // the one that actually is.
        if (uri.scheme == "file" || uri.scheme == "content") {
            return adoptFileBackedTrack(mediaId, uri, format, durationSec, byHand)
        }
        // A source-backed track carries no `v`: its identity is
        // `src:<config>::<track>`, spelled out in [mediaIdIn], and the URI it
        // plays from is the one the source handed over. Refusing it here is
        // what made "Upgrade quality" do nothing on every track an extension
        // was serving — the second look never ran for it, because the only
        // path that starts one for a track that was never resolved asked for
        // a video id first.
        val videoId = uri.getQueryParameter("v")
        val sourceBacked = uri.authority == "source"
        if (videoId == null && !sourceBacked) return false
        val downloaded = videoId != null &&
            com.music.bitchord.download.Downloads.savedUri(this, videoId) != null
        if (downloaded) return false
        val target = SourceResolver.targetIn(uri)
        val expectedSec = target.durationSec
        if (TrackMatcher.isSevereMismatch(expectedSec, durationSec)) {
            TrackLog.w(
                "BitChord",
                "cached rendition duration mismatch: playing ${durationSec}s vs catalogue ${expectedSec}s for ${videoId ?: mediaId}; discarding cache rendition",
                about = mediaId,
            )
            withContext(Dispatchers.IO) { AudioCache.discardRendition(uri) }
        }
        return QualityUpgrade.adoptUnresolved(
            mediaId = mediaId,
            uri = uri,
            target = target,
            playingMime = mime,
            playing = withContext(Dispatchers.IO) { cachedFloor(uri, format, durationSec) },
            explicit = byHand,
        )
    }

    /**
     * Offers a downloaded track the sources, over the file it is playing.
     *
     * The rung the ladder was missing. A downloaded track used to be "final" —
     * the copy was the copy, and no amount of looking could improve it — and
     * that was wrong in one direction only, which is the direction the ranking
     * is for: a Lossless or Hi-res source sits above local storage deliberately,
     * and a 128kbps file YouTube handed the listener when they saved the track
     * is not the copy the app would have chosen now.
     *
     * Four things keep it honest, and each has to stay:
     *
     *  - Only a *download*. A file of the listener's own has no catalogue
     *    identity to search by, and playing a stream instead of their own
     *    folder would be a presumption, not an upgrade.
     *  - A file that is already lossless is left alone.
     *    [QualityUpgrade.adoptUnresolved] refuses it by the decoder's own mime,
     *    which is the measurement rather than the badge the download wrote.
     *  - The floor is the *file's* own quality, so a lossy candidate has to
     *    clear it by [SourceResolver.worthSwapping]'s margin. A file whose
     *    bitrate the decoder does not state is a floor nothing lossy clears.
     *  - The search itself is gated like every other automatic one:
     *    [PlaybackNetworkPolicy] keeps it off mobile data with the screen off.
     *    Playing the file costs nothing, and it already has.
     */
    private suspend fun adoptFileBackedTrack(
        mediaId: String,
        uri: Uri,
        format: Format,
        durationSec: Int?,
        byHand: Boolean = false,
    ): Boolean {
        if (Downloads.verifiedSavedUri(mediaId) == null) return false
        // A track that came from a source is offered the sources like any
        // other, and the source it came from is named below.
        //
        // It used to be left alone outright, and the reason it gave was
        // technical rather than musical: "a swap hands the player a marked
        // rendition of an item it can re-resolve, and for an addon track that
        // item is `bitchord://source…`, which the resolver answers by asking
        // the source afresh rather than by handing over the parked stream
        // (`QualityUpgrade.forcedStream` is keyed on the `v=` that a YouTube
        // id carries)".
        //
        // That keying was the bug, and it has been fixed: the parked stream is
        // now looked up by the media id, which a source-backed track spells
        // out as `src:<config>::<track>` — see [QualityUpgrade.forcedStream].
        // So the objection no longer holds, and leaving the guard in place
        // meant that a track downloaded through an extension was never
        // upgraded at all: the file was on the device, the extension held the
        // lossless copy, and "upgrade local music" did nothing — which is
        // exactly the inconsistency it was written to end.
        //
        // What the file *is* still counts: the floor the replacement has to
        // clear is the file's own quality, so the same source answering with
        // the same tier is refused, and the search costs a seam only when the
        // answer is genuinely better.
        val song = withContext(Dispatchers.Main) {
            player?.currentMediaItem?.takeIf { it.mediaId == mediaId }?.toSong()
        } ?: return false
        return QualityUpgrade.adoptUnresolved(
            mediaId = mediaId,
            uri = uri,
            target = TrackMatcher.targetOf(song),
            playingMime = format.sampleMimeType,
            playing = withContext(Dispatchers.IO) { cachedFloor(uri, format, durationSec) },
            explicit = byHand,
            // The source the file was downloaded from. It is the one that may
            // hold a better tier of this recording, and it is asked again even
            // when the listener ranked it below YouTube.
            servedBy = SourceRegistry.parseTrackKey(mediaId)?.first,
        )
    }

    /**
     * How good the bytes already on disk are, in the only terms a track nothing
     * resolved can be measured in.
     *
     * Two measurements, in order of directness:
     *
     *  - **What the decoder says.** `Format.bitrate` is populated for the
     *    containers that carry the field, which for what BitChord plays means
     *    MP4/AAC — the 320kbps copy a module served last session reports itself
     *    exactly.
     *  - **What the cache entry weighs.** Opus in WebM, which is what YouTube
     *    serves and so what most base entries hold, states no bitrate at all;
     *    but the rendition's full length is recorded in the cache index, and
     *    bytes over seconds *is* a bitrate. Slightly high, because container
     *    overhead counts toward the byte total and not toward the audio — which
     *    errs toward leaving the track alone, the right direction for a figure
     *    that decides whether to cut into playing audio.
     *
     * Null only when neither is available: an entry whose content length was
     * never recorded, or a runtime the decoder never reported. That is the old
     * behaviour of this path, and it is now the exception rather than the rule.
     *
     * The codec is deliberately not filled in. [StreamFormat.isLossless] reads
     * it, and a name carried over from the decoder's mime type would have to be
     * translated to be recognised — where being wrong means claiming a cached
     * stream is already lossless and abandoning the upgrade. Only the bitrate
     * is wanted here; [QualityUpgrade.adoptUnresolved] settles the lossless
     * question separately, from the mime type itself.
     */
    private fun cachedFloor(uri: Uri, format: Format, durationSec: Int?): StreamFormat? {
        // Also the honest figure for a file the listener saved: the extractor
        // reads the bitrate out of the container, so a downloaded 128kbps MP3
        // states it and a lossy module stream has to clear
        // [SourceResolver.worthSwapping]'s margin over it to be worth a seam in
        // the audio. A file it does not state is a floor nothing lossy clears.
        format.bitrate.takeIf { it != Format.NO_VALUE && it > 0 }?.let {
            return StreamFormat(kbps = it / 1000)
        }
        val seconds = durationSec?.takeIf { it > 0 } ?: return null
        val bytes = AudioCache.contentLengthOf(uri).takeIf { it > 0 } ?: return null
        return StreamFormat(kbps = (bytes * 8 / seconds / 1000).toInt())
    }

    /** Where the playing track stands, read off the player in one hop. */
    private class SwapPoint(
        val item: MediaItem,
        /**
         * The item's own playback URI: what the swap replaces, and what a
         * revert puts back. For a track playing from a downloaded file this is
         * that `content://` path, which is exactly what must come back if the
         * replacement turns out not to be the same recording.
         */
        val uri: String,
        /**
         * What the upgraded item is built on.
         *
         * The same as [uri] for everything except a file, where the upgrade
         * cannot be built on the item's own URI at all: the resolving data
         * source never sees a `content://` path, so a marked one would simply
         * go on being the file. See [Song.toStreamMediaItem].
         */
        val upgradeBase: String,
        val position: Long,
        val duration: Long,
    )

    /**
     * Replaces the playing track's audio with [stream], keeping the position.
     *
     * The break this causes is the whole cost of the feature, so the guards
     * are worth more than the swap is:
     *
     *  - The track must still be the one the search was started for. A skip
     *    during the lookup makes the answer worthless, not merely late.
     *  - There has to be enough of it left to be worth interrupting. Cutting
     *    the last few seconds of a song to improve the last few seconds of a
     *    song is a straight loss.
     *  - **The replacement has to be ready before anything is taken away.**
     *    See [auditionUpgrade]; this is what the break costs, so it is what
     *    the cut is bought against.
     *
     * The mechanism is [MediaItem.buildUpon] with a marked URI rather than a
     * new item: Media3 only rebuilds a media source when the replacement's
     * playback URI differs, so an item rebuilt identically would be accepted
     * and quietly keep playing the old stream.
     */
    private suspend fun swapIn(mediaId: String, stream: SourceStream) {
        val at = withContext(Dispatchers.Main) { swapPointFor(mediaId) } ?: return
        if (at.duration > 0 && at.duration - at.position < UPGRADE_MIN_REMAINING_MS) {
            TrackLog.d("BitChord", "upgrade abandoned: only ${at.duration - at.position}ms of the track left")
            return
        }

        val upgradedUri = QualityUpgrade.upgradedUri(at.upgradeBase)
        // Whether the rendition entry already holds *this* stream's bytes,
        // asked before [force] overwrites the record of what filled it. True
        // only for a shelved upgrade being re-offered, where throwing the entry
        // away would mean paying for the same megabytes twice — and where
        // keeping it is safe for the one reason the discard exists: the file
        // under that key came from this very URL.
        val alreadyFilled = QualityUpgrade.forcedStream(Uri.parse(upgradedUri))?.url == stream.url
        // Parked before the audition rather than at the swap: the silent player
        // reaches its bytes through the same resolving data source the real one
        // does, and that is where a marked URI is turned back into a stream.
        QualityUpgrade.force(mediaId, stream)
        val warmedThrough = auditionUpgrade(mediaId, at, upgradedUri, stream, alreadyFilled)
        if (warmedThrough == null) {
            // Nothing was cut, so there is nothing to put back: the listener
            // keeps the stream they already had and never learns this
            // happened. Which is the point — this is the failure that used to
            // arrive as a break in the audio followed by the same lossy stream
            // returning a few seconds later. Dropping the parked stream stops
            // [QualityUpgrade.forcedStream] serving a URL that has just failed
            // to prove itself.
            QualityUpgrade.forget(mediaId)
            withContext(Dispatchers.IO) { AudioCache.discardRendition(Uri.parse(upgradedUri)) }
            return
        }

        // The opening again, before rather than after the swap this time: the
        // fade's alignment searches the first seconds of both files for the
        // same passage, and the header warmed for the swap is one megabyte —
        // a few seconds of audio, often too little to search a video's intro
        // against the album master. Fetched during the wait for a transition
        // to clear, where nothing is on the listener's critical path. The warm
        // after the swap asks for the same range, so this moves the download
        // rather than adding one.
        if (AppSettings.smartVersionAlignment.value &&
            AppSettings.seamlessQualityUpgrade.value &&
            !ListenTogether.state.value.inParty
        ) {
            scope.launch(Dispatchers.IO) {
                // Speculative: the swap has not committed and may not.
                AudioCache.warmRange(Uri.parse(upgradedUri), 0, ANALYSIS_HEAD_BYTES, speculative = true)
            }
        }

        // There used to be an unconditional five-second hold here, keyed off the
        // track's own position, so that an upgrade arriving with the first note
        // could not cut the song a millisecond in. Its own reasoning said it was
        // "almost always already past by now", and that turned out to be the
        // whole story: by the time this line is reached the search, the stream
        // lookup and the audition have all run, and the audition alone spends
        // seconds on the network. So the guard was not usually deciding to wait
        // — it was adding its five seconds to whatever the swap had already
        // cost, on exactly the tracks that had been quickest to find a better
        // copy. Removed rather than shortened: it is the crossfade grace below
        // that protects the case an upgrade can genuinely spoil, and it does so
        // by asking whether a transition actually happened rather than assuming
        // one might have.
        //
        // Never cut into a crossfade in flight. `replaceMediaItem` tears the
        // session player's source down and rebuilds it — CrossfadeController
        // is either syncing its tail player's position against that same
        // source (arming), riding a ~90ms handoff between the two (lapping),
        // or ramping volume off the incoming track's own position (fading),
        // and all three read a session-player discontinuity as either an
        // unrecognised seek (bail, with an audible ramp-out) or a progress
        // calculation reset to whatever position the new source opens at.
        // Either way the blend breaks rather than merely waits.
        //
        // Bounded so a stuck flag can never leave the upgrade waiting forever;
        // past the timeout this falls through to the same check made again,
        // authoritatively, below — so an unusually long-running crossfade
        // still gets one more look rather than being forced through.
        //
        // This loop is only the coarse wait. [crossfade] is read again inside
        // the `withContext` below with no suspension between that read and
        // `replaceMediaItem` — both run on the same single-threaded Main
        // dispatcher [scope] does — so that second check is the one this
        // logic actually depends on for correctness, not this one.
        var waitedForCrossfade = 0L
        while (withContext(Dispatchers.Main) { crossfade?.isTransitioning() } == true &&
            waitedForCrossfade < UPGRADE_CROSSFADE_WAIT_TIMEOUT_MS
        ) {
            delay(UPGRADE_CROSSFADE_POLL_MS)
            waitedForCrossfade += UPGRADE_CROSSFADE_POLL_MS
        }

        // Nor the instant one ends. The loop above releases on the tick the
        // blend completes, and a swap made there lands its cut a few hundred
        // milliseconds after the incoming track finally stood alone: the
        // listener hears the mix land and the music stop, in that order, which
        // reads as the transition having broken rather than as a track quietly
        // getting better. This is the one delay on this path, and it is why the
        // blanket one above it could go: a hold measured from the track's own
        // start never covered this case anyway, since an Automix hands over at a
        // cue point that can be well past it.
        //
        // Keyed off when a transition last ended rather than off whether the
        // loop above actually waited, so the same grace covers an upgrade
        // shelved by the check below and re-offered moments later — the same
        // swap, the same few seconds after the same blend, arriving by a
        // different route. And nothing is held back on a track nowhere near a
        // transition: the reading is then already long past the grace.
        withContext(Dispatchers.Main) { crossfade?.msSinceTransition() }?.let { since ->
            if (since < UPGRADE_AFTER_CROSSFADE_MS) {
                val settle = UPGRADE_AFTER_CROSSFADE_MS - since
                TrackLog.d("BitChord", "upgrade for $mediaId holding ${settle}ms; a transition just ended")
                delay(settle)
            }
        }

        withContext(Dispatchers.Main) {
            val now = swapPointFor(mediaId)
            if (crossfade?.isTransitioning() == true) {
                // Caught right before the swap that would have broken it —
                // everything spent proving this stream is still worth keeping
                // for next time rather than throwing away, exactly like the
                // "queue moved on" case just below.
                QualityUpgrade.shelve(mediaId, stream)
                TrackLog.d("BitChord", "upgrade for $mediaId shelved: a crossfade was still running")
                return@withContext
            }
            if (now == null) {
                // The queue moved on between the upgrade being proved and the
                // swap being made — a skip, or a track that ran out. Everything
                // this cost is still in hand, so it goes on the shelf rather
                // than in the bin; see [QualityUpgrade.shelve]. Logged because
                // this used to be the one exit here that left no trace at all,
                // and from the logs "found a FLAC, cached it, swapped nothing"
                // was indistinguishable from never having looked.
                QualityUpgrade.shelve(mediaId, stream)
                TrackLog.d("BitChord", "upgrade for $mediaId proved but the queue moved on; shelved")
                return@withContext
            }
            val player = player ?: return@withContext
            if (now.duration > 0 && now.duration - now.position < UPGRADE_MIN_REMAINING_MS) {
                TrackLog.d("BitChord", "upgrade abandoned: only ${now.duration - now.position}ms of the track left")
                QualityUpgrade.forget(mediaId)
                return@withContext
            }
            // The parked stream can be taken away underneath a swap in flight:
            // a playback failure on the *old* stream runs [recoverFrom], which
            // forgets the pending upgrade along with everything else it clears.
            // Swapping onto a marked URI with nothing parked behind it would
            // send the resolver off to find a stream of its own and write it
            // into the rendition entry the audition just filled — two files,
            // one key, which is the corruption the audition exists to avoid.
            if (QualityUpgrade.forcedStream(Uri.parse(upgradedUri)) == null) {
                TrackLog.d("BitChord", "upgrade abandoned: its stream was dropped while it was being proved")
                return@withContext
            }
            // Not fatal, just slower than intended, and worth being able to see
            // in a log: the audition buffers ahead of a moving target and can
            // only lose that race on a connection that is barely keeping up.
            if (now.position > warmedThrough) {
                TrackLog.d(
                    "BitChord",
                    "upgrade landing at ${now.position}ms, past the ${warmedThrough}ms warmed for it",
                )
            }

            // Read before the swap overwrites it — see [watchUpgrade]'s
            // NerdStats cleanup for why the pre-upgrade claim has to be
            // captured here rather than looked up again on revert.
            val previousFormat = NerdStats.declaredFormat(mediaId)
            val upgradedMetadata = now.item.mediaMetadata.buildUpon()
                .setExtras(Bundle(now.item.mediaMetadata.extras ?: Bundle()).apply {
                    putBoolean(EXTRA_QUALITY_UPGRADED, true)
                })
                .build()
            val upgradedItem = now.item.buildUpon()
                .setUri(upgradedUri)
                .setMediaMetadata(upgradedMetadata)
                .withResolvedStreamType(stream.url)
                .build()
            val upgradedSourceName = stream.sourceConfigId?.let { SourceRegistry.config(it)?.displayName }
                ?: "Upgrade"
            var upgradedAt = now.position
            when (crossfadeUpgradeIn(mediaId, now, upgradedItem, upgradedUri)) {
                UpgradeSwap.Crossfaded -> {
                    // Adopted without touching the outgoing item; the fade's own
                    // log already recorded the overlap.
                    upgradedAt = player?.currentPosition ?: now.position
                }
                UpgradeSwap.Fallback -> {
                    // Today's swap, unchanged: the source is replaced under the
                    // active player and the audio stops while it rebuilds. The
                    // position is taken here rather than from [now], which may
                    // be seconds old if the fade spent time preparing.
                    val active = player ?: return@withContext
                    val index = active.currentMediaItemIndex
                    // The same content, not the same timestamp: a fade that
                    // measured a shift and then fell back still has to land
                    // on the passage the listener is hearing.
                    upgradedAt = (active.currentPosition + upgradeFadeOffsetMs).coerceAtLeast(0L)
                    swappingMediaId = mediaId
                    swapCutAt = SystemClock.elapsedRealtime()
                    active.replaceMediaItem(index, upgradedItem)
                    active.seekTo(index, upgradedAt)
                    active.prepare()
                }
                UpgradeSwap.Abandoned -> {
                    QualityUpgrade.shelve(mediaId, stream)
                    TrackLog.d("BitChord", "upgrade for $mediaId shelved: the fade could not land")
                    return@withContext
                }
                UpgradeSwap.Failed -> {
                    QualityUpgrade.forget(mediaId)
                    withContext(Dispatchers.IO) { AudioCache.discardRendition(Uri.parse(upgradedUri)) }
                    TrackLog.w("BitChord", "upgrade for $mediaId dropped: the standby could not open it")
                    return@withContext
                }
            }
            NerdStats.onSourceStream(mediaId, stream.format, upgradedSourceName)
            NerdStats.recordSource(mediaId, upgradedSourceName)
            QualityUpgrade.unshelve(mediaId)
            TrackLog.d("BitChord", "upgraded to ${stream.format.summary} at ${upgradedAt}ms ($upgradedSourceName)")
            if (QualityUpgrade.isHandAsked(mediaId)) {
                announce(getString(R.string.upgrade_quality_found, stream.format.summary))
            }
            // The position the swap actually landed at, not the one it started
            // from: a crossfade spends seconds preparing, and a revert (or the
            // next swap point) should not jump back over them.
            watchUpgrade(mediaId, now.uri, upgradedAt, now.duration, previousFormat)
            if (QualityUpgrade.continueAfterLossySwap(mediaId)) {
                // The immediate JioSaavn improvement stays audible while a
                // slower lossless source is checked against its higher-quality
                // floor. Wait for this pass to release `upgradeJob`; otherwise
                // the second pass would see the first one as still active and
                // return without starting its lookup.
                val firstPass = upgradeJob
                scope.launch {
                    firstPass?.join()
                    lookForBetterCopy(player)
                }
            }
            // The opening again, this time sized for Automix rather than for
            // a container header.
            //
            // An upgraded rendition is only ever fetched from the swap point
            // onward, so its first seconds are the one region nothing downloads
            // on its own — [UPGRADE_HEADER_BYTES] covers the header and stops
            // well short of enough *audio* to measure. A megabyte of lossless is
            // four seconds, against the twelve the analyzer needs, so a track
            // that upgrades early could never be analysed from any rendition:
            // the lossless copy had no audio at its head and the copy it
            // replaced was discarded.
            //
            // After the swap and off the main thread, because nothing waits on
            // it — the upgrade is already audible and this only decides whether
            // the *next* transition can be a real mix.
            //
            // Which in a party it cannot be: the transition there is the plain
            // one everybody moves through together, and nothing is analysed for
            // it — see [CrossfadeController] and
            // [com.music.bitchord.playback.smart.TrackAnalyzer]. This is the one
            // fetch Automix makes that neither of those two gates, and a
            // megabyte pulled for an analysis that will not run is a megabyte
            // taken off the connection the party is syncing over.
            if (!ListenTogether.state.value.inParty) {
                launch(Dispatchers.IO) {
                    AudioCache.warmRange(Uri.parse(upgradedUri), 0, ANALYSIS_HEAD_BYTES)
                }
            }
        }
    }

    /** Main thread. Null unless [mediaId] is still current and has another upgrade slot. */
    private fun swapPointFor(mediaId: String): SwapPoint? {
        val player = player ?: return null
        val item = player.currentMediaItem ?: return null
        if (item.mediaId != mediaId) return null
        val uri = item.localConfiguration?.uri?.toString() ?: return null
        // One mid-track lossy improvement (typically Opus → JioSaavn) must not
        // prevent the requested lossless copy from replacing it. Two marked
        // URIs get distinct cache entries through [QualityUpgrade.upgradedUri].
        if (uri.contains("${QualityUpgrade.MARKER}=hifi-")) return null
        // A track the listener is holding on YouTube's own upload is not a
        // candidate for anything, whatever was already in flight for it. The
        // revert can land in the middle of a hunt — that is when the "Upgrading
        // quality" badge makes it most tempting to press — and the search
        // behind it neither knows nor can be told.
        //
        // The pin is the test rather than the item's `direct_youtube`, because
        // those two come apart in exactly the case this must not block: an
        // upgrade asked for by hand leaves the reverted item in place and
        // unpins the track, and swapping against that item is the whole point.
        // See [OriginalVersion] and [QualityUpgrade.askByHand].
        if (OriginalVersion.isPinned(mediaId)) {
            TrackLog.d("BitChord", "no swap for $mediaId: it is held on the original", about = mediaId)
            return null
        }
        // A downloaded track is playing its own file, so the swap has to be
        // built on the item this song *would* have been queued as. See
        // [SwapPoint.upgradeBase]: marking a `content://` path would hand the
        // resolver something it never sees, and the marked item would go on
        // being the file.
        val scheme = item.localConfiguration?.uri?.scheme
        val upgradeBase = if (scheme == "file" || scheme == "content") {
            item.toSong().toStreamMediaItem().localConfiguration?.uri?.toString() ?: return null
        } else {
            uri
        }
        return SwapPoint(item, uri, upgradeBase, player.currentPosition, player.duration)
    }

    /**
     * Proves the upgraded stream on a second, silent player before a note of
     * the one playing is touched.
     *
     * This is the difference between a swap that is heard and one that is not.
     * `replaceMediaItem` + `prepare` tears the old source down first and builds
     * the new one from nothing: a connection to the CDN, a container header, a
     * range request for wherever the seek lands, a decoder configured, and only
     * then audio. Measured on this device that ran to about a second of silence
     * every time, and the whole of it was spent doing work that had no reason to
     * wait for the music to stop.
     *
     * So it doesn't. A throwaway player opens the same upgraded URI, seeked to
     * where the listener is, and fills the *same on-disk cache entry* the real
     * player will read from — [QualityUpgrade.MARKER] keys that entry apart from
     * the rendition being replaced, which is what makes this safe. When the swap
     * finally happens the bytes are already local, the container is already
     * known to parse, and what is left is a decoder init. The old stream plays
     * through all of it.
     *
     * The second thing it buys is that a failed upgrade stops costing anything.
     * Every way this can go wrong — a dead URL, a 403, a truncated body, a
     * catalogue that matched the wrong cut of the song, a source that promised
     * FLAC and serves Opus — now happens to a player nobody is listening to, and
     * the answer is simply that no swap occurs. Before, all of them were
     * discovered *after* the audio had been cut, and cost a break, several
     * seconds of silence in `STATE_BUFFERING`, and a second break putting the
     * old stream back. See [watchUpgrade], which is now the backstop for this
     * rather than the first line of defence.
     *
     * Silent by construction rather than by volume: with `playWhenReady` false
     * the renderers are enabled and decode — which is all the proof needed —
     * but nothing is started and no second `AudioTrack` is ever opened. It takes
     * no audio focus and backs no session, so nothing else in the app can see it.
     *
     * @return how far into the track the upgrade is buffered and ready, or null
     *   if it never got there.
     */
    private suspend fun auditionUpgrade(
        mediaId: String,
        at: SwapPoint,
        upgradedUri: String,
        stream: SourceStream,
        renditionAlreadyFilled: Boolean,
    ): Long? {
        QualityUpgrade.beginAudition(mediaId)
        val startedAt = SystemClock.elapsedRealtime()
        // Bytes actually read, since bufferedPosition can run far ahead of them on DASH.
        val meter = CountingBandwidthMeter(DefaultBandwidthMeter.getSingletonInstance(this))
        withContext(Dispatchers.IO) {
            // A clean entry first, because `#hifi` names a *slot* and not a
            // file. Every audition is a fresh candidate — a different catalogue,
            // a different master, a different length — and anything left under
            // that key by an earlier attempt at the same track belongs to a
            // different one of those. Media3 will happily read the two as one
            // stream, which is how a whole contiguous 32MB entry ended up
            // decoding to this:
            //
            // ```
            //   Target buffer size reached with less than 500ms of buffered media
            //   IllegalStateException: Playback stuck buffering and not loading
            // ```
            //
            // — a spliced file that cost the swap, the recovery, and seven
            // seconds of silence. The cost of being wrong the other way is one
            // re-download of a track being upgraded twice in a session, which
            // is why a re-offered upgrade is exempt: there the bytes under the
            // key are known to have come from the URL about to be used again.
            if (!renditionAlreadyFilled) AudioCache.discardRendition(Uri.parse(upgradedUri))
            // Then the opening, on its own, because the audition will not cache
            // it: a progressive source parses the container from byte zero and
            // then *seeks away*, leaving behind only the handful of bytes it
            // read before jumping. The real player has to parse the same header
            // from scratch after the swap, and it was reaching the network to do
            // it — the one read nothing can start without. Ahead of the audition
            // rather than beside it, since Media3 locks a cache entry to a
            // single writer.
            AudioCache.warmRange(Uri.parse(upgradedUri), 0, UPGRADE_HEADER_BYTES)
        }
        val audition = withContext(Dispatchers.Main) {
            buildAuditionPlayer(meter).apply {
                setMediaItem(
                    at.item.buildUpon()
                        .setUri(upgradedUri)
                        .withResolvedStreamType(stream.url)
                        .build(),
                )
                seekTo(at.position)
                prepare()
            }
        }
        val warmedThrough: Long?
        var lastBeat = 0L
        try {
            warmedThrough = withTimeoutOrNull(UPGRADE_AUDITION_MS) {
                while (true) {
                    val elapsed = SystemClock.elapsedRealtime() - startedAt
                    val verdict = withContext(Dispatchers.Main) {
                        auditionVerdict(audition, at, stream, meter.bytes.get(), elapsed)
                    }
                    when (verdict) {
                        is Audition.Ready -> {
                            TrackLog.d("BitChord", "upgrade proved: ${verdict.why}")
                            return@withTimeoutOrNull verdict.bufferedTo
                        }
                        is Audition.Rejected -> {
                            TrackLog.w("BitChord", "upgrade dropped before it was heard: ${verdict.why}")
                            return@withTimeoutOrNull null
                        }
                        is Audition.Waiting -> {
                            // A heartbeat, once a second, saying what the
                            // audition is doing. The silence this replaces
                            // was the reason the last two attempts at this
                            // bug ended in "never proved itself" with
                            // nothing to act on: the wait had no state and
                            // the timeout named no number.
                            if (elapsed - lastBeat >= UPGRADE_BEAT_MS) {
                                lastBeat = elapsed
                                TrackLog.d(
                                    "BitChord",
                                    "upgrade waiting: ${verdict.why}",
                                    about = mediaId,
                                )
                            }
                            delay(UPGRADE_PROVE_STEP_MS)
                        }
                    }
                }
                @Suppress("UNREACHABLE_CODE") null
            }
        } finally {
            // Not optional and not cancellable: a queue that moves on cancels
            // this job, and a player left behind holds an audio decoder and a
            // write lock on a cache entry for the rest of the session.
            withContext(NonCancellable + Dispatchers.Main) { audition.release() }
            QualityUpgrade.endAudition(mediaId)
        }
        val took = SystemClock.elapsedRealtime() - startedAt
        if (warmedThrough == null) {
            TrackLog.d("BitChord", "upgrade for $mediaId never proved itself in ${took}ms")
            return null
        }
        TrackLog.d(
            "BitChord",
            "upgrade to ${stream.format.summary} proved in ${took}ms, buffered through ${warmedThrough}ms",
        )
        // Media3 locks a cache entry to one writer, and the audition lets go of
        // its hold as the sources are released rather than as `release()`
        // returns. Swapping onto a key still held would have the real player
        // stream bytes it has already paid to cache, or block behind the lock —
        // the stall [AudioCache]'s key factory documents. Free to wait for: the
        // old stream is still playing.
        delay(AUDITION_RELEASE_MS)
        TrackLog.d("BitChord", AudioCache.cachedSummary(Uri.parse(upgradedUri)))
        return warmedThrough
    }

    /**
     * Tells Media3 the type of a stream found behind one of our virtual
     * `bitchord://` playback URIs.
     *
     * The resolver replaces that URI with the real URL only after
     * [DefaultMediaSourceFactory] has selected a source implementation. A
     * Tidal upgrade is a manifest, but its virtual URI has no manifest suffix,
     * so the factory otherwise locks it into a progressive source and fails to
     * parse the manifest as audio bytes.
     *
     * Which manifest kind arrives is the backend's choice and it has already
     * changed once — see [StreamContainer], which holds that reasoning and the
     * test itself now that three paths need it rather than this one.
     */
    private fun MediaItem.Builder.withResolvedStreamType(streamUrl: String): MediaItem.Builder =
        StreamContainer.manifestMimeOf(streamUrl)?.let(::setMimeType) ?: this

    /** How an audition in progress is coming along — see [auditionUpgrade]. */
    private sealed interface Audition {
        /**
         * Not yet, and [why] says what is still missing.
         *
         * The reason this carries a line at all: the proof used to be a
         * single question with a single answer, and a stream that could not
         * satisfy it sat in silence for the whole window and then reported
         * "never proved itself" — which names neither the state it reached
         * nor the number it was stuck on. Every wait now says both.
         */
        class Waiting(val why: String) : Audition

        /** Good, and buffered through this position in the track. */
        class Ready(val bufferedTo: Long, val why: String) : Audition

        class Rejected(val why: String) : Audition
    }

    /** User-selected duration tolerance, exposed in seconds and applied here in milliseconds. */
    private val upgradeLengthSlackMs: Long
        get() = AppSettings.upgradeLengthSlackSeconds.value * 1_000L

    /**
     * Main thread. Everything that has to be true before the audio is cut,
     * asked of the audition player rather than of the catalogue that made the
     * claims.
     *
     * The proof is deliberately a set of independent ways to be right rather
     * than one arithmetic condition. It used to be one: "the buffered
     * position has reached twelve seconds past the listener *and* a megabyte
     * has been loaded". Both halves are right for a progressive file and both
     * are wrong for a manifest, and a manifest is what a Dolby Atmos addon
     * hands over:
     *
     *  - Its length is a few kilobytes, so the megabyte is never loaded and
     *    the wait runs out with nothing said about why.
     *  - Its audio arrives in segments under their own cache keys, so the
     *    "loaded bytes" the player counted are the segments, not the file.
     *
     * The result was a Dolby Atmos upgrade found, fetched, decoded, buffered
     * and then thrown away — the one thing the listener asked for, discarded
     * for a number that describes a FLAC and not a DASH index.
     */
    private fun auditionVerdict(
        audition: ExoPlayer,
        at: SwapPoint,
        stream: SourceStream,
        bytesLoaded: Long,
        elapsedMs: Long,
    ): Audition {
        audition.playerError?.let {
            return Audition.Rejected("${it.errorCodeName} opening ${stream.format.summary}")
        }
        // The failure a mid-track swap cannot survive, and the one that never
        // raises an error: a replacement that came up short does not fail, it
        // reaches the end of what it has and reports the track as over. Caught
        // here it costs nothing at all; caught after the swap it costs the
        // listener their song. See [watchUpgrade].
        if (audition.playbackState == Player.STATE_ENDED) {
            return Audition.Rejected("replacement ended immediately")
        }
        val state = audition.playbackState
        val length = audition.duration
        val buffered = audition.bufferedPosition
        val mime = audition.audioFormat?.sampleMimeType
        val snapshot =
            "state=$state duration=${length}ms buffered=${buffered}ms " +
                "bytes=$bytesLoaded elapsed=${elapsedMs}ms mime=$mime"

        if (state != Player.STATE_READY) return Audition.Waiting("not ready yet ($snapshot)")

        // The length, when the source states one. A manifest that states none
        // — a DASH index without a presentation duration — says nothing about
        // the track's length, and silence is not evidence that it came up
        // short. So an unknown length is not a reason to wait, and not a
        // reason to refuse: the swap's own check catches a short replacement
        // where the length is known (see [watchUpgrade]).
        if (length > 0 && at.duration > 0 && abs(length - at.duration) > upgradeLengthSlackMs) {
            return Audition.Rejected("replacement is ${length}ms against ${at.duration}ms")
        }
        // What the decoder was actually configured with, against what the
        // source said it was sending. The one failure mode a claim cannot
        // catch, because the claim is the thing that is wrong: a catalogue
        // advertising FLAC and serving a transcode buys a break in the audio
        // for no gain whatsoever.
        if (mime != null && stream.format.isLossless == true && !NerdStats.isLosslessMime(mime)) {
            return Audition.Rejected("promised ${stream.format.summary}, decoder was handed $mime")
        }

        // Where the listener will be when the swap lands, and how much of the
        // replacement has to reach that point for the cut to be silent.
        val now = player?.currentPosition ?: 0L
        // The floor: some audio past where the audition started, or the
        // stream has not been shown to play at all.
        val floor = at.position + MIN_PROVEN_BUFFER_MS
        // The cover: enough to reach the listener's own position, so the swap
        // lands inside the region that was warmed rather than past it.
        val mustCover = now + MIN_SWAP_COVER_MS
        // The aim: the window that makes the swap inaudible.
        val wantedThrough = now + UPGRADE_PREBUFFER_MS

        if (buffered < floor) return Audition.Waiting("no audio past the cut yet ($snapshot)")
        if (buffered < mustCover) {
            return Audition.Waiting("buffered to ${buffered}ms, short of the listener at ${now}ms ($snapshot)")
        }

        // A manifest is fetched in pieces: the index, then a segment at a
        // time, each under its own cache key. The megabyte the progressive
        // proof insists on is a *file's* opening, and a manifest has none —
        // so there the buffered position is the proof, because it was made
        // out of the segments themselves.
        val manifest = StreamContainer.manifestMimeOf(stream.url) != null

        // The full proof: the whole window, warmed, with the bytes to back it.
        if (buffered >= wantedThrough && bytesLoaded >= MIN_PROVEN_LOAD_BYTES) {
            return Audition.Ready(buffered, "buffered through ${buffered}ms with ${bytesLoaded} bytes ($snapshot)")
        }
        // The manifest proof: the window, warmed, from a source that has no
        // single file behind it.
        if (manifest && buffered >= wantedThrough && bytesLoaded > 0L) {
            return Audition.Ready(buffered, "manifest buffered through ${buffered}ms ($snapshot)")
        }
        // The whole-track proof: there is no more track to buffer, so the
        // window can never be filled and waiting for it would time out on a
        // stream that is already whole.
        if (audition.bufferedPercentage >= 100 && bytesLoaded > 0L) {
            return Audition.Ready(buffered, "the whole replacement is buffered ($snapshot)")
        }
        // The cover proof: the bytes are on disk and they reach the listener,
        // even though the window is not full yet. The swap lands inside the
        // warmed region, which is what the window was for.
        if (bytesLoaded >= MIN_PROVEN_LOAD_BYTES) {
            return Audition.Ready(buffered, "covered the listener with ${bytesLoaded} bytes ($snapshot)")
        }
        // The late proof: not a megabyte, but enough of one to play from, and
        // the window has had long enough to be measured. This is the case the
        // old single condition could not express — a Dolby Atmos stream at
        // half a megabit a second reaches the listener's position long before
        // it reaches a megabyte — and it is the case that used to end in
        // "never proved itself".
        if (elapsedMs >= UPGRADE_FALLBACK_MS && bytesLoaded >= MIN_FALLBACK_PROVEN_BYTES) {
            return Audition.Ready(buffered, "settled after ${elapsedMs}ms with ${bytesLoaded} bytes ($snapshot)")
        }
        return Audition.Waiting("not enough yet ($snapshot)")
    }

    /**
     * The throwaway player an upgrade is proved on.
     *
     * Shares the media source factory, and therefore the disk cache, with the
     * real one — which is the entire point: what this fetches is what the real
     * player reads a moment later. Deliberately plainer than the two players
     * [buildPlayer] builds, because nothing here is ever heard: stock
     * renderers, no spatial processor, no audio session, no focus, no session.
     *
     * The one thing it does not share is the load control. [farBufferingLoadControl]
     * stops at [FAR_BUFFER_BYTES], which is sized for a player that only has to
     * stay ahead of itself; this one has to buffer past a *moving* target —
     * [UPGRADE_PREBUFFER_MS] beyond wherever the listener has got to by the time
     * it finishes — and eight megabytes is under fifteen seconds of hi-res FLAC,
     * which the drift alone can eat. Held for seconds and then released with the
     * player.
     */
    private fun buildAuditionPlayer(meter: BandwidthMeter): ExoPlayer = ExoPlayer.Builder(this)
        .setMediaSourceFactory(requireNotNull(mediaSourceFactory))
        .setBandwidthMeter(meter)
        .setLoadControl(
            DefaultLoadControl.Builder()
                .setBufferDurationsMs(
                    /* minBufferMs = */ AUDITION_BUFFER_MS,
                    /* maxBufferMs = */ AUDITION_BUFFER_MS,
                    /* bufferForPlaybackMs = */ START_PLAYBACK_MS,
                    /* bufferForPlaybackAfterRebufferMs = */ START_PLAYBACK_MS,
                )
                .setTargetBufferBytes(AUDITION_BUFFER_BYTES)
                .build(),
        )
        .build()
        .apply {
            playWhenReady = false
            volume = 0f
        }

    /**
     * Puts the old stream back if the upgraded one turns out to be broken.
     *
     * Learned the hard way: a swapped-in source that comes up short — a
     * truncated body, a CDN that answers a range request with something other
     * than the file — does not raise an error. It reports no duration, plays
     * for a few seconds and hits end-of-stream, and ExoPlayer does the correct
     * thing with a track that has ended, which is to advance to the next one.
     * The listener's song simply vanishes eight seconds in. That is a far worse
     * outcome than the lossy stream this was trying to improve on, so the new
     * source has to prove itself against the length the old one already knew
     * before it is allowed to keep the track.
     */
    private fun watchUpgrade(
        mediaId: String,
        previousUri: String,
        position: Long,
        previousDuration: Long,
        previousFormat: StreamFormat?,
    ) {
        if (previousDuration <= 0) return
        scope.launch(TrackLog.about(mediaId)) {
            // A replacement that states no length at all — a DASH index
            // without a presentation duration — cannot be shown to be short,
            // and a check that reverts on what it cannot measure throws away
            // the upgrade it was meant to protect. Remembered here so the
            // ceiling can tell "disagreed" from "said nothing".
            var lengthUnknown = false
            val agreed = withTimeoutOrNull(UPGRADE_PROVE_MS) {
                while (true) {
                    val current = player?.takeIf { it.currentMediaItem?.mediaId == mediaId }
                        ?: return@withTimeoutOrNull false
                    val now = current.duration
                    if (now > 0) return@withTimeoutOrNull abs(now - previousDuration) <= upgradeLengthSlackMs
                    lengthUnknown = true
                    // The failure this whole check exists for, caught when it
                    // happens rather than at the ceiling: a replacement that
                    // came up short does not raise an error, it reaches the
                    // end of what it has and reports the track as over. That
                    // is a decisive no, and waiting out the rest of the window
                    // for it only delays the old stream coming back.
                    if (current.playbackState == Player.STATE_ENDED) return@withTimeoutOrNull false
                    delay(UPGRADE_PROVE_STEP_MS)
                }
                @Suppress("UNREACHABLE_CODE") false
            }
            if (agreed == true) return@launch
            if (agreed == null && lengthUnknown) {
                TrackLog.d(
                    "BitChord",
                    "upgrade for $mediaId kept: its source states no length to check against",
                    about = mediaId,
                )
                return@launch
            }
            val player = player ?: return@launch
            val item = player.currentMediaItem ?: return@launch
            if (item.mediaId != mediaId) return@launch
            // State and buffered position alongside the length: a replacement
            // that loaded and disagreed about the track looks identical here
            // to one that never loaded at all, and only the second is a fault
            // in the stream rather than a wrong match.
            TrackLog.w(
                "BitChord",
                "upgrade reverted: replacement reports ${player.duration}ms against " +
                    "${previousDuration}ms (state=${player.playbackState}, " +
                    "buffered=${player.bufferedPosition}ms)",
            )
            QualityUpgrade.forget(mediaId)
            // The FLAC/whatever claim recorded when the swap went out is no
            // longer what's playing — restore what was declared before it
            // (or clear it, if nothing was), so "stats for nerds" doesn't
            // keep calling the fallback lossless after the upgrade it
            // borrowed that claim from got reverted.
            if (previousFormat != null) {
                val prevSource = StreamChoice.of(mediaId)?.sourceConfigId?.let { SourceRegistry.config(it)?.displayName }
                    ?: if (StreamChoice.isSubstitute(mediaId)) "Module" else "YouTube"
                NerdStats.onSourceStream(mediaId, previousFormat, prevSource)
            } else {
                NerdStats.clearDeclared(mediaId)
            }
            swappingMediaId = mediaId
            val abandoned = item.localConfiguration?.uri
            player.replaceMediaItem(
                player.currentMediaItemIndex,
                item.buildUpon()
                    .setUri(previousUri)
                    // The item being reverted may have declared DASH/HLS for
                    // its upgrade. The previous stream must be sniffed afresh.
                    .setMimeType(null)
                    .build(),
            )
            player.seekTo(player.currentMediaItemIndex, position)
            player.prepare()
            // Whatever the replacement wrote is a prefix of a file nothing will
            // ever finish, under a key the *next* upgrade of this track would
            // key to as well — see [AudioCache.discardRendition]. Off the main
            // thread and behind the same pause a recovery takes, because the
            // source just released still holds the entry for a moment.
            abandoned?.let {
                launch(Dispatchers.IO) {
                    delay(RECOVERY_DELAY_MS)
                    AudioCache.discardRendition(it)
                }
            }
        }
    }

    /** What [resolveWithModulePriority] settled on. */

    internal sealed interface Resolved {
        data class Module(val stream: SourceStream) : Resolved
        data class YouTube(val url: String) : Resolved
    }

    /**
     * Resolves a YouTube-queued track by giving the sources ranked above
     * YouTube a bounded head start, and handing whatever they are still doing
     * to [QualityUpgrade] if YouTube has to start the track.
     *
     * The ranking had stopped meaning anything: this used to be an even race,
     * and YouTube's client walk answers in about a second while a module's
     * search takes several, so first-past-the-post was YouTube on essentially
     * every track — including tracks an addon was ordered above and did hold.
     * Reversing the finish line would trade that for a silent track on every
     * lookup that misses; [MODULE_HEAD_START_MS] is the compromise. While any
     * source outranks YouTube, its lookup is the only leg running for that
     * window. A module quick enough to answer inside it starts the track on
     * its own copy with no seam at all; one that answers later still gets the
     * mid-song upgrade below.
     *
     * The window ends the moment the lookup does, a miss included, so a source
     * that says "not here" quickly does not delay YouTube by the rest of it.
     * And when nothing outranks YouTube — a fresh install, addons off — there
     * is nothing to wait for at all: the fallback starts immediately and the
     * first note is as instant as it always was.
     *
     * The YouTube walk itself is still worth what it costs: it is coalesced
     * and cached (see [StreamResolver.resolve]), so a walk that ends up as
     * the upgrade's fallback has warmed the URL this track will want if the
     * module's copy fails later.
     *
     * A lookup that loses is not cancelled. It is handed over still running,
     * because it is not wrong, only late, and the thing it is about to return
     * is exactly the stream that would have played seamlessly had it been
     * quicker. It finishes on its own time and the track swaps up to it
     * mid-song, which is the trade this whole path exists to make: a short
     * break in the audio, in exchange for the listener hearing something now
     * rather than waiting in silence for the good copy.
     */
    private suspend fun resolveWithModulePriority(
        videoId: String,
        target: TrackMatcher.Target,
    ): Resolved {
        // A substitute already broke this track once — see
        // [StreamChoice.refuseSubstitutes]. Racing the modules again would find
        // the same catalogue holding the same unplayable URL, so there is
        // nothing to race: YouTube is the one answer here that hasn't failed.
        // Skipped entirely rather than merely deprioritised, because a lookup
        // that loses is handed to [QualityUpgrade] rather than dropped, and
        // handing over the search that just cost three attempts would only
        // schedule a fourth. With YouTube switched off the one answer that
        // hasn't failed is the one the switch forbids, so there is no answer.
        if (StreamChoice.substitutesRefused(videoId)) {
            if (!SourceRegistry.youtubeEnabled()) {
                throw java.io.IOException(
                    "YouTube Music is turned off and '${target.title}' failed on every other source",
                )
            }
            return Resolved.YouTube(StreamResolver.resolve(videoId))
        }
        NerdStats.onLosslessRaceStart(videoId)
        // Both legs are parented to the service's scope rather than to the
        // caller, so neither inherits whose track this is — see
        // [TrackLog.about]. Without it the module walk and the client walk both
        // log from a scope that knows nothing, which is most of what a resolve
        // has to say about itself.
        val lookup = scope.async(Dispatchers.IO + TrackLog.about(videoId)) {
            withTimeoutOrNull(SUBSTITUTE_TIMEOUT_MS) { SourceResolver.substituteForYouTube(target) }
        }
        val youtubeEnabled = SourceRegistry.youtubeEnabled()
        // Whether a head start is owed at all, answered from the source list
        // alone — no search — because it is what decides whether YouTube runs
        // now or after the window.
        val moduleCandidate = youtubeEnabled && SourceResolver.canSubstituteForYouTube()
        // Wrapped rather than thrown from: it is awaited only on the paths
        // that need it, and an async that fails without ever being awaited is
        // an unhandled exception in this service's scope.
        //
        // With YouTube off there is no fallback leg to start, but the failure
        // is put in the same place rather than in a second code path: every
        // branch below already treats "the fallback finished without a URL" as
        // "wait for the lookup", and then reads this result as the outcome
        // when the lookup had nothing.
        val fallback = scope.async(Dispatchers.IO + TrackLog.about(videoId)) {
            if (youtubeEnabled) {
                if (moduleCandidate) {
                    // The head start above, expressed as a wait on the lookup
                    // rather than a fixed sleep: it ends early when the lookup
                    // finishes — including when it misses — so only a slow
                    // lookup spends the window.
                    withTimeoutOrNull(MODULE_HEAD_START_MS) { lookup.join() }
                }
                runCatching { StreamResolver.resolve(videoId) }
            } else {
                Result.failure<String>(
                    java.io.IOException(
                        "YouTube Music is turned off and no other source could serve '${target.title}'",
                    ),
                )
            }
        }

        // First past the post. A null because [lookup] won is a module miss; a
        // null because [fallback] won means YouTube has a URL and the modules
        // are still looking — [lookup.isActive] below is what tells those
        // apart, which is the question the old head start answered by timing
        // out rather than by asking.
        val quick: SourceStream? = select {
            lookup.onAwait { it }
            // A fallback that finished without a URL has not won anything.
            //
            // This clause used to yield null unconditionally, which treats "the
            // YouTube walk is over" as "YouTube has a URL" — true only while
            // failing was the slow outcome. It no longer is: [StreamResolver]
            // now answers a known-unplayable track immediately, so the losing
            // leg crosses the line first and, before this, took the track down
            // with it while a module lookup that was about to succeed was still
            // running. Exactly the case in the report — an age-gated track that
            // YouTube would never serve and a catalogue that had it all along.
            fallback.onAwait { resolved -> if (resolved.isSuccess) null else lookup.await() }
        }

        // A manifest is returned like any other module answer, and its first
        // open is expected to fail. That is not a wasted attempt: the resolving
        // data source has recorded the URL in [StreamContainer], and
        // [replayAsManifest] rebuilds the item with the type declared — the
        // same path that makes a mid-track upgrade's DASH/HLS stream play.
        // Falling back to YouTube here instead (the old shape) meant the one
        // rendition the listener asked for — frequently the Atmos master —
        // was found, logged as substituted, and never opened at all.

        if (quick != null) {
            // The modules got there first, so the YouTube walk is genuinely
            // spare work now. Cancelling drops only this service's wait on it;
            // [StreamResolver] parents the walk itself elsewhere and lets it
            // finish into its own cache.
            fallback.cancel()
            // Everything that was asked for, ahead of the fallback: the
            // ordinary good case, and the one with no seam in it.
            if (!quick.belowRequest) {
                NerdStats.onLosslessRaceEnd(videoId)
                return Resolved.Module(quick)
            }
            // Less than was asked for — but a lossy copy from a module still
            // beats going back to YouTube for one. Worth a second look, and
            // with this lookup already finished that look starts from scratch.
            val settled = QualityUpgrade.settledForLess(
                mediaId = videoId,
                target = target,
                playing = quick.format,
                servedBy = quick.sourceConfigId,
            )
            if (!settled) NerdStats.onLosslessRaceEnd(videoId)
            return Resolved.Module(quick)
        }

        val url = fallback.await().getOrElse { failure ->
            // No stream came from anywhere: with YouTube off this is the
            // switch's ordinary outcome for a track nothing else holds, and
            // the badge has to go out with it rather than keep claiming a
            // search is still running over a track that is not going to play.
            NerdStats.onLosslessRaceEnd(videoId)
            throw failure
        }
        // Marked pending only here, with the fallback's own bitrate in hand:
        // that figure is the answer to "better than what?" the second look
        // measures candidates against, and it isn't known until the client
        // walk has picked a format. A lookup still running is handed over to
        // be waited on rather than repeated; one that already finished with
        // nothing leaves the second look to find its own candidates.
        val pending = QualityUpgrade.settledForLess(
            mediaId = videoId,
            target = target,
            inFlight = lookup.takeIf { lookup.isActive },
            playing = NerdStats.pickedBitrateKbps(videoId)?.let { StreamFormat(kbps = it) },
        )
        if (!pending) NerdStats.onLosslessRaceEnd(videoId)
        return Resolved.YouTube(url)
    }

    /**
     * Depth, rate and channel count for one stream, taken from the stream.
     *
     * Kept as a value rather than read field-by-field off [Format] because
     * for some containers the fields are not all in the same place — see
     * [measure].
     */
    private class Measured(
        val sampleRateHz: Int?,
        val channels: Int?,
        val bitDepth: Int?,
    ) {
        /**
         * What the samples cost per second once decoded, in kbps.
         *
         * `16-bit · 44.1 kHz · stereo` is 1411, `24-bit · 96 kHz · stereo` is
         * 4608 — the figures Tidal, Deezer and Apple Music all put next to a
         * lossless track, and the only bitrate that means anything for one.
         * A FLAC's *compressed* rate is a property of how compressible that
         * particular recording was, so two copies of the same master at the
         * same quality report different numbers and the comparison the reader
         * is trying to make doesn't survive it.
         *
         * Null unless all three are known: two thirds of this product is not
         * a bitrate.
         */
        val pcmBitrateKbps: Int?
            get() {
                val depth = bitDepth ?: return null
                val rate = sampleRateHz ?: return null
                val ch = channels ?: return null
                return (depth.toLong() * rate * ch / 1000).toInt().takeIf { it > 0 }
            }
    }

    /**
     * What the renderer was handed, with the gaps its container left filled in
     * from the stream's own header.
     *
     * A container is free not to state any of this, and one in use here
     * doesn't: Tidal's FLAC arrives inside MP4, whose audio sample entry
     * carries the sample rate as a 16.16 fixed-point field and is written
     * zero, the escape the FLAC-in-ISOBMFF spec allows precisely because the
     * real figure lives in the `dfLa` box below it. Media3 passes that box
     * through as initialization data without folding it back into the
     * `Format`, so `sampleRate` reached the stats line as 0 and `pcmEncoding`
     * as unset — `audio/flac 0.0kHz ?-bit`, on a track that is plain
     * 16-bit/44.1kHz and displayed as such everywhere else.
     *
     * Every figure here still comes from the bytes being decoded. This is not
     * a fallback to what a source claimed; it is the same stream read at the
     * one layer that always states it, because a FLAC frame cannot be decoded
     * without it.
     */
    private fun Format.measure(): Measured {
        val streamInfo = flacStreamInfo()
        // The renderer's PCM encoding first: it is the one that would show a
        // 24-bit master being truncated on the way to the sink, which is the
        // whole reason the figure is on screen. STREAMINFO describes the file,
        // so it can only answer what the file holds.
        //
        // Float is the exception, and has to be, because it is a carrier
        // rather than a measurement. `MediaCodecAudioRenderer.getMediaFormat`
        // asks the decoder for float output whenever the sink reports it can
        // take one, so a plain 16-bit/44.1kHz file comes back through this
        // path reading 32-bit exactly as readily as a master does — and then
        // gets called Hi-Res Lossless, and wears the shine under the
        // transport, on the strength of the container it happened to travel
        // in. Nothing about a float buffer says how many bits were in the
        // samples poured into it, so it is not asked.
        val rendererDepth = if (pcmEncoding == C.ENCODING_PCM_FLOAT) null else bitDepthOf(pcmEncoding)
        return Measured(
            sampleRateHz = sampleRate.takeIf { it > 0 } ?: streamInfo?.sampleRateHz,
            channels = channelCount.takeIf { it > 0 } ?: streamInfo?.channels,
            bitDepth = rendererDepth ?: streamInfo?.bitDepth,
        )
    }

    /** Sample rate, channel count and bit depth as a FLAC STREAMINFO block states them. */
    private class FlacStreamInfo(val sampleRateHz: Int, val channels: Int, val bitDepth: Int)

    /**
     * The STREAMINFO block carried in this format's initialization data, for a
     * FLAC stream that has one.
     *
     * The offset is found rather than assumed. Media3 hands the block over
     * with a `fLaC` marker in front of it from both the MP4 and the raw path,
     * but that is its business and not something worth depending on, so all
     * three shapes — marker, bare block header, bare body — are recognised by
     * looking for the header itself: a metadata block type of 0 (STREAMINFO)
     * followed by a 24-bit length of 34.
     */
    private fun Format.flacStreamInfo(): FlacStreamInfo? {
        if (sampleMimeType != MimeTypes.AUDIO_FLAC) return null
        val data = initializationData.firstOrNull() ?: return null
        fun byteAt(i: Int) = data[i].toInt() and 0xFF
        fun headerAt(i: Int) = data.size > i + 3 &&
            (byteAt(i) and 0x7F) == 0 &&
            byteAt(i + 1) == 0 && byteAt(i + 2) == 0 && byteAt(i + 3) == STREAM_INFO_BYTES
        val body = when {
            data.size >= 4 && String(data, 0, 4, Charsets.US_ASCII) == "fLaC" ->
                if (headerAt(4)) 8 else 4
            headerAt(0) -> 4
            else -> 0
        }
        if (data.size < body + STREAM_INFO_BYTES) return null
        fun at(i: Int) = byteAt(body + i)
        // STREAMINFO opens with two 16-bit block sizes and two 24-bit frame
        // sizes — ten bytes — and then packs, without alignment, a 20-bit
        // sample rate, a 3-bit channel count and a 5-bit sample depth, the
        // last two both stored one less than they mean.
        val sampleRate = (at(10) shl 12) or (at(11) shl 4) or (at(12) shr 4)
        val channels = ((at(12) shr 1) and 0x07) + 1
        val bitDepth = (((at(12) and 0x01) shl 4) or (at(13) shr 4)) + 1
        return FlacStreamInfo(sampleRate, channels, bitDepth).takeIf { sampleRate > 0 }
    }

    /**
     * Publishes what the decoder is really being fed, for "stats for nerds"
     * and for the quality badge above it.
     *
     * Everything the badge is decided on is measured off the stream in hand —
     * see [Measured] and [NerdStats.Snapshot.isLossless]. What a source said
     * it was about to send is carried alongside as [NerdStats.Snapshot.claimed]
     * and used for nothing but the mismatch note, because a claim is the one
     * thing that stays true after the stream it described has stopped playing.
     *
     * Bitrate is the awkward one. A lossless stream gets the rate its samples
     * decode to, which is a product of three figures already measured and is
     * the number a listener can compare between tracks. A lossy one gets the
     * container's, when the container states it — YouTube's WebM and MP4 do
     * not, so [Format.bitrate] arrives as `NO_VALUE` and the honest figure is
     * whatever named this stream instead. The source's own figure comes ahead
     * of YouTube's because a track can have both: one resolved through YouTube
     * and then upgraded to a module stream mid-song has a stale 160 sitting in
     * [NerdStats.pickedBitrateKbps] describing audio that stopped playing
     * several seconds ago. Anything still unknown is left null for the UI to
     * omit — better a shorter line than a made-up number.
     */
    private fun isLocalPlayback(mediaId: String, mediaItem: MediaItem?): Boolean {
        if (mediaId.startsWith("content://") || mediaId.startsWith("file://") || mediaId.startsWith("/")) {
            return true
        }
        val uri = mediaItem?.localConfiguration?.uri
        if (uri != null && (uri.scheme == "file" || uri.scheme == "content")) {
            return true
        }
        val requestUri = mediaItem?.requestMetadata?.mediaUri
        if (requestUri != null && (requestUri.scheme == "file" || requestUri.scheme == "content")) {
            return true
        }
        // Not local on the strength of what the item *claims*. These extras
        // name a file on disk, not the source this session is playing from,
        // and reading them that way reported "Local Storage" in the stats of a
        // track that was streaming from the network — which is also why a
        // downloaded track could show a bitrate badge for a file it was not
        // playing.
        //
        // A `bitchord://` uri is a *stream*, and is answered as such. This used
        // to fall back to the download record — "a downloaded track streamed,
        // so it must be local" — which was reading the old policy rather than
        // the item. There are only two ways an item gets here: it was built for
        // a track with no file (not local), or its file was traded up for a
        // lossless copy from a source ([QualityUpgrade]), which is the one case
        // where calling it Local Storage is exactly backwards.
        val scheme = uri?.scheme
        if (scheme != null) return false
        return Downloads.verifiedSavedUri(mediaId) != null
    }

    private fun currentSourceName(mediaId: String?, mediaItem: MediaItem?): String? {
        val id = mediaId ?: return null
        if (isLocalPlayback(id, mediaItem)) {
            return "Local Storage"
        }

        // 1. Forced upgrade stream on active playback URI
        val uri = mediaItem?.localConfiguration?.uri
        if (uri != null) {
            QualityUpgrade.forcedStream(uri)?.let { upgraded ->
                val name = upgraded.sourceConfigId?.let { SourceRegistry.config(it)?.displayName }
                if (!name.isNullOrBlank()) return name
            }
        }

        // 2. Exact recorded source for this media item
        val exactRecorded = NerdStats.exactSourceFor(id)
        if (!exactRecorded.isNullOrBlank()) return exactRecorded

        // 3. Source-backed track key (e.g. src:<configId>::<trackId>)
        val sourceTrack = SourceRegistry.parseTrackKey(id)
        if (sourceTrack != null) {
            val config = SourceRegistry.config(sourceTrack.first)
            if (config != null) return config.displayName
            return "Unknown"
        }

        // 4. Stream substitution (e.g. YouTube substituted by addon)
        StreamChoice.of(id)?.let { serving ->
            val name = serving.sourceConfigId?.let { SourceRegistry.config(it)?.displayName }
                ?: if (StreamChoice.isSubstitute(id)) "Module" else null
            if (!name.isNullOrBlank()) return name
        }

        // 5. Virtual bitchord://source?s=... playback URI
        if (uri?.authority == "source") {
            val configId = uri.getQueryParameter("s")
            val name = configId?.let { SourceRegistry.config(it)?.displayName }
            if (!name.isNullOrBlank()) return name
            return "Unknown"
        }

        // 6. Non-prefixed mediaId fallback to recorded source if any
        val recorded = NerdStats.sourceFor(id)
        if (!recorded.isNullOrBlank()) return recorded

        // 7. YouTube video ID
        if (id.length == 11 || uri?.getQueryParameter("v") != null) {
            return "YouTube"
        }

        return "Unknown"
    }

    private fun resolveLocalUri(mediaId: String, mediaItem: MediaItem?): Uri? {
        val directUriStr = when {
            mediaId.startsWith("content://") || mediaId.startsWith("file://") -> mediaId
            mediaId.startsWith("/") -> "file://$mediaId"
            else -> null
        }
        if (directUriStr != null) return Uri.parse(directUriStr)

        val localConfigUri = mediaItem?.localConfiguration?.uri
        if (localConfigUri != null && (localConfigUri.scheme == "file" || localConfigUri.scheme == "content")) {
            return localConfigUri
        }

        val requestUri = mediaItem?.requestMetadata?.mediaUri
        if (requestUri != null && (requestUri.scheme == "file" || requestUri.scheme == "content")) {
            return requestUri
        }

        val extras = mediaItem?.mediaMetadata?.extras
        val localUriStr = extras?.getString(EXTRA_LOCAL_URI)
        if (!localUriStr.isNullOrBlank()) {
            return Uri.parse(localUriStr)
        }

        val localPath = extras?.getString(EXTRA_LOCAL_PATH)
        if (!localPath.isNullOrBlank()) {
            return Uri.fromFile(java.io.File(localPath))
        }

        val downloadedUri = Downloads.verifiedSavedUri(mediaId)
        if (downloadedUri != null) {
            return Uri.parse(downloadedUri)
        }

        return null
    }

    private fun resolveLocalBitrate(mediaId: String, mediaItem: MediaItem?) {
        if (!isLocalPlayback(mediaId, mediaItem)) return
        if (localBitrateCache.containsKey(mediaId)) return

        val uri = resolveLocalUri(mediaId, mediaItem) ?: return
        scope.launch(Dispatchers.IO) {
            val reading = runCatching { extractLocalBitrate(uri) }.getOrNull()
            if (reading != null && reading.kbps > 0) {
                localBitrateCache[mediaId] = reading
                withContext(Dispatchers.Main) {
                    if (player?.currentMediaItem?.mediaId == mediaId) {
                        publishNerdStats()
                    }
                }
            }
        }
    }

    /**
     * A local file's encoded bitrate, measured off the file itself.
     *
     * The measurement is ArchiveTune's, ported: open the file descriptor,
     * hand it to `android.media.MediaExtractor`, and read the audio track's
     * own format — `KEY_BIT_RATE` and `KEY_SAMPLE_RATE` — straight out of
     * the container (ArchiveTune `PlayerConnection.extractLocalAudioProperties`).
     * That is the rate the file's track format actually states, which for a
     * locally stored file is a fact about its bytes rather than a promise
     * from a server.
     *
     * One thing ArchiveTune never had to defend against, this pipeline
     * does: a FLAC written by a lossless provider can state the PCM data
     * rate of the *master* — 1411 kbps for CD — in the sample entry the
     * track format reads, which is exactly how a downloaded file once
     * showed 1411 here while its bytes averaged 879. So the extracted figure
     * passes [ContainerBitrate.isPlausibleEncodedBitrate] first; a claim
     * sitting at the master's PCM rate is refused and the file falls to the
     * honest last resort below.
     *
     * The last resort is the file's own size over its own duration —
     * true arithmetic on the file, but not a measurement of the audio, so
     * it is published as DERIVED, and only when the extractor could not
     * produce a plausible track-format rate at all. The pre-made 1411
     * claim is never published in any rung.
     */
    private fun extractLocalBitrate(uri: Uri): LocalBitrateReading? {
        val extractor = MediaExtractor()
        try {
            contentResolver.openFileDescriptor(uri, "r")?.use { descriptor ->
                extractor.setDataSource(descriptor.fileDescriptor)
                var durationMs: Long? = null
                var sizeBytes: Long? = descriptor.statSize.takeIf { it > 0 }
                for (i in 0 until extractor.trackCount) {
                    val track = extractor.getTrackFormat(i)
                    val mime = track.getString(MediaFormat.KEY_MIME) ?: continue
                    if (!mime.startsWith("audio/")) continue
                    if (durationMs == null && track.containsKey(MediaFormat.KEY_DURATION)) {
                        durationMs = track.getLong(MediaFormat.KEY_DURATION) / 1_000L
                    }
                    val bitrateBps = if (track.containsKey(MediaFormat.KEY_BIT_RATE)) {
                        track.getInteger(MediaFormat.KEY_BIT_RATE).toLong()
                    } else {
                        0L
                    }
                    if (bitrateBps > 0) {
                        val sampleRate = if (track.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                            track.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        } else {
                            null
                        }
                        val channels = if (track.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                            track.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        } else {
                            null
                        }
                        val bitDepth = if (track.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                            pcmBitDepthOf(track.getInteger(MediaFormat.KEY_PCM_ENCODING))
                        } else {
                            null
                        }
                        if (ContainerBitrate.isPlausibleEncodedBitrate(bitrateBps, sampleRate, channels, bitDepth)) {
                            return LocalBitrateReading(
                                kbps = ((bitrateBps + 500L) / 1_000L).toInt(),
                                provenance = TelemetryProvenance.MEASURED,
                            )
                        }
                    }
                    // An implausible or absent track-format rate: the
                    // measurement is refused, not laundered — fall to the
                    // size-over-duration last resort below.
                    break
                }
                // Last resort, DERIVED: the file's own size over its own
                // duration, only when the track format had nothing
                // plausible to say. Its duration, read off the audio track
                // the extractor already parsed.
                val duration = durationMs ?: retrieverDurationMs(uri)
                if (sizeBytes != null && duration != null) {
                    ContainerBitrate.averageKbpsFromSizeAndDuration(sizeBytes, duration)?.let {
                        return LocalBitrateReading(it, TelemetryProvenance.DERIVED)
                    }
                }
            }
        } finally {
            runCatching { extractor.release() }
        }
        return null
    }

    /** Duration only — the retriever's bitrate key is the 1411 lie's original route in and is never read. */
    private fun retrieverDurationMs(uri: Uri): Long? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(this@PlaybackService, uri)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
        } catch (error: Exception) {
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    /** PCM depth of a `KEY_PCM_ENCODING` value, null where it names no integer PCM width. */
    private fun pcmBitDepthOf(encoding: Int): Int? = when (encoding) {
        AudioFormat.ENCODING_PCM_8BIT -> 8
        AudioFormat.ENCODING_PCM_16BIT -> 16
        AudioFormat.ENCODING_PCM_24BIT_PACKED -> 24
        AudioFormat.ENCODING_PCM_32BIT, AudioFormat.ENCODING_PCM_FLOAT -> 32
        else -> null
    }

    /**
     * Publishes what the source said about this track, before the decoder has
     * said anything about it.
     *
     * The Now Playing badge is read off [NerdStats.current], and that
     * snapshot was only ever written when the renderer reported a format —
     * which is *after* the decoder has been configured, and on a stream the
     * decoder cannot configure, never. An Atmos track therefore spent its
     * first seconds reading as ordinary lossy audio, and on a device with no
     * Dolby decoder it read that way for good.
     *
     * Only the immersive claim is published this way, and only until the
     * measurement replaces it — [publishNerdStats] writes over it the moment
     * the renderer speaks. Nothing else is claimed from here: the lossless
     * badge has its own rule, and its own reasons, in
     * [NerdStats.Snapshot.isLossless].
     */
    private fun publishClaimedFormat(mediaId: String?) {
        val claimed = NerdStats.declaredFormat(mediaId) ?: return
        if (!claimed.isDolbyAtmos) return
        NerdStats.current.value = NerdStats.Snapshot(
            mimeType = null,
            bitrateKbps = null,
            sampleRateHz = claimed.sampleRateHz,
            channels = null,
            bitDepth = null,
            claimed = claimed,
            sourceName = currentSourceName(mediaId, player?.currentMediaItem),
        )
    }

    private fun publishNerdStats() {
        val player = player ?: return
        val mediaId = player.currentMediaItem?.mediaId
        // The renderer keeps describing the outgoing track until it has read a
        // sample of the incoming one, and reports a read-ahead item's format
        // before the queue reaches it — see [audioFormatFor]. A snapshot built
        // from either labelled one track with another's codec, rate and
        // bitrate. Until the renderer speaks for this track, build from what
        // the source claimed alone; the format listener and the progress
        // sampler both ask again.
        val format = player.audioFormat.takeIf { mediaId == null || audioFormatFor == mediaId }
        val measured = format?.measure()
        // DSD reaches the renderer already decimated to PCM (DsdExtractor), so
        // its sample mime is `audio/raw`; the extractor leaves `dsd64` and the
        // like in `codecs`, and that is the name worth showing — with the DSD
        // stream's own bitrate and rate (2.8224 MHz for DSD64) rather than the
        // 176.4 kHz PCM it became.
        val dsd = format?.codecs?.takeIf { it.startsWith("dsd") }
        val dsdRateHz = dsd?.removePrefix("dsd")?.toIntOrNull()?.times(44_100)
        val isLossless = dsd != null || NerdStats.isLosslessMime(format?.sampleMimeType)
        val isRawPcm = NerdStats.isRawPcm(format?.sampleMimeType)
        val pcmDataRate = measured?.pcmBitrateKbps

        // The bitrate chain, honest rung by honest rung:
        //
        // 1. MEASURED — decoder-input bytes over the media time they cover
        //    ([measuredBitrate]), local files and network streams alike.
        //    This is the true measured bitrate the owner demanded: the
        //    Poweramp figure, bytes actually flowing, never the lossless
        //    source's pre-made 1411 kbps claim and never a guess.
        // 2. A local file's own track-format rate, extracted with
        //    MediaExtractor (ArchiveTune's measurement, ported) — MEASURED
        //    when the container stated a plausible encoded rate, DERIVED
        //    when only the file's size over its duration could say.
        // 3. The renderer's Format, but only for a lossy codec — AUTHORITATIVE.
        //    A lossless stream's Format/claim is where the pre-made 1411
        //    came from, and it stays barred from this chain entirely; the
        //    true PCM decode rate has its own row below.
        // 4. The resolver's declared/picked figure, lossy only — DERIVED.
        // 5. Raw PCM's data rate — DERIVED; for uncompressed audio the
        //    encoded rate genuinely is the PCM rate.
        // Anything else is UNKNOWN and the sheet prints "—" rather than a
        // made-up number.
        val liveMeasuredKbps = mediaId?.let { measuredBitrate.measuredKbps(it) }
        val localReading = mediaId?.let { localBitrateCache[it] }
        val resolverKbps = NerdStats.resolverBitrateKbps(mediaId)
        val (bitrate, provenance) = when {
            liveMeasuredKbps != null ->
                Pair(liveMeasuredKbps, TelemetryProvenance.MEASURED)
            localReading != null ->
                Pair(localReading.kbps, localReading.provenance)
            !isLossless && dsd == null && format?.averageBitrate != null && format.averageBitrate > 0 ->
                Pair((format.averageBitrate + 500) / 1000, TelemetryProvenance.AUTHORITATIVE)
            !isLossless && dsd == null && format?.bitrate != null && format.bitrate > 0 ->
                Pair((format.bitrate + 500) / 1000, TelemetryProvenance.AUTHORITATIVE)
            // A claim is usable as an encoded bitrate only when the codec is
            // lossy: a lossy source declares the compressed rate it actually
            // serves (Opus at 147, AAC at 320). A lossless source declares
            // the PCM data rate of the master — 1411 kbps for CD — which is
            // not the encoded rate of the file and was shown as one: a
            // downloaded FLAC read 1411 here while its bytes averaged 879.
            // The lossless claim stays in [NerdStats.Snapshot.claimed], where
            // it is labelled a claim, and the true PCM figure has its own
            // row.
            // See [NerdStats.resolverBitrateKbps] for why YouTube's pick is
            // not read over a stream some other source declared.
            !isLossless && dsd == null && resolverKbps != null ->
                Pair(resolverKbps, TelemetryProvenance.DERIVED)
            dsd == null && isRawPcm && pcmDataRate != null ->
                Pair(pcmDataRate, TelemetryProvenance.DERIVED)
            else ->
                Pair(null, TelemetryProvenance.UNKNOWN)
        }

        NerdStats.current.value = NerdStats.Snapshot(
            mimeType = dsd?.let { "audio/$it" } ?: format?.sampleMimeType,
            bitrateKbps = bitrate,
            bitrateProvenance = provenance,
            pcmDataRateKbps = if (isLossless) pcmDataRate else null,
            sampleRateHz = dsdRateHz ?: measured?.sampleRateHz,
            channels = measured?.channels,
            bitDepth = if (dsd != null) 1 else if (isLossless) measured?.bitDepth else null,
            claimed = NerdStats.declaredFormat(mediaId),
            sourceName = currentSourceName(mediaId, player.currentMediaItem),
            container = when (format?.containerMimeType) {
                "audio/x-dsf" -> "DSF"
                "audio/x-dff" -> "DFF"
                else -> null
            },
        )
    }

    /** Serialize only the bounded window needed for a future cold-start resume. */
    private fun saveQueueSnapshot(player: ExoPlayer) {
        if (ListenTogether.state.value.inParty) return
        if (player.mediaItemCount == 0) {
            persistedQueueStart = 0
            LastPlayed.clear()
            return
        }
        val range = LastPlayed.window(player.mediaItemCount, player.currentMediaItemIndex)
        if (range.isEmpty()) return
        persistedQueueStart = range.first
        LastPlayed.saveQueue(
            songs = range.map { player.getMediaItemAt(it).toSong() },
            index = player.currentMediaItemIndex - range.first,
        )
        savePlaybackState(player)
    }

    /** Make the newly installed radio queue the durable cold-start boundary. */
    private fun saveQueueSnapshotImmediately(player: ExoPlayer) {
        if (ListenTogether.state.value.inParty) return
        if (player.mediaItemCount == 0) {
            persistedQueueStart = 0
            LastPlayed.clearImmediately()
            return
        }
        val range = LastPlayed.window(player.mediaItemCount, player.currentMediaItemIndex)
        if (range.isEmpty()) return
        persistedQueueStart = range.first
        // Only the window is stored, so only the window is converted. This runs
        // on the main looper when a radio queue lands; converting every item
        // out of the player first was an O(queue) walk for at most 76 rows.
        LastPlayed.saveQueueImmediately(
            songs = range.map { player.getMediaItemAt(it).toSong() },
            index = player.currentMediaItemIndex - range.first,
            positionMs = player.currentPosition,
        )
    }

    /** Drop every service-side reference that could resurrect the former queue. */
    private fun beginRadioQueue() {
        cancelPendingSpotifyQueueAppends()
        crossfade?.onSkipRequested()
        autoplayLoadJob?.cancel()
        autoplayLoadJob = null
        // A station keeps the playing song, which still names the Auto folder
        // it came from: a pending page of that folder would land behind it.
        clearAutoContinuation()
        autoplaySeed = null
        repeatAllStash = emptyList()
        repeatAllStashSeed = null
        sessionSongHistory.clear()
        persistedQueueStart = 0
        LastPlayed.clearImmediately()
    }

    /** Persist index and position without touching or serializing queue contents. */
    private fun savePlaybackState(player: ExoPlayer) {
        if (player.mediaItemCount == 0) return
        LastPlayed.savePlaybackState(
            index = player.currentMediaItemIndex - persistedQueueStart,
            positionMs = player.currentPosition,
        )
    }

    /** Restore the bounded queue without preparing or resolving a stream. */
    private fun restoreLastQueue(player: ExoPlayer): Boolean {
        val last = LastPlayed.load() ?: return false
        persistedQueueStart = 0
        player.setMediaItems(last.songs.map { it.toMediaItem() }, last.index, last.positionMs)
        return true
    }

    /**
     * PCM sample depth the renderer settled on, in bits.
     *
     * This is the figure that decides whether a hi-res file is being played as
     * one. A 24-bit FLAC whose renderer reports 16-bit PCM has been truncated
     * somewhere between the decoder and the sink, and no other number on the
     * stats line would show it — the sample rate and the codec both survive
     * that unharmed.
     *
     * `ENCODING_INVALID` and `NO_VALUE` mean the renderer hasn't said, which is
     * common for pass-through and for formats decoded straight to float, and
     * is reported as unknown rather than as a failure.
     */
    private fun bitDepthOf(pcmEncoding: Int): Int? = when (pcmEncoding) {
        C.ENCODING_PCM_8BIT -> 8
        C.ENCODING_PCM_16BIT, C.ENCODING_PCM_16BIT_BIG_ENDIAN -> 16
        C.ENCODING_PCM_24BIT, C.ENCODING_PCM_24BIT_BIG_ENDIAN -> 24
        C.ENCODING_PCM_32BIT, C.ENCODING_PCM_32BIT_BIG_ENDIAN -> 32
        C.ENCODING_PCM_FLOAT -> 32
        else -> null
    }

    /**
     * Tell the home-screen widgets what is playing.
     *
     * Kept out of [saveQueue] even though every caller does both: that one also
     * runs from the per-second sampler in [reportProgress], and pushing a bitmap
     * to the launcher once a second would be a lot of work to redraw the same
     * picture.
     *
     * [playing] overrides what the player reports, for the one caller that knows
     * better than it does — teardown, where the player is still nominally set to
     * play right up to the moment it is released.
     */
    private fun publishWidgetState(playing: Boolean? = null) {
        val exoPlayer = player ?: return
        val current = exoPlayer.currentMediaItem
        if (current == null) {
            // The queue is empty: the tile and widgets must stop showing the
            // last track as playing. A null with items still queued is a
            // playlist being swapped in, and keeps what is shown.
            val shown = MediaWidgetSnapshot.load(this)
            if (MediaWidgetSnapshot.shouldClear(hasCurrentItem = false, queuedItems = exoPlayer.mediaItemCount, shownHasTrack = shown.hasTrack)) {
                MediaWidgetSnapshot.save(this, MediaWidgetSnapshot.EMPTY)
                MediaWidget.refresh(this)
            }
            return
        }
        val song = current.toSong()
        // LikeState only knows ratings this process has seen: a fresh service
        // started from the widget or a restart has none until something seeds
        // it. Unknown is not "not liked", so keep what was last published for
        // this same track rather than emptying a heart that was right.
        val liked = LikeState.overrides.value[song.videoId]?.let { it == LikeStatus.LIKE }
            ?: MediaWidgetSnapshot.load(this).takeIf { it.mediaId == song.videoId }?.isLiked
            ?: false
        MediaWidgetSnapshot.save(
            this,
            MediaWidgetSnapshot(
                mediaId = song.videoId,
                title = song.title,
                artist = song.artist,
                artworkUrl = song.thumbnailUrl,
                // playWhenReady, not isPlaying — see MediaWidgetSnapshot.isPlaying.
                isPlaying = playing ?: exoPlayer.playWhenReady,
                hasPrevious = exoPlayer.hasPreviousMediaItem(),
                hasNext = exoPlayer.hasNextMediaItem(),
                isLiked = liked,
                shuffleEnabled = QueueShuffle.enabled.value,
            ),
        )
        MediaWidget.refresh(this)
    }

    private var foreignCachePurgeJob: Job? = null

    /**
     * Lets go of whatever an addon or module served, and whatever Automix
     * downloaded only to analyse, for tracks the queue has moved past — see
     * [AudioCache.dropForeignEntries].
     *
     * Delayed so a crossfade has finished with the outgoing track, and a
     * run of skips collapses into one pass. The tracks around the playhead
     * are kept: they may still be read, seeked through or analysed.
     */
    /**
     * The tracks around the playhead, whose bytes may still be read, seeked
     * through or analysed: the one before the current track, the current one,
     * [FOREIGN_CACHE_KEEP_AHEAD] after it, and whatever the spare player holds.
     */
    private fun playheadWindow(): Set<String> = buildSet {
        val exoPlayer = player ?: return@buildSet
        exoPlayer.currentMediaItem?.mediaId?.let(::add)
        val current = exoPlayer.currentMediaItemIndex
        if (current != C.INDEX_UNSET) {
            val window = (current - 1)..(current + FOREIGN_CACHE_KEEP_AHEAD)
            for (index in window) {
                if (index in 0 until exoPlayer.mediaItemCount) add(exoPlayer.getMediaItemAt(index).mediaId)
            }
        }
        spare?.currentMediaItem?.mediaId?.let(::add)
    }

    private fun scheduleForeignCachePurge() {
        foreignCachePurgeJob?.cancel()
        foreignCachePurgeJob = scope.launch {
            delay(FOREIGN_CACHE_PURGE_DELAY_MS)
            if (player == null) return@launch
            val keep = playheadWindow()
            AudioCache.dropForeignEntries(keep)
            retireInactivePins(keep)
        }
    }

    /**
     * Lets tracks away from the playhead leave a source that has been switched
     * off. Their cache entry goes first, then their pin, so the next open
     * resolves afresh instead of being served the old source's pin by
     * [StreamChoice.remember]. Tracks near the playhead finish on the source
     * they started on: their entry may still be read or written, and two
     * servers' bytes in one entry is the corruption the pin exists to prevent.
     *
     * The window is read again after the drop, because the playhead can move
     * onto one of these tracks while it runs. A track that did, or whose entry
     * could not be dropped, keeps its pin and is handed over at a later purge.
     */
    private suspend fun retireInactivePins(keep: Set<String>) {
        val configs = SourceRegistry.configs.value
        val enabled = configs.filter { it.enabled }.mapTo(mutableSetOf()) { it.id }
        val youtubeIds = configs.filter { it.kind == SourceKind.YOUTUBE }.mapTo(mutableSetOf()) { it.id }
        val stale = StreamChoice.inactivePins(enabled, SourceRegistry.youtubeEnabled(), keep, youtubeIds)
        StreamChoice.handOver(stale, AudioCache::dropEntriesOf, ::playheadWindow, AudioCache.writerGate)
    }

    /**
     * Hands the cache the queue ahead of the one playing: [AudioCache.QUEUE_DEPTH]
     * tracks is more than it does anything with, but it decides that, not this.
     *
     * With music-only on, the next track is looked up in the catalogue while it
     * is still next, and the queue is rewritten to hold the catalogue track
     * instead of the video row it was matched from. Doing it here rather than
     * when the track starts playing is what makes the next track arrive as
     * music: a video row carries the video's own audio, has no beat analysis
     * for the mix to plan against, and wears a frame from a music video
     * instead of the record's sleeve. Converted in advance it is an ordinary
     * music track from its first sample — eligible for the lossless copy,
     * eligible for AutoMix, and wearing the album art.
     */
    private fun prefetchAround(player: ExoPlayer) {
        val nextIndex = player.nextMediaItemIndex
        val upcomingSongs = if (nextIndex != C.INDEX_UNSET) {
            val end = (nextIndex + AudioCache.QUEUE_DEPTH - 1).coerceAtMost(player.mediaItemCount - 1)
            (nextIndex..end).map { index -> player.getMediaItemAt(index).toSong() }
        } else {
            emptyList()
        }
        // So whatever read-ahead writes for these can be named in the Cached
        // songs folder; its own requests carry nothing but an id.
        AudioCache.noteSongs(upcomingSongs)
        val preferAudio = AppSettings.preferMusicOnly.value
        val request = preferAudio to upcomingSongs.map { it.videoId }
        if (request == preferredPrefetchRequest) return
        preferredPrefetchRequest = request
        preferredPrefetchJob?.cancel()

        val next = upcomingSongs.firstOrNull()
        if (!preferAudio || next?.isVideo != true) {
            preferredPrefetchJob = null
            warmUpcoming(player, nextIndex)
            return
        }

        // Do not warm the video's bytes while its catalogue lookup is in
        // flight: if that lookup succeeds, playback will ask for a different
        // media id and every byte spent on the video would be wasted. An
        // unchanged result is the fallback and is warmed on the same path.
        AudioCache.cancel()
        preferredPrefetchJob = scope.launch {
            val preferred = runCatching { YtMusicRepository.resolveAudio(next) }
                .onFailure {
                    TrackLog.d(
                        "BitChord",
                        "music-only queue warm-up fell back to video: ${it.message}",
                        about = next.videoId,
                    )
                }
                .getOrDefault(next)
            if (preferredPrefetchRequest != request) return@launch
            if (preferred.videoId != next.videoId && !preferred.isVideo) {
                replaceUpcomingWithCatalogueTrack(player, nextIndex, next, preferred)
            }
            warmUpcoming(player, nextIndex)
        }
    }

    /**
     * Warms the queue ahead of the player.
     *
     * Read from the player rather than from the snapshot taken before the
     * catalogue lookup: the item may have been rewritten in the meantime, and
     * the bytes worth warming are the ones the rewritten item will ask for.
     */
    private fun warmUpcoming(player: ExoPlayer, nextIndex: Int) {
        if (nextIndex == C.INDEX_UNSET) return
        val end = (nextIndex + AudioCache.QUEUE_DEPTH - 1).coerceAtMost(player.mediaItemCount - 1)
        if (nextIndex !in 0..end) return
        val items = (nextIndex..end).map { player.getMediaItemAt(it) }
        val songs = items.map { it.toSong() }
        AudioCache.noteSongs(songs)
        AudioCache.prefetchQueue(
            items.map { item ->
                // The title, artist and runtime the item was built with —
                // see [Song.toMediaItem]. Read from the queued item because
                // read-ahead has no other way to reach this metadata.
                AudioCache.Upcoming(
                    mediaId = item.mediaId,
                    target = TrackMatcher.targetOf(item.toSong()),
                    uri = item.localConfiguration?.uri,
                )
            },
        )
    }

    /**
     * Puts the catalogue track in the queue in place of the video row it was
     * matched from.
     *
     * The entry keeps the queue identity of the row it replaces, so the
     * playlist the listener built survives the swap and the "switch to the
     * video" action still has its original to go back to.
     */
    private fun replaceUpcomingWithCatalogueTrack(
        player: ExoPlayer,
        index: Int,
        videoSong: Song,
        audio: Song,
    ) {
        if (index !in 0 until player.mediaItemCount) return
        if (player.currentMediaItemIndex == index) return
        // A version swap is rewriting the queue right now; a second writer
        // would race it.
        if (swappingMediaId != null) return
        val item = player.getMediaItemAt(index)
        if (item.mediaId != videoSong.videoId) return
        val replacement = audio.copy(
            queueTier = videoSong.queueTier,
            queueEntryId = videoSong.queueEntryId,
            radioName = videoSong.radioName,
            playbackSource = videoSong.playbackSource,
            playbackSourceType = videoSong.playbackSourceType,
            playbackSourceId = videoSong.playbackSourceId,
            setVideoId = videoSong.setVideoId,
            // Still a music-video row underneath, as the manual swap keeps it:
            // what keeps video-origin rows out of a loop mix (see VideoRowAutomix).
            isVideoOrigin = true,
        ).toMediaItem()
        player.replaceMediaItem(index, replacement)
        TrackLog.d(
            "BitChord",
            "queued '${audio.title}' in place of the video row",
            about = videoSong.videoId,
        )
    }

    /** Stops both rendition selection and byte read-ahead, and makes resume retry. */
    private fun cancelPrefetch() {
        preferredPrefetchRequest = null
        preferredPrefetchJob?.cancel()
        preferredPrefetchJob = null
        AudioCache.cancel()
    }

    /**
     * The sampler's job, alive only while the session player is playing. Every
     * figure below is wall-clock or played-time evidence, so a tick with no
     * audio behind it is a wake-up that records nothing.
     */
    private var progressJob: Job? = null

    /**
     * Feeds played-seconds to [PlaybackTracker]. The tracker can't read the
     * player itself — ExoPlayer is confined to this thread — and a history
     * entry with no watchtime behind it barely registers as a listen, so the
     * sampling has to come from here.
     */
    /**
     * A Cast receiver started or stopped playing. The phone's player is held
     * paused while the receiver is the speaker, so its own isPlaying callback
     * never starts the sampler: this does, so that listening on the speaker
     * reaches the listening record too.
     */
    private fun onRemotePlaying(playing: Boolean) {
        if (playing) {
            reportProgress()
        } else if (player?.isPlaying != true) {
            stopProgressReporting()
            // Paused on the speaker: close the gap like a local pause does.
            ListeningRecorder.onStopped()
        }
    }

    private fun reportProgress() {
        if (progressJob?.isActive == true) return
        progressJob = scope.launch {
            // Whether the last tick counted listening on the Cast receiver.
            var remoteSampling = false
            while (isActive) {
                // Re-read every tick rather than captured once: the session
                // moves between two players, and a sampler pinned to the one
                // that happened to be first would go on reporting a player that
                // has been silent since the last crossfade.
                val player = this@PlaybackService.player
                if (player != null && player.isPlaying) {
                    lastPositionSeconds = player.currentPosition / 1000
                    player.currentMediaItem?.mediaId?.let {
                        PlaybackTracker.onProgress(it, lastPositionSeconds)
                        // The played-time half of the true-bitrate meter —
                        // see [measuredBitrate]. This loop is the only
                        // place that samples the position exactly while
                        // audio is coming out, which is what makes its
                        // deltas honest played time.
                        measuredBitrate.onPlayTick(
                            mediaId = it,
                            positionMs = player.currentPosition,
                            elapsedRealtimeMs = SystemClock.elapsedRealtime(),
                        )
                    }
                    // The device's own listening record — see [ListeningRecorder],
                    // which counts wall-clock time between ticks rather than
                    // reading the position. This loop is the only place in the app
                    // that ticks exactly while audio is coming out, which is what
                    // makes it the right place to count from.
                    player.currentMediaItem?.toSong()?.let {
                        ListeningRecorder.onSample(it, player.duration)
                    }
                    // Only two primitive preference values. Queue JSON is
                    // written from onTimelineChanged, never from this loop.
                    savePlaybackState(player)
                    // The renderer can settle on its format a moment after the
                    // track change, which no callback of ours follows up on.
                    publishNerdStats()
                    // The backstop for the second look. The callbacks that
                    // start it fire at moments a track may not be resolved
                    // yet — the resolve happens on the loader thread when the
                    // source is opened, which for a track skipped to directly
                    // is after its own transition has been and gone. Cheap to
                    // repeat: it returns immediately unless the track is
                    // pending and nothing is already looking.
                    lookForBetterCopy(player)
                } else if (castPlayback.active) {
                    // On the receiver the phone's player is held paused on
                    // purpose and the receiver owns the clock, so the branch
                    // above never runs. The receiver's own isPlaying is the
                    // tick here; the phone's current item is the receiver's
                    // track (it follows the receiver), and the receiver knows
                    // the real length.
                    val playingRemotely = castPlayback.isPlaying
                    if (playingRemotely) {
                        player?.currentMediaItem?.toSong()?.let {
                            val length = castPlayback.durationMs.takeIf { d -> d != C.TIME_UNSET && d > 0 }
                                ?: (player?.duration ?: 0L)
                            ListeningRecorder.onSample(it, length)
                        }
                    } else if (remoteSampling) {
                        ListeningRecorder.onStopped()
                    }
                    remoteSampling = playingRemotely
                } else if (remoteSampling) {
                    remoteSampling = false
                    ListeningRecorder.onStopped()
                }
                delay(PROGRESS_SAMPLE_MS)
            }
        }
    }

    private fun stopProgressReporting() {
        progressJob?.cancel()
        progressJob = null
    }

    /**
     * Pause when the sleep timer runs out, fading the music out over its last
     * [SleepTimer.FADE_OUT_DURATION_MS] first when [AppSettings.sleepTimerFadeOut]
     * is on.
     *
     * `collectLatest` is what makes re-setting the timer work: the pending wait
     * is cancelled and restarted on the new deadline instead of both firing.
     * A cancel or a reset mid-fade lands in the `finally`, which turns the
     * player back up.
     */
    /** The gain the sleep fade has the session player at, while it runs; null otherwise. */
    @Volatile
    private var sleepFadeGain: Float? = null

    /**
     * The sleep timer's pause at its deadline: the receiver's confirmed and
     * retried while casting; locally the player and, for a quality-upgrade
     * overlap still running, the standby too.
     */
    private suspend fun pauseSleepTimerOutput() {
        SleepTimer.pauseAtDeadline(
            castActive = { castPlayback.active },
            confirmCastPause = castPlayback::pauseAndConfirm,
            pauseLocal = {
                val active = player
                active?.pause()
                spare?.takeIf { it !== active }?.pause()
            },
        )
    }

    private fun watchSleepTimer() {
        scope.launch {
            // Re-armed when the fade switch changes too, so it applies to the
            // countdown already running: the same deadline, faded or not.
            SleepTimer.schedule(AppSettings.sleepTimerFadeOut).collectLatest { schedule ->
                if (schedule == null) return@collectLatest
                val deadline = schedule.deadline
                // The player this timer turned down, if it did. Only that one
                // is turned back up: the crossfade owns both players' volume
                // the rest of the time, and resetting it whenever a timer is
                // cancelled would cut into a blend it is running.
                var faded: ExoPlayer? = null
                try {
                    val fadeMs = schedule.fadeMs
                    val wait = deadline - SystemClock.elapsedRealtime() - fadeMs
                    if (wait > 0) delay(wait)
                    // Fades the receiver over what is left before [deadline] and
                    // pauses it there. True when the timer is done with; false
                    // when playback is back on the phone, whose path takes over.
                    suspend fun castFade(): Boolean {
                        // The receiver is what is playing, and the phone's
                        // player is held paused: the fade is the song's own
                        // volume on the receiver, put back after the pause.
                        val fade = SleepTimer.fadeOutCast(
                            volume = if (fadeMs > 0) castPlayback.streamVolume() else null,
                            spanMs = deadline - SystemClock.elapsedRealtime(),
                            stepMs = SleepTimer.CAST_FADE_STEP_MS,
                            now = SystemClock::elapsedRealtime,
                            castActive = { castPlayback.active },
                            playing = { castPlayback.playWhenReady },
                            pause = castPlayback::pauseAndConfirm,
                        )
                        if (fade == SleepTimer.CastFade.PAUSE_FAILED) {
                            TrackLog.d("BitChordSleepTimer", "the Cast receiver never confirmed the sleep timer's pause")
                        }
                        return when (SleepTimer.afterCastFade(fade, castActiveNow = castPlayback.active)) {
                            SleepTimer.AfterCastFade.CANCEL -> {
                                SleepTimer.cancel()
                                true
                            }
                            // The listener paused: the timer still stands. Whatever
                            // is playing at the deadline (resumed, or moved) is paused then.
                            SleepTimer.AfterCastFade.WAIT_DEADLINE -> {
                                val left = deadline - SystemClock.elapsedRealtime()
                                if (left > 0) delay(left)
                                pauseSleepTimerOutput()
                                SleepTimer.cancel()
                                true
                            }
                            // On the phone now (moved during the fade, the pause or the
                            // restore): the local path below fades and pauses it at the
                            // same deadline.
                            SleepTimer.AfterCastFade.CONTINUE_LOCAL -> false
                        }
                    }
                    if (castPlayback.active && castFade()) return@collectLatest
                    if (fadeMs > 0) {
                        // No new blend from here on — see [SleepTimer.fadingOut].
                        // One already running owns the volumes until it lands,
                        // so the fade starts after it, over what time is left,
                        // rather than jumping the new track down mid-rise. A
                        // version swap's or quality upgrade's fade is waited out
                        // the same way: both write the two players' volumes too.
                        // Only the fade itself, not a swap still fetching and
                        // measuring: that goes in at the faded level once
                        // [SleepTimer.fadingOut] is set, and waiting it out
                        // could leave no time to fade at all.
                        SleepTimer.fadingOut = true
                        while ((crossfade?.isTransitioning() == true ||
                                versionSwapFading || SleepTimer.upgradeBlending) &&
                            SystemClock.elapsedRealtime() < deadline
                        ) {
                            delay(FADE_STEP_MS)
                        }
                        val span = deadline - SystemClock.elapsedRealtime()
                        while (span > 0) {
                            // Casting began mid-fade: what the listener hears is
                            // the receiver now. The phone's player goes back to
                            // full (it is held paused while casting) and the
                            // receiver is faded over what is left of the span,
                            // to the same deadline.
                            if (castPlayback.active) {
                                sleepFadeGain = null
                                SleepFadeLevel.gain = 1f
                                faded?.volume = 1f
                                faded = null
                                if (castFade()) return@collectLatest
                            }
                            val left = (deadline - SystemClock.elapsedRealtime()).coerceAtLeast(0L)
                            val gain = SleepTimer.fadeVolume(left, span)
                            sleepFadeGain = gain
                            // Under bit-perfect the player's volume is held at
                            // unity: the sinks fade the samples from this instead.
                            SleepFadeLevel.gain = gain
                            player?.let {
                                it.volume = gain
                                faded = it
                            }
                            if (left <= 0L) break
                            delay(FADE_STEP_MS)
                        }
                    }
                    // While casting, the phone's player is already held paused
                    // and the receiver is what is playing, so that is what stops.
                    // Locally, the standby too: a quality-upgrade overlap still
                    // running at the deadline would otherwise play on at its
                    // blend volume until the upgrade loop copies the pause over.
                    // Wherever playback is now: a local fade that ended with the
                    // session moved to a receiver gets the confirmed Cast pause.
                    pauseSleepTimerOutput()
                    SleepTimer.cancel()
                } finally {
                    SleepTimer.fadingOut = false
                    sleepFadeGain = null
                    SleepFadeLevel.gain = 1f
                    // The player the fade last turned down: after a rebuild, the
                    // replacement (see [rebuildPlayers]), never a released one.
                    (player?.takeIf { faded != null } ?: faded)?.volume = 1f
                }
            }
        }
    }

    /**
     * Buffers as far ahead as a whole track rather than a rolling window.
     *
     * Media3's audio default stops loading at 13 buffer segments — around 830kB,
     * or 40 seconds of a 160kbps stream — and everything past that is fetched
     * only as playback consumes it. Since the data source writes through to
     * [AudioCache], how far ahead the player loads is also how much of the
     * track ends up on disk, and a seek past the buffered part is the one that
     * has to wait on the network.
     *
     * This matters for the track playback *starts* on. Everything after it is
     * on disk in full before it is reached, read ahead while it was still the
     * queued track — a first track has had no such chance.
     *
     * The byte ceiling is what governs; the duration is set past any song so
     * that it never becomes the binding constraint.
     *
     * Two further departures from the defaults, both about how long the
     * listener waits for sound:
     *
     *  - **Back buffer.** Media3 keeps nothing behind the playhead, so a seek
     *    *backwards* drops the buffer and reloads, while a seek forwards lands
     *    in samples already held. Half a minute of history closes that gap for
     *    the seek people actually make — nudging back a few seconds to catch a
     *    lyric — and it is deliberately no longer than that. The byte ceiling
     *    above counts *everything* the player holds, history included, so a
     *    back buffer wide enough to keep a whole track would spend the entire
     *    read-ahead budget on audio already heard: past the ceiling, loading
     *    stops, and since every second played moves a second from the front of
     *    the buffer to the back, the total never falls again and it never
     *    restarts. Read-ahead collapses and the track stalls every couple of
     *    seconds for the rest of its length. Seeking further back than this
     *    window is a disk read anyway, not a network one — [AudioCache] has
     *    written every byte already played.
     *  - **Thresholds to (re)start playback.** The defaults — 2.5s of audio
     *    before starting, 5s before resuming after a rebuffer — are sized for
     *    streaming video over a network that might stall again. Here the bytes
     *    are usually already on disk, so those seconds are spent waiting on a
     *    buffer that fills instantly and are simply dead air after a seek.
     *    Resuming is given more room than starting: a stall means the network
     *    is genuinely struggling, and coming back with a second of audio in
     *    hand only buys the next stall.
     */
    private fun farBufferingLoadControl() = DefaultLoadControl.Builder()
        .setBufferDurationsMs(
            DefaultLoadControl.DEFAULT_MIN_BUFFER_MS,
            /* maxBufferMs = */ FAR_BUFFER_MS,
            /* bufferForPlaybackMs = */ START_PLAYBACK_MS,
            /* bufferForPlaybackAfterRebufferMs = */ RESUME_PLAYBACK_MS,
        )
        .setTargetBufferBytes(FAR_BUFFER_BYTES)
        .setBackBuffer(/* backBufferDurationMs = */ BACK_BUFFER_MS, /* retainBackBufferFromKeyframe = */ true)
        .build()

    /**
     * Renderers whose audio sink only skips silence worth skipping.
     *
     * Media3's stock threshold is 100ms, which eats the breaths, rests and
     * pre-chorus beats *inside* a song — the setting reads as "make the music
     * sound rushed" rather than "trim dead air". A second-long floor leaves
     * musical pauses alone and still collapses the run-in and run-out of a
     * track. Everything else about the chain stays default, so
     * `skipSilenceEnabled` keeps driving it as before.
     */
    private fun silenceSkippingRenderers(
        sing: VocalCutProcessor,
        spatial: SpatialAudioProcessor,
        simAtmos: SimulatedAtmosProcessor,
        equalizer: EqualizerProcessor,
        jamesDsp: JamesDspProcessor,
        transition: TransitionFilterProcessor,
        loudness: LoudnessProcessor,
    ) = object : DefaultRenderersFactory(this) {
        init {
            // Do not force PCM_FLOAT onto an OEM speaker mixer merely because
            // the preference asks for it. External routes are allowed to open
            // float without advertising it — a Bluetooth device advertises
            // PCM16 because its codec encoder sits behind the mixer — and the
            // sink falls back to PCM16 by itself if the track will not open.
            //
            // Which way this cuts is worth stating, because it reads backwards:
            // float is what *preserves* a hi-res source rather than what
            // embellishes it, since it is the only AudioTrack encoding Media3
            // will open that carries a 24-bit sample intact.
            setEnableAudioFloatOutput(configuredFloatOutput)
            // A platform decoder that initialises and then cannot carry the
            // format should not be the end of the track. Media3 will try the
            // next decoder the selector offered, which on an E-AC-3 JOC
            // stream is regularly the software E-AC-3 core behind it. The
            // alternative is a decoder-init error that spends the recovery
            // budget and lands on YouTube — no Atmos badge, no surround.
            setEnableDecoderFallback(true)
            // c2.sec.flac.decoder produces one extra 232.2ms timestamp
            // advance per decoded buffer when Media3 requests float PCM.
            // Decode FLAC through the platform software codec on affected Samsung devices.
            setMediaCodecSelector { mimeType, requiresSecureDecoder, requiresTunnelingDecoder ->
                if (mimeType == MimeTypes.AUDIO_ALAC && bundledFfmpegDecodesAlac()) {
                    // ALAC never goes to the platform decoder.
                    //
                    // The note on the renderer list below says FFmpeg is there
                    // for "a track no platform decoder takes: ALAC everywhere" —
                    // which was only ever true on a device whose platform ships
                    // no ALAC decoder. A device that has one takes it, and the
                    // one on a GSI image does: `c2.mtk.alac.decoder` initialises
                    // on a 24-bit stream, plays about a second of it at a crawl,
                    // and then dies with a MediaCodec state error
                    // ("releaseOutputBuffer() is valid only at Executing
                    // states"). The player reads that as a broken stream and
                    // answers by falling back to YouTube's lossy copy, so a
                    // hi-res lossless track becomes a 128kbps one a second in.
                    //
                    // The reference player decodes ALAC with FFmpeg and has
                    // neither the crawl nor the crash. So the platform decoder
                    // is refused for ALAC outright, and the bundled FFmpeg
                    // takes it — but only when it is actually there to take it.
                    emptyList()
                } else if (mimeType == MimeTypes.AUDIO_MPEG && bundledFfmpegDecodes(MimeTypes.AUDIO_MPEG)) {
                    // MP3 never goes to the platform decoder either.
                    //
                    // MP3 is always a software decode, so nothing is lost by
                    // taking it out of the shared codec service: the bundled
                    // FFmpeg is libmp3lame, the reference decoder, and it does
                    // not live in a service another client can take the
                    // resources of.
                    //
                    // Which is what happens to a podcast. The platform decoder
                    // is initialised, the analyser asks for the same decoder a
                    // second later to measure the very episode the listener is
                    // hearing, and the codec service — one instance of
                    // `c2.mtk.mp3.decoder` at a time on that image — hands the
                    // first one's resources to the second. The episode then
                    // fails with `ERROR_CODE_DECODING_RESOURCES_RECLAIMED`
                    // and again with `ERROR_CODE_DECODING_FAILED`, and is
                    // retried three times before it plays at all.
                    //
                    // A crossfade is two players at once, which is two decoders
                    // of the same format by design, so the same thing happens
                    // there without anything to blame.
                    //
                    // So MP3 is refused to the platform decoder outright, the
                    // way ALAC is, and the analyser keeps the platform's
                    // decoder to itself.
                    emptyList()
                } else if (mimeType in ffmpegDecoderMimes && bundledFfmpegDecodes(mimeType)) {
                    // A format whose platform decoder was taken away by the
                    // system and did not come back. The bundled FFmpeg takes it
                    // from here; see [ffmpegDecoderMimes].
                    emptyList()
                } else {
                    val selector = if (mimeType == MimeTypes.AUDIO_FLAC) {
                        MediaCodecSelector.PREFER_SOFTWARE
                    } else {
                        MediaCodecSelector.DEFAULT
                    }
                    val candidates = selector.getDecoderInfos(
                        mimeType,
                        requiresSecureDecoder,
                        requiresTunnelingDecoder,
                    )
                    if (mimeType == MimeTypes.AUDIO_FLAC) {
                        candidates.filterNot { AudioOutputPolicy.isUnsafeFloatFlacDecoder(it.name) }
                    } else {
                        candidates
                    }
                }
            }
        }

        /**
         * Whether the bundled FFmpeg can decode ALAC.
         *
         * Asked before the platform decoder is refused for ALAC: refusing it
         * on a build with no software decoder would leave the format with no
         * decoder at all, which is worse than the platform one.
         */
        private fun bundledFfmpegDecodesAlac(): Boolean =
            bundledFfmpegDecodes(MimeTypes.AUDIO_ALAC)

        // FFmpeg after the MediaCodec renderer, so it only gets a track no
        // platform decoder takes: ALAC everywhere, and AC-4 and Dolby Digital
        // (Plus, Atmos) on phones without Dolby's own decoder. Atmos then plays
        // as its 5.1 bed, folded down to stereo — the object layer needs
        // Dolby's decoder, which is the only thing that can read it.
        // Same sink as the MediaCodec renderer, so the DSP chain and the
        // precision path see no difference between the two.
        override fun buildAudioRenderers(
            context: Context,
            extensionRendererMode: Int,
            mediaCodecSelector: MediaCodecSelector,
            enableDecoderFallback: Boolean,
            audioSink: AudioSink,
            eventHandler: Handler,
            eventListener: AudioRendererEventListener,
            out: ArrayList<Renderer>,
        ) {
            // The platform's own Immersive renderer, first. Android's Dolby
            // HAL and Spatializer are what decode E-AC-3 JOC with the object
            // layer intact and with hardware dialogue normalization; the
            // bundled FFmpeg after this chain decodes only the 5.1 core. Let
            // the stock renderer take it and a phone that advertises a JOC
            // decoder it cannot actually initialise never reaches the other
            // path at all.
            //
            // Restricted to the Dolby and spatial mimes so every ordinary
            // codec still falls straight through to the stock MediaCodec
            // renderer below it — this changes only what a Dolby stream is
            // handed to first. This is the same shape another player uses,
            // and it is what makes its Atmos support work on phones whose
            // vendor image ships only the E-AC-3 core.
            out.add(
                object : MediaCodecAudioRenderer(
                    context,
                    mediaCodecSelector,
                    enableDecoderFallback,
                    eventHandler,
                    eventListener,
                    audioSink,
                ) {
                    private val logged = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

                    override fun supportsFormat(
                        mediaCodecSelector: MediaCodecSelector,
                        format: Format,
                    ): Int {
                        val mime = format.sampleMimeType?.lowercase(Locale.ROOT).orEmpty()
                        val dolbyOrSpatial = mime.contains("eac3") || mime.contains("ec-3") ||
                            mime.contains("ac-3") || mime.contains("ac3") || mime.contains("ac4") ||
                            mime.contains("mha1") || mime.contains("mhm1")
                        if (!dolbyOrSpatial) {
                            return RendererCapabilities.create(C.FORMAT_UNSUPPORTED_TYPE)
                        }
                        val support = super.supportsFormat(mediaCodecSelector, format)
                        // One line per mime per process: the owner's log then
                        // says whether the platform decoder exists at all, and
                        // whether the software core below is what will play it.
                        if (logged.add("$mime:$support")) {
                            TrackLog.i(
                                "ATMOS",
                                "platform renderer for $mime ${format.channelCount}ch/" +
                                    "${format.sampleRate}Hz: ${describeSupport(support)}",
                            )
                        }
                        return support
                    }
                },
            )
            super.buildAudioRenderers(
                context,
                extensionRendererMode,
                mediaCodecSelector,
                enableDecoderFallback,
                audioSink,
                eventHandler,
                eventListener,
                out,
            )
            out.add(FfmpegAudioRenderer(eventHandler, eventListener, audioSink))
        }

        /** The support level in [capabilities], without the adaptive/decoder flags around it. */
        private fun describeSupport(capabilities: Int): String =
            when (RendererCapabilities.getFormatSupport(capabilities)) {
                C.FORMAT_HANDLED -> "handled by the platform"
                C.FORMAT_EXCEEDS_CAPABILITIES -> "platform decoder present but exceeds capabilities"
                C.FORMAT_UNSUPPORTED_SUBTYPE -> "no platform decoder; software path takes it"
                C.FORMAT_UNSUPPORTED_TYPE -> "not this renderer's type"
                else -> "support=$capabilities"
            }

        override fun buildAudioSink(
            context: Context,
            enableFloatOutput: Boolean,
            enableAudioTrackPlaybackParams: Boolean,
        ): AudioSink {
            val defaultSink = DefaultAudioSink.Builder(context)
                .setEnableFloatOutput(enableFloatOutput)
                // Speed handled by the AudioTrack itself on a float-capable
                // route, rather than by Sonic. `DefaultAudioSink.configure`
                // appends `audioProcessorChain.getAudioProcessors()` — which is
                // where Sonic lives — only on its 16-bit branch; the float
                // branch gets the format converter and nothing else. With the
                // stock flag, changing speed on a float route therefore left
                // the audio playing at 1x while `getMediaDuration` went on
                // scaling, so the position clock drifted away from the sound.
                // AudioTrack's own playback params work on either branch.
                //
                // Silence skipping is in that same dropped chain and has no
                // such escape hatch; the equaliser screen says so, and the
                // equaliser itself is unaffected because it runs upstream in
                // [PrecisionAudioSink], not here.
                .setEnableAudioTrackPlaybackParams(
                    enableAudioTrackPlaybackParams || enableFloatOutput,
                )
                .setAudioProcessorChain(
                    DefaultAudioSink.DefaultAudioProcessorChain(
                        emptyArray<AudioProcessor>(),
                        SilenceSkippingAudioProcessor(
                            MIN_SILENCE_US,
                            SilenceSkippingAudioProcessor.DEFAULT_SILENCE_RETENTION_RATIO,
                            SilenceSkippingAudioProcessor.DEFAULT_MAX_SILENCE_TO_KEEP_DURATION_US,
                            SilenceSkippingAudioProcessor.DEFAULT_MIN_VOLUME_TO_KEEP_PERCENTAGE,
                            SilenceSkippingAudioProcessor.DEFAULT_SILENCE_THRESHOLD_LEVEL,
                        ),
                        SonicAudioProcessor(),
                    ),
                )
                .build()

            // Transition filtering last of the three: widening is a
            // property of the track, and a bass swap that ran before it
            // would have its own low end fed back in by the crossfeed —
            // or, once the equaliser is in the chain, by whatever the
            // listener's low band was set to. The equaliser sits between
            // them for the same reason: it belongs to the listener and
            // the whole session, while the transition filter belongs to
            // one handoff and has to have the last word on it.
            val dspChain = DspChain(sing, spatial, simAtmos, equalizer, jamesDsp, transition, loudness)
            return PrecisionAudioSink(
                delegate = defaultSink,
                dspChain = dspChain,
                enableFloatOutput = enableFloatOutput,
                preferredOutputEncodingProvider = { format -> resolvePreferredOutputEncoding(format) },
                // Read per buffer by the sink, not captured once: the switch
                // takes effect on the next decoder buffer and needs no rebuild
                // of the player when the output encoding itself is unchanged.
                bitPerfect = { AppSettings.bitPerfect.value },
                // The mixer-free output for bit-perfect playback. Today the
                // userspace USB session, when a DAC has granted access. The
                // sink only engages it at the source rate; anything else stays
                // on AudioTrack and says so.
                exclusiveSession = { chosenExclusiveSession() },
                // Do not attempt a claim until there is a DAC on the bus and
                // the listener has granted direct access. The sink re-reads
                // this per buffer, so a grant while a track plays is adopted.
                exclusiveWanted = { chosenExclusiveSession() != null },
                // A decoded Float32 buffer cannot name the source's depth on
                // its own; the stream's own figure is the honest hint for the
                // wire format (otherwise the DAC alt falls back to 16-bit).
                bitDepthHint = {
                    NerdStats.current.value?.bitDepth
                        ?: currentAudioInputFormat?.let { bitDepthOf(it.pcmEncoding) }
                },
                // Which of the two sinks the listener can hear, told by the
                // role its transition filter currently holds — [activeFilter]
                // and [spareFilter] trade places at every handoff. Only the
                // audible one writes telemetry, so the idle player's reset
                // cannot publish "not exact" over the playing track's verdict.
                isAudible = { transition === activeFilter },
            )
        }
    }

    /**
     * Push current settings onto a player. Called for both: whichever one is
     * idle right now is the one the next transition will start a song on, so it
     * cannot be left on stale settings.
     */
    private fun applySettings(player: ExoPlayer) {
        player.skipSilenceEnabled = AppSettings.skipSilence.value
        player.setPlaybackSpeed(AppSettings.playbackSpeed.value)
        // Restore persisted shuffle and repeat states on startup. Assign both
        // values: Android can destroy and recreate the service while retaining
        // this process, so QueueShuffle's process-wide object may still hold
        // the previous service instance's value. Only assigning `true` made a
        // stale enabled state consume the first tap meant to enable Shuffle.
        QueueShuffle.setEnabled(AppSettings.shuffleEnabled.value)
        // ExoPlayer's own shuffle stays off: the app shuffles by reordering the
        // queue, and this mode would play that queue in a hidden random order.
        player.shuffleModeEnabled = false
        // The session reports the app's shuffle to controllers (see
        // SessionPlayer.getShuffleModeEnabled), and a controller predicting
        // Next walks the timeline's shuffle order. Unshuffled, that order is
        // the queue itself, which is what the app's shuffle plays.
        player.setShuffleOrder(ShuffleOrder.UnshuffledShuffleOrder(player.mediaItemCount))
        player.repeatMode = AppSettings.repeatMode.value
    }

    /**
     * What the pipeline last reported, for when the live [Format] carries no
     * usable rate or channel count of its own. Guessing 48 kHz here is what made
     * a 176.4 kHz stream negotiate itself down, so the real last-known value is
     * worth reaching for before giving up.
     */
    private fun lastReportedSampleRateHz(): Int? {
        val status = AudioOutputStatus.current.value
        return NerdStats.current.value?.sampleRateHz?.takeIf { it > 0 }
            ?: status.actualSampleRateHz?.takeIf { it > 0 }
            ?: status.negotiationResult?.output?.sampleRateHz?.takeIf { it > 0 }
    }

    private fun lastReportedChannelCount(): Int? {
        val status = AudioOutputStatus.current.value
        return NerdStats.current.value?.channels?.takeIf { it > 0 }
            ?: status.negotiationResult?.output?.channelCount?.takeIf { it > 0 }
    }

    /**
     * Applies the user's USB-DAC preference through the public Android routing
     * API. This does not bypass the system USB driver: it intentionally lets
     * Android negotiate only formats the connected DAC actually advertises.
     */
    private fun applyOutputRoute() {
        val manager = audioManager ?: return
        val usb = preferredUsbDevice()
        val chosen = AudioRouting.infoFor(manager, AudioRouting.selectedId.value)
        val preferred = chosen ?: usb.takeIf { AppSettings.preferUsbDac.value }
        eachPlayer { it.setPreferredAudioDevice(preferred) }

        val activeDevice = resolveActiveOutputDevice()
        val routeKind = resolveActiveRouteKind(activeDevice)

        val format = currentAudioInputFormat
        val measured by lazy(LazyThreadSafetyMode.NONE) { format?.measure() }
        val sampleRate = format?.sampleRate?.takeIf { it > 0 }
            ?: measured?.sampleRateHz?.takeIf { it > 0 }
            ?: lastReportedSampleRateHz()
        val channels = format?.channelCount?.takeIf { it > 0 }
            ?: measured?.channels?.takeIf { it > 0 }
            ?: lastReportedChannelCount()
            ?: 2
        val directSupport = if (sampleRate != null) {
            DirectAudioProbe.probeDirectSupport(
                audioManager = manager,
                sampleRateHz = sampleRate,
                channelCount = channels,
                activeDevice = activeDevice,
            )
        } else {
            DirectAudioProbe.DirectSupport.NONE
        }
        val btTelemetry = if (routeKind == AudioRouting.Kind.BLUETOOTH) bluetoothTracker.telemetry.value else null
        val floatEnabled = shouldEnableFloatOutput()

        AudioOutputStatus.publish(
            manager = manager,
            requestedPcmMode = AudioOutputPolicy.requestedPcmMode(
                AppSettings.outputPcmMode.value,
                AppSettings.bitPerfect.value,
            ),
            preferred = activeDevice,
            floatEnabled = floatEnabled,
            routeKind = routeKind,
            directSupport = directSupport,
            bluetoothTelemetry = btTelemetry,
        )

        // While the integer-precision mixer session is open it owns the
        // framework's preference; asking here for the sink's Float32/PCM16
        // would replace it under the playing track.
        if (!mixerSession.isOpen) AudioOutputStatus.publishBitPerfectMixer(
            BitPerfectMixer.apply(
                manager = manager,
                device = activeDevice,
                enabled = AppSettings.bitPerfect.value,
                sampleRateHz = sampleRate,
                channelCount = channels,
                // The request has to name what the sink will actually write:
                // a float preference against a PCM16 track is converted at the
                // seam exactly as a PCM16 preference against a float one.
                sinkEncoding = if (floatEnabled) {
                    AudioFormat.ENCODING_PCM_FLOAT
                } else {
                    AudioFormat.ENCODING_PCM_16BIT
                },
                // The platform view of the same attributes the tracks carry:
                // the mixer preference only applies to playback that matches it.
                audioAttributes = AUDIO_ATTRIBUTES.platformAudioAttributes,
            ),
        )

        if (format != null) {
            resolvePreferredOutputEncoding(format)
        }
    }

    private fun resolvePreferredOutputEncoding(format: Format): PcmEncoding? {
        val manager = audioManager ?: return null
        val activeDevice = resolveActiveOutputDevice()
        val routeKind = resolveActiveRouteKind(activeDevice)

        if (routeKind == AudioRouting.Kind.PHONE) {
            return PcmEncoding.PCM_16BIT
        }

        val inputFormat = currentAudioInputFormat ?: format
        val measuredFormat = format.measure()
        val measuredInput by lazy(LazyThreadSafetyMode.NONE) {
            if (inputFormat === format) measuredFormat else inputFormat.measure()
        }

        // No rate from the stream and none ever reported means nothing is known
        // yet: negotiating against a guessed rate would publish that guess as
        // fact. Leave the encoding to the sink's own fallback instead.
        val sampleRate = format.sampleRate.takeIf { it > 0 }
            ?: inputFormat.sampleRate.takeIf { it > 0 }
            ?: measuredFormat.sampleRateHz?.takeIf { it > 0 }
            ?: measuredInput.sampleRateHz?.takeIf { it > 0 }
            ?: lastReportedSampleRateHz()
            ?: return null

        val channels = format.channelCount.takeIf { it > 0 }
            ?: inputFormat.channelCount.takeIf { it > 0 }
            ?: measuredFormat.channels?.takeIf { it > 0 }
            ?: measuredInput.channels?.takeIf { it > 0 }
            ?: lastReportedChannelCount()
            ?: 2
        val bitDepth = measuredFormat.bitDepth
            ?: measuredInput.bitDepth
            ?: NerdStats.current.value?.bitDepth ?: when (inputFormat.pcmEncoding) {
            C.ENCODING_PCM_32BIT -> 32
            C.ENCODING_PCM_24BIT -> 24
            C.ENCODING_PCM_FLOAT -> 32
            else -> when (format.pcmEncoding) {
                C.ENCODING_PCM_32BIT -> 32
                C.ENCODING_PCM_24BIT -> 24
                C.ENCODING_PCM_FLOAT -> 32
                else -> 16
            }
        }

        val sourceEncoding = if (inputFormat.sampleMimeType != null && inputFormat.sampleMimeType != "audio/raw") {
            inputFormat.sampleMimeType!!
        } else {
            format.sampleMimeType ?: "audio/raw"
        }

        val source = SourceDescriptor(
            encoding = sourceEncoding,
            sampleRateHz = sampleRate,
            channelCount = channels,
            bitDepth = bitDepth,
        )

        val directSupport = DirectAudioProbe.probeDirectSupport(
            audioManager = manager,
            sampleRateHz = sampleRate,
            channelCount = channels,
            activeDevice = activeDevice,
        )
        val btTelemetry = if (routeKind == AudioRouting.Kind.BLUETOOTH) bluetoothTracker.telemetry.value else null

        val advertisedEncodings = activeDevice?.encodings?.toList() ?: emptyList()
        val advertisedSampleRates = activeDevice?.sampleRates?.toList() ?: emptyList()

        val negotiation = OutputNegotiator.negotiate(
            source = source,
            decoderName = AudioOutputStatus.current.value.decoderName,
            sampleRateHz = sampleRate,
            channelCount = channels,
            routeKind = routeKind,
            deviceName = activeDevice?.productName?.toString()?.ifBlank { null } ?: "System default",
            advertisedEncodings = advertisedEncodings,
            advertisedSampleRates = advertisedSampleRates,
            requestedMode = AudioOutputPolicy.requestedPcmMode(
                AppSettings.outputPcmMode.value,
                AppSettings.bitPerfect.value,
            ),
            directSupport = directSupport,
            bluetoothTelemetry = btTelemetry,
            delegateSupportsFloat = shouldEnableFloatOutput(),
            // Never, on any route. `DefaultAudioSink.configure` inserts either
            // `ToFloatPcmAudioProcessor` or `ToInt16PcmAudioProcessor` for every
            // linear-PCM input encoding, so there is no packed-24-bit AudioTrack
            // to be had through it however loudly the device advertises one.
            // Claiming otherwise here selected a 24-bit path that Media3 then
            // silently re-converted, costing an extra quantization and leaving
            // this readout naming a bit depth that was never written.
            delegateSupportsPcm24 = false,
        )

        AudioOutputStatus.publishNegotiation(negotiation)

        return negotiation.output.encoding
    }

    private fun requestOutputReconfiguration() {
        outputReconfigureJob?.cancel()
        outputReconfigureJob = scope.launch {
            // Replacing two renderers during a blend would cut one half of it.
            // Wait for the short transition to settle, then swap the engine.
            while (crossfade?.isTransitioning() == true) delay(50)
            val requestedFloat = shouldEnableFloatOutput()
            if (requestedFloat == configuredFloatOutput) {
                applyOutputRoute()
            } else {
                rebuildPlayersForOutput(requestedFloat)
            }
        }
    }

    /**
     * Whether the bundled FFmpeg can decode [mimeType].
     *
     * Asked before the platform decoder is refused for a format: refusing it
     * on a build with no software decoder would leave the format with no
     * decoder at all, which is worse than the platform one.
     */
    private fun bundledFfmpegDecodes(mimeType: String): Boolean = runCatching {
        FfmpegLibrary.isAvailable() && FfmpegLibrary.supportsFormat(mimeType)
    }.getOrElse {
        TrackLog.w("BitChord", "could not query the bundled decoder for $mimeType — ${it.message}")
        false
    }

    /**
     * Rebuilds Media3's immutable AudioSink configuration without restarting the
     * app or service. Queue, item, position and play state are transferred
     * to the replacement player; the old AudioTrack is released only after the
     * MediaSession points at the new one.
     */
    private fun rebuildPlayersForOutput(enableFloat: Boolean) {
        rebuildPlayers(
            reason = "live output switch: ${if (enableFloat) "PCM_FLOAT" else "PCM_16BIT"}",
        ) {
            configuredFloatOutput = enableFloat
        }
    }

    /**
     * Rebuilds the players after the platform's decoder was lost, so that the
     * bundled FFmpeg takes the format from the next attempt on.
     *
     * A rebuild and not a re-prepare, because the renderers are chosen when the
     * tracks are selected — and the tracks are selected once, when the item is
     * put on the player. Refusing the platform decoder afterwards says nothing
     * to a player that has already chosen one.
     */
    private fun rebuildPlayersForDecoder(mime: String) {
        rebuildPlayers(reason = "decoder fallback: $mime is the bundled FFmpeg's now")
    }

    /**
     * The rebuild itself: a new pair of players with the same queue, the same
     * position and the same play state, and the old ones released.
     */
    private fun rebuildPlayers(reason: String, configure: () -> Unit = {}) {
        val oldActive = player ?: return
        val oldSpare = spare ?: return
        val items = List(oldActive.mediaItemCount) { oldActive.getMediaItemAt(it) }
        val index = oldActive.currentMediaItemIndex.takeIf { it != C.INDEX_UNSET } ?: 0
        val position = oldActive.currentPosition.coerceAtLeast(0L)
        val playWhenReady = oldActive.playWhenReady
        val repeatMode = oldActive.repeatMode

        oldActive.playWhenReady = false
        crossfade?.release()
        oldActive.removeListener(playbackListener)
        oldActive.removeAnalyticsListener(formatListener)

        configure()
        activeFilter = transitionFilterA
        spareFilter = transitionFilterB
        val newActive = buildPlayer(
            singProcessorA,
            spatialAudioProcessorA,
            simAtmosProcessorA,
            equalizerProcessorA,
            jamesDspProcessorA,
            transitionFilterA,
            loudnessA,
            ownsSession = true,
        )
        val newSpare = buildPlayer(
            singProcessorB,
            spatialAudioProcessorB,
            simAtmosProcessorB,
            equalizerProcessorB,
            jamesDspProcessorB,
            transitionFilterB,
            loudnessB,
            ownsSession = false,
        )
        player = newActive
        spare = newSpare
        newSpare.audioSessionId = newActive.audioSessionId
        AppSettings.audioSessionId.value = newActive.audioSessionId
        applySettings(newActive)
        applySettings(newSpare)
        newActive.repeatMode = repeatMode
        applyEqualizer()
        applySpatialAudioEnabled()
        applySimulatedAtmosEnabled()
        if (items.isNotEmpty()) {
            newActive.setMediaItems(items, index.coerceIn(items.indices), position)
            // By hand, because the listener is attached below this: the
            // transition `setMediaItems` fires lands before anything is
            // listening, so the ordinary setup path in [onTrackBecameCurrent]
            // never runs for the track the rebuild resumes on.
            setupLoudness(items.getOrNull(index.coerceIn(items.indices))?.mediaId)
        }
        newActive.addListener(playbackListener)
        newActive.addAnalyticsListener(formatListener)

        val newCrossfade = createCrossfadeController()
        crossfade = newCrossfade
        newCrossfade.start()
        mediaSession?.player = newSessionPlayer(newActive, newCrossfade)
        applyOutputRoute()
        if (items.isNotEmpty()) newActive.prepare()
        // Mid sleep fade: the replacement starts where the fade had the old one,
        // not at full gain until the fade's next step reaches it.
        sleepFadeGain?.let { newActive.volume = it }
        newActive.playWhenReady = playWhenReady

        oldActive.release()
        oldSpare.release()
        TrackLog.i("AUDIO_OUT", reason, about = newActive.currentMediaItem?.mediaId)
    }

    /**
     * Asks for direct USB access when bit-perfect is on and a DAC is attached
     * without a grant. This is the system's own dialog ("Allow … to access
     * <device>"), the same one LastWave shows, and the grant returns to our
     * private receiver in [UsbDacMonitor].
     */
    private fun ensureUsbPermission() {
        usbDacMonitor.refresh()
        val dac = usbDacMonitor.state.value.dac ?: return
        if (dac.hasUsbPeripheral && !dac.usbPermissionGranted) {
            usbDacMonitor.requestPermission()
        }
    }

    /**
     * Bit-perfect asks for the userspace path, but the claim only makes sense
     * once a DAC is on the bus and the listener has let us open it. Reading
     * the monitor directly means a grant that arrives mid-track is picked up
     * by the sink's per-buffer adoption attempt.
     */
    private fun exclusiveUsbWanted(): Boolean {
        if (!AppSettings.bitPerfect.value) return false
        val dac = usbDacMonitor.state.value.dac ?: return false
        return dac.hasUsbPeripheral && dac.usbPermissionGranted
    }

    /**
     * States what still stands between the listener and a mixer-free path,
     * in the dialog's own row. The sink overwrites this at configure with the
     * measured result or its own failure reason, so those sink-owned reasons
     * are never replaced by one of these generic lines.
     */
    private fun publishExclusiveUsbAvailability() {
        if (AudioOutputStatus.current.value.exclusiveUsbActive) return
        if (!AppSettings.bitPerfect.value) {
            lastUsbAvailabilityDetail = null
            AudioOutputStatus.publishExclusiveUsb(active = false, detail = null)
            return
        }
        val current = AudioOutputStatus.current.value.exclusiveUsbDetail
        if (current != null && current != lastUsbAvailabilityDetail) return
        val dac = usbDacMonitor.state.value.dac
        val detail = when {
            dac == null ->
                "Bit-perfect output needs a USB DAC; the system mixer may resample"
            !dac.usbPermissionGranted ->
                "Waiting for USB access; the system mixer stays in the path until it is granted"
            else -> "USB DAC ready; exclusive output starts with the next track"
        }
        lastUsbAvailabilityDetail = detail
        AudioOutputStatus.publishExclusiveUsb(active = false, detail = detail)
    }

    private fun preferredUsbDevice(): AudioDeviceInfo? = audioManager
        ?.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        ?.firstOrNull { device ->
            device.type == AudioDeviceInfo.TYPE_USB_DEVICE ||
                device.type == AudioDeviceInfo.TYPE_USB_HEADSET ||
                device.type == AudioDeviceInfo.TYPE_USB_ACCESSORY
        }

    private fun resolveActiveOutputDevice(): AudioDeviceInfo? {
        val manager = audioManager ?: return null
        val infos = runCatching { manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS) }.getOrNull() ?: return null
        val chosen = AudioRouting.infoFor(manager, AudioRouting.selectedId.value)
        val preferred = chosen ?: preferredUsbDevice().takeIf { AppSettings.preferUsbDac.value }
        return preferred ?: AudioRouting.activeOf(infos, null)
    }

    private fun resolveActiveRouteKind(device: AudioDeviceInfo?): AudioRouting.Kind {
        if (device == null) return AudioRouting.Kind.PHONE
        return AudioRouting.kindOf(device.type) ?: AudioRouting.Kind.PHONE
    }

    private fun shouldEnableFloatOutput(): Boolean {
        val activeDevice = resolveActiveOutputDevice()
        val routeKind = resolveActiveRouteKind(activeDevice)
        // Worth knowing which way this cuts for a hi-res stream: with float
        // off, Media3 downconverts *every* input encoding to 16-bit, because
        // float and 16-bit are the only two linear-PCM tracks its sink can
        // open. Float is what carries a 24-bit sample to the hardware intact,
        // so "32-bit float" in Output precision is the setting that preserves
        // a hi-res source, not the one that embellishes it.
        return AudioOutputPolicy.shouldUseFloatOutput(
            requestedMode = AudioOutputPolicy.requestedPcmMode(
                AppSettings.outputPcmMode.value,
                AppSettings.bitPerfect.value,
            ),
            routeKind = routeKind,
        )
    }

    /** Runs [body] against both players, in whichever roles they currently hold. */
    private inline fun eachPlayer(body: (ExoPlayer) -> Unit) {
        player?.let(body)
        spare?.let(body)
    }

    private fun observeSettings() {
        scope.launch {
            AppSettings.smartFadeEnabled.collect { enabled ->
                // On: the ticker may have stopped while paused with Automix off,
                // so the marker is planned now rather than when playback resumes.
                if (enabled) crossfade?.onAutomixEnabled() else crossfade?.onAutomixDisabled()
            }
        }
        scope.launch {
            AppSettings.autoMixArtwork.collect {
                if (autoMixArtworkGeneration?.let { !allowsAnyAutoMixArtwork(it) } == true) {
                    autoMixArtworkJob?.cancel()
                    autoMixArtworkGeneration = null
                }
            }
        }
        scope.launch {
            AppSettings.skipSilence.collect { on ->
                // A loop mix is cut for the timing it was armed under: it settles first.
                if (on) crossfade?.settleLoopForTimingChange("skip silence switched on")
                eachPlayer { it.skipSilenceEnabled = on }
            }
        }
        scope.launch {
            // A source switched off hands its pinned tracks over at the next
            // purge, rather than at the next track change; see
            // [retireInactivePins].
            SourceRegistry.configs
                .map { configs -> configs.filter { it.enabled }.map { it.id }.toSet() }
                .distinctUntilChanged()
                .drop(1)
                .collect { scheduleForeignCachePurge() }
        }
        scope.launch {
            // Re-evaluate the already queued next track immediately when this
            // preference changes, instead of waiting for another timeline event.
            AppSettings.preferMusicOnly.drop(1).collect {
                cancelPrefetch()
                player?.takeIf { it.isPlaying }?.let(::prefetchAround)
            }
        }
        scope.launch {
            AppSettings.preferUsbDac.drop(1).collect { requestOutputReconfiguration() }
        }
        scope.launch {
            AudioRouting.selectedId.drop(1).collect { requestOutputReconfiguration() }
        }
        scope.launch {
            AppSettings.outputPcmMode.drop(1).collect { requestOutputReconfiguration() }
        }
        scope.launch {
            // The sink notices the change at its next buffer and closes the
            // old path; reconfiguring opens the new one without waiting for
            // the next track.
            AppSettings.bitPerfectPath.drop(1).collect { requestOutputReconfiguration() }
        }
        scope.launch {
            AppSettings.bitPerfect.collect { enabled ->
                if (enabled) ensureUsbPermission()
                exclusiveUsb.setWanted(exclusiveUsbWanted())
                if (!enabled) {
                    mixerSession.reset()
                    aaudioSession.reset()
                }
                publishExclusiveUsbAvailability()
                requestOutputReconfiguration()
            }
        }
        scope.launch {
            // Attach/detach and the permission grant both land here. Only a
            // change in device or grant state acts, so a denial does not
            // re-prompt in a loop.
            usbDacMonitor.state
                .map { st -> st.dac?.let { Triple(it.vendorId, it.productId, it.usbPermissionGranted) } }
                .distinctUntilChanged()
                .collect {
                    if (AppSettings.bitPerfect.value) ensureUsbPermission()
                    exclusiveUsb.setWanted(exclusiveUsbWanted())
                    if (!AppSettings.bitPerfect.value) {
                        lastUsbAvailabilityDetail = null
                        AudioOutputStatus.publishExclusiveUsb(active = false, detail = null)
                    }
                    publishExclusiveUsbAvailability()
                }
        }
        scope.launch {
            // Not applied to a player mid-transition: [CrossfadeController]
            // stacks a beatmatch stretch on top of this setting, and writing the
            // raw value over it would drop the incoming track back to its own
            // tempo halfway through a blend. The controller re-reads the setting
            // when it restores the rate, so the change still lands.
            AppSettings.playbackSpeed.collect { speed ->
                if (crossfade?.isTransitioning() == true) return@collect
                crossfade?.applyPlaybackSpeed(speed) ?: eachPlayer { it.setPlaybackSpeed(speed) }
            }
        }
        scope.launch {
            lyricsSettingChanges(
                AppSettings.syncedLyrics,
                AppSettings.lyricsSources,
                AppSettings.lyricsSourceOrder,
                AppSettings.prioritizeSyllableSync,
            ).collect {
                loadLyricsForCurrentTrack()
            }
        }
        scope.launch {
            AppSettings.spatialAudio.collect { applySpatialAudioEnabled() }
        }
        scope.launch {
            // A coroutine of its own, not a second line in the one above:
            // `collect` on a StateFlow never returns, so a second collector
            // stacked behind the first would never run and the switch would
            // only take effect on the next track transition.
            AppSettings.simulatedAtmos.collect { applySimulatedAtmosEnabled() }
        }
        scope.launch {
            AppSettings.singLevel.collect { applySingLevel() }
        }
        scope.launch {
            AppSettings.singMethod.collect { method ->
                singProcessorA.setMethod(method)
                singProcessorB.setMethod(method)
            }
        }
        scope.launch {
            // Edge-triggered: the work is only wanted on the edges, and only
            // in one direction now.
            //
            // Going offline claims the downloaded files for the *upcoming*
            // tracks, before any of them has to fail as a stream to get one —
            // a track queued while the network was up keeps its stream uri
            // until something rebuilds it, and this is that something.
            //
            // Coming back online does nothing at all. It used to hand the
            // queued downloads back to the network, on the policy that a
            // download streams whenever a connection is up (see
            // [preferLocalFile]); the file is what plays now, whatever the
            // network is doing, so there is nothing to hand back.
            var wasOffline = AppSettings.effectiveOffline.value
            AppSettings.effectiveOffline.collect { offline ->
                if (!wasOffline && offline) applyOfflineFilesToQueue()
                wasOffline = offline
            }
        }
        scope.launch {
            AppSettings.loudnessNormalization.collect {
                setupLoudness(player?.currentMediaItem?.mediaId)
            }
        }
        scope.launch {
            // Same route the player's output caption reads, so "on speaker"
            // means the same thing here as there.
            combine(
                AppSettings.loudnessOffOnSpeaker,
                AudioOutputStatus.current.map { it.routeKind == AudioRouting.Kind.PHONE }.distinctUntilChanged(),
            ) { off, onSpeaker -> off && onSpeaker }
                .distinctUntilChanged()
                .drop(1)
                .collect { setupLoudness(player?.currentMediaItem?.mediaId) }
        }
        scope.launch {
            // Explicit <Any, _>: these flows have mixed element types, and
            // letting the reified vararg combine() infer T lands on an
            // intersection type. Nothing is read out of the array — the
            // equaliser reads the settings it wants directly — because seven
            // sources of one curve is seven chances to destructure them in the
            // wrong order.
            combine<Any, Unit>(
                AppSettings.equalizerEnabled,
                AppSettings.equalizerMode,
                AppSettings.equalizerToneX,
                AppSettings.equalizerToneY,
                AppSettings.equalizerFocused,
                AppSettings.equalizerBalance,
                AppSettings.equalizerBands,
            ) { }.collect { applyEqualizer() }
        }
        scope.launch {
            // One snapshot per change, then both players get the same one.
            // JamesDspProcessor publishes it to the audio thread as an
            // immutable value; no lock is taken in the process path.
            combine(
                AppSettings.jamesDspEnabled,
                AppSettings.jamesDspBassGainDb,
                AppSettings.jamesDspStereoLevel,
                AppSettings.jamesDspTubeLevel,
                AppSettings.jamesDspReverbPreset,
            ) { enabled, bass, stereo, tube, reverb ->
                JamesDspConfig(
                    enabled = enabled,
                    bassGainDb = bass,
                    stereoLevel = stereo,
                    tubeLevel = tube,
                    reverbPreset = reverb,
                )
            }
                .combine(AppSettings.jamesDspPreGainDb) { config, gain ->
                    config.copy(preGainDb = gain)
                }
                .combine(AppSettings.jamesDspLimiter) { config, limiter ->
                    config.copy(limiterEnabled = limiter)
                }
                .distinctUntilChanged()
                .collect { config -> applyJamesDsp(config) }
        }
    }

    /**
     * Hands the same JamesDSP snapshot to both players.
     *
     * Both, because the idle player is the one the next transition starts on;
     * a crossfade whose halves had different tone controls would sweep the
     * settings in over the blend. The native library is loaded here (on the
     * service thread) rather than on the audio thread, where dlopen could
     * underrun the first block.
     */
    private fun applyJamesDsp(config: JamesDspConfig) {
        if (config.enabled) JamesDspNative.warmUp()
        jamesDspProcessorA.update(config)
        jamesDspProcessorB.update(config)
    }

    /**
     * Renders the equaliser settings into a curve and hands it to both
     * processors.
     *
     * Both, and not just the audible one, for the reason [applySettings] gives:
     * the idle player is the one the next transition starts a song on, and a
     * blend whose two halves were equalised differently would sweep the curve in
     * over the crossfade.
     *
     * The curve is built here rather than in the processor because working out
     * the make-up attenuation walks the whole response ([EqCurve]), and the
     * audio thread is the one place that must not do that.
     */
    private fun applyEqualizer() {
        val enabled = AppSettings.equalizerEnabled.value
        val curve = when (AppSettings.equalizerMode.value) {
            EqualizerMode.DYNAMIC -> toneCurve(
                x = AppSettings.equalizerToneX.value,
                y = AppSettings.equalizerToneY.value,
                focused = AppSettings.equalizerFocused.value,
            )
            EqualizerMode.MANUAL -> manualCurve(AppSettings.equalizerBands.value)
        }
        val balance = AppSettings.equalizerBalance.value
        equalizerProcessorA.setTuning(enabled, curve, balance)
        equalizerProcessorB.setTuning(enabled, curve, balance)
    }

    /**
     * The effective spatial-audio state: the user's toggle, unless the
     * active player's decoder is currently on a Dolby Atmos (E-AC-3 JOC)
     * stream, in which case it's forced off. [activeTrackIsDolbyAtmos] only
     * ever describes the active player — see [formatListener] — so both
     * processors are kept in lockstep rather than tracking a role swap.
     */
    private fun applySpatialAudioEnabled() {
        val enabled = AppSettings.spatialAudio.value && !activeTrackIsDolbyAtmos
        spatialAudioProcessorA.enabled = enabled
        spatialAudioProcessorB.enabled = enabled
    }

    /**
     * Simulated Atmos is a pure widening effect on stereo; it is forced off
     * while a real Dolby Atmos (E-AC-3 JOC) stream plays, same as spatial.
     */
    private fun applySimulatedAtmosEnabled() {
        val enabled = AppSettings.simulatedAtmos.value && !activeTrackIsDolbyAtmos
        simAtmosProcessorA.enabled = enabled
        simAtmosProcessorB.enabled = enabled
    }

    private fun applySingLevel() {
        val level = AppSettings.singLevel.value
        singProcessorA.level = level
        singProcessorB.level = level
    }

    /**
     * The queue, switched to the files behind it, the moment the network goes.
     *
     * Everything from the *current* track onwards. The track playing when the
     * connection dropped is the one that most needs to stop streaming — it is
     * the one the listener is listening to — and it used to be left alone,
     * because this only ever looked at what came *after* it. The stream it
     * was already on kept running, which is the whole of "offline mode
     * still streams".
     *
     * A track with a file behind it is rebuilt from the file; one without is
     * left exactly as it is, so the queue the listener built survives the
     * switch. The player skips what it cannot play (see [recoverFrom]), which
     * is a different thing from deleting it from under them.
     *
     * Most of the queue usually needs nothing from this. A downloaded track is
     * built as its file in the first place ([preferLocalFile]) and a track
     * without one cannot be switched to a file. What is left, and what this is
     * for, is a download that finished *after* the row was built — the item is
     * still a stream uri, and going offline is the first moment anything
     * notices.
     *
     * Tracks with no file on disk keep their stream uri, and are skipped by the
     * offline path in [recoverFrom] rather than retried into a dead network.
     *
     * The current track's position is kept: the file is the same song, and a
     * song that restarts from its first second every time the wifi drops is
     * not a switch to the local copy.
     */
    private fun applyOfflineFilesToQueue() {
        val player = player ?: return
        val count = player.mediaItemCount
        if (count == 0) return
        val items: List<MediaItem> = (0 until count).map { player.getMediaItemAt(it) }
        val from = player.currentMediaItemIndex.coerceAtLeast(0)
        if (from >= items.size) return
        val position = player.currentPosition
        val rebuilt = (from until items.size).map { index ->
            val item = items[index]
            val scheme = item.localConfiguration?.uri?.scheme
            // Already a file: there is nothing to switch it to.
            if (scheme == "file" || scheme == "content") {
                item
            } else {
                val song = item.toSong()
                // The file has to exist: a record can outlive the file it
                // names whenever one is deleted from a file manager, and
                // handing the player a URI to a path that is gone is the
                // failure this whole path exists to avoid.
                val file = song.localUri?.takeUnless(Downloads::isMissingLocalFile)
                    ?: Downloads.verifiedSavedUri(song.videoId)
                if (file == null) {
                    item
                } else {
                    // Rebuilt with the local uri stripped, so [Song.toMediaItem]
                    // sends it down its file branch — the same shape
                    // [fallbackOnlineStreamToFile] builds.
                    song.copy(localUri = null, localPath = null).toMediaItem()
                }
            }
        }
        if (rebuilt == items.subList(from, items.size)) return
        val switched = rebuilt.indices.count { i ->
            rebuilt[i].localConfiguration?.uri != items[from + i].localConfiguration?.uri
        }
        if (switched == 0) return
        TrackLog.d(
            "BitChord",
            "offline; $switched queued track(s) switch to their files",
            about = player.currentMediaItem?.mediaId,
        )
        player.replaceMediaItems(from, items.size, rebuilt)
        // The same song, from the same point: the file took over mid-track.
        if (from <= player.currentMediaItemIndex) {
            player.seekTo(player.currentMediaItemIndex, position)
        }
    }

    /**
     * The linear gain [LoudnessProcessor] applies to [mediaId]: YouTube's own
     * normalization figure — see
     * [com.music.bitchord.data.innertube.StreamResolver.loudnessDbFor] —
     * bounded the way the platform effect this replaced was, or exactly 1 when
     * nothing is known yet or the setting is off.
     *
     * Called on the audio thread, so it only reads things that are safe there:
     * a StateFlow value and a ConcurrentHashMap.
     *
     * A track substituted to JioSaavn or an addon still carries a figure here
     * as long as it was queued from YouTube, because [StreamResolver] resolves
     * the YouTube stream alongside the substitute lookup rather than only when
     * one fails — see [StreamResolver.loudnessDbFor]'s own doc.
     */
    private fun loudnessGainFor(mediaId: String): Float = loudnessGainMb(mediaId)
        ?.let { 10.0.pow(it / 2000.0).toFloat() }
        ?: 1f

    private fun loudnessGainMb(mediaId: String?): Int? {
        if (!AppSettings.loudnessNormalization.value) return null
        if (AppSettings.loudnessOffOnSpeaker.value &&
            AudioOutputStatus.current.value.routeKind == AudioRouting.Kind.PHONE
        ) return null
        val id = mediaId?.takeIf { it.isNotBlank() } ?: return null
        val loudnessDb = StreamResolver.loudnessDbFor(id) ?: return null
        return (-loudnessDb * 100.0).roundToInt().coerceIn(MIN_LOUDNESS_GAIN_MB, MAX_LOUDNESS_GAIN_MB)
    }

    /**
     * Points the session player's loudness stage at [mediaId] and the track
     * queued after it, and publishes the figure for the pipeline readout.
     *
     * Only the session player's: the spare is pointed at its own track when a
     * transition arms it — see [CrossfadeController]'s `onArmIncoming` — which
     * is the whole point of the stage being per player.
     */
    private fun setupLoudness(mediaId: String?) {
        val exoPlayer = player ?: return
        activeLoudness().track(mediaId, nextMediaIdOf(exoPlayer))
        publishLoudnessFor(mediaId)
    }

    /** The track [exoPlayer] will move onto gaplessly, if any. */
    private fun nextMediaIdOf(exoPlayer: ExoPlayer): String? {
        val next = exoPlayer.nextMediaItemIndex
        if (next == C.INDEX_UNSET || next !in 0 until exoPlayer.mediaItemCount) return null
        return exoPlayer.getMediaItemAt(next).mediaId
    }

    private fun publishLoudnessFor(mediaId: String?) {
        val gainMb = loudnessGainMb(mediaId)
        val lufs = mediaId?.takeIf { it.isNotBlank() }?.let(StreamResolver::loudnessDbFor)
        if (gainMb == null || lufs == null) {
            AudioOutputStatus.publishLoudness(gainDb = null, lufs = null)
        } else {
            AudioOutputStatus.publishLoudness(gainDb = gainMb / 100f, lufs = lufs.toFloat())
        }
    }

    /**
     * One re-read of the readout, a few seconds after a transition, for the
     * track whose YouTube figure had not resolved yet when [setupLoudness]
     * first ran — the substitute lookup that wins the race for a JioSaavn or
     * addon track is often quicker than the YouTube walk running alongside it.
     *
     * Only the readout: the gain itself is read lazily by [LoudnessProcessor]
     * and glides in on its own the moment the figure lands.
     */
    private fun scheduleLoudnessRetry(mediaId: String?) {
        loudnessRetryJob?.cancel()
        val id = mediaId?.takeIf { it.isNotBlank() } ?: return
        if (StreamResolver.loudnessDbFor(id) != null) return
        loudnessRetryJob = scope.launch {
            delay(LOUDNESS_RETRY_MS)
            if (player?.currentMediaItem?.mediaId == id) publishLoudnessFor(id)
        }
    }

    private fun observeScrobbling() {
        // Keep the manager alive while its timing settings change, so updating
        // a preference does not cancel the current track's scrobble timer.
        scope.launch {
            // Explicit <Any, _>: these flows have mixed element types, and letting
            // the reified vararg combine() infer T lands on an intersection type.
            combine<Any, ScrobblingSnapshot>(
                AppSettings.lastfmEnabled,
                AppSettings.lastfmScrobbleEnabled,
                AppSettings.lastfmNowPlaying,
                AppSettings.lastfmPrimaryArtistOnly,
                AppSettings.lastfmSessionKey,
                AppSettings.lastfmApiKey,
                AppSettings.lastfmSecret,
                AppSettings.lastfmEndpoint,
                AppSettings.scrobbleMinDuration,
                AppSettings.scrobbleDelayPercent,
                AppSettings.scrobbleDelaySeconds,
            ) { values ->
                ScrobblingSnapshot(
                    lastfmEnabled = values[0] as Boolean,
                    scrobbleEnabled = values[1] as Boolean,
                    nowPlaying = values[2] as Boolean,
                    primaryArtistOnly = values[3] as Boolean,
                    sessionKey = values[4] as String,
                    apiKey = values[5] as String,
                    secret = values[6] as String,
                    endpoint = values[7] as String,
                    minDuration = values[8] as Int,
                    delayPercent = values[9] as Float,
                    delaySeconds = values[10] as Int,
                )
            }.collectLatest { snapshot ->
                val shouldEnable = AppSettings.scrobblingAvailable &&
                    snapshot.lastfmEnabled &&
                    snapshot.scrobbleEnabled &&
                    snapshot.sessionKey.isNotBlank() &&
                    snapshot.apiKey.isNotBlank() &&
                    snapshot.secret.isNotBlank()

                if (!shouldEnable) {
                    scrobbleManager?.destroy()
                    scrobbleManager = null
                    return@collectLatest
                }

                LastFM.configure(
                    endpoint = snapshot.endpoint.ifBlank { LastFM.DEFAULT_API_ENDPOINT },
                    apiKey = snapshot.apiKey,
                    secret = snapshot.secret,
                    sessionKey = snapshot.sessionKey,
                )
                val manager = scrobbleManager ?: ScrobbleManager(scope).also {
                    scrobbleManager = it
                }
                manager.minSongDuration = snapshot.minDuration
                manager.scrobbleDelayPercent = snapshot.delayPercent
                manager.scrobbleDelaySeconds = snapshot.delaySeconds
                manager.useNowPlaying = snapshot.nowPlaying
                manager.usePrimaryArtistOnly = snapshot.primaryArtistOnly

                player?.let { exoPlayer ->
                    if (exoPlayer.isPlaying) {
                        manager.onPlayerStateChanged(
                            isPlaying = true,
                            song = exoPlayer.currentMediaItem?.toSong(),
                            durationMs = exoPlayer.duration.takeIf { it > 0 },
                        )
                    }
                }
            }
        }
    }

    private data class ScrobblingSnapshot(
        val lastfmEnabled: Boolean,
        val scrobbleEnabled: Boolean,
        val nowPlaying: Boolean,
        val primaryArtistOnly: Boolean,
        val sessionKey: String,
        val apiKey: String,
        val secret: String,
        val endpoint: String,
        val minDuration: Int,
        val delayPercent: Float,
        val delaySeconds: Int,
    )

    // ---- Discord Rich Presence -------------------------------------------------

    /**
     * Keeps the gateway connection in step with the settings that decide whether
     * there should be one, and re-pushes the presence when the settings that
     * decide what it *says* change.
     *
     * Two collectors rather than one because the two do different work. The
     * account and the master switch can only be honoured by building or tearing
     * down a connection; everything else is a field in a payload that can be
     * re-sent over the connection already open. Combining them would reconnect
     * the socket every time the user typed a character into a button label.
     */
    private fun observeDiscord() {
        scope.launch {
            combine(
                AppSettings.discordToken,
                AppSettings.discordRpcEnabled,
            ) { token, enabled -> token.takeIf { enabled && it.isNotBlank() } }
                .distinctUntilChanged()
                .collectLatest { token ->
                    // Torn down before anything is built, so switching accounts
                    // can't leave the old one's socket up publishing under a
                    // profile the user has just disconnected.
                    discordUpdateJob?.cancel()
                    discordRpc?.let { rpc ->
                        val wasUp = discordPresenceUp
                        discordPresenceUp = false
                        // On IO, not on this collector's main thread: the
                        // teardown closes a socket, and closing one gracefully
                        // — which is what flushes the presence-clear queued on
                        // the line above — blocks until the frame is away.
                        //
                        // Bounded, and that is the point rather than a
                        // precaution. This runs on the way to *replacing*
                        // [discordRpc], so for as long as it takes the field is
                        // null and the feature is off: a teardown that hung —
                        // which one waiting on an unreachable socket did — read
                        // to the user as a switch that had stopped working
                        // altogether until the app was restarted.
                        withContext(Dispatchers.IO + NonCancellable) {
                            withTimeoutOrNull(DISCORD_TEARDOWN_TIMEOUT_MS) {
                                if (wasUp) runCatching { rpc.close() }
                            }
                            runCatching { rpc.closeRPC() }
                        }
                    }
                    discordRpc = null

                    if (token == null) return@collectLatest
                    discordRpc = DiscordRPC(this@PlaybackService, token)
                    // A presence that only appeared at the next track change
                    // would make turning the switch on look like it had done
                    // nothing for the length of a song.
                    player?.takeIf { it.isPlaying }?.let(::pushDiscordPresence)
                }
        }

        // The card's own contents, plus the playback rate — which is not
        // cosmetic here: the timestamps are wall-clock instants with the rate
        // divided out, so a change to it invalidates a presence already up.
        scope.launch {
            // Explicit <Any, _> for the same reason as [observeScrobbling]:
            // mixed element types, and the reified vararg combine() otherwise
            // infers an intersection type. Compared as a list rather than a
            // joined string so two different settings can't stringify alike.
            combine<Any, List<Any>>(
                AppSettings.discordUseDetails,
                AppSettings.discordStatus,
                AppSettings.discordActivityType,
                AppSettings.discordActivityName,
                AppSettings.discordButton1Text,
                AppSettings.discordButton1Visible,
                AppSettings.discordButton2Text,
                AppSettings.discordButton2Visible,
                AppSettings.playbackSpeed,
            ) { it.toList() }
                .distinctUntilChanged()
                // Dropped so the collector's first emission — which arrives at
                // startup, before anything is playing — isn't treated as a
                // change the user made.
                .drop(1)
                .collect {
                    player?.takeIf { p -> p.isPlaying }?.let(::pushDiscordPresence)
                }
        }

        // The first track push usually happens before Media3 has configured
        // its decoder, so measured quality arrives just afterwards. Re-send
        // only when the rendered premium line changes; the periodic stats
        // sampler creates fresh snapshots, but must not generate a Discord
        // network update every time when their visible values are identical.
        scope.launch {
            combine(
                NerdStats.current,
                AppSettings.discordShowAudioQuality,
            ) { stats, enabled ->
                discordAudioQualityLine(stats).takeIf { enabled }
            }
                .distinctUntilChanged()
                .drop(1)
                .collect {
                    player?.takeIf { p -> p.isPlaying }?.let(::pushDiscordPresence)
                }
        }

        // A network coming back, which is the other half of surviving a spell in
        // the background: the gateway heals itself, but its retry backoff climbs
        // to a minute, and a listener who walked back into Wi-Fi shouldn't watch
        // a blank profile for that long. Nudging it here collapses the wait.
        //
        // [AppSettings.meteredConnection] is null only while there is no active
        // network, so null -> non-null is exactly "we are online again". A
        // metered/unmetered flip is worth acting on too: the socket does not
        // survive a transport handover, and the old one may not have noticed yet.
        scope.launch {
            AppSettings.meteredConnection
                .drop(1)
                .collect { metered ->
                    if (metered == null) return@collect
                    val rpc = discordRpc ?: return@collect
                    // Nothing is published while paused, and the socket was let
                    // go on purpose; waking it here would undo that teardown.
                    if (!discordPresenceUp) return@collect
                    withContext(Dispatchers.IO) { runCatching { rpc.wakeUp() } }
                    // Re-pushed rather than left to the gateway's own replay,
                    // because a handover can strand the socket in a state where
                    // it believes it is still connected: the push is what makes
                    // it prove otherwise.
                    player?.takeIf { p -> p.isPlaying }?.let(::pushDiscordPresence)
                }
        }
    }

    /**
     * Publishes the track [exoPlayer] is on as the user's Discord presence.
     *
     * A no-op with no connection, which is the ordinary case — most people will
     * never connect an account, and this is called from the middle of every
     * track change.
     */
    private fun pushDiscordPresence(exoPlayer: ExoPlayer) {
        val rpc = discordRpc ?: return
        val song = exoPlayer.currentMediaItem?.toSong() ?: return
        // Read on the main thread, before the push is handed to IO: by the time
        // a coroutine gets to run, the queue may have moved on, and ExoPlayer's
        // state is only legal to read from the thread it was built on.
        val positionMs = exoPlayer.currentPosition.coerceAtLeast(0L)
        val durationMs = exoPlayer.duration.takeIf { it > 0 } ?: 0L
        // The listener's own rate, not the player's instantaneous one.
        //
        // This is called from the middle of a track change, which is exactly
        // when [CrossfadeController] has a beatmatch stretch stacked on the
        // incoming player — so the player reads back 1.06x for the couple of
        // seconds the blend lasts. Discord only hears about a track when it
        // changes, so that transient rate got stamped into the title as
        // "Song [1.06x]" and stayed there for the rest of the song, over a
        // track that had already been put back on the listener's own tempo.
        // The setting is what the track plays at for all but the handoff, so
        // it is both the honest tag and the right divisor for the countdown.
        val speed = AppSettings.playbackSpeed.value
        val audioQuality = discordAudioQualityLine(NerdStats.current.value)
            .takeIf { AppSettings.discordShowAudioQuality.value }

        discordUpdateJob?.cancel()
        discordPresenceUp = true
        discordUpdateJob = scope.launch(Dispatchers.IO) {
            rpc.updateSong(
                song = song,
                currentPlaybackTimeMillis = positionMs,
                durationMillis = durationMs,
                playbackSpeed = speed,
                useDetails = AppSettings.discordUseDetails.value,
                status = AppSettings.discordStatus.value,
                button1Text = AppSettings.discordButton1Text.value,
                button1Visible = AppSettings.discordButton1Visible.value,
                button1Url = AppSettings.discordButton1Url.value,
                button2Text = AppSettings.discordButton2Text.value,
                button2Visible = AppSettings.discordButton2Visible.value,
                button2Url = AppSettings.discordButton2Url.value,
                activityType = AppSettings.discordActivityType.value,
                activityName = AppSettings.discordActivityName.value,
                audioQuality = audioQuality,
            ).onFailure {
                TrackLog.d("BitChord", "Discord presence failed: ${it.message}", about = song.videoId)
            }
        }
    }

    /**
     * Takes the presence down but leaves the socket up, so resuming doesn't pay
     * for a reconnect. Discord clears the card on an activity-less presence.
     *
     * [releaseSocket] goes further, for a pause that happened out of sight: the
     * gateway is dropped too. Left up, it would keep heartbeating every ~41
     * seconds — and reconnect with backoff after every network change — for a
     * session that has nothing to show, for as long as the app stays closed.
     */
    private fun clearDiscordPresence(releaseSocket: Boolean = false) {
        val rpc = discordRpc ?: return
        if (!discordPresenceUp) {
            if (releaseSocket) rpc.disconnect()
            return
        }
        discordPresenceUp = false
        discordUpdateJob?.cancel()
        discordUpdateJob = scope.launch(Dispatchers.IO) {
            runCatching { rpc.close() }
            if (!releaseSocket) return@launch
            // Re-checked here, on the player's own thread: a resume may have
            // landed while the clear was in flight, and cancelling that
            // half-finished job is not enough to stop this from closing a
            // socket the resume just reopened.
            withContext(Dispatchers.Main) {
                if (!AndroidPresence.isForeground && player?.isPlaying != true) {
                    rpc.disconnect()
                }
            }
        }
    }

    /**
     * Submits a finished ListenBrainz listen, but only if the service is
     * actually scrobbling — the settings are read at call time so the helper
     * stays a no-op whenever ListenBrainz is switched off.
     */
    private fun submitListenBrainzFinished(song: Song, startMs: Long, durationMs: Long?) {
        val lbEnabled = AppSettings.scrobblingAvailable && AppSettings.listenBrainzEnabled.value
        val lbToken = AppSettings.listenBrainzToken.value
        if (!lbEnabled || lbToken.isBlank()) return
        val endMs = System.currentTimeMillis()
        scope.launch {
            ListenBrainzManager.submitFinished(lbToken, song, startMs, endMs, durationMs, AppSettings.listenBrainzPrimaryArtistOnly.value)
        }
    }

    /** Sends a ListenBrainz "now playing" update for the current track. */
    private fun submitListenBrainzPlayingNow(song: Song, positionMs: Long, durationMs: Long?) {
        val lbEnabled = AppSettings.scrobblingAvailable && AppSettings.listenBrainzEnabled.value
        val lbToken = AppSettings.listenBrainzToken.value
        if (!lbEnabled || lbToken.isBlank()) return
        scope.launch {
            ListenBrainzManager.submitPlayingNow(lbToken, song, positionMs, durationMs, AppSettings.listenBrainzPrimaryArtistOnly.value)
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? =
        mediaSession

    /**
     * A paused session is not resurrected.
     *
     * [MediaSessionService] answers `START_STICKY` while it holds a session, so
     * a process the system reclaimed could be rebuilt — Application, party
     * socket and all — for a player that was not even playing. An explicit
     * start (the notification, a media button, a controller) still works; this
     * only refuses the implicit restart after death.
     */
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        return START_NOT_STICKY
    }

    /**
     * Called by Android when the user swipes this app's task away from the
     * recent apps screen.
     *
     * When [AppSettings.stopOnTaskRemoved] is on — the default — we stop the
     * player and let the service die naturally; with it off we leave the
     * service running so music continues past the swipe, which is the ordinary
     * Android behaviour for a foreground-service-backed media session.
     */
    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        if (AppSettings.stopOnTaskRemoved.value) {
            crossfade?.cancelAutoMixVisual()
            // A receiver left playing with nothing on the phone to drive it
            // would run out its few queued tracks and stop on its own anyway;
            // better to say so now than leave the TV on a casting screen.
            if (castPlayback.active) CastController.disconnect(resumeHere = false)
            // Both, or a swipe-away mid-crossfade leaves the outgoing track
            // playing on its own out of a service that is on its way out.
            eachPlayer { it.stop() }
            stopSelf()
        }
    }


    override fun onDestroy() {
        crossfade?.cancelAutoMixVisual()
        ProcessLifecycleOwner.get().lifecycle.removeObserver(discordIdleObserver)
        // Let go of the receiver's player but leave its session alone: a
        // service that idles out while casting is not the listener choosing to
        // stop, and the next one picks the session up where it was.
        CastController.detach(castPlayback)
        castPlayback.release()
        closeAudioEffectSession()
        // The mixer preference is per device and outlives this process, so it
        // is withdrawn before the service goes rather than left pointing at a
        // format nothing is playing any more.
        BitPerfectMixer.clear(audioManager)
        // Close the usbdevfs session and let go of the monitor before the
        // service goes; the next one re-opens it on its first configure.
        exclusiveUsb.release()
        mixerSession.release()
        aaudioSession.release()
        usbDacMonitor.release()
        bluetoothTracker.stop()
        audioManager?.unregisterAudioDeviceCallback(outputDeviceCallback)
        partySync?.stop()
        partySync = null
        player?.let(::savePlaybackState)
        // And to leave the widgets showing a play button. Nothing else reports a
        // swipe-away, so a widget left on the home screen would sit there with a
        // pause glyph on a service that no longer exists.
        publishWidgetState(playing = false)
        lyricsTickerJob?.cancel()
        lyricsTickerJob = null
        serviceLyricsJob?.cancel()
        serviceLyricsJob = null
        serviceLyrics.clear()
        cancelPrefetch()
        trackAnalyzer.release()
        loudnessRetryJob?.cancel()
        // The YouTube Music history entry for whatever was playing, closed out
        // on the same terms as the ListenBrainz submit below: a swipe-away never
        // fires STATE_ENDED, and the tracker's own scope outlives this service,
        // so the ping still goes out after the service scope is cancelled.
        PlaybackTracker.onPlaybackFinished(
            player?.currentPosition?.div(1000) ?: lastPositionSeconds,
        )
        // Also the last chance to close out the track that was playing — a
        // swipe-away or stop never fires STATE_ENDED, so the session would
        // otherwise end with an un-scrobbled song. This must not ride on the
        // service scope: it is cancelled a few lines down, and the request
        // should still reach ListenBrainz.
        val lastSong = listenBrainzSong
        if (lastSong != null && listenBrainzStartMs > 0L) {
            val lbEnabled =
                AppSettings.scrobblingAvailable && AppSettings.listenBrainzEnabled.value
            val lbToken = AppSettings.listenBrainzToken.value
            if (lbEnabled && lbToken.isNotBlank()) {
                val lastStart = listenBrainzStartMs
                val lastDuration = player?.duration?.takeIf { it > 0 }
                CoroutineScope(Dispatchers.IO).launch {
                    ListenBrainzManager.submitFinished(
                        lbToken, lastSong, lastStart, System.currentTimeMillis(), lastDuration,
                        AppSettings.listenBrainzPrimaryArtistOnly.value,
                    )
                }
            }
        }
        scrobbleManager?.destroy()
        scrobbleManager = null
        // Last chance to get the current track's minutes onto disk: the scope is
        // cancelled a few lines down and the sampler goes with it.
        ListeningRecorder.onStopped()
        // Discord, on the same terms as the ListenBrainz submit above: the
        // service scope is cancelled a few lines down, and a presence left up
        // would advertise a track that stopped when the process did — until
        // Discord noticed the socket had gone, which can take minutes.
        discordRpc?.let { rpc ->
            discordRpc = null
            val wasUp = discordPresenceUp
            discordPresenceUp = false
            CoroutineScope(Dispatchers.IO).launch {
                withTimeoutOrNull(DISCORD_TEARDOWN_TIMEOUT_MS) {
                    if (wasUp) runCatching { rpc.close() }
                }
                runCatching { rpc.closeRPC() }
            }
        }
        cancelPendingSpotifyQueueAppends()
        activeFolderRefreshes.values.forEach { it.cancel() }
        activeFolderRefreshes.clear()
        scope.cancel()
        crossfade?.release()
        crossfade = null
        mediaSession?.release()
        mediaSession = null
        player?.removeListener(playbackListener)
        player?.removeAnalyticsListener(formatListener)
        player?.release()
        player = null
        // Released too, and not conditionally: mid-crossfade it is holding a
        // decoder and an open audio track of its own, and the service going away
        // is not a reason to leave either behind.
        spare?.release()
        spare = null
        AudioOutputStatus.reset()
        NerdStats.forgetLastSession()
        localBitrateCache.clear()
        measuredBitrate.forget()
        super.onDestroy()
    }

    private fun loadLyricsForCurrentTrack() {
        val currentSong = player?.currentMediaItem?.toSong() ?: run {
            serviceLyrics.clear()
            stopLyricsTicker()
            // The queue emptied: the last track's line is no longer the session's.
            lastPublishedSubtitle = null
            return
        }

        if (!AppSettings.syncedLyrics.value) {
            serviceLyrics.clear()
            stopLyricsTicker()
            return
        }

        // Another track's lines go now, not when this lookup answers: until
        // then the ticker would read them at this track's position.
        val trackId = currentSong.videoId
        serviceLyrics.lookUp(trackId)
        // Published for every new track, paused or not, and even when there were
        // no lines to drop: its artist stands in until its lyrics answer, rather
        // than the previous track's line staying up under it.
        updateLyricSubtitle()

        val trackDurationMs = (player?.duration ?: 0L).takeIf { it > 0 } ?: 0L

        serviceLyricsJob?.cancel()
        serviceLyricsJob = scope.launch(Dispatchers.IO) {
            val localUri = currentSong.localUri
            val embedded = localUri?.let { EmbeddedLyrics.forUri(this@PlaybackService, it) }
            // The file's plain words don't end the lookup: a source may have
            // them synced, which is all a lock-screen line can follow.
            var lines: List<LyricLine>? = embedded?.takeIf(EmbeddedLyrics::isSynced)
            if (lines == null) {
                val found = LyricsRepository.lyrics(
                    videoId = currentSong.videoId,
                    title = currentSong.title,
                    artist = currentSong.artist,
                    durationMs = trackDurationMs,
                    album = currentSong.albumName,
                    sources = AppSettings.lyricsSources.value,
                    order = AppSettings.lyricsSourceOrder.value,
                    prioritizeSyllableSync = AppSettings.prioritizeSyllableSync.value,
                )
                // Only timed lines: plain words can't follow the position,
                // and [TrackLyrics.publish] would drop them anyway.
                lines = found?.lines?.takeIf(EmbeddedLyrics::isSynced)
            }
            withContext(Dispatchers.Main) {
                if (serviceLyrics.publish(trackId, lines) && player?.isPlaying == true) {
                    updateLyricSubtitle()
                }
            }
        }
    }

    private fun startLyricsTicker() {
        if (lyricsTickerJob?.isActive == true) return
        lyricsTickerJob = scope.launch(Dispatchers.Main) {
            // The subtitle is read on the notification and lock screen, where a
            // line a second late is invisible; twice a second was a wake-up per
            // half second for a string that changes every few seconds at best.
            while (isActive) {
                updateLyricSubtitle()
                delay(1_000L)
            }
        }
        startProgressTicker()
    }

    private fun stopLyricsTicker() {
        lyricsTickerJob?.cancel()
        lyricsTickerJob = null
        updateLyricSubtitle()
        stopProgressTicker()
    }

    // Records resume position + listened flag for the current track every few
    // seconds while playing, so podcast episodes and audiobook chapters can be
    // resumed or shown as finished.
    private var progressTickerJob: Job? = null
    private fun startProgressTicker() {
        if (progressTickerJob?.isActive == true) return
        progressTickerJob = scope.launch(Dispatchers.Main) {
            while (isActive) {
                delay(5_000L)
                val p = player ?: continue
                if (!p.isPlaying) continue
                val id = p.currentMediaItem?.mediaId ?: continue
                val dur = p.duration.takeIf { it > 0L } ?: 0L
                com.music.bitchord.data.settings.MediaProgress.record(
                    id, p.currentPosition.coerceAtLeast(0L), dur,
                )
            }
        }
    }

    private fun stopProgressTicker() {
        progressTickerJob?.cancel()
        progressTickerJob = null
        // One last write so a paused/ended track keeps its latest position.
        val p = player
        val id = p?.currentMediaItem?.mediaId
        if (p != null && id != null) {
            val dur = p.duration.takeIf { it > 0L } ?: 0L
            com.music.bitchord.data.settings.MediaProgress.record(
                id, p.currentPosition.coerceAtLeast(0L), dur,
            )
        }
    }

    private fun updateLyricSubtitle() {
        val exoPlayer = player ?: return
        val currentSong = exoPlayer.currentMediaItem?.toSong() ?: return
        val lines = serviceLyrics.lines
        val pos = crossfade?.loopPositionMs() ?: exoPlayer.currentPosition
        val subtitleText = if (lines != null && lines.isNotEmpty() && AppSettings.syncedLyrics.value) {
            val idx = lines.indexOfLast { it.timeMs <= pos }
            val currentLine = lines.getOrNull(idx)
            if (currentLine != null && !currentLine.isGap && currentLine.text.isNotBlank()) {
                "♪ ${currentLine.text}"
            } else {
                currentSong.artist
            }
        } else {
            currentSong.artist
        }

        if (subtitleText != lastPublishedSubtitle) {
            lastPublishedSubtitle = subtitleText
            // buildUpon() off the metadata that's already playing, not a fresh
            // Builder() — a synced lyric line can advance every second or two,
            // and re-stating setArtworkUri() on every tick made media3 treat
            // the cover as newly changed that often, racing its own artwork
            // decode/cache against the legacy MediaSession broadcast and
            // crashing with "cannot use a recycled source in createBitmap".
            // Carrying the existing artwork field forward keeps that field
            // untouched while still firing onMediaMetadataChanged for the
            // subtitle itself.
            exoPlayer.playlistMetadata = exoPlayer.mediaMetadata
                .buildUpon()
                .setSubtitle(subtitleText)
                .build()
        }
    }

    /**
     * What the MediaSession, and so every control surface, actually talks to.
     *
     * Two behaviours are grafted onto the player here rather than left to
     * ExoPlayer's defaults:
     *
     * **Back restarts the track.** ExoPlayer already implements
     * restart-then-skip in [Player.seekToPrevious], gated on
     * `maxSeekToPreviousPosition`. External surfaces don't use it:
     * [DefaultMediaNotificationProvider] binds its previous button to
     * `COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM`, which skips unconditionally. So
     * that command is redirected rather than left to behave differently
     * depending on which back button was pressed.
     *
     * **A skip cancels the crossfade.** Blending is for a track running out,
     * not for one being changed: told to move on, the listener wants the song
     * they were on to stop, not to keep playing over the one they asked for.
     * So every skip tells [CrossfadeController] to drop whatever is in flight
     * and then moves the queue plainly.
     *
     * Command availability is deliberately untouched — mutating it through a
     * [ForwardingPlayer] means intercepting listener callbacks too. The one
     * consequence is the first track of a queue, where ExoPlayer withholds
     * `COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM` for want of a previous item: back
     * stays inert on those surfaces, exactly as it already was. In the app it
     * restarts, since that path asks for `COMMAND_SEEK_TO_PREVIOUS`.
     */
    private class SessionPlayer(
        player: Player,
        private val crossfade: CrossfadeController,
        /**
         * Reports that what just came through here was the *user's* doing.
         *
         * This wrapper is the door every external surface knocks on — the
         * app, the notification, a headset button, Android Auto — while the
         * service's own programmatic moves go straight to the ExoPlayer
         * underneath it. That asymmetry is the whole reason a party can tell
         * a listener's action from its own corrections. See [PartySync].
         */
        private val onUserIntent: () -> Unit,
        /** @see PartySync.shouldDeferPlay */
        private val deferPlayToParty: () -> Boolean,
        /** @see PartySync.onLockedTransport */
        private val lockedTransport: (Boolean) -> Boolean,
        /** What plays on a Cast receiver, whose clock this reports while it is the speaker. */
        private val cast: CastPlayback,
        private val hasStaleSpotifyAccount: (List<MediaItem>) -> Boolean = { false },
        private val onRejectedMediaItems: (List<MediaItem>) -> Unit = {},
        private val onReplacedMediaItems: (List<MediaItem>) -> Unit = {},
        /** Flips the app's own shuffle — the queue edit in [QueueShuffle]. */
        private val onShuffleRequest: () -> Unit,
        /** The receiver started or stopped making sound; see [PlaybackService.onRemotePlaying]. */
        private val onRemotePlaying: (Boolean) -> Unit,
        /** Whether a queue arriving here was built for an account that is no longer the listener; see [PlaybackService.refusesStaleAutoInstall]. */
        private val refusesQueue: (List<MediaItem>) -> Boolean,
        /** A queue was installed through here; see [PlaybackService.onSessionQueueSet]. */
        private val onQueueSet: (List<MediaItem>) -> Unit,
        private val getSubtitle: () -> String?,
    ) : ForwardingPlayer(player), CastSink {

        // The listeners registered through this wrapper, kept so the receiver's
        // changes can be announced to them. The phone's own player never
        // announces them — it is paused, and as far as it knows nothing is
        // happening.
        private val listeners = CopyOnWriteArraySet<Player.Listener>()
        private var reportedPlayWhenReady = false
        private var reportedPlaybackState = Player.STATE_IDLE
        // A wrapper rebuilt while the receiver plays starts from that, so its
        // first paused report is the transition it is, and stops the sampler.
        private var reportedIsPlaying = cast.active && cast.isPlaying

        init {
            cast.sink = this
        }

        private companion object {
            val CAST_DEVICE: DeviceInfo = DeviceInfo.Builder(DeviceInfo.PLAYBACK_TYPE_REMOTE)
                .setMinVolume(0)
                .setMaxVolume(100)
                .build()

            /** A hardware key press, as a share of the receiver's range. */
            const val VOLUME_STEP = 0.05f
        }

        override fun addListener(listener: Player.Listener) {
            listeners += listener
            super.addListener(listener)
        }

        override fun removeListener(listener: Player.Listener) {
            listeners -= listener
            super.removeListener(listener)
        }

        // While a receiver is the speaker the phone's player is paused and its
        // clock is stale, so everything that describes playback is the
        // receiver's. The queue, the metadata and the commands stay the
        // phone's.
        override fun getPlayWhenReady() = if (cast.active) cast.playWhenReady else super.getPlayWhenReady()

        override fun isPlaying() = if (cast.active) cast.isPlaying else super.isPlaying()

        override fun getPlaybackState() = if (cast.active) cast.playbackState else super.getPlaybackState()

        // During a loop mix the song loops and follows the tempo ramp, so its
        // playhead is the mix's own, not the player's: the seek bar, the
        // lyrics and every controller read it here.
        override fun getCurrentPosition() =
            if (cast.active) cast.positionMs else crossfade.loopPositionMs() ?: super.getCurrentPosition()

        override fun getContentPosition() =
            if (cast.active) cast.positionMs else crossfade.loopPositionMs() ?: super.getContentPosition()

        /**
         * Re-anchors every controller on the loop mix's playhead. A wrap is a
         * deliberate jump back, announced as one (the lyrics follow it); a
         * re-anchor through the ramp is reported moving forward, so nothing
         * reads it as a seek.
         */
        fun announceMixPosition(wrapped: Boolean, fromMs: Long) {
            val now = currentPosition
            // A wrap starts where the loop clock was just before it, which is
            // what makes it read as the jump back it is.
            val before = if (wrapped && fromMs >= 0) fromMs else (now - 1).coerceAtLeast(0L)
            fun info(position: Long) = Player.PositionInfo(
                null,
                currentMediaItemIndex,
                currentMediaItem,
                null,
                currentPeriodIndex,
                position,
                position,
                C.INDEX_UNSET,
                C.INDEX_UNSET,
            )
            val old = info(before)
            val new = info(now)
            listeners.forEach { it.onPositionDiscontinuity(old, new, Player.DISCONTINUITY_REASON_INTERNAL) }
            val events = Player.Events(FlagSet.Builder().add(Player.EVENT_POSITION_DISCONTINUITY).build())
            listeners.forEach { it.onEvents(this, events) }
        }

        override fun getBufferedPosition() = if (cast.active) cast.positionMs else super.getBufferedPosition()

        override fun getContentBufferedPosition() =
            if (cast.active) cast.positionMs else super.getContentBufferedPosition()

        override fun getDuration(): Long =
            if (cast.active && cast.durationMs != C.TIME_UNSET) cast.durationMs else super.getDuration()

        override fun getContentDuration(): Long =
            if (cast.active && cast.durationMs != C.TIME_UNSET) cast.durationMs else super.getContentDuration()

        // The receiver is a remote output with a volume of its own, which is
        // what makes the hardware keys move it instead of the phone's.
        override fun getDeviceInfo(): DeviceInfo = if (cast.active) CAST_DEVICE else super.getDeviceInfo()

        override fun getDeviceVolume(): Int = if (cast.active) cast.deviceVolume else super.getDeviceVolume()

        override fun isDeviceMuted(): Boolean = if (cast.active) false else super.isDeviceMuted()

        override fun setDeviceVolume(volume: Int, flags: Int) {
            if (cast.active) CastController.setVolume(volume / 100f) else super.setDeviceVolume(volume, flags)
        }

        @Suppress("DEPRECATION")
        override fun setDeviceVolume(volume: Int) {
            if (cast.active) CastController.setVolume(volume / 100f) else super.setDeviceVolume(volume)
        }

        override fun increaseDeviceVolume(flags: Int) {
            if (cast.active) nudgeReceiverVolume(+VOLUME_STEP) else super.increaseDeviceVolume(flags)
        }

        @Suppress("DEPRECATION")
        override fun increaseDeviceVolume() {
            if (cast.active) nudgeReceiverVolume(+VOLUME_STEP) else super.increaseDeviceVolume()
        }

        override fun decreaseDeviceVolume(flags: Int) {
            if (cast.active) nudgeReceiverVolume(-VOLUME_STEP) else super.decreaseDeviceVolume(flags)
        }

        @Suppress("DEPRECATION")
        override fun decreaseDeviceVolume() {
            if (cast.active) nudgeReceiverVolume(-VOLUME_STEP) else super.decreaseDeviceVolume()
        }

        override fun setDeviceMuted(muted: Boolean, flags: Int) {
            if (!cast.active) super.setDeviceMuted(muted, flags)
        }

        @Suppress("DEPRECATION")
        override fun setDeviceMuted(muted: Boolean) {
            if (!cast.active) super.setDeviceMuted(muted)
        }

        private fun nudgeReceiverVolume(delta: Float) =
            CastController.setVolume(CastController.volume.value + delta)

        override fun onRemotePlaybackChanged() {
            val flags = FlagSet.Builder()
            val playWhenReady = getPlayWhenReady()
            val state = getPlaybackState()
            val playing = isPlaying()
            if (playWhenReady != reportedPlayWhenReady) {
                reportedPlayWhenReady = playWhenReady
                flags.add(Player.EVENT_PLAY_WHEN_READY_CHANGED)
                listeners.forEach {
                    it.onPlayWhenReadyChanged(playWhenReady, Player.PLAY_WHEN_READY_CHANGE_REASON_REMOTE)
                }
            }
            if (state != reportedPlaybackState) {
                reportedPlaybackState = state
                flags.add(Player.EVENT_PLAYBACK_STATE_CHANGED)
                listeners.forEach { it.onPlaybackStateChanged(state) }
            }
            if (playing != reportedIsPlaying) {
                reportedIsPlaying = playing
                flags.add(Player.EVENT_IS_PLAYING_CHANGED)
                listeners.forEach { it.onIsPlayingChanged(playing) }
                onRemotePlaying(playing)
            }
            // Always: a controller extrapolates the position from the last one
            // it was given, and has to be re-anchored whenever the receiver
            // has been seeked, stalled or resumed.
            flags.add(Player.EVENT_POSITION_DISCONTINUITY)
            val position = Player.PositionInfo(
                null,
                currentMediaItemIndex,
                currentMediaItem,
                null,
                currentPeriodIndex,
                currentPosition,
                contentPosition,
                C.INDEX_UNSET,
                C.INDEX_UNSET,
            )
            listeners.forEach {
                it.onPositionDiscontinuity(position, position, Player.DISCONTINUITY_REASON_INTERNAL)
            }
            val events = Player.Events(flags.build())
            listeners.forEach { it.onEvents(this, events) }
        }

        override fun onRemoteRouteChanged() {
            val info = getDeviceInfo()
            listeners.forEach { it.onDeviceInfoChanged(info) }
            val events = Player.Events(FlagSet.Builder().add(Player.EVENT_DEVICE_INFO_CHANGED).build())
            listeners.forEach { it.onEvents(this, events) }
            onRemoteVolumeChanged()
        }

        override fun onRemoteVolumeChanged() {
            val volume = getDeviceVolume()
            val muted = isDeviceMuted()
            listeners.forEach { it.onDeviceVolumeChanged(volume, muted) }
            val events = Player.Events(FlagSet.Builder().add(Player.EVENT_DEVICE_VOLUME_CHANGED).build())
            listeners.forEach { it.onEvents(this, events) }
        }

        /** Back, on a receiver: restart past the first seconds, else the previous track. */
        private fun castPrevious() {
            if (cast.positionMs > wrappedPlayer.maxSeekToPreviousPosition || !wrappedPlayer.hasPreviousMediaItem()) {
                cast.seekTo(0L)
            } else {
                wrappedPlayer.seekToPreviousMediaItem()
            }
        }

        /**
         * Whether this device is a listener in a party its host has taken
         * control of — see [ListenTogether.State.controlsLocked].
         *
         * Checked here, at the door, rather than only in the app: the
         * notification, a headset button and Android Auto all arrive through
         * this wrapper too, and a listener who can skip the party's track from
         * their lock screen is not restricted at all.
         *
         * What this is not is the enforcement. The server refuses these actions
         * from a listener independently; this is what stops a surface from
         * appearing to work and then being silently overruled.
         */
        private fun locked(): Boolean = ListenTogether.state.value.controlsLocked

        /**
         * Set when a queue was just refused here (see [refusesQueue]), until
         * the main thread's current task ends. Media3's legacy play-from-media-id
         * carries on into prepare and play in that same task, and the queue it
         * would have replaced must not start because the new one was refused.
         */
        private var refusedThisTask = false

        private fun refuse() {
            refusedThisTask = true
            android.os.Handler(android.os.Looper.getMainLooper()).post { refusedThisTask = false }
        }

        override fun prepare() {
            if (refusedThisTask) return
            super.prepare()
        }

        override fun play() {
            if (refusedThisTask) return
            // Locked, this plays only here — the party carries on untouched and
            // this device rejoins it wherever it has got to. See
            // [PartySync.onLockedTransport], which owns that catch-up.
            if (lockedTransport(true)) return
            onUserIntent()
            // Held back only when a party will schedule the start for everyone
            // at once — see [PartySync.shouldDeferPlay], which starts the player
            // itself on the party's instant, and starts it anyway if the party
            // never answers. Outside a party this is an ordinary play().
            if (deferPlayToParty()) return
            if (cast.active) {
                cast.play()
                return
            }
            super.play()
        }

        override fun pause() {
            if (lockedTransport(false)) return
            onAutoMixInterruptingIntent()
            if (cast.active) {
                cast.pause()
                return
            }
            super.pause()
        }

        // Not blocked when locked: stopping is this device going quiet, which
        // is the listener's own business, and the lifecycle paths that call it
        // are not asking to move the party.
        override fun stop() {
            // Before the player stops: a transition (a loop mix's deck build
            // included) is cancelled outright, with no recovery seek.
            crossfade.onStopped()
            if (locked()) { super.stop(); return }
            onUserIntent()
            super.stop()
        }

        /**
         * A shuffle button outside the app — a car, a Bluetooth headset,
         * Android Auto, another app's controller — asks for ExoPlayer's own
         * shuffle mode. That mode plays the queue in a hidden random order while
         * the queue and the app's button still show it in order, so it is never
         * passed down: the request becomes the app's shuffle instead, which
         * rearranges the queue itself (see [QueueShuffle]).
         */
        override fun setShuffleModeEnabled(shuffleModeEnabled: Boolean) {
            // Shuffle reorders the queue, like the queue edits below.
            if (locked()) return
            if (shuffleModeEnabled != QueueShuffle.enabled.value) onShuffleRequest()
        }

        /**
         * The app's shuffle, not ExoPlayer's (always off): what an outside
         * controller draws its button from. Reporting ExoPlayer's left a car
         * showing shuffle off, so its next tap asked for "on" again and shuffle
         * could be turned on from the car but never off.
         */
        override fun getShuffleModeEnabled(): Boolean = QueueShuffle.enabled.value

        /** [QueueShuffle] changed; tell the controllers, which never hear it from ExoPlayer. */
        fun onShuffleChanged(enabled: Boolean) {
            listeners.forEach { it.onShuffleModeEnabledChanged(enabled) }
            val events = Player.Events(FlagSet.Builder().add(Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED).build())
            listeners.forEach { it.onEvents(this, events) }
        }

        override fun setPlayWhenReady(playWhenReady: Boolean) {
            if (playWhenReady && refusedThisTask) return
            if (lockedTransport(playWhenReady)) return
            if (playWhenReady) onUserIntent() else onAutoMixInterruptingIntent()
            if (playWhenReady && deferPlayToParty()) return
            if (cast.active) {
                if (playWhenReady) cast.play() else cast.pause()
                return
            }
            super.setPlayWhenReady(playWhenReady)
        }

        /** A pause, seek or queue edit the listener made: no AutoMix artwork reveal survives it. */
        private fun onAutoMixInterruptingIntent() {
            crossfade.cancelAutoMixVisual()
            onUserIntent()
        }

        // The playhead belongs to the party while locked: it goes where the
        // host puts it, and a local seek would only be dragged back by the next
        // reconcile anyway.
        override fun seekTo(positionMs: Long) {
            if (locked()) return
            onAutoMixInterruptingIntent()
            if (cast.active) {
                cast.seekTo(positionMs)
                return
            }
            super.seekTo(positionMs)
        }

        override fun seekBack() {
            if (locked()) return
            onAutoMixInterruptingIntent()
            if (cast.active) {
                cast.seekTo(cast.positionMs - seekBackIncrement)
                return
            }
            // From what the listener hears: during a loop mix the decoder sits
            // at the loop start while the mix plays on, and the player's own
            // seekBack would measure from there.
            super.seekTo(SeekOffset.target(currentPosition, -seekBackIncrement, duration))
        }

        override fun seekForward() {
            if (locked()) return
            onAutoMixInterruptingIntent()
            if (cast.active) {
                cast.seekTo(cast.positionMs + seekForwardIncrement)
                return
            }
            // From what the listener hears: during a loop mix the decoder sits
            // at the loop start while the mix plays on, and the player's own
            // seekForward would measure from there.
            super.seekTo(SeekOffset.target(currentPosition, +seekForwardIncrement, duration))
        }

        override fun seekToPrevious() {
            if (locked()) return
            onAutoMixInterruptingIntent()
            if (cast.active) {
                castPrevious()
                return
            }
            super.seekToPrevious()
        }

        override fun seekToDefaultPosition() {
            if (locked()) return
            onAutoMixInterruptingIntent()
            if (cast.active) {
                cast.seekTo(0L)
                return
            }
            super.seekToDefaultPosition()
        }

        override fun seekToDefaultPosition(mediaItemIndex: Int) {
            if (locked()) return
            onAutoMixInterruptingIntent()
            super.seekToDefaultPosition(mediaItemIndex)
        }

        override fun setMediaItems(mediaItems: List<MediaItem>, resetPosition: Boolean) {
if (locked()) {
         onRejectedMediaItems(mediaItems)
         return
     }
     if (hasStaleSpotifyAccount(mediaItems) || refusesQueue(mediaItems)) {
         onRejectedMediaItems(mediaItems)
         return refuse()
     }
     onUserIntent()
     onAutoMixInterruptingIntent()
            super.setMediaItems(mediaItems, resetPosition)
            onReplacedMediaItems(mediaItems)
            onQueueSet(mediaItems)
        }

        override fun setMediaItems(
            mediaItems: List<MediaItem>,
            startIndex: Int,
            startPositionMs: Long,
        ) {
if (locked()) {
         onRejectedMediaItems(mediaItems)
         return
     }
     if (hasStaleSpotifyAccount(mediaItems) || refusesQueue(mediaItems)) {
         onRejectedMediaItems(mediaItems)
         return refuse()
     }
     onUserIntent()
     onAutoMixInterruptingIntent()
            super.setMediaItems(mediaItems, startIndex, startPositionMs)
            onReplacedMediaItems(mediaItems)
            onQueueSet(mediaItems)
        }

        // Every other way the running order can change from outside: Play next,
        // Add to queue, removing a row, dragging one. None of these move the
        // playhead, so before they were reported the party's copy of the queue
        // silently went stale and only caught up at the next track change.
        //
        // All refused while locked: the queue is what plays next, so a listener
        // who can reorder it is still choosing the music.
        override fun addMediaItems(index: Int, mediaItems: List<MediaItem>) {
if (locked() || hasStaleSpotifyAccount(mediaItems)) {
         onRejectedMediaItems(mediaItems)
         return
     }
     onUserIntent()
     onAutoMixInterruptingIntent()
            super.addMediaItems(index, mediaItems)
        }

        override fun addMediaItems(mediaItems: List<MediaItem>) {
if (locked() || hasStaleSpotifyAccount(mediaItems)) {
         onRejectedMediaItems(mediaItems)
         return
     }
     onUserIntent()
     onAutoMixInterruptingIntent()
            super.addMediaItems(mediaItems)
        }

        override fun removeMediaItem(index: Int) {
            if (locked()) return
            onAutoMixInterruptingIntent()
            super.removeMediaItem(index)
        }

        override fun removeMediaItems(fromIndex: Int, toIndex: Int) {
            if (locked()) return
            onAutoMixInterruptingIntent()
            super.removeMediaItems(fromIndex, toIndex)
        }

        override fun moveMediaItem(currentIndex: Int, newIndex: Int) {
            if (locked()) return
            onAutoMixInterruptingIntent()
            super.moveMediaItem(currentIndex, newIndex)
        }

        override fun moveMediaItems(fromIndex: Int, toIndex: Int, newIndex: Int) {
            if (locked()) return
            onAutoMixInterruptingIntent()
            super.moveMediaItems(fromIndex, toIndex, newIndex)
        }

        override fun replaceMediaItem(index: Int, mediaItem: MediaItem) {
            val items = listOf(mediaItem)
            if (locked() || hasStaleSpotifyAccount(items)) {
                onRejectedMediaItems(items)
                return
            }
            onUserIntent()
            onAutoMixInterruptingIntent()
            super.replaceMediaItem(index, mediaItem)
        }

        override fun replaceMediaItems(
            fromIndex: Int,
            toIndex: Int,
            mediaItems: List<MediaItem>,
        ) {
            if (locked() || hasStaleSpotifyAccount(mediaItems)) {
                onRejectedMediaItems(mediaItems)
                return
            }
            onUserIntent()
            onAutoMixInterruptingIntent()
            super.replaceMediaItems(fromIndex, toIndex, mediaItems)
        }

        override fun clearMediaItems() {
            if (locked()) return
            onAutoMixInterruptingIntent()
            super.clearMediaItems()
        }

        override fun getMediaMetadata(): MediaMetadata {
            val base = wrappedPlayer.mediaMetadata
            val subtitle = getSubtitle()
            return if (!subtitle.isNullOrBlank()) {
                base.buildUpon().setSubtitle(subtitle).build()
            } else {
                base
            }
        }

        override fun seekTo(mediaItemIndex: Int, positionMs: Long) {
            if (locked()) return
            onUserIntent()
            crossfade.onSkipRequested()
            if (mediaItemIndex !in 0 until wrappedPlayer.mediaItemCount) return
            // The track already on the receiver: a position in it is the
            // receiver's to seek, not the paused phone's.
            if (cast.active && mediaItemIndex == wrappedPlayer.currentMediaItemIndex) {
                cast.seekTo(positionMs)
                return
            }
            val skipped = skippedByQueueJump(currentMediaItemIndex, mediaItemIndex)
            if (skipped == null) {
                wrappedPlayer.seekTo(mediaItemIndex, positionMs)
                return
            }

            // A direct choice of a later queue row bypasses items between current and target.
            // Invariant: A queue jump may consume/delete USER_QUEUE items only when jumping within
            // USER_QUEUE. Jumps to any other tier (CONTEXT or AUTOPLAY) must NEVER delete USER_QUEUE items.
            val targetTier = wrappedPlayer.getMediaItemAt(mediaItemIndex).queueTier
            val removableIndices = mutableListOf<Int>()
            for (i in skipped) {
                val tier = wrappedPlayer.getMediaItemAt(i).queueTier
                val isRemovable = if (targetTier == QueueTier.USER_QUEUE) {
                    tier == QueueTier.USER_QUEUE
                } else {
                    tier != QueueTier.USER_QUEUE
                }
                if (isRemovable) {
                    removableIndices.add(i)
                }
            }

            // Remove in reverse order so preceding indices remain valid during removal
            for (i in removableIndices.asReversed()) {
                wrappedPlayer.removeMediaItem(i)
            }
            var newTargetIndex = mediaItemIndex - removableIndices.count { it < mediaItemIndex }
            // Whatever was kept still sits between here and the target. Seeking
            // past it would leave it behind the playhead, where
            // [QueueCoordinator.consumePlayedUserQueue] deletes it on the next
            // transition — so the target moves up to play next instead, with
            // the kept rows following it, the same order an in-app tap gives.
            val nextIndex = wrappedPlayer.currentMediaItemIndex + 1
            if (newTargetIndex > nextIndex) {
                wrappedPlayer.moveMediaItem(newTargetIndex, nextIndex)
                newTargetIndex = nextIndex
            }
            wrappedPlayer.seekTo(newTargetIndex, positionMs)
        }

        override fun seekToPreviousMediaItem() {
            if (locked()) return
            onUserIntent()
            crossfade.onSkipRequested()
            if (cast.active) {
                castPrevious()
                return
            }
            wrappedPlayer.seekToPrevious()
        }

        override fun seekToNextMediaItem() {
            if (locked()) return
            onUserIntent()
            crossfade.onSkipRequested()
            wrappedPlayer.seekToNextMediaItem()
        }

        override fun seekToNext() {
            if (locked()) return
            onUserIntent()
            crossfade.onSkipRequested()
            wrappedPlayer.seekToNext()
        }
    }

    /**
     * Moves off a track that strict mode refuses to play.
     *
     * Scans forward for the first item that [AppSettings.isSongBlocked] does
     * not reject rather than stepping one item at a time: a radio can contain
     * a run of marked tracks, and one posted seek per track would flash each of
     * them through the notification. When nothing ahead is allowed the player
     * pauses instead of wrapping into the same blocked run.
     */
    private fun skipBlockedMediaItem(exoPlayer: ExoPlayer) {
        Handler(Looper.getMainLooper()).post {
            val current = exoPlayer.currentMediaItem ?: return@post
            if (!AppSettings.isSongBlocked(current.toSong())) return@post
            val nextIndex = (exoPlayer.currentMediaItemIndex + 1 until exoPlayer.mediaItemCount)
                .firstOrNull { index ->
                    !AppSettings.isSongBlocked(exoPlayer.getMediaItemAt(index).toSong())
                }
            if (nextIndex != null) {
                exoPlayer.seekTo(nextIndex, 0L)
                exoPlayer.play()
            } else {
                exoPlayer.pause()
            }
        }
    }

    /**
     * Handles browsing and content resolution for Android Auto and other MediaBrowser clients.
     */
    private inner class MediaLibraryCallback : MediaLibrarySession.Callback {

        override fun onConnect(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): MediaSession.ConnectionResult {
            val sessionCommands = MediaSession.ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS
                .buildUpon()
                .add(favoriteCommand)
                .add(autoplayCommand)
                .add(shuffleCommand)
                .add(startStationCommand)
                .add(revertToOriginalCommand)
                .add(swapToVersionCommand)
                .add(beginRadioQueueCommand)
                .add(commitRadioQueueCommand)
                .add(upgradeQualityCommand)
                .add(swapVersionCommand)
                .add(reorderQueueCommand)
                .add(queueDragCommand)
                .build()
            return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                .setAvailablePlayerCommands(MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS)
                .setAvailableSessionCommands(sessionCommands)
                .build()
        }

        override fun onPostConnect(session: MediaSession, controller: MediaSession.ControllerInfo) {
            if (session.isAutoCompanionController(controller) || session.isAutomotiveController(controller)) {
                carControllers += controller
                refreshCustomLayouts()
            }
        }

        override fun onDisconnected(session: MediaSession, controller: MediaSession.ControllerInfo) {
            if (carControllers.remove(controller)) refreshCustomLayouts()
        }

        override fun onCustomCommand(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            customCommand: SessionCommand,
            args: Bundle,
        ): ListenableFuture<SessionResult> {
            when (customCommand.customAction) {
                ACTION_TOGGLE_AUTOPLAY -> toggleAutoplayFromNotification()
                ACTION_TOGGLE_SHUFFLE -> toggleShuffleFromSession()
                ACTION_START_STATION -> startStationFromSession()
                ACTION_REVERT_TO_ORIGINAL -> revertCurrentToOriginal()
                ACTION_SWAP_TO_VERSION -> swapCurrentToVersion(args)
                ACTION_BEGIN_RADIO_QUEUE -> beginRadioQueue()
                ACTION_COMMIT_RADIO_QUEUE -> player?.let(::saveQueueSnapshotImmediately)
                ACTION_UPGRADE_QUALITY -> {
                    val outcome = upgradeQualityNow()
                    return Futures.immediateFuture(
                        SessionResult(
                            SessionResult.RESULT_SUCCESS,
                            Bundle().apply { putString(EXTRA_UPGRADE_OUTCOME, outcome.wire) },
                        ),
                    )
                }
                ACTION_SWAP_VERSION -> {
                    val bundle = args.getBundle(EXTRA_SWAP_MEDIA_ITEM)
                    if (bundle != null) {
                        val targetSong = songFromBundle(bundle)
                        smoothSwapCurrentTrackVersion(targetSong.toMediaItem())
                    }
                }
                ACTION_REORDER_QUEUE -> player?.let { QueueShuffle.reorderFromCommand(it, args) }
                ACTION_QUEUE_DRAG -> {
                    if (args.getBoolean(EXTRA_QUEUE_DRAG_ACTIVE, false)) {
                        partySync?.beginQueueDrag()
                    } else {
                        partySync?.endQueueDrag()
                    }
                }
                ACTION_TOGGLE_FAVORITE -> session.player.currentMediaItem?.mediaId?.let {
                    toggleFavoriteFromNotification(it)
                }
                else -> return Futures.immediateFuture(
                    SessionResult(SessionError.ERROR_NOT_SUPPORTED),
                )
            }
            // The actual YouTube rating is asynchronous. The command itself has been accepted;
            // the notification is refreshed when the network write completes.
            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
        }

        override fun onGetLibraryRoot(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<MediaItem>> {
            val isRecent = params?.isRecent == true ||
                params?.extras?.getBoolean("android.service.media.extra.RECENT") == true ||
                params?.extras?.getBoolean("androidx.media.MediaBrowserCompat.EXTRA_RECENT") == true

            val rootId = if (isRecent) MEDIA_RECENTS_ID else MEDIA_ROOT_ID
            val rootExtras = buildContentStyleBundle(
                CONTENT_STYLE_GRID_ITEM_HINT_VALUE,
                CONTENT_STYLE_LIST_ITEM_HINT_VALUE,
            )
            val rootItem = MediaItem.Builder()
                .setMediaId(rootId)
                .setMediaMetadata(
                    MediaMetadata.Builder()
                        .setTitle(getString(R.string.app_name))
                        .setIsBrowsable(true)
                        .setIsPlayable(false)
                        .setFolderType(MediaMetadata.FOLDER_TYPE_MIXED)
                        .setExtras(rootExtras)
                        .build(),
                )
                .build()
            val rootParams = LibraryParams.Builder()
                .setExtras(rootExtras)
                .build()
            scope.launch(Dispatchers.IO) {
                if (currentSpotifyToken() != null) {
                    launch { runCatching { cachedSpotifyDaylist() } }
                    launch { runCatching { cachedSpotifyHomeFeed() } }
                    launch { runCatching { cachedSpotifyPlaylists(waitTimeoutMs = 30_000L) } }
                }
                launch { runCatching { cachedHomeFeed() } }
                launch { runCatching { cachedQuickPicksSongs() } }
            }

            return Futures.immediateFuture(LibraryResult.ofItem(rootItem, rootParams))
        }

        override fun onGetChildren(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            parentId: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = answeredWithSpotifyFallback { owner, registerSpotifyRebuild ->
            // [owner]: the session these rows are listed in. A listing cached
            // for its listener is cached again under it, nothing lands after a
            // switch, and an account's folder is handed over under it or not
            // at all (see [answered]).
            val isGridFolder = parentId == MEDIA_ROOT_ID ||
                parentId == MEDIA_PLAYLISTS_ID ||
                parentId == MEDIA_SPOTIFY_ID
            val returnParams = LibraryParams.Builder().setExtras(
                buildContentStyleBundle(
                    if (isGridFolder) CONTENT_STYLE_GRID_ITEM_HINT_VALUE else CONTENT_STYLE_LIST_ITEM_HINT_VALUE,
                    CONTENT_STYLE_LIST_ITEM_HINT_VALUE,
                ),
            ).build()
            var spotifyDependentChildren = parentId == MEDIA_SPOTIFY_ID ||
                parentId == MEDIA_QUICK_PICKS_ID ||
                parentId == MEDIA_PLAYLISTS_ID ||
                parentId.startsWith("spotify_playlist:") ||
                parentId.startsWith("spotify_album:") ||
                parentId.startsWith("spotify_artist:") ||
                parentId.startsWith(AUTO_SPOTIFY_ROW_PREFIX)
            fun wrapChildrenAnswer(
                rows: List<MediaItem>,
                spotifyBound: Boolean = spotifyDependentChildren,
            ): SessionAnswer<LibraryResult<ImmutableList<MediaItem>>> =
                SessionAnswer(
                    LibraryResult.ofItemList(ImmutableList.copyOf(paginate(rows, page, pageSize)), returnParams),
                    // The root's own folders, Downloads and the device's music belong
                    // to no account; everything else was read for this one.
                    bound = parentId !in ACCOUNT_FREE_FOLDERS,
                    stale = LibraryResult.ofItemList(ImmutableList.of(), returnParams),
                    spotifyBound = spotifyBound,
                )
            val items: List<MediaItem> = when (parentId) {
                MEDIA_ROOT_ID -> listOf(
                    createFolderItem(MEDIA_QUICK_PICKS_ID, getString(R.string.auto_quick_picks), folderType = MediaMetadata.FOLDER_TYPE_MIXED),
                    createFolderItem(MEDIA_RECENTS_ID, getString(R.string.auto_recents), folderType = MediaMetadata.FOLDER_TYPE_PLAYLISTS),
                    createFolderItem(MEDIA_PLAYLISTS_ID, getString(R.string.playlists), folderType = MediaMetadata.FOLDER_TYPE_MIXED, isGrid = true),
                    createFolderItem(MEDIA_LIKED_ID, getString(R.string.auto_liked), folderType = MediaMetadata.FOLDER_TYPE_PLAYLISTS),
                    createFolderItem(MEDIA_MORE_ID, getString(R.string.more), folderType = MediaMetadata.FOLDER_TYPE_MIXED),
                )
                MEDIA_MORE_ID -> listOf(
                    createFolderItem(MEDIA_SPOTIFY_ID, getString(R.string.spotify), folderType = MediaMetadata.FOLDER_TYPE_MIXED, isGrid = true),
                    createFolderItem(MEDIA_DOWNLOADS_ID, getString(R.string.downloads), folderType = MediaMetadata.FOLDER_TYPE_MIXED),
                    createFolderItem(MEDIA_LOCAL_MUSIC_ID, getString(R.string.local_music), folderType = MediaMetadata.FOLDER_TYPE_MIXED),
                )
                MEDIA_SPOTIFY_ID -> {
                    val spotifySessionAtStart = spotifySessionStamp()
                    val spotifySignedIn = spotifySessionAtStart.token != null
                    val spHomeRecord = snapshotSpotifyHomeRecord(spotifySessionAtStart)
                    val dlRecord = snapshotSpotifyDaylistRecord(spotifySessionAtStart)
                    val spHomeSnap = spHomeRecord?.item
                    val dlSnap = dlRecord?.item
                    val recentsListing = snapshotRecents()
                    val quickListing = snapshotQuickPicks()
                    val ytHomeRecord = snapshotHome()
                    val recentsSnap = recentsListing?.songs.orEmpty()
                    val quickSnap = quickListing?.songs.orEmpty()
                    val ytHomeSnap = ytHomeRecord?.feed

                    val (daylist, spHome, recents, quickPicks, ytHome) = coroutineScope {
                        val dlJob = async {
                            if (!spotifySignedIn) null else dlSnap ?: cachedSpotifyDaylist(expectedSession = spotifySessionAtStart)
                        }
                        val spHomeJob = async {
                            if (!spotifySignedIn) null else spHomeSnap ?: cachedSpotifyHomeFeed(expectedSession = spotifySessionAtStart)
                        }
                        val recentsJob = async {
                            recentsSnap.ifEmpty { cachedRecentsSongs() }
                        }
                        val quickJob = async {
                            quickSnap.ifEmpty { cachedQuickPicksSongs() }
                        }
                        val ytHomeJob = async {
                            ytHomeSnap ?: cachedHomeFeed()
                        }
                        SpotifyHubBundle(
                            daylist = dlJob.await(),
                            spHome = spHomeJob.await(),
                            recents = recentsJob.await(),
                            quickPicks = quickJob.await(),
                            ytHome = ytHomeJob.await(),
                        )
                    }

                    val activeSpotifySession = spotifySessionStamp()
                    val sameSpotifyOwner = activeSpotifySession == spotifySessionAtStart
                    val deliveredDlRecord = if (sameSpotifyOwner) dlRecord else snapshotSpotifyDaylistRecord(activeSpotifySession)
                    val deliveredSpHomeRecord = if (sameSpotifyOwner) spHomeRecord else snapshotSpotifyHomeRecord(activeSpotifySession)
                    val deliveredDaylist = if (sameSpotifyOwner) daylist else deliveredDlRecord?.item
                    val deliveredSpHome = if (sameSpotifyOwner) spHome else deliveredSpHomeRecord?.item

                    val needRefreshDl = activeSpotifySession.token != null && (
                        (deliveredDlRecord != null && !isSpotifyDaylistFresh(deliveredDlRecord)) ||
                            (!sameSpotifyOwner && deliveredDaylist == null)
                    )
                    val needRefreshSpHome = activeSpotifySession.token != null && (
                        (deliveredSpHomeRecord != null && !isSpotifyHomeFresh(deliveredSpHomeRecord)) ||
                            (!sameSpotifyOwner && deliveredSpHome == null)
                    )
                    val needRefreshRecents = recentsListing != null && !isFresh(recentsListing.at, RECENTS_CACHE_TTL_MS)
                    val needRefreshQuick = quickListing != null && !isFresh(quickListing.at, QUICK_PICKS_CACHE_TTL_MS)
                    val needRefreshYtHome = ytHomeRecord != null && !isFresh(ytHomeRecord.at, HOME_CACHE_TTL_MS)
                    if (needRefreshDl || needRefreshSpHome || needRefreshRecents || needRefreshQuick || needRefreshYtHome) {
                        refreshFolderInBackground(
                            session = session,
                            parentId = parentId,
                            params = params,
                            expectedListener = owner,
                            expectedSpotifySession = activeSpotifySession,
                        ) {
                            val refreshed = coroutineScope {
                                val rDl = if (needRefreshDl) async { fetchFreshSpotifyDaylist(expectedSession = activeSpotifySession) } else null
                                val rSpHome = if (needRefreshSpHome) async { fetchFreshSpotifyHomeFeed(expectedSession = activeSpotifySession) } else null
                                val rRec = if (needRefreshRecents) async { fetchFreshRecentsSongs() } else null
                                val rQuick = if (needRefreshQuick) async { fetchFreshQuickPicksSongs() } else null
                                val rYtHome = if (needRefreshYtHome) async { fetchFreshHomeFeed() } else null
                                SpotifyHubBundle(
                                    daylist = rDl?.await(),
                                    spHome = rSpHome?.await(),
                                    recents = rRec?.await().orEmpty(),
                                    quickPicks = rQuick?.await().orEmpty(),
                                    ytHome = rYtHome?.await(),
                                )
                            }
                            if (listenerStamp() != owner || spotifySessionStamp() != activeSpotifySession) {
                                return@refreshFolderInBackground null
                            }
                            val updated = refreshed.daylist != null ||
                                refreshed.spHome != null ||
                                refreshed.recents.isNotEmpty() ||
                                refreshed.quickPicks.isNotEmpty() ||
                                refreshed.ytHome != null
                            if (!updated) {
                                null
                            } else {
                                buildSpotifyHubItems(
                                    spotifySignedIn = activeSpotifySession.token != null,
                                    daylist = snapshotSpotifyDaylistRecord(activeSpotifySession)?.item,
                                    spHome = snapshotSpotifyHomeRecord(activeSpotifySession)?.item,
                                    recents = snapshotRecents()?.songs.orEmpty(),
                                    quickPicks = snapshotQuickPicks()?.songs.orEmpty(),
                                    ytHome = snapshotHome()?.feed,
                                    updateCaches = false,
                                ).size
                            }
                        }
                    }
                    registerSpotifyRebuild { nowSession ->
                        val nowDlRecord = snapshotSpotifyDaylistRecord(nowSession)
                        val nowSpHomeRecord = snapshotSpotifyHomeRecord(nowSession)
                        val nowDaylist = if (nowSession == spotifySessionAtStart) daylist else nowDlRecord?.item
                        val nowSpHome = if (nowSession == spotifySessionAtStart) spHome else nowSpHomeRecord?.item
                        val needNowRefreshDl = nowSession.token != null && (!isSpotifyDaylistFresh(nowDlRecord) || nowDaylist == null)
                        val needNowRefreshSpHome = nowSession.token != null && (!isSpotifyHomeFresh(nowSpHomeRecord) || nowSpHome == null)
                        if (needNowRefreshDl || needNowRefreshSpHome) {
                            refreshFolderInBackground(
                                session = session,
                                parentId = parentId,
                                params = params,
                                expectedListener = owner,
                                expectedSpotifySession = nowSession,
                            ) {
                                val (rDl, rSpHome) = coroutineScope {
                                    val dlTask = if (needNowRefreshDl) async { fetchFreshSpotifyDaylist(expectedSession = nowSession) } else null
                                    val homeTask = if (needNowRefreshSpHome) async { fetchFreshSpotifyHomeFeed(expectedSession = nowSession) } else null
                                    dlTask?.await() to homeTask?.await()
                                }
                                if (listenerStamp() != owner || spotifySessionStamp() != nowSession) {
                                    return@refreshFolderInBackground null
                                }
                                if (rDl == null && rSpHome == null) {
                                    null
                                } else {
                                    buildSpotifyHubItems(
                                        spotifySignedIn = nowSession.token != null,
                                        daylist = snapshotSpotifyDaylistRecord(nowSession)?.item,
                                        spHome = snapshotSpotifyHomeRecord(nowSession)?.item,
                                        recents = snapshotRecents()?.songs.orEmpty(),
                                        quickPicks = snapshotQuickPicks()?.songs.orEmpty(),
                                        ytHome = snapshotHome()?.feed,
                                        updateCaches = false,
                                        owner = owner,
                                        spotifySession = nowSession,
                                    ).size
                                }
                            }
                        }
                        val canCache = listenerStamp() == owner && spotifySessionStamp() == nowSession
                        val rebuilt = buildSpotifyHubItems(
                            spotifySignedIn = nowSession.token != null,
                            daylist = nowDaylist,
                            spHome = nowSpHome,
                            recents = recents,
                            quickPicks = quickPicks,
                            ytHome = ytHome,
                            updateCaches = canCache,
                            owner = owner,
                            spotifySession = nowSession,
                        )
                        wrapChildrenAnswer(rebuilt, spotifyBound = true)
                    }
                    buildSpotifyHubItems(
                        spotifySignedIn = activeSpotifySession.token != null,
                        daylist = deliveredDaylist,
                        spHome = deliveredSpHome,
                        recents = recents,
                        quickPicks = quickPicks,
                        ytHome = ytHome,
                        updateCaches = true,
                        owner = owner,
                        spotifySession = activeSpotifySession,
                    )
                }
                MEDIA_RECENTS_ID -> {
                    val snapshot = snapshotRecents()
                    val listing = if (snapshot != null) {
                        if (!isFresh(snapshot.at, RECENTS_CACHE_TTL_MS)) {
                            refreshFolderInBackground(session, parentId, params, expectedListener = owner) {
                                cachedRecentsSongs().count { !AppSettings.isSongBlocked(it) }
                            }
                        }
                        snapshot
                    } else {
                        cachedRecentsListing()
                    }
                    val songs = listing?.songs.orEmpty().filterNot(AppSettings::isSongBlocked)
                    if (listing != null && listing.listener == owner.listener && listing.generation == owner.generation) cacheSongs(owner, songs)
                    if (listing != null && songs.isNotEmpty()) autoBrowseItems(
                        songs,
                        QueueSource(getString(R.string.auto_recents), PlaybackSourceType.HISTORY, parentId),
                        listener = AutoBrowseContexts.owner(listing.listener),
                    ) else listOf(
                        createInfoItem(
                            "msg:empty_recents",
                            getString(R.string.auto_empty_recents_title),
                            getString(R.string.auto_empty_recents_subtitle),
                        ),
                    )
                }
                MEDIA_QUICK_PICKS_ID -> {
                    val spotifySessionAtStart = spotifySessionStamp()
                    val spotifySignedIn = spotifySessionAtStart.token != null
                    val dlRecord = snapshotSpotifyDaylistRecord(spotifySessionAtStart)
                    val dlSnap = dlRecord?.item
                    val snapshot = snapshotQuickPicks()
                    val (daylist, listing) = coroutineScope {
                        val dlJob = async {
                            if (!spotifySignedIn) null else dlSnap ?: cachedSpotifyDaylist(expectedSession = spotifySessionAtStart)
                        }
                        val qpJob = async {
                            snapshot ?: cachedQuickPicksListing() ?: snapshotHome()?.let { home ->
                                home.feed.shelves.flatMap { it.items }
                                    .mapNotNull { it.toSongOrNull() }
                                    .distinctBy { it.videoId }
                                    .takeIf { it.isNotEmpty() }
                                    ?.let { AutoListing(0L, it, home.listener, generation = home.generation) }
                            }
                        }
                        dlJob.await() to qpJob.await()
                    }
                    val activeSpotifySession = spotifySessionStamp()
                    val sameSpotifyOwner = activeSpotifySession == spotifySessionAtStart
                    val deliveredDlRecord = if (sameSpotifyOwner) dlRecord else snapshotSpotifyDaylistRecord(activeSpotifySession)
                    val deliveredDaylist = if (sameSpotifyOwner) daylist else deliveredDlRecord?.item
                    val needRefreshDl = activeSpotifySession.token != null && (
                        (deliveredDlRecord != null && !isSpotifyDaylistFresh(deliveredDlRecord)) ||
                            (!sameSpotifyOwner && deliveredDaylist == null)
                    )
                    val needRefreshQp = snapshot != null && !isFresh(snapshot.at, QUICK_PICKS_CACHE_TTL_MS)
                    if (needRefreshDl || needRefreshQp) {
                        refreshFolderInBackground(
                            session = session,
                            parentId = parentId,
                            params = params,
                            expectedListener = owner,
                            expectedSpotifySession = activeSpotifySession,
                        ) {
                            val (freshDl, freshQp) = coroutineScope {
                                val rDl = if (needRefreshDl) async { fetchFreshSpotifyDaylist(expectedSession = activeSpotifySession) } else null
                                val rQp = if (needRefreshQp) async { cachedQuickPicksListing() } else null
                                rDl?.await() to rQp?.await()
                            }
                            if (listenerStamp() != owner || spotifySessionStamp() != activeSpotifySession) {
                                return@refreshFolderInBackground null
                            }
                            if (freshDl == null && freshQp == null) {
                                null
                            } else {
                                val dlCount = if (snapshotSpotifyDaylistRecord(activeSpotifySession) != null) 1 else 0
                                val qpSongs = snapshotQuickPicks()?.songs.orEmpty().ifEmpty {
                                    snapshotHome()?.feed?.shelves?.flatMap { it.items }
                                        ?.mapNotNull { it.toSongOrNull() }
                                        ?.distinctBy { it.videoId }
                                        .orEmpty()
                                }.filterNot(AppSettings::isSongBlocked)
                                (dlCount + qpSongs.size).coerceAtLeast(1)
                            }
                        }
                    }
                    val songs = listing?.songs.orEmpty().filterNot(AppSettings::isSongBlocked)
                    if (listing != null && listing.listener == owner.listener && listing.generation == owner.generation) cacheSongs(owner, songs)
                    val songItems = if (listing != null && songs.isNotEmpty()) {
                        autoBrowseItems(
                            songs,
                            QueueSource(getString(R.string.auto_quick_picks), PlaybackSourceType.HOME, parentId),
                            listener = AutoBrowseContexts.owner(listing.listener),
                            parentBrowseId = parentId,
                        )
                    } else {
                        emptyList()
                    }
                    fun buildQuickPicksRows(currentDaylist: SpotifyPlaylist?): List<MediaItem> {
                        val rows = mutableListOf<MediaItem>()
                        if (currentDaylist != null) {
                            rows += spotifyPlaylistToGridItem(currentDaylist)
                                .withGroupTitle(getString(R.string.auto_daylist))
                            val quickPicksTitle = getString(R.string.auto_quick_picks)
                            songItems.forEach { rows += it.withGroupTitle(quickPicksTitle) }
                        } else {
                            rows += songItems
                        }
                        return if (rows.isNotEmpty()) rows else listOf(
                            createInfoItem(
                                "msg:empty_quick_picks",
                                getString(R.string.auto_empty_quick_picks_title),
                                getString(R.string.auto_empty_quick_picks_subtitle),
                            ),
                        )
                    }
                    registerSpotifyRebuild { nowSession ->
                        val nowDlRecord = snapshotSpotifyDaylistRecord(nowSession)
                        val nowDaylist = if (nowSession == spotifySessionAtStart) daylist else nowDlRecord?.item
                        if (nowSession.token != null && (!isSpotifyDaylistFresh(nowDlRecord) || nowDaylist == null)) {
                            refreshFolderInBackground(
                                session = session,
                                parentId = parentId,
                                params = params,
                                expectedListener = owner,
                                expectedSpotifySession = nowSession,
                            ) {
                                val freshDl = fetchFreshSpotifyDaylist(expectedSession = nowSession)
                                if (listenerStamp() != owner || spotifySessionStamp() != nowSession) {
                                    return@refreshFolderInBackground null
                                }
                                if (freshDl == null) {
                                    null
                                } else {
                                    val dlCount = if (snapshotSpotifyDaylistRecord(nowSession) != null) 1 else 0
                                    val qpSongs = snapshotQuickPicks()?.songs.orEmpty().ifEmpty {
                                        snapshotHome()?.feed?.shelves?.flatMap { it.items }
                                            ?.mapNotNull { it.toSongOrNull() }
                                            ?.distinctBy { it.videoId }
                                            .orEmpty()
                                    }.filterNot(AppSettings::isSongBlocked)
                                    (dlCount + qpSongs.size).coerceAtLeast(1)
                                }
                            }
                        }
                        wrapChildrenAnswer(buildQuickPicksRows(nowDaylist), spotifyBound = true)
                    }
                    buildQuickPicksRows(deliveredDaylist)
                }
                MEDIA_LIKED_ID -> {
                    if (com.music.bitchord.data.innertube.Innertube.cookie == null) {
                        listOf(createLoginPromptItem())
                    } else {
                        // Captured once: the background refresh below replaces
                        // the cache, and the rows, their next page and their
                        // listener must all be the listing that was shown.
                        val snapshot = snapshotLiked()
                        val listing = if (snapshot != null) {
                            if (!isFresh(snapshot.at, LIKED_CACHE_TTL_MS)) {
                                refreshFolderInBackground(session, parentId, params, expectedListener = owner) {
                                    cachedLikedSongs().count { !AppSettings.isSongBlocked(it) }
                                }
                            }
                            snapshot
                        } else {
                            cachedLikedListing()
                        }
                        var songs = listing?.songs.orEmpty().filterNot(AppSettings::isSongBlocked)
                        var continuation = listing?.continuation
                        if (listing != null && listing.listener == owner.listener && listing.generation == owner.generation) {
                            cacheSongs(owner, songs)
                            var leadPages = 0
                            val bound = innertubeStamp(owner)
                            while (songs.isEmpty() && continuation != null && leadPages++ < AUTO_BLOCKED_LEAD_PAGES) {
                                val token = continuation
                                val more = try {
                                    withTimeoutOrNull(2_500L) {
                                        com.music.bitchord.data.innertube.Innertube.asListener(bound) {
                                            YtMusicRepository.moreSongs(token).getOrNull()
                                        }
                                    }
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (_: Exception) {
                                    null
                                } ?: break
                                if (owner != listenerStamp()) {
                                    songs = emptyList()
                                    continuation = null
                                    break
                                }
                                cacheSongs(owner, more.songs)
                                songs = more.songs.filterNot(AppSettings::isSongBlocked)
                                continuation = more.continuation
                            }
                        }
                        if (listing != null && songs.isNotEmpty()) {
                            autoBrowseItems(
                                songs,
                                QueueSource(getString(R.string.auto_liked), PlaybackSourceType.BROWSE, YtMusicRepository.LIKED_MUSIC),
                                listener = AutoBrowseContexts.owner(listing.listener),
                                continuation = continuation,
                            )
                        } else {
                            listOf(
                                createInfoItem(
                                    "msg:empty_liked",
                                    getString(R.string.auto_empty_liked_title),
                                    getString(R.string.auto_empty_liked_subtitle),
                                ),
                            )
                        }
                    }
                }
                MEDIA_DOWNLOADS_ID -> {
                    val downloaded = Downloads.getDownloadedSongs(this@PlaybackService)
.filterNot(AppSettings::isSongBlocked)
                    cacheSharedSongs(downloaded)
                    if (downloaded.isNotEmpty()) autoBrowseItems(
                        downloaded,
                        QueueSource(getString(R.string.downloads), PlaybackSourceType.BROWSE, parentId),
                        listener = null,
                    ) else listOf(
                        createInfoItem(
                            "msg:empty_downloads",
                            getString(R.string.auto_empty_offline_title),
                            getString(R.string.auto_empty_offline_subtitle),
                        ),
                    )
                }
                MEDIA_PLAYLISTS_ID -> {
                    val ytSignedIn = com.music.bitchord.data.innertube.Innertube.cookie != null
                    val spotifySessionAtStart = spotifySessionStamp()
                    val spotifySignedIn = spotifySessionAtStart.token != null
                    if (!ytSignedIn && !spotifySignedIn) {
                        listOf(createLoginPromptItem())
                    } else {
                        val spRecord = snapshotSpotifyPlaylistsRecord(spotifySessionAtStart)
                        val spSnap = spRecord?.items.orEmpty()
                        val ytRecord = if (ytSignedIn) playlistCardsCache[PLAYLIST_CARDS_KEY] else null
                        val ytSnap = ytRecord?.second.orEmpty()
                        val (spPlaylists, ytPlaylists) = coroutineScope {
                            val spJob = async {
                                if (!spotifySignedIn) emptyList() else spSnap.ifEmpty { cachedSpotifyPlaylists(expectedSession = spotifySessionAtStart) }
                            }
                            val ytJob = async {
                                if (!ytSignedIn) emptyList() else ytSnap.ifEmpty { cachedPlaylistCards() }
                            }
                            spJob.await() to ytJob.await()
                        }
                        val activeSpotifySession = spotifySessionStamp()
                        val sameSpotifyOwner = activeSpotifySession == spotifySessionAtStart
                        val deliveredSpRecord = if (sameSpotifyOwner) spRecord else snapshotSpotifyPlaylistsRecord(activeSpotifySession)
                        val deliveredSpPlaylists = if (sameSpotifyOwner) spPlaylists else deliveredSpRecord?.items.orEmpty()
                        val needRefreshSp = activeSpotifySession.token != null && (
                            (deliveredSpRecord != null && deliveredSpRecord.items.isNotEmpty() && !isSpotifyFresh(deliveredSpRecord)) ||
                                deliveredSpPlaylists.isEmpty()
                        )
                        val needRefreshYt = ytSignedIn && (
                            (ytRecord != null && ytSnap.isNotEmpty() && !isFresh(ytRecord.first, PLAYLISTS_CACHE_TTL_MS)) ||
                                ytPlaylists.isEmpty()
                        )
                        if (needRefreshSp || needRefreshYt) {
                            refreshFolderInBackground(
                                session = session,
                                parentId = parentId,
                                params = params,
                                expectedListener = owner,
                                expectedSpotifySession = activeSpotifySession,
                            ) {
                                var updated = false
                                val (freshSp, freshYt) = coroutineScope {
                                    val rSp = if (needRefreshSp) {
                                        async { fetchFreshSpotifyPlaylists(waitTimeoutMs = 30_000L, expectedSession = activeSpotifySession) }
                                    } else {
                                        null
                                    }
                                    val rYt = if (needRefreshYt) {
                                        async { fetchFreshPlaylistCards() }
                                    } else {
                                        null
                                    }
                                    rSp?.await() to rYt?.await()
                                }
                                if (listenerStamp() != owner || spotifySessionStamp() != activeSpotifySession) {
                                    return@refreshFolderInBackground null
                                }
                                if (!freshSp.isNullOrEmpty() || !freshYt.isNullOrEmpty()) {
                                    updated = true
                                }
                                val total = snapshotSpotifyPlaylistsRecord(activeSpotifySession)?.items.orEmpty().size +
                                    snapshotPlaylistCards().size
                                if (updated && total > 0) total else null
                            }
                        }
                        fun buildPlaylistsRows(
                            currentSpToken: String?,
                            currentSpPlaylists: List<SpotifyPlaylist>,
                        ): List<MediaItem> {
                            if (!ytSignedIn && currentSpToken == null) {
                                return listOf(createLoginPromptItem())
                            }
                            val rows = mutableListOf<MediaItem>()
                            if (currentSpPlaylists.isNotEmpty() && ytPlaylists.isNotEmpty()) {
                                val spTitle = getString(R.string.auto_spotify_playlists)
                                val ytTitle = getString(R.string.auto_youtube_playlists)
                                currentSpPlaylists.forEach { pl ->
                                    rows += spotifyPlaylistToGridItem(pl).withGroupTitle(spTitle)
                                }
                                ytPlaylists.forEach { pl ->
                                    rows += shelfToGridPlaylistItem(pl).withGroupTitle(ytTitle)
                                }
                            } else if (currentSpPlaylists.isNotEmpty()) {
                                val spTitle = getString(R.string.auto_spotify_playlists)
                                currentSpPlaylists.forEach { pl ->
                                    rows += spotifyPlaylistToGridItem(pl).withGroupTitle(spTitle)
                                }
                            } else if (ytPlaylists.isNotEmpty()) {
                                ytPlaylists.forEach { pl ->
                                    rows += shelfToGridPlaylistItem(pl)
                                }
                            }
                            return if (rows.isNotEmpty()) {
                                rows
                            } else {
                                listOf(
                                    createInfoItem(
                                        "msg:empty_playlists",
                                        getString(R.string.auto_empty_playlists_title),
                                        getString(R.string.auto_empty_playlists_subtitle),
                                    ),
                                )
                            }
                        }
                        registerSpotifyRebuild { nowSession ->
                            val nowSpRecord = snapshotSpotifyPlaylistsRecord(nowSession)
                            val nowSpPlaylists = if (nowSession == spotifySessionAtStart) {
                                spPlaylists
                            } else {
                                nowSpRecord?.items.orEmpty()
                            }
                            if (nowSession.token != null && (!isSpotifyFresh(nowSpRecord) || nowSpPlaylists.isEmpty())) {
                                refreshFolderInBackground(
                                    session = session,
                                    parentId = parentId,
                                    params = params,
                                    expectedListener = owner,
                                    expectedSpotifySession = nowSession,
                                ) {
                                    val freshSp = fetchFreshSpotifyPlaylists(
                                        waitTimeoutMs = 30_000L,
                                        expectedSession = nowSession,
                                    )
                                    if (listenerStamp() != owner || spotifySessionStamp() != nowSession) {
                                        return@refreshFolderInBackground null
                                    }
                                    val total = snapshotSpotifyPlaylistsRecord(nowSession)?.items.orEmpty().size +
                                        snapshotPlaylistCards().size
                                    if (!freshSp.isNullOrEmpty() && total > 0) total else null
                                }
                            }
                            wrapChildrenAnswer(buildPlaylistsRows(nowSession.token, nowSpPlaylists), spotifyBound = true)
                        }
                        buildPlaylistsRows(activeSpotifySession.token, deliveredSpPlaylists)
                    }
                }
                MEDIA_LOCAL_MUSIC_ID -> {
                    val local = LocalMediaRepository.getLocalMusic(this@PlaybackService)
.filterNot(AppSettings::isSongBlocked)
                    cacheSharedSongs(local)
                    if (local.isNotEmpty()) autoBrowseItems(
                        local,
                        QueueSource(getString(R.string.local_music), PlaybackSourceType.BROWSE, parentId),
                        listener = null,
                    ) else listOf(
                        createInfoItem(
                            "msg:empty_local",
                            getString(R.string.auto_empty_offline_title),
                            getString(R.string.auto_empty_offline_subtitle),
                        ),
                    )
                }
                else -> {
                    when {
                        parentId.startsWith("spotify_playlist:") -> {
                            val playlistId = parentId.removePrefix("spotify_playlist:")
                            val loaded = loadSpotifyPlaylistTracksWithStatus(playlistId)
                            val accountSession = loaded.session
                            val songs = if (accountSession != null && spotifySessionStamp() == accountSession) {
                                loaded.tracks
                                    .map(SpotifyHomeSource::songFor)
                                    .filterNot(AppSettings::isSongBlocked)
                            } else {
                                emptyList()
                            }
                            if (accountSession != null && songs.isNotEmpty()) {
                                cacheSpotifySongs(owner, accountSession, songs)
                                songs.forEach { song ->
                                    rememberAutoParent(
                                        spotifyPlaylistRowMediaId(parentId, song.videoId),
                                        parentId,
                                        owner,
                                        accountSession,
                                        trackId = song.videoId,
                                    )
                                }
                            }
                            val pendingFetch = loaded.inFlight
                            if (loaded.status == SpotifyPlaylistLoadStatus.IN_PROGRESS && pendingFetch != null) {
                                refreshFolderInBackground(
                                    session = session,
                                    parentId = parentId,
                                    params = params,
                                    expectedListener = owner,
                                    expectedSpotifySession = pendingFetch.session,
                                ) {
                                    val terminal = try {
                                        pendingFetch.deferred.await()
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (_: Exception) {
                                        null
                                    }
                                    if (terminal == null || !terminal.succeeded || terminal.tracks.isEmpty() || spotifySessionStamp() != pendingFetch.session) {
                                        null
                                    } else {
                                        terminal.tracks
                                            .map(SpotifyHomeSource::songFor)
                                            .count { !AppSettings.isSongBlocked(it) }
                                            .takeIf { it > 0 }
                                    }
                                }
                            }
                            if (songs.isNotEmpty()) {
                                songs.map { song ->
                                    song.toMediaItem(parentBrowseId = parentId)
                                        .withAutoSpotifySession(accountSession)
                                        .buildUpon()
                                        .setMediaId(spotifyPlaylistRowMediaId(parentId, song.videoId))
                                        .build()
                                }
                            } else {
                                listOf(
                                    createInfoItem(
                                        "msg:empty_spotify_tracks",
                                        getString(R.string.auto_empty_spotify_tracks_title),
                                        getString(R.string.auto_empty_spotify_tracks_subtitle),
                                    ),
                                )
                            }
                        }
                        parentId.startsWith("spotify_album:") -> {
                            val albumId = parentId.removePrefix("spotify_album:")
                            val spSession = spotifySessionStamp()
                            val songs = loadSpotifyAlbumTracks(albumId, owner = owner, expectedSession = spSession)
                                .map(SpotifyHomeSource::songFor)
                                .filterNot(AppSettings::isSongBlocked)
                            if (spotifySessionStamp() == spSession && songs.isNotEmpty()) {
                                cacheSpotifySongs(owner, spSession, songs)
                                songs.forEach { song ->
                                    rememberAutoParent(
                                        spotifyPlaylistRowMediaId(parentId, song.videoId),
                                        parentId,
                                        owner,
                                        spSession,
                                        trackId = song.videoId,
                                    )
                                }
                            }
                            if (spotifySessionStamp() == spSession && songs.isNotEmpty()) {
                                songs.map { song ->
                                    song.toMediaItem(parentBrowseId = parentId)
                                        .withAutoSpotifySession(spSession)
                                        .buildUpon()
                                        .setMediaId(spotifyPlaylistRowMediaId(parentId, song.videoId))
                                        .build()
                                }
                            } else {
                                listOf(
                                    createInfoItem(
                                        "msg:empty_spotify_album",
                                        getString(R.string.auto_empty_spotify_album_title),
                                        getString(R.string.auto_empty_spotify_album_subtitle, getString(R.string.app_name)),
                                    ),
                                )
                            }
                        }
                        parentId.startsWith("spotify_artist:") -> {
                            val artistId = parentId.removePrefix("spotify_artist:")
                            val spSession = spotifySessionStamp()
                            val songs = loadSpotifyArtistTracks(artistId, owner = owner, expectedSession = spSession)
                                .map(SpotifyHomeSource::songFor)
                                .filterNot(AppSettings::isSongBlocked)
                            if (spotifySessionStamp() == spSession && songs.isNotEmpty()) {
                                cacheSpotifySongs(owner, spSession, songs)
                                songs.forEach { song ->
                                    rememberAutoParent(
                                        spotifyPlaylistRowMediaId(parentId, song.videoId),
                                        parentId,
                                        owner,
                                        spSession,
                                        trackId = song.videoId,
                                    )
                                }
                            }
                            if (spotifySessionStamp() == spSession && songs.isNotEmpty()) {
                                songs.map { song ->
                                    song.toMediaItem(parentBrowseId = parentId)
                                        .withAutoSpotifySession(spSession)
                                        .buildUpon()
                                        .setMediaId(spotifyPlaylistRowMediaId(parentId, song.videoId))
                                        .build()
                                }
                            } else {
                                listOf(
                                    createInfoItem(
                                        "msg:empty_spotify_artist",
                                        getString(R.string.auto_empty_spotify_tracks_title),
                                        getString(R.string.auto_empty_spotify_artist_subtitle),
                                    ),
                                )
                            }
                        }
                        parentId.startsWith("playlist:") || parentId.startsWith("browse:") -> {
                            val id = parentId.substringAfter(':')
                            val browseId = if (parentId.startsWith("playlist:")) "VL$id" else id
                            val listener = currentListener()
                            val generation = com.music.bitchord.data.innertube.Innertube.listenerGeneration
                            val songPage = try {
                                withTimeoutOrNull(2500L) {
                                    YtMusicRepository.browseSongs(browseId).getOrNull()
                                        ?: if (browseId != id) YtMusicRepository.browseSongs(id).getOrNull() else null
                                }
                            } catch (_: Exception) {
                                null
                            }
                            // Discarded if the account changed during the read: the
                            // request may have been signed as either account. The
                            // generation also catches an A→B→A switch.
                            if (songPage == null || listener != currentListener() ||
                                com.music.bitchord.data.innertube.Innertube.listenerGeneration != generation
                            ) emptyList() else {
                                cacheSongs(ListenerStamp(listener, generation), songPage.songs)
                                // The queue is labelled as the app labels it:
                                // the page's own title, else the card's.
                                val title = songPage.header?.title
                                    ?: snapshotPlaylistCards().firstOrNull { it.browseId == browseId }?.title
                                    ?: getString(R.string.playlists)
                                // A first page of nothing but blocked songs is not an
                                // empty folder: the pages after it are read, a few at
                                // most and under the same session, until one has a
                                // playable row, and the folder starts from there.
                                var rows = songPage.songs.filterNot(AppSettings::isSongBlocked)
                                var continuation = songPage.continuation
                                var leadPages = 0
                                val session = com.music.bitchord.data.innertube.Innertube.ListenerStamp(listener, generation)
                                while (rows.isEmpty() && continuation != null && leadPages++ < AUTO_BLOCKED_LEAD_PAGES) {
                                    val token = continuation
                                    val more = try {
                                        withTimeoutOrNull(2500L) {
                                            com.music.bitchord.data.innertube.Innertube.asListener(session) {
                                                YtMusicRepository.moreSongs(token).getOrNull()
                                            }
                                        }
                                    } catch (e: kotlinx.coroutines.CancellationException) {
                                        throw e
                                    } catch (_: Exception) {
                                        null
                                    } ?: break
                                    if (listener != currentListener() ||
                                        com.music.bitchord.data.innertube.Innertube.listenerGeneration != generation
                                    ) {
                                        rows = emptyList()
                                        break
                                    }
                                    cacheSongs(ListenerStamp(listener, generation), more.songs)
                                    rows = more.songs.filterNot(AppSettings::isSongBlocked)
                                    continuation = more.continuation
                                }
                                autoBrowseItems(
                                    rows,
                                    QueueSource(title, PlaybackSourceType.BROWSE, browseId),
                                    continuation = continuation,
                                    listener = AutoBrowseContexts.owner(listener),
                                    parentBrowseId = parentId,
                                )
                            }
                        }
                        else -> {
                            val isSpotifyPlaylistRow = parentId.startsWith(AUTO_SPOTIFY_ROW_PREFIX)
                            val scopedParent = if (isSpotifyPlaylistRow) resolveAutoParentEntry(parentId) else null
                            val lookupId = if (isSpotifyPlaylistRow) scopedParent?.trackId else parentId
                            val cached = lookupId?.let(::cachedSongEntry)
                            if (cached != null && !AppSettings.isSongBlocked(cached.value.song)) {
                                if (!cached.shared && cached.value.spotifySession != null) {
                                    spotifyDependentChildren = true
                                }
                                val parentBrowse = if (cached.shared) null else scopedParent?.parentId ?: resolveAutoParent(parentId)
                                val item = cached.value.song
                                    .toMediaItem(parentBrowseId = parentBrowse)
                                    .withAutoSpotifySession(cached.value.spotifySession)
                                listOf(if (isSpotifyPlaylistRow) item.buildUpon().setMediaId(parentId).build() else item)
                            } else {
                                emptyList()
                            }
                        }
                    }
                }
            }
            wrapChildrenAnswer(items)
        }

        /**
         * An Auto request answered from [read] on IO, for the session it was
         * asked under: `owner`, taken here on the application thread before
         * anything suspends. The answer goes back to Media3 on that thread, in
         * a later task, inside that session's lock (see [deliver]). A folder,
         * a search page, a track or a queue read for one account therefore
         * reaches the browser, or is installed, before any switch or not at
         * all; once the session has ended, the answer's stale form goes
         * instead, or the request fails.
         */
        private fun <V> answered(read: suspend (owner: ListenerStamp) -> SessionAnswer<V>): ListenableFuture<V> =
            answeredWithSpotifyFallback { owner, _ -> read(owner) }

        private fun <V> answeredWithSpotifyFallback(
            read: suspend (
                owner: ListenerStamp,
                registerSpotifyRebuild: ((AppSettings.SpotifySessionStamp) -> SessionAnswer<V>) -> Unit,
            ) -> SessionAnswer<V>,
        ): ListenableFuture<V> {
            val owner = listenerStamp()
            val spotifyOwner = spotifySessionStamp()
            val delivered = SettableFuture.create<V>()
            val work = scope.launch(Dispatchers.IO) {
                var rebuildOnSpotifySwitch: ((AppSettings.SpotifySessionStamp) -> SessionAnswer<V>)? = null
                val answer = try {
                    read(owner) { rebuild -> rebuildOnSpotifySwitch = rebuild }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    delivered.setException(e)
                    return@launch
                }
                SessionAnswerTestHooks.beforeHandoff?.invoke()
                withContext(Dispatchers.Main) {
                    fun guardDelivery(
                        target: SessionAnswer<V>,
                        targetSpotifySession: AppSettings.SpotifySessionStamp,
                        complete: () -> Boolean,
                    ): Boolean? {
                        val runYouTube: () -> Boolean? = {
                            if (target.bound) {
                                com.music.bitchord.data.innertube.Innertube.whileListener(innertubeStamp(owner), complete)
                            } else {
                                complete()
                            }
                        }
                        return if (target.spotifyBound) {
                            AppSettings.whileSpotifySession(targetSpotifySession) { runYouTube() }
                        } else {
                            runYouTube()
                        }
                    }
                    val rebuild = rebuildOnSpotifySwitch
                    val initialSpotifyCurrent = spotifySessionStamp() == spotifyOwner
                    if (answer.spotifyBound && !initialSpotifyCurrent && rebuild != null) {
                        val rebuiltSession = spotifySessionStamp()
                        val rebuiltAnswer = rebuild(rebuiltSession)
                        delivered.deliver(rebuiltAnswer) { complete ->
                            guardDelivery(rebuiltAnswer, rebuiltSession, complete)
                        }
                    } else {
                        delivered.deliver(answer) { complete ->
                            guardDelivery(answer, spotifyOwner, complete)
                        }
                    }
                }
            }
            // The worker cancelled (the service going away) before it handed
            // anything over: the request ends instead of waiting forever.
            work.invokeOnCompletion { if (!delivered.isDone) delivered.cancel(false) }
            delivered.addListener({ if (delivered.isCancelled) work.cancel() }, MoreExecutors.directExecutor())
            return delivered
        }

        override fun onGetItem(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            mediaId: String,
        ): ListenableFuture<LibraryResult<MediaItem>> = answered { owner ->
            val unavailable = LibraryResult.ofItem(
                createInfoItem(
                    "msg:unavailable|$mediaId",
                    getString(R.string.auto_unavailable_title),
                    getString(R.string.auto_unavailable_subtitle),
                ),
                null,
            )
            if (AutoBrowseContexts.isAutoBrowseId(mediaId)) {
                val selection = autoBrowseContexts.select(mediaId, owner.listener)
                if (selection is AutoBrowseContexts.Selection.Found) {
                    // An account's row is handed over under the session it was
                    // looked up in, or as unavailable.
                    return@answered SessionAnswer(
                        LibraryResult.ofItem(selection.song.toMediaItem().buildUpon().setMediaId(mediaId).build(), null),
                        bound = selection.context.listener != null,
                        stale = unavailable,
                    )
                }
                // Expired or from another account: answered as unavailable below.
            }
            // A track found in the cache is the session's when it was read for it.
            var fromSession = false
            var fromSpotifySession = false
            val item = when (mediaId) {
                MEDIA_ROOT_ID -> MediaItem.Builder()
                    .setMediaId(MEDIA_ROOT_ID)
                    .setMediaMetadata(
                        MediaMetadata.Builder()
                            .setTitle(getString(R.string.app_name))
                            .setIsBrowsable(true)
                            .setIsPlayable(false)
                            .setFolderType(MediaMetadata.FOLDER_TYPE_MIXED)
                            .build(),
                    ).build()
                MEDIA_SPOTIFY_ID -> createFolderItem(MEDIA_SPOTIFY_ID, getString(R.string.spotify), folderType = MediaMetadata.FOLDER_TYPE_MIXED, isGrid = true)
                MEDIA_FLOW_PLAY_ID -> {
                    val spSession = spotifySessionStamp()
                    fromSession = true
                    fromSpotifySession = spSession.token != null
                    createFlowPlayItem(listener = owner.listener, spotifyToken = spSession.token)
                }
                MEDIA_RECENTS_ID -> createFolderItem(MEDIA_RECENTS_ID, getString(R.string.auto_recents), folderType = MediaMetadata.FOLDER_TYPE_PLAYLISTS)
                MEDIA_QUICK_PICKS_ID -> createFolderItem(MEDIA_QUICK_PICKS_ID, getString(R.string.auto_quick_picks), folderType = MediaMetadata.FOLDER_TYPE_MIXED)
                MEDIA_PLAYLISTS_ID -> createFolderItem(MEDIA_PLAYLISTS_ID, getString(R.string.playlists), folderType = MediaMetadata.FOLDER_TYPE_MIXED, isGrid = true)
                MEDIA_MORE_ID -> createFolderItem(MEDIA_MORE_ID, getString(R.string.more), folderType = MediaMetadata.FOLDER_TYPE_MIXED)
                MEDIA_LIKED_ID -> createFolderItem(MEDIA_LIKED_ID, getString(R.string.auto_liked), folderType = MediaMetadata.FOLDER_TYPE_PLAYLISTS)
                MEDIA_DOWNLOADS_ID -> createFolderItem(MEDIA_DOWNLOADS_ID, getString(R.string.downloads))
                MEDIA_LOCAL_MUSIC_ID -> createFolderItem(MEDIA_LOCAL_MUSIC_ID, getString(R.string.local_music))
                "msg:login_required" -> createLoginPromptItem()
                else -> {
                    if (mediaId.startsWith("msg:")) {
                        createInfoItem(
                            mediaId,
                            getString(R.string.auto_unavailable_title),
                            getString(R.string.auto_unavailable_subtitle),
                        )
                    } else {
                        val isSpotifyPlaylistRow = mediaId.startsWith(AUTO_SPOTIFY_ROW_PREFIX)
                        val scopedParent = if (isSpotifyPlaylistRow) resolveAutoParentEntry(mediaId) else null
                        val lookupId = if (isSpotifyPlaylistRow) scopedParent?.trackId else mediaId
                        val cached = lookupId?.let(::cachedSongEntry)
                        if (cached != null && !AppSettings.isSongBlocked(cached.value.song)) {
                            fromSession = !cached.shared
                            fromSpotifySession = !cached.shared && cached.value.spotifySession != null
                            val parentBrowse = if (cached.shared) null else scopedParent?.parentId ?: resolveAutoParent(mediaId)
                            val baseItem = cached.value.song
                                .toMediaItem(parentBrowseId = parentBrowse)
                                .withAutoSpotifySession(cached.value.spotifySession)
                            if (isSpotifyPlaylistRow) baseItem.buildUpon().setMediaId(mediaId).build() else baseItem
                        } else if (
                            mediaId.startsWith("playlist:") ||
                            mediaId.startsWith("browse:") ||
                            mediaId.startsWith("spotify_playlist:") ||
                            mediaId.startsWith("spotify_album:") ||
                            mediaId.startsWith("spotify_artist:")
                        ) {
                            val isAlbum = mediaId.contains("MPREb_") || mediaId.startsWith("spotify_album:")
                            val isArtist = mediaId.startsWith("spotify_artist:")
                            createGridPlaylistItem(
                                mediaId = mediaId,
                                title = when {
                                    isAlbum -> getString(R.string.auto_album)
                                    isArtist -> getString(R.string.auto_artist)
                                    else -> getString(R.string.playlists)
                                },
                                folderType = when {
                                    isAlbum -> MediaMetadata.FOLDER_TYPE_ALBUMS
                                    isArtist -> MediaMetadata.FOLDER_TYPE_ARTISTS
                                    else -> MediaMetadata.FOLDER_TYPE_PLAYLISTS
                                },
                            )
                        } else {
                            createInfoItem(
                                "msg:unavailable|$mediaId",
                                getString(R.string.auto_unavailable_title),
                                getString(R.string.auto_unavailable_subtitle),
                            )
                        }
                    }
                }
            }
            SessionAnswer(
                LibraryResult.ofItem(item, null),
                bound = fromSession,
                stale = unavailable,
                spotifyBound = fromSpotifySession,
            )
        }

        override fun onPlaybackResumption(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> = answered { owner ->
            // [owner]: the session these rows are read for. A write that lands
            // after a switch is dropped, and the home feed's rows are handed
            // over under it or not at all.
            val nothing = MediaSession.MediaItemsWithStartPosition(ImmutableList.of(), 0, 0L)
            // 1. If player currently holds items in its queue, resume from it.
            // The player is read on its own (main) thread; the rest of this
            // future stays on IO for the disk and network fallbacks. Reading
            // ExoPlayer from IO broke Media3's single-thread rule.
val fromPlayer = withContext(Dispatchers.Main) {
                val activePlayer = player
                if (activePlayer == null || activePlayer.mediaItemCount == 0) return@withContext null
                val currentItems = (0 until activePlayer.mediaItemCount).map { activePlayer.getMediaItemAt(it) }
                MediaSession.MediaItemsWithStartPosition(
                    ImmutableList.copyOf(currentItems),
                    activePlayer.currentMediaItemIndex.coerceIn(0, currentItems.size - 1),
                    activePlayer.currentPosition.coerceAtLeast(0L),
                )
            }
            if (fromPlayer != null) return@answered SessionAnswer(fromPlayer, bound = false)
            // 2. Fallback to local downloaded songs (offline-ready)
            val downloaded = Downloads.getDownloadedSongs(this@PlaybackService)
                .filterNot(AppSettings::isSongBlocked)
            if (downloaded.isNotEmpty()) {
                val items = downloaded.map { it.toMediaItem() }
                return@answered SessionAnswer(
                    MediaSession.MediaItemsWithStartPosition(ImmutableList.copyOf(items), 0, 0L),
                    bound = false,
                )
            }

            // 3. Fallback to device local music
            val localSongs = LocalMediaRepository.getLocalMusic(this@PlaybackService)
                .filterNot(AppSettings::isSongBlocked)
            if (localSongs.isNotEmpty()) {
                val items = localSongs.map { it.toMediaItem() }
                return@answered SessionAnswer(
                    MediaSession.MediaItemsWithStartPosition(ImmutableList.copyOf(items), 0, 0L),
                    bound = false,
                )
            }

            // 5. Fallback to Quick Picks / Home shelves
            val fallbackSongs = try {
                withTimeoutOrNull(2500L) {
                    val home = YtMusicRepository.home().getOrNull()
                    home?.shelves?.flatMap { shelf ->
                        shelf.items.mapNotNull { it.toMediaItemOrNull(owner) }
                    }?.distinctBy { it.mediaId }
                } ?: emptyList()
            } catch (_: Exception) {
                emptyList()
            }

            if (fallbackSongs.isNotEmpty()) {
                return@answered SessionAnswer(
                    MediaSession.MediaItemsWithStartPosition(ImmutableList.copyOf(fallbackSongs), 0, 0L),
                    bound = true,
                    stale = nothing,
                )
            }

            // Return empty instead of throwing an unhandled exception to prevent crash
            SessionAnswer(nothing, bound = false)
        }

        override fun onSearch(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<Void>> = scope.future(Dispatchers.IO) {
            // The session these rows are read for: a write that lands after a switch is dropped.
            val owner = listenerStamp()
            val response = computeSearchResponse(query, owner)
            if (owner != listenerStamp() || response == null || !storeSearchResponse(query, response, owner)) {
                session.notifySearchResultChanged(browser, query, 0, params)
                return@future LibraryResult.ofVoid(params)
            }
            val displayCount = buildSearchDisplayItems(query, response, owner).size
            session.notifySearchResultChanged(browser, query, displayCount, params)
            LibraryResult.ofVoid(params)
        }

        override fun onGetSearchResult(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = answered { owner ->
            // [owner]: the session these rows are read for. A write that lands
            // after a switch is dropped, and the rows reach the browser under
            // it or not at all: a switch first answers none (see [answered]).
            val returnParams = LibraryParams.Builder().setExtras(
                buildContentStyleBundle(
                    CONTENT_STYLE_LIST_ITEM_HINT_VALUE,
                    CONTENT_STYLE_LIST_ITEM_HINT_VALUE,
                ),
            ).build()
            val response = autoSearchCache[query]
                ?.takeIf(::isSearchResponseValidForCurrentAccount)
                ?: (spotifySessionStamp().takeIf { it.token == null }?.let { spSession ->
                    searchCache[query]?.let { (songs, browses) ->
                        CachedSearchResponse(
                            provider = SearchProvider.YOUTUBE,
                            accountKey = com.music.bitchord.data.innertube.Innertube.cookie,
                            spotifyAccountKey = null,
                            spotifySessionStamp = spSession,
                            listenerStamp = owner,
                            ytSongs = songs,
                            ytBrowses = browses,
                        )
                    }
                })
                ?: computeSearchResponse(query, owner)?.takeIf {
                    owner == listenerStamp() && storeSearchResponse(query, it, owner)
                }
            val items = if (owner == listenerStamp() && response != null) {
                buildSearchDisplayItems(query, response, owner)
            } else {
                emptyList()
            }
            SessionAnswer(
                LibraryResult.ofItemList(ImmutableList.copyOf(paginate(items, page, pageSize)), returnParams),
                bound = true,
                stale = LibraryResult.ofItemList(ImmutableList.of(), returnParams),
                spotifyBound = response?.provider == SearchProvider.SPOTIFY,
            )
        }

        private fun tagAndSchedulePartialSpans(
            resolved: List<MediaItem>,
            partialSpans: List<PartialSpotifySpan>,
            owner: ListenerStamp,
        ): TaggedSpotifyBatch {
            val resolvedAccountKey = resolved.firstNotNullOfOrNull { item ->
                item.mediaMetadata.extras?.getString(EXTRA_AUTO_SPOTIFY_TOKEN)
            } ?: spotifyAccountKey(partialSpans.firstOrNull()?.inFlight?.session)
            if (partialSpans.isEmpty()) {
                return TaggedSpotifyBatch(
                    items = resolved,
                    spotifyAccountKey = resolvedAccountKey,
                    scheduled = emptyList(),
                )
            }
            val tagged = resolved.toMutableList()
            val toSchedule = mutableListOf<PendingSpotifyQueueAppend>()
            for (span in partialSpans) {
                if (span.startOffset !in 0..tagged.size || span.endOffset !in (span.startOffset + 1)..tagged.size) {
                    continue
                }
                val queueToken = spotifyQueueTokenSeq.incrementAndGet()
                for (index in span.startOffset until span.endOffset) {
                    tagged[index] = tagged[index].withAutoQueueToken(queueToken, span.inFlight.session)
                }
                toSchedule += PendingSpotifyQueueAppend(
                    queueToken = queueToken,
                    parentId = span.parentId,
                    initialRawCount = span.initialRawCount,
                    inFlight = span.inFlight,
                    owner = owner,
                )
            }
            toSchedule.forEach(::scheduleSpotifyPlaylistQueueCompletion)
            return TaggedSpotifyBatch(
                items = tagged,
                spotifyAccountKey = resolvedAccountKey,
                scheduled = toSchedule,
            )
        }

        override fun onSetMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: List<MediaItem>,
            startIndex: Int,
            startPositionMs: Long,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> = answered { owner ->
            if (mediaItems.isEmpty()) {
                return@answered SessionAnswer(
                    MediaSession.MediaItemsWithStartPosition(ImmutableList.of(), 0, 0L),
                    bound = false,
                )
            }
            if (hasStaleSpotifyAccountItems(mediaItems)) {
                throw CancellationException("Spotify account changed before queue replacement")
            }
            // Android Auto hands over the tapped song, not the folder around
            // it. A row listed with an auto-browse id names the listing it
            // came from, so the queue is that folder in the order shown.
            val selected = AutoBrowseContexts.pickSelected(mediaItems, startIndex) { it.mediaId }
            if (AutoBrowseContexts.isAutoBrowseId(selected?.mediaId)) {
                return@answered playAutoBrowseSelection(mediaSession, controller, selected!!.mediaId, startPositionMs, owner)
            }
            // Older rows (and controllers that keep extras) still carry the
            // parent folder: rebuild it so the queue follows the playlist's
            // own order and AutoPlay only starts after its last track.
            expandPlaylistContext(mediaSession, controller, mediaItems, startIndex, startPositionMs, owner)?.let { return@answered it }
            val partialSpans = mutableListOf<PartialSpotifySpan>()
            val answer = resolveMediaItemsFrom(
                mediaItems = mediaItems,
                startIndex = startIndex,
                owner = owner,
                onPartialSpotifyPlaylistSpan = { span -> partialSpans += span },
            )
            val (resolved, resolvedStart) = answer.value
            if (resolved.isEmpty()) {
                throw IllegalArgumentException("No playable items resolved for setMediaItems request")
            }
            val batch = tagAndSchedulePartialSpans(
                resolved = resolved,
                partialSpans = partialSpans,
                owner = owner,
            )
            if (
                hasStaleSpotifyAccountItems(batch.items) ||
                (batch.spotifyAccountKey != null && spotifyAccountKey() != batch.spotifyAccountKey)
            ) {
                batch.scheduled.forEach(::cancelPendingSpotifyQueueAppend)
                throw CancellationException("Spotify account changed before queue replacement")
            }
            val validIndex = resolvedStart.coerceIn(0, (batch.items.size - 1).coerceAtLeast(0))
            val staleResult = answer.stale?.let { (staleItems, staleStart) ->
                val staleIndex = staleStart.coerceIn(0, (staleItems.size - 1).coerceAtLeast(0))
                MediaSession.MediaItemsWithStartPosition(
                    ImmutableList.copyOf(staleItems),
                    staleIndex,
                    startPositionMs.coerceAtLeast(0L),
                )
            }
            SessionAnswer(
                MediaSession.MediaItemsWithStartPosition(
                    ImmutableList.copyOf(batch.items),
                    validIndex,
                    startPositionMs.coerceAtLeast(0L),
                ),
                bound = answer.bound,
                stale = staleResult,
                onStale = { batch.scheduled.forEach(::cancelPendingSpotifyQueueAppend) },
                spotifyBound = answer.spotifyBound || batch.spotifyAccountKey != null,
            )
        }

        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: List<MediaItem>,
        ): ListenableFuture<List<MediaItem>> = answered { owner ->
            if (mediaItems.isEmpty()) {
                return@answered SessionAnswer(emptyList(), bound = false)
            }
            if (hasStaleSpotifyAccountItems(mediaItems)) {
                throw CancellationException("Spotify account changed before queue items were added")
            }
            val partialSpans = mutableListOf<PartialSpotifySpan>()
            val answer = resolveMediaItemsFrom(
                mediaItems = mediaItems,
                startIndex = 0,
                owner = owner,
                onPartialSpotifyPlaylistSpan = { span -> partialSpans += span },
            )
            val resolved = answer.value.first
            if (resolved.isEmpty()) {
                throw IllegalArgumentException("No playable items resolved for addMediaItems request")
            }
            val batch = tagAndSchedulePartialSpans(
                resolved = resolved,
                partialSpans = partialSpans,
                owner = owner,
            )
            if (
                hasStaleSpotifyAccountItems(batch.items) ||
                (batch.spotifyAccountKey != null && spotifyAccountKey() != batch.spotifyAccountKey)
            ) {
                batch.scheduled.forEach(::cancelPendingSpotifyQueueAppend)
                throw CancellationException("Spotify account changed before queue items were added")
            }
            SessionAnswer(
                batch.items,
                bound = answer.bound,
                stale = answer.stale?.first?.takeIf { it.isNotEmpty() },
                onStale = { batch.scheduled.forEach(::cancelPendingSpotifyQueueAppend) },
                spotifyBound = answer.spotifyBound || batch.spotifyAccountKey != null,
            )
        }

        private suspend fun expandPlaylistContext(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: List<MediaItem>,
            startIndex: Int,
            startPositionMs: Long = 0L,
            owner: ListenerStamp = listenerStamp(),
        ): SessionAnswer<MediaSession.MediaItemsWithStartPosition>? {
            if (mediaItems.size != 1) return null
            val tappedItem = mediaItems.first()
            val allowAutoParentFallback =
                controller.packageName != packageName ||
                    session.isAutoCompanionController(controller) ||
                    session.isAutomotiveController(controller)
            val isSpotifyPlaylistRow = tappedItem.mediaId.startsWith(AUTO_SPOTIFY_ROW_PREFIX)
            val scopedParent = if (isSpotifyPlaylistRow || allowAutoParentFallback) {
                resolveAutoParentEntry(tappedItem.mediaId)
            } else {
                null
            }
            if (isSpotifyPlaylistRow && scopedParent == null) return null
            val parent = if (isSpotifyPlaylistRow) {
                scopedParent!!.parentId
            } else {
                tappedItem.mediaMetadata.extras?.getString(EXTRA_AUTO_PARENT)
                    ?: scopedParent?.parentId
                    ?: return null
            }
            val tapped = scopedParent?.trackId ?: tappedItem.mediaId
            val startPos = startPositionMs.coerceAtLeast(0L)
            if (parent.startsWith("spotify_playlist:")) {
                val playlistId = parent.removePrefix("spotify_playlist:")
                val loaded = loadSpotifyPlaylistTracksWithStatus(playlistId)
                val resolvingSession = loaded.session ?: return null
                var rawTracks = loaded.tracks
                var pendingInFlight = if (loaded.status == SpotifyPlaylistLoadStatus.IN_PROGRESS) loaded.inFlight else null
                var songs = rawTracks
                    .map(SpotifyHomeSource::songFor)
                    .filterNot(AppSettings::isSongBlocked)
                var found = songs.indexOfFirst { it.videoId == tapped }
                val activeFetch = pendingInFlight
                if (found < 0 && activeFetch != null) {
                    val waited = awaitQualifyingSpotifyPlaylistPage(
                        activeFetch = activeFetch,
                        timeoutMs = 10_000L,
                    ) { track ->
                        val song = SpotifyHomeSource.songFor(track)
                        song.videoId == tapped && !AppSettings.isSongBlocked(song)
                    }
                    if (spotifySessionStamp() != activeFetch.session) return null
                    if (waited != null) {
                        val (waitedTracks, isTerminal) = waited
                        rawTracks = waitedTracks
                        if (isTerminal) {
                            pendingInFlight = null
                        }
                    } else {
                        val cachedComplete = spotifyPlaylistTracksCache[playlistId]
                            ?.takeIf { it.session == activeFetch.session && it.complete && it.items.isNotEmpty() }
                            ?.items
                        if (cachedComplete != null) {
                            rawTracks = cachedComplete
                            pendingInFlight = null
                        } else {
                            rawTracks = activeFetch.partial.value
                        }
                    }
                    songs = rawTracks
                        .map(SpotifyHomeSource::songFor)
                        .filterNot(AppSettings::isSongBlocked)
                    found = songs.indexOfFirst { it.videoId == tapped }
                }
                if (songs.isEmpty()) return null
                if (songs.size <= 1 && pendingInFlight == null) return null
                if (found < 0) return null
                val index = if (found >= 0) found else 0
                val positionMs = if (found >= 0) startPos else 0L
                val finalPending = pendingInFlight
                val accountSession = finalPending?.session ?: resolvingSession
                if (spotifySessionStamp() != accountSession) return null
                cacheSpotifySongs(owner, accountSession, songs)
                songs.forEach { song ->
                    rememberAutoParent(
                        spotifyPlaylistRowMediaId(parent, song.videoId),
                        parent,
                        owner,
                        accountSession,
                        trackId = song.videoId,
                    )
                }
                val queueToken = if (finalPending != null) spotifyQueueTokenSeq.incrementAndGet() else 0L
                val fullItems = songs.map { song ->
                    val item = song.toMediaItem(parentBrowseId = parent)
                    if (queueToken != 0L) {
                        item.withAutoQueueToken(queueToken, accountSession)
                    } else {
                        item.withAutoSpotifySession(accountSession)
                    }
                }
                val scheduledAppend = if (finalPending != null) {
                    PendingSpotifyQueueAppend(
                        queueToken = queueToken,
                        parentId = parent,
                        initialRawCount = rawTracks.size,
                        inFlight = finalPending,
                        owner = owner,
                    ).also(::scheduleSpotifyPlaylistQueueCompletion)
                } else {
                    null
                }
                return SessionAnswer(
                    MediaSession.MediaItemsWithStartPosition(ImmutableList.copyOf(fullItems), index, positionMs),
                    bound = true,
                    onStale = { scheduledAppend?.let(::cancelPendingSpotifyQueueAppend) },
                    spotifyBound = true,
                )
            }
            val answer = resolveMediaItemsFrom(listOf(MediaItem.Builder().setMediaId(parent).build()), 0, owner)
            val full = answer.value.first
            if (full.size <= 1) return null
            val found = full.indexOfFirst { it.mediaId == tapped }
            if (found < 0) return null
            val index = if (found >= 0) found else 0
            val positionMs = if (found >= 0) startPos else 0L
            return SessionAnswer(
                MediaSession.MediaItemsWithStartPosition(ImmutableList.copyOf(full), index, positionMs),
                bound = answer.bound,
                spotifyBound = answer.spotifyBound,
            )
        }

        private suspend fun awaitQualifyingSpotifyPlaylistPage(
            activeFetch: InFlightSpotifyTracks,
            timeoutMs: Long,
            qualifies: (SpotifyTrack) -> Boolean,
        ): Pair<List<SpotifyTrack>, Boolean>? = try {
            withTimeoutOrNull(timeoutMs) {
                coroutineScope {
                    val pageWait = async {
                        activeFetch.partial.first { pageTracks ->
                            pageTracks.any(qualifies)
                        }
                    }
                    val doneWait = async {
                        try {
                            activeFetch.deferred.await()
                        } catch (e: CancellationException) {
                            if (!currentCoroutineContext().isActive) throw e
                            null
                        } catch (_: Exception) {
                            null
                        }
                    }
                    select<Pair<List<SpotifyTrack>, Boolean>> {
                        doneWait.onAwait { terminal ->
                            pageWait.cancel()
                            (terminal?.tracks ?: emptyList()) to true
                        }
                        pageWait.onAwait { pageTracks ->
                            doneWait.cancel()
                            pageTracks to false
                        }
                    }
                }
            }
        } catch (e: CancellationException) {
            if (!currentCoroutineContext().isActive) throw e
            null
        } catch (_: Exception) {
            null
        }

        private suspend fun resolveSpotifyPlaylistItems(
            playlistId: String,
            parentId: String = "spotify_playlist:$playlistId",
            owner: ListenerStamp = listenerStamp(),
            onPartialSpotifyPlaylist: ((parentId: String, initialRawCount: Int, inFlight: InFlightSpotifyTracks) -> Unit)? = null,
        ): List<MediaItem> {
            val loaded = loadSpotifyPlaylistTracksWithStatus(playlistId)
            val resolvingSession = loaded.session ?: return emptyList()
            var rawTracks = loaded.tracks
            var pending = if (loaded.status == SpotifyPlaylistLoadStatus.IN_PROGRESS) loaded.inFlight else null
            var songs = rawTracks
                .map(SpotifyHomeSource::songFor)
                .filterNot(AppSettings::isSongBlocked)
            val activeFetch = pending
            if (songs.isEmpty() && activeFetch != null) {
                val waited = awaitQualifyingSpotifyPlaylistPage(
                    activeFetch = activeFetch,
                    timeoutMs = 4_000L,
                ) { track ->
                    !AppSettings.isSongBlocked(SpotifyHomeSource.songFor(track))
                }
                if (spotifySessionStamp() != activeFetch.session) return emptyList()
                if (waited != null) {
                    val (waitedTracks, isTerminal) = waited
                    rawTracks = waitedTracks
                    if (isTerminal) {
                        pending = null
                    }
                } else {
                    val cachedComplete = spotifyPlaylistTracksCache[playlistId]
                        ?.takeIf { it.session == activeFetch.session && it.complete && it.items.isNotEmpty() }
                        ?.items
                    if (cachedComplete != null) {
                        rawTracks = cachedComplete
                        pending = null
                    } else {
                        rawTracks = activeFetch.partial.value
                    }
                }
                songs = rawTracks
                    .map(SpotifyHomeSource::songFor)
                    .filterNot(AppSettings::isSongBlocked)
            }
            val remainingFetch = pending
            val accountSession = remainingFetch?.session ?: resolvingSession
            if (spotifySessionStamp() != accountSession) return emptyList()
            cacheSpotifySongs(owner, accountSession, songs)
            songs.forEach { song ->
                rememberAutoParent(
                    spotifyPlaylistRowMediaId(parentId, song.videoId),
                    parentId,
                    owner,
                    accountSession,
                    trackId = song.videoId,
                )
            }
            if (remainingFetch != null && songs.isNotEmpty()) {
                onPartialSpotifyPlaylist?.invoke(parentId, rawTracks.size, remainingFetch)
            }
            return songs.map { it.toMediaItem(parentBrowseId = parentId).withAutoSpotifySession(accountSession) }
        }

        private suspend fun playAutoBrowseSelection(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaId: String,
            startPositionMs: Long,
            selectedAt: ListenerStamp,
        ): SessionAnswer<MediaSession.MediaItemsWithStartPosition> {
            val selection = autoBrowseContexts.select(mediaId, selectedAt.listener)
            if (selection !is AutoBrowseContexts.Selection.Found) {
                withContext(Dispatchers.Main) {
                    mediaSession.sendError(
                        controller,
                        SessionError(SessionError.ERROR_BAD_VALUE, getString(R.string.auto_unavailable_subtitle)),
                    )
                }
                throw IllegalArgumentException("Auto browse row unusable: $selection")
            }
            val context = selection.context
            val songs = context.songs.filterNot { it.isUnresolvedSpotify }
            if (selection.song.isUnresolvedSpotify || songs.isEmpty()) {
                throw IllegalArgumentException("Selected track is unavailable")
            }
            val index = (0 until selection.index).count { !context.songs[it].isUnresolvedSpotify }
            val accountOwned = context.listener != null
            if (accountOwned) cacheSongs(selectedAt, songs) else cacheSharedSongs(songs)
            var pending: PendingAutoInstall? = null
            val built = withContext(Dispatchers.Main) {
                if (!context.belongsTo(currentListener()) || (accountOwned && listenerStamp() != selectedAt)) {
                    mediaSession.sendError(
                        controller,
                        SessionError(SessionError.ERROR_BAD_VALUE, getString(R.string.auto_unavailable_subtitle)),
                    )
return@withContext null
                }
                val exoPlayer = player
                val timeline = if (exoPlayer == null) emptyList() else {
                    (0 until exoPlayer.mediaItemCount).map { exoPlayer.getMediaItemAt(it).toSong() }
                }
                val currentIndex = exoPlayer?.currentMediaItemIndex ?: -1
                QueueCoordinator.buildContextQueue(timeline, currentIndex, songs, index, context.source)
                    .also { built ->
                        val startEntryId = built.timeline.getOrNull(built.startIndex)?.queueEntryId
                        val record = PendingAutoInstall(
                            startEntryId,
                            built.startIndex,
                            built.timeline.size,
                            owner = selectedAt.takeIf { accountOwned },
                        ) {
                            mediaSession.sendError(
                                controller,
                                SessionError(SessionError.ERROR_BAD_VALUE, getString(R.string.auto_unavailable_subtitle)),
                            )
                        }
                        pendingAutoInstalls.add(record)
                        pending = record
                        followAutoBrowseContinuation(context, record.installed)
                        pendingAutoInstalls.following = record
                    }
            } ?: throw IllegalArgumentException("Auto browse row unusable: ${AutoBrowseContexts.Selection.AccountChanged}")
            return SessionAnswer(
                MediaSession.MediaItemsWithStartPosition(
                    ImmutableList.copyOf(built.timeline.map { it.toMediaItem() }),
                    built.startIndex,
                    startPositionMs.coerceAtLeast(0L),
                ),
                bound = accountOwned,
                onStale = {
                    pending?.let { record ->
                        if (pendingAutoInstalls.refused(record)) clearAutoContinuation()
                        record.onRefused()
                    }
                },
            )
        }

        private suspend fun loadLeadingPlayableSongs(
            firstSongs: List<Song>,
            firstContinuation: String?,
            owner: ListenerStamp,
        ): List<Song> {
            if (owner != listenerStamp()) return emptyList()
            cacheSongs(owner, firstSongs)
            var rows = firstSongs.filterNot(AppSettings::isSongBlocked)
            if (rows.isNotEmpty()) return rows
            var continuation = firstContinuation
            var leadPages = 0
            val bound = innertubeStamp(owner)
            while (rows.isEmpty() && continuation != null && leadPages++ < AUTO_BLOCKED_LEAD_PAGES) {
                val token = continuation
                val more = try {
                    withTimeoutOrNull(2_500L) {
                        com.music.bitchord.data.innertube.Innertube.asListener(bound) {
                            YtMusicRepository.moreSongs(token).getOrNull()
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                } ?: break
                if (owner != listenerStamp()) return emptyList()
                cacheSongs(owner, more.songs)
                rows = more.songs.filterNot(AppSettings::isSongBlocked)
                continuation = more.continuation
            }
            return rows
        }

        private suspend fun resolveMediaItemsFrom(
            mediaItems: List<MediaItem>,
            startIndex: Int = 0,
            owner: ListenerStamp = listenerStamp(),
            onItemResolved: ((inputIndex: Int, outputStartIndex: Int, addedCount: Int) -> Unit)? = null,
            onPartialSpotifyPlaylistSpan: ((PartialSpotifySpan) -> Unit)? = null,
        ): SessionAnswer<Pair<List<MediaItem>, Int>> {
            val bound = innertubeStamp(owner)
            val resolved = SessionRows<MediaItem>()
            var resolvedStart = 0
            var anySpotifyBound = false
            fun addCached(
                entry: ListenerScopedCache.Entry<CachedSongEntry>,
                source: MediaItem,
                otherwise: () -> MediaItem,
            ) {
                if (!entry.shared && entry.value.spotifySession != null) {
                    anySpotifyBound = true
                }
                val row = entry.value.song.toMediaItem()
                    .withAutoSpotifySession(entry.value.spotifySession)
                    .preservingAutoSpotifyAccountKey(source)
                if (entry.shared) resolved.add(row) else resolved.addForSession(row, otherwise())
            }
            for ((inputIndex, item) in mediaItems.withIndex()) {
                if (inputIndex == startIndex) resolvedStart = resolved.size
                val startOffset = resolved.size
                var itemPartial: Triple<String, Int, InFlightSpotifyTracks>? = null
                val onPartialSpotifyPlaylist: (String, Int, InFlightSpotifyTracks) -> Unit = { parentId, initialRawCount, inFlight ->
                    itemPartial = Triple(parentId, initialRawCount, inFlight)
                }
                val id = item.mediaId
                val searchQuery = item.requestMetadata.searchQuery
                val spotifyUriRef = extractSpotifyUriRef(id, item.requestMetadata.mediaUri)
                val cachedById = cachedSongEntry(id)
                when {
                    AutoBrowseContexts.isAutoBrowseId(id) -> {
                        val selection = autoBrowseContexts.select(id, owner.listener)
                        if (selection is AutoBrowseContexts.Selection.Found) {
                            val rows = listOf(selection.song.toMediaItem())
                            if (selection.context.listener != null) resolved.addForSession(inputIndex, rows) else resolved.addAll(rows)
                        }
                    }
                    id.startsWith(AUTO_SPOTIFY_ROW_PREFIX) -> {
                        anySpotifyBound = true
                        val scoped = resolveAutoParentEntry(id)
                        val trackId = scoped?.trackId
                        if (scoped != null && trackId != null) {
                            val cached = cachedSongEntry(trackId)
                            val song = cached?.value?.song
                                ?: if (trackId.startsWith(SpotifyHomeSource.SPOTIFY_KEY_PREFIX)) {
                                    scoped.spotifySession?.let { spSession ->
                                        fetchSpotifyTrackById(
                                            trackId.removePrefix(SpotifyHomeSource.SPOTIFY_KEY_PREFIX),
                                            owner = owner,
                                            expectedSession = spSession,
                                        )
                                    }
                                } else {
                                    null
                                }
                            if (song != null && !AppSettings.isSongBlocked(song)) {
                                val row = song.toMediaItem(parentBrowseId = scoped.parentId)
                                    .withAutoSpotifySession(scoped.spotifySession)
                                    .preservingAutoSpotifyAccountKey(item)
                                resolved.addForSession(inputIndex, listOf(row))
                            } else {
                                resolved.addForSession(inputIndex, emptyList())
                            }
                        } else {
                            resolved.addForSession(inputIndex, emptyList())
                        }
                    }
                    spotifyUriRef != null -> {
                        anySpotifyBound = true
                        val (kind, spId) = spotifyUriRef
                        when (kind) {
                            "track" -> {
                                val spSession = spotifySessionStamp()
                                val song = fetchSpotifyTrackById(spId, owner = owner, expectedSession = spSession)
                                if (song != null && !AppSettings.isSongBlocked(song) && spotifySessionStamp() == spSession) {
                                    cacheSpotifySongs(owner, spSession, listOf(song))
                                    resolved.addForSession(
                                        inputIndex,
                                        listOf(song.toMediaItem().withAutoSpotifySession(spSession)),
                                    )
                                }
                            }
                            "playlist" -> {
                                val spItems = resolveSpotifyPlaylistItems(
                                    playlistId = spId,
                                    owner = owner,
                                    onPartialSpotifyPlaylist = onPartialSpotifyPlaylist,
                                )
                                resolved.addForSession(inputIndex, spItems)
                            }
                            "album" -> {
                                val spSession = spotifySessionStamp()
                                val songs = loadSpotifyAlbumTracks(spId, owner = owner, expectedSession = spSession)
                                    .map(SpotifyHomeSource::songFor)
                                    .filterNot(AppSettings::isSongBlocked)
                                if (spotifySessionStamp() == spSession) {
                                    cacheSpotifySongs(owner, spSession, songs)
                                    resolved.addForSession(
                                        inputIndex,
                                        songs.map {
                                            it.toMediaItem(parentBrowseId = "spotify_album:$spId")
                                                .withAutoSpotifySession(spSession)
                                        },
                                    )
                                }
                            }
                            "artist" -> {
                                val spSession = spotifySessionStamp()
                                val songs = loadSpotifyArtistTracks(spId, owner = owner, expectedSession = spSession)
                                    .map(SpotifyHomeSource::songFor)
                                    .filterNot(AppSettings::isSongBlocked)
                                if (spotifySessionStamp() == spSession) {
                                    cacheSpotifySongs(owner, spSession, songs)
                                    resolved.addForSession(
                                        inputIndex,
                                        songs.map {
                                            it.toMediaItem(parentBrowseId = "spotify_artist:$spId")
                                                .withAutoSpotifySession(spSession)
                                        },
                                    )
                                }
                            }
                        }
                    }
                    !searchQuery.isNullOrBlank() -> {
                        val q = searchQuery.trim()
                        val matchedFromSpotify = mutableListOf<MediaItem>()
                        val spSession = spotifySessionStamp()
                        if (spSession.token != null) {
                            if (q.contains("daylist", ignoreCase = true) || q.contains("day list", ignoreCase = true)) {
                                matchedFromSpotify.addAll(
                                    resolveSpotifyPlaylistItems(
                                        playlistId = SPOTIFY_DAYLIST_ID,
                                        owner = owner,
                                        onPartialSpotifyPlaylist = onPartialSpotifyPlaylist,
                                    ),
                                )
                            } else {
                                val (spSongs, spPlaylists, spAlbums) = searchSpotify(q, expectedSession = spSession, owner = owner)
                                val wantsPlaylist = q.contains("playlist", ignoreCase = true) ||
                                    q.contains("mix", ignoreCase = true)
                                val wantsAlbum = q.contains("album", ignoreCase = true)
                                when {
                                    wantsAlbum && spAlbums.isNotEmpty() -> {
                                        val albId = spAlbums.first().id
                                        val songs = loadSpotifyAlbumTracks(albId, owner = owner, expectedSession = spSession)
                                            .map(SpotifyHomeSource::songFor)
                                            .filterNot(AppSettings::isSongBlocked)
                                        if (spotifySessionStamp() == spSession) {
                                            cacheSpotifySongs(owner, spSession, songs)
                                            matchedFromSpotify.addAll(
                                                songs.map {
                                                    it.toMediaItem(parentBrowseId = "spotify_album:$albId")
                                                        .withAutoSpotifySession(spSession)
                                                },
                                            )
                                        }
                                    }
                                    wantsPlaylist && spPlaylists.isNotEmpty() -> {
                                        val plId = spPlaylists.first().id
                                        matchedFromSpotify.addAll(
                                            resolveSpotifyPlaylistItems(
                                                playlistId = plId,
                                                owner = owner,
                                                onPartialSpotifyPlaylist = onPartialSpotifyPlaylist,
                                            ),
                                        )
                                    }
                                    spSongs.isNotEmpty() -> {
                                        val songs = spSongs.filterNot(AppSettings::isSongBlocked)
                                        if (spotifySessionStamp() == spSession) {
                                            cacheSpotifySongs(owner, spSession, songs)
                                            matchedFromSpotify.addAll(
                                                songs.map { it.toMediaItem().withAutoSpotifySession(spSession) },
                                            )
                                        }
                                    }
                                    spPlaylists.isNotEmpty() -> {
                                        val plId = spPlaylists.first().id
                                        matchedFromSpotify.addAll(
                                            resolveSpotifyPlaylistItems(
                                                playlistId = plId,
                                                owner = owner,
                                                onPartialSpotifyPlaylist = onPartialSpotifyPlaylist,
                                            ),
                                        )
                                    }
                                    spAlbums.isNotEmpty() -> {
                                        val albId = spAlbums.first().id
                                        val songs = loadSpotifyAlbumTracks(albId, owner = owner, expectedSession = spSession)
                                            .map(SpotifyHomeSource::songFor)
                                            .filterNot(AppSettings::isSongBlocked)
                                        if (spotifySessionStamp() == spSession) {
                                            cacheSpotifySongs(owner, spSession, songs)
                                            matchedFromSpotify.addAll(
                                                songs.map {
                                                    it.toMediaItem(parentBrowseId = "spotify_album:$albId")
                                                        .withAutoSpotifySession(spSession)
                                                },
                                            )
                                        }
                                    }
                                }
                            }
                        }
if (matchedFromSpotify.isNotEmpty()) {
                            anySpotifyBound = true
                            resolved.addForSession(inputIndex, matchedFromSpotify)
                        } else {
                            val cachedYt = autoSearchCache[searchQuery]
                                ?.takeIf {
                                    it.provider == SearchProvider.YOUTUBE &&
                                        isSearchResponseValidForCurrentAccount(it)
                                }
                                ?.ytSongs
                                ?: searchCache[searchQuery]?.first
                            val rawSongs = if (!cachedYt.isNullOrEmpty()) {
                                cachedYt
                            } else {
                                try {
                                    withTimeoutOrNull(3_000L) {
                                        com.music.bitchord.data.innertube.Innertube.asListener(bound) {
                                            YtMusicRepository.search(searchQuery, SearchFilter.SONGS).getOrNull()
                                                ?.mapNotNull { if (it is SearchResult.Track) it.song else null }
                                        }
                                    } ?: emptyList()
                                } catch (_: Exception) {
                                    emptyList()
                                }
                            }
                            val songs = rawSongs.filterNot(AppSettings::isSongBlocked)
                            cacheSongs(owner, songs)
                            if (songs.isNotEmpty()) {
                                resolved.addForSession(inputIndex, songs.map { it.toMediaItem() })
                            }
                        }
                    }
                    id == MEDIA_FLOW_PLAY_ID -> {
                        val spSession = spotifySessionStamp()
                        if (spSession.token != null) anySpotifyBound = true
                        val flowSongs = com.music.bitchord.data.flow.FlowStore.readSnapshot(owner.listener, spSession.token)
                            ?.takeIf { owner == listenerStamp() && spotifySessionStamp() == spSession }
                            ?.first
                            ?.filterNot(AppSettings::isSongBlocked)
                            ?.takeIf { it.isNotEmpty() }
                            ?: (snapshotQuickPicks()?.songs.orEmpty().ifEmpty { cachedQuickPicksSongs() })
                                .filterNot(AppSettings::isSongBlocked)
                        if (owner == listenerStamp() && spotifySessionStamp() == spSession) {
                            cacheSongs(owner, flowSongs)
                            resolved.addForSession(inputIndex, flowSongs.map { it.toMediaItem() })
                        } else {
                            resolved.addForSession(inputIndex, emptyList())
                        }
                    }
                    id.startsWith("playlist:") -> {
                        val playlistId = id.removePrefix("playlist:")
                        val page = try {
                            withTimeoutOrNull(3_000L) {
                                com.music.bitchord.data.innertube.Innertube.asListener(bound) {
                                    YtMusicRepository.browseSongs("VL$playlistId").getOrNull()
                                        ?: YtMusicRepository.browseSongs(playlistId).getOrNull()
                                }
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            null
                        }
                        val songs = if (page != null) {
                            loadLeadingPlayableSongs(page.songs, page.continuation, owner)
                        } else {
                            emptyList()
                        }
                        resolved.addForSession(inputIndex, songs.map { it.toMediaItem(parentBrowseId = id) })
                    }
                    id.startsWith("browse:") -> {
                        val browseId = id.removePrefix("browse:")
                        val page = try {
                            withTimeoutOrNull(3_000L) {
                                com.music.bitchord.data.innertube.Innertube.asListener(bound) {
                                    YtMusicRepository.browseSongs(browseId).getOrNull()
                                }
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            null
                        }
                        val songs = if (page != null) {
                            loadLeadingPlayableSongs(page.songs, page.continuation, owner)
                        } else {
                            emptyList()
                        }
                        resolved.addForSession(inputIndex, songs.map { it.toMediaItem(parentBrowseId = id) })
                    }
                    id == MEDIA_ROOT_ID || id == MEDIA_RECENTS_ID -> {
                        resolved.addForSession(
                            inputIndex,
                            cachedRecentsSongs().filterNot(AppSettings::isSongBlocked).map { it.toMediaItem() },
                        )
                    }
                    id == MEDIA_QUICK_PICKS_ID -> {
                        resolved.addForSession(
                            inputIndex,
                            cachedQuickPicksSongs().filterNot(AppSettings::isSongBlocked).map { it.toMediaItem() },
                        )
                    }
                    id == MEDIA_LIKED_ID -> {
                        resolved.addForSession(
                            inputIndex,
                            cachedLikedSongs().filterNot(AppSettings::isSongBlocked).map { it.toMediaItem() },
                        )
                    }
                    id == MEDIA_DOWNLOADS_ID -> {
                        val downloaded = Downloads.getDownloadedSongs(this@PlaybackService)
                            .filterNot(AppSettings::isSongBlocked)
                        cacheSharedSongs(downloaded)
                        resolved.addAll(downloaded.map { it.toMediaItem() })
                    }
                    id == MEDIA_PLAYLISTS_ID -> {
                        val page = try {
                            withTimeoutOrNull(2_500L) {
                                com.music.bitchord.data.innertube.Innertube.asListener(bound) {
                                    val playlists = YtMusicRepository.userPlaylists().getOrNull() ?: emptyList()
                                    val first = playlists.firstOrNull()
                                    if (first != null) {
                                        YtMusicRepository.browseSongs("VL${first.playlistId}").getOrNull()
                                            ?: YtMusicRepository.browseSongs(first.playlistId).getOrNull()
                                    } else null
                                }
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            null
                        }
                        val songs = if (page != null) {
                            loadLeadingPlayableSongs(page.songs, page.continuation, owner)
                        } else {
                            emptyList()
                        }
                        resolved.addForSession(inputIndex, songs.map { it.toMediaItem() })
                    }
                    id == MEDIA_LOCAL_MUSIC_ID -> {
                        val local = LocalMediaRepository.getLocalMusic(this@PlaybackService)
                            .filterNot(AppSettings::isSongBlocked)
                        cacheSharedSongs(local)
                        resolved.addAll(local.map { it.toMediaItem() })
                    }
                    id.startsWith("msg:") -> Unit
                    // The track the controller named, with what is known of it.
                    // Known from the session's own reads, those details are the
                    // session's: after a switch the item goes as it was handed over.
                    cachedById != null -> {
                        if (!AppSettings.isSongBlocked(cachedById.value.song)) {
                            addCached(cachedById, item) {
                                (if (item.localConfiguration != null) item else item.toSong().toMediaItem())
                                    .preservingAutoSpotifyAccountKey(item)
                            }
                        }
                    }
                    item.localConfiguration != null -> {
                        resolved.add(item)
                    }
                    item.requestMetadata.mediaUri != null -> {
                        val uri = item.requestMetadata.mediaUri!!
                        val videoId = uri.getQueryParameter("v") ?: uri.lastPathSegment.orEmpty()
                        if (videoId.isNotEmpty() && !videoId.startsWith("http")) {
                            val asHanded = {
                                Song(
                                    videoId = videoId,
                                    title = item.mediaMetadata.title?.toString() ?: "Track",
                                    artist = item.mediaMetadata.artist?.toString() ?: "Artist",
                                    thumbnailUrl = null,
                                ).toMediaItem().preservingAutoSpotifyAccountKey(item)
                            }
                            val cached = cachedSongEntry(videoId)
                            if (cached != null) {
                                if (!AppSettings.isSongBlocked(cached.value.song)) {
                                    addCached(cached, item, asHanded)
                                }
                            } else {
                                resolved.add(asHanded())
                            }
                        } else {
                            resolved.add(item.buildUpon().setUri(uri).build().preservingAutoSpotifyAccountKey(item))
                        }
                    }
                    else -> {
                        // Not in the cache: [cachedById] was read for this very id.
                        resolved.add(item.toSong().toMediaItem().preservingAutoSpotifyAccountKey(item))
                    }
                }
                val addedCount = resolved.size - startOffset
                if (addedCount > 0) {
                    onItemResolved?.invoke(inputIndex, startOffset, addedCount)
                }
                itemPartial?.let { (parentId, initialRawCount, inFlight) ->
                    onPartialSpotifyPlaylistSpan?.invoke(
                        PartialSpotifySpan(
                            startOffset = startOffset,
                            endOffset = resolved.size,
                            parentId = parentId,
                            initialRawCount = initialRawCount,
                            inFlight = inFlight,
                        ),
                    )
                }
            }
            val current = resolved.finish(resolvedStart, current = true)
            val stale = resolved.finish(resolvedStart, current = false)
                .takeIf { it.first.isNotEmpty() }
            return SessionAnswer(
                value = current,
                bound = resolved.anyBound,
                stale = stale,
                spotifyBound = anySpotifyBound,
            )
        }
    }

    private fun buildContentStyleBundle(browsableHint: Int, playableHint: Int): Bundle =
        Bundle().apply {
            putInt(EXTRA_CONTENT_STYLE_BROWSABLE_HINT, browsableHint)
            putInt(EXTRA_CONTENT_STYLE_PLAYABLE_HINT, playableHint)
            putInt(EXTRA_CONTENT_STYLE_BROWSABLE_HINT_AX, browsableHint)
            putInt(EXTRA_CONTENT_STYLE_PLAYABLE_HINT_AX, playableHint)
            putInt(EXTRA_CONTENT_STYLE_BROWSABLE_HINT_LEGACY, browsableHint)
            putInt(EXTRA_CONTENT_STYLE_PLAYABLE_HINT_LEGACY, playableHint)
            putInt("android.media.extras.CONTENT_STYLE_BROWSABLE_HINT", browsableHint)
            putInt("android.media.extras.CONTENT_STYLE_PLAYABLE_HINT", playableHint)
            putInt("android.media.browse.CONTENT_STYLE_BROWSABLE_HINT", browsableHint)
            putInt("android.media.browse.CONTENT_STYLE_PLAYABLE_HINT", playableHint)
            putBoolean(EXTRA_CONTENT_STYLE_SUPPORTED, true)
            putBoolean(EXTRA_CONTENT_STYLE_SUPPORTED_AX, true)
        }

    /**
     * The slice of [items] a client asked for.
     *
     * The offset is counted in the client's own page size. The old code
     * counted in the *capped* one, so a client that asked for twenty items
     * a page and then asked for page two was answered with the forty-first
     * item onwards — the pages overlapped and the client walked over the
     * same rows twice, skipping nothing but seeing everything twice.
     *
     * A page size of zero means "no limit asked for", which some Android
     * Auto clients do send. It used to be read as "an empty page", and the
     * folder it was asked about came up blank on exactly the head units that
     * send it — the Playlists folder among them.
     */
    private fun <T> paginate(items: List<T>, page: Int, pageSize: Int): List<T> {
        if (page < 0 || items.isEmpty()) return emptyList()
        val size = if (pageSize <= 0) MAX_AUTO_PAGE_SIZE else pageSize.coerceAtMost(MAX_AUTO_PAGE_LIMIT)
        val fromLong = page.toLong() * size.toLong()
        if (fromLong >= items.size.toLong()) return emptyList()
        val from = fromLong.toInt()
        val to = (fromLong + size.toLong()).coerceAtMost(items.size.toLong()).toInt()
        return items.subList(from, to)
    }

private fun createGridPlaylistItem(
        mediaId: String,
        title: String,
        subtitle: String? = null,
        artworkUrl: String? = null,
        folderType: Int = MediaMetadata.FOLDER_TYPE_PLAYLISTS,
    ): MediaItem = MediaItem.Builder()
        .setMediaId(mediaId)
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(title)
                .setSubtitle(subtitle)
                .setArtworkUri(artworkUrl?.artworkAt(NOTIFICATION_ART_PX)?.let { youTubeThumbnailFallback(it) ?: it }?.let(Uri::parse))
                .setIsBrowsable(true)
                .setIsPlayable(false)
                .setFolderType(folderType)
                .setExtras(buildContentStyleBundle(CONTENT_STYLE_GRID_ITEM_HINT_VALUE, CONTENT_STYLE_LIST_ITEM_HINT_VALUE))
                .build(),
        )
        .build()

    private fun shelfToGridPlaylistItem(playlist: ShelfItem): MediaItem {
        val browseId = playlist.browseId ?: "VL${playlist.videoId}"
        val mediaId = if (browseId.startsWith("VL")) "playlist:${browseId.removePrefix("VL")}" else "browse:$browseId"
        return createGridPlaylistItem(
            mediaId = mediaId,
            title = playlist.title,
            subtitle = playlist.subtitle,
            artworkUrl = playlist.thumbnailUrl,
        )
    }

private fun spotifyPlaylistToGridItem(playlist: SpotifyPlaylist): MediaItem =
        createGridPlaylistItem(
            mediaId = "spotify_playlist:${playlist.id}",
            title = playlist.name,
            subtitle = playlist.owner,
            artworkUrl = playlist.imageUrl,
        )

    private fun spotifyAlbumToGridItem(album: SpotifyPlaylist): MediaItem =
        createGridPlaylistItem(
            mediaId = "spotify_album:${album.id}",
            title = album.name,
            subtitle = album.owner,
            artworkUrl = album.imageUrl,
            folderType = MediaMetadata.FOLDER_TYPE_ALBUMS,
        )

    private fun spotifyArtistToGridItem(artist: SpotifyPlaylist): MediaItem =
        createGridPlaylistItem(
            mediaId = "spotify_artist:${artist.id}",
            title = artist.name,
            subtitle = artist.owner,
            artworkUrl = artist.imageUrl,
            folderType = MediaMetadata.FOLDER_TYPE_ARTISTS,
        )

    private fun spotifyCardToMediaItem(
        card: SpotifyCard,
        updateCaches: Boolean = true,
        owner: ListenerStamp = listenerStamp(),
        spotifySession: AppSettings.SpotifySessionStamp? = null,
    ): MediaItem? = when (card.kind) {
        SpotifyCard.Kind.PLAYLIST -> {
            val playlistId = if (card.id == "tracks") SpotifyLibrary.LIKED_ID else card.id
            spotifyPlaylistToGridItem(
                SpotifyPlaylist(
                    id = playlistId,
                    name = card.title,
                    owner = card.subtitle.ifBlank { null },
                    imageUrl = card.imageUrl,
                ),
            )
        }
        SpotifyCard.Kind.ALBUM -> spotifyAlbumToGridItem(
            SpotifyPlaylist(
                id = card.id,
                name = card.title,
                owner = card.subtitle.ifBlank { null },
                imageUrl = card.imageUrl,
            ),
        )
        SpotifyCard.Kind.ARTIST -> spotifyArtistToGridItem(
            SpotifyPlaylist(
                id = card.id,
                name = card.title,
                owner = card.subtitle.ifBlank { null },
                imageUrl = card.imageUrl,
            ),
        )
        SpotifyCard.Kind.TRACK -> {
            val song = SpotifyHomeSource.songFor(
                SpotifyTrack(
                    id = card.id,
                    title = card.title,
                    artist = card.subtitle,
                    album = null,
                    durationMs = 0,
                    imageUrl = card.imageUrl,
                ),
            )
            if (AppSettings.isSongBlocked(song)) {
                null
            } else {
                if (updateCaches) {
                    if (spotifySession != null) {
                        cacheSpotifySongs(owner, spotifySession, listOf(song))
                    } else {
                        cacheSongs(owner, listOf(song))
                    }
                    clearAutoParent(song.videoId)
                }
                song.toMediaItem().withAutoSpotifySession(spotifySession)
            }
        }
        else -> null
    }
private data class SpotifyHubBundle(
        val daylist: SpotifyPlaylist?,
        val spHome: SpotifyHomeFeed?,
        val recents: List<Song>,
        val quickPicks: List<Song>,
        val ytHome: com.music.bitchord.data.model.HomeFeed?,
    )

    private fun buildSpotifyHubItems(
        spotifySignedIn: Boolean,
        daylist: SpotifyPlaylist?,
        spHome: SpotifyHomeFeed?,
        recents: List<Song>,
        quickPicks: List<Song>,
        ytHome: com.music.bitchord.data.model.HomeFeed?,
        updateCaches: Boolean,
        owner: ListenerStamp = listenerStamp(),
        spotifySession: AppSettings.SpotifySessionStamp? = null,
    ): List<MediaItem> {
        val appName = getString(R.string.app_name)
        val out = mutableListOf<MediaItem>()
        val seenIds = HashSet<String>()

        if (!spotifySignedIn) {
            out += createInfoItem(
                "msg:spotify_login",
                getString(R.string.auto_spotify_login_title),
                getString(R.string.auto_spotify_login_subtitle, appName),
            )
        }

        val madeForYouTitle = getString(R.string.auto_made_for_you)
        daylist?.let { dl ->
            if (seenIds.add("spotify_playlist:${dl.id}")) {
                out += spotifyPlaylistToGridItem(dl).withGroupTitle(madeForYouTitle)
            }
        }

        val jumpBackInTitle = getString(R.string.auto_jump_back_in)
        spHome?.shortcuts.orEmpty().forEach { card ->
            spotifyCardToMediaItem(card, updateCaches = updateCaches, owner = owner, spotifySession = spotifySession)?.let { mediaItem ->
                if (seenIds.add(mediaItem.mediaId)) {
                    out += mediaItem.withGroupTitle(jumpBackInTitle)
                }
            }
        }
        spHome?.shelves.orEmpty().forEach { shelf ->
            val sectionTitle = shelf.title.ifBlank { madeForYouTitle }
            shelf.cards.forEach { card ->
                spotifyCardToMediaItem(card, updateCaches = updateCaches, owner = owner, spotifySession = spotifySession)?.let { mediaItem ->
                    if (seenIds.add(mediaItem.mediaId)) {
                        out += mediaItem.withGroupTitle(sectionTitle)
                    }
                }
            }
        }

        val eligibleFlowSongs = com.music.bitchord.data.flow.FlowStore.readSnapshot(owner.listener, spotifySession?.token)
            ?.takeIf { owner == listenerStamp() && (spotifySession == null || spotifySessionStamp() == spotifySession) }
            ?.first
            ?.filterNot(AppSettings::isSongBlocked)
            .orEmpty()
        val eligibleQuickPicks = quickPicks.filterNot(AppSettings::isSongBlocked)
        val flowSongs = eligibleFlowSongs.ifEmpty { eligibleQuickPicks }
        if (flowSongs.isNotEmpty() && seenIds.add(MEDIA_FLOW_PLAY_ID)) {
            out += createFlowPlayItem(flowSongs).withGroupTitle(madeForYouTitle)
        }

        val recentsTitle = getString(R.string.auto_recents)
        recents.filterNot(AppSettings::isSongBlocked).take(6).forEach { song ->
            if (seenIds.add(song.videoId)) {
                if (updateCaches) {
                    cacheSongs(owner, listOf(song))
                    clearAutoParent(song.videoId)
                }
                out += song.toMediaItem().withGroupTitle(recentsTitle)
            }
        }

        val quickPicksTitle = getString(R.string.auto_quick_picks)
        eligibleQuickPicks.take(8).forEach { song ->
            if (seenIds.add(song.videoId)) {
                if (updateCaches) {
                    cacheSongs(owner, listOf(song))
                    clearAutoParent(song.videoId)
                }
                out += song.toMediaItem().withGroupTitle(quickPicksTitle)
            }
        }

        val recommendedTitle = getString(R.string.auto_recommended)
        ytHome?.shelves.orEmpty().forEach { shelf ->
            val sectionTitle = shelf.title.ifBlank { recommendedTitle }
            shelf.items.forEach { shelfItem ->
                val song = shelfItem.toSongOrNull()
                val browseId = shelfItem.browseId
                if (song != null && !AppSettings.isSongBlocked(song)) {
                    if (seenIds.add(song.videoId)) {
                        if (updateCaches) {
                            cacheSongs(owner, listOf(song))
                            clearAutoParent(song.videoId)
                        }
                        out += song.toMediaItem().withGroupTitle(sectionTitle)
                    }
                } else if (browseId != null) {
                    val gridItem = shelfToGridPlaylistItem(shelfItem)
                    if (seenIds.add(gridItem.mediaId)) {
                        out += gridItem.withGroupTitle(sectionTitle)
                    }
                }
            }
        }

        val hasContent = out.any { !it.mediaId.startsWith("msg:") }
        if (!hasContent) {
            val fallbackDownloads = Downloads.snapshotSongs()
                .filterNot(AppSettings::isSongBlocked)
            val fallbackTitle = getString(R.string.auto_recent_and_downloads)
            fallbackDownloads.forEach { song ->
                if (seenIds.add(song.videoId)) {
                    if (updateCaches) {
                        cacheSharedSongs(listOf(song))
                        clearAutoParent(song.videoId)
                    }
                    out += song.toMediaItem().withGroupTitle(fallbackTitle)
                }
            }
        }

        return out
    }
    private fun createFlowPlayItem(
        eligibleSongs: List<Song>? = null,
        listener: String? = currentListener(),
        spotifyToken: String? = spotifySessionStamp().token,
    ): MediaItem {
        val songs = eligibleSongs ?: (
            com.music.bitchord.data.flow.FlowStore.readSnapshot(listener, spotifyToken)
                ?.first
                ?.filterNot(AppSettings::isSongBlocked)
                ?.takeIf { it.isNotEmpty() }
                ?: snapshotQuickPicks()?.songs.orEmpty().filterNot(AppSettings::isSongBlocked)
        )
        val flowArt = songs.firstOrNull { !it.thumbnailUrl.isNullOrBlank() }?.thumbnailUrl
        return MediaItem.Builder()
            .setMediaId(MEDIA_FLOW_PLAY_ID)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(getString(R.string.flow))
                    .setSubtitle(getString(R.string.flow_subtitle))
                    .setArtworkUri(flowArt?.artworkAt(NOTIFICATION_ART_PX)?.let(Uri::parse))
                    .setIsBrowsable(false)
                    .setIsPlayable(songs.isNotEmpty())
                    .build(),
            )
            .build()
    }

    private fun MediaItem.withGroupTitle(groupTitle: String): MediaItem {
        val extras = Bundle(mediaMetadata.extras ?: Bundle()).apply {
            putString("android.media.browse.CONTENT_STYLE_GROUP_TITLE_HINT", groupTitle)
        }
        return buildUpon()
            .setMediaMetadata(mediaMetadata.buildUpon().setExtras(extras).build())
            .build()
    }

    private fun MediaItem.asPlayableSearchItem(groupTitle: String): MediaItem {
        val extras = Bundle(mediaMetadata.extras ?: Bundle()).apply {
            putString("android.media.browse.CONTENT_STYLE_GROUP_TITLE_HINT", groupTitle)
        }
        return buildUpon()
            .setMediaMetadata(
                mediaMetadata.buildUpon()
                    .setIsBrowsable(true)
                    .setIsPlayable(true)
                    .setExtras(extras)
                    .build(),
            )
            .build()
    }

    private fun extractSpotifyUriRef(mediaId: String, mediaUri: Uri?): Pair<String, String>? {
        val candidates = listOfNotNull(mediaId.takeIf { it.isNotBlank() }, mediaUri?.toString())
        for (raw in candidates) {
            if (raw.startsWith("spotify:track:")) {
                val id = raw.removePrefix("spotify:track:").substringBefore("?").trim()
                if (id.isNotEmpty()) return "track" to id
            }
            if (raw.startsWith("spotify:playlist:")) {
                val id = raw.removePrefix("spotify:playlist:").substringBefore("?").trim()
                if (id.isNotEmpty()) return "playlist" to id
            }
            if (raw.startsWith("spotify_playlist:")) {
                val id = raw.removePrefix("spotify_playlist:").substringBefore("?").trim()
                if (id.isNotEmpty()) return "playlist" to id
            }
            if (raw.startsWith("spotify:album:")) {
                val id = raw.removePrefix("spotify:album:").substringBefore("?").trim()
                if (id.isNotEmpty()) return "album" to id
            }
            if (raw.startsWith("spotify_album:")) {
                val id = raw.removePrefix("spotify_album:").substringBefore("?").trim()
                if (id.isNotEmpty()) return "album" to id
            }
            if (raw.startsWith("spotify:artist:")) {
                val id = raw.removePrefix("spotify:artist:").substringBefore("?").trim()
                if (id.isNotEmpty()) return "artist" to id
            }
            if (raw.startsWith("spotify_artist:")) {
                val id = raw.removePrefix("spotify_artist:").substringBefore("?").trim()
                if (id.isNotEmpty()) return "artist" to id
            }
            if (raw.startsWith("https://", ignoreCase = true) || raw.startsWith("http://", ignoreCase = true)) {
                val u = runCatching { Uri.parse(raw) }.getOrNull() ?: continue
                val scheme = u.scheme?.lowercase(Locale.ROOT)
                val host = u.host?.lowercase(Locale.ROOT)
                if (scheme == "https" && (host == "open.spotify.com" || host == "play.spotify.com")) {
                    val segs = u.pathSegments.filterNot { it.isBlank() || it.startsWith("intl-") }
                    val idx = segs.indexOfFirst { it == "track" || it == "playlist" || it == "album" || it == "artist" }
                    if (idx >= 0 && idx + 1 < segs.size) {
                        val value = Uri.decode(segs[idx + 1]).trim()
                        if (value.isNotEmpty() && !value.contains('/')) return segs[idx] to value
                    }
                }
            }
        }
        return null
    }

    private suspend fun searchSpotify(
        query: String,
        expectedSession: AppSettings.SpotifySessionStamp = spotifySessionStamp(),
        owner: ListenerStamp = listenerStamp(),
    ): Triple<List<Song>, List<SpotifyPlaylist>, List<SpotifyPlaylist>> {
        val safeQuery = query.trim().take(100)
        if (expectedSession.token == null || safeQuery.isEmpty() || spotifySessionStamp() != expectedSession) {
            return Triple(emptyList(), emptyList(), emptyList())
        }
        val libraryMatches = snapshotSpotifyPlaylistsRecord(expectedSession)?.items.orEmpty()
            .filter { it.name.contains(safeQuery, ignoreCase = true) }
        val wantsDaylist = safeQuery.contains("daylist", ignoreCase = true)
        var daylistMatch: List<SpotifyPlaylist> = emptyList()
        val apiResult = try {
            SpotifyGraphQL.withSession(expectedSession) {
                SpotifyGraphQL.withCallTimeout(4_500L) {
                    coroutineScope {
                        val daylistJob: Deferred<List<SpotifyPlaylist>>? = if (wantsDaylist) {
                            async(Dispatchers.IO) {
                                try {
                                    listOfNotNull(cachedSpotifyDaylist(expectedSession = expectedSession))
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (_: Exception) {
                                    emptyList()
                                }
                            }
                        } else {
                            null
                        }
                        val tracksJob = async(Dispatchers.IO) {
                            try {
                                SpotifySearch.searchPage(safeQuery, SearchFilter.SONGS).rows
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                emptyList()
                            }
                        }
                        val playlistsJob = async(Dispatchers.IO) {
                            try {
                                SpotifySearch.searchPage(safeQuery, SearchFilter.PLAYLISTS).rows
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                emptyList()
                            }
                        }
                        val albumsJob = async(Dispatchers.IO) {
                            try {
                                SpotifySearch.searchPage(safeQuery, SearchFilter.ALBUMS).rows
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                emptyList()
                            }
                        }
                        daylistMatch = daylistJob?.await().orEmpty()
                        val songs = tracksJob.await().mapNotNull { row ->
                            when (row) {
                                is SearchResult.Track -> row.song
                                is SearchResult.TopTrack -> row.song
                                else -> null
                            }
                        }.filterNot(AppSettings::isSongBlocked).distinctBy { it.videoId }
                        val playlists = playlistsJob.await().mapNotNull { row ->
                            val item = (row as? SearchResult.Browse)?.item ?: return@mapNotNull null
                            if (!item.browseId.startsWith(SPOTIFY_PAGE_PREFIX)) return@mapNotNull null
                            SpotifyPlaylist(
                                id = item.browseId.removePrefix(SPOTIFY_PAGE_PREFIX),
                                name = item.title,
                                owner = item.subtitle.ifBlank { null },
                                imageUrl = item.thumbnailUrl,
                            )
                        }.distinctBy { it.id }
                        val albums = albumsJob.await().mapNotNull { row ->
                            val item = (row as? SearchResult.Browse)?.item ?: return@mapNotNull null
                            if (!item.browseId.startsWith(SPOTIFY_ALBUM_PREFIX)) return@mapNotNull null
                            SpotifyPlaylist(
                                id = item.browseId.removePrefix(SPOTIFY_ALBUM_PREFIX),
                                name = item.title,
                                owner = item.subtitle.ifBlank { null },
                                imageUrl = item.thumbnailUrl,
                            )
                        }.distinctBy { it.id }
                        Triple(songs, playlists, albums)
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        val songs = apiResult?.first.orEmpty()
        val playlists = (daylistMatch + libraryMatches + apiResult?.second.orEmpty()).distinctBy { it.id }
        val albums = apiResult?.third.orEmpty().distinctBy { it.id }
        if (spotifySessionStamp() != expectedSession) {
            return Triple(emptyList(), emptyList(), emptyList())
        }
        cacheSpotifySongs(owner, expectedSession, songs)
        return Triple(songs, playlists, albums)
    }

    private fun isSearchResponseValidForCurrentAccount(response: CachedSearchResponse): Boolean {
        if (response.listenerStamp != null && response.listenerStamp != listenerStamp()) {
            return false
        }
        val liveSpotify = spotifySessionStamp()
        if (response.spotifySessionStamp != null && response.spotifySessionStamp != liveSpotify) {
            return false
        }
        return when (response.provider) {
            SearchProvider.SPOTIFY ->
                response.accountKey != null && response.accountKey == liveSpotify.token
            SearchProvider.YOUTUBE ->
                response.accountKey == com.music.bitchord.data.innertube.Innertube.cookie &&
                    response.spotifyAccountKey == liveSpotify.token
        }
    }

    private suspend fun computeSearchResponse(
        query: String,
        owner: ListenerStamp = listenerStamp(),
    ): CachedSearchResponse? {
        val spSessionAtStart = spotifySessionStamp()
        val (spSongs, spPlaylists, spAlbums) = searchSpotify(query, expectedSession = spSessionAtStart, owner = owner)
        if (spotifySessionStamp() != spSessionAtStart) return null
        val spTotal = spSongs.size + spPlaylists.size + spAlbums.size
        return if (spTotal > 0) {
            CachedSearchResponse(
                provider = SearchProvider.SPOTIFY,
                accountKey = spSessionAtStart.token,
                spotifyAccountKey = spSessionAtStart.token,
                spotifySessionStamp = spSessionAtStart,
                listenerStamp = owner,
                spotify = SpotifySearchSnapshot(
                    songs = spSongs,
                    playlists = spPlaylists,
                    albums = spAlbums,
                ),
            )
        } else {
            val ytCookieAtStart = com.music.bitchord.data.innertube.Innertube.cookie
            val (songs, browses) = searchAll(query, owner)
            if (spotifySessionStamp() != spSessionAtStart) return null
            CachedSearchResponse(
                provider = SearchProvider.YOUTUBE,
                accountKey = ytCookieAtStart,
                spotifyAccountKey = spSessionAtStart.token,
                spotifySessionStamp = spSessionAtStart,
                listenerStamp = owner,
                ytSongs = songs,
                ytBrowses = browses,
            )
        }
    }

    private fun storeSearchResponse(
        query: String,
        response: CachedSearchResponse,
        owner: ListenerStamp = listenerStamp(),
    ): Boolean {
        if (owner != listenerStamp() || !isSearchResponseValidForCurrentAccount(response)) {
            autoSearchCache.entries.removeIf { !isSearchResponseValidForCurrentAccount(it.value) }
            return false
        }
        while (autoSearchCache.size >= MAX_AUTO_SEARCH_CACHE_ENTRIES) {
            val key = autoSearchCache.keys.firstOrNull() ?: break
            autoSearchCache.remove(key)
        }
        autoSearchCache[query] = response
        response.spotify?.songs?.let { spSongs ->
            val spSession = response.spotifySessionStamp
            if (spSession != null) {
                cacheSpotifySongs(owner, spSession, spSongs)
            } else {
                cacheSongs(owner, spSongs)
            }
        }
        if (response.ytSongs.isNotEmpty() || response.ytBrowses.isNotEmpty()) {
            storeSearchResults(owner, query, response.ytSongs, response.ytBrowses)
        } else {
            cacheSongs(owner, response.ytSongs)
        }
        return true
    }

    private fun buildSearchDisplayItems(
        query: String,
        response: CachedSearchResponse,
        owner: ListenerStamp = listenerStamp(),
    ): List<MediaItem> {
        val trimmed = query.trim()
        val wantsPlaylistFirst = trimmed.contains("playlist", ignoreCase = true) ||
            trimmed.contains("mix", ignoreCase = true) ||
            trimmed.contains("daylist", ignoreCase = true)
        return if (response.provider == SearchProvider.SPOTIFY && response.spotify != null) {
            val snap = response.spotify
            val spSession = response.spotifySessionStamp
            val playlistsTitle = getString(R.string.playlists)
            val albumsTitle = getString(R.string.albums)
            val songsTitle = getString(R.string.songs)
            val playlistItems = snap.playlists
                .take(10)
                .map { spotifyPlaylistToGridItem(it).asPlayableSearchItem(playlistsTitle) }
            val albumItems = snap.albums
                .take(6)
                .map { spotifyAlbumToGridItem(it).asPlayableSearchItem(albumsTitle) }
            val trackLimit = if (playlistItems.isNotEmpty() || albumItems.isNotEmpty()) 5 else 10
            val eligibleSongs = snap.songs.filterNot(AppSettings::isSongBlocked)
            if (spSession != null) {
                cacheSpotifySongs(owner, spSession, eligibleSongs)
            } else {
                cacheSongs(owner, eligibleSongs)
            }
            eligibleSongs.forEach { clearAutoParent(it.videoId) }
            val trackItems = eligibleSongs
                .take(trackLimit)
                .map { it.toMediaItem().withAutoSpotifySession(spSession).withGroupTitle(songsTitle) }
            if (wantsPlaylistFirst) {
                playlistItems + trackItems + albumItems
            } else {
                trackItems + playlistItems + albumItems
            }
        } else {
            val songs = response.ytSongs.filterNot(AppSettings::isSongBlocked)
            val browses = response.ytBrowses
            cacheSongs(owner, songs)
            songs.forEach { clearAutoParent(it.videoId) }
            val browsesTitle = getString(R.string.auto_playlists_and_albums)
            val songsTitle = getString(R.string.songs)
            val browseItems = browses
                .take(10)
                .map { browseItemToGridItem(it).asPlayableSearchItem(browsesTitle) }
            val songLimit = if (browseItems.isNotEmpty()) 4 else 15
            val songItems = songs.take(songLimit).map { it.toMediaItem().withGroupTitle(songsTitle) }
            if (wantsPlaylistFirst) browseItems + songItems else songItems + browseItems
        }
    }

    /** Every Auto search result for [query], sent bound to [session]: a switch before it goes out sends nothing. */
    private suspend fun searchAll(query: String, session: ListenerStamp): Pair<List<Song>, List<BrowseItem>> {
        val safeQuery = query.trim().take(MAX_AUTO_SEARCH_QUERY_CHARS)
        if (safeQuery.isEmpty()) return emptyList<Song>() to emptyList()
        val results = try {
            withTimeoutOrNull(3_500L) {
                com.music.bitchord.data.innertube.Innertube.asListener(innertubeStamp(session)) {
                    YtMusicRepository.search(safeQuery, SearchFilter.ALL).getOrNull()
                }
            } ?: emptyList()
        } catch (_: Exception) {
            emptyList()
        }
        val songs = results.mapNotNull {
            when (it) {
                is SearchResult.Track -> it.song
                is SearchResult.TopTrack -> it.song
                else -> null
            }
        }.filterNot(AppSettings::isSongBlocked).distinctBy { it.videoId }
        val browses = results.mapNotNull { (it as? SearchResult.Browse)?.item }
            .distinctBy { it.browseId }
        return songs to browses
    }

    /** Keeps [query]'s results for [session], unless another session is current by now. */
    private fun storeSearchResults(session: ListenerStamp, query: String, songs: List<Song>, browses: List<BrowseItem>) {
        searchCache.put(session, query, songs to browses)
        cacheSongs(session, songs)
    }

    private fun browseItemToGridItem(item: BrowseItem): MediaItem = createGridPlaylistItem(
        mediaId = when {
            item.browseId.startsWith(SPOTIFY_PAGE_PREFIX) -> "spotify_playlist:${item.browseId.removePrefix(SPOTIFY_PAGE_PREFIX)}"
            item.browseId.startsWith(SPOTIFY_ALBUM_PREFIX) -> "spotify_album:${item.browseId.removePrefix(SPOTIFY_ALBUM_PREFIX)}"
            item.browseId.startsWith(SPOTIFY_ARTIST_PREFIX) -> "spotify_artist:${item.browseId.removePrefix(SPOTIFY_ARTIST_PREFIX)}"
            else -> "browse:${item.browseId}"
        },
        title = item.title,
        subtitle = item.subtitle,
        artworkUrl = item.thumbnailUrl,
        folderType = when {
            item.type == BrowseType.ALBUM || item.browseId.startsWith("MPREb_") || item.browseId.startsWith(SPOTIFY_ALBUM_PREFIX) -> MediaMetadata.FOLDER_TYPE_ALBUMS
            item.type == BrowseType.ARTIST || item.browseId.startsWith(SPOTIFY_ARTIST_PREFIX) -> MediaMetadata.FOLDER_TYPE_ARTISTS
            else -> MediaMetadata.FOLDER_TYPE_PLAYLISTS
        },
    )

    /**
- A folder in the browse tree.
     *
- [folderType] is kept exactly as asked for. It used to be rewritten to
- [MediaMetadata.FOLDER_TYPE_ALBUMS] whenever a grid folder was asked
- for — which, since the Playlists folder is the only grid folder in the
- tree, meant that one folder and nothing else.
     *
- The rewrite was wrong in both directions. A folder type says what its
- *children* are: albums, artists and playlists are all folders whose
- children are playable songs, while
- [MediaMetadata.FOLDER_TYPE_MIXED] is the only one that admits children
- that are themselves folders. The Playlists folder's children are
- folders — one per playlist — so it is a mixed folder, and a head unit
- that reads the type strictly would have been asked to render a folder
- of songs and shown nothing at all, because none of the children were
- songs. That is the Playlists folder coming up empty on the car.
     *
- How the folder is *drawn* — a grid of tiles or a list of rows — is the
- content style hint's business, and it is set from [isGrid] below.
     */
    private fun createFolderItem(
        mediaId: String,
        title: String,
        subtitle: String? = null,
        folderType: Int = MediaMetadata.FOLDER_TYPE_MIXED,
        isGrid: Boolean = false,
    ): MediaItem {
        val style = if (isGrid) CONTENT_STYLE_GRID_ITEM_HINT_VALUE else CONTENT_STYLE_LIST_ITEM_HINT_VALUE
        val extras = buildContentStyleBundle(style, CONTENT_STYLE_LIST_ITEM_HINT_VALUE)
        return MediaItem.Builder()
            .setMediaId(mediaId)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(title)
                    .setSubtitle(subtitle)
                    .setIsBrowsable(true)
                    .setIsPlayable(false)
                    .setFolderType(folderType)
                    .setExtras(extras)
                    .build(),
            )
            .build()
    }

    private fun MediaItem.withGridStyle(): MediaItem {
        val currentExtras = mediaMetadata.extras ?: Bundle()
        val newExtras = Bundle(currentExtras).apply {
            putInt(EXTRA_CONTENT_STYLE_BROWSABLE_HINT, CONTENT_STYLE_GRID_ITEM_HINT_VALUE)
            putInt(EXTRA_CONTENT_STYLE_PLAYABLE_HINT, CONTENT_STYLE_GRID_ITEM_HINT_VALUE)
            putInt(EXTRA_CONTENT_STYLE_BROWSABLE_HINT_AX, CONTENT_STYLE_GRID_ITEM_HINT_VALUE)
            putInt(EXTRA_CONTENT_STYLE_PLAYABLE_HINT_AX, CONTENT_STYLE_GRID_ITEM_HINT_VALUE)
            putInt(EXTRA_CONTENT_STYLE_BROWSABLE_HINT_LEGACY, CONTENT_STYLE_GRID_ITEM_HINT_VALUE)
            putInt(EXTRA_CONTENT_STYLE_PLAYABLE_HINT_LEGACY, CONTENT_STYLE_GRID_ITEM_HINT_VALUE)
            putInt("android.media.extras.CONTENT_STYLE_BROWSABLE_HINT", CONTENT_STYLE_GRID_ITEM_HINT_VALUE)
            putInt("android.media.extras.CONTENT_STYLE_PLAYABLE_HINT", CONTENT_STYLE_GRID_ITEM_HINT_VALUE)
            putInt("android.media.browse.CONTENT_STYLE_BROWSABLE_HINT", CONTENT_STYLE_GRID_ITEM_HINT_VALUE)
            putInt("android.media.browse.CONTENT_STYLE_PLAYABLE_HINT", CONTENT_STYLE_GRID_ITEM_HINT_VALUE)
            putBoolean(EXTRA_CONTENT_STYLE_SUPPORTED, true)
            putBoolean(EXTRA_CONTENT_STYLE_SUPPORTED_AX, true)
        }
        return buildUpon()
            .setMediaMetadata(
                mediaMetadata.buildUpon()
                    .setIsBrowsable(true)
                    .setIsPlayable(true)
                    .setFolderType(MediaMetadata.FOLDER_TYPE_ALBUMS)
                    .setExtras(newExtras)
                    .build(),
            )
            .build()
    }

    /** A home-shelf card as a playable or browsable item; a song's row is cached for [session], the one the shelf was read for. */
    private fun ShelfItem.toMediaItemOrNull(session: ListenerStamp): MediaItem? {
        val vid = videoId
        if (vid != null) {
            val song = Song(
                videoId = vid,
                title = title,
                artist = InnertubeParser.artistFromSubtitle(subtitle),
                thumbnailUrl = thumbnailUrl,
            )
            if (AppSettings.isSongBlocked(song)) return null
            cacheSongs(session, listOf(song))
            return song.toMediaItem()
        }
        val bid = browseId
        if (bid != null) {
            return MediaItem.Builder()
                .setMediaId("browse:$bid")
                .setMediaMetadata(
                    MediaMetadata.Builder()
                        .setTitle(title)
                        .setSubtitle(subtitle)
                        .setArtworkUri(thumbnailUrl.artworkAt(NOTIFICATION_ART_PX)?.let { youTubeThumbnailFallback(it) ?: it }?.let { Uri.parse(it) })
                        .setIsBrowsable(true)
                        .setIsPlayable(false)
                        .setFolderType(MediaMetadata.FOLDER_TYPE_ALBUMS)
                        .build(),
                )
                .build()
        }
        return null
    }

    private fun ShelfItem.toSongOrNull(): Song? {
        val id = videoId ?: return null
        return Song(
            videoId = id,
            title = title,
            artist = InnertubeParser.artistFromSubtitle(subtitle),
            thumbnailUrl = thumbnailUrl,
        )
    }

    private fun createLoginPromptItem(): MediaItem =
        MediaItem.Builder()
            .setMediaId("msg:login_required")
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(getString(R.string.auto_login_title))
                    .setSubtitle(getString(R.string.auto_login_subtitle))
                    .setIsBrowsable(false)
                    .setIsPlayable(false)
                    .build(),
            )
            .build()

    private fun createInfoItem(mediaId: String, title: String, subtitle: String? = null): MediaItem =
        MediaItem.Builder()
            .setMediaId(mediaId)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(title)
                    .setSubtitle(subtitle)
                    .setIsBrowsable(false)
                    .setIsPlayable(false)
                    .setExtras(buildContentStyleBundle(CONTENT_STYLE_LIST_ITEM_HINT_VALUE, CONTENT_STYLE_LIST_ITEM_HINT_VALUE))
                    .build(),
            )
            .build()

    private companion object {
        /** How often the sleep timer's fade-out steps the volume: ten a second is smooth to the ear. */
        const val FADE_STEP_MS = 100L
        const val MEDIA_ROOT_ID = "root"
        const val MEDIA_SPOTIFY_ID = "spotify"
        const val MEDIA_FLOW_PLAY_ID = "auto:flow"
        const val AUTO_SPOTIFY_ROW_PREFIX = "auto-spotify-row:"
        const val MEDIA_RECENTS_ID = "recents"
        const val MEDIA_QUICK_PICKS_ID = "quick_picks"
        const val MEDIA_PLAYLISTS_ID = "playlists"
        const val MEDIA_MORE_ID = "more"
        const val MEDIA_LIKED_ID = "liked"
        /** See [scheduleForeignCachePurge]: comfortably past the longest crossfade. */
        const val FOREIGN_CACHE_PURGE_DELAY_MS = 30_000L
        /** How many upcoming tracks [scheduleForeignCachePurge] leaves alone for read-ahead and Automix. */
        const val FOREIGN_CACHE_KEEP_AHEAD = 3
        const val MEDIA_DOWNLOADS_ID = "downloads"
        const val MEDIA_LOCAL_MUSIC_ID = "local_music"
        /** The one key of [playlistCardsCache]. */
        const val PLAYLIST_CARDS_KEY = "cards"
        /** Auto folders that list nothing read for an account: handed over whoever is signed in. */
        val ACCOUNT_FREE_FOLDERS = setOf(MEDIA_ROOT_ID, MEDIA_MORE_ID, MEDIA_DOWNLOADS_ID, MEDIA_LOCAL_MUSIC_ID)
        const val MAX_AUTO_PAGE_SIZE = 50
        /**
         * The most a client can ask for in one page. Far above what any
         * Android Auto client sends, and a ceiling rather than a page size:
         * the offset is counted in the same unit, so a clamped page and a
         * clamped offset still agree with each other.
         */
        const val MAX_AUTO_PAGE_LIMIT = 10_000
        /**
         * How long the Playlists folder may spend fetching.
         *
         * A car is often on a phone's hotspot, and the library feed is two
         * requests on a cold connection. Three seconds was the old budget:
         * past it the folder answered "nothing here" for a playlist list that
         * was merely slow, and the answer was cached as the truth.
         */
        const val PLAYLISTS_FETCH_TIMEOUT_MS = 8_000L

        /** The longest the loop mix waits on a track's synced lyrics before the vocal mask decides alone. */
        const val LOOP_MIX_LYRICS_TIMEOUT_MS = 10_000L
        const val MAX_AUTO_SEARCH_QUERY_CHARS = 200
        const val MAX_AUTO_SEARCH_CACHE_ENTRIES = 20
        const val MAX_AUTO_PARENT_CACHE_ENTRIES = 10_000
        private const val EXTRA_AUTO_QUEUE_TOKEN = "bitchord.auto.queue_token"
        private const val EXTRA_AUTO_SPOTIFY_TOKEN = "bitchord.auto.spotify_token"

        /**
         * How many later pages an Auto-started folder reads into the queue —
         * the ~1000-track shelf a playlist page carries, and an endless mix
         * cut off there rather than read for as long as the drive lasts.
         */
        const val AUTO_CONTINUATION_MAX_PAGES = 10

        /** How many pages past a first page of only blocked songs an Auto folder reads for a playable row. */
        const val AUTO_BLOCKED_LEAD_PAGES = 3
        const val AUTO_CONTINUATION_TIMEOUT_MS = 5_000L

        /** How long a continuation waits for Media3 to install the folder it extends. */
        const val AUTO_QUEUE_INSTALL_TIMEOUT_MS = 10_000L

        val ROOT_CHILDREN: List<String> = listOf(
            MEDIA_QUICK_PICKS_ID,
            MEDIA_RECENTS_ID,
            MEDIA_PLAYLISTS_ID,
            MEDIA_LIKED_ID,
            MEDIA_MORE_ID,
        )

        // Android Auto Content Style Hints
        const val EXTRA_CONTENT_STYLE_SUPPORTED = "android.media.browse.extra.CONTENT_STYLE_SUPPORTED"
        const val EXTRA_CONTENT_STYLE_SUPPORTED_AX = "androidx.media.contentstyle.CONTENT_STYLE_SUPPORTED"
        const val EXTRA_CONTENT_STYLE_BROWSABLE_HINT = "android.media.browse.extra.CONTENT_STYLE_BROWSABLE_HINT"
        const val EXTRA_CONTENT_STYLE_PLAYABLE_HINT = "android.media.browse.extra.CONTENT_STYLE_PLAYABLE_HINT"
        const val EXTRA_CONTENT_STYLE_BROWSABLE_HINT_AX = "androidx.media.contentstyle.CONTENT_STYLE_BROWSABLE_HINT"
        const val EXTRA_CONTENT_STYLE_PLAYABLE_HINT_AX = "androidx.media.contentstyle.CONTENT_STYLE_PLAYABLE_HINT"
        const val EXTRA_CONTENT_STYLE_BROWSABLE_HINT_LEGACY = "androidx.media.utils.CONTENT_STYLE_BROWSABLE_HINT"
        const val EXTRA_CONTENT_STYLE_PLAYABLE_HINT_LEGACY = "androidx.media.utils.CONTENT_STYLE_PLAYABLE_HINT"
        const val CONTENT_STYLE_LIST_ITEM_HINT_VALUE = 1
        const val CONTENT_STYLE_GRID_ITEM_HINT_VALUE = 4
        /**
         * Shared by both players. Identical on purpose: they take turns being
         * the session, and a difference here would be an audible change of
         * routing at the handoff.
         */
        val AUDIO_ATTRIBUTES: AudioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()

        /** Length of a FLAC STREAMINFO block, which the format fixes at 34 bytes. */
        const val STREAM_INFO_BYTES = 34

        const val CHANNEL_ID = "bitchord_playback"
        const val SESSION_ID = "BitChordPlayback"

        /** How often played-seconds are sampled off the player. */
        const val PROGRESS_SAMPLE_MS = 5_000L

        /** Bounds on a track's normalization gain, in millibels: the range the platform LoudnessEnhancer this replaced accepted. */
        const val MIN_LOUDNESS_GAIN_MB = -1500
        const val MAX_LOUDNESS_GAIN_MB = 300

        /** How long [scheduleLoudnessRetry] waits for a still-resolving figure. */
        const val LOUDNESS_RETRY_MS = 6_000L

        /**
         * How long a Discord teardown may spend clearing the presence before the
         * socket is closed out from under it.
         *
         * Closing the gateway ends the session, which clears the card on
         * Discord's side anyway — the explicit clear only makes it immediate. So
         * this is a bound on politeness, not on correctness, and it is short
         * because whatever is tearing down is waiting on it.
         */
        const val DISCORD_TEARDOWN_TIMEOUT_MS = 3_000L

        /** Upper bound per range; [PlayerClient.rangeBytesFor] narrows it per client. */
        const val STREAM_CHUNK_BYTES = 1L * 1024 * 1024

        /** Shortest gap "skip silence" is allowed to touch. */
        const val MIN_SILENCE_US = 1_000_000L

        /** Past any song, so the byte ceiling is what stops loading. */
        const val FAR_BUFFER_MS = 15 * 60 * 1000

        /** ~6 minutes at 160kbps: a whole track, for all but the longest. */
        const val FAR_BUFFER_BYTES = 8 * 1024 * 1024

        /**
         * A short nudge backwards, and no more: this shares the byte ceiling
         * above with the read-ahead it would otherwise starve.
         */
        const val BACK_BUFFER_MS = 30 * 1000

        /** Enough to cover the decoder's own latency, not seconds of dead air. */
        const val START_PLAYBACK_MS = 500

        /** More room after a stall than at the start — see the load control. */
        const val RESUME_PLAYBACK_MS = 2_000

        /**
         * How long a YouTube-queued track waits for the sources ranked above
         * YouTube before its own walk starts — see [resolveWithModulePriority].
         *
         * Enough for the sources that answer in a round trip (JioSaavn
         * measures ~0.4s) and for a warm module; short enough that a cold
         * module's 7-13s search still starts the track on YouTube and upgrades
         * under it. The wait ends early whenever the lookup does.
         */
        const val MODULE_HEAD_START_MS = 1_500L

        /**
         * How much of a track has to be left for a mid-track quality swap to
         * be worth the break in the audio it costs.
         */
        const val UPGRADE_MIN_REMAINING_MS = 20_000L

        /** Minimum interval between accepted listener-requested quality retries. */
        const val MANUAL_UPGRADE_COOLDOWN_MS = 30_000L

        /** How often to recheck [CrossfadeController.isTransitioning] while an upgrade waits on one. */
        const val UPGRADE_CROSSFADE_POLL_MS = 250L

        /**
         * Longest an upgrade waits on a crossfade before giving up and
         * checking once more, authoritatively, right at the swap point. Well
         * past the longest transition either mode plans — 12s for a manual
         * crossfade, or a Automix's own beat-bounded overlap, plus its arm
         * lead — so this is a guard against something stuck, not a limit
         * expected to bind in the ordinary case.
         */
        const val UPGRADE_CROSSFADE_WAIT_TIMEOUT_MS = 20_000L

        /**
         * How long a transition has to have been over before an upgrade may cut
         * into the track it handed to.
         *
         * Not a second guard on the same thing as
         * [UPGRADE_CROSSFADE_WAIT_TIMEOUT_MS]'s loop, which only keeps the swap
         * out of a blend *in flight*. This is about the moment just after one:
         * the mix resolves, and the music stops a quarter of a second later for
         * a rebuild the listener has no reason to connect to bitrate. Long
         * enough for the new track to have established itself as the thing
         * playing, short enough that an upgrade is not being meaningfully
         * delayed — and it applies only where a transition actually ran, so the
         * ordinary swap, minutes from any blend, is as immediate as it was.
         */
        const val UPGRADE_AFTER_CROSSFADE_MS = 5_000L

        /**
         * Overlap for an upgrade the listener opted into fading. Both sides are
         * preloaded, so this is not buying buffer time — it is only long enough
         * for two recordings of the same song to be heard as one changing
         * quality rather than as a splice.
         *
         * Kept near a second rather than the two it first shipped with: the
         * blend is only clean while the two clocks agree, and a short overlap
         * exposes an imperfect measurement far less than a long one does.
         */
        const val UPGRADE_CROSSFADE_MS = 1_000L

        /**
         * How long the standby gets to open the proved stream before the fade
         * is abandoned.
         *
         * Generous on purpose: this runs while the original keeps playing, so
         * the only cost of waiting is that the better stream arrives later.
         * The old four seconds was measured against a warm cache and loses the
         * upgrade outright on a cold, large file — which is exactly the case an
         * upgrade exists for.
         */
        const val UPGRADE_FADE_PREPARE_MS = 12_000L

        /** How long the standby gets to actually start producing audio after `play()`. */
        const val UPGRADE_FADE_START_MS = 2_000L

        /**
         * How long the measurement started beside the prepare may take.
         *
         * It decodes two regions concurrently while the standby opens, and the
         * outgoing copy plays throughout, so a slow answer delays the blend but
         * never costs audio — while no answer leaves the blend at the same
         * timestamp on both sides.
         */
        const val UPGRADE_FADE_ALIGNMENT_TIMEOUT_MS = 25_000L

        /**
         * How long the measurement waits for the standby's own fetch to cover
         * the position it is about to decode.
         *
         * Not a second prepare: the standby is seeking exactly there, so the
         * bytes arrive with or without this. The wait exists because the
         * measurement starts beside the prepare, and a decode that beats the
         * loader reads a hole and returns nothing.
         */
        const val UPGRADE_ALIGNMENT_CACHE_WAIT_MS = 12_000L

        /** Below this much music left, a blend has nothing to hand over to. */
        const val UPGRADE_FADE_MIN_REMAINING_MS = 3_000L

        /**
         * How far past the live position the standby's buffer must reach before
         * it is seeked there. The item was prepared at the position the
         * listener held when the fade was armed, and the original keeps playing
         * while it buffers; without this margin the near-seek crosses the end
         * of the buffer and re-buffers exactly when the blend begins.
         */
        const val UPGRADE_FADE_BUFFER_AHEAD_MS = 3_000L

        /**
         * How long the buffer gets to reach that mark before the fade gives up
         * and the original keeps the track.
         *
         * The position it has to reach is the live one *plus the measured
         * shift*, which can jump it seconds beyond what the prepare fetched;
         * the old three seconds was timed for a same-timestamp upgrade only.
         */
        const val UPGRADE_FADE_ALIGN_MS = 8_000L

        /** How long each near-seek to the live position gets to resume before the fade gives up. */
        const val UPGRADE_FADE_RESYNC_MS = 3_000L

        /**
         * How long the standby may stall mid-fade before the untouched original
         * takes the track back. The blend freezes while it waits, so a stall
         * ducks the song rather than fading it into silence.
         */
        const val UPGRADE_FADE_STALL_MS = 1_500L

        /**
         * Drift between the two players that is quiet enough to leave alone.
         * More than this and the standby is re-seeked to the live position;
         * less would seek on every frame of ordinary jitter.
         *
         * Measured in content terms (see [UpgradeFadeAlignment.driftMs]) and
         * kept well below the 120ms this first used: 120ms is a syllable, and a
         * syllable of the same word twice is the doubling the fade is meant to
         * remove.
         */
        const val UPGRADE_FADE_MAX_DRIFT_MS = 50L

        /**
         * How long the fade may sit frozen on a paused session before it gives
         * up and lets the paused direct swap have the track instead. Nothing
         * is audible while paused, so the replace is free there.
         */
        const val UPGRADE_FADE_PAUSE_MS = 15_000L

        /**
         * How long a replacement gets to report a length before it is
         * disbelieved.
         *
         * This is silence, not patience: the swap has already cut the audio,
         * and the track sits in `STATE_BUFFERING` for the whole of it before
         * the old stream comes back. It was cut from eight seconds to two and
         * a half on the strength of "a replacement that works reports its
         * length in well under a tenth of this" — which was true of what the
         * swap landed on at the time, and is not true of a FLAC. Measured
         * here, an upgrade to a 16-bit lossless stream was still buffering its
         * first chunk when the window closed:
         *
         * ```
         *   upgrade reverted: replacement reports -9223372036854775807ms
         *     against 259141ms (state=2, buffered=5002ms)
         * ```
         *
         * — a working FLAC thrown away for being slower to open than a lossy
         * MP4, which is the one thing this feature exists to fetch. The
         * failure the short window was protecting against is caught by state
         * now rather than by the clock (see [watchUpgrade]), so the ceiling
         * only bounds the genuinely stuck case, and can afford to be long
         * enough for a large file over a phone connection.
         */
        const val UPGRADE_PROVE_MS = 10_000L
        const val UPGRADE_PROVE_STEP_MS = 200L

        /**
         * How long an upgrade gets to prove itself before the swap is dropped.
         *
         * Nothing like [UPGRADE_PROVE_MS], and for one reason: that window is
         * silence and this one is music. The audition runs on a player nobody
         * is listening to while the old stream plays through the whole of it,
         * so the only thing a longer ceiling costs is a decoder held open a
         * few seconds more. Generous enough for a cold hi-res FLAC over a
         * phone connection, since a stream slow to open is exactly the one
         * this feature exists to fetch and exactly the one the old
         * cut-then-wait order threw away.
         */
        const val UPGRADE_AUDITION_MS = 25_000L

        /**
         * How far past the listener an upgrade has to be buffered before it is
         * allowed to take over.
         *
         * This is the number that makes the swap inaudible. Everything inside
         * this window is on disk by the time the real player asks for it, so
         * the seam is a decoder init rather than a round trip to a CDN. It has
         * to cover the drift as well: the track keeps playing while the
         * audition buffers, so the swap lands some seconds past where the
         * audition started, and a window shorter than the audition takes would
         * put the swap point back on the network. Twelve seconds is comfortably
         * more than either.
         */
        const val UPGRADE_PREBUFFER_MS = 12_000L

        /**
         * How much of the upgraded file's opening is fetched before the
         * audition starts — see [AudioCache.warmRange] for why the audition
         * cannot be relied on to leave it behind.
         *
         * A megabyte because a FLAC header is not a header: STREAMINFO is 34
         * bytes, but the seek table, the tags and an embedded cover in front of
         * the first audio frame routinely run to hundreds of kilobytes, and a
         * range that stops short of the first frame buys nothing at all.
         */
        const val UPGRADE_HEADER_BYTES = 1L * 1024 * 1024

        /** Loaded media bytes an audition needs before its buffered position is believed. */
        const val MIN_PROVEN_LOAD_BYTES = UPGRADE_HEADER_BYTES

        /**
         * How much audio past the audition's own starting point has to be
         * buffered before the replacement counts as playable at all.
         *
         * Two seconds: enough to say the stream decodes and carries audio,
         * and small enough that a manifest's first segment — which can be
         * several seconds long on its own — is not held up waiting for a
         * second one.
         */
        const val MIN_PROVEN_BUFFER_MS = 2_000L

        /**
         * How far past the listener the replacement has to reach before the
         * swap is allowed to land.
         *
         * The window the swap aims for is [UPGRADE_PREBUFFER_MS], but a
         * connection that cannot fill it is a connection on which the swap
         * would have stalled anyway. What it must never do is land *behind*
         * the buffered region: the cut then falls on bytes nobody has, and
         * the track restarts on the network. Two seconds of cover is the
         * margin that keeps the landing inside what was warmed.
         */
        const val MIN_SWAP_COVER_MS = 2_000L

        /**
         * The bytes a slow replacement is allowed to be accepted on once the
         * window has had long enough to be measured.
         *
         * A quarter of a megabyte is a few seconds of anything: enough to
         * open on and to cross the cut on. It is the floor for the late
         * proof, which exists for the streams the megabyte rule describes
         * badly — a Dolby Atmos rendition at half a megabit a second reaches
         * the listener long before it reaches a megabyte.
         */
        const val MIN_FALLBACK_PROVEN_BYTES = 256L * 1024L

        /**
         * How long the audition waits for the full window before the late
         * proof is allowed to fire.
         *
         * Half the [UPGRADE_AUDITION_MS] ceiling: long enough that a slow
         * but healthy stream gets its window, short enough that the ceiling
         * is not the thing that decides. What fires at the ceiling without
         * this is "never proved itself", which is how a working Dolby Atmos
         * upgrade ended up in the bin.
         */
        const val UPGRADE_FALLBACK_MS = 12_000L

        /** How often the audition says what it is waiting for. */
        const val UPGRADE_BEAT_MS = 1_000L

        /**
         * Opening fetched after an upgrade so the track stays analysable. Four
         * megabytes is a little over twelve seconds of lossless — the shortest
         * window Automix's head pass accepts — and many times that for a
         * compressed rendition, which simply finishes sooner.
         */
        const val ANALYSIS_HEAD_BYTES = 4L * 1024 * 1024

        /**
         * The audition's own buffer, in time and in bytes.
         *
         * Both well past [FAR_BUFFER_MS]'s byte ceiling, and deliberately: this
         * player has to end up [UPGRADE_PREBUFFER_MS] ahead of a position that
         * keeps moving while it works, so what it needs is the window plus
         * however long it took to fill — and at 4.6Mbit/s a hi-res FLAC eats
         * eight megabytes in under fifteen seconds. Transient, and freed with
         * the player a moment later.
         */
        const val AUDITION_BUFFER_MS = 40_000

        const val AUDITION_BUFFER_BYTES = 24 * 1024 * 1024

        /**
         * The pause between releasing the audition player and swapping onto
         * what it cached. Same reason as [RECOVERY_DELAY_MS] — Media3 lets go
         * of a cache entry as the source is released, not as the call returns —
         * and free here, because the old stream is still playing.
         */
        const val AUDITION_RELEASE_MS = 250L

        /**
         * How long the second look waits for the playing track to report its
         * own length before giving up and going on the claimed one.
         *
         * Costs nothing when it isn't needed — a prepared track answers on the
         * first poll — and it runs with the music still playing, so what it
         * spends is patience rather than silence.
         */
        const val DURATION_SETTLE_MS = 8_000L

        /** How many times one track is picked up off the floor — see [recoverFrom]. */
        const val MAX_RECOVERIES = 2

        /**
         * How many tracks in a row may be skipped for a plain playback error
         * before the queue is left alone — see [skipReason]. Sized to walk a
         * short run of broken tracks without walking an entire queue that is
         * only failing because there is no connection behind it.
         */
        const val MAX_CONSECUTIVE_SKIPS = 4

        /**
         * How far into an exception's causes a resolver verdict is looked for.
         * Media3 wraps twice on this path and the coroutine machinery may add
         * one; nothing nests deeper. See [permanentReason].
         */
        const val PERMANENT_CAUSE_DEPTH = 8

        /**
         * The pause before a retry. Media3 refuses to remove a cache entry a
         * reader still holds, and the reader is let go asynchronously as the
         * failed source is released, so the discard needs a moment to land
         * before the same track is asked for again.
         */
        const val RECOVERY_DELAY_MS = 350L

        /** Avoid hammering the radio endpoint while an empty AutoPlay queue heals. */
        const val AUTOPLAY_EMPTY_REFRESH_DELAY_MS = 2_000L

        /** One fresh request is the fallback; normal track/queue changes re-arm it. */
        const val MAX_AUTOPLAY_EMPTY_REFRESHES = 1

        /**
         * How long AutoPlay waits for the party to echo back the tracks it just
         * sent, before assuming they were refused.
         *
         * A queue control is applied and broadcast in the same handler, so the
         * echo is one round trip — generous here because the cost of being
         * wrong is only a retry, while being impatient on a slow connection
         * would throw away a top-up that did land.
         */
        const val PARTY_QUEUE_ECHO_TIMEOUT_MS = 5_000L
    }
}

/**
 * Every lyric setting the service's lyrics depend on, emitting once per real
 * change. The order and the syllable preference pick a different answer from
 * the same providers, so each of them is a reload as much as the switch is.
 */
internal fun lyricsSettingChanges(
    synced: Flow<Boolean>,
    sources: Flow<Set<LyricsSource>>,
    order: Flow<List<LyricsSource>>,
    prioritizeSyllableSync: Flow<Boolean>,
): Flow<List<Any>> = combine(synced, sources, order, prioritizeSyllableSync) { s, src, o, p ->
    listOf(s, src, o, p)
}.distinctUntilChanged()

/**
 * The account an Android Auto listing was read for and the
 * [com.music.bitchord.data.innertube.Innertube.listenerGeneration] it started
 * at. Two stamps are equal only when no switch landed in between, not even one
 * that switched back to the same account.
 */
internal data class ListenerStamp(val listener: String?, val generation: Long)

/**
 * Test-only seams in [PlaybackService]'s session answers. [beforeHandoff] runs
 * on the worker after an answer's read has returned and before it is handed
 * to Media3: the one interval a connected browser's binder round trip gives a
 * test no hold on, which a listener switch landing in must not turn into
 * stale rows. Null, and so a single volatile read, outside tests.
 */
@androidx.annotation.VisibleForTesting
internal object SessionAnswerTestHooks {
    @Volatile
    var beforeHandoff: (suspend () -> Unit)? = null
}
