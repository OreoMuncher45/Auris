package com.music.bitchord.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.music.bitchord.data.model.SearchFilter
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.unreleased.UnreleasedArtist
import com.music.bitchord.data.unreleased.UnreleasedArtistState
import com.music.bitchord.data.unreleased.UnreleasedDirectory
import com.music.bitchord.data.unreleased.UnreleasedSearchState
import com.music.bitchord.data.unreleased.UnreleasedTab
import com.music.bitchord.data.unreleased.UnreleasedTrack
import com.music.bitchord.data.unreleased.UnreleasedTrackSearch
import com.music.bitchord.data.unreleased.UnreleasedTracker
import com.music.bitchord.data.unreleased.toSong
import com.music.bitchord.ui.components.contextClick
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * The desktop's Unreleased section: the search's track and artist answers, and
 * the tracker card an artist row opens.
 *
 * The phone holds the same two pieces of state in its view model. They live
 * together here because they move together — a search's artist row opens the
 * card, and the card's rows play through the same mapping the search's rows
 * do. Nothing is fetched until the listener asks for it, and the setting that
 * hides the filter is the only gate on any of it.
 */
internal class DesktopUnreleasedController(private val scope: CoroutineScope) {

    /** What the search page's Unreleased section is showing. */
    var search by mutableStateOf<UnreleasedSearchState>(UnreleasedSearchState.Idle)
        private set

    /** The artist whose tracker is open, if one is. */
    var artist by mutableStateOf<UnreleasedArtistState>(UnreleasedArtistState.Idle)
        private set

    private var searchJob: Job? = null
    private var searchGeneration = 0
    private var artistJob: Job? = null

    /** Answers [query] from the directory and, for a track title, from the trackers. */
    fun search(query: String) {
        val term = query.trim()
        searchJob?.cancel()
        if (term.isEmpty()) {
            search = UnreleasedSearchState.Idle
            return
        }
        val generation = ++searchGeneration
        searchJob = scope.launch {
            search = UnreleasedSearchState.Loading
            val all = UnreleasedDirectory.artists().getOrElse { failure ->
                if (generation == searchGeneration) {
                    search = UnreleasedSearchState.Error(failure.message ?: "Search failed")
                }
                return@launch
            }
            if (!isActive || generation != searchGeneration) return@launch
            val named = UnreleasedDirectory.search(all, term)
            if (!UnreleasedTrackSearch.readsTracks(named, term)) {
                search = if (named.isEmpty()) {
                    UnreleasedSearchState.Error(DesktopStrings["unreleased_no_artist", "No artist matches that search."])
                } else {
                    UnreleasedSearchState.Results(artists = named)
                }
                return@launch
            }
            // The artists are already in hand; the track half lands behind them.
            search = UnreleasedSearchState.Results(artists = named, searchingTracks = true)
            // A pause before the expensive half, so a half-typed title costs no sheet.
            delay(TRACK_SEARCH_DEBOUNCE_MS)
            if (!isActive || generation != searchGeneration) return@launch
            val rows = DesktopSearchClient.search(term, SearchFilter.SONGS).getOrNull().orEmpty()
            val inferred = UnreleasedTrackSearch.artistNames(rows)
                .mapNotNull { name -> UnreleasedDirectory.match(all, name) }
            if (!isActive || generation != searchGeneration) return@launch
            val artists = (named + inferred).distinctBy { it.trackerId }
            val hits = UnreleasedTrackSearch.hits(
                artists = artists,
                term = term,
                isActive = { generation == searchGeneration },
                onError = { artist, failure ->
                    DesktopTrackLog.log("unreleased: search in ${artist.name} failed: ${failure.message}")
                },
            )
            if (!isActive || generation != searchGeneration) return@launch
            search = if (artists.isEmpty() && hits.isEmpty()) {
                UnreleasedSearchState.Error(
                    DesktopStrings["unreleased_no_match", "No unreleased track or artist matches that search."],
                )
            } else {
                UnreleasedSearchState.Results(artists = artists, tracks = hits)
            }
        }
    }

    /** Opens [artist]'s tracker at its unreleased tab. */
    fun open(artist: UnreleasedArtist) {
        artistJob?.cancel()
        artistJob = scope.launch {
            this@DesktopUnreleasedController.artist = UnreleasedArtistState.Loading
            val meta = UnreleasedTracker.meta(artist.trackerId).getOrElse { failure ->
                this@DesktopUnreleasedController.artist =
                    UnreleasedArtistState.Error(failure.message ?: "The tracker could not be read")
                return@launch
            }
            val tab = meta.unreleasedTab
            if (tab == null) {
                this@DesktopUnreleasedController.artist = UnreleasedArtistState.Error(
                    DesktopStrings["unreleased_no_tab", "This tracker has no tabs to read."],
                )
                return@launch
            }
            readTab(artist, meta.name, meta.tabs, tab, offset = 0)
        }
    }

    /** The tracker's own tabs, along the top of the card. */
    fun selectTab(tab: UnreleasedTab) {
        val current = artist as? UnreleasedArtistState.Tracks ?: return
        artist = current.copy(
            selected = tab,
            rows = emptyList(),
            loadingMore = true,
            // A search belongs to the tab it was made in.
            query = "",
            allRows = null,
            loadingAll = false,
        )
        artistJob?.cancel()
        artistJob = scope.launch {
            readTab(current.artist, current.trackerName, current.tabs, tab, offset = 0)
        }
    }

    /** The next page, while browsing rather than searching. */
    fun loadMore() {
        val current = artist as? UnreleasedArtistState.Tracks ?: return
        if (current.loadingMore || !current.hasMore) return
        artist = current.copy(loadingMore = true)
        artistJob?.cancel()
        artistJob = scope.launch {
            readTab(
                current.artist,
                current.trackerName,
                current.tabs,
                current.selected,
                offset = current.rows.size,
            )
        }
    }

    /**
     * The card's own search field. The first non-blank query reads the whole
     * tab, because the row wanted may be thousands of rows past the page on
     * screen; until it arrives the loaded pages are filtered.
     */
    fun queryTab(query: String) {
        val current = artist as? UnreleasedArtistState.Tracks ?: return
        val loading = current.allRows == null && current.loadingAll
        artist = current.copy(
            query = query,
            loadingAll = loading || (query.isNotBlank() && current.allRows == null),
        )
        if (query.isBlank() || current.allRows != null || current.loadingAll) return
        val tab = current.selected
        val owner = current.artist
        scope.launch {
            val answer = UnreleasedTracker.allTracks(owner.trackerId, tab.gid)
            if (!isActive) return@launch
            val still = artist as? UnreleasedArtistState.Tracks ?: return@launch
            if (still.selected != tab || still.artist.trackerId != owner.trackerId) return@launch
            answer.fold(
                onSuccess = { rows -> artist = still.copy(allRows = rows, loadingAll = false) },
                onFailure = { failure ->
                    artist = still.copy(loadingAll = false)
                    DesktopTrackLog.log("unreleased: whole tab of ${tab.slug} failed: ${failure.message}")
                },
            )
        }
    }

    /** Closes the tracker card. */
    fun close() {
        artistJob?.cancel()
        artist = UnreleasedArtistState.Idle
    }

    /** The setting went off: the card goes with the filter. */
    fun clear() {
        searchJob?.cancel()
        search = UnreleasedSearchState.Idle
        close()
    }

    /** One page of one tab, appended to whatever of it is already read. */
    private suspend fun readTab(
        owner: UnreleasedArtist,
        trackerName: String,
        tabs: List<UnreleasedTab>,
        tab: UnreleasedTab,
        offset: Int,
    ) {
        val page = UnreleasedTracker.tab(owner.trackerId, tab.gid, limit = PAGE_SIZE, offset = offset)
        val current = artist as? UnreleasedArtistState.Tracks
        // Another tab or another artist replaced this one while the page was on its way.
        if (offset > 0 && (current == null || current.selected != tab)) return
        page.fold(
            onSuccess = { answer ->
                artist = UnreleasedArtistState.Tracks(
                    artist = owner,
                    trackerName = trackerName,
                    tabs = tabs,
                    selected = tab,
                    rows = (current?.rows.orEmpty()) + answer.tracks,
                    loadingMore = false,
                    hasMore = answer.tracks.size >= PAGE_SIZE,
                    tabNames = answer.tabNames,
                )
            },
            onFailure = { failure ->
                if (failure is CancellationException) throw failure
                artist = if (current != null) {
                    current.copy(loadingMore = false)
                } else {
                    UnreleasedArtistState.Error(failure.message ?: "The tracker could not be read")
                }
            },
        )
    }

    private companion object {
        const val PAGE_SIZE = 50
        const val TRACK_SEARCH_DEBOUNCE_MS = 400L
    }
}

/**
 * The artist's unreleased tracks, as a desktop card.
 *
 * A row whose tracker link names audio plays through the ordinary queue; a
 * row whose links are an article or a picture keeps its "Open link". The card
 * has its own search because a tab can hold ten thousand rows.
 */
@Composable
internal fun DesktopUnreleasedTracksDialog(
    state: UnreleasedArtistState,
    onSelectTab: (UnreleasedTab) -> Unit,
    onLoadMore: () -> Unit,
    onQueryChange: (String) -> Unit,
    onPlayTracks: (List<Song>, Int) -> Unit,
    /** Right-clicking a track opens the same menu any other song's does. */
    onTrackLongPress: (Song) -> Unit,
    onDismiss: () -> Unit,
) {
    DesktopDialogPanel(onDismiss = onDismiss, maxWidth = 720) {
        when (state) {
            UnreleasedArtistState.Idle -> Unit
            UnreleasedArtistState.Loading -> Box(
                Modifier.fillMaxWidth().heightIn(min = 200.dp),
                contentAlignment = Alignment.Center,
            ) { CircularProgressIndicator() }
            is UnreleasedArtistState.Error -> {
                DesktopUnreleasedHeader(
                    title = DesktopStrings["unreleased_tracks", "Unreleased tracks"],
                    subtitle = null,
                    onDismiss = onDismiss,
                )
                Text(
                    state.message,
                    modifier = Modifier.padding(24.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color.White,
                )
            }
            is UnreleasedArtistState.Tracks -> {
                DesktopUnreleasedHeader(
                    title = UnreleasedDirectory.displayName(state.artist.name),
                    subtitle = state.trackerName,
                    onDismiss = onDismiss,
                )
                if (state.tabs.size > 1) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 20.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        state.tabs.forEach { tab ->
                            val selected = tab.slug == state.selected.slug
                            Box(
                                Modifier
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(if (selected) Color.White else Color.White.copy(alpha = 0.10f))
                                    .desktopRowClickable { onSelectTab(tab) }
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                            ) {
                                Text(
                                    state.tabNames[tab.slug]
                                        ?: tab.slug.replace('_', ' ').replaceFirstChar { it.uppercase() },
                                    style = MaterialTheme.typography.labelLarge,
                                    color = if (selected) Color.Black else Color.White,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }
                DesktopSearchField(
                    query = state.query,
                    onQueryChange = onQueryChange,
                    onSearch = {},
                    placeholder = DesktopStrings["unreleased_search_tracks_hint", "Search this tab's tracks"],
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
                )
                val rows = state.visibleRows
                val playable = rows.mapNotNull { track ->
                    track.toSong(
                        artist = state.artistName,
                        tracker = state.trackerName,
                        trackerId = state.artist.trackerId,
                    )?.let { song -> track to song }
                }
                if (rows.isEmpty() && !state.loadingMore && !state.loadingAll) {
                    Text(
                        DesktopStrings[
                            if (state.query.isBlank()) "unreleased_no_tracks" else "unreleased_no_track_match",
                            "No track matches that search.",
                        ],
                        modifier = Modifier.padding(24.dp),
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color.White,
                    )
                    return@DesktopDialogPanel
                }
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 460.dp)) {
                    itemsIndexed(rows, key = { index, row -> "$index:${row.title}" }) { index, track ->
                        val playIndex = playable.indexOfFirst { it.first === track }
                        val song = playable.getOrNull(playIndex)?.second
                        DesktopUnreleasedTrackRow(
                            track = track,
                            onPlay = playIndex.takeIf { it >= 0 }?.let { at ->
                                { onPlayTracks(playable.map { it.second }, at) }
                            },
                            onLongPress = song?.let { held -> { onTrackLongPress(held) } },
                        )
                        if (index < rows.lastIndex) {
                            HorizontalDivider(
                                modifier = Modifier.padding(start = 20.dp),
                                thickness = 0.5.dp,
                                color = Color.White.copy(alpha = 0.12f),
                            )
                        }
                    }
                    if (state.loadingAll && state.query.isNotBlank()) {
                        item(key = "unreleased:loading-all") {
                            Row(
                                Modifier.fillMaxWidth().padding(vertical = 12.dp),
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                                Spacer(Modifier.width(10.dp))
                                Text(
                                    DesktopStrings["unreleased_reading_tab", "Reading the whole tab…"],
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Color.White.copy(alpha = 0.7f),
                                )
                            }
                        }
                    }
                    // Paging belongs to browsing; a search already read the whole tab.
                    if (state.query.isBlank()) {
                        if (state.loadingMore) {
                            item(key = "unreleased:loading-more") {
                                Box(
                                    Modifier.fillMaxWidth().padding(vertical = 18.dp),
                                    contentAlignment = Alignment.Center,
                                ) { CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp) }
                            }
                        } else if (state.hasMore) {
                            item(key = "unreleased:more") {
                                Box(
                                    Modifier.fillMaxWidth().padding(vertical = 12.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    TextButton(onClick = onLoadMore) {
                                        Text(DesktopStrings["unreleased_load_more", "Load more"])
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

/** Whose tracks these are, and the way out. */
@Composable
private fun DesktopUnreleasedHeader(title: String, subtitle: String?, onDismiss: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 12.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                title,
                style = MaterialTheme.typography.titleLarge,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.White.copy(alpha = 0.65f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        IconButton(onClick = onDismiss) {
            Icon(Icons.Rounded.Close, contentDescription = DesktopStrings["close", "Close"], tint = Color.White)
        }
    }
}

/** One tracker row: what the sheet says, and the file behind it when there is one. */
@Composable
private fun DesktopUnreleasedTrackRow(
    track: UnreleasedTrack,
    onPlay: (() -> Unit)?,
    onLongPress: (() -> Unit)? = null,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .let { row -> if (onPlay != null) row.desktopRowClickable(onClick = onPlay) else row }
            .contextClick(onLongPress)
            .padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.Top,
    ) {
        if (!track.eraCover.isNullOrBlank()) {
            DesktopArtwork(
                track.eraCover,
                modifier = Modifier.size(46.dp).clip(RoundedCornerShape(8.dp)),
            )
            Spacer(Modifier.width(12.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(
                track.title,
                style = MaterialTheme.typography.titleSmall,
                color = Color.White,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (track.credits.isNotEmpty()) {
                Text(
                    track.credits.joinToString(" "),
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.White.copy(alpha = 0.7f),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            val facts = listOfNotNull(
                track.era,
                track.leakDate,
                track.length?.takeIf { it.isNotBlank() && it != "N/A" && it != "?:??" },
                track.availableLength,
                track.quality,
            ).filter { it.isNotBlank() }
            if (facts.isNotEmpty()) {
                Text(
                    facts.joinToString(" · "),
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White.copy(alpha = 0.6f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            val notes = track.notes
            if (!notes.isNullOrBlank()) {
                Text(
                    notes,
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.White.copy(alpha = 0.65f),
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
            if (track.links.isNotEmpty()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { DesktopExternalLinks.open(track.links.first()) }) {
                        Icon(Icons.Rounded.OpenInNew, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(DesktopStrings["unreleased_open_link", "Open link"])
                    }
                    track.links.drop(1).forEach { link ->
                        TextButton(onClick = { DesktopExternalLinks.open(link) }) {
                            Text(
                                link.substringAfter("://").substringBefore('/').removePrefix("www."),
                                style = MaterialTheme.typography.labelSmall,
                            )
                        }
                    }
                }
            }
        }
        if (onPlay != null) {
            IconButton(onClick = onPlay) {
                Icon(
                    Icons.Rounded.PlayArrow,
                    contentDescription = DesktopStrings["play", "Play"],
                    tint = Color.White,
                )
            }
        }
    }
}
