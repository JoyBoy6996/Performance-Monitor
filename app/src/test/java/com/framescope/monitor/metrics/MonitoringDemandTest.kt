package com.framescope.monitor.metrics

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MonitoringDemandTest {
    @Test fun anyVisibleOrRecordingConsumerKeepsDemandActive() {
        for (bits in 0..7) {
            val screen = bits and 1 != 0
            val overlay = bits and 2 != 0
            val recording = bits and 4 != 0
            assertEquals(if (bits == 0) MonitoringDemand.IDLE else MonitoringDemand.ACTIVE,
                MonitoringDemand.of(true, screen, overlay, recording))
            assertEquals(MonitoringDemand.DISABLED, MonitoringDemand.of(false, screen, overlay, recording))
        }
    }

    @Test fun briefIdleKeepsOneWorkerAndSustainedIdleStopsIt() = runTest {
        val demand = MutableStateFlow(MonitoringDemand.IDLE)
        var starts = 0
        var active = 0
        backgroundScope.launch {
            demand.monitoringAfterGrace().collectLatest { requested ->
                if (!requested) return@collectLatest
                starts++
                assertEquals(0, active++)
                try {
                    awaitCancellation()
                } finally {
                    active--
                }
            }
        }
        advanceTimeBy(2_001)
        assertEquals(0, starts)
        demand.value = MonitoringDemand.ACTIVE
        runCurrent()
        assertEquals(1, starts)
        repeat(3) {
            demand.value = MonitoringDemand.IDLE
            advanceTimeBy(1_999)
            assertEquals(1, active)
            demand.value = MonitoringDemand.ACTIVE
            runCurrent()
        }
        assertEquals(1, starts)
        demand.value = MonitoringDemand.IDLE
        advanceTimeBy(2_001)
        assertEquals(0, active)
        demand.value = MonitoringDemand.ACTIVE
        runCurrent()
        assertEquals(2, starts)
        demand.value = MonitoringDemand.DISABLED
        runCurrent()
        assertEquals(0, active)
    }
}
