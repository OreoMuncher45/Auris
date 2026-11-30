package com.music.bitchord.ui.screens

import com.music.bitchord.playback.smart.AutomixModels
import java.io.File
import java.io.RandomAccessFile
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The Delete confirmation names what is on disk now, not the size of the full pair. */
class AutomixModelMbOnDiskTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun sparse(file: File, bytes: Long) = RandomAccessFile(file, "rw").use { it.setLength(bytes) }

    @Test
    fun nothingOnDiskFreesNothing() {
        assertEquals(0, automixModelMbOnDisk(tmp.root))
    }

    @Test
    fun onlyTheVocalModelFreesJustItsSize() {
        sparse(File(tmp.root, AutomixModels.VOCALS.fileName), AutomixModels.VOCALS.bytes)
        assertEquals(9, automixModelMbOnDisk(tmp.root))
    }

    @Test
    fun theWholePairFreesBoth() {
        sparse(File(tmp.root, AutomixModels.VOCALS.fileName), AutomixModels.VOCALS.bytes)
        sparse(File(tmp.root, AutomixModels.BEAT.fileName), AutomixModels.BEAT.bytes)
        assertEquals(32, automixModelMbOnDisk(tmp.root))
    }

    @Test
    fun aSliverStillShowsOneMegabyte() {
        sparse(File(tmp.root, "${AutomixModels.BEAT.fileName}.part"), 1_000)
        assertEquals(1, automixModelMbOnDisk(tmp.root))
    }

    @Test
    fun aPartialDownloadCounts() {
        sparse(File(tmp.root, "${AutomixModels.BEAT.fileName}.part"), 5_000_000)
        assertEquals(5, automixModelMbOnDisk(tmp.root))
    }
}
