package com.music.bitchord.playback.smart

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioDecoderSampleBufferTest {

    private fun chunk(from: Int, count: Int) = FloatArray(count) { (from + it).toFloat() }

    @Test
    fun aLongRequestedSpanDoesNotReserveItsWholeLengthUpFront() {
        // A ~350 s loop region at 96 kHz used to reserve ~33.8M samples a
        // channel before anything was decoded.
        val buffer = AudioDecoder.SampleBuffer(350.0)
        buffer.add(chunk(0, 1024), 1024, 96_000)
        assertEquals(AudioDecoder.MAX_PRESIZE_SAMPLES, buffer.capacity)
    }

    @Test
    fun aModelWindowIsPresizedExactlyAndNeverGrows() {
        val rate = 96_000
        val buffer = AudioDecoder.SampleBuffer(30.0)
        buffer.add(chunk(0, 960), 960, rate)
        val reserved = buffer.capacity
        assertEquals(32 * rate, reserved)
        var written = 960
        while (written + 960 <= 30 * rate) {
            buffer.add(chunk(written, 960), 960, rate)
            written += 960
        }
        assertEquals(reserved, buffer.capacity)
        assertEquals(written, buffer.toArray().size)
    }

    @Test
    fun decodedDataPastThePresizeGrowsTheBufferAndKeepsEverySample() {
        val buffer = AudioDecoder.SampleBuffer(350.0)
        val step = 4096
        val total = AudioDecoder.MAX_PRESIZE_SAMPLES + 3 * step + 17
        var written = 0
        while (written < total) {
            val count = minOf(step, total - written)
            buffer.add(chunk(written, count), count, 96_000)
            written += count
        }
        assertTrue(buffer.capacity >= total)
        // By half, not to the whole requested span.
        assertTrue(buffer.capacity <= AudioDecoder.MAX_PRESIZE_SAMPLES * 3 / 2 + AudioDecoder.INITIAL_SAMPLES)
        val samples = buffer.toArray()
        assertEquals(total, samples.size)
        assertEquals(0f, samples[0])
        assertEquals((total - 1).toFloat(), samples[total - 1])
        assertEquals(AudioDecoder.MAX_PRESIZE_SAMPLES.toFloat(), samples[AudioDecoder.MAX_PRESIZE_SAMPLES])
    }

    @Test
    fun anUnknownSpanStartsSmallAndStillTakesAnOversizedFirstChunk() {
        val unknown = AudioDecoder.SampleBuffer(Double.NaN)
        unknown.add(chunk(0, 10), 10, 48_000)
        assertEquals(AudioDecoder.INITIAL_SAMPLES, unknown.capacity)

        val big = AudioDecoder.INITIAL_SAMPLES + 5
        val oversized = AudioDecoder.SampleBuffer(Double.NaN)
        oversized.add(chunk(0, big), big, 48_000)
        assertArrayEquals(chunk(0, big), oversized.toArray(), 0f)
    }
}
