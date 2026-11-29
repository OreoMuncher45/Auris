package com.music.bitchord.playback

import com.music.bitchord.data.model.QueueEntryIdentity
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AutoMixVisualStateTest {
    private fun state(progress: Float, audioSeconds: Double) = AutoMixVisualState(
        generation = 1L,
        outgoing = track(0),
        incoming = track(1),
        phase = AutoMixVisualPhase.MIXING,
        audioSeconds = audioSeconds,
        artworkWindow = AutoMixArtworkWindow(startSeconds = 10.0, endSeconds = 12.0),
        artworkProgress = progress,
        sampledAtNanos = 1_000_000_000L,
    )

    private fun track(index: Int) = AutoMixVisualTrack(QueueEntryIdentity("m$index", null, 0), index, null)

    @Test
    fun noExtrapolationBeforeTheFeedReportsAStart() {
        // The sample sits just before the window; 100ms on would be inside it.
        val s = state(progress = 0f, audioSeconds = 9.95)
        assertEquals(0f, s.artworkProgressAt(1_100_000_000L))
    }

    @Test
    fun extrapolatesOnceTheFeedHasStarted() {
        val s = state(progress = 0.25f, audioSeconds = 10.5)
        val at = s.artworkProgressAt(1_100_000_000L)
        assertTrue(at > 0.25f, "expected progress ahead of the sample, was $at")
        assertEquals(0.3f, at, 0.001f)
    }

    @Test
    fun extrapolationStaysCapped() {
        val s = state(progress = 0.25f, audioSeconds = 10.5)
        val capped = ((10.5 + AutoMixArtworkTuning.MAX_PROGRESS_EXTRAPOLATION_SECONDS - 10.0) / 2.0).toFloat()
        assertEquals(capped, s.artworkProgressAt(5_000_000_000L), 0.001f)
    }
}
