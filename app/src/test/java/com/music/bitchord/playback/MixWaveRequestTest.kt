package com.music.bitchord.playback

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MixWaveRequestTest {
    private val pad = 3.0

    private fun request(
        pair: String = "a->b",
        outFrom: Double = 150.0,
        outTo: Double = 190.0,
        inFrom: Double = 0.0,
        inTo: Double = 40.0,
        decodeOut: Boolean = true,
        decodeIn: Boolean = true,
    ) = MixWaveRequest(pair, outFrom, outTo, inFrom, inTo, decodeOut, decodeIn)

    @Test
    fun theSameWindowsKeepTheDecodeGoing() {
        assertTrue(request().serves(request(), pad))
    }

    @Test
    fun aPlanNudgedWithinThePadKeepsTheDecodeGoing() {
        assertTrue(request().serves(request(outFrom = 152.0, outTo = 192.0, inFrom = 1.0, inTo = 41.0), pad))
    }

    @Test
    fun aSamePairReplanPastTheWindowRestartsTheDecode() {
        // The same two tracks, re-planned 20 s earlier: the old window's wave would be the wrong stretch.
        assertFalse(request().serves(request(outFrom = 130.0, outTo = 170.0), pad))
        assertFalse(request().serves(request(inFrom = 10.0, inTo = 60.0), pad))
    }

    @Test
    fun anotherPairRestartsTheDecode() {
        assertFalse(request().serves(request(pair = "a->c"), pad))
    }

    @Test
    fun aDeckTheDecodeSkipsIsNotServedByIt() {
        assertFalse(request(decodeOut = false).serves(request(), pad))
        assertFalse(request(decodeIn = false).serves(request(), pad))
    }

    @Test
    fun aDeckNoLongerWantedDoesNotHoldTheDecodeBack() {
        // The outgoing wave is in and still covers; only the incoming one is wanted.
        assertTrue(request().serves(request(outFrom = 0.0, outTo = 1.0, decodeOut = false), pad))
    }
}
