package com.framescope.monitor.daemon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The shell stream has to survive a round trip without inventing values. */
@RunWith(RobolectricTestRunner::class)
class DaemonProtocolTest {

    @Test fun onlyAttributedDaemonFramesQualifyAsPresentedFps() {
        val legacy = DaemonFrame(1, foregroundPackage = "game", fps = 60f)
        assertFalse(legacy.hasPresentedFpsProvenance())
        val presented = legacy.copy(producerId = "producer", sequence = 1, layer = "surface", presentationEndNs = 100)
        assertTrue(presented.hasPresentedFpsProvenance())
        assertFalse(presented.copy(presentationEndNs = 0).hasPresentedFpsProvenance())
    }

    @Test
    fun `a full frame survives the round trip`() {
        val frame = DaemonFrame(
            producerId = "instance",
            sequence = 2L,
            epoch = 3L,
            layer = "Game surface",
            presentationEndNs = 2_000_000_000L,
            capturedElapsedMs = 2_000L,
            frameIntervalsNs = listOf(8_333_333L, 16_666_667L, 500_000_000L),
            timestampMs = 1_700_000_000_000L,
            foregroundPackage = "com.pubg.imobile",
            fps = 118.7f,
            frameTimeMs = 8.4f,
            sampleAgeMs = 900L,
            cpuPercent = 78f,
            coreLoads = listOf(80f, null, 61f),
            coreFreqMHz = listOf(2_800, null, 1_900),
            gpuPercent = 91f,
            gpuFreqMHz = 700,
            thermalMaxC = 42.5f,
            batteryPowerW = 5.8f,
            ramPercent = 72,
            topThreads = listOf(DaemonThread("GameThread", 34.5f))
        )
        assertEquals(frame, DaemonProtocol.decode(DaemonProtocol.encode(frame)))
    }

    @Test
    fun `missing readings stay null`() {
        val decoded = DaemonProtocol.decode(DaemonProtocol.encode(DaemonFrame(timestampMs = 1L)))
        assertNull(decoded?.fps)
        assertNull(decoded?.foregroundPackage)
        assertEquals(emptyList<DaemonThread>(), decoded?.topThreads)
    }

    @Test
    fun `legacy and hardware-only messages do not claim a presented source`() {
        val legacy = DaemonProtocol.decode("""{"t":1,"pkg":"game","fps":60}""")!!
        assertEquals("Daemon FPS estimate", legacy.fpsSourceLabel())
        val hardware = DaemonProtocol.decode("""{"t":1,"pkg":"game","cpu":40}""")!!
        assertNull(hardware.fps)
    }

    @Test
    fun `an invalid interval rejects the entire batch`() {
        assertNull(DaemonProtocol.decode("""{"t":1,"intervals_ns":[100,0,100]}"""))
    }

    @Test
    fun `a broken line is ignored`() {
        assertNull(DaemonProtocol.decode("not json"))
    }
}
