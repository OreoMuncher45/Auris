package com.music.bitchord.playback.smart

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToInt

/**
 * Analysis results kept on disk, so a track is measured once and stays measured.
 *
 * ## Why this exists
 *
 * Analysis was in memory only, which meant every app start threw away
 * everything and every track had to earn its result again — from audio that may
 * no longer be on disk to earn it from. Two things conspire against re-earning
 * it:
 *
 *  - The analyzer needs a track's opening, contiguously, and the cache evicts
 *    openings first because they are read once and never touched again. See
 *    [com.music.bitchord.playback.DynamicLruCacheEvictor], which now holds them
 *    back — but only within a budget, and only for tracks played recently.
 *  - Even with the bytes present, analysis costs a decode plus two model
 *    inferences, several seconds, and it has to finish *before* the transition
 *    that wants it. Losing that work to a restart means the next few
 *    transitions after every launch are plain crossfades.
 *
 * Neither applies to a result already computed. The audio is a means to the
 * numbers, and the numbers are small.
 *
 * ## Shape
 *
 * One file per track, named by cache key rather than written into a single
 * index, so a write cannot corrupt anything but its own entry and a prune is a
 * file delete. Coordinates are seconds on the track's own timeline, which are
 * identical across renditions of the same recording — the whole reason an
 * analysis is worth keeping in the first place.
 *
 * Only fields the planner reads are stored, and the curves are rounded to
 * milliseconds: they are the bulk of the payload and nothing downstream can
 * tell the difference.
 */
class AnalysisStore(
    /**
     * Where analyses are kept, resolved lazily.
     *
     * A directory rather than a platform handle: on Android this used to be a
     * [android.content.Context], resolved late because the playback service
     * builds its analyzer before it has a base context. The desktop has no such
     * problem and no such type, so both now pass a directory and the laziness
     * stays where it was.
     */
    private val directoryOf: () -> java.io.File,
) {

    /**
     * Resolved on first use, not at construction. [TrackAnalyzer] is a field
     * initializer on the playback service, which runs before the service has a
     * base context attached — asking for [Context.getFilesDir] there returns
     * null and takes the whole process down before it can start.
     */
    private val directory by lazy { File(directoryOf(), DIRECTORY) }

    /**
     * Track ids known to have no file, so a track analysed in neither this
     * session nor a previous one does not hit the filesystem on every tick.
     * Only ever grows within a session, and a write clears the entry.
     */
    private val known = ConcurrentHashMap<String, Boolean>()

    /**
     * Serialises reads that may delete a file with writes of one. The restore
     * lane and the analysis lane both load; one that read an outdated file and
     * then paused could otherwise delete the replacement the other had just
     * saved under the same name.
     */
    private val files = Any()

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    /** Reads [trackId]'s stored analysis, or null when there isn't one. */
    fun load(trackId: String): TrackAnalysis? = loadEntry(trackId)?.analysis

    /**
     * A stored analysis with the copy it was measured on.
     *
     * [measuredOn] is the cache key of the rendition the grid was read off, or
     * null for an entry written before it was recorded. A loop deck is cut
     * from that exact copy and from no other: two renditions of one length can
     * still have their beats in different places.
     */
    class Entry(val analysis: TrackAnalysis, val measuredOn: String?)

    /** [load], with the copy the result was measured on. */
    fun loadEntry(trackId: String): Entry? {
        if (trackId.isBlank()) return null
        if (known[trackId] == false) return null
        val file = File(directory, fileNameFor(trackId))
        return synchronized(files) {
            // An entry under the old hash-based name cannot say whose it is:
            // two ids can share a hash and a length, and the second save then
            // replaced the first. It is dropped unread, and the track measured
            // again once.
            File(directory, legacyFileNameFor(trackId)).takeIf { it.exists() }?.delete()
            loadLocked(trackId, file)
        }
    }

    private fun loadLocked(trackId: String, file: File): Entry? {
        if (!file.exists()) {
            known[trackId] = false
            return null
        }
        return runCatching {
            val stored = json.decodeFromString(Stored.serializer(), file.readText())
            // An entry from an older build may hold numbers computed a different
            // way, and a wrong beat grid is worse than none — so it is dropped
            // and re-earned rather than migrated.
            require(stored.version == SCHEMA_VERSION) { "schema ${stored.version}" }
            // Whose analysis this is, as stored with it: one track never
            // restores another's grid and copy.
            require(stored.trackId == trackId) { "stored for another track" }
            Entry(stored.toAnalysis(trackId).copy(measuredOn = stored.measuredOn), stored.measuredOn)
        }
            .onFailure {
                // A half-written or outdated file is worth exactly nothing and
                // costs a re-analysis to replace, so it goes rather than being
                // returned as a partly-filled result.
                AnalysisLog.warn("Discarding unreadable analysis for $trackId", it)
                file.delete()
                known[trackId] = false
            }
            .getOrNull()
    }

    /**
     * Stores [analysis]. Silently does nothing for a result with no usable
     * tempo: a failure is cheap to rediscover and worth rediscovering, since
     * the reason for it is usually missing bytes rather than the track itself.
     */
    fun save(trackId: String, analysis: TrackAnalysis, measuredOn: String? = null) {
        if (trackId.isBlank() || !analysis.isUsable) return
        val encoded = runCatching {
            json.encodeToString(
                Stored.serializer(),
                Stored.of(analysis).copy(measuredOn = measuredOn ?: analysis.measuredOn, trackId = trackId),
            )
        }
            .onFailure { AnalysisLog.warn("Could not store analysis for $trackId", it) }
            .getOrNull() ?: return
        runCatching {
            directory.mkdirs()
            val file = File(directory, fileNameFor(trackId))
            // Written aside and moved into place, so a kill mid-write leaves the old entry
            // rather than a truncated one.
            val temporary = File(directory, file.name + ".tmp")
            synchronized(files) {
                try {
                    temporary.writeText(encoded)
                    moveInto(temporary, file)
                } finally {
                    // A no-op once the move has taken it.
                    temporary.delete()
                }
                known[trackId] = true
            }
        }.onFailure { AnalysisLog.warn("Could not store analysis for $trackId", it) }
        // Housekeeping, not part of the write: a failure here must not escape save.
        runCatching { prune() }.onFailure { AnalysisLog.warn("Could not prune the analysis store", it) }
    }

    /**
     * Atomic where the filesystem allows it, replacing where it does not.
     *
     * Not `File.renameTo`: on Windows that fails outright when the destination exists, so
     * re-analysing a track would quietly leave the old entry in place.
     */
    private fun moveInto(temporary: File, file: File) {
        try {
            Files.move(
                temporary.toPath(),
                file.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING,
            )
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    /**
     * Keeps the directory under [MAX_ENTRIES], oldest first.
     *
     * Cheap because it only lists when the count is plausibly over — a
     * directory listing per save would otherwise be a filesystem walk on every
     * analysis.
     */
    private fun prune() {
        synchronized(files) { pruneLocked() }
    }

    private fun pruneLocked() {
        // Under the same lock as a save's replacement, listing and age checks
        // included: otherwise a save could refresh the entry chosen as oldest
        // between the choice and the delete, and the fresh result was the one
        // thrown away.
        val entries = directory.listFiles() ?: return
        if (entries.size <= MAX_ENTRIES) return
        entries.sortedBy { it.lastModified() }
            .take(entries.size - MAX_ENTRIES)
            .forEach { it.delete() }
    }

    /** Hashed rather than used raw: a track id is not guaranteed to be a legal filename. */
    /**
     * A collision-resistant name for [trackId]'s entry (a track id is not
     * guaranteed to be a legal filename, so it is hashed). SHA-256, not
     * [String.hashCode]: YouTube ids all share one length, and 32-bit hashes
     * collide across a large library, which let one track's save replace
     * another's. The id itself is stored in the entry and checked on load.
     */
    private fun fileNameFor(trackId: String): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(trackId.toByteArray(Charsets.UTF_8))
        return digest.joinToString("", limit = 16, truncated = "") { "%02x".format(it) } + ".json"
    }

    /** The name entries used before [fileNameFor]: see [loadEntry]. */
    private fun legacyFileNameFor(trackId: String): String = "${trackId.hashCode().toUInt()}_${trackId.length}.json"

    /**
     * The persisted subset, kept separate from [TrackAnalysis] so that adding a
     * field to the in-memory type is not silently a schema change.
     *
     * [version] is checked on read through [ignoreUnknownKeys] plus an explicit
     * comparison: an entry written by an older build may hold numbers computed a
     * different way, and a wrong beat grid is worse than no beat grid.
     */
    @Serializable
    private data class Stored(
        val version: Int = SCHEMA_VERSION,
        /** The id this entry was saved for; see [fileNameFor]. Absent from entries of older builds. */
        val trackId: String? = null,
        val duration: Double = 0.0,
        val bpm: Double = 0.0,
        val beatInterval: Double = 0.0,
        val beatConfidence: Double = 0.0,
        val firstBeat: Double = 0.0,
        val downbeats: List<Double> = emptyList(),
        val phraseBoundaries: List<Double> = emptyList(),
        val key: String = "",
        val keyConfidence: Double = 0.0,
        val audibleStartTime: Double? = null,
        val pickupTime: Double? = null,
        val introEndTime: Double = 0.0,
        val outroStartTime: Double = 0.0,
        val contentEndTime: Double = 0.0,
        val mixInTime: Double = 0.0,
        val mixOutTime: Double = 0.0,
        val mixInCandidates: List<StoredCue> = emptyList(),
        val mixOutCandidates: List<StoredCue> = emptyList(),
        val energyCurve: List<StoredEnergy> = emptyList(),
        val lowEnergyCurve: List<StoredEnergy> = emptyList(),
        val vocalActivityMask: List<Double> = emptyList(),
        val vocalProbability: Double = 0.0,
        val headBeats: StoredBeats? = null,
        val tailBeats: StoredBeats? = null,
        val vocalWindows: List<StoredCurve> = emptyList(),
        val levelWindows: List<StoredCurve> = emptyList(),
        /** See [Entry.measuredOn]. Optional, so entries from before it still read. */
        val measuredOn: String? = null,
    ) {
        fun toAnalysis(trackId: String) = TrackAnalysis(
            status = TrackAnalysis.STATUS_READY,
            trackId = trackId,
            duration = duration,
            bpm = bpm,
            beatInterval = beatInterval,
            beatConfidence = beatConfidence,
            firstBeat = firstBeat,
            downbeats = downbeats,
            phraseBoundaries = phraseBoundaries,
            key = key,
            keyConfidence = keyConfidence,
            audibleStartTime = audibleStartTime,
            pickupTime = pickupTime,
            introEndTime = introEndTime,
            outroStartTime = outroStartTime,
            contentEndTime = contentEndTime,
            mixInTime = mixInTime,
            mixOutTime = mixOutTime,
            mixInCandidates = mixInCandidates.map { it.toCue() },
            mixOutCandidates = mixOutCandidates.map { it.toCue() },
            energyCurve = energyCurve.map { it.toSample() },
            lowEnergyCurve = lowEnergyCurve.map { it.toSample() },
            vocalActivityMask = vocalActivityMask,
            vocalProbability = vocalProbability,
            headBeats = headBeats?.toSide(),
            tailBeats = tailBeats?.toSide(),
            vocalWindows = vocalWindows.map { it.toWindow() },
            levelWindows = levelWindows.map { it.toWindow() },
        )

        companion object {
            fun of(analysis: TrackAnalysis) = Stored(
                duration = analysis.duration,
                bpm = analysis.bpm,
                beatInterval = analysis.beatInterval,
                beatConfidence = analysis.beatConfidence,
                firstBeat = analysis.firstBeat,
                downbeats = analysis.downbeats.map(::round),
                phraseBoundaries = analysis.phraseBoundaries.map(::round),
                key = analysis.key,
                keyConfidence = analysis.keyConfidence,
                audibleStartTime = analysis.audibleStartTime,
                pickupTime = analysis.pickupTime,
                introEndTime = analysis.introEndTime,
                outroStartTime = analysis.outroStartTime,
                contentEndTime = analysis.contentEndTime,
                mixInTime = analysis.mixInTime,
                mixOutTime = analysis.mixOutTime,
                mixInCandidates = analysis.mixInCandidates.map(StoredCue::of),
                mixOutCandidates = analysis.mixOutCandidates.map(StoredCue::of),
                energyCurve = analysis.energyCurve.map(StoredEnergy::of),
                lowEnergyCurve = analysis.lowEnergyCurve.map(StoredEnergy::of),
                vocalActivityMask = analysis.vocalActivityMask.map { roundKeepingSide(it, VOCAL_ACTIVE_THRESHOLD) },
                vocalProbability = analysis.vocalProbability,
                headBeats = analysis.headBeats?.let(StoredBeats::of),
                tailBeats = analysis.tailBeats?.let(StoredBeats::of),
                vocalWindows = analysis.vocalWindows.map { StoredCurve.of(it, keepingSidesOf = VOCAL_ACTIVE_THRESHOLD) },
                levelWindows = analysis.levelWindows.map { StoredCurve.of(it, scale = LEVEL_SCALE) },
            )
        }
    }

    @Serializable
    private data class StoredCue(val time: Double, val score: Double, val type: String) {
        fun toCue() = MixCandidate(time = time, score = score, type = type)

        companion object {
            fun of(cue: MixCandidate) = StoredCue(round(cue.time), round(cue.score), cue.type)
        }
    }

    @Serializable
    private data class StoredBeats(
        val beats: List<Double>,
        val downbeats: List<Double>,
        val bpm: Double,
        val confidence: Double,
    ) {
        fun toSide() = BeatSide(beats, downbeats, bpm, confidence)

        companion object {
            fun of(side: BeatSide) = StoredBeats(
                side.beats.map(::round),
                side.downbeats.map(::round),
                side.bpm,
                // Not rounded: it is compared against eligibility thresholds,
                // and 0.5496 stored as 0.55 passed one it failed in memory.
                side.confidence,
            )
        }
    }

    /**
     * Values in hundredths, clamped to 0..1: the mask is a soft estimate and the
     * level is only ever compared with itself, and this keeps a window to a few
     * kilobytes. A vocal window keeps each value on its own side of the active
     * threshold: 0.254 stays sung (0.26) and 0.246 stays clear (0.24), where
     * plain rounding made both 0.25.
     */
    @Serializable
    private data class StoredCurve(
        val startTime: Double,
        val frameRate: Double,
        val values: List<Int>,
        /**
         * Steps per unit each value is stored in. Hundredths for the vocal
         * curve, whose threshold side is kept anyway; finer for the level curve,
         * whose loop screening compares bars against each other, and hundredths
         * (about ±0.3 dB a bar) let a borderline loop pass before a reload and
         * fail after it. Absent from older entries, which were hundredths.
         */
        val scale: Int = 100,
    ) {
        fun toWindow() = CurveWindow(startTime, frameRate, FloatArray(values.size) { values[it] / scale.toFloat() })

        companion object {
            fun of(window: CurveWindow, keepingSidesOf: Double? = null, scale: Int = 100): StoredCurve {
                val threshold = keepingSidesOf?.let { (it * scale).roundToInt() }
                return StoredCurve(
                    // Unrounded: a millisecond off the start moves the restored
                    // window's end, and a loop whose coverage sits at the bar
                    // could pass before a reload and fail after it.
                    window.startTime,
                    window.frameRate,
                    window.values.map { value ->
                        // A NaN from the model would throw in roundToInt and lose the
                        // whole entry; stored as clear, which is what an unmeasured
                        // point means to the mask.
                        if (value.isNaN()) return@map 0
                        val stored = (value.coerceIn(0f, 1f) * scale).roundToInt()
                        when {
                            keepingSidesOf == null || threshold == null -> stored
                            value >= keepingSidesOf && stored < threshold -> threshold
                            value < keepingSidesOf && stored >= threshold -> threshold - 1
                            else -> stored
                        }
                    },
                    scale,
                )
            }
        }
    }

    @Serializable
    private data class StoredEnergy(val time: Double, val energy: Double) {
        fun toSample() = EnergySample(time = time, energy = energy)

        companion object {
            fun of(sample: EnergySample) = StoredEnergy(round(sample.time), round(sample.energy))
        }
    }

    private companion object {
        const val DIRECTORY = "smart_analysis"

        /** Ten-thousandths: see [StoredCurve.scale]. */
        const val LEVEL_SCALE = 10_000

        /**
         * Bump whenever a stored number starts being computed differently.
         * Entries from an older schema are ignored rather than migrated: a
         * re-analysis costs seconds, and a beat grid interpreted under the wrong
         * assumptions is silently wrong for the life of the file.
         *
         * 4: the vocal mask keeps each sample on its side of the active
         * threshold ([roundKeepingSide]); a schema-3 entry may hold 0.25 for a
         * clear 0.2496, which would read as sung.
         * 5: earlier builds with the models downloaded on first use saved
         * results measured before the models arrived (a DSP-only grid and
         * vocal mask) as if they were final. Nothing marks those entries — a
         * schema-4 one may be such a result — so every older entry is
         * measured again on its next request.
         */
        const val SCHEMA_VERSION = 5

        /** A few thousand tracks' worth, at tens of kilobytes each. */
        const val MAX_ENTRIES = 2_000

        /** Milliseconds is finer than anything downstream distinguishes. */
        fun round(value: Double): Double =
            if (value.isFinite()) Math.round(value * 1000.0) / 1000.0 else 0.0

        /**
         * [round], but never across [threshold]: the planner compares the vocal
         * mask against it, and 0.2496 rounding to 0.25 would turn a clear sample
         * sung. A value below it stays a step below.
         */
        fun roundKeepingSide(value: Double, threshold: Double): Double {
            val rounded = round(value)
            return if (value.isFinite() && value < threshold && rounded >= threshold) threshold - 0.001 else rounded
        }
    }
}
