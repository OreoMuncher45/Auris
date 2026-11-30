package com.music.bitchord.playback.loopmix

import androidx.media3.common.Player

/**
 * Whether the queue still has the song a loop mix's decks were built for as
 * its next entry. Checked while the decks build, before the takeover and after
 * it until the handoff.
 */
internal object LoopNextEntry {
    /**
     * True while [liveNext] is the very entry [armed] holds, playing the same
     * stream or file ([samePlayable]: a finished download replaces an entry's
     * stream in place, and the decks were cut from the old one), and Repeat One
     * isn't holding the playing song: the player's next index ignores it, but
     * the song repeats instead of moving on.
     */
    fun <T : Any> stillArmed(repeatMode: Int, liveNext: T?, armed: T?, samePlayable: (T, T) -> Boolean): Boolean =
        repeatMode != Player.REPEAT_MODE_ONE && liveNext != null && armed != null && samePlayable(armed, liveNext)

    enum class EditVerdict { KEEP, DISARM, SETTLE }

    /**
     * What a queue edit does to a loop mix in flight, decided in the edit's own
     * callback: nothing while the armed entry is still next (an append) or once
     * the incoming song has the session; disarmed, with the song untouched,
     * before the outgoing sink takes over; settled onto the playing song at the
     * mix's position once it has (the decks are for the entry that moved).
     */
    fun onQueueEdit(running: Boolean, tookOver: Boolean, handedOff: Boolean, stillArmed: Boolean): EditVerdict = when {
        handedOff || stillArmed -> EditVerdict.KEEP
        running || tookOver -> EditVerdict.SETTLE
        else -> EditVerdict.DISARM
    }
}
