package com.music.bitchord.ui.motion

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * A switch whose knob stretches as it travels and snaps back when it lands.
 *
 * The knob is a circle most of the time and a wide pill while it is moving.
 * The stretch comes from the knob's own speed — the spring's velocity, which
 * is at its largest in the middle of the travel and zero at both ends — so
 * the knob is widest when it is fastest and round again when it stops. It is
 * the same stretch a finger makes when it drags something across a table.
 */
@Composable
fun SquashSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    /** The track's colour, on and off. */
    trackOn: Color = MaterialTheme.colorScheme.primary,
    trackOff: Color = MaterialTheme.colorScheme.surfaceVariant,
    knobColor: Color = MaterialTheme.colorScheme.onPrimary,
) {
    val travel = rememberTravel(if (checked) 1f else 0f)
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val density = LocalDensity.current
    val trackWidth = 52.dp
    val trackHeight = 30.dp
    val knobSize = 24.dp
    val knobTravel = with(density) { (trackWidth - knobSize - 6.dp).toPx() }
    val stretch = squashFromVelocity(travel.velocity, max = 0.5f)
    val pressedStretch = if (pressed) 1.12f else 1f

    Box(
        modifier = modifier
            .size(trackWidth, trackHeight)
            .clip(RoundedCornerShape(trackHeight / 2))
            .background(if (checked) trackOn else trackOff)
            .toggleable(
                value = checked,
                enabled = enabled,
                interactionSource = interaction,
                indication = null,
                role = Role.Switch,
                onValueChange = onCheckedChange,
            ),
        contentAlignment = Alignment.CenterStart,
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val radius = size.height / 2f
            val knobRadius = size.height * 0.4f
            val x = radius + knobTravel * travel.value
            // The knob is wider than it is tall while it travels, and its
            // edges stay on the track: the stretch is about the middle.
            val halfWidth = knobRadius * (1f + (stretch - 1f) * 0.9f)
            val halfHeight = knobRadius * pressedStretch
            drawOval(
                color = knobColor,
                topLeft = Offset(x - halfWidth, size.height / 2f - halfHeight),
                size = Size(halfWidth * 2f, halfHeight * 2f),
            )
        }
    }
}

/**
 * A button that only acts if it is held.
 *
 * The hold fills the button from its leading edge. Letting go early drains the
 * fill back rather than snapping it away, so the button's own state is what
 * says how far the hold got — a destructive action that was nearly confirmed
 * reads as nearly confirmed.
 *
 * A hold takes longer than a tap on purpose: the point is to be sure.
 */
@Composable
fun HoldToConfirmButton(
    label: String,
    onConfirm: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    /** How long the hold has to last. */
    holdMillis: Long = 1_200L,
    /** The colour the fill sweeps in. */
    fill: Color = MaterialTheme.colorScheme.error,
    /** The colour of the button itself. */
    background: Color = MaterialTheme.colorScheme.surfaceVariant,
    contentColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
) {
    val scope = rememberCoroutineScope()
    val progress = remember { Animatable(0f) }
    var job by remember { mutableStateOf<Job?>(null) }

    Box(
        modifier = modifier
            .height(48.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(background)
            .pointerInput(enabled, holdMillis) {
                if (!enabled) return@pointerInput
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val change = event.changes.firstOrNull() ?: continue
                        if (change.pressed) {
                            if (job == null) {
                                job = scope.launch {
                                    progress.snapTo(progress.value)
                                    progress.animateTo(
                                        targetValue = 1f,
                                        animationSpec = tween(
                                            durationMillis = holdMillis.toInt(),
                                            easing = LinearEasing,
                                        ),
                                    )
                                    onConfirm()
                                    progress.animateTo(0f, Motion.drain)
                                    job = null
                                }
                            }
                        } else {
                            job?.cancel()
                            job = null
                            if (progress.value > 0f) {
                                scope.launch { progress.animateTo(0f, Motion.drain) }
                            }
                        }
                        change.consume()
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        // The fill, from the leading edge.
        Canvas(Modifier.fillMaxSize()) {
            val p = progress.value.coerceIn(0f, 1f)
            if (p > 0f) {
                drawRect(
                    color = fill,
                    size = Size(size.width * p, size.height),
                )
            }
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            color = contentColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .padding(horizontal = 16.dp)
                .graphicsLayer { alpha = 1f - progress.value.coerceIn(0f, 1f) * 0.6f },
        )
    }
}

/**
 * A row of tabs with a pill that glides between them.
 *
 * The pill does not move as a block. Its leading edge runs ahead to the new
 * tab and its trailing edge follows, so the pill stretches on the way and
 * catches up as it lands — the same way a rubber band pulled between two
 * points behaves. Which edge leads depends on the direction of the change:
 * going right, the left edge leads; going left, the right one does.
 *
 * The tabs are laid out by hand rather than by a [Row], because the pill has
 * to know where each tab ended up: a tab that is measured by the layout and
 * drawn by the same layout cannot drift from the pill that marks it, and the
 * whole thing keeps working inside a scrolling row.
 */
@Composable
fun GlidePillTabs(
    labels: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    /** The pill's colour. */
    pillColor: Color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.10f),
    /** The colour of the selected tab's label. */
    contentColor: Color = MaterialTheme.colorScheme.onBackground,
    /** The colour of the other tabs' labels. */
    inactiveColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    itemSpacing: Dp = 8.dp,
    itemPadding: Dp = 12.dp,
    verticalPadding: Dp = 8.dp,
    /** The pill's corner radius. */
    radius: Dp = 9.dp,
    /** Whether the pill is filled (the search filters) or a wash (the Library's segments). */
    filled: Boolean = false,
    /**
     * The background the tabs that are not selected keep behind their labels.
     *
     * Null leaves them bare, which is what the Library's segments want: one
     * pill, moving. The search filters keep their own quiet pills and give
     * the moving one to the selected tab.
     */
    inactiveBackground: Color? = null,
) {
    val density = LocalDensity.current
    val spacingPx = with(density) { itemSpacing.toPx() }
    val radiusPx = with(density) { radius.toPx() }
    // Where each tab ended up, in the layout's own coordinates.
    var slots by remember { mutableStateOf<List<Pair<Float, Float>>>(emptyList()) }
    val lead = remember { Animatable(0f) }
    val trail = remember { Animatable(0f) }
    var placed by remember { mutableStateOf(false) }

    LaunchedEffect(selectedIndex, slots) {
        val slot = slots.getOrNull(selectedIndex) ?: return@LaunchedEffect
        if (!placed) {
            lead.snapTo(slot.first)
            trail.snapTo(slot.second)
            placed = true
            return@LaunchedEffect
        }
        if (slot.first >= lead.value) {
            // The leading edge runs ahead; the trailing one stretches after it.
            lead.animateTo(slot.first, Motion.pillLeading)
            trail.animateTo(slot.second, Motion.pillTrailing)
        } else {
            trail.animateTo(slot.second, Motion.pillLeading)
            lead.animateTo(slot.first, Motion.pillTrailing)
        }
    }

    Layout(
        modifier = modifier
            .drawBehind {
                if (!placed) return@drawBehind
                val left = min(lead.value, trail.value)
                val right = max(lead.value, trail.value)
                if (right - left <= 0f) return@drawBehind
                drawRoundRect(
                    color = pillColor,
                    topLeft = Offset(left, 0f),
                    size = Size(right - left, size.height),
                    cornerRadius = CornerRadius(radiusPx),
                )
            },
        content = {
            labels.forEachIndexed { index, label ->
                val selected = index == selectedIndex
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelLarge,
                    color = if (selected) {
                        if (filled) MaterialTheme.colorScheme.background else contentColor
                    } else {
                        inactiveColor
                    },
                    maxLines = 1,
                    modifier = Modifier
                        .clip(RoundedCornerShape(radius))
                        .pointerInput(index) {
                            detectTapGestures { onSelect(index) }
                        }
                        .padding(horizontal = itemPadding, vertical = verticalPadding)
                        .then(
                            if (!selected && inactiveBackground != null) {
                                Modifier.background(inactiveBackground, RoundedCornerShape(radius))
                            } else {
                                Modifier
                            },
                        ),
                )
            }
        },
    ) { measurables, constraints ->
        val placeables = measurables.map { it.measure(constraints.copy(minWidth = 0, minHeight = 0)) }
        val width = placeables.sumOf { it.width } + spacingPx * (placeables.size - 1).coerceAtLeast(0)
        val height = placeables.maxOfOrNull { it.height } ?: 0
        layout(width.toInt().coerceAtLeast(0), height) {
            var x = 0f
            val measured = mutableListOf<Pair<Float, Float>>()
            placeables.forEach { placeable ->
                placeable.placeRelative(x.toInt(), 0)
                measured += x to (x + placeable.width)
                x += placeable.width + spacingPx
            }
            slots = measured
        }
    }
}

/**
 * The star that fills like liquid when a track is liked.
 *
 * The fill rises from the bottom of the star and carries a wave with it. The
 * wave is not decoration: it is the momentum of the fill, so a tap throws
 * the liquid up one side and it slops back, and a second tap pulls it back
 * down the same way. Once it settles the star is simply filled.
 *
 * The star is drawn here rather than taken from the icon set, because a
 * liquid needs the outline as a shape to fill — the icon is a picture of one.
 */
@Composable
fun LiquidStarIcon(
    liked: Boolean,
    modifier: Modifier = Modifier,
    iconSize: Dp = 24.dp,
    /** The colour the liquid is. */
    liquid: Color = MaterialTheme.colorScheme.primary,
    /** The colour of the star's outline. */
    outline: Color = MaterialTheme.colorScheme.onSurface,
) {
    val level = remember { Animatable(if (liked) 1f else 0f) }
    val slosh = remember { Animatable(0f) }
    var phase by remember { mutableStateOf(0f) }

    LaunchedEffect(liked) {
        slosh.snapTo(1f)
        slosh.animateTo(0f, Motion.bouncy)
        if (liked) {
            level.animateTo(1f, Motion.bouncy)
        } else {
            level.animateTo(0f, Motion.snappy)
        }
    }
    // The wave's own clock: it keeps moving for as long as the liquid is
    // still settling.
    LaunchedEffect(liked) {
        var last = withFrameNanos { it }
        while (slosh.value > 0.001f || level.isRunning) {
            val now = withFrameNanos { it }
            val dt = ((now - last) / 1_000_000_000f).coerceAtMost(0.05f)
            last = now
            phase = (phase + dt * 5.5f) % (2f * PI.toFloat())
        }
    }

    Canvas(modifier.size(iconSize)) {
        val path = starPath(this.size)
        val p = level.value.coerceIn(0f, 1f)
        // The surface of the liquid, in pixels from the top.
        val surface = this.size.height * (1f - p)
        val amplitude = this.size.height * 0.10f * slosh.value.coerceIn(0f, 1f)
        if (p > 0.001f) {
            // The liquid, clipped to the star.
            clipPath(path) {
                val wave = Path()
                val steps = 24
                wave.moveTo(0f, surface)
                for (i in 0..steps) {
                    val x = this.size.width * i / steps
                    val y = surface +
                        sin(phase + i / steps * 2f * PI.toFloat()) * amplitude +
                        sin(phase * 1.7f + i / steps * 3.4f * PI.toFloat()) * amplitude * 0.35f
                    wave.lineTo(x, y)
                }
                wave.lineTo(this.size.width, this.size.height)
                wave.lineTo(0f, this.size.height)
                wave.close()
                drawPath(wave, color = liquid)
            }
        }
        // The outline, always: a star that has no line around it is a blob.
        drawPath(
            path = path,
            color = outline,
            style = Stroke(
                width = 1.8.dp.toPx(),
                cap = StrokeCap.Round,
                join = StrokeJoin.Round,
            ),
        )
    }
}

/** The star's shape, as a path in a box of [size]. The same ten points the icon set draws. */
private fun starPath(size: Size): Path {
    val path = Path()
    val scale = size.minDimension / 24f
    fun x(v: Float) = v * scale
    fun y(v: Float) = v * scale
    val cx = 12f
    val cy = 12.3f
    val outer = 10.3f
    val inner = 4.35f
    path.moveTo(x(cx), y(cy - outer))
    for (index in 1..10) {
        val radius = if (index % 2 == 1) inner else outer
        val angle = (-PI / 2 + index * PI / 5).toFloat()
        path.lineTo(
            x(cx + radius * cos(angle)).toFloat(),
            y(cy + radius * sin(angle)).toFloat(),
        )
    }
    path.close()
    return path
}

/**
 * A button that becomes a progress bar while it works.
 *
 * The two are the same shape: a rounded rectangle whose corners tighten as
 * the fill comes up, so a button turning into a bar is one thing moving
 * rather than two things swapping. The label fades as the bar grows, and the
 * bar fades back into a button when the work is done.
 */
@Composable
fun MorphProgressButton(
    /** What the button says while it is idle. */
    label: String,
    /** Null while idle; 0..1 while it works. */
    progress: Float?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onClick: () -> Unit = {},
    /** The colour the progress is drawn in. */
    accent: Color = MaterialTheme.colorScheme.primary,
    background: Color = MaterialTheme.colorScheme.surfaceVariant,
    contentColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
) {
    val working = progress != null
    val morph by animateFloatAsState(
        targetValue = if (working) 1f else 0f,
        animationSpec = Motion.snappy,
        label = "morph",
    )
    Box(
        modifier = modifier
            .height(44.dp)
            .clip(RoundedCornerShape(12.dp - 6.dp * morph))
            .background(background)
            .pointerInput(enabled, working) {
                if (enabled && !working) detectTapGestures { onClick() }
            },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val p = progress?.coerceIn(0f, 1f) ?: 0f
            if (p > 0f) {
                drawRoundRect(
                    color = accent,
                    size = Size(size.width * p, size.height),
                    cornerRadius = CornerRadius((12.dp - 6.dp * morph).toPx()),
                )
            }
        }
        if (morph < 0.99f) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                color = contentColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .padding(horizontal = 16.dp)
                    .graphicsLayer { alpha = 1f - morph },
            )
        }
    }
}

/**
 * A handoff between two states of a page: what was loading fades out while
 * what has arrived fades in over it.
 *
 * The two overlap rather than taking turns, and the arriving half waits a
 * moment before it starts: a skeleton that vanishes and a list that appears
 * in the same frame is a cut, while a skeleton that fades as the list settles
 * over it reads as the list having been there all along, arriving.
 */
@Composable
fun <T> MotionCrossfade(
    targetState: T,
    modifier: Modifier = Modifier,
    /** How long the arriving half takes to come in. */
    enterMillis: Int = 240,
    /** How long the leaving half takes to go. */
    exitMillis: Int = 180,
    content: @Composable (T) -> Unit,
) {
    androidx.compose.animation.AnimatedContent(
        targetState = targetState,
        modifier = modifier,
        transitionSpec = {
            androidx.compose.animation.fadeIn(
                androidx.compose.animation.core.tween(
                    durationMillis = enterMillis,
                    delayMillis = 70,
                    easing = androidx.compose.animation.core.FastOutSlowInEasing,
                ),
            ) togetherWith androidx.compose.animation.fadeOut(
                androidx.compose.animation.core.tween(durationMillis = exitMillis),
            )
        },
        label = "motion-crossfade",
    ) { state -> content(state) }
}

/**
 * A section's arrival: it fades up into place once, the first time it exists.
 *
 * Pages used to put everything on screen in the first frame — a shelf was
 * simply there, at full strength, and the eye had nowhere to start. This is
 * the opposite: each section rises a few dp and fades in, and the sections are
 * staggered a little so a page assembles itself in reading order rather than
 * appearing all at once.
 *
 * It runs once per [key]. A shelf that recomposes because its contents changed
 * does not replay the arrival, and a row scrolled back into view does not
 * either — the motion belongs to the page arriving, not to scrolling.
 */
@Composable
fun Modifier.motionReveal(
    key: Any?,
    /** Where this section sits on the page; later ones start a little later. */
    index: Int = 0,
    enabled: Boolean = true,
    /** How far it rises, in dp. */
    distance: Dp = 10.dp,
): Modifier = composed {
    if (!enabled) return@composed this
    // Only the first screenful is staggered; past that the delay would be
    // longer than the scroll that brought the section into view.
    val staggered = remember(key) { index.coerceAtMost(MAX_STAGGERED) }
    var shown by remember(key) { mutableStateOf(false) }
    LaunchedEffect(key, enabled) {
        if (staggered > 0) delay(STAGGER_MS * staggered)
        shown = true
    }
    val progress by animateFloatAsState(
        targetValue = if (shown) 1f else 0f,
        animationSpec = spring(dampingRatio = 0.82f, stiffness = 420f),
        label = "section-reveal",
    )
    graphicsLayer {
        alpha = progress
        translationY = (1f - progress) * distance.toPx()
    }
}

/** How many sections a page staggers before it stops. */
private const val MAX_STAGGERED = 6

/** The gap between one section's arrival and the next. */
private const val STAGGER_MS = 45L

/** [motionReveal] as a composable, for a section that is easier to wrap than to modify. */
@Composable
fun Reveal(
    key: Any?,
    index: Int = 0,
    enabled: Boolean = true,
    content: @Composable () -> Unit,
) {
    androidx.compose.foundation.layout.Box(
        androidx.compose.ui.Modifier.motionReveal(key = key, index = index, enabled = enabled),
    ) { content() }
}
