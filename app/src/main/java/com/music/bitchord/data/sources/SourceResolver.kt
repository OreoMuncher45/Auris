package com.music.bitchord.data.sources

import android.net.Uri
import android.util.Log
import com.music.bitchord.data.MonotonicClock
import com.music.bitchord.data.PerfCounters
import com.music.bitchord.data.TrackLog
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.data.settings.AudioQuality
import com.music.bitchord.data.settings.DownloadQuality
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Turns a queued track into an openable stream, using whichever source can
 * best serve it.
 *
 * Two things happen here that don't happen in any single [MusicSource]:
 *
 *  1. **The quality question is answered once**, from the connection in hand
 *     and the user's ceiling for it — see [requestForNow], or
 *     [requestForDownload] for the one caller whose answer becomes a file
 *     rather than a stream. Sources are told what to serve; they don't each
 *     re-derive it.
 *
 *  2. **The order is applied.** A track is pinned to the source that produced
 *     it, but a pin is a starting point, not a cage: with lossless on, a
 *     higher-priority source that can serve the same recording bit-exact gets
 *     asked first, and a source that fails gets stepped over rather than
 *     failing the track.
 *
 * Whether another source *has* the same recording is [TrackMatcher]'s question,
 * not this one's. Everything here does with a candidate list is ask that, and
 * everything a source is asked for comes from the same place — so the library,
 * a playlist, radio, search and the home feed all substitute on identical
 * terms, whichever of them a track was queued from.
 */
object SourceResolver {

    private const val TAG = "BitChord"

    /**
     * What to ask a source for, right now.
     *
     * The lossless switch is a preference, not an override — it loses to the
     * connection's own ceiling, which is the setting someone reached for
     * specifically to protect a data plan. A capped connection gets a capped
     * transcode whether or not lossless is on, because the alternative is a
     * switch in one part of Settings quietly undoing a switch in another, and
     * the one being undone is the one attached to a bill.
     */
    fun requestForNow(): StreamRequest {
        val ceiling = AppSettings.effectiveAudioQuality
        // Always the best the sources can do, bounded only by the connection's
        // own ceiling. There used to be a "Prefer lossless" switch in front of
        // this and it earned its removal: every source already degrades on its
        // own terms — a module hands back its best rendition, JioSaavn its
        // 320kbps AAC, YouTube its Opus — so switching it off asked the module
        // for a *worse* file than it was holding (`StreamRequest.Best` maps to
        // the module's `HIGH` tier) while changing nothing about the two lossy
        // sources. It was a switch whose only real effect was to downgrade the
        // one source that could do better.
        return when {
            // The immersive rung is its own request rather than the lossless
            // one with a flag on it: the two answers are different files, and a
            // request that could not say which it wanted would be answered
            // with the spatial mix by every source that holds one. The
            // fallback is the lossless walk — a track with no Atmos master must
            // still play its FLAC.
            //
            // A phone with no hardware Dolby decoder gets the spatial mix only
            // after the listener enables the separately warned software-Atmos
            // setting. Otherwise the rung falls back to lossless rather than
            // burning whole cores on six-channel software decoding.
            ceiling == AudioQuality.DOLBY -> {
                if (atmosDecodingAllowed()) {
                    StreamRequest.Atmos
                } else {
                    warnAtmosIsSoftwareOnly()
                    StreamRequest.Lossless
                }
            }
            ceiling == AudioQuality.LOSSLESS -> StreamRequest.Lossless
            ceiling.maxKbps == Int.MAX_VALUE -> StreamRequest.Best
            else -> StreamRequest.Capped(ceiling.maxKbps)
        }
    }

    /**
     * Says once that the immersive mix was passed over, and why.
     *
     * Asked every time a stream is resolved, which is often enough to be
     * noise, and important enough not to be silent: the listener picked the
     * Dolby rung and is getting the lossless file instead, and the reason is
     * the phone rather than the app.
     */
    @Volatile
    private var warnedAtmosSoftwareOnly = false

    private fun warnAtmosIsSoftwareOnly() {
        if (warnedAtmosSoftwareOnly) return
        warnedAtmosSoftwareOnly = true
        TrackLog.w(
            TAG,
            "Dolby Atmos has no hardware decoder on this device; playing the lossless copy. " +
                "Enable 'Dolby Atmos for unsupported devices' in Playback settings to allow " +
                "software decoding (this will drain battery)",
        )
    }

    /**
     * What to ask a source for on behalf of a file being kept.
     *
     * Reads [AppSettings.downloadQuality] and nothing else — not the ceilings,
     * not the lossless switch. Both of those are about what a *stream* costs on
     * the connection in hand, and this is the one request whose answer outlives
     * the connection: it becomes a file.
     *
     * That independence is the point. The ceilings used to decide this by
     * proxy, so downloading on capped mobile data returned a transcode from
     * YouTube even for someone whose own FLAC server was ranked above it — a
     * setting about data spend silently deciding what a permanent file was made
     * of. Data spend on a download is now [AppSettings.wifiOnlyDownloads]'
     * question, asked once at the point of queueing rather than mixed into
     * this one.
     *
     * @param quality defaults to the setting as it stands, which is what a
     *   caller with no download in flight wants. A caller that is already
     *   fetching one passes the value it started with — a lossless search can
     *   run for twenty seconds (`Downloads.SOURCE_LOOKUP_MS`), which is long
     *   enough for someone to open Settings and change the answer underneath a
     *   file that is half written.
     */
    fun requestForDownload(
        quality: DownloadQuality = AppSettings.downloadQuality.value,
    ): StreamRequest = when {
        // The immersive rung first, because it is the one that also wants a
        // bit-exact answer: the walk it asks for is the spatial mix where the
        // catalogue holds one and the lossless ladder below it where it does
        // not.
        quality.wantsAtmos -> if (atmosDecodingAllowed()) StreamRequest.Atmos else StreamRequest.Lossless
        quality.keepsLossless -> StreamRequest.Lossless
        quality.maxKbps == Int.MAX_VALUE -> StreamRequest.Best
        else -> StreamRequest.Capped(quality.maxKbps)
    }

    /**
     * @param uri a `bitchord://source?...` URI as built by [SourceRegistry.trackUri].
     * @param deadlineMs when the caller gives up, on [MonotonicClock]; see the other [resolve].
     * @return the stream, or null when nothing enabled could serve the track.
     */
    suspend fun resolve(uri: Uri, deadlineMs: Long = Long.MAX_VALUE): SourceStream? {
        val configId = uri.getQueryParameter("s") ?: return null
        val trackId = uri.getQueryParameter("t") ?: return null
        return resolve(
            configId = configId,
            trackId = trackId,
            target = targetIn(uri),
            deadlineMs = deadlineMs,
        )
    }

    /**
     * The recording a playback URI describes, for matching it elsewhere.
     *
     * Title, artist and runtime ride in the URI because they are what a
     * cross-source match is made on, and the resolver runs on ExoPlayer's
     * loader thread with nothing but a DataSpec in hand — see
     * [toMediaItem][com.music.bitchord.playback.toMediaItem].
     */
    fun targetIn(uri: Uri) = TrackMatcher.Target(
        title = uri.getQueryParameter("n").orEmpty(),
        artist = uri.getQueryParameter("a").orEmpty(),
        durationSec = uri.getQueryParameter("d")?.toIntOrNull(),
        album = uri.getQueryParameter("l"),
        isExplicit = uri.getQueryParameter("e")?.let { it == "1" },
        isVideo = uri.getQueryParameter("m") == "1",
    )

    /**
     * @param target is what a cross-source match is made on. Without it the
     *   only possible behaviour is "the pinned source or nothing", which is
     *   still a correct outcome — just a worse one.
     * @param deadlineMs when the caller gives up on this resolve, on
     *   [MonotonicClock]. A fallback search holding a playable answer ends in
     *   time to return it rather than being cancelled with it.
     */
    suspend fun resolve(
        configId: String,
        trackId: String,
        target: TrackMatcher.Target,
        deadlineMs: Long = Long.MAX_VALUE,
    ): SourceStream? {
        val request = requestForNow()
        val active = SourceRegistry.activeForPlayback()
        // A pin identifies where the row originally came from; it does not
        // override the source switch. Looking the instance up directly used to
        // reopen disabled JioSaavn/addon tracks already sitting in the queue.
        // Resolve the pin only from the enabled list so Off means off for both
        // newly matched tracks and source-backed rows queued earlier.
        val pinned = active.firstOrNull { it.configId == configId }

        // The upgrade path: with lossless asked for and the pinned source
        // unable to serve it, anything ranked above it that can is worth
        // asking first. This is the whole reason the list is ordered — it is
        // what makes "my own FLAC of this, if I have one, else stream it"
        // expressible.
        if (request.wantsLossless && pinned?.kind?.canServeLossless != true) {
            for (source in rankedAbove(configId, active)) {
                if (!source.kind.canServeLossless) continue
                // The length bar, as everywhere a recording is swapped for
                // another one: a replacement has to be the same recording, and
                // a runtime is the one statement about a recording that cannot
                // be argued with. A row that states no runtime cannot be
                // checked, and is not a replacement.
                val upgraded = matchAndStream(
                    source = source,
                    target = target,
                    request = request,
                    strictLength = target.durationSec != null,
                ) ?: continue
                // Only a genuinely lossless answer is an upgrade — and the
                // immersive mix counts, because the Dolby rung asks for the
                // lossless walk with an Atmos answer preferred ahead of it.
                // An Atmos rendition is E-AC-3 and so answers
                // `isLossless == false`; refusing it here threw away the one
                // answer that satisfied the rung. A source that *can* serve
                // lossless but settled for a plain transcode of this particular
                // track has not beaten the pinned source at anything — and
                // returning its settle-for here jumped ahead of the track's own
                // source, which is the one the user picked and may well hold
                // something better. It falls through to the pinned source
                // instead, and to [bestAcross] below if that fails.
                if (upgraded.format.isLossless != true && !upgraded.format.isDolbyAtmos) continue
                TrackLog.d(TAG, "lossless upgrade: '${target.title}' served by ${source.displayName}")
                return upgraded
            }
        }

        // A capped request (the analyser's light read) allows only an answer at
        // or under its ceiling, and some sources answer above it regardless
        // (JioSaavn's 320 kbps AAC). Such an answer is held back while the
        // others are asked, and served only if none of them does better: a
        // recording is still measured, at worst at the cost the cap meant to
        // avoid.
        var overCeiling: SourceStream? = null
        if (pinned != null) {
            attempt(pinned) { pinned.stream(trackId, request) }
                ?.copy(sourceConfigId = pinned.configId)
                ?.let { answer -> if (withinCeiling(answer, request)) return answer else overCeiling = answer }
        }

        // Last resort. A track whose own source is down is still a track the
        // user asked for, and another source having it is not unlikely — this
        // is the difference between a dead server skipping the queue forward
        // and a dead server being invisible.
        //
        // Sources that serve no audio are left out of the walk: a metadata
        // catalogue cannot answer a stream, and asking one spends a search
        // and a call to be told what was already known — that it cannot.
        // The ceiling is applied while the race picks its winner, not after:
        // an over-cap answer that happened to finish first would otherwise beat
        // an in-cap one still on its way. For any request without a ceiling
        // every answer is accepted, as before. With an over-cap pinned answer
        // held back, the search is bounded so the held answer is returned well
        // inside the caller's own resolve timeout instead of being lost to it.
        suspend fun search() = bestAcross(
                active.filterNot { it.configId == configId }.filter { it.servesAudio },
                target,
                request,
                // A fallback is a substitution: this track's own source failed,
                // and what plays instead has to be the same recording. The
                // runtime is what says so, and a row that states none cannot
                // be checked.
                strictLength = target.durationSec != null,
                accept = { _, answer -> withinCeiling(answer, request) },
                settleForRefused = true,
                settleWithinMs = timeLeft(deadlineMs),
            )
        // The track's own source's over-cap answer beats another source's:
        // [bestAcross] settles for an over-cap answer only when nothing fits.
        // Held, it is returned when the search's own bound or the caller's
        // deadline (less a margin) comes first; with no time left it is
        // returned at once.
        val (fallbackSource, stream) = if (overCeiling != null) {
            val wait = fallbackWaitMs(deadlineMs)
            if (wait <= 0L) return overCeiling
            withTimeoutOrNull(wait) { search() }
        } else {
            search()
        }
            ?.takeIf { (_, answer) -> overCeiling == null || withinCeiling(answer, request) }
            ?: return overCeiling
        TrackLog.d(TAG, "fallback: '${target.title}' served by ${fallbackSource.displayName}")
        return stream
    }

    /**
     * Whether [stream] honours [request]'s ceiling: a [StreamRequest.Capped]
     * answer is lossy and, where its rate is known, at or under `maxKbps`.
     * Every other request has no ceiling to break.
     */
    /**
     * How long a capped resolve holding an over-ceiling answer searches the
     * other sources before returning that answer: well inside the caller's
     * resolve timeout, so the held answer is never lost to it.
     */
    private const val CAPPED_FALLBACK_WAIT_MS = 20_000L

    /** How long before a caller's deadline a held answer is handed back: room for the return to land. */
    private const val DEADLINE_MARGIN_MS = 2_000L

    /**
     * How long resolve's fallback search may run while the pinned source's
     * over-cap answer is held: [CAPPED_FALLBACK_WAIT_MS], or what is left of
     * the caller's [deadlineMs] if less. Zero or below: return the held answer now.
     */
    internal fun fallbackWaitMs(deadlineMs: Long): Long = minOf(CAPPED_FALLBACK_WAIT_MS, timeLeft(deadlineMs))

    /** What is left of [deadlineMs] less [DEADLINE_MARGIN_MS]; no deadline is no limit. */
    internal fun timeLeft(deadlineMs: Long): Long =
        if (deadlineMs == Long.MAX_VALUE) Long.MAX_VALUE else deadlineMs - DEADLINE_MARGIN_MS - MonotonicClock.nowMs()

    /**
     * How long a walk holding an over-cap answer goes on looking for one under
     * the ceiling: across sources in [bestAcross], and across a source's own
     * queries in [matchAndStream]. Short beside every caller's own deadline
     * (the substitution's 20 s, playback's resolve timeout), so the held
     * answer is returned rather than lost to it.
     */
    private const val REFUSED_WAIT_MS = 5_000L

    /**
     * The latest a capped substitution holding an over-cap answer returns it,
     * from its start: well inside the 20 s its callers give it.
     */
    private const val SUBSTITUTE_SETTLE_MS = 15_000L

    internal fun withinCeiling(stream: SourceStream, request: StreamRequest): Boolean {
        if (request !is StreamRequest.Capped) return true
        if (stream.format.isLossless == true || stream.format.isDolbyAtmos) return false
        val kbps = stream.format.kbps ?: return true
        return kbps <= request.maxKbps
    }

    /**
     * The stream for a YouTube track from a source ranked above YouTube, or
     * null when none of them has the recording.
     *
     * A YouTube track keeps its bare video id rather than a
     * [SourceRegistry.trackKey] — see [YouTubeSource] for why — so it reaches
     * playback as `bitchord://watch?v=…` and never passes through [resolve].
     * Without this, ordering a source above YouTube did nothing for anything
     * *queued* from YouTube: the library, a playlist, radio, the home feed —
     * which is very nearly everything. The list said "prefer my server" and
     * only search results honoured it.
     *
     * "Ranked above YouTube" is [candidatesForYouTube], which also answers for
     * the case where YouTube is switched off: everything enabled is then the
     * candidate set, and nothing plays from YouTube.
     *
     * The match is the same strict one [resolve] uses, for the same reason:
     * this substitutes something else for the track the user picked, and a
     * loose match plays the wrong song under the right title.
     *
     * Every ranked source is asked at once and the first playable answer is
     * taken — see [bestAcross]. This is the latency-critical half of the pair:
     * it is racing YouTube's own walk, and a stream that arrives after that race
     * is lost cannot start a track. The unhurried half is [upgradeFor], which
     * runs with sound already playing and is where a slow source's better answer
     * gets its hearing.
     */
    suspend fun substituteForYouTube(target: TrackMatcher.Target): SourceStream? {
        // Video rows always use YouTube's own stream unless the listener
        // explicitly converts the current item in the player. A module match
        // is another recording and can be a wrong song altogether.
        if (target.title.isBlank() || target.isVideo) return null
        val candidates = candidatesForYouTube(SourceRegistry.activeForPlayback())
        if (candidates.isEmpty()) return null
        val request = requestForNow()
        // A substitution, and so held to the length: what plays in place of
        // the requested track has to be the same recording, and the runtime is
        // the one statement about a recording that cannot be argued with.
        val (source, stream) = bestAcross(
            candidates,
            target,
            request,
            strictLength = target.durationSec != null,
            // A capped request (a metered connection's ceiling) prefers an
            // answer under its ceiling, and settles for an over-cap one only
            // when no source has one that fits: see [withinCeiling].
            accept = { _, answer -> withinCeiling(answer, request) },
            // An over-cap substitute is only a fallback for when YouTube can't
            // serve the track: with YouTube on, the race would commit it ahead
            // of a YouTube stream that fits the cap.
            settleForRefused = !SourceRegistry.youtubeEnabled(),
            // Inside the callers' 20 s substitution timeout, with room to spare.
            settleWithinMs = SUBSTITUTE_SETTLE_MS,
        ) ?: return null
        // Says what was found, not what the caller will do with it. This
        // line used to read "substituted" unconditionally, including for
        // streams the caller went on to refuse — which made a log of a
        // track that played on YouTube look like a track that hadn't.
        TrackLog.d(
            TAG,
            "substituted: '${target.title}' served by ${source.displayName} over YouTube" +
                " at ${stream.format.summary}" + if (stream.belowRequest) " (below request)" else "",
        )
        return stream
    }

    /**
     * The reliable last rung for a source-backed queue item whose chosen stream
     * failed in the player.
     *
     * Unlike [resolve], this asks only YouTube. The failed addon/JioSaavn source
     * must not get another chance to return the identical URL, and unlike
     * [substituteForYouTube] this starts with metadata rather than an existing
     * YouTube video id, so it first finds the matching YouTube Music row.
     */
    suspend fun youtubeFallback(target: TrackMatcher.Target): SourceStream? {
        if (target.title.isBlank() || target.isVideo) return null
        val youtube = SourceRegistry.activeForPlayback()
            .firstOrNull { it.kind == SourceKind.YOUTUBE }
            ?: return null
        return matchAndStream(
            source = youtube,
            target = target,
            request = StreamRequest.Best,
            strictLength = target.durationSec != null,
            requireSharedArtist = true,
        )?.also {
            TrackLog.d(TAG, "YouTube fallback matched '${target.title}' after its higher-quality source failed")
        }
    }

    /**
     * The copy of [target] held by a source quick enough to ask about *before*
     * the track is played — or null when no such source is enabled, or none of
     * them has it.
     *
     * This is the same substitution [substituteForYouTube] makes, moved earlier.
     * The difference is only which sources are asked: [SourceKind.worthPrefetching]
     * narrows it to the ones that answer in a round trip rather than in ten
     * seconds, because this runs speculatively for a track nobody has reached
     * yet and a slow lookup would still be going when they did.
     *
     * ### What the caller must do with the answer
     *
     * Pin it. A returned stream is only useful if the *same* stream is what
     * playback goes on to open, and the caller is expected to record it with
     * [StreamChoice][com.music.bitchord.playback.StreamChoice] before caching a
     * byte of it. Without that, playback re-runs the race, may land on a
     * different source, and writes a second file into the cache entry the warm
     * one already half-filled — which is the exact corruption
     * [StreamChoice] exists to prevent, arrived at from a new direction.
     *
     * Returning null is not a failure and needs no handling beyond falling back
     * to YouTube, which is what the caller would have done anyway: nothing has
     * been pinned, so the ordinary resolve at playback time is untouched.
     */
    suspend fun prefetchSubstitute(target: TrackMatcher.Target): SourceStream? {
        if (target.title.isBlank() || target.isVideo) return null
        val quick = candidatesForYouTube(SourceRegistry.activeForPlayback())
            .filter { it.kind.worthPrefetching }
        if (quick.isEmpty()) return null
        // A substitution, and so held to the length: see [substituteForYouTube].
        val (source, stream) = bestAcross(
            quick,
            target,
            requestForNow(),
            strictLength = target.durationSec != null,
            // As at playback (see prepareForPlayback): a warm copy by another
            // artist would be the one the queued track then opens on.
            requireSharedArtist = true,
        ) ?: return null
        TrackLog.d(
            TAG,
            "warmed: '${target.title}' from ${source.displayName} at ${stream.format.summary}",
        )
        return stream
    }

    /**
     * Chooses the copy a queued track should open on, with the length of the
     * track in front of it to do the choosing.
     *
     * [substituteForYouTube] takes the first usable answer because a listener
     * is waiting for the next note. This runs while the *previous* track is
     * still playing, so it can afford the patient version of the same search:
     * every candidate is asked, and the best rendition among the answers wins
     * ([bestAcross] with [waitForAll]) instead of whichever source happened to
     * be quickest. Two things follow, and they are the point of it:
     *
     *  - the next track starts on the best copy the enabled sources hold rather
     *    than on JioSaavn's 320 and then being cut mid-song for a module's
     *    FLAC — the "highest quality available, per the settings" case; and
     *  - playback has a pinned stream before it needs one, so the resolve race
     *    that used to run between two tracks (and was measured at 0.4s to
     *    13.5s) simply does not happen at the hand-over.
     *
     * Bounded by [PREPARE_BUDGET_MS]. A module search is measured at 7-13s; a
     * conversion-based source can take minutes, which is longer than the next
     * track can be held for. Answers inside the budget are kept and the rest
     * are dropped — the live path still asks the same sources if it needs to.
     *
     * The caller must pin the result with [StreamChoice] before caching a byte
     * of it: see [prefetchSubstitute], which has the same requirement and the
     * corruption that follows from skipping it.
     *
     * @param servedBy the source the track came from, when it came from one.
     *   It is asked even when the listener ranked it below YouTube, because it
     *   is the source that holds this recording and the only one that can hold
     *   a better tier of it — and for a file on the device it is the source
     *   that made the file, which is the one place a better copy can come
     *   from at all.
     */
    suspend fun prepareForPlayback(
        target: TrackMatcher.Target,
        servedBy: String? = null,
    ): SourceStream? {
        if (target.title.isBlank() || target.isVideo) return null
        // A track prepared for the Automix to play next. Counted, because each
        // one is a resolution of its own and can hold a player, a decoder and
        // an artwork bitmap.
        PerfCounters.bump(PerfCounters.Counter.PREPARE)
        val active = SourceRegistry.activeForPlayback()
        val pool = upgradeCandidates(
            candidates = candidatesForYouTube(active),
            active = active,
            servedBy = servedBy,
            reaskServedBy = servedBy != null,
        )
        if (pool.isEmpty()) return null
        val (source, stream) = bestAcross(
            pool,
            target,
            requestForNow(),
            waitForAll = true,
            waitMs = PREPARE_BUDGET_MS,
            // Only when the queue row carried a runtime. A strict search against
            // a null one matches nothing rather than matching loosely — see
            // matchAndStream — so it is opted into, not defaulted on.
            strictLength = target.durationSec != null,
            requireSharedArtist = true,
        ) ?: return null
        TrackLog.d(
            TAG,
            "prepared next: '${target.title}' from ${source.displayName} at ${stream.format.summary}" +
                if (stream.belowRequest) " (below request)" else "",
        )
        return stream
    }

    /**
     * A cheap copy of [target] for the analyser to measure, or null when no
     * enabled source has one.
     *
     * The analyser needs the *recording*, not the quality: a tempo, a key and a
     * beat grid are the same numbers whether they were read off a 24-bit/96kHz
     * master or off a 320kbps transcode of it. So the copy asked for here is
     * deliberately the cheap one — [StreamRequest.Best] — and the point of
     * asking for it separately is the size:
     *
     *  - twelve seconds of a 96kHz ALAC master is 6.7MB, and the analyser
     *    wants twelve seconds of *something*;
     *  - twelve seconds of a 320kbps AAC is 480kB, a fifteenth of the traffic,
     *    and it arrives before the listener has finished waiting for the first
     *    note of the next track.
     *
     * That difference is the whole of the "Automix analysis fails nine times
     * in ten on a Spotify catalogue" report. A catalogue row is matched to
     * whichever source holds it, and that source is then asked for the quality
     * the listener chose — a lossless master — so the bytes the analyser
     * waited for were the master's. On a connection that serves them at a few
     * hundred kilobytes a second they take half a minute to arrive, and they
     * arrive *competing with the track actually playing* for the same link,
     * which is where the stutter came from too.
     *
     * The copy is the same recording, matched the same way — on title, artist
     * and runtime — so the evidence it produces describes the track being
     * played. A copy whose runtime disagrees is refused by the analyser
     * itself; see [com.music.bitchord.playback.smart.TrackAnalyzer].
     *
     * When the track's own source and track id are known, that source is asked
     * first, for the cheap tier of the very track already in hand: one
     * `/stream` call, no search, and no question of whether the answer is the
     * same recording. Only when it cannot answer is the name-matched walk
     * above used.
     */
    suspend fun analysisCopy(
        target: TrackMatcher.Target,
        configId: String? = null,
        trackId: String? = null,
    ): SourceStream? {
        if (target.title.isBlank() || target.isVideo) return null
        val active = SourceRegistry.activeForPlayback()
        if (active.isEmpty()) return null

        // The track's own source, at the cheap tier. No search: the track id is
        // already in hand, and the tier is the only thing that changes.
        if (configId != null && trackId != null) {
            val own = active.firstOrNull { it.configId == configId }
            if (own != null) {
                val stream = attempt(own) { own.stream(trackId, StreamRequest.Best) }
                    ?.copy(sourceConfigId = own.configId)
                if (stream != null) {
                    TrackLog.d(
                        TAG,
                        "analysis copy: '${target.title}' from ${own.displayName} at ${stream.format.summary}",
                    )
                    return stream
                }
            }
        }

        // Otherwise the same question every other cross-source path asks, at
        // the cheap tier rather than the requested one.
        val candidates = candidatesForYouTube(active)
        if (candidates.isEmpty()) return null
        val (source, stream) = bestAcross(
            candidates,
            target,
            StreamRequest.Best,
            strictLength = target.durationSec != null,
            requireSharedArtist = true,
        ) ?: return null
        TrackLog.d(
            TAG,
            "analysis copy: '${target.title}' from ${source.displayName} at ${stream.format.summary}",
        )
        return stream
    }

    /**
     * A stream that genuinely satisfies the current request, for a track that
     * is already playing on one that doesn't — or null if there isn't one.
     *
     * The same search as [substituteForYouTube] with two differences, both of
     * which are only affordable because sound is already coming out:
     *
     *  - Every module *within* a source is waited for, including the one the
     *    live path gave up on to get playback started (`waitForAll`). That
     *    module is frequently the point: dropping it is what left the listener
     *    on a stream from whoever happened to be quick.
     *  - A result that isn't lossless is still worth having when it is
     *    audibly better than what is playing — see [worthSwapping]. Refusing
     *    those outright is what left a track on YouTube's 160kbps Opus while
     *    a 320kbps AAC from a module sat in hand, unused, because it wasn't
     *    the FLAC that had been asked for.
     *  - Every source is asked, not only the ones that can serve lossless. That
     *    follows from the bullet above: once a lossy stream can win, a lossy
     *    *source* has to be allowed to offer one.
     *
     * Where it matches [substituteForYouTube] exactly is in taking the first
     * answer that clears the bar rather than the best of all of them — see
     * [bestAcross]. The bar here is [worthSwapping] rather than "satisfies the
     * request", and it is a high one: anything clearing it is lossless, or a
     * gain of [UPGRADE_MIN_GAIN_KBPS] over what the listener is hearing. Holding
     * such a stream back to see whether a slower source can do better trades a
     * certain improvement now for a possible improvement later, and "later" here
     * was measured at thirteen seconds.
     *
     * The cost of that choice is real and worth naming: a slow source holding a
     * FLAC can lose to a fast one holding a 320kbps AAC, and the track then
     * plays lossy for the rest of its length, because [QualityUpgrade][com.music.bitchord.playback.QualityUpgrade]
     * marks a track asked once the answer is yes. It is the same trade the live
     * path makes, made for the same reason.
     *
     * [target] must carry the runtime of the track *actually playing* — see
     * [matchAndStream]'s use of it. Swapping the audio under a listener is
     * only defensible when the replacement is the same recording, and length
     * is the check that a title cannot fake.
     *
     * @param playing what the listener is hearing now, so a lossy candidate
     *   can be judged against it rather than against the request. Null means
     *   unknown, and an unknown floor is treated as one nothing lossy clears:
     *   a swap that might be a downgrade is worse than no swap at all.
     * @param servedBy the [MusicSource.configId] already serving the track, if
     *   known. Asking it again is wasted: the same source, asked the same
     *   query at the same tier, is deterministic and can only reproduce the
     *   stream already playing — which [worthSwapping] would reject anyway,
     *   but not before spending a search and a stream call on it. See the
     *   'isn't worth swapping ... off' log line this was written to stop.
     * @param reaskServedBy whether that source is asked anyway. True when
     *   what is playing is known to be lossy and a bit-exact copy was asked
     *   for: a source that holds several tiers is not deterministic across
     *   calls — its first answer can be a tier it has since warmed up, its
     *   own fallback ladder can have been walked further this time than last
     *   — and an extension is the only source that can hold the better tier
     *   at all. Leaving it out is what made "Upgrade quality" do nothing on
     *   every track an extension was serving.
     */
    suspend fun upgradeFor(
        target: TrackMatcher.Target,
        playing: StreamFormat? = null,
        servedBy: String? = null,
        reaskServedBy: Boolean = false,
        /**
         * Whether this swap was asked for — asked per candidate rather than
         * once, so a request that arrives while the search is running is
         * still honoured. See [worthSwapping].
         */
        explicit: () -> Boolean = { false },
    ): SourceStream? {
        if (target.title.isBlank() || target.durationSec == null || target.isVideo) return null
        val request = requestForNow()
        val active = SourceRegistry.activeForPlayback()
        val pool = upgradeCandidates(
            candidates = candidatesForYouTube(active),
            active = active,
            servedBy = servedBy,
            reaskServedBy = reaskServedBy,
        )
        if (pool.isEmpty()) return null
        // Every source gets asked, whether or not it can serve lossless, and
        // they are asked at once.
        //
        // There used to be a `canServeLossless` skip here, applied whenever the
        // request was [StreamRequest.Lossless] — which is what an unmetered
        // connection asks for, i.e. nearly always. Its reasoning was that only a
        // lossless source can satisfy a lossless request, and that is true and
        // beside the point: this function is not serving the request, it is
        // deciding whether anything beats what is *already playing*.
        // [worthSwapping] is the bar for that, and a 320kbps source clears it
        // over YouTube's 160kbps Opus by nearly twice the required margin.
        //
        // Racing them matters as much as asking them. Walked in rank order this
        // took 13.6s on 'Bounce' — a module needed 7.6s to search and another
        // 5.0s to produce a 128kbps MP3 that was then refused, and only after
        // all of that was JioSaavn asked, which answered with 320kbps in 246ms:
        //
        // ```
        //   46:44.823  'Bounce' is playing 141 kbps … looking for a better copy
        //   46:57.477  Ricky's Addon offered MP3 · 128 kbps
        //   46:57.478  … isn't worth swapping 'Bounce' off 141 kbps
        //   46:57.478  ▶ JioSaavn searchSongs()        ← 12.65s in
        //   46:58.608  upgraded to MP4 · 320 kbps at 13569ms
        // ```
        //
        // Thirteen seconds of a 143-second track played at the wrong bitrate,
        // and the seam then landed mid-song rather than near its start. Raced,
        // the same swap happens inside a second.
        val (source, chosen) = bestAcross(
            pool,
            target,
            request,
            waitForAll = true,
            strictLength = true,
            requireSharedArtist = true,
        ) { candidate, stream ->
            worthSwapping(stream.format, playing, explicit()).also { worth ->
                // Named rather than skipped silently. This is the one refusal
                // in the upgrade path that discards a stream already found,
                // matched and length-checked, and a silent skip reads in the log
                // exactly like a source having nothing — which is how a null
                // [playing] came to quietly turn the whole cached-track path
                // lossless-only for a while without leaving a trace.
                if (!worth) {
                    TrackLog.d(
                        TAG,
                        "${candidate.displayName}'s ${stream.format.summary} isn't worth swapping " +
                            "'${target.title}' off ${playing?.summary ?: "an unmeasured stream"}",
                    )
                }
            }
        } ?: return null
        TrackLog.d(TAG, "upgrade found: '${target.title}' at ${chosen.format.summary} from ${source.displayName}")
        return chosen
    }

    /**
     * The copy of a track about to be downloaded that is worth keeping over
     * YouTube's, or null when nothing configured has one.
     *
     * The download path has never come through here. It resolves YouTube
     * directly — see
     * [resolveForDownload][com.music.bitchord.data.innertube.StreamResolver.resolveForDownload]
     * — so someone with a FLAC server ranked above YouTube was *streaming* the
     * FLAC and *downloading* a transcode of the same recording. This closes that
     * gap, and it is the only search in this class whose result becomes a file.
     *
     * ### The order it asks in
     *
     *  1. **Bit-exact, in rank order** — on the Lossless rung only, since that
     *     is the only rung asking for it. The first source that hands back a
     *     genuinely lossless file wins outright and nothing else is asked: it is
     *     the whole point of the setting and no bitrate competes with it.
     *  2. **The best lossy copy otherwise.** A lossless source that settled for
     *     a transcode is not thereby wasted — its offer is kept and weighed
     *     against what the lossy sources hold, and the better rendition wins on
     *     [isBetter]. This is where JioSaavn's 320kbps AAC comes in: it outranks
     *     YouTube for playback and used to be skipped entirely here, so a track
     *     streamed at 320 was filed at whatever YouTube's ladder gave.
     *  3. **YouTube**, by this returning null. Which is not a failure — see the
     *     floor below for when it is deliberately preferred.
     *
     * Steps 1 and 2 are started together rather than in sequence. A module
     * search runs to twenty seconds and JioSaavn answers in about four tenths of
     * one, and the whole lookup is bounded by `Downloads.SOURCE_LOOKUP_MS` —
     * queued behind the modules, the fast source would routinely have the
     * timeout land on it and the download would fall to YouTube holding a 320
     * it never got to hear about. Same reasoning as [bestAcross], for the same
     * measured reason.
     *
     * On the **High** rung step 1 is empty and every ranked source goes into
     * step 2's race, asked for [StreamRequest.Best]. A bit-exact answer to that
     * is refused rather than kept: someone who chose High over Lossless chose
     * the smaller file, and a FLAC filed under this setting would additionally
     * be missed by the already-on-disk check in `Downloads.prepare` — which only
     * looks for lossless extensions when the setting keeps lossless — and so be
     * re-downloaded on every pass through the queue.
     *
     * ### The floor, and why a lossy answer can still lose to YouTube
     *
     * A lossy candidate is only kept if it beats [YOUTUBE_BEST_AAC_KBPS] — the
     * top of YouTube's own AAC ladder. Anything at or under that is trading one
     * lossy copy for another and giving up the more reliable fetch to do it,
     * which is what the old blanket refusal of settle-fors was really protecting
     * against. So a 320 wins and a module's 128kbps MP3 does not, and neither
     * does a format that never stated a bitrate: a download has to *name the
     * file* before the first byte lands, and an unstated rendition is nothing to
     * judge. That last part is stricter than [streamBest]'s
     * [statesNothingLossy] allowance, deliberately — playback can hand an
     * undescribed URL to the decoder and let it work the codec out.
     *
     * ### Which settings get this far
     *
     * [DownloadQuality.LOSSLESS][com.music.bitchord.data.settings.DownloadQuality.LOSSLESS]
     * and [DownloadQuality.HIGH][com.music.bitchord.data.settings.DownloadQuality.HIGH];
     * not [DownloadQuality.STANDARD][com.music.bitchord.data.settings.DownloadQuality.STANDARD].
     * Standard is a 128kbps ceiling chosen to fit more on the device, and a
     * source cannot be asked for *that* rung — only for the best it has, which
     * is a bigger file than the setting exists to avoid. YouTube's ladder is the
     * only one that can be capped, so Standard stays entirely YouTube's.
     *
     * Note which setting decides this, since it used to be the wrong one: the
     * connection's ceiling ended this here instead, which meant a download on
     * mobile data took a transcode of a recording the user owns losslessly. That
     * was a data-plan setting deciding what a permanent file was made of, and
     * [AppSettings.wifiOnlyDownloads] does the data-plan job properly now —
     * before a byte is fetched rather than by quietly downgrading the result.
     *
     * @param target the recording to look for, off the row being downloaded. A
     *   blank title can only produce a wrong match; a null runtime is allowed
     *   and costs the length check rather than the search.
     * @param request what the download is for, pinned by the caller for the
     *   duration of one file — see [requestForDownload].
     * @param verify reads a premium claim against the bytes behind it — see
     *   [walkBitExact]. The default trusts the claim, as everything but a
     *   download can afford to.
     * @param fileable whether the caller can keep a file of this format. A
     *   premium answer it cannot keep does not end the walk — see [walkBitExact].
     */
    suspend fun forDownload(
        target: TrackMatcher.Target,
        request: StreamRequest = requestForDownload(),
        verify: suspend (SourceStream) -> SourceStream = { it },
        fileable: (StreamFormat) -> Boolean = { true },
    ): SourceStream? = coroutineScope {
        if (target.title.isBlank()) return@coroutineScope null
        // Standard, and the one rung the sources are no use for: it is a
        // ceiling of 128kbps chosen to fit more on the device, and a source
        // has no way to be asked for *that* rung rather than for the best it
        // has. JioSaavn's 320 is not a better answer to it, it is the wrong
        // answer to it. YouTube's ladder is the only one that can be capped.
        if (request is StreamRequest.Capped) return@coroutineScope null
        // The immersive rung counts as bit-exact: it falls back down the
        // lossless ladder rather than to a lossy file, so a source that can
        // only offer a FLAC is still the right source to ask.
        val wantsLossless = request.wantsLossless
        // [SourceRegistry.active] rather than the playback list: a download is
        // not budgeted by the connection's streaming ceiling. What it keeps is
        // [DownloadQuality]'s answer and what it may spend is
        // [AppSettings.wifiOnlyDownloads]'s, and a mobile-data rung of Medium
        // has no business deciding that a file saved over Wi-Fi later is a
        // YouTube one. Minus any addon whose manifest says `allowDownloads: 0`:
        // that one plays, but the file comes from whoever is next in line.
        val active = SourceRegistry.activeForDownload()
        // An absent YouTube means every enabled source outranks it, which is
        // already what [rankedAbove] says about a config that isn't in the
        // list. What an absent YouTube changes is the end of the walk: the
        // caller no longer has a YouTube file to fall back to, so a miss here
        // is a failure rather than a quieter ordinary outcome — see the
        // download route in `Downloads`.
        val youtubeId = active.firstOrNull { it.kind == SourceKind.YOUTUBE }?.configId
        val ranked = rankedAbove(youtubeId.orEmpty(), active)
        val strictLength = target.durationSec != null

        // Who is in the bit-exact walk, and who is left to the race below it.
        //
        // On the High rung nobody is: there is no lossless answer to look for,
        // so every ranked source goes into the race and competes on rendition
        // alone. That is what puts JioSaavn's 320 in front of YouTube's AAC for
        // a setting whose own description is "best AAC on offer".
        val bitExact = if (wantsLossless) ranked.filter { it.kind.canServeLossless } else emptyList()
        val elsewhere = ranked - bitExact.toSet()

        // Asked now, read at the end — and raced rather than walked, because
        // these differ in speed by two orders of magnitude and the whole lookup
        // is on a clock. See [bestAcross], which takes the first answer that
        // clears the bar rather than the best of all of them: JioSaavn's four
        // tenths of a second is what that rule is tuned for, and a module that
        // beats it to the line with something thin is a case the floor below
        // catches by sending the download to YouTube.
        val elsewhereBest = async {
            bestAcross(
                elsewhere,
                target,
                // Their best lossy rendition, whichever rung is being served.
                // Putting the lossless request to a source that cannot meet it
                // would only come back marked [SourceStream.belowRequest] to
                // say so.
                StreamRequest.Best,
                waitForAll = true,
                strictLength = strictLength,
            ) { source, stream ->
                // Bit-exact audio is *over* budget on the High rung, not a
                // bonus on it. Someone who picked High over Lossless picked the
                // ~8MB file, and a FLAC filed under this setting would also be
                // missed by the already-on-disk check in `Downloads.prepare`,
                // which only looks for lossless extensions when the setting
                // keeps lossless — so it would be re-downloaded every time.
                val ok = wantsLossless || stream.format.isLossless != true
                if (!ok) {
                    TrackLog.d(
                        TAG,
                        "${source.displayName} offered ${stream.format.summary}; " +
                            "more than this download asked for",
                    )
                }
                ok
            }
        }

        val walk = walkBitExact(bitExact, target, request, strictLength, verify, fileable)
        walk.winner?.let {
            // Nothing is waiting on it any more, and leaving it running
            // would hold this whole call open on a source whose answer has
            // just been beaten by the requested premium rendition.
            elsewhereBest.cancel()
            return@coroutineScope it
        }
        // The best lossy copy seen so far and who offered it — carried together
        // so the log line at the end can say where the file came from, which is
        // the only record of it there will be once it is on disk.
        var best: Pair<MusicSource, SourceStream>? = walk.bestLossy

        // Nothing bit-exact anywhere — or nothing was being looked for.
        // Whatever is left competes on rendition alone, wherever it came from.
        elsewhereBest.await()?.let { (source, stream) ->
            if (isBetter(stream.format, best?.second?.format)) best = source to stream
        }
        val (winner, chosen) = best ?: return@coroutineScope null
        // The floor only applies while YouTube is the alternative. With YouTube
        // switched off there is no AAC ladder to prefer, and refusing a thin
        // file here would turn "my sources only" into "no download at all" for
        // a track one of them did have — the caller has nothing left to fall
        // back to either.
        if (SourceRegistry.youtubeEnabled() && !beatsYouTubeAac(chosen.format)) {
            TrackLog.d(
                TAG,
                "best offered for '${target.title}' is ${winner.displayName}'s " +
                    "${chosen.format.summary}; taking YouTube's AAC over that",
            )
            return@coroutineScope null
        }
        TrackLog.d(
            TAG,
            "download: '${target.title}' from ${winner.displayName} at ${chosen.format.summary}" +
                if (SourceRegistry.youtubeEnabled()) ", over YouTube's AAC" else ", YouTube is off",
        )
        chosen
    }

    /** What [walkBitExact] found: the premium answer, else the best lossy one it was offered. */
    internal class BitExactWalk(
        val winner: SourceStream?,
        val bestLossy: Pair<MusicSource, SourceStream>?,
    )

    /**
     * [forDownload]'s first step: [sources] asked in rank order for the
     * premium rendition, stopping at the first that serves one.
     *
     * Every premium answer goes through [verify] before it is accepted. A
     * source's codec is a claim, and the stream checks in [streamBest] can
     * only read the claim — a SoundCloud extension that labels AAC-over-HLS
     * `LOSSLESS` passes them all. For playback that costs nothing worse than a
     * wrong badge; for a download the claim names the file and picks its
     * assembler, so the lie surfaced as `Stream is mp4a, not FLAC` with the
     * track failed and every other source passed over. [verify] reads the
     * bytes (see `ManifestFile.verified`) and hands back the stream as it
     * really is; one that is not premium after all is treated exactly like a
     * source that admitted to being lossy — refused here, kept only as a
     * lossy candidate for the floor below.
     *
     * A premium answer that [fileable] says cannot be kept (a source caught
     * serving TrueHD under a FLAC label, say) is passed over rather than
     * returned: returning it would end the walk, the caller would then decline
     * it, and a genuine FLAC further down the list would never be asked.
     */
    internal suspend fun walkBitExact(
        sources: List<MusicSource>,
        target: TrackMatcher.Target,
        request: StreamRequest,
        strictLength: Boolean,
        verify: suspend (SourceStream) -> SourceStream = { it },
        fileable: (StreamFormat) -> Boolean = { true },
    ): BitExactWalk {
        var best: Pair<MusicSource, SourceStream>? = null
        for (source in sources) {
            val claimed = matchAndStream(
                source,
                target,
                // The request the guard above already narrowed, rather than a
                // second statement of it that could drift from the first.
                request,
                waitForAll = true,
                strictLength = strictLength,
            ) ?: continue
            val premiumClaim = claimed.format.isLossless == true || claimed.format.isDolbyAtmos
            val stream = if (premiumClaim) verify(claimed) else claimed
            if (stream.format != claimed.format) {
                TrackLog.w(
                    TAG,
                    "${source.displayName} claimed ${claimed.format.summary} to download but serves " +
                        "${stream.format.summary}; judging it as what it is",
                )
            }
            // Dolby Atmos is not bit-exact PCM, but it is the native premium
            // rendition that playback already prefers.  Keep it on the same
            // first-class download path instead of throwing it away and
            // falling back to YouTube solely because it has no bitrate tag.
            if (stream.format.isLossless == true || stream.format.isDolbyAtmos) {
                if (!fileable(stream.format)) {
                    TrackLog.d(
                        TAG,
                        "${source.displayName} offered ${stream.format.summary} to download; " +
                            "nothing to file that as, looking further",
                    )
                    continue
                }
                TrackLog.d(
                    TAG,
                    "download: '${target.title}' from ${source.displayName} at ${stream.format.summary}",
                )
                return BitExactWalk(stream, best)
            }
            TrackLog.d(
                TAG,
                "${source.displayName} offered ${stream.format.summary} to download; not lossless or Dolby",
            )
            if (isBetter(stream.format, best?.second?.format)) best = source to stream
        }
        return BitExactWalk(null, best)
    }

    /**
     * Whether a lossy [candidate] is worth keeping as a file over whatever
     * YouTube's own AAC ladder would have given for the same track.
     *
     * The floor under [forDownload]'s step 2, and deliberately a floor rather
     * than a comparison: see [YOUTUBE_BEST_AAC_KBPS] for why the rung YouTube
     * actually holds is not worth the walk it would take to find out.
     *
     * An unstated bitrate is a no. A download has to name the file before the
     * first byte lands, and a rendition that described itself as nothing is
     * nothing to weigh against the alternative — which is stricter than
     * [streamBest]'s [statesNothingLossy] allowance, deliberately: playback can
     * hand an undescribed URL to the decoder and let it work the codec out.
     */
    internal fun beatsYouTubeAac(candidate: StreamFormat): Boolean =
        (candidate.kbps ?: 0) > YOUTUBE_BEST_AAC_KBPS

    /**
     * Whether [candidate] is enough better than [playing] to be worth the
     * break in the audio that swapping to it costs.
     *
     * Lossless always is: it is what was asked for, and the whole point.
     *
     * A lossy candidate has to clear [UPGRADE_MIN_GAIN_KBPS] over what is
     * already playing, which is deliberately a wide gap rather than a strict
     * improvement. Bitrate compares poorly across codecs — Opus at 160kbps
     * and AAC at 256kbps are much the same thing to listen to — so a margin
     * narrow enough to be codec-sensitive would be a margin that buys a seam
     * in the audio for nothing. 160 to 320 clears it; 128 to 192 does not.
     */
    internal fun worthSwapping(
        candidate: StreamFormat,
        playing: StreamFormat?,
        explicit: Boolean = false,
    ): Boolean {
        // Never away from an immersive mix. A FLAC is a better *copy* and a
        // worse *mix* once Atmos is what the listener chose, and cutting one in
        // over the other mid-song is a downgrade dressed as an upgrade.
        // [QualityUpgrade.needsLosslessFollowUp] already treats Atmos as final,
        // so this is the belt to that braces — it also covers the late answer
        // that arrives from a pass started before the Atmos stream landed.
        if (playing?.isDolbyAtmos == true && !candidate.isDolbyAtmos) return false
        // The immersive rung asked for the immersive mix and did not get one.
        // A lossless file offered late is not the answer that was asked for:
        // it is the rung below, cut into a track that is already playing, with
        // a seam in the audio to prove it. So the only late swap the rung
        // allows is an Atmos answer itself.
        //
        // Unless the swap was asked for, or what is playing is known to be
        // lossy. Both are the same fact seen from two sides: a bit-exact copy
        // over a lossy stream is a better copy of the same recording, and the
        // app's own live path serves exactly that when a track has no spatial
        // mix — "a track with no Atmos master must still play its FLAC". The
        // refusal made "Upgrade quality" do nothing at all on a device whose
        // rung was Dolby, which is the complaint it was written to answer.
        if (!explicit && immersiveRungActive() && playing?.isDolbyAtmos != true &&
            candidate.isDolbyAtmos == false && candidate.isLossless == true
        ) {
            return false
        }
        if (candidate.isLossless == true || candidate.isDolbyAtmos) return true
        val gain = (candidate.kbps ?: return false) - (playing?.kbps ?: return false)
        return gain >= UPGRADE_MIN_GAIN_KBPS
    }

    /**
     * Whether the immersive rung is what this connection is asking for.
     *
     * Two things have to be true: the listener picked Dolby Atmos on this
     * connection, and the device can decode it. The master switch alone is not
     * this — it is a standing preference layered over whatever rung is chosen,
     * and on the lossless rung a late lossless copy is exactly what was asked
     * for.
     *
     * Read here rather than in the caller because the rule is about the
     * *rung*: Dolby Atmos is a choice of tier, not a bonus on top of one, and
     * a tier that was asked for and missed is not answered late by the tier
     * below it.
     */
    internal fun immersiveRungActive(): Boolean =
        DeviceCodecs.playsDolbyAtmos && requestForNow().wantsAtmos

    /**
     * Whether two runtimes are close enough to be the same recording, for a
     * swap into a track that is already playing.
     *
     * The same [UPGRADE_DRIFT_SEC] bar [matchAndStream] applies to the
     * candidates it finds itself, exposed for the one candidate it doesn't:
     * the live lookup [QualityUpgrade][com.music.bitchord.playback.QualityUpgrade]
     * inherits when the fallback wins the race.
     *
     * Either side being unknown is a no. An unverifiable length is not a
     * length that agrees, and the cost of being wrong here is a listener's
     * song replaced mid-play by a different cut of it.
     */
    fun sameRecordingAs(candidateSec: Int?, playingSec: Int?): Boolean {
        if (candidateSec == null || playingSec == null) return false
        return kotlin.math.abs(candidateSec - playingSec) <= UPGRADE_DRIFT_SEC
    }

    /**
     * Whether anything can stand in for a YouTube track right now — i.e.
     * whether a substitute is worth looking for at all.
     *
     * Answerable from the source list alone, without a search, which is what
     * lets the cache and the read-ahead in
     * [AudioCache][com.music.bitchord.playback.AudioCache] decide how to treat
     * a YouTube id before anyone has asked a source for it. With YouTube
     * switched off it is true whenever any enabled source remains: the switch
     * is exactly the statement that YouTube's stream is the one not to use.
     */
    fun canSubstituteForYouTube(): Boolean =
        candidatesForYouTube(SourceRegistry.activeForPlayback()).isNotEmpty()

    /**
     * Whether anything enabled can hand over a bit-exact copy of a track.
     *
     * The rung above a downloaded file, and the only one: a track playing from
     * its own file starts there and stays there unless a source can serve
     * something *better* than the file, which — since a file cannot be
     * improved by a lossy re-encode of itself — means lossless.
     *
     * Answerable from the source list alone, without a search, because the
     * question it gates is whether a search is worth starting at all: see
     * [QualityUpgrade.couldStillUpgrade], which is asked on every progress
     * sample for the track that is playing.
     *
     * @param alsoConfigId a source that counts whatever rank the listener gave
     *   it. The source a file was downloaded *from* is one of these: it holds
     *   that recording, and it is the only one that can hold a better tier of
     *   it. Leaving it out made "upgrade local music" do nothing at all on
     *   every track an extension had downloaded — the file was already there,
     *   the extension held the FLAC, and the question was never asked.
     */
    fun canServeLossless(alsoConfigId: String? = null): Boolean {
        val active = SourceRegistry.activeForPlayback()
        return losslessAvailable(candidatesForYouTube(active), active, alsoConfigId)
    }

    /**
     * The same question, asked of lists rather than of the registry — so it can
     * be read, and tested, on its own.
     *
     * @param candidates the sources ranked above YouTube.
     * @param active every enabled source, in rank order.
     * @param alsoConfigId a source counted whatever its rank.
     */
    internal fun losslessAvailable(
        candidates: List<MusicSource>,
        active: List<MusicSource>,
        alsoConfigId: String?,
    ): Boolean {
        if (candidates.any { it.kind.canServeLossless }) return true
        val extra = alsoConfigId?.let { id -> active.firstOrNull { it.configId == id } }
            ?: return false
        // A source that serves no audio cannot serve lossless either, whatever
        // its kind claims: a metadata-only extension is a catalogue.
        return extra.servesAudio && extra.kind.canServeLossless
    }

    /**
     * Whether the named source is enabled and can serve audio.
     *
     * The question a source-backed track asks about the source behind it: a
     * source that has been switched off, or that serves no audio at all, is
     * not somewhere a better copy can come from.
     */
    fun canServe(configId: String?): Boolean =
        servingAvailable(SourceRegistry.activeForPlayback(), configId)

    /**
     * The same question, asked of a list rather than of the registry — so it
     * can be read, and tested, on its own.
     *
     * @param active every enabled source, in rank order.
     * @param configId the source behind the track, or null when there is none.
     */
    internal fun servingAvailable(active: List<MusicSource>, configId: String?): Boolean {
        if (configId == null) return false
        return active.any { it.configId == configId && it.servesAudio }
    }

    /**
     * The sources the second look asks.
     *
     * Normally that is the sources ranked above YouTube, without the one
     * already serving the track: the same source asked the same question
     * usually answers the same way, and the answer is already playing — so
     * asking it again spends a search and a stream call to reproduce it.
     *
     * That is true of a catalogue, where the copy does not change under the
     * search. It is not true of a source that holds several tiers of one
     * recording: an extension asked for a bit-exact copy and answered with a
     * lossy one because its own fallback ladder was walked, and asked again it
     * can answer with the tier it wanted the first time — and it is the only
     * source that can, because nothing else in the list holds that recording
     * in that tier.
     *
     * So when the source is asked again ([reaskServedBy]) it is put back into
     * the pool, *even if the listener ranked it below YouTube*: it is the
     * source that is playing the track, and everything above it does not hold
     * the copy in question. Leaving it out is what made "Upgrade quality" do
     * nothing at all on every track an extension was serving.
     */
    internal fun upgradeCandidates(
        candidates: List<MusicSource>,
        active: List<MusicSource>,
        servedBy: String?,
        reaskServedBy: Boolean,
    ): List<MusicSource> {
        if (!reaskServedBy) {
            return candidates.filterNot { it.configId == servedBy }
        }
        // The serving source is put back only if it can serve audio at all: a
        // metadata-only extension answers a search with a catalogue and cannot
        // hand over a stream, so asking it again would spend a search to be
        // told what was already known.
        val serving = servedBy?.let { id -> active.firstOrNull { it.configId == id && it.servesAudio } }
        return if (serving != null && serving !in candidates) candidates + serving else candidates
    }

    /**
     * The sources a YouTube track may be served from, in rank order.
     *
     * Normally that is everything ranked above YouTube — the sources the user
     * deliberately put there, and not YouTube itself, since substituting YouTube
     * for YouTube is not a substitution. With YouTube switched off the list is
     * every enabled source instead: there is no YouTube rung left to protect,
     * and the ordinary ranking already says the addons come first. The two
     * readings agree on the empty list, which is a walk with nothing to ask.
     *
     * Sources that serve no audio are left out: a metadata-only extension
     * cannot answer a stream, and every list this feeds is a question about
     * audio. Its own value — the catalogue's rows, with their artwork and
     * album — is collected where those are wanted, in the search.
     */
    internal fun candidatesForYouTube(active: List<MusicSource>): List<MusicSource> {
        val at = active.indexOfFirst { it.kind == SourceKind.YOUTUBE }
        val ranked = if (at < 0) active else active.take(at)
        return ranked.filter { it.servesAudio }
    }

    /**
     * The sources ranked above [configId], in order.
     *
     * A config that isn't in [active] ranks last: it is disabled or incomplete,
     * and everything that *is* enabled is worth trying ahead of it.
     */
    private fun rankedAbove(configId: String, active: List<MusicSource>): List<MusicSource> =
        active.indexOfFirst { it.configId == configId }
            .let { if (it < 0) active.size else it }
            .let { active.take(it) }

    /**
     * The best stream the configured [sources] can serve for [target] — **all
     * of them asked at once** — or null if none of them has the recording.
     *
     * ### Why they race rather than queue
     *
     * Asking them in rank order is the obvious reading of an ordered list, and
     * it is wrong here, because the sources differ in speed by nearly two orders
     * of magnitude. Measured on '9:45':
     *
     * ```
     *   JioSaavn        search 245ms + stream 131ms   ≈ 0.4s
     *   Ricky's Addon   search → settled stream       ≈ 13.5s
     * ```
     *
     * Queued behind the module, JioSaavn's answer arrives at ~14s. Nobody is
     * waiting that long for a song to start, so YouTube wins the race in
     * [PlaybackService][com.music.bitchord.playback.PlaybackService]'s
     * `resolveWithModulePriority` every single time and the listener gets
     * 160kbps Opus — while a 320kbps copy sat four tenths of a second away.
     * Raced, the same answer arrives before YouTube's own walk finishes and the
     * track starts on it.
     *
     * ### What rank still decides, and what it no longer does
     *
     * Rank decides who is *asked* — [rankedAbove] is still what builds this list
     * — and it breaks ties between answers that arrive together, since each
     * sweep folds in everything that has already crossed the line and picks the
     * best of them with [isBetter]. What it no longer does is let a slow
     * favourite hold up a fast alternative.
     *
     * **A slow source is not thereby lost.** Whatever is returned here starts
     * playing; if it is [SourceStream.belowRequest] the track is marked for a
     * second look, and [upgradeFor] then asks *every* source again with no time
     * limit and swaps up only if what comes back genuinely beats what is playing
     * — see [worthSwapping]. So a module that needed thirteen seconds to find a
     * FLAC still gets to serve it, mid-track, and one that needed thirteen
     * seconds to find a 128kbps MP3 is correctly ignored. That is the trade this
     * whole path exists to make: sound now, quality shortly after.
     *
     * On the latency-critical path, sources still running when an answer is
     * taken are cancelled — the second look re-asks them properly, and leaving
     * them running would spend a listener's radio on a result nothing is waiting
     * for. The background-upgrade path passes [waitForAll], however: it already
     * chose to wait for every source's patient search window, so it must also
     * collect the resulting streams before choosing. Previously that flag only
     * reached each source's search call; this loop still returned the first
     * usable stream and cancelled the rest, which could discard an exact Tidal
     * FLAC or JioSaavn 320 result during an upgrade.
     *
     * @param waitMs how long the patient mode may keep the search open. Only
     *   read when [waitForAll] is true, because nothing else waits at all. A
     *   caller preparing a track before it plays gives a budget it can afford;
     *   the background upgrade keeps the default and waits however long the
     *   sources take.
     * @return the winning source alongside its stream, so callers can name it in
     *   a log line without searching the list again.
     */
    internal suspend fun bestAcross(
        sources: List<MusicSource>,
        target: TrackMatcher.Target,
        request: StreamRequest,
        waitForAll: Boolean = false,
        waitMs: Long = Long.MAX_VALUE,
        strictLength: Boolean = false,
        requireSharedArtist: Boolean = false,
        settleForRefused: Boolean = false,
        settleWithinMs: Long = Long.MAX_VALUE,
        accept: (MusicSource, SourceStream) -> Boolean = { _, _ -> true },
    ): Pair<MusicSource, SourceStream>? = coroutineScope {
        // [settleWithinMs] as a point in time; its default means no limit, and
        // is kept as one rather than added to the clock, where it would wrap.
        val settleBy = if (settleWithinMs == Long.MAX_VALUE) Long.MAX_VALUE else MonotonicClock.nowMs() + settleWithinMs
        // With [settleForRefused], every level of the walk (sources, a source's
        // queries, a query's rows) hands the over-cap answers it finds to one
        // holder, and the first of them starts one deadline for the whole walk:
        // see [HeldAnswer]. Without it, a refused answer is never returned.
        val held = if (settleForRefused) HeldAnswer() else null
        // One resolution. Counted, because this is where the app's time goes
        // when it is not playing: the network calls, the extractor, the addon
        // scripts and the browser page all live inside it.
        PerfCounters.bump(PerfCounters.Counter.RESOLVE)
        val running: MutableList<Deferred<Pair<MusicSource, SourceStream?>>> = sources
            .map { source ->
                async {
                    source to matchAndStream(
                        source,
                        target,
                        request,
                        waitForAll,
                        strictLength,
                        requireSharedArtist,
                        accept = { stream -> accept(source, stream) },
                        held = held?.forSource(source),
                    )
                }
            }
            .toMutableList()
        var best: Pair<MusicSource, SourceStream>? = null
        // Folds finished candidates in: an accepted one may become [best], a
        // refused one goes to the holder.
        suspend fun fold(ready: List<Deferred<Pair<MusicSource, SourceStream?>>>) {
            running -= ready.toSet()
            for (done in ready) {
                val (source, stream) = done.await()
                if (stream == null) continue
                if (!accept(source, stream)) {
                    held?.offer(source, stream)
                    continue
                }
                if (isBetter(stream.format, best?.second?.format)) best = source to stream
            }
        }
        val collect: suspend () -> Unit = {
            while (running.isNotEmpty()) {
                // Once an answer is held, the walk ends at the holder's deadline
                // (or [settleWithinMs] from the start, if sooner) with it; until
                // then a new hold anywhere below also wakes this wait.
                // Read as one: the answer and the deadline it set.
                val heldUntil = held?.heldUntil() ?: Long.MAX_VALUE
                val bound = minOf(heldUntil, settleBy).takeIf { heldUntil != Long.MAX_VALUE } ?: Long.MAX_VALUE
                if (held != null) waitRegisteringHook?.invoke(held::offer)
                val first = if (waitForAll || bound == Long.MAX_VALUE) {
                    // The first-hold signal is always part of this wait, even if
                    // it completed since the bound was read: then it answers at
                    // once and the bound is worked out again.
                    select<Deferred<Pair<MusicSource, SourceStream?>>?> {
                        running.forEach { candidate -> candidate.onAwait { candidate } }
                        held?.firstHold?.onAwait { null }
                    } ?: continue
                } else {
                    // At the deadline, whatever finished in time is still read
                    // first: an in-cap answer that made it beats the held one.
                    val left = bound - MonotonicClock.nowMs()
                    val got = if (left <= 0L) {
                        null
                    } else {
                        withTimeoutOrNull(left) {
                            select<Deferred<Pair<MusicSource, SourceStream?>>> {
                                running.forEach { candidate -> candidate.onAwait { candidate } }
                            }
                        }
                    }
                    if (got == null) {
                        fold(running.filter { it.isCompleted })
                        break
                    }
                    got
                }
                // Anything that crossed the line while that one was being waited
                // on is already sitting there. Folding those in costs no time at
                // all and is what lets rank break a tie between two sources that
                // both answered quickly.
                fold(listOf(first) + running.filter { it !== first && it.isCompleted })
                // Playback needs the first usable answer so sound can start.
                // An upgrade is different: it runs while audio is already
                // playing, and its caller explicitly requested every source's
                // patient result. Let every source finish so a fast lower tier
                // cannot cancel a later, better rendition.
                if (best != null && !waitForAll) break
            }
        }
        try {
            // The budget bounds patient callers, never the live path: a queue's
            // next track has a finite amount of time before the hand-over, and
            // a source whose stream is a conversion job can take longer than
            // that. Whatever has arrived by the deadline is still worth having;
            // the finally below is what stops the laggards.
            if (waitForAll && waitMs != Long.MAX_VALUE) {
                withTimeoutOrNull(waitMs) { collect() }
            } else {
                collect()
            }
        } finally {
            running.forEach { it.cancel() }
        }
        best ?: held?.best
    }

    /**
     * Runs in [bestAcross] after its wait's bound is read and before the wait
     * starts, with the walk's own offer: a test lands a hold in exactly that
     * gap with it. Null in the app.
     */
    @androidx.annotation.VisibleForTesting
    @Volatile
    internal var waitRegisteringHook: ((offer: (MusicSource, SourceStream) -> Unit) -> Unit)? = null

    /**
     * The over-cap answers a capped walk has found so far, from any level of
     * it, and the one deadline they set: [REFUSED_WAIT_MS] after the first.
     * Shared down the walk so the levels' waits can't add up past a caller's
     * own timeout; each level stops at [deadline] and [bestAcross] returns
     * [best]. A playable stream above the ceiling beats no stream at all.
     */
    private class HeldAnswer {
        @Volatile var best: Pair<MusicSource, SourceStream>? = null
            private set

        @Volatile var deadline = Long.MAX_VALUE
            private set

        /** Completed by the first hold, so [bestAcross] wakes to start its deadline. */
        val firstHold = CompletableDeferred<Unit>()

        /** [deadline] once something is held, else [Long.MAX_VALUE]: both read under one lock. */
        @Synchronized
        fun heldUntil(): Long = if (best == null) Long.MAX_VALUE else deadline

        @Synchronized
        fun offer(source: MusicSource, stream: SourceStream) {
            val current = best
            if (current == null || isLighter(stream.format, current.second.format)) best = source to stream
            if (deadline == Long.MAX_VALUE) {
                deadline = MonotonicClock.nowMs() + REFUSED_WAIT_MS
                firstHold.complete(Unit)
            }
        }

        /** [offer] bound to one source, for the levels below [bestAcross]. */
        fun forSource(source: MusicSource): SourceHold = SourceHold(this, source)
    }

    /** One source's view of a [HeldAnswer]. */
    private class SourceHold(private val held: HeldAnswer, private val source: MusicSource) {
        fun offer(stream: SourceStream) = held.offer(source, stream)
        val deadline: Long get() = held.deadline
    }

    /**
     * Runs [block] unbounded while nothing is held, else only until [deadline];
     * null when the deadline ends it, so the caller stops with what is held.
     */
    private suspend fun <T : Any> untilDeadline(deadline: Long, block: suspend () -> T): T? {
        if (deadline == Long.MAX_VALUE) return block()
        val left = deadline - MonotonicClock.nowMs()
        if (left <= 0L) return null
        return withTimeoutOrNull(left) { block() }
    }

    /** Whether [candidate] costs less to stream than [current]: the lower known rate. */
    private fun isLighter(candidate: StreamFormat, current: StreamFormat): Boolean =
        (candidate.kbps ?: Int.MAX_VALUE) < (current.kbps ?: Int.MAX_VALUE)

    /**
     * Searches [source] for the recording in [target] and streams it if one of
     * the answers really is that recording — see [TrackMatcher].
     *
     * Each query the matcher offers is tried in turn, because the first one
     * failing is usually the catalogue disagreeing about how a track is
     * *filed*, not about whether it holds it. Stopping at the first empty
     * answer is what made a source look like it was missing half of what it
     * had. A source that *throws* still gets no second chance: that is its
     * server having a problem, and asking it again differently won't fix it.
     *
     * @param waitForAll holds a multi-backend search open for every backend
     *   instead of answering from whichever of them are quick — affordable only
     *   when nobody is waiting on the first note.
     * @param strictLength requires a candidate's runtime to agree with
     *   [target]'s to within [UPGRADE_DRIFT_SEC] whenever both sides state a
     *   runtime. Missing metadata is not treated as a disagreement; a stated
     *   mismatch still is. Kept apart from [waitForAll] because it has no
     *   filtering to do when the target itself never carried a runtime.
     */
    private suspend fun matchAndStream(
        source: MusicSource,
        target: TrackMatcher.Target,
        request: StreamRequest,
        waitForAll: Boolean = false,
        strictLength: Boolean = false,
        requireSharedArtist: Boolean = false,
        accept: (SourceStream) -> Boolean = { true },
        held: SourceHold? = null,
    ): SourceStream? {
        // An answer [accept] refused (over a capped request's ceiling) does not
        // end the walk, and neither does a query whose rows open no stream:
        // another query can find the same recording at a rate that fits. The
        // lightest refused answer is kept, and returned if no query does better.
        var refused: SourceStream? = null
        // Once an answer is held, the rest of the walk is bounded: a slow
        // stream open on a later query must not outlast the caller's deadline
        // and take the held answer down with it.
        // With a [held] holder the deadline is the whole walk's, started by the
        // first over-cap answer at any level.
        var walkDeadline = Long.MAX_VALUE
        for (query in TrackMatcher.queries(target)) {
            val deadline = minOf(walkDeadline, held?.deadline ?: Long.MAX_VALUE)
            val outcome = untilDeadline(deadline) {
                streamForQuery(source, query, target, request, waitForAll, strictLength, requireSharedArtist, held)
            } ?: return refused
            val stream = when (outcome) {
                QueryOutcome.Failed -> return refused
                QueryOutcome.NoStream -> continue
                // Matched rows that open nothing end the walk as they always
                // did, except for a capped request, which still needs a stream
                // that fits and may find one under another query. Uncapped
                // callers keep their own budget for the other sources' answers.
                QueryOutcome.Unopened -> if (request is StreamRequest.Capped) continue else return refused
                is QueryOutcome.Found -> outcome.stream
            }
            if (accept(stream)) return stream
            held?.offer(stream)
            val kept = refused
            if (kept == null) walkDeadline = MonotonicClock.nowMs() + REFUSED_WAIT_MS
            if (kept == null || isLighter(stream.format, kept.format)) refused = stream
        }
        return refused
    }

    /** A row whose open answered nothing, told apart from [streamBest]'s timeout. */
    private object NoOpen

    /** What one query of [matchAndStream]'s walk came to. */
    private sealed interface QueryOutcome {
        /** The source threw: its server has a problem, and no other query will fix it. */
        data object Failed : QueryOutcome

        /** No row of this query is the recording. */
        data object NoStream : QueryOutcome

        /** Rows matched, but none of them opened a stream. */
        data object Unopened : QueryOutcome

        data class Found(val stream: SourceStream) : QueryOutcome
    }

    /** One query of [matchAndStream]: search [source] with [query], match, and open the best row. */
    private suspend fun streamForQuery(
        source: MusicSource,
        query: String,
        target: TrackMatcher.Target,
        request: StreamRequest,
        waitForAll: Boolean,
        strictLength: Boolean,
        requireSharedArtist: Boolean,
        held: SourceHold?,
    ): QueryOutcome {
        val candidates = attempt(source) {
            source.search(
                query,
                limit = MATCH_CANDIDATES,
                waitForAll = waitForAll,
                // The search and the stream are one question here: a
                // catalogue that files its rows by tier should describe
                // them at the tier this is about to ask for.
                request = request,
                target = target,
            )
        } ?: return QueryOutcome.Failed
        var matches = TrackMatcher.ranked(candidates, target)
        if (requireSharedArtist) {
            matches = matches.filter { TrackMatcher.sharesArtist(target.artist, it.artist) }
        }
        // JioSaavn can return different audio under the same title and
        // artist on different releases. With no album on the requested
        // track there is no honest way to choose between those rows;
        // duration is not enough when the wrong recording is only a
        // second away. Treat it as this source missing and retain the
        // known-correct fallback.
        if (source.kind == SourceKind.JIOSAAVN &&
            TrackMatcher.hasConflictingAlbums(matches, target)
        ) {
            val canonical = TrackMatcher.uniquelyMostCreditedCloseMatch(matches, target)
            if (canonical == null) {
                TrackLog.w(
                    TAG,
                    "${source.displayName} returned conflicting albums for '${target.title}'; refusing to guess",
                )
                return QueryOutcome.NoStream
            }
            TrackLog.d(
                TAG,
                "${source.displayName} resolved conflicting albums for '${target.title}' " +
                    "using the uniquely fullest credit: '${canonical.artist}'",
            )
            matches = listOf(canonical)
        }
        // The extra bar for standing in for one specific recording: the
        // replacement has to be the same *length*, to the second or so. A
        // title and an artist can agree across two different edits of a
        // song; a runtime that agrees this closely is one recording, and
        // nothing else is worth cutting a listener's audio for — or filing
        // on their device under the name of the track they asked for.
        if (strictLength) {
            matches = matches.filter { candidate ->
                // Unknown is not a mismatch. Amazon's showSearch rows
                // currently report duration_ms=0 even for the exact track,
                // so treating a missing runtime as a disagreement rejected
                // every candidate before getTrackStreamUrl was ever called.
                // A runtime the catalogue did state is still held to the
                // same two-second bar; only the absent claim is ignored.
                target.durationSec == null ||
                    TrackMatcher.secondsOf(candidate.durationText) == null ||
                    TrackMatcher.withinSeconds(candidate, target, UPGRADE_DRIFT_SEC)
            }
        }
        if (matches.isEmpty()) return QueryOutcome.NoStream
        return streamBest(source, matches, target, request, held)?.let { QueryOutcome.Found(it) } ?: QueryOutcome.Unopened
    }

    /**
     * Opens the best of [matches] that can actually serve [request].
     *
     * Two things happen here that a single "take the top match" cannot:
     *
     *  1. **Rows that advertise the tier asked for go first.** Every one of
     *     these is genuinely the recording, so which one plays is a question
     *     about quality, not identity — and a catalogue that has already said
     *     it holds a FLAC is a better place to ask for one than a catalogue
     *     that said nothing. Without this the order was confidence alone, and
     *     a 16-bit FLAC lost to a Deezer row over how its artists were spelt.
     *
     *  2. **What comes back is checked against what was asked for.** A module
     *     that cannot serve lossless does not always say so; some quietly walk
     *     their own fallback chain and hand back a 128kbps MP3 with the right
     *     title on it. Reading [StreamFormat] before accepting the URL is what
     *     turns that into "this one can't, try the next" instead of into the
     *     listener's evening.
     *
     * The under-quality stream is kept rather than dropped: if nothing better
     * exists anywhere, playing the MP3 is still better than skipping the
     * track. It is a floor, not a first choice.
     */
    /**
     * The matching rows, in the order they are worth opening.
     *
     * Two rules, and the order of them is the point:
     *
     *  1. **Length decides which recording, first.** When any candidate agrees
     *     with the runtime being asked for to within a couple of seconds, only
     *     the candidates that agree are eligible at all. A catalogue holding
     *     the track under its right title and right artist can still be
     *     holding a different *cut* of it — a DJ edit on a compilation, an
     *     extended mix — and the runtime is what separates those when nothing
     *     in the title does. If nothing agrees, nothing is excluded: the
     *     runtimes are simply not informative here and the score stands alone.
     *
     *  2. **Quality decides between equals, second.** Among rows that are the
     *     same recording, one advertising a lossless copy is the better place
     *     to ask. This was doing that job *first*, which is how a 185-second
     *     "Punjabi Dj Holi songs" cut beat the 180-second album track on the
     *     strength of the word `flac` in its listing. A declared tier is a
     *     reason to prefer one copy of a recording over another; it is not a
     *     reason to play a different recording.
     */
    internal fun preferred(
        matches: List<Song>,
        target: TrackMatcher.Target,
        wantsLossless: Boolean,
        wantsAtmos: Boolean = atmosWanted(),
    ): List<Song> {
        val sameLength = matches.filter { TrackMatcher.withinSeconds(it, target, SAME_RECORDING_SEC) }
        val eligible = sameLength.ifEmpty { matches }
        // The immersive mix goes first when the listener asked for immersive
        // audio and the device can decode it. This is not a quality rung and
        // is not competing with one: a catalogue may publish the Atmos mix as
        // its own row rather than as an alternate rendition of the stereo one,
        // in which case no `?atmos=` hint on the stereo row can ever reach it
        // — picking the row *is* the only way to hear it. Ordering is enough;
        // [streamBest] stops at the first row that answers, and an Atmos
        // answer on a device that cannot play it was already refused upstream
        // by [ModuleSource.unplayable].
        if (wantsAtmos) {
            val immersiveFirst = eligible.sortedByDescending { it.sourceQuality == ModuleSource.DOLBY }
            if (immersiveFirst.firstOrNull()?.sourceQuality == ModuleSource.DOLBY) return immersiveFirst
        }
        if (!wantsLossless) return eligible
        // Stable, so the confidence order [TrackMatcher.ranked] produced
        // survives inside each tier.
        return eligible.sortedByDescending { it.sourceQuality == ModuleSource.LOSSLESS }
    }

    /**
     * Whether an immersive mix is worth preferring right now — device
     * capability plus the listener's answer, which is the Dolby Atmos rung on
     * this connection. The same two gates the playback side enforces in
     * [ModuleSource.unplayable] and the addon path sends its `?atmos=` hint on,
     * asked in the one place that chooses between rows.
     *
     * The default for [preferred], and the *streaming* answer: a request that
     * carries its own signal — the immersive rung, or a download that asked
     * for the spatial mix — passes it in instead.
     */
    private fun atmosWanted(): Boolean = atmosDecodingAllowed() && AppSettings.wantsDolbyAtmos

    /** Hardware always works; software JOC requires the explicit battery warning opt-in. */
    private fun atmosDecodingAllowed(): Boolean =
        DeviceCodecs.decodesAtmosInHardware ||
            (AppSettings.unsupportedDolbyAtmos.value && DeviceCodecs.playsDolbyAtmos)

    private suspend fun streamBest(
        source: MusicSource,
        matches: List<Song>,
        target: TrackMatcher.Target,
        request: StreamRequest,
        held: SourceHold? = null,
    ): SourceStream? {
        val wantsLossless = request.wantsLossless
        // The request's own signal, not the streaming rung's: a download that
        // asked for the spatial mix wants it even when the stream on this
        // connection is plain lossless, and a download that did not ask for it
        // must not be given one because the stream happens to be Dolby.
        val wantsAtmos = DeviceCodecs.playsDolbyAtmos && request.wantsAtmos
        val ordered = preferred(matches, target, wantsLossless, wantsAtmos)
        var settleFor: SourceStream? = null
        // A capped request's over-ceiling answers, held while later rows are
        // tried: the first row's 256 kbps must not end the walk when a later
        // row of the same source answers within the cap. The lightest of them
        // is returned only if no row fits; see [withinCeiling].
        var overCeiling: SourceStream? = null
        // Once an over-cap answer is held, the later rows' opens share
        // [REFUSED_WAIT_MS]: one that stalls must not outlast the caller's
        // deadline and take the held answer down with it.
        var rowDeadline = Long.MAX_VALUE
        for (match in ordered.take(STREAM_ATTEMPTS)) {
            val trackId = SourceRegistry.parseTrackKey(match.videoId)?.second ?: match.videoId
            val deadline = minOf(rowDeadline, held?.deadline ?: Long.MAX_VALUE)
            val got = untilDeadline(deadline) { attempt(source) { source.stream(trackId, request) } ?: NoOpen }
                ?: break
            val opened = got as? SourceStream ?: continue
            // The row this URL came from knows how long the recording is; the
            // URL itself doesn't. Carried along so a caller swapping this into
            // a track already playing can check it — see [SourceStream.durationSec].
            val stream = opened.copy(
                durationSec = TrackMatcher.secondsOf(match.durationText),
                sourceConfigId = source.configId,
            )
            val served = stream.format
            // Medium/High are a ceiling in both directions. A source that has
            // no lossy rendition must decline, not spend more data by walking
            // up to FLAC (Qobuz) or an immersive mix. Unknown stays playable:
            // it has made no claim that would break the cap.
            if (!wantsLossless && (served.isLossless == true || served.isDolbyAtmos)) {
                TrackLog.d(
                    TAG,
                    "${source.displayName} offered ${served.summary} for '${match.title}'; " +
                        "over this lossy request — passing",
                )
                continue
            }
            if (!withinCeiling(stream, request)) {
                TrackLog.d(
                    TAG,
                    "${source.displayName} offered ${served.summary} for '${match.title}'; over the cap — trying further",
                )
                held?.offer(stream)
                val kept = overCeiling
                if (kept == null) rowDeadline = MonotonicClock.nowMs() + REFUSED_WAIT_MS
                if (kept == null || (served.kbps ?: Int.MAX_VALUE) < (kept.format.kbps ?: Int.MAX_VALUE)) {
                    overCeiling = stream
                }
                continue
            }
            if (!wantsLossless || served.isLossless == true || served.isDolbyAtmos || served.statesNothingLossy) {
                TrackLog.d(
                    TAG,
                    "${source.displayName} matched '${match.title}' by '${match.artist}' " +
                        "id='${match.videoId}' album='${match.albumName ?: "?"}' " +
                        "duration=${match.durationText ?: "?"} explicit=${match.isExplicit ?: "?"} " +
                        "→ ${served.summary}",
                )
                return stream
            }
            TrackLog.d(
                TAG,
                "${source.displayName} offered ${served.summary} for '${match.title}' " +
                    "by '${match.artist}' id='${match.videoId}' album='${match.albumName ?: "?"}' " +
                    "duration=${match.durationText ?: "?"} explicit=${match.isExplicit ?: "?"}; looking further",
            )
            // The floor is the *best* of what was refused, not the first of
            // it. These arrive in match order, which has nothing to do with
            // quality: a 320kbps AAC and a 128kbps MP3 are both rejections,
            // and which one the listener ends up on if nothing better exists
            // should not come down to which catalogue happened to be asked
            // first.
            settleFor = betterOf(settleFor, stream.copy(belowRequest = true))
        }
        return settleFor ?: overCeiling
    }

    /**
     * Whether [candidate] is a better rendition than [current], by codec first
     * and bitrate second. A null [current] is beaten by anything.
     *
     * The one rule for ranking two copies of the same recording, kept in one
     * place because three different walks now need it: [streamBest] choosing
     * between rows inside a source, [bestAcross] choosing between sources, and
     * [upgradeFor] choosing what to cut into a track that is already playing.
     *
     * Note that this is *not* [worthSwapping]. This asks which of two streams is
     * better; that one asks whether the difference is worth a break in the
     * audio, which is a much higher bar and only meaningful mid-playback.
     */
    internal fun isBetter(candidate: StreamFormat, current: StreamFormat?): Boolean {
        if (current == null) return true
        // Immersive first, and ahead of lossless rather than behind it. This
        // used to sit *after* the lossless test, which made it unreachable in
        // the only comparison it exists for: an Atmos stream is E-AC-3 and so
        // answers `isLossless == false`, so a FLAC won on the line above and
        // the Atmos line below never ran. A track offered as both then played
        // as the FLAC no matter what the Atmos setting said — and worse, a
        // mid-playback upgrade would cut the FLAC in over an Atmos stream
        // already playing. Anything immersive that reaches here has already
        // cleared [ModuleSource.unplayable], so it is a mix this device and
        // this listener both want.
        if (candidate.isDolbyAtmos != current.isDolbyAtmos) return candidate.isDolbyAtmos
        if (candidate.isLossless != current.isLossless) return candidate.isLossless == true
        return (candidate.kbps ?: 0) > (current.kbps ?: 0)
    }

    /** The higher-quality of two streams — see [isBetter]. */
    private fun betterOf(current: SourceStream?, candidate: SourceStream): SourceStream =
        if (current == null || isBetter(candidate.format, current.format)) candidate else current

    /**
     * Whether a format has said nothing that rules lossless out.
     *
     * Unknown is not the same as lossy, and a source that reports neither a
     * codec nor a bitrate has not failed the request — it has declined to
     * describe it, and the decoder will say soon enough. A stated bitrate is
     * different: nothing states a bitrate for a FLAC.
     */
    private val StreamFormat.statesNothingLossy: Boolean
        get() = isLossless == null && kbps == null

    /**
     * Runs [block], turning any failure into null and a log line.
     *
     * Every call into a source is a call to somebody else's server, and a
     * source that throws must cost the *source* its turn, not the track its
     * playback. Cancellation is re-thrown: that is the caller giving up, and
     * swallowing it would keep walking sources for a track nobody is waiting
     * for any more.
     */
    private suspend fun <T> attempt(source: MusicSource, block: suspend () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        TrackLog.w(TAG, "${source.displayName} failed: ${e.javaClass.simpleName}: ${e.message}")
        null
    }

    /**
     * How long [prepareForPlayback] keeps its search open.
     *
     * Past the slowest module measured (13.5s) with room for a second attempt,
     * and short enough that a source whose stream is a conversion job cannot
     * hold the answer for a track that is about to be needed. Whatever answered
     * inside the budget still counts; the live path asks the rest again if it
     * has to.
     */
    private const val PREPARE_BUDGET_MS = 20_000L

    /**
     * How many answers per query are worth weighing.
     *
     * Wider than it needs to be for a well-behaved catalogue, because
     * [TrackMatcher.best] scores the whole list rather than taking the first
     * acceptable row: a backend that ranks the karaoke version, three covers
     * and a sped-up edit above the album cut still has the album cut in here
     * somewhere, and the extra rows cost one response body, not one request.
     */
    private const val MATCH_CANDIDATES = 15

    /**
     * How many of the matching rows are worth actually opening.
     *
     * Each one is a round trip to a stream endpoint, so this is the budget for
     * "the first copy wasn't the quality asked for" — enough to get past a
     * module whose lossless backend is down, not enough to spend a listener's
     * patience walking a whole result list.
     */
    private const val STREAM_ATTEMPTS = 3

    /**
     * How far a replacement's runtime may sit from the playing track's before
     * it stops being the same recording.
     *
     * Far tighter than [TrackMatcher]'s own tolerance, and deliberately: that
     * one is deciding what to play, this one is deciding whether to cut the
     * audio a listener is in the middle of. Two seconds allows for a service
     * rounding a runtime differently and nothing else.
     */
    private const val UPGRADE_DRIFT_SEC = 2

    /**
     * How close two runtimes have to be to be the same cut of a song.
     *
     * Wide enough for a catalogue rounding, or a second of lead-in trimmed
     * differently. Narrow enough to separate the album track from the DJ edit
     * sitting next to it in the same search results under the same name.
     */
    private const val SAME_RECORDING_SEC = 3

    /**
     * The top of YouTube's own AAC ladder, and so the bar a lossy source has to
     * clear to be worth keeping as a file — see [forDownload].
     *
     * Not a measurement of any one track. Most of the catalogue offers itag 140
     * at 128kbps and a signed-in account reaches itag 141 at 256, and which of
     * those a given track has cannot be known without resolving it — a full
     * player walk, spent to answer a question about a stream we may then not
     * use. So the bar is the *best* YouTube could turn out to have: clearing it
     * means the source's copy wins whichever rung was waiting, and failing it
     * means YouTube might well be better and is certainly the more reliable
     * fetch. JioSaavn's 320 clears it; its 160 does not, and neither does a
     * module's 128kbps MP3 settle-for.
     */
    private const val YOUTUBE_BEST_AAC_KBPS = 256

    /**
     * How many kbps a lossy stream has to gain before it earns a seam in the
     * audio — see [worthSwapping].
     *
     * Sized off the two rates this actually decides between: YouTube's Opus,
     * which lands around 160, and a lossy module tier, which is 320. Anything
     * much smaller would start firing on differences no one can hear.
     */
    private const val UPGRADE_MIN_GAIN_KBPS = 96
}
