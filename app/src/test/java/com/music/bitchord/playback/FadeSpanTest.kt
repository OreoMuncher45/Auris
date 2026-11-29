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
    fun aCoveredLeadInLeavesTheFadeToItsAudiblePart() {
        // 40 s incoming, cued at 10 s, silent until 20 s: a 16 s plan is 10 s of
        // covered lead-in and the 6 s fade asked for, which starts at 20 s.
        val (fade, from) = FadeSpan.audible(fadeMs = 16_000L, cueMs = 10_000L, coveredLeadInMs = 10_000L)
        assertEquals(6_000L, fade)
        assertEquals(20_000L, from)
        // A third of the 20 s heard after 20 s is 6.67 s, so the whole 6 s plays;
        // capping 16 s from the cue (10 s) ended it as the audio began.
        assertEquals(6_000L, FadeSpan.effective(fade, incomingDurationMs = 40_000L, cueMs = from))
        // A tighter track still caps the audible part: 9 s after 20 s gives 3 s.
        assertEquals(3_000L, FadeSpan.effective(fade, incomingDurationMs = 29_000L, cueMs = from))
    }

    @Test
    fun aSinkLeadReachesIntoTheFadeOnlyPastTheAudibleStart() {
        // 2 s still to go over the lead-in silence with a 300 ms sink lead:
        // the audio being written is silence on the incoming side, nothing fades.
        assertEquals(0f, FadeSpan.leadPastStart(leadMs = 300f, sinceStartMs = -2_000f), 0f)
        // 100 ms before the audible start, 200 ms of that lead is past it.
        assertEquals(200f, FadeSpan.leadPastStart(leadMs = 300f, sinceStartMs = -100f), 1e-3f)
        // Under way, the whole lead counts, as it always has.
        assertEquals(300f, FadeSpan.leadPastStart(leadMs = 300f, sinceStartMs = 0f), 0f)
        assertEquals(300f, FadeSpan.leadPastStart(leadMs = 300f, sinceStartMs = 4_000f), 0f)
    }

    @Test
    fun noLeadInLeavesTheFadeAsPlanned() {
        assertEquals(9_000L to 30_000L, FadeSpan.audible(fadeMs = 9_000L, cueMs = 30_000L, coveredLeadInMs = 0L))
        // A lead-in the whole fade long still leaves a millisecond to fade.
        assertEquals(1L to 15_999L, FadeSpan.audible(fadeMs = 6_000L, cueMs = 10_000L, coveredLeadInMs = 6_000L))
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
