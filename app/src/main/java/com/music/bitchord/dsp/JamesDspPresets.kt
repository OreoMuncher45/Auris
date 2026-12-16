package com.music.bitchord.dsp

import android.content.Context
import android.net.Uri
import android.util.Log
import com.music.bitchord.BuildConfig
import org.w3c.dom.Element
import org.xml.sax.InputSource
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import javax.xml.parsers.DocumentBuilderFactory

/**
 * RootlessJamesDSP-compatible preset archives.
 *
 * The format is upstream's exactly: a tar containing the `dsp_*.xml`
 * SharedPreferences files, an optional `liveprog` script and a `metadata`
 * text file (`version=3`, `app_version`, `app_flavor`, `liveprog_included`,
 * `min_version_code=26`).  Importing an archive from the reference app and
 * exporting one back therefore needs no conversion layer.
 */
object JamesDspPresets {
    private const val TAG = "JamesDspPresets"

    const val META_VERSION = "version"
    const val META_APP_VERSION = "app_version"
    const val META_APP_FLAVOR = "app_flavor"
    const val META_LIVEPROG_INCLUDED = "liveprog_included"
    const val META_MIN_VERSION_CODE = "min_version_code"
    const val META_IS_BACKUP = "is_backup"

    const val PRESET_VERSION = "3"
    const val MIN_VERSION_CODE = "26"
    const val FILE_LIVEPROG = "liveprog"
    private const val FILE_METADATA = "metadata"

    data class Loaded(val name: String, val metadata: Map<String, String>)

    fun list(context: Context): List<File> =
        JamesDspFiles.presetsDir(context)
            .listFiles { file -> file.isFile && file.extension.equals("tar", true) }
            ?.sortedBy { it.name.lowercase() }
            ?: emptyList()

    fun file(context: Context, name: String): File =
        File(JamesDspFiles.presetsDir(context), sanitizeName(name))

    // ---- save / export ---------------------------------------------------

    fun save(context: Context, name: String): Boolean {
        val target = file(context, name)
        return runCatching {
            target.parentFile?.mkdirs()
            target.outputStream().use { writeCurrent(context, it) }
            true
        }.onFailure { Log.w(TAG, "Could not save preset '${target.name}'", it) }
            .getOrDefault(false)
    }

    fun exportCurrent(context: Context, output: OutputStream): Boolean =
        runCatching { writeCurrent(context, output) }
            .onFailure { Log.w(TAG, "Could not export preset", it) }
            .isSuccess

    private fun writeCurrent(context: Context, output: OutputStream) {
        val entries = ArrayList<TarArchive.Entry>()
        JamesDspPrefs.DSP_NAMESPACES.forEach { namespace ->
            val prefs = context.getSharedPreferences(namespace, Context.MODE_PRIVATE)
            val xml = serializePrefs(prefs.all)
            entries.add(TarArchive.Entry("$namespace.xml", xml))
        }

        val liveprogIncluded = includeLiveprog(context, entries)
        val metadata = buildString {
            appendLine("$META_VERSION=$PRESET_VERSION")
            appendLine("$META_APP_VERSION=${BuildConfig.VERSION_NAME}")
            appendLine("$META_APP_FLAVOR=${BuildConfig.FLAVOR.ifBlank { "bitchord" }}")
            appendLine("$META_LIVEPROG_INCLUDED=$liveprogIncluded")
            append(META_MIN_VERSION_CODE).append('=').append(MIN_VERSION_CODE)
        }
        entries.add(TarArchive.Entry(FILE_METADATA, metadata.toByteArray(Charsets.UTF_8)))
        TarArchive.write(output, entries)
    }

    private fun includeLiveprog(context: Context, entries: MutableList<TarArchive.Entry>): Boolean {
        val live = context.getSharedPreferences(JamesDspPrefs.PREF_LIVEPROG, Context.MODE_PRIVATE)
        if (!live.getBoolean(JamesDspPrefs.KEY_LIVEPROG_ENABLE, false)) return false
        val path = live.getString(JamesDspPrefs.KEY_LIVEPROG_FILE, "") ?: return false
        val file = JamesDspFiles.resolve(context, path)
        if (!file.isFile) return false
        entries.add(TarArchive.Entry(FILE_LIVEPROG, file.readBytes()))
        return true
    }

    // ---- import / load ---------------------------------------------------

    fun import(context: Context, uri: Uri): Result<Loaded> {
        val name = displayName(context, uri)
            ?: "Imported ${System.currentTimeMillis()}"
        return runCatching {
            val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                ?: error("Could not open preset")
            val loaded = apply(context, bytes, name)
            // Keep a copy in the app's preset list, like importing a document
            // into the reference app does.
            file(context, loaded.name).outputStream().use { it.write(bytes) }
            loaded
        }.onFailure { Log.w(TAG, "Preset import failed", it) }
    }

    fun load(context: Context, file: File): Result<Loaded> = runCatching {
        val bytes = file.readBytes()
        apply(context, bytes, file.nameWithoutExtension)
    }.onFailure { Log.w(TAG, "Preset load failed for '${file.name}'", it) }

    fun apply(context: Context, bytes: ByteArray, name: String): Loaded {
        val entries = TarArchive.read(ByteArrayInputStream(bytes))
        require(entries.isNotEmpty()) { "Preset archive is empty" }

        val metadata = entries.firstOrNull { it.name == FILE_METADATA }
            ?.let { parseMetadata(String(it.data, Charsets.UTF_8)) }
            ?: emptyMap()

        require(metadata[META_IS_BACKUP]?.toBoolean() != true) {
            "This is a backup file, not a preset"
        }
        val minVersion = metadata[META_MIN_VERSION_CODE]?.toIntOrNull() ?: 0
        require(BuildConfig.VERSION_CODE >= minVersion) {
            "Preset requires app version code $minVersion or newer"
        }

        val xmlEntries = entries.filter { isDspXml(it.name) }
        require(xmlEntries.isNotEmpty()) { "Preset contains no DSP settings" }

        // Apply every namespace atomically from the caller's point of view:
        // values are committed before the engine reloads them.
        xmlEntries.forEach { entry ->
            val namespace = entry.name.removeSuffix(".xml")
            if (namespace !in JamesDspPrefs.DSP_NAMESPACES) return@forEach
            writePrefs(context, namespace, parsePrefs(entry.data))
        }

        val liveprog = entries.firstOrNull { it.name == FILE_LIVEPROG }
        if (liveprog != null && metadata[META_LIVEPROG_INCLUDED]?.toBoolean() == true) {
            applyLiveprog(context, liveprog.data)
        }

        remapFilePaths(context)
        JamesDspPrefs.reload(loadPayloads = true)
        return Loaded(sanitizeName(name), metadata)
    }

    private fun applyLiveprog(context: Context, data: ByteArray) {
        val prefs = context.getSharedPreferences(JamesDspPrefs.PREF_LIVEPROG, Context.MODE_PRIVATE)
        val stored = prefs.getString(JamesDspPrefs.KEY_LIVEPROG_FILE, "") ?: ""
        val fileName = stored.substringAfterLast('/').substringAfterLast('\\')
            .ifBlank { "imported.eel" }
        val target = File(JamesDspFiles.categoryDir(context, JamesDspFiles.LIVEPROG), fileName)

        if (target.isFile) {
            // Preset parameters must reach the user's copy of the script, not
            // replace the script itself.  Same merge as upstream.
            runCatching {
                val embedded = EelParser().apply {
                    loadContents(String(data, Charsets.UTF_8), target.nameWithoutExtension)
                }
                val existing = EelParser()
                if (existing.load(target.absolutePath)) {
                    embedded.properties.forEach { existing.manipulateProperty(it) }
                }
            }.onFailure { Log.w(TAG, "Could not merge Liveprog parameters", it) }
        } else {
            target.parentFile?.mkdirs()
            target.writeBytes(data)
        }

        prefs.edit()
            .putString(
                JamesDspPrefs.KEY_LIVEPROG_FILE,
                "${JamesDspFiles.LIVEPROG}/$fileName",
            )
            .commit()
    }

    /**
     * Upstream presets store absolute paths into that install's external
     * files directory.  Rewrite each to the matching bundled file so the
     * preset works on this device, and store it relative to our own root.
     */
    private fun remapFilePaths(context: Context) {
        remapPath(
            context,
            JamesDspPrefs.PREF_DDC,
            JamesDspPrefs.KEY_DDC_FILE,
            JamesDspFiles.DDC,
        )
        remapPath(
            context,
            JamesDspPrefs.PREF_LIVEPROG,
            JamesDspPrefs.KEY_LIVEPROG_FILE,
            JamesDspFiles.LIVEPROG,
        )
        remapPath(
            context,
            JamesDspPrefs.PREF_CONVOLVER,
            JamesDspPrefs.KEY_CONVOLVER_FILE,
            JamesDspFiles.CONVOLVER,
        )
        remapConvolverMapping(context)
    }

    /**
     * The sample-rate mapping is a JSON object of absolute paths from the
     * machine that wrote the preset.  Rewrite each value the same way the
     * primary convolver path is rewritten, so rate-specific IRs still resolve.
     */
    private fun remapConvolverMapping(context: Context) {
        val prefs = context.getSharedPreferences(JamesDspPrefs.PREF_CONVOLVER, Context.MODE_PRIVATE)
        val raw = prefs.getString(JamesDspPrefs.KEY_CONVOLVER_SAMPLE_RATE_FILES, "") ?: return
        if (raw.isBlank()) return
        val json = runCatching { org.json.JSONObject(raw) }.getOrNull() ?: return

        var changed = false
        val keys = json.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val stored = json.optString(key, "")
            if (stored.isBlank()) continue
            val replacement = remapStoredPath(context, stored, JamesDspFiles.CONVOLVER)
            if (replacement != stored) {
                json.put(key, replacement)
                changed = true
            }
        }
        if (changed) {
            prefs.edit()
                .putString(JamesDspPrefs.KEY_CONVOLVER_SAMPLE_RATE_FILES, json.toString())
                .commit()
        }
    }

    private fun remapStoredPath(context: Context, stored: String, category: String): String {
        val resolved = JamesDspFiles.resolve(context, stored)
        if (resolved.isFile) return JamesDspFiles.storedPath(context, resolved)
        val bundled = File(JamesDspFiles.categoryDir(context, category), File(stored).name)
        return if (bundled.isFile) "$category/${bundled.name}" else stored
    }

    private fun remapPath(context: Context, namespace: String, key: String, category: String) {
        val prefs = context.getSharedPreferences(namespace, Context.MODE_PRIVATE)
        val stored = prefs.getString(key, "") ?: return
        if (stored.isBlank()) return

        val replacement = remapStoredPath(context, stored, category)
        if (replacement != stored) {
            prefs.edit().putString(key, replacement).commit()
        }
    }

    // ---- SharedPreferences XML ------------------------------------------

    private fun isDspXml(name: String): Boolean =
        name.startsWith("dsp_") && name.endsWith(".xml") && !name.contains('/')

    private fun parseMetadata(text: String): Map<String, String> =
        text.lineSequence()
            .mapNotNull { line ->
                val index = line.indexOf('=')
                if (index <= 0) null
                else line.substring(0, index).trim() to line.substring(index + 1).trim()
            }
            .toMap()

    internal fun parsePrefs(data: ByteArray): Map<String, Any> {
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = false
            runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
            runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
            runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
        }
        val document = factory.newDocumentBuilder()
            .parse(InputSource(ByteArrayInputStream(data)))
        val map = HashMap<String, Any>()
        val children = document.documentElement.childNodes
        for (i in 0 until children.length) {
            val element = children.item(i) as? Element ?: continue
            val name = element.getAttribute("name")
            if (name.isBlank()) continue
            when (element.tagName) {
                "boolean" -> map[name] = element.getAttribute("value").toBoolean()
                "float" -> element.getAttribute("value").toFloatOrNull()?.let { map[name] = it }
                "int" -> element.getAttribute("value").toIntOrNull()?.let { map[name] = it }
                "long" -> element.getAttribute("value").toLongOrNull()?.let { map[name] = it }
                "string" -> map[name] = element.textContent ?: ""
                "set" -> {
                    val values = HashSet<String>()
                    val items = element.childNodes
                    for (j in 0 until items.length) {
                        val item = items.item(j) as? Element ?: continue
                        if (item.tagName == "string") values.add(item.textContent ?: "")
                    }
                    map[name] = values
                }
            }
        }
        return map
    }

    @Suppress("UNCHECKED_CAST")
    private fun writePrefs(context: Context, namespace: String, values: Map<String, Any>) {
        val prefs = context.getSharedPreferences(namespace, Context.MODE_PRIVATE)
        val editor = prefs.edit().clear()
        values.forEach { (key, value) ->
            when (value) {
                is Boolean -> editor.putBoolean(key, value)
                is Float -> editor.putFloat(key, value)
                is Int -> editor.putInt(key, value)
                is Long -> editor.putLong(key, value)
                is String -> editor.putString(key, value)
                is Set<*> -> editor.putStringSet(key, value.mapNotNull { it as? String }.toSet())
            }
        }
        editor.commit()
    }

    internal fun serializePrefs(values: Map<String, *>): ByteArray {
        val out = ByteArrayOutputStream()
        out.write("<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n".toByteArray())
        out.write("<map>\n".toByteArray())
        values.entries.sortedBy { it.key }.forEach { (key, value) ->
            val name = escapeAttribute(key)
            when (value) {
                is Boolean -> writeLine(out, "    <boolean name=\"$name\" value=\"$value\" />")
                is Float -> writeLine(out, "    <float name=\"$name\" value=\"$value\" />")
                is Int -> writeLine(out, "    <int name=\"$name\" value=\"$value\" />")
                is Long -> writeLine(out, "    <long name=\"$name\" value=\"$value\" />")
                is String -> writeLine(out, "    <string name=\"$name\">${escapeText(value)}</string>")
                is Set<*> -> {
                    writeLine(out, "    <set name=\"$name\">")
                    value.mapNotNull { it as? String }.sorted().forEach {
                        writeLine(out, "        <string>${escapeText(it)}</string>")
                    }
                    writeLine(out, "    </set>")
                }
            }
        }
        out.write("</map>\n".toByteArray())
        return out.toByteArray()
    }

    private fun writeLine(out: OutputStream, line: String) {
        out.write(line.toByteArray(Charsets.UTF_8))
        out.write('\n'.code)
    }

    private fun escapeText(value: String): String = value
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")

    private fun escapeAttribute(value: String): String = escapeText(value)
        .replace("\"", "&quot;")
        .replace("'", "&apos;")

    // ---- helpers ---------------------------------------------------------

    fun sanitizeName(name: String): String {
        val trimmed = name.trim().removeSuffix(".tar").ifBlank { "Preset" }
        return trimmed.replace(Regex("""[\\/:*?"<>|]"""), "_")
    }

    private fun displayName(context: Context, uri: Uri): String? {
        if (uri.scheme == "file") return uri.lastPathSegment
        return runCatching {
            context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                val index = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                if (index >= 0 && cursor.moveToFirst()) cursor.getString(index) else null
            }
        }.getOrNull() ?: uri.lastPathSegment
    }
}
