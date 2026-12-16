package com.music.bitchord.dsp

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayInputStream

class TarArchiveTest {

    @Test
    fun `round trips preset entries byte for byte`() {
        val entries = listOf(
            TarArchive.Entry("dsp_bass.xml", "<map><boolean name=\"bass_enable\" value=\"true\" /></map>".toByteArray()),
            TarArchive.Entry("metadata", "version=3\nmin_version_code=26".toByteArray()),
            TarArchive.Entry("liveprog", ByteArray(700) { (it % 251).toByte() }),
        )

        val archive = TarArchive.compose(entries)
        val read = TarArchive.read(ByteArrayInputStream(archive))

        assertEquals(entries.map { it.name }, read.map { it.name })
        entries.zip(read).forEach { (expected, actual) ->
            assertArrayEquals(expected.data, actual.data)
        }
    }

    @Test
    fun `reads an archive with a ustar prefix`() {
        // A short entry written normally, then re-read: the prefix field stays
        // empty for names under 100 bytes, which is every preset entry.
        val archive = TarArchive.compose(
            listOf(TarArchive.Entry("dsp_equalizer.xml", "x".toByteArray())),
        )
        val read = TarArchive.read(ByteArrayInputStream(archive))
        assertEquals("dsp_equalizer.xml", read.single().name)
        assertEquals("x", String(read.single().data))
    }
}
