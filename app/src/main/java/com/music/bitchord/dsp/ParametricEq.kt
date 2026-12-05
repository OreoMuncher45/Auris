package com.music.bitchord.dsp

import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.util.Locale

enum class ParametricEqFilterType(val code: Int, val apoLabel: String, val displayLabel: String) {
    PEAKING(0, "PK", "PK"),
    LOW_SHELF(1, "LSC", "LS"),
    HIGH_SHELF(2, "HSC", "HS");

    companion object {
        fun fromCode(code: Int) = entries.firstOrNull { it.code == code } ?: PEAKING
        fun fromApoLabel(label: String) = when (label.uppercase(Locale.US)) {
            "PK" -> PEAKING
            "LSC", "LS" -> LOW_SHELF
            "HSC", "HS" -> HIGH_SHELF
            else -> null
        }
    }
}

/** A parametric EQ band, matching RootlessJamesDSP's model. */
data class ParametricEqBand(
    val frequency: Double,
    val gain: Double,
    val q: Double,
    val filterType: ParametricEqFilterType = ParametricEqFilterType.PEAKING,
)

/** Result of parsing an EqualizerAPO profile. */
data class ApoImportResult(
    val skippedFilters: Int,
    val preampDb: Double,
)

/**
 * Parse/serialize the `PEQ: freq gain q type; ...` string stored in
 * `dsp_parametriceq`.
 */
class ParametricEqBandList : ArrayList<ParametricEqBand>() {
    private val dfFreq = DecimalFormat("0", DecimalFormatSymbols.getInstance(Locale.ENGLISH))
    private val dfGain = DecimalFormat("0", DecimalFormatSymbols.getInstance(Locale.ENGLISH))
    private val dfQ = DecimalFormat("0", DecimalFormatSymbols.getInstance(Locale.ENGLISH))

    init {
        dfFreq.maximumFractionDigits = 2
        dfGain.maximumFractionDigits = 6
        dfQ.maximumFractionDigits = 4
    }

    fun serialize(): String {
        val sb = StringBuilder("PEQ: ")
        for (band in this) {
            sb.append("${dfFreq.format(band.frequency)} ${dfGain.format(band.gain)} ")
            sb.append("${dfQ.format(band.q)} ${band.filterType.code}; ")
        }
        return sb.toString()
    }

    fun deserialize(str: String) {
        clear()
        str.replace("PEQ:", "")
            .replace("\n", " ")
            .split(";")
            .map { it.trim() }
            .filter(String::isNotBlank)
            .forEach { s ->
                val parts = s.split(" ").filter(String::isNotBlank)
                val freq = parts.getOrNull(0)?.toDoubleOrNull()
                val gain = parts.getOrNull(1)?.toDoubleOrNull()
                val q = parts.getOrNull(2)?.toDoubleOrNull()
                val type = parts.getOrNull(3)?.toIntOrNull()
                if (freq != null && gain != null && q != null && type != null) {
                    add(ParametricEqBand(freq, gain, q, ParametricEqFilterType.fromCode(type)))
                }
            }
    }

    fun toApoString(preampDb: Double = 0.0): String {
        val sb = StringBuilder()
        sb.appendLine("Preamp: ${dfGain.format(preampDb)} dB")
        for ((i, band) in withIndex()) {
            sb.appendLine(
                "Filter ${i + 1}: ON ${band.filterType.apoLabel} Fc ${dfFreq.format(band.frequency)} Hz " +
                    "Gain ${dfGain.format(band.gain)} dB Q ${dfQ.format(band.q)}",
            )
        }
        return sb.toString()
    }

    fun fromApoString(text: String): ApoImportResult {
        clear()
        var skipped = 0
        var preampDb = 0.0
        val filterRegex = Regex(
            """Filter\s+\d+:\s+ON\s+(\S+)\s+Fc\s+([\d.]+)\s+Hz\s+Gain\s+([-\d.]+)\s+dB\s+Q\s+([\d.]+)""",
            RegexOption.IGNORE_CASE,
        )
        val preampRegex = Regex("""Preamp:\s*([-\d.]+)\s*dB""", RegexOption.IGNORE_CASE)

        for (line in text.lines()) {
            val trimmed = line.trim()
            if (trimmed.isBlank() || trimmed.startsWith("#")) continue
            if (trimmed.startsWith("Preamp", ignoreCase = true)) {
                preampRegex.find(trimmed)?.groupValues?.get(1)?.toDoubleOrNull()?.let {
                    preampDb = it.coerceIn(-30.0, 0.0)
                }
                continue
            }
            val match = filterRegex.find(trimmed) ?: continue
            val typeStr = match.groupValues[1]
            val freq = match.groupValues[2].toDoubleOrNull() ?: continue
            val gain = match.groupValues[3].toDoubleOrNull() ?: continue
            val q = match.groupValues[4].toDoubleOrNull() ?: continue
            val filterType = ParametricEqFilterType.fromApoLabel(typeStr)
            if (filterType == null) {
                skipped++
                continue
            }
            add(ParametricEqBand(freq, gain, q, filterType))
        }
        return ApoImportResult(skippedFilters = skipped, preampDb = preampDb)
    }
}
