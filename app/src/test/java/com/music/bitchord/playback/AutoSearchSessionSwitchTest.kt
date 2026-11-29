package com.music.bitchord.playback

import android.app.Application
import android.os.Bundle
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaLibraryInfo
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import androidx.media3.session.MediaSession
import androidx.test.core.app.ApplicationProvider
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import com.music.bitchord.auth.AuthStore
import com.music.bitchord.data.innertube.Innertube
import com.music.bitchord.data.model.BrowseItem
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.settings.AppSettings
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

/**
 * Android Auto's search handoff, through the service's real
 * [MediaLibrarySession.Callback]: rows read for one listener session reach the
 * browser under that session or not at all, even when the listener switches
 * away and back (A -> B -> A) between the read and the handoff.
 *
 * Driven at the callback, not through a connected MediaBrowser: a browser
 * connects only to a created service, and [PlaybackService.onCreate] builds
 * two ExoPlayers, the audio pipeline (native DSP and USB output), the
 * notification and the cast framework (Play services), which this module's
 * Robolectric setup does not stand up; the search read itself has no seam
 * short of the network; and the race needs the switch placed between the read
 * and the handoff, which a binder round trip gives no hold on. The handoff is
 * what Media3 does with the returned future — a listener on it, run on the
 * application thread — so a direct-executor listener stands in for it.
 *
 * The results are filed with the service's own store, the step [onSearch]
 * takes after its network read, so no request goes out.
 */
@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AutoSearchSessionSwitchTest {

    /** A player that does nothing: the session needs one, the search never touches it. */
    private class IdlePlayer : SimpleBasePlayer(Looper.getMainLooper()) {
        override fun getState(): State = State.Builder().setAvailableCommands(Player.Commands.EMPTY).build()
    }

    private val query = "a song"
    private val songs = listOf("s1", "s2").map { Song(videoId = it, title = it, artist = "Artist", thumbnailUrl = null) }

    private lateinit var service: PlaybackService
    private lateinit var callback: MediaLibrarySession.Callback
    private lateinit var session: MediaLibrarySession
    private val browser = MediaSession.ControllerInfo.createTestOnlyControllerInfo(
        "com.google.android.projection.gearhead",
        /* pid = */ 1,
        /* uid = */ 1,
        MediaLibraryInfo.VERSION_INT,
        /* interfaceVersion = */ 0,
        /* trusted = */ false,
        Bundle.EMPTY,
        /* isPackageNameVerified = */ false,
    )

    @Before
    fun setUp() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        AppSettings.init(app, AuthStore(app))
        Innertube.cookie = "SID=A"
        // Constructed and attached, not created: the search path needs the
        // service's caches and its scope, not its player or its session.
        service = Robolectric.buildService(PlaybackService::class.java).get()
        callback = Class.forName("com.music.bitchord.playback.PlaybackService\$MediaLibraryCallback")
            .getDeclaredConstructor(PlaybackService::class.java)
            .apply { isAccessible = true }
            .newInstance(service) as MediaLibrarySession.Callback
        session = MediaLibrarySession.Builder(app, IdlePlayer(), callback)
            .setId("auto-search-switch-${System.nanoTime()}")
            .build()
        shadowOf(Looper.getMainLooper()).idle()
    }

    @After
    fun tearDown() {
        session.release()
        shadowOf(Looper.getMainLooper()).idle()
        Innertube.cookie = null
    }

    /** The service's own stamp for the session now. */
    private fun stamp(): ListenerStamp = PlaybackService::class.java.getDeclaredMethod("listenerStamp")
        .apply { isAccessible = true }
        .invoke(service) as ListenerStamp

    /** What [onSearch] files after its read, for [owner]. */
    private fun storeResults(owner: ListenerStamp) {
        PlaybackService::class.java.getDeclaredMethod(
            "storeSearchResults",
            ListenerStamp::class.java,
            String::class.java,
            List::class.java,
            List::class.java,
        ).apply { isAccessible = true }
            .invoke(service, owner, query, songs, emptyList<BrowseItem>())
    }

    /** What the browser is handed, and the session current as it is handed over. */
    private class Handoff(val rows: List<MediaItem>?, val sessionAtHandoff: Innertube.ListenerStamp)

    /**
     * Asks for the first page of results, runs [beforeHandoff] once the read
     * has finished and its handoff is waiting on the application thread, then
     * lets the handoff run.
     */
    private fun searchPage(beforeHandoff: () -> Unit): Handoff {
        val future: ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> =
            callback.onGetSearchResult(session, browser, query, 0, 10, null)
        var handoff: Handoff? = null
        // Media3 hands the result to the browser from a listener on this future.
        future.addListener(
            { handoff = Handoff(future.get().value, Innertube.listenerStamp()) },
            MoreExecutors.directExecutor(),
        )
        val looper = shadowOf(Looper.getMainLooper())
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (looper.isIdle && !future.isDone && System.nanoTime() < deadline) Thread.sleep(1)
        assertTrue("the read finished and its handoff is queued", !looper.isIdle && !future.isDone)
        beforeHandoff()
        looper.idle()
        assertTrue(future.isDone)
        return handoff!!
    }

    @Test
    fun `rows read for the session still current reach the browser`() {
        val owner = stamp()
        storeResults(owner)

        val handoff = searchPage {}

        assertEquals(2, handoff.rows?.size)
        assertEquals(Innertube.ListenerStamp(owner.listener, owner.generation), handoff.sessionAtHandoff)
    }

    @Test
    fun `a switch away and back before the handoff hands the browser no stale rows`() {
        storeResults(stamp())

        val handoff = searchPage {
            Innertube.cookie = "SID=B"
            Innertube.cookie = "SID=A"
        }

        assertEquals("rows read for A's first session are not A's now", emptyList<MediaItem>(), handoff.rows)
    }
}
