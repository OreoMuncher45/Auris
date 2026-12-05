package com.music.bitchord.dsp

import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.util.Locale
import kotlin.math.ln

/**
 * Folds RootlessJamesDSP's two "arbitrary response" stages into the single
 * GraphicEQ string the engine accepts.
 *
 * Upstream keeps a GraphicEQ stage (`geq_nodes`) and a parametric stage
 * (`peq_bands`) as separate switches but applies both through
 * `ArbitraryResponseEqualizer`.  When both are on, the PEQ response is sampled
 * at 512 log-spaced points and the GEQ curve is log-linearly interpolated onto
 * the same points, exactly as RootlessJamesDSP's `setGraphicEqCombined` does.
 */
object JamesDspGraphicEq {
    private val dfMergeFreq = DecimalFormat("0.00", DecimalFormatSymbols.getInstance(Locale.ENGLISH))
    private val dfMergeGain = DecimalFormat("0.000000", DecimalFormatSymbols.getInstance(Locale.ENGLISH))

    fun merge(graphicEq: JamesDspSettings.GraphicEq, parametricEq: JamesDspSettings.ParametricEq): String {
        val bands = ParametricEqBandList().apply { deserialize(parametricEq.bands) }
        val hasPeq = parametricEq.enabled && bands.isNotEmpty()
        val peqResponse = if (hasPeq) BiquadUtils.computeCombinedResponse(bands, numPoints = 512) else null

        if (!graphicEq.enabled && !hasPeq) return ""

        val preampOffset = if (hasPeq) parametricEq.preamp.toDouble() else 0.0

        return when {
            peqResponse != null && graphicEq.enabled && graphicEq.nodes.contains("GraphicEQ:", true) -> {
                val combined = mergeWithPeq(graphicEq.nodes, peqResponse, preampOffset)
                "GraphicEQ: $combined"
            }
            peqResponse != null -> BiquadUtils.toGraphicEqString(peqResponse, preampOffset)
            graphicEq.enabled -> graphicEq.nodes
            else -> ""
        }
    }

    private fun mergeWithPeq(
        geqBands: String,
        peqResponse: List<Pair<Double, Double>>,
        preampOffset: Double,
    ): String {
        val nodes = parseNodes(geqBands)
        val sb = StringBuilder()
        for ((peqFreq, peqGain) in peqResponse) {
            val geqGain = interpolate(nodes, peqFreq)
            sb.append("${dfMergeFreq.format(peqFreq)} ${dfMergeGain.format(peqGain + geqGain + preampOffset)}; ")
        }
        return sb.toString()
    }

    fun parseNodes(value: String): List<Pair<Double, Double>> {
        val nodes = mutableListOf<Pair<Double, Double>>()
        value.replace("GraphicEQ:", "", ignoreCase = true)
            .trim()
            .split(";")
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .forEach { s ->
                val parts = s.split(" ").filter { it.isNotBlank() }
                val freq = parts.getOrNull(0)?.toDoubleOrNull()
                val gain = parts.getOrNull(1)?.toDoubleOrNull()
                if (freq != null && gain != null) nodes.add(Pair(freq, gain))
            }
        nodes.sortBy { it.first }
        return nodes
    }

    fun formatNodes(nodes: List<Pair<Double, Double>>): String {
        val sb = StringBuilder("GraphicEQ: ")
        nodes.sortedBy { it.first }.forEach { (freq, gain) ->
            sb.append("${dfMergeFreq.format(freq)} ${dfMergeGain.format(gain)}; ")
        }
        return sb.toString()
    }

    private fun interpolate(nodes: List<Pair<Double, Double>>, freq: Double): Double {
        if (nodes.isEmpty()) return 0.0
        if (freq <= nodes.first().first) return nodes.first().second
        if (freq >= nodes.last().first) return nodes.last().second
        for (i in 0 until nodes.size - 1) {
            val (f0, g0) = nodes[i]
            val (f1, g1) = nodes[i + 1]
            if (freq in f0..f1) {
                if (f1 <= f0) return g0
                val t = (ln(freq) - ln(f0)) / (ln(f1) - ln(f0))
                return g0 + t * (g1 - g0)
            }
        }
        return 0.0
    }
}
