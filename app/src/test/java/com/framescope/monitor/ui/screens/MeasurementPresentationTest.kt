package com.framescope.monitor.ui.screens

import com.framescope.monitor.core.*
import com.framescope.monitor.daemon.HelperConnection
import java.util.Locale
import org.junit.Assert.*
import org.junit.Test

class MeasurementPresentationTest {
    @Test fun availableEstimateHeldAndStaleRemainDistinct() {
        val presented = FpsState(fps = 59.5f, frameTimeMs = 16.8f, valid = true,
            sourceKind = FpsSourceKind.SURFACE_FLAINGER_LATENCY, availability = MetricAvailability.AVAILABLE)
        assertEquals("Presented FPS", presented.measurementLabel())
        assertEquals("Counter-estimated FPS", presented.copy(sourceKind = FpsSourceKind.TIMESTATS).measurementLabel())
        assertEquals("Last FPS reading", presented.copy(held = true).measurementLabel())
        assertEquals("FPS unavailable", FpsState().measurementLabel())
        assertNull(FpsState().liveNumber(0f, 1))
        val stale = presented.copy(sampleAgeMs = FPS_SAMPLE_STALE_MS + 1)
        assertEquals("Stale FPS", stale.measurementLabel())
        assertNull(stale.liveNumber(59.5f, 1))
    }

    @Test fun unavailableMeasurementsHaveNoZeroAndDecimalsUseDisplayLocale() {
        val previous = Locale.getDefault(Locale.Category.FORMAT)
        try {
            Locale.setDefault(Locale.Category.FORMAT, Locale.GERMANY)
            assertEquals("16,7", positiveMeasurementText(16.7f, 1))
            assertNull(positiveMeasurementText(0f, 1))
            assertNull(positiveMeasurementText(Float.NaN, 1))
        } finally {
            Locale.setDefault(Locale.Category.FORMAT, previous)
        }
    }

    @Test fun inactiveMonitoringAndAuthFailureHaveSeparateCopy() {
        val failed = HelperConnection.AUTHENTICATION_FAILED
        assertEquals("Monitoring idle · credentials saved", helperStatusLabel(true, false, true, true, failed))
        assertEquals("Monitoring disabled · credentials saved", helperStatusLabel(false, false, true, true, failed))
        assertEquals("Helper authentication failed", helperStatusLabel(true, true, true, true, failed))
        assertEquals("Legacy helper connected", helperStatusLabel(true, true, true, false, HelperConnection.CONNECTED))
        assertEquals("Verified helper connected", helperStatusLabel(true, true, true, true, HelperConnection.CONNECTED))
    }

    @Test fun comparisonKeepsProvenanceAndInterruptedRunRestrictions() {
        val legacy = SessionRecord(id = "legacy", appPackage = "game", appLabel = "Game", startedAt = 0,
            durationMs = 1000, avgFps = 60f, minFps = 55f, maxFps = 65f, low1Percent = 55f,
            low5Percent = 56f, smoothness = null, totalFrames = 60, jankFrames = 0,
            avgFrameTimeMs = 16f, maxFrameTimeMs = 19f, maxTempC = null, avgCpu = null,
            fpsSeries = emptyList(), cpuSeries = emptyList(), tempSeries = emptyList())
        assertFalse(legacy.hasComparableFps(legacy))
        assertTrue(legacy.recordingQuality().any { it.contains("coverage unavailable") })
        val segment = SessionSegment("game", "TIMESTATS", 0, 1000, 60, 60f)
        val run = legacy.copy(segments = listOf(segment))
        assertTrue(run.hasComparableFps(run))
        assertFalse(run.hasComparableFps(run.copy(segments = listOf(segment.copy(source = "GFXINFO")))))
        val interrupted = run.copy(interrupted = true, sampleHistoryTruncated = true)
        assertFalse(run.hasComparableFps(interrupted))
        assertTrue(interrupted.recordingQuality().any { it.startsWith("Interrupted") })
        assertTrue(interrupted.recordingQuality().contains("Sample history truncated"))
    }
}
