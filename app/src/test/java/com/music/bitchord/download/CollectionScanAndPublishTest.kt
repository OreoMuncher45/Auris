package com.music.bitchord.download

import com.music.bitchord.data.model.Song
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CollectionScanAndPublishTest {

    private fun song(id: String) = Song(videoId = id, title = id, artist = "Artist", thumbnailUrl = null)

    @Test
    fun `a scan outlived by a record update does not repopulate the cache`() {
        val cache = CollectionListingCache()
        val scanned = listOf("a")
        // The record gained b while the scan of [a] was checking files.
        cache.put("c", 1, scanned, listOf(song("a")), currentIds = { listOf("a", "b") })
        assertNull(cache.get("c", 1, listOf("a", "b")))
    }

    @Test
    fun `a cached listing is read back only for the same files and the same tracks`() {
        val cache = CollectionListingCache()
        val ids = listOf("a", "b")
        cache.put("c", 1, ids, listOf(song("a"), song("b")), currentIds = { ids })
        assertEquals(2, cache.get("c", 1, listOf("a", "b"))!!.size)
        assertNull("files changed", cache.get("c", 2, ids))
        assertNull("record changed", cache.get("c", 1, listOf("a", "b", "x")))
    }

    @Test
    fun `a cancelled download is not published`() {
        val job = Job().apply { cancel() }
        var published = false
        val thrown = runCatching { publishUnlessCancelled(job) { published = true } }.exceptionOrNull()
        assertTrue(thrown is CancellationException)
        assertFalse(published)
    }

    @Test
    fun `an active download is published`() {
        assertEquals("uri", publishUnlessCancelled(Job()) { "uri" })
    }

    @Test
    fun `a track whose file vanished during the request stays unrecorded`() = runTest {
        val candidates = listOf(song("kept"), song("gone"))
        val result = stillOnDisk(candidates) { it == "kept" }
        assertEquals(listOf("kept"), result.map { it.videoId })
    }
}
