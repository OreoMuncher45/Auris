package com.music.bitchord.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextOverflow
import com.music.bitchord.ui.components.menu.MenuTokens
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.PlaylistPlay
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.DeleteForever
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.R
import com.music.bitchord.data.model.BrowseType
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.UserPlaylist
import com.music.bitchord.download.DownloadState
import com.music.bitchord.download.Downloads
import com.music.bitchord.ui.icons.BitChordIcons

/**
 * The album or playlist a long-press is acting on.
 *
 * Deliberately not one of the browse models: every surface in the app describes
 * a release with a different type — a [com.music.bitchord.data.model.ShelfItem]
 * on the home feed, a [com.music.bitchord.data.model.BrowseItem] in search, a
 * [com.music.bitchord.data.model.DetailPage] on the page itself, a plain album
 * name on the Local Music tab — and the menu needs the same five things from
 * all of them.
 */
data class BrowseTarget(
    /**
     * What to fetch the track list with, or null when there is nothing to
     * fetch: a Local Music album is a grouping of rows already on screen, not
     * a page anything can be asked for.
     */
    val browseId: String?,
    val title: String,
    val subtitle: String,
    val thumbnailUrl: String? = null,
    val type: BrowseType = BrowseType.OTHER,
    /**
     * The tracks already in hand. Empty for a card whose page was never
     * opened — the queue actions then fetch the listing themselves, which is
     * why they are offered either way.
     */
    val songs: List<Song> = emptyList(),
    /**
     * Set when this is one of the account's own playlists, which is the only
     * case where renaming and deleting are things that can be done to it.
     *
     * Filled in where the sheet is raised rather than by whatever built the
     * target: only the playlist's own page states who made it, so for a card
     * this has to be sent for and arrives after the sheet is already up. Left
     * null by every caller, and null is also the honest answer while the
     * question is still out.
     */
    val playlist: UserPlaylist? = null,
    /**
     * False when the menu was opened from the page it would otherwise navigate
     * to — the release page's own overflow. Play, Shuffle and Open are already
     * on that page, so there they are left off the sheet.
     */
    val fromCard: Boolean = true,
    /**
     * The id this release is recorded under in [com.music.bitchord.download.Downloads.collections],
     * when it was downloaded whole — set so [onDelete] in the caller can offer
     * "Delete download" alongside (or instead of) deleting the account's own
     * copy.
     *
     * Left for the caller to resolve rather than derived here: a card off the
     * Local Music screen has no browse id to derive it from at all (see
     * `albumEntries` in `LocalMusicScreen`), while a real page's id needs
     * `Downloads.recordIdOf` run on it first for a downloaded playlist. Both are
     * questions about the download record, not about what this sheet is.
     */
    val downloadId: String? = null,
)

/**
 * A collection the listener owns on this device rather than on an account: a
 * folder of their own.
 *
 * Renaming and deleting one are the same two rows the account's own playlist
 * offers, but they act on the local store rather than on YouTube — so they are
 * a separate pair of callbacks rather than the account's, and the rows say
 * "folder" where the account's say "playlist".
 */
data class LocalCollectionActions(
    /** The name as it stands now; the rename form opens on it. */
    val title: String,
    val onRename: (String) -> Unit,
    val onDelete: () -> Unit,
    /**
     * False for a playlist imported onto the device rather than a folder: the
     * same two rows, worded as the account's playlist rows are.
     */
    val isFolder: Boolean = true,
)

/**
 * Long-press menu for an album or playlist — the collection-level counterpart
 * to [SongActionsSheet].
 *
 * Every action is optional, and which ones a caller passes is how the same
 * sheet serves a card on the home feed and the page that card opens. A card
 * has no other way to play its album without navigating to it, so it gets Play
 * and Shuffle; the page's own header already carries both, so there they are
 * null and the sheet is the queue rows and the download.
 *
 * The queue rows are always offered. They are the reason this menu exists: a
 * release is exactly the kind of thing someone wants *after* what is playing
 * rather than instead of it, and until now the only way to queue one was to
 * open it and long-press its tracks one at a time.
 *
 * Deleting asks a second time, in place. A playlist is the only thing in this
 * app whose loss can't be undone by tapping the same row again, and a
 * mis-tapped card in a shelf is exactly how it would happen.
 */
@Composable
fun BrowseActionsSheet(
    target: BrowseTarget,
    onPlayNext: () -> Unit,
    onAddToQueue: () -> Unit,
    modifier: Modifier = Modifier,
    onPlay: (() -> Unit)? = null,
    onShuffle: (() -> Unit)? = null,
    /** Null where the sheet was opened from the page it would navigate to. */
    onOpen: (() -> Unit)? = null,
    onDownloadAll: (() -> Unit)? = null,
    /**
     * Files the whole release into one of the account's playlists — an album
     * added to a playlist, a playlist copied into another one.
     *
     * Null where there is nothing to file: an artist card, whose tracks are a
     * page of suggestions rather than a release, and anything local, whose
     * tracks are already on this device.
     */
    onAddToPlaylist: (() -> Unit)? = null,
    /**
     * Shares the release's own YouTube Music link — the album/playlist
     * counterpart to a track's own Share row in [SongActionsSheet]. Null for
     * anything with no such link to share: an artist card, or a page built
     * from something other than a real browse id (a Local Music grouping).
     */
    onShare: (() -> Unit)? = null,
    /**
     * Set whenever [target] is a playlist, regardless of who owns it — pinning
     * doesn't touch the account, only what sits at the top of this device's
     * Library tab. Null everywhere else (albums, artists), where "pin" has
     * nothing to mean.
     */
    isPinned: Boolean = false,
    onTogglePin: (() -> Unit)? = null,
    onRename: ((String) -> Unit)? = null,
    /**
     * A collection of the listener's own on this device — a folder — which can
     * be renamed and deleted here. Null for everything else: an album or an
     * artist is not renamed, and a playlist of the account's goes through
     * [onRename] and [onDelete] instead.
     */
    localCollection: LocalCollectionActions? = null,
    /**
     * Opens the reorder sheet for one of the account's own playlists — set
     * under the same rule as [onRename], since YouTube refuses to rearrange a
     * playlist the account only saved.
     */
    onReorder: (() -> Unit)? = null,
    onDelete: (() -> Unit)? = null,
    /**
     * Removes the files this release was downloaded as, when it was downloaded
     * whole — see [BrowseTarget.downloadId]. Independent of [onDelete]: that one
     * deletes the playlist from the account, this one only ever touches what's
     * on the device, so both can be offered together for an owned playlist that
     * also happens to be downloaded.
     */
    onDeleteDownload: (() -> Unit)? = null,
    /**
     * Asks for a new name — the rename rows' job. A text field and its
     * keyboard have no place on a menu floating over the page, so the menu
     * hands the heading, the name as it stands, and what to do with the new
     * one to whoever keeps the app's text dialog.
     */
    onAskForName: (heading: String, current: String, save: (String) -> Unit) -> Unit = { _, _, _ -> },
) {
    var confirmingDelete by remember { mutableStateOf(false) }
    var confirmingLocalDelete by remember { mutableStateOf(false) }
    var confirmingDeleteDownload by remember { mutableStateOf(false) }

    val playlist = target.playlist
    val renamePlaylistHeading = stringResource(R.string.rename_playlist)
    val renameFolderHeading = stringResource(R.string.rename_folder)

    CompositionLocalProvider(LocalActionRowStyle provides ActionRowStyle.Menu) {
        Column(
            modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
        ) {
            onPlay?.let { ActionRow(Icons.Rounded.PlayArrow, stringResource(R.string.play), onClick = it) }
            onShuffle?.let { ActionRow(BitChordIcons.Shuffle, stringResource(R.string.shuffle), onClick = it) }
            ActionRow(
                Icons.AutoMirrored.Rounded.PlaylistPlay,
                stringResource(R.string.play_next),
                onClick = onPlayNext,
            )
            ActionRow(
                Icons.AutoMirrored.Rounded.QueueMusic,
                stringResource(R.string.add_to_queue),
                onClick = onAddToQueue,
            )
            onDownloadAll?.let { download ->
                // Saying which of the three it is, rather than offering the same row
                // whatever the state — this is where a release is asked for now that
                // its page's header spends that spot on the search, and a menu that
                // can't say "already on the device" leaves the question open. The
                // tap is left live in every state: [Downloads.enqueue] leaves a
                // track that is saved, queued or running alone.
                val active by Downloads.active.collectAsStateWithLifecycle()
                val requested by Downloads.requested.collectAsStateWithLifecycle()
                val saved by Downloads.saved.collectAsStateWithLifecycle()
                // Only the tracks *this release* asked for — two releases can share
                // a track, and reading the whole queue would show this release
                // waiting on a download some other one started. Failed entries stay
                // in [Downloads.active] until dismissed, and a failure is not a wait.
                val waiting = target.browseId?.let { requested[it] }.orEmpty().any { id ->
                    when (active[id]) {
                        is DownloadState.Queued, is DownloadState.Running -> true
                        else -> false
                    }
                }
                // The same reading [DownloadedBadge] does per row: a release counts
                // as downloaded once every one of its tracks is in the saved set,
                // not from any record of the release itself. Empty for a card whose
                // page was never opened, which is not an answer either way.
                val ids = remember(target.songs) { target.songs.mapTo(HashSet()) { it.videoId } }
                val downloaded = !waiting && ids.isNotEmpty() && ids.all { it in saved }
                ActionRow(
                    icon = when {
                        waiting -> BitChordIcons.Clock
                        downloaded -> BitChordIcons.Check
                        else -> BitChordIcons.Download
                    },
                    label = stringResource(R.string.download_all),
                    value = when {
                        waiting -> stringResource(R.string.downloading)
                        downloaded -> stringResource(R.string.downloaded)
                        else -> null
                    },
                    onClick = download,
                )
            }
            onAddToPlaylist?.let {
                ActionRow(
                    Icons.AutoMirrored.Rounded.PlaylistAdd,
                    stringResource(R.string.add_to_playlist),
                    onClick = it,
                )
            }
            onOpen?.let {
                ActionRow(
                    BitChordIcons.ChevronRight,
                    target.type.localizedOpenLabel(),
                    onClick = it,
                )
            }
            onShare?.let {
                ActionRow(Icons.Rounded.Share, stringResource(R.string.share), onClick = it)
            }
            onTogglePin?.let {
                ActionRow(
                    BitChordIcons.Pin,
                    stringResource(if (isPinned) R.string.unpin else R.string.pin),
                    onClick = it,
                )
            }
            if (onRename != null && playlist != null) {
                ActionRow(Icons.Rounded.Edit, stringResource(R.string.rename)) {
                    onAskForName(renamePlaylistHeading, playlist.title, onRename)
                }
            }
            // A folder's two rows, in the account's own order: rename, then
            // delete. The delete asks a second time, in place — a folder is
            // the one collection here whose loss cannot be undone by tapping
            // the same row again.
            localCollection?.let { local ->
                ActionRow(
                    Icons.Rounded.Edit,
                    stringResource(if (local.isFolder) R.string.rename_folder else R.string.rename),
                ) {
                    onAskForName(
                        if (local.isFolder) renameFolderHeading else renamePlaylistHeading,
                        local.title,
                        local.onRename,
                    )
                }
                if (confirmingLocalDelete) {
                    HoldToDeleteRow(
                        label = stringResource(
                            if (local.isFolder) R.string.delete_folder_confirmation else R.string.delete_playlist_confirmation,
                            target.title,
                        ),
                        onConfirm = local.onDelete,
                    )
                } else {
                    ActionRow(
                        Icons.Rounded.Delete,
                        stringResource(if (local.isFolder) R.string.delete_folder else R.string.delete_playlist),
                    ) {
                        confirmingLocalDelete = true
                    }
                }
            }
            onReorder?.let {
                ActionRow(Icons.Rounded.SwapVert, stringResource(R.string.reorder_songs), onClick = it)
            }
            if (onDelete != null) {
                if (confirmingDelete) {
                    HoldToDeleteRow(
                        label = stringResource(R.string.delete_playlist_confirmation, target.title),
                        onConfirm = onDelete,
                    )
                } else {
                    ActionRow(Icons.Rounded.Delete, stringResource(R.string.delete_playlist)) { confirmingDelete = true }
                }
            }
            if (onDeleteDownload != null) {
                if (confirmingDeleteDownload) {
                    HoldToDeleteRow(
                        label = stringResource(R.string.delete_download_confirmation, target.title),
                        onConfirm = onDeleteDownload,
                    )
                } else {
                    ActionRow(Icons.Rounded.Delete, stringResource(R.string.delete_download)) {
                        confirmingDeleteDownload = true
                    }
                }
            }
        }
    }
}

@Composable
private fun BrowseType.localizedOpenLabel(): String = when (this) {
    BrowseType.ALBUM -> stringResource(R.string.open_album)
    BrowseType.ARTIST -> stringResource(R.string.open_artist)
    BrowseType.PLAYLIST -> stringResource(R.string.open_playlist)
    BrowseType.PODCAST -> stringResource(R.string.open)
    BrowseType.OTHER -> stringResource(R.string.open)
}

/**
 * A delete confirmation that only fires if it is held.
 *
 * The row it replaces was a second tap — the same gesture as the first, and
 * one that a thumb already moving can land by accident. A hold is a different
 * gesture from a tap: the fill sweeps across the row, and letting go early
 * drains it back, so the row says how far the hold got.
 */
@Composable
private fun HoldToDeleteRow(
    label: String,
    onConfirm: () -> Unit,
) {
    val error = MaterialTheme.colorScheme.error
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val progress = remember { androidx.compose.animation.core.Animatable(0f) }
    var job by remember { mutableStateOf<Job?>(null) }
    val scope = rememberCoroutineScope()
    Box(
        Modifier
            .fillMaxWidth()
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial)
                        val change = event.changes.firstOrNull() ?: continue
                        if (change.pressed) {
                            if (job == null) {
                                job = scope.launch {
                                    progress.animateTo(
                                        targetValue = 1f,
                                        animationSpec = androidx.compose.animation.core.tween(
                                            durationMillis = HOLD_TO_DELETE_MS,
                                            easing = androidx.compose.animation.core.LinearEasing,
                                        ),
                                    )
                                    onConfirm()
                                    progress.animateTo(0f, com.music.bitchord.ui.motion.Motion.drain)
                                    job = null
                                }
                            }
                        } else {
                            job?.cancel()
                            job = null
                            if (progress.value > 0f) {
                                scope.launch {
                                    progress.animateTo(0f, com.music.bitchord.ui.motion.Motion.drain)
                                }
                            }
                        }
                        change.consume()
                    }
                }
            },
    ) {
        // The fill, behind the label.
        Canvas(Modifier.matchParentSize()) {
            val p = progress.value.coerceIn(0f, 1f)
            if (p > 0f) drawRect(error.copy(alpha = 0.26f), size = Size(size.width * p, size.height))
        }
        Row(
            Modifier
                .fillMaxWidth()
                .padding(
                    horizontal = MenuTokens.SheetRowPaddingH,
                    vertical = MenuTokens.SheetRowPaddingV,
                ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Rounded.DeleteForever,
                contentDescription = null,
                tint = error,
                modifier = Modifier.size(MenuTokens.SheetIcon),
            )
            Spacer(Modifier.width(MenuTokens.IconGap))
            Text(
                text = label,
                style = MaterialTheme.typography.bodyLarge,
                color = error,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** How long a delete has to be held. Longer than a tap, by design. */
private const val HOLD_TO_DELETE_MS = 900
