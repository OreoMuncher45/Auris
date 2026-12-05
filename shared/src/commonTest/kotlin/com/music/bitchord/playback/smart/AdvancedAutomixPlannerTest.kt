package com.music.bitchord.playback.smart

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class AdvancedAutomixPlannerTest {

    /** A synthetic, fully analysed track on a steady grid. */
    private fun track(
        id: String,
        bpm: Double,
        key: String,
        vocal: Double,
        duration: Double = 200.0,
    ): TrackAnalysis {
        val beat = 60.0 / bpm
        val downbeats = generateSequence(0.5) { it + 4 * beat }.takeWhile { it < duration - 1 }.toList()
        val energy = (0 until (duration * 2).toInt()).map { EnergySample(it / 2.0, 1.0) }
        return TrackAnalysis(
            status = TrackAnalysis.STATUS_READY,
            trackId = id,
            duration = duration,
            bpm = bpm,
            beatInterval = beat,
            beatConfidence = 0.9,
            downbeats = downbeats,
            phraseBoundaries = downbeats.filterIndexed { index, _ -> index % 8 == 0 },
            firstBeat = 0.5,
            key = key,
            keyConfidence = 0.9,
            audibleStartTime = 0.5,
            contentEndTime = duration - 2,
            mixInTime = downbeats[4],
            energyCurve = energy,
            vocalProbability = vocal,
        )
    }

    private fun plan(
        current: TrackAnalysis,
        next: TrackAnalysis,
        advanced: Boolean,
        override: AutomixOverride? = null,
    ) = planTransition(
        analysis = current,
        nextAnalysis = next,
        currentTrack = TransitionTrackInfo(current.trackId, (current.duration * 1000).toLong()),
        nextTrack = TransitionTrackInfo(next.trackId, (next.duration * 1000).toLong()),
        currentTime = 10.0,
        duration = current.duration,
        mode = CrossfadeMode.SMART,
        advanced = advanced,
        override = override,
    )

    @Test
    fun offLeavesEveryPlanAsItWas() {
        val current = track("a", 120.0, "C major", vocal = 0.9)
        val next = track("b", 97.0, "F♯ major", vocal = 0.9)
        assertEquals(
            planTransition(
                analysis = current,
                nextAnalysis = next,
                currentTrack = TransitionTrackInfo("a", 200_000),
                nextTrack = TransitionTrackInfo("b", 200_000),
                currentTime = 10.0,
                duration = 200.0,
                mode = CrossfadeMode.SMART,
            ),
            plan(current, next, advanced = false),
        )
    }

    @Test
    fun aPairThatCannotBeatMatchIsFilteredNotCut() {
        // Tempo out of reach, clashing keys, both sung: once a cut, which was
        // heard as the outgoing song glitching. Now always a filter ride.
        val current = track("a", 120.0, "C major", vocal = 0.9)
        val next = track("b", 97.0, "F♯ major", vocal = 0.9)
        val plan = plan(current, next, advanced = true)
        assertEquals(TransitionStyle.DJ_FILTER, plan.transitionStyle)
        assertEquals(1.0, plan.incomingPlaybackRate)
        assertEquals(1.0, plan.outgoingPlaybackRate)
        assertEquals(MIN_TRANSITION_BARS, plan.transitionBars)
        assertEquals(MIN_TRANSITION_BARS * BEATS_PER_BAR, plan.transitionBeats)
        assertEquals(4 * 0.5 * MIN_TRANSITION_BARS, plan.fadeSeconds, 1e-6)
    }

    @Test
    fun fallbackGestureIsStablePerPairButVariesAcrossPairs() {
        val current = track("stable-out", 120.0, "C major", vocal = 0.5)
        val variants = (0 until 24).map { index ->
            val next = track("incoming-$index", 97.0, "F♯ major", vocal = 0.5)
            val first = plan(current, next, advanced = true)
            val replay = plan(current, next, advanced = true)
            assertEquals(first.filterVariant, replay.filterVariant)
            assertEquals(MIN_TRANSITION_BARS, first.transitionBars)
            first.filterVariant
        }.toSet()
        assertEquals(
            setOf(
                FilterTransitionVariant.SWEEP,
                FilterTransitionVariant.BASS_HANDOFF,
                FilterTransitionVariant.ECHO_RIDE,
            ),
            variants,
        )
    }

    @Test
    fun theListenerCanTurnTheFilterOffAndKeepBothBasses() {
        val current = track("a", 120.0, "C major", vocal = 0.1)
        val next = track("b", 97.0, "F♯ major", vocal = 0.1)
        val planned = plan(
            current,
            next,
            advanced = true,
            override = AutomixOverride(filter = FilterTransitionVariant.FULL_RANGE),
        )

        assertEquals(TransitionStyle.DJ_FILTER, planned.transitionStyle)
        assertEquals(FilterTransitionVariant.FULL_RANGE, planned.filterVariant)
        assertEquals(0.0, planned.filterSweep)
    }

    @Test
    fun theListenerCanAskForAHardBassSwitch() {
        val current = track("a", 120.0, "C major", vocal = 0.1)
        val next = track("b", 97.0, "F♯ major", vocal = 0.1)
        val planned = plan(
            current,
            next,
            advanced = true,
            override = AutomixOverride(filter = FilterTransitionVariant.HARD_BASS_SWAP),
        )

        assertEquals(TransitionStyle.DJ_FILTER, planned.transitionStyle)
        assertEquals(FilterTransitionVariant.HARD_BASS_SWAP, planned.filterVariant)
        assertEquals(0.0, planned.filterSweep)
    }

    @Test
    fun anInstrumentalFilterExitEchoesOnTheBeatWithRoomForTheTail() {
        // An instrumental exit ending well before the file does is safe to trail.
        val current = track("a", 120.0, "C major", vocal = 0.1).let {
            it.copy(contentEndTime = it.duration - 20, vocalActivityMask = it.energyCurve.map { 0.0 })
        }
        val plan = (0 until 100).asSequence().map { index ->
            val next = track("echo-$index", 97.0, "F♯ major", vocal = 0.1)
                .let { it.copy(vocalActivityMask = it.energyCurve.map { 0.0 }) }
            plan(current, next, advanced = true)
        }
            .first { it.filterVariant == FilterTransitionVariant.ECHO_RIDE }
        assertEquals(TransitionStyle.DJ_FILTER, plan.transitionStyle)
        assertEquals(0.5, plan.echoSeconds, 1e-6, "a one-beat echo")
        assertTrue(
            plan.transitionEnd + echoTailSeconds(plan.echoSeconds) <= current.duration,
            "the tail would outlast the outgoing file",
        )
    }

    @Test
    fun twoVocalTracksOverrideRandomFallbackWithVocalSafeSweep() {
        val current = track("vocal-out", 120.0, "C major", vocal = 0.9)
        val next = track("vocal-in", 97.0, "F♯ major", vocal = 0.9)
        val plan = plan(current, next, advanced = true)
        assertEquals(FilterTransitionVariant.SWEEP, plan.filterVariant)
        assertTrue(plan.vocalOverlap >= 0.5, "missing masks must be treated conservatively")
        assertEquals(0.0, plan.echoSeconds)
    }

    @Test
    fun aSlowerIncomingSongIsSpedUpToMatch() {
        val current = track("a", 120.0, "C major", vocal = 0.1)
        val next = track("b", 111.0, "C major", vocal = 0.1)
        val plan = plan(current, next, advanced = true)
        assertEquals(TransitionStyle.DJ_BLEND, plan.transitionStyle, "8% apart should now beat-match")
        assertEquals(120.0 / 111.0, plan.incomingPlaybackRate, 1e-3)
        assertEquals(1.0, plan.outgoingPlaybackRate)
    }

    @Test
    fun anExplicitFilterWinsOverABeatMatchedBlend() {
        val current = track("same-a", 120.0, "C major", vocal = 0.1)
        val next = track("same-b", 111.0, "C major", vocal = 0.1)
        assertEquals(TransitionStyle.DJ_BLEND, plan(current, next, advanced = true).transitionStyle)

        val chosen = plan(
            current,
            next,
            advanced = true,
            override = AutomixOverride(filter = FilterTransitionVariant.HARD_BASS_SWAP),
        )
        assertEquals(TransitionStyle.DJ_FILTER, chosen.transitionStyle)
        assertEquals(FilterTransitionVariant.HARD_BASS_SWAP, chosen.filterVariant)
    }

    @Test
    fun aFasterIncomingSongDoesNotRetempoTheAudibleOutgoingDeck() {
        val current = track("a", 120.0, "C major", vocal = 0.1)
        val next = track("b", 130.0, "C major", vocal = 0.1)
        val plan = plan(current, next, advanced = true)
        assertEquals(TransitionStyle.DJ_FILTER, plan.transitionStyle)
        assertEquals(1.0, plan.incomingPlaybackRate, "the incoming song is never slowed")
        assertEquals(1.0, plan.outgoingPlaybackRate, "an audible deck must never change speed")
        // Classic keeps its old answer: slow the incoming track down.
        assertTrue(plan(current, next, advanced = false).incomingPlaybackRate < 1.0)
    }

    @Test
    fun tempiMoreThanTenPercentApartAreNotBeatMatched() {
        val current = track("a", 120.0, "C major", vocal = 0.1)
        val next = track("b", 134.0, "C major", vocal = 0.1)
        val plan = plan(current, next, advanced = true)
        assertNotEquals(TransitionStyle.DJ_BLEND, plan.transitionStyle)
        assertEquals(1.0, plan.incomingPlaybackRate)
        assertEquals(1.0, plan.outgoingPlaybackRate)
    }

    @Test
    fun aBlendNeverEchoes() {
        val current = track("a", 120.0, "C major", vocal = 0.9)
        val next = track("b", 120.0, "C major", vocal = 0.9)
        assertEquals(0.0, plan(current, next, advanced = true).echoSeconds)
    }

    @Test
    fun neverSkipsMoreThanAQuarterOfTheIncomingSong() {
        val current = track("a", 120.0, "C major", vocal = 0.1)
        // A main drop three quarters of the way in outranks everything else.
        val next = track("b", 120.0, "C major", vocal = 0.1).let {
            it.copy(mixInCandidates = listOf(MixCandidate(it.downbeats[70], 1.0, "main_drop")), mixInTime = it.downbeats[70])
        }
        assertTrue(next.downbeats[70] > 0.25 * next.duration, "the fixture's drop must sit past the limit")
        for (advanced in listOf(false, true)) {
            val plan = plan(current, next, advanced)
            assertTrue(
                plan.incomingCueTime <= 0.25 * next.duration + 1e-6,
                "advanced=$advanced cued the incoming song at ${plan.incomingCueTime}s of ${next.duration}s",
            )
        }
    }

    @Test
    fun anAdvancedOverlapIsWholeBars() {
        val current = track("a", 120.0, "C major", vocal = 0.1)
        val next = track("b", 110.0, "G major", vocal = 0.1)
        val plan = plan(current, next, advanced = true)
        assertTrue(plan.beatSeconds > 0, "a trusted grid should be passed to the renderer")
        val bars = plan.fadeSeconds / (4 * plan.beatSeconds)
        assertEquals(bars.toInt().toDouble(), bars, 1e-6, "overlap of $bars bars")
        assertEquals(plan.transitionBars * BEATS_PER_BAR, plan.transitionBeats)
        assertTrue(!plan.phaseLock, "phase correction must not pulse AudioTrack speed while audible")
    }

    @Test
    fun theRecommendedRangeRunsFromFourToThirtyTwoBars() {
        assertEquals(
            MIN_TRANSITION_BARS,
            recommendedTransitionBars(
                tempoFar = true,
                keyClash = false,
                vocalConflict = false,
                keyCompatible = false,
                phaseLockable = false,
                calm = false,
            ),
        )
        assertEquals(
            MAX_TRANSITION_BARS,
            recommendedTransitionBars(
                tempoFar = false,
                keyClash = false,
                vocalConflict = false,
                keyCompatible = true,
                phaseLockable = true,
                calm = true,
            ),
        )
    }

    @Test
    fun aCalmCompatiblePairCanRenderTheFullThirtyTwoBars() {
        val current = track("long-out", 120.0, "C major", vocal = 0.1, duration = 300.0).let {
            it.copy(
                energyCurve = it.energyCurve.map { sample ->
                    if (sample.time >= it.duration - 4.0) sample.copy(energy = 0.1) else sample
                },
            )
        }
        val next = track("long-in", 120.0, "C major", vocal = 0.1, duration = 300.0).let {
            it.copy(
                mixInTime = it.downbeats[37],
                energyCurve = it.energyCurve.map { sample ->
                    if (sample.time <= 4.0) sample.copy(energy = 0.1) else sample
                },
            )
        }

        val plan = plan(current, next, advanced = true)

        assertEquals(MAX_TRANSITION_BARS, plan.transitionBars)
        assertEquals(MAX_TRANSITION_BARS * BEATS_PER_BAR, plan.transitionBeats)
        assertEquals(MAX_TRANSITION_BARS * BEATS_PER_BAR * 0.5, plan.fadeSeconds, 1e-6)
    }

    @Test
    fun octaveEquivalentTempiShareOneMusicalGrid() {
        val current = track("double-time", 126.0, "C major", vocal = 0.1)
        val next = track("half-time", 63.0, "C major", vocal = 0.1)
        val plan = plan(current, next, advanced = true)

        assertEquals(TransitionStyle.DJ_BLEND, plan.transitionStyle)
        assertEquals(1.0, plan.incomingPlaybackRate)
        assertTrue(plan.transitionBars in MIN_TRANSITION_BARS..MAX_TRANSITION_BARS)
        assertEquals(plan.transitionBars * BEATS_PER_BAR, plan.transitionBeats)
        assertEquals(
            plan.transitionBars * BEATS_PER_BAR * (60.0 / 126.0),
            plan.fadeSeconds,
            1e-6,
        )
    }

    @Test
    fun durationAndRunwayCapsReduceTheRenderedOverlap() {
        val current = track("short-out", 120.0, "C major", vocal = 0.1, duration = 45.0)
        val next = track("short-in", 120.0, "C major", vocal = 0.1, duration = 45.0)
        val plan = plan(current, next, advanced = true)

        assertTrue(plan.transitionBars in MIN_TRANSITION_BARS..MAX_TRANSITION_BARS)
        assertTrue(plan.transitionBars < MAX_TRANSITION_BARS)
        assertTrue(plan.transitionStart >= 5.0, "the outgoing track keeps its clearance")
        assertEquals(plan.transitionBars * BEATS_PER_BAR, plan.transitionBeats)
        assertEquals(
            plan.transitionBars * BEATS_PER_BAR * (60.0 / 120.0),
            plan.fadeSeconds,
            1e-6,
        )
    }

    @Test
    fun classicModeKeepsItsHistoricalCompactRange() {
        val current = track("classic-out", 120.0, "C major", vocal = 0.1)
        val next = track("classic-in", 97.0, "F♯ major", vocal = 0.1)
        val plan = plan(current, next, advanced = false)

        assertTrue(plan.fadeSeconds <= 12.0)
        assertTrue(plan.transitionBars in 1..4)
    }
}
