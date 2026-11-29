package com.framescope.monitor.metrics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The session summary must not contradict itself.
 *
 * A stalled shell poll used to reach 1% LOW while MIN and the frame-time chart
 * refused it, producing "1% LOW 20" beside "MIN 90" and "MAX 11 ms".
 */
class SessionMathConsistencyTest {

    @Test
    fun `a stalled poll cannot make one percent low contradict min and frame time`() {
        val base = 1_700_000_000_000L
        val samples = mutableListOf<SessionSample>()
        repeat(120) { index ->
            val fps = if (index == 40) 90f else 120f
            samples += reading(base + index * 1_000L, fps)
        }
        // The poll that follows a six-second stall is a missing reading, not a
        // 20 fps second of the game.
        samples += reading(base + 126_000L, 20f)

        val active = activeSessionSamples(samples)
        val values = active.map { it.fps }
        val min = values.minOrNull()!!
        val max = values.maxOrNull()!!
        val avg = values.average().toFloat()
        val low1 = lowPercentOf(values, 1)!!
        val low5 = lowPercentOf(values, 5)!!
        val maxFrameTime = active.maxOf { it.frameTimeMs }

        assertEquals(120, active.size)
        assertEquals(90f, min, 0.01f)
        assertEquals(120f, max, 0.01f)
        assertTrue(avg in min..max)
        assertTrue(low1 >= min)
        assertTrue(low5 >= low1)
        assertTrue(low1 >= 1000f / maxFrameTime)
        assertTrue(low1 <= max)
    }

    @Test
    fun `the low share of a flat run is the run itself`() {
        val values = List(100) { 120f }
        assertEquals(120f, lowPercentOf(values, 1)!!, 0.01f)
        assertEquals(120f, lowPercentOf(values, 5)!!, 0.01f)
    }

    private fun reading(at: Long, fps: Float) = SessionSample(
        sessionId = "s",
        timestamp = at,
        fps = fps,
        frameTimeMs = 1_000f / fps,
        cpuPercent = 50f,
        gpuFreqMHz = 700,
        thermalMaxC = 40f,
        batteryLevel = 90,
        ramPercent = 60
    )
}
