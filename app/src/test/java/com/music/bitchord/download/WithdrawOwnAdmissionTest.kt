package com.music.bitchord.download

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.music.bitchord.data.model.Song
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * [Downloads.withdraw] takes back only what the withdrawing call alone asked
 * for: a listener's own ask for the same track — made afresh after a cancel,
 * or joined onto the sync pass's — survives the pass's rollback.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class WithdrawOwnAdmissionTest {

    /** A context whose start succeeds, after [during] has run while it is unanswered. */
    private class StartsAfter(base: Context, private val during: () -> Unit) : ContextWrapper(base) {
        override fun getApplicationContext(): Context = this
        override fun startForegroundService(service: Intent?): ComponentName? {
            during()
            return null
        }
    }

    private val app: Context = ApplicationProvider.getApplicationContext()

    private fun song(id: String) = Song(videoId = id, title = id, artist = "Artist", thumbnailUrl = null)

    private val ids = listOf("wd1", "wd2")

    @Before
    fun setUp() {
        DownloadSession.clear()
        // Exempt from the Wi-Fi and offline rule, whatever another test left.
        Downloads.preferCachedCopy(ids)
    }

    @After
    fun tearDown() {
        Downloads.cancelAll(ids)
        DownloadSession.clear()
    }

    /** The sync pass's ask: automatic, for both tracks. */
    private fun passAsk(context: Context = app) =
        Downloads.enqueueBatch(context, ids.map(::song), from = "Liked Music", automatic = true)

    private fun assertKept(id: String) {
        assertTrue("$id was taken back", Downloads.isInFlight(id))
        assertEquals(DownloadState.Queued, Downloads.active.value[id])
        assertTrue("$id left the manager", DownloadSession.state.value.items.any { it.videoId == id })
    }

    private fun assertTakenBack(id: String) {
        assertFalse("$id is still queued", Downloads.isInFlight(id))
        assertNull("$id still shows in progress", Downloads.active.value[id])
        assertTrue("$id is still in the manager", DownloadSession.state.value.items.none { it.videoId == id })
    }

    @Test
    fun `a rollback takes back what only the pass asked for`() {
        val enqueued = passAsk()
        assertEquals(ids, enqueued.queuedHere)

        Downloads.withdraw(enqueued)

        ids.forEach(::assertTakenBack)
    }

    @Test
    fun `a track cancelled and asked for again before the rollback keeps the new ask`() {
        val enqueued = passAsk()
        Downloads.cancel("wd1")
        // The cancel also dropped the cache-copy exemption.
        Downloads.preferCachedCopy(listOf("wd1"))
        Downloads.enqueue(app, song("wd1"))
        assertTrue(Downloads.isInFlight("wd1"))

        Downloads.withdraw(enqueued)

        assertKept("wd1")
        assertTakenBack("wd2")
    }

    @Test
    fun `a track asked for while the pass's track is queued stays queued`() {
        val enqueued = passAsk()
        // Already queued: the listener's ask joins the pass's.
        Downloads.enqueue(app, song("wd1"))

        Downloads.withdraw(enqueued)

        assertKept("wd1")
        assertTakenBack("wd2")
    }

    @Test
    fun `a track asked for while the pass's start is unanswered stays queued`() {
        val pass = StartsAfter(app) {
            // The listener asks while the pass waits on its start, and joins it.
            Downloads.enqueue(app, song("wd1"))
        }
        val enqueued = passAsk(pass)
        assertEquals("the pass still counts the joined track as its own ask", ids, enqueued.queuedHere)

        Downloads.withdraw(enqueued)

        assertKept("wd1")
        assertTakenBack("wd2")
    }

    @Test
    fun `a track the listener cancelled is left alone by the rollback`() {
        val enqueued = passAsk()
        Downloads.cancel("wd1")

        Downloads.withdraw(enqueued)

        assertTakenBack("wd1")
        assertTakenBack("wd2")
    }
}
