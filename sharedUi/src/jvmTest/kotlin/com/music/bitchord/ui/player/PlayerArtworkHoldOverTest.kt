package com.music.bitchord.ui.player

import coil3.PlatformContext
import coil3.memory.MemoryCache
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class PlayerArtworkHoldOverTest {
    private val previous = MemoryCache.Key("content://media/external/audio/albumart/1")

    /** What a request with no error image carries: Coil fills in its empty factory, not null. */
    private val noErrorImage = coil3.request.ImageRequest.Builder(PlatformContext.INSTANCE).data("x").build().defined.errorFactory

    @Test
    fun theNextCoverLoadsOverTheLastOne() {
        val art = PlayerArtwork("content://media/external/audio/albumart/2", PlatformContext.INSTANCE, 600, previous)
        assertEquals(previous, art.request.placeholderMemoryCacheKey)
    }

    @Test
    fun aCoverSkippedBeforeItLoadedPassesTheLastOneOn() {
        val skipped = PlayerArtwork("content://media/external/audio/albumart/2", PlatformContext.INSTANCE, 600, previous)
        assertEquals(previous, skipped.lastCover)
    }

    @Test
    fun theFirstCoverHasNothingToStandOn() {
        val art = PlayerArtwork("content://media/external/audio/albumart/1", PlatformContext.INSTANCE, 600)
        assertNull(art.request.placeholderMemoryCacheKey)
        assertNull(art.lastCover)
    }

    @Test
    fun aCoverDecodedBehindTheRevealIsNotTheNextOnesPlaceholder() {
        val b = PlayerArtwork("content://media/external/audio/albumart/2", PlatformContext.INSTANCE, 600, previous)
        val bKey = MemoryCache.Key("content://media/external/audio/albumart/2")
        // B decodes while the reveal still shows A in its place.
        b.noteDecoded(bKey, displayed = false)
        assertEquals(previous, b.lastCover, "a skip mid-reveal must stand on A")
        // The reveal ends and B's painter is drawn: now B is what's on screen.
        b.noteVisible()
        assertEquals(bKey, b.lastCover)
    }

    @Test
    fun aCoverDecodedOnScreenIsTheNextOnesPlaceholder() {
        val b = PlayerArtwork("content://media/external/audio/albumart/2", PlatformContext.INSTANCE, 600, previous)
        val bKey = MemoryCache.Key("content://media/external/audio/albumart/2")
        b.noteDecoded(bKey, displayed = true)
        assertEquals(bKey, b.lastCover)
    }

    @Test
    fun aFailedGoKeepsTheLastCoverWhileARetryIsStillToCome() {
        val url = "content://media/external/audio/albumart/2"
        for (attempt in 0 until ART_RETRIES) {
            assertTrue(holdsOverOnError(url, attempt, previous), "attempt $attempt")
        }
    }

    @Test
    fun theLastGoSettlesOnTheEmptyTileAsBefore() {
        assertFalse(holdsOverOnError("content://media/external/audio/albumart/2", ART_RETRIES, previous))
    }

    @Test
    fun aTrackWithNoCoverOrNothingToStandOnHoldsNothingOver() {
        assertFalse(holdsOverOnError(null, 0, previous))
        assertFalse(holdsOverOnError("content://media/external/audio/albumart/2", 0, null))
    }

    @Test
    fun theRequestCarriesTheHoldOverAsItsErrorImageThroughTheRetries() {
        val art = PlayerArtwork("content://media/external/audio/albumart/2", PlatformContext.INSTANCE, 600, previous)
        assertNotSame(noErrorImage, art.request.defined.errorFactory)
        // Every retry is a new request, and each one but the last still stands
        // on the last cover if it fails.
        repeat(ART_RETRIES - 1) {
            art.retry()
            assertNotSame(noErrorImage, art.request.defined.errorFactory, "attempt ${art.attempt}")
            assertEquals(previous, art.request.placeholderMemoryCacheKey)
        }
        art.retry()
        assertEquals(ART_RETRIES, art.attempt)
        assertSame(noErrorImage, art.request.defined.errorFactory)
    }

    @Test
    fun theFirstCoverSetsNoErrorImage() {
        val art = PlayerArtwork("content://media/external/audio/albumart/1", PlatformContext.INSTANCE, 600)
        assertSame(noErrorImage, art.request.defined.errorFactory)
    }
}
