package com.framescope.monitor.overlay

import com.framescope.monitor.core.FPS_SAMPLE_STALE_MS
import com.framescope.monitor.core.FpsSourceKind
import com.framescope.monitor.core.FpsState
import com.framescope.monitor.core.MetricAvailability
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The frame time on the pill, and the rule that clears it.
 *
 * The age of a reading is never written on the pill. A state that cannot be
 * trusted is shown as idle instead of holding the last number.
 */
class PillTextTest {

    @Test
    fun `the frame time is shown`() {
        assertEquals("8.4 ms", pillFrameTimeText(8.4f, true))
    }

    @Test
    fun `an old reading shows its number and nothing else`() {
        assertEquals("22.4 ms", pillFrameTimeText(22.4f, true))
    }

    @Test
    fun `a missing reading shows the idle marker`() {
        assertEquals("-- ms", pillFrameTimeText(0f, false))
    }

    @Test
    fun `a real reading stays on the pill`() {
        assertFalse(fpsShouldBeIdle(reading()))
    }

    @Test
    fun `a real fallback reading keeps its source`() {
        val fallback = reading(
            sourceKind = FpsSourceKind.TIMESTATS,
            source = "the frames the display presented",
            sampleAgeMs = 100L
        )
        assertFalse(fpsShouldBeIdle(fallback))
    }

    @Test
    fun `no signal clears the pill`() {
        assertTrue(fpsShouldBeIdle(reading(valid = false, availability = MetricAvailability.UNSUPPORTED)))
    }

    @Test
    fun `a warming up source clears the pill`() {
        assertTrue(fpsShouldBeIdle(reading(availability = MetricAvailability.WARMING_UP)))
    }

    @Test
    fun `an absent source clears the pill`() {
        assertTrue(fpsShouldBeIdle(reading(sourceKind = FpsSourceKind.NONE)))
    }

    @Test
    fun `a stale sample clears the pill`() {
        assertTrue(fpsShouldBeIdle(reading(sampleAgeMs = FPS_SAMPLE_STALE_MS + 1L)))
    }

    private fun reading(
        valid: Boolean = true,
        source: String = "SurfaceFlinger frame times",
        sourceKind: FpsSourceKind = FpsSourceKind.SURFACE_FLAINGER_LATENCY,
        availability: MetricAvailability = MetricAvailability.AVAILABLE,
        sampleAgeMs: Long = 80L
    ): FpsState = FpsState(
        fps = 120f,
        frameTimeMs = 8.3f,
        source = source,
        valid = valid,
        availability = availability,
        sampleAgeMs = sampleAgeMs,
        sourceKind = sourceKind
    )
}
