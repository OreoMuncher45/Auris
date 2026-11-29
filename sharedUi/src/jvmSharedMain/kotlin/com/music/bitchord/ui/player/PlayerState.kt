package com.music.bitchord.ui.player

import kotlinx.coroutines.flow.first
import androidx.compose.runtime.snapshotFlow
import com.music.bitchord.playback.PlaybackPosition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import coil3.Image
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.compose.LocalPlatformContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImagePainter
import coil3.memory.MemoryCache
import coil3.request.ImageRequest
import coil3.size.Precision
import coil3.size.Scale
import com.music.bitchord.data.canvas.CanvasArtwork
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.artworkAt
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The looping clip some releases publish alongside their cover, for [song], or
 * null — a miss is the normal answer.
 */
@Composable
internal fun rememberCanvasArtwork(song: Song): CanvasArtwork? {
    val canvasEnabled by PlayerSettings.animatedCanvas.collectAsStateWithLifecycle()
    val canvasOverCellular by PlayerSettings.canvasOverCellular.collectAsStateWithLifecycle()
    val prioritizeSpotifyCanvas by PlayerSettings.prioritizeSpotifyCanvas.collectAsStateWithLifecycle()
    val spotifyCanvasEnabled by PlayerSettings.spotifyCanvasEnabled.collectAsStateWithLifecycle()
    val meteredConnection by PlayerSettings.meteredConnection.collectAsStateWithLifecycle()
    // The switch turns the feature off outright; this is the narrower "not
    // over cellular" case — see [PlayerSettings.canvasOverCellular] for why a
    // clip's own loop makes that worth guarding separately from a still image.
    val canvasAllowedNow = canvasEnabled && (meteredConnection != true || canvasOverCellular)
    // Keyed on the song's identity rather than its videoId: a version switch
    // swaps the videoId for another cut of the *same* song, and a canvas is
    // searched for by title and artist — resetting here threw the clip out
    // mid-loop, blanked the player down to the still sleeve and restarted it,
    // which is the flicker. A different song keys differently and starts
    // clean; the same-titled-impostor case is guarded where the clip is
    // adopted, by [CanvasArtwork.matches].
    var canvas by remember(song.title, song.artist) { mutableStateOf<CanvasArtwork?>(null) }
    // Restarts on title and artist too, with the state above: a track that
    // keeps the last one's videoId and album but not its title would otherwise
    // reset the clip to null and never look one up for itself.
    LaunchedEffect(
        song.videoId, song.title, song.artist, song.albumName,
        canvasAllowedNow, prioritizeSpotifyCanvas, spotifyCanvasEnabled,
    ) {
        if (!canvasAllowedNow) {
            canvas = null
            return@LaunchedEffect
        }
        // Anything already settled for this track paints immediately: a
        // reopened player, or a track coming round again in the queue.
        //
        // Across a version switch the clip found for the last cut is carried
        // over rather than dropped — same title and artist, so the same
        // search, so the same clip — and only while it still *answers* to
        // what is playing: [CanvasArtwork.matches] is what stops a preserved
        // clip from being a different song's that happens to share a title.
        canvas = PlayerPlatform.host.cachedCanvas(song)
            ?: canvas?.takeIf { it.matches(song.title, song.artist, song.albumName) }

        // The album name is looked up separately and lands a moment after the
        // player opens, and it is the field that makes the catalogue searches
        // match. Give it that moment: if it arrives, this effect restarts and
        // all that was spent waiting is the wait. If it never does — a track
        // with no album, or a lookup that failed — the search still goes out,
        // just a beat later, which is imperceptible for decoration.
        if (canvas == null && song.albumName == null) delay(ALBUM_SETTLE_MS)
        // Keep what an earlier pass found if this one comes back empty, rather
        // than pulling a playing clip out from under itself.
        canvas = PlayerPlatform.host.canvasFor(song) ?: canvas
    }

    return canvas
}

/**
 * The player's cover: the one request every surface draws it from, whether it
 * has loaded, and the bounded retries after a failure.
 *
 * Everything here is keyed on the cover's [url] — see [rememberPlayerArtwork].
 */
@Stable
internal class PlayerArtwork(
    val url: String?,
    private val context: PlatformContext,
    /**
     * The size of the copy to decode, in pixels — the width of the window the
     * player is drawn in, capped at the largest rung on the ladder.
     *
     * Kept here rather than read from a constant because it is the size the
     * screen can actually show: asking for the largest rung on every screen
     * decodes a cover several times the size of the window it is drawn on, and
     * it is that bitmap — not the picture — that costs the frame.
     */
    private val artPx: Int,
    /** The last track's cover, drawn in this one's place until it loads — see [lastCover]. */
    private val holdOver: MemoryCache.Key? = null,
) {
    /**
     * Whether the cover is on screen. Keyed on the artwork rather than on the
     * track, because that is what it actually describes and because only Coil
     * can set it back to true.
     */
    var loaded by mutableStateOf(false)
        private set

    /**
     * The decoded cover's width over its height, once Coil has one.
     *
     * The player's banner is a shape the cover is not, so whether "the whole
     * image" fits inside it is a question only the image's own aspect can
     * answer — see the artwork's uncrop transform in `NowPlayingScreen`.
     */
    var aspect by mutableStateOf<Float?>(null)
        private set

    /**
     * Which go at this cover we are on, and the reason there is more than one.
     *
     * Coil does not retry: a request that fails is over, and the state it leaves
     * behind is the state this screen keeps until the model changes — which,
     * keyed on the cover, means until the next track. One dropped connection at
     * the wrong moment and the player showed its placeholder tile for a song it
     * would have drawn perfectly a second later, with the widget and the
     * notification both showing the cover from cache the whole time.
     *
     * Bounded and spaced, because the usual reason a cover fails is that there
     * is no network at all, and a retry per recomposition — which is what an
     * unremembered request effectively gave — is a spin, not a recovery.
     */
    var attempt by mutableIntStateOf(0)
        private set

    /** Latched on an error, and only upwards — cleared by the retry itself. */
    internal var failed by mutableStateOf(false)

    /** This cover's memory-cache entry, once it has been drawn. */
    private var shown: MemoryCache.Key? = null

    /**
     * This cover's entry, decoded while an Automix reveal hid the painter: not
     * on screen yet, so not what the next cover stands on until it is
     * ([noteVisible]) or the reveal hands it over ([noteDisplayedCover]).
     */
    private var decodedHidden: MemoryCache.Key? = null

    /**
     * The decoded cover, for an Automix reveal to start from: the pixels on
     * screen when the mix began, rather than a fresh load. [decodedDuringMix]
     * keeps a decode that only landed once a mix was already under way from
     * being taken for the outgoing cover of that same mix.
     */
    private var decodedCover: DecodedAutoMixCover? = null
    private var decodedDuringMix: Long? = null

    /** The decoded [cover], and the mix it landed during, if one was under way. */
    internal fun noteDecodedCover(cover: DecodedAutoMixCover?, duringMix: Long?) {
        // A repeat of the pixels already here (a remounted painter's Success)
        // keeps their tag: decoded before a mix, they stay that mix's
        // outgoing cover rather than being taken for a decode during it.
        val repeat = cover?.cacheKey != null && cover.cacheKey == decodedCover?.cacheKey
        decodedCover = cover
        if (!repeat) decodedDuringMix = duringMix
    }

    fun decodedCoverBefore(generation: Long): DecodedAutoMixCover? =
        decodedCover?.takeIf { decodedDuringMix != generation }

    /** The reveal's finished cover is on screen in this one's place: the next track stands on it. */
    fun noteDisplayedCover(cover: DecodedAutoMixCover) {
        shown = cover.cacheKey
        decodedHidden = null
    }

    /**
     * A decode landed: on screen when [displayed], otherwise behind a reveal
     * that still shows the cover before it, which a skip past this one must
     * stand on instead.
     */
    internal fun noteDecoded(key: MemoryCache.Key?, displayed: Boolean) {
        if (displayed) {
            shown = key
            decodedHidden = null
        } else {
            decodedHidden = key
        }
    }

    /** The painter is drawn again: a cover decoded behind the reveal is now the one on screen. */
    fun noteVisible() {
        val key = decodedHidden ?: return
        shown = key
        decodedHidden = null
    }

    /**
     * What the next cover should stand on while it loads: this one, or, if it
     * never got as far as the screen — a track skipped straight past — the one
     * it was standing on itself.
     *
     * Without it every new cover started from an empty painter, and the
     * placeholder tile's music note showed between two perfectly good covers
     * for as long as the decode took. That is longest for local files: a
     * MediaStore album-art URI has no disk cache to come from.
     */
    val lastCover: MemoryCache.Key? get() = shown ?: holdOver

    /**
     * The last track's cover again, from the memory cache, for a go at this
     * one that fails — see [holdsOverOnError].
     *
     * Built once per cover rather than per request, so a retry allocates
     * nothing new for it. The singleton loader is the one `AsyncImage` draws
     * with when it is handed no loader of its own, so its cache is the one the
     * placeholder came from.
     */
    private val holdOverOnError: (ImageRequest) -> Image? = { request ->
        holdOver?.let { SingletonImageLoader.get(request.context).memoryCache?.get(it)?.image }
    }

    /**
     * The one request for this cover, built once.
     *
     * Built once rather than inline at the sleeve, because Coil compares models
     * to decide whether to start a new load, and two separately built requests
     * are never equal — `ImageRequest` has no `equals`, and neither does the
     * size resolver `.size()` hands it. Inline, *every recomposition* was a new
     * load. The player recomposes at least twice a second off the position
     * tick, and each pass pushed the painter back through Loading before it
     * settled on Success again, which is exactly the [loaded] this screen hangs
     * the full-bleed banner, the sleeve's shadow and its placeholder icon on.
     *
     * Remembered on the cover and the attempt, so it changes when the picture
     * changes and when a retry is deliberately asked for, and at no other time.
     */
    val request: ImageRequest by derivedStateOf {
        val attempt = attempt
        playerCoverRequest(context, url, artPx)
            // Not part of the cache key, so the mesh and the palette still share it.
            .placeholderMemoryCacheKey(holdOver)
            // Without it a failed go dropped the painter to nothing, and the
            // sleeve blanked between the failure and the retry that put the
            // last cover back as its placeholder — a flash of the empty tile
            // between two frames of the same held-over picture. Not part of the
            // cache key either.
            .apply { if (holdsOverOnError(url, attempt, holdOver)) this.error(holdOverOnError) }
            // What makes a retry a new request as far as Coil's model comparison
            // is concerned. Only from the second go onwards, so the ordinary
            // request stays byte-identical to the one the mesh and the palette
            // make of the same cover and goes on sharing their memory-cache
            // entry. The disk key is unaffected either way.
            .apply { if (attempt > 0) memoryCacheKeyExtra("attempt", attempt.toString()) }
            .build()
    }

    /**
     * Fed from each painter drawing [request]; [displayed] is false while an
     * Automix reveal draws in the painter's place.
     */
    fun onState(state: AsyncImagePainter.State, displayed: Boolean = true) {
        loaded = state is AsyncImagePainter.State.Success
        if (state is AsyncImagePainter.State.Success) {
            val image = state.result.image
            if (image.height > 0 && image.width > 0) {
                aspect = image.width.toFloat() / image.height.toFloat()
            }
        }
        // Only the failure is latched, and only upwards: the retry that clears
        // it is [failed]'s own effect, and clearing it from a Loading state here
        // would cancel that effect's wait every time the painter passed back
        // through Loading.
        if (state is AsyncImagePainter.State.Success) {
            failed = false
            noteDecoded(state.result.memoryCacheKey, displayed)
            noteDecodedCover(
                state.result.decodedAutoMixCover(),
                duringMix = PlayerPlatform.host.autoMixVisualState?.value?.takeIf { it.mixActive }?.generation,
            )
        }
        if (state is AsyncImagePainter.State.Error) failed = true
    }

    internal fun retry() {
        failed = false
        attempt++
    }
}

/**
 * The full player's cover request, shared by the player and the Automix
 * prepared cover, so a cover decoded ahead of a mix is the memory-cache entry
 * the player then reads instead of a second decode at the track change.
 *
 * The cover is decoded at the size the screen can show, and a source smaller
 * than that is left at its own size rather than blown up to fill the request:
 * an upscaled copy is more pixels to hold and no more picture to look at.
 * Coil's painter asks for the same thing by default; said here so the request
 * means it on its own.
 */
internal fun playerCoverRequest(context: PlatformContext, url: String?, artPx: Int): ImageRequest.Builder =
    ImageRequest.Builder(context)
        .data(url)
        .size(artPx)
        .precision(Precision.INEXACT)
        // Said outright: the sleeve draws it cropped, which Coil turns into
        // FILL, while a prefetch with no content scale would decode FIT. A
        // non-square cover then missed the memory cache and decoded twice.
        .scale(Scale.FILL)

/**
 * Whether a failed go at a cover keeps the last track's cover on the sleeve
 * rather than dropping to the empty tile.
 *
 * Only while a retry is still to come: the hold-over is there to bridge the
 * gap until this cover loads, and once the retries are spent — or there is no
 * cover to retry at all — the sleeve settles on the empty tile exactly as it
 * always has, rather than going on showing another song's cover.
 */
internal fun holdsOverOnError(url: String?, attempt: Int, holdOver: MemoryCache.Key?): Boolean =
    url != null && holdOver != null && attempt < ART_RETRIES

@Composable
internal fun rememberPlayerArtwork(remoteArt: String?, artPx: Int): PlayerArtwork {
    val context = LocalPlatformContext.current
    val artUrl = remoteArt?.artworkAt(artPx)
    val last = remember { arrayOfNulls<PlayerArtwork>(1) }
    // Keyed on the size as well as the cover: a source without a size hint in
    // its URL keeps the same address at every size, and the copy to decode
    // still changes with the window.
    val art = remember(artUrl, artPx) {
        PlayerArtwork(artUrl, context, artPx, last[0]?.lastCover)
    }
    // Published only once the composition that built [art] has been applied: a
    // pass that is discarded — one that started on the next cover and was
    // superseded before it committed — would otherwise leave the holder on a
    // cover that never reached the screen, and the track after it would stand
    // on that one's (empty) [PlayerArtwork.lastCover] instead of the cover
    // actually showing.
    SideEffect { last[0] = art }
    LaunchedEffect(artUrl, art.failed) {
        // A track with no artwork at all fails immediately and would fail
        // identically three more times: there is no request to make, so there is
        // nothing a second go could do differently.
        if (artUrl == null || !art.failed || art.attempt >= ART_RETRIES) return@LaunchedEffect
        delay(ART_RETRY_DELAY_MS)
        art.retry()
    }
    return art
}

/**
 * The seek bar's own state: a drag in progress, and where the handle was
 * dropped until the player's position catches up with it.
 */
@Stable
internal class PlayerScrub {
    var scrubbing by mutableStateOf(false)
        private set
    var value by mutableFloatStateOf(0f)
        private set

    /**
     * After releasing the scrubber the player needs to buffer before it
     * reports the new position. Kept showing where the user dropped it so the
     * handle doesn't snap back and then jump forward once loading finishes.
     */
    internal var pendingSeek by mutableStateOf<Float?>(null)

    /** Where the handle is drawn. */
    fun shown(positionMs: Long, durationMs: Long): Float {
        val fraction = if (durationMs > 0) positionMs.toFloat() / durationMs else 0f
        return when {
            scrubbing -> value
            pendingSeek != null -> pendingSeek!!
            else -> fraction.coerceIn(0f, 1f)
        }
    }

    fun drag(to: Float) {
        scrubbing = true
        value = to
    }

    fun release(seekTo: (Float) -> Unit) {
        pendingSeek = value
        seekTo(value)
        scrubbing = false
    }
}

@Composable
internal fun rememberPlayerScrub(trackId: String, position: PlaybackPosition, durationMs: Long): PlayerScrub {
    val scrub = remember { PlayerScrub() }
    var pendingSeek by scrub::pendingSeek

    // Released as soon as the player's own position agrees with where the handle
    // was dropped — and unconditionally a few seconds later whether it agrees or
    // not.
    //
    // The agreement test alone is not enough, because it is the only thing that
    // ever cleared the override: if the position never passes close to the
    // target — a clamped or rejected seek, a rendition swapped underneath, a
    // progress sample that steps straight over the window — nothing releases it
    // and the handle sits frozen at the drop point for the rest of the track.
    // Audio and lyrics follow the real position perfectly throughout, so the
    // failure looks like a stuck seek bar on a track that is playing fine.
    //
    // Tolerance is absolute rather than a share of the duration: two percent is
    // a quarter-second on a jingle and twelve seconds on a long mix, and it is
    // the wall-clock gap that decides whether the handle appears to jump.
    //
    // Watched from inside the effect rather than keyed on the position, so the
    // screen that owns this does not have to read the playhead to drive it.
    LaunchedEffect(durationMs, pendingSeek) {
        val target = pendingSeek ?: return@LaunchedEffect
        if (durationMs <= 0) return@LaunchedEffect
        snapshotFlow { position.positionMs }.first { positionMs ->
            abs(positionMs - (target * durationMs).toLong()) < SEEK_SETTLE_TOLERANCE_MS
        }
        pendingSeek = null
    }
    LaunchedEffect(pendingSeek) {
        if (pendingSeek == null) return@LaunchedEffect
        delay(SEEK_SETTLE_TIMEOUT_MS)
        pendingSeek = null
    }
    LaunchedEffect(trackId) { pendingSeek = null }

    return scrub
}

/**
 * The volume bar's state: the system output level, tweened to whatever the
 * system reports, and followed exactly under a finger.
 */
@Stable
internal class PlayerVolume(
    private val system: SystemVolume,
    private val scope: CoroutineScope,
) {
    /**
     * Animatable rather than plain state: a hardware volume step is a jump of
     * 1/15th of the bar, which reads as a stutter unless it's tweened.
     */
    val level = Animatable(system.level.value)
    var dragging by mutableStateOf(false)
        private set

    fun drag(to: Float) {
        dragging = true
        // Follow the finger exactly; only external changes tween.
        scope.launch { level.snapTo(to) }
        system.set(to)
    }

    fun release() {
        dragging = false
    }
}

@Composable
internal fun rememberPlayerVolume(): PlayerVolume {
    val system = PlayerPlatform.host.volume
    val scope = rememberCoroutineScope()
    val volume = remember(system) { PlayerVolume(system, scope) }
    // Hardware volume keys and the system panel change the level behind our
    // back; the host follows them, and so does the bar.
    val systemVolume by system.level.collectAsStateWithLifecycle()

    // Glide to the level the system reports, but never fight the finger — a
    // drag writes the level, which calls straight back through here.
    LaunchedEffect(systemVolume) {
        if (!volume.dragging) {
            volume.level.animateTo(systemVolume, tween(durationMillis = 220, easing = FastOutSlowInEasing))
        }
    }

    return volume
}

