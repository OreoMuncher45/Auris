package com.music.bitchord.playback

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.music.bitchord.auth.AuthStore
import com.music.bitchord.data.innertube.AndroidStreamHooks
import com.music.bitchord.data.innertube.StreamResolver
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.playback.smart.AutomixAnalysisSource
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * Premium's setting and the rendition switch count change as one step: a
 * resolve reading them mid-switch sees both before or both after. With the
 * count bumped first, a resolve in between pinned the ordinary URL under the
 * new count, and a later Premium open reused it.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = Application::class)
class RenditionSwitchInterleavingTest {

    private lateinit var app: Application

    @Before fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        AppSettings.init(app, AuthStore(app))
        AppSettings.setYoutubePremiumAudio(false)
        AndroidStreamHooks.installRenditionHook()
    }

    @After fun tearDown() {
        AppSettings.setYoutubePremiumAudio(false)
        AutomixAnalysisSource.rendition = { null }
    }

    @Test
    fun aSnapshotTakenMidSwitchWaitsForTheWholeSwitch() {
        val start = RenditionGuard.snapshot()
        val inside = CountDownLatch(1)
        val release = CountDownLatch(1)
        val seen = AtomicReference<RenditionGuard.Snapshot?>(null)
        val switcher = thread {
            RenditionGuard.switch {
                AppSettings.youtubePremiumAudio.value = true
                inside.countDown()
                release.await(5, TimeUnit.SECONDS)
                StreamResolver.forgetResolved()
            }
        }
        assertTrue(inside.await(5, TimeUnit.SECONDS))
        // A loader reads the state while the setting is changed but neither the
        // count nor the URL cache is yet.
        val loader = thread { seen.set(RenditionGuard.snapshot()) }
        loader.join(300)
        assertNull("the read waits for the switch to finish", seen.get())
        release.countDown()
        switcher.join()
        loader.join()
        assertEquals(
            RenditionGuard.Snapshot(start.generation + 1, "premium", start.urlCacheGeneration + 1),
            seen.get(),
        )
    }

    @Test
    fun theToggleNeverShowsTheSettingAndCountOutOfStep() {
        assertCoherentWhile { on -> AppSettings.setYoutubePremiumAudio(on) }
    }

    @Test
    fun aSettingsImportNeverShowsTheSettingAndCountOutOfStep() {
        val prefs = app.getSharedPreferences("bitchord_settings", Context.MODE_PRIVATE)
        assertCoherentWhile { on ->
            prefs.edit().putBoolean("youtube_premium_audio", on).commit()
            AppSettings.reload()
        }
    }

    /**
     * Flips Premium [ROUNDS] times through [flip] while another thread keeps
     * reading snapshots: each must pair the count with the setting it belongs
     * to (one switch per flip, starting from off), and with as many clears of
     * the URL cache as switches.
     */
    private fun assertCoherentWhile(flip: (Boolean) -> Unit) {
        val base = RenditionGuard.snapshot()
        assertNull(base.rendition)
        val done = AtomicBoolean(false)
        val bad = AtomicReference<RenditionGuard.Snapshot?>(null)
        val reader = thread {
            while (!done.get() && bad.get() == null) {
                val s = RenditionGuard.snapshot()
                val switches = s.generation - base.generation
                val premiumByCount = switches % 2L == 1L
                // Each switch clears the URL cache in the same step, never after.
                val cacheInStep = (s.urlCacheGeneration - base.urlCacheGeneration).toLong() == switches
                if ((s.rendition == "premium") != premiumByCount || !cacheInStep) bad.set(s)
            }
        }
        repeat(ROUNDS) { round -> flip(round % 2 == 0) }
        done.set(true)
        reader.join()
        assertNull("a snapshot paired a count with the other setting: ${bad.get()}", bad.get())
        assertEquals(base.generation + ROUNDS, RenditionGuard.generation)
        assertFalse(AppSettings.youtubePremiumAudio.value)
    }

    private companion object {
        const val ROUNDS = 200
    }
}
