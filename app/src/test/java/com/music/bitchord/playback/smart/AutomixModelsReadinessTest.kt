package com.music.bitchord.playback.smart

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class AutomixModelsReadinessTest {

    @Test
    fun `a pass is with models only when readiness and generation both match`() {
        val before = AutomixModels.Readiness(ready = true, generation = 0)
        // Ready at both ends of the pass, same generation: counts.
        assertEquals(before, AutomixModels.Readiness(ready = true, generation = 0))
        // A Delete and a fresh download in between: ready again, but a new generation.
        assertNotEquals(before, AutomixModels.Readiness(ready = true, generation = 1))
    }

    @Test
    fun `readiness reads the current generation`() {
        assertEquals(AutomixModels.generation, AutomixModels.readiness().generation)
    }

    @Test
    fun `a failed Delete that left the whole pair keeps the models usable while the row reports it`() {
        assertEquals(true, AutomixModels.readyFor(AutomixModels.State.DeleteFailed, survivorsUsable = true))
        assertEquals(false, AutomixModels.readyFor(AutomixModels.State.DeleteFailed, survivorsUsable = false))
        assertEquals(true, AutomixModels.readyFor(AutomixModels.State.Ready, survivorsUsable = false))
        assertEquals(false, AutomixModels.readyFor(AutomixModels.State.Missing, survivorsUsable = true))
    }

    @Test
    fun `a tapped Download cut short by offline mode carries on once back online, AutoMix on or off`() {
        // AutoMix off: nothing, unless a tapped Download was interrupted and the connection is back.
        assertEquals(null, AutomixModels.resumeRequest(on = false, wasOn = false, offline = false, resumeExplicit = false))
        assertEquals(true to true, AutomixModels.resumeRequest(on = false, wasOn = false, offline = false, resumeExplicit = true))
        assertEquals(null, AutomixModels.resumeRequest(on = false, wasOn = false, offline = true, resumeExplicit = true))
        // AutoMix on: switching it on forces; a change of connection does not; a resumed tap stays explicit.
        assertEquals(true to false, AutomixModels.resumeRequest(on = true, wasOn = false, offline = false, resumeExplicit = false))
        assertEquals(false to false, AutomixModels.resumeRequest(on = true, wasOn = true, offline = false, resumeExplicit = false))
        assertEquals(true to true, AutomixModels.resumeRequest(on = true, wasOn = true, offline = false, resumeExplicit = true))
    }
}
