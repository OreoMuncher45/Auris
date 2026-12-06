/*
 * Copyright (C) 2026 LastWave Authors (https://github.com/Clash-Projects/LastWave-Native)
 *
 * SPDX-License-Identifier: GPL-3.0-only
 *
 * This file is part of LastWave.
 *
 * LastWave is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, version 3 of the License.
 *
 * LastWave is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with LastWave. If not, see <https://www.gnu.org/licenses/>.
 */
// Derived from LastWave-Native's ExclusiveUsbOutput (ported and modified for Auris/BitChord).

package com.music.bitchord.playback.usb

/**
 * A USB output's hardware-level writes and what the writer does while one is
 * refused, apart from the USB plumbing so the path can be driven in a test:
 * [setDb] is the Feature Unit write, [nowMs] the clock.
 *
 * A refused write keeps the hardware path ([DacLevelFallback]): the level
 * stays pending and is written again once [mayWrite] says so, straight away
 * for a level the listener changed since the refusal. Meanwhile, if the DAC
 * is still louder than asked, [attenuate] scales every chunk the writer sends
 * by the difference, queued ones included.
 */
internal class DacLevelState(
    private val setDb: (Double) -> Boolean,
    private val nowMs: () -> Long,
) {
    /** The gain the writer applies to each chunk while a lower level is refused; 1 otherwise. */
    @Volatile var pendingAttenuation = 1f
        private set

    @Volatile private var retryAtMs = 0L

    /**
     * The rest of the sleep fade the DAC's floor couldn't take, applied on top
     * of [pendingAttenuation]: see [DacLevelFallback.floorGain]. Set by the
     * output with each level it works out; 1 off the hardware path.
     */
    @Volatile var floorGain = 1f

    /** What the writer scales each chunk by as it sends it. */
    val sendGain: Float get() = pendingAttenuation * floorGain

    /**
     * What the DAC last refused: the listener level and sleep fade it was
     * asked for, and the target that came to. A different request is written
     * at once; see [mayWrite] and [mayWriteTarget].
     */
    @Volatile private var refusedLevel = Float.NaN
    @Volatile private var refusedFade = Float.NaN
    @Volatile private var refusedTargetDb = Double.NaN

    /** Refusals in a row since the DAC last took a write. */
    @Volatile private var refusals = 0

    /**
     * Whether the DAC has refused [DacLevelFallback.MAX_REFUSALS] writes in a
     * row. Each refused write can hold the writer for both channels' control
     * timeouts, longer than the URB ring lasts, so from here no more are sent:
     * the level is held on the samples instead ([holdAt]), which covers PCM
     * already queued because the writer scales each chunk as it sends it.
     * Cleared for the next session by [reset].
     */
    val gaveUp: Boolean get() = refusals >= DacLevelFallback.MAX_REFUSALS

    /**
     * Writes [targetDb] for listener [level]. True when the DAC took it; false
     * when refused, leaving the level pending and the attenuation set from the
     * DAC's present level [dacAtDb].
     */
    fun write(level: Float, targetDb: Double, dacAtDb: Double?, fade: Float = 1f): Boolean {
        if (setDb(targetDb)) {
            refusals = 0
            settled()
            return true
        }
        refusals++
        pendingAttenuation = DacLevelFallback.pendingAttenuation(targetDb, dacAtDb)
        refusedLevel = level
        refusedFade = fade
        refusedTargetDb = targetDb
        retryAtMs = DacLevelFallback.retryAt(nowMs())
        return false
    }

    /**
     * Whether a pending write for listener [level] and sleep [fade] may go now:
     * the writer's cheap check before it reads the DAC. Each is compared on its
     * own, so two requests whose product happens to match are still two.
     */
    fun mayWrite(level: Float, fade: Float = 1f): Boolean =
        DacLevelFallback.mayRetry(retryAtMs, nowMs(), levelChanged = level != refusedLevel || fade != refusedFade)

    /** Whether [targetDb] may be written now: the retry spacing is over, or it isn't the target refused. */
    fun mayWriteTarget(targetDb: Double): Boolean =
        DacLevelFallback.mayRetry(
            retryAtMs,
            nowMs(),
            levelChanged = refusedTargetDb.isNaN() || kotlin.math.abs(targetDb - refusedTargetDb) > 0.05,
        )

    /**
     * After [gaveUp]: no write is sent; the writer keeps the output at
     * [targetDb] by attenuating each chunk against the DAC's own level [dacAtDb].
     * A raise the DAC never took leaves the output quieter than asked.
     */
    fun holdAt(targetDb: Double, dacAtDb: Double?) {
        pendingAttenuation = DacLevelFallback.pendingAttenuation(targetDb, dacAtDb)
    }

    /** A new session: whatever the last DAC refused, this one is asked afresh. */
    fun reset() {
        refusals = 0
        floorGain = 1f
        retryAtMs = 0L
        settled()
    }

    /** Nothing pending any more: written, already there, or off the hardware path. */
    fun settled() {
        pendingAttenuation = 1f
        refusedLevel = Float.NaN
        refusedFade = Float.NaN
        refusedTargetDb = Double.NaN
    }

    /** Scales one float chunk the writer is about to send; a no-op unless a lower level is refused. */
    fun attenuate(samples: FloatArray, count: Int) {
        val gain = sendGain
        if (gain < 1f - 1e-6f) ExclusivePcmGain.apply(samples, gain, count)
    }
}
