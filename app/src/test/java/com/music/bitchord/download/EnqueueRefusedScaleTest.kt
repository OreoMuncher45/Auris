package com.music.bitchord.download

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.settings.AppSettings
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A large batch through the real [Downloads.enqueueAll] while Download over
 * Wi-Fi only is on and the phone is on mobile data: every track is refused,
 * and each is still owed a row in the manager saying why. Prints how long the
 * call took (`REFUSED_2000_MS=`) for before/after comparisons; the time bound
 * is loose on purpose, and the assertions are about what the listener sees.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class EnqueueRefusedScaleTest {

    private val app: Context = ApplicationProvider.getApplicationContext()

    private val count = 2_000
    private val ids = (0 until count).map { "refused-%04d".format(it) }
    private val songs = ids.map { Song(videoId = it, title = it, artist = "Artist", thumbnailUrl = null) }

    private var wifiOnly = false
    private var metered: Boolean? = null

    @Before
    fun setUp() {
        DownloadSession.clear()
        // Not exempt from the Wi-Fi rule, whatever another test left.
        ids.forEach(Downloads::cancel)
        wifiOnly = AppSettings.wifiOnlyDownloads.value
        metered = AppSettings.meteredConnection.value
        AppSettings.wifiOnlyDownloads.value = true
        AppSettings.meteredConnection.value = true
        assertFalse(AppSettings.downloadsAllowedNow)
    }

    @After
    fun tearDown() {
        AppSettings.wifiOnlyDownloads.value = wifiOnly
        AppSettings.meteredConnection.value = metered
        Downloads.withdraw(ids)
        ids.forEach(Downloads::cancel)
        DownloadSession.clear()
    }

    @Test
    fun `a 2,000-track batch refused under Wi-Fi only fails once each, in order`() {
        // A row already in the manager from an earlier ask: reset, not doubled.
        val earlier = songs[5]
        DownloadSession.queued(earlier, "Earlier")
        val earlierSequence = DownloadSession.state.value.items.single { it.videoId == earlier.videoId }.sequence
        // A few repeats, as a playlist can name a track twice: refused once.
        val asked = songs + songs.take(10)

        val start = System.nanoTime()
        val admitted = Downloads.enqueueAll(app, asked, from = "Liked Music", automatic = true)
        val elapsedMs = (System.nanoTime() - start) / 1_000_000
        println("REFUSED_2000_MS=$elapsedMs")

        assertTrue("nothing is admitted", admitted.isEmpty())
        ids.forEach { assertFalse("$it is queued", Downloads.isInFlight(it)) }

        val active = Downloads.active.value
        val failures = ids.map { id ->
            val state = active[id]
            assertTrue("$id is $state, not failed", state is DownloadState.Failed)
            state as DownloadState.Failed
        }
        assertTrue(failures.all { it.reason == Downloads.WIFI_ONLY_REFUSAL })
        assertEquals("one failure entry per track, in ask order", ids, active.keys.filter { it.startsWith("refused-") })
        assertTrue(
            "each failure is its own, numbered in ask order",
            failures.zipWithNext().all { (a, b) -> a.generation < b.generation },
        )

        val session = DownloadSession.state.value
        val rows = session.items.filter { it.videoId.startsWith("refused-") }
        // The earlier row stays where it was, first; the rest follow in ask order.
        val fresh = ids - earlier.videoId
        assertEquals("one row per track", listOf(earlier.videoId) + fresh, rows.map { it.videoId })
        assertEquals("the earlier row keeps its number", earlierSequence, rows.first().sequence)
        assertTrue("rows are numbered in ask order", rows.zipWithNext().all { (a, b) -> a.sequence < b.sequence })
        assertTrue(rows.all { it.progress == DownloadProgress.Failed(Downloads.WIFI_ONLY_REFUSAL) })
        assertTrue(rows.all { it.from == "Liked Music" })
        assertFalse("nothing is left waiting", session.busy)
        assertTrue("the batch went quiet after its last row", session.settledAt > rows.maxOf { it.sequence })
        assertTrue("the manager still reports it", session.visible)

        // Loose: only an outright hang or a pathological regression fails this.
        assertTrue("enqueueAll took ${elapsedMs}ms", elapsedMs < 60_000)
    }

    @Test
    fun `a mixed batch lists the queued tracks before the refused ones`() {
        val mixed = songs.take(10)
        // Every other track is a cache copy, which the Wi-Fi rule waives.
        val exempt = mixed.filterIndexed { index, _ -> index % 2 == 0 }.map { it.videoId }
        Downloads.preferCachedCopy(exempt)
        val refused = mixed.map { it.videoId } - exempt.toSet()

        val admitted = Downloads.enqueueAll(app, mixed, from = "Album", automatic = true)

        assertEquals(exempt.toSet(), admitted)
        val active = Downloads.active.value
        exempt.forEach { assertEquals(DownloadState.Queued, active[it]) }
        refused.forEach { assertEquals(Downloads.WIFI_ONLY_REFUSAL, (active[it] as DownloadState.Failed).reason) }

        val rows = DownloadSession.state.value.items.filter { it.videoId.startsWith("refused-") }
        assertEquals("queued rows first, then refused, each in ask order", exempt + refused, rows.map { it.videoId })
        assertTrue(rows.zipWithNext().all { (a, b) -> a.sequence < b.sequence })
        assertTrue(rows.take(exempt.size).all { it.progress == DownloadProgress.Queued })
        assertTrue(rows.drop(exempt.size).all { it.progress == DownloadProgress.Failed(Downloads.WIFI_ONLY_REFUSAL) })
        assertTrue("queued tracks keep the batch busy", DownloadSession.state.value.busy)
    }
}
