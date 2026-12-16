package com.music.bitchord

import com.music.bitchord.ui.components.YouTubeThumbnailFallback
import android.app.Application
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.work.Configuration
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.disk.DiskCache
import coil3.disk.directory
import coil3.memory.MemoryCache
import coil3.request.crossfade
import com.music.bitchord.auth.AuthStore
import com.music.bitchord.data.CrashLog
import com.music.bitchord.data.sources.mornye.SflxCatalog
import com.music.bitchord.data.DebugLog
import com.music.bitchord.data.flow.FlowStore
import com.music.bitchord.data.liked.LikedCache
import com.music.bitchord.data.lyrics.LyricsTranslation
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.ui.ComposeUiFlags
import androidx.compose.ui.ExperimentalComposeUiApi
import com.music.bitchord.ui.components.backdrop.GlassShaderWarmup
import com.music.bitchord.ui.components.isLowRamDevice
import com.music.bitchord.ui.player.AndroidPlayerHost
import com.music.bitchord.ui.player.PlayerPlatform
import com.music.bitchord.data.canvas.CanvasCache
import com.music.bitchord.data.smb.SmbCoverFetcher
import com.music.bitchord.data.webdav.WebDavCoilAuth
import com.music.bitchord.data.canvas.SpotifyToken
import com.music.bitchord.playback.AudioCache
import com.music.bitchord.playback.FallbackArtwork
import com.music.bitchord.playback.LastPlayed
import com.music.bitchord.playback.OriginalVersion
import com.music.bitchord.data.innertube.Innertube
import com.music.bitchord.data.innertube.AndroidStreamHooks
import com.music.bitchord.data.listentogether.ListenTogether
import com.music.bitchord.data.scrobbling.ScrobbleRetry
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.data.settings.SearchHistory
import com.music.bitchord.data.sources.SourceRegistry
import com.music.bitchord.data.stats.ArtistFacts
import com.music.bitchord.data.stats.ListeningStats
import com.music.bitchord.download.Downloads
import com.music.bitchord.util.AppRelaunch
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import kotlin.concurrent.thread

class BitChordApplication : Application(), SingletonImageLoader.Factory, Configuration.Provider {

    init {
        // SLF4J (through Ktor) has no provider here and says so on System.err, which
        // R8's Log stripping cannot reach. Only errors from its own setup in a release
        // build. In the constructor, ahead of the content providers that can reach it first.
        if (!BuildConfig.DEBUG) System.setProperty("slf4j.internal.verbosity", "ERROR")
    }

    @OptIn(UnstableApi::class)
    @kotlin.OptIn(ExperimentalComposeUiApi::class)
    override fun onCreate() {
        super.onCreate()
        // The `:relaunch` process only kills the main pid and starts the
        // launcher; none of the start-up below belongs in it. See [AppRelaunch].
        if (AppRelaunch.isRelaunchProcess(this)) return
        // First, so anything that fails below is recorded rather than lost. A
        // crash report with a stack in it is the difference between a bug that
        // can be fixed and one that can only be guessed at; see [CrashLog].
        CrashLog.install(this)
        // Before anything reaches for the shared client, which builds once. No
        // disk I/O here: OkHttp opens the cache on the first request, on that
        // request's own thread. See Http.installCache.
        com.music.bitchord.data.Http.installCache(cacheDir.resolve("http_cache"))
        // Every preference file read before the first frame, set loading now
        // and all at once. Each init below opens its file and reads it straight
        // away, and a read blocks until that file's XML is parsed — so the
        // files were read one after another on the main thread, each behind the
        // last, the settings file (the biggest) behind the Keystore open. The
        // framework parses a file off the main thread from the moment it is
        // first asked for (on AOSP 15, one shared loader thread working through
        // them in the order asked). Asking for them all here starts that work
        // while the main thread is busy with the Keystore open and the inits
        // in between, so each init finds its file ready or nearly so.
        prefetchPreferences()
        // The encrypted credential store, opened on a thread of its own from
        // here and joined below, where [authStore] is assigned. Opening it is
        // Keystore work — a master key and a Tink keyset unwrapped — and it
        // ran on the main thread, in line with everything else in onCreate,
        // ahead of the first frame. Now it runs alongside the steps below.
        //
        // Joined, not left running, because the order after that point is
        // load-bearing: the session restored from it seeds Innertube's cookie
        // before onCreate returns, so the first request and the first play are
        // already signed in, and the startup thread's SourceRegistry open must
        // not begin before this store exists (they share one master key). None
        // of the steps it now overlaps reads the store or the session.
        val authStoreOpen = FutureTask { AuthStore(this) }
        thread(name = "auth-store-open", block = authStoreOpen::run)
        // The performance monitor. Idle unless its switch is on: it collects
        // the setting and starts a two-second sampler only while it is.
        com.music.bitchord.perf.PerfMonitor.start(this)
        com.music.bitchord.perf.AppAwake.install(this)
        // One system-service probe needs a context; answered once, cached for
        // the process. See DeviceCodecs for what it is and is not.
        com.music.bitchord.data.sources.DeviceCodecs.init(this)
        // The sleeve a track with no artwork of its own is drawn with, on
        // every system surface that would otherwise reach for the app's own
        // full-colour icon. See [FallbackArtwork].
        FallbackArtwork.install(this)
        // The player is drawn by the shared UI module; this is what it reads
        // underneath — settings, the Canvas decoder, outputs, the party.
        AndroidStreamHooks.installEarly()
        PlayerPlatform.install(AndroidPlayerHost(this))
        com.music.bitchord.ui.AppUi.install(com.music.bitchord.ui.AndroidAppUiHost)
        // The shared data layer (lyrics, the YouTube Music client) logs to
        // logcat on debug builds only, as the app's own DebugLog always has.
        if (BuildConfig.DEBUG) {
            DebugLog.sink = DebugLog.Sink { level, tag, message, error ->
                when (level) {
                    'D' -> android.util.Log.d(tag, message, error)
                    'I' -> android.util.Log.i(tag, message, error)
                    'W' -> android.util.Log.w(tag, message, error)
                    else -> android.util.Log.e(tag, message, error)
                }
            }
        } else {
            // R8 strips android.util.Log from a release build (proguard-rules.pro);
            // this stops Media3 composing the lines it would have handed it.
            androidx.media3.common.util.Log.setLogLevel(androidx.media3.common.util.Log.LOG_LEVEL_OFF)
            // java.util.logging reaches logcat without android.util.Log, through
            // the handler Android installs on its root logger — the Discord
            // gateway's connection chatter went out that way.
            java.util.logging.LogManager.getLogManager().reset()
            java.util.logging.Logger.getLogger("").level = java.util.logging.Level.OFF
        }
        // Compose re-votes the window's frame rate from dispatchDraw on every
        // frame (API 35+), and Samsung's View logs each vote together with a
        // stack walk of its caller: measured on an S22, 8,000 lines in two
        // minutes, two stack traces built on the main thread per frame. The app
        // asks for its refresh rate itself (MainActivity.applyPerformanceMode),
        // so those votes buy nothing — and they kept resetting that request.
        ComposeUiFlags.isAdaptiveRefreshRateEnabled = false
        // The glass engine compiles its AGSL shaders lazily, on the UI thread,
        // the first time a surface draws with one — on a low-end device that
        // first time can land inside the player sheet's swipe. Compiling all
        // five here moves the cost to process start, the one moment where no
        // window exists yet: there is no first frame to delay and no
        // animation for a background-priority thread to compete with. See
        // GlassShaderWarmup for why a background thread is safe and what this
        // does and does not warm.
        //
        // Skipped on low-RAM devices: glass is gated off there (see
        // GlassEffect.isGlassAllowed), so compiling programs no surface will
        // ever ask for is pure startup burn — a thread, a graphics context and
        // five shader compiles on the hardware least able to spare them.
        if (!isLowRamDevice(this)) GlassShaderWarmup.warmUp()
        // The per-app language picker, which YouTube Music's `hl` follows.
        Innertube.appLanguage = { AppCompatDelegate.getApplicationLocales().get(0)?.language }
        // Spotify's own labels — the greeting, the chips, every shelf title —
        // come back in the language the request asks for. Same source as
        // InnerTube's `hl`: the per-app language picker.
        com.music.bitchord.data.spotify.SpotifyGraphQL.language = {
            AppCompatDelegate.getApplicationLocales().get(0)?.language
        }
        LyricsTranslation.cacheDir = cacheDir
        // PlaybackService shares this process, so seeding the cookie here means
        // stream resolution is authenticated from the first play onwards.
        authStore = try {
            authStoreOpen.get()
        } catch (e: ExecutionException) {
            // The open's own exception, not the wrapper, so a failure keeps
            // its type and message. Its stack now starts on the open's thread.
            throw e.cause ?: e
        }
        // Opened off the main thread, alongside everything below: none of these
        // reads a setting or the session, and between them they are the slowest
        // opens at startup — SourceRegistry's encrypted store most of all.
        // Started only once [AuthStore] exists, because both encrypted stores
        // share one keystore master key and a first launch must not have two
        // threads racing to create it.
        //
        // Deliberately not joined: waiting for it here serialised a Keystore
        // open, an InnerTubeX config read and a cache database open ahead of
        // the first frame, which was a large part of the cold-start stall. Each
        // consumer tolerates the short window before this finishes — the
        // sources flow simply publishes once ready, and CanvasCache falls back
        // to streaming uncached if the player somehow opens that early.
        thread(name = "startup-init") {
            SourceRegistry.init(this)
            // The extension host, next to the source registry it adds rows to:
            // installed packages are registered as sources here, which is what
            // makes them take part in the ranking rather than being a list of
            // their own that nothing consults.
            SflxCatalog.init(this, BuildConfig.VERSION_NAME)
            // Spotify's operation table, read off the disk first so a request
            // made in the first seconds uses the current hashes rather than
            // the ones the app shipped with.
            com.music.bitchord.data.spotify.SpotifyOps.init(this)
            // …and refreshed from Spotify's own bundles in the background.
            // The hashes change with every Spotify build, and a request naming
            // an old one is refused in a way that looks exactly like an empty
            // page. The lookup is several megabytes of JavaScript, so it is
            // not on this thread and not on anyone's way to a first frame; it
            // is throttled to once every six hours, because Spotify ships a
            // build about once a day.
            //
            // Its own scope, because an exception escaping a coroutine with no
            // handler kills the process: this is a cache of somebody else's
            // hashes, and a failed refresh is a cache miss rather than a reason
            // to close the app. It was — a bad pattern read the player's page
            // and threw "No group 1" a second after launch.
            backgroundScope().launch {
                com.music.bitchord.data.spotify.SpotifyOps.refresh()
            }
            AndroidStreamHooks.initInnerTubeX(this)
            // Its own directory: canvas clips are looping video, not audio, and
            // belong in a cache AudioCache's own limit and eviction policy were
            // never sized for. See CanvasCache's doc for why this one exists at
            // all — it is the fix for canvas clips re-fetching the same few
            // seconds of video from the network on every loop.
            CanvasCache.init(this)
            runCatching {
                val cutoff = System.currentTimeMillis() - 24L * 3600_000L
                cacheDir.listFiles()?.forEach { file ->
                    if (!file.isFile) return@forEach
                    val name = file.name
                    val stray = name.startsWith("tagging-") ||
                        name.startsWith("manifest-") ||
                        name.startsWith("webdav-upload") ||
                        name.endsWith(".tmp")
                    if (stray && file.lastModified() < cutoff) file.delete()
                }
            }
        }
        // Migration-safe: an old single cookie becomes the first encrypted
        // session, while newer installs restore the profile the listener chose.
        val restoredSession = authStore.activeSession
        if (restoredSession != null && authStore.activeAccountId == null) {
            authStore.select(restoredSession.accountId, restoredSession.activeProfileId)
        }
        authStore.cookie = restoredSession?.cookie
        Innertube.cookie = restoredSession?.cookie
        // Which account that cookie actually acts as. Read here rather than on
        // demand so the answer is usually in hand before the first request needs
        // it: a play registered under the wrong account is indistinguishable, to
        // the listener, from one that was never registered at all. Fire and
        // forget — every caller works without it, just less precisely.
        if (restoredSession != null) {
            // After the cookie, never before: setting the cookie clears any
            // channel the last session was acting as, so restoring the choice
            // first would restore it into the value about to be wiped.
            restoredSession.profiles.firstOrNull { it.profileId == restoredSession.activeProfileId }
                ?.let { Innertube.selectChannel(it.pageId, it.dataSyncId, it.authUser) }
            backgroundScope().launch { Innertube.ensureSessionScope() }
        }
        AppSettings.init(this, authStore)
        // The Apple account token's own encrypted store; see the call's own
        // note for why it is not inside AppSettings.init.
        AppSettings.initAppleAccount(this)
        // The durable scrobble queue: it has to be open before the first listen
        // can be accepted, and delivery starts from the flush below.
        ScrobbleRetry.install(this)
        com.music.bitchord.data.settings.MediaProgress.init(this)
        com.music.bitchord.data.settings.PodcastLibrary.init(this)
        // Before anything resolves a track: an addon with `checkValidLossless`
        // is gated on this, and the gate reads "no" until it has looked.
        com.music.bitchord.playback.audio.LosslessOutput.init(this)
        // Restores a party this device is still a member of, so a process death
        // mid-session is something the rest of the party never sees. The socket
        // and the clock offset are not restored — both are re-established on
        // the next connect, which is the only way to be sure they are current.
        ListenTogether.init(this)
        SearchHistory.init(this)
        LastPlayed.init(this)
        com.music.bitchord.playback.PartyPersonalQueueStash.init(this)
        // Which tracks the listener has reverted to YouTube's own upload. Read
        // by [Song.toMediaItem], so it has to be open before the restart
        // snapshot below is turned back into queue items.
        OriginalVersion.init(this)
        // What's already saved to Downloads, so the song menu can say so
        // without a media-store query per row.
        Downloads.init(this)
        // A playlist downloaded whole is a promise about a moving thing: the
        // songs added to it since are downloaded too. See
        // [DownloadedPlaylistSync] — it throttles itself and never runs
        // offline.
        com.music.bitchord.download.DownloadedPlaylistSync.schedule(this)
        // Flow's mix, mood, tuner and bans. Missing this call was the whole
        // "Flow deletes on restart" bug: every save and restore silently
        // no-ops until prefs are opened, and nothing opened them.
        FlowStore.init(this)
        // The Liked list's persistent rows — painted before any fetch.
        LikedCache.init(this)
        // The device's own listening record. Opened here rather than in
        // PlaybackService because the Replay page reads it from the UI side and
        // both live in this process — one owner, one directory.
        ListeningStats.init(this)
        // After AppSettings, whose switch decides whether half of it runs.
        ArtistFacts.init(this)
        // One cache directory can only be opened once per process, and
        // PlaybackService shares this one — so it's opened here, not there.
        AudioCache.init(this)
        // The offscreen WebView that mints a Spotify access token from the
        // listener's own session cookie needs a Context, and nothing in the
        // suspend call chain that reaches it (a track's canvas lookup) has
        // one to hand — see SpotifyToken's doc for why.
        SpotifyToken.init(this)
        // A sideloaded update is just a new APK over the old one, so app data —
        // including whatever the old build left in these caches — survives it
        // untouched. Wipe both on the first launch of a higher versionCode so a
        // format or key change between builds can't serve stale or mismatched
        // bytes from a cache the new code didn't write.
        if (AppSettings.consumeVersionUpdate(BuildConfig.VERSION_CODE)) {
            // The song cache is deliberately *not* wiped here: a build that
            // really does change its keys or its bytes says so through
            // AudioCache's own cache format instead, and every update
            // otherwise empties the Cached songs folder and makes the next
            // play of every track a fresh download.
            // Walking and deleting up to 100 MB of image files is real disk
            // I/O; on the main thread it ran ahead of the first frame on the
            // first launch of every update. Off the main thread, the UI is
            // already up while it happens.
            backgroundScope().launch {
                SingletonImageLoader.get(this@BitChordApplication).let { loader ->
                    loader.memoryCache?.clear()
                    loader.diskCache?.clear()
                }
            }
        }
        // Listens queued before the app was killed go out now rather than
        // waiting for the next play to trigger a flush, off the way to a first
        // frame: a service that is slow to answer must not delay it.
        ScrobbleRetry.flushAsync()
        // The public "apps open right now" count; see Presence.
        com.music.bitchord.data.presence.AndroidPresence.install(this)
        // The app's own caches let go when the system asks; see MemoryPressure.
        com.music.bitchord.util.MemoryPressure.install(this)
    }

    /**
     * Starts the disk load of each preference file the start-up path reads,
     * without reading any of them — see the call in [onCreate].
     *
     * The names are the files the inits in [onCreate] and the first
     * composition open. A stale name costs nothing: the framework creates no
     * file for a name until something is written under it, so a file that no
     * longer exists loads as empty and is dropped with this call's result.
     */
    private fun prefetchPreferences() {
        // AuthStore's files first. onCreate joins the auth-store open before it
        // returns, so its own load must not queue behind the others on a
        // platform that runs these loads in submission order.
        getSharedPreferences("bitchord_auth", MODE_PRIVATE)
        getSharedPreferences("bitchord_auth_plain", MODE_PRIVATE)
        for (name in STARTUP_PREFERENCE_FILES) getSharedPreferences(name, MODE_PRIVATE)
    }

    /**
     * A scope for the work that happens beside the app's start rather than on
     * it.
     *
     * Its own supervisor and its own handler, because an exception escaping a
     * coroutine with no handler kills the process. None of the work this
     * scope carries is worth the app: a cache of somebody else's hashes, a
     * session scope, an old image cache. It was — a Spotify hash refresh read
     * a capture group its pattern did not have, threw "No group 1" a second
     * after launch, and closed the app.
     */
    private fun backgroundScope(): CoroutineScope = CoroutineScope(
        Dispatchers.IO + SupervisorJob() + CoroutineExceptionHandler { _, error ->
            com.music.bitchord.data.DebugLog.w("BitChord", "background work failed: ${error.message}")
        },
    )

    /**
     * Artwork loading, which was previously left entirely on Coil's defaults.
     *
     * The defaults aren't unreasonable, but the disk cache is sized at 2% of
     * free space — which on a full phone is the 10MB floor, a few screens of
     * covers, and covers are exactly the thing worth still having tomorrow.
     * Naming a directory alongside it keeps that cache somewhere identifiable
     * rather than in the process's temp dir.
     */
    override fun newImageLoader(context: PlatformContext): ImageLoader =
        ImageLoader.Builder(context)
            // Covers on the WebDAV server need the credential or every one
            // of them 401s — which reads as "this track has no artwork".
            // Coil's own transport never sees Http.client's interceptor, so
            // the header is attached per request instead. See WebDavCoilAuth.
            .components {
                add(WebDavCoilAuth())
                // Covers filed on the SMB share; anything else falls
                // through to Coil's own fetchers. See SmbCoverFetcher.
                add(SmbCoverFetcher.Factory())
                // A larger YouTube cover than the video has 404s; this
                // falls back to the size every video has. See the class.
                add(YouTubeThumbnailFallback())
            }
            .memoryCache {
                // A fifth of the heap, as before, except on a phone that calls
                // itself low on RAM. Coil's own default already allows for
                // that (15% there), and a hard-coded 0.20 overrode it on the
                // devices that can least spare it. Those phones usually have a
                // 96–128 MB heap, so this is about 5–6 MB of decoded covers
                // that the low-memory killer no longer counts against the app.
                val lowRam = getSystemService(android.app.ActivityManager::class.java)
                    ?.isLowRamDevice == true
                MemoryCache.Builder()
                    .maxSizePercent(context, if (lowRam) 0.15 else 0.20)
                    .build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(cacheDir.resolve("image_cache"))
                    .maxSizeBytes(100L * 1024 * 1024)
                    .build()
            }
            // Covers arriving with a hard cut read as the list flickering as
            // it scrolls; a short fade reads as them developing.
            .crossfade(200)
            .build()

    /**
     * WorkManager comes up on first use instead of at every launch; see the
     * removal of its androidx.startup initializer in the manifest. The only
     * thing using it is the scrobble outbox, behind a setting that is off by
     * default.
     */
    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder().build()

    companion object {
        lateinit var authStore: AuthStore
            private set

        /** The preference files read on the way to the first frame; see [prefetchPreferences]. */
        private val STARTUP_PREFERENCE_FILES = listOf(
            "bitchord_settings", // AppSettings, SearchHistory, Downloads' legacy blobs
            "bitchord_scrobble_outbox", // ScrobbleRetry, opened next to AppSettings
            "bitchord_media_progress", // MediaProgress
            "bitchord_podcast_library", // PodcastLibrary
            "bitchord_local_playlists", // LocalPlaylistStore, from AppSettings.init
            "bitchord_saved_releases", // SavedReleaseStore, from AppSettings.init
            "bitchord_unreleased_catalogue", // UnreleasedCatalogueStore, from AppSettings.init
            "bitchord_listen_together", // ListenTogether
            "bitchord_last_played", // LastPlayed
            "bitchord_party_queue_stash", // PartyPersonalQueueStash
            "bitchord_original_versions", // OriginalVersion
            "bitchord_downloads", // Downloads
            "bitchord_flow", // FlowStore
            "bitchord_liked", // LikedCache
            "audio_cache_state", // AudioCache
            "presence", // AndroidPresence's install id
            "bitchord_onboarding", // OnboardingState, in MainActivity's first composition
            "innertubex_player_config", // AndroidStreamHooks, on the startup thread
        )
    }
}
