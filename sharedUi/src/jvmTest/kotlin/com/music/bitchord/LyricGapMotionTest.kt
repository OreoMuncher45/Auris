package com.music.bitchord

import com.music.bitchord.ui.player.LyricGapMotion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The intermission curve, checked against the numbers am-lyrics'
 * `InstrumentalMotion.ts` is written with: a ten second break is the case the
 * animation was designed around, and the short ones are where the clamps show.
 */
class LyricGapMotionTest {
    private val tenSeconds = 10_000L

    @Test fun breathStopsWhereTheHandoverBegins() {
        assertEquals(9_150L, LyricGapMotion.exitStartMs(tenSeconds))
        assertEquals(9_500L, LyricGapMotion.exitEndMs(tenSeconds))
    }

    @Test fun aBreakTooShortToBreatheStillGetsItsExit() {
        // Nothing before the entry's own 400 ms can be taken for the handover.
        assertEquals(400L, LyricGapMotion.exitStartMs(600L))
        assertEquals(600L, LyricGapMotion.exitEndMs(600L, 400L))
    }

    @Test fun clusterGrowsInFromNothingOverTheEntry() {
        assertEquals(0f, LyricGapMotion.scale(0L, tenSeconds), 1e-4f)
        // easeOutExpo(1) — the entry is over, and the breath has it from here.
        val settled = LyricGapMotion.scale(LyricGapMotion.ENTRY_SCALE_MS, tenSeconds)
        assertTrue("settled at $settled", settled in LyricGapMotion.BREATH_MIN..LyricGapMotion.BREATH_MAX)
    }

    @Test fun opacityIsFullOnceInAndEmptyOnceOut() {
        assertEquals(0f, LyricGapMotion.opacity(0L, tenSeconds), 1e-4f)
        assertEquals(1f, LyricGapMotion.opacity(LyricGapMotion.ENTRY_FADE_MS, tenSeconds), 1e-4f)
        assertEquals(1f, LyricGapMotion.opacity(5_000L, tenSeconds), 1e-4f)
        assertEquals(0f, LyricGapMotion.opacity(LyricGapMotion.exitEndMs(tenSeconds), tenSeconds), 1e-4f)
    }

    /** The breath's trough is aligned to the exit, so the pop starts from it. */
    @Test fun lowestPointOfTheBreathMeetsThePop() {
        val exit = LyricGapMotion.exitStartMs(tenSeconds)
        assertEquals(
            LyricGapMotion.BREATH_MIN,
            LyricGapMotion.scale(exit - 1L, tenSeconds),
            2e-2f,
        )
    }

    @Test fun clusterPopsPastItsBreathingThenVanishes() {
        val exit = LyricGapMotion.exitStartMs(tenSeconds)
        val end = LyricGapMotion.exitEndMs(tenSeconds)
        val peak = exit + ((end - exit) * LyricGapMotion.EXIT_POP_PROGRESS).toLong()
        assertEquals(LyricGapMotion.EXIT_POP_SCALE, LyricGapMotion.scale(peak, tenSeconds), 1e-3f)
        assertEquals(0f, LyricGapMotion.scale(end, tenSeconds), 1e-3f)
        assertEquals(1f, LyricGapMotion.opacity(peak, tenSeconds), 1e-4f)
    }

    @Test fun dotsLightInTurnAcrossTheBreak() {
        val exit = LyricGapMotion.exitStartMs(tenSeconds)
        val share = exit / LyricGapMotion.DOTS
        for (dot in 0 until LyricGapMotion.DOTS) {
            assertEquals(LyricGapMotion.DOT_REST, LyricGapMotion.dotOpacity(dot, 0L, tenSeconds), 1e-4f)
            assertEquals(1f, LyricGapMotion.dotOpacity(dot, (dot + 1L) * share, tenSeconds), 1e-4f)
        }
        // Halfway through: the first is long since lit, the last not yet started.
        val half = exit / 2L
        assertEquals(1f, LyricGapMotion.dotOpacity(0, half, tenSeconds), 1e-3f)
        assertEquals(
            LyricGapMotion.DOT_REST + (1f - LyricGapMotion.DOT_REST) * 0.5f,
            LyricGapMotion.dotOpacity(1, half, tenSeconds),
            1e-3f,
        )
        assertEquals(LyricGapMotion.DOT_REST, LyricGapMotion.dotOpacity(2, half, tenSeconds), 1e-4f)
    }

    /** Still, and carried away by the fade rather than by the pop. */
    @Test fun reduceMotionHoldsTheClusterStill() {
        assertEquals(1f, LyricGapMotion.scale(0L, tenSeconds, reduceMotion = true), 0f)
        assertEquals(1f, LyricGapMotion.scale(5_000L, tenSeconds, reduceMotion = true), 0f)
        assertEquals(1f, LyricGapMotion.scale(exitEndMs(), tenSeconds, reduceMotion = true), 0f)
        assertEquals(1f, LyricGapMotion.opacity(LyricGapMotion.ENTRY_FADE_MS, tenSeconds, reduceMotion = true), 1e-4f)
        assertEquals(1f, LyricGapMotion.opacity(LyricGapMotion.exitStartMs(tenSeconds), tenSeconds, reduceMotion = true), 1e-4f)
        assertEquals(0f, LyricGapMotion.opacity(exitEndMs(), tenSeconds, reduceMotion = true), 1e-4f)
    }

    private fun exitEndMs(): Long = LyricGapMotion.exitEndMs(tenSeconds)
}
