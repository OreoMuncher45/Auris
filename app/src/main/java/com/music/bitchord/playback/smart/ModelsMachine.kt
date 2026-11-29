package com.music.bitchord.playback.smart

/**
 * Every decision [AutomixModels] makes, as one pure function: the models'
 * state, what the world looks like right now ([Env]), and what just happened
 * ([Event]) give the next state and what to do about it ([Effect]).
 *
 * [AutomixModels] applies each event through one lock-guarded transition, so
 * two events never interleave: a stop and the connection coming back are
 * ordered one way or the other, and each case is decided here, where the
 * table-driven test can see it. Nothing in here touches files, the network,
 * the clock or settings; the caller reads those into [Env] under the lock.
 */
internal object ModelsMachine {

    /** What the settings row shows; [Phase.DOWNLOADING] carries no fraction (the caller adds it). */
    enum class Phase { MISSING, DOWNLOADING, READY, FAILED, DELETE_FAILED }

    /** A request kept while a transfer ran: merged flags, and the [generation] it was asked in. */
    data class Pending(val force: Boolean, val explicit: Boolean, val generation: Int)

    data class State(
        val phase: Phase = Phase.MISSING,
        /** After a Delete that left files: whether they are still the whole, verified pair. */
        val survivorsUsable: Boolean = false,
        /** Moves on every Delete and every confirmed loss; a pass that saw it move ran (partly) without the models. */
        val generation: Int = 0,
        /** A transfer is running, and whether a tap started it. */
        val transfer: Boolean = false,
        val transferExplicit: Boolean = false,
        val pending: Pending? = null,
        /** A tapped Download that offline mode cut short, owed a resume once online. */
        val resumeExplicit: Boolean = false,
        /** When the last fetch failed, 0 for none: automatic fetches wait out [RETRY_AFTER_MS] from it. */
        val failedAt: Long = 0L,
        /** A retry timer is armed for the current [generation]. */
        val retryArmed: Boolean = false,
    ) {
        /** Whether the trackers may use the models: Ready, or an intact pair a failed Delete left. */
        val ready: Boolean get() = phase == Phase.READY || (phase == Phase.DELETE_FAILED && survivorsUsable)
    }

    /** The world as read under the lock when the event is applied. */
    data class Env(
        val automixOn: Boolean,
        val offline: Boolean,
        /** The Wi-Fi-only setting allows an automatic download on this connection. */
        val connectionAllows: Boolean,
        /** Both models on disk and verified (as far as the caller may check on its thread). */
        val verified: Boolean,
        val now: Long,
    )

    enum class Outcome { SUCCESS, OFFLINE_STOP, HELD, FAILED }

    sealed interface Event {
        /** Launch: what is on disk, verified off the main thread. */
        data class Launched(val verified: Boolean) : Event
        /** A tap on Download / Retry ([explicit]), AutoMix or a tracker asking ([force] skips the cooldown). */
        data class Ask(val force: Boolean, val explicit: Boolean) : Event
        /** AutoMix or the connection changed; [wasOn] is AutoMix before this change. */
        data class SettingsChanged(val wasOn: Boolean) : Event
        /** The running transfer reported progress. */
        data object Progress : Event
        data class Ended(val outcome: Outcome) : Event
        /** A tracker found the pair no longer verifies. */
        data object Lost : Event
        /** The retry armed in [generation] is due. */
        data class RetryDue(val generation: Int) : Event
        /** Settings' Delete was tapped; [Effect.DeleteFiles] or [Effect.RefuseDelete] answers. */
        data object DeleteAsked : Event
        /** The files were deleted; [anyLeft] could not be removed, [survivorsVerified] whether what stayed is the whole pair. */
        data class Deleted(val anyLeft: Boolean, val survivorsVerified: Boolean) : Event
    }

    sealed interface Effect {
        data class StartTransfer(val explicit: Boolean) : Effect
        data class ArmRetry(val delayMs: Long, val generation: Int) : Effect
        data object CancelRetry : Effect
        data object DeleteFiles : Effect
        data object RefuseDelete : Effect
    }

    /** After a failed fetch, how long a fetch nobody tapped for waits before trying again. */
    const val RETRY_AFTER_MS = 2 * 60_000L

    fun cooldownLeft(failedAt: Long, now: Long): Long =
        if (failedAt == 0L) 0L else (RETRY_AFTER_MS - (now - failedAt)).coerceAtLeast(0L)

    fun reduce(s: State, env: Env, event: Event): Pair<State, List<Effect>> = when (event) {
        is Event.Launched ->
            (if (event.verified && !s.transfer) s.copy(phase = Phase.READY) else s) to emptyList()

        is Event.Ask -> ask(s, env, event.force, event.explicit)

        is Event.SettingsChanged -> {
            val resume = s.resumeExplicit && !env.offline
            when {
                // Switching AutoMix on is the listener asking now (past a
                // recent failure); a change of connection keeps the spacing. A
                // tapped Download that offline mode cut short is still theirs.
                env.automixOn -> ask(s, env, force = !event.wasOn || resume, explicit = resume)
                resume -> ask(s, env, force = true, explicit = true)
                else -> s to emptyList()
            }
        }

        Event.Progress ->
            (if (s.transfer) s.copy(phase = Phase.DOWNLOADING) else s) to emptyList()

        is Event.Ended -> ended(s, env, event.outcome)

        Event.Lost ->
            if (!s.ready) {
                ask(s, env, force = false, explicit = false)
            } else {
                // No longer usable, whether or not a download may run, and in
                // a new generation, so a repair during a pass cannot hide it.
                // A failed Delete keeps its state: there are still files to remove.
                val lost = s.copy(
                    generation = s.generation + 1,
                    survivorsUsable = false,
                    phase = if (s.phase == Phase.READY) Phase.MISSING else s.phase,
                    pending = null,
                    retryArmed = false,
                )
                val (next, effects) = ask(lost, env, force = false, explicit = false)
                next to (listOf(Effect.CancelRetry) + effects)
            }

        is Event.RetryDue ->
            if (event.generation != s.generation || !s.retryArmed) {
                s to emptyList()
            } else {
                ask(s.copy(retryArmed = false), env, force = false, explicit = false)
            }

        Event.DeleteAsked ->
            if (s.transfer) {
                s to listOf(Effect.RefuseDelete)
            } else {
                s.copy(
                    generation = s.generation + 1,
                    resumeExplicit = false,
                    pending = null,
                    failedAt = 0L,
                    retryArmed = false,
                ) to listOf(Effect.CancelRetry, Effect.DeleteFiles)
            }

        is Event.Deleted -> s.copy(
            phase = if (event.anyLeft) Phase.DELETE_FAILED else Phase.MISSING,
            survivorsUsable = event.anyLeft && event.survivorsVerified,
        ) to emptyList()
    }

    private fun ask(s: State, env: Env, force: Boolean, explicit: Boolean): Pair<State, List<Effect>> {
        if (s.transfer) {
            val kept = s.pending
            return s.copy(
                pending = Pending(
                    force = force || kept?.force == true,
                    explicit = explicit || kept?.explicit == true,
                    generation = s.generation,
                ),
            ) to emptyList()
        }
        if (env.verified) return s.copy(phase = Phase.READY, survivorsUsable = false) to emptyList()
        when {
            // Only offline mode refuses a tap, and says so.
            explicit -> if (env.offline) return s.copy(phase = Phase.FAILED) to emptyList()
            // Nothing else fetches with AutoMix off: a tracker finding none
            // after Delete must not fetch what the listener just removed.
            !env.automixOn || env.offline || !env.connectionAllows -> return s to emptyList()
        }
        if (!force && !explicit) {
            val wait = cooldownLeft(s.failedAt, env.now)
            if (wait > 0) {
                return if (s.retryArmed) {
                    s to emptyList()
                } else {
                    s.copy(retryArmed = true) to listOf(Effect.ArmRetry(wait, s.generation))
                }
            }
        }
        return s.copy(transfer = true, transferExplicit = explicit) to listOf(Effect.StartTransfer(explicit))
    }

    private fun ended(s: State, env: Env, outcome: Outcome): Pair<State, List<Effect>> {
        val explicit = s.transferExplicit
        var next = s.copy(transfer = false, transferExplicit = false)
        val effects = ArrayList<Effect>()
        when (outcome) {
            Outcome.SUCCESS -> next = next.copy(
                phase = Phase.READY,
                survivorsUsable = false,
                failedAt = 0L,
                resumeExplicit = false,
            )
            Outcome.OFFLINE_STOP -> next = next.copy(
                phase = if (env.verified) Phase.READY else Phase.MISSING,
                resumeExplicit = next.resumeExplicit || explicit,
            )
            Outcome.HELD -> next = next.copy(phase = if (env.verified) Phase.READY else Phase.MISSING)
            Outcome.FAILED -> {
                next = next.copy(phase = Phase.FAILED, failedAt = env.now, resumeExplicit = false, retryArmed = true)
                effects += Effect.CancelRetry
                effects += Effect.ArmRetry(RETRY_AFTER_MS, next.generation)
            }
        }
        // What was asked for while it ran, if still this generation's (a
        // Delete since drops it). Then an interrupted tap, if the connection
        // is already back: read here, under the same lock as the change, so
        // the comeback cannot fall between the stop and this check.
        val pending = next.pending?.takeIf { it.generation == next.generation }
        next = next.copy(pending = null)
        val resume = next.resumeExplicit && !env.offline
        if (pending != null || resume) {
            val (asked, more) = ask(
                next,
                env,
                force = (pending?.force == true) || resume,
                explicit = (pending?.explicit == true) || resume,
            )
            next = asked
            effects += more
        }
        return next to effects
    }
}
