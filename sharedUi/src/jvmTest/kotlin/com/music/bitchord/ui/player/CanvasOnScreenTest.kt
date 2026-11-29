package com.music.bitchord.ui.player

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CanvasOnScreenTest {
    private fun shown(
        hasCanvas: Boolean = true,
        landscape: Boolean = false,
        heroMode: Boolean = true,
        heroClipMounted: Boolean = true,
        collapsePastHalf: Boolean = false,
    ) = canvasOnScreen(hasCanvas, landscape, heroMode, heroClipMounted, collapsePastHalf)

    @Test
    fun noCanvasIsNeverShown() {
        assertFalse(shown(hasCanvas = false))
        assertFalse(shown(hasCanvas = false, landscape = true))
    }

    @Test
    fun aPortraitBannerUnmountedByAPanelIsNotShown() {
        assertTrue(shown())
        // Lyrics or queue open: the banner clip is gone, the still cover may reveal.
        assertFalse(shown(heroClipMounted = false))
        // Still mounted while the panel opens, but faded out past half: not shown.
        assertFalse(shown(heroClipMounted = true, collapsePastHalf = true))
    }

    @Test
    fun aSleeveClipCountsUntilTheCollapsePassesHalf() {
        assertTrue(shown(heroMode = false, heroClipMounted = false))
        assertFalse(shown(heroMode = false, heroClipMounted = false, collapsePastHalf = true))
    }

    @Test
    fun landscapeShowsAnyClip() {
        assertTrue(shown(landscape = true, heroClipMounted = false, collapsePastHalf = true))
    }
}
