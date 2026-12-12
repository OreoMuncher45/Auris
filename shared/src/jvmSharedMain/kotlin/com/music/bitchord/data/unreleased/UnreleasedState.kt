package com.music.bitchord.data.unreleased

/**
 * What the search screen's Unreleased section is showing.
 *
 * The section answers from the directory of trackers: the artists who have
 * one, matched against what was typed. Opening one of them is a different
 * thing entirely — see [UnreleasedArtistState].
 */
sealed interface UnreleasedSearchState {
    /** Nothing asked for yet. */
    data object Idle : UnreleasedSearchState

    /** The directory is being fetched or the names are being matched. */
    data object Loading : UnreleasedSearchState

    /** The artists whose tracker could be opened. */
    data class Artists(val rows: List<UnreleasedArtist>) : UnreleasedSearchState

    /** The section could not answer. */
    data class Error(val message: String) : UnreleasedSearchState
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
    ) : UnreleasedArtistState

    /** The artist has no tracker, or it could not be read. */
    data class Error(val message: String) : UnreleasedArtistState
}
