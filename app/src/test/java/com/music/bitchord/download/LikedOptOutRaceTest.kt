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
 * admitting: the Off never waits for the pass (it is made on the main
 * thread), and nothing the pass queued outlives it — see
 * [DownloadedPlaylistSync.admit] and [DownloadedPlaylistSync.setKeepLiked].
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
        // The Off's follow-up waits for the download index, as in the app.
        Downloads.init(app)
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
    private fun pass(remote: List<Song> = songs) = Downloads.withCollectionsHeld {
        DownloadedPlaylistSync.admit(
            context = app,
            id = YtMusicRepository.LIKED_MUSIC,
            title = "Liked Music",
            liked = true,
            target = target,
            remote = remote,
            missing = songs,
            unrecorded = emptyList(),
            vanished = emptySet(),
        )
    }

    /** What the toggle looked like from the race point, inside the pass's step. */
    private class AtRacePoint(val returned: Boolean, val setting: Boolean)

    /**
     * Arms the race: just after the pass's first check, and before its
     * enqueue, the listener turns it off from another thread. Waits for that
     * call to return, but only so long: one parked on a lock the pass holds
     * never would.
     */
    private fun offAtRacePoint(): () -> AtRacePoint? {
        var seen: AtRacePoint? = null
        DownloadedPlaylistSync.beforeLikedEnqueue = {
            DownloadedPlaylistSync.beforeLikedEnqueue = null
            val toggle = Thread { DownloadedPlaylistSync.setKeepLiked(app, false) }
            toggle.start()
            toggle.join(2_000)
            seen = AtRacePoint(returned = !toggle.isAlive, setting = AppSettings.downloadLikedSongs.value)
        }
        return { seen }
    }

    private fun assertNothingLeftQueued() {
        ids.forEach { assertFalse("$it is still queued after the Off", Downloads.isInFlight(it)) }
        ids.forEach { assertNull("$it still shows in progress", Downloads.active.value[it]) }
        assertTrue(
            "the manager still lists a track the Off took back",
            DownloadSession.state.value.items.none { it.videoId in ids },
        )
    }

    @Test
    fun `an opt-out mid-admission returns at once and nothing the first fill queued remains`() {
        val atRacePoint = offAtRacePoint()

        pass()

        val seen = atRacePoint()!!
        assertTrue("the Off returned while the pass was mid-step", seen.returned)
        assertFalse("the Off is published at once", seen.setting)
        assertFalse(AppSettings.downloadLikedSongs.value)
        assertNothingLeftQueued()
        assertNull("the first fill files no record under an Off", Downloads.collections.value[target.id])

        // The next pass, after the Off, queues nothing more.
        pass()
        assertNothingLeftQueued()
    }

    @Test
    fun `an opt-out mid-admission settles with nothing queued and the record's switch off`() {
        Downloads.rememberCollection(target, listOf(song("lk0")), switchOn = { true }, askedByListener = false)
        assertTrue(Downloads.collections.value.getValue(target.id).autoDownload)
        val atRacePoint = offAtRacePoint()

        pass(remote = listOf(song("lk0")) + songs)

        val seen = atRacePoint()!!
        assertTrue("the Off returned while the pass was mid-step", seen.returned)
        assertFalse("the Off is published at once", seen.setting)
        assertNothingLeftQueued()
        assertEquals(
            "the pass records nothing it took back",
            listOf("lk0"),
            Downloads.collections.value.getValue(target.id).videoIds,
        )
        // The Off's follow-up runs once the pass lets go of the collections
        // lock, and leaves the record's switch off.
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (Downloads.collections.value.getValue(target.id).autoDownload && System.nanoTime() < deadline) {
            Thread.sleep(5)
        }
        assertFalse(Downloads.collections.value.getValue(target.id).autoDownload)
        assertNothingLeftQueued()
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
