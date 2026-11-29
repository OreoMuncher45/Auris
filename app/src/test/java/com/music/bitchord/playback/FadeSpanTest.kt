package com.music.bitchord.playback

import androidx.media3.common.C
import org.junit.Assert.assertEquals
import org.junit.Test

class FadeSpanTest {
    @Test
    fun aShortIncomingTrackTightensTheFadeToAThirdOfWhatIsLeft() {
        // 9 s planned, 6 s of incoming audio after its cue: the fade runs 2 s.
        assertEquals(2_000L, FadeSpan.effective(fadeMs = 9_000L, incomingDurationMs = 36_000L, cueMs = 30_000L))
    }

    @Test
    fun anUnknownIncomingDurationLeavesThePlannedSpan() {
        assertEquals(9_000L, FadeSpan.effective(fadeMs = 9_000L, incomingDurationMs = C.TIME_UNSET, cueMs = 0L))
        assertEquals(9_000L, FadeSpan.effective(fadeMs = 9_000L, incomingDurationMs = 0L, cueMs = 0L))
    }

    @Test
    fun aCuePastTheIncomingEndStillLeavesAPositiveSpan() {
        assertEquals(1L, FadeSpan.effective(fadeMs = 9_000L, incomingDurationMs = 10_000L, cueMs = 12_000L))
    }

    @Test
    fun theOverlapDrawnIsTheSpanTheFadeRunsOn() {
        // The fade opens at 171 s (180 s less the 9 s plan) and runs 2 s, not 9.
        val (start, end) = FadeSpan.outgoingOverlap(fadeEndMs = 180_000L, fadeMs = 9_000L, spanMs = 2_000L)
        assertEquals(171.0, start, 1e-9)
        assertEquals(173.0, end, 1e-9)
    }

    @Test
    fun anUntightenedFadeKeepsThePlannedOverlap() {
        val (start, end) = FadeSpan.outgoingOverlap(fadeEndMs = 180_000L, fadeMs = 9_000L, spanMs = 9_000L)
        assertEquals(171.0, start, 1e-9)
        assertEquals(180.0, end, 1e-9)
    }

    @Test
    fun aNearCutIsDrawnAtLeastHalfASecondWide() {
        val (start, end) = FadeSpan.outgoingOverlap(fadeEndMs = 180_000L, fadeMs = 200L, spanMs = 200L)
        assertEquals(179.5, start, 1e-9)
        assertEquals(180.0, end, 1e-9)
    }
}
