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
    /** Age carried with a held reading; the app must not mistake it for fresh. */
    val sampleAgeMs: Long = 0L,
    val cpuPercent: Float? = null,
    val coreLoads: List<Float?> = emptyList(),
    val coreFreqMHz: List<Int?> = emptyList(),
    val gpuPercent: Float? = null,
    val gpuFreqMHz: Int? = null,
    val thermalMaxC: Float? = null,
    val batteryPowerW: Float? = null,
    val ramPercent: Int? = null,
    val topThreads: List<DaemonThread> = emptyList(),
    val frameIntervalsNs: List<Long> = emptyList(),
    val producerId: String? = null,
    val sequence: Long = 0,
    val epoch: Long = 0,
    val layer: String? = null,
    val presentationEndNs: Long = 0,
    val capturedElapsedMs: Long? = null
)

/** A real thread of the app in front, as reported by the shell. */
data class DaemonThread(
    val name: String,
    val percent: Float
)


internal fun DaemonFrame.measurementAgeMs(transportAgeMs: Long, nowPresentationNs: Long): Long =
    if (presentationEndNs > 0) {
        if (presentationEndNs > nowPresentationNs) Long.MAX_VALUE
        else (nowPresentationNs - presentationEndNs) / 1_000_000L
    } else transportAgeMs + sampleAgeMs


internal fun DaemonFrame.fpsSourceLabel(): String =
    if (producerId != null && layer != null) "SurfaceFlinger presented (daemon)" else "Daemon FPS estimate"


internal fun DaemonFrame.hasPresentedFpsProvenance(): Boolean =
    !producerId.isNullOrBlank() && sequence > 0L && !layer.isNullOrBlank() && presentationEndNs > 0L
