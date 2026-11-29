package com.music.bitchord.playback.smart

import com.music.bitchord.playback.smart.ModelsMachine.Effect
import com.music.bitchord.playback.smart.ModelsMachine.Env
import com.music.bitchord.playback.smart.ModelsMachine.Event
import com.music.bitchord.playback.smart.ModelsMachine.Outcome
import com.music.bitchord.playback.smart.ModelsMachine.Phase
import com.music.bitchord.playback.smart.ModelsMachine.State
import org.junit.Assert.assertEquals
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
        val resumeExplicit: Boolean = false,
    )

    // The world. "allows" is the Wi-Fi-only setting's verdict for this connection.
    private fun env(on: Boolean = true, offline: Boolean = false, allows: Boolean = true, verified: Boolean = false, now: Long = 1_000_000L) =
        Env(automixOn = on, offline = offline, connectionAllows = allows, verified = verified, now = now)

    private val missing = State()
    private val ready = State(phase = Phase.READY)
    private val running = State(phase = Phase.DOWNLOADING, transfer = true)
    private val runningTap = running.copy(transferExplicit = true)
    private val failedRecently = State(phase = Phase.FAILED, failedAt = 1_000_000L - 10_000L)
    private val survivors = State(phase = Phase.DELETE_FAILED, survivorsUsable = true, generation = 3)
    private val brokenSurvivors = State(phase = Phase.DELETE_FAILED, survivorsUsable = false, generation = 3)
    private val owedResume = State(resumeExplicit = true)

    private val start = Effect.StartTransfer(explicit = false)
    private val startTap = Effect.StartTransfer(explicit = true)

    private val table = listOf(
        // ── Launch ──────────────────────────────────────────────────────────
        Row("launch with the pair verified is ready", missing, env(), Event.Launched(true), Phase.READY, true, 0, emptyList()),
        Row("launch without it stays missing", missing, env(), Event.Launched(false), Phase.MISSING, false, 0, emptyList()),

        // ── A tap on Download / Retry ───────────────────────────────────────
        Row("tap online, AutoMix off: fetches", missing, env(on = false), Event.Ask(true, true), Phase.MISSING, false, 0, listOf(startTap), transfer = true),
        Row("tap on a metered connection with Wi-Fi only: fetches anyway", missing, env(allows = false), Event.Ask(true, true), Phase.MISSING, false, 0, listOf(startTap), transfer = true),
        Row("tap offline: fails and says so", missing, env(offline = true), Event.Ask(true, true), Phase.FAILED, false, 0, emptyList()),
        Row("tap with the pair already verified: ready, nothing fetched", missing, env(verified = true), Event.Ask(true, true), Phase.READY, true, 0, emptyList()),
        Row("tap while a transfer runs: kept for its end", running, env(), Event.Ask(true, true), Phase.DOWNLOADING, false, 0, emptyList(), transfer = true),
        Row("tap within a failure's cooldown: not held back", failedRecently, env(), Event.Ask(true, true), Phase.FAILED, false, 0, listOf(startTap), transfer = true),

        // ── AutoMix and the connection ──────────────────────────────────────
        Row("AutoMix switched on, connection allows: fetches", missing, env(), Event.SettingsChanged(wasOn = false), Phase.MISSING, false, 0, listOf(start), transfer = true),
        Row("AutoMix switched on past a recent failure: fetches", failedRecently, env(), Event.SettingsChanged(wasOn = false), Phase.FAILED, false, 0, listOf(start), transfer = true),
        Row("connection change within a failure's cooldown: one retry armed", failedRecently, env(), Event.SettingsChanged(wasOn = true), Phase.FAILED, false, 0, listOf(Effect.ArmRetry(110_000L, 0))),
        Row("AutoMix on, Wi-Fi only on a metered connection: holds", missing, env(allows = false), Event.SettingsChanged(wasOn = false), Phase.MISSING, false, 0, emptyList()),
        Row("AutoMix on, offline: holds", missing, env(offline = true), Event.SettingsChanged(wasOn = false), Phase.MISSING, false, 0, emptyList()),
        Row("AutoMix off: nothing asked", missing, env(on = false), Event.SettingsChanged(wasOn = true), Phase.MISSING, false, 0, emptyList()),
        Row("AutoMix off, an interrupted tap owed, back online: resumed as a tap", owedResume, env(on = false), Event.SettingsChanged(wasOn = false), Phase.MISSING, false, 0, listOf(startTap), transfer = true, resumeExplicit = true),
        Row("AutoMix off, an interrupted tap owed, still offline: waits", owedResume, env(on = false, offline = true), Event.SettingsChanged(wasOn = false), Phase.MISSING, false, 0, emptyList(), resumeExplicit = true),
        Row("AutoMix on, an interrupted tap owed on a metered connection: resumed as a tap", owedResume, env(allows = false), Event.SettingsChanged(wasOn = true), Phase.MISSING, false, 0, listOf(startTap), transfer = true, resumeExplicit = true),

        // ── A tracker finding no models ─────────────────────────────────────
        Row("tracker, AutoMix off: never fetches", missing, env(on = false), Event.Ask(false, false), Phase.MISSING, false, 0, emptyList()),
        Row("tracker, AutoMix on: fetches", missing, env(), Event.Ask(false, false), Phase.MISSING, false, 0, listOf(start), transfer = true),
        Row("ready pair lost: missing, new generation, asks", ready, env(on = false), Event.Lost, Phase.MISSING, false, 1, listOf(Effect.CancelRetry)),
        Row("ready pair lost offline: still invalidated", ready, env(offline = true), Event.Lost, Phase.MISSING, false, 1, listOf(Effect.CancelRetry)),
        Row("survivors of a failed Delete lost: no longer usable, new generation", survivors, env(on = false), Event.Lost, Phase.DELETE_FAILED, false, 4, listOf(Effect.CancelRetry)),
        Row("loss when nothing was usable: generation unchanged", brokenSurvivors, env(on = false), Event.Lost, Phase.DELETE_FAILED, false, 3, emptyList()),

        // ── A transfer ending ──────────────────────────────────────────────
        Row("transfer succeeds: ready", running, env(verified = true), Event.Ended(Outcome.SUCCESS), Phase.READY, true, 0, emptyList()),
        Row("transfer fails: failed, cooldown, one retry armed", running, env(), Event.Ended(Outcome.FAILED), Phase.FAILED, false, 0, listOf(Effect.CancelRetry, Effect.ArmRetry(ModelsMachine.RETRY_AFTER_MS, 0))),
        Row("automatic transfer held by the connection: missing, no cooldown", running, env(allows = false), Event.Ended(Outcome.HELD), Phase.MISSING, false, 0, emptyList()),
        Row("held after one model landed and verified: ready", running, env(allows = false, verified = true), Event.Ended(Outcome.HELD), Phase.READY, true, 0, emptyList()),
        Row("automatic transfer stopped offline: missing, nothing owed", running, env(offline = true), Event.Ended(Outcome.OFFLINE_STOP), Phase.MISSING, false, 0, emptyList()),
        Row("tapped transfer stopped offline: a resume owed", runningTap, env(offline = true), Event.Ended(Outcome.OFFLINE_STOP), Phase.MISSING, false, 0, emptyList(), resumeExplicit = true),
        Row("tapped transfer stopped, back online before its end is handled: resumed at once", runningTap, env(on = false), Event.Ended(Outcome.OFFLINE_STOP), Phase.MISSING, false, 0, listOf(startTap), transfer = true, resumeExplicit = true),

        // ── Delete ─────────────────────────────────────────────────────────
        Row("Delete during a transfer: refused, nothing changes", running, env(), Event.DeleteAsked, Phase.DOWNLOADING, false, 0, listOf(Effect.RefuseDelete), transfer = true),
        Row("Delete accepted: new generation, owed resume dropped, retry cancelled", owedResume.copy(phase = Phase.READY), env(), Event.DeleteAsked, Phase.READY, true, 1, listOf(Effect.CancelRetry, Effect.DeleteFiles)),
        Row("everything deleted: missing", missing, env(), Event.Deleted(anyLeft = false, survivorsVerified = false), Phase.MISSING, false, 0, emptyList()),
        Row("files left, still the whole pair: delete failed, still usable", missing, env(), Event.Deleted(anyLeft = true, survivorsVerified = true), Phase.DELETE_FAILED, true, 0, emptyList()),
        Row("files left, not the whole pair: delete failed, not usable", missing, env(), Event.Deleted(anyLeft = true, survivorsVerified = false), Phase.DELETE_FAILED, false, 0, emptyList()),

        // ── Retry timer ────────────────────────────────────────────────────
        Row("retry due in its generation: asks again", failedRecently.copy(failedAt = 0L, retryArmed = true), env(), Event.RetryDue(0), Phase.FAILED, false, 0, listOf(start), transfer = true),
        Row("retry from before a Delete: dropped", failedRecently.copy(retryArmed = true, generation = 2), env(), Event.RetryDue(1), Phase.FAILED, false, 2, emptyList()),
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
            assertEquals(row.name + ": resume owed", row.resumeExplicit, next.resumeExplicit)
        }
    }

    /** Applies [events] in order against the same world, as the lock serialises them. */
    private fun run(from: State, env: Env, vararg events: Event): Pair<State, List<Effect>> {
        var state = from
        val all = ArrayList<Effect>()
        for (event in events) {
            val (next, effects) = ModelsMachine.reduce(state, env, event)
            state = next
            all += effects
        }
        return state to all
    }

    @Test
    fun `an interrupted tap resumes whichever way its stop and the connection's return are ordered`() {
        // The stop is handled first, while still offline; then the connection returns.
        val (a, aFx) = run(runningTap, env(on = false, offline = true), Event.Ended(Outcome.OFFLINE_STOP))
        val (a2, a2Fx) = ModelsMachine.reduce(a, env(on = false), Event.SettingsChanged(wasOn = false))
        assertEquals(emptyList<Effect>(), aFx)
        assertEquals(listOf(startTap), a2Fx)
        assertEquals(true, a2.transfer)
        // The connection's return is handled first (the transfer is still running):
        // nothing yet, and the stop then finds the device online and resumes at once.
        val (b, bFx) = run(runningTap, env(on = false), Event.SettingsChanged(wasOn = false), Event.Ended(Outcome.OFFLINE_STOP))
        assertEquals(listOf(startTap), bFx)
        assertEquals(true, b.transfer)
    }

    @Test
    fun `a tap kept during a transfer runs when it ends, unless a Delete came between`() {
        val (kept, _) = ModelsMachine.reduce(running, env(on = false), Event.Ask(true, true))
        val (_, ended) = ModelsMachine.reduce(kept, env(on = false), Event.Ended(Outcome.FAILED))
        assert(startTap in ended)
        // A Delete is refused while the transfer runs, so a kept request can
        // only be dropped by a generation that moved: a loss confirmed meanwhile.
        val (lostMeanwhile, _) = ModelsMachine.reduce(kept.copy(phase = Phase.READY, transfer = false), env(on = false), Event.Lost)
        assertEquals(null, lostMeanwhile.pending)
    }

    @Test
    fun `a pass that saw the models ready on both sides of a loss is told apart by the generation`() {
        val before = ready
        val (lost, _) = ModelsMachine.reduce(before, env(on = false), Event.Lost)
        // Repaired straight away by a tap that found the pair verified again.
        val (repaired, _) = ModelsMachine.reduce(lost, env(verified = true), Event.Ask(true, true))
        assertEquals(true, repaired.ready)
        assert(repaired.generation != before.generation)
    }
}
