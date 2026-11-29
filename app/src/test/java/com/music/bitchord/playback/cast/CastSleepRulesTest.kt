package com.music.bitchord.playback.cast

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class CastSleepRulesTest {

    private class Client

    @Test
    fun `a refused restore on play is kept for the next play`() {
        val a = Client()
        val restore = DeferredVolumeRestore<Client>()
        restore.keep(a, 0.7)
        val first = restore.dueFor(a)!!
        restore.settled(first, accepted = false)
        assertTrue("kept after a refused restore", restore.isPending)
        val second = restore.dueFor(a)!!
        assertEquals(0.7, second.second, 0.0)
        restore.settled(second, accepted = true)
        assertFalse(restore.isPending)
    }

    @Test
    fun `a restore for another session is dropped, not applied`() {
        val restore = DeferredVolumeRestore<Client>()
        restore.keep(Client(), 0.4)
        assertNull(restore.dueFor(Client()))
        assertFalse(restore.isPending)
    }

    @Test
    fun `an accept for an older record does not clear a newer one`() {
        val a = Client()
        val restore = DeferredVolumeRestore<Client>()
        restore.keep(a, 0.5)
        val old = restore.dueFor(a)!!
        restore.keep(a, 0.9)
        restore.settled(old, accepted = true)
        assertTrue(restore.isPending)
        assertEquals(0.9, restore.dueFor(a)!!.second, 0.0)
    }

    @Test
    fun `a pause success from a replaced client is unconfirmed and touches nothing`() {
        assertSame(
            SleepPauseAftermath.REPLACED,
            sleepPauseAftermath(sameClient = false, confirmed = true, loadPending = true, intentUnchanged = true),
        )
    }

    @Test
    fun `a confirmed pause drops a load still resolving even when loading reads false`() {
        assertSame(
            SleepPauseAftermath.CONFIRMED_DROPPING_LOAD,
            sleepPauseAftermath(sameClient = true, confirmed = true, loadPending = true, intentUnchanged = true),
        )
        assertSame(
            SleepPauseAftermath.CONFIRMED,
            sleepPauseAftermath(sameClient = true, confirmed = true, loadPending = false, intentUnchanged = true),
        )
    }

    @Test
    fun `a refused pause puts the intent back only when nothing newer spoke`() {
        assertSame(
            SleepPauseAftermath.REFUSED_RESTORING_INTENT,
            sleepPauseAftermath(sameClient = true, confirmed = false, loadPending = false, intentUnchanged = true),
        )
        assertSame(
            SleepPauseAftermath.REFUSED,
            sleepPauseAftermath(sameClient = true, confirmed = false, loadPending = false, intentUnchanged = false),
        )
    }

    @Test
    fun `a second fade on the same session starts from the level still waiting to be restored`() {
        val a = Client()
        val restore = DeferredVolumeRestore<Client>()
        restore.keep(a, 0.8)
        // The first restore was refused; the receiver still reads the faded 0.0.
        restore.settled(restore.dueFor(a)!!, accepted = false)
        val start = restore.originalFor(a) ?: 0.0
        assertEquals(0.8, start, 0.0)
        // The second fade's restore is refused too: what it keeps is still 0.8.
        restore.keep(a, start)
        assertEquals(0.8, restore.dueFor(a)!!.second, 0.0)
        assertNull("nothing pending for another session", restore.originalFor(Client()))
    }

    @Test
    fun `an accepted restore settles the record waiting for it`() {
        val a = Client()
        val restore = DeferredVolumeRestore<Client>()
        restore.keep(a, 0.8)
        restore.acceptedFor(Client())
        assertTrue("another session's restore settles nothing here", restore.isPending)
        restore.acceptedFor(a)
        assertFalse(restore.isPending)
        assertNull("not reapplied on the next play", restore.dueFor(a))
    }
}
