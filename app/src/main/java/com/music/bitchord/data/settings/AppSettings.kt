package com.music.bitchord.data.settings

import com.music.bitchord.data.webdav.update
import android.app.ActivityManager
import android.content.Context
import android.os.SystemClock
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.media3.common.Player
import com.music.bitchord.BuildConfig
import com.music.bitchord.auth.AuthStore
import com.music.bitchord.data.canvas.SpotifyToken
import com.music.bitchord.data.innertube.StreamResolver
import com.music.bitchord.data.lyrics.LyricsSource
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.sources.SourceKind
import com.music.bitchord.data.stats.ReplayPeriod
import com.music.bitchord.playback.EqLayout
import com.music.bitchord.playback.EqualizerPreset
import com.music.bitchord.playback.audio.JamesDspConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import com.music.bitchord.playback.SingMethod
import com.music.bitchord.playback.AutoMixVisualFeed
import com.music.bitchord.ui.player.AutoMixArtworkPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale


/**
 * Whether a stream started under this ceiling may be served by [kind].
 *
 * Asked per stream rather than written into
 * [SourceConfig.enabled][com.music.bitchord.data.sources.SourceConfig.enabled],
 * which is what this used to do — an `applyQualityPreset` call flipped the
 * module and JioSaavn switches the moment a rung was picked. Two things
 * were wrong with that and both were reported together: picking a rung for
 * *mobile data* turned the sources off while sitting on Wi-Fi, and nothing
 * turned them back on when the connection changed, so a Wi-Fi ceiling of
 * Lossless still had no lossless source to reach. A ceiling is a property
 * of the connection in force; the switches on the Sources screen are the
 * user's standing choice. Storing the first in the second lost the second.
 *
 * [SourceKind.YOUTUBE] is permitted on every rung: it is what [maxKbps]
 * caps, and it is the only source that can answer at all when the ones
 * above it are skipped.
 *
 * ### What the rung may exclude, and what it may not
 *
 * A rung used to exclude a source by what it *could* serve rather than by
 * what it would cost: High dropped every source that could serve lossless,
 * and Medium and Low dropped everything that was not YouTube. That made an
 * addon a lower-priority source than JioSaavn on the rung where JioSaavn was
 * allowed at all, which is the opposite of what the source list says — the
 * sources the user added come first, and they come first among themselves,
 * with YouTube last — and it left the High rung unable to play a 320kbps
 * copy from an addon that had one, which is the best copy available.
 *
 * What is excluded now is only what the rung cannot pay for. Low asks for
 * 64kbps, and YouTube's own Opus ladder is the only source that can be
 * asked for *that* tier — an addon is asked for its best lossy rendition,
 * which is 128kbps at the floor, twice the data. Every other rung asks for
 * the best copy available and lets every enabled source answer, which is
 * what [SourceResolver] then weighs: the highest-quality result available
 * plays first, and YouTube is last in the list rather than excluded from it.
 */
fun AudioQuality.permits(kind: SourceKind): Boolean = when (this) {
    // Atmos is additive rather than a cap: the immersive mix is looked for
    // first, and every source that could serve the lossless ladder below it
    // is still in the walk.
    AudioQuality.DOLBY, AudioQuality.LOSSLESS -> true
    // The best copy on offer, whoever holds it. An addon is asked for its
    // high tier here rather than its lossless one — the rung is what asks
    // for bit-exact audio, not the source's ability to supply it.
    AudioQuality.HIGH, AudioQuality.MEDIUM -> true
    // The one rung with a byte budget too small for a source's own floor.
    AudioQuality.LOW -> kind == SourceKind.YOUTUBE
}

/**
 * PCM format requested from Media3's AudioTrack sink.
 *
 * FLOAT_32 is not a cosmetic "hi-res" switch: it makes Media3 convert
 * high-resolution integer PCM to IEEE-754 float and configure AudioTrack for
 * PCM_FLOAT. Android may still route/resample it according to the selected
 * output device, which is why the player exposes the negotiated format.
 */
/**
 * Which mixer-free output bit-perfect playback uses.
 *
 * [AUTO] is v2's own order for a USB DAC: the direct driver when the DAC has
 * granted access, else Android 14's bit-perfect mixer. [BUILT_IN_DAC] is for
 * a player with a DAC of its own: the wired output, opened exclusively
 * through AAudio.
 */
enum class BitPerfectPath { AUTO, BUILT_IN_DAC }

enum class OutputPcmMode(val label: String) {
    PCM_16("16-bit PCM"),
    FLOAT_32("32-bit float"),
}

/**
 * What to keep when a track is saved to the device.
 *
 * Deliberately not [AudioQuality]. That enum budgets a *stream*, and is priced
 * per hour because the same bytes are spent again on every replay. A download is
 * the opposite trade — paid for once, kept, played from disk forever after — so
 * the figure that decides it is what one track costs, and the rung worth
 * defaulting to is the top one rather than the cheap one.
 *
 * The rungs themselves differ too. On the YouTube fallback path a download is
 * Opus-in-WebM (see
 * [StreamResolver.resolveForDownload][com.music.bitchord.data.innertube.StreamResolver.resolveForDownload]),
 * while configured sources can supply their own AAC or lossless copy. And
 * [LOSSLESS] has no streaming counterpart at all: it is the only rung that lets
 * a configured source's bit-exact file end up as a file on disk.
 *
 * [DOLBY] is the one rung that asks for something other than a copy of the
 * recording: the spatial mix, where the catalogue holds one, and the bit-exact
 * ladder below it where it does not. It is a rung of its own rather than a
 * modifier on [LOSSLESS] because the two are different files — E-AC-3 JOC is
 * lossy and spatial, FLAC is neither — and a listener who picked one deserves
 * the file they picked rather than the other one.
 */
enum class DownloadQuality(
    /** Ceiling for the YouTube Opus ladder. [Int.MAX_VALUE] means "whichever rung is best". */
    val maxKbps: Int,
    val label: String,
    val detail: String,
    /** Roughly what one four-minute track costs at this rung, sans unit context. */
    val perTrack: String,
    /** Whether a source's bit-exact file is worth keeping, or a transcode will do. */
    val keepsLossless: Boolean,
    /**
     * Whether this rung asks for the immersive mix.
     *
     * Its own statement rather than something read off the streaming rung: the
     * file being kept and the stream being played are two questions, and a
     * listener who asked for Dolby Atmos while streaming did not ask for a
     * spatial mix in the file they save — nor the other way round.
     */
    val wantsAtmos: Boolean = false,
) {
    STANDARD(128, "Standard", "~128 kbps Opus · fits more on the device", "~4 MB", false),
    HIGH(Int.MAX_VALUE, "High", "Best audio on offer; source quality first", "~8 MB", false),
    LOSSLESS(
        Int.MAX_VALUE,
        "Lossless",
        "Up to hi-res · never the spatial mix",
        "~35 MB",
        true,
    ),
    DOLBY(
        Int.MAX_VALUE,
        "Dolby Atmos",
        "Immersive E-AC-3 where held, lossless below it",
        "~20 MB",
        true,
        wantsAtmos = true,
    ),
}

enum class ThemeMode(val label: String) {
    SYSTEM("System"), LIGHT("Light"), DARK("Dark")
}

/**
 * Which interface shell the app wears. BitChord is the full modern UI;
 * Classipod is the iPod Classic re-creation (click wheel + LCD) running on
 * the same playback, library, Flow and sources underneath. Switchable both
 * ways, from either shell's settings.
 */
enum class AppUi(val label: String) {
    BITCHORD("Auris"), CLASSIPOD("Classipod")
}

/**
 * Which of the equaliser's two tabs is driving the sound.
 *
 * One at a time rather than both at once: they are two ways of describing the
 * same curve, and summing them would mean a tone pad sitting at dead centre
 * still quietly altering whatever the sliders said.
 */
enum class EqualizerMode {
    /** The tone pad: tilt, contour, and how wide each is. */
    DYNAMIC,

    /** Seven sliders and a preset list. */
    MANUAL,
}

/** Stable persisted ordering for each on-device music library. */
enum class LocalMusicSort {
    TITLE_ASC,
    TITLE_DESC,
    DATE_ADDED,
    DATE_MODIFIED,
}

/**
 * Ordering for the track list on an album or playlist page — the same idea as
 * the Downloads folder's sort, with a date option for the one thing a
 * catalogue row can still be dated by: the position it sits at. A playlist's
 * running order is the order songs were added in — YouTube Music appends each
 * addition at the foot — so read backwards it *is* a date order, newest first.
 * DetailScreen.kt holds the sort itself. Persisted app-wide rather than per
 * page: one choice, kept until the user makes another.
 */
enum class SongSort {
    DEFAULT,
    TITLE_ASC,
    TITLE_DESC,
    DATE_ADDED_ASC,
    DATE_ADDED_DESC,
}

/**
 * App settings, backed by SharedPreferences and exposed as flows.
 *
 * PlaybackService runs in the same process as the UI, so it observes these
 * same flows and applies changes to the live ExoPlayer instance immediately —
 * no restart, no rebinding.
 */
object AppSettings {

    private lateinit var prefs: SharedPreferences

    /** Only for the Discord, WebDAV and SMB secrets — everything else on here is plain prefs. */
    private lateinit var authStore: AuthStore

    /**
     * Quality ceilings, one per kind of connection — the point of the split is
     * that Wi-Fi can stay on Lossless while mobile data is capped. Both
     * default to Lossless; the mobile plan is the user's to budget, not ours
     * to assume.
     */
    val audioQualityWifi = MutableStateFlow(AudioQuality.LOSSLESS)
    val audioQualityCellular = MutableStateFlow(AudioQuality.LOSSLESS)

    /** Allowed duration difference when replacing a playing stream with one from a source. */
    val upgradeLengthSlackSeconds = MutableStateFlow(DEFAULT_UPGRADE_LENGTH_SLACK_SECONDS)

    /**
     * What a saved file should be, answered on its own terms.
     *
     * Kept apart from the two ceilings above on purpose. Those are about what
     * this minute's connection costs, and a download outlives the minute it was
     * started in — capping a permanent file at whichever network happened to be
     * in hand bakes a temporary decision into a lasting artefact, and the
     * reverse (a High ceiling on Wi-Fi implying 35MB FLACs of everything) is
     * just as wrong in the other direction.
     *
     * Data spend on a download is [wifiOnlyDownloads]' problem, not this
     * setting's, which is what lets this one be purely about the file.
     *
     * Defaults to [DownloadQuality.LOSSLESS] because that is what the download
     * path already did on an uncapped connection, and [migrateDownloadQuality]
     * keeps it that way for the people it didn't.
     */
    val downloadQuality = MutableStateFlow(DownloadQuality.LOSSLESS)

    /**
     * Refuse to start a download while the connection charges for data.
     *
     * Metered rather than literally-Wi-Fi, the same test [effectiveAudioQuality]
     * makes, because the thing worth protecting is the bill and not the radio: a
     * tethered hotspot is Wi-Fi that costs money, and an unmetered home
     * connection is worth using whether or not it arrives over Wi-Fi.
     *
     * On by default, and that is a deliberate change of behaviour for anyone
     * updating. [downloadQuality] defaulting to Lossless means a tap that used
     * to spend four megabytes of mobile data can now spend thirty-five, and of
     * the two ways to get that wrong — silently overspending a data plan, or
     * refusing with a sentence naming the switch that would allow it — only the
     * second is recoverable by the person it happens to.
     */
    val wifiOnlyDownloads = MutableStateFlow(true)

    /**
     * Keep ordinary downloads in Music/BitChord where other music apps can see
     * them. Off (the default) keeps downloads in this app's private storage.
     * HLS downloads always stay private because they are a playlist package,
     * not one portable audio file.
     */
    val exportDownloads = MutableStateFlow(false)

    /**
     * Keep every liked song downloaded: the account's Liked Music is fetched
     * whole on the next pass allowed to download, then each new like follows
     * it. Off by default, like downloading any other playlist whole — see
     * [com.music.bitchord.download.DownloadedPlaylistSync], which does the work.
     */
    val downloadLikedSongs = MutableStateFlow(false)

    /** Whether the active network charges for data. `null` while offline. */
    val meteredConnection = MutableStateFlow<Boolean?>(null)

    // `losslessAudio` used to live here, behind a "Prefer lossless" switch on
    // the Sources screen. It is gone: sources are asked for their best and each
    // degrades on its own terms, so the switch's only real effect was to ask a
    // module for a worse file than it was holding. See
    // [SourceResolver.requestForNow][com.music.bitchord.data.sources.SourceResolver.requestForNow],
    // which now reads [effectiveAudioQuality] and nothing else.

    val crossfadeSeconds = MutableStateFlow(0)

    /**
     * Lets Automix's analyzer decide the transition's timing and length
     * from each track's tempo, energy and structure, replacing the fixed
     * [crossfadeSeconds] window rather than needing it set to anything first
     * — [crossfadeSeconds] only matters here as a fallback while a pair is
     * still being analysed. Off by default: analysis costs a background
     * decode per track.
     *
     * See [com.music.bitchord.playback.smart.TransitionPlanner].
     */
    val smartFadeEnabled = MutableStateFlow(false)

    /**
     * Whether Automix's artwork transitions run in the full player and the
     * mini player, plus the in-memory fences that keep a mix already under way
     * from picking one up half way through when either is switched. Both off
     * by default: Automix's audio does not depend on them. Ported from BitChord.
     */
    private val _autoMixArtwork = MutableStateFlow(AutoMixArtworkPreferences())
    val autoMixArtwork = _autoMixArtwork.asStateFlow()

    /**
     * Turns the music down over the sleep timer's last 30 seconds instead of
     * stopping it mid-phrase — see [com.music.bitchord.playback.SleepTimer.fadeVolume].
     * Off by default, so a timer behaves as it always has until asked.
     */
    val sleepTimerFadeOut = MutableStateFlow(false)

    /**
     * Blends a proved lossless copy in over the lossy stream it replaces,
     * instead of cutting the audio while the player rebuilds its source.
     * Off by default: the two masters can differ enough to double or phase
     * during the overlap, so it is only turned on after a confirmation.
     */
    val seamlessQualityUpgrade = MutableStateFlow(false)

    /**
     * The listener's word that their YouTube account has Premium, and that
     * YouTube playback should take the signed-in route that reaches Premium's
     * ~256kbps Opus (itag 774) instead of the anonymous 251 — the route
     * age-restricted tracks already take. See
     * [InnerTubeXResolver.extract][com.music.bitchord.data.innertube.InnerTubeXResolver.extract].
     *
     * Off by default and asked rather than detected: nothing InnerTubeX
     * exposes confirms the entitlement, and claiming it for an account
     * without Premium only costs that account the faster anonymous route.
     */
    val youtubePremiumAudio = MutableStateFlow(false)

    /**
     * Whether the songs kept on the device are upgraded to a better copy
     * while they play.
     *
     * A download is a copy of whatever the sources held when it was saved —
     * often a 128kbps transcode — and it is played for as long as the
     * listener keeps it. The sources can do better now, so the second look
     * offers the file's own track to them.
     *
     * On by default, because the path it governs has always been there: the
     * question was never whether a saved song *may* be upgraded, but whether
     * the upgrade could actually land — and it could not, because the tier
     * below the one that was asked for was refused as an answer. This switch
     * is the listener's way of saying no to it.
     *
     * Read through [effectiveAutoUpgradeLocalStorage] rather than this: an
     * upgrade needs the network, so offline mode turns this off whatever it
     * says here.
     */
    val autoUpgradeLocalStorage = MutableStateFlow(true)

    /** The CPU budget used by Beat This! and vocal analysis for Automix. */
    val automixPerformanceMode = MutableStateFlow(AutomixPerformanceMode.BALANCED)

    /**
     * Where the homepage, Flow and Autoplay get their content.
     *
     * Read through [HomeProvider] for what this does and does not change —
     * briefly: the algorithm, not the audio, and not the Library. Changing it
     * restarts the app, because Flow's and Autoplay's learning are trained
     * against the provider that built them; see [HomeProvider].
     */
    val homeProvider = MutableStateFlow(HomeProvider.YOUTUBE)

    val skipSilence = MutableStateFlow(false)

    /** Requested PCM representation at the Android AudioTrack boundary. */
    val outputPcmMode = MutableStateFlow(OutputPcmMode.PCM_16)

    /**
     * Bit-perfect output: the decoder's samples reach the output unchanged.
     *
     * Not the same question as [outputPcmMode], which picks a *representation*
     * while every DSP stage still runs its own settings. This is a promise
     * about the whole path: the equaliser, spatial widening, vocal cut,
     * levelling and transition filtering are bypassed whatever their switches
     * say, and a crossfade — which mixes two tracks — is never armed. The
     * route still has the last word; where it cannot carry the source
     * encoding the pipeline readout says so rather than claiming otherwise.
     */
    val bitPerfect = MutableStateFlow(false)

    /** See [BitPerfectPath]. */
    val bitPerfectPath = MutableStateFlow(BitPerfectPath.AUTO)

    /**
     * Converts a track the DAC cannot take as it is (above its rate or depth)
     * to the best format it has, instead of leaving it to Android's mixer.
     * Never bit-perfect, and reported as converted. Off by default.
     */
    val convertForLimitedDac = MutableStateFlow(false)

    /**
     * The listener's own volume, 0..1, as the app sees it.
     *
     * Written by the volume bar and by the system's own volume keys, and read
     * by the audio path. With the mixer bypassed — bit-perfect — the system
     * volume attenuates nothing: the gain the mixer would have applied is
     * exactly what a bit-perfect route gives up, so the bar would move and the
     * sound would not. The app cuts the sound itself instead, on the samples
     * on their way out; see [com.music.bitchord.playback.audio.PrecisionAudioSink].
     *
     * Remembered on disk, because the system volume is no longer always the
     * truth: Android pins the media stream at maximum when a USB DAC
     * attaches, and a level read off that is a reading of Android's doing
     * rather than of the listener's choice.
     */
    val playerVolume = MutableStateFlow(1f)

    /**
     * Sets the listener's level and remembers it.
     *
     * The one way the level changes: the volume bar, the system's own volume
     * keys, and the start of the app restoring what it left.
     */
    fun setPlayerVolume(level: Float) {
        val value = level.coerceIn(0f, 1f)
        // The system's settings observer fires on every change under
        // Settings.System, so this is asked for far more often than the
        // level actually moves.
        if (playerVolume.value == value) return
        playerVolume.value = value
        if (::prefs.isInitialized) {
            prefs.edit().putFloat(KEY_PLAYER_VOLUME, value).apply()
        }
    }

    /** Prefer an attached USB audio output over the system's normal route. */
    val preferUsbDac = MutableStateFlow(false)

    /**
     * The face the whole app is set in.
     *
     * The default is the one Apple Music itself is set in. The rest are the
     * listener's to pick — see [com.music.bitchord.ui.theme.AppFonts].
     */
    val appFont = MutableStateFlow(KEY_APP_FONT_DEFAULT)

    /** The face the listener brought, as a path in the app's own storage. */
    val customFontPath = MutableStateFlow<String?>(null)

    /**
     * Whether Arabic and Urdu text is set in faces of its own.
     *
     * On by default: an Arabic song read in a Latin face is not readable, and
     * the listener did not ask for that.
     */
    val scriptFonts = MutableStateFlow(true)

    /**
     * How many downloads run at once, 1 to 6.
     *
     * Four is the default and was the only value there was: the width of the
     * queue was a constant in the service. It is a setting now because the
     * right width depends on the connection and on the phone — one on a
     * metered link, six on a fast one, and fewer on a device that cannot keep
     * six lookups in memory at once.
     */
    val concurrentDownloads = MutableStateFlow(DEFAULT_CONCURRENT_DOWNLOADS)

    /**
     * Level every track to the same loudness, using YouTube's own
     * normalization figure for it — see
     * [com.music.bitchord.playback.PlaybackService.setupLoudnessEnhancer].
     *
     * On by default, which is the one genuinely contentious thing about it.
     * The case for it: a queue drawn from several sources is a queue of
     * several mastering eras, and the gap between a 1980s CD transfer and a
     * modern master is routinely fifteen decibels — loud enough that the
     * listener's own volume control is the wrong tool, because the setting
     * that suits one track hurts at the next. Every streaming service
     * normalizes by default for the same reason.
     *
     * The case against it is that a constant gain is still a multiplication,
     * so this is the first thing in BitChord that is *on* out of the box and
     * alters samples. Rather than hide that, the Audio Pipeline readout names
     * it: its Bit-exact row reports the first stage in the chain that is
     * altering samples, and switching this off is the first thing a listener
     * chasing an untouched signal would do.
     */
    val loudnessNormalization = MutableStateFlow(true)

    /** Skip loudness normalization while the active output is the phone's own speaker. */
    val loudnessOffOnSpeaker = MutableStateFlow(true)

    /**
     * Whether the listener wants the immersive mix on the connection in hand.
     *
     * The quality rung is the *only* thing that decides this. It used to be two
     * statements — a standalone "Dolby Atmos" switch, on by default, OR'd with
     * [AudioQuality.DOLBY] — and that combination was wrong in the way the
     * switch was designed to be convenient: with the switch on, choosing
     * **Lossless** still served Atmos. Lossless means the bit-exact stereo
     * ladder, up to hi-res; Atmos is E-AC-3, which is lossy, and it is a
     * different listen rather than a higher rung of the same one. A listener who
     * asked for lossless and got a spatial mix had no way to say otherwise —
     * the rung they picked was not the thing being honoured.
     *
     * So the switch is gone and the rung answers: [AudioQuality.DOLBY] asks for
     * Atmos first and falls back down the lossless ladder below it, and every
     * other rung — Lossless included — leaves Atmos out of the walk entirely.
     *
     * Callers still pair this with [DeviceCodecs.playsDolbyAtmos]; capability is
     * the phone's answer, not the listener's.
     */
    val wantsDolbyAtmos: Boolean
        get() = effectiveAudioQuality == AudioQuality.DOLBY

    /**
     * Widens stereo output via [com.music.bitchord.playback.SpatialAudioProcessor],
     * a stereo widening + cross-feed effect running inside ExoPlayer's own
     * pipeline. Not true object-based spatial audio — YouTube only ever hands
     * us a stereo stream, so there's no Atmos-style source to render.
     */
    val spatialAudio = MutableStateFlow(false)

    /** Haptic buzz on every liquid-glass interaction (nav, toggles, sliders, menus). */
    val liquidGlassHaptics = MutableStateFlow(true)

    /**
     * Hides the device status bar (clock, battery, notifications) while the
     * main player is open.
     *
     * Player-scoped, and off by default: the rest of the app is left alone,
     * so the bar is there everywhere but inside the player and nowhere in
     * both at once. The bar is taken off the player's own window rather than
     * the activity's — see
     * [com.music.bitchord.ui.theme.HideStatusBar] — so nothing outside the
     * player re-lays out when it comes and goes.
     */
    val hideStatusBarInPlayer = MutableStateFlow(false)

    /**
     * "Simulated Dolby Atmos": a widening DSP effect applied to ordinary
     * stereo (mid/side widening with the side channel high-passed so bass
     * stays centered). It is a *sound* effect, not a stream — the Atmos
     * quality rung already handles real object-based mixes — so it lives
     * beside [spatialAudio] and runs in the same DSP chain.
     *
     * On by default. Nothing about the effect itself is decided here — this
     * is the value a fresh install starts from, and the value a listener who
     * turns it off stays off at, because the switch is read from the stored
     * preference when there is one.
     */
    val simulatedAtmos = MutableStateFlow(true)

    /**
     * True software Dolby decoding on phones with no hardware Dolby decoder.
     *
     * Off by default: E-AC-3/JOC decoded on the CPU costs whole cores for as
     * long as it plays and will drain the battery. The quality rung still
     * chooses Atmos; this separate, warned opt-in says whether an unsupported
     * phone may spend that power on it. Hardware decoding never reads this.
     */
    val unsupportedDolbyAtmos = MutableStateFlow(false)

    /**
     * Apple Music Sing equivalent: how much of the center-mixed lead vocal to
     * remove, 0..1. 0 is off (bit-exact passthrough); 1 is a full
     * band-limited vocal cut. Applied inside ExoPlayer's pipeline by
     * [com.music.bitchord.playback.VocalCutProcessor], first in the chain so
     * the widening, EQ and levelling stages shape what's left rather than
     * fighting the removal.
     */
    val singLevel = MutableStateFlow(0f)

    /**
     * Which vocal remover Sing runs — see [SingMethod].
     *
     * Defaults to the current engine so an existing install changes nothing
     * until the listener picks something else. The other two are not
     * deprecated: each wins on some material, and the choice belongs to
     * whoever is listening.
     */
    val singMethod = MutableStateFlow(SingMethod.VOICE_GATE)

    fun setSingMethod(value: SingMethod) {
        singMethod.value = value
        prefs.edit().putString(KEY_SING_METHOD, value.name).apply()
    }

    /**
     * The app's own equaliser, master switch.
     *
     * Separate from the system equaliser row beside it, which is still there and
     * still opens the device's panel. The two stack rather than compete — this
     * one runs inside ExoPlayer before the sink, that one hangs off the audio
     * session after it — so someone who prefers their OEM's can leave this off
     * and lose nothing.
     */
    val equalizerEnabled = MutableStateFlow(false)

    /** Which tab is driving it. */
    val equalizerMode = MutableStateFlow(EqualizerMode.DYNAMIC)

    /** Tone pad, horizontal: warm at -5, bright at +5. */
    val equalizerToneX = MutableStateFlow(0)

    /** Tone pad, vertical: scooped at -5, mid-forward at +5. */
    val equalizerToneY = MutableStateFlow(0)

    /** Tone pad bandwidth: Broad when false, Focused when true. */
    val equalizerFocused = MutableStateFlow(false)

    /** Left/right trim, -1 hard left to +1 hard right. Applies to both tabs. */
    val equalizerBalance = MutableStateFlow(0f)

    /** The manual tab's seven gains, in decibels, low to high. */
    val equalizerBands = MutableStateFlow(EqualizerPreset.FLAT.bands)

    /**
     * Which preset the bands currently are, or [EqualizerPreset.CUSTOM].
     *
     * Derived from [equalizerBands] rather than independent of it — see
     * [setEqualizerBands] — so a slider dragged back to where a preset left it
     * makes the row say that preset's name again instead of "Custom" forever.
     */
    val equalizerPreset = MutableStateFlow(EqualizerPreset.FLAT)

    // ---- JamesDSP ---------------------------------------------------------
    //
    // A second, native tone/space stage after BitChord's own equaliser. It is
    // deliberately opt-in and neutral by default: bass, widening, tube drive
    // and reverb all start at zero, so turning the engine on alone does not
    // change the sound beyond its final safety limiter. See
    // `JamesDspProcessor` for why this runs in-process rather than capturing
    // the audio session.
    val jamesDspEnabled = MutableStateFlow(false)

    /** Auto bass boost, 0..15 dB. Zero means the effect is bypassed. */
    val jamesDspBassGainDb = MutableStateFlow(0f)

    /** Stereo widening, 0 or 20..80. Zero means bypassed. */
    val jamesDspStereoLevel = MutableStateFlow(0f)

    /** Vacuum-tube harmonic drive, 0..100. Zero means bypassed. */
    val jamesDspTubeLevel = MutableStateFlow(0f)

    /** -1 is off; otherwise an SF2 reverb preset index (0..18). */
    val jamesDspReverbPreset = MutableStateFlow(-1)

    /** Pre-level trim, -15..+15 dB. */
    val jamesDspPreGainDb = MutableStateFlow(0f)

    /** Final limiter, at -1 dBFS. Off leaves only the engine's 0 dB clamp. */
    val jamesDspLimiter = MutableStateFlow(true)

    val playbackSpeed = MutableStateFlow(1.0f)
    val themeMode = MutableStateFlow(ThemeMode.DARK)

    /** Which shell the app wears — see [AppUi]. Defaults to the modern UI. */
    val appUi = MutableStateFlow(AppUi.BITCHORD)

    /** Keep playing similar music once the queue runs out. */
    val autoplay = MutableStateFlow(true)

    // ---- Now Playing customisation ---------------------------------------
    //
    // Null means "follow the artwork", which is the behaviour the player has
    // always had. A stored ARGB value pins one role; the three roles are kept
    // apart so a listener can recolour the transport without also recolouring
    // the title or the scrubber.
    val playerAccentColor = MutableStateFlow<Int?>(null)
    val playerSeekbarColor = MutableStateFlow<Int?>(null)
    val playerTextColor = MutableStateFlow<Int?>(null)

    /** The one-line lyric above the scrubber; null follows the artwork ink. */
    val playerLyricsColor = MutableStateFlow<Int?>(null)

    /**
     * The lyrics panel's own controls — the translate, romanize and sing discs.
     * Null follows the artwork ink, like the rest of the player's controls.
     */
    val playerLyricsButtonsColor = MutableStateFlow<Int?>(null)

    /**
     * The line above the scrubber that says where the lyrics came from.
     * Null follows the artwork ink.
     */
    val playerLyricsSourceColor = MutableStateFlow<Int?>(null)

    /**
     * How round the transport glyphs' corners are, 0 (sharp) to 1 (soft).
     *
     * The play triangle and both skip arrows are drawn from polygons, so the
     * corner radius can follow this value instead of being baked into a vector.
     * Kept below 1 by default: the reference shape is a fill, not a lozenge.
     */
    val transportSmoothness = MutableStateFlow(DEFAULT_TRANSPORT_SMOOTHNESS)

    /** Most recently picked colours, newest first, shared by all three roles. */
    val recentPlayerColors = MutableStateFlow<List<Int>>(emptyList())

    /**
     * Home shelf titles in the listener's order. Titles not present in the
     * feed are ignored; shelves missing from the list keep their feed order
     * after the ones that are listed. Empty means "leave YouTube's order".
     *
     * The order is the feed's order, not the screen's: the shelves are
     * published in it, so a row moved to the top is loaded at the top.
     */
    val homeShelfOrder = MutableStateFlow<List<String>>(emptyList())

    /**
     * Home shelves the listener has hidden, by title.
     *
     * A hidden shelf is not on the page at all — it is not rendered and not
     * loaded — so the feed it would have brought is not fetched either. The
     * title is the one the feed gave the shelf, so a shelf YouTube renames
     * comes back on its own.
     */
    val hiddenHomeShelves = MutableStateFlow<Set<String>>(emptySet())

    /** Never play a track YouTube has labelled as generated with AI. */
    val blockAiMusic = MutableStateFlow(false)

    /** Whether the queue is held in shuffled order (Mix button). */
    val shuffleEnabled = MutableStateFlow(false)

    /** Repeat mode for the player — Off, All, or One. */
    val repeatMode = MutableStateFlow(Player.REPEAT_MODE_OFF)

    /** Put the playing track's codec, bitrate and sample rate on the player. */
    val showNerdStats = MutableStateFlow(false)

    /**
     * The "Best Part" button on the player's artwork, which skips to the part of
     * the song listeners replay most. On unless turned off.
     */
    val showBestPart = MutableStateFlow(true)

    /** Freezes the main player's mesh gradient instead of letting it drift/crossfade. */
    val reduceAnimation = MutableStateFlow(false)

    /** Requests a sustained high-refresh UI. Off keeps Android's automatic policy. */
    val highPerformanceMode = MutableStateFlow(false)

    /** Preferred UI refresh rate while [highPerformanceMode] is enabled. */
    val performanceRefreshRate = MutableStateFlow(DEFAULT_PERFORMANCE_REFRESH_RATE)

    /** Stop playback when the app is swiped away from the recent apps screen. */
    val stopOnTaskRemoved = MutableStateFlow(true)

    /** Hides the volume slider on the main player, leaving the rest of the layout to reflow. */
    val hideVolumeBar = MutableStateFlow(false)

    /** Hides the "Playing from" / "Played by" caption at the top of the main player. */
    val hideSongStatus = MutableStateFlow(false)

    /** Swiping a song row plays it next instead of adding it to the end of the queue. */
    val swipeToPlayNext = MutableStateFlow(false)

    /** Once a song has been suggested or played this session, AutoPlay won't offer it again. */
    val dontRepeatSuggestions = MutableStateFlow(false)

    /**
     * Prefer the catalogue audio release when the selected result is a music
     * video. The video itself is still handed to the player first so its
     * metadata appears immediately while the catalogue match is resolved.
     */
    val preferMusicOnly = MutableStateFlow(false)

    /** Analyzes audio waveform/envelope to align matching playback moment between versions. */
    val smartVersionAlignment = MutableStateFlow(true)

    /** Drops haze blur (status bar, mini player, bottom fade, lyrics focus) for a solid-fill look. */
    val reduceDynamicBlur = MutableStateFlow(false)

    /** Real backdrop-sampled glass (blur, lens refraction) on the floating nav bar, Android 12+ only. */
    val liquidGlass = MutableStateFlow(false)

    /**
     * Convx's folding nav bar and inline search, default on wherever liquid
     * glass is enabled. Off keeps the previous glass bar and its top-bar
     * search field as the legacy layout; with liquid glass off the app keeps
     * its non-glass bars regardless of this value.
     */
    val foldingNavBar = MutableStateFlow(true)

    /**
     * Whether podcasts are part of the app at all.
     *
     * Off means off: the tab goes out of the navbar, the podcast shelves
     * ("Continue listening", "Liked podcasts", "Episodes for later") go off
     * the Home and Library pages, and the podcasts filter leaves the search
     * screen. Nothing is deleted — the shelves are still there when podcasts
     * come back, and the episodes already downloaded stay on the device.
     *
     * The switch is there for the listener who never wanted podcasts and
     * would rather not have the app carry them at all.
     */
    val podcastsEnabled = MutableStateFlow(true)

    /**
     * How strong the [liquidGlass] material is,
     * [MIN_LIQUID_GLASS_INTENSITY]..[MAX_LIQUID_GLASS_INTENSITY], multiplied
     * onto the glass engine's blur, refraction and vibrancy where the config
     * is provided (see [com.music.bitchord.MainActivity]). 1 is the engine's
     * own look; the floor is above zero because a zeroed blur and lens is
     * not subtle glass but the flat fill turning [liquidGlass] off already
     * paints. Also the performance lever: blur, lens and vibrancy are what a
     * glass frame costs to render, so a lower number is the low-end answer
     * to the sheet-swipe jank.
     */
    val liquidGlassIntensity = MutableStateFlow(1f)

    /**
     * Frosts the glass instead of refracting it, BitChord's "Better Performance
     * for Glass": the blur is deeper and the lens shader is skipped, for phones
     * the refraction is too much for. The bar's rim, shadow, tint and motion
     * all stay; only the lens goes. A Liquid Glass option, honoured only while
     * [liquidGlass] is on.
     */
    val glassPerformance = MutableStateFlow(false)

    /** Blurs unfocused lyric lines, keeping the active line sharp. */
    val lyricsBlur = MutableStateFlow(true)
    /**
     * Re-read a playing cover's frame often enough to follow it.
     *
     * On by default, because that is how the player has always behaved: the
     * wash behind an animated cover moves with the cover, and a listener who
     * has seen it move does not want it to step. The read is a copy of the
     * clip's texture off the GPU, and thirty of those a second is a real cost
     * on every frame the artwork plays — so this is the switch for the
     * listener who wants the cover followed and the battery kept. Off, the
     * backdrop and the ink still follow it, every few seconds.
     *
     * Off by default, as Zenith (a sibling BitChord fork) ships it: a still
     * of the cover, re-read now and then, is most of the look for a fraction
     * of the GPU readbacks. The live wash is the opt-in.
     */
    val liveBlur = MutableStateFlow(false)
    /**
     * Sample this process's CPU and the player's per-frame counters, and keep
     * a log that can be written out. Off by default and off in every sense:
     * no timer runs unless this is on.
     */
    val perfMonitor = MutableStateFlow(false)

    /** Draws the bloom behind lyrics and the shadow behind player text. */
    val textGlow = MutableStateFlow(true)

    /** Shows the current lyric line above the player's controls. */
    val showNowPlayingLyrics = MutableStateFlow(true)

    /**
     * Shows the Automix analysis line under the sleeve — "this song: … · next:
     * …", or why analysis is off for this one. Separate from
     * [showNerdStats] because the measured-stream line above it is a different
     * fact: someone can want the format readout without the next track's
     * analysis state beside it.
     */
    val showNextTrackStatus = MutableStateFlow(true)

    /** Shows "Upgrading quality" while a better copy is still being looked for. */
    val showUpgradeBadge = MutableStateFlow(true)

    /** Shows the "Lossless" badge once the stream decodes losslessly. */
    val showLosslessBadge = MutableStateFlow(true)

    /**
     * Whether the lossless badge may say "Hi-Res" rather than the plain
     * "Lossless" on high-resolution streams. Only consulted while
     * [showLosslessBadge] is on — a hidden badge has no wording to keep.
     */
    val showHiResBadge = MutableStateFlow(true)

    /** Positive values delay synced lyrics; negative values bring them forward. */
    val lyricsOffsetMs = MutableStateFlow(0)

    /**
     * Which language the lyrics translate button translates *into*.
     *
     * Blank — the default — means "whatever the app is set to", and is stored
     * as blank rather than resolved once: someone who has never touched this
     * has expressed no preference, and switching the app to Spanish should
     * carry their lyrics with it rather than leaving them on the English they
     * happened to be reading the day the setting was written.
     */
    val translationLanguage = MutableStateFlow("")

    /**
     * Plays a looping video behind the cover art on the player when one is
     * published for the track — Spotify's Canvas, Apple's motion artwork.
     *
     * Costs a video stream on top of the audio one and reaches three
     * services that have nothing to do with playback, so it stays a switch —
     * but it is the better default, and most tracks resolve to no canvas at
     * all. See [CanvasRepository][com.music.bitchord.data.canvas.CanvasRepository].
     */
    val animatedCanvas = MutableStateFlow(true)

    /**
     * Whether [animatedCanvas] is allowed to actually stream on a metered
     * connection, as distinct from the switch that turns the feature off
     * altogether.
     *
     * Off by default. A canvas clip loops for as long as its track plays,
     * and every loop past the first re-fetches the same few seconds of video
     * — see [CanvasCache][com.music.bitchord.data.canvas.CanvasCache] for why
     * that costs network at all rather than being answered from a buffer —
     * so a few-second clip behind a four-minute track on cellular is not a
     * flat video cost, it is that cost repeated dozens of times per song.
     * That is the shape of the reported 8GB day: still art costs nothing
     * here and stays up regardless of this setting.
     */
    val canvasOverCellular = MutableStateFlow(false)

    /** Automatically collapses the lower controls after Spotify Canvas settles. */
    val spotifyCanvasAutoHide = MutableStateFlow(true)

    /** Tries Spotify before Apple Music and the other animated-art providers. */
    val prioritizeSpotifyCanvas = MutableStateFlow(false)

    /**
     * Whether Spotify's Canvas is looked up at all.
     *
     * Off means the Spotify source is never asked, even as the last resort —
     * the other animated-art providers still are. The player itself never
     * shows a spinner for a missing canvas, so this is safe to leave off
     * indefinitely; it is not a temporary disable.
     */
    val spotifyCanvasEnabled = MutableStateFlow(true)

    /**
     * Blows the player's cover art out to a full-bleed banner running off the
     * top of the screen, rather than sitting it in a square card.
     *
     * The treatment motion artwork has always had, applied to still sleeves too.
     * Off restores the card: the sleeve keeps its corners, its shadow and its
     * shrink-while-paused, and only a clip goes full-bleed. Phones only either
     * way — see the hero notes in
     * [NowPlayingScreen][com.music.bitchord.ui.player.NowPlayingScreen].
     *
     * Defaults on, as it always did: the banner is this app's own layout and
     * the one its owner asked to keep — the sleeve experiment that briefly
     * flipped this default shipped smaller art, a full-screen mesh and wider
     * transport gaps, and was withdrawn the same day.
     */
    val fullBleedArtwork = MutableStateFlow(true)

    /**
     * Draws the album art a little smaller inside its card, so a little more of
     * the picture shows.
     *
     * Off by default: the picture fills the card and the card fills the
     * player's width. On, the picture keeps its proportions and sits inside the
     * card with a thin edge of the card's own colour around it — the way a
     * record sleeve looks with the print a little smaller than the paper.
     *
     * The card's own treatment is untouched by it: the rounded corners, the
     * shadow and the shrink while paused all stay, and the picture is simply
     * drawn smaller inside them.
     */
    val zoomOutAlbumArt = MutableStateFlow(false)

    /**
     * Shows the track's total length at the end of the player's scrubber,
     * in place of the time left. Off by default: the countdown is the
     * player's own look.
     */
    val showTotalDuration = MutableStateFlow(false)

    /**
     * The period last picked on the Replay page, which it opens on next time.
     * This year until one is picked. Device-local, like the listening it
     * charts — see [DEVICE_LOCAL].
     */
    val replayPeriod = MutableStateFlow(ReplayPeriod.DEFAULT)

    /**
     * Puts v1.5's backdrop back on the player: four quantised blobs drifting
     * behind the whole screen, rather than the artwork's own colours hung off
     * the sleeve's bottom edge.
     *
     * Off by default, because the current backdrop replaced it for two reasons
     * that have not gone away — see [ArtworkMesh][com.music.bitchord.ui.player.ArtworkMesh]
     * for the colour one (a cover that is nine-tenths black with a red stripe
     * comes back from the quantiser as a red screen) and
     * [ArtworkMeshBackdrop][com.music.bitchord.ui.player.ArtworkMeshBackdrop]
     * for the cost one (blobs that drift are a full-screen blur redrawn while
     * they move, where a mesh is drawn once per track and then composited).
     * Kept as a switch because people asked for the old look back, and neither
     * reason is one a listener has to agree with.
     */
    val legacyMeshGradient = MutableStateFlow(false)

    /** Restores the expanded player to the surface the listener left open. */
    val lastPlayerScreen = MutableStateFlow(LastPlayerScreen.MAIN)

    /**
     * Time-synced lyrics on the player, lit up as they are sung.
     *
     * On by default — it is most of the point of the player screen — but it
     * reaches third-party lyric databases for every track played, so it stays
     * a switch, and [lyricsSources] narrows which of them get asked.
     */
    val syncedLyrics = MutableStateFlow(true)

    /** The databases [syncedLyrics] may ask. Empty is the same as off. */
    val lyricsSources = MutableStateFlow(LyricsSource.offered.toSet())

    /**
     * The order [lyricsSources] are asked in — see [LyricsRepository][com.music.bitchord.data.lyrics.LyricsRepository]:
     * every enabled source is asked at once, but a higher-priority one still
     * pending is never preempted by a lower one that happened to answer first.
     * Reordered from Settings, so this is a full permutation of
     * [LyricsSource.offered] rather than a subset — enabling and ordering are
     * independent choices.
     */
    val lyricsSourceOrder = MutableStateFlow<List<LyricsSource>>(LyricsSource.offered)

    /**
     * Off, the highest-priority source to answer at all is taken as the
     * lyrics, word-synced or not. On, a merely line-synced answer is held as
     * a fallback while the rest of [lyricsSourceOrder] is still checked for a
     * word-synced one — worth the extra network calls to some, not to others,
     * which is why it defaults off rather than being how [LyricsRepository]
     * always behaved.
     */
    val prioritizeSyllableSync = MutableStateFlow(false)

    /** User-issued credential required by api.paxsenix.org. */
    val paxSenixApiKey = MutableStateFlow("")

    /**
     * Disk budget for cached audio. [AudioCache][com.music.bitchord.playback.AudioCache] evicts past it.
     * [UNLIMITED_CACHE_LIMIT_BYTES] means no ceiling of the app's own.
     */
    val audioCacheLimitBytes = MutableStateFlow(DEFAULT_CACHE_LIMIT_BYTES)

    /**
     * Whether Library's "On device" shelf carries the Cached songs folder —
     * the YouTube and JioSaavn tracks the song cache is holding. Off by
     * default: the cache is an implementation detail most people never need
     * to look inside.
     */
    val showCacheFolder = MutableStateFlow(false)

    // -- Replay --------------------------------------------------------------

    /**
     * Whether Replay may work out a genre chart.
     *
     * Its own switch because it is the one part of Replay that isn't purely
     * local: everything else on that page is counted on this device and never
     * leaves it, while a genre has to be looked up by artist name — see
     * [ArtistFacts][com.music.bitchord.data.stats.ArtistFacts]. On by default,
     * since it sends a name and nothing else and the answer is what makes a
     * quarter of the page exist; off, the genre chart simply isn't drawn.
     */
    val replayGenres = MutableStateFlow(true)

    // -- Library -------------------------------------------------------------

    /** Hides short clips, recorder output and non-music formats from Local Music. */
    val filterNonMusicAudio = MutableStateFlow(true)

    val localMusicSort = MutableStateFlow(LocalMusicSort.TITLE_ASC)
    val downloadedMusicSort = MutableStateFlow(LocalMusicSort.TITLE_ASC)
    val localMusicViewType = MutableStateFlow(LibraryViewType.LIST)
    val downloadedMusicViewType = MutableStateFlow(LibraryViewType.LIST)
    /** Layout used by the Recents shelf on Play; compact tracks are the default. */
    val homeRecentsViewType = MutableStateFlow(LibraryViewType.LIST)

    /**
     * The Library's Playlists shelf as a row of cards or as a list of rows.
     *
     * A grid of covers says nothing about how many tracks are in a playlist
     * or when it was last touched, and a listener with thirty playlists wants
     * to read the names rather than look at thirty squares.
     */
    val libraryPlaylistsViewType = MutableStateFlow(LibraryViewType.GRID)

    /**
     * Whether the synthetic Flow card is offered on Home.
     *
     * The Flow feature itself is untouched: this hides only the Home entry, so
     * the Flow route and an in-progress mix survive turning the card off.
     * Quick Picks is deliberately not part of this switch.
     */
    val homeFlowVisible = MutableStateFlow(true)

    /**
     * Whether the Replay card is shown on Home.
     *
     * The same switch as [homeFlowVisible] and for the same reason: Replay
     * is a card in the top row, and a listener who never opens it should not
     * have to look at it. Turning it off hides the card only — Replay itself,
     * and everything saved in it, are untouched.
     */
    val homeReplayVisible = MutableStateFlow(true)

    /**
     * Artists the listener has hidden, encoded as `<identity>\t<display name>`.
     *
     * An identity is the artist's own channel id when a row carried one, or the
     * normalised name when it didn't — never both, so hiding the same act from a
     * song, a search row and an artist page collapses to one entry. The display
     * name is kept beside it so the settings list can say who was hidden
     * without a network lookup.
     */
    val blockedArtists = MutableStateFlow<Set<String>>(emptySet())

    /** Every identity currently hidden, for cheap membership tests. */
    private val blockedArtistKeys: Set<String>
        get() = blockedArtists.value.mapTo(HashSet()) { it.substringBefore('\t') }

    fun blockArtist(artistId: String?, name: String?) {
        val entry = artistEntry(artistId, name) ?: return
        blockedArtists.value = blockedArtists.value + entry
        prefs.edit().putStringSet(KEY_BLOCKED_ARTISTS, blockedArtists.value).apply()
    }

    fun unblockArtist(entry: String) {
        blockedArtists.value = blockedArtists.value - entry
        prefs.edit().putStringSet(KEY_BLOCKED_ARTISTS, blockedArtists.value).apply()
    }

    fun isArtistBlocked(artistId: String?, name: String?): Boolean {
        val keys = blockedArtistKeys
        if (keys.isEmpty()) return false
        if (!artistId.isNullOrBlank() && "id:$artistId" in keys) return true
        val normalized = normalizeArtistName(name) ?: return false
        return "name:$normalized" in keys
    }

    /**
     * Where a settings page was left, in pixels.
     *
     * The settings screen is long — some of its pages are a screenful and a
     * half — and it is a page the listener goes into, changes one thing and
     * comes back to. Opening it at the top every time meant finding the same
     * row again after every visit, which on the pages with the most rows in
     * them was most of the work.
     *
     * Kept per page rather than as one offset: the index and each category
     * are different lists, and an offset that belonged to one of them means
     * nothing in another.
     */
    fun settingsScrollOffset(page: String): Int {
        if (!::prefs.isInitialized) return 0
        return runCatching {
            prefs.getInt(KEY_SETTINGS_SCROLL_PREFIX + page, 0)
        }.getOrDefault(0).coerceAtLeast(0)
    }

    /** Remembers where a settings page was left — see [settingsScrollOffset]. */
    fun saveSettingsScrollOffset(page: String, offset: Int) {
        if (!::prefs.isInitialized) return
        prefs.edit()
            .putInt(KEY_SETTINGS_SCROLL_PREFIX + page, offset.coerceAtLeast(0))
            .apply()
    }

    /** True when any credit on [song] is hidden, including a collaboration. */
    fun isSongBlocked(song: Song): Boolean {
        // isSongAi covers both YouTube's own disclosure and the listener's
        // marks, so a strict build has one definition of "AI track" rather
        // than two that can disagree.
        if (blockAiMusic.value && isSongAi(song)) return true
        if (blockedArtists.value.isEmpty()) return false
        if (isArtistBlocked(song.artistId, song.artist)) return true
        if (song.artists.any { isArtistBlocked(it.browseId, it.name) }) return true
        // A byline that never linked its artists still names them.
        return song.artist.split(CREDIT_ARTIST_SEPARATOR).any {
            isArtistBlocked(null, it)
        }
    }

    /**
     * Acts the listener has marked as AI-generated.
     *
     * YouTube's disclosure never reaches the clients BitChord reads: the live
     * WEB_REMIX search rows and player-overlay payloads for known AI acts
     * (Xania Monet, Blue Monroe) contain no marker at all, so
     * [GenAiDisclosure] can only ever be a bonus for the day YouTube starts
     * sending one. This list is what makes the strict switch mean something —
     * marking an act once flags every track it is credited on, and strict mode
     * refuses to queue them. Same entry format as [blockedArtists], so identity
     * matching stays in one place.
     */
    val aiArtists = MutableStateFlow<Set<String>>(emptySet())

    private val aiArtistKeys: Set<String>
        get() = aiArtists.value.mapTo(HashSet()) { it.substringBefore('\t') }

    /** Marks the act as AI, or clears the mark. One call, so the menu can't drift. */
    fun toggleArtistAi(artistId: String?, name: String?) {
        val entry = artistEntry(artistId, name) ?: return
        aiArtists.value = if (entry in aiArtists.value) {
            aiArtists.value - entry
        } else {
            aiArtists.value + entry
        }
        prefs.edit().putStringSet(KEY_AI_ARTISTS, aiArtists.value).apply()
    }

    fun isArtistAi(artistId: String?, name: String?): Boolean {
        val keys = aiArtistKeys
        if (keys.isEmpty()) return false
        if (!artistId.isNullOrBlank() && "id:$artistId" in keys) return true
        val normalized = normalizeArtistName(name) ?: return false
        if ("name:$normalized" in keys) return true
        // The artist page is the natural place to mark an act, and it always
        // supplies a channel id, so the stored key is usually `id:`. Songs from
        // a radio or `next` do not always carry that id. Fall back to the
        // display name kept beside every key, or a marked act would only be
        // filtered on the surfaces that happened to include the channel.
        return aiArtists.value.any { entry ->
            normalizeArtistName(entry.substringAfter('\t', "")) == normalized
        }
    }

    /** True when the track, or any act credited on it, is known to be AI. */
    fun isSongAi(song: Song): Boolean {
        if (song.genAi == com.music.bitchord.data.model.GenAiDisclosure.FULLY ||
            song.genAi == com.music.bitchord.data.model.GenAiDisclosure.PARTLY
        ) return true
        if (aiArtists.value.isEmpty()) return false
        if (isArtistAi(song.artistId, song.artist)) return true
        if (song.artists.any { isArtistAi(it.browseId, it.name) }) return true
        return song.artist.split(CREDIT_ARTIST_SEPARATOR).any { isArtistAi(null, it) }
    }

    /** What the settings list shows for one stored entry. */
    fun blockedArtistName(entry: String): String =
        entry.substringAfter('\t', entry.substringAfter(':'))

    private fun artistEntry(artistId: String?, name: String?): String? {
        if (!artistId.isNullOrBlank()) return "id:$artistId\t${name.orEmpty().cleanArtistName()}"
        val normalized = normalizeArtistName(name) ?: return null
        return "name:$normalized\t${name.orEmpty().cleanArtistName()}"
    }

    private fun normalizeArtistName(name: String?): String? =
        name?.trim()?.lowercase(Locale.ROOT)?.replace(Regex("\\s+"), " ")?.takeIf { it.isNotEmpty() }

    private fun String.cleanArtistName(): String =
        replace('\t', ' ').replace('\n', ' ').trim()

    private val CREDIT_ARTIST_SEPARATOR = Regex(
        """,\s*|\s*&\s*|\s+(?:x|and|feat\.?|ft\.?|with)\s+""",
        RegexOption.IGNORE_CASE,
    )

    val librarySort = MutableStateFlow(LibrarySort.DEFAULT)

    /**
     * Whether the Replay cards sit at the head of the Library. Off by default:
     * Replay now leads Home's Top Picks, so the Library row is optional rather
     * than the first thing every visit starts with.
     */
    val libraryReplayVisible = MutableStateFlow(false)

    /**
     * Each album/playlist page's track-list order, keyed by browse id —
     * Spotify-style, every page keeps its own. A page never touched reads as
     * [SongSort.DEFAULT].
     */
    val detailSongSorts = MutableStateFlow<Map<String, SongSort>>(emptyMap())

    /** Empty means every MediaStore folder; otherwise this is a persisted SAF tree URI. */
    val localMusicFolderUri = MutableStateFlow("")

    // -- WebDAV ------------------------------------------------------------

    /**
     * Remote music library over WebDAV (e.g. Nextcloud's Music folder).
     *
     * The URL and username live in plain prefs like every other setting; the
     * password is mirrored out of [AuthStore] so it stays encrypted at rest
     * and out of backup exports — see [exportPrefs]. Empty URL means
     * unconfigured, and the library simply reads as empty.
     */
    val webdavUrl = MutableStateFlow("")
    val webdavUsername = MutableStateFlow("")
    val webdavPassword = MutableStateFlow("")

    // -- SMB ---------------------------------------------------------------

    /**
     * Remote music library on an SMB file share (a NAS, a Windows box).
     *
     * Stored like the WebDAV settings: host, share, base folder and username
     * in plain prefs, the password mirrored out of [AuthStore] so it stays
     * encrypted at rest and out of backup exports. Empty host or share means
     * unconfigured, and the library simply reads as empty.
     */
    val smbHost = MutableStateFlow("")
    val smbShare = MutableStateFlow("")
    val smbBasePath = MutableStateFlow("")
    val smbUsername = MutableStateFlow("")
    val smbPassword = MutableStateFlow("")

    /**
     * Browse ids of the playlists pinned to the top of the Library tab, in the
     * order they were pinned.
     *
     * A [List] rather than a [Set]: pin order is part of what a pin means here —
     * the whole point is a small, hand-picked front row, and a set would leave
     * that order to hash iteration. Capped at [MAX_PINNED_PLAYLISTS] by
     * [togglePinnedPlaylist], the only way this is ever written.
     */
    val pinnedPlaylists = MutableStateFlow<List<String>>(emptyList())

    /** How many playlists [pinnedPlaylists] can hold at once. */
    const val MAX_PINNED_PLAYLISTS = 5

    // -- Scrobbling ------------------------------------------------------

    /** One release gate shared by the settings UI and the playback service. */
    val scrobblingAvailable = true

    val lastfmEnabled = MutableStateFlow(false)
    val lastfmUsername = MutableStateFlow("")
    val lastfmSessionKey = MutableStateFlow("")
    val lastfmApiKey = MutableStateFlow("")
    val lastfmSecret = MutableStateFlow("")
    val lastfmEndpoint = MutableStateFlow("")
    val lastfmScrobbleEnabled = MutableStateFlow(false)
    val lastfmNowPlaying = MutableStateFlow(false)
    val lastfmPrimaryArtistOnly = MutableStateFlow(false)
    val scrobbleMinDuration = MutableStateFlow(30)
    val scrobbleDelayPercent = MutableStateFlow(0.5f)
    val scrobbleDelaySeconds = MutableStateFlow(180)
    val listenBrainzEnabled = MutableStateFlow(false)
    val listenBrainzToken = MutableStateFlow("")
    val listenBrainzPrimaryArtistOnly = MutableStateFlow(false)
    val spotifySpdcToken = MutableStateFlow("")

    /**
     * Active Spotify cookie and its monotonic session generation.
     * Two stamps are equal only while the same Spotify session remains active;
     * switching away and back (A -> B -> A or A -> signed out -> A) advances
     * [generation] so stale in-flight fetches and cached cards are rejected.
     */
    data class SpotifySessionStamp(val token: String?, val generation: Long)

    private val spotifySessionLock = Any()
    @Volatile private var spotifySessionGenerationValue = 0L
    @Volatile private var lastObservedSpotifyCookie: String? = null

    fun <T> withSpotifySessionLock(block: (SpotifySessionStamp) -> T): T =
        synchronized(spotifySessionLock) {
            val current = spotifySpdcToken.value.takeIf { it.isNotBlank() }
            if (lastObservedSpotifyCookie != current) {
                lastObservedSpotifyCookie = current
                spotifySessionGenerationValue++
            }
            block(SpotifySessionStamp(current, spotifySessionGenerationValue))
        }

    fun spotifySessionStamp(): SpotifySessionStamp = withSpotifySessionLock { it }

    fun <T> whileSpotifySession(stamp: SpotifySessionStamp, block: () -> T): T? =
        withSpotifySessionLock { live ->
            if (live == stamp) block() else null
        }

    // -- Discord Rich Presence -------------------------------------------

    /**
     * The connected Discord account's token, mirrored out of [AuthStore] so
     * [PlaybackService][com.music.bitchord.playback.PlaybackService] can pick
     * up a login without polling for one. Empty means not connected.
     *
     * Only the mirror is here — the persisted copy is encrypted, because unlike
     * a scrobbler key this one is the account itself.
     */
    val discordToken = MutableStateFlow("")

    /**
     * Who the token belongs to, cached at login. Kept so the settings screen
     * can show the account without a round trip every time it opens, and can
     * still show it offline.
     */
    val discordUsername = MutableStateFlow("")
    val discordName = MutableStateFlow("")
    val discordAvatar = MutableStateFlow("")

    val discordRpcEnabled = MutableStateFlow(true)

    /** Put the track title on the bold profile line, in place of the artist. */
    val discordUseDetails = MutableStateFlow(false)

    /** Show measured Hi-Res, Lossless, or Dolby specs on the presence card. */
    val discordShowAudioQuality = MutableStateFlow(true)

    /** Reveals the presence-shape controls: status, activity type/name, buttons. */
    val discordAdvancedMode = MutableStateFlow(false)

    val discordStatus = MutableStateFlow("online")
    val discordActivityType = MutableStateFlow("listening")

    /** Overrides the "Listening to ___" line; empty means the app's own name. */
    val discordActivityName = MutableStateFlow("")

    val discordButton1Text = MutableStateFlow("")
    val discordButton1Url = MutableStateFlow("")
    val discordButton1Visible = MutableStateFlow(true)
    val discordButton2Text = MutableStateFlow("")
    val discordButton2Url = MutableStateFlow("")
    val discordButton2Visible = MutableStateFlow(true)

    /** The notice about what connecting an account actually does has been read. */
    val discordInfoDismissed = MutableStateFlow(false)

    /** Published by PlaybackService so the UI can open the system equalizer. */
    val audioSessionId = MutableStateFlow(0)

    /**
     * True only while a Automix transition that is actually *mixing* is
     * audible — one that beat-matched, cued the incoming track into its
     * arrangement, or rode a filter.
     *
     * Deliberately not "a crossfade is running". The fallback case, where
     * neither track was analysed in time and the incoming one starts from 0:00
     * under a plain equal-power fade, is exactly what this must stay dark for:
     * the whole point is that seeing it means the analysis landed and did
     * something a plain crossfade could not.
     */
    val smartMixInProgress = MutableStateFlow(false)

    /**
     * The Automix blend in flight — its progress and the beat it runs on — or
     * null between blends. Published by the crossfade controller every fade
     * tick; read it in draw, not in composition.
     */
    val smartMixBlend = MutableStateFlow<MixBlend?>(null)

    /** The Automix blend in flight laid out for the mix popup, or null between blends. */
    val smartMixView = MutableStateFlow<MixTransitionView?>(null)

    /** How far through [smartMixView]'s blend playback is, 0..1. Read it in draw. */
    val smartMixProgress = MutableStateFlow(0f)

    /**
     * The *next* Automix transition laid out for the mix popup, as the plan
     * stands right now — for a popup opened by hand from the player's menu
     * between blends. Only published while [mixViewOpen], and null whenever
     * [smartMixView] has a blend to show instead.
     */
    val smartMixPreview = MutableStateFlow<MixTransitionView?>(null)

    /** The mix popup is up. Written by the player; tells the crossfade controller someone is looking. */
    val mixViewOpen = MutableStateFlow(false)

    /**
     * True while a version switch is fetching and analysing the other cut
     * before playback actually moves. Drains into the loading bar drawn along
     * the scrubber itself — `ThinSlider.loading` — so the wait reads as work
     * in progress rather than as a player frozen on a version that is about to
     * change, and lights the toggle button's spinner through the half of the
     * switch that has nothing else showing.
     */
    val versionAlignmentInProgress = MutableStateFlow(false)

    /**
     * How much of the *upcoming* transition has been analysed, for stats for
     * nerds. Published by the crossfade controller, which is the only thing
     * that knows which two tracks the next transition is between.
     */
    val smartAnalysis = MutableStateFlow(SmartAnalysis())

    /**
     * Where on the *playing* track the next transition is planned to happen, as
     * fractions of its duration, or null when there is nothing worth drawing.
     *
     * Only published once both tracks are measured. Before that the planner is
     * still working from a fallback window that moves as evidence arrives, and
     * a marker that slides around the bar would be worse than no marker.
     */
    val smartTransitionWindow = MutableStateFlow<TransitionWindow?>(null)

    /**
     * Whether a stream can be started right now.
     *
     * Starts `true` and is only taken down after [NETWORK_LOST_GRACE_MS] with
     * no network, because the question it answers is *which copy of a track to
     * play*, and the two failure modes are not symmetric. Streaming when the
     * network is actually gone is recoverable — the player's stream fallback
     * swaps in the downloaded file and playback carries on. Playing a stale
     * local copy when the network was there is not recoverable and is not even
     * visible: it just sounds like the quality upgrade that never happened.
     */
    /** How long a network may be gone before the player stops streaming. */
    private const val NETWORK_LOST_GRACE_MS = 750L
    private val streamingAvailableFlow = MutableStateFlow(true)

    /** Owns the delayed offline verdict; see [watchConnection]. */
    private val networkScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /**
     * Whether the listener asked for offline playback, whatever the radio says.
     *
     * A switch, not a mode that resolves itself: on stays on until it is turned
     * off, network or no network. It exists for the case the detector cannot
     * know about — a device with a working network and no internet behind it,
     * which looks identical to being online right up until a stream fails.
     */
    private val offlineModeFlow = MutableStateFlow(false)
    val offlineMode: StateFlow<Boolean> = offlineModeFlow.asStateFlow()

    /**
     * The one answer the player asks: are we offline?
     *
     * True when the switch is on, or when no network has been there for the
     * grace period. Neither is sufficient alone: the switch does not know
     * whether the internet is reachable, and the detector does not know what
     * was asked for. Putting them here means no caller has to remember both.
     */
    val effectiveOffline: StateFlow<Boolean> =
        combine(offlineModeFlow, streamingAvailableFlow) { manual, streaming -> manual || !streaming }
            .stateIn(networkScope, SharingStarted.Eagerly, false)

    /**
     * Whether the songs on the device are upgraded right now.
     *
     * The listener's own answer and the app's ability to act on it, in that
     * order: an upgrade is a fetch, so an app that is offline — because the
     * switch says so or because nothing has been reachable for a while —
     * cannot make one, and a switch left on says nothing about what is
     * possible.
     *
     * The listener's answer is kept while it is off. Coming back online
     * restores the upgrade; it does not silently turn a switch the listener
     * had deliberately turned off back on, and it does not quietly forget one
     * they had turned on.
     */
    val effectiveAutoUpgradeLocalStorage: StateFlow<Boolean> =
        combine(autoUpgradeLocalStorage, effectiveOffline) { requested, offline ->
            autoUpgradeLocalStorageAllowed(requested, offline)
        }.stateIn(networkScope, SharingStarted.Eagerly, true)

    /**
     * Whether the songs on the device may be upgraded, given the listener's
     * answer and whether the app is offline.
     *
     * Spelled out as its own function so the rule can be read — and tested —
     * on its own. An upgrade is a fetch, so offline mode turns it off
     * whatever the listener said, and the listener's answer is kept for when
     * the network comes back rather than being overwritten by it.
     */
    fun autoUpgradeLocalStorageAllowed(requested: Boolean, offline: Boolean): Boolean =
        requested && !offline

    fun setOfflineMode(value: Boolean) {
        if (offlineModeFlow.value == value) return
        offlineModeFlow.value = value
        if (::prefs.isInitialized) prefs.edit().putBoolean(KEY_OFFLINE_MODE, value).apply()
    }
    val streamingAvailable: StateFlow<Boolean> = streamingAvailableFlow.asStateFlow()

    /** The ceiling that applies to a stream started right now. */
    val effectiveAudioQuality: AudioQuality
        get() = if (meteredConnection.value == true) {
            audioQualityCellular.value
        } else {
            audioQualityWifi.value
        }

    /**
     * Whether a download may start on the connection in hand.
     *
     * A null [meteredConnection] means there is no active network, and that is
     * deliberately allowed through: a download with nothing to download over
     * fails on the network and says so, which is true, where refusing it here
     * would blame a Wi-Fi setting for an outage.
     *
     * Offline mode is not that case. Offline mode is not "there is no network"
     * — it is the listener saying that nothing may leave the device — so a
     * download asked for in it is refused outright rather than started and
     * left to fail. The refusal is the truth: there is nowhere to fetch it
     * from, and a row that spins forever is a worse answer than one that says
     * so.
     */
    val downloadsAllowedNow: Boolean
        get() {
            if (effectiveOffline.value) return false
            return !wifiOnlyDownloads.value || meteredConnection.value != true
        }

    /**
     * [authStore] is the application's own, passed in rather than opened again:
     * each open of the encrypted store is a keystore round trip, and a second
     * one here was a measurable slice of cold start.
     */
    /**
     * Whether Android classifies this device as low-RAM, read once at startup.
     *
     * Used only as the default for the motion and blur switches, so the app
     * arrives already lean on hardware that cannot afford to draw it — and a
     * listener who wants the effects back still can, because an explicit choice
     * written to disk always wins over this.
     */
    private var lowEndDevice = false

    fun init(context: Context, authStore: AuthStore) {
        prefs = context.getSharedPreferences("bitchord_settings", Context.MODE_PRIVATE)
        this.authStore = authStore
        lowEndDevice = runCatching {
            context.getSystemService(ActivityManager::class.java)?.isLowRamDevice == true
        }.getOrDefault(false)
        com.music.bitchord.data.spotify.LocalPlaylistStore.init(context)
        // Once, on the first launch with BitChord's Automix engine: the old
        // engine's analysis store and profiles go, and its engine switch with
        // them. Before [readAll], so nothing reads a key that is on its way out.
        com.music.bitchord.playback.smart.AutomixMigration.run(prefs, context.filesDir)
        readAll()
        watchConnection(context)
        // The offline verdict, published to the one place every request in the
        // app goes through — see [com.music.bitchord.data.NetworkPolicy].
        //
        // This is what makes offline mode mean *zero* internet access rather
        // than "the subsystems that remembered to check": the switch is on, or
        // the network has gone, and from that moment not one request leaves
        // the device — not the player's, not the library's, not the lyrics
        // provider's, not the scrobbler's.
        //
        // The collected value only says *that* the verdict changed: it was
        // captured before this coroutine ran, and [readAll] may have written a
        // newer one since. Applying it could reopen the network an import had
        // just closed, so the verdict is recomputed from its sources instead.
        networkScope.launch {
            effectiveOffline.collect { publishOffline() }
        }
    }

    private val offlinePublishLock = Any()

    /**
     * Writes the offline verdict to [com.music.bitchord.data.NetworkPolicy],
     * read off the switch and the detector as they are now.
     *
     * The one writer of it, and under a lock: two writers that each read the
     * sources then write could land in the other order, the stale answer
     * last. Under the lock the later write always reads the sources later,
     * and a source that changes after it wakes [effectiveOffline]'s collector
     * to publish again. Two volatile reads and an uncontended lock.
     */
    @androidx.annotation.VisibleForTesting
    internal fun publishOffline() {
        synchronized(offlinePublishLock) {
            com.music.bitchord.data.NetworkPolicy.offline =
                offlineModeFlow.value || !streamingAvailableFlow.value
        }
    }

    /**
     * Re-reads every setting off disk.
     *
     * The one caller is an import ([Backup][com.music.bitchord.data.stats.Backup]),
     * which writes the whole preference file underneath these flows. Nothing
     * else in the app changes a preference without going through the setter
     * beside it, so nothing else has a reason to ask.
     *
     * Deliberately not re-registering the network callback: that watches the
     * device, not the preferences, and a second one would have both firing.
     */
    fun reload() {
        if (!this::prefs.isInitialized) return
        val premiumAudio = youtubePremiumAudio.value
        readAll()
        // A restore that flips it leaves URLs picked under the old route.
        if (youtubePremiumAudio.value != premiumAudio) StreamResolver.forgetResolved()
    }

    private fun readAll() {
        // First, and straight to the network layer too: an import that turns
        // Automix on also wakes the model download, which must already be
        // refused if the backup was taken in offline mode. The flow alone
        // reaches [NetworkPolicy] a coroutine hop later, through
        // [effectiveOffline].
        offlineModeFlow.value =
            runCatching { prefs.getBoolean(KEY_OFFLINE_MODE, false) }.getOrDefault(false)
        publishOffline()
        migrateSingleQuality()
        audioQualityWifi.value = readQuality(KEY_QUALITY_WIFI)
        audioQualityCellular.value = readQuality(KEY_QUALITY_CELLULAR)
        upgradeLengthSlackSeconds.value = prefs.getInt(
            KEY_UPGRADE_LENGTH_SLACK_SECONDS,
            DEFAULT_UPGRADE_LENGTH_SLACK_SECONDS,
        ).coerceIn(MIN_UPGRADE_LENGTH_SLACK_SECONDS, MAX_UPGRADE_LENGTH_SLACK_SECONDS)
        migrateDownloadQuality()
        downloadQuality.value = readDownloadQuality()
        wifiOnlyDownloads.value = prefs.getBoolean(KEY_WIFI_ONLY_DOWNLOADS, true)
        exportDownloads.value = prefs.getBoolean(KEY_EXPORT_DOWNLOADS, false)
        downloadLikedSongs.value = prefs.getBoolean(KEY_DOWNLOAD_LIKED_SONGS, false)
        crossfadeSeconds.value = prefs.getInt(KEY_CROSSFADE, 0)
        val smartFadeWas = smartFadeEnabled.value
        smartFadeEnabled.value = prefs.getBoolean(KEY_SMART_FADE, false)
        // A reload keeps the cutoffs the setters fenced, and fences again
        // exactly where a setter would have: a switch, or AutoMix itself,
        // that the reload turns over.
        val artwork = _autoMixArtwork.value
        // Guarded as the offline switch is: a backup can carry any type under
        // these keys, and an unguarded read would throw at every launch.
        val art = runCatching { prefs.getBoolean(KEY_AUTOMIX_ART_TRANSITION, false) }.getOrDefault(false)
        val mini = runCatching { prefs.getBoolean(KEY_AUTOMIX_MINI_ART_TRANSITION, false) }.getOrDefault(false)
        val smartFadeTurned = smartFadeWas != smartFadeEnabled.value
        _autoMixArtwork.value = artwork.copy(
            artTransition = art,
            miniPlayerTransition = mini,
            skipArtworkThrough = if (smartFadeTurned || art != artwork.artTransition) {
                artworkCutoff(artwork.skipArtworkThrough)
            } else {
                artwork.skipArtworkThrough
            },
            skipMiniThrough = if (smartFadeTurned || mini != artwork.miniPlayerTransition) {
                artworkCutoff(artwork.skipMiniThrough)
            } else {
                artwork.skipMiniThrough
            },
        )
        sleepTimerFadeOut.value = prefs.getBoolean(KEY_SLEEP_TIMER_FADE_OUT, false)
        seamlessQualityUpgrade.value = prefs.getBoolean(KEY_SEAMLESS_QUALITY_UPGRADE, false)
        youtubePremiumAudio.value = prefs.getBoolean(KEY_YOUTUBE_PREMIUM_AUDIO, false)
        autoUpgradeLocalStorage.value = prefs.getBoolean(KEY_AUTO_UPGRADE_LOCAL_STORAGE, true)
        automixPerformanceMode.value = runCatching {
            AutomixPerformanceMode.valueOf(
                prefs.getString(KEY_AUTOMIX_PERFORMANCE_MODE, null) ?: AutomixPerformanceMode.BALANCED.name,
            )
        }.getOrDefault(AutomixPerformanceMode.BALANCED)
        // An unknown name lands on YouTube rather than on nothing: the provider
        // a listener never chose is the one that works without an account.
        homeProvider.value = HomeProvider.of(prefs.getString(KEY_HOME_PROVIDER, null))
        skipSilence.value = prefs.getBoolean(KEY_SKIP_SILENCE, false)
        outputPcmMode.value = runCatching {
            OutputPcmMode.valueOf(
                prefs.getString(KEY_OUTPUT_PCM_MODE, OutputPcmMode.PCM_16.name)
                    ?: OutputPcmMode.PCM_16.name,
            )
        }.getOrDefault(OutputPcmMode.PCM_16)
        bitPerfect.value = prefs.getBoolean(KEY_BIT_PERFECT, false)
        bitPerfectPath.value = prefs.getString(KEY_BIT_PERFECT_PATH, null)
            ?.let { name -> BitPerfectPath.entries.firstOrNull { it.name == name } }
            ?: BitPerfectPath.AUTO
        convertForLimitedDac.value = prefs.getBoolean(KEY_CONVERT_FOR_LIMITED_DAC, false)
        preferUsbDac.value = prefs.getBoolean(KEY_PREFER_USB_DAC, false)
        // The listener's own level, remembered: the system volume cannot be
        // trusted on its own once a USB DAC is attached, because Android
        // pins the media stream at maximum and the reading says nothing
        // about what the listener chose.
        playerVolume.value = prefs.getFloat(KEY_PLAYER_VOLUME, 1f).coerceIn(0f, 1f)
        loudnessNormalization.value = prefs.getBoolean(KEY_LOUDNESS_NORMALIZATION, true)
        loudnessOffOnSpeaker.value = prefs.getBoolean(KEY_LOUDNESS_OFF_ON_SPEAKER, true)
        // The old `dolby_atmos` preference is deliberately not read any more.
        // It was a second way to ask for Atmos, on by default, which is what
        // made Lossless serve a spatial mix; the quality rung is the only
        // statement now. Leftover keys are ignored rather than migrated: there
        // is nothing for them to migrate *to*.
        spatialAudio.value = prefs.getBoolean(KEY_SPATIAL_AUDIO, false)
        liquidGlassHaptics.value = prefs.getBoolean(KEY_LIQUID_GLASS_HAPTICS, true)
        hideStatusBarInPlayer.value = prefs.getBoolean(KEY_HIDE_STATUS_BAR_IN_PLAYER, false)
        // On by default: see [simulatedAtmos]. A listener who has turned it
        // off keeps it off — the stored preference wins over the default.
        simulatedAtmos.value = prefs.getBoolean(KEY_SIMULATED_ATMOS, true)
        // Always opt-in, never migrated from the old always-on Atmos behaviour.
        unsupportedDolbyAtmos.value = prefs.getBoolean(KEY_UNSUPPORTED_DOLBY_ATMOS, false)
        singLevel.value = prefs.getFloat(KEY_SING_LEVEL, 0f).coerceIn(0f, 1f)
        singMethod.value = SingMethod.fromName(prefs.getString(KEY_SING_METHOD, null))
        equalizerEnabled.value = prefs.getBoolean(KEY_EQ_ENABLED, false)
        equalizerMode.value = runCatching {
            EqualizerMode.valueOf(prefs.getString(KEY_EQ_MODE, null) ?: EqualizerMode.DYNAMIC.name)
        }.getOrDefault(EqualizerMode.DYNAMIC)
        equalizerToneX.value = prefs.getInt(KEY_EQ_TONE_X, 0).coerceIn(-EqLayout.TONE_STEPS, EqLayout.TONE_STEPS)
        equalizerToneY.value = prefs.getInt(KEY_EQ_TONE_Y, 0).coerceIn(-EqLayout.TONE_STEPS, EqLayout.TONE_STEPS)
        equalizerFocused.value = prefs.getBoolean(KEY_EQ_FOCUSED, false)
        equalizerBalance.value = prefs.getFloat(KEY_EQ_BALANCE, 0f).coerceIn(-1f, 1f)
        equalizerBands.value = readEqualizerBands()
        equalizerPreset.value = EqualizerPreset.matching(equalizerBands.value)
        jamesDspEnabled.value = prefs.getBoolean(KEY_JAMESDSP_ENABLED, false)
        jamesDspBassGainDb.value = prefs.getFloat(KEY_JAMESDSP_BASS_DB, 0f).coerceIn(0f, 15f)
        jamesDspStereoLevel.value = JamesDspConfig.safeStereoLevel(
            prefs.getFloat(KEY_JAMESDSP_STEREO, 0f),
        )
        jamesDspTubeLevel.value = prefs.getFloat(KEY_JAMESDSP_TUBE, 0f).coerceIn(0f, 100f)
        jamesDspReverbPreset.value = prefs.getInt(KEY_JAMESDSP_REVERB, -1).coerceIn(-1, 18)
        jamesDspPreGainDb.value = prefs.getFloat(KEY_JAMESDSP_PREGAIN_DB, 0f).coerceIn(-15f, 15f)
        jamesDspLimiter.value = prefs.getBoolean(KEY_JAMESDSP_LIMITER, true)
        playbackSpeed.value = prefs.getFloat(KEY_SPEED, 1.0f)
        themeMode.value = runCatching {
            ThemeMode.valueOf(prefs.getString(KEY_THEME, null) ?: "DARK")
        }.getOrDefault(ThemeMode.DARK)
        appUi.value = runCatching {
            AppUi.valueOf(prefs.getString(KEY_APP_UI, null) ?: "BITCHORD")
        }.getOrDefault(AppUi.BITCHORD)
        classipodColorway.value = prefs.getString(KEY_CLASSIPOD_COLORWAY, "Silver").orEmpty()
            .ifBlank { "Silver" }
        classipodClicks.value = prefs.getBoolean(KEY_CLASSIPOD_CLICKS, true)
        classipodWheelSteps.value = prefs.getInt(KEY_CLASSIPOD_WHEEL_STEPS, 36).coerceIn(12, 72)
        autoplay.value = prefs.getBoolean(KEY_AUTOPLAY, true)
        playerAccentColor.value = prefs.getInt(KEY_PLAYER_ACCENT, RESET_COLOR)
            .takeUnless { it == RESET_COLOR }
        playerSeekbarColor.value = prefs.getInt(KEY_PLAYER_SEEKBAR, RESET_COLOR)
            .takeUnless { it == RESET_COLOR }
        playerTextColor.value = prefs.getInt(KEY_PLAYER_TEXT, RESET_COLOR)
            .takeUnless { it == RESET_COLOR }
        playerLyricsColor.value = prefs.getInt(KEY_PLAYER_LYRICS, RESET_COLOR)
            .takeUnless { it == RESET_COLOR }
        playerLyricsButtonsColor.value = prefs.getInt(KEY_PLAYER_LYRICS_BUTTONS, RESET_COLOR)
            .takeUnless { it == RESET_COLOR }
        playerLyricsSourceColor.value = prefs.getInt(KEY_PLAYER_LYRICS_SOURCE, RESET_COLOR)
            .takeUnless { it == RESET_COLOR }
        recentPlayerColors.value = prefs.getString(KEY_RECENT_PLAYER_COLORS, null)
            ?.split(',')
            ?.mapNotNull { it.toIntOrNull() }
            ?.take(MAX_RECENT_PLAYER_COLORS)
            .orEmpty()
        homeShelfOrder.value = prefs.getString(KEY_HOME_SHELF_ORDER, null)
            ?.split('\u001F')
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            .orEmpty()
        transportSmoothness.value = prefs
            .getFloat(KEY_TRANSPORT_SMOOTHNESS, DEFAULT_TRANSPORT_SMOOTHNESS)
            .coerceIn(0f, 1f)
        blockAiMusic.value = prefs.getBoolean(KEY_BLOCK_AI_MUSIC, false)
        shuffleEnabled.value = prefs.getBoolean(KEY_SHUFFLE_ENABLED, false)
        repeatMode.value = prefs.getInt(KEY_REPEAT_MODE, Player.REPEAT_MODE_OFF)
        showNerdStats.value = prefs.getBoolean(KEY_NERD_STATS, false)
        showBestPart.value = prefs.getBoolean(KEY_BEST_PART, true)
        reduceAnimation.value = prefs.getBoolean(KEY_REDUCE_ANIMATION, lowEndDevice)
        highPerformanceMode.value = prefs.getBoolean(KEY_HIGH_PERFORMANCE_MODE, false)
        performanceRefreshRate.value = normalizePerformanceRefreshRate(
            prefs.getInt(KEY_PERFORMANCE_REFRESH_RATE, DEFAULT_PERFORMANCE_REFRESH_RATE),
        )
        stopOnTaskRemoved.value = prefs.getBoolean(KEY_STOP_ON_TASK_REMOVED, true)
        hideVolumeBar.value = prefs.getBoolean(KEY_HIDE_VOLUME_BAR, false)
        hideSongStatus.value = prefs.getBoolean(KEY_HIDE_SONG_STATUS, false)
        swipeToPlayNext.value = prefs.getBoolean(KEY_SWIPE_TO_PLAY_NEXT, false)
        dontRepeatSuggestions.value = prefs.getBoolean(KEY_DONT_REPEAT_SUGGESTIONS, false)
        preferMusicOnly.value = prefs.getBoolean(KEY_PREFER_MUSIC_ONLY, false)
        smartVersionAlignment.value = prefs.getBoolean(KEY_SMART_VERSION_ALIGNMENT, true)
        reduceDynamicBlur.value = prefs.getBoolean(KEY_REDUCE_BLUR, lowEndDevice)
        liquidGlass.value = prefs.getBoolean(KEY_LIQUID_GLASS, false)
        foldingNavBar.value = prefs.getBoolean(KEY_FOLDING_NAV_BAR, true)
        podcastsEnabled.value = prefs.getBoolean(KEY_PODCASTS_ENABLED, true)
        liquidGlassIntensity.value = prefs.getFloat(KEY_LIQUID_GLASS_INTENSITY, 1f)
            .coerceIn(MIN_LIQUID_GLASS_INTENSITY, MAX_LIQUID_GLASS_INTENSITY)
        glassPerformance.value = prefs.getBoolean(KEY_GLASS_PERFORMANCE, false)
        lyricsBlur.value = prefs.getBoolean(KEY_LYRICS_BLUR, !lowEndDevice)
        liveBlur.value = prefs.getBoolean(KEY_LIVE_BLUR, false)
        perfMonitor.value = prefs.getBoolean(KEY_PERF_MONITOR, false)
        textGlow.value = prefs.getBoolean(KEY_TEXT_GLOW, !lowEndDevice)
        showNowPlayingLyrics.value = prefs.getBoolean(KEY_SHOW_NOW_PLAYING_LYRICS, true)
        showNextTrackStatus.value = prefs.getBoolean(KEY_SHOW_NEXT_TRACK_STATUS, true)
        showUpgradeBadge.value = prefs.getBoolean(KEY_SHOW_UPGRADE_BADGE, true)
        showLosslessBadge.value = prefs.getBoolean(KEY_SHOW_LOSSLESS_BADGE, true)
        showHiResBadge.value = prefs.getBoolean(KEY_SHOW_HI_RES_BADGE, true)
        lyricsOffsetMs.value = prefs.getInt(KEY_LYRICS_OFFSET_MS, 0)
            .coerceIn(MIN_LYRICS_OFFSET_MS, MAX_LYRICS_OFFSET_MS)
        translationLanguage.value = prefs.getString(KEY_TRANSLATION_LANGUAGE, "").orEmpty()
        if (highPerformanceMode.value) {
            reduceAnimation.value = false
            reduceDynamicBlur.value = false
        }
        animatedCanvas.value = prefs.getBoolean(KEY_ANIMATED_CANVAS, !lowEndDevice)
        canvasOverCellular.value = prefs.getBoolean(KEY_CANVAS_OVER_CELLULAR, false)
        spotifyCanvasAutoHide.value = prefs.getBoolean(KEY_SPOTIFY_CANVAS_AUTO_HIDE, true)
        prioritizeSpotifyCanvas.value = prefs.getBoolean(KEY_PRIORITIZE_SPOTIFY_CANVAS, false)
        spotifyCanvasEnabled.value = prefs.getBoolean(KEY_SPOTIFY_CANVAS_ENABLED, true)
        fullBleedArtwork.value = prefs.getBoolean(KEY_FULL_BLEED_ARTWORK, true)
        zoomOutAlbumArt.value = prefs.getBoolean(KEY_ZOOM_OUT_ALBUM_ART, false)
        showTotalDuration.value = prefs.getBoolean(KEY_SHOW_TOTAL_DURATION, false)
        replayPeriod.value = ReplayPeriod.named(prefs.getString(KEY_REPLAY_PERIOD, null))
        legacyMeshGradient.value = prefs.getBoolean(KEY_LEGACY_MESH_GRADIENT, false)
        lastPlayerScreen.value = runCatching {
            LastPlayerScreen.valueOf(
                prefs.getString(KEY_LAST_PLAYER_SCREEN, null) ?: LastPlayerScreen.MAIN.name,
            )
        }.getOrDefault(LastPlayerScreen.MAIN)
        syncedLyrics.value = prefs.getBoolean(KEY_SYNCED_LYRICS, true)
        lyricsSources.value = readLyricsSources()
        lyricsSourceOrder.value = readLyricsSourceOrder()
        prioritizeSyllableSync.value = prefs.getBoolean(KEY_PRIORITIZE_SYLLABLE_SYNC, false)
        paxSenixApiKey.value = prefs.getString(KEY_PAXSENIX_API_KEY, "").orEmpty()
        com.music.bitchord.data.lyrics.PaxSenix.setApiKey(paxSenixApiKey.value)
        audioCacheLimitBytes.value = clampCacheLimit(prefs.getLong(KEY_CACHE_LIMIT, DEFAULT_CACHE_LIMIT_BYTES))
        concurrentDownloads.value = prefs.getInt(KEY_CONCURRENT_DOWNLOADS, DEFAULT_CONCURRENT_DOWNLOADS)
            .coerceIn(MIN_CONCURRENT_DOWNLOADS, MAX_CONCURRENT_DOWNLOADS)
        appFont.value = prefs.getString(KEY_APP_FONT, KEY_APP_FONT_DEFAULT) ?: KEY_APP_FONT_DEFAULT
        customFontPath.value = prefs.getString(KEY_CUSTOM_FONT_PATH, null)
        scriptFonts.value = prefs.getBoolean(KEY_SCRIPT_FONTS, true)
        showCacheFolder.value = prefs.getBoolean(KEY_SHOW_CACHE_FOLDER, false)
        lastfmEnabled.value = prefs.getBoolean(KEY_LASTFM_ENABLED, false)
        lastfmUsername.value = prefs.getString(KEY_LASTFM_USERNAME, "").orEmpty()
        lastfmSessionKey.value = prefs.getString(KEY_LASTFM_SESSION_KEY, "").orEmpty()
        lastfmApiKey.value = prefs.getString(KEY_LASTFM_API_KEY, "").orEmpty().ifBlank { BuildConfig.LASTFM_API_KEY }
        lastfmSecret.value = prefs.getString(KEY_LASTFM_SECRET, "").orEmpty().ifBlank { BuildConfig.LASTFM_SECRET }
        lastfmEndpoint.value = prefs.getString(KEY_LASTFM_ENDPOINT, "").orEmpty()
        lastfmScrobbleEnabled.value = prefs.getBoolean(KEY_LASTFM_SCROBBLE_ENABLED, false)
        lastfmNowPlaying.value = prefs.getBoolean(KEY_LASTFM_NOW_PLAYING, false) && lastfmScrobbleEnabled.value
        lastfmPrimaryArtistOnly.value = prefs.getBoolean(KEY_LASTFM_PRIMARY_ARTIST_ONLY, false)
        scrobbleMinDuration.value = prefs.getInt(KEY_SCROBBLE_MIN_DURATION, 30)
        scrobbleDelayPercent.value = prefs.getFloat(KEY_SCROBBLE_DELAY_PERCENT, 0.5f)
        scrobbleDelaySeconds.value = prefs.getInt(KEY_SCROBBLE_DELAY_SECONDS, 180)
        listenBrainzEnabled.value = prefs.getBoolean(KEY_LISTENBRAINZ_ENABLED, false)
        listenBrainzToken.value = prefs.getString(KEY_LISTENBRAINZ_TOKEN, "").orEmpty()
        listenBrainzPrimaryArtistOnly.value = prefs.getBoolean(KEY_LISTENBRAINZ_PRIMARY_ARTIST_ONLY, false)
        synchronized(spotifySessionLock) {
            val loadedSpotifyToken = prefs.getString(KEY_SPOTIFY_SPDC_TOKEN, "").orEmpty()
            val normalized = loadedSpotifyToken.takeIf { it.isNotBlank() }
            if (lastObservedSpotifyCookie != normalized) {
                lastObservedSpotifyCookie = normalized
                spotifySessionGenerationValue++
            }
            spotifySpdcToken.value = loadedSpotifyToken
        }
        replayGenres.value = prefs.getBoolean(KEY_REPLAY_GENRES, true)
        filterNonMusicAudio.value = prefs.getBoolean(KEY_FILTER_NON_MUSIC_AUDIO, true)
        localMusicSort.value = readLocalMusicSort(KEY_LOCAL_MUSIC_SORT)
        downloadedMusicSort.value = readLocalMusicSort(KEY_DOWNLOADED_MUSIC_SORT)
        localMusicViewType.value = readLibraryViewType(KEY_LOCAL_MUSIC_VIEW_TYPE)
        downloadedMusicViewType.value = readLibraryViewType(KEY_DOWNLOADED_MUSIC_VIEW_TYPE)
        homeRecentsViewType.value = readLibraryViewType(KEY_HOME_RECENTS_VIEW_TYPE)
        libraryPlaylistsViewType.value = readLibraryViewType(
            KEY_LIBRARY_PLAYLISTS_VIEW_TYPE,
            fallback = LibraryViewType.GRID,
        )
        homeFlowVisible.value = prefs.getBoolean(KEY_HOME_FLOW_VISIBLE, true)
        homeReplayVisible.value = prefs.getBoolean(KEY_HOME_REPLAY_VISIBLE, true)
        hiddenHomeShelves.value = prefs.getStringSet(KEY_HIDDEN_HOME_SHELVES, emptySet())
            .orEmpty().filter { it.isNotBlank() }.toSet()
        blockedArtists.value = prefs.getStringSet(KEY_BLOCKED_ARTISTS, emptySet())
            .orEmpty().filter { it.isNotBlank() }.toSet()
        aiArtists.value = prefs.getStringSet(KEY_AI_ARTISTS, emptySet())
            .orEmpty().filter { it.isNotBlank() }.toSet()
        librarySort.value = prefs.getString(KEY_LIBRARY_SORT, null)
            ?.let { saved -> LibrarySort.entries.firstOrNull { it.name == saved } }
            ?: LibrarySort.DEFAULT
        libraryReplayVisible.value = prefs.getBoolean(KEY_LIBRARY_REPLAY_VISIBLE, false)
        detailSongSorts.value = readDetailSongSorts()
        localMusicFolderUri.value = prefs.getString(KEY_LOCAL_MUSIC_FOLDER_URI, "").orEmpty()
        webdavUrl.value = prefs.getString(KEY_WEBDAV_URL, "").orEmpty()
        webdavUsername.value = prefs.getString(KEY_WEBDAV_USERNAME, "").orEmpty()
        webdavPassword.value = authStore.webdavPassword.orEmpty()
        smbHost.value = prefs.getString(KEY_SMB_HOST, "").orEmpty()
        smbShare.value = prefs.getString(KEY_SMB_SHARE, "").orEmpty()
        smbBasePath.value = prefs.getString(KEY_SMB_BASE_PATH, "").orEmpty()
        smbUsername.value = prefs.getString(KEY_SMB_USERNAME, "").orEmpty()
        smbPassword.value = authStore.smbPassword.orEmpty()
        com.music.bitchord.data.smb.SmbAuth.update(
            smbHost.value,
            smbShare.value,
            smbBasePath.value,
            smbUsername.value,
            smbPassword.value,
        )
        com.music.bitchord.data.webdav.WebDavAuth.update(
            webdavUrl.value,
            webdavUsername.value,
            webdavPassword.value,
        )
        // The listener's own storage is not the internet: offline mode takes
        // the internet away, not the files that live on a server they set up
        // themselves. See [com.music.bitchord.data.NetworkPolicy].
        com.music.bitchord.data.NetworkPolicy.setLocalHost(
            com.music.bitchord.data.webdav.WebDavConfig.hostOf(webdavUrl.value),
        )
        pinnedPlaylists.value = readPinnedPlaylists()
        discordToken.value = authStore.discordToken.orEmpty()
        discordUsername.value = prefs.getString(KEY_DISCORD_USERNAME, "").orEmpty()
        discordName.value = prefs.getString(KEY_DISCORD_NAME, "").orEmpty()
        discordAvatar.value = prefs.getString(KEY_DISCORD_AVATAR, "").orEmpty()
        discordRpcEnabled.value = prefs.getBoolean(KEY_DISCORD_RPC_ENABLED, true)
        discordUseDetails.value = prefs.getBoolean(KEY_DISCORD_USE_DETAILS, false)
        discordShowAudioQuality.value = prefs.getBoolean(KEY_DISCORD_SHOW_AUDIO_QUALITY, true)
        discordAdvancedMode.value = prefs.getBoolean(KEY_DISCORD_ADVANCED_MODE, false)
        discordStatus.value = prefs.getString(KEY_DISCORD_STATUS, "online").orEmpty()
        discordActivityType.value = prefs.getString(KEY_DISCORD_ACTIVITY_TYPE, "listening").orEmpty()
        discordActivityName.value = prefs.getString(KEY_DISCORD_ACTIVITY_NAME, "").orEmpty()
        discordButton1Text.value = prefs.getString(KEY_DISCORD_BUTTON_1_TEXT, "").orEmpty()
        discordButton1Url.value = prefs.getString(KEY_DISCORD_BUTTON_1_URL, "").orEmpty()
        discordButton1Visible.value = prefs.getBoolean(KEY_DISCORD_BUTTON_1_VISIBLE, true)
        discordButton2Text.value = prefs.getString(KEY_DISCORD_BUTTON_2_TEXT, "").orEmpty()
        discordButton2Url.value = prefs.getString(KEY_DISCORD_BUTTON_2_URL, "").orEmpty()
        discordButton2Visible.value = prefs.getBoolean(KEY_DISCORD_BUTTON_2_VISIBLE, true)
        discordInfoDismissed.value = prefs.getBoolean(KEY_DISCORD_INFO_DISMISSED, false)
    }

    /**
     * True the first time this is called after [currentVersionCode] rises above
     * whatever was last recorded — i.e. once per update, on the first launch
     * after it installs. A fresh install has nothing to compare against, so
     * the very first call seeds the stored value from [currentVersionCode]
     * rather than reporting an update.
     *
     * BitChord ships sideloaded (see [com.music.bitchord.data.AppUpdateChecker]),
     * so installing a new APK over the old one is the only "update" there is —
     * app data, this pref included, survives it exactly like a Play Store
     * update. Call once per process start, before anything reads a cache that
     * an update should invalidate.
     */
    fun consumeVersionUpdate(currentVersionCode: Int): Boolean {
        val last = prefs.getInt(KEY_LAST_VERSION_CODE, currentVersionCode)
        if (last != currentVersionCode) {
            prefs.edit().putInt(KEY_LAST_VERSION_CODE, currentVersionCode).apply()
        }
        return currentVersionCode > last
    }

    /**
     * A ceiling saved when there was only one applies to both connections.
     * Someone who picked Low to protect a data plan would not thank us for
     * quietly putting Wi-Fi *and* mobile back on High.
     */
    private fun migrateSingleQuality() {
        val legacy = prefs.getString(KEY_QUALITY_LEGACY, null) ?: return
        prefs.edit()
            .putString(KEY_QUALITY_WIFI, legacy)
            .putString(KEY_QUALITY_CELLULAR, legacy)
            .remove(KEY_QUALITY_LEGACY)
            .apply()
    }

    private fun readQuality(key: String): AudioQuality {
        val stored = prefs.getString(key, null) ?: return AudioQuality.LOSSLESS
        return runCatching { AudioQuality.valueOf(stored) }.getOrDefault(AudioQuality.LOSSLESS)
    }

    /**
     * Write down what the download path was already doing, before it starts
     * being asked instead.
     *
     * Download quality used to be derived rather than chosen: a lossless copy
     * was kept when `SourceResolver.requestForNow()` said Lossless, which meant
     * a download quietly turned on the lossless preference and off again with
     * it. Someone who switched that off on the Sources screen was getting AAC
     * downloads on purpose, and defaulting them to Lossless now would answer a
     * question they had already answered — with thirty-five megabytes a track.
     *
     * The ceilings are deliberately *not* consulted. They were only in that
     * derivation because there was nowhere else to say "not on mobile data",
     * and [wifiOnlyDownloads] is now where that is said.
     */
    private fun migrateDownloadQuality() {
        if (prefs.contains(KEY_QUALITY_DOWNLOAD)) return
        // Was derived from the old `losslessAudio` switch, which defaulted to
        // on; LOSSLESS is what that produced for all but the few installs that
        // had turned it off, and is the default a fresh install gets anyway.
        prefs.edit().putString(KEY_QUALITY_DOWNLOAD, DownloadQuality.LOSSLESS.name).apply()
    }

    private fun readDownloadQuality(): DownloadQuality {
        val stored = prefs.getString(KEY_QUALITY_DOWNLOAD, null) ?: return DownloadQuality.LOSSLESS
        return runCatching { DownloadQuality.valueOf(stored) }.getOrDefault(DownloadQuality.LOSSLESS)
    }

    /**
     * Track the active network so [effectiveAudioQuality] can answer without
     * touching ConnectivityManager. Stream resolution happens off the main
     * thread mid-playback; a callback keeps that lookup off the hot path and
     * lets the settings page show which ceiling is currently in force.
     */
    private fun watchConnection(context: Context) {
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return

        // A connected network is not the same thing as a working one. Wi-Fi
        // with no internet behind it — the router is up, the line is down —
        // keeps `activeNetwork` non-null, and a verdict that only asks "is
        // there a network" calls that online. Streams then fail one by one
        // while the detector insists it is fine. The system's own probe is the
        // answer: VALIDATED is set only after it got an answer from the
        // internet, so a captive portal and a dead line both read as offline.
        fun NetworkCapabilities.working() =
            hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)

        // Asked once, before any callback: with no network at all the system
        // sends none, and the verdict has to learn "offline" from somewhere.
        val actuallyUp = {
            runCatching {
                val network = manager.activeNetwork ?: return@runCatching false
                manager.getNetworkCapabilities(network)?.working() == true
            }.getOrDefault(false)
        }

        // The verdict itself follows the callbacks, not the system's answer —
        // which lags them. See [ConnectionWatch] for the grace period and why.
        val watch = ConnectionWatch(networkScope, NETWORK_LOST_GRACE_MS, actuallyUp) { up ->
            streamingAvailableFlow.value = up
        }

        val refreshMetered = {
            meteredConnection.value = runCatching {
                if (manager.activeNetwork == null) null else manager.isActiveNetworkMetered
            }.getOrNull()
        }
        watch.start()
        refreshMetered()
        runCatching {
            manager.registerDefaultNetworkCallback(
                object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) {
                        watch.onAvailable(network)
                        refreshMetered()
                    }

                    override fun onLost(network: Network) {
                        watch.onLost(network)
                        refreshMetered()
                    }

                    override fun onCapabilitiesChanged(
                        network: Network,
                        capabilities: NetworkCapabilities,
                    ) {
                        watch.onCapabilities(network, capabilities.working())
                        refreshMetered()
                    }
                },
            )
        }
    }

    fun setAutoplay(value: Boolean) {
        autoplay.value = value
        prefs.edit().putBoolean(KEY_AUTOPLAY, value).apply()
    }

    /** Which part of Now Playing a colour pick applies to. */
    enum class PlayerColorTarget { ACCENT, SEEKBAR, TEXT, LYRICS, LYRICS_BUTTONS, LYRICS_SOURCE }

    fun setPlayerColor(target: PlayerColorTarget, argb: Int?) {
        when (target) {
            PlayerColorTarget.ACCENT -> playerAccentColor.value = argb
            PlayerColorTarget.SEEKBAR -> playerSeekbarColor.value = argb
            PlayerColorTarget.TEXT -> playerTextColor.value = argb
            PlayerColorTarget.LYRICS -> playerLyricsColor.value = argb
            PlayerColorTarget.LYRICS_BUTTONS -> playerLyricsButtonsColor.value = argb
            PlayerColorTarget.LYRICS_SOURCE -> playerLyricsSourceColor.value = argb
        }
        prefs.edit()
            .putInt(
                when (target) {
                    PlayerColorTarget.ACCENT -> KEY_PLAYER_ACCENT
                    PlayerColorTarget.SEEKBAR -> KEY_PLAYER_SEEKBAR
                    PlayerColorTarget.TEXT -> KEY_PLAYER_TEXT
                    PlayerColorTarget.LYRICS -> KEY_PLAYER_LYRICS
                    PlayerColorTarget.LYRICS_BUTTONS -> KEY_PLAYER_LYRICS_BUTTONS
                    PlayerColorTarget.LYRICS_SOURCE -> KEY_PLAYER_LYRICS_SOURCE
                },
                argb ?: RESET_COLOR,
            )
            .apply()
        if (argb != null) rememberPlayerColor(argb)
    }

    fun setTransportSmoothness(value: Float) {
        val clean = value.coerceIn(0f, 1f)
        transportSmoothness.value = clean
        prefs.edit().putFloat(KEY_TRANSPORT_SMOOTHNESS, clean).apply()
    }

    fun resetPlayerColors() {
        playerAccentColor.value = null
        playerSeekbarColor.value = null
        playerTextColor.value = null
        playerLyricsColor.value = null
        playerLyricsButtonsColor.value = null
        playerLyricsSourceColor.value = null
        prefs.edit()
            .putInt(KEY_PLAYER_ACCENT, RESET_COLOR)
            .putInt(KEY_PLAYER_SEEKBAR, RESET_COLOR)
            .putInt(KEY_PLAYER_TEXT, RESET_COLOR)
            .putInt(KEY_PLAYER_LYRICS, RESET_COLOR)
            .putInt(KEY_PLAYER_LYRICS_BUTTONS, RESET_COLOR)
            .putInt(KEY_PLAYER_LYRICS_SOURCE, RESET_COLOR)
            .apply()
    }

    private fun rememberPlayerColor(argb: Int) {
        val next = (listOf(argb) + recentPlayerColors.value)
            .distinct()
            .take(MAX_RECENT_PLAYER_COLORS)
        recentPlayerColors.value = next
        prefs.edit().putString(KEY_RECENT_PLAYER_COLORS, next.joinToString(",")).apply()
    }

    /** Hides a Home shelf by title, or lets it back onto the page. */
    fun setHomeShelfHidden(title: String, hidden: Boolean) {
        val clean = title.trim()
        if (clean.isEmpty()) return
        val next = if (hidden) hiddenHomeShelves.value + clean else hiddenHomeShelves.value - clean
        hiddenHomeShelves.value = next
        prefs.edit().putStringSet(KEY_HIDDEN_HOME_SHELVES, next).apply()
    }

    /** Puts every hidden shelf back on the page. */
    fun showAllHomeShelves() {
        hiddenHomeShelves.value = emptySet()
        prefs.edit().putStringSet(KEY_HIDDEN_HOME_SHELVES, emptySet()).apply()
    }

    fun setHomeReplayVisible(value: Boolean) {
        homeReplayVisible.value = value
        prefs.edit().putBoolean(KEY_HOME_REPLAY_VISIBLE, value).apply()
    }

    fun setHomeShelfOrder(titles: List<String>) {
        val clean = titles.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        homeShelfOrder.value = clean
        prefs.edit().putString(KEY_HOME_SHELF_ORDER, clean.joinToString("\u001F")).apply()
    }

    fun setBlockAiMusic(value: Boolean) {
        blockAiMusic.value = value
        prefs.edit().putBoolean(KEY_BLOCK_AI_MUSIC, value).apply()
    }

    fun setShuffleEnabled(value: Boolean) {
        shuffleEnabled.value = value
        prefs.edit().putBoolean(KEY_SHUFFLE_ENABLED, value).apply()
    }

    fun setRepeatMode(value: Int) {
        repeatMode.value = value
        prefs.edit().putInt(KEY_REPEAT_MODE, value).apply()
    }

    fun setAudioQualityWifi(value: AudioQuality) {
        audioQualityWifi.value = value
        prefs.edit().putString(KEY_QUALITY_WIFI, value.name).apply()
    }

    fun setAudioQualityCellular(value: AudioQuality) {
        audioQualityCellular.value = value
        prefs.edit().putString(KEY_QUALITY_CELLULAR, value.name).apply()
    }

    fun setUpgradeLengthSlackSeconds(value: Int) {
        val normalized = value.coerceIn(
            MIN_UPGRADE_LENGTH_SLACK_SECONDS,
            MAX_UPGRADE_LENGTH_SLACK_SECONDS,
        )
        upgradeLengthSlackSeconds.value = normalized
        prefs.edit().putInt(KEY_UPGRADE_LENGTH_SLACK_SECONDS, normalized).apply()
    }

    fun setDownloadQuality(value: DownloadQuality) {
        downloadQuality.value = value
        prefs.edit().putString(KEY_QUALITY_DOWNLOAD, value.name).apply()
    }

    fun setWifiOnlyDownloads(value: Boolean) {
        wifiOnlyDownloads.value = value
        prefs.edit().putBoolean(KEY_WIFI_ONLY_DOWNLOADS, value).apply()
    }

    fun setCrossfadeSeconds(value: Int) {
        crossfadeSeconds.value = value
        prefs.edit().putInt(KEY_CROSSFADE, value).apply()
    }

    fun setSmartFadeEnabled(value: Boolean) {
        if (smartFadeEnabled.value != value) {
            val previous = _autoMixArtwork.value
            _autoMixArtwork.value = previous.copy(
                skipArtworkThrough = artworkCutoff(previous.skipArtworkThrough),
                skipMiniThrough = artworkCutoff(previous.skipMiniThrough),
            )
        }
        smartFadeEnabled.value = value
        prefs.edit().putBoolean(KEY_SMART_FADE, value).apply()
    }

    fun setAutoMixArtTransition(value: Boolean) {
        val previous = _autoMixArtwork.value
        if (previous.artTransition == value) return
        _autoMixArtwork.value = previous.copy(
            artTransition = value,
            skipArtworkThrough = artworkCutoff(previous.skipArtworkThrough),
        )
        prefs.edit().putBoolean(KEY_AUTOMIX_ART_TRANSITION, value).apply()
    }

    fun setAutoMixMiniPlayerTransition(value: Boolean) {
        val previous = _autoMixArtwork.value
        if (previous.miniPlayerTransition == value) return
        _autoMixArtwork.value = previous.copy(
            miniPlayerTransition = value,
            skipMiniThrough = artworkCutoff(previous.skipMiniThrough),
        )
        prefs.edit().putBoolean(KEY_AUTOMIX_MINI_ART_TRANSITION, value).apply()
    }

    // At either edge, skip the generation already in flight. Even a rapid
    // off/on round trip cannot revive the artwork on a renderer just mounting.
    private fun artworkCutoff(previous: Long): Long =
        maxOf(previous, AutoMixVisualFeed.state.value?.generation ?: 0L)

    fun setSleepTimerFadeOut(value: Boolean) {
        sleepTimerFadeOut.value = value
        prefs.edit().putBoolean(KEY_SLEEP_TIMER_FADE_OUT, value).apply()
    }

    fun setSeamlessQualityUpgrade(value: Boolean) {
        seamlessQualityUpgrade.value = value
        prefs.edit().putBoolean(KEY_SEAMLESS_QUALITY_UPGRADE, value).apply()
    }

    fun setYoutubePremiumAudio(value: Boolean) {
        youtubePremiumAudio.value = value
        prefs.edit().putBoolean(KEY_YOUTUBE_PREMIUM_AUDIO, value).apply()
        // Remembered URLs were picked under the old route; the next play asks again.
        StreamResolver.forgetResolved()
    }

    /**
     * Records the listener's answer about upgrading the songs on the device.
     *
     * The answer is stored as it was given, not as it applies: offline mode
     * turns the upgrade off on its own, and the listener's own switch is
     * still theirs when the network comes back.
     */
    fun setAutoUpgradeLocalStorage(value: Boolean) {
        autoUpgradeLocalStorage.value = value
        prefs.edit().putBoolean(KEY_AUTO_UPGRADE_LOCAL_STORAGE, value).apply()
    }

    fun setAutomixPerformanceMode(value: AutomixPerformanceMode) {
        automixPerformanceMode.value = value
        prefs.edit().putString(KEY_AUTOMIX_PERFORMANCE_MODE, value.name).apply()
    }

    /**
     * Records the selected content provider.
     *
     * The restart that makes the change take effect is the caller's — see
     * [com.music.bitchord.util.AppRelaunch] — because a settings write has no
     * business killing the process behind the screen that called it.
     */
    fun setHomeProvider(value: HomeProvider) {
        homeProvider.value = value
        // Committed, not applied: the caller restarts the process as soon as
        // this returns, and an async write that has not reached disk when the
        // process dies is a switch that reports success and comes back on the
        // old provider — which is exactly what it did.
        prefs.edit().putString(KEY_HOME_PROVIDER, value.name).commit()
    }

    fun setSkipSilence(value: Boolean) {
        skipSilence.value = value
        prefs.edit().putBoolean(KEY_SKIP_SILENCE, value).apply()
    }

    fun setLiquidGlassHaptics(value: Boolean) {
        liquidGlassHaptics.value = value
        prefs.edit().putBoolean(KEY_LIQUID_GLASS_HAPTICS, value).apply()
    }

    fun setHideStatusBarInPlayer(value: Boolean) {
        hideStatusBarInPlayer.value = value
        prefs.edit().putBoolean(KEY_HIDE_STATUS_BAR_IN_PLAYER, value).apply()
    }

    fun setSpatialAudio(value: Boolean) {
        spatialAudio.value = value
        prefs.edit().putBoolean(KEY_SPATIAL_AUDIO, value).apply()
    }

    fun setSimulatedAtmos(value: Boolean) {
        simulatedAtmos.value = value
        prefs.edit().putBoolean(KEY_SIMULATED_ATMOS, value).apply()
    }

    fun setUnsupportedDolbyAtmos(value: Boolean) {
        unsupportedDolbyAtmos.value = value
        prefs.edit().putBoolean(KEY_UNSUPPORTED_DOLBY_ATMOS, value).apply()
    }

    fun setSingLevel(value: Float) {
        val coerced = value.coerceIn(0f, 1f)
        singLevel.value = coerced
        prefs.edit().putFloat(KEY_SING_LEVEL, coerced).apply()
    }

    fun setEqualizerEnabled(value: Boolean) {
        equalizerEnabled.value = value
        prefs.edit().putBoolean(KEY_EQ_ENABLED, value).apply()
    }

    fun setJamesDspEnabled(value: Boolean) {
        jamesDspEnabled.value = value
        prefs.edit().putBoolean(KEY_JAMESDSP_ENABLED, value).apply()
    }

    fun setJamesDspBassGain(value: Float) {
        val clamped = value.coerceIn(0f, 15f)
        jamesDspBassGainDb.value = clamped
        prefs.edit().putFloat(KEY_JAMESDSP_BASS_DB, clamped).apply()
    }

    fun setJamesDspStereoLevel(value: Float) {
        val clamped = JamesDspConfig.safeStereoLevel(value)
        jamesDspStereoLevel.value = clamped
        prefs.edit().putFloat(KEY_JAMESDSP_STEREO, clamped).apply()
    }

    fun setJamesDspTubeLevel(value: Float) {
        val clamped = value.coerceIn(0f, 100f)
        jamesDspTubeLevel.value = clamped
        prefs.edit().putFloat(KEY_JAMESDSP_TUBE, clamped).apply()
    }

    fun setJamesDspReverbPreset(value: Int) {
        val clamped = value.coerceIn(-1, 18)
        jamesDspReverbPreset.value = clamped
        prefs.edit().putInt(KEY_JAMESDSP_REVERB, clamped).apply()
    }

    fun setJamesDspPreGain(value: Float) {
        val clamped = value.coerceIn(-15f, 15f)
        jamesDspPreGainDb.value = clamped
        prefs.edit().putFloat(KEY_JAMESDSP_PREGAIN_DB, clamped).apply()
    }

    fun setJamesDspLimiter(value: Boolean) {
        jamesDspLimiter.value = value
        prefs.edit().putBoolean(KEY_JAMESDSP_LIMITER, value).apply()
    }

    fun setEqualizerMode(value: EqualizerMode) {
        equalizerMode.value = value
        prefs.edit().putString(KEY_EQ_MODE, value.name).apply()
    }

    fun setEqualizerTone(x: Int, y: Int) {
        val steps = EqLayout.TONE_STEPS
        val clampedX = x.coerceIn(-steps, steps)
        val clampedY = y.coerceIn(-steps, steps)
        equalizerToneX.value = clampedX
        equalizerToneY.value = clampedY
        prefs.edit().putInt(KEY_EQ_TONE_X, clampedX).putInt(KEY_EQ_TONE_Y, clampedY).apply()
    }

    fun setEqualizerFocused(value: Boolean) {
        equalizerFocused.value = value
        prefs.edit().putBoolean(KEY_EQ_FOCUSED, value).apply()
    }

    fun setEqualizerBalance(value: Float) {
        val clamped = value.coerceIn(-1f, 1f)
        equalizerBalance.value = clamped
        prefs.edit().putFloat(KEY_EQ_BALANCE, clamped).apply()
    }

    /**
     * Writes the manual tab's seven gains, and renames the preset row to suit.
     *
     * Stored as text rather than seven keys of their own so that a backup
     * carries them: [exportPrefs] copies the preference file as it stands, and
     * one string is one thing to keep in step rather than seven.
     */
    fun setEqualizerBands(values: List<Float>) {
        val clamped = List(EqLayout.MANUAL_COUNT) {
            values.getOrElse(it) { 0f }.coerceIn(-EqLayout.MANUAL_RANGE_DB, EqLayout.MANUAL_RANGE_DB)
        }
        equalizerBands.value = clamped
        equalizerPreset.value = EqualizerPreset.matching(clamped)
        prefs.edit().putString(KEY_EQ_BANDS, clamped.joinToString(",")).apply()
    }

    /** Applies a preset's curve. [EqualizerPreset.CUSTOM] carries none, so it does nothing. */
    fun setEqualizerPreset(preset: EqualizerPreset) {
        if (preset == EqualizerPreset.CUSTOM) return
        setEqualizerBands(preset.bands)
    }

    private fun readEqualizerBands(): List<Float> {
        val stored = prefs.getString(KEY_EQ_BANDS, null)
            ?.split(",")
            ?.mapNotNull { it.trim().toFloatOrNull() }
            .orEmpty()
        // Padded rather than rejected: a backup written by a build with a
        // different number of bands should restore the ones it does have.
        return List(EqLayout.MANUAL_COUNT) {
            stored.getOrElse(it) { 0f }.coerceIn(-EqLayout.MANUAL_RANGE_DB, EqLayout.MANUAL_RANGE_DB)
        }
    }

    fun setPlaybackSpeed(value: Float) {
        playbackSpeed.value = value
        prefs.edit().putFloat(KEY_SPEED, value).apply()
    }

    fun setShowBestPart(value: Boolean) {
        showBestPart.value = value
        prefs.edit().putBoolean(KEY_BEST_PART, value).apply()
    }

    fun setShowNerdStats(value: Boolean) {
        showNerdStats.value = value
        prefs.edit().putBoolean(KEY_NERD_STATS, value).apply()
    }

    fun setThemeMode(value: ThemeMode) {
        themeMode.value = value
        prefs.edit().putString(KEY_THEME, value.name).apply()
    }

    fun setAppUi(value: AppUi) {
        appUi.value = value
        prefs.edit().putString(KEY_APP_UI, value.name).apply()
    }

    // -- Classipod ---------------------------------------------------------

    /** iPod faceplate colorway, one of ClassipodTheme.COLORWAYS keys. */
    val classipodColorway = MutableStateFlow("Silver")

    /** Click sounds on wheel actions. */
    val classipodClicks = MutableStateFlow(true)

    /** Rotary steps per full wheel turn: Calm 24, Normal 36, Twitchy 48. */
    val classipodWheelSteps = MutableStateFlow(36)

    fun setClassipodColorway(value: String) {
        classipodColorway.value = value
        prefs.edit().putString(KEY_CLASSIPOD_COLORWAY, value).apply()
    }

    fun setClassipodClicks(value: Boolean) {
        classipodClicks.value = value
        prefs.edit().putBoolean(KEY_CLASSIPOD_CLICKS, value).apply()
    }

    fun setClassipodWheelSteps(value: Int) {
        classipodWheelSteps.value = value.coerceIn(12, 72)
        prefs.edit().putInt(KEY_CLASSIPOD_WHEEL_STEPS, classipodWheelSteps.value).apply()
    }

    fun setReduceAnimation(value: Boolean) {
        reduceAnimation.value = value
        if (value) highPerformanceMode.value = false
        val editor = prefs.edit().putBoolean(KEY_REDUCE_ANIMATION, value)
        if (value) editor.putBoolean(KEY_HIGH_PERFORMANCE_MODE, false)
        editor.apply()
    }

    fun setStopOnTaskRemoved(value: Boolean) {
        stopOnTaskRemoved.value = value
        prefs.edit().putBoolean(KEY_STOP_ON_TASK_REMOVED, value).apply()
    }

    fun setHideVolumeBar(value: Boolean) {
        hideVolumeBar.value = value
        prefs.edit().putBoolean(KEY_HIDE_VOLUME_BAR, value).apply()
    }

    fun setHideSongStatus(value: Boolean) {
        hideSongStatus.value = value
        prefs.edit().putBoolean(KEY_HIDE_SONG_STATUS, value).apply()
    }

    fun setSwipeToPlayNext(value: Boolean) {
        swipeToPlayNext.value = value
        prefs.edit().putBoolean(KEY_SWIPE_TO_PLAY_NEXT, value).apply()
    }

    fun setDontRepeatSuggestions(value: Boolean) {
        dontRepeatSuggestions.value = value
        prefs.edit().putBoolean(KEY_DONT_REPEAT_SUGGESTIONS, value).apply()
    }

    fun setPreferMusicOnly(value: Boolean) {
        preferMusicOnly.value = value
        prefs.edit().putBoolean(KEY_PREFER_MUSIC_ONLY, value).apply()
    }

    fun setSmartVersionAlignment(value: Boolean) {
        smartVersionAlignment.value = value
        prefs.edit().putBoolean(KEY_SMART_VERSION_ALIGNMENT, value).apply()
    }

    fun setReduceDynamicBlur(value: Boolean) {
        reduceDynamicBlur.value = value
        if (value) highPerformanceMode.value = false
        val editor = prefs.edit().putBoolean(KEY_REDUCE_BLUR, value)
        if (value) editor.putBoolean(KEY_HIGH_PERFORMANCE_MODE, false)
        editor.apply()
    }

    fun setLiquidGlass(value: Boolean) {
        liquidGlass.value = value
        prefs.edit().putBoolean(KEY_LIQUID_GLASS, value).apply()
    }

    fun setFoldingNavBar(value: Boolean) {
        foldingNavBar.value = value
        prefs.edit().putBoolean(KEY_FOLDING_NAV_BAR, value).apply()
    }

    fun setPodcastsEnabled(value: Boolean) {
        podcastsEnabled.value = value
        prefs.edit().putBoolean(KEY_PODCASTS_ENABLED, value).apply()
    }

    fun setLiquidGlassIntensity(value: Float) {
        val clamped = normalizeLiquidGlassIntensity(value)
        liquidGlassIntensity.value = clamped
        prefs.edit().putFloat(KEY_LIQUID_GLASS_INTENSITY, clamped).apply()
    }

    fun setGlassPerformance(value: Boolean) {
        glassPerformance.value = value
        prefs.edit().putBoolean(KEY_GLASS_PERFORMANCE, value).apply()
    }

    fun setHighPerformanceMode(value: Boolean) {
        highPerformanceMode.value = value
        if (value) {
            reduceAnimation.value = false
            reduceDynamicBlur.value = false
        }
        val editor = prefs.edit().putBoolean(KEY_HIGH_PERFORMANCE_MODE, value)
        if (value) {
            editor.putBoolean(KEY_REDUCE_ANIMATION, false)
            editor.putBoolean(KEY_REDUCE_BLUR, false)
        }
        editor.apply()
    }

    fun setPerformanceRefreshRate(value: Int) {
        val normalized = normalizePerformanceRefreshRate(value)
        performanceRefreshRate.value = normalized
        prefs.edit().putInt(KEY_PERFORMANCE_REFRESH_RATE, normalized).apply()
    }

    fun setLyricsBlur(value: Boolean) {
        lyricsBlur.value = value
        prefs.edit().putBoolean(KEY_LYRICS_BLUR, value).apply()
    }

    fun setLiveBlur(value: Boolean) {
        liveBlur.value = value
        prefs.edit().putBoolean(KEY_LIVE_BLUR, value).apply()
    }

    fun setPerfMonitor(value: Boolean) {
        perfMonitor.value = value
        prefs.edit().putBoolean(KEY_PERF_MONITOR, value).apply()
    }

    fun setTextGlow(value: Boolean) {
        textGlow.value = value
        prefs.edit().putBoolean(KEY_TEXT_GLOW, value).apply()
    }

    fun setShowNowPlayingLyrics(value: Boolean) {
        showNowPlayingLyrics.value = value
        prefs.edit().putBoolean(KEY_SHOW_NOW_PLAYING_LYRICS, value).apply()
    }

    fun setShowNextTrackStatus(value: Boolean) {
        showNextTrackStatus.value = value
        prefs.edit().putBoolean(KEY_SHOW_NEXT_TRACK_STATUS, value).apply()
    }

    fun setShowUpgradeBadge(value: Boolean) {
        showUpgradeBadge.value = value
        prefs.edit().putBoolean(KEY_SHOW_UPGRADE_BADGE, value).apply()
    }

    fun setShowLosslessBadge(value: Boolean) {
        showLosslessBadge.value = value
        prefs.edit().putBoolean(KEY_SHOW_LOSSLESS_BADGE, value).apply()
    }

    fun setShowHiResBadge(value: Boolean) {
        showHiResBadge.value = value
        prefs.edit().putBoolean(KEY_SHOW_HI_RES_BADGE, value).apply()
    }

    fun setLyricsOffsetMs(value: Int) {
        val normalized = value.coerceIn(MIN_LYRICS_OFFSET_MS, MAX_LYRICS_OFFSET_MS)
        if (lyricsOffsetMs.value == normalized) return
        lyricsOffsetMs.value = normalized
        prefs.edit().putInt(KEY_LYRICS_OFFSET_MS, normalized).apply()
    }

    /** Blank restores "follow the app language"; see [translationLanguage]. */
    fun setTranslationLanguage(value: String) {
        translationLanguage.value = value
        prefs.edit().putString(KEY_TRANSLATION_LANGUAGE, value).apply()
    }

    fun setSyncedLyrics(value: Boolean) {
        syncedLyrics.value = value
        prefs.edit().putBoolean(KEY_SYNCED_LYRICS, value).apply()
    }

    fun setLyricsSources(value: Set<LyricsSource>) {
        lyricsSources.value = value
        prefs.edit()
            .putString(KEY_LYRICS_SOURCES, value.joinToString(",") { it.name })
            // Everything that was on the list this choice was made from, so a
            // later build can tell a source the user turned off from one they
            // have never been shown. See [readLyricsSources].
            .putString(KEY_LYRICS_SOURCES_SEEN, LyricsSource.offered.joinToString(",") { it.name })
            .apply()
    }

    /**
     * Stored as a joined list of names rather than a string set: a name that
     * no longer exists — a source dropped in a later build — has to fall out
     * quietly, and the default when nothing has been saved is "all of them",
     * which a missing key and an empty set would otherwise be unable to tell
     * apart.
     *
     * A source *added* by an upgrade is enabled rather than left out. Absence
     * from a saved list is a decision only about the sources that list was
     * chosen from; a new one was never on it, so its absence says nothing, and
     * treating it as "off" would ship a source nobody could discover without
     * first going and looking for it. [KEY_LYRICS_SOURCES_SEEN] is what makes
     * the two cases distinguishable — before it existed, [LEGACY_SOURCES]
     * stands in as the list of everything there was to have an opinion about.
     */
    private fun readLyricsSources(): Set<LyricsSource> {
        val stored = prefs.getString(KEY_LYRICS_SOURCES, null)
            ?: return LyricsSource.offered.toSet()
        val chosen = stored.split(",").toSources()
        val seen = prefs.getString(KEY_LYRICS_SOURCES_SEEN, null)
            ?.split(",")?.toSources()
            ?: LEGACY_SOURCES
        return (chosen + LyricsSource.entries.filter { it !in seen }).filterNot { it.hidden }.toSet()
    }

    private fun List<String>.toSources(): Set<LyricsSource> =
        mapNotNull { name -> LyricsSource.entries.firstOrNull { it.name == name } }.toSet()

    /**
     * The sources that existed before [KEY_LYRICS_SOURCES_SEEN] was written.
     * Fixed forever: it describes what an old build could have saved, so it
     * does not grow when [LyricsSource] does.
     */
    private val LEGACY_SOURCES = setOf(
        LyricsSource.LYRICS_PLUS,
        LyricsSource.PAXSENIX,
        LyricsSource.BETTER_LYRICS,
        LyricsSource.SIMP_MUSIC,
        LyricsSource.KUGOU,
        LyricsSource.LRCLIB,
        LyricsSource.MUSIXMATCH,
        LyricsSource.GENIUS,
    )

    fun setLyricsSourceOrder(value: List<LyricsSource>) {
        lyricsSourceOrder.value = value
        prefs.edit().putString(KEY_LYRICS_SOURCE_ORDER, value.joinToString(",") { it.name }).apply()
    }

    /**
     * A named source dropped from the stored order — an upgrade removed or
     * hid it since it was saved — falls out on read; one added since slots in
     * after its declared neighbour (see [LyricsSource.ordered]), so a fresh
     * install and an upgraded one agree on where a new source lands until the
     * user says otherwise.
     */
    private fun readLyricsSourceOrder(): List<LyricsSource> {
        val stored = prefs.getString(KEY_LYRICS_SOURCE_ORDER, null)
            ?: return LyricsSource.offered
        val saved = stored.split(",")
            .mapNotNull { name -> LyricsSource.entries.firstOrNull { it.name == name } }
        return LyricsSource.ordered(saved)
    }

    fun setPrioritizeSyllableSync(value: Boolean) {
        prioritizeSyllableSync.value = value
        prefs.edit().putBoolean(KEY_PRIORITIZE_SYLLABLE_SYNC, value).apply()
    }

    fun setPaxSenixApiKey(value: String) {
        val normalized = com.music.bitchord.data.lyrics.normalizePaxSenixApiKey(value)
        paxSenixApiKey.value = normalized
        prefs.edit().putString(KEY_PAXSENIX_API_KEY, normalized).apply()
        com.music.bitchord.data.lyrics.PaxSenix.setApiKey(normalized)
    }

    /**
     * Puts the source list, its order and [prioritizeSyllableSync] back the
     * way a fresh install finds them. [syncedLyrics] itself is left alone —
     * this is "start over on *which* lyrics", not "turn lyrics off".
     */
    fun resetLyricsSourceSettings() {
        setLyricsSources(LyricsSource.offered.toSet())
        setLyricsSourceOrder(LyricsSource.offered)
        setPrioritizeSyllableSync(false)
    }

    fun setAnimatedCanvas(value: Boolean) {
        animatedCanvas.value = value
        prefs.edit().putBoolean(KEY_ANIMATED_CANVAS, value).apply()
    }

    fun setCanvasOverCellular(value: Boolean) {
        canvasOverCellular.value = value
        prefs.edit().putBoolean(KEY_CANVAS_OVER_CELLULAR, value).apply()
    }

    fun setSpotifyCanvasAutoHide(value: Boolean) {
        spotifyCanvasAutoHide.value = value
        prefs.edit().putBoolean(KEY_SPOTIFY_CANVAS_AUTO_HIDE, value).apply()
    }

    fun setPrioritizeSpotifyCanvas(value: Boolean) {
        prioritizeSpotifyCanvas.value = value
        prefs.edit().putBoolean(KEY_PRIORITIZE_SPOTIFY_CANVAS, value).apply()
    }

    fun setSpotifyCanvasEnabled(value: Boolean) {
        spotifyCanvasEnabled.value = value
        prefs.edit().putBoolean(KEY_SPOTIFY_CANVAS_ENABLED, value).apply()
        // Prioritising a source that is switched off would be a contradiction
        // the settings screen then has to explain; switching Spotify off puts
        // the order back to the default and leaves Apple in front.
        if (!value && prioritizeSpotifyCanvas.value) {
            prioritizeSpotifyCanvas.value = false
            prefs.edit().putBoolean(KEY_PRIORITIZE_SPOTIFY_CANVAS, false).apply()
        }
    }

    fun setFullBleedArtwork(value: Boolean) {
        fullBleedArtwork.value = value
        prefs.edit().putBoolean(KEY_FULL_BLEED_ARTWORK, value).apply()
    }

    fun setZoomOutAlbumArt(value: Boolean) {
        zoomOutAlbumArt.value = value
        prefs.edit().putBoolean(KEY_ZOOM_OUT_ALBUM_ART, value).apply()
    }

    fun setShowTotalDuration(value: Boolean) {
        showTotalDuration.value = value
        prefs.edit().putBoolean(KEY_SHOW_TOTAL_DURATION, value).apply()
    }

    fun setReplayPeriod(value: ReplayPeriod) {
        if (replayPeriod.value == value) return
        replayPeriod.value = value
        prefs.edit().putString(KEY_REPLAY_PERIOD, value.name).apply()
    }

    fun setLegacyMeshGradient(value: Boolean) {
        legacyMeshGradient.value = value
        prefs.edit().putBoolean(KEY_LEGACY_MESH_GRADIENT, value).apply()
    }

    fun setLastPlayerScreen(value: LastPlayerScreen) {
        if (lastPlayerScreen.value == value) return
        lastPlayerScreen.value = value
        prefs.edit().putString(KEY_LAST_PLAYER_SCREEN, value.name).apply()
    }

    /**
     * Clamped to [DEFAULT_CACHE_LIMIT_BYTES]..[MAX_CACHE_LIMIT_BYTES] — the floor is the default, not zero.
     * Anything past [MAX_CACHE_LIMIT_BYTES] is [UNLIMITED_CACHE_LIMIT_BYTES].
     */
    fun setAudioCacheLimitBytes(value: Long) {
        val clamped = clampCacheLimit(value)
        audioCacheLimitBytes.value = clamped
        prefs.edit().putLong(KEY_CACHE_LIMIT, clamped).apply()
    }

    private fun clampCacheLimit(value: Long): Long =
        if (value > MAX_CACHE_LIMIT_BYTES) UNLIMITED_CACHE_LIMIT_BYTES
        else value.coerceAtLeast(DEFAULT_CACHE_LIMIT_BYTES)

    fun setShowCacheFolder(value: Boolean) {
        showCacheFolder.value = value
        prefs.edit().putBoolean(KEY_SHOW_CACHE_FOLDER, value).apply()
    }

    fun setLastfmEnabled(value: Boolean) {
        lastfmEnabled.value = value
        prefs.edit().putBoolean(KEY_LASTFM_ENABLED, value).apply()
    }

    fun setLastfmUsername(value: String) {
        lastfmUsername.value = value
        prefs.edit().putString(KEY_LASTFM_USERNAME, value).apply()
    }

    fun setLastfmSessionKey(value: String) {
        lastfmSessionKey.value = value
        prefs.edit().putString(KEY_LASTFM_SESSION_KEY, value).apply()
    }

    fun setLastfmApiKey(value: String) {
        lastfmApiKey.value = value
        prefs.edit().putString(KEY_LASTFM_API_KEY, value).apply()
    }

    fun setLastfmSecret(value: String) {
        lastfmSecret.value = value
        prefs.edit().putString(KEY_LASTFM_SECRET, value).apply()
    }

    fun setLastfmEndpoint(value: String) {
        lastfmEndpoint.value = value
        prefs.edit().putString(KEY_LASTFM_ENDPOINT, value).apply()
    }

    fun setSpotifySpdcToken(value: String) {
        synchronized(spotifySessionLock) {
            val normalized = value.takeIf { it.isNotBlank() }
            if (lastObservedSpotifyCookie != normalized || spotifySpdcToken.value != value) {
                lastObservedSpotifyCookie = normalized
                spotifySessionGenerationValue++
            }
            spotifySpdcToken.value = value
            SpotifyToken.invalidate()
            if (::prefs.isInitialized) {
                prefs.edit().putString(KEY_SPOTIFY_SPDC_TOKEN, value).apply()
            }
        }
    }

    fun setLastfmScrobbleEnabled(value: Boolean) {
        lastfmScrobbleEnabled.value = value
        if (!value) lastfmNowPlaying.value = false
        prefs.edit()
            .putBoolean(KEY_LASTFM_SCROBBLE_ENABLED, value)
            .putBoolean(KEY_LASTFM_NOW_PLAYING, if (value) lastfmNowPlaying.value else false)
            .apply()
    }

    fun setLastfmNowPlaying(value: Boolean) {
        if (!lastfmScrobbleEnabled.value && value) return
        lastfmNowPlaying.value = value
        prefs.edit().putBoolean(KEY_LASTFM_NOW_PLAYING, value).apply()
    }

    fun setOutputPcmMode(value: OutputPcmMode) {
        outputPcmMode.value = value
        prefs.edit().putString(KEY_OUTPUT_PCM_MODE, value.name).apply()
    }

    fun setBitPerfect(value: Boolean) {
        bitPerfect.value = value
        prefs.edit().putBoolean(KEY_BIT_PERFECT, value).apply()
    }

    fun setBitPerfectPath(value: BitPerfectPath) {
        bitPerfectPath.value = value
        prefs.edit().putString(KEY_BIT_PERFECT_PATH, value.name).apply()
    }

    fun setConvertForLimitedDac(value: Boolean) {
        convertForLimitedDac.value = value
        prefs.edit().putBoolean(KEY_CONVERT_FOR_LIMITED_DAC, value).apply()
    }

    /** Sets the face the whole app is set in. */
    fun setAppFont(value: String) {
        appFont.value = value
        prefs.edit().putString(KEY_APP_FONT, value).apply()
    }

    /** Sets the face the listener brought, as a path in the app's own storage. */
    fun setCustomFontPath(value: String?) {
        customFontPath.value = value
        prefs.edit().putString(KEY_CUSTOM_FONT_PATH, value).apply()
    }

    /** Sets whether Arabic and Urdu text gets faces of its own. */
    fun setScriptFonts(value: Boolean) {
        scriptFonts.value = value
        prefs.edit().putBoolean(KEY_SCRIPT_FONTS, value).apply()
    }

    /** Sets how many downloads run at once. Clamped to 1..6. */
    fun setConcurrentDownloads(value: Int) {
        val clamped = value.coerceIn(MIN_CONCURRENT_DOWNLOADS, MAX_CONCURRENT_DOWNLOADS)
        concurrentDownloads.value = clamped
        prefs.edit().putInt(KEY_CONCURRENT_DOWNLOADS, clamped).apply()
    }

    fun setPreferUsbDac(value: Boolean) {
        preferUsbDac.value = value
        prefs.edit().putBoolean(KEY_PREFER_USB_DAC, value).apply()
    }

    fun setLoudnessOffOnSpeaker(value: Boolean) {
        loudnessOffOnSpeaker.value = value
        prefs.edit().putBoolean(KEY_LOUDNESS_OFF_ON_SPEAKER, value).apply()
    }

    fun setLoudnessNormalization(value: Boolean) {
        loudnessNormalization.value = value
        prefs.edit().putBoolean(KEY_LOUDNESS_NORMALIZATION, value).apply()
    }

    fun setExportDownloads(value: Boolean) {
        exportDownloads.value = value
        prefs.edit().putBoolean(KEY_EXPORT_DOWNLOADS, value).apply()
    }

    /**
     * Whether the listener has ever set [downloadLikedSongs] themselves. A
     * Liked Music record from before the setting existed carries the only
     * choice there is; see [DownloadedPlaylistSync.reconcileLikedSwitch].
     */
    val downloadLikedSongsChosen: Boolean
        get() = ::prefs.isInitialized && prefs.contains(KEY_DOWNLOAD_LIKED_SONGS)

    fun setDownloadLikedSongs(value: Boolean) {
        downloadLikedSongs.value = value
        prefs.edit().putBoolean(KEY_DOWNLOAD_LIKED_SONGS, value).apply()
    }

    fun setLastfmPrimaryArtistOnly(value: Boolean) {
        lastfmPrimaryArtistOnly.value = value
        prefs.edit().putBoolean(KEY_LASTFM_PRIMARY_ARTIST_ONLY, value).apply()
    }

    fun setScrobbleMinDuration(value: Int) {
        scrobbleMinDuration.value = value
        prefs.edit().putInt(KEY_SCROBBLE_MIN_DURATION, value).apply()
    }

    fun setScrobbleDelayPercent(value: Float) {
        scrobbleDelayPercent.value = value
        prefs.edit().putFloat(KEY_SCROBBLE_DELAY_PERCENT, value).apply()
    }

    fun setScrobbleDelaySeconds(value: Int) {
        scrobbleDelaySeconds.value = value
        prefs.edit().putInt(KEY_SCROBBLE_DELAY_SECONDS, value).apply()
    }

    fun setListenBrainzEnabled(value: Boolean) {
        listenBrainzEnabled.value = value
        prefs.edit().putBoolean(KEY_LISTENBRAINZ_ENABLED, value).apply()
    }

    fun setListenBrainzToken(value: String) {
        listenBrainzToken.value = value
        prefs.edit().putString(KEY_LISTENBRAINZ_TOKEN, value).apply()
    }

    fun setListenBrainzPrimaryArtistOnly(value: Boolean) {
        listenBrainzPrimaryArtistOnly.value = value
        prefs.edit().putBoolean(KEY_LISTENBRAINZ_PRIMARY_ARTIST_ONLY, value).apply()
    }

    /** Writes through to the encrypted store; pass "" to disconnect. */
    fun setDiscordToken(value: String) {
        discordToken.value = value
        authStore.discordToken = value.ifEmpty { null }
    }

    fun setDiscordAccount(username: String, name: String, avatar: String?) {
        discordUsername.value = username
        discordName.value = name
        discordAvatar.value = avatar.orEmpty()
        prefs.edit()
            .putString(KEY_DISCORD_USERNAME, username)
            .putString(KEY_DISCORD_NAME, name)
            .putString(KEY_DISCORD_AVATAR, avatar.orEmpty())
            .apply()
    }

    fun setDiscordRpcEnabled(value: Boolean) {
        discordRpcEnabled.value = value
        prefs.edit().putBoolean(KEY_DISCORD_RPC_ENABLED, value).apply()
    }

    fun setDiscordUseDetails(value: Boolean) {
        discordUseDetails.value = value
        prefs.edit().putBoolean(KEY_DISCORD_USE_DETAILS, value).apply()
    }

    fun setDiscordShowAudioQuality(value: Boolean) {
        discordShowAudioQuality.value = value
        prefs.edit().putBoolean(KEY_DISCORD_SHOW_AUDIO_QUALITY, value).apply()
    }

    fun setDiscordAdvancedMode(value: Boolean) {
        discordAdvancedMode.value = value
        prefs.edit().putBoolean(KEY_DISCORD_ADVANCED_MODE, value).apply()
    }

    fun setDiscordStatus(value: String) {
        discordStatus.value = value
        prefs.edit().putString(KEY_DISCORD_STATUS, value).apply()
    }

    fun setDiscordActivityType(value: String) {
        discordActivityType.value = value
        prefs.edit().putString(KEY_DISCORD_ACTIVITY_TYPE, value).apply()
    }

    fun setDiscordActivityName(value: String) {
        discordActivityName.value = value
        prefs.edit().putString(KEY_DISCORD_ACTIVITY_NAME, value).apply()
    }

    fun setDiscordButton1Text(value: String) {
        discordButton1Text.value = value
        prefs.edit().putString(KEY_DISCORD_BUTTON_1_TEXT, value).apply()
    }

    fun setDiscordButton1Url(value: String) {
        discordButton1Url.value = value
        prefs.edit().putString(KEY_DISCORD_BUTTON_1_URL, value).apply()
    }

    fun setDiscordButton1Visible(value: Boolean) {
        discordButton1Visible.value = value
        prefs.edit().putBoolean(KEY_DISCORD_BUTTON_1_VISIBLE, value).apply()
    }

    fun setDiscordButton2Text(value: String) {
        discordButton2Text.value = value
        prefs.edit().putString(KEY_DISCORD_BUTTON_2_TEXT, value).apply()
    }

    fun setDiscordButton2Url(value: String) {
        discordButton2Url.value = value
        prefs.edit().putString(KEY_DISCORD_BUTTON_2_URL, value).apply()
    }

    fun setDiscordButton2Visible(value: Boolean) {
        discordButton2Visible.value = value
        prefs.edit().putBoolean(KEY_DISCORD_BUTTON_2_VISIBLE, value).apply()
    }

    fun setDiscordInfoDismissed(value: Boolean) {
        discordInfoDismissed.value = value
        prefs.edit().putBoolean(KEY_DISCORD_INFO_DISMISSED, value).apply()
    }

    fun setReplayGenres(value: Boolean) {
        replayGenres.value = value
        prefs.edit().putBoolean(KEY_REPLAY_GENRES, value).apply()
    }

    fun setFilterNonMusicAudio(value: Boolean) {
        filterNonMusicAudio.value = value
        prefs.edit().putBoolean(KEY_FILTER_NON_MUSIC_AUDIO, value).apply()
    }

    fun setLocalMusicSort(value: LocalMusicSort) {
        localMusicSort.value = value
        prefs.edit().putString(KEY_LOCAL_MUSIC_SORT, value.name).apply()
    }

    fun setDownloadedMusicSort(value: LocalMusicSort) {
        downloadedMusicSort.value = value
        prefs.edit().putString(KEY_DOWNLOADED_MUSIC_SORT, value.name).apply()
    }

    fun setLibrarySort(value: LibrarySort) {
        librarySort.value = value
        prefs.edit().putString(KEY_LIBRARY_SORT, value.name).apply()
    }

    fun setLibraryReplayVisible(value: Boolean) {
        libraryReplayVisible.value = value
        prefs.edit().putBoolean(KEY_LIBRARY_REPLAY_VISIBLE, value).apply()
    }

    fun setDetailSongSort(browseId: String, value: SongSort) {
        detailSongSorts.value = detailSongSorts.value + (browseId to value)
        prefs.edit().putString(
            KEY_DETAIL_SONG_SORTS,
            detailSongSorts.value.entries.joinToString(",") { (id, sort) -> "$id=${sort.name}" },
        ).apply()
    }

    fun setLocalMusicViewType(value: LibraryViewType) {
        localMusicViewType.value = value
        prefs.edit().putString(KEY_LOCAL_MUSIC_VIEW_TYPE, value.name).apply()
    }

    fun setDownloadedMusicViewType(value: LibraryViewType) {
        downloadedMusicViewType.value = value
        prefs.edit().putString(KEY_DOWNLOADED_MUSIC_VIEW_TYPE, value.name).apply()
    }

    fun setHomeRecentsViewType(value: LibraryViewType) {
        homeRecentsViewType.value = value
        prefs.edit().putString(KEY_HOME_RECENTS_VIEW_TYPE, value.name).apply()
    }

    fun setLibraryPlaylistsViewType(value: LibraryViewType) {
        libraryPlaylistsViewType.value = value
        prefs.edit().putString(KEY_LIBRARY_PLAYLISTS_VIEW_TYPE, value.name).apply()
    }

    fun setHomeFlowVisible(value: Boolean) {
        homeFlowVisible.value = value
        prefs.edit().putBoolean(KEY_HOME_FLOW_VISIBLE, value).apply()
    }

    fun setLocalMusicFolderUri(value: String) {
        localMusicFolderUri.value = value
        prefs.edit().putString(KEY_LOCAL_MUSIC_FOLDER_URI, value).apply()
    }

    fun setWebDavUrl(value: String) {
        val normalized = value.trim().trimEnd('/')
        webdavUrl.value = normalized
        prefs.edit().putString(KEY_WEBDAV_URL, normalized).apply()
        publishWebDavAuth()
    }

    fun setWebDavUsername(value: String) {
        val normalized = value.trim()
        webdavUsername.value = normalized
        prefs.edit().putString(KEY_WEBDAV_USERNAME, normalized).apply()
        publishWebDavAuth()
    }

    /** Writes through to the encrypted store; pass "" to forget. */
    fun setWebDavPassword(value: String) {
        webdavPassword.value = value
        authStore.webdavPassword = value.ifEmpty { null }
        publishWebDavAuth()
    }

    fun clearWebDav() {
        setWebDavUrl("")
        setWebDavUsername("")
        setWebDavPassword("")
    }

    fun setSmbHost(value: String) {
        val normalized = value.trim()
        smbHost.value = normalized
        prefs.edit().putString(KEY_SMB_HOST, normalized).apply()
        publishSmbAuth()
    }

    fun setSmbShare(value: String) {
        val normalized = value.trim().trim('/')
        smbShare.value = normalized
        prefs.edit().putString(KEY_SMB_SHARE, normalized).apply()
        publishSmbAuth()
    }

    fun setSmbBasePath(value: String) {
        val normalized = value.trim().trim('/')
        smbBasePath.value = normalized
        prefs.edit().putString(KEY_SMB_BASE_PATH, normalized).apply()
        publishSmbAuth()
    }

    fun setSmbUsername(value: String) {
        val normalized = value.trim()
        smbUsername.value = normalized
        prefs.edit().putString(KEY_SMB_USERNAME, normalized).apply()
        publishSmbAuth()
    }

    /** Writes through to the encrypted store; pass "" to forget. */
    fun setSmbPassword(value: String) {
        smbPassword.value = value
        authStore.smbPassword = value.ifEmpty { null }
        publishSmbAuth()
    }

    fun clearSmb() {
        setSmbHost("")
        setSmbShare("")
        setSmbBasePath("")
        setSmbUsername("")
        setSmbPassword("")
    }

    private fun publishSmbAuth() {
        if (!this::prefs.isInitialized || !this::authStore.isInitialized) return
        com.music.bitchord.data.smb.SmbAuth.update(
            smbHost.value,
            smbShare.value,
            smbBasePath.value,
            smbUsername.value,
            smbPassword.value,
        )
    }

    private fun publishWebDavAuth() {
        if (!this::prefs.isInitialized || !this::authStore.isInitialized) return
        com.music.bitchord.data.webdav.WebDavAuth.update(
            webdavUrl.value,
            webdavUsername.value,
            webdavPassword.value,
        )
        // The host is the listener's own storage, so it keeps working while
        // the internet is off — see [com.music.bitchord.data.NetworkPolicy].
        com.music.bitchord.data.NetworkPolicy.setLocalHost(
            com.music.bitchord.data.webdav.WebDavConfig.hostOf(webdavUrl.value),
        )
    }

    private fun readLocalMusicSort(key: String): LocalMusicSort =
        prefs.getString(key, null)
            ?.let { saved -> LocalMusicSort.entries.firstOrNull { it.name == saved } }
            ?: LocalMusicSort.TITLE_ASC

    private fun readLibraryViewType(key: String, fallback: LibraryViewType = LibraryViewType.LIST): LibraryViewType =
        prefs.getString(key, null)
            ?.let { saved -> LibraryViewType.entries.firstOrNull { it.name == saved } }
            ?: fallback

    /**
     * Pins or unpins [browseId], returning whether it is pinned afterwards.
     *
     * Pinning past [MAX_PINNED_PLAYLISTS] is refused rather than evicting the
     * oldest pin: a silent swap would mean a playlist someone pinned on purpose
     * disappears from the row without them ever having touched it, the moment
     * they pin a sixth. Unpinning always succeeds.
     */
    fun togglePinnedPlaylist(browseId: String): Boolean {
        val current = pinnedPlaylists.value
        val updated = when {
            browseId in current -> current - browseId
            current.size >= MAX_PINNED_PLAYLISTS -> return false
            else -> current + browseId
        }
        pinnedPlaylists.value = updated
        prefs.edit().putString(KEY_PINNED_PLAYLISTS, updated.joinToString(",")).apply()
        return browseId in updated
    }

    private fun readDetailSongSorts(): Map<String, SongSort> =
        prefs.getString(KEY_DETAIL_SONG_SORTS, null)
            ?.split(",")
            ?.mapNotNull { entry ->
                val id = entry.substringBefore('=', "")
                val sort = SongSort.entries.firstOrNull { it.name == entry.substringAfter('=', "") }
                if (id.isBlank() || sort == null) null else id to sort
            }
            ?.toMap()
            ?: emptyMap()

    private fun readPinnedPlaylists(): List<String> {
        val stored = prefs.getString(KEY_PINNED_PLAYLISTS, null) ?: return emptyList()
        return stored.split(",").filter { it.isNotBlank() }
    }

    /** Forgets the account: token and cached profile. */
    fun clearDiscordAccount() {
        setDiscordToken("")
        setDiscordAccount("", "", null)
    }

    // -- Backup --------------------------------------------------------------

    /**
     * Every stored preference, for an export.
     *
     * Read off the preference file wholesale rather than assembled from the
     * flows above, so a setting added in a later build is in the backup the day
     * it is added instead of the day somebody remembers to list it here. What is
     * *left out* is therefore the part worth stating explicitly, and it is
     * [SECRETS]: an export is a file the user is about to put in Drive or a
     * chat, and a scrobbler session key or an API secret in it is a credential
     * that has left the device in plain text. Signing back in after a restore is
     * a minute; a leaked session key is not recoverable at all.
     *
     * The Discord token is not here for the same reason and one more: it never
     * reaches this file. It lives in the encrypted store — see [AuthStore] — and
     * so does the YouTube cookie, which means neither can be exported by
     * accident.
     */
    fun exportPrefs(): Map<String, Any?> {
        if (!this::prefs.isInitialized) return emptyMap()
        return prefs.all.filterKeys { it !in SECRETS && it !in DEVICE_LOCAL }
    }

    /**
     * Replaces the preference file with [values] and re-reads it.
     *
     * A replace, not a merge: a partial restore leaves a device holding half of
     * one configuration and half of another, which is the one outcome nobody
     * asked for. Keys in [SECRETS] survive untouched — they were never in the
     * file being restored from, and clearing them would sign the user out of
     * services the backup has nothing to say about.
     */
    fun importPrefs(values: Map<String, Any?>) {
        if (!this::prefs.isInitialized) return
        val kept = prefs.all.filterKeys { it in SECRETS || it in DEVICE_LOCAL }
        prefs.edit().apply {
            clear()
            val incoming = values.filterKeys { it !in SECRETS && it !in DEVICE_LOCAL }
            (kept + incoming).forEach { (key, value) ->
                when (value) {
                    is Boolean -> putBoolean(key, value)
                    is Int -> putInt(key, value)
                    is Long -> putLong(key, value)
                    is Float -> putFloat(key, value)
                    is String -> putString(key, value)
                    is Set<*> -> putStringSet(key, value.filterIsInstance<String>().toSet())
                    else -> Unit
                }
            }
        }.apply()
        reload()
    }

    /**
     * Preferences an export must not carry — credentials, not configuration.
     * See [exportPrefs].
     */
    private val SECRETS = setOf(
        KEY_LASTFM_SESSION_KEY,
        KEY_LASTFM_API_KEY,
        KEY_LASTFM_SECRET,
        KEY_LISTENBRAINZ_TOKEN,
        KEY_SPOTIFY_SPDC_TOKEN,
        KEY_PAXSENIX_API_KEY,
    )

    /**
     * Preferences that describe *this device* rather than this configuration,
     * and so are neither exported nor overwritten by an import.
     *
     * [Downloads][com.music.bitchord.download.Downloads] keeps its record of
     * what is saved in this same preference file, and that record is a list of
     * files on this phone's storage. Carrying it into a backup would restore a
     * folder full of tracks that are not here; clearing it on import would leave
     * the files on disk with nothing pointing at them, which is worse — the
     * Downloads page would read as empty while the space stayed used.
     */
    private val DEVICE_LOCAL = setOf(
        "downloaded_tracks",
        "downloaded_tracks_metadata",
        "downloaded_collections",
        KEY_LOCAL_MUSIC_FOLDER_URI,
        KEY_LAST_VERSION_CODE,
        // Whether this install's old Automix store has been cleared: a backup
        // from before the move would otherwise run it again over the new one.
        com.music.bitchord.playback.smart.AutomixMigration.KEY_DONE,
        // Which stretch of this phone's listening the Replay was left on.
        KEY_REPLAY_PERIOD,
    )

    const val DEFAULT_CACHE_LIMIT_BYTES = 512L * 1024 * 1024
    const val MAX_CACHE_LIMIT_BYTES = 10L * 1024 * 1024 * 1024

    /** The cache limit with no ceiling: only free storage bounds it. */
    const val UNLIMITED_CACHE_LIMIT_BYTES = Long.MAX_VALUE

    const val MIN_LYRICS_OFFSET_MS = -5_000
    const val MAX_LYRICS_OFFSET_MS = 5_000

    const val DEFAULT_UPGRADE_LENGTH_SLACK_SECONDS = 3
    const val MIN_UPGRADE_LENGTH_SLACK_SECONDS = 0
    const val MAX_UPGRADE_LENGTH_SLACK_SECONDS = 10

    const val MIN_LIQUID_GLASS_INTENSITY = 0.1f
    const val MAX_LIQUID_GLASS_INTENSITY = 1f

    /** Mid-soft transport corners: visibly rounder than the old glyphs, not pills. */
    const val DEFAULT_TRANSPORT_SMOOTHNESS = 0.55f

    fun normalizeLiquidGlassIntensity(value: Float): Float =
        value.coerceIn(MIN_LIQUID_GLASS_INTENSITY, MAX_LIQUID_GLASS_INTENSITY)

    private const val DEFAULT_PERFORMANCE_REFRESH_RATE = 120

    private fun normalizePerformanceRefreshRate(value: Int): Int =
        value.takeIf { it in 50..240 } ?: DEFAULT_PERFORMANCE_REFRESH_RATE

    private const val KEY_QUALITY_LEGACY = "audio_quality"
    private const val KEY_QUALITY_WIFI = "audio_quality_wifi"
    private const val KEY_QUALITY_CELLULAR = "audio_quality_cellular"
    private const val KEY_UPGRADE_LENGTH_SLACK_SECONDS = "upgrade_length_slack_seconds"
    private const val KEY_QUALITY_DOWNLOAD = "audio_quality_download"
    private const val KEY_WIFI_ONLY_DOWNLOADS = "wifi_only_downloads"
    private const val KEY_EXPORT_DOWNLOADS = "export_downloads"
    private const val KEY_DOWNLOAD_LIKED_SONGS = "download_liked_songs"
    private const val KEY_LOSSLESS = "lossless_audio"
    private const val KEY_CROSSFADE = "crossfade_seconds"
    private const val KEY_SMART_FADE = "smart_fade_enabled"
    private const val KEY_AUTOMIX_ART_TRANSITION = "automix_art_transition"
    private const val KEY_AUTOMIX_MINI_ART_TRANSITION = "automix_mini_art_transition"
    private const val KEY_SLEEP_TIMER_FADE_OUT = "sleep_timer_fade_out"
    private const val KEY_SEAMLESS_QUALITY_UPGRADE = "seamless_quality_upgrade"
    private const val KEY_YOUTUBE_PREMIUM_AUDIO = "youtube_premium_audio"
    private const val KEY_AUTO_UPGRADE_LOCAL_STORAGE = "auto_upgrade_local_storage"
    private const val KEY_AUTOMIX_PERFORMANCE_MODE = "automix_performance_mode"
    private const val KEY_HOME_PROVIDER = "home_provider"
    private const val KEY_SKIP_SILENCE = "skip_silence"
    private const val KEY_OUTPUT_PCM_MODE = "output_pcm_mode"
    private const val KEY_BIT_PERFECT = "bit_perfect"
    private const val KEY_BIT_PERFECT_PATH = "bit_perfect_path"
    private const val KEY_CONVERT_FOR_LIMITED_DAC = "convert_for_limited_dac"
    private const val KEY_PREFER_USB_DAC = "prefer_usb_dac"
    private const val KEY_PLAYER_VOLUME = "player_volume"
    private const val KEY_LOUDNESS_NORMALIZATION = "loudness_normalization"
    private const val KEY_LOUDNESS_OFF_ON_SPEAKER = "loudness_off_on_speaker"
    private const val KEY_SPATIAL_AUDIO = "spatial_audio"
    private const val KEY_LIQUID_GLASS_HAPTICS = "liquid_glass_haptics"
    private const val KEY_HIDE_STATUS_BAR_IN_PLAYER = "hide_status_bar_in_player"
    private const val KEY_SIMULATED_ATMOS = "simulated_atmos"
    private const val KEY_UNSUPPORTED_DOLBY_ATMOS = "dolby_atmos_unsupported"
    /** Sticky: read back at every launch, written only by [setOfflineMode]. */
    private const val KEY_OFFLINE_MODE = "offline_mode"
    /** Stored by name so an unknown value falls back rather than crashing. */
    private const val KEY_SING_METHOD = "sing_method"
    private const val KEY_SING_LEVEL = "sing_level"
    private const val KEY_EQ_ENABLED = "equalizer_enabled"
    private const val KEY_EQ_MODE = "equalizer_mode"
    private const val KEY_EQ_TONE_X = "equalizer_tone_x"
    private const val KEY_EQ_TONE_Y = "equalizer_tone_y"
    private const val KEY_EQ_FOCUSED = "equalizer_focused"
    private const val KEY_EQ_BALANCE = "equalizer_balance"
    private const val KEY_EQ_BANDS = "equalizer_bands"
    private const val KEY_JAMESDSP_ENABLED = "jamesdsp_enabled"
    private const val KEY_JAMESDSP_BASS_DB = "jamesdsp_bass_db"
    private const val KEY_JAMESDSP_STEREO = "jamesdsp_stereo_level"
    private const val KEY_JAMESDSP_TUBE = "jamesdsp_tube_level"
    private const val KEY_JAMESDSP_REVERB = "jamesdsp_reverb_preset"
    private const val KEY_JAMESDSP_PREGAIN_DB = "jamesdsp_pregain_db"
    private const val KEY_JAMESDSP_LIMITER = "jamesdsp_limiter"
    private const val KEY_SPEED = "playback_speed"
    private const val KEY_THEME = "theme_mode"
    private const val KEY_APP_UI = "app_ui"
    private const val KEY_CLASSIPOD_COLORWAY = "classipod_colorway"
    private const val KEY_CLASSIPOD_CLICKS = "classipod_clicks"
    private const val KEY_CLASSIPOD_WHEEL_STEPS = "classipod_wheel_steps"
    private const val KEY_AUTOPLAY = "autoplay"
    private const val KEY_TRANSPORT_SMOOTHNESS = "transport_smoothness"
    private const val KEY_PLAYER_ACCENT = "player_accent_color"
    private const val KEY_PLAYER_SEEKBAR = "player_seekbar_color"
    private const val KEY_PLAYER_TEXT = "player_text_color"
    private const val KEY_PLAYER_LYRICS = "player_lyrics_color"
    private const val KEY_PLAYER_LYRICS_BUTTONS = "player_lyrics_buttons_color"
    private const val KEY_PLAYER_LYRICS_SOURCE = "player_lyrics_source_color"
    private const val KEY_RECENT_PLAYER_COLORS = "recent_player_colors"
    private const val KEY_HOME_SHELF_ORDER = "home_shelf_order"
    private const val KEY_HIDDEN_HOME_SHELVES = "hidden_home_shelves"
    private const val KEY_HOME_REPLAY_VISIBLE = "home_replay_visible"
    private const val KEY_BLOCK_AI_MUSIC = "block_ai_music"

    /** Sentinel for "no override"; distinct from every opaque ARGB value. */
    private const val RESET_COLOR = Int.MIN_VALUE
    private const val MAX_RECENT_PLAYER_COLORS = 12
    private const val KEY_SHUFFLE_ENABLED = "shuffle_enabled"
    private const val KEY_REPEAT_MODE = "repeat_mode"
    private const val KEY_NERD_STATS = "show_nerd_stats"
    private const val KEY_BEST_PART = "show_best_part"
    private const val KEY_CACHE_LIMIT = "audio_cache_limit_bytes"

    private const val KEY_CONCURRENT_DOWNLOADS = "concurrent_downloads"

    private const val KEY_APP_FONT = "app_font"
    private const val KEY_APP_FONT_DEFAULT = "default"
    private const val KEY_CUSTOM_FONT_PATH = "custom_font_path"
    private const val KEY_SCRIPT_FONTS = "script_fonts"

    /** Downloads in flight at once, when the listener has not said otherwise. */
    const val DEFAULT_CONCURRENT_DOWNLOADS = 4

    /** The narrowest queue worth having. */
    const val MIN_CONCURRENT_DOWNLOADS = 1

    /** The widest queue: past this the phone is the limit, not the setting. */
    const val MAX_CONCURRENT_DOWNLOADS = 6
    private const val KEY_REDUCE_ANIMATION = "reduce_animation"
    private const val KEY_HIGH_PERFORMANCE_MODE = "high_performance_mode"
    private const val KEY_PERFORMANCE_REFRESH_RATE = "performance_refresh_rate"
    private const val KEY_STOP_ON_TASK_REMOVED = "stop_on_task_removed"
    private const val KEY_HIDE_VOLUME_BAR = "hide_volume_bar"
    private const val KEY_HIDE_SONG_STATUS = "hide_song_status"
    private const val KEY_SWIPE_TO_PLAY_NEXT = "swipe_to_play_next"
    private const val KEY_DONT_REPEAT_SUGGESTIONS = "dont_repeat_suggestions"
    private const val KEY_PREFER_MUSIC_ONLY = "prefer_music_only"
    private const val KEY_SMART_VERSION_ALIGNMENT = "smart_version_alignment"
    private const val KEY_REDUCE_BLUR = "reduce_dynamic_blur"
    private const val KEY_LIQUID_GLASS = "liquid_glass"
    private const val KEY_GLASS_PERFORMANCE = "glass_performance"
    private const val KEY_FOLDING_NAV_BAR = "folding_nav_bar"
    private const val KEY_PODCASTS_ENABLED = "podcasts_enabled"
    private const val KEY_LIQUID_GLASS_INTENSITY = "liquid_glass_intensity"
    private const val KEY_LYRICS_BLUR = "lyrics_blur"
    private const val KEY_LIVE_BLUR = "live_blur"
    private const val KEY_PERF_MONITOR = "perf_monitor"
    private const val KEY_TEXT_GLOW = "text_glow"
    private const val KEY_SHOW_NOW_PLAYING_LYRICS = "show_now_playing_lyrics"
    private const val KEY_SHOW_NEXT_TRACK_STATUS = "show_next_track_status"
    private const val KEY_SHOW_UPGRADE_BADGE = "show_upgrade_badge"
    private const val KEY_SHOW_LOSSLESS_BADGE = "show_lossless_badge"
    private const val KEY_SHOW_HI_RES_BADGE = "show_hi_res_badge"
    private const val KEY_LYRICS_OFFSET_MS = "lyrics_offset_ms"
    private const val KEY_TRANSLATION_LANGUAGE = "translation_language"
    private const val KEY_ANIMATED_CANVAS = "animated_canvas"
    private const val KEY_CANVAS_OVER_CELLULAR = "canvas_over_cellular"
    private const val KEY_SPOTIFY_CANVAS_AUTO_HIDE = "spotify_canvas_auto_hide"
    private const val KEY_PRIORITIZE_SPOTIFY_CANVAS = "prioritize_spotify_canvas"
    private const val KEY_SPOTIFY_CANVAS_ENABLED = "spotify_canvas_enabled"
    private const val KEY_FULL_BLEED_ARTWORK = "full_bleed_artwork"
    private const val KEY_ZOOM_OUT_ALBUM_ART = "zoom_out_album_art"
    private const val KEY_SHOW_TOTAL_DURATION = "show_total_duration"
    private const val KEY_REPLAY_PERIOD = "replay_period"
    private const val KEY_LEGACY_MESH_GRADIENT = "legacy_mesh_gradient"
    private const val KEY_LAST_PLAYER_SCREEN = "last_player_screen"
    private const val KEY_SYNCED_LYRICS = "synced_lyrics"
    private const val KEY_LYRICS_SOURCES = "lyrics_sources"
    private const val KEY_LYRICS_SOURCES_SEEN = "lyrics_sources_seen"
    private const val KEY_LYRICS_SOURCE_ORDER = "lyrics_source_order"
    private const val KEY_PRIORITIZE_SYLLABLE_SYNC = "prioritize_syllable_sync"
    private const val KEY_PAXSENIX_API_KEY = "paxsenix_api_key"
    private const val KEY_REPLAY_GENRES = "replay_genres"
    private const val KEY_FILTER_NON_MUSIC_AUDIO = "filter_non_music_audio"
    private const val KEY_SHOW_CACHE_FOLDER = "show_cache_folder"
    private const val KEY_LOCAL_MUSIC_SORT = "local_music_sort"
    private const val KEY_DOWNLOADED_MUSIC_SORT = "downloaded_music_sort"
    private const val KEY_LIBRARY_SORT = "library_sort"
    private const val KEY_LIBRARY_REPLAY_VISIBLE = "library_replay_visible"
    private const val KEY_DETAIL_SONG_SORTS = "detail_song_sorts"
    private const val KEY_LOCAL_MUSIC_VIEW_TYPE = "local_music_view_type"
    private const val KEY_DOWNLOADED_MUSIC_VIEW_TYPE = "downloaded_music_view_type"
    private const val KEY_HOME_RECENTS_VIEW_TYPE = "home_recents_view_type"
    private const val KEY_LIBRARY_PLAYLISTS_VIEW_TYPE = "library_playlists_view_type"
    private const val KEY_HOME_FLOW_VISIBLE = "home_flow_visible"
    private const val KEY_BLOCKED_ARTISTS = "blocked_artists"
    private const val KEY_AI_ARTISTS = "ai_artists"
    private const val KEY_LOCAL_MUSIC_FOLDER_URI = "local_music_folder_uri"
    private const val KEY_WEBDAV_URL = "webdav_url"
    private const val KEY_WEBDAV_USERNAME = "webdav_username"
    private const val KEY_SMB_HOST = "smb_host"
    private const val KEY_SMB_SHARE = "smb_share"
    private const val KEY_SMB_BASE_PATH = "smb_base_path"
    private const val KEY_SMB_USERNAME = "smb_username"
    private const val KEY_PINNED_PLAYLISTS = "pinned_playlists"

    private const val KEY_LASTFM_ENABLED = "lastfm_enabled"
    private const val KEY_LASTFM_USERNAME = "lastfm_username"
    private const val KEY_LASTFM_SESSION_KEY = "lastfm_session_key"
    private const val KEY_LASTFM_API_KEY = "lastfm_api_key"
    private const val KEY_LASTFM_SECRET = "lastfm_secret"
    private const val KEY_LASTFM_ENDPOINT = "lastfm_endpoint"
    private const val KEY_LASTFM_SCROBBLE_ENABLED = "lastfm_scrobble_enabled"
    private const val KEY_LASTFM_NOW_PLAYING = "lastfm_now_playing"
    private const val KEY_LASTFM_PRIMARY_ARTIST_ONLY = "lastfm_primary_artist_only"
    private const val KEY_SCROBBLE_MIN_DURATION = "scrobble_min_duration"
    private const val KEY_SCROBBLE_DELAY_PERCENT = "scrobble_delay_percent"
    private const val KEY_SCROBBLE_DELAY_SECONDS = "scrobble_delay_seconds"
    private const val KEY_LISTENBRAINZ_ENABLED = "listenbrainz_enabled"
    private const val KEY_LISTENBRAINZ_TOKEN = "listenbrainz_token"
    private const val KEY_LISTENBRAINZ_PRIMARY_ARTIST_ONLY = "listenbrainz_primary_artist_only"
    private const val KEY_SPOTIFY_SPDC_TOKEN = "spotify_spdc_token"

    private const val KEY_DISCORD_USERNAME = "discord_username"
    private const val KEY_DISCORD_NAME = "discord_name"
    private const val KEY_DISCORD_AVATAR = "discord_avatar"
    private const val KEY_DISCORD_RPC_ENABLED = "discord_rpc_enabled"
    private const val KEY_DISCORD_USE_DETAILS = "discord_use_details"
    private const val KEY_DISCORD_SHOW_AUDIO_QUALITY = "discord_show_audio_quality"
    private const val KEY_DISCORD_ADVANCED_MODE = "discord_advanced_mode"
    private const val KEY_DISCORD_STATUS = "discord_status"
    private const val KEY_DISCORD_ACTIVITY_TYPE = "discord_activity_type"
    private const val KEY_DISCORD_ACTIVITY_NAME = "discord_activity_name"
    private const val KEY_DISCORD_BUTTON_1_TEXT = "discord_button_1_text"
    private const val KEY_DISCORD_BUTTON_1_URL = "discord_button_1_url"
    private const val KEY_DISCORD_BUTTON_1_VISIBLE = "discord_button_1_visible"
    private const val KEY_DISCORD_BUTTON_2_TEXT = "discord_button_2_text"
    private const val KEY_DISCORD_BUTTON_2_URL = "discord_button_2_url"
    private const val KEY_DISCORD_BUTTON_2_VISIBLE = "discord_button_2_visible"
    private const val KEY_DISCORD_INFO_DISMISSED = "discord_info_dismissed"
    private const val KEY_LAST_VERSION_CODE = "last_version_code"

    /** Prefix for the per-page settings scroll offsets — see [settingsScrollOffset]. */
    private const val KEY_SETTINGS_SCROLL_PREFIX = "settings_scroll_"
}
