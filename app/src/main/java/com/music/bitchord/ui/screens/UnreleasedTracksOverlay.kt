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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.music.bitchord.R
import com.music.bitchord.data.unreleased.UnreleasedArtistState
import com.music.bitchord.data.unreleased.UnreleasedTab
import com.music.bitchord.data.unreleased.UnreleasedTrack
import com.music.bitchord.ui.components.MessageState
import com.music.bitchord.ui.components.PAGE_GUTTER
import com.music.bitchord.ui.components.SCRIM_COLOR
import com.music.bitchord.ui.components.menu.HostedDialog
import com.music.bitchord.ui.components.menu.LocalDialogHost
import com.music.bitchord.ui.components.menu.LocalInDialogHost
import com.music.bitchord.ui.components.menu.LocalMenuInteractive

/**
 * The artist's unreleased tracks, over the page that asked for them.
 *
 * A tracker is a sheet of rows, not a list of songs: a track here has a
 * title, some credits, a date, a length, a quality note and a link to a
 * file hosted somewhere else. There is nothing to play — the audio is not
 * in the tracker, and the app does not pull it down — so a link is opened
 * outside, where the file is.
 *
 * Drawn through the root's dialog host, so it sits over everything else
 * the app is showing, the player included.
 */
@Composable
fun UnreleasedTracksOverlay(
    state: UnreleasedArtistState,
    onSelectTab: (UnreleasedTab) -> Unit,
    onLoadMore: () -> Unit,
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
    onOpenLink: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    Column(Modifier.fillMaxSize()) {
        UnreleasedTracksHeader(
            title = state.artist.name,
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
        if (state.rows.isEmpty() && !state.loadingMore) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                MessageState(stringResource(R.string.unreleased_no_tracks))
            }
            return@Column
        }
        LazyColumn(Modifier.weight(1f)) {
            itemsIndexed(state.rows, key = { index, row -> "$index:${row.title}" }) { index, track ->
                UnreleasedTrackRow(track = track, onOpenLink = onOpenLink)
                if (index < state.rows.lastIndex) {
                    HorizontalDivider(
                        modifier = Modifier.padding(start = PAGE_GUTTER),
                        thickness = 0.5.dp,
                        color = MaterialTheme.colorScheme.outline,
                    )
                }
            }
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
 * Everything the sheet says about it, and nothing it does not: a row with
 * no link is still a row, because a track that exists but has no file out
 * is exactly what an unreleased catalogue is made of.
 */
@Composable
private fun UnreleasedTrackRow(
    track: UnreleasedTrack,
    onOpenLink: (String) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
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
    }
}

/** The host a link is on: "pixeldrain.com", "pillows.su". */
private fun hostOf(url: String): String =
    url.substringAfter("://").substringBefore('/').removePrefix("www.")
