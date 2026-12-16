package com.music.bitchord.ui.screens

import com.music.bitchord.sharedui.resources.*
import org.jetbrains.compose.resources.DrawableResource
import org.jetbrains.compose.resources.painterResource
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.unit.sp
import com.music.bitchord.ui.components.SearchField
import com.music.bitchord.ui.components.artworkDeparture
import com.music.bitchord.ui.components.rememberArtworkTap
import androidx.compose.foundation.background
import androidx.compose.foundation.Image
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import org.jetbrains.compose.resources.stringResource
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import com.music.bitchord.ui.components.ShelfRow
import com.music.bitchord.ui.components.longPressMenuClickable
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.grid.itemsIndexed
import com.music.bitchord.ui.components.LazyContent
import com.music.bitchord.ui.components.rememberShelfKeys
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.data.YtMusicRepository
import com.music.bitchord.data.model.HomeShelf
import com.music.bitchord.data.model.LibraryPage
import com.music.bitchord.data.model.ROW_ART_PX
import com.music.bitchord.data.model.artworkAt
import com.music.bitchord.data.model.ShelfItem
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.UiState
import com.music.bitchord.data.unreleased.UnreleasedSavedTrack
import com.music.bitchord.data.settings.LibrarySort
import com.music.bitchord.ui.AppUi
import coil3.compose.AsyncImage
import androidx.compose.ui.layout.ContentScale
import com.music.bitchord.data.settings.LibraryViewType
import com.music.bitchord.ui.icons.BitChordIcons
import com.music.bitchord.ui.components.LIBRARY_GRID_SPACING
import com.music.bitchord.ui.components.MessageState
import com.music.bitchord.ui.components.PAGE_GUTTER
import com.music.bitchord.ui.motion.GlidePillTabs
import com.music.bitchord.ui.motion.Reveal
import com.music.bitchord.ui.motion.MotionCrossfade
import com.music.bitchord.ui.components.PullToRefresh
import com.music.bitchord.ui.components.SHELF_CARD_WIDTH
import com.music.bitchord.ui.components.libraryGrid
import com.music.bitchord.ui.components.librarySkeleton

/**
 * The signed-in library: the saved collections, as shelves of cards.
 *
 * Deliberately only the collections. This page used to end with two runs of
 * track rows — "Liked Music" and "Songs" — which are two overlapping answers
 * to the same question and read as one list that couldn't make up its mind: a
 * track that stopped being liked didn't leave the page, it moved down it, into
 * a section most people had taken for more of the same. Liked Music is a
 * playlist, and it is reached the way every other playlist here is, by opening
 * its card.
 *
 * The liked list is still fetched — it is what the rest of the app reads a
 * track's rating off (see MainViewModel's `likeStatuses`); it just isn't a
 * second place to browse it.
 */
/**
 * The Library's segments.
 *
 * One bar, and what is under it is one kind of thing at a time: the playlists,
 * what is on this device, the artists, the albums. The page used to carry
 * all of them at once, each under its own heading, which read as one long
 * list that could not make up its mind — a release you were looking for was
 * three screens down, under a heading for something else.
 *
 * The playlists come first: they are what a signed-in listener came to this
 * page for, and the device's own folders are the fallback for everyone else.
 *
 * The Unreleased segment is the listener's own catalogue of tracker rows they
 * kept, and it is only there when the feature is on — a tab for something
 * empty is a tab that says nothing.
 */
enum class LibrarySegment {
    Playlists,
    Device,
    Artists,
    Albums,
    Unreleased,
}

/**
 * The signed-in library, one segment at a time.
 *
 * The Replay cards stay above the bar: they are the way into a feature
 * rather than a shelf of the account's own, and they are the one thing on
 * this page that is about the listener rather than about their library.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
    signedIn: Boolean,
    state: UiState<LibraryPage>,
    listState: LazyListState,
    onShelfItemClick: (ShelfItem) -> Unit,
    onShelfItemLongPress: (ShelfItem) -> Unit,
    onNewPlaylist: () -> Unit,
    /**
     * The listener's own folders — collections kept on this device and filled
     * from a track's menu. The bar's "+" tile makes one.
     */
    onNewFolder: () -> Unit = onNewPlaylist,
    /**
     * The folders themselves, as cards on the On Device shelf.
     */
    folders: List<ShelfItem> = emptyList(),

    /**
     * Playlists saved from a catalogue whose save lives in this app — Apple
     * Music and Spotify — under the Playlists shelf beside the account's own.
     * A save is not a download: these cards open the live release and are
     * never put on the On Device shelf.
     */
    savedPlaylists: List<ShelfItem> = emptyList(),

    /** As [savedPlaylists], for the Albums shelf. */
    savedAlbums: List<ShelfItem> = emptyList(),

    /**
     * A shelf's "Show all" — every shelf's row here stops at five cards (see
     * [LibraryGridShelf]), so this is the only way to reach whatever didn't
     * fit.
     */
    onShowAll: (HomeShelf) -> Unit,
    /**
     * The way in to Replay at the head of the page — the row of Replay cards,
     * their placeholders while the history is read, or nothing at all.
     */
    replay: @Composable () -> Unit,
    onSignIn: () -> Unit,
    onRetry: () -> Unit,
    refreshing: Boolean,
    onRefresh: () -> Unit,
    pullState: PullToRefreshState,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues,
    /**
     * The device's folders — downloads, local files, the remote libraries this
     * build supports — drawn as a list under the Replay cards. Built by the
     * app, since which of those exist is the platform's business.
     */
    links: List<LibraryLink>,
    /**
     * The "On device" shelf under that list: the releases kept on this device
     * whole. Left off the page entirely while there are none.
     */
    deviceItems: List<ShelfItem>,
    /**
     * Podcast shelves (Continue / Liked podcasts / Episodes for later) shown at
     * the top of the Library so podcasts live here too, not only on their tab.
     */
    podcastShelves: List<HomeShelf> = emptyList(),
    /** The big "Library" heading; the desktop's pages carry none. */
    showTitle: Boolean = true,
    /**
     * Which segment the page is on — Playlists, the device's own, Artists,
     * Albums — and who holds it.
     *
     * A caller that passes these keeps the segment across the page leaving
     * composition, which is what opening a playlist over it does. A caller
     * that does not gets the page's own, as it always was.
     */
    segment: LibrarySegment? = null,
    onSegmentChange: ((LibrarySegment) -> Unit)? = null,
    /**
     * Whether the Unreleased segment is offered at all.
     *
     * Off unless the listener turned the Unreleased feature on: the segment
     * holds the tracker rows they kept, and a tab for an empty catalogue says
     * nothing they did not already know.
     */
    showUnreleasedSegment: Boolean = false,
    /**
     * The listener's own unreleased catalogue: the tracker rows they kept,
     * newest first.
     */
    unreleasedTracks: List<UnreleasedSavedTrack> = emptyList(),
    /** A saved unreleased track was tapped: it plays as any other queue row. */
    onUnreleasedTrackClick: ((Song, Int) -> Unit)? = null,
    /** A saved unreleased track was held: the same menu any other song has. */
    onUnreleasedTrackLongPress: ((Song) -> Unit)? = null,
) {
    val pinnedPlaylists by AppUi.host.pinnedPlaylists.collectAsStateWithLifecycle()
    val onDevice = stringResource(Res.string.on_device)
    // Playlists, not the device's own shelf. This is what a signed-in
    // listener came to this page for, and it is what the page's own doc
    // says comes first — the segment used to open on the device's shelf
    // instead, which put a signed-in listener's own playlists one tap
    // away and the thing they came for two.
    //
    // The segment itself is the caller's, when the caller wants to hold it:
    // this page leaves composition entirely when a playlist is opened over
    // it, and `rememberSaveable` does not outlive that — coming back from a
    // playlist found the page on Playlists again, whatever segment it had
    // been left on.
    var localSegment by rememberSaveable { mutableStateOf(LibrarySegment.Playlists) }
    val currentSegment = segment ?: localSegment
    val setSegment: (LibrarySegment) -> Unit = onSegmentChange ?: { localSegment = it }
    // One query per segment: what was typed into Playlists is not what was
    // typed into Albums, and switching back to it should find the query still
    // there.
    // Not saved across a restart: a half-typed search is not worth restoring.
    val queries = remember { mutableStateMapOf<String, String>() }
    val query = queries[currentSegment.name].orEmpty()
    val setQuery: (String) -> Unit = { value -> queries[currentSegment.name] = value }

    PullToRefresh(
        refreshing = refreshing,
        onRefresh = onRefresh,
        state = pullState,
        modifier = modifier,
    ) {
        // The handoff: the skeleton fades as the shelves settle over it. The
        // two halves get their own list states: a LazyListState belongs to one
        // list, and both exist for the length of the crossfade.
        val skeletonState = remember { androidx.compose.foundation.lazy.LazyListState() }
        MotionCrossfade(
            targetState = state is UiState.Loading,
            modifier = Modifier.fillMaxSize(),
        ) { loading ->
        LazyColumn(
            state = if (loading) skeletonState else listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = contentPadding,
        ) {
            if (showTitle) {
                item(key = "title", contentType = LazyContent.HEADER) {
                    Text(
                        text = stringResource(Res.string.library),
                        style = MaterialTheme.typography.displayLarge,
                        color = MaterialTheme.colorScheme.onBackground,
                        modifier = Modifier.padding(horizontal = PAGE_GUTTER, vertical = 8.dp),
                    )
                }
            }
            item(key = "replay") { replay() }
            item(key = "segments") {
                LibrarySegmentBar(
                    selected = currentSegment,
                    onSelect = { setSegment(it) },
                    onCreate = onNewFolder,
                    showUnreleased = showUnreleasedSegment,
                    modifier = Modifier.padding(horizontal = PAGE_GUTTER, vertical = 6.dp),
                )
            }
            item(key = "search") {
                SearchField(
                    query = query,
                    onQueryChange = setQuery,
                    onSubmit = {},
                    placeholder = stringResource(Res.string.library_search_hint),
                    modifier = Modifier.padding(horizontal = PAGE_GUTTER, vertical = 6.dp),
                )
            }

            val shelves = (state as? UiState.Success)?.data?.shelves.orEmpty()
            fun shelfNamed(title: String): HomeShelf? =
                shelves.firstOrNull { it.title.equals(title, ignoreCase = true) }
            // The filter is the segment's own search: a card whose title does
            // not carry what was typed is not in this segment any more.
            fun filtered(shelf: HomeShelf): HomeShelf =
                if (query.isBlank()) shelf else shelf.copy(
                    items = shelf.items.filter { it.title.contains(query.trim(), ignoreCase = true) },
                )

            when (currentSegment) {
                LibrarySegment.Device -> {
                    if (links.isNotEmpty()) {
                        item(key = "links") { LibraryLinkList(links = links, onClick = onShelfItemClick) }
                    }
                    if (folders.isNotEmpty()) {
                        item(key = "shelf:folders", contentType = LazyContent.SHELF) {
                            Reveal(key = "shelf:folders", index = 0) {
                                val folderShelf = HomeShelf(
                                    title = stringResource(Res.string.folders),
                                    items = filtered(
                                        HomeShelf(title = stringResource(Res.string.folders), items = folders),
                                    ).items,
                                )
                                LibraryListShelf(
                                    shelf = folderShelf,
                                    onItemClick = onShelfItemClick,
                                    onItemLongPress = onShelfItemLongPress,
                                )
                            }
                        }
                    }
                    if (deviceItems.isNotEmpty()) {
                        item(key = "shelf:$onDevice", contentType = LazyContent.SHELF) {
                            Reveal(key = "shelf:$onDevice", index = 1) {
                                val onDeviceShelf = HomeShelf(title = onDevice, items = deviceItems)
                                LibraryListShelf(
                                    shelf = filtered(onDeviceShelf),
                                    onItemClick = onShelfItemClick,
                                    onItemLongPress = onShelfItemLongPress,
                                )
                            }
                        }
                    } else if (links.isEmpty() && folders.isEmpty()) {
                        item(key = "empty:device", contentType = LazyContent.MESSAGE) { LibraryEmptySegment() }
                    }
                }

                LibrarySegment.Playlists -> {
                    val playlists = shelfNamed(PLAYLISTS)
                    val combined = playlists?.items.orEmpty() + savedPlaylists
                    if (combined.isNotEmpty() || playlists != null || !signedIn) {
                        item(key = "shelf:$PLAYLISTS", contentType = LazyContent.SHELF) {
                            Reveal(key = "shelf:$PLAYLISTS", index = 0) {
                            val shelf = filtered(HomeShelf(PLAYLISTS, combined))
                            PlaylistShelf(
                                shelf = shelf,
                                onItemClick = onShelfItemClick,
                                onItemLongPress = onShelfItemLongPress,
                                onNewPlaylist = onNewPlaylist,
                                onShowAll = { onShowAll(shelf) },
                                pinnedPlaylists = pinnedPlaylists,
                            )
                            }
                        }
                    }
                    // The account's saved podcasts are saved things, and they
                    // are shelves of the same kind as the playlists.
                    shelfNamed(PODCASTS)?.let { podcasts ->
                        item(key = "shelf:$PODCASTS", contentType = LazyContent.SHELF) {
                            Reveal(key = "shelf:$PODCASTS", index = 1) {
                                LibraryListShelf(
                                    shelf = filtered(podcasts),
                                    onItemClick = onShelfItemClick,
                                    onItemLongPress = onShelfItemLongPress,
                                )
                            }
                        }
                    }
                    if (combined.isEmpty() && signedIn && shelfNamed(PODCASTS) == null) {
                        item(key = "empty:playlists", contentType = LazyContent.MESSAGE) { LibraryEmptySegment() }
                    }
                }

                LibrarySegment.Artists -> {
                    val artists = shelfNamed(ARTISTS)
                    val subscriptions = shelfNamed(SUBSCRIPTIONS)
                    if (artists != null) {
                        item(key = "shelf:$ARTISTS", contentType = LazyContent.SHELF) {
                            LibraryListShelf(
                                shelf = filtered(artists),
                                onItemClick = onShelfItemClick,
                                onItemLongPress = onShelfItemLongPress,
                            )
                        }
                    }
                    if (subscriptions != null) {
                        item(key = "shelf:$SUBSCRIPTIONS", contentType = LazyContent.SHELF) {
                            LibraryListShelf(
                                shelf = filtered(subscriptions),
                                onItemClick = onShelfItemClick,
                                onItemLongPress = onShelfItemLongPress,
                            )
                        }
                    }
                    if (artists == null && subscriptions == null) {
                        item(key = "empty:artists", contentType = LazyContent.MESSAGE) { LibraryEmptySegment() }
                    }
                }

                LibrarySegment.Albums -> {
                    val albums = shelfNamed(ALBUMS)
                    val combined = albums?.items.orEmpty() + savedAlbums
                    if (combined.isNotEmpty()) {
                        item(key = "shelf:$ALBUMS", contentType = LazyContent.SHELF) {
                            Reveal(key = "shelf:$ALBUMS", index = 0) {
                                LibraryListShelf(
                                    shelf = filtered(HomeShelf(ALBUMS, combined)),
                                    onItemClick = onShelfItemClick,
                                    onItemLongPress = onShelfItemLongPress,
                                )
                            }
                        }
                    } else {
                        item(key = "empty:albums", contentType = LazyContent.MESSAGE) { LibraryEmptySegment() }
                    }
                }

                LibrarySegment.Unreleased -> {
                    // The listener's own catalogue of tracker rows they kept.
                    // The segment's own search filters it, like every other
                    // segment's.
                    val kept = unreleasedTracks.filter { entry ->
                        query.isBlank() || listOfNotNull(
                            entry.title,
                            entry.artist,
                            entry.tracker,
                            entry.era,
                        ).any { it.contains(query.trim(), ignoreCase = true) }
                    }
                    if (kept.isEmpty()) {
                        item(key = "empty:unreleased", contentType = LazyContent.MESSAGE) {
                            Text(
                                text = if (unreleasedTracks.isEmpty()) {
                                    stringResource(Res.string.unreleased_catalogue_empty)
                                } else {
                                    stringResource(Res.string.library_empty_segment)
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = PAGE_GUTTER, vertical = 26.dp),
                            )
                        }
                    } else {
                        itemsIndexed(
                            kept,
                            key = { _, entry -> "unreleased:${entry.id}" },
                        ) { index, entry ->
                            UnreleasedSavedRow(
                                entry = entry,
                                onClick = { onUnreleasedTrackClick?.invoke(entry.toSong(), index) },
                                onLongPress = { onUnreleasedTrackLongPress?.invoke(entry.toSong()) },
                            )
                        }
                    }
                }
            }

            if (!signedIn) {
                item {
                    MessageState(
                        message = stringResource(Res.string.library_sign_in_description),
                        actionLabel = stringResource(Res.string.sign_in),
                        onAction = onSignIn,
                    )
                }
            }
            when (state) {
                is UiState.Loading -> if (showsLibrarySkeleton(signedIn, state)) librarySkeleton()
                is UiState.Error -> item {
                    MessageState(state.message, actionLabel = stringResource(Res.string.retry), onAction = onRetry)
                }
                else -> Unit
            }
            // Podcast shelves sit at the very bottom of the Library, below all
            // segments (On device / Playlists / Artists / Albums).
            podcastShelves.forEach { shelf ->
                item(key = "podcast:${shelf.title}", contentType = LazyContent.SHELF) {
                    LibraryListShelf(shelf = shelf, onItemClick = onShelfItemClick, onItemLongPress = onShelfItemLongPress)
                }
            }
        }
        }
    }
}

/**
 * The bar: the four segments, and the tile that makes a new folder.
 *
 * A bar rather than a row of headings because the bar says which one of the
 * four is open, and a heading under the last one says nothing about the
 * other three.
 *
 * The four labels scroll sideways and the tile that makes a folder does not:
 * the labels are words of different lengths, and on a narrow phone the last
 * of them used to be pushed past the edge and could not be reached at all.
 * The tile is pinned to the end of the bar so it is always in the same
 * place, whatever the labels are doing.
 */
@Composable
private fun LibrarySegmentBar(
    selected: LibrarySegment,
    onSelect: (LibrarySegment) -> Unit,
    onCreate: () -> Unit,
    showUnreleased: Boolean,
    modifier: Modifier = Modifier,
) {
    // The segment and its label together, so a segment that is not offered
    // takes its label with it.
    val segments = buildList {
        add(LibrarySegment.Playlists to stringResource(Res.string.playlists))
        add(LibrarySegment.Device to stringResource(Res.string.on_device))
        add(LibrarySegment.Artists to stringResource(Res.string.artists))
        add(LibrarySegment.Albums to stringResource(Res.string.albums))
        if (showUnreleased) add(LibrarySegment.Unreleased to stringResource(Res.string.unreleased_catalogue))
    }
    val selectedIndex = segments.indexOfFirst { it.first == selected }.coerceAtLeast(0)
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier
                .weight(1f, fill = false)
                .horizontalScroll(rememberScrollState()),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // The pill glides between the segments: its leading edge runs
            // ahead to the new one and its trailing edge follows, so it
            // stretches on the way instead of jumping.
            GlidePillTabs(
                labels = segments.map { it.second },
                selectedIndex = selectedIndex,
                onSelect = { index ->
                    segments.getOrNull(index)?.let { onSelect(it.first) }
                },
                pillColor = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.10f),
                itemSpacing = 8.dp,
                itemPadding = 12.dp,
                verticalPadding = 8.dp,
                radius = 9.dp,
            )
        }
        Spacer(Modifier.width(8.dp))
        Icon(
            imageVector = BitChordIcons.Plus,
            contentDescription = stringResource(Res.string.new_folder),
            tint = MaterialTheme.colorScheme.onBackground,
            modifier = Modifier
                .size(32.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.onBackground.copy(alpha = 0.10f))
                .clickable(onClick = onCreate)
                .padding(7.dp),
        )
    }
}

/** What a segment with nothing in it says. */
@Composable
private fun LibraryEmptySegment() {
    Text(
        text = stringResource(Res.string.library_empty_segment),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = PAGE_GUTTER, vertical = 26.dp),
    )
}

/**
 * One row of the listener's own unreleased catalogue.
 *
 * A tracker row has no sleeve of its own, so the artist's photograph stands
 * in for one, and the line under the title says which sheet the row came
 * from — the sheet is what makes "Hell Of A Life [V2]" mean anything later.
 *
 * Holding the row opens the same menu any other song's hold opens.
 */
@Composable
private fun UnreleasedSavedRow(
    entry: UnreleasedSavedTrack,
    onClick: () -> Unit,
    onLongPress: () -> Unit,
) {
    val facts = listOfNotNull(
        entry.artist.takeIf { it.isNotBlank() },
        entry.tracker,
        entry.era,
        entry.durationText,
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .longPressMenuClickable(onClick = onClick, onLongClick = onLongPress)
            .padding(horizontal = PAGE_GUTTER, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AsyncImage(
            model = entry.coverUrl,
            contentDescription = null,
            modifier = Modifier
                .size(52.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant),
        )
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = entry.title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onBackground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (facts.isNotEmpty()) {
                Text(
                    text = facts.joinToString(" · "),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** One of the Library's folder rows: the page [item] opens, behind [icon]. */
/** [logo], when set, is drawn in place of [icon] — a service's own mark. */
data class LibraryLink(val item: ShelfItem, val icon: ImageVector, val logo: DrawableResource? = null)

/**
 * The folders as a plain list — icon, name, chevron, hairlines between — the
 * way a music app's library has always opened, rather than as cards that all
 * look alike because none of them has artwork.
 */
@Composable
private fun LibraryLinkList(links: List<LibraryLink>, onClick: (ShelfItem) -> Unit) {
    Column(Modifier.padding(top = 4.dp, bottom = 22.dp)) {
        links.forEachIndexed { index, link ->
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 54.dp)
                    .clickable { onClick(link.item) }
                    .padding(horizontal = PAGE_GUTTER),
            ) {
                if (link.logo != null) {
                    // A mark, not a glyph: white on dark, black on light, with
                    // its cut-outs left clear.
                    Icon(
                        painter = painterResource(link.logo),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onBackground,
                        modifier = Modifier.size(LINK_ICON_SIZE),
                    )
                } else {
                    Icon(
                        imageVector = link.icon,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onBackground,
                        modifier = Modifier.size(LINK_ICON_SIZE),
                    )
                }
                Spacer(Modifier.width(LINK_ICON_GAP))
                Text(
                    text = link.item.title,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onBackground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Icon(
                    imageVector = BitChordIcons.ChevronRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = .6f),
                    modifier = Modifier.size(20.dp),
                )
            }
            if (index < links.lastIndex) {
                HorizontalDivider(
                    modifier = Modifier.padding(start = PAGE_GUTTER + LINK_ICON_SIZE + LINK_ICON_GAP),
                    thickness = 0.5.dp,
                    color = MaterialTheme.colorScheme.outline,
                )
            }
        }
    }
}

private val LINK_ICON_SIZE = 24.dp
private val LINK_ICON_GAP = 16.dp

/**
 * The one shelf on this page that can be written to: it leads with the tile
 * that creates a playlist, and holding a card gets rename and delete on top of
 * the queue actions every other shelf's menu offers.
 */
/**
 * The account's playlists, as a row of covers or as a list.
 *
 * The covers are the better first look at a handful of playlists — the art is
 * most of what a playlist is. They are the worse way to read thirty of them:
 * a grid of squares says nothing about how many tracks are in a playlist or
 * when it was last touched, and the names are what a listener with thirty
 * playlists is looking for. So the shelf can be either, and the switch is at
 * the end of its heading.
 */
@Composable
private fun PlaylistShelf(
    shelf: HomeShelf,
    onItemClick: (ShelfItem) -> Unit,
    onItemLongPress: (ShelfItem) -> Unit,
    onNewPlaylist: () -> Unit,
    onShowAll: () -> Unit,
    pinnedPlaylists: List<String> = emptyList(),
) {
    val viewType by AppUi.host.libraryPlaylistsViewType.collectAsStateWithLifecycle()
    val toggle = {
        val next = if (viewType == LibraryViewType.GRID) LibraryViewType.LIST else LibraryViewType.GRID
        AppUi.host.setLibraryPlaylistsViewType(next)
    }

    if (viewType == LibraryViewType.LIST) {
        Column(Modifier.padding(bottom = 26.dp)) {
            SectionHeader(
                title = shelf.title,
                subtitle = shelf.subtitle,
                trailing = { ViewTypeToggle(viewType = viewType, onToggle = toggle) },
            )
            Column(Modifier.padding(horizontal = PAGE_GUTTER)) {
                NewPlaylistRow(onClick = onNewPlaylist)
                shelf.items.forEach { item ->
                    LibraryListRow(
                        item = item,
                        isPinned = item.browseId != null && item.browseId in pinnedPlaylists,
                        onClick = { onItemClick(item) },
                        onLongPress = { onItemLongPress(item) },
                    )
                }
            }
        }
        return
    }

    val newPlaylistCard: @Composable () -> Unit = {
        NewShelfCard(
            icon = BitChordIcons.Plus,
            label = stringResource(Res.string.new_playlist),
            subtitle = stringResource(Res.string.saved_to_youtube_music),
            onClick = onNewPlaylist,
        )
    }
    LibraryGridShelf(
        shelf = shelf,
        onItemClick = onItemClick,
        onItemLongPress = onItemLongPress,
        onShowAll = onShowAll,
        pinnedPlaylists = pinnedPlaylists,
        // The account's own playlists first, the way to make another after
        // them; it leads only when there is nothing else in the row.
        leadingCard = newPlaylistCard.takeIf { shelf.items.isEmpty() },
        trailingCard = newPlaylistCard.takeIf { shelf.items.isNotEmpty() },
        // The way back to the list, which the grid used to leave off.
        trailing = { ViewTypeToggle(viewType = viewType, onToggle = toggle) },
    )
}

/**
 * The switch at the end of a heading: the same control Home's Recents shelf
 * has, for the same reason — a shelf can be read two ways and the listener
 * picks which.
 */
@Composable
internal fun ViewTypeToggle(viewType: LibraryViewType, onToggle: () -> Unit) {
    Box(
        modifier = Modifier
            .size(32.dp)
            .clip(CircleShape)
            .clickable(onClick = onToggle),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = if (viewType == LibraryViewType.LIST) {
                BitChordIcons.GridView
            } else {
                BitChordIcons.ListView
            },
            contentDescription = stringResource(
                if (viewType == LibraryViewType.LIST) {
                    Res.string.switch_to_grid_view
                } else {
                    Res.string.switch_to_list_view
                },
            ),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(19.dp),
        )
    }
}

/** "New playlist", as a row rather than a tile. */
@Composable
private fun NewPlaylistRow(onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 8.dp),
    ) {
        Box(
            modifier = Modifier
                .size(44.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = BitChordIcons.Plus,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = stringResource(Res.string.new_playlist),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onBackground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = stringResource(Res.string.saved_to_youtube_music),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** One shelf item as a row: its cover, its name, and what the feed says about it. */
@Composable
private fun LibraryListRow(
    item: ShelfItem,
    isPinned: Boolean,
    onClick: () -> Unit,
    onLongPress: () -> Unit,
) {
    // Tapping the row lifts its little cover and flies it into the page it
    // opens — see ArtworkFlight. A row's square is small, so the flight is
    // where the size change happens: 44dp here, the page's framed sleeve there,
    // one picture growing across the two.
    val open = rememberArtworkTap(destination = item.browseId, token = item, onOpen = onClick)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .longPressMenuClickable(onClick = open, onLongClick = onLongPress)
            .padding(vertical = 6.dp),
    ) {
        AsyncImage(
            // The row is 44dp; ask for the row rendition, not whatever the feed
            // handed over. YouTube covers are rewritten to it; a Spotify cover
            // already is one, so this is their only size there.
            model = item.thumbnailUrl.artworkAt(ROW_ART_PX),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .size(44.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant)
                // The cover this row flies from: measured where it is, and drawn
                // away while its own copy is in the air.
                .artworkDeparture(
                    token = item,
                    // The same rendition the row is showing, so the flight starts
                    // from a picture already in the cache rather than fetching a
                    // second, larger copy at the moment of the tap.
                    model = item.thumbnailUrl?.artworkAt(ROW_ART_PX),
                    corner = 8.dp,
                ),
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (isPinned) {
                    Icon(
                        imageVector = BitChordIcons.Pin,
                        contentDescription = stringResource(Res.string.pinned),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(13.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                }
                Text(
                    text = item.title,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onBackground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            val subtitle = localizeCardSubtitle(item.subtitle)
            if (subtitle.isNotBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** A Library shelf's preview row never swipes past this many cards. */
private const val LIBRARY_ROW_MAX_ITEMS = 5

/**
 * A Library shelf: a sideways-scrolling row of [SHELF_CARD_WIDTH] cards, the
 * same as every other shelf, but stopped at [LIBRARY_ROW_MAX_ITEMS] rather
 * than left to run the shelf's whole length — with a "Show all" beside the
 * title whenever there's more than that, opening the rest as a
 * vertically-scrolling grid instead. See [LibraryGridPage].
 *
 * [leadingCard] and [trailingCard], if given, occupy the first and last
 * slots and count against that cap — see [PlaylistShelf].
 */
@Composable
internal fun LibraryGridShelf(
    shelf: HomeShelf,
    onItemClick: (ShelfItem) -> Unit,
    onItemLongPress: (ShelfItem) -> Unit,
    onShowAll: () -> Unit,
    leadingCard: (@Composable () -> Unit)? = null,
    trailingCard: (@Composable () -> Unit)? = null,
    pinnedPlaylists: List<String> = emptyList(),
    /** The heading's own control — the list/grid switch, on a shelf that can be either. */
    trailing: (@Composable () -> Unit)? = null,
) {
    val extraCount = (if (leadingCard != null) 1 else 0) + (if (trailingCard != null) 1 else 0)
    val visibleItems = remember(shelf.items, extraCount) {
        shelf.items.take((LIBRARY_ROW_MAX_ITEMS - extraCount).coerceAtLeast(0))
    }
    val keys = rememberShelfKeys(visibleItems)
    // A set, so each card's pin check is a lookup rather than a walk of the list.
    val pinned = remember(pinnedPlaylists) { pinnedPlaylists.toHashSet() }
    Column(Modifier.padding(bottom = 26.dp)) {
        SectionHeader(
            title = shelf.title,
            subtitle = shelf.subtitle,
            onShowAll = onShowAll.takeIf { shelf.items.size + extraCount > LIBRARY_ROW_MAX_ITEMS },
            trailing = trailing,
        )
        ShelfRow(
            contentPadding = PaddingValues(horizontal = PAGE_GUTTER),
            horizontalArrangement = Arrangement.spacedBy(LIBRARY_GRID_SPACING),
        ) {
            leadingCard?.let { card ->
                item(key = "leading", contentType = LazyContent.LEADING_CARD) { card() }
            }
            itemsIndexed(
                visibleItems,
                key = { index, _ -> keys[index] },
                contentType = { _, _ -> LazyContent.CARD },
            ) { _, item ->
                ShelfCard(
                    item = item,
                    onClick = { onItemClick(item) },
                    onLongPress = { onItemLongPress(item) },
                    isPinned = item.browseId != null && item.browseId in pinned,
                )
            }
            trailingCard?.let { card ->
                item(key = "trailing", contentType = LazyContent.LEADING_CARD) { card() }
            }
        }
    }
}

/**
 * A Library shelf as a list: the same heading, then one row per item — the
 * cover, its name, and what the feed says about it.
 *
 * The library is a list of things a listener named. A row is how you find one
 * among thirty of them; a row of big squares is the better look at five and the
 * worse way to read the rest, which is why every segment here is a list now.
 *
 * [trailing] is the heading's own control — the list/grid switch, on a shelf
 * that can still be either.
 */
@Composable
internal fun LibraryListShelf(
    shelf: HomeShelf,
    onItemClick: (ShelfItem) -> Unit,
    onItemLongPress: (ShelfItem) -> Unit,
    pinnedPlaylists: List<String> = emptyList(),
    trailing: (@Composable () -> Unit)? = null,
) {
    val pinned = remember(pinnedPlaylists) { pinnedPlaylists.toHashSet() }
    Column(Modifier.padding(bottom = 26.dp)) {
        SectionHeader(
            title = shelf.title,
            subtitle = shelf.subtitle,
            trailing = trailing,
        )
        Column(Modifier.padding(horizontal = PAGE_GUTTER)) {
            shelf.items.forEach { item ->
                LibraryListRow(
                    item = item,
                    isPinned = item.browseId != null && item.browseId in pinned,
                    onClick = { onItemClick(item) },
                    onLongPress = { onItemLongPress(item) },
                )
            }
        }
    }
}

/**
 * Everything a Library shelf's "Show all" opens onto — the same cards, at the
 * same [libraryGrid] width, run down the screen instead of stopping at one row.
 */
@Composable
fun LibraryGridPage(
    shelf: HomeShelf,
    gridState: LazyGridState,
    onItemClick: (ShelfItem) -> Unit,
    onItemLongPress: (ShelfItem) -> Unit,
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
    onNewPlaylist: (() -> Unit)? = null,
) {
    // Re-read live rather than trusting [shelf] to already be sorted: this page
    // is opened from a snapshot (see `libraryShowAll` in MainActivity), and a
    // pin toggled from this page's own long-press menu must move the card
    // immediately rather than waiting for the row underneath to be revisited.
    val pinnedPlaylists by AppUi.host.pinnedPlaylists.collectAsStateWithLifecycle()
    val librarySort by AppUi.host.librarySort.collectAsStateWithLifecycle()
    // Pinning wins over the default order, but an explicit sort is a stronger,
    // more deliberate signal than a pin and is left to reorder the whole grid,
    // pinned cards included.
    //
    // Remembered against exactly those three: sorting a few hundred titles on
    // every recomposition of the page — each scroll-driven bar change, each
    // pin — was work redone for an answer that had not changed.
    val sortedShelf = remember(shelf, pinnedPlaylists, librarySort) {
        shelf.pinnedFirst(pinnedPlaylists).sortedForLibrary(librarySort)
    }
    val pinned = remember(pinnedPlaylists) { pinnedPlaylists.toHashSet() }
    val keys = rememberShelfKeys(sortedShelf.items)
    BoxWithConstraints(modifier.fillMaxSize()) {
        val grid = libraryGrid(maxWidth - PAGE_GUTTER * 2)
        LazyVerticalGrid(
            columns = GridCells.Fixed(grid.columns),
            state = gridState,
            contentPadding = contentPadding,
            horizontalArrangement = Arrangement.spacedBy(LIBRARY_GRID_SPACING),
            verticalArrangement = Arrangement.spacedBy(20.dp),
            modifier = Modifier.padding(horizontal = PAGE_GUTTER),
        ) {
            if (onNewPlaylist != null) {
                item(key = "leading", contentType = LazyContent.LEADING_CARD) {
                    NewShelfCard(
                        icon = BitChordIcons.Plus,
                        label = stringResource(Res.string.new_playlist),
                        subtitle = stringResource(Res.string.saved_to_youtube_music),
                        onClick = onNewPlaylist,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
            // Counted-off keys: `browseId ?: title` alone would crash the grid on a
            // shelf that listed the same title twice without a browse id.
            itemsIndexed(
                sortedShelf.items,
                key = { index, _ -> keys[index] },
                contentType = { _, _ -> LazyContent.CARD },
            ) { _, item ->
                ShelfCard(
                    item = item,
                    onClick = { onItemClick(item) },
                    onLongPress = { onItemLongPress(item) },
                    modifier = Modifier.fillMaxWidth(),
                    isPinned = item.browseId != null && item.browseId in pinned,
                )
            }
        }
    }
}

/**
 * Moves whichever of this shelf's cards are in [pinned] to the front, in the
 * order they were pinned, leaving everything else in its existing order behind
 * them.
 *
 * A no-op on any shelf that isn't Playlists: [pinned] only ever holds playlist
 * browse ids, so an album or artist shelf never has a card that matches.
 */
private fun HomeShelf.pinnedFirst(pinned: List<String>): HomeShelf {
    if (pinned.isEmpty()) return this
    val byId = items.filter { it.browseId != null }.associateBy { it.browseId }
    val pinnedItems = pinned.mapNotNull { byId[it] }
    if (pinnedItems.isEmpty()) return this
    val pinnedSet = pinnedItems.toSet()
    return copy(items = pinnedItems + items.filter { it !in pinnedSet })
}

/**
 * A card's title is all a Library shelf carries, so [LibrarySort.DEFAULT] is
 * the only option that isn't alphabetical — everything else sorts on it.
 */
private fun HomeShelf.sortedForLibrary(sort: LibrarySort): HomeShelf = when (sort) {
    LibrarySort.DEFAULT -> this
    LibrarySort.TITLE_ASC -> copy(items = items.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.title }))
    LibrarySort.TITLE_DESC -> copy(
        items = items.sortedWith(compareByDescending(String.CASE_INSENSITIVE_ORDER) { it.title }),
    )
}

/** The library feed whose cards are the account's own — see [PlaylistShelf]. */
private const val PLAYLISTS = YtMusicRepository.PLAYLISTS_SHELF

/** The album shelf of the library feed. */
private const val ALBUMS = "Albums"

/** The artist shelf of the library feed. */
private const val ARTISTS = "Artists"

/** The subscriptions shelf of the library feed: artists the listener follows. */
private const val SUBSCRIPTIONS = "Subscriptions"

/** The saved podcasts shelf of the library feed. */
private const val PODCASTS = "Podcasts"

/**
 * Whether the library's loading skeleton belongs on the page. Signed out, the
 * account's library is never fetched, so the state stays Loading for good: a
 * skeleton there would sweep its shimmer on every frame for a page that is
 * never coming.
 */
internal fun showsLibrarySkeleton(signedIn: Boolean, state: UiState<*>): Boolean =
    signedIn && state is UiState.Loading
