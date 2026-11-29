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
    fun theShortTrackCapLimitsOnlyTheAudibleFadeNotTheCoveredLeadIn() {
        // 40 s incoming, cued at 10 s, silent until 20 s: 10 s of covered lead-in
        // plus the 6 s audible fade. A third of the 20 s heard after the audible
        // start is 6.67 s, so the whole 16 s plays; capping the whole span to a
        // third of what follows the cue (10 s) ended it as the audio began.
        assertEquals(16_000L, FadeSpan.effective(fadeMs = 16_000L, incomingDurationMs = 40_000L, cueMs = 10_000L, coveredLeadInMs = 10_000L))
        // A tighter track still caps the audible part, with the lead-in kept whole.
        assertEquals(10_000L + 3_000L, FadeSpan.effective(fadeMs = 16_000L, incomingDurationMs = 29_000L, cueMs = 10_000L, coveredLeadInMs = 10_000L))
        // No lead-in: the cap is as before.
        assertEquals(2_000L, FadeSpan.effective(fadeMs = 9_000L, incomingDurationMs = 36_000L, cueMs = 30_000L, coveredLeadInMs = 0L))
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
