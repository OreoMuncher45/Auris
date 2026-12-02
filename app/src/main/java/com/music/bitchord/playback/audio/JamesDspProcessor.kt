package com.music.bitchord.playback.audio

import android.util.Log
import com.music.bitchord.dsp.JamesDspSettings
import com.music.bitchord.dsp.NoopJamesDspCallbacks
import kotlin.math.abs
import kotlin.math.pow

/**
 * Runs the full JamesDSP engine inside BitChord's Float32 DSP chain.
 *
 * The engine is the upstream libjamesdsp build, driven through the same JNI
 * surface RootlessJamesDSP uses, and fed the same [JamesDspSettings] values
 * that app stores in its `dsp_*` preferences.  Nothing is approximated: every
 * module the reference exposes is applied here, in the reference order.
 *
 * ## Fixed internal block
 *
 * libjamesdsp re-plans its convolver whenever the block size changes
 * (`pfloat32Multiplexed` calls `JamesDSPRefreshConvolutions` on every size
 * change).  Media3 hands over buffers whose size varies with the codec and the
 * track, so processing those directly would rebuild the convolution partitions
 * repeatedly and produce audible seams.  Input is therefore accumulated into
 * fixed [BLOCK_FRAMES] chunks and output is drained from a FIFO.  The FIFO adds
 * at most one block of latency (2.7 ms at 48 kHz), constant for the life of the
 * stream.
 *
 * ## Update discipline
 *
 * The settings side publishes an immutable snapshot plus a revision counter.
 * The audio thread picks a snapshot up at a block boundary and applies only the
 * modules whose value actually changed, so dragging one slider does not reload
 * the convolver or recompile a Liveprog script.
 */
class JamesDspProcessor : FloatAudioProcessor {
    @Volatile
    private var settings: JamesDspSettings = JamesDspSettings()

    @Volatile
    private var revision: Long = 0L

    /** Whether the engine is switched on; [DspChain] stays out of the way when it is not. */
    val isEnabled: Boolean
        get() = settings.enabled

    private var appliedSettings: JamesDspSettings? = null
    private var appliedRevision: Long = -1L

    private var sampleRate: Int = 0
    private var channelCount: Int = 0
    private var engine: Long = 0L
    private var failed: Boolean = false

    // Interleaved stereo scratch for the fixed-size engine call.
    private var blockIn: FloatArray = FloatArray(BLOCK_FRAMES * 2)
    private var blockOut: FloatArray = FloatArray(BLOCK_FRAMES * 2)

    // Input accumulator: [0, inCount) frames waiting for a full block.
    private var inBuffer: FloatArray = FloatArray(0)
    private var inCount: Int = 0

    // Output FIFO: [outRead, outCount) frames produced but not yet delivered.
    private var outBuffer: FloatArray = FloatArray(0)
    private var outCount: Int = 0

    /** Published by the settings collector; the audio thread picks it up at a block boundary. */
    fun update(next: JamesDspSettings, nextRevision: Long) {
        // Warm the 512-point PEQ merge off the audio thread.
        next.mergedGraphicEq
        settings = next
        revision = nextRevision
    }

    override fun configure(sampleRate: Int, channelCount: Int) {
        releaseEngine()
        this.sampleRate = sampleRate
        this.channelCount = channelCount
        appliedSettings = null
        appliedRevision = -1L
        inCount = 0
        outCount = 0
        val capacity = maxOf(AudioBlock.DEFAULT_CAPACITY_FRAMES, 4096)
        inBuffer = FloatArray((capacity + BLOCK_FRAMES * 2) * 2)
        outBuffer = FloatArray((capacity + BLOCK_FRAMES * 2) * 2)
    }

    override fun process(block: AudioBlock) {
        val target = settings
        if (!target.enabled) {
            // Free the engine so a reverb/convolver tail cannot survive the
            // switch being turned off and reappear later.
            releaseEngine()
            appliedSettings = null
            appliedRevision = -1L
            inCount = 0
            outCount = 0
            return
        }
        if (block.frameCount <= 0) return
        if (sampleRate <= 0) return

        if (block.channelCount > 2) {
            // The engine is a stereo processor.  Running it over every Atmos
            // channel pair would share one filter/reverb state across an
            // immersive field, so multichannel keeps only the output stage:
            // post-gain and the limiter, both channel independent.
            releaseEngine()
            appliedSettings = null
            applyImmersiveOutput(block, target)
            return
        }

        if (failed) return
        if (engine == 0L && !ensureEngine()) return

        if (appliedSettings !== target || appliedRevision != revision) {
            applySettings(appliedSettings, target)
            appliedSettings = target
            appliedRevision = revision
        }

        if (block.channelCount == 2) {
            processStereo(block)
        } else {
            processMono(block)
        }
    }

    // ---- processing ------------------------------------------------------

    private fun processStereo(block: AudioBlock) {
        val frames = block.frameCount
        ensureInputCapacity(frames)
        System.arraycopy(block.samples, 0, inBuffer, inCount * 2, frames * 2)
        inCount += frames
        runEngine()
        drain(block, channels = 2)
    }

    private fun processMono(block: AudioBlock) {
        val frames = block.frameCount
        ensureInputCapacity(frames)
        var write = inCount * 2
        for (frame in 0 until frames) {
            val sample = block.samples[frame]
            inBuffer[write++] = sample
            inBuffer[write++] = sample
        }
        inCount += frames
        runEngine()
        drain(block, channels = 1)
    }

    /** Processes every complete fixed block currently accumulated. */
    private fun runEngine() {
        if (inCount < BLOCK_FRAMES) return
        ensureOutputCapacity(inCount)
        while (inCount >= BLOCK_FRAMES) {
            JamesDspNative.nativeProcessFloat(
                engine,
                blockIn.also { System.arraycopy(inBuffer, 0, it, 0, BLOCK_FRAMES * 2) },
                blockOut,
                0,
                BLOCK_FRAMES * 2,
            )
            System.arraycopy(blockOut, 0, outBuffer, outCount * 2, BLOCK_FRAMES * 2)
            outCount += BLOCK_FRAMES
            val remaining = inCount - BLOCK_FRAMES
            if (remaining > 0) {
                System.arraycopy(inBuffer, BLOCK_FRAMES * 2, inBuffer, 0, remaining * 2)
            }
            inCount = remaining
        }
    }

    /**
     * Copies exactly [AudioBlock.frameCount] frames back, padding with silence
     * while the first fixed block is still filling.  The padding is the FIFO's
     * constant latency, not a gap in the audio: every later block is delivered
     * from the queue in order.
     */
    private fun drain(block: AudioBlock, channels: Int) {
        val frames = block.frameCount
        val deliverable = minOf(frames, outCount)
        if (channels == 2) {
            if (deliverable > 0) {
                System.arraycopy(outBuffer, 0, block.samples, 0, deliverable * 2)
            }
            if (deliverable < frames) {
                block.samples.fill(0f, deliverable * 2, frames * 2)
            }
        } else {
            var write = 0
            for (frame in 0 until deliverable) {
                block.samples[write++] =
                    (outBuffer[frame * 2] + outBuffer[frame * 2 + 1]) * 0.5f
            }
            if (deliverable < frames) {
                block.samples.fill(0f, deliverable, frames)
            }
        }

        val remaining = outCount - deliverable
        if (remaining > 0) {
            System.arraycopy(outBuffer, deliverable * 2, outBuffer, 0, remaining * 2)
        }
        outCount = remaining
    }

    /**
     * Multichannel output stage: post-gain plus a soft limiter, the only
     * JamesDSP controls that do not depend on a stereo field.
     */
    private fun applyImmersiveOutput(block: AudioBlock, target: JamesDspSettings) {
        val gain = 10.0.pow(target.output.postGain / 20.0).toFloat()
        val threshold = 10.0.pow(target.output.limiterThreshold / 20.0).toFloat()
            .coerceIn(0.01f, 1.0f)
        val headroom = 1.0f - threshold
        val samples = block.samples
        for (index in 0 until block.sampleCount) {
            var sample = samples[index] * gain
            if (!sample.isFinite()) {
                samples[index] = 0f
                continue
            }
            val magnitude = abs(sample)
            if (magnitude > threshold) {
                val over = magnitude - threshold
                val shaped = threshold + headroom * (over / (over + headroom))
                sample = if (sample < 0f) -shaped else shaped
            }
            samples[index] = sample
        }
    }

    // ---- applying settings ----------------------------------------------

    /**
     * Applies only the modules that changed.  Mirrors the order and the exact
     * native calls of RootlessJamesDSP's `JamesDspBaseEngine.syncPreferences`.
     */
    private fun applySettings(old: JamesDspSettings?, next: JamesDspSettings) {
        if (old == null || old.output != next.output) {
            JamesDspNative.nativeSetLimiter(
                engine,
                next.output.limiterThreshold,
                next.output.limiterRelease,
            )
            JamesDspNative.nativeSetPostGain(engine, next.output.postGain)
        }

        if (old == null || old.compander != next.compander) {
            val (freq, gain) = JamesDspSettings.parseCompanderResponse(next.compander.response)
            JamesDspNative.nativeSetCompander(
                engine,
                next.compander.enabled,
                next.compander.timeConstant,
                next.compander.granularity,
                next.compander.tfTransform,
                concat(freq, gain),
            )
        }

        if (old == null || old.bass != next.bass) {
            JamesDspNative.nativeSetBassBoost(
                engine,
                next.bass.enabled,
                next.bass.maxGain,
            )
        }

        if (old == null || old.equalizer != next.equalizer) {
            val (gains, frequencies) = JamesDspSettings.parseEqBands(next.equalizer.bands)
            JamesDspNative.nativeSetMultiEqualizer(
                engine,
                next.equalizer.enabled,
                next.equalizer.filterType,
                next.equalizer.interpolation,
                // libjamesdsp takes the frequency axis first, then the gains.
                concat(frequencies, gains),
            )
        }

        if (old == null || old.graphicEq != next.graphicEq || old.parametricEq != next.parametricEq) {
            val merged = next.mergedGraphicEq
            JamesDspNative.nativeSetGraphicEq(
                engine,
                merged.contains("GraphicEQ:", ignoreCase = true) && merged.length > 12,
                merged,
            )
        }

        if (old == null || old.reverb != next.reverb) {
            JamesDspNative.nativeSetReverb(engine, next.reverb.enabled, next.reverb.preset)
        }

        if (old == null || old.stereoWide != next.stereoWide) {
            JamesDspNative.nativeSetStereoEnhancement(
                engine,
                next.stereoWide.enabled,
                next.stereoWide.level,
            )
        }

        if (old == null || old.crossfeed != next.crossfeed) {
            if (next.crossfeed.mode == CUSTOM_CROSSFEED_MODE) {
                JamesDspNative.nativeSetCrossfeed(
                    engine,
                    next.crossfeed.enabled,
                    CUSTOM_CROSSFEED_MODE,
                    next.crossfeed.customFcut,
                    next.crossfeed.customFeed,
                )
            } else {
                JamesDspNative.nativeSetCrossfeed(
                    engine,
                    next.crossfeed.enabled,
                    next.crossfeed.mode,
                    0,
                    0,
                )
            }
        }

        if (old == null || old.tube != next.tube) {
            JamesDspNative.nativeSetVacuumTube(engine, next.tube.enabled, next.tube.drive)
        }

        if (old == null || old.ddc != next.ddc) {
            JamesDspNative.nativeSetVdc(
                engine,
                next.ddc.enabled && next.ddc.contents != null,
                next.ddc.contents ?: "",
            )
        }

        if (old == null || old.liveprog != next.liveprog) {
            val script = next.liveprog.script
            if (script.isNullOrBlank()) {
                JamesDspNative.nativeSetLiveprog(engine, false, "", "")
            } else {
                JamesDspNative.nativeSetLiveprog(
                    engine,
                    next.liveprog.enabled,
                    next.liveprog.scriptName,
                    script,
                )
            }
        }

        if (old == null || old.convolver != next.convolver) {
            val convolver = next.convolver
            if (convolver.enabled && convolver.impulse != null && convolver.frames > 0) {
                JamesDspNative.nativeSetConvolver(
                    engine,
                    true,
                    convolver.impulse,
                    convolver.channels,
                    convolver.frames,
                )
            } else {
                JamesDspNative.nativeSetConvolver(
                    engine,
                    false,
                    FloatArray(0),
                    0,
                    0,
                )
            }
        }
    }

    private fun concat(first: DoubleArray, second: DoubleArray): DoubleArray {
        val out = DoubleArray(first.size + second.size)
        System.arraycopy(first, 0, out, 0, first.size)
        System.arraycopy(second, 0, out, first.size, second.size)
        return out
    }

    // ---- lifecycle -------------------------------------------------------

    override fun flush() {
        // Drop the frames still queued for the pre-seek position, but keep the
        // engine and its applied settings.  Rebuilding the handle here would
        // reload a DDC table or an impulse response on the audio thread at
        // every seek, which is exactly the gap this processor exists to avoid.
        // The reference keeps its engine running across seeks too.
        inCount = 0
        outCount = 0
        // The bypass path skips process(), so this is where a disabled engine
        // is actually released and its tails cannot come back on re-enable.
        if (!settings.enabled) releaseEngine()
    }

    override fun reset() {
        releaseEngine()
        appliedSettings = null
        appliedRevision = -1L
        failed = false
        sampleRate = 0
        channelCount = 0
        inCount = 0
        outCount = 0
        inBuffer = FloatArray(0)
        outBuffer = FloatArray(0)
    }

    private fun ensureEngine(): Boolean {
        if (failed) return false
        if (!JamesDspNative.available) {
            failed = true
            Log.w(TAG, "DSP enabled but native library is unavailable; bypassing")
            return false
        }
        engine = JamesDspNative.nativeAlloc(NoopJamesDspCallbacks)
        if (engine == 0L) {
            failed = true
            Log.w(TAG, "DSP engine allocation failed; bypassing")
            return false
        }
        JamesDspNative.nativeSetSampleRate(engine, sampleRate.toFloat(), false)
        appliedSettings = null
        appliedRevision = -1L
        return true
    }

    private fun releaseEngine() {
        if (engine != 0L) {
            JamesDspNative.nativeFree(engine)
            engine = 0L
        }
    }

    private fun ensureInputCapacity(frames: Int) {
        val needed = (inCount + frames + BLOCK_FRAMES) * 2
        if (inBuffer.size < needed) {
            inBuffer = inBuffer.copyOf(maxOf(needed, inBuffer.size * 2))
        }
    }

    private fun ensureOutputCapacity(frames: Int) {
        val needed = (outCount + frames + BLOCK_FRAMES * 2) * 2
        if (outBuffer.size < needed) {
            outBuffer = outBuffer.copyOf(maxOf(needed, outBuffer.size * 2))
        }
    }

    private companion object {
        const val TAG = "JamesDspProcessor"

        /**
         * libjamesdsp's own preferred processing block.  Fixed here so the
         * convolver's partition layout is planned once per stream instead of
         * once per decoder buffer size.
         */
        const val BLOCK_FRAMES = 128

        /** Crossfeed mode 99 is the custom fcut/feed pair. */
        const val CUSTOM_CROSSFEED_MODE = 99
    }
}
