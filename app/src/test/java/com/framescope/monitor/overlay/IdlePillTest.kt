package com.framescope.monitor.overlay

import com.framescope.monitor.core.FpsSourceKind
import com.framescope.monitor.core.FpsState
import com.framescope.monitor.core.MetricAvailability
import com.framescope.monitor.core.fpsIdleState
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The frame rate on the overlay pill.
 *
 * Three answers, and they must not look the same: a number while the app is
 * drawing, a real zero while the app is on the screen but not drawing, and a
 * dash when there is nothing to measure at all.
 */
class IdlePillTest {

    private fun state(
        fps: Float = 0f,
        frameTimeMs: Float = 0f,
        valid: Boolean = false,
        availability: MetricAvailability,
        kind: FpsSourceKind = FpsSourceKind.GFXINFO
    ) = FpsState(
        fps = fps,
        frameTimeMs = frameTimeMs,
        source = "gfxinfo",
        valid = valid,
        availability = availability,
        sourceKind = kind
    )

    @Test
    fun `an app that stopped drawing reads zero and not a dash`() {
        val idle = state(availability = MetricAvailability.IDLE)

        assertEquals("0", pillFpsText(idle))
    }

    @Test
    fun `a missing measurement still reads as a dash`() {
        val noShell = state(
            availability = MetricAvailability.SHIZUKU_REQUIRED,
            kind = FpsSourceKind.NONE
        )
        assertEquals("--", pillFpsText(noShell))

        val warming = state(availability = MetricAvailability.WARMING_UP)
        assertEquals("--", pillFpsText(warming))

        val unsupported = state(
            availability = MetricAvailability.UNSUPPORTED,
            kind = FpsSourceKind.NONE
        )
        assertEquals("--", pillFpsText(unsupported))
    }

    @Test
    fun `a live reading keeps its number`() {
        val live = state(
            fps = 138.6f,
            frameTimeMs = 7.2f,
            valid = true,
            availability = MetricAvailability.AVAILABLE
        )

        assertEquals("138.6", pillFpsText(live))
    }

    @Test
    fun `an app that was measured before and stopped is idle`() {
        assertEquals(
            MetricAvailability.IDLE,
            fpsIdleState(hasReadingForApp = true)
        )
    }

    @Test
    fun `an app that was never measured is still warming up`() {
        assertEquals(
            MetricAvailability.WARMING_UP,
            fpsIdleState(hasReadingForApp = false)
        )
    }
}
