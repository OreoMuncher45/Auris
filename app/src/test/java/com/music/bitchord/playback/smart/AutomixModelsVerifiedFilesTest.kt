package com.music.bitchord.playback.smart

import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AutomixModelsVerifiedFilesTest {

    private val dir = Files.createTempDirectory("verified").toFile()
    private var hashes = 0
    private val cache = VerifiedFiles { hashes++; sha256Of(it) }

    @After fun cleanUp() {
        dir.deleteRecursively()
    }

    private fun model(bytes: ByteArray): File = File(dir, "beat.onnx").apply { writeBytes(bytes) }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    @Test
    fun sha256OfMatchesTheReferenceDigest() {
        val bytes = ByteArray(200_000) { (it * 31).toByte() }
        assertEquals(sha256(bytes), sha256Of(model(bytes)))
    }

    @Test
    fun anIntactFileIsHashedOnceAcrossRepeatChecks() {
        val bytes = ByteArray(64) { it.toByte() }
        val file = model(bytes)
        repeat(5) { assertTrue(cache.matches(file, 64, sha256(bytes))) }
        assertEquals(1, hashes)
    }

    @Test
    fun aDamagedFileOfTheRightSizeIsNotPresent() {
        val good = ByteArray(64) { it.toByte() }
        val damaged = good.copyOf().also { it[10] = 0x7f }
        val file = model(damaged)
        assertFalse(cache.matches(file, 64, sha256(good)))
        // The failure is remembered too: no re-read until the file changes.
        assertFalse(cache.matches(file, 64, sha256(good)))
        assertEquals(1, hashes)
    }

    @Test
    fun aChangedFileIsHashedAgain() {
        val good = ByteArray(64) { it.toByte() }
        val file = model(good.copyOf().also { it[0] = 1 })
        assertFalse(cache.matches(file, 64, sha256(good)))
        file.writeBytes(good)
        file.setLastModified(file.lastModified() + 2_000)
        assertTrue(cache.matches(file, 64, sha256(good)))
        assertEquals(2, hashes)
    }

    @Test
    fun theWrongSizeFailsWithoutReadingTheFile() {
        val file = model(ByteArray(8))
        assertFalse(cache.matches(file, 64, "aaaa"))
        assertFalse(cache.matches(File(dir, "missing.onnx"), 64, "aaaa"))
        assertEquals(0, hashes)
    }

    @Test
    fun aRecordedDownloadIsNotReadAgain() {
        val bytes = ByteArray(64) { it.toByte() }
        val file = model(bytes)
        cache.record(file, sha256(bytes))
        assertTrue(cache.matches(file, 64, sha256(bytes)))
        assertEquals(0, hashes)
    }

    @Test
    fun clearForgetsEarlierChecks() {
        val bytes = ByteArray(64) { it.toByte() }
        val file = model(bytes)
        assertTrue(cache.matches(file, 64, sha256(bytes)))
        cache.clear()
        assertTrue(cache.matches(file, 64, sha256(bytes)))
        assertEquals(2, hashes)
    }

    @Test
    fun whatIsKnownNeverReadsTheFile() {
        val bytes = ByteArray(1024) { it.toByte() }
        val file = model(bytes)
        var reads = 0
        val files = VerifiedFiles { reads++; sha256(bytes) }
        // Not checked yet: unknown, and nothing read to find out.
        assertNull(files.known(file, bytes.size.toLong(), sha256(bytes)))
        assertEquals(false, files.known(file, bytes.size + 1L, sha256(bytes)))
        assertEquals(0, reads)
        assertTrue(files.matches(file, bytes.size.toLong(), sha256(bytes)))
        assertEquals(true, files.known(file, bytes.size.toLong(), sha256(bytes)))
        assertEquals(1, reads)
    }
}
