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

    /**
     * The record is reordered during the scan and put back before publishing.
     * The scan must have walked the captured order, so the entry stored under
     * that order is a scan of it.
     */
    @Test
    fun `a scan walks the captured track list, not a second read of the record`() = runTest {
        val cache = CollectionListingCache()
        var record = listOf("a", "b")
        val captured = record
        val result = cache.scanAndCache("c", 1, captured, currentIds = { record }) { scanned ->
            record = listOf("b", "a")
            val songs = scanned.map { song(it) }
            record = listOf("a", "b")
            songs
        }
        assertEquals(listOf("a", "b"), result.map { it.videoId })
        assertEquals(listOf("a", "b"), cache.get("c", 1, listOf("a", "b"))!!.map { it.videoId })
    }

    @Test
    fun `a collection with no record scans nothing`() = runTest {
        var scanned = false
        val result = CollectionListingCache().scanAndCache("c", 1, null, currentIds = { null }) { scanned = true; emptyList() }
        assertTrue(result.isEmpty())
        assertFalse(scanned)
    }

    /**
     * First Liked Music fill: "gone" was read as on disk, then deleted during
     * the playlist request. It must stay out of the saved collection, so the
     * next pass, which sees it missing from disk, fetches it.
     */
    @Test
    fun `a first fill leaves a track deleted during the request out, and the next pass fetches it`() = runTest {
        val remote = listOf(song("new"), song("kept"), song("gone"))
        val onDiskThen = setOf("kept", "gone")
        val missing = missingFromPlaylist(remote, onDiskThen, deletedByHand = emptySet())
        val candidates = onDiskNotRecorded(remote, onDiskThen, emptySet(), emptySet())
        val unrecorded = stillOnDisk(candidates) { it == "kept" }
        val vanished = candidates.map { it.videoId }.toSet() - unrecorded.map { it.videoId }.toSet()

        val saved = filedThisPass(firstFill = true, remote, missing, unrecorded, vanished).map { it.videoId }
        assertEquals(listOf("new", "kept"), saved)

        val nextPass = missingFromPlaylist(remote, onDisk = setOf("new", "kept"), deletedByHand = emptySet(), alreadyRequested = saved.toSet())
        assertEquals(listOf("gone"), nextPass.map { it.videoId })
    }

    @Test
    fun `a later pass files what it asked for and what is still on disk`() {
        val filed = filedThisPass(
            firstFill = false,
            remote = listOf(song("a"), song("b"), song("c")),
            missing = listOf(song("a")),
            unrecorded = listOf(song("b")),
            vanished = setOf("c"),
        )
        assertEquals(listOf("a", "b"), filed.map { it.videoId })
    }

    /**
     * The whole first-fill path through to the saved record: what the pass
     * files goes through [recordOrder] and [Downloads.rememberCollection], and
     * the stored collection must leave out the track deleted during the
     * request, so the next pass, reading that record, fetches it.
     */
    @Test
    fun `the saved first-fill collection leaves the vanished track out, and the next pass fetches it`() = runTest {
        val id = "VLPLfirstfill"
        try {
            val remote = listOf(song("new"), song("kept"), song("gone"))
            val onDiskThen = setOf("kept", "gone")
            val missing = missingFromPlaylist(remote, onDiskThen, deletedByHand = emptySet())
            val candidates = onDiskNotRecorded(remote, onDiskThen, emptySet(), emptySet())
            val unrecorded = stillOnDisk(candidates) { it == "kept" }
            val vanished = candidates.map { it.videoId }.toSet() - unrecorded.map { it.videoId }.toSet()

            Downloads.rememberCollection(
                DownloadTarget(id = id, title = "Liked", playlist = true),
                recordOrder(
                    remote = remote,
                    recorded = emptyList(),
                    added = filedThisPass(firstFill = true, remote, missing, unrecorded, vanished),
                    refused = emptySet(),
                ),
            )
            val stored = Downloads.collections.value.getValue(id).videoIds
            assertEquals(listOf("new", "kept"), stored)

            val nextPass = missingFromPlaylist(remote, onDisk = setOf("new", "kept"), deletedByHand = emptySet(), alreadyRequested = stored.toSet())
            assertEquals(listOf("gone"), nextPass.map { it.videoId })
        } finally {
            Downloads.forgetCollection(id)
        }
    }

    /**
     * The sync's own first fill of Liked Music must never write the
     * keep-liked setting: an Off made while it ran would come back On.
     * Only a download the listener asked for turns it on.
     */
    @Test
    fun `the automatic Liked Music fill never writes the keep-liked setting`() {
        val liked = "LM"
        val before = com.music.bitchord.data.settings.AppSettings.downloadLikedSongs.value
        try {
            com.music.bitchord.data.settings.AppSettings.downloadLikedSongs.value = false
            Downloads.rememberCollection(
                DownloadTarget(id = liked, title = "Liked Music", playlist = true),
                listOf(song("a")),
                keepSwitch = false,
                switchOn = { true },
                askedByListener = false,
            )
            assertFalse(com.music.bitchord.data.settings.AppSettings.downloadLikedSongs.value)
        } finally {
            Downloads.forgetCollection(liked)
            com.music.bitchord.data.settings.AppSettings.downloadLikedSongs.value = before
        }
    }
}
