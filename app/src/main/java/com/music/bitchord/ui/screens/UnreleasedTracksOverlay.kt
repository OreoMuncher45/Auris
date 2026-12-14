package com.music.bitchord.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.music.bitchord.R
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.unreleased.UnreleasedArtistState
import com.music.bitchord.data.unreleased.UnreleasedDirectory
import com.music.bitchord.data.unreleased.UnreleasedTab
import com.music.bitchord.data.unreleased.UnreleasedTrack
import com.music.bitchord.data.unreleased.toSong
import com.music.bitchord.ui.components.MessageState
import com.music.bitchord.ui.components.PAGE_GUTTER
import com.music.bitchord.ui.components.longPressMenuClickable
import com.music.bitchord.ui.components.SCRIM_COLOR
import com.music.bitchord.ui.components.menu.HostedDialog
import com.music.bitchord.ui.components.menu.LocalDialogHost
import com.music.bitchord.ui.components.menu.LocalInDialogHost
import com.music.bitchord.ui.components.menu.LocalMenuInteractive

/**
 * The artist's unreleased tracks, over the page that asked for them.
 *
 * A tracker is a sheet of rows, not a list of songs: a track here has a
 * title, some credits, a date, a length, a quality note and a link to a file
 * hosted somewhere else. Most rows link to pillows.su, whose file URL the app
 * can hand to the player, so those rows play here exactly like any other
 * queue row — same player, same queue, same cache. A row whose only links are
 * a news article or a picture has no audio behind it and stays a link.
 *
 * The card has its own search because the tab can hold ten thousand rows: the
 * first query reads the whole tab, and the rows are filtered as it arrives.
 *
 * Drawn through the root's dialog host, so it sits over everything else the
 * app is showing, the player included.
 */
@Composable
fun UnreleasedTracksOverlay(
    state: UnreleasedArtistState,
    onSelectTab: (UnreleasedTab) -> Unit,
    onLoadMore: () -> Unit,
    onQueryChange: (String) -> Unit,
    onPlayTracks: (List<Song>, Int) -> Unit,
    /** Holding a track opens the same menu any other song's hold opens. */
    onTrackLongPress: (Song) -> Unit,
    onOpenLink: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val host = LocalDialogHost.current
    if (host != null && !LocalInDialogHost.current) {
        HostedDialog { _ ->
            UnreleasedTracksCard(
                state = state,
                onSelectTab = onSelectTab,
                onLoadMore = onLoadMore,
                onQueryChange = onQueryChange,
                onPlayTracks = onPlayTracks,
                onTrackLongPress = onTrackLongPress,
                onOpenLink = onOpenLink,
                onDismiss = onDismiss,
            )
        }
        return
    }
    UnreleasedTracksCard(
        state = state,
        onSelectTab = onSelectTab,
        onLoadMore = onLoadMore,
        onQueryChange = onQueryChange,
        onPlayTracks = onPlayTracks,
        onTrackLongPress = onTrackLongPress,
        onOpenLink = onOpenLink,
        onDismiss = onDismiss,
    )
}

/** The card itself: a scrim, a sheet of tracks, and the way out of both. */
@Composable
private fun UnreleasedTracksCard(
    state: UnreleasedArtistState,
    onSelectTab: (UnreleasedTab) -> Unit,
    onLoadMore: () -> Unit,
    onQueryChange: (String) -> Unit,
    onPlayTracks: (List<Song>, Int) -> Unit,
    onTrackLongPress: (Song) -> Unit,
    onOpenLink: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    // Nothing answers while the card is on its way out, or while another
    // dialog is over it.
    val interactive = LocalMenuInteractive.current
    BackHandler(enabled = interactive) { onDismiss() }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(SCRIM_COLOR)
            .clickable(
                enabled = interactive,
                indication = null,
                interactionSource = remember { MutableInteractionSource() },
                onClick = onDismiss,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.92f)
                .padding(vertical = 20.dp)
                .clip(RoundedCornerShape(22.dp))
                .background(MaterialTheme.colorScheme.surface)
                // The tap that dismisses belongs to the scrim around the
                // card, not to the card itself.
                .clickable(
                    indication = null,
                    interactionSource = remember { MutableInteractionSource() },
                    onClick = {},
                ),
        ) {
            when (state) {
                UnreleasedArtistState.Idle -> Unit
                UnreleasedArtistState.Loading -> Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator()
                }
                is UnreleasedArtistState.Error -> Column {
                    UnreleasedTracksHeader(
                        title = stringResource(R.string.unreleased_tracks),
                        subtitle = null,
                        onDismiss = onDismiss,
                    )
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        MessageState(state.message)
                    }
                }
                is UnreleasedArtistState.Tracks -> UnreleasedTracksList(
                    state = state,
                    onSelectTab = onSelectTab,
                    onLoadMore = onLoadMore,
                    onQueryChange = onQueryChange,
                    onPlayTracks = onPlayTracks,
                    onTrackLongPress = onTrackLongPress,
                    onOpenLink = onOpenLink,
                    onDismiss = onDismiss,
                )
            }
        }
    }
}

/** The header: whose tracks these are, and the way out. */
@Composable
private fun UnreleasedTracksHeader(
    title: String,
    subtitle: String?,
    onDismiss: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = PAGE_GUTTER, end = 6.dp, top = 8.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        IconButton(onClick = onDismiss) {
            Icon(
                imageVector = Icons.Rounded.Close,
                contentDescription = stringResource(R.string.close),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** The tracks of one tab, with the tabs themselves along the top. */
@Composable
private fun UnreleasedTracksList(
    state: UnreleasedArtistState.Tracks,
    onSelectTab: (UnreleasedTab) -> Unit,
    onLoadMore: () -> Unit,
    onQueryChange: (String) -> Unit,
    onPlayTracks: (List<Song>, Int) -> Unit,
    onTrackLongPress: (Song) -> Unit,
    onOpenLink: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    Column(Modifier.fillMaxSize()) {
        UnreleasedTracksHeader(
            title = UnreleasedDirectory.displayName(state.artist.name),
            subtitle = state.trackerName,
            onDismiss = onDismiss,
        )
        if (state.tabs.size > 1) {
            UnreleasedTabRow(
                tabs = state.tabs,
                selected = state.selected,
                tabNames = state.tabNames,
                onSelect = onSelectTab,
            )
        }
        TextField(
            value = state.query,
            onValueChange = onQueryChange,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = PAGE_GUTTER, vertical = 4.dp),
            placeholder = {
                Text(
                    text = stringResource(R.string.unreleased_search_tracks_hint),
                    style = MaterialTheme.typography.bodySmall,
                )
            },
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            textStyle = MaterialTheme.typography.bodyMedium,
            shape = RoundedCornerShape(12.dp),
            colors = TextFieldDefaults.colors(
                focusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                unfocusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                focusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent,
                unfocusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent,
            ),
        )
        val rows = state.visibleRows
        // The playable rows, in the order the card draws them. A row without
        // audio is still a row; it just has nothing to start.
        val playable = rows.mapNotNull { track ->
            track.toSong(
                artist = state.artistName,
                tracker = state.trackerName,
                trackerId = state.artist.trackerId,
            )?.let { song -> track to song }
        }
        if (rows.isEmpty() && !state.loadingMore && !state.loadingAll) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                MessageState(
                    stringResource(
                        if (state.query.isBlank()) {
                            R.string.unreleased_no_tracks
                        } else {
                            R.string.unreleased_no_track_match
                        },
                    ),
                )
            }
            return@Column
        }
        LazyColumn(Modifier.weight(1f)) {
            itemsIndexed(
                rows,
                key = { index, row -> "$index:${row.title}" },
            ) { index, track ->
                val playIndex = playable.indexOfFirst { it.first === track }
                val song = playable.getOrNull(playIndex)?.second
                UnreleasedTrackRow(
                    track = track,
                    onPlay = playIndex.takeIf { it >= 0 }?.let { at ->
                        { onPlayTracks(playable.map { it.second }, at) }
                    },
                    onLongPress = song?.let { held -> { onTrackLongPress(held) } },
                    onOpenLink = onOpenLink,
                )
                if (index < rows.lastIndex) {
                    HorizontalDivider(
                        modifier = Modifier.padding(start = PAGE_GUTTER),
                        thickness = 0.5.dp,
                        color = MaterialTheme.colorScheme.outline,
                    )
                }
            }
            if (state.loadingAll && state.query.isNotBlank()) {
                item(key = "unreleased:loading-all") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 12.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(10.dp))
                        Text(
                            text = stringResource(R.string.unreleased_reading_tab),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            // Paging belongs to browsing. A search has already read the whole
            // tab, and "Load more" under a filtered list would add rows the
            // filter had not seen.
            if (state.query.isBlank()) {
                if (state.loadingMore) {
                    item(key = "unreleased:loading-more") {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 18.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.dp)
                        }
                    }
                } else if (state.hasMore) {
                    // The next page is asked for when the end of the list is
                    // reached, the way the search results ask for theirs.
                    item(key = "unreleased:more") {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 18.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            TextButton(onClick = onLoadMore) {
                                Text(stringResource(R.string.unreleased_load_more))
                            }
                        }
                    }
                }
            }
        }
    }
}

/** The tracker's tabs, as pills. */
@Composable
private fun UnreleasedTabRow(
    tabs: List<UnreleasedTab>,
    selected: UnreleasedTab,
    tabNames: Map<String, String>,
    onSelect: (UnreleasedTab) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = PAGE_GUTTER, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        tabs.forEach { tab ->
            val isSelected = tab.slug == selected.slug
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(12.dp))
                    .background(
                        if (isSelected) MaterialTheme.colorScheme.onBackground
                        else MaterialTheme.colorScheme.surfaceVariant,
                    )
                    .clickable { onSelect(tab) }
                    .padding(horizontal = 12.dp, vertical = 6.dp),
            ) {
                Text(
                    text = tabNames[tab.slug] ?: tab.slug.replace('_', ' ').replaceFirstChar { it.uppercase() },
                    style = MaterialTheme.typography.labelLarge,
                    color = if (isSelected) MaterialTheme.colorScheme.background
                    else MaterialTheme.colorScheme.onBackground,
                    maxLines = 1,
                )
            }
        }
    }
}

/**
 * One track of a tracker.
 *
 * Everything the sheet says about it, and nothing it does not: a row with no
 * link is still a row, because a track that exists but has no file out is
 * exactly what an unreleased catalogue is made of. [onPlay] is null when the
 * row's links are not audio, which is when the row is a reference rather than
 * a song.
 */
@Composable
private fun UnreleasedTrackRow(
    track: UnreleasedTrack,
    onPlay: (() -> Unit)?,
    onLongPress: (() -> Unit)? = null,
    onOpenLink: (String) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .let { row ->
                if (onPlay != null) {
                    row.longPressMenuClickable(onClick = onPlay, onLongClick = onLongPress)
                } else {
                    row
                }
            }
            .padding(horizontal = PAGE_GUTTER, vertical = 10.dp),
        verticalAlignment = Alignment.Top,
    ) {
        if (!track.eraCover.isNullOrBlank()) {
            AsyncImage(
                model = track.eraCover,
                contentDescription = null,
                modifier = Modifier
                    .size(46.dp)
                    .clip(RoundedCornerShape(8.dp)),
            )
            Spacer(Modifier.width(12.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(
                text = track.title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (track.credits.isNotEmpty()) {
                Text(
                    text = track.credits.joinToString(" "),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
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
                    text = facts.joinToString(" · "),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            val notes = track.notes
            if (!notes.isNullOrBlank()) {
                Text(
                    text = notes,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
            if (track.links.isNotEmpty()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { onOpenLink(track.links.first()) }) {
                        Icon(
                            imageVector = Icons.Rounded.OpenInNew,
                            contentDescription = null,
                            modifier = Modifier.size(15.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.unreleased_open_link))
                    }
                    // A tracker row can carry more than one link: the rest are
                    // named by the host they are on, which is the only thing
                    // that tells them apart.
                    track.links.drop(1).forEach { link ->
                        TextButton(onClick = { onOpenLink(link) }) {
                            Text(hostOf(link), style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }
        }
        if (onPlay != null) {
            IconButton(onClick = onPlay) {
                Icon(
                    imageVector = Icons.Rounded.PlayArrow,
                    contentDescription = stringResource(R.string.play),
                    tint = MaterialTheme.colorScheme.onSurface,
                )
            }
        }
    }
}

/** The host a link is on: "pixeldrain.com", "pillows.su". */
private fun hostOf(url: String): String =
    url.substringAfter("://").substringBefore('/').removePrefix("www.")
