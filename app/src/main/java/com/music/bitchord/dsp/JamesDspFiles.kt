package com.music.bitchord.dsp

import android.content.Context
import android.net.Uri
import android.util.Log
import java.io.File

/**
 * Filesystem layout for JamesDSP's bundled and imported assets.
 *
 * RootlessJamesDSP installs `Convolver/`, `DDC/` and `Liveprog/` into the app's
 * external files directory and stores paths relative to it.  Auris uses the
 * same layout so a preset archive written by either app resolves its file
 * references in the other.  Absolute paths from an upstream install are still
 * honoured when they happen to exist (shared external storage on the same
 * device); otherwise the basename is looked up in the matching bundled folder.
 */
object JamesDspFiles {
    private const val TAG = "JamesDspFiles"

    const val CONVOLVER = "Convolver"
    const val DDC = "DDC"
    const val LIVEPROG = "Liveprog"
    const val PRESETS = "Presets"

    private val ASSET_DIRS = listOf(CONVOLVER, DDC, LIVEPROG)

    /** Same root RootlessJamesDSP uses for its private assets. */
    fun baseDir(context: Context): File =
        context.getExternalFilesDir(null) ?: File(context.filesDir, "jamesdsp")

    fun categoryDir(context: Context, category: String): File =
        File(baseDir(context), category).apply { mkdirs() }

    fun presetsDir(context: Context): File =
        File(baseDir(context), PRESETS).apply { mkdirs() }

    /**
     * Copies the bundled IRs, DDCs and Liveprog scripts into place.  Existing
     * files are left alone, exactly like upstream's non-forced install, so a
     * user-edited script or imported IR is never overwritten by an app update.
     */
    fun installAssets(context: Context) {
        val root = baseDir(context)
        ASSET_DIRS.forEach { dir ->
            runCatching { copyAssetDir(context, dir, root, force = false) }
                .onFailure { Log.w(TAG, "Could not install assets/$dir", it) }
        }
    }

    private fun copyAssetDir(context: Context, assetPath: String, root: File, force: Boolean) {
        val children = context.assets.list(assetPath) ?: return
        if (children.isEmpty()) {
            copyAssetFile(context, assetPath, File(root, assetPath), force)
            return
        }
        children.forEach { child ->
            copyAssetDir(context, "$assetPath/$child", root, force)
        }
    }

    private fun copyAssetFile(context: Context, assetPath: String, dest: File, force: Boolean) {
        if (dest.isFile && !force) return
        dest.parentFile?.mkdirs()
        context.assets.open(assetPath).use { input ->
            dest.outputStream().use { output -> input.copyTo(output) }
        }
    }

    /**
     * Resolves a stored preference value to a real file.
     *
     * Values written by Auris are relative to [baseDir]; values copied from a
     * RootlessJamesDSP preset are absolute.  A missing absolute path falls back
     * to the bundled directory with the same basename, which is what makes a
     * preset referencing `/storage/emulated/0/Android/data/.../DDC/x.vdc`
     * work on a device where that app is not installed.
     */
    fun resolve(context: Context, path: String): File {
        if (path.isBlank()) return File("")
        val direct = File(path)
        if (direct.isAbsolute) {
            if (direct.isFile) return direct
        } else {
            val relative = File(baseDir(context), path)
            if (relative.isFile) return relative
        }
        val name = direct.name
        if (name.isNotBlank()) {
            ASSET_DIRS.forEach { dir ->
                val candidate = File(categoryDir(context, dir), name)
                if (candidate.isFile) return candidate
            }
        }
        return if (direct.isAbsolute) direct else File(baseDir(context), path)
    }

    /** Stored form of [file]: relative to [baseDir] when possible. */
    fun storedPath(context: Context, file: File): String {
        val root = baseDir(context).absolutePath
        val absolute = file.absolutePath
        return if (absolute.startsWith(root + File.separator)) {
            absolute.substring(root.length + 1)
        } else {
            absolute
        }
    }

    /**
     * Copies a document picked through SAF into [category], keeping the picked
     * display name and disambiguating a collision rather than overwriting an
     * existing IR or script.
     */
    fun importUri(context: Context, uri: Uri, category: String): File? {
        val name = displayName(context, uri) ?: "imported"
        val safeName = name.substringAfterLast('/').substringAfterLast('\\')
            .ifBlank { "imported" }
        var target = File(categoryDir(context, category), safeName)
        var suffix = 1
        while (target.exists()) {
            val stem = safeName.substringBeforeLast('.', safeName)
            val ext = safeName.substringAfterLast('.', "")
            val candidate = if (ext.isEmpty()) "${stem}_${suffix}" else "${stem}_${suffix}.$ext"
            target = File(categoryDir(context, category), candidate)
            suffix++
        }
        return runCatching {
            context.contentResolver.openInputStream(uri)?.use { input ->
                target.outputStream().use { output -> input.copyTo(output) }
            } ?: return null
            target
        }.onFailure { Log.w(TAG, "Could not import $uri into $category", it) }
            .getOrNull()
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
