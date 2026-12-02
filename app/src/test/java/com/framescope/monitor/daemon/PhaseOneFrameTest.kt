package com.framescope.monitor.daemon

import org.junit.Assert.*
import org.junit.Test

class PhaseOneFrameTest {
    private fun frame(seq: Long, id: String = "daemon") =
        DaemonFrame(timestampMs = 1L, producerId = id, sequence = seq, frameIntervalsNs = listOf(10L))

    @Test fun queueReportsEvictionsAndSequenceLossAndRejectsDuplicates() {
        val queue = RecordingFrameQueue(2)
        queue.begin()
        assertTrue(queue.accept(frame(1)))
        assertFalse(queue.accept(frame(1)))
        assertTrue(queue.accept(frame(3)))
        assertTrue(queue.accept(frame(4)))
        val result = queue.drain(final = true)
        assertEquals(listOf(3L, 4L), result.frames.map { it.sequence })
        assertEquals(2L, result.missing)
        queue.accept(frame(5))
        assertTrue(queue.drain().frames.isEmpty())
    }

    @Test fun reconnectAndRestartDoNotBridgeOrRejectNewProducer() {
        val queue = RecordingFrameQueue()
        queue.begin()
        queue.accept(frame(7))
        queue.disconnected()
        assertFalse(queue.accept(frame(7)))
        assertTrue(queue.accept(frame(1, "replacement")))
        assertEquals(2, queue.drain().discontinuities)
    }

    @Test fun legacyReadingsCanDisplayButCannotProvideRecordingCoverage() {
        val queue = RecordingFrameQueue()
        queue.begin()
        assertTrue(queue.accept(frame(1).copy(producerId = null)))
        assertTrue(queue.drain().frames.isEmpty())
    }

    @Test fun continuityRequiresRetainedBaselineAndKeepsRealStalls() {
        assertNull(continuousPresentationIntervals(listOf(100L, 200L), 10L))
        assertNull(continuousPresentationIntervals(listOf(100L, 90L), 100L))
        assertNull(continuousPresentationIntervals(listOf(100L, Long.MAX_VALUE), 100L))
        assertEquals(listOf(700_000_000L), continuousPresentationIntervals(listOf(100L, 700_000_100L), 100L))
    }

    @Test fun presentationAgeIncludesCollectorDelayAndRejectsFuturePresentation() {
        val reading = frame(1).copy(presentationEndNs = 1_000_000L)
        assertEquals(500L, reading.measurementAgeMs(0L, 501_000_000L))
        assertEquals(Long.MAX_VALUE, reading.measurementAgeMs(0L, 0L))
    }
}
