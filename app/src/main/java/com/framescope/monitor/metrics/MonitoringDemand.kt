package com.framescope.monitor.metrics

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.transformLatest

internal enum class MonitoringDemand {
    ACTIVE, IDLE, DISABLED;

    companion object {
        fun of(enabled: Boolean, screen: Boolean, overlay: Boolean, recording: Boolean) = when {
            !enabled -> DISABLED
            screen || overlay || recording -> ACTIVE
            else -> IDLE
        }
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
internal fun Flow<MonitoringDemand>.monitoringAfterGrace(): Flow<Boolean> =
    distinctUntilChanged().transformLatest { demand ->
        if (demand == MonitoringDemand.IDLE) delay(2_000L)
        emit(demand == MonitoringDemand.ACTIVE)
    }.distinctUntilChanged()
