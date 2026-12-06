package com.music.bitchord.playback

/**
 * What [PlaybackService]'s recovery does about a playback error, apart from
 * the service so it can be checked on its own.
 *
 * A rendition restart ([RenditionGuard.RenditionChanged]: Premium switched on
 * or off, and the entry this play opened on refused a refill of the other
 * encoding) is not the stream failing. The track is reopened at the same
 * position under the key the settings name now, and nothing a failure does
 * happens: no attempt is counted, the substitute and upgrades playing it are
 * not refused, it is not moved to YouTube or to a downloaded file, its pin
 * and its quality upgrade are kept, and the frozen entry, which holds good
 * bytes of the other rendition, is not discarded.
 */
internal data class RecoveryPolicy(
    val renditionRestart: Boolean,
) {
    /** Whether this failure counts against the track's attempts. */
    val countsAttempt: Boolean get() = !renditionRestart

    /** Whether a substitute or upgrade it was playing may be refused for the track. */
    val mayRefuseAlternatives: Boolean get() = !renditionRestart

    /** Whether a failed substitute may be rebuilt as an explicit YouTube request. */
    val mayFallBackToYouTube: Boolean get() = !renditionRestart

    /** Whether the track's cache entry is discarded before the retry. */
    val discardsCache: Boolean get() = !renditionRestart

    /**
     * Whether the track's stream pin is let go, so the retry resolves afresh.
     * Kept on a rendition restart: a substitute's pin still names the working
     * stream (a YouTube pin from before the switch already stands no more,
     * see StreamChoice), and a fresh race could hand the track to YouTube.
     */
    val forgetsPin: Boolean get() = !renditionRestart

    /** Whether the track's quality upgrade (in flight, or asked for) is dropped with its entry. */
    val forgetsUpgrade: Boolean get() = !renditionRestart

    /** Whether a downloaded copy may replace the stream that failed. */
    val mayUseDownloadedFile: Boolean get() = !renditionRestart

    companion object {
        fun forError(error: Throwable): RecoveryPolicy = RecoveryPolicy(
            renditionRestart = generateSequence(error) { it.cause }.any { it is RenditionGuard.RenditionChanged },
        )
    }
}
