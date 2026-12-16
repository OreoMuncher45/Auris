package com.music.bitchord.dsp

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class JamesDspSettingsTest {

    /**
     * `eq_bands` stores the 15 frequency-axis values first and the 15 gains
     * second, which is also the order libjamesdsp's
     * `MultimodalEqualizerAxisInterpolation` reads them in. Reading the halves
     * backwards would put every slider on the wrong band.
     */
    @Test
    fun `default eq bands parse frequencies first and gains second`() {
        val (gains, frequencies) = JamesDspSettings.parseEqBands(JamesDspSettings.DEFAULT_EQ)

        assertArrayEquals(JamesDspSettings.EQ_FREQUENCIES, frequencies, 0.0001)
        assertArrayEquals(DoubleArray(15) { 0.0 }, gains, 0.0001)
    }

    @Test
    fun `eq bands round trip without swapping the halves`() {
        val gains = DoubleArray(15) { index -> index - 7.0 }
        val frequencies = JamesDspSettings.EQ_FREQUENCIES
        val encoded = JamesDspSettings.formatEqBands(gains, frequencies)
        val (decodedGains, decodedFrequencies) = JamesDspSettings.parseEqBands(encoded)

        assertArrayEquals(frequencies, decodedFrequencies, 0.0001)
        assertArrayEquals(gains, decodedGains, 0.0001)
        // The axis is still written first.
        assertEquals("25.00", encoded.substringBefore(';'))
    }

    @Test
    fun `applying a preset keeps the built-in frequency axis`() {
        val preset = JamesDspSettings.EQ_PRESETS.first { it.first == "Bass" }.second
        val presetGains = preset.split(';').map { it.toDouble() }.toDoubleArray()
        val frequencies = JamesDspSettings.EQ_FREQUENCIES

        val encoded = JamesDspSettings.formatEqBands(presetGains, frequencies)
        val (gains, decodedFrequencies) = JamesDspSettings.parseEqBands(encoded)

        assertArrayEquals(frequencies, decodedFrequencies, 0.0001)
        assertArrayEquals(presetGains, gains, 0.0001)
    }

    @Test
    fun `compander response stores frequencies first and gains second`() {
        val (frequencies, gains) = JamesDspSettings.parseCompanderResponse(
            JamesDspSettings.DEFAULT_RESPONSE,
        )

        assertArrayEquals(JamesDspSettings.COMPANDER_FREQUENCIES, frequencies, 0.0001)
        assertArrayEquals(DoubleArray(7) { 0.0 }, gains, 0.0001)
    }
}