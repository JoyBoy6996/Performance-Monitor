package com.framescope.monitor.metrics

import com.framescope.monitor.core.FrameCoverage
import com.framescope.monitor.daemon.DaemonFrame

/** Recording-only accumulator. SessionLogger serializes access. */
internal class FrameCoverageTracker(private val rawLimit: Int = 20_000) {
    val intervals = ArrayList<Long>()
    private var identity: List<Any?>? = null
    private var previousEnd = 0L
    private var coveredThrough = 0L
    private var coveredNs = 0L
    private var batches = 0L
    private var missing = 0L
    private var breaks = 0
    private var truncated = false

    fun noteLoss(count: Long, discontinuities: Int) {
        missing += count
        breaks += discontinuities
    }

    fun append(frame: DaemonFrame, startNs: Long, cutoffNs: Long) {
        val producer = frame.producerId ?: return
        val pkg = frame.foregroundPackage ?: return
        val layer = frame.layer ?: return
        if (frame.presentationEndNs <= startNs || frame.presentationEndNs > cutoffNs) return
        val deltas = frame.frameIntervalsNs
        var cursor = frame.presentationEndNs
        for (delta in deltas) {
            if (delta <= 0 || delta >= cursor) return
            cursor -= delta
        }
        val key = listOf(producer, pkg, layer, frame.epoch)
        if (identity != null && (identity != key || previousEnd != cursor)) breaks++
        identity = key
        previousEnd = frame.presentationEndNs
        batches++
        for (delta in deltas) {
            if (cursor >= maxOf(startNs, coveredThrough)) {
                coveredNs += delta
                coveredThrough = cursor + delta
                if (intervals.size < rawLimit) intervals.add(delta) else truncated = true
            }
            cursor += delta
        }
    }

    fun snapshot(recordingNs: Long, cutoffConfirmed: Boolean? = null): FrameCoverage {
        // Keep edge loss below 1% and require one continuous source and retained intervals.
        val eligible = cutoffConfirmed != false && missing == 0L && breaks == 0 && !truncated && recordingNs > 0 &&
            coveredNs <= recordingNs && coveredNs.toDouble() / recordingNs >= 0.99 && intervals.size >= 100
        val low = if (eligible) {
            val count = (intervals.size + 99) / 100
            (1_000_000_000.0 / intervals.sortedDescending().take(count).average()).toFloat()
        } else null
        return FrameCoverage(batches, missing, breaks, coveredNs, recordingNs, truncated, low, cutoffConfirmed)
    }
}
