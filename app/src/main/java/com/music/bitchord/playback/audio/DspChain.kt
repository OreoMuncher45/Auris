package com.music.bitchord.playback.audio

import android.util.Log
import com.music.bitchord.BuildConfig
import com.music.bitchord.playback.EqualizerProcessor
import com.music.bitchord.playback.LoudnessProcessor
import com.music.bitchord.playback.SpatialAudioProcessor
import com.music.bitchord.playback.TransitionFilterProcessor
import com.music.bitchord.playback.VocalCutProcessor

/**
 * Composite DSP chain executing BitChord's custom audio processors in their canonical sequence:
 *
 * AudioBlock(Float32) -> VocalCutProcessor -> SpatialAudioProcessor -> EqualizerProcessor
 *   -> JamesDspProcessor -> TransitionFilterProcessor -> LoudnessProcessor -> AudioBlock(Float32)
 *
 * Sing's vocal cut runs first: it removes the center the other stages would
 * otherwise widen, equalise and level along with everything else.
 *
 * JamesDSP runs after the equaliser and before the per-track transition and
 * loudness stages. It is a tone/space stage here, not a second output chain:
 * its own limiter protects the boosts it applies, then LoudnessProcessor has
 * the last word on level. It is bypassed entirely when switched off.
 *
 * Operates purely on in-place Float32 audio blocks without intermediate fixed-point quantization,
 * preserving full dynamic range and headroom.
 *
 * Loudness normalization is the last stage, and per sink on purpose: each
 * player levels the track *it* is playing, so the two sides of a crossfade are
 * each levelled for their own song — see [LoudnessProcessor]. Last because its
 * limiter has to see the signal every other stage has finished shaping.
 *
 * ## Staying out of the way
 *
 * Every stage here self-bypasses when its own setting is off, returning before
 * it reads a single sample rather than multiplying through by unity. With every
 * stage idle the block leaves this class byte-identical to how it arrived,
 * which is what lets [PcmBoundary]'s power-of-two scaling round-trip 16- and
 * 24-bit integers unchanged — see `PrecisionAudioSink.publishOutputExactness`.
 * [isBypassed] lets the sink skip the decode-and-re-encode around that
 * byte-identical trip entirely.
 */
class DspChain(
    val sing: VocalCutProcessor = VocalCutProcessor(),
    val spatial: SpatialAudioProcessor = SpatialAudioProcessor(),
    val simAtmos: SimulatedAtmosProcessor = SimulatedAtmosProcessor(),
    val equalizer: EqualizerProcessor = EqualizerProcessor(),
    val jamesDsp: JamesDspProcessor = JamesDspProcessor(),
    val transition: TransitionFilterProcessor = TransitionFilterProcessor(),
    val loudness: LoudnessProcessor = LoudnessProcessor(),
) : FloatAudioProcessor {

    private var currentSampleRate: Int = 0
    private var processCounter: Long = 0L

    override fun configure(sampleRate: Int, channelCount: Int) {
        this.currentSampleRate = sampleRate
        // The convolver is resampled to the stream's rate, so the payload has
        // to be reloaded when the sink starts a different format.
        com.music.bitchord.dsp.JamesDspPrefs.setSampleRate(sampleRate)
        sing.configure(sampleRate, channelCount)
        spatial.configure(sampleRate, channelCount)
        simAtmos.configure(sampleRate, channelCount)
        equalizer.configure(sampleRate, channelCount)
        jamesDsp.configure(sampleRate, channelCount)
        transition.configure(sampleRate, channelCount)
        loudness.configure(sampleRate, channelCount)
    }

    /** A new track has begun gaplessly on this sink; see [LoudnessProcessor.onStreamBoundary]. */
    fun onStreamBoundary() {
        loudness.onStreamBoundary()
    }

    /**
     * Whether [process] would return the block byte-identical, i.e. every stage
     * is idle. Read on the audio thread once per decoder buffer; when true and
     * the input and output encodings already match, the sink hands the decoder's
     * buffer straight to the delegate instead of decoding it to float and
     * encoding it back.
     */
    fun isBypassed(): Boolean =
        currentSampleRate > 0 &&
            sing.level <= 0.001f &&
            !spatial.enabled &&
            !simAtmos.enabled &&
            !equalizer.isEnabled &&
            !jamesDsp.isEnabled &&
            !transition.isEngaged &&
            loudness.isParked()

    override fun process(block: AudioBlock) {
        if (block.frameCount == 0) return

        if (BuildConfig.DEBUG) {
            processCounter++
            if (processCounter == 1L || processCounter % 500L == 0L) {
                try {
                    val count = processCounter
                    val frames = block.frameCount
                    val sr = currentSampleRate
                    val spatialOn = spatial.enabled
                    val eqOn = equalizer.isEnabled
                    val transitionOn = transition.isFiltering
                    Log.d(
                        TAG,
                        "process() #$count frames=$frames sr=$sr " +
                            "sing=${sing.level} spatial=$spatialOn eq=$eqOn transition=$transitionOn",
                    )
                } catch (_: Throwable) {
                }
            }
        }

        sing.process(block)
        val widened = spatial.process(block)
        simAtmos.process(block)
        equalizer.process(block)
        jamesDsp.process(block)
        transition.process(block)
        // The spatial widener's makeup gain does not cover every widened peak,
        // and it leaves those overs for the stages after it to see; the
        // loudness stage's limiter is what catches whatever survives, so it
        // stays engaged for every widened block even when normalization has
        // nothing to do. Taken from the block itself rather than re-reading
        // the switch, which can flip while the stages in between run.
        loudness.holdLimiter = widened || mixing
        loudness.process(block)
    }

    /**
     * Set by the sink for each block of an Automix loop mix: the renderer sums
     * two songs with no peak limit of its own, so the limiter has to stay on
     * for those blocks too. Audio thread only.
     */
    var mixing = false

    @Suppress("DEPRECATION")
    override fun flush() {
        sing.flush()
        simAtmos.flush()
        spatial.flush()
        equalizer.flush()
        jamesDsp.flush()
        transition.flush()
        loudness.flush()
    }

    override fun reset() {
        processCounter = 0L
        sing.reset()
        spatial.reset()
        simAtmos.reset()
        equalizer.reset()
        jamesDsp.reset()
        transition.reset()
        loudness.reset()
    }

    companion object {
        private const val TAG = "DspChain"
    }
}
