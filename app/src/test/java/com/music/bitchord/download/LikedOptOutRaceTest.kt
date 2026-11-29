package com.music.bitchord.download

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.music.bitchord.auth.AuthStore
import com.music.bitchord.data.YtMusicRepository
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.settings.AppSettings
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
import java.util.concurrent.TimeUnit

/**
 * "Keep liked songs downloaded" turned off while a Liked Music pass is
 * admitting: the Off lands wholly before or after the pass's check and
 * enqueue, never between them — see [DownloadedPlaylistSync.admit].
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class LikedOptOutRaceTest {

    private val app: Context = ApplicationProvider.getApplicationContext()

    private fun song(id: String) = Song(videoId = id, title = id, artist = "Artist", thumbnailUrl = null)

    private val ids = listOf("lk1", "lk2")
    private val songs = ids.map(::song)
    private val target = DownloadTarget(id = YtMusicRepository.LIKED_MUSIC, title = "Liked Music", playlist = true)

    @Before
    fun setUp() {
        AppSettings.init(app, AuthStore(app))
        AppSettings.setDownloadLikedSongs(true)
        // Exempt from the Wi-Fi and offline rule, whatever another test left.
        Downloads.preferCachedCopy(ids)
    }

    @After
    fun tearDown() {
        DownloadedPlaylistSync.beforeLikedEnqueue = null
        ids.forEach(Downloads::cancel)
        Downloads.collections.value.keys.toList().forEach(Downloads::forgetCollection)
        DownloadSession.clear()
        AppSettings.setDownloadLikedSongs(false)
    }

    /** The pass as [DownloadedPlaylistSync.sync] runs it: under the collections lock. */
    private fun pass() = Downloads.withCollectionsHeld {
        DownloadedPlaylistSync.admit(
            context = app,
            id = YtMusicRepository.LIKED_MUSIC,
            title = "Liked Music",
            liked = true,
            target = target,
            remote = songs,
            missing = songs,
            unrecorded = emptyList(),
            vanished = emptySet(),
        )
    }

    @Test
    fun `an opt-out at the race point waits for the admission and then holds`() {
        var toggle: Thread? = null
        var stateAtRacePoint: Thread.State? = null
        var settingAtRacePoint: Boolean? = null
        DownloadedPlaylistSync.beforeLikedEnqueue = {
            // The listener turns it off from the UI just after the pass's check.
            val t = Thread { DownloadedPlaylistSync.setKeepLiked(app, false) }
            toggle = t
            t.start()
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
            while (t.state != Thread.State.BLOCKED && t.state != Thread.State.TERMINATED &&
                System.nanoTime() < deadline
            ) {
                Thread.sleep(1)
            }
            stateAtRacePoint = t.state
            settingAtRacePoint = AppSettings.downloadLikedSongs.value
        }

        pass()
        DownloadedPlaylistSync.beforeLikedEnqueue = null
        toggle!!.join(5_000)

        assertEquals("the Off waits for the check-and-enqueue it raced", Thread.State.BLOCKED, stateAtRacePoint)
        assertEquals("nothing is queued under an Off already taken", true, settingAtRacePoint)
        // It then lands, and what the step queued is the step's, as with a delete.
        assertFalse(AppSettings.downloadLikedSongs.value)
        ids.forEach { assertTrue(Downloads.isInFlight(it)) }
        ids.forEach(Downloads::cancel)

        // The next pass, after the Off, queues nothing more.
        pass()
        ids.forEach { assertFalse("no liked song is queued after the opt-out", Downloads.isInFlight(it)) }
    }

    @Test
    fun `a pass after the opt-out queues nothing and files no record`() {
        DownloadedPlaylistSync.setKeepLiked(app, false)
        pass()
        ids.forEach { assertFalse(Downloads.isInFlight(it)) }
        assertNull("the first fill never creates a record under an Off", Downloads.collections.value[target.id])
    }

    @Test
    fun `a pass after the opt-out never turns the record's switch back on`() {
        Downloads.rememberCollection(target, listOf(song("lk0")), switchOn = { false }, askedByListener = false)
        DownloadedPlaylistSync.setKeepLiked(app, false)
        pass()
        ids.forEach { assertFalse(Downloads.isInFlight(it)) }
        val record = Downloads.collections.value.getValue(target.id)
        assertFalse(record.autoDownload)
        assertEquals(listOf("lk0"), record.videoIds)
    }
}
