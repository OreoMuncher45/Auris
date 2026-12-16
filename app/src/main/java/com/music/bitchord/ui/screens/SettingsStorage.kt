package com.music.bitchord.ui.screens

import android.net.Uri
import android.widget.Toast
import androidx.activity.result.ActivityResultLauncher
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cached
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.FilterAlt
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import coil3.SingletonImageLoader
import com.music.bitchord.R
import com.music.bitchord.data.LocalMediaRepository
import com.music.bitchord.data.StorageUsage
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.ui.components.ConfirmationAlert
import java.io.IOException
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** The Storage category: the song cache and the local music folder. */
@Composable
internal fun StorageSettings(
    search: SettingsSearch,
    sheets: SettingsSheets,
    localMusicFolderPicker: ActivityResultLauncher<Uri?>,
) {
    val context = LocalContext.current
    val cacheLimitBytes by AppSettings.audioCacheLimitBytes.collectAsStateWithLifecycle()
    val showCacheFolder by AppSettings.showCacheFolder.collectAsStateWithLifecycle()
    val filterNonMusicAudio by AppSettings.filterNonMusicAudio.collectAsStateWithLifecycle()
    val localMusicFolderUri by AppSettings.localMusicFolderUri.collectAsStateWithLifecycle()
    val clearScope = rememberCoroutineScope()
    var confirmClearAll by remember { mutableStateOf(false) }
    var usageRefresh by remember { mutableStateOf(0) }
    SearchableSettingsGroup(search, SettingsCategory.STORAGE) {
        // What the app is holding, before the controls that move any of it.
        // Two of these figures were nowhere in the app before: the song cache
        // is the one the system calls "Cache" and that clearing never seemed to
        // empty, and the downloads are tens of gigabytes the app never
        // mentioned at all. [usageRefresh] is bumped after a clear so the rows
        // drop to what is actually left.
        val breakdown by produceState<StorageUsage.CacheBreakdown?>(null, usageRefresh) {
            value = StorageUsage.cacheBreakdown(context)
        }
        val downloads by produceState<Long?>(null, usageRefresh) {
            value = StorageUsage.downloadsBytes(context)
        }
        val downloadsTitle = stringResource(R.string.storage_downloaded_music)
        row(downloadsTitle, "download", "music", "offline", "files") {
            SettingsRow(
                icon = Icons.Rounded.LibraryMusic,
                title = downloadsTitle,
                subtitle = stringResource(R.string.storage_downloaded_music_subtitle),
                value = downloads?.let(::formatBytes) ?: stringResource(R.string.storage_size_unknown),
            )
        }
        val songCacheRowTitle = stringResource(R.string.storage_song_cache)
        row(songCacheRowTitle, "cache", "offline", "stream") {
            SettingsRow(
                icon = Icons.Rounded.Storage,
                title = songCacheRowTitle,
                subtitle = stringResource(R.string.storage_song_cache_subtitle),
                value = breakdown?.let { formatBytes(it.songCache) },
            )
        }
        val appCacheRowTitle = stringResource(R.string.storage_app_cache)
        row(appCacheRowTitle, "cache", "artwork", "clips", "extensions") {
            SettingsRow(
                icon = Icons.Rounded.Cached,
                title = appCacheRowTitle,
                subtitle = stringResource(
                    R.string.storage_app_cache_subtitle,
                    breakdown?.let { formatBytes(it.imageCache) } ?: "—",
                    breakdown?.let { formatBytes(it.canvasClips) } ?: "—",
                    breakdown?.let { formatBytes(it.extensionFiles) } ?: "—",
                ),
                value = breakdown?.let { formatBytes(it.total) },
            )
        }
        val clearAllTitle = stringResource(R.string.clear_all_cache)
        row(clearAllTitle, "cache", "free space", "storage") {
            SettingsRow(
                icon = Icons.Rounded.DeleteSweep,
                title = clearAllTitle,
                subtitle = stringResource(R.string.clear_all_cache_subtitle),
                onClick = { confirmClearAll = true },
            )
        }
        val cacheUnlimited = AppSettings.UNLIMITED_CACHE_LIMIT_BYTES == cacheLimitBytes
        // The slider's last stop, one step past the largest fixed size, is
        // "Unlimited" — see [AppSettings.setAudioCacheLimitBytes].
        val cacheLimitMb = if (cacheUnlimited) CACHE_UNLIMITED_STOP_MB else (cacheLimitBytes / (1024 * 1024)).toInt()
        val unlimitedLabel = stringResource(R.string.song_cache_unlimited)
        val cacheLimitLabel = if (cacheUnlimited) unlimitedLabel else formatCacheSize(cacheLimitMb)
        val showCacheFolderTitle = stringResource(R.string.show_cache_folder)
        row(showCacheFolderTitle, "cache", "cached songs", "library", "folder") {
            SettingsRow(
                icon = Icons.Rounded.Cached,
                title = showCacheFolderTitle,
                subtitle = stringResource(R.string.show_cache_folder_subtitle),
                trailing = {
                    SettingsSwitch(
                        checked = showCacheFolder,
                        onCheckedChange = AppSettings::setShowCacheFolder,
                    )
                },
                onClick = { AppSettings.setShowCacheFolder(!showCacheFolder) },
            )
        }
        val songCacheLimitTitle = stringResource(R.string.song_cache_limit)
        row(songCacheLimitTitle, "cache", "space", "unlimited") {
            SliderRow(
                icon = Icons.Rounded.Storage,
                title = songCacheLimitTitle,
                subtitle = when {
                    cacheUnlimited -> stringResource(R.string.song_cache_unlimited_subtitle)
                    cacheLimitMb > CACHE_WARNING_MB ->
                        stringResource(R.string.song_cache_large_subtitle, cacheLimitLabel)
                    else -> stringResource(R.string.song_cache_limit_subtitle)
                },
                value = cacheLimitLabel,
                sliderValue = cacheLimitMb.toFloat(),
                onSliderValue = {
                    AppSettings.setAudioCacheLimitBytes(it.roundToInt().toLong() * 1024 * 1024)
                },
                valueRange = (AppSettings.DEFAULT_CACHE_LIMIT_BYTES / (1024 * 1024)).toFloat()..
                    CACHE_UNLIMITED_STOP_MB.toFloat(),
                steps = 19,
            )
        }
        val clearSongCacheTitle = stringResource(R.string.clear_song_cache)
        row(clearSongCacheTitle, "cache", "free space") {
            SettingsRow(
                icon = Icons.Rounded.DeleteSweep,
                title = clearSongCacheTitle,
                subtitle = stringResource(R.string.clear_song_cache_subtitle),
                onClick = { sheets.confirmClearSongCache = true },
            )
        }
        val clearImageCacheTitle = stringResource(R.string.clear_image_cache)
        row(clearImageCacheTitle, "cache", "artwork", "free space") {
            SettingsRow(
                icon = Icons.Rounded.DeleteSweep,
                title = clearImageCacheTitle,
                subtitle = stringResource(R.string.clear_image_cache_subtitle),
                onClick = {
                    val loader = SingletonImageLoader.get(context)
                    loader.memoryCache?.clear()
                    // Deleting up to the whole artwork cache is file I/O, so
                    // not on the main thread. Once asked for, it runs to the
                    // end in the process's own scope: leaving the page must not
                    // cancel it, not even while it is still waiting for an IO
                    // thread. Only the toast belongs to the page, and is
                    // skipped if the page has gone by the time it is done.
                    //
                    // A file Coil cannot delete surfaces as an IOException
                    // from clear(); it is reported in the toast rather than
                    // thrown, and the success toast is only shown on success.
                    //
                    // Anything else is a bug and is thrown from the process's
                    // own coroutine, the same whether or not the page is still
                    // open; it never completes `outcome`, so the page shows no
                    // toast for it.
                    val outcome = CompletableDeferred<IOException?>()
                    ProcessLifecycleOwner.get().lifecycleScope.launch(Dispatchers.IO) {
                        val failure = try {
                            loader.diskCache?.clear()
                            null
                        } catch (e: IOException) {
                            e
                        }
                        outcome.complete(failure)
                    }
                    clearScope.launch {
                        val failure = outcome.await()
                        val message = if (failure == null) {
                            context.getString(R.string.image_cache_cleared)
                        } else {
                            context.getString(
                                R.string.image_cache_clear_failed,
                                failure.message ?: context.getString(R.string.unknown_error),
                            )
                        }
                        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
                    }
                },
            )
        }
        val localMusicFolderTitle = stringResource(R.string.local_music_folder)
        row(localMusicFolderTitle, "folder", "offline", "files") {
            SettingsRow(
                icon = Icons.Rounded.Folder,
                title = localMusicFolderTitle,
                subtitle = remember(localMusicFolderUri) {
                    LocalMediaRepository.selectedFolderLabel(localMusicFolderUri)
                } ?: stringResource(R.string.all_audio_folders),
                onClick = { localMusicFolderPicker.launch(null) },
            )
        }
        if (localMusicFolderUri.isNotBlank()) {
            val useAllAudioFoldersTitle = stringResource(R.string.use_all_audio_folders)
            row(useAllAudioFoldersTitle, "folder") {
                SettingsRow(
                    icon = Icons.Rounded.LibraryMusic,
                    title = useAllAudioFoldersTitle,
                    subtitle = stringResource(R.string.use_all_audio_folders_subtitle),
                    onClick = { AppSettings.setLocalMusicFolderUri("") },
                )
            }
        }
        val filterNonMusicAudioTitle = stringResource(R.string.filter_non_music_audio)
        row(filterNonMusicAudioTitle, "podcast", "recording") {
            SettingsRow(
                icon = Icons.Rounded.FilterAlt,
                title = filterNonMusicAudioTitle,
                subtitle = stringResource(R.string.filter_non_music_audio_subtitle),
                trailing = {
                    SettingsSwitch(
                        checked = filterNonMusicAudio,
                        onCheckedChange = AppSettings::setFilterNonMusicAudio,
                    )
                },
                onClick = { AppSettings.setFilterNonMusicAudio(!filterNonMusicAudio) },
            )
        }
    }
    if (confirmClearAll) {
        ConfirmationAlert(
            title = stringResource(R.string.clear_all_cache_title),
            description = stringResource(R.string.clear_all_cache_warning),
            confirmLabel = stringResource(R.string.clear),
            holdToConfirm = true,
            onConfirm = {
                confirmClearAll = false
                clearScope.launch {
                    StorageUsage.clearEverything(context)
                    usageRefresh++
                    Toast.makeText(context, context.getString(R.string.cache_cleared), Toast.LENGTH_SHORT).show()
                }
            },
            onDismiss = { confirmClearAll = false },
        )
    }
}

/** Above this, the cache limit slider's subtitle warns rather than reassures. */
private const val CACHE_WARNING_MB = 2048

/**
 * Where the cache limit slider's "Unlimited" stop sits: one 512MB step past
 * [AppSettings.MAX_CACHE_LIMIT_BYTES], so the fixed sizes keep their positions.
 */
private const val CACHE_UNLIMITED_STOP_MB = 10 * 1024 + 512

/** "512 MB", "2 GB", "2.5 GB" — whichever reads more naturally at that size. */
private fun formatCacheSize(mb: Int): String {
    if (mb < 1024) return "$mb MB"
    val gb = mb / 1024f
    return if (gb == gb.toInt().toFloat()) "${gb.toInt()} GB" else "%.1f GB".format(Locale.ROOT, gb)
}

/** The same idea for a byte count: "480 MB", "5.66 GB", "12 KB". */
private fun formatBytes(bytes: Long): String = when {
    bytes < 1024 -> "$bytes B"
    bytes < 1024L * 1024 -> "${(bytes / 1024.0).roundToInt()} KB"
    bytes < 1024L * 1024 * 1024 -> "${(bytes / (1024.0 * 1024)).roundToInt()} MB"
    else -> "%.2f GB".format(Locale.ROOT, bytes / (1024.0 * 1024 * 1024))
}
