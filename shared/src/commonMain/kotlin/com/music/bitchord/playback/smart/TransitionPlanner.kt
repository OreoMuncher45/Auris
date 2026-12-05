/*
 * Ported from Orchard (https://github.com/SFG5453/Orchard), merging its
 * TransitionPlanner.kt and WsolaPlanner.kt into one file.
 *
 * Copyright (C) 2026 SFG545 (original Orchard implementation)
 * Copyright (C) 2026 Kushagra Singh (BitChord adaptation)
 *
 * Orchard's original source is licensed under the GNU Affero General Public
 * License, version 3 or later. Per AGPLv3 section 13, this file is combined
 * here into BitChord -- a work licensed under the GNU General Public
 * License, version 3 or later -- and remains itself governed by the AGPLv3
 * as part of that combination.
 *
 * This program is distributed in the hope that it will be useful, but
 * WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the GNU Affero
 * General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program. If not, see <https://www.gnu.org/licenses/>.
 */

package com.music.bitchord.playback.smart

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * Turns stored analysis into a concrete transition plan for one pair of
 * tracks.
 *
 * Nothing here touches PCM; the planner decides *where* a transition happens
 * and *how* ambitious it is. [CrossfadeController] is what executes a plan: it
 * reads the timing fields ([TransitionPlan.transitionStart], [TransitionPlan.fadeSeconds]),
 * cues the incoming track to [TransitionPlan.incomingCueTime] instead of 0,
 * stretches it by [TransitionPlan.incomingPlaybackRate] to align tempo, and
 * renders [TransitionPlan.transitionStyle] as filtering across the blend —
 * a closing low-pass over the outgoing track for [TransitionStyle.DJ_FILTER],
 * a low-end handover at [TransitionPlan.bassSwapFraction] for
 * [TransitionStyle.DJ_BLEND]. The gain curve underneath is equal-power in every
 * case; see [com.music.bitchord.playback.TransitionFilterProcessor].
 */

/** Which crossfade behaviour the listener asked for. */
enum class CrossfadeMode { STANDARD, SMART }

/**
 * The minimal facts about a queue item the planner needs, independent of
 * Media3's `MediaItem` — kept separate so this file stays pure and testable
 * without constructing one.
 */
data class TransitionTrackInfo(
    val id: String,
    val durationMs: Long,
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val albumId: String = "",
)

/** Beats in one musical bar. Automix plans transitions in bars, never beats. */
const val BEATS_PER_BAR = 4

/** Shortest Automix overlap. Sixteen beats, not sixteen bars. */
const val MIN_TRANSITION_BARS = 4

/** Longest Automix overlap. One hundred and twenty-eight beats. */
const val MAX_TRANSITION_BARS = 32

/**
 * Maximum musical overlap, in beats.
 *
 * Kept as a beat ceiling because the renderer and the planners below already
 * work in beats. The product range is [MIN_TRANSITION_BARS]..[MAX_TRANSITION_BARS]
 * bars, and every duration cap is applied in whole bars afterwards.
 */
private const val AUTO_TRANSITION_MAX_BEATS = (MAX_TRANSITION_BARS * BEATS_PER_BAR).toDouble()

/**
 * A safety ceiling on wall-clock overlap. It exists only to stop a pathological
 * 40 BPM grid from turning a musical choice into a minute-long blend; normal
 * tracks are bounded by their intros, mix-out anchors and duration first.
 */
private const val AUTO_TRANSITION_MAX_SECONDS = 96.0
private const val AUTO_FALLBACK_SECONDS = 8.0

/** Classic mode keeps its historical two-to-four-bar range. */
private const val CLASSIC_MIN_FADE_BEATS = 4
private const val CLASSIC_MAX_FADE_BEATS = 16
private const val CLASSIC_MAX_OVERLAP_SECONDS = 16.0
private const val CLASSIC_MIN_SECONDS = 4.0
private const val CLASSIC_FAST_MIN_SECONDS = 6.0
private const val CLASSIC_MAX_SECONDS = 12.0

/** Below this a track would spend too much of itself transitioning to be worth planning. */
private const val MIN_SMART_DURATION_SECONDS = 45.0

/** Leave enough incoming material after a calibrated handoff to avoid landing in its outro. */
private const val MIN_INCOMING_CLEARANCE_SECONDS = 5.0

private val KEY_INDEX = mapOf(
    "C" to 0, "C♯" to 1, "D♭" to 1, "D" to 2, "D♯" to 3, "E♭" to 3,
    "E" to 4, "F" to 5, "F♯" to 6, "G♭" to 6, "G" to 7, "G♯" to 8,
    "A♭" to 8, "A" to 9, "A♯" to 10, "B♭" to 10, "B" to 11,
)

/** Anything matching this is spoken or already a performance; mixing it is never wanted. */
private val BLOCKED_TEXT = Regex(
    """\b(podcast|episode|audiobook|live|concert|performance)\b""",
    RegexOption.IGNORE_CASE,
)

/** How the renderer should execute a planned transition. */
enum class TransitionStyle {
    /** A constant-power fade, unfiltered. The only style the bottom tier permits. */
    EQUAL_POWER,

    /** Album siblings played through: a near-instant handoff, not a mix. */
    GAPLESS,

    /** Beat-aligned blend with a bass swap, for matching or near-matching tempi. */
    DJ_BLEND,

    /** Filtered handoff for tempi too far apart to blend flat. */
    DJ_FILTER,
}

/**
 * The gesture used inside an unmatched-tempo [TransitionStyle.DJ_FILTER].
 *
 * This is deterministic per pair rather than random per planner tick: the
 * planner runs repeatedly while a song plays, and a genuinely random answer
 * would make the marker and the renderer change their minds before arming.
 */
enum class FilterTransitionVariant {
    /**
     * No filtering at all: both tracks keep their full range and both low
     * ends play together across the overlap.
     *
     * The listener's way of saying "no filter move here" without giving up the
     * blend or its beat matching, where [SWEEP] and [BASS_HANDOFF] would each
     * take a low end out from under one of the two.
     */
    FULL_RANGE,

    /** Strong complementary high/low-pass sweep. */
    SWEEP,

    /** Lighter colour change with a conspicuous low-end and fader handoff. */
    BASS_HANDOFF,

    /**
     * One low end at a time, and the change is a switch rather than a fade:
     * the outgoing track keeps the bass until half the overlap is gone, then
     * the incoming one has it whole.
     *
     * A DJ's hard swap. Nothing is ever cross-faded between the two kicks, so
     * there is no window in which both are heard at once and none in which
     * neither is.
     */
    HARD_BASS_SWAP,

    /** Filter ride whose outgoing side trails away through the beat-synced echo. */
    ECHO_RIDE,
}

/**
 * The planned transition for one pair of tracks, in outgoing-track timeline
 * seconds.
 *
 * A plan is produced on every tick; [shouldStart] is what says the playhead
 * has actually reached it. [markerVisible] is separate because a future UI
 * may want to draw the upcoming transition before it begins. When [blocked]
 * is true nothing should happen at all and [reason] says why.
 */
data class TransitionPlan(
    val shouldStart: Boolean = false,
    val markerVisible: Boolean = false,
    val blocked: Boolean = false,
    val reason: String = "",
    val transitionStart: Double = 0.0,
    val transitionEnd: Double = 0.0,
    val fadeSeconds: Double = 0.0,
    val transitionStyle: TransitionStyle = TransitionStyle.EQUAL_POWER,
    /** Where in the incoming track playback should be cued to when the transition opens. */
    val incomingCueTime: Double = 0.0,
    /** Where the incoming track's arrangement lands, on its own timeline. */
    val incomingHandoffTime: Double = 0.0,
    val incomingPlaybackRate: Double = 1.0,
    /**
     * Advanced Automix: the speed-up the *outgoing* track is brought up to
     * over its last beats before the blend, when it is the slower of the two.
     * Tempo only ever moves up, so at most one of this and
     * [incomingPlaybackRate] is above 1, and neither is ever below it.
     */
    val outgoingPlaybackRate: Double = 1.0,
    val handoffStartSeconds: Double = 0.0,
    val handoffDuration: Double = 0.0,
    val pickupSeconds: Double = 0.0,
    /** Beats in the rendered overlap. Kept for the renderer; musical size is [transitionBars]. */
    val transitionBeats: Int = 0,
    /** Whole bars in the rendered overlap. This is the product-facing transition size. */
    val transitionBars: Int = 0,
    /**
     * The largest whole-bar overlap this pair could carry, or 0 when nothing
     * was planned.
     *
     * The ceiling rather than the chosen size, so that a listener moving the
     * handoff can be shown how far back they may put it: a request beyond
     * this is refused by the planner, and a panel that let the line travel
     * past it would be offering a move that cannot happen.
     */
    val maxTransitionBars: Int = 0,
    val bassSwap: Boolean = false,
    val handoffFraction: Double = HANDOFF_FRACTION,
    val bedPosition: Double = BED_POSITION,
    val bassSwapFraction: Double = 0.7,
    val filterSweep: Double = 0.0,
    /** The stable per-pair gesture for [TransitionStyle.DJ_FILTER]. */
    val filterVariant: FilterTransitionVariant = FilterTransitionVariant.SWEEP,
    /**
     * The tone shape the arriving track carries through the overlap, or null
     * for none.
     *
     * The listener's own choice, honoured as asked: unlike the style and the
     * size, a tone shape has nothing to be compatible with — it is applied to
     * one side and it either runs or it does not.
     */
    val eqShape: TransitionEqShape? = null,
    /**
     * The shape of the two faders across the overlap.
     *
     * [TransitionVolumeShape.AUTO] is the equal-power pair every transition
     * has used; anything else is the listener's own statement about how the
     * outgoing track leaves and the incoming one arrives.
     */
    val volumeShape: TransitionVolumeShape = TransitionVolumeShape.AUTO,
    /**
     * How strongly the two tracks are expected to be singing over each other
     * through this overlap, 0..1; see [vocalOverlapAmount].
     *
     * Separate from [filterSweep] because they answer to different things.
     * [filterSweep] is a property of the *style* — a filter ride is what an
     * unmatched pair gets instead of a beat-matched blend — and a blend
     * deliberately asks for none of it. This is a property of the *material*, and
     * it applies whatever the style: two tempo-matched vocals sitting on the same
     * grid is the case a blend handles worst, precisely because nothing about the
     * arrangement is going to separate them.
     *
     * Zero whenever either track lacks a vocal mask, which leaves every style
     * rendering exactly as it did before this existed.
     */
    val vocalOverlap: Double = 0.0,
    /**
     * The tempi the overlap is built on, which are **not** the analyses' raw
     * BPMs: the incoming one has been folded into the outgoing one's octave.
     * Zero when the plan is not beat-matched.
     */
    val outgoingBpm: Double = 0.0,
    val incomingBpm: Double = 0.0,
    /**
     * One beat of the outgoing grid in seconds, or 0 when that grid is not
     * trusted. Advanced Automix lands its gain and filter moves on these beats.
     */
    val beatSeconds: Double = 0.0,
    /**
     * Both grids are trusted and the tempi are matched, so the renderer may
     * nudge the incoming track's speed to hold the two beats in phase.
     */
    val phaseLock: Boolean = false,
    /**
     * Advanced Automix echo out: the delay time, in seconds, the outgoing
     * track's last beat repeats at as it leaves, or 0 for no echo. Planned only
     * where the outgoing file has at least [ECHO_REPEATS] of these left after
     * the transition ends, because the tail is generated from the outgoing
     * player's own (silenced) audio and dies with it.
     */
    val echoSeconds: Double = 0.0,
    /** Why the policy landed where it did, when it declined to be more ambitious. */
    val policyReasons: List<String> = emptyList(),
) {
    /** Convenience for the engine, which schedules in milliseconds. */
    val fadeMs: Long get() = (fadeSeconds * 1000).roundToLong()
}

private fun blocked(reason: String, transitionStart: Double = 0.0, transitionEnd: Double = 0.0) =
    TransitionPlan(
        blocked = true,
        reason = reason,
        transitionStart = transitionStart,
        transitionEnd = transitionEnd,
    )

private fun trackDurationSeconds(track: TransitionTrackInfo?): Double =
    if (track == null || track.durationMs <= 0) 0.0 else track.durationMs / 1000.0

private fun itemText(track: TransitionTrackInfo?): String =
    if (track == null) "" else listOf(track.title, track.artist, track.album)
        .filter { it.isNotBlank() }
        .joinToString(" ")

/** A small stable hash so the same queue pair always receives the same gesture on every target. */
private fun filterVariantFor(current: TransitionTrackInfo?, next: TransitionTrackInfo?): FilterTransitionVariant {
    var hash = 0xCBF29CE484222325uL
    val key = "${current?.id.orEmpty()}\u0000${next?.id.orEmpty()}"
    for (character in key) {
        hash = (hash xor character.code.toULong()) * 0x100000001B3uL
    }
    return AUTO_FILTER_VARIANTS[(hash % AUTO_FILTER_VARIANTS.size.toULong()).toInt()]
}

/**
 * The gestures Automix may choose on its own.
 *
 * [FilterTransitionVariant.FULL_RANGE] and
 * [FilterTransitionVariant.HARD_BASS_SWAP] are deliberately absent: the first
 * is "leave the spectrum alone", which the analysis has no evidence to prefer
 * over a real move, and the second is a hard switch a listener asks for by
 * name rather than one the pair's character should spring on them. Both stay
 * available in the Filter row.
 */
private val AUTO_FILTER_VARIANTS = listOf(
    FilterTransitionVariant.SWEEP,
    FilterTransitionVariant.BASS_HANDOFF,
    FilterTransitionVariant.ECHO_RIDE,
)

/**
 * Gapless is for an album being played through, not for any two songs that
 * happen to share an album. A playlist, a manual queue or a shuffle that
 * lands two album siblings back to back is a mix, and gets mixed; the caller
 * decides which of those it is via `albumSequential` and says so explicitly.
 */
private fun sameAlbum(left: TransitionTrackInfo?, right: TransitionTrackInfo?): Boolean {
    if (left == null || right == null) return false
    if (left.albumId.isNotBlank() && left.albumId == right.albumId) return true
    return left.album.isNotBlank() && left.album == right.album && left.artist == right.artist
}

/** Folds [nextBpm] into the same octave as [currentBpm] and returns the ratio between them. */
private fun normalizedTempoRatio(currentBpm: Double, nextBpm: Double): Double {
    if (currentBpm <= 0 || nextBpm <= 0) return 1.0
    var ratio = nextBpm / currentBpm
    while (ratio > 1.5) ratio /= 2
    while (ratio < 0.67) ratio *= 2
    return ratio
}

/**
 * How close two tempi are, with 1 meaning the same tempo.
 *
 * Folded into the same octave first, so a track counted at half time against
 * another still reads as the pair it is.
 */
fun tempoRatio(currentBpm: Double, nextBpm: Double): Double =
    normalizedTempoRatio(currentBpm, nextBpm)

/**
 * Whether two keys, as the analyser spells them, are close enough to blend.
 *
 * A fifth is as close as a second here: it is the move every DJ makes.
 */
fun keysCompatible(leftKey: String, rightKey: String): Boolean =
    harmonicallyCompatible(leftKey.trim(), rightKey.trim())

private fun splitKey(key: String): Pair<Int?, String?> {
    val parts = key.trim().split(' ')
    return KEY_INDEX[parts.firstOrNull()] to parts.getOrNull(1)
}

private fun keyDistance(left: String, right: String): Int? {
    val (leftIndex, leftMode) = splitKey(left)
    val (rightIndex, rightMode) = splitKey(right)
    if (leftIndex == null || rightIndex == null) return null
    val pitchDistance = min((leftIndex - rightIndex + 12) % 12, (rightIndex - leftIndex + 12) % 12)
    return pitchDistance + if (leftMode != null && rightMode != null && leftMode != rightMode) 1 else 0
}

private fun harmonicallyCompatible(left: String, right: String): Boolean {
    val (leftIndex, leftMode) = splitKey(left)
    val (rightIndex, rightMode) = splitKey(right)
    if (leftIndex == null || rightIndex == null) return false
    val distance = min((leftIndex - rightIndex + 12) % 12, (rightIndex - leftIndex + 12) % 12)
    if (leftMode != null && rightMode != null && leftMode != rightMode) return distance <= 1
    // A fifth is as close as a second here: it is the move every DJ makes.
    return distance <= 2 || distance == 5
}

/** A key the analyzer was not confident about is no key at all. */
private fun trustedKey(analysis: TrackAnalysis): String =
    if (analysis.key.isBlank() || analysis.keyConfidence < 0.25) "" else analysis.key

private fun nearestTimedValue(
    values: List<Double>,
    target: Double,
    tolerance: Double = Double.POSITIVE_INFINITY,
    minimum: Double = 0.0,
): Double? = values
    .filter { it.isFinite() && it >= minimum && abs(it - target) <= tolerance }
    .minByOrNull { abs(it - target) }

private fun timedValueNearOrBefore(
    values: List<Double>,
    target: Double,
    tolerance: Double = Double.POSITIVE_INFINITY,
    minimum: Double = 0.0,
): Double? = values
    .filter { it.isFinite() && it >= minimum && it <= target && target - it <= tolerance }
    .maxOrNull()

/**
 * Snaps a transition start onto the outgoing track's grid: a phrase boundary
 * if one is near, a downbeat otherwise, and the raw target when neither is.
 */
private fun alignedTransitionStart(
    analysis: TrackAnalysis,
    target: Double,
    end: Double,
    preferEarlier: Boolean,
    minimum: Double,
): Double {
    val interval = analysis.beatInterval.orZero().takeIf { it > 0 }
        ?: if (analysis.bpm.orZero() > 0) 60 / analysis.bpm else 0.0
    val phraseTolerance = max(1.0, interval * 4)
    val downbeatTolerance = max(0.75, interval * 2)
    val phrase = if (preferEarlier) {
        timedValueNearOrBefore(analysis.phraseBoundaries, target, phraseTolerance, minimum)
    } else {
        nearestTimedValue(analysis.phraseBoundaries, target, phraseTolerance, minimum)
    }
    val downbeat = if (preferEarlier) {
        timedValueNearOrBefore(analysis.downbeats, target, downbeatTolerance, minimum)
    } else {
        nearestTimedValue(analysis.downbeats, target, downbeatTolerance, minimum)
    }
    return clamp(phrase ?: downbeat ?: target, minimum, end)
}

/**
 * However well a later drop scores, a transition never cues the incoming song
 * more than this far into itself. Without it a main drop two minutes in was a
 * perfectly good mix-in candidate, and the listener arrived at a song with
 * twenty seconds left.
 */
const val MAX_INCOMING_SKIP_FRACTION = 0.25

/** The deepest an incoming song of [length] seconds may be cued; unbounded when the length is unknown. */
fun latestIncomingCue(length: Double): Double =
    if (length.isFinite() && length > 0) length * MAX_INCOMING_SKIP_FRACTION else Double.POSITIVE_INFINITY

/**
 * Where the incoming track's arrangement arrives: the point the outgoing
 * track should be gone by. Never later than [latest]; a candidate past it is
 * passed over for the best one before it.
 */
 fun incomingCuePoint(analysis: TrackAnalysis, latest: Double = Double.POSITIVE_INFINITY): Double {
    // A candidate at zero is the file's own opening, not an arrangement
    // arriving: every track's head analysis has one, and treating it as the
    // drop left the arriving track's runway at nothing. The sibling answer to
    // the same question — [incomingMixInPoint] — has always required a
    // candidate past zero, and the two disagreed about the same track.
    rankMixInCandidates(analysis).firstOrNull { it.time > 0.0 && it.time <= latest }?.let { return it.time }

    val interval = analysis.beatInterval.orZero().takeIf { it > 0 }
        ?: if (analysis.bpm.orZero() > 0) 60 / analysis.bpm else 0.0
    val downbeats = analysis.downbeats
    fun within(time: Double): Double =
        if (time <= latest) time else nearestAtOrBefore(downbeats, latest) ?: latest

    val analyzedMixIn = analysis.mixInTime
    if (analyzedMixIn.isFinite() && analyzedMixIn > 0) {
        return within(nearestTimedValue(downbeats, analyzedMixIn, max(0.5, interval * 2)) ?: analyzedMixIn)
    }

    val pickup = max(
        0.0,
        analysis.introEndTime.orZero().takeIf { it != 0.0 }
            ?: (analysis.audibleStartTime ?: analysis.pickupTime).orZero().takeIf { it != 0.0 }
            ?: analysis.firstBeat.orZero(),
    )
    val duration = analysis.duration.orZero().takeIf { it != 0.0 } ?: 300.0
    if (pickup > 0 && pickup < duration - 10) {
        downbeats.firstOrNull { it >= pickup }?.let { return within(it) }
    }
    val phrases = analysis.phraseBoundaries
    if (phrases.size > 1 && phrases[1] > 4) return within(phrases[1])
    if (downbeats.size >= 8) return within(downbeats[min(8, downbeats.size - 1)].orZero())
    return within(pickup)
}

/**
 * [plan] with its incoming side pulled back to within [latestIncomingCue] of
 * [nextLength], by whole incoming bars so a beat-aligned entry stays aligned.
 * The backstop behind the capped candidate choice above, for every path —
 * an arrangement overlap or a stretch can still carry a cue past the line.
 */
private fun capIncomingSkip(
    plan: TransitionPlan,
    nextAnalysis: TrackAnalysis,
    nextLength: Double,
    incomingShift: Double = 0.0,
): TransitionPlan {
    // The listener's own move of the arriving track, taken first and in the
    // same breath as the cap below, because the two are the same kind of
    // adjustment: this function is the last word on where the arriving side
    // sits, and every path out of the planner comes through it.
    //
    // Both the cue and the handoff move, by the same amount and in the same
    // direction, so the arrangement the blend ends on is unchanged — the whole
    // track slides against the outgoing one and the two waveforms stay aligned
    // with each other. Positive is *later*, which is the way the editor's own
    // drag reads.
    val shifted = if (incomingShift == 0.0) {
        plan
    } else {
        plan.copy(
            incomingCueTime = max(0.0, plan.incomingCueTime - incomingShift),
            incomingHandoffTime = max(0.0, plan.incomingHandoffTime - incomingShift),
        )
    }
    val latest = latestIncomingCue(nextLength)
    if (shifted.incomingCueTime <= latest) return shifted
    val beat = nextAnalysis.beatInterval.orZero().takeIf { it > 0 }
        ?: if (nextAnalysis.bpm.orZero() > 0) 60 / nextAnalysis.bpm else 0.0
    val over = shifted.incomingCueTime - latest
    val shift = if (beat > 0) ceil(over / (4 * beat)) * 4 * beat else over
    val cue = max(0.0, shifted.incomingCueTime - shift)
    val moved = shifted.incomingCueTime - cue
    return shifted.copy(
        incomingCueTime = cue,
        incomingHandoffTime = max(cue, shifted.incomingHandoffTime - moved),
    )
}

/** Where the incoming track first makes sound, so the fade is not cued into its lead-in silence. */
private fun incomingStartPoint(analysis: TrackAnalysis): Double =
    listOfNotNull(analysis.audibleStartTime, analysis.pickupTime, analysis.firstBeat)
        .firstOrNull { it.isFinite() && it >= 0 } ?: 0.0

// ---------------------------------------------------------------------------
// WSOLA-style beat-matched phrase-switch plan (ported from WsolaPlanner.kt)
// ---------------------------------------------------------------------------

// The fade is bounded in whole bars because overlap length is musical. Four
// bars is the floor and thirty-two the ceiling. The beat constants below are
// only the renderer's vocabulary; every choice is made in bars.
private const val MIN_FADE_BEATS = MIN_TRANSITION_BARS * BEATS_PER_BAR
private const val MAX_FADE_BEATS = MAX_TRANSITION_BARS * BEATS_PER_BAR

// A safety ceiling on the whole overlap regardless of how long the incoming
// intro is. Duration and runway limits normally bite long before this does.
private const val MAX_OVERLAP_SECONDS = 96.0

/**
 * The whole-bar path's own ceiling on wall-clock overlap.
 *
 * Wider than [MAX_OVERLAP_SECONDS], because the product range runs to
 * [MAX_TRANSITION_BARS] and a bar is four beats: thirty-two bars at sixty BPM
 * is a hundred and twenty-eight seconds, which the ninety-six-second ceiling
 * would quietly shorten to twenty-four bars on any slow track. The listener
 * asked for thirty-two bars and should get thirty-two or a refusal, never
 * twenty-four.
 */
private const val MAX_ADVANCED_OVERLAP_SECONDS = 132.0

/**
 * Moving both decks by the same musical amount preserves the beat grid and
 * overlap length while putting the incoming arrangement inside the blend
 * instead of making it the finish line. Applied only to a content-end exit on
 * the outgoing side; a real structural/energy exit has already supplied the
 * earlier anchor.
 */
 const val ARRANGEMENT_OVERLAP_BEATS = 8

/**
 * One continuous equal-power fade across the whole overlap. 0.5/0.5 is the
 * plain symmetric crossfade, which is exactly the sin/cos pair
 * [com.music.bitchord.playback.CrossfadeController] rides — so at these values
 * the renderer already honours them, and anything else would need a two-segment
 * gain curve it does not have.
 */
const val HANDOFF_FRACTION = 0.5
const val BED_POSITION = 0.5

/** The prior for where the low end hands over, on a pairing with no useful structural change. */
private const val DEFAULT_BASS_SWAP_FRACTION = 0.7

/** Analysis may move the swap later than the prior, but never so late the outgoing low end survives almost to silence. */
private const val MAX_BASS_SWAP_FRACTION = 0.85

/** A normalized low-band step smaller than this is too weak to move the swap away from its prior. */
private const val MIN_BASS_STRUCTURE_SCORE = 0.25

/** Capped in absolute seconds too, so a long overlap does not scale the hold up with it. */
private const val BASS_SWAP_MAX_SECONDS = 6.0

/**
 * How far the outgoing track's low-pass sweep travels by the end of the
 * overlap, as a fraction of a full ride. 1.0 is the whole way down to
 * [com.music.bitchord.playback.CrossfadeController.FILTER_FLOOR_HZ].
 */
const val FILTER_SWEEP = 1.0

/** The outgoing track must have this much audio before the overlap and the incoming this much after it. */
private const val MIN_CLEARANCE_SECONDS = 5.0

/**
 * The plain crossfade's own bounds, used when the advanced whole-bar sizing
 * cannot be placed and the pair falls back to an equal-power fade.
 *
 * A fade shorter than [MIN_PLAIN_FADE_SECONDS] is not a fade — it is a cut
 * with a volume ramp on it — so a pair that cannot even fit that is left with
 * no transition at all, which is the one refusal here that is honest.
 */
private const val MIN_PLAIN_FADE_SECONDS = 1.0
private const val MAX_PLAIN_FADE_SECONDS = 12.0

/** The plain fade's length when the caller has none of its own to offer. */
private const val DEFAULT_PLAIN_FADE_SECONDS = 6.0

private fun averageEnergy(curve: List<EnergySample>, from: Double, until: Double): Double? {
    if (until <= from) return null
    var index = curve.binarySearchBy(from) { it.time }.let { if (it >= 0) it else -it - 1 }
    var sum = 0.0
    var count = 0
    while (index < curve.size && curve[index].time < until) {
        val point = curve[index++]
        if (point.time.isFinite() && point.energy.isFinite() && point.energy >= 0) {
            sum += point.energy
            count++
        }
    }
    return if (count > 0) sum / count else null
}

private fun lowEnergyReference(curve: List<EnergySample>): Double? {
    val energies = curve.map { it.energy }.filter { it.isFinite() && it >= 0 }.sorted()
    if (energies.isEmpty()) return null
    val upperDecile = energies[(energies.lastIndex * 0.9).toInt()]
    val reference = max(upperDecile, (energies.lastOrNull() ?: 0.0) * 0.25)
    return reference.takeIf { it > 1e-9 }
}

private fun lowEnergyResolution(curve: List<EnergySample>): Double {
    val gaps = curve.zipWithNext { left, right -> right.time - left.time }
        .filter { it.isFinite() && it > 0 }
        .sorted()
    return gaps.getOrNull(gaps.size / 2) ?: 0.0
}

/** Change in low-band energy across one beat either side of [at], normalized per track. */
private fun lowEnergyChange(
    curve: List<EnergySample>,
    reference: Double?,
    at: Double,
    windowSeconds: Double,
): Double? {
    if (curve.isEmpty() || reference == null || windowSeconds <= 0) return null
    val before = averageEnergy(curve, at - windowSeconds, at) ?: return null
    val after = averageEnergy(curve, at, at + windowSeconds) ?: return null
    return (after / reference).coerceIn(0.0, 1.5) -
        (before / reference).coerceIn(0.0, 1.5)
}

/** Chooses one shared-grid beat for the low-end handoff. */
private fun bassSwapFractionFor(
    analysis: TrackAnalysis,
    nextAnalysis: TrackAnalysis,
    transitionStart: Double,
    incomingCueTime: Double,
    outgoingBeatSeconds: Double,
    incomingBeatSeconds: Double,
    overlapSeconds: Double,
    overlapBeats: Int,
): Double {
    if (overlapSeconds <= 0) return DEFAULT_BASS_SWAP_FRACTION

    val latestFraction = min(MAX_BASS_SWAP_FRACTION, BASS_SWAP_MAX_SECONDS / overlapSeconds)
        .coerceIn(0.0, 1.0)
    val prior = min(DEFAULT_BASS_SWAP_FRACTION, latestFraction)
    if (overlapBeats < 2) return prior

    val earliestFraction = min(HANDOFF_FRACTION, latestFraction)
    val earliestBeat = ceil(earliestFraction * overlapBeats - 1e-9).toInt()
        .coerceIn(1, overlapBeats - 1)
    val latestBeat = floor(latestFraction * overlapBeats + 1e-9).toInt()
        .coerceIn(earliestBeat, overlapBeats - 1)
    val candidates = (earliestBeat..latestBeat).toList()
    val fallbackBeat = candidates.minWithOrNull(
        compareBy<Int> { abs(it.toDouble() / overlapBeats - prior) }
            .thenBy { if (it % 4 == 0) 0 else 1 },
    ) ?: return prior

    data class BassCandidate(val beat: Int, val score: Double)

    val outgoingReference = lowEnergyReference(analysis.lowEnergyCurve)
    val incomingReference = lowEnergyReference(nextAnalysis.lowEnergyCurve)
    val outgoingWindow = max(
        outgoingBeatSeconds,
        lowEnergyResolution(analysis.lowEnergyCurve) * 1.1,
    )
    val incomingWindow = max(
        incomingBeatSeconds,
        lowEnergyResolution(nextAnalysis.lowEnergyCurve) * 1.1,
    )
    val strongest = candidates.mapNotNull { beat ->
        val outgoingAt = transitionStart + beat * outgoingBeatSeconds
        val incomingAt = incomingCueTime + beat * incomingBeatSeconds
        val incomingChange = lowEnergyChange(
            nextAnalysis.lowEnergyCurve,
            incomingReference,
            incomingAt,
            incomingWindow,
        )
        val outgoingChange = lowEnergyChange(
            analysis.lowEnergyCurve,
            outgoingReference,
            outgoingAt,
            outgoingWindow,
        )
        if (incomingChange == null && outgoingChange == null) return@mapNotNull null
        BassCandidate(beat, (incomingChange ?: 0.0) - (outgoingChange ?: 0.0))
    }.maxWithOrNull(
        compareBy<BassCandidate> { it.score }
            .thenBy { if (it.beat % 4 == 0) 1 else 0 }
            .thenBy { -abs(it.beat.toDouble() / overlapBeats - prior) },
    )

    val chosenBeat = strongest?.takeIf { it.score >= MIN_BASS_STRUCTURE_SCORE }?.beat
        ?: fallbackBeat
    return chosenBeat.toDouble() / overlapBeats
}

/**
 * How vocal the planned overlap is on both sides at once, measured over the
 * windows the plan actually blends.
 *
 * The two windows are not the same length in wall-clock terms whenever the
 * incoming track is being stretched: [incomingPlaybackRate] above 1 means it
 * covers proportionally more of its own timeline in the same number of seconds,
 * so the incoming window is scaled by it rather than copied from the outgoing
 * one. Getting that wrong would measure a window the listener never hears.
 *
 * Answers zero for a degenerate span and for any track without a mask, so every
 * caller can set this unconditionally.
 */
private fun plannedVocalOverlap(
    analysis: TrackAnalysis,
    nextAnalysis: TrackAnalysis,
    transitionStart: Double,
    transitionEnd: Double,
    incomingCueTime: Double,
    incomingPlaybackRate: Double,
): Double {
    val outgoingSpan = transitionEnd - transitionStart
    if (outgoingSpan <= 0.0 || !outgoingSpan.isFinite()) return 0.0
    val rate = incomingPlaybackRate.takeIf { it.isFinite() && it > 0 } ?: 1.0
    return simultaneousVocalFraction(
        outgoing = analysis,
        incoming = nextAnalysis,
        outStart = transitionStart,
        outEnd = transitionEnd,
        inStart = incomingCueTime,
        rate = rate,
    ) ?: 0.0
}

private fun nearestAtOrBefore(values: List<Double>, target: Double): Double? =
    values.filter { it.isFinite() && it >= 0 && it <= target }.maxOrNull()

/**
 * The outcome of planning one beat-matched transition.
 *
 * [Refused] is a routing decision, not an error: the caller falls back to the
 * adaptive overlap below, which degrades further on its own.
 */
sealed interface WsolaPlanResult {
    data class Refused(val reason: String) : WsolaPlanResult

    /** All times are seconds on each track's own media timeline. */
    data class Planned(
        val tier: TransitionTier,
        val beatConfidence: Double,
        val mixOutType: String,
        val vocalClash: Boolean,
        val transitionStart: Double,
        val transitionEnd: Double,
        val overlapSeconds: Double,
        val beats: Int,
        val bars: Int,
        /**
         * The largest whole-bar overlap this pair could carry.
         *
         * The ceiling rather than the chosen size, so that a listener moving
         * the handoff can be shown how far back they may put it: a request
         * beyond this is refused, and a panel that let the line travel past
         * it would be offering a move that cannot happen.
         */
        val maxBars: Int = 0,
        val fadeBeats: Int,
        val handoffFraction: Double,
        val bedPosition: Double,
        val bassSwapFraction: Double,
        val filterSweep: Double,
        val outgoingBpm: Double,
        val incomingBpm: Double,
        val stretchRatio: Double,
        val incomingCueTime: Double,
        val incomingDropTime: Double,
        val incomingHandoffTime: Double,
        val incomingResumeTime: Double,
    ) : WsolaPlanResult
}

/**
 * Where the incoming track takes over: the best-ranked mix-in candidate no
 * later than [latest], snapped to a downbeat.
 */
fun incomingMixInPoint(analysis: TrackAnalysis, latest: Double = Double.POSITIVE_INFINITY): Double? {
    val beatSeconds = analysis.beatInterval.orZero().takeIf { it > 0 }
        ?: if (analysis.bpm.orZero() > 0) 60 / analysis.bpm else 0.0
    val tolerance = max(0.5, beatSeconds * 2)
    val target = listOfNotNull(
        rankMixInCandidates(analysis).firstOrNull { it.time <= latest }?.time,
        analysis.mixInTime,
    )
        .firstOrNull { it.isFinite() && it > 0 && it <= latest }
        ?: return null
    return nearestValue(analysis.downbeats, target, tolerance)?.takeIf { it <= latest } ?: target
}

/** Where the incoming track first makes sound. */
fun incomingAudibleStart(analysis: TrackAnalysis): Double = audibleStartOf(analysis)

/** Plans one beat-matched transition between [analysis] and [nextAnalysis]. */
fun planWsolaTransition(
    analysis: TrackAnalysis,
    nextAnalysis: TrackAnalysis,
    duration: Double = 0.0,
    nextDuration: Double = 0.0,
    advanced: Boolean = false,
): WsolaPlanResult = if (advanced) {
    planAdvancedWsolaTransition(analysis, nextAnalysis, duration, nextDuration)
} else {
    planClassicWsolaTransition(analysis, nextAnalysis, duration, nextDuration)
}

/**
 * Classic mode's original beat-matched plan.
 *
 * Kept separate from Advanced Automix on purpose: classic mode is a
 * compatibility contract with its historical one-to-four-bar range and
 * intro-relative handoff. Sharing the advanced bar planner here would make
 * turning the old behaviour off change the old behaviour.
 */
private fun planClassicWsolaTransition(
    analysis: TrackAnalysis,
    nextAnalysis: TrackAnalysis,
    duration: Double,
    nextDuration: Double,
): WsolaPlanResult {
    val policy = assessTransitionTier(analysis, nextAnalysis, advanced = false)
    if (policy.tier != TransitionTier.BEATMATCHED) {
        return WsolaPlanResult.Refused(policy.reasons.firstOrNull() ?: "policy")
    }

    val outgoingBpm = analysis.bpm.orZero()
    val incomingBpm = alignTempoOctave(outgoingBpm, nextAnalysis.bpm.orZero())
    val stretchRatio = outgoingBpm / incomingBpm

    val outgoingLength = max(duration.orZero(), analysis.duration.orZero())
    val incomingLength = max(nextDuration.orZero(), nextAnalysis.duration.orZero())
    if (outgoingLength <= 0 || incomingLength <= 0) return WsolaPlanResult.Refused("missing-duration")

    val incomingBeatSeconds = 60 / incomingBpm
    val outgoingBeatSeconds = 60 / outgoingBpm

    val incomingDropTime = incomingMixInPoint(nextAnalysis, latestIncomingCue(incomingLength))
    if (incomingDropTime == null || !incomingDropTime.isFinite() || incomingDropTime < 0) {
        return WsolaPlanResult.Refused("incoming-mix-in")
    }

    val contentEnd = analysis.contentEndTime.orZero().takeIf { it != 0.0 } ?: outgoingLength
    val mixOutAnchor = resolveMixOutAnchor(analysis, contentEnd = contentEnd, duration = outgoingLength)
    val unshiftedOverlapEnd = min(outgoingLength, mixOutAnchor.time)
    val outgoingArrangementOverlap =
        if (mixOutAnchor.type == "content_end") {
            min(ARRANGEMENT_OVERLAP_BEATS * outgoingBeatSeconds, MAX_DISCARDED_MUSIC_SECONDS)
        } else {
            0.0
        }
    val overlapEndTarget = max(MIN_CLEARANCE_SECONDS, unshiftedOverlapEnd - outgoingArrangementOverlap)

    val audibleStart = incomingAudibleStart(nextAnalysis)
    val availableFadeBeats = max(0.0, incomingDropTime - audibleStart) / incomingBeatSeconds
    val cappedByOverlap = floor(floor(CLASSIC_MAX_OVERLAP_SECONDS / incomingBeatSeconds) / 4).toInt() * 4
    if (cappedByOverlap < CLASSIC_MIN_FADE_BEATS) return WsolaPlanResult.Refused("overlap-too-long")
    var fadeBeats = minOf(
        CLASSIC_MAX_FADE_BEATS,
        cappedByOverlap,
        floor(availableFadeBeats / 4).toInt() * 4,
    )
    if (fadeBeats < CLASSIC_MIN_FADE_BEATS) fadeBeats = CLASSIC_MIN_FADE_BEATS

    fun clashOver(beats: Int): Boolean {
        val outStart = overlapEndTarget - beats * outgoingBeatSeconds
        val inStart = max(audibleStart, incomingDropTime - beats * incomingBeatSeconds)
        val outVocal = vocalActivityBetween(analysis, outStart, overlapEndTarget)
        val inVocal = vocalActivityBetween(nextAnalysis, inStart, incomingDropTime)
        val simultaneous = simultaneousVocalFraction(
            outgoing = analysis,
            incoming = nextAnalysis,
            outStart = outStart,
            outEnd = overlapEndTarget,
            inStart = inStart,
            rate = if (outgoingBeatSeconds > 0) incomingBeatSeconds / outgoingBeatSeconds else 1.0,
        )
        if (simultaneous != null && simultaneous > VOCAL_CLASH_TOLERANCE) return true
        if (isVocalClash(outVocal, inVocal)) return true
        if (beats > 8 && outVocal != null && outVocal >= VOCAL_ACTIVE_THRESHOLD) {
            val deepVocal = vocalActivityBetween(analysis, outStart, overlapEndTarget - 8 * outgoingBeatSeconds)
            if (deepVocal != null && deepVocal >= VOCAL_ACTIVE_THRESHOLD) return true
        }
        return false
    }
    var fadeVocalClash = clashOver(fadeBeats)
    while (fadeVocalClash && fadeBeats > CLASSIC_MIN_FADE_BEATS) {
        fadeBeats -= 4
        fadeVocalClash = clashOver(fadeBeats)
    }

    val coverableBeats = floor(max(0.0, incomingDropTime - audibleStart) / incomingBeatSeconds).toInt()
    val overlapBeats = min(fadeBeats, coverableBeats)
    if (overlapBeats < 1) return WsolaPlanResult.Refused("incoming-no-intro")

    val outgoingOverlapSeconds = overlapBeats * outgoingBeatSeconds
    val overlapSeconds = overlapBeats * incomingBeatSeconds

    val requestedIncomingHandoff =
        incomingDropTime + ARRANGEMENT_OVERLAP_BEATS * incomingBeatSeconds
    val maxIncomingHandoff = incomingLength - MIN_CLEARANCE_SECONDS
    if (maxIncomingHandoff < incomingDropTime) return WsolaPlanResult.Refused("incoming-too-short")
    val incomingHandoffTime = min(requestedIncomingHandoff, maxIncomingHandoff)
    val incomingCueTime = incomingHandoffTime - overlapSeconds
    if (incomingCueTime < audibleStart - 0.05) return WsolaPlanResult.Refused("incoming-no-runway")

    val startTarget = overlapEndTarget - outgoingOverlapSeconds
    val transitionStart = nearestAtOrBefore(analysis.downbeats, startTarget) ?: startTarget
    if (transitionStart < MIN_CLEARANCE_SECONDS) return WsolaPlanResult.Refused("outgoing-too-short")
    val transitionEnd = transitionStart + outgoingOverlapSeconds
    if (transitionEnd > outgoingLength + 0.05) return WsolaPlanResult.Refused("outgoing-overlap-overruns")

    val incomingResumeTime = incomingCueTime + overlapSeconds
    if (incomingResumeTime + MIN_CLEARANCE_SECONDS > incomingLength) {
        return WsolaPlanResult.Refused("incoming-too-short")
    }

    return WsolaPlanResult.Planned(
        tier = policy.tier,
        beatConfidence = policy.beatConfidence,
        mixOutType = mixOutAnchor.type,
        vocalClash = fadeVocalClash,
        transitionStart = transitionStart,
        transitionEnd = transitionEnd,
        overlapSeconds = overlapSeconds,
        beats = overlapBeats,
        bars = overlapBeats / BEATS_PER_BAR,
        fadeBeats = overlapBeats,
        handoffFraction = HANDOFF_FRACTION,
        bedPosition = BED_POSITION,
        bassSwapFraction = bassSwapFractionFor(
            analysis = analysis,
            nextAnalysis = nextAnalysis,
            transitionStart = transitionStart,
            incomingCueTime = incomingCueTime,
            outgoingBeatSeconds = outgoingBeatSeconds,
            incomingBeatSeconds = incomingBeatSeconds,
            overlapSeconds = overlapSeconds,
            overlapBeats = overlapBeats,
        ),
        filterSweep = FILTER_SWEEP,
        outgoingBpm = outgoingBpm,
        incomingBpm = incomingBpm,
        stretchRatio = stretchRatio,
        incomingCueTime = incomingCueTime,
        incomingDropTime = incomingDropTime,
        incomingHandoffTime = incomingHandoffTime,
        incomingResumeTime = incomingResumeTime,
    )
}

/** Plans Advanced Automix's whole-bar beat-matched transition. */
private fun planAdvancedWsolaTransition(
    analysis: TrackAnalysis,
    nextAnalysis: TrackAnalysis,
    duration: Double,
    nextDuration: Double,
): WsolaPlanResult {
    val policy = assessTransitionTier(analysis, nextAnalysis, advanced = true)
    if (policy.tier != TransitionTier.BEATMATCHED) {
        return WsolaPlanResult.Refused(policy.reasons.firstOrNull() ?: "policy")
    }

    val outgoingBpm = analysis.bpm.orZero()
    val incomingBpm = alignTempoOctave(outgoingBpm, nextAnalysis.bpm.orZero())
    val stretchRatio = outgoingBpm / incomingBpm

    val outgoingLength = max(duration.orZero(), analysis.duration.orZero())
    val incomingLength = max(nextDuration.orZero(), nextAnalysis.duration.orZero())
    if (outgoingLength <= 0 || incomingLength <= 0) return WsolaPlanResult.Refused("missing-duration")

    val incomingBeatSeconds = 60 / incomingBpm
    val outgoingBeatSeconds = 60 / outgoingBpm

    val incomingDropTime = incomingMixInPoint(nextAnalysis, latestIncomingCue(incomingLength))
    if (incomingDropTime == null || !incomingDropTime.isFinite() || incomingDropTime < 0) {
        return WsolaPlanResult.Refused("incoming-mix-in")
    }

    val contentEnd = analysis.contentEndTime.orZero().takeIf { it != 0.0 } ?: outgoingLength
    val mixOutAnchor = resolveMixOutAnchor(analysis, contentEnd = contentEnd, duration = outgoingLength)
    val unshiftedOverlapEnd = min(outgoingLength, mixOutAnchor.time)
    val outgoingArrangementOverlap =
        if (mixOutAnchor.type == "content_end") {
            min(ARRANGEMENT_OVERLAP_BEATS * outgoingBeatSeconds, MAX_DISCARDED_MUSIC_SECONDS)
        } else {
            0.0
        }
    val overlapEndTarget = max(MIN_CLEARANCE_SECONDS, unshiftedOverlapEnd - outgoingArrangementOverlap)

    val audibleStart = incomingAudibleStart(nextAnalysis)
    val requestedIncomingHandoff =
        incomingDropTime + ARRANGEMENT_OVERLAP_BEATS * incomingBeatSeconds
    val maxIncomingHandoff = incomingLength - MIN_CLEARANCE_SECONDS
    if (maxIncomingHandoff < incomingDropTime) return WsolaPlanResult.Refused("incoming-too-short")
    val incomingHandoffTime = min(requestedIncomingHandoff, maxIncomingHandoff)

    // The incoming side has to contain the whole blend before its arrangement
    // handoff. The outgoing side has to contain it before its chosen exit. Both
    // limits are counted in whole bars so a runtime cap can never leave the
    // renderer with a half-bar overlap.
    val availableIncomingBeats = max(0.0, incomingHandoffTime - audibleStart) / incomingBeatSeconds
    val availableOutgoingBeats = max(0.0, overlapEndTarget - MIN_CLEARANCE_SECONDS) / outgoingBeatSeconds
    val cappedByOverlap = floor(MAX_OVERLAP_SECONDS / incomingBeatSeconds).toInt()
    val maxBars = minOf(
        MAX_TRANSITION_BARS,
        floor(cappedByOverlap.toDouble() / BEATS_PER_BAR).toInt(),
        floor(availableIncomingBeats / BEATS_PER_BAR).toInt(),
        floor(availableOutgoingBeats / BEATS_PER_BAR).toInt(),
    )
    if (maxBars < MIN_TRANSITION_BARS) return WsolaPlanResult.Refused("overlap-too-long")

    val traits = PairTraits(analysis, nextAnalysis)
    val calm = energyScale(
        analysis = analysis,
        nextAnalysis = nextAnalysis,
        traits = traits,
        exitAt = mixOutAnchor.time,
        beatSeconds = outgoingBeatSeconds,
    ) > 1.0
    val desiredBars = recommendedTransitionBars(
        tempoFar = traits.tempoFar,
        keyClash = traits.keyClash,
        vocalConflict = traits.vocalConflict,
        keyCompatible = harmonicallyCompatible(trustedKey(analysis), trustedKey(nextAnalysis)),
        phaseLockable = traits.phaseLockable,
        calm = calm,
    )
    var fadeBars = min(desiredBars, maxBars)
    var fadeBeats = fadeBars * BEATS_PER_BAR

    fun clashOver(beats: Int): Boolean {
        val outStart = overlapEndTarget - beats * outgoingBeatSeconds
        val inStart = max(audibleStart, incomingDropTime - beats * incomingBeatSeconds)
        val outVocal = vocalActivityBetween(analysis, outStart, overlapEndTarget)
        val inVocal = vocalActivityBetween(nextAnalysis, inStart, incomingDropTime)

        // Instant-by-instant first, because it is the question actually being
        // asked. The mean-based test below only fires when *both* windows average
        // vocal across their whole length, which a real clash routinely does not:
        // an incoming track that starts singing a few seconds into the overlap
        // averages clear and still puts its opening line under the outgoing
        // vocal. This catches that, and it is what shrinks the overlap until the
        // two voices stop landing together.
        val simultaneous = simultaneousVocalFraction(
            outgoing = analysis,
            incoming = nextAnalysis,
            outStart = outStart,
            outEnd = overlapEndTarget,
            inStart = inStart,
            rate = if (outgoingBeatSeconds > 0) incomingBeatSeconds / outgoingBeatSeconds else 1.0,
        )
        if (simultaneous != null && simultaneous > VOCAL_CLASH_TOLERANCE) return true

        if (isVocalClash(outVocal, inVocal)) return true

        if (beats > 8 && outVocal != null && outVocal >= VOCAL_ACTIVE_THRESHOLD) {
            val deepVocal = vocalActivityBetween(analysis, outStart, overlapEndTarget - 8 * outgoingBeatSeconds)
            if (deepVocal != null && deepVocal >= VOCAL_ACTIVE_THRESHOLD) {
                return true
            }
        }
        return false
    }
    var fadeVocalClash = clashOver(fadeBeats)
    while (fadeVocalClash && fadeBeats > MIN_FADE_BEATS) {
        fadeBars -= 1
        fadeBeats = fadeBars * BEATS_PER_BAR
        fadeVocalClash = clashOver(fadeBeats)
    }

    val overlapBeats = fadeBeats
    val outgoingOverlapSeconds = overlapBeats * outgoingBeatSeconds
    val overlapSeconds = overlapBeats * incomingBeatSeconds

    val incomingCueTime = incomingHandoffTime - overlapSeconds
    if (incomingCueTime < audibleStart - 0.05) return WsolaPlanResult.Refused("incoming-no-runway")

    val startTarget = overlapEndTarget - outgoingOverlapSeconds
    val transitionStart = nearestAtOrBefore(analysis.downbeats, startTarget) ?: startTarget
    if (transitionStart < MIN_CLEARANCE_SECONDS) return WsolaPlanResult.Refused("outgoing-too-short")
    val transitionEnd = transitionStart + outgoingOverlapSeconds
    if (transitionEnd > outgoingLength + 0.05) return WsolaPlanResult.Refused("outgoing-overlap-overruns")

    val incomingResumeTime = incomingCueTime + overlapSeconds
    if (incomingResumeTime + MIN_CLEARANCE_SECONDS > incomingLength) {
        return WsolaPlanResult.Refused("incoming-too-short")
    }

    return WsolaPlanResult.Planned(
        tier = policy.tier,
        beatConfidence = policy.beatConfidence,
        mixOutType = mixOutAnchor.type,
        vocalClash = fadeVocalClash,
        transitionStart = transitionStart,
        transitionEnd = transitionEnd,
        overlapSeconds = overlapSeconds,
        beats = overlapBeats,
        bars = overlapBeats / BEATS_PER_BAR,
        // The ceiling the content allowed, so that the panel's line can be
        // clamped to a placement this pair could actually carry.
        maxBars = maxBars,
        fadeBeats = overlapBeats,
        handoffFraction = HANDOFF_FRACTION,
        bedPosition = BED_POSITION,
        bassSwapFraction = bassSwapFractionFor(
            analysis = analysis,
            nextAnalysis = nextAnalysis,
            transitionStart = transitionStart,
            incomingCueTime = incomingCueTime,
            outgoingBeatSeconds = outgoingBeatSeconds,
            incomingBeatSeconds = incomingBeatSeconds,
            overlapSeconds = overlapSeconds,
            overlapBeats = overlapBeats,
        ),
        filterSweep = FILTER_SWEEP,
        outgoingBpm = outgoingBpm,
        incomingBpm = incomingBpm,
        stretchRatio = stretchRatio,
        incomingCueTime = incomingCueTime,
        incomingDropTime = incomingDropTime,
        incomingHandoffTime = incomingHandoffTime,
        incomingResumeTime = incomingResumeTime,
    )
}

/**
 * The most ambitious move available: run the incoming track's instrumental
 * intro underneath the outgoing one and close on its drop. A refusal is a
 * routing decision, not an error: the caller falls back to the adaptive
 * overlap below, which degrades further on its own.
 */
private fun phraseSwitch(
    analysis: TrackAnalysis,
    nextAnalysis: TrackAnalysis,
    length: Double,
    nextLength: Double,
    advanced: Boolean,
    override: AutomixOverride? = null,
): TransitionPlan? {
    if (!harmonicallyCompatible(trustedKey(analysis), trustedKey(nextAnalysis))) return null

    val planned = planWsolaTransition(
        analysis = analysis,
        nextAnalysis = nextAnalysis,
        duration = length,
        nextDuration = nextLength,
        advanced = advanced,
    ) as? WsolaPlanResult.Planned ?: return null
    // Advanced mode never slows the incoming song or retimes the audible
    // outgoing song. A phrase switch that requires either degrades to the
    // vocal-aware filter planner below.
    if (advanced && planned.stretchRatio < 1.0) return null

    val overlap = planned.transitionEnd - planned.transitionStart
    val renderedIncomingRate = incomingRateFor(planned.stretchRatio, advanced)
    return TransitionPlan(
        markerVisible = true,
        transitionStart = planned.transitionStart,
        transitionEnd = planned.transitionEnd,
        fadeSeconds = overlap,
        handoffStartSeconds = 0.0,
        handoffDuration = overlap,
        incomingCueTime = planned.incomingCueTime,
        incomingHandoffTime = planned.incomingHandoffTime,
        incomingPlaybackRate = renderedIncomingRate,
        outgoingPlaybackRate = outgoingRateFor(planned.stretchRatio, advanced),
        pickupSeconds = incomingAudibleStart(nextAnalysis),
        transitionBeats = planned.beats,
        transitionBars = planned.bars,
        // How far back the listener may put the handoff for this pair.
        maxTransitionBars = planned.maxBars,
        bassSwap = true,
        handoffFraction = planned.handoffFraction,
        bedPosition = planned.bedPosition,
        bassSwapFraction = planned.bassSwapFraction,
        // Deliberately not `planned.filterSweep`. A phrase switch is the one
        // case where both decks are genuinely on the same grid, and the move
        // there is to hand the low end over on a beat, not to hide the outgoing
        // track behind a filter — filtering a blend this well aligned would
        // throw away the reason it was worth aligning. The renderer reads a
        // nonzero sweep as "ride the filter instead", so this says zero.
        filterSweep = 0.0,
        // The separation this style *does* need, and the one it cannot get from
        // alignment. Two tracks on a shared grid are the worst case for
        // overlapping voices precisely because nothing about the arrangement
        // pulls them apart — they sit in the same bar, in the same range, for the
        // whole blend. The renderer uses this to deepen the entry high-pass and
        // the exit low-pass without turning the blend into a filter ride.
        vocalOverlap = plannedVocalOverlap(
            analysis = analysis,
            nextAnalysis = nextAnalysis,
            transitionStart = planned.transitionStart,
            transitionEnd = planned.transitionEnd,
            incomingCueTime = planned.incomingCueTime,
            incomingPlaybackRate = renderedIncomingRate,
        ),
        outgoingBpm = planned.outgoingBpm,
        incomingBpm = planned.incomingBpm,
        beatSeconds = 60 / planned.outgoingBpm,
        // Playback speed remains fixed once either deck is audible.
        phaseLock = false,
        transitionStyle = TransitionStyle.DJ_BLEND,
        // The listener's tone shape for the arriving track. A phrase switch
        // keeps its own placement, but the shape rides on the arriving side
        // and does not care where the handoff lands.
        eqShape = override?.eq?.takeIf { !it.isFlat },
        // The listener's shape for the two faders. It rides on the blend
        // itself and does not care where the handoff lands either.
        volumeShape = override?.volume ?: TransitionVolumeShape.AUTO,
    )
}

private data class Overlap(
    val overlap: Double,
    val transitionBeats: Int,
    val transitionBars: Int,
    val incomingPlaybackRate: Double,
)

/** The tempo ratios [adaptiveOverlap] stretches the incoming track across; outside it the grids flam. */
private val STRETCH_WINDOW = 0.9..1.1

/**
 * How fast the incoming track plays for a blend whose incoming timeline must
 * run [mediaRatio] times the outgoing one's. Classically that is simply the
 * ratio, up or down. Advanced only speeds up the incoming track. Changing the
 * already-audible outgoing deck's AudioTrack rate causes discontinuities on
 * some Android routes, so a faster incoming track uses a filter transition.
 */
private fun incomingRateFor(mediaRatio: Double, advanced: Boolean): Double =
    roundRate(if (advanced && mediaRatio < 1) 1.0 else mediaRatio)

/** The audible outgoing deck is never tempo-shifted. */
private fun outgoingRateFor(mediaRatio: Double, advanced: Boolean): Double =
    1.0

private fun roundRate(rate: Double): Double = (rate * 10000).roundToInt() / 10000.0

/** Whole-track vocal likelihood above which both songs are taken to be sung through. */
private const val VOCAL_CONFLICT_PROBABILITY = 0.62

// ---------------------------------------------------------------------------
// Advanced Automix. Everything below is read only when the listener turned it
// on; with it off, [PairTraits] is never built and each branch that consults
// it falls through to the classic plan unchanged.
// ---------------------------------------------------------------------------

/** Longest advanced overlap, in beats. The product ceiling is 32 whole bars. */
private const val MAX_ADVANCED_BEATS = MAX_TRANSITION_BARS * BEATS_PER_BAR

/** Wall-clock safety ceiling; bar and duration limits normally bite first. */
private const val CALM_MAX_SECONDS = 96.0

/** How much of each side's edge is averaged to judge its energy. */
private const val ENERGY_WINDOW_BEATS = 8

/** A window below this fraction of its own track's mean energy is calm. */
private const val CALM_ENERGY = 0.7

/** A planned overlap singing over itself this much is worth trying another exit for. */
private const val VOCAL_REROUTE_OVERLAP = 0.3

/** At this overlap, musical variety yields to keeping only one lead vocal prominent. */
private const val VOCAL_SAFE_FALLBACK_THRESHOLD = 0.18

/** Conservative overlap used when both tracks look sung but a timed vocal mask is unavailable. */
private const val VOCAL_MASK_MISSING_PROTECTION = 0.55

/** ...and an alternative is taken only if it at least halves the collision. */
private const val VOCAL_REROUTE_GAIN = 0.5
private const val MAX_REROUTE_CANDIDATES = 3

/**
 * What an advanced plan needs to know about a pair beyond its tempo. Built
 * once per tick and shared by every exit [planTransition] tries, so the
 * whole-curve passes here are never repeated per candidate.
 */
private class PairTraits(analysis: TrackAnalysis, nextAnalysis: TrackAnalysis) {
    private val currentBpm = analysis.bpm.orZero()
    private val nextBpm = nextAnalysis.bpm.orZero()

    /**
     * Too far apart for a legal, audible match.
     *
     * Advanced Automix may speed up a slower incoming track, but never slows
     * one and never retimes the already-audible outgoing deck. A faster
     * incoming track therefore cannot be matched at all; a slower one can
     * when the speed-up stays inside [MAX_SPEED_UP]. Octave-equivalent tempi
     * are already the same musical pulse and need no stretch.
     */
    val tempoFar = currentBpm > 0 && nextBpm > 0 && run {
        val sameGrid = abs(1 - normalizedTempoRatio(currentBpm, nextBpm)) <= 0.05
        val incomingCanSpeedUp = nextBpm < currentBpm &&
            speedUpBetween(currentBpm, nextBpm) - 1 <= MAX_SPEED_UP
        !sameGrid && !incomingCanSpeedUp
    }
    val keyClash: Boolean = run {
        val left = trustedKey(analysis)
        val right = trustedKey(nextAnalysis)
        left.isNotEmpty() && right.isNotEmpty() && !harmonicallyCompatible(left, right)
    }
    /** Both keys are trusted and the pair moves comfortably between them. */
    val keyCompatible: Boolean = run {
        val left = trustedKey(analysis)
        val right = trustedKey(nextAnalysis)
        left.isNotEmpty() && right.isNotEmpty() && harmonicallyCompatible(left, right)
    }
    val vocalConflict = analysis.vocalProbability >= VOCAL_CONFLICT_PROBABILITY &&
        nextAnalysis.vocalProbability >= VOCAL_CONFLICT_PROBABILITY

    /** Both grids trusted and the stretch will match the tempi, so the beats can be held in phase. */
    val phaseLockable = currentBpm > 0 && nextBpm > 0 && !tempoFar &&
        analysis.beatConfidence.orZero() >= MIN_BEATMATCH_CONFIDENCE &&
        nextAnalysis.beatConfidence.orZero() >= MIN_BEATMATCH_CONFIDENCE

    /** Whether the outgoing grid is trusted enough to place a transition's edges on. */
    val outgoingGrid = currentBpm > 0 && analysis.beatConfidence.orZero() >= MIN_DJ_CONFIDENCE
    val outgoingMeanEnergy = meanEnergy(analysis.energyCurve)
    val incomingMeanEnergy = meanEnergy(nextAnalysis.energyCurve)
}

private fun meanEnergy(curve: List<EnergySample>): Double {
    var sum = 0.0
    var count = 0
    for (point in curve) {
        if (point.energy.isFinite() && point.energy >= 0) {
            sum += point.energy
            count++
        }
    }
    return if (count > 0) sum / count else 0.0
}

/**
 * How the energy either side of the join scales the overlap: 2 for a quiet
 * outro into a quiet intro, which wants a long blend, and 1 otherwise or
 * without evidence. Only ever lengthens: halving two peaks meeting made
 * blends noticeably shorter than classic Automix, which read as a regression.
 */
private fun energyScale(
    analysis: TrackAnalysis,
    nextAnalysis: TrackAnalysis,
    traits: PairTraits,
    exitAt: Double,
    beatSeconds: Double,
): Double {
    if (beatSeconds <= 0 || traits.outgoingMeanEnergy <= 0 || traits.incomingMeanEnergy <= 0) return 1.0
    val window = ENERGY_WINDOW_BEATS * beatSeconds
    val entry = incomingStartPoint(nextAnalysis)
    val out = averageEnergy(analysis.energyCurve, exitAt - window, exitAt) ?: return 1.0
    val into = averageEnergy(nextAnalysis.energyCurve, entry, entry + window) ?: return 1.0
    val outLevel = out / traits.outgoingMeanEnergy
    val inLevel = into / traits.incomingMeanEnergy
    return if (outLevel < CALM_ENERGY && inLevel < CALM_ENERGY) 2.0 else 1.0
}

/**
 * How many whole bars this pair earns before duration limits are applied.
 *
 * The factors are deliberately additive rather than averaged. A tempo match,
 * a compatible key, room for one voice and a calm join each make a longer
 * blend worthwhile; a tempo, key or vocal conflict makes four bars the safe
 * answer. Conflicts win outright, because a longer blend cannot repair two
 * voices landing together or two grids that cannot be held in phase.
 */
internal fun recommendedTransitionBars(
    tempoFar: Boolean,
    keyClash: Boolean,
    vocalConflict: Boolean,
    keyCompatible: Boolean,
    phaseLockable: Boolean,
    calm: Boolean,
): Int {
    if (tempoFar || keyClash || vocalConflict) return MIN_TRANSITION_BARS

    var bars = 8
    if (phaseLockable) bars += 8
    if (keyCompatible) bars += 4
    if (!vocalConflict) bars += 4
    if (calm) bars += 8
    return bars.coerceIn(MIN_TRANSITION_BARS, MAX_TRANSITION_BARS)
}

/**
 * [seconds] rounded to the nearest whole bar, or down to one when the nearest
 * would pass [maximum]; unchanged when not even one bar fits.
 */
private fun wholeBars(seconds: Double, beatSeconds: Double, maximum: Double): Double {
    if (beatSeconds <= 0) return seconds
    val bar = 4 * beatSeconds
    var bars = round(seconds / bar)
    if (bars * bar > maximum + 1e-6) bars = floor(maximum / bar + 1e-6)
    return if (bars >= 1) bars * bar else seconds
}

/** The outgoing downbeat at or up to [tolerance] before [time], so an exit lands on the one. */
private fun onDownbeatBefore(analysis: TrackAnalysis, time: Double, tolerance: Double): Double =
    timedValueNearOrBefore(analysis.downbeats, time, tolerance) ?: time

/**
 * How long a mix should run when the tracks are related but not phrase-switchable.
 *
 * The result is a requested number of whole bars. Duration, intro runway and
 * the outgoing track's remaining content are applied afterwards by [mixPlan],
 * because only that function knows where the join will sit.
 */
private fun adaptiveOverlap(
    analysis: TrackAnalysis,
    nextAnalysis: TrackAnalysis,
    traits: PairTraits? = null,
    energy: Double = 1.0,
    filterVariant: FilterTransitionVariant = FilterTransitionVariant.SWEEP,
): Overlap {
    val currentBpm = analysis.bpm.orZero()
    val nextBpm = nextAnalysis.bpm.orZero()
    if (currentBpm <= 0 || nextBpm <= 0) {
        return Overlap(AUTO_FALLBACK_SECONDS, 0, 0, 1.0)
    }

    val ratio = normalizedTempoRatio(currentBpm, nextBpm)
    if (traits == null) {
        // Classic mode is intentionally unchanged: its compact two-to-four-bar
        // fade is a separate compatibility contract. Automix always uses the
        // advanced planner above.
        val distance = keyDistance(trustedKey(analysis), trustedKey(nextAnalysis))
        val vocalConflict = analysis.vocalProbability >= VOCAL_CONFLICT_PROBABILITY &&
            nextAnalysis.vocalProbability >= VOCAL_CONFLICT_PROBABILITY
        val beats = if (!vocalConflict && (abs(1 - ratio) > 0.07 || (distance != null && distance > 4))) {
            CLASSIC_MAX_FADE_BEATS
        } else {
            CLASSIC_MIN_FADE_BEATS + 4
        }
        val beatSeconds = 60 / currentBpm
        val minimum = if (currentBpm >= 140) CLASSIC_FAST_MIN_SECONDS else CLASSIC_MIN_SECONDS
        return Overlap(
            overlap = clamp(beats * beatSeconds, minimum, CLASSIC_MAX_SECONDS),
            transitionBeats = beats,
            transitionBars = beats / BEATS_PER_BAR,
            incomingPlaybackRate = when {
                ratio in STRETCH_WINDOW -> roundRate(clamp(1 / ratio, 0.9, 1.1))
                else -> 1.0
            },
        )
    }

    val distance = keyDistance(trustedKey(analysis), trustedKey(nextAnalysis))
    val vocalConflict = analysis.vocalProbability >= VOCAL_CONFLICT_PROBABILITY &&
        nextAnalysis.vocalProbability >= VOCAL_CONFLICT_PROBABILITY
    val tempoFar = traits.tempoFar
    val keyClash = traits.keyClash
    val keyCompatible = traits.keyCompatible
    val phaseLockable = traits.phaseLockable
    val bars = recommendedTransitionBars(
        tempoFar = tempoFar,
        keyClash = keyClash,
        vocalConflict = vocalConflict,
        keyCompatible = keyCompatible,
        phaseLockable = phaseLockable,
        calm = energy > 1.0,
    )
    val transitionBeats = bars * BEATS_PER_BAR

    return Overlap(
        overlap = transitionBeats * (60 / currentBpm),
        transitionBeats = transitionBeats,
        transitionBars = bars,
        // The timeline ratio the blend runs at; [mixPlan] splits it between
        // the two players. Advanced stretches only a slower incoming track,
        // and folds half/double-time tempi together before doing so.
        incomingPlaybackRate = when {
            traits != null -> {
                val sameGrid = abs(1 - ratio) <= 0.05
                val alignedIncoming = alignTempoOctave(currentBpm, nextBpm)
                when {
                    traits.tempoFar || sameGrid -> 1.0
                    else -> roundRate(currentBpm / alignedIncoming)
                }
            }
            ratio in STRETCH_WINDOW -> roundRate(clamp(1 / ratio, 0.9, 1.1))
            else -> 1.0
        },
    )
}

/**
 * How many times an echo repeats before it is inaudible. The renderer's
 * feedback is sized to this, and the planner reserves this many repeats of
 * outgoing audio after the exit, so the two cannot disagree about how long a
 * tail lasts.
 */
const val ECHO_REPEATS = 5

/**
 * Where in a filter ride the outgoing track echoes out, before the renderer
 * snaps it to a bar: the same point its low end hands over.
 */
const val FILTER_ECHO_AT = 0.5

/** The longest echo time; a slow track's beat is clamped to it. */
const val MAX_ECHO_SECONDS = 1.0

/** Slack past the tail, so the outgoing file never ends under the last repeat. */
private const val ECHO_ROOM_MARGIN_SECONDS = 0.5

/**
 * A one-beat echo. The dotted three-quarter beat that was here first
 * syncopates against the outgoing track, which is its appeal on a matched
 * pair — and over an incoming track at another tempo it read as the outgoing
 * song glitching. On the beat, the repeats sound like the song, trailing off.
 */
private fun echoSecondsFor(beatSeconds: Double): Double = min(beatSeconds, MAX_ECHO_SECONDS)

fun echoTailSeconds(echoSeconds: Double): Double = echoSeconds * ECHO_REPEATS

private fun standardTransition(
    length: Double,
    playbackTime: Double,
    fadeSeconds: Double,
    minFadeSeconds: Double,
    reason: String = "standard",
    volumeShape: TransitionVolumeShape = TransitionVolumeShape.AUTO,
): TransitionPlan {
    val fade = clamp(fadeSeconds, minFadeSeconds, 12.0)
    val transitionStart = max(0.0, length - fade)
    val started = playbackTime >= transitionStart
    return TransitionPlan(
        shouldStart = started,
        markerVisible = true,
        transitionStart = transitionStart,
        transitionEnd = length,
        fadeSeconds = fade,
        transitionStyle = TransitionStyle.EQUAL_POWER,
        // The listener's shape for the faders travels even here: a plain
        // crossfade is still a transition, and a listener who asked for the
        // outgoing track to slam away asked for it of this one too.
        volumeShape = volumeShape,
        reason = if (started) reason else "before-$reason-window",
    )
}

/** A stale analysis paired with the wrong track is worse than no analysis at all. */
private fun analysisReadyForTrack(analysis: TrackAnalysis, track: TransitionTrackInfo?): Boolean {
    if (analysis.status.isBlank()) return true
    if (analysis.status != TrackAnalysis.STATUS_READY) return false
    return analysis.trackId.isBlank() || track?.id.isNullOrBlank() || analysis.trackId == track.id
}

/**
 * Plans the transition out of [currentTrack] and into [nextTrack].
 *
 * Called on every playback tick; the returned plan describes the transition
 * whether or not it has started yet.
 *
 * @param albumSequential true only when this is an album genuinely being
 *   played through in order, which is the sole case that earns a gapless
 *   handoff instead of a mix.
 * @param currentTime the outgoing track's playhead, in seconds.
 * @param advanced Advanced Automix: length from how well the pair agrees and
 *   how energetic the join is, edges on whole bars and downbeats, speed-ups
 *   of up to 10% to beat-match, an echo out where the outgoing track leaves
 *   singing, and another exit tried when the planned one sings over the
 *   incoming track. Off leaves every plan exactly as before.
 */
fun planTransition(
    analysis: TrackAnalysis = TrackAnalysis(),
    nextAnalysis: TrackAnalysis = TrackAnalysis(),
    currentTrack: TransitionTrackInfo? = null,
    nextTrack: TransitionTrackInfo? = null,
    currentTime: Double = 0.0,
    duration: Double = 0.0,
    fadeSeconds: Double = 6.0,
    minFadeSeconds: Double = 1.0,
    mode: CrossfadeMode = CrossfadeMode.STANDARD,
    albumSequential: Boolean = false,
    advanced: Boolean = false,
    override: AutomixOverride? = null,
): TransitionPlan {
    val length = max(duration.orZero(), trackDurationSeconds(currentTrack))
    val playbackTime = max(0.0, currentTime.orZero())
    if (length <= 0) return blocked("no-duration")

    val standardFade = clamp(fadeSeconds, minFadeSeconds, 12.0)
    if (mode != CrossfadeMode.SMART) {
        return standardTransition(length, playbackTime, standardFade, minFadeSeconds)
    }

    if (length < MIN_SMART_DURATION_SECONDS) {
        return blocked("short-duration-guard", transitionStart = length, transitionEnd = length)
    }

    // The listener's own answer for this track, when they have given one.
    //
    // "Not this song" is the only choice that overrides the planner outright:
    // the transition is left to the plain crossfade, with no beat match, no
    // filter and no cueing. Every other choice is a preference the planner
    // honours when it can execute it, and reports what it actually did.
    if (override != null && !override.enabled) {
        return standardTransition(
            length,
            playbackTime,
            standardFade,
            minFadeSeconds,
            "automix-off-for-track",
            // "Not this song" is about the *transition*, not about the volume:
            // the listener still means the shape they asked for when Automix
            // takes over again.
            override.volume ?: TransitionVolumeShape.AUTO,
        )
    }

    val analyzedContentEnd = analysis.contentEndTime.orZero().takeIf { it != 0.0 } ?: length
    val finalMixAnchor = if (analyzedContentEnd > 0 && analyzedContentEnd <= length) {
        analyzedContentEnd
    } else {
        length
    }
    // Ranked once and kept: the best is the anchor (what [resolveMixOutAnchor]
    // answers), and the rest are where an advanced plan looks for a vocal-free exit.
    val rankedMixOuts = rankMixOutCandidates(analysis, finalMixAnchor, length)
    val mixOutAnchor = rankedMixOuts.firstOrNull()
        ?.let { MixOutAnchor(it.time, it.type, it.discardedMusicSeconds) }
        ?: MixOutAnchor(finalMixAnchor, "content_end", 0.0)
    val hasInteriorMixOut = mixOutAnchor.time < finalMixAnchor - 1

    if (albumSequential && sameAlbum(currentTrack, nextTrack) && !hasInteriorMixOut) {
        val transitionStart = max(0.0, length - 0.45)
        val started = playbackTime >= transitionStart
        return TransitionPlan(
            shouldStart = started,
            markerVisible = true,
            transitionStart = transitionStart,
            transitionEnd = length,
            fadeSeconds = 0.12,
            transitionStyle = TransitionStyle.GAPLESS,
            reason = if (started) "same-album-gapless" else "before-gapless-window",
        )
    }

    if (BLOCKED_TEXT.containsMatchIn("${itemText(currentTrack)} ${itemText(nextTrack)}")) {
        return blocked("blocked-speech-or-live")
    }

    if (!analysisReadyForTrack(analysis, currentTrack) ||
        !analysisReadyForTrack(nextAnalysis, nextTrack)
    ) {
        return standardTransition(
            length,
            playbackTime,
            standardFade,
            minFadeSeconds,
            "smart-analysis-fallback",
            override?.volume ?: TransitionVolumeShape.AUTO,
        )
    }

    val preferredMixAnchor = min(length, mixOutAnchor.time)
    val mixAnchor =
        if (playbackTime >= preferredMixAnchor - 0.05 && preferredMixAnchor < finalMixAnchor - 1) {
            finalMixAnchor
        } else {
            preferredMixAnchor
        }

    val policy = assessTransitionTier(analysis, nextAnalysis, advanced)
    if (policy.tier == TransitionTier.PLAIN_CROSSFADE) {
        val transitionStart = max(0.0, mixAnchor - standardFade)
        val started = playbackTime >= transitionStart
        return TransitionPlan(
            shouldStart = started,
            markerVisible = true,
            transitionStart = transitionStart,
            transitionEnd = mixAnchor,
            fadeSeconds = mixAnchor - transitionStart,
            transitionStyle = TransitionStyle.EQUAL_POWER,
            incomingCueTime = incomingStartPoint(nextAnalysis),
            // The listener's shape for the faders, even on the plain tier.
            volumeShape = override?.volume ?: TransitionVolumeShape.AUTO,
            policyReasons = policy.reasons,
            reason = if (started) "smart-plain-crossfade" else "before-plain-crossfade-window",
        )
    }

    val nextLength = max(nextAnalysis.duration.orZero(), trackDurationSeconds(nextTrack))

    // The phrase switch is the most ambitious handoff the app has, and it
    // plans its own size and its own placement. A listener who has asked for
    // a particular shape — a size, a blend, a filter, an echo, a place to
    // start — asked for something the phrase switch cannot execute, so the
    // whole-bar path below answers instead: it is the path that can.
    //
    // A tone shape is the exception: it rides on the arriving side and does
    // not care where the handoff lands, so the phrase switch keeps its
    // placement and carries the shape with it.
    val overrideAsksForShape = override != null && !override.isEmpty && (
        override.bars > 0 ||
            override.style != null ||
            override.filter != null ||
            override.effects != null ||
            override.transitionStart > 0.0 ||
            override.transitionEnd > 0.0
        )

    phraseSwitch(analysis, nextAnalysis, length, nextLength, advanced, override)
        ?.takeIf { playbackTime < it.transitionEnd }
        ?.takeIf { !overrideAsksForShape }
        ?.let { plan ->
            val started = playbackTime >= plan.transitionStart
            return capIncomingSkip(
                plan.copy(
                    shouldStart = started,
                    policyReasons = policy.reasons,
                    reason = if (started) "smart-phrase-switch" else "before-phrase-switch",
                ),
                nextAnalysis,
                nextLength,
                override?.incomingCueShift ?: 0.0,
            )
        }

    val traits = if (advanced) PairTraits(analysis, nextAnalysis) else null
    // The listener's filter shape, when they chose one; otherwise the one the
    // pair's own character suggests.
    //
    // The listener's effect choice wins over the filter shape, because the
    // effect is the more specific statement: an echo tail *is* a filter ride,
    // and asking for one and then being given a plain sweep would be a
    // choice quietly ignored. Asking for no effect takes the echo back out
    // without otherwise changing the sweep.
    val filterVariant = if (traits != null) {
        val base = override?.filter ?: filterVariantFor(currentTrack, nextTrack)
        when (override?.effects) {
            AutomixEffect.ECHO_TAIL -> FilterTransitionVariant.ECHO_RIDE
            AutomixEffect.NONE ->
                if (base == FilterTransitionVariant.ECHO_RIDE) FilterTransitionVariant.SWEEP else base
            null -> base
        }
    } else {
        FilterTransitionVariant.SWEEP
    }
    val primary = mixPlan(
        analysis,
        nextAnalysis,
        mixAnchor,
        mixOutAnchor.type,
        length,
        nextLength,
        traits,
        filterVariant,
        override,
        standardFade,
    )
    // An exit where the outgoing track is still singing over the incoming one
    // is worth trading for another the analysis ranked, if one halves the
    // collision. Only planned while it could still be taken: once the playhead
    // is past a start, that plan has already been armed or lost.
    val plan = if (traits != null &&
        primary.vocalOverlap > VOCAL_REROUTE_OVERLAP &&
        playbackTime < primary.transitionStart
    ) {
        rankedMixOuts.asSequence()
            .filter { abs(it.time - mixAnchor) > 1.0 && it.time <= length }
            .take(MAX_REROUTE_CANDIDATES)
            // The listener's choice travels with the reroute: a second exit
            // is a better place to put the *same* transition, not a different
            // transition. Dropping it here would silently hand the plan back
            // to the app's own answer.
            .map {
                mixPlan(
                    analysis,
                    nextAnalysis,
                    it.time,
                    it.type,
                    length,
                    nextLength,
                    traits,
                    filterVariant,
                    override,
                    standardFade,
                )
            }
            .filter { playbackTime < it.transitionStart }
            .minByOrNull { it.vocalOverlap }
            ?.takeIf { it.vocalOverlap <= primary.vocalOverlap * VOCAL_REROUTE_GAIN }
            ?: primary
    } else {
        primary
    }
    val started = playbackTime >= plan.transitionStart
    return capIncomingSkip(
        plan.copy(
            shouldStart = started,
            policyReasons = policy.reasons + plan.policyReasons,
            reason = if (started) plan.reason else "before-${plan.reason}",
        ),
        nextAnalysis,
        nextLength,
        override?.incomingCueShift ?: 0.0,
    )
}

/** One fully resolved advanced placement, measured in whole outgoing bars. */
private data class AdvancedBarPlacement(
    val start: Double,
    val end: Double,
    val bars: Int,
    val incomingCueTime: Double,
    val gateSeconds: Double,
    /**
     * The largest whole-bar overlap this pair could carry.
     *
     * The ceiling rather than the chosen size: a listener dragging the
     * handoff needs to know how far back they may put it, and the only
     * honest answer is the one the content and the runway allow.
     */
    val maxBars: Int,
)

/**
 * Resolves the requested whole-bar overlap against what the two tracks can
 * actually carry.
 *
 * The order is fixed: request, content/runway caps, then placement. The
 * returned duration is therefore the overlap the renderer will produce, not
 * a musical request that later code may shorten or stretch.
 */
private fun planAdvancedBars(
    analysis: TrackAnalysis,
    nextAnalysis: TrackAnalysis,
    mixEnd: Double,
    incomingHandoffTime: Double,
    incomingPlaybackRate: Double,
    requestedBars: Int,
    requestedStart: Double = 0.0,
    requestedEnd: Double = 0.0,
    sameBeatBlend: Boolean,
): AdvancedBarPlacement? {
    val currentBpm = analysis.bpm.orZero()
    if (currentBpm <= 0.0) return null
    val beatSeconds = analysis.beatInterval.orZero().takeIf { it > 0.0 } ?: 60.0 / currentBpm
    val barSeconds = BEATS_PER_BAR * beatSeconds
    if (barSeconds <= 0.0 || !barSeconds.isFinite()) return null

    val requested = requestedBars.coerceIn(MIN_TRANSITION_BARS, MAX_TRANSITION_BARS)
    val rate = incomingPlaybackRate.takeIf { it.isFinite() && it > 0.0 } ?: 1.0
    val incomingAudibleStart = incomingStartPoint(nextAnalysis)
    val incomingRunway = max(0.0, incomingHandoffTime - incomingAudibleStart)

    // The listener's own end of the overlap, when they have dragged the panel's
    // box: the point at which the outgoing track is retired. It cannot be past
    // the point the analysis says the music ends — a blend over the outro is
    // blending silence — and it cannot be before the start they chose.
    val end = if (requestedEnd > 0.0) requestedEnd.coerceIn(0.0, mixEnd) else mixEnd

    // The outgoing side keeps a small clearance before the transition. The
    // incoming side must contain the whole blend before its arrangement
    // handoff; when it is stretched, its own runway is consumed faster and
    // therefore supports fewer wall-clock bars.
    val maxByOutgoing = floor((end - MIN_CLEARANCE_SECONDS) / barSeconds).toInt()
    // A shared-grid blend must end exactly at the incoming arrangement
    // handoff, so its runway limits the overlap. A filter ride may pass the
    // incoming drop near the end of the blend; it only needs somewhere to
    // start, which the audible-start floor below guarantees.
    val maxByIncoming = if (sameBeatBlend) {
        floor(incomingRunway / (rate * barSeconds)).toInt()
    } else {
        MAX_TRANSITION_BARS
    }
    val maxByWallClock = floor(MAX_ADVANCED_OVERLAP_SECONDS / barSeconds).toInt()
    val ceiling = minOf(maxByOutgoing, maxByIncoming, maxByWallClock)
    var bars = minOf(requested, ceiling)
    if (bars < MIN_TRANSITION_BARS) return null

    // The listener's own starting point, when they have dragged the panel's
    // box onto one.
    //
    // It decides the *size* rather than replacing the size: the overlap still
    // has to end at the mix point and still has to be whole bars, so the only
    // thing a chosen start can do is say how many whole bars fit between it
    // and that point. A start with no room for a legal overlap behind it is
    // refused and the planner's own placement stands — the panel then shows
    // the plan it got, not the one that was asked for.
    //
    // Rounded rather than floored: the panel's line is already on the bar
    // grid, and a start a hair under a bar line is that bar line, not the
    // bar before it.
    //
    // A start the listener has placed *and* an end they have placed are one
    // box: the end is taken as given and the start is honoured exactly where
    // they put it, with the size counted between them. The bars are then the
    // nearest whole number to what they drew, which is what the panel shows
    // them.
    var explicitStart = 0.0
    if (requestedStart > 0.0 && requestedEnd > 0.0) {
        val span = end - requestedStart
        val whole = round(span / barSeconds).toInt()
        if (whole in MIN_TRANSITION_BARS..ceiling && span >= MIN_TRANSITION_BARS * barSeconds) {
            explicitStart = requestedStart.coerceIn(0.0, end)
            bars = whole
        }
    } else if (requestedStart > 0.0) {
        val fromStart = round((end - requestedStart) / barSeconds).toInt()
        if (fromStart in MIN_TRANSITION_BARS..ceiling) bars = fromStart
    }

    val targetStart = if (explicitStart > 0.0) explicitStart else end - bars * barSeconds
    // The vocal gate waits for a gap in the outgoing track's singing. It is
    // skipped when the listener has placed the box themselves: they have said
    // where the handoff goes, and moving it to avoid a collision would be
    // moving the one thing they asked to have exactly where they asked.
    val gateSeconds = if (explicitStart > 0.0) 0.0 else v2VocalGate(analysis, targetStart, end)
    val gateBars = if (gateSeconds > 0.0) ceil(gateSeconds / barSeconds).toInt() else 0
    bars = (bars - gateBars).coerceAtLeast(MIN_TRANSITION_BARS)

    // The overlap the renderer will produce: the distance between the two
    // edges the listener drew, or the whole-bar distance the planner chose.
    val overlapSeconds = if (explicitStart > 0.0) end - explicitStart else bars * barSeconds
    val start = if (explicitStart > 0.0) explicitStart else end - overlapSeconds
    val cue = max(
        incomingAudibleStart,
        incomingHandoffTime - overlapSeconds * rate,
    )
    return AdvancedBarPlacement(
        start = start,
        end = end,
        bars = bars,
        incomingCueTime = cue,
        gateSeconds = gateSeconds,
        maxBars = ceiling.coerceAtLeast(MIN_TRANSITION_BARS),
    )
}

/**
 * The adaptive overlap ending at [mixAnchor]: a beat-matched blend when the
 * tempi agree, a filter ride when they don't. Timing only; the caller
 * decides whether it has started.
 */
private fun mixPlan(
    analysis: TrackAnalysis,
    nextAnalysis: TrackAnalysis,
    mixAnchor: Double,
    mixOutType: String,
    length: Double,
    nextLength: Double,
    traits: PairTraits?,
    filterVariant: FilterTransitionVariant,
    override: AutomixOverride? = null,
    /** The plain crossfade's own length, used when the advanced sizing cannot be placed. */
    plainFadeSeconds: Double = DEFAULT_PLAIN_FADE_SECONDS,
): TransitionPlan {
    val currentBpm = analysis.bpm.orZero()
    val nextBpm = nextAnalysis.bpm.orZero()
    val gridBeatSeconds = if (traits?.outgoingGrid == true) 60 / currentBpm else 0.0
    val energy = if (traits != null) {
        energyScale(analysis, nextAnalysis, traits, mixAnchor, gridBeatSeconds)
    } else {
        1.0
    }
    val (overlap, transitionBeats, transitionBars, incomingPlaybackRate) = adaptiveOverlap(
        analysis, nextAnalysis, traits, energy, filterVariant,
    )
    val handoffBpm = if (currentBpm > 0) currentBpm else nextBpm
    // Advanced also blends any pair a speed-up matches on two trusted grids —
    // the 5-10% apart that used to be left to a filter ride.
    val sameBeatBlend = (traits == null || incomingPlaybackRate >= 1.0) && (
        currentBpm > 0 && nextBpm > 0 &&
            abs(1 - normalizedTempoRatio(currentBpm, nextBpm)) <= 0.05 &&
            (analysis.beatConfidence.orZero() >= 0.2 || nextAnalysis.beatConfidence.orZero() >= 0.2) ||
            traits?.phaseLockable == true
        )
    val outgoingArrangementOverlap =
        if (sameBeatBlend && mixOutType == "content_end") {
            min(ARRANGEMENT_OVERLAP_BEATS * 60 / currentBpm, MAX_DISCARDED_MUSIC_SECONDS)
        } else {
            0.0
        }
    val arrangementEnd = max(0.0, mixAnchor - outgoingArrangementOverlap)
    // Advanced: the exit pulled back onto a downbeat, so whatever the incoming
    // track lands on at the end of the overlap lands on the one.
    //
    // A var because the listener's own box may move it: the panel draws an
    // overlap with two edges, and the edge at the end is the point at which
    // the outgoing track is retired.
    var mixEnd = if (gridBeatSeconds > 0) {
        onDownbeatBefore(analysis, arrangementEnd, 4 * gridBeatSeconds)
    } else {
        arrangementEnd
    }
    val maxBeats = if (traits != null) MAX_ADVANCED_BEATS.toDouble() else AUTO_TRANSITION_MAX_BEATS
    val maxSeconds = when {
        traits != null && energy > 1 -> CALM_MAX_SECONDS
        traits != null -> AUTO_TRANSITION_MAX_SECONDS
        else -> CLASSIC_MAX_SECONDS
    }
    // Runtime limits only decide whether the requested musical overlap fits.
    // Advanced requests are already in whole bars and never shortened below
    // four bars by this path. Classic keeps its historical proportional caps.
    val maximumOverlap = if (traits != null) {
        minOf(
            if (handoffBpm > 0) (maxBeats * 60) / handoffBpm else maxSeconds,
            maxSeconds,
            mixEnd,
            if (nextLength > 0) nextLength else maxSeconds,
        )
    } else {
        minOf(
            if (handoffBpm > 0) (maxBeats * 60) / handoffBpm else maxSeconds,
            maxSeconds,
            mixEnd * 0.4,
            if (nextLength > 0) nextLength * 0.4 else maxSeconds,
        )
    }
    val handoffBeats = if (sameBeatBlend) 8 else 4
    val beatSeconds = if (handoffBpm > 0) 60 / handoffBpm else 0.5
    val handoffSeconds = if (handoffBpm > 0) {
        clamp((handoffBeats * 60) / handoffBpm, 2.0, if (sameBeatBlend) 6.0 else 5.0)
    } else {
        4.0
    }
    val analyzedPickup = nextAnalysis.audibleStartTime ?: nextAnalysis.pickupTime
    val pickupSeconds = if (analyzedPickup != null && analyzedPickup.isFinite() && analyzedPickup >= 0) {
        analyzedPickup
    } else {
        0.0
    }
    val incomingDropTime = incomingCuePoint(nextAnalysis, latestIncomingCue(nextLength))
    val alignedIncomingBpm = alignTempoOctave(currentBpm, nextBpm)
    val requestedIncomingHandoff =
        if (sameBeatBlend && alignedIncomingBpm > 0) {
            incomingDropTime + ARRANGEMENT_OVERLAP_BEATS * 60 / alignedIncomingBpm
        } else {
            incomingDropTime
        }
    // Move the entrance onto the strongest drum/bass onset.
    //
    // The grid the onsets are read against is the *incoming* track's own beat:
    // its onsets are the ones being ranked, so its tempo is the one they are
    // measured in.
    val v2Reasons = mutableListOf<String>()
    val incomingBeatSeconds = nextAnalysis.beatInterval.takeIf { it > 0 }
        ?: nextAnalysis.bpm.takeIf { it > 0 }?.let { 60.0 / it }
        ?: 0.0
    val v2Entrance = AutomixEngineV2.rescoreEntrance(
        candidates = nextAnalysis.mixInCandidates,
        original = requestedIncomingHandoff,
        lowEnergy = nextAnalysis.lowEnergyCurve.ifEmpty { nextAnalysis.energyCurve },
        beatInterval = incomingBeatSeconds,
        firstBeat = nextAnalysis.firstBeat,
        duration = nextLength,
    )
    // A stronger onset may move the entrance later, but never earlier than the
    // analyzed handoff: moving it earlier consumes the incoming runway and can
    // make a valid four-bar overlap impossible.
    val effectiveIncomingHandoff = v2Entrance.takeIf { it.applied }?.time
        ?.let { max(it, requestedIncomingHandoff) }
        ?: requestedIncomingHandoff
    if (v2Entrance.applied) {
        v2Reasons += "v2-entrance+${tenths(v2Entrance.improvementDb)}dB"
    }
    val maxIncomingHandoff = nextLength - MIN_INCOMING_CLEARANCE_SECONDS
    var incomingHandoffTime =
        if (maxIncomingHandoff >= incomingDropTime) {
            min(effectiveIncomingHandoff, maxIncomingHandoff)
        } else {
            incomingDropTime
        }
    // The arriving track's **runway**: how much of it sits between the moment
    // it starts making sound and the handoff the blend is built around. A
    // beat-locked blend is cued so that this handoff lands at the blend's end,
    // so the runway is what decides how long the blend can be.
    //
    // A track that opens straight into its arrangement has almost no runway: a
    // few seconds, where the shortest legal beat-locked blend — four bars —
    // needs rather more. That is a reason to stop being ambitious, not a
    // reason to stop transitioning: the handoff is moved out to the first
    // place the shortest legal blend can reach, the arriving track is cued at
    // its own first downbeat, and the blend runs at the floor.
    //
    // This used to be fatal instead. The runway cap only applies to pairs
    // whose tempi are within five per cent — the pairs a shared grid was going
    // to make work beautifully — so the better the tempo match, the more
    // certainly the transition was refused: no window in the seek bar, no
    // blend, and an analysis that was perfect. It fired for every pair whose
    // arriving track had no arrangement to wait for, which is most of them,
    // and never for the pairs more than five per cent apart that did not need
    // the cap at all.
    val incomingRate = incomingRateFor(incomingPlaybackRate, true)
    val incomingAudibleStart = incomingStartPoint(nextAnalysis)
    val outgoingBarSeconds = BEATS_PER_BAR * 60.0 / currentBpm
    val minimumHandoff = incomingAudibleStart + MIN_TRANSITION_BARS * incomingRate * outgoingBarSeconds
    if (incomingHandoffTime < minimumHandoff && minimumHandoff <= maxIncomingHandoff) {
        incomingHandoffTime = minimumHandoff
    }
    val rawIncomingCueTime = incomingStartPoint(nextAnalysis)
    val analyzedIncomingHandoff = nextAnalysis.mixInTime
    val hasIncomingPreroll = analyzedIncomingHandoff.isFinite() &&
        analyzedIncomingHandoff > rawIncomingCueTime + 0.5
    val incomingCueTime = if (hasIncomingPreroll) rawIncomingCueTime else incomingHandoffTime
    val introPreroll = max(
        0.0,
        (if (hasIncomingPreroll) incomingHandoffTime - incomingCueTime else 0.0) /
            max(0.8, incomingPlaybackRate),
    )

    val finalIncomingCueTime: Double
    val transitionStart: Double
    var renderedBars = transitionBars
    var renderedBeats = transitionBeats
    var renderedMaxBars = 0

    if (traits != null) {
        // Advanced Automix publishes one musical size: whole bars. Requested
        // bars are reduced by content and runway limits, then the placement and
        // the rendered duration are derived from the same count. A vocal gate
        // also spends whole bars, so it can never leave a half-bar overlap
        // behind while the UI still advertises the requested size.
        val placement = planAdvancedBars(
            analysis = analysis,
            nextAnalysis = nextAnalysis,
            mixEnd = mixEnd,
            incomingHandoffTime = incomingHandoffTime,
            incomingPlaybackRate = incomingRateFor(incomingPlaybackRate, true),
            // The listener's size, when they have asked for one: whole bars,
            // and the same range the planner works in. Content and runway
            // limits still apply, so a request that does not fit comes back
            // shorter rather than not at all.
            requestedBars = override?.bars?.takeIf { it > 0 } ?: transitionBars,
            // The listener's own starting point for the overlap, when they
            // have dragged the panel's line onto one. Honoured even when they
            // have also chosen a size: the two are two ways of saying the
            // same thing, and the line is the plainer of them — the panel
            // keeps the two in step, so a dragged line and a picked size
            // never disagree about where the overlap begins.
            requestedStart = override?.transitionStart?.takeIf { it > 0.0 } ?: 0.0,
            // The listener's own end of the overlap, when they have dragged the
            // other edge of the panel's box onto one. Only read together with
            // a start: an end on its own says nothing about where the handoff
            // goes, and the planner's own exit stands.
            requestedEnd = override?.transitionEnd?.takeIf { it > 0.0 } ?: 0.0,
            sameBeatBlend = sameBeatBlend,
        )
        if (placement == null) {
            // The whole-bar sizing could not be placed.
            //
            // Every other refusal in this file degrades — to a plain crossfade,
            // to a shorter overlap, to a filter ride — and this one used to end
            // the feature instead. A blocked plan carries no window, so the seek
            // bar showed nothing, and the controller arms nothing for a blocked
            // plan, so the transition never happened at all. For a pair whose
            // analysis was perfect that read as Automix being broken, which it
            // was, and it read as broken *only* for the pairs whose analysis
            // was perfect.
            //
            // So the pair falls back to the plain crossfade the policy ladder
            // promises for weak evidence: an equal-power fade at the analysed
            // mix-out anchor, with the arriving track cued at its own start.
            val plainEnd = if (mixEnd > 0.0) mixEnd else length
            val plainFade = clamp(plainFadeSeconds, MIN_PLAIN_FADE_SECONDS, MAX_PLAIN_FADE_SECONDS)
            val plainStart = max(0.0, plainEnd - plainFade)
            val plainSeconds = plainEnd - plainStart
            if (plainSeconds < MIN_PLAIN_FADE_SECONDS) {
                // Not even a fade fits: there is genuinely nothing to transition
                // into, and saying so is honest.
                return blocked("no-room-for-a-fade", transitionStart = plainEnd, transitionEnd = plainEnd)
            }
            val plainBeat = if (currentBpm > 0) 60.0 / currentBpm else 0.0
            val plainBars = if (plainBeat > 0) {
                round(plainSeconds / (BEATS_PER_BAR * plainBeat)).toInt()
            } else {
                0
            }
            val plainCue = incomingStartPoint(nextAnalysis)
            return TransitionPlan(
                markerVisible = true,
                transitionStart = plainStart,
                transitionEnd = plainEnd,
                fadeSeconds = plainSeconds,
                transitionStyle = TransitionStyle.EQUAL_POWER,
                incomingCueTime = plainCue,
                incomingHandoffTime = plainCue + plainSeconds * incomingRate,
                transitionBeats = plainBars * BEATS_PER_BAR,
                transitionBars = plainBars,
                maxTransitionBars = plainBars,
                volumeShape = override?.volume ?: TransitionVolumeShape.AUTO,
                policyReasons = listOf("advanced-placement-refused"),
                reason = "smart-plain-crossfade",
            )
        }
        if (placement.gateSeconds > 0.05) {
            v2Reasons += "v2-vocal-gate+${tenths(placement.gateSeconds)}s"
        }
        transitionStart = placement.start
        // The exit the plan will actually use: the listener's own when they
        // have drawn one, and the analysis's otherwise.
        mixEnd = placement.end
        finalIncomingCueTime = placement.incomingCueTime
        renderedBars = placement.bars
        renderedBeats = placement.bars * BEATS_PER_BAR
        renderedMaxBars = placement.maxBars
    } else if (sameBeatBlend && beatSeconds > 0) {
        // Classic mode keeps its historical timing rule unchanged.
        val introDropTime = incomingHandoffTime / max(0.8, incomingPlaybackRate)
        val clamped = clamp(introDropTime, min(12.0, maximumOverlap), maximumOverlap)
        val targetStart = max(0.0, mixEnd - clamped)
        val earliestTransitionStart = max(0.0, mixEnd - maximumOverlap)
        val v2Gate1 = v2VocalGate(analysis, targetStart, mixEnd)
        if (v2Gate1 > 0.05) v2Reasons += "v2-vocal-gate+${tenths(v2Gate1)}s"
        transitionStart = alignedTransitionStart(
            analysis,
            targetStart + v2Gate1,
            mixEnd - 0.05,
            preferEarlier = true,
            minimum = earliestTransitionStart,
        )
        finalIncomingCueTime =
            max(0.0, incomingHandoffTime - (mixEnd - transitionStart) * incomingPlaybackRate)
    } else {
        val desiredOverlap = max(overlap, introPreroll + handoffSeconds * 0.42)
        val clamped = clamp(desiredOverlap, min(handoffSeconds, maximumOverlap), maximumOverlap)
        val targetStart = max(0.0, mixEnd - clamped)
        val earliestTransitionStart = max(0.0, mixEnd - maximumOverlap)
        val v2Gate2 = v2VocalGate(analysis, targetStart, mixEnd)
        if (v2Gate2 > 0.05) v2Reasons += "v2-vocal-gate+${tenths(v2Gate2)}s"
        transitionStart = alignedTransitionStart(
            analysis,
            targetStart + v2Gate2,
            mixEnd - 0.05,
            preferEarlier = desiredOverlap > overlap + 0.5,
            minimum = earliestTransitionStart,
        )
        finalIncomingCueTime = if (hasIncomingPreroll) {
            max(0.0, incomingHandoffTime - (mixEnd - transitionStart) * incomingPlaybackRate)
        } else {
            incomingCueTime
        }
    }

    val alignedOverlap = mixEnd - transitionStart
    val hasBassContent = analysis.lowEnergyCurve.isNotEmpty() || nextAnalysis.lowEnergyCurve.isNotEmpty()
    val measuredVocalOverlap = plannedVocalOverlap(
        analysis = analysis,
        nextAnalysis = nextAnalysis,
        transitionStart = transitionStart,
        transitionEnd = mixEnd,
        incomingCueTime = finalIncomingCueTime,
        incomingPlaybackRate = incomingPlaybackRate,
    )
    // A missing time mask must not mean "instrumental". Whole-track vocal
    // likelihood is less precise, but it is a safe fallback when either side
    // has not produced its mask yet.
    val vocalOverlap = max(
        measuredVocalOverlap,
        if (
            traits?.vocalConflict == true &&
            (analysis.vocalActivityMask.isEmpty() || nextAnalysis.vocalActivityMask.isEmpty())
        ) VOCAL_MASK_MISSING_PROTECTION else 0.0,
    )
    val vocalSafeFallback = !sameBeatBlend && vocalOverlap >= VOCAL_SAFE_FALLBACK_THRESHOLD
    // One stable fallback personality trails the outgoing track on a beat.
    // It is selected per track pair, not per playback attempt, so retrying a
    // transition never changes the plan underneath the renderer.
    val echoSeconds = if (
        gridBeatSeconds > 0 &&
        !sameBeatBlend &&
        !vocalSafeFallback &&
        filterVariant == FilterTransitionVariant.ECHO_RIDE
    ) {
        val echo = echoSecondsFor(gridBeatSeconds)
        val echoPoint = transitionStart + FILTER_ECHO_AT * alignedOverlap
        val room = echoPoint + 2 * gridBeatSeconds + echoTailSeconds(echo) + ECHO_ROOM_MARGIN_SECONDS <= length
        if (room) echo else 0.0
    } else {
        0.0
    }
    val resolvedFilterVariant = when {
        vocalSafeFallback -> FilterTransitionVariant.SWEEP
        filterVariant == FilterTransitionVariant.ECHO_RIDE && echoSeconds <= 0.0 ->
            FilterTransitionVariant.BASS_HANDOFF
        else -> filterVariant
    }
    // The style the pair would get on its own: a beat-matched blend when the
    // grids agree, a filtered handoff when they do not.
    val plannedStyle = if (sameBeatBlend) TransitionStyle.DJ_BLEND else TransitionStyle.DJ_FILTER
    // The listener's style, honoured where it can be executed. A beat-matched
    // blend needs two grids that can be matched, so asking for one on a pair
    // that cannot be matched gets the filtered handoff instead — the plan says
    // which, and the panel shows the plan rather than the request.
    val style = when (override?.style) {
        TransitionStyle.EQUAL_POWER -> TransitionStyle.EQUAL_POWER
        TransitionStyle.DJ_BLEND -> if (sameBeatBlend) TransitionStyle.DJ_BLEND else TransitionStyle.DJ_FILTER
        TransitionStyle.DJ_FILTER -> TransitionStyle.DJ_FILTER
        // Gapless is its own path, decided before this one; a request for it
        // on a pair that is not album-sequential cannot be honoured here.
        TransitionStyle.GAPLESS -> plannedStyle
        // An explicit filter is a statement about how the handoff is
        // filtered, and the filtered handoff is where a filter shape is
        // rendered. Without this the choice was silently dropped on any pair
        // that happened to be beat-matchable, which is exactly the pair a
        // listener is most likely to open the panel on.
        null -> if (override?.filter != null) TransitionStyle.DJ_FILTER else plannedStyle
    }
    // The low end changes hands only on a blend; a filtered handoff keeps its
    // own bass handover, and a plain fade hands nothing over at all.
    val bassSwap = when (style) {
        TransitionStyle.DJ_BLEND -> sameBeatBlend || hasBassContent
        TransitionStyle.DJ_FILTER -> hasBassContent
        else -> false
    }
    // The two listener-chosen bass modes are not broadband sweeps: [FULL_RANGE]
    // leaves the spectrum alone and [HARD_BASS_SWAP] moves only the low end.
    val filterSweep = if (
        style == TransitionStyle.DJ_FILTER &&
        resolvedFilterVariant != FilterTransitionVariant.FULL_RANGE &&
        resolvedFilterVariant != FilterTransitionVariant.HARD_BASS_SWAP
    ) {
        FILTER_SWEEP
    } else {
        0.0
    }
    val effectiveFilterVariant = if (style == TransitionStyle.DJ_FILTER) resolvedFilterVariant else FilterTransitionVariant.SWEEP
    return TransitionPlan(
        markerVisible = true,
        transitionStart = transitionStart,
        transitionEnd = mixEnd,
        fadeSeconds = alignedOverlap,
        handoffStartSeconds = 0.0,
        handoffDuration = alignedOverlap,
        incomingCueTime = finalIncomingCueTime,
        incomingHandoffTime = incomingHandoffTime,
        incomingPlaybackRate = incomingRateFor(incomingPlaybackRate, traits != null),
        outgoingPlaybackRate = outgoingRateFor(incomingPlaybackRate, traits != null),
        pickupSeconds = pickupSeconds,
        // The renderer and the UI describe the overlap that was actually
        // planned. Classic keeps its historical beat estimate; advanced uses
        // the exact whole-bar count produced by its placement.
        transitionBeats = renderedBeats,
        transitionBars = renderedBars,
        maxTransitionBars = if (traits != null) renderedMaxBars else 0,
        bassSwap = bassSwap,
        transitionStyle = style,
        // The two styles are alternatives, not a scale: a matched pair hands the
        // low end over on a beat and otherwise stays open, while an unmatched
        // pair has no shared grid to hand anything over on and instead pulls the
        // outgoing track behind a closing low-pass. Left at zero on the blend
        // branch so the renderer doesn't do both at once.
        filterSweep = filterSweep,
        filterVariant = effectiveFilterVariant,
        // The listener's tone shape for the arriving track. A flat shape is
        // the same as no shape, so it is carried as none.
        eqShape = override?.eq?.takeIf { !it.isFlat },
        // The listener's shape for the two faders. It is a statement about the
        // blend's volume and has nothing to be compatible with, so it is
        // carried as asked.
        volumeShape = override?.volume ?: TransitionVolumeShape.AUTO,
        vocalOverlap = vocalOverlap,
        beatSeconds = gridBeatSeconds,
        // Tempo is fixed while audible. Live phase-lock pulses changed
        // AudioTrack playback parameters mid-buffer and cracked on some phones.
        phaseLock = false,
        echoSeconds = echoSeconds,
        policyReasons = v2Reasons,
        reason = "smart-duration",
    )
}

/**
 * Engine V2 vocal gate for one branch: how long past [targetStart] to wait
 * for a sustained vocal gap, capped so at least
 * [AutomixEngineV2.MIN_GATED_OVERLAP_SECONDS] of blend remains. Zero when
 * V2 is off, when there is no mask evidence, or when no gap fits.
 */
private fun v2VocalGate(analysis: TrackAnalysis, targetStart: Double, mixEnd: Double): Double {
    // Set by the caller; this helper only shapes the cap.
    return AutomixEngineV2.vocalGateDelay(
        analysis,
        targetStart,
        maxDelay = max(0.0, mixEnd - targetStart - AutomixEngineV2.MIN_GATED_OVERLAP_SECONDS),
    )
}
