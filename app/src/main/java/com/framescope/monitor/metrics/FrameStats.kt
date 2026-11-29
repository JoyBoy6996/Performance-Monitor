package com.framescope.monitor.metrics

/** The numbers a frame-delta series produces. */
data class FrameStats(
    val fps: Float,
    val frameTimeMs: Float,
    val jank: Int
)

/** A gap longer than a quarter second is a stalled poll, not one slow frame. */
const val MAX_FRAME_INTERVAL_NS = 250_000_000L

/**
 * The intervals that can describe presented frames.
 *
 * Sentinel timestamps and the long gaps left by a stalled shell poll used to
 * reach the percentiles. They are not slow frames: they are missing frames, and
 * letting them into the low percentage is what made 1% LOW read 20 on a run
 * whose slowest real second was 90.
 */
fun sanitizeFrameIntervals(deltas: List<Long>): List<Long> =
    deltas.filter { it > 0L && it < Long.MAX_VALUE && it <= MAX_FRAME_INTERVAL_NS }

/**
 * Turns the intervals between presented frames into a frame rate.
 * Returns null when the series cannot be a frame rate (idle gaps, impossible
 * intervals, too little data).
 */
fun computeFrameStats(deltas: List<Long>): FrameStats? {
    val usable = sanitizeFrameIntervals(deltas)
    if (usable.size < 2) return null

    val sorted = usable.sorted()
    val median = sorted[sorted.size / 2]

    // Reject idle gaps (> 1s) and impossibly fast frames (< 1ms = > 1000 fps)
    if (median < 1_000_000L || median > 1_000_000_000L) return null

    val totalNs = usable.sum()
    if (totalNs <= 0L) return null

    val avgDeltaNs = totalNs.toDouble() / usable.size
    val frameTimeMs = (avgDeltaNs / 1_000_000.0).toFloat()
    if (frameTimeMs <= 0f) return null

    val fps = 1000f / frameTimeMs
    if (fps < 1f || fps > 500f) return null

    // Jank rule: interval exceeds 1.5x the median interval of the series
    val jankThreshold = (median * 1.5).toLong()
    val jank = usable.count { it > jankThreshold }

    return FrameStats(
        fps = fps,
        frameTimeMs = frameTimeMs,
        jank = jank
    )
}

/**
 * True when a frame rate can belong to this screen.
 *
 * A screen presents at most as many frames as it refreshes, so a number above
 * that is a counter that was read wrong and not a frame rate. A 144 Hz screen
 * cannot show 298 frames per second.
 */
fun isPlausibleFps(fps: Float, refreshRateHz: Float?): Boolean {
    if (fps <= 0f) return false
    val ceiling = (refreshRateHz?.takeIf { it > 0f } ?: 240f) * 1.05f
    return fps <= ceiling
}
