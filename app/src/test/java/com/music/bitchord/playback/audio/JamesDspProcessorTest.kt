package com.music.bitchord.playback.audio

import com.music.bitchord.dsp.JamesDspSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.pow

class JamesDspProcessorTest {

    @Test
    fun `immersive audio bypasses tone and space stages but keeps gain`() {
        val processor = JamesDspProcessor()
        processor.configure(48_000, 6)
        processor.update(
            JamesDspSettings(
                enabled = true,
                bass = JamesDspSettings.Bass(enabled = true, maxGain = 15f),
                stereoWide = JamesDspSettings.StereoWide(enabled = true, level = 75f),
                tube = JamesDspSettings.VacuumTube(enabled = true, drive = 12f),
                reverb = JamesDspSettings.Reverb(enabled = true, preset = 3),
                output = JamesDspSettings.OutputControl(postGain = 6f),
            ),
            nextRevision = 1L,
        )

        val block = AudioBlock(channelCount = 6, capacityFrames = 4)
        for (frame in 0 until 4) {
            for (channel in 0 until 6) {
                block.samples[frame * 6 + channel] = if (channel % 2 == 0) 0.25f else -0.25f
            }
        }
        block.reset(4)

        processor.process(block)

        // +6 dB is a factor of 10^(6/20) — 1.99526, not exactly 2. No bass,
        // widening, tube or reverb stage may touch an immersive channel field.
        val gain = 10.0.pow(6.0 / 20.0).toFloat()
        for (frame in 0 until 4) {
            for (channel in 0 until 6) {
                val expected = if (channel % 2 == 0) 0.25f * gain else -0.25f * gain
                assertEquals(expected, block.samples[frame * 6 + channel], 1e-6f)
            }
        }
    }

    @Test
    fun `immersive limiter never exceeds full scale`() {
        val processor = JamesDspProcessor()
        processor.configure(48_000, 6)
        processor.update(
            JamesDspSettings(
                enabled = true,
                output = JamesDspSettings.OutputControl(
                    limiterThreshold = -0.1f,
                    postGain = 15f,
                ),
            ),
            nextRevision = 1L,
        )

        val block = AudioBlock(channelCount = 6, capacityFrames = 2)
        for (index in 0 until block.samples.size) block.samples[index] = 0.9f
        block.reset(2)

        processor.process(block)

        for (index in 0 until block.sampleCount) {
            assertTrue(block.samples[index] <= 1f)
            assertTrue(block.samples[index] >= -1f)
        }
    }

    @Test
    fun `disabled processor leaves the block untouched`() {
        val processor = JamesDspProcessor()
        processor.configure(48_000, 2)
        processor.update(JamesDspSettings(enabled = false), nextRevision = 1L)

        val block = AudioBlock(channelCount = 2, capacityFrames = 8)
        for (index in 0 until block.samples.size) block.samples[index] = index * 0.01f
        block.reset(8)

        processor.process(block)

        for (index in 0 until block.sampleCount) {
            assertEquals(index * 0.01f, block.samples[index], 0f)
        }
    }

    @Test
    fun `enabled processor without a native library passes audio through`() {
        // On a JVM host the .so cannot be loaded; the processor must back off
        // to a passthrough rather than silence the stream.
        val processor = JamesDspProcessor()
        processor.configure(48_000, 2)
        processor.update(
            JamesDspSettings(
                enabled = true,
                bass = JamesDspSettings.Bass(enabled = true, maxGain = 15f),
            ),
            nextRevision = 1L,
        )

        val block = AudioBlock(channelCount = 2, capacityFrames = 8)
        for (index in 0 until block.samples.size) block.samples[index] = index * 0.01f
        block.reset(8)

        processor.process(block)

        for (index in 0 until block.sampleCount) {
            assertEquals(index * 0.01f, block.samples[index], 0f)
        }
    }
}
