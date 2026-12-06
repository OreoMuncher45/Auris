package com.music.bitchord.playback

import android.app.Application
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.music.bitchord.data.sources.SourceStream
import com.music.bitchord.playback.smart.AutomixAnalysisSource
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * A YouTube pin belongs to the rendition it was made under: once Premium is
 * switched on, an ordinary URL pinned earlier no longer serves the track, so it
 * can't fill the Premium entry with the ordinary encoding.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = Application::class)
class StreamChoiceRenditionTest {

    private val id = "rendition-pin"

    @After fun tearDown() {
        AutomixAnalysisSource.rendition = { null }
        StreamChoice.forget(id)
    }

    @Test
    fun aYouTubePinMadeUnderAnotherRenditionIsDropped() {
        AutomixAnalysisSource.rendition = { null }
        assertTrue(StreamChoice.remember(id, SourceStream("https://yt/ordinary"), substituted = false))

        AutomixAnalysisSource.rendition = { "premium" }
        assertNull(StreamChoice.of(id))

        // The track is pinned afresh under Premium, and that pin stands.
        assertTrue(StreamChoice.remember(id, SourceStream("https://yt/premium"), substituted = false))
        assertEquals("https://yt/premium", StreamChoice.of(id)?.url)
    }

    @Test
    fun aSubstitutePinStandsWhateverTheRendition() {
        AutomixAnalysisSource.rendition = { null }
        StreamChoice.remember(id, SourceStream("https://source/track"), substituted = true)

        AutomixAnalysisSource.rendition = { "premium" }
        assertEquals("https://source/track", StreamChoice.of(id)?.url)
    }
}
