package com.music.bitchord

import com.music.bitchord.data.lyrics.LyricLine
import com.music.bitchord.ui.replay.year.BestPart
import com.music.bitchord.ui.replay.year.BestPartStart
import com.music.bitchord.ui.replay.year.Heatmap
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins where the Replay year story starts each song: the bump in YouTube's
 * "Most replayed" curve, else the chorus in the lyrics, else a fixed point.
 */
class ReplayBestPartTest {

    /** A four-minute song in YouTube's hundred equal segments. */
    private val segment = 2_400L

    /**
     * How a real curve looks: hot at the very start, sagging as people drift
     * off, with the chorus standing up out of the sag at [bumpFrom]..[bumpTo].
     */
    private fun decaying(bumpFrom: Int? = null, bumpTo: Int? = null): Heatmap = Heatmap(
        segment,
        List(100) { i ->
            val base = if (i == 0) 1f else 0.6f - 0.003f * i
            val bump = if (bumpFrom != null && bumpTo != null && i in bumpFrom..bumpTo) 0.25f else 0f
            base + bump
        },
    )

    private fun nextAnswer(markers: List<Float>, type: String = "MARKER_TYPE_HEATMAP"): JsonObject =
        buildJsonObject {
            putJsonObject("frameworkUpdates") {
                putJsonObject("entityBatchUpdate") {
                    putJsonArray("mutations") {
                        // A chapters entity first: it is the same shape and must be skipped.
                        addJsonObject {
                            putJsonObject("payload") {
                                putJsonObject("macroMarkersListEntity") {
                                    putJsonObject("markersList") {
                                        put("markerType", "MARKER_TYPE_CHAPTERS")
                                        putJsonArray("markers") {}
                                    }
                                }
                            }
                        }
                        addJsonObject {
                            putJsonObject("payload") {
                                putJsonObject("macroMarkersListEntity") {
                                    putJsonObject("markersList") {
                                        put("markerType", type)
                                        putJsonArray("markers") {
                                            markers.forEachIndexed { i, heat ->
                                                addJsonObject {
                                                    put("startMillis", (i * segment).toString())
                                                    put("durationMillis", segment.toString())
                                                    put("intensityScoreNormalized", heat)
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

    @Test
    fun theHeatMarkersAreReadOutOfTheNextAnswer() {
        val heat = BestPart.parseHeatmap(nextAnswer(decaying(40, 50).intensity))
        assertNotNull(heat)
        assertEquals(segment, heat!!.segmentMs)
        assertEquals(100, heat.intensity.size)
        assertEquals(1f, heat.intensity[0])
    }

    @Test
    fun anAnswerWithoutHeatMarkersHasNoCurve() {
        assertNull(BestPart.parseHeatmap(nextAnswer(decaying().intensity, type = "MARKER_TYPE_CHAPTERS")))
        assertNull(BestPart.parseHeatmap(buildJsonObject { put("contents", "nothing") }))
    }

    @Test
    fun aVideoWithTooFewMarkersHasNoCurve() {
        assertNull(BestPart.parseHeatmap(nextAnswer(List(6) { 0.5f })))
    }

    @Test
    fun theChorusBumpWinsOverTheHotOpening() {
        val start = BestPart.peakMs(decaying(40, 50), durationMs = 240_000)
        assertNotNull(start)
        // Where the bump starts climbing, not its middle and not the opening.
        assertTrue("started at $start", start!! in 38 * segment..41 * segment)
    }

    @Test
    fun aFlatCurveHasNoBestPart() {
        assertNull(BestPart.peakMs(Heatmap(segment, List(100) { 0.4f }), durationMs = 240_000))
    }

    @Test
    fun aShortSongHasNoBestPart() {
        assertNull(BestPart.peakMs(decaying(40, 50), durationMs = 50_000))
    }

    @Test
    fun aBumpInTheLastHalfMinuteDoesNotCount() {
        // 97..99 is the final seven seconds of a four-minute song.
        assertNull(BestPart.peakMs(decaying(97, 99), durationMs = 240_000))
    }

    private val lyrics = listOf(
        LyricLine(10_000, "Woke up early in the morning"),
        LyricLine(14_000, "Coffee on the window sill"),
        LyricLine(18_000, "Every road is getting longer"),
        LyricLine(22_000, ""),
        LyricLine(30_000, "Hold on to me"),
        LyricLine(34_000, "Never let go"),
        LyricLine(50_000, "Streetlights humming out of tune"),
        LyricLine(54_000, "Somebody singing on the bus"),
        LyricLine(70_000, "Hold on to me"),
        LyricLine(74_000, "Never let go"),
        LyricLine(110_000, "Hold on, to me!"),
        LyricLine(114_000, "Never let go"),
    )

    @Test
    fun theChorusIsWhereTheMostRepeatedLinesFirstCome() {
        assertEquals(30_000L, BestPart.chorusMs(lyrics, durationMs = 180_000))
    }

    @Test
    fun theWalkBackStopsAtABreak() {
        // Chorus x3, verse x2: the verse line before the break recurs often
        // enough to look like the chorus's own, but the gap ends the block.
        val song = listOf(
            LyricLine(10_000, "Verse line repeated here"),
            LyricLine(14_000, ""),
            LyricLine(20_000, "Chorus line one"),
            LyricLine(24_000, "Chorus line two"),
            LyricLine(40_000, "Verse line repeated here"),
            LyricLine(44_000, ""),
            LyricLine(50_000, "Chorus line one"),
            LyricLine(54_000, "Chorus line two"),
            LyricLine(80_000, "Chorus line one"),
            LyricLine(84_000, "Chorus line two"),
        )
        assertEquals(20_000L, BestPart.chorusMs(song, durationMs = 180_000))
    }

    @Test
    fun wordsThatNeverRepeatHaveNoChorus() {
        val verses = lyrics.filterNot { it.text.contains("Hold") || it.text.contains("Never") }
        assertNull(BestPart.chorusMs(verses, durationMs = 180_000))
    }

    /**
     * A line sung four times in the opening five seconds and the closing
     * half minute outnumbers a chorus heard twice in between. Only lines a
     * clip may start on set the count, so the chorus is still found.
     */
    @Test
    fun `a line repeated only at the head and tail does not hide the chorus`() {
        val song = listOf(
            LyricLine(500, "Oh oh oh oh"),
            LyricLine(2_000, "Oh oh oh oh"),
            LyricLine(10_000, "Walking down the empty street"),
            LyricLine(40_000, "Here comes the chorus"),
            LyricLine(70_000, "Lights are fading out of view"),
            LyricLine(90_000, "Here comes the chorus"),
            LyricLine(160_000, "Oh oh oh oh"),
            LyricLine(170_000, "Oh oh oh oh"),
        )
        assertEquals(40_000L, BestPart.chorusMs(song, durationMs = 180_000))
    }

    /**
     * The same line once more at 10 s makes it eligible, five times in all,
     * but its head and tail occurrences don't count: once where a clip may
     * start is fewer than the chorus's twice.
     */
    /**
     * Two Hindi lines that differ only in their vowel signs, which are
     * combining marks: dropped, they read as one repeated line and outranked
     * the real chorus.
     */
    @Test
    fun `lines differing only in vowel signs are different lines`() {
        val song = listOf(
            LyricLine(10_000, "तेरा नाम"),
            LyricLine(20_000, "तेरे नाम"),
            LyricLine(30_000, "Walking down the empty street"),
            LyricLine(40_000, "Come back to me"),
            LyricLine(70_000, "Lights are fading out of view"),
            LyricLine(90_000, "Come back to me"),
        )
        assertEquals(40_000L, BestPart.chorusMs(song, durationMs = 180_000))
    }

    /** The same, for combining marks outside the basic plane (two UTF-16 chars each). */
    @Test
    fun `lines differing only in a supplementary-plane mark are different lines`() {
        val song = listOf(
            LyricLine(10_000, "glagol\uD838\uDC00"),
            LyricLine(20_000, "glagol\uD838\uDC01"),
            LyricLine(30_000, "Walking down the empty street"),
            LyricLine(40_000, "Come back to me"),
            LyricLine(70_000, "Lights are fading out of view"),
            LyricLine(90_000, "Come back to me"),
        )
        assertEquals(40_000L, BestPart.chorusMs(song, durationMs = 180_000))
    }

    /**
     * A heat peak just past the opening, with a lyric line inside the
     * opening that the snap would land on: the start stays at the opening's
     * end, not on that line.
     */
    @Test
    fun `a snapped start stays out of the excluded opening`() {
        assertEquals(BestPart.SKIP_HEAD_MS, BestPart.place(5_000, listOf(1_000L), durationMs = 250_000))
        // A start inside the window keeps its lyric alignment.
        assertEquals(39_750L, BestPart.place(40_000, listOf(40_000L), durationMs = 250_000))

        val heat = Heatmap(2_500, List(100) { i -> when (i) { 0 -> 1f; in 2..4 -> 0.7f; else -> 0.2f } })
        val picked = BestPart.pick(heat, listOf(LyricLine(1_000, "Opening line")), durationMs = 250_000)
        assertTrue("${picked.startMs} is inside the opening", picked.startMs >= BestPart.SKIP_HEAD_MS)
    }

    @Test
    fun `a line's head and tail occurrences do not count towards it`() {
        val song = listOf(
            LyricLine(500, "Oh oh oh oh"),
            LyricLine(2_000, "Oh oh oh oh"),
            LyricLine(10_000, "Oh oh oh oh"),
            LyricLine(20_000, "Walking down the empty street"),
            LyricLine(40_000, "Here comes the chorus"),
            LyricLine(70_000, "Lights are fading out of view"),
            LyricLine(90_000, "Here comes the chorus"),
            LyricLine(160_000, "Oh oh oh oh"),
            LyricLine(170_000, "Oh oh oh oh"),
        )
        assertEquals(40_000L, BestPart.chorusMs(song, durationMs = 180_000))
    }

    @Test
    fun theStartIsPulledBackToALineBeginning() {
        // The earlier line is preferred over a slightly nearer later one.
        assertEquals(94_950L, BestPart.snap(96_000, listOf(95_200, 96_500)))
        // No line nearby: a second early.
        assertEquals(95_000L, BestPart.snap(96_000, listOf(10_000, 200_000)))
    }

    @Test
    fun theCurveIsTrustedBeforeTheWordsAndTheWordsBeforeTheFallback() {
        val heat = decaying(40, 50)
        assertEquals(BestPartStart.Source.HEATMAP, BestPart.pick(heat, lyrics, 240_000).source)
        assertEquals(BestPartStart.Source.LYRICS, BestPart.pick(null, lyrics, 240_000).source)
        assertEquals(
            BestPartStart.Source.LYRICS,
            BestPart.pick(Heatmap(segment, List(100) { 0.4f }), lyrics, 240_000).source,
        )
        val nothing = BestPart.pick(null, emptyList(), 200_000)
        assertEquals(BestPartStart.Source.FALLBACK, nothing.source)
        assertEquals(60_000L, nothing.startMs)
    }

    @Test
    fun theFallbackIsPastTheIntroAndBeforeTheEnd() {
        assertEquals(45_000L, BestPart.fallbackMs(0))
        assertEquals(0L, BestPart.fallbackMs(40_000))
        // A minute-long song: 30% would be inside the intro, so it's held at 20 s.
        assertEquals(20_000L, BestPart.fallbackMs(61_000))
        // A long one: 30% in, still well clear of the last half minute.
        assertEquals(90_000L, BestPart.fallbackMs(300_000))
    }

    /**
     * A snap onto a lyric line can move a start up to 1.5 s later. A 200 s
     * track with its peak at 170 s and a line at 171 s snapped to 170.75 s,
     * inside the last half minute the picker keeps clear; it is clamped back
     * to the tail's edge.
     */
    @Test
    fun aStartSnappedIntoTheReservedTailIsClampedBackOut() {
        assertEquals(170_750L, BestPart.snap(170_000L, listOf(171_000L)))
        assertEquals(200_000L - BestPart.SKIP_TAIL_MS, BestPart.place(170_000L, listOf(171_000L), durationMs = 200_000L))
    }

    @Test
    fun aLyricAlignedStartOutsideTheTailIsUnchanged() {
        assertEquals(BestPart.snap(100_000L, listOf(100_500L)), BestPart.place(100_000L, listOf(100_500L), durationMs = 200_000L))
        // Unknown length: nothing to clamp against.
        assertEquals(BestPart.snap(170_000L, listOf(171_000L)), BestPart.place(170_000L, listOf(171_000L), durationMs = 0L))
    }

    /**
     * A quiet stretch makes any wiggle a big ratio: the bump at 80..85 has a
     * larger relative rise but too little absolute lift. Ranked on rise first,
     * it hid the real bump at 20..25 and the whole curve was thrown away.
     */
    @Test
    fun aTallerBumpWithTooLittleLiftDoesNotHideOneThatQualifies() {
        val heat = Heatmap(
            segment,
            List(100) { i ->
                val base = if (i < 60) 0.5f else 0.05f
                val bump = when (i) {
                    in 20..25 -> 0.15f
                    in 80..85 -> 0.025f
                    else -> 0f
                }
                base + bump
            },
        )
        val start = BestPart.peakMs(heat, durationMs = 240_000)
        assertNotNull("the qualifying bump is found", start)
        assertTrue("started at $start", start!! in 17 * segment..21 * segment)
    }
}
