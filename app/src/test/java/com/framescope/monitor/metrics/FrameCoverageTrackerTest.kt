package com.framescope.monitor.metrics

import com.framescope.monitor.daemon.DaemonFrame
import org.junit.Assert.*
import org.junit.Test

class FrameCoverageTrackerTest {
    private fun batch(end: Long, intervals: List<Long>, epoch: Long = 1) = DaemonFrame(
        timestampMs = 1L, foregroundPackage = "game", layer = "surface", producerId = "daemon",
        epoch = epoch, presentationEndNs = end, frameIntervalsNs = intervals
    )

    @Test fun clipsRecordingBoundariesAndMarksRawTruncation() {
        val tracker = FrameCoverageTracker(1)
        tracker.append(batch(130, listOf(10, 10, 10)), 105, 130)
        tracker.append(batch(140, listOf(10)), 105, 135)
        val coverage = tracker.snapshot(25)
        assertEquals(20L, coverage.coveredNs)
        assertTrue(coverage.rawTruncated)
        assertEquals(listOf(10L), tracker.intervals)
        assertNull(coverage.frameLow1Fps)
    }

    @Test fun computesLowFromSlowestIntervalsOnlyWithEligibleCoverage() {
        val tracker = FrameCoverageTracker()
        val intervals = List(99) { 10_000_000L } + 50_000_000L
        tracker.append(batch(1_040_000_001L, intervals), 1L, 1_040_000_001L)
        assertEquals(20f, tracker.snapshot(1_040_000_000L).frameLow1Fps!!, 0.01f)
        tracker.noteLoss(1, 0)
        assertNull(tracker.snapshot(1_040_000_000L).frameLow1Fps)
    }

    @Test fun unknownCutoffSuppressesFrameLowEvenWithFullObservedDuration() {
        val tracker = FrameCoverageTracker()
        tracker.append(batch(1001, List(100) { 10L }), 1, 1001)
        val coverage = tracker.snapshot(1000, cutoffConfirmed = false)
        assertEquals(false, coverage.cutoffConfirmed)
        assertEquals(1000L, coverage.coveredNs)
        assertNull(coverage.frameLow1Fps)
    }

    @Test fun overlappingEpochsDoNotInflateCoveredTime() {
        val tracker = FrameCoverageTracker()
        tracker.append(batch(101, List(10) { 10L }), 1, 161)
        tracker.append(batch(161, List(12) { 10L }, epoch = 2), 1, 161)
        val coverage = tracker.snapshot(160)
        assertEquals(160L, coverage.coveredNs)
        assertEquals(16, tracker.intervals.size)
        assertEquals(1, coverage.discontinuities)
    }

    @Test fun mixedEpochsAreIneligible() {
        val tracker = FrameCoverageTracker()
        tracker.append(batch(501, List(50) { 10L }), 1, 1001)
        tracker.append(batch(1001, List(50) { 10L }, epoch = 2), 1, 1001)
        val coverage = tracker.snapshot(1000)
        assertEquals(1, coverage.discontinuities)
        assertNull(coverage.frameLow1Fps)
    }
}
