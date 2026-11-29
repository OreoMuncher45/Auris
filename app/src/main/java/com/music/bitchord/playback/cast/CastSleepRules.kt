package com.music.bitchord.playback.cast

/**
 * A stream volume the sleep timer could not put back, kept for the next play
 * on the same Cast session.
 *
 * It stays kept until the receiver accepts the restore: a play whose restore
 * is refused too would otherwise leave the stream silent with nothing left to
 * retry it. A record for another client (the session changed) is dropped
 * rather than applied, so an old level never reaches a new session.
 */
internal class DeferredVolumeRestore<C : Any> {
    private var pending: Pair<C, Double>? = null

    fun keep(owner: C, level: Double) {
        pending = owner to level
    }

    /** The record to restore on [current] now, or null; a record for another client is dropped. */
    fun dueFor(current: C?): Pair<C, Double>? {
        val record = pending ?: return null
        if (record.first !== current) {
            pending = null
            return null
        }
        return record
    }

    /**
     * The level a new fade on [current] must treat as the original: the one
     * still waiting to be restored, not the receiver's level, which an earlier
     * fade left turned down. Null when nothing is pending for this client.
     */
    fun originalFor(current: C?): Double? = pending?.takeIf { it.first === current }?.second

    /** The receiver answered [record]'s restore; kept unless it was accepted. */
    fun settled(record: Pair<C, Double>, accepted: Boolean) {
        if (accepted && pending === record) pending = null
    }

    /**
     * [current] accepted a restore to the original level: the record waiting
     * for it is settled. Only a restore, never a fade step, settles it.
     */
    fun acceptedFor(current: C?) {
        if (pending?.first === current) pending = null
    }

    fun clear() {
        pending = null
    }

    val isPending: Boolean get() = pending != null
}

/** What the sleep timer's confirmed-pause path does after the receiver answers. */
internal enum class SleepPauseAftermath {
    /** The client was replaced while the pause was in flight: unconfirmed, and nothing of the new session's is touched. */
    REPLACED,
    /** Paused, with a load still pending on this client: it is invalidated, and the receiver paused again. */
    CONFIRMED_DROPPING_LOAD,
    /** Paused, nothing pending. */
    CONFIRMED,
    /** Refused, and nothing newer changed the play intent: it is put back. */
    REFUSED_RESTORING_INTENT,
    /** Refused after a newer command or status: left as that one set it. */
    REFUSED,
}

internal fun sleepPauseAftermath(
    sameClient: Boolean,
    confirmed: Boolean,
    loadPending: Boolean,
    intentUnchanged: Boolean,
): SleepPauseAftermath = when {
    !sameClient -> SleepPauseAftermath.REPLACED
    confirmed && loadPending -> SleepPauseAftermath.CONFIRMED_DROPPING_LOAD
    confirmed -> SleepPauseAftermath.CONFIRMED
    intentUnchanged -> SleepPauseAftermath.REFUSED_RESTORING_INTENT
    else -> SleepPauseAftermath.REFUSED
}
