package com.music.bitchord.playback.usb

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DacLevelFallbackTest {
    @Test
    fun aRefusedLevelIsTriedAgainASecondLaterNotOnEveryChunk() {
        val at = DacLevelFallback.retryAt(nowMs = 10_000L)
        assertEquals(11_000L, at)
        assertFalse(DacLevelFallback.mayRetry(at, nowMs = 10_500L))
        assertTrue(DacLevelFallback.mayRetry(at, nowMs = 11_000L))
    }

    @Test
    fun aRefusedLowerLevelIsMadeUpOnTheSamplesUntilItLands() {
        // The DAC is still at -6 dB, the listener asked for -18 dB: 12 dB down on every chunk sent meanwhile.
        assertEquals(0.2512f, DacLevelFallback.pendingAttenuation(targetDb = -18.0, dacAtDb = -6.0), 1e-3f)
    }

    @Test
    fun aRefusedRaiseOrAnUnknownDacLevelNeedsNoAttenuation() {
        assertEquals(1f, DacLevelFallback.pendingAttenuation(targetDb = -6.0, dacAtDb = -18.0), 0f)
        assertEquals(1f, DacLevelFallback.pendingAttenuation(targetDb = -6.0, dacAtDb = null), 0f)
    }

    @Test
    fun aFurtherDecreaseDuringTheRetryIntervalIsTriedAtOnce() {
        // -18 dB refused at 10 s; the listener asks for -30 dB half a second later.
        val at = DacLevelFallback.retryAt(nowMs = 10_000L)
        assertFalse("the same refused level waits out the spacing", DacLevelFallback.mayRetry(at, nowMs = 10_500L, levelChanged = false))
        assertTrue("a new level must not wait behind the old one's deadline", DacLevelFallback.mayRetry(at, nowMs = 10_500L, levelChanged = true))
        // Refused again, the attenuation is the new level's, not the old one's.
        assertEquals(0.0631f, DacLevelFallback.pendingAttenuation(targetDb = -30.0, dacAtDb = -6.0), 1e-3f)
    }

    @Test
    fun aFadeTheDacCanStillTakeLeavesTheSamplesAlone() {
        assertEquals(1f, DacLevelFallback.floorGain(desiredDb = -40.0, floorDb = -60.0), 0f)
    }

    @Test
    fun aFadeBelowTheDacsFloorGoesOnTheSamples() {
        // Listener at the floor already: a 0.5 fade is the whole -6 dB on the samples.
        assertEquals(0.5f, DacLevelFallback.floorGain(desiredDb = -60.0 - 6.0206, floorDb = -60.0), 1e-3f)
        // Partial headroom: 2 dB of the fade on the DAC, the other 4 dB on the samples.
        assertEquals(0.631f, DacLevelFallback.floorGain(desiredDb = -64.0, floorDb = -60.0), 1e-3f)
        // A full fade is silence.
        assertEquals(0f, DacLevelFallback.floorGain(desiredDb = Double.NEGATIVE_INFINITY, floorDb = -60.0), 0f)
    }

    @Test
    fun everyKnobTurnIsCaughtWithNoWriteLanded() {
        // Every write refused: the DAC refused at its own -6 dB.
        var reading = DacLevelFallback.baseAfterReadback(base = -6.0, written = null, reference = -6.0, currentDb = -6.0, epsilonDb = 1.0)
        assertEquals(-6.0, reading.base, 0.0)

        // The listener turns the knob down to -12 dB: the new base and reference.
        reading = DacLevelFallback.baseAfterReadback(reading.base, reading.written, reading.reference, currentDb = -12.0, epsilonDb = 1.0)
        assertEquals(-12.0, reading.base, 0.0)
        assertEquals(-12.0, reading.reference!!, 0.0)

        // And down again to -20 dB: still caught.
        reading = DacLevelFallback.baseAfterReadback(reading.base, reading.written, reading.reference, currentDb = -20.0, epsilonDb = 1.0)
        assertEquals(-20.0, reading.base, 0.0)
        assertEquals(true, reading.knobMoved)

        // A reading within the DAC's resolution is not a turn.
        reading = DacLevelFallback.baseAfterReadback(reading.base, reading.written, reading.reference, currentDb = -20.4, epsilonDb = 1.0)
        assertEquals(-20.0, reading.base, 0.0)
        assertEquals(false, reading.knobMoved)
    }

    @Test
    fun aKnobTurnIsReadAgainstTheLastWriteThatLanded() {
        val reading = DacLevelFallback.baseAfterReadback(base = -6.0, written = -18.0, reference = null, currentDb = -24.0, epsilonDb = 1.0)
        assertEquals(-24.0, reading.base, 0.0)
        assertEquals(null, reading.written)
        assertEquals(-24.0, reading.reference!!, 0.0)
    }
}
