package com.framescope.monitor.metrics

import com.framescope.monitor.core.FPS_SAMPLE_STALE_MS
import com.framescope.monitor.core.FpsState

/**
 * Short hysteresis for one app's last real reading.
 *
 * A missed shell poll is not a stopped game. While the same app stays in front,
 * the last reading is carried through a few failed polls. The hold ends when
 * both the poll limit and the freshness window are passed, or immediately when
 * the app changes. Every consumer sees the carried age, so a number can never
 * stay on screen past the window.
 */
internal class ReadingHold(
    private val maxFailedPolls: Int = 3,
    private val maxAgeMs: Long = FPS_SAMPLE_STALE_MS
) {
    private var reading: FpsState? = null
    private var packageName: String? = null
    private var publishedAtMs = 0L
    private var failedPolls = 0

    fun publish(state: FpsState, pkg: String?, nowMs: Long) {
        reading = state.takeIf { it.valid }
        packageName = pkg
        publishedAtMs = nowMs
        failedPolls = 0
    }

    fun clear() {
        reading = null
        packageName = null
        publishedAtMs = 0L
        failedPolls = 0
    }

    /** The reading to show on a failed poll, or null when it must be cleared. */
    fun onFailedPoll(pkg: String?, nowMs: Long, nowNanos: Long): FpsState? {
        val held = reading ?: return null
        val age = held.sampleAgeMs + (nowMs - publishedAtMs).coerceAtLeast(0L)
        if (packageName != pkg || (failedPolls >= maxFailedPolls && age > maxAgeMs)) {
            clear()
            return null
        }
        failedPolls++
        return held.copy(sampleAgeMs = age, measuredAtElapsedNanos = nowNanos)
    }
}
