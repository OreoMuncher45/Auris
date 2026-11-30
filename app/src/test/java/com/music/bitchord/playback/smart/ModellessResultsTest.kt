package com.music.bitchord.playback.smart

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ModellessResultsTest {

    private fun analysis(id: String, bpm: Double = 120.0) =
        TrackAnalysis(status = TrackAnalysis.STATUS_READY, trackId = id, duration = 200.0, bpm = bpm)

    private fun cacheOf(vararg entries: Pair<String, TrackAnalysis>) =
        AnalysisResultCache(maxEntries = 16).apply {
            for ((id, analysis) in entries) put(id, analysis) { false }
        }

    @Test
    fun `drop forgets a DSP-only result and its copy so the track is measured again`() {
        val modelless = ModellessResults()
        val dsp = analysis("a")
        val results = cacheOf("a" to dsp, "b" to analysis("b"))
        val tried = mutableSetOf("a#opus", "b#opus")
        val measured = mutableMapOf("a" to "a#opus", "b" to "b#opus")
        modelless.record("a", dsp, "a#opus")

        modelless.drop(results, tried, measured, mutableSetOf(), mutableMapOf())

        assertFalse(results.containsKey("a"))
        assertTrue(results.containsKey("b"))
        assertEquals(setOf("b#opus"), tried)
        assertEquals(mapOf("b" to "b#opus"), measured)
        assertTrue(modelless.isEmpty())
    }

    @Test
    fun `a result replaced since it was recorded is left alone`() {
        val modelless = ModellessResults()
        modelless.record("a", analysis("a"), "a#opus")
        // Equal to the recorded result, but a distinct instance: a replacement.
        val withModels = analysis("a")
        val results = cacheOf("a" to withModels)
        val tried = mutableSetOf("a#hifi")
        val measured = mutableMapOf("a" to "a#hifi")

        modelless.drop(results, tried, measured, mutableSetOf(), mutableMapOf())

        assertSame(withModels, results["a"])
        assertEquals(setOf("a#hifi"), tried)
        assertEquals(mapOf("a" to "a#hifi"), measured)
        assertTrue(modelless.isEmpty())
    }

    @Test
    fun `forget keeps a track measured with the models out of the next drop`() {
        val modelless = ModellessResults()
        val dsp = analysis("a")
        modelless.record("a", dsp, "a#opus")
        modelless.forget("a")
        assertTrue(modelless.isEmpty())

        val results = cacheOf("a" to dsp)
        modelless.drop(results, mutableSetOf("a#opus"), mutableMapOf(), mutableSetOf(), mutableMapOf())
        assertTrue(results.containsKey("a"))
    }

    @Test
    fun `a DSP-only head result gives its prefix one more attempt once the models arrive`() {
        val modelless = ModellessResults()
        val head = analysis("a")
        val results = cacheOf("a" to head)
        val tried = mutableSetOf("a#hifi")
        val measured = mutableMapOf("a" to "a#analysis")
        val provisional = mutableSetOf("a")
        val headAttempts = mutableMapOf(headAttemptKey("a", "a#analysis") to 400_000L)
        modelless.recordHead("a", head, "a#analysis", 400_000L)

        modelless.drop(results, tried, measured, provisional, headAttempts)

        assertFalse(results.containsKey("a"))
        assertTrue(provisional.isEmpty())
        assertTrue(measured.isEmpty())
        assertTrue(headAttempts.isEmpty())
        // The head pass never read the whole-track copy; that stays tried.
        assertEquals(setOf("a#hifi"), tried)
    }

    @Test
    fun `a model-less whole result that replaced a model-less head gives the head's claim back when dropped`() {
        val modelless = ModellessResults()
        val head = analysis("a")
        val whole = analysis("a", bpm = 124.0)
        val headAttempts = mutableMapOf(headAttemptKey("a", "a#analysis") to 400_000L)
        modelless.recordHead("a", head, "a#analysis", 400_000L)
        // The whole-track pass, also without the models, replaces it.
        modelless.record("a", whole, "a#hifi")

        modelless.drop(cacheOf("a" to whole), mutableSetOf("a#hifi"), mutableMapOf("a" to "a#hifi"), mutableSetOf(), headAttempts)

        // The head may be tried again on the same prefix once the models are here.
        assertTrue(headAttempts.isEmpty())
    }

    @Test
    fun `an evicted model-less whole result that replaced a model-less head gives the head's claim back`() {
        val modelless = ModellessResults()
        val headAttempts = mutableMapOf(headAttemptKey("a", "a#analysis") to 400_000L)
        modelless.recordHead("a", analysis("a"), "a#analysis", 400_000L)
        modelless.record("a", analysis("a", bpm = 124.0), "a#hifi")

        modelless.release("a", headAttempts) { null }

        assertTrue(headAttempts.isEmpty())
        assertTrue(modelless.isEmpty())
    }

    @Test
    fun `a replaced head's claim taken again on a larger prefix is kept`() {
        val modelless = ModellessResults()
        val whole = analysis("a", bpm = 124.0)
        val headAttempts = mutableMapOf(headAttemptKey("a", "a#analysis") to 900_000L)
        modelless.recordHead("a", analysis("a"), "a#analysis", 400_000L)
        modelless.record("a", whole, "a#hifi")

        modelless.drop(cacheOf("a" to whole), mutableSetOf(), mutableMapOf(), mutableSetOf(), headAttempts)

        assertEquals(mapOf(headAttemptKey("a", "a#analysis") to 900_000L), headAttempts)
    }

    @Test
    fun `a head claim taken again on a larger prefix is kept`() {
        val modelless = ModellessResults()
        val head = analysis("a")
        val headAttempts = mutableMapOf(headAttemptKey("a", "a#analysis") to 900_000L)
        modelless.recordHead("a", head, "a#analysis", 400_000L)

        modelless.drop(cacheOf("a" to head), mutableSetOf(), mutableMapOf(), mutableSetOf("a"), headAttempts)

        assertEquals(mapOf(headAttemptKey("a", "a#analysis") to 900_000L), headAttempts)
    }

    @Test
    fun `release forgets the record of an evicted result but keeps a newer one`() {
        val modelless = ModellessResults()
        val evicted = analysis("a")
        modelless.record("a", evicted, "a#opus")
        modelless.release("a") { null }
        assertTrue(modelless.isEmpty())

        val current = analysis("a", bpm = 124.0)
        modelless.record("a", current, "a#opus")
        modelless.release("a") { current }
        assertFalse(modelless.isEmpty())
    }

    @Test
    fun anEvictedHeadResultGivesBackItsOwnPrefixClaim() {
        val results = ModellessResults()
        val head = TrackAnalysis(trackId = "a")
        results.recordHead("a", head, "copy", 400_000L)
        val claims = mutableMapOf(headAttemptKey("a", "copy") to 400_000L, "other" to 800_000L)
        results.release("a", claims) { null }
        org.junit.Assert.assertNull(claims[headAttemptKey("a", "copy")])
        assertEquals(800_000L, claims["other"])
        // A newer claim on the same copy is left alone.
        results.recordHead("a", head, "copy", 400_000L)
        claims[headAttemptKey("a", "copy")] = 800_000L
        results.release("a", claims) { null }
        assertEquals(800_000L, claims[headAttemptKey("a", "copy")])
    }

    @Test
    fun `dropping a provisional whole-track result clears its provisional mark`() {
        val modelless = ModellessResults()
        val dsp = analysis("a")
        val results = cacheOf("a" to dsp)
        val provisional = mutableSetOf("a")
        modelless.record("a", dsp, "a#opus")

        modelless.drop(results, mutableSetOf("a#opus"), mutableMapOf("a" to "a#opus"), provisional, mutableMapOf())

        assertTrue(provisional.isEmpty())
    }

    @Test
    fun `dropping a model-less result gives the track back its incomplete-window retries`() {
        val modelless = ModellessResults()
        val dsp = analysis("a")
        val newer = analysis("b")
        val results = cacheOf("a" to dsp, "b" to newer)
        modelless.record("a", dsp, "a#opus")
        // b's DSP-only result was replaced by a newer one before the drop: its count stays.
        modelless.record("b", analysis("b", bpm = 90.0), "b#opus")
        val retries = mutableMapOf("a" to 2, "b" to 1)

        modelless.drop(results, mutableSetOf(), mutableMapOf(), mutableSetOf(), mutableMapOf(), retries)

        assertFalse(retries.containsKey("a"))
        assertEquals(1, retries["b"])
    }

    @Test
    fun `a whole pass never takes its opening grid from a model-less head`() {
        val grid = BeatSide(beats = listOf(0.5, 1.0, 1.5), downbeats = listOf(0.5), bpm = 120.0, confidence = 0.9)
        val whole = analysis("a")
        val head = analysis("a").copy(headBeats = grid)
        assertSame(grid, withCarriedHead(whole, head, provisional = true, sameCopy = true).headBeats)
        assertSame(whole, withCarriedHead(whole, head.copy(modelless = true), provisional = true, sameCopy = true))
        assertSame(whole, withCarriedHead(whole, head, provisional = true, sameCopy = false))
    }

    @Test
    fun `a result a model failed on stays for its generation and is redone in the next`() {
        val modelless = ModellessResults()
        val failed = analysis("a")
        val results = cacheOf("a" to failed)
        val tried = mutableSetOf("a#hifi")
        val measured = mutableMapOf("a" to "a#hifi")
        modelless.record("a", failed, "a#hifi", failedIn = 3)

        // Same generation: would only fail again, so it stays.
        modelless.drop(results, tried, measured, mutableSetOf(), mutableMapOf(), generation = 3)
        assertSame(failed, results["a"])
        assertFalse(modelless.isEmpty())

        // The pair was deleted and downloaded anew: redone.
        modelless.drop(results, tried, measured, mutableSetOf(), mutableMapOf(), generation = 5)
        assertFalse(results.containsKey("a"))
        assertTrue(tried.isEmpty())
        assertTrue(modelless.isEmpty())
    }

    @Test
    fun `a head a model failed on gives its claim back only in the next generation`() {
        val modelless = ModellessResults()
        val head = analysis("a")
        val results = cacheOf("a" to head)
        val headAttempts = mutableMapOf(headAttemptKey("a", "a#analysis") to 400_000L)
        modelless.recordHead("a", head, "a#analysis", 400_000L, failedIn = 2)

        modelless.drop(results, mutableSetOf(), mutableMapOf(), mutableSetOf("a"), headAttempts, generation = 2)
        assertEquals(1, headAttempts.size)

        modelless.drop(results, mutableSetOf(), mutableMapOf(), mutableSetOf("a"), headAttempts, generation = 3)
        assertTrue(headAttempts.isEmpty())
    }

    @Test
    fun `only something drop would take asks for the sweep's lock`() {
        val modelless = ModellessResults()
        assertFalse(modelless.hasDroppable(3))
        modelless.record("a", analysis("a"), "a#hifi", failedIn = 3)
        // A model failed on it in this generation: nothing to sweep.
        assertFalse(modelless.hasDroppable(3))
        // A new pair: it goes.
        assertTrue(modelless.hasDroppable(4))
        // A result measured without the files goes as soon as they are ready.
        modelless.record("b", analysis("b"), "b#hifi")
        assertTrue(modelless.hasDroppable(3))
    }
}
