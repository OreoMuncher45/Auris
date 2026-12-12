package com.music.bitchord.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.music.bitchord.R
import com.music.bitchord.auth.AuthStore
import com.music.bitchord.auth.GoogleAccountSession
import com.music.bitchord.auth.YouTubeProfile
import com.music.bitchord.auth.profileId
import com.music.bitchord.auth.sessionId
import com.music.bitchord.auth.adjacentProfile
import com.music.bitchord.data.AppAnnouncements
import com.music.bitchord.data.AppUpdateChecker
import com.music.bitchord.data.LocalMediaRepository
import com.music.bitchord.data.LikeState
import com.music.bitchord.data.RatingTarget
import com.music.bitchord.data.presence.AndroidPresence
import com.music.bitchord.data.HomeFeedCache
import com.music.bitchord.data.YtMusicRepository
import com.music.bitchord.data.model.isUnresolvedSpotify
import com.music.bitchord.data.model.SPOTIFY_PENDING_PREFIX
import com.music.bitchord.data.spotify.SPOTIFY_ALBUM_PREFIX
import com.music.bitchord.data.spotify.SPOTIFY_ARTIST_PREFIX
import com.music.bitchord.data.spotify.SPOTIFY_CATEGORY_PREFIX
import com.music.bitchord.data.spotify.SPOTIFY_PAGE_PREFIX
import com.music.bitchord.data.spotify.SpotifyPages
import com.music.bitchord.data.spotify.SpotifyImporter
import com.music.bitchord.data.spotify.SpotifyLibrary
import com.music.bitchord.data.spotify.SpotifyTrack
import com.music.bitchord.data.lyrics.EmbeddedLyrics
import com.music.bitchord.data.lyrics.LyricLine
import com.music.bitchord.data.lyrics.LyricsRepository
import com.music.bitchord.data.lyrics.LyricsSource
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.data.settings.HomeProvider
import com.music.bitchord.data.apple.AppleMusicArtist
import com.music.bitchord.data.apple.AppleMusicCatalog
import com.music.bitchord.data.apple.AppleMusicHome
import com.music.bitchord.data.apple.AppleMusicLibrary
import com.music.bitchord.data.apple.AppleMusicSearch
import com.music.bitchord.data.spotify.SpotifyHomeSource
import com.music.bitchord.data.settings.withoutBlockedArtists
import com.music.bitchord.data.settings.withoutBlockedRecommendations
import com.music.bitchord.data.innertube.Innertube
import com.music.bitchord.data.innertube.PlaybackTracker
import com.music.bitchord.data.innertube.StreamResolver
import com.music.bitchord.auth.CapturedSession
import com.music.bitchord.auth.WebSessionMode
import com.music.bitchord.data.model.Account
import com.music.bitchord.data.model.AccountChannel
import com.music.bitchord.data.model.BrowseType
import com.music.bitchord.data.model.BrowseItem
import com.music.bitchord.data.model.DetailPage
import com.music.bitchord.data.model.HomeHeader
import com.music.bitchord.data.model.HomeShelf
import com.music.bitchord.data.model.isQuickPicksShelfTitle
import com.music.bitchord.data.model.withQuickPicks
import com.music.bitchord.data.model.orderHomeShelves
import com.music.bitchord.data.model.isEndlessMix
import com.music.bitchord.data.model.withoutRepeatsOf
import com.music.bitchord.data.model.LibraryPage
import com.music.bitchord.data.model.LibraryState
import com.music.bitchord.data.model.LikeStatus
import com.music.bitchord.data.model.MoodGenre
import com.music.bitchord.data.model.MoodGenreSection
import com.music.bitchord.data.model.PlaylistPrivacy
import com.music.bitchord.data.model.SearchFilter
import com.music.bitchord.data.model.SearchResult
import com.music.bitchord.data.audiobook.Audiobook
import com.music.bitchord.data.audiobook.AudiobookChapter
import com.music.bitchord.data.audiobook.LibriVox
import com.music.bitchord.data.podcast.ItunesPodcasts
import com.music.bitchord.data.podcast.ItunesShow
import com.music.bitchord.data.podcast.PodcastShelfCache
import com.music.bitchord.data.podcast.PodcastShelfCache.toHomeShelves
import com.music.bitchord.data.model.ShelfItem
import com.music.bitchord.data.model.yourMixes
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.SongMenu
import com.music.bitchord.data.model.songOrNull
import com.music.bitchord.data.model.SubscriptionState
import com.music.bitchord.data.model.UiState
import com.music.bitchord.data.unreleased.UnreleasedArtist
import com.music.bitchord.data.unreleased.UnreleasedArtistState
import com.music.bitchord.data.unreleased.UnreleasedDirectory
import com.music.bitchord.data.unreleased.UnreleasedSearchState
import com.music.bitchord.data.unreleased.UnreleasedTab
import com.music.bitchord.data.unreleased.UnreleasedTrackHit
import com.music.bitchord.data.unreleased.matches
import com.music.bitchord.data.unreleased.UnreleasedTracker
import com.music.bitchord.data.model.UserPlaylist
import com.music.bitchord.data.model.SearchHistoryEntity
import com.music.bitchord.data.model.EntityType
import com.music.bitchord.data.model.withoutRepeatedRecordings
import com.music.bitchord.data.settings.SearchHistory
import com.music.bitchord.download.Downloads
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import com.music.bitchord.data.sources.SourceKind
import com.music.bitchord.data.sources.SourceRegistry
import com.music.bitchord.data.sources.SourceResolver
import com.music.bitchord.data.sources.TrackMatcher
import com.music.bitchord.playback.AudioCache
import com.music.bitchord.playback.StreamChoice
import com.music.bitchord.ui.screens.CACHE_FOLDER_BROWSE_ID
import com.music.bitchord.ui.screens.matchesSearch
import com.music.bitchord.data.flow.FlowStore
import com.music.bitchord.data.liked.LikedCache
import com.music.bitchord.data.flow.FlowConfig
import com.music.bitchord.data.flow.FlowMood
import com.music.bitchord.data.flow.FlowRules
import com.music.bitchord.data.flow.FlowStatus
import com.music.bitchord.data.flow.FlowEngine
import com.music.bitchord.data.stats.ArtistFacts
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/** What the Search tab searches: YouTube Music, or the Local Music folder on this device. */

/**
 * Where the Search tab looks.
 *
 * Three catalogues, three sets of answers. The order is the order the
 * segmented control draws them in, and it is read by `ordinal` there.
 */
enum class SearchSource {
    /** YouTube Music's own search. */
    YOUTUBE,

    /** Spotify's own catalogue, read through the web player's backend. */
    SPOTIFY,

    /** Apple Music's catalogue, read through the web player's own bearer. */
    APPLE,

    /** The Local Music folder on this device. */
    LIBRARY,
}

class MainViewModel(app: Application) : AndroidViewModel(app) {

    private val authStore = AuthStore(app)

    private val _signedIn = MutableStateFlow(authStore.isSignedIn)
    val signedIn: StateFlow<Boolean> = _signedIn.asStateFlow()

    private val _home = MutableStateFlow<UiState<List<HomeShelf>>>(UiState.Loading)
    val home: StateFlow<UiState<List<HomeShelf>>> = _home.asStateFlow()

    /**
     * Every shelf the feed has brought, hidden ones included.
     *
     * The published feed leaves out the shelves the listener has hidden, so
     * this is what the shelf editor lists: a hidden shelf stays in the list,
     * marked as hidden, so it can be let back onto the page.
     */
    private val _homeShelfTitles = MutableStateFlow<List<String>>(emptyList())
    val homeShelfTitles: StateFlow<List<String>> = _homeShelfTitles.asStateFlow()

    /**
     * The feed as it came, in the feed's own order.
     *
     * The published feed is the ordered, filtered one. This is what the
     * order is applied to, so a change to the order — a shelf moved to the
     * top, a shelf hidden — can be carried out on the feed itself instead
     * of being painted over the top of it.
     */
    private val _homeRaw = MutableStateFlow<List<HomeShelf>>(emptyList())

    /**
     * What the page says above its shelves: a greeting, a grid of shortcuts,
     * and the chips it can be narrowed by.
     *
     * Null for a provider whose home is nothing but shelves — YouTube's has
     * never had a header, and this is not a change to it. Spotify's home has
     * all three, because Spotify's own does.
     */
    private val _homeHeader = MutableStateFlow<HomeHeader?>(null)
    val homeHeader: StateFlow<HomeHeader?> = _homeHeader.asStateFlow()

    /**
     * The chip the Spotify home is narrowed by.
     *
     * Kept here rather than in the screen, because the chip is part of the
     * *request*: Spotify's feed is asked for again with the chip in force,
     * and the answer replaces the page rather than filtering it.
     */
    private val homeFacet = MutableStateFlow("")

    /**
     * The quick-picks row's own songs, kept whether the row is on the page
     * or not.
     *
     * The page behind the arrow is the whole set. Hiding the row on Home is
     * a statement about the page, not about the set — so the songs live
     * here, where hiding cannot reach them.
     */
    private val _homeQuickPicksItems = MutableStateFlow<List<ShelfItem>>(emptyList())
    val homeQuickPicksItems: StateFlow<List<ShelfItem>> = _homeQuickPicksItems.asStateFlow()

    /**
     * Token for the next page of Home shelves; null once there's nothing
     * more. Declared here rather than by [loadMoreHome] because [init] calls
     * [loadHome] synchronously up to its first suspension point — a property
     * declared after [init] would still be null when that runs.
     */
    private var homeContinuation: String? = null

    /** Titles already on screen, so a later page can't repeat a shelf. */
    private val homeSeenTitles = mutableSetOf<String>()

    private val _homeLoadingMore = MutableStateFlow(false)

    /**
     * Requests still filling out the first Play page. The core feed and each
     * supplement browse run in parallel and publish as they land, so the list
     * goes Success while several shelves are still on the wire — counted here
     * so the feed can say more is coming instead of just ending mid-load.
     */
    private val _homePendingShelves = MutableStateFlow(0)

    /**
     * Last launch's page, drawn while this launch's is on the wire.
     *
     * Null once the fresh feed has replaced it, or when there was none to
     * draw. [publishHome] draws this in place of [_homeRaw] while it is set,
     * so the fresh shelves gather behind it and replace it in one swap rather
     * than one shelf at a time. See [HomeFeedCache].
     *
     * Declared here, ahead of [init], for the same reason as
     * [homeContinuation].
     */
    private var homeCachedRaw: List<HomeShelf>? = null

    /**
     * Whether the page on screen is [homeCachedRaw]. The page's own
     * loading placeholders are held back while it is: the cached page
     * already has its Recents and its tail, and a skeleton drawn over real
     * shelves would be a second page arriving.
     */
    private val _homeShowingCached = MutableStateFlow(false)

    /** True whenever shelves are still due at the end of the feed, from either source. */
    val homeLoadingMore: StateFlow<Boolean> =
        combine(_homeLoadingMore, _homePendingShelves, _homeShowingCached) { paging, pending, cached ->
            !cached && (paging || pending > 0)
        }.stateIn(viewModelScope, SharingStarted.Eagerly, false)

    private val _homeRecentlyPlayedLoading = MutableStateFlow(false)
    val homeRecentlyPlayedLoading: StateFlow<Boolean> =
        combine(_homeRecentlyPlayedLoading, _homeShowingCached) { loading, cached -> loading && !cached }
            .stateIn(viewModelScope, SharingStarted.Eagerly, false)
    private val homeLoadGeneration = AtomicLong(0L)

    private val _explore = MutableStateFlow<UiState<List<MoodGenreSection>>>(UiState.Loading)
    val explore: StateFlow<UiState<List<MoodGenreSection>>> = _explore.asStateFlow()

    /**
     * The podcast shows the account follows.
     *
     * A show is its own kind of thing — something you subscribe to, with
     * episodes under it — so it lives in a feed of its own rather than in
     * the playlist or album shelves.
     */
    private val _podcasts = MutableStateFlow<UiState<List<ShelfItem>>>(UiState.Loading)
    val podcasts: StateFlow<UiState<List<ShelfItem>>> = _podcasts.asStateFlow()

    /**
     * Discoverable podcast shelves for the podcasts page: a "Recommended"
     * shelf plus one per browse category, sourced from the Apple Podcasts
     * catalogue (iTunes Search API). Empty until the first fetch lands.
     */
    private val _podcastSections = MutableStateFlow<UiState<List<HomeShelf>>>(UiState.Loading)
    val podcastSections: StateFlow<UiState<List<HomeShelf>>> = _podcastSections.asStateFlow()

    /** collectionId -> show, so a tapped recommendation can open its feed. */
    private val itunesShows = ConcurrentHashMap<String, ItunesShow>()
    fun itunesShow(collectionId: String): ItunesShow? = itunesShows[collectionId]

    /** Episodes of the currently open Apple-catalogue podcast. */
    private val _itunesEpisodes = MutableStateFlow<UiState<List<Song>>>(UiState.Loading)
    val itunesEpisodes: StateFlow<UiState<List<Song>>> = _itunesEpisodes.asStateFlow()
    private var openItunesCollectionId: String? = null

    /** Opens an Apple-catalogue podcast and loads its episodes from the RSS feed. */
    fun openItunesPodcast(collectionId: String) {
        openItunesCollectionId = collectionId
        _itunesEpisodes.value = UiState.Loading
        viewModelScope.launch {
            // Saved shows (Continue/Liked) must open even when the search
            // cache is cold: rebuild from what we persisted, else look the
            // show up on Apple's directory by id.
            val show = itunesShows[collectionId]
                ?: com.music.bitchord.data.settings.PodcastLibrary.showInfo(collectionId)
                ?: runCatching { ItunesPodcasts.lookup(collectionId) }.getOrNull()
                ?: run {
                    _itunesEpisodes.value = UiState.Error("Show not found")
                    return@launch
                }
            itunesShows[collectionId] = show
            val result = runCatching { ItunesPodcasts.episodes(show) }
            if (result.isFailure) {
                _itunesEpisodes.value = UiState.Error(result.exceptionOrNull()!!.friendly())
                return@launch
            }
            // The whole feed, newest-first. A podcast's back catalogue is the
            // reason somebody opens it, so nothing is held back behind a
            // "load more" — see ItunesPodcasts.episodes.
            _itunesEpisodes.value = UiState.Success(result.getOrThrow())
        }
    }

    fun reloadItunesEpisodes() {
        openItunesCollectionId?.let { openItunesPodcast(it) }
    }

    // --- the user's own podcast shelves (Continue / Liked / Episodes for later) ---
    private val _podcastShelfVersion = MutableStateFlow(0)
    private fun refreshPodcastShelves() { _podcastShelfVersion.value++ }

    fun toggleLikedShow(collectionId: String, name: String, artist: String, artwork: String?, feedUrl: String? = null) {
        com.music.bitchord.data.settings.PodcastLibrary.toggleLikedShow(collectionId, name, artist, artwork, feedUrl)
        refreshPodcastShelves()
    }
    fun isLikedShow(collectionId: String): Boolean =
        com.music.bitchord.data.settings.PodcastLibrary.isLikedShow(collectionId)
    fun toggleEpisodeLater(song: Song) {
        com.music.bitchord.data.settings.PodcastLibrary.toggleEpisodeLater(song)
        refreshPodcastShelves()
    }
    fun isEpisodeLater(url: String): Boolean =
        com.music.bitchord.data.settings.PodcastLibrary.isEpisodeLater(url)
    /** Take an episode out of "Episodes for later" without toggling it back in. */
    fun removeLaterEpisode(url: String) {
        com.music.bitchord.data.settings.PodcastLibrary.removeLaterEpisode(url)
        refreshPodcastShelves()
    }
    fun toggleEpisodeLiked(song: Song) {
        com.music.bitchord.data.settings.PodcastLibrary.toggleEpisodeLiked(song)
        refreshPodcastShelves()
    }
    fun isEpisodeLiked(url: String): Boolean =
        com.music.bitchord.data.settings.PodcastLibrary.isEpisodeLiked(url)
    /** Take an episode out of "Continue listening". */
    fun removeRecentEpisode(url: String) {
        com.music.bitchord.data.settings.PodcastLibrary.removeRecentEpisode(url)
        refreshPodcastShelves()
    }
    /**
     * The episodes of one show the listener has played, most recent first.
     *
     * These are what a smart download takes: what has been heard already, and
     * the few episodes published since.
     */
    fun playedEpisodes(collectionId: String): List<Song> =
        com.music.bitchord.data.settings.PodcastLibrary.recentEpisodes()
            .filter { it.optString("collectionId") == collectionId }
            .map { o ->
                Song(
                    videoId = o.optString("url"),
                    title = o.optString("title"),
                    artist = o.optString("show"),
                    thumbnailUrl = o.optString("artwork").takeIf { it.isNotBlank() },
                )
            }

    /** Whether an episode is on the "Continue listening" shelf. */
    fun isEpisodeInContinueListening(url: String): Boolean =
        com.music.bitchord.data.settings.PodcastLibrary.recentEpisodes()
            .any { it.optString("url") == url }

    /**
     * The last episode listened to in one show — the anchor of a smart
     * download, and the episode a "Continue listening" shelf is built on.
     */
    fun lastListenedEpisode(collectionId: String): Song? =
        com.music.bitchord.data.settings.PodcastLibrary.lastListenedEpisode(collectionId)?.let { o ->
            Song(
                videoId = o.optString("url"),
                title = o.optString("title"),
                artist = o.optString("show"),
                thumbnailUrl = o.optString("artwork").takeIf { it.isNotBlank() },
            )
        }
    fun recordRecentShow(collectionId: String, name: String, artwork: String?, feedUrl: String? = null) {
        com.music.bitchord.data.settings.PodcastLibrary.recordRecentShow(collectionId, name, artwork, feedUrl)
        refreshPodcastShelves()
    }
    fun recordRecentEpisode(collectionId: String, showName: String, artwork: String?, feedUrl: String?, song: Song) {
        com.music.bitchord.data.settings.PodcastLibrary.recordRecentEpisode(collectionId, showName, artwork, feedUrl, song)
        refreshPodcastShelves()
    }

    private fun showItem(o: org.json.JSONObject) = ShelfItem(
        title = o.optString("name"),
        subtitle = "",
        thumbnailUrl = o.optString("artwork").takeIf { it.isNotBlank() },
        videoId = null,
        browseId = "itunes:" + o.optString("collectionId"),
    )

    val podcastContinueShelf: StateFlow<HomeShelf?> = _podcastShelfVersion.map {
        // "Continue listening": the exact last-played episodes, each resuming
        // at its saved second (MediaProgress) when tapped.
        val eps = com.music.bitchord.data.settings.PodcastLibrary.recentEpisodes()
        if (eps.isEmpty()) null else HomeShelf("Continue listening", eps.map { o ->
            ShelfItem(
                title = o.optString("title"),
                subtitle = o.optString("show"),
                thumbnailUrl = o.optString("artwork").takeIf { it.isNotBlank() },
                videoId = o.optString("url"),
                browseId = null,
            )
        })
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /**
     * The last listened podcast episodes, newest first.
     *
     * The whole set, not the shelf's handful: the shelf is what fits on a
     * screen and this is what the arrow behind it opens.
     */
    val continueListeningEpisodes: StateFlow<List<Song>> = _podcastShelfVersion.map {
        com.music.bitchord.data.settings.PodcastLibrary.recentEpisodes().map { o ->
            Song(
                videoId = o.optString("url"),
                title = o.optString("title"),
                artist = o.optString("show"),
                thumbnailUrl = o.optString("artwork").takeIf { it.isNotBlank() },
            )
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val podcastLikedShelf: StateFlow<HomeShelf?> = _podcastShelfVersion.map {
        val shows = com.music.bitchord.data.settings.PodcastLibrary.likedShows()
        if (shows.isEmpty()) null else HomeShelf("Liked podcasts", shows.map { showItem(it) })
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val podcastLaterShelf: StateFlow<HomeShelf?> = _podcastShelfVersion.map {
        val eps = com.music.bitchord.data.settings.PodcastLibrary.laterEpisodes()
        if (eps.isEmpty()) null else HomeShelf("Episodes for later", eps.map {
            ShelfItem(title = it.title, subtitle = it.artist, thumbnailUrl = it.thumbnailUrl,
                videoId = it.videoId, browseId = null)
        })
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** Live iTunes podcast search for the podcasts page's own search bar. */
    private val _itunesSearchQuery = MutableStateFlow("")
    val itunesSearchQuery: StateFlow<String> = _itunesSearchQuery.asStateFlow()
    private val _itunesSearchResults = MutableStateFlow<UiState<List<ShelfItem>>>(UiState.Success(emptyList()))
    val itunesSearchResults: StateFlow<UiState<List<ShelfItem>>> = _itunesSearchResults.asStateFlow()
    private var itunesSearchJob: Job? = null

    fun setItunesSearchQuery(query: String) {
        _itunesSearchQuery.value = query
        itunesSearchJob?.cancel()
        if (query.isBlank()) {
            _itunesSearchResults.value = UiState.Success(emptyList())
            return
        }
        itunesSearchJob = viewModelScope.launch {
            delay(350)
            _itunesSearchResults.value = UiState.Loading
            val state = runCatching { ItunesPodcasts.search(query, limit = 50) }.fold(
                onSuccess = { shows ->
                    shows.forEach { itunesShows[it.collectionId] = it }
                    UiState.Success(shows.map { it.toShelfItem() })
                },
                onFailure = { UiState.Error(it.friendly()) },
            )
            _itunesSearchResults.value = state
        }
    }

    /**
     * The books, from LibriVox.
     *
     * A public-domain library of recordings: no key, no account, no cookie —
     * which is why it can be read on a phone that has never signed in to
     * anything.
     */
    private val _audiobooks = MutableStateFlow<UiState<List<Audiobook>>>(UiState.Loading)
    val audiobooks: StateFlow<UiState<List<Audiobook>>> = _audiobooks.asStateFlow()

    /** The chapters of the book that is open. */
    private val _audiobookChapters = MutableStateFlow<UiState<List<AudiobookChapter>>>(UiState.Loading)
    val audiobookChapters: StateFlow<UiState<List<AudiobookChapter>>> = _audiobookChapters.asStateFlow()

    private val _selectedMoodGenre = MutableStateFlow<MoodGenre?>(null)
    val selectedMoodGenre: StateFlow<MoodGenre?> = _selectedMoodGenre.asStateFlow()

    private val _moodGenreShelves = MutableStateFlow<UiState<List<HomeShelf>>>(UiState.Loading)
    val moodGenreShelves: StateFlow<UiState<List<HomeShelf>>> = _moodGenreShelves.asStateFlow()

    private val _query = MutableStateFlow("")
    val query: StateFlow<String> = _query.asStateFlow()

    private val _results = MutableStateFlow<UiState<List<SearchResult>>?>(null)
    val results: StateFlow<UiState<List<SearchResult>>?> = _results.asStateFlow()

    /** The mixed YouTube Music result page is the fast, useful default. */
    private val _filter = MutableStateFlow(SearchFilter.ALL)
    val filter: StateFlow<SearchFilter> = _filter.asStateFlow()

    private val _searchLoadingMore = MutableStateFlow(false)
    val searchLoadingMore: StateFlow<Boolean> = _searchLoadingMore.asStateFlow()

    /**
     * What the search screen's Unreleased section is showing.
     *
     * Its own state rather than a row of the usual search results: an
     * unreleased track is not a YouTube video, has no id to play and no
     * rating to give, and the screen draws it differently.
     */
    private val _unreleasedSearch = MutableStateFlow<UnreleasedSearchState>(UnreleasedSearchState.Idle)
    val unreleasedSearch: StateFlow<UnreleasedSearchState> = _unreleasedSearch.asStateFlow()

    /** The unreleased tracks of the artist that is open, if one is. */
    private val _unreleasedArtist = MutableStateFlow<UnreleasedArtistState>(UnreleasedArtistState.Idle)
    val unreleasedArtist: StateFlow<UnreleasedArtistState> = _unreleasedArtist.asStateFlow()

    /**
     * The directory search in flight, if any.
     *
     * Kept so the next keystroke can cancel the one before it: two
     * directory searches racing would leave the older answer on screen
     * if it finished last.
     */
    private var unreleasedSearchJob: Job? = null

    /**
     * Which directory search is the current one.
     *
     * The job is cancelled when the query changes, but a cancelled answer
     * that had already been fetched could still publish; this says which
     * answer is wanted, so the older one knows it is not.
     */
    private var unreleasedSearchGeneration = 0

    /** Increments once per first-page request so the UI can reset its list. */
    private val _searchScrollReset = MutableStateFlow(0)
    val searchScrollReset: StateFlow<Int> = _searchScrollReset.asStateFlow()

    /** True while a committed search is in flight — gates suggestion/media callbacks. */
    private var searchSubmitted = false

    /**
     * What the search page offers while a query is being typed, led by the
     * query itself.
     *
     * Non-empty *is* the signal that the field is mid-edit, so the screen
     * needs no second flag: these rows are shown in place of the results
     * whenever there are any, and cleared the moment a search is actually run
     * — see [submitSearch], [searchFor].
     *
     * Element 0 is always the raw text as typed. It's put there by the
     * keystroke itself rather than taken from the response, so the row the
     * thumb is already heading for is correct before the network answers, and
     * stays correct if it never does — YouTube's list never contains the
     * half-typed text, only completions of it.
     */
    private val _suggestions = MutableStateFlow<List<String>>(emptyList())
    val suggestions: StateFlow<List<String>> = _suggestions.asStateFlow()

    /**
     * Live media results shown alongside typeahead suggestions. Populated by a
     * lightweight search that runs in parallel with text completions; the UI
     * renders these as playable track cards and browse items below the text
     * suggestion rows. Cleared when the user commits to a search or empties
     * the field.
     */
    private val _typeaheadResults = MutableStateFlow<List<SearchResult>>(emptyList())
    val typeaheadResults: StateFlow<List<SearchResult>> = _typeaheadResults.asStateFlow()

    /** Where the Search tab looks — see [setSearchSource]. */
    private val _searchSource = MutableStateFlow(SearchSource.YOUTUBE)
    val searchSource: StateFlow<SearchSource> = _searchSource.asStateFlow()

    /** Every track in the Local Music folder, read when the Library source is picked. */
    private val _librarySongs = MutableStateFlow<UiState<List<Song>>>(UiState.Loading)

    /**
     * The Library source's answer for the current query: the Local Music
     * folder narrowed by the same match its own filter box uses, so the two
     * places never disagree about what is on the device. Null while the field
     * is empty — there is nothing asked yet.
     */
    val libraryResults: StateFlow<UiState<List<Song>>?> = combine(_librarySongs, _query) { state, query ->
        val term = query.trim()
        when {
            term.isEmpty() -> null
            state is UiState.Success -> UiState.Success(state.data.filter { it.matchesSearch(term) })
            else -> state
        }
    }.flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    // The search pipeline's own state. Declared here, above [init], because
    // that is where the collector is started from and a property declared
    // below it would still be null when it runs. See [startSearchPipeline].

    /**
     * Buffered so an emission is never lost to a collector that happens to be
     * mid-search, and [BufferOverflow.DROP_OLDEST] because when two arrive
     * together the later one is the one meant.
     */
    private val searchRequests = MutableSharedFlow<SearchRequest>(
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    /**
     * The same arrangement as [searchRequests], for the typeahead — where the
     * drop policy earns its keep rather than just being safe: this one really
     * does take a keystroke each, and a fast typist's backlog should collapse
     * to the prefix they ended on instead of being worked through a letter at
     * a time.
     */
    private val suggestRequests = MutableSharedFlow<String>(
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    private val searchOwnership = SearchOwnership()

    /**
     * The last search handed to the pipeline, so a change of listener can ask
     * an account-private one again as the new listener.
     */
    private var lastSearchRequest: SearchRequest? = null

    /**
     * Results of recent searches, so a query searched before is answered
     * without asking again. That covers the two ways a query is repeated most:
     * a filter tab, which re-runs the same text against a different tab and
     * then usually goes back, and a term tapped out of the recent searches.
     *
     * Its other half is [prefixMatch], which is what the typeahead makes worth
     * keeping: picking "coldplay yellow" off a list is normally preceded by
     * having searched "coldplay", and those results are close enough to leave
     * up for the moment the narrower one takes rather than blanking the page
     * to a spinner.
     */
    /**
     * The job that is filling a Spotify page.
     *
     * Kept so that opening the same page again does not start a second
     * matching pass over the same rows, and so the job can be cancelled with
     * the page. Nothing waits on it: the rows it produces upgrade the page in
     * place, and a row that has not been matched yet is queued as its own
     * Spotify catalogue entry and resolved when it plays — see
     * [com.music.bitchord.data.model.asSpotifyQueueRow].
     */
    private val spotifyPageJobs = java.util.concurrent.ConcurrentHashMap<String, Job>()

    private data class SearchCacheEntry(
        val rows: List<SearchResult>,
        val continuation: String?,
        /** Spotify's next page is an offset; YouTube Music's is a token. */
        val nextOffset: Int? = null,
    )

    private data class SearchSession(
        val key: String,
        val ticket: SearchTicket,
        val filter: SearchFilter,
        val continuation: String?,
        val nextOffset: Int? = null,
        val source: SearchSource = SearchSource.YOUTUBE,
        val query: String = "",
    )

    private val searchCache = LruCache<String, SearchCacheEntry>(SEARCH_CACHE_ENTRIES)

    /**
     * Up to a hundred pages of results is a few megabytes the system can have
     * back when it asks. The newest few are kept, so the search on screen
     * still pages on from where it is. Unregistered in [onCleared].
     */
    private val onMemoryPressure: () -> Unit = { searchCache.trimToSize(SEARCH_CACHE_TRIMMED) }
    private var searchSession: SearchSession? = null

    /** Synced lyrics for whatever is playing; null while unknown or absent. */
    private val _lyrics = MutableStateFlow<List<LyricLine>?>(null)
    val lyrics: StateFlow<List<LyricLine>?> = _lyrics.asStateFlow()

    /** Which of the four databases [lyrics] came from, for the panel's credit. */
    private val _lyricsSource = MutableStateFlow<LyricsSource?>(null)
    val lyricsSource: StateFlow<LyricsSource?> = _lyricsSource.asStateFlow()

    /**
     * Whether the lookup for the current track has finished. [lyrics] alone
     * can't tell "still looking" apart from "looked, found nothing" — both
     * are null — and the player needs that distinction to show "Lyrics not
     * available" only once it actually means that.
     */
    private val _lyricsChecked = MutableStateFlow(false)
    val lyricsChecked: StateFlow<Boolean> = _lyricsChecked.asStateFlow()

    private var lyricsJob: Job? = null
    private val manualLyricsJobs = mutableMapOf<LyricsSource, Job>()

    private val _lyricsProviderStates = MutableStateFlow(
        LyricsSource.entries.associateWith { LyricsProviderState.NOT_FETCHED },
    )
    val lyricsProviderStates: StateFlow<Map<LyricsSource, LyricsProviderState>> =
        _lyricsProviderStates.asStateFlow()

    /** Completed hits are retained for the playing track so choosing one is instant. */
    private val lyricsProviderResults = ConcurrentHashMap<LyricsSource, LyricsRepository.Result>()

    private data class LyricsRequest(
        val videoId: String,
        val title: String,
        val artist: String,
        val durationMs: Long,
        val album: String?,
    )

    private var currentLyricsRequest: LyricsRequest? = null
    private var lyricsGeneration = 0L
    private var selectedLyricsSource: LyricsSource? = null

    /**
     * What the loaded lyrics are for. Both the track *and* the settings that
     * chose them, so switching a source on or off re-runs the lookup rather
     * than leaving the last answer sitting on a player that would now find a
     * different one.
     */
    private var lyricsFor: LyricsLookupKey? = null

    /**
     * Called as the playing track changes; cheap no-op when already loaded.
     *
     * [localUri] is the file this track plays from when it is on the device,
     * and it is tried before the network: a downloaded track had its lyrics
     * fetched once already and written into its own file (see `LyricsTag`), so
     * asking the same servers again is a round trip to arrive at a string that
     * is on disk — and one that fails outright with the connection off, which
     * is what made a downloaded song show nothing offline.
     */
    fun loadLyrics(
        videoId: String,
        title: String,
        artist: String,
        durationMs: Long,
        album: String? = null,
        localUri: String? = null,
    ) {
        val sources = if (AppSettings.syncedLyrics.value) {
            AppSettings.lyricsSources.value
        } else {
            emptySet()
        }
        val key = LyricsLookupKey(
            videoId, sources, AppSettings.lyricsSourceOrder.value, AppSettings.prioritizeSyllableSync.value,
        )
        if (lyricsFor == key) {
            // The lookup is already running, perhaps still reading the file
            // without a length; keep the length for when it needs one.
            if (durationMs > 0L) currentLyricsRequest = currentLyricsRequest
                ?.takeIf { it.videoId == videoId && it.durationMs <= 0L }?.copy(durationMs = durationMs)
                ?: currentLyricsRequest
            return
        }
        // The duration lands a beat after the track, and a database match needs
        // it. Turned away here rather than inside the job below: claiming the
        // lookup first and giving it up asynchronously means the very re-trigger
        // that carries the duration can arrive while the claim still stands, be
        // dropped as a duplicate, and leave the track marked as being looked up
        // by nobody — which is what left a paused track loading for ever, since
        // pausing is when the duration is most likely to arrive a frame late.
        if (localUri == null && durationMs <= 0L) return
        lyricsFor = key
        lyricsGeneration += 1
        val generation = lyricsGeneration
        currentLyricsRequest = LyricsRequest(videoId, title, artist, durationMs, album)
        selectedLyricsSource = null
        manualLyricsJobs.values.forEach(Job::cancel)
        manualLyricsJobs.clear()
        lyricsProviderResults.clear()
        _lyricsProviderStates.value =
            LyricsSource.entries.associateWith { LyricsProviderState.NOT_FETCHED }
        _lyrics.value = null
        _lyricsSource.value = null
        lyricsJob?.cancel()
        if (sources.isEmpty()) {
            // Switched off, or every source unticked. Nothing to look up, and
            // nothing to say about it — the player drops the lyric strip
            // rather than reporting a track with no lyrics.
            _lyricsChecked.value = true
            return
        }
        _lyricsChecked.value = false
        lyricsJob = viewModelScope.launch {
            // The file first, and without the duration gate below: a length is
            // only needed to *match* a track against a stranger's database, and
            // nothing is being matched here — these lyrics were written into
            // this exact file, for this exact recording.
            // Plain words from the file: shown at once, but they only stand in
            // until a source answers with timing. Most taggers store lyrics
            // untimed (an MP3's USLT nearly always is), and ending the lookup
            // on them would cost every such file the synced lyrics it got
            // before the file's own words were read at all.
            var embeddedPlain: List<LyricLine>? = null
            if (localUri != null) {
                EmbeddedLyrics.forUri(getApplication(), localUri)?.let { embedded ->
                    _lyrics.value = embedded
                    // No source to name: what the file records is the lyrics,
                    // not which of the eight services they came from months ago.
                    _lyricsSource.value = null
                    _lyricsChecked.value = true
                    if (EmbeddedLyrics.isSynced(embedded)) return@launch
                    embeddedPlain = embedded
                }
            }
            // A length that came in while the file was read.
            val lengthMs = durationMs.takeIf { it > 0L }
                ?: currentLyricsRequest?.takeIf { it.videoId == videoId }?.durationMs ?: 0L
            if (lengthMs <= 0L) {
                // Duration arrives a beat after the track does; wait for it.
                lyricsFor = null
                return@launch
            }
            val found = LyricsRepository.lyrics(
                videoId, title, artist, lengthMs, album, sources,
                AppSettings.lyricsSourceOrder.value, AppSettings.prioritizeSyllableSync.value,
                onSourceStarted = { source -> providerStarted(generation, source) },
                onSourceResult = { source, result ->
                    providerFinished(generation, source, result)
                },
                onSourceCancelled = { source -> providerCancelled(generation, source) },
            )
            val picked = selectedLyricsSource?.let(lyricsProviderResults::get)
            // The file's own words beat a stranger's untimed copy; only timing,
            // or a provider the listener picked by hand, displaces them.
            val selected = picked
                ?: found?.takeIf { embeddedPlain == null || EmbeddedLyrics.isSynced(it.lines) }
            if (selected == null && embeddedPlain != null) {
                _lyrics.value = embeddedPlain
                _lyricsSource.value = null
            } else {
                _lyrics.value = selected?.lines
                _lyricsSource.value = selected?.source
            }
            _lyricsChecked.value = true
        }
    }

    /**
     * Selects a provider from the player drawer. Completed hits are applied
     * from memory; misses are inert; only an untouched provider goes online.
     */
    fun selectLyricsProvider(source: LyricsSource) {
        val request = currentLyricsRequest ?: return
        when (_lyricsProviderStates.value[source]) {
            LyricsProviderState.FOUND -> {
                selectedLyricsSource = source
                lyricsProviderResults[source]?.let(::showLyricsResult)
            }
            LyricsProviderState.FETCHING -> {
                // Apply it as soon as the already-running automatic attempt completes.
                selectedLyricsSource = source
            }
            LyricsProviderState.NOT_FETCHED, null -> {
                selectedLyricsSource = source
                fetchLyricsProvider(request, lyricsGeneration, source)
            }
            LyricsProviderState.NOT_FOUND -> Unit
        }
    }

    private fun fetchLyricsProvider(
        request: LyricsRequest,
        generation: Long,
        source: LyricsSource,
    ) {
        if (manualLyricsJobs[source]?.isActive == true) return
        manualLyricsJobs[source] = viewModelScope.launch {
            LyricsRepository.lyrics(
                videoId = request.videoId,
                title = request.title,
                artist = request.artist,
                durationMs = request.durationMs,
                album = request.album,
                sources = setOf(source),
                order = listOf(source),
                prioritizeSyllableSync = false,
                onSourceStarted = { provider -> providerStarted(generation, provider) },
                onSourceResult = { provider, result ->
                    providerFinished(generation, provider, result)
                },
                onSourceCancelled = { provider -> providerCancelled(generation, provider) },
            )
        }
    }

    private fun providerStarted(generation: Long, source: LyricsSource) {
        if (generation != lyricsGeneration) return
        _lyricsProviderStates.update { it + (source to LyricsProviderState.FETCHING) }
    }

    private fun providerFinished(
        generation: Long,
        source: LyricsSource,
        result: LyricsRepository.Result?,
    ) {
        if (generation != lyricsGeneration) return
        if (result == null) {
            _lyricsProviderStates.update { it + (source to LyricsProviderState.NOT_FOUND) }
            return
        }
        lyricsProviderResults[source] = result
        _lyricsProviderStates.update { it + (source to LyricsProviderState.FOUND) }
        if (selectedLyricsSource == source) showLyricsResult(result)
    }

    private fun providerCancelled(generation: Long, source: LyricsSource) {
        if (generation != lyricsGeneration) return
        _lyricsProviderStates.update { states ->
            if (states[source] == LyricsProviderState.FETCHING) {
                states + (source to LyricsProviderState.NOT_FETCHED)
            } else {
                states
            }
        }
        // A tap may have selected a provider while the priority race was still
        // using it. If that race then cancels the loser, honour the tap with a
        // dedicated request instead of leaving the row stuck at "Fetching".
        if (selectedLyricsSource == source) {
            currentLyricsRequest?.let { fetchLyricsProvider(it, generation, source) }
        }
    }

    private fun showLyricsResult(result: LyricsRepository.Result) {
        _lyrics.value = result.lines
        _lyricsSource.value = result.source
        _lyricsChecked.value = true
    }

    private val _account = MutableStateFlow<Account?>(null)
    val account: StateFlow<Account?> = _account.asStateFlow()

    /**
     * The channels this login can act as. Empty until the picker asks for
     * them — it is one more request per sign-in and nothing else on the
     * settings page needs the answer.
     */
    private val _channels = MutableStateFlow<List<AccountChannel>>(emptyList())
    val channels: StateFlow<List<AccountChannel>> = _channels.asStateFlow()

    private val _channelsLoading = MutableStateFlow(false)
    val channelsLoading: StateFlow<Boolean> = _channelsLoading.asStateFlow()

    /**
     * The chosen channel's [AccountChannel.key], or null while the app is
     * acting as whichever channel YouTube Music serves by default.
     */
    private val _selectedChannelKey = MutableStateFlow(
        authStore.activeSession?.activeProfileId ?: authStore.channelPageId ?: authStore.channelDataSyncId,
    )
    val selectedChannelKey: StateFlow<String?> = _selectedChannelKey.asStateFlow()

    private val _selectedChannelName = MutableStateFlow(
        authStore.activeSession?.profiles?.firstOrNull { it.profileId == authStore.activeProfileId }?.name
            ?: authStore.channelName,
    )
    val selectedChannelName: StateFlow<String?> = _selectedChannelName.asStateFlow()

    /** Source of truth for Google sessions and their YouTube identities. */
    private val _googleAccounts = MutableStateFlow(authStore.sessions)
    val googleAccounts: StateFlow<List<GoogleAccountSession>> = _googleAccounts.asStateFlow()
    private val _activeAccountId = MutableStateFlow(authStore.activeSession?.accountId)
    val activeAccountId: StateFlow<String?> = _activeAccountId.asStateFlow()
    private val _activeProfileId = MutableStateFlow(authStore.activeProfileId)
    val activeProfileId: StateFlow<String?> = _activeProfileId.asStateFlow()

    private val _history = MutableStateFlow<UiState<List<Song>>>(UiState.Loading)
    val history: StateFlow<UiState<List<Song>>> = _history.asStateFlow()

    private val _library = MutableStateFlow<UiState<LibraryPage>>(UiState.Loading)
    val library: StateFlow<UiState<LibraryPage>> = _library.asStateFlow()

    /** In-memory cache is partitioned by account and profile; it is never shared. */
    private data class ListenerSnapshot(
        val account: Account?, val library: UiState<LibraryPage>,
        val history: UiState<List<Song>>, val playlists: List<UserPlaylist>,
        val owned: Map<String, Boolean>,
    )
    private val listenerCache = mutableMapOf<String, ListenerSnapshot>()

    /**
     * Album / artist / playlist pages, as a stack — opening an artist from an
     * album page and pressing back returns to the album, not to search.
     */
    private val _detailStack = MutableStateFlow<List<DetailPage>>(emptyList())

    /** Which opening of each browse id is the current one; see [markDetailOpened]. Main thread only. */
    private val detailOpenings = HashMap<String, Long>()
    private var detailOpeningCount = 0L

    /** Records that [browseId] was just pushed, returning that opening's number. */
    private fun markDetailOpened(browseId: String): Long =
        (++detailOpeningCount).also { detailOpenings[browseId] = it }

    /** Whether the page opened as [opening] is still on the stack, not closed or reopened since. */
    private fun isDetailOpen(browseId: String, opening: Long): Boolean =
        detailOpenings[browseId] == opening && _detailStack.value.any { it.opening == opening }
    val detailStack: StateFlow<List<DetailPage>> = _detailStack.asStateFlow()

    private val _releaseLibrary = MutableStateFlow<Map<String, LibraryState>>(emptyMap())

    /**
     * Library state of releases that are only a card on some page — the artist
     * page's top release — keyed by browse id. They have no page of their own on
     * the stack to carry it, so it is read off the release and kept here.
     */
    val releaseLibrary: StateFlow<Map<String, LibraryState>> = _releaseLibrary.asStateFlow()

    /** Reads whether the release [browseId] is saved, once; a no-op if already known. */
    fun loadReleaseLibrary(browseId: String) {
        if (browseId in _releaseLibrary.value) return
        viewModelScope.launch {
            YtMusicRepository.releaseLibraryState(browseId).getOrNull()?.let { state ->
                _releaseLibrary.value += (browseId to state)
            }
        }
    }

    /** Saves the release [browseId] to the library or takes it out, as [toggleLibrary] does for a page. */
    fun toggleReleaseLibrary(browseId: String) {
        if (!requireSignIn()) return
        viewModelScope.launch {
            val current = _releaseLibrary.value[browseId]
                ?: YtMusicRepository.releaseLibraryState(browseId).getOrNull()
                ?: return@launch
            val target = !current.saved
            _releaseLibrary.value += (browseId to current.copy(saved = target))
            if (YtMusicRepository.setSaved(current.playlistId, target).isSuccess) {
                libraryStale = true
            } else {
                _releaseLibrary.value += (browseId to current)
            }
        }
    }


    /** Set once per launch if GitHub has a release newer than this build. */
    val updateAvailable: StateFlow<AppUpdateChecker.UpdateInfo?> = AppUpdateChecker.available

    /** The next unseen server-driven notice aimed at this build. */
    val announcement: StateFlow<AppAnnouncements.Announcement?> = AppAnnouncements.current

    // ---- Ratings, library and playlists -------------------------------------

    /**
     * Ratings this session has set, which win over whatever the library feed
     * last said.
     *
     * Kept apart from the library rather than folded into it because the two
     * answer different questions: Liked Music is what YouTube knew when the
     * page was fetched, and this is what the user has done since. Layering
     * them ([likeStatuses]) means a tap shows immediately without the library
     * having to be re-fetched, and a later refresh can't undo it.
     */
    /** Every rating known for this account: the library's, then this session's. */
    val likeStatuses: StateFlow<Map<String, LikeStatus>> =
        combine(_library, LikeState.overrides, RatingTarget.resolved) { library, overrides, resolved ->
            val liked = (library as? UiState.Success)?.data?.likedSongs
                ?.associate { it.videoId to LikeStatus.LIKE }
                .orEmpty()
            val statuses = liked + overrides
            if (resolved.isEmpty()) return@combine statuses
            // A resolved row shows the rating of the recording it points at:
            // the row has no rating of its own, and the recording is what the
            // heart writes. A row this session has rated keeps its own
            // answer, because that is the newer of the two.
            val next = statuses.toMutableMap()
            resolved.forEach { (rowId, videoId) ->
                val status = statuses[videoId] ?: return@forEach
                if (overrides[rowId] == null) next[rowId] = status
            }
            next
        }
            // Built off Main: the library's liked songs can run to thousands,
            // and this map is rebuilt for every liked-music page that is seeded
            // and every Spotify row that is resolved. Readers of `.value` only
            // need the latest known map; the combine already delivered it
            // after a dispatch before this moved.
            .flowOn(Dispatchers.Default)
            .stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())

    /**
     * The session's own rating is read straight from [LikeState] first.
     * [likeStatuses] is built off Main, so for a moment after a tap it can
     * still hold the previous rating; a second tap in that moment would read
     * it and send the same rating again. Overrides already win in the
     * combined map, so once it is current the answer is the same.
     */
    fun likeStatusOf(videoId: String): LikeStatus =
        LikeState.overrides.value[videoId]
            ?: likeStatuses.value[videoId]
            ?: LikeStatus.INDIFFERENT

    /**
     * The rating of [song], for a row that may not be a YouTube row.
     *
     * A Spotify row carries a synthetic id that means nothing to the rating
     * API, so its rating is the rating of the recording it was resolved to.
     * Before it has been resolved there is no rating to show, which is the
     * same as none.
     */
    fun likeStatusOf(song: Song): LikeStatus {
        // Pending ratings first, as in the id overload: the row's own, then
        // the recording it resolved to, which is what the combined map shows.
        val overrides = LikeState.overrides.value
        overrides[song.videoId]?.let { return it }
        val resolved = RatingTarget.videoIdFor(song.videoId)
        if (resolved != null) overrides[resolved]?.let { return it }
        val direct = likeStatuses.value[song.videoId]
        if (direct != null) return direct
        if (resolved == null) return LikeStatus.INDIFFERENT
        return likeStatuses.value[resolved] ?: LikeStatus.INDIFFERENT
    }

    /**
     * Sets (or clears) the thumbs rating on [videoId].
     *
     * Written to the screen first and rolled back if YouTube refuses. A rating
     * is a one-tap, low-stakes action taken while a song is playing; waiting
     * on a round trip before the heart fills reads as the tap not having
     * registered, and people tap again.
     */
    fun setLike(videoId: String, status: LikeStatus) {
        if (!requireSignIn()) return
        val previous = likeStatusOf(videoId)
        if (previous == status) return
        bumpRecordingRating(videoId)
        LikeState.set(videoId, status)
        viewModelScope.launch {
            val taken = try {
                writeLikeWithRetry(videoId, status, previous)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                com.music.bitchord.data.TrackLog.w(
                    "BitChord",
                    "like: writing $status for $videoId threw: ${e.message}; the heart goes back",
                    about = videoId,
                )
                false
            }
            if (!taken) LikeState.set(videoId, previous)
        }
    }

    /**
     * [writeLike] with one quiet retry before the heart is put back.
     *
     * The connection and the session are both things that can fail once and
     * work a moment later — and a like that lands two seconds late is a like
     * that landed, where a heart that empties itself reads as the app having
     * thrown the tap away. One retry, not a loop: a rating YouTube actually
     * refuses is refused the second time too.
     */
    private suspend fun writeLikeWithRetry(
        videoId: String,
        status: LikeStatus,
        previous: LikeStatus,
        onAccepted: () -> Unit = {},
    ): Boolean {
        if (writeLike(videoId, status, previous, onAccepted)) return true
        delay(LIKE_RETRY_DELAY_MS)
        return writeLike(videoId, status, previous, onAccepted)
    }

    /**
     * Writes a rating to YouTube Music and does the housekeeping around it.
     *
     * Shared by the plain path and the Spotify-row path, which differ only in
     * which id is written and which key the screen is watching.
     *
     * The call answering is not the same as the rating having changed: YouTube
     * Music answers a write it declines with HTTP 200 and a toast saying so,
     * so "the request was made" and "the song is in Liked Music" are two
     * different facts. The write is read back through
     * [com.music.bitchord.data.LikeVerification], and only a disagreement it
     * believes counts as a refusal — which is what lets the caller try another
     * copy of the same recording instead of putting the heart back and losing
     * the like.
     *
     * @return whether YouTube took it.
     */
    private suspend fun writeLike(
        videoId: String,
        status: LikeStatus,
        previous: LikeStatus,
        // Runs as soon as YouTube accepts the rating, before the library
        // housekeeping below, which can suspend and be cancelled.
        onAccepted: () -> Unit = {},
    ): Boolean {
        val refused = YtMusicRepository.rate(videoId, status).exceptionOrNull()
        if (refused != null) {
            com.music.bitchord.data.TrackLog.w(
                "BitChord",
                "like: YouTube refused $status for $videoId: ${refused.message}; the heart goes back to $previous",
                about = videoId,
            )
            return false
        }
        // Liked Music membership, not the row's own menu: a catalogue row is
        // not the copy being rated, and a video upload's menu can say something
        // the account does not have. The page read for the verdict is the one
        // the new row is placed from below, so it costs nothing extra.
        val verdict = com.music.bitchord.data.LikeVerification.verify(videoId, status)
        if (!verdict.accepted) {
            com.music.bitchord.data.TrackLog.w(
                "BitChord",
                "like: YouTube answered the $status call for $videoId but the like did not take",
                about = videoId,
            )
            return false
        }
        com.music.bitchord.data.TrackLog.d(
            "BitChord",
            "like: YouTube took $status for $videoId",
            about = videoId,
        )
        onAccepted()
        // Housekeeping: it cannot un-like the song, so its failure must not put
        // the heart back on a rating that did land.
        try {
            // Liked Music is now out of date either way.
            libraryStale = true
            if (status != LikeStatus.LIKE) {
                dropFromLikedLists(videoId)
            } else {
                prependLikedRow(verdict.likedPage)
                // Liked Music downloaded whole is a promise about a moving
                // list: a track liked now belongs on the device now, not at
                // the next scheduled pass. Adding to an ordinary playlist
                // already refreshed it here; liking did not, so new likes
                // were never downloaded at all.
                com.music.bitchord.download.DownloadedPlaylistSync.refresh(
                    getApplication(),
                    YtMusicRepository.LIKED_MUSIC,
                    force = true,
                )
            }
            // Clearing the heart means forgetting the song, not
            // demoting it — see [forgetFromLibrary].
            val unliked = previous == LikeStatus.LIKE &&
                status == LikeStatus.INDIFFERENT
            if (unliked) forgetFromLibrary(videoId)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            com.music.bitchord.data.TrackLog.w(
                "BitChord",
                "like: $status for $videoId landed, but the follow-up failed: ${e.message}",
                about = videoId,
            )
        }
        return true
    }

    /**
     * Takes an un-liked track out of the library as well, and reports whether
     * it did.
     *
     * Liking and saving are two independent flags on YouTube's side, and
     * clearing only the first leaves the song saved — still feeding the
     * Library tab's Artists shelf, still in the library feeds, with nowhere
     * left in this app to reach it and finish the job. Clearing the heart
     * reads as "forget this song", so it clears both.
     *
     * The token is fetched here rather than taken from [songMenu] because the
     * heart in the player never opens a menu, so there is often nothing
     * cached to take. One extra request, on an action nobody performs in bulk.
     * A song that was never saved has no removal token and this is a no-op.
     */
    private suspend fun forgetFromLibrary(videoId: String): Boolean {
        val menu = YtMusicRepository.songMenu(videoId).getOrNull() ?: return false
        val token = menu.removeFromLibraryToken?.takeIf { menu.inLibrary } ?: return false
        if (YtMusicRepository.setLibraryStatus(token).isFailure) return false
        // The menu may be the one on screen; don't leave it offering a
        // removal that has already happened.
        _songMenu.value = _songMenu.value?.copy(inLibrary = false)
        return true
    }

    /**
     * Takes an un-liked track out of the lists that exist *because* it was
     * liked — the Library tab's Liked Music section, and the Liked Music page
     * itself if it happens to be open.
     *
     * Marking the library stale isn't enough on its own: that only acts when
     * the tab is next opened, and un-liking is nearly always done from inside
     * one of these two lists, looking straight at the row. Leaving it there
     * reads as the tap not having worked — the menu says "Like" again while
     * the song sits in Liked Music.
     *
     * Only ever removes. A track liked from somewhere else doesn't get spliced
     * into a list that YouTube orders for itself; the next fetch places it.
     */
    private fun dropFromLikedLists(videoId: String) {
        LikedCache.drop(listenerKey(), videoId)
        val library = (_library.value as? UiState.Success)?.data
        if (library != null && library.likedSongs.any { it.videoId == videoId }) {
            _library.value = UiState.Success(
                library.copy(likedSongs = library.likedSongs.filterNot { it.videoId == videoId }),
            )
        }
        _detailStack.value = _detailStack.value.map { page ->
            val songs = (page.songs as? UiState.Success)?.data
            if (page.browseId != YtMusicRepository.LIKED_MUSIC || songs == null) {
                page
            } else {
                page.copy(songs = UiState.Success(songs.filterNot { it.videoId == videoId }))
            }
        }
    }

    /**
     * The catalogue track a video row was matched to.
     *
     * A community playlist's rows are video uploads, and YouTube's own
     * artwork for one is the video's thumbnail — a frame of a music video
     * where the record's cover belongs. Once the app knows the release behind
     * the row, the page is told to wear it, so a list of songs stops
     * advertising a still from a video for tracks that have a sleeve.
     */
    fun noteConvertedTrack(videoId: String, audio: Song) {
        _detailStack.value = _detailStack.value.map { page ->
            val songs = (page.songs as? UiState.Success)?.data ?: return@map page
            var changed = false
            val rewritten = songs.map { song ->
                if (song.videoId == videoId && song.thumbnailUrl != audio.thumbnailUrl) {
                    changed = true
                    song.copy(
                        thumbnailUrl = audio.thumbnailUrl,
                        albumId = song.albumId ?: audio.albumId,
                        albumName = song.albumName ?: audio.albumName,
                    )
                } else {
                    song
                }
            }
            if (changed) page.copy(songs = UiState.Success(rewritten)) else page
        }
    }

    /**
     * A fresh like lands on top without a refetch: one first-page read,
     * merged into the cache, the open Liked page and the library list.
     * Next library load would place it anyway; this just skips the wait.
     *
     * @param fresh rows already read back by
     *   [com.music.bitchord.data.LikeVerification] when the write was checked —
     *   the page that proved the like is the page to place it from, so this
     *   only fetches when the verification had none to give.
     */
    private suspend fun prependLikedRow(fresh: List<Song>? = null) {
        val rows = fresh ?: YtMusicRepository.browseSongs(YtMusicRepository.LIKED_MUSIC)
            .getOrNull()?.songs.orEmpty()
        if (rows.isEmpty()) return
        LikedCache.mergeTop(listenerKey(), rows)
        _detailStack.value = _detailStack.value.map { page ->
            if (page.browseId != YtMusicRepository.LIKED_MUSIC) return@map page
            val songs = (page.songs as? UiState.Success)?.data.orEmpty()
            val known = songs.mapTo(HashSet()) { it.videoId }
            page.copy(songs = UiState.Success(rows.filter { known.add(it.videoId) } + songs))
        }
        val library = (_library.value as? UiState.Success)?.data ?: return
        val knownLib = library.likedSongs.mapTo(HashSet()) { it.videoId }
        val top = rows.filter { knownLib.add(it.videoId) }
        if (top.isNotEmpty()) {
            _library.value = UiState.Success(library.copy(likedSongs = top + library.likedSongs))
        }
    }

    /** The heart: liked becomes neutral, anything else becomes liked. */
    fun toggleLike(videoId: String) = setLike(
        videoId,
        if (likeStatusOf(videoId) == LikeStatus.LIKE) LikeStatus.INDIFFERENT else LikeStatus.LIKE,
    )

    /**
     * The heart, for a row that may not be a YouTube row.
     *
     * A Spotify row is rated through the YouTube recording behind it: the
     * rating API takes a YouTube video id, and the row's own id is a
     * synthetic one that the API refuses — which used to leave the heart
     * doing nothing at all on every track found in Spotify's catalogue or
     * through a Spotify search.
     *
     * The row is resolved first, and the answer kept, so the second tap costs
     * nothing. Nothing to write against means nothing is written: the row
     * keeps its rating rather than being given a fake one.
     */
    fun toggleLike(song: Song) {
        if (!requireSignIn()) return
        if (!RatingTarget.isRowId(song.videoId)) {
            toggleLike(song.videoId)
            return
        }
        val previous = likeStatusOf(song)
        val target = if (previous == LikeStatus.LIKE) LikeStatus.INDIFFERENT else LikeStatus.LIKE
        rateRow(song, target)
    }

    /**
     * One rating at a time per row, in tap order. Without it a quick second
     * tap could finish its lookup and write first, and the older tap would
     * then land on top of it. Rows don't wait on each other. [Mutex] is fair,
     * and each launch reaches the lock before its first suspension, so the
     * queue is the order the taps came in.
     */
    private val rowRatingLocks = ConcurrentHashMap<String, Mutex>()

    /**
     * Per row: the latest tap's number, and the last rating the server took.
     * Main-thread only, like every caller of [rateRow].
     */
    private val rowRatingVersion = HashMap<String, Int>()
    private val rowRatingConfirmed = HashMap<String, LikeStatus>()

    /**
     * Per row with taps in flight: the row's own override before the first of
     * them, or null if it had none. An unconfirmed run settles back to this,
     * not to the fallback the tap toggled from: an unresolved row reads as
     * INDIFFERENT only because its recording isn't known yet, and writing
     * that down would mask the recording's real rating once it resolves.
     */
    private val rowRatingBefore = HashMap<String, LikeStatus?>()

    /** What an in-flight row settles to: the server-confirmed rating, else its state before the taps. */
    private fun settleRow(rowId: String) {
        val confirmed = rowRatingConfirmed.remove(rowId)
        val before = rowRatingBefore.remove(rowId)
        if (confirmed != null) LikeState.set(rowId, confirmed) else LikeState.restore(rowId, before)
    }

    /**
     * Parent of every queued row rating, so that switching listener can cancel
     * them in one go: a tap made as one account must never be written to, or
     * shown for, the next one.
     */
    private var rowRatingJobs = SupervisorJob(viewModelScope.coroutineContext[Job])

    /**
     * Per recording id: bumped by every direct rating of it ([setLike]) and by
     * each row write through it, so a row write that finishes late only
     * updates the recording's heart if nothing has rated it since.
     */
    private val recordingRatingVersion = HashMap<String, Int>()

    /**
     * Active while [onWebSession] has installed candidate credentials that have
     * not been validated yet. Row ratings don't write during it: until the
     * candidate is accepted, a write would go to an account that may never
     * become the listener. Reads filed under a listener (the library, a
     * page's continuation) wait for it to end before they capture whose
     * credentials they go out with.
     */
    private val credentialsInValidation = CandidateValidation()

    private fun cancelRowRatings() {
        // A cancelled tap was never sent: put each row back to what the server
        // has, rather than leave its optimistic heart behind.
        for (rowId in rowRatingBefore.keys.toList()) settleRow(rowId)
        rowRatingJobs.cancel()
        rowRatingJobs = SupervisorJob(viewModelScope.coroutineContext[Job])
        rowRatingLocks.clear()
        rowRatingVersion.clear()
        rowRatingConfirmed.clear()
        rowRatingBefore.clear()
        recordingRatingVersion.clear()
    }

    private fun bumpRecordingRating(videoId: String): Int =
        ((recordingRatingVersion[videoId] ?: 0) + 1).also { recordingRatingVersion[videoId] = it }

    /**
     * Rates a row that is rated through the recording behind it.
     *
     * The heart shows [target] at once, under the row's own id, so it fills on
     * the tap rather than after the lookup. Only the latest tap's completion
     * touches the screen: an older one finishing while a newer tap is still
     * queued would otherwise put back a rating the user already tapped past,
     * and the next tap would toggle from the wrong state. When the latest
     * finishes, the heart shows the last rating the server confirmed, or, if
     * none got through, the row's own state before the first tap (see
     * [rowRatingBefore]).
     */
    private fun rateRow(song: Song, target: LikeStatus) {
        val rowId = song.videoId
        val listener = listenerKey()
        val version = (rowRatingVersion[rowId] ?: 0) + 1
        // The first tap of a run: what the screen shows is what the server has.
        if (version == 1) rowRatingBefore[rowId] = LikeState.overrides.value[rowId]
        rowRatingVersion[rowId] = version
        LikeState.set(rowId, target)
        viewModelScope.launch(rowRatingJobs) {
            rowRatingLocks.getOrPut(rowId) { Mutex() }.withLock {
                try {
                    // Held off during sign-in validation — but waited out, not
                    // dropped. A tap made while a candidate account was being
                    // checked used to be discarded and the heart put back, which
                    // reads as the app refusing to keep a like.
                    credentialsInValidation.awaitSettled()
                    if (listenerKey() != listener) return@withLock
                    // The recordings that could be this row, best first. The one
                    // playback worked out (when it did) leads; the rest are the
                    // same track with YouTube's other copies behind it.
                    var candidates = RatingTarget.candidates(song)
                    // The recording behind a catalogue row is resolved when the
                    // track starts, so it is normally in hand. When it is not — a
                    // search that failed, or one still in flight — ask once more
                    // rather than put the heart back: a like that costs a second
                    // request is better than a like that never happened.
                    if (candidates.isEmpty()) {
                        delay(LIKE_RETRY_DELAY_MS)
                        if (listenerKey() != listener) return@withLock
                        candidates = RatingTarget.candidates(song)
                    }
                    // Checked again after each suspension: the listener can change
                    // while the lookup or the request is out.
                    if (listenerKey() != listener) return@withLock
                    if (candidates.isEmpty()) {
                        com.music.bitchord.data.TrackLog.w(
                            "BitChord",
                            "like: no YouTube recording behind $rowId; the heart goes back to ${rowRatingBefore[rowId]}",
                            about = rowId,
                        )
                        return@withLock
                    }
                    // The same recording is on YouTube more than once, and a write
                    // aimed at one copy can be declined where another copy is not.
                    // That is the difference between "this song liked" and "the
                    // next one did not" — it depends on the copy, not the song.
                    // The next copy is only tried when the one before it was
                    // refused, and only the first gets the quiet retry: a second
                    // attempt on each would be six requests for one tap.
                    var written: String? = null
                    for ((index, candidate) in candidates.withIndex()) {
                        val recordingVersion = bumpRecordingRating(candidate)
                        val previousThere = likeStatusOf(candidate)
                        // Confirmed the moment YouTube accepts it, so a cancel
                        // during the housekeeping settles to it, not to the
                        // pre-tap state.
                        val accepted = if (index == 0) {
                            writeLikeWithRetry(candidate, target, previousThere) {
                                rowRatingConfirmed[rowId] = target
                            }
                        } else {
                            writeLike(candidate, target, previousThere) {
                                rowRatingConfirmed[rowId] = target
                            }
                        }
                        if (listenerKey() != listener) return@withLock
                        if (!accepted) continue
                        written = candidate
                        // The heart, and every other row holding this song, must
                        // read the rating off the copy that actually took it.
                        if (RatingTarget.videoIdFor(rowId) != candidate) {
                            RatingTarget.rememberAccepted(rowId, candidate)
                        }
                        // Only if nothing rated this copy directly while the write
                        // was out: that later rating is the one the server kept.
                        if (recordingRatingVersion[candidate] == recordingVersion) {
                            LikeState.set(candidate, target)
                        }
                        break
                    }
                    if (written == null) {
                        com.music.bitchord.data.TrackLog.w(
                            "BitChord",
                            "like: YouTube took $target for none of $rowId's ${candidates.size} " +
                                "recording(s) (${candidates.joinToString()}); the heart goes back",
                            about = rowId,
                        )
                    }
                } finally {
                    // Settled exactly once, on both the way out and the way a
                    // lookup or a write throws: a heart left filled with
                    // nothing written behind it reads as a like that did not
                    // go into Liked Music.
                    if (listenerKey() == listener && rowRatingVersion[rowId] == version) {
                        rowRatingVersion.remove(rowId)
                        settleRow(rowId)
                    }
                }
            }
        }
    }

    /** As [toggleLike], for the thumb-down. */
    fun toggleDislike(videoId: String): LikeStatus? {
        if (!requireSignIn()) return null
        val previous = likeStatusOf(videoId)
        setLike(
            videoId,
            if (previous == LikeStatus.DISLIKE) {
                LikeStatus.INDIFFERENT
            } else {
                LikeStatus.DISLIKE
            },
        )
        return previous
    }

    /**
     * The thumb-down, for a row that may not be a YouTube row.
     *
     * The same arrangement as [toggleLike]: a Spotify row is rated through
     * the YouTube recording behind it, because the rating API takes a YouTube
     * video id and the row's own id is a synthetic one.
     */
    fun toggleDislike(song: Song): LikeStatus? {
        if (!requireSignIn()) return null
        if (!RatingTarget.isRowId(song.videoId)) return toggleDislike(song.videoId)
        val previous = likeStatusOf(song)
        val target = if (previous == LikeStatus.DISLIKE) LikeStatus.INDIFFERENT else LikeStatus.DISLIKE
        rateRow(song, target)
        return previous
    }

    /**
     * Resolves a Spotify row to the recording behind it, before the heart is
     * asked about.
     *
     * The resolution is the one thing the heart needs and the row does not
     * carry: without it the heart cannot show the rating of a recording that
     * was liked earlier, and the first tap pays for a lookup the player has
     * usually already made.
     */
    fun prepareRatingTarget(song: Song) {
        if (!RatingTarget.isRowId(song.videoId)) return
        if (RatingTarget.videoIdFor(song.videoId) != null) return
        viewModelScope.launch { RatingTarget.resolve(song) }
    }

    /**
     * Saves the album or playlist [browseId] to the library, or takes it out.
     *
     * Written to the screen first and rolled back if YouTube refuses, for the
     * same reason [setLike] is: it is one tap on a page the user is looking at,
     * and a control that waits on a round trip before it changes reads as a tap
     * that missed.
     *
     * A page with no [DetailPage.library] is one YouTube never offered to save
     * — a local page, an auto-playlist, a generated mix — and the UI has no
     * control on it to have been tapped, so this is a no-op rather than a guess.
     */
    fun toggleLibrary(browseId: String) {
        val page = _detailStack.value.firstOrNull { it.browseId == browseId } ?: return
        val current = page.library ?: return
        // Apple and Spotify releases are saved in this app's own library, not
        // on the YouTube account: the + has to mean the same thing on every
        // catalogue, and it must not need a YouTube sign-in to work. The card
        // points at the release, so opening it again reaches the live page
        // rather than a downloaded snapshot — nothing lands On Device.
        if (isSavedReleaseId(browseId)) {
            val target = !current.saved
            if (target) {
                com.music.bitchord.data.spotify.SavedReleaseStore.save(
                    com.music.bitchord.data.spotify.SavedRelease(
                        browseId = browseId,
                        title = page.title,
                        subtitle = page.subtitle,
                        thumbnailUrl = page.thumbnailUrl,
                        isAlbum = page.type == BrowseType.ALBUM,
                    ),
                )
            } else {
                com.music.bitchord.data.spotify.SavedReleaseStore.remove(browseId)
            }
            setSavedOnPage(browseId, target)
            return
        }
        if (!requireSignIn()) return
        val target = !current.saved
        setSavedOnPage(browseId, target)
        viewModelScope.launch {
            if (YtMusicRepository.setSaved(current.playlistId, target).isSuccess) {
                // The Library tab's Albums/Playlists shelf is now out of date.
                libraryStale = true
            } else {
                setSavedOnPage(browseId, current.saved)
            }
        }
    }

    /**
     * Whether [browseId] is a catalogue release saved by [SavedReleaseStore]
     * rather than by the YouTube account.
     */
    private fun isSavedReleaseId(browseId: String): Boolean = when {
        // The account's own Apple library is already saved by Apple. Its + is
        // not this store's to toggle: adding a card for it here would leave a
        // duplicate in the Playlists/Albums shelf and never touch the account.
        browseId.startsWith(com.music.bitchord.data.model.APPLE_LIBRARY_PREFIX) -> false
        browseId.startsWith("apple:") -> true
        browseId.startsWith("spotify:") -> true
        else -> false
    }

    /**
     * The library state of an Apple or Spotify release, or null when the page
     * is not a release that can be saved (an artist, a category, a mix).
     */
    private fun savedReleaseState(browseId: String, type: BrowseType): LibraryState? {
        if (!isSavedReleaseId(browseId)) return null
        if (type != BrowseType.ALBUM && type != BrowseType.PLAYLIST) return null
        return LibraryState(
            playlistId = browseId,
            saved = com.music.bitchord.data.spotify.SavedReleaseStore.contains(browseId),
        )
    }

    /**
     * Subscribes to the artist page [browseId]'s channel, or unsubscribes.
     *
     * The release equivalent is [toggleLibrary], and this behaves the same way:
     * optimistic, rolled back on refusal, and a no-op on a page whose header
     * never offered a subscribe button — a signed-out response among them.
     */
    fun toggleSubscription(browseId: String) {
        if (!requireSignIn()) return
        val current = _detailStack.value
            .firstOrNull { it.browseId == browseId }?.subscription ?: return
        val target = !current.subscribed
        setSubscribedOnPage(browseId, target)
        viewModelScope.launch {
            if (YtMusicRepository.setSubscribed(current.channelId, target).isSuccess) {
                // The Library tab's Subscriptions shelf is now out of date.
                libraryStale = true
            } else {
                setSubscribedOnPage(browseId, current.subscribed)
            }
        }
    }

    /** As [setSavedOnPage], for the artist header's subscribe button. */
    private fun setSubscribedOnPage(browseId: String, subscribed: Boolean) {
        _detailStack.value = _detailStack.value.map { page ->
            val subscription = page.subscription
            if (page.browseId != browseId || subscription == null) {
                page
            } else {
                page.copy(subscription = subscription.copy(subscribed = subscribed))
            }
        }
    }

    /**
     * Restates whether a page is saved. By id rather than by index: the user may
     * have pushed or popped pages while the write was in flight.
     */
    private fun setSavedOnPage(browseId: String, saved: Boolean) {
        _detailStack.value = _detailStack.value.map { page ->
            val library = page.library
            if (page.browseId != browseId || library == null) {
                page
            } else {
                page.copy(library = library.copy(saved = saved))
            }
        }
    }

    /**
     * The open track menu's account state, or null while it is still being
     * fetched. Only one menu can be open at a time, so one slot is enough.
     */
    private val _songMenu = MutableStateFlow<SongMenu?>(null)
    val songMenu: StateFlow<SongMenu?> = _songMenu.asStateFlow()

    private var songMenuJob: Job? = null

    /** In-flight liked-library continuation sync — see [syncLikedMusic]. */
    private var likedSyncJob: Job? = null

    /**
     * The in-flight load of each detail page, by browse id.
     *
     * Opening the same page again replaces its load rather than leaving the
     * first one running beside it. That mattered most offline on a big
     * downloaded playlist: each open started another verified walk over the
     * same hundreds of files, and each new one had to share the disk and the
     * thread pool with the ones before it — so the page took longer every time
     * it was opened. One load per page at a time, always the newest.
     */
    private val detailLoadJobs = mutableMapOf<String, Job>()

    /**
     * Loads the account state behind an opening track menu — the library
     * tokens, and any rating the response happens to state.
     *
     * The rating is only ever taken when it *adds* something: a LIKE or a
     * DISLIKE the library couldn't have told us, such as a disliked track or
     * one liked past the tenth page of Liked Music. An INDIFFERENT is
     * discarded.
     *
     * That asymmetry is not fussiness. This lookup reads a watch queue, and a
     * watch queue routinely renders a liked track with no rating on it at all;
     * believing that silence downgraded songs sitting in Liked Music to
     * "not liked" a beat after their menu opened — the label changing under
     * the user, with no request sent and nothing removed.
     */
    fun loadSongMenu(videoId: String?) {
        songMenuJob?.cancel()
        _songMenu.value = null
        if (videoId == null || !_signedIn.value) return
        songMenuJob = viewModelScope.launch {
            val menu = YtMusicRepository.songMenu(videoId).getOrNull() ?: return@launch
            _songMenu.value = menu
            LikeState.rememberStated(videoId, menu.likeStatus)
        }
    }

    /** The account's own playlists, for the picker and the library tab. */
    private val _playlists = MutableStateFlow<List<UserPlaylist>>(emptyList())
    val playlists: StateFlow<List<UserPlaylist>> = _playlists.asStateFlow()

    private val _playlistsLoading = MutableStateFlow(false)
    val playlistsLoading: StateFlow<Boolean> = _playlistsLoading.asStateFlow()

    /** Re-fetched rather than cached for the session: playlists are edited here. */
    fun loadPlaylists() {
        if (!_signedIn.value || _playlistsLoading.value) return
        val identity = listenerKey()
        _playlistsLoading.value = true
        viewModelScope.launch {
            YtMusicRepository.userPlaylists().onSuccess { if (identity == listenerKey()) _playlists.value = it }
            if (identity == listenerKey()) _playlistsLoading.value = false
        }
    }

    /**
     * The library feed's Playlists shelf, rewritten by [edit].
     *
     * Every playlist edit has to do this by hand, because the library tab reads
     * `_library` and nothing else — [playlists] is the picker's list, not the
     * tab's — so a rename that only updated that list left the card on screen
     * still bearing the old name.
     *
     * Re-fetching instead is what this replaces, and it did not work: YouTube's
     * `FEmusic_liked_playlists` is eventually consistent, and a fetch fired the
     * moment an edit returns reliably answers with the state from *before* it.
     * So the edit was applied, the feed denied it, and the denial is what
     * reached the screen — the bug this exists to fix. The re-fetch still
     * happens, via [libraryStale], once the tab is next opened and the feed has
     * caught up.
     *
     * A shelf that isn't there yet is created by [edit] returning rows for it
     * (a first playlist has no shelf to add to), and one left empty is dropped —
     * see [LibraryScreen], which draws the create tile with or without a shelf.
     */
    private fun editPlaylistShelf(edit: (List<ShelfItem>) -> List<ShelfItem>) {
        val page = (_library.value as? UiState.Success)?.data ?: return
        val existing = page.shelves.firstOrNull { it.title == YtMusicRepository.PLAYLISTS_SHELF }
        val items = edit(existing?.items.orEmpty())
        if (items == existing?.items) return
        val shelves = when {
            existing == null && items.isEmpty() -> return
            // No shelf yet: this is the account's first playlist, so the feed
            // has never had one to send. Leads the page, as the feed orders it.
            existing == null ->
                listOf(HomeShelf(YtMusicRepository.PLAYLISTS_SHELF, items)) + page.shelves
            // Emptied by deleting the last playlist. Dropped rather than left as
            // a heading over nothing; the create tile is drawn either way.
            items.isEmpty() -> page.shelves.filterNot { it === existing }
            else -> page.shelves.map { if (it === existing) existing.copy(items = items) else it }
        }
        _library.value = UiState.Success(page.copy(shelves = shelves))
    }

    /**
     * Restates a playlist's name everywhere it is currently drawn: its card in
     * the library, the picker's list, and its own open page — header and top
     * bar both, which read [DetailPage.title].
     */
    private fun setPlaylistTitle(playlist: UserPlaylist, title: String) {
        _playlists.value = _playlists.value.map {
            if (it.playlistId == playlist.playlistId) it.copy(title = title) else it
        }
        editPlaylistShelf { items ->
            items.map { if (it.browseId == playlist.browseId) it.copy(title = title) else it }
        }
        _detailStack.value = _detailStack.value.map {
            if (it.browseId == playlist.browseId) it.copy(title = title) else it
        }
    }

    /**
     * Renames a collection of the listener's own — a folder — and says so
     * everywhere it is named, its open page most of all.
     *
     * The store does the naming; this restates it on the page, which reads
     * [DetailPage.title] and would otherwise keep the old one.
     */
    fun renameLocalCollection(browseId: String, title: String) {
        val name = title.trim()
        if (name.isBlank()) return
        _detailStack.value = _detailStack.value.map {
            if (it.browseId == browseId) it.copy(title = name) else it
        }
    }

    /**
     * Closes the page of a collection that is gone — a folder that was
     * deleted, which has nothing left to show.
     */
    fun closeLocalCollection(browseId: String) {
        _detailStack.value = _detailStack.value.filterNot { it.browseId == browseId }
    }

    /**
     * Adds [song] to every playlist in [playlists] — the picker's ticked rows —
     * and reports how each went, once, when they all have.
     *
     * Not optimistic, unlike a rating: the picker closes on the tap and there is
     * nothing left of it to update, and a playlist that shows a track it turned
     * out not to have taken is worse than one that shows it a moment late. The
     * playlist's own page is the exception — see [addOne].
     *
     * YouTube itself has no objection to a duplicate row, so whether the track
     * is already there is checked here, against the playlist's open page or a
     * fresh fetch of it, and a real duplicate is never sent.
     *
     * One at a time rather than all at once: each check reads the playlist it
     * is about, and a burst of parallel edits is exactly what YouTube answers
     * with a rate limit. The duplicate check is per playlist, so a track
     * already in one of them is skipped there and still added to the rest.
     */
    fun addToPlaylists(
        playlists: List<UserPlaylist>,
        song: Song,
        onResult: (added: Int, alreadyThere: Int, failed: Int) -> Unit = { _, _, _ -> },
    ) {
        if (!requireSignIn() || playlists.isEmpty()) return
        viewModelScope.launch {
            val outcomes = playlists.map { addOne(it, song) }
            onResult(
                outcomes.count { it == AddOutcome.ADDED },
                outcomes.count { it == AddOutcome.ALREADY_THERE },
                outcomes.count { it == AddOutcome.FAILED },
            )
        }
    }

    private enum class AddOutcome { ADDED, ALREADY_THERE, FAILED }

    /**
     * The YouTube video id a row is added to a playlist under.
     *
     * A YouTube row is its own id. A row from another catalogue — Apple,
     * Spotify, a source module — has only catalogue metadata, and the
     * playlist endpoint takes a YouTube id, so the recording is looked up
     * the same way the heart looks it up. Null means no recording was found,
     * and the caller leaves that row out instead of sending an id the
     * endpoint will refuse.
     */
    private suspend fun youtubeIdFor(song: Song): String? =
        if (RatingTarget.isRowId(song.videoId)) RatingTarget.resolve(song) else song.videoId

    /**
     * Adds every track of a release — an album, a playlist — to the playlists
     * the picker ticked.
     *
     * A release is a hundred tracks at a time, and YouTube's edit endpoint
     * takes them in batches of fifty, so a long release is sent in several
     * batches. One playlist at a time: a burst of parallel edits is exactly
     * what the endpoint answers with a rate limit.
     *
     * The tracks the playlist already has are left out. YouTube has no
     * objection to a duplicate row, and a copy of one playlist inside another
     * is not what anyone meant.
     */
    fun addSongsToPlaylists(
        playlists: List<UserPlaylist>,
        songs: List<Song>,
        onResult: (playlistsAdded: Int, tracksAdded: Int, alreadyThere: Int, failed: Int) -> Unit =
            { _, _, _, _ -> },
    ) {
        if (!requireSignIn() || playlists.isEmpty() || songs.isEmpty()) return
        viewModelScope.launch {
            val outcomes = playlists.map { addReleaseTo(it, songs) }
            onResult(
                outcomes.count { it.first == AddOutcome.ADDED },
                outcomes.sumOf { it.second },
                outcomes.count { it.first == AddOutcome.ALREADY_THERE },
                outcomes.count { it.first == AddOutcome.FAILED },
            )
        }
    }

    /**
     * Files a release into one playlist, and says how many tracks went in.
     */
    private suspend fun addReleaseTo(playlist: UserPlaylist, songs: List<Song>): Pair<AddOutcome, Int> {
        val openSongs = (_detailStack.value.firstOrNull { it.browseId == playlist.browseId }
            ?.songs as? UiState.Success)?.data
        val known = openSongs
            ?: YtMusicRepository.allSongs(playlist.browseId).getOrNull()
        val existing = known?.mapNotNull { it.videoId }?.toSet()
        // A release from Apple or Spotify reaches this point with catalogue
        // row ids, not YouTube ones. Sending those to the playlist endpoint
        // asks YouTube about videos that do not exist, and every batch is
        // refused — which is the bare "Failed" the picker used to show. Each
        // row is resolved to the recording behind it first; rows with no
        // recording are left out rather than failing the whole release.
        val resolved = songs.map { song -> song to youtubeIdFor(song) }
        val resolvable = resolved.mapNotNull { (_, id) -> id }.distinct()
        if (resolvable.isEmpty()) return AddOutcome.FAILED to 0
        val ids = resolvable.filter { id -> existing == null || id !in existing }
        if (ids.isEmpty()) return AddOutcome.ALREADY_THERE to 0
        var failed = false
        val addedIds = mutableListOf<String>()
        ids.chunked(ADD_TO_PLAYLIST_BATCH).forEach { batch ->
            val result = YtMusicRepository.addToPlaylist(playlist.playlistId, batch)
            if (result.isFailure) {
                failed = true
            } else {
                addedIds += batch
            }
        }
        libraryStale = true
        val addedSet = addedIds.toSet()
        // The playlist's own page may be open behind the picker.
        appendToOpenPlaylist(
            playlist.browseId,
            resolved.filter { (_, id) -> id != null && id in addedSet }.map { it.first },
        )
        // A playlist that was downloaded whole is a promise about a moving
        // thing: these tracks are now part of it, so they belong on the device
        // too.
        com.music.bitchord.download.DownloadedPlaylistSync.refresh(
            getApplication(),
            playlist.browseId,
            force = true,
        )
        return (if (failed) AddOutcome.FAILED else AddOutcome.ADDED) to addedIds.size
    }

    private suspend fun addOne(playlist: UserPlaylist, song: Song): AddOutcome {
        val openSongs = (_detailStack.value.firstOrNull { it.browseId == playlist.browseId }
            ?.songs as? UiState.Success)?.data
        val known = openSongs
            ?: YtMusicRepository.allSongs(playlist.browseId).getOrNull()
        if (known?.any { it.videoId == song.videoId } == true) return AddOutcome.ALREADY_THERE
        val videoId = youtubeIdFor(song) ?: return AddOutcome.FAILED
        return YtMusicRepository.addToPlaylist(playlist.playlistId, listOf(videoId)).fold(
            onSuccess = { added ->
                libraryStale = true
                // The playlist's page may be open behind the picker — it is
                // reachable from a row's own menu on it — so the track goes
                // into it for the same reason [addSuggestedSong] does.
                appendToOpenPlaylist(playlist.browseId, song, added[song.videoId])
                // A playlist that was downloaded whole is a promise about a
                // moving thing: this track is now part of it, so it belongs on
                // the device too. Looked at now rather than at the next
                // scheduled pass, because this is the moment the listener
                // knows it happened.
                com.music.bitchord.download.DownloadedPlaylistSync.refresh(
                    getApplication(),
                    playlist.browseId,
                    force = true,
                )
                AddOutcome.ADDED
            },
            onFailure = { AddOutcome.FAILED },
        )
    }

    /**
     * Creates a playlist, seeded with [song] when the flow started from a
     * track's menu — one request, so it can't half-succeed into an empty
     * playlist the user has to add to again.
     */
    fun createPlaylist(title: String, privacy: PlaylistPrivacy, song: Song? = null) {
        if (!requireSignIn()) return
        val name = title.trim().ifBlank { text(R.string.new_playlist) }
        viewModelScope.launch {
            // The seed is a YouTube id even when the menu was opened on a row
            // from another catalogue — see [youtubeIdFor].
            val seed = song?.let { youtubeIdFor(it) }
            YtMusicRepository.createPlaylist(
                title = name,
                privacy = privacy,
                videoIds = listOfNotNull(seed),
            ).fold(
                onSuccess = { playlistId ->
                    // Nothing to look up for a playlist this account has just
                    // made: it is the owner by construction, so its card is
                    // editable the moment it appears rather than one request
                    // after someone holds it.
                    setPlaylistOwned("VL$playlistId", true)
                    libraryStale = true
                    val created = UserPlaylist(
                        playlistId = playlistId,
                        title = name,
                        // Only what this request itself establishes. Both
                        // surfaces that draw it leave a blank one out, so an
                        // unseeded playlist gets a card of just its name rather
                        // than a guess at what the feed will call it.
                        subtitle = if (song != null) "1 song" else "",
                        thumbnailUrl = song?.thumbnailUrl,
                    )
                    // Drawn from what was just sent rather than waited for: the
                    // library feed does not have this playlist yet, and the
                    // fetch that used to run here answered without it — see
                    // [editPlaylistShelf]. Leads the shelf because it is the
                    // newest, which is the order the feed itself comes in.
                    _playlists.value = listOf(created) +
                        _playlists.value.filterNot { it.playlistId == created.playlistId }
                    editPlaylistShelf { items ->
                        listOf(
                            ShelfItem(
                                title = created.title,
                                subtitle = created.subtitle,
                                thumbnailUrl = created.thumbnailUrl,
                                videoId = null,
                                browseId = created.browseId,
                            ),
                        ) + items.filterNot { it.browseId == created.browseId }
                    }
                },
                onFailure = {},
            )
        }
    }

    fun createPlaylistWithVideoIds(
        title: String,
        privacy: PlaylistPrivacy,
        videoIds: List<String>,
        songs: List<Song> = emptyList(),
        /** [savedLocally] is true when the playlist went to this device, not YouTube Music. */
        onResult: ((browseId: String?, title: String, savedLocally: Boolean) -> Unit)? = null,
    ) {
        val name = title.trim().ifBlank { text(R.string.new_playlist) }
        viewModelScope.launch {
            if (authStore.isSignedIn) {
                // A picker can be filled from an Apple, Spotify or imported
                // playlist, where the ids are catalogue rows rather than
                // YouTube videos. The songs travel beside the ids, so each row
                // is resolved the same way the heart and the add-to-playlist
                // path resolve it before YouTube is asked to seed anything.
                val seeds = when {
                    songs.size == videoIds.size -> songs.map { youtubeIdFor(it) }
                    else -> videoIds.map { id -> id.takeUnless { RatingTarget.isRowId(it) } }
                }.filterNotNull().distinct()
                val initialBatch = seeds.take(50)
                YtMusicRepository.createPlaylist(
                    title = name,
                    privacy = privacy,
                    videoIds = initialBatch,
                ).fold(
                    onSuccess = { playlistId ->
                        if (seeds.size > 50) {
                            seeds.drop(50).chunked(50).forEach { chunk ->
                                YtMusicRepository.addToPlaylist(playlistId, chunk)
                            }
                        }
                        setPlaylistOwned("VL$playlistId", true)
                        libraryStale = true
                        val created = UserPlaylist(
                            playlistId = playlistId,
                            title = name,
                            subtitle = "${seeds.size} songs",
                            thumbnailUrl = null,
                        )
                        _playlists.value = listOf(created) +
                            _playlists.value.filterNot { it.playlistId == created.playlistId }
                        editPlaylistShelf { items ->
                            listOf(
                                ShelfItem(
                                    title = created.title,
                                    subtitle = created.subtitle,
                                    thumbnailUrl = created.thumbnailUrl,
                                    videoId = null,
                                    browseId = created.browseId,
                                ),
                            ) + items.filterNot { it.browseId == created.browseId }
                        }
                        onResult?.invoke(created.browseId, created.title, false)
                    },
                    onFailure = {
                        val local = com.music.bitchord.data.spotify.LocalPlaylistStore.savePlaylist(name, songs)
                        onResult?.invoke(local.browseId, local.title, true)
                    },
                )
            } else {
                val local = com.music.bitchord.data.spotify.LocalPlaylistStore.savePlaylist(name, songs)
                onResult?.invoke(local.browseId, local.title, true)
            }
        }
    }

    /**
     * Drops [song] from the playlist page it is being read on, and takes the
     * row out from under the reader rather than waiting for a re-fetch.
     */
    fun removeFromPlaylist(browseId: String, song: Song) {
        val setVideoId = song.setVideoId ?: return
        if (!requireSignIn()) return
        val playlistId = browseId.removePrefix("VL")
        viewModelScope.launch {
            YtMusicRepository.removeFromPlaylist(
                playlistId,
                listOf(setVideoId to song.videoId),
            ).fold(
                onSuccess = {
                    libraryStale = true
                    _detailStack.value = _detailStack.value.map { page ->
                        val songs = (page.songs as? UiState.Success)?.data
                        if (page.browseId != browseId || songs == null) {
                            page
                        } else {
                            page.copy(
                                songs = UiState.Success(
                                    songs.filterNot { it.setVideoId == setVideoId },
                                ),
                            )
                        }
                    }
                },
                onFailure = {},
            )
        }
    }

    /**
     * Adds one of [DetailPage.suggestedSongs] to the playlist it was suggested
     * for: out of that section, and into the track list above it.
     *
     * Both halves, because either alone is a worse answer than doing nothing.
     * Only removing it — which is what this used to do — reads as the track
     * having been discarded rather than added: it leaves the Suggested list and
     * turns up nowhere, and the playlist it was added to looks unchanged until
     * the page is closed and reopened. Only adding it would leave YouTube still
     * suggesting a track that is now in the playlist.
     *
     * The row goes in complete, per-entry id included, because
     * [YtMusicRepository.addToPlaylist] reports the one it was just filed
     * under — so "Remove from this playlist" works on it immediately rather
     * than after a re-fetch. A response that named no id still adds the row;
     * it just can't offer to take it back out yet.
     */
    fun addSuggestedSong(browseId: String, song: Song) {
        if (!requireSignIn()) return
        val playlistId = browseId.removePrefix("VL")
        viewModelScope.launch {
            YtMusicRepository.addToPlaylist(playlistId, listOf(song.videoId)).fold(
                onSuccess = { added ->
                    libraryStale = true
                    _detailStack.value = _detailStack.value.map { page ->
                        if (page.browseId != browseId) {
                            page
                        } else {
                            page.copy(
                                suggestedSongs = page.suggestedSongs
                                    .filterNot { it.videoId == song.videoId },
                            )
                        }
                    }
                    appendToOpenPlaylist(browseId, song, added[song.videoId])
                    // Same promise as the picker above: a playlist downloaded
                    // whole keeps up with what is added to it.
                    com.music.bitchord.download.DownloadedPlaylistSync.refresh(
                        getApplication(),
                        browseId,
                        force = true,
                    )
                },
                onFailure = {},
            )
        }
    }

    /**
     * Puts [song] at the end of the playlist page at [browseId], if that page
     * is open — where YouTube itself puts it, so the order survives the next
     * fetch.
     *
     * An empty playlist counts as open: it renders as an empty-state message, and the
     * first track added to one has to replace that message rather than be
     * dropped for want of a list to join. Only that message, though — any other
     * error is a page that failed to load, whose real contents are unknown, and
     * answering it with a one-track listing would be a playlist invented out of
     * a network failure. A page still loading is left alone too: the fetch in
     * flight is newer than this and will land with the addition already in it.
     */
    private fun appendToOpenPlaylist(browseId: String, song: Song, setVideoId: String?) {
        appendToOpenPlaylist(browseId, listOf(song.copy(setVideoId = setVideoId)))
    }

    /**
     * Puts tracks into the playlist's page if it is open, so the page behind
     * the picker shows what the picker just did.
     */
    private fun appendToOpenPlaylist(browseId: String, added: List<Song>) {
        if (added.isEmpty()) return
        _detailStack.value = _detailStack.value.map { page ->
            if (page.browseId != browseId) return@map page
            val songs = when (val state = page.songs) {
                is UiState.Success -> state.data
                is UiState.Error -> if (state.message == text(R.string.no_tracks_here)) emptyList() else return@map page
                UiState.Loading -> return@map page
            }
            // Already there — a track added twice is two real entries on
            // YouTube's side, but a duplicate row from a double tap is not
            // something the user asked for.
            val fresh = added.filter { song -> songs.none { it.videoId == song.videoId } }
            if (fresh.isEmpty()) return@map page
            page.copy(
                songs = UiState.Success(
                    songs + fresh.map { song ->
                        song.copy(thumbnailUrl = song.thumbnailUrl ?: page.thumbnailUrl)
                    },
                ),
            )
        }
    }

    /**
     * Renames a playlist, and says so everywhere it is named — see
     * [setPlaylistTitle]. Renaming is nearly always done from the playlist's
     * own page or its card, so there is always something on screen still
     * showing the old name.
     */
    fun renamePlaylist(playlist: UserPlaylist, title: String) {
        if (!requireSignIn()) return
        val name = title.trim()
        if (name.isBlank() || name == playlist.title) return
        viewModelScope.launch {
            YtMusicRepository.renamePlaylist(playlist.playlistId, name).fold(
                onSuccess = {
                    setPlaylistTitle(playlist, name)
                    libraryStale = true
                },
                onFailure = {},
            )
        }
    }

    /**
     * The playlist's entries as they stand on YouTube, for the reorder sheet —
     * see [YtMusicRepository.playlistEntries] for why not the open page's list.
     */
    fun loadPlaylistEntries(playlist: UserPlaylist, onResult: (Result<List<Song>>) -> Unit) {
        if (!requireSignIn()) return onResult(Result.failure(IllegalStateException("signed out")))
        viewModelScope.launch {
            onResult(YtMusicRepository.playlistEntries(playlist.browseId))
        }
    }

    /**
     * Saves a new running order for [playlist], sent as the fewest moves that
     * get from [original] to [reordered], and puts the open page — if this
     * playlist's is — into that order straight away rather than after a
     * re-fetch the feed may answer with the old order.
     */
    fun reorderPlaylist(
        playlist: UserPlaylist,
        original: List<Song>,
        reordered: List<Song>,
        onResult: (Boolean) -> Unit = {},
    ) {
        if (!requireSignIn()) return onResult(false)
        viewModelScope.launch {
            YtMusicRepository.reorderPlaylist(
                playlist.playlistId,
                current = original.mapNotNull { it.setVideoId },
                target = reordered.mapNotNull { it.setVideoId },
            ).fold(
                onSuccess = {
                    libraryStale = true
                    _detailStack.value = _detailStack.value.map { page ->
                        if (page.browseId != playlist.browseId || page.songs !is UiState.Success) {
                            page
                        } else {
                            page.copy(songs = UiState.Success(reordered.withArtwork(page.thumbnailUrl)))
                        }
                    }
                    onResult(true)
                },
                onFailure = { onResult(false) },
            )
        }
    }

    fun deletePlaylist(playlist: UserPlaylist) {
        if (!requireSignIn()) return
        viewModelScope.launch {
            YtMusicRepository.deletePlaylist(playlist.playlistId).fold(
                onSuccess = {
                    _playlists.value = _playlists.value
                        .filterNot { it.playlistId == playlist.playlistId }
                    // The card in the library tab, which is the surface the
                    // deletion was almost certainly ordered from — and which the
                    // re-fetch that used to stand in for this left in place; see
                    // [editPlaylistShelf].
                    editPlaylistShelf { items ->
                        items.filterNot { it.browseId == playlist.browseId }
                    }
                    // Its page may be the one open; a deleted playlist has
                    // nothing left to show.
                    _detailStack.value = _detailStack.value
                        .filterNot { it.browseId == playlist.browseId }
                    libraryStale = true
                },
                onFailure = {},
            )
        }
    }

    /**
     * Whether [browseId] is a playlist this account can be asked to edit.
     *
     * Only ever yes for a playlist [playlistOwned] has confirmed the account
     * made. "In this account's library" is not the same thing and cannot stand
     * in for it: `FEmusic_liked_playlists` lists a playlist saved from someone
     * else in exactly the shape it lists one this account created, so a lookup
     * in [playlists] alone called a stranger's playlist editable and the menus
     * offered Rename and Delete on it — neither of which YouTube would have
     * honoured.
     *
     * Strict rather than permissive-until-proven, so that every surface gives
     * the same answer for the same playlist. The permissive version was right on
     * a playlist's own page — where the page load supplies the answer — and
     * wrong on a card until that page had been opened once, which is a menu that
     * changes its mind about what a playlist is depending on where it is held.
     */
    fun editablePlaylist(browseId: String?): UserPlaylist? {
        if (browseId == null || _playlistOwned.value[browseId] != true) return null
        return _playlists.value.firstOrNull { it.browseId == browseId }
    }

    /**
     * Which playlists in this account's library the account actually made, by
     * browse id — see
     * [com.music.bitchord.data.innertube.InnertubeParser.parsePlaylistOwned].
     * An id absent from the map is one nothing has asked about yet, which is not
     * the same as a no.
     *
     * Observable, because the answer routinely arrives after whatever wanted it
     * is already on screen: a card's menu opens with nothing fetched, and the
     * rows that depend on this appear as [resolvePlaylistOwnership] answers.
     */
    private val _playlistOwned = MutableStateFlow<Map<String, Boolean>>(emptyMap())
    val playlistOwned: StateFlow<Map<String, Boolean>> = _playlistOwned.asStateFlow()

    /**
     * Finds out who made the playlist at [browseId], if it isn't already known.
     *
     * Only the playlist's own page states this, so a surface that has no page —
     * a card in the library, a search result — has to ask for one. Which is why
     * this is on demand rather than swept up front: the alternative is a request
     * per playlist every time the library loads, for a question most of them
     * will never be asked.
     *
     * Silent about anything that isn't a playlist in this account's library.
     * Nothing else can be renamed or deleted whatever the answer, so asking
     * would be a request spent to rule out what was never on offer.
     */
    fun resolvePlaylistOwnership(browseId: String?) {
        if (!_signedIn.value || browseId == null) return
        if (browseId in _playlistOwned.value || browseId in ownershipInFlight) return
        if (_playlists.value.none { it.browseId == browseId }) return
        ownershipInFlight += browseId
        viewModelScope.launch {
            YtMusicRepository.playlistOwned(browseId).onSuccess { owned ->
                if (owned != null) setPlaylistOwned(browseId, owned)
            }
            // Released either way. A failed lookup that stayed marked would
            // never be retried, leaving Rename off the user's own playlist for
            // the rest of the session over one dropped request.
            ownershipInFlight -= browseId
        }
    }

    /** Guards against a second lookup while the first is still out. */
    private val ownershipInFlight = mutableSetOf<String>()

    private fun setPlaylistOwned(browseId: String, owned: Boolean) {
        _playlistOwned.value = _playlistOwned.value + (browseId to owned)
    }


    /**
     * Guards every account write. All of them are signed-in-only, and the UI
     * hides them for guests — this is the backstop for a session that expired
     * between the menu opening and the tap.
     */
    private fun requireSignIn(): Boolean = _signedIn.value

    /**
     * Whether the library needs re-fetching. Set by every write above and
     * acted on when the tab is next opened, for the same reason [homeStale]
     * exists: rearranging a page under whoever is reading it is worse than
     * showing it a moment out of date.
     */
    private var libraryStale = false

    /** Call when the library tab becomes visible. */
    fun onLibraryShown() {
        loadPlaylists()
        if (!libraryStale) return
        libraryStale = false
        if (_library.value is UiState.Success) refresh(Feed.LIBRARY)
    }

    init {
        com.music.bitchord.util.MemoryPressure.register(onMemoryPressure)
    }

    override fun onCleared() {
        com.music.bitchord.util.MemoryPressure.unregister(onMemoryPressure)
        super.onCleared()
    }

    init {
        // A Spotify session opens on Spotify's catalogue. The listener chose
        // that provider, and the search tab answering from another catalogue
        // is a surprise; the switcher is still there to pick another.
        if (AppSettings.homeProvider.value == HomeProvider.SPOTIFY) {
            _searchSource.value = SearchSource.SPOTIFY
        }
        // And an Apple session opens on Apple's, for the same reason.
        if (AppSettings.homeProvider.value == HomeProvider.APPLE) {
            _searchSource.value = SearchSource.APPLE
        }
        startSearchPipeline()
        startSuggestPipeline()
        startTypeaheadMediaPipeline()
        watchHomeShelfSettings()
        loadHome()
        // The podcasts page's own shelves, from the last launch, published
        // before the tab is even opened — so the page has something on it the
        // moment it is looked at. The catalogue is refreshed on every launch
        // all the same; this is only what the page is drawn from until the
        // fresh answer lands. See [PodcastShelfCache].
        publishCachedPodcastSections()
        // And refreshed, on every launch, whether or not the tab is opened.
        ensurePodcastSectionsFetched()
        // Explore is fetched when its tab (or Radio, which is built from the
        // same mood/genre page) is first shown. Loading it here put a second
        // network page and its artwork lookups on the wire before the home
        // feed had landed — for a page the listener might never open.
        if (_signedIn.value) {
            loadLibrary()
            loadAccount()
            loadPlaylists()
        }
        viewModelScope.launch {
            // drop(1): the current value is just the count so far, not a play.
            PlaybackTracker.registeredPlays.drop(1).collect { homeStale = true }
        }
        viewModelScope.launch {
            // Another Spotify session is another listener's Spotify home: the
            // page on screen (or a cached one still being read) is the last
            // session's, so the load is started again, which also retires any
            // restore or request still in flight for the old one. The chip goes
            // with it, since chips are the session's own.
            AppSettings.spotifySpdcToken.drop(1).collect {
                if (AppSettings.homeProvider.value == HomeProvider.SPOTIFY) {
                    homeFacet.value = ""
                    // loadHome keeps the header across a reload of the same
                    // session (the chips are the way back); this is another
                    // session, and the greeting and tiles were the last one's.
                    _homeHeader.value = null
                    loadHome()
                }
            }
        }
        viewModelScope.launch {
            AppSettings.filterNonMusicAudio.drop(1).collect {
                if (_detailStack.value.any { page -> page.browseId == "local:all" }) {
                    reloadLocalDetail("local:all")
                }
            }
        }
        viewModelScope.launch {
            // Emptied from Settings while the folder sits open underneath.
            AudioCache.contentsChanged.drop(1).collect {
                if (_detailStack.value.any { page -> page.browseId == CACHE_FOLDER_BROWSE_ID }) {
                    reloadLocalDetail(CACHE_FOLDER_BROWSE_ID)
                }
            }
        }
        viewModelScope.launch {
            AppSettings.webdavUrl.drop(1).collect {
                reloadRemoteDetail(com.music.bitchord.data.webdav.WebDavConfig.BROWSE_ID)
            }
        }
        viewModelScope.launch {
            combine(
                AppSettings.smbHost,
                AppSettings.smbShare,
                AppSettings.smbBasePath,
                AppSettings.smbUsername,
                AppSettings.smbPassword,
            ) { fields -> fields.toList() }
                .drop(1)
                .debounce(300)
                .collect { reloadRemoteDetail(com.music.bitchord.data.smb.SmbConfig.BROWSE_ID) }
        }
        viewModelScope.launch {
            // A leftover APK only means "Install Now" for the session that
            // downloaded it — see AppUpdateChecker.clearCache.
            AppUpdateChecker.clearCache(getApplication())
            // The first feed is the reason the app was opened; let it have the
            // network to itself rather than racing a release lookup.
            delay(3_000)
            AppUpdateChecker.check(getApplication())
            // After the update lookup, so the update popup is the one that
            // lands first when both are due; the announcement waits for it.
            delay(2_500)
            AppAnnouncements.check(getApplication())
        }
    }

    /**
     * Whether a play has been registered since the home feed was last fetched.
     *
     * The feed leads with listening history, so it's out of date the moment a
     * track starts — but re-fetching there would rearrange the page under
     * whoever is reading it, and the tab is usually in the background anyway.
     * It's re-fetched when the tab is next opened instead.
     */
    private var homeStale = false

    /** Call when the home tab becomes visible. */
    fun onHomeShown() {
        if (!homeStale) return
        homeStale = false
        // A first load already in flight will pick the new play up by itself.
        if (_home.value is UiState.Success) refreshHomeRecents()
    }

    /**
     * Re-fetches only the Recents shelf, swapping it in place.
     *
     * The rest of Home stays exactly as it was, so a shelf someone was eyeing
     * doesn't vanish because a track started playing — and the whole feed
     * isn't fetched and parsed again to move one shelf.
     */
    private fun refreshHomeRecents() {
        if (!_signedIn.value) return
        // YouTube's Recents belong on YouTube's home; Spotify's page never
        // fetches them, so a refresh mustn't add them to it either.
        if (AppSettings.homeProvider.value == HomeProvider.SPOTIFY) return
        val identity = listenerKey()
        val generation = homeLoadGeneration.get()
        viewModelScope.launch {
            YtMusicRepository.homeRecentlyPlayed().onSuccess { shelf ->
                // A full load that started meanwhile fetches Recents itself.
                if (!isCurrentHomeLoad(identity, generation)) return@onSuccess
                // Checked again on arrival: the home may have become Spotify's meanwhile.
                if (AppSettings.homeProvider.value == HomeProvider.SPOTIFY) return@onSuccess
                shelf?.let { publishHomeShelves(listOf(it), prepend = true) }
            }
        }
    }

    private fun loadAccount() {
        val identity = listenerKey()
        viewModelScope.launch {
            val account = YtMusicRepository.account().getOrNull()
            if (identity != listenerKey()) return@launch
            _account.value = account
            // A channel picked in the in-app browser arrives as ids and nothing
            // else — the page's `ytcfg` never says what the channel is called.
            // The account menu, asked *as* that channel, answers with its name,
            // which is what the settings row needs to show.
            if (account != null && _selectedChannelKey.value != null) {
                _selectedChannelName.value = account.name
                val accountId = _activeAccountId.value
                val profileId = _activeProfileId.value
                val session = accountId?.let { id -> authStore.sessions.firstOrNull { it.accountId == id } }
                val updated = session?.let { saved -> saved.copy(
                    name = account.name, email = account.email,
                    profiles = saved.profiles.map { profile ->
                        if (profile.profileId == profileId) profile.copy(
                            name = account.name, handle = account.email, avatar = account.thumbnailUrl,
                        ) else profile
                    },
                ) }
                if (updated != null) {
                    authStore.upsertSession(updated, activate = false)
                    _googleAccounts.value = authStore.sessions
                }
            }
        }
    }

    /**
     * A feed that can be pulled down to refresh. Tracked per feed rather than
     * as one flag: a pull on Library while Home is still refreshing in the
     * background shouldn't leave the wrong tab showing a loader.
     */
    enum class Feed { HOME, EXPLORE, LIBRARY, PODCASTS }

    private val _refreshing = MutableStateFlow(emptySet<Feed>())
    val refreshing: StateFlow<Set<Feed>> = _refreshing.asStateFlow()

    /**
     * Re-fetches [feed] in place. Unlike the `load*` entry points this leaves
     * the current content on screen rather than dropping back to the loading
     * state — a refresh that swapped the page for a spinner would be a worse
     * experience than the stale content it replaces.
     */
    fun refresh(feed: Feed) {
        if (feed in _refreshing.value) return
        if (feed == Feed.LIBRARY && !_signedIn.value) return
        val identity = listenerKey()
        if (feed == Feed.EXPLORE) {
            exploreRequested = true
            // Radio's pull refreshes its Your Mixes too, alongside the
            // stations rather than after them.
            refreshRadioMixes()
        }
        _refreshing.value = _refreshing.value + feed
        viewModelScope.launch {
            when (feed) {
                Feed.HOME -> refreshHome(identity)
                Feed.EXPLORE -> fetchExplore()
                Feed.LIBRARY -> fetchLibrary(identity)
                Feed.PODCASTS -> {
                    fetchPodcasts()
                    ensurePodcastSectionsFetched(force = true)
                }
            }
            _refreshing.value = _refreshing.value - feed
        }
    }

    fun loadExplore() {
        exploreRequested = true
        _explore.value = UiState.Loading
        viewModelScope.launch { fetchExplore() }
    }

    /** Loads the podcast feed, once; later failures wait for the page's Retry. */
    fun ensurePodcastsLoaded() {
        if (podcastsRequested) return
        loadPodcasts()
    }

    /** Re-reads the podcast feed from scratch, dropping the old shows. */
    fun loadPodcasts() {
        podcastsRequested = true
        _podcasts.value = UiState.Loading
        viewModelScope.launch {
            fetchPodcasts()
        }
        // The catalogue's own shelves, from the cache until the fresh answer
        // lands. Fetched at launch already, so this is usually a no-op.
        ensurePodcastSectionsFetched()
    }

    /**
     * The discoverable shelves as they were last read, off the disk.
     *
     * Published before anything is fetched, so the podcasts page has its
     * shelves from the first frame rather than after thirteen round trips to
     * Apple's catalogue. See [PodcastShelfCache] for why they are kept.
     */
    private fun publishCachedPodcastSections() {
        // Read and parsed on IO. This runs from the view model's init, which is
        // the app's first composition, and the cache is a JSON file of every
        // shelf and show: on the main thread it was a file read and a parse
        // ahead of the first frame, for a tab nobody has opened yet.
        viewModelScope.launch(Dispatchers.IO) {
            val cached = PodcastShelfCache.load(getApplication()) ?: return@launch
            // putIfAbsent: a show the fresh fetch has already stored is newer.
            cached.forEach { shelf -> shelf.shows.forEach { itunesShows.putIfAbsent(it.collectionId, it) } }
            val shelves = cached.toHomeShelves()
            if (shelves.isEmpty()) return@launch
            // Only into a page still waiting. The fresh fetch is started beside
            // this and publishes as each shelf lands; last launch's copy must
            // never overwrite one that already has.
            _podcastSections.compareAndSet(UiState.Loading, UiState.Success(shelves))
        }
    }

    private var podcastsRequested = false

    /** Whether the catalogue has already been asked for this launch. */
    private var podcastSectionsRequested = false

    /**
     * Reads the discoverable shelves from Apple's catalogue, once per launch
     * unless a refresh asks for them again.
     *
     * Started at launch rather than when the tab is opened, so the catalogue
     * is current by the time anybody looks at it — and so the page is never
     * waiting on thirteen searches while it is being read.
     */
    private fun ensurePodcastSectionsFetched(force: Boolean = false) {
        if (podcastSectionsRequested && !force) return
        podcastSectionsRequested = true
        viewModelScope.launch(Dispatchers.IO) { fetchPodcastSections() }
    }

    /** The title being looked for, or null for the whole catalogue. */
    private var audiobookQuery: String? = null

    /** Loads the catalogue, or narrows it to a title search. */
    fun loadAudiobooks(query: String? = null) {
        audiobookQuery = query?.takeIf { it.isNotBlank() }
        _audiobooks.value = UiState.Loading
        viewModelScope.launch {
            val state = runCatching { LibriVox.books(title = audiobookQuery) }.fold(
                onSuccess = { UiState.Success(it) },
                onFailure = { UiState.Error(it.friendly()) },
            )
            _audiobooks.value = state
        }
    }

    /** Opens a book: its chapters, fetched from the same feed. */
    fun openAudiobook(book: Audiobook) {
        _audiobookChapters.value = UiState.Loading
        viewModelScope.launch {
            val state = runCatching { LibriVox.chapters(book.id) }.fold(
                onSuccess = { UiState.Success(it) },
                onFailure = { UiState.Error(it.friendly()) },
            )
            _audiobookChapters.value = state
        }
    }

    /** Re-reads the chapters of the open book. */
    fun reloadAudiobookChapters(bookId: String) {
        openAudiobook(Audiobook(id = bookId, title = "", author = "", coverUrl = null, language = null, totalSeconds = null, sectionCount = 0, genres = emptyList()))
    }

    private suspend fun fetchPodcasts() {
        val state = YtMusicRepository.podcastShows().fold(
            onSuccess = { UiState.Success(it) },
            onFailure = { UiState.Error(it.friendly()) },
        )
        _podcasts.value = state
    }

    /**
     * Builds the discoverable shelves for the podcasts page: a "Recommended"
     * shelf plus one shelf per browse category, each filled with the top
     * shows the Apple Podcasts catalogue returns for that category.
     *
     * All thirteen searches run at once rather than one after another. They
     * are independent — a category shelf does not need the recommendation
     * shelf's answer — and running them in a line meant the last shelf waited
     * for twelve round trips before it could be drawn, which read as a page
     * that had nothing on it. Each shelf is published the moment its own
     * search lands, so the page fills in as the answers arrive.
     *
     * What comes back is kept for the next launch: see [PodcastShelfCache].
     */
    private suspend fun fetchPodcastSections() {
        // The shelves already on screen stay there until a new one replaces
        // them. A refresh that empties the page first is worse than the stale
        // content it replaces.
        val searches = buildList {
            add("Recommended podcasts" to "podcast")
            ItunesPodcasts.CATEGORIES.forEach { (label, term) -> add(label to "$term podcast") }
        }
        val shelves = LinkedHashMap<String, List<ItunesShow>>()
        val lock = Mutex()
        coroutineScope {
            searches.forEach { (label, term) ->
                launch(Dispatchers.IO) {
                    val limit = if (label == "Recommended podcasts") 30 else 20
                    val shows = runCatching { ItunesPodcasts.search(term, limit = limit) }
                        .getOrDefault(emptyList())
                    if (shows.isEmpty()) return@launch
                    shows.forEach { itunesShows[it.collectionId] = it }
                    lock.withLock {
                        shelves[label] = shows
                        // Published as each shelf lands, in the order the
                        // shelves are declared — not in the order the answers
                        // happen to arrive.
                        _podcastSections.value = UiState.Success(
                            searches.mapNotNull { (name, _) ->
                                shelves[name]?.let { PodcastShelfCache.Shelf(name, it) }
                            }.toHomeShelves(),
                        )
                    }
                }
            }
        }
        PodcastShelfCache.save(
            getApplication(),
            shelves.map { (title, shows) -> PodcastShelfCache.Shelf(title, shows) },
        )
    }

    /** A show as a card on the podcasts page. */
    private fun ItunesShow.toShelfItem() = ShelfItem(
        title = name,
        subtitle = artist,
        thumbnailUrl = artworkUrl,
        videoId = null,
        browseId = "itunes:$collectionId",
    )

    private fun ItunesShow.toPodcastBrowse() = SearchResult.Browse(
        BrowseItem(            browseId = "itunes:$collectionId",
            title = name,
            subtitle = artist.ifBlank { genre.orEmpty() },
            thumbnailUrl = artworkUrl,
            type = BrowseType.PODCAST,
        )
    )

    /**
     * Fetches Explore once, the first time a tab that shows it becomes
     * visible. A later failure is left to the page's own Retry rather than
     * re-fetched on every tab switch.
     */
    fun ensureExploreLoaded() {
        if (exploreRequested) return
        loadExplore()
    }

    private var exploreRequested = false

    /**
     * Radio's "Your Mixes" carousel: the signed-in listener's own mixes and
     * the named ones (Discover, New Release, Replay) out of YouTube Music's
     * "Mixed for you" page. Empty, and so hidden, when signed out or before
     * anything has arrived.
     *
     * Fetched the first time Radio is shown for a listener (account and
     * profile), and again on a pull to refresh. Last launch's cards for the
     * same listener are drawn from disk while the fresh ones are fetched, the
     * way Home's page is, so the carousel is usually there on the first visit
     * and never holds up Radio's first frame.
     */
    private val _radioMixes = MutableStateFlow<List<ShelfItem>>(emptyList())
    val radioMixes: StateFlow<List<ShelfItem>> = _radioMixes.asStateFlow()

    /** Whether Radio is the tab on screen; set by the page. */
    private val radioShown = MutableStateFlow(false)

    /** The listener the carousel holds, or was last asked for; null for no one. */
    private var radioMixesFor: String? = null

    /** Each listener's cards fetched this session, so switching back shows them at once. */
    private val radioMixesByListener = mutableMapOf<String, List<ShelfItem>>()
    private var radioMixesJob: Job? = null

    fun setRadioShown(shown: Boolean) {
        radioShown.value = shown
    }

    init {
        // A sign-in, sign-out or account switch while Radio is up is a
        // different listener's mixes, so this watches the listener as well.
        viewModelScope.launch {
            combine(radioShown, _signedIn, _activeAccountId, _activeProfileId) { shown, signedIn, _, _ ->
                shown to signedIn
            }.collect { (shown, signedIn) ->
                when {
                    !signedIn || listenerKey() == null -> clearRadioMixes()
                    radioMixesFor != listenerKey() -> {
                        // Never another listener's cards, even for a frame.
                        _radioMixes.value = radioMixesByListener[listenerKey()].orEmpty()
                        if (shown) loadRadioMixes()
                        else radioMixesFor = null
                    }
                }
            }
        }
    }

    private fun clearRadioMixes() {
        radioMixesJob?.cancel()
        radioMixesFor = null
        _radioMixes.value = emptyList()
    }

    private fun refreshRadioMixes() {
        if (_signedIn.value && listenerKey() != null) loadRadioMixes()
    }

    private fun loadRadioMixes() {
        val identity = listenerKey() ?: return
        radioMixesFor = identity
        radioMixesJob?.cancel()
        val seen = radioMixesByListener[identity]
        if (seen != null) _radioMixes.value = seen
        radioMixesJob = viewModelScope.launch {
            // The disk copy is read beside the request rather than before it,
            // and only drawn into a carousel nothing fresher has filled.
            val restore = if (seen == null) launch {
                val kept = withContext(Dispatchers.IO) {
                    HomeFeedCache.load(getApplication(), RADIO_MIXES_CACHE, identity)
                }?.shelves?.firstOrNull()?.items ?: return@launch
                if (identity == listenerKey() && _radioMixes.value.isEmpty()) _radioMixes.value = kept
            } else null
            // The mixes are the listener's own. A candidate account under
            // validation signs requests before [listenerKey] moves, so wait it
            // out, and drop an answer the credentials changed under.
            credentialsInValidation.awaitSettled()
            val credentials = Innertube.listenerGeneration
            val fresh = YtMusicRepository.mixedForYouKeyed().getOrNull()?.let(::yourMixes)
            if (identity != listenerKey() || credentials != Innertube.listenerGeneration) {
                // Not this listener's answer: leave the slot free so the next
                // visit asks again rather than taking the stale one as done.
                if (radioMixesFor == identity) radioMixesFor = null
                return@launch
            }
            if (fresh == null) {
                // A failure keeps what is on screen, last launch's cards
                // included, and the next visit asks again.
                radioMixesFor = null
                return@launch
            }
            restore?.cancel()
            radioMixesByListener[identity] = fresh
            _radioMixes.value = fresh
            if (fresh.isNotEmpty()) withContext(Dispatchers.IO) {
                HomeFeedCache.save(
                    getApplication(),
                    RADIO_MIXES_CACHE,
                    identity,
                    HomeFeedCache.Snapshot(listOf(HomeShelf(title = RADIO_MIXES_CACHE, items = fresh))),
                )
            }
        }
    }

    private suspend fun fetchExplore() {
        val state = YtMusicRepository.moodAndGenres().fold(
            onSuccess = { sections ->
                if (sections.isEmpty()) {
                    UiState.Error(text(R.string.nothing_to_explore))
                } else {
                    UiState.Success(sections)
                }
            },
            onFailure = { UiState.Error(it.friendly()) },
        )
        _explore.value = state
        (state as? UiState.Success)?.data?.let(::loadMoodGenreArtwork)
    }

    /**
     * Category buttons do not carry thumbnails themselves. Resolve a small
     * number at a time from the shelves they open, so the grid gains real art
     * without saturating the browse client or delaying the category list.
     */
    private fun loadMoodGenreArtwork(sections: List<MoodGenreSection>) {
        viewModelScope.launch {
            val limiter = Semaphore(4)
            coroutineScope {
                sections.flatMap(MoodGenreSection::items).forEach { item ->
                    launch {
                        val artwork = limiter.withPermit {
                            YtMusicRepository.moodGenreArtwork(item.browseId, item.params).getOrNull()
                        } ?: return@launch
                        val current = (_explore.value as? UiState.Success)?.data ?: return@launch
                        _explore.value = UiState.Success(current.map { section ->
                            section.copy(items = section.items.map { currentItem ->
                                if (currentItem.browseId == item.browseId && currentItem.params == item.params) {
                                    currentItem.copy(thumbnailUrl = artwork)
                                } else {
                                    currentItem
                                }
                            })
                        })
                    }
                }
            }
        }
    }

    fun openMoodGenre(item: MoodGenre) {
        _selectedMoodGenre.value = item
        _moodGenreShelves.value = UiState.Loading
        viewModelScope.launch {
            _moodGenreShelves.value = YtMusicRepository.moodGenreShelves(item.browseId, item.params).fold(
                onSuccess = { shelves ->
                    if (shelves.isEmpty()) UiState.Error(text(R.string.nothing_to_explore))
                    else UiState.Success(shelves)
                },
                onFailure = { UiState.Error(it.friendly()) },
            )
        }
    }

    fun closeMoodGenre(): Boolean {
        if (_selectedMoodGenre.value == null) return false
        _selectedMoodGenre.value = null
        return true
    }

    /** Tapping a tab should leave any pushed page behind. */
    fun clearDetail() {
        if (_detailStack.value.isNotEmpty()) _detailStack.value = emptyList()
    }

    fun loadHome() {
        val identity = listenerKey()
        val generation = homeLoadGeneration.incrementAndGet()
        _home.value = UiState.Loading
        homeContinuation = null
        homeSeenTitles.clear()
        _homeShelfTitles.value = emptyList()
        _homeQuickPicksItems.value = emptyList()
        _homeRaw.value = emptyList()
        homeCachedRaw = null
        _homeShowingCached.value = false
        // The header is *kept* while the page reloads. The chips in it are the
        // way back to the whole feed: a page that hid them while it loaded —
        // and again when the load failed — left a listener who had narrowed the
        // page stuck in the narrowed page. Only a change of provider clears
        // it, because only then is it another provider's header.
        if (AppSettings.homeProvider.value != HomeProvider.SPOTIFY) {
            _homeHeader.value = null
        }
        _homeLoadingMore.value = false
        _homeRecentlyPlayedLoading.value = _signedIn.value
        // The core feed plus one browse per supplement. Recently played is left
        // out: it has its own skeleton at the head of the page rather than the
        // one at the tail.
        _homePendingShelves.value = 1 + YtMusicRepository.HOME_SUPPLEMENT_BROWSE_IDS.size

        // The catalogue decides what the page *is*: Spotify's own rows when
        // Spotify is chosen, YouTube Music's feed when it is. The YouTube
        // fan-out below is not something to run and then discard — a Spotify
        // home is built from Spotify's own rows, matched to playable tracks,
        // and pages no further. The two above counters are set for requests
        // this path never makes, so they are cleared rather than left to draw
        // skeletons that never fill.
        //
        // What plays next is not decided here: Flow, AutoPlay and "more like
        // this" are YouTube Music's whichever catalogue is chosen.
        // Last launch's page first, while this one is fetched. Only for the
        // whole page: a chip is a different question to Spotify, and the
        // whole page is not its answer.
        val cacheOwner = homeCacheOwner(identity)
        if (homeFacet.value.isEmpty()) restoreHomeCache(identity, generation, cacheOwner)
        if (AppSettings.homeProvider.value == HomeProvider.SPOTIFY) {
            _homePendingShelves.value = 0
            _homeRecentlyPlayedLoading.value = false
            loadSpotifyHome(identity, generation, cacheOwner)
            return
        }
        if (AppSettings.homeProvider.value == HomeProvider.APPLE) {
            _homePendingShelves.value = 0
            _homeRecentlyPlayedLoading.value = false
            loadAppleHome(identity, generation)
            return
        }
        // When the cached page gives way to the fresh one: once the core feed
        // is in, and Recents too when there is one coming, so the swap lands
        // a page with its lead shelf rather than one waiting on a skeleton.
        // A core feed that fails leaves the cached page up; a pull to refresh
        // is still there to try again. All of this runs on the main thread.
        var coreLanded = false
        var recentPending = _signedIn.value
        fun releaseWhenReady() {
            if (coreLanded && !recentPending) releaseHomeCache(identity, generation)
        }
        // Kept for the next launch once every first-page request has settled,
        // and only a page with the core feed in it: the supplements alone are
        // not the page the listener would want to open on.
        var outstanding = 1 + YtMusicRepository.HOME_SUPPLEMENT_BROWSE_IDS.size + (if (recentPending) 1 else 0)
        fun settled() {
            if (--outstanding == 0 && coreLanded) keepHomeCache(identity, generation, cacheOwner)
        }
        viewModelScope.launch {
            launch {
                try {
                    YtMusicRepository.home()
                        .onSuccess { feed ->
                            if (!isCurrentHomeLoad(identity, generation)) return@onSuccess
                            homeContinuation = feed.continuation
                            publishHomeShelves(feed.shelves)
                            coreLanded = true
                            releaseWhenReady()
                        }
                        .onFailure { failure ->
                            if (isCurrentHomeLoad(identity, generation) && _home.value !is UiState.Success) {
                                _home.value = UiState.Error(failure.friendly())
                            }
                        }
                } finally {
                    homeShelfRequestSettled(identity, generation)
                    settled()
                }
            }
            if (recentPending) {
                launch {
                    try {
                        YtMusicRepository.homeRecentlyPlayed()
                            .onSuccess { shelf ->
                                if (isCurrentHomeLoad(identity, generation)) {
                                    _homeRecentlyPlayedLoading.value = false
                                    shelf?.let { publishHomeShelves(listOf(it), prepend = true) }
                                }
                            }
                            .onFailure {
                                if (isCurrentHomeLoad(identity, generation)) _homeRecentlyPlayedLoading.value = false
                            }
                    } finally {
                        recentPending = false
                        releaseWhenReady()
                        settled()
                    }
                }
            }
            YtMusicRepository.HOME_SUPPLEMENT_BROWSE_IDS.forEach { browseId ->
                launch {
                    try {
                        YtMusicRepository.homeSupplement(browseId).onSuccess { shelves ->
                            if (isCurrentHomeLoad(identity, generation)) publishHomeShelves(shelves)
                        }
                    } finally {
                        homeShelfRequestSettled(identity, generation)
                        settled()
                    }
                }
            }
        }
    }

    /** The catalogue's name for [HomeFeedCache]: one kept page each. */
    private fun homeCatalogue(): String = AppSettings.homeProvider.value.name

    /**
     * Whose page a kept home page is: the listener, and on Spotify the Spotify
     * session as well, since a Spotify home is that account's whatever the
     * Google side is. [HomeFeedCache] stores only a hash of this, so the
     * cookie is never written down. Captured when a load starts, so a page is
     * kept under the session it was read with.
     */
    private fun homeCacheOwner(identity: String?): String {
        val listener = identity ?: "guest"
        if (AppSettings.homeProvider.value != HomeProvider.SPOTIFY) return listener
        val spotify = AppSettings.spotifySpdcToken.value.ifBlank { "visitor" }
        return "$listener|spotify:$spotify"
    }

    /**
     * Draws last launch's page for this catalogue and listener, if one was kept.
     *
     * Read and parsed off the main thread. It is drawn only into a page that
     * is still this load's and still empty: a fresh answer that beat the disk
     * is newer, and must never be covered by an older one.
     */
    private fun restoreHomeCache(identity: String?, generation: Long, cacheOwner: String) {
        val catalogue = homeCatalogue()
        viewModelScope.launch {
            val kept = withContext(Dispatchers.IO) {
                HomeFeedCache.load(getApplication(), catalogue, cacheOwner)
            } ?: return@launch
            if (!isCurrentHomeLoad(identity, generation)) return@launch
            if (catalogue != homeCatalogue() || homeFacet.value.isNotEmpty()) return@launch
            // Only into a page still loading: a fresh page is newer, and a
            // fresh error is this load's answer — a page from yesterday drawn
            // over it would have nothing left in flight to replace it.
            if (_home.value !is UiState.Loading || _homeRaw.value.isNotEmpty()) return@launch
            val shelves = kept.shelves.withoutBlockedArtists()
            if (shelves.isEmpty()) return@launch
            homeCachedRaw = shelves
            _homeShowingCached.value = true
            if (AppSettings.homeProvider.value == HomeProvider.SPOTIFY) {
                kept.header?.let { _homeHeader.value = it }
            }
            publishHome()
        }
    }

    /**
     * Swaps the cached page for the fresh one, in one go.
     *
     * Not when nothing fresh has arrived: a page of last launch's shelves is
     * still better than an empty one.
     */
    private fun releaseHomeCache(identity: String?, generation: Long) {
        if (!isCurrentHomeLoad(identity, generation)) return
        if (homeCachedRaw == null || _homeRaw.value.isEmpty()) return
        homeCachedRaw = null
        _homeShowingCached.value = false
        publishHome()
    }

    /** Keeps the fresh page for the next launch, written off the main thread. */
    private fun keepHomeCache(identity: String?, generation: Long, cacheOwner: String) {
        if (!isCurrentHomeLoad(identity, generation)) return
        if (homeCachedRaw != null || homeFacet.value.isNotEmpty()) return
        val shelves = _homeRaw.value.takeIf { it.isNotEmpty() } ?: return
        val catalogue = homeCatalogue()
        val header = _homeHeader.value.takeIf { AppSettings.homeProvider.value == HomeProvider.SPOTIFY }
        viewModelScope.launch(Dispatchers.IO) {
            HomeFeedCache.save(getApplication(), catalogue, cacheOwner, HomeFeedCache.Snapshot(shelves, header))
        }
    }

    /**
     * [loadHome]'s Spotify half.
     *
     * Not a branch inside the YouTube fan-out, because the two catalogues
     * share none of it — not a request, not a continuation, not a shelf shape.
     * What they do share is the *page*: [publishHomeShelves] and everything
     * under it draw both, so a Spotify home gets the same skeleton, the same
     * blocked-artist filtering and the same cards as a YouTube one.
     *
     * Nothing here pages. YouTube's home is an endless continuation; Spotify's
     * is a fixed set of rows read once, so [homeContinuation] stays null and
     * scrolling to the bottom simply stops.
     */
    /**
     * [loadHome]'s Apple half: Apple's charts as the page.
     *
     * Read anonymously through the web player's bearer, so there is no account
     * to wait on and nothing pages — the page is a fixed set of rows, and the
     * header is cleared because a header belongs to YouTube's feed.
     * [AppleMusicHome] owns the read; this only publishes what it returns.
     */
    private fun loadAppleHome(identity: String?, generation: Long) {
        homeContinuation = null
        viewModelScope.launch {
            val shelves = runCatching { AppleMusicHome.shelves() }.getOrNull().orEmpty()
            if (!isCurrentHomeLoad(identity, generation)) return@launch
            if (shelves.isEmpty()) {
                // The catalogue's own answer was empty — an unreachable
                // amp-api, or a bearer it refused. Said plainly rather than
                // as "nothing to show".
                _home.value = UiState.Error("Apple Music returned nothing to show")
                return@launch
            }
            _homeHeader.value = null
            homeCachedRaw = null
            _homeShowingCached.value = false
            homeSeenTitles.clear()
            _homeRaw.value = emptyList()
            publishHomeShelves(shelves)
        }
    }

    /**
     * A pull-to-refresh on the Apple page: read the rows again and replace the
     * page whole, keeping whatever is up if the read comes back empty — the
     * same rule [refreshSpotifyHome] follows.
     */
    private suspend fun refreshAppleHome(identity: String?) {
        val generation = homeLoadGeneration.get()
        val shelves = runCatching { AppleMusicHome.shelves() }.getOrNull().orEmpty()
        if (!isCurrentHomeLoad(identity, generation)) return
        if (shelves.isEmpty()) return
        _homeHeader.value = null
        homeCachedRaw = null
        _homeShowingCached.value = false
        homeSeenTitles.clear()
        _homeRaw.value = emptyList()
        publishHomeShelves(shelves)
    }

    private fun loadSpotifyHome(identity: String?, generation: Long, cacheOwner: String) {
        homeContinuation = null
        val facet = homeFacet.value
        viewModelScope.launch {
            val outcome = runCatching { SpotifyHomeSource.page(facet) }.getOrNull()
            if (!isCurrentHomeLoad(identity, generation)) return@launch
            if ((outcome == null || outcome.isEmpty) && homeCachedRaw != null) {
                // Last launch's page is up, and it stays up: it is a page of
                // music, which the reason would not be. A pull to refresh asks
                // again.
                return@launch
            }
            if (outcome == null || outcome.isEmpty) {
                // The catalogue's own words for it. An empty Spotify home has
                // several unrelated causes — no token, a refused endpoint, a
                // feed read and found to hold no cards — and they need opposite
                // fixes, so the message names the one that happened instead of
                // saying "nothing to show" to all of them.
                _home.value = UiState.Error(outcome?.reason ?: "Spotify returned nothing to show")
                return@launch
            }
            _homeHeader.value = outcome.header
            // Spotify's page comes in one answer, so it replaces the cached one
            // whole, header and all — even a page that is all header.
            homeCachedRaw = null
            _homeShowingCached.value = false
            // Judged after the blocked-artist filter: a page whose every shelf
            // is blocked must not leave the cached page up under the new header.
            val visible = outcome.shelves.withoutBlockedArtists()
            // Replaces the page whole, as a refresh does: nothing added while it
            // loaded (Recents after a play, say) stays under Spotify's shelves.
            homeSeenTitles.clear()
            _homeRaw.value = emptyList()
            if (visible.isEmpty()) publishHeaderOnlyHome() else publishHomeShelves(visible)
            keepHomeCache(identity, generation, cacheOwner)
        }
    }

    /**
     * The chip the listener picked.
     *
     * Spotify's feed is asked for again with the chip in force and the answer
     * replaces the page: the chip is not a filter over the shelves already
     * drawn, it is a different question to Spotify.
     *
     * Picking the chip that is already in force does nothing. The way back to
     * the whole page is the close button beside the chip, which is where
     * Spotify puts it — a chip that undid itself on a second tap would make
     * the row a toggle nobody could read the state of.
     */
    fun selectHomeChip(chip: String) {
        if (AppSettings.homeProvider.value != HomeProvider.SPOTIFY) return
        if (homeFacet.value == chip) return
        homeFacet.value = chip
        loadHome()
    }

    /** [refreshHome]'s Spotify half: the rows, read again rather than carried on. */
    private suspend fun refreshSpotifyHome(identity: String?) {
        // Captured before the request: a load that starts meanwhile is newer,
        // and this refresh must not keep its page under that load's name.
        val generation = homeLoadGeneration.get()
        val cacheOwner = homeCacheOwner(identity)
        val outcome = runCatching { SpotifyHomeSource.page(homeFacet.value) }.getOrNull() ?: return
        // A load that started meanwhile owns the page now; this answer is older.
        if (!isCurrentHomeLoad(identity, generation) || outcome.isEmpty) return
        homeSeenTitles.clear()
        _homeHeader.value = outcome.header
        _homeRaw.value = outcome.shelves
        homeCachedRaw = null
        _homeShowingCached.value = false
        publishHome()
        if (outcome.shelves.isEmpty()) publishHeaderOnlyHome()
        keepHomeCache(identity, generation, cacheOwner)
    }

    /**
     * A Spotify page that came as a header and nothing under it — tiles but
     * no shelves. [publishHome] draws nothing from an empty feed, which would
     * leave whatever was there before (a cached page, or the skeleton) under
     * the fresh header; the page is the header alone instead.
     */
    private fun publishHeaderOnlyHome() {
        _homeShelfTitles.value = emptyList()
        _homeQuickPicksItems.value = emptyList()
        _home.value = UiState.Success(emptyList())
    }

    /**
     * One of the parallel first-page requests has finished. Ignored once a newer
     * load has taken over, which has already reset the count for its own fan-out.
     */
    private fun homeShelfRequestSettled(identity: String?, generation: Long) {
        if (!isCurrentHomeLoad(identity, generation)) return
        _homePendingShelves.value = (_homePendingShelves.value - 1).coerceAtLeast(0)
    }

    private fun isCurrentHomeLoad(identity: String?, generation: Long) =
        identity == listenerKey() && generation == homeLoadGeneration.get()

    private fun publishHomeShelves(shelves: List<HomeShelf>, prepend: Boolean = false) {
        val visible = shelves.withoutBlockedArtists()
        val existing = _homeRaw.value
        if (prepend) {
            // YouTube's core home can also contain a stale "Recently played"
            // shelf. The dedicated history endpoint wins and replaces it.
            val replacing = visible.map { it.title.lowercase(Locale.ROOT) }.toSet()
            homeSeenTitles.addAll(replacing)
            _homeRaw.value = visible + existing.filterNot { it.title.lowercase(Locale.ROOT) in replacing }
            publishHome()
            return
        }
        val added = visible.withoutRepeatsOf(existing)
            .filter { homeSeenTitles.add(it.title.lowercase(Locale.ROOT)) }
        if (added.isNotEmpty()) {
            _homeRaw.value = existing + added
            publishHome()
        }
    }

    /**
     * Publishes the feed in the order the listener has set.
     *
     * The order and the hidden shelves are the listener's, and they are
     * carried out on the feed — the published list is the feed in that
     * order, not the feed with a new arrangement painted over it.
     */
    private fun publishHome() {
        val raw = homeCachedRaw ?: _homeRaw.value
        if (raw.isEmpty()) return
        _home.value = UiState.Success(orderedHomeShelves(raw))
    }

    /**
     * The listener's order and their hidden shelves, carried out on the feed
     * the moment they change.
     *
     * A shelf moved to the top is moved in the feed, not in the drawing of
     * it: the page is the feed, and the feed is what the order says it is.
     */
    private fun watchHomeShelfSettings() {
        viewModelScope.launch {
            AppSettings.homeShelfOrder.collect { publishHome() }
        }
        viewModelScope.launch {
            AppSettings.hiddenHomeShelves.collect { publishHome() }
        }
    }

    /**
     * The order the shelves are published in.
     *
     * The listener's own order when they have set one — and it is the order
     * of the feed itself, not of the screen: a row moved to the top is
     * published at the top, so it is loaded there and it is the row the page
     * opens on. Without one, the account's lead row stays first and Quick
     * Picks rides second, which is where the Flow and Replay cards live.
     *
     * Hidden shelves are gone from the list altogether: not rendered, and not
     * carried along as a row of nothing.
     */
    private fun orderedHomeShelves(shelves: List<HomeShelf>): List<HomeShelf> {
        // Exactly one quick-picks row, and it is there even when the feed
        // came without one: a page missing the row is a page whose first
        // load is a page without it.
        val ensured = shelves.withQuickPicks()
        val ordered = orderHomeShelves(ensured)
        // The editor's list follows the page's order: what the listener sees
        // in the editor is the page as it stands, not the feed before it.
        _homeShelfTitles.value = ordered.map { it.title }.distinct()
        // The row's songs are kept even when the row is hidden: hiding the
        // row on the page says nothing about the set behind it.
        _homeQuickPicksItems.value =
            ensured.firstOrNull { isQuickPicksShelfTitle(it.title) }?.items.orEmpty()
        val hidden = AppSettings.hiddenHomeShelves.value
        return ordered.filterNot { it.title in hidden }
    }

    /**
     * The order the shelves stand in.
     *
     * The listener's own order when they have set one — and it is the order
     * of the feed itself, not of the screen: a row moved to the top is
     * published at the top, so it is loaded there and it is the row the page
     * opens on. Without one, the quick-picks row is first and the feed's own
     * rows follow it in the feed's order.
     */
    private fun orderHomeShelves(shelves: List<HomeShelf>): List<HomeShelf> =
        orderHomeShelves(shelves, AppSettings.homeShelfOrder.value)


    /** Refreshes the core feed without blanking the current Play page first. */
    private suspend fun refreshHome(identity: String?) = coroutineScope {
        // Spotify's rows are read rather than continued, so a refresh is the
        // whole of what it does — see [refreshSpotifyHome].
        if (AppSettings.homeProvider.value == HomeProvider.SPOTIFY) {
            refreshSpotifyHome(identity)
            return@coroutineScope
        }
        // Apple's too. Missing this branch is why a pull-to-refresh on the
        // Apple page replaced it with the YouTube feed: the fall-through below
        // is YouTube's loader.
        if (AppSettings.homeProvider.value == HomeProvider.APPLE) {
            refreshAppleHome(identity)
            return@coroutineScope
        }
        // As in [refreshSpotifyHome]: kept only if no newer load has started.
        val generation = homeLoadGeneration.get()
        val cacheOwner = homeCacheOwner(identity)
        val recent = if (_signedIn.value) async { YtMusicRepository.homeRecentlyPlayed() } else null
        var coreLanded = false
        YtMusicRepository.home().onSuccess { feed ->
            // As in [refreshSpotifyHome]: a newer load owns the page.
            if (!isCurrentHomeLoad(identity, generation)) return@onSuccess
            homeContinuation = feed.continuation
            homeSeenTitles.clear()
            val shelves = feed.shelves.withoutBlockedArtists().withoutRepeatsOf(emptyList())
                .filter { homeSeenTitles.add(it.title.lowercase(Locale.ROOT)) }
            if (shelves.isNotEmpty()) {
                _homeRaw.value = shelves
                homeCachedRaw = null
                _homeShowingCached.value = false
                publishHome()
                coreLanded = true
            }
        }
        recent?.await()?.onSuccess { shelf ->
            if (isCurrentHomeLoad(identity, generation)) shelf?.let { publishHomeShelves(listOf(it), prepend = true) }
        }
        // As in [loadHome]: only a page with the core feed in it is kept.
        if (coreLanded) keepHomeCache(identity, generation, cacheOwner)
    }

    /**
     * Called as the Home list nears its end. A no-op while a page is already
     * in flight, once the feed is exhausted, or before the first page has
     * loaded — [homeContinuation] covers all three by construction.
     *
     * The feed pages itself as the listener scrolls: that is what Home is for,
     * and YouTube's Home continuation is endless by design, so the page that
     * lands brings another set of generated Super Mixes with it. The screen
     * only asks for the next page once the tail is actually in view (see the
     * scroll trigger in the Home screen), which is what keeps it a listener
     * scrolling rather than the app asking and asking.
     */
    fun loadMoreHome() {
        fetchMoreHome()
    }

    private fun fetchMoreHome() {
        val token = homeContinuation ?: return
        if (_homeLoadingMore.value) return
        val identity = listenerKey()
        _homeLoadingMore.value = true
        viewModelScope.launch {
            YtMusicRepository.moreHome(token).onSuccess { feed ->
                if (identity == listenerKey()) {
                    val existing = _homeRaw.value
                    val added = feed.shelves.withoutBlockedArtists().withoutRepeatsOf(existing)
                        .filter { homeSeenTitles.add(it.title.lowercase(Locale.ROOT)) }
                    // A page with nothing new signals the feed has looped back on
                    // itself rather than run dry with a token still attached —
                    // treat it the same as exhausted so scrolling can't spin here.
                    homeContinuation = feed.continuation.takeIf { added.isNotEmpty() }
                    if (added.isNotEmpty()) {
                        _homeRaw.value = existing + added
                        publishHome()
                    }
                }
            }
            if (identity == listenerKey()) _homeLoadingMore.value = false
        }
    }

    fun loadLibrary() {
        if (!_signedIn.value) return
        val identity = listenerKey()
        _library.value = UiState.Loading
        viewModelScope.launch { fetchLibrary(identity) }
    }

    private suspend fun fetchLibrary(identity: String?, attempt: Int = 0) {
        // A candidate account under validation signs requests before
        // [listenerKey] moves, so wait it out: then the credentials read below
        // are the listener's own.
        credentialsInValidation.awaitSettled()
        // Validation that switched the account reloads the library itself.
        if (identity != listenerKey()) return
        // The scope too, before the credentials are read: installing it can
        // change them for the same listener (a restored profile with no stored
        // account index), which would then drop this page's cache write and
        // the Liked Music sync. Returns at once when it is already in.
        Innertube.ensureSessionScope()
        if (identity != listenerKey()) return
        val credentials = Innertube.listenerGeneration
        // Hearts before bytes: the persistent liked list seeds LikeState
        // instantly, so nothing waits on the network to read as liked.
        identity?.let { id ->
            LikedCache.read(id)?.let { cached ->
                LikeState.seedLiked(cached.mapTo(HashSet()) { it.videoId })
            }
        }
        // Likes are seeded below, behind the same credential check as the
        // cache: LikeState is shared, and another account's hearts must not
        // land in it.
        val next = YtMusicRepository.library(seedLikes = false).fold(
            onSuccess = { page ->
                // Liked Music is published with just its first page on the tab;
                // the rest of the collection is synced into LikeState here, in
                // this ViewModel's scope, so it is cancelled with the screen and
                // a liked track past the first page still reads as liked.
                // The cache takes the first page now; the walk below appends
                // the rest as it lands, so a force-stop never loses the list.
                if (Innertube.listenerGeneration == credentials) {
                    LikeState.seedLiked(page.likedSongs.mapTo(HashSet()) { it.videoId })
                    identity?.let { id -> LikedCache.write(id, page.likedSongs) }
                    page.likedContinuation?.let { token -> syncLikedMusic(identity, credentials, token) }
                }
                if (page.isEmpty) UiState.Error(text(R.string.library_empty))
                else UiState.Success(page.copy(likedContinuation = null))
            },
            onFailure = { UiState.Error(it.friendly()) },
        )
        if (identity != listenerKey()) return
        // The request reads its cookie and account when it is built, after the
        // wait above, so credentials installed in between answered for another
        // account. That is never published as this listener's library: it is
        // asked for again under the settled credentials.
        if (Innertube.listenerGeneration != credentials) {
            if (attempt < LIBRARY_CREDENTIAL_RETRIES) fetchLibrary(identity, attempt + 1)
            return
        }
        _library.value = next
    }

    /**
     * Follows Liked Music's continuation chain to exhaustion, seeding each
     * page's ids into [LikeState] so every liked track reads as liked.
     *
     * Scoped to [viewModelScope] — a re-fetch of the library cancels and
     * replaces it, and it dies with the screen. It only ever seeds ids, never
     * retaining the full songs for pages already behind the tab.
     *
     * [identity] is the listener this token belongs to, checked before every
     * page: [LikeState] is a single shared map, not scoped per account, so a
     * sync still in flight when the listener switches must stop rather than
     * go on seeding the old account's likes into the new one's session.
     * [credentials] is the [Innertube.listenerGeneration] the token was read
     * under; a page fetched across a change of it is dropped.
     */
    private fun syncLikedMusic(identity: String?, credentials: Long, token: String) {
        likedSyncJob?.cancel()
        likedSyncJob = viewModelScope.launch {
            fun stillOurs() = identity == listenerKey() && Innertube.listenerGeneration == credentials
            YtMusicRepository.syncLikedMusic(token) { next ->
                if (!stillOurs()) {
                    null
                } else {
                    YtMusicRepository.moreSongs(next).getOrNull()?.takeIf { stillOurs() }?.also { page ->
                        identity?.let { id -> LikedCache.mergeBottom(id, page.songs) }
                    }
                }
            }
        }
    }

    /**
     * The account's listening history.
     *
     * Loaded on each visit rather than cached: it is a page whose whole subject
     * is what happened most recently, and one that opened showing the state it
     * was in last time would be answering a different question. Guests get the
     * signed-out message straight away, since there is no account to have a
     * history on.
     */
    fun loadHistory() {
        if (!_signedIn.value) {
            _history.value = UiState.Error(text(R.string.history_sign_in_required))
            return
        }
        val identity = listenerKey()
        _history.value = UiState.Loading
        viewModelScope.launch {
            val next = YtMusicRepository.history().fold(
                onSuccess = { songs ->
                    if (songs.isEmpty()) UiState.Error(text(R.string.history_empty))
                    else UiState.Success(songs)
                },
                onFailure = { UiState.Error(it.friendly()) },
            )
            if (identity == listenerKey()) _history.value = next
        }
    }

    /**
     * Removes one play from the account's listening history, by the token its
     * History row carries — see [Song.feedbackToken].
     *
     * Nothing changes until YouTube confirms. On success only the row wearing
     * that token leaves [history]: one emission of the list minus that key, so
     * the History screen animates that row out and every other row is left
     * where it is. The listener snapshot is brought in line in the same step,
     * so switching account and back cannot bring the row back. On failure the
     * list is left exactly as it was — not replaced with an error — and
     * [onFailure] says so.
     */
    /**
     * The last History removal YouTube refused: which row, and a count that
     * makes a second refusal of the same row a new event. Read by the History
     * screen to pulse that one row — see [removeFromHistory].
     */
    data class HistoryRemovalFailure(val token: String, val seq: Int)

    private val _historyRemovalFailed = MutableStateFlow<HistoryRemovalFailure?>(null)
    val historyRemovalFailed: StateFlow<HistoryRemovalFailure?> = _historyRemovalFailed.asStateFlow()

    fun removeFromHistory(token: String, onFailure: () -> Unit) {
        val identity = listenerKey()
        viewModelScope.launch {
            YtMusicRepository.removeFromHistory(token)
                .onSuccess {
                    if (identity != listenerKey()) return@onSuccess
                    val current = _history.value as? UiState.Success ?: return@onSuccess
                    val index = current.data.indexOfFirst { it.feedbackToken == token }
                    if (index < 0) return@onSuccess
                    val remaining = current.data.toMutableList().apply { removeAt(index) }
                    _history.value = if (remaining.isEmpty()) {
                        UiState.Error(text(R.string.history_empty))
                    } else {
                        UiState.Success(remaining)
                    }
                    identity?.let { key ->
                        listenerCache[key]?.let { listenerCache[key] = it.copy(history = _history.value) }
                    }
                }
                .onFailure {
                    com.music.bitchord.data.TrackLog.w("BitChord", "removeFromHistory failed: ${it.message}")
                    _historyRemovalFailed.value = HistoryRemovalFailure(
                        token,
                        (_historyRemovalFailed.value?.seq ?: 0) + 1,
                    )
                    onFailure()
                }
        }
    }

    /** Recent searches, kept on device as rich entity records. */
    val searchHistory: StateFlow<List<SearchHistoryEntity>> = SearchHistory.recent

    /**
     * Records a full entity payload in the history — used when the user taps
     * a suggestion, result row, or typeahead card so the recents list shows
     * real artwork and metadata instead of raw text.
     */
    fun recordEntity(entity: SearchHistoryEntity) = SearchHistory.record(entity)

    /**
     * Records a track entity from a search hit.
     * Checks _typeaheadResults first (live media while typing), then _results
     * (committed search). Falls back to recording the raw query if no song data
     * is available.
     */
    fun recordSearch() {
        val q = _query.value.trim()
        if (q.isEmpty()) return
        // Prefer typeahead results — they are live and always available while typing.
        val fromTypeahead = _typeaheadResults.value.firstOrNull {
            it is SearchResult.TopTrack || it is SearchResult.Track
        }
        if (fromTypeahead is SearchResult.Track) {
            recordEntity(SearchHistoryEntity(
                id = fromTypeahead.song.videoId,
                title = fromTypeahead.song.title,
                subtitle = listOfNotNull(fromTypeahead.song.artist).joinToString(" · "),
                artworkUrl = fromTypeahead.song.thumbnailUrl,
                entityType = EntityType.TRACK,
            ))
            return
        }
        if (fromTypeahead is SearchResult.TopTrack) {
            recordEntity(SearchHistoryEntity(
                id = fromTypeahead.song.videoId,
                title = fromTypeahead.song.title,
                subtitle = listOfNotNull(fromTypeahead.song.artist).joinToString(" · "),
                artworkUrl = fromTypeahead.song.thumbnailUrl,
                entityType = EntityType.TRACK,
            ))
            return
        }
        // Fall back to committed search results.
        val topResult = (_results.value as? UiState.Success)?.data?.firstOrNull {
            it is SearchResult.TopTrack || it is SearchResult.Track
        }
        if (topResult is SearchResult.Track) {
            recordEntity(SearchHistoryEntity(
                id = topResult.song.videoId,
                title = topResult.song.title,
                subtitle = listOfNotNull(topResult.song.artist).joinToString(" · "),
                artworkUrl = topResult.song.thumbnailUrl,
                entityType = EntityType.TRACK,
            ))
        } else if (topResult is SearchResult.TopTrack) {
            recordEntity(SearchHistoryEntity(
                id = topResult.song.videoId,
                title = topResult.song.title,
                subtitle = listOfNotNull(topResult.song.artist).joinToString(" · "),
                artworkUrl = topResult.song.thumbnailUrl,
                entityType = EntityType.TRACK,
            ))
        } else {
            // Fallback: record as a raw-text entity for backwards compatibility
            recordEntity(SearchHistoryEntity(
                id = "q:$q",
                title = q,
                subtitle = "",
                artworkUrl = null,
                entityType = EntityType.TRACK,
            ))
        }
    }

    /**
     * Runs a term the user picked out of a list rather than typed — a recent
     * search, or one of [suggestions] — and floats it to the top of the
     * history. Picking is as deliberate as submitting, so it searches on the
     * spot.
     *
     * Recording happens downstream via [recordSearch] when the user actually
     * interacts with a result (taps a song, album, or artist card), which
     * ensures the saved entity carries real artwork and metadata instead of
     * a blank placeholder.
     */
    fun searchFor(term: String) {
        _query.value = term
        searchSubmitted = true
        _suggestions.value = emptyList()
        _typeaheadResults.value = emptyList()
        runSearch()
    }

    fun removeSearch(id: String) = SearchHistory.remove(id)

    fun clearSearchHistory() = SearchHistory.clear()

    fun onQueryChange(newValue: String) {
        _query.value = newValue
        if (newValue.isBlank()) {
            searchSubmitted = false
            _suggestions.value = emptyList()
            _typeaheadResults.value = emptyList()
            if (_filter.value == SearchFilter.UNRELEASED) {
                // The section's answer belongs to the query that was typed.
                // With the field empty there is nothing to match, and the
                // last answer would sit under an empty field.
                searchUnreleased("")
                // The pills stay up: a filter that hides itself when the
                // field is cleared cannot be left.
                _results.value = UiState.Success(emptyList())
            } else {
                _results.value = null
            }
            // The list is about to switch from search results to recent
            // searches (or the empty state) — without this it can keep
            // whatever scroll offset the results list was left at, landing
            // the new, much shorter list somewhere other than the top.
            _searchScrollReset.value += 1
            return
        }
        // Reset the submission gate so typeahead pipelines fire again.
        searchSubmitted = false
        // The Library source answers from the device on every keystroke (see
        // [libraryResults]); YouTube's completions have nothing to add to it.
        if (_searchSource.value == SearchSource.LIBRARY) return
        // Unreleased has no completions to offer: its answer is the list of
        // artists whose names match, and that reads better while the query
        // is being typed than after a submit. It is also the one filter that
        // does not belong to a catalogue, so it answers the same way
        // whichever source the page is pointed at.
        if (_filter.value == SearchFilter.UNRELEASED) {
            // YouTube's completions have nothing to say about a directory of
            // trackers, and a leftover suggestion list would sit over the
            // section's own answer.
            _suggestions.value = emptyList()
            _typeaheadResults.value = emptyList()
            searchUnreleased(newValue)
            return
        }
        // Spotify's own completions are a different operation from YouTube
        // Music's, and YouTube Music's completions under a Spotify search
        // are answers from the wrong catalogue.
        if (_searchSource.value == SearchSource.SPOTIFY) return
        // While typing, surface text completions — the pipeline already feeds
        // them through [suggestRequests] and publishes results via typeahead.
        suggestRequests.tryEmit(newValue)
    }

    /**
     * Commits the current query text: clears suggestions/typeahead, runs the
     * full search, and records the term in history for future recall.
     */
    fun submitSearch() {
        val q = _query.value.trim()
        if (q.isEmpty() || _searchSource.value == SearchSource.LIBRARY) return
        searchSubmitted = true
        _suggestions.value = emptyList()
        _typeaheadResults.value = emptyList()
        runSearch()
    }

    /**
     * Points the Search tab at YouTube Music or at the Local Music folder.
     *
     * The query carries over: whatever is in the field is answered again by
     * the source just picked, so flipping is a way to compare the two rather
     * than a reset.
     */
    fun setSearchSource(source: SearchSource) {
        if (_searchSource.value == source) return
        _searchSource.value = source
        _suggestions.value = emptyList()
        _typeaheadResults.value = emptyList()
        _searchScrollReset.value += 1
        when (source) {
            SearchSource.LIBRARY -> {
                // The Library source has no filter tabs at all, so a filter
                // carried into it is one the listener cannot see or leave.
                if (_filter.value == SearchFilter.UNRELEASED) {
                    _filter.value = SearchFilter.ALL
                }
                loadLibrarySongs()
            }
            SearchSource.YOUTUBE -> submitSearch()
            SearchSource.SPOTIFY -> {
                // Spotify has no videos tab, and a filter the request does
                // not honour is a filter that lies: the pill says one thing
                // and the list answers another.
                if (_filter.value == SearchFilter.VIDEOS || _filter.value == SearchFilter.LIBRARY) {
                    _filter.value = SearchFilter.ALL
                }
                submitSearch()
            }
            SearchSource.APPLE -> {
                // The same rule as Spotify's: Apple's catalogue has no videos
                // and no account library, so a pill for either would answer
                // from somewhere else.
                if (_filter.value == SearchFilter.VIDEOS ||
                    _filter.value == SearchFilter.PODCASTS ||
                    _filter.value == SearchFilter.LIBRARY
                ) {
                    _filter.value = SearchFilter.ALL
                }
                submitSearch()
            }
        }
    }

    /**
     * Reads the Local Music folder for the Library source. Re-read on every
     * switch to it, so files added since — or a permission granted since —
     * are in the next answer; the last list stays up meanwhile.
     */
    fun loadLibrarySongs() {
        viewModelScope.launch {
            val context = getApplication<Application>()
            _librarySongs.value = if (!LocalMediaRepository.hasStoragePermission(context)) {
                UiState.Error(text(R.string.storage_required_read))
            } else {
                runCatching { LocalMediaRepository.getLocalMusic(context) }.fold(
                    onSuccess = { songs ->
                        if (songs.isEmpty()) UiState.Error(text(R.string.no_local_audio_found))
                        else UiState.Success(songs)
                    },
                    onFailure = { UiState.Error(text(R.string.no_local_audio_found)) },
                )
            }
        }
    }

    fun onFilterChange(value: SearchFilter) {
        if (_filter.value == value) return
        _filter.value = value
        searchSubmitted = true
        runSearch()
    }

    /**
     * The Unreleased section's answer to a search.
     *
     * Two answers, from two places. The directory is a list of the artists
     * who have a tracker, and the query is matched against their names. When
     * the query reads like a track rather than an artist — "Hell Of A Life",
     * which no artist is called — the trackers behind the matching artists
     * are read too, and their rows are matched by title. That is the half
     * that makes the section usable for finding a song rather than only its
     * author.
     *
     * A whole tracker is megabytes, so the track half is bounded: at most
     * [UNRELEASED_TRACKERS_SEARCHED] trackers, and only when the query is not
     * simply an artist's exact name. The artist answer is published first, so
     * an artist search stays as quick as it was.
     *
     * The answer follows the query as it is typed, so each keystroke
     * replaces the last answer rather than queueing behind it: the
     * previous search is cancelled, and a cancelled one publishes
     * nothing.
     */
    fun searchUnreleased(query: String) {
        val term = query.trim()
        unreleasedSearchJob?.cancel()
        if (term.isEmpty()) {
            _unreleasedSearch.value = UnreleasedSearchState.Idle
            return
        }
        // The filter tabs stay on screen because there is a result set: the
        // section's rows are not YouTube's, but the tab that chose them
        // still has to be there to leave.
        _results.value = UiState.Success(emptyList())
        val generation = ++unreleasedSearchGeneration
        unreleasedSearchJob = viewModelScope.launch {
            _unreleasedSearch.value = UnreleasedSearchState.Loading
            val answer = UnreleasedDirectory.artists()
            // A search that was superseded while the directory was being
            // fetched must not publish over the newer one.
            if (!isActive || generation != unreleasedSearchGeneration) return@launch
            val all = answer.getOrElse { failure ->
                _unreleasedSearch.value = UnreleasedSearchState.Error(failure.friendly())
                return@launch
            }
            val named = UnreleasedDirectory.search(all, term)
            // Whether this query is an artist's own name. Then its tracks
            // are not what was asked for, and reading a ten-thousand-row
            // sheet to find rows that contain the artist's name is waste.
            val exactArtist = named.any {
                UnreleasedDirectory.normalize(it.name) == UnreleasedDirectory.normalize(term)
            }
            val readsTracks = !exactArtist && (named.isEmpty() || term.any { it.isWhitespace() })
            if (!readsTracks) {
                _unreleasedSearch.value = if (named.isEmpty()) {
                    UnreleasedSearchState.Error(text(R.string.unreleased_no_artist))
                } else {
                    UnreleasedSearchState.Results(artists = named)
                }
                return@launch
            }
            // Published before the trackers are read: the artists are already
            // in hand, and leaving them off screen while a sheet downloads
            // would make an artist search look slower than it is.
            _unreleasedSearch.value = UnreleasedSearchState.Results(
                artists = named,
                searchingTracks = true,
            )
            // A pause before the expensive half. Typing "Hell Of A Life" is
            // four keystrokes, and only the last one needs a tracker.
            delay(UNRELEASED_TRACK_SEARCH_DEBOUNCE_MS)
            if (!isActive || generation != unreleasedSearchGeneration) return@launch
            val inferred = readUnreleasedArtistNames(all, term)
            if (!isActive || generation != unreleasedSearchGeneration) return@launch
            val artists = (named + inferred).distinctBy { it.trackerId }
            val hits = readUnreleasedTrackHits(artists, term, generation)
            if (!isActive || generation != unreleasedSearchGeneration) return@launch
            _unreleasedSearch.value = if (artists.isEmpty() && hits.isEmpty()) {
                UnreleasedSearchState.Error(text(R.string.unreleased_no_match))
            } else {
                UnreleasedSearchState.Results(artists = artists, tracks = hits)
            }
        }
    }

    /**
     * The artists named by YouTube's own answer to [term].
     *
     * A track name is not an artist name: the directory cannot answer "hell
     * of a life" because nobody is called that, but YouTube knows the song
     * and the artist behind it. Asking it, then matching the artist against
     * the directory, is how a track search reaches the right tracker without
     * searching all six hundred.
     */
    private suspend fun readUnreleasedArtistNames(
        all: List<UnreleasedArtist>,
        term: String,
    ): List<UnreleasedArtist> {
        val rows = YtMusicRepository.search(term, SearchFilter.SONGS).getOrNull().orEmpty()
        if (rows.isEmpty()) return emptyList()
        val names = LinkedHashSet<String>()
        rows.forEach { row ->
            val song = row.songOrNull() ?: return@forEach
            song.artist.split(ARTIST_SPLIT)
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .forEach {
                    if (names.size < UNRELEASED_ARTISTS_FROM_YOUTUBE) names.add(it)
                }
        }
        return names.mapNotNull { name -> UnreleasedDirectory.match(all, name) }
    }

    /**
     * The rows in [artists]' trackers that match [term].
     *
     * Bounded twice: only the first [UNRELEASED_TRACKERS_SEARCHED] trackers
     * with working links are read, and the answer stops at
     * [UNRELEASED_TRACK_HITS]. A search is a question, not an archive, and a
     * tracker's own order is the best rank it has.
     */
    private suspend fun readUnreleasedTrackHits(
        artists: List<UnreleasedArtist>,
        term: String,
        generation: Int,
    ): List<UnreleasedTrackHit> {
        val candidates = artists
            .filter { it.linksWork }
            .sortedByDescending { it.best }
            .distinctBy { it.trackerId }
            .take(UNRELEASED_TRACKERS_SEARCHED)
        val hits = mutableListOf<UnreleasedTrackHit>()
        for (artist in candidates) {
            if (hits.size >= UNRELEASED_TRACK_HITS) break
            if (!currentCoroutineContext().isActive || generation != unreleasedSearchGeneration) break
            val meta = UnreleasedTracker.meta(artist.trackerId).getOrNull() ?: continue
            val tab = meta.unreleasedTab ?: continue
            val rows = UnreleasedTracker.allTracks(artist.trackerId, tab.gid).getOrElse { failure ->
                com.music.bitchord.data.TrackLog.w(
                    "BitChord",
                    "unreleased: search in ${artist.name} failed: ${failure.message}",
                    about = artist.trackerId,
                )
                continue
            }
            if (!currentCoroutineContext().isActive || generation != unreleasedSearchGeneration) break
            rows.asSequence()
                .filter { it.matches(term) }
                .take(UNRELEASED_TRACK_HITS - hits.size)
                .forEach { track ->
                    hits += UnreleasedTrackHit(
                        artist = artist,
                        trackerName = meta.name,
                        track = track,
                    )
                }
        }
        return hits
    }

    /** Opens an artist's unreleased tracks, from the search section. */
    fun openUnreleasedArtist(artist: UnreleasedArtist) {
        viewModelScope.launch { loadUnreleasedArtist(artist) }
    }

    /**
     * Opens the unreleased tracks of the artist a page is about.
     *
     * The page knows the artist by the name YouTube Music uses, and the
     * directory knows them by their own. The two are matched by name, and an
     * artist with no tracker says so rather than showing an empty list.
     */
    fun openUnreleasedArtistNamed(name: String) {
        viewModelScope.launch {
            _unreleasedArtist.value = UnreleasedArtistState.Loading
            val artists = UnreleasedDirectory.artists()
            if (!isActive) return@launch
            artists.fold(
                onSuccess = { list ->
                    val artist = UnreleasedDirectory.match(list, name)
                    if (artist == null) {
                        _unreleasedArtist.value = UnreleasedArtistState.Error(text(R.string.unreleased_no_tracker))
                    } else {
                        loadUnreleasedArtist(artist)
                    }
                },
                onFailure = { failure -> _unreleasedArtist.value = UnreleasedArtistState.Error(failure.friendly()) },
            )
        }
    }

    /** Reads an artist's tracker and shows its unreleased tab. */
    private suspend fun loadUnreleasedArtist(artist: UnreleasedArtist) {
        _unreleasedArtist.value = UnreleasedArtistState.Loading
        val meta = UnreleasedTracker.meta(artist.trackerId)
        if (!currentCoroutineContext().isActive) return
        meta.fold(
            onSuccess = { tracker ->
                val tab = tracker.unreleasedTab
                if (tab == null) {
                    _unreleasedArtist.value = UnreleasedArtistState.Error(text(R.string.unreleased_no_tab))
                    return
                }
                val page = UnreleasedTracker.tab(artist.trackerId, tab.gid, limit = UNRELEASED_PAGE)
                if (!currentCoroutineContext().isActive) return
                page.fold(
                    onSuccess = { rows ->
                        _unreleasedArtist.value = UnreleasedArtistState.Tracks(
                            artist = artist,
                            trackerName = rows.trackerName.ifBlank { tracker.name },
                            tabs = tracker.tabs,
                            selected = tab,
                            rows = rows.tracks,
                            hasMore = rows.tracks.size < tab.count,
                            tabNames = rows.tabNames,
                        )
                    },
                    onFailure = { failure ->
                        _unreleasedArtist.value = UnreleasedArtistState.Error(failure.friendly())
                    },
                )
            },
            onFailure = { failure -> _unreleasedArtist.value = UnreleasedArtistState.Error(failure.friendly()) },
        )
    }

    /** Reads another tab of the open artist's tracker. */
    fun selectUnreleasedTab(tab: UnreleasedTab) {
        val current = _unreleasedArtist.value as? UnreleasedArtistState.Tracks ?: return
        if (current.selected == tab) return
        viewModelScope.launch {
            _unreleasedArtist.value = current.copy(
                selected = tab,
                rows = emptyList(),
                loadingMore = true,
                // A search belongs to the tab it was made in. The whole-tab
                // cache is the tracker's, not this tab's, and carrying either
                // over would filter the new tab by an old answer.
                query = "",
                allRows = null,
                loadingAll = false,
            )
            val answer = UnreleasedTracker.tab(current.artist.trackerId, tab.gid, limit = UNRELEASED_PAGE)
            if (!isActive) return@launch
            // The artist may have been closed, or another tab chosen, while
            // the page was on its way. The answer belongs to the tab it was
            // asked for, not to whatever is on screen now.
            val still = _unreleasedArtist.value as? UnreleasedArtistState.Tracks ?: return@launch
            if (still.selected != tab) return@launch
            answer.fold(
                onSuccess = { page ->
                    _unreleasedArtist.value = still.copy(
                        trackerName = page.trackerName.ifBlank { still.trackerName },
                        selected = tab,
                        rows = page.tracks,
                        loadingMore = false,
                        hasMore = page.tracks.size < tab.count,
                        tabNames = page.tabNames.ifEmpty { still.tabNames },
                    )
                },
                onFailure = { failure ->
                    _unreleasedArtist.value = UnreleasedArtistState.Error(failure.friendly())
                },
            )
        }
    }

    /** Reads the next page of the open tab. */
    fun loadMoreUnreleasedTracks() {
        val current = _unreleasedArtist.value as? UnreleasedArtistState.Tracks ?: return
        if (current.loadingMore || !current.hasMore) return
        viewModelScope.launch {
            _unreleasedArtist.value = current.copy(loadingMore = true)
            val offset = current.rows.size
            val answer = UnreleasedTracker.tab(
                current.artist.trackerId,
                current.selected.gid,
                limit = UNRELEASED_PAGE,
                offset = offset,
            )
            if (!isActive) return@launch
            val still = _unreleasedArtist.value as? UnreleasedArtistState.Tracks ?: return@launch
            // Another tab was chosen under this page: its rows belong to a
            // tab that is no longer open.
            if (still.selected != current.selected) return@launch
            answer.fold(
                onSuccess = { page ->
                    val rows = still.rows + page.tracks
                    _unreleasedArtist.value = still.copy(
                        rows = rows,
                        loadingMore = false,
                        hasMore = rows.size < still.selected.count,
                    )
                },
                onFailure = { failure ->
                    _unreleasedArtist.value = still.copy(loadingMore = false)
                    com.music.bitchord.data.TrackLog.w(
                        "BitChord",
                        "unreleased: page at $offset of ${current.selected.slug} failed: ${failure.message}",
                        about = current.artist.trackerId,
                    )
                },
            )
        }
    }

    /** Closes the artist that is open. */
    fun closeUnreleasedArtist() {
        _unreleasedArtist.value = UnreleasedArtistState.Idle
    }

    /**
     * The search field inside the open tracker's card.
     *
     * The first non-blank query reads the whole tab, because the row the
     * listener is looking for may be thousands of rows past the page that is
     * on screen. Until it arrives the loaded pages are filtered, so the field
     * answers immediately and fills in as the rest of the sheet lands.
     */
    fun searchUnreleasedTab(query: String) {
        val current = _unreleasedArtist.value as? UnreleasedArtistState.Tracks ?: return
        val loading = current.allRows == null && current.loadingAll
        _unreleasedArtist.value = current.copy(
            query = query,
            loadingAll = loading || (query.isNotBlank() && current.allRows == null),
        )
        if (query.isBlank() || current.allRows != null || current.loadingAll) return
        val artist = current.artist
        val tab = current.selected
        viewModelScope.launch {
            val answer = UnreleasedTracker.allTracks(artist.trackerId, tab.gid)
            if (!isActive) return@launch
            val still = _unreleasedArtist.value as? UnreleasedArtistState.Tracks ?: return@launch
            // Another tab or another artist has replaced this one while the
            // sheet was on its way.
            if (still.selected != tab || still.artist.trackerId != artist.trackerId) return@launch
            answer.fold(
                onSuccess = { rows ->
                    _unreleasedArtist.value = still.copy(allRows = rows, loadingAll = false)
                },
                onFailure = { failure ->
                    _unreleasedArtist.value = still.copy(loadingAll = false)
                    com.music.bitchord.data.TrackLog.w(
                        "BitChord",
                        "unreleased: whole tab of ${tab.slug} failed: ${failure.message}",
                        about = artist.trackerId,
                    )
                },
            )
        }
    }

    /**
     * A search asked for, as a request the pipeline below decides what to do
     * with.
     *
     * [ticket] is what makes a late answer harmless: a response is only
     * written to the screen if its id is still the newest one asked for.
     */
    private data class SearchRequest(
        val query: String,
        val filter: SearchFilter,
        val source: SearchSource,
        val ticket: SearchTicket,
    )

    /**
     * The cache key of one answer.
     *
     * The source is in the key: Spotify's answer and YouTube Music's answer
     * to the same words are different answers, and one of them must never be
     * shown for the other.
     */
    private fun cacheKey(query: String, filter: SearchFilter, source: SearchSource) =
        searchCacheKey(query, filter, source)

    /**
     * The results of the longest earlier query this one starts with — near
     * enough to leave up while the narrower search runs.
     */
    private fun prefixMatch(query: String, filter: SearchFilter, source: SearchSource): List<SearchResult>? {
        val prefix = "${source.name}:${filter.name}:"
        return searchCache.snapshot()
            .filterKeys { it.startsWith(prefix) && query.startsWith(it.removePrefix(prefix), true) }
            .maxByOrNull { it.key.length }
            ?.value
            ?.rows
    }

    private fun runSearch() {
        val query = _query.value
        if (query.isBlank()) {
            // Nothing in flight can still be waiting to overwrite this: the
            // id it would be checked against has already moved past it.
            searchOwnership.supersede()
            lastSearchRequest = null
            searchSession = null
            _searchLoadingMore.value = false
            _results.value = null
            return
        }
        val filter = _filter.value
        val ticket = searchOwnership.issue(filter)
        _searchScrollReset.value += 1
        searchSession = null
        _searchLoadingMore.value = false
        val request = SearchRequest(query, filter, _searchSource.value, ticket)
        lastSearchRequest = request
        searchRequests.tryEmit(request)
    }

    /**
     * The listener changed: signed out, or switched account or channel.
     *
     * A Library search is the leaving listener's own songs. Its cached answers
     * are dropped, anything still in flight is superseded, and a Library
     * search on screen is asked again as whoever is listening now — which,
     * signed out, is the pipeline saying why there is nothing to search.
     * A catalogue search is nobody's in particular and is left alone.
     */
    private fun onSearchListenerChanged() {
        searchCache.snapshot().keys
            .filter(::isAccountPrivateSearchKey)
            .forEach { searchCache.remove(it) }
        val last = lastSearchRequest ?: return
        if (!last.filter.requiresAuth) return
        if (_results.value == null) {
            // Cleared since it was asked: nothing to answer again, only
            // something still in flight to stop.
            searchOwnership.supersede()
            lastSearchRequest = null
            return
        }
        searchSession = null
        _searchLoadingMore.value = false
        _results.value = UiState.Loading
        val request = last.copy(ticket = searchOwnership.issue(last.filter))
        lastSearchRequest = request
        searchRequests.tryEmit(request)
    }

    /**
     * The search pipeline, started once and left running for the lifetime of
     * the view model.
     *
     * The point of it being one long-lived collector is that a new search no
     * longer cancels the request before it out of a fresh coroutine.
     * Cancelling a call mid-flight tears down its socket, and on a pooled HTTP
     * client that is felt by whatever picks that connection up next — which is
     * how one search could end in "Software caused connection abort" for a
     * request that was never itself in any trouble.
     *
     * There is no debounce here any more, and nothing to absorb: a search is
     * only ever asked for by a deliberate act — the search button, a
     * suggestion or history row, a filter tab — so the request that arrives is
     * already the one the user meant, and making them wait out a timer for it
     * would be a delay with nothing behind it. Typing asks
     * [startSuggestPipeline] for completions instead and leaves the results
     * alone.
     */
    private fun startSearchPipeline() = viewModelScope.launch {
        searchRequests
            .collectLatest { request ->
                // Superseded before it was even picked up — by a newer search,
                // or by the listener it was asked as leaving.
                if (!searchOwnership.owns(request.ticket)) return@collectLatest
                // Library is the account's own songs: signed out there is
                // nothing to search, so it says why rather than asking. Ahead
                // of the cache, so a signed-out page can't show an earlier
                // account's library.
                if (request.filter.requiresAuth && !_signedIn.value) {
                    _results.value = UiState.Error(text(R.string.library_sign_in_description))
                    return@collectLatest
                }
                // Unreleased is not YouTube's: it answers from the public
                // directory of unreleased trackers, and its rows are drawn by
                // the search screen's own section. Nothing here is a video
                // id, so none of the YouTube machinery below applies — and
                // asking YouTube for it would answer with whatever matched
                // the words, which is the opposite of what was asked for.
                if (request.filter == SearchFilter.UNRELEASED) {
                    // An empty answer, so the filter tabs stay on screen: a
                    // filter that hides itself cannot be left.
                    _results.value = UiState.Success(emptyList())
                    searchUnreleased(request.query)
                    return@collectLatest
                }
                val key = cacheKey(request.query, request.filter, request.source)
                // Something to look at immediately: the exact answer if this
                // query has been run before, otherwise the closest earlier
                // one. Only fall back to a spinner with neither.
                val exact = searchCache.get(key)
                val cached = exact?.rows ?: prefixMatch(request.query, request.filter, request.source)
                _results.value = cached?.let { UiState.Success(it.withoutBlockedArtists()) }
                    ?: UiState.Loading
                if (exact != null) {
                    searchSession = SearchSession(
                        key = key,
                        ticket = request.ticket,
                        filter = request.filter,
                        continuation = exact.continuation,
                        nextOffset = exact.nextOffset,
                        source = request.source,
                        query = request.query,
                    )
                    return@collectLatest
                }

                // Spotify has its own catalogue and its own backend. The
                // search is asked there, and the rows it answers with are
                // this app's rows: Spotify's collections open their own
                // pages, and Spotify's tracks are matched to something that
                // can play before they are drawn.
                if (request.source == SearchSource.SPOTIFY) {
                    val page = runCatching {
                        com.music.bitchord.data.spotify.SpotifySearch.searchPage(
                            request.query,
                            request.filter,
                        )
                    }
                    if (!searchOwnership.owns(request.ticket)) return@collectLatest
                    _results.value = page.fold(
                        onSuccess = { spotify ->
                            // The rows are published the usual way, and a
                            // page that comes back empty — or whose every row
                            // is filtered out — says what the answer actually
                            // contained. "No results" on its own is three
                            // different faults wearing one sentence: the
                            // catalogue had nothing, the answer was in a shape
                            // this build cannot read, or Spotify's tracks
                            // matched nothing playable.
                            val published = publishedRows(
                                rows = spotify.rows,
                                continuation = null,
                                nextOffset = spotify.nextOffset,
                                key = key,
                                ticket = request.ticket,
                                filter = request.filter,
                                source = request.source,
                            )
                            if (published is UiState.Success) {
                                published
                            } else {
                                UiState.Error(
                                    "Spotify found nothing for \"" + request.query +
                                        "\" — " + spotify.diagnostic,
                                )
                            }
                        },
                        onFailure = { failure -> UiState.Error(failure.friendly()) },
                    )
                    return@collectLatest
                }

                // Apple's catalogue, the same arrangement as Spotify's: the
                // search is asked through the web player's bearer, and the
                // rows it answers with are this app's rows — an Apple album or
                // playlist opens its own page, and an Apple track is matched to
                // something that can play before it is drawn.
                if (request.source == SearchSource.APPLE) {
                    val page = runCatching {
                        AppleMusicSearch.page(request.query, request.filter)
                    }
                    if (!searchOwnership.owns(request.ticket)) return@collectLatest
                    _results.value = page.fold(
                        onSuccess = { apple ->
                            val published = publishedRows(
                                rows = apple.rows,
                                continuation = null,
                                nextOffset = apple.nextOffset,
                                key = key,
                                ticket = request.ticket,
                                filter = request.filter,
                                source = request.source,
                            )
                            if (published is UiState.Success) {
                                published
                            } else {
                                UiState.Error(
                                    "Apple Music found nothing for \"" + request.query +
                                        "\" — " + apple.diagnostic,
                                )
                            }
                        },
                        onFailure = { failure -> UiState.Error(failure.friendly()) },
                    )
                    return@collectLatest
                }

                // A Library answer belongs to the listener, and a candidate
                // account under validation signs requests before the listener
                // moves. Wait it out, as [fetchLibrary] does; validation that
                // settles either way asks the search again as whoever is
                // listening, superseding this one.
                if (request.filter.requiresAuth) {
                    credentialsInValidation.awaitSettled()
                    if (!searchOwnership.owns(request.ticket)) return@collectLatest
                }

                // Search is YouTube's alone. A module is a *substitution*
                // layer, not a catalogue to browse: it never has cover art,
                // radio, related tracks or an album page, so its rows arrived
                // in the results list looking like YouTube's and then behaved
                // nothing like them. Every track found here takes the ordinary
                // YouTube path and is handed to the module at playback time —
                // see [SourceResolver.substituteForYouTube] — which upgrades
                // the ones it holds without any of them having to be a
                // separate row to pick between.
                val result: Result<YtMusicRepository.SearchPage> =
                    if (request.filter == SearchFilter.PODCASTS) {
                        // Podcasts are not in YouTube's catalogue — answer from the
                        // Apple podcast directory and surface each show as a browse row.
                        runCatching {
                            val shows = ItunesPodcasts.search(request.query, limit = 30)
                            shows.forEach { itunesShows[it.collectionId] = it }
                            YtMusicRepository.SearchPage(
                                rows = shows.map { it.toPodcastBrowse() },
                                continuation = null,
                            )
                        }
                    } else {
                        YtMusicRepository.searchPage(request.query, request.filter)
                    }
                // A search that has been superseded shouldn't land on screen,
                // whether it succeeded or failed.
                if (!searchOwnership.owns(request.ticket)) {
                    // Still the newest search, so only the credentials moved
                    // under it — a session scope installed with another
                    // account index, say. Nothing else will ask again, so
                    // this does, as the listener now signing requests.
                    if (searchOwnership.isNewest(request.ticket)) onSearchListenerChanged()
                    return@collectLatest
                }
                _results.value = result.fold(
                    onSuccess = { page ->
                        published(page, key, request.ticket, request.filter, request.source)
                    },
                    onFailure = { failure -> UiState.Error(failure.friendly()) },
                )
            }
    }

    /**
     * Continues the visible search only when the list reaches its end. This is
     * deliberately separate from the first-page request: waiting for every
     * continuation was the reason a search sat on a spinner for seconds.
     */
    fun loadMoreSearchResults() {
        val session = searchSession ?: return
        if (_searchLoadingMore.value) return
        if (session.source == SearchSource.SPOTIFY) {
            loadMoreSpotifyResults(session)
            return
        }
        if (session.source == SearchSource.APPLE) {
            loadMoreAppleResults(session)
            return
        }
        val token = session.continuation ?: return
        _searchLoadingMore.value = true
        viewModelScope.launch {
            val next = YtMusicRepository.searchContinuation(token, session.filter)
            val stillCurrent = searchSession == session && searchOwnership.owns(session.ticket)
            if (stillCurrent) {
                // Cleared only while this request still owns the search: the
                // merge below suspends, and a newer search's load-more may be
                // in flight by the time it resumes.
                var owns = true
                next.onSuccess { page ->
                    val current = (_results.value as? UiState.Success)?.data.orEmpty()
                    // Off the main thread: a long scroll is a few hundred rows.
                    val merged = withContext(Dispatchers.Default) {
                        (current + page.rows).distinctBy(::searchResultKey)
                            .withoutRepeatedRecordings()
                            .withoutBlockedArtists()
                    }
                    // The merge suspended; a search started meanwhile owns the list now.
                    owns = searchSession == session && searchOwnership.owns(session.ticket)
                    if (owns) {
                        searchCache.put(session.key, SearchCacheEntry(merged, page.continuation))
                        searchSession = session.copy(continuation = page.continuation)
                        _results.value = UiState.Success(merged)
                    }
                }
                if (owns) _searchLoadingMore.value = false
            }
        }
    }

    /**
     * The next page of a Spotify search.
     *
     * Spotify pages by number rather than by a continuation token, so the
     * session carries the offset the next page starts at. The rows are
     * merged the same way YouTube Music's are.
     */
    private fun loadMoreSpotifyResults(session: SearchSession) {
        val offset = session.nextOffset ?: return
        _searchLoadingMore.value = true
        viewModelScope.launch {
            val next = runCatching {
                com.music.bitchord.data.spotify.SpotifySearch.searchPage(
                    session.query,
                    session.filter,
                    offset,
                )
            }
            val stillCurrent = searchSession == session && searchOwnership.owns(session.ticket)
            if (stillCurrent) {
                // Cleared only while this request still owns the search: the
                // merge below suspends, and a newer search's load-more may be
                // in flight by the time it resumes.
                var owns = true
                next.onSuccess { page ->
                    val current = (_results.value as? UiState.Success)?.data.orEmpty()
                    val merged = withContext(Dispatchers.Default) {
                        (current + page.rows)
                            .distinctBy(::searchResultKey)
                            .withoutRepeatedRecordings()
                            .withoutBlockedArtists()
                    }
                    // The merge suspended; a search started meanwhile owns the list now.
                    owns = searchSession == session && searchOwnership.owns(session.ticket)
                    if (owns) {
                        searchCache.put(session.key, SearchCacheEntry(merged, null, page.nextOffset))
                        searchSession = session.copy(nextOffset = page.nextOffset)
                        _results.value = UiState.Success(merged)
                    }
                }
                if (owns) _searchLoadingMore.value = false
            }
        }
    }

    /**
     * The next page of an Apple search.
     *
     * Apple pages by offset the way Spotify does, so the session carries the
     * offset the next page starts at. The rows are merged the same way.
     */
    private fun loadMoreAppleResults(session: SearchSession) {
        val offset = session.nextOffset ?: return
        _searchLoadingMore.value = true
        viewModelScope.launch {
            val next = runCatching {
                AppleMusicSearch.page(session.query, session.filter, offset)
            }
            val stillCurrent = searchSession == session && searchOwnership.owns(session.ticket)
            if (stillCurrent) {
                var owns = true
                next.onSuccess { page ->
                    val current = (_results.value as? UiState.Success)?.data.orEmpty()
                    val merged = withContext(Dispatchers.Default) {
                        (current + page.rows)
                            .distinctBy(::searchResultKey)
                            .withoutRepeatedRecordings()
                            .withoutBlockedArtists()
                    }
                    // The merge suspended; a search started meanwhile owns the list now.
                    owns = searchSession == session && searchOwnership.owns(session.ticket)
                    if (owns) {
                        searchCache.put(session.key, SearchCacheEntry(merged, null, page.nextOffset))
                        searchSession = session.copy(nextOffset = page.nextOffset)
                        _results.value = UiState.Success(merged)
                    }
                }
                if (owns) _searchLoadingMore.value = false
            }
        }
    }

    /**
     * The typeahead pipeline, alongside [startSearchPipeline] and for the same
     * structural reason — one long-lived collector rather than a coroutine per
     * keystroke, so a lookup the user has typed past doesn't take a pooled
     * socket down with it.
     *
     * This one *does* debounce, and that isn't the timer that was taken off the
     * search. It's two orders of magnitude shorter, and it's paid for by the
     * request behind it being a few hundred bytes rather than a full page of
     * results — a burst of keystrokes shouldn't each cost a round trip, but the
     * gap has to be short enough that the list is up before the next letter is
     * typed. Nothing is waiting on it either way: the row the user typed is
     * already on screen from the keystroke itself.
     *
     * A failure is left on the floor. There is no worthwhile way to report
     * "couldn't suggest anything" in a list of suggestions, and the typed text
     * is standing there as a working first row regardless.
     */
    @OptIn(FlowPreview::class)
    private fun startSuggestPipeline() = viewModelScope.launch {
        // Whether a list for [input] is still wanted. False once the field has
        // moved on: typed further, or searched — which empties [_suggestions],
        // and a late answer writing to it would reopen the suggestions over
        // the results the user is by then reading.
        fun stillWanted(input: String) = _query.value == input && !searchSubmitted

        suggestRequests
            .debounce(SUGGEST_DEBOUNCE_MS)
            .collectLatest { input ->
                if (!stillWanted(input)) return@collectLatest
                val fetched = YtMusicRepository.searchSuggestions(input).getOrNull()
                    ?: return@collectLatest
                // Asked again on the way back; the field is live throughout.
                if (!stillWanted(input)) return@collectLatest
                _suggestions.value = listOf(input) +
                    fetched.filterNot { it.equals(input, ignoreCase = true) }
            }
    }

    /**
     * Parallel pipeline that fetches live media results (tracks, artists,
     * albums) for the current query text. Runs alongside [startSuggestPipeline]
     * with its own debounce so a fast typist doesn't saturate the network.
     */
    @OptIn(FlowPreview::class)
    private fun startTypeaheadMediaPipeline() = viewModelScope.launch {
        suggestRequests
            .debounce(TYPEAHEAD_MEDIA_DEBOUNCE_MS)
            .collectLatest { input ->
                if (input.isBlank()) {
                    _typeaheadResults.value = emptyList()
                    return@collectLatest
                }
                // Only show media results while the user is still typing — not
                // reading committed search results. The query-text check on its
                // own isn't enough: a late suggestion callback can repopulate
                // _suggestions after submission, and we must not re-open the
                // typeahead dropdown under an already-committed search.
                if (searchSubmitted) {
                    _typeaheadResults.value = emptyList()
                    return@collectLatest
                }
                val result = YtMusicRepository.searchTypeahead(input).getOrNull()
                // If the field moved on, drop the result silently.
                if (_query.value != input) {
                    _typeaheadResults.value = emptyList()
                    return@collectLatest
                }
                // Cap results so the dropdown doesn't grow unbounded.
                _typeaheadResults.value = result?.rows.orEmpty()
                    .withoutBlockedArtists()
                    .take(TYPEAHEAD_MAX_RESULTS)
            }
    }

    /** Caches and publishes the initial result page without waiting for later pages. */
    private fun published(
        page: YtMusicRepository.SearchPage,
        key: String,
        ticket: SearchTicket,
        filter: SearchFilter,
        source: SearchSource,
    ): UiState<List<SearchResult>> = publishedRows(
        rows = page.rows,
        continuation = page.continuation,
        nextOffset = null,
        key = key,
        ticket = ticket,
        filter = filter,
        source = source,
    )

    /**
     * Publishes one page of results, and remembers where the next one starts.
     *
     * Shared by the two backends: what differs between them is only how the
     * next page is addressed — a continuation token for YouTube Music, an
     * offset for Spotify — and how the rows are made.
     */
    private fun publishedRows(
        rows: List<SearchResult>,
        continuation: String?,
        nextOffset: Int?,
        key: String,
        ticket: SearchTicket,
        filter: SearchFilter,
        source: SearchSource,
    ): UiState<List<SearchResult>> {
        val clean = rows.withoutBlockedArtists()
        if (clean.isEmpty()) return UiState.Error(text(R.string.no_results))
        searchCache.put(key, SearchCacheEntry(clean, continuation, nextOffset))
        searchSession = SearchSession(
            key = key,
            ticket = ticket,
            filter = filter,
            continuation = continuation,
            nextOffset = nextOffset,
            source = source,
            query = _query.value.trim(),
        )
        prefetchTopResult(clean)
        return UiState.Success(clean)
    }

    private fun searchResultKey(row: SearchResult): String = when (row) {
        is SearchResult.TopTrack -> "v:${row.song.videoId}"
        is SearchResult.Track -> "v:${row.song.videoId}"
        is SearchResult.Browse -> "b:${row.item.browseId}"
    }

    /**
     * The enabled non-YouTube sources, asked at the same time and returned
     * split at YouTube's own place in the order.
     *
     * The split is what makes the Sources screen's ordering visible where it
     * matters most. A library server ranked above YouTube puts its own copies
     * at the top of the results — which is the whole point of ranking it there —
     * and one ranked below appears under them instead.
     *
     * Only the Songs filter fans out: albums, artists and playlists are
     * browse-shaped, and [MusicSource] deliberately answers for tracks only.
     *
     * Asked of the playback list rather than every enabled source, so a result
     * offered here is one this connection's ceiling would actually let play —
     * a row that can only be tapped into a YouTube stream is a lie about where
     * the track is coming from.
     */
    private suspend fun sourceResults(
        query: String,
        filter: SearchFilter,
    ): Pair<List<SearchResult>, List<SearchResult>> = coroutineScope {
        if (filter != SearchFilter.SONGS) return@coroutineScope emptyList<SearchResult>() to emptyList()
        val active = SourceRegistry.activeForPlayback()
        val youtubeRank = active.indexOfFirst { it.kind == SourceKind.YOUTUBE }
            .let { if (it < 0) active.size else it }

        val answers = active
            .filter { it.kind != SourceKind.YOUTUBE }
            .map { source ->
                source to async {
                    // Per-source, so one slow or unreachable server delays the
                    // results by at most this much rather than for as long as
                    // its socket takes to give up.
                    runCatching {
                        withTimeout(SOURCE_SEARCH_TIMEOUT_MS) { source.search(query, SOURCE_SEARCH_LIMIT) }
                    }.getOrDefault(emptyList())
                }
            }

        val above = mutableListOf<SearchResult>()
        val below = mutableListOf<SearchResult>()
        answers.forEach { (source, job) ->
            val rows = job.await().map { SearchResult.Track(it) }
            val rank = active.indexOfFirst { it.configId == source.configId }
            if (rank in 0 until youtubeRank) above += rows else below += rows
        }
        above to below
    }

    /**
     * Warms the stream URL for the top song result the instant results land,
     * not when it's tapped. [AudioCache] gives a head start to whatever's
     * already queued; a fresh search has nothing queued yet, and the top
     * result is overwhelmingly what gets tapped — see [play][MainActivity.play].
     * The exact search result is warmed because video tracks now play their
     * own audio by default; catalogue matching is only requested manually.
     */
    private fun prefetchTopResult(rows: List<SearchResult>) {
        val song = rows.firstNotNullOfOrNull {
            when (it) {
                is SearchResult.TopTrack -> it.song
                is SearchResult.Track -> it.song
                is SearchResult.Browse -> null
            }
        } ?: return
        viewModelScope.launch {
            runCatching {
                val audio = song
                // A source-backed row resolves through its own source already
                // and never takes the YouTube path — warming either half of
                // this for one would be work nothing asks for.
                if (SourceRegistry.parseTrackKey(audio.videoId) != null) return@runCatching
                // JioSaavn first, on the same reasoning as the queue's
                // read-ahead: it is the copy that will actually be played if it
                // has the track, so warming YouTube's URL instead warms the one
                // that loses. Pinned through [StreamChoice] so playback opens
                // this very stream rather than racing for it again — see
                // [SourceResolver.prefetchSubstitute], which requires it.
                val warmed = SourceResolver.prefetchSubstitute(
                    TrackMatcher.Target(
                        title = audio.title,
                        artist = audio.artist,
                        durationSec = TrackMatcher.secondsOf(audio.durationText),
                        album = audio.albumName,
                        isExplicit = audio.isExplicit,
                        isVideo = audio.isVideo,
                    ),
                )
                if (warmed != null) {
                    StreamChoice.remember(audio.videoId, warmed, substituted = true)
                    return@runCatching
                }
                // Disabled, or hasn't got it: the tap path falls back to
                // YouTube, so that is what is worth having ready — unless
                // YouTube is switched off, where the tap path fails instead and
                // there is nothing to warm.
                if (SourceRegistry.youtubeEnabled()) StreamResolver.resolve(audio.videoId)
            }
        }
    }

    companion object {
        /** [HomeFeedCache]'s name for Radio's Your Mixes: kept like a page of one shelf. */
        private const val RADIO_MIXES_CACHE = "radio_mixes"

        /** How many tracks YouTube's edit endpoint takes in one request. */
        private const val ADD_TO_PLAYLIST_BATCH = 50

        /** How many Spotify tracks are looked up on YouTube Music at once. */
        private const val SPOTIFY_MATCH_PARALLELISM = 6

        /**
         * How long a keystroke waits before the typeahead is asked about it.
         *
         * Not the search's timer — searches aren't on a timer any more. This
         * one only stops a fast typist spending a round trip per letter, so it
         * wants to be as short as it can be while still collapsing a burst:
         * long enough that "cold" isn't four lookups, short enough that the
         * list is up by the time the thumb has left the key.
         */
        const val SUGGEST_DEBOUNCE_MS = 180L

        /**
         * Debounce for the parallel media-search pipeline. Slightly longer than
         * text suggestions so it doesn't fire on every single keystroke — a
         * full search is heavier than a suggestion request, and the UI only
         * needs a few results to fill the dropdown.
         */
        const val TYPEAHEAD_MEDIA_DEBOUNCE_MS = 350L

        /**
         * Maximum number of live media results shown in the typeahead dropdown.
         * Enough to give variety without making the list unscrollable.
         */
        const val TYPEAHEAD_MAX_RESULTS = 15

        const val SEARCH_CACHE_ENTRIES = 100
        const val SEARCH_CACHE_TRIMMED = 8

        /**
         * How long any one source gets to answer a search.
         *
         * Short on purpose: these run alongside the YouTube search, and their
         * only job is to be *there* when it lands. A home server reached over
         * a VPN that takes eight seconds has effectively not answered, and
         * holding the whole result list for it would make search feel worse
         * for the sake of results the user can still get by searching again.
         */
        const val SOURCE_SEARCH_TIMEOUT_MS = 4000L

        /** Enough to be worth scrolling, short enough not to bury YouTube's own rows. */
        const val SOURCE_SEARCH_LIMIT = 12

        /**
         * What a page with an empty listing says.
         *
         * Named because it is a state one can be got *out* of, not just a
         * message: an own playlist with nothing in it lands here, and adding the
         * first track to it has to be able to tell "this page is empty" apart
         * from "this page failed to load" — see [appendToOpenPlaylist].
         */

        /**
         * What a downloaded playlist's page says once the files under it are
         * gone.
         *
         * A record here outlives the folder it names — the user is expected to
         * manage Downloads with a file manager — so this is a state its page has
         * to be able to reach, not an error. Named because three places say it:
         * the page, its refresh, and the long-press menu that queues it without
         * opening it.
         */

        fun browseTypeOf(browseId: String, fallback: BrowseType = BrowseType.OTHER): BrowseType = when {
            browseId.startsWith(Downloads.PLAYLIST_PREFIX) -> BrowseType.PLAYLIST
            browseId.startsWith("UC") -> BrowseType.ARTIST
            browseId.startsWith("MPREb") || browseId.startsWith("VLOLAK") || browseId.startsWith("OLAK") -> BrowseType.ALBUM
            browseId.startsWith("VL") || browseId.startsWith("PL") -> BrowseType.PLAYLIST
            else -> fallback
        }
    }

    /**
     * A remote file library behind a `local:` page: how to list it and what
     * an empty listing says. One entry per library keeps the detail loader,
     * the refresher and the queue collector from each repeating the switch —
     * a third library adds one line here and nothing anywhere else.
     */
    private data class RemoteLibrary(
        val emptyRes: Int,
        val songs: suspend () -> List<Song>,
    )

    private fun remoteLibrary(browseId: String): RemoteLibrary? = when (browseId) {
        com.music.bitchord.data.webdav.WebDavConfig.BROWSE_ID ->
            RemoteLibrary(
                R.string.webdav_empty,
                com.music.bitchord.data.webdav.WebDavRepository::getSongs,
            )
        com.music.bitchord.data.smb.SmbConfig.BROWSE_ID ->
            RemoteLibrary(
                R.string.smb_empty,
                com.music.bitchord.data.smb.SmbRepository::getSongs,
            )
        else -> null
    }

    private suspend fun remoteSongsState(remote: RemoteLibrary): UiState<List<Song>> =
        com.music.bitchord.data.remote.RemoteListing.state(runCatching { remote.songs() }, text(remote.emptyRes))

    /**
     * Re-reads an open remote-library page after its server settings change.
     * A no-op when the page isn't open — the next visit lists fresh anyway.
     */
    private fun reloadRemoteDetail(browseId: String) {
        if (_detailStack.value.any { page -> page.browseId == browseId }) {
            reloadLocalDetail(browseId)
        }
    }

    fun openDetail(
        browseId: String,
        title: String,
        subtitle: String = "",
        thumbnailUrl: String? = null,
        type: BrowseType = BrowseType.OTHER,
    ) {
        // A fast double tap used to push two identical loading pages and launch
        // two identical browse requests. Besides wasting the connection, both
        // completions then raced to update every matching browse id in the
        // stack. The page is pushed synchronously, so this closes that window
        // without suppressing a deliberate revisit after the first page loads.
        if (_detailStack.value.lastOrNull()?.let {
                it.browseId == browseId && it.songs is UiState.Loading
            } == true
        ) return
        if (browseId.startsWith(SPOTIFY_PAGE_PREFIX)) {
            openSpotifyPage(browseId, title, subtitle, thumbnailUrl)
            return
        }
        // An album, an artist or a category from Spotify's home. Each of them
        // is a card on that page, and a card that opens nothing is a dead end,
        // so each has a page of its own — read through Spotify's own
        // operations, the way the web player reads them.
        if (browseId.startsWith(SPOTIFY_ALBUM_PREFIX) ||
            browseId.startsWith(SPOTIFY_ARTIST_PREFIX) ||
            browseId.startsWith(SPOTIFY_CATEGORY_PREFIX)
        ) {
            openSpotifyCollection(browseId, title, subtitle, thumbnailUrl)
            return
        }
        if (browseId.startsWith(AppleMusicSearch.ALBUM_PREFIX) ||
            browseId.startsWith(AppleMusicSearch.PLAYLIST_PREFIX)
        ) {
            openApplePage(browseId, title, subtitle, thumbnailUrl)
            return
        }
        // An Apple artist: their own page, read from Apple's artist page. Not
        // this app's YouTube browse — an `apple:artist:<id>` is not a YouTube
        // id, and handing it over was the 400 the artist card answered with.
        if (browseId.startsWith(AppleMusicSearch.ARTIST_PREFIX)) {
            openAppleArtist(browseId, title, subtitle, thumbnailUrl)
            return
        }
        // The account's own playlists and albums: same page, same cards, read
        // from Apple's `/me/library` instead of its catalog.
        if (AppleMusicLibrary.isLibraryId(browseId)) {
            openApplePage(browseId, title, subtitle, thumbnailUrl)
            return
        }
        val resolved = browseTypeOf(browseId, type)
        val opened = markDetailOpened(browseId)
        _detailStack.value += DetailPage(
            browseId = browseId,
            title = title,
            subtitle = subtitle,
            thumbnailUrl = thumbnailUrl,
            songs = UiState.Loading,
            type = resolved,
            opening = opened,
        )
        viewModelScope.launch {
            // One load per page at a time. A previous load of this same page
            // (its verified walk still running, its network phase still in
            // flight) is dropped rather than left to compete with this one —
            // which is what made every re-open slower than the last.
            coroutineContext[Job]?.let { detailLoadJobs.put(browseId, it)?.cancel() }
            var sections = emptyList<HomeShelf>()
            // Callers that open an artist from a track — the player, the
            // long-press menu — only have that track's cover art and its full
            // credit ("A, B & C") to hand, so the page swaps in the artist's
            // own picture and name once they arrive.
            var artwork: String? = null
            var name: String? = null
            /**
             * The credit line, when the page had to supply its own.
             *
             * Only a link tapped outside the app arrives with neither — see
             * [com.music.bitchord.playback.MusicLink]. Every other caller was
             * looking at a card that already said this.
             */
            var credit: String? = null
            /** Set when the track list carries on past its first response. */
            var more: String? = null
            /** Tracks YouTube offers to round the playlist out — see [DetailPage.suggestedSongs]. */
            var suggested: List<Song> = emptyList()
            /** Whether this release is already saved — see [DetailPage.library]. */
            var library: LibraryState? = null
            /** YouTube's own "About" blurb — see [DetailPage.description]. */
            var description: String? = null
            /** Artist header stats — see [DetailPage.subscriberCountText]. */
            var subscriberCountText: String? = null
            var monthlyListenerCount: String? = null
            /** Whether this artist is subscribed to — see [DetailPage.subscription]. */
            var subscription: SubscriptionState? = null
            val localPlaylist = com.music.bitchord.data.spotify.LocalPlaylistStore.getPlaylist(browseId)
            val remote = remoteLibrary(browseId)
            // The download index is read off disk in the background at start,
            // and both the record's own rows and the question "is this a
            // downloaded release?" depend on it. Await it, bounded, so a cold
            // start cannot read "nothing downloaded" and send a local page
            // down the verified path or, worse, the network.
            withTimeoutOrNull(INDEX_READY_WAIT_MS) { Downloads.awaitIndexReady() }
            val downloadedId = downloadedRecordKey(browseId)
            val isLocalId = browseId.startsWith("local:")
            // A release downloaded whole — opened by its YouTube id from the
            // Playlists shelf or a search hit, or by the page id the On Device
            // shelf builds (`local:playlist:<record>`) — takes its record's own
            // rows first: instant, and enough for the page to be usable. The
            // verified listing follows and replaces them.
            //
            // Both id shapes have to be here. The shelf builds its card from
            // [Downloads.pageIdFor], which shares the namespace the listener's
            // own playlists use, so a guard on "not a local id" skipped exactly
            // the pages this exists for and left them on the verified walk — a
            // file check per track, awaited before the first paint.
            val onDevice = if (localPlaylist == null && remote == null && downloadedId != null) {
                snapshotOf(browseId)
            } else {
                emptyList()
            }
            if (onDevice.isNotEmpty()) {
                _detailStack.value = _detailStack.value.map {
                    if (it.browseId == browseId && it.songs is UiState.Loading) it.copy(songs = UiState.Success(onDevice)) else it
                }
            }
            // A playlist that was downloaded whole is a promise about a moving
            // thing, and opening its page is the moment the listener is most
            // likely to have just added something to it. So this is when it is
            // worth looking — throttled inside the sync itself, because
            // flicking between playlists must not become a machine walking
            // each one to its end.
            if (downloadedId != null) {
                com.music.bitchord.download.DownloadedPlaylistSync.refresh(
                    getApplication(),
                    downloadedId,
                )
            }
            // Who the page was opened for: its continuation walk belongs to that
            // listener, even when the first response lands after a switch.
            // Captured before the scope wait below, so a switch during that
            // wait leaves the page with the listener it was opened for, and
            // [fillIn] stops rather than continue it as the new one. A
            // candidate account under validation is waited out first: until it
            // ends, the credentials are not the listener's.
            val remotePage = localPlaylist == null && remote == null && !isLocalId
            if (remotePage) credentialsInValidation.awaitSettled()
            val openedFor = listenerKey()
            // The credentials, though, are read once the session scope is in:
            // installing it right after an account switch can change them for
            // the same listener, and the page's own browse waits for it anyway —
            // reading them earlier would drop its continuation. Already-resolved
            // scopes return at once; on-device pages skip it.
            if (remotePage) Innertube.ensureSessionScope()
            val credentials = Innertube.listenerGeneration
            val state = when {
                localPlaylist != null -> {
                    name = localPlaylist.title
                    credit = getApplication<Application>().getString(R.string.local_playlist_subtitle, localPlaylist.songs.size)
                    artwork = localPlaylist.songs.firstOrNull { !it.thumbnailUrl.isNullOrBlank() }?.thumbnailUrl
                    // An empty folder is not an import that failed — it is a
                    // folder nobody has put anything in yet.
                    if (localPlaylist.songs.isEmpty()) {
                        UiState.Error(
                            text(
                                if (localPlaylist.isFolder) R.string.folder_empty else R.string.spotify_import_empty_playlist,
                            ),
                        )
                    } else {
                        UiState.Success(localPlaylist.songs)
                    }
                }
                remote != null -> remoteSongsState(remote)
                Downloads.recordIdOf(browseId) != null -> {
                    val songs = downloadedPlaylist(browseId)
                    if (songs.isEmpty()) UiState.Error(text(R.string.downloaded_playlist_empty))
                    else UiState.Success(songs)
                }
                browseId == "local:downloads" -> {
                    val context = getApplication<Application>()
                    // Snapshot first (record rows, no disk I/O), verified
                    // replaces it below — same pattern as [onDevice] above.
                    // A 1,600-track verify costs seconds; the snapshot is free.
                    Downloads.snapshotSongs().takeIf { it.isNotEmpty() }?.let { snap ->
                        _detailStack.value = _detailStack.value.map {
                            if (it.browseId == browseId && it.songs is UiState.Loading) {
                                it.copy(songs = UiState.Success(snap))
                            } else it
                        }
                    }
                    val songs = Downloads.getDownloadedSongs(context)
                    if (songs.isEmpty()) UiState.Error("No downloaded tracks")
                    else UiState.Success(songs)
                }
                browseId == CACHE_FOLDER_BROWSE_ID -> cachedSongsState()
                browseId == "local:all" -> {
                    val context = getApplication<Application>()
                    if (!LocalMediaRepository.hasStoragePermission(context)) {
                        UiState.Error(text(R.string.storage_required_read))
                    } else {
                        val songs = LocalMediaRepository.getLocalMusic(context)
                        if (songs.isEmpty()) UiState.Error(text(R.string.no_local_audio_found))
                        else UiState.Success(songs)
                    }
                }
                // Anything else under the local namespace — a playlist or
                // folder the store no longer holds, a download record that has
                // gone — is a local page with nothing behind it. It must never
                // reach the browse call: a `local:` id is not a YouTube id, and
                // handing it over is a request that can only fail, offline or
                // not, after the full network wait.
                isLocalId -> UiState.Error(text(R.string.no_tracks_here))
                resolved == BrowseType.ARTIST -> {
                    YtMusicRepository.artistPage(browseId).fold(
                        onSuccess = { page ->
                            sections = page.sections
                            artwork = page.thumbnailUrl
                            name = page.name
                            description = page.description
                            subscriberCountText = page.subscriberCountText
                            monthlyListenerCount = page.monthlyListenerCount
                            subscription = page.subscription
                            if (page.songs.isEmpty()) {
                                UiState.Error(text(R.string.no_tracks_here))
                            } else {
                                UiState.Success(page.songs.withArtwork(thumbnailUrl ?: artwork))
                            }
                        },
                        onFailure = { UiState.Error(it.friendly()) },
                    )
                }
                else -> {
                    // Liked paints from its persistent cache instantly — a
                    // 1,600-track walk costs a minute of continuations, the
                    // snapshot is free. The fetch below replaces it.
                    if (browseId == YtMusicRepository.LIKED_MUSIC) {
                        LikedCache.read(listenerKey())?.takeIf { it.isNotEmpty() }?.let { cached ->
                            val painted = cached.withLocalFiles()
                            _detailStack.value = _detailStack.value.map {
                                if (it.browseId == browseId && it.songs is UiState.Loading) {
                                    it.copy(songs = UiState.Success(painted))
                                } else it
                            }
                        }
                    }
                    YtMusicRepository.browseSongs(browseId).fold(
                        onSuccess = { page ->
                            // Free here — the page that returned these rows is
                            // the one thing that states who made the playlist,
                            // so its own menu never has to go and ask. Recorded
                            // even when the listing came back empty.
                            page.owned?.let { setPlaylistOwned(browseId, it) }
                            // Only for the caller that had nothing: a card's own
                            // title is what the user just tapped, and must not
                            // be swapped for the header's wording underneath them.
                            page.header?.let { header ->
                                if (title.isBlank()) name = header.title
                                // Album cards often only carry the artist, while
                                // the page header also carries the release year.
                                // Prefer that richer line so the year appears
                                // directly below the artist on the album page.
                                if (resolved == BrowseType.ALBUM && header.subtitle.isNotBlank()) {
                                    credit = header.subtitle
                                } else if (subtitle.isBlank()) {
                                    credit = header.subtitle
                                }
                                if (thumbnailUrl == null) artwork = header.thumbnailUrl
                            }
                            description = page.description
                            if (page.songs.isEmpty()) {
                                UiState.Error(text(R.string.no_tracks_here))
                            } else {
                                more = page.continuation
                                suggested = page.suggested.withArtwork(thumbnailUrl ?: artwork)
                                library = page.library
                                UiState.Success(page.songs.withArtwork(thumbnailUrl ?: artwork))
                            }
                        },
                        onFailure = { UiState.Error(it.friendly()) },
                    )
                }
            }
            // Update by id — the user may have pushed another page meanwhile.
            // A page showing its downloaded copy takes only a real listing: a
            // failed or empty fetch leaves the downloaded tracks up.
            _detailStack.value = _detailStack.value.map {
                // Once the Liked cache has painted, `it.songs` is already a
                // Success, so this test used to fail for every other field on
                // the page: the network result was computed and dropped, and
                // Liked permanently lost its header art, description, "saved to
                // library" state and subscriber count. Metadata is merged in
                // whatever state the rows are in; only the *rows* are withheld
                // from a page showing a downloaded copy it already has.
                if (it.browseId == browseId &&
                    (it.songs is UiState.Loading ||
                        onDevice.isNotEmpty() && state is UiState.Success ||
                        state !is UiState.Error)
                ) {
                    it.copy(
                        songs = state.withoutBlockedArtists(),
                        sections = sections.withoutBlockedArtists(),
                        thumbnailUrl = artwork ?: it.thumbnailUrl,
                        title = name ?: it.title,
                        subtitle = credit ?: it.subtitle,
                        suggestedSongs = suggested.withoutBlockedArtists(),
                        library = library,
                        description = description,
                        subscriberCountText = subscriberCountText,
                        monthlyListenerCount = monthlyListenerCount,
                        subscription = subscription,
                    )
                } else {
                    it
                }
            }
            // Only once the first page is on screen: [fillIn] appends to it,
            // and has nothing to append to before this.
            if (listenerKey() == openedFor) {
                more?.let { fillIn(browseId, opened, it, thumbnailUrl ?: artwork, openedFor, credentials) }
            }
        }
    }

    /**
     * A Spotify playlist opened as an ordinary playlist page.
     *
     * Spotify's rows go up as soon as they are read, each marked as still
     * waiting on its YouTube Music version (see [isMatchPending]); the matches
     * then arrive in order and swap the rows in place, so the page is usable
     * before the last song has been found.
     */
    private fun openSpotifyPage(browseId: String, title: String, subtitle: String, thumbnailUrl: String?) {
        _detailStack.value += DetailPage(
            browseId = browseId,
            title = title,
            subtitle = subtitle,
            thumbnailUrl = thumbnailUrl,
            songs = UiState.Loading,
            type = BrowseType.PLAYLIST,
            library = savedReleaseState(browseId, BrowseType.PLAYLIST),
        )
        // The page's own job, kept so that Play can wait for it. A Spotify
        // page is read in two stages — the tracks arrive, then each one is
        // matched to something this app can play — and Play pressed between
        // the two stages used to queue only the rows that had already
        // matched: eight songs of a daily mix, and nothing after them.
        val job = viewModelScope.launch {
            val playlistId = browseId.removePrefix(SPOTIFY_PAGE_PREFIX)
            fun setSongs(songs: UiState<List<Song>>) {
                _detailStack.value = _detailStack.value.map {
                    if (it.browseId == browseId) it.copy(songs = songs) else it
                }
            }
            // The list only had a thumbnail; the full-size cover replaces it
            // once this page has asked for it.
            launch {
                val cover = runCatching { SpotifyLibrary.cover(playlistId) }.getOrNull() ?: return@launch
                _detailStack.value = _detailStack.value.map {
                    if (it.browseId == browseId) it.copy(thumbnailUrl = cover) else it
                }
            }
            val tracks = runCatching {
                SpotifyLibrary.tracks(playlistId) { soFar ->
                    setSongs(UiState.Success(soFar.map { it.asPendingSong() }))
                }
            }.getOrElse {
                setSongs(UiState.Error(it.message ?: text(R.string.failed)))
                return@launch
            }
            if (tracks.isEmpty()) {
                setSongs(UiState.Error(text(R.string.spotify_empty_tracks)))
                return@launch
            }
            matchSpotifyTracks(browseId, tracks, ::setSongs)
        }
        spotifyPageJobs[browseId] = job
    }

    /**
     * The songs of a Spotify page that this app can actually play.
     *
     * The rows that have been matched keep the id they were matched to. The
     * rows that have not are left out: they carry no playable id of their
     * own, and a queue that holds them is a queue that stops early.
     *
     * The page's own matching job is *not* waited for. It used to be, and a
     * Play pressed in the middle of it sat silent for as long as the matcher
     * took — half a minute on a slow connection — before the first song
     * started. A row that has not been matched yet is queued as its own
     * Spotify catalogue entry instead, and the player resolves it by name
     * when it plays.
     */
    fun resolvedSpotifySongs(browseId: String): List<Song> {
        val list = (_detailStack.value.firstOrNull { it.browseId == browseId }?.songs as? UiState.Success<List<Song>>)
            ?.data.orEmpty()
        return list.filterNot { it.isUnresolvedSpotify }
    }

    private fun SpotifyTrack.asPendingSong() = Song(
        videoId = SPOTIFY_PENDING_PREFIX + id,
        title = title,
        artist = artist,
        thumbnailUrl = imageUrl,
        durationText = durationMs.takeIf { it > 0 }?.let { ms ->
            "%d:%02d".format(ms / 60000, ms / 1000 % 60)
        },
        albumName = album,
    )

    /**
     * An album, an artist or a category from Spotify's home.
     *
     * The page is pushed with what the card already knew — its title, its
     * picture — and fills in when Spotify answers: its own name, its own
     * cover, its tracks and its shelves.
     *
     * The tracks are matched to what this app can play the same way a
     * playlist's are: the rows go up as soon as they are read, marked as
     * still waiting for their YouTube Music version, and the matches swap in
     * as they arrive. A page of forty tracks that takes a minute to match is
     * a page that can be played from while it finishes.
     */
    /**
     * An Apple album or playlist card: push the page, then fill it in.
     *
     * The same shape as the Spotify path — a card that opens nothing is a dead
     * end, so a pushed page loads its own tracks and reports a page it could
     * not read rather than sitting on a spinner.
     */
    private fun openApplePage(
        browseId: String,
        title: String,
        subtitle: String,
        thumbnailUrl: String?,
    ) {
        val pageType = when {
            browseId.startsWith(AppleMusicSearch.ALBUM_PREFIX) ||
                browseId.startsWith(AppleMusicLibrary.ALBUM_PREFIX) -> BrowseType.ALBUM
            else -> BrowseType.PLAYLIST
        }
        _detailStack.value += DetailPage(
            browseId = browseId,
            title = title,
            subtitle = subtitle,
            thumbnailUrl = thumbnailUrl,
            songs = UiState.Loading,
            type = pageType,
            // Every catalogue gets the same control: a release is saved by
            // its own store rather than by downloading it, and the + is drawn
            // from the same [DetailPage.library] state YouTube's pages use.
            library = savedReleaseState(browseId, pageType),
        )
        viewModelScope.launch {
            val page = runCatching {
                if (AppleMusicLibrary.isLibraryId(browseId)) {
                    AppleMusicLibrary.detail(browseId, title, subtitle, thumbnailUrl)
                } else {
                    AppleMusicCatalog.detail(browseId, title, subtitle, thumbnailUrl)
                }
            }.getOrNull()
            _detailStack.value = _detailStack.value.map { current ->
                if (current.browseId != browseId) return@map current
                current.copy(
                    title = page?.title ?: current.title,
                    subtitle = page?.subtitle ?: current.subtitle,
                    thumbnailUrl = page?.thumbnailUrl ?: current.thumbnailUrl,
                    songs = page?.songs ?: UiState.Error("Apple Music page unavailable"),
                    type = page?.type ?: current.type,
                    library = savedReleaseState(browseId, page?.type ?: current.type),
                )
            }
        }
    }

    /**
     * An Apple artist card: push the page, then fill in their shelves and top
     * songs.
     *
     * The same shape as the release path. The page's own name and picture
     * replace the card's, its discography and related-artist shelves become
     * [DetailPage.sections], and its top songs are the track list.
     */
    private fun openAppleArtist(
        browseId: String,
        title: String,
        subtitle: String,
        thumbnailUrl: String?,
    ) {
        _detailStack.value += DetailPage(
            browseId = browseId,
            title = title,
            subtitle = subtitle,
            thumbnailUrl = thumbnailUrl,
            songs = UiState.Loading,
            type = BrowseType.ARTIST,
        )
        viewModelScope.launch {
            val page = runCatching {
                AppleMusicArtist.page(browseId.removePrefix(AppleMusicSearch.ARTIST_PREFIX))
            }.getOrNull()
            _detailStack.value = _detailStack.value.map { current ->
                if (current.browseId != browseId) return@map current
                current.copy(
                    title = page?.name ?: current.title,
                    thumbnailUrl = page?.artwork ?: current.thumbnailUrl,
                    songs = if (page != null) {
                        UiState.Success(page.topSongs)
                    } else {
                        UiState.Error("Apple Music artist unavailable")
                    },
                    sections = page?.shelves.orEmpty(),
                )
            }
        }
    }

    private fun openSpotifyCollection(
        browseId: String,
        title: String,
        subtitle: String,
        thumbnailUrl: String?,
    ) {
        val artist = browseId.startsWith(SPOTIFY_ARTIST_PREFIX)
        val album = browseId.startsWith(SPOTIFY_ALBUM_PREFIX)
        val playlist = browseId.startsWith(SPOTIFY_PAGE_PREFIX)
        val pageType = when {
            artist -> BrowseType.ARTIST
            album -> BrowseType.ALBUM
            playlist -> BrowseType.PLAYLIST
            else -> BrowseType.OTHER
        }
        _detailStack.value += DetailPage(
            browseId = browseId,
            title = title,
            subtitle = subtitle,
            thumbnailUrl = thumbnailUrl,
            songs = UiState.Loading,
            type = pageType,
            library = savedReleaseState(browseId, pageType),
        )
        viewModelScope.launch {
            fun setSongs(songs: UiState<List<Song>>) {
                _detailStack.value = _detailStack.value.map {
                    if (it.browseId == browseId) it.copy(songs = songs) else it
                }
            }
            fun fillIn(page: SpotifyPages.Page) {
                _detailStack.value = _detailStack.value.map {
                    if (it.browseId != browseId) return@map it
                    it.copy(
                        title = page.title.ifBlank { it.title },
                        subtitle = page.subtitle.ifBlank { it.subtitle },
                        thumbnailUrl = page.imageUrl ?: it.thumbnailUrl,
                        sections = page.shelves,
                    )
                }
            }
            val page = runCatching {
                when {
                    artist -> SpotifyPages.artist(browseId.removePrefix(SPOTIFY_ARTIST_PREFIX))
                    album -> SpotifyPages.album(browseId.removePrefix(SPOTIFY_ALBUM_PREFIX))
                    else -> SpotifyPages.category(browseId.removePrefix(SPOTIFY_CATEGORY_PREFIX))
                }
            }.getOrElse { error ->
                // A category has no tracks of its own — it is shelves of
                // playlists and albums — so an empty track list is not a
                // failure there. It is only a failure when the page has
                // nothing at all.
                setSongs(UiState.Error(error.message ?: text(R.string.failed)))
                return@launch
            }
            fillIn(page)
            if (page.tracks.isEmpty()) {
                // Nothing to match, but the shelves are still the page.
                setSongs(UiState.Success(emptyList()))
                return@launch
            }
            matchSpotifyTracks(browseId, page.tracks, ::setSongs)
        }
    }

    /**
     * The tracks of a Spotify page, matched to what this app will play.
     *
     * Shared by the playlist page and the collection pages, because the
     * matching is the same: a row goes up as soon as the track is read, each
     * marked as still waiting for its YouTube Music version, and the matches
     * swap in as they arrive — so the page can be played from before the last
     * song has been found.
     */
    private suspend fun matchSpotifyTracks(
        browseId: String,
        tracks: List<SpotifyTrack>,
        setSongs: (UiState<List<Song>>) -> Unit,
    ) {
        // Rows matched earlier this session go up matched, in the same publish
        // as the rest, and are never searched again. A reopened playlist used
        // to search every row again, and swap each one in one publish at a time.
        val remembered = tracks.map { track ->
            SpotifyImporter.cachedMatch(track)?.let { it.copy(thumbnailUrl = it.thumbnailUrl ?: track.imageUrl) }
        }
        setSongs(UiState.Success(tracks.mapIndexed { index, track -> remembered[index] ?: track.asPendingSong() }))
        val gate = Semaphore(SPOTIFY_MATCH_PARALLELISM)
        coroutineScope {
            tracks.forEachIndexed { index, track ->
                if (remembered[index] != null) return@forEachIndexed
                launch {
                    gate.withPermit {
                        // The page may have been closed while the search was
                        // running; the match is then thrown away rather than
                        // pushed onto a page that is no longer there.
                        if (_detailStack.value.none { it.browseId == browseId }) return@withPermit
                        val match = runCatching { SpotifyImporter.matchTrack(track) }.getOrNull()
                        // A track no source could be matched to is still a row
                        // of Spotify's catalogue, and it is still playable: the
                        // player asks the enabled sources for the recording by
                        // name when the row is reached (see the `spotify:`
                        // resolver in [com.music.bitchord.playback.PlaybackService]).
                        //
                        // It used to be written as a missing row instead, and
                        // that was the greyed-out, unclickable row the
                        // listener saw: a playlist whose tracks the matcher
                        // had not found was a playlist that could not be
                        // played, when the only thing that had failed was a
                        // lookup done before the row was ever pressed.
                        val found = match?.copy(thumbnailUrl = match.thumbnailUrl ?: track.imageUrl)
                            ?: SpotifyHomeSource.songFor(track)
                        _detailStack.value = _detailStack.value.map { page ->
                            val list = (page.songs as? UiState.Success<List<Song>>)?.data
                            if (page.browseId == browseId && list != null && index < list.size) {
                                page.copy(songs = UiState.Success(list.toMutableList().also { it[index] = found }))
                            } else page
                        }
                    }
                }
            }
        }
    }

    fun reloadLocalDetail(browseId: String) {
        viewModelScope.launch {
            coroutineContext[Job]?.let { detailLoadJobs.put("reload:$browseId", it)?.cancel() }
            val context = getApplication<Application>()
            // The record is what a downloaded page is read from; a reload that
            // ran before the index was on disk would replace rows that are
            // there with "nothing downloaded". Bounded, like the open.
            withTimeoutOrNull(INDEX_READY_WAIT_MS) { Downloads.awaitIndexReady() }
            val localPlaylist = com.music.bitchord.data.spotify.LocalPlaylistStore.getPlaylist(browseId)
            val remote = remoteLibrary(browseId)
            val state: UiState<List<Song>> = when {
                localPlaylist != null -> {
                    if (localPlaylist.songs.isEmpty()) {
                        UiState.Error(
                            text(
                                if (localPlaylist.isFolder) R.string.folder_empty else R.string.spotify_import_empty_playlist,
                            ),
                        )
                    } else {
                        UiState.Success(localPlaylist.songs)
                    }
                }
                remote != null -> remoteSongsState(remote)
                Downloads.recordIdOf(browseId) != null -> {
                    val songs = downloadedPlaylist(browseId)
                    if (songs.isEmpty()) UiState.Error(text(R.string.downloaded_playlist_empty))
                    else UiState.Success(songs)
                }
                browseId == "local:downloads" -> {
                    Downloads.snapshotSongs().takeIf { it.isNotEmpty() }?.let { snap ->
                        _detailStack.value = _detailStack.value.map {
                            if (it.browseId == browseId) it.copy(songs = UiState.Success(snap)) else it
                        }
                    }
                    val songs = Downloads.getDownloadedSongs(context)
                    if (songs.isEmpty()) UiState.Error("No downloaded tracks")
                    else UiState.Success(songs)
                }
                browseId == CACHE_FOLDER_BROWSE_ID -> cachedSongsState()
                browseId == "local:all" -> {
                    if (!LocalMediaRepository.hasStoragePermission(context)) {
                        UiState.Error(text(R.string.storage_required_read))
                    } else {
                        val songs = LocalMediaRepository.getLocalMusic(context)
                        if (songs.isEmpty()) UiState.Error(text(R.string.no_local_audio_found))
                        else UiState.Success(songs)
                    }
                }
                else -> return@launch
            }
            _detailStack.value = _detailStack.value.map {
                if (it.browseId == browseId) {
                    it.copy(songs = state)
                } else it
            }
        }
    }

    /**
     * The tracks of the downloaded playlist [browseId] names that are still on
     * disk, in the order the playlist had.
     *
     * The download record already names those files, so opening this page must
     * not scan every unrelated download first. [Downloads.getCollectionSongs]
     * verifies only this collection and still collapses aliases that point to
     * the same saved file.
     *
     * Empty is the honest answer for a record whose files have all been deleted
     * from under it, and callers turn that into an empty-state message rather than
     * into a blank page.
     */
    private suspend fun downloadedPlaylist(browseId: String): List<Song> {
        val id = Downloads.recordIdOf(browseId) ?: return emptyList()
        return Downloads.getCollectionSongs(getApplication(), id)
    }

    /**
     * The downloaded copy of the release YouTube calls [browseId], if there
     * is one. A playlist is filed under whichever id it was downloaded from,
     * which may or may not carry the `VL` its page id does.
     */
    /**
     * Stamp each row with the file it can play, from the download index.
     *
     * One map read per row — no `openFileDescriptor`, no directory walk, no
     * network — so a cached list knows what is on the disk before the first
     * request has even been sent. Rows cached before this existed get their
     * file here too, which is why the codec change is a nicety and not a
     * migration: without it a liked-and-downloaded song still played as a
     * stream out of the cache.
     */
    private fun List<Song>.withLocalFiles(): List<Song> {
        val saved = Downloads.saved.value
        val formats = Downloads.savedMetadata
        if (saved.isEmpty()) return this
        return map { song ->
            val uri = song.localUri ?: saved[song.videoId] ?: return@map song
            song.copy(
                localUri = uri,
                downloadFormat = song.downloadFormat ?: formats[song.videoId]?.downloadFormat,
            )
        }
    }

    /**
     * The download record [browseId] names, or null when it names none.
     *
     * Two id shapes reach a downloaded release. One is its YouTube id — the
     * Playlists shelf, a search hit, `VL<id>`. The other is the page id the On
     * Device shelf builds, [Downloads.pageIdFor] `local:playlist:<record>`,
     * which shares the namespace the listener's own playlists use. Both have
     * to resolve here or the zero-I/O snapshot below is skipped for one of
     * them — which is exactly the minute-long open.
     */
    private fun downloadedRecordKey(browseId: String): String? {
        val bare = (Downloads.recordIdOf(browseId) ?: browseId.removePrefix("local:playlist:"))
            .removePrefix("VL")
        return Downloads.collections.value.keys.firstOrNull { it.removePrefix("VL") == bare }
    }

    /**
     * The collection's own rows, in saved order — no disk I/O.
     *
     * The entire point: the verified listing opens a file descriptor per track,
     * and it used to be awaited *before* the page painted anything, so a
     * downloaded playlist showed a spinner for as long as the verification
     * took. Paint these rows, then let the verified pass replace them and drop
     * anything that is no longer there.
     */
    private fun snapshotOf(browseId: String): List<Song> {
        val id = downloadedRecordKey(browseId) ?: return emptyList()
        return Downloads.snapshotCollectionSongs(id)
    }

    /**
     * The Cached songs folder: the YouTube and JioSaavn tracks the song cache
     * is holding, most recently played first. See [AudioCache.cachedSongs].
     */
    private suspend fun cachedSongsState(): UiState<List<Song>> {
        val songs = AudioCache.cachedSongs().map { it.song }
        return if (songs.isEmpty()) UiState.Error(text(R.string.cached_songs_empty)) else UiState.Success(songs)
    }

    /**
     * Follows a detail page's continuations in the background, appending each
     * page to what is already being read.
     *
     * A playlist of a few hundred tracks is several round trips, and taking
     * them before showing anything meant a spinner for all of them. Growing
     * the list underneath the reader is also what makes it safe to keep
     * following continuations however deep the playlist runs — nobody is
     * waiting on the last one — so a playlist past YouTube's ~1000-track,
     * ten-page shelf still loads to the end instead of stopping there.
     *
     * Stops the moment the page leaves the stack: there is no one to append
     * for. A page that adds nothing new (below) is the other exit, for a feed
     * that loops back on itself instead of running dry.
     *
     * The next page is asked for as soon as this one's token is read, not
     * after Main has merged and published it — see [followContinuations]. The
     * chain is still one request at a time; only the gaps are gone.
     *
     * An endless mix — a Super Mix, an artist radio — has no last page, so
     * following its continuation here would fetch one page after another for
     * as long as the app is alive. Its next page is kept on the page instead
     * and asked for as the listener scrolls to the end of the list — see
     * [loadMoreDetail].
     */
    private fun fillIn(
        browseId: String,
        opened: Long,
        token: String,
        artworkFallback: String?,
        listener: String?,
        credentials: Long,
    ) {
        val endless = browseId.isEndlessMix()
        // Every id the chain has produced so far, first page included, for the
        // loop guard below. Only the request side touches it, one page at a time.
        // Real tracks and suggestions apart, as the publish below keeps them:
        // a real track that first showed up as a suggestion is still new.
        val seen = HashSet<String>()
        val seenSuggested = HashSet<String>()
        _detailStack.value.firstOrNull { it.opening == opened }?.let { page ->
            (page.songs as? UiState.Success)?.data?.mapTo(seen) { it.videoId }
            page.suggestedSongs.mapTo(seenSuggested) { it.videoId }
        }
        // The page stays on the stack across a profile or account switch, so a
        // walk (and its retries) still running then must neither ask for the
        // new listener nor publish into its page or Liked Music cache. The
        // credentials too: validating another account swaps them before the
        // listener key moves. And only into the page instance it was started
        // for: closed, or closed and opened again, ends it.
        fun stillOurs() = listenerKey() == listener &&
            Innertube.listenerGeneration == credentials &&
            isDetailOpen(browseId, opened)
        viewModelScope.launch {
            followContinuations(
                token = token,
                // One dropped request used to end the walk for good, leaving a
                // long playlist cut short on screen and in its menu.
                fetch = { next ->
                    retryingOrNull(FILL_IN_RETRIES_MS, stop = { !stillOurs() }) {
                        YtMusicRepository.moreSongs(next).getOrNull()
                    }?.takeIf { stillOurs() }
                },
                nextToken = { fetched ->
                    // A page with nothing new on it means the feed has looped
                    // back rather than run dry with a token still attached.
                    // An endless mix hands its next page to the screen instead
                    // (below), so it never asks for a second one here.
                    val fresh = fetched.songs.count { seen.add(it.videoId) } +
                        fetched.suggested.count { it.videoId !in seen && seenSuggested.add(it.videoId) }
                    fetched.continuation.takeIf { fresh > 0 && !endless }
                },
                // Publish and draw the first response before page two lands on
                // it. Only the publish waits: the request is already out, so
                // this no longer adds to the time the full list takes.
                holdFirstMillis = 150,
            ) { batch ->
                if (!stillOurs()) return@followContinuations false
                val stack = _detailStack.value
                // The entry this opening pushed, not the first with its id.
                val index = stack.indexOfFirst { it.opening == opened }
                if (index < 0) return@followContinuations false
                val current = stack[index]
                val existing = (current.songs as? UiState.Success)?.data ?: return@followContinuations false
                val known = existing.mapTo(HashSet()) { it.videoId }
                val knownSuggested = current.suggestedSongs.mapTo(HashSet()) { it.videoId }
                val added = ArrayList<Song>()
                val addedSuggested = ArrayList<Song>()
                var anyNew = false
                for (fetched in batch) {
                    val rawAdded = fetched.songs.filter { known.add(it.videoId) }
                    // Suggestions can arrive on a later page than the real
                    // tracks, once the playlist's own continuation runs dry —
                    // see parsePlaylistShelf — so they're tracked separately
                    // rather than folded into [known].
                    val rawSuggested = fetched.suggested
                        .filter { it.videoId !in known && knownSuggested.add(it.videoId) }
                    anyNew = anyNew || rawAdded.isNotEmpty() || rawSuggested.isNotEmpty()
                    added += rawAdded.withoutBlockedArtists().withArtwork(artworkFallback)
                    addedSuggested += rawSuggested.withoutBlockedArtists().withArtwork(artworkFallback)
                }
                if (browseId == YtMusicRepository.LIKED_MUSIC && added.isNotEmpty()) {
                    LikedCache.mergeBottom(listener, added)
                }
                if (anyNew) {
                    _detailStack.value = stack.toMutableList().also {
                        it[index] = current.copy(
                            songs = UiState.Success(existing + added),
                            suggestedSongs = current.suggestedSongs + addedSuggested,
                            // Hand the next page to the screen instead of taking
                            // it here: the mix grows when the listener reaches
                            // the end of the list, and not one request at a time
                            // in the dark. See [loadMoreDetail].
                            continuation = if (endless) batch.last().continuation else current.continuation,
                        )
                    }
                }
                true
            }
        }
    }

    /**
     * The next page of an endless mix, asked for as the listener reaches the
     * end of the list.
     *
     * A Super Mix is a playlist with no limit: it grows a page at a time as
     * long as the listener keeps scrolling, and stops the moment they stop.
     * That is the whole difference between it and an ordinary playlist, whose
     * pages are followed to the end in the background so the whole thing is
     * there to shuffle from.
     */
    fun loadMoreDetail(browseId: String) {
        val page = _detailStack.value.firstOrNull { it.browseId == browseId } ?: return
        val token = page.continuation ?: return
        if (page.loadingMore) return
        _detailStack.value = _detailStack.value.map {
            if (it.browseId == browseId) it.copy(loadingMore = true) else it
        }
        viewModelScope.launch {
            val fetched = YtMusicRepository.moreSongs(token).getOrNull()
            val stack = _detailStack.value
            val index = stack.indexOfFirst { it.browseId == browseId }
            if (index < 0 || fetched == null) {
                _detailStack.value = stack.map {
                    if (it.browseId == browseId) it.copy(loadingMore = false) else it
                }
                return@launch
            }
            val current = stack[index]
            val existing = (current.songs as? UiState.Success)?.data ?: emptyList()
            val known = existing.mapTo(HashSet()) { it.videoId }
            val added = fetched.songs
                .filter { known.add(it.videoId) }
                .withoutBlockedArtists()
                .withArtwork(current.thumbnailUrl)
            _detailStack.value = stack.toMutableList().also {
                it[index] = current.copy(
                    songs = UiState.Success(existing + added),
                    continuation = fetched.continuation,
                    loadingMore = false,
                )
            }
        }
    }

    /**
     * An album's track listing doesn't repeat the cover on every row — the
     * page carries it once — so rows arrive with no artwork and stay blank
     * through to the queue and the notification. Fall back to the page's.
     */
    private fun List<Song>.withArtwork(fallback: String?): List<Song> {
        if (fallback == null) return this
        return map { if (it.thumbnailUrl == null) it.copy(thumbnailUrl = fallback) else it }
    }

    /**
     * Home and Explore cards don't say what they point at, and an artist
     * fetched as an album only yields the five songs on its landing page.
     * YouTube's browse ids are prefixed by kind, so use that.
     *
     * Public because the long-press menus ask the same question of a card
     * before offering to queue what is behind it — an artist is not a running
     * order, so it gets no queue actions.
     */
    fun browseTypeOf(browseId: String, fallback: BrowseType = BrowseType.OTHER): BrowseType =
        Companion.browseTypeOf(browseId, fallback)

    /**
     * Every track behind an album or playlist, handed to [onResult] once it is
     * all in.
     *
     * What a long-press on a card is acting on. A card has nothing but a browse
     * id — its page was never opened, so there is no track list anywhere to
     * read — and "add this album to the queue" means the whole album, so this
     * follows continuations to the end rather than taking the first page.
     *
     * Runs in [viewModelScope], not the caller's: the sheet the tap came from
     * closes immediately, and a three-hundred-track playlist must not be
     * abandoned halfway because of it.
     */
    fun collectSongs(
        browseId: String,
        artworkFallback: String? = null,
        onResult: (Result<List<Song>>) -> Unit,
    ) {
        viewModelScope.launch {
            val context = getApplication<Application>()
            val remote = remoteLibrary(browseId)
            val result = when {
                remote != null -> runCatching {
                    remote.songs().ifEmpty { error(text(remote.emptyRes)) }
                }
                // One of the listener's own playlists or folders: the listing is
                // on this device, and there is nothing to fetch.
                com.music.bitchord.data.spotify.LocalPlaylistStore.getPlaylist(browseId) != null -> runCatching {
                    val local = com.music.bitchord.data.spotify.LocalPlaylistStore.getPlaylist(browseId)!!
                    local.songs.ifEmpty {
                        error(
                            text(
                                if (local.isFolder) R.string.folder_empty else R.string.spotify_import_empty_playlist,
                            ),
                        )
                    }
                }
                Downloads.recordIdOf(browseId) != null -> runCatching {
                    downloadedPlaylist(browseId).ifEmpty {
                        error(text(R.string.downloaded_playlist_empty))
                    }
                }
                browseId == "local:downloads" -> runCatching {
                    Downloads.getDownloadedSongs(context)
                        .ifEmpty { error("No downloaded tracks") }
                }
                browseId == CACHE_FOLDER_BROWSE_ID -> runCatching {
                    AudioCache.cachedSongs().map { it.song }
                        .ifEmpty { error(text(R.string.cached_songs_empty)) }
                }
                browseId == "local:all" -> runCatching {
                    if (!LocalMediaRepository.hasStoragePermission(context)) {
                        error(text(R.string.storage_required_read))
                    }
                    LocalMediaRepository.getLocalMusic(context)
                        .ifEmpty { error(text(R.string.no_local_audio_found)) }
                }
                else -> YtMusicRepository.allSongs(browseId)
            }
            onResult(result.map { it.withArtwork(artworkFallback) })
        }
    }

    /** Pops one page; returns false when there was nothing to pop. */
    fun closeDetail(): Boolean {
        val stack = _detailStack.value
        if (stack.isEmpty()) return false
        _detailStack.value = stack.dropLast(1)
        return true
    }

    /**
     * Loads the channel list, unless it is already in hand.
     *
     * @param force refetch even if it is — after a switch, since the list
     *   itself reports which channel is active.
     */
    fun loadChannels(force: Boolean = false) {
        if (!_signedIn.value) return
        if (_channelsLoading.value) return
        if (!force && _channels.value.isNotEmpty()) return
        viewModelScope.launch {
            _channelsLoading.value = true
            YtMusicRepository.accountChannels()
                .onSuccess {
                    _channels.value = it
                    persistDetectedProfiles(it)
                }
            _channelsLoading.value = false
        }
    }

    /**
     * Acts as [channel] from here on.
     *
     * Everything already on screen belongs to the channel being left — its
     * library, its hearts, its playlists — so the switch clears them and
     * refetches rather than letting the new identity's pages arrive one at a
     * time on top of the old one's.
     */
    fun selectChannel(channel: AccountChannel) {
        val accountId = _activeAccountId.value ?: return
        val profile = YouTubeProfile(
            profileId = profileId(channel.pageId, channel.dataSyncId, channel.name),
            name = channel.name, handle = channel.subtitle, avatar = channel.thumbnailUrl,
            pageId = channel.pageId, dataSyncId = channel.dataSyncId,
            isBrandAccount = channel.pageId != null,
        )
        selectProfile(accountId, profile.profileId, profile)
    }

    /**
     * A session lifted out of the in-app browser — a fresh sign-in, or the same
     * login now pointed at a different channel.
     *
     * One path for both because they differ in exactly one thing: whether the
     * cookie is new. What follows — adopt the identity the captured page
     * reported, remember it, and refetch everything that belongs to a listener
     * — is the same work either way.
     */
    fun onWebSession(
        session: CapturedSession,
        mode: WebSessionMode,
        onComplete: (Boolean) -> Unit = {},
    ) {
        if (!session.loggedIn) {
            onComplete(false)
            return
        }
        viewModelScope.launch {
            // Validate the exact cookie/profile pair before writing any of it.
            // The old implementation persisted first and unconditionally set
            // signedIn=true; a half-finished channel chooser therefore became
            // a durable broken "Personal" account.
            // Queued row ratings must not go out under the candidate: drop
            // them, and hold new ones off until validation is over.
            cancelRowRatings()
            credentialsInValidation.during {
                // Read inside the serialized transaction: a validation still
                // running ahead of this one may change who the listener is,
                // and restoring has to put back what was there when this one began.
                val oldAccountId = _activeAccountId.value
                val oldProfileId = _activeProfileId.value
                validateWebSession(session, mode, oldAccountId, oldProfileId, onComplete)
            }
        }
    }

    private suspend fun validateWebSession(
        session: CapturedSession,
        mode: WebSessionMode,
        oldAccountId: String?,
        oldProfileId: String?,
        onComplete: (Boolean) -> Unit,
    ) {
        run {
            Innertube.cookie = session.cookie
            Innertube.adoptSessionScope(
                pageId = session.pageId,
                dataSyncId = session.dataSyncId,
                authUser = session.authUser,
                visitorData = session.visitorData,
                clientVersion = session.clientVersion,
                loggedIn = true,
            )
            Innertube.selectChannel(session.pageId, session.dataSyncId, session.authUser)

            val account = withTimeoutOrNull(20_000L) {
                var result = YtMusicRepository.account()
                if (result.isFailure) {
                    delay(750L)
                    result = YtMusicRepository.account()
                }
                result.getOrNull()
            }
            if (account == null) {
                restoreActiveSession(oldAccountId, oldProfileId)
                onComplete(false)
                return@run
            }

            // A channel switch is another identity under the same Google
            // login, never a new Google account. For a fresh sign-in, matching
            // a non-empty email upgrades the existing entry instead of adding
            // a duplicate after cookies rotate.
            val accountId = when (mode) {
                WebSessionMode.SWITCH_CHANNEL -> oldAccountId
                WebSessionMode.SIGN_IN -> authStore.sessions.firstOrNull {
                    account.email.isNotBlank() && it.email.equals(account.email, ignoreCase = true)
                }?.accountId ?: sessionId(session.cookie, null)
            }
            if (accountId == null) {
                restoreActiveSession(oldAccountId, oldProfileId)
                onComplete(false)
                return@run
            }
            val previous = authStore.sessions.firstOrNull { it.accountId == accountId }
            val selectedProfileId = profileId(session.pageId, session.dataSyncId, account.name)
            val profile = YouTubeProfile(
                profileId = selectedProfileId,
                name = account.name,
                handle = account.email,
                avatar = account.thumbnailUrl,
                pageId = session.pageId,
                dataSyncId = session.dataSyncId,
                authUser = session.authUser,
                isBrandAccount = session.pageId != null,
            )
            val hasRealIdentity = profile.pageId != null || profile.dataSyncId != null
            val profiles = previous?.profiles.orEmpty().filterNot { known ->
                known.profileId == profile.profileId ||
                    (hasRealIdentity && known.profileId.startsWith("profile:"))
            } + profile
            val stored = GoogleAccountSession(
                accountId = accountId,
                cookie = session.cookie,
                name = account.name,
                email = account.email,
                profiles = profiles,
                activeProfileId = profile.profileId,
            )

            val wasSignedIn = _signedIn.value
            if (wasSignedIn) cacheCurrentListener()
            authStore.upsertSession(stored)
            authStore.cookie = session.cookie // legacy compatibility only
            _googleAccounts.value = authStore.sessions
            _activeAccountId.value = accountId
            _activeProfileId.value = profile.profileId
            _selectedChannelKey.value = profile.profileId
            _selectedChannelName.value = account.name
            _account.value = account
            _channels.value = emptyList()
            _signedIn.value = true

            // Every resolver verdict and personalised page belongs to the
            // identity that was active before validation succeeded.
            StreamResolver.onSessionChanged()
            if (wasSignedIn) clearListenerState()
            onSearchListenerChanged()
            reloadForAccount()
            loadChannels(force = true)
            onComplete(true)
        }
    }

    /** Put request signing back exactly as it was after a rejected candidate. */
    private fun restoreActiveSession(accountId: String?, selectedProfileId: String?) {
        val account = authStore.sessions.firstOrNull { it.accountId == accountId }
        val profile = account?.profiles?.firstOrNull { it.profileId == selectedProfileId }
        Innertube.cookie = account?.cookie
        Innertube.selectChannel(profile?.pageId, profile?.dataSyncId, profile?.authUser)
        // A Library search asked under the rejected candidate is its answer,
        // not the restored listener's.
        onSearchListenerChanged()
    }

    /** Selects an identity without ever allowing a response to replace it. */
    fun selectProfile(accountId: String, selectedProfileId: String, supplied: YouTubeProfile? = null) {
        val source = _googleAccounts.value.firstOrNull { it.accountId == accountId } ?: return
        val profile = supplied ?: source.profiles.firstOrNull { it.profileId == selectedProfileId } ?: return
        if (accountId == _activeAccountId.value && profile.profileId == _activeProfileId.value) return
        cacheCurrentListener()
        val updated = source.copy(
            profiles = (source.profiles.filterNot { it.profileId == profile.profileId } + profile),
            activeProfileId = profile.profileId,
        )
        authStore.upsertSession(updated)
        authStore.select(accountId, profile.profileId)
        _googleAccounts.value = authStore.sessions
        _activeAccountId.value = accountId
        _activeProfileId.value = profile.profileId
        authStore.cookie = updated.cookie
        Innertube.cookie = updated.cookie
        Innertube.selectChannel(profile.pageId, profile.dataSyncId, profile.authUser)
        _selectedChannelKey.value = profile.profileId
        _selectedChannelName.value = profile.name
        StreamResolver.onSessionChanged()
        clearListenerState(restoreCached = true)
        onSearchListenerChanged()
        reloadForAccount()
    }

    /** Returns false at an edge, allowing the avatar to play its elastic cue. */
    fun stepProfile(forward: Boolean): Boolean {
        val target = adjacentProfile(_googleAccounts.value, _activeAccountId.value, _activeProfileId.value, forward)
            ?: return false
        selectProfile(target.first, target.second)
        return true
    }

    fun removeAccount(accountId: String) {
        val fallback = authStore.removeAccount(accountId)
        _googleAccounts.value = authStore.sessions
        if (fallback == null) { signOut(); return }
        selectProfile(fallback.accountId, fallback.activeProfileId ?: fallback.profiles.firstOrNull()?.profileId ?: return)
    }

    private fun persistDetectedProfiles(channels: List<AccountChannel>) {
        val accountId = _activeAccountId.value ?: return
        val current = authStore.sessions.firstOrNull { it.accountId == accountId } ?: return
        val detected = channels.map { channel -> YouTubeProfile(
            profileId(channel.pageId, channel.dataSyncId, channel.name), channel.name, channel.subtitle,
            channel.thumbnailUrl, channel.pageId, channel.dataSyncId,
            isBrandAccount = channel.pageId != null,
        ) }
        // A profile captured before its channel existed carries a provisional,
        // name-hash id (see profileId()) rather than the pageId/dataSyncId Google
        // reports here once the channel is live. Once Google actually reports a
        // channel, that placeholder is stale — it would have been listed here
        // too if it still lacked real ids — and it's dropped rather than kept
        // alongside the identity it was standing in for. An empty response
        // (channel not created yet, or a transient miss) must never drop it.
        val stalePlaceholder = if (detected.isEmpty()) emptySet() else current.profiles
            .filter { it.profileId.startsWith("profile:") }
            .map { it.profileId }
            .toSet()
        // Keep the captured active identity if Google's endpoint temporarily
        // omits it; an empty/partial response must never erase a selection.
        val profiles = (current.profiles.filter { known ->
            known.profileId !in stalePlaceholder && detected.none { it.profileId == known.profileId }
        } + detected)
        val selected = when {
            current.activeProfileId != null && current.activeProfileId !in stalePlaceholder -> current.activeProfileId
            current.activeProfileId in stalePlaceholder -> detected.singleOrNull()?.profileId
            else -> null
        } ?: profiles.firstOrNull()?.profileId
        authStore.upsertSession(current.copy(profiles = profiles, activeProfileId = selected), activate = false)
        _googleAccounts.value = authStore.sessions
    }

    /**
     * Drops everything on screen that belongs to the identity being left.
     *
     * The hearts, the playlists and the library are all answers to "who is
     * asking", so keeping them across a switch shows the new channel the old
     * one's music until each page happens to be refetched.
     */
    private fun cacheCurrentListener() {
        val key = listenerKey() ?: return
        listenerCache[key] = ListenerSnapshot(
            _account.value, _library.value, _history.value, _playlists.value, _playlistOwned.value,
        )
    }

    private fun listenerKey(): String? = _activeAccountId.value?.let { accountId ->
        _activeProfileId.value?.let { profileId -> "$accountId:$profileId" }
    }

    private fun clearListenerState(restoreCached: Boolean = false) {
        _account.value = null
        likedSyncJob?.cancel()
        cancelRowRatings()
        LikeState.clear()
        _playlistsLoading.value = false
        _playlists.value = emptyList()
        _playlistOwned.value = emptyMap()
        ownershipInFlight.clear()
        _songMenu.value = null
        _library.value = UiState.Loading
        _history.value = UiState.Loading
        if (restoreCached) listenerCache[listenerKey()]?.let { cached ->
            _account.value = cached.account
            _library.value = cached.library
            _history.value = cached.history
            _playlists.value = cached.playlists
            _playlistOwned.value = cached.owned
        }
    }

    /**
     * Everything that is "the signed-in listener's", refetched.
     *
     * The scope comes first, and inside one coroutine rather than beside them:
     * which channel the session acts as decides what "the library" and "the
     * history" even refer to, so loading them first and scoping second shows
     * the listener the wrong account's music and then silently disagrees with
     * itself.
     */
    private fun reloadForAccount() {
        viewModelScope.launch {
            Innertube.ensureSessionScope()
            loadHome()
            loadLibrary()
            loadAccount()
            loadPlaylists()
        }
    }

    fun signOut() {
        // In a multi-account install, sign out removes only the current Google
        // session and restores another one. A legacy single-account install
        // retains the familiar full sign-out behaviour.
        val current = _activeAccountId.value
        if (current != null && authStore.sessions.size > 1) {
            removeAccount(current)
            return
        }
        authStore.signOut()
        Innertube.cookie = null
        // The mirror image: verdicts reached with a session in hand say nothing
        // about what an anonymous walk will be told, and the clients stood down
        // for refusing the session deserve a fresh hearing without it.
        StreamResolver.onSessionChanged()
        _signedIn.value = false
        _account.value = null
        Innertube.selectChannel(null, null)
        _channels.value = emptyList()
        _selectedChannelKey.value = null
        _selectedChannelName.value = null
        _googleAccounts.value = emptyList()
        _activeAccountId.value = null
        _activeProfileId.value = null
        _library.value = UiState.Loading
        // Ratings and playlists belong to the account that just left; keeping
        // them would show the next signed-in user someone else's hearts.
        likedSyncJob?.cancel()
        cancelRowRatings()
        LikeState.clear()
        _playlists.value = emptyList()
        _playlistOwned.value = emptyMap()
        ownershipInFlight.clear()
        _songMenu.value = null
        onSearchListenerChanged()
        loadHome()
    }

    // ---- Flow (Deezer-inspired endless personal mix) -------------------------

    /**
     * Flow unlock status, derived from favorites.
     * Unlocks at 16 fav tracks+artists total, or 10 artists alone.
     *
     * A signed-in Spotify session counts on its own: the listener has a whole
     * library over there and their Auris likes are often zero, which is what
     * put "Like 16 more songs" in front of somebody with thousands. The
     * session is the evidence, not the catalogue the listener browses — the
     * mix takes from both either way.
     */
    val flowStatus: StateFlow<FlowStatus> =
        combine(_library, likeStatuses, AppSettings.spotifySpdcToken) { library, likes, token ->
            val favTracks = likes.count { it.value == LikeStatus.LIKE }
            val shelves = (library as? UiState.Success)?.data?.shelves.orEmpty()
            val artists = shelves.firstOrNull { it.title.equals("Artists", true) }?.items?.size ?: 0
            val subs = shelves.firstOrNull { it.title.equals("Subscriptions", true) }?.items?.size ?: 0
            val favArtists = maxOf(artists, subs)
            val spotify = token.isNotBlank()
            FlowStatus(
                unlocked = spotify || FlowRules.isUnlocked(favTracks, favArtists),
                favTrackCount = favTracks,
                favArtistCount = favArtists,
            )
        }
            // Counts the whole like map; off Main for the same reason as [likeStatuses].
            .flowOn(Dispatchers.Default)
            .stateIn(viewModelScope, SharingStarted.Eagerly, FlowStatus(false, 0, 0))

    private val _flowQueue = MutableStateFlow<UiState<List<Song>>>(UiState.Success(emptyList()))
    val flowQueue: StateFlow<UiState<List<Song>>> = _flowQueue.asStateFlow()

    // Yesterday's mix, restored: Flow opens resumed, never re-rolled, until
    // the snapshot is a day old — at which point the next use rebuilds.
    // One mix stays for the day and refreshes itself every hour (see
    // [maybeAutoRefreshFlow]); a restart resumes it, never deletes it.
    /**
     * Rebuilds the mix when it is older than an hour, silently: no Loading
     * flash, no frozen-saved-list touched, failure keeps the current mix and
     * retries next hour. The player holds its own queue, so swapping this
     * list never interrupts what is playing.
     */
    /**
     * [snapshotAgeMs] is the stored mix's age when the caller has already read
     * it — the launch restore does, on IO, so the check does not decode the
     * snapshot a second time on the main thread. Null means read it here.
     */
    private fun maybeAutoRefreshFlow(snapshotAgeMs: Long? = null) {
        if (flowAutoRefreshing || _flowSaved.value) return
        if ((_flowQueue.value as? UiState.Success)?.data.isNullOrEmpty()) return
        val age = snapshotAgeMs ?: FlowStore.snapshotAgeMs() ?: return
        if (age < FlowStore.FLOW_AUTO_REFRESH_MS) return
        flowAutoRefreshing = true
        viewModelScope.launch {
            runCatching { buildFlowQueue() }.fold(
                onSuccess = {
                    _flowQueue.value = UiState.Success(it)
                    FlowStore.saveSnapshot(it)
                },
                onFailure = { /* keep current mix; next hour retries */ },
            )
            flowAutoRefreshing = false
        }
    }

    private val _flowLoading = MutableStateFlow(false)
    val flowLoading: StateFlow<Boolean> = _flowLoading.asStateFlow()

    fun setFlowMood(mood: FlowMood) = FlowStore.setMood(mood)
    fun setFlowDiscovery(value: Float) = FlowStore.setDiscovery(value)
    fun setFlowMemory(value: Float) = FlowStore.setMemory(value)
    fun toggleFlowGenre(genre: String, enabled: Boolean) = FlowStore.toggleGenre(genre, enabled)
    fun setFlowExcludedGenres(genres: Set<String>) = FlowStore.setExcludedGenres(genres)

    /** Commits a batched tuner edit (mood + sliders + genres) and rebuilds once. */
    fun applyFlowConfig(
        mood: FlowMood,
        discovery: Float,
        memory: Float,
        excludedGenres: Set<String>,
        similarLiked: Boolean = FlowStore.tuner.value.similarLiked,
    ) {
        FlowStore.setMood(mood)
        FlowStore.setDiscovery(discovery)
        FlowStore.setMemory(memory)
        FlowStore.setExcludedGenres(excludedGenres)
        FlowStore.setSimilarLiked(similarLiked)
        refreshFlow()
    }
    fun banFromFlow(videoId: String) = FlowStore.ban(videoId)
    fun unbanFromFlow(videoId: String) = FlowStore.unban(videoId)

    /** Skip signal for Flow training: quick skip counts, full listen forgives. */
    fun recordFlowSkip(videoId: String, playedMs: Long, durationMs: Long) {
        if (videoId.isBlank()) return
        val quickSkip = playedMs < 30_000 || (durationMs > 0 && playedMs < durationMs * 0.4)
        if (quickSkip) FlowStore.recordSkip(videoId) else FlowStore.recordFullListen(videoId)
    }

    fun flowGenreOf(artist: String): List<String> = emptyList()

    /**
     * Build the Flow opening queue from library + history + recommendations.
     * Returns tagged Flow tracks ready for playSongs().
     *
     * One algorithm, whichever catalogue the listener browses: Auris's own
     * mix, expanded through YouTube Music's radio. What Spotify contributes is
     * *material* — what the listener plays there — and not a second algorithm
     * with its own idea of what a mix is.
     */
    suspend fun buildFlowQueue(limit: Int = FlowEngine.INITIAL_TRACKS): List<Song> {
        val lib = (_library.value as? UiState.Success)?.data
        val favorites = (lib?.likedSongs.orEmpty() + lib?.librarySongs.orEmpty())
            .withoutBlockedArtists()
        val history = ((_history.value as? UiState.Success)?.data
            ?: YtMusicRepository.history().getOrNull().orEmpty())
            .withoutBlockedArtists()
        val exclude = (favorites.map { it.videoId } + history.map { it.videoId }).toSet()
        val quickPicks = YtMusicRepository.quickPicks(exclude).getOrNull().orEmpty()
            .withoutBlockedArtists()
        // A mood is played from the Radio tab's own collections: the station
        // behind the mood is a wall of playlists, and their entries are the
        // songs the mood is made of. The unfiltered mix has no station and
        // asks for none.
        val moodPool = fetchFlowMoodPool(FlowStore.config.mood)
        // What the listener is playing elsewhere: their Spotify top tracks and
        // what they played there lately, matched to something playable.
        //
        // Their *likes* are not read here. The mix asks the catalogue for songs
        // like the ones they liked only when they say so, and a shelf of liked
        // songs read on its own puts their likes back into every mix whether
        // they asked for them or not.
        val listens = spotifyListens()
        return flowQueueFrom(
            FlowEngine.SeedPool(favorites, history, quickPicks, moodPool, listens),
            limit,
        )
    }

    /**
     * The listener's Spotify listening, as playable tracks.
     *
     * Their top tracks and what they played lately — what they listen to
     * rather than what they saved. Read once per mix, matched through the
     * usual matcher, and bounded so a mix never waits on a whole library.
     *
     * Empty when there is no Spotify session: there is nobody's listening to
     * read, and a mix built out of the public catalogue's playlists is not
     * the listener's listening.
     */
    private suspend fun spotifyListens(): List<Song> =
        runCatching { SpotifyHomeSource.listens() }
            .getOrDefault(emptyList())
            .withoutBlockedArtists()

    /**
     * One Flow mix from a seed pool.
     *
     * Everything after the seeds — the engine settings, the like and ban
     * evidence, the blocked-artist pass, the de-duplication — is one code
     * path, and the mix is expanded through YouTube Music's radio whatever the
     * catalogue the listener browses. The extra tracks asked for past [limit]
     * cover what the blocked-artist pass removes, which is why the buffer
     * only exists when there is something to remove.
     */
    private suspend fun flowQueueFrom(
        seeds: FlowEngine.SeedPool,
        limit: Int,
    ): List<Song> {
        val buffer = if (AppSettings.blockedArtists.value.isEmpty()) 0 else 12
        return FlowEngine.buildInitialQueue(
            seeds = seeds,
            likeStatuses = likeStatuses.value,
            bannedIds = FlowStore.bannedIds.value,
            skipCounts = FlowStore.skipCounts.value,
            config = FlowStore.config,
            limit = limit + buffer,
            genreOf = ::flowGenreOf,
        ).withoutBlockedArtists().distinctBy { it.videoId }.take(limit)
    }

    /**
     * The songs behind the Radio tab's station for [mood].
     *
     * The Radio tab's stations are the app's own mood and genre grid: a
     * station opens a wall of playlists, and each playlist is a collection of
     * songs. The link between the two is the station's name, and YouTube
     * Music calls some of the moods something else — the station behind
     * "Love" is "Romance" — so every name a mood answers to is tried.
     *
     * Bounded on purpose: the station's own playlists are enough for a mix,
     * and a wall of them is a lot of requests to make before the first
     * track plays.
     */
    private suspend fun fetchFlowMoodPool(mood: FlowMood): List<Song> {
        if (mood == FlowMood.FLOW) return emptyList()
        val wanted = mood.stationNames.map { it.lowercase() }.toSet()
        val stations = YtMusicRepository.moodAndGenres().getOrNull().orEmpty()
            .flatMap { it.items }
            .filter { it.title.lowercase() in wanted }
        if (stations.isEmpty()) return emptyList()
        val songs = LinkedHashMap<String, Song>()
        for (station in stations) {
            val shelves = YtMusicRepository.moodGenreShelves(station.browseId, station.params)
                .getOrNull().orEmpty()
            val playlists = shelves.flatMap { it.items }
                .mapNotNull { it.browseId }
                .distinct()
                .take(FLOW_MOOD_PLAYLISTS)
            for (playlist in playlists) {
                val entries = YtMusicRepository.browseSongsPaged(playlist).getOrNull().orEmpty()
                entries.take(FLOW_MOOD_PLAYLIST_SONGS).forEach { song ->
                    songs.putIfAbsent(song.videoId, song)
                }
                if (songs.size >= FLOW_MOOD_POOL_SIZE) break
            }
            if (songs.size >= FLOW_MOOD_POOL_SIZE) break
        }
        return songs.values.toList()
    }

    fun refreshFlow(limit: Int = FlowEngine.INITIAL_TRACKS) {
        if (_flowLoading.value) return
        viewModelScope.launch {
            _flowLoading.value = true
            _flowQueue.value = UiState.Loading
            runCatching { buildFlowQueue(limit) }.fold(
                onSuccess = {
                    _flowQueue.value = UiState.Success(it)
                    FlowStore.saveSnapshot(it)
                },
                onFailure = { _flowQueue.value = UiState.Error(it.friendly()) },
            )
            _flowLoading.value = false
        }
    }

    // ---- Flow temporary playlist (grows unless saved) -----------------------

    /** True once the current Flow temp playlist has been saved. Reset on each new session. */
    private val _flowSaved = MutableStateFlow(false)
    val flowSaved: StateFlow<Boolean> = _flowSaved.asStateFlow()

    private val _flowSaveNotice = MutableStateFlow<String?>(null)
    val flowSaveNotice: StateFlow<String?> = _flowSaveNotice.asStateFlow()
    fun consumeFlowSaveNotice() { _flowSaveNotice.value = null }

    private var flowAutoRefreshing = false

    /**
     * The launch restore of the saved mix, which [ensureFlowTracks] waits for
     * so a play in the moment after launch resumes that mix rather than
     * building a new one over it. Declared before the init that sets it.
     */
    private var flowRestore: Job? = null

    // Yesterday's mix, restored: Flow opens resumed, never re-rolled, until
    // the snapshot is a day old — at which point the next use rebuilds.
    // One mix stays for the day and refreshes itself every hour (see
    // [maybeAutoRefreshFlow]); a restart resumes it, never deletes it.
    //
    // Placed after every Flow val on purpose: init blocks run in textual
    // order, and this one reads _flowQueue/_flowSaved, which must exist.
    init {
        flowRestore = viewModelScope.launch {
            // Decoded on IO: the snapshot is a JSON list of every song in the
            // mix, and this init runs inside the app's first composition, so
            // on the main thread it was a parse ahead of the first frame for a
            // page that is not on screen at launch.
            // The age comes back with it, for the refresh check below.
            val snapshot = withContext(Dispatchers.IO) {
                FlowStore.readSnapshot()?.let { (songs, builtAt) ->
                    val age = System.currentTimeMillis() - builtAt
                    val visible = if (age < FlowStore.FLOW_TTL_MS) {
                        songs.withoutBlockedArtists().takeIf { it.isNotEmpty() }
                    } else {
                        null
                    }
                    visible to age
                }
            }
            val (restored, age) = snapshot ?: return@launch
            // Only into the empty mix the view model starts with: a mix built
            // in the moment before this landed is newer than the snapshot.
            val applied = restored != null &&
                _flowQueue.compareAndSet(UiState.Success(emptyList()), UiState.Success(restored))
            // The snapshot's age only describes the mix on screen if the
            // snapshot is what's on screen. Otherwise the hourly check reads
            // the age of whatever was saved since.
            if (applied) maybeAutoRefreshFlow(snapshotAgeMs = age) else maybeAutoRefreshFlow()
        }
        viewModelScope.launch {
            while (true) {
                delay(FlowStore.FLOW_AUTO_REFRESH_MS)
                // Rebuilding Flow is a network job. The mix is not on screen
                // (and usually not even playing) when the app is backgrounded,
                // so it can wait for the next launch rather than waking for it.
                if (AndroidPresence.isForeground) maybeAutoRefreshFlow()
            }
        }
    }

    /**
     * The session's mix, building it only once. The screen and the player
     * both read this same list — building twice (once to show, once to
     * play) is how two different "flows" used to disagree with each other.
     * BACK never rebuilds: reopening resumes this list until New mix.
     */
    suspend fun ensureFlowTracks(limit: Int = FlowEngine.INITIAL_TRACKS): List<Song> {
        flowRestore?.join()
        ((_flowQueue.value as? UiState.Success)?.data?.takeIf { it.isNotEmpty() })?.let { return it }
        val built = buildFlowQueue(limit)
        _flowQueue.value = UiState.Success(built)
        _flowSaved.value = false
        FlowStore.saveSnapshot(built)
        return built
    }

    /** Explicit new mix: the only path that throws the session away. */
    fun newFlowMix(limit: Int = FlowEngine.INITIAL_TRACKS) {
        if (_flowLoading.value) return
        viewModelScope.launch {
            _flowLoading.value = true
            _flowQueue.value = UiState.Loading
            runCatching { buildFlowQueue(limit) }.fold(
                onSuccess = {
                    _flowQueue.value = UiState.Success(it)
                    _flowSaved.value = false
                    FlowStore.saveSnapshot(it)
                },
                onFailure = { _flowQueue.value = UiState.Error(it.friendly()) },
            )
            _flowLoading.value = false
        }
    }

    /**
     * The ids of the tracks played lately.
     *
     * What the radio must not hand back: a radio answers with what it knows,
     * and what it knows includes the last hour. A mix that repeats itself is
     * a replay, so the growth is closed to those ids too.
     *
     * Only the most recent [FLOW_RECENT_LIMIT] of them: the history is the
     * account's whole listening history, and every track ever played is not
     * what "lately" means.
     */
    private fun recentHistoryIds(): Set<String> =
        ((_history.value as? UiState.Success)?.data.orEmpty())
            .take(FLOW_RECENT_LIMIT)
            .map { it.videoId }
            .toSet()

    /**
     * Grow the temp playlist while it stays unsaved: fetch radio on the tail
     * and append fresh tracks. Called when the list nears its end and by the
     * endless top-up path. No-op once saved — a saved playlist is frozen.
     */
    fun growFlow(limit: Int = FlowEngine.TOPUP_TRACKS) {
        if (_flowSaved.value || _flowLoading.value) return
        val current = (_flowQueue.value as? UiState.Success)?.data.orEmpty()
        if (current.isEmpty()) {
            refreshFlow()
            return
        }
        viewModelScope.launch {
            _flowLoading.value = true
            runCatching {
                val tail = current.takeLast(3)
                val out = current.toMutableList()
                val played = recentHistoryIds()
                for (seed in tail) {
                    if (out.size >= current.size + limit) break
                    // One algorithm: the mix grows through the same radio it
                    // was built from, whichever catalogue the listener browses.
                    val related = YtMusicRepository.radio(seed.videoId).getOrNull().orEmpty()
                        .withoutBlockedArtists()
                        .filterNot { c -> c.videoId in played }
                        .filterNot { c ->
                            FlowEngine.isExcluded(
                                c, FlowStore.bannedIds.value, likeStatuses.value,
                                FlowStore.skipCounts.value, FlowStore.config.tuner, ::flowGenreOf,
                            )
                        }
                    val extra = com.music.bitchord.playback.QueueBuilder.extend(out, related, limit)
                    out += FlowEngine.tagFlow(extra).filter { c -> out.none { it.videoId == c.videoId } }
                    FlowStore.advanceSeedCursor()
                }
                out.distinctBy { it.videoId }
            }.fold(
                onSuccess = {
                    _flowQueue.value = UiState.Success(it)
                    FlowStore.saveSnapshot(it)
                },
                onFailure = { /* keep current list; growing is best-effort */ },
            )
            _flowLoading.value = false
        }
    }

    /** Persist the temp playlist to YouTube Music; freezes growing. */
    fun saveFlow(title: String = "My Flow") {
        val tracks = (_flowQueue.value as? UiState.Success)?.data.orEmpty()
        if (tracks.isEmpty() || _flowSaved.value) return
        viewModelScope.launch {
            YtMusicRepository.createPlaylist(
                title = title,
                privacy = com.music.bitchord.data.model.PlaylistPrivacy.PRIVATE,
                videoIds = tracks.map { it.videoId },
            ).fold(
                onSuccess = {
                    _flowSaved.value = true
                    libraryStale = true
                    _flowSaveNotice.value = text(R.string.flow_saved)
                },
                onFailure = { _flowSaveNotice.value = text(R.string.flow_save_failed) },
            )
        }
    }

    private fun Throwable.friendly(): String = when {
        // The app's own offline switch refuses the request before it leaves
        // the device, and says so in the refusal.
        message?.contains("offline mode", true) == true -> text(R.string.offline_mode_detected)
        message?.contains("resolve host", true) == true ||
            message?.contains("Unable to resolve", true) == true -> text(R.string.no_internet_connection)
        message?.contains("401") == true || message?.contains("403") == true ->
            text(R.string.youtube_request_rejected)
        // The server answered, and what it answered was a fault of its own —
        // a tracker whose sheet cannot be read, for one. The status line is
        // noise to a listener.
        message?.contains("Server error(", true) == true -> text(R.string.something_went_wrong)
        else -> message ?: text(R.string.something_went_wrong)
    }

    private fun text(id: Int): String = getApplication<Application>().getString(id)
}

/** How many of a mood station's playlists are opened for its pool. */
/** How often a library read crossed by a credential change is asked for again. */
private const val LIBRARY_CREDENTIAL_RETRIES = 2

private const val FLOW_MOOD_PLAYLISTS = 4

/** How many rows of a tracker one page holds. */
private const val UNRELEASED_PAGE = 50

/** How long the unreleased search waits for typing to stop before reading a tracker. */
private const val UNRELEASED_TRACK_SEARCH_DEBOUNCE_MS = 400L

/** How many trackers one unreleased track search may read. */
private const val UNRELEASED_TRACKERS_SEARCHED = 2

/** How many rows one unreleased track search keeps. */
private const val UNRELEASED_TRACK_HITS = 40

/** How many artist names YouTube's answer may contribute to a track search. */
private const val UNRELEASED_ARTISTS_FROM_YOUTUBE = 5

/** The separators a collaboration's credit uses; see [com.music.bitchord.data.sources.TrackMatcher]. */
private val ARTIST_SPLIT = Regex("""\s*(?:[,&/;]|\band\b|\bfeat\.?\b|\bft\.?\b|\bwith\b)\s*""")

/** How many songs are taken from each of those playlists. */
private const val FLOW_MOOD_PLAYLIST_SONGS = 60

/** How many songs the mood's pool holds in total. */
private const val FLOW_MOOD_POOL_SIZE = 240

/**
 * How many of the most recent plays are kept out of the mix.
 *
 * The history is the account's whole listening history — hundreds of tracks
 * over the weeks — and keeping all of them out would leave the mix with only
 * what was never played.
 */
private const val FLOW_RECENT_LIMIT = 50

/**
 * What one lyrics lookup for the playing track was made under. The order and
 * the syllable preference pick a different answer from the same providers, so
 * a change in either is a new lookup, as switching a source on or off is.
 */
internal data class LyricsLookupKey(
    val videoId: String,
    val sources: Set<LyricsSource>,
    val order: List<LyricsSource>,
    val prioritizeSyllableSync: Boolean,
)

/** Waits before each retry of a page's fill-in, as the service's own loader waits. */
private val FILL_IN_RETRIES_MS = longArrayOf(2_000L, 5_000L, 15_000L)

/**
 * How long a detail page waits for the download index before it paints.
 *
 * The index is a local decode that finishes in milliseconds; the wait exists so
 * a page opened in the first moments after a cold start still sees the record
 * instead of reading "nothing downloaded" and taking the slow path. Bounded so
 * a page can never hang on it.
 */
private const val INDEX_READY_WAIT_MS = 2_000L

/** How long a rating waits before its one retry, so a flaky second lands. */
private const val LIKE_RETRY_DELAY_MS = 1_200L

/**
 * [attempt], then again after each of [waitsMs] while it answers null; null if
 * it never answers, or as soon as [stop] says there is no one left to answer for.
 */
internal suspend fun <T : Any> retryingOrNull(
    waitsMs: LongArray,
    stop: () -> Boolean = { false },
    attempt: suspend () -> T?,
): T? {
    if (stop()) return null
    attempt()?.let { return it }
    for (wait in waitsMs) {
        delay(wait)
        if (stop()) return null
        attempt()?.let { return it }
    }
    return null
}
