package com.music.bitchord.dsp

import android.util.Log
import java.io.File
import java.util.Locale
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * Reader/writer for the `@param`-style annotations RootlessJamesDSP's bundled
 * Liveprog scripts use.
 *
 * A script declares parameters in comments such as
 * `gain:0<-30,30,0.1>Gain in dB`; the preset stores the script text with those
 * values edited in place.  This parser is a direct port of upstream's
 * `EelParser` so a preset that embeds a script round-trips with the same
 * parameter values.
 */
class EelParser {
    var path: String? = null
        private set
    var fileName: String? = null
        private set
    var contents: String? = null
        private set
    var description: String? = null
        private set
    var tags: List<String> = emptyList()
        private set
    var hasDescription: Boolean = false
        private set
    var properties: MutableList<EelProperty> = ArrayList()
        private set

    val isFileLoaded: Boolean
        get() = path != null

    fun load(path: String, skipProperties: Boolean = false): Boolean {
        if (path.isBlank()) {
            reset()
            return false
        }
        val file = File(path)
        if (!file.isFile) {
            reset()
            return false
        }
        this.path = path
        contents = runCatching { file.readText() }.getOrNull() ?: return false
        fileName = file.nameWithoutExtension
        parse(skipProperties)
        return true
    }

    fun loadContents(contents: String, name: String) {
        reset()
        this.contents = contents
        this.fileName = name
        parse(skipProperties = false)
    }

    fun save(): Boolean {
        val current = contents ?: return false
        val target = path ?: return false
        return runCatching { File(target).writeText(current) }.isSuccess
    }

    private fun reset() {
        path = null
        fileName = null
        contents = null
        description = null
        tags = emptyList()
        hasDescription = false
        properties = ArrayList()
    }

    fun parse(skipProperties: Boolean = false) {
        parseDescription()
        parseTags()
        properties = ArrayList()
        if (skipProperties) return
        val text = contents ?: return
        text.lines().forEach { line ->
            EelProperty.parse(line, text)?.let { properties.add(it) }
        }
    }

    fun findAnnotationLine(name: String): Int {
        val regex = """(?:^|(?<=\n))(?:\s*)(\@[^\s\W]*)""".toRegex()
        var count = 0
        contents?.lines()?.forEach { line ->
            count++
            if (regex.find(line)?.groups?.get(1)?.value == name) return count
        }
        return -1
    }

    fun canLoadDefaults(): Boolean =
        properties.any { it.hasDefault() && !it.isDefault() }

    fun hasDefaults(): Boolean = properties.any { it.hasDefault() }

    fun restoreDefaults(): Boolean {
        properties.forEach { prop ->
            prop.restoreDefaults()
            manipulateProperty(prop)
        }
        return save()
    }

    fun manipulateProperty(prop: EelProperty): Boolean {
        val index = properties.indexOfFirst { it.key == prop.key }
        if (index >= 0) properties[index] = prop else properties.add(prop)
        val current = contents ?: return false
        val result = prop.manipulateProperty(current) ?: return false
        contents = result
        return save()
    }

    private fun parseDescription() {
        if (path == null) return
        val regex = """(?:^|(?<=\n))(?:desc:)([\s\S][^\n]*)""".toRegex()
        val desc = regex.find(contents ?: "")?.groups?.get(1)?.value?.trim()
        hasDescription = desc != null
        description = desc ?: path?.let { File(it).name }
    }

    private fun parseTags() {
        if (path == null) return
        val regex = """(?:^|(?<=\n))(?:[\W/]*tags:)([\s\S][^\n]*)""".toRegex()
        tags = regex.find(contents ?: "")?.groups?.get(1)?.value
            ?.trim()?.split(" ")?.map(String::trim) ?: emptyList()
    }
}

/** One editable parameter in a Liveprog script. */
sealed class EelProperty(
    val key: String,
    val description: String,
) {
    abstract fun hasDefault(): Boolean
    abstract fun isDefault(): Boolean
    abstract fun restoreDefaults()
    abstract fun valueAsString(): String
    abstract fun manipulateProperty(contents: String): String?

    class NumberRange(
        key: String,
        description: String,
        private val default: Float?,
        var value: Float,
        val minimum: Float,
        val maximum: Float,
        val step: Float,
    ) : EelProperty(key, description) {
        init {
            require(minimum < maximum) { "minimum must be below maximum (key=$key)" }
            value = value.coerceIn(minimum, maximum)
        }

        fun handleAsInt(): Boolean = step.toDouble() == floor(step.toDouble())

        override fun hasDefault(): Boolean = default != null

        override fun isDefault(): Boolean {
            val d = default ?: return false
            return kotlin.math.abs(d - value) < 0.001f
        }

        override fun restoreDefaults() {
            default?.let { value = it }
        }

        override fun valueAsString(): String =
            if (handleAsInt()) value.toInt().toString()
            else String.format(Locale.ROOT, "%.2f", value)

        override fun manipulateProperty(contents: String): String? =
            replaceVariable(key, valueAsString(), contents)
    }

    class List(
        key: String,
        description: String,
        private val default: Int?,
        value: Int,
        val minimum: Int,
        val maximum: Int,
        val options: kotlin.collections.List<String>,
    ) : EelProperty(key, description) {
        var value: Int = value.coerceIn(minimum, maximum)

        override fun hasDefault(): Boolean = default != null

        override fun isDefault(): Boolean = default == value

        override fun restoreDefaults() {
            default?.let { value = it }
        }

        override fun valueAsString(): String = value.toString()

        override fun manipulateProperty(contents: String): String? =
            replaceVariable(key, valueAsString(), contents)
    }

    companion object {
        private val numberRegex =
            """(?<var>\w+):(?<def>-?\d+\.?\d*)?<(?<min>-?\d+\.?\d*),(?<max>-?\d+\.?\d*),?(?<step>-?\d+\.?\d*)?>(?<desc>[\s\S][^\n]*)""".toRegex()
        private val listRegex =
            """(?<var>\w+):(?<def>-?\d+\.?\d*)?<(?<min>-?\d+\.?\d*),(?<max>-?\d+\.?\d*),?(?<step>-?\d+\.?\d*)?\{(?<opt>[^}]*)\}>(?<desc>[\s\S][^\n]*)""".toRegex()

        fun parse(line: String, contents: String): EelProperty? {
            parseList(line, contents)?.let { return it }
            return parseNumber(line, contents)
        }

        private fun parseList(line: String, contents: String): EelProperty? {
            val groups = listRegex.find(line)?.groups ?: return null
            val key = groups["var"]?.value ?: return null
            val description = groups["desc"]?.value?.trim() ?: return null
            val minimum = groups["min"]?.value?.toIntOrNull() ?: return null
            val maximum = groups["max"]?.value?.toIntOrNull() ?: return null
            val options = groups["opt"]?.value?.split(',')?.map(String::trim) ?: return null
            val current = findInt(key, contents) ?: return null
            val default = groups["def"]?.value?.toIntOrNull()
            return runCatching {
                List(key, description, default, current, minimum, maximum, options)
            }.onFailure { Log.w(TAG, "Liveprog list property '$key' invalid", it) }.getOrNull()
        }

        private fun parseNumber(line: String, contents: String): EelProperty? {
            val groups = numberRegex.find(line)?.groups ?: return null
            val key = groups["var"]?.value ?: return null
            val description = groups["desc"]?.value?.trim() ?: return null
            val minimum = groups["min"]?.value?.toFloatOrNull() ?: return null
            val maximum = groups["max"]?.value?.toFloatOrNull() ?: return null
            val step = groups["step"]?.value?.toFloatOrNull() ?: 0.1f
            val current = findFloat(key, contents) ?: return null
            val default = groups["def"]?.value?.toFloatOrNull()
            return runCatching {
                NumberRange(key, description, default, current, minimum, maximum, step)
            }.onFailure { Log.w(TAG, "Liveprog number property '$key' invalid", it) }.getOrNull()
        }

        private fun variableRegex(key: String) = """$key\s*=\s*(-?\d+\.?\d*)\s*;""".toRegex()

        fun findFloat(key: String, contents: String): Float? =
            variableRegex(key).find(contents)?.groups?.get(1)?.value?.toFloatOrNull()

        fun findInt(key: String, contents: String): Int? =
            variableRegex(key).find(contents)?.groups?.get(1)?.value?.toIntOrNull()

        fun replaceVariable(key: String, replacement: String, contents: String): String? {
            val match = variableRegex(key).find(contents) ?: return null
            val range = match.groups[1]?.range ?: return null
            return contents.replaceRange(range, replacement)
        }

        private const val TAG = "EelProperty"
    }
}
