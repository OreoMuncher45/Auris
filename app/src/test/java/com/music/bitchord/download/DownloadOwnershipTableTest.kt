package com.music.bitchord.download

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.settings.AppSettings
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

/**
 * Who owns a download's progress row, over every state a sync pass's rollback
 * ([Downloads.withdraw]) or a cancelled run's cleanup ([Downloads.clearCancelled])
 * can meet. One rule decides all of them: a row belongs to the ask whose row
 * stamp is current. A rollback takes a track back only while the admission is
 * the pass's own, nobody joined it and its stamp is still current; a cancelled
 * run clears only while the stamp it claimed under is current.
 *
 * Each row of a table is one state: what the pass's track went through, and
 * whether a newer ask (a fresh admission, a join, a refusal, a failed start)
 * came after. Wi-Fi only on mobile data throughout, so an ask is refused unless
 * it is for a cached copy or joins a track already in flight.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class DownloadOwnershipTableTest {

    private val app: Context = ApplicationProvider.getApplicationContext()
    private var wifiOnly = false
    private var metered: Boolean? = null
    private val used = mutableListOf<String>()

    private class StartRefused(base: Context) : ContextWrapper(base) {
        override fun getApplicationContext(): Context = this
        override fun startForegroundService(service: Intent?): ComponentName? =
            throw IllegalStateException("not allowed to start a service")
    }

    @Before
    fun setUp() {
        DownloadSession.clear()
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
        Downloads.cancelAll(used)
        DownloadSession.clear()
    }

    private fun song(id: String) = Song(videoId = id, title = id, artist = "Artist", thumbnailUrl = null)

    /** The sync pass's ask: automatic, exempt from the Wi-Fi rule as a cached copy. */
    private fun pass(id: String): Downloads.Enqueued {
        Downloads.preferCachedCopy(listOf(id))
        return Downloads.enqueueBatch(app, listOf(song(id)), from = "Liked Music", automatic = true)
    }

    /** A listener's ask that is admitted (or joins one in flight). */
    private fun ask(id: String) {
        Downloads.preferCachedCopy(listOf(id))
        Downloads.enqueue(app, song(id))
    }

    /** A listener's ask the Wi-Fi rule refuses, unless the track is in flight. */
    private fun refusedAsk(id: String) {
        Downloads.forgetCachedCopyPreference(listOf(id))
        Downloads.enqueue(app, song(id))
    }

    /** A listener's fresh ask whose service start fails. */
    private fun startFailedAsk(id: String) {
        Downloads.preferCachedCopy(listOf(id))
        Downloads.enqueue(StartRefused(app), song(id))
    }

    /** A worker claims the track and its run fails; the worker then reports idle. */
    private fun failedRun(id: String) = runBlocking {
        val claim = Downloads.takeNextClaim()!!
        assertEquals(id, claim.song.videoId)
        Downloads.beforePrepareForTest = { error("no route") }
        withTimeout(5_000) { Downloads.run(app, claim.song, claim) }
        Downloads.beforePrepareForTest = null
        Downloads.onIdle(id, claim.number)
    }

    /** A transfer's progress update, past the publish throttle's interval. */
    private fun lateProgress(id: String, claim: Downloads.Claim?) {
        ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
        Downloads.publishProgress(id, 0.5f, claim)
    }

    /** What the row and the queue should be left as. */
    private enum class Left { GONE, QUEUED, FAILED }

    private fun observe(id: String): Left? {
        val row = Downloads.active.value[id]
        return when {
            row == null && !Downloads.isInFlight(id) -> Left.GONE
            row == DownloadState.Queued -> Left.QUEUED
            row is DownloadState.Failed -> Left.FAILED
            else -> null
        }
    }

    private class Case(val name: String, val expected: Left, val arrange: (String) -> Unit)

    private fun inManager(id: String) = DownloadSession.state.value.items.any { it.videoId == id }

    /**
     * [sessionGone]: a GONE row must have left the manager too. The cleanup
     * table leaves that to the cancel or rollback before it, which it checks
     * through the row alone.
     */
    private fun runTable(
        prefix: String,
        cases: List<Case>,
        sessionGone: Boolean = true,
        step: (String, Downloads.Enqueued) -> Unit,
    ) {
        val wrong = cases.mapIndexedNotNull { i, case ->
            val id = "$prefix$i"
            used += id
            val enqueued = pass(id)
            case.arrange(id)
            step(id, enqueued)
            val left = observe(id)
            // A kept row is still in the manager; a row taken back is gone from it.
            val manager = inManager(id)
            val managerRight = when (case.expected) {
                Left.GONE -> !sessionGone || !manager
                Left.QUEUED, Left.FAILED -> manager
            }
            val row = Downloads.active.value[id]
            // Off the queue before the next state, which claims the queue's head.
            Downloads.cancel(id)
            when {
                left != case.expected -> "${case.name}: expected ${case.expected}, was $left ($row)"
                !managerRight -> "${case.name}: manager entry ${if (manager) "left behind" else "missing"}"
                else -> null
            }
        }
        assertEquals("every state follows the ownership rule", emptyList<String>(), wrong)
    }

    @Test
    fun `a rollback takes back exactly the rows the pass still owns`() {
        val cases = listOf(
            // The pass's own row, nobody else involved: taken back.
            Case("queued, untouched", Left.GONE) { },
            Case("claimed by a worker, untouched", Left.GONE) { Downloads.takeNextClaim() },
            Case("its run failed and the worker finished", Left.GONE) { failedRun(it) },
            // The listener cancelled: nothing of the pass's left to take.
            Case("cancelled by the listener", Left.GONE) { Downloads.cancel(it) },
            // A newer ask owns the row: kept.
            Case("cancelled, then asked for again", Left.QUEUED) { Downloads.cancel(it); ask(it) },
            Case("joined while queued", Left.QUEUED) { ask(it) },
            Case("joined while claimed", Left.QUEUED) { Downloads.takeNextClaim(); ask(it) },
            Case("joined while queued, under the Wi-Fi rule", Left.QUEUED) { refusedAsk(it) },
            Case("its run failed, then a refused ask", Left.FAILED) { failedRun(it); refusedAsk(it) },
            Case("its run failed, then a fresh ask", Left.QUEUED) { failedRun(it); ask(it) },
            Case("its run failed, then an ask whose start failed", Left.FAILED) { failedRun(it); startFailedAsk(it) },
        )
        runTable("ownw", cases) { _, enqueued -> Downloads.withdraw(enqueued) }
    }

    @Test
    fun `a cancelled run clears exactly the rows its claim still owns`() {
        // The pass's track is claimed, then each case happens, then the
        // claimed run handles its cancellation late.
        var claim: Downloads.Claim? = null
        fun claimed(then: (String) -> Unit): (String) -> Unit = { id ->
            claim = Downloads.takeNextClaim()!!
            then(id)
        }
        val cases = listOf(
            // Its claim still current (the drain going away): its row goes.
            Case("still its claim, nobody asked again", Left.GONE, claimed { }),
            Case("withdrawn, nobody asked again", Left.GONE, claimed { }),
            // A newer ask owns the row: kept.
            Case("withdrawn, then asked for again", Left.QUEUED, claimed { }),
            Case("withdrawn, asked again, claimed by another worker", Left.QUEUED, claimed { }),
            Case("withdrawn, then an ask whose start failed", Left.FAILED, claimed { }),
            Case("withdrawn, then a refused ask", Left.FAILED, claimed { }),
            // A transfer's last progress lands after the cancel: still not its row.
            Case("cancelled by the listener, then a late progress update", Left.GONE, claimed { }),
            Case("withdrawn, asked again, then a late progress update", Left.QUEUED, claimed { }),
        )
        val after: Map<String, (String, Downloads.Enqueued) -> Unit> = mapOf(
            "still its claim, nobody asked again" to { _, _ -> },
            "withdrawn, nobody asked again" to { _, e -> Downloads.withdraw(e) },
            "withdrawn, then asked for again" to { id, e -> Downloads.withdraw(e); ask(id) },
            "withdrawn, asked again, claimed by another worker" to { id, e ->
                Downloads.withdraw(e); ask(id); Downloads.takeNextClaim()
            },
            "withdrawn, then an ask whose start failed" to { id, e -> Downloads.withdraw(e); startFailedAsk(id) },
            "withdrawn, then a refused ask" to { id, e -> Downloads.withdraw(e); refusedAsk(id) },
            "cancelled by the listener, then a late progress update" to { id, _ ->
                Downloads.cancel(id); lateProgress(id, claim)
            },
            "withdrawn, asked again, then a late progress update" to { id, e ->
                Downloads.withdraw(e); ask(id); lateProgress(id, claim)
            },
        )
        var index = 0
        runTable("ownc", cases, sessionGone = false) { id, enqueued ->
            after.getValue(cases[index++].name)(id, enqueued)
            Downloads.clearCancelled(id, claim!!.rowStamp)
            // The worker then reports idle, which only its own current claim acts on.
            Downloads.onIdle(id, claim!!.number)
        }
    }
}
