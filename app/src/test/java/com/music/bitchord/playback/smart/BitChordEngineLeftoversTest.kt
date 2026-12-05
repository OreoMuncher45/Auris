package com.music.bitchord.playback.smart

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files

/** What BitChord's AutoMix engine left goes once; Auris's own files stay. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = Application::class)
class BitChordEngineLeftoversTest {

    private val prefs = ApplicationProvider.getApplicationContext<Application>()
        .getSharedPreferences("leftovers-test", Context.MODE_PRIVATE)
        .also { it.edit().clear().commit() }

    private fun dir(): File = Files.createTempDirectory("files").toFile()

    @Test
    fun clearsTheEngineFilesAndMarkerAndKeepsAuris() {
        val files = dir()
        File(files, "beat_this_final0_q8.onnx").writeText("beat")
        File(files, "vocals_umxhq_int8.onnx.part").writeText("part")
        File(files, "automix/smart_analysis").mkdirs()
        File(files, "automix/smart_analysis/a.json").writeText("{}")
        File(files, "smart_analysis.retired-123").mkdirs()
        // Auris's own: the shared vocal model, the old beat model, its store.
        File(files, "vocals_umxhq_int8.onnx").writeText("vocals")
        File(files, "beat_this_int8.onnx").writeText("beat")
        File(files, "smart_analysis").mkdirs()
        File(files, "automix-profiles").mkdirs()
        prefs.edit().putBoolean(BitChordEngineLeftovers.KEY_BITCHORD_MIGRATION, true).commit()

        assertTrue(BitChordEngineLeftovers.run(prefs, files))

        assertEquals(emptyList<File>(), BitChordEngineLeftovers.leftoversIn(files))
        assertFalse(prefs.contains(BitChordEngineLeftovers.KEY_BITCHORD_MIGRATION))
        listOf("vocals_umxhq_int8.onnx", "beat_this_int8.onnx", "smart_analysis", "automix-profiles")
            .forEach { assertTrue("$it was kept", File(files, it).exists()) }
    }

    @Test
    fun runsOnlyOnce() {
        val files = dir()
        assertTrue(BitChordEngineLeftovers.run(prefs, files))
        File(files, "beat_this_final0_q8.onnx").writeText("beat")
        assertFalse(BitChordEngineLeftovers.run(prefs, files))
        assertTrue(File(files, "beat_this_final0_q8.onnx").exists())
    }
}
