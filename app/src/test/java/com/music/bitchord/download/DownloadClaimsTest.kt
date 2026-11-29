package com.music.bitchord.download

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.settings.AppSettings
import kotlinx.coroutines.Job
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
 * A listener's ask joins a sync pass's queued track even when the Wi-Fi rule
 * now refuses fresh ones, and a worker reports only on its own claim of a track.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class DownloadClaimsTest {

    private val app: Context = ApplicationProvider.getApplicationContext()

    private fun song(id: String) = Song(videoId = id, title = id, artist = "Artist", thumbnailUrl = null)

    private val ids = listOf("dc1", "dc2", "dc3")
    private var wifiOnly = false
    private var metered: Boolean? = null

    @Before
    fun setUp() {
        DownloadSession.clear()
        Downloads.cancelAll(ids)
        // Wi-Fi only on mobile data: every fresh ask not exempt is refused.
        wifiOnly = AppSettings.wifiOnlyDownloads.value
        metered = AppSettings.meteredConnection.value
        AppSettings.wifiOnlyDownloads.value = true
        AppSettings.meteredConnection.value = true
    }

    @After
    fun tearDown() {
        AppSettings.wifiOnlyDownloads.value = wifiOnly
        AppSettings.meteredConnection.value = metered
        Downloads.cancelAll(ids)
        DownloadSession.clear()
    }

    @Test
    fun `a listener's ask the Wi-Fi rule refuses still joins the pass's queued track`() {
        // Admitted exempt from the rule (a cached copy), then no longer exempt.
        Downloads.preferCachedCopy(listOf("dc1"))
        val enqueued = Downloads.enqueueBatch(app, listOf(song("dc1")), from = "Liked Music", automatic = true)
        assertEquals(listOf("dc1"), enqueued.queuedHere)
        Downloads.forgetCachedCopyPreference(listOf("dc1"))
        assertFalse("the rule refuses a fresh ask here", AppSettings.downloadsAllowedNow)

        Downloads.enqueue(app, song("dc1"))
        assertEquals("the queued track is left alone, not refused", DownloadState.Queued, Downloads.active.value["dc1"])

        Downloads.withdraw(enqueued)

        assertTrue("the listener's ask survived the pass's rollback", Downloads.isInFlight("dc1"))
    }

    @Test
    fun `a worker's report touches only its own claim on a track`() {
        Downloads.preferCachedCopy(listOf("dc2"))
        Downloads.enqueue(app, song("dc2"))
        val first = Downloads.takeNextClaim()
        assertEquals("dc2", first?.song?.videoId)
        // Cancelled, asked for again and claimed by another worker before the
        // first worker reports.
        Downloads.cancel("dc2")
        Downloads.preferCachedCopy(listOf("dc2"))
        Downloads.enqueue(app, song("dc2"))
        val second = Downloads.takeNextClaim()
        assertEquals("dc2", second?.song?.videoId)

        val stale = Job()
        Downloads.onRunning("dc2", stale, first!!.number)
        assertTrue("the first worker's late job is stopped", stale.isCancelled)
        Downloads.onIdle("dc2", first.number)
        assertTrue("the replacement's claim is kept", Downloads.isInFlight("dc2"))

        Downloads.onIdle("dc2", second!!.number)
        assertFalse(Downloads.isInFlight("dc2"))
    }

    /**
     * A sync pass's running job is withdrawn and the listener asks for the
     * track again before the job sees its cancellation: the job's cleanup
     * leaves the new ask's row, whether it is still queued or already claimed
     * by another worker.
     */
    @Test
    fun `a cancelled job's cleanup keeps the row of a track asked for again`() {
        Downloads.preferCachedCopy(listOf("dc3"))
        val enqueued = Downloads.enqueueBatch(app, listOf(song("dc3")), from = "Liked Music", automatic = true)
        val running = Downloads.takeNextClaim()
        assertEquals("dc3", running?.song?.videoId)
        Downloads.withdraw(enqueued)
        Downloads.enqueue(app, song("dc3"))
        assertEquals(DownloadState.Queued, Downloads.active.value["dc3"])

        // The withdrawn job's catch, run late.
        Downloads.clearCancelled("dc3", running!!.number)
        assertEquals("the queued ask keeps its row", DownloadState.Queued, Downloads.active.value["dc3"])

        val second = Downloads.takeNextClaim()
        assertEquals("dc3", second?.song?.videoId)
        Downloads.clearCancelled("dc3", running.number)
        assertEquals("the claimed ask keeps its row", DownloadState.Queued, Downloads.active.value["dc3"])
    }

    /** Cancelled with nobody asking again (the drain going away): the job's row goes. */
    @Test
    fun `a cancelled job still holding its claim clears its own row`() {
        Downloads.preferCachedCopy(listOf("dc3"))
        Downloads.enqueue(app, song("dc3"))
        val claim = Downloads.takeNextClaim()
        assertEquals("dc3", claim?.song?.videoId)

        Downloads.clearCancelled("dc3", claim!!.number)

        assertEquals(null, Downloads.active.value["dc3"])
    }
}
