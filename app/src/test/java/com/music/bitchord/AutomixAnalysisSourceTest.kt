package com.music.bitchord

import com.music.bitchord.data.sources.SourceConfig
import com.music.bitchord.data.sources.SourceKind
import com.music.bitchord.data.sources.SourceRegistry
import com.music.bitchord.playback.smart.AutomixAnalysisSource
import com.music.bitchord.playback.QualityUpgrade
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Test

class AutomixAnalysisSourceTest {

    private val before = SourceRegistry.configs.value

    @After
    fun restore() {
        SourceRegistry.configs.value = before
    }

    @Test
    fun `YouTube analysis accepts only its canonical Opus cache key`() {
        assertTrue(AutomixAnalysisSource.isCanonicalYouTubeRendition("video", "video", servedByYouTube = true))
        assertFalse(AutomixAnalysisSource.isCanonicalYouTubeRendition("video", "video#alt", servedByYouTube = true))
        assertFalse(AutomixAnalysisSource.isCanonicalYouTubeRendition("video", "video#hifi", servedByYouTube = true))
    }

    @Test
    fun `a substitute filed under the plain key is not taken for YouTube's copy`() {
        // Substitution off, a JioSaavn pin still served: its bytes land under
        // the plain key, and only the entry's origin says so.
        assertFalse(AutomixAnalysisSource.isCanonicalYouTubeRendition("video", "video", servedByYouTube = false))
        assertFalse(AutomixAnalysisSource.isAnalysisRendition("video", "video", servedByYouTube = false))
        assertTrue(AutomixAnalysisSource.isAnalysisRendition("video", "video", servedByYouTube = true))
    }

    @Test
    fun `the analyser's own Opus copy counts as the canonical rendition`() {
        val key = AutomixAnalysisSource.analysisCacheKey("video")
        assertTrue(key == "video#analysis")
        // Trusted by name: only YouTube's Opus read ever fills it.
        assertTrue(AutomixAnalysisSource.isCanonicalYouTubeRendition("video", key, servedByYouTube = false))
        assertFalse(AutomixAnalysisSource.isCanonicalYouTubeRendition("other", key, servedByYouTube = true))
    }

    @Test
    fun `the analysis round's substitute copy is never taken for the canonical one`() {
        val key = AutomixAnalysisSource.analysisSubstituteKey("video")
        assertFalse(key == AutomixAnalysisSource.analysisCacheKey("video"))
        assertFalse(AutomixAnalysisSource.isCanonicalYouTubeRendition("video", key, servedByYouTube = true))
        // Still readable, as a substitute: that is what the fallback is for.
        assertTrue(AutomixAnalysisSource.isAnalysisRendition("video", key, servedByYouTube = false))
        assertTrue(AutomixAnalysisSource.isAnalysisSubstitute("video", key))
        assertFalse(AutomixAnalysisSource.isAnalysisSubstitute("video", "video#analysis"))
        assertFalse(AutomixAnalysisSource.isAnalysisRendition("video", "video#hifi", servedByYouTube = true))
        assertFalse(AutomixAnalysisSource.isAnalysisRendition("other", key, servedByYouTube = true))
        // And the cache reads it as a substitute too, so the aligner does.
        assertTrue(com.music.bitchord.playback.AudioCache.isAltKey(key))
    }

    @Test
    fun `an analysis copy's key names the video it was fetched for`() {
        assertTrue(AutomixAnalysisSource.videoIdOfAnalysisKey(AutomixAnalysisSource.analysisCacheKey("video")) == "video")
        assertTrue(AutomixAnalysisSource.videoIdOfAnalysisKey(AutomixAnalysisSource.analysisSubstituteKey("video")) == "video")
        assertTrue(AutomixAnalysisSource.videoIdOfAnalysisKey("video") == null)
        assertTrue(AutomixAnalysisSource.videoIdOfAnalysisKey("video#alt2") == null)
        assertTrue(AutomixAnalysisSource.videoIdOfAnalysisKey("#analysis") == null)
    }

    @Test
    fun `youtube switched off still leaves the analysis reachable`() {
        SourceRegistry.configs.value = listOf(
            SourceConfig(kind = SourceKind.YOUTUBE, enabled = false),
        )
        assertFalse(SourceRegistry.youtubeEnabled())
        assertTrue(SourceRegistry.youtubeAnalysisEnabled())
    }

    @Test
    fun `no youtube row means no analysis either`() {
        SourceRegistry.configs.value = listOf(
            SourceConfig(kind = SourceKind.ADDON),
        )
        assertFalse(SourceRegistry.youtubeAnalysisEnabled())
        assertFalse(SourceRegistry.youtubeEnabled())
    }

    @Test
    fun `analysis URI asks the resolver to bypass playback substitutions`() {
        assertTrue(AutomixAnalysisSource.opusUri("video").contains("v=video&automix_opus=1"))
        assertTrue(AutomixAnalysisSource.requestsYouTubeOpus("1"))
        assertFalse(AutomixAnalysisSource.requestsYouTubeOpus(null))
        assertFalse(AutomixAnalysisSource.requestsYouTubeOpus("0"))
    }

    @Test
    fun `second quality upgrade gets a new rendition marker`() {
        val jio = QualityUpgrade.upgradedUri("bitchord://watch?v=video")
        val lossless = QualityUpgrade.upgradedUri(jio)
        assertTrue(jio.endsWith("q=hifi"))
        assertTrue(lossless.endsWith("q=hifi-2"))
    }
}
