@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.music.bitchord.ui.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.collectLatest
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.data.lyrics.LyricLine
import com.music.bitchord.data.model.Song
import com.music.bitchord.playback.PlaybackPosition
import com.music.bitchord.sharedui.resources.Res
import com.music.bitchord.sharedui.resources.best_part
import com.music.bitchord.sharedui.resources.best_part_description
import com.music.bitchord.ui.haptics.Haptic
import com.music.bitchord.ui.haptics.rememberHaptics
import com.music.bitchord.ui.icons.BitChordIcons
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapLatest
import org.jetbrains.compose.resources.stringResource

/**
 * "Best Part": a small pill on the artwork that skips to the part of the song
 * people replay most, or failing that to its chorus.
 *
 * Offered only while it is still ahead: once the playhead has reached the best
 * part, by the pill or by just listening, it goes for the rest of the track. A
 * track with no best part known (no replay curve, no synced lyrics to find a
 * chorus in), a local file, and the stretch while Automix is mixing into the
 * next song never show it. Nor does a Listen Together guest whose host has taken
 * control: the seek would be refused, so there is nothing for the pill to offer.
 *
 * Sits over the artwork, so nothing under the artwork moves when it comes and
 * goes. A plain translucent fill and a hairline rim rather than a live blur:
 * the pill would otherwise pay for a blur of the artwork on every frame the
 * artwork moves.
 */
@Composable
internal fun BestPartPill(
    song: Song,
    /** Read only through derivedStateOf below: the pill recomposes on a crossing, never per tick. */
    position: PlaybackPosition,
    /** The stream is still resolving or buffering; the lookup waits for it. */
    isLoading: Boolean,
    durationMs: Long,
    /** The player's own lyrics, as they load. Read when the lookup needs them, never in composition. */
    lyrics: () -> List<LyricLine>?,
    /** The player has given up on lyrics for this track. */
    lyricsUnavailable: () -> Boolean,
    onSeek: (Long) -> Unit,
    /** Whether the pill may take a tap; false while it sits under faded-out chrome. */
    interactive: () -> Boolean = { true },
    /**
     * Listen Together has locked transport on this device. Hides the pill rather
     * than taking a tap the player would refuse; it comes back when the lock
     * lifts, if the best part is still ahead.
     */
    locked: () -> Boolean = { false },
    modifier: Modifier = Modifier,
) {
    val enabled by PlayerSettings.showBestPart.collectAsStateWithLifecycle()
    if (!enabled || song.localUri != null) return
    val loading by rememberUpdatedState(isLoading)
    val duration by rememberUpdatedState(durationMs)
    val currentLyrics by rememberUpdatedState(lyrics)
    val currentUnavailable by rememberUpdatedState(lyricsUnavailable)
    // Kept with the track it was found for: [produceState] keeps its last
    // value when the key changes, so the next track would otherwise show
    // (and seek to) this one's best part until its own lookup lands.
    val found by produceState<Pair<String, Long?>?>(null, song.videoId) {
        // Playback first: the lookup is a page from youtube.com, and a track
        // that is still starting has better uses for the connection. A quick
        // skip past this track cancels the lookup before it is made.
        // Ready for the whole delay: buffering again restarts the wait.
        snapshotFlow { loading }
            .mapLatest { stillLoading -> if (stillLoading) false else { delay(LOOKUP_DELAY_MS); true } }
            .first { it }
        value = song.videoId to try {
            PlayerPlatform.host.bestPartMs(song, duration) {
                // The words the player is loading anyway, once they have
                // arrived or the player has given up on them.
                snapshotFlow { currentLyrics() to currentUnavailable() }
                    .first { (lines, unavailable) -> lines != null || unavailable }
                    .first
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }
    // Having been heard is what puts the pill away, for the rest of the track.
    // Kept outside the pill, which leaves composition whenever a panel covers
    // the artwork, so it is not offered again on the way back.
    val heard = isBestPartHeard(song.videoId)
    val at = found?.takeIf { it.first == song.videoId }?.second
    // Read through derivedStateOf, so the pill recomposes as the playhead
    // crosses the best part, not on every tick of it.
    val ahead by remember(at, position) {
        derivedStateOf { at != null && position.positionMs < at - AHEAD_SLACK_MS }
    }
    // Handed to [BestPartHeardWatcher], which marks the crossing from the
    // now-playing screen: this pill leaves composition under a panel, and a
    // crossing made while it is away must still count.
    LaunchedEffect(at) { at?.let { rememberBestPartTarget(song.videoId, it) } }

    // Not while Automix is mixing into the next track: what is ahead then is
    // the next song, not this one's best part.
    val mixing by PlayerSettings.smartMixInProgress.collectAsStateWithLifecycle()

    val haptics = rememberHaptics()
    val currentInteractive by rememberUpdatedState(interactive)
    val tappable by remember { derivedStateOf { currentInteractive() } }
    val currentLocked by rememberUpdatedState(locked)
    // Read through derivedStateOf: the pill recomposes when the lock flips
    // (about twice a party), not when the party's state is replaced.
    val isLocked by remember { derivedStateOf { currentLocked() } }
    val shown = bestPartOffered(found = at != null, ahead = ahead, heard = heard, mixing = mixing, locked = isLocked)
    AnimatedVisibility(
        visible = shown,
        enter = fadeIn(tween(BEST_PART_FADE_MS)),
        exit = fadeOut(tween(BEST_PART_FADE_MS)),
        modifier = modifier,
    ) {
        val description = stringResource(Res.string.best_part_description)
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .clip(CircleShape)
                .background(PILL_FILL)
                .border(1.dp, PILL_RIM, CircleShape)
                .clickable(
                    // The lock as well as the chrome: the row stays composed
                    // through its fade-out, and a tap there would mark the part
                    // heard for a seek the player then refuses. Nor while it
                    // fades out for any other reason: the exit fade still draws
                    // it, and a tap then would seek back to a part already passed.
                    enabled = bestPartTappable(interactive = tappable && shown, locked = isLocked),
                    role = Role.Button,
                ) {
                    val target = at ?: return@clickable
                    if (bestPartTapped(song.videoId, target, locked = isLocked, onSeek = onSeek)) {
                        haptics.play(Haptic.Tap)
                    }
                }
                .semantics { contentDescription = description }
                .padding(start = 12.dp, end = 15.dp, top = 7.dp, bottom = 7.dp),
        ) {
            Icon(
                imageVector = BitChordIcons.MusicNote,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(15.dp),
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = stringResource(Res.string.best_part),
                style = MaterialTheme.typography.labelLarge,
                fontSize = 13.sp,
                fontWeight = FontWeight.W700,
                color = Color.White,
                maxLines = 1,
            )
        }
    }
}

/**
 * Whether the pill is on screen: a best part found, still ahead, not yet heard,
 * no Automix mix under way, and transport not locked by a Listen Together host.
 * A lock never marks the part heard, so lifting it brings the pill back while
 * the part is still ahead.
 */
internal fun bestPartOffered(
    found: Boolean,
    ahead: Boolean,
    heard: Boolean,
    mixing: Boolean,
    locked: Boolean,
): Boolean = found && ahead && !heard && !mixing && !locked

/**
 * Whether the pill takes a tap. Checked apart from [bestPartOffered] because the
 * pill is still on screen while it fades out, so a lock must stop taps at once.
 */
internal fun bestPartTappable(interactive: Boolean, locked: Boolean): Boolean = interactive && !locked

/**
 * The track whose best part has been heard; see [BestPartPill]. Cleared when the
 * player moves to another track ([bestPartTrackChanged]), so hearing it once does
 * not hide the pill the next time the same song comes round.
 */
private var heardBestPartOf by mutableStateOf<String?>(null)

/** The track the player was last on, as [bestPartTrackChanged] saw it. */
private var bestPartTrack: String? = null

/** The best part found for a track, kept apart from the pill, which may not be composed; see [BestPartHeardWatcher]. */
private var bestPartTarget by mutableStateOf<Pair<String, Long>?>(null)

internal fun rememberBestPartTarget(videoId: String, atMs: Long) {
    bestPartTarget = videoId to atMs
}

internal fun bestPartTargetFor(videoId: String): Long? = bestPartTarget?.takeIf { it.first == videoId }?.second

/**
 * Only a playhead inside the best part counts as hearing it. Further on is a
 * reading left over from the last track, or a skip past it, and the pill should
 * come back for a seek to before it.
 */
internal fun inBestPartWindow(positionMs: Long, targetMs: Long): Boolean =
    positionMs in (targetMs - AHEAD_SLACK_MS)..(targetMs + HEARD_WINDOW_MS)

/** The playhead of [videoId] is at [positionMs]: a natural crossing of its known best part marks it heard. */
internal fun bestPartPositionAt(videoId: String, positionMs: Long) {
    val target = bestPartTargetFor(videoId) ?: return
    if (inBestPartWindow(positionMs, target)) markBestPartHeard(videoId)
}

/**
 * A tap on the pill. While the party has locked the transport the seek would
 * be ignored, so nothing happens: the track is not marked heard and the pill
 * stays on offer. Returns whether the tap took effect.
 */
internal fun bestPartTapped(videoId: String, targetMs: Long, locked: Boolean, onSeek: (Long) -> Unit): Boolean {
    if (locked) return false
    markBestPartHeard(videoId)
    onSeek(targetMs)
    return true
}

/**
 * Marks the best part heard as the playhead crosses it, from the now-playing
 * screen, which stays composed while panels cover the artwork and the pill
 * leaves composition. Recomposes only when the known target changes; the
 * playhead is read in a flow.
 */
@Composable
internal fun BestPartHeardWatcher(videoId: String, position: PlaybackPosition) {
    val target = bestPartTargetFor(videoId) ?: return
    LaunchedEffect(videoId, target, position) {
        watchBestPartHeard(videoId, target) { position.positionMs }
    }
}

/**
 * [BestPartHeardWatcher] for a host that outlives the player screen: follows
 * the playing track ([videoId]) and the best part known for it, and marks it
 * heard on a crossing, whether or not the player is open. Its reads are all in
 * snapshot flows, so the composable calling it does not recompose as the
 * track, its target or the playhead move. Returns only when cancelled.
 */
suspend fun watchBestPartHeardWhilePlaying(videoId: () -> String?, position: PlaybackPosition) =
    watchBestPartHeardWhilePlaying(videoId) { position.positionMs }

/**
 * [watchBestPartHeardWhilePlaying] over any position reading: the one the
 * tests count. No ticking of its own: it waits on snapshot state, and reads
 * the playhead only while a target is known for the track and not yet heard,
 * so with no target, or once heard, a playhead update wakes nothing here.
 */
internal suspend fun watchBestPartHeardWhilePlaying(videoId: () -> String?, positionMs: () -> Long) {
    snapshotFlow { videoId()?.let { id -> bestPartTargetFor(id)?.let { id to it } } }
        .collectLatest { known ->
            val (id, target) = known ?: return@collectLatest
            watchBestPartHeard(id, target, positionMs)
        }
}

/**
 * Marks [videoId]'s best part heard every time the playhead is inside it while
 * it is not already heard, for as long as it runs. Not once: Repeat One clears
 * the mark ([bestPartPlayedAgain]) without changing anything this is keyed on,
 * and the next play's crossing must count too.
 */
internal suspend fun watchBestPartHeard(videoId: String, targetMs: Long, positionMs: () -> Long) {
    // Heard is read first: once it is, the playhead is not read at all, so
    // the flow stops depending on it and a position update wakes nothing.
    snapshotFlow { !isBestPartHeard(videoId) && inBestPartWindow(positionMs(), targetMs) }
        .collect { crossing -> if (crossing) markBestPartHeard(videoId) }
}

/**
 * Whether the landscape pill takes taps at [dockFade]: it fades out with the
 * stats layer while the player docks, and a pill faded to nothing must not
 * seek, as portrait's does with its faded chrome.
 */
internal fun dockedPillTakesTaps(dockFade: Float): Boolean = dockFade > 0f

/** Whether the pill is up: a target, still ahead, not yet heard, and no mix under way. */
internal fun bestPartPillShown(hasTarget: Boolean, ahead: Boolean, heard: Boolean, mixing: Boolean): Boolean =
    hasTarget && ahead && !heard && !mixing

/**
 * Whether the portrait pill takes taps: only while Spotify's controls show it
 * ([chromeAlpha] above 0) and docking hasn't faded it out ([dockFade] above 0,
 * as [dockedPillTakesTaps] has it in landscape: the dock keeps it composed at
 * a near-invisible floor), and not while a queue or lyrics panel is open or
 * being dragged, or the player is collapsing, when it sits under or fades with them.
 */
internal fun portraitPillTakesTaps(chromeAlpha: Float, dockFade: Float, panelUp: Boolean, collapsing: Boolean): Boolean =
    chromeAlpha > 0f && dockedPillTakesTaps(dockFade) && !panelUp && !collapsing

internal fun isBestPartHeard(videoId: String): Boolean = heardBestPartOf == videoId

internal fun markBestPartHeard(videoId: String) {
    heardBestPartOf = videoId
}

/**
 * Tells the pill the player is on [videoId]. Called from the now-playing screen,
 * which stays composed for every track where the pill itself does not, and from
 * the app's root, so a change made while the player is closed counts too.
 */
fun bestPartTrackChanged(videoId: String) {
    if (videoId == bestPartTrack) return
    bestPartTrack = videoId
    if (heardBestPartOf != videoId) heardBestPartOf = null
}

/**
 * The same track started over as a new play (Repeat One): its best part is on
 * offer again. Not called for a seek back, which is the same play.
 */
fun bestPartPlayedAgain(videoId: String) {
    if (heardBestPartOf == videoId) heardBestPartOf = null
}

/** Just short of the best part already counts as there, so the pill doesn't flash back on a late reading. */
private const val AHEAD_SLACK_MS = 400L

/** How far into the best part a playhead still counts as having heard it. */
private const val HEARD_WINDOW_MS = 20_000L

private const val BEST_PART_FADE_MS = 280

/** How long after the stream is ready the lookup waits, so it never competes with the start of playback. */
private const val LOOKUP_DELAY_MS = 1_500L

/** Dark enough to hold white text on a pale cover without a blur under it. */
private val PILL_FILL = Color(0xFF141416).copy(alpha = 0.62f)

private val PILL_RIM = Color.White.copy(alpha = 0.18f)
