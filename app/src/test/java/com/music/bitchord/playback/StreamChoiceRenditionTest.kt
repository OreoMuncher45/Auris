package com.music.bitchord.playback

import android.app.Application
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.music.bitchord.data.sources.SourceStream
import com.music.bitchord.playback.smart.AutomixAnalysisSource
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * A YouTube pin belongs to the rendition its resolve started under: once
 * Premium is switched, an ordinary URL pinned earlier no longer serves the
 * track, so it can't fill the Premium entry with the ordinary encoding.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = Application::class)
class StreamChoiceRenditionTest {

    private val id = "rendition-pin"
    private var premium = false

    init {
        AutomixAnalysisSource.rendition = { if (premium) "premium" else null }
    }

    @After fun tearDown() {
        AutomixAnalysisSource.rendition = { null }
        StreamChoice.forget(id)
    }

    private fun switchTo(on: Boolean) {
        premium = on
        RenditionGuard.switched()
    }

    @Test
    fun aYouTubePinMadeBeforeASwitchIsDropped() {
        assertTrue(StreamChoice.remember(id, SourceStream("https://yt/ordinary"), substituted = false))

        switchTo(true)
        assertNull(StreamChoice.of(id))

        // The track is pinned afresh under Premium, and that pin stands.
        assertTrue(StreamChoice.remember(id, SourceStream("https://yt/premium"), substituted = false))
        assertEquals("https://yt/premium", StreamChoice.of(id)?.url)
    }

    @Test
    fun aPinFromAResolveRefusedForASwitchIsNotReusedByTheNextOpen() {
        // An ordinary open: Premium comes on while its resolve runs, and the
        // resolve pins the ordinary URL it found before the guard refuses it.
        assertThrows(RenditionGuard.RenditionChanged::class.java) {
            RenditionGuard.bound(id, id) {
                switchTo(true)
                StreamChoice.remember(id, SourceStream("https://yt/ordinary"), substituted = false)
            }
        }
        // The next open, under Premium, must not be served the ordinary URL.
        assertNull(StreamChoice.of(id))
        val url = RenditionGuard.bound(id, "$id#premium") {
            StreamChoice.remember(id, SourceStream("https://yt/premium"), substituted = false)
            StreamChoice.of(id)?.url
        }
        assertEquals("https://yt/premium", url)
    }

    @Test
    fun aSubstitutePinStandsWhateverTheRendition() {
        StreamChoice.remember(id, SourceStream("https://source/track"), substituted = true)

        switchTo(true)
        assertEquals("https://source/track", StreamChoice.of(id)?.url)
    }
}
