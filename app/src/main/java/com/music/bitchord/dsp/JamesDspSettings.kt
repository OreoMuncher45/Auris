package com.music.bitchord.dsp

import java.util.Locale

/**
 * Immutable snapshot of every JamesDSP control, with RootlessJamesDSP's exact
 * defaults and ranges.
 *
 * The scalar fields mirror the preference keys in the `dsp_*` namespaces; the
 * `ddc`, `liveprog` and `convolver` payloads are resolved ahead of time so the
 * audio thread never touches the filesystem.
 */
data class JamesDspSettings(
    val enabled: Boolean = false,
    val output: OutputControl = OutputControl(),
    val compander: Compander = Compander(),
    val bass: Bass = Bass(),
    val equalizer: MultimodalEqualizer = MultimodalEqualizer(),
    val graphicEq: GraphicEq = GraphicEq(),
    val parametricEq: ParametricEq = ParametricEq(),
    val reverb: Reverb = Reverb(),
    val stereoWide: StereoWide = StereoWide(),
    val crossfeed: Crossfeed = Crossfeed(),
    val tube: VacuumTube = VacuumTube(),
    val ddc: Ddc = Ddc(),
    val liveprog: Liveprog = Liveprog(),
    val convolver: Convolver = Convolver(),
) {
    /** The effective graphic-EQ string, merging PEQ into GraphicEQ like upstream. */
    fun effectiveGraphicEq(): String = JamesDspGraphicEq.merge(graphicEq, parametricEq)

    /**
     * Cached merge of the two arbitrary-response stages.
     *
     * Rendering the PEQ response samples 512 log-spaced points, which is far
     * too much work for the audio thread.  [JamesDspProcessor.update] warms
     * this on the settings thread before publishing the snapshot, so the
     * process path only ever reads the finished string.
     */
    val mergedGraphicEq: String by lazy(LazyThreadSafetyMode.PUBLICATION) {
        effectiveGraphicEq()
    }

    data class OutputControl(
        val limiterThreshold: Float = -0.1f,
        val limiterRelease: Float = 60f,
        val postGain: Float = 0f,
    )

    data class Compander(
        val enabled: Boolean = false,
        val timeConstant: Float = 0.22f,
        val granularity: Int = 0,
        val tfTransform: Int = 0,
        /** 7 frequencies followed by 7 gains, as upstream stores it. */
        val response: String = DEFAULT_RESPONSE,
    )

    data class Bass(
        val enabled: Boolean = false,
        val maxGain: Float = 5f,
    )

    data class MultimodalEqualizer(
        val enabled: Boolean = false,
        val filterType: Int = 0,
        val interpolation: Int = 0,
        /** 15 gains in dB followed by 15 frequencies in Hz. */
        val bands: String = DEFAULT_EQ,
    )

    data class GraphicEq(
        val enabled: Boolean = false,
        val nodes: String = DEFAULT_GEQ,
    )

    data class ParametricEq(
        val enabled: Boolean = false,
        val bands: String = DEFAULT_PEQ,
        val preamp: Float = 0f,
    )

    data class Reverb(
        val enabled: Boolean = false,
        val preset: Int = 15,
    )

    data class StereoWide(
        val enabled: Boolean = false,
        val level: Float = 60f,
    )

    data class Crossfeed(
        val enabled: Boolean = false,
        val mode: Int = 5,
        val customFcut: Int = 700,
        val customFeed: Int = 60,
    )

    data class VacuumTube(
        val enabled: Boolean = false,
        val drive: Float = 2f,
    )

    data class Ddc(
        val enabled: Boolean = false,
        /** Relative to the app's DSP files directory, e.g. `DDC/mh750.vdc`. */
        val path: String = "",
        val contents: String? = null,
    )

    data class Liveprog(
        val enabled: Boolean = false,
        val path: String = "",
        val scriptName: String = "",
        val script: String? = null,
    )

    data class Convolver(
        val enabled: Boolean = false,
        val path: String = "",
        val mode: Int = 0,
        val advanced: String = DEFAULT_CONVOLVER_ADVIMP,
        val impulse: FloatArray? = null,
        val channels: Int = 0,
        val frames: Int = 0,
    ) {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is Convolver) return false
            return enabled == other.enabled &&
                path == other.path &&
                mode == other.mode &&
                advanced == other.advanced &&
                channels == other.channels &&
                frames == other.frames &&
                (impulse?.contentEquals(other.impulse ?: FloatArray(0)) ?: (other.impulse == null))
        }

        override fun hashCode(): Int {
            var result = enabled.hashCode()
            result = 31 * result + path.hashCode()
            result = 31 * result + mode
            result = 31 * result + advanced.hashCode()
            result = 31 * result + channels
            result = 31 * result + frames
            result = 31 * result + (impulse?.contentHashCode() ?: 0)
            return result
        }
    }

    companion object {
        const val DEFAULT_CONVOLVER_ADVIMP = "-80;-100;0;0;0;0"
        const val DEFAULT_GEQ = "GraphicEQ: "
        const val DEFAULT_GEQ_INTERNAL = "GraphicEQ: 0.0 0.0;"
        const val DEFAULT_PEQ = "PEQ: "
        const val DEFAULT_RESPONSE = "95.0;200.0;400.0;800.0;1600.0;3400.0;7500.0;0;0;0;0;0;0;0"
        const val DEFAULT_EQ =
            "25.0;40.0;63.0;100.0;160.0;250.0;400.0;630.0;1000.0;1600.0;2500.0;4000.0;6300.0;10000.0;16000.0;0.0;0.0;0.0;0.0;0.0;0.0;0.0;0.0;0.0;0.0;0.0;0.0;0.0;0.0;0.0"

        /** The 15 fixed EQ frequencies, in Hz. */
        val EQ_FREQUENCIES = doubleArrayOf(
            25.0, 40.0, 63.0, 100.0, 160.0, 250.0, 400.0, 630.0,
            1000.0, 1600.0, 2500.0, 4000.0, 6300.0, 10000.0, 16000.0,
        )

        /** Filter types, index = upstream value. */
        val EQ_FILTER_TYPES = listOf(
            "FIR (minimum phase)",
            "IIR 4th order",
            "IIR 6th order",
            "IIR 8th order",
            "IIR 10th order",
            "IIR 12th order",
        )

        val EQ_INTERPOLATIONS = listOf(
            "Chip (fast)",
            "MHA (accurate)",
        )

        /** Upstream's built-in 15-band presets, index = value. */
        val EQ_PRESETS: List<Pair<String, String>> = listOf(
            "Acoustic" to "5.00;4.50;4.00;3.50;1.50;1.00;1.50;1.50;2.00;3.00;3.50;4.00;3.70;3.00;3.00",
            "Bass" to "10.00;8.80;8.50;6.50;2.50;1.50;0;0;0;0;0;0;0;0;0",
            "Beats" to "-5.5;-5.0;-4.5;-4.2;-3.5;-3.0;-1.9;0;0;0;0;0;0;0;0",
            "Classic" to "-0.3;0.3;-3.5;-9.0;-1.0;0.0;1.8;2.1;0.0;0.0;0.0;4.4;9.0;9.0;9.0",
            "Clear" to "3.5;5.5;6.5;9.5;8.0;6.5;3.5;2.5;1.3;5.0;7.0;9.0;10.0;11.0;9.0",
            "Deep" to "12.0;8.0;0.0;-6.7;-12.0;-9.0;-3.5;-3.5;-6.1;0.0;-3.0;-5.0;0.0;1.2;3.0",
            "Dubstep" to "12.0;10.0;0.5;-1.0;-3.0;-5.0;-5.0;-4.8;-4.5;-2.5;-1.0;0.0;-2.5;-2.5;0.0",
            "Electronic" to "4.0;4.0;3.5;1.0;0.0;-0.5;-2.0;0.0;2.0;0.0;0.0;1.0;3.0;4.0;4.5",
            "Flat" to "0;0;0;0;0;0;0;0;0;0;0;0;0;0;0",
            "Hardstyle" to "6.1;7.0;12.0;6.1;-5.0;-12.0;-2.5;3.0;6.5;0.0;-2.2;-4.5;-6.1;-9.2;-10.0",
            "Hip-hop" to "4.5;4.3;4.0;2.5;1.5;3.0;-1.0;-1.5;-1.5;1.5;0.0;-1.0;0.0;1.5;3.0",
            "Jazz" to "0.0;0.0;0.0;2.0;4.0;5.9;-5.9;-4.5;-2.5;2.5;1.0;-0.8;-0.8;-0.8;-0.8",
            "Metal" to "10.5;10.5;7.5;0.0;2.0;5.5;0.0;0.0;0.0;6.1;0.0;0.0;6.1;10.0;12.0",
            "Movie" to "3.0;3.0;6.1;8.5;9.0;7.0;6.1;6.1;5.0;8.0;3.5;3.5;8.0;10.0;8.0",
            "Pop" to "0.0;0.0;0.0;0.0;0.0;1.3;2.0;2.5;5.0;-1.5;-2.0;-3.0;-3.0;-3.0;-3.0",
            "R&B" to "3.0;3.0;7.0;6.1;4.5;1.5;-1.5;-2.0;-1.5;2.0;2.5;3.0;3.5;3.8;4.0",
            "Rock" to "0.0;0.0;0.0;3.0;3.0;-10.0;-4.0;-1.0;0.8;3.0;3.0;3.0;3.0;3.0;3.0",
            "Vocal" to "-1.5;-2.0;-3.0;-3.0;-0.5;1.5;3.5;3.5;3.5;3.0;2.0;1.5;0.0;0.0;-1.5",
        )

        val REVERB_PRESETS: List<Pair<String, Int>> = listOf(
            "Default" to 0,
            "Small hall 1" to 1,
            "Small hall 2" to 2,
            "Medium hall" to 4,
            "Large hall" to 5,
            "Small room 1" to 7,
            "Small room 2" to 8,
            "Medium room" to 9,
            "Large room" to 11,
            "Plate high" to 15,
            "Plate low" to 16,
            "Long reverb 1" to 17,
            "Long reverb 2" to 18,
        )

        val CROSSFEED_MODES: List<String> = listOf(
            "BS2B Weak",
            "BS2B Strong",
            "Out of head",
            "Surround 1",
            "Surround 2",
            "Joe0Bloggs Realistic surround",
        )

        val COMPANDER_TF_TRANSFORMS: List<String> = listOf(
            "Uniform (Short-time Fourier)",
            "Multiresolution (Continuous wavelet, incomplete dual frame)",
            "Pseudo multiresolution (Undersampling frame)",
            "Pseudo multiresolution (Time domain, zero latency)",
        )

        val COMPANDER_GRANULARITY: List<String> = listOf(
            "Very low", "Low", "Medium", "High", "Extreme",
        )

        /** Default compander frequencies (Hz) and gains (dB). */
        val COMPANDER_FREQUENCIES = doubleArrayOf(95.0, 200.0, 400.0, 800.0, 1600.0, 3400.0, 7500.0)
        val COMPANDER_GAINS = doubleArrayOf(0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0)

        fun parseCompanderResponse(value: String): Pair<DoubleArray, DoubleArray> {
            val parts = value.split(';')
            val freq = DoubleArray(7)
            val gain = DoubleArray(7)
            for (i in 0 until 7) {
                freq[i] = parts.getOrNull(i)?.trim()?.toDoubleOrNull() ?: COMPANDER_FREQUENCIES[i]
                gain[i] = parts.getOrNull(i + 7)?.trim()?.toDoubleOrNull() ?: 0.0
            }
            return freq to gain
        }

        fun formatCompanderResponse(freq: DoubleArray, gain: DoubleArray): String {
            val sb = StringBuilder()
            for (i in 0 until 7) {
                if (i > 0) sb.append(';')
                sb.append(formatNumber(freq[i]))
            }
            for (i in 0 until 7) {
                sb.append(';')
                sb.append(formatNumber(gain[i]))
            }
            return sb.toString()
        }

        /**
         * Splits the stored `eq_bands` value into gains and frequencies.
         *
         * The reference stores the 15 frequency axis values first and the 15
         * gain values second (`DEFAULT_EQ` above is frequencies followed by
         * zeros).  libjamesdsp's `MultimodalEqualizerAxisInterpolation` takes
         * the same order, so both halves are kept exactly as stored.
         */
        fun parseEqBands(value: String): Pair<DoubleArray, DoubleArray> {
            val parts = value.split(';')
            val gains = DoubleArray(15)
            val frequencies = DoubleArray(15)
            for (i in 0 until 15) {
                frequencies[i] = parts.getOrNull(i)?.trim()?.toDoubleOrNull()
                    ?: EQ_FREQUENCIES[i]
                gains[i] = parts.getOrNull(i + 15)?.trim()?.toDoubleOrNull() ?: 0.0
            }
            return gains to frequencies
        }

        fun formatEqBands(gains: DoubleArray, frequencies: DoubleArray): String {
            val sb = StringBuilder()
            for (i in 0 until 15) {
                if (i > 0) sb.append(';')
                sb.append(formatNumber(frequencies[i]))
            }
            for (i in 0 until 15) {
                sb.append(';')
                sb.append(formatNumber(gains[i]))
            }
            return sb.toString()
        }

        fun formatNumber(value: Double): String =
            String.format(Locale.US, "%.2f", value)
    }
}
