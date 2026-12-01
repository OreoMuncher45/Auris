package com.music.bitchord.playback

import android.content.ComponentName
import android.net.Uri
import android.os.Bundle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.Stable
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.core.os.bundleOf
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.session.MediaController
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionToken
import com.music.bitchord.data.model.ArtistRef
import com.music.bitchord.data.model.NOTIFICATION_ART_PX
import com.music.bitchord.data.model.PlaybackSourceType
import com.music.bitchord.data.model.QueueTier
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.artworkAt
import com.music.bitchord.data.model.youTubeThumbnailFallback
import com.music.bitchord.data.model.durationMillis
import com.music.bitchord.data.sources.SourceRegistry
import com.music.bitchord.data.sources.TrackMatcher
import com.music.bitchord.download.Downloads
import com.music.bitchord.ui.rememberIsForeground
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

/** Snapshot of playback state, driven by the MediaController. */
data class PlayerState(
    val song: Song? = null,
    val isPlaying: Boolean = false,
    /**
     * The playhead. A field rather than a value: its identity never changes, so
     * carrying it here costs no invalidation — see [PlaybackPosition].
     */
    val position: PlaybackPosition = PlaybackPosition(),
    /**
     * Left here rather than moved alongside the position: it settles once per
     * track, and [mutableStateOf] compares structurally, so the poll writing it
     * back unchanged every tick invalidates nothing.
     *
     * Not always the player's own answer: an addon stream that arrives without
     * a parsable length leaves the timeline's duration unset, and
     * [claimedDurationMs] stands in — see [playbackDurationMs].
     */
    val durationMs: Long = 0L,
    val error: String? = null,
    /** True while ExoPlayer is buffering — including our own stream-URL resolution. */
    val isLoading: Boolean = false,
    val repeatMode: Int = Player.REPEAT_MODE_OFF,
    val queue: List<Song> = emptyList(),
    val queueIndex: Int = 0,
    /**
     * Whether the queue has somewhere to go either side of the current track.
     * Taken from the player rather than [queueIndex], so the wrap-around of
     * repeat-all is already accounted for.
     */
    val hasPrevious: Boolean = false,
    val hasNext: Boolean = false,
    /** True while the current item is the replacement installed by a quality upgrade. */
    val isQualityUpgraded: Boolean = false,
)

/**
 * What a queue row said this track runs for, in milliseconds, or 0 when it
 * didn't say.
 *
 * The player's own duration is the measured answer and is preferred wherever
 * it exists — this is the fallback for the case it doesn't. An addon answering
 * with a chunked transfer or a container whose length is only written at the
 * end leaves the timeline's window at [C.TIME_UNSET] for the whole track, and
 * both the scrubber and every crossfade path read that as "no duration" rather
 * than "not measured yet": taps scaled by zero do nothing and the transition
 * watcher returns before it plans anything. The catalogue's runtime is already
 * on the item — see `Song.matchQuery`, which carries it as `d=` for matching —
 * so it costs a query-parameter read to say what the track is.
 *
 * The extras are the second source, for a track whose URI could not carry one
 * (a local file, or an item built before this existed).
 */
fun MediaItem.claimedDurationMs(): Long {
    // [Uri.getQueryParameter] throws on an opaque URI, and a stem like "item/3"
    // is one; a missing or unparsable `d=` is simply an absent duration.
    val seconds = runCatching {
        localConfiguration?.uri?.getQueryParameter("d")?.toLongOrNull()
    }.getOrNull()
    if (seconds != null && seconds > 0L) return seconds * 1_000L
    return mediaMetadata.extras?.getString(EXTRA_DURATION).durationMillis()
}

/**
 * The duration everything downstream should scale by: what the player measured,
 * or what the queue row claimed when the player has nothing to say.
 *
 * [C.TIME_UNSET] is negative and must not be mistaken for a runtime, which is
 * why this tests `> 0` rather than "not zero".
 */
internal fun playbackDurationMs(playerDurationMs: Long, claimedDurationMs: Long): Long =
    if (playerDurationMs > 0L) playerDurationMs else claimedDurationMs.coerceAtLeast(0L)

/** Binds to [PlaybackService] for the lifetime of the composition. */
@Composable
fun rememberMediaController(): MediaController? {
    val context = LocalContext.current
    var controller by remember { mutableStateOf<MediaController?>(null) }

    DisposableEffect(context) {
        val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
        val future = MediaController.Builder(context, token).buildAsync()
        future.addListener(
            { controller = runCatching { future.get() }.getOrNull() },
            ContextCompat.getMainExecutor(context),
        )
        onDispose {
            MediaController.releaseFuture(future)
            controller = null
        }
    }
    return controller
}

/** Routes the player-screen AutoPlay button through the playback service. */
fun MediaController.toggleAutoplay() {
    sendCustomCommand(
        SessionCommand(ACTION_TOGGLE_AUTOPLAY, Bundle.EMPTY),
        Bundle.EMPTY,
    )
}

/**
 * Routes Shuffle through the playback service so changing its state and
 * reordering the service-owned queue happen as one operation.
 */
fun MediaController.toggleShuffle() {
    sendCustomCommand(
        SessionCommand(ACTION_TOGGLE_SHUFFLE, Bundle.EMPTY),
        Bundle.EMPTY,
    )
}

/** Clears the previous queue's service and restart state before starting radio. */
suspend fun MediaController.beginRadioQueue() {
    sendCustomCommand(
        SessionCommand(ACTION_BEGIN_RADIO_QUEUE, Bundle.EMPTY),
        Bundle.EMPTY,
    ).await()
}

/** The key the service's answer about a manual upgrade travels in. */
const val EXTRA_UPGRADE_OUTCOME = "com.music.bitchord.extra.UPGRADE_OUTCOME"

/**
 * What the service made of a manual quality upgrade.
 *
 * The command used to answer "yes" whatever it had done, including nothing
 * at all, so a listener who tapped "Upgrade quality" and heard no change had
 * no way of telling a refused request from a refused answer. The outcome is
 * the difference between those two.
 */
enum class UpgradeOutcome(val wire: String) {
    /** The search is running. */
    STARTED("started"),

    /** Offline mode is on, and an upgrade is a fetch. */
    OFFLINE("offline"),

    /** The last manual upgrade was too recent; the addons are still on it. */
    COOLDOWN("cooldown"),
    ;

    companion object {
        fun of(wire: String?): UpgradeOutcome =
            entries.firstOrNull { it.wire == wire } ?: STARTED
    }
}

/**
 * Asks the service to go looking for a better copy of the playing track, now,
 * because the listener asked for it.
 *
 * A session command rather than a `replaceMediaItem` from here: the item has to
 * be rebuilt, the track's cached rendition has to be dropped and the automatic
 * path's verdicts about it have to be cleared, and all three live on the
 * service's side of the session — see [PlaybackService]'s `upgradeQualityNow`.
 *
 * @return what the service made of the request, so the listener is told when
 *   it could not be carried out and why.
 */
suspend fun MediaController.upgradeQuality(): UpgradeOutcome {
    val result = sendCustomCommand(
        SessionCommand(ACTION_UPGRADE_QUALITY, Bundle.EMPTY),
        Bundle.EMPTY,
    ).await()
    return UpgradeOutcome.of(result.extras?.getString(EXTRA_UPGRADE_OUTCOME))
}

/**
 * Asks the service to revert the playing track to YouTube's original stream.
 */
fun MediaController.revertToOriginal() {
    sendCustomCommand(
        SessionCommand(ACTION_REVERT_TO_ORIGINAL, Bundle.EMPTY),
        Bundle.EMPTY,
    )
}

/**
 * Asks the service to smoothly transition the playing track to another version/rendition.
 */
fun MediaController.swapToVersion(targetSong: Song) {
    sendCustomCommand(
        SessionCommand(ACTION_SWAP_VERSION, Bundle.EMPTY),
        bundleOf(EXTRA_SWAP_MEDIA_ITEM to targetSong.toSongBundle()),
    )
}

/**
 * The credited artists, read back out of the two parallel lists they travel in.
 *
 * A `Song` is a data class and a `MediaItem`'s extras are a `Bundle`, which
 * holds scalars and collections of them — so the credits cross as their names
 * and their ids side by side rather than as the list itself. A blank id is a
 * name YouTube stated without a channel behind it, which is kept so the credit
 * still reads; it simply has no page to open.
 *
 * Shorter of the two lists wins, and they are written together, so a bundle
 * that has been through something which dropped one of them yields what is left
 * rather than a list of names with no ids or ids with no names.
 */
private fun Bundle.artistsFromBundle(): List<ArtistRef> {
    val names = getStringArrayList(ARTISTS_NAMES).orEmpty()
    val ids = getStringArrayList(ARTISTS_IDS).orEmpty()
    if (names.isEmpty() || ids.isEmpty()) return emptyList()
    return names.indices.map { index ->
        ArtistRef(name = names[index], browseId = ids.getOrNull(index)?.ifBlank { null })
    }
}

private const val ARTISTS_NAMES = "artistNames"
private const val ARTISTS_IDS = "artistIds"

fun Song.toSongBundle(): Bundle = bundleOf(
    "videoId" to videoId,
    "title" to title,
    "artist" to artist,
    "thumbnailUrl" to thumbnailUrl,
    "durationText" to durationText,
    "artistId" to artistId,
    "albumId" to albumId,
    "albumName" to albumName,
    "isVideo" to isVideo,
    "isVideoOrigin" to isVideoOrigin,
    "setVideoId" to setVideoId,
    "fromAutoplay" to fromAutoplay,
    "radioName" to radioName,
    "localUri" to localUri,
    "downloadFormat" to downloadFormat,
    "localPath" to localPath,
    "sourceQuality" to sourceQuality,
    "playbackSource" to playbackSource,
    "playbackSourceType" to playbackSourceType?.name,
    "playbackSourceId" to playbackSourceId,
    "isExplicit" to (isExplicit ?: false),
    // `bundleOf` has no overload for a list of strings, so the two halves of
    // the credits go in afterwards.
).apply {
    putStringArrayList(ARTISTS_NAMES, ArrayList(artists.map { it.name }))
    putStringArrayList(ARTISTS_IDS, ArrayList(artists.map { it.browseId.orEmpty() }))
}

fun songFromBundle(b: Bundle): Song = Song(
    videoId = b.getString("videoId").orEmpty(),
    title = b.getString("title").orEmpty(),
    artist = b.getString("artist").orEmpty(),
    thumbnailUrl = b.getString("thumbnailUrl"),
    durationText = b.getString("durationText"),
    artistId = b.getString("artistId"),
    artists = b.artistsFromBundle(),
    albumId = b.getString("albumId"),
    albumName = b.getString("albumName"),
    isVideo = b.getBoolean("isVideo"),
    isVideoOrigin = b.getBoolean("isVideoOrigin"),
    setVideoId = b.getString("setVideoId"),
    fromAutoplay = b.getBoolean("fromAutoplay"),
    radioName = b.getString("radioName"),
    localUri = b.getString("localUri"),
    downloadFormat = b.getString("downloadFormat"),
    localPath = b.getString("localPath"),
    sourceQuality = b.getString("sourceQuality"),
    playbackSource = b.getString("playbackSource"),
    playbackSourceType = b.getString("playbackSourceType")?.let { runCatching { com.music.bitchord.data.model.PlaybackSourceType.valueOf(it) }.getOrNull() },
    playbackSourceId = b.getString("playbackSourceId"),
    isExplicit = if (b.containsKey("isExplicit")) b.getBoolean("isExplicit") else null,
)

/** Flushes the current radio queue to disk before reporting that it started. */
suspend fun MediaController.commitRadioQueue() {
    sendCustomCommand(
        SessionCommand(ACTION_COMMIT_RADIO_QUEUE, Bundle.EMPTY),
        Bundle.EMPTY,
    ).await()
}


/**
 * Marks the span of a queue-row drag — see [PartySync.beginQueueDrag]. Each
 * neighbour the row crosses is still its own `moveMediaItem`, sent the moment
 * it happens so the local queue and the on-screen list stay in step; this only
 * tells a jam's party sync to hold its publish until the row is dropped,
 * instead of sending one for every neighbour crossed along the way.
 */
fun MediaController.setQueueDragActive(active: Boolean) {
    sendCustomCommand(
        SessionCommand(ACTION_QUEUE_DRAG, Bundle.EMPTY),
        bundleOf(EXTRA_QUEUE_DRAG_ACTIVE to active),
    )
}

/**
 * [PlayerState], read one property at a time.
 *
 * The controller's state is one [PlayerState] value, replaced whenever any
 * field of it changes. Read as that value — `player.isPlaying` in a
 * composable body — every read subscribes to all of it: a buffering flip or
 * a duration settling recomposed everything that had only asked for the
 * track. Each property here is its own derived state, compared
 * structurally, so a reader is invalidated only when the property it read
 * changes. The names are [PlayerState]'s, so `player.song` reads the same
 * at a call site either way.
 *
 * The [structuralEqualityPolicy] is spelled out rather than left to the
 * runtime's default for derived state (which is the same), because it is the
 * whole point: [PlayerReadsTest] pins the counts.
 *
 * Reads made outside composition (a click handler, an effect after a
 * suspension) see the current value, not the value at the last recomposition.
 */
@Stable
class PlayerReads internal constructor(
    private val source: State<PlayerState>,
    /** The playhead. Its identity never changes — see [PlaybackPosition]. */
    val position: PlaybackPosition,
) {
    private fun <T> derived(read: (PlayerState) -> T): State<T> =
        derivedStateOf(structuralEqualityPolicy()) { read(source.value) }

    /**
     * The whole snapshot, for a reader that really takes all of it (the
     * Classipod shell). Reading this subscribes to every field.
     */
    val snapshot: PlayerState get() = source.value

    val song: Song? by derived { it.song }
    val isPlaying: Boolean by derived { it.isPlaying }
    val durationMs: Long by derived { it.durationMs }
    val error: String? by derived { it.error }
    val isLoading: Boolean by derived { it.isLoading }
    val repeatMode: Int by derived { it.repeatMode }
    val queue: List<Song> by derived { it.queue }
    val queueIndex: Int by derived { it.queueIndex }
    val hasPrevious: Boolean by derived { it.hasPrevious }
    val hasNext: Boolean by derived { it.hasNext }
    val isQualityUpgraded: Boolean by derived { it.isQualityUpgraded }
}

/**
 * Mirrors the controller into Compose state, polling position while playing,
 * and hands it out as [PlayerReads].
 */
@Composable
fun rememberPlayerReads(controller: MediaController?): PlayerReads {
    val position = remember { PlaybackPosition() }
    val stateHolder = remember { mutableStateOf(PlayerState(position = position)) }
    var state by stateHolder
    val reads = remember { PlayerReads(stateHolder, position) }

    DisposableEffect(controller) {
        val player = controller ?: return@DisposableEffect onDispose {}

        // A MediaController reads each item across the session boundary. Keep
        // the converted queue until its timeline actually changes; playback,
        // buffering, repeat and metadata events do not require another O(n)
        // walk over a large playlist.
        var queueSnapshot = emptyList<Song>()

        // Set when the timeline change was the *contents* changing, which is the
        // only kind this has to convert again.
        //
        // `EVENT_TIMELINE_CHANGED` on its own is not that question. It also
        // fires for `TIMELINE_CHANGE_REASON_SOURCE_UPDATE`, which every track
        // raises as its source is prepared and reports its real duration — the
        // running order is identical, only the window it describes has filled
        // in. Rebuilding on those meant a thousand-track queue converted a
        // thousand songs out of the session for every track it loaded, on the
        // main thread, for as long as the queue kept playing.
        var queueChanged = false

        fun sync(
            error: String? = null,
            rebuildQueue: Boolean = false,
            refreshCurrentQueueItem: Boolean = false,
        ) {
            val item = player.currentMediaItem
            if (rebuildQueue) {
                queueSnapshot = (0 until player.mediaItemCount)
                    .map { player.getMediaItemAt(it).toSong() }
            } else if (refreshCurrentQueueItem && item != null) {
                val index = player.currentMediaItemIndex
                // Metadata events also come from playlist metadata — the
                // service's lyric subtitle sets it on every line — which leaves
                // the item itself as it was. Copying the queue for those meant
                // an O(queue) copy, and an O(queue) equality check in the
                // `queue` read, once per lyric line.
                val refreshed = item.toSong()
                if (index in queueSnapshot.indices && queueSnapshot[index] != refreshed) {
                    queueSnapshot = queueSnapshot.toMutableList().also { it[index] = refreshed }
                }
            }
            // Synced here too, so seeking while paused or buffering still moves
            // the scrubber (the poll loop only runs on play).
            val playing = player.isPlaying
            position.report(player.currentPosition.coerceAtLeast(0L), isPlaying = playing)
            state = state.copy(
                song = item?.toSong(),
                isPlaying = playing,
                durationMs = playbackDurationMs(
                    player.duration,
                    item?.claimedDurationMs() ?: 0L,
                ),
                error = error,
                isLoading = player.playbackState == Player.STATE_BUFFERING,
                repeatMode = player.repeatMode,
                queue = queueSnapshot,
                queueIndex = player.currentMediaItemIndex,
                hasPrevious = player.hasPreviousMediaItem(),
                hasNext = player.hasNextMediaItem(),
                isQualityUpgraded = item?.mediaMetadata?.extras
                    ?.getBoolean(EXTRA_QUALITY_UPGRADED) == true,
            )
        }

        val listener = object : Player.Listener {
            override fun onTimelineChanged(timeline: Timeline, reason: Int) {
                // The count guard is belt and braces: a playlist change is the
                // only reason the queue can be a different length, so if it is,
                // this must convert it again whatever the reason claims.
                if (reason == Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED ||
                    timeline.windowCount != queueSnapshot.size
                ) {
                    queueChanged = true
                }
            }
            // Every jump the player makes — a seek, a skip, a repeat starting
            // over, a stretch of silence skipped — is announced here, ahead of
            // the `onEvents` that reports where it landed. It is the only thing
            // the lyrics accept as a reason to go backwards; see PlaybackPosition.
            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo,
                newPosition: Player.PositionInfo,
                reason: Int,
            ) {
                position.seeks++
            }
            override fun onEvents(p: Player, events: Player.Events) = sync(
                error = state.error,
                rebuildQueue = queueChanged.also { queueChanged = false },
                refreshCurrentQueueItem = events.contains(Player.EVENT_MEDIA_METADATA_CHANGED),
            )
            override fun onPlayerErrorChanged(error: androidx.media3.common.PlaybackException?) {
                sync(error?.let { "Playback failed: ${it.errorCodeName}" })
            }
        }
        player.addListener(listener)
        sync(rebuildQueue = true)
        onDispose { player.removeListener(listener) }
    }

    // Only while the app is on screen. The poll exists to move a scrubber, and
    // a scrubber behind a locked screen is not being read — but the loop is a
    // plain `delay`, so without this it went on making two binder round-trips a
    // second to the media session for the whole time the phone was in a pocket.
    // Nothing is lost by stopping: `sync` above runs on the controller's own
    // events, and the first thing that happens on the way back is a fresh read.
    val foreground = rememberIsForeground()
    //
    // Whether it is playing is watched inside the effect, not read as a key:
    // this composable returns a value, so a read here belongs to the caller's
    // scope, and the caller (the app root) would recompose on every play and
    // pause just to restart this loop. collectLatest restarts it the same
    // way — the running loop is cancelled when playback stops or starts.
    LaunchedEffect(controller, foreground) {
        if (controller == null || !foreground) return@LaunchedEffect
        pollWhilePlaying(isPlaying = { state.isPlaying }, intervalMs = 500) {
            position.report(controller.currentPosition.coerceAtLeast(0L), isPlaying = controller.isPlaying)
            val duration = playbackDurationMs(
                controller.duration,
                controller.currentMediaItem?.claimedDurationMs() ?: 0L,
            )
            if (duration != state.durationMs) state = state.copy(durationMs = duration)
        }
    }
    return reads
}

/**
 * Runs [tick] every [intervalMs] for as long as [isPlaying] reads true, and
 * starts again when it next turns true. [isPlaying] is read as snapshot
 * state: a change cancels the running loop (collectLatest) and starts or
 * stops it, the same as a LaunchedEffect keyed on it — without the read
 * landing in a composable's scope. Never returns; cancel its coroutine.
 *
 * Only the flow stops the loop. The loop does not read [isPlaying] itself:
 * a pause and a resume that both land between two looks of the flow emit
 * nothing, and a loop that had noticed the pause on its own would have
 * stopped with nothing left to start it again. A real pause is an emission
 * of false, which cancels the loop at its next delay.
 */
internal suspend fun pollWhilePlaying(isPlaying: () -> Boolean, intervalMs: Long, tick: () -> Unit) {
    snapshotFlow(isPlaying).collectLatest { playing ->
        if (!playing) return@collectLatest
        while (true) {
            tick()
            delay(intervalMs)
        }
    }
}

/**
 * The inverse of [toMediaItem], as far as a MediaItem can carry a [Song].
 *
 * It has to round-trip the fields used by the live queue UI and playback
 * service. A field dropped here disappears as soon as a Song passes through
 * Media3, because controllers and service helpers read it back through this.
 */
fun MediaItem.toSong() = Song(
    videoId = mediaId,
    title = mediaMetadata.title?.toString().orEmpty(),
    artist = mediaMetadata.artist?.toString().orEmpty(),
    thumbnailUrl = mediaMetadata.artworkUri?.toString(),
    durationText = mediaMetadata.extras?.getString(EXTRA_DURATION),
    artistId = mediaMetadata.extras?.getString(EXTRA_ARTIST_ID),
    artists = mediaMetadata.extras?.artistsFromBundle() ?: emptyList(),
    albumId = mediaMetadata.extras?.getString(EXTRA_ALBUM_ID),
    albumName = mediaMetadata.albumTitle?.toString(),
    isExplicit = mediaMetadata.extras?.takeIf { it.containsKey(EXTRA_EXPLICIT) }
        ?.getBoolean(EXTRA_EXPLICIT),
    isVideo = mediaMetadata.extras?.getBoolean(EXTRA_IS_VIDEO) == true,
    isVideoOrigin = mediaMetadata.extras?.getBoolean(EXTRA_VIDEO_ORIGIN) == true ||
        mediaMetadata.extras?.getBoolean(EXTRA_IS_VIDEO) == true,
    setVideoId = mediaMetadata.extras?.getString(EXTRA_SET_VIDEO_ID),
    queueTier = this.queueTier,
    queueEntryId = this.queueEntryId,
    radioName = mediaMetadata.extras?.getString(EXTRA_RADIO_NAME),
    playbackSource = mediaMetadata.extras?.getString(EXTRA_PLAYBACK_SOURCE),
    playbackSourceType = mediaMetadata.extras?.getString(EXTRA_PLAYBACK_SOURCE_TYPE)
        ?.let { runCatching { PlaybackSourceType.valueOf(it) }.getOrNull() },
    playbackSourceId = mediaMetadata.extras?.getString(EXTRA_PLAYBACK_SOURCE_ID),
    localUri = mediaMetadata.extras?.getString(EXTRA_LOCAL_URI),
    localPath = mediaMetadata.extras?.getString(EXTRA_LOCAL_PATH),
    // Both were dropped on the way out, so a song crossing the session
    // boundary lost its bitrate badge and its source-quality preference even
    // though both had been known.
    downloadFormat = mediaMetadata.extras?.getString(EXTRA_DOWNLOAD_FORMAT),
    sourceQuality = mediaMetadata.extras?.getString(EXTRA_SOURCE_QUALITY),
)

/** @see Song.fromAutoplay */
val MediaItem.fromAutoplay: Boolean
    get() = queueTier == QueueTier.AUTOPLAY

/** @see Song.queueTier */
val MediaItem.queueTier: QueueTier
    get() {
        return when (mediaMetadata.extras?.getString(EXTRA_QUEUE_TIER)) {
            "USER_QUEUE" -> QueueTier.USER_QUEUE
            "CONTEXT" -> QueueTier.CONTEXT
            "AUTOPLAY" -> QueueTier.AUTOPLAY
            else -> if (mediaMetadata.extras?.getBoolean(EXTRA_FROM_AUTOPLAY) == true) {
                QueueTier.AUTOPLAY
            } else {
                QueueTier.CONTEXT
            }
        }
    }

/**
 * This item retagged to [tier], everything else kept: its uri and local
 * configuration (a quality upgrade rides in them), its entry id and metadata.
 * What a move into Next in queue does to the row it moved.
 */
fun MediaItem.withQueueTier(tier: QueueTier): MediaItem {
    if (queueTier == tier && mediaMetadata.extras?.getString(EXTRA_QUEUE_TIER) == tier.name) return this
    val extras = Bundle(mediaMetadata.extras ?: Bundle.EMPTY).apply {
        putString(EXTRA_QUEUE_TIER, tier.name)
        remove(EXTRA_FROM_AUTOPLAY)
    }
    return buildUpon().setMediaMetadata(mediaMetadata.buildUpon().setExtras(extras).build()).build()
}

/** @see Song.queueEntryId */
val MediaItem.queueEntryId: String?
    get() = mediaMetadata.extras?.getString(EXTRA_QUEUE_ENTRY_ID)

/** Public metadata keys for queue categorization and immutable queue entry identity. */
const val EXTRA_QUEUE_TIER = "bitchord.queueTier"
const val EXTRA_QUEUE_ENTRY_ID = "bitchord.queueEntryId"

/**
 * The browsable folder a song was listed in, carried onto each child so a
 * tap in Android Auto can be turned back into the whole playlist.
 *
 * Android Auto plays the item it was handed — often the single song under the
 * thumb, not the folder around it — and a one-item queue is indistinguishable
 * from a radio station, so AutoPlay used to take over from the second track.
 * The parent id lets the session rebuild the full ordered list and start at
 * the tapped song instead.
 */
const val EXTRA_AUTO_PARENT = "bitchord.autoParent"

/**
 * Marks a queue entry as AutoPlay's rather than the user's. Carried on the
 * MediaItem so it survives the trip through the session — the queue belongs to
 * the player, and the UI only ever sees it back through a MediaController.
 */
private const val EXTRA_FROM_AUTOPLAY = "bitchord.fromAutoplay"

/** @see Song.radioName */
private const val EXTRA_RADIO_NAME = "bitchord.radioName"

/** @see Song.playbackSource */
private const val EXTRA_PLAYBACK_SOURCE = "bitchord.playbackSource"
private const val EXTRA_PLAYBACK_SOURCE_TYPE = "bitchord.playbackSourceType"
private const val EXTRA_PLAYBACK_SOURCE_ID = "bitchord.playbackSourceId"

/**
 * The artist and album pages this track hangs under, when they are known.
 *
 * Carried so they survive the round trip through the session: the player's own
 * menu backfills them with a lookup when they are missing (see MainActivity's
 * `links`), but a queue restored after a restart, or a track read back by the
 * service, has only what the item carries.
 */
private const val EXTRA_ARTIST_ID = "bitchord.artistId"
private const val EXTRA_ALBUM_ID = "bitchord.albumId"

/** @see Song.setVideoId */
private const val EXTRA_SET_VIDEO_ID = "bitchord.setVideoId"

/** @see Song.localUri */
internal const val EXTRA_LOCAL_URI = "bitchord.localUri"

/** @see Song.localPath */
internal const val EXTRA_LOCAL_PATH = "bitchord.localPath"

/**
 * The file's own format (e.g. "FLAC"), taken from the download record when the
 * row that queued the song did not carry one — which is the usual case for a
 * song found in a playlist.
 */
internal const val EXTRA_DOWNLOAD_FORMAT = "bitchord.downloadFormat"

/** What the stream claimed to be, e.g. "128 kbps". Survives the round trip. */
internal const val EXTRA_SOURCE_QUALITY = "bitchord.sourceQuality"

/**
 * How long the track runs, as the row that queued it said.
 *
 * On the item rather than left to [MediaMetadata.durationMs] because that field
 * is the *player's* to state, and the player takes its own figure from the
 * decoder. This one is the claim a cross-source match is made on — see
 * [TrackMatcher] — and the two disagree often enough that overwriting either
 * with the other loses information. Carried so that [toSong] can give it back
 * to the live queue and matching code.
 */
private const val EXTRA_DURATION = "bitchord.durationText"
private const val EXTRA_EXPLICIT = "bitchord.explicit"
private const val EXTRA_IS_VIDEO = "bitchord.isVideo"
private const val EXTRA_VIDEO_ORIGIN = "bitchord.isVideoOrigin"

/** Set only on the replacement item produced by [QualityUpgrade]. */
const val EXTRA_QUALITY_UPGRADED = "bitchord.qualityUpgraded"

/**
 * Whether this item was selected from a music-video row, even after conversion.
 *
 * Kept apart from [isVideo] on purpose: the origin says where the row came
 * from, and survives the conversion of that row into an audio-only stream. It
 * is provenance, not a capability.
 */
val MediaItem.isVideoOrigin: Boolean
    get() = mediaMetadata.extras?.getBoolean(EXTRA_VIDEO_ORIGIN) == true ||
        mediaMetadata.extras?.getBoolean(EXTRA_IS_VIDEO) == true

/**
 * Whether this item is *playing video*.
 *
 * The distinction that matters everywhere: a music-video row that has been
 * converted to an audio-only stream is still video-origin, but it is audio, and
 * Automix can analyse, cue and blend it like any other audio. Only an item
 * that actually plays video is excluded.
 */
val MediaItem.isVideo: Boolean
    get() = mediaMetadata.extras?.getBoolean(EXTRA_IS_VIDEO) == true

fun MediaController.autoplaySectionStart(): Int = autoplaySectionStart(
    fromAutoplay = (0 until mediaItemCount).map { getMediaItemAt(it).fromAutoplay },
    currentIndex = currentMediaItemIndex,
)

/**
 * Custom scheme; PlaybackService resolves the real stream URL at play time.
 *
 * A video-tagged [Song] plays using the video's own audio by default. The
 * player can explicitly replace just the current item with a catalogue match.
 */
/**
 * MP4-family containers (m4a/aac/amr/wma/...) store their header or trailing
 * metadata in a way that needs backward seeking to parse, which the
 * content:// route (ContentDataSource) doesn't reliably support — the same
 * bytes read fine as a plain file. Formats like flac/mp3/ogg/webm already
 * seek correctly through content:// and are left alone.
 */
private val DIRECT_FILE_URI_EXTENSIONS = setOf(
    "m4a", "m4b", "m4p", "mp4", "aac", "3ga", "3gp", "3gpp",
    "alac", "amr", "awb", "wma", "aif", "aiff", "ac3", "dts",
    // DSF keeps its tags at the end, so the extractor reads the tail first and
    // seeks back to the audio; DFF walks every chunk to the end before it
    // starts, and seeks back the same way.
    "dsf", "dff",
)

private fun resolvePlaybackUri(uriString: String, localPath: String?): String {
    if (localPath.isNullOrBlank() || !uriString.startsWith("content://")) return uriString
    val ext = localPath.substringAfterLast('.', "").lowercase(Locale.ROOT)
    if (ext !in DIRECT_FILE_URI_EXTENSIONS) return uriString
    val file = File(localPath)
    return if (file.exists() && file.canRead()) Uri.fromFile(file).toString() else uriString
}

/**
 * The `&n=&a=&d=` tail every playback URI carries: what this track is, in the
 * terms [com.music.bitchord.data.sources.TrackMatcher] compares recordings on.
 *
 * The runtime is the one of the three that can rule a candidate *out* on its
 * own, and it is only ever a hint here — a row that never carried a duration
 * simply omits it and the match is made on title and artist alone, as it was
 * before.
 */
private fun Song.matchQuery(): String = buildString {
    append("&n=").append(Uri.encode(title))
    append("&a=").append(Uri.encode(artist))
    TrackMatcher.secondsOf(durationText)?.let { append("&d=").append(it) }
    albumName?.takeIf { it.isNotBlank() }?.let { append("&l=").append(Uri.encode(it)) }
    isExplicit?.let { append("&e=").append(if (it) "1" else "0") }
    // `m` controls source routing, not player policy. A converted catalogue
    // track keeps [isVideoOrigin] for AutoMix, but is intentionally audio here
    // so the normal source-quality upgrade path can improve it.
    if (isVideo) append("&m=1")
}

/**
 * Whether a track the device holds a copy of plays that copy.
 *
 * Yes, unconditionally — with a network up or down. The file is the copy the
 * listener asked for when they saved it, and it is the only copy that is
 * certain to play at all.
 *
 * This has been inverted three times, and the third inversion is the one that
 * cost the most, because it was a whole *policy* rather than a bug:
 *
 * - Disk-always-wins: a download kept playing as itself while a better copy
 *   sat one lookup away.
 * - Network-always-wins, decided from `meteredConnection`: `null` meant both
 *   "offline" and "not determined yet", and it flips for a moment on every
 *   network handover, so the verdict differed between two queues built seconds
 *   apart.
 * - Network-first, decided from `AppSettings.effectiveOffline`: a downloaded
 *   track streamed whenever a network was up, and fell back to its file when
 *   one was not.
 *
 * The trouble with the third was that nothing else in the app agreed with it.
 * A queue entry for a downloaded track carries its file URI as a *claim*
 * ([EXTRA_LOCAL_URI]) and every other reader took that claim at its word: the
 * disk cache skipped it (`AudioCache.noteSongs`), read-ahead skipped it
 * (`AudioCache.prefetchQueue`), "stats for nerds" named it Local Storage
 * (`PlaybackService.isLocalPlayback`), and the download badge showed the
 * file's own bitrate. Only [Song.toMediaItem] disagreed, silently deciding to
 * resolve a stream instead — so a track that every other part of the app
 * believed was a file on disk was opened as a `bitchord://` stream that
 * nothing had warmed, on a resolve nobody had asked for. That is the "keeps
 * loading" report, and the file was sitting right there the whole time.
 *
 * Being right in one direction only still holds, and it now holds for the
 * file: a stream that fails can be replaced by the file
 * ([PlaybackService.fallbackOnlineStreamToFile]), while a file that has gone
 * missing cannot be played at all — and is caught at build time instead, by
 * [Downloads.verifiedSavedUri].
 *
 * The one thing that outranks the file is a source that can serve a better
 * copy — the Lossless/Hi-res rung. That is not a decision made here, because
 * finding one costs a search: the file starts playing, and the ordinary second
 * look ([QualityUpgrade]) swaps a lossless copy in over it, exactly as it does
 * for a lossy stream. See [PlaybackService.lookForBetterCopy], and
 * [QualityUpgrade.couldStillUpgrade], which is what lets a file-backed track
 * be looked at again.
 *
 * Pinned by `StreamPreferenceTest`.
 */
internal fun preferLocalFile(hasLocalFile: Boolean): Boolean = hasLocalFile

fun Song.toMediaItem(parentBrowseId: String? = null, playLocalFile: Boolean = true): MediaItem {
    val sourceTrack = SourceRegistry.parseTrackKey(videoId)
    // A row from search or a playlist carries no file of its own, but the track
    // may still be on disk from a download — see [Downloads.saved].
    //
    // Answered *here*, where the item is built, rather than in the player's
    // stream resolver, because everything downstream decides what to do by the
    // scheme the item arrives with: [AudioCache.playbackFactory] sends file and
    // content URIs past the disk cache instead of writing a second copy of
    // them, and DefaultDataSource picks ContentDataSource off the same scheme.
    // A local URI substituted further down lands inside the half of the chain
    // that only speaks HTTP, where OkHttp rejects it as a malformed URL — which
    // is what a downloaded track played from search used to do, four times over,
    // before giving up.
    //
    // Both halves are checked, not just the record: a claim about a folder this
    // app does not own — see [Downloads] — outlives the file it names whenever
    // one is deleted from a file manager, and trusting either unchecked sent the
    // player a `file://` uri to a path that had simply stopped existing.
    //
    // [localUri] needs it just as much as the lookup does, and for a reason that
    // is easy to miss: it is not only set from a folder read that just verified
    // the file. It also round-trips off the player's own item through
    // [MediaItem.toSong], so an item waiting in the live queue can carry a URI
    // that has become stale since it was created. Checking only the lookup
    // leaves that path unguarded.
    val offlineUri = localUri?.takeUnless(Downloads::isMissingLocalFile)
        ?: Downloads.verifiedSavedUri(videoId)
    // The file is what plays, whenever there is one — see [preferLocalFile].
    // A stream that fails still falls back to the file via
    // [PlaybackService.fallbackOnlineStreamToFile]; a file that has gone
    // missing is caught above and by the player's own recovery.
    //
    // [playLocalFile] is the only caller that can contradict that, and it has
    // exactly one: the *upgrade* of a file-backed track, which has to build
    // the item the song would have had if it had never been saved, so the
    // parked lossless stream can be swapped in over the file. See
    // [toStreamMediaItem].
    val playFile = playLocalFile && preferLocalFile(hasLocalFile = offlineUri != null)
    // One map read, no I/O: lets the row report the file's own bitrate even
    // when the song came from a playlist that knew nothing about the download.
    val offlineFormat: String? = if (playFile) Downloads.savedFormat(videoId) else null
    val formatBadge: String? = downloadFormat ?: offlineFormat
    val playUri = offlineUri?.takeIf { playFile }
    val uriString = playUri ?: when {
        videoId.startsWith("content://") || videoId.startsWith("file://") -> videoId
        // A chapter of a public-domain book is a file on an archive, not a
        // YouTube track: its URL is the whole of its identity, and there is
        // nothing to resolve — it plays where it lies.
        videoId.startsWith("http://") || videoId.startsWith("https://") -> videoId
        // Title, artist and runtime ride along in the URI because they are what
        // a cross-source match is made on, and the resolver runs on ExoPlayer's
        // loader thread with nothing but a DataSpec in hand — see
        // [SourceResolver.resolve]. Read-ahead resolves tracks that aren't the
        // current item, so reaching back for the session's metadata isn't an
        // option either.
        sourceTrack != null -> SourceRegistry.trackUri(sourceTrack.first, sourceTrack.second)
            .let { "$it${matchQuery()}" }
        // A track the listener reverted by hand stays reverted — see
        // [OriginalVersion]. Applied here rather than at the one menu that
        // reverts, because "stays" has to mean the next queue entry built for
        // this song too: another play from a list, a restored queue, Android
        // Auto. Everything downstream reads the item's URI and nothing reads
        // the preference, so this is the only place it has to be said.
        OriginalVersion.isPinned(videoId) -> directYouTubeUri()
        // The same three fields, for the same reason, on the YouTube path: a
        // source ranked above YouTube gets offered this track before YouTube
        // resolves it — see [SourceResolver.substituteForYouTube] — and that
        // match is made on them, which the loader thread has no other way to
        // reach.
        else -> "bitchord://watch?v=$videoId${matchQuery()}"
    }
    return MediaItem.Builder()
        .setMediaId(videoId)
        .setUri(resolvePlaybackUri(uriString, localPath))
    .setMediaMetadata(
        MediaMetadata.Builder()
            .setTitle(title)
            .setArtist(artist)
            // The release this track came off, when whoever queued it knew.
            //
            // A native field rather than an extra because Media3 bundles this
            // one across the session on its own, and because the lock screen and
            // Android Auto both draw it — a track queued from an album page had
            // the name in hand all along and was arriving at those surfaces
            // without it. It is also what the Replay's album chart is counted
            // on: read back off the player, a track with no album here is a
            // track that cannot be filed under one.
            .setAlbumTitle(albumName)
            // Sized here rather than left as stored: this is what the lock
            // screen, the notification and Android Auto draw, all of them
            // large, and none of them go back for a better copy later.
            //
            // A track with no sleeve of its own gets the white-only mark
            // rather than nothing: with no artwork at all, these surfaces
            // reach for the app's own full-colour icon, and the whole old
            // logo ends up drawn where a sleeve should be. See
            // [FallbackArtwork].
            // Media3 loads this itself, with no way to try a second URL, so a
            // YouTube cover goes at the size every video has: a larger one is a
            // 404 for an old upload, and a blank lock screen. It is also read
            // back as the queue row's thumbnail, which wants no 1280px copy.
            .setArtworkUri(
                artworkAt(NOTIFICATION_ART_PX)?.let { youTubeThumbnailFallback(it) ?: it }?.toUri()
                    ?: FallbackArtwork.uri(),
            )
            // System media surfaces (One UI's Now Bar, Android Auto, Assistant)
            // classify a session by its media type; untyped sessions get treated
            // as generic audio and lose the music-specific card.
            .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
            .setIsPlayable(true)
            .setIsBrowsable(false)
            // What a queue entry has to carry about itself: which section of
            // the queue it belongs to, whether it is playing off the device,
            // and how long the row that queued it said it runs. The uri two
            // lines up answers the second question but does not survive the
            // trip back out — Media3 leaves a MediaItem's localConfiguration
            // out of the bundle it sends to a MediaController — so without this
            // a track playing from a file reaches the UI looking like any other
            // YouTube track, and the player's menu offers to rate, download and
            // share it.
            //
            // Set for every track rather than only the local and AutoPlay ones,
            // because the runtime applies to all of them: gated on those two, a
            // plain YouTube track carries no extras at all, so [toSong] reads
            // back a null duration and later matching loses the `&d=` it
            // depends on.
            .apply {
                if (queueTier != QueueTier.CONTEXT || queueEntryId != null || fromAutoplay ||
                    offlineUri != null || durationText != null || downloadFormat != null ||
                    sourceQuality != null ||
                    artistId != null || albumId != null || setVideoId != null ||
                    isExplicit != null || isVideo || isVideoOrigin || radioName != null ||
                    playbackSource != null || playbackSourceType != null || playbackSourceId != null ||
                    parentBrowseId != null
                ) {
                    setExtras(
                        bundleOf(
                            EXTRA_QUEUE_TIER to queueTier.name,
                            EXTRA_QUEUE_ENTRY_ID to queueEntryId,
                            EXTRA_FROM_AUTOPLAY to fromAutoplay,
                            EXTRA_AUTO_PARENT to parentBrowseId,
                            EXTRA_RADIO_NAME to radioName,
                            EXTRA_PLAYBACK_SOURCE to playbackSource,
                            EXTRA_PLAYBACK_SOURCE_TYPE to playbackSourceType?.name,
                            EXTRA_PLAYBACK_SOURCE_ID to playbackSourceId,
                            // The *claim*, not the choice: this used to be
                            // playUri, so a track that streamed despite being
                            // downloaded came back from [toSong] with no local
                            // identity at all — the download badge, the local
                            // badge in stats and the quality row all disagreed
                            // with the very index that named the file.
                            EXTRA_LOCAL_URI to offlineUri,
                            EXTRA_LOCAL_PATH to localPath,
                            EXTRA_DOWNLOAD_FORMAT to formatBadge,
                            EXTRA_SOURCE_QUALITY to sourceQuality,
                            EXTRA_DURATION to durationText,
                            EXTRA_ARTIST_ID to artistId,
                            EXTRA_ALBUM_ID to albumId,
                            EXTRA_SET_VIDEO_ID to setVideoId,
                            EXTRA_EXPLICIT to isExplicit,
                            EXTRA_IS_VIDEO to isVideo,
                            EXTRA_VIDEO_ORIGIN to isVideoOrigin,
                        ),
                    )
                }
            }
            .build(),
    )
    .build()
}

/**
 * The current song reopened through YouTube alone, bypassing every substitute
 * and quality-upgrade path.  The separate rendition tag is essential: the
 * base cache key may currently contain JioSaavn or module bytes, and resuming
 * that entry as though it were a YouTube WebM corrupts the stream.
 */
fun Song.toDirectYouTubeMediaItem(): MediaItem =
    toMediaItem().buildUpon()
        .setUri(directYouTubeUri())
        .build()

/**
 * The same track with its downloaded file stepped over: the item this song
 * would have been queued as if it had never been saved.
 *
 * For one caller only — the upgrade of a track that is playing from its file.
 * A swap hands the player a *marked* `bitchord://` URI and lets the resolving
 * data source turn it back into the parked stream ([QualityUpgrade]), and a
 * file-backed item has no such URI to mark: its own is a `content://` path,
 * which the resolver never sees and which OkHttp would reject if it did. So
 * the upgrade is built on the stream this track would otherwise have had, and
 * the item keeps everything else — the media id the queue is keyed on, the
 * metadata the lock screen draws, and the download's own claim in its extras,
 * which is what the row still says about the file on disk.
 *
 * Deliberately not used to decide what plays. Nothing but the upgrade path
 * should ever hand a downloaded track a stream, and everything else asks
 * [toMediaItem] — see [preferLocalFile].
 */
fun Song.toStreamMediaItem(): MediaItem = toMediaItem(playLocalFile = false)

private fun Song.directYouTubeUri(): String =
    "bitchord://watch?v=$videoId${matchQuery()}&$DIRECT_YOUTUBE_PARAMETER=1&q=original"

/**
 * Whether there is a YouTube upload behind this song to go back *to* — the
 * question "Revert to original" only means something for.
 *
 * Offered for any track that has one rather than only for a track a quality
 * upgrade has visibly swapped, because the swap is not the only way to end up
 * on a copy that is wrong. A source ranked above YouTube gets first refusal on
 * every track — see [SourceResolver.substituteForYouTube] — so a song can be
 * playing JioSaavn's or a module's idea of it from its very first second, with
 * nothing on screen having changed and nothing to undo. Those are precisely the
 * ones worth doubting: the match is made on title, artist and runtime, and a
 * live version, a remaster or a different mix agreeing on all three is a
 * catalogue's ordinary business. The listener is the only one who can hear that
 * it is the wrong recording, and until this was always available they had no
 * way to say so.
 *
 * The three exclusions are all "there is no such upload", not "reverting would
 * be unwise":
 *
 *  - a track queued from a module's own catalogue has no YouTube id at all,
 *    only a source-and-track key that would build a nonsense URI;
 *  - a file on the device is identified by its own `content://` or `file://`
 *    URI, for the same reason;
 *  - a music video *is* the YouTube upload, so there is nowhere for it to go.
 *    Its catalogue match is a separate control with its own way back — see
 *    `VideoAudioVersionButton`.
 */
fun Song.hasYouTubeOriginal(): Boolean =
    videoId.isNotBlank() &&
        !videoId.startsWith("content://") &&
        !videoId.startsWith("file://") &&
        !isVideo &&
        SourceRegistry.parseTrackKey(videoId) == null

/** A playback URI carrying this is explicitly requested YouTube, never a substitute. */
const val DIRECT_YOUTUBE_PARAMETER = "direct_youtube"

/**
 * Which track a playback URI is for, as a media id — the inverse of the URI
 * [toMediaItem] builds, as far as the identity goes.
 *
 * Needed because most of what this app does to a track happens somewhere that
 * has only the URI: the resolver runs on ExoPlayer's loader thread with a
 * DataSpec in hand, and read-ahead means the track being fetched is usually not
 * the one playing. That is what makes it the answer to "whose log line is this"
 * — see [com.music.bitchord.data.TrackLog.about].
 *
 * Deliberately not the cache key, which looks similar and is not the same
 * thing: that one splits a track's renditions apart on purpose and spells a
 * source-backed track differently again, so filing lines under it would scatter
 * one song's story across several names.
 */
fun mediaIdIn(uri: Uri): String? = if (uri.authority == "source") {
    val configId = uri.getQueryParameter("s")
    val trackId = uri.getQueryParameter("t")
    if (configId != null && trackId != null) SourceRegistry.trackKey(configId, trackId) else null
} else {
    uri.getQueryParameter("v")
}

/**
 * Replaces the queue with [songs] and starts it. Returns false when nothing
 * was installed: [songs] was empty or a newer play request superseded this one.
 *
 * Suspending because of the mapping: [toMediaItem] is not the cheap struct copy
 * it looks like — it builds a URI and a metadata bundle per track, and asks
 * [Downloads] whether the file it has on record for the track is still on disk,
 * which is a `stat` per downloaded song. One track's worth of that is nothing.
 * A playlist's worth is hundreds of milliseconds of it, and run inline it lands
 * on the frame that handles the tap, so the page freezes before the music
 * starts. Built off the main thread and handed to the player back on it, which
 * is where Media3 requires the call to be made.
 */
suspend fun MediaController.playSongs(
    songs: List<Song>,
    startIndex: Int,
    /**
     * The shuffle a Play or Shuffle button asked for with this play
     * ([QueueShuffle.takeRequestForNextQueue]), or null to keep the current
     * one. Applied only once the play is accepted: a superseded play leaves
     * the shuffle setting and its saved order as they were.
     */
    shuffleRequest: Boolean? = null,
    /** False once a newer play request has started; the queue is then left to it. */
    stillCurrent: () -> Boolean = { true },
): Boolean {
    if (songs.isEmpty()) return false
    // A queue started while shuffle is on goes in shuffled rather than being
    // played out of order — see [QueueShuffle]. The track the user picked still
    // leads, so it ends up at the top instead of at [startIndex].
    val (shuffled, items) = buildForShuffleState(
        // A button's request fixes the mode for this queue; otherwise the
        // listener's own setting, read again once the build is done.
        shuffleEnabled = { shuffleRequest ?: QueueShuffle.enabled.value },
        stillCurrent = stillCurrent,
    ) { shuffled ->
        withContext(Dispatchers.Default) {
            val queue = if (shuffled) {
                QueueShuffle.startingOrder(songs, startIndex.coerceIn(songs.indices))
            } else {
                songs
            }
            queue.map { it.toMediaItem() }
        }
    } ?: return false
    // The session refuses a new queue while the party host holds the controls
    // (SessionPlayer.setMediaItems), so a play built meanwhile installs
    // nothing: shuffle and its saved order stay as they were.
    if (com.music.bitchord.data.listentogether.ListenTogether.state.value.controlsLocked) return false
    QueueShuffle.applyForNextQueue(shuffleRequest)
    if (shuffled) QueueShuffle.rememberStartingOrder(songs)
    setMediaItems(items, queueStartIndex(startIndex, items.size, shuffled), 0L)
    prepare()
    play()
    return true
}

/**
 * Builds a queue for the shuffle state current when it is committed.
 *
 * The build runs off the main thread, and shuffle can be switched meanwhile
 * (from Android Auto, say); a queue built for the old state would then go in
 * in the wrong order while the session reports the new one. So the state is
 * read again once the build is done, and the queue rebuilt if it moved. The
 * caller commits on the thread that applies shuffle changes, so nothing moves
 * between the last check and the commit. Null once [stillCurrent] is false: a
 * newer play request owns the queue.
 */
internal suspend fun <T> buildForShuffleState(
    shuffleEnabled: () -> Boolean,
    stillCurrent: () -> Boolean,
    build: suspend (shuffled: Boolean) -> T,
): Pair<Boolean, T>? {
    while (true) {
        val shuffled = shuffleEnabled()
        val built = build(shuffled)
        if (!stillCurrent()) return null
        if (shuffleEnabled() == shuffled) return shuffled to built
    }
}

/**
 * The selected track is moved to the head when a new queue is shuffled, so
 * playback must begin there rather than at its index in the unshuffled list.
 */
internal fun queueStartIndex(requestedIndex: Int, itemCount: Int, shuffled: Boolean): Int =
    if (shuffled) 0 else requestedIndex.coerceIn(0, itemCount - 1)
