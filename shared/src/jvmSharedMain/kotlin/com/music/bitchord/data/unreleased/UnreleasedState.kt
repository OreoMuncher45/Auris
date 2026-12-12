package com.music.bitchord.data.unreleased

/**
 * What the search screen's Unreleased section is showing.
 *
 * The section answers from the directory of trackers and, when the query
 * looks like a song rather than an artist, from the trackers behind it: an
 * artist row opens a tracker, a track row plays the file the tracker links
 * to. Opening a tracker is a different thing entirely — see
 * [UnreleasedArtistState].
 */
sealed interface UnreleasedSearchState {
    /** Nothing asked for yet. */
    data object Idle : UnreleasedSearchState

    /** The directory is being fetched or the names are being matched. */
    data object Loading : UnreleasedSearchState

    /**
     * What the search found.
     *
     * @param artists the artists whose name the query matches, main trackers
     *   first.
     * @param tracks the rows inside those artists' trackers whose title
     *   matches. Only the first few trackers are read — see
     *   `MainViewModel.searchUnreleased` — because a tracker is megabytes and
     *   a search is not a reason to download every one of them.
     * @param searchingTracks whether the track half of the answer is still
     *   being read. The artists are shown while it is.
     */
    data class Results(
        val artists: List<UnreleasedArtist> = emptyList(),
        val tracks: List<UnreleasedTrackHit> = emptyList(),
        val searchingTracks: Boolean = false,
    ) : UnreleasedSearchState

    /** The section could not answer. */
    data class Error(val message: String) : UnreleasedSearchState
}

/**
 * One tracker row that matched a search.
 *
 * The tracker is carried alongside the row because a track knows its own
 * title and era but not whose sheet it came from, and the player needs a
 * credit to file it under.
 */
data class UnreleasedTrackHit(
    val artist: UnreleasedArtist,
    val trackerName: String,
    val track: UnreleasedTrack,
) {
    /** The artist's own name, without the directory's tracker note. */
    val artistName: String get() = UnreleasedDirectory.displayName(artist.name)
}

/**
 * The unreleased tracks of one artist.
 *
 * A tracker is read one tab at a time: the tabs are the artist's own
 * ("Unreleased", "Released", "Stems"), and the rows are the tracks in the
 * one that is open.
 */
sealed interface UnreleasedArtistState {
    /** No artist is open. */
    data object Idle : UnreleasedArtistState

    /** The tracker is being fetched. */
    data object Loading : UnreleasedArtistState

    /**
     * The tracks of one tab.
     *
     * @param rows the tracks read so far; more are behind [hasMore].
     * @param loadingMore whether the next page is on its way.
     * @param tabNames the names the tracker gives its tabs, by slug.
     * @param query what the card's own search field says. The rows are
     *   filtered by it on the way to the screen rather than by the tracker:
     *   see [visibleRows].
     * @param allRows the whole tab, read the first time a search is made.
     *   Null until then, because the ordinary card scrolls a page at a time
     *   and has no reason to hold ten thousand rows.
     * @param loadingAll whether [allRows] is on its way.
     */
    data class Tracks(
        val artist: UnreleasedArtist,
        val trackerName: String,
        val tabs: List<UnreleasedTab>,
        val selected: UnreleasedTab,
        val rows: List<UnreleasedTrack>,
        val loadingMore: Boolean = false,
        val hasMore: Boolean = false,
        val tabNames: Map<String, String> = emptyMap(),
        val query: String = "",
        val allRows: List<UnreleasedTrack>? = null,
        val loadingAll: Boolean = false,
    ) : UnreleasedArtistState {
        /**
         * The rows the card draws.
         *
         * With no query this is the pages read so far. With one, it is the
         * whole tab once it has arrived — a search that only looked at the
         * first page would say "no tracks" about a sheet whose matching row
         * is ten thousand rows in.
         */
        val visibleRows: List<UnreleasedTrack>
            get() {
                if (query.isBlank()) return rows
                val pool = allRows ?: rows
                return pool.filter { it.matches(query) }
            }

        /** The artist's credit for playback. */
        val artistName: String get() = UnreleasedDirectory.displayName(artist.name)
    }

    /** The artist has no tracker, or it could not be read. */
    data class Error(val message: String) : UnreleasedArtistState
}
