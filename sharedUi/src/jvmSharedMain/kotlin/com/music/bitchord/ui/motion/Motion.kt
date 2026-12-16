package com.music.bitchord.ui.motion

import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlin.math.abs

/**
 * The app's motion, written once.
 *
 * Every spring here is a *spring* rather than a curve: a curve runs for a
 * fixed time and stops dead, and a knob that stops dead at the end of its
 * travel reads as a machine. A spring has a velocity at the end of its
 * travel, so it can be handed to whatever it is driving — the switch's knob
 * is stretched by the speed it is moving at and springs back when it lands.
 *
 * The constants are grouped by how they behave rather than by what they are
 * used for, so a new surface can pick the one that matches how it should feel
 * without having to reverse-engineer somebody else's number.
 */
object Motion {

    /**
     * The default: quick to start, quick to arrive, with a little overshoot.
     *
     * For anything the listener is waiting on — a tab changing, a sheet
     * opening — where being slightly late is better than being late.
     */
    val snappy: FiniteAnimationSpec<Float> = spring(
        dampingRatio = 0.72f,
        stiffness = 620f,
    )

    /** Softer and slower: for large surfaces, where a fast spring reads as a jump. */
    val gentle: FiniteAnimationSpec<Float> = spring(
        dampingRatio = 0.86f,
        stiffness = 320f,
    )

    /** Springy enough to be noticed: for a thing that was pushed and is settling. */
    val bouncy: FiniteAnimationSpec<Float> = spring(
        dampingRatio = 0.55f,
        stiffness = 480f,
    )

    /** The switch's knob: stiff, so it lands promptly, and underdamped, so it settles visibly. */
    val knob: FiniteAnimationSpec<Float> = spring(
        dampingRatio = 0.62f,
        stiffness = 700f,
    )

    /** How fast a fill drains when a hold is released early. */
    val drain: FiniteAnimationSpec<Float> = tween(durationMillis = 220)

    /** The pill that glides between tabs: the leading edge is the quick one. */
    val pillLeading: FiniteAnimationSpec<Float> = spring(
        dampingRatio = 0.78f,
        stiffness = 780f,
    )

    /** The trailing edge lags behind it, so the pill stretches on the way. */
    val pillTrailing: FiniteAnimationSpec<Float> = spring(
        dampingRatio = 0.9f,
        stiffness = 420f,
    )
}

/**
 * The stretch a moving knob gets from the speed it is moving at.
 *
 * A switch that changes state has a direction and a velocity, and the knob
 * can show both: it is wider while it is travelling and round again once it
 * has landed. [velocity] is in units of the animated value per second — the
 * knob's own travel, which is 0 at the ends and fastest in the middle.
 *
 * @param max how much wider the knob may get, as a fraction of its width.
 */
fun squashFromVelocity(velocity: Float, max: Float = 0.42f): Float =
    1f + (abs(velocity) / 12f).coerceIn(0f, 1f) * max

/**
 * The pull of a button toward the pointer, and the lean of what is inside it.
 *
 * A button that answers the pointer before it is clicked is most of what
 * separates a desktop app from a page in a browser. The pull is small — a few
 * dp — and the inner label leans a little further than the button does, so
 * the two layers separate as the pointer moves and the button reads as a
 * physical thing rather than a picture of one.
 *
 * Only for pointers: on a touch screen there is no pointer to answer, and a
 * control that moved under a finger would be a control that moved by itself.
 * The caller decides that — the desktop asks for it, the phone does not.
 */
@Composable
fun Modifier.magneticButton(
    /** How far the button may be pulled toward the pointer. */
    pull: Dp = 7.dp,
    /** How far the inner label may lean, in degrees. */
    lean: Float = 5f,
    enabled: Boolean = true,
): Modifier = composed {
    if (!enabled) return@composed this
    val density = LocalDensity.current
    val pullPx = with(density) { pull.toPx() }
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    var pointer by remember { mutableStateOf(Offset.Zero) }
    var size by remember { mutableStateOf(IntSize.Zero) }
    val target = remember(hovered, size, pointer) {
        if (!hovered || size.width == 0 || size.height == 0) {
            Offset.Zero
        } else {
            // How far the pointer is from the middle, in -1..1 on each axis.
            Offset(
                x = ((pointer.x - size.width / 2f) / (size.width / 2f)).coerceIn(-1f, 1f),
                y = ((pointer.y - size.height / 2f) / (size.height / 2f)).coerceIn(-1f, 1f),
            )
        }
    }
    val targetX by androidx.compose.animation.core.animateFloatAsState(
        targetValue = target.x,
        animationSpec = Motion.snappy,
        label = "magnetic-x",
    )
    val targetY by androidx.compose.animation.core.animateFloatAsState(
        targetValue = target.y,
        animationSpec = Motion.snappy,
        label = "magnetic-y",
    )
    this
        .pointerInput(Unit) {
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val change = event.changes.firstOrNull() ?: continue
                    if (change.pressed) pointer = change.position
                }
            }
        }
        .onSizeChanged { size = it }
        .graphicsLayer {
            translationX = targetX * pullPx
            translationY = targetY * pullPx * 0.6f
            // The button leans into the pull; the label inside it leans a
            // little further, which is the whole of the parallax.
            rotationZ = targetX * lean
            cameraDistance = 12f * density.density
        }
}

/**
 * The lean of a thing that is being dragged, driven by how fast it is moving.
 *
 * A slider's handle that hangs straight down while it is being thrown looks
 * like it is being dragged rather than moved. This leans it into the motion
 * and lets a spring carry it back when the drag ends.
 *
 * @param velocity the drag's speed, in pixels per second.
 * @param max the most it may lean, in degrees.
 */
@Composable
fun Modifier.velocityLean(
    velocity: () -> Float,
    max: Float = 9f,
): Modifier = composed {
    val lean = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        while (true) {
            val target = (velocity() / 2200f).coerceIn(-1f, 1f) * max
            lean.animateTo(target, if (abs(target) < 0.01f) Motion.bouncy else Motion.snappy)
            // Nothing to chase while the drag is still: a frame's wait, so
            // this does not spin.
            if (abs(lean.value - target) < 0.01f) delay(16)
        }
    }
    graphicsLayer {
        rotationZ = lean.value
        // A little along the drag as well: the handle is pushed, not only turned.
        translationX = lean.value * 1.6f
    }
}

/**
 * A spring that hands its velocity to whoever asked for it.
 *
 * The switch's knob needs the speed of its own travel, and a plain
 * `animateFloatAsState` throws that away. This keeps it: the value is the
 * travel, and [Travel.velocity] is what it is doing right now.
 */
@Composable
fun rememberTravel(
    target: Float,
    spec: FiniteAnimationSpec<Float> = Motion.knob,
): Travel {
    val animatable = remember { Animatable(target) }
    LaunchedEffect(target) {
        if (animatable.value != target) animatable.animateTo(target, spec)
    }
    @Suppress("UNCHECKED_CAST")
    return Travel(animatable as Animatable<Float, AnimationVector1D>)
}

/** A value and the speed it is moving at. */
class Travel internal constructor(private val animatable: Animatable<Float, AnimationVector1D>) {
    /** Where it is, 0 to 1 of its own travel. */
    val value: Float get() = animatable.value

    /** How fast it is moving, in units of the value per second. */
    val velocity: Float get() = animatable.velocity
}
