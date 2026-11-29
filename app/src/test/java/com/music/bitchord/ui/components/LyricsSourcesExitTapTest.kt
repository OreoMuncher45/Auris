package com.music.bitchord.ui.components

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.music.bitchord.R
import com.music.bitchord.ui.components.menu.LocalMenuInteractive
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** The lyrics sources dialog's key row takes no tap while the dialog is leaving. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = Application::class)
class LyricsSourcesExitTapTest {

    @get:Rule
    val compose = createComposeRule()

    @Test
    fun theKeyRowIgnoresATapDuringTheExitAndTakesOneOtherwise() {
        val label = ApplicationProvider.getApplicationContext<Application>().getString(R.string.paxsenix_api_key)
        var interactive by mutableStateOf(false)
        var taps = 0
        compose.setContent {
            CompositionLocalProvider(LocalMenuInteractive provides interactive) {
                PaxSenixApiKeyRow(configured = false) { taps++ }
            }
        }
        compose.onNodeWithText(label).performClick()
        compose.runOnIdle { assertEquals(0, taps) }
        compose.runOnIdle { interactive = true }
        compose.onNodeWithText(label).performClick()
        compose.runOnIdle { assertEquals(1, taps) }
    }
}
