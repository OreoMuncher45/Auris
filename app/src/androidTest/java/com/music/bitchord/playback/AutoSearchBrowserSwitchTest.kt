package com.music.bitchord.playback

import android.content.ComponentName
import android.os.Bundle
import android.support.v4.media.MediaBrowserCompat
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.music.bitchord.data.NetworkPolicy
import com.music.bitchord.data.innertube.Innertube
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Android Auto's search, end to end on a device: a real [MediaBrowserCompat]
 * (the legacy protocol Auto speaks) bound to [PlaybackService], answered by
 * Media3's legacy stub and the service's own callback. Rows read for one
 * listener session reach the browser under that session or not at all, even
 * when the listener switches away and back (A -> B -> A) while the read is out.
 *
 * Nothing goes to the network and no account is involved: Innertube's own
 * test seam ([Innertube] `answerRequestsForTest`, internal to `:shared`, so
 * reached by reflection) answers every request it sends, and the listener is
 * switched by setting [Innertube.cookie], the same write a sign-in makes. The
 * search request is held in that answer until the test has switched, so the
 * switch lands after the read went out under session A and before anything is
 * handed to the browser.
 *
 * What the legacy protocol does with a search: `onSearch` reads and files the
 * results, `notifySearchResultChanged` then makes Media3 ask `onGetSearchResult`
 * for the page it sends back. A read that went stale files nothing, so the
 * page is read again for the session current by then.
 *
 * Complements AutoSearchSessionSwitchTest (Robolectric), which places the
 * switch in the one window a binder round trip gives no hold on: after the
 * page is read and before its handoff runs on the application thread.
 */
@OptIn(UnstableApi::class)
@RunWith(AndroidJUnit4::class)
class AutoSearchBrowserSwitchTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    /** Unique per test, so a request for any other search is never mistaken for ours. */
    private val query = "autoswitch-${System.nanoTime()}"
    private val answers = SearchAnswers(query)

    /** Lets a handoff held at [SessionAnswerTestHooks.beforeHandoff] go. */
    private val handoffRelease = CountDownLatch(1)
    private var cookieBefore: String? = null

    /** Whether [setUp] got far enough to change anything [tearDown] puts back. */
    private var arranged = false

    /** Set before the connection is waited on, so [tearDown] disconnects a timed-out bind too. */
    private var browser: MediaBrowserCompat? = null

    @Before
    fun setUp() {
        // Captured before the skip: tearDown runs after a skipped setUp too,
        // and must not clear credentials it never replaced.
        cookieBefore = Innertube.cookie
        assumeFalse("offline mode refuses every request before the test's answer sees it", NetworkPolicy.offline)
        arranged = true
        answerInnertubeRequests(answers)
        Innertube.cookie = "SID=A"
        // A scope read the app started at launch for a restored session holds
        // the scope lock every request waits on; wait it out here, answered
        // locally, so a search's 3.5 s budget is never spent on it.
        runBlocking { withTimeout(TIMEOUT_MS) { Innertube.ensureSessionScope() } }
        connect()
    }

    @After
    fun tearDown() {
        if (!arranged) return
        SessionAnswerTestHooks.beforeHandoff = null
        handoffRelease.countDown()
        answers.releaseAll()
        browser?.let { instrumentation.runOnMainSync { it.disconnect() } }
        answerInnertubeRequests(null)
        Innertube.cookie = cookieBefore
    }

    @Test
    fun rowsReadForTheCurrentSessionReachTheBrowser() {
        answers.script += Reply(listOf("rowA1", "rowA2"))

        val outcome = search().poll(TIMEOUT_MS, TimeUnit.MILLISECONDS)

        assertEquals(Outcome.Rows(listOf("rowA1", "rowA2")), outcome)
        assertEquals("one read; the page is served from what it filed", 1, answers.searches.get())
        assertEquals(0, answers.unscripted.get())
    }

    @Test
    fun aSwitchAwayAndBackDuringTheSearchHandsTheBrowserNoStaleRows() {
        answers.script += Reply(listOf("staleA1", "staleA2"), hold = true)
        answers.script += Reply(listOf("freshA1"))

        val outcome = search()
        val read = awaitHeld()
        switchAwayAndBack()
        read.release.countDown()
        val result = outcome.poll(TIMEOUT_MS, TimeUnit.MILLISECONDS)

        assertNotNull("the browser got an answer", result)
        assertEquals("the held read was answered, not abandoned to the search timeout", false, read.cancelledAtRelease)
        assertEquals(
            "rows read for A's first session never reach the browser; the page read again for A's current one does",
            Outcome.Rows(listOf("freshA1")),
            result,
        )
        assertEquals(2, answers.searches.get())
        assertEquals(0, answers.unscripted.get())
    }

    @Test
    fun aSwitchAwayAndBackDuringThePageReadHandsTheBrowserNothing() {
        answers.script += Reply(listOf("staleA1", "staleA2"), hold = true)
        answers.script += Reply(listOf("staleA3"), hold = true)

        val outcome = search()
        val search = awaitHeld()
        switchAwayAndBack()
        search.release.countDown()
        // The page Media3 asks for next is read again, under the session now;
        // that one goes stale too.
        val page = awaitHeld()
        switchAwayAndBack()
        page.release.countDown()
        val result = outcome.poll(TIMEOUT_MS, TimeUnit.MILLISECONDS)

        assertNotNull("the browser got an answer", result)
        assertEquals(false, search.cancelledAtRelease)
        assertEquals(false, page.cancelledAtRelease)
        assertEquals("a page read for a session that has ended is handed over empty", Outcome.Rows(emptyList()), result)
        assertEquals(2, answers.searches.get())
        assertEquals(0, answers.unscripted.get())
    }

    /**
     * The narrower interval: the page is read under A's session and the
     * switch lands after that read returns but before the rows are handed to
     * Media3. Held at the service's own seam between the two, with a real
     * connected browser on the other end.
     */
    @Test
    fun aSwitchAwayAndBackAfterThePageReadBeforeTheHandoffHandsTheBrowserNothing() {
        answers.script += Reply(listOf("staleA1", "staleA2"))
        val atHandoff = CountDownLatch(1)
        val held = AtomicBoolean(false)
        // Only the first answer to reach its handoff is held: the page this search asks for.
        SessionAnswerTestHooks.beforeHandoff = {
            if (held.compareAndSet(false, true)) {
                atHandoff.countDown()
                handoffRelease.await(TIMEOUT_MS, TimeUnit.MILLISECONDS)
            }
        }

        val outcome = search()
        assertTrue("the page's answer reached its handoff", atHandoff.await(TIMEOUT_MS, TimeUnit.MILLISECONDS))
        switchAwayAndBack()
        handoffRelease.countDown()
        val result = outcome.poll(TIMEOUT_MS, TimeUnit.MILLISECONDS)

        assertNotNull("the browser got an answer", result)
        assertEquals("rows read before the switch are handed over empty", Outcome.Rows(emptyList()), result)
        assertEquals("the rows were read once, for A's first session", 1, answers.searches.get())
        assertEquals(0, answers.unscripted.get())
    }

    // ---- The browser -------------------------------------------------------

    private fun connect(): MediaBrowserCompat {
        val done = CountDownLatch(1)
        var failed = false
        lateinit var created: MediaBrowserCompat
        // Created and connected on the main thread: its callbacks run on the
        // looper it was created on, and the test thread only waits.
        instrumentation.runOnMainSync {
            created = MediaBrowserCompat(
                context,
                ComponentName(context, PlaybackService::class.java),
                object : MediaBrowserCompat.ConnectionCallback() {
                    override fun onConnected() = done.countDown()

                    override fun onConnectionFailed() {
                        failed = true
                        done.countDown()
                    }
                },
                null,
            )
            // Owned by tearDown from here: a wait that times out below still
            // leaves this bind to undo.
            browser = created
            created.connect()
        }
        assertTrue("the browser connected in time", done.await(CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS))
        assertFalse("the service accepted the browser", failed)
        return created
    }

    private sealed interface Outcome {
        data class Rows(val ids: List<String?>) : Outcome
        data object Error : Outcome
    }

    /** Asks [query] through the browser; its one answer lands in the returned queue. */
    private fun search(): LinkedBlockingQueue<Outcome> {
        val outcome = LinkedBlockingQueue<Outcome>()
        instrumentation.runOnMainSync {
            checkNotNull(browser).search(
                query,
                null,
                object : MediaBrowserCompat.SearchCallback() {
                    override fun onSearchResult(query: String, extras: Bundle?, items: List<MediaBrowserCompat.MediaItem>) {
                        outcome += Outcome.Rows(items.map { it.mediaId })
                    }

                    override fun onError(query: String, extras: Bundle?) {
                        outcome += Outcome.Error
                    }
                },
            )
        }
        return outcome
    }

    // ---- The listener ------------------------------------------------------

    /** A -> B -> A: the same listener as before, two generations on. */
    private fun switchAwayAndBack() {
        val before = Innertube.listenerStamp()
        Innertube.cookie = "SID=B"
        Innertube.cookie = "SID=A"
        val after = Innertube.listenerStamp()
        assertEquals(before.listener, after.listener)
        assertEquals("nothing else moved the listener meanwhile", before.generation + 2, after.generation)
    }

    // ---- Innertube's answers -----------------------------------------------

    private fun awaitHeld(): Held =
        answers.held.poll(TIMEOUT_MS, TimeUnit.MILLISECONDS)
            ?: throw AssertionError("the search request never reached Innertube")

    /** What one search request is answered with, and whether it waits for the test first. */
    private class Reply(val ids: List<String>, val hold: Boolean = false)

    /** A search request waiting in [SearchAnswers] until [release]. */
    private class Held {
        val release = CountDownLatch(1)

        /** Whether the request had been given up on (the search's timeout) by the time it was let go. */
        @Volatile
        var cancelledAtRelease: Boolean? = null
    }

    /**
     * Answers every Innertube request locally. Searches for [query] get the
     * next [script] reply, in order; anything else gets an empty object, which
     * every reader takes as "nothing there" (the session shell included, so
     * no scope is installed and the listener never moves on its own).
     */
    private class SearchAnswers(private val query: String) : Interceptor {
        val script = ConcurrentLinkedQueue<Reply>()
        val held = LinkedBlockingQueue<Held>()
        val searches = AtomicInteger()
        val unscripted = AtomicInteger()
        private val everHeld = ConcurrentLinkedQueue<Held>()

        fun releaseAll() = everHeld.forEach { it.release.countDown() }

        override fun intercept(chain: Interceptor.Chain): Response {
            val request = chain.request()
            val body = Buffer().also { request.body?.writeTo(it) }.readUtf8()
            if (!request.url.encodedPath.endsWith("/search") || "\"$query\"" !in body) return json(request, "{}")
            searches.incrementAndGet()
            val reply = script.poll() ?: Reply(emptyList()).also { unscripted.incrementAndGet() }
            if (reply.hold) {
                val waiting = Held()
                everHeld += waiting
                held += waiting
                waiting.release.await(TIMEOUT_MS, TimeUnit.MILLISECONDS)
                waiting.cancelledAtRelease = chain.call().isCanceled()
            }
            return json(request, searchResponse(reply.ids))
        }

        private fun json(request: Request, body: String) = Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(200)
            .message("OK")
            // Ktor reads the type from the header, not from the body's media type.
            .header("Content-Type", "application/json; charset=utf-8")
            .body(body.toResponseBody("application/json; charset=utf-8".toMediaType()))
            .build()

        /** A search page of song rows, one per id, shaped as the "All" tab lists them. */
        private fun searchResponse(ids: List<String>): String =
            ids.withIndex().joinToString(",", prefix = """{"contents":[""", postfix = "]}") { (i, id) ->
                """
                {"musicResponsiveListItemRenderer":{
                  "playlistItemData":{"videoId":"$id"},
                  "flexColumns":[
                    {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Title $id"}]}}},
                    {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[
                      {"text":"Song"},{"text":" • "},{"text":"Artist $id"},{"text":" • "},{"text":"3:0$i"}
                    ]}}}
                  ]
                }}
                """.trimIndent()
            }
    }

    private companion object {
        const val TIMEOUT_MS = 20_000L

        /** The first connection creates the service: two players, the audio pipeline, the session. */
        const val CONNECT_TIMEOUT_MS = 30_000L

        /** Innertube's `answerRequestsForTest`, internal to `:shared` and so name-mangled in its jar. */
        fun answerInnertubeRequests(answer: Interceptor?) {
            Innertube::class.java.declaredMethods
                .single { it.name == "answerRequestsForTest" || it.name.startsWith("answerRequestsForTest$") }
                .apply { isAccessible = true }
                .invoke(Innertube, answer)
        }
    }
}
