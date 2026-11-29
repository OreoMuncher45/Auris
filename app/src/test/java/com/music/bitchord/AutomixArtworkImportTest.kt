package com.music.bitchord

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.music.bitchord.auth.AuthStore
import com.music.bitchord.data.settings.AppSettings
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** A backup with the wrong type under the AutoMix artwork keys reads as off, rather than failing every launch. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = Application::class)
class AutomixArtworkImportTest {

    @After fun tearDown() {
        AppSettings.importPrefs(emptyMap())
    }

    @Test
    fun `a string under the artwork keys reads as off and the settings still load`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        AppSettings.init(app, AuthStore(app))
        AppSettings.importPrefs(mapOf("automix_art_transition" to "true", "automix_mini_art_transition" to "1"))
        // The next launch reads the same file again.
        AppSettings.init(app, AuthStore(app))
        assertFalse(AppSettings.autoMixArtwork.value.artTransition)
        assertFalse(AppSettings.autoMixArtwork.value.miniPlayerTransition)
    }
}
