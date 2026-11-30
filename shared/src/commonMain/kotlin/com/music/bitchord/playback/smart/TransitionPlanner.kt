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

/**
 * Four bars. Overlaps are counted in beats because that is what the ear
 * hears; the seconds values are rails for tempi where four bars would be
 * absurd, not the primary control. Eight to sixteen beats is the range the
 * automatic-DJ literature reports for stable dance material, and less for
 * dense pop.
 */
private const val AUTO_TRANSITION_MAX_BEATS = 16.0
private const val AUTO_MIN_SECONDS = 4.0
private const val AUTO_FAST_TRACK_MIN_SECONDS = 6.0
private const val AUTO_TRANSITION_MAX_SECONDS = 12.0
private const val AUTO_FALLBACK_SECONDS = 8.0

/** Below this a track would spend too much of itself transitioning to be worth planning. */
private const val MIN_SMART_DURATION_SECONDS = 45.0

/** Leave enough incoming material after a calibrated handoff to avoid landing in its outro. */
private const val MIN_INCOMING_CLEARANCE_SECONDS = 5.0

private val KEY_INDEX = mapOf(
    "C" to 0, "C♯" to 1, "D♭" to 1, "D" to 2, "D♯" to 3, "E♭" to 3,
    "E" to 4, "F" to 5, "F♯" to 6, "G♭" to 6, "G" to 7, "G♯" to 8,
    "A♭" to 8, "A" to 9, "A♯" to 10, "B♭" to 10, "B" to 11,
)

/** Spoken word, in any of a track's title, artist or album: mixing it is never wanted. */
private val SPOKEN_TEXT = Regex(
    """\b(podcast|episode|audiobook|concert)\b""",
    RegexOption.IGNORE_CASE,
)

/**
 * A live recording, read off a title or album. Only the way a release *labels*
 * one counts — "(Live)", "[Live at Wembley]", "Song - Live", an album called
 * "Live at …" or "Live: …" — because the bare word was matching ordinary song
 * titles: "Live It Up", "Live Your Life", "Live While We're Young" were all
 * refused a mix, and a refused pair gets no seek-bar marker either.
 */
private val LIVE_TEXT = Regex(
    // A bracketed tag: "(Live)", "(Acoustic Live)", "(Live Acoustic)", "[Live at Wembley]", "(Live Version)",
    // "(Live 2016)", "(Live, 2016)", "(Live and Acoustic)", "(Live & Acoustic)", "(Live Remaster)". "And" or "&" only before a
    // recognised modifier: "Live and Let Die" is a song title, not a label.
    // "(Live: Wembley)" too: a colon after the word is a label, never a title.
    """[(\[]\s*(?:(?:acoustic|unplugged|stripped|solo|piano|radio|remastered|remaster|full\s+band)\s+)?live(?:\s*,?\s+(?:(?:at|from|in|on|version|session|recording|performance|edit|acoustic|remaster|remastered|(?:and|&)\s+(?:acoustic|unplugged|stripped|remaster|remastered|orchestral))|\d{4})\b[^)\]]*|\s*:[^)\]]*)?\s*[)\]]""" +
        // A dash suffix: "Song - Live", "Song – Live from the Garden", "Song - Live 2016", "Song - Live Remaster",
        // "Song - Live: Wembley".
        """|[-–—]\s*live(?:\s*,?\s+(?:(?:at|from|in|on|version|session|recording|performance|edit|acoustic|remaster|remastered|(?:and|&)\s+(?:acoustic|unplugged|stripped|remaster|remastered|orchestral))|\d{4})\b.*|\s*:.*)?\s*$""",
    RegexOption.IGNORE_CASE,
)

/**
 * A live album: "Live at Wembley", "Live: At The Hall". Read off the album
 * only, since a song can be called "Live in Love" or "Live on the Edge".
 */
private val LIVE_ALBUM_TEXT = Regex(
    """^\s*live\s*(?::|\s(?:at|from|in|on)\b)""",
    RegexOption.IGNORE_CASE,
)

/** Whether [track] is spoken word or a live recording, which a transition leaves alone. */
private fun isSpokenOrLive(track: TransitionTrackInfo?): Boolean {
    if (track == null) return false
    if (SPOKEN_TEXT.containsMatchIn(itemText(track))) return true
    // Not the artist: there is a band called Live.
    return LIVE_TEXT.containsMatchIn(track.title) || LIVE_TEXT.containsMatchIn(track.album) ||
        LIVE_ALBUM_TEXT.containsMatchIn(track.album)
}

/** For tests: whether a pair would be refused as spoken word or live. */
internal fun isSpokenOrLiveForTest(title: String, artist: String = "", album: String = ""): Boolean =
    isSpokenOrLive(TransitionTrackInfo(id = "t", durationMs = 0L, title = title, artist = artist, album = album))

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
    /** Strong complementary high/low-pass sweep. */
    SWEEP,

    /** Lighter colour change with a conspicuous low-end and fader handoff. */
    BASS_HANDOFF,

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
    /**
     * How much of the fade, at its start, plays over the incoming track's
     * lead-in silence: a cue the skip cap moved before the audible start opens
     * the fade that much earlier, so the incoming track is sounding when the
     * fade proper begins. Nothing fades over this part: the renderer holds
     * the outgoing track at full level through it and runs the faders, the
     * handoff and a short track's cap over the rest, the audible fade.
     */
    val coveredLeadInSeconds: Double = 0.0,
    /**
     * The speed the incoming track plays at through the blend, to meet the
     * outgoing tempo: above 1 for a slower incoming song, below 1 for a faster
     * one (a trusted 120 to 130 BPM pair plays the incoming song at about
     * 0.923). The only deck that changes speed.
     */
    val incomingPlaybackRate: Double = 1.0,
    /**
     * The outgoing track's speed through the blend. Kept at 1: an audible
     * deck never changes speed, so the incoming one does all the matching.
     */
    val outgoingPlaybackRate: Double = 1.0,
    val handoffStartSeconds: Double = 0.0,
    val handoffDuration: Double = 0.0,
    val pickupSeconds: Double = 0.0,
    val transitionBeats: Int = 0,
    val bassSwap: Boolean = false,
    val handoffFraction: Double = HANDOFF_FRACTION,
    val bedPosition: Double = BED_POSITION,
    val bassSwapFraction: Double = 0.7,
    val filterSweep: Double = 0.0,
    /** The stable per-pair gesture for [TransitionStyle.DJ_FILTER]. */
    val filterVariant: FilterTransitionVariant = FilterTransitionVariant.SWEEP,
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

/**
 * Tempi no speed-up can meet, plus a key clash or a vocal on both sides. Any
 * overlap of such a pair is two unsynced kicks under two clashing songs, so it
 * gets a plain crossfade at the content end rather than a mix.
 */
private fun isUnmixablePair(analysis: TrackAnalysis, nextAnalysis: TrackAnalysis): Boolean {
    val currentBpm = analysis.bpm.orZero()
    val nextBpm = nextAnalysis.bpm.orZero()
    if (currentBpm <= 0 || nextBpm <= 0) return false
    if (stretchReachable(currentBpm, nextBpm)) return false
    val left = trustedKey(analysis)
    val right = trustedKey(nextAnalysis)
    val keyClash = left.isNotEmpty() && right.isNotEmpty() && !harmonicallyCompatible(left, right)
    val vocalConflict = analysis.vocalProbability >= VOCAL_CONFLICT_PROBABILITY &&
        nextAnalysis.vocalProbability >= VOCAL_CONFLICT_PROBABILITY
    return keyClash || vocalConflict
}

/** Low-band level, against the track's own loud end, at which a passage counts as carrying a kick. */
private const val KICK_PRESENT = 0.5

/**
 * The gesture for an unmatched-tempo filter ride, chosen from the material
 * either side of the join. Two kicks at the join want the one-kick bass
 * handoff; anything else gets the sweep. Deterministic, because the analysis is.
 * [FilterTransitionVariant.ECHO_RIDE] is never chosen: a beat echo at the
 * outgoing tempo flams over an incoming track at another one.
 */
private fun fallbackVariantFor(
    analysis: TrackAnalysis,
    nextAnalysis: TrackAnalysis,
    exitAt: Double,
    beatSeconds: Double,
    nextLength: Double,
): FilterTransitionVariant {
    val window = ENERGY_WINDOW_BEATS * (beatSeconds.takeIf { it > 0 } ?: 0.5)
    // Where the incoming song will actually be cued: its audible start, held
    // within the skip limit as the plan's cue will be.
    val entry = cappedIncomingCue(incomingStartPoint(nextAnalysis), nextAnalysis, nextLength)
    val outReference = lowEnergyReference(analysis.lowEnergyCurve) ?: return FilterTransitionVariant.SWEEP
    val inReference = lowEnergyReference(nextAnalysis.lowEnergyCurve) ?: return FilterTransitionVariant.SWEEP
    val out = averageEnergy(analysis.lowEnergyCurve, exitAt - window, exitAt) ?: return FilterTransitionVariant.SWEEP
    val into = averageEnergy(nextAnalysis.lowEnergyCurve, entry, entry + window)
        ?: return FilterTransitionVariant.SWEEP
    return if (out / outReference >= KICK_PRESENT && into / inReference >= KICK_PRESENT) {
        FilterTransitionVariant.BASS_HANDOFF
    } else {
        FilterTransitionVariant.SWEEP
    }
}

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
    // A tempo from a corrupt cache entry (infinite, or so small the ratio
    // underflows to 0) would halve or double to itself forever. Such a pair
    // has no tempo relation at all: as far apart as tempi get.
    if (!ratio.isFinite() || ratio <= 0) return 0.0
    while (ratio > 1.5) ratio /= 2
    while (ratio < 0.67) ratio *= 2
    return ratio
}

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
    rankMixInCandidates(analysis).firstOrNull { it.time <= latest }?.let { return it.time }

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
private fun capIncomingSkip(plan: TransitionPlan, nextAnalysis: TrackAnalysis, nextLength: Double): TransitionPlan {
    val cue = cappedIncomingCue(plan.incomingCueTime, nextAnalysis, nextLength)
    if (cue == plan.incomingCueTime) return plan
    val moved = plan.incomingCueTime - cue
    return plan.copy(
        incomingCueTime = cue,
        incomingHandoffTime = max(cue, plan.incomingHandoffTime - moved),
    )
}

/** [cue] pulled back by whole incoming bars to within [latestIncomingCue]; unchanged when it already is. */
/**
 * Whether [cue] is inside the incoming song's skip cap: the one test both the
 * cap ([cappedIncomingCue]) and the blend's phase search apply, so a cue the
 * search accepts is never one the cap then moves.
 */
internal fun withinSkipCap(cue: Double, nextLength: Double): Boolean = cue <= latestIncomingCue(nextLength)

private fun cappedIncomingCue(cue: Double, nextAnalysis: TrackAnalysis, nextLength: Double): Double {
    val latest = latestIncomingCue(nextLength)
    if (withinSkipCap(cue, nextLength)) return cue
    val beat = nextAnalysis.beatInterval.orZero().takeIf { it > 0 }
        ?: if (nextAnalysis.bpm.orZero() > 0) 60 / nextAnalysis.bpm else 0.0
    val over = cue - latest
    val shift = if (beat > 0) ceil(over / (4 * beat)) * 4 * beat else over
    return max(0.0, cue - shift)
}

/**
 * The most incoming lead-in silence a crossfade opens earlier to cover when the
 * skip cap cues the song before it makes sound.
 */
private const val MAX_COVERED_LEAD_IN_SECONDS = 12.0

/**
 * The incoming lead-in silence a crossfade cued at [cappedCue] must open
 * earlier by, so the incoming song is sounding from [audibleStart] for the
 * whole fade asked for: what the skip cap left between the two, bounded by
 * [MAX_COVERED_LEAD_IN_SECONDS] so a pathological lead-in never turns it into
 * a minutes-long fade. Zero when the cue is already where the song sounds.
 */
private fun coveredLeadIn(audibleStart: Double, cappedCue: Double): Double =
    clamp(audibleStart - cappedCue, 0.0, MAX_COVERED_LEAD_IN_SECONDS)

/** Where the incoming track first makes sound, so the fade is not cued into its lead-in silence. */
private fun incomingStartPoint(analysis: TrackAnalysis): Double =
    listOfNotNull(analysis.audibleStartTime, analysis.pickupTime, analysis.firstBeat)
        .firstOrNull { it.isFinite() && it >= 0 } ?: 0.0

// ---------------------------------------------------------------------------
// Apple-style Automix: fixed-length phrase mixes (8 or 16 bars)
// ---------------------------------------------------------------------------

/**
 * The two phrase lengths [planTransition]'s `phraseBars` accepts. A planner
 * option only: no playback caller passes it (both pass the default 0, the
 * adaptive plan), so these run from tests until a setting is wired to it.
 */
const val PHRASE_BARS_SHORT = 8
const val PHRASE_BARS_LONG = 16

/** Beats per bar in the 4/4 grid every phrase length is counted on. */
private const val BEATS_PER_BAR = 4

/**
 * A ceiling on the whole phrase overlap in seconds, well above the adaptive
 * planner's [MAX_OVERLAP_SECONDS]: sixteen bars of a slow 70 BPM track run
 * past 50s, and the point of this mode is that the length is musical, not
 * bounded by wall-clock. It still has to fit inside both tracks, which the
 * caller checks.
 */
private const val MAX_PHRASE_OVERLAP_SECONDS = 64.0

/**
 * Plans one fixed-length phrase mix: an overlap of exactly [phraseBars] bars of
 * the outgoing track's own 4/4 grid, both edges snapped onto its beat grid.
 *
 * Deliberately separate from [mixPlan] rather than a flag on it. That planner
 * sizes the overlap from how well the pair agrees and clamps it to
 * [MAX_OVERLAP_SECONDS]; this one takes the length as given and lets it run as
 * long as the bars need, which is the whole reason a listener picks it.
 *
 * Returns null whenever the evidence cannot carry a bar-aligned mix of that
 * length — no trusted tempo, or a track too short to fit it — so [planTransition]
 * falls through to the adaptive plan instead of forcing a ragged one.
 */
private fun phraseBarPlan(
    analysis: TrackAnalysis,
    nextAnalysis: TrackAnalysis,
    length: Double,
    nextLength: Double,
    phraseBars: Int,
    mixAnchor: Double,
    advanced: Boolean,
    modelsReady: Boolean = true,
): TransitionPlan? {
    val outgoingBpm = analysis.bpm.orZero()
    if (outgoingBpm < MIN_BPM || outgoingBpm > MAX_BPM) return null
    val beatSeconds = analysis.beatInterval.orZero().takeIf { it > 0 } ?: (60.0 / outgoingBpm)
    if (beatSeconds <= 0) return null

    val overlapBeats = phraseBars * BEATS_PER_BAR
    val requestedOverlap = overlapBeats * beatSeconds
    if (requestedOverlap <= 0 || requestedOverlap > MAX_PHRASE_OVERLAP_SECONDS) return null

    // End the mix on the outgoing grid near the analyzed exit, so the incoming
    // track's first bar lands on a downbeat rather than mid-phrase.
    val contentEnd = analysis.contentEndTime.orZero().takeIf { it != 0.0 } ?: length
    val anchor = min(mixAnchor, contentEnd).coerceAtMost(length)
    // Both edges go on the outgoing grid; one too uncertain to place them gets
    // the adaptive plan rather than a phrase of arithmetic bars.
    if (analysis.beatConfidence.orZero() < MIN_DJ_CONFIDENCE) return null
    val mixEnd = onDownbeatBefore(analysis, anchor, BEATS_PER_BAR * beatSeconds)
    if (mixEnd <= 0) return null

    // Both edges on the grid: snap the start to a phrase boundary or downbeat at
    // or before the target, then run [requestedOverlap] from it, and end on the
    // measured downbeat there, so the overlap is the bars that were asked for.
    val latestStart = mixEnd - requestedOverlap
    if (latestStart < MIN_CLEARANCE_SECONDS) return null
    val alignedStart = alignedTransitionStart(
        analysis,
        latestStart,
        mixEnd - 0.05,
        preferEarlier = true,
        minimum = MIN_CLEARANCE_SECONDS,
    )
    val nominalEnd = alignedStart + requestedOverlap
    // Where the grid is measured there, the end is its downbeat: a tempo that
    // drifts even slightly puts start-plus-nominal off the bar line. From a
    // start on a measured downbeat the end is counted [phraseBars] measured
    // bar lines on, so a near miss can't pass for the asked-for bar count.
    // Half a beat out is a different bar count, not drift, and the adaptive
    // plan takes the pair instead.
    // Both edges end up on measured bar lines, [phraseBars] apart: a start
    // that isn't on one is snapped to the bar line that many back from the
    // measured end. No measured bar line near either edge: arithmetic bars,
    // which the adaptive plan handles better.
    val downbeats = analysis.downbeats
    val startIndex = downbeats.indexOfFirst { abs(it - alignedStart) <= beatSeconds / 8 }
    val transitionStart: Double
    val measuredEnd: Double
    if (startIndex >= 0) {
        transitionStart = downbeats[startIndex]
        measuredEnd = downbeats.getOrNull(startIndex + phraseBars) ?: return null
    } else {
        val endIndex = downbeats.indices.minByOrNull { abs(downbeats[it] - nominalEnd) } ?: return null
        if (abs(downbeats[endIndex] - nominalEnd) > BEATS_PER_BAR * beatSeconds) return null
        val snapped = downbeats.getOrNull(endIndex - phraseBars) ?: return null
        if (snapped < MIN_CLEARANCE_SECONDS || abs(snapped - alignedStart) > BEATS_PER_BAR * beatSeconds) return null
        transitionStart = snapped
        measuredEnd = downbeats[endIndex]
    }
    if (abs(measuredEnd - transitionStart - requestedOverlap) > beatSeconds / 2) return null
    val transitionEnd = measuredEnd
    // The snap can land the end on the bar line past the anchor (the content
    // end or the mix-out), exactly the asked-for bars on: a phrase that runs
    // past it plays into the outro it was meant to leave before.
    if (transitionEnd > anchor + 0.05 || transitionEnd > length + 0.05) return null
    val overlapSeconds = transitionEnd - transitionStart
    if (overlapSeconds <= 0) return null

    // Tempo handling mirrors the adaptive blend: fold the incoming tempo into
    // the outgoing octave and stretch only what the stretch window can meet.
    val policy = assessTransitionTier(analysis, nextAnalysis, advanced, modelsReady)
    val beatmatched = policy.tier == TransitionTier.BEATMATCHED
    val nextBpm = nextAnalysis.bpm.orZero()
    val alignedIncomingBpm = alignTempoOctave(outgoingBpm, nextBpm)
    val tempoFar = nextBpm > 0 && !stretchReachable(outgoingBpm, nextBpm)
    val mediaRatio =
        if (nextBpm > 0 && !tempoFar) roundRate(1.0 / normalizedTempoRatio(outgoingBpm, nextBpm)) else 1.0
    val incomingPlaybackRate = incomingRateFor(mediaRatio, advanced)
    val outgoingPlaybackRate = outgoingRateFor(mediaRatio, advanced)
    val incomingBeatSeconds = if (alignedIncomingBpm > 0) 60.0 / alignedIncomingBpm else beatSeconds

    val audibleStart = incomingStartPoint(nextAnalysis)
    val incomingDropTime = incomingCuePoint(nextAnalysis, latestIncomingCue(nextLength))
    // A fixed-length phrase mix runs the incoming track from its first audible beat under the
    // outgoing one for the whole overlap, so the incoming downbeat lines up with the transition
    // start. The drop point is carried for the renderer's handoff marker but does not gate the cue:
    // a 16-bar mix must not require an intro as long as itself, which backing the cue off from the
    // drop would. A beat-matched pair cues on the incoming song's first measured
    // downbeat from there, so its bar one meets the outgoing one; the filter mix
    // has no shared grid and keeps the audible start.
    // On the grid the policy trusted: the opening's own, where the model
    // measured one, else the whole track's.
    val cueGrid = nextAnalysis.headBeats?.downbeats ?: nextAnalysis.downbeats
    val finalIncomingCueTime = if (beatmatched) {
        // A beat-matched phrase needs its incoming bar one measured: with no
        // bar line on the trusted grid to cue on, the adaptive plan takes it.
        cueGrid.firstOrNull { it.isFinite() && it >= audibleStart - 0.05 } ?: return null
    } else {
        audibleStart
    }
    val incomingHandoffTime =
        if (nextLength > 0) {
            min(incomingDropTime, nextLength - MIN_INCOMING_CLEARANCE_SECONDS).coerceAtLeast(finalIncomingCueTime)
        } else {
            incomingDropTime
        }
    val incomingResume = finalIncomingCueTime + overlapSeconds * incomingPlaybackRate
    if (nextLength > 0 && incomingResume + MIN_INCOMING_CLEARANCE_SECONDS > nextLength) return null

    val vocalOverlap = plannedVocalOverlap(
        analysis = analysis,
        nextAnalysis = nextAnalysis,
        transitionStart = transitionStart,
        transitionEnd = transitionEnd,
        incomingCueTime = finalIncomingCueTime,
        incomingPlaybackRate = incomingPlaybackRate,
    )
    val bassSwapFraction = bassSwapFractionFor(
        analysis = analysis,
        nextAnalysis = nextAnalysis,
        transitionStart = transitionStart,
        incomingCueTime = finalIncomingCueTime,
        outgoingBeatSeconds = beatSeconds,
        incomingBeatSeconds = incomingBeatSeconds,
        overlapSeconds = overlapSeconds,
        overlapBeats = overlapBeats,
    )
    val hasBassContent = analysis.lowEnergyCurve.isNotEmpty() || nextAnalysis.lowEnergyCurve.isNotEmpty()

    return TransitionPlan(
        markerVisible = true,
        transitionStart = transitionStart,
        transitionEnd = transitionEnd,
        fadeSeconds = overlapSeconds,
        handoffStartSeconds = 0.0,
        handoffDuration = overlapSeconds,
        incomingCueTime = finalIncomingCueTime,
        incomingHandoffTime = incomingHandoffTime,
        incomingPlaybackRate = incomingPlaybackRate,
        outgoingPlaybackRate = outgoingPlaybackRate,
        pickupSeconds = audibleStart,
        transitionBeats = overlapBeats,
        bassSwap = beatmatched || hasBassContent,
        handoffFraction = HANDOFF_FRACTION,
        bedPosition = BED_POSITION,
        bassSwapFraction = bassSwapFraction,
        // A matched pair hands the low end over on a beat and stays open; an
        // unmatched pair has no shared grid, so it rides the closing low-pass —
        // the same split [mixPlan] makes.
        filterSweep = if (beatmatched) 0.0 else FILTER_SWEEP,
        filterVariant = FilterTransitionVariant.SWEEP,
        vocalOverlap = vocalOverlap,
        outgoingBpm = outgoingBpm,
        incomingBpm = alignedIncomingBpm,
        beatSeconds = beatSeconds,
        // Tempo is fixed once either deck is audible; see [mixPlan].
        phaseLock = false,
        echoSeconds = 0.0,
        transitionStyle = if (beatmatched) TransitionStyle.DJ_BLEND else TransitionStyle.DJ_FILTER,
        reason = "smart-phrase-bars",
    )
}

// ---------------------------------------------------------------------------
// WSOLA-style beat-matched phrase-switch plan (ported from WsolaPlanner.kt)
// ---------------------------------------------------------------------------

// The fade is bounded in beats because overlap length is musical: bounding it
// in seconds makes a faster track get a longer mix, which is backwards. Four
// bars is the ceiling and one bar the floor, the latter for tracks whose
// intro cannot cover more.
private const val MIN_FADE_BEATS = 4
private const val MAX_FADE_BEATS = 16

// A ceiling on the whole overlap regardless of how long the incoming intro is.
private const val MAX_OVERLAP_SECONDS = 16.0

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
/**
 * Where the incoming track's arrangement arrives, snapped to a bar line of
 * [grid] (the whole track's by default). With [strict], a drop that has no bar
 * line of [grid] near it is no answer, rather than kept at its own time.
 */
fun incomingMixInPoint(
    analysis: TrackAnalysis,
    latest: Double = Double.POSITIVE_INFINITY,
    grid: List<Double> = analysis.downbeats,
    strict: Boolean = false,
): Double? {
    val beatSeconds = analysis.beatInterval.orZero().takeIf { it > 0 }
        ?: if (analysis.bpm.orZero() > 0) 60 / analysis.bpm else 0.0
    val tolerance = max(0.5, beatSeconds * 2)
    // A drop needs an intro to fade over: a ranked candidate at the very start
    // is passed over for the next one in reach, not taken as "none".
    val target = listOfNotNull(
        rankMixInCandidates(analysis).firstOrNull { it.time > 0 && it.time <= latest }?.time,
        analysis.mixInTime,
    )
        .firstOrNull { it.isFinite() && it > 0 && it <= latest }
        ?: return null
    // A downbeat at 0 s is no drop to fade over, and one past the limit is no
    // cue: both are left out before the nearest is chosen, so a bar line in
    // reach is found even when a nearer one lies past the limit.
    val snapped = nearestValue(grid.filter { it > 0 && it <= latest }, target, tolerance)
    return snapped ?: target.takeIf { !strict }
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
    modelsReady: Boolean = true,
): WsolaPlanResult {
    val policy = assessTransitionTier(analysis, nextAnalysis, advanced, modelsReady)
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

    // Phased on the grid the policy trusted the pair on: the opening's own,
    // where the model measured one. A drop with no bar line of it near is not
    // one this blend can lock to, and the adaptive plan takes the pair.
    val headGrid = nextAnalysis.headBeats?.downbeats
    val incomingDropTime = if (headGrid != null) {
        incomingMixInPoint(nextAnalysis, latestIncomingCue(incomingLength), grid = headGrid, strict = true)
            ?: return WsolaPlanResult.Refused("incoming-head-grid")
    } else {
        incomingMixInPoint(nextAnalysis, latestIncomingCue(incomingLength))
    }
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
    // The fade plays on the outgoing timeline at its own speed, so the cap has to
    // hold there as well as on the incoming media it reads.
    val cappedByOverlap =
        floor(floor(MAX_OVERLAP_SECONDS / max(incomingBeatSeconds, outgoingBeatSeconds)) / 4).toInt() * 4
    if (cappedByOverlap < MIN_FADE_BEATS) return WsolaPlanResult.Refused("overlap-too-long")
    var fadeBeats = minOf(
        MAX_FADE_BEATS,
        cappedByOverlap,
        floor(availableFadeBeats / 4).toInt() * 4,
    )
    if (fadeBeats < MIN_FADE_BEATS) fadeBeats = MIN_FADE_BEATS

    val coverableBeats = floor(max(0.0, incomingDropTime - audibleStart) / incomingBeatSeconds).toInt()
    val incomingHandoffTarget = min(
        incomingDropTime + ARRANGEMENT_OVERLAP_BEATS * incomingBeatSeconds,
        incomingLength - MIN_CLEARANCE_SECONDS,
    )

    // Measured where a fade of [beats] would really sit: the incoming side
    // from its cue to the handoff (the drop plus the arrangement overlap, not
    // the drop itself), the outgoing side from the downbeat it would start on.
    fun clashOver(beats: Int): Boolean {
        val heard = min(beats, coverableBeats).coerceAtLeast(1)
        val outTarget = overlapEndTarget - heard * outgoingBeatSeconds
        val outStart = nearestAtOrBefore(analysis.downbeats, outTarget) ?: outTarget
        val outEnd = outStart + heard * outgoingBeatSeconds
        val inEnd = incomingHandoffTarget
        val inStart = max(audibleStart, inEnd - heard * incomingBeatSeconds)
        val outVocal = vocalActivityBetween(analysis, outStart, outEnd)
        val inVocal = vocalActivityBetween(nextAnalysis, inStart, inEnd)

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
            outEnd = outEnd,
            inStart = inStart,
            rate = if (outgoingBeatSeconds > 0) incomingBeatSeconds / outgoingBeatSeconds else 1.0,
        )
        if (simultaneous != null && simultaneous > VOCAL_CLASH_TOLERANCE) return true

        if (isVocalClash(outVocal, inVocal)) return true

        if (beats > 8 && outVocal != null && outVocal >= VOCAL_ACTIVE_THRESHOLD) {
            val deepVocal = vocalActivityBetween(analysis, outStart, outEnd - 8 * outgoingBeatSeconds)
            if (deepVocal != null && deepVocal >= VOCAL_ACTIVE_THRESHOLD) {
                return true
            }
        }
        return false
    }
    var fadeVocalClash = clashOver(fadeBeats)
    while (fadeVocalClash && fadeBeats > MIN_FADE_BEATS) {
        fadeBeats -= 4
        fadeVocalClash = clashOver(fadeBeats)
    }

    val overlapBeats = min(fadeBeats, coverableBeats)
    // Under one bar of intro is no fade at all: the plain fallback takes it.
    if (overlapBeats < MIN_FADE_BEATS) return WsolaPlanResult.Refused("incoming-no-intro")

    val outgoingOverlapSeconds = overlapBeats * outgoingBeatSeconds
    val overlapSeconds = overlapBeats * incomingBeatSeconds

    val requestedIncomingHandoff =
        incomingDropTime + ARRANGEMENT_OVERLAP_BEATS * incomingBeatSeconds
    val maxIncomingHandoff = incomingLength - MIN_CLEARANCE_SECONDS
    if (maxIncomingHandoff < incomingDropTime) return WsolaPlanResult.Refused("incoming-too-short")
    // Clamped for a short incoming song, the handoff steps back whole bars
    // from the drop's, never to an arbitrary point: the cue follows it, and a
    // phrase switch shares one grid. One that would step back past the drop
    // leaves the pair to the adaptive plan.
    val incomingBar = 4 * incomingBeatSeconds
    val incomingHandoffTime = if (requestedIncomingHandoff <= maxIncomingHandoff + 1e-9) {
        requestedIncomingHandoff
    } else {
        requestedIncomingHandoff - ceil((requestedIncomingHandoff - maxIncomingHandoff) / incomingBar - 1e-9) * incomingBar
    }
    if (incomingHandoffTime < incomingDropTime - 1e-9) return WsolaPlanResult.Refused("incoming-too-short")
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
    modelsReady: Boolean,
): TransitionPlan? {
    if (!harmonicallyCompatible(trustedKey(analysis), trustedKey(nextAnalysis))) return null

    val planned = planWsolaTransition(
        analysis = analysis,
        nextAnalysis = nextAnalysis,
        duration = length,
        nextDuration = nextLength,
        advanced = advanced,
        modelsReady = modelsReady,
    ) as? WsolaPlanResult.Planned ?: return null
    // The incoming song is slowed by at most 10% and sped up by at most 25%;
    // the audible outgoing song is never retimed. A phrase switch that needs
    // more degrades to the vocal-aware filter planner below.
    if (planned.stretchRatio !in MIN_INCOMING_RATE..MAX_INCOMING_RATE) return null
    // Two voices still land together at the shortest phrase: the same
    // vocal-aware fallback takes it.
    if (planned.vocalClash) return null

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
    )
}

private data class Overlap(
    val overlap: Double,
    val transitionBeats: Int,
    val incomingPlaybackRate: Double,
)

/**
 * How fast the incoming track plays for a blend whose incoming timeline must
 * run [mediaRatio] times the outgoing one's: the ratio itself, inside the
 * stretch window ([MIN_INCOMING_RATE]..[MAX_INCOMING_RATE]), in both modes.
 * Changing the already-audible outgoing deck's AudioTrack rate causes
 * discontinuities on some Android routes, so only the incoming one moves.
 */
@Suppress("UNUSED_PARAMETER")
private fun incomingRateFor(mediaRatio: Double, advanced: Boolean): Double =
    roundRate(clamp(mediaRatio, MIN_INCOMING_RATE, MAX_INCOMING_RATE))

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

/** Longest overlap a calm-into-calm pair may stretch to, in beats and in seconds. */
private const val MAX_ADVANCED_BEATS = 32
private const val CALM_MAX_SECONDS = 16.0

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

    /** Too far apart for either to be sped up to the other, so both kicks would flam. */
    val tempoFar = currentBpm > 0 && nextBpm > 0 && !stretchReachable(currentBpm, nextBpm)
    val keyClash: Boolean = run {
        val left = trustedKey(analysis)
        val right = trustedKey(nextAnalysis)
        left.isNotEmpty() && right.isNotEmpty() && !harmonicallyCompatible(left, right)
    }
    val vocalConflict = analysis.vocalProbability >= VOCAL_CONFLICT_PROBABILITY &&
        nextAnalysis.vocalProbability >= VOCAL_CONFLICT_PROBABILITY

    /**
     * Both grids trusted and the stretch will match the tempi, so the beats can
     * be held in phase. The incoming song is mixed in on its opening, so its
     * trust is the head grid's own where the model measured one.
     */
    val phaseLockable = currentBpm > 0 && nextBpm > 0 && !tempoFar && !openingTempoDisagrees(nextAnalysis) &&
        // The outgoing side on its exit region's own grid, where the model
        // measured one, as the incoming side is judged on its opening: a hole
        // at the exit barely moves the whole window's score, and a blend
        // phase-locked across it would land off the beat.
        (analysis.tailBeats?.confidence ?: analysis.beatConfidence.orZero()) >= MIN_BEATMATCH_CONFIDENCE &&
        (nextAnalysis.headBeats?.confidence ?: nextAnalysis.beatConfidence.orZero()) >= MIN_BEATMATCH_CONFIDENCE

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
 * With [traits] (Advanced Automix) the length follows how well the pair
 * agrees: a key or vocal clash is mixed in 8 beats rather than drawn out, any
 * other pair earns 16, a calm join doubles either, and the result is whole
 * bars. Without it this is the classic rule, which gave *clashing* keys the
 * longer overlap.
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
        return Overlap(AUTO_FALLBACK_SECONDS, 0, 1.0)
    }

    val ratio = normalizedTempoRatio(currentBpm, nextBpm)
    val transitionBeats = if (traits == null) {
        val distance = keyDistance(trustedKey(analysis), trustedKey(nextAnalysis))
        val vocalConflict = analysis.vocalProbability >= VOCAL_CONFLICT_PROBABILITY &&
            nextAnalysis.vocalProbability >= VOCAL_CONFLICT_PROBABILITY
        if (!vocalConflict && (abs(1 - ratio) > 0.07 || (distance != null && distance > 4))) 16 else 8
    } else {
        // Tempo alone keeps the long ride: the one-kick bass handover is what
        // stops two unmatched grids flamming. Unmatched fallbacks deliberately
        // stay compact and vary by gesture; the old 10-12 second sweep made
        // every fallback sound like the same ordinary crossfade.
        val base = if (traits.tempoFar) {
            when (filterVariant) {
                FilterTransitionVariant.SWEEP -> 12
                FilterTransitionVariant.BASS_HANDOFF,
                FilterTransitionVariant.ECHO_RIDE -> 8
            }
        } else if (traits.keyClash || traits.vocalConflict) {
            8
        } else {
            16
        }
        (base * energy).roundToInt().coerceIn(MIN_FADE_BEATS, MAX_ADVANCED_BEATS)
    }
    val beatSeconds = 60 / currentBpm
    val minimumOverlap = if (currentBpm >= 140) AUTO_FAST_TRACK_MIN_SECONDS else AUTO_MIN_SECONDS
    val maximumOverlap = if (traits != null && energy > 1) CALM_MAX_SECONDS else AUTO_TRANSITION_MAX_SECONDS
    val overlap = clamp(transitionBeats * beatSeconds, minimumOverlap, maximumOverlap)

    return Overlap(
        overlap = if (traits != null) wholeBars(overlap, beatSeconds, maximumOverlap) else overlap,
        transitionBeats = transitionBeats,
        // The timeline ratio the blend runs at; [mixPlan] splits it between
        // the two players. Advanced stretches anything a speed-up can meet.
        incomingPlaybackRate = when {
            traits != null -> if (traits.tempoFar) 1.0 else roundRate(1 / ratio)
            1 / ratio in MIN_INCOMING_RATE..MAX_INCOMING_RATE -> roundRate(1 / ratio)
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

fun echoTailSeconds(echoSeconds: Double): Double = echoSeconds * ECHO_REPEATS

private fun standardTransition(
    length: Double,
    playbackTime: Double,
    fadeSeconds: Double,
    minFadeSeconds: Double,
    reason: String = "standard",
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
 * @param modelsReady whether both Automix models are on disk now; without them the
 *   plan is a plain crossfade whatever the stored analyses say.
 * @param advanced Advanced Automix: length from how well the pair agrees and
 *   how energetic the join is, edges on whole bars and downbeats, speed-ups
 *   of up to 10% to beat-match, an echo out where the outgoing track leaves
 *   singing, and another exit tried when the planned one sings over the
 *   incoming track. Off leaves every plan exactly as before.
 * @param phraseBars Apple-style Automix phrase length: `8` or `16` asks for a
 *   mix whose overlap is exactly that many bars of the outgoing track's own
 *   4/4 grid, both edges snapped onto phrase boundaries or downbeats. `0` (the
 *   default) leaves the adaptive overlap above in charge. A pair that cannot
 *   support a bar-aligned mix of that length — no trusted tempo, or too short
 *   to fit it — falls back to the ordinary smart plan rather than forcing a
 *   ragged one.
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
    phraseBars: Int = 0,
    modelsReady: Boolean = true,
): TransitionPlan = planTransitionInner(
    analysis = analysis,
    nextAnalysis = nextAnalysis,
    currentTrack = currentTrack,
    nextTrack = nextTrack,
    currentTime = currentTime,
    duration = duration,
    fadeSeconds = fadeSeconds,
    minFadeSeconds = minFadeSeconds,
    mode = mode,
    albumSequential = albumSequential,
    advanced = advanced,
    phraseBars = phraseBars,
    modelsReady = modelsReady,
)

private fun planTransitionInner(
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
    phraseBars: Int = 0,
    modelsReady: Boolean = true,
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

    if (isSpokenOrLive(currentTrack) || isSpokenOrLive(nextTrack)) {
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
        )
    }

    val preferredMixAnchor = min(length, mixOutAnchor.time)
    val mixAnchor =
        if (playbackTime >= preferredMixAnchor - 0.05 && preferredMixAnchor < finalMixAnchor - 1) {
            finalMixAnchor
        } else {
            preferredMixAnchor
        }

    val policy = assessTransitionTier(analysis, nextAnalysis, advanced, modelsReady)
    if (policy.tier == TransitionTier.PLAIN_CROSSFADE) {
        val plainNextLength = max(nextAnalysis.duration.orZero(), trackDurationSeconds(nextTrack))
        // The skip limit holds here too: a late audible start is no reason
        // to cue past what every other plan may skip.
        val audibleStart = incomingStartPoint(nextAnalysis)
        val incomingCueTime = cappedIncomingCue(audibleStart, nextAnalysis, plainNextLength)
        // A cue the cap moved into the lead-in silence opens the fade that much
        // earlier, so the whole fade is heard over the incoming audio.
        val leadIn = coveredLeadIn(audibleStart, incomingCueTime)
        val transitionStart = max(0.0, mixAnchor - standardFade - leadIn)
        val started = playbackTime >= transitionStart
        return TransitionPlan(
            shouldStart = started,
            markerVisible = true,
            transitionStart = transitionStart,
            transitionEnd = mixAnchor,
            fadeSeconds = mixAnchor - transitionStart,
            transitionStyle = TransitionStyle.EQUAL_POWER,
            incomingCueTime = incomingCueTime,
            coveredLeadInSeconds = min(leadIn, mixAnchor - transitionStart),
            policyReasons = policy.reasons,
            reason = if (started) "smart-plain-crossfade" else "before-plain-crossfade-window",
        )
    }

    val nextLength = max(nextAnalysis.duration.orZero(), trackDurationSeconds(nextTrack))

    // A pair no speed-up can match that also clashes in key or sings on both
    // sides has nothing a DJ gesture can fix: every one of them put two loud,
    // unsynced songs on top of each other mid-arrangement. The listener's own
    // crossfade at the real end of the song, into the incoming intro, is what
    // sounds right for these.
    if (isUnmixablePair(analysis, nextAnalysis)) {
        // Capped before the vocal overlap is measured, so it describes what will play.
        val audibleStart = incomingStartPoint(nextAnalysis)
        val incomingCueTime = cappedIncomingCue(audibleStart, nextAnalysis, nextLength)
        // The cap can cue the incoming song inside its lead-in silence. The fade
        // then opens that much earlier, so the incoming song is sounding by the
        // outgoing content end and the fade is heard over the incoming audio,
        // not into silence.
        val leadIn = coveredLeadIn(audibleStart, incomingCueTime)
        val transitionStart = max(0.0, finalMixAnchor - standardFade - leadIn)
        val started = playbackTime >= transitionStart
        return capIncomingSkip(
            TransitionPlan(
                shouldStart = started,
                markerVisible = true,
                transitionStart = transitionStart,
                transitionEnd = finalMixAnchor,
                fadeSeconds = finalMixAnchor - transitionStart,
                transitionStyle = TransitionStyle.EQUAL_POWER,
                incomingCueTime = incomingCueTime,
                incomingHandoffTime = incomingCueTime,
                coveredLeadInSeconds = min(leadIn, finalMixAnchor - transitionStart),
                vocalOverlap = plannedVocalOverlap(
                    analysis = analysis,
                    nextAnalysis = nextAnalysis,
                    transitionStart = transitionStart,
                    transitionEnd = finalMixAnchor,
                    incomingCueTime = incomingCueTime,
                    incomingPlaybackRate = 1.0,
                ),
                policyReasons = policy.reasons + "unmixable-pair",
                reason = if (started) "smart-unmixable-crossfade" else "before-unmixable-crossfade",
            ),
            nextAnalysis,
            nextLength,
        )
    }

    // Apple-style Automix: when a fixed phrase length is asked for (a planner
    // option; no playback caller passes one yet), a
    // bar-aligned mix of exactly that many bars takes priority. A null answer
    // means the evidence will not support it, so the adaptive plan below runs
    // unchanged.
    if (phraseBars == PHRASE_BARS_SHORT || phraseBars == PHRASE_BARS_LONG) {
        phraseBarPlan(
            analysis = analysis,
            nextAnalysis = nextAnalysis,
            length = length,
            nextLength = nextLength,
            phraseBars = phraseBars,
            mixAnchor = mixAnchor,
            advanced = advanced,
            modelsReady = modelsReady,
        )?.takeIf { plan ->
            // A measured cue past the skip limit is not this phrase any more once
            // capped: the adaptive plan takes the pair instead.
            // The same test capIncomingSkip applies, so a cue it would move never passes here.
            plan.incomingCueTime <= latestIncomingCue(nextLength)
        }?.let { plan ->
            if (playbackTime < plan.transitionEnd) {
                val started = playbackTime >= plan.transitionStart
                return capIncomingSkip(
                    plan.copy(
                        shouldStart = started,
                        policyReasons = policy.reasons,
                        reason = if (started) "smart-phrase-$phraseBars-bar" else "before-phrase-$phraseBars-bar",
                    ),
                    nextAnalysis,
                    nextLength,
                )
            }
        }
    }

    phraseSwitch(analysis, nextAnalysis, length, nextLength, advanced, modelsReady)
        // Scored on its own cue: one the skip cap would move describes audio
        // that will not play, so the adaptive plan (capped first) takes it.
        ?.takeIf { playbackTime < it.transitionEnd && it.incomingCueTime <= latestIncomingCue(nextLength) }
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
            )
        }

    val traits = if (advanced) PairTraits(analysis, nextAnalysis) else null
    val primary = mixPlan(analysis, nextAnalysis, mixAnchor, mixOutAnchor.type, nextLength, traits)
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
            .map { mixPlan(analysis, nextAnalysis, it.time, it.type, nextLength, traits) }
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
            policyReasons = policy.reasons,
            reason = if (started) plan.reason else "before-${plan.reason}",
        ),
        nextAnalysis,
        nextLength,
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
    nextLength: Double,
    traits: PairTraits?,
    /** Plan the pair as unmatched: a blend that found no cue in phase is replanned so (see below). */
    forceUnmatched: Boolean = false,
): TransitionPlan {
    val currentBpm = analysis.bpm.orZero()
    val nextBpm = nextAnalysis.bpm.orZero()
    val gridBeatSeconds = if (traits?.outgoingGrid == true) 60 / currentBpm else 0.0
    val filterVariant = if (traits != null) {
        fallbackVariantFor(analysis, nextAnalysis, mixAnchor, if (currentBpm > 0) 60 / currentBpm else 0.0, nextLength)
    } else {
        FilterTransitionVariant.SWEEP
    }
    val energy = if (traits != null) {
        energyScale(analysis, nextAnalysis, traits, mixAnchor, gridBeatSeconds)
    } else {
        1.0
    }
    val (overlap, transitionBeats, incomingPlaybackRate) = adaptiveOverlap(
        analysis, nextAnalysis, traits, energy, filterVariant,
    )
    val handoffBpm = if (currentBpm > 0) currentBpm else nextBpm
    // Advanced also blends any pair the stretch window matches on two trusted
    // grids, slowed down or sped up — the 5-10% apart that used to be left to
    // a filter ride.
    // The incoming song is mixed in on its opening: a head grid the model
    // measured and could not trust says its beat there is no match to blend on,
    // whatever the outgoing grid says.
    val incomingOpening = nextAnalysis.headBeats?.confidence ?: nextAnalysis.beatConfidence.orZero()
    // Advanced blends beat on beat, so a measured opening needs the beat-match bar there.
    val openingFloor = if (traits != null) MIN_BEATMATCH_CONFIDENCE else MIN_DJ_CONFIDENCE
    val openingUntrusted = nextAnalysis.headBeats != null &&
        (incomingOpening < openingFloor || openingTempoDisagrees(nextAnalysis))
    // Auto blends a close-tempo pair on either trusted grid, as it always has.
    // Advanced blends beat on beat, so it needs both grids trusted: one it
    // can't trust is what the policy's DJ_ASSISTED tier (and its filter
    // sweep) is for.
    val sameBeatBlend = !forceUnmatched && (
        traits == null && currentBpm > 0 && nextBpm > 0 && !openingUntrusted &&
            abs(1 - normalizedTempoRatio(currentBpm, nextBpm)) <= 0.05 &&
            (analysis.beatConfidence.orZero() >= MIN_DJ_CONFIDENCE || incomingOpening >= MIN_DJ_CONFIDENCE) ||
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
    val mixEnd = if (gridBeatSeconds > 0) {
        onDownbeatBefore(analysis, arrangementEnd, 4 * gridBeatSeconds)
    } else {
        arrangementEnd
    }
    val maxBeats = if (traits != null) MAX_ADVANCED_BEATS.toDouble() else AUTO_TRANSITION_MAX_BEATS
    val fallbackMaxSeconds = when (filterVariant) {
        FilterTransitionVariant.SWEEP -> 8.0
        FilterTransitionVariant.BASS_HANDOFF -> 7.0
        FilterTransitionVariant.ECHO_RIDE -> 7.0
    }
    val maxSeconds = when {
        traits != null && !sameBeatBlend -> fallbackMaxSeconds
        traits != null && energy > 1 -> CALM_MAX_SECONDS
        else -> AUTO_TRANSITION_MAX_SECONDS
    }
    val maximumOverlap = minOf(
        if (handoffBpm > 0) (maxBeats * 60) / handoffBpm else maxSeconds,
        maxSeconds,
        mixEnd * 0.4,
        if (nextLength > 0) nextLength * 0.4 else maxSeconds,
    )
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
    val rankedDropTime = incomingCuePoint(nextAnalysis, latestIncomingCue(nextLength))
    // A beat-matched blend lands on the grid its pair was trusted on: the
    // opening's own where the model measured one and it has a bar line near
    // the drop (as the phrase and WSOLA paths place theirs). Past the opening
    // it has none, and the whole track's grid is the one that applies.
    val incomingDropTime = if (sameBeatBlend) {
        val incomingBeat = nextAnalysis.beatInterval.orZero().takeIf { it > 0 }
            ?: if (nextBpm > 0) 60 / nextBpm else 0.0
        val latestCue = latestIncomingCue(nextLength)
        nextAnalysis.headBeats?.downbeats
            ?.let { grid -> nearestValue(grid.filter { it > 0 && it <= latestCue }, rankedDropTime, max(0.5, incomingBeat * 2)) }
            ?: rankedDropTime
    } else {
        rankedDropTime
    }
    val alignedIncomingBpm = alignTempoOctave(currentBpm, nextBpm)
    val requestedIncomingHandoff =
        if (sameBeatBlend && alignedIncomingBpm > 0) {
            incomingDropTime + ARRANGEMENT_OVERLAP_BEATS * 60 / alignedIncomingBpm
        } else {
            incomingDropTime
        }
    val maxIncomingHandoff = nextLength - MIN_INCOMING_CLEARANCE_SECONDS
    val incomingHandoffTime =
        if (maxIncomingHandoff >= incomingDropTime) {
            min(requestedIncomingHandoff, maxIncomingHandoff)
        } else {
            incomingDropTime
        }
    val rawIncomingCueTime = incomingStartPoint(nextAnalysis)

    var finalIncomingCueTime = rawIncomingCueTime
    var transitionStart = 0.0
    // A beat-matched blend needs a cue in phase with its start; one with none
    // to be had on either grid is mixed as an unmatched pair instead.
    var blendInPhase = false
    // Where the incoming song is at the outgoing one's end: moved with the cue
    // when the cue is put back on the incoming grid below.
    var scheduledHandoffTime = incomingHandoffTime

    if (sameBeatBlend && beatSeconds > 0) {
        val introDropTime = incomingHandoffTime / max(0.8, incomingPlaybackRate)
        // The adaptive sizing's length (shorter for a key clash or a sung
        // overlap, longer for a calm well-matched pair), no longer than the
        // intro the incoming drop leaves to run under the outgoing song.
        val target = min(max(overlap, handoffSeconds), introDropTime)
        val clamped = clamp(target, min(handoffSeconds, maximumOverlap), maximumOverlap)
        val totalOverlap = if (traits != null) wholeBars(clamped, beatSeconds, maximumOverlap) else clamped
        val targetStart = max(0.0, mixEnd - totalOverlap)
        val earliestTransitionStart = max(0.0, mixEnd - maximumOverlap)
        val alignedStart = alignedTransitionStart(
            analysis,
            targetStart,
            mixEnd - 0.05,
            preferEarlier = true,
            minimum = earliestTransitionStart,
        )
        // The overlap's minimum or an earlier aligned start can reach back
        // past where the incoming song makes sound, leaving it silent under
        // the outgoing fade. Start later instead, keeping the handoff where it
        // lands, so the cue is at or after the audible start.
        val latestStart = mixEnd - (incomingHandoffTime - rawIncomingCueTime) / max(0.8, incomingPlaybackRate)
        transitionStart = when {
            incomingHandoffTime - (mixEnd - alignedStart) * incomingPlaybackRate >= rawIncomingCueTime -> alignedStart
            latestStart < mixEnd - 0.05 ->
                alignedTransitionStart(analysis, latestStart, mixEnd - 0.05, preferEarlier = false, minimum = latestStart)
            else -> alignedStart
        }
        val span = (mixEnd - transitionStart) * incomingPlaybackRate
        val unsnappedCue = max(rawIncomingCueTime, incomingHandoffTime - span)
        // The incoming beat at the cue has to meet the outgoing beat at the
        // start. Neither edge is sure to be on a bar line (an Auto mix ends at
        // the content end, which the start is placed back from, and the
        // handoff cap moves the cue as well), so the cue takes the start's
        // offset into its outgoing bar, on the grid the incoming song was
        // trusted on: the opening's own, where the model measured one. The
        // nearest such cue wins, never before the incoming song makes sound
        // and never with its handoff past the clearance it needs.
        val outgoingBar = 4 * beatSeconds
        val incomingBar = if (alignedIncomingBpm > 0) 4 * 60 / alignedIncomingBpm else outgoingBar
        val outgoingBarLine = analysis.downbeats.lastOrNull { it.isFinite() && it <= transitionStart + 1e-6 }
            ?.takeIf { transitionStart - it < outgoingBar + 1e-6 }
        val phased = outgoingBarLine?.let { line ->
            val offset = ((transitionStart - line) % outgoingBar) * incomingPlaybackRate
            fun phasedOn(grid: List<Double>?): Double? = grid?.let { bars ->
                nearestValue(
                    // Inside the skip cap too: a cue the cap would move later is no
                    // longer in phase when it is moved.
                    bars.filter { it.isFinite() }.map { it + offset }.filter {
                        it >= rawIncomingCueTime - 0.05 && it + span <= maxIncomingHandoff + 0.05 &&
                            withinSkipCap(it, nextLength)
                    },
                    unsnappedCue,
                    incomingBar / 2,
                )
            }
            // A cue past the measured opening has no bar line of it near: the
            // whole track's grid is the one that applies there, if the model
            // trusts it at the floor the pair was judged on.
            val wholeTrackTrusted = nextAnalysis.beatConfidence.orZero() >=
                (if (traits != null) MIN_BEATMATCH_CONFIDENCE else MIN_DJ_CONFIDENCE)
            phasedOn(nextAnalysis.headBeats?.downbeats)
                ?: phasedOn(nextAnalysis.downbeats.takeIf { wholeTrackTrusted })
        }
        // No cue in phase on a grid it may trust: not a beat-matched blend.
        // Planned again as the unmatched pair it is, from the mix anchor, so its
        // end, handoff and overlap are the unmatched ones too.
        if (phased == null) {
            return mixPlan(analysis, nextAnalysis, mixAnchor, mixOutType, nextLength, traits, forceUnmatched = true)
        }
        blendInPhase = true
        finalIncomingCueTime = phased
        scheduledHandoffTime = incomingHandoffTime + (finalIncomingCueTime - unsnappedCue)
    }
    if (!blendInPhase) {
        // An unmatched pair, or a matched one whose beats could not be put in
        // phase: a blend there would run its beats against each other, half a
        // beat apart at worst, for the whole overlap.
        scheduledHandoffTime = if (maxIncomingHandoff >= incomingDropTime) {
            min(incomingDropTime, maxIncomingHandoff)
        } else {
            incomingDropTime
        }
        val clamped = clamp(overlap, min(handoffSeconds, maximumOverlap), maximumOverlap)
        val actualOverlap = if (traits != null) wholeBars(clamped, beatSeconds, maximumOverlap) else clamped
        val targetStart = max(0.0, mixEnd - actualOverlap)
        val earliestTransitionStart = max(0.0, mixEnd - maximumOverlap)
        transitionStart = alignedTransitionStart(
            analysis,
            targetStart,
            mixEnd - 0.05,
            preferEarlier = false,
            minimum = earliestTransitionStart,
        )
        // No shared grid to land the incoming arrangement on, so the overlap
        // sits over the incoming intro instead: cueing an unmatched song at its
        // drop put two full arrangements on top of each other.
        finalIncomingCueTime = rawIncomingCueTime
    }

    val alignedOverlap = mixEnd - transitionStart
    // The skip cap first, so the vocal check and the gesture it picks describe
    // the audio that will really play in the overlap.
    val cappedCueTime = cappedIncomingCue(finalIncomingCueTime, nextAnalysis, nextLength)
    // Never before the cue: the arrangement lands on what plays from the cue on.
    // An unmatched pair cues its audible start but hands off at the ranked drop,
    // which can be earlier (a drop ranked at 0.0, or inside a long lead-in).
    val cappedHandoffTime = max(
        cappedCueTime,
        if (cappedCueTime == finalIncomingCueTime) {
            scheduledHandoffTime
        } else {
            scheduledHandoffTime - (finalIncomingCueTime - cappedCueTime)
        },
    )
    val hasBassContent = analysis.lowEnergyCurve.isNotEmpty() || nextAnalysis.lowEnergyCurve.isNotEmpty()
    val measuredVocalOverlap = plannedVocalOverlap(
        analysis = analysis,
        nextAnalysis = nextAnalysis,
        transitionStart = transitionStart,
        transitionEnd = mixEnd,
        incomingCueTime = cappedCueTime,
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
    val vocalSafeFallback = !blendInPhase && vocalOverlap >= VOCAL_SAFE_FALLBACK_THRESHOLD
    // No echo out: the only plans that ever asked for one were these unmatched
    // pairs, where repeats on the outgoing beat flam against the incoming grid
    // and the dry kill under them was heard as the song cutting out.
    val echoSeconds = 0.0
    val resolvedFilterVariant = if (vocalSafeFallback) FilterTransitionVariant.SWEEP else filterVariant
    return TransitionPlan(
        markerVisible = true,
        transitionStart = transitionStart,
        transitionEnd = mixEnd,
        fadeSeconds = alignedOverlap,
        handoffStartSeconds = 0.0,
        handoffDuration = alignedOverlap,
        incomingCueTime = cappedCueTime,
        incomingHandoffTime = cappedHandoffTime,
        incomingPlaybackRate = incomingRateFor(incomingPlaybackRate, traits != null),
        outgoingPlaybackRate = outgoingRateFor(incomingPlaybackRate, traits != null),
        pickupSeconds = pickupSeconds,
        // The overlap as scheduled, which the clamps above can have made far
        // shorter than the beats first asked for; counted in the outgoing beat
        // that request was made in.
        transitionBeats = if (currentBpm > 0) (alignedOverlap * currentBpm / 60).roundToInt() else transitionBeats,
        bassSwap = blendInPhase || hasBassContent,
        transitionStyle = if (blendInPhase) TransitionStyle.DJ_BLEND else TransitionStyle.DJ_FILTER,
        // The two styles are alternatives, not a scale: a matched pair hands the
        // low end over on a beat and otherwise stays open, while an unmatched
        // pair has no shared grid to hand anything over on and instead pulls the
        // outgoing track behind a closing low-pass. Left at zero on the blend
        // branch so the renderer doesn't do both at once.
        filterSweep = if (blendInPhase) 0.0 else FILTER_SWEEP,
        filterVariant = if (blendInPhase) FilterTransitionVariant.SWEEP else resolvedFilterVariant,
        vocalOverlap = vocalOverlap,
        beatSeconds = gridBeatSeconds,
        // Tempo is fixed while audible. Live phase-lock pulses changed
        // AudioTrack playback parameters mid-buffer and cracked on some phones.
        phaseLock = false,
        echoSeconds = echoSeconds,
        reason = "smart-duration",
    )
}
