package com.music.bitchord.playback

import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.music.bitchord.data.TrackLog
import com.music.bitchord.data.listentogether.ListenTogether
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.data.settings.MixBlend
import com.music.bitchord.data.settings.MixDeck
import com.music.bitchord.data.settings.MixTransitionView
import com.music.bitchord.data.settings.SmartAnalysis
import com.music.bitchord.data.settings.SmartTrackFacts
import com.music.bitchord.data.settings.TrackAnalysisState
import com.music.bitchord.playback.smart.TrackAnalysisStates
import com.music.bitchord.data.settings.TransitionWindow
import com.music.bitchord.data.lyrics.LyricLine
import com.music.bitchord.data.model.QueueEntryIdentity
import com.music.bitchord.playback.loopmix.LoopAlignmentState
import com.music.bitchord.playback.loopmix.LoopArmGate
import com.music.bitchord.playback.loopmix.LoopClockWait
import com.music.bitchord.playback.loopmix.LoopNextEntry
import com.music.bitchord.playback.loopmix.LoopMixPort
import com.music.bitchord.playback.loopmix.LoopMixRenderer
import com.music.bitchord.playback.loopmix.LoopMixSession
import com.music.bitchord.playback.loopmix.LoopPositionJump
import com.music.bitchord.playback.loopmix.LoopRegion
import com.music.bitchord.playback.smart.AutomixModels
import com.music.bitchord.playback.smart.CrossfadeMode
import com.music.bitchord.playback.smart.LoopMix
import com.music.bitchord.playback.smart.FILTER_ECHO_AT
import com.music.bitchord.playback.smart.FilterTransitionVariant
import com.music.bitchord.playback.smart.MixWaveform
import com.music.bitchord.playback.smart.TrackAnalysis
import com.music.bitchord.playback.smart.TransitionPlan
import com.music.bitchord.playback.smart.TransitionStyle
import com.music.bitchord.playback.smart.TransitionTrackInfo
import com.music.bitchord.playback.smart.echoTailSeconds
import com.music.bitchord.playback.smart.planTransition
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.round
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sin
import java.util.Locale

/**
 * A real crossfade: two tracks audible at once, the outgoing one falling as the
 * incoming one rises, the way Spotify and Apple Music do it.
 *
 * ## Why there are two players
 *
 * One ExoPlayer renders one queue item at a time, so at a track boundary there
 * is exactly one source and the gain it can be given is either 1 (no fade) or 0
 * (silence). The previous version of this class was a single-player volume
 * ramp, and that is precisely why it never sounded like a crossfade: it dipped
 * to silence at the join and climbed back out, leaving a hole where the blend
 * should be. Overlap needs a second decoder. There is no way around it.
 *
 * ## Which player plays what
 *
 * Two peers, not a player and a helper. Both are full ExoPlayers built the same
 * way and both can own the queue; at any instant one of them *is* the session
 * (it backs the MediaSession, holds audio focus and carries the notification)
 * and the other is idle. They swap roles at every transition.
 *
 *  - **[active]** — whichever player the session currently points at. The rest
 *    of the app only ever sees this one.
 *  - **[standby]** — the idle player. Between transitions it holds nothing. To
 *    arm a transition it is loaded with *the queue, positioned on the incoming
 *    track* at the plan's cue point, and started silently.
 *
 * The crucial word is **incoming**. An earlier version of this class put the
 * *outgoing* track on the second player: the session player jumped ahead to the
 * next song and the second player carried the old song's tail. That works, but
 * it forces a moment where both players render *the same audio*, and two
 * ExoPlayers cannot be started sample-accurately against each other. Whatever
 * they were misaligned by — measured on real transitions at 9 to 41ms — was
 * heard as the last instant of the outgoing track playing twice, at the head of
 * every single crossfade. No amount of tuning removes that; the duplication is
 * structural.
 *
 * Loading the *incoming* track on the standby removes it outright. The two
 * players never hold the same audio, so there is nothing to align, nothing to
 * hand over, and no seam to hide. The incoming track is simply already playing,
 * from exactly the right position, when its fader starts to move.
 *
 * ## The handoff
 *
 * Because both players own the queue, finishing a transition is a **role swap**
 * rather than a seek: nothing is re-buffered, nothing is re-sought, and no audio
 * is rendered twice. [onHandoff] is what performs it — the service moves the
 * MediaSession, audio focus, its listeners and its bookkeeping onto the incoming
 * player.
 *
 * It fires halfway through the blend — [HANDOFF_AT] — where the equal-power
 * curve makes the two tracks equally loud and the incoming one takes over. The
 * queue index, the metadata, the notification and the UI flip to the incoming
 * song there: not at its first, barely audible note, and not trailing the song
 * on its way out. Before it the incoming player is a silent-then-rising
 * shadow of the session; after it [outgoing] is the idle player, still audible,
 * being faded out.
 *
 * ## Curve
 *
 * `sin`/`cos` rather than the old `sqrt`: `sin²+cos²=1` exactly, so two tracks
 * fading past each other hold constant *power* the whole way through and the
 * transition has no dip in the middle. That is the standard crossfade law, and
 * it is what makes a long crossfade sound like a blend instead of a dip.
 */
@UnstableApi
class CrossfadeController(
    private val scope: CoroutineScope,
    /** The player backing the session right now. Moves at every [onHandoff]. */
    private val active: () -> ExoPlayer,
    /** The idle player, which the next transition will load the incoming track onto. */
    private val standby: () -> ExoPlayer,
    /**
     * Moves the session onto the player that has just started the incoming
     * track: the MediaSession's player, audio focus, the service's listeners and
     * everything it books against a track change.
     *
     * Called once per transition, halfway through the blend. After it returns, [active] must answer `incoming` and [standby]
     * must answer `outgoing` — this class re-reads neither during a transition,
     * but everything else in the service does.
     *
     * `late`: the outgoing player already ran on into the incoming track, so
     * the service's own listener has booked that track change (the natural
     * advance); the handoff moves the session without booking it again.
     */
    private val onHandoff: (outgoing: ExoPlayer, incoming: ExoPlayer, late: Boolean) -> Unit,
    /**
     * Stored Automix analysis for a media item, or an empty [TrackAnalysis]
     * when there is none yet. This is the seam Phase 1's DSP analyzer plugs
     * into: until analysis finishes, a track reads as "no evidence", which
     * [planTransition] answers with the same fixed-length crossfade this
     * class always ran before Automix existed.
     */
    private val analysisFor: (MediaItem) -> TrackAnalysis = { TrackAnalysis() },
    /**
     * Queues background analysis for a media item that will soon need it.
     * Cheap to call on every tick: a track already analysed, already in
     * flight, or not yet fully cached is a no-op.
     *
     * Takes the item's duration in milliseconds, or 0 when Media3 hasn't loaded
     * that far ahead yet. The analyzer needs it to tell one rendition of a
     * recording from a differently-cut one before reusing an analysis across
     * them, and this class is the only place that already knows it.
     */
    private val requestAnalysis: (MediaItem, Long) -> Unit = { _, _ -> },
    /**
     * The low-pass and high-pass riding each side of a transition. This is what
     * makes a plan's
     * [com.music.bitchord.playback.smart.TransitionPlan.transitionStyle] audible
     * rather than advisory: see [rideFilters]. Defaults to
     * [TransitionFilters.None], which renders every style as the plain
     * equal-power blend this class ran before.
     */
    private val filters: TransitionFilters = TransitionFilters.None,
    /**
     * Whether a decode and inference for a media item is running right now.
     * Only feeds the stats line — nothing about a transition waits on it.
     */
    private val analysisRunningFor: (MediaItem) -> Boolean = { false },
    /**
     * Whether a media item's result is a head-only one still waiting on the
     * whole-track pass (which may be waiting on bytes, not running).
     */
    private val analysisProvisionalFor: (MediaItem) -> Boolean = { false },
    /**
     * Whether the service rejects a media item it advanced to on its own
     * (strict mode: a blocked track), posting a skip on that player. A late
     * handoff onto the standby would leave that skip acting on a player that
     * is no longer the session.
     */
    private val rejectsAdvance: (MediaItem) -> Boolean = { false },
    /**
     * The track about to be loaded onto the standby player, announced at the
     * moment [begin] arms rather than at the handoff.
     *
     * The timing is the entire point. Anything keyed to the *incoming* track
     * that lives on the standby player's audio path has to be set before that
     * player renders a frame, and the handoff happens after the incoming track
     * is already audible. Loudness normalization is the case that motivated
     * it: the standby's processor has to be told which song it is about to
     * level, or it spends the first half of the blend applying the outgoing
     * track's gain to the incoming one.
     *
     * Also given the media id of whatever follows the incoming track on the
     * standby's queue, so that player's per-track state can follow it across
     * a later gapless boundary without waiting on the service.
     */
    private val onArmIncoming: (MediaItem, String?) -> Unit = { _, _ -> },
    /** The armed incoming item, only when AutoMix owns the overlap. */
    private val onArmAutoMixIncoming: (MediaItem) -> Unit = {},
    /**
     * A smooth headroom trim for both players while two tracks overlap:
     * `1 / sqrt(incomingGain + outgoingGain)`, 1 otherwise.
     *
     * Equal-power gains sum to more than 1 — up to 1.41 at the midpoint — so
     * two loud masters peaking together pass full scale in the platform mixer
     * and are hard-clipped into a crackle. The trim holds that to 1.19 at a
     * cost of at most 1.5 dB mid-blend. A gain rather than a limiter on
     * purpose — see [LoudnessProcessor].
     */
    private val onBlendHeadroom: (Float) -> Unit = {},
    /**
     * True while the service is mid-swap between two versions/cuts of the
     * current track. That swap fades across the same active/standby pair
     * this controller does, so the two must never run at once — arming a
     * transition here would tear the standby player away from the version
     * swap that already owns it, and the other direction is guarded
     * symmetrically where the swap starts. Checked once at the top of
     * [considerAutoTransition] rather than the pieces inside it, since
     * [Phase.IDLE] is the only phase that can still be preempted for free.
     */
    private val versionSwapActive: () -> Boolean = { false },
    /** Invoked after [finish] has completed cleanup and returned to IDLE. */
    private val onSettled: () -> Unit = {},
    /**
     * A three-band waveform of a stretch of a media item — its duration in ms,
     * then the span in seconds and how many bins — for the mix popup, or null
     * when its audio cannot be read. Blocking; called off the main thread.
     */
    private val mixWaveform: (MediaItem, Long, Double, Double, Int) -> MixWaveform.Bands? = { _, _, _, _, _ -> null },
    /** A player's [LoopMixPort], read through its sink's role; null where there is none. */
    private val loopPortOf: (ExoPlayer) -> LoopMixPort? = { null },
    /**
     * Stereo audio of a track for a loop mix deck: (item, duration ms, from s,
     * to s, rate, planned on). The last is the [TrackAnalysis.measuredOn] of
     * the analysis the loop was planned from, so the deck is cut from that copy
     * or not at all. Blocking.
     */
    private val loopRegion: (MediaItem, Long, Double, Double, Int, String?) -> LoopRegion? =
        { _, _, _, _, _, _ -> null },
    /** A track's synced lyrics, for vouching a loop instrumental; null when it has none. */
    private val syncedLines: suspend (MediaItem, Long) -> List<LyricLine>? = { _, _ -> null },
    /** The loudness-normalisation gain a track plays at, so the incoming deck is levelled like its player. */
    private val loudnessGain: (String) -> Float = { 1f },
    /**
     * The session's playhead moved on purpose during a loop mix: a loop wrap
     * (true) or a re-anchor (false). For a wrap, [fromMs] is the position heard
     * just before it; otherwise -1.
     */
    private val onMixPositionJump: (wrapped: Boolean, fromMs: Long) -> Unit = { _, _ -> },
) {

    private enum class Phase {
        /** Nothing in flight; watching for the next transition. */
        IDLE,

        /**
         * The standby player is loading the incoming track and buffering to its
         * cue point. Silent, and nothing has been committed: abandoning here
         * costs only the standby's decoder.
         */
        ARMING,

        /** Incoming track rising on one player, outgoing falling on the other. */
        FADING,

        /**
         * The sleep timer is due at this track's end: the outgoing track is
         * being faded to silence on its own, over the same span an ordinary
         * transition would have used, but nothing is being loaded to follow
         * it. See [beginSleepFadeOut].
         */
        SLEEP_FADE,

        /** Something interrupted the fade; the outgoing track is being ramped away. */
        BAILING,

        /** A loop mix's decks are being built, or are built and waiting for the outgoing song's loop start. */
        LOOP_ARMING,

        /** The loop mix is playing out of the outgoing sink; the incoming player takes over at its end. */
        LOOP_RUNNING,
    }

    private var phase = Phase.IDLE

    /**
     * The player the session was on when this transition began — the one whose
     * track is being left. Held explicitly rather than re-read through
     * [standby], because [onHandoff] moves it out from under that name halfway
     * through the fade and the ramp has to keep driving the same two players it
     * started with.
     */
    private var outgoing: ExoPlayer? = null

    /** The player carrying the track arriving. Becomes the session at [onHandoff]. */
    private var incoming: ExoPlayer? = null

    /**
     * Whether [onHandoff] has run for the transition in flight, which is what
     * decides who owns what if it has to be unwound: before it, [outgoing] is
     * the session and [incoming] is a silent scratch player; after it, they have
     * traded places.
     */
    private var handedOff = false

    /**
     * The furthest [driveFade] has got this blend. An unheld outgoing player
     * runs on into the next item at its end, and from then its duration and
     * position describe that item, so the end-driven term could drop the
     * progress and the incoming fader with it; the blend only moves forward.
     */
    private var fadePeak = 0f

    /**
     * How many items the queue held when the standby was loaded with a copy of
     * it. AutoPlay appending mid-transition is explicitly allowed, so the
     * difference is reconciled onto the standby before the swap rather than
     * being allowed to lose the appended tracks — see [reconcileQueue].
     */
    private var queuedItemCount = 0

    /**
     * The outgoing player, while it is held at the end of its own track — see
     * [holdAtEnd]. Null when nothing is held.
     */
    private var heldAtEnd: ExoPlayer? = null

    /**
     * Set by an idle tick that found a transition coming for the playing
     * track — see [holdAhead]. A tick that leaves it false lets go of any hold.
     */
    private var holdWanted = false

    /**
     * The outgoing track's queue index when the transition armed. A player
     * that could not be held moves off it at its end, onto the very song
     * fading in — see [ranOn].
     */
    private var outgoingItemIndex = C.INDEX_UNSET

    /** Which player this class's own listener is currently attached to. */
    private var listeningTo: ExoPlayer? = null
    private var tickerJob: Job? = null

    /** Length of the transition in flight, in ms. Fixed when it begins. */
    private var fadeMs = 0L

    /**
     * Where the fade window ends, in the session player's position ms.
     * Standard mode sets this to the track's own duration, which is what
     * [driveArming] always compared against before Automix existed; a
     * Automix plan can set it earlier, at an analyzed mix-out anchor, so
     * [driveArming] watches this field rather than re-deriving the fade point
     * from [ExoPlayer.getDuration] on every tick.
     */
    private var fadeEndMs = 0L

    /**
     * Which setting armed the fade in flight, so [driveFade] knows which one
     * being switched off mid-blend means "stop now" rather than misreading the
     * other mode's control as the fade having been turned off. Automix
     * doesn't need [AppSettings.crossfadeSeconds] to be above zero at all —
     * see [considerSmartTransition] — so treating that as still-zero as a
     * reason to cut a Automix short would end every one of them on its
     * first tick.
     */
    private var smartFadeActive = false

    /**
     * Where the incoming track is cued when the lap hands the queue over, in
     * its own timeline ms. Standard fades always leave this at 0 — a plain
     * track change starts from the top — and only a Automix plan sets it
     * to an analyzed mix-in point instead.
     */
    private var incomingCueTimeMs: Long = 0L

    /**
     * How much of [fadeMs], at its start, plays over the incoming track's
     * lead-in silence ([TransitionPlan.coveredLeadInSeconds]). The incoming
     * player starts at the cue so it is sounding by then, but nothing fades
     * yet: the outgoing track stays at full level, and the fade itself, its
     * faders, handoff and drawn overlap, runs over [audibleFadeMs] from
     * [audibleCueMs]. Zero for every other plan.
     */
    private var coveredLeadInMs: Long = 0L
    private val audibleFadeMs: Long get() = FadeSpan.audible(fadeMs, incomingCueTimeMs, coveredLeadInMs).first
    private val audibleCueMs: Long get() = FadeSpan.audible(fadeMs, incomingCueTimeMs, coveredLeadInMs).second

    /**
     * The tempo-stretch ratio applied to the incoming track for the
     * transition, stacked on top of whatever [AppSettings.playbackSpeed] the
     * listener already has set — 1.0 is a no-op. This is what actually
     * beatmatches a BEATMATCHED-tier plan: without it, the two tracks blend
     * at their own unrelated tempi and the result is a crossfade with
     * smarter timing, not a beatmatch.
     */
    private var incomingPlaybackRate: Double = 1.0

    /**
     * Advanced Automix: the speed-up the outgoing track is brought up to before
     * the blend, when it is the slower of the pair — see [rampOutgoing]. 1.0
     * otherwise, and always 1.0 classically.
     */
    private var outgoingPlaybackRate: Double = 1.0

    /** How much faster the incoming timeline runs than the outgoing one through the blend. */
    private val mediaRatio: Double get() = incomingPlaybackRate / outgoingPlaybackRate

    /** The outgoing speed-up ramp: steps in all, one beat of outgoing media each, from [rampStartMs]. */
    private var rampSteps = 0
    private var rampStepMs = 0L
    private var rampStartMs = 0L
    private var rampStep = 0

    /**
     * The style-specific half of the plan in flight — everything [rideFilters]
     * needs and nothing else. Fixed when the transition begins, because a plan
     * is recomputed every tick and a bass swap that moved to a different beat
     * halfway through the blend would be heard as the low end flapping.
     */
    private var render = Render()

    /** The Automix plan the transition in flight was armed from, for the mix popup; null for a standard fade. */
    private var planInFlight: TransitionPlan? = null

    /** The last reason logged for the seek bar's Automix marker showing or not, so it logs on change. */
    private var lastMarkerVerdict = ""

    /** Decoding the mix popup's waveforms for the blend in flight. */
    private var mixViewJob: Job? = null

    /**
     * The style fields of a [com.music.bitchord.playback.smart.TransitionPlan],
     * separated out so the standard (non-Smart) path can pass defaults without
     * constructing a plan it never made.
     *
     * Every fraction the ride reads is resolved here, once per transition,
     * rather than on each 30ms fade tick. With [advanced] off they come out as
     * the classic constants; with it on and a trusted grid, each is moved onto
     * the nearest beat or bar of the overlap, so the bass swap, the filters
     * opening and the echo all land where a DJ would put them.
     */
    private class Render(
        val style: TransitionStyle = TransitionStyle.EQUAL_POWER,
        val bassSwap: Boolean = false,
        bassSwapFraction: Double = 0.7,
        val filterSweep: Double = 0.0,
        val filterVariant: FilterTransitionVariant = FilterTransitionVariant.SWEEP,
        val vocalOverlap: Double = 0.0,
        /** Advanced Automix: DJ fader curves, moves on the beat, phase lock, tempo ease-back. */
        val advanced: Boolean = false,
        /** The overlap's length in outgoing beats; 0 when the grid is not trusted. */
        beats: Double = 0.0,
        lockPhase: Boolean = false,
        /** The plan's echo time; 0 for no echo out. */
        echoSeconds: Double = 0.0,
    ) {
        private val grid = if (advanced && beats >= 2.0) beats else 0.0
        val clash = vocalOverlap.coerceIn(0.0, 1.0)

        /** Echo the outgoing track out rather than fading or filtering it away. Needs the grid it repeats on. */
        val echo = grid > 0 && echoSeconds > 0.0
        val echoSecondsF = echoSeconds.toFloat()

        /** How long the repeats ring after the dry signal goes, in ms. */
        val echoTailMs = (echoTailSeconds(echoSeconds) * 1000).toFloat()

        /** Hold the two beats in phase by nudging the incoming track's speed. */
        val phaseLock = advanced && lockPhase

        val swapAt = onBeat(bassSwapFraction.coerceIn(0.05, 0.95))

        /** The low end changes hands over half a beat that ends on [swapAt]; classically, centred on it. */
        val swapWidth = if (grid > 0) SWAP_BEATS / grid else 2 * BASS_SWAP_WIDTH
        val swapFrom = if (grid > 0) swapAt - swapWidth else swapAt - BASS_SWAP_WIDTH
        val entryOpenBy = onBar(
            when (filterVariant) {
                FilterTransitionVariant.SWEEP -> ENTRY_OPEN_BY
                FilterTransitionVariant.BASS_HANDOFF -> 0.38
                FilterTransitionVariant.ECHO_RIDE -> 0.52
            },
        )
        val vocalEntryOpenBy = onBar(entryOpenBy + (VOCAL_SAFE_ENTRY_OPEN_BY - entryOpenBy) * clash)
        val blendEntryOpenBy = onBar(BLEND_ENTRY_OPEN_BY + (BLEND_ENTRY_CLASH_OPEN_BY - BLEND_ENTRY_OPEN_BY) * clash)
        val blendExitFrom = onBar(BLEND_EXIT_FROM + (BLEND_EXIT_CLASH_FROM - BLEND_EXIT_FROM) * clash)
        val filterSwapAt = onBar(
            when (filterVariant) {
                FilterTransitionVariant.SWEEP -> FILTER_BASS_SWAP_AT
                FilterTransitionVariant.BASS_HANDOFF -> 0.43
                FilterTransitionVariant.ECHO_RIDE -> 0.58
            },
        )
        val filterSwapAtF = filterSwapAt.toFloat()


        /**
         * Where the dry outgoing signal is killed and only its echo goes on:
         * the filter ride's bass handover. The send opens
         * across the beat before it, so what repeats is that one beat — the
         * DJ move of hitting echo on the last beat and pulling the fader.
         */
        val echoAt = onBar(FILTER_ECHO_AT)
        val echoFrom = if (grid > 0) echoAt - 1.0 / grid else echoAt
        val echoKill = if (grid > 0) ECHO_KILL_BEATS / grid else 0.0

        /**
         * How much of the DJ fader curve a blend keeps: all of it for two tracks
         * that don't sing over each other, none — plain equal power — for a
         * head-on vocal collision, where both faders up would only be louder.
         */
        val holdFaders = (1.0 - clash).toFloat()
        val swapAtF = swapAt.toFloat()

        /**
         * Where a held outgoing fader starts to fall: no later than the
         * midpoint, and at least a bar before the end, so no fall is ever
         * steeper than one bar. A fader held at full to the swap and then
         * dropped in the beats left was heard as the song cutting out.
         */
        val fallFrom = minOf(swapAtF, 0.5f, if (grid > 0) (1.0 - 4.0 / grid).toFloat() else 0.5f)
            .coerceAtLeast(0f)

        /**
         * Where the session moves to the incoming track. Advanced: when it
         * actually takes over — the bass swap in a blend.
         */
        val handoffAt = when {
            !advanced -> HANDOFF_AT
            style == TransitionStyle.DJ_BLEND && bassSwap -> swapAtF
            style == TransitionStyle.DJ_FILTER && filterVariant == FilterTransitionVariant.BASS_HANDOFF -> filterSwapAtF
            else -> HANDOFF_AT
        }

        private fun onBeat(fraction: Double): Double =
            if (grid > 0) (round(fraction * grid) / grid).coerceIn(1.0 / grid, 1.0 - 1.0 / grid) else fraction

        private fun onBar(fraction: Double): Double =
            if (grid >= 8.0) {
                (round(fraction * grid / 4.0) * 4.0 / grid).coerceIn(4.0 / grid, 1.0 - 4.0 / grid)
            } else {
                onBeat(fraction)
            }
    }

    private var fadeStartedAt = 0L

    /**
     * Both tracks' analyses as the blend began, for the beat the scrubber
     * glows on — see [publishBlend]. Fixed at the start, like [render], so a
     * refining pass landing mid-blend cannot move the grid under the glow.
     */
    private var outgoingAnalysis = TrackAnalysis()
    private var incomingAnalysis = TrackAnalysis()
    private var bailStartedAt = 0L
    private var armDeadline = 0L

    /** How long an attached loop mix has gone without a usable outgoing clock; see [LoopClockWait]. */
    private val loopClock = LoopClockWait()

    /** Length of the fade-out driven by [Phase.SLEEP_FADE], in ms. Fixed when it begins. */
    private var sleepFadeMs = 0L

    /**
     * Where the outgoing track was when [beginSleepFadeOut] started, in its
     * own position ms. Progress is measured from here rather than off a
     * clock, for the same reason [driveFade] measures off the incoming
     * track's position: a pause should park the fade-out where it stands,
     * not keep counting down underneath a silent, stopped player.
     */
    private var sleepFadeStartPositionMs = 0L

    /**
     * The outgoing track's own volume when [beginSleepFadeOut] started, so a
     * fade-out that begins mid-ramp (rare, but a plan can be replanned right up
     * to the moment it arms) scales from where the volume actually is rather
     * than assuming it started at full.
     */
    private var sleepFadeStartGain = 1f

    /**
     * When the last transition finished, from [SystemClock.elapsedRealtime], or
     * zero while none has this session.
     *
     * Read through [msSinceTransition] by callers that have to stay off the
     * session player for a moment *after* a blend as well as during one.
     */
    private var settledAt = 0L

    /**
     * Gain the outgoing track was at when the fade was interrupted, so the ramp
     * out starts from where it actually is rather than from full volume.
     */
    private var bailFromGain = 0f

    /** Dedupes the per-tick plan log down to one line per distinct verdict. */
    private var lastPlanVerdict = ""

    // ---- Phase lock (Advanced Automix) --------------------------------------

    /** When the speed nudge in flight ends, from [SystemClock.elapsedRealtime]; 0 when none is. */
    private var nudgeUntil = 0L

    /** No phase is measured before this: the players are settling after a start or a nudge. */
    private var lockQuietUntil = 0L

    /** Phase errors, in incoming seconds, gathered until there are enough to take a median of. */
    private val lockErrors = DoubleArray(LOCK_SAMPLES)
    private var lockCount = 0

    /** [beatAt]'s answer — seconds past the last beat, and that beat's length — without allocating. */
    private val beatScratch = DoubleArray(2)

    /** Where each side of the blend really is between the player's own reports — see [PositionClock]. */
    private val outClock = PositionClock()
    private val inClock = PositionClock()

    /**
     * A player's position between the moments it actually reports one.
     *
     * Media3 1.11 schedules its playback loop dynamically: while the output
     * buffer is full it sleeps, and [ExoPlayer.getCurrentPosition] only moves
     * when it wakes — measured here at about every 280ms, a step at a time.
     * Everything a blend times off a position was reading those steps: the
     * faders and filters moved in lurches, the scrubber's beat anchor jumped by
     * up to a beat, and the phase lock compared two players whose last reports
     * were a quarter of a second apart in age, on a 320ms beat — noise it then
     * dutifully "corrected".
     *
     * So each new report is taken as having landed halfway through the tick it
     * was seen in, and moved on from there at the player's own speed until the
     * next one. One subtraction and one multiply per read, and no need to turn
     * the scheduling — and the battery it saves — off.
     */
    private class PositionClock {
        private var player: ExoPlayer? = null
        private var reported = 0L
        private var seenAt = 0L

        fun reset() {
            player = null
        }

        /** [p]'s position now, in ms. */
        fun read(p: ExoPlayer): Double {
            val now = System.nanoTime()
            val position = p.currentPosition
            if (p !== player || position != reported) {
                seenAt = if (p === player) now - HALF_TICK_NANOS else now
                player = p
                reported = position
            }
            if (!p.isPlaying) return position.toDouble()
            val since = (now - seenAt).coerceIn(0L, MAX_EXTRAPOLATION_NANOS)
            return position + since / 1e6 * p.playbackParameters.speed
        }
    }

    /** [player]'s position through whichever clock follows its side of the blend. */
    private fun positionMs(player: ExoPlayer): Double =
        if (player === incoming) inClock.read(player) else outClock.read(player)

    // ---- Tempo ease-back (Advanced Automix) --------------------------------

    /** The player still coming off a beatmatch stretch after its blend finished, or null. */
    private var easing: ExoPlayer? = null
    private var easeRate = 1.0
    private var easeStep = 0.0
    private var easeStepMs = 0L
    private var easeNextAtMs = 0L
    private var easeItemIndex = 0
    private var softSpeedJob: Job? = null

    /**
     * True while a transition is armed or running.
     *
     * For callers about to do something that would otherwise fight this class
     * for the session player mid-blend — [PlaybackService]'s quality upgrade is
     * the one that does, since `replaceMediaItem` tears the current source down
     * and rebuilds it. Doing that to either player mid-transition breaks the
     * blend rather than merely delaying it, so such a caller should wait for
     * this to clear rather than proceed anyway.
     */
    fun isTransitioning(): Boolean = phase != Phase.IDLE

    /** Applies the listener's speed without exposing AudioTrack's parameter-change click. */
    fun applyPlaybackSpeed(speed: Float) {
        if (isTransitioning()) return
        // User-controlled speed must track the slider immediately. A previous
        // gain-notch wrapper restarted for every slider emission and sounded
        // like repeated stalls while dragging.
        for (player in listOf(active(), standby()).distinct()) {
            player.setPlaybackSpeed(speed)
        }
    }

    /**
     * How long since the last transition finished, or null while none has.
     *
     * For the same caller as [isTransitioning], which needs a little more than
     * that flag can give it. The flag clears on the tick the blend completes,
     * so a source torn down and rebuilt the moment it clears puts its break in
     * the audio a few hundred milliseconds after the incoming track finally
     * stood alone — not a broken blend, but heard as one. A caller that wants
     * the transition to have been *over* for a while, rather than merely to
     * have ended, waits this out too.
     *
     * Says nothing about a transition still in flight — it reports whatever the
     * one before it left behind — so [isTransitioning] stays the first question
     * to ask.
     */
    fun msSinceTransition(): Long? =
        settledAt.takeIf { it != 0L }?.let { SystemClock.elapsedRealtime() - it }

    private var visualGeneration: Long? = null
    private var visualQueue: List<MediaItem> = emptyList()
    private var visualCurrentIndex = C.INDEX_UNSET
    private val visualDeckErrors = object : Player.Listener {
        override fun onPlayerError(error: PlaybackException) = cancelAutoMixVisual()
    }

    fun cancelAutoMixVisual() = AutoMixVisualFeed.cancel(visualGeneration)

    /**
     * Playback was stopped: whatever transition is in flight is dropped, a
     * loop mix's deck build included, without the recovery seek a bail would
     * otherwise make. Media3 can be idle with playWhenReady still true after a
     * stop, and a build that returned then would pass the arming checks and
     * prepare the standby on a stopped session.
     */
    fun onStopped() = bail(recover = false)

    /**
     * Automix switched off: its artwork reveal, its seek-bar marker and the
     * mix popup's preview all go now. Paused, the ticker stops at once and
     * nothing would clear them; playing, the plain crossfade path never
     * publishes a smart window to replace the marker.
     */
    /**
     * Automix was switched on. A paused session with it off lets the ticker
     * stop, so nothing would plan the seek-bar marker until playback resumed
     * or the popup opened: the ticker is started again (its paused-polling
     * cap applies as before).
     */
    fun onAutomixEnabled() = ensureTicker()

    fun onAutomixDisabled() {
        cancelAutoMixVisual()
        AppSettings.smartTransitionWindow.value = null
        lastSmartPlan = null
        AppSettings.smartMixPreview.value = null
        mixPreviewIds = null
        mixPreviewKey = ""
    }

    private fun armAutoMixVisual(out: ExoPlayer, into: ExoPlayer, nextIndex: Int, items: List<MediaItem>) {
        fun trackAt(index: Int): AutoMixVisualTrack? {
            val item = items.getOrNull(index) ?: return null
            val entryId = item.queueEntryId
            val ordinal = (0 until index).count {
                val prior = items[it]
                prior.mediaId == item.mediaId && prior.queueEntryId == entryId
            }
            return AutoMixVisualTrack(
                QueueEntryIdentity(item.mediaId, entryId, ordinal),
                index,
                item.mediaMetadata.artworkUri?.toString(),
            )
        }
        val from = trackAt(out.currentMediaItemIndex) ?: return
        val to = trackAt(nextIndex) ?: return
        visualQueue = items
        visualCurrentIndex = from.armedIndex
        visualGeneration = AutoMixVisualFeed.arm(from, to)
        out.addListener(visualDeckErrors)
        into.addListener(visualDeckErrors)
    }

    private fun clearAutoMixVisual() {
        if (visualGeneration == null) return
        cancelAutoMixVisual()
        outgoing?.removeListener(visualDeckErrors)
        incoming?.removeListener(visualDeckErrors)
        visualGeneration = null
        visualQueue = emptyList()
        visualCurrentIndex = C.INDEX_UNSET
    }

    /** The same queue entry, playing the same stream or file: a download can replace an entry's stream in place. */
    private fun samePlayableEntry(expected: MediaItem, actual: MediaItem): Boolean =
        sameQueueEntry(expected, actual) && expected.localConfiguration == actual.localConfiguration

    /** The same queue entry, not just the same song: a song can be queued twice. */
    private fun sameQueueEntry(expected: MediaItem, actual: MediaItem?): Boolean =
        actual != null && expected.mediaId == actual.mediaId && expected.queueEntryId == actual.queueEntryId

    // MediaMetadata.equals does not compare the contents of extras.
    private fun sameVisualQueueItem(expected: MediaItem, actual: MediaItem?): Boolean =
        actual != null && expected == actual && expected.queueEntryId == actual.queueEntryId &&
            expected.queueTier == actual.queueTier

    /**
     * Raw playlist mutations can bypass the session wrapper. Allow the controller's pure
     * append reconciliation and the service's post-handoff history trim/rotation, but
     * not a replaced or reordered snapshot. Accepted user edits use the intent hook.
     */
    fun checkAutoMixVisualTimeline(player: ExoPlayer) {
        val visual = AutoMixVisualFeed.pending(visualGeneration) ?: return
        val index = player.currentMediaItemIndex
        val trim = visualCurrentIndex - index
        val retained = visualQueue.size - trim
        if (index !in 0 until player.mediaItemCount || trim < 0 || (!handedOff && trim != 0) ||
            retained > player.mediaItemCount || (0 until retained).any {
                !sameVisualQueueItem(visualQueue[it + trim], player.getMediaItemAt(it))
            } || (!handedOff && player.nextMediaItemIndex != visual.incoming.armedIndex)
        ) {
            cancelAutoMixVisual()
        } else {
            visualQueue = (0 until player.mediaItemCount).map(player::getMediaItemAt)
            visualCurrentIndex = index
        }
    }

    /**
     * The session's queue was edited. Paused, the ticker that plans the seek
     * bar's Automix marker stops after [PAUSED_MARKER_TICKS], so an edit that
     * removed the next track would leave the marker describing a transition
     * into it until play: the marker is re-planned now instead.
     */
    fun onQueueChanged(player: ExoPlayer) {
        checkAutoMixVisualTimeline(player)
        checkLoopAgainstQueue()
        replanPausedMarker(player)
    }

    /**
     * A loop mix armed (or running, before the handoff) for a next entry the
     * edit just moved: stopped now, in the same callback, rather than on the
     * next tick, by which time the outgoing sink could have started the
     * removed track's deck. The same verdicts the ticks reach; an append that
     * leaves the armed entry next changes nothing.
     */
    private fun checkLoopAgainstQueue() {
        val session = loopSession ?: return
        val out = outgoing ?: return
        val into = incoming ?: return
        when (LoopNextEntry.onQueueEdit(phase == Phase.LOOP_RUNNING, session.outPort.tookOver, handedOff, nextStillArmed(out, into))) {
            LoopNextEntry.EditVerdict.KEEP -> Unit
            LoopNextEntry.EditVerdict.DISARM -> loopBail("the queue changed the armed next track", settle = false)
            LoopNextEntry.EditVerdict.SETTLE -> loopBail("the next entry changed", settle = true)
        }
    }

    /**
     * Plans the seek bar's Automix marker again on the next tick, for a paused,
     * idle [player] whose pair just changed — a queue edit, or a skip to
     * another track. The paused ticker may have stopped, and even running it
     * waits out [PAUSED_MARKER_STEP_MS] since its last plan.
     */
    private fun replanPausedMarker(player: ExoPlayer) {
        if (phase != Phase.IDLE || player.isPlaying || !AppSettings.smartFadeEnabled.value) return
        pausedMarkerAt = 0L
        ensureTicker()
    }

    private val listener = object : Player.Listener {
        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int,
        ) {
            // The listener moving the playhead is something no half-finished
            // crossfade should survive. Nothing this class does registers here
            // any more: the handoff is a role swap, not a seek.
            if (reason == Player.DISCONTINUITY_REASON_SEEK) bail(recover = false)
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            when (reason) {
                // Something replaced the queue out from under the fade — a new
                // album, a new search result — so the tail still playing is a
                // leftover of a session that no longer exists. Note that this
                // does *not* fire when AutoPlay appends to the end, since the
                // playing item doesn't change: extending the queue mid-fade is
                // harmless and shouldn't cost the listener the blend.
                Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED -> bail(recover = false)
                Player.MEDIA_ITEM_TRANSITION_REASON_SEEK -> bail(recover = false)
                Player.MEDIA_ITEM_TRANSITION_REASON_AUTO -> {
                    cancelAutoMixVisual()
                    ranOutBeforeHandoff()
                }
                Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT -> cancelAutoMixVisual()
            }
            // Paused, a skip to another track leaves the marker planned for the
            // old pair until play: no isPlaying change restarts the ticker.
            listeningTo?.let { replanPausedMarker(it) }
        }

        override fun onPlayerError(error: PlaybackException) = bail()

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            // A non-idle phase still needs ticks after a pause: the outgoing
            // and incoming playWhenReady flags are mirrored there, and stopping
            // the ticker mid-blend would let the other half carry on alone.
            // A pause also gets a few slow ticks for the seek bar's marker —
            // see [ensureTicker].
            ensureTicker()
        }

        // The session reached the end of a track [holdAtEnd] is holding, before
        // the handoff took it off that track. Only ever a late handoff, or a
        // transition that was held for ahead of arming and never started;
        // either way the hold must not leave the listener paused at the end of
        // a song.
        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            if (playWhenReady || reason != Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM) return
            val held = heldAtEnd ?: return
            if (held !== listeningTo) return
            val into = incoming
            if (phase == Phase.FADING && !handedOff && into != null) {
                // The blend is running and the incoming track is already
                // playing under it: this is just the handoff, a little late.
                // A queue edit that took the incoming track away bails it, and
                // the queue moves on below.
                if (handOff(held, into)) return
            }
            // No blend to hand to. Let the queue move on as it would have.
            releaseHold()
            if (phase == Phase.ARMING) bail()
            held.play()
        }
    }

    /**
     * The session player ran off the end of its track, unheld, before the
     * handoff took it off that track — so it is now playing the song this
     * transition was bringing in, from its first note, on the outgoing side.
     *
     * Still arming, that copy is simply the next track arriving the plain
     * way, but on a sink the arming ride had left low-passed for the blend,
     * and [driveArming] would go on to wait for the *new* song to reach the
     * old one's mix-out point and blend it into itself. So the transition is
     * dropped and the queue moves on as it would have. Mid-blend, the incoming
     * player already has the song at its cue: that is the handoff, late, and
     * the copy on the outgoing side is silenced as [ranOn] does.
     */
    private fun ranOutBeforeHandoff() {
        if (handedOff) return
        when (phase) {
            Phase.ARMING, Phase.LOOP_ARMING, Phase.LOOP_RUNNING -> bail()
            Phase.FADING -> {
                val out = outgoing ?: return bail()
                val into = incoming ?: return bail()
                if (!HandoffBookkeeping.lateHandoffAllowed(
                        standbyFailed = into.playerError != null,
                        standbyIdle = into.playbackState == Player.STATE_IDLE,
                        advancedPlayerPlaying = out.playWhenReady,
                        advanceRejected = out.currentMediaItem?.let(rejectsAdvance) == true,
                    )
                ) {
                    // The advance the outgoing player made stands: bail() puts it
                    // back to full volume and ramps the standby away.
                    TrackLog.d(TAG, "outgoing ran on into the next track; keeping that advance, not a standby that can't take it")
                    return bail()
                }
                TrackLog.d(TAG, "outgoing ran on into the next track before the handoff")
                out.volume = 0f
                handOff(out, into, late = true)
            }
            else -> Unit
        }
    }

    /**
     * Keeps [listener] on whichever player is the session.
     *
     * It has to move rather than sit on both: arming loads a whole queue onto
     * the standby, which Media3 reports as the playlist changing, and a listener
     * attached there would read that as the queue being replaced out from under
     * the very transition it is setting up.
     */
    private fun listenTo(target: ExoPlayer) {
        if (listeningTo === target) return
        listeningTo?.removeListener(listener)
        target.addListener(listener)
        listeningTo = target
    }

    fun start() {
        listenTo(active())
        ensureTicker()
        // A paused session's ticker stops after a while; the mix popup opening
        // then needs it back to plan what the popup shows.
        if (mixViewWatch == null) {
            mixViewWatch = scope.launch {
                AppSettings.mixViewOpen.collect { open -> if (open) ensureTicker() }
            }
        }
    }

    private var mixViewWatch: Job? = null

    /**
     * Re-points the controller at the session player after the service swapped
     * the two roles itself — a version swap or a quality-upgrade fade. Without
     * this the listener stays on the demoted player, and the next arm loads a
     * queue under a listener that reads it as the queue being replaced.
     */
    fun rebind() {
        listenTo(active())
        ensureTicker()
    }

    /**
     * The ticker is only worth running while one of the players is producing
     * audio, or a transition is in flight. An idle, paused session was still
     * waking four times a second to rediscover that there was nothing to do.
     *
     * Paused and idle, it slows to [PAUSED_MARKER_STEP_MS] for a little while
     * so the seek bar's Automix marker can be planned for the paused track
     * (see [refreshMarkerWhilePaused]), then stops until playback resumes.
     */
    private fun ensureTicker() {
        if (tickerJob?.isActive == true) return
        tickerJob = scope.launch {
            var pausedTicks = 0
            while (isActive) {
                tick()
                val pausedIdle = phase == Phase.IDLE && !active().isPlaying
                if (pausedIdle) {
                    // Kept going while the mix popup is open: it reads each new plan.
                    if (!AppSettings.smartFadeEnabled.value) break
                    if (++pausedTicks > PAUSED_MARKER_TICKS && !AppSettings.mixViewOpen.value) break
                } else {
                    pausedTicks = 0
                }
                delay(
                    if (pausedIdle) {
                        PAUSED_MARKER_STEP_MS
                    } else {
                        when (phase) {
                            Phase.IDLE -> IDLE_STEP_MS
                            Phase.ARMING -> ARM_STEP_MS
                            Phase.FADING -> FADE_STEP_MS
                            Phase.SLEEP_FADE -> FADE_STEP_MS
                            Phase.BAILING -> BAIL_STEP_MS
                            Phase.LOOP_ARMING -> ARM_STEP_MS
                            Phase.LOOP_RUNNING -> LOOP_STEP_MS
                        }
                    },
                )
            }
        }
    }

    fun release() {
        // First, so the teardown below cannot deliver an isPlaying change that
        // starts a replacement ticker on a controller that is being discarded.
        listeningTo?.removeListener(listener)
        listeningTo = null
        clearAutoMixVisual()
        tickerJob?.cancel()
        tickerJob = null
        mixViewWatch?.cancel()
        mixViewWatch = null
        loopBuildJob?.cancel()
        loopAlignJob?.cancel()
        loopSession?.let {
            it.outPort.disarm()
            it.inPort.disarm()
            // Now, not later: a sink still inside a block keeps the renderer
            // until that call returns (see [LoopMixRenderer.close]).
            it.renderer.close()
        }
        loopSession = null
        pendingCloses.forEach { it.close() }
        pendingCloses.clear()
        endEase(clickless = false)
        releaseHold()
        active().volume = 1f
        AppSettings.smartMixInProgress.value = false
        AppSettings.smartMixBlend.value = null
        clearMixView()
        AppSettings.smartMixPreview.value = null
        filters.open()
        filters.parkEchoes()
        onBlendHeadroom(1f)
    }

    // ---- Entry points -------------------------------------------------------

    /**
     * A skip the listener asked for: drop any blend in flight and get out of
     * the way.
     *
     * Crossfade is deliberately a property of tracks *running out*, not of
     * being changed. Blending a manual skip means the song just left behind
     * stays audible over the one that was asked for, which reads as the app
     * ignoring the button rather than as a transition — the point of pressing
     * next is usually to stop hearing the current track.
     *
     * Called before the skip is carried out, so the outgoing track is already on
     * its way down as the new one starts, and the listener's own seek lands on a
     * player this class has finished with.
     */
    fun onSkipRequested() {
        cancelAutoMixVisual()
        if (phase != Phase.IDLE) bail()
    }

    // ---- Ticker -------------------------------------------------------------

    private fun tick() {
        if (visualGeneration != null && !AppSettings.smartFadeEnabled.value) cancelAutoMixVisual()
        // A pause has to take the other player with it, or one half of the blend
        // carries on alone over a stopped one. Mirrored every tick rather than
        // handled as an event, so audio focus loss, the sleep timer and the
        // pause button all get the same treatment for free. Which player follows
        // which flips at the handoff, halfway through the blend: before it the
        // incoming track shadows the session, after it the outgoing tail does.
        if (phase == Phase.FADING || phase == Phase.BAILING) {
            if (handedOff) {
                outgoing?.playWhenReady = incoming?.playWhenReady ?: true
            } else {
                outgoing?.playWhenReady?.let { incoming?.playWhenReady = it }
            }
        }

        // Every tick, not only when a transition can be planned. This used to
        // live inside [considerSmartTransition], which needs an idle phase, a
        // playing player and a known duration — none of which hold during a
        // transition or during the re-buffer after a quality upgrade. The line
        // simply froze on the previous pair, so a track that had not been
        // analysed kept showing the *departing* track's "analysed" until
        // ticking resumed.
        publishAnalysisState()
        expireMixPreview()

        if (easing != null && phase == Phase.IDLE) driveEase()

        when (phase) {
            Phase.IDLE -> considerAutoTransition()
            Phase.ARMING -> driveArming()
            Phase.FADING -> driveFade()
            Phase.SLEEP_FADE -> driveSleepFade()
            Phase.BAILING -> driveBail()
            Phase.LOOP_ARMING -> driveLoopArming()
            Phase.LOOP_RUNNING -> driveLoopMix()
        }
    }

    /**
     * Arms a crossfade as the playing track runs out, and holds the track's
     * end for it ahead of that — see [holdAhead]. Whatever path through
     * [planAutoTransition] decides no transition is coming lets go of the
     * hold, which is free.
     */
    private fun considerAutoTransition() {
        val player = active()
        // Paused or buffering: the transition is no nearer, and a hold already
        // in place is still exactly as right as it was. The seek bar's marker
        // is the exception — see [refreshMarkerWhilePaused].
        if (!player.isPlaying) {
            refreshMarkerWhilePaused(player)
            return
        }
        holdWanted = false
        // The sleep timer is fading the music out, and owns the volume until
        // it pauses: no blend may start under it. Any hold on the track's end
        // is let go too, so the queue simply runs on at the faded volume.
        if (SleepTimer.fadingOut) {
            if (phase == Phase.IDLE) releaseHold()
            return
        }
        planAutoTransition(player)
        if (!holdWanted && phase == Phase.IDLE) releaseHold()
    }

    /**
     * Puts the Automix window on the seek bar for a track that is not playing.
     *
     * The marker comes out of the same plan that arms a transition, and that
     * plan only ran while playing — so a paused track never got one: a song
     * restored paused when the app opens, or paused before its first tick
     * planned, showed a bare bar with both tracks analysed. This plans for the
     * marker alone, at most once a [PAUSED_MARKER_STEP_MS]; nothing is armed
     * or held. A pair that can't have a transition at all (bit-perfect,
     * repeat-one, a party, no next track) clears the marker as the playing
     * path would.
     */
    private fun refreshMarkerWhilePaused(player: ExoPlayer) {
        if (!AppSettings.smartFadeEnabled.value) return
        val now = SystemClock.elapsedRealtime()
        // The mix popup reads the same plan, and someone looking at it is
        // waiting on the next answer rather than glancing at a marker.
        val step = if (AppSettings.mixViewOpen.value) IDLE_STEP_MS else PAUSED_MARKER_STEP_MS
        if (now - pausedMarkerAt < step) return
        pausedMarkerAt = now
        if (versionSwapActive()) return
        // What the playing path clears the marker for, cleared here too: the
        // ticker stops soon after a pause, so it would sit there until play.
        if (ListenTogether.state.value.inParty || AppSettings.bitPerfect.value ||
            !player.hasNextMediaItem() || player.repeatMode == Player.REPEAT_MODE_ONE
        ) {
            AppSettings.smartTransitionWindow.value = null
            return
        }
        // A queue restored paused is not prepared yet, so the player has no
        // duration until play: the runtime the item was queued with stands in,
        // then the analysed one.
        //
        // With none of them there is nothing to place a marker on, and the one
        // showing is the previous pair's — a paused skip onto a track with no
        // known length — so it goes. Cleared here, in the tick that would have
        // replanned it, rather than when the replan is asked for: a pair whose
        // length is known has its marker overwritten in this same tick (equal
        // windows are not even re-emitted), so a queue edit that leaves the
        // pair alone never blinks it. And the same pair never loses a length
        // it had: this chain is the playing path's, plus the analysis.
        val item = player.currentMediaItem
        val duration = item?.let { current ->
            player.duration.takeIf { it != C.TIME_UNSET && it > 0L }
                ?: queuedDurationMs(current).takeIf { it > 0L }
                ?: (analysisFor(current).duration * 1000).roundToLong().takeIf { it > 0L }
        }
        if (duration == null) {
            AppSettings.smartTransitionWindow.value = null
            return
        }
        considerSmartTransition(duration, markerOnly = true)
    }

    private var pausedMarkerAt = 0L

    /**
     * Where the next transition out of a track starts, in media ms, as the
     * last idle tick planned it — or null when that track has no crossfade or
     * Automix transition coming and simply runs to its end.
     *
     * Read by [DirectSourceGate]'s window, which opens the next track's
     * resolve a fixed time before the blend rather than before the file end.
     */
    fun plannedTransitionFor(mediaId: String): Long? =
        plannedTransition?.takeIf { it.first == mediaId }?.second

    private var plannedTransition: Pair<String, Long>? = null

    private fun planAutoTransition(player: ExoPlayer) {
        plannedTransition = null
        // Not while a version swap owns the standby player — see
        // [versionSwapActive]. Nothing to clean up on the way out unlike the
        // party case below: a version swap is a between-tracks affair on the
        // same item, so the transition window and mix flag it would have
        // armed still describe the next track correctly once the swap lets go.
        if (versionSwapActive()) return
        // Not while listening together. A blend starts the next track early, by
        // a length this device decides for itself from its own copy of the
        // audio — so in a party every member would begin the next song at a
        // different moment, and each would then be dragged back by a correcting
        // seek. The transition a party shares is the plain one: whoever reaches
        // the end first publishes the change and everybody moves together. See
        // [PartySync].
        //
        // The analysis behind it stops too, including a pass already running —
        // see [com.music.bitchord.playback.smart.TrackAnalyzer], which reads
        // the party for itself. Nothing here asks for one while this returns,
        // but a request made a tick before the party started would otherwise
        // run to completion: a whole-track decode and two model passes, spent
        // on a transition that cannot happen.
        if (ListenTogether.state.value.inParty) {
            // Left behind by the last pair planned before the party started.
            // The marker describes a transition that is no longer going to
            // happen, and the flag a mix that is no longer running; both would
            // otherwise sit on screen for as long as the party lasts.
            AppSettings.smartTransitionWindow.value = null
            AppSettings.smartMixInProgress.value = false
            // And the stats line's plan: the pair is not going to be mixed.
            lastSmartPlan = null
            return
        }
        // Bit-perfect output promises the samples are unaltered, and a blend
        // of two tracks is the largest alteration this app can make. Nothing
        // is armed while it is on — including Automix, which runs through
        // this same point — and any window already marked is cleared so the
        // screen does not describe a transition that will not happen. Turning
        // the switch on mid-blend lets that blend finish rather than cutting
        // it; the next pair is the first to play straight through.
        //
        // The sleep timer is the one exception: fading the last track out to
        // silence is how the session ends, not a blend into the next one, and
        // the ordinary paths below still run for it.
        if (AppSettings.bitPerfect.value) {
            AppSettings.smartTransitionWindow.value = null
            AppSettings.smartMixInProgress.value = false
            if (!SleepTimer.afterTrack.value) return
        }
        // Nothing to transition *into*, so any analysis state left over from the
        // previous pair is stale — the last track of a queue should not still be
        // claiming both songs are measured.
        if (!player.hasNextMediaItem()) {
            AppSettings.smartTransitionWindow.value = null
            return
        }

        // The player's duration is the measured answer; an addon stream that
        // never states a length leaves it unset, and the row's own runtime is
        // the only scale left — without it every branch below returns and the
        // queue plays straight through. See [claimedDurationMs].
        val duration = playbackDurationMs(
            player.duration,
            player.currentMediaItem?.claimedDurationMs() ?: 0L,
        )
        if (duration <= 0L) return

        // Repeating one track would crossfade it into itself, so nothing is
        // armed and no window is marked — but the queue behind the loop has not
        // moved, and what sits after it is still the track that plays next the
        // moment repeat-one comes off.
        //
        // Returning here outright is what made turning repeat off look like it
        // lost an analysis. Analysis is only ever asked for on the way to
        // planning a transition, so for as long as the loop ran nothing asked
        // for the following track at all, and the request that finally arrived
        // when repeat came off was the *first* one — a whole-track decode
        // starting from nothing on a song that was by then seconds away, where
        // an unlooped queue would have had it measured minutes earlier. The
        // measurement is the same either way, so it may as well be made during
        // the loop rather than after it.
        if (player.repeatMode == Player.REPEAT_MODE_ONE) {
            if (AppSettings.smartFadeEnabled.value) requestAnalysisAround(player, duration)
            // Stale otherwise: the marker would keep describing the transition
            // planned for this pair before the loop went on, at a point the
            // playhead now runs past on every lap without anything happening.
            AppSettings.smartTransitionWindow.value = null
            return
        }

        // Automix is its own on/off, independent of the manual crossfade
        // length: it decides its own duration from each pair of tracks (beats,
        // tempo, structure), so requiring a nonzero [AppSettings.crossfadeSeconds]
        // first would tie an automatic feature to a manual one it doesn't use.
        if (AppSettings.smartFadeEnabled.value) {
            considerSmartTransition(duration)
            return
        }

        if (configuredFadeMs() <= 0L) return
        val fade = fadeFor(duration)
        if (fade <= 0L) return

        player.currentMediaItem?.mediaId?.let { plannedTransition = it to duration - fade }
        val remaining = duration - player.currentPosition
        if (SleepTimer.afterTrack.value) {
            // The sleep timer is due when this track ends. There is no next
            // track to arm a crossfade into, so run the same fade-out this
            // pair would otherwise have used against silence instead — see
            // [beginSleepFadeOut]. No arm-lead margin: nothing is buffering.
            if (remaining > fade) return
            beginSleepFadeOut(SleepFade.span(fade, remaining))
            return
        }
        // Bit-perfect: the sleep fade above is allowed, a blend into the next
        // track is not.
        if (AppSettings.bitPerfect.value) return
        holdAhead(player, duration)
        // Arm early: the standby has to open the incoming track and buffer to
        // its cue point, and that work has to be finished by the time the fade
        // is due rather than started then.
        if (remaining > fade + ARM_LEAD_MS) return

        begin(fade, endMs = duration, smart = false)
    }

    /**
     * Arms a Automix transition once its plan says the playhead is close
     * enough to start arming for it.
     *
     * Reads the plan's timing (where the fade starts and how long it runs),
     * where the incoming track should be cued
     * ([com.music.bitchord.playback.smart.TransitionPlan.incomingCueTime]),
     * and the tempo-stretch to align it with the outgoing track
     * ([com.music.bitchord.playback.smart.TransitionPlan.incomingPlaybackRate])
     * — see [driveLap], which applies both at the handoff — and the style the
     * blend is rendered in
     * ([com.music.bitchord.playback.smart.TransitionPlan.transitionStyle]),
     * which [rideFilters] turns into a filter ride or a bass swap over the same
     * equal-power gain curve.
     */
    private fun considerSmartTransition(duration: Long, markerOnly: Boolean = false) {
        val player = active()
        val currentItem = player.currentMediaItem ?: return
        val nextIndex = player.nextMediaItemIndex
        val nextItem = player.nextItemOrNull() ?: return
        // An item playing video gets no AutoMix; audio converted from a
        // music-video row blends like any other (only the loop mix refuses it,
        // see [VideoRowAutomix]).
        if (!VideoRowAutomix.mayBlend(currentItem.isVideo, nextItem.isVideo)) {
            AppSettings.smartTransitionWindow.value = null
            AppSettings.smartMixInProgress.value = false
            return
        }
        val nextDuration = nextItemDurationMs(nextIndex, nextItem)

        // Even for the marker alone: a stored analysis is only loaded off disk
        // by asking for it, and without that a paused track plans blind.
        requestAnalysisAround(player, duration)

        // Only used before analysis lands, or when the evidence is too weak
        // for more than a plain fade (see [TransitionTier.PLAIN_CROSSFADE]):
        // once real analysis is available, [planTransition] sizes the overlap
        // itself from tempo and structure and ignores this entirely. Honours
        // the manual slider if the listener also set one, so the two settings
        // don't fight; falls back to a fixed length when it's at "Off".
        val fallbackSeconds = configuredFadeMs().takeIf { it > 0L }
            ?.div(1000.0)
            ?: DEFAULT_SMART_FALLBACK_SECONDS

        // Resolved once and reused: [analysisFor] was being called five separate
        // times per tick below, and the answer cannot change mid-tick.
        val currentAnalysis = analysisFor(currentItem)
        val nextAnalysis = analysisFor(nextItem)
        val analysisState = AppSettings.smartAnalysis.value
        // The DJ planner is Automix now; there is no separate mode switch.
        val advanced = true

        val plan = planTransition(
            analysis = currentAnalysis,
            nextAnalysis = nextAnalysis,
            currentTrack = currentItem.toTransitionInfo(duration),
            nextTrack = nextItem.toTransitionInfo(nextDuration),
            currentTime = player.currentPosition / 1000.0,
            duration = duration / 1000.0,
            fadeSeconds = fallbackSeconds,
            mode = CrossfadeMode.SMART,
            advanced = advanced,
            // Read now, not from the analysis: models deleted since it was
            // measured still leave it looking model-backed.
            modelsReady = AutomixModels.readiness().ready,
        )
        // One line per distinct verdict rather than one per 250ms tick, so the
        // log says what the planner decided for this pair without burying it.
        val verdict = "${plan.reason}|${plan.transitionStyle}|fade=${plan.fadeMs}" +
            "|cue=${plan.incomingCueTime}|rate=${plan.incomingPlaybackRate}" +
            "|vocalOverlap=${"%.2f".format(Locale.ROOT, plan.vocalOverlap)}" +
            "|advanced=$advanced|lock=${plan.phaseLock}|variant=${plan.filterVariant}|echo=${plan.echoSeconds}" +
            "|blocked=${plan.blocked}|policy=${plan.policyReasons.joinToString(",")}"
        if (verdict != lastPlanVerdict) {
            lastPlanVerdict = verdict
            TrackLog.d(
                TAG,
                "plan ${currentItem.mediaId}->${TrackLog.idForLog(nextItem.mediaId)}: $verdict " +
                    "bpm=${currentAnalysis.bpm}/${nextAnalysis.bpm} " +
                    "conf=${currentAnalysis.beatConfidence}/${nextAnalysis.beatConfidence}",
            )
        }

        lastSmartPlan = plan
        lastSmartPlanFrom = currentItem.mediaId
        lastSmartPlanTo = nextItem.mediaId

        // The loop mix first: a pair it can do never reaches the blend below.
        // A pair the planner refuses outright (speech, a live recording, a
        // track too short to mix) gets no loop mix either.
        val loop = if (plan.blocked) {
            null
        } else {
            loopPlanFor(
                player, currentItem, nextItem, currentAnalysis, nextAnalysis, duration, nextDuration, analysisState,
            )
        }
        val loopChosen = loop != null && !AppSettings.bitPerfect.value
        // The popup previews the blend only when the blend is what will run: a
        // pair the loop mix takes shows the loop once it arms (smartMixView),
        // not a blend's cue and faders until then.
        // Nor a blocked pair: no blend will run, so no overlap or faders to show.
        if (MixPreviewRule.clears(loopChosen = loopChosen, planBlocked = plan.blocked)) {
            AppSettings.smartMixPreview.value = null
            mixPreviewIds = null
            mixPreviewKey = ""
        } else {
            publishMixPreview(currentItem, nextItem, duration, nextDuration, currentAnalysis, nextAnalysis, analysisState, plan, advanced)
        }
        // Never under Bit-perfect, which only lets the sleep timer's fade through.
        if (loop != null && loopChosen) {
            val loopStartMs = (loop.out.loopStart * 1000).roundToLong()
            AppSettings.smartTransitionWindow.value = TransitionWindow(
                start = (loopStartMs.toFloat() / duration).coerceIn(0f, 1f),
                end = 1f,
            )
            if (markerOnly) return
            plannedTransition = currentItem.mediaId to loopStartMs
            holdAhead(player, duration)
            if (loopStartMs - player.currentPosition > LOOP_ARM_LEAD_MS) return
            beginLoop(
                player, loop, currentItem, nextItem, duration, nextDuration,
                // The copies the plan was made on travel with it: a newer
                // result measured on another copy must not supply the decks.
                outPlannedOn = currentAnalysis.measuredOn,
                inPlannedOn = nextAnalysis.measuredOn,
            )
            return
        }

        // Gated on *both* tracks being measured, not on the plan alone. Until
        // then the planner is still sizing the overlap from a fallback that
        // moves as evidence lands, and a marker that slides along the bar while
        // you watch it is worse than none. Cleared during the transition itself
        // by [driveLap], because from that moment these fractions describe a
        // track the session player has already left.
        //
        // Asymmetric on purpose, because the two sides are read for different
        // things and a head-only result covers one of them completely.
        //
        // Where the window *sits* comes almost entirely from the outgoing track:
        // its content end, its outro, its mix-out anchors. A provisional result
        // has none of those — [analyzeHead] drops them deliberately rather than
        // answering confidently about a track it has only seen the opening of —
        // so the plan falls back to a plain end-of-track window, and the marker
        // would sit there and then jump backwards when the whole-track pass
        // lands. That is the sliding marker this guard exists for, so the
        // outgoing side still has to be finished.
        //
        // The incoming side is the opposite case. All the planner asks of it is
        // tempo, confidence and where it is safe to cue in — which are exactly
        // the fields a head pass measures, and it measures them over the same
        // opening window the whole-track pass would. Refining will sharpen those
        // numbers but not move them, so holding the marker back for it hid a
        // window that was already correct. Since the incoming track is now
        // routinely analysed from its opening long before it plays, that was
        // most of the time the marker was missing.
        val markable = !plan.blocked &&
            plan.markerVisible &&
            // Bit-perfect allows no blend: with "sleep after this song" also on,
            // planning carries on this far, but no window it finds will run.
            !AppSettings.bitPerfect.value &&
            duration > 0L &&
            analysisState.current == TrackAnalysisState.ANALYSED &&
            analysisState.next in MEASURED_ENOUGH_TO_ENTER_ON
        val markerVerdict = when {
            markable -> "shown"
            plan.blocked -> "hidden: plan blocked (${plan.reason})"
            AppSettings.bitPerfect.value -> "hidden: bit-perfect"
            !plan.markerVisible -> "hidden: plan has no marker (${plan.reason})"
            duration <= 0L -> "hidden: no duration"
            analysisState.current != TrackAnalysisState.ANALYSED -> "hidden: current is ${analysisState.current}"
            else -> "hidden: next is ${analysisState.next}"
        }
        if (markerVerdict != lastMarkerVerdict) {
            lastMarkerVerdict = markerVerdict
            TrackLog.d(
                TAG,
                // Not the next item's title: copying this track's log must not
                // carry what is queued after it (a private local file, say).
                "marker ${currentItem.mediaId} \"${currentItem.mediaMetadata.title}\" -> " +
                    "${TrackLog.idForLog(nextItem.mediaId)}: $markerVerdict",
            )
        }
        AppSettings.smartTransitionWindow.value = if (markable) {
            TransitionWindow(
                start = (plan.transitionStart * 1000.0 / duration).toFloat().coerceIn(0f, 1f),
                end = (plan.transitionEnd * 1000.0 / duration).toFloat().coerceIn(0f, 1f),
            )
        } else {
            null
        }

        if (plan.blocked || markerOnly) return

        val fade = plan.fadeMs
        if (fade <= 0L) return

        val transitionStartMs = (plan.transitionStart * 1000).roundToLong()
        plannedTransition = currentItem.mediaId to transitionStartMs
        val remaining = transitionStartMs - player.currentPosition
        if (remaining <= MIX_PREFETCH_MS && currentAnalysis.isUsable && nextAnalysis.isUsable) {
            prefetchMixWaves(
                currentItem, nextItem, duration, nextDuration,
                plan.transitionStart, plan.transitionEnd, plan.incomingCueTime,
                plan.incomingPlaybackRate / plan.outgoingPlaybackRate.coerceAtLeast(0.01),
            )
        }
        if (SleepTimer.afterTrack.value) {
            // Automix would start blending into the next track here; the sleep
            // timer means there is no next track, so run the same fade-out
            // against silence instead — see [beginSleepFadeOut].
            if (remaining > 0L) return
            beginSleepFadeOut(SleepFade.span(fade, duration - player.currentPosition))
            return
        }
        // Bit-perfect: the sleep fade above is allowed, an Automix blend is not.
        if (AppSettings.bitPerfect.value) return
        holdAhead(player, duration)
        // Same arm-ahead margin as the standard path, just measured against
        // the plan's own start rather than a fixed offset from track end —
        // an analyzed mix-out anchor can place that start well before the
        // file actually ends.
        //
        // Plus, when the outgoing track is the one sped up, the beats that
        // ramp takes: it has to be at the incoming tempo by the fade, so it
        // starts that much earlier, from arming.
        val beatMs = (plan.beatSeconds * 1000).roundToLong()
        val rampMs = if (beatMs > 0L) rampStepsFor(plan.outgoingPlaybackRate) * beatMs else 0L
        if (remaining > ARM_LEAD_MS + rampMs) return

        begin(
            fade,
            endMs = (plan.transitionEnd * 1000).roundToLong(),
            smart = true,
            cueTimeMs = (plan.incomingCueTime * 1000).roundToLong(),
            playbackRate = plan.incomingPlaybackRate,
            outgoingRate = plan.outgoingPlaybackRate,
            beatMs = beatMs,
            renderStyle = renderFor(plan, advanced),
            plan = plan,
        )
    }

    private fun renderFor(plan: TransitionPlan, advanced: Boolean) = Render(
        style = plan.transitionStyle,
        bassSwap = plan.bassSwap,
        bassSwapFraction = plan.bassSwapFraction,
        filterSweep = plan.filterSweep,
        filterVariant = plan.filterVariant,
        vocalOverlap = plan.vocalOverlap,
        advanced = advanced,
        beats = if (plan.beatSeconds > 0) plan.fadeSeconds / plan.beatSeconds else 0.0,
        lockPhase = plan.phaseLock,
        echoSeconds = plan.echoSeconds,
    )

    /**
     * Queues the playing track and the one queued after it for analysis.
     *
     * Cheap no-ops once a track is analysed or already in flight; called every
     * tick so a track that finishes caching mid-song is picked up without a
     * separate trigger.
     *
     * Not folded into [considerSmartTransition], because the pair still needs
     * measuring in the one case that never plans a transition at all: a track
     * on repeat-one, which will hand over to this same next track as soon as
     * the loop is switched off.
     */
    private fun requestAnalysisAround(player: ExoPlayer, duration: Long) {
        val currentItem = player.currentMediaItem ?: return
        val nextIndex = player.nextMediaItemIndex
        val nextItem = player.nextItemOrNull() ?: return
        if (!VideoRowAutomix.mayBlend(currentItem.isVideo, nextItem.isVideo)) return
        requestAnalysis(currentItem, duration)
        requestAnalysis(nextItem, nextItemDurationMs(nextIndex, nextItem))
    }

    /**
     * Keeps the stats line describing the pair that is actually playing.
     *
     * Cheap enough to run unconditionally — two concurrent-map lookups and a
     * set membership test — and running it unconditionally is the point: any
     * gating reintroduces the staleness this exists to remove.
     */
    private fun publishAnalysisState() {
        val player = active()
        val currentItem = player.currentMediaItem
        val nextItem = player.nextItemOrNull()
        val currentAnalysis = currentItem?.let { analysisFor(it) }
        val nextAnalysis = nextItem?.let { analysisFor(it) }
        // Only the outgoing side counts a head-only result as unfinished: it
        // has no content end, outro or mix-out anchor, which is where the
        // window sits. The incoming side's head pass measures all a mix asks
        // of it (see the marker's guard in [considerSmartTransition]).
        val currentState = currentItem?.let {
            stateOf(it, currentAnalysis ?: TrackAnalysis(), provisional = analysisProvisionalFor(it))
        } ?: TrackAnalysisState.WAITING
        val nextState = nextItem?.let { stateOf(it, nextAnalysis ?: TrackAnalysis(), provisional = false) }
            ?: TrackAnalysisState.WAITING
        // The plan's own size and style, and only while it is the plan for
        // this pair: a blocked plan has no overlap to describe.
        val plan = lastSmartPlan?.takeIf {
            !it.blocked && AppSettings.smartFadeEnabled.value &&
                currentItem != null && nextItem != null &&
                currentItem.mediaId == lastSmartPlanFrom && nextItem.mediaId == lastSmartPlanTo
        }
        val state = SmartAnalysis(
            current = currentState,
            next = nextState,
            currentFacts = factsOf(currentAnalysis, currentState),
            nextFacts = factsOf(nextAnalysis, nextState),
            plannedBars = (plan?.transitionBeats ?: 0) / BEATS_PER_BAR,
            style = plan?.transitionStyle?.name.orEmpty(),
        )
        // Published only when it changed: this runs every tick.
        if (AppSettings.smartAnalysis.value != state) AppSettings.smartAnalysis.value = state
    }

    /**
     * What one side of the pair has measured, for the stats line: tempo, key
     * and the beat grid's confidence. A track with no usable result reports
     * nothing rather than a zero — a tempo of zero is not a tempo.
     */
    private fun factsOf(analysis: TrackAnalysis?, state: TrackAnalysisState): SmartTrackFacts {
        if (analysis == null || !analysis.isUsable) return SmartTrackFacts(state = state)
        return SmartTrackFacts(
            state = state,
            bpm = analysis.bpm.takeIf { it > 0.0 } ?: 0.0,
            key = analysis.key.trim(),
            confidence = analysis.beatConfidence.coerceIn(0.0, 1.0),
        )
    }

    /**
     * The next queue item, or null when there is none to read.
     *
     * [Player.getMediaItemAt] throws when the index is out of range, and the
     * index comes from the timeline while the item comes from the playlist —
     * two views of one queue that a queue edit between the two reads can
     * leave disagreeing. A track's end is exactly when the queue is being
     * edited: AutoPlay appends to it, a quality upgrade replaces an item in
     * it, a skip takes one out of it.
     */
    private fun ExoPlayer.nextItemOrNull(): MediaItem? {
        val index = nextMediaItemIndex
        if (index == C.INDEX_UNSET || index < 0 || index >= mediaItemCount) return null
        return runCatching { getMediaItemAt(index) }.getOrNull()
    }

    /**
     * Where one track stands, for the stats line. "Analysing" is asked for
     * first because a track can be in flight while a superseded provisional
     * result is already on record, and the work in progress is the more useful
     * thing to say about it.
     */
    private fun stateOf(item: MediaItem, analysis: TrackAnalysis, provisional: Boolean): TrackAnalysisState =
        TrackAnalysisStates.of(
            usable = analysis.isUsable,
            ready = analysis.status == TrackAnalysis.STATUS_READY,
            running = analysisRunningFor(item),
            provisional = provisional,
        )

    /**
     * The next queue item's own duration.
     *
     * Media3 fills a timeline window's duration in when the item is *prepared*,
     * which for the track after this one happens a few seconds before it starts
     * playing. So for almost the whole of the current track this answered zero —
     * and zero is not a harmless "don't know" downstream. It reaches
     * [com.music.bitchord.playback.smart.TrackAnalyzer.request] as the next
     * track's duration, and with no duration to check a sibling copy against the
     * analyzer will only read the rendition the cache key resolves to *right
     * now*, which with source substitution on is the `#alt` entry — while the
     * copy actually on disk is the plain one its own head fetch just pulled
     * down. Nothing matches, the pass returns silently, and it does that on every
     * tick for the rest of the track. Measured: a fully cached next track sat
     * unread for three minutes and was analysed eight seconds before the fade it
     * was meant to inform, having been analysable the whole time.
     *
     * The runtime is on the item already — queued from a row that knew it, and
     * carried on the playback URI as `d=` because a cross-source match is made on
     * it (see `Song.matchQuery`). Reading it here costs nothing and is available
     * from the moment the queue is set.
     */
    private fun nextItemDurationMs(nextIndex: Int, item: MediaItem): Long {
        val timeline = active().currentTimeline
        if (!timeline.isEmpty) {
            timeline.getWindow(nextIndex, Timeline.Window()).durationMs
                .takeIf { it != C.TIME_UNSET && it > 0 }
                ?.let { return it }
        }
        return queuedDurationMs(item)
    }

    /**
     * The runtime the queue row carried, in milliseconds, or 0 when the item
     * doesn't state one — see [claimedDurationMs].
     */
    private fun queuedDurationMs(item: MediaItem): Long = item.claimedDurationMs()

    /** BitChord doesn't carry album metadata on [MediaMetadata] yet, so [TransitionTrackInfo.album] stays blank. */
    private fun MediaItem.toTransitionInfo(durationMs: Long) = TransitionTrackInfo(
        id = mediaId,
        durationMs = durationMs,
        title = mediaMetadata.title?.toString().orEmpty(),
        artist = mediaMetadata.artist?.toString().orEmpty(),
    )

    /**
     * Loads the standby player with the queue, positioned on the incoming track
     * at the plan's cue point, and leaves it buffering there silently.
     *
     * Nothing is committed here. The standby is a scratch player until
     * [startFade] runs, so a queue edit, a skip or a pause arriving during
     * arming costs nothing but the decoder it was holding.
     *
     * The cue point is reached by *starting there* rather than by seeking:
     * `setMediaItems` takes the position the item is to begin at, so the
     * incoming track opens at its analyzed mix-in point with no seek, no
     * discontinuity and no frame-rounding. Same for the beatmatch stretch, which
     * is applied before a note has been rendered rather than being switched on
     * underneath one already playing.
     */
    private fun begin(
        fade: Long,
        endMs: Long,
        smart: Boolean,
        cueTimeMs: Long = 0L,
        playbackRate: Double = 1.0,
        outgoingRate: Double = 1.0,
        beatMs: Long = 0L,
        renderStyle: Render = Render(),
        plan: TransitionPlan? = null,
    ): Boolean {
        val out = active()
        val into = standby()
        if (out === into) return false
        val nextIndex = out.nextMediaItemIndex
        if (nextIndex == C.INDEX_UNSET || nextIndex < 0 || nextIndex >= out.mediaItemCount) return false
        // The last blend's stretch, if it is somehow still easing off: this
        // player is about to be the outgoing side of a new one.
        endEase(clickless = false)

        fadeMs = fade
        fadeEndMs = endMs
        smartFadeActive = smart
        incomingCueTimeMs = cueTimeMs.coerceAtLeast(0L)
        coveredLeadInMs = ((plan?.coveredLeadInSeconds ?: 0.0) * 1000).roundToLong()
        incomingPlaybackRate = playbackRate
        outgoingPlaybackRate = outgoingRate
        rampSteps = if (beatMs > 0L) rampStepsFor(outgoingRate) else 0
        rampStepMs = beatMs
        rampStartMs = endMs - fade - rampSteps * beatMs
        rampStep = 0
        render = renderStyle
        planInFlight = plan
        armDeadline = SystemClock.elapsedRealtime() + ARM_TIMEOUT_MS + rampSteps * beatMs
        handedOff = false
        outgoing = out
        incoming = into
        outgoingItemIndex = out.currentMediaItemIndex

        // Copied whole, index for index: the incoming player is handed this
        // list and a position in it, so a list with a hole in it would point
        // the blend at the wrong song.
        val t0 = SystemClock.elapsedRealtimeNanos()
        val items = runCatching {
            (0 until out.mediaItemCount).map { out.getMediaItemAt(it) }
        }.getOrNull() ?: return false
        if (nextIndex >= items.size) return false
        val copyDurationUs = (SystemClock.elapsedRealtimeNanos() - t0) / 1000L
        queuedItemCount = items.size
        val perTrackUs = if (items.isNotEmpty()) copyDurationUs.toDouble() / items.size else 0.0
        TrackLog.d(
            TAG,
            "begin() queue copy: ${items.size} tracks in ${copyDurationUs}µs (${String.format(java.util.Locale.US, "%.2f", perTrackUs)}µs/track)",
        )

        TrackLog.d(
            TAG,
            "arm ${if (smart) "smart" else "standard"} fade=${fade}ms end=${endMs}ms " +
                "cue=${incomingCueTimeMs}ms rate=$incomingPlaybackRate at=${out.currentPosition}ms " +
                "style=${render.style} bassSwap=${render.bassSwap}@${render.swapAt} " +
                "advanced=${render.advanced} lock=${render.phaseLock} handoff=${render.handoffAt} " +
                "echo=${if (render.echo) "${render.echoSecondsF}s@${render.echoAt}" else "off"} " +
                "sweep=${render.filterSweep}",
        )

        holdAtEnd(out)

        // Carried across so the incoming track inherits the listener's own
        // settings rather than whatever the standby was left on last time.
        into.skipSilenceEnabled = out.skipSilenceEnabled
        into.repeatMode = out.repeatMode
        into.shuffleModeEnabled = false
        // Stacks on top of the listener's speed control rather than replacing
        // it, so a beatmatched transition and "play everything at 1.25x" don't
        // fight each other. Undone in [finish].
        into.setPlaybackSpeed((AppSettings.playbackSpeed.value * incomingPlaybackRate).toFloat())
        into.volume = 0f
        val setNanos0 = SystemClock.elapsedRealtimeNanos()
        into.setMediaItems(items, nextIndex, incomingCueTimeMs)
        val setDurationUs = (SystemClock.elapsedRealtimeNanos() - setNanos0) / 1000L
        TrackLog.d(TAG, "standby setMediaItems: ${items.size} tracks in ${setDurationUs}µs")
        // Before `prepare`, so the standby's per-player audio state is right
        // for the incoming track from its very first decoded frame rather than
        // from the handoff, which is half a blend too late.
        items.getOrNull(nextIndex)?.let { item ->
            val after = into.nextMediaItemIndex
            val afterId = if (after == C.INDEX_UNSET) null else items.getOrNull(after)?.mediaId
            onArmIncoming(item, afterId)
        }
        // Buffers without sounding. Started for real in [startFade].
        into.playWhenReady = false
        into.prepare()
        if (smart && plan != null) {
            val outItem = items.getOrNull(outgoingItemIndex)
            val inItem = items.getOrNull(nextIndex)
            if (outItem != null && inItem != null) {
                val outDuration = out.duration.takeIf { it != C.TIME_UNSET && it > 0L } ?: 0L
                // The planned span: the incoming duration is not known yet, and a
                // fade it later tightens draws a window inside this one.
                val geometry = mixGeometry(audibleFadeMs)
                prefetchMixWaves(
                    outItem, inItem, outDuration, queuedDurationMs(inItem),
                    geometry.outStart, geometry.outEnd, geometry.inStart, geometry.ratio,
                )
            }
        }

        phase = Phase.ARMING
        if (smart) {
            armAutoMixVisual(out, into, nextIndex, items)
            items.getOrNull(nextIndex)?.let(onArmAutoMixIncoming)
        }
        return true
    }

    /**
     * Stops [out] reading on into the next track, so the handoff can cut its
     * queue without a break in its sound.
     *
     * A player reads well ahead of what it plays: everything its sink holds,
     * seconds of it on a float route, plus what the decoder has in flight. So
     * the outgoing player starts reading the *next* item — the song fading
     * in — that far before its own track ends, and its audio is already
     * queued behind the last of this one. [handOff] then removes that item,
     * and Media3, finding the period its renderers are reading gone, seeks to
     * where it already is: the sink is flushed and refilled, and the track
     * still sounding through the second half of the blend drops out for a
     * moment. Back when the handoff came at the start of the blend that
     * never happened — the track had a whole fade left to run — which is why
     * the break arrived with the midpoint handoff.
     *
     * Pausing at the end of the item keeps the renderers on this track: they
     * are told it is final, play it out to its last sample and stop. Removing
     * the items behind it then touches nothing being read. It has to be set
     * before the read-ahead reaches the next track, though — setting it once
     * that has happened makes Media3 flush to undo it, the same break, at
     * full volume, just before the blend.
     *
     * Which is what the standard crossfade kept doing. This used to be set
     * at arm time and trusted an estimate of the read-ahead — the sink's lead
     * plus a second and a half for the decoder — and the standard path arms
     * only its fade plus [ARM_LEAD_MS] before the file ends, inside what a
     * deep decoder pipeline (FLAC frames, a software decoder's queue) really
     * reads ahead. Automix mostly escaped it by arming off a mix-out point
     * well clear of the file end. So the estimate is gone: this only holds
     * where Media3 *cannot* yet be reading on — see [MEDIA3_READ_AHEAD_LIMIT_MS]
     * — and [holdAhead] puts it there from the idle tick, for either kind of
     * transition, long before either arms. Where that is too late — a seek
     * into the last seconds — the end is left unheld, and [handOff] leaves
     * the queue alone rather than flush.
     *
     * Released in [finish], by an idle tick that no longer expects a
     * transition, and by [listener] if the track runs out while still the
     * session's.
     */
    private fun holdAtEnd(out: ExoPlayer) {
        if (heldAtEnd === out) return
        val duration = out.duration
        if (duration == C.TIME_UNSET || duration <= 0L) return
        val left = duration - out.currentPosition
        if (left <= maxReadAheadMs(out)) {
            TrackLog.d(TAG, "end not held: ${left}ms left, may already be reading on (${maxReadAheadMs(out)}ms)")
            return
        }
        releaseHold()
        out.pauseAtEndOfMediaItems = true
        heldAtEnd = out
        TrackLog.d(TAG, "end held at ${left}ms left")
    }

    /**
     * Holds the playing track's end for the transition an idle tick has
     * found coming, as soon as it is within reach of [holdAtEnd] — whether or
     * not that transition has armed yet. Arming waits for its own lead;
     * holding cannot, because by then the player may already be reading on.
     */
    private fun holdAhead(player: ExoPlayer, duration: Long) {
        val left = duration - player.currentPosition
        val limit = maxReadAheadMs(player)
        if (left > limit + HOLD_AHEAD_MS) return
        holdWanted = true
        // Silently, past the point it can be done: [begin] says so once, not
        // every idle tick.
        if (left > limit) holdAtEnd(player)
    }

    /** Undoes [holdAtEnd]. Idempotent; never flushes. */
    private fun releaseHold() {
        heldAtEnd?.pauseAtEndOfMediaItems = false
        heldAtEnd = null
    }

    /**
     * The furthest before its track's end, in media ms, that [player] can
     * have started reading the next one: Media3's wall-clock limit at its
     * current speed, and a margin for a position report that is a tick old
     * and the hop to the playback thread.
     */
    private fun maxReadAheadMs(player: ExoPlayer): Long {
        val speed = player.playbackParameters.speed.coerceAtLeast(1f)
        return (MEDIA3_READ_AHEAD_LIMIT_MS * speed).roundToLong() + HOLD_SAFETY_MS
    }

    /**
     * Whether [out], left unheld, has run on from its own track into the one
     * after it — the song fading in, started a second time on the player
     * that is leaving. Never true for a held player: it stops on its track.
     */
    private fun ranOn(out: ExoPlayer): Boolean =
        handedOff && outgoingItemIndex != C.INDEX_UNSET && out.currentMediaItemIndex != outgoingItemIndex

    /**
     * Waits for the standby to have the incoming track ready at its cue point,
     * and for the outgoing track to reach the fade.
     *
     * There is nothing to align here — the two players hold different songs — so
     * this is only ever waiting on a buffer.
     */
    private fun driveArming() {
        val out = outgoing ?: return bail()
        val into = incoming ?: return bail()
        // Bit-perfect turned on after this pair was armed: no blend may start
        // — see [planAutoTransition] — so drop the arm and let the track end
        // plainly, as Settings now says it will.
        if (AppSettings.bitPerfect.value) return bail()
        if (!stillWorthFading()) return bail()
        // The sleep timer's fade owns the volume from here: an armed blend
        // that hasn't started is dropped, and the track runs on faded.
        if (SleepTimer.fadingOut) return bail()
        // Paused while armed: the transition is no longer imminent, and holding
        // a prepared decoder open against a stopped player is worse than arming
        // again when playback resumes.
        if (!out.playWhenReady) return bail()

        val expired = SystemClock.elapsedRealtime() > armDeadline
        val ready = into.playbackState == Player.STATE_READY

        // A standby that never got the incoming track ready has nothing to fade
        // up. Give up and let the queue move on plainly rather than fading into
        // silence.
        if (expired && !ready) return bail()

        // Both sinks write seconds ahead of the speaker. The standby fills its
        // whole buffer while it waits here, so its filter has to be at the
        // blend's opening position before that audio is written, not once the
        // fade starts — otherwise the incoming track's first seconds are heard
        // unfiltered. The outgoing sink crosses into the blend its lead before
        // the listener does, and its filter has to start moving then.
        // From the audible start: a covered lead-in is not part of the fade,
        // so the outgoing filter waits for the audible part, as in [driveFade].
        val outgoingAt = FadeSpan.armedOutgoingAt(out.currentPosition, tracks.outgoingLeadMs(), fadeEndMs, audibleFadeMs)
        rideFilters(0f, outgoingAt.takeIf { it > 0f }?.coerceAtMost(1f))
        if (rampSteps > 0) rampOutgoing(out)

        // Wait for the track to actually reach the fade point. [fadeEndMs] is
        // the track's own duration in standard mode, or a Automix plan's
        // analyzed mix-out anchor when it ends before the file does.
        val atFadePoint = fadeEndMs <= 0L || fadeEndMs - out.currentPosition <= fadeMs
        if (!atFadePoint) return
        if (ready) startFade()
    }

    /**
     * Starts the incoming track under the outgoing one.
     *
     * The session stays where it is: the player, the notification and the
     * queue keep showing the outgoing song through the first half of the
     * blend, while its bar fills to the end, and move to the incoming song at
     * the midpoint — see [handOff]. Switching the moment the incoming track
     * first sounded put a song on screen that could barely be heard yet, under
     * one that was still plainly playing.
     */
    private fun startFade() {
        val out = outgoing ?: return bail()
        val into = incoming ?: return bail()

        into.volume = 0f
        into.playWhenReady = true
        fadeStartedAt = SystemClock.elapsedRealtime()
        nudgeUntil = 0L
        lockCount = 0
        outClock.reset()
        inClock.reset()
        // The incoming player's clock is still settling off its start.
        lockQuietUntil = fadeStartedAt + LOCK_START_MS
        // However the ramp went — a late arm, a slow buffer — the blend starts
        // on the incoming tempo.
        if (rampSteps > 0 && rampStep < rampSteps) {
            rampStep = rampSteps
            out.setPlaybackSpeed((AppSettings.playbackSpeed.value * outgoingPlaybackRate).toFloat())
        }
        outgoingAnalysis = out.currentMediaItem?.let(analysisFor) ?: TrackAnalysis()
        incomingAnalysis = into.currentMediaItem?.let(analysisFor) ?: TrackAnalysis()

        TrackLog.d(TAG, "blend start at cue=${into.currentPosition}ms out=${out.currentPosition}ms")

        // Published before the mix flag, in the same tick: the scrubber shows
        // the old sheen for a mix flag with no blend beside it, and would flash
        // it for a frame otherwise.
        publishBlend(out, into, force = true)
        AppSettings.smartMixInProgress.value = isRealMix()
        if (isRealMix()) publishMixView(out, into)
        // The bar fills to the end through the first half of the blend, which
        // would run straight over the marker for the transition now under way.
        AppSettings.smartTransitionWindow.value = null
        fadePeak = 0f
        phase = Phase.FADING
        AutoMixVisualFeed.start(visualGeneration, audioSeconds = 0.0)
    }

    /**
     * Moves the session onto the incoming player, halfway through the blend.
     *
     * Everything hanging off the session player — queue index, metadata, the
     * notification, the UI, audio focus — flips to the incoming song at the
     * point it becomes the louder of the two. From here [outgoing] is the idle
     * player, still audible, being faded away.
     */
    /**
     * False when it bailed instead: the queue no longer has the incoming track next.
     * [late]: the outgoing player already ran on into the incoming track, so that
     * track is its current entry rather than its next.
     */
    private fun handOff(
        out: ExoPlayer,
        into: ExoPlayer,
        visualAudioSeconds: Double? = null,
        visualEndSeconds: Double? = null,
        late: Boolean = false,
    ): Boolean {
        if (handedOff) return true
        // AutoPlay may have appended to the queue since the standby was loaded
        // with a copy of it — during arming or the first half of the blend,
        // both of which the outgoing player owned — and those tracks would
        // otherwise be lost at the swap.
        if (!reconcileQueue(out, into, late)) {
            // A loop's song is wherever the mix had it, not where its decoder
            // stopped: settle there rather than bail without the seek.
            if (phase == Phase.LOOP_RUNNING) loopBail("the queue changed under the handoff", settle = true)
            else bail(recover = false)
            return false
        }

        TrackLog.d(TAG, "handoff at in=${into.currentPosition}ms out=${out.currentPosition}ms")

        // Before the swap, so the listener follows the session rather than
        // firing on a player this class is about to demote.
        listenTo(into)
        handedOff = true
        AutoMixVisualFeed.pending(visualGeneration)?.let { visual ->
            val expected = visualQueue.getOrNull(visual.incoming.armedIndex)
            if (expected == null || into.currentMediaItemIndex != visual.incoming.armedIndex ||
                !sameVisualQueueItem(expected, into.currentMediaItem)
            ) {
                cancelAutoMixVisual()
            } else {
                visualQueue = (0 until into.mediaItemCount).map(into::getMediaItemAt)
                visualCurrentIndex = into.currentMediaItemIndex
            }
        }
        val endOfItemSample = if (visualAudioSeconds == null && AutoMixVisualFeed.pending(visualGeneration) != null) {
            // A hold can hand over between ticks. Sample positions without advancing
            // the interpolated clock used by the faders, before changing session roles.
            val span = effectiveFadeSpan(into)
            val axisMs = if (render.advanced) span * mediaRatio.toFloat() else span.toFloat()
            val elapsed = (into.currentPosition - audibleCueMs).coerceAtLeast(0L).toFloat()
            val remaining = out.duration.takeIf { it != C.TIME_UNSET && it > 0L }?.minus(out.currentPosition)
            val endProgress = remaining?.let { (span - it).toFloat() / span } ?: 0f
            val progress = maxOf(elapsed / axisMs, endProgress).coerceIn(0f, 1f)
            (progress * axisMs / 1000.0) to (axisMs / 1000.0)
        } else null
        onHandoff(out, into, late)
        val swap = visualAudioSeconds ?: endOfItemSample?.first
        val end = visualEndSeconds ?: endOfItemSample?.second
        if (swap != null && end != null) AutoMixVisualFeed.swap(visualGeneration, swap, end)

        // The outgoing player holds the whole queue too, and a standard
        // crossfade runs right up to its track's natural end — at which point
        // ExoPlayer would do what it always does and advance to the next item,
        // starting the incoming song a second time, on top of itself, out of the
        // player that is supposed to be going quiet. Truncating the queue at the
        // playing item turns that into STATE_ENDED, which [driveFade] already
        // reads as the tail being spent. Safe to discard: [into] is the
        // authoritative queue from here, and this player is retired seconds
        // later anyway.
        //
        // Only seamless because [holdAtEnd] kept this player from reading into
        // the items being removed. Without the hold, a handoff this close to
        // the track's end removes the period its renderers are reading, and
        // Media3 flushes the sink to recover — a break in the track still
        // playing. So an unheld player keeps its queue: it runs on into the
        // incoming song at the very end of its fade, where [ranOn] has it
        // silenced, and [finish] retires it a tick or two later.
        if (heldAtEnd === out && out.mediaItemCount > out.currentMediaItemIndex + 1) {
            out.removeMediaItems(out.currentMediaItemIndex + 1, out.mediaItemCount)
        }
        return true
    }

    /**
     * Copies onto the standby anything appended to the queue while it was
     * arming.
     *
     * AutoPlay extending the queue mid-transition is explicitly allowed — it
     * doesn't change the playing item, so it has never been a reason to drop a
     * blend. Under the old design that was free, because only one player ever
     * held the queue. Now the standby is carrying a copy taken at arm time, and
     * that copy is what survives the swap, so the difference has to be carried
     * across or the appended tracks simply vanish when the roles change.
     *
     * A pure append is copied across as it is. An edit further up — a folder's
     * next page inserted ahead of what AutoPlay appended — is matched entry by
     * entry: the standby's queue is replaced from the first entry that differs,
     * as long as that is after the incoming track, and entries removed from
     * the end are removed from the standby too. An edit that reaches the
     * playing or incoming track — a history row removed, the next item removed
     * or replaced — changes what the standby would swap in with, so it is not
     * patched over. [late]: the outgoing player already ran on into the
     * incoming track, which is then its current entry, not its next. A replaced queue or a new playing item is
     * bailed by [listener]; an edit that leaves the playing item in place
     * reports no item transition, so it is caught here, and false tells
     * [handOff] not to swap onto a standby holding the wrong track.
     */
    private fun reconcileQueue(out: ExoPlayer, into: ExoPlayer, late: Boolean): Boolean {
        val queue = runCatching { (0 until out.mediaItemCount).map(out::getMediaItemAt) }.getOrNull() ?: return true
        val held = into.mediaItemCount
        val heldQueue = (0 until held).map(into::getMediaItemAt)
        val liveIncoming = if (late) out.currentMediaItemIndex else out.nextMediaItemIndex
        when (val plan = QueueReconcile.plan(
            queue, liveIncoming, heldQueue, into.currentMediaItemIndex, ::sameQueueEntry, ::samePlayableEntry,
            sameRow = ::sameVisualQueueItem,
        )) {
            QueueReconcile.Bail -> {
                TrackLog.w(TAG, "the queue changed at or before the incoming track; not handing off")
                return false
            }
            QueueReconcile.Same -> Unit
            is QueueReconcile.Append -> {
                into.addMediaItems(queue.subList(plan.from, queue.size))
                TrackLog.d(TAG, "reconciled ${queue.size - plan.from} appended item(s) onto the incoming player")
            }
            is QueueReconcile.TrimTo -> {
                into.removeMediaItems(plan.size, held)
                TrackLog.d(TAG, "reconciled ${held - plan.size} removed item(s) off the incoming player")
            }
            is QueueReconcile.ReplaceFrom -> {
                into.removeMediaItems(plan.from, held)
                into.addMediaItems(queue.subList(plan.from, queue.size))
                TrackLog.d(TAG, "reconciled the queue from entry ${plan.from} onto the incoming player")
            }
        }
        // History rows whose stream was replaced in place (a finished download):
        // not a reason to refuse the handoff, but the standby takes the new copy.
        for (i in QueueReconcile.historyRefresh(queue, heldQueue, into.currentMediaItemIndex, ::sameQueueEntry, ::samePlayableEntry)) {
            into.replaceMediaItem(i, queue[i])
        }
        queuedItemCount = queue.size
        return true
    }

    private fun effectiveFadeSpan(player: ExoPlayer): Long =
        FadeSpan.effective(audibleFadeMs, player.duration, audibleCueMs)

    /**
     * The crossfade proper.
     *
     * Driven off the *incoming* track's position rather than off a clock, so a
     * pause parks the transition where it stands and resuming picks it back up
     * — no timer to reconcile, and neither player left hanging at half volume
     * while the other waits.
     */
    private fun driveFade() {
        val out = outgoing ?: return bail()
        val player = incoming ?: return bail()
        // "Sleep after this song" set mid-blend, before the handoff: the song
        // meant is the outgoing one, so the incoming track is ramped away and
        // the next tick's planning runs the sleep fade-out on what is left of
        // the outgoing one. See [SleepFade].
        if (SleepFade.dropsBlend(SleepTimer.afterTrack.value, handedOff)) {
            TrackLog.d(TAG, "sleep timer set mid-blend: dropping the incoming track")
            return bail()
        }
        // The incoming track gets the same say over the length as the outgoing
        // one did, so a long crossfade into a short track tightens rather than
        // swallowing it. Its duration is often still unknown when the fade
        // starts — the stream is only being opened — so this is read every tick
        // and simply narrows the span once the answer arrives. Capped only by
        // the incoming track's own length, not by [configuredFadeMs] — a Smart
        // Fade plan already sized itself independently of that setting, and
        // may be running with it at zero.
        // Measured from where the incoming track was *cued*, not from zero. A
        // Automix plan can drop it in mid-arrangement, and reading its raw
        // position as elapsed-fade would put a cue at 0:45 instantly past the
        // end of an 8-second fade — finishing the blend on its first tick and
        // landing as an abrupt cut, which is precisely the failure a cued
        // transition is supposed to avoid.
        val span = effectiveFadeSpan(player)
        // From the audible start: through a covered lead-in the elapsed time
        // stays at zero, so the outgoing track holds full level over the
        // incoming silence and the handoff comes over incoming audio.
        val sinceAudible = (inClock.read(player) - audibleCueMs).toFloat()
        val elapsed = sinceAudible.coerceAtLeast(0f)
        // Advanced: [fadeMs] is outgoing time, and a stretched incoming track
        // covers `rate` times as much of its own timeline in it — unscaled, a
        // 4% stretch finished the blend 4% early and left the incoming drop
        // landing after it rather than on its end.
        val wallSpan = if (render.advanced) span * mediaRatio.toFloat() else span.toFloat()
        val incomingProgress = (elapsed / wallSpan).coerceIn(0f, 1f)
        // Duration/decoder timing can put the real file end ahead of the
        // analysed anchor. In that case the outgoing deck must still reach
        // zero before its final sample instead of remaining loud and appearing
        // to stop. Normally this is zero and incoming timing remains authority.
        // Through [outClock], not the raw report: near the file end this term leads the
        // blend, and the raw position only moves every ~280ms (see [PositionClock]). Read
        // raw, the faders and the AutoMix artwork reveal advanced in quarter-second lurches.
        val outRemaining = out.duration.takeIf { it != C.TIME_UNSET && it > 0L }
            ?.minus(outClock.read(out).toLong())
        val endDrivenProgress = outRemaining?.let {
            ((span - it).toFloat() / span).coerceIn(0f, 1f)
        } ?: 0f
        val progress = maxOf(incomingProgress, endDrivenProgress, fadePeak)
        fadePeak = progress

        // Before the handoff the session is still the outgoing player, so a
        // failure on the incoming one would otherwise go unheard: its position
        // stops, the blend parks at whatever mix it had reached, and the
        // outgoing track runs out under it.
        if (!handedOff && player.playbackState == Player.STATE_IDLE) return bail()

        // Faders act at the speaker; everything in the DSP chain — the filters
        // and the headroom trim — acts where each sink is writing, its lead
        // ahead of that. So those are aimed at the blend as it will be when the
        // audio they touch is played, each side by its own lead.
        // Through a covered lead-in a sink's lead reaches into the fade only
        // by what it runs past the audible start: audio still written over
        // the incoming silence gets no filter and no headroom trim.
        val incomingAhead = FadeSpan.leadPastStart(tracks.incomingLeadMs().toFloat(), sinceAudible)
        val outgoingAhead = FadeSpan.leadPastStart(tracks.outgoingLeadMs().toFloat(), sinceAudible)
        val incomingAt = ((elapsed + incomingAhead) / wallSpan).coerceIn(0f, 1f)
        val outgoingAt = (progress + outgoingAhead / span.toFloat()).coerceIn(0f, 1f)

        val rise = mixRise(progress)
        val fall = mixFall(progress)
        player.volume = rise
        out.volume = if (ranOn(out)) 0f else fall
        onBlendHeadroom(
            headroomFor(mixRise(outgoingAt), outgoingLevel(elapsed / wallSpan + outgoingAhead / span.toFloat(), wallSpan)),
        )
        if (render.phaseLock) holdPhase(out, player, progress)

        // The midpoint, or sooner if the outgoing track is about to run out
        // from under it: until the handoff its queue still runs on past the
        // track, and reaching the end would start the next item — the very
        // song fading in — a second time on the player that is leaving.
        val visualEnd = wallSpan / 1000.0
        val visualTime = progress * wallSpan / 1000.0
        if (!handedOff && (progress >= render.handoffAt || (outRemaining != null && outRemaining <= HANDOFF_GUARD_MS))) {
            if (!handOff(out, player, visualTime, visualEnd)) return
        }
        AutoMixVisualFeed.advance(visualGeneration, visualTime, visualEnd)
        if (progress >= 1f) AutoMixVisualFeed.complete(visualGeneration)
        publishBlend(out, player)
        // The incoming duration often arrives after the view went up, tightening
        // the span: redrawn when it moves, or the overlap stays planned-length and
        // the progress, measured against the real span, runs ahead of it.
        if (span != mixViewSpanMs && mixViewIds != null) publishMixView(out, player)
        if (AppSettings.smartMixView.value != null) AppSettings.smartMixProgress.value = progress
        rideFilters(incomingAt, outgoingAt)

        // Finish when the fade runs its course or its setting is switched off.
        // The outgoing decoder ending is not completion: its final sample may
        // arrive early, and the incoming fader still has to finish rising.
        // Checked against the
        // setting that actually started it — a Automix normally runs with
        // [configuredFadeMs] at zero, and reading that as "turned off" would
        // end every Automix on its first tick.
        val settingSwitchedOff = if (smartFadeActive) {
            !AppSettings.smartFadeEnabled.value
        } else {
            configuredFadeMs() <= 0L
        }
        // An echo out rings past the end of the blend, carried by the outgoing
        // player's own silenced audio, so that player is kept until its tail
        // has been heard out.
        val tailDone = !render.echo || elapsed / wallSpan >= render.echoAt + render.echoTailMs / wallSpan
        val done = (progress >= 1f && tailDone) || settingSwitchedOff
        if (done) {
            // A blend cut short before its midpoint still ends on the incoming
            // track — it is the one playing on, and what [finish] keeps.
            if (!handOff(out, player)) return
            finish()
        }
    }

    /**
     * Tells the scrubber where the blend's beats fall, and whether it is moving.
     *
     * The grid comes from whichever side the listener is hearing more of —
     * the outgoing track until the handoff, the incoming one after — at the
     * rate it is actually playing: the listener's speed, and for the incoming
     * side the beatmatch stretch on top. On a beatmatched pair both grids
     * agree anyway; on one that isn't, this follows the dominant track.
     *
     * Computed every fade tick but *published* only when it has moved: the
     * scrubber runs its own beat clock and only leans on this anchor, so
     * re-sending the same grid thirty times a second just wakes every
     * collector for nothing. A new value goes out when the tempo changes, the
     * anchor drifts past [ANCHOR_TOLERANCE_NANOS] — a pause, a stall, the
     * grid moving to the other song — or playback starts or stops.
     */
    private fun publishBlend(out: ExoPlayer, into: ExoPlayer, force: Boolean = false) {
        if (!smartFadeActive) return
        val session = if (handedOff) into else out
        val playing = session.isPlaying
        val last = AppSettings.smartMixBlend.value
        // A paused blend's grid is frozen along with its players; re-deriving
        // it against a clock that keeps running would only slide the anchor.
        if (!force && last != null && !playing && !last.playing) return

        // Placed with [beatAt], the grid the phase lock itself steers by: beats
        // counted within the analyzer's downbeat bars, not off one interval from
        // the first beat. That constant grid drifts — a 0.1% tempo error is
        // 180ms three minutes in, a third of a beat, right where a blend runs —
        // so the pulse sat visibly off audio the lock had put exactly on it.
        // The rate is each player's real speed, which includes any phase-lock
        // nudge in flight rather than the stretch it was armed with.
        val sides = if (handedOff) {
            listOf(incomingAnalysis to into, outgoingAnalysis to out)
        } else {
            listOf(outgoingAnalysis to out, incomingAnalysis to into)
        }
        var beatMs = 0f
        var anchor = 0L
        for ((analysis, player) in sides) {
            if (!beatAt(analysis, positionMs(player) / 1000.0)) continue
            val rate = player.playbackParameters.speed.toDouble().takeIf { it > 0.0 } ?: 1.0
            val sinceBeat = beatScratch[0]
            beatMs = (beatScratch[1] * 1000.0 / rate).toFloat()
            anchor = System.nanoTime() - (sinceBeat / rate * 1e9).toLong()
            break
        }
        if (!force && last != null && last.playing == playing && sameGrid(last, beatMs, anchor)) return
        AppSettings.smartMixBlend.value = MixBlend(
            beatMs = beatMs,
            beatAnchorNanos = anchor,
            playing = playing,
        )
    }

    /**
     * The overlap on each track's own timeline, as the mix popup draws it,
     * and the context shown either side of it. Sized from the span the fade
     * really runs on (see [FadeSpan]), so the popup's progress fills it in step
     * with the blend.
     */
    private class MixGeometry(val outStart: Double, val outEnd: Double, val inStart: Double, val inEnd: Double, val ratio: Double) {
        val outSpan get() = outEnd - outStart
        val context get() = outSpan * MIX_VIEW_CONTEXT
        val outFrom get() = outStart - context
        val outTo get() = outEnd + context
        val inFrom get() = inStart - context * ratio
        val inTo get() = inEnd + context * ratio
    }

    private fun mixGeometry(spanMs: Long): MixGeometry {
        val (outStart, outEnd) = FadeSpan.outgoingOverlap(fadeEndMs, audibleFadeMs, spanMs)
        val ratio = if (render.advanced) mediaRatio else 1.0
        val inStart = audibleCueMs / 1000.0
        return MixGeometry(outStart, outEnd, inStart, inStart + (outEnd - outStart) * ratio, ratio)
    }

    /** A decoded waveform and the stretch of its track, in seconds, it covers. */

    /**
     * The waveforms for the next transition. Decoded ahead of it — see
     * [prefetchMixWaves] — so the popup has them the moment the blend starts.
     */
    private var outgoingWave: MixDeckWave? = null
    private var incomingWave: MixDeckWave? = null

    /** Which pair [mixViewJob] is decoding, so a tick does not start it twice. */
    private var mixWavePair: String? = null

    /**
     * The windows [mixViewJob] is decoding. A replan of the same pair can move
     * them past what that decode covers; it is then restarted, not left to
     * publish the old window.
     */
    private var mixWaveRequest: MixWaveRequest? = null

    /** Bumped for each [mixViewJob], so one that was replaced publishes nothing. */
    private var mixWaveGeneration = 0

    /** The media ids [mixViewJob] has still to decode, which the popup shows as skeletons. */
    /** Each deck's waveform still decoding: per deck, since one song can be on both. */
    private var pendingOutWave = false
    private var pendingInWave = false

    /**
     * When a media id's waveform last failed to decode. Held off for
     * [MIX_WAVE_RETRY_MS] rather than retried on the next tick, which with the
     * popup open would be four failing decodes a second.
     */
    private val failedWaveAt = mutableMapOf<String, Long>()

    private fun waveFailedRecently(id: String) =
        failedWaveAt[id]?.let { SystemClock.elapsedRealtime() - it < MIX_WAVE_RETRY_MS } == true

    /**
     * Decodes both waveforms the mix popup will draw, once the next
     * transition is [MIX_PREFETCH_MS] away. Padded beyond the popup's own
     * context, since the plan can still shift a little before it arms; the
     * popup places each waveform by its time, so the extra is simply offscreen.
     *
     * Only the windows themselves are decoded, never the whole file, and on a
     * background thread long before they are needed: a blend can be over in
     * a few seconds, which is less than a decode deep into a file can take.
     */
    private fun prefetchMixWaves(
        outItem: MediaItem,
        inItem: MediaItem,
        outDurationMs: Long,
        inDurationMs: Long,
        outStart: Double,
        outEnd: Double,
        inStart: Double,
        ratio: Double,
        /** Each side on its own: the popup's preview decodes a track as soon as that one is measured. */
        wantOut: Boolean = true,
        wantIn: Boolean = true,
    ) {
        val span = (outEnd - outStart).coerceAtLeast(0.5)
        val pad = span * MIX_VIEW_CONTEXT + MIX_PREFETCH_PAD_SECONDS
        val outFrom = (outStart - pad).coerceAtLeast(0.0)
        val outTo = outEnd + pad
        val inFrom = (inStart - pad * ratio).coerceAtLeast(0.0)
        val inTo = inStart + (span + pad) * ratio
        val pair = "${outItem.mediaId}->${inItem.mediaId}"
        if (mixWavePair != null && mixWavePair != pair) failedWaveAt.clear()
        val outReady = !wantOut || waveFailedRecently(outItem.mediaId) ||
            outgoingWave?.covers(outItem.mediaId, analysisFor(outItem).measuredOn, outFrom + MIX_PREFETCH_PAD_SECONDS, outTo - MIX_PREFETCH_PAD_SECONDS) == true
        val inReady = !wantIn || waveFailedRecently(inItem.mediaId) ||
            incomingWave?.covers(inItem.mediaId, analysisFor(inItem).measuredOn, inFrom + MIX_PREFETCH_PAD_SECONDS, inTo - MIX_PREFETCH_PAD_SECONDS) == true
        if (outReady && inReady) return
        val request = MixWaveRequest(pair, outFrom, outTo, inFrom, inTo, decodeOut = !outReady, decodeIn = !inReady)
        if (mixViewJob?.isActive == true && mixWaveRequest?.serves(request, MIX_PREFETCH_PAD_SECONDS) == true) return
        mixViewJob?.cancel()
        mixWavePair = pair
        mixWaveRequest = request
        val generation = ++mixWaveGeneration
        pendingOutWave = !outReady
        pendingInWave = !inReady
        republishWaves()
        mixViewJob = scope.launch {
            suspend fun wave(item: MediaItem, durationMs: Long, from: Double, to: Double): MixDeckWave? =
                withContext(Dispatchers.IO) {
                    // The copy the bands are read off, before the decode: what reuse is keyed on.
                    val rendition = analysisFor(item).measuredOn
                    val began = SystemClock.elapsedRealtime()
                    val bins = ((to - from) * MIX_WAVE_BINS_PER_SECOND).toInt().coerceIn(64, MIX_WAVE_MAX_BINS)
                    val bands = runCatching { mixWaveform(item, durationMs, from, to, bins) }
                        // The id redacted, and the exception by type only: a local
                        // track's id, and the message about it, can be its file path.
                        .onFailure {
                            TrackLog.w(TAG, "mix waveform failed for ${TrackLog.idForLog(item.mediaId)}: ${it::class.java.simpleName}")
                        }
                        .getOrNull()
                    TrackLog.d(
                        TAG,
                        "mix waveform ${TrackLog.idForLog(item.mediaId)} " +
                            String.format(Locale.ROOT, "%.1f-%.1fs", from, to) +
                            ": ${if (bands == null) "none" else "ok"} in ${SystemClock.elapsedRealtime() - began}ms",
                    )
                    bands?.let { MixDeckWave(item.mediaId, rendition, from, to, it) }
                }
            // A decode can outlive the cancel that replaced it: what it brings
            // back is then for a window no longer planned, and is dropped.
            if (!outReady) {
                val decoded = wave(outItem, outDurationMs, outFrom, outTo)
                if (generation != mixWaveGeneration) return@launch
                outgoingWave = decoded
                if (decoded == null) failedWaveAt[outItem.mediaId] = SystemClock.elapsedRealtime()
                pendingOutWave = false
                republishWaves()
            }
            if (!inReady) {
                val decoded = wave(inItem, inDurationMs, inFrom, inTo)
                if (generation != mixWaveGeneration) return@launch
                incomingWave = decoded
                if (decoded == null) failedWaveAt[inItem.mediaId] = SystemClock.elapsedRealtime()
                pendingInWave = false
                republishWaves()
            }
        }
    }

    /** Puts whatever waveforms have arrived into the views the popup can be showing. */
    private fun republishWaves() {
        AppSettings.smartMixView.value?.let { AppSettings.smartMixView.value = withWaves(it, mixViewIds) }
        AppSettings.smartMixPreview.value?.let { AppSettings.smartMixPreview.value = withWaves(it, mixPreviewIds) }
    }

    /** [view] with the decoded waveforms of [ids] in, and each deck marked while its own is still coming. */
    private fun withWaves(view: MixTransitionView, ids: Pair<String, String>?): MixTransitionView {
        fun MixDeck.with(wave: MixDeckWave?, id: String?, pending: Boolean): MixDeck {
            val decoded = if (wave != null && wave.mediaId == id) {
                withWave(wave.bands.low, wave.bands.mid, wave.bands.high, wave.from, wave.to)
            } else {
                this
            }
            return decoded.withDecoding(id != null && pending)
        }
        return view.withDecks(
            view.outgoing.with(outgoingWave, ids?.first, pendingOutWave),
            view.incoming.with(incomingWave, ids?.second, pendingInWave),
        )
    }

    /** The media ids of the blend [AppSettings.smartMixView] is showing. */
    private var mixViewIds: Pair<String, String>? = null

    /** The fade span the published mix view was drawn on, so [driveFade] redraws it if that span moves. */
    private var mixViewSpanMs = 0L

    /** The media ids of the pair [AppSettings.smartMixPreview] lays out. */
    private var mixPreviewIds: Pair<String, String>? = null

    /** When [AppSettings.smartMixPreview] was last planned, so one nothing is planning any more is let go. */
    private var mixPreviewAt = 0L

    /** What the last preview showed, so a tick that changes nothing does not republish it. */
    private var mixPreviewKey = ""

    /**
     * Lays the next transition out for a mix popup opened by hand between
     * blends: the same decks, frame and faders the blend will show, from the
     * plan as it stands. Only while the popup is up — nobody else reads it —
     * and its waveforms are decoded now rather than [MIX_PREFETCH_MS] out,
     * because someone is looking.
     *
     * A side still being measured goes out flagged and without numbers, and
     * the popup draws a skeleton for it; the frame it sits in may still move
     * as that measurement lands.
     */
    private fun publishMixPreview(
        currentItem: MediaItem,
        nextItem: MediaItem,
        duration: Long,
        nextDuration: Long,
        currentAnalysis: TrackAnalysis,
        nextAnalysis: TrackAnalysis,
        state: SmartAnalysis,
        plan: TransitionPlan,
        advanced: Boolean,
    ) {
        if (!AppSettings.mixViewOpen.value || AppSettings.smartMixView.value != null) return
        mixPreviewAt = SystemClock.elapsedRealtime()
        // The audible overlap, as the blend will draw it: a covered lead-in
        // is silence on the incoming side, with nothing fading over it.
        val leadIn = plan.coveredLeadInSeconds.coerceIn(0.0, plan.fadeSeconds)
        val outStart = plan.transitionStart + leadIn
        val outEnd = maxOf(plan.transitionEnd, outStart + 0.5)
        val inStart = plan.incomingCueTime + leadIn
        val ratio = plan.incomingPlaybackRate / plan.outgoingPlaybackRate.coerceAtLeast(0.01)
        val geometry = MixGeometry(outStart, outEnd, inStart, inStart + (outEnd - outStart) * ratio, ratio)
        val currentAnalysing = state.current == TrackAnalysisState.WAITING || state.current == TrackAnalysisState.ANALYSING
        val nextAnalysing = state.next == TrackAnalysisState.WAITING || state.next == TrackAnalysisState.ANALYSING
        val beatSeconds = if (currentAnalysis.isUsable) plan.beatSeconds else 0.0
        val beats = if (beatSeconds > 0) (geometry.outSpan / beatSeconds).roundToInt() else 0

        // Before the waveforms, so a decode that starts now is marked on the decks below.
        prefetchMixWaves(
            currentItem, nextItem, duration, nextDuration, outStart, outEnd, inStart, ratio,
            wantOut = currentAnalysis.isUsable,
            wantIn = nextAnalysis.isUsable,
        )

        val ids = currentItem.mediaId to nextItem.mediaId
        val key = "${ids.first}|${ids.second}|${round(outStart * 20)}|${round(outEnd * 20)}|${round(inStart * 20)}|" +
            "$beats|$currentAnalysing|$nextAnalysing|${currentAnalysis.bpm}|${nextAnalysis.bpm}|" +
            "${currentAnalysis.key}|${nextAnalysis.key}|${plan.transitionStyle}|${plan.bassSwap}"
        if (key == mixPreviewKey && mixPreviewIds == ids && AppSettings.smartMixPreview.value != null) return
        mixPreviewKey = key

        // The plan's own fader curves, through the same code the blend will
        // ride them with. Swapped in and straight back out on this thread:
        // [render] is only read by the blend, and no blend is running while
        // there is a plan to preview.
        val planned = renderFor(plan, advanced)
        val running = render
        render = planned
        val samples = MIX_VIEW_FADER_POINTS
        val audibleMs = FadeSpan.audible(plan.fadeMs, 0L, (plan.coveredLeadInSeconds * 1000).roundToLong()).first
        val wallSpan = (audibleMs * if (planned.advanced) ratio else 1.0).toFloat()
        val fadeOut: FloatArray
        val fadeIn: FloatArray
        try {
            fadeOut = FloatArray(samples) { outgoingLevel(it / (samples - 1f), wallSpan).coerceIn(0f, 1f) }
            fadeIn = FloatArray(samples) { mixRise(it / (samples - 1f)).coerceIn(0f, 1f) }
        } finally {
            render = running
        }

        fun deck(item: MediaItem, analysis: TrackAnalysis, durationMs: Long, analysing: Boolean, from: Double, to: Double) = MixDeck(
            title = item.mediaMetadata.title?.toString().orEmpty(),
            artist = item.mediaMetadata.artist?.toString().orEmpty(),
            artworkUrl = item.mediaMetadata.artworkUri?.toString(),
            bpm = if (analysis.isUsable) analysis.bpm else 0.0,
            key = if (analysis.isUsable) analysis.key else "",
            durationMs = durationMs.takeIf { it > 0L } ?: (analysis.duration * 1000).roundToLong(),
            waveStart = from,
            waveEnd = to,
            analysing = analysing,
        )

        mixPreviewIds = ids
        AppSettings.smartMixPreview.value = withWaves(
            MixTransitionView(
                outgoing = deck(currentItem, currentAnalysis, duration, currentAnalysing, geometry.outFrom, geometry.outTo),
                incoming = deck(nextItem, nextAnalysis, nextDuration, nextAnalysing, geometry.inFrom, geometry.inTo),
                outStart = outStart,
                outEnd = outEnd,
                inStart = geometry.inStart,
                inEnd = geometry.inEnd,
                beats = beats,
                beatMarks = beatMarks(currentAnalysis, outStart, outEnd, beatSeconds),
                fadeOut = fadeOut,
                fadeIn = fadeIn,
                bassSwapAt = when {
                    plan.transitionStyle == TransitionStyle.DJ_FILTER &&
                        plan.filterVariant == FilterTransitionVariant.BASS_HANDOFF -> planned.filterSwapAtF
                    planned.bassSwap -> planned.swapAtF
                    else -> -1f
                },
            ),
            ids,
        )
    }

    /**
     * Lets the preview go once the popup is closed, a blend has taken over, or
     * nothing has planned the pair for a while — the queue ran out, a party
     * started, Automix was switched off. Only between blends: arming plans
     * nothing, and the preview is still the right picture until the blend
     * replaces it.
     */
    private fun expireMixPreview() {
        if (AppSettings.smartMixPreview.value == null) return
        val stale = phase == Phase.IDLE && SystemClock.elapsedRealtime() - mixPreviewAt > MIX_PREVIEW_STALE_MS
        if (AppSettings.mixViewOpen.value && AppSettings.smartMixView.value == null && !stale) return
        AppSettings.smartMixPreview.value = null
        mixPreviewIds = null
        mixPreviewKey = ""
    }

    /** Beats inside [outStart]..[outEnd] on [analysis]'s grid, as fractions of it, for the popup's grid lines. */
    private fun beatMarks(analysis: TrackAnalysis, outStart: Double, outEnd: Double, beatSeconds: Double): FloatArray {
        if (beatSeconds <= 0) return FloatArray(0)
        val span = outEnd - outStart
        val anchor = analysis.downbeats.lastOrNull { it <= outStart } ?: outStart
        val first = anchor + ceil((outStart - anchor) / beatSeconds) * beatSeconds
        return generateSequence(first) { it + beatSeconds }
            .takeWhile { it <= outEnd + 1e-6 }
            .map { ((it - outStart) / span).toFloat() }
            .toList().toFloatArray()
    }

    /**
     * Lays the blend just started out for the mix popup: both tracks' cards,
     * where the overlap sits on each timeline, its beats and the faders it
     * will ride, with whichever waveforms have already been decoded.
     */
    private fun publishMixView(out: ExoPlayer, into: ExoPlayer) {
        val plan = planInFlight ?: return
        // The item armed when the fade began, not the outgoing player's
        // position now: after the handoff an unheld outgoing player can move
        // on into the incoming track, and its deck must keep the outgoing
        // track's card beside the outgoing analysis.
        val armed = outgoingItemIndex.takeIf { it in 0 until out.mediaItemCount }
        val outItem = armed?.let(out::getMediaItemAt) ?: out.currentMediaItem ?: return
        val outMoved = armed != null && out.currentMediaItemIndex != armed
        val inItem = into.currentMediaItem ?: return
        val span = effectiveFadeSpan(into)
        mixViewSpanMs = span
        val geometry = mixGeometry(span)
        val outStart = geometry.outStart
        val outEnd = geometry.outEnd
        val outSpan = geometry.outSpan
        val beatSeconds = plan.beatSeconds
        val beats = if (beatSeconds > 0) (outSpan / beatSeconds).roundToInt() else 0
        val marks = beatMarks(outgoingAnalysis, outStart, outEnd, beatSeconds)
        val wallSpan = (span * if (render.advanced) mediaRatio else 1.0).toFloat()
        val samples = MIX_VIEW_FADER_POINTS
        val fadeOut = FloatArray(samples) { outgoingLevel(it / (samples - 1f), wallSpan).coerceIn(0f, 1f) }
        val fadeIn = FloatArray(samples) { mixRise(it / (samples - 1f)).coerceIn(0f, 1f) }

        fun deck(item: MediaItem, player: ExoPlayer?, analysis: TrackAnalysis, from: Double, to: Double) = MixDeck(
            title = item.mediaMetadata.title?.toString().orEmpty(),
            artist = item.mediaMetadata.artist?.toString().orEmpty(),
            artworkUrl = item.mediaMetadata.artworkUri?.toString(),
            bpm = analysis.bpm,
            key = analysis.key,
            durationMs = player?.duration?.takeIf { it != C.TIME_UNSET && it > 0L }
                ?: (analysis.duration * 1000).roundToLong(),
            waveStart = from,
            waveEnd = to,
        )

        AppSettings.smartMixProgress.value = 0f
        mixViewIds = outItem.mediaId to inItem.mediaId
        // The blend is the picture from here; a popup opened on the plan moves onto it.
        AppSettings.smartMixPreview.value = null
        mixPreviewIds = null
        mixPreviewKey = ""
        AppSettings.smartMixView.value = MixTransitionView(
            // A player that moved on reports the next item's length, so the
            // outgoing deck then takes its length from its analysis.
            outgoing = deck(outItem, out.takeUnless { outMoved }, outgoingAnalysis, geometry.outFrom, geometry.outTo),
            incoming = deck(inItem, into, incomingAnalysis, geometry.inFrom, geometry.inTo),
            outStart = outStart,
            outEnd = outEnd,
            inStart = geometry.inStart,
            inEnd = geometry.inEnd,
            beats = beats,
            beatMarks = marks,
            fadeOut = fadeOut,
            fadeIn = fadeIn,
            bassSwapAt = when {
                render.style == TransitionStyle.DJ_FILTER && render.filterVariant == FilterTransitionVariant.BASS_HANDOFF ->
                    render.filterSwapAtF
                render.bassSwap -> render.swapAtF
                else -> -1f
            },
        )
        republishWaves()
    }

    private fun clearMixView() {
        mixViewJob?.cancel()
        mixViewJob = null
        mixWavePair = null
        mixWaveRequest = null
        mixWaveGeneration++
        mixViewIds = null
        outgoingWave = null
        incomingWave = null
        pendingOutWave = false
        pendingInWave = false
        failedWaveAt.clear()
        AppSettings.smartMixView.value = null
    }

    /** Whether [beatMs] and [anchor] describe the grid [last] already published, to within a tick's jitter. */
    private fun sameGrid(last: MixBlend, beatMs: Float, anchor: Long): Boolean {
        if (beatMs <= 0f || last.beatMs <= 0f) return beatMs <= 0f && last.beatMs <= 0f
        if (abs(beatMs - last.beatMs) > beatMs * TEMPO_TOLERANCE) return false
        val beatNanos = (beatMs * 1_000_000.0).toLong().coerceAtLeast(1L)
        // Distance between the two anchors, the short way round one beat.
        val offset = Math.floorMod(anchor - last.beatAnchorNanos, beatNanos)
        return minOf(offset, beatNanos - offset) <= ANCHOR_TOLERANCE_NANOS
    }

    /**
     * Starts [Phase.SLEEP_FADE]: the track playing right now is faded to
     * silence on its own, over `fade` ms — the same span a real transition
     * into the next track would have spent on this side of the blend — and
     * then paused.
     *
     * Deliberately not [begin] with a no-op standby. [begin] loads the queue
     * onto the idle player and starts it silently so it is ready to take over
     * at the handoff; none of that should happen here; there is no handoff
     * coming, and preparing a second decoder just to throw it away the moment
     * the fade ends wastes exactly the work this exists to skip.
     */
    private fun beginSleepFadeOut(fade: Long) {
        val out = active()
        sleepFadeMs = fade.coerceAtLeast(1L)
        sleepFadeStartPositionMs = out.currentPosition
        sleepFadeStartGain = out.volume
        outgoing = out
        incoming = null
        handedOff = false
        TrackLog.d(TAG, "sleep timer due: fading out over ${fade}ms instead of transitioning")
        phase = Phase.SLEEP_FADE
    }

    /**
     * The fade-out proper. Mirrors [driveFade]'s curve on the outgoing side —
     * same [fallGain], same position-driven progress — but there is no
     * incoming track to weigh it against, so the span is simply [sleepFadeMs].
     */
    private fun driveSleepFade() {
        val out = outgoing ?: return finishSleepFade()
        // The listener turned the timer off mid-fade — nothing left to do but
        // hand the track back at full volume and let ordinary transition
        // logic resume next tick.
        if (!SleepTimer.afterTrack.value) {
            out.volume = 1f
            outgoing = null
            phase = Phase.IDLE
            return
        }
        val elapsed = (out.currentPosition - sleepFadeStartPositionMs).coerceAtLeast(0L)
        val progress = (elapsed.toFloat() / sleepFadeMs).coerceIn(0f, 1f)
        out.volume = sleepFadeStartGain * fallGain(progress)
        val done = progress >= 1f ||
            out.playbackState == Player.STATE_ENDED ||
            out.playbackState == Player.STATE_IDLE
        if (done) finishSleepFade()
    }

    /** Pauses the track the fade-out was run on and retires the timer that asked for it. */
    private fun finishSleepFade() {
        outgoing?.pause()
        outgoing?.volume = 1f
        SleepTimer.cancel()
        outgoing = null
        phase = Phase.IDLE
    }

    /** Ramps the outgoing track away rather than cutting it, so an interruption has no click in it. */
    private fun driveBail() {
        val leaving = leavingOnBail()
        if (leaving == null) {
            finish()
            return
        }
        val progress = (SystemClock.elapsedRealtime() - bailStartedAt).toFloat() / BAIL_MS
        if (progress < 1f) {
            val fall = if (leaving === outgoing && ranOn(leaving)) 0f else bailFromGain * fallGain(progress)
            leaving.volume = fall
            onBlendHeadroom(headroomFor(1f, fall))
            return
        }
        finish()
    }


    // ---- The loop mix -------------------------------------------------------
    //
    // Automix's top rung (see [LoopMix]): both songs loop instrumental bars
    // while one tempo ramps from the outgoing song's to the incoming one's,
    // rendered inside the outgoing player's sink by [LoopMixRenderer] so the
    // takeover is sample-exact and the two decks can't drift apart. Tried
    // before any blend; a pair it can't do (no grid, no instrumental bars, a
    // video, a source-backed copy, a speed other than 1x) gets the planner's
    // blend, filter mix or crossfade exactly as before.

    private var loopSession: LoopMixSession? = null
    private var loopBuildJob: Job? = null
    private var loopAlignJob: Job? = null

    /** Alignment attempts started for the loop mix in flight; see [LoopAlignmentState.retryAfterAttempt]. */
    private var loopAlignAttempts = 0

    /** The pair (and analyses) the cached loop plan belongs to, and that plan; null when none is possible. */
    private var loopPlanKey: String? = null
    private var loopPlanned: LoopMix.Plan? = null

    /** The earliest loop start [loopPlanned] was searched from, in track seconds. */
    private var loopPlanEarliestSec = 0.0

    private var lastLoopVerdict = ""
    private var loopIncomingStarted = false
    private var lastLoopPositionMs = -1L

    /** Which deck [lastLoopPositionMs] was read off: the incoming one once [handedOff]. */
    private var lastLoopPositionIncoming = false
    private var lastLoopAnnounceAt = 0L
    private var lastLoopBeat = -1

    /** Synced-lyric spans per media id, once asked: [LyricSpans.spans] null when the song has none. */
    private class LyricSpans(val spans: List<LoopMix.Span>?)

    private val lyricSpans = java.util.concurrent.ConcurrentHashMap<String, LyricSpans>()

    /** When a media id's lyrics were last asked for, with synced lyrics on or off, and how often. */
    private class LyricAsk(val at: Long, val synced: Boolean, val tries: Int)
    private val lyricsAsked = java.util.concurrent.ConcurrentHashMap<String, LyricAsk>()

    /**
     * Asks for [item]'s synced lyrics; a loop they vouch for needs no vocal mask.
     * Once, unless the answer was none: that may have been a timeout or synced
     * lyrics being off, so it is asked again when that setting changes, and a
     * few times more after [LYRIC_RETRY_MS]. Until an answer comes, the last
     * one (or the mask) stands.
     */
    private fun askLyrics(item: MediaItem, durationMs: Long) {
        val id = item.mediaId
        val synced = AppSettings.syncedLyrics.value
        val now = SystemClock.elapsedRealtime()
        val last = lyricsAsked[id]
        if (last != null) {
            val settingChanged = last.synced != synced
            val answeredNone = lyricSpans[id]?.let { it.spans == null } == true
            val retry = settingChanged ||
                (answeredNone && last.tries < LYRIC_RETRIES && now - last.at >= LYRIC_RETRY_MS)
            if (!retry) return
            synchronized(lyricsAsked) { lyricsAsked[id] = LyricAsk(now, synced, if (settingChanged) 1 else last.tries + 1) }
        } else {
            synchronized(lyricsAsked) { lyricsAsked[id] = LyricAsk(now, synced, 1) }
        }
        val ask = lyricsAsked[id]
        scope.launch(Dispatchers.IO) {
            val lines = runCatching { syncedLines(item, durationMs) }.getOrNull()
            // Only line-synced lyrics say where a voice is; plain text says nothing about time.
            val spans = lines?.takeIf { found -> found.count { it.timeMs > 0 } >= 4 }?.let { found ->
                LoopMix.sungSpans(
                    found.map { line ->
                        val end = line.sungUntilMs ?: line.words.lastOrNull()?.endMs
                        LoopMix.Line(line.timeMs, end, blank = line.isGap || line.text.isBlank())
                    },
                    // Background vocals are voices too: a loop in a background-only
                    // stretch must not pass on the lead lines alone.
                    background = found.mapNotNull { line ->
                        line.background?.let { bg ->
                            val start = bg.words.firstOrNull()?.startMs ?: bg.timeMs.takeIf { it > 0 } ?: line.timeMs
                            val end = bg.sungUntilMs ?: bg.words.lastOrNull()?.endMs
                            LoopMix.Line(start, end, blank = bg.text.isBlank())
                        }
                    },
                )
            }
            // An answer to a request a newer one superseded must not replace the newer one's.
            // Checked and published in one step: a newer request can't slip in between.
            synchronized(lyricsAsked) { if (lyricsAsked[id] === ask) lyricSpans[id] = LyricSpans(spans) }
        }
    }

    /** Why [current] -> [next] can't be a loop mix right now, or null when it can. */
    private fun loopRefusalFor(player: ExoPlayer, current: MediaItem, next: MediaItem, state: SmartAnalysis): String? = when {
        !LoopMixRenderer.available -> "no renderer"
        !VideoRowAutomix.mayLoop(current.isVideoOrigin, next.isVideoOrigin) -> "a music-video row"
        AppSettings.playbackSpeed.value != 1f -> "playback speed is not 1x"
        player.skipSilenceEnabled -> "skip silence is on"
        SleepTimer.afterTrack.value -> "sleep timer"
        state.current != TrackAnalysisState.ANALYSED || state.next != TrackAnalysisState.ANALYSED -> "waiting on analysis"
        !AutomixModels.readiness().ready -> "models missing"
        isSourceBacked(current) || isSourceBacked(next) -> "analysed off another recording"
        isUpgraded(current) || isUpgraded(next) -> "playing an upgraded copy"
        loopPortOf(player)?.supportsLoopMix != true -> "this output can't take it"
        loopPortOf(standby()) == null -> "no standby sink"
        else -> null
    }

    /** A track whose analysis reads a matched YouTube recording rather than what plays. */
    private fun isSourceBacked(item: MediaItem): Boolean {
        val uri = item.localConfiguration?.uri ?: return true
        return uri.getQueryParameter("v") == null && uri.authority == "source"
    }

    /**
     * A track the quality upgrade moved onto another master. Its analysis and
     * the loop's decoded regions come from the original YouTube cut, and the
     * two timelines need not agree, so a loop would land off the beat by
     * whatever the offset is.
     */
    private fun isUpgraded(item: MediaItem): Boolean {
        val uri = item.localConfiguration?.uri ?: return false
        val tag = runCatching { QualityUpgrade.cacheTag(uri) }.getOrNull() ?: return false
        return tag == "hifi" || tag.startsWith("hifi-")
    }

    /**
     * The loop mix for [current] -> [next], planned once per pair and analysis,
     * or null when the pair gets none (see [noteLoopVerdict]).
     */
    private fun loopPlanFor(
        player: ExoPlayer,
        current: MediaItem,
        next: MediaItem,
        currentAnalysis: TrackAnalysis,
        nextAnalysis: TrackAnalysis,
        durationMs: Long,
        nextDurationMs: Long,
        state: SmartAnalysis,
    ): LoopMix.Plan? {
        val pair = "${current.mediaId}->${next.mediaId}"
        // What [noteLoopVerdict] logs: the next track by a stand-in, not its path.
        val logPair = "${current.mediaId}->${TrackLog.idForLog(next.mediaId)}"
        loopRefusalFor(player, current, next, state)?.let { why ->
            noteLoopVerdict(logPair, null, why)
            return null
        }
        askLyrics(current, durationMs)
        askLyrics(next, nextDurationMs)
        val outLyrics = lyricSpans[current.mediaId]
        val inLyrics = lyricSpans[next.mediaId]
        if (outLyrics == null || inLyrics == null) {
            noteLoopVerdict(logPair, null, "waiting on lyrics")
            return null
        }
        // The lyric snapshots too: a retry that finds timed lines replaces them, and must plan again.
        val key = "$pair|${System.identityHashCode(currentAnalysis)}|${System.identityHashCode(nextAnalysis)}" +
            "|$durationMs|$nextDurationMs|${System.identityHashCode(outLyrics)}|${System.identityHashCode(inLyrics)}"
        val cached = loopPlanned
        val earliestOutSec = player.currentPosition / 1000.0 + LOOP_SETUP_SECONDS
        // Kept while its loop is still far enough ahead to set up; a seek past
        // that plans again from the new playhead. A refusal is kept until a
        // seek back opens up part of the song it was never asked about.
        if (key == loopPlanKey && (
                if (cached == null) {
                    earliestOutSec >= loopPlanEarliestSec - LOOP_REPLAN_BACK_SECONDS
                } else {
                    cached.out.loopStart * 1000 - player.currentPosition >= LOOP_MIN_LEAD_MS
                }
                )
        ) {
            return cached
        }
        val why = StringBuilder()
        val plan = LoopMix.plan(
            out = currentAnalysis,
            outDuration = durationMs / 1000.0,
            inn = nextAnalysis,
            inDuration = nextDurationMs / 1000.0,
            earliestOutSec = earliestOutSec,
            sungOut = outLyrics.spans,
            sungIn = inLyrics.spans,
            why = why,
        )
        loopPlanKey = key
        loopPlanned = plan
        loopPlanEarliestSec = earliestOutSec
        val lyricsNote = "lyrics ${if (outLyrics.spans != null) "out" else "-"}/${if (inLyrics.spans != null) "in" else "-"}"
        noteLoopVerdict(logPair, plan, if (plan == null) "$why; $lyricsNote" else null)
        return plan
    }

    private fun noteLoopVerdict(pair: String, plan: LoopMix.Plan?, refusal: String?) {
        val verdict = "$pair: " + (plan?.let { "loop mix at ${"%.2f".format(Locale.ROOT, it.out.loopStart)}s · ${describeLoop(it)}" } ?: "no loop mix ($refusal)")
        if (verdict == lastLoopVerdict) return
        lastLoopVerdict = verdict
        TrackLog.d(TAG, "loop $verdict")
    }

    /** "out 4-bar, clear by lyrics · in 2-bar, clear by mask · 111 → 85 BPM over 11 bars". */
    private fun describeLoop(plan: LoopMix.Plan): String {
        val from = plan.out.bpm.roundToInt()
        val to = plan.targetBpm.roundToInt()
        val tempo = if (from == to) "$from BPM" else "$from → $to BPM over ${plan.rampBars} bars"
        val fold = when {
            plan.fold > 1 -> " (next in double time)"
            plan.fold < 1 -> " (next in half time)"
            else -> ""
        }
        fun side(pick: LoopMix.Pick): String {
            val by = when (pick.checkedBy) {
                LoopMix.Check.LYRICS -> "lyrics"
                LoopMix.Check.MASK -> "mask"
                LoopMix.Check.LYRICS_AND_MASK -> "lyrics + mask"
            }
            return "${pick.bars}-bar, clear by $by"
        }
        return "out ${side(plan.out)} · in ${side(plan.inn)} · $tempo$fold"
    }

    /**
     * Starts building the decks, [LOOP_ARM_LEAD_MS] before the loop: decoding
     * both regions and loading the renderer happen off the main thread, then
     * [armLoop] puts them on the sinks.
     */
    private fun beginLoop(
        out: ExoPlayer,
        plan: LoopMix.Plan,
        outItem: MediaItem,
        inItem: MediaItem,
        durationMs: Long,
        nextDurationMs: Long,
        outPlannedOn: String?,
        inPlannedOn: String?,
    ) {
        val into = standby()
        if (out === into) return
        val nextIndex = out.nextMediaItemIndex
        if (nextIndex == C.INDEX_UNSET) return
        val outPort = loopPortOf(out) ?: return
        val inPort = loopPortOf(into) ?: return
        endEase(clickless = false)
        phase = Phase.LOOP_ARMING
        smartFadeActive = true
        handedOff = false
        outgoing = out
        incoming = into
        outgoingItemIndex = out.currentMediaItemIndex
        armDeadline = SystemClock.elapsedRealtime() + LOOP_BUILD_TIMEOUT_MS
        armAutoMixVisual(out, into, nextIndex, (0 until out.mediaItemCount).map(out::getMediaItemAt))
        holdAtEnd(out)
        val sampleRate = outPort.sampleRate
        val inLevel = loopLevel(outItem, inItem)
        TrackLog.d(
            TAG,
            "loop build ${outItem.mediaId}->${TrackLog.idForLog(inItem.mediaId)} at ${sampleRate}Hz, loop at " +
                "${"%.2f".format(Locale.ROOT, plan.out.loopStart)}s, playhead ${out.currentPosition}ms",
        )
        // The built session until [armLoop] takes it: a skip or a timeout can
        // cancel this job after the worker built it and before the result
        // comes back, and the finally below is all that can close it then.
        val built = java.util.concurrent.atomic.AtomicReference<LoopMixSession?>()
        loopBuildJob = scope.launch {
            try {
                val began = SystemClock.elapsedRealtime()
                val session = withContext(Dispatchers.Default) {
                    runCatching {
                        LoopMixSession.build(plan, outItem.mediaId, inItem.mediaId, sampleRate, inLevel) { side, from, to ->
                            if (side == LoopMix.Side.OUT) {
                                loopRegion(outItem, durationMs, from, to, sampleRate, outPlannedOn)
                            } else {
                                loopRegion(inItem, nextDurationMs, from, to, sampleRate, inPlannedOn)
                            }
                        }
                    }.onFailure { TrackLog.w(TAG, "loop build failed", it) }.getOrNull()?.also(built::set)
                }
                if (phase != Phase.LOOP_ARMING || outgoing !== out) return@launch
                if (session == null) {
                    loopFallBack("the decks would not build")
                    return@launch
                }
                // Changed while the decks were building: bit-perfect allows no
                // blend of any kind, and the decks were built for 1x and a next track.
                loopArmRefusal(out, nextStillIncoming = true)?.let { why ->
                    loopBail(why, settle = false)
                    return@launch
                }
                // The sleep timer's fade took the volume while they built.
                if (SleepTimer.fadingOut) {
                    loopBail("the sleep timer is fading out", settle = false)
                    return@launch
                }
                // The queue may have changed under the build: the decks are for
                // [outItem] and [inItem], so both must still be where they were,
                // playing the streams the decks were decoded from.
                val liveNext = out.nextMediaItemIndex
                val liveOut = out.currentMediaItem
                val stillNext = liveOut != null && samePlayableEntry(outItem, liveOut) &&
                    LoopNextEntry.stillArmed(
                        out.repeatMode,
                        runCatching { out.getMediaItemAt(liveNext) }.getOrNull().takeIf { liveNext != C.INDEX_UNSET },
                        inItem,
                        ::samePlayableEntry,
                    )
                if (!stillNext) {
                    loopFallBack("the queue changed while the decks were building")
                    return@launch
                }
                // The deck is levelled like the incoming player as the gains stood
                // when the build began; one that resolved since would be heard as
                // a level step at the handover.
                if (levelMoved(session.inLevel, loopLevel(outItem, inItem))) {
                    loopFallBack("the loudness gain changed while the decks were building")
                    return@launch
                }
                TrackLog.d(TAG, "loop decks built in ${SystemClock.elapsedRealtime() - began}ms")
                outgoingItemIndex = out.currentMediaItemIndex
                // Still owned here until [armLoop] publishes it: one that throws
                // before then leaves the session to the finally below.
                try {
                    armLoop(session, out, into, liveNext, outPort, inPort)
                } finally {
                    if (loopSession === session) built.set(null)
                }
            } finally {
                built.getAndSet(null)?.close()
            }
        }
    }

    /** The decks are built: the incoming player loads its song, and both sinks are armed. */
    private fun armLoop(
        session: LoopMixSession,
        out: ExoPlayer,
        into: ExoPlayer,
        nextIndex: Int,
        outPort: LoopMixPort,
        inPort: LoopMixPort,
    ) {
        val items = (0 until out.mediaItemCount).map { out.getMediaItemAt(it) }
        queuedItemCount = items.size
        into.skipSilenceEnabled = false
        into.repeatMode = out.repeatMode
        into.shuffleModeEnabled = false
        into.setPlaybackSpeed(AppSettings.playbackSpeed.value)
        // Silent through its own sink until the handover, so the player's
        // volume stays where the listener's ear expects it.
        into.volume = 1f
        out.volume = 1f
        filters.open()
        onBlendHeadroom(1f)
        into.setMediaItems(items, nextIndex, (session.inStartTrack * 1000).roundToLong())
        items.getOrNull(nextIndex)?.let { item ->
            val after = into.nextMediaItemIndex
            val afterId = if (after == C.INDEX_UNSET) null else items.getOrNull(after)?.mediaId
            onArmIncoming(item, afterId)
        }
        into.playWhenReady = false
        inPort.armIncoming(LoopMixPort.InArm((session.handoverTrack * 1_000_000).roundToLong()))
        into.prepare()
        session.attach(outPort, inPort)
        // A stall is seen the moment either player reports it, not on the
        // next tick: what alignment measured before it no longer holds. The
        // outgoing one too: the mix's clock is its sink, so a stall there
        // that recovers without a flush moves the deck against the player.
        into.removeListener(loopStallListener)
        into.addListener(loopStallListener)
        out.removeListener(loopStallListener)
        out.addListener(loopStallListener)
        loopSession = session
        loopAlignAttempts = 0
        loopClock.start(SystemClock.elapsedRealtime())
        loopIncomingStarted = false
        lastLoopPositionMs = -1L
        lastLoopPositionIncoming = false
        lastLoopBeat = -1
        TrackLog.d(
            TAG,
            "loop armed: takeover at ${session.takeoverUs}us (stream offset ${outPort.streamOffsetUs}us), " +
                "incoming from ${"%.3f".format(Locale.ROOT, session.inStartTrack)}s, handover at " +
                "${"%.3f".format(Locale.ROOT, session.handoverTrack)}s, mix ${"%.1f".format(Locale.ROOT, session.clock.elementAt)}s",
        )
        items.getOrNull(nextIndex)?.let(onArmAutoMixIncoming)
    }

    /** Waits for the outgoing sink to splice over to the renderer. */
    private fun driveLoopArming() {
        val out = outgoing ?: return loopBail("no outgoing player")
        if (!out.playWhenReady) return loopBail("paused before the loop")
        val session = loopSession
        if (session == null) {
            // Switched off while the decks build: cancel the build, nothing was armed.
            if (!AppSettings.smartFadeEnabled.value) return loopBail("Automix was switched off", settle = false)
            if (SleepTimer.fadingOut) return loopBail("the sleep timer is fading out", settle = false)
            if (SystemClock.elapsedRealtime() > armDeadline) loopFallBack("the decks took too long")
            return
        }
        if (session.outPort.interrupted) return loopBail("the outgoing sink was flushed", settle = false)
        // Before the takeover the song can play on untouched: bit-perfect or
        // Automix switched, the speed or Repeat One changed, or the queue no
        // longer has the armed song next.
        if (!session.outPort.tookOver) {
            val into = incoming ?: return loopBail("no incoming player", settle = false)
            val armed = into.currentMediaItem
            loopArmRefusal(out, nextStillArmed(out, into))?.let { return loopBail(it, settle = false) }
            val outItem = out.currentMediaItem
            if (outItem != null && levelMoved(session.inLevel, loopLevel(outItem, armed!!))) {
                return loopFallBack("the loudness gain changed before the loop")
            }
        }
        if (!session.outPort.tookOver && SleepTimer.fadingOut) {
            return loopBail("the sleep timer is fading out", settle = false)
        }
        if (session.outPort.tookOver) {
            phase = Phase.LOOP_RUNNING
            AppSettings.smartTransitionWindow.value = null
            AppSettings.smartMixInProgress.value = true
            scope.launch(Dispatchers.Default) {
                session.outPort.spliceLag()?.let { (lag, score) ->
                    TrackLog.d(
                        TAG,
                        "loop splice: deck ${"%+.2f".format(Locale.ROOT, lag * 1000.0 / session.sampleRate)}ms " +
                            "against its song (r=${"%.3f".format(Locale.ROOT, score)})",
                    )
                }
            }
            return
        }
        val m = session.mixSeconds(System.nanoTime(), out.isPlaying)
        // No usable clock for too long: the takeover can't be timed, so the
        // pair takes the ordinary blend rather than waiting on it forever.
        if (loopClock.expired(m, SystemClock.elapsedRealtime())) return loopFallBack("no clock from the outgoing sink")
        if (m == null) return
        if (m > 1.0) loopBail("the sink never reached the loop")
    }

    /** Whether the session's next entry is still the one [into] was armed with. */
    private fun nextStillArmed(out: ExoPlayer, into: ExoPlayer): Boolean {
        val liveNext = out.nextMediaItemIndex
        val live = if (liveNext == C.INDEX_UNSET) null else runCatching { out.getMediaItemAt(liveNext) }.getOrNull()
        return LoopNextEntry.stillArmed(out.repeatMode, live, into.currentMediaItem, ::samePlayableEntry)
    }

    /** The incoming deck's level against the outgoing sink's: the ratio of the two players' gains. */
    private fun loopLevel(outItem: MediaItem, inItem: MediaItem): Float =
        (loudnessGain(inItem.mediaId) / loudnessGain(outItem.mediaId)).takeIf { it.isFinite() && it > 0f } ?: 1f

    /** More than about half a decibel apart. */
    private fun levelMoved(built: Float, now: Float): Boolean = abs(now / built - 1f) > LOOP_LEVEL_TOLERANCE

    /**
     * A setting that changes the players' timing (skip silence) is about to be
     * applied: an armed or running loop mix settles first, so neither player
     * changes under a mix cut for the old timing. Call before applying it.
     */
    fun settleLoopForTimingChange(reason: String) {
        if (phase == Phase.LOOP_ARMING || phase == Phase.LOOP_RUNNING) {
            loopBail(reason, settle = phase == Phase.LOOP_RUNNING)
        }
    }

    private fun loopArmRefusal(out: ExoPlayer, nextStillIncoming: Boolean): String? = LoopArmGate.refusal(
        bitPerfect = AppSettings.bitPerfect.value,
        automixOn = AppSettings.smartFadeEnabled.value,
        playbackSpeed = AppSettings.playbackSpeed.value,
        repeatMode = out.repeatMode,
        nextStillIncoming = nextStillIncoming,
        // The settings observer re-applies skip silence to both players without ending the loop.
        skipSilence = out.skipSilenceEnabled || incoming?.skipSilenceEnabled == true,
        sleepAfterTrack = SleepTimer.afterTrack.value,
    )

    /** The mix is running: starts the incoming player, aligns it, hands the session over, and ends. */
    private fun driveLoopMix() {
        val session = loopSession ?: return finish()
        val out = outgoing ?: return loopBail("no outgoing player")
        val into = incoming ?: return loopBail("no incoming player")
        val sessionPlayer = if (handedOff) into else out
        if (session.outPort.interrupted || (loopIncomingStarted && session.inPort.interrupted)) {
            return loopBail("a sink was flushed", settle = false)
        }
        if (!sessionPlayer.playWhenReady) return loopBail("paused", settle = true)
        // Bit-perfect allows no blend but the sleep fade, and a loop mix is the
        // renderer's audio for many bars: settle onto the song ahead in it, at
        // its mix position, rather than play the rest altered.
        if (AppSettings.bitPerfect.value) return loopBail("bit-perfect is on", settle = true)
        // Automix switched off mid-mix: like a blend, it stops, and the song the
        // listener is hearing carries on from where the mix has it.
        if (!AppSettings.smartFadeEnabled.value) return loopBail("Automix was switched off", settle = true)
        // "Sleep after this song" set after the takeover, before the incoming
        // song is the session: this song ends the session, so the mix settles
        // back onto it rather than bring the next one in.
        if (!handedOff && SleepTimer.afterTrack.value) return loopBail("sleep timer", settle = true)
        // The queue's next entry changed after the takeover (or its stream was
        // replaced, or Repeat One now holds the song): the decks are for the
        // old one, and a handoff would fail without restoring the song's
        // position. Settle onto the playing song at the mix's position instead.
        if (!handedOff && !nextStillArmed(out, into)) {
            val why = if (out.repeatMode == Player.REPEAT_MODE_ONE) "repeat one is on" else "the next entry changed"
            return loopBail(why, settle = true)
        }
        // Skip silence switched on mid-mix moves a player off the timeline the
        // decks were cut for: settle rather than mix on off the beat.
        if (out.skipSilenceEnabled || into.skipSilenceEnabled) return loopBail("skip silence is on", settle = true)
        val now = System.nanoTime()
        val m = session.mixSeconds(now, out.isPlaying) ?: return
        if (!loopIncomingStarted && m >= session.inStartAt) {
            // The incoming sink called the loop off before it was heard (it
            // isn't decoding to PCM): the outgoing song plays on instead.
            if (session.inPort.interrupted) return loopBail("the incoming sink can't take the loop", settle = true)
            into.playWhenReady = true
            loopIncomingStarted = true
        }
        // The incoming player buffering before the handoff: what alignment
        // measured no longer holds. Drop it, stop any round in flight, and
        // measure again once it plays.
        if (!handedOff && loopIncomingStarted && into.playWhenReady && into.playbackState == Player.STATE_BUFFERING &&
            (loopAlignJob != null || session.alignmentConfirmed)
        ) {
            loopAlignJob?.cancel()
            loopAlignJob = null
            session.invalidateAlignment()
        }
        if (!handedOff && loopIncomingStarted && loopAlignJob == null && into.isPlaying &&
            session.inPort.positionUs != C.TIME_UNSET && m >= session.inStartAt + LOOP_ALIGN_SETTLE_SECONDS
        ) {
            startLoopAlignment(session)
        }
        val visualEnd = session.clock.releaseAt
        if (m >= 0.0) AutoMixVisualFeed.start(visualGeneration, m.coerceAtMost(visualEnd))
        if (!handedOff && m >= session.clock.handoffAt) {
            // The incoming player has to be able to play before the session
            // is moved onto it, as a plain crossfade requires of its standby:
            // otherwise the deck hands over to a player with nothing to give.
            // Not ready yet, the outgoing song is kept, at its mix position.
            if (into.playbackState != Player.STATE_READY) return loopBail("the incoming player wasn't ready", settle = true)
            // Nor onto one whose alignment never came within [LOOP_HANDOFF_MAX_ERROR_MS]
            // of the deck (NaN: never measured): its handover would be heard as a flam.
            if (!session.alignment.handoffAllowed(LOOP_HANDOFF_MAX_ERROR_MS)) {
                return loopBail("the incoming player never aligned (${session.alignedErrorMs} ms)", settle = true)
            }
            if (!handOff(out, into, m, visualEnd)) return
        }
        if (m >= 0.0) {
            AutoMixVisualFeed.advance(visualGeneration, m.coerceAtMost(visualEnd), visualEnd)
            if (m >= visualEnd) AutoMixVisualFeed.complete(visualGeneration)
        }
        publishLoopBeat(session, m, now)
        announceLoopPosition()
        if (m >= session.clock.elementAt + LOOP_END_MARGIN_SECONDS) finishLoop()
    }

    /**
     * Puts the incoming player exactly in step with the deck it takes over
     * from, while it is still silent: measures the offset on both sinks' own
     * clocks, and has its sink drop frames or insert silence to cancel it.
     */
    private fun startLoopAlignment(session: LoopMixSession) {
        loopAlignAttempts++
        loopAlignJob = scope.launch {
            // One more round than corrections: the last only measures, so the
            // result of the final correction is itself confirmed by a full,
            // stall-free reading.
            repeat(LOOP_ALIGN_ROUNDS + 1) { round ->
                val samples = ArrayList<Double>(LOOP_ALIGN_SAMPLES)
                var stalled = false
                repeat(LOOP_ALIGN_SAMPLES) {
                    // A player that buffers keeps extrapolating its last reading
                    // at 1x: a round with a stall in it measures nothing.
                    if (outgoing?.isPlaying != true || incoming?.isPlaying != true) stalled = true
                    if (!stalled) session.offsetNow(System.nanoTime())?.let(samples::add)
                    delay(LOOP_ALIGN_SAMPLE_MS)
                }
                if (stalled) {
                    TrackLog.d(TAG, "loop align $round: a player stalled; measuring again")
                    // Fresh readings from both sinks before the next round.
                    delay(LOOP_ALIGN_STALL_MS)
                    return@repeat
                }
                if (samples.size < LOOP_ALIGN_SAMPLES / 2) {
                    // Too few readings to trust: another round, rather than
                    // leaving the incoming player wherever it started.
                    delay(LOOP_ALIGN_STALL_MS)
                    return@repeat
                }
                samples.sort()
                val error = samples[samples.size / 2]
                val spread = samples.last() - samples.first()
                TrackLog.d(
                    TAG,
                    "loop align $round: incoming ${"%+.2f".format(Locale.ROOT, error * 1000)}ms against the deck " +
                        "(spread ${"%.2f".format(Locale.ROOT, spread * 1000)}ms)",
                )
                val done = LoopMixSession.aligned(error) || round == LOOP_ALIGN_ROUNDS
                // Confirmed only when no correction follows: an offset about to
                // be corrected no longer describes the player once the shift lands.
                session.recordAligned(error, confirmed = done)
                if (done) return@launch
                // A shift lands where the sink is processing, its lead ahead of
                // what is heard, and runs for as long as it is: both have to
                // have played out before the next reading means anything.
                val port = session.inPort
                val lead = if (port.processedUs != C.TIME_UNSET && port.positionUs != C.TIME_UNSET) {
                    ((port.processedUs - port.positionUs).coerceAtLeast(0L)) / 1e6
                } else {
                    1.0
                }
                session.correct(error)
                delay(((lead + abs(error) + 0.4) * 1000).roundToLong().coerceIn(300L, 12_000L))
            }
            session.offsetNow(System.nanoTime())?.let {
                // After rounds that stalled or lacked readings: logged, never trusted for a handoff.
                session.recordAligned(it, confirmed = false)
                TrackLog.d(TAG, "loop align: left at ${"%+.2f".format(Locale.ROOT, it * 1000)}ms")
            }
            // Unconfirmed: let the tick start another attempt (on Main, like it)
            // once both clocks read again, while attempts remain.
            if (LoopAlignmentState.retryAfterAttempt(session.alignmentConfirmed, loopAlignAttempts)) loopAlignJob = null
        }
    }

    /** The scrubber's beat pulse, on the mix's own beats (they move through the ramp). */
    private fun publishLoopBeat(session: LoopMixSession, m: Double, now: Long) {
        if (m < 0) return
        val (beat, _) = session.clock.beatAt(m)
        val times = session.clock.beatTimes
        if (beat == lastLoopBeat || beat !in 0 until times.size - 1) return
        lastLoopBeat = beat
        val beatMs = ((times[beat + 1] - times[beat]) * 1000).toFloat()
        val anchor = now - ((m - times[beat]) * 1e9).roundToLong()
        AppSettings.smartMixBlend.value = MixBlend(beatMs = beatMs, beatAnchorNanos = anchor, playing = true)
    }

    /**
     * Re-anchors the session's controllers on the mix's playhead: at every loop
     * wrap (a deliberate jump back) and every couple of seconds through the
     * ramp, where the song runs at the ramp's tempo rather than at 1x.
     */
    private fun announceLoopPosition() {
        val position = loopPositionMs() ?: return
        val now = SystemClock.elapsedRealtime()
        // The handoff moves the playhead onto the other song: a re-anchor, not
        // a wrap, and the baseline for the next wrap is that song's.
        val previous = lastLoopPositionMs
        val jump = LoopPositionJump.classify(previous, lastLoopPositionIncoming, position, handedOff, LOOP_WRAP_MS)
        val deckChanged = jump == LoopPositionJump.DECK_CHANGE
        val wrapped = jump == LoopPositionJump.WRAP
        lastLoopPositionMs = position
        lastLoopPositionIncoming = handedOff
        if (wrapped || deckChanged || now - lastLoopAnnounceAt >= LOOP_ANNOUNCE_MS) {
            lastLoopAnnounceAt = now
            onMixPositionJump(wrapped, if (wrapped) previous else -1L)
        }
    }

    /**
     * Where the session's song is during a loop mix, from the mix's own clock:
     * looping, following the ramp, and on its own after the release. Null
     * outside one, where the player's own position is the truth.
     */
    fun loopPositionMs(): Long? {
        if (phase != Phase.LOOP_RUNNING) return null
        val session = loopSession ?: return null
        val playing = outgoing?.isPlaying ?: return null
        val m = session.mixSeconds(System.nanoTime(), playing) ?: return null
        if (m < 0) return null
        val side = if (handedOff) LoopMix.Side.IN else LoopMix.Side.OUT
        val position = LoopMix.positionAt(session.clock, side, m) ?: return null
        return (position * 1000).roundToLong()
    }

    /** The mix played out: the incoming player is the song, the outgoing one is retired. */
    /**
     * Drops the incoming player's alignment as soon as it buffers before the
     * handoff, and fences the round in flight (cancelled, so its results are
     * never recorded); [driveLoopMix] starts a fresh one once it plays again.
     */
    private val loopStallListener = object : Player.Listener {
        override fun onPlaybackStateChanged(playbackState: Int) {
            val loopActive = phase == Phase.LOOP_RUNNING || phase == Phase.LOOP_ARMING
            if (!LoopAlignmentState.stallInvalidates(playbackState, loopActive, handedOff)) return
            val session = loopSession ?: return
            loopAlignJob?.cancel()
            loopAlignJob = null
            session.invalidateAlignment()
        }
    }

    private fun finishLoop() {
        incoming?.removeListener(loopStallListener)
        outgoing?.removeListener(loopStallListener)
        val session = loopSession
        TrackLog.d(
            TAG,
            "loop mix done: incoming ${"%+.2f".format(Locale.ROOT, session?.alignedErrorMs ?: Double.NaN)}ms " +
                "against the deck at the handover",
        )
        loopAlignJob?.cancel()
        loopAlignJob = null
        loopSession = null
        session?.outPort?.disarm()
        session?.inPort?.disarm()
        val survivor = incoming
        finish()
        settleLoopSpeed(survivor)
        session?.renderer?.let(::closeLater)
    }

    /**
     * A loop mix never stretches either player, but the service holds back a
     * speed change made while one runs (see [isTransitioning]): the player
     * that carries on takes the listener's speed once the loop is over.
     */
    private fun settleLoopSpeed(player: ExoPlayer?) {
        val speed = AppSettings.playbackSpeed.value
        if (player != null && abs(player.playbackParameters.speed - speed) >= SPEED_CHANGE_EPSILON) {
            player.setPlaybackSpeed(speed)
        }
    }

    /**
     * The mix can't go on (a pause, a seek, a skip, a flush): settles onto
     * whichever song is ahead in it, at the mix's own position for it — or,
     * when [settle] is false, leaves the session player where something else
     * already put it.
     *
     * Once the outgoing sink has taken over, its player's own position is
     * wherever its decoder stopped, so even an unsettled bail puts it back at
     * the mix's position — unless [recover] is false: the listener seeked or
     * replaced the queue, and the player is already where they asked.
     */
    private fun loopBail(reason: String, settle: Boolean = true, recover: Boolean = true) {
        incoming?.removeListener(loopStallListener)
        outgoing?.removeListener(loopStallListener)
        cancelAutoMixVisual()
        val session = loopSession
        TrackLog.d(TAG, "loop mix stops ($phase): $reason")
        loopBuildJob?.cancel()
        loopBuildJob = null
        loopAlignJob?.cancel()
        loopAlignJob = null
        loopSession = null
        val out = outgoing
        val into = incoming
        val wasHandedOff = handedOff
        val m = session?.mixSeconds(System.nanoTime(), playing = false)
        // One decision with the sink's takeover commit: whether the outgoing
        // song needs the recovery seek is settled by the disarm itself, and no
        // sink mid-buffer can take over after it.
        val tookOver = session?.outPort?.disarm() == true
        session?.inPort?.disarm()
        // The settle point, worked out before [finish] forgets the plan.
        val target: Long? = when {
            session == null -> null
            wasHandedOff -> m?.let { LoopMix.positionAt(session.clock, LoopMix.Side.IN, it) }?.let { (it * 1000).roundToLong() }
            tookOver -> (m?.takeIf { it >= 0 }?.let { LoopMix.positionAt(session.clock, LoopMix.Side.OUT, it) }
                ?: session.plan.out.loopStart).let { (it * 1000).roundToLong() }
            else -> null
        }
        finish()
        session?.renderer?.let(::closeLater)
        // The session player, after [finish]: idle by then, so the seek's own
        // discontinuity can't come back here as another bail.
        val sessionPlayer = if (wasHandedOff) into else out
        settleLoopSpeed(sessionPlayer)
        if (sessionPlayer != null && target != null && (settle || (recover && !wasHandedOff && tookOver))) {
            sessionPlayer.seekTo(target)
        }
    }

    /** The loop mix isn't happening after all: the pair takes the planner's blend instead. */
    private fun loopFallBack(reason: String) {
        TrackLog.d(TAG, "loop mix falls back to a blend: $reason")
        loopPlanned = null
        loopBail(reason, settle = false)
    }

    /** Renderers waiting out [closeLater]'s delay, so [release] can free them at once. */
    private val pendingCloses = HashSet<LoopMixRenderer>()
    private val closeHandler = android.os.Handler(android.os.Looper.getMainLooper())

    /**
     * Frees the renderer once the retired sink has stopped calling it. On the
     * main looper rather than [scope]: the service cancels its scope before
     * [release], and a close waiting in it would never run.
     */
    private fun closeLater(renderer: LoopMixRenderer) {
        pendingCloses += renderer
        closeHandler.postDelayed({ if (pendingCloses.remove(renderer)) renderer.close() }, LOOP_RENDERER_CLOSE_DELAY_MS)
    }

    /** The last plan the smart path made, for the stats line's planned size and style. */
    private var lastSmartPlan: TransitionPlan? = null

    /** The pair [lastSmartPlan] was made for; its size and style describe nothing else. */
    private var lastSmartPlanFrom: String? = null
    private var lastSmartPlanTo: String? = null

    // ---- Lifecycle of a transition -----------------------------------------

    /**
     * Abandons whatever is in flight.
     *
     * What has to be put back depends entirely on whether [startFade] got as far
     * as swapping the roles. Before the handoff the session player is untouched
     * and the standby is a silent scratch player, so there is nothing to unwind
     * at all — [finish] just retires it. After the handoff the session has
     * already moved and cannot be moved back (the incoming track is playing and
     * has been announced), so the only thing left is to take the outgoing track
     * away gracefully.
     */
    private fun bail(recover: Boolean = true) {
        cancelAutoMixVisual()
        if (phase == Phase.IDLE || phase == Phase.BAILING) return
        if (phase == Phase.LOOP_ARMING || phase == Phase.LOOP_RUNNING) {
            loopBail("interrupted", settle = false, recover = recover)
            return
        }
        TrackLog.d(TAG, "bail from $phase")
        AppSettings.smartMixInProgress.value = false
        AppSettings.smartMixBlend.value = null
        clearMixView()
        if (!handedOff && phase != Phase.FADING) {
            // Nothing was ever audible; no ramp to run.
            finish()
            return
        }
        // Glided open rather than snapped: both tracks are audible here, and
        // if the bail caught a bass swap mid-handover a low end is currently
        // lifted out. Dropping a 24 dB/octave filter in one buffer is the click
        // this ramp exists to avoid.
        filters.open()
        // Whichever track is *not* the session's is the one ramped away: the
        // outgoing tail after the handoff, the incoming track before it.
        if (handedOff) incoming?.volume = 1f else outgoing?.volume = 1f
        bailFromGain = leavingOnBail()?.volume ?: 0f
        bailStartedAt = SystemClock.elapsedRealtime()
        phase = Phase.BAILING
    }

    private fun leavingOnBail(): ExoPlayer? = if (handedOff) outgoing else incoming

    private fun finish() {
        clearAutoMixVisual()
        val wasTransitioning = phase != Phase.IDLE
        if (phase != Phase.IDLE) {
            TrackLog.d(TAG, "finish from $phase")
            // Stamped under this guard rather than beside the assignment at the
            // bottom, because this function is idempotent and gets called with
            // nothing in flight: marking every one of those as a transition
            // just ended would keep pushing the mark forward and hold a waiting
            // caller off for as long as the calls kept coming.
            settledAt = SystemClock.elapsedRealtime()
        }
        AppSettings.smartMixInProgress.value = false
        AppSettings.smartMixBlend.value = null
        clearMixView()
        // Before anything else: a transition that never handed off leaves the
        // outgoing player as the session, and it must not pause at the end of
        // its track for a blend that is not coming.
        releaseHold()
        // Unconditional and idempotent, like the speed reset below: correct
        // whether or not this transition ever filtered anything.
        // The echo's dry gain is what silenced the outgoing track, and parking
        // it restores full level: silence the player first so the audio its
        // sink writes before the stop below can never be heard.
        if (handedOff && render.echo) outgoing?.volume = 0f
        filters.open()
        filters.parkEchoes()
        onBlendHeadroom(1f)
        render = Render()
        nudgeUntil = 0L

        if (handedOff) {
            // The roles have already traded: the incoming player is the session
            // and owns the queue from here, and the outgoing one is spare.
            incoming?.let {
                it.volume = 1f
                // Undoes whatever [begin] stacked on for a beatmatched handoff,
                // walked back a beat at a time over a few bars rather than in
                // one jump — the tempo lurch a DJ never lets anyone hear. An
                // unstretched track goes straight to the listener's speed.
                beginEase(it, incomingPlaybackRate, incomingAnalysis)
            }
            outgoing?.let(::retire)
        } else {
            // The transition never became audible, so the session player never
            // moved and the standby is the one to throw away.
            outgoing?.let { out ->
                out.volume = 1f
                // Sped up for a blend that never came: walk it back like any
                // stretch — except under Bit-perfect, where a stretch that
                // outlasts the dropped arm is exactly the alteration the
                // switch rules out, so it goes straight back.
                if (outgoingPlaybackRate != 1.0) {
                    if (AppSettings.bitPerfect.value) {
                        out.setPlaybackSpeed(AppSettings.playbackSpeed.value)
                    } else {
                        beginEase(out, outgoingPlaybackRate, out.currentMediaItem?.let(analysisFor) ?: TrackAnalysis())
                    }
                }
            }
            incoming?.let(::retire)
        }

        outgoing = null
        incoming = null
        handedOff = false
        outgoingItemIndex = C.INDEX_UNSET
        queuedItemCount = 0
        incomingCueTimeMs = 0L
        coveredLeadInMs = 0L
        incomingPlaybackRate = 1.0
        outgoingPlaybackRate = 1.0
        rampSteps = 0
        outgoingAnalysis = TrackAnalysis()
        incomingAnalysis = TrackAnalysis()
        phase = Phase.IDLE
        if (wasTransitioning) onSettled()
    }

    /** Still a next track, still playing, still switched on — by whichever setting armed this one. */
    private fun stillWorthFading(): Boolean {
        val stillOn = if (smartFadeActive) AppSettings.smartFadeEnabled.value else configuredFadeMs() > 0L
        return stillOn && (outgoing ?: active()).hasNextMediaItem()
    }

    /**
     * Puts a player back in the drawer: emptied, silent no longer, and on the
     * listener's own playback rate again.
     *
     * The volume matters as much as the emptying. A player left at the gain it
     * faded out on is the next transition's *incoming* player, and it would
     * arrive already turned down — so the reset is part of retiring it, not part
     * of preparing it.
     */
    private fun retire(player: ExoPlayer) {
        player.stop()
        player.clearMediaItems()
        // This is the next transition's incoming player, and from its handoff
        // the session: a hold left on it would pause every track at its end.
        player.pauseAtEndOfMediaItems = false
        player.volume = 1f
        player.setPlaybackSpeed(AppSettings.playbackSpeed.value)
    }

    // ---- Numbers ------------------------------------------------------------

    private fun configuredFadeMs(): Long = AppSettings.crossfadeSeconds.value * 1000L

    /**
     * The configured length, kept off tracks too short to spend it on. A fade
     * that swallows a third of a song stops being a transition and starts being
     * the arrangement.
     */
    private fun fadeFor(duration: Long): Long {
        val configured = configuredFadeMs()
        if (duration == C.TIME_UNSET || duration <= 0L) return configured
        return minOf(configured, duration / 3).coerceAtLeast(0L)
    }

    /**
     * [filters] addressed by track rather than by session role.
     *
     * The service wires [TransitionFilters.incoming] to the session player's
     * sink and [TransitionFilters.outgoing] to the spare's, which describes the
     * two tracks only once the handoff has moved the session. The handoff is
     * halfway through the blend now, so for the first half the roles are the
     * other way round, and each ride would otherwise be filtering the wrong
     * song.
     */
    private val tracks = object : TransitionFilters {
        override fun incoming(lowPassHz: Float, highPassHz: Float) {
            if (!aimIncoming) return
            if (handedOff) filters.incoming(lowPassHz, highPassHz) else filters.outgoing(lowPassHz, highPassHz)
        }

        override fun outgoing(lowPassHz: Float, highPassHz: Float) {
            if (!aimOutgoing) return
            if (handedOff) filters.outgoing(lowPassHz, highPassHz) else filters.incoming(lowPassHz, highPassHz)
        }

        override fun incomingLeadMs(): Long =
            if (handedOff) filters.incomingLeadMs() else filters.outgoingLeadMs()

        override fun outgoingLeadMs(): Long =
            if (handedOff) filters.outgoingLeadMs() else filters.incomingLeadMs()

        override fun outgoingEcho(delaySeconds: Float, send: Float, dry: Float) {
            if (!aimOutgoing) return
            if (handedOff) {
                filters.outgoingEcho(delaySeconds, send, dry)
            } else {
                filters.incomingEcho(delaySeconds, send, dry)
            }
        }
    }

    /**
     * Which side a ride pass may aim. Both, unless [rideFilters] is evaluating
     * the style at two different points in the blend — one per side, because
     * each side's filter runs its own distance ahead of the speaker.
     */
    private var aimIncoming = true
    private var aimOutgoing = true

    /**
     * Aims the incoming filter at [incomingAt] and the outgoing one at
     * [outgoingAt]: each the point in the blend its sink is processing *now*,
     * which is seconds past the point being heard — see
     * [TransitionFilterProcessor.leadUs]. Driving both off the heard progress,
     * as this used to, left every filter move seconds late: the incoming track
     * played its first seconds unfiltered, and the entry filter was still
     * lifting after the faders had finished.
     *
     * One style pass when the two agree, two masked passes when they don't —
     * a handful of `pow`s either way. [outgoingAt] is null for the arming
     * case, where the outgoing sink has not reached the blend yet and must be
     * left open.
     */
    private fun rideFilters(incomingAt: Float, outgoingAt: Float?) {
        if (outgoingAt == incomingAt) {
            rideStyle(incomingAt)
            return
        }
        // Incoming first: the few progress-independent branches that open both
        // filters agree with themselves, and the outgoing pass after this one
        // then has the last word on its own side.
        aimOutgoing = false
        rideStyle(incomingAt)
        aimOutgoing = true
        if (outgoingAt == null) return
        aimIncoming = false
        rideStyle(outgoingAt)
        aimIncoming = true
    }

    /**
     * Renders the plan's [TransitionStyle] as filtering across the blend.
     *
     * The gain curve is the same equal-power pair for every style — this is
     * what makes them sound different from each other, and it is the whole of
     * Phase 4. Driven off the same `progress` as the gains so the two stay
     * locked: a pause parks the filter exactly where it parks the fade.
     */
    private fun rideStyle(progress: Float) {
        when (render.style) {
            TransitionStyle.DJ_FILTER -> when (render.filterVariant) {
                FilterTransitionVariant.BASS_HANDOFF -> rideFallbackBassHandoff(progress)
                FilterTransitionVariant.SWEEP,
                FilterTransitionVariant.ECHO_RIDE,
                -> rideFilterSweep(progress)
            }
            TransitionStyle.DJ_BLEND ->
                if (render.bassSwap) rideBassSwap(progress) else rideVocalSeparation(progress)
            // GAPLESS is an album being played through, where any filtering would
            // be an edit the record didn't ask for — so it stays open whatever
            // the material does.
            TransitionStyle.GAPLESS -> filters.open()
            // EQUAL_POWER used to be defined the same way: the bottom tier,
            // reached because the evidence was too weak to justify anything more
            // opinionated, therefore don't touch the spectrum.
            //
            // That conflated two different kinds of evidence. The tier is decided
            // by tempo and beat confidence; whether both tracks are singing is
            // measured by a separate model that doesn't depend on either. A pair
            // can have useless tempo evidence — dropping it to this tier — and a
            // perfectly good vocal mask on both sides saying they collide. Every
            // one of those transitions was rendered as a plain crossfade with two
            // full vocals over each other, because the weak half of the evidence
            // was silencing the strong half.
            TransitionStyle.EQUAL_POWER -> rideVocalSeparation(progress)
        }
        if (render.echo) rideEchoOut(progress)
    }

    /**
     * Echo out, over whatever the style did to the outgoing side: that track
     * stays open — an echo of a muffled signal is only mud — with its low end
     * handed off on the echo beat, the send opening across the beat before it,
     * and the dry signal killed on it. After that only the repeats are left,
     * ringing over the incoming track.
     *
     * Left alone before the send opens, so the echo stage is not even engaged
     * — not a sample touched — until the beat that feeds it.
     */
    private fun rideEchoOut(progress: Float) {
        val p = progress.toDouble()
        val handover = ((p - (render.echoAt - render.swapWidth)) / render.swapWidth).coerceIn(0.0, 1.0)
        tracks.outgoing(TransitionFilterProcessor.OPEN_HZ, bassCutoff(handover))
        if (p < render.echoFrom) return
        val send = if (p >= render.echoAt) 0.0 else (p - render.echoFrom) / (render.echoAt - render.echoFrom)
        tracks.outgoingEcho(render.echoSecondsF, send.toFloat(), echoDry(progress))
    }

    /** The outgoing dry level in an echo out: whole until the echo beat, gone a fraction of a beat after. */
    private fun echoDry(progress: Float): Float =
        (1.0 - ((progress - render.echoAt) / render.echoKill).coerceIn(0.0, 1.0)).toFloat()

    /**
     * How loud the outgoing track actually is at [progress] — uncapped, since
     * an echo tail runs past the end of the blend — for the headroom trim: its
     * fader, or with an echo out, where the fader stays up for the repeats and
     * the chain does the fading, the louder of its dry signal and its repeats.
     * The repeats sum with a full-level incoming track in the platform mixer
     * just as a dry signal would.
     */
    private fun outgoingLevel(progress: Float, wallSpan: Float): Float {
        if (!render.echo) return mixFall(progress)
        val sinceEcho = (progress - render.echoAt.toFloat()) * wallSpan
        val repeats = if (sinceEcho > 0f) sinceEcho / (render.echoSecondsF * 1000f) else 0f
        val wet = if (sinceEcho > 0f) ECHO_LEVEL * ECHO_DECAY.pow(repeats) else 0f
        return maxOf(echoDry(progress), wet)
    }

    /**
     * The minimum intervention: pull two colliding vocals apart, and otherwise
     * leave the spectrum alone.
     *
     * Not a filter ride. [rideFilterSweep] is a *style* — a gesture chosen for a
     * pair that cannot be blended flat, driving to [FILTER_FLOOR_HZ] and taking
     * the outgoing track somewhere distant. This is damage control on a pair that
     * was going to be crossfaded plainly, and it has to stay subtle enough that a
     * listener notices the absence of the clash rather than the presence of a
     * filter. So it works the same way — complementary bands, outgoing losing its
     * top while the incoming enters with its body lifted — over a much shorter
     * distance, and only as far as the measured collision justifies.
     *
     * Zero overlap leaves both sides open, which is exactly what these styles did
     * before, so nothing changes for a pair that doesn't collide or for either
     * track lacking a vocal mask.
     */
    private fun rideVocalSeparation(progress: Float) {
        val amount = render.vocalOverlap.coerceIn(0.0, 1.0)
        if (amount <= 0.0) {
            filters.open()
            return
        }
        val open = TransitionFilterProcessor.OPEN_HZ.toDouble()
        // Both endpoints scaled by the collision, so a marginal clash is nudged
        // and a full one is properly separated, rather than everything getting
        // the same treatment at different speeds.
        val floor = glide(open, VOCAL_SEPARATION_FLOOR_HZ, amount)
        tracks.outgoing(
            glide(open, floor, progress.toDouble().pow(FILTER_SWEEP_SHAPE)).toFloat(),
            TransitionFilterProcessor.OFF_HZ,
        )
        tracks.incoming(
            TransitionFilterProcessor.OPEN_HZ,
            entryHighPass(progress, amount, VOCAL_SEPARATION_HIGH_PASS_HZ, ENTRY_OPEN_BY),
        )
    }

    /**
     * Pulls the outgoing track behind a closing low-pass while the incoming one
     * arrives with its body lifted out, for a pair too far apart in tempo to
     * blend flat.
     *
     * ## Why both sides are filtered
     *
     * The first version filtered only the outgoing track, and squared the
     * progress so that the sweep was spent almost entirely in the second half.
     * Both halves of that were wrong for the same reason: at the midpoint the
     * outgoing cutoff was still at 6.9kHz — wide open across the whole vocal
     * range — and the incoming track was explicitly set to no filtering at all.
     * So for the entire first half of every transition, two complete vocals
     * played over each other at comparable level, and the only thing
     * distinguishing them was gain. That is what a plain crossfade sounds like,
     * which is the one thing this is meant not to be.
     *
     * What a DJ does instead is hand the midrange over rather than double it:
     * the outgoing track starts losing its top the moment the blend begins, and
     * the incoming one enters high-passed — hats and presence only, no vocal
     * body — opening out as the outgoing track darkens. The two occupy
     * complementary bands through the middle of the blend and never compete for
     * the range a voice lives in.
     *
     * [FILTER_SWEEP_SHAPE] is what replaces the squaring: front-loaded now, so
     * the outgoing track's top is gone within the first tenth of the blend
     * rather than somewhere past the midpoint. What keeps that from gutting the
     * track being left is [FILTER_FLOOR_HZ] — the ride settles onto a 300Hz bed
     * and stays there — not restraint in the early travel, which is the part the
     * listener reads as the transition happening at all.
     */
    private fun rideFilterSweep(progress: Float) {
        val sweep = render.filterSweep.coerceIn(0.0, 1.0)
        if (sweep <= 0.0) {
            filters.open()
            return
        }
        // Both ends scaled by [filterSweep], so a partial sweep engages less
        // sharply *and* stops short of the floor rather than crawling the same
        // distance more slowly.
        val open = TransitionFilterProcessor.OPEN_HZ.toDouble()
        val entry = glide(open, FILTER_ENTRY_HZ, sweep)
        val floor = glide(open, FILTER_FLOOR_HZ, sweep)
        val cutoff = glide(entry, floor, progress.toDouble().pow(FILTER_SWEEP_SHAPE))
        val entryCorner = entryHighPass(
            progress,
            sweep,
            glide(ENTRY_HIGH_PASS_HZ, VOCAL_SAFE_ENTRY_HIGH_PASS_HZ, render.clash),
            render.vocalEntryOpenBy,
        )
        // Classic and advanced alike: two tempi that don't match are two kicks that flam, and the 300Hz bed
        // keeps the outgoing kick whole. So the low end still changes hands
        // once, on a beat — only one kick is ever playing.
        val handover = ((progress - (render.filterSwapAt - render.swapWidth)) / render.swapWidth).coerceIn(0.0, 1.0)
        tracks.outgoing(cutoff.toFloat(), bassCutoff(handover))
        tracks.incoming(TransitionFilterProcessor.OPEN_HZ, maxOf(entryCorner, bassCutoff(1.0 - handover)))
    }

    /**
     * A compact fallback move for unmatched grids: keep the mids recognisable,
     * remove the two kicks from each other's way, then darken the outgoing deck
     * as the incoming low end takes over. This is deliberately a different
     * gesture from the long filter sweep and uses the same two filter stages.
     */
    private fun rideFallbackBassHandoff(progress: Float) {
        val p = progress.toDouble()
        val handover = ((p - (render.filterSwapAt - render.swapWidth)) / render.swapWidth).coerceIn(0.0, 1.0)
        val exitAmount = ((p - render.filterSwapAt) / (1.0 - render.filterSwapAt)).coerceIn(0.0, 1.0)
        val handoffTone = glide(
            TransitionFilterProcessor.OPEN_HZ.toDouble(),
            FALLBACK_HANDOFF_FLOOR_HZ,
            exitAmount.pow(FALLBACK_HANDOFF_SHAPE),
        )
        // If timed masks found two singers, start clearing the outgoing vocal
        // range immediately instead of waiting for the bass exchange.
        val vocalTone = glide(
            TransitionFilterProcessor.OPEN_HZ.toDouble(),
            VOCAL_SEPARATION_FLOOR_HZ,
            render.clash * p.pow(VOCAL_SAFE_EXIT_SHAPE),
        )
        val outgoingTone = minOf(handoffTone, vocalTone).toFloat()
        val incomingEntry = entryHighPass(
            progress,
            1.0,
            glide(FALLBACK_HANDOFF_ENTRY_HZ, VOCAL_SAFE_ENTRY_HIGH_PASS_HZ, render.clash),
            render.vocalEntryOpenBy,
        )
        tracks.outgoing(outgoingTone, bassCutoff(handover))
        tracks.incoming(TransitionFilterProcessor.OPEN_HZ, maxOf(incomingEntry, bassCutoff(1.0 - handover)))
    }

    /**
     * Where the incoming track's high-pass sits at [progress].
     *
     * Rides from [topHz] down to nothing by [openBy] of the fade, so the track
     * is whole well before it is alone — the filter is there to keep it out of
     * the outgoing vocal's way during the overlap, not to colour the track the
     * listener is left with. [amount] scales the whole gesture, so a partial
     * sweep lifts proportionally less out.
     *
     * [ENTRY_SHAPE] is why the descent isn't linear. A geometric glide runs from
     * [TransitionFilterProcessor.OFF_HZ] to [topHz], and the bottom half of that
     * range is sub-bass nobody hears a filter in: measured, a plain ride was
     * down to 123Hz by a third of the way through, which is to say doing nothing
     * at all for two thirds of the overlap. The exponent spends the travel where
     * a voice actually is — 772Hz at a sixth of the way in, 436Hz at a third —
     * and still arrives at fully open on time.
     */
    private fun entryHighPass(progress: Float, amount: Double, topHz: Double, openBy: Double): Float {
        val remaining = (1.0 - progress / openBy).coerceIn(0.0, 1.0)
        return glide(TransitionFilterProcessor.OFF_HZ.toDouble(), topHz, amount * remaining.pow(ENTRY_SHAPE))
            .toFloat()
    }

    /**
     * Geometric interpolation between two cutoffs: [amount] 0 gives [from], 1
     * gives [to].
     *
     * Geometric rather than linear because pitch is logarithmic — a cutoff
     * moving in equal Hz steps sounds like it lurches through the bottom of its
     * range and crawls through the top.
     */
    private fun glide(from: Double, to: Double, amount: Double): Double =
        from * (to / from).pow(amount.coerceIn(0.0, 1.0))

    /**
     * Hands the low end from one track to the other, once, at the beat the
     * planner chose.
     *
     * Below [BASS_SWAP_HZ] exactly one track is present at any instant: the
     * incoming track arrives with its low end lifted out, and takes it over as
     * the outgoing track's is lifted in turn. Ramped over [BASS_SWAP_WIDTH] of
     * the fade rather than switched, because a 24 dB/octave filter appearing in
     * one buffer is a transient of its own.
     *
     * The midrange is handled far more lightly than in [rideFilterSweep] but is
     * no longer left alone, which it was. This style is chosen for pairs that
     * are beat-matched and close in tempo, so the two tracks are *meant* to
     * sound simultaneous — but "simultaneous" and "two lead vocals at once" are
     * not the same thing, and only the bass was ever being separated. So the
     * incoming track still enters with its body lifted, over a shorter window
     * and from a lower corner, and the outgoing track loses its top in the last
     * half, where it is already quiet enough that the change reads as it
     * receding rather than as an effect.
     */
    private fun rideBassSwap(progress: Float) {
        // 0 before the swap window, 1 after it: how much of the low end has
        // changed hands. Classically a window centred on the swap; advanced,
        // half a beat that ends on it, so the new kick arrives on the one.
        val handover = ((progress - render.swapFrom) / render.swapWidth).coerceIn(0.0, 1.0)
        // The incoming track's own low end is already being held out by the
        // swap, so whichever corner sits higher is the one doing the work.
        // Scaled up by however much the two are actually singing over each other.
        // A blend is chosen for pairs on a shared grid, which is the case where
        // nothing about the arrangement separates two lead vocals — they sit in
        // the same bar and the same range for the whole overlap — so the fixed
        // corner that was here handled a marginal collision and a head-on one
        // identically. At full collision the entry corner reaches
        // [BLEND_ENTRY_CLASH_HIGH_PASS_HZ] and holds longer.
        val clash = render.vocalOverlap.coerceIn(0.0, 1.0)
        val entry = maxOf(
            bassCutoff(1.0 - handover),
            entryHighPass(
                progress,
                1.0,
                glide(BLEND_ENTRY_HIGH_PASS_HZ, BLEND_ENTRY_CLASH_HIGH_PASS_HZ, clash),
                render.blendEntryOpenBy,
            ),
        )
        tracks.incoming(TransitionFilterProcessor.OPEN_HZ, entry)
        tracks.outgoing(blendExitLowPass(progress, clash), bassCutoff(handover))
    }

    /**
     * The outgoing track's low-pass through a beat-matched blend: open until
     * [BLEND_EXIT_FROM], then closing to [BLEND_EXIT_LOW_PASS_HZ] by the end.
     *
     * Deliberately shallow. Enough to take the air and the sibilance off a voice
     * that is on its way out, so it stops competing with the one arriving;
     * nowhere near the [FILTER_FLOOR_HZ] that [rideFilterSweep] drives to, which
     * would contradict the reason this style was chosen.
     *
     * [clash] both starts it earlier and takes it further, because "shallow" is
     * the right default and the wrong answer for two choruses landing together.
     */
    private fun blendExitLowPass(progress: Float, clash: Double): Float {
        val from = render.blendExitFrom
        val amount = ((progress - from) / (1.0 - from)).coerceIn(0.0, 1.0)
        val floor = glide(BLEND_EXIT_LOW_PASS_HZ, BLEND_EXIT_CLASH_LOW_PASS_HZ, clash)
        return glide(TransitionFilterProcessor.OPEN_HZ.toDouble(), floor, amount).toFloat()
    }

    /** [amount] 0 leaves the low end alone; 1 lifts it out entirely. */
    private fun bassCutoff(amount: Double): Float =
        glide(TransitionFilterProcessor.OFF_HZ.toDouble(), BASS_SWAP_HZ, amount).toFloat()

    /**
     * Whether the transition in flight is doing something a plain crossfade
     * could not — which is what [AppSettings.smartMixInProgress] promises the
     * listener when it lights the scrubber up.
     *
     * Any one of three things qualifies, because they are the three things
     * analysis buys: a style that filters or swaps bass, an incoming track cued
     * into its arrangement instead of its first frame, or a tempo stretch. The
     * case this exists to exclude is the fallback — an unanalysed pair, cued at
     * 0:00, fading equal-power — which is indistinguishable from what the app
     * did before Automix existed and would be a lie to advertise.
     */
    private fun isRealMix(): Boolean = smartFadeActive && (
        render.style == TransitionStyle.DJ_BLEND ||
            render.style == TransitionStyle.DJ_FILTER ||
            incomingCueTimeMs > 0L ||
            incomingPlaybackRate != 1.0 ||
            outgoingPlaybackRate != 1.0
        )

    /** Equal-power pair: [riseGain]² + [fallGain]² = 1, so the blend never dips. */
    private fun riseGain(progress: Float): Float =
        sin(progress.coerceIn(0f, 1f) * PI.toFloat() / 2f)

    private fun fallGain(progress: Float): Float =
        cos(progress.coerceIn(0f, 1f) * PI.toFloat() / 2f)

    /**
     * The incoming fader for the blend in flight. Classic Automix — and every
     * non-DJ style — is the equal-power [riseGain]. Advanced, each style gets
     * the curve a DJ would ride it on, with the filters doing the separating:
     *  - a bass-swap blend has the incoming fader fully up by the swap
     *    ("both faders up"), backed off toward equal power as far as the two
     *    vocals collide;
     *  - a filter ride brings it up a little early, behind its high-pass.
     *
     * [headroomFor] keeps two faders at full from summing past full scale.
     */
    private fun mixRise(progress: Float): Float {
        if (!render.advanced) return riseGain(progress)
        val styled = when (render.style) {
            TransitionStyle.DJ_BLEND ->
                if (render.bassSwap) held(riseGain(progress), riseGain(progress / render.swapAtF)) else riseGain(progress)
            // One smooth pair for every filter gesture: the filters are what
            // tell the variants apart, and the low end changes hands on a beat
            // in all of them, so no fader needs to sit at full to make room.
            TransitionStyle.DJ_FILTER -> riseGain(progress.pow(FILTER_RISE_SHAPE))
            else -> riseGain(progress)
        }
        val vocalSafe = riseGain(progress.pow(VOCAL_SAFE_RISE_SHAPE))
        return styled + (vocalSafe - styled) * render.clash.toFloat()
    }

    /**
     * The outgoing fader, [mixRise]'s partner: held at full in a blend until
     * [Render.fallFrom] — the swap, but never past the midpoint or within a
     * bar of the end — and a smooth fall in a filter ride, where the closing
     * low-pass is already taking it away.
     */
    private fun mixFall(progress: Float): Float {
        if (!render.advanced) return fallGain(progress)
        // The fader carries the repeats too, so an echo out leaves it up and
        // fades the dry signal in the chain instead — see [rideEchoOut].
        if (render.echo) return 1f
        val styled = when (render.style) {
            TransitionStyle.DJ_BLEND -> {
                if (!render.bassSwap) {
                    fallGain(progress)
                } else {
                    val from = render.fallFrom
                    held(fallGain(progress), if (progress <= from) 1f else fallGain((progress - from) / (1f - from)))
                }
            }
            TransitionStyle.DJ_FILTER -> fallGain(progress.pow(FILTER_FALL_SHAPE))
            else -> fallGain(progress)
        }
        val vocalSafe = fallGain(progress.pow(VOCAL_SAFE_FALL_SHAPE))
        return styled + (vocalSafe - styled) * render.clash.toFloat()
    }

    /** [dj] as far as [Render.holdFaders] allows, the rest of the way back toward [plain]. */
    private fun held(plain: Float, dj: Float): Float = plain + (dj - plain) * render.holdFaders

    // ---- Phase lock ---------------------------------------------------------

    /**
     * Keeps the incoming track's beats on the outgoing track's, the way a DJ
     * rides the jog wheel: measure how far apart the two beats are, then run the
     * incoming track a few percent fast or slow for just long enough to close
     * the gap.
     *
     * The incoming track starts on a 40ms arming tick plus however long its
     * player takes to start, so it lands anything up to tens of milliseconds
     * off the beat — the "galloping" of a bad mix. Nothing measured or
     * corrected that before.
     *
     * Pulsed rather than continuous on purpose. A speed change is only heard
     * once the audio already buffered ahead has played out, so a controller
     * that reacted to every reading would keep correcting an error it had
     * already fixed and oscillate. A pulse of known size and length moves the
     * incoming track by exactly the measured error however late it lands, and
     * the lock then waits [LOCK_SETTLE_MS] before measuring again. Readings are
     * taken [LOCK_SAMPLES] at a time and the median used, because a player's
     * reported position jitters by about as much as the error being fixed.
     *
     * No new processing: this is the same speed control the beatmatch stretch
     * already runs through, moved briefly.
     */
    private fun holdPhase(out: ExoPlayer, into: ExoPlayer, progress: Float) {
        val now = SystemClock.elapsedRealtime()
        if (nudgeUntil != 0L) {
            // A pause mid-pulse ends it early; the next reading picks up the rest.
            if (now < nudgeUntil && into.isPlaying) return
            nudgeUntil = 0L
            into.setPlaybackSpeed(incomingBaseSpeed())
            lockQuietUntil = now + LOCK_SETTLE_MS
            lockCount = 0
            return
        }
        // Once the outgoing track is on its way out its beat stops mattering.
        if (progress >= LOCK_UNTIL || now < lockQuietUntil) return
        if (!out.isPlaying || !into.isPlaying) {
            lockCount = 0
            return
        }
        val error = phaseError(out, into)
        if (error.isNaN()) return
        lockErrors[lockCount++] = error
        if (lockCount < LOCK_SAMPLES) return
        lockCount = 0
        lockErrors.sort()
        val median = lockErrors[LOCK_SAMPLES / 2]
        if (abs(median) < LOCK_DEADBAND_SECONDS) {
            lockQuietUntil = now + LOCK_IN_PHASE_MS
            return
        }
        val base = incomingBaseSpeed()
        // Ahead slows down, behind speeds up; the pulse lasts as long as it
        // takes that offset in speed to cover the error.
        // Speeding up is capped so a nudge stacked on a large stretch never
        // takes the incoming track past [MAX_TOTAL_SPEED_UP].
        val factor = if (median > 0) {
            1f - NUDGE
        } else {
            minOf(1f + NUDGE, (MAX_TOTAL_SPEED_UP / incomingPlaybackRate).toFloat())
        }
        if (factor <= 1f && median < 0) return
        into.setPlaybackSpeed(base * factor)
        nudgeUntil = now + (abs(median) / (base * abs(factor - 1f)) * 1000).roundToLong().coerceIn(1L, MAX_NUDGE_MS)
    }

    private fun incomingBaseSpeed(): Float = (AppSettings.playbackSpeed.value * incomingPlaybackRate).toFloat()

    /**
     * How far the incoming beat sits ahead (positive) or behind the outgoing
     * one, in incoming-timeline seconds, or NaN when either has no grid or
     * the two are too far apart for this to be a phase error rather than a
     * grid disagreement.
     *
     * Read in outgoing seconds so the two grids compare directly: the incoming
     * one is divided by the stretch. Wrapped to the shorter of the two beats,
     * so a track counted at half or double time against the other still
     * locks on the shared pulse.
     */
    private fun phaseError(out: ExoPlayer, into: ExoPlayer): Double {
        if (!beatAt(outgoingAnalysis, positionMs(out) / 1000.0)) return Double.NaN
        val outSince = beatScratch[0]
        val outBeat = beatScratch[1]
        if (!beatAt(incomingAnalysis, positionMs(into) / 1000.0)) return Double.NaN
        val rate = mediaRatio
        val period = minOf(outBeat, beatScratch[1] / rate)
        var diff = (beatScratch[0] / rate - outSince) % period
        if (diff > period / 2) diff -= period else if (diff < -period / 2) diff += period
        if (abs(diff) > period * LOCK_MAX_BEATS) return Double.NaN
        return diff * rate
    }

    /**
     * Where [positionSec] falls in [analysis]'s beat: seconds past the last
     * beat into [beatScratch]`[0]`, that beat's length into `[1]`. False when
     * the track has no grid at all.
     *
     * Beats are counted within the bar the analyzer's downbeats bound, not off
     * one constant interval from the first beat, so a track that drifts still
     * reads its own local beat rather than one that slid minutes ago.
     */
    private fun beatAt(analysis: TrackAnalysis, positionSec: Double): Boolean {
        // The tempo is the authority. A stored beat interval that disagrees with
        // it by more than a quarter is not a beat — a head-only analysis was seen
        // carrying one of 24.7s on a 127 BPM track, which stopped the scrubber's
        // pulse dead for the rest of the blend.
        val fromTempo = if (analysis.bpm > 0.0) 60.0 / analysis.bpm else 0.0
        val interval = analysis.beatInterval
        val nominal = when {
            interval > 0.0 && (fromTempo <= 0.0 || abs(interval / fromTempo - 1.0) < 0.25) -> interval
            fromTempo > 0.0 -> fromTempo
            else -> return false
        }
        val downbeats = analysis.downbeats
        val next = downbeats.binarySearch(positionSec).let { if (it >= 0) it + 1 else -it - 1 }
        val origin: Double
        var beat = nominal
        if (next in 1 until downbeats.size) {
            origin = downbeats[next - 1]
            val bar = downbeats[next] - origin
            // A bar of one to eight beats is a bar, counted from the analyzer's own
            // downbeats. Anything longer is a stretch the analyzer found no
            // downbeat in, and dividing it up would invent a tempo.
            val beatsInBar = (bar / nominal).roundToInt()
            if (beatsInBar in 1..8) beat = bar / beatsInBar
        } else {
            origin = if (next >= 1) downbeats[next - 1] else analysis.firstBeat
        }
        if (beat <= 0.0 || !beat.isFinite()) return false
        beatScratch[0] = ((positionSec - origin) % beat + beat) % beat
        beatScratch[1] = beat
        return true
    }

    // ---- Tempo ease-back ----------------------------------------------------

    /**
     * Starts walking [player] off a beatmatch stretch of [rate], one small
     * step per beat of its own track, instead of snapping it back to the
     * listener's speed the moment the blend ends.
     *
     * Each step is at most [TEMPO_STEP_PER_BEAT] — under what anyone hears as
     * the tempo moving — so the length follows the stretch: a 10% speed-up
     * comes off over 14 beats, a 3% one over 4. One speed change per beat, not
     * per tick: each is a real change to the audio path.
     *
     * Plain speed changes, like [rampOutgoing]'s, not [setPlaybackSpeedClickless]:
     * its gain notch on every beat was the audible part, heard as a pump.
     */
    private fun beginEase(player: ExoPlayer, rate: Double, analysis: TrackAnalysis) {
        val stretch = rate - 1.0
        if (abs(stretch) < EASE_DONE) {
            player.setPlaybackSpeed(AppSettings.playbackSpeed.value)
            return
        }
        val beat = when {
            analysis.beatInterval > 0.0 -> analysis.beatInterval
            analysis.bpm > 0.0 -> 60.0 / analysis.bpm
            else -> 0.0
        }
        val steps = rampStepsFor(rate)
        easeStep = stretch / steps
        easeRate = rate
        easeStepMs = if (beat > 0.0) (beat * 1000).roundToLong() else EASE_FALLBACK_STEP_MS
        easeItemIndex = player.currentMediaItemIndex
        easeNextAtMs = player.currentPosition + easeStepMs
        easing = player
        // Drops any phase-lock nudge still in flight back onto the plain stretch.
        player.setPlaybackSpeed((AppSettings.playbackSpeed.value * rate).toFloat())
    }

    /**
     * One step of the ease, when the playhead has crossed the next bar.
     * Measured on the track's own position so a pause holds it. Anything that
     * moves the listener off the stretched track — a skip, the next song, a
     * seek backwards, a party starting, the player no longer being the
     * session's — ends it on the listener's speed at once.
     */
    private fun driveEase() {
        val player = easing ?: return
        val position = player.currentPosition
        if (player !== active() ||
            player.currentMediaItemIndex != easeItemIndex ||
            position < easeNextAtMs - 2 * easeStepMs ||
            ListenTogether.state.value.inParty
        ) {
            endEase()
            return
        }
        if (position < easeNextAtMs) return
        easeRate -= easeStep
        if (abs(easeRate - 1.0) < EASE_DONE) {
            // The last step, the same size as the others.
            endEase(clickless = false)
            return
        }
        player.setPlaybackSpeed((AppSettings.playbackSpeed.value * easeRate).toFloat())
        easeNextAtMs += easeStepMs
    }

    /**
     * Brings the outgoing track up to [outgoingPlaybackRate] over its last
     * [rampSteps] beats before the fade, one [TEMPO_STEP_PER_BEAT] step per
     * beat, so it arrives at the incoming track's tempo instead of the incoming
     * track being slowed to its own. Stepped off the track's position, so a
     * tick landing late only delays a step, never skips the tempo it reaches.
     */
    private fun rampOutgoing(out: ExoPlayer) {
        val due = ((out.currentPosition - rampStartMs) / rampStepMs + 1).toInt().coerceIn(0, rampSteps)
        if (due <= rampStep) return
        rampStep = due
        val rate = 1.0 + (outgoingPlaybackRate - 1.0) * due / rampSteps
        out.setPlaybackSpeed((AppSettings.playbackSpeed.value * rate).toFloat())
    }

    /** Beats a tempo change of [rate] takes at [TEMPO_STEP_PER_BEAT]; 0 for none. */
    private fun rampStepsFor(rate: Double): Int {
        val stretch = abs(rate - 1.0)
        return if (stretch < EASE_DONE) 0 else ceil(stretch / TEMPO_STEP_PER_BEAT).toInt()
    }

    /** Puts the easing player on the listener's own speed and forgets it. Idempotent. */
    private fun endEase(clickless: Boolean = true) {
        val player = easing ?: return
        easing = null
        if (clickless) {
            setPlaybackSpeedClickless(player, AppSettings.playbackSpeed.value)
        } else {
            softSpeedJob?.cancel()
            softSpeedJob = null
            player.volume = 1f
            player.setPlaybackSpeed(AppSettings.playbackSpeed.value)
        }
    }

    /**
     * Changes speed behind a very short gain notch. Android's AudioTrack speed
     * path can expose a discontinuity when PlaybackParams changes with a
     * non-zero sample under the cursor; the notch puts that boundary at silence.
     * Used only between transitions, so the fade's own gain automation never
     * competes with it. The incoming deck is configured while silent instead.
     */
    private fun setPlaybackSpeedClickless(player: ExoPlayer, target: Float) {
        if (abs(player.playbackParameters.speed - target) < SPEED_CHANGE_EPSILON) return
        if (!player.isPlaying || player !== active() || player.volume <= 0f) {
            player.setPlaybackSpeed(target)
            return
        }
        softSpeedJob?.cancel()
        softSpeedJob = scope.launch {
            val level = player.volume
            try {
                for (step in 1..SPEED_NOTCH_STEPS) {
                    player.volume = level * (1f - step.toFloat() / SPEED_NOTCH_STEPS)
                    delay(SPEED_NOTCH_STEP_MS)
                }
                player.setPlaybackSpeed(target)
                delay(SPEED_NOTCH_HOLD_MS)
                for (step in 1..SPEED_NOTCH_STEPS) {
                    player.volume = level * step.toFloat() / SPEED_NOTCH_STEPS
                    delay(SPEED_NOTCH_STEP_MS)
                }
            } finally {
                if (player === active() && phase == Phase.IDLE) player.volume = level
            }
        }
    }

    /** See [onBlendHeadroom]. */
    private fun headroomFor(incomingGain: Float, outgoingGain: Float): Float {
        val sum = incomingGain + outgoingGain
        return if (sum <= 1f) 1f else 1f / kotlin.math.sqrt(sum)
    }

    // There is deliberately no second, equal-gain pair here any more. It existed
    // for the handoff of a track from one player to the other, where the two
    // signals were the same signal and so summed in amplitude rather than in
    // power. Nothing in this class renders the same audio twice now, so every
    // gain it applies is a gain against a genuinely different track, and
    // equal-power is right everywhere.

    private companion object {
        /** How much of each track either side of the overlap the mix popup shows, as a fraction of the overlap. */
        const val MIX_VIEW_CONTEXT = 0.24

        /** Waveform columns per second of audio in the mix popup, and a ceiling for very long windows. */
        const val MIX_WAVE_BINS_PER_SECOND = 40.0
        const val MIX_WAVE_MAX_BINS = 3_000

        /** How far ahead of a transition its waveforms start decoding. */
        const val MIX_PREFETCH_MS = 30_000L

        /** How often a paused track's seek-bar marker is re-planned. */
        const val PAUSED_MARKER_STEP_MS = 1_000L

        /** How many [PAUSED_MARKER_STEP_MS] ticks a paused, idle session gets before the ticker stops. */
        const val PAUSED_MARKER_TICKS = 20

        /** Beats to a bar, for the stats line's planned size. */
        const val BEATS_PER_BAR = 4

        /** Extra decoded either side of the popup's own window, for a plan that shifts before it arms. */
        const val MIX_PREFETCH_PAD_SECONDS = 3.0

        /** Points the mix popup's fader lines are sampled at. */
        const val MIX_VIEW_FADER_POINTS = 64

        /** How long a waveform that failed to decode is left before it is tried again. */
        const val MIX_WAVE_RETRY_MS = 5_000L

        /** How long the popup's preview outlives the last plan that laid it out. */
        const val MIX_PREVIEW_STALE_MS = 1_500L

        const val TAG = "BitChordCrossfade"

        /**
         * Used only before a pair has been analysed, or when the evidence is
         * too weak for more than a plain fade — see [considerSmartTransition].
         * Once real analysis lands, the overlap is sized from tempo and
         * structure instead and this is never read.
         */
        const val DEFAULT_SMART_FALLBACK_SECONDS = 6.0

        /** Ramp used when a fade is interrupted. */
        const val BAIL_MS = 120L

        /**
         * Head start the standby gets to open the incoming track and buffer to
         * its cue point.
         *
         * Sized for a *stream being opened*, which is the only thing arming
         * waits on now — there is no alignment to converge. Usually instant, as
         * the next track has normally been read ahead onto disk by the time it
         * matters, but a cold one has to be resolved and fetched, and a
         * transition that arrives before its incoming track is ready is one that
         * gets dropped.
         */
        const val ARM_LEAD_MS = 4_000L

        /**
         * The earliest, in wall-clock ms before the next item starts, that
         * Media3 1.11 lets a player's renderers move on to reading it:
         * `ExoPlayerImplInternal.DURATION_TO_ADVANCE_READING_THRESHOLD_US`,
         * checked in `maybeUpdateReadingPeriod` against the playing position
         * divided by speed (javap, 1.11.0). Before this point [holdAtEnd]
         * provably cannot flush; after it, it might. Re-check on a Media3 bump.
         */
        const val MEDIA3_READ_AHEAD_LIMIT_MS = 10_000L

        /**
         * Margin on [MEDIA3_READ_AHEAD_LIMIT_MS] for a position report up to a
         * tick stale and the message's hop to the playback thread.
         */
        const val HOLD_SAFETY_MS = 1_000L

        /**
         * How far ahead of the last safe moment [holdAhead] starts holding: a
         * dozen idle ticks, so one late tick never misses it.
         */
        const val HOLD_AHEAD_MS = 3_000L

        /**
         * States in which a track is measured well enough to be *entered* on.
         *
         * [TrackAnalysisState.REFINING] belongs here because the entry fields —
         * tempo, beat confidence, the cue point — are all measured over the
         * track's opening, which is precisely what a head-only pass reads. The
         * whole-track pass it is waiting on adds the *exit* half: content end,
         * outro, mix-out anchors, the energy curve. Those matter when this track
         * is later the one being left, and not at all for the transition into it.
         */
        val MEASURED_ENOUGH_TO_ENTER_ON = setOf(
            TrackAnalysisState.ANALYSED,
            TrackAnalysisState.REFINING,
        )

        /**
         * Longest a transition will wait on an incoming track that will not
         * become ready. Past this the queue is left to move on plainly, which is
         * a missed crossfade rather than a broken one.
         */
        const val ARM_TIMEOUT_MS = 12_000L

        /**
         * Where the outgoing low-pass sits the instant a filter ride begins.
         *
         * The ride used to start from [TransitionFilterProcessor.OPEN_HZ] and
         * travel down, which meant the first stretch of every transition was
         * spent crossing a range nobody can hear a filter in: a tenth of the way
         * through the fade the cutoff was still at 17.5kHz, indistinguishable
         * from no filter at all, and the ride only became audible around the
         * midpoint. Engaging here instead — above the fundamentals of everything
         * but cymbals, so what goes first is air and shimmer — is what makes the
         * gesture read as a hand landing on the filter the moment the blend
         * starts, rather than something remembered late.
         *
         * 9kHz was the first attempt at that and still read as late by ear: it
         * is above everything but cymbals, so engaging there takes the air off
         * and nothing else, and the outgoing vocal — the thing actually clashing
         * — was untouched until the sweep had travelled most of the way down.
         * 7kHz is inside the presence range, so the gesture is audible on the
         * voice itself from the first instant.
         */
        const val FILTER_ENTRY_HZ = 7_000.0

        /**
         * The bottom of a filter ride. Below a few hundred hertz a track stops
         * reading as "further away" and starts reading as "broken", which is not
         * the impression a transition should leave of the song being left.
         */
        const val FILTER_FLOOR_HZ = 300.0

        /**
         * Where the low end is considered to end. Around the fundamental of a
         * bass guitar's upper register, and the usual corner on a mixer's bass
         * kill — high enough to clear the kick and the sub, low enough to leave
         * the body of the vocal alone.
         */
        const val BASS_SWAP_HZ = 200.0

        /** How much of the fade the low end takes to change hands. */
        const val BASS_SWAP_WIDTH = 0.10

        // ---- Advanced Automix ----------------------------------------------

        /**
         * Advanced: the low end changes hands over this many beats, ending on
         * the swap beat. Half a beat is a hand on the EQ, not a kill switch —
         * long enough that the 24 dB/octave corner moving is no click, short
         * enough that the two kicks never play together.
         */
        const val SWAP_BEATS = 0.5

        /** Where a filter ride hands its low end over, before bar-snapping. */
        const val FILTER_BASS_SWAP_AT = 0.5

        /**
         * Filter-ride fader shapes, as exponents on progress. Above 1 holds the
         * outgoing fader up longer, since the closing low-pass is already
         * taking it away; below 1 brings the incoming one up a little early
         * behind its high-pass.
         */
        const val FILTER_FALL_SHAPE = 1.6f
        const val FILTER_RISE_SHAPE = 0.8f

        /** Alternate fallback: a quick bass exchange followed by a shallow exit filter. */
        const val FALLBACK_HANDOFF_ENTRY_HZ = 900.0
        const val FALLBACK_HANDOFF_FLOOR_HZ = 1_600.0
        const val FALLBACK_HANDOFF_SHAPE = 0.8

        /** Vocal-aware fallback: keep the arriving lead out until the outgoing lead has cleared. */
        const val VOCAL_SAFE_ENTRY_HIGH_PASS_HZ = 2_400.0
        const val VOCAL_SAFE_ENTRY_OPEN_BY = 0.78
        const val VOCAL_SAFE_EXIT_SHAPE = 0.55
        const val VOCAL_SAFE_RISE_SHAPE = 1.65f
        const val VOCAL_SAFE_FALL_SHAPE = 0.65f

        /**
         * An echo out's dry signal fades over this many beats. It was a quarter
         * beat, which over a few repeats at half level was heard as the song
         * cutting out rather than trailing off.
         */
        const val ECHO_KILL_BEATS = 4.0

        /**
         * The echo's first repeat against the dry level, and what each repeat
         * keeps of the one before — [TransitionFilterProcessor]'s wet and
         * feedback, mirrored here for the headroom trim.
         */
        const val ECHO_LEVEL = 0.5f
        const val ECHO_DECAY = 0.4f

        /** Grace after the incoming track starts before its position is trusted for phase. */
        const val LOCK_START_MS = 300L

        /** Phase readings per decision; the median of these is what gets corrected. */
        const val LOCK_SAMPLES = 5

        /** Under this the two beats are together as far as anyone can hear. */
        const val LOCK_DEADBAND_SECONDS = 0.008

        /** After a nudge: long enough for the audio already buffered to play out at the new speed. */
        const val LOCK_SETTLE_MS = 400L

        /** After a reading in phase, how long before looking again. */
        const val LOCK_IN_PHASE_MS = 500L

        /**
         * How far a nudge moves the incoming speed. Inside the stretch the policy
         * already calls transparent, and over a pulse this short nobody hears
         * the tempo move — just the beats pulling together.
         */
        const val NUDGE = 0.03f

        /** Longest single nudge; anything left over is corrected on the next reading. */
        const val MAX_NUDGE_MS = 1_500L

        /** Past this much of the blend the outgoing track is too far gone for its beat to matter. */
        const val LOCK_UNTIL = 0.9f

        /**
         * More than this far apart — in beats of the shared pulse — is two grids
         * disagreeing about where the beat is, not a start that landed late, and
         * nudging toward it would only make it worse.
         */
        const val LOCK_MAX_BEATS = 0.3

        /**
         * The most the tempo moves in one beat, ramping up or easing back.
         * Gradual drift below about 1% a beat reads as the groove, not as the
         * track changing speed.
         */
        const val TEMPO_STEP_PER_BEAT = 0.0075

        /** The ceiling on a phase-lock nudge stacked on a speed-up. */
        const val MAX_TOTAL_SPEED_UP = 1.12

        /** Close enough to the listener's own speed to call the ease done. */
        const val EASE_DONE = 1e-4

        /** A step every this long when the track has no beat to step on. */
        const val EASE_FALLBACK_STEP_MS = 500L

        /** Short silence around an audible AudioTrack PlaybackParams update. */
        const val SPEED_NOTCH_STEPS = 2
        const val SPEED_NOTCH_STEP_MS = 2L
        const val SPEED_NOTCH_HOLD_MS = 2L
        const val SPEED_CHANGE_EPSILON = 0.0001f

        /**
         * Shape of the outgoing low-pass against fade progress, between
         * [FILTER_ENTRY_HZ] and [FILTER_FLOOR_HZ].
         *
         * Was 2.0 — squared — which left the cutoff at 6.9kHz at the midpoint,
         * so the outgoing vocal went untouched through the whole first half of
         * every transition. Then 1.3, which was still back-loaded: the exponent
         * held the cutoff near its entry point through the opening of the fade,
         * which is precisely where the two vocals overlap at comparable level.
         *
         * Below 1 now, so the ride is front-loaded — steepest at the start,
         * flattening as it approaches the floor. That is the shape of the gesture
         * being imitated: a hand moves a filter knob fast and then eases it in,
         * not the reverse. The old worry that a fast cutoff takes the outgoing
         * track out prematurely is answered by [FILTER_FLOOR_HZ] rather than by
         * the exponent — the ride bottoms out at 300Hz, which is still a present
         * bed under the incoming track, not silence.
         *
         * Crosses 5kHz — about where a low-pass becomes plainly audible on a
         * full-range mix — a twentieth of the way into the fade, against a
         * quarter of the way at 1.3. Lands at 3.8kHz a tenth of the way in,
         * 2.6kHz at a fifth, 1.0kHz at the midpoint.
         */
        const val FILTER_SWEEP_SHAPE = 0.75

        /**
         * Where the incoming track's high-pass starts on a filter ride.
         *
         * Above the fundamental range of most voices and the body of a snare, so
         * what arrives first is presence and percussion — enough to hear a track
         * coming and lock onto its groove, not enough for a second lead vocal.
         *
         * 700Hz was that corner while the outgoing sweep was gentler. It no longer
         * is: the sweep engages at [FILTER_ENTRY_HZ] and is down to 4kHz a tenth
         * of the way in, so a 700Hz entry left the two tracks sharing very nearly
         * three octaves — and sharing them from 529Hz up, which is exactly where a
         * lead vocal's fundamentals sit. 1.2kHz takes about an octave off the
         * bottom of that shared band, and it is the octave the collision actually
         * happens in. What is left of the outgoing track then sits *under* the
         * arriving one rather than inside it, which is what makes the incoming
         * track read as a layer landing on top of a darkening one instead of a
         * second voice in the same space.
         */
        const val ENTRY_HIGH_PASS_HZ = 1_200.0

        /**
         * How far into the fade the incoming track is fully open again.
         *
         * Comfortably before the end: past this point the outgoing track is deep
         * into its own sweep and quiet with it, so there is nothing left to keep
         * out of the way of, and anything still filtered here would just be the
         * new track arriving wrong.
         */
        const val ENTRY_OPEN_BY = 0.6

        /**
         * Shape of the incoming high-pass's descent; see [entryHighPass].
         *
         * Below 1 so the corner lingers in the range a voice occupies instead of
         * dropping straight through it into sub-bass, where a high-pass is
         * inaudible and the clash this exists to prevent is already back.
         *
         * 0.35 rather than 0.45 for more of the same, and the effect compounds
         * across the overlap rather than being a flat offset: on a filter ride the
         * corner sits a fourteenth higher a tenth of the way in, a quarter higher
         * at three tenths, a third higher at four. So the hold is back-loaded into
         * the middle of the blend — where both tracks are near equal gain and the
         * collision is at its worst — and what gets given up in exchange is the
         * bottom of the descent, which is a few hundred hertz of sub-bass nobody
         * hears a high-pass leave. The release into the last of [ENTRY_OPEN_BY] is
         * correspondingly more of an event, which is the point: the arriving track
         * opening out is the moment the listener is meant to notice.
         */
        const val ENTRY_SHAPE = 0.35

        /**
         * How far [rideVocalSeparation] closes the outgoing track's top at a
         * full collision.
         *
         * Well above [FILTER_FLOOR_HZ]'s 300Hz, because this fires on pairs that
         * were going to be crossfaded plainly and the intent is to stop two
         * voices competing, not to send one of them into another room. 1.6kHz is
         * below the presence and sibilance a lead vocal is picked out by, and
         * above enough of its body that the track still reads as itself.
         */
        const val VOCAL_SEPARATION_FLOOR_HZ = 1_600.0

        /**
         * Where the incoming track's high-pass starts in [rideVocalSeparation].
         *
         * Lower than [ENTRY_HIGH_PASS_HZ]'s 1.2kHz, for the same reason the floor
         * is higher: on a plain crossfade the arriving track has no filter
         * gesture to explain itself with, so it has to sound like it fades in
         * normally. 700Hz clears the body of a voice while leaving its lower
         * harmonics, which is enough to stop it fighting the outgoing lead.
         *
         * Was 450Hz, which fit that description on paper and was mostly inaudible
         * in practice: a fifth of the way in it was already down to 268Hz, doing
         * nothing about a collision the vocal model had reported at full strength.
         * 700Hz is the corner a filter ride itself used to open at, so it is a
         * known-restrained one rather than a new guess — and keeping this style a
         * clear step below that one leaves the two ranked the way their tiers are.
         */
        const val VOCAL_SEPARATION_HIGH_PASS_HZ = 700.0

        /**
         * [ENTRY_HIGH_PASS_HZ]'s counterpart for a beat-matched blend: lower, and
         * briefer.
         *
         * Was 320Hz, which the bass swap almost entirely swallowed. The incoming
         * track is already high-passed at [BASS_SWAP_HZ] until the low end changes
         * hands and [rideBassSwap] takes whichever corner is higher, so a 320Hz
         * entry was only above that floor for the first sixth of the blend, and
         * only ever by a little. 520Hz gives the arriving track an entry gesture
         * that outlives the bass kill — clear of it until nearly three tenths in —
         * rather than one hiding inside it.
         */
        const val BLEND_ENTRY_HIGH_PASS_HZ = 520.0

        /** [ENTRY_OPEN_BY]'s counterpart for a beat-matched blend. */
        const val BLEND_ENTRY_OPEN_BY = 0.45

        /**
         * Where [BLEND_ENTRY_HIGH_PASS_HZ] and [BLEND_ENTRY_OPEN_BY] go at a full
         * vocal collision: a corner high enough to hold the arriving voice's body
         * out, held for most of the blend rather than a third of it.
         *
         * Still short of [ENTRY_HIGH_PASS_HZ]'s filter-ride treatment. The two
         * tracks are on a shared grid and meant to sound simultaneous; the aim is
         * to stop the two leads occupying one band, not to hide either of them.
         *
         * Tracks [BLEND_ENTRY_HIGH_PASS_HZ] upward — 620Hz to 950Hz — so how hard
         * the two are singing over each other stays the thing that separates a
         * marginal collision from a head-on one, rather than both converging on
         * whatever the bass kill was already doing.
         */
        const val BLEND_ENTRY_CLASH_HIGH_PASS_HZ = 950.0
        const val BLEND_ENTRY_CLASH_OPEN_BY = 0.7

        /** Where [BLEND_EXIT_FROM] and [BLEND_EXIT_LOW_PASS_HZ] go at a full collision. */
        const val BLEND_EXIT_CLASH_FROM = 0.12
        const val BLEND_EXIT_CLASH_LOW_PASS_HZ = 1_100.0

        /**
         * Where the outgoing track starts losing its top on a beat-matched
         * blend.
         *
         * Was 0.5, which left the outgoing track completely unfiltered for the
         * whole first half — the same "remembered late" complaint that
         * [FILTER_ENTRY_HZ] answers on a filter ride, in the one style where
         * both tracks are at their most similar and so most likely to clash.
         * Brought forward rather than to zero: a beat-matched blend is chosen
         * because the two tracks are meant to sound simultaneous, and opening
         * with the outgoing one already darkened would defeat that.
         */
        const val BLEND_EXIT_FROM = 0.3

        /**
         * Where that low-pass lands by the end of the blend. High enough that the
         * track is still plainly itself — this style is chosen for pairs meant to
         * sound simultaneous — and low enough to take the sibilance off a voice
         * that is leaving.
         */
        const val BLEND_EXIT_LOW_PASS_HZ = 2_200.0

        /**
         * Where in the blend the session moves to the incoming track: halfway,
         * which with an equal-power curve is the instant the two are equally
         * loud and the incoming one takes over.
         */
        const val HANDOFF_AT = 0.5f

        /**
         * Hands off early when the outgoing track is this close to its end,
         * before its still-intact queue can advance it. Several fade ticks, so
         * one late tick cannot miss it.
         */
        const val HANDOFF_GUARD_MS = 400L

        /**
         * How far a freshly derived beat anchor may sit from the published one
         * before it is worth sending. Above a tick's worth of position jitter,
         * well under what the eye reads as a pulse off the beat.
         */
        const val ANCHOR_TOLERANCE_NANOS = 25_000_000L

        /** Relative tempo change worth re-publishing; beatmatch rates are fixed per blend. */
        const val TEMPO_TOLERANCE = 0.005f

        const val IDLE_STEP_MS = 250L

        /**
         * Arming only waits on a buffer now — nothing is being converged — so
         * this is about how promptly the fade can start once the incoming track
         * is ready, not about a control loop's step size.
         */
        const val ARM_STEP_MS = 40L
        const val FADE_STEP_MS = 30L

        /** A new position report landed somewhere in the last fade tick; half of one is the best guess. */
        const val HALF_TICK_NANOS = FADE_STEP_MS * 500_000L

        /** Never run a stalled player's position on further than its loop could plausibly sleep. */
        const val MAX_EXTRAPOLATION_NANOS = 600_000_000L
        const val BAIL_STEP_MS = 15L

        /** The loop mix's tick: fine enough for the handoff and the beat pulse, which land on beats. */
        const val LOOP_STEP_MS = 20L

        /** The loop mix's setup: how far ahead its loop must start, and when its decks start building. */
        const val LOOP_SETUP_SECONDS = 15.0
        const val LOOP_ARM_LEAD_MS = 12_000L
        const val LOOP_MIN_LEAD_MS = 9_000L

        /** How far back the playhead must go before a refused loop mix is planned again. */
        const val LOOP_REPLAN_BACK_SECONDS = 1.0

        const val LOOP_BUILD_TIMEOUT_MS = 8_000L

        /** After the incoming player starts, how long its clock settles before it is measured against the deck. */
        const val LOOP_ALIGN_SETTLE_SECONDS = 1.2
        const val LOOP_ALIGN_ROUNDS = 3
        const val LOOP_ALIGN_SAMPLES = 15
        const val LOOP_ALIGN_SAMPLE_MS = 30L

        /** How far the two players' gain ratio may move after the build before the deck's level is wrong: ~0.5 dB. */
        const val LOOP_LEVEL_TOLERANCE = 0.06f

        /** The largest residual alignment error the session moves onto the incoming player with. */
        const val LOOP_HANDOFF_MAX_ERROR_MS = 5.0

        /** After a round a stall spoiled: long enough for both sinks to report again. */
        const val LOOP_ALIGN_STALL_MS = 400L

        /** Past the incoming player's takeover, before the outgoing one is retired. */
        const val LOOP_END_MARGIN_SECONDS = 0.3

        /** A track whose lyrics came back empty is asked again after this, at most [LYRIC_RETRIES] times in all. */
        const val LYRIC_RETRY_MS = 60_000L
        const val LYRIC_RETRIES = 3

        /** A position this far back is a loop wrap; and how often the ramp re-anchors controllers. */
        const val LOOP_WRAP_MS = 400L
        const val LOOP_ANNOUNCE_MS = 2_000L

        /** A retired sink has long stopped rendering by then. */
        const val LOOP_RENDERER_CLOSE_DELAY_MS = 1_500L
    }
}

/**
 * How long a fade really runs, and where that puts it on the outgoing track.
 * [CrossfadeController]'s faders and its mix popup both read this, so the
 * overlap drawn is the one heard.
 */
internal object FadeSpan {
    /**
     * The planned [fadeMs], tightened to a third of what the incoming track has
     * left after its cue, so a long fade into a short track does not swallow it.
     * An unknown duration (zero or [C.TIME_UNSET]) leaves the plan as it is.
     */
    fun effective(fadeMs: Long, incomingDurationMs: Long, cueMs: Long): Long {
        val incomingCap = if (incomingDurationMs > 0L) (incomingDurationMs - cueMs).coerceAtLeast(0L) / 3 else Long.MAX_VALUE
        return minOf(fadeMs, incomingCap).coerceAtLeast(1L)
    }

    /**
     * The audible part of a [fadeMs] fade cued at [cueMs] that opens
     * [coveredLeadInMs] early over the incoming track's lead-in silence: its
     * length, and where on the incoming timeline it starts. The fade, its
     * cap ([effective]) and its handoff run on this part alone, so it still
     * ends on the mix anchor with the whole of it over incoming audio. At
     * least a millisecond is left audible; no lead-in leaves both unchanged.
     */
    /**
     * How far a sink's [leadMs] reaches into the fade, [sinceStartMs] after
     * its audible start: all of it once the fade is under way, and before
     * that only what it runs past the start, so audio still written over a
     * covered lead-in isn't treated as fading. Never negative.
     */
    fun leadPastStart(leadMs: Float, sinceStartMs: Float): Float =
        (leadMs + minOf(0f, sinceStartMs)).coerceAtLeast(0f)

    /**
     * Where the outgoing sink is in the fade while it is still armed: its
     * [positionMs] plus its [leadMs] against a [fadeMs] fade (the audible one)
     * ending at [fadeEndMs], as a fraction; at or below 0 before it starts, and
     * 0 when either is unknown.
     */
    fun armedOutgoingAt(positionMs: Long, leadMs: Long, fadeEndMs: Long, fadeMs: Long): Float =
        if (fadeMs > 0L && fadeEndMs > 0L) (positionMs + leadMs - (fadeEndMs - fadeMs)).toFloat() / fadeMs else 0f

    fun audible(fadeMs: Long, cueMs: Long, coveredLeadInMs: Long): Pair<Long, Long> {
        val leadIn = coveredLeadInMs.coerceIn(0L, (fadeMs - 1L).coerceAtLeast(0L))
        return (fadeMs - leadIn) to (cueMs + leadIn)
    }

    /**
     * The overlap on the outgoing timeline, in seconds, as start to end. It opens
     * where the plan's fade does — [fadeEndMs] less [fadeMs] — and lasts [spanMs];
     * at least [MIN_VIEW_SECONDS] wide, so a near-cut still has something to draw.
     */
    fun outgoingOverlap(fadeEndMs: Long, fadeMs: Long, spanMs: Long): Pair<Double, Double> {
        val end = (fadeEndMs - fadeMs + spanMs) / 1000.0
        return (end - (spanMs / 1000.0).coerceAtLeast(MIN_VIEW_SECONDS)) to end
    }

    private const val MIN_VIEW_SECONDS = 0.5
}

/**
 * One mix-popup waveform decode: the [pair] it is for and, per deck it decodes,
 * the stretch in seconds — [outFrom]..[outTo] and [inFrom]..[inTo], each padded
 * by the prefetch's slack either side.
 */
internal class MixWaveRequest(
    val pair: String,
    val outFrom: Double,
    val outTo: Double,
    val inFrom: Double,
    val inTo: Double,
    val decodeOut: Boolean,
    val decodeIn: Boolean,
) {
    /**
     * Whether this decode, still running, already brings [next] what it needs:
     * the same pair, and every deck [next] wants decoded is being decoded here
     * over a window holding [next]'s, less its [pad] — the margin a decoded
     * wave is reused within, so a plan nudging by less than that keeps the
     * decode going rather than restarting it every tick.
     */
    fun serves(next: MixWaveRequest, pad: Double): Boolean {
        fun holds(decoding: Boolean, from: Double, to: Double, nextFrom: Double, nextTo: Double) =
            decoding && from <= nextFrom + pad + SLACK && to >= nextTo - pad - SLACK
        return pair == next.pair &&
            (!next.decodeOut || holds(decodeOut, outFrom, outTo, next.outFrom, next.outTo)) &&
            (!next.decodeIn || holds(decodeIn, inFrom, inTo, next.inFrom, next.inTo))
    }

    private companion object {
        /** As [MixDeckWave.covers] allows. */
        const val SLACK = 0.05
    }
}
