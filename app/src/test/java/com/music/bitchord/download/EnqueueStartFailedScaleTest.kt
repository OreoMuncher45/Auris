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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A large batch through the real [Downloads.enqueueAll] whose service start
 * fails: every track is taken back off the queue and owed a failed row in the
 * manager. Prints how long the call took (`START_FAILED_2000_MS=`) for
 * before/after comparisons; the assertions are about what the listener sees.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class EnqueueStartFailedScaleTest {

    private class StartRefused(base: Context) : ContextWrapper(base) {
        override fun getApplicationContext(): Context = this
        override fun startForegroundService(service: Intent?): ComponentName? =
            throw IllegalStateException("not allowed to start a service")
    }

    private val app: Context = ApplicationProvider.getApplicationContext()
    private val count = 2_000
    private val ids = (0 until count).map { "startfail-%04d".format(it) }
    private val songs = ids.map { Song(videoId = it, title = it, artist = "Artist", thumbnailUrl = null) }

    @Before
    fun setUp() {
        DownloadSession.clear()
        Downloads.cancelAll(ids)
        // Exempt from the Wi-Fi rule, so every track is admitted before the start.
        Downloads.preferCachedCopy(ids)
    }

    @After
    fun tearDown() {
        Downloads.cancelAll(ids)
        DownloadSession.clear()
    }

    @Test
    fun `a 2,000-track batch whose start fails is failed once each, in order`() {
        val start = System.nanoTime()
        val admitted = Downloads.enqueueAll(StartRefused(app), songs, from = "Liked Music", automatic = true)
        val elapsedMs = (System.nanoTime() - start) / 1_000_000
        println("START_FAILED_2000_MS=$elapsedMs")

        assertTrue("nothing is admitted", admitted.isEmpty())
        ids.forEach { assertFalse("$it is queued", Downloads.isInFlight(it)) }
        val active = Downloads.active.value
        ids.forEach { assertTrue("$it is ${active[it]}", active[it] is DownloadState.Failed) }
        val rows = DownloadSession.state.value.items.filter { it.videoId.startsWith("startfail-") }
        assertEquals("one manager row each, in the order asked", ids, rows.map { it.videoId })
        assertTrue(rows.all { it.progress is DownloadProgress.Failed })
    }
}
