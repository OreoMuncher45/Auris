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
 * What a USB output does when writing the listener's level to the DAC's
 * Feature Unit fails: it keeps the hardware path and tries the level again,
 * spaced [RETRY_MS] apart so a DAC refusing writes doesn't put two control
 * transfers in front of every chunk the writer sends.
 *
 * It does not switch to software gain mid-stream. PCM already copied into
 * the queue, and the URBs already submitted, were scaled for the hardware
 * path (gain 1); putting the DAC back to its base level under them would
 * play them above the listener's level until newly scaled PCM arrived. And
 * a software gain kept over the DAC's last accepted level would leave a
 * faded level (the sleep fade rides on it) in place after a restore.
 */
internal object DacLevelFallback {
    const val RETRY_MS = 1_000L

    /**
     * Refusals in a row after which no more level writes are sent this
     * session; see [DacLevelState.gaveUp].
     */
    const val MAX_REFUSALS = 3

    /**
     * The gain the writer applies to every chunk it sends while a refused
     * level is pending: the DAC is still at [dacAtDb] (its last accepted
     * level, or its own read level), and the listener asked for [targetDb].
     * Below 1 only when the DAC is louder than asked; a refused raise leaves
     * the output quieter than asked, which needs nothing. Applied as each
     * chunk is sent, so it covers the PCM already queued at gain 1 as well.
     */
    fun pendingAttenuation(targetDb: Double, dacAtDb: Double?): Float {
        if (dacAtDb == null || !targetDb.isFinite() || !dacAtDb.isFinite() || targetDb >= dacAtDb) return 1f
        return Math.pow(10.0, (targetDb - dacAtDb) / 20.0).toFloat().coerceIn(0f, 1f)
    }

    /**
     * What the samples carry of a level the DAC can't reach: [desiredDb] (the
     * listener's target with the sleep fade added) below the DAC's floor
     * [floorDb] is clamped there, and the rest of the way down goes on the
     * samples, so a fade step is the same amount quieter at the floor as above
     * it. 1 when the DAC reaches it.
     */
    fun floorGain(desiredDb: Double, floorDb: Double): Float {
        if (!desiredDb.isFinite() || !floorDb.isFinite() || desiredDb >= floorDb) {
            return if (desiredDb == Double.NEGATIVE_INFINITY) 0f else 1f
        }
        return Math.pow(10.0, (desiredDb - floorDb) / 20.0).toFloat().coerceIn(0f, 1f)
    }

    /**
     * The DAC's base level after reading it back as [currentDb]. The reading is
     * compared with what the DAC should be at as far as the app knows: its last
     * accepted write, or with nothing written, the last level read as its own
     * ([reference]: where it refused a write, or where a knob turn left it). A
     * difference beyond [epsilonDb] is the listener's knob, and is the new base
     * and the new reference, so every later turn is caught too.
     */
    fun baseAfterReadback(
        base: Double?,
        written: Double?,
        reference: Double?,
        currentDb: Double,
        epsilonDb: Double,
    ): BaseReading {
        val expected = written ?: reference
        if (expected != null && kotlin.math.abs(currentDb - expected) > epsilonDb) {
            return BaseReading(base = currentDb, written = null, reference = currentDb, knobMoved = true)
        }
        return BaseReading(base = base ?: currentDb, written = written, reference = reference, knobMoved = false)
    }

    /** See [baseAfterReadback]. */
    data class BaseReading(val base: Double, val written: Double?, val reference: Double?, val knobMoved: Boolean)

    /** When to write the level again after a write the DAC refused at [nowMs]. */
    fun retryAt(nowMs: Long): Long = nowMs + RETRY_MS

    /**
     * Whether the pending level may be written at [nowMs]: once the retry
     * spacing is over, or straight away when the listener has asked for a
     * different level since the refusal ([levelChanged]). The spacing only
     * keeps a refused level from being re-sent on every chunk; a new one is
     * tried at once, so a further decrease (and its attenuation, if refused
     * too) never waits behind the old one's deadline.
     */
    fun mayRetry(retryAtMs: Long, nowMs: Long, levelChanged: Boolean = false): Boolean =
        levelChanged || nowMs >= retryAtMs
}
