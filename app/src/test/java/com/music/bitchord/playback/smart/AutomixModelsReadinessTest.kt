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
}
