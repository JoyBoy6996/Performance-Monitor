package com.framescope.monitor.overlay

import com.framescope.monitor.core.FpsState
import com.framescope.monitor.core.isFpsAppIdle
import com.framescope.monitor.core.isFpsReadingIdle
import kotlin.math.roundToInt

/**
 * The rate of the panel, as the pill shows it.
 *
 * The panel of an LTPO screen can do 144 frames a second while it runs at
 * 120, and the number next to the frame rate has to be the one the screen
 * can do - a reading of 120 next to a label of 120/144 looks like a fault.
 */
internal fun panelRateLabel(maxHz: Float?, nowHz: Float?): String {
    val max = maxHz?.takeIf { it > 0f } ?: return nowHz?.let { "${it.roundToInt()} Hz" } ?: ""
    val now = nowHz?.takeIf { it > 0f }
    return if (now != null && now < max - 0.5f) {
        "${now.roundToInt()}/${max.roundToInt()} Hz"
    } else {
        "${max.roundToInt()} Hz"
    }
}

/**
 * The text of the frame time on the pill.
 *
 * The pill shows the reading and nothing else. The age of a reading - "old",
 * "4382 ms old" - was written into the middle of a run and told the reader
 * about the measurement instead of about the game. It is never shown: the
 * number is the reading, and how long ago it was taken is a detail of the
 * report, where it belongs.
 */
internal fun pillFrameTimeText(frameTimeMs: Float, valid: Boolean): String {
    if (!valid) return "-- ms"
    return "%.1f ms".format(frameTimeMs)
}

/**
 * Whether the pill must show its idle value instead of a number.
 *
 * The pill follows the monitor, not a cache. An invalid state, `warming_up`, no
 * provider (`NONE`) or a sample older than the shared freshness window all clear
 * it in the same tick. A real fallback reading with its own source label stays.
 */
internal fun fpsShouldBeIdle(state: FpsState): Boolean = isFpsReadingIdle(state)

/**
 * The frame rate on the pill.
 *
 * Three answers, and they must not look the same:
 *
 * - a number, when the app is drawing;
 * - `0`, when the app in front is known and has simply stopped drawing. A
 *   screen that does not move presents no frames, and that is a real zero,
 *   not a missing measurement;
 * - `--`, when there is nothing to measure at all: no shell, no app in front,
 *   a provider that cannot work on this device.
 */
internal fun pillFpsText(state: FpsState): String = when {
    isFpsAppIdle(state) -> "0"
    fpsShouldBeIdle(state) -> "--"
    else -> "%.1f".format(state.fps)
}
