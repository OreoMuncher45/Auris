package com.music.bitchord.ui.screens

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.unreleased.UnreleasedArtist
import com.music.bitchord.data.unreleased.UnreleasedDirectory
import com.music.bitchord.data.unreleased.UnreleasedSearchState
import com.music.bitchord.data.unreleased.UnreleasedTrackHit
import com.music.bitchord.data.unreleased.toSong
import com.music.bitchord.sharedui.resources.Res
import com.music.bitchord.sharedui.resources.unreleased_artists_section
import com.music.bitchord.sharedui.resources.unreleased_loading
import com.music.bitchord.sharedui.resources.unreleased_main_tracker
import com.music.bitchord.sharedui.resources.unreleased_other_tracker
import com.music.bitchord.sharedui.resources.unreleased_section
import com.music.bitchord.sharedui.resources.unreleased_search_hint
import com.music.bitchord.sharedui.resources.unreleased_searching_tracks
import com.music.bitchord.sharedui.resources.unreleased_tracks_section
import com.music.bitchord.ui.components.MessageState
import com.music.bitchord.ui.components.PAGE_GUTTER
import com.music.bitchord.ui.components.contextClick
import com.music.bitchord.ui.components.longPressMenuClickable
import org.jetbrains.compose.resources.stringResource

/**
 * The Unreleased section of the search screen.
 *
 * Two kinds of answer. A track row is a row the tracker links to a file, and
 * tapping it plays that file exactly as any other queue row would. An artist
 * row opens the artist's tracker, for the browsing the section cannot do on
 * its own — a tracker is megabytes of sheet, and only the artist the listener
 * picked is worth all of it.
 *
 * The track half is what makes the section search a song rather than its
 * author: "Hell Of A Life" is nobody's name, and used to answer "no artists"
 * while seven versions of the track sat in Kanye West's tracker.
 */
@OptIn(ExperimentalFoundationApi::class)
internal fun LazyListScope.unreleasedSearchSection(
    state: UnreleasedSearchState,
    onArtistClick: ((UnreleasedArtist) -> Unit)?,
    onTrackClick: ((List<Song>, Int) -> Unit)?,
    /** Holding a track opens the same menu any other song's hold opens. */
    onTrackLongPress: ((Song) -> Unit)? = null,
    /** The tracks already in the listener's own unreleased catalogue. */
    savedTrackIds: Set<String> = emptySet(),
) {
    when (state) {
        UnreleasedSearchState.Idle -> item(key = "unreleased:idle") {
            MessageState(stringResource(Res.string.unreleased_search_hint))
        }
        UnreleasedSearchState.Loading -> item(key = "unreleased:loading") {
            MessageState(stringResource(Res.string.unreleased_loading))
        }
        is UnreleasedSearchState.Error -> item(key = "unreleased:error") {
            MessageState(state.message)
        }
        is UnreleasedSearchState.Results -> {
            val playable = state.tracks.mapNotNull { hit ->
                hit.track.toSong(
                    artist = hit.artistName,
                    tracker = hit.trackerName,
                    trackerId = hit.artist.trackerId,
                )?.let { song -> hit to song }
            }
            if (playable.isNotEmpty()) {
                item(key = "unreleased:tracks:header") {
                    UnreleasedSectionHeader(stringResource(Res.string.unreleased_tracks_section))
                }
                itemsIndexed(
                    playable,
                    key = { index, (hit, _) ->
                        "unreleased:track:${hit.artist.trackerId}:${hit.track.title}:$index"
                    },
                ) { index, (hit, song) ->
                    UnreleasedTrackResultRow(
                        hit = hit,
                        saved = song.videoId in savedTrackIds,
                        onPlay = {
                            onTrackClick?.invoke(playable.map { it.second }, index)
                        },
                        onLongPress = { onTrackLongPress?.invoke(song) },
                    )
                }
            }
            if (state.searchingTracks) {
                item(key = "unreleased:tracks:loading") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = PAGE_GUTTER, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                        )
                        Spacer(Modifier.width(10.dp))
                        Text(
                            text = stringResource(Res.string.unreleased_searching_tracks),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            if (state.artists.isNotEmpty()) {
                item(key = "unreleased:artists:header") {
                    UnreleasedSectionHeader(
                        if (playable.isEmpty() && !state.searchingTracks) {
                            stringResource(Res.string.unreleased_section)
                        } else {
                            stringResource(Res.string.unreleased_artists_section)
                        },
                    )
                }
                items(state.artists, key = { artist -> "unreleased:artist:${artist.trackerId}" }) { artist ->
                    UnreleasedArtistRow(
                        artist = artist,
                        onClick = { onArtistClick?.invoke(artist) },
                    )
                }
            }
        }
    }
}

@Composable
private fun UnreleasedSectionHeader(title: String) {
    Text(
        text = title,
        modifier = Modifier.padding(
            start = PAGE_GUTTER,
            end = PAGE_GUTTER,
            top = 16.dp,
            bottom = 6.dp,
        ),
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurface,
    )
}

/**
 * One track in the Unreleased section: the row, and the file behind it.
 *
 * The cover is the era's when the sheet has one, and the artist's photograph
 * otherwise — an unreleased track rarely has a release to be pictured yet.
 *
 * Holding the row opens the same menu any other song's hold opens: queue it,
 * play it next, put it in a folder, keep it in the listener's own unreleased
 * catalogue.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun UnreleasedTrackResultRow(
    hit: UnreleasedTrackHit,
    onPlay: () -> Unit,
    onLongPress: (() -> Unit)? = null,
    saved: Boolean = false,
) {
    val track = hit.track
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .longPressMenuClickable(onClick = onPlay, onLongClick = onLongPress)
            .contextClick(onLongPress)
            .padding(horizontal = PAGE_GUTTER, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AsyncImage(
            model = track.eraCover ?: UnreleasedDirectory.imageUrl(hit.artist),
            contentDescription = null,
            modifier = Modifier
                .size(44.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant),
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = track.title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val facts = listOfNotNull(
                hit.artistName,
                track.era,
                track.length?.takeIf { it.isNotBlank() && it != "N/A" && it != "?:??" },
                track.quality,
            )
            Text(
                text = facts.joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        // The catalogue says which of these the listener has already kept, so
        // the same track found twice does not look like two different finds.
        if (saved) {
            Icon(
                imageVector = Icons.Rounded.Bookmark,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(6.dp))
        }
        Icon(
            imageVector = Icons.Rounded.PlayArrow,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.size(24.dp),
        )
    }
}

/**
 * One artist in the Unreleased section.
 *
 * The photograph is the directory's own, which is a picture of the artist
 * rather than of a release; there is no release to be pictured yet.
 */
@Composable
private fun UnreleasedArtistRow(
    artist: UnreleasedArtist,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = PAGE_GUTTER, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AsyncImage(
            model = UnreleasedDirectory.imageUrl(artist),
            contentDescription = null,
            modifier = Modifier
                .size(44.dp)
                .clip(RoundedCornerShape(8.dp)),
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = UnreleasedDirectory.displayName(artist.name),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = stringResource(
                    if (artist.best) Res.string.unreleased_main_tracker else Res.string.unreleased_other_tracker,
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
