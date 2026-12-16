package com.music.bitchord.dsp

import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Biquad coefficient computation based on the Robert Bristow-Johnson Audio EQ
 * Cookbook, ported from RootlessJamesDSP.  Used only to render the parametric
 * EQ curve and to fold PEQ bands into the GraphicEQ string the engine consumes.
 */
object BiquadUtils {

    data class BiquadCoefficients(
        val b0: Double,
        val b1: Double,
        val b2: Double,
        val a0: Double,
        val a1: Double,
        val a2: Double,
    )

    fun computeCoefficients(
        frequency: Double,
        gain: Double,
        q: Double,
        filterType: ParametricEqFilterType,
        sampleRate: Double = 48000.0,
    ): BiquadCoefficients {
        val a = 10.0.pow(gain / 40.0)
        val omega = 2.0 * PI * frequency / sampleRate
        val sinOmega = sin(omega)
        val cosOmega = cos(omega)

        return when (filterType) {
            ParametricEqFilterType.PEAKING -> {
                val alpha = sinOmega / (2.0 * q)
                BiquadCoefficients(
                    b0 = 1.0 + alpha * a,
                    b1 = -2.0 * cosOmega,
                    b2 = 1.0 - alpha * a,
                    a0 = 1.0 + alpha / a,
                    a1 = -2.0 * cosOmega,
                    a2 = 1.0 - alpha / a,
                )
            }
            ParametricEqFilterType.LOW_SHELF -> {
                val alpha = sinOmega / (2.0 * q)
                val sqrtA = sqrt(a)
                val twoSqrtAAlpha = 2.0 * sqrtA * alpha
                BiquadCoefficients(
                    b0 = a * ((a + 1.0) - (a - 1.0) * cosOmega + twoSqrtAAlpha),
                    b1 = 2.0 * a * ((a - 1.0) - (a + 1.0) * cosOmega),
                    b2 = a * ((a + 1.0) - (a - 1.0) * cosOmega - twoSqrtAAlpha),
                    a0 = (a + 1.0) + (a - 1.0) * cosOmega + twoSqrtAAlpha,
                    a1 = -2.0 * ((a - 1.0) + (a + 1.0) * cosOmega),
                    a2 = (a + 1.0) + (a - 1.0) * cosOmega - twoSqrtAAlpha,
                )
            }
            ParametricEqFilterType.HIGH_SHELF -> {
                val alpha = sinOmega / (2.0 * q)
                val sqrtA = sqrt(a)
                val twoSqrtAAlpha = 2.0 * sqrtA * alpha
                BiquadCoefficients(
                    b0 = a * ((a + 1.0) + (a - 1.0) * cosOmega + twoSqrtAAlpha),
                    b1 = -2.0 * a * ((a - 1.0) + (a + 1.0) * cosOmega),
                    b2 = a * ((a + 1.0) + (a - 1.0) * cosOmega - twoSqrtAAlpha),
                    a0 = (a + 1.0) - (a - 1.0) * cosOmega + twoSqrtAAlpha,
                    a1 = 2.0 * ((a - 1.0) - (a + 1.0) * cosOmega),
                    a2 = (a + 1.0) - (a - 1.0) * cosOmega - twoSqrtAAlpha,
                )
            }
        }
    }

    fun magnitudeResponse(
        coeffs: BiquadCoefficients,
        frequency: Double,
        sampleRate: Double = 48000.0,
    ): Double {
        val omega = 2.0 * PI * frequency / sampleRate
        val cosW = cos(omega)
        val cos2W = cos(2.0 * omega)
        val sinW = sin(omega)
        val sin2W = sin(2.0 * omega)

        val numReal = coeffs.b0 + coeffs.b1 * cosW + coeffs.b2 * cos2W
        val numImag = -(coeffs.b1 * sinW + coeffs.b2 * sin2W)
        val denReal = coeffs.a0 + coeffs.a1 * cosW + coeffs.a2 * cos2W
        val denImag = -(coeffs.a1 * sinW + coeffs.a2 * sin2W)

        val numMagSq = numReal * numReal + numImag * numImag
        val denMagSq = denReal * denReal + denImag * denImag
        return if (denMagSq > 0.0) 10.0 * log10(numMagSq / denMagSq) else 0.0
    }

    fun computeCombinedResponse(
        bands: List<ParametricEqBand>,
        numPoints: Int = 512,
        minFreq: Double = 20.0,
        maxFreq: Double = 20000.0,
        sampleRate: Double = 48000.0,
    ): List<Pair<Double, Double>> {
        if (bands.isEmpty()) return emptyList()
        val logMin = ln(minFreq)
        val logMax = ln(maxFreq)
        val result = ArrayList<Pair<Double, Double>>(numPoints)
        val allCoeffs = bands.map {
            computeCoefficients(it.frequency, it.gain, it.q, it.filterType, sampleRate)
        }
        for (i in 0 until numPoints) {
            val t = i.toDouble() / (numPoints - 1).toDouble()
            val freq = exp(logMin + t * (logMax - logMin))
            var totalGain = 0.0
            for (coeffs in allCoeffs) totalGain += magnitudeResponse(coeffs, freq, sampleRate)
            result.add(Pair(freq, totalGain))
        }
        return result
    }

    private val dfFreq = DecimalFormat("0.00", DecimalFormatSymbols.getInstance(Locale.ENGLISH))
    private val dfGain = DecimalFormat("0.000000", DecimalFormatSymbols.getInstance(Locale.ENGLISH))

    fun toGraphicEqString(response: List<Pair<Double, Double>>, preampOffset: Double = 0.0): String {
        val sb = StringBuilder("GraphicEQ: ")
        for ((freq, gain) in response) {
            sb.append("${dfFreq.format(freq)} ${dfGain.format(gain + preampOffset)}; ")
        }
        return sb.toString()
    }
}
