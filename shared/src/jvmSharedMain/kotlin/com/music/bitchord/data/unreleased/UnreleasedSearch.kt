package com.music.bitchord.data.unreleased

import com.music.bitchord.data.model.SearchResult
import com.music.bitchord.data.model.songOrNull
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive

/**
 * The track half of an Unreleased search, shared by the phone and the desktop.
 *
 * The directory answers artist names. A track title is a different question:
 * no artist is called "Hell Of A Life", so the artists YouTube's own song
 * search names are matched against the directory, and only those trackers are
 * read. A tracker is megabytes of sheet, which is why the read is bounded
 * rather than a search across all six hundred of them.
 */
object UnreleasedTrackSearch {

    /** How many trackers one track search may read. */
    const val MAX_TRACKERS = 2

    /** How many rows one track search keeps. */
    const val MAX_HITS = 40

    /** How many artist names YouTube's answer may contribute. */
    const val MAX_INFERRED_ARTISTS = 5

    /**
     * Whether [term] asks for tracks as well as artists.
     *
     * An artist's exact name is an artist search: reading a ten-thousand-row
     * sheet to find rows that mention the artist is waste. A query with a
     * space in it ("Hell Of A Life") or one no artist matches is a track
     * search, because a track title is what it looks like.
     */
    fun readsTracks(named: List<UnreleasedArtist>, term: String): Boolean {
        val exactArtist = named.any {
            UnreleasedDirectory.normalize(it.name) == UnreleasedDirectory.normalize(term)
        }
        return !exactArtist && (named.isEmpty() || term.any { it.isWhitespace() })
    }

    /**
     * The artists YouTube's own answer to a track title names, as names.
     *
     * A song row's byline is a collaboration list, so it is split into the
     * individual credits before the directory is asked about them: the
     * directory files "Kanye West", not "Kanye West, JAY-Z".
     */
    fun artistNames(rows: List<SearchResult>): List<String> {
        val names = LinkedHashSet<String>()
        rows.forEach { row ->
            val song = row.songOrNull() ?: return@forEach
            song.artist.split(ARTIST_SPLIT)
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .forEach {
                    if (names.size < MAX_INFERRED_ARTISTS) names.add(it)
                }
        }
        return names.toList()
    }

    /**
     * The rows in [artists]' trackers that match [term].
     *
     * Bounded twice: only the first [MAX_TRACKERS] trackers with working
     * links are read, main trackers first, and the answer stops at
     * [MAX_HITS]. [isActive] is the caller's own staleness check — a search
     * that was superseded while a sheet downloaded must not publish.
     */
    suspend fun hits(
        artists: List<UnreleasedArtist>,
        term: String,
        isActive: () -> Boolean = { true },
        onError: (UnreleasedArtist, Throwable) -> Unit = { _, _ -> },
    ): List<UnreleasedTrackHit> {
        val candidates = artists
            .filter { it.linksWork }
            .sortedByDescending { it.best }
            .distinctBy { it.trackerId }
            .take(MAX_TRACKERS)
        val hits = mutableListOf<UnreleasedTrackHit>()
        for (artist in candidates) {
            if (hits.size >= MAX_HITS) break
            if (!currentCoroutineContext().isActive || !isActive()) break
            val meta = UnreleasedTracker.meta(artist.trackerId).getOrNull() ?: continue
            val tab = meta.unreleasedTab ?: continue
            val rows = UnreleasedTracker.allTracks(artist.trackerId, tab.gid).getOrElse { failure ->
                onError(artist, failure)
                continue
            }
            if (!currentCoroutineContext().isActive || !isActive()) break
            rows.asSequence()
                .filter { it.matches(term) }
                .take(MAX_HITS - hits.size)
                .forEach { track ->
                    hits += UnreleasedTrackHit(
                        artist = artist,
                        trackerName = meta.name,
                        track = track,
                    )
                }
        }
        return hits
    }

    /**
     * The separators a collaboration's credit uses; see `TrackMatcher`.
     *
     * The dot of "feat." is a lookahead rather than a `\b`: a boundary after
     * the dot never matches (dot and space are both non-word), which would
     * split "Someone feat. Kanye West" into "Someone" and ". Kanye West".
     */
    private val ARTIST_SPLIT = Regex(
        """\s*(?:[,&/;]|\band\b|\bfeat\.?(?=\s|$)|\bft\.?(?=\s|$)|\bwith\b)\s*""",
    )
}
