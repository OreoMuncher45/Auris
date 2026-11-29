package com.music.bitchord.playback

import androidx.media3.common.C
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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
    fun theArmedOutgoingFilterWaitsForTheAudibleFade() {
        // A 16 s plan to 180 s with 10 s covered: the audible fade is 174..180 s.
        val (audible, _) = FadeSpan.audible(fadeMs = 16_000L, cueMs = 10_000L, coveredLeadInMs = 10_000L)
        // Armed at 165 s, inside the lead-in, with a 500 ms sink lead: no filter yet.
        assertTrue(FadeSpan.armedOutgoingAt(165_000L, 500L, 180_000L, audible) <= 0f)
        // Measured from the planned 164 s start, it was already a sixteenth in.
        assertTrue(FadeSpan.armedOutgoingAt(165_000L, 500L, 180_000L, 16_000L) > 0f)
        // The lead's half second before the audible start is where it begins to move.
        assertEquals(0f, FadeSpan.armedOutgoingAt(173_500L, 500L, 180_000L, audible), 1e-6f)
        assertEquals(0.5f, FadeSpan.armedOutgoingAt(176_500L, 500L, 180_000L, audible), 1e-6f)
        assertEquals(0f, FadeSpan.armedOutgoingAt(176_500L, 500L, 0L, audible), 0f)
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
