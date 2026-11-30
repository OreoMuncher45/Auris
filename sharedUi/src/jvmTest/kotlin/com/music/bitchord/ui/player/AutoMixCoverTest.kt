package com.music.bitchord.ui.player

import coil3.Image
import coil3.PlatformContext
import coil3.memory.MemoryCache
import com.music.bitchord.data.model.QueueEntryIdentity
import com.music.bitchord.playback.AutoMixArtworkWindow
import com.music.bitchord.playback.AutoMixVisualPhase
import com.music.bitchord.playback.AutoMixVisualState
import com.music.bitchord.playback.AutoMixVisualTrack
import org.jetbrains.skia.Canvas
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** Ported from BitChord, without its Canvas cases. */
class AutoMixCoverTest {
    private val outgoing = QueueEntryIdentity("a", null, 0)
    private val incoming = QueueEntryIdentity("b", null, 0)
    private val visual = AutoMixVisualState(
        1L, AutoMixVisualTrack(outgoing, 0, null), AutoMixVisualTrack(incoming, 1, null),
        phase = AutoMixVisualPhase.MIXING, swapSeconds = 0.5,
        artworkWindow = AutoMixArtworkWindow(1.0, 3.0), audioSeconds = 0.5,
    )

    @Test
    fun missingThumbnailAtOverlapUsesFallbackAndCannotJoinLater() {
        val base = cover()
        var prepared: DecodedAutoMixCover? = null
        val state = AutoMixCoverState({ base }, { prepared })
        state.bind(incoming, null, visual)
        state.update(visual)
        assertNull(state.framesFor(incoming))
        prepared = cover()
        state.update(visual.copy(audioSeconds = 0.75))
        state.update(visual.copy(audioSeconds = 1.5, artworkProgress = 0.25f))
        assertNull(state.framesFor(incoming))
    }

    @Test
    fun preparedThumbnailFollowsTheClockAndPromotesOnCompletion() {
        val base = cover()
        val next = cover()
        val state = AutoMixCoverState({ base }, { next })
        state.bind(incoming, null, visual)
        state.update(visual)
        assertSame(base, state.framesFor(incoming)?.base)
        assertSame(next, state.framesFor(incoming)?.incoming)
        assertEquals(0f, state.framesFor(incoming)?.progress())
        state.update(visual.copy(audioSeconds = 1.5, artworkProgress = 0.25f))
        val frames = assertNotNull(state.framesFor(incoming))
        assertSame(next, frames.incoming)
        assertEquals(0.25f, frames.progress())
        state.update(visual.copy(phase = AutoMixVisualPhase.COMPLETED))
        assertSame(next, state.framesFor(incoming)?.base)
        assertNull(state.framesFor(incoming)?.incoming)
    }

    @Test
    fun missingDeadlineOrCancellationCannotStartTheSameGenerationLater() {
        val base = cover()
        var prepared: DecodedAutoMixCover? = null
        val state = AutoMixCoverState({ base }, { prepared })
        state.bind(outgoing, null, visual)
        state.update(visual)
        state.update(visual.copy(audioSeconds = 1.1, artworkProgress = 0.05f))
        prepared = cover()
        state.update(visual.copy(audioSeconds = 1.2, artworkProgress = 0.1f))
        assertNull(state.framesFor(outgoing))
        state.update(visual.copy(phase = AutoMixVisualPhase.CANCELLED))
        state.update(visual.copy(audioSeconds = 1.5, artworkProgress = 0.25f))
        assertNull(state.framesFor(outgoing))
    }

    @Test
    fun alreadyPromotedPixelsSurviveMetadataArrivingBeforeTheNextCollectorTick() {
        val base = cover()
        val next = cover()
        val last = cover()
        val state = AutoMixCoverState({ if (it.generation == 1L) base else null }, { if (it == 1L) next else last })
        state.bind(incoming, null, visual)
        state.update(visual)
        state.update(visual.copy(phase = AutoMixVisualPhase.COMPLETED))
        val reverse = visual.copy(generation = 2L, outgoing = visual.incoming, incoming = visual.outgoing)
        state.bind(outgoing, null, reverse)
        state.update(reverse)
        val frames = assertNotNull(state.framesFor(outgoing))
        assertSame(next, frames.base)
        assertSame(last, frames.incoming)
        assertEquals(2L, frames.generation)
    }

    @Test
    fun artworkPreferencesAreIndependentUnderTheAutoMixParent() {
        val defaults = AutoMixArtworkPreferences()
        // Both artwork transitions are opt-in.
        assertFalse(defaults.gate(automix = true).allows(1L))
        assertFalse(defaults.gate(automix = true, mini = true).allows(1L))
        for (autoMix in listOf(false, true)) for (art in listOf(false, true)) for (mini in listOf(false, true)) {
            val preferences = defaults.copy(artTransition = art, miniPlayerTransition = mini)
            assertEquals(autoMix && art, preferences.gate(automix = autoMix).allows(1L))
            assertEquals(autoMix && mini, preferences.gate(automix = autoMix, mini = true).allows(1L))
            assertEquals(mini, preferences.miniPlayerTransition)
        }
    }

    @Test
    fun disablingFullArtDoesNotCancelTheMiniPlayersCurrentGeneration() {
        val base = cover()
        val next = cover()
        val mini = AutoMixCoverState({ base }, { next })
        mini.bind(incoming, null, visual)
        mini.update(visual)
        val disabled = AutoMixArtworkPreferences(artTransition = false, miniPlayerTransition = true, skipArtworkThrough = visual.generation)
        assertEquals(false, disabled.allows(automix = true, generation = visual.generation))
        val miniGate = disabled.gate(automix = true, mini = true)
        mini.update(visual, miniGate)
        assertSame(next, mini.framesFor(incoming, miniGate)?.incoming)
        val reenabled = disabled.copy(artTransition = true)
        assertEquals(false, reenabled.allows(automix = true, generation = visual.generation))
        assertTrue(reenabled.allows(automix = true, generation = visual.generation, mini = true))
    }

    @Test
    fun miniOnlyCancellationSettlesSelectedArtworkWithoutReplayingTheMix() {
        val base = cover()
        val next = cover()
        val full = AutoMixCoverState({ base }, { next })
        val mini = AutoMixCoverState({ base }, { next })
        for (surface in listOf(full, mini)) {
            surface.bind(incoming, null, visual)
            surface.update(visual)
            assertSame(next, surface.framesFor(incoming)?.incoming)
        }
        val disabled = AutoMixArtworkPreferences(artTransition = true, miniPlayerTransition = false, skipMiniThrough = visual.generation)
        val miniGate = disabled.gate(automix = true, mini = true)
        assertSame(next, mini.framesFor(incoming, miniGate)?.base)
        assertNull(mini.framesFor(incoming, miniGate)?.incoming)
        mini.update(visual, miniGate)
        val enabled = disabled.copy(miniPlayerTransition = true)
        mini.update(visual, enabled.gate(automix = true, mini = true))
        assertNull(mini.framesFor(incoming)?.incoming)
        assertTrue(enabled.gate(automix = true, mini = true).allows(visual.generation + 1))
        assertSame(next, full.framesFor(incoming, enabled.gate(automix = true))?.incoming)
    }

    @Test
    fun aCoverHeldByTheRevealTellsTheSleeveNotToSlide() {
        val prepared = cover()
        val state = AutoMixCoverState({ cover() }, { prepared })
        state.bind(outgoing, null, visual)
        assertFalse(state.holdsCover())
        state.update(visual)
        assertTrue(state.holdsCover())
        state.bind(incoming, null, visual)
        assertTrue(state.holdsCover())
        state.update(visual.copy(phase = AutoMixVisualPhase.CANCELLED))
        // Settled onto the incoming cover without a second reveal.
        val settled = state.framesFor(incoming)
        assertSame(prepared, settled?.base)
        assertNull(settled?.incoming)
    }

    @Test
    fun aTrackChangeAnnouncedBeforeTheMixIsTakenUpStillHoldsTheSleeve() {
        val state = AutoMixCoverState({ cover() }, { cover() })
        state.bind(outgoing, null, visual.copy(phase = AutoMixVisualPhase.ARMED))
        // The metadata moves to the incoming track before the collector sees MIXING.
        state.bind(incoming, null, visual)
        assertTrue(state.holdsCover())
        // A mix that is then cancelled lets the next change slide again.
        state.update(visual.copy(phase = AutoMixVisualPhase.CANCELLED))
        assertFalse(state.holdsCover())
    }

    @Test
    fun aPendingHoldEndsWhenItsMixIsAbandoned() {
        val state = AutoMixCoverState({ cover() }, { cover() })
        state.bind(outgoing, null, visual.copy(phase = AutoMixVisualPhase.ARMED))
        state.bind(incoming, null, visual)
        assertTrue(state.holdsCover())
        // Its own ARMED, sent again, keeps it...
        state.update(visual.copy(phase = AutoMixVisualPhase.ARMED))
        assertTrue(state.holdsCover())
        // ...but no mix at all ends it.
        state.update(null)
        assertFalse(state.holdsCover())
    }

    @Test
    fun aGateThatSkipsTheGenerationLeavesTheArtworkAlone() {
        val state = AutoMixCoverState({ cover() }, { cover() })
        val skipped = AutoMixArtworkGate(enabled = true, skipThrough = visual.generation)
        state.bind(outgoing, null, visual)
        state.update(visual, skipped)
        assertNull(state.framesFor(outgoing, skipped))
        assertFalse(state.holdsCover())
    }

    @Test
    fun aPromotedCoverIsWhatTheNextTrackStandsOn() {
        val previous = MemoryCache.Key("a-cover")
        val bKey = MemoryCache.Key("b-cover")
        val next = cover(bKey)
        // The incoming track's artwork, its own cover not drawn yet: it stands on A's.
        val art = PlayerArtwork("b", PlatformContext.INSTANCE, 600, previous)
        val state = AutoMixCoverState({ cover() }, { next })
        state.bind(incoming, art, visual)
        state.update(visual)
        assertEquals(previous, art.lastCover, "while the reveal runs, A is what is on screen")
        state.update(visual.copy(phase = AutoMixVisualPhase.COMPLETED))
        assertEquals(bKey, art.lastCover)
    }

    @Test
    fun aCoverPromotedBeforeTheMetadataMovesLeavesTheOutgoingArtworkStandingOnItsOwnCover() {
        val aKey = MemoryCache.Key("a-cover")
        val bKey = MemoryCache.Key("b-cover")
        val art = PlayerArtwork("a", PlatformContext.INSTANCE, 600)
        art.noteDecoded(aKey, displayed = true)
        val state = AutoMixCoverState({ cover() }, { cover(bKey) })
        state.bind(outgoing, art, visual)
        state.update(visual)
        state.update(visual.copy(phase = AutoMixVisualPhase.COMPLETED))
        // The overlay is gone and A's own cover shows: A is what a skip stands on.
        assertEquals(aKey, art.lastCover)
    }

    @Test
    fun aHoldKeptAcrossTheMetadataMoveKeepsTheOutgoingArtworkForTheReveal() {
        val aCover = cover()
        val bCover = cover()
        val artA = PlayerArtwork("a", PlatformContext.INSTANCE, 600)
        artA.noteDecodedCover(aCover, duringMix = null)
        val artB = PlayerArtwork("b", PlatformContext.INSTANCE, 600)
        // No mini-player source: the outgoing cover can only come from A's artwork.
        val state = AutoMixCoverState(null, { bCover })
        val armed = visual.copy(phase = AutoMixVisualPhase.ARMED)
        state.bind(outgoing, artA, armed)
        // The metadata moves to B before the collector takes the mix up.
        state.bind(incoming, artB, visual)
        // ARMED re-sent for the same mix, then MIXING.
        state.update(armed)
        state.update(visual)
        val frames = assertNotNull(state.framesFor(incoming))
        assertSame(aCover, frames.base)
        assertSame(bCover, frames.incoming)
    }

    @Test
    fun aRepeatDecodeOfTheSameCoverDuringAMixKeepsItTheOutgoingCover() {
        val aKey = MemoryCache.Key("a-cover")
        val art = PlayerArtwork("a", PlatformContext.INSTANCE, 600)
        art.noteDecodedCover(cover(aKey), duringMix = null)
        // The painter remounts once mix 1 is published: same pixels, same key.
        art.noteDecodedCover(cover(aKey), duringMix = 1L)
        assertNotNull(art.decodedCoverBefore(1L))
        // A different cover landing during the mix is not its outgoing cover.
        art.noteDecodedCover(cover(MemoryCache.Key("b-cover")), duringMix = 1L)
        assertNull(art.decodedCoverBefore(1L))
    }

    @Test
    fun aMiniCoverSharedByTheNextTrackPassesToItWithoutANewLoad() {
        val shared = cover()
        val mini = DisplayedMiniCovers()
        // A shows the artwork; a manual skip to B keeps the same URL, so Coil reports nothing new.
        mini.remember(outgoing, shared, "art-url", visual = null)
        mini.follow(incoming, "art-url")
        // At the next mix, B to C, B's pixels are the outgoing cover.
        val next = visual.copy(generation = 2L, outgoing = AutoMixVisualTrack(incoming, 1, null))
        assertSame(shared, mini.before(next))
        // A different artwork waits for its own success.
        val other = DisplayedMiniCovers()
        other.remember(outgoing, shared, "art-a", visual = null)
        other.follow(incoming, "art-b")
        assertNull(other.before(next))
    }

    @Test
    fun aMiniCoverPassedOnBeforeTheFirstMixSampleIsStillTheOutgoingCover() {
        val shared = cover()
        val mini = DisplayedMiniCovers()
        mini.remember(outgoing, shared, "art-url", visual = null)
        // The incoming row keeps the painter before the collector sees MIXING.
        mini.follow(incoming, "art-url")
        assertSame(shared, mini.before(visual))
        // Pixels decoded during the mix are never the outgoing cover, even once passed on.
        val during = DisplayedMiniCovers()
        during.remember(outgoing, shared, "art-url", visual = visual)
        during.follow(incoming, "art-url")
        assertNull(during.before(visual))
    }

    @Test
    fun aMiniCoverLoadedThroughTheYouTubeFallbackIsStillThisModels() {
        val sd = "https://i.ytimg.com/vi/abc/sddefault.jpg"
        assertTrue(answersModel(sd, sd))
        assertTrue(answersModel(sd, "https://i.ytimg.com/vi/abc/hqdefault.jpg"))
        // Another track's cover, or another model's fallback, is stale.
        assertFalse(answersModel(sd, "https://i.ytimg.com/vi/xyz/hqdefault.jpg"))
        assertFalse(answersModel("https://example.com/a.jpg", "https://i.ytimg.com/vi/abc/hqdefault.jpg"))
    }

    private fun cover(key: MemoryCache.Key?) = DecodedAutoMixCover(cover().image, key)

    private fun cover() = DecodedAutoMixCover(object : Image {
        override val width = 1
        override val height = 1
        override val size = 4L
        override val shareable = true
        override fun draw(canvas: Canvas) = error("This test exercises cover ownership, not rendering")
    }, null)
}
