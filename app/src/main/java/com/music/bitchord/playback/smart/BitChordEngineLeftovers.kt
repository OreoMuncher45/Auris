package com.music.bitchord.playback.smart

import android.content.SharedPreferences
import java.io.File

/**
 * Clears what BitChord's AutoMix engine left on an install that ran a build
 * with it. Auris went back to its own engine, which reads none of it:
 * - the engine's beat model (`beat_this_final0_q8.onnx`, about 23 MB) and the
 *   download's `.part` and `.sha256` files beside either model. The vocal
 *   model's own file stays: it is byte for byte the one Auris unpacks.
 * - its analysis store under `automix/`, and any `*.retired-*` directory a
 *   retirement of Auris's store left half deleted.
 * - its migration marker, so nothing reads a key with no engine behind it.
 *
 * Auris's own store (`smart_analysis`) and profiles (`automix-profiles`) are
 * left alone. Runs once per install; [run] answers whether it ran now.
 */
internal object BitChordEngineLeftovers {
    /** Set once the leftovers are gone. */
    const val KEY_DONE = "bitchord_automix_leftovers_cleared"

    /** The marker BitChord's engine set once it had retired Auris's store. */
    const val KEY_BITCHORD_MIGRATION = "automix_bitchord_engine_migrated"

    private val MODEL_FILES = listOf("beat_this_final0_q8.onnx")
    private val DOWNLOAD_SIDECARS = listOf(
        "beat_this_final0_q8.onnx.part",
        "beat_this_final0_q8.onnx.sha256",
        "vocals_umxhq_int8.onnx.part",
        "vocals_umxhq_int8.onnx.sha256",
    )
    private const val ANALYSIS_HOME = "automix"
    private const val RETIRED_INFIX = ".retired-"

    /** What [run] deletes under [filesDir], for the test and the log. */
    fun leftoversIn(filesDir: File): List<File> {
        val named = (MODEL_FILES + DOWNLOAD_SIDECARS + ANALYSIS_HOME).map { File(filesDir, it) }
        val retired = filesDir.listFiles { file -> file.isDirectory && RETIRED_INFIX in file.name }.orEmpty()
        return (named + retired).filter { it.exists() }
    }

    /**
     * Deletes the leftovers under [filesDir] and drops the marker. File work,
     * so off the main thread. Marked done only once everything is gone, so a
     * delete that fails is tried again on the next launch.
     */
    fun run(prefs: SharedPreferences, filesDir: File): Boolean {
        if (prefs.getBoolean(KEY_DONE, false)) return false
        leftoversIn(filesDir).forEach { it.deleteRecursively() }
        if (leftoversIn(filesDir).isNotEmpty()) return false
        prefs.edit()
            .remove(KEY_BITCHORD_MIGRATION)
            .putBoolean(KEY_DONE, true)
            .apply()
        return true
    }
}
