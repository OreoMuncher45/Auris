package com.music.bitchord

import com.music.bitchord.ui.player.LocalDrawerHost
import com.music.bitchord.ui.player.DrawerHostState
import com.music.bitchord.ui.player.DrawerHostOverlay
import com.music.bitchord.ui.components.AppConfirmation
import com.music.bitchord.ui.components.menu.LocalConfirmation
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.interaction.MutableInteractionSource
import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.View
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.ReportDrawnWhen
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.mutableFloatStateOf
import androidx.core.content.ContextCompat
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.foundation.layout.windowInsetsTopHeight
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.LocalOverscrollFactory
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.IosShare
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Radio
import androidx.compose.material.icons.rounded.Sort
import androidx.compose.material.icons.rounded.Upgrade
import com.music.bitchord.data.listentogether.ServerConnectionState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import com.music.bitchord.ui.LocalPageHidden
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.SnapshotMutationPolicy
import androidx.compose.runtime.Stable
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.focus.focusProperties
import androidx.compose.foundation.focusGroup
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.music.bitchord.auth.DiscordLoginScreen
import com.music.bitchord.auth.GoogleAccountSession
import com.music.bitchord.auth.WebSessionMode
import com.music.bitchord.auth.YtMusicLoginScreen
import com.music.bitchord.data.AppAnnouncements
import com.music.bitchord.data.AppUpdateChecker
import com.music.bitchord.data.LocalMediaRepository
import com.music.bitchord.data.sources.mornye.InstalledSflx
import com.music.bitchord.data.sources.mornye.SflxCatalog
import com.music.bitchord.data.listentogether.JamInviteLink
import com.music.bitchord.data.listentogether.ListenTogether
import com.music.bitchord.data.listentogether.partyQueueIndexOf
import com.music.bitchord.data.NerdStats
import com.music.bitchord.data.TrackLog
import com.music.bitchord.data.innertube.InnertubeParser
import com.music.bitchord.data.model.BrowseType
import com.music.bitchord.data.model.HomeShelf
import com.music.bitchord.data.model.LikeStatus
import com.music.bitchord.data.model.PlaybackSourceType
import com.music.bitchord.data.model.SearchFilter
import com.music.bitchord.data.model.SearchResult
import com.music.bitchord.data.model.ShelfItem
import com.music.bitchord.data.model.DetailPage
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.asSpotifyQueueRow
import com.music.bitchord.data.model.asSpotifyQueueRows
import com.music.bitchord.data.model.isUnresolvedSpotify
import com.music.bitchord.data.model.UiState
import com.music.bitchord.data.model.UserPlaylist
import com.music.bitchord.data.model.EntityType
import com.music.bitchord.data.model.SearchHistoryEntity
import com.music.bitchord.ui.onboarding.OnboardingState
import com.music.bitchord.ui.onboarding.SetupWizard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import com.music.bitchord.data.model.durationMillis
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.data.settings.HomeProvider
import com.music.bitchord.ui.components.ArtworkFlightLayer
import com.music.bitchord.ui.components.SflxInstallDialog
import com.music.bitchord.ui.components.SflxSettingsDialog
import com.music.bitchord.ui.components.SingSheet
import com.music.bitchord.ui.components.cancelArtworkFlight
import com.music.bitchord.data.settings.LibrarySort
import com.music.bitchord.data.settings.ThemeMode
import com.music.bitchord.ui.components.AccountMenu
import com.music.bitchord.ui.components.SpotifyImportAlert
import com.music.bitchord.ui.screens.AccountAndScrobblingScreen
import com.music.bitchord.ui.screens.DiscordDialog
import com.music.bitchord.ui.screens.DiscordDialogHost
import com.music.bitchord.ui.screens.DiscordScreen
import com.music.bitchord.ui.screens.EqualizerScreen
import com.music.bitchord.ui.screens.HistoryScreen
import com.music.bitchord.ui.screens.LibraryReplayEntry
import com.music.bitchord.ui.screens.libraryDeviceItems
import com.music.bitchord.ui.screens.SPOTIFY_BROWSE_ID
import com.music.bitchord.ui.screens.libraryLinks
import com.music.bitchord.ui.screens.CACHE_FOLDER_BROWSE_ID
import com.music.bitchord.ui.screens.ListenTogetherScreen
import com.music.bitchord.ui.screens.PartyServerEditor
import com.music.bitchord.data.audiobook.Audiobook
import com.music.bitchord.data.audiobook.AudiobookChapter
import com.music.bitchord.ui.screens.QuickPicksScreen
import com.music.bitchord.ui.screens.ContinueListeningScreen
import com.music.bitchord.ui.screens.SettingsScreen
import com.music.bitchord.ui.screens.UnreleasedTracksOverlay
import com.music.bitchord.ui.screens.SourceEditorAlert
import com.music.bitchord.ui.screens.SourcesScreen
import com.music.bitchord.data.sources.TrackMatcher
import com.music.bitchord.auth.SpotifyLoginScreen
import com.music.bitchord.ui.screens.SpotifyCanvasAuthScreen
import com.music.bitchord.ui.screens.SpotifyLibraryScreen
import com.music.bitchord.data.spotify.SPOTIFY_PAGE_PREFIX
import com.music.bitchord.playback.AudioCache
import com.music.bitchord.playback.LinkRequest
import com.music.bitchord.playback.MusicLink
import com.music.bitchord.playback.OriginalVersion
import com.music.bitchord.playback.PlayerDeepLink
import com.music.bitchord.playback.QueueBuilder
import com.music.bitchord.playback.QueueCoordinator
import com.music.bitchord.playback.QueueEdits
import com.music.bitchord.playback.clearUserQueueRows
import com.music.bitchord.playback.moveQueueRowsToUser
import com.music.bitchord.playback.removeQueueRows
import com.music.bitchord.playback.restoreQueueRows
import com.music.bitchord.ui.player.LocalQueueEditing
import com.music.bitchord.ui.player.MusicVideoEngine
import com.music.bitchord.ui.player.QueueBulkAction
import com.music.bitchord.ui.player.QueueEditing
import com.music.bitchord.ui.player.QueueUndoKind
import com.music.bitchord.ui.player.QueueUndoNotice
import com.music.bitchord.playback.QueueCoordinator.asQueueEntry
import com.music.bitchord.playback.QueueShuffle
import com.music.bitchord.playback.QueueSource
import com.music.bitchord.playback.cast.CastController
import com.music.bitchord.data.model.QueueTier
import com.music.bitchord.playback.autoplayEnabledFor
import com.music.bitchord.playback.autoplaySectionStart
import com.music.bitchord.playback.beginRadioQueue
import com.music.bitchord.playback.claimedDurationMs
import com.music.bitchord.playback.commitRadioQueue
import com.music.bitchord.playback.fromAutoplay
import com.music.bitchord.playback.hasYouTubeOriginal
import com.music.bitchord.playback.loadAutoplayTracks
import com.music.bitchord.playback.playSongs
import com.music.bitchord.playback.toMediaItem
import com.music.bitchord.playback.toSong
import com.music.bitchord.playback.toDirectYouTubeMediaItem
import com.music.bitchord.playback.toggleAutoplay
import com.music.bitchord.playback.toggleShuffle
import com.music.bitchord.playback.UpgradeOutcome
import com.music.bitchord.playback.upgradeQuality
import com.music.bitchord.playback.revertToOriginal
import com.music.bitchord.playback.swapToVersion
import com.music.bitchord.playback.smart.VersionAudioAligner
import com.music.bitchord.download.DownloadSession
import com.music.bitchord.download.DownloadStore
import com.music.bitchord.download.MediaTagger
import com.music.bitchord.download.DownloadTarget
import com.music.bitchord.download.Downloads
import com.music.bitchord.ui.components.BrowseActionsSheet
import com.music.bitchord.ui.components.BrowseTarget
import com.music.bitchord.ui.components.LocalCollectionActions
import com.music.bitchord.ui.components.ConfirmationAlert
import com.music.bitchord.ui.components.DownloadManagerSheet
import com.music.bitchord.ui.components.PlaylistPickerSheet
import com.music.bitchord.ui.components.PodcastEpisodeSheet
import com.music.bitchord.ui.components.FolderPickerSheet
import com.music.bitchord.ui.components.ReorderPlaylistSheet
import com.music.bitchord.ui.components.LongPressOrigin
import com.music.bitchord.ui.components.MenuOrigin
import androidx.compose.ui.text.font.FontWeight
import com.music.bitchord.ui.components.menu.MenuTokens
import com.music.bitchord.ui.components.menu.LocalMenuInteractive
import com.music.bitchord.ui.components.menuOriginOf
import com.music.bitchord.ui.components.rememberMenuButtonOrigin
import com.music.bitchord.ui.components.menu.MenuChoiceRow
import com.music.bitchord.ui.components.menu.AnchoredItemMenu
import com.music.bitchord.ui.components.menu.AppSheet
import com.music.bitchord.ui.components.menu.LocalMenuHost
import com.music.bitchord.ui.components.menu.MenuHostOverlay
import com.music.bitchord.ui.components.menu.MenuHostState
import com.music.bitchord.ui.components.menu.LocalSheetHost
import com.music.bitchord.ui.components.menu.SheetHostOverlay
import com.music.bitchord.ui.components.menu.SheetHostState
import com.music.bitchord.ui.components.menu.DialogHostOverlay
import com.music.bitchord.ui.components.menu.DialogHostState
import com.music.bitchord.ui.components.menu.LocalDialogHost
import com.music.bitchord.ui.components.menu.MenuHeader
import androidx.compose.ui.geometry.Rect
import com.music.bitchord.ui.components.SongActionsPresentation
import com.music.bitchord.ui.components.SongActionsSheet
import com.music.bitchord.ui.components.HeldContextMenu
import com.music.bitchord.ui.components.HeldItem
import androidx.media3.session.MediaController
import com.music.bitchord.playback.QualityUpgrade
import com.music.bitchord.playback.StreamChoice
import com.music.bitchord.playback.rememberMediaController
import com.music.bitchord.playback.rememberPlayerReads
import com.music.bitchord.playback.setQueueDragActive
import com.music.bitchord.ui.MainViewModel
import com.music.bitchord.ui.SearchSource
import com.music.bitchord.ui.components.BottomFadeScrim
import com.music.bitchord.ui.components.FloatingBarsTapGuard
import com.music.bitchord.ui.components.BottomTab
import com.music.bitchord.ui.components.FLOATING_BAR_MAX_WIDTH
import com.music.bitchord.ui.components.FloatingBottomBar
import com.music.bitchord.ui.components.GlassFoldingNavBar
import com.music.bitchord.ui.components.GlassNavBar
import com.music.bitchord.ui.components.NavSearchState
import com.music.bitchord.ui.components.floatingtabbar.FloatingTabBarScrollConnection
import com.music.bitchord.ui.components.floatingtabbar.rememberFloatingTabBarScrollConnection
import com.music.bitchord.ui.components.FrostedTopBar
import com.music.bitchord.ui.components.GlassMotion
import com.music.bitchord.ui.components.LocalAppBackdrop
import com.music.bitchord.ui.components.LocalAppBackdropFrozen
import com.music.bitchord.ui.components.LocalLiquidGlassEnabled
import com.music.bitchord.ui.components.GlassEffectConfig
import com.music.bitchord.ui.components.GlassStyle
import com.music.bitchord.ui.components.LocalGlassEffectConfig
import com.music.bitchord.ui.components.backdrop.backdrops.LayerBackdrop
import com.music.bitchord.ui.components.backdrop.backdrops.layerBackdrop
import com.music.bitchord.ui.components.backdrop.backdrops.rememberLayerBackdrop
import com.music.bitchord.ui.components.isGlassAllowed
import com.music.bitchord.ui.components.isGlassSupported
import com.music.bitchord.data.sources.SourceConfig
import com.music.bitchord.data.sources.SourceKind
import com.music.bitchord.data.sources.SourceRegistry
import com.music.bitchord.ui.components.ListenBrainzTokenAlert
import com.music.bitchord.ui.components.MiniPlayer
import com.music.bitchord.ui.components.QueueActionNotice
import com.music.bitchord.ui.components.QueueActionNoticeHost
import com.music.bitchord.ui.components.TopBarAccountButton
import com.music.bitchord.ui.screens.SegmentedControl
import com.music.bitchord.ui.components.SearchField
import com.music.bitchord.sharedui.resources.Res as SharedRes
import com.music.bitchord.sharedui.resources.podcasts
import com.music.bitchord.sharedui.resources.search_hint
import com.music.bitchord.sharedui.resources.search_library_hint
import com.music.bitchord.ui.components.TopBarDownloadButton
import com.music.bitchord.ui.components.topBarContentPadding
import com.music.bitchord.ui.components.AppLanguageDialog
import com.music.bitchord.ui.components.TranslationLanguageDialog
import com.music.bitchord.ui.components.LyricsSourcesDialog
import com.music.bitchord.ui.components.ServerEditorHost
import com.music.bitchord.ui.components.AnnouncementDialog
import com.music.bitchord.ui.components.UpdateAvailableDialog
import com.music.bitchord.ui.components.WebDavConflictAlert
import com.music.bitchord.ui.components.FieldConfig
import com.music.bitchord.ui.icons.BitChordIcons
import androidx.media3.common.Player
import com.music.bitchord.data.YtMusicRepository
import com.music.bitchord.ui.player.HardwareVolume
import com.music.bitchord.ui.player.ListenTogetherMembersSheet
import com.music.bitchord.ui.player.NowPlayingScreen
import com.music.bitchord.ui.player.VideoConversionPrompt
import com.music.bitchord.ui.player.PlayerPlatform
import com.music.bitchord.ui.components.VolumeHud
import com.music.bitchord.ui.components.VolumeHudOverlay
import com.music.bitchord.ui.player.PlayerSheetMotion
import com.music.bitchord.ui.player.PlayerPanelHost
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.foundation.layout.offset
import com.music.bitchord.ui.components.MiniPlayerPull
import androidx.compose.ui.layout.onSizeChanged
import com.music.bitchord.ui.player.PlayerDock
import com.music.bitchord.ui.screens.DetailScreen
import com.music.bitchord.ui.screens.AudiobookScreen
import com.music.bitchord.ui.screens.AudiobooksScreen
import com.music.bitchord.ui.screens.ItunesPodcastScreen
import com.music.bitchord.ui.screens.ExploreScreen
import com.music.bitchord.ui.screens.PodcastsScreen
import com.music.bitchord.ui.screens.LocalMusicScreen
import com.music.bitchord.ui.screens.HomeScreen
import com.music.bitchord.ui.screens.LibraryGridPage
import com.music.bitchord.ui.screens.LibraryScreen
import com.music.bitchord.ui.screens.LibrarySegment
import com.music.bitchord.ui.screens.MoodGenrePlaylistsScreen
import com.music.bitchord.ui.screens.RadioScreen
import com.music.bitchord.ui.screens.SearchScreen
import com.music.bitchord.data.settings.SongSort
import com.music.bitchord.ui.replay.ReplayScreen
import com.music.bitchord.ui.replay.cards
import com.music.bitchord.ui.replay.ReplayShareSheet
import com.music.bitchord.ui.replay.ReplayStories
import com.music.bitchord.ui.replay.ReplayStoryPage
import com.music.bitchord.ui.replay.rememberReplayState
import com.music.bitchord.ui.theme.BitChordTheme
import com.music.bitchord.ui.theme.rememberArtworkPalette
import com.music.bitchord.data.canvas.AppleArtistArtRepository
import com.music.bitchord.data.canvas.keyColors
import com.music.bitchord.ui.theme.SystemBarIcons
import com.music.bitchord.ui.utils.rememberIosOverscrollFactory
import com.music.bitchord.ui.performance.resolvePerformanceRefreshRate
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import java.util.Locale

/** A full first screen of a native YouTube Music radio before AutoPlay tops it up. */
/** How much of an artist page's header scrolls away before the top fade begins. */
private const val TOP_FADE_START = 0.55f

/** How much of the header's height the fade takes to reach full strength. */
private const val TOP_FADE_RAMP = 0.3f

private const val INITIAL_RADIO_TRACKS = 24

/**
 * Blur radius for the frosted glass mode — BitChord's own value. Deeper than
 * the liquid material's 3dp because frosted glass has no lens to carry the
 * refraction, and the heavier blur is what gives it its soft, matte look.
 */
private const val FROST_GLASS_BLUR_DP = 16f

/**
 * The activity a context belongs to, however many times it is wrapped.
 *
 * A composable's context is usually the activity itself, but it can be a
 * themed wrapper around it — and the window this app hides its status bar on
 * is the activity's, not the wrapper's.
 */
private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

internal fun shouldSkipAfterDislike(
    previousStatus: LikeStatus,
    targetVideoId: String,
    currentVideoId: String?,
): Boolean = previousStatus != LikeStatus.DISLIKE && targetVideoId == currentVideoId


class MainActivity : AppCompatActivity() {
    /**
     * The volume keys, when the app is the thing holding the level.
     *
     * Android's keys move the system media stream, and on a bit-perfect
     * route the system mixer is out of the way: the level is the app's own
     * gain, or the DAC's own control, and neither of them is anything the
     * system's stream volume can reach. Android pins that stream at maximum
     * when a USB DAC attaches, so the keys do nothing at all there.
     *
     * So they are read here and answered by whoever holds the level — see
     * [HardwareVolume]. Everywhere else they are left to Android, which
     * knows how to move the system mixer.
     */
    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        if (event.action == android.view.KeyEvent.ACTION_DOWN) {
            val up = when (event.keyCode) {
                android.view.KeyEvent.KEYCODE_VOLUME_UP -> true
                android.view.KeyEvent.KEYCODE_VOLUME_DOWN -> false
                else -> null
            }
            if (up != null) {
                val before = AppSettings.playerVolume.value
                val level = HardwareVolume.levelForKey(up)
                if (level != null) {
                    // Through the same door the slider uses, so the bar in the
                    // player and the level on the wire are one level.
                    PlayerPlatform.host.volume.set(level)
                    // Android's own panel is not shown for a key the app takes,
                    // so the app shows the level itself.
                    VolumeHud.pulse(direction = if (up) 1 else -1, atLimit = level == before)
                    return true
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // Before the composition, so a cold launch from a widget's artwork has
        // the request already standing by the time BitChordApp first reads it.
        PlayerDeepLink.consume(intent)
        JamInviteLink.consume(intent)
        // Likewise for a link tapped or shared from another app — see [MusicLink].
        MusicLink.consume(intent)
        setContent {
            val theme by AppSettings.themeMode.collectAsStateWithLifecycle()
            val highPerformance by AppSettings.highPerformanceMode.collectAsStateWithLifecycle()
            val liquidGlassEnabled by AppSettings.liquidGlass.collectAsStateWithLifecycle()
            val liquidGlassIntensity by AppSettings.liquidGlassIntensity.collectAsStateWithLifecycle()
            val glassPerformance by AppSettings.glassPerformance.collectAsStateWithLifecycle()
            val iosOverscrollFactory = rememberIosOverscrollFactory()
            val performanceRefreshRate by AppSettings.performanceRefreshRate.collectAsStateWithLifecycle()
            // The first-run flow, and how far in its sheet has come — the app
            // behind shrinks off the same number. Asked of the store rather
            // than remembered, so the developer row's "show me that again"
            // works without a restart.
            var showOnboarding by remember { mutableStateOf(OnboardingState.shouldShow(this@MainActivity)) }
            var onboardingReveal by remember { mutableFloatStateOf(0f) }
            val replayOnboarding by OnboardingState.replay.collectAsStateWithLifecycle()
            LaunchedEffect(replayOnboarding) {
                if (replayOnboarding) {
                    onboardingReveal = 0f
                    showOnboarding = true
                    OnboardingState.replayHandled()
                }
            }
            // Leaving the flow leaves the app the size it was, however it was
            // left: a finished flow, a skipped one, or a back press.
            LaunchedEffect(showOnboarding) {
                if (!showOnboarding) onboardingReveal = 0f
            }
            val composeView = LocalView.current
            LaunchedEffect(highPerformance, performanceRefreshRate, composeView) {
                applyPerformanceMode(highPerformance, performanceRefreshRate, composeView)
            }
            // The status bar is the player's business and nobody else's: it is
            // taken off the player's own window while the player is up, and
            // put back when the player leaves — see
            // [com.music.bitchord.ui.theme.HideStatusBar]. The activity's
            // window is never touched, so nothing outside the player re-lays
            // out when the bar comes and goes.
            val darkTheme = when (theme) {
                ThemeMode.SYSTEM -> isSystemInDarkTheme()
                ThemeMode.LIGHT -> false
                ThemeMode.DARK -> true
            }
            BitChordTheme(darkTheme = darkTheme) {
                // The glass surfaces sample this layer, and a layer records only
                // what is drawn into it — which, for BitChord, is a page that
                // paints no background of its own. Everywhere a page is not
                // showing artwork the recording is transparent, so the glass had
                // nothing to blur there and you saw straight through it to the
                // sharp page underneath: album art came through the bar blurred
                // and text came through it untouched. The window's background is
                // the floor the pages have always been drawn against, so it is
                // laid down here too and the recording is opaque like the screen.
                val windowBackground = MaterialTheme.colorScheme.background
                val paintBackdrop: ContentDrawScope.() -> Unit = remember(windowBackground) {
                    {
                        drawRect(windowBackground)
                        drawContent()
                    }
                }
                val appBackdrop = rememberLayerBackdrop(onDraw = paintBackdrop)
                // The one anchored menu any screen can ask for — the shared
                // ones included, which can't call the Android menu directly.
                // Drawn last among the root's overlays (see RootOverlays).
                val menuHost = remember { MenuHostState() }
                // The one in-place sheet a screen not on top of everything
                // asks for (Settings): drawn by the root, under the menus.
                val sheetHost = remember { SheetHostState() }
                // And the one dialog: drawn by the root over everything.
                val dialogHost = remember { DialogHostState() }
                // And the player's drawers (audio output, Automix, lyrics…):
                // drawn by the root too, so they keep their exit.
                val drawerHost = remember { DrawerHostState() }
                CompositionLocalProvider(
                    LocalDrawerHost provides drawerHost,
                    LocalMenuHost provides menuHost,
                    LocalSheetHost provides sheetHost,
                    LocalDialogHost provides dialogHost,
                    LocalConfirmation provides AppConfirmation,
                    LocalOverscrollFactory provides iosOverscrollFactory,
                    LocalLiquidGlassEnabled provides liquidGlassEnabled,
                    // The engine's own defaults (see [GlassEffectConfig]) with
                    // every effect parameter multiplied by the Liquid Glass
                    // intensity setting: 100% is identical to the no-arg
                    // config, and each step down is the same material cheaper
                    // to render — the low-end lever against the sheet-swipe
                    // glass jank. Dispersion stays off at any intensity.
                    // Frosted mode (BitChord's "Better Performance for Glass")
                    // swaps the material rather than scaling it: the same tint,
                    // rim, shadow and motion, but a deeper blur and no lens
                    // pass. The liquid blur itself is untouched, so switching
                    // the option back restores exactly what was there before.
                    LocalGlassEffectConfig provides GlassEffectConfig(
                        style = if (glassPerformance) GlassStyle.FROSTED else GlassStyle.LIQUID,
                        blurRadius = if (glassPerformance) {
                            FROST_GLASS_BLUR_DP
                        } else {
                            3f * liquidGlassIntensity
                        },
                        lensHeight = 0.60f * liquidGlassIntensity,
                        lensAmount = 0.69f * liquidGlassIntensity,
                        chromaticAberration = false,
                        highlightOpacity = 0.55f * liquidGlassIntensity,
                        surfaceOpacity = 0.5f * liquidGlassIntensity,
                        vibrancy = 2f * liquidGlassIntensity,
                    ),
                    LocalAppBackdrop provides appBackdrop,
                    // The nav clock is read in the draw phase, so this can be
                    // a plain lambda: it answers "is anything moving behind
                    // the glass right now", and the glass asks that on every
                    // frame it draws.
                    //
                    // The page's own scroll is in it: a scroll moves the very
                    // content every glass surface samples, so without it each
                    // scroll frame paid a full backdrop re-record for surfaces
                    // nobody reads mid-scroll.
                    LocalAppBackdropFrozen provides {
                        GlassMotion.nav.frozen() || GlassMotion.scroll.frozen()
                    },
                ) {
                // The window's width, measured rather than asked for.
                //
                // `Configuration.screenWidthDp` is the wrong question here: in a
                // freeform or desktop window it can report the display rather
                // than the window it is actually in, and it lands a beat late
                // when that window is dragged. The layout downstream splits in
                // two on the strength of this number and sizes both halves from
                // it, so a stale one is a player pane sized for a window that no
                // longer exists and a page squeezed to a sliver to pay for it.
                // A measured constraint cannot be stale — it is the very width
                // the split is about to be laid out in.
                BoxWithConstraints(Modifier.fillMaxSize()) {
                    // Read here, where the constraint scope is the receiver: the
                    // shapes below are drawn inside BoxScope, which cannot see
                    // them.
                    val windowWidth = maxWidth
                    val windowHeight = maxHeight
                    // The first-run flow, over the app rather than instead of
                    // it: the library is already loading behind the sheet, so
                    // the listener who finishes it lands on a home that is
                    // ready rather than on a spinner they have just earned.
                    //
                    // The app behind is scaled and rounded as the sheet rises —
                    // the same gesture the player makes over the library — and
                    // the two read the one progress value, so they cannot move
                    // apart.
                    Box(
                        Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                val p = onboardingReveal
                                val scale = 1f - 0.06f * p
                                scaleX = scale
                                scaleY = scale
                                translationY = -size.height * 0.02f * p
                                clip = true
                                shape = RoundedCornerShape((30f * p).dp)
                            },
                    ) {
                        BitChordApp(
                            darkTheme = darkTheme,
                            windowWidth = windowWidth,
                            windowHeight = windowHeight,
                            appBackdrop = appBackdrop,
                            setupUp = showOnboarding,
                        )
                    }
                    if (showOnboarding) {
                        SetupWizard(
                            onFinished = { showOnboarding = false },
                            onReveal = { onboardingReveal = it },
                        )
                    }
                }
                }
            }
        }
    }

    /**
     * Requests a window refresh rate without forcing a display mode or
     * resolution. Android may still lower it for temperature, battery state or
     * hardware limits, which is why Settings describes this as a preference.
     */
    private fun applyPerformanceMode(enabled: Boolean, refreshRate: Int, composeView: View) {
        val supportedRefreshRate = composeView.display.resolvePerformanceRefreshRate(refreshRate)
        window.attributes = window.attributes.apply {
            preferredRefreshRate = if (enabled) supportedRefreshRate.toFloat() else 0f
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            window.setFrameRatePowerSavingsBalanced(!enabled)
            composeView.requestedFrameRate = if (enabled) {
                supportedRefreshRate.toFloat()
            } else {
                View.REQUESTED_FRAME_RATE_CATEGORY_DEFAULT
            }
        }
    }

    /**
     * The other half of the relay. This activity is `singleTask`, so once it is
     * running a second tap on the widget does not rebuild anything — it arrives
     * here, and [onCreate] never runs again.
     */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // Replaces what getIntent() returns, so the extra this consumes is the
        // one that just arrived and not the one the task was started with.
        setIntent(intent)
        PlayerDeepLink.consume(intent)
        JamInviteLink.consume(intent)
        MusicLink.consume(intent)
    }
}

/**
 * The screen's root surface.
 *
 * This exists so [BitChordApp]'s body reaches Compose as a lambda rather than
 * through an inlined `Box`: inlined, the whole screen ended up in one method
 * and crossed the JVM's 64 KB limit. The wrapper does the same layout, but a
 * non-inline lambda is compiled separately, which keeps the caller small.
 */

/**
 * Runs [content] as a restart scope of its own.
 *
 * State read directly in a big composable's body invalidates the whole body.
 * Read inside this lambda, it invalidates the lambda alone — which is how a
 * value that flips often (play/pause, buffering) is kept from recomposing
 * everything around the one widget that shows it.
 */
@Composable
private fun IsolatedScope(content: @Composable () -> Unit) = content()

@Composable
private fun AppRootBox(content: @Composable BoxScope.() -> Unit) {
    Box(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        content()
    }
}

// Internal, not private, for RootRecomposeOnPageAppendTest only.
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BitChordApp(
    darkTheme: Boolean,
    /** The width of the window this is laid out in — see the call site. */
    windowWidth: Dp,
    /**
     * The window's height, measured the same way and for the same reason as
     * [windowWidth] — and needed alongside it for exactly one thing: telling
     * a portrait window apart from a landscape one. Width alone can't; a
     * big tablet's portrait width comfortably clears a phone's landscape
     * width, so the two-column player (see [landscapePlayerAvailable])
     * would fire in portrait too if it only ever asked about width.
     */
    windowHeight: Dp,
    appBackdrop: LayerBackdrop,
    /**
     * Whether the setup flow is up over the app. The launch popups wait for
     * it: they are drawn in this window, under the flow, and a sheet up there
     * keeps the focus, so the flow's own fields could not take it.
     */
    setupUp: Boolean = false,
    viewModel: MainViewModel = viewModel(),
    // Parameters only so the recomposition probe can open a page; the app
    // always takes the defaults.
    nav: RootNav = rememberSaveable(saver = RootNav.Saver) { RootNav() },
    sheets: RootSheets = remember { RootSheets() },
) {
    val context = LocalContext.current
    // Podcasts can be switched off entirely — no tab, no shelves, no search
    // filter. See AppSettings.podcastsEnabled.
    val podcastsEnabledState = AppSettings.podcastsEnabled.collectAsStateWithLifecycle()
    val podcastsEnabled by podcastsEnabledState
    /**
     * Whether the player's sheet is up. The player is always a full-screen
     * take-over raised over the page, on every window size — the library
     * stays full-screen behind a mini player rather than losing a lane to a
     * permanent pane.
     */
    var showNowPlaying by remember { mutableStateOf(false) }
    // Where the two ends of opening and closing the player meet: the mini
    // player's cover reports itself here, the sheet its offset, and the player
    // flies its artwork between them — see [PlayerDock].
    val playerDock = remember { PlayerDock() }
    // Who moves the player sheet when the app does rather than M3: a tap's
    // open, the pull up from the mini player, and every close — see
    // [PlayerSheetMotion].
    val playerSheetScope = rememberCoroutineScope()
    val playerSheetMotion = remember {
        PlayerSheetMotion(
            scope = playerSheetScope,
            dock = playerDock,
            shown = { showNowPlaying },
            setShown = { showNowPlaying = it },
        )
    }
    playerSheetMotion.windowInfo = LocalWindowInfo.current
    // "Reduce animation" keeps the player as it always was: M3's own slide up
    // and down, its own scrim and window animations, no pull from the mini
    // player and no artwork flying between the two. Everything below that
    // takes part in the docking asks for [activeDock] / this, never for the
    // dock or the motion directly.
    val reducePlayerMotion by AppSettings.reduceAnimation.collectAsStateWithLifecycle()
    playerSheetMotion.flingVelocity = with(LocalDensity.current) { PLAYER_PULL_FLING_VELOCITY.toPx() }
    // How the app takes the player down, whatever for: a back press, or a page
    // opened from inside it. Set straight to false, the sheet left in one frame
    // on its window's own exit animation — the old fast drop, with a copy of the
    // artwork slipping down out of the mini player's cover after it.
    val dismissPlayer: () -> Unit = {
        if (reducePlayerMotion) showNowPlaying = false else playerSheetMotion.close()
    }
    // The far end of the relay from a widget's artwork. Cleared here rather than
    // where it was set, so the request is spent by being served — see
    // [PlayerDeepLink.handled]. The sheet itself is gated on there being a track,
    // so on a cold launch this simply arms it and it opens as the controller
    // connects.
    val openPlayerRequested by PlayerDeepLink.pending.collectAsStateWithLifecycle()
    LaunchedEffect(openPlayerRequested) {
        if (openPlayerRequested) {
            showNowPlaying = true
            PlayerDeepLink.handled()
        }
    }
    val audiobookQueryState = rememberSaveable { mutableStateOf("") }
    var audiobookQuery by audiobookQueryState

    /**
     * A track's menu from anywhere but the player — the menu without the
     * player's rows: lifted out of the list when it was a hold, hung off the
     * ⋮ when it was a tap.
     */
    val openSongMenu: (Song) -> Unit = { song ->
        sheets.songMenu.fromPlayer = false
        sheets.songMenu.fromQueue = false
        sheets.songMenu.fromHistory = false
        sheets.songMenu.origin = LongPressOrigin.consume()
        sheets.songMenu.anchor = MenuOrigin.consume()
        sheets.songMenu.song = song
    }
    /** Holding a History row: the same menu, plus "Remove from history" when the row can be removed. */
    val openHistorySongMenu: (Song) -> Unit = { song ->
        openSongMenu(song)
        sheets.songMenu.fromHistory = true
    }
    /** An album or playlist's menu: the held card's popup, or hung off the ⋯ that was tapped. */
    val openBrowseMenu: (BrowseTarget) -> Unit = { target ->
        sheets.browseMenu.origin = LongPressOrigin.consume()
        sheets.browseMenu.anchor = MenuOrigin.consume()
        sheets.browseMenu.target = target
    }
    val autoplay by AppSettings.autoplay.collectAsStateWithLifecycle()
    // The party as the root sees it (see [PartyHeadPolicy]). The state is
    // republished for every heartbeat, pong and member sighting while a party
    // plays, and read whole here each one recomposed this whole composable.
    val partyStateSource = ListenTogether.state.collectAsStateWithLifecycle()
    val partyState = remember(partyStateSource) {
        derivedStateOf(PartyHeadPolicy) { partyStateSource.value }
    }.value
    // The same answer the playback service acts on, rather than a second one
    // derived here — see [autoplayEnabledFor]. Drawing the local preference in
    // a party made the toggle lie in both directions: a listener whose own
    // switch was on sat under "AutoPlay on" in a party that had it off, got no
    // suggestions, and pressing the button appeared to do nothing, because it
    // turned the party's setting on while the label already said so.
    val autoplayEnabled = autoplayEnabledFor(partyState, autoplay)
    var searchVisualActive by rememberSaveable { mutableStateOf(false) }
    var searchKeyboardActive by rememberSaveable { mutableStateOf(false) }
    val searchNavFocus = remember { FocusRequester() }
    // Invalidates an in-flight radio lookup when a later play request wins.
    var playRequestGeneration by remember { mutableIntStateOf(0) }
    // Starting radio from the item already playing must not replace that media
    // item just to add UI metadata. This temporary label covers that seed; all
    // following radio items carry radioName in their MediaItem extras.
    var activeRadioSeed by remember { mutableStateOf<Pair<String, String>?>(null) }


    val homeState by viewModel.home.collectAsStateWithLifecycle()
    // Time to full display is the home page with shelves on it, not the
    // skeleton: reported once, on the first frame with shelves on it — last
    // launch's cached page when there is one, the fresh feed otherwise — so
    // `Fully drawn` in logcat (and Macrobenchmark's TTFD) is the number a
    // listener waits for. A no-op on every later frame.
    ReportDrawnWhen { homeState is UiState.Success }
    // The podcast pages that sit over the feed — see [PodcastUiState].
    val podcastUi = remember { PodcastUiState() }
    // Podcasts switched off while their page is open: the tab is gone, so the
    // page it led to goes with it. Home is where the app starts, and a tab
    // that cannot be reached is not a tab anybody can stay on.
    LaunchedEffect(podcastsEnabled) {
        if (!podcastsEnabled) {
            if (nav.selectedTab == TAB_PODCASTS) {
                nav.selectedTab = TAB_HOME
                podcastUi.showContinueListening = false
                podcastUi.episodeMenu = null
            }
            // A search left on the podcasts filter would keep asking Apple's
            // catalogue for an answer nobody can see any more.
            if (viewModel.filter.value == SearchFilter.PODCASTS) {
                viewModel.onFilterChange(SearchFilter.ALL)
            }
        }
    }
    // The Unreleased section switched off while it was the filter on screen:
    // the pill goes with it, so the search cannot stay on a filter that is
    // no longer offered.
    val unreleasedEnabled by AppSettings.unreleasedSearchEnabled.collectAsStateWithLifecycle()
    LaunchedEffect(unreleasedEnabled) {
        if (!unreleasedEnabled && viewModel.filter.value == SearchFilter.UNRELEASED) {
            viewModel.onFilterChange(SearchFilter.ALL)
        }
    }
    val flowStatusState = viewModel.flowStatus.collectAsStateWithLifecycle()
    val flowStatus by flowStatusState
    val homeFlowVisible by AppSettings.homeFlowVisible.collectAsStateWithLifecycle()
    val playerAccentColor by AppSettings.playerAccentColor.collectAsStateWithLifecycle()
    val transportSmoothness by AppSettings.transportSmoothness.collectAsStateWithLifecycle()
    val aiArtists by AppSettings.aiArtists.collectAsStateWithLifecycle()
    val playerSeekbarColor by AppSettings.playerSeekbarColor.collectAsStateWithLifecycle()
    val playerTextColor by AppSettings.playerTextColor.collectAsStateWithLifecycle()
    val playerLyricsColor by AppSettings.playerLyricsColor.collectAsStateWithLifecycle()
    val playerLyricsButtonsColor by AppSettings.playerLyricsButtonsColor.collectAsStateWithLifecycle()
    val playerLyricsSourceColor by AppSettings.playerLyricsSourceColor.collectAsStateWithLifecycle()
    val libraryReplayVisibleState = AppSettings.libraryReplayVisible.collectAsStateWithLifecycle()
    val libraryReplayVisible by libraryReplayVisibleState
    val flowQueueState = viewModel.flowQueue.collectAsStateWithLifecycle()
    val flowQueue by flowQueueState
    val flowSaveNotice by viewModel.flowSaveNotice.collectAsStateWithLifecycle()
    // Home Flow entry: synthetic shelf on top once unlocked (homeWithFlow is
    // derived below, once history/library state exist to borrow artwork
    // from — the shelf carries no cover of its own).

    // The top bar's icon is the quiet, always-there nudge; this is the
    // once-per-launch popup version of the same news. `updateDialogShown`
    // rides out configuration changes on rememberSaveable so a rotation
    // doesn't bring it back — only a fresh launch does.
    var updateDialogShown by rememberSaveable { mutableStateOf(false) }
    val updateAvailable by viewModel.updateAvailable.collectAsStateWithLifecycle()

    /**
     * The single gate both surfaces read, so the icon can't announce the update
     * a beat before the popup does — they're one piece of news, and staggering
     * them made the top bar look like it had caught something the app hadn't.
     */
    val updateNotice = updateAvailable

    // Announcements are the other half of the same news channel: one per
    // launch, and only once the update popup (if any) has been dealt with, so
    // the two cards never stack or fight for the screen.
    val announcement by viewModel.announcement.collectAsStateWithLifecycle()
    var announcementShown by rememberSaveable { mutableStateOf(false) }
    // The announcement key is here as well as in the effect below: if the
    // slower check lands while a notice is on screen, the update waits its
    // turn instead of stacking a second scrim on top of the first.
    LaunchedEffect(updateNotice, sheets.showAnnouncementDialog, setupUp) {
        if (!setupUp && updateNotice != null && !updateDialogShown && !sheets.showAnnouncementDialog) {
            updateDialogShown = true
            sheets.showUpdateDialog = true
        }
    }
    LaunchedEffect(announcement, sheets.showUpdateDialog, setupUp) {
        if (!setupUp && announcement != null && !sheets.showUpdateDialog && !announcementShown) {
            announcementShown = true
            sheets.showAnnouncementDialog = true
        }
    }
    LaunchedEffect(flowSaveNotice) {
        flowSaveNotice?.let {
            Toast.makeText(context, it, Toast.LENGTH_SHORT).show()
            viewModel.consumeFlowSaveNotice()
        }
    }
    val queryState = viewModel.query.collectAsStateWithLifecycle()
    val query by queryState
    val itunesEpisodesState = viewModel.itunesEpisodes.collectAsStateWithLifecycle()
    val itunesEpisodes by itunesEpisodesState
    // The podcast feed is fetched once, the first time its tab is opened.
    LaunchedEffect(nav.selectedTab) {
        if (nav.selectedTab == TAB_PODCASTS) viewModel.ensurePodcastsLoaded()
    }
    val selectedMoodGenreState = viewModel.selectedMoodGenre.collectAsStateWithLifecycle()
    val selectedMoodGenre by selectedMoodGenreState
    val filterState = viewModel.filter.collectAsStateWithLifecycle()
    val filter by filterState
    val searchSourceState = viewModel.searchSource.collectAsStateWithLifecycle()
    val searchSource by searchSourceState
    LaunchedEffect(nav.selectedTab) {
        if (nav.selectedTab == TAB_RADIO || nav.showGenres) viewModel.ensureExploreLoaded()
        viewModel.setRadioShown(nav.selectedTab == TAB_RADIO)
        if (nav.selectedTab == TAB_SEARCH) {
            searchVisualActive = true
        } else {
            searchVisualActive = false
            searchKeyboardActive = false
        }
    }
    val signedInState = viewModel.signedIn.collectAsStateWithLifecycle()
    val signedIn by signedInState
    val incomingJamInvite by JamInviteLink.pending.collectAsStateWithLifecycle()
    val activeJamInviteCodeState = rememberSaveable { mutableStateOf<String?>(null) }
    var activeJamInviteCode by activeJamInviteCodeState
    val activeJamInviteServerState = rememberSaveable { mutableStateOf<String?>(null) }
    var activeJamInviteServer by activeJamInviteServerState

    // An invite is navigation and an action: reveal the Jam settings page now,
    // then let that page join once an account is available. Keeping the code
    // here lets a sign-in round trip return to the invite it started from.
    LaunchedEffect(incomingJamInvite) {
        val invite = incomingJamInvite ?: return@LaunchedEffect
        activeJamInviteCode = invite.code
        activeJamInviteServer = invite.serverUrl
        dismissPlayer()
        nav.showReplay = false
        nav.replayStory = null
        nav.showReplayShare = false
        nav.showAccountScrobbling = false
        nav.showSources = false
        nav.showEqualizer = false
        sheets.showHistory = false
        sheets.showFlow = false
        sheets.showDiscord = false
        sheets.showSpotify = false
        sheets.libraryShowAll = null
        viewModel.clearDetail()
        sheets.webSession = null
        nav.showSettings = true
        nav.showListenTogether = true
        JamInviteLink.handled()
    }
    LaunchedEffect(signedIn, activeJamInviteCode) {
        if (signedIn && activeJamInviteCode != null) {
            nav.showSettings = true
            nav.showListenTogether = true
        }
    }
    val accountState = viewModel.account.collectAsStateWithLifecycle()
    val account by accountState
    // The Flow card wears the mix's own first cover: it is literally what
    // is playing, not a borrowed album, and a blank captioned tile is what
    // reads as broken. Empty queue, empty art, same tile as before.
    val flowArt = (flowQueue as? UiState.Success)?.data?.firstOrNull()?.thumbnailUrl
    val offlineActiveState = AppSettings.effectiveOffline.collectAsStateWithLifecycle()
    val offlineActive by offlineActiveState
    val offlinePicksTitle = stringResource(R.string.shelf_quick_picks)
    val flowTile: ShelfItem? = if (flowStatus.unlocked && homeFlowVisible) {
        ShelfItem(
            title = "Flow",
            subtitle = "Your personal soundtrack · endless",
            thumbnailUrl = flowArt,
            videoId = null,
            browseId = com.music.bitchord.data.flow.FlowRules.FLOW_BROWSE_ID,
        )
    } else {
        null
    }
    // Held as a State and never read in this body: a batch download saves a
    // file every second or two, and a read here re-ran the whole root for each
    // one. Everything that answers to it reads it where it is drawn, or through
    // a derived state that changes only when its own answer does.
    val savedDownloadsState = Downloads.saved.collectAsStateWithLifecycle()
    val homeWithFlowState = remember(homeState, flowTile, offlineActive, offlinePicksTitle) {
        derivedStateOf {
            // Offline: the home is what is on disk. The feed needs a connection
            // that is not there, so the shelf that matters is the downloads —
            // and it has to be able to stand alone, because the feed request
            // behind [homeState] is exactly what fails without a connection.
            if (offlineActive) {
                // Read inside the derived state, so a saved download rebuilds
                // the offline shelf without recomposing the root.
                savedDownloadsState.value
                val picks = Downloads.snapshotSongs()
                    .sortedByDescending { it.localDateAddedSeconds ?: 0L }
                    .take(20)
                    .mapNotNull { song ->
                        song.videoId.takeIf { it.isNotBlank() }?.let { videoId ->
                            ShelfItem(
                                title = song.title,
                                subtitle = "Song • ${song.artist}",
                                thumbnailUrl = song.thumbnailUrl,
                                videoId = videoId,
                                browseId = null,
                            )
                        }
                    }
                if (picks.isNotEmpty()) {
                    return@derivedStateOf UiState.Success(
                        listOf(HomeShelf(title = offlinePicksTitle, items = picks)),
                    )
                }
            }
            // The feed arrives in the listener's order already: the order is
            // the feed's, not the screen's, so a row moved to the top is
            // loaded at the top and is the row the page opens on. Sorting it
            // again here would put the screen's idea of the order back over
            // the feed's, which is how a move that did nothing used to look.
            val base = (homeState as? UiState.Success)?.data ?: return@derivedStateOf homeState
            UiState.Success(base)
        }
    }
    val homeWithFlow by homeWithFlowState
    // Radio's seed row: what was played recently, so a station can be started
    // from something the listener already chose rather than a cold suggestion.
    val radioSeeds: List<ShelfItem> = remember(homeState) {
        (homeState as? UiState.Success)?.data
            ?.firstOrNull { shelf ->
                shelf.title.trim().let { title ->
                    title.equals("Recents", ignoreCase = true) ||
                        title.equals("Recently played", ignoreCase = true) ||
                        title.equals("Gần đây", ignoreCase = true) ||
                        title.equals("最近", ignoreCase = true)
                }
            }
            ?.items
            ?.filter { it.videoId != null }
            ?.take(10)
            .orEmpty()
    }
    val lyrics by viewModel.lyrics.collectAsStateWithLifecycle()
    val lyricsSource by viewModel.lyricsSource.collectAsStateWithLifecycle()
    val lyricsChecked by viewModel.lyricsChecked.collectAsStateWithLifecycle()
    val lyricsProviderStates by viewModel.lyricsProviderStates.collectAsStateWithLifecycle()
    val detailStackState = viewModel.detailStack.collectAsStateWithLifecycle()
    // The open page as the root sees it: changes only when something the root
    // reads off it does (see [DetailHeadPolicy]). Every page of a playlist that
    // arrives, and every row a Spotify page matches, publishes a new
    // [DetailPage]; read directly here, each one recomposed this whole
    // composable. Only [RootPage], which reads [detailStackState] itself,
    // needs those. Its songs can therefore lag here: read them, and anything
    // else outside the policy, off [detailStackState].
    val detail = remember(detailStackState) {
        derivedStateOf(DetailHeadPolicy) { detailStackState.value.lastOrNull() }
    }.value
    val detailStackIds by remember(detailStackState) {
        derivedStateOf(structuralEqualityPolicy()) { detailStackState.value.map { it.browseId } }
    }
    // The modal player owns light status glyphs and its own contrast scrim.
    // Every other surface follows the theme; Replay's page and stories remain
    // dark artwork either way. Replay's page only while it is the page on
    // screen: a release pushed over it follows the theme like any other.
    val replayOnScreen = rootPageKey(
        nav, sheets, podcastUi.showContinueListening, detail, detailStackIds.size,
    ) == "replay"
    SystemBarIcons(dark = !darkTheme && !showNowPlaying && !replayOnScreen && nav.replayStory == null)

    // Read when a page is opened, never in composition: see [RootNav.replayDepth].
    // Off the view model's flow rather than [detailStackState]: that one is
    // collected a frame behind, and an opener that clears the stack and then
    // opens Replay in the same handler would record the old depth.
    remember(viewModel, nav, sheets) {
        val depth = { viewModel.detailStack.value.size }
        nav.stackDepth = depth
        sheets.stackDepth = depth
    }
    val likeStatusesState = viewModel.likeStatuses.collectAsStateWithLifecycle()
    val likeStatuses by likeStatusesState

    // Settings has no tab of its own — it sits on top of whatever page was
    // open. A page pushed over it (from the player, a link, Spotify's page)
    // surfaces above it rather than being hidden behind it, so a push closes
    // Settings and what it opened.
    //
    // A push, not a publish: the open page is republished as a new
    // [DetailPage] every time its next tracks, like statuses, downloads or
    // matched rows land, and keyed on the page this closed Settings on each
    // of those — the moment after it opened, or halfway through its slide.
    // Pushing is the one thing that makes the stack deeper. Read in a
    // snapshotFlow, so the root does not recompose for it either.
    LaunchedEffect(Unit) {
        var depth = detailStackState.value.size
        snapshotFlow { detailStackState.value.size }.collect { size ->
            if (size > depth && nav.showSettings) nav.closeSettings(sheets)
            depth = size
        }
    }
    LaunchedEffect(detail?.browseId) { sheets.detailActiveShelf = null }
    // Every other way Settings closes (a tab, sign-in, an invite, a context
    // link) sets the one flag; its pages go with it.
    LaunchedEffect(nav.showSettings) {
        if (!nav.showSettings) nav.closeSettings(sheets)
    }

    // The Downloads page is a snapshot of the folder, taken when it was opened.
    // Saving a track or deleting one while it is on screen changes what belongs
    // on it — and now that the page groups by artist and album, a stale list is
    // stale counts and a missing row in three places rather than one. So it is
    // taken again whenever the record of what's on disk changes.
    // [savedDownloadsState] is declared above, next to the offline home shelf.
    val localMusicFolderUri by AppSettings.localMusicFolderUri.collectAsStateWithLifecycle()
    val filterNonMusicAudio by AppSettings.filterNonMusicAudio.collectAsStateWithLifecycle()
    val webdavUrlState = AppSettings.webdavUrl.collectAsStateWithLifecycle()
    val webdavUrl by webdavUrlState
    val smbHost by AppSettings.smbHost.collectAsStateWithLifecycle()
    // The releases those files were asked for as — read here rather than in the
    // page so the Downloads folder recomposes when one is added, the same way it
    // does when a file is.
    val savedCollectionsState = Downloads.collections.collectAsStateWithLifecycle()
    val savedCollections by savedCollectionsState
    // The playlists and albums among them, for the Library page's On Device
    // shelf. Read off both records: the collection record is what says a
    // release was downloaded whole, and what is on disk is what says it still
    // has anything left to open.
    //
    // Derived, and read by the Library page itself: a saved file that is not
    // in any of them changes nothing on the shelf, and one that is changes the
    // shelf and not the root.
    val downloadedReleasesState = remember {
        derivedStateOf {
            // Both records, read for their changes; savedReleases reads them
            // off the store itself.
            savedCollectionsState.value
            savedDownloadsState.value
            Downloads.savedReleases()
        }
    }
    // Playlists imported without (or instead of) a YouTube Music account live
    // in the app's own store, and sit on the same shelf as the downloaded ones.
    val localPlaylists by com.music.bitchord.data.spotify.LocalPlaylistStore.playlists.collectAsStateWithLifecycle()
    // A folder is a local playlist with a flag on it, so it must not also sit
    // on the On Device shelf — it has a shelf of its own.
    //
    // Both lists are remembered against the store's list and the
    // configuration: rebuilt on every recomposition they were new instances
    // each time, and a list is compared by identity, so the Library they feed
    // could never skip. `resources.getString` after reading the configuration
    // is what `stringResource` does, so a locale change still reformats them.
    val localPlaylistConfiguration = LocalConfiguration.current
    val localPlaylistResources = LocalContext.current.resources
    val localPlaylistItems = remember(localPlaylists, localPlaylistConfiguration) {
        localPlaylists.filter { !it.isFolder }.map { playlist ->
            ShelfItem(
                title = playlist.title,
                subtitle = localPlaylistResources.getString(R.string.local_playlist_subtitle, playlist.songs.size),
                thumbnailUrl = playlist.songs.firstOrNull { !it.thumbnailUrl.isNullOrBlank() }?.thumbnailUrl,
                videoId = null,
                browseId = playlist.browseId,
            )
        }
    }
    // The listener's own folders, as cards on their own shelf.
    val folderItems = remember(localPlaylists, localPlaylistConfiguration) {
        localPlaylists.filter { it.isFolder }.map { folder ->
            ShelfItem(
                title = folder.title,
                subtitle = localPlaylistResources.getString(R.string.local_playlist_subtitle, folder.songs.size),
                thumbnailUrl = folder.songs.firstOrNull { !it.thumbnailUrl.isNullOrBlank() }?.thumbnailUrl,
                videoId = null,
                browseId = folder.browseId,
            )
        }
    }
    // Releases saved from Apple Music or Spotify without downloading them.
    // They live in the Playlists/Albums segments, not On Device: a save is a
    // card that opens the live release, and the store keeps only the pointer.
    val savedReleases by com.music.bitchord.data.spotify.SavedReleaseStore.releases.collectAsStateWithLifecycle()
    val savedPlaylistItems = remember(savedReleases, localPlaylistConfiguration) {
        savedReleases.filter { !it.isAlbum }.map { release ->
            ShelfItem(
                title = release.title,
                subtitle = release.subtitle,
                thumbnailUrl = release.thumbnailUrl,
                videoId = null,
                browseId = release.browseId,
            )
        }
    }
    val savedAlbumItems = remember(savedReleases, localPlaylistConfiguration) {
        savedReleases.filter { it.isAlbum }.map { release ->
            ShelfItem(
                title = release.title,
                subtitle = release.subtitle,
                thumbnailUrl = release.thumbnailUrl,
                videoId = null,
                browseId = release.browseId,
            )
        }
    }
    // What a browse id is recorded under in Downloads.collections, when it names
    // a release downloaded whole — see BrowseTarget.downloadId. A downloaded
    // playlist's own page and its card both carry the id under the
    // `local:playlist:` prefix; a release still reachable by its real id (an
    // album's own page, a search hit) is looked up directly under that instead.
    val downloadIdFor: (String?) -> String? = { id ->
        id?.let { Downloads.recordIdOf(it) ?: it }?.takeIf { it in savedCollections }
    }
    // Collected rather than keyed on the record, so a save retakes the page
    // without recomposing the root. Still once per change of the record, and
    // once when the open page or the collections change, as when it was keyed.
    LaunchedEffect(savedCollections, detail?.browseId) {
        snapshotFlow { savedDownloadsState.value }.collect {
            val openPage = detailStackState.value.lastOrNull() ?: return@collect
            val open = openPage.browseId
            // A downloaded playlist's page is a snapshot of the same folder and goes
            // stale for the same reasons — and it is the one page a delete can empty
            // out entirely, which is worth saying rather than leaving rows behind
            // that play nothing.
            if (openPage.songs !is UiState.Loading &&
                (open == "local:downloads" || open == CACHE_FOLDER_BROWSE_ID || Downloads.recordIdOf(open) != null ||
                    com.music.bitchord.data.spotify.LocalPlaylistStore.getPlaylist(open) != null)
            ) {
                viewModel.reloadLocalDetail(open)
            }
        }
    }
    LaunchedEffect(localMusicFolderUri, filterNonMusicAudio) {
        if (detail?.browseId == "local:all") {
            viewModel.reloadLocalDetail("local:all")
        }
    }
    LaunchedEffect(webdavUrl) {
        if (detail?.browseId == com.music.bitchord.data.webdav.WebDavConfig.BROWSE_ID) {
            viewModel.reloadLocalDetail(com.music.bitchord.data.webdav.WebDavConfig.BROWSE_ID)
        }
    }
    LaunchedEffect(smbHost) {
        if (detail?.browseId == com.music.bitchord.data.smb.SmbConfig.BROWSE_ID) {
            viewModel.reloadLocalDetail(com.music.bitchord.data.smb.SmbConfig.BROWSE_ID)
        }
    }
    val controller = rememberMediaController()
    // A music video's picture follows this controller's clock — see [MusicVideoEngine].
    DisposableEffect(controller) {
        MusicVideoEngine.attach(controller)
        onDispose { MusicVideoEngine.attach(null) }
    }
    val player = rememberPlayerReads(controller)
    // A resume in a party is performed on the instant the server schedules, not
    // when it was pressed, and nothing about the player moves in between — so
    // the transport spends that round trip drawn as though the tap never landed.
    // Folded into the buffering flag every play button already answers to, since
    // to a listener the two are the same fact: it is coming, wait.
    val awaitingPartyStart by ListenTogether.awaitingStart.collectAsStateWithLifecycle()
    // Derived rather than computed here: BitChordApp's body reading
    // player.isLoading would recompose the whole root on every buffering flip.
    // Each reader (the player, the mini player, the glass bar) reads this
    // instead, and is invalidated only when the combined answer changes.
    val playPauseBusy by remember {
        derivedStateOf(structuralEqualityPolicy()) { player.isLoading || awaitingPartyStart }
    }
    // Listening in a party whose host has taken the controls. Read once here
    // and handed to every surface, so the player, the mini player and the glass
    // bar can never disagree about whether this device may drive the music.
    val controlsLocked = partyState.controlsLocked
    var queueNotice by remember { mutableStateOf<QueueActionNotice?>(null) }
    var queueNoticeId by remember { mutableIntStateOf(0) }
    val showQueueNotice: (String) -> Unit = { message ->
        queueNoticeId += 1
        queueNotice = QueueActionNotice(queueNoticeId, message)
    }
    LaunchedEffect(queueNotice?.id) {
        val shown = queueNotice ?: return@LaunchedEffect
        delay(3_000)
        if (queueNotice?.id == shown.id) queueNotice = null
    }
    // Why a control did nothing, on the same strip above the mini player that
    // already answers "added to queue". Reached from every surface that had a
    // control taken away — see [ListenTogether.State.controlsLocked].
    val hostOnlyMessage = stringResource(R.string.listen_together_host_only_notice)
    val showHostOnlyNotice: () -> Unit = { showQueueNotice(hostOnlyMessage) }

    /**
     * Whether the host has taken the music, and say so if they have.
     *
     * Every way the app starts or reorders playback funnels through one of the
     * lambdas below, and each asks this first. Checked here rather than left to
     * the player: the service refuses these actions anyway, but by then the tap
     * has already been half-applied — a queue swapped with nothing to play it,
     * or a resume of whatever the party was on — which is what a listener saw
     * as the music flickering on and off.
     */
    val refusedByHost: () -> Boolean = {
        val locked = ListenTogether.state.value.controlsLocked
        if (locked) showHostOnlyNotice()
        locked
    }

    /**
     * The one play/pause every surface presses.
     *
     * In a locked party this still works — it stops and starts *this* device
     * without touching the party, which is the whole of what a listener is
     * left with. The exception is a party that is itself paused: there is
     * nothing to join and nothing to hold out of, so the tap says why instead
     * of starting a second of audio that [PartySync] then has to stop.
     */
    val togglePlayPause: () -> Unit = {
        controller?.let { c ->
            val party = ListenTogether.state.value
            if (party.controlsLocked && !party.playback.isPlaying && !c.isPlaying) {
                showHostOnlyNotice()
            } else if (c.isPlaying) {
                c.pause()
            } else {
                c.play()
            }
        }
    }
    val shuffleEnabled by QueueShuffle.enabled.collectAsStateWithLifecycle()
    val preferMusicOnly by AppSettings.preferMusicOnly.collectAsStateWithLifecycle()
    val versions = remember { VersionSwitchState() }

    // Lyrics follow whatever is playing; duration lands a beat after the track.
    // The lyric settings are watched too, so turning a source on or off,
    // reordering them or changing the syllable preference applies to the track
    // already playing rather than only the next one.
    //
    // The duration and the settings are watched inside the effect rather than
    // read as keys: a key is read in BitChordApp's body, which would then
    // recompose on every duration the player settles on and every settings
    // change. collectLatest asks again for each distinct value, exactly as
    // restarting the effect on that key did.
    LaunchedEffect(player.song?.videoId) {
        combine(
            AppSettings.syncedLyrics,
            AppSettings.lyricsSources,
            AppSettings.lyricsSourceOrder,
            AppSettings.prioritizeSyllableSync,
            snapshotFlow { player.durationMs },
        ) { _, _, _, _, durationMs -> durationMs }.collectLatest { durationMs ->
            player.song?.let {
                viewModel.loadLyrics(
                    it.videoId,
                    it.title,
                    it.artist,
                    // The player's own length, and the catalogue's where it has
                    // none yet. Paused, ExoPlayer never finishes preparing the
                    // track it was skipped to, so it reports no duration at all —
                    // and a lookup that waits for one waits for ever, which left
                    // the lyrics of a paused track loading until it was played.
                    durationMs.takeIf { ms -> ms > 0L } ?: it.durationMillis(),
                    it.albumName,
                    it.localUri,
                )
            }
        }
    }

    val homeListState = rememberLazyListState()
    // The order of the shelves is the listener's, and when they change it the
    // page goes back to the top of the feed: the row they moved to the top
    // is the row the page should open on, and the only way to see that is
    // from the top of it.
    val homeShelfOrder by AppSettings.homeShelfOrder.collectAsStateWithLifecycle()
    LaunchedEffect(homeShelfOrder) {
        if (homeShelfOrder.isNotEmpty()) homeListState.scrollToItem(0)
    }
    val moodGenreListState = rememberLazyListState()
    val radioListState = rememberLazyListState()
    val podcastListState = rememberLazyListState()
    val libraryListState = rememberLazyListState()
    val searchListState = rememberLazyListState()
    val currentListState = when (nav.selectedTab) {
        TAB_HOME -> homeListState
        TAB_PODCASTS -> podcastListState
        TAB_RADIO -> if (selectedMoodGenre == null) radioListState else moodGenreListState
        TAB_LIBRARY -> libraryListState
        else -> searchListState
    }

    val currentFeed = when {
        nav.showSettings || nav.showAccountScrobbling || detail != null -> null
        nav.selectedTab == TAB_HOME -> MainViewModel.Feed.HOME
        nav.selectedTab == TAB_PODCASTS -> MainViewModel.Feed.PODCASTS
        nav.selectedTab == TAB_LIBRARY -> MainViewModel.Feed.LIBRARY
        else -> null
    }
    // The lead shelf is listening history, so opening Home after playing
    // something is exactly when it needs re-fetching.
    LaunchedEffect(currentFeed) {
        if (currentFeed == MainViewModel.Feed.HOME) viewModel.onHomeShown()
        // Likewise for Library: a playlist created or a song liked since it
        // was last fetched is a change to exactly this page.
        if (currentFeed == MainViewModel.Feed.LIBRARY) viewModel.onLibraryShown()
    }

    val scrolled by remember(currentListState) {
        derivedStateOf {
            currentListState.firstVisibleItemIndex > 0 ||
                currentListState.firstVisibleItemScrollOffset > 24
        }
    }

    // A pushed album/artist/playlist page has a large header of its own — the
    // sleeve, or an artist's photo running edge to edge — which owns the title
    // until it is scrolled away, exactly as a tab's big heading does. The state
    // is hoisted because the bar lives beside that page rather than inside it,
    // and is rebuilt per page: pushing a second one must not inherit the
    // first's scroll offset.
    // As [detailListState], for Replay: its own large heading owns the title
    // until it is scrolled away, and the bar lives out here rather than on the
    // page. Rebuilt per opening so reopening starts at the top.
    val replayListState = remember(nav.showReplay, nav.replayLandingPage) { LazyListState() }
    val replayScrolled by remember(replayListState) {
        derivedStateOf {
            replayListState.firstVisibleItemIndex > 0 ||
                replayListState.firstVisibleItemScrollOffset > 24
        }
    }

    // AnimatedContent keeps the outgoing page composed during its fade. A
    // single state remembered from only the *current* detail id is therefore
    // handed to both the outgoing and incoming LazyColumns for that interval.
    // Compose lazy state is one-layout state: sharing it between those lists
    // can leave the incoming album attached to the disappearing artist/grid
    // layout and unable to consume scroll gestures. Keep one state per page
    // while it is on the navigation stack instead.
    val detailListStates = remember { DetailListStates() }
    val detailListState = detail?.browseId?.let { browseId ->
        detailListStates.forPage(browseId)
    } ?: remember { LazyListState() }
    LaunchedEffect(detailStackIds) {
        detailListStates.keepOnly(detailStackIds.toHashSet())
    }
    val detailTitleDrop = with(LocalDensity.current) { DETAIL_TITLE_DROP.toPx() }
    val detailScrolled by remember(detailListState, detailTitleDrop) {
        derivedStateOf {
            detailListState.firstVisibleItemIndex > 0 ||
                detailListState.firstVisibleItemScrollOffset > detailTitleDrop
        }
    }

    // Held, not rebuilt. `listOf` hands back a new instance on every pass, and a
    // List is not a type the compiler can call stable, so under strong skipping
    // the bar this is handed to compares it by identity, never matches, and so
    // can never skip. This composable re-runs on every frame of a scroll — it
    // reads [scrolled] — which made the whole floating bar, both of its states
    // and every glass surface on them recompose once per frame for the length of
    // a fold. Keyed on the labels so a locale change still rebuilds it.
    val homeLabel = stringResource(R.string.home)
    val playLabel = stringResource(R.string.play)
    val podcastsLabel = org.jetbrains.compose.resources.stringResource(SharedRes.string.podcasts)
    val radioLabel = stringResource(R.string.radio)
    val libraryLabel = stringResource(R.string.library)
    val searchLabel = stringResource(R.string.search)
    val queueLabel = stringResource(R.string.queue)
    val sharedLinkLabel = stringResource(R.string.shared_link)
    val quickPicksLabel = stringResource(R.string.quick_picks)
    // The tabs, each with the constant that names it.
    //
    // The constant travels with the tab because the navbar can hold fewer
    // tabs than it used to: podcasts can be switched off entirely, and then
    // the tab is not drawn at all. The bar works in positions — the second
    // tab is the second tab — so what the bar is given is the visible list,
    // and what comes back from a tap is an index into that list, which is
    // turned back into the tab it stands for here.
    // The tab icons, and the choice behind the radio one: this app's own waves
    // or the stock Material dial. Read here rather than at the tab so the whole
    // set is remembered against one value, and a switch redraws the bar once.
    val modernRadioIcon by AppSettings.modernRadioIcon.collectAsStateWithLifecycle()
    val tabDefs = remember(homeLabel, podcastsLabel, radioLabel, libraryLabel, searchLabel, modernRadioIcon) {
        listOf(
            TAB_HOME to BottomTab(homeLabel, BitChordIcons.Home),
            // Quick Picks is not a tab: it is a section of Home, with the
            // arrow at the end of its heading opening the whole set. The
            // navbar was crowded enough already.
            TAB_PODCASTS to BottomTab(podcastsLabel, Icons.Rounded.GraphicEq),
            TAB_RADIO to BottomTab(
                radioLabel,
                if (modernRadioIcon) BitChordIcons.TabRadio else Icons.Rounded.Radio,
            ),
            TAB_LIBRARY to BottomTab(libraryLabel, BitChordIcons.TabLibrary),
            TAB_SEARCH to BottomTab(searchLabel, BitChordIcons.TabSearch),
        )
    }
    // Podcasts off means the tab is gone, not greyed out: a tab that leads
    // nowhere is a tab that lies.
    val visibleTabDefs = tabDefs.filter { it.first != TAB_PODCASTS || podcastsEnabled }

    val scope = rememberCoroutineScope()
    // The running scroll-to-top, so a second tap restarts it instead of
    // racing it. A plain holder, not state: nothing draws from it.
    val tabScrollJob = remember { arrayOfNulls<Job>(1) }

    // Copies tracks to the WebDAV server, leaving the local files alone.
    // A clash suspends the batch on WebDavUploads.conflict until the dialog
    // above answers it, so this needs nothing more than the summary.
    fun uploadToWebDav(songs: List<Song>) {
        scope.launch {
            val summary = com.music.bitchord.data.webdav.WebDavUploads.upload(context, songs)
            if (summary.total > 0) {
                showQueueNotice(
                    context.getString(
                        R.string.webdav_upload_summary,
                        summary.uploaded,
                        summary.skipped,
                        summary.failed,
                    ),
                )
            }
            if (summary.uploaded > 0 &&
                detail?.browseId == com.music.bitchord.data.webdav.WebDavConfig.BROWSE_ID
            ) {
                viewModel.reloadLocalDetail(com.music.bitchord.data.webdav.WebDavConfig.BROWSE_ID)
            }
        }
    }

    /**
     * Resolve and apply the catalogue release without replacing the video row
     * up front. That makes the video's title/artwork visible immediately and
     * leaves it in place as the fallback if matching fails.
     *
     * Automatic requests temporarily hold playback because the music-only
     * preference is the version the listener asked to hear. Manual requests
     * preserve the old behaviour and let the video keep playing meanwhile.
     */
    suspend fun switchToMusicOnly(song: Song, pauseWhileResolving: Boolean): Boolean {
        val c = controller ?: return false
        val index = c.currentMediaItemIndex
        if (index !in 0 until c.mediaItemCount ||
            c.currentMediaItem?.mediaId != song.videoId ||
            versions.switchingAudioVersion
        ) return false

        val resumeAfterResolution = pauseWhileResolving && c.playWhenReady
        versions.switchingAudioVersion = true
        val token = Any()
        versions.switchToken = token
        versions.keepVideoId = null
        val holdUntilAligned = AppSettings.smartVersionAlignment.value
        if (holdUntilAligned) AppSettings.versionAlignmentInProgress.value = true
        if (pauseWhileResolving) c.pause()
        try {
            TrackLog.d("Player", "audio switch requested for '${song.title}'", song.videoId)
            // Off the main thread: the resolve searches the catalogue and can
            // take seconds, and the reported "freeze" on switching back to
            // audio was that work running where the frame is drawn.
            val audio = withContext(Dispatchers.IO) {
                runCatching { YtMusicRepository.resolveAudio(song) }.getOrNull()
            }
            val stillCurrent = c.currentMediaItemIndex == index &&
                c.currentMediaItem?.mediaId == song.videoId

            // The original MediaItem was never removed, so failure only needs
            // to release the loading state and resume it immediately.
            if (audio == null || audio.videoId == song.videoId) {
                TrackLog.w("Player", "audio switch found no distinct official song", song.videoId)
                if (stillCurrent && resumeAfterResolution) c.play()
                return true
            }
            if (!stillCurrent) {
                TrackLog.d("Player", "audio switch discarded; listener changed track", song.videoId)
                return true
            }

            versions.convertedFromVideo = song
            versions.convertedAudioId = audio.videoId
            TrackLog.d("Player", "audio switch applying '${audio.title}' (${audio.videoId})", song.videoId)
            // The row this came from still wears the video's own thumbnail on
            // the page it was opened from. The catalogue track knows the
            // sleeve, so the page is told to wear it too.
            viewModel.noteConvertedTrack(song.videoId, audio)
            // The catalogue track is a music track. It keeps the queue identity
            // of the video row it replaces, but it is no longer video-origin:
            // AutoMix declines a video because there is no beat analysis to
            // plan a transition from, and that analysis exists for this one.
            // Leaving the flag on meant a converted track played on and never
            // joined the mix.
            val target = audio.copy(
                queueTier = song.queueTier,
                queueEntryId = song.queueEntryId,
                radioName = song.radioName,
                playbackSource = song.playbackSource,
                playbackSourceType = song.playbackSourceType,
                playbackSourceId = song.playbackSourceId,
            )
            if (!holdUntilAligned || VersionAudioAligner.getCachedOffsetMs(song.videoId, target.videoId) != null) {
                versions.optimisticVersionSong = target
            }
            // Let go of the bar *before* the command goes out: the service
            // raises it again the moment its own job starts, and releasing
            // first is what makes the handover correct whichever way that
            // command dispatches — inline or on the next turn of the loop.
            // The same line in the finally is the catch-all for every path
            // that never got this far, where nothing else would release it.
            if (holdUntilAligned) AppSettings.versionAlignmentInProgress.value = false
            c.swapToVersion(target)
            // The service-side swap conditions its own resume on the player's
            // playWhenReady at swap time — which this function has already
            // paused, on purpose, while it resolved the other version. The
            // failure paths above carry resumeAfterResolution for exactly
            // this reason; the success path has to carry it too, or every
            // automatic swap lands the track paused and the listener presses
            // play by hand. Reported on-device: track switches sitting paused
            // with a prepared, never-started stream.
            if (resumeAfterResolution) c.play()
            return true
        } finally {
            if (holdUntilAligned) AppSettings.versionAlignmentInProgress.value = false
            if (versions.switchToken === token) versions.switchingAudioVersion = false
        }
    }

    /**
     * Resolve and apply the video version without replacing the audio row
     * up front. This is the inverse of switchToMusicOnly.
     */
    suspend fun switchToVideo(song: Song, pauseWhileResolving: Boolean) {
        val c = controller ?: return
        val index = c.currentMediaItemIndex
        if (index !in 0 until c.mediaItemCount ||
            c.currentMediaItem?.mediaId != song.videoId ||
            versions.switchingAudioVersion
        ) return

        val resumeAfterResolution = pauseWhileResolving && c.playWhenReady
        versions.switchingAudioVersion = true
        val token = Any()
        versions.switchToken = token
        // Mirrors the music-only path: the bar lights up for the resolve and
        // the service keeps it lit through the measure-and-cut, and the row
        // stays on the audio version until that swap actually commits — see
        // [alignmentPending] at the toggle.
        val holdUntilAligned = AppSettings.smartVersionAlignment.value
        if (holdUntilAligned) AppSettings.versionAlignmentInProgress.value = true
        if (pauseWhileResolving) c.pause()
        try {
            TrackLog.d("Player", "video switch requested for '${song.title}'", song.videoId)
            // Off the main thread, as the audio switch is: the catalogue search
            // it runs is not work for the frame the listener is looking at.
            val video = withContext(Dispatchers.IO) {
                runCatching { YtMusicRepository.resolveVideo(song) }.getOrNull()
            }
            val stillCurrent = c.currentMediaItemIndex == index &&
                c.currentMediaItem?.mediaId == song.videoId

            if (video == null || video.videoId == song.videoId) {
                TrackLog.w("Player", "video switch found no distinct video", song.videoId)
                if (stillCurrent && resumeAfterResolution) c.play()
                return
            }
            if (!stillCurrent) {
                TrackLog.d("Player", "video switch discarded; listener changed track", song.videoId)
                return
            }

            // An explicit opt-in wins over "Prefer music only" for this visit.
            // Without the pin, that default would immediately undo the switch.
            versions.keepVideoId = video.videoId
            versions.convertedFromAudio = song
            versions.convertedVideoId = video.videoId
            TrackLog.d("Player", "video switch applying '${video.title}' (${video.videoId})", song.videoId)
            val target = video.copy(
                queueTier = song.queueTier,
                queueEntryId = song.queueEntryId,
                radioName = song.radioName,
                playbackSource = song.playbackSource,
                playbackSourceType = song.playbackSourceType,
                playbackSourceId = song.playbackSourceId,
            )
            // Not while an alignment is still owed: claiming the video here
            // would show a version the player is not playing yet, and would
            // make the switch look finished before it had begun.
            if (!holdUntilAligned ||
                VersionAudioAligner.getCachedOffsetMs(song.videoId, target.videoId) != null
            ) {
                versions.optimisticVersionSong = target
            }
            // Released before the handover for the same reason as the
            // music-only path above: the service owns the flag from here, and
            // the finally only exists for the paths that never send.
            if (holdUntilAligned) AppSettings.versionAlignmentInProgress.value = false
            c.swapToVersion(target)
            // The service-side swap conditions its own resume on the player's
            // playWhenReady at swap time — which this function has already
            // paused, on purpose, while it resolved the other version. The
            // failure paths above carry resumeAfterResolution for exactly
            // this reason; the success path has to carry it too, or every
            // automatic swap lands the track paused and the listener presses
            // play by hand. Reported on-device: track switches sitting paused
            // with a prepared, never-started stream.
            if (resumeAfterResolution) c.play()
        } finally {
            if (holdUntilAligned) AppSettings.versionAlignmentInProgress.value = false
            if (versions.switchToken === token) versions.switchingAudioVersion = false
        }
    }

    val playFrom: (List<Song>, Int, QueueSource) -> Unit = playFrom@{ allSongs, allIndex, source ->
        // Taken before anything can turn this play away, applied only once it is accepted.
        val shuffle = QueueShuffle.takeRequestForNextQueue()
        // A Spotify page lists songs it has not found on YouTube Music yet (or
        // never will); those can't be queued, so play the rest in their order.
        if (allSongs.getOrNull(allIndex)?.isUnresolvedSpotify == true) return@playFrom
        val songs = allSongs.filterNot { it.isUnresolvedSpotify }
        val index = songs.indexOf(allSongs.getOrNull(allIndex)).coerceAtLeast(0)
        val request = ++playRequestGeneration
        activeRadioSeed = null
        scope.launch {
            if (refusedByHost()) return@launch
            val c = controller ?: return@launch
            val currentTimeline = player.queue.takeIf { it.size == c.mediaItemCount }
                ?: (0 until c.mediaItemCount).map { c.getMediaItemAt(it).toSong() }
            val currentIndex = c.currentMediaItemIndex

            if (ListenTogether.state.value.inParty) {
                val selectedSong = songs.getOrNull(index) ?: return@launch
                val party = ListenTogether.state.value
                val partyQueue = party.queue.items
                val partyIndex = partyQueueIndexOf(party.queue, party.playback, party.playback.track?.videoId)
                val upcomingPartyTracks = if (partyIndex >= 0) {
                    partyQueue.drop(partyIndex + 1)
                } else {
                    emptyList()
                }
                val timeline = QueueCoordinator.buildPartyPlaybackQueue(
                    tappedSong = selectedSong,
                    source = source,
                    upcomingPartyTracks = upcomingPartyTracks,
                )
                c.playSongs(timeline, 0, shuffleRequest = shuffle) { request == playRequestGeneration }
            } else {
                val result = QueueCoordinator.buildContextQueue(
                    currentTimeline = currentTimeline,
                    currentIndex = currentIndex,
                    newContextSongs = songs,
                    selectedIndex = index,
                    contextSource = source,
                )
                c.playSongs(result.timeline, result.startIndex, shuffleRequest = shuffle) {
                    request == playRequestGeneration
                }
            }
            // Start playback in the mini-player; the user opens the full view by tapping it.
        }
    }
    /**
     * Plays a page's songs.
     *
     * ## Why this does not wait
     *
     * A Spotify page lists its tracks before it knows which of them this app
     * can play, and the matcher — YouTube Music, then every enabled source,
     * for every row — takes its time. Play used to wait for that to finish,
     * because a row that had found no counterpart could not be queued and the
     * queue stopped after the eight songs that had matched by then.
     *
     * It does not have to be that way. A Spotify row carries the id of the
     * recording it is, and the player resolves that id by asking the sources
     * for the recording *by name* when the row is reached — the path a
     * Spotify search result has always taken. So an unmatched row is queued
     * as `spotify:<id>` and resolved when it plays, and the listener hears
     * the song immediately instead of waiting half a minute for a lookup
     * nobody asked for.
     *
     * The matching still runs, and the page still upgrades in place as the
     * answers arrive; this only stops the *queue* from being held hostage to
     * it.
     *
     * [index] is the row that was tapped, and it is the row that leads the
     * queue.
     */
    val playBrowsePage: (DetailPage, List<Song>, Int?) -> Unit = browse@{ page, songs, index ->
        val source = QueueSource(page.title, PlaybackSourceType.BROWSE, page.browseId)
        val ready = songs.asSpotifyQueueRows()
        if (ready.isEmpty()) {
            // Nothing to play: drop the shuffle a Play button asked for with it.
            QueueShuffle.takeRequestForNextQueue()
            return@browse
        }
        val at = index?.coerceIn(0, (ready.size - 1).coerceAtLeast(0)) ?: 0
        playFrom(ready, at, source)
    }

    /**
     * Shuffles a page's songs.
     *
     * The same rule as [playBrowsePage]: an unmatched Spotify row is queued
     * as its own catalogue entry and resolved when it plays, so a shuffle is
     * not held up by the matcher either.
     */
    val playBrowsePageShuffled: (DetailPage, List<Song>) -> Unit = browse@{ page, songs ->
        val source = QueueSource(page.title, PlaybackSourceType.BROWSE, page.browseId)
        val ready = songs.asSpotifyQueueRows()
        if (ready.isEmpty()) return@browse
        // Shuffle goes on first so the queue is built shuffled as it is
        // set — the random pick here only decides which track leads it.
        setShuffleForNextQueue(true)
        playFrom(ready, ready.indices.random(), source)
    }

    // Kept for entry points whose rows already carry their origin (notably a
    // collection action fetched before this callback). The explicit wrappers
    // below are preferred because a track's album is not necessarily where it
    // was played from.
    val play: (List<Song>, Int) -> Unit = { songs, index ->
        val first = songs.getOrNull(index)
        val source = QueueSource(
            title = first?.playbackSource ?: first?.albumName ?: queueLabel,
            type = first?.playbackSourceType ?: PlaybackSourceType.QUEUE,
            id = first?.playbackSourceId,
        )
         playFrom(songs, index, source)
     }
     // Plays a long-form item (podcast episode / audiobook chapter) and, if it
     // was left part-way through, seeks back to that spot once the stream is up.
     val playWithResume: (List<Song>, Int) -> Unit = { songs, index ->
         val song = songs.getOrNull(index)
         play(songs, index)
         val pos = song?.let { com.music.bitchord.data.settings.MediaProgress.positionMs(it.videoId) } ?: 0L
         if (song != null && pos > 0L && !com.music.bitchord.data.settings.MediaProgress.isListened(song.videoId)) {
             scope.launch {
                 delay(1200)
                 // Only if this episode is still the one playing: another item
                 // may have started in the meantime.
                 val c = controller ?: return@launch
                 if (c.currentMediaItem?.mediaId == song.videoId) c.seekTo(c.currentMediaItemIndex, pos)
             }
         }
     }
    LaunchedEffect(player.song?.videoId) {
        if (versions.optimisticVersionSong?.videoId == player.song?.videoId ||
            (versions.optimisticVersionSong != null && player.song?.videoId != versions.convertedAudioId && player.song?.videoId != versions.convertedVideoId && player.song?.videoId != versions.keepVideoId)
        ) {
            versions.optimisticVersionSong = null
        }
        if (activeRadioSeed?.first != player.song?.videoId) activeRadioSeed = null
        if (versions.keepVideoId != player.song?.videoId) versions.keepVideoId = null
        if (player.song?.videoId != versions.convertedAudioId) {
            versions.convertedFromVideo = null
            versions.convertedAudioId = null
            versions.switchingAudioVersion = false
            versions.switchToken = null
        }
        if (player.song?.videoId != versions.convertedVideoId) {
            versions.convertedFromAudio = null
            versions.convertedVideoId = null
            versions.switchingAudioVersion = false
            versions.switchToken = null
        }
    }

    // Start with the video MediaItem so the main player is populated at once,
    // then resolve its catalogue counterpart behind the loading indicators.
    // A failed/identical match simply resumes this untouched video.
    LaunchedEffect(player.song?.videoId, preferMusicOnly) {
        val song = player.song ?: return@LaunchedEffect
        if (!preferMusicOnly || !song.isVideo || song.videoId == versions.keepVideoId) return@LaunchedEffect
        // The controller can be a long way behind the state flow right after a
        // track change, and it is much further behind when the track was
        // *opened* rather than reached: a song picked on its own starts a
        // station, and the queue is built while the video item is already the
        // current one — `mediaItemCount` reads zero for as long as that build
        // takes, which is seconds, not a frame.
        //
        // The old window was five tries 120ms apart, so it closed inside that
        // build and the attempt was dropped with no retry: the first video
        // song of a session never upgraded, and the next one did, because by
        // then the controller had settled. That is the whole of the bug.
        //
        // So the question is asked until the controller answers it, for as
        // long as this is still the track playing. The deadline is only there
        // so a controller that never settles does not leave the coroutine
        // asking forever — it is not a timeout on the swap itself, which is
        // the resolve's business, not this loop's.
        val deadline = SystemClock.elapsedRealtime() + VIDEO_UPGRADE_WAIT_MS
        while (SystemClock.elapsedRealtime() < deadline) {
            if (player.song?.videoId != song.videoId) return@LaunchedEffect
            if (switchToMusicOnly(song, pauseWhileResolving = true)) return@LaunchedEffect
            delay(VIDEO_UPGRADE_POLL_MS)
        }
    }

    // Check the reverse (video to audio) match in the background. Audio to
    // video needs no eligibility lookup: every audio track offers the action.
    // Skipped entirely in a Listen Together party: the track playing there is
    // shared by everyone in it, and a per-listener version switch would put
    // each member on their own cut of what is supposed to be one song — see
    // [ListenTogether] and the matching guard server-side in
    // [PlaybackService.smoothSwapCurrentTrackVersion].
    LaunchedEffect(player.song?.videoId, versions.convertedAudioId, versions.convertedVideoId, partyState.inParty) {
        val song = player.song
        if (song == null || partyState.inParty) {
            versions.hasAlternateVersion = false
            return@LaunchedEffect
        }
        if ((versions.convertedFromVideo != null && versions.convertedAudioId == song.videoId) ||
            (versions.convertedFromAudio != null && versions.convertedVideoId == song.videoId)) {
            versions.hasAlternateVersion = true
            return@LaunchedEffect
        }
        versions.hasAlternateVersion = false
        val exists = withContext(Dispatchers.IO) {
            if (song.isVideo) {
                runCatching {
                    val resolved = YtMusicRepository.resolveAudio(song)
                    resolved.videoId != song.videoId
                }.getOrDefault(false)
            } else {
                // Audio-to-video is always offered and resolved on demand;
                // no speculative lookup decides whether a song is worthy.
                false
            }
        }
        if (player.song?.videoId == song.videoId) {
            versions.hasAlternateVersion = exists
        }
    }

    /**
     * A song picked on its own — off a home card or a search hit — starts a
     * station rather than queueing the list it was shown in. Searching
     * "Perfect" and tapping the top hit otherwise queues twenty covers and
     * remixes of the same song. Album, artist and playlist pages keep [play],
     * where the surrounding list *is* the thing the user asked for.
     */
    val playRadio: (Song, QueueSource) -> Unit = { song, source ->
        val request = ++playRequestGeneration
        activeRadioSeed = null
        scope.launch {
            if (refusedByHost()) return@launch
            val c = controller ?: return@launch
            val currentTimeline = player.queue.takeIf { it.size == c.mediaItemCount }
                ?: (0 until c.mediaItemCount).map { c.getMediaItemAt(it).toSong() }
            val currentIndex = c.currentMediaItemIndex
            val oneOffQueue = QueueCoordinator.buildOneOffQueue(
                currentTimeline = currentTimeline,
                currentIndex = currentIndex,
                tappedSong = song,
                source = source,
            )
            c.playSongs(oneOffQueue, 0) { request == playRequestGeneration }
            // Start radio in the mini-player; the user opens the full view by tapping it.
        }
    }

    /**
     * The offline queue: the device's own library, with the tapped track
     * first.
     *
     * Offline there is no station to start — the radio request needs the
     * network the app does not have — so a tap on a Quick Picks card plays
     * what is on the disk instead. The whole of it, not the twenty the shelf
     * shows: the shelf is what fits on a screen, the queue is what plays.
     */
    val playOfflineLibrary: (Song, QueueSource) -> Unit = { song, source ->
        val request = ++playRequestGeneration
        activeRadioSeed = null
        scope.launch {
            if (refusedByHost()) return@launch
            val c = controller ?: return@launch
            val library = Downloads.snapshotSongs()
                .filter { it.videoId.isNotBlank() }
                .sortedByDescending { it.localDateAddedSeconds ?: 0L }
            if (library.isEmpty()) return@launch
            // The card names a track the shelf drew; the library holds the
            // same track with its file, its album and its quality badge, and
            // that is the one worth queueing.
            val selected = library.firstOrNull { it.videoId == song.videoId } ?: song
            val rest = library.filter { it.videoId != selected.videoId }
            val queue = (listOf(selected) + rest).map { entry ->
                entry.copy(
                    playbackSource = source.title,
                    playbackSourceType = source.type,
                    playbackSourceId = source.id,
                ).asQueueEntry(QueueTier.CONTEXT)
            }
            c.playSongs(queue, 0) { request == playRequestGeneration }
        }
    }

    /**
     * Starts the explicit station offered by every song overflow menu.
     *
     * The related tracks come from YouTube Music's own RDAMVM watch queue.
     * Loading happens before the player is touched so a failed request cannot
     * destroy the queue already playing. Once ready, the whole old queue is
     * replaced in one Media3 operation.
     */
    val startRadio: (Song) -> Unit = { song ->
        val originalController = controller
        if (originalController != null && !refusedByHost()) {
            val request = ++playRequestGeneration
            // Ignore AutoPlay's tail: it may legitimately grow while the
            // request is in flight and does not mean the listener chose a
            // different queue. A new album/song queue does.
            val originalManualQueue = (0 until originalController.mediaItemCount)
                .map { originalController.getMediaItemAt(it) }
                .filterNot { it.fromAutoplay }
                .map { it.mediaId }
            scope.launch {
                // A pending or missing Spotify row becomes the canonical
                // Spotify queue row before it enters the player. The radio
                // seed is resolved separately, but the queued song still needs
                // the id the playback resolver knows how to open.
                val seed = song.asSpotifyQueueRow().copy(
                    radioName = song.title,
                    playbackSource = song.title,
                    playbackSourceType = PlaybackSourceType.SHARED_LINK,
                    playbackSourceId = song.videoId,
                )
                val related = loadAutoplayTracks(
                    existing = listOf(seed),
                    seedSong = seed,
                    limit = INITIAL_RADIO_TRACKS,
                ).getOrElse {
                    if (request == playRequestGeneration) {
                        Toast.makeText(context, R.string.couldnt_load_tracks, Toast.LENGTH_SHORT).show()
                    }
                    return@launch
                }
                if (related.isEmpty()) {
                    if (request == playRequestGeneration) {
                        Toast.makeText(context, R.string.couldnt_load_tracks, Toast.LENGTH_SHORT).show()
                    }
                    return@launch
                }
                val activeController = controller
                val activeManualQueue = (0 until activeController.mediaItemCount)
                    .map { activeController.getMediaItemAt(it) }
                    .filterNot { it.fromAutoplay }
                    .map { it.mediaId }
                if (request != playRequestGeneration || activeManualQueue != originalManualQueue) {
                    return@launch
                }
                // Cancel any armed crossfade/AutoPlay work and erase the old
                // cold-start snapshot before the visible queue is replaced.
                activeController.beginRadioQueue()
                val currentIndex = activeController.currentMediaItemIndex
                val currentItem = activeController.currentMediaItem
                if (currentIndex >= 0 && currentItem?.mediaId == seed.videoId) {
                    // Keep the current MediaItem itself untouched. Replacing it,
                    // even with the same song, reparses the source at position
                    // zero and audibly stops/restarts the track.
                    // Station first, old tail after: removing first leaves the
                    // current track briefly last, and AutoPlay answers that by
                    // appending this same radio a second time.
                    activeController.addMediaItems(currentIndex + 1, related.map { it.toMediaItem() })
                    val oldTail = currentIndex + 1 + related.size
                    if (oldTail < activeController.mediaItemCount) {
                        activeController.removeMediaItems(oldTail, activeController.mediaItemCount)
                    }
                    if (currentIndex > 0) activeController.removeMediaItems(0, currentIndex)
                    activeRadioSeed = seed.videoId to song.title
                } else {
                    activeRadioSeed = null
                    // Superseded: the newer request owns the queue, so claim no
                    // station. beginRadioQueue already erased the snapshot, though,
                    // so re-commit what still plays or a cold start restores nothing.
                    if (!activeController.playSongs(listOf(seed) + related, 0) { request == playRequestGeneration }) {
                        activeController.commitRadioQueue()
                        return@launch
                    }
                }
                // Make this station — never the queue from before it — what a
                // fresh process restores, even if it is killed immediately.
                activeController.commitRadioQueue()
                Toast.makeText(
                    context,
                    context.getString(R.string.radio_started, song.title),
                    Toast.LENGTH_SHORT,
                ).show()
            }
        }
    }
    /**
     * Starts Deezer-style Flow: endless personalized mix from favorites,
     * history, skips/bans and fresh recommendations.
     * Same replace-queue pattern as [startRadio]: load first, then swap.
     */
    val startFlow: (shuffled: Boolean) -> Unit = { shuffled ->
        val originalController = controller
        if (originalController != null && !refusedByHost()) {
            val request = ++playRequestGeneration
            val originalManualQueue = (0 until originalController.mediaItemCount)
                .map { originalController.getMediaItemAt(it) }
                .filterNot { it.fromAutoplay }
                .map { it.mediaId }
            scope.launch {
                // One build per session: the screen shows this same list,
                // so what plays is never a different mix.
                val built = viewModel.ensureFlowTracks()
                val tracks = if (shuffled) built.shuffled() else built
                if (tracks.isEmpty()) {
                    if (request == playRequestGeneration) {
                        Toast.makeText(context, R.string.couldnt_load_tracks, Toast.LENGTH_SHORT).show()
                    }
                    return@launch
                }
                val activeController = controller
                val activeManualQueue = (0 until activeController.mediaItemCount)
                    .map { activeController.getMediaItemAt(it) }
                    .filterNot { it.fromAutoplay }
                    .map { it.mediaId }
                if (request != playRequestGeneration || activeManualQueue != originalManualQueue) {
                    return@launch
                }
                // Same mix already queued: resume it, never restart from the
                // top. Pressing Flow while Flow plays keeps its place.
                if (activeManualQueue.isNotEmpty() &&
                    activeManualQueue.toSet() == tracks.map { it.videoId }.toSet()
                ) {
                    if (request == playRequestGeneration) activeController.play()
                    return@launch
                }
                activeController.beginRadioQueue()
                if (!activeController.playSongs(tracks, 0) { request == playRequestGeneration }) {
                    // The snapshot is already erased; keep what still plays restorable.
                    activeController.commitRadioQueue()
                    return@launch
                }
                activeController.commitRadioQueue()
                Toast.makeText(
                    context,
                    context.getString(R.string.flow_started),
                    Toast.LENGTH_SHORT,
                ).show()
            }
        }
    }
    val addToQueue: (Song) -> Unit = { song ->
        scope.launch {
            if (refusedByHost()) return@launch
            // The end of what the user queued, not the end of the queue: a song
            // asked for by name outranks whatever AutoPlay lined up behind it.
            controller?.let {
                if (ListenTogether.state.value.inParty) {
                    val upcoming = (it.mediaItemCount - (it.currentMediaItemIndex + 1)).coerceAtLeast(0)
                    if (upcoming >= 25) {
                        showQueueNotice(context.getString(R.string.party_queue_full, 25))
                        return@launch
                    }
                }
                val current = it.currentMediaItem?.toSong()
                val timeline = player.queue.takeIf { q -> q.size == it.mediaItemCount }
                    ?: (0 until it.mediaItemCount).map { idx -> it.getMediaItemAt(idx).toSong() }
                val at = QueueCoordinator.findUserQueueInsertionIndex(
                    timeline = timeline,
                    currentIndex = it.currentMediaItemIndex,
                    isNext = false,
                )
                val queued = song.copy(
                    radioName = current?.radioName,
                    playbackSource = current?.playbackSource ?: queueLabel,
                    playbackSourceType = current?.playbackSourceType ?: PlaybackSourceType.QUEUE,
                    playbackSourceId = current?.playbackSourceId,
                ).asQueueEntry(QueueTier.USER_QUEUE)
                it.addMediaItem(at, queued.toMediaItem())
                showQueueNotice(context.getString(R.string.song_added_to_queue))
            }
        }
    }
    val playNext: (Song) -> Unit = { song ->
        scope.launch {
            if (refusedByHost()) return@launch
            controller?.let {
                if (ListenTogether.state.value.inParty) {
                    val upcoming = (it.mediaItemCount - (it.currentMediaItemIndex + 1)).coerceAtLeast(0)
                    if (upcoming >= 25) {
                        showQueueNotice(context.getString(R.string.party_queue_full, 25))
                        return@launch
                    }
                }
                val current = it.currentMediaItem?.toSong()
                val timeline = player.queue.takeIf { q -> q.size == it.mediaItemCount }
                    ?: (0 until it.mediaItemCount).map { idx -> it.getMediaItemAt(idx).toSong() }
                val at = QueueCoordinator.findUserQueueInsertionIndex(
                    timeline = timeline,
                    currentIndex = it.currentMediaItemIndex,
                    isNext = true,
                )
                val queued = song.copy(
                    radioName = current?.radioName,
                    playbackSource = current?.playbackSource ?: queueLabel,
                    playbackSourceType = current?.playbackSourceType ?: PlaybackSourceType.QUEUE,
                    playbackSourceId = current?.playbackSourceId,
                ).asQueueEntry(QueueTier.USER_QUEUE)
                it.addMediaItem(at, queued.toMediaItem())
                showQueueNotice(context.getString(R.string.song_will_play_next))
            }
        }
    }
    val onSongSwipe: (Song) -> Unit = { song ->
        if (AppSettings.swipeToPlayNext.value) playNext(song) else addToQueue(song)
    }

    /**
     * Opens an artist or release page given its browse id — or, failing that,
     * its name.
     *
     * Replay's charts are the reason this exists. An artist there is counted by
     * *name*, because a name is the only thing every track carries: a browse id
     * rides along only when the row that queued the track happened to have one,
     * which for a home-feed card or an AutoPlay suggestion it does not. So half
     * the rows on a chart would have nothing to open, and a row that does
     * nothing when tapped is worse than a row that isn't tappable — it reads as
     * the app having failed rather than as the app not offering.
     *
     * Searching for the name is what the user would do next anyway, and it is
     * what the app already does to find a video's catalogue release (see
     * [YtMusicRepository.resolveAudio]). A search that finds nothing says so,
     * which is at least an answer.
     */
    fun openByName(
        browseId: String?,
        name: String,
        subtitle: String?,
        type: BrowseType,
        artwork: String? = null,
    ) {
        if (browseId != null) {
            val credit = subtitle ?: context.getString(
                if (type == BrowseType.ARTIST) R.string.artist else R.string.album,
            )
            viewModel.openDetail(browseId, name, credit, artwork, type)
            return
        }
        scope.launch {
            val filter = if (type == BrowseType.ARTIST) {
                SearchFilter.ARTISTS
            } else {
                SearchFilter.ALBUMS
            }
            val query = listOfNotNull(name, subtitle).joinToString(" ")
            val hit = YtMusicRepository.search(query, filter).getOrNull()
                ?.filterIsInstance<SearchResult.Browse>()
                ?.firstOrNull()
                ?.item
            if (hit == null) {
                Toast.makeText(
                    context,
                    context.getString(R.string.couldnt_find, name),
                    Toast.LENGTH_SHORT,
                ).show()
            } else {
                viewModel.openDetail(
                    hit.browseId,
                    hit.title,
                    hit.subtitle,
                    hit.thumbnailUrl ?: artwork,
                    hit.type,
                )
            }
        }
    }

    /**
     * A whole album, playlist or library list onto the queue in one go.
     *
     * [next] picks which of the two positions the single-track menu already
     * offers it lands in — straight after the current track, or behind
     * everything else the user queued but still ahead of AutoPlay (see
     * [addToQueue]). The list keeps its own running order either way: this
     * *adds* a release, it doesn't start one, so [QueueShuffle] has no say here.
     *
     * There is usually nothing on screen to show for it — the queue panel is
     * shut, the current track carries on — so the count is said out loud, the
     * same way a batch download is.
     */
    val queueSongs: (List<Song>, Boolean) -> Unit = { songs, next ->
        if (songs.isNotEmpty()) {
            scope.launch {
                if (refusedByHost()) return@launch
                val c = controller
                if (c == null || c.mediaItemCount == 0) {
                    // Nothing to queue behind. "Add to queue" on a silent
                    // player can only mean start here — and adding without
                    // preparing would leave the list sitting in a player that
                    // never gets round to it.
                    play(songs, 0)
                } else {
                    val toAdd = if (ListenTogether.state.value.inParty) {
                        val upcoming = (c.mediaItemCount - (c.currentMediaItemIndex + 1)).coerceAtLeast(0)
                        val slotsLeft = (25 - upcoming).coerceAtLeast(0)
                        if (slotsLeft <= 0) {
                            showQueueNotice(context.getString(R.string.party_queue_full, 25))
                            return@launch
                        }
                        songs.take(slotsLeft)
                    } else {
                        songs
                    }
                    val timeline = player.queue.takeIf { q -> q.size == c.mediaItemCount }
                        ?: (0 until c.mediaItemCount).map { idx -> c.getMediaItemAt(idx).toSong() }
                    val at = QueueCoordinator.findUserQueueInsertionIndex(
                        timeline = timeline,
                        currentIndex = c.currentMediaItemIndex,
                        isNext = next,
                    )
                    val current = c.currentMediaItem?.toSong()
                    c.addMediaItems(
                        at,
                        toAdd.map {
                            it.copy(
                                radioName = current?.radioName,
                                playbackSource = current?.playbackSource ?: queueLabel,
                                playbackSourceType = current?.playbackSourceType
                                    ?: PlaybackSourceType.QUEUE,
                                playbackSourceId = current?.playbackSourceId,
                            ).asQueueEntry(QueueTier.USER_QUEUE).toMediaItem()
                        },
                    )
                    val message = context.resources.getQuantityString(
                        if (next) R.plurals.songs_will_play_next else R.plurals.songs_added_to_queue,
                        toAdd.size,
                        toAdd.size,
                    )
                    showQueueNotice(message)
                }
            }
        }
    }
    val addSongsToQueue: (List<Song>) -> Unit = { songs -> queueSongs(songs, false) }
    val playSongsNext: (List<Song>) -> Unit = { songs -> queueSongs(songs, true) }

    // ---- Links from outside the app ----

    /**
     * A YouTube Music link tapped elsewhere on the device, a link shared into
     * BitChord, or "play something" said to the assistant — see [MusicLink].
     *
     * Keyed on the controller as well as the request, because a link is as
     * often as not what cold-starts the app: the session it has to play into is
     * still connecting the first time this runs, and returning empty-handed
     * without spending the request is what lets the second run serve it.
     */
    val linkRequest by MusicLink.pending.collectAsStateWithLifecycle()
    LaunchedEffect(linkRequest, controller) {
        val request = linkRequest ?: return@LaunchedEffect
        // Nothing here can be served without somewhere to play it — even the
        // branches that only push a page are a beat away from a tap on one of
        // its rows, and half-serving a request would spend it.
        val session = controller ?: return@LaunchedEffect
        when (request) {
            is LinkRequest.Track -> {
                val song = YtMusicRepository.trackLinks(request.videoId).getOrNull()
                if (song == null) {
                    Toast.makeText(
                        context,
                        context.getString(R.string.couldnt_open_link),
                        Toast.LENGTH_SHORT,
                    ).show()
                } else {
                    // A link is one song named on purpose, which is exactly the
                    // case [playRadio] exists for: play it and let AutoPlay
                    // carry on, rather than queueing something around it.
                    playRadio(
                        song,
                        QueueSource(sharedLinkLabel, PlaybackSourceType.SHARED_LINK, song.videoId),
                    )
                }
            }
            is LinkRequest.Page -> {
                dismissPlayer()
                // Titled by the page itself once it lands — a link carries a
                // browse id and nothing else. See MainViewModel.openDetail.
                viewModel.openDetail(request.browseId, title = "")
            }
            is LinkRequest.Search -> {
                val songs = if (!request.play) null else {
                    YtMusicRepository.search(request.query, SearchFilter.SONGS).getOrNull()
                        ?.filterIsInstance<SearchResult.Track>()
                }
                val top = songs?.firstOrNull()?.song
                if (top != null) {
                    playRadio(top, QueueSource(searchLabel, PlaybackSourceType.SEARCH))
                } else {
                    // Either the link was a search to look at, or "play X"
                    // found nothing to start — and the results are a better
                    // answer to a spoken request than silence is.
                    dismissPlayer()
                    nav.selectedTab = TAB_SEARCH
                    viewModel.searchFor(request.query)
                }
            }
            // "Play music", nothing named. The playback service restores its
            // bounded queue before the controller connects, so this resumes
            // both a live session and one recovered after process death.
            LinkRequest.Resume -> if (session.mediaItemCount > 0) session.play()
        }
        MusicLink.handled()
    }

    // ---- Album / playlist menu ----

    /**
     * Holding an album or playlist card, wherever one is drawn.
     *
     * Artists are left out. An artist page is a selection of their work rather
     * than a running order, and "add Radiohead to the queue" has no answer that
     * isn't a guess — so holding an artist card does nothing, as it did before.
     */
    val onBrowseLongPress: (ShelfItem) -> Unit = { item ->
        val id = item.browseId
        val type = id?.let { viewModel.browseTypeOf(it) }
        if (id != null && type != BrowseType.ARTIST) {
            openBrowseMenu(
                BrowseTarget(
                    browseId = id,
                    title = item.title,
                    subtitle = item.subtitle,
                    thumbnailUrl = item.thumbnailUrl,
                    type = type ?: BrowseType.OTHER,
                    downloadId = downloadIdFor(id),
                ),
            )
        }
    }

    /**
     * The track a song card stands for, or null if the card is a collection.
     *
     * The card's own subtitle is billed as "Song • Chelsea Wolfe"; only the
     * credit belongs in the field the player, mini player and everything
     * downstream read.
     */
    val shelfSong: (ShelfItem) -> Song? = { item ->
        item.videoId?.let { videoId ->
            Song(
                videoId = videoId,
                title = item.title,
                artist = InnertubeParser.artistFromSubtitle(item.subtitle),
                thumbnailUrl = item.thumbnailUrl,
            )
        }
    }

    /**
     * Whether this track is on the device, and so playable without a network.
     */
    val isOnDevice: (String) -> Boolean = { videoId ->
        Downloads.snapshotSongs().any { it.videoId == videoId }
    }

    /**
     * Quick Picks as a page: the feed's own shelf, or the device's library
     * when there is no feed to ask.
     *
     * Offline the list is the whole library, not the twenty the Home row
     * shows: the row is what fits on a screen, the page is the set.
     */
    val homeQuickPicksItemsState = viewModel.homeQuickPicksItems.collectAsStateWithLifecycle()
    //
    // Derived and read by the page, not here: offline it is retaken for every
    // file a download saves, and that is the Quick Picks page's business, not
    // the root's.
    //
    // Both inputs are read inside, not keyed on: the home's quick picks land
    // whenever the home loads (from its cache, then from the network), and
    // that is the Quick Picks page's business too, not the root's.
    val quickPicksSongsState = remember(offlineActiveState, homeQuickPicksItemsState) {
        derivedStateOf {
            if (offlineActiveState.value) {
                // Read for its changes: the songs come off the store itself.
                savedDownloadsState.value
                Downloads.snapshotSongs()
                    .filter { it.videoId.isNotBlank() }
                    .sortedByDescending { it.localDateAddedSeconds ?: 0L }
            } else {
                // The set behind the arrow, kept whole whether the row is on the
                // page or not: hiding the row on Home says nothing about the set.
                homeQuickPicksItemsState.value.mapNotNull { item -> shelfSong(item) }
            }
        }
    }

    /**
     * Plays the whole Quick Picks set.
     *
     * Offline the set is the device's library, and it plays all of it: a
     * library of forty tracks that plays four of them is not a library, it is
     * a preview.
     */
    val playQuickPicks: (Boolean) -> Unit = { shuffled ->
        val songs = quickPicksSongsState.value
        if (songs.isNotEmpty()) {
            val request = ++playRequestGeneration
            activeRadioSeed = null
            scope.launch {
                if (refusedByHost()) return@launch
                val c = controller ?: return@launch
                // Shuffle goes on before the queue is built, so the queue is
                // built shuffled rather than played shuffled.
                val ordered = if (shuffled) songs.shuffled() else songs
                val source = QueueSource(
                    title = quickPicksLabel,
                    type = PlaybackSourceType.HOME,
                )
                val queue = ordered.map { entry ->
                    entry.copy(
                        playbackSource = source.title,
                        playbackSourceType = source.type,
                    ).asQueueEntry(QueueTier.CONTEXT)
                }
                c.playSongs(queue, 0) { request == playRequestGeneration }
            }
        }
    }

    /**
     * The smart download for the show on screen.
     *
     * The episodes of it the listener has already played, and the few that
     * came after the last of them — the ones published since. Not the whole
     * back catalogue: a smart download is what a listener wants on the device
     * before the next drive, and the episodes they have already heard are the
     * ones they may want again.
     *
     * [anchor] is the episode the action was taken from, when it was taken
     * from one; the show's own last played episode otherwise.
     */
    fun smartDownloadPodcast(anchor: Song?) {
        val loaded = (itunesEpisodes as? UiState.Success)?.data.orEmpty()
        // An episode menu opened outside its show (Continue Listening, Home)
        // finds the last opened show's feed here, so that feed and its history
        // are only used when the anchor is one of that show's episodes: listed
        // in its feed, or played from it.
        val showId = nav.itunesPodcastId
        val sameShow = anchor == null ||
            loaded.any { it.videoId == anchor.videoId } ||
            (showId != null && com.music.bitchord.data.settings.PodcastLibrary.recentEpisodes()
                .any { it.optString("url") == anchor.videoId && it.optString("collectionId") == showId })
        val feed = if (sameShow) loaded else emptyList()
        val played = if (sameShow) showId?.let { viewModel.playedEpisodes(it) }.orEmpty() else emptyList()
        val seed = if (anchor != null) listOf(anchor) + played else played
        val picked = com.music.bitchord.data.podcast.PodcastSmartDownload.select(feed, seed)
        if (picked.isEmpty()) return
        Downloads.enqueueAll(context, picked, "Podcast")
        Toast.makeText(
            context,
            context.getString(R.string.smart_download_started, picked.size),
            Toast.LENGTH_SHORT,
        ).show()
    }

    /**
     * Holding a card on a feed whose shelves mix tracks with collections —
     * Quick picks and Recently played are songs, Listen again is either.
     *
     * [onBrowseLongPress] alone answered only half of them: a track card
     * carries a videoId and no browse id, so holding one fell through its
     * null check and nothing opened. Dispatched on the same test as the tap
     * below, so a card that plays a song offers the track menu and a card that
     * opens a page offers the album / playlist one.
     */
    val onShelfLongPress: (ShelfItem) -> Unit = { item ->
        val song = shelfSong(item)
        if (song != null) openSongMenu(song) else onBrowseLongPress(item)
    }

    /**
     * Hands [action] the target's whole track list.
     *
     * A card has no tracks behind it — its page was never opened — so the
     * listing is fetched first, all of it, and the menu that asked has already
     * closed by the time it lands. A release page's overflow passes the rows it
     * is already showing and this is immediate.
     *
     * Album rows arrive with no album name of their own, the same way they do on
     * the page (see `withAlbum` below), so the title is stamped on here too —
     * otherwise a track queued from an album card reaches the player and the
     * download folder with nothing to file it under.
     */
    val withBrowseSongs: (BrowseTarget, (List<Song>) -> Unit) -> Unit = { target, action ->
        val stamp: (List<Song>) -> Unit = { songs ->
            action(
                songs.map { song ->
                    song.copy(
                        albumName = if (target.type == BrowseType.ALBUM) {
                            song.albumName ?: target.title
                        } else {
                            song.albumName
                        },
                        playbackSource = target.title,
                        playbackSourceType = PlaybackSourceType.BROWSE,
                        playbackSourceId = target.browseId,
                    )
                },
            )
        }
        when {
            target.songs.isNotEmpty() -> stamp(target.songs)
            target.browseId == null ->
                Toast.makeText(context, context.getString(R.string.no_tracks_here), Toast.LENGTH_SHORT).show()
            else -> viewModel.collectSongs(target.browseId, target.thumbnailUrl) { result ->
                result.fold(
                    onSuccess = stamp,
                    onFailure = {
                        val message = it.message ?: context.getString(R.string.couldnt_load_tracks)
                        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
                    },
                )
            }
        }
    }

    /**
     * Plays a mix card from the top: Radio's Your Mixes, where a tap plays
     * rather than opens. The tracks are fetched first, as the card's Play in
     * the playlist menu fetches them.
     */
    val playMix: (ShelfItem) -> Unit = { item ->
        withBrowseSongs(
            BrowseTarget(
                browseId = item.browseId,
                title = item.title,
                subtitle = item.subtitle,
                thumbnailUrl = item.thumbnailUrl,
                type = BrowseType.PLAYLIST,
            ),
        ) { songs ->
            setShuffleForNextQueue(false)
            play(songs, 0)
        }
    }

    // ---- Downloads ----
    // Two permissions, and never both on one device: writing to the shared
    // Music folder needs storage access below API 29 and none at all from
    // 29 on, where MediaStore grants an app its own rows; notifications are
    // only asked for from API 33. So the branches below are mutually exclusive
    // by SDK level, and nothing here can stack two dialogs on each other.
    var downloadPending by remember { mutableStateOf<List<Song>>(emptyList()) }
    /**
     * What the pending batch was asked for as, held alongside it for the same
     * reason: the storage-permission dialog is a round trip through another
     * process, and the release has to survive it or a whole album granted
     * permission arrives as forty loose tracks.
     */
    var downloadPendingFrom by remember { mutableStateOf<DownloadTarget?>(null) }
    val notifyPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { /* Refusing costs the progress notification, not the download. */ }
    val storagePermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        val songs = downloadPending
        val from = downloadPendingFrom
        downloadPending = emptyList()
        downloadPendingFrom = null
        when {
            songs.isEmpty() -> Unit
            granted -> {
                Downloads.enqueueAll(context, songs, from?.title)
                if (from != null) Downloads.markRequested(from.id, songs.map { it.videoId })
            }
            // The one case where refusing is fatal: below API 29 there is no
            // other way to reach the Music folder.
            else -> Toast
                .makeText(context, context.getString(R.string.storage_required_save), Toast.LENGTH_SHORT)
                .show()
        }
    }
    val mediaPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            viewModel.reloadLocalDetail("local:all")
            viewModel.reloadLocalDetail("local:downloads")
            viewModel.loadLibrarySongs()
        } else {
            Toast.makeText(context, context.getString(R.string.storage_required_read), Toast.LENGTH_SHORT).show()
        }
    }
    val mediaPermission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        Manifest.permission.READ_MEDIA_AUDIO
    } else {
        Manifest.permission.READ_EXTERNAL_STORAGE
    }
    // The Search tab's Library source reads the Local Music folder, so it asks
    // for the same permission opening that folder does.
    val onSearchSourceChange: (SearchSource) -> Unit = { source ->
        if (source == SearchSource.LIBRARY && !LocalMediaRepository.hasStoragePermission(context)) {
            mediaPermissionLauncher.launch(mediaPermission)
        }
        viewModel.setSearchSource(source)
    }
    // The search field's own text and caret — see [NavSearchState.textValue].
    //
    // Kept here, above the bar, because the bar is rebuilt every time it
    // folds and unfolds, and a text field that is rebuilt starts with its
    // caret at the very beginning of its text: tapping back into a search
    // that had already been typed put the cursor in front of everything that
    // had been written, and every character after that went in front of it
    // too.
    var searchTextValue by remember { mutableStateOf(TextFieldValue("")) }
    // The query comes from the view model, and so can change without the
    // field having been touched — a suggestion picked, the field cleared. When
    // it does, the field takes it and puts the caret at the end of it.
    LaunchedEffect(query) {
        if (searchTextValue.text != query) {
            searchTextValue = TextFieldValue(query, TextRange(query.length))
        }
    }
    // Whether the Search page itself is on screen, rather than a page opened
    // over the Search tab (a release from the results, Settings). The bar's
    // search form — the field, held unfolded, its own back — belongs to the
    // page: kept up over the pages opened from it, the bar never folded on
    // them and back from one of them left Search altogether.
    val onSearchPage = nav.selectedTab == TAB_SEARCH &&
        rootPageKey(nav, sheets, podcastUi.showContinueListening, detail, detailStackIds.size) == "$TAB_KEY$TAB_SEARCH"
    // Typing belongs to the Search page too: a page opened over it while the
    // keyboard was up ends that, and coming back finds the results with the
    // keyboard down. Gated above for the frame before this runs.
    LaunchedEffect(onSearchPage) {
        if (!onSearchPage) searchKeyboardActive = false
    }
    val navSearchState = NavSearchState(
        visualActive = searchVisualActive && onSearchPage,
        onSearchPage = onSearchPage,
        keyboardActive = searchKeyboardActive && onSearchPage,
        query = query,
        textValue = searchTextValue,
        onTextValueChange = {
            searchTextValue = it
            viewModel.onQueryChange(it.text)
        },
        onQueryChange = viewModel::onQueryChange,
        onSubmit = {
            searchKeyboardActive = false
            viewModel.submitSearch()
        },
        searchSource = searchSource,
        onToggleSource = {
            // Four sources, so the button cycles: YouTube, Spotify, Apple
            // Music, the device's own folder, and round again.
            onSearchSourceChange(
                when (searchSource) {
                    SearchSource.YOUTUBE -> SearchSource.SPOTIFY
                    SearchSource.SPOTIFY -> SearchSource.APPLE
                    SearchSource.APPLE -> SearchSource.LIBRARY
                    SearchSource.LIBRARY -> SearchSource.YOUTUBE
                },
            )
        },
        onTapSearchIcon = {
            if (nav.selectedTab != TAB_SEARCH) nav.lastSearchTab = nav.selectedTab
            viewModel.clearDetail()
            viewModel.closeMoodGenre()
            nav.showSettings = false
            nav.showAccountScrobbling = false
            nav.showSources = false
            nav.showListenTogether = false
            nav.showEqualizer = false
            nav.showReplay = false
            nav.settingsSubScreen = null
            sheets.showHistory = false
            sheets.showFlow = false
            sheets.showSpotify = false
            sheets.spotifyFromSettings = false
            sheets.libraryShowAll = null
            nav.selectedTab = TAB_SEARCH
            searchVisualActive = true
            searchKeyboardActive = false
        },
        onTapBar = { searchKeyboardActive = true },
        onExit = {
            searchKeyboardActive = false
            searchVisualActive = false
            nav.selectedTab = nav.lastSearchTab.takeIf { it != TAB_SEARCH } ?: TAB_HOME
        },
        onCloseKeyboard = { searchKeyboardActive = false },
        focusRequester = searchNavFocus,
    )
    // Shared by the Library tab itself and by a shelf's "Show all" page, so a
    // card opens the same way from either.
    val onLibraryItemClick: (ShelfItem) -> Unit = { item ->
        // Podcast shelves in the Library: open an Apple-catalogue show, or play
        // a hearted "Episodes for later" episode straight from its URL.
        val podcastId = item.browseId?.takeIf { it.startsWith("itunes:") }?.removePrefix("itunes:")
        when {
            podcastId != null -> {
                nav.itunesPodcastId = podcastId
                viewModel.itunesShow(podcastId)?.let {
                    viewModel.recordRecentShow(it.collectionId, it.name, it.artworkUrl, it.feedUrl)
                }
                viewModel.openItunesPodcast(podcastId)
            }
            item.videoId?.startsWith("http") == true -> {
                playWithResume(listOf(Song(
                    videoId = item.videoId!!,
                    title = item.title,
                    artist = item.subtitle,
                    thumbnailUrl = item.thumbnailUrl,
                )), 0)
            }
            else -> item.browseId?.let { id ->
            if (id == SPOTIFY_BROWSE_ID) {
                sheets.spotifyFromSettings = false
                sheets.showSpotify = true
                return@let
            }
            // The books are not a YouTube release: their pages are our own,
            // because a chapter is a file rather than a track.
            if (id == com.music.bitchord.ui.screens.AUDIOBOOKS_BROWSE_ID) {
                nav.showAudiobooks = true
                viewModel.loadAudiobooks(audiobookQuery.takeIf { it.isNotBlank() })
                return@let
            }
            if ((id == "local:all" || id == "local:downloads") && !LocalMediaRepository.hasStoragePermission(context)) {
                mediaPermissionLauncher.launch(mediaPermission)
            }
            // Left set rather than cleared: a card opened from a shelf's
            // "Show all" page stacks a detail page over it exactly as one
            // opened from the Library tab stacks over that, so back from the
            // release lands on the grid rather than skipping past it. Every
            // place that reads `libraryShowAll` alongside `detail` favours
            // `detail` while both are set — see the AnimatedContent below.
            viewModel.openDetail(
                browseId = id,
                title = item.title,
                subtitle = item.subtitle,
                thumbnailUrl = item.thumbnailUrl,
            )
            }
        }
    }
    // Takes a list so a single tap on an album/playlist header can queue the
    // whole thing — the permission dance only needs to happen once for the
    // batch, not once per track.
    //
    // [from] is what the list *is*, when it is a release rather than a
    // selection: an album or a playlist. It is recorded whole, so the Downloads
    // page can offer the thing that was tapped back rather than the forty rows
    // it decomposed into — see [Downloads.rememberCollection]. Null for a single
    // track, which is not a release however many of them are asked for one at a
    // time.
    val startDownload: (List<Song>, DownloadTarget?) -> Unit = { requested, from ->
        val saved = Downloads.saved.value
        // Already on disk, and already queued or running: neither needs asking
        // again. What's left is what a tap on "Download" actually means.
        //
        // The release's cover is stamped onto any row that hasn't got one, as a
        // last check before the tap becomes a file.
        //
        // An album page bills its artwork once, in the header — its track rows
        // carry no thumbnail at all, see [InnertubeParser.parseResponsiveListItem]
        // — and a row that reaches [MediaTagger.artworkFor] with a null url is a
        // track saved with no cover in the file and none in [SavedSongMetadata]
        // either, so nothing downstream can draw one afterwards.
        // `MainViewModel.withArtwork` normally fills those in as a page loads and
        // covers the usual route here; this is the backstop for a list that
        // reached this function some other way, and it is worth having precisely
        // because the failure is silent and permanent — the file is written
        // without a cover, and re-downloading adopts the untagged copy rather
        // than replacing it.
        val songs = requested
            .filter { it.videoId !in saved }
            .map { song ->
                val cover = from?.thumbnailUrl
                if (song.thumbnailUrl.isNullOrBlank() && !cover.isNullOrBlank()) {
                    song.copy(thumbnailUrl = cover)
                } else {
                    song
                }
            }
        // Asked here as well as inside [Downloads.enqueue] — not instead of it.
        // Enqueue is the invariant and has to refuse whoever calls it, including
        // the storage-permission continuation below, which resumes long enough
        // after this check for the connection to have changed under it. This is
        // the one place that knows the tap was for forty tracks and can say so
        // once, rather than leaving forty identical failed rows to be read.
        // A copy out of the song cache spends no data, so Wi-Fi only does not
        // refuse a batch that asked for one — [Downloads.prepare] still refuses
        // the tracks in it the cache turns out not to hold whole.
        val blocked = songs.isNotEmpty() && !AppSettings.downloadsAllowedNow &&
            songs.none { Downloads.wantsCachedCopy(it.videoId) }
        // Two refusals, two reasons: blaming the Wi-Fi setting for an offline
        // switch would send the listener to the wrong page.
        val offlineRefusal = AppSettings.effectiveOffline.value
        if (songs.isNotEmpty() && !blocked) {
            val needsStorage = AppSettings.exportDownloads.value && DownloadStore.needsLegacyPermission() &&
                ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE,
                ) != PackageManager.PERMISSION_GRANTED

            // Asked for here rather than at launch because here is where it means
            // something: a download is the first thing this app does that the user
            // is expected to walk away from.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.POST_NOTIFICATIONS,
                ) != PackageManager.PERMISSION_GRANTED
            ) {
                notifyPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            }

            if (needsStorage) {
                downloadPending = songs
                downloadPendingFrom = from
                storagePermission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            } else {
                Downloads.enqueueAll(context, songs, from?.title)
                if (from != null) Downloads.markRequested(from.id, songs.map { it.videoId })
            }
        }
        // Recorded for everything that was asked for, not just what still has to
        // be fetched: a release whose tracks are already on the device is still
        // that release, and the point of the record is to group them. Skipped
        // only when the whole batch was refused, since then there will be
        // nothing on disk for it to group.
        if (from != null && !blocked) {
            Downloads.rememberCollection(from, requested)
            // A collection cover is not part of any audio file. Cache the
            // header image separately so its Downloads card still has artwork
            // with no connection, then atomically replace the remote URL in
            // the persisted collection record.
            if (!from.thumbnailUrl.isNullOrBlank()) {
                scope.launch(Dispatchers.IO) {
                    MediaTagger.cacheArtwork(context.applicationContext, from.thumbnailUrl)
                        ?.let { Downloads.rememberCollectionArtwork(from.id, it) }
                }
            }
        }
        when {
            // The row's own icon reports a queued download, so a single tap
            // normally needs no toast — but a refused one leaves the row exactly
            // as it was, and a button that visibly does nothing is worse than a
            // long message. So this one is said whatever the count.
            blocked -> Toast.makeText(
                context,
                context.getString(
                    if (offlineRefusal) R.string.offline_download_refusal
                    else R.string.wifi_only_download_refusal,
                ),
                Toast.LENGTH_LONG,
            ).show()
            requested.size > 1 -> {
                val message = if (songs.isEmpty()) {
                    context.getString(R.string.already_downloaded)
                } else {
                    context.resources.getQuantityString(
                        R.plurals.downloading_song_count,
                        songs.size,
                        songs.size,
                    )
                }
                Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
            }
        }
    }
    /**
     * One track on its own, which is never a release.
     *
     * A track reached through AutoPlay or a radio queue often has no duration
     * string at all — YouTube's watch-queue rows don't always send
     * `lengthText` — while the player itself knows exactly how long the same
     * track runs once it has loaded. Backfilled from there when it's the song
     * on screen, so downloading it isn't handed a duration of zero and
     * silently skipped for lyrics — see [LyricsTag.forTrack].
     */
    val downloadSong: (Song) -> Unit = { song ->
        val withDuration = if (song.durationMillis() <= 0L &&
            player.song?.videoId == song.videoId && player.durationMs > 0L
        ) {
            song.copy(durationText = formatDurationText(player.durationMs))
        } else {
            song
        }
        startDownload(listOf(withDuration), null)
    }
    // The Cached songs folder's downloads. The song cache already holds these
    // tracks, so they are saved from its copy — no data spent, no connection
    // needed — rather than fetched afresh at the Download quality setting. See
    // [Downloads.preferCachedCopy]. The folder's own second line ("YouTube ·
    // 4.2 MB") is the cache's, not the file's, and stays behind.
    val downloadFromCache: (List<Song>) -> Unit = { songs ->
        val cleaned = songs.map { it.copy(downloadFormat = null, localDateAddedSeconds = null) }
        Downloads.preferCachedCopy(cleaned.map { it.videoId })
        startDownload(cleaned, null)
    }
    val removedFromCacheMessage = stringResource(R.string.removed_from_cache)
    // Takes a track out of the song cache, from its menu. An open Cached songs
    // folder re-reads itself off [AudioCache.contentsChanged].
    val removeFromCache: (Song) -> Unit = { song ->
        scope.launch {
            if (AudioCache.remove(song.videoId) > 0) showQueueNotice(removedFromCacheMessage)
        }
    }

    // Content padding leaves room for the frosted bar above and the tab bar
    // (plus mini player) below, so nothing is ever trapped under the glass.
    //
    // The top is measured off the bar rather than guessed at: the bar is pinned
    // under the status bar inset, and that inset varies by device and by window,
    // so a fixed number only ever lines up on the one device it was picked on.
    // See [topBarContentPadding].
    // The floating bars (top bar, mini player, nav bar) report their measured
    // pixel height here; the content's bottom padding is driven by it so a
    // short page doesn't sit above a large fixed empty band — the reservation
    // is exactly the bars, no more.
    val floatingBarsHeight = remember { mutableIntStateOf(0) }
    // One instance, with the bars' height read when the padding is asked for
    // (in a list's measure, mostly) rather than here. Read here, it put the
    // root in every frame of a fold, a search morph or the mini player coming
    // in: the bars' height changes on each of them, and every frame it did
    // recomposed this whole composable for a padding only layout uses.
    val listTopPadding = topBarContentPadding()
    val listDensity = LocalDensity.current
    val listPadding: PaddingValues = remember(listTopPadding, listDensity, floatingBarsHeight) {
        BarsContentPadding(top = listTopPadding) {
            with(listDensity) { floatingBarsHeight.intValue.toDp() } + 16.dp
        }
    }

    // What colour the page currently under the bars is. The fades either end
    // of the screen are flat colour wherever their blur has least to say, so
    // handing them the theme's background puts a black band on a page that is
    // washed in an artwork's colour instead. Off a detail page this resolves
    // to the theme's background anyway, which is exactly right there.
    //
    // An artist page is coloured from Apple's art when it has some, so this has
    // to read the same source the page does or the bars stay the YouTube photo's
    // colour while the page beneath them has moved on.
    val appleArtVersion by AppleArtistArtRepository.updates.collectAsStateWithLifecycle()
    val detailApple = remember(detail?.title, detail?.type, appleArtVersion) {
        detail?.takeIf { it.type == BrowseType.ARTIST }
            ?.let { AppleArtistArtRepository.cached(it.title) }
    }
    val detailPalette = rememberArtworkPalette(
        imageUrl = detailApple?.heroUrl ?: detail?.thumbnailUrl,
        keyColors = detailApple?.keyColors(),
    )

    // One set of numbers for the cards, the page, the stories and the shared
    // picture, so they cannot disagree. Read while any of them is on screen —
    // which includes the Library tab, since the cards live at the top of it.
    // See [rememberReplayState].
    val replayOpen = nav.showReplay || nav.replayStory != null || nav.showReplayShare ||
        (libraryReplayVisible && nav.selectedTab == TAB_LIBRARY && detail == null && !nav.showSettings)
    val replayPageOpen = nav.showReplay || nav.replayStory != null || nav.showReplayShare
    val (replay, setReplayPeriod) = rememberReplayState(replayOpen, replayPageOpen)
    val replayCards = remember(replay.summary) {
        replay.summary?.takeUnless { it.isEmpty }?.cards(context).orEmpty()
    }

    // ---- The track in the player ----
    // Whatever started this track knew its title and its artwork, but rarely
    // which album or artist page it belongs to. Fill that in while the player
    // is actually up — when the sheet is raised, so playing an album from the
    // mini player still costs nothing.
    val playerShowing = showNowPlaying
    var links by remember { mutableStateOf<Song?>(null) }
    LaunchedEffect(player.song?.videoId, playerShowing) {
        links = null
        sheets.linksLoading = false
        if (!playerShowing) return@LaunchedEffect
        val current = player.song ?: return@LaunchedEffect
        if (current.albumId != null && current.artistId != null) return@LaunchedEffect
        sheets.linksLoading = true
        links = YtMusicRepository.trackLinks(current.videoId).getOrNull()
        sheets.linksLoading = false
    }
    val playerSong = player.song?.let { current ->
        val extra = links?.takeIf { it.videoId == current.videoId } ?: return@let current
        current.copy(
            artistId = current.artistId ?: extra.artistId,
            albumId = current.albumId ?: extra.albumId,
            albumName = current.albumName ?: extra.albumName,
        )
    }
    // A row out of Spotify's catalogue has no YouTube id of its own, and the
    // rating is written against the recording behind it. Resolving the row
    // while it plays is what lets the heart show the rating of a recording
    // that was liked earlier, and what lets a tap on it cost nothing.
    LaunchedEffect(player.song?.videoId) {
        player.song?.let { viewModel.prepareRatingTarget(it) }
    }
    // The three-dot menu snapshots the track into sheets.songMenu.song when it's opened,
    // so a menu opened before the lookup above resolves would otherwise be
    // stuck without album/artist rows even after the ids come in. Keep it in
    // sync while it's showing this track.
    // Only the missing ids are filled in: the held row may be a different
    // entry of the same track (its own setVideoId), and replacing it would
    // point the menu's actions at the playing entry instead.
    LaunchedEffect(playerSong) {
        if (playerSong == null) return@LaunchedEffect
        sheets.songMenu.song?.takeIf { it.videoId == playerSong.videoId }?.let { held ->
            sheets.songMenu.song = held.copy(
                artistId = held.artistId ?: playerSong.artistId,
                albumId = held.albumId ?: playerSong.albumId,
                albumName = held.albumName ?: playerSong.albumName,
            )
        }
    }

    // The queue screen's swipes, held-row menu, multi-select and Undo. One
    // object for the life of the app; its callbacks are refreshed here.
    val queueEditing = remember { QueueEditing() }
    // Every edit names its rows by entry, not by index alone, so a queue that
    // changed under the screen can't have the wrong rows edited.
    queueEditing.onSwipeToQueue = { index, song ->
        controller?.moveQueueRowsToUser(
            listOf(QueueEdits.Target(index, song)),
            AppSettings.swipeToPlayNext.value,
            player.queue,
        ) == true
    }
    queueEditing.onSongMenu = { _, queueSong ->
        // Hung off the held row, in the player's own window, without the
        // rows that are about the track playing now.
        val held = LongPressOrigin.consume()?.bounds
        sheets.songMenu.fromPlayer = true
        sheets.songMenu.fromQueue = true
        sheets.songMenu.fromHistory = false
        sheets.songMenu.origin = null
        sheets.songMenu.queueAnchor = held?.let {
            androidx.compose.ui.unit.IntRect(it.left.toInt(), it.top.toInt(), it.right.toInt(), it.bottom.toInt())
        }
        sheets.songMenu.song = queueSong
    }
    val offerQueueUndo: (QueueEdits.Removal?, Boolean) -> Unit = { removal, cleared ->
        if (removal != null && removal.rows.isNotEmpty()) {
            val kind = when {
                cleared -> QueueUndoKind.Cleared
                removal.rows.size == 1 -> QueueUndoKind.RemovedOne(removal.rows.first().song.title)
                else -> QueueUndoKind.RemovedMany(removal.rows.size)
            }
            queueEditing.undo = QueueUndoNotice(System.nanoTime(), kind) {
                controller?.restoreQueueRows(removal)
            }
        }
    }
    queueEditing.onSwipeRemove = { index, song ->
        offerQueueUndo(controller?.removeQueueRows(listOf(QueueEdits.Target(index, song)), player.queue), false)
    }
    queueEditing.onBulkAction = { targets, action ->
        // The songs the user ticked, as the screen showed them — not whatever
        // sits at those indices in the queue by now.
        val songs = targets.map { it.song }
        when (action) {
            QueueBulkAction.REMOVE -> offerQueueUndo(controller?.removeQueueRows(targets, player.queue), false)
            QueueBulkAction.PLAY_NEXT -> controller?.moveQueueRowsToUser(targets, toHead = true, known = player.queue)
            QueueBulkAction.PLAYLIST -> if (songs.isNotEmpty()) {
                viewModel.loadPlaylists()
                sheets.playlistPick.songs = songs
                sheets.playlistPick.title = null
                sheets.playlistPick.artwork = null
            }
            // A local file has nothing to download.
            QueueBulkAction.DOWNLOAD -> songs.filter { it.localUri == null }
                .takeIf { it.isNotEmpty() }
                ?.let { startDownload(it, null) }
        }
    }

    // The player's whole parameter list, kept apart from the sheet that
    // mounts it so the sheet's own setup reads on its own.
    val nowPlaying: @Composable (Song) -> Unit = { song ->
        val effectiveSong = versions.optimisticVersionSong?.takeIf {
            it.videoId == versions.convertedAudioId || it.videoId == versions.convertedVideoId || it.videoId == versions.keepVideoId ||
            it.videoId == YtMusicRepository.cachedAudioVersion(song.videoId)?.videoId ||
            it.videoId == YtMusicRepository.cachedVideoVersion(song.videoId)?.videoId
        } ?: song
        val displayedSong = activeRadioSeed
            ?.takeIf { (videoId, _) -> effectiveSong.radioName == null && videoId == effectiveSong.videoId }
            ?.let { (videoId, name) ->
                effectiveSong.copy(
                    radioName = name,
                    playbackSource = name,
                    playbackSourceType = PlaybackSourceType.SHARED_LINK,
                    playbackSourceId = videoId,
                )
            }
            ?: effectiveSong
        val conversionPromptHistory by AppSettings.videoConversionPromptHistory.collectAsStateWithLifecycle()
        val playedBy = partyState
            .takeIf {
                it.inParty && it.playback.track?.videoId == displayedSong.videoId
            }
            ?.playback
            ?.let { playback ->
                playback.startedByName?.takeIf(String::isNotBlank)
                    ?: partyState.members.firstOrNull {
                        it.memberId == playback.startedBy
                    }?.displayName?.takeIf(String::isNotBlank)
            }
        // What the AirPlay mark in the player's bottom row is tinted on: green
        // only while the sound is on a receiver. Collected whole and read for
        // the one flag, because the route list changes far less often than the
        // player redraws.
        val castState by CastController.state.collectAsStateWithLifecycle()
        CompositionLocalProvider(LocalQueueEditing provides queueEditing) {
        NowPlayingScreen(
            song = displayedSong,
            playedBy = playedBy,
            colors = com.music.bitchord.ui.player.PlayerColorOverrides(
                accent = playerAccentColor?.let { Color(it) },
                seekbar = playerSeekbarColor?.let { Color(it) },
                text = playerTextColor?.let { Color(it) },
                lyrics = playerLyricsColor?.let { Color(it) },
                lyricsButtons = playerLyricsButtonsColor?.let { Color(it) },
                lyricsSource = playerLyricsSourceColor?.let { Color(it) },
            ),
            isAiTrack = remember(displayedSong, aiArtists) {
                AppSettings.isSongAi(displayedSong)
            },
            transportSmoothness = transportSmoothness,
            accountName = account?.name,
            windowWidth = windowWidth,
            windowHeight = windowHeight,
            onClose = dismissPlayer,
            castConnected = castState.casting,
            isPlaying = player.isPlaying,
            isLoading = playPauseBusy,
            position = player.position,
            durationMs = player.durationMs,
            audioVersionSwitching = versions.switchingAudioVersion,
            videoConversionPrompt = if (
                AppSettings.videoConversionPromptEnabled.value &&
                    !displayedSong.isVideo && displayedSong.videoId.isNotBlank() &&
                    !partyState.inParty && !versions.switchingAudioVersion
            ) {
                VideoConversionPrompt(
                    trackId = displayedSong.videoId,
                    alreadyShown = displayedSong.videoId in conversionPromptHistory,
                    onShown = { AppSettings.markVideoConversionPromptShown(displayedSong.videoId) },
                    onConvert = {
                        scope.launch { switchToVideo(displayedSong, pauseWhileResolving = false) }
                    },
                )
            } else {
                null
            },
            qualityUpgraded = player.isQualityUpgraded,
            onPlayPause = {
                togglePlayPause()
            },
            onNext = { controller?.seekToNextMediaItem() },
            onPrevious = { controller?.seekToPrevious() },
            onBlockedControl = showHostOnlyNotice,
            onSeekFraction = { fraction ->
                controller?.let { player ->
                    // Read at the moment of the seek, not from the
                    // polled snapshot the screen draws with: a track
                    // change updates the current item before it updates
                    // the duration, so a fraction dropped seconds after
                    // a transition would otherwise be scaled by the
                    // previous song's length.
                    //
                    // The row's claimed runtime stands in when the player
                    // has none — an addon stream with no stated length
                    // leaves the timeline at C.TIME_UNSET, and scaling a
                    // tap by "unknown" is why the scrubber stopped
                    // responding on those sources. See
                    // [com.music.bitchord.playback.claimedDurationMs].
                    val duration = player.duration.takeIf { it > 0L }
                        ?: player.currentMediaItem?.claimedDurationMs()
                        ?: 0L
                    if (duration > 0L) {
                        player.seekTo(
                            (fraction * duration).toLong()
                                .coerceIn(0L, (duration - SEEK_END_GUARD_MS).coerceAtLeast(0L)),
                        )
                    }
                }
            },
            onSeek = { target ->
                controller?.let { player ->
                    // Clamped here rather than at each caller because
                    // not every caller can clamp. The scrubber's target
                    // is a fraction of the duration and cannot overrun,
                    // but a tapped lyric line seeks to a timestamp from
                    // whichever transcription matched on title, artist
                    // and duration — and a match against a slightly
                    // longer master puts every line late, so a tap near
                    // the end asks for a position past the end of this
                    // stream. Media3 answers that by clamping to the
                    // final millisecond, which ends the track and starts
                    // the next one: tapping the last line of a song
                    // skipped it.
                    val duration = player.duration.takeIf { it > 0L }
                        ?: player.currentMediaItem?.claimedDurationMs()
                        ?: 0L
                    player.seekTo(
                        if (duration > 0L) {
                            target.coerceIn(0L, (duration - SEEK_END_GUARD_MS).coerceAtLeast(0L))
                        } else {
                            target.coerceAtLeast(0L)
                        },
                    )
                }
            },
            queue = player.queue,
            queueIndex = player.queueIndex,
            hasPrevious = player.hasPrevious,
            hasNext = player.hasNext,
            repeatMode = player.repeatMode,
            shuffleEnabled = shuffleEnabled,
            autoplayEnabled = autoplayEnabled,
            signedIn = signedIn,
            likeStatus = likeStatuses[song.videoId] ?: LikeStatus.INDIFFERENT,
            onToggleLike = { viewModel.toggleLike(song) },
            // The service owns both the queue and the Shuffle state. Keeping
            // the toggle on that side prevents the UI from changing the icon
            // before its asynchronous reorder command has actually landed.
            onToggleShuffle = { controller?.toggleShuffle() },
            onCycleRepeat = {
                controller?.let {
                    val next = when (it.repeatMode) {
                        Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
                        Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
                        else -> Player.REPEAT_MODE_OFF
                    }
                    // Persist the new repeat mode so it survives app restarts.
                    AppSettings.setRepeatMode(next)
                    // Nothing else to do here: PlaybackService watches the
                    // repeat mode itself and takes AutoPlay's tracks out of
                    // the queue for the duration of repeat-all — and, unlike
                    // this screen, is still around to put them back when the
                    // loop ends.
                    it.repeatMode = next
                }
            },
            onToggleAutoplay = {
                // PlaybackService owns the setting and queue extension so
                // this path and the notification use exactly one loader.
                controller?.toggleAutoplay()
            },
            onJumpTo = { index ->
                controller?.let { c ->
                    QueueCoordinator.jumpToQueueItem(c, index, player.queue)
                }
            },
            // Removed with an Undo under the queue.
            onRemoveFromQueue = {
                offerQueueUndo(
                    controller?.removeQueueRows(
                        QueueEdits.targetsAt(player.queue, listOf(it)),
                        player.queue,
                    ),
                    false,
                )
            },
            onMoveInQueue = { from, to -> controller?.moveMediaItem(from, to) },
            onQueueDragActiveChange = { active -> controller?.setQueueDragActive(active) },
            // The queue's search asks for both of these by name, and both are
            // the same edits the long-press menu makes — one way to add a song
            // to the queue, wherever the listener asked from.
            onAddToQueue = addToQueue,
            onPlayNext = playNext,
            // The enriched copy, not player.song — otherwise the menu
            // hides the album and artist rows even once their browse
            // ids have been resolved.
            onOpenMenu = {
                sheets.songMenu.fromPlayer = true
                sheets.songMenu.fromQueue = false
                sheets.songMenu.fromHistory = false
                sheets.songMenu.origin = null
                sheets.songMenu.song = song
            },
            // Where the three-dot button is, so the menu can hang off it
            // rather than rise from the bottom of the screen.
            onMenuAnchor = { sheets.playerMenuAnchor = it },
            onOpenAlbum = { id ->
                dismissPlayer()
                viewModel.openDetail(
                    id,
                    song.albumName ?: song.title,
                    song.artist,
                    song.thumbnailUrl,
                    BrowseType.ALBUM,
                )
            },
            // A credit with a channel id opens that channel straight away.
            // YouTube does not give one to every credited artist - on a two-artist
            // track it linked only the first, and neither the byline nor the
            // album header had the second - so the rest go by name, through a
            // lookup that opens a page only when the answer is that name
            // exactly. Otherwise nothing opens, which beats opening a stranger.
            //
            // No artwork: this track's cover isn't the artist's
            // picture, and the page fills its own in once loaded.
            onOpenArtist = { id, name ->
                dismissPlayer()
                if (id != null) {
                    viewModel.openDetail(
                        id,
                        name,
                        context.getString(R.string.artist),
                        null,
                        BrowseType.ARTIST,
                    )
                } else {
                    scope.launch {
                        val found = YtMusicRepository.findArtistPageId(name).getOrNull()
                        if (found != null) {
                            viewModel.openDetail(
                                found,
                                name,
                                context.getString(R.string.artist),
                                null,
                                BrowseType.ARTIST,
                            )
                        } else {
                            Toast.makeText(
                                context,
                                context.getString(R.string.couldnt_find, name),
                                Toast.LENGTH_SHORT,
                            ).show()
                        }
                    }
                }
            },
            onOpenPlaybackSource = openSource@{
                val sourceType = displayedSong.playbackSourceType ?: PlaybackSourceType.QUEUE
                val sourceTitle = displayedSong.playbackSource
                    ?: displayedSong.albumName
                    ?: queueLabel
                val sourceId = displayedSong.playbackSourceId

                // A context link is navigation, not another page stacked over
                // Now Playing. Clear the current route before restoring it.
                dismissPlayer()
                viewModel.clearDetail()
                nav.showSettings = false
                nav.showAccountScrobbling = false
                nav.showSources = false
                nav.showListenTogether = false
                nav.showEqualizer = false
                nav.showReplay = false
                nav.settingsSubScreen = null
                sheets.showHistory = false
                sheets.showFlow = false
                sheets.showDiscord = false
                sheets.showSpotify = false
                sheets.libraryShowAll = null

                when (sourceType) {
                    PlaybackSourceType.BROWSE -> {
                        val id = sourceId ?: return@openSource
                        viewModel.closeMoodGenre()
                        viewModel.openDetail(id, sourceTitle)
                    }
                    PlaybackSourceType.HOME -> {
                        viewModel.closeMoodGenre()
                        nav.selectedTab = TAB_HOME
                    }
                    PlaybackSourceType.SEARCH -> {
                        viewModel.closeMoodGenre()
                        nav.selectedTab = TAB_SEARCH
                    }
                    PlaybackSourceType.HISTORY -> sheets.showHistory = true
                    PlaybackSourceType.REPLAY -> {
                        nav.replayLandingPage = ReplayStoryPage.INTRO
                        nav.showReplay = true
                    }
                    PlaybackSourceType.EXPLORE -> if (sourceId == com.music.bitchord.data.flow.FlowRules.FLOW_BROWSE_ID) {
                        sheets.showFlow = true
                    } else {
                        nav.showGenres = true
                    }
                    PlaybackSourceType.SHARED_LINK -> {
                        val id = sourceId ?: return@openSource
                        context.startActivity(
                            Intent(
                                Intent.ACTION_VIEW,
                                Uri.parse("https://music.youtube.com/watch?v=$id"),
                            ),
                        )
                    }
                    // Handled inside NowPlayingScreen by opening its queue.
                    PlaybackSourceType.QUEUE -> Unit
                }
            },
            lyrics = lyrics,
            lyricsSource = lyricsSource,
            lyricsProviderStates = lyricsProviderStates,
            onSelectLyricsProvider = viewModel::selectLyricsProvider,
            lyricsUnavailable = lyricsChecked && lyrics.isNullOrEmpty(),
            lyricsOffsetOpen = sheets.showLyricsOffset,
            onDismissLyricsOffset = { sheets.showLyricsOffset = false },
            automixPanelOpen = sheets.automixPanelOpen,
            onAutomixPanelOpenChange = { sheets.automixPanelOpen = it },
            onOpenSing = { sheets.showSing = true },
            singActive = AppSettings.singLevel.collectAsStateWithLifecycle().value > 0.001f,
            spatialAudioOn = AppSettings.spatialAudio.collectAsStateWithLifecycle().value,
            onToggleSpatial = { AppSettings.setSpatialAudio(!AppSettings.spatialAudio.value) },
            onListenTogether = {
                // The player is a sheet over the page, so it has to come down
                // for the page to be read at all.
                dismissPlayer()
                nav.showSettings = true
                nav.showListenTogether = true
            },
            onClearQueue = {
                // Keep what's playing and context/autoplay; drop user-queued
                // tracks, with an Undo under the queue.
                offerQueueUndo(controller?.clearUserQueueRows(player.queue), true)
            },
        )
        }
    }

    AppRootBox {
        // State that only this lambda reads is collected and remembered here,
        // not in BitChordApp's own body: declared out there, each one is one
        // more value the lambda captures, and dex can only call a constructor
        // 254 arguments wide (see tools/check_constructor_widths.py). The same
        // composition, so the same lifetime — this box never leaves it.
        val hazeState = remember { HazeState() }
        // Recording the backdrop layer costs a draw pass, so it only runs when a
        // liquid-glass surface (the nav bar or artwork-page back button) can sample it.
        // [isGlassAllowed] also rules out low-RAM devices. Without that term the
        // nav bar asked for glass and the per-surface gate refused it, so the
        // expensive part — recording the whole backdrop into a layer every frame —
        // ran anyway on the hardware least able to afford it.
        val glassActive = LocalLiquidGlassEnabled.current && isGlassAllowed()
        // What folds [GlassNavBar] between its expanded and inline shapes. Held here
        // rather than inside the bar because the page's scroll is what drives it,
        // and the page is a sibling of the bar rather than a child.
        val navBarScroll = rememberFloatingTabBarScrollConnection()
        // Home's "Sign in to YouTube" banner, once the user has dismissed it.
        val signInBannerDismissedState = rememberSaveable { mutableStateOf(false) }
        var signInBannerDismissed by signInBannerDismissedState
        // Podcast show page: newest-first vs oldest-first episode sort.
        val podcastSortNewestState = rememberSaveable { mutableStateOf(true) }
        var podcastSortNewest by podcastSortNewestState
        // Set each time the search tab is tapped, which SearchScreen uses as a
        // signal to focus the input field.
        val searchFocusRequestedState = remember { mutableStateOf(false) }
        var searchFocusRequested by searchFocusRequestedState
        val searchFieldFocus = remember { FocusRequester() }
        val flowListState = rememberLazyListState()
        val exploreListState = rememberLazyListState()
        val quickPicksListState = rememberLazyListState()
        val continueListeningListState = rememberLazyListState()
        val historyListState = rememberLazyListState()
        val libraryShowAllGridState = rememberLazyGridState()
        // Pull-to-refresh: the drag lives with the feed, but the indicator is the
        // line under the top bar, so the state has to be visible to both.
        val homePull = rememberPullToRefreshState()
        val explorePull = rememberPullToRefreshState()
        val podcastPull = rememberPullToRefreshState()
        val libraryPull = rememberPullToRefreshState()
        // The Library's segment — Playlists, the device's own, Artists, Albums.
        //
        // Held here because the Library page leaves composition entirely when a
        // playlist is opened over it, and `rememberSaveable` does not outlive
        // that: coming back from a playlist found the page on Playlists again,
        // whatever segment it had been left on.
        val librarySegmentState = rememberSaveable { mutableStateOf(LibrarySegment.Playlists) }
        var librarySegment by librarySegmentState
        // "Reduce dynamic blur" keeps the glass bar's *shape* — the folding
        // now-playing-and-tabs component is a layout, not an effect, and dropping
        // back to the two stacked bars would be answering a question about material
        // with a different screen. What it drops is the sampling: the surfaces fill
        // solid (see [Modifier.liquidGlass]) and the whole-page layer recording
        // below goes with them, which is the part that costs a draw pass.
        val reduceDynamicBlur by AppSettings.reduceDynamicBlur.collectAsStateWithLifecycle()
        val foldingNavBar by AppSettings.foldingNavBar.collectAsStateWithLifecycle()
        val partyServerStatus by ListenTogether.serverConnectionState.collectAsStateWithLifecycle()
        val audiobooksState = viewModel.audiobooks.collectAsStateWithLifecycle()
        val audiobooks by audiobooksState
        // Not keyed on the browse id and not remembered here: each page's choice
        // lives in AppSettings keyed by that page — Spotify-style, one playlist's
        // order never imposes itself on another, and every page keeps its own
        // across visits.
        val detailSongSorts by AppSettings.detailSongSorts.collectAsStateWithLifecycle()
        // Which tracks are being held on YouTube's own upload, so the player's menu
        // offers the way back out of a revert rather than the revert again.
        val pinnedToOriginal by OriginalVersion.pinned.collectAsStateWithLifecycle()
        val qualityUpgradesInFlight by NerdStats.racingLossless.collectAsStateWithLifecycle()
        val refreshingState = viewModel.refreshing.collectAsStateWithLifecycle()
        val refreshing by refreshingState

        val clipboard = LocalClipboardManager.current

        val useFoldingNav = foldingNavBar && glassActive

        val glassSamplesBackdrop = glassActive && !reduceDynamicBlur

        val activeDock = playerDock.takeIf { !reducePlayerMotion }

        // The Flow and Replay cards ride at the head of the page: in the quick
        // picks row when the feed has one, in a row of their own when it does not.
        // They are never a shelf of their own — a shelf at the top of Home is a
        // full-width hero, which is the old huge Flow.
        val homeFlowLeading: ShelfItem? = flowTile

        // Local Music has no artwork to wash the top inset in, so it renders with
        // the ordinary bounded status bar rather than the artwork gradient used by
        // album/artist/playlist pages. Downloads is the same page, and the tab row
        // it now carries sits directly under the bar, so it needs that same plain
        // treatment rather than a release-style colour wash over its tabs.
        //
        // A downloaded playlist's page is under `local:` too and is none of that: it
        // has a cover and a track list, so it takes the bar every other release page
        // takes. Hence the folder question rather than the prefix.
        val isLocalDetail = detail?.browseId.isDeviceFolder()

        val songSort = detail?.browseId?.let { detailSongSorts[it] } ?: SongSort.DEFAULT

        val currentPull = when (currentFeed) {
            MainViewModel.Feed.HOME -> homePull
            MainViewModel.Feed.EXPLORE -> explorePull
            MainViewModel.Feed.LIBRARY -> libraryPull
            MainViewModel.Feed.PODCASTS -> podcastPull
            null -> null
        }



        val tabs = visibleTabDefs.map { it.second }

        val selectedTabIndex = visibleTabDefs.indexOfFirst { it.first == nav.selectedTab }.coerceAtLeast(0)

        // Which page is on screen, as one name. The root's page switcher
        // shows this, and the back handlers below that belong to a page ask
        // it rather than their own flag: a page's flag stays set while
        // another page is open over it, and back must close the one on top.
        val pageKey = rootPageKey(nav, sheets, podcastUi.showContinueListening, detail, detailStackIds.size)

        // A pushed album/artist/playlist page replaces the tab content but
        // leaves the tab bar and mini player in place.
        // Replay's three layers unwind in the order they were opened. Ahead of
        // every other handler because they are drawn over everything else.
        BackHandler(enabled = nav.showReplayShare) { nav.showReplayShare = false }
        BackHandler(enabled = nav.replayStory != null && !nav.showReplayShare) { nav.replayStory = null }
        BackHandler(
            enabled = pageKey == "replay" && nav.replayStory == null && !nav.showReplayShare,
        ) {
            if (nav.settingsSubScreen == "replay") {
                // Dismiss Replay overlay and return to SettingsSheet beneath.
                nav.showReplay = false
                nav.settingsSubScreen = null
            } else {
                nav.showReplay = false
            }
        }
        BackHandler(enabled = detail != null && pageKey == detail.browseId) { viewModel.closeDetail() }
        BackHandler(enabled = selectedMoodGenreState.value != null && detail == null && !nav.showSettings && !nav.showReplay) {
            viewModel.closeMoodGenre()
        }
        BackHandler(enabled = sheets.showDiscord) {
            sheets.showDiscord = false
        }
        BackHandler(enabled = pageKey == "spotify") {
            sheets.showSpotify = false
        }
        BackHandler(enabled = pageKey == "account_scrobbling") {
            nav.showAccountScrobbling = false
            if (nav.settingsSubScreen == "account_scrobbling") nav.settingsSubScreen = null
        }
        BackHandler(enabled = nav.showSources) {
            nav.showSources = false
            if (nav.settingsSubScreen == "sources") nav.settingsSubScreen = null
        }
        BackHandler(enabled = nav.showListenTogetherMembers) {
            nav.showListenTogetherMembers = false
        }
        BackHandler(enabled = nav.showListenTogether) {
            nav.showListenTogether = false
            if (nav.settingsSubScreen == "listen_together") nav.settingsSubScreen = null
        }
        BackHandler(enabled = nav.showEqualizer) {
            nav.showEqualizer = false
            if (nav.settingsSubScreen == "equalizer") nav.settingsSubScreen = null
        }
        // One back step out of Settings, or out of any tab but Home, lands on
        // Home rather than exiting — only Home itself hands back to the system,
        // which is what actually closes/minimizes the app.
        BackHandler(enabled = pageKey == "audiobook") {
            sheets.openAudiobook = null
        }
        BackHandler(enabled = pageKey == "audiobooks") {
            nav.showAudiobooks = false
        }
        BackHandler(enabled = pageKey == "itunespodcast") {
            nav.itunesPodcastId = null
        }
        // Not while a detail page is open over Genres: that page's own back
        // closes first, as with the Library grid below.
        BackHandler(enabled = pageKey == "genres") {
            if (selectedMoodGenreState.value != null) viewModel.closeMoodGenre() else nav.showGenres = false
        }
        BackHandler(enabled = pageKey == "settings") {
            // Back closes the open category first, then Settings; it does not
            // throw away both at once.
            if (nav.settingsCategory != null) {
                nav.settingsCategory = null
            } else {
                nav.closeSettings(sheets)
                // Only when Settings was the whole of what was on screen.
                // Opened over Replay, a release page, History or any other
                // page, closing it reveals that again rather than throwing
                // both away.
                if (rootPageKey(nav, sheets, podcastUi.showContinueListening, detail, detailStackIds.size).startsWith(TAB_KEY)) {
                    nav.selectedTab = TAB_HOME
                }
            }
        }
        BackHandler(
            enabled = detail == null && !nav.showSettings && !nav.showAccountScrobbling && !sheets.showSpotify &&
                !nav.showSources && !nav.showListenTogether && !nav.showEqualizer && !nav.showReplay && selectedMoodGenreState.value == null &&
                !sheets.showDiscord && !sheets.showHistory && !sheets.showFlow && !sheets.showQuickPicks && !nav.showGenres &&
                !nav.showAudiobooks && sheets.openAudiobook == null && nav.itunesPodcastId == null &&
                nav.selectedTab != TAB_HOME,
        ) {
            nav.selectedTab = TAB_HOME
        }
        BackHandler(enabled = sheets.showUpdateDialog) { sheets.showUpdateDialog = false }
        BackHandler(enabled = sheets.showListenBrainzLogin) { sheets.showListenBrainzLogin = false }
        BackHandler(enabled = sheets.discordDialog != null) { sheets.discordDialog = null }
        BackHandler(enabled = sheets.editingSource != null) { sheets.editingSource = null }
        BackHandler(enabled = sheets.editingPartyServer) { sheets.editingPartyServer = false }
        // These pages can have Settings opened over them, and they are
        // registered after its handler, so each one answers back only while
        // it is the page on screen: otherwise back closed the page hidden
        // under Settings and left Settings up.
        BackHandler(enabled = pageKey == "history") { sheets.showHistory = false }
        BackHandler(enabled = pageKey == "flow") { sheets.showFlow = false }
        BackHandler(enabled = pageKey == "quick_picks") { sheets.showQuickPicks = false }
        BackHandler(enabled = pageKey == "continue_listening") { podcastUi.showContinueListening = false }
        // Disabled while a detail page is open over the grid: that one's own
        // BackHandler below has to close first, or back would skip past it
        // straight to Library. See [onLibraryItemClick].
        BackHandler(enabled = pageKey == "library_show_all") { sheets.libraryShowAll = null }
        BackHandler(enabled = sheets.detailActiveShelf != null && pageKey == detail?.browseId) {
            sheets.detailActiveShelf = null
        }

        // The Classipod shell replaces tabs, bars and player sheets wholesale:
        // same viewModel, same controller, same stores — only the chrome
        // differs. Switching back lives in both shells' settings.
        val appUi by com.music.bitchord.data.settings.AppSettings.appUi.collectAsStateWithLifecycle()
        // ---- The track menu ----
        // One body for all three faces of the track menu: the sheet a row's
        // ⋮ opens, the popup a held row lifts into, and the glass menu the
        // player's three-dot opens. It lives out here, above the shells,
        // because the player's menu is drawn in the player sheet's own
        // window — a different scope from the one it is written in.
        val songMenuBody: @Composable (Song, SongActionsPresentation) -> Unit = { song, presentation ->
            // Set by whoever opened it — see [RootSheets.SongMenu.fromPlayer]. It cannot be
            // read off the player's own visibility any more, because on a
            // tablet the player is visible whatever the menu was opened from.
            val fromPlayer = sheets.songMenu.fromPlayer
            // A held queue row is drawn in the player but is about its own
            // song: the rows about the track playing now don't apply to it.
            val playerOnly = fromPlayer && !sheets.songMenu.fromQueue
            // The audio-effects row in the player's menu reports the engine's
            // power state, and recomposes when the sheet toggles it.
            val jamesDspSettings by
                com.music.bitchord.dsp.JamesDspPrefs.settings.collectAsStateWithLifecycle()
            // Whether the record says this track's file is on the device: the
            // menu answers to its own track's save, not to every save.
            val onDisk by remember(song.videoId) {
                derivedStateOf { song.videoId in savedDownloadsState.value }
            }
            val share: () -> Unit = {
                val sendIntent = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, com.music.bitchord.data.spotify.SpotifyHomeSource.shareUrl(song.videoId))
                }
                context.startActivity(Intent.createChooser(sendIntent, song.title))
                sheets.songMenu.song = null
            }
            // Navigating has to take the player down with the sheet, or the
            // page it opens lands behind a still-covering player.
            // The track's cover stands in for an album's, but never for an
            // artist's picture — that page loads its own.
            val openPage: (String, String, String, BrowseType) -> Unit = { id, title, sub, type ->
                sheets.songMenu.song = null
                dismissPlayer()
                val art = song.thumbnailUrl.takeUnless { type == BrowseType.ARTIST }
                viewModel.openDetail(id, title, sub, art, type)
            }
            // Video vs audio, moved here from the player's own controls: it is
            // the same kind of choice as Revert to original / Upgrade
            // quality just above it — which recording is playing — so it now
            // sits in the same list rather than as a control of its own.
            //
            // Mirrors what the pill used to compute, keyed to this sheet's
            // own [song] rather than a `nowPlaying` lambda parameter: an
            // in-flight optimistic swap is still read off [optimisticVersionSong]
            // so a menu opened mid-switch describes the version actually
            // becoming current, not the one about to be left.
            val versionEffectiveSong = versions.optimisticVersionSong?.takeIf {
                it.videoId == versions.convertedAudioId || it.videoId == versions.convertedVideoId || it.videoId == versions.keepVideoId ||
                    it.videoId == YtMusicRepository.cachedAudioVersion(song.videoId)?.videoId ||
                    it.videoId == YtMusicRepository.cachedVideoVersion(song.videoId)?.videoId
            } ?: song
            fun versionAlignmentPending(targetId: String): Boolean =
                AppSettings.smartVersionAlignment.value &&
                    VersionAudioAligner.getCachedOffsetMs(song.videoId, targetId) == null
            val menuIsAudioVersion = if (versions.optimisticVersionSong != null) {
                !versions.optimisticVersionSong!!.isVideo
            } else {
                !song.isVideo && versions.convertedVideoId != song.videoId
            }
            val onToggleVersion: (() -> Unit)? = if (fromPlayer &&
                versions.hasAlternateVersion &&
                !versions.switchingAudioVersion &&
                controller?.currentMediaItem?.mediaId == song.videoId
            ) {
                {
                    sheets.songMenu.song = null
                    val c = controller
                    val original = versions.convertedFromVideo
                    val originalAudio = versions.convertedFromAudio
                    when {
                        c == null -> Unit
                        original != null && (
                            versions.convertedAudioId == song.videoId ||
                                versions.convertedAudioId == versionEffectiveSong.videoId ||
                                versions.convertedAudioId == versions.optimisticVersionSong?.videoId
                            ) -> {
                            versions.keepVideoId = original.videoId
                            versions.convertedFromVideo = null
                            versions.convertedAudioId = null
                            if (!versionAlignmentPending(original.videoId)) versions.optimisticVersionSong = original
                            c.swapToVersion(original)
                        }
                        originalAudio != null && (
                            versions.convertedVideoId == song.videoId ||
                                versions.convertedVideoId == versionEffectiveSong.videoId ||
                                versions.convertedVideoId == versions.optimisticVersionSong?.videoId
                            ) -> {
                            versions.convertedFromAudio = null
                            versions.convertedVideoId = null
                            if (!versionAlignmentPending(originalAudio.videoId)) versions.optimisticVersionSong = originalAudio
                            c.swapToVersion(originalAudio)
                        }
                        versionEffectiveSong.isVideo || song.isVideo -> {
                            val cached = YtMusicRepository.cachedAudioVersion(song.videoId)
                                ?: YtMusicRepository.cachedAudioVersion(versionEffectiveSong.videoId)
                            if (cached != null && cached.videoId != song.videoId &&
                                !versionAlignmentPending(cached.videoId)
                            ) {
                                versions.optimisticVersionSong = cached.copy(
                                    queueTier = song.queueTier,
                                    queueEntryId = song.queueEntryId,
                                    radioName = song.radioName,
                                    playbackSource = song.playbackSource,
                                    playbackSourceType = song.playbackSourceType,
                                    playbackSourceId = song.playbackSourceId,
                                )
                            }
                            // The choice sticks: asking for a track's audio is
                            // asking for audio, so the music videos that follow
                            // it open as their songs rather than re-upgrading
                            // one at a time. The setting is the same switch the
                            // playback settings row drives.
                            AppSettings.setPreferMusicOnly(true)
                            scope.launch { switchToMusicOnly(song, pauseWhileResolving = false) }
                        }
                        else -> {
                            val cached = YtMusicRepository.cachedVideoVersion(song.videoId)
                                ?: YtMusicRepository.cachedVideoVersion(versionEffectiveSong.videoId)
                            if (cached != null && cached.videoId != song.videoId &&
                                !versionAlignmentPending(cached.videoId)
                            ) {
                                versions.optimisticVersionSong = cached.copy(
                                    queueTier = song.queueTier,
                                    queueEntryId = song.queueEntryId,
                                    radioName = song.radioName,
                                    playbackSource = song.playbackSource,
                                    playbackSourceType = song.playbackSourceType,
                                    playbackSourceId = song.playbackSourceId,
                                )
                            }
                            // The inverse: asking for the video is asking to
                            // watch, and the rows that follow it follow suit.
                            AppSettings.setPreferMusicOnly(false)
                            scope.launch { switchToVideo(song, pauseWhileResolving = false) }
                        }
                    }
                }
            } else {
                null
            }
            // The library toggle needs tokens only YouTube can mint, and the
            // rating it comes back with is more authoritative than anything
            // the library feed knew — so the menu asks as it opens.
            //
            // A row from Apple or Spotify has no YouTube id of its own, so
            // the menu resolves the recording behind it first. That is what
            // makes the heart show the rating the recording already has
            // instead of an empty one until the first tap pays for the lookup.
            LaunchedEffect(song.videoId) {
                if (com.music.bitchord.data.RatingTarget.isRowId(song.videoId)) {
                    viewModel.prepareRatingTarget(song)
                } else {
                    viewModel.loadSongMenu(song.videoId)
                }
            }
            // "Remove from this playlist" is only a sentence on a playlist
            // page the account can actually edit, and only for a row that
            // carries the per-entry id a removal is expressed in.
            val editable = viewModel.editablePlaylist(detail?.browseId)
                ?.takeIf { !fromPlayer && song.setVideoId != null }
            // The folder this page is, when it is one. A track on a folder's
            // page can be taken back out of it; a track anywhere else cannot.
            val openLocal = detail?.browseId
                ?.let { com.music.bitchord.data.spotify.LocalPlaylistStore.getPlaylist(it) }
                ?.takeIf { !fromPlayer }
            val openFolder = openLocal?.takeIf { it.isFolder }
            // A playlist imported onto this device (signed out, or one YouTube
            // refused to create) is the listener's to edit as well, account or
            // not — its rows come out of the local store, not YouTube.
            val openImported = openLocal?.takeIf { !it.isFolder && it.browseId == detail?.browseId }
            // Asked of the cache's index off the main thread as the menu opens,
            // so "Remove from cache" is only offered for a track it holds.
            // Re-asked when the cache changes, which is what drops the row
            // once the track has gone. One lookup per menu, never per row.
            val cacheVersion by AudioCache.contentsChanged.collectAsStateWithLifecycle()
            val inCache by produceState(false, song.videoId, cacheVersion) {
                value = song.localUri == null &&
                    withContext(Dispatchers.IO) { AudioCache.holds(song.videoId) }
            }
            // A History row carries YouTube's own "remove from history" token,
            // and only a menu opened there may spend it.
            val historyToken = song.feedbackToken?.takeIf { sheets.songMenu.fromHistory && !fromPlayer }
            // The listener's own catalogue of unreleased tracks: which of these
            // rows are already kept, so the menu can offer to take one back
            // out rather than to keep it twice.
            val unreleasedCatalogue by com.music.bitchord.data.unreleased.UnreleasedCatalogueStore.entries
                .collectAsStateWithLifecycle()
            SongActionsSheet(
                song = song,
                presentation = presentation,
                signedIn = signedInState.value,
                likeStatus = likeStatusesState.value[song.videoId] ?: LikeStatus.INDIFFERENT,
                onPlayNext = { playNext(song); sheets.songMenu.song = null },
                onAddToQueue = { addToQueue(song); sheets.songMenu.song = null },
                onStartRadio = { startRadio(song); sheets.songMenu.song = null },
                // Stays open: the row it replaces itself with is the
                // progress, and closing the sheet would hide the only
                // answer to "did that work?".
                // From the Cached songs folder, the cache's own copy is the
                // download — the same as the folder's Download all.
                onDownload = {
                    if (!fromPlayer && detail?.browseId == CACHE_FOLDER_BROWSE_ID) {
                        downloadFromCache(listOf(song))
                    } else {
                        downloadSong(song)
                    }
                },
                // The other direction: a device file going up to the
                // server. Closed first, unlike a download — progress and
                // the summary notice live outside the sheet.
                onUploadToWebDav =
                    if (com.music.bitchord.data.webdav.WebDavConfig.isConfigured(webdavUrlState.value) &&
                        com.music.bitchord.data.webdav.WebDavUploads.isUploadable(song)
                    ) {
                        {
                            sheets.songMenu.song = null
                            uploadToWebDav(listOf(song))
                        }
                    } else {
                        null
                    },
                // The sheet stays up for a rating: it shows the new state
                // in place, and people often thumb a song and then queue it.
                onToggleLike = { viewModel.toggleLike(song) },
                onToggleDislike = {
                    val previousStatus = viewModel.toggleDislike(song)
                    if (
                        previousStatus != null &&
                        shouldSkipAfterDislike(
                            previousStatus = previousStatus,
                            targetVideoId = song.videoId,
                            currentVideoId = player.song?.videoId,
                        )
                    ) {
                        controller?.seekToNextMediaItem()
                    }
                },
                onAddToPlaylist = {
                    sheets.songMenu.song = null
                    viewModel.loadPlaylists()
                    sheets.playlistPick.songs = listOf(song)
                    sheets.playlistPick.title = null
                    sheets.playlistPick.artwork = null
                },
                onRemoveFromPlaylist = editable?.let {
                    {
                        sheets.songMenu.song = null
                        viewModel.removeFromPlaylist(it.browseId, song)
                    }
                } ?: openImported?.let { imported ->
                    {
                        sheets.songMenu.song = null
                        com.music.bitchord.data.spotify.LocalPlaylistStore.removeSong(imported.browseId, song)
                        viewModel.reloadLocalDetail(imported.browseId)
                    }
                },
                onRemoveFromCache = if (inCache) {
                    {
                        sheets.songMenu.song = null
                        removeFromCache(song)
                    }
                } else {
                    null
                },
                // The list is left alone until YouTube confirms; a refusal
                // says so and changes nothing — see [MainViewModel.removeFromHistory].
                onRemoveFromHistory = historyToken?.let { token ->
                    {
                        sheets.songMenu.song = null
                        viewModel.removeFromHistory(token) {
                            Toast.makeText(context, R.string.remove_from_history_failed, Toast.LENGTH_SHORT).show()
                        }
                    }
                },
                // The folders are the listener's own, so these are offered
                // whether or not anyone is signed in — a folder is the answer
                // when there is no account to have a playlist on.
                onAddToFolder = {
                    sheets.songMenu.song = null
                    sheets.folderTarget = song
                },
                onRemoveFromFolder = openFolder?.let { folder ->
                    {
                        sheets.songMenu.song = null
                        com.music.bitchord.data.spotify.LocalPlaylistStore.removeFromFolder(folder.id, song)
                        viewModel.reloadLocalDetail(folder.browseId)
                    }
                },
                // The unreleased catalogue: the listener's own list of tracker
                // rows worth keeping. Offered for a track that came from a
                // tracker, signed in or not — it lives on the device.
                onSaveUnreleased = if (
                    song.playbackSource == com.music.bitchord.data.unreleased.UNRELEASED_PLAYBACK_SOURCE
                ) {
                    {
                        sheets.songMenu.song = null
                        val saved = com.music.bitchord.data.unreleased.UnreleasedCatalogueStore.toggle(song)
                        Toast.makeText(
                            context,
                            context.getString(
                                if (saved) R.string.unreleased_saved else R.string.unreleased_removed,
                            ),
                            Toast.LENGTH_SHORT,
                        ).show()
                    }
                } else {
                    null
                },
                unreleasedSaved = unreleasedCatalogue.any { it.id == song.videoId },
                onOpenAlbum = { id ->
                    openPage(
                        id,
                        song.albumName ?: song.title,
                        song.artist,
                        BrowseType.ALBUM,
                    )
                },
                onOpenArtist = { id ->
                    openPage(id, song.artist, context.getString(R.string.artist), BrowseType.ARTIST)
                },
                // Only the player's copy of a track is ever missing these
                // and backfilling — a row opened from a list already has
                // whatever ids it's ever going to have.
                resolvingLinks = playerOnly && sheets.linksLoading,
                showSleepTimer = playerOnly,
                // Offered for a playing track that something other than
                // YouTube is actually serving — a module's copy, or an
                // upgrade that won the race.
                //
                // The old condition was the mirror of that: "not known to be
                // YouTube's own", which is true of every track nobody had
                // looked at yet as well — a video row, a track whose source
                // was never resolved, a track the app had swapped for a
                // catalogue copy without the listener asking. The menu read
                // that as "there is an undo here" and offered "Revert to
                // original" for a track that had never been changed, which is
                // what it said on a video that had not upgraded.
                onRollbackToOriginal = if (playerOnly &&
                    song.hasYouTubeOriginal() &&
                    // Nothing to revert *from*: the listener is hearing a
                    // file they saved, not a stream anything chose.
                    song.localUri == null &&
                    // Already there, and the menu says so with the row
                    // below instead.
                    song.videoId !in pinnedToOriginal &&
                    // And something else is serving it, which is the whole
                    // of what there is to revert to.
                    playingASubstitute(song.videoId, controller) &&
                    controller?.currentMediaItem?.mediaId == song.videoId
                ) {
                    {
                        controller?.revertToOriginal()
                        sheets.songMenu.song = null
                    }
                } else {
                    null
                },
                // The way back, and for a pinned track the only one: it is
                // held off the automatic search on purpose, so nothing but
                // this will ever offer it a better copy again. Also shown
                // for a track whose upgrade failed and was reverted, which
                // is likewise sitting on YouTube's own stream with nothing
                // due to look at it again — [QualityUpgrade.refuseUpgrades]
                // takes a broken track off the automatic path for the rest
                // of the session, and `askByHand` is what clears that.
                onUpgradeQuality = if (playerOnly &&
                    // A video is never upgraded — the quality search refuses
                    // a video outright, so the row would be a button that
                    // does nothing. Its way to the audio copy is the version
                    // row below.
                    !song.isVideo &&
                    controller?.currentMediaItem?.mediaId == song.videoId &&
                    (
                        song.videoId in pinnedToOriginal ||
                            playingYouTubesOwn(song.videoId, controller) ||
                            // Nothing is known to be serving this track other
                            // than YouTube, and nothing is known to be serving
                            // it at all: either way there is no revert to
                            // offer, and a manual bump is the action that
                            // still makes sense.
                            !playingASubstitute(song.videoId, controller) ||
                            // A finished download sits on the disk; offer the
                            // same manual bump to a better copy that a stream
                            // gets, even though Wi-Fi auto-upgrades run in the
                            // background.
                            //
                            // Asked of the download record rather than of
                            // `song.localUri`: the player carries the uri only
                            // when the item was built from a row that knew
                            // about the file, and a track opened from the
                            // player — or one that was queued before the
                            // download finished — arrives without it. The
                            // record is what says the file is on the device,
                            // and it is pruned when the file goes away.
                            song.localUri != null || onDisk
                        )
                ) {
                    {
                        sheets.songMenu.song = null
                        val c = controller
                        scope.launch {
                            // The answer is said out loud. A button that
                            // finds nothing and says nothing is the same as a
                            // button that is broken, and it was read as one.
                            val outcome = runCatching { c?.upgradeQuality() }
                                .getOrNull() ?: UpgradeOutcome.STARTED
                            val message = when (outcome) {
                                UpgradeOutcome.STARTED -> context.getString(R.string.upgrade_quality_started)
                                UpgradeOutcome.OFFLINE -> context.getString(R.string.upgrade_quality_offline)
                                UpgradeOutcome.COOLDOWN -> context.getString(R.string.upgrade_quality_cooldown)
                            }
                            Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
                        }
                    }
                } else {
                    null
                },
                upgradeQualityInProgress = playerOnly && song.videoId in qualityUpgradesInFlight,
                onToggleAudioVersion = onToggleVersion,
                isAudioVersion = menuIsAudioVersion,
                // Hidden outright when there's no id behind this row to build
                // a link from — SongActionsSheet already drops it for a local
                // file via `isOffline`, this catches the rest. A `spotify:`
                // row shares its Spotify track link (see shareUrl).
                onShare = share.takeIf { song.videoId.isNotBlank() },
                onSaveArtwork = {
                    sheets.songMenu.song = null
                    scope.launch {
                        com.music.bitchord.data.artwork.ArtworkDownload.save(context, song).fold(
                            onSuccess = { name ->
                                Toast.makeText(
                                    context,
                                    context.getString(R.string.cover_saved, name),
                                    Toast.LENGTH_SHORT,
                                ).show()
                            },
                            onFailure = {
                                Toast.makeText(
                                    context,
                                    context.getString(R.string.cover_save_failed),
                                    Toast.LENGTH_SHORT,
                                ).show()
                            },
                        )
                    }
                },
                onCopyLog = if (playerOnly) {
                    {
                        sheets.songMenu.song = null
                        scope.launch {
                            val text = TrackLog.forTrack(
                                song,
                                NerdStats.current.value,
                                AppSettings.smartAnalysis.value,
                            )
                            // The performance numbers go with it. A log of
                            // what the app *did* says nothing about what it
                            // *cost*, and the question a listener is usually
                            // asking — which of these lines is eating the
                            // battery — needs both. The report is a few
                            // dozen lines, and it is the difference between a
                            // log and an answer.
                            val full = text + "\n" +
                                com.music.bitchord.perf.PerfMonitor.report(context) + "\n"
                            clipboard.setText(AnnotatedString(full))
                            // The line count, not just "copied": it is the
                            // one thing the system's own paste confirmation
                            // doesn't say, and an empty log is a real
                            // outcome worth seeing rather than a silent one.
                            Toast.makeText(
                                context,
                                context.resources.getQuantityString(
                                    R.plurals.log_copied_line_count,
                                    full.lineSequence().count(),
                                    full.lineSequence().count(),
                                ),
                                Toast.LENGTH_SHORT,
                            ).show()
                        }
                    }
                } else {
                    null
                },
                onLyricsOffset = if (playerOnly) {
                    {
                        sheets.songMenu.song = null
                        sheets.showLyricsOffset = true
                    }
                } else {
                    null
                },
                onOpenSing = if (playerOnly) {
                    {
                        sheets.songMenu.song = null
                        sheets.showSing = true
                    }
                } else {
                    null
                },
                onOpenReplay = if (playerOnly) {
                    {
                        sheets.songMenu.song = null
                        nav.showReplay = true
                    }
                } else {
                    null
                },
                spatialAudioOn = if (playerOnly) {
                    AppSettings.spatialAudio.collectAsStateWithLifecycle().value
                } else {
                    null
                },
                onToggleSpatialAudio = if (playerOnly) {
                    { AppSettings.setSpatialAudio(!AppSettings.spatialAudio.value) }
                } else {
                    null
                },
                onOpenListenTogether = if (playerOnly) {
                    {
                        sheets.songMenu.song = null
                        if (partyState.inParty) {
                            nav.showListenTogetherMembers = true
                        } else {
                            dismissPlayer()
                            nav.showSettings = true
                            nav.showListenTogether = true
                        }
                    }
                } else {
                    null
                },
                listenTogetherMembers = if (playerOnly && partyState.inParty) {
                    partyState.members.size
                } else {
                    null
                },
                // The Automix panel: what was measured about this track, what
                // was planned for the handoff, and the listener's own answer
                // to both, kept with the song. Player-only, and the menu goes
                // away behind it rather than over it.
                onOpenAutomix = if (fromPlayer) {
                    {
                        sheets.songMenu.song = null
                        sheets.automixPanelOpen = true
                    }
                } else {
                    null
                },
                jamesDspOn = if (playerOnly) jamesDspSettings.enabled else null,
                onOpenJamesDsp = if (playerOnly) {
                    {
                        sheets.songMenu.song = null
                        sheets.showJamesDsp = true
                    }
                } else {
                    null
                },
            )
        }
        if (appUi == com.music.bitchord.data.settings.AppUi.CLASSIPOD) {
            com.music.bitchord.ui.classipod.ClassipodHost(
                darkTheme = darkTheme,
                viewModel = viewModel,
                // The iPod shell takes the whole snapshot, as it always has.
                player = player.snapshot,
                controller = controller,
                onPlaySongs = { songs, index, source -> playFrom(songs, index, source) },
                onStartFlow = { startFlow(false) },
                onQueueSongs = addSongsToQueue,
                onPlayNext = playSongsNext,
                onDownloadSong = downloadSong,
                onOpenAccount = { nav.showAccountScrobbling = true },
                onOpenDiscord = { sheets.showDiscord = true },
                onOpenDiscordLogin = { sheets.showDiscordLogin = true },
                onOpenEqualizer = { nav.showEqualizer = true },
                onOpenLyricsSources = { sheets.showLyricsSources = true },
                onOpenTranslationLanguage = { sheets.showTranslationLanguage = true },
                onOpenAppLanguage = { sheets.showAppLanguage = true },
                onOpenReplay = { nav.showReplay = true },
                onOpenListenTogether = { nav.showListenTogether = true },
                onOpenDownloads = { sheets.showDownloadManager = true },
                queueNotice = queueNotice,
                modifier = Modifier.fillMaxSize(),
            )
        } else {

        // The pages' scroll and pull-to-refresh states, remembered out here
        // rather than in a page: a page slot leaves composition when its page
        // does, and these outlive every visit — see [PageScrollStates].
        val pageScroll = PageScrollStates(
            home = homeListState,
            explore = exploreListState,
            moodGenre = moodGenreListState,
            radio = radioListState,
            podcast = podcastListState,
            library = libraryListState,
            search = searchListState,
            quickPicks = quickPicksListState,
            continueListening = continueListeningListState,
            history = historyListState,
            flow = flowListState,
            replay = replayListState,
            libraryShowAll = libraryShowAllGridState,
            homePull = homePull,
            explorePull = explorePull,
            podcastPull = podcastPull,
            libraryPull = libraryPull,
        )
        // What the pages can do — see [PageActions].
        val pageActions = PageActions(
            playFrom = playFrom,
            playRadio = playRadio,
            startRadio = startRadio,
            startFlow = startFlow,
            playQuickPicks = playQuickPicks,
            playWithResume = playWithResume,
            playBrowsePage = playBrowsePage,
            playBrowsePageShuffled = playBrowsePageShuffled,
            playOfflineLibrary = playOfflineLibrary,
            onSongSwipe = onSongSwipe,
            openSongMenu = openSongMenu,
            openHistorySongMenu = openHistorySongMenu,
            openBrowseMenu = openBrowseMenu,
            onBrowseLongPress = onBrowseLongPress,
            onShelfLongPress = onShelfLongPress,
            playMix = playMix,
            onLibraryItemClick = onLibraryItemClick,
            isOnDevice = isOnDevice,
            shelfSong = shelfSong,
            downloadIdFor = downloadIdFor,
            showQueueNotice = showQueueNotice,
            onSearchSourceChange = onSearchSourceChange,
            setReplayPeriod = setReplayPeriod,
            // Lambdas, not `::openByName` and the like. These are local
            // functions that capture BitChordApp's locals, and a reference to
            // one equals any other reference to it whatever the two captured —
            // so a PageActions holding one could compare equal to the last
            // while what it would act on had changed, and the page would skip.
            // A lambda is compared by identity, and the compiler makes a new
            // one when what it captures changes.
            openByName = { id, name, subtitle, type, artwork -> openByName(id, name, subtitle, type, artwork) },
            smartDownloadPodcast = { anchor -> smartDownloadPodcast(anchor) },
            uploadToWebDav = { songs -> uploadToWebDav(songs) },
        )
        // Everything the page needs, as one value — see [PageInputs].
        val pageInputs = PageInputs(
            scroll = pageScroll,
            viewModel = viewModel,
            scope = scope,
            player = player,
            nav = nav,
            sheets = sheets,
            podcastUi = podcastUi,
            replay = replay,
            pageActions = pageActions,
            detailListStates = detailListStates,
            downloadedReleasesState = downloadedReleasesState,
            flowTile = flowTile,
            folderItems = folderItems,
            homeFlowLeading = homeFlowLeading,
            listPadding = listPadding,
            localPlaylistItems = localPlaylistItems,
            savedPlaylistItems = savedPlaylistItems,
            savedAlbumItems = savedAlbumItems,
            quickPicksSongsState = quickPicksSongsState,
            radioSeeds = radioSeeds,
            replayCards = replayCards,
            songSort = songSort,
            windowWidth = windowWidth,
            quickPicksLabel = quickPicksLabel,
            searchLabel = searchLabel,
            accountState = accountState,
            audiobooksState = audiobooksState,
            detailStackState = detailStackState,
            filterState = filterState,
            flowQueueState = flowQueueState,
            flowStatusState = flowStatusState,
            itunesEpisodesState = itunesEpisodesState,
            libraryReplayVisibleState = libraryReplayVisibleState,
            likeStatusesState = likeStatusesState,
            offlineActiveState = offlineActiveState,
            podcastsEnabledState = podcastsEnabledState,
            queryState = queryState,
            refreshingState = refreshingState,
            savedCollectionsState = savedCollectionsState,
            searchSourceState = searchSourceState,
            selectedMoodGenreState = selectedMoodGenreState,
            signedInState = signedInState,
            webdavUrlState = webdavUrlState,
            homeWithFlowState = homeWithFlowState,
            activeJamInviteCodeState = activeJamInviteCodeState,
            activeJamInviteServerState = activeJamInviteServerState,
            audiobookQueryState = audiobookQueryState,
            librarySegmentState = librarySegmentState,
            podcastSortNewestState = podcastSortNewestState,
            searchFocusRequestedState = searchFocusRequestedState,
            signInBannerDismissedState = signInBannerDismissedState,
        )
        // On a tablet the page and the player stand side by side rather than
        // one over the other: everything a phone stacks in a single column —
        // the feed, the frosted bars, the tab row — becomes the left half of
        // a row, and the player is the right. Off a tablet the row has the
        // one child it always had and changes nothing.
        // The player is drawn over the page in this same window, so while it
        // is up the page leaves the semantics tree: TalkBack must not walk or
        // activate the song rows and buttons the player covers.
        val pageCoveredByPlayer = showNowPlaying && playerSong != null
        // Opening the player from search would otherwise leave the field
        // focused and the keyboard up over the player.
        val pageFocusManager = LocalFocusManager.current
        val pageKeyboard = LocalSoftwareKeyboardController.current
        LaunchedEffect(pageCoveredByPlayer) {
            if (pageCoveredByPlayer) {
                pageFocusManager.clearFocus(force = true)
                pageKeyboard?.hide()
            }
        }
        // Whether the panel is all the way up over a portrait page, read from
        // the panel's own dock. Derived, as Zenith does it: the open fraction
        // moves on every frame of the panel's travel, and read straight in the
        // page's draw it invalidated the page root on each of them. The flag
        // only flips twice per open or close.
        // The same for a sheet, a menu, a dialog or a player drawer over the
        // page: they draw in this window too, and a Material sheet's own
        // window used to keep the page out of TalkBack's reach for them.
        // Derived, so the root recomposes when one comes or goes, not more.
        val rootSheets = LocalSheetHost.current
        val rootDialogs = LocalDialogHost.current
        val rootMenus = LocalMenuHost.current as? MenuHostState
        val rootDrawers = LocalDrawerHost.current
        val pageCoveredBySurface by remember(rootSheets, rootDialogs, rootMenus, rootDrawers) {
            derivedStateOf {
                rootSheets?.requests?.isNotEmpty() == true ||
                    rootDialogs?.requests?.isNotEmpty() == true ||
                    rootMenus?.request != null ||
                    rootDrawers?.isOpen == true ||
                    sheets.showDownloadManager || sheets.showSing || nav.showReplayShare ||
                    sheets.playlistPick.songs != null || sheets.creatingPlaylist ||
                    sheets.folderTarget != null || sheets.creatingFolder ||
                    sheets.reorder.playlist != null ||
                    sheets.songMenu.song != null || sheets.browseMenu.target != null ||
                    podcastUi.episodeMenu != null || sheets.showAccountSelector
            }
        }
        val pageCovered = pageCoveredByPlayer || pageCoveredBySurface
        val pageHiddenByPlayer by remember(pageCoveredByPlayer, playerDock) {
            derivedStateOf { pageCoveredByPlayer && playerDock.attached && playerDock.openFraction() >= 1f }
        }
        val pageHiddenQuery: () -> Boolean = remember(pageCoveredByPlayer, playerDock) { { pageHiddenByPlayer } }
        Row(Modifier.fillMaxSize()) {
            Box(
                Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .then(
                        if (pageCovered) Modifier.clearAndSetSemantics {} else Modifier,
                    )
                    // Semantics hide the page from TalkBack only. A hardware
                    // keyboard's Tab could still walk out of the player into
                    // the covered search field and tabs, so focus may not
                    // enter the page while the player is over it.
                    .focusProperties {
                        onEnter = { if (pageCovered) cancelFocusChange() }
                    }
                    .focusGroup()
                    // Nothing of the page under a portrait player that is fully
                    // up: the panel is opaque from edge to edge, and the page
                    // drawing on behind it — the glass bar and the blurs that
                    // sample it, a now-playing row's bars — is GPU time taken
                    // from the player on every frame for nothing anyone can
                    // see. The same test the panel's own dim skips itself on.
                    // Composition and layout carry on, so the page is current
                    // the moment the panel starts to come down and this draws
                    // again.
                    .drawWithContent {
                        if (!pageHiddenByPlayer) drawContent()
                    },
            ) {
                // Clips on the page hold still while it is hidden — see
                // [LocalPageHidden]. The flag, not the fraction, so the page
                // hears it twice per open and close rather than every frame.
                CompositionLocalProvider(LocalPageHidden provides pageHiddenQuery) {
                // [pageKey] is which page is on screen, as one name. The
                // transition runs on the difference between two of these.
                // A page change moves the content the glass samples. The
                // clock tells every glass surface to hold its capture for the
                // length of the slide rather than re-record it per frame —
                // the same trade the player sheet makes, and the same one it
                // makes well: a slide that keeps its frames beats a lens
                // that tracks what passes underneath it.
                LaunchedEffect(pageKey) {
                    GlassMotion.nav.moved()
                }
                // A tab change is the one move a flight cannot survive: neither
                // end is where it was measured, and finishing it would draw a
                // cover over a page it has nothing to do with. A push — a card
                // opening its release — is exactly what a flight *is*, so it is
                // not cancelled here. Cancelling on every page key killed each
                // flight in the frame it started, which is why nothing flew.
                LaunchedEffect(nav.selectedTab) { cancelArtworkFlight() }
                AnimatedContent(
                    targetState = pageKey,
                    // Tabs swap outright; everything else crossfades.
                    //
                    // A tab is not a place you travel to — the bar is the whole
                    // navigation and it carries its own movement — so a fade
                    // between two of them only ever reads as a stutter. And it
                    // cannot read as anything else: neither page paints a
                    // background, so a crossfade dissolves both through to the
                    // window and the switch dips through a dimmer frame in the
                    // middle. Pushing a page or raising Settings is a real
                    // change of context and keeps the fade.
                    //
                    // "Show all" swapping with the Library tab underneath it is
                    // the same case as a tab swap, not a pushed page: it's still
                    // that tab, just laid out as a grid instead of a row, sharing
                    // its background rather than painting its own — so this one
                    // pair gets the tab's no-fade swap too, in both directions, or
                    // the dip through a dim frame shows up on every hold of a
                    // card there. A card opened *from* the grid is a real page
                    // and keeps the fade, same as one opened from the row.
                    transitionSpec = {
                        val tabSwap = initialState.startsWith(TAB_KEY) && targetState.startsWith(TAB_KEY)
                        val libraryTabKey = "$TAB_KEY$TAB_LIBRARY"
                        val libraryShowAllSwap = (initialState == "library_show_all" && targetState == libraryTabKey) ||
                            (targetState == "library_show_all" && initialState == libraryTabKey)
                        when {
                            // No motion at all: the listener asked for none.
                            // "Reduce animation" read for the page transitions too: with
                            // every animation off there is no motion between pages either —
                            // the page is simply the next page.
                            reducePlayerMotion -> EnterTransition.None togetherWith ExitTransition.None
                            // A tab swap slides a little, the way a phone's
                            // own tabs do. It used to cut: the page vanished
                            // and the next one was simply there, which reads
                            // as a glitch rather than as a move — the screen
                            // under the finger never looked like it went
                            // anywhere. A fraction of the width, in the
                            // direction of the tab, is enough to carry the
                            // eye without pretending to be a different app.
                            tabSwap -> {
                                val from = initialState.removePrefix(TAB_KEY).toIntOrNull() ?: 0
                                val to = targetState.removePrefix(TAB_KEY).toIntOrNull() ?: 0
                                val forward = to >= from
                                val sign = if (forward) 1 else -1
                                (
                                    slideInHorizontally(tween(TAB_SWAP_MS)) { it / 8 * sign } +
                                        fadeIn(tween(TAB_SWAP_FADE_MS))
                                    ) togetherWith (
                                    slideOutHorizontally(tween(TAB_SWAP_MS)) { -it / 10 * sign } +
                                        fadeOut(tween(TAB_SWAP_FADE_MS))
                                    )
                            }
                            // The grid and the row are the same tab laid out
                            // two ways, and they share a background: a slide
                            // between them would say they are different
                            // places, which they are not.
                            libraryShowAllSwap -> EnterTransition.None togetherWith ExitTransition.None
                            // A page opened over another slides in from the
                            // edge, the way a pushed page does on a phone.
                            // A fade alone leaves the direction unsaid, and the
                            // page appears to have been there all along.
                            else -> (
                                slideInHorizontally(tween(PAGE_PUSH_MS)) { it / 6 } + fadeIn(tween(PAGE_FADE_MS))
                                ) togetherWith fadeOut(tween(PAGE_FADE_MS))
                        }
                    },
                    modifier = Modifier
                        .hazeSource(hazeState)
                        // The page stops above the keyboard rather than under
                        // it. The search field is the one thing in the app that
                        // opens one, and the page it opens was being drawn
                        // straight into it: the results ran off the bottom of
                        // the screen and the last of them sat under the
                        // keyboard, where the floating bars had already
                        // reserved the space they needed to cover them.
                        .imePadding()
                        .then(
                            if (glassActive) {
                                Modifier
                                    // Not under "reduce dynamic blur": nothing
                                    // samples the layer then, and recording a
                                    // whole page into one for no reader is the
                                    // cost that setting exists to remove.
                                    .then(
                                        if (glassSamplesBackdrop) {
                                            Modifier.layerBackdrop(appBackdrop)
                                        } else {
                                            Modifier
                                        },
                                    )
                                    // Every page's scroll passes through here, so
                                    // the glass bar collapses on all of them
                                    // without each one having to know about it.
                                    .nestedScroll(navBarScroll)
                            } else {
                                Modifier
                            },
                        ),
                    label = "content",
                ) { key ->
                    RootPage(key = key, inputs = pageInputs)
                }

                // The travelling sleeve, over the page and under the bars: a
                // card's cover crossing the window into the page it opened.
                // Drawn *after* the page it crosses, so it is over that page
                // rather than behind it — it used to sit at the top of RootPage
                // and every page drew over it.
                ArtworkFlightLayer()

                // The top-bar footprint is transparent on every page so the
                // shared app-level gradient is continuous; its controls float
                // as separate circles in both the glass and blur materials.
                val isDetailVisible = detail != null &&
                    (detail.type == BrowseType.ALBUM ||
                        detail.type == BrowseType.PLAYLIST ||
                        detail.type == BrowseType.ARTIST) &&
                    !isLocalDetail && pageKey == detail.browseId
                val chromePageColor = if (isDetailVisible) {
                    detailPalette.background
                } else {
                    MaterialTheme.colorScheme.background
                }
                // This is the bottom floor itself turned upside down, not a
                // separately maintained approximation. Both edges therefore
                // share the same curve, height and page-aware colour — including
                // the white theme background in light mode.
                // On an artist page the photograph and logo run up under the status
                // bar, and a fade across them would only muddy them. It comes in as
                // the page scrolls past that header, when content starts passing
                // under the bar and needs the cover.
                val artistListState = detail
                    ?.takeIf { isDetailVisible && it.type == BrowseType.ARTIST }
                    ?.let { detailListStates.forPage(it.browseId) }
                val topFadeAlpha by remember(artistListState) {
                    derivedStateOf {
                        val list = artistListState ?: return@derivedStateOf 1f
                        if (list.firstVisibleItemIndex > 0) return@derivedStateOf 1f
                        val header = list.layoutInfo.visibleItemsInfo
                            .firstOrNull { it.index == 0 }?.size?.toFloat()
                            ?: return@derivedStateOf 0f
                        ((list.firstVisibleItemScrollOffset - header * TOP_FADE_START) /
                            (header * TOP_FADE_RAMP)).coerceIn(0f, 1f)
                    }
                }
                BottomFadeScrim(
                    pageColor = chromePageColor,
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .rotate(180f)
                        .graphicsLayer { alpha = topFadeAlpha },
                )

                com.music.bitchord.ui.components.OfflineBanner(
                    visible = offlineActiveState.value,
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = com.music.bitchord.ui.components.topBarHeight()),
                )

                FrostedTopBar(
                    // The title and the back button follow [pageKey], the page
                    // actually on screen, rather than a precedence of their
                    // own: with two of them, Settings opened over History
                    // came up titled "History", and its back closed History.
                    title = when (pageKey) {
                        "spotify" -> stringResource(R.string.spotify)
                        "discord" -> "Discord"
                        "history" -> stringResource(R.string.history)
                        "flow" -> stringResource(R.string.flow)
                        "quick_picks" -> quickPicksLabel
                        "continue_listening" -> stringResource(R.string.continue_listening)
                        "library_show_all" -> sheets.libraryShowAll?.title.orEmpty()
                        "account_scrobbling" -> stringResource(R.string.account_scrobbling)
                        "sources" -> stringResource(R.string.sources)
                        "listen_together" -> stringResource(R.string.listen_together)
                        "equalizer" -> stringResource(R.string.equalizer)
                        "settings" -> nav.settingsCategory
                            ?.let { com.music.bitchord.ui.screens.SettingsCategory.fromId(it) }
                            ?.let { stringResource(it.titleRes) }
                            ?: stringResource(R.string.settings)
                        "genres" -> stringResource(R.string.explore)
                        "audiobook" -> sheets.openAudiobook?.title.orEmpty()
                        "audiobooks" -> stringResource(R.string.audiobooks)
                        "replay" -> stringResource(R.string.replay)
                        else -> when {
                        detail != null && sheets.detailActiveShelf != null -> sheets.detailActiveShelf?.title.orEmpty()
                        detail != null && pageKey == detail.browseId -> detail.title
                        selectedMoodGenreState.value != null -> selectedMoodGenreState.value?.title.orEmpty()
                        else -> tabs[selectedTabIndex].label
                        }
                    },
                    // Every page, in either material, uses separated floating
                    // circles over the shared gradient — no full-width pane.
                    transparentBackdrop = true,
                    artworkPageChrome = true,
                    backButtonHazeState = hazeState,
                    trailingTitle = if (detail != null && sheets.detailActiveShelf != null) detail.title else null,
                    // Search has no large in-list header to hand the title back to —
                    // the field takes that space — so its bar title is always up.
                    scrolled = when {
                        nav.showSettings || nav.showAccountScrobbling || nav.showSources || nav.showListenTogether ||
                            nav.showEqualizer ||
                            sheets.showDiscord || sheets.showHistory || sheets.showFlow || sheets.showQuickPicks ||
                            podcastUi.showContinueListening ||
                            (sheets.libraryShowAll != null && detail == null) ||
                            (detail != null && sheets.detailActiveShelf != null) ||
                            selectedMoodGenreState.value != null -> true
                        // The page leads with its own large "Replay", so the bar
                        // stays out of the way until that has been scrolled off.
                        pageKey == "replay" -> replayScrolled
                        detail != null -> detailScrolled
                        else -> scrolled || nav.selectedTab == TAB_SEARCH
                    },
                    refreshing = currentFeed != null && currentFeed in refreshing,
                    pullFraction = { currentPull?.distanceFraction ?: 0f },
                    onBack = when (pageKey) {
                        "spotify" -> ({ sheets.showSpotify = false })
                        "discord" -> ({ sheets.showDiscord = false })
                        "history" -> ({ sheets.showHistory = false })
                        "flow" -> ({ sheets.showFlow = false })
                        "quick_picks" -> ({ sheets.showQuickPicks = false })
                        "continue_listening" -> ({ podcastUi.showContinueListening = false })
                        "library_show_all" -> ({ sheets.libraryShowAll = null })
                        "account_scrobbling" -> ({
                            nav.showAccountScrobbling = false
                            nav.settingsSubScreen = null
                        })
                        "sources" -> ({
                            nav.showSources = false
                            nav.settingsSubScreen = null
                        })
                        "listen_together" -> ({
                            nav.showListenTogether = false
                            nav.settingsSubScreen = null
                        })
                        "equalizer" -> ({
                            nav.showEqualizer = false
                            nav.settingsSubScreen = null
                        })
                        "settings" -> if (nav.settingsCategory != null) {
                            { nav.settingsCategory = null }
                        } else {
                            { nav.closeSettings(sheets) }
                        }
                        "audiobook" -> ({ sheets.openAudiobook = null })
                        "audiobooks" -> ({ nav.showAudiobooks = false })
                        "itunespodcast" -> ({ nav.itunesPodcastId = null })
                        "genres" -> ({
                            if (selectedMoodGenreState.value != null) viewModel.closeMoodGenre() else nav.showGenres = false
                        })
                        "replay" -> ({
                            if (nav.settingsSubScreen == "replay") nav.settingsSubScreen = null
                            nav.showReplay = false
                        })
                        else -> when {
                            detail != null && pageKey == detail.browseId -> if (sheets.detailActiveShelf != null) {
                                { sheets.detailActiveShelf = null }
                            } else {
                                { viewModel.closeDetail(); Unit }
                            }
                            selectedMoodGenreState.value != null -> ({ viewModel.closeMoodGenre(); Unit })
                            else -> null
                        }
                    },
                    modifier = Modifier.align(Alignment.TopCenter),
                    // Only on the Search tab itself, not on anything pushed over it.
                    accessory = if (
                        !useFoldingNav &&
                        nav.selectedTab == TAB_SEARCH && detail == null && selectedMoodGenreState.value == null &&
                        sheets.libraryShowAll == null && !nav.showSettings && !nav.showAccountScrobbling &&
                        !nav.showSources && !nav.showListenTogether && !nav.showEqualizer && !sheets.showDiscord &&
                        !sheets.showHistory && !sheets.showFlow && !sheets.showQuickPicks && !nav.showReplay
                    ) {
                        {
                            // The search field lives up here in the bar, beside the
                            // account photo, so it answers the nav bar's Search tap
                            // itself: focus and keyboard, the way the page used to.
                            val keyboard = LocalSoftwareKeyboardController.current
                            LaunchedEffect(searchFocusRequested) {
                                if (searchFocusRequested) {
                                    searchFieldFocus.requestFocus()
                                    keyboard?.show()
                                    searchFocusRequested = false
                                }
                            }
                            SearchField(
                                query = queryState.value,
                                onQueryChange = viewModel::onQueryChange,
                                onSubmit = viewModel::submitSearch,
                                focusRequester = searchFieldFocus,
                                placeholder = org.jetbrains.compose.resources.stringResource(
                                    if (searchSourceState.value == SearchSource.LIBRARY) {
                                        SharedRes.string.search_library_hint
                                    } else {
                                        SharedRes.string.search_hint
                                    },
                                ),
                            )
                        }
                    } else null,
                    actions = {
                        // This is intentionally scoped to Listen together: the
                        // round-trip time is meaningful while coordinating a
                        // party, but would be noise in the rest of the app.
                        if (nav.showListenTogether) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(horizontal = 8.dp),
                            ) {
                                when (val state = partyServerStatus) {
                                    is ServerConnectionState.CustomFallback -> {
                                        Icon(
                                            Icons.Rounded.CloudOff,
                                            contentDescription = stringResource(R.string.listen_together_top_bar_fallback, stringResource(R.string.listen_together_ping, state.latencyMs)),
                                            tint = MaterialTheme.colorScheme.error,
                                            modifier = Modifier.size(14.dp),
                                        )
                                        Spacer(Modifier.width(4.dp))
                                        Text(
                                            text = stringResource(R.string.listen_together_ping, state.latencyMs),
                                            style = MaterialTheme.typography.labelMedium,
                                            color = MaterialTheme.colorScheme.error,
                                            maxLines = 1,
                                        )
                                    }
                                    is ServerConnectionState.CustomOnline -> {
                                        Text(
                                            text = stringResource(R.string.listen_together_ping, state.latencyMs),
                                            style = MaterialTheme.typography.labelMedium,
                                            color = MaterialTheme.colorScheme.onSurface,
                                            maxLines = 1,
                                        )
                                    }
                                    is ServerConnectionState.DefaultOnline -> {
                                        Text(
                                            text = stringResource(R.string.listen_together_ping, state.latencyMs),
                                            style = MaterialTheme.typography.labelMedium,
                                            color = MaterialTheme.colorScheme.onSurface,
                                            maxLines = 1,
                                        )
                                    }
                                    ServerConnectionState.Checking -> {
                                        Text(
                                            text = stringResource(R.string.listen_together_server_checking),
                                            style = MaterialTheme.typography.labelMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                        )
                                    }
                                    ServerConnectionState.Offline -> {
                                        Text(
                                            text = stringResource(R.string.listen_together_server_offline_dash),
                                            style = MaterialTheme.typography.labelMedium,
                                            color = MaterialTheme.colorScheme.error,
                                            maxLines = 1,
                                        )
                                    }
                                }
                            }
                        }
                        // Only worth surfacing where there's room for it and it won't
                        // be mistaken for a per-page action — Home, at rest.
                        if (!nav.showSettings && !nav.showAccountScrobbling && !nav.showSources && !nav.showListenTogether && !nav.showEqualizer &&
                            detail == null && nav.selectedTab == TAB_HOME
                        ) {
                            updateNotice?.let { update ->
                                IconButton(onClick = { sheets.showUpdateDialog = true }) {
                                    Icon(
                                        // An arrow rising out of a bar, not the
                                        // little phone-with-an-arrow: at 24dp the
                                        // handset outline is mush, and the glyph
                                        // has to read as "newer version" rather
                                        // than as "something about your device".
                                        Icons.Rounded.Upgrade,
                                        contentDescription = stringResource(R.string.update_available, update.version),
                                        tint = MaterialTheme.colorScheme.primary,
                                    )
                                }
                            }
                        }
                        if (!nav.showSettings && !nav.showAccountScrobbling) {
                            // Left of the account photo, and only on Library itself:
                            // a history is a record of what was played, which reads
                            // as that tab's business rather than every tab's.
                            if (!sheets.showHistory && !nav.showReplay && !sheets.showDiscord && sheets.libraryShowAll == null &&
                                detail == null && nav.selectedTab == TAB_LIBRARY
                            ) {
                                IconButton(
                                    onClick = {
                                        sheets.showHistory = true
                                        viewModel.loadHistory()
                                    },
                                ) {
                                    Icon(
                                        Icons.Rounded.History,
                                        contentDescription = stringResource(R.string.listening_history),
                                        tint = MaterialTheme.colorScheme.onSurface,
                                    )
                                }
                            }
                            // Left of the account photo, and only on a Library
                            // "Show all" grid — the same control the Downloads
                            // folder offers (see `LocalSearchField`), adapted to
                            // the one thing a playlist or album card carries: a
                            // title.
                            if (sheets.libraryShowAll != null && detail == null) {
                                val menuHost = LocalMenuHost.current
                                val origin = rememberMenuButtonOrigin()
                                IconButton(
                                    onClick = {
                                        menuHost?.open(origin.boundsInWindow()) { close ->
                                            LibrarySortMenu(onChosen = close)
                                        }
                                    },
                                    modifier = Modifier.menuOriginOf(origin),
                                ) {
                                    Icon(
                                        Icons.Rounded.Sort,
                                        contentDescription = stringResource(R.string.sort_library),
                                        tint = MaterialTheme.colorScheme.onSurface,
                                    )
                                }
                            }
                            // Left of the account photo, and only on an album or
                            // playlist page — an artist page has no single track
                            // list to reorder, and the device folders already
                            // carry this same control themselves (see
                            // `LocalSearchField`).
                            if (detail != null && !isLocalDetail && detail.type != BrowseType.ARTIST) {
                                val menuHost = LocalMenuHost.current
                                val origin = rememberMenuButtonOrigin()
                                val browseId = detail.browseId
                                IconButton(
                                    onClick = {
                                        menuHost?.open(origin.boundsInWindow()) { close ->
                                            SongSortMenu(browseId = browseId, onChosen = close)
                                        }
                                    },
                                    modifier = Modifier.menuOriginOf(origin),
                                ) {
                                    Icon(
                                        Icons.Rounded.Sort,
                                        contentDescription = stringResource(R.string.sort_songs),
                                        tint = MaterialTheme.colorScheme.onSurface,
                                    )
                                }
                            }
                            // Left of the account photo, on an artist page: iOS's
                            // share glyph, sending the artist's channel link — the
                            // one YouTube Music itself shares for an artist.
                            if (detail != null && !isLocalDetail && detail.type == BrowseType.ARTIST &&
                                sheets.detailActiveShelf == null && detail.browseId.startsWith("UC")
                            ) {
                                IconButton(
                                    onClick = {
                                        val sendIntent = Intent(Intent.ACTION_SEND).apply {
                                            type = "text/plain"
                                            putExtra(
                                                Intent.EXTRA_TEXT,
                                                "https://music.youtube.com/channel/${detail.browseId}",
                                            )
                                        }
                                        context.startActivity(Intent.createChooser(sendIntent, detail.title))
                                    },
                                ) {
                                    Icon(
                                        Icons.Rounded.IosShare,
                                        contentDescription = stringResource(R.string.share),
                                        tint = MaterialTheme.colorScheme.onSurface,
                                    )
                                }
                            }
                            // Left of the account photo, and only there while
                            // there is a batch to report on — see
                            // [TopBarDownloadButton], which decides that for
                            // itself rather than being told.
                            TopBarDownloadButton(onClick = { sheets.showDownloadManager = true })
                            TopBarAccountButton(
                                account = accountState.value,
                                onClick = {
                                    if (signedInState.value) {
                                        viewModel.loadChannels()
                                        sheets.accountMenuAnchor = MenuOrigin.consume()
                                        sheets.showAccountSelector = true
                                    } else nav.showSettings = true
                                },
                                onSwipeProfile = { forward -> viewModel.stepProfile(forward) },
                            )
                        }
                    },
                )

                // Drawn before the bars so their own glass reads on top of it.
                BottomFadeScrim(
                    withMiniPlayer = player.song != null,
                    // Not the wash: by the foot of the screen the page has finished
                    // easing out of it and into this, so this is what is actually
                    // under the tab bar.
                    pageColor = chromePageColor,
                    modifier = Modifier.align(Alignment.BottomCenter),
                )

                 // Whichever bar is drawing reports its height here, for the
                 // guard to read at layout — never in composition, see the guard.
                 // (declared up with listPadding so the content inset can use it)
                FloatingBarsTapGuard(
                    barsHeight = { floatingBarsHeight.intValue },
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        // With the bars: they are lifted clear of the keyboard,
                        // and a guard left at the foot of the screen would be
                        // swallowing taps meant for the page above them.
                        .imePadding(),
                )

                // One tab handler, whichever bar is drawing it.
                //
                // The bar reports a position, and the position is turned back
                // into the tab it stands for: the navbar can be shorter than
                // it used to be — podcasts can be switched off — so the
                // second tab is not always the second tab.
                val onTabSelected: (Int) -> Unit = { index ->
                    val tab = visibleTabDefs.getOrNull(index)?.first ?: TAB_HOME
                    // Tapping the tab already showing takes its list back to
                    // the top — but only when the tab's own list is what is on
                    // screen. With a page, a mood or a settings screen over it,
                    // the tap just closes that, as it always has. Read before
                    // the lines below clear them.
                    val scrollToTop = tab == nav.selectedTab && tab != TAB_SEARCH &&
                        detail == null && selectedMoodGenre == null &&
                        !nav.showSettings && !nav.showAccountScrobbling && !nav.showSources &&
                        !nav.showListenTogether && !nav.showEqualizer && !nav.showReplay &&
                        !nav.showAudiobooks && sheets.openAudiobook == null &&
                        nav.itunesPodcastId == null && !nav.showGenres &&
                        !sheets.showSpotify && !sheets.showDiscord &&
                        !sheets.showHistory && !sheets.showFlow && sheets.libraryShowAll == null &&
                        !sheets.showQuickPicks && !podcastUi.showContinueListening
                    if (scrollToTop) {
                        val list = currentListState
                        tabScrollJob[0]?.cancel()
                        tabScrollJob[0] = scope.launch {
                            // Reduce animation: straight to the top, no scroll to follow.
                            if (reducePlayerMotion) list.scrollToItem(0) else list.scrollToTopSmoothly()
                        }
                    }
                    viewModel.clearDetail()
                    viewModel.closeMoodGenre()
                    nav.showSettings = false
                    nav.showAccountScrobbling = false
                    nav.showSources = false
                    nav.showListenTogether = false
                    nav.showEqualizer = false
                    nav.showReplay = false
                    nav.settingsCategory = null
                    nav.showAudiobooks = false
                    sheets.openAudiobook = null
                    nav.itunesPodcastId = null
                    nav.showGenres = false
                    sheets.showDiscord = false
                    sheets.showSpotify = false
                    nav.settingsSubScreen = null
                    sheets.showHistory = false
                    sheets.showFlow = false
                    sheets.libraryShowAll = null
                    sheets.showQuickPicks = false
                    podcastUi.showContinueListening = false

                    if (tab == TAB_SEARCH) {
                        if (useFoldingNav) {
                            if (nav.selectedTab != TAB_SEARCH) {
                                nav.lastSearchTab = nav.selectedTab
                                nav.selectedTab = TAB_SEARCH
                                searchVisualActive = true
                                searchKeyboardActive = false
                            } else {
                                searchKeyboardActive = true
                            }
                        } else {
                            nav.selectedTab = TAB_SEARCH
                            viewModel.onQueryChange("")
                            searchFocusRequested = true
                        }
                    } else {
                        searchVisualActive = false
                        searchKeyboardActive = false
                        nav.selectedTab = tab
                    }
                }

                if (glassActive) Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        // Clear of the keyboard, and measured inside it: the
                        // mini player is the only bar the search tab loses,
                        // because the keyboard was drawing over it. The
                        // inset belongs around the bars rather than inside
                        // them, so what the page reserves is the bars'
                        // height and not the bars' height plus a keyboard.
                        .imePadding()
                        .widthIn(max = FLOATING_BAR_MAX_WIDTH)
                        .fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .onSizeChanged { floatingBarsHeight.intValue = it.height },
                    ) {
                        QueueActionNoticeHost(queueNotice)
                        // Liquid glass replaces the two stacked bars with the single
                        // component they are stacked to imitate: the now playing
                        // controls dock into the tab bar rather than riding above it,
                        // and the pair folds together on scroll. See [GlassNavBar].
                            AppGlassNav(
                                useFoldingNav = useFoldingNav,
                                tabs = tabs,
                                selectedIndex = selectedTabIndex,
                                onTabSelected = onTabSelected,
                                scrollConnection = navBarScroll,
                                search = navSearchState,
                                placeholder = org.jetbrains.compose.resources.stringResource(
                                    if (searchSourceState.value == SearchSource.LIBRARY) {
                                        SharedRes.string.search_library_hint
                                    } else {
                                        SharedRes.string.search_hint
                                    },
                                ),
                                song = player.song,
                                isPlaying = player.isPlaying,
                                isLoading = playPauseBusy,
                                onPlayPause = { togglePlayPause() },
                                onNext = { controller?.seekToNextMediaItem() },
                                onPrevious = { controller?.seekToPrevious() },
                                onExpand = if (reducePlayerMotion) {
                                    { showNowPlaying = true }
                                } else {
                                    playerSheetMotion::open
                                },
                                controlsLocked = controlsLocked,
                                onBlockedControl = showHostOnlyNotice,
                                // Still in the tree under the full player: no motion
                                // there for a tap nobody can see.
                                animationsActive = !showNowPlaying,
                                dock = activeDock,
                                pull = playerSheetMotion.takeIf { !reducePlayerMotion },
                            )
                    }
                } else Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        // Clear of the keyboard, and measured inside it: the
                        // mini player is the only bar the search tab loses,
                        // because the keyboard was drawing over it. The
                        // inset belongs around the bars rather than inside
                        // them, so what the page reserves is the bars'
                        // height and not the bars' height plus a keyboard.
                        .imePadding()
                        // Capped and centred rather than run to the page's edges
                        // — see [FLOATING_BAR_MAX_WIDTH]. It sits on the Box
                        // rather than on each bar so the two are held to the same
                        // width and keep the shared left and right edge they have
                        // on a phone. Before fillMaxWidth, so the fill has
                        // already been bounded by the time it is applied.
                        .widthIn(max = FLOATING_BAR_MAX_WIDTH)
                        .fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .onSizeChanged { floatingBarsHeight.intValue = it.height },
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        // Its own restart scope. The song, play/pause, buffering
                        // and queue-notice reads below change many times a
                        // session; made directly in this Column they invalidated
                        // the whole root content lambda — every page, sheet and
                        // bar under AppRootBox — on each play/pause and each
                        // buffering flip. In here they re-run the mini player.
                        IsolatedScope {
                            QueueActionNoticeHost(queueNotice)
                            player.song?.let { song ->
                                    MiniPlayer(
                                        song = song,
                                        isPlaying = player.isPlaying,
                                        isLoading = playPauseBusy,
                                        hazeState = hazeState,
                                        onPlayPause = {
                                            togglePlayPause()
                                        },
                                        onNext = { controller?.seekToNextMediaItem() },
                                        onPrevious = { controller?.seekToPrevious() },
                                        onExpand = if (reducePlayerMotion) {
                                            { showNowPlaying = true }
                                        } else {
                                            playerSheetMotion::open
                                        },
                                        controlsLocked = controlsLocked,
                                        onBlockedControl = showHostOnlyNotice,
                                        dock = activeDock,
                                        animationsActive = !showNowPlaying,
                                        pull = playerSheetMotion.takeIf { !reducePlayerMotion },
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                Spacer(Modifier.height(8.dp))
                            }
                        }
                        FloatingBottomBar(
                            tabs = tabs,
                            selectedIndex = selectedTabIndex,
                            hazeState = hazeState,
                            onTabSelected = onTabSelected,
                        )
                    }
                }
                } // LocalPageHidden
            }

        }

        if (pageCoveredByPlayer) {
            // Its own restart scope, as for the mini player: the panel reads
            // play/pause and buffering, and read here they would recompose
            // the whole root on every flip while the player is up.
            IsolatedScope {
                PlayerPanelHost(
                    song = playerSong,
                    motion = playerSheetMotion,
                    dock = playerDock,
                    reducePlayerMotion = reducePlayerMotion,
                    reduceDynamicBlur = reduceDynamicBlur,
                    glassPill = glassActive,
                    hazeState = hazeState,
                    isPlaying = player.isPlaying,
                    isLoading = playPauseBusy,
                    controlsLocked = controlsLocked,
                    onBlockedControl = showHostOnlyNotice,
                    onPlayPause = { togglePlayPause() },
                    onNext = { controller?.seekToNextMediaItem() },
                    onPrevious = { controller?.seekToPrevious() },
                    menuSong = sheets.songMenu.song?.takeIf { sheets.songMenu.fromPlayer },
                    menuAnchor = {
                        sheets.songMenu.queueAnchor?.takeIf { sheets.songMenu.fromQueue } ?: sheets.playerMenuAnchor
                    },
                    onDismissMenu = { sheets.songMenu.song = null },
                    songMenuBody = songMenuBody,
                    nowPlaying = nowPlaying,
                    onDismiss = { showNowPlaying = false },
                )
            }
        }

        // ---- Replay stories ----
        // Mounted out here rather than inside the pane above, because a story
        // covers the window: on a tablet the page is only the left half of the
        // row, and a story laid out inside it would run alongside the player
        // instead of over it.
        nav.replayStory?.let { start ->
            replay.summary?.takeUnless { it.isEmpty }?.let { summary ->
                ReplayStories(
                    summary = summary,
                    start = start,
                    onClose = { nav.replayStory = null },
                    onShare = { card ->
                        nav.replaySharePage = card
                        nav.showReplayShare = true
                    },
                    paused = nav.showReplayShare,
                )
            }
        }

        // ---- Share the Replay ----
        // Opens at its own height, which is the picture and its two buttons:
        // there is no half-open stop to leave the buttons below the fold.
        AppSheet(
            item = replay.summary?.takeUnless { it.isEmpty }?.takeIf { nav.showReplayShare },
            onDismiss = { nav.showReplayShare = false },
        ) { summary ->
            ReplayShareSheet(
                summary = summary,
                holder = accountState.value?.name.orEmpty(),
                memberSince = replay.memberSince,
                page = nav.replaySharePage,
                onDismiss = { nav.showReplayShare = false },
            )
        }

        } // end else: everything above is one shell or the other; everything
        // below is overlays (menus, pickers, notices, dialogs) shared by both.
        // The iPod used to return before reaching them, which is why its
        // three-dot menu set state nothing rendered.

        // The player's own volume bar shows the level while it is up.
        SideEffect { VolumeHud.suppressed = showNowPlaying }
        VolumeHudOverlay()

        RootOverlays(
            sheets = sheets,
            viewModel = viewModel,
            scope = scope,
            hazeState = hazeState,
            podcastUi = podcastUi,
            songMenuBody = songMenuBody,
            detail = detail,
            songSort = songSort,
            signedIn = { signedInState.value },
            updateNotice = updateNotice,
            announcement = announcement,
            localPlaylists = localPlaylists,
            showListenTogetherMembers = nav.showListenTogetherMembers,
            onDismissListenTogetherMembers = { nav.showListenTogetherMembers = false },
            onManageListenTogether = {
                nav.showListenTogetherMembers = false
                dismissPlayer()
                nav.showSettings = true
                nav.showListenTogether = true
            },
            onSignedIn = { nav.selectedTab = TAB_LIBRARY },
            onOpenSettings = { nav.showSettings = true },
            // Holding an unreleased track opens the same menu any other song's
            // hold opens; the overlays are drawn over the page, so the menu
            // has to be opened from here.
            onOpenSongMenu = { song -> openSongMenu(song) },
            showQueueNotice = showQueueNotice,
            tracks = TrackListActions(
                play = play,
                addToQueue = addSongsToQueue,
                playNext = playSongsNext,
                download = startDownload,
                downloadFromCache = downloadFromCache,
                withBrowseSongs = withBrowseSongs,
                beginPlayRequest = { ++playRequestGeneration },
                currentPlayRequest = { playRequestGeneration },
            ),
            smartDownloadPodcast = ::smartDownloadPodcast,
        )
    }
}


/**
 * One of the root's pages, as AnimatedContent lays it out for `key`.
 *
 * Its own composable rather than the body of [BitChordApp]'s page lambda,
 * which captured every local it mentioned (see [RootOverlays]). The flows
 * only the pages read are collected here, per slot; anything remembered is
 * passed in instead, because a slot leaves composition when its page does
 * and a list state or saved flag remembered here would be reset each time.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RootPage(
    key: String,
    inputs: PageInputs,
) {
    val scroll = inputs.scroll
    val viewModel = inputs.viewModel
    val player = inputs.player
    val nav = inputs.nav
    val sheets = inputs.sheets
    val podcastUi = inputs.podcastUi
    val replay = inputs.replay
    val pageActions = inputs.pageActions
    val listPadding = inputs.listPadding
    val context = LocalContext.current
    val account by inputs.accountState
    val audiobooks by inputs.audiobooksState
    val detailStack by inputs.detailStackState
    val filter by inputs.filterState
    val flowQueue by inputs.flowQueueState
    val flowStatus by inputs.flowStatusState
    val itunesEpisodes by inputs.itunesEpisodesState
    val libraryReplayVisible by inputs.libraryReplayVisibleState
    val likeStatuses by inputs.likeStatusesState
    val offlineActive by inputs.offlineActiveState
    val podcastsEnabled by inputs.podcastsEnabledState
    // The Unreleased section is off unless the listener turns it on: no
    // search filter, no artist-menu item, and nothing fetched. See
    // AppSettings.unreleasedSearchEnabled.
    val unreleasedEnabled by AppSettings.unreleasedSearchEnabled.collectAsStateWithLifecycle()
    // The section's answer: the artists whose trackers hold unreleased
    // tracks.
    val unreleasedSearch by viewModel.unreleasedSearch.collectAsStateWithLifecycle()
    // The listener's own catalogue of unreleased tracks: what they have kept,
    // and which of the rows on screen are already in it.
    val unreleasedCatalogue by com.music.bitchord.data.unreleased.UnreleasedCatalogueStore.entries
        .collectAsStateWithLifecycle()
    val query by inputs.queryState
    val refreshing by inputs.refreshingState
    val savedCollections by inputs.savedCollectionsState
    val searchSource by inputs.searchSourceState
    val selectedMoodGenre by inputs.selectedMoodGenreState
    val signedIn by inputs.signedInState
    val webdavUrl by inputs.webdavUrlState
    val homeWithFlow by inputs.homeWithFlowState
    var activeJamInviteCode by inputs.activeJamInviteCodeState
    var activeJamInviteServer by inputs.activeJamInviteServerState
    var audiobookQuery by inputs.audiobookQueryState
    var librarySegment by inputs.librarySegmentState
    var podcastSortNewest by inputs.podcastSortNewestState
    var searchFocusRequested by inputs.searchFocusRequestedState
    var signInBannerDismissed by inputs.signInBannerDismissedState
    // The flows only the pages read, collected per slot. A fresh
    // collector starts from the flow's current value, so a page entering
    // reads exactly what one already on screen reads.
    val homeLoadingMore by viewModel.homeLoadingMore.collectAsStateWithLifecycle()
    val homeRecentlyPlayedLoading by viewModel.homeRecentlyPlayedLoading.collectAsStateWithLifecycle()
    // What the home page says above its shelves: a greeting, a row of chips
    // and the quick-access grid. Spotify's home has all three; YouTube's has
    // none of them.
    val homeHeader by viewModel.homeHeader.collectAsStateWithLifecycle()
    // Which catalogue is drawing the page. Spotify's shelves are cards of
    // collections, and the full-bleed hero treatment is for a row of tracks.
    val homeProvider by AppSettings.homeProvider.collectAsStateWithLifecycle()
    val homeReplayVisible by AppSettings.homeReplayVisible.collectAsStateWithLifecycle()
    val homeShelfTitles by viewModel.homeShelfTitles.collectAsStateWithLifecycle()
    val flowLoading by viewModel.flowLoading.collectAsStateWithLifecycle()
    val flowSaved by viewModel.flowSaved.collectAsStateWithLifecycle()
    val flowMood by com.music.bitchord.data.flow.FlowStore.mood.collectAsStateWithLifecycle()
    val flowTuner by com.music.bitchord.data.flow.FlowStore.tuner.collectAsStateWithLifecycle()
    val flowBanned by com.music.bitchord.data.flow.FlowStore.bannedIds.collectAsStateWithLifecycle()
    val results by viewModel.results.collectAsStateWithLifecycle()
    val exploreState by viewModel.explore.collectAsStateWithLifecycle()
    val radioMixes by viewModel.radioMixes.collectAsStateWithLifecycle()
    val podcastsState by viewModel.podcasts.collectAsStateWithLifecycle()
    val podcastSections by viewModel.podcastSections.collectAsStateWithLifecycle()
    val itunesSearchQuery by viewModel.itunesSearchQuery.collectAsStateWithLifecycle()
    val itunesSearchResults by viewModel.itunesSearchResults.collectAsStateWithLifecycle()
    val podcastContinueShelf by viewModel.podcastContinueShelf.collectAsStateWithLifecycle()
    val continueListeningEpisodes by viewModel.continueListeningEpisodes.collectAsStateWithLifecycle()
    val podcastLikedShelf by viewModel.podcastLikedShelf.collectAsStateWithLifecycle()
    val podcastLaterShelf by viewModel.podcastLaterShelf.collectAsStateWithLifecycle()
    val audiobookChapters by viewModel.audiobookChapters.collectAsStateWithLifecycle()
    val moodGenreShelves by viewModel.moodGenreShelves.collectAsStateWithLifecycle()
    val libraryState by viewModel.library.collectAsStateWithLifecycle()
    val libraryResults by viewModel.libraryResults.collectAsStateWithLifecycle()
    val selectedChannelName by viewModel.selectedChannelName.collectAsStateWithLifecycle()
    val historyState by viewModel.history.collectAsStateWithLifecycle()
    val historyRemovalFailed by viewModel.historyRemovalFailed.collectAsStateWithLifecycle()
    val searchHistory by viewModel.searchHistory.collectAsStateWithLifecycle()
    val searchSuggestions by viewModel.suggestions.collectAsStateWithLifecycle()
    val searchLoadingMore by viewModel.searchLoadingMore.collectAsStateWithLifecycle()
    val searchScrollReset by viewModel.searchScrollReset.collectAsStateWithLifecycle()
    val releaseLibrary by viewModel.releaseLibrary.collectAsStateWithLifecycle()
    val historyLabel = stringResource(R.string.history)
    val replayLabel = stringResource(R.string.replay)
    // Every branch below reads `key` rather than the state that
    // produced it. The two are the same thing only for the page
    // being entered: the one on its way out is still composed,
    // and asking it what is selected *now* has it redraw itself
    // as its own replacement — which then fades out from under
    // the identical copy fading in behind it.
    val live = detailStack.lastOrNull()?.takeIf {
        it.browseId == key && key != "settings" && key != "account_scrobbling" &&
            key != "discord" && key != "replay" && key != "history" && key != "flow" &&
            key != "library_show_all"
    }
    // Held for the same reason, one step further on: a popped
    // page is off the stack before it has finished animating
    // out, so `live` goes null under it and it would spend its
    // exit drawing whatever is underneath instead of itself.
    // Per slot, since each is remembered against its own key.
    val held = remember(key) { mutableStateOf(live) }
    if (live != null) held.value = live
    val page = held.value
    // This state belongs to this AnimatedContent slot, not to
    // whichever detail happens to be at the top of the stack
    // while the slot is fading out.
    val pageDetailListState = remember(key) {
        inputs.detailListStates.forPage(key)
    }
    if (key == "history") {
        HistoryScreen(
            state = historyState,
            removalFailure = historyRemovalFailed,
            listState = scroll.history,
            currentSong = player.song,
            isPlaying = player.isPlaying,
            onSongClick = { songs, index ->
                pageActions.playFrom(songs, index, QueueSource(historyLabel, PlaybackSourceType.HISTORY))
            },
            onSongLongPress = pageActions.openHistorySongMenu,
            onSongSwipe = pageActions.onSongSwipe,
            onRetry = viewModel::loadHistory,
            contentPadding = listPadding,
        )
    } else if (key == "flow") {
        com.music.bitchord.ui.screens.FlowScreen(
            tracksState = flowQueue,
            mood = flowMood,
            tuner = flowTuner,
            status = flowStatus,
            bannedIds = flowBanned,
            isSaved = flowSaved,
            isGrowing = !flowSaved,
            rebuilding = flowLoading,
            listState = scroll.flow,
            onPlay = { pageActions.startFlow(false) },
            onShuffle = { pageActions.startFlow(true) },
            onNewMix = { viewModel.newFlowMix() },
            onToggleLike = {
                player.song?.let { viewModel.toggleLike(it) }
            },
            currentLiked = player.song?.let {
                likeStatuses[it.videoId] == LikeStatus.LIKE
            } == true,
            onSave = {
                sheets.flowSaveName = if (flowMood == com.music.bitchord.data.flow.FlowMood.FLOW) {
                    "My Flow"
                } else {
                    "Flow · ${flowMood.label}"
                }
                sheets.showFlowSave = true
            },
            onApply = { mood, discovery, memory, excluded, similarLiked ->
                viewModel.applyFlowConfig(mood, discovery, memory, excluded, similarLiked)
            },
            onUnban = { viewModel.unbanFromFlow(it) },
            onBan = { song ->
                viewModel.banFromFlow(song.videoId)
                viewModel.refreshFlow()
            },
            onSongClick = { songs, index ->
                // Skipped-over Flow tracks train the mix.
                val cur = player.song
                if (cur != null && songs.any { it.videoId == cur.videoId }) {
                    val curIdx = songs.indexOfFirst { it.videoId == cur.videoId }
                    if (curIdx in 0 until index) {
                        viewModel.recordFlowSkip(
                            cur.videoId,
                            player.position.positionMs,
                            player.durationMs,
                        )
                    }
                }
                pageActions.playFrom(songs, index, QueueSource("Flow", PlaybackSourceType.EXPLORE))
                if (index >= songs.size - 5) viewModel.growFlow()
            },
            onSongLongPress = pageActions.openSongMenu,
            onRetry = { viewModel.refreshFlow() },
            contentPadding = listPadding,
            currentSong = player.song,
            isPlaying = player.isPlaying,
        )
    } else if (key == "quick_picks") {
        QuickPicksScreen(
            songs = inputs.quickPicksSongsState.value,
            offline = offlineActive,
            onPlay = { song ->
                val source = QueueSource(inputs.quickPicksLabel, PlaybackSourceType.HOME)
                if (offlineActive && pageActions.isOnDevice(song.videoId)) {
                    pageActions.playOfflineLibrary(song, source)
                } else {
                    pageActions.playRadio(song, source)
                }
            },
            onPlayAll = { pageActions.playQuickPicks(false) },
            onShuffle = { pageActions.playQuickPicks(true) },
            currentSong = player.song,
            isPlaying = player.isPlaying,
            onItemLongPress = { song -> pageActions.openSongMenu(song) },
            listState = scroll.quickPicks,
            contentPadding = listPadding,
        )
    } else if (key == "continue_listening") {
        ContinueListeningScreen(
            episodes = continueListeningEpisodes,
            query = podcastUi.continueQuery,
            onQueryChange = { podcastUi.continueQuery = it },
            onPlay = { episode ->
                pageActions.playWithResume(listOf(episode), 0)
            },
            onRemove = { episode ->
                viewModel.removeRecentEpisode(episode.videoId)
                Toast.makeText(
                    context,
                    R.string.continue_listening_removed,
                    Toast.LENGTH_SHORT,
                ).show()
            },
            onMore = { episode -> podcastUi.openEpisodeMenu(episode) },
            listState = scroll.continueListening,
            contentPadding = listPadding,
        )
    } else if (key == "library_show_all") {
        sheets.libraryShowAll?.let { shelf ->
            LibraryGridPage(
                shelf = shelf,
                gridState = scroll.libraryShowAll,
                onItemClick = pageActions.onLibraryItemClick,
                onItemLongPress = pageActions.onBrowseLongPress,
                // Only the Playlists shelf can grow one — see
                // [PlaylistShelf].
                onNewPlaylist = if (shelf.title == YtMusicRepository.PLAYLISTS_SHELF) {
                    { sheets.creatingPlaylist = true }
                } else {
                    null
                },
                contentPadding = listPadding,
            )
        }
    } else if (key == "replay") {
        ReplayScreen(
            state = replay,
            holder = account?.name.orEmpty(),
            onPeriodChange = pageActions.setReplayPeriod,
            onOpenStory = { nav.replayStory = it },
            // A track tapped on a chart is one the user already
            // knows they like, so it starts a station off itself
            // rather than queueing the chart it was on — the
            // same reading [playRadio] makes of a search hit.
            onPlaySong = { song ->
                pageActions.playRadio(song, QueueSource(replayLabel, PlaybackSourceType.REPLAY))
            },
            onOpenArtist = { id, name ->
                nav.showReplay = false
                pageActions.openByName(id, name, null, BrowseType.ARTIST, null)
            },
            onOpenAlbum = { id, title, artist, art ->
                nav.showReplay = false
                pageActions.openByName(id, title, artist, BrowseType.ALBUM, art)
            },
            onShare = {
                nav.replaySharePage = null
                nav.showReplayShare = true
            },
            contentPadding = listPadding,
            listState = scroll.replay,
            landingPage = nav.replayLandingPage,
        )
    } else if (key == "spotify") {
        SpotifyLibraryScreen(
            onOpenLogin = { sheets.showSpotifyLogin = true },
            onOpenTokenSetup = { sheets.showSpotifyCanvasAuth = true },
            onOpenPlaylist = { playlist ->
                viewModel.openDetail(
                    browseId = SPOTIFY_PAGE_PREFIX + playlist.id,
                    title = playlist.name,
                    subtitle = playlist.owner ?: context.getString(R.string.spotify),
                    thumbnailUrl = playlist.imageUrl,
                    type = BrowseType.PLAYLIST,
                )
            },
            contentPadding = listPadding,
        )
    } else if (key == "discord") {
        DiscordScreen(
            song = player.song,
            positionMs = player.position.positionMs,
            durationMs = player.durationMs,
            onOpenLogin = { sheets.showDiscordLogin = true },
            onOpenDialog = { sheets.discordDialog = it },
            contentPadding = listPadding,
        )
    } else if (key == "account_scrobbling") {
        AccountAndScrobblingScreen(
            signedIn = signedIn,
            account = account,
            channelName = selectedChannelName,
            onSignIn = {
                nav.showAccountScrobbling = false
                nav.showSettings = false
                sheets.webSession = WebSessionMode.SIGN_IN
            },
            onSwitchChannel = {
                viewModel.loadChannels()
                sheets.accountMenuAnchor = MenuOrigin.consume()
                sheets.showAccountSelector = true
            },
            onSignOut = { viewModel.signOut() },
            onOpenListenBrainzLogin = { sheets.showListenBrainzLogin = true },
            onOpenDiscord = { sheets.showDiscord = true },
            onOpenSpotify = {
                sheets.spotifyFromSettings = true
                sheets.showSpotify = true
            },
            contentPadding = listPadding,
        )
    } else if (key == "sources") {
        SourcesScreen(
            contentPadding = listPadding,
            onEditSource = { sheets.editingSource = it },
            onEditWebDav = { sheets.showWebDavEditor = true },
            onEditSmb = { sheets.showSmbEditor = true },
            onConfirmJioSaavn = { sheets.confirmJioSaavn = true },
            onInstallExtension = { sheets.installingExtension = true },
            onEditExtension = { id ->
                sheets.editingExtension = SflxCatalog.installed.value.firstOrNull { it.id == id }
            },
            // A tap is the extension's door, and which door
            // depends on the extension: one that signs its
            // requests gets its verification page, and one
            // that does not has nothing to verify — so a tap
            // opens its settings, which is the only thing it
            // has to show. Hold always opens the settings.
            onVerifyExtension = { id ->
                val installed = SflxCatalog.installed.value.firstOrNull { it.id == id }
                if (installed != null && SflxCatalog.host?.sessionStatus(id) != null) {
                    inputs.scope.launch {
                        val url = withContext(Dispatchers.IO) {
                            SflxCatalog.beginVerification(id)
                        }
                        if (url == null && sheets.editingExtension == null) {
                            // Nothing to open: the gateway
                            // already knows this install, or it
                            // refused. The settings sheet says
                            // which, and holds Verify.
                            sheets.editingExtension = installed
                        }
                    }
                } else {
                    sheets.editingExtension = installed
                }
            },
        )
    } else if (key == "listen_together") {
        ListenTogetherScreen(
            signedIn = signedIn,
            inviteCode = activeJamInviteCode,
            inviteServer = activeJamInviteServer,
            onInviteHandled = {
                activeJamInviteCode = null
                activeJamInviteServer = null
            },
            onSignIn = {
                nav.showListenTogether = false
                nav.showSettings = false
                sheets.webSession = WebSessionMode.SIGN_IN
            },
            contentPadding = listPadding,
            onEditServer = { sheets.editingPartyServer = true },
        )
    } else if (key == "equalizer") {
        EqualizerScreen(contentPadding = listPadding)
    } else if (key == "genres") {
        selectedMoodGenre?.let { category ->
            MoodGenrePlaylistsScreen(
                title = category.title,
                state = moodGenreShelves,
                listState = scroll.moodGenre,
                onItemClick = { item ->
                    item.videoId?.let { videoId ->
                        pageActions.playRadio(
                            Song(
                                videoId = videoId,
                                title = item.title,
                                artist = InnertubeParser.artistFromSubtitle(item.subtitle),
                                thumbnailUrl = item.thumbnailUrl,
                            ),
                            QueueSource(
                                category.title,
                                PlaybackSourceType.EXPLORE,
                                category.browseId,
                            ),
                        )
                    } ?: item.browseId?.let { browseId ->
                        viewModel.openDetail(
                            browseId = browseId,
                            title = item.title,
                            subtitle = item.subtitle,
                            thumbnailUrl = item.thumbnailUrl,
                        )
                    }
                },
                onRetry = { viewModel.openMoodGenre(category) },
                contentPadding = listPadding,
            )
        } ?: ExploreScreen(
            state = exploreState,
            listState = scroll.explore,
            onCategoryClick = viewModel::openMoodGenre,
            onRetry = viewModel::loadExplore,
            refreshing = MainViewModel.Feed.EXPLORE in refreshing,
            onRefresh = { viewModel.refresh(MainViewModel.Feed.EXPLORE) },
            pullState = scroll.explorePull,
            contentPadding = listPadding,
        )
    } else if (key == "audiobook") {
        sheets.openAudiobook?.let { book ->
            AudiobookScreen(
                book = book,
                chapters = audiobookChapters,
                onPlayChapter = { index ->
                    val chapters = (audiobookChapters as? UiState.Success)?.data.orEmpty()
                    val songs = chapters.map { chapter -> audiobookSong(book, chapter) }
                    if (index in songs.indices) pageActions.playWithResume(songs, index)
                 },
                 onRetry = { viewModel.reloadAudiobookChapters(book.id) },
                contentPadding = listPadding,
                onDownloadChapter = { chapter ->
                    Downloads.enqueue(
                        context,
                        audiobookSong(book, chapter),
                        "Audiobook",
                    )
                },
                onDownloadBook = { chapters ->
                    val count = chapters.size
                    if (count > 0) {
                        Downloads.enqueueAll(
                            context,
                            chapters.map { audiobookSong(book, it) },
                            "Audiobook",
                        )
                        Toast.makeText(
                            context,
                            context.getString(R.string.download_book_started, count),
                            Toast.LENGTH_SHORT,
                        ).show()
                    }
                },
            )
        }
    } else if (key == "audiobooks") {
        AudiobooksScreen(
            state = audiobooks,
            query = audiobookQuery,
            onQueryChange = { audiobookQuery = it },
            onOpenBook = { book ->
                sheets.openAudiobook = book
                viewModel.openAudiobook(book)
            },
            onRetry = { viewModel.loadAudiobooks(audiobookQuery.takeIf { it.isNotBlank() }) },
            contentPadding = listPadding,
        )
    } else if (key == "itunespodcast") {
        ItunesPodcastScreen(
            show = nav.itunesPodcastId?.let { viewModel.itunesShow(it) },
            episodes = itunesEpisodes,
            onPlay = { songs, index ->
                if (index in songs.indices) {
                    pageActions.playWithResume(songs, index)
                    val id = nav.itunesPodcastId
                    val sh = id?.let { viewModel.itunesShow(it) }
                    if (id != null && sh != null) {
                        viewModel.recordRecentShow(id, sh.name, sh.artworkUrl, sh.feedUrl)
                        viewModel.recordRecentEpisode(id, sh.name, sh.artworkUrl, sh.feedUrl, songs[index])
                    }
                }
            },
            onRetry = { viewModel.reloadItunesEpisodes() },
            contentPadding = listPadding,
            isLikedShow = nav.itunesPodcastId?.let { viewModel.isLikedShow(it) } == true,
            onToggleLikeShow = {
                val id = nav.itunesPodcastId ?: return@ItunesPodcastScreen
                viewModel.itunesShow(id)?.let {
                    viewModel.toggleLikedShow(it.collectionId, it.name, it.artist, it.artworkUrl, it.feedUrl)
                }
            },
            sortNewestFirst = podcastSortNewest,
            onToggleSort = { podcastSortNewest = !podcastSortNewest },
            onDownload = { song ->
                Downloads.enqueue(context, song, "Podcast")
            },
            onEpisodeMenu = { song -> podcastUi.openEpisodeMenu(song) },
            onSmartDownload = { pageActions.smartDownloadPodcast(null) },
        )
    } else if (key == "settings") {
        SettingsScreen(
            windowWidth = inputs.windowWidth,
            signedIn = signedIn,
            account = account,
            onSignIn = {
                nav.showSettings = false
                sheets.webSession = WebSessionMode.SIGN_IN
            },
            onSignOut = { viewModel.signOut() },
            onAccountScrobbling = {
                nav.settingsSubScreen = "account_scrobbling"
                nav.showAccountScrobbling = true
            },
            onEqualizer = {
                nav.settingsSubScreen = "equalizer"
                nav.showEqualizer = true
            },
            onOpenReplay = {
                nav.settingsSubScreen = "replay"
                nav.replayLandingPage = ReplayStoryPage.INTRO
                nav.showReplay = true
            },
            onLyricsSources = { sheets.showLyricsSources = true },
            onTranslationLanguage = { sheets.showTranslationLanguage = true },
            onSources = {
                nav.settingsSubScreen = "sources"
                nav.showSources = true
            },
            onListenTogether = {
                nav.settingsSubScreen = "listen_together"
                nav.showListenTogether = true
            },
            onSpotifyCanvasAuth = { sheets.showSpotifyCanvasAuth = true },
            onAppLanguage = { sheets.showAppLanguage = true },
            // Bringing a Spotify playlist in is a setting of the
            // account, not a tile in the Library: it is done
            // once, not browsed.
            category = nav.settingsCategory,
            onOpenCategory = { nav.settingsCategory = it },
            // Every shelf the feed has brought, hidden ones
            // included — a hidden shelf stays in the editor
            // so it can be put back. Quick Picks is one of
            // them: it is a shelf like any other.
            homeShelfTitles = homeShelfTitles,
            contentPadding = listPadding,
        )
    } else if (page != null && page.browseId.isDeviceFolder()) {
        // Local Music and Downloads — both the tabbed Songs / Artists /
        // Albums view. Two folders of tracks already on the device, so
        // there is nothing to tell them apart on screen beyond what is
        // in them and what to say when that is nothing.
        //
        // A single downloaded playlist is not one of these: it has one
        // running order and nothing to tab through, so it falls to the
        // release page below.
        val localState = page.songs
        val localSongs = (localState as? com.music.bitchord.data.model.UiState.Success)
            ?.data.orEmpty()
        // Only the Downloads folder has releases behind it: Local
        // Music is files this app never asked for, so there is
        // nothing on record about how they were grouped. Keyed on
        // the record as well as the list, so downloading an album
        // while its folder is open adds the folder rather than
        // waiting for the page to be reopened.
        val downloadCollections = remember(localSongs, savedCollections) {
            if (page.browseId == "local:downloads") {
                Downloads.collectionsAmong(localSongs)
            } else {
                emptyList()
            }
        }
        LocalMusicScreen(
            songs = localSongs,
            collections = downloadCollections,
            isDownloads = page.browseId == "local:downloads",
            currentSong = player.song,
            isPlaying = player.isPlaying,
            onDeleteDownloads = { selected ->
                inputs.scope.launch {
                    selected.forEach { song -> Downloads.delete(context, song.videoId) }
                }
            },
            onUploadToWebDav =
                if (com.music.bitchord.data.webdav.WebDavConfig.isConfigured(webdavUrl)) {
                    { selected -> pageActions.uploadToWebDav(selected) }
                } else {
                    null
                },
            onSongClick = { songs, index ->
                pageActions.playFrom(
                    songs,
                    index,
                    QueueSource(page.title, PlaybackSourceType.BROWSE, page.browseId),
                )
            },
            onSongLongPress = pageActions.openSongMenu,
            onSongSwipe = pageActions.onSongSwipe,
            onShuffle = { songs ->
                setShuffleForNextQueue(true)
                pageActions.playFrom(
                    songs,
                    songs.indices.random(),
                    QueueSource(page.title, PlaybackSourceType.BROWSE, page.browseId),
                )
            },
            emptyMessage = (localState as? com.music.bitchord.data.model.UiState.Error)
                ?.message,
            // An album or artist here is a grouping of rows rather than
            // a page, so the menu is handed the rows themselves — there
            // is no id anything could be fetched with.
            onCollectionLongPress = { label, grouped ->
                // An artist grouping is never one of these — only a
                // release downloaded whole has a record to match,
                // which is exactly the distinction `asked` draws in
                // `albumEntries`.
                val downloadId = downloadCollections.firstOrNull {
                    it.title == label && it.songs == grouped
                }?.id
                pageActions.openBrowseMenu(
                    BrowseTarget(
                        browseId = null,
                        title = label,
                        subtitle = grouped.firstOrNull()?.artist.orEmpty()
                            .takeUnless { it == label }
                            .orEmpty(),
                        thumbnailUrl = grouped.firstOrNull()?.thumbnailUrl,
                        songs = grouped,
                        downloadId = downloadId,
                    ),
                )
            },
            contentPadding = listPadding,
        )
    } else if (page != null) {
        // An album page's rows carry no album name of their own — the
        // release is billed once, in the header the rows hang under — so
        // the page title is stamped on as they leave for the download
        // queue or the track menu. Without it every track saved from an
        // album arrives in the Downloads folder with nothing to group it
        // under, and its Albums tab stays empty however much is in it.
        val withAlbum: (Song) -> Song = { song ->
            if (page.type == BrowseType.ALBUM) {
                song.copy(albumName = song.albumName ?: page.title)
            } else {
                song
            }
        }
        // The playlist behind this page, if it was downloaded whole. Only a
        // playlist can keep itself up to date: an album is a fixed release
        // that never gains a track.
        val downloadedCollection = remember(savedCollections, page.browseId) {
            Downloads.collectionFor(page.browseId, savedCollections)
                ?.takeIf { Downloads.isMovingCollection(it) }
        }
        DetailScreen(
            page = page,
            currentSong = player.song,
            isPlaying = player.isPlaying,
            listState = pageDetailListState,
            activeShelf = sheets.detailActiveShelf,
            onActiveShelfChange = { sheets.detailActiveShelf = it },
            // Keeping the playlist whole is asked for here, on the playlist's
            // own page: the switch turns the promise on and off for this
            // playlist alone.
            autoDownloadSongs = downloadedCollection?.autoDownload,
            onToggleAutoDownloadSongs = downloadedCollection?.let { collection ->
                {
                    // Liked Music's switch is also the Downloads setting's, so
                    // it goes through the one place that keeps the two in step.
                    if (com.music.bitchord.download.samePlaylist(collection.id, YtMusicRepository.LIKED_MUSIC)) {
                        com.music.bitchord.download.DownloadedPlaylistSync.setKeepLiked(context, !collection.autoDownload)
                    } else {
                        Downloads.setAutoDownloadNewSongs(collection.id, !collection.autoDownload)
                    }
                }
            },
            // A Super Mix has no last page: it grows a page at a
            // time as the listener reaches the end of the list.
            onLoadMore = { viewModel.loadMoreDetail(page.browseId) },
            onSongClick = { songs, index ->
                pageActions.playBrowsePage(page, songs, index)
            },
            onSongLongPress = { pageActions.openSongMenu(withAlbum(it)) },
            onSongSwipe = pageActions.onSongSwipe,
            onPlay = { songs ->
                if (songs.isNotEmpty()) {
                    // Play is the release in order, so a shuffle left on
                    // from the last queue goes off before this one is built.
                    setShuffleForNextQueue(false)
                    pageActions.playBrowsePage(page, songs, 0)
                }
            },
            onShuffle = { songs ->
                pageActions.playBrowsePageShuffled(page, songs)
            },
            // A card with a page opens it, as it always has. A track card
            // has none — a Spotify category page's track shelf holds the
            // same `spotify:<id>` cards as the home — and plays instead,
            // with the song menu on a hold.
            onSectionItemClick = { item ->
                val id = item.browseId
                val song = if (id == null) pageActions.shelfSong(item) else null
                when {
                    id != null -> viewModel.openDetail(
                        browseId = id,
                        title = item.title,
                        subtitle = item.subtitle,
                        thumbnailUrl = item.thumbnailUrl,
                        type = BrowseType.ALBUM,
                    )
                    song != null -> pageActions.playRadio(
                        song,
                        QueueSource(page.title, PlaybackSourceType.BROWSE, page.browseId),
                    )
                }
            },
            onSectionItemLongPress = { item ->
                val song = if (item.browseId == null) pageActions.shelfSong(item) else null
                if (song != null) pageActions.openSongMenu(song) else pageActions.onBrowseLongPress(item)
            },
            // The page's own tracks, so the sheet has them already and
            // Play, Shuffle and Open are the buttons beside the one that
            // opened it rather than rows on it. Download is the other
            // way round: the header no longer carries it, so the sheet
            // is where a whole release is asked for — and the tracks
            // arrive stamped with the album they came off, which is what
            // the download record groups them under.
            // Through openBrowseMenu, so the menu hangs off the ⋯ that
            // recorded itself and no earlier hold is reused.
            onMore = { songs ->
                pageActions.openBrowseMenu(BrowseTarget(
                    browseId = page.browseId,
                    title = page.title,
                    subtitle = page.subtitle,
                    thumbnailUrl = page.thumbnailUrl,
                    type = page.type,
                    songs = songs.map(withAlbum),
                    fromCard = false,
                    downloadId = pageActions.downloadIdFor(page.browseId),
                ))
            },
            onArtistClick = { id, name ->
                viewModel.openDetail(id, name, "Artist", null, BrowseType.ARTIST)
            },
            // Hiding is a local preference, not an account
            // action: the page is popped so the act stops
            // being in front of the listener immediately,
            // and every filtered surface picks it up at once.
            onHideArtist = {
                AppSettings.blockArtist(page.browseId, page.title)
                viewModel.closeDetail()
            },
            // The artist page's hidden menu item: the artist's unreleased
            // tracks, from the public tracker directory. Only on an artist
            // page, and only when the section is switched on — the item is
            // not there at all when the feature is off.
            onUnreleasedTracks = if (unreleasedEnabled && page.type == BrowseType.ARTIST) {
                { viewModel.openUnreleasedArtistNamed(page.title) }
            } else {
                null
            },
            onAddSuggested = { song -> viewModel.addSuggestedSong(page.browseId, song) },
            // Saving is one action on every catalogue. YouTube's save is
            // the account's, so a guest is not shown it; an Apple or
            // Spotify release is saved in this app's own library and works
            // without a YouTube account.
            onToggleLibrary = when {
                page.library == null -> null
                page.browseId.startsWith("apple:") ||
                    page.browseId.startsWith("spotify:") -> {
                    { viewModel.toggleLibrary(page.browseId) }
                }
                signedIn -> { { viewModel.toggleLibrary(page.browseId) } }
                else -> null
            },
            // Same rule for the artist page's subscribe circle:
            // a channel subscription is the account's, so a
            // guest is never shown the button.
            onToggleSubscription = if (signedIn) {
                { viewModel.toggleSubscription(page.browseId) }
            } else {
                null
            },
            releaseLibrary = releaseLibrary,
            onLoadReleaseLibrary = viewModel::loadReleaseLibrary,
            onToggleReleaseLibrary = if (signedIn) {
                viewModel::toggleReleaseLibrary
            } else {
                null
            },
            songSort = inputs.songSort,
            contentPadding = listPadding,
        )
    } else when (key.removePrefix(TAB_KEY).toIntOrNull() ?: nav.selectedTab) {
        TAB_HOME -> HomeScreen(
            state = homeWithFlow,
            listState = scroll.home,
            currentSong = player.song,
            isPlaying = player.isPlaying,
            title = stringResource(R.string.home),
            header = homeHeader,
            onChipSelected = viewModel::selectHomeChip,
            // Spotify's shelves are cards of collections — albums, playlists,
            // artists — and the full-bleed hero treatment is for a row of
            // tracks. A hero card is a cover with a title laid over it, which
            // is not what a Spotify card is.
            leadHero = homeProvider != HomeProvider.SPOTIFY,
            // Spotify's home opens with a grid of tiles and has no Quick Picks
            // row, so Replay and Flow join the grid as tiles of their own.
            leadingCardsAsTiles = homeProvider == HomeProvider.SPOTIFY,
            signedIn = signedIn,
            onSignIn = { sheets.webSession = WebSessionMode.SIGN_IN },
            signInBannerDismissed = signInBannerDismissed,
            onDismissSignInBanner = { signInBannerDismissed = true },
            onItemClick = { item, shelfTitle ->
                val song = pageActions.shelfSong(item)
                // Hoisted because ShelfItem lives in :shared, and
                // Kotlin will not smart-cast a public nullable
                // property declared in another module.
                val browseId = item.browseId
                when {
                    browseId == com.music.bitchord.data.flow.FlowRules.FLOW_BROWSE_ID -> {
                        // Flow tap only opens the page — never
                        // rebuilds, never plays. BACK + tap
                        // returns to this same mix; Play and
                        // Shuffle inside it are what start
                        // playback, New mix is the only reset.
                        sheets.showFlow = true
                    }
                    song != null -> {
                        val source = QueueSource(shelfTitle, PlaybackSourceType.HOME)
                        // A track that is on the device plays
                        // from the device: the station it would
                        // otherwise start needs the network, and
                        // offline the app has none. The whole
                        // library goes with it, so the shelf is
                        // the start of a set rather than one
                        // track.
                        if (offlineActive && pageActions.isOnDevice(song.videoId)) {
                            pageActions.playOfflineLibrary(song, source)
                        } else {
                            pageActions.playRadio(song, source)
                        }
                    }
                    browseId != null -> viewModel.openDetail(
                        browseId = browseId,
                        title = item.title,
                        subtitle = item.subtitle,
                        thumbnailUrl = item.thumbnailUrl,
                    )
                }
            },
            flowItem = inputs.homeFlowLeading,
            onFlowClick = { sheets.showFlow = true },
            // The arrow at the end of the Quick Picks heading:
            // the shelf shows what fits on a screen, this is
            // the set behind it.
            onOpenQuickPicks = { sheets.showQuickPicks = true },
            // The Replay card is a card, not a page: a
            // listener who never opens it should not have to
            // look at it. The switch is in Settings → Home.
            onOpenReplay = if (homeReplayVisible) {
                {
                    nav.replayLandingPage = ReplayStoryPage.INTRO
                    nav.showReplay = true
                }
            } else {
                null
            },
            onItemLongPress = pageActions.onShelfLongPress,
            onRetry = viewModel::loadHome,
            refreshing = MainViewModel.Feed.HOME in refreshing,
            onRefresh = { viewModel.refresh(MainViewModel.Feed.HOME) },
            pullState = scroll.homePull,
            contentPadding = listPadding,
            onLoadMore = viewModel::loadMoreHome,
            loadingMore = homeLoadingMore,
            recentlyPlayedLoading = homeRecentlyPlayedLoading,
        )
        TAB_PODCASTS -> PodcastsScreen(
            state = podcastsState,
            listState = scroll.podcast,
            sections = podcastSections,
            searchQuery = itunesSearchQuery,
            onSearchQueryChange = viewModel::setItunesSearchQuery,
            searchResults = itunesSearchResults,
            continueShelf = podcastContinueShelf.takeIf { podcastsEnabled },
            likedShelf = podcastLikedShelf.takeIf { podcastsEnabled },
            laterShelf = podcastLaterShelf.takeIf { podcastsEnabled },
            // The arrow at the end of the shelf's heading opens
            // the whole set, the way Quick Picks' does on Home.
            onOpenContinueListening = { podcastUi.showContinueListening = true },
            // Held on an episode of one of the listener's own
            // shelves: the same menu an episode's own row has.
            onOwnShelfItemLongPress = { item ->
                val url = item.videoId
                if (url != null && url.startsWith("http")) {
                    podcastUi.openEpisodeMenu(Song(
                        videoId = url,
                        title = item.title,
                        artist = item.subtitle,
                        thumbnailUrl = item.thumbnailUrl,
                    ))
                }
            },
            onShowClick = { item ->
                val browseId = item.browseId
                if (browseId != null && browseId.startsWith("itunes:")) {
                    val collectionId = browseId.removePrefix("itunes:")
                    nav.itunesPodcastId = collectionId
                    viewModel.itunesShow(collectionId)?.let {
                        viewModel.recordRecentShow(it.collectionId, it.name, it.artworkUrl, it.feedUrl)
                    }
                    viewModel.openItunesPodcast(collectionId)
                } else if (item.videoId?.startsWith("http") == true) {
                    // An "Episodes for later" / "Continue listening" row: play + resume.
                    pageActions.playWithResume(listOf(Song(
                        videoId = item.videoId!!,
                        title = item.title,
                        artist = item.subtitle,
                        thumbnailUrl = item.thumbnailUrl,
                    )), 0)
                } else {
                    browseId?.let {
                        viewModel.openDetail(
                            browseId = it,
                            title = item.title,
                            subtitle = item.subtitle,
                            thumbnailUrl = item.thumbnailUrl,
                        )
                    }
                }
            },
            onRetry = viewModel::loadPodcasts,
            refreshing = MainViewModel.Feed.PODCASTS in refreshing,
            onRefresh = { viewModel.refresh(MainViewModel.Feed.PODCASTS) },
            pullState = scroll.podcastPull,
            contentPadding = listPadding,
        )
        TAB_RADIO -> selectedMoodGenre?.let { category ->
            MoodGenrePlaylistsScreen(
                title = category.title,
                state = moodGenreShelves,
                listState = scroll.moodGenre,
                onItemClick = { item ->
                    item.videoId?.let { videoId ->
                        pageActions.playRadio(
                            Song(
                                videoId = videoId,
                                title = item.title,
                                artist = InnertubeParser.artistFromSubtitle(item.subtitle),
                                thumbnailUrl = item.thumbnailUrl,
                            ),
                            QueueSource(
                                category.title,
                                PlaybackSourceType.EXPLORE,
                                category.browseId,
                            ),
                        )
                    } ?: item.browseId?.let { browseId ->
                        viewModel.openDetail(
                            browseId = browseId,
                            title = item.title,
                            subtitle = item.subtitle,
                            thumbnailUrl = item.thumbnailUrl,
                        )
                    }
                },
                onRetry = { viewModel.openMoodGenre(category) },
                contentPadding = listPadding,
            )
        } ?: RadioScreen(
            state = exploreState,
            listState = scroll.radio,
            flowItem = inputs.flowTile,
            onFlowClick = { sheets.showFlow = true },
            seeds = inputs.radioSeeds,
            onSeedClick = { item ->
                val videoId = item.videoId
                if (videoId != null) {
                    pageActions.startRadio(
                        Song(
                            videoId = videoId,
                            title = item.title,
                            artist = InnertubeParser.artistFromSubtitle(item.subtitle),
                            thumbnailUrl = item.thumbnailUrl,
                        ),
                    )
                }
            },
            onStationClick = viewModel::openMoodGenre,
            onGenresClick = { nav.showGenres = true },
            onStartStation = { nav.selectedTab = TAB_SEARCH },
            onRetry = viewModel::loadExplore,
            refreshing = MainViewModel.Feed.EXPLORE in refreshing,
            onRefresh = { viewModel.refresh(MainViewModel.Feed.EXPLORE) },
            pullState = scroll.explorePull,
            contentPadding = listPadding,
            mixes = radioMixes,
            onMixClick = pageActions.playMix,
            onMixLongPress = pageActions.onShelfLongPress,
        )
        TAB_SEARCH -> SearchScreen(
            query = query,
            onQueryChange = viewModel::onQueryChange,
            filter = filter,
            currentSong = player.song,
            isPlaying = player.isPlaying,
            onFilterChange = viewModel::onFilterChange,
            // The podcasts filter goes with podcasts: a pill
            // that only ever answers "nothing" is noise. The
            // Unreleased filter goes with the setting that turns
            // the section on: it answers from the public tracker
            // directory, which is off unless asked for.
            availableFilters = when {
                // Spotify's catalogue has no videos and no
                // shows, so a pill for either would be a pill
                // that answers from somewhere else.
                searchSource == SearchSource.SPOTIFY ->
                    com.music.bitchord.data.model.SearchFilter.entries.filter {
                        it != com.music.bitchord.data.model.SearchFilter.VIDEOS &&
                            it != com.music.bitchord.data.model.SearchFilter.PODCASTS &&
                            // An account's YouTube library isn't Spotify's.
                            it != com.music.bitchord.data.model.SearchFilter.LIBRARY
                    }
                // Apple's catalogue is the same shape: no videos, no shows,
                // no account library behind these rows.
                searchSource == SearchSource.APPLE ->
                    com.music.bitchord.data.model.SearchFilter.entries.filter {
                        it != com.music.bitchord.data.model.SearchFilter.VIDEOS &&
                            it != com.music.bitchord.data.model.SearchFilter.PODCASTS &&
                            it != com.music.bitchord.data.model.SearchFilter.LIBRARY
                    }
                podcastsEnabled -> com.music.bitchord.data.model.SearchFilter.entries
                else -> com.music.bitchord.data.model.SearchFilter.entries
                    .filter { it != com.music.bitchord.data.model.SearchFilter.PODCASTS }
            }.filter {
                // Off is off: the pill is not offered, so the section
                // cannot be reached from the search page at all.
                it != com.music.bitchord.data.model.SearchFilter.UNRELEASED || unreleasedEnabled
            },
            results = results,
            loadingMore = searchLoadingMore,
            onLoadMore = viewModel::loadMoreSearchResults,
            listState = scroll.search,
            scrollResetTrigger = searchScrollReset,
            focusRequested = searchFocusRequested,
            onFocusHandled = { searchFocusRequested = false },
            // Search hits are alternatives to each other, not a running
            // order — play the one tapped and build a station from it.
            onSongClick = { songs, index ->
                songs.getOrNull(index)?.let { song ->
                    viewModel.recordEntity(SearchHistoryEntity(
                        id = song.videoId,
                        title = song.title,
                        subtitle = song.artist.ifEmpty { "" },
                        artworkUrl = song.thumbnailUrl,
                        entityType = EntityType.TRACK,
                    ))
                    pageActions.playRadio(song, QueueSource(inputs.searchLabel, PlaybackSourceType.SEARCH))
                }
            },
            onSongLongPress = pageActions.openSongMenu,
            onSongSwipe = pageActions.onSongSwipe,
            onTopResultPlay = { song ->
                viewModel.recordEntity(SearchHistoryEntity(
                    id = song.videoId,
                    title = song.title,
                    subtitle = song.artist.ifEmpty { "" },
                    artworkUrl = song.thumbnailUrl,
                    entityType = EntityType.TRACK,
                ))
                pageActions.playRadio(song, QueueSource(inputs.searchLabel, PlaybackSourceType.SEARCH))
            },
            onTopResultPlaylist = { song ->
                viewModel.recordEntity(SearchHistoryEntity(
                    id = song.videoId,
                    title = song.title,
                    subtitle = song.artist.ifEmpty { "" },
                    artworkUrl = song.thumbnailUrl,
                    entityType = EntityType.TRACK,
                ))
                viewModel.loadPlaylists()
                sheets.playlistPick.songs = listOf(song)
                sheets.playlistPick.title = null
                sheets.playlistPick.artwork = null
            },
            onBrowseClick = { item ->
                if (item.browseId.startsWith("itunes:")) {
                    val collectionId = item.browseId.removePrefix("itunes:")
                    nav.itunesPodcastId = collectionId
                    viewModel.openItunesPodcast(collectionId)
                    return@SearchScreen
                }
                viewModel.recordEntity(SearchHistoryEntity(
                    id = item.browseId ?: "",
                    title = item.title,
                    subtitle = item.subtitle.ifBlank { "" },
                    artworkUrl = item.thumbnailUrl,
                    entityType = when (item.type) {
                        BrowseType.ALBUM -> EntityType.ALBUM
                        BrowseType.ARTIST -> EntityType.ARTIST
                        BrowseType.PLAYLIST -> EntityType.PLAYLIST
                        else -> EntityType.TRACK
                    },
                ))
                viewModel.openDetail(
                    browseId = item.browseId,
                    title = item.title,
                    subtitle = item.subtitle,
                    thumbnailUrl = item.thumbnailUrl,
                    type = item.type,
                )
            },
            onBrowseLongPress = { item ->
                // A search row does say what it is, so its own type is
                // better than what the browse id can be read to mean.
                if (item.type != BrowseType.ARTIST) {
                    pageActions.openBrowseMenu(
                        BrowseTarget(
                            browseId = item.browseId,
                            title = item.title,
                            subtitle = item.subtitle,
                            thumbnailUrl = item.thumbnailUrl,
                            type = item.type,
                            downloadId = pageActions.downloadIdFor(item.browseId),
                        ),
                    )
                }
            },
            history = searchHistory,
            suggestions = searchSuggestions,
            typeaheadResults = viewModel.typeaheadResults.collectAsStateWithLifecycle().value,
            onSubmit = viewModel::submitSearch,
            // Suggestions land in search history via searchFor → recordSearch.
            // History items (onHistoryClick) navigate/play without re-logging.
            onSuggestionClick = viewModel::searchFor,
            onHistoryClick = { entity ->
                // Tap a history entity: navigate to it or play it directly.
                // Do NOT recordEntity here — tapping an existing history item
                // must not update its timestamp and push it to the top.
                when (entity.entityType) {
                    EntityType.TRACK -> {
                        // Play the track by its video id
                        pageActions.playRadio(
                            com.music.bitchord.data.model.Song(
                                videoId = entity.id,
                                title = entity.title,
                                artist = entity.subtitle,
                                thumbnailUrl = entity.artworkUrl,
                            ),
                            QueueSource(entity.title, PlaybackSourceType.SEARCH),
                        )
                    }
                    EntityType.ALBUM, EntityType.ARTIST, EntityType.PLAYLIST -> {
                        viewModel.openDetail(
                            browseId = entity.id,
                            title = entity.title,
                            subtitle = entity.subtitle,
                            thumbnailUrl = entity.artworkUrl,
                        )
                    }
                }
            },
            onHistoryRemove = viewModel::removeSearch,
            onHistoryClear = viewModel::clearSearchHistory,
            onTypeaheadLongPress = pageActions.openSongMenu,
            contentPadding = listPadding,
            topPadding = topBarContentPadding(),
            // The field is in the top bar; see the bar's accessory.
            showField = false,
            // The settings page's own two-state selector, so the
            // app has one look for "pick one of these".
            sourceSwitcher = {
                SegmentedControl(
                    options = listOf(
                        stringResource(R.string.search_source_youtube),
                        stringResource(R.string.search_source_spotify),
                        stringResource(R.string.search_source_apple),
                        stringResource(R.string.library),
                    ),
                    selectedIndex = searchSource.ordinal,
                    onSelect = { index -> pageActions.onSearchSourceChange(SearchSource.entries[index]) },
                )
            },
            searchingLibrary = searchSource == SearchSource.LIBRARY,
            libraryResults = libraryResults,
            // The Unreleased section: the artists whose trackers hold
            // tracks that have not been released. Off unless the setting
            // says otherwise, and then the pill is not offered at all.
            unreleased = if (unreleasedEnabled) unreleasedSearch else null,
            onUnreleasedArtistClick = { artist -> viewModel.openUnreleasedArtist(artist) },
            onUnreleasedTrackLongPress = { song -> pageActions.openSongMenu(song) },
            unreleasedSavedIds = unreleasedCatalogue.map { it.id }.toSet(),
            onUnreleasedTrackClick = { songs, index ->
                pageActions.playFrom(
                    songs,
                    index,
                    QueueSource(
                        context.getString(R.string.unreleased_tracks),
                        PlaybackSourceType.BROWSE,
                        "unreleased:search",
                    ),
                )
            },
            // The same queue opening the Local Music folder and
            // tapping the row there would give.
            onLibrarySongClick = { songs, index ->
                pageActions.playFrom(
                    songs,
                    index,
                    QueueSource(
                        context.getString(R.string.local_music),
                        PlaybackSourceType.BROWSE,
                        "local:all",
                    ),
                )
            },
        )
        else -> LibraryScreen(
            signedIn = signedIn,
            state = libraryState,
            listState = scroll.library,
            // The segment is the caller's, so opening a playlist
            // over this page and coming back finds it where it
            // was left.
            segment = librarySegment,
            onSegmentChange = { librarySegment = it },
            onShelfItemClick = pageActions.onLibraryItemClick,
            // Every shelf here has a menu behind it now — the account's
            // own playlists get rename and delete on top of what a saved
            // album or a Liked Music card gets. Holding an artist still
            // does nothing; see [onBrowseLongPress].
            onShelfItemLongPress = pageActions.onBrowseLongPress,
            onNewPlaylist = { sheets.creatingPlaylist = true },
            // The bar's "+" makes a folder of the listener's own
            // rather than a playlist on somebody's account: it
            // belongs to the device and works signed out.
            onNewFolder = { sheets.creatingFolder = true },
            folders = inputs.folderItems,
            onShowAll = { shelf -> sheets.libraryShowAll = shelf },
            replay = {
                if (libraryReplayVisible) {
                    LibraryReplayEntry(
                        cards = inputs.replayCards,
                        loading = replay.loading,
                        holder = account?.name.orEmpty(),
                        memberSince = replay.memberSince,
                        onOpenReplay = { page ->
                            nav.replayLandingPage = page
                            nav.showReplay = true
                        },
                    )
                }
            },
            onSignIn = { sheets.webSession = WebSessionMode.SIGN_IN },
            onRetry = viewModel::loadLibrary,
            refreshing = MainViewModel.Feed.LIBRARY in refreshing,
            onRefresh = { viewModel.refresh(MainViewModel.Feed.LIBRARY) },
            pullState = scroll.libraryPull,
            contentPadding = listPadding,
            links = libraryLinks(),
            // Each list remembered against what it is built from, so an
            // unchanged Library is handed the same instances and can skip.
            deviceItems = libraryDeviceItems(inputs.downloadedReleasesState.value),
            // Imported playlists and saves from the other catalogues are
            // library playlists, not device files. They belong on the
            // Playlists shelf; only downloads and folders stay On Device.
            savedPlaylists = remember(inputs.localPlaylistItems, inputs.savedPlaylistItems) {
                inputs.savedPlaylistItems + inputs.localPlaylistItems
            },
            savedAlbums = inputs.savedAlbumItems,
            // The listener's own catalogue of unreleased tracks: a segment of
            // its own, beside the folders and the downloads, because a tracker
            // row is none of those things — it is a row somebody else keeps.
            // The segment stays while the catalogue has anything in it, even
            // if the search switch is off: a track that was kept should not
            // become unreachable.
            showUnreleasedSegment = unreleasedEnabled || unreleasedCatalogue.isNotEmpty(),
            unreleasedTracks = unreleasedCatalogue,
            onUnreleasedTrackClick = { song, index ->
                val songs = unreleasedCatalogue.map { it.toSong() }
                val at = songs.indexOfFirst { it.videoId == song.videoId }.takeIf { it >= 0 } ?: index
                pageActions.playFrom(
                    songs,
                    at,
                    QueueSource(
                        context.getString(R.string.unreleased_tracks),
                        PlaybackSourceType.BROWSE,
                        "unreleased:catalogue",
                    ),
                )
            },
            onUnreleasedTrackLongPress = { song -> pageActions.openSongMenu(song) },
            podcastShelves = remember(podcastsEnabled, podcastLikedShelf, podcastLaterShelf) {
                if (podcastsEnabled) {
                    listOfNotNull(podcastLikedShelf, podcastLaterShelf)
                } else {
                    emptyList()
                }
            },
        )
    }
}

/**
 * The pages' content padding: [top] for the frosted bar, and room for the
 * floating bars below, read from [bottom] each time it is asked for, so a
 * change in the bars' height reaches the layouts that use it without
 * recomposing whoever holds this. Horizontal padding is none.
 */
@Stable
private class BarsContentPadding(
    private val top: Dp,
    private val bottom: () -> Dp,
) : PaddingValues {
    override fun calculateLeftPadding(layoutDirection: LayoutDirection): Dp = 0.dp
    override fun calculateRightPadding(layoutDirection: LayoutDirection): Dp = 0.dp
    override fun calculateTopPadding(): Dp = top
    override fun calculateBottomPadding(): Dp = bottom()
}

/**
 * When two tops of the detail stack are the same page to the app root: the
 * same page, with the same title, type and artwork. Those, and whether a page
 * is open at all, are all [BitChordApp] reads off it. The songs, the
 * continuation and the suggestions change with every page that arrives, and
 * only the page itself draws them.
 */
private object DetailHeadPolicy : SnapshotMutationPolicy<DetailPage?> {
    override fun equivalent(a: DetailPage?, b: DetailPage?): Boolean =
        a === b || (
            a != null && b != null &&
                a.browseId == b.browseId &&
                a.title == b.title &&
                a.type == b.type &&
                a.thumbnailUrl == b.thumbnailUrl
            )
}

/**
 * When two party states are the same to the app root: the same membership
 * and lock, and the same track started by the same member with the same
 * AutoPlay setting. That is all [BitChordApp] reads off the party. The
 * playhead, the clock and when each member was last seen change with every
 * frame the server sends, and the player reads those for itself.
 */
private object PartyHeadPolicy : SnapshotMutationPolicy<ListenTogether.State> {
    override fun equivalent(a: ListenTogether.State, b: ListenTogether.State): Boolean =
        a === b || (
            a.inParty == b.inParty &&
                a.controlsLocked == b.controlsLocked &&
                a.playback.autoplayEnabled == b.playback.autoplayEnabled &&
                a.playback.track?.videoId == b.playback.track?.videoId &&
                a.playback.startedBy == b.playback.startedBy &&
                a.playback.startedByName == b.playback.startedByName &&
                a.members.size == b.members.size &&
                a.members.indices.all {
                    a.members[it].memberId == b.members[it].memberId &&
                        a.members[it].displayName == b.members[it].displayName
                }
            )
}

/**
 * One [LazyListState] per detail page on the navigation stack — see where
 * [BitChordApp] makes it for why one state cannot be shared.
 *
 * A class rather than the bare MutableMap it was so that [PageInputs]' [Stable]
 * is honest: nothing here is a public mutable property composition could read
 * and miss a change to. [forPage] hands out the same state for a page for as
 * long as it stays on the stack, and that is all a reader can ask of it.
 */
private class DetailListStates {
    private val states = mutableMapOf<String, LazyListState>()

    fun forPage(browseId: String): LazyListState = states.getOrPut(browseId) { LazyListState() }

    /** Forgets the pages no longer on the stack. */
    fun keepOnly(browseIds: Set<String>) {
        states.keys.retainAll(browseIds)
    }
}

/**
 * Everything [RootPage] needs from [BitChordApp], as one value.
 *
 * Built where the page lambda is, and passed in whole: one capture for that
 * lambda and one parameter for the page instead of sixty. A data class, so
 * the compiler compares it by its fields — each a stable state holder, a
 * remembered lambda or a plain value — and a page whose inputs are all the
 * same instances as last time is skipped exactly as before. Marked
 * [Stable] because some fields (the view model, the List-typed values, the
 * holders) are not inferred stable; without it the compiler compares the
 * whole value by identity, and a value rebuilt on every root recomposition
 * would recompose the page every time. The contract holds field by field:
 * every field is a val; the holders ([RootNav], [RootSheets], [PlayerReads],
 * [DetailListStates], ...) are the same instances for the root's lifetime
 * and expose only snapshot state or nothing readable; the lists are
 * remembered against what they are built from; and there are no function
 * references (see [PageActions]), whose equality ignores what they capture.
 * Collected and
 * saved state is carried as its [androidx.compose.runtime.State] /
 * [androidx.compose.runtime.MutableState] rather than its value, so every
 * read inside the page, callbacks included, is of the current value.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Stable
private data class PageInputs(
    val scroll: PageScrollStates,
    val viewModel: MainViewModel,
    val scope: kotlinx.coroutines.CoroutineScope,
    val player: com.music.bitchord.playback.PlayerReads,
    val nav: RootNav,
    val sheets: RootSheets,
    val podcastUi: PodcastUiState,
    val replay: com.music.bitchord.ui.replay.ReplayState,
    val pageActions: PageActions,
    val detailListStates: DetailListStates,
    val downloadedReleasesState: androidx.compose.runtime.State<List<com.music.bitchord.download.SavedCollection>>,
    val flowTile: ShelfItem?,
    val folderItems: List<ShelfItem>,
    val homeFlowLeading: ShelfItem?,
    val listPadding: PaddingValues,
    val localPlaylistItems: List<ShelfItem>,
    val savedPlaylistItems: List<ShelfItem>,
    val savedAlbumItems: List<ShelfItem>,
    val quickPicksSongsState: androidx.compose.runtime.State<List<Song>>,
    val radioSeeds: List<ShelfItem>,
    val replayCards: List<com.music.bitchord.ui.replay.ReplayHeroCard>,
    val songSort: SongSort,
    val windowWidth: Dp,
    val quickPicksLabel: String,
    val searchLabel: String,
    val accountState: androidx.compose.runtime.State<com.music.bitchord.data.model.Account?>,
    val audiobooksState: androidx.compose.runtime.State<UiState<List<Audiobook>>>,
    val detailStackState: androidx.compose.runtime.State<List<DetailPage>>,
    val filterState: androidx.compose.runtime.State<com.music.bitchord.data.model.SearchFilter>,
    val flowQueueState: androidx.compose.runtime.State<UiState<List<Song>>>,
    val flowStatusState: androidx.compose.runtime.State<com.music.bitchord.data.flow.FlowStatus>,
    val itunesEpisodesState: androidx.compose.runtime.State<UiState<List<Song>>>,
    val libraryReplayVisibleState: androidx.compose.runtime.State<Boolean>,
    val likeStatusesState: androidx.compose.runtime.State<Map<String, com.music.bitchord.data.model.LikeStatus>>,
    val offlineActiveState: androidx.compose.runtime.State<Boolean>,
    val podcastsEnabledState: androidx.compose.runtime.State<Boolean>,
    val queryState: androidx.compose.runtime.State<String>,
    val refreshingState: androidx.compose.runtime.State<Set<MainViewModel.Feed>>,
    val savedCollectionsState: androidx.compose.runtime.State<Map<String, com.music.bitchord.download.SavedCollection>>,
    val searchSourceState: androidx.compose.runtime.State<SearchSource>,
    val selectedMoodGenreState: androidx.compose.runtime.State<com.music.bitchord.data.model.MoodGenre?>,
    val signedInState: androidx.compose.runtime.State<Boolean>,
    val webdavUrlState: androidx.compose.runtime.State<String>,
    val homeWithFlowState: androidx.compose.runtime.State<UiState<List<HomeShelf>>>,
    val activeJamInviteCodeState: androidx.compose.runtime.MutableState<String?>,
    val activeJamInviteServerState: androidx.compose.runtime.MutableState<String?>,
    val audiobookQueryState: androidx.compose.runtime.MutableState<String>,
    val librarySegmentState: androidx.compose.runtime.MutableState<LibrarySegment>,
    val podcastSortNewestState: androidx.compose.runtime.MutableState<Boolean>,
    val searchFocusRequestedState: androidx.compose.runtime.MutableState<Boolean>,
    val signInBannerDismissedState: androidx.compose.runtime.MutableState<Boolean>,
)

/**
 * The scroll and pull-to-refresh state of every page [RootPage] draws.
 *
 * Remembered in [BitChordApp], not in the page: AnimatedContent composes a
 * page per slot and drops the slot when the page is left, so a list state
 * remembered inside one would reset its scroll on every visit. A data class
 * of stable states, compared by identity of each, so the value rebuilt on
 * each recomposition is equal to the last.
 */
@OptIn(ExperimentalMaterial3Api::class)
private data class PageScrollStates(
    val home: LazyListState,
    val explore: LazyListState,
    val moodGenre: LazyListState,
    val radio: LazyListState,
    val podcast: LazyListState,
    val library: LazyListState,
    val search: LazyListState,
    val quickPicks: LazyListState,
    val continueListening: LazyListState,
    val history: LazyListState,
    val flow: LazyListState,
    val replay: LazyListState,
    val libraryShowAll: androidx.compose.foundation.lazy.grid.LazyGridState,
    val homePull: androidx.compose.material3.pulltorefresh.PullToRefreshState,
    val explorePull: androidx.compose.material3.pulltorefresh.PullToRefreshState,
    val podcastPull: androidx.compose.material3.pulltorefresh.PullToRefreshState,
    val libraryPull: androidx.compose.material3.pulltorefresh.PullToRefreshState,
)

/**
 * What the root's pages can do: play, queue and start radio from what
 * they show, open the track and collection menus, and answer the small
 * questions a row asks (is this on the device, what song is this card).
 * [BitChordApp] owns every one of them; they travel to the page as one
 * value instead of twenty-one captures.
 *
 * A data class of function values, so it is stable and compared by its
 * fields: rebuilt on each recomposition, it is still equal to the last one
 * while the root hands over the same remembered lambdas (see
 * [TrackListActions]).
 */
private data class PageActions(
    val playFrom: (List<Song>, Int, QueueSource) -> Unit,
    val playRadio: (Song, QueueSource) -> Unit,
    val startRadio: (Song) -> Unit,
    val startFlow: (shuffled: Boolean) -> Unit,
    val playQuickPicks: (Boolean) -> Unit,
    val playWithResume: (List<Song>, Int) -> Unit,
    val playBrowsePage: (DetailPage, List<Song>, Int?) -> Unit,
    val playBrowsePageShuffled: (DetailPage, List<Song>) -> Unit,
    val playOfflineLibrary: (Song, QueueSource) -> Unit,
    val onSongSwipe: (Song) -> Unit,
    val openSongMenu: (Song) -> Unit,
    val openHistorySongMenu: (Song) -> Unit,
    val openBrowseMenu: (BrowseTarget) -> Unit,
    val onBrowseLongPress: (ShelfItem) -> Unit,
    val onShelfLongPress: (ShelfItem) -> Unit,
    val playMix: (ShelfItem) -> Unit,
    val onLibraryItemClick: (ShelfItem) -> Unit,
    val isOnDevice: (String) -> Boolean,
    val shelfSong: (ShelfItem) -> Song?,
    val downloadIdFor: (String?) -> String?,
    val showQueueNotice: (String) -> Unit,
    val onSearchSourceChange: (SearchSource) -> Unit,
    val setReplayPeriod: (com.music.bitchord.data.stats.ReplayPeriod) -> Unit,
    val openByName: (browseId: String?, name: String, subtitle: String?, type: BrowseType, artwork: String?) -> Unit,
    val smartDownloadPodcast: (anchor: Song?) -> Unit,
    val uploadToWebDav: (songs: List<Song>) -> Unit,
)

/**
 * A release's Play or Shuffle button asking for shuffle on the queue it is
 * about to start. Call it right before that play: `playFrom` takes the request
 * and applies it only once the play is accepted, so a play refused because
 * the party host has the controls, or because there is no controller yet,
 * leaves the listener's shuffle and its saved order as they were.
 */
private fun setShuffleForNextQueue(on: Boolean) {
    QueueShuffle.requestForNextQueue(on)
}

/**
 * What [RootOverlays]' menus can do with a list of tracks: play it, queue it
 * next or last, download it, or first fetch the tracks behind an album or
 * playlist. They travel together from [BitChordApp], which owns them.
 *
 * A data class of function values, so it is stable and compared by its
 * fields: built afresh at the call site on each recomposition, it is still
 * equal to the last one while the root hands over the same (remembered)
 * lambdas, and RootOverlays can skip exactly as it did when they were five
 * separate parameters.
 */
private data class TrackListActions(
    val play: (List<Song>, Int) -> Unit,
    val addToQueue: (List<Song>) -> Unit,
    val playNext: (List<Song>) -> Unit,
    val download: (List<Song>, DownloadTarget?) -> Unit,
    /** The Cached songs folder's download: the cache's own copies, saved from disk. */
    val downloadFromCache: (List<Song>) -> Unit,
    val withBrowseSongs: (BrowseTarget, (List<Song>) -> Unit) -> Unit,
    /** Claims a new play request, invalidating earlier ones; see [latestPlayRequestOnly]. */
    val beginPlayRequest: () -> Int,
    /** The newest play request's token. */
    val currentPlayRequest: () -> Int,
)

/**
 * Everything [BitChordApp] draws over both shells: the track and collection
 * menus, the pickers, the notices, the sign-in pages and the alerts.
 *
 * Its own composable rather than the tail of the root's content lambda: that
 * lambda captures every local it mentions, and dex can call a constructor no
 * more than 254 arguments wide (see `tools/check_constructor_widths.py`). The
 * state only these overlays read is collected here, so it is not part of the
 * root's capture set at all. Called after the shells, so drawn over them,
 * exactly as it was when this was inline.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RootOverlays(
    sheets: RootSheets,
    viewModel: MainViewModel,
    scope: kotlinx.coroutines.CoroutineScope,
    hazeState: HazeState,
    podcastUi: PodcastUiState,
    songMenuBody: @Composable (Song, SongActionsPresentation) -> Unit,
    detail: DetailPage?,
    songSort: SongSort,
    signedIn: () -> Boolean,
    updateNotice: AppUpdateChecker.UpdateInfo?,
    announcement: com.music.bitchord.data.AppAnnouncements.Announcement?,
    localPlaylists: List<com.music.bitchord.data.spotify.LocalPlaylist>,
    showListenTogetherMembers: Boolean,
    onDismissListenTogetherMembers: () -> Unit,
    onManageListenTogether: () -> Unit,
    onSignedIn: () -> Unit,
    onOpenSettings: () -> Unit,
    showQueueNotice: (String) -> Unit,
    tracks: TrackListActions,
    smartDownloadPodcast: (Song?) -> Unit,
    /** Opens a track's menu — the sheet every other song's hold opens. */
    onOpenSongMenu: (Song) -> Unit,
) {
    val context = LocalContext.current
    // The artist's unreleased tracks, when one is open.
    val unreleasedArtist by viewModel.unreleasedArtist.collectAsStateWithLifecycle()
    val listenBrainzToken by AppSettings.listenBrainzToken.collectAsStateWithLifecycle()
    val googleAccounts by viewModel.googleAccounts.collectAsStateWithLifecycle()
    val activeAccountId by viewModel.activeAccountId.collectAsStateWithLifecycle()
    val activeProfileId by viewModel.activeProfileId.collectAsStateWithLifecycle()
    val playlists by viewModel.playlists.collectAsStateWithLifecycle()
    val playlistsLoading by viewModel.playlistsLoading.collectAsStateWithLifecycle()
    // ---- Album / playlist detail ----
    // The artist's unreleased tracks, over whatever page asked for them.
    // A row whose tracker link names audio plays here like any other queue
    // row; a row that only has a news link or a picture stays a link.
    //
    // Drawn before the track menu rather than after it: holding a row here
    // opens that menu, and a menu drawn under this card would be a menu the
    // listener cannot see.
    if (unreleasedArtist != com.music.bitchord.data.unreleased.UnreleasedArtistState.Idle) {
        UnreleasedTracksOverlay(
            state = unreleasedArtist,
            onSelectTab = viewModel::selectUnreleasedTab,
            onLoadMore = viewModel::loadMoreUnreleasedTracks,
            onQueryChange = viewModel::searchUnreleasedTab,
            onPlayTracks = { songs, index -> tracks.play(songs, index) },
            onTrackLongPress = onOpenSongMenu,
            onOpenLink = { url -> openUnreleasedLink(context, url) },
            onDismiss = viewModel::closeUnreleasedArtist,
        )
    }

    // ---- Track actions ----
    // One body for every frame of the track menu: hung off the ⋮ that was
    // tapped, and the popup a held row lifts into. Every callback below is
    // the same in either; only the frame differs. The player's own
    // three-dot menu is not here: it hangs off the button, in the player's
    // window, so it is drawn with the player.
    AnchoredItemMenu(
        item = sheets.songMenu.song?.takeIf { sheets.songMenu.origin == null && !sheets.songMenu.fromPlayer },
        anchorInWindow = { sheets.songMenu.anchor },
        onDismiss = { sheets.songMenu.song = null },
    ) { song ->
        MenuHeader(title = song.title, subtitle = song.artist)
        songMenuBody(song, SongActionsPresentation.Menu)
    }
    // Drawn over everything, tab bar and mini player included, and kept
    // composed through its own exit — so it is not gated on songMenu.song.
    HeldContextMenu(
        item = sheets.songMenu.song,
        held = sheets.songMenu.origin,
        hazeState = hazeState,
        onDismiss = { sheets.songMenu.song = null },
        // Tapping the lifted track opens its album, as Apple Music's does.
        onPreviewClick = { song ->
            song.albumId?.let { id ->
                sheets.songMenu.song = null
                viewModel.openDetail(id, song.albumName ?: song.title, song.artist, song.thumbnailUrl, BrowseType.ALBUM)
            }
        },
    ) { song ->
        songMenuBody(song, SongActionsPresentation.Menu)
    }
    if (sheets.showJamesDsp) {
        com.music.bitchord.ui.screens.JamesDspSheet(
            onDismiss = { sheets.showJamesDsp = false },
        )
    }
    if (showListenTogetherMembers) {
        ListenTogetherMembersSheet(
            hazeState = hazeState,
            onDismiss = onDismissListenTogetherMembers,
            onManage = onManageListenTogether,
        )
    }
    // A closed menu forgets where it was held, so whatever opens it next
    // — the ⋮, the player — starts from the sheet.
    LaunchedEffect(sheets.songMenu.song == null) {
        if (sheets.songMenu.song == null) {
            sheets.songMenu.origin = null
            sheets.songMenu.fromQueue = false
            sheets.songMenu.queueAnchor = null
        }
    }
    // A playlist or folder being renamed, handed over by its menu: the
    // frosted card every text prompt in the app uses.
    sheets.rename?.let { request ->
        var name by remember(request) { mutableStateOf(request.current) }
        val close = { sheets.rename = null }
        val newName = name.trim()
        val changed = newName.isNotEmpty() && newName != request.current
        BackHandler(onBack = close)
        com.music.bitchord.ui.components.TextValueAlert(
            hazeState = hazeState,
            title = request.heading,
            message = "",
            placeholder = request.current,
            value = name,
            onValueChange = { name = it },
            onSave = {
                if (changed) {
                    close()
                    request.save(newName)
                }
            },
            onDismiss = close,
            saveEnabled = changed,
        )
    }
    // Flow save asks for a name instead of stamping "Flow — Flow".
    if (sheets.showFlowSave) {
        com.music.bitchord.ui.screens.FlowSaveDialog(
            initial = sheets.flowSaveName,
            onDismiss = { sheets.showFlowSave = false },
            onConfirm = { name ->
                sheets.showFlowSave = false
                viewModel.saveFlow(name)
            },
        )
    }

    // ---- Podcast episode ----
    // What can be done to an episode. Not the track menu: an episode has
    // no rating, no playlist and no source, so the rows that would mean
    // nothing there are not here.
    val dismissEpisodeMenu = { podcastUi.episodeMenu = null }
    AnchoredItemMenu(
        item = podcastUi.episodeMenu,
        anchorInWindow = { podcastUi.episodeMenuAnchor },
        onDismiss = dismissEpisodeMenu,
    ) { episode ->
        val dismiss = dismissEpisodeMenu
        MenuHeader(title = episode.title, subtitle = episode.artist)
        PodcastEpisodeSheet(
            episode = episode,
            isLiked = viewModel.isEpisodeLiked(episode.videoId),
            isLater = viewModel.isEpisodeLater(episode.videoId),
            isInContinueListening = viewModel.isEpisodeInContinueListening(episode.videoId),
            onDownload = {
                dismiss()
                Downloads.enqueue(context, episode, "Podcast")
            },
            onSmartDownload = {
                dismiss()
                smartDownloadPodcast(episode)
            },
            onToggleLike = {
                dismiss()
                viewModel.toggleEpisodeLiked(episode)
            },
            onToggleLater = {
                dismiss()
                viewModel.toggleEpisodeLater(episode)
            },
            onRemoveFromContinueListening = {
                dismiss()
                viewModel.removeRecentEpisode(episode.videoId)
                Toast.makeText(
                    context,
                    R.string.continue_listening_removed,
                    Toast.LENGTH_SHORT,
                ).show()
            },
        )
    }

    // ---- Download manager ----
    // The batch view of what the top-bar indicator is counting. Dismissing
    // it is what marks the batch seen, and marking it on the way *out*
    // rather than on the way in is deliberate: it is the outcome the user is
    // signing off on, and while the sheet is up there may not be one yet.
    val closeDownloadManager = {
        sheets.showDownloadManager = false
        DownloadSession.markSeen()
    }
    AppSheet(item = Unit.takeIf { sheets.showDownloadManager }, onDismiss = closeDownloadManager) {
        DownloadManagerSheet(onDismiss = closeDownloadManager)
    }

    // ---- Add to playlist / new playlist ----
    // One sheet for both, because they are one decision: the list of
    // playlists with a way to make another. `creatingPlaylist` opens it
    // straight onto the form, which is what the Library tile means.
    // Kept by the sheet through its exit, so the tracks and the release's
    // name don't drop out from under it as it slides away.
    val playlistPickRequest = if (sheets.playlistPick.songs != null || sheets.creatingPlaylist) {
        PlaylistPickRequest(
            songs = sheets.playlistPick.songs.orEmpty(),
            title = sheets.playlistPick.title,
            artwork = sheets.playlistPick.artwork,
        )
    } else {
        null
    }
    val dismissPlaylistPick = {
        sheets.playlistPick.songs = null
        sheets.playlistPick.title = null
        sheets.playlistPick.artwork = null
        sheets.creatingPlaylist = false
    }
    AppSheet(item = playlistPickRequest, onDismiss = dismissPlaylistPick) { request ->
        val target = request.songs
        val dismiss = dismissPlaylistPick
        // Asked when a form submits, not when it was drawn: a form still on
        // screen for the sheet's exit must not add or create anything.
        val stillOpen = { sheets.playlistPick.songs != null || sheets.creatingPlaylist }
        PlaylistPickerSheet(
            playlists = playlists,
            loading = playlistsLoading,
            tracks = target,
            collectionTitle = request.title,
            collectionThumbnailUrl = request.artwork,
            startCreating = target.isEmpty(),
            onAdd = onAdd@{ picked ->
                if (!stillOpen()) return@onAdd
                when (target.size) {
                    // One track: the ordinary row.
                    1 -> viewModel.addToPlaylists(picked, target.first()) { added, alreadyThere, failed ->
                        // One line for the whole batch, saying the
                        // outcome that matters most: what went in, else
                        // that it was all there already, else that it
                        // didn't work.
                        showQueueNotice(
                            when {
                                added > 1 -> context.resources.getQuantityString(
                                    R.plurals.added_to_playlists_notice, added, added,
                                )
                                added == 1 -> context.getString(R.string.song_added_to_playlist)
                                alreadyThere > 0 && failed == 0 ->
                                    context.getString(R.string.song_already_in_playlist)
                                else -> context.getString(R.string.failed)
                            },
                        )
                    }
                    // A whole release: every track of it, filed.
                    else -> viewModel.addSongsToPlaylists(picked, target) { added, tracks, _, failed ->
                        showQueueNotice(
                            when {
                                added > 0 && tracks > 0 -> context.resources.getQuantityString(
                                    R.plurals.added_tracks_to_playlists_notice, tracks, tracks, added,
                                )
                                failed > 0 -> context.getString(R.string.failed)
                                else -> context.getString(R.string.song_already_in_playlist)
                            },
                        )
                    }
                }
                dismiss()
            },
            onCreate = onCreate@{ title, privacy ->
                if (!stillOpen()) return@onCreate
                when (target.size) {
                    1 -> viewModel.createPlaylist(title, privacy, target.first())
                    else -> viewModel.createPlaylistWithVideoIds(
                        title,
                        privacy,
                        target.mapNotNull { it.videoId },
                        target,
                    )
                }
                dismiss()
            },
        )
    }

    // ---- Add to folder / new folder ----
    // The same shape as the playlist picker above, for the same reason: a
    // list of folders and a way to make another are one decision.
    // `creatingFolder` opens it straight onto the form, which is what the
    // Library bar's "+" tile means.
    val folderPickRequest = if (sheets.folderTarget != null || sheets.creatingFolder) {
        FolderPickRequest(sheets.folderTarget)
    } else {
        null
    }
    val dismissFolderPick = {
        sheets.folderTarget = null
        sheets.creatingFolder = false
    }
    AppSheet(item = folderPickRequest, onDismiss = dismissFolderPick) { request ->
        val target = request.song
        val dismiss = dismissFolderPick
        // As the playlist picker: a form showing only for the exit does nothing.
        val stillOpen = { sheets.folderTarget != null || sheets.creatingFolder }
        FolderPickerSheet(
            folders = localPlaylists.filter { it.isFolder },
            startCreating = target == null,
            onAdd = onAdd@{ picked ->
                if (!stillOpen()) return@onAdd
                target?.let { song ->
                    var added = 0
                    var alreadyThere = 0
                    var firstName = ""
                    picked.forEach { folder ->
                        if (com.music.bitchord.data.spotify.LocalPlaylistStore.addToFolder(folder.id, song)) {
                            added++
                            if (firstName.isEmpty()) firstName = folder.title
                        } else {
                            alreadyThere++
                        }
                    }
                    showQueueNotice(
                        when {
                            added > 1 -> context.getString(R.string.track_added_to_folders, added)
                            added == 1 -> context.getString(
                                R.string.track_added_to_folder,
                                firstName,
                            )
                            alreadyThere > 0 -> context.getString(R.string.track_already_in_folder)
                            else -> context.getString(R.string.failed)
                        },
                    )
                }
                dismiss()
            },
            onCreate = onCreate@{ title ->
                if (!stillOpen()) return@onCreate
                val folder = com.music.bitchord.data.spotify.LocalPlaylistStore.createFolder(title)
                target?.let { song ->
                    com.music.bitchord.data.spotify.LocalPlaylistStore.addToFolder(folder.id, song)
                }
                showQueueNotice(context.getString(R.string.folder_created))
                dismiss()
            },
        )
    }

    if (sheets.showSpotifyImportDialog) {
        BackHandler { sheets.showSpotifyImportDialog = false }
        SpotifyImportAlert(
            hazeState = hazeState,
            signedIn = signedIn(),
            onImported = { title, privacy, songs ->
                viewModel.createPlaylistWithVideoIds(
                    title,
                    privacy,
                    songs.map { it.videoId },
                    songs,
                ) { browseId, pTitle, savedLocally ->
                    showQueueNotice(
                        context.getString(
                            if (savedLocally && signedIn()) R.string.spotify_import_local_fallback
                            else R.string.spotify_import_done,
                            pTitle,
                        ),
                    )
                    browseId?.let { id ->
                        viewModel.openDetail(id, pTitle, "${songs.size} songs", songs.firstOrNull()?.thumbnailUrl)
                    }
                }
            },
            onDismiss = { sheets.showSpotifyImportDialog = false },
        )
    }

    // ---- Album / playlist actions ----
    // Opened by holding a card on any tab, or from the release page's own
    // overflow. What a track's long-press menu is to one song, this is to
    // the whole release — the queue rows above all.
    // One body for the sheet and the popup alike — see songMenuBody.
    val browseMenuBody: @Composable (BrowseTarget) -> Unit = { target ->
        // Every row here closes the menu first: the tracks may still have to
        // be fetched, and leaving the sheet up over a request nothing on it
        // reports on reads as a tap that didn't land.
        val act: ((List<Song>) -> Unit) -> () -> Unit = { action ->
            {
                sheets.browseMenu.target = null
                tracks.withBrowseSongs(target, action)
            }
        }
        // Play and Shuffle claim the play request at the tap: a fetch that
        // lands after something else started playing is dropped, rather than
        // flipping shuffle and replacing the newer queue.
        val actPlay: ((List<Song>) -> Unit) -> () -> Unit = { action ->
            {
                sheets.browseMenu.target = null
                tracks.withBrowseSongs(
                    target,
                    latestPlayRequestOnly(tracks.beginPlayRequest, tracks.currentPlayRequest, action),
                )
            }
        }
        // Whose playlist this is, asked here rather than carried in by
        // whatever opened the sheet.
        //
        // Only the playlist's own page states it (see
        // InnertubeParser.parsePlaylistOwned), so a card has to send for the
        // answer and the sheet is already up by the time it lands — hence
        // read as state rather than settled once when the target was built.
        // Rename and Delete are absent until the answer says they apply, so
        // the sheet's worst moment is a beat without them on the user's own
        // playlist, rather than offering to delete a stranger's.
        LaunchedEffect(target.browseId) {
            viewModel.resolvePlaylistOwnership(target.browseId)
        }
        // Spelt out here rather than left to MainViewModel.editablePlaylist,
        // which is the same rule over the same two lists: that reads them as
        // plain values, which is right for a click handler and invisible to
        // Compose. Both are read from collected state so this sheet actually
        // recomposes when the answer arrives.
        val ownedPlaylists by viewModel.playlistOwned.collectAsStateWithLifecycle()
        val playlist = target.browseId
            ?.takeIf { signedIn() && ownedPlaylists[it] == true }
            ?.let { id -> playlists.firstOrNull { it.browseId == id } }
        val remote = target.browseId?.startsWith("local:") == false
        val pinnedPlaylists by AppSettings.pinnedPlaylists.collectAsStateWithLifecycle()
        val pinnableId = target.browseId?.takeIf { target.type == BrowseType.PLAYLIST }
        // A folder of the listener's own, or a playlist imported onto this
        // device: renamed and deleted here, on the device, rather than on an
        // account that may not exist.
        val localFolder = target.browseId
            ?.let { com.music.bitchord.data.spotify.LocalPlaylistStore.getPlaylist(it) }
            ?.takeIf { it.isFolder || it.browseId == target.browseId }
        BrowseActionsSheet(
            // The live answer, not the one the target was built with.
            target = target.copy(playlist = playlist),
            localCollection = localFolder?.let { folder ->
                com.music.bitchord.ui.components.LocalCollectionActions(
                    title = folder.title,
                    isFolder = folder.isFolder,
                    onRename = { name ->
                        sheets.browseMenu.target = null
                        com.music.bitchord.data.spotify.LocalPlaylistStore.renamePlaylist(folder.id, name)
                        // The open page carries the old name in its header.
                        viewModel.renameLocalCollection(folder.browseId, name)
                    },
                    onDelete = {
                        sheets.browseMenu.target = null
                        com.music.bitchord.data.spotify.LocalPlaylistStore.deletePlaylist(folder.id)
                        viewModel.closeLocalCollection(folder.browseId)
                    },
                )
            },
            // Typing is a dialog's job: the menu closes and hands the name
            // over to the one the root keeps for it.
            onAskForName = { heading, current, save ->
                sheets.browseMenu.target = null
                sheets.rename = RootSheets.RenameRequest(heading, current, save)
            },
            onPlayNext = act(tracks.playNext),
            onAddToQueue = act(tracks.addToQueue),
            onPlay = actPlay { songs ->
                setShuffleForNextQueue(false)
                tracks.play(songs, 0)
            }.takeIf { target.fromCard },
            onShuffle = actPlay { songs ->
                // As on a release page: shuffle goes on before the queue
                // is built, so it is built shuffled rather than played
                // out of order.
                setShuffleForNextQueue(true)
                tracks.play(songs, songs.indices.random())
            }.takeIf { target.fromCard },
            // The whole release into one of the account's playlists — an
            // album filed, a playlist copied into another one. Offered on
            // the long-press menu and on the release page's own three-dot
            // menu, which is the same sheet either way.
            onAddToPlaylist = act { songs ->
                viewModel.loadPlaylists()
                sheets.playlistPick.songs = songs
                sheets.playlistPick.title = target.title
                sheets.playlistPick.artwork = target.thumbnailUrl
            }.takeIf {
                signedIn() && remote &&
                    (target.type == BrowseType.ALBUM || target.type == BrowseType.PLAYLIST)
            },
            onOpen = target.browseId
                ?.takeIf { target.fromCard }
                ?.let { id ->
                    {
                        sheets.browseMenu.target = null
                        viewModel.openDetail(
                            browseId = id,
                            title = target.title,
                            subtitle = target.subtitle,
                            thumbnailUrl = target.thumbnailUrl,
                            type = target.type,
                        )
                    }
                },
            // The one place a whole release is asked for, from a card and
            // from the release's own page alike — its header spends that
            // spot on the search now. Nothing on this device needs
            // fetching to be on it, so a local page is the exception.
            // What the target carries that the tracks don't is the
            // release's own name and cover, which is exactly what the
            // record wants.
            // The Cached songs folder is the one local page with a Download
            // all: its tracks are not on the device as files yet, only in the
            // song cache, and saving them from there needs no network.
            onDownloadAll = if (target.browseId == CACHE_FOLDER_BROWSE_ID) {
                act { songs -> tracks.downloadFromCache(songs) }
            } else {
                act { songs ->
                    tracks.download(
                        songs,
                        target.browseId
                            ?.takeIf { target.type != BrowseType.ARTIST }
                            ?.let { id ->
                                DownloadTarget(
                                    id = id,
                                    title = target.title,
                                    subtitle = target.subtitle,
                                    thumbnailUrl = target.thumbnailUrl,
                                    playlist = target.type == BrowseType.PLAYLIST,
                                )
                            },
                    )
                }.takeIf { remote }
            },
            // The same link a share off YouTube Music's own overflow
            // gives — built from the browse id rather than fetched,
            // since nothing about it depends on the tracks or the
            // account. Left off an artist card (Share there is a
            // channel link, not a release, and nobody asked for it)
            // and off anything with no real browse id behind it.
            onShare = target.browseId
                ?.takeIf { remote && (target.type == BrowseType.ALBUM || target.type == BrowseType.PLAYLIST) }
                ?.let { id ->
                    {
                        val url = if (target.type == BrowseType.PLAYLIST) {
                            "https://music.youtube.com/playlist?list=${id.removePrefix("VL")}"
                        } else {
                            "https://music.youtube.com/browse/$id"
                        }
                        val sendIntent = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_TEXT, url)
                        }
                        context.startActivity(Intent.createChooser(sendIntent, target.title))
                        sheets.browseMenu.target = null
                    }
                },
            isPinned = pinnableId != null && pinnableId in pinnedPlaylists,
            onTogglePin = pinnableId?.let { id ->
                {
                    val nowPinned = AppSettings.togglePinnedPlaylist(id)
                    if (!nowPinned && id !in pinnedPlaylists) {
                        Toast.makeText(
                            context,
                            context.getString(
                                R.string.pinned_playlist_limit,
                                AppSettings.MAX_PINNED_PLAYLISTS,
                            ),
                            Toast.LENGTH_SHORT,
                        ).show()
                    }
                    sheets.browseMenu.target = null
                }
            },
            onRename = playlist?.let { p ->
                { name: String ->
                    sheets.browseMenu.target = null
                    viewModel.renamePlaylist(p, name)
                }
            },
            onReorder = playlist?.let { p ->
                {
                    sheets.browseMenu.target = null
                    sheets.reorder.playlist = p
                    sheets.reorder.entries = UiState.Loading
                    sheets.reorder.saving = false
                    viewModel.loadPlaylistEntries(p) { result ->
                        if (sheets.reorder.playlist != p) return@loadPlaylistEntries
                        sheets.reorder.entries = result.fold(
                            onSuccess = { UiState.Success(it) },
                            onFailure = { UiState.Error(context.getString(R.string.failed)) },
                        )
                    }
                }
            },
            onDelete = playlist?.let { p ->
                {
                    sheets.browseMenu.target = null
                    viewModel.deletePlaylist(p)
                }
            },
            onDeleteDownload = target.downloadId?.let { id ->
                {
                    sheets.browseMenu.target = null
                    scope.launch { Downloads.deleteCollection(context, id) }
                }
            },
        )
    }
    AnchoredItemMenu(
        item = sheets.browseMenu.target?.takeIf { sheets.browseMenu.origin == null },
        anchorInWindow = { sheets.browseMenu.anchor },
        onDismiss = { sheets.browseMenu.target = null },
    ) { target ->
        MenuHeader(title = target.title, subtitle = target.subtitle)
        browseMenuBody(target)
    }
    HeldContextMenu(
        item = sheets.browseMenu.target,
        held = sheets.browseMenu.origin,
        hazeState = hazeState,
        onDismiss = { sheets.browseMenu.target = null },
        // Tapping the lifted card opens it, as a tap on it in the list
        // would have. Not for a Local Music grouping, which has no page.
        onPreviewClick = { target ->
            target.browseId?.let { id ->
                sheets.browseMenu.target = null
                viewModel.openDetail(
                    browseId = id,
                    title = target.title,
                    subtitle = target.subtitle,
                    thumbnailUrl = target.thumbnailUrl,
                    type = target.type,
                )
            }
        },
    ) { target ->
        browseMenuBody(target)
    }
    LaunchedEffect(sheets.browseMenu.target == null) {
        if (sheets.browseMenu.target == null) sheets.browseMenu.origin = null
    }

    // ---- Reorder playlist ----
    // The list never hands its leftover scroll to the sheet: every vertical
    // drag inside it is meant for a row or the list, and one that pulled the
    // sheet down instead would throw the new order away. The sheet still
    // goes by its handle, a flick on its body, Back, or the scrim.
    val closeReorder = { sheets.reorder.playlist = null }
    AppSheet(item = sheets.reorder.playlist, onDismiss = closeReorder, dragFromContent = false) { target ->
        val close = closeReorder
        ReorderPlaylistSheet(
            playlist = target,
            entries = sheets.reorder.entries,
            saving = sheets.reorder.saving,
            onClose = close,
            onSave = { reordered ->
                val original = (sheets.reorder.entries as? UiState.Success)?.data.orEmpty()
                sheets.reorder.saving = true
                viewModel.reorderPlaylist(target, original, reordered) { saved ->
                    sheets.reorder.saving = false
                    showQueueNotice(
                        context.getString(if (saved) R.string.playlist_reordered else R.string.reorder_failed),
                    )
                    if (saved && sheets.reorder.playlist == target) sheets.reorder.playlist = null
                }
            },
        )
    }

    // ---- Google sign-in (full screen WebView) ----
    WebSessionHost(
        mode = sheets.webSession,
        accounts = googleAccounts,
        activeAccountId = activeAccountId,
        viewModel = viewModel,
        onDismiss = { sheets.webSession = null },
        onSignedIn = onSignedIn,
    )

    // ---- Update available (once per launch) ----
    if (sheets.showUpdateDialog) {
        updateNotice?.let { update ->
            UpdateAvailableDialog(
                version = update.version,
                notes = update.notes,
                hazeState = hazeState,
                // A download in progress keeps running behind the closed
                // sheet — only the sheet itself goes away. The top bar's
                // update icon reopens it onto whatever state it reached.
                onDismiss = { sheets.showUpdateDialog = false },
                onDownload = {
                    if (update.apkUrl != null) {
                        scope.launch { AppUpdateChecker.downloadApk(context) }
                    } else {
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(update.releaseUrl)))
                        sheets.showUpdateDialog = false
                    }
                },
                onCancelDownload = {
                    AppUpdateChecker.cancelDownload()
                },
                onInstall = {
                    val ready = AppUpdateChecker.download.value as? AppUpdateChecker.DownloadState.Ready
                    ready?.let { AppUpdateChecker.installApk(context, it.file) }
                },
                onOpenReleasePage = {
                    AppUpdateChecker.resetDownload()
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(update.releaseUrl)))
                    sheets.showUpdateDialog = false
                },
            )
        }
    }

    // ---- Server-driven announcement (once per id) ----
    if (sheets.showAnnouncementDialog) {
        announcement?.let { news ->
            AnnouncementDialog(
                title = news.title,
                body = news.body,
                actionLabel = news.action,
                url = news.url,
                hazeState = hazeState,
                onDismiss = {
                    sheets.showAnnouncementDialog = false
                    AppAnnouncements.dismiss(context, news.id)
                },
                onOpenUrl = {
                    sheets.showAnnouncementDialog = false
                    AppAnnouncements.dismiss(context, news.id)
                    news.url?.let { link ->
                        runCatching {
                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(link)))
                        }
                    }
                },
            )
        }
    }

    if (sheets.showLyricsSources) {
        BackHandler { sheets.showLyricsSources = false }
        LyricsSourcesDialog(
            hazeState = hazeState,
            onDismiss = { sheets.showLyricsSources = false },
            // The extension that answers lyrics has its own settings, and
            // one of them is what makes it answer at all. The dialog's
            // door opens the same sheet the sources screen opens.
            // Hands over rather than opening underneath: dialogs are drawn
            // over sheets, so the settings sheet would sit under this dialog.
            onOpenExtensionSettings = { id ->
                sheets.showLyricsSources = false
                // …and comes back once they are closed.
                sheets.reopenLyricsSources = true
                sheets.editingExtension = SflxCatalog.installed.value.firstOrNull { it.id == id }
            },
        )
    }

    // The account switcher, hung off the account photo (or at the top end,
    // where that photo is, when opened from Settings).
    AnchoredItemMenu(
        item = Unit.takeIf { sheets.showAccountSelector },
        anchorInWindow = { sheets.accountMenuAnchor },
        onDismiss = { sheets.showAccountSelector = false },
    ) {
        AccountMenu(
            accounts = googleAccounts,
            activeAccountId = activeAccountId,
            activeProfileId = activeProfileId,
            onSelect = { selected, profile -> viewModel.selectProfile(selected.accountId, profile.profileId) },
            onAddAccount = {
                sheets.showAccountSelector = false
                sheets.webSession = WebSessionMode.SIGN_IN
            },
            onRemoveAccount = { selected ->
                viewModel.removeAccount(selected.accountId)
                sheets.showAccountSelector = false
            },
            onOpenSettings = {
                sheets.showAccountSelector = false
                onOpenSettings()
            },
            onMusicCatalogue = {
                sheets.showAccountSelector = false
                sheets.pickingMusicCatalogue = true
            },
            onDismiss = { sheets.showAccountSelector = false },
        )
    }

    // The catalogue picker the account sheet opens: the same sheet and the
    // same restart as the card at the top of Settings.
    if (sheets.pickingMusicCatalogue) {
        com.music.bitchord.ui.screens.HomeProviderPicker(
            onDismiss = { sheets.pickingMusicCatalogue = false },
        )
    }

    if (sheets.showAppLanguage) {
        BackHandler { sheets.showAppLanguage = false }
        AppLanguageDialog(
            hazeState = hazeState,
            onDismiss = { sheets.showAppLanguage = false },
        )
    }

    if (sheets.showTranslationLanguage) {
        BackHandler { sheets.showTranslationLanguage = false }
        TranslationLanguageDialog(
            hazeState = hazeState,
            onDismiss = { sheets.showTranslationLanguage = false },
        )
    }

    if (sheets.showListenBrainzLogin) {
        var tokenInput by remember { mutableStateOf(listenBrainzToken) }
        ListenBrainzTokenAlert(
            hazeState = hazeState,
            tokenInput = tokenInput,
            onTokenInputChange = { tokenInput = it },
            onSave = {
                AppSettings.setListenBrainzToken(tokenInput.trim())
                sheets.showListenBrainzLogin = false
            },
            onDismiss = { sheets.showListenBrainzLogin = false },
        )
    }

    if (sheets.showWebDavEditor) {
        BackHandler { sheets.showWebDavEditor = false }
        ServerEditorHost(
            hazeState = hazeState,
            title = stringResource(R.string.webdav),
            description = stringResource(R.string.webdav_description),
            fields = listOf(
                FieldConfig(
                    initial = AppSettings.webdavUrl.value,
                    placeholder = stringResource(R.string.webdav_server_url_hint),
                    keyboardType = KeyboardType.Uri,
                ),
                FieldConfig(
                    initial = AppSettings.webdavUsername.value,
                    placeholder = stringResource(R.string.username),
                ),
                FieldConfig(
                    initial = AppSettings.webdavPassword.value,
                    placeholder = stringResource(R.string.password),
                    keyboardType = KeyboardType.Password,
                    isPassword = true,
                ),
            ),
            canSubmit = { it[0].isNotBlank() },
            testFailedRes = R.string.webdav_test_failed,
            onTest = { (url, username, password) ->
                com.music.bitchord.data.webdav.WebDavRepository.testConnection(
                    url.trim(),
                    username.trim(),
                    password,
                )
            },
            onSave = { (url, username, password) ->
                AppSettings.setWebDavUrl(url.trim())
                AppSettings.setWebDavUsername(username.trim())
                AppSettings.setWebDavPassword(password)
                sheets.showWebDavEditor = false
            },
            onDismiss = { sheets.showWebDavEditor = false },
        )
    }

    // ---- Sing vocal-level sheet ----
    // Opened from the player's ⋯ menu or the lyrics panel's mic button.
    // A plain bottom sheet: the slider writes AppSettings.singLevel
    // live, so the mix follows the finger with no apply step.
    AppSheet(item = Unit.takeIf { sheets.showSing }, onDismiss = { sheets.showSing = false }) {
        SingSheet(onDismiss = { sheets.showSing = false })
    }

    if (sheets.showSmbEditor) {
        BackHandler { sheets.showSmbEditor = false }
        ServerEditorHost(
            hazeState = hazeState,
            title = stringResource(R.string.smb),
            description = stringResource(R.string.smb_description),
            fields = listOf(
                FieldConfig(
                    initial = AppSettings.smbHost.value,
                    placeholder = stringResource(R.string.smb_server_hint),
                    keyboardType = KeyboardType.Uri,
                ),
                FieldConfig(
                    initial = AppSettings.smbShare.value,
                    placeholder = stringResource(R.string.smb_share_hint),
                ),
                FieldConfig(
                    initial = AppSettings.smbBasePath.value,
                    placeholder = stringResource(R.string.smb_folder_hint),
                ),
                FieldConfig(
                    initial = AppSettings.smbUsername.value,
                    placeholder = stringResource(R.string.username),
                ),
                FieldConfig(
                    initial = AppSettings.smbPassword.value,
                    placeholder = stringResource(R.string.password),
                    keyboardType = KeyboardType.Password,
                    isPassword = true,
                ),
            ),
            canSubmit = { it[0].isNotBlank() && it[1].isNotBlank() },
            testFailedRes = R.string.smb_test_failed,
            onTest = { (host, share, folder, username, password) ->
                com.music.bitchord.data.smb.SmbRepository.testConnection(
                    host.trim(),
                    share.trim(),
                    folder.trim(),
                    username.trim(),
                    password,
                )
            },
            onSave = { (host, share, folder, username, password) ->
                AppSettings.setSmbHost(host.trim())
                AppSettings.setSmbShare(share.trim())
                AppSettings.setSmbBasePath(folder.trim())
                AppSettings.setSmbUsername(username.trim())
                AppSettings.setSmbPassword(password)
                sheets.showSmbEditor = false
            },
            onDismiss = { sheets.showSmbEditor = false },
        )
    }

    // A clash mid-upload, answered here so the scrim covers the tab bar
    // and mini player like every other alert. Backing out is a skip —
    // leaving the batch suspended on a dismissed dialog would hang the
    // upload with no way to reach the question again.
    val uploadConflict by com.music.bitchord.data.webdav.WebDavUploads.conflict.collectAsStateWithLifecycle()
    uploadConflict?.let { req ->
        var applyToAll by remember(req) { mutableStateOf(false) }
        val answer: (com.music.bitchord.data.webdav.WebDavUploads.Choice) -> Unit = { choice ->
            req.answer.complete(
                com.music.bitchord.data.webdav.WebDavUploads.Resolution(choice, applyToAll),
            )
        }
        BackHandler { answer(com.music.bitchord.data.webdav.WebDavUploads.Choice.SKIP) }
        WebDavConflictAlert(
            hazeState = hazeState,
            fileName = req.fileName,
            showApplyToAll = req.remaining > 0,
            applyToAll = applyToAll,
            onApplyToAllChange = { applyToAll = it },
            onOverwrite = { answer(com.music.bitchord.data.webdav.WebDavUploads.Choice.OVERWRITE) },
            onKeepBoth = { answer(com.music.bitchord.data.webdav.WebDavUploads.Choice.KEEP_BOTH) },
            onSkip = { answer(com.music.bitchord.data.webdav.WebDavUploads.Choice.SKIP) },
            onDismiss = { answer(com.music.bitchord.data.webdav.WebDavUploads.Choice.SKIP) },
        )
    }

    // ---- Discord sign-in (full screen WebView) ----
    DiscordLoginHost(
        visible = sheets.showDiscordLogin,
        onDismiss = { sheets.showDiscordLogin = false },
    )

    // The Spotify sign-in page is a WebView, and it is hosted as a root
    // overlay rather than inside the page: the page's subtree is the
    // haze source and the glass backdrop, both of which record what is
    // drawn there into a layer and draw it a second time — a WebView drawn
    // twice flickers, drops parts of the page, and on some devices takes
    // the app down in Chromium's draw functor.
    if (sheets.showSpotifyLogin) {
        BackHandler { sheets.showSpotifyLogin = false }
        SpotifyLoginScreen(
            onConnected = { token ->
                AppSettings.setSpotifySpdcToken(token)
                sheets.showSpotifyLogin = false
            },
            modifier = Modifier.fillMaxSize(),
        )
    }

    if (sheets.showSpotifyCanvasAuth) {
        BackHandler { sheets.showSpotifyCanvasAuth = false }
        SpotifyCanvasAuthScreen(
            onNavigateUp = { sheets.showSpotifyCanvasAuth = false }
        )
    }

    sheets.discordDialog?.let { which ->
        DiscordDialogHost(
            which = which,
            hazeState = hazeState,
            onDismiss = { sheets.discordDialog = null },
        )
    }

    // At the root with the source editor, and for the same two reasons: it
    // is a haze card that has to sample the backdrop it is *not* inside,
    // and a full-window scrim that has to be full-window.
    if (sheets.editingPartyServer) {
        PartyServerEditor(
            hazeState = hazeState,
            onDismiss = { sheets.editingPartyServer = false },
        )
    }

    if (sheets.installingExtension) {
        SflxInstallDialog(
            onDismiss = {
                sheets.installingExtension = false
                SflxCatalog.clearInstallState()
            },
            onInstalled = {
                sheets.installingExtension = false
                SflxCatalog.clearInstallState()
            },
        )
    }

    sheets.editingExtension?.let { installed ->
        SflxSettingsDialog(
            installed = installed,
            onDismiss = {
                sheets.editingExtension = null
                // Opened from Lyrics Sources: back to where it was asked from.
                if (sheets.reopenLyricsSources) {
                    sheets.reopenLyricsSources = false
                    sheets.showLyricsSources = true
                }
            },
        )
    }

    sheets.editingSource?.let { config ->
        SourceEditorAlert(
            hazeState = hazeState,
            config = config,
            onDismiss = { sheets.editingSource = null },
            onSaved = { sheets.editingSource = null },
            onDelete = {
                SourceRegistry.remove(config.id)
                sheets.editingSource = null
            },
            scope = scope,
        )
    }

    if (sheets.confirmJioSaavn) {
        ConfirmationAlert(
            hazeState = hazeState,
            title = stringResource(R.string.enable_jiosaavn),
            description = stringResource(R.string.jiosaavn_mismatch_warning),
            confirmLabel = stringResource(R.string.enable_anyway),
            onConfirm = {
                SourceRegistry.configs.value
                    .firstOrNull { it.kind == SourceKind.JIOSAAVN }
                    ?.let { SourceRegistry.setEnabled(it.id, true) }
                sheets.confirmJioSaavn = false
            },
            onDismiss = { sheets.confirmJioSaavn = false },
        )
    }

    // The sheet any screen asked LocalSheetHost for, then over it the menu
    // any screen asked LocalMenuHost for — last, over everything above, the
    // player included, and a menu opened from the sheet over the sheet.
    // The player's drawers first: over the player, under everything below.
    LocalDrawerHost.current?.let { DrawerHostOverlay(it) }
    LocalSheetHost.current?.let { SheetHostOverlay(it) }
    (LocalMenuHost.current as? MenuHostState)?.let { MenuHostOverlay(it, fromPlayer = false) }
    // Last of all: a dialog asked for from anywhere — a sheet, a menu's
    // action, Settings — over everything, frosting the page with this haze.
    LocalDialogHost.current?.let { DialogHostOverlay(it, hazeState) }
}

@Composable
private fun WebSessionHost(
    mode: WebSessionMode?,
    accounts: List<GoogleAccountSession>,
    activeAccountId: String?,
    viewModel: MainViewModel,
    onDismiss: () -> Unit,
    onSignedIn: () -> Unit,
) {
    if (mode == null) return
    BackHandler(onBack = onDismiss)
    // Raised by "Use this channel", read by the browser as "take the
    // session from the page as it now stands". A counter rather than a
    // flag so a second tap, after a failed first one, is still a new
    // request rather than a value that was already true.
    var captureRequest by remember(mode) { mutableIntStateOf(0) }
    var captureFailed by remember(mode) { mutableStateOf(false) }
    var pageReady by remember(mode) { mutableStateOf(false) }
    var confirmingProfile by remember(mode) { mutableStateOf(false) }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize()) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onDismiss) {
                    Icon(
                        Icons.Rounded.Close,
                        contentDescription = stringResource(R.string.close),
                        tint = MaterialTheme.colorScheme.onBackground,
                    )
                }
                Column(Modifier.weight(1f)) {
                    Text(
                        text = when (mode) {
                            WebSessionMode.SIGN_IN -> stringResource(R.string.sign_in_youtube_music)
                            WebSessionMode.SWITCH_CHANNEL -> stringResource(R.string.choose_profile)
                        },
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onBackground,
                    )
                    if (pageReady) {
                        Text(
                            text = if (captureFailed) {
                                 stringResource(R.string.profile_unavailable)
                             } else {
                                 stringResource(R.string.switch_profile_hint)
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                        )
                    }
                }
                if (pageReady) {
                    TextButton(onClick = {
                        captureFailed = false
                        confirmingProfile = true
                        captureRequest++
                    }, enabled = !confirmingProfile) {
                        Text(
                            if (confirmingProfile) stringResource(R.string.checking)
                            else stringResource(R.string.use_this_profile),
                        )
                    }
                }
            }
            YtMusicLoginScreen(
                mode = mode,
                initialCookie = if (mode == WebSessionMode.SWITCH_CHANNEL) {
                    accounts.firstOrNull { it.accountId == activeAccountId }?.cookie
                } else null,
                captureRequest = captureRequest,
                onPageReady = { pageReady = it },
                onCaptureUnavailable = {
                    confirmingProfile = false
                    captureFailed = true
                },
                onCaptured = { session ->
                    viewModel.onWebSession(session, mode) { accepted ->
                        confirmingProfile = false
                        if (accepted) {
                            onDismiss()
                            if (mode == WebSessionMode.SIGN_IN) onSignedIn()
                        } else {
                            captureFailed = true
                        }
                    }
                },
            )
        }
    }
}

@Composable
private fun DiscordLoginHost(
    visible: Boolean,
    onDismiss: () -> Unit,
) {
    if (!visible) return
    BackHandler(onBack = onDismiss)
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize()) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onDismiss) {
                    Icon(
                        Icons.Rounded.Close,
                        contentDescription = stringResource(R.string.close),
                        tint = MaterialTheme.colorScheme.onBackground,
                    )
                }
                Text(
                    "Sign in to Discord",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onBackground,
                )
            }
            DiscordLoginScreen(
                onTokenCaptured = { token ->
                    AppSettings.setDiscordToken(token)
                    onDismiss()
                },
            )
        }
    }
}

/**
 * The state of the podcast pages that sit over the feed.
 *
 * A holder rather than four separate `mutableStateOf`s in the app's root
 * composable: that composable's lambdas already capture everything they can
 * see, and the JVM allows a method 255 argument slots — so every new piece
 * of state at that level is a fight for the last few slots. One object is one
 * slot, however many fields it carries.
 */
private class PodcastUiState {
    /** The whole "Continue listening" page, behind the shelf's arrow. */
    var showContinueListening by mutableStateOf(false)
    /** The episode whose menu is open, or null when it is shut. */
    var episodeMenu by mutableStateOf<Song?>(null)
    /**
     * Where that menu hangs from, in window coordinates: the ⋮ that opened it,
     * or the card that was held. A plain field, read while the menu is placed.
     */
    var episodeMenuAnchor: Rect? = null

    /** Opens [episode]'s menu off whatever was just tapped or held. */
    fun openEpisodeMenu(episode: Song) {
        episodeMenuAnchor = MenuOrigin.consume() ?: LongPressOrigin.consume()?.bounds
        episodeMenu = episode
    }
    /** What the page's search is looking for. */
    var continueQuery by mutableStateOf("")
}

/**
 * Which page the root's AnimatedContent shows, as one name; the page
 * transition runs on the difference between two of these. Pages that open
 * over the feed win over the tab, in this order; a detail page wins over
 * the pages it can be opened from (the Library grid, Genres).
 *
 * The order stands in for the order the pages were opened in, so a page
 * has to rank above every page it can be opened from. Settings is opened
 * from the account button, which is on almost every page, so it ranks above
 * all of them; only the pages opened from Settings rank above it.
 */
internal fun rootPageKey(
    nav: RootNav,
    sheets: RootSheets,
    showContinueListening: Boolean,
    detail: DetailPage?,
    /** How many release pages are on the stack; [detail] is the top one. */
    stackSize: Int = if (detail == null) 0 else 1,
): String {
    return when {
        // The pages Settings opens, over Settings. Spotify is opened from
        // Account & scrobbling here, and while Settings is up any release
        // page is under it (a page pushed over Settings closes it, see
        // [RootNav.closeSettings]), so no `detail == null` test.
        sheets.showSpotify && sheets.spotifyFromSettings && nav.showSettings -> "spotify"
        sheets.showDiscord -> "discord"
        nav.showAccountScrobbling -> "account_scrobbling"
        nav.showSources -> "sources"
        nav.showListenTogether -> "listen_together"
        nav.showEqualizer -> "equalizer"
        nav.showReplay && nav.showSettings && nav.settingsSubScreen == "replay" -> "replay"
        // Above every page the account button is on. The button sets
        // `showSettings` from all of them, so with one of them winning the
        // tie the button was live, hit, and changed nothing on screen until
        // back had closed that page.
        nav.showSettings -> "settings"
        // Spotify's page from the Home card: a playlist opened from it
        // stacks over it, as the Library grid's do below.
        sheets.showSpotify && detail == null -> "spotify"
        // `&& detail == null`, as for the grid below: these open only with
        // no release page on the stack (the player's "playing from" clears
        // it first), so with both set the release page was pushed later —
        // over Settings opened on one of them, say — and is the one on top.
        sheets.showHistory && detail == null -> "history"
        sheets.showFlow && detail == null -> "flow"
        sheets.showQuickPicks && detail == null -> "quick_picks"
        showContinueListening && detail == null -> "continue_listening"
        // `&& detail == null`: a card opened from the grid
        // stacks a detail page over it exactly as one opened
        // from the Library tab does — see
        // [onLibraryItemClick] — so with both set this must
        // give way to the `detail != null` branch below it
        // rather than keep showing the grid underneath.
        sheets.libraryShowAll != null && detail == null -> "library_show_all"
        // `&& detail == null` for the same reason as the grid above: a
        // playlist opened from a genre stacks a detail page over Genres,
        // and with both set the detail page is the one on screen.
        nav.showGenres && detail == null -> "genres"
        // Over the release pages they were opened over, and under any pushed
        // after them: see [RootNav.replayDepth].
        sheets.openAudiobook != null && stackSize <= sheets.audiobookDepth -> "audiobook"
        nav.showAudiobooks && stackSize <= nav.audiobooksDepth -> "audiobooks"
        nav.itunesPodcastId != null && stackSize <= nav.itunesPodcastDepth -> "itunespodcast"
        nav.showReplay && stackSize <= nav.replayDepth -> "replay"
        detail != null -> detail.browseId
        else -> "$TAB_KEY${nav.selectedTab}"
    }
}

/**
 * Where the app root is: the selected tab, and which of the pages that open
 * over it (Settings and its categories and sub-screens, Sources, Listen
 * Together, the equalizer, Replay and its stories, genres, audiobooks, an
 * Apple podcast) is up.
 *
 * Every field was a `rememberSaveable` of its own in [BitChordApp], so a
 * page that was open comes back open after process death. [Saver] keeps
 * that: it saves every field into one list, in declaration order, and
 * restores them from it — the same values Bundle-saved the same way the
 * separate `rememberSaveable`s saved them. One holder is one capture for the
 * root's lambdas instead of eighteen (see [RootSheets]).
 */
internal class RootNav {
    var selectedTab by mutableIntStateOf(0)
    var showSettings by mutableStateOf(false)
    // Moods and genres used to have a tab of their own. The podcasts took
    // that slot, so they live on a page now, opened from the radio tab.
    var showGenres by mutableStateOf(false)
    // LibriVox's books: the list, and whichever one is open.
    var showAudiobooks: Boolean
        get() = audiobooksShown
        set(value) {
            if (value) audiobooksDepth = stackDepth()
            audiobooksShown = value
        }
    private var audiobooksShown by mutableStateOf(false)
    // An Apple-catalogue podcast opened from the podcasts page (collectionId).
    var itunesPodcastId: String?
        get() = itunesPodcast
        set(value) {
            if (value != null) itunesPodcastDepth = stackDepth()
            itunesPodcast = value
        }
    private var itunesPodcast by mutableStateOf<String?>(null)
    // Replay: the page, the stories over it, and the share sheet over those.
    // Three states rather than one enum because they stack — the stories are
    // opened from the page and the share sheet from either, and closing one
    // has to reveal what it was opened from.
    var showReplay: Boolean
        get() = replayShown
        set(value) {
            // Every open, not only the first: opened again from the player
            // menu with an album pushed over it, Replay comes back up on top.
            if (value) replayDepth = stackDepth()
            replayShown = value
        }
    private var replayShown by mutableStateOf(false)
    // Library cards use the same Replay page as every other entry point, but
    // category cards ask it to start at their matching ranked section.
    var replayLandingPage by mutableStateOf(ReplayStoryPage.INTRO)
    var replayStory by mutableStateOf<ReplayStoryPage?>(null)
    var showReplayShare by mutableStateOf(false)
    // Track which sub-screen was opened from Settings so AnimatedContent keeps
    // SettingsSheet mounted underneath and back navigation restores scroll.
    // null = no sub-screen overlay; non-null = that key is rendered as overlay.
    var settingsSubScreen by mutableStateOf<String?>(null)
    var showAccountScrobbling by mutableStateOf(false)
    var showSources by mutableStateOf(false)
    var showListenTogether by mutableStateOf(false)
    var showEqualizer by mutableStateOf(false)
    var lastSearchTab by mutableIntStateOf(TAB_HOME)
    // Which Settings category is open, or null for the category index. Held
    // here rather than inside SettingsScreen so the top bar's back button can
    // close the category before it closes Settings itself.
    var settingsCategory by mutableStateOf<String?>(null)
    /** Which story card the share sheet is for, or null for the whole Replay. */
    var replaySharePage by mutableStateOf<ReplayStoryPage?>(null)
    // The player's member drawer, reachable from the track menu as well once
    // there is a party.
    var showListenTogetherMembers by mutableStateOf(false)

    /**
     * How many release pages were on the stack when Replay, the audiobook
     * list or an Apple podcast was opened. Each of those ranks above release
     * pages only down to that depth: one pushed after it (from the player,
     * say) is on top of it, while one it was opened over stays under it. A
     * flag alone cannot tell the two apart, because Replay can be opened
     * over an open album. [Int.MAX_VALUE] means "over every page", the rule
     * these pages had before the depth was kept.
     */
    var replayDepth by mutableIntStateOf(Int.MAX_VALUE)
    var audiobooksDepth by mutableIntStateOf(Int.MAX_VALUE)
    var itunesPodcastDepth by mutableIntStateOf(Int.MAX_VALUE)

    /**
     * How deep the release-page stack is now, for the setters above to
     * record. [BitChordApp] points it at its stack; until then (a restore,
     * a test) it answers "over every page".
     */
    var stackDepth: () -> Int = { Int.MAX_VALUE }

    /**
     * Closes Settings and every page that was opened from it: the open
     * category, its sub-pages, and Spotify, Discord or Replay when Settings
     * opened them.
     *
     * One place, because the pages Settings opens rank above the pages
     * Settings is opened over (see [rootPageKey]): one left set after
     * Settings itself had gone still covered whatever came up next — a
     * release page opened from the player stayed hidden under the equalizer
     * — and a category left set opened the next Settings inside it.
     */
    fun closeSettings(sheets: RootSheets) {
        if (showAccountScrobbling) sheets.showDiscord = false
        if (sheets.spotifyFromSettings) {
            sheets.showSpotify = false
            sheets.spotifyFromSettings = false
        }
        if (settingsSubScreen == "replay") {
            showReplay = false
            replayStory = null
            showReplayShare = false
        }
        showSettings = false
        settingsCategory = null
        settingsSubScreen = null
        showAccountScrobbling = false
        showSources = false
        showListenTogether = false
        showEqualizer = false
    }

    companion object {
        val Saver: Saver<RootNav, Any> = listSaver(
            save = {
                listOf(
                    it.selectedTab,
                    it.showSettings,
                    it.showGenres,
                    it.showAudiobooks,
                    it.itunesPodcastId,
                    it.showReplay,
                    it.replayLandingPage,
                    it.replayStory,
                    it.showReplayShare,
                    it.settingsSubScreen,
                    it.showAccountScrobbling,
                    it.showSources,
                    it.showListenTogether,
                    it.showEqualizer,
                    it.lastSearchTab,
                    it.settingsCategory,
                    it.replaySharePage,
                    it.showListenTogetherMembers,
                    it.replayDepth,
                    it.audiobooksDepth,
                    it.itunesPodcastDepth,
                )
            },
            restore = { values ->
                RootNav().apply {
                    selectedTab = values[0] as Int
                    showSettings = values[1] as Boolean
                    showGenres = values[2] as Boolean
                    showAudiobooks = values[3] as Boolean
                    itunesPodcastId = values[4] as String?
                    showReplay = values[5] as Boolean
                    replayLandingPage = values[6] as ReplayStoryPage
                    replayStory = values[7] as ReplayStoryPage?
                    showReplayShare = values[8] as Boolean
                    settingsSubScreen = values[9] as String?
                    showAccountScrobbling = values[10] as Boolean
                    showSources = values[11] as Boolean
                    showListenTogether = values[12] as Boolean
                    showEqualizer = values[13] as Boolean
                    lastSearchTab = values[14] as Int
                    settingsCategory = values[15] as String?
                    replaySharePage = values[16] as ReplayStoryPage?
                    showListenTogetherMembers = values[17] as Boolean
                    // After the flags: their setters record a depth of
                    // their own, which the saved one replaces.
                    // Absent from a list saved before the depths were kept:
                    // keep what the setters recorded then.
                    (values.getOrNull(18) as? Int)?.let { replayDepth = it }
                    (values.getOrNull(19) as? Int)?.let { audiobooksDepth = it }
                    (values.getOrNull(20) as? Int)?.let { itunesPodcastDepth = it }
                }
            },
        )
    }
}

/**
 * The app root's UI flags: which of its sheets, dialogs, menus and
 * pages-over-the-feed is open and what it is open on, plus the bits of
 * transient UI state that belong to them — a lookup still in flight
 * ([linksLoading]), a save under way ([Reorder.saving]), the text of a
 * form ([flowSaveName]), where the player's menu button sits
 * ([playerMenuAnchor]).
 *
 * Named for the sheets because most of it is sheets; it is not only them.
 *
 * A holder rather than one `remember { mutableStateOf(...) }` per flag in
 * [BitChordApp], for the reason [PodcastUiState] gives: that composable's
 * content lambda captures every local it mentions, and dex can only call a
 * constructor 254 arguments wide (see `tools/check_constructor_widths.py`).
 * One holder is one capture, however many fields it carries.
 *
 * None of this survives the process — these were all plain `remember`s. The
 * flags that are restored after process death stay `rememberSaveable` in
 * [BitChordApp].
 */
/** What the playlist picker was opened with, kept through its exit — see [RootSheets.PlaylistPick]. */
private data class PlaylistPickRequest(val songs: List<Song>, val title: String?, val artwork: String?)

/** What the folder picker was opened with: a track to file, or null for a new folder. */
private data class FolderPickRequest(val song: Song?)

internal class RootSheets {
    /**
     * What the in-app browser is open for, or null while it is closed —
     * signing in, or picking a channel in YouTube Music's own Accounts list.
     */
    var webSession by mutableStateOf<WebSessionMode?>(null)
    /** The audiobook whose page is open; see [RootNav.replayDepth] for [audiobookDepth]. */
    var openAudiobook: com.music.bitchord.data.audiobook.Audiobook?
        get() = audiobook
        set(value) {
            if (value != null) audiobookDepth = stackDepth()
            audiobook = value
        }
    private var audiobook by mutableStateOf<com.music.bitchord.data.audiobook.Audiobook?>(null)
    var audiobookDepth by mutableIntStateOf(Int.MAX_VALUE)
    /** As [RootNav.stackDepth]. */
    var stackDepth: () -> Int = { Int.MAX_VALUE }
    var showSpotifyCanvasAuth by mutableStateOf(false)
    var showSpotifyLogin by mutableStateOf(false)
    // Hosted here rather than inside SourcesScreen so its frosted card has
    // something to blur: that screen is drawn inside the `hazeSource` subtree,
    // and a haze effect sampling the layer it is itself part of renders with no
    // background at all. Hosting it here also puts the scrim over the tab bar
    // and the mini player, like every other alert in the app.
    var editingSource by mutableStateOf<SourceConfig?>(null)
    /**
     * The install-from-link sheet, and the extension whose own settings are open.
     *
     * Held here rather than inside the sources screen for the same reason every
     * other alert is: the screen sits inside the subtree that carries
     * `hazeSource`, so a frosted card drawn from within it comes out with no
     * background. See [SourcesScreen]'s note on `onEditSource`.
     */
    var installingExtension by mutableStateOf(false)
    var editingExtension by mutableStateOf<InstalledSflx?>(null)
    var confirmJioSaavn by mutableStateOf(false)
    var editingPartyServer by mutableStateOf(false)
    var showHistory by mutableStateOf(false)
    // A Library shelf's "Show all" — the shelf it was opened from, so its own
    // cards can be laid out again as a full-screen grid. See [LibraryGridPage].
    var libraryShowAll by mutableStateOf<HomeShelf?>(null)
    var detailActiveShelf by mutableStateOf<HomeShelf?>(null)
    var showLyricsSources by mutableStateOf(false)
    var showAppLanguage by mutableStateOf(false)
    var showTranslationLanguage by mutableStateOf(false)
    var showAccountSelector by mutableStateOf(false)
    /** Lyrics Sources handed over to an extension's settings, and wants to be back after. */
    var reopenLyricsSources = false
    /** The account photo the switcher was opened from, in window coordinates; null opens it at the top end. */
    var accountMenuAnchor: Rect? = null
    var pickingMusicCatalogue by mutableStateOf(false)
    var showListenBrainzLogin by mutableStateOf(false)
    var showWebDavEditor by mutableStateOf(false)
    var showSmbEditor by mutableStateOf(false)
    /**
     * Whether the download manager is open.
     *
     * Not [rememberSaveable]: the list behind it does not survive the process
     * either (see [com.music.bitchord.download.DownloadSession]), and a sheet
     * restored over an empty one would be a manager with nothing to manage.
     */
    var showDownloadManager by mutableStateOf(false)
    // Discord Rich Presence: its own page under Account & integrations, its own
    // full-screen sign-in, and one slot for whichever of its alerts is open.
    // The alerts live out here rather than on the page because their scrim has
    // to cover the tab bar and mini player, which are drawn after it.
    var showDiscord by mutableStateOf(false)
    var showSpotify by mutableStateOf(false)
    /**
     * Whether [showSpotify]'s page was opened from Settings (Account &
     * scrobbling) rather than from the Home card. Opened from Settings it is
     * one of Settings' pages, drawn over it and closed with it; from Home it
     * is a page of the feed, under Settings and under its own playlists.
     */
    var spotifyFromSettings by mutableStateOf(false)
    var showDiscordLogin by mutableStateOf(false)
    var discordDialog by mutableStateOf<DiscordDialog?>(null)
    /** The track menu — see [SongMenu]. */
    val songMenu = SongMenu()
    var showLyricsOffset by mutableStateOf(false)
    /**
     * Whether the Automix panel is up over the player.
     *
     * Held here rather than inside the player because two different things
     * open it: a hold on the handoff in the seek bar, and the row in the
     * track menu. Both are outside the player's own state, and the panel has
     * to know that the menu closed behind it.
     */
    var automixPanelOpen by mutableStateOf(false)
    var showSing by mutableStateOf(false)
    /** The JamesDSP effects sheet opened from the player's ⋯ menu. */
    var showJamesDsp by mutableStateOf(false)
    /**
     * Where the player's three-dot button sits, in the sheet window's own
     * coordinates.
     *
     * The menu that answers the button hangs off the button, so the host has
     * to know where the button is. The player is drawn in the sheet's dialog
     * window, and the menu is drawn in that same window — the glass samples
     * the artwork behind it, and a menu in another window would refract a
     * different picture from the one it is sitting on.
     *
     * The button reports itself every frame the player moves, so this is only
     * ever read while the menu is placed (see PlayerPanelHost's menuAnchor),
     * never in composition: a composition read here recomposed the app root
     * on each of those frames.
     */
    var playerMenuAnchor by mutableStateOf<androidx.compose.ui.unit.IntRect?>(null)
    // Whether the player's album/artist lookup (below, for the current track)
    // is still in flight — read by the long-press sheet so it can show a
    // loading row instead of the two just being absent while it waits.
    var linksLoading by mutableStateOf(false)
    /** What the playlist picker is adding — see [PlaylistPick]. */
    val playlistPick = PlaylistPick()
    // The picker opened from the Library tab, where there is no track and
    // creating the playlist is the whole errand.
    var creatingPlaylist by mutableStateOf(false)
    // Which track is being put into a folder, or null when the folder picker is
    // shut. Separate from [SongMenu.song] for the same reason as [PlaylistPick.songs]:
    // the menu closes behind it rather than two sheets stacking.
    var folderTarget by mutableStateOf<Song?>(null)
    // The picker opened from the Library's "+" tile, where there is no track
    // and making the folder is the whole errand.
    var creatingFolder by mutableStateOf(false)
    var showSpotifyImportDialog by mutableStateOf(false)
    /** The album / playlist menu — see [BrowseMenu]. */
    val browseMenu = BrowseMenu()
    /** The reorder sheet — see [Reorder]. */
    val reorder = Reorder()
    // Flow: unlock gate + temp playlist + tuner.
    var showFlow by mutableStateOf(false)
    // The whole Quick Picks set, opened from the arrow at the end of its
    // heading on Home. It is a section of Home rather than a tab of its own.
    var showQuickPicks by mutableStateOf(false)
    var showFlowSave by mutableStateOf(false)
    var flowSaveName by mutableStateOf("")
    var showUpdateDialog by mutableStateOf(false)
    var showAnnouncementDialog by mutableStateOf(false)

    /** The track menu: which track it is open on, and how it was opened. */
    class SongMenu {
        /** The track whose menu is open, or null when it is shut. */
        var song by mutableStateOf<Song?>(null)
        /**
         * Whether the track menu that is up was opened from the player.
         *
         * Its copy of the menu carries rows nothing else offers — a sleep timer,
         * the track log, share — and until now "opened from the player" and "the
         * player is on screen" were the same sentence, because the player was a
         * sheet and nothing else could be up behind it. On a tablet the player is
         * never *the* thing on screen: it is always beside whatever is, so the
         * question has to be answered by whoever opened the menu.
         */
        var fromPlayer by mutableStateOf(false)
        /**
         * Whether the menu was opened from the History screen — the one place
         * "Remove from history" means anything. Set by the History screen's
         * opener after the ordinary one has cleared it.
         */
        var fromHistory by mutableStateOf(false)
        /**
         * Whether it was opened by holding a row in the player's queue: drawn
         * in the player, like [fromPlayer], but about that row's song, so the
         * rows about the track playing now are left out.
         */
        var fromQueue by mutableStateOf(false)
        /** The held queue row, in window coordinates, for the menu to hang off. */
        var queueAnchor: androidx.compose.ui.unit.IntRect? = null
        /**
         * The row or card that was held to open the track menu, or null when it
         * was opened any other way. Non-null lifts that item into
         * [HeldContextMenu]; null hangs the menu off [anchor] instead — which is
         * what the ⋮ on the very same row opens.
         */
        var origin by mutableStateOf<HeldItem?>(null)
        /**
         * The ⋮ that opened the menu, in window coordinates, or null when
         * nothing reported one (the menu then opens at the top end). A plain
         * field: it is read while the menu is placed, never while composed.
         */
        var anchor: Rect? = null
    }

    /**
     * What the playlist picker is adding, or [songs] null when it's closed:
     * the tracks, and the release's own name and artwork when the flow
     * started from one. Separate from [SongMenu.song] so the menu can close
     * behind it — the picker is the next step, not a second sheet stacked
     * on the first.
     */
    class PlaylistPick {
        var songs by mutableStateOf<List<Song>?>(null)
        var title by mutableStateOf<String?>(null)
        var artwork by mutableStateOf<String?>(null)
    }

    /**
     * The album / playlist menu. One slot for every surface that can open
     * it — the shelves on three tabs, the search rows, the artist page's
     * carousels, the release page's own overflow — because only one of them
     * can be held at a time.
     */
    class BrowseMenu {
        /** Which album or playlist the menu is open on, or null when it is shut. */
        var target by mutableStateOf<BrowseTarget?>(null)
        /** The card held to open it — see [SongMenu.origin]. */
        var origin by mutableStateOf<HeldItem?>(null)
        /** The ⋯ tapped to open it — see [SongMenu.anchor]. */
        var anchor: Rect? = null
    }

    /**
     * A name being typed — renaming a playlist or a folder — or null when no
     * one is. Text input is a dialog's job, not a menu's, so the menu closes
     * and hands the job here.
     */
    var rename by mutableStateOf<RenameRequest?>(null)

    /** What [rename] is asking for: the heading, the name as it stands, and what to do with the new one. */
    class RenameRequest(val heading: String, val current: String, val save: (String) -> Unit)

    /** The playlist reorder sheet. */
    class Reorder {
        /** The playlist being rearranged, or null when the sheet is shut. */
        var playlist by mutableStateOf<UserPlaylist?>(null)
        /** Its entries as YouTube has them now — fetched fresh when the sheet opens. */
        var entries by mutableStateOf<UiState<List<Song>>>(UiState.Loading)
        var saving by mutableStateOf(false)
    }
}

/**
 * Where the playing track stands between its video upload and its audio
 * release: which way it was switched, what to switch back to, and whether
 * a switch is under way.
 *
 * Held in one object rather than eight `remember`s in [BitChordApp] for the
 * reason [RootSheets] gives: one capture for the root's content lambda, not
 * eight. None of it survives the process — a conversion is scoped to the
 * current listening session.
 */
private class VersionSwitchState {
    // A conversion is deliberately scoped to the current listening session.
    // Keeping the complete original row here lets Revert restore the exact
    // video upload, including its title and playlist identity, rather than
    // trying to reconstruct it from the catalogue match.
    var convertedFromVideo by mutableStateOf<Song?>(null)
    var convertedAudioId by mutableStateOf<String?>(null)
    var switchingAudioVersion by mutableStateOf(false)
    // Which switch owns [switchingAudioVersion], so a slow one for an earlier
    // track doesn't clear the flag of the switch that replaced it.
    var switchToken: Any? = null
    // Revert is an explicit choice for this occurrence of the track. Without
    // remembering it, the automatic preference would see the restored video
    // as a fresh item and immediately convert it again.
    var keepVideoId by mutableStateOf<String?>(null)
    // Track conversion from audio to video (inverse of above)
    var convertedFromAudio by mutableStateOf<Song?>(null)
    var convertedVideoId by mutableStateOf<String?>(null)
    // Optimistically updated track for instant UI updates when switching versions
    var optimisticVersionSong by mutableStateOf<Song?>(null)
    // Track whether alternate (film/video vs release/audio) version exists for current track
    var hasAlternateVersion by mutableStateOf(false)
}

/**
 * A chapter of a book as a track.
 *
 * The chapter's own address is the track's id, which is what makes it
 * downloadable: the archive's file is fetched from the address the archive
 * gave, with no catalogue in between.
 */
private fun audiobookSong(book: Audiobook, chapter: AudiobookChapter): Song = Song(
    videoId = chapter.audioUrl,
    title = chapter.title,
    artist = book.title,
    thumbnailUrl = chapter.coverUrl ?: book.coverUrl,
    durationText = chapter.seconds?.let { com.music.bitchord.ui.screens.formatRuntime(it) },
)

private fun tween(durationMillis: Int) =
    androidx.compose.animation.core.tween<Float>(durationMillis)

@Composable
private fun LibrarySort.localizedLabel(): String = when (this) {
    LibrarySort.DEFAULT -> stringResource(R.string.sort_default)
    LibrarySort.TITLE_ASC -> stringResource(R.string.sort_title_ascending)
    LibrarySort.TITLE_DESC -> stringResource(R.string.sort_title_descending)
}

/**
 * The Library "Show all" grid's sort, as the shared menu's choices. Reads the
 * setting itself, so the check moves the moment a choice is made.
 */
@Composable
private fun LibrarySortMenu(onChosen: () -> Unit) {
    val current by AppSettings.librarySort.collectAsStateWithLifecycle()
    val selected = stringResource(R.string.selected)
    LibrarySort.entries.forEach { option ->
        MenuChoiceRow(
            label = option.localizedLabel(),
            selected = option == current,
            ink = MaterialTheme.colorScheme.onSurface,
            accent = MaterialTheme.colorScheme.primary,
            selectedDescription = selected,
        ) {
            AppSettings.setLibrarySort(option)
            onChosen()
        }
    }
}

/**
 * A track list's sort, as the shared menu's rows.
 *
 * Date added is one row, Spotify-style: the arrow on it shows the direction —
 * up for newest first, down for oldest — and tapping flips it, the rotation
 * animating the flip. Flipping leaves the menu up: closing it would cut the
 * rotation off before it played, and the open menu lets the flip read against
 * the list reordering behind it. Up is where a fresh activation lands, newest
 * first being the point of the feature.
 *
 * Reads the page's sort itself, so the check and the arrow move the moment a
 * choice is made.
 */
@Composable
internal fun SongSortMenu(browseId: String, onChosen: () -> Unit) {
    val sorts by AppSettings.detailSongSorts.collectAsStateWithLifecycle()
    val current = sorts[browseId] ?: SongSort.DEFAULT
    val ink = MaterialTheme.colorScheme.onSurface
    val accent = MaterialTheme.colorScheme.primary
    val selectedLabel = stringResource(R.string.selected)
    val dateActive = current == SongSort.DATE_ADDED_ASC || current == SongSort.DATE_ADDED_DESC
    // Says which way it runs to a screen reader too, not only with the arrow.
    val dateState = if (dateActive) current.localizedLabel() else null
    val arrowRotation by animateFloatAsState(
        targetValue = if (current == SongSort.DATE_ADDED_ASC) 180f else 0f,
        animationSpec = tween(durationMillis = 200),
        label = "dateAddedArrow",
    )
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(enabled = LocalMenuInteractive.current, role = Role.Button) {
                AppSettings.setDetailSongSort(
                    browseId,
                    if (current == SongSort.DATE_ADDED_DESC) SongSort.DATE_ADDED_ASC else SongSort.DATE_ADDED_DESC,
                )
            }
            .semantics {
                selected = dateActive
                dateState?.let { stateDescription = it }
            }
            .heightIn(min = MenuTokens.MenuRowMinHeight)
            .padding(horizontal = MenuTokens.MenuRowPaddingH, vertical = MenuTokens.MenuRowPaddingV),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            stringResource(R.string.sort_date_added_toggle),
            style = MaterialTheme.typography.bodyLarge.copy(
                fontWeight = if (dateActive) FontWeight.SemiBold else FontWeight.Normal,
            ),
            color = ink,
            modifier = Modifier.weight(1f),
        )
        if (dateActive) {
            Icon(
                Icons.Rounded.ArrowUpward,
                contentDescription = null,
                tint = accent,
                modifier = Modifier
                    .size(MenuTokens.MenuIcon)
                    .rotate(arrowRotation),
            )
        }
    }
    SongSort.entries
        .filter { it != SongSort.DATE_ADDED_ASC && it != SongSort.DATE_ADDED_DESC }
        .forEach { option ->
            MenuChoiceRow(
                label = option.localizedLabel(),
                selected = option == current,
                ink = ink,
                accent = accent,
                selectedDescription = selectedLabel,
            ) {
                AppSettings.setDetailSongSort(browseId, option)
                onChosen()
            }
        }
}

@Composable
private fun SongSort.localizedLabel(): String = when (this) {
    SongSort.DEFAULT -> stringResource(R.string.sort_default)
    SongSort.TITLE_ASC -> stringResource(R.string.sort_title_ascending)
    SongSort.TITLE_DESC -> stringResource(R.string.sort_title_descending)
    SongSort.DATE_ADDED_ASC -> stringResource(R.string.sort_date_added_oldest)
    SongSort.DATE_ADDED_DESC -> stringResource(R.string.sort_date_added)
}

/**
 * Whether this page id is one of the two device folders — `local:downloads` and
 * `local:all`, the tabbed Songs / Artists / Albums view.
 *
 * Asked rather than `startsWith("local:")` because that prefix now covers two
 * unlike pages: a folder, and one downloaded playlist, which is a plain track
 * listing under its own cover and wants the same chrome every other release page
 * gets. See [Downloads.PLAYLIST_PREFIX] for why they share a namespace at all.
 */
private fun String?.isDeviceFolder(): Boolean =
    this != null && startsWith("local:") && !startsWith(Downloads.PLAYLIST_PREFIX)

/**
 * Whether [videoId] is the track playing, and is known to be playing YouTube's
 * own copy — which decides whether the player menu leads with "Revert to
 * original" or with "Upgrade quality".
 *
 * See [QualityUpgrade.isKnownToBePlayingYouTubesOwn] for why "known" is doing
 * real work here: an unresolved track playing off the disk cache answers false,
 * and keeps the revert on offer.
 */
private fun playingYouTubesOwn(videoId: String, controller: MediaController?): Boolean {
    val item = controller?.currentMediaItem?.takeIf { it.mediaId == videoId } ?: return false
    return QualityUpgrade.isKnownToBePlayingYouTubesOwn(
        videoId,
        item.localConfiguration?.uri?.let(QualityUpgrade::cacheTag),
    )
}

/**
 * Whether [videoId] is the track playing, and is known to be playing a copy
 * that is not YouTube's own — a module's idea of the song, or an upgrade that
 * won the race for it.
 *
 * This is the positive form of the question the player menu used to ask, and
 * the difference is the whole of the "Revert to original" bug. The old
 * question was "not known to be YouTube's own", and that is also true of a
 * track nobody had looked at yet: a video row, a track whose source was
 * never resolved, a track the app had swapped for a catalogue copy without
 * the listener ever asking for an upgrade. The menu read that as "there is
 * an undo here" and offered an undo for something that had never been done.
 *
 * Between this and [playingYouTubesOwn] the menu can say what is actually
 * serving the track. A track neither can vouch for is one where the manual
 * "Upgrade quality" is the action that still makes sense.
 */
private fun playingASubstitute(videoId: String, controller: MediaController?): Boolean {
    val item = controller?.currentMediaItem?.takeIf { it.mediaId == videoId } ?: return false
    if (StreamChoice.isSubstitute(videoId)) return true
    val uri = item.localConfiguration?.uri ?: return false
    return QualityUpgrade.forcedStream(uri) != null
}

/** `M:SS`/`H:MM:SS`, the same shape [String?.durationMillis] parses back. */
private fun formatDurationText(ms: Long): String {
    val totalSeconds = ms / 1000
    val minutes = totalSeconds / 60
    val seconds = totalSeconds % 60
    return "%d:%02d".format(Locale.ROOT, minutes, seconds)
}

/**
 * How far short of the end a seek is allowed to land.
 *
 * Seeking to the final millisecond is indistinguishable from the track running
 * out, so it starts the next song — which is not what anyone dragging to the end
 * of the bar, or tapping the last line of a lyric, is asking for. A second back
 * from the end plays the outro instead.
 */
private const val SEEK_END_GUARD_MS = 1_000L

/**
 * How far a detail page scrolls before its title moves up into the bar.
 *
 * Roughly the height of the sleeve and the credit stacked above the Play pair,
 * so the two titles hand over as the header one leaves rather than sitting on
 * screen together. The bar cross-fades over 220ms, which absorbs the difference
 * between that estimate and a particular page's real header.
 */
private val DETAIL_TITLE_DROP = 320.dp

/**
 * How fast, a second, a mini-player pull has to be moving when the finger
 * lifts to decide open or closed on its own, wherever it got to — see
 * [MiniPlayerPull]. A flick is a whole gesture; only a slow pull is judged by
 * the distance it covered.
 */
private val PLAYER_PULL_FLING_VELOCITY = 400.dp

@Composable
private fun AppGlassNav(
    useFoldingNav: Boolean,
    tabs: List<BottomTab>,
    selectedIndex: Int,
    onTabSelected: (Int) -> Unit,
    scrollConnection: FloatingTabBarScrollConnection,
    search: NavSearchState,
    placeholder: String,
    song: Song?,
    isPlaying: Boolean,
    isLoading: Boolean,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
    onExpand: () -> Unit,
    controlsLocked: Boolean,
    onBlockedControl: () -> Unit,
    dock: PlayerDock?,
    pull: MiniPlayerPull?,
    animationsActive: Boolean,
) {
    if (useFoldingNav) {
        GlassFoldingNavBar(
            tabs = tabs,
            selectedIndex = selectedIndex,
            onTabSelected = onTabSelected,
            scrollConnection = scrollConnection,
            search = search,
            placeholder = placeholder,
            song = song,
            isPlaying = isPlaying,
            isLoading = isLoading,
            onPlayPause = onPlayPause,
            onNext = onNext,
            onPrevious = onPrevious,
            onExpand = onExpand,
            controlsLocked = controlsLocked,
            onBlockedControl = onBlockedControl,
            dock = dock,
            pull = pull,
            animationsActive = animationsActive,
            modifier = Modifier.fillMaxWidth(),
        )
    } else {
        GlassNavBar(
            tabs = tabs,
            selectedIndex = selectedIndex,
            onTabSelected = onTabSelected,
            scrollConnection = scrollConnection,
            song = song,
            isPlaying = isPlaying,
            isLoading = isLoading,
            onPlayPause = onPlayPause,
            onNext = onNext,
            onPrevious = onPrevious,
            onExpand = onExpand,
            controlsLocked = controlsLocked,
            onBlockedControl = onBlockedControl,
            dock = dock,
            pull = pull,
            animationsActive = animationsActive,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/** How long a tab swap takes: long enough to read as a move, short enough not to wait. */
private const val TAB_SWAP_MS = 240

/** The fade that rides with a tab swap. */
private const val TAB_SWAP_FADE_MS = 180

/** How long a pushed page takes to come in. */
private const val PAGE_PUSH_MS = 260

/** The fade that rides with a pushed page. */
private const val PAGE_FADE_MS = 200

private const val TAB_HOME = 0
private const val TAB_PODCASTS = 1
private const val TAB_RADIO = 2
internal const val TAB_LIBRARY = 3
private const val TAB_SEARCH = 4

/**
 * What a tab's key is prefixed with in the content switcher above.
 *
 * The index is read back off it there rather than off `selectedTab`, so the
 * prefix has to be the one thing both the writing and the reading agree on.
 */
private const val TAB_KEY = "tab:"

/**
 * How long the automatic video-to-audio switch keeps asking a controller
 * that has not caught up yet.
 *
 * A station's queue can take seconds to build, and the switch asks the
 * controller whether it is ready to be swapped before it tries; the answer
 * was being collected inside a window far shorter than that build.
 */
private const val VIDEO_UPGRADE_WAIT_MS = 20_000L

/** How often that question is asked while the controller catches up. */
private const val VIDEO_UPGRADE_POLL_MS = 150L

/** How many rows above the top a scroll-to-top animates; anything further is jumped to first. */
private const val SCROLL_TO_TOP_ANIMATED_ROWS = 6

/**
 * Back to the top of a tab's list, as a scroll the eye can follow.
 *
 * A long way down, the list first jumps to a few rows from the top and
 * animates only the rest: animating the whole distance would compose and
 * lay out every row in between, which is the frame cost the jump avoids,
 * and a scroll that long reads as a blur anyway.
 */
private suspend fun LazyListState.scrollToTopSmoothly() {
    if (firstVisibleItemIndex == 0 && firstVisibleItemScrollOffset == 0) return
    if (firstVisibleItemIndex > SCROLL_TO_TOP_ANIMATED_ROWS) scrollToItem(SCROLL_TO_TOP_ANIMATED_ROWS)
    animateScrollToItem(0)
}

/**
 * Opens a tracker's link where the file is hosted.
 *
 * The trackers hold links to files on other people's hosts; the app does
 * not fetch or play them, so the link is handed to whatever the device
 * opens links with. A device with nothing that can open it is not a crash
 * worth taking the app down for.
 */
private fun openUnreleasedLink(context: Context, url: String) {
    runCatching {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    }.onFailure { failure ->
        com.music.bitchord.data.TrackLog.w(
            "BitChord",
            "unreleased: could not open ${Uri.parse(url).host}: ${failure.message}",
        )
    }
}
