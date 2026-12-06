package com.music.bitchord.playback

import com.music.bitchord.data.innertube.YOUTUBE_PREMIUM_RENDITION
import com.music.bitchord.playback.smart.AutomixAnalysisSource
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong

/**
 * Keeps YouTube's renditions (the ordinary Opus and Premium's higher rung,
 * different encodings of one recording) in their own cache entries at the
 * moment bytes are fetched, not only when the key is chosen.
 *
 * A key is chosen when an open starts; the stream behind it is resolved a
 * little later, and Premium can be switched in between, or on and back off
 * while a resolve runs. Either way the bytes fetched could be the other
 * rendition's, written into an entry that holds this one's. [generation]
 * counts every switch, so a flip that ends where it started is still seen.
 */
object RenditionGuard {
    private val switches = AtomicLong()

    /** How many times the rendition has been switched; read before and after a resolve. */
    val generation: Long get() = switches.get()

    /** The generation the [bound] resolve running on this thread started under. */
    private val resolveStart = ThreadLocal<Long?>()

    /**
     * The generation a pin made now belongs to: the one the resolve producing
     * it started under, when it runs inside [bound], else the current one. A
     * pin labelled with a switch it predates would let a later open reuse the
     * other rendition's URL; see StreamChoice.
     */
    fun pinGeneration(): Long = resolveStart.get() ?: generation

    /** Guards a switch against [snapshot]: the setting and the count change together. */
    private val lock = Any()

    /**
     * Switches the rendition the resolver serves (Premium on or off): [apply]
     * changes the setting, and the count goes up in the same step. A [snapshot]
     * taken by a resolve sees both before or both after, never one of each, so
     * no pin can carry the new count for the old setting's URL.
     */
    fun switch(apply: () -> Unit) {
        synchronized(lock) {
            apply()
            switches.incrementAndGet()
        }
    }

    /** A switch with nothing else to apply; for a rendition read from elsewhere, and tests. */
    fun switched() = switch {}

    /** The count and the rendition served, read together; see [switch]. */
    fun snapshot(): Snapshot = synchronized(lock) { Snapshot(switches.get(), AutomixAnalysisSource.rendition()) }

    /** See [snapshot]. */
    data class Snapshot(val generation: Long, val rendition: String?)

    /**
     * The rendition the player's own YouTube entry [key] for [videoId] stands
     * for, or null for any other key (a substitution bucket, an upgrade's, the
     * analyser's copy), which the guard leaves alone.
     */
    fun renditionOfKey(videoId: String, key: String): Own? = when (key) {
        AutomixAnalysisSource.playbackKey(videoId, null) -> Own(null)
        AutomixAnalysisSource.playbackKey(videoId, YOUTUBE_PREMIUM_RENDITION) -> Own(YOUTUBE_PREMIUM_RENDITION)
        else -> null
    }

    /** The player's own YouTube entry, for [rendition] (null: the ordinary one). */
    data class Own(val rendition: String?)

    /**
     * Throws when the stream [resolve] returns may not be [key]'s rendition:
     * the rendition served now is not the key's, or it was switched while
     * [resolve] ran. The open fails before anything is written, and the
     * player's recovery reopens under the key the settings name now.
     */
    fun <T> bound(videoId: String, key: String?, resolve: () -> T): T {
        val own = key?.let { renditionOfKey(videoId, it) } ?: return resolve()
        val before = snapshot()
        if (before.rendition != own.rendition) throw RenditionChanged(videoId)
        val outer = resolveStart.get()
        resolveStart.set(before.generation)
        val resolved = try {
            resolve()
        } finally {
            resolveStart.set(outer)
        }
        if (snapshot() != before) throw RenditionChanged(videoId)
        return resolved
    }

    /** The rendition moved under an open: refused, so no entry mixes two encodings. */
    class RenditionChanged(videoId: String) :
        IOException("YouTube rendition changed while $videoId was opening; reopening under the current one")
}
