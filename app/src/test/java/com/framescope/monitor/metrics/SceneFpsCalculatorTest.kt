package com.framescope.monitor.metrics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Scene's rule is simple: count real present timestamps over a short window,
 * deduplicate them, clamp to the panel, and report zero as soon as they go stale.
 * The overlay must follow that rule instead of holding an old number forever.
 */
class SceneFpsCalculatorTest {

    private fun presents(count: Int, periodNs: Long): List<Long> =
        (0 until count).map { (it + 1) * periodNs }

    @Test
    fun countsFramesFromTheirPresentSpan() {
        val calc = SceneFpsCalculator(windowMs = 500L, staleTimeoutMs = 350L)
        val result = calc.calculate(presents(31, 8_333_333L), 144f, 1_000L)

        assertTrue(result.isSceneActive)
        assertEquals(120, result.fps)
    }

    @Test
    fun aDuplicateTimestampIsCountedOnce() {
        val calc = SceneFpsCalculator(windowMs = 500L, staleTimeoutMs = 350L)
        val frames = presents(31, 8_333_333L)
        calc.calculate(frames, 144f, 1_000L)
        val result = calc.calculate(frames, 144f, 1_100L)

        assertEquals(120, result.fps)
    }

    @Test
    fun noFreshFramesDropsTheReading() {
        val calc = SceneFpsCalculator(windowMs = 500L, staleTimeoutMs = 350L)
        calc.calculate(presents(31, 8_333_333L), 144f, 1_000L)

        val stale = calc.calculate(emptyList(), 144f, 2_000L)

        assertFalse(stale.isSceneActive)
        assertEquals(0, stale.fps)
    }

    @Test
    fun aReadingIsNeverClampedAboveThePanel() {
        val calc = SceneFpsCalculator(windowMs = 500L, staleTimeoutMs = 350L)
        // A jittery 60 Hz dump must not turn into a 144 fps claim.
        val frames = presents(61, 16_666_666L) + listOf(1_020_000_000L)
        val result = calc.calculate(frames, 60f, 1_000L)

        assertTrue(result.fps <= 61)
    }

    @Test
    fun aFullRateReadingNeedsThePanelCeilingNotTheIdleRate() {
        val frames = presents(145, 6_944_444L)
        val fullPanel = SceneFpsCalculator().calculate(frames, 144f, 1_000L)
        val idleMode = SceneFpsCalculator().calculate(frames, 120f, 1_000L)

        // The same 144 fps draw is kept only when the ceiling is the panel's
        // fastest mode. An idle 120 dump used to cut it down before it was shown.
        assertEquals(144, fullPanel.fps)
        assertEquals(121, idleMode.fps)
    }

    @Test
    fun reversedPresentTimestampsStillGiveTheSameFrameRate() {
        val calc = SceneFpsCalculator(windowMs = 500L, staleTimeoutMs = 350L)
        val frames = presents(31, 8_333_333L)

        val result = calc.calculate(frames.reversed(), 144f, 1_000L)

        assertTrue(result.isSceneActive)
        assertEquals(120, result.fps)
        assertEquals(8.3f, result.avgFrameTimeMs, 0.2f)
        assertEquals(0, result.jankFrames)
    }

    @Test
    fun aLateTimestampIsInsertedBeforeTheNewerFrames() {
        val calc = SceneFpsCalculator(windowMs = 500L, staleTimeoutMs = 350L)
        val period = 8_333_333L
        calc.calculate(listOf(period * 3, period * 4, period * 5), 144f, 1_000L)

        val result = calc.calculate(listOf(period, period * 2), 144f, 1_100L)

        assertEquals(120, result.fps)
        assertEquals(8.3f, result.avgFrameTimeMs, 0.2f)
        assertEquals(0, result.jankFrames)
    }

    @Test
    fun everyCommonRefreshRateIsMeasuredFromRealPresents() {
        listOf(30, 45, 60, 90, 120, 144).forEach { rate ->
            val calc = SceneFpsCalculator(windowMs = 500L, staleTimeoutMs = 350L)
            val periodNs = 1_000_000_000L / rate
            val frames = (0..rate / 2).map { (it + 1) * periodNs }

            val result = calc.calculate(frames, rate.toFloat(), 1_000L)

            assertTrue("$rate fps was not active", result.isSceneActive)
            assertEquals("$rate fps was misread", rate, result.fps)
            assertEquals("$rate fps frame time is wrong", 1_000f / rate, result.avgFrameTimeMs, 0.5f)
            assertEquals("$rate fps must not invent jank", 0, result.jankFrames)
        }
    }
}
