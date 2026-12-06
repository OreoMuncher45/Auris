package com.music.bitchord.playback

import androidx.media3.common.PlaybackException
import java.io.IOException
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Recovery after a Premium switch reopens the track and keeps its substitute;
 * after a real failure it does what it always did.
 */
class RecoveryPolicyTest {

    /** As Media3 hands it over: the cache's refusal, wrapped as a source error. */
    private fun playbackError(cause: Throwable) =
        PlaybackException("source error", IOException("open failed", cause), PlaybackException.ERROR_CODE_IO_UNSPECIFIED)

    @Test
    fun aRenditionRestartKeepsTheSubstituteAndTheFrozenEntry() {
        val policy = RecoveryPolicy.forError(playbackError(RenditionGuard.RenditionChanged("vid")))

        assertTrue(policy.renditionRestart)
        assertFalse("not counted as a failed attempt", policy.countsAttempt)
        assertFalse("the substitute and upgrades are not refused", policy.mayRefuseAlternatives)
        assertFalse("not moved to YouTube, with YouTube on or off", policy.mayFallBackToYouTube)
        assertFalse("the frozen entry is kept", policy.discardsCache)
        assertFalse("the substitute's pin is kept, so no new race hands it to YouTube", policy.forgetsPin)
        assertFalse("an upgrade in flight or asked for is kept", policy.forgetsUpgrade)
        assertFalse("the working stream isn't swapped for a downloaded file", policy.mayUseDownloadedFile)
    }

    @Test
    fun aBrokenStreamIsStillRecoveredAsAFailure() {
        val policy = RecoveryPolicy.forError(playbackError(IOException("HTTP 403")))

        assertFalse(policy.renditionRestart)
        assertTrue(policy.countsAttempt)
        assertTrue(policy.mayRefuseAlternatives)
        assertTrue(policy.mayFallBackToYouTube)
        assertTrue(policy.discardsCache)
        assertTrue(policy.forgetsPin)
        assertTrue(policy.forgetsUpgrade)
        assertTrue(policy.mayUseDownloadedFile)
    }
}
