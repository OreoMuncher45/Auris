package com.music.bitchord.ui.player

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.pow

/**
 * What a break between verses does while it is playing.
 *
 * Three dots that breathe — the cluster grows and settles on an eight second
 * cycle, and each dot reaches full brightness in turn, so a long instrumental
 * reads as time passing rather than as a symbol parked on screen. The cluster
 * pops to [EXIT_POP_SCALE] just before the singing comes back and vanishes on
 * the way down, which is what hands attention to the next line.
 *
 * The timings and the curve are am-lyrics' `InstrumentalMotion.ts` — the
 * Web Component Apple-Music-style lyric panels are built on — transcribed into
 * plain arithmetic. Two differences, both deliberate:
 *
 *  - am-lyrics precomputes keyframes for the browser's compositor and lets it
 *    run them without further ticks. Here the playhead is already sampled per
 *    frame (see [LyricClock]), so the curve is evaluated directly and a seek
 *    lands wherever the break actually is, entrance included, with no
 *    animation to rewind.
 *  - am-lyrics measures the break as `gapEnd - gapStart`; the caller passes the
 *    same span in milliseconds.
 *
 * All arguments are milliseconds since the break began ([elapsed]) or its
 * whole length ([duration]). No Compose in here, so it can be tested.
 */
internal object LyricGapMotion {
    /** Half a breath: four seconds out, four back. */
    const val PULSE_MS = 4_000L

    /** How long the cluster takes to come up to full brightness. */
    const val ENTRY_FADE_MS = 160L

    /** How long it takes to grow from nothing to its resting size. */
    const val ENTRY_SCALE_MS = 400L

    /**
     * How much of the break's tail belongs to the handover: the breath stops
     * this far before the next line, leaving room for the pop.
     */
    const val COLLAPSE_LEAD_MS = 500L

    /** The pop and the vanish, end to end. */
    const val EXIT_LEAD_MS = 350L

    /** How long the row is kept after the break ends so the vanish is seen. */
    const val EXIT_TRAIL_MS = 250L

    const val BREATH_MIN = 0.85f
    const val BREATH_MAX = 1.12f

    /** How far past its resting size the cluster swings on the way out. */
    const val EXIT_POP_SCALE = 1.2f

    /** The share of the exit spent growing into that swing rather than going. */
    const val EXIT_POP_PROGRESS = 0.35f

    /** What an unlit dot still shows, and where its own ramp starts. */
    const val DOT_REST = 0.25f

    const val DOTS = 3

    /** When the breath gives way to the pop, measured from the break's start. */
    fun exitStartMs(durationMs: Long): Long =
        maxOf(ENTRY_SCALE_MS, durationMs - COLLAPSE_LEAD_MS - EXIT_LEAD_MS)

    /** When the cluster is gone: the end of the exit, never past the break. */
    fun exitEndMs(durationMs: Long, exitStartMs: Long = exitStartMs(durationMs)): Long =
        minOf(durationMs, exitStartMs + EXIT_LEAD_MS)

    /**
     * The cluster's scale, about its own centre.
     *
     * Rises from nothing on [easeOutExpo], breathes between [BREATH_MIN] and
     * [BREATH_MAX] with its troughs aligned to the exit — so a short break,
     * which cannot fit a whole breath, is not left mid-shrink when the pop
     * starts — and then [BREATH_MIN] → [EXIT_POP_SCALE] → 0 over the exit.
     */
    fun scale(elapsedMs: Long, durationMs: Long, reduceMotion: Boolean = false): Float {
        if (reduceMotion) return 1f
        val exit = exitStartMs(durationMs)
        if (elapsedMs >= exit) return exitScale(elapsedMs, exit, exitEndMs(durationMs, exit))
        val cycle = PULSE_MS * 2
        val phase = (elapsedMs + PULSE_MS - exit % cycle + cycle) % cycle
        val mix = (1 - cos(PI * phase.toDouble() / PULSE_MS.toDouble())) / 2
        val breath = BREATH_MAX + (BREATH_MIN - BREATH_MAX) * mix.toFloat()
        return breath * easeOutExpo(elapsedMs.toFloat() / ENTRY_SCALE_MS.toFloat())
    }

    /** The cluster's opacity: up over [ENTRY_FADE_MS], gone by the end of the exit. */
    fun opacity(elapsedMs: Long, durationMs: Long, reduceMotion: Boolean = false): Float {
        val exit = exitStartMs(durationMs)
        if (elapsedMs >= exit) {
            val end = exitEndMs(durationMs, exit)
            val through = ((elapsedMs - exit).toFloat() / maxOf(1f, (end - exit).toFloat()))
                .coerceIn(0f, 1f)
            // Reduced motion drops the pop and lets the row fade out in place.
            if (reduceMotion) return 1f - through
            val (progress, popping) = exitProgress(elapsedMs, exit, end)
            return if (popping) 1f else 1f - smoothstep(progress)
        }
        if (elapsedMs <= 0L) return 0f
        return min(1f, elapsedMs.toFloat() / ENTRY_FADE_MS.toFloat())
    }

    /**
     * How lit dot [dot] is, counting from the left.
     *
     * Each takes a third of the break before the exit and starts that much
     * later than the one before it, so the three fill in order across the
     * silence and all stand fully lit as the singing comes back.
     */
    fun dotOpacity(dot: Int, elapsedMs: Long, durationMs: Long): Float {
        val share = exitStartMs(durationMs).toFloat() / DOTS.toFloat()
        val through = (elapsedMs.toFloat() - dot * share) / maxOf(1f, share)
        return DOT_REST + (1f - DOT_REST) * through.coerceIn(0f, 1f)
    }

    private fun exitScale(elapsedMs: Long, exit: Long, end: Long): Float {
        val (progress, popping) = exitProgress(elapsedMs, exit, end)
        val ease = smoothstep(progress)
        return if (popping) {
            BREATH_MIN + (EXIT_POP_SCALE - BREATH_MIN) * ease
        } else {
            EXIT_POP_SCALE * (1f - ease)
        }
    }

    /** Where in the exit we are, and whether it is still the outward half. */
    private fun exitProgress(elapsedMs: Long, exit: Long, end: Long): Pair<Float, Boolean> {
        val raw = (elapsedMs - exit).toFloat() / maxOf(1f, (end - exit).toFloat())
        val progress = raw.coerceIn(0f, 1f)
        return if (progress <= EXIT_POP_PROGRESS) {
            (progress / EXIT_POP_PROGRESS) to true
        } else {
            ((progress - EXIT_POP_PROGRESS) / (1f - EXIT_POP_PROGRESS)) to false
        }
    }

    /** Faster in the middle, flat at both ends: CSS' `ease-in-out` of the old kind. */
    private fun smoothstep(progress: Float): Float = progress * progress * (3f - 2f * progress)

    /** Almost all of it at once, then nothing left to give. */
    private fun easeOutExpo(progress: Float): Float = when {
        progress <= 0f -> 0f
        progress >= 1f -> 1f
        else -> 1f - 2.0.pow(-10.0 * progress.toDouble()).toFloat()
    }
}
