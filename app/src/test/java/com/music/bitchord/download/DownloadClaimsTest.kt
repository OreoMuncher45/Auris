package com.music.bitchord.download

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.settings.AppSettings
import android.content.ComponentName
import android.content.ContextWrapper
import android.content.Intent
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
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
        Downloads.beforePrepareForTest = null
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
        Downloads.clearCancelled("dc3", running!!.rowStamp)
        assertEquals("the queued ask keeps its row", DownloadState.Queued, Downloads.active.value["dc3"])

        val second = Downloads.takeNextClaim()
        assertEquals("dc3", second?.song?.videoId)
        Downloads.clearCancelled("dc3", running.rowStamp)
        assertEquals("the claimed ask keeps its row", DownloadState.Queued, Downloads.active.value["dc3"])
    }

    /** Cancelled with nobody asking again (the drain going away): the job's row goes. */
    @Test
    fun `a cancelled job still holding its claim clears its own row`() {
        Downloads.preferCachedCopy(listOf("dc3"))
        Downloads.enqueue(app, song("dc3"))
        val claim = Downloads.takeNextClaim()
        assertEquals("dc3", claim?.song?.videoId)

        Downloads.clearCancelled("dc3", claim!!.rowStamp)

        assertEquals(null, Downloads.active.value["dc3"])
    }

    /** A context whose service start is refused, as for an app with no window. */
    private class StartRefused(base: Context) : ContextWrapper(base) {
        override fun getApplicationContext(): Context = this
        override fun startForegroundService(service: Intent?): ComponentName? =
            throw IllegalStateException("not allowed to start a service")
    }

    /**
     * Through [Downloads.run]: a pass's running job is withdrawn, the listener
     * asks again and that ask's service start fails. The old job then handles
     * its cancellation, and the newer ask's failure must still show.
     */
    @Test
    fun `a cancelled run leaves the failure of a newer ask`() = runBlocking {
        Downloads.preferCachedCopy(listOf("dc3"))
        val enqueued = Downloads.enqueueBatch(app, listOf(song("dc3")), from = "Liked Music", automatic = true)
        val claim = Downloads.takeNextClaim()!!
        assertEquals("dc3", claim.song.videoId)

        val atLookup = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        // Held until released whatever the cancel does, so the job reaches its
        // cleanup only after the newer ask has failed.
        Downloads.beforePrepareForTest = { withContext(NonCancellable) { atLookup.complete(Unit); release.await() } }
        val job = launch(Dispatchers.IO) { Downloads.run(app, claim.song, claim) }
        try {
            Downloads.onRunning("dc3", job, claim.number)
            withTimeout(5_000) { atLookup.await() }

            Downloads.withdraw(enqueued)
            Downloads.preferCachedCopy(listOf("dc3"))
            Downloads.enqueue(StartRefused(app), song("dc3"))
            val failed = Downloads.active.value["dc3"]
            assertTrue("the newer ask failed to start: $failed", failed is DownloadState.Failed)

            release.complete(Unit)
            withTimeout(5_000) { job.cancelAndJoin() }

            assertEquals("the newer ask's failure is kept", failed, Downloads.active.value["dc3"])
        } finally {
            // A failed assertion must not leave the held job waiting forever:
            // runBlocking would wait on it rather than report the failure.
            withContext(NonCancellable) {
                release.complete(Unit)
                job.cancelAndJoin()
            }
        }
    }

    /**
     * A claim withdrawn before its job publishes: the late run must not paint
     * "Running" over the newer ask's failure, and stops without looking up.
     */
    @Test
    fun `a run whose claim was withdrawn publishes nothing`() = runBlocking {
        Downloads.preferCachedCopy(listOf("dc3"))
        val enqueued = Downloads.enqueueBatch(app, listOf(song("dc3")), from = "Liked Music", automatic = true)
        val claim = Downloads.takeNextClaim()!!
        Downloads.withdraw(enqueued)
        Downloads.preferCachedCopy(listOf("dc3"))
        Downloads.enqueue(StartRefused(app), song("dc3"))
        val failed = Downloads.active.value["dc3"]
        assertTrue("the newer ask failed to start: $failed", failed is DownloadState.Failed)
        var looked = false
        Downloads.beforePrepareForTest = { looked = true }

        withTimeout(5_000) { Downloads.run(app, claim.song, claim) }

        assertEquals("the newer ask's failure is kept", failed, Downloads.active.value["dc3"])
        assertFalse("the stale run went on to look the track up", looked)
    }

    /**
     * The pass's download finished, then a listener's ask was refused under
     * the Wi-Fi rule: the pass's late rollback must leave that refusal's row.
     */
    @Test
    fun `a rollback leaves a newer refusal after the pass's download finished`() {
        Downloads.preferCachedCopy(listOf("dc1"))
        val enqueued = Downloads.enqueueBatch(app, listOf(song("dc1")), from = "Liked Music", automatic = true)
        assertEquals(listOf("dc1"), enqueued.queuedHere)
        val claim = Downloads.takeNextClaim()!!
        Downloads.onIdle("dc1", claim.number)
        Downloads.forgetCachedCopyPreference(listOf("dc1"))

        Downloads.enqueue(app, song("dc1"))
        val refused = Downloads.active.value["dc1"]
        assertTrue("the listener's ask was refused: $refused", refused is DownloadState.Failed)

        Downloads.withdraw(enqueued)

        assertEquals("the newer refusal's row is kept", refused, Downloads.active.value["dc1"])
    }

    /** An untouched queued admission is still taken back. */
    @Test
    fun `a rollback still takes back an untouched queued admission`() {
        Downloads.preferCachedCopy(listOf("dc1"))
        val enqueued = Downloads.enqueueBatch(app, listOf(song("dc1")), from = "Liked Music", automatic = true)

        Downloads.withdraw(enqueued)

        assertFalse(Downloads.isInFlight("dc1"))
        assertEquals(null, Downloads.active.value["dc1"])
    }

    /**
     * The pass's own download failed and its worker finished before the
     * rollback: no newer ask exists, so the rollback takes back that failure.
     */
    @Test
    fun `a rollback takes back the pass's own failure after its worker finished`() = runBlocking {
        Downloads.preferCachedCopy(listOf("dc1"))
        val enqueued = Downloads.enqueueBatch(app, listOf(song("dc1")), from = "Liked Music", automatic = true)
        val claim = Downloads.takeNextClaim()!!
        Downloads.beforePrepareForTest = { error("no route") }
        withTimeout(5_000) { Downloads.run(app, claim.song, claim) }
        Downloads.onIdle("dc1", claim.number)
        assertTrue("the pass's download failed", Downloads.active.value["dc1"] is DownloadState.Failed)

        Downloads.withdraw(enqueued)

        assertEquals("the pass's own failure is taken back", null, Downloads.active.value["dc1"])
        assertTrue(DownloadSession.state.value.items.none { it.videoId == "dc1" })
    }

    /**
     * A withdrawn run held at its lookup, then failing with an ordinary error
     * (not its cancellation) after the listener asked again: the failure is
     * not its row to write, and the newer ask's Queued row and manager entry
     * stay. The hold is a barrier the test releases only once the re-ask is in.
     */
    @Test
    fun `a withdrawn run that fails late leaves the newer ask's row`() = runBlocking {
        Downloads.preferCachedCopy(listOf("dc2"))
        val enqueued = Downloads.enqueueBatch(app, listOf(song("dc2")), from = "Liked Music", automatic = true)
        val claim = Downloads.takeNextClaim()!!
        val atLookup = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        Downloads.beforePrepareForTest = {
            withContext(NonCancellable) {
                atLookup.complete(Unit)
                release.await()
                error("no route")
            }
        }
        // Not attached with onRunning: a late failure, not the cancellation, ends it.
        val job = launch(Dispatchers.IO) { Downloads.run(app, claim.song, claim) }
        try {
            withTimeout(5_000) { atLookup.await() }
            Downloads.withdraw(enqueued)
            Downloads.preferCachedCopy(listOf("dc2"))
            Downloads.enqueue(app, song("dc2"))
            assertEquals(DownloadState.Queued, Downloads.active.value["dc2"])

            release.complete(Unit)
            withTimeout(5_000) { job.join() }

            assertEquals("the newer ask's row is kept", DownloadState.Queued, Downloads.active.value["dc2"])
            assertTrue("and its manager entry", DownloadSession.state.value.items.any { it.videoId == "dc2" })
            assertTrue(DownloadSession.state.value.items.none { it.videoId == "dc2" && it.progress is DownloadProgress.Failed })
        } finally {
            withContext(NonCancellable) {
                release.complete(Unit)
                job.cancelAndJoin()
            }
        }
    }

    /**
     * A withdrawn run's lookup comes back after the listener asked again with
     * other metadata: its retitle is not its entry to write, and the newer
     * ask's song stays in the manager.
     */
    @Test
    fun `a withdrawn run's late retitle leaves the newer ask's entry`() {
        Downloads.preferCachedCopy(listOf("dc3"))
        val enqueued = Downloads.enqueueBatch(app, listOf(song("dc3")), from = "Liked Music", automatic = true)
        val claim = Downloads.takeNextClaim()!!
        Downloads.withdraw(enqueued)
        Downloads.preferCachedCopy(listOf("dc3"))
        val newer = song("dc3").copy(title = "Newer title")
        Downloads.enqueue(app, newer)

        // The old run's lookup returns now, with its own track.
        Downloads.retitleIfClaimed("dc3", song("dc3").copy(title = "Old lookup"), claim)

        val entry = DownloadSession.state.value.items.single { it.videoId == "dc3" }
        assertEquals("Newer title", entry.song.title)

        // Its own current claim still retitles.
        val current = Downloads.takeNextClaim()!!
        Downloads.retitleIfClaimed("dc3", song("dc3").copy(title = "Looked up"), current)
        assertEquals("Looked up", DownloadSession.state.value.items.single { it.videoId == "dc3" }.song.title)
    }
}
