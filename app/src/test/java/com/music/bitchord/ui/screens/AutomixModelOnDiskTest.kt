package com.music.bitchord.ui.screens

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.music.bitchord.playback.smart.AutomixModels
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** The Automix model row's Delete goes once a delete from Missing leaves nothing on disk. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = Application::class)
class AutomixModelOnDiskTest {

    @get:Rule
    val compose = createComposeRule()

    @Test
    fun aDeleteThatLeavesTheStateMissingStillDropsTheDelete() {
        var onDisk = true
        var dialogOpen by mutableStateOf(false)
        var partial = false
        compose.setContent {
            partial = rememberModelOnDisk(AutomixModels.State.Missing, dialogOpen) { onDisk }
        }
        compose.runOnIdle { assertTrue(partial) }
        compose.runOnIdle { dialogOpen = true }
        // Confirmed: the dialog closes and the files go; the state is Missing again.
        compose.runOnIdle {
            dialogOpen = false
            onDisk = false
        }
        compose.runOnIdle { assertFalse(partial) }
    }
}
