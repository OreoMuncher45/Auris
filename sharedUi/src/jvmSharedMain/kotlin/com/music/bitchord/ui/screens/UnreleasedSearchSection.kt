package com.music.bitchord.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.music.bitchord.data.unreleased.UnreleasedArtist
import com.music.bitchord.data.unreleased.UnreleasedDirectory
import com.music.bitchord.data.unreleased.UnreleasedSearchState
import com.music.bitchord.sharedui.resources.Res
import com.music.bitchord.sharedui.resources.unreleased_loading
import com.music.bitchord.sharedui.resources.unreleased_main_tracker
import com.music.bitchord.sharedui.resources.unreleased_other_tracker
import com.music.bitchord.sharedui.resources.unreleased_section
import com.music.bitchord.sharedui.resources.unreleased_search_hint
import com.music.bitchord.ui.components.MessageState
import com.music.bitchord.ui.components.PAGE_GUTTER
import org.jetbrains.compose.resources.stringResource

/**
 * The Unreleased section of the search screen.
 *
 * Not YouTube's results: a list of the artists who have an unreleased
 * tracker, matched against what was typed. Opening one of them is what
 * brings the tracks — a tracker is megabytes of sheet, and only an artist
 * the listener picked is worth one.
 */
internal fun LazyListScope.unreleasedSearchSection(
    state: UnreleasedSearchState,
    onArtistClick: ((UnreleasedArtist) -> Unit)?,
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
        is UnreleasedSearchState.Artists -> {
            item(key = "unreleased:header") {
                Text(
                    text = stringResource(Res.string.unreleased_section),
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
            items(state.rows, key = { artist -> "unreleased:artist:${artist.trackerId}" }) { artist ->
                UnreleasedArtistRow(
                    artist = artist,
                    onClick = { onArtistClick?.invoke(artist) },
                )
            }
        }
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
                text = artist.name,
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
