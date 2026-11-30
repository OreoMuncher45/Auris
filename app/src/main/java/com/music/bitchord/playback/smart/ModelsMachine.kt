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
        /**
         * A transfer's end whose pair was UNKNOWN: the outcome (and whether a
         * tap started it), finished once [Effect.Reverify] answers.
         */
        val endAwaiting: Outcome? = null,
        val endAwaitingExplicit: Boolean = false,
        /** The generation [endAwaiting] belongs to: one a Delete or a loss overtook is not finished. */
        val endAwaitingGeneration: Int = 0,
    ) {
        /** A transfer runs, or one's end still waits for its answer: nothing else starts meanwhile. */
        val busy: Boolean get() = transfer || endAwaiting != null
        val phase: Phase
            get() = when {
                transfer && downloading -> Phase.DOWNLOADING
                deleteFailed -> Phase.DELETE_FAILED
                ready -> Phase.READY
                failed -> Phase.FAILED
                else -> Phase.MISSING
            }
    }

    /**
     * What the known hashes say of the pair. [UNKNOWN] is a file that changed
     * since it was hashed (or was never hashed): neither ready nor a confirmed
     * loss, so it is verified again in the background ([Effect.Reverify]).
     */
    enum class Verification { YES, NO, UNKNOWN }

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
        val verification: Verification,
        val now: Long,
    ) {
        val verified: Boolean get() = verification == Verification.YES
    }

    enum class Outcome { SUCCESS, OFFLINE_STOP, HELD, FAILED }

    sealed interface Event {
        /** Launch, or a background re-verification: the pair as found, then anything kept for it. */
        data object Launched : Event
        /**
         * A tap on Download / Retry ([explicit]), AutoMix or a tracker asking
         * ([force] skips the cooldown). [generation] is the one it was asked in,
         * when it travelled (a tap is verified on a worker first): one that a
         * Delete or a loss overtook is dropped.
         */
        data class Ask(
            val force: Boolean,
            val explicit: Boolean,
            val generation: Int? = null,
            /**
             * Offline mode as it was when the tap was made: a tap made offline
             * is refused even if the connection is back by the time it is
             * applied, rather than going out as an explicit download that
             * skips the Wi-Fi-only rule.
             */
            val offlineAtTap: Boolean = false,
        ) : Event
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
        /** Hash the pair again on a worker and settle it ([Event.Launched]). */
        data object Reverify : Effect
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
            val gen = s.generation + 1
            // A request kept by this very step goes with it into the new
            // generation (it was asked after the loss, not before); one kept
            // earlier is from the generation that just ended and is dropped.
            val kept = next.pending?.takeIf { it != s.pending }?.copy(generation = gen)
            next.copy(generation = gen, pending = kept)
        } else {
            next
        }
        return moved to effects
    }

    private fun step(s: State, env: Env, event: Event): Pair<State, List<Effect>> = when (event) {
        Event.Launched -> launched(s, env)

        is Event.Ask ->
            if (event.generation != null && event.generation != s.generation) {
                s to emptyList()
            } else {
                when {
                    // Made online, applied once offline mode had come on: the
                    // listener asked while it could still go out, so it is owed
                    // a resume (as a kept tap answered offline is), not failed.
                    // Behind a running transfer (or an end awaiting its answer)
                    // it is kept, so that end settles it after its own outcome
                    // and an explicit failure there does not clear it.
                    event.explicit && !event.offlineAtTap && env.offline && !env.verified && s.busy ->
                        keep(s, event.force, explicit = true) to emptyList()
                    // Otherwise the pair is not usable now ([reduce] moves the
                    // generation if it was ready) and the resume is owed.
                    event.explicit && !event.offlineAtTap && env.offline && !env.verified ->
                        s.copy(ready = false, resumeExplicit = true) to
                            (if (env.verification == Verification.UNKNOWN) listOf(Effect.Reverify) else emptyList())
                    else -> ask(s, env.copy(offline = env.offline || (event.explicit && event.offlineAtTap)), event.force, event.explicit)
                }
            }

        is Event.SettingsChanged -> {
            val resume = s.resumeExplicit && !env.offline
            when {
                // Switching AutoMix on is the listener asking now (past a
                // recent failure); a change of connection keeps the spacing. A
                // tapped Download that offline mode cut short is still theirs.
                env.automixOn -> ask(s, env, force = !event.wasOn || resume, explicit = resume)
                resume -> ask(s, env, force = true, explicit = true)
                // AutoMix off with nothing owed: the pair as found. While a
                // transfer runs nothing changes; its end re-evaluates.
                else -> launched(s, env)
            }
        }

        is Event.Progress ->
            (if (s.transfer && event.token == s.transferToken) s.copy(downloading = true) else s) to emptyList()

        is Event.Ended ->
            if (!s.transfer || event.token != s.transferToken) s to emptyList() else ended(s, env, event.outcome)

        Event.Lost ->
            if (env.verified) {
                // Reported before the lock, but the pair checks out under it: a
                // download finished in between. It stays ready; the generation
                // still moves, so the pass that saw the loss is not taken for a
                // model-backed one.
                // Nothing owns the outcome (no transfer, no end awaiting its
                // answer): the pair is usable now, not only once something
                // else asks.
                val moved = s.copy(generation = s.generation + 1, pending = null)
                (if (s.busy) moved else moved.copy(ready = true, failed = false, resumeExplicit = false)) to emptyList()
            } else {
                // Not usable now, whether or not a download may run; [reduce]
                // moves the generation if it was.
                // The locked reading as it is: NO goes on to a fetch (where
                // allowed); UNKNOWN (a file changed again since) is checked
                // first rather than fetched over.
                val lost = s.copy(ready = false)
                ask(lost, env, force = false, explicit = false)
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
                    // A transfer's end still waiting for its answer is
                    // dropped: its resume and retry were for the models removed.
                    endAwaiting = null,
                    endAwaitingExplicit = false,
                ) to listOf(Effect.CancelRetry, Effect.DeleteFiles)
            }

        is Event.Deleted -> s.copy(
            deleteFailed = event.anyLeft,
            // What stayed may still be the whole pair: usable, while the row
            // reports the failed Delete. The generation already moved.
            ready = event.anyLeft && env.verified,
        ) to emptyList()
    }

    /**
     * The pair as found, outside any request: verified makes it ready, a known
     * loss makes it not, and unknown asks for another check. Then what was kept
     * waiting for that check (a request that found the pair unknown) is asked.
     */
    private fun launched(s: State, env: Env): Pair<State, List<Effect>> {
        if (s.transfer) return s to emptyList()
        if (env.verification == Verification.UNKNOWN) return s.copy(ready = false) to listOf(Effect.Reverify)
        // A transfer's end that waited for this answer is finished now, as it
        // would have been: a success that does not verify fails and retries;
        // an owed resume goes ahead.
        s.endAwaiting?.let { outcome ->
            val cleared = s.copy(endAwaiting = null, endAwaitingExplicit = false)
            if (s.endAwaitingGeneration != s.generation) return launched(cleared, env)
            return finishEnd(cleared, env, outcome, s.endAwaitingExplicit)
        }
        val settled = s.copy(
            ready = env.verified,
            failed = s.failed && !env.verified,
            resumeExplicit = s.resumeExplicit && !env.verified,
        )
        val kept = settled.pending?.takeIf { it.generation == settled.generation }
            ?: return settled.copy(pending = null) to emptyList()
        // A tap accepted online, answered after offline mode came on: owed a
        // resume, not failed as a tap made offline would be.
        if (kept.explicit && env.offline && !env.verified) {
            return settled.copy(pending = null, resumeExplicit = true) to emptyList()
        }
        return ask(settled.copy(pending = null), env, kept.force, kept.explicit)
    }

    private fun keep(s: State, force: Boolean, explicit: Boolean): State {
        val kept = s.pending
        return s.copy(
            pending = Pending(
                force = force || kept?.force == true,
                explicit = explicit || kept?.explicit == true,
                generation = s.generation,
            ),
        )
    }

    private fun ask(s: State, env: Env, force: Boolean, explicit: Boolean): Pair<State, List<Effect>> {
        // A tap made offline is refused at once, as Download / Retry always
        // has been: it is never kept, and a running transfer is left alone
        // (offline mode stops that on its own, owing a resume to a tap that
        // started it). A tap kept while online keeps its intent; see [ended].
        if (explicit && env.offline) {
            return when {
                env.verified -> if (s.transfer) s to emptyList() else s.copy(ready = true, failed = false, resumeExplicit = false) to emptyList()
                // Reported as offline (failed) without touching a running
                // transfer; a pair not known either way is checked again, so a
                // valid one is not left reported as failed.
                env.verification == Verification.UNKNOWN ->
                    (if (s.transfer) s.copy(failed = true) else s.copy(ready = false, failed = true)) to listOf(Effect.Reverify)
                s.transfer -> s.copy(failed = true) to emptyList()
                else -> s.copy(ready = false, failed = true) to emptyList()
            }
        }
        // Any other request, a tap, AutoMix's or a tracker's, waits for a
        // running transfer (or one whose end awaits its answer) and is
        // answered when that end is finished: one completion at a time.
        if (s.busy) return keep(s, force, explicit) to emptyList()
        // Already here: nothing to fetch, and nothing still owed.
        if (env.verified) return s.copy(ready = true, failed = false, resumeExplicit = false) to emptyList()
        // Not known either way (a file changed since its hash): checked again
        // first, with the request kept for the answer.
        if (env.verification == Verification.UNKNOWN) {
            return keep(s.copy(ready = false), force, explicit) to listOf(Effect.Reverify)
        }
        val missing = s.copy(ready = false)
        when {
            explicit -> Unit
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
        // A request kept for this generation is served by this transfer too
        // (as a tap, if it was one): consumed here, so the transfer's end can't
        // replay what it already served. A tap made while it runs is kept anew.
        val asTap = explicit || s.pending?.takeIf { it.generation == s.generation }?.explicit == true
        return missing.copy(
            transfer = true,
            transferExplicit = asTap,
            transferToken = token,
            downloading = false,
            lastToken = token,
            pending = null,
            // A tapped transfer is what was owed: consumed here, so a settings
            // change while it runs does not ask for it again. Another offline
            // stop owes it anew; a second tap waits in [State.pending].
            resumeExplicit = s.resumeExplicit && !asTap,
        ) to listOf(Effect.StartTransfer(asTap, token))
    }

    private fun ended(s: State, env: Env, outcome: Outcome): Pair<State, List<Effect>> {
        val explicit = s.transferExplicit
        // The reservation, token and progress go first, so anything asked
        // below starts its own transfer rather than queueing behind this one.
        val next = s.copy(transfer = false, transferExplicit = false, downloading = false)
        // Not known either way: neither ready nor a failure yet. The outcome
        // waits for the answer ([launched] finishes it), and so does what was kept.
        if (env.verification == Verification.UNKNOWN) {
            return next.copy(
                ready = false,
                endAwaiting = outcome,
                endAwaitingExplicit = explicit,
                endAwaitingGeneration = next.generation,
            ) to listOf(Effect.Reverify)
        }
        return finishEnd(next, env, outcome, explicit)
    }

    private fun finishEnd(from: State, env: Env, outcome: Outcome, explicit: Boolean): Pair<State, List<Effect>> {
        var next = from
        val effects = ArrayList<Effect>()
        val pending = next.pending?.takeIf { it.generation == next.generation }
        next = next.copy(pending = null)
        val tapStopped = outcome == Outcome.OFFLINE_STOP && explicit
        // A transfer that finished but whose pair does not verify (one model
        // went while the other downloaded) failed like any other: cooldown
        // and a retry, or an automatic download could stay failed for good.
        val failedNow = outcome == Outcome.FAILED || (outcome == Outcome.SUCCESS && !env.verified)
        when {
            failedNow -> {
                val token = next.lastToken + 1
                next = next.copy(ready = env.verified, failed = true, failedAt = env.now, retryToken = token, lastToken = token)
                // Replaces any armed timer (performed in order, under the same lock).
                effects += Effect.ArmRetry(RETRY_AFTER_MS, token)
            }
            // Whatever was owed is satisfied by a pair that verifies.
            outcome == Outcome.SUCCESS -> next = next.copy(ready = true, failed = false, failedAt = 0L, resumeExplicit = false)
            else -> next = next.copy(ready = env.verified)
        }
        // Only a tapped transfer's own failure ends what it owed: an automatic
        // one (a tracker's, a reconnect's) failing says nothing about the tap.
        if (failedNow && explicit) next = next.copy(resumeExplicit = false)
        // A tap is owed a resume when offline mode stopped it, or when it was
        // kept behind a transfer that ended with the device offline: replayed
        // now it would only fail, and the intent would be lost. Answered once
        // the connection is back ([Event.SettingsChanged]).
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
