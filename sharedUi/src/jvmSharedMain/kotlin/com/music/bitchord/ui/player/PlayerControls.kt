package com.music.bitchord.ui.player

import com.music.bitchord.ui.components.menuOriginOf
import com.music.bitchord.ui.components.rememberMenuButtonOrigin
import com.music.bitchord.ui.components.menu.LocalMenuHost
import com.music.bitchord.ui.components.menu.MenuRow
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.Person
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.draw.drawWithContent
import com.music.bitchord.data.model.ArtistCredit
import com.music.bitchord.data.model.CreditSegment
import com.music.bitchord.data.model.creditSegments
import com.music.bitchord.sharedui.resources.*

import com.music.bitchord.data.settings.AutomixPanelState
import com.music.bitchord.playback.smart.TransitionEqShape
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.Crossfade
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.ui.draw.alpha
import kotlinx.coroutines.delay
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.DisposableEffect
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.runtime.getValue
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import org.jetbrains.compose.resources.stringResource
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.Painter
import org.jetbrains.compose.resources.painterResource
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.unit.sp
import com.music.bitchord.ui.haptics.Haptic
import com.music.bitchord.ui.haptics.rememberHaptics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.data.NerdStats
import com.music.bitchord.data.listentogether.PartyMember
import com.music.bitchord.data.settings.MixBlend
import com.music.bitchord.data.settings.SmartTrackFacts
import com.music.bitchord.data.settings.TrackAnalysisState
import com.music.bitchord.data.settings.AudioQuality
import com.music.bitchord.data.model.Song
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

/**
 * How long the shuffle glyph ignores further taps after one lands.
 *
 * Toggling shuffle replaces the upcoming stretch of the live queue. A second
 * tap while that command is crossing the session boundary could otherwise ask
 * to undo work that has not landed yet. One tap is all a toggle can usefully
 * mean in that window, so the rest are dropped rather than queued behind it.
 */
private const val SHUFFLE_TAP_WINDOW_MS = 400L
/**
 * The same gate for AutoPlay, held longer because its work is heavier: the
 * toggle crosses to the playback service, tears down the in-flight suggestion
 * load, and then either strips AutoPlay's tracks out of the queue or goes back
 * to the network for a fresh set of them.
 */
private const val AUTOPLAY_TAP_WINDOW_MS = 700L

/**
 * "Playing from …", "Played by …" or the radio station — what the player is
 * playing *out of*, in the words the caption uses.
 */
@Composable
internal fun playbackOriginText(song: Song, playedBy: String?): String =
    playedBy?.let {
        stringResource(Res.string.played_by, it)
    } ?: song.radioName?.let {
        stringResource(Res.string.playing_radio, it)
    } ?: stringResource(
        Res.string.playing_from,
        song.playbackSource ?: song.albumName ?: stringResource(Res.string.queue),
    )

/**
 * The small caption naming what the player is playing out of — see
 * [playbackOriginText]. Tappable, back to that place.
 */
@Composable
internal fun PlaybackOriginCaption(
    text: String,
    onClick: () -> Unit,
    textAlign: TextAlign,
    /** Inside the touch target, so it widens what a finger can hit. */
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
) {
    val ink = LocalPlayerAccent.current ?: LocalPlayerInk.current.value
    val alphas = LocalPlayerAlphas.current
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall.copy(
            shadow = Shadow(
                color = LocalPlayerInkGlow.current.value,
                offset = Offset(0f, 1f),
                blurRadius = 4f,
            ),
        ),
        color = ink.copy(alpha = alphas.tertiary),
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        textAlign = textAlign,
        modifier = modifier
            .clickable(onClick = onClick)
            .padding(contentPadding),
    )
}

/**
 * The caption above the credits, stacked the way the reference player sets it:
 * a small uppercase line naming what the source is ("PLAYING FROM", "PLAYED
 * BY"), and the source itself in a line of its own beneath.
 *
 * Two lines rather than one sentence because the source is the thing a finger
 * reaches for — naming what kind of thing it is makes the line read as a
 * heading rather than as prose, and the name can then be as long as it needs
 * without the label competing with it.
 */
@Composable
internal fun PlaybackOriginCaptionStacked(
    /** The heading: "Playing from", "Played by". Upper-cased here. */
    label: String,
    /** The playlist, album, station or listener. */
    title: String,
    onClick: () -> Unit,
    textAlign: TextAlign = TextAlign.Center,
    modifier: Modifier = Modifier,
) {
    val ink = LocalPlayerAccent.current ?: LocalPlayerInk.current.value
    val alphas = LocalPlayerAlphas.current
    val glow = LocalPlayerInkGlow.current.value
    val shadow = remember(glow) {
        Shadow(color = glow, offset = Offset(0f, 1f), blurRadius = 4f)
    }
    Column(
        modifier = modifier
            .clickable(onClick = onClick)
            .padding(horizontal = PLAYER_GUTTER, vertical = 2.dp),
        horizontalAlignment = if (textAlign == TextAlign.Center) {
            Alignment.CenterHorizontally
        } else {
            Alignment.Start
        },
    ) {
        Text(
            text = label.uppercase(),
            style = MaterialTheme.typography.labelSmall.copy(
                fontSize = 9.sp,
                lineHeight = 11.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 1.6.sp,
                shadow = shadow,
            ),
            // The heading is a signpost, not a title: it holds well under the
            // name's strength, which is what makes the pair read in one look.
            color = ink.copy(alpha = alphas.tertiary * 0.82f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = textAlign,
        )
        Text(
            text = title,
            style = MaterialTheme.typography.bodyMedium.copy(
                fontSize = 12.sp,
                lineHeight = 15.sp,
                fontWeight = FontWeight.SemiBold,
                shadow = shadow,
            ),
            color = ink.copy(alpha = minOf(1f, alphas.secondary + 0.25f)),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = textAlign,
        )
    }
}

/**
 * The seek bar, with elapsed and remaining either side under it and
 * [centerLabel] — the quality badge — between them.
 */
@Composable
internal fun PlayerScrubber(
    /**
     * Where the handle is, read in here so the playhead's tick recomposes the
     * bar and its two times rather than the player the bar sits in.
     */
    shown: () -> Float,
    durationMs: Long,
    /** A version switch's wait, drawn along the bar — see [ThinSlider.loading]. */
    loading: Boolean,
    /** An analysed Automix handoff, drawn as a travelling sheen. */
    mixing: Boolean,
    transitionWindow: ClosedFloatingPointRange<Float>?,
    onScrub: (Float) -> Unit,
    onScrubFinished: () -> Unit,
    /** Whether the Automix panel is up, so the handoff's slice can say so. */
    transitionWindowInflated: Boolean = false,
    /** Opens the Automix panel from a hold on the handoff itself. */
    onTransitionWindowLongPress: (() -> Unit)? = null,
    centerLabel: @Composable BoxScope.() -> Unit = {},
) {
    val shown = shown()
    val ink = LocalPlayerAccent.current ?: LocalPlayerInk.current.value
    val alphas = LocalPlayerAlphas.current
    // Held as a State and read only inside the bar's draw: the blend republishes
    // every fade tick, and collecting it by value here would recompose the
    // scrubber and its labels thirty times a second for a change only the
    // canvas needs.
    val mixBlend = PlayerSettings.smartMixBlend.collectAsStateWithLifecycle()
    val reduceAnimation by PlayerSettings.reduceAnimation.collectAsStateWithLifecycle()
    val showTotalDuration by PlayerSettings.showTotalDuration.collectAsStateWithLifecycle()
    // The effect's colour, and *only* its colour: the panel republishes its
    // whole state on every tick of the planner, and the bar has no business
    // recomposing for a new BPM. Mapped to nullable and de-duplicated, this
    // emits when the handoff changes colour and at no other time.
    val effectAccent by remember {
        PlayerSettings.automixPanel
            .map { state -> effectAccentOf(state) }
            .distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = null)
    // One clock for the bar and the "Mixing" label, so they breathe on the same beat.
    val mixPulse = rememberMixPulse({ mixBlend.value }, enabled = !reduceAnimation)
    Column(Modifier.fillMaxWidth()) {
        ThinSlider(
            value = shown,
            onValueChange = onScrub,
            onValueChangeFinished = onScrubFinished,
            loading = loading,
            mixing = mixing,
            mixPulse = mixPulse,
            transitionWindow = transitionWindow,
            transitionWindowInflated = transitionWindowInflated,
            transitionAccent = effectAccent,
            onTransitionWindowLongPress = onTransitionWindowLongPress,
            activeColor = (LocalPlayerSeekbar.current ?: ink).copy(alpha = alphas.primary * BAR_OPACITY),
            inactiveColor = (LocalPlayerSeekbar.current ?: ink).copy(alpha = alphas.track),
            markerColor = (LocalPlayerSeekbar.current ?: ink).copy(alpha = alphas.primary * BAR_OPACITY),
            // Smaller than the player's default box, so the times can sit just
            // under the bar instead of well under it. 12dp of bar + 16dp of
            // reach is a 28dp target along a bar the width of the screen.
            activeHeight = SEEK_ACTIVE_HEIGHT,
            touchPadding = SEEK_TOUCH_PADDING,
            // While the bar is dragged, the time under the finger floats
            // above it and leans with the speed of the scrub.
            scrubBubbleLabel = { fraction ->
                formatTime((fraction.coerceIn(0f, 1f) * durationMs).toLong())
            },
        )
        Box(
            modifier = Modifier
                .fillMaxWidth()
                // Below the slider's own touch box, not inside it. That box is
                // [activeHeight] + 16dp tall on this bar, so its bottom edge
                // sits eight dp under the drawn bar — and the times, pulled up
                // under the bar, sat in it. A tap on "0:16" landed on the
                // slider and started a scrub. Laid out after the slider instead
                // of over it, they are out of its reach.
                .padding(top = SCRUBBER_LABEL_GAP)
                // Taller than the times, so the quality badge sits a little
                // lower than them and its tap target can fill the slot
                // (see [PlaybackQualityLabel]). A minimum rather than a fixed
                // height, so a large font scale grows it instead of clipping.
                .heightIn(min = SCRUBBER_LABEL_SLOT),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                val timeStyle = MaterialTheme.typography.labelMedium.copy(
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    shadow = Shadow(LocalPlayerInkGlow.current.value, blurRadius = 9f),
                )
                Text(
                    text = formatTime((shown * durationMs).toLong()),
                    style = timeStyle,
                    color = ink.copy(alpha = alphas.secondary * TIME_LABEL_ALPHA),
                )
                Text(
                    // The length while it is known; until then the countdown,
                    // which reads as "-0:00" rather than a length of nothing.
                    text = if (showTotalDuration && durationMs > 0L) {
                        formatTime(durationMs)
                    } else {
                        "-" + formatTime(durationMs - (shown * durationMs).toLong())
                    },
                    style = timeStyle,
                    color = ink.copy(alpha = alphas.secondary * TIME_LABEL_ALPHA),
                )
            }
            // Pinned to the box's own centre rather than squeezed into the gap
            // between the two timestamps: that gap's width changes by a digit's
            // worth every time a minute rolls over. Cross-faded with "Mixing"
            // for as long as a blend holds the bar.
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .graphicsLayer { alpha = 1f - mixPulse.cover },
            ) {
                centerLabel()
            }
            val mixingShown by remember { derivedStateOf { mixPulse.cover > 0f } }
            if (mixingShown) {
                MixingLabel(mixPulse, Modifier.align(Alignment.Center))
            }
        }
    }
}

/** The seek bar's invisible reach above and below its drawn bar. See [ThinSlider]'s `touchPadding`. */
internal val SEEK_TOUCH_PADDING = 16.dp

/** The seek bar's height while held: [ThinSlider]'s default `activeHeight`. */
internal val SEEK_ACTIVE_HEIGHT = 12.dp

/** The space between the seek bar's touch box and the labels under it. */
internal val SCRUBBER_LABEL_GAP = 2.dp

/**
 * How tall the slot under the seek bar is, and so how tall the quality badge's
 * tap target is.
 *
 * The badge used to get only its glyph row, about 17dp, 2dp below a seek box
 * the width of the screen. A tap aimed at the word that landed a little high
 * started a scrub, and the scrub starts on the finger going down. 28dp gives
 * the badge a target as tall as the seek box above it.
 */
internal val SCRUBBER_LABEL_SLOT = 28.dp

/**
 * How much taller the scrubber is for [SCRUBBER_LABEL_SLOT] than it was when
 * the slot only wrapped the times (about 17dp). The portrait deck takes this
 * back out of the gap above the transport, so the buttons stay put.
 */
internal val SCRUBBER_SLOT_GROWTH = 11.dp

/** Space either side of the quality badge's word, inside its tap target. */
internal val QUALITY_BADGE_TAP_PADDING = 16.dp

/** The colour the panel draws the handoff's effect in: violet for tone, amber for a filter ride. */
private val AUTOMIX_EQ_ACCENT = Color(0xFFC084FC)
private val AUTOMIX_FILTER_ACCENT = Color(0xFFF5A524)

/**
 * The effect colour for the transition window, or null when nothing is shaped.
 *
 * Null rather than a neutral colour, so the bar keeps its ordinary marker when
 * there is nothing to report. A flat tone shape with no filter ride is not an
 * effect: it is the track arriving as it was recorded.
 */
private fun effectAccentOf(state: AutomixPanelState): Color? {
    val eq = state.plan.eq.takeIf { it.isNotBlank() }
        ?.let { name -> TransitionEqShape.entries.firstOrNull { it.name == name } }
    if (eq != null && !eq.isFlat) return AUTOMIX_EQ_ACCENT
    if (state.plan.filterSweep > 0.0) return AUTOMIX_FILTER_ACCENT
    return null
}


/**
 * "Mixing", in the quality badge's place while an Automix blend runs, breathing on the same
 * beat as the bar above it. Its opacity is read in a graphics layer, so the pulse redraws the
 * label every frame without recomposing it. Plain text in the badge's own type, no icon.
 * The shadow is the theme's halo, not a fixed white haze: over bright artwork the ink is
 * dark and needs lifting, and a white glow around white ink would read as grey fog.
 */
@Composable
private fun MixingLabel(pulse: MixPulse, modifier: Modifier = Modifier) {
    val ink = LocalPlayerAccent.current ?: LocalPlayerInk.current.value
    val alphas = LocalPlayerAlphas.current
    Text(
        text = stringResource(Res.string.mixing),
        modifier = modifier.graphicsLayer { alpha = pulse.cover * pulse.alpha(1f, restShare = MIXING_LABEL_REST) },
        style = MaterialTheme.typography.labelMedium.copy(
            fontWeight = FontWeight.SemiBold,
            fontSize = (MaterialTheme.typography.labelMedium.fontSize.value + 1).sp,
            shadow = Shadow(LocalPlayerInkGlow.current.value, blurRadius = 9f),
        ),
        color = ink.copy(alpha = alphas.secondary),
        maxLines = 1,
    )
}

/** The label dips only to half between beats: text fading further stops reading as a word. */
private const val MIXING_LABEL_REST = 0.5f

/**
 * The bars are drawn at eighty per cent.
 *
 * Fully opaque, a filled track reads as a printed line rather than as a
 * level; Apple's own bars are not quite solid, and neither are these.
 *
 * The number is off the reference player's own screen: its seek bar's filled
 * part sits at 205 of 255 against the backdrop, which is four fifths of the
 * range, where this one was drawn a shade brighter.
 */
private const val BAR_OPACITY = 0.81f

/**
 * The volume bar, which the reference player draws at half strength.
 *
 * The volume row is a courtesy under the transport, and the reference player
 * treats it as one: its bar is a hairline at half the opacity of the seek
 * bar's, where this one was drawn as a second progress bar at nearly the
 * seek bar's own weight. It is the loudest-looking thing on the screen after
 * the artwork, and it is the one thing on it that has nothing to do with the
 * music.
 */
private const val VOLUME_BAR_OPACITY = 0.49f

/**
 * The elapsed and remaining times, which the reference player keeps quiet.
 *
 * Measured off its own screen: the two timestamps sit at about a third of the
 * range against the backdrop, well under the artist above them, so they read
 * as the quietest writing on the screen rather than as a second pair of
 * labels. These were drawn at nearly two thirds, which is why the bottom of
 * this screen looked busier than the reference one's.
 */
private const val TIME_LABEL_ALPHA = 0.5f

/**
 * The quality badge, which the reference player writes quietly.
 *
 * Measured off its own screen: the badge sits at about 0.57 of the range
 * against the backdrop — dimmer than the artist above it and far dimmer than
 * the timestamps beside it. This one was drawn at the full secondary strength,
 * which put the smallest word on the screen in the brightest ink.
 */
private const val QUALITY_BADGE_ALPHA = 0.82f

/**
 * The quality badge between the timestamps — "Lossless", "Hi-Res", a loading
 * shimmer while a lossless source is still being looked for.
 */
@Composable
internal fun PlaybackQualityLabel(
    song: Song,
    isLoading: Boolean,
    modifier: Modifier = Modifier,
) {
    val wifiQuality by PlayerSettings.audioQualityWifi.collectAsStateWithLifecycle()
    val cellularQuality by PlayerSettings.audioQualityCellular.collectAsStateWithLifecycle()
    val metered by PlayerSettings.meteredConnection.collectAsStateWithLifecycle()
    val nerdStats by NerdStats.current.collectAsStateWithLifecycle()
    // Whether this playback session is even asking for a lossless stream — the
    // same computation SourceResolver.requestForNow() makes, mirrored here so
    // "Loading lossless" only appears when a lossless fetch is actually in
    // flight, not on every buffering YouTube track.
    val effectiveQuality = if (metered == true) cellularQuality else wifiQuality
    // Whether a module is still racing YouTube for this exact track — see
    // [NerdStats.racingLossless]. YouTube can win that race and already be
    // playing while the module lookup is still running detached, and the badge
    // should keep saying "loading" through that stretch rather than going
    // blank only to possibly say "loading" again a moment later.
    val racingLossless by NerdStats.racingLossless.collectAsStateWithLifecycle()
    // The badge's own answer: tap it and it says what it means — where the
    // bytes came from, how many, and in what. A badge is a claim, and this is
    // the measurement behind it, one tap away rather than in a dialog
    // somewhere else.
    var details by remember { mutableStateOf(false) }
    // On Android the answer is the app's anchored menu, hung off the badge
    // and dark like the player; desktop, with no host, keeps its popup.
    val menuHost = LocalMenuHost.current
    val origin = rememberMenuButtonOrigin()
    val qualityMenu: @Composable ColumnScope.(close: () -> Unit) -> Unit = remember {
        { close ->
            // Live: the numbers settle while the card is up.
            // Gone (the track changed under it), the card goes
            // too, rather than leaving an empty menu up — the
            // same rule the popup's `measured != null` keeps.
            val live by NerdStats.current.collectAsStateWithLifecycle()
            val stats = live
            if (stats != null) {
                QualityDetailsCard(stats = stats, framed = false)
            } else {
                LaunchedEffect(Unit) { close() }
            }
        }
    }
    // The menu goes with the badge: the player dismissed under it (an
    // invite opening, say) takes the card with it, as the popup did.
    DisposableEffect(menuHost) {
        onDispose { menuHost?.closeIfShowing(qualityMenu) }
    }
    Box(modifier = modifier.fillMaxHeight(), contentAlignment = Alignment.Center) {
        LosslessOrStats(
            isLoading = isLoading,
            stillRacing = song.videoId in racingLossless,
            losslessRequested = effectiveQuality == AudioQuality.LOSSLESS,
            effectiveQuality = effectiveQuality,
            nerdStats = nerdStats,
            // The whole slot's height, and some width either side of the word,
            // is the target. The padding is inside the clickable so it adds to
            // what a finger can hit. See [SCRUBBER_LABEL_SLOT].
            modifier = Modifier
                .fillMaxHeight()
                .menuOriginOf(origin)
                .clickable(enabled = nerdStats != null) {
                    if (menuHost != null) {
                        menuHost.open(
                            anchorInWindow = origin.boundsInWindow(),
                            dark = true,
                            centered = true,
                            fromPlayer = true,
                            content = qualityMenu,
                        )
                    } else {
                        details = true
                    }
                }
                .padding(horizontal = QUALITY_BADGE_TAP_PADDING),
        )
        val measured = nerdStats
        if (details && measured != null) {
            Popup(
                onDismissRequest = { details = false },
                alignment = Alignment.BottomCenter,
                offset = IntOffset(0, -QUALITY_CARD_OFFSET_PX),
            ) {
                QualityDetailsCard(stats = measured)
            }
        }
    }
}

/** How far above the bottom of the screen the quality card sits. */
private const val QUALITY_CARD_OFFSET_PX = 260

/**
 * Stats for nerds, on the foot of the sleeve: the measured stream, and under
 * it what Automix's analysis is doing. Nothing at all while the setting is off.
 */
@Composable
internal fun SleeveNerdStats(
    song: Song,
    isPlaying: Boolean,
    modifier: Modifier = Modifier,
) {
    val ink = LocalPlayerAccent.current ?: LocalPlayerInk.current.value
    val showNerdStats by PlayerSettings.showNerdStats.collectAsStateWithLifecycle()
    if (!showNerdStats) return
    // Its own switch rather than riding on [showNerdStats]: the measured line
    // above answers "what is playing", this one answers "what is the app doing
    // about the next song", and either is worth having without the other.
    val showNextStatus by PlayerSettings.showNextTrackStatus.collectAsStateWithLifecycle()
    val nerdStats by NerdStats.current.collectAsStateWithLifecycle()
    val smartFadeOn by PlayerSettings.smartFadeEnabled.collectAsStateWithLifecycle()
    val smartAnalysis by PlayerSettings.smartAnalysis.collectAsStateWithLifecycle()
    val reduceAnimation by PlayerSettings.reduceAnimation.collectAsStateWithLifecycle()
    // The blend in flight, if there is one. Once there is, the indicator beats
    // on the blend's own grid; before that it beats on the tempo the analyser
    // measured for the track that is playing.
    val liveBlend by PlayerSettings.smartMixBlend.collectAsStateWithLifecycle()
    // A party doesn't mix, and doesn't analyse for one either — see
    // [com.music.bitchord.playback.CrossfadeController]. So the two flows above
    // simply stop moving there, and the stats line has to say why rather than
    // leave their last values on screen as if they still described something.
    //
    // Read off the party rather than published as a third flow: it is the same
    // fact the controller and the analyzer each read for themselves, and a
    // mirror of it could only ever disagree.
    val inParty by remember {
        PlayerPlatform.host.party.map { it.inParty }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = PlayerPlatform.host.party.value.inParty)
    // One clock for everything that beats with Automix, so the dot below and
    // the scrubber's fill never drift out of step with each other.
    val preview = rememberPreviewBlend(song.videoId, smartAnalysis.currentFacts.bpm)
    val automixLive = smartFadeOn && showNextStatus && !inParty && !song.isVideo && isPlaying
    val pulse = rememberMixPulse(
        { if (automixLive) (liveBlend ?: preview) else null },
        // Reduced motion keeps the indicator, and keeps it still: the dot is
        // drawn at a steady brightness instead of breathing on the beat.
        enabled = !reduceAnimation,
    )
    // A plain white line reads fine over the usual dark tile, but a light
    // stretch of an animated cover — sky, snow, a pale sleeve — washes it out
    // entirely. The shadow costs nothing on a dark background and is what
    // keeps it legible on a bright one.
    val nerdStyle = MaterialTheme.typography.labelSmall.copy(
        shadow = Shadow(
            color = Color.Black.copy(alpha = 0.55f),
            offset = Offset(0f, 1f),
            blurRadius = 4f,
        ),
    )
    // What the analyser found, and what it has planned to do with it. Both are
    // optional: a track nothing has looked at yet reports neither.
    val currentFacts = smartAnalysis.currentFacts
    val nextFacts = smartAnalysis.nextFacts
    val currentFactsText = factsText(currentFacts)
    val nextFactsText = factsText(nextFacts)
    val factsLine = when {
        currentFactsText != null && nextFactsText != null ->
            "$currentFactsText  →  $nextFactsText"
        currentFactsText != null -> currentFactsText
        nextFactsText != null -> stringResource(Res.string.automix_next_facts, nextFactsText)
        else -> null
    }
    val plannedBarsText = smartAnalysis.plannedBars.takeIf { it > 0 }
        ?.let { stringResource(Res.string.automix_planned_bars, it) }
    val plannedStyleText = smartAnalysis.style.takeIf { it.isNotBlank() }
        ?.let { plannedStyleLabel(it) }
    val plannedLine = when {
        plannedBarsText != null && plannedStyleText != null -> "$plannedBarsText · $plannedStyleText"
        else -> plannedBarsText ?: plannedStyleText
    }
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier,
    ) {
        nerdStats?.describe()?.let { stats ->
            Text(
                text = stats,
                style = nerdStyle,
                color = ink.copy(alpha = 0.65f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
            )
        }
        // Only when Automix is actually switched on: otherwise this would
        // report on analysis nothing is going to use, which is noise rather
        // than a stat.
        if (smartFadeOn && showNextStatus) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                // The indicator: Automix is awake and working. Hidden where it
                // is not running at all — a party, or actual video playback.
                if (!inParty && !song.isVideo) {
                    AutomixBeatDot(pulse, ink)
                }
                Text(
                    // Both sides always named, even when they agree, so the line
                    // reads the same way every time and the eye can find the half
                    // it wants without re-parsing the sentence.
                    text = when {
                        // Ahead of the video case because it is the broader one:
                        // in a party nothing is analysed for any song, video or
                        // not, so naming the video limitation there would describe
                        // a rule that is not the one in force.
                        inParty -> stringResource(Res.string.automix_stopped_in_party)
                        // Actual video playback only. A music-video row converted
                        // to an audio-only stream is still video-origin but is
                        // audio now, and Automix runs on it.
                        song.isVideo ->
                            stringResource(Res.string.automix_not_supported_video)
                        else -> stringResource(
                            Res.string.automix_analysis_status,
                            smartAnalysis.current.localizedLabel(),
                            smartAnalysis.next.localizedLabel(),
                        )
                    },
                    style = nerdStyle,
                    // Dimmer than the measured line above it: that one describes
                    // the audio, this one describes the app, and the ranking
                    // should show.
                    color = ink.copy(alpha = 0.5f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                )
            }
            factsLine?.let { facts ->
                Text(
                    text = facts,
                    style = nerdStyle,
                    color = ink.copy(alpha = 0.55f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                )
            }
            plannedLine?.let { planned ->
                Text(
                    text = planned,
                    style = nerdStyle,
                    color = ink.copy(alpha = 0.45f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

/**
 * The dot that says Automix is awake.
 *
 * It beats on the same clock as the scrubber's fill — the blend's own grid
 * once a blend is running, the analysed tempo of the playing track before
 * that — so what the listener sees is the tempo Automix is working to. The
 * brightness is read in a graphics layer, so the pulse redraws the dot every
 * frame without recomposing anything around it.
 */
@Composable
private fun AutomixBeatDot(pulse: MixPulse, ink: Color, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .size(6.dp)
            .graphicsLayer { alpha = pulse.alpha(AUTOMIX_DOT_ALPHA, restShare = AUTOMIX_DOT_REST) }
            .clip(CircleShape)
            .background(ink.copy(alpha = 0.9f)),
    )
}

/** The dot's brightest point, on the beat. */
private const val AUTOMIX_DOT_ALPHA = 0.95f

/** How far it dips between beats: enough to read as a pulse, not enough to vanish. */
private const val AUTOMIX_DOT_REST = 0.35f

/**
 * A stand-in beat grid for the indicator, for the time before a blend exists.
 *
 * The real grid arrives with the blend. Until then the indicator beats on the
 * tempo the analyser measured for the track that is playing, so the tempo on
 * screen is the one Automix is working to rather than a decorative flicker.
 * A track whose tempo is not known yet gets a slow breath instead of a beat.
 */
@Composable
private fun rememberPreviewBlend(trackId: String, bpm: Double): MixBlend {
    // Re-taken per track: the new track's grid starts from now, which is as
    // close to its first beat as anything knows.
    val anchor = remember(trackId) { System.nanoTime() }
    val beatMs = remember(bpm) {
        if (bpm <= 0.0) 0f else (60_000.0 / bpm.coerceIn(40.0, 220.0)).toFloat()
    }
    return remember(trackId, beatMs) {
        MixBlend(beatMs = beatMs, beatAnchorNanos = anchor, playing = true)
    }
}

/**
 * The tempo and key of one side of the transition, or null when neither is
 * known.
 *
 * A tempo of zero is not a tempo of nought beats per minute: the analyser
 * simply has not found one, and printing a zero would be a claim it never
 * made.
 */
@Composable
private fun factsText(facts: SmartTrackFacts): String? {
    val bpmText = facts.bpm.takeIf { it > 0.0 }
        ?.let { stringResource(Res.string.automix_bpm, it.roundToInt()) }
    val keyText = facts.key.trim().takeIf { it.isNotEmpty() }
        ?.let { stringResource(Res.string.automix_key, it) }
    return listOfNotNull(bpmText, keyText).takeIf { it.isNotEmpty() }
        ?.joinToString(" · ")
}

/** How the next blend will be run, in words. */
@Composable
private fun plannedStyleLabel(style: String): String = when (style) {
    "DJ_BLEND" -> stringResource(Res.string.automix_style_dj_blend)
    "DJ_FILTER" -> stringResource(Res.string.automix_style_dj_filter)
    "GAPLESS" -> stringResource(Res.string.automix_style_gapless)
    "EQUAL_POWER" -> stringResource(Res.string.automix_style_equal_power)
    // Anything else is a style added after this was written: say its own
    // name rather than claiming a label it does not have.
    else -> style
}

/**
 * Previous, play/pause, next.
 *
 * [compact] is the landscape player on a phone, where the portrait player's
 * 100dp play target is a third of the window's height on its own.
 */
@Composable
internal fun TransportRow(
    isPlaying: Boolean,
    /** While the stream resolves and buffers, the play glyph would be a lie. */
    isLoading: Boolean,
    /**
     * Lit whenever back has something to do — a track to step to, or enough
     * elapsed to restart this one. Faded and inert, not removed, while a party
     * host holds the controls: the transport keeps its shape either way.
     */
    previousEnabled: Boolean,
    nextEnabled: Boolean,
    onPrevious: () -> Unit,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    compact: Boolean = false,
    /** Rounds the transport polygons; see [DEFAULT_TRANSPORT_SMOOTHNESS]. */
    smoothness: Float = DEFAULT_TRANSPORT_SMOOTHNESS,
    /**
     * The gap between the three buttons.
     *
     * The portrait player's own gap is the reference one, and the portrait
     * screen is narrow enough for it. A landscape phone is twice as wide and
     * the same gap leaves the three buttons bunched at one edge of the column,
     * so the caller widens it there.
     */
    spacing: Dp = TRANSPORT_SPACING,
    /** False where the row is on screen but not being looked at; the glyphs then swap without motion. */
    animationsActive: Boolean = true,
    modifier: Modifier = Modifier,
) {
    // The play glyph is back at the size it had before the transport was
    // copied out at 74dp: 38dp, with the 92dp touch box it always had. The
    // triangle is then 30.5 x 34.2dp — the reference player draws one 92px
    // across on the same screen, so this is the same picture at the size the
    // button is meant to be. A hit target is not a picture of one, and the
    // reach stays where it was.
    //
    // Everything else about the row is untouched: the skips at 53dp, the
    // SpaceAround spacing and the touch boxes.
    val ink = LocalPlayerAccent.current ?: LocalPlayerInk.current.value
    // The reference player's own geometry, measured off its pause: an 87px
    // bar pair on the same 1080px-wide screen the skip pair sits 125px across
    // on. On this grid that is a 30dp play box — the pause spans 23.4 of the
    // 24 units, so 30dp draws 29dp of bar — and a 51dp skip at 0.80 of the
    // box's height. The touch boxes stay where they were: a hit target is not
    // a picture of one.
    val playSize = 30.dp
    val playTouch = if (compact) 76.dp else 92.dp
    val skipSize = if (compact) 44.dp else PLAYER_SKIP_ICON_SIZE
    // Reduced motion swaps the glyphs outright, as they always did.
    val reduceAnimation by PlayerSettings.reduceAnimation.collectAsStateWithLifecycle()
    val previousMotion = rememberPlayerSkipMotion(active = animationsActive, reduceMotion = reduceAnimation)
    val nextMotion = rememberPlayerSkipMotion(active = animationsActive, reduceMotion = reduceAnimation)
    val playPauseMotion = rememberExpandedPlayPauseMotion(
        isPlaying = isPlaying,
        active = animationsActive && !isLoading,
        reduceMotion = reduceAnimation,
    )
    Row(
        // The gap that puts the three buttons' centres 263px apart on a
        // 1080px screen, as the reference does: the boxes are 53dp and 92dp,
        // so 15dp between them lands the skips either side of the play button
        // rather than out at the edges the way SpaceAround spread them.
        modifier = modifier.wrapContentWidth(),
        horizontalArrangement = Arrangement.spacedBy(spacing),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TransportGlyph(
            shape = TransportShape.PREVIOUS,
            contentDescription = stringResource(Res.string.widget_previous),
            size = skipSize,
            touchSize = PLAYER_SKIP_TOUCH_SIZE,
            heightScale = PLAYER_SKIP_HEIGHT_SCALE,
            smoothness = smoothness,
            onClick = onPrevious,
            enabled = previousEnabled,
            haptic = Haptic.SkipPrevious,
            skipMotion = previousMotion,
        )
        if (isLoading) {
            // Same footprint as the play/pause target — a smaller box here
            // would shunt everything below it on every load.
            Box(Modifier.size(playTouch), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(
                    color = ink,
                    strokeWidth = 3.dp,
                    modifier = Modifier.size(playSize),
                )
            }
        } else {
            TransportGlyph(
                shape = if (isPlaying) TransportShape.PAUSE else TransportShape.PLAY,
                contentDescription = stringResource(if (isPlaying) Res.string.pause else Res.string.play),
                size = playSize,
                touchSize = playTouch,
                smoothness = smoothness,
                onClick = onPlayPause,
                haptic = if (isPlaying) Haptic.Pause else Haptic.Resume,
                playPauseMotion = playPauseMotion,
            )
        }
        TransportGlyph(
            shape = TransportShape.NEXT,
            contentDescription = stringResource(Res.string.widget_next),
            size = skipSize,
            touchSize = PLAYER_SKIP_TOUCH_SIZE,
            heightScale = PLAYER_SKIP_HEIGHT_SCALE,
            smoothness = smoothness,
            onClick = onNext,
            enabled = nextEnabled,
            haptic = Haptic.SkipNext,
            skipMotion = nextMotion,
        )
    }
}

/** The volume bar between its two speaker glyphs. */
@Composable
internal fun VolumeRow(
    /**
     * Read inside the row, so the level's tween recomposes the row alone rather
     * than the whole player around it.
     */
    value: () -> Float,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit,
) {
    val ink = LocalPlayerAccent.current ?: LocalPlayerInk.current.value
    val alphas = LocalPlayerAlphas.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            painter = PlayerIcons.VolumeLow.painter(),
            contentDescription = null,
            tint = ink.copy(alpha = alphas.tertiary),
            modifier = Modifier
                .size(VOLUME_ICON_SIZE),
        )
        Spacer(Modifier.width(10.dp))
        ThinSlider(
            value = value(),
            onValueChange = onValueChange,
            onValueChangeFinished = onValueChangeFinished,
            // Thinner than the seek bar, and thinner than it used to be: the
            // volume row is a courtesy under the transport, and at the seek
            // bar's weight it read as a second progress bar.
            idleHeight = VOLUME_IDLE_HEIGHT,
            activeHeight = VOLUME_ACTIVE_HEIGHT,
            activeColor = (LocalPlayerSeekbar.current ?: ink).copy(alpha = alphas.primary * VOLUME_BAR_OPACITY),
            inactiveColor = (LocalPlayerSeekbar.current ?: ink).copy(alpha = alphas.track),
            markerColor = (LocalPlayerSeekbar.current ?: ink).copy(alpha = alphas.primary * VOLUME_BAR_OPACITY),
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(10.dp))
        Icon(
            painter = PlayerIcons.VolumeHigh.painter(),
            contentDescription = null,
            tint = ink.copy(alpha = alphas.tertiary),
            modifier = Modifier
                .size(VOLUME_ICON_SIZE),
        )
    }
}

/**
 * The speakers either side of the volume bar.
 *
 * Eleven dp on the reference player's own row, measured against the 1080px
 * screen both players were shot on: the volume row is a courtesy under the
 * transport, not a second set of transport buttons, and at the size of the
 * row's glyphs it read as one.
 */
private val VOLUME_ICON_SIZE = 12.dp

/** The volume bar at rest, and while a finger is on it. */
private val VOLUME_IDLE_HEIGHT = 2.dp
private val VOLUME_ACTIVE_HEIGHT = 3.dp

/**
 * The green a route wears while the music is on it.
 *
 * Not the artwork ink: this is a state of the *device*, true whatever cover is
 * playing, and it has to read as the same green on every one of them.
 */
internal val CAST_CONNECTED_GREEN = Color(0xFF32D74B)

/**
 * Lyrics, AirPlay, and the queue — the row both layouts end on.
 *
 * Lyrics and queue are the two things that are true of the player in every
 * state, so they are simply always here. The centre glyph is AirPlay normally,
 * and the three playback modes while the queue is up, since that is when they
 * are what you are about to reach for.
 *
 * The queue's own glyph carries the mode, so the row says which of shuffle,
 * repeat and autoplay is on without a second row of controls over the artwork.
 * The centre keeps [outputActive]: a route connected is the one state the
 * AirPlay mark has, and it is green while it holds.
 */
@Composable
internal fun PlayerActionRow(
    lyricsOpen: Boolean,
    queueOpen: Boolean,
    shuffleEnabled: Boolean,
    repeatMode: Int,
    autoplayEnabled: Boolean,
    onToggleLyrics: () -> Unit,
    onToggleQueue: () -> Unit,
    onToggleShuffle: () -> Unit,
    onCycleRepeat: () -> Unit,
    onToggleAutoplay: () -> Unit,
    onOpenOutput: () -> Unit,
    /** The sound is on a receiver rather than this device — see [CAST_CONNECTED_GREEN]. */
    outputActive: Boolean = false,
) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        // Sized for the wider centre control — the three-up capsule — in both
        // states. Computed for whichever was on screen it would change as they
        // swap, and the lyrics and queue glyphs would slide with it.
        val widestRow = BOTTOM_ACTION_SIZE * 2 + pillWidth(3)
        val edgeInset = ((maxWidth - widestRow) / 4).coerceAtLeast(0.dp)
        // One badge at a time, and the strongest of them wins: repeat is a
        // loop the listener asked to be held to, shuffle a reordering of what
        // comes next, autoplay a guess at what comes after the queue. A row of
        // badges in a 26dp glyph would be three marks too small to tell apart.
        val queueIcon = when {
            repeatMode != RepeatModes.OFF -> PlayerIcons.QueueWithRepeat
            shuffleEnabled -> PlayerIcons.QueueWithShuffle
            autoplayEnabled -> PlayerIcons.QueueWithAutoplay
            else -> PlayerIcons.Queue
        }
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = edgeInset),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BottomGlyph(
                icon = PlayerIcons.Lyrics,
                contentDescription = stringResource(if (lyricsOpen) Res.string.close_lyrics else Res.string.open_lyrics),
                // Lyrics and the queue are two things to show in one place, so
                // opening either closes the other; lit to say which is up.
                onClick = onToggleLyrics,
                highlighted = lyricsOpen,
            )
            AnimatedContent(
                targetState = queueOpen,
                transitionSpec = {
                    (fadeIn(tween(180, delayMillis = 140)) togetherWith fadeOut(tween(140)))
                        // Unclipped: the capsule's own rounded ends are what
                        // the eye follows through the width change, and the
                        // default clip cuts them square while it happens.
                        .using(SizeTransform(clip = false) { _, _ -> tween(220) })
                },
                label = "playerBottomPill",
            ) { showQueueModes ->
                if (showQueueModes) {
                    Pill {
                        PillSegment(
                            icon = PlayerIcons.Shuffle,
                            contentDescription = stringResource(
                                if (shuffleEnabled) Res.string.shuffle_on else Res.string.shuffle_off,
                            ),
                            onClick = onToggleShuffle,
                            highlighted = shuffleEnabled,
                            haptic = if (shuffleEnabled) Haptic.ToggleOff else Haptic.ToggleOn,
                            tapWindowMs = SHUFFLE_TAP_WINDOW_MS,
                            width = PILL_SEGMENT_WIDTH_TRIPLE,
                        )
                        PillDivider()
                        PillSegment(
                            icon = if (repeatMode == RepeatModes.ONE) null else PlayerIcons.Repeat,
                            label = if (repeatMode == RepeatModes.ONE) "1" else null,
                            contentDescription = when (repeatMode) {
                                RepeatModes.ONE -> stringResource(Res.string.repeat_one)
                                RepeatModes.ALL -> stringResource(Res.string.repeat_all)
                                else -> stringResource(Res.string.repeat_off)
                            },
                            onClick = onCycleRepeat,
                            highlighted = repeatMode != RepeatModes.OFF,
                            // Three states, so the buzz tracks the edges of the
                            // cycle: leaving off rises, returning to off falls,
                            // and the step between the two repeat modes is just
                            // a selection.
                            haptic = when (repeatMode) {
                                RepeatModes.OFF -> Haptic.ToggleOn
                                RepeatModes.ONE -> Haptic.ToggleOff
                                else -> Haptic.Select
                            },
                            width = PILL_SEGMENT_WIDTH_TRIPLE,
                        )
                        PillDivider()
                        PillSegment(
                            icon = PlayerIcons.Autoplay,
                            contentDescription = stringResource(
                                if (autoplayEnabled) Res.string.autoplay_on else Res.string.autoplay_off,
                            ),
                            onClick = onToggleAutoplay,
                            highlighted = autoplayEnabled,
                            haptic = if (autoplayEnabled) Haptic.ToggleOff else Haptic.ToggleOn,
                            tapWindowMs = AUTOPLAY_TAP_WINDOW_MS,
                            width = PILL_SEGMENT_WIDTH_TRIPLE,
                        )
                    }
                } else {
                    BottomGlyph(
                        icon = PlayerIcons.AirPlay,
                        contentDescription = stringResource(Res.string.audio_output),
                        onClick = onOpenOutput,
                        // Green is a route, not a menu: while the sound is on
                        // this device the mark stays in the row's own ink.
                        tint = if (outputActive) CAST_CONNECTED_GREEN else null,
                    )
                }
            }
            BottomGlyph(
                icon = queueIcon,
                contentDescription = stringResource(Res.string.up_next),
                onClick = onToggleQueue,
                highlighted = queueOpen,
                haptic = if (queueOpen) Haptic.Tap else Haptic.Expand,
            )
        }
    }
}

/**
 * A player glyph, on a translucent disc or on nothing at all.
 *
 * The disc is the credits row's older treatment; the bare mark is the player's
 * current one — a star and an ellipsis drawn straight over the artwork, with no
 * button behind them. Both stay here because the landscape player and the
 * portrait one are the same screen at two shapes, and a role that changes shape
 * should change in one place.
 *
 * The disc stays at one translucency whatever the state, because the palette's
 * icon contrast is measured against that fill. A liked track is drawn with a
 * filled star instead — see [PlayerIcons.Liked].
 */
@Composable
internal fun CircleGlyph(
    icon: PlayerIcon,
    contentDescription: String,
    onClick: () -> Unit,
    haptic: Haptic = Haptic.Tap,
    /** Optical size override for glyphs that sit small or large in their box. */
    glyphSize: Dp = 19.dp,
    /** What the glyph's touch box measures when there is no disc to pad it. */
    touchSize: Dp = 38.dp,
    /** Whether the button is drawn on its translucent disc. */
    disc: Boolean = true,
    /**
     * How strongly the glyph itself is written, when it is not full strength.
     *
     * The reference player writes the star and the menu beside the title at
     * half strength — they are there, and they are not the loudest thing on
     * the screen. Drawn at full strength they were the brightest marks on the
     * player, brighter than the transport and nearly as bright as the title.
     */
    glyphAlpha: Float? = null,
    modifier: Modifier = Modifier,
) {
    val haptics = rememberHaptics()
    val ink = LocalPlayerAccent.current ?: LocalPlayerInk.current.value
    val alphas = LocalPlayerAlphas.current
    // The shape carries "on" (a filled star), so the disc stays at the table's
    // 20% rather than brightening and changing the icon's contrast with it.
    val discAlpha = alphas.buttonFill
    Box(
        modifier = modifier
            .size(if (disc) 34.dp else touchSize)
            .then(
                if (disc) {
                    Modifier
                        .clip(CircleShape)
                        .background(ink.copy(alpha = discAlpha))
                } else {
                    Modifier
                },
            )
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) {
                haptics.play(haptic)
                onClick()
            },
        contentAlignment = Alignment.Center,
    ) {
        Crossfade(
            targetState = icon,
            animationSpec = tween(durationMillis = 180),
            label = "playerMenuGlyph",
        ) { glyph ->
            Icon(
                painter = glyph.painter(),
                contentDescription = contentDescription,
                tint = glyphAlpha?.let { ink.copy(alpha = it) } ?: ink,
                modifier = Modifier
                    .size(glyphSize),
            )
        }
    }
}

/**
 * Reports where the button it is on sits, in window coordinates.
 *
 * The player's menu hangs off the button that opened it rather than rising
 * from the bottom of the screen, and the host that draws the menu lives in a
 * different module — the glass engine is the app's, not the player's — so the
 * player cannot draw the menu itself. It can say where the button is, and the
 * host does the rest.
 *
 * Window coordinates, not root coordinates: the player is drawn in the sheet's
 * own window, and the menu has to be drawn in that same window for the glass
 * to sample the artwork behind it.
 */
internal fun Modifier.reportMenuAnchor(onAnchor: ((IntRect) -> Unit)?): Modifier =
    if (onAnchor == null) {
        this
    } else {
        onGloballyPositioned {
            val bounds = it.boundsInWindow()
            onAnchor(
                IntRect(
                    left = bounds.left.roundToInt(),
                    top = bounds.top.roundToInt(),
                    right = bounds.right.roundToInt(),
                    bottom = bounds.bottom.roundToInt(),
                ),
            )
        }
    }

/**
 * Transport / bottom glyphs. The circular clip belongs on the touch target,
 * never on the [Icon] — clipping the icon itself shaves the corners off wide
 * glyphs like fast-forward and the queue list.
 */
@Composable
private fun TransportGlyph(
    icon: PlayerIcon? = null,
    shape: TransportShape? = null,
    contentDescription: String,
    size: androidx.compose.ui.unit.Dp,
    touchSize: androidx.compose.ui.unit.Dp = size,
    onClick: () -> Unit,
    enabled: Boolean = true,
    haptic: Haptic = Haptic.Tap,
    /** Vertical squash of the glyph alone; its width and touch box are untouched. */
    heightScale: Float = 1f,
    /** Corner softness for [shape]; ignored by icon glyphs. */
    smoothness: Float = DEFAULT_TRANSPORT_SMOOTHNESS,
    /** The conveyor for a [TransportShape.NEXT] / [TransportShape.PREVIOUS] glyph. */
    skipMotion: PlayerSkipMotion? = null,
    /** The shrink-and-blur hand-off for the play/pause glyph. */
    playPauseMotion: ExpandedPlayPauseMotion? = null,
) {
    val haptics = rememberHaptics()
    val interactionSource = remember { MutableInteractionSource() }
    // The ink, like every other mark on the screen, unless the listener pinned
    // an accent colour for the transport.
    val ink = LocalPlayerAccent.current ?: LocalPlayerInk.current.value
    // Faded rather than hidden: the row keeps its shape at the ends of a queue.
    val alpha by animateFloatAsState(
        targetValue = if (enabled) 1f else 0.3f,
        label = "transportAlpha",
    )
    val tint = ink.copy(alpha = alpha)
    Box(
        modifier = Modifier
            .size(touchSize)
            // Draw-only: the press disc paints behind the glyph and may reach
            // a little past the touch box, which itself does not change.
            .then(
                when {
                    skipMotion != null -> Modifier.playerSkipPressCircle(
                        motion = skipMotion,
                        interactionSource = interactionSource,
                        enabled = enabled,
                        tint = tint,
                        glyphSize = size,
                        diameter = PLAYER_PRESS_CIRCLE_DIAMETER,
                    )
                    playPauseMotion != null -> Modifier.expandedPlayPausePressCircle(
                        motion = playPauseMotion,
                        interactionSource = interactionSource,
                        tint = tint,
                        glyphSize = size,
                        diameter = PLAYER_PRESS_CIRCLE_DIAMETER,
                    )
                    else -> Modifier
                },
            )
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                enabled = enabled,
            ) {
                haptics.play(haptic)
                skipMotion?.onTap()
                playPauseMotion?.onTap()
                onClick()
            },
        contentAlignment = Alignment.Center,
    ) {
        val glyphModifier = Modifier
            .size(size)
            .then(if (heightScale != 1f) Modifier.graphicsLayer { scaleY = heightScale } else Modifier)
        when {
            playPauseMotion != null -> ExpandedPlayPauseGlyph(
                motion = playPauseMotion,
                interactionSource = interactionSource,
                contentDescription = contentDescription,
                tint = tint,
                smoothness = smoothness,
                modifier = glyphModifier,
            )
            skipMotion != null && (shape == TransportShape.NEXT || shape == TransportShape.PREVIOUS) ->
                TransportSkipGlyph(
                    motion = skipMotion,
                    previous = shape == TransportShape.PREVIOUS,
                    contentDescription = contentDescription,
                    tint = tint,
                    smoothness = smoothness,
                    modifier = glyphModifier,
                )
            shape != null -> TransportShapeGlyph(
                shape = shape,
                tint = tint,
                contentDescription = contentDescription,
                smoothness = smoothness,
                modifier = glyphModifier,
            )
            icon != null -> Icon(
                painter = icon.painter(),
                contentDescription = contentDescription,
                tint = tint,
                modifier = glyphModifier,
            )
        }
    }
}

/** Draw-only diameter shared by the full player's transport press discs; hit targets stay unchanged. */
private val PLAYER_PRESS_CIRCLE_DIAMETER = 60.dp

/**
 * The skip glyphs' width and touch box, beside the larger play button, and
 * the vertical squash that keeps the pair low and long.
 */
private val PLAYER_SKIP_ICON_SIZE = 51.dp
private val PLAYER_SKIP_TOUCH_SIZE = 53.dp
private const val PLAYER_SKIP_HEIGHT_SCALE = 0.80f

/**
 * The gap between the transport buttons in the portrait player.
 *
 * Measured off the reference player: its three buttons' centres sit 263px
 * apart on a 1080px-wide screen, and the touch boxes are 53dp and 92dp, so
 * 15dp of gap lands the skips either side of the play button rather than out
 * at the edges the way SpaceAround spreads them.
 */
internal val TRANSPORT_SPACING = 15.dp

private val BOTTOM_ACTION_SIZE = 44.dp

/** What the lyrics and queue glyphs are drawn at inside [BOTTOM_ACTION_SIZE]. */
private val BOTTOM_ICON_SIZE = 29.dp

/**
 * The lit lyrics/queue tile, measured off Apple Music's as BitChord has it:
 * the glyph fills about three quarters of it, its corners about a fifth, and
 * it is white at a little over half strength so the artwork still colours it.
 * The glyph is cut out of the tile rather than drawn over it.
 */
private val BOTTOM_ACTIVE_TILE_SIZE = 35.dp
private val BOTTOM_ACTIVE_TILE_CORNER = 7.dp
private const val BOTTOM_ACTIVE_TILE_ALPHA = 0.62f

/**
 * Segment width for the Shuffle/Repeat/Autoplay capsule, which is always
 * three icons: the spacing leaves each glyph room without letting the capsule
 * read as three separate circles.
 */
private val PILL_SEGMENT_WIDTH_TRIPLE = 52.dp

/** What a segment's glyph is drawn at when it has no optical quirk to correct. */
private val PILL_ICON_SIZE = 24.dp

/** How wide a capsule of [segments] comes out, dividers included. */
private fun pillWidth(segments: Int): Dp =
    PILL_SEGMENT_WIDTH_TRIPLE * segments + 1.dp * (segments - 1)

/**
 * A row of controls joined into one capsule.
 *
 * The join is a hairline rather than a gap, which is what makes several
 * controls read as a single object — the shape the player uses for a set of
 * choices that all answer the same question: how the queue is played.
 */
@Composable
private fun Pill(
    modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit,
) {
    val ink = LocalPlayerAccent.current ?: LocalPlayerInk.current.value
    Row(
        modifier = modifier
            .height(BOTTOM_ACTION_SIZE)
            .clip(CircleShape)
            .background(ink.copy(alpha = 0.12f))
            .animateContentSize(
                animationSpec = spring(
                    dampingRatio = 0.82f,
                    stiffness = Spring.StiffnessMediumLow,
                ),
            ),
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}

@Composable
private fun PillDivider() {
    val ink = LocalPlayerAccent.current ?: LocalPlayerInk.current.value
    Box(
        Modifier
            .width(1.dp)
            .fillMaxHeight()
            .background(ink.copy(alpha = 0.20f)),
    )
}

/**
 * One control inside a [Pill] — [BottomGlyph]'s twin, squared off.
 *
 * Same behaviour down to the tap window, and deliberately not the same
 * composable: a glyph's highlight is a circle sized to itself, and a segment's
 * has to fill its share of the capsule edge to edge or the join stops reading
 * as one.
 */
@Composable
private fun PillSegment(
    contentDescription: String,
    onClick: () -> Unit,
    icon: PlayerIcon? = null,
    iconSize: Dp = PILL_ICON_SIZE,
    label: String? = null,
    highlighted: Boolean = false,
    haptic: Haptic = Haptic.Tap,
    loading: Boolean = false,
    /** See [BottomGlyph], where the same window means the same thing. */
    tapWindowMs: Long = 0L,
    width: Dp = PILL_SEGMENT_WIDTH_TRIPLE,
) {
    val haptics = rememberHaptics()
    val ink = LocalPlayerAccent.current ?: LocalPlayerInk.current.value
    val alphas = LocalPlayerAlphas.current
    val lastTap = remember { mutableLongStateOf(-tapWindowMs) }
    Box(
        modifier = Modifier
            .width(width)
            .height(BOTTOM_ACTION_SIZE)
            .background(if (highlighted) ink.copy(alpha = alphas.buttonFill) else Color.Transparent)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                enabled = !loading,
            ) {
                val now = uptimeMillis()
                if (now - lastTap.longValue >= tapWindowMs) {
                    lastTap.longValue = now
                    haptics.play(haptic)
                    onClick()
                }
            }
            .semantics { this.contentDescription = contentDescription },
        contentAlignment = Alignment.Center,
    ) {
        val tint = ink.copy(alpha = if (highlighted) alphas.primary else alphas.tertiary)
        Crossfade(
            targetState = loading,
            animationSpec = tween(durationMillis = 200),
            label = "pillSegmentLoading",
        ) { isLoading ->
            if (isLoading) {
                CircularProgressIndicator(
                    modifier = Modifier.size(17.dp),
                    color = ink,
                    strokeWidth = 2.dp,
                )
            } else if (icon != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Crossfade(
                        targetState = icon,
                        animationSpec = tween(durationMillis = 200),
                        label = "pillSegmentIcon",
                    ) { currentIcon ->
                        Icon(
                            painter = currentIcon.painter(),
                            contentDescription = null,
                            tint = tint,
                            modifier = Modifier
                                .size(iconSize),
                        )
                    }
                }
            } else if (label != null) {
                Text(
                    text = label,
                    color = tint,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
        }
    }
}

/**
 * The line under the transport: normally the output, and the party's name
 * whenever there is one.
 *
 * A party overrides the output rather than sitting beside it because the two
 * are not the same kind of fact. "Kushagra's Phone" answers which speaker in
 * this room; once there are four devices playing the same song, the room is no
 * longer what the listener is checking. The tap follows the label — whichever
 * one is on screen is the thing it opens.
 */
@Composable
internal fun OutputCaption(
    accountName: String?,
    onOpenOutput: () -> Unit,
    /** Who's in it, before the settings page — see [ListenTogetherMembersSheet]. */
    onOpenMembers: () -> Unit,
) {
    val ink = LocalPlayerAccent.current ?: LocalPlayerInk.current.value
    val alphas = LocalPlayerAlphas.current
    val badge = rememberPartyBadge()
    val outputName = rememberAudioOutputName(accountName)
    val outputFormat by PlayerPlatform.host.outputFormat.collectAsStateWithLifecycle()
    val nerdStats by NerdStats.current.collectAsStateWithLifecycle()
    // What the route is *capable* of, read off the negotiated AudioTrack —
    // the same figure the Audio Pipeline dialog states as fact, not what the
    // source merely claims.
    //
    // On its own this is a claim about the container, not about the music.
    // A float-capable route opens a float track for everything that plays
    // through it, so a 128kbps Opus scored exactly as high here as a studio
    // master and wore the same shine — which is what this used to do.
    val routeCarriesHiRes = outputFormat.carriesHiRes
    // So the stream has to be worth the container. Measured on the decoder's
    // own format rather than the source's advertised rung — the same figures
    // the Hi-Res Lossless badge below the seek bar reads, and for the same
    // reason: confirmed, not advertised.
    //
    // Both halves, because either alone says something the shine does not
    // mean. A hi-res file on the built-in speaker is capped at 16-bit before
    // it leaves the app, and a lossy stream stays lossy however wide the
    // track under it is. The shine means the device is receiving this music
    // at the quality it was sent in.
    val streamIsHiRes = nerdStats?.isHiRes == true
    val isHiResOutput = streamIsHiRes && routeCarriesHiRes
    // The host's first name, exactly as the output line already shortens the
    // account's — "Kushagra's Jam" alongside "Kushagra's Phone".
    val jamName = badge.hostFirstName
        ?.let { stringResource(Res.string.listen_together_jam, it) }
        ?: stringResource(Res.string.listen_together_jam_unnamed)
    val captionModifier = Modifier
        .fillMaxWidth(0.65f)
        .clickable { if (badge.inParty) onOpenMembers() else onOpenOutput() }
    if (!badge.inParty && isHiResOutput) {
        ShimmerText(
            text = outputName,
            style = MaterialTheme.typography.labelSmall.copy(
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center,
            ),
            modifier = captionModifier,
        )
    } else {
        Text(
            text = if (badge.inParty) jamName else outputName,
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
            // Text, so it takes the text role: the tertiary role is for icons
            // and only promises them 3:1 — see [inkHolds].
            color = ink.copy(alpha = alphas.secondary),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = captionModifier,
        )
    }
}

/** The three fields of a party [OutputCaption] draws. */
internal data class PartyBadge(
    val inParty: Boolean,
    val members: Int,
    val hostFirstName: String?,
)

private fun PartyUi.badge(): PartyBadge = PartyBadge(
    inParty = inParty,
    members = members.size,
    hostFirstName = members.firstOrNull(PartyMember::isHost)
        ?.displayName
        ?.trim()
        ?.split(Regex("\\s+"))
        ?.firstOrNull()
        ?.takeIf { it.isNotBlank() },
)

/**
 * Whether the host has taken control of the party this device is listening in.
 *
 * Same `distinctUntilChanged` treatment as [rememberPartyBadge], and for the
 * same reason: this answer changes about twice a party, while the state it is
 * read from is replaced every few seconds.
 *
 * @see ListenTogether.State.controlsLocked
 */
@Composable
internal fun rememberControlsLocked(): Boolean {
    val locked = remember {
        PlayerPlatform.host.party.map { it.controlsLocked }.distinctUntilChanged()
    }
    return locked
        .collectAsStateWithLifecycle(initialValue = PlayerPlatform.host.party.value.controlsLocked)
        .value
}

/**
 * [PartyBadge] as it changes, and only when it actually does.
 *
 * `distinctUntilChanged` is the point of this: the party's own state is
 * replaced on every heartbeat and every position report, none of which move any
 * of these three fields.
 */
@Composable
internal fun rememberPartyBadge(): PartyBadge {
    val badges = remember {
        PlayerPlatform.host.party.map { it.badge() }.distinctUntilChanged()
    }
    return badges
        .collectAsStateWithLifecycle(initialValue = PlayerPlatform.host.party.value.badge())
        .value
}

@Composable
private fun BottomGlyph(
    icon: PlayerIcon?,
    contentDescription: String,
    onClick: () -> Unit,
    highlighted: Boolean = false,
    haptic: Haptic = Haptic.Tap,
    label: String? = null,
    /**
     * Draws the glyph in this colour rather than the row's ink. Used for the
     * one state that is not about strength: a connected output route.
     */
    tint: Color? = null,
    /**
     * Shortest gap between taps that both reach [onClick]. A tap inside the
     * window of the last one is dropped whole — haptic included, so a swallowed
     * tap doesn't buzz as though something happened. The default lets every tap
     * through: only the glyphs whose work is too heavy to repeat at finger speed
     * ask for a window.
     */
    tapWindowMs: Long = 0L,
) {
    val haptics = rememberHaptics()
    val ink = LocalPlayerAccent.current ?: LocalPlayerInk.current.value
    // The main player's own opacity scale, so the bottom row is part of the
    // same picture as the rest of the player rather than a second one with
    // its own idea of how strong a glyph is. The reference player's bottom
    // icons measure 0.67 of the ink, and the role that draws the lyrics, the
    // queue and the AirPlay icon is 0.65 — the same strength, named once.
    val alphas = LocalPlayerAlphas.current
    // Read only from the click handler, never during composition, so writing it
    // costs no recomposition. Starts a full window in the past so the first tap
    // is never the one that gets swallowed.
    val lastTap = remember { mutableLongStateOf(-tapWindowMs) }
    // The lit tile is the player's ink, like the glyph beside it: a white tile
    // on a bright cover was the one thing in the row that ignored the scheme
    // the rest of the player follows.
    val tileColor = ink.copy(alpha = BOTTOM_ACTIVE_TILE_ALPHA)
    Box(
        modifier = Modifier
            .size(BOTTOM_ACTION_SIZE)
            // Lit, BitChord's way: a rounded square tile with the glyph cut out
            // of it, the artwork showing through. The glyph is drawn first and
            // the tile over it with SrcOut, which keeps the tile only where the
            // glyph is not. Offscreen only while lit, so an unlit glyph costs
            // no extra layer.
            .then(
                if (highlighted) {
                    Modifier
                        .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                        .drawWithContent {
                            drawContent()
                            val side = BOTTOM_ACTIVE_TILE_SIZE.toPx()
                            val corner = BOTTOM_ACTIVE_TILE_CORNER.toPx()
                            drawRoundRect(
                                color = tileColor,
                                topLeft = Offset((size.width - side) / 2f, (size.height - side) / 2f),
                                size = Size(side, side),
                                cornerRadius = CornerRadius(corner, corner),
                                blendMode = BlendMode.SrcOut,
                            )
                        }
                } else {
                    Modifier
                },
            )
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) {
                val now = uptimeMillis()
                if (now - lastTap.longValue >= tapWindowMs) {
                    lastTap.longValue = now
                    haptics.play(haptic)
                    onClick()
                }
            }
            .semantics { this.contentDescription = contentDescription },
        contentAlignment = Alignment.Center,
    ) {
        // Not while lit: the tile's cut-out needs the glyph drawn plainly in the
        // layer above, which is blended as a whole.
        val tintColor = tint ?: if (highlighted) ink else ink.copy(alpha = alphas.tertiary)
        if (icon != null) {
            Icon(
                painter = icon.painter(),
                contentDescription = null,
                tint = tintColor,
                modifier = Modifier
                    .size(BOTTOM_ICON_SIZE),
            )
        } else if (label != null) {
            Text(
                text = label,
                color = tintColor,
                fontSize = 19.sp,
                fontWeight = FontWeight.Bold,
            )
        }
    }
}

/** A credit that links somewhere, when [browseId] is known. */
internal fun Modifier.opensPage(browseId: String?, onOpen: (String) -> Unit): Modifier =
    if (browseId == null) {
        this
    } else {
        clip(LinkPressShape).clickable { onOpen(browseId) }
    }

/**
 * The press shape of anything in the player that links somewhere.
 *
 * Shared with [opensPage] so a credited name inside the artist line and a whole
 * title row above it answer a finger the same way, rather than one drawing a
 * rounded ripple and the other a square one.
 */
private val LinkPressShape = RoundedCornerShape(6.dp)

/** How fast the title/artist marquee crawls — unhurried, not a ticker. */
private const val MARQUEE_DP_PER_SEC = 26f

/** Clear air between the tail of the line and the copy chasing it round. */
private val MARQUEE_GAP = 48.dp

/** How long a line sits back at its start before the next pass — the "5 seconds" rest. */
private const val MARQUEE_REST_MS = 5_000L

/** Artist's head start is ceded to the title when both are scrolling, so they don't start as one block. */
internal const val MARQUEE_ARTIST_STAGGER_MS = 3_000L

/**
 * A single line of text that scrolls in place, only when it is too long for
 * [modifier]'s width to show in full.
 *
 * Idle text never animates — the scroll only kicks in once measurement proves
 * an ellipsis would otherwise be needed. When it does, the line is drawn twice
 * with [MARQUEE_GAP] between the copies and the pair is crawled leftwards by
 * exactly one copy-plus-gap: the trailing copy chases the leading one in from
 * the right and lands precisely where it started, so the offset reset at the
 * end of the pass falls under a copy already in position and cannot be seen.
 * The line therefore only ever travels one way — right to left, round and back
 * to its resting place — rather than bouncing back the way it came.
 *
 * A pass is: wait [startDelayMillis] (used to stagger the artist line behind
 * the title), crawl one full loop, then rest [MARQUEE_REST_MS] at the start
 * before going again. [onOverflowChange] reports whether this line is scrolling
 * at all, so a sibling line can decide whether it needs to stagger behind it.
 *
 * With [enabled] false the line is a plain ellipsised one — no copies, no
 * animation, nothing left running off screen.
 */
@Composable
internal fun MarqueeText(
    text: String,
    style: TextStyle,
    color: Color,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    startDelayMillis: Long = 0L,
    leading: (@Composable () -> Unit)? = null,
    onOverflowChange: (Boolean) -> Unit = {},
    /** Right-to-left text (Urdu, Arabic, …) aligns to the end instead of the start. */
    rtl: Boolean = false,
) {
    val density = LocalDensity.current
    val textMeasurer = rememberTextMeasurer()
    val textAlign = if (rtl) TextAlign.End else TextAlign.Start
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = if (rtl) Arrangement.End else Arrangement.Start,
    ) {
        if (leading != null) {
            leading()
            Spacer(Modifier.width(6.dp))
        }
        if (!enabled) {
            Text(
                text = text,
                style = style,
                color = color,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = textAlign,
                modifier = Modifier.weight(1f, fill = false),
            )
            return@Row
        }
        BoxWithConstraints(
            modifier = Modifier.weight(1f, fill = false).clipToBounds(),
            contentAlignment = if (rtl) Alignment.TopEnd else Alignment.TopStart,
        ) {
            val maxWidthPx = constraints.maxWidth
            val layout = remember(text, style, maxWidthPx) {
                textMeasurer.measure(text = text, style = style, maxLines = 1, softWrap = false)
            }
            val overflowing = layout.size.width > maxWidthPx
            LaunchedEffect(overflowing) { onOverflowChange(overflowing) }

            // One whole copy plus the gap behind it: that is the distance at
            // which the second copy is sitting exactly where the first was.
            val travelPx = if (overflowing) {
                layout.size.width + with(density) { MARQUEE_GAP.roundToPx() }
            } else {
                0
            }

            val offsetX = remember { Animatable(0f) }
            LaunchedEffect(text, travelPx, startDelayMillis) {
                offsetX.snapTo(0f)
                if (travelPx <= 0) return@LaunchedEffect
                val pxPerMs = with(density) { MARQUEE_DP_PER_SEC.dp.toPx() } / 1000f
                val scrollMs = (travelPx / pxPerMs).roundToInt().coerceAtLeast(400)
                delay(startDelayMillis)
                while (true) {
                    offsetX.animateTo(-travelPx.toFloat(), tween(scrollMs, easing = LinearEasing))
                    // Invisible: the trailing copy has arrived at the leading
                    // one's starting mark, so the line is already back where
                    // this puts it.
                    offsetX.snapTo(0f)
                    delay(MARQUEE_REST_MS)
                }
            }

            Row(
                // Measured unbounded so the copies actually lay out at their
                // full width, wider than the clipped box around them — bounded,
                // the text is truncated during its own measurement and sliding
                // it sideways just moves an already-cut string.
                modifier = Modifier
                    .wrapContentWidth(align = if (rtl) Alignment.End else Alignment.Start, unbounded = true)
                    .offset { IntOffset(offsetX.value.roundToInt(), 0) },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                MarqueeLine(text = text, style = style, color = color, rtl = rtl)
            if (overflowing) {
                Spacer(Modifier.width(MARQUEE_GAP))
                MarqueeLine(text = text, style = style, color = color, rtl = rtl)
                }
            }
        }
    }
}

/** One copy of a marquee's line, laid out at its full width rather than clipped. */
@Composable
private fun MarqueeLine(text: String, style: TextStyle, color: Color, rtl: Boolean = false) {
    Text(
        text = text,
        style = style,
        color = color,
        maxLines = 1,
        softWrap = false,
        overflow = TextOverflow.Clip,
        textAlign = if (rtl) TextAlign.End else TextAlign.Start,
    )
}

/**
 * The artist line: [MarqueeText] again, with every credited name in it tappable.
 *
 * ## Why not a scrolling row of links
 *
 * It was tried, and it is the obvious thing to reach for. It cannot be made to
 * work: a scroll state has to mutate to move the text, and every mutation
 * cancels whatever the finger was doing. With the crawl advancing the row every
 * frame, a tap that landed was a tap on whatever name the crawl had moved a name
 * into the finger's place — tapping "Blacha 2115" opened "Bedoes 2115". The
 * crawl also ran a scroll mutation per frame, which is what stopped a drag from
 * ever holding the row still.
 *
 * [MarqueeText] has neither problem, because it never scrolls anything. It
 * measures the string, draws it twice, and slides the pair with an
 * `Animatable` — no scroll state, no pointer interaction, and a tap lands on the
 * name that is under it. So this is that component, unchanged in every respect
 * that can be seen: same measurement, same clip, same two copies with the same
 * gap, same travel, same pace, same rest, same stagger, same ellipsis-free
 * clipping.
 *
 * The only difference is inside the copies, where the single line of text is now
 * the stretches [creditSegments] cut it into. The stretches are laid out back to
 * back with no gap of their own, so the line measures and draws the same; only
 * the stretches that are credited carry a tap target, and a credit with no
 * channel behind it carries none.
 */
@Composable
internal fun ArtistCreditsMarquee(
    /** The credit line as the source spelled it — this is what gets drawn. */
    text: String,
    credits: List<ArtistCredit>,
    style: TextStyle,
    color: Color,
    onOpenArtist: (browseId: String?, name: String) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    startDelayMillis: Long = 0L,
    /** Right-to-left text (Urdu, Arabic, …) aligns to the end instead of the start. */
    rtl: Boolean = false,
) {
    val density = LocalDensity.current
    val textMeasurer = rememberTextMeasurer()
    val segments = remember(text, credits) { creditSegments(text, credits) }

    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = if (rtl) Arrangement.End else Arrangement.Start) {
        if (!enabled) {
            CreditLine(segments = segments, style = style, color = color, onOpenArtist = onOpenArtist, rtl = rtl)
            return@Row
        }
        BoxWithConstraints(
            modifier = Modifier.weight(1f, fill = false).clipToBounds(),
            contentAlignment = if (rtl) Alignment.TopEnd else Alignment.TopStart,
        ) {
            val maxWidthPx = constraints.maxWidth
            // Measured as one string, exactly as the single-line version measured
            // it, so the line starts crawling at the same moment and travels the
            // same distance.
            val layout = remember(text, style, maxWidthPx) {
                textMeasurer.measure(text = text, style = style, maxLines = 1, softWrap = false)
            }
            val overflowing = layout.size.width > maxWidthPx
            val travelPx = if (overflowing) {
                layout.size.width + with(density) { MARQUEE_GAP.roundToPx() }
            } else {
                0
            }

            val offsetX = remember { Animatable(0f) }
            LaunchedEffect(text, travelPx, startDelayMillis) {
                offsetX.snapTo(0f)
                if (travelPx <= 0) return@LaunchedEffect
                val pxPerMs = with(density) { MARQUEE_DP_PER_SEC.dp.toPx() } / 1000f
                val scrollMs = (travelPx / pxPerMs).roundToInt().coerceAtLeast(400)
                delay(startDelayMillis)
                while (true) {
                    offsetX.animateTo(-travelPx.toFloat(), tween(scrollMs, easing = LinearEasing))
                    // Invisible, for the reason the single-line version's is: the
                    // trailing copy has arrived where the leading one started.
                    offsetX.snapTo(0f)
                    delay(MARQUEE_REST_MS)
                }
            }

            Row(
                modifier = Modifier
                    .wrapContentWidth(align = if (rtl) Alignment.End else Alignment.Start, unbounded = true)
                    .offset { IntOffset(offsetX.value.roundToInt(), 0) },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CreditLine(segments = segments, style = style, color = color, onOpenArtist = onOpenArtist, rtl = rtl)
            if (overflowing) {
                Spacer(Modifier.width(MARQUEE_GAP))
                CreditLine(segments = segments, style = style, color = color, onOpenArtist = onOpenArtist, rtl = rtl)
                }
            }
        }
    }
}

/**
 * The player's artist line: a tap asks where to go instead of opening the
 * artist immediately, because the same line sits under the song's album.
 */
@Composable
internal fun PlayerArtistLine(
    song: Song,
    style: TextStyle,
    color: Color,
    enabled: Boolean,
    startDelayMillis: Long,
    onOpenAlbum: (String) -> Unit,
    onOpenArtist: (browseId: String?, name: String) -> Unit,
    rtl: Boolean,
) {
    var menuOpen by remember(song.videoId) { mutableStateOf(false) }
    var chosenArtist by remember(song.videoId) { mutableStateOf<ArtistCredit?>(null) }
    val credits = remember(song.artist, song.artists, song.artistId) {
        artistCredits(song.artist, song.artists, song.artistId)
    }
    val menuHost = LocalMenuHost.current
    val origin = rememberMenuButtonOrigin()
    val latestArtist by rememberUpdatedState(chosenArtist)
    val latestSong by rememberUpdatedState(song)
    val latestOpenArtist by rememberUpdatedState(onOpenArtist)
    val latestOpenAlbum by rememberUpdatedState(onOpenAlbum)
    val artistMenu: @Composable ColumnScope.(close: () -> Unit) -> Unit = remember {
        { close ->
            val artist = latestArtist
            val currentSong = latestSong
            val ink = LocalPlayerAccent.current ?: LocalPlayerInk.current.value
            MenuRow(
                icon = Icons.Rounded.Person,
                label = stringResource(Res.string.go_to_artist),
                detail = (artist?.name ?: currentSong.artist).takeIf { it.isNotBlank() },
                ink = ink,
            ) {
                artist?.let { latestOpenArtist(it.browseId, it.name) }
                close()
            }
            MenuRow(
                icon = Icons.Rounded.Album,
                label = stringResource(Res.string.go_to_album),
                detail = currentSong.albumName?.takeIf { it.isNotBlank() },
                ink = ink,
                enabled = currentSong.albumId != null,
            ) {
                currentSong.albumId?.let(latestOpenAlbum)
                close()
            }
        }
    }
    DisposableEffect(menuHost) {
        onDispose { menuHost?.closeIfShowing(artistMenu) }
    }
    Box(modifier = Modifier.menuOriginOf(origin)) {
        ArtistCreditsMarquee(
            text = song.artist,
            credits = credits,
            style = style,
            color = color,
            enabled = enabled,
            startDelayMillis = startDelayMillis,
            onOpenArtist = { browseId, name ->
                chosenArtist = ArtistCredit(name = name, browseId = browseId)
                if (menuHost != null) {
                    menuHost.open(
                        anchorInWindow = origin.boundsInWindow(),
                        dark = true,
                        fromPlayer = true,
                        content = artistMenu,
                    )
                } else {
                    menuOpen = true
                }
            },
            rtl = rtl,
        )
        if (menuHost == null) {
            DropdownMenu(
                expanded = menuOpen,
                onDismissRequest = { menuOpen = false },
                modifier = Modifier
                    .widthIn(min = 190.dp, max = 280.dp)
                    .background(Color(0xFF1C1C1E), RoundedCornerShape(16.dp)),
                containerColor = Color(0xFF1C1C1E),
                tonalElevation = 0.dp,
            ) {
                val ink = LocalPlayerAccent.current ?: LocalPlayerInk.current.value
                DropdownMenuItem(
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Rounded.Person,
                            contentDescription = null,
                            tint = ink,
                            modifier = Modifier.size(20.dp),
                        )
                    },
                    text = {
                        val artistName = (chosenArtist?.name ?: song.artist).takeIf { it.isNotBlank() }
                        Column {
                            Text(
                                text = stringResource(Res.string.go_to_artist),
                                style = MaterialTheme.typography.bodyMedium,
                                color = ink,
                            )
                            if (artistName != null) {
                                Text(
                                    text = artistName,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = ink.copy(alpha = 0.6f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    },
                    onClick = {
                        menuOpen = false
                        chosenArtist?.let { onOpenArtist(it.browseId, it.name) }
                    },
                )
                DropdownMenuItem(
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Rounded.Album,
                            contentDescription = null,
                            tint = if (song.albumId != null) ink else ink.copy(alpha = 0.38f),
                            modifier = Modifier.size(20.dp),
                        )
                    },
                    text = {
                        val albumName = song.albumName?.takeIf { it.isNotBlank() }
                        Column {
                            Text(
                                text = stringResource(Res.string.go_to_album),
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (song.albumId != null) ink else ink.copy(alpha = 0.38f),
                            )
                            if (albumName != null) {
                                Text(
                                    text = albumName,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = (if (song.albumId != null) ink else ink.copy(alpha = 0.38f)).copy(alpha = 0.6f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    },
                    enabled = song.albumId != null,
                    onClick = {
                        menuOpen = false
                        song.albumId?.let(onOpenAlbum)
                    },
                )
            }
        }
    }
}

/**
 * One copy of the credit line: its stretches laid end to end, each credited one
 * tappable.
 *
 * No padding and no gap around a name, because any air of the project's own
 * would be air the single-line version never had — a name's tap target is its
 * glyphs, which is what the title above it does too.
 */
@Composable
private fun CreditLine(
    segments: List<CreditSegment>,
    style: TextStyle,
    color: Color,
    onOpenArtist: (browseId: String?, name: String) -> Unit,
    rtl: Boolean = false,
) {
    val textAlign = if (rtl) TextAlign.End else TextAlign.Start
    segments.forEach { segment ->
        val credit = segment.credit
        Text(
            text = segment.text,
            style = style,
            color = color,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Clip,
            textAlign = textAlign,
            modifier = if (credit == null) {
                Modifier
            } else {
                Modifier
                    .clip(LinkPressShape)
                    .clickable { onOpenArtist(credit.browseId, credit.name) }
            },
        )
    }
}

/** The small "E" pill for explicit tracks, kept outside the scrolling text. */
@Composable
internal fun ExplicitBadge(color: Color) {
    Text(
        text = "E",
        style = MaterialTheme.typography.labelSmall,
        color = color,
        modifier = Modifier
            .border(1.dp, color.copy(alpha = 0.72f), RoundedCornerShape(2.dp))
            .padding(horizontal = 3.dp),
    )
}

/**
 * Measure a child wider than its slot by [gutter] on each side and place it back
 * over that margin, still reporting the original width to the parent.
 *
 * The lists are the only things in the player you can scroll, and the side
 * padding left a strip of bare sheet down each edge. A finger that drifted into
 * one scrolled nothing and closed the player instead. Matching content padding
 * puts every row back exactly where it was drawn, so this is invisible.
 */
internal fun Modifier.bleedHorizontally(gutter: Dp): Modifier = layout { measurable, constraints ->
    val extra = gutter.roundToPx() * 2
    val widened = if (constraints.hasBoundedWidth) {
        constraints.copy(
            minWidth = constraints.minWidth + extra,
            maxWidth = constraints.maxWidth + extra,
        )
    } else {
        constraints
    }
    val placeable = measurable.measure(widened)
    val width = (placeable.width - extra).coerceAtLeast(0)
    layout(width, placeable.height) {
        placeable.place(-(placeable.width - width) / 2, 0)
    }
}

private fun formatTime(ms: Long): String {
    if (ms <= 0) return "0:00"
    val minutes = TimeUnit.MILLISECONDS.toMinutes(ms)
    val seconds = TimeUnit.MILLISECONDS.toSeconds(ms) % 60
    return "%d:%02d".format(Locale.ROOT, minutes, seconds)
}

/**
 * The gap between the two timestamps under the seek bar: just the "Lossless"
 * badge when one applies, and nothing otherwise. The stats line that used to
 * fall back to lives inside the sleeve now (see the bottom-centre overlay on
 * the artwork Box above), so there is no tap here to swap it in — the two say
 * the same thing at different resolutions, both read off the stream being
 * decoded rather than off what a source offered to send.
 */
@Composable
private fun LosslessOrStats(
    isLoading: Boolean,
    stillRacing: Boolean,
    losslessRequested: Boolean,
    effectiveQuality: AudioQuality,
    nerdStats: NerdStats.Snapshot?,
    modifier: Modifier = Modifier,
) {
    // Three switches, because the three read as three different claims: "we
    // are still looking", "this is lossless", "this is beyond CD". Someone
    // decluttering the player may want to keep the last and drop the first.
    // A hidden lossless badge hides its Hi-Res wording with it — the finer
    // label lives inside that badge, not beside it.
    val showUpgrade by PlayerSettings.showUpgradeBadge.collectAsStateWithLifecycle()
    val showLossless by PlayerSettings.showLosslessBadge.collectAsStateWithLifecycle()
    val showHiRes by PlayerSettings.showHiResBadge.collectAsStateWithLifecycle()
    when {
        // Dolby Atmos first, ahead of everything else the badge can say.
        //
        // It is the one answer that is *about this stream* rather than about
        // the search for a better one: an immersive mix is neither lossless
        // nor "still being looked for", and a track that is playing one said
        // so the moment the source named it. Read after the "upgrading" label,
        // it was hidden behind that label for as long as the lookup took —
        // which is how an Atmos track spent its opening seconds reading as a
        // plain lossy one, and how a phone that could not decode it kept
        // saying nothing at all.
        nerdStats?.isDolbyAtmos == true -> LosslessLabel(
            text = "Dolby Atmos",
            animated = true,
            iconPainter = painterResource(Res.drawable.ic_dolby_atmos),
            modifier = modifier,
        )
        // Still resolving — either the player itself is buffering, or a
        // module is still racing YouTube for this track in the background
        // (see [NerdStats.racingLossless]) even though YouTube already won
        // and is audible. Either way nothing measured yet to confirm with,
        // so this is a statement of intent, not a result — no shimmer, so
        // it never reads as "confirmed" before it is.
        // [stillRacing] on its own, not gated on the lossless preference: a
        // module outranks YouTube on the strength of the source order alone,
        // so the lookup runs — and can come back lossless — with that switch
        // off. Gating this on it left the badge blank through the wait and
        // then jumped straight to "Hi-Res Lossless".
        // The [isLoading] half is gated on `nerdStats == null` rather than
        // `nerdStats?.isLossless != true`: `isLoading` is just
        // `STATE_BUFFERING`, which a seek trips for a track whose quality
        // question was already settled — swallowing back into cache still
        // rebuffers. Gating on `!= true` read that rebuffer as "resolving"
        // again and flashed "Upgrading Quality" over a track already known
        // to be, say, Hi-Quality with no lossless copy anywhere. Once
        // [nerdStats] exists there is something measured to show instead, so
        // only a genuinely unmeasured track — or a real race via
        // [stillRacing] — earns this label.
        (stillRacing && nerdStats?.isLossless != true) ||
            (isLoading && losslessRequested && nerdStats == null) -> if (showUpgrade) LosslessLabel(
            // What is already true, ahead of what is still being looked for.
            // A race running over JioSaavn's 320kbps AAC and one running over
            // YouTube's 160kbps Opus were both drawn as a bare "Upgrading
            // Quality", which reads as "this is not good yet" — wrong on the
            // first, where the track is already at the top of what lossy gets
            // and the search is only chasing a lossless copy that may not
            // exist. Naming the floor first makes the label describe a track
            // rather than a wait.
            //
            // Decided on [NerdStats.Snapshot.isHiQuality] rather than on which
            // source won, for the reason that property already gives: a
            // 320kbps stream is a 320kbps stream wherever it came from. It is
            // read off the stream rather than off what the module offered, so
            // a JioSaavn AAC qualifies once its container has stated its rate;
            // YouTube's Opus sits under the threshold and keeps the plain
            // label it had.
            text = if (nerdStats?.isHiQuality == true) {
                stringResource(Res.string.high_quality_upgrading)
            } else {
                stringResource(Res.string.upgrading_quality)
            },
            // Apple's lossless glyph — upstream v1.8.1's — not the headphones
            // this defaulted to: the wait is FOR lossless, and the badge that
            // ends the wait already shows this glyph.
            iconPainter = painterResource(Res.drawable.ic_lossless),
            animated = false,
            modifier = modifier,
        )
        showLossless && nerdStats?.isLossless == true -> LosslessLabel(
            // Same line Tidal, Deezer and Apple Music draw it at — see
            // [NerdStats.Snapshot.isHiRes]. The Hi-Res wording is a switch of
            // its own: turning it off keeps the badge and drops the claim.
            text = stringResource(
                if (nerdStats.isHiRes && showHiRes) Res.string.hi_res_lossless else Res.string.lossless,
            ),
            // Apple's lossless glyph, as upstream v1.8.1 draws it here.
            iconPainter = painterResource(Res.drawable.ic_lossless),
            // Shimmer is reserved for the thing that was asked for and
            // confirmed. It is what makes the badge read as an achievement
            // rather than a label, which only one of these two is.
            animated = true,
            modifier = modifier,
        )
        // Lossy, but the good end of lossy — a module's 320kbps tier, which
        // for a great many tracks is the best copy that exists anywhere the
        // app can reach. See [NerdStats.Snapshot.isHiQuality].
        nerdStats?.isHiQuality == true -> LosslessLabel(
            text = stringResource(Res.string.high_quality),
            animated = false,
            modifier = modifier,
        )
        effectiveQuality == AudioQuality.LOW && nerdStats?.isLowQuality == true -> LosslessLabel(
            text = stringResource(Res.string.data_saver),
            animated = false,
            modifier = modifier,
        )
        effectiveQuality == AudioQuality.MEDIUM && nerdStats?.isMediumQuality == true -> LosslessLabel(
            text = stringResource(Res.string.medium_quality),
            animated = false,
            modifier = modifier,
        )
        else -> {}
    }
}

/** A quality glyph ahead of the status label. */
@Composable
private fun LosslessLabel(
    text: String,
    animated: Boolean,
    modifier: Modifier = Modifier,
    icon: PlayerIcon? = PlayerIcons.Output,
    iconPainter: Painter? = null,
) {
    val ink = LocalPlayerAccent.current ?: LocalPlayerInk.current.value
    val alphas = LocalPlayerAlphas.current
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val tint = ink.copy(alpha = alphas.secondary * QUALITY_BADGE_ALPHA)
        if (iconPainter != null) {
            Icon(
                painter = iconPainter,
                contentDescription = null,
                tint = tint,
                modifier = Modifier
                    .size(width = 15.dp, height = 11.dp),
            )
        } else if (icon != null) {
            Icon(
                painter = icon.painter(),
                contentDescription = null,
                tint = tint,
                modifier = Modifier
                    .size(14.dp),
            )
        }
        Spacer(Modifier.width(4.dp))
        if (animated) {
            ShimmerText(text = text)
        } else {
            Text(
                text = text,
                style = MaterialTheme.typography.labelMedium.copy(
                    fontSize = (MaterialTheme.typography.labelMedium.fontSize.value + 2).sp,
                ),
                color = ink.copy(alpha = alphas.secondary * QUALITY_BADGE_ALPHA),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * "Lossless", with a highlight band sweeping left to right across it every
 * three seconds — confirmed, not just claimed, so it's worth the shine.
 *
 * The band's width is measured off the text itself via [onSizeChanged]
 * rather than assumed, so the sweep always clears the word fully at both
 * ends instead of being sized for whatever length happened to be typical.
 *
 * [style] and [baseAlpha] default to the quality badge's own look; the output
 * caption under the transport passes its own so the same sweep can run across
 * a differently-sized, centred line without the badge's styling leaking in.
 */
@Composable
private fun ShimmerText(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = MaterialTheme.typography.labelMedium.copy(
        fontWeight = FontWeight.SemiBold,
        // One size for the badge whichever way it is drawn: this default is the
        // quality badge's own look, and the plain labels beside it are asked
        // for the same +2. They drifted apart when only one of the two was
        // raised, which left "Lossless" the small one.
        fontSize = (MaterialTheme.typography.labelMedium.fontSize.value + 2).sp,
    ),
    baseAlpha: Float = LocalPlayerAlphas.current.secondary,
) {
    val ink = LocalPlayerAccent.current ?: LocalPlayerInk.current.value
    // Under "reduce animation" the band parks mid-word rather than sweeping:
    // the badge still reads as special, but a lossless track no longer keeps
    // an offscreen text layer redrawing for as long as it plays.
    val reduceAnimation by PlayerSettings.reduceAnimation.collectAsStateWithLifecycle()
    // The band sweeps across the word and then comes to rest.
    //
    // It used to sweep forever, which meant a lossless track kept an
    // offscreen composited text layer redrawing at display refresh rate for
    // as long as the player was open — for a badge that reads the same
    // whether it is sweeping or not. It sweeps twice now and then parks in
    // the middle, which is the look "reduce animation" has always parked it
    // in, and the redrawing stops with it: nothing here wakes the display
    // again until the track changes.
    val progress = remember { Animatable(0.5f) }
    LaunchedEffect(text, reduceAnimation) {
        if (reduceAnimation) {
            progress.snapTo(0.5f)
            return@LaunchedEffect
        }
        repeat(SHIMMER_SWEEPS) {
            progress.animateTo(1f, tween(SHIMMER_SWEEP_MS, easing = LinearEasing))
            progress.animateTo(0f, tween(SHIMMER_SWEEP_MS, easing = LinearEasing))
        }
        progress.animateTo(0.5f, tween(SHIMMER_SETTLE_MS, easing = FastOutSlowInEasing))
    }
    val baseColor = ink.copy(alpha = baseAlpha)
    // The glyphs are laid out and drawn once, in plain white, and the moving
    // band is painted over them in the draw phase with SrcIn — which keeps the
    // glyphs' coverage and takes the gradient's colour, the same pixels a
    // brush in the text style draws. As a brush the band was part of the
    // style, so every frame of the sweep recomposed the text for the whole
    // length of a lossless track.
    Text(
        text = text,
        style = style,
        color = ink,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier
            .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
            .drawWithContent {
                drawContent()
                val width = size.width
                val band = width * 0.6f
                val center = -band + progress.value * (width + 2 * band)
                drawRect(
                    brush = Brush.linearGradient(
                        colorStops = arrayOf(0f to baseColor, 0.5f to ink, 1f to baseColor),
                        start = Offset(center - band, 0f),
                        end = Offset(center + band, 0f),
                    ),
                    blendMode = BlendMode.SrcIn,
                )
            },
    )
}

/** How many times the lossless badge sweeps before it comes to rest. */
private const val SHIMMER_SWEEPS = 2

/** How long one half of a sweep takes — across the word, and back. */
private const val SHIMMER_SWEEP_MS = 1_200

/** How long the badge takes to park in the middle once it has swept. */
private const val SHIMMER_SETTLE_MS = 600

/**
 * "FLAC · 24-bit · 96.0 kHz · 4608 kbps · Stereo" — whichever of those the
 * player has actually reported. A figure it hasn't is dropped rather than
 * filled in, so a short line means little was known, never that something was
 * invented.
 *
 * Bitrate is stated for a lossless stream too, and is the rate its samples
 * decode to — 1411 for 16-bit/44.1kHz, 4608 for 24-bit/96kHz. It is the same
 * figure Tidal, Deezer and Apple Music print next to a lossless track, and the
 * one a listener can carry from track to track; a FLAC's compressed rate
 * cannot, because it says more about how compressible that recording was than
 * about the copy being played.
 */
@Composable
private fun NerdStats.Snapshot.describe(): String? {
    val parts = buildList {
        codecLabel(mimeType)?.let(::add)
        bitDepth?.let { add(stringResource(Res.string.bit_depth, it)) }
        sampleRateHz?.let { add(NerdStats.megahertzLabel(it) ?: "%.1f kHz".format(Locale.ROOT, it / 1000f)) }
        // See [NerdStats.Snapshot.displayBitrateKbps]: PCM rate for
        // lossless, nothing when unknown, encoded rate otherwise.
        displayBitrateKbps()?.let { add("$it kbps") }
        channels?.let {
            add(
                when (it) {
                    1 -> stringResource(Res.string.mono)
                    2 -> stringResource(Res.string.stereo)
                    else -> stringResource(Res.string.channel_count, it)
                },
            )
        }
    }
    return parts.joinToString(" · ").takeIf { it.isNotEmpty() }
}

/** The codec under its usual name rather than its MIME type. */
private fun codecLabel(mimeType: String?): String? = when {
    mimeType == null -> null
    mimeType.endsWith("opus") -> "Opus"
    mimeType.endsWith("mp4a-latm") -> "AAC"
    mimeType.endsWith("vorbis") -> "Vorbis"
    mimeType.endsWith("mpeg") -> "MP3"
    mimeType.endsWith("flac") -> "FLAC"
    mimeType.endsWith("alac") -> "ALAC"
    else -> mimeType.substringAfter('/').uppercase(Locale.ROOT)
}

/** Wording for the stats line; see [TrackAnalysisState]. */
@Composable
private fun TrackAnalysisState.localizedLabel(): String = when (this) {
    TrackAnalysisState.ANALYSED -> stringResource(Res.string.analysis_complete)
    TrackAnalysisState.REFINING -> stringResource(Res.string.analysis_refining)
    TrackAnalysisState.ANALYSING -> stringResource(Res.string.analysis_in_progress)
    TrackAnalysisState.WAITING -> stringResource(Res.string.waiting)
    TrackAnalysisState.FAILED -> stringResource(Res.string.failed)
}
