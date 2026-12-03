package com.framescope.monitor.metrics

import com.framescope.monitor.core.FrameCoverage

internal data class SessionCheckpoint(
    val id: String,
    val appPackage: String,
    val label: String,
    val startedAt: Long,
    val offsetMs: Long,
    val samples: List<SessionSample>,
    val intervalStart: Int,
    val intervals: List<Long>,
    val coverage: FrameCoverage,
    val sampleHistoryTruncated: Boolean
)
