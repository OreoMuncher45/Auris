package com.music.bitchord.ui.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.withFrameNanos
import com.music.bitchord.playback.AutoMixVisualPhase
import com.music.bitchord.playback.AutoMixVisualState
import kotlinx.coroutines.flow.collectLatest
import kotlin.math.abs

/**
 * A display-frame clock for the AutoMix reveal. The controller publishes the audio
 * position every 20-30ms; read alone, that moved the mask in ~33 steps a second on a
 * 120Hz screen, which looked like a low-fps transition however fast frames rendered.
 * Readers of [progress] in a draw or layer scope are invalidated on every frame while
 * a reveal window is running, and see the sample carried forward to that frame. Main only.
 */
internal object AutoMixRevealClock {
    private val frame = mutableLongStateOf(0L)
    private var shownGeneration = Long.MIN_VALUE
    private var shown = 0f

    /** [sampled] is the caller's own reading of the same generation's progress. */
    fun progress(state: AutoMixVisualState?, sampled: Float): Float {
        val now = frame.longValue // Observed for per-frame invalidation.
        // No frame clock yet (or ever, off-device): the sample alone, as before.
        if (now == 0L || state == null || !state.mixActive || state.artworkWindow == null) return sampled
        val at = maxOf(sampled, state.artworkProgressAt(now))
        if (state.generation != shownGeneration) {
            shownGeneration = state.generation
            shown = 0f
        }
        // A sample can land a hair behind the previous frame's extrapolation; never step back.
        shown = maxOf(shown, at)
        return shown
    }

    fun revealing(state: AutoMixVisualState?): Boolean =
        state != null && state.phase == AutoMixVisualPhase.MIXING && state.artworkWindow != null &&
            state.artworkProgress < 1f

    /** [revealing], and the surface's gate lets this mix's artwork be drawn: opted-out artwork needs no frames. */
    fun revealing(state: AutoMixVisualState?, gate: AutoMixArtworkGate): Boolean =
        state != null && gate.allows(state.generation) && revealing(state)

    /**
     * Frames for one sample, until it is [IDLE_NANOS] old. While playing, the
     * next sample arrives long before that and starts the clock again; paused
     * mid-reveal, none does, and the frames stop rather than redraw a frozen
     * mask for the whole pause.
     */
    suspend fun tick(sampledAtNanos: Long) {
        while (true) {
            val now = withFrameNanos { frameNanos ->
                // Samples are stamped on System.nanoTime; a frame time on another base is not comparable.
                sameClock(frameNanos, System.nanoTime()).also { frame.longValue = it }
            }
            if (stale(sampledAtNanos, now)) return
        }
    }

    /** [frameNanos] when it is on the [System.nanoTime] base of [systemNanos], else [systemNanos]. */
    fun sameClock(frameNanos: Long, systemNanos: Long): Long =
        if (abs(systemNanos - frameNanos) < SAME_CLOCK_NANOS) frameNanos else systemNanos

    /** Whether a sample taken at [sampledAtNanos] is too old to keep the clock running at [nowNanos]. */
    fun stale(sampledAtNanos: Long, nowNanos: Long): Boolean =
        sampledAtNanos != 0L && nowNanos - sampledAtNanos > IDLE_NANOS

    /** Twice the extrapolation cap: past this, the mask cannot move until a new sample. */
    private const val IDLE_NANOS = 250_000_000L

    /** The same threshold as SAME_CLOCK_NANOS in PlayerLyrics.kt: a frame time this close to nanoTime is on its clock. */
    private const val SAME_CLOCK_NANOS = 250_000_000L
}

/** Run the reveal's frame clock while a window is open. No recomposition per sample. */
@Composable
internal fun AutoMixRevealClockEffect(gate: AutoMixArtworkGate) {
    val feed = PlayerPlatform.host.autoMixVisualState ?: return
    // Keyed by the gate: a surface that opts out stops its frames, and one that
    // opts in mid-reveal starts them; the other surface's own effect is untouched.
    LaunchedEffect(feed, gate) {
        // Every sample, not every change of "revealing": a sample restarts the
        // clock, and its absence (a pause) lets it stop.
        feed.collectLatest { state ->
            if (state != null && AutoMixRevealClock.revealing(state, gate))AutoMixRevealClock.tick(state.sampledAtNanos)
        }
    }
}
