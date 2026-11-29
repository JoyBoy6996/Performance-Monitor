package com.framescope.monitor.daemon

/**
 * One telemetry sample from the on-device shell daemon.
 *
 * Every value comes from a real device read. Missing values stay null; the
 * client never fills a gap with a made-up number.
 */
data class DaemonFrame(
    val timestampMs: Long,
    val foregroundPackage: String? = null,
    val fps: Float? = null,
    val frameTimeMs: Float? = null,
    val cpuPercent: Float? = null,
    val coreLoads: List<Float?> = emptyList(),
    val coreFreqMHz: List<Int?> = emptyList(),
    val gpuPercent: Float? = null,
    val gpuFreqMHz: Int? = null,
    val thermalMaxC: Float? = null,
    val batteryPowerW: Float? = null,
    val ramPercent: Int? = null,
    val topThreads: List<DaemonThread> = emptyList()
)

/** A real thread of the app in front, as reported by the shell. */
data class DaemonThread(
    val name: String,
    val percent: Float
)
