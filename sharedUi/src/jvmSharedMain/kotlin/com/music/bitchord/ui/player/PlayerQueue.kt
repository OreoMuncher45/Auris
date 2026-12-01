package com.music.bitchord.ui.player

import com.music.bitchord.sharedui.resources.*
import com.music.bitchord.ui.components.ExplicitSongTitle

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.ui.draw.alpha
import kotlin.math.abs
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DragHandle
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.first
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import org.jetbrains.compose.resources.stringResource
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.layout.onSizeChanged
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.ui.AppUi
import com.music.bitchord.ui.components.longPressMenuClickable
import com.music.bitchord.ui.haptics.rememberHaptics
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Velocity
import coil3.compose.AsyncImage
import com.music.bitchord.ui.components.thumbnailBorder
import com.music.bitchord.ui.icons.BitChordIcons
import com.music.bitchord.data.model.QueueTier
import com.music.bitchord.data.model.Song
import com.music.bitchord.playback.QueueEditGate
import com.music.bitchord.playback.QueueEdits
import com.music.bitchord.playback.autoplaySectionStart
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Swallows whatever scroll the queue list itself didn't use. The player is a
 * ModalBottomSheet, and the sheet's own nested-scroll handler reads that
 * leftover as "drag me down" — so scrolling the queue would slide the player
 * away. Consuming it here keeps the gesture inside the list.
 *
 * A downward *fling* has to be caught in the pre-phase, before the sheet sees
 * it, but only at the top of the list — otherwise the queue could never fling.
 */
internal fun keepScrollInList(listState: LazyListState) = object : NestedScrollConnection {
    override fun onPostScroll(
        consumed: Offset,
        available: Offset,
        source: NestedScrollSource,
    ): Offset = available

    override suspend fun onPreFling(available: Velocity): Velocity =
        if (available.y > 0f && !listState.canScrollBackward) available else Velocity.Zero

    override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity = available
}

/**
 * How a queue row moves when the running order changes under it.
 *
 * Placement only — the fades are off deliberately. A row Compose treats as
 * removed or inserted goes on being drawn at the slot it used to hold for as
 * long as it takes to fade, and a queue row's background is transparent: the
 * fading copy and whichever row is sliding through that slot both draw their
 * title and artist into the same few pixels, which reads as one song's name
 * printed over another's rather than as anything moving. Without the fades a
 * row that leaves is gone the moment it leaves, so movement is the only thing
 * left to see.
 *
 * Bounded rather than the default spring for a related reason: every track
 * change moves the section boundary — see [autoplaySectionStart] — so the
 * newly current row and the AutoPlay heading trade places, and a low-stiffness
 * spring is still visibly settling that trade long after the track changed.
 */
private val QUEUE_ROW_MOTION = tween<IntOffset>(durationMillis = 200, easing = FastOutSlowInEasing)

/**
 * Softens the list where it meets the header and the scrubber.
 *
 * [bottomClear] keeps a strip at the foot of the list entirely clear, with the
 * fade ending above it — room for controls floated over the list. Read in the
 * draw phase, so animating it redraws this layer and nothing else.
 */
internal fun Modifier.fadingEdges(bottomClear: () -> Dp = { 0.dp }): Modifier = this
    .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
    .drawWithContent {
        drawContent()
        val fade = 28.dp.toPx()
        val clear = bottomClear().toPx().coerceIn(0f, size.height)
        drawRect(
            brush = Brush.verticalGradient(
                colors = listOf(Color.Transparent, Color.Black),
                startY = 0f,
                endY = fade,
            ),
            blendMode = BlendMode.DstIn,
        )
        // Clamped past its end, so the gradient's transparent tail is what
        // clears the strip below it — one draw either way.
        drawRect(
            brush = Brush.verticalGradient(
                colors = listOf(Color.Black, Color.Transparent),
                startY = size.height - clear - fade,
                endY = size.height - clear,
            ),
            blendMode = BlendMode.DstIn,
        )
    }

/** One track in [InlineQueue], and where it sits in the player's timeline. */
internal data class QueueTrack(
    val timelineIndex: Int,
    val song: Song,
    val key: String,
    /**
     * For a row without an entry id: how many entry-less copies of its track
     * the queue held. With [timelineIndex] it tells the row from the copy that
     * inherits its key when an earlier copy leaves ([sameEntrylessRow]).
     */
    val copies: Int = 0,
    /** The queue this row was read from; see [sameEntrylessRow]. */
    val snapshot: QueueSnapshot? = null,
    /** For a row without an entry id: how many entry-less copies of its track came before it. */
    val occurrence: Int = 0,
)

/** The row as an edit target; an entry-less row also names which copy of its track it is. */
internal fun QueueTrack.toTarget(): QueueEdits.Target =
    if (song.queueEntryId == null) {
        QueueEdits.Target(timelineIndex, song, occurrence, snapshot?.version)
    } else {
        QueueEdits.Target(timelineIndex, song)
    }

/**
 * Which queue list a [QueueTrack] was read from, by identity: one list is one
 * state of the queue. Compared by reference, so a row's equality never walks
 * the queue.
 */
internal class QueueSnapshot(val queue: List<Song>) {
    /** [QueueEdits.queueVersion] of this queue: worked out only when an entry-less row is edited. */
    val version: Long by lazy(LazyThreadSafetyMode.NONE) { QueueEdits.queueVersionOf(queue) }

    override fun equals(other: Any?): Boolean = other is QueueSnapshot && other.queue === queue
    override fun hashCode(): Int = System.identityHashCode(queue)
}

/**
 * Whether [live] is still the row [original] was, for a row followed by its
 * key. An entry id names one row. Without one, nothing does: when an earlier
 * copy leaves and another is added, the next copy takes over the key, the
 * place and the copy count alike. So such a row is only the same within one
 * state of the queue; any change to the queue lets go of it rather than pass
 * it on to a copy the listener never picked.
 */
internal fun sameEntrylessRow(original: QueueTrack, live: QueueTrack): Boolean =
    original.song.queueEntryId != null ||
        (live.snapshot == original.snapshot && live.timelineIndex == original.timelineIndex && live.copies == original.copies)

/**
 * Whether [after] is [before] with exactly the one move [from] → [to] made
 * (by row identity): a drag's own step, which a held row without an entry id
 * may follow to its new place. Any other change lets go of it.
 */
internal fun followsOwnMove(before: List<Song>, from: Int, to: Int, after: List<Song>): Boolean {
    if (before.size != after.size || from !in before.indices || to !in before.indices) return false
    for (i in after.indices) {
        val source = when {
            i == to -> from
            from < to && i in from until to -> i + 1
            to < from && i in (to + 1)..from -> i - 1
            else -> i
        }
        if (QueueEdits.identity(before[source]) != QueueEdits.identity(after[i])) return false
    }
    return true
}

/** The groups a queue row can be dragged within; a drag never leaves its own. */
internal enum class QueueSection { USER, CONTEXT, AUTOPLAY }

/** The queue as [InlineQueue] lists it: what's playing, then each section in running order. */
internal class QueueTracks(
    val nowPlaying: QueueTrack?,
    val user: List<QueueTrack>,
    val context: List<QueueTrack>,
    val autoplay: List<QueueTrack>,
) {
    operator fun get(section: QueueSection): List<QueueTrack> = when (section) {
        QueueSection.USER -> user
        QueueSection.CONTEXT -> context
        QueueSection.AUTOPLAY -> autoplay
    }

    companion object {
        val EMPTY = QueueTracks(null, emptyList(), emptyList(), emptyList())
    }
}

internal fun splitQueue(queue: List<Song>, currentIndex: Int): QueueTracks {
    if (currentIndex !in queue.indices) return QueueTracks.EMPTY
    // Keyed by the entry's own id, so a row keeps its identity through a reorder.
    // Entries without one (a party's tracks, a queue restored from before ids
    // existed) fall back to the song plus how many times it has come up so far
    // — never its position, which changes on every swap and would end the drag.
    // Entry-less copies only, for both the fallback key's occurrence and the
    // copy count: a copy with an entry id is never mistaken for one, and the
    // two numbers [sameEntrylessRow] compares count the same rows.
    val entryless = HashMap<String, Int>()
    val occurrence = IntArray(queue.size) { i ->
        if (queue[i].queueEntryId != null) return@IntArray 0
        val id = queue[i].videoId
        (entryless[id] ?: 0).also { entryless[id] = it + 1 }
    }
    val snapshot = QueueSnapshot(queue)
    fun track(index: Int, prefix: String): QueueTrack {
        val song = queue[index]
        val entry = song.queueEntryId
        return QueueTrack(
            index, song, prefix + "_" + (entry ?: "${song.videoId}#${occurrence[index]}"),
            copies = if (entry == null) entryless[song.videoId] ?: 0 else 0,
            snapshot = snapshot,
            occurrence = occurrence[index],
        )
    }
    val user = ArrayList<QueueTrack>()
    val context = ArrayList<QueueTrack>()
    val autoplay = ArrayList<QueueTrack>()
    for (index in currentIndex + 1 until queue.size) {
        when (queue[index].queueTier) {
            QueueTier.USER_QUEUE -> user += track(index, "user")
            QueueTier.CONTEXT -> context += track(index, "context")
            QueueTier.AUTOPLAY -> autoplay += track(index, "autoplay")
        }
    }
    return QueueTracks(track(currentIndex, "np"), user, context, autoplay)
}

/** The queue's [QueueEditGate.Phase]: the sleeve drag shows it before its opening has committed. */
internal fun queuePhase(open: Boolean): QueueEditGate.Phase =
    if (open) QueueEditGate.Phase.OPEN else QueueEditGate.Phase.CLOSED

/**
 * Whether a row may start a swipe: [QueueEditGate.swipeStartRefused] (row 3).
 * Not before the queue's opening has committed ([open]): while the sleeve
 * drag only shows the queue, a removal landing then could never offer Undo.
 */
internal fun queueSwipesEnabled(
    hasEditing: Boolean,
    controlsLocked: Boolean,
    selecting: Boolean,
    holdingRow: Boolean,
    open: Boolean,
): Boolean = !QueueEditGate.swipeStartRefused(controlsLocked, hasEditing, queuePhase(open), selecting, holdingRow)

/**
 * Whether a swipe crossing the line, or let go, would do anything: the host
 * must have the editing and not have locked the controls. Not
 * [queueSwipesEnabled]'s `open`: closing the queue after the release does not
 * take the edit back — it only costs the late swipe its Undo (gate rows 11,
 * 12). Only the arming and the release ask this; the edit is the gate's.
 */
internal fun queueSwipeMayCommit(hasEditing: Boolean, controlsLocked: Boolean): Boolean =
    hasEditing && !controlsLocked

/**
 * Whether the list itself shows the playing song. A host with the extended
 * editing leaves it to the player above; one without has nothing else to
 * show the song in this list, so it keeps its row.
 */
internal fun listsNowPlaying(hasExtendedEditing: Boolean, hasNowPlaying: Boolean): Boolean =
    !hasExtendedEditing && hasNowPlaying

/** Placement-only item motion; see [QUEUE_ROW_MOTION]. */
private fun LazyItemScope.queueMotion(): Modifier =
    Modifier.animateItem(fadeInSpec = null, fadeOutSpec = null, placementSpec = QUEUE_ROW_MOTION)

/**
 * What every row of one queue shares, gathered once per pass of [InlineQueue]
 * rather than handed to each row as a dozen separate arguments.
 */
private class QueueRowScope(
    val locked: Boolean,
    val drag: QueueDrag,
    val onJumpTo: (Int) -> Unit,
    /** Null where the host has swipes and Undo: the row then has no ✕. */
    val onRemove: ((Int) -> Unit)?,
    val onSongMenu: ((QueueTrack) -> Unit)?,
    val selection: QueueSelectionState,
    val swipeEnv: QueueSwipeEnv?,
    val swipesEnabled: Boolean,
    val canCommitSwipe: (QueueTrack, QueueSwipeAction) -> Boolean,
    val commitSwipe: (QueueTrack, QueueSwipeAction, SwipeRelease) -> Boolean,
    /** Which opening of the queue this is; see [QueueSwipeRow]. */
    val opening: () -> Int,
    val lockEpoch: () -> Int,
    val swipeStartRefused: (Boolean) -> Boolean,
)

/** The live queue, in the player itself. */
@Composable
internal fun InlineQueue(
    queue: List<Song>,
    currentIndex: Int,
    autoplayEnabled: Boolean,
    /**
     * Read-only: the party's running order is the host's while this is set, so
     * the queue is here to be looked at and scrolled, not worked.
     */
    controlsLocked: Boolean,
    onJumpTo: (Int) -> Unit,
    onRemove: (Int) -> Unit,
    onMove: (Int, Int) -> Unit,
    onClear: () -> Unit,
    onScrollingChange: (Boolean) -> Unit = {},
    onDragActiveChange: (Boolean) -> Unit = {},
    /** Phone only: let queue scrolling dismiss/restore the lower half player. */
    collapsePlayerOnScroll: Boolean = false,
    onRevealPlayer: () -> Unit = {},
    onHidePlayer: () -> Unit = {},
    /**
     * Opens the queue's search, where this platform has one.
     *
     * Null hides the row: a platform with no catalogue behind it would only be
     * able to offer a screen that answers nothing.
     */
    onOpenSearch: (() -> Unit)? = null,
    /**
     * Whether the queue is open. A pane that stays composed after it closes
     * (the portrait one) ends its selection and Undo offer on the close.
     */
    open: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val listState = rememberLazyListState()
    LaunchedEffect(listState) {
        snapshotFlow { listState.isScrollInProgress }.collect(onScrollingChange)
    }
    val keepScroll = remember(listState) { keepScrollInList(listState) }
    val controlsOnScroll = rememberPlayerControlsOnScroll(
        enabled = collapsePlayerOnScroll,
        onReveal = onRevealPlayer,
        onHide = onHidePlayer,
    )
    val tracks = remember(queue, currentIndex) { splitQueue(queue, currentIndex) }
    val drag = rememberQueueDrag(listState, tracks, onMove, onDragActiveChange)
    val nowPlaying = tracks.nowPlaying
    val contextSong = tracks.context.firstOrNull()?.song
    val contextTitle = contextSong?.playbackSource?.takeIf { it.isNotBlank() }
        ?: contextSong?.albumName?.takeIf { it.isNotBlank() }
        ?: nowPlaying?.song?.playbackSource?.takeIf { it.isNotBlank() }
        ?: nowPlaying?.song?.albumName?.takeIf { it.isNotBlank() }

    // Swipes, the held-row menu, multi-select and Undo, where the host offers
    // them; without, the rows keep their ✕ and nothing else changes.
    val editing = LocalQueueEditing.current
    val reduceAnimation by PlayerSettings.reduceAnimation.collectAsStateWithLifecycle()
    val selection = remember { QueueSelectionState() }
    val allRows = remember(tracks) { tracks.user + tracks.context + tracks.autoplay }
    LaunchedEffect(allRows) { selection.retain(allRows) }
    LaunchedEffect(selection.active) {
        if (selection.active) drag.held?.let { drag.end(it.key) }
    }
    // Lock on: the selection goes and a drag ends (flushing a party's held
    // publish); the notice is the host's to withdraw ([QueueEditing.onLockChanged]).
    LaunchedEffect(controlsLocked) {
        if (controlsLocked) {
            selection.clear()
            drag.held?.let { drag.end(it.key) }
        }
    }
    // A replaced queue withdraws the Undo offer: its rows would go back into a
    // queue they never belonged to. Edits to the same queue keep it. Checked
    // only while an offer is up, once per change of the queue, against the
    // whole queue: a witness that has played into history is still there.
    // Only at rest: while an edit is out the queue may be one it is still
    // producing, and the check runs once more on the queue it settles on.
    val undoOffer = editing?.undo
    val editsOut = editing?.inOperation ?: 0
    LaunchedEffect(undoOffer, queue, editsOut) {
        if (editsOut > 0) return@LaunchedEffect
        val removal = undoOffer?.removal ?: return@LaunchedEffect
        val live = HashSet<String>(queue.size * 2)
        queue.forEach { live += QueueEdits.identity(it) }
        val belongs = removal.belongsTo(live) {
            tracks.context.map { QueueEdits.identity(it.song) }
        }
        if (!belongs && editing?.undo === undoOffer) editing?.undo = null
    }
    // Closing the queue ends a selection and the Undo offer, as leaving it does.
    // Counts closings: a swipe released before one belongs to an opening that is over.
    val openings = remember { IntArray(1) }
    LaunchedEffect(open) {
        if (!open) {
            openings[0]++
            selection.clear()
            editing?.undo = null
        }
    }
    // What the gate reads of this screen, and the selection an edit's outcome
    // reaches, for as long as this queue is composed.
    val latestOpenForGate by rememberUpdatedState(open)
    DisposableEffect(editing) {
        val host = editing
        val ui: () -> QueueUiState = {
            QueueUiState(queuePhase(latestOpenForGate), openings[0], selection.active, drag.held != null, selection.version)
        }
        host?.ui = ui
        host?.selection = selection
        onDispose {
            if (host != null && host.ui === ui) {
                // A late edit's gate sees the queue closed, in an opening that is over.
                val closedIn = openings[0] + 1
                host.ui = { QueueUiState(QueueEditGate.Phase.CLOSED, closedIn, false, false, selection.version) }
                host.selection = null
            }
        }
    }
    // Leaving the queue ends a selection, and the Undo offer with it.
    DisposableEffect(editing) {
        onDispose {
            // Leaving ends the opening as closing does: a swipe released
            // before it whose edit lands afterwards offers no Undo.
            openings[0]++
            selection.clear()
            editing?.undo = null
        }
    }
    val swipeEnv = if (editing != null) {
        val swipeToPlayNext by AppUi.host.swipeToPlayNext.collectAsStateWithLifecycle()
        val haptics = rememberHaptics()
        val removeLabel = stringResource(Res.string.remove_from_queue)
        val queueLabel = stringResource(if (swipeToPlayNext) Res.string.play_next else Res.string.add_to_queue)
        remember(removeLabel, queueLabel, swipeToPlayNext, haptics, reduceAnimation) {
            QueueSwipeEnv(removeLabel, queueLabel, swipeToPlayNext, haptics, reduceAnimation)
        }
    } else {
        null
    }
    val swipesEnabled = queueSwipesEnabled(swipeEnv != null, controlsLocked, selection.active, drag.held != null, open)
    // Read when a swipe lands, not when it began: the queue may have moved on.
    val latestTracks by rememberUpdatedState(tracks)
    val latestMayCommit by rememberUpdatedState(queueSwipeMayCommit(editing != null, controlsLocked))
    val latestOpen by rememberUpdatedState(open)
    val latestLocked by rememberUpdatedState(controlsLocked)
    val latestCurrent by rememberUpdatedState(currentIndex)
    // Each drag step through the gate (rows 1, 6, 13). The step itself stays a
    // plain move: see `onMoveInQueue` in MainActivity.
    drag.gate = gate@{ held, to ->
        fun live(t: QueueTrack): Int? {
            val found = latestTracks.user.firstOrNull { it.key == t.key }
                ?: latestTracks.context.firstOrNull { it.key == t.key }
                ?: latestTracks.autoplay.firstOrNull { it.key == t.key }
            return found?.takeIf { sameEntrylessRow(t, it) }?.timelineIndex
        }
        val edit = QueueEditGate.DragMove(held.toTarget(), to.toTarget(), toInHeldSection = true)
        val heldNow = held
        val toNow = to
        QueueEditGate.verdict(
            edit,
            QueueEditGate.Ctx(
                locked = latestLocked,
                phase = queuePhase(latestOpen),
                selecting = selection.active,
                holding = true,
                extendedEditing = editing != null,
                undoSupported = editing != null,
                resolve = { t -> if (t === edit.held) live(heldNow) else if (t === edit.to) live(toNow) else null },
                eligible = { it > latestCurrent },
            ),
        )
    }
    drag.onRefusedByHost = { editing?.onRefusedByHost?.invoke() }
    val rowScope = run {
        fun resolve(original: QueueTrack): QueueTrack? {
            val live = latestTracks
            val found = live.user.firstOrNull { it.key == original.key }
                ?: live.context.firstOrNull { it.key == original.key }
                ?: live.autoplay.firstOrNull { it.key == original.key }
            // A row without an entry id that may now be another copy: refused.
            return found?.takeIf { sameEntrylessRow(original, it) }
        }
        val canCommit: (QueueTrack, QueueSwipeAction) -> Boolean = canCommit@{ original, action ->
            val live = resolve(original) ?: return@canCommit false
            if (!latestMayCommit || editing == null) return@canCommit false
            when (action) {
                QueueSwipeAction.REMOVE -> true
                QueueSwipeAction.QUEUE -> {
                    // Already where the swipe would put it: nothing to do.
                    val user = latestTracks.user
                    val destination = if (swipeEnv?.playNext == true) user.firstOrNull() else user.lastOrNull()
                    live.key != destination?.key
                }
            }
        }
        val commit: (QueueTrack, QueueSwipeAction, SwipeRelease) -> Boolean = commit@{ original, action, release ->
            val host = editing ?: return@commit false
            // The row as the screen shows it now; one that may be another copy
            // is stale (row 7) and never named to the host.
            val live = resolve(original) ?: return@commit false
            // Already where the swipe would put it: nothing to do.
            if (action == QueueSwipeAction.QUEUE) {
                val user = latestTracks.user
                val destination = if (swipeEnv?.playNext == true) user.firstOrNull() else user.lastOrNull()
                if (live.key == destination?.key) return@commit false
            }
            host.onEdit(
                QueueEditGate.SwipeCommit(
                    dir = if (action == QueueSwipeAction.REMOVE) QueueEditGate.Dir.REMOVE else QueueEditGate.Dir.QUEUE,
                    target = live.toTarget(),
                    releasedIn = release.releasedIn,
                    lockEpochAtStart = release.lockEpochAtStart,
                    pendingOnRow = release.pendingOnRow,
                ),
            )
        }
        QueueRowScope(
            locked = controlsLocked,
            drag = drag,
            onJumpTo = onJumpTo,
            onRemove = onRemove.takeIf { editing == null },
            onSongMenu = editing?.let { e -> { track: QueueTrack -> e.onSongMenu(track.toTarget()) } },
            selection = selection,
            swipeEnv = swipeEnv,
            swipesEnabled = swipesEnabled,
            canCommitSwipe = canCommit,
            commitSwipe = commit,
            opening = { openings[0] },
            lockEpoch = { editing?.lockEpoch ?: 0 },
            swipeStartRefused = { pending ->
                QueueEditGate.swipeStartRefused(
                    latestLocked, editing != null, queuePhase(latestOpen), selection.active, drag.held != null, pending,
                )
            },
        )
    }
    // The bars floated over the foot of the list; the list keeps clear of them.
    var footerPx by remember { mutableIntStateOf(0) }
    val density = LocalDensity.current

    // Back to the top on a track change — snapped the first time, animated
    // after — but never mid-drag, which would pull the list from under the finger.
    var hasScrolledOnce by remember { mutableStateOf(false) }
    LaunchedEffect(currentIndex) {
        val scrolledAway = listState.firstVisibleItemIndex != 0 || listState.firstVisibleItemScrollOffset != 0
        if (drag.held == null && !selection.active && nowPlaying != null && scrolledAway) {
            if (hasScrolledOnce) {
                listState.animateScrollToItem(0)
            } else {
                listState.scrollToItem(0)
                hasScrolledOnce = true
            }
        }
    }

    Column(modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            QueueTitle(selection, Modifier.weight(1f))
            if (selection.active) {
                QueueHeaderText(
                    text = stringResource(Res.string.queue_select_all),
                    style = MaterialTheme.typography.titleMedium,
                    locked = allRows.isEmpty(),
                ) { selection.selectAll(allRows) }
                IconButton(onClick = selection::clear) {
                    Icon(
                        Icons.Rounded.Close,
                        contentDescription = stringResource(Res.string.queue_close_selection),
                        tint = Color.White,
                    )
                }
            } else if (editing == null && tracks.user.isNotEmpty()) {
                QueueClearButton(MaterialTheme.typography.titleMedium, controlsLocked, onClear)
            }
        }
        Spacer(Modifier.height(4.dp))
        // The way into the search, at the head of the queue where the queue
        // begins: the listener is looking at what plays next, and this is how
        // they change it. Hidden while a party's host owns the order — there
        // is nothing for the guest to add to.
        if (onOpenSearch != null && !controlsLocked && !selection.active) {
            QueueSearchBar(
                onClick = onOpenSearch,
                modifier = Modifier.padding(top = 6.dp, bottom = 10.dp),
            )
        }
        // A section's Select chip: every section can start the selection.
        val selectChip: @Composable () -> Unit = {
            if (editing != null && !selection.active) {
                QueueHeaderText(
                    text = stringResource(Res.string.queue_select),
                    style = MaterialTheme.typography.labelLarge,
                    locked = controlsLocked,
                    onClick = selection::start,
                )
            }
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .bleedHorizontally(PLAYER_GUTTER),
        ) {
            // The fade is the list's own layer. The bars below sit outside it:
            // inside, the strip it clears for them would erase them too.
            Box(Modifier.fillMaxWidth().fadingEdges(bottomClear = { with(density) { footerPx.toDp() } })) {
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxWidth()
                        // Without this the sheet treats the list's leftover scroll as a
                        // drag on itself and slides the whole player away.
                        .nestedScroll(keepScroll)
                        .then(if (collapsePlayerOnScroll) Modifier.nestedScroll(controlsOnScroll) else Modifier),
                    contentPadding = PaddingValues(
                        start = PLAYER_GUTTER,
                        end = PLAYER_GUTTER,
                        bottom = with(density) { footerPx.toDp() },
                    ),
                ) {
                    // With the extended editing, what is playing isn't listed: the
                    // player above shows it, and the list is what comes next.
                    if (nowPlaying != null && listsNowPlaying(editing != null, nowPlaying != null)) {
                        item(key = "header-now-playing") {
                            QueueHeading(
                                title = stringResource(Res.string.now_playing),
                                modifier = Modifier.padding(top = 12.dp, bottom = 6.dp),
                            )
                        }
                        item(key = nowPlaying.key) {
                            InlineQueueRow(
                                song = nowPlaying.song,
                                isCurrent = true,
                                onClick = { onJumpTo(nowPlaying.timelineIndex) },
                                onRemove = { onRemove(nowPlaying.timelineIndex) },
                                locked = controlsLocked,
                                modifier = queueMotion(),
                            )
                        }
                    }
                    if (tracks.user.isNotEmpty()) {
                        item(key = "header-user-queue") {
                            QueueHeading(
                                title = stringResource(Res.string.next_in_queue),
                                modifier = Modifier
                                    .padding(top = if (editing == null && nowPlaying != null) 16.dp else 12.dp, bottom = 6.dp)
                                    .then(queueMotion()),
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    selectChip()
                                    // A host without the extended editing keeps
                                    // Clear in the title instead: one, not two.
                                    if (!selection.active && editing != null) {
                                        QueueClearButton(MaterialTheme.typography.labelLarge, controlsLocked, onClear)
                                    }
                                }
                            }
                        }
                        queueSection(tracks.user, QueueSection.USER, rowScope)
                    }
                    if (tracks.context.isNotEmpty()) {
                        item(key = "header-context") {
                            QueueHeading(
                                title = if (contextTitle != null) {
                                    stringResource(Res.string.next_from, contextTitle)
                                } else {
                                    stringResource(Res.string.queue)
                                },
                                modifier = Modifier
                                    .padding(top = if (tracks.user.isEmpty()) 12.dp else 16.dp, bottom = 6.dp)
                                    .then(queueMotion()),
                                trailing = selectChip,
                            )
                        }
                        queueSection(tracks.context, QueueSection.CONTEXT, rowScope)
                    }
                    if (autoplayEnabled || tracks.autoplay.isNotEmpty()) {
                        item(key = "autoplay-heading") {
                            AutoplayHeading(hasTracks = tracks.autoplay.isNotEmpty(), modifier = queueMotion()) {
                                if (tracks.autoplay.isNotEmpty()) selectChip()
                            }
                        }
                        queueSection(tracks.autoplay, QueueSection.AUTOPLAY, rowScope)
                    }
                }
                // The held row, drawn over the list where the finger is. Positioned
                // from the finger alone, so nothing the list does underneath — a
                // swap, a relayout, a scroll — can move it.
                drag.held?.let { held ->
                    Box(Modifier.matchParentSize().padding(horizontal = PLAYER_GUTTER)) {
                        InlineQueueRow(
                            song = held.song,
                            onClick = {},
                            draggable = true,
                            lifted = true,
                            modifier = Modifier.offset { IntOffset(0, drag.heldTop.roundToInt()) },
                        )
                    }
                }
            }
            if (editing != null) {
                Column(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .padding(horizontal = PLAYER_GUTTER)
                        .onSizeChanged { footerPx = it.height },
                ) {
                    QueueUndoBar(editing, reduceAnimation)
                    QueueSelectionFooter(selection, allRows, reduceAnimation, controlsLocked) { targets, action ->
                        when (action) {
                            // Through the gate; the selection stays until the
                            // outcome clears it, or narrows it to the rows left.
                            QueueBulkAction.REMOVE -> editing.onEdit(QueueEditGate.BulkRemove(targets))
                            QueueBulkAction.PLAY_NEXT -> {
                                val retry = editing.retryAfter?.takeIf { it.first == selection.version }?.second
                                editing.onEdit(QueueEditGate.BulkPlayNext(targets, after = retry))
                            }
                            else -> {
                                selection.clear()
                                editing.onBulkAction(targets, action)
                            }
                        }
                    }
                }
            }
        }
    }
}

/** "Queue", or how many rows are ticked; its own scope, so a tick recomposes only this. */
@Composable
private fun QueueTitle(selection: QueueSelectionState, modifier: Modifier = Modifier) {
    Text(
        text = if (selection.active) {
            stringResource(Res.string.queue_selected_count, selection.keys.size)
        } else {
            stringResource(Res.string.queue)
        },
        style = MaterialTheme.typography.titleLarge,
        color = Color.White,
        modifier = modifier,
    )
}

/** The selection bar, reading the ticks in its own scope rather than the queue's. */
@Composable
private fun QueueSelectionFooter(
    selection: QueueSelectionState,
    rows: List<QueueTrack>,
    reduceAnimation: Boolean,
    locked: Boolean,
    onAction: (List<QueueEdits.Target>, QueueBulkAction) -> Unit,
) {
    // Worked out only while the bar is up, and once per change of the ticks.
    val anythingToDownload by remember(selection, rows) {
        derivedStateOf { selection.active && selection.selected(rows).any { it.song.localUri == null } }
    }
    QueueSelectionBar(
        visible = selection.active,
        enabled = selection.keys.isNotEmpty(),
        reduceAnimation = reduceAnimation,
        editsEnabled = !locked,
        downloadEnabled = anythingToDownload,
    ) { action ->
        // The rows' own songs travel with their indices: an index alone would
        // name whatever sits there by the time the host reads its queue.
        val targets = selection.selected(rows).map { it.toTarget() }
        if (targets.isEmpty()) return@QueueSelectionBar
        onAction(targets, action)
    }
}

/**
 * One section's rows. The row being dragged stays in the list as an invisible
 * stand-in: it keeps the gesture and trades slots with its neighbours, which
 * slide aside, while the copy the user sees is drawn over the list by
 * [InlineQueue].
 */
private fun LazyListScope.queueSection(
    rows: List<QueueTrack>,
    section: QueueSection,
    scope: QueueRowScope,
) {
    val drag = scope.drag
    items(rows, key = { it.key }) { track ->
        val held = drag.held?.key == track.key
        if (held || drag.startedOn(track.key)) {
            // Scrolled far enough to be disposed, the row takes its gesture
            // with it and neither drag-end callback runs — end the drag here.
            // The row the finger went down on, too: an entry-less held row
            // can move to another key while that row still has the gesture.
            DisposableEffect(Unit) { onDispose { drag.leave(track.key) } }
        }
        val motion = if (held) Modifier.alpha(0f) else queueMotion()
        val swipeEnv = scope.swipeEnv
        when {
            scope.selection.active -> {
                // Derived per row: a tick elsewhere doesn't recompose this one.
                val checked by remember(track.key) { derivedStateOf { scope.selection.isTicked(track) } }
                InlineQueueRow(
                    song = track.song,
                    onClick = { scope.selection.toggle(track) },
                    selectionChecked = checked,
                    locked = scope.locked,
                    modifier = motion,
                )
            }
            swipeEnv != null -> QueueSwipeRow(
                track = track,
                enabled = scope.swipesEnabled && !held,
                env = swipeEnv,
                canCommit = scope.canCommitSwipe,
                onCommit = scope.commitSwipe,
                opening = scope.opening,
                lockEpoch = scope.lockEpoch,
                startRefused = scope.swipeStartRefused,
                modifier = motion,
            ) { interactive ->
                InlineQueueRow(
                    song = track.song,
                    onClick = { if (interactive) scope.onJumpTo(track.timelineIndex) },
                    onLongPress = scope.onSongMenu?.let { menu ->
                        { if (interactive) menu(track) }
                    },
                    locked = scope.locked,
                    controlsVisible = interactive,
                    draggable = !scope.locked,
                    onDragStart = { if (interactive) drag.start(track.key, section) },
                    onDrag = drag::drag,
                    onDragEnd = { drag.release(track.key) },
                )
            }
            else -> InlineQueueRow(
                song = track.song,
                onClick = { scope.onJumpTo(track.timelineIndex) },
                onRemove = scope.onRemove?.let { remove -> { remove(track.timelineIndex) } },
                locked = scope.locked,
                draggable = !scope.locked,
                onDragStart = { drag.start(track.key, section) },
                onDrag = drag::drag,
                onDragEnd = { drag.release(track.key) },
                modifier = motion,
            )
        }
    }
}

@Composable
private fun QueueHeading(
    title: String,
    modifier: Modifier = Modifier,
    trailing: @Composable () -> Unit = {},
) {
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = Color.White.copy(alpha = 0.75f),
            modifier = Modifier.weight(1f),
        )
        trailing()
    }
}

@Composable
private fun QueueClearButton(style: TextStyle, locked: Boolean, onClear: () -> Unit) {
    QueueHeaderText(stringResource(Res.string.clear), style, locked, onClear)
}

/** A heading's text action — Clear, Select, Select all — in the one style. */
@Composable
private fun QueueHeaderText(text: String, style: TextStyle, locked: Boolean, onClick: () -> Unit) {
    Text(
        text = text,
        style = style,
        color = Color.White.copy(alpha = if (locked) 0.25f else 0.75f),
        modifier = Modifier
            .clip(RoundedCornerShape(percent = 50))
            .clickable(enabled = !locked, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 4.dp),
    )
}

@Composable
private fun AutoplayHeading(
    hasTracks: Boolean,
    modifier: Modifier = Modifier,
    trailing: @Composable () -> Unit = {},
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            BitChordIcons.Infinity,
            contentDescription = null,
            tint = Color.White.copy(alpha = 0.75f),
            modifier = Modifier.size(18.dp),
        )
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = stringResource(Res.string.autoplay),
                style = MaterialTheme.typography.titleMedium,
                color = Color.White,
            )
            Text(
                text = stringResource(
                    if (hasTracks) Res.string.autoplay_queue_description else Res.string.autoplay_empty_description,
                ),
                style = MaterialTheme.typography.bodyMedium,
                color = Color.White.copy(alpha = 0.55f),
            )
        }
        trailing()
    }
}

/**
 * How far in from either end of the queue a held row starts scrolling the list,
 * and how fast it scrolls once it is all the way at the edge.
 *
 * The zone is a shade deeper than the 28.dp the list fades out over, so the
 * list is already moving by the time the row begins to disappear into the fade
 * rather than only once it has. The speed at the edge is about six rows a
 * second: quick enough to cross a long queue without waiting on it, slow
 * enough to still read the titles going past and stop on the right one.
 */
private val QUEUE_EDGE_SCROLL_ZONE = 40.dp
private val QUEUE_EDGE_SCROLL_SPEED = 340.dp

/**
 * The pace, in pixels a second, to scroll a list at while a row occupying
 * [top] to [bottom] is held in a viewport spanning [viewportStart] to
 * [viewportEnd] — negative towards the start of the list, positive towards its
 * end, and zero while the row is clear of both edges.
 *
 * Ramped by how far into the [zone] the row has reached, so how fast the queue
 * goes by stays the user's to choose — but from a fifth of [speed] rather than
 * from nothing, since a row just inside the zone should visibly move the list
 * instead of creeping a pixel a second until it is pushed further. A viewport
 * too short to hold the row clear of both edges at once scrolls neither way,
 * rather than picking one arbitrarily and running away with it.
 */
fun edgeScrollSpeed(
    top: Float,
    bottom: Float,
    viewportStart: Int,
    viewportEnd: Int,
    zone: Float,
    speed: Float,
): Float {
    if (zone <= 0f) return 0f
    val intoStart = (viewportStart + zone) - top
    val intoEnd = bottom - (viewportEnd - zone)
    val reach = when {
        intoStart > 0f && intoEnd <= 0f -> -intoStart
        intoEnd > 0f && intoStart <= 0f -> intoEnd
        else -> return 0f
    }
    val ramp = speed * (0.2f + 0.8f * (abs(reach) / zone).coerceAtMost(1f))
    return if (reach < 0f) -ramp else ramp
}

@Composable
private fun rememberQueueDrag(
    listState: LazyListState,
    tracks: QueueTracks,
    onMove: (Int, Int) -> Unit,
    onActiveChange: (Boolean) -> Unit,
): QueueDrag {
    val drag = remember(listState) { QueueDrag(listState) }
    drag.tracks = tracks
    // After the composition commits: the hold may move to its row's new place.
    SideEffect { drag.follow(tracks) }
    drag.onMove = onMove
    drag.onActiveChange = onActiveChange
    with(LocalDensity.current) {
        drag.edgeZone = QUEUE_EDGE_SCROLL_ZONE.toPx()
        drag.edgeSpeed = QUEUE_EDGE_SCROLL_SPEED.toPx()
    }
    // Held near either edge, the row scrolls the list under itself. The finger
    // stays put, so each frame's scroll is settled as if the list had moved and
    // the row hadn't — it swaps through the rows going past on the same terms.
    val direction = drag.autoScrollDir
    LaunchedEffect(drag, direction) {
        if (direction == 0) return@LaunchedEffect
        listState.scroll {
            var previous = withFrameNanos { it }
            while (true) {
                val now = withFrameNanos { it }
                // A dropped frame paid back in full lands as a lurch, so it isn't.
                val seconds = ((now - previous) / 1_000_000_000f).coerceAtMost(1f / 30f)
                previous = now
                // Nowhere left to scroll: let go of the list rather than spin.
                if (scrollBy(drag.autoScrollSpeed * seconds) == 0f) break
                drag.scrolled()
            }
        }
    }
    return drag
}

/**
 * The one drag [InlineQueue] can have at a time.
 *
 * Everything turns on [heldCenter], where the finger holds the row's centre in
 * the list's viewport. Only the finger moves it. Swaps are read off the live
 * layout against it, each sent to the player the moment the row crosses a
 * neighbour, and the row itself is drawn at [heldTop] by an overlay — never
 * from its own slot, which jumps a whole row the frame a swap lands.
 */
internal class QueueDrag(private val listState: LazyListState) {
    var tracks = QueueTracks.EMPTY
    var onMove: (Int, Int) -> Unit = { _, _ -> }

    /** Each step's verdict ([QueueEditGate.DragMove]): only an Apply sends the move. */
    var gate: (held: QueueTrack, to: QueueTrack) -> QueueEditGate.Verdict = { _, _ -> QueueEditGate.Apply(QueueEditGate.UndoEffect.NONE) }

    /** The host-only notice, said once per drag. */
    var onRefusedByHost: () -> Unit = {}
    private var refusedThisDrag = false

    /** The last step sent: the queue it was sent against, and the move. */
    private var sent: Triple<List<Song>, Int, Int>? = null
    private var followed: QueueTracks? = null

    /** See [PartySync.beginQueueDrag]: a jam hears about the reorder once, on drop. */
    var onActiveChange: (Boolean) -> Unit = {}

    /** [QUEUE_EDGE_SCROLL_ZONE] and [QUEUE_EDGE_SCROLL_SPEED], in pixels. */
    var edgeZone = 0f
    var edgeSpeed = 0f

    /** The row being moved; null at rest. */
    var held by mutableStateOf<QueueTrack?>(null)
        private set

    /** Where the held row is drawn: its top in the viewport, kept on screen. */
    var heldTop by mutableFloatStateOf(0f)
        private set

    /** -1, 0 or 1 — state, because it starts and stops the scroll loop. */
    var autoScrollDir by mutableIntStateOf(0)
        private set

    /** Signed, px a second. Not state: only the loop reads it, once a frame. */
    var autoScrollSpeed = 0f
        private set

    private var section = QueueSection.USER
    private var heldCenter = 0f
    private var heldSize = 0

    /** Where the last swap sent will put the row, until the list shows it there. */
    private var awaiting: Int? = null

    /**
     * The key of the row whose handle started this drag: the gesture's own,
     * fixed for the drag. [held]'s key can change under it (an entry-less row
     * following its own step takes another copy's key), and the handle that
     * still owns the pointer must still be able to end the drag.
     */
    private var gestureKey: String? = null

    fun start(key: String, section: QueueSection) {
        val track = tracks[section].firstOrNull { it.key == key } ?: return
        val item = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == key } ?: return
        begin(track, section, item.offset, item.size)
    }

    /** [start] once the row's slot on screen is known. */
    internal fun begin(track: QueueTrack, section: QueueSection, offset: Int, size: Int) {
        this.section = section
        heldSize = size
        heldCenter = offset + size / 2f
        heldTop = offset.toFloat()
        awaiting = null
        sent = null
        refusedThisDrag = false
        gestureKey = track.key
        held = track
        onActiveChange(true)
    }

    /** Whether the drag now under way was started on the row [key]. */
    fun startedOn(key: String): Boolean = held != null && gestureKey == key

    /**
     * The gesture on row [key]'s handle ended or was cancelled: ends the drag
     * it started, wherever the held row has gone since, and no newer one.
     */
    fun release(key: String) {
        val current = held ?: return
        if (gestureKey == key) end(current.key)
    }

    /** Row [key] left the list: the drag ends if that row was held or had the gesture. */
    fun leave(key: String) {
        val current = held ?: return
        if (current.key == key || gestureKey == key) end(current.key)
    }

    /**
     * A new queue under a held row without an entry id. Such a row is only the
     * same within one state of the queue ([sameEntrylessRow]), so it follows
     * its own step — the queue it was sent against with that one move made —
     * to its new place; any other change ends the drag rather than hand the
     * hold to another copy. Runs once per queue change, never per frame.
     */
    fun follow(now: QueueTracks) {
        if (now === followed) return
        followed = now
        val current = held ?: return
        if (current.song.queueEntryId != null) return
        val nowQueue = now.nowPlaying?.snapshot?.queue
        if (current.snapshot?.queue === nowQueue) return
        val step = sent
        val next = if (step != null && nowQueue != null && followsOwnMove(step.first, step.second, step.third, nowQueue)) {
            now[section].firstOrNull { it.timelineIndex == step.third && it.song.videoId == current.song.videoId }
        } else {
            null
        }
        sent = null
        if (next != null) held = next else end(current.key)
    }


    /** Remembers the step just sent, which [follow] lets an entry-less held row follow. */
    internal fun stepSent(fromTrack: QueueTrack, from: Int, to: Int) {
        sent = fromTrack.snapshot?.queue?.let { Triple(it, from, to) }
    }

    fun drag(deltaY: Float) = settle(deltaY)

    fun scrolled() = settle(0f)

    fun end(key: String) {
        if (held?.key != key) return
        held = null
        gestureKey = null
        awaiting = null
        sent = null
        setAutoScroll(0f)
        onActiveChange(false)
    }

    private fun settle(deltaY: Float) {
        val key = held?.key ?: return
        val rows = tracks[section]
        val info = listState.layoutInfo
        val items = info.visibleItemsInfo
        val half = heldSize / 2f

        // Stopped at the ends of its own section where those are on screen,
        // rather than running on past them into rows it can't trade with.
        var center = heldCenter + deltaY
        rows.firstOrNull()?.let { first ->
            items.firstOrNull { it.key == first.key }?.let { center = center.coerceAtLeast(it.offset + half) }
        }
        rows.lastOrNull()?.let { last ->
            items.firstOrNull { it.key == last.key }?.let { center = center.coerceAtMost(it.offset + it.size - half) }
        }
        heldCenter = center
        val top = center - half
        val minTop = info.viewportStartOffset.toFloat()
        heldTop = top.coerceIn(minTop, (info.viewportEndOffset - heldSize).toFloat().coerceAtLeast(minTop))

        // Its slot is out of view: nothing to swap against until the list brings it back.
        val dragged = items.firstOrNull { it.key == key } ?: return setAutoScroll(0f)
        aimAutoScroll(top, key, rows)

        // A swap already sent but not laid out yet — deciding another off the
        // old layout would send the same one twice.
        awaiting?.let {
            if (dragged.index != it) return
            awaiting = null
        }
        val target = items
            .filter { item -> item.key != key && rows.any { it.key == item.key } }
            .minByOrNull { abs(it.offset + it.size / 2f - center) }
            ?: return
        // Half a row of overlap per swap, so a row isn't traded back and forth
        // over a single pixel of travel.
        if (abs(center - (target.offset + target.size / 2f)) > target.size / 2f) return
        // LazyColumn keeps its place by the key of its first visible row; move
        // that row while there's list above it and the whole list follows it
        // along by a row. Waiting a few frames for the scroll to bring in the
        // next row up avoids it.
        if (target.index == listState.firstVisibleItemIndex && listState.canScrollBackward) return
        val heldTrack = held ?: return
        val fromTrack = rows.firstOrNull { it.key == key } ?: return
        val toTrack = rows.firstOrNull { it.key == target.key } ?: return
        when (gate(heldTrack, toTrack)) {
            is QueueEditGate.Apply -> Unit
            QueueEditGate.RefuseHost -> {
                if (!refusedThisDrag) {
                    refusedThisDrag = true
                    onRefusedByHost()
                }
                return
            }
            // A held row or a drop slot that is no longer the one it was: the drag ends.
            else -> return end(key)
        }
        val from = fromTrack.timelineIndex
        val to = toTrack.timelineIndex
        stepSent(fromTrack, from, to)
        onMove(from, to)
        awaiting = target.index
    }

    /** Only while there's a row that way to trade with, and list left to scroll. */
    private fun aimAutoScroll(top: Float, key: String, rows: List<QueueTrack>) {
        val info = listState.layoutInfo
        val speed = edgeScrollSpeed(
            top = top,
            bottom = top + heldSize,
            viewportStart = info.viewportStartOffset,
            viewportEnd = info.viewportEndOffset,
            zone = edgeZone,
            speed = edgeSpeed,
        )
        val blocked = when {
            speed < 0f -> rows.firstOrNull()?.key == key || !listState.canScrollBackward
            speed > 0f -> rows.lastOrNull()?.key == key || !listState.canScrollForward
            else -> true
        }
        setAutoScroll(if (blocked) 0f else speed)
    }

    private fun setAutoScroll(speed: Float) {
        autoScrollSpeed = speed
        val direction = when {
            speed > 0f -> 1
            speed < 0f -> -1
            else -> 0
        }
        if (autoScrollDir != direction) autoScrollDir = direction
    }
}

@Composable
private fun InlineQueueRow(
    song: Song,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    /** Holding the row opens its track menu; null leaves a hold doing nothing. */
    onLongPress: (() -> Unit)? = null,
    /** Shows a ✕ that removes the row — for hosts without swipe-to-remove. */
    onRemove: (() -> Unit)? = null,
    /** The playing song's row: brighter title and the playing mark. */
    isCurrent: Boolean = false,
    /** Non-null in multi-select: the row is a checkbox, and a tap ticks it. */
    selectionChecked: Boolean? = null,
    /** @see InlineQueue */
    locked: Boolean = false,
    /** False while the row swipes: its controls keep their slots but stand down. */
    controlsVisible: Boolean = true,
    /** Shows the handle; drags on it go to the callbacks below. */
    draggable: Boolean = false,
    /** The copy drawn under the finger while the row is being moved. */
    lifted: Boolean = false,
    onDragStart: () -> Unit = {},
    onDrag: (Float) -> Unit = {},
    onDragEnd: () -> Unit = {},
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(
                if (lifted || selectionChecked == true) Color.White.copy(alpha = 0.06f) else Color.Transparent,
            )
            // Disabled rather than ignored: a tap that ripples and then does
            // nothing reads as the app having missed it. A row the swipe owns
            // ([controlsVisible] false) offers no tap or hold either.
            .then(
                when {
                    // In multi-select the whole row is the one checkbox, so
                    // accessibility reads the song and its tick together.
                    selectionChecked != null -> Modifier.toggleable(
                        value = selectionChecked,
                        enabled = !locked && controlsVisible,
                        role = Role.Checkbox,
                        onValueChange = { onClick() },
                    )
                    onLongPress != null -> Modifier.longPressMenuClickable(
                        enabled = !locked && controlsVisible,
                        onClick = onClick,
                        onLongClick = onLongPress,
                    )
                    else -> Modifier.clickable(enabled = !locked && controlsVisible, onClick = onClick)
                },
            )
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (selectionChecked != null) {
            Checkbox(
                checked = selectionChecked,
                // The row toggles; the box only shows the state.
                onCheckedChange = null,
                enabled = !locked,
                colors = CheckboxDefaults.colors(
                    checkedColor = Color.White,
                    checkmarkColor = Color.Black,
                    uncheckedColor = Color.White.copy(alpha = 0.55f),
                ),
                modifier = Modifier.size(32.dp),
            )
            Spacer(Modifier.width(8.dp))
        }
        AsyncImage(
            model = rememberRemoteArtworkUrl(song),
            contentDescription = null,
            modifier = Modifier
                .size(44.dp)
                .clip(RoundedCornerShape(6.dp))
                .thumbnailBorder(RoundedCornerShape(6.dp))
                .background(Color.White.copy(alpha = 0.08f)),
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            ExplicitSongTitle(
                song = song,
                style = MaterialTheme.typography.titleMedium,
                color = if (isCurrent) Color.White else Color.White.copy(alpha = 0.92f),
            )
            Text(
                text = song.artist,
                style = MaterialTheme.typography.bodyMedium,
                color = Color.White.copy(alpha = 0.55f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (isCurrent) {
            Icon(
                Icons.Rounded.GraphicEq,
                contentDescription = stringResource(Res.string.now_playing),
                tint = Color.White,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(10.dp))
        }
        if (onRemove != null && !locked && selectionChecked == null) {
            Box(
                modifier = Modifier
                    .size(32.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onRemove),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Rounded.Close,
                    contentDescription = stringResource(Res.string.remove_from_queue),
                    tint = Color.White.copy(alpha = 0.55f),
                    modifier = Modifier.size(18.dp),
                )
            }
        }
        // The handle trails the row, where the thumb reaching for it already is.
        if (draggable && selectionChecked == null) {
            // The detector outlives the composition that installed it, so it
            // calls whatever the row was last given, not what it started with.
            val latestDragStart by rememberUpdatedState(onDragStart)
            val latestDrag by rememberUpdatedState(onDrag)
            val latestDragEnd by rememberUpdatedState(onDragEnd)
            Spacer(Modifier.width(4.dp))
            Icon(
                Icons.Rounded.DragHandle,
                contentDescription = stringResource(Res.string.drag_to_reorder),
                tint = Color.White.copy(alpha = 0.4f),
                modifier = Modifier
                    .size(20.dp)
                    // The glyph sits well inset in its own box; this pulls it
                    // back to the row's edge.
                    .offset(x = 4.dp)
                    .alpha(if (controlsVisible) 1f else 0f)
                    // Hidden while the row swipes, and then not draggable either:
                    // the detector is off until the row settles.
                    .pointerInput(controlsVisible) {
                        if (!controlsVisible) return@pointerInput
                        var dragging = false
                        try {
                            detectDragGestures(
                                onDragStart = {
                                    dragging = true
                                    latestDragStart()
                                },
                                onDragEnd = {
                                    dragging = false
                                    latestDragEnd()
                                },
                                onDragCancel = {
                                    dragging = false
                                    latestDragEnd()
                                },
                                onDrag = { change, amount ->
                                    change.consume()
                                    latestDrag(amount.y)
                                },
                            )
                        } finally {
                            // Torn down mid-drag: end the drag rather than strand it.
                            if (dragging) latestDragEnd()
                        }
                    },
            )
        }
    }
}
