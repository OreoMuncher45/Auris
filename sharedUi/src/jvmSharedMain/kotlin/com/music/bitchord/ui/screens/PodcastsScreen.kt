package com.music.bitchord.ui.screens

import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.music.bitchord.data.model.HomeShelf
import com.music.bitchord.data.model.ShelfItem
import com.music.bitchord.data.model.UiState
import com.music.bitchord.sharedui.resources.Res
import com.music.bitchord.sharedui.resources.podcasts
import com.music.bitchord.sharedui.resources.podcasts_empty
import com.music.bitchord.sharedui.resources.retry
import com.music.bitchord.sharedui.resources.search_podcasts
import com.music.bitchord.sharedui.resources.search_results
import com.music.bitchord.sharedui.resources.your_shows
import com.music.bitchord.ui.components.MessageState
import com.music.bitchord.ui.components.PAGE_GUTTER
import com.music.bitchord.ui.motion.motionReveal
import com.music.bitchord.ui.components.PillTextField
import com.music.bitchord.ui.components.PullToRefresh
import com.music.bitchord.ui.components.ShimmerBox
import org.jetbrains.compose.resources.stringResource

/**
 * The podcast shows the account follows.
 *
 * A show is not a playlist and not an album — it is a thing you subscribe to,
 * with episodes under it. YouTube Music keeps those in a feed of their own,
 * and this page reads that feed: the covers, the names, and nothing else. An
 * episode lives on the show's own page, where the show names itself at the
 * top and the episodes hang off it.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PodcastsScreen(
    state: UiState<List<ShelfItem>>,
    listState: LazyListState,
    onShowClick: (ShelfItem) -> Unit,
    onRetry: () -> Unit,
    refreshing: Boolean,
    onRefresh: () -> Unit,
    pullState: PullToRefreshState,
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
    /** The big "Podcasts" heading; the desktop's pages carry none. */
    showTitle: Boolean = true,
    /** Discoverable shelves (recommended + categories), rendered like the home feed. */
    sections: UiState<List<HomeShelf>> = UiState.Success(emptyList()),
    /** Podcasts-page search bar (the main search covers songs; this one covers podcasts). */
    searchQuery: String = "",
    onSearchQueryChange: (String) -> Unit = {},
    searchResults: UiState<List<ShelfItem>> = UiState.Success(emptyList()),
    /** "Continue where you left off" — recently played shows. */
    continueShelf: HomeShelf? = null,
    /** Starred shows. */
    likedShelf: HomeShelf? = null,
    /** Episodes put aside ("Episodes for later"). */
    laterShelf: HomeShelf? = null,
    /**
     * Held on a card of one of the listener's own shelves.
     *
     * The rows are the caller's: an episode can be taken off "Continue
     * listening" or out of "Episodes for later", and what that means is
     * podcast business, not this screen's.
     */
    onOwnShelfItemLongPress: ((ShelfItem) -> Unit)? = null,
    /**
     * The arrow at the end of the "Continue listening" heading.
     *
     * The shelf shows what fits on a screen; this opens the set behind it,
     * the way the arrow at the end of Quick Picks' heading opens that one.
     */
    onOpenContinueListening: (() -> Unit)? = null,
) {
    PullToRefresh(
        refreshing = refreshing,
        onRefresh = onRefresh,
        state = pullState,
        modifier = modifier,
    ) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val columns = podcastColumns(maxWidth)
            LazyColumn(
                state = listState,
                contentPadding = contentPadding,
                modifier = Modifier.fillMaxSize(),
            ) {
                if (showTitle) {
                    item {
                        Text(
                            text = stringResource(Res.string.podcasts),
                            style = MaterialTheme.typography.displayLarge,
                            color = MaterialTheme.colorScheme.onBackground,
                            modifier = Modifier.padding(
                                start = PAGE_GUTTER,
                                end = PAGE_GUTTER,
                                top = 8.dp,
                                bottom = 14.dp,
                            ),
                        )
                    }
                }
                // A second search bar, scoped to podcasts — the global search
                // has no podcast category, so this is where podcast search lives.
                item {
                    PillTextField(
                        value = searchQuery,
                        onValueChange = onSearchQueryChange,
                        placeholder = stringResource(Res.string.search_podcasts),
                        modifier = Modifier
                            .padding(horizontal = PAGE_GUTTER)
                            .padding(bottom = 10.dp),
                    )
                }
                if (searchQuery.isNotBlank()) {
                    // Search results replace the shelves while a query is active.
                    when (val r = searchResults) {
                        UiState.Loading -> item { PodcastSkeletonRows(columns) }
                        is UiState.Error -> item {
                            MessageState(
                                r.message,
                                actionLabel = stringResource(Res.string.retry),
                                onAction = { onSearchQueryChange(searchQuery) },
                            )
                        }
                        is UiState.Success -> {
                            val hits = r.data.distinctBy { it.browseId ?: it.title }
                            if (hits.isEmpty()) {
                                item { MessageState(stringResource(Res.string.podcasts_empty)) }
                            } else {
                                item { SectionHeader(stringResource(Res.string.search_results)) }
                                val rows = hits.chunked(columns)
                                items(
                                    rows,
                                    key = { row -> row.first().browseId ?: row.first().title },
                                ) { row ->
                                    PodcastShowRow(
                                        row = row,
                                        columns = columns,
                                        onShowClick = onShowClick,
                                    )
                                }
                            }
                        }
                    }
                } else {
                // The user's own shelves first: Continue, Liked podcasts,
                // Episodes for later — then the discoverable categories.
                listOfNotNull(continueShelf, likedShelf, laterShelf).forEach { shelf ->
                    item(key = "own:${shelf.title}") {
                        val isContinue = shelf === continueShelf
                        Shelf(
                            shelf = shelf,
                            onItemClick = onShowClick,
                            onItemLongPress = onOwnShelfItemLongPress?.let { { item -> it(item) } },
                            // Only the shelf that stands for a whole list of
                            // the listener's own gets the arrow; the other two
                            // are short enough to read on the page.
                            onHeaderNavigate = if (isContinue) onOpenContinueListening else null,
                        )
                    }
                }
                // Discoverable shelves first — recommended podcasts and one
                // shelf per category — laid out exactly like the home feed.
                if (sections is UiState.Success && sections.data.isNotEmpty()) {
                    itemsIndexed(sections.data, key = { _, shelf -> "section:${shelf.title}" }) { index, shelf ->
                        Box(Modifier.motionReveal(key = shelf.title, index = index)) {
                            Shelf(shelf = shelf, onItemClick = onShowClick)
                        }
                    }
                }
                when (state) {
                    UiState.Loading -> item { PodcastSkeletonRows(columns) }
                    is UiState.Error -> item {
                        MessageState(
                            state.message,
                            actionLabel = stringResource(Res.string.retry),
                            onAction = onRetry,
                        )
                    }
                    is UiState.Success -> {
                        val shows = state.data.distinctBy { it.browseId ?: it.title }
                        if (shows.isEmpty()) {
                            if (sections !is UiState.Success || sections.data.isEmpty()) {
                                item {
                                    MessageState(stringResource(Res.string.podcasts_empty))
                                }
                            }
                        } else {
                            item {
                                SectionHeader(stringResource(Res.string.your_shows))
                            }
                            val rows = shows.chunked(columns)
                            itemsIndexed(
                                rows,
                                key = { _, row -> row.first().browseId ?: row.first().title },
                            ) { index, row ->
                                Box(
                                    Modifier.motionReveal(
                                        key = row.first().browseId ?: row.first().title,
                                        index = index,
                                    ),
                                ) {
                                    PodcastShowRow(
                                        row = row,
                                        columns = columns,
                                        onShowClick = onShowClick,
                                    )
                                }
                            }
                        }
                    }
                }
                } // end else (no active search query)
            }
        }
    }
}

@Composable
private fun PodcastShowRow(
    row: List<ShelfItem>,
    columns: Int,
    onShowClick: (ShelfItem) -> Unit,
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(PODCAST_SPACING),
        modifier = Modifier
            .padding(horizontal = PAGE_GUTTER)
            .padding(bottom = PODCAST_SPACING),
    ) {
        row.forEach { item ->
            ShelfCard(
                item = item,
                onClick = { onShowClick(item) },
                modifier = Modifier.weight(1f),
            )
        }
        // A short last row keeps its cards the same width as the rows above
        // it rather than stretching them to fill the gap.
        repeat(columns - row.size) {
            Spacer(Modifier.weight(1f))
        }
    }
}

@Composable
private fun PodcastSkeletonRows(columns: Int) {
    Column(Modifier.padding(horizontal = PAGE_GUTTER)) {
        repeat(4) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(PODCAST_SPACING),
                modifier = Modifier.padding(bottom = PODCAST_SPACING),
            ) {
                repeat(columns) {
                    ShimmerBox(
                        Modifier
                            .weight(1f)
                            .aspectRatio(1f),
                    )
                }
            }
        }
    }
}

private fun podcastColumns(available: Dp): Int {
    val row = available - PAGE_GUTTER * 2
    return ((row + PODCAST_SPACING) / (PODCAST_MIN_CARD_WIDTH + PODCAST_SPACING))
        .toInt()
        .coerceIn(2, PODCAST_MAX_COLUMNS)
}

private val PODCAST_SPACING = 12.dp
private val PODCAST_MIN_CARD_WIDTH = 150.dp
private const val PODCAST_MAX_COLUMNS = 4
