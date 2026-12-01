package com.music.bitchord

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A Your Mixes lookup plays, or reports a failure, only while it is still the listener's latest ask. */
class MixLookupTest {

    @Test
    fun `the latest ask by the same listener plays`() {
        assertTrue(mixStillWanted(asked = 3, current = 3, listener = "a", listenerNow = "a"))
    }

    @Test
    fun `a newer song or mix tapped meanwhile supersedes it, failure included`() {
        assertFalse(mixStillWanted(asked = 3, current = 4, listener = "a", listenerNow = "a"))
    }

    @Test
    fun `an account switched away from during the lookup gets nothing played`() {
        assertFalse(mixStillWanted(asked = 3, current = 3, listener = "a", listenerNow = "b"))
        assertFalse(mixStillWanted(asked = 3, current = 3, listener = "a", listenerNow = null))
    }
}
