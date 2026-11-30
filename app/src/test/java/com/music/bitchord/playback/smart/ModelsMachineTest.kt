package com.music.bitchord.playback.smart

import com.music.bitchord.playback.smart.ModelsMachine.Effect
import com.music.bitchord.playback.smart.ModelsMachine.Env
import com.music.bitchord.playback.smart.ModelsMachine.Event
import com.music.bitchord.playback.smart.ModelsMachine.Outcome
import com.music.bitchord.playback.smart.ModelsMachine.Pending
import com.music.bitchord.playback.smart.ModelsMachine.Phase
import com.music.bitchord.playback.smart.ModelsMachine.State
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/**
 * The AutoMix models' state table, one row per (state, world, event): the
 * phase the settings row shows, whether the trackers may use the models, the
 * generation, and what the machine asks to be done. Every transition
 * [AutomixModels] makes goes through [ModelsMachine.reduce] under one lock, so
 * these rows are the whole of its behaviour; the sequences after the table
 * are the interleavings that earlier fixes kept missing, now just orderings.
 */
class ModelsMachineTest {

    private data class Row(
        val name: String,
        val state: State,
        val env: Env,
        val event: Event,
        val phase: Phase,
        val ready: Boolean,
        val generation: Int,
        val effects: List<Effect>,
        val transfer: Boolean = false,
        val resumeOwed: Boolean = false,
    )

    // The world. "allows" is the Wi-Fi-only setting's verdict for this connection.
    private fun env(on: Boolean = true, offline: Boolean = false, allows: Boolean = true, verified: Boolean = false, unknown: Boolean = false, now: Long = 1_000_000L) =
        Env(
            automixOn = on,
            offline = offline,
            connectionAllows = allows,
            verification = when {
                unknown -> ModelsMachine.Verification.UNKNOWN
                verified -> ModelsMachine.Verification.YES
                else -> ModelsMachine.Verification.NO
            },
            now = now,
        )

    private val missing = State()
    private val ready = State(ready = true)
    private val running = State(transfer = true, transferToken = 1, lastToken = 1, downloading = true)
    private val runningTap = running.copy(transferExplicit = true)
    private val failedRecently = State(failed = true, failedAt = 1_000_000L - 10_000L)
    private val survivors = State(ready = true, deleteFailed = true, generation = 3)
    private val owed = State(resumeExplicit = true)

    private fun start(token: Int = 1) = Effect.StartTransfer(explicit = false, token = token)
    private fun startTap(token: Int = 1) = Effect.StartTransfer(explicit = true, token = token)

    private val table = listOf(
        // ── Launch ──────────────────────────────────────────────────────────
        Row("launch with the pair verified: ready", missing, env(verified = true), Event.Launched, Phase.READY, true, 0, emptyList()),
        Row("launch without it: missing", missing, env(), Event.Launched, Phase.MISSING, false, 0, emptyList()),
        Row("launch with a file changed since its hash: checked again, not ready", missing, env(unknown = true), Event.Launched, Phase.MISSING, false, 0, listOf(Effect.Reverify)),
        Row("re-verified with a tap kept for it: the tap goes ahead", missing.copy(pending = Pending(true, true, 0)), env(), Event.Launched, Phase.MISSING, false, 0, listOf(startTap()), transfer = true),
        Row("kept tap answered after offline mode came on: owed, not failed", missing.copy(pending = Pending(true, true, 0)), env(offline = true), Event.Launched, Phase.MISSING, false, 0, emptyList(), resumeOwed = true),
        Row("automatic transfer fails while a tap's resume is owed: still owed", running.copy(resumeExplicit = true), env(offline = true), Event.Ended(1, Outcome.FAILED), Phase.FAILED, false, 0, listOf(Effect.ArmRetry(ModelsMachine.RETRY_AFTER_MS, 2)), resumeOwed = true),
        Row("re-verified, pair whole: ready, kept tap satisfied", missing.copy(pending = Pending(true, true, 0)), env(verified = true), Event.Launched, Phase.READY, true, 0, emptyList()),

        // ── A tap on Download / Retry ───────────────────────────────────────
        Row("tap online, AutoMix off: fetches", missing, env(on = false), Event.Ask(true, true), Phase.MISSING, false, 0, listOf(startTap()), transfer = true),
        Row("tap with Wi-Fi only on a metered connection: fetches anyway", missing, env(allows = false), Event.Ask(true, true), Phase.MISSING, false, 0, listOf(startTap()), transfer = true),
        Row("tap offline, pair missing: fails and says so", missing, env(offline = true), Event.Ask(true, true, offlineAtTap = true), Phase.FAILED, false, 0, emptyList()),
        Row("tap offline, pair verified: ready, no failure", missing, env(offline = true, verified = true), Event.Ask(true, true, offlineAtTap = true), Phase.READY, true, 0, emptyList()),
        Row("tap offline after the ready pair went: failed, in a new generation", ready, env(offline = true), Event.Ask(true, true, offlineAtTap = true), Phase.FAILED, false, 1, emptyList()),
        Row("tap while a transfer runs: kept for its end", running, env(), Event.Ask(true, true), Phase.DOWNLOADING, false, 0, emptyList(), transfer = true),
        Row("tap offline while a transfer runs: refused, the transfer left alone", running, env(offline = true), Event.Ask(true, true, offlineAtTap = true), Phase.DOWNLOADING, false, 0, emptyList(), transfer = true),
        Row("tap from before a Delete overtook it: dropped", missing.copy(generation = 2), env(), Event.Ask(true, true, generation = 1), Phase.MISSING, false, 2, emptyList()),
        Row("tap made online, applied once offline mode came on: owed, not failed", missing, env(offline = true), Event.Ask(true, true, generation = 0), Phase.MISSING, false, 0, emptyList(), resumeOwed = true),
        Row("tap made online, applied once offline mode came on, the ready pair lost since: not usable, owed", ready, env(offline = true), Event.Ask(true, true, generation = 0), Phase.MISSING, false, 1, emptyList(), resumeOwed = true),
        Row("tap made online, applied once offline mode came on, the ready pair unknown: not usable, checked, owed", ready, env(offline = true, unknown = true), Event.Ask(true, true, generation = 0), Phase.MISSING, false, 1, listOf(Effect.Reverify), resumeOwed = true),
        Row("tap made online, applied once offline mode came on, a transfer running: kept for its end", runningTap, env(offline = true), Event.Ask(true, true, generation = 0), Phase.DOWNLOADING, false, 0, emptyList(), transfer = true),
        Row("tap made offline, applied after the connection came back: still refused", missing, env(), Event.Ask(true, true, offlineAtTap = true), Phase.FAILED, false, 0, emptyList()),
        Row("tap of this generation: fetched", missing.copy(generation = 2), env(), Event.Ask(true, true, generation = 2), Phase.MISSING, false, 2, listOf(startTap()), transfer = true),
        Row("tap with the pair unknown (changed since its hash): checked again, kept", missing, env(unknown = true), Event.Ask(true, true), Phase.MISSING, false, 0, listOf(Effect.Reverify)),
        Row("tap within a failure's cooldown: not held back", failedRecently, env(), Event.Ask(true, true), Phase.FAILED, false, 0, listOf(startTap()), transfer = true),
        Row("tap after a failed Delete left the whole pair: still reports the Delete", survivors, env(verified = true), Event.Ask(true, true), Phase.DELETE_FAILED, true, 3, emptyList()),

        // ── AutoMix and the connection ──────────────────────────────────────
        Row("AutoMix switched on, connection allows: fetches", missing, env(), Event.SettingsChanged(wasOn = false), Phase.MISSING, false, 0, listOf(start()), transfer = true),
        Row("AutoMix switched on past a recent failure: fetches", failedRecently, env(), Event.SettingsChanged(wasOn = false), Phase.FAILED, false, 0, listOf(start()), transfer = true),
        Row("connection change within a failure's cooldown: one retry armed", failedRecently, env(), Event.SettingsChanged(wasOn = true), Phase.FAILED, false, 0, listOf(Effect.ArmRetry(110_000L, 1))),
        Row("AutoMix on, Wi-Fi only on a metered connection: holds", missing, env(allows = false), Event.SettingsChanged(wasOn = false), Phase.MISSING, false, 0, emptyList()),
        Row("AutoMix on, offline: holds", missing, env(offline = true), Event.SettingsChanged(wasOn = false), Phase.MISSING, false, 0, emptyList()),
        Row("AutoMix off: nothing asked", missing, env(on = false), Event.SettingsChanged(wasOn = true), Phase.MISSING, false, 0, emptyList()),
        Row("AutoMix off, interrupted tap owed, back online: resumed as a tap, the resume consumed", owed, env(on = false), Event.SettingsChanged(wasOn = false), Phase.MISSING, false, 0, listOf(startTap()), transfer = true),
        Row("AutoMix off, interrupted tap owed, still offline: waits", owed, env(on = false, offline = true), Event.SettingsChanged(wasOn = false), Phase.MISSING, false, 0, emptyList(), resumeOwed = true),
        Row("AutoMix on, interrupted tap owed on a metered connection: resumed as a tap, the resume consumed", owed, env(allows = false), Event.SettingsChanged(wasOn = true), Phase.MISSING, false, 0, listOf(startTap()), transfer = true),
        Row("interrupted tap owed, pair now verified: satisfied, nothing owed", owed, env(on = false, verified = true), Event.SettingsChanged(wasOn = false), Phase.READY, true, 0, emptyList()),

        // ── A tracker ───────────────────────────────────────────────────────
        Row("tracker, AutoMix off: never fetches", missing, env(on = false), Event.Ask(false, false), Phase.MISSING, false, 0, emptyList()),
        Row("tracker, AutoMix on: fetches", missing, env(), Event.Ask(false, false), Phase.MISSING, false, 0, listOf(start()), transfer = true),
        Row("tracker while a transfer runs: kept for its end", running, env(), Event.Ask(false, false), Phase.DOWNLOADING, false, 0, emptyList(), transfer = true),
        Row("ready pair lost: missing, new generation", ready, env(on = false), Event.Lost, Phase.MISSING, false, 1, emptyList()),
        Row("loss reported, but a download repaired the pair before it was applied: stays ready, new generation", ready, env(on = false, verified = true), Event.Lost, Phase.READY, true, 1, emptyList()),
        Row("loss reported on a not-ready pair that verifies, nothing owning it: ready, new generation", missing, env(on = false, verified = true), Event.Lost, Phase.READY, true, 1, emptyList()),
        Row("loss reported on a pair that verifies while a transfer runs: left to the transfer's end", running, env(verified = true), Event.Lost, Phase.DOWNLOADING, false, 1, emptyList(), transfer = true),
        Row("loss reported, file changed again since: checked, not fetched over", ready, env(unknown = true), Event.Lost, Phase.MISSING, false, 1, listOf(Effect.Reverify)),
        Row("ready pair lost offline: still invalidated", ready, env(offline = true), Event.Lost, Phase.MISSING, false, 1, emptyList()),
        Row("ready pair lost, AutoMix on: new generation, and fetched", ready, env(), Event.Lost, Phase.MISSING, false, 1, listOf(start()), transfer = true),
        Row("survivors of a failed Delete lost: not usable, new generation, Delete still reported", survivors, env(on = false), Event.Lost, Phase.DELETE_FAILED, false, 4, emptyList()),
        Row("a loss when nothing was usable: generation unchanged", State(deleteFailed = true, generation = 3), env(on = false), Event.Lost, Phase.DELETE_FAILED, false, 3, emptyList()),

        // ── A transfer moving and ending ────────────────────────────────────
        Row("first bytes: downloading", running.copy(downloading = false), env(), Event.Progress(1), Phase.DOWNLOADING, false, 0, emptyList(), transfer = true),
        Row("progress from a replaced transfer: ignored", running.copy(downloading = false), env(), Event.Progress(9), Phase.MISSING, false, 0, emptyList(), transfer = true),
        Row("transfer succeeds, pair verified: ready", running, env(verified = true), Event.Ended(1, Outcome.SUCCESS), Phase.READY, true, 0, emptyList()),
        Row("transfer succeeds but a model went meanwhile: failed, with a retry", running, env(), Event.Ended(1, Outcome.SUCCESS), Phase.FAILED, false, 0, listOf(Effect.ArmRetry(ModelsMachine.RETRY_AFTER_MS, 2))),
        Row("transfer ends with the pair unknown: checked again, neither ready nor failed", running, env(unknown = true), Event.Ended(1, Outcome.SUCCESS), Phase.MISSING, false, 0, listOf(Effect.Reverify)),
        Row("tapped transfer stopped offline, pair unknown: its end waits for the answer", runningTap, env(offline = true, unknown = true), Event.Ended(1, Outcome.OFFLINE_STOP), Phase.MISSING, false, 0, listOf(Effect.Reverify)),
        Row("transfer fails: failed, cooldown, one retry armed", running, env(), Event.Ended(1, Outcome.FAILED), Phase.FAILED, false, 0, listOf(Effect.ArmRetry(ModelsMachine.RETRY_AFTER_MS, 2))),
        Row("end of a replaced transfer: ignored", running, env(), Event.Ended(9, Outcome.FAILED), Phase.DOWNLOADING, false, 0, emptyList(), transfer = true),
        Row("held by the connection, still not allowed: missing, no cooldown", running, env(allows = false), Event.Ended(1, Outcome.HELD), Phase.MISSING, false, 0, emptyList()),
        Row("held, connection allowed again before the end was handled: fetched again", running, env(), Event.Ended(1, Outcome.HELD), Phase.MISSING, false, 0, listOf(start(2)), transfer = true),
        Row("held after both models verified: ready", running, env(allows = false, verified = true), Event.Ended(1, Outcome.HELD), Phase.READY, true, 0, emptyList()),
        Row("automatic transfer stopped offline: missing, nothing owed", running, env(offline = true), Event.Ended(1, Outcome.OFFLINE_STOP), Phase.MISSING, false, 0, emptyList()),
        Row("tapped transfer stopped offline: a resume owed", runningTap, env(offline = true), Event.Ended(1, Outcome.OFFLINE_STOP), Phase.MISSING, false, 0, emptyList(), resumeOwed = true),
        Row("tapped transfer stopped, back online before its end was handled: resumed at once, the resume consumed", runningTap, env(on = false), Event.Ended(1, Outcome.OFFLINE_STOP), Phase.MISSING, false, 0, listOf(startTap(2)), transfer = true),
        Row("a tap kept behind an automatic transfer that stopped offline: owed, not failed", running.copy(pending = Pending(true, true, 0)), env(offline = true), Event.Ended(1, Outcome.OFFLINE_STOP), Phase.MISSING, false, 0, emptyList(), resumeOwed = true),
        Row("a tap kept behind a failed transfer, online: fetched", running.copy(pending = Pending(true, true, 0)), env(), Event.Ended(1, Outcome.FAILED), Phase.FAILED, false, 0, listOf(Effect.ArmRetry(ModelsMachine.RETRY_AFTER_MS, 2), startTap(3)), transfer = true),
        Row("a request kept from an older generation: dropped, not replayed past the gate", running.copy(pending = Pending(true, true, 0), generation = 1), env(on = false, allows = false), Event.Ended(1, Outcome.HELD), Phase.MISSING, false, 1, emptyList()),
        Row("resumed tap succeeds: nothing owed any more", runningTap.copy(resumeExplicit = true), env(offline = true, verified = true), Event.Ended(1, Outcome.SUCCESS), Phase.READY, true, 0, emptyList()),

        // ── Delete ─────────────────────────────────────────────────────────
        Row("Delete during a transfer: refused, nothing changes", running, env(), Event.DeleteAsked, Phase.DOWNLOADING, false, 0, listOf(Effect.RefuseDelete), transfer = true),
        Row("Delete accepted: not usable at once, new generation, owed resume dropped", ready.copy(resumeExplicit = true), env(verified = true), Event.DeleteAsked, Phase.MISSING, false, 1, listOf(Effect.CancelRetry, Effect.DeleteFiles)),
        Row("everything deleted: missing", missing, env(), Event.Deleted(anyLeft = false), Phase.MISSING, false, 0, emptyList()),
        Row("files left, still the whole pair: Delete failed, pair usable", missing, env(verified = true), Event.Deleted(anyLeft = true), Phase.DELETE_FAILED, true, 0, emptyList()),
        Row("files left, not the whole pair: Delete failed, not usable", missing, env(), Event.Deleted(anyLeft = true), Phase.DELETE_FAILED, false, 0, emptyList()),
        Row("a later complete Delete clears the failure", State(deleteFailed = true), env(), Event.Deleted(anyLeft = false), Phase.MISSING, false, 0, emptyList()),

        // ── Retry timer ────────────────────────────────────────────────────
        Row("retry due, its own token: asks again", State(failed = true, retryToken = 5, lastToken = 5), env(), Event.RetryDue(5), Phase.FAILED, false, 0, listOf(start(6)), transfer = true),
        Row("a cancelled timer firing late: ignored", State(failed = true, retryToken = 5, lastToken = 5), env(), Event.RetryDue(4), Phase.FAILED, false, 0, emptyList()),
        Row("a timer firing after a Delete disarmed it: ignored", State(retryToken = 0, lastToken = 5), env(), Event.RetryDue(5), Phase.MISSING, false, 0, emptyList()),
    )

    @Test
    fun `every row of the state table`() {
        for (row in table) {
            val (next, effects) = ModelsMachine.reduce(row.state, row.env, row.event)
            assertEquals(row.name + ": phase", row.phase, next.phase)
            assertEquals(row.name + ": ready", row.ready, next.ready)
            assertEquals(row.name + ": generation", row.generation, next.generation)
            assertEquals(row.name + ": effects", row.effects, effects)
            assertEquals(row.name + ": transfer", row.transfer, next.transfer)
            assertEquals(row.name + ": resume owed", row.resumeOwed, next.resumeExplicit)
        }
    }

    @Test
    fun `whenever the pair stops being usable the generation moves, once`() {
        val worlds = listOf(env(), env(on = false), env(offline = true), env(allows = false))
        val events = listOf(Event.Launched, Event.Ask(true, true), Event.Ask(false, false), Event.Lost, Event.SettingsChanged(true), Event.DeleteAsked)
        for (w in worlds) for (e in events) {
            val (next, _) = ModelsMachine.reduce(ready, w, e)
            if (!next.ready) assertEquals("$e in $w", 1, next.generation)
        }
    }

    /** Applies [events] in order, each against its own world, as the lock serialises them. */
    private fun run(from: State, vararg steps: Pair<Env, Event>): Pair<State, List<Effect>> {
        var state = from
        val all = ArrayList<Effect>()
        for ((world, event) in steps) {
            val (next, effects) = ModelsMachine.reduce(state, world, event)
            state = next
            all += effects
        }
        return state to all
    }

    @Test
    fun `an interrupted tap resumes whichever way its stop and the connection's return are ordered`() {
        // The stop is handled first, while still offline; then the connection returns.
        val (a, aFx) = run(
            runningTap,
            env(on = false, offline = true) to Event.Ended(1, Outcome.OFFLINE_STOP),
            env(on = false) to Event.SettingsChanged(wasOn = false),
        )
        assertEquals(listOf(startTap(2)), aFx)
        assertEquals(true, a.transfer)
        // The return is handled first, while the transfer still runs; then the stop.
        val (b, bFx) = run(
            runningTap,
            env(on = false) to Event.SettingsChanged(wasOn = false),
            env(on = false) to Event.Ended(1, Outcome.OFFLINE_STOP),
        )
        assertEquals(listOf(startTap(2)), bFx)
        assertEquals(true, b.transfer)
    }

    @Test
    fun `an automatic transfer held by the connection is fetched again whichever way the comeback is ordered`() {
        val (_, before) = run(running, env(allows = false) to Event.Ended(1, Outcome.HELD), env() to Event.SettingsChanged(wasOn = true))
        assertEquals(listOf(start(2)), before)
        val (_, after) = run(running, env() to Event.SettingsChanged(wasOn = true), env() to Event.Ended(1, Outcome.HELD))
        assertEquals(listOf(start(2)), after)
    }

    @Test
    fun `a cancelled timer cannot fire for its replacement`() {
        // Armed with token 1, then a failure re-arms with a new token.
        val (armed, _) = ModelsMachine.reduce(failedRecently, env(), Event.SettingsChanged(wasOn = true))
        val (rearmed, fx) = run(
            armed,
            env() to Event.Ask(true, true),
            env() to Event.Ended(2, Outcome.FAILED),
        )
        assert(fx.any { it is Effect.ArmRetry && it.token == 3 })
        // The first timer, cancelled, fires late: nothing.
        val (late, lateFx) = ModelsMachine.reduce(rearmed, env(), Event.RetryDue(1))
        assertEquals(emptyList<Effect>(), lateFx)
        assertEquals(rearmed, late)
    }

    @Test
    fun `a pass that saw the models ready on both sides of a loss is told apart by the generation`() {
        // Lost to a tap offline (not through a tracker), then repaired by a download.
        val (repaired, _) = run(
            ready,
            env(offline = true) to Event.Ask(true, true, offlineAtTap = true),
            env() to Event.Ask(true, true),
            env(verified = true) to Event.Ended(1, Outcome.SUCCESS),
        )
        assertEquals(true, repaired.ready)
        assertNotEquals(ready.generation, repaired.generation)
    }

    @Test
    fun `a tap still being verified when Delete runs is dropped, not fetched after the Delete`() {
        // Tapped in generation 0; verified on a worker; Delete gets the lock first.
        val (deleted, _) = run(
            ready,
            env() to Event.DeleteAsked,
            env() to Event.Deleted(anyLeft = false),
        )
        val (after, fx) = ModelsMachine.reduce(deleted, env(on = false), Event.Ask(true, true, generation = 0))
        assertEquals(emptyList<Effect>(), fx)
        assertEquals(false, after.transfer)
    }

    @Test
    fun `an end that found the pair unknown is finished once re-verification answers`() {
        // A tapped transfer stopped offline; the connection is back, but its end finds the pair unknown.
        val (waiting, fx) = ModelsMachine.reduce(runningTap, env(on = false, unknown = true), Event.Ended(1, Outcome.OFFLINE_STOP))
        assertEquals(listOf<Effect>(Effect.Reverify), fx)
        // Re-verified: missing. The owed tap resumes.
        val (resumed, fx2) = ModelsMachine.reduce(waiting, env(on = false), Event.Launched)
        assertEquals(listOf(startTap(2)), fx2)
        assertEquals(true, resumed.transfer)
        // A success whose pair turned out not to verify fails, with a retry.
        val (waitingOk, _) = ModelsMachine.reduce(running, env(unknown = true), Event.Ended(1, Outcome.SUCCESS))
        val (failed, fx3) = ModelsMachine.reduce(waitingOk, env(), Event.Launched)
        assertEquals(Phase.FAILED, failed.phase)
        assert(fx3.any { it is Effect.ArmRetry })
    }

    @Test
    fun `a request kept while a loss makes the pair unknown survives the generation it moves`() {
        // Ready in generation 0; a tap finds a file changed since its hash.
        val (kept, fx) = ModelsMachine.reduce(ready, env(unknown = true), Event.Ask(true, true))
        assertEquals(listOf<Effect>(Effect.Reverify), fx)
        assertEquals(1, kept.generation)
        assertEquals(1, kept.pending?.generation)
        // Re-verified missing: the kept tap goes ahead, not dropped as stale.
        val (_, fx2) = ModelsMachine.reduce(kept, env(), Event.Launched)
        assertEquals(listOf(startTap()), fx2)
        // A Delete still clears it.
        val (deleted, _) = ModelsMachine.reduce(kept, env(), Event.DeleteAsked)
        assertEquals(null, deleted.pending)
    }

    @Test
    fun `an offline tap with the pair unknown is reported and checked again, a transfer left alone`() {
        val (alone, fx) = ModelsMachine.reduce(running, env(offline = true, unknown = true), Event.Ask(true, true, offlineAtTap = true))
        assertEquals(listOf<Effect>(Effect.Reverify), fx)
        assertEquals(true, alone.transfer)
        assertEquals(null, alone.pending)
        val (idle, fx2) = ModelsMachine.reduce(missing, env(offline = true, unknown = true), Event.Ask(true, true, offlineAtTap = true))
        assertEquals(listOf<Effect>(Effect.Reverify), fx2)
        assertEquals(Phase.FAILED, idle.phase)
        // The re-check finds the pair whole: ready, the failure cleared.
        val (ok, _) = ModelsMachine.reduce(idle, env(offline = true, verified = true), Event.Launched)
        assertEquals(Phase.READY, ok.phase)
    }

    @Test
    fun `a Delete during re-verification drops the end that was waiting for it`() {
        val (waiting, _) = ModelsMachine.reduce(runningTap, env(on = false, unknown = true), Event.Ended(1, Outcome.OFFLINE_STOP))
        val (deleted, _) = run(waiting, env() to Event.DeleteAsked, env() to Event.Deleted(anyLeft = false))
        // The re-verification answers after the Delete: missing. Nothing resumes.
        val (after, fx) = ModelsMachine.reduce(deleted, env(on = false), Event.Launched)
        assertEquals(emptyList<Effect>(), fx)
        assertEquals(false, after.transfer)
        assertEquals(false, after.resumeExplicit)
    }

    @Test
    fun `nothing starts while an end waits for its answer, and what was asked runs once it is finished`() {
        val (waiting, _) = ModelsMachine.reduce(running, env(unknown = true), Event.Ended(1, Outcome.FAILED))
        // A tap meanwhile: kept, no second transfer.
        val (kept, fx) = ModelsMachine.reduce(waiting, env(), Event.Ask(true, true))
        assertEquals(emptyList<Effect>(), fx)
        assertEquals(false, kept.transfer)
        // The answer: missing. The failure is finished (retry armed), then the tap runs.
        val (_, fx2) = ModelsMachine.reduce(kept, env(), Event.Launched)
        assert(fx2.any { it is Effect.ArmRetry })
        assert(fx2.any { it is Effect.StartTransfer && it.explicit })
    }

    @Test
    fun `a pass during which a model failed to open is not taken for a model-backed one`() {
        val ready0 = AutomixModels.Readiness(ready = true, generation = 0)
        // Gone between path() and the session open, back before the pass ended: readings agree.
        assertEquals(PassModels.MODEL_FAILED, classifyPass(ready0, ready0, failuresBefore = 3, failuresAfter = 4))
        assertEquals(PassModels.WITH, classifyPass(ready0, ready0, failuresBefore = 3, failuresAfter = 3))
        // Only the vocal model failed: the beat model's grid keeps its beat match.
        assertEquals(PassModels.VOCAL_FAILED, classifyPass(ready0, ready0, 3, 3, vocalFailuresBefore = 1, vocalFailuresAfter = 2))
        // The beat model failed too: model-less, whatever the vocal model did.
        assertEquals(PassModels.MODEL_FAILED, classifyPass(ready0, ready0, 3, 4, vocalFailuresBefore = 1, vocalFailuresAfter = 2))
        assertEquals(PassModels.WITH, classifyPass(ready0, ready0, 3, 3, vocalFailuresBefore = 2, vocalFailuresAfter = 2))
        // Files missing or changed: redone once ready; a model failure on intact files is not retried per request.
        assertEquals(PassModels.WITHOUT_FILES, classifyPass(ready0, ready0.copy(generation = 1), failuresBefore = 3, failuresAfter = 3))
        assertEquals(PassModels.WITHOUT_FILES, classifyPass(ready0.copy(ready = false), ready0, failuresBefore = 3, failuresAfter = 4))
    }

    @Test
    fun `a tap made online that offline mode overtakes before it is applied resumes when the connection returns`() {
        // Tapped online (offlineAtTap = false); offline mode came on before the worker applied it.
        val (owed, fx) = ModelsMachine.reduce(missing, env(on = false, offline = true), Event.Ask(true, true, generation = 0))
        assertEquals(emptyList<Effect>(), fx)
        assertEquals(true, owed.resumeExplicit)
        assertEquals(false, owed.failed)
        // The connection comes back, AutoMix off: the tap goes ahead.
        val (_, fx2) = ModelsMachine.reduce(owed, env(on = false), Event.SettingsChanged(wasOn = false))
        assertEquals(listOf(startTap()), fx2)
    }

    @Test
    fun `a tap made online, applied offline behind a tapped transfer that then fails, still resumes`() {
        // A tapped transfer runs; a second tap made online is applied once offline mode came on.
        val (kept, fx) = ModelsMachine.reduce(runningTap, env(on = false, offline = true), Event.Ask(true, true, generation = 0))
        assertEquals(emptyList<Effect>(), fx)
        assertEquals(true, kept.pending?.explicit)
        // The first transfer fails offline: its own resume ends, the kept tap's is owed.
        val (owed, _) = ModelsMachine.reduce(kept, env(on = false, offline = true), Event.Ended(1, ModelsMachine.Outcome.FAILED))
        assertEquals(true, owed.resumeExplicit)
        assertEquals(null, owed.pending)
        // The connection comes back, AutoMix off: the tap goes ahead, past the failure's cooldown.
        val (_, fx2) = ModelsMachine.reduce(owed, env(on = false), Event.SettingsChanged(wasOn = false))
        assertEquals(listOf(startTap(owed.lastToken + 1)), fx2)
    }

    @Test
    fun `an owed resume is consumed when its transfer starts, so a settings change mid-transfer asks nothing more`() {
        // Owed (a tap offline mode cut short); the connection comes back, AutoMix off.
        val (started, fx) = ModelsMachine.reduce(owed, env(on = false), Event.SettingsChanged(wasOn = false))
        assertEquals(listOf(startTap()), fx)
        assertEquals(false, started.resumeExplicit)
        // The Wi-Fi-only setting changes while it runs: nothing queued.
        val (changed, fx2) = ModelsMachine.reduce(started, env(on = false, allows = false), Event.SettingsChanged(wasOn = false))
        assertEquals(emptyList<Effect>(), fx2)
        assertEquals(null, changed.pending)
        // It fails: a retry is armed, and no second explicit download replays on a metered connection.
        val (_, fx3) = ModelsMachine.reduce(changed, env(on = false, allows = false), Event.Ended(1, Outcome.FAILED))
        assertEquals(false, fx3.any { it is Effect.StartTransfer })
    }

    @Test
    fun `an owed resume stopped offline again is owed again`() {
        val (started, _) = ModelsMachine.reduce(owed, env(on = false), Event.SettingsChanged(wasOn = false))
        val (stopped, _) = ModelsMachine.reduce(started, env(on = false, offline = true), Event.Ended(1, Outcome.OFFLINE_STOP))
        assertEquals(true, stopped.resumeExplicit)
    }

    @Test
    fun `a kept resume served by a transfer is not replayed when that transfer fails`() {
        // AutoMix off, owed; back online with the pair unknown: kept, checked again.
        val (kept, fx) = ModelsMachine.reduce(owed, env(on = false, unknown = true), Event.SettingsChanged(wasOn = false))
        assertEquals(listOf(Effect.Reverify), fx)
        assertEquals(true, kept.pending?.explicit)
        // A settings event reads the pair missing before the check answers: the transfer starts, as the tap.
        val (started, fx2) = ModelsMachine.reduce(kept, env(on = false), Event.SettingsChanged(wasOn = false))
        assertEquals(listOf(startTap()), fx2)
        assertEquals(null, started.pending)
        // Wi-Fi only now refuses this connection, and the transfer fails: nothing replays as a tap.
        val (_, fx3) = ModelsMachine.reduce(started, env(on = false, allows = false), Event.Ended(1, Outcome.FAILED))
        assertEquals(false, fx3.any { it is Effect.StartTransfer })
    }

    @Test
    fun `a tap made while a served transfer runs is still answered after it`() {
        val (started, _) = ModelsMachine.reduce(owed, env(on = false), Event.SettingsChanged(wasOn = false))
        val (tapped, _) = ModelsMachine.reduce(started, env(on = false), Event.Ask(true, true))
        assertEquals(true, tapped.pending?.explicit)
        val (_, fx) = ModelsMachine.reduce(tapped, env(on = false), Event.Ended(1, Outcome.FAILED))
        assertEquals(true, fx.any { it is Effect.StartTransfer && it.explicit })
    }
}
