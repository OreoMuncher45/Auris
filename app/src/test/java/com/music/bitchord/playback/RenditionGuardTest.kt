package com.music.bitchord.playback

import com.music.bitchord.playback.smart.AutomixAnalysisSource
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test

/** A resolve for the player's own YouTube entry is held to that entry's rendition. */
class RenditionGuardTest {

    private var premium = false

    init {
        AutomixAnalysisSource.rendition = { if (premium) "premium" else null }
    }

    @After fun restore() {
        AutomixAnalysisSource.rendition = { null }
    }

    private fun switchTo(on: Boolean) {
        premium = on
        RenditionGuard.switched()
    }

    @Test
    fun premiumSwitchedOnAfterTheOrdinaryKeyWasChosenRefusesTheOpen() {
        // The key was chosen while ordinary; Premium came on before the resolve.
        switchTo(true)
        var resolved = false
        assertThrows(RenditionGuard.RenditionChanged::class.java) {
            RenditionGuard.bound("vid", "vid") { resolved = true }
        }
        assertFalse("nothing is resolved for the wrong entry", resolved)
    }

    @Test
    fun premiumSwitchedOnAndBackOffDuringTheResolveRefusesIt() {
        assertThrows(RenditionGuard.RenditionChanged::class.java) {
            RenditionGuard.bound("vid", "vid") {
                switchTo(true)
                switchTo(false)
                "https://yt/premium-maybe"
            }
        }
    }

    @Test
    fun aResolveUnderTheKeysOwnRenditionGoesThrough() {
        switchTo(true)
        assertEquals("ok", RenditionGuard.bound("vid", "vid#premium") { "ok" })
    }

    @Test
    fun keysOtherThanThePlayersOwnEntriesAreLeftAlone() {
        switchTo(true)
        assertEquals("upgrade", RenditionGuard.bound("vid", "vid#hifi") { "upgrade" })
        assertEquals("none", RenditionGuard.bound("vid", null) { "none" })
    }

    @Test
    fun theSubstitutionBucketIsHeldToItsRenditionToo() {
        // YouTube's answer can be filed under #alt2; Premium has its own bucket.
        switchTo(true)
        assertThrows(RenditionGuard.RenditionChanged::class.java) {
            RenditionGuard.bound("vid", "vid#alt2-noatmos") { "ordinary bucket" }
        }
        assertEquals("ok", RenditionGuard.bound("vid", "vid#alt2-noatmos-premium") { "ok" })
    }
}
