package com.framescope.monitor.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The temperature of the chip and the sensor of the SoC.
 *
 * The app has no sensor of the SoC package. The reading of the processor is
 * the reading of the chip, and a run of the old app wrote it into the series
 * of the SoC as well. The app must not claim a sensor it does not have, and
 * the warning of a hot chip must never disagree with its own badge.
 */
class HotspotTemperatureTest {

    private fun session(
        cpuTemp: List<Float> = emptyList(),
        socTemp: List<Float> = emptyList(),
        legacyTemp: List<Float> = emptyList(),
        batteryTemp: List<Float> = emptyList()
    ) = SessionRecord(
        id = "run-1",
        appPackage = "com.pubg.imobile",
        appLabel = "BGMI",
        startedAt = 1_700_000_000_000L,
        durationMs = 60_000L,
        avgFps = 58f,
        maxFps = 62f,
        minFps = 44f,
        low1Percent = 44f,
        low5Percent = 50f,
        smoothness = 91f,
        totalFrames = 3_500,
        jankFrames = 40,
        avgFrameTimeMs = 17f,
        maxFrameTimeMs = 33f,
        maxTempC = 90.4f,
        avgCpu = 21f,
        fpsSeries = listOf(58f, 60f, 57f),
        cpuSeries = listOf(20f, 22f, 21f),
        tempSeries = legacyTemp,
        cpuTempSeries = cpuTemp,
        socTempSeries = socTemp,
        batteryTempSeries = batteryTemp
    )

    @Test
    fun `the chart of the frame rate uses the sensor of the processor`() {
        val run = session(cpuTemp = listOf(59.6f, 73.9f, 90.4f), socTemp = listOf(59.6f, 73.9f, 90.4f))

        assertEquals(listOf(59.6f, 73.9f, 90.4f), run.chartTemperatures())
    }

    @Test
    fun `a run without a SoC sensor never shows one`() {
        val run = session(cpuTemp = listOf(59.6f, 73.9f, 90.4f), socTemp = listOf(0f, 0f, 0f))

        // The "none" sentinel of the series of the SoC is not a sensor.
        assertFalse(run.hasIndependentSocSeries())
        assertEquals(listOf(59.6f, 73.9f, 90.4f), run.chartTemperatures())
    }

    @Test
    fun `a run of the old app has no SoC sensor either`() {
        // The old app wrote the reading of the processor into the series of
        // the SoC as well, so both series hold the same numbers.
        val run = session(cpuTemp = listOf(59.6f, 73.9f, 90.4f), socTemp = listOf(59.6f, 73.9f, 90.4f))

        assertFalse(run.hasIndependentSocSeries())
    }

    @Test
    fun `a real SoC sensor of another run is a sensor`() {
        val run = session(cpuTemp = listOf(88.0f, 88.0f), socTemp = listOf(61.2f, 61.4f))

        assertTrue(run.hasIndependentSocSeries())
    }

    @Test
    fun `the limit of the warning is the same everywhere`() {
        assertEquals(90.0f, TEMP_WARN_C, 0.001f)
    }

    @Test
    fun `a chip below the limit has no warning`() {
        assertFalse(chipHeatWarning(89.9f, 0))
        assertFalse(chipHeatWarning(null, 0))
    }

    @Test
    fun `a warning always carries at least one second`() {
        // The badge of the warning counts the seconds above the limit, so the
        // two can never show a warning with a badge of zero seconds.
        assertTrue(chipHeatWarning(90.0f, 1))
        assertTrue(chipHeatWarning(90.4f, 1))
        assertTrue(chipHeatWarning(null, 1))
    }

    @Test
    fun `the battery never fills a gap of a chart of the chip`() {
        val run = session(cpuTemp = listOf(40f, 0f, 42f), batteryTemp = listOf(31f, 32f, 33f))

        val values = run.chartTemperatures()
        assertEquals(40f, values[0], 0.01f)
        assertTrue("the battery became the temperature of the chip", values[1].isNaN())
        assertEquals(42f, values[2], 0.01f)
    }
}
