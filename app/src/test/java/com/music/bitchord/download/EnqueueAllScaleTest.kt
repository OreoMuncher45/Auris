package com.music.bitchord.download

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.music.bitchord.data.model.Song
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A large first fill through the real [Downloads.enqueueAll]: what a
 * 2,000-song Liked Music pass hands the queue in one call. Prints how long the
 * call took (`ENQUEUE_2000_MS=`) for before/after comparisons; the time bound
 * is loose on purpose, and the assertions are about what was queued.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class EnqueueAllScaleTest {

    private val app: Context = ApplicationProvider.getApplicationContext()

    private val count = 2_000
    private val ids = (0 until count).map { "scale-%04d".format(it) }
    private val songs = ids.map { Song(videoId = it, title = it, artist = "Artist", thumbnailUrl = null) }

    @Before
    fun setUp() {
        DownloadSession.clear()
        // Exempt from the Wi-Fi and offline rule, whatever another test left.
        Downloads.preferCachedCopy(ids)
    }

    @After
    fun tearDown() {
        // In one go first, so the per-track cancels below have nothing to copy.
        Downloads.withdraw(ids)
        // Also drops each id's cache-copy exemption.
        ids.forEach(Downloads::cancel)
        DownloadSession.clear()
    }

    @Test
    fun `a 2,000-track first fill is queued once each, in order`() {
        // A few repeats, as a playlist can name a track twice: queued once.
        val asked = songs + songs.take(10)

        val start = System.nanoTime()
        val admitted = Downloads.enqueueAll(app, asked, from = "Liked Music", automatic = true)
        val elapsedMs = (System.nanoTime() - start) / 1_000_000
        println("ENQUEUE_2000_MS=$elapsedMs")

        assertEquals(ids.toSet(), admitted)
        ids.forEach { assertTrue("$it is not queued", Downloads.isInFlight(it)) }
        val active = Downloads.active.value
        ids.forEach { assertEquals(DownloadState.Queued, active[it]) }

        val rows = DownloadSession.state.value.items.filter { it.videoId.startsWith("scale-") }
        assertEquals("one row per track, in the order asked", ids, rows.map { it.videoId })
        assertTrue("rows are numbered in ask order", rows.zipWithNext().all { (a, b) -> a.sequence < b.sequence })
        assertTrue(rows.all { it.progress == DownloadProgress.Queued && it.from == "Liked Music" })

        // Loose: only an outright hang or a pathological regression fails this.
        assertTrue("enqueueAll took ${elapsedMs}ms", elapsedMs < 60_000)
    }
}
