package com.music.bitchord

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A fetched mix is installed only for the account it was fetched for, and Play/Shuffle bound an endless mix's read. */
class MixInstallTest {

    @Test
    fun `a mix fetched for account A does not start after a switch to account B`() {
        assertFalse(mixInstallStillWanted(capturedListener = "a", currentListener = "b"))
    }

    @Test
    fun `a mix still starts for the same account`() {
        assertTrue(mixInstallStillWanted(capturedListener = "a", currentListener = "a"))
    }

    @Test
    fun `signed out stays matched to signed out and a switch to or from signed out is refused`() {
        assertTrue(mixInstallStillWanted(capturedListener = null, currentListener = null))
        assertFalse(mixInstallStillWanted(capturedListener = "a", currentListener = null))
        assertFalse(mixInstallStillWanted(capturedListener = null, currentListener = "a"))
    }

    @Test
    fun `the install needs both the newest request and the caller's approval`() {
        assertTrue(installAllowed(request = 2, current = 2) { true })
        assertFalse(installAllowed(request = 2, current = 2) { false })
        assertFalse(installAllowed(request = 2, current = 3) { true })
    }

    @Test
    fun `a superseded request is turned away without asking the caller`() {
        var asked = false
        assertFalse(installAllowed(request = 1, current = 2) { asked = true; true })
        assertFalse(asked)
    }

    @Test
    fun `an endless mix is read to its head, plain or VL-prefixed`() {
        assertEquals(50, playableReadHead("RDCLAK5uy_abc"))
        assertEquals(50, playableReadHead("VLRDCLAK5uy_abc"))
    }

    @Test
    fun `playlists, albums and no id are read whole`() {
        assertNull(playableReadHead("VLPLabc123"))
        assertNull(playableReadHead("PLabc123"))
        assertNull(playableReadHead("MPREb_abc123"))
        assertNull(playableReadHead(null))
    }
}
