package com.music.bitchord

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.music.bitchord.auth.AuthStore
import com.music.bitchord.data.NetworkPolicy
import com.music.bitchord.data.settings.AppSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * A backup import restores the offline switch with everything else, and
 * before the settings that start network work: an import that turns Automix
 * on wakes the model download, which must find the network already closed.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = Application::class)
class OfflineModeImportTest {

    @Before fun setUp() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        AppSettings.init(app, AuthStore(app))
        AppSettings.setOfflineMode(false)
        AppSettings.setSmartFadeEnabled(false)
        NetworkPolicy.offline = false
    }

    @After fun tearDown() {
        AppSettings.importPrefs(emptyMap())
        AppSettings.setOfflineMode(false)
        AppSettings.setSmartFadeEnabled(false)
        NetworkPolicy.offline = false
    }

    @Test
    fun `an import restores offline mode and closes the network at once`() {
        AppSettings.importPrefs(mapOf("offline_mode" to true))
        assertTrue(AppSettings.offlineMode.value)
        assertTrue("the network layer must not wait a coroutine hop", NetworkPolicy.offline)
    }

    @Test
    fun `an import that turns Automix on finds offline mode already restored`() {
        var offlineWhenAutomixCameOn: Boolean? = null
        val watcher = CoroutineScope(Dispatchers.Unconfined)
        watcher.launch {
            AppSettings.smartFadeEnabled.collect { on ->
                if (on && offlineWhenAutomixCameOn == null) {
                    offlineWhenAutomixCameOn = AppSettings.offlineMode.value && NetworkPolicy.offline
                }
            }
        }
        try {
            AppSettings.importPrefs(mapOf("offline_mode" to true, "smart_fade_enabled" to true))
        } finally {
            watcher.cancel()
        }
        assertEquals(true, offlineWhenAutomixCameOn)
    }

    @Test
    fun `the collector's late turn never reopens what an import closed`() {
        // The collector may wake with a verdict captured before the import
        // ("online"); its turn recomputes from the sources rather than
        // applying that, so the import's "offline" stands.
        AppSettings.importPrefs(mapOf("offline_mode" to true))
        AppSettings.publishOffline()
        assertTrue(NetworkPolicy.offline)
        // And an import that turns it off is published just as directly.
        AppSettings.importPrefs(emptyMap())
        AppSettings.publishOffline()
        assertEquals(!AppSettings.streamingAvailable.value, NetworkPolicy.offline)
    }

    @Test
    fun `an import without offline mode turns it off`() {
        AppSettings.setOfflineMode(true)
        AppSettings.importPrefs(emptyMap())
        assertFalse(AppSettings.offlineMode.value)
    }
}
