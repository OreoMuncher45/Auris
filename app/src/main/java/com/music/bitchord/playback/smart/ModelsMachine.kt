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
 * the clock or settings; the caller reads those into [Env].
 *
 * Two invariants hold for every transition ([reduce]):
 * - The generation moves whenever the pair stops being usable, so a pass that
 *   saw the models ready on both sides of a loss is told apart however the
 *   loss was noticed.
 * - A timer or a transfer is answered only by its own token: a stale callback
 *   (a cancelled timer firing late, a transfer replaced) changes nothing.
 */
internal object ModelsMachine {

    /** What the settings row shows; [Phase.DOWNLOADING] carries no fraction (the caller adds it). */
    enum class Phase { MISSING, DOWNLOADING, READY, FAILED, DELETE_FAILED }

    /** A request kept while a transfer ran: merged flags, and the [generation] it was asked in. */
    data class Pending(val force: Boolean, val explicit: Boolean, val generation: Int)

    data class State(
        /** Both models verified on disk: the trackers may use them. */
        val ready: Boolean = false,
        /** A Delete left files behind; shown until a later Delete removes everything. */
        val deleteFailed: Boolean = false,
        /** The last fetch failed (and the pair is not ready): Retry is offered. */
        val failed: Boolean = false,
        /** Moves whenever the pair stops being usable (and on every Delete). */
        val generation: Int = 0,
        /** A transfer is running (reserved in the same step that starts it), whether a tap started it, and its token. */
        val transfer: Boolean = false,
        val transferExplicit: Boolean = false,
        val transferToken: Int = 0,
        /** The running transfer has started moving bytes. */
        val downloading: Boolean = false,
        val pending: Pending? = null,
        /** A tapped Download that offline mode cut short, owed a resume once online. */
        val resumeExplicit: Boolean = false,
        /** When the last fetch failed, 0 for none: automatic fetches wait out [RETRY_AFTER_MS] from it. */
        val failedAt: Long = 0L,
        /** The armed retry timer's token, or 0 for none. */
        val retryToken: Int = 0,
        /** The last token handed out, for timers and transfers alike. */
        val lastToken: Int = 0,
    ) {
        val phase: Phase
            get() = when {
                transfer && downloading -> Phase.DOWNLOADING
                deleteFailed -> Phase.DELETE_FAILED
                ready -> Phase.READY
                failed -> Phase.FAILED
                else -> Phase.MISSING
            }
    }

    /** The world as read when the event is applied. */
    data class Env(
        val automixOn: Boolean,
        /** The manual offline switch or the effective state: either holds. */
        val offline: Boolean,
        /** The Wi-Fi-only setting allows an automatic download on this connection. */
        val connectionAllows: Boolean,
        /**
         * Both models on disk and verified: hashed off the main thread before
         * the lock, then confirmed under it from known hashes (two stats), so
         * a Delete in between is seen.
         */
        val verified: Boolean,
        val now: Long,
    )

    enum class Outcome { SUCCESS, OFFLINE_STOP, HELD, FAILED }

    sealed interface Event {
        /** Launch: what is on disk, verified off the main thread. */
        data object Launched : Event
        /** A tap on Download / Retry ([explicit]), AutoMix or a tracker asking ([force] skips the cooldown). */
        data class Ask(val force: Boolean, val explicit: Boolean) : Event
        /** AutoMix or the connection changed; [wasOn] is AutoMix before this change. */
        data class SettingsChanged(val wasOn: Boolean) : Event
        /** Transfer [token] moved bytes. */
        data class Progress(val token: Int) : Event
        data class Ended(val token: Int, val outcome: Outcome) : Event
        /** A tracker found the pair no longer verifies. */
        data object Lost : Event
        /** The retry timer [token] is due. */
        data class RetryDue(val token: Int) : Event
        /** Settings' Delete was tapped; [Effect.DeleteFiles] or [Effect.RefuseDelete] answers. */
        data object DeleteAsked : Event
        /** The files were deleted; [anyLeft] could not be removed. [Env.verified] says whether what stayed is the whole pair. */
        data class Deleted(val anyLeft: Boolean) : Event
    }

    sealed interface Effect {
        data class StartTransfer(val explicit: Boolean, val token: Int) : Effect
        data class ArmRetry(val delayMs: Long, val token: Int) : Effect
        data object CancelRetry : Effect
        data object DeleteFiles : Effect
        data object RefuseDelete : Effect
    }

    /** After a failed fetch, how long a fetch nobody tapped for waits before trying again. */
    const val RETRY_AFTER_MS = 2 * 60_000L

    fun cooldownLeft(failedAt: Long, now: Long): Long =
        if (failedAt == 0L) 0L else (RETRY_AFTER_MS - (now - failedAt)).coerceAtLeast(0L)

    fun reduce(s: State, env: Env, event: Event): Pair<State, List<Effect>> {
        val (next, effects) = step(s, env, event)
        // However it was noticed, a pair that stops being usable does so in a
        // new generation, once.
        val moved = if (s.ready && !next.ready && next.generation == s.generation) {
            next.copy(generation = s.generation + 1, pending = null)
        } else {
            next
        }
        return moved to effects
    }

    private fun step(s: State, env: Env, event: Event): Pair<State, List<Effect>> = when (event) {
        Event.Launched -> settle(s, env) to emptyList()

        is Event.Ask -> ask(s, env, event.force, event.explicit)

        is Event.SettingsChanged -> {
            val resume = s.resumeExplicit && !env.offline
            when {
                // Switching AutoMix on is the listener asking now (past a
                // recent failure); a change of connection keeps the spacing. A
                // tapped Download that offline mode cut short is still theirs.
                env.automixOn -> ask(s, env, force = !event.wasOn || resume, explicit = resume)
                resume -> ask(s, env, force = true, explicit = true)
                else -> settle(s, env) to emptyList()
            }
        }

        is Event.Progress ->
            (if (s.transfer && event.token == s.transferToken) s.copy(downloading = true) else s) to emptyList()

        is Event.Ended ->
            if (!s.transfer || event.token != s.transferToken) s to emptyList() else ended(s, env, event.outcome)

        Event.Lost -> {
            // Not usable now, whether or not a download may run; [reduce] moves
            // the generation if it was.
            val lost = s.copy(ready = false)
            ask(lost, env.copy(verified = false), force = false, explicit = false)
        }

        is Event.RetryDue ->
            if (s.retryToken == 0 || event.token != s.retryToken) {
                s to emptyList()
            } else {
                ask(s.copy(retryToken = 0), env, force = false, explicit = false)
            }

        Event.DeleteAsked ->
            if (s.transfer) {
                s to listOf(Effect.RefuseDelete)
            } else {
                // Not usable from acceptance on, in a new generation; the files
                // go in the same locked step ([AutomixModels.delete]).
                s.copy(
                    ready = false,
                    generation = s.generation + 1,
                    resumeExplicit = false,
                    pending = null,
                    failed = false,
                    failedAt = 0L,
                    retryToken = 0,
                ) to listOf(Effect.CancelRetry, Effect.DeleteFiles)
            }

        is Event.Deleted -> s.copy(
            deleteFailed = event.anyLeft,
            // What stayed may still be the whole pair: usable, while the row
            // reports the failed Delete. The generation already moved.
            ready = event.anyLeft && env.verified,
        ) to emptyList()
    }

    /** The pair as found, outside any request: verified makes it ready; a known loss makes it not. */
    private fun settle(s: State, env: Env): State =
        if (s.transfer) s else s.copy(ready = env.verified, resumeExplicit = s.resumeExplicit && !env.verified)

    private fun ask(s: State, env: Env, force: Boolean, explicit: Boolean): Pair<State, List<Effect>> {
        // Any request, a tap, AutoMix's or a tracker's, waits for a running
        // transfer and is answered when it ends.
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
        // Already here: nothing to fetch, and nothing still owed.
        if (env.verified) return s.copy(ready = true, failed = false, resumeExplicit = false) to emptyList()
        val missing = s.copy(ready = false)
        when {
            // Only offline mode refuses a tap, and says so.
            explicit -> if (env.offline) return missing.copy(failed = true) to emptyList()
            // Nothing else fetches with AutoMix off: a tracker finding none
            // after Delete must not fetch what the listener just removed.
            !env.automixOn || env.offline || !env.connectionAllows -> return missing to emptyList()
        }
        if (!force && !explicit) {
            val wait = cooldownLeft(s.failedAt, env.now)
            if (wait > 0) {
                if (s.retryToken != 0) return missing to emptyList()
                val token = s.lastToken + 1
                return missing.copy(retryToken = token, lastToken = token) to listOf(Effect.ArmRetry(wait, token))
            }
        }
        val token = s.lastToken + 1
        return missing.copy(
            transfer = true,
            transferExplicit = explicit,
            transferToken = token,
            downloading = false,
            lastToken = token,
        ) to listOf(Effect.StartTransfer(explicit, token))
    }

    private fun ended(s: State, env: Env, outcome: Outcome): Pair<State, List<Effect>> {
        val explicit = s.transferExplicit
        var next = s.copy(transfer = false, transferExplicit = false, downloading = false)
        val effects = ArrayList<Effect>()
        val pending = next.pending?.takeIf { it.generation == next.generation }
        next = next.copy(pending = null)
        when (outcome) {
            // Checked again: one model can go while the other downloads.
            Outcome.SUCCESS -> next = next.copy(ready = env.verified, failed = !env.verified, failedAt = 0L)
            Outcome.FAILED -> {
                val token = next.lastToken + 1
                next = next.copy(ready = env.verified, failed = true, failedAt = env.now, retryToken = token, lastToken = token)
                effects += Effect.CancelRetry
                effects += Effect.ArmRetry(RETRY_AFTER_MS, token)
            }
            Outcome.OFFLINE_STOP, Outcome.HELD -> next = next.copy(ready = env.verified)
        }
        if (outcome == Outcome.FAILED) next = next.copy(resumeExplicit = false)
        // A tap is owed a resume when offline mode stopped it, or when it was
        // kept behind a transfer that ended with the device offline: replayed
        // now it would only fail, and the intent would be lost. Answered once
        // the connection is back ([Event.SettingsChanged]).
        val tapStopped = outcome == Outcome.OFFLINE_STOP && explicit
        val tapKeptOffline = pending?.explicit == true && env.offline
        if ((tapStopped || tapKeptOffline) && !next.ready) next = next.copy(resumeExplicit = true)
        // Then everything still asked for, in this same transition (so a
        // connection that came back before this end was handled is read here):
        // what was kept, a resume owed and now possible, and, after a stop that
        // was not a failure, AutoMix's own fetch, re-evaluated against the
        // connection as it is now.
        val resume = next.resumeExplicit && !env.offline
        val reEvaluate = outcome == Outcome.HELD || outcome == Outcome.OFFLINE_STOP
        if (pending != null || resume || (reEvaluate && !next.ready)) {
            val force = (pending?.force == true) || resume
            val tap = resume || (pending?.explicit == true && !env.offline)
            val (asked, more) = ask(next, env, force = force, explicit = tap)
            next = asked
            effects += more
        }
        return next to effects
    }
}
