package com.framescope.monitor.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * An invalid tick must not carry a number from the tick before it.
 *
 * The old state kept 120 FPS and its cap while the source had already gone to
 * "no source", which produced "Stable" beside a 2277 ms old sample.
 */
class ClearedFpsStateTest {

    @Test
    fun `a no signal tick drops every numeric reading`() {
        val previous = FpsState(
            fps = 120f,
            frameTimeMs = 8.3f,
            history = listOf(118f, 120f),
            totalFrames = 240,
            jankFrames = 4,
            source = "SurfaceFlinger frame times",
            surface = "game layer",
            valid = true,
            availability = MetricAvailability.AVAILABLE,
            measuredAtElapsedNanos = 1_000L,
            sampleAgeMs = 80L,
            measurementWindowMs = 550L,
            sourceKind = FpsSourceKind.SURFACE_FLAINGER_LATENCY,
            low1PercentFps = 120f,
            low5PercentFps = 120f,
            appPackage = "com.example.game",
            detectedCapFps = 120,
            capCause = "measured"
        )

        val cleared = clearedFpsState(
            previous = previous,
            source = "no source",
            kind = FpsSourceKind.NONE,
            reason = "No frame source could be attributed to com.example.game",
            availability = MetricAvailability.UNSUPPORTED,
            nowElapsedNanos = 5_000L
        )

        assertEquals(0f, cleared.fps)
        assertEquals(0f, cleared.frameTimeMs)
        assertFalse(cleared.valid)
        assertEquals("no source", cleared.source)
        assertEquals(FpsSourceKind.NONE, cleared.sourceKind)
        assertEquals(MetricAvailability.UNSUPPORTED, cleared.availability)
        assertEquals(0L, cleared.sampleAgeMs)
        assertNull(cleared.surface)
        assertNull(cleared.low1PercentFps)
        assertNull(cleared.low5PercentFps)
        assertNull(cleared.appPackage)
        assertNull(cleared.detectedCapFps)
        assertNull(cleared.capCause)
        // The chart keeps its shape; only the live reading is cleared.
        assertEquals(previous.history, cleared.history)
    }
}
