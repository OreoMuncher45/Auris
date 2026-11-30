package com.music.bitchord.playback.loopmix

import android.util.Log
import com.music.bitchord.playback.audio.AudioBlock
import com.music.bitchord.playback.smart.LoopMix
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToLong

/** A stretch of a song decoded for a deck: planar, at the renderer's rate, from track second [start]. */
class LoopRegion(val left: FloatArray, val right: FloatArray, val start: Double)

/**
 * One loop mix, from planning to the incoming player's takeover: the plan and
 * its clock, the renderer with both decks loaded, and the two sinks' ports.
 *
 * Every time here is mix seconds — 0 being the moment the outgoing song reaches
 * its loop start — unless it says track seconds.
 */
class LoopMixSession private constructor(
    val plan: LoopMix.Plan,
    val clock: LoopMix.Clock,
    val outId: String,
    val inId: String,
    val renderer: LoopMixRenderer,
    val sampleRate: Int,
    /** The incoming deck's level against the outgoing sink's, as the two players' gains stood at build time. */
    val inLevel: Float,
) {
    /** Track microseconds of the outgoing loop start: where the sink splices. */
    val takeoverUs: Long = (plan.out.loopStart * 1_000_000).roundToLong()

    /** Track second the incoming player becomes audible at. */
    val handoverTrack: Double = clock.elementTrackTime

    /** Where the incoming player starts (silent), and the mix second it starts at. */
    var inStartTrack: Double = 0.0
        private set
    var inStartAt: Double = 0.0
        private set

    lateinit var outPort: LoopMixPort
        private set
    lateinit var inPort: LoopMixPort
        private set

    /** What alignment has established about the incoming player; see [LoopAlignmentState]. */
    val alignment = LoopAlignmentState()

    /** The residual offset after alignment, ms (player minus deck); NaN until measured. */
    val alignedErrorMs: Double get() = alignment.errorMs

    fun attach(out: LoopMixPort, inn: LoopMixPort) {
        outPort = out
        inPort = inn
        val firstFrame = renderer.firstFrame()
        out.armOutgoing(LoopMixPort.OutArm(renderer, takeoverUs, sampleRate, firstFrame))
    }

    /**
     * Mix seconds now, read off the outgoing sink's own clock (what the
     * listener is hearing); null before it has a reading.
     */
    fun mixSeconds(nowNanos: Long, playing: Boolean): Double? =
        outPort.presentedSeconds(nowNanos, playing)?.let { it - plan.out.loopStart }

    /**
     * Where the incoming player has to start: [STARTUP_LEAD] into the mix,
     * silent, at the track position that would put it on the deck's own
     * timeline. Before the song's start it starts at 0, and the silence the
     * alignment inserts makes up the rest.
     */
    fun planIncomingStart() {
        inStartAt = STARTUP_LEAD
        inStartTrack = max(0.0, handoverTrack - (clock.elementAt - inStartAt))
    }

    /**
     * How far the incoming player's audio is ahead of where the deck will be,
     * in seconds, measured now on both sinks' clocks; null without readings.
     * After the release the deck plays its song at rate 1 from its loop end, so
     * at mix second m it is at handoverTrack - (elementAt - m) — before the
     * release too, as far as the player's timeline is concerned.
     */
    fun offsetNow(nowNanos: Long): Double? {
        val m = mixSeconds(nowNanos, playing = true) ?: return null
        val player = inPort.presentedSeconds(nowNanos, playing = true) ?: return null
        val deck = handoverTrack - (clock.elementAt - m)
        return player - deck
    }

    /** Asks the incoming sink to cancel [offsetSeconds] (player ahead: silence inserted; behind: frames dropped). */
    fun correct(offsetSeconds: Double) {
        val frames = (offsetSeconds * inPort.sampleRate.coerceAtLeast(1)).roundToLong()
        if (frames != 0L) inPort.requestShift(-frames)
    }

    /**
     * True once a full, stall-free alignment round has measured [alignedErrorMs];
     * a reading taken after the rounds gave up is recorded but not confirmed.
     */
    val alignmentConfirmed: Boolean get() = alignment.confirmed

    /** The incoming player stalled: whatever was measured before no longer describes it. */
    fun invalidateAlignment() = alignment.invalidate()

    fun recordAligned(errorSeconds: Double, confirmed: Boolean = true) = alignment.record(errorSeconds, confirmed)

    fun close() {
        // A session dropped before it was attached has no ports to disarm,
        // only its renderer to free.
        try {
            if (::outPort.isInitialized) outPort.disarm()
            if (::inPort.isInitialized) inPort.disarm()
        } finally {
            renderer.close()
        }
    }

    companion object {
        private const val TAG = "BitChordLoopMix"

        /**
         * The release point, in deck samples, on the loop the renderer actually
         * wraps: its whole-sample [start]..[end], not the exact one. The exact
         * release is a whole number of exact loops (and a phase) past the exact
         * start; taken over unchanged, after k wraps it sits up to k half-samples
         * off the rounded loop's boundary, and the renderer plays a sliver of the
         * loop's start again (or skips its end) before running on. Same wraps and
         * phase, on the rounded loop.
         */
        internal fun releaseOnRoundedLoop(exactStart: Double, exactEnd: Double, exactRelease: Double, start: Long, end: Long): Double {
            val exactLength = exactEnd - exactStart
            val length = (end - start).toDouble()
            if (exactLength <= 0.0 || length <= 0.0) return exactRelease
            val loops = (exactRelease - exactStart) / exactLength
            // Inside the first loop, it is left alone: unless it is the end of
            // that loop up to rounding, which is a boundary like any other.
            if (loops < 1 - BOUNDARY_EPSILON) return exactRelease
            var wraps = floor(loops)
            var phase = loops - wraps
            // On a boundary, up to rounding in the beat arithmetic: exactly on it.
            if (phase > 1 - BOUNDARY_EPSILON) { wraps += 1; phase = 0.0 }
            if (phase < BOUNDARY_EPSILON) phase = 0.0
            return start + wraps * length + phase * length
        }

        private const val BOUNDARY_EPSILON = 1e-6

        /** Mix seconds into the mix at which the incoming player starts, silent. */
        const val STARTUP_LEAD = 0.5

        /** Seconds of each song decoded either side of what the decks play. */
        private const val PREROLL_SECONDS = 1.0
        private const val TAIL_SECONDS = 3.0

        /**
         * Builds the renderer for [plan] at [sampleRate], decoding the two
         * regions through [decode] (track seconds from..to, resampled to
         * [sampleRate]); null when either won't decode. Blocking: call off the
         * main thread. [inLevel] scales the incoming deck (loudness matching).
         */
        fun build(
            plan: LoopMix.Plan,
            outId: String,
            inId: String,
            sampleRate: Int,
            inLevel: Float,
            decode: (side: LoopMix.Side, from: Double, to: Double) -> LoopRegion?,
        ): LoopMixSession? {
            if (!LoopMixRenderer.available || sampleRate <= 0) return null
            val clock = LoopMix.Clock(plan)
            val outRegion = decode(
                LoopMix.Side.OUT,
                plan.out.loopStart - PREROLL_SECONDS,
                plan.out.loopEnd + 0.5,
            ) ?: return null
            val inRegion = decode(
                LoopMix.Side.IN,
                plan.inn.loopStart - PREROLL_SECONDS,
                clock.elementTrackTime + TAIL_SECONDS,
            ) ?: return null
            if (outRegion.start > plan.out.loopStart || inRegion.start > plan.inn.loopStart) {
                Log.w(TAG, "a region starts after its loop: out ${outRegion.start}, in ${inRegion.start}")
                return null
            }
            // Near a song's end the decode can stop short of what was asked
            // for, and a deck reading past its region plays silence. The
            // incoming deck plays on through its 25 ms fade to its own player.
            val outEnd = outRegion.start + outRegion.left.size / sampleRate.toDouble()
            val inEnd = inRegion.start + inRegion.left.size / sampleRate.toDouble()
            val inNeeded = clock.elementTrackTime + LoopMix.HANDOVER_SEC
            if (outEnd < plan.out.loopEnd || inEnd < inNeeded) {
                Log.w(TAG, "a region ends before what it plays: out $outEnd < ${plan.out.loopEnd}, in $inEnd < $inNeeded")
                return null
            }
            val renderer = LoopMixRenderer(sampleRate)
            if (!renderer.isValid) return null
            // Closed here if filling it fails: nothing else holds it yet.
            try {
                val sr = sampleRate.toDouble()
                val beats = clock.beats

                fun samplesOf(region: LoopRegion, trackSeconds: Double) = (trackSeconds - region.start) * sr

                // Outgoing: its loop, knot by knot, looping forever (it stops at the release).
                val outKnotFrames = DoubleArray(beats + 1) { clock.beatTimes[it] * sr }
                val outKnotPositions = DoubleArray(beats + 1) { samplesOf(outRegion, clock.outPositionAt(it)) }
                renderer.setDeck(
                    LoopMixRenderer.OUT,
                    LoopMixRenderer.DeckSetup(
                        left = outRegion.left,
                        right = outRegion.right,
                        regionStart = outRegion.start,
                        loopStart = samplesOf(outRegion, plan.out.loopStart).roundToLong(),
                        loopEnd = samplesOf(outRegion, plan.out.loopEnd).roundToLong(),
                        releaseAt = 1e18,
                        knotFrames = outKnotFrames,
                        knotPositions = outKnotPositions,
                        runOn = false,
                        stopAt = clock.releaseAt + 0.05,
                        preroll = 0.4,
                        level = 1f,
                    ),
                )
                // Incoming: its loop until the release, then on from the loop end at rate 1.
                val inKnotFrames = DoubleArray(beats + 1) { clock.beatTimes[it] * sr }
                val inKnotPositions = DoubleArray(beats + 1) { samplesOf(inRegion, clock.inPositionAt(it)) }
                renderer.setDeck(
                    LoopMixRenderer.IN,
                    LoopMixRenderer.DeckSetup(
                        left = inRegion.left,
                        right = inRegion.right,
                        regionStart = inRegion.start,
                        loopStart = samplesOf(inRegion, plan.inn.loopStart).roundToLong(),
                        loopEnd = samplesOf(inRegion, plan.inn.loopEnd).roundToLong(),
                        releaseAt = releaseOnRoundedLoop(
                            exactStart = samplesOf(inRegion, plan.inn.loopStart),
                            exactEnd = samplesOf(inRegion, plan.inn.loopEnd),
                            exactRelease = samplesOf(inRegion, clock.inReleasePosition),
                            start = samplesOf(inRegion, plan.inn.loopStart).roundToLong(),
                            end = samplesOf(inRegion, plan.inn.loopEnd).roundToLong(),
                        ),
                        knotFrames = inKnotFrames,
                        knotPositions = inKnotPositions,
                        runOn = true,
                        stopAt = clock.elementAt + 2.0,
                        preroll = 0.4,
                        level = inLevel,
                    ),
                )

                // Gains: the outgoing deck takes over from its song, the incoming loop
                // rises over the entry and the ramp, the outgoing one falls away.
                val h = LoopMix.HANDOVER_SEC
                renderer.setEnvelope(
                    LoopMixRenderer.OUT, LoopMixRenderer.KIND_GAIN,
                    doubleArrayOf(-h, 0.0, clock.enterEnd, clock.rampEnd, clock.releaseAt),
                    floatArrayOf(0f, 1f, 1f, 0.6f, 0f),
                )
                renderer.setEnvelope(
                    LoopMixRenderer.IN, LoopMixRenderer.KIND_GAIN,
                    doubleArrayOf(0.0, clock.enterEnd, clock.rampEnd),
                    floatArrayOf(0f, 0.55f, 1f),
                )
                // Bass: the incoming loop comes in without it; they swap over one bar mid-ramp.
                val swapFrom = clock.handoffAt - clock.swapBar / 2
                val swapTo = clock.handoffAt + clock.swapBar / 2
                val cut = LoopMix.BASS_CUT_DB.toFloat()
                renderer.setEnvelope(
                    LoopMixRenderer.OUT, LoopMixRenderer.KIND_LOW_DB,
                    doubleArrayOf(swapFrom, swapTo), floatArrayOf(0f, cut),
                )
                renderer.setEnvelope(
                    LoopMixRenderer.IN, LoopMixRenderer.KIND_LOW_DB,
                    doubleArrayOf(swapFrom, swapTo), floatArrayOf(cut, 0f),
                )
                // The outgoing loop drains away through a rising high-pass once the tempo has arrived.
                renderer.setEnvelope(
                    LoopMixRenderer.OUT, LoopMixRenderer.KIND_HIGH_PASS_HZ,
                    doubleArrayOf(clock.rampEnd, clock.releaseAt),
                    floatArrayOf(LoopMix.HIGH_PASS_FROM_HZ.toFloat(), LoopMix.HIGH_PASS_TO_HZ.toFloat()),
                    exponential = true,
                )
                renderer.prepare(AudioBlock.DEFAULT_CAPACITY_FRAMES)
                // The incoming deck hands over to its own player at the same track position.
                renderer.setFadeOut(LoopMixRenderer.IN, clock.elementTrackTime)
                return LoopMixSession(plan, clock, outId, inId, renderer, sampleRate, inLevel).also { it.planIncomingStart() }
            } catch (t: Throwable) {
                renderer.close()
                throw t
            }
        }

        /** Within this, a handover is heard as one sound; past it, the correction runs again. */
        const val ALIGNED_SECONDS = 0.0015

        fun aligned(errorSeconds: Double) = abs(errorSeconds) <= ALIGNED_SECONDS
    }
}
