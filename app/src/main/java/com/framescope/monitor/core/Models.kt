package com.framescope.monitor.core

/**
 * A frame sample older than this is no longer a live reading.
 *
 * A missed poll is not proof the screen stopped drawing. While the same app is in
 * front, a real reading is held for a few failed polls and up to this age; the
 * foreground changing or Qstats taking the screen clears it at once.
 */
const val FPS_SAMPLE_STALE_MS = 4_500L

/** Live frame-rate state, refreshed a few times per second. */
data class FpsState(
    val fps: Float = 0f,
    val frameTimeMs: Float = 0f,
    val history: List<Float> = emptyList(),
    val totalFrames: Int = 0,
    val jankFrames: Int = 0,
    val source: String = "-",
    val surface: String? = null,
    val valid: Boolean = false,
    /** Why there is no data, in plain words. */
    val reason: String? = null,
    /** Whether the reading can be shown at all, and why not when it cannot. */
    val availability: MetricAvailability = MetricAvailability.UNSUPPORTED,
    /** When the reading was taken, on the monotonic clock. */
    val measuredAtElapsedNanos: Long = 0L,
    /** How old the frame behind the number is, in milliseconds. */
    val sampleAgeMs: Long = 0L,
    /** The exact span of time the current frame rate was measured over. */
    val measurementWindowMs: Long = 0L,
    /** Which provider produced the reading. */
    val sourceKind: FpsSourceKind = FpsSourceKind.NONE,
    /**
     * The frame rate that one percent of the frames were slower than.
     *
     * Derived from the frame times of the window, not from an average of frame rates:
     * an average cannot describe the worst frames of a run.
     */
    val low1PercentFps: Float? = null,
    /** The frame rate that five percent of the frames were slower than. */
    val low5PercentFps: Float? = null,
    /** The app the reading belongs to. */
    val appPackage: String? = null,
    /**
     * The rate the game is actually presenting at, confirmed over several polls.
     *
     * This is observed from the frames themselves. It is not the display rate and
     * not the user's target: a phone that heats up and drops 120 to 90 is reported
     * as 90, and a later in-game change back to 120 is picked up again.
     */
    val detectedCapFps: Int? = null,
    /** Why the cap changed: "heat" when thermal mitigation was active, else "measured". */
    val capCause: String? = null
)

/** The provider a frame rate reading came from. */
enum class FpsSourceKind {
    NONE,
    /** Presentation timestamps of a verified foreground layer. */
    SURFACE_FLAINGER_LATENCY,
    /** SurfaceFlinger frame counters, used as an interval estimate. */
    TIMESTATS,
    /** The app's own graphics pipeline. */
    GFXINFO
}

/**
 * A state that reports no reading.
 *
 * Nothing that can be mistaken for a live number survives: no FPS, no frame time,
 * no cap and no low-percent values. The chart history is kept so the graph does not
 * collapse between polls, but every field that describes a measurement is cleared
 * in the same tick as the reason it is unavailable.
 */
internal fun clearedFpsState(
    previous: FpsState,
    source: String,
    kind: FpsSourceKind,
    reason: String,
    availability: MetricAvailability,
    nowElapsedNanos: Long
): FpsState = FpsState(
    fps = 0f,
    frameTimeMs = 0f,
    history = previous.history,
    totalFrames = previous.totalFrames,
    jankFrames = previous.jankFrames,
    source = source,
    surface = null,
    valid = false,
    reason = reason,
    availability = availability,
    measuredAtElapsedNanos = nowElapsedNanos,
    sampleAgeMs = 0L,
    measurementWindowMs = 0L,
    sourceKind = kind,
    low1PercentFps = null,
    low5PercentFps = null,
    appPackage = null,
    detectedCapFps = null,
    capCause = null
)

/**
 * Whether a reading must be shown as idle everywhere.
 *
 * No signal, warming up, no provider, or a sample past the freshness window are
 * all the same answer for the user: there is no live number to show. A fallback
 * reading with a real source and a fresh sample is not idle.
 */
internal fun isFpsReadingIdle(state: FpsState): Boolean =
    !state.valid ||
        state.fps <= 0f ||
        state.frameTimeMs <= 0f ||
        state.sourceKind == FpsSourceKind.NONE ||
        state.availability != MetricAvailability.AVAILABLE ||
        state.sampleAgeMs > FPS_SAMPLE_STALE_MS

/**
 * Whether the app in front is known and has simply stopped drawing.
 *
 * A screen that does not move presents no frames, so its frame rate is a real
 * zero. It must not be shown as a missing measurement ("--"), and it must not
 * be shown as the last number either: that number belonged to a frame that is
 * long gone.
 */
internal fun isFpsAppIdle(state: FpsState): Boolean =
    state.availability == MetricAvailability.IDLE

/**
 * The state of an app that has presented no frames at all.
 *
 * An app that was measured a moment ago and now presents no frames is idle:
 * it is on the screen and it is simply not drawing, and its frame rate is a
 * real zero. An app that was never measured is still warming up, and the two
 * must not look the same.
 */
internal fun fpsIdleState(hasReadingForApp: Boolean): MetricAvailability =
    if (hasReadingForApp) MetricAvailability.IDLE else MetricAvailability.WARMING_UP

/** One real CPU cluster, named from the core numbers the device reports. */
data class CpuGroupMetric(
    val name: String,
    val percent: Float? = null,
    val freqMHz: Int? = null
)

/** One thread of the measured app, with its real CPU share of a single core. */
data class ThreadLoad(
    val name: String,
    val percent: Float? = null
)

/** Device level metrics, refreshed a couple of times per second. */
data class SystemMetrics(
    val cpuPercent: Float? = null,
    val cpuFreqMHz: Int? = null,
    val gpuName: String? = null,
    val gpuFreqMHz: Int? = null,
    val batteryLevel: Int? = null,
    val batteryTempC: Float? = null,
    val powerWatts: Float? = null,
    val ramUsedGb: Float? = null,
    val ramTotalGb: Float? = null,
    val ramPercent: Int? = null,
    val thermalMaxC: Float? = null,
    /** A CPU/SoC named thermal sensor, when the device exposes one. */
    val cpuTempC: Float? = null,
    /** GPU load, only when the device exposes a real busy-time counter. */
    val gpuPercent: Float? = null,
    /** Per-cluster readings, grouped by the real core capacities the device reports. */
    val cpuGroups: List<CpuGroupMetric> = emptyList(),
    /** Real load of each physical core, ordered by core number; null means no reading. */
    val cpuCoreLoadPct: List<Float?> = emptyList(),
    /** Real clock of each physical core, in MHz, ordered like [cpuCoreLoadPct]. */
    val cpuCoreFreqMHz: List<Int?> = emptyList(),
    /** Memory controller clock, in MHz, when the kernel publishes a devfreq node. */
    val ddrFreqMHz: Int? = null,
    /** Busiest real threads of the measured app, largest first. */
    val threadLoads: List<ThreadLoad> = emptyList(),
    /** Instantaneous battery current in mA; negative while charging. */
    val batteryCurrentMa: Float? = null,
    /** Instantaneous battery voltage in mV. */
    val batteryVoltageMv: Int? = null,
    /** Battery charge cycles when the platform reports a real value. */
    val batteryCycles: Int? = null,
    /** Android's thermal mitigation level: 0 = none, 1 = light, 2 = moderate, 3 = severe. */
    val thermalStatus: Int? = null,
    /** Chip platform reported by the kernel (`getprop ro.board.platform`), when readable. */
    val platform: String? = null,
    /** Active performance profile reported by the device, when it publishes one. */
    val performanceProfile: String? = null,
    /** Real shell identity and the hardware paths the privileged batch actually read. */
    val telemetryDetail: String = "",
    /** Raw `uid=2000` identity, core maxima and thermal zone names from the same batch. */
    val telemetryRaw: String = "",
    /** Warmest temperature seen since monitoring began (or since the current recording). */
    val tempPeakC: Float? = null,
    /** How far the phone has cooled from that peak, in °C. */
    val tempCooledC: Float? = null,
    val refreshHz: Float? = null,
    /** The fastest rate the display of the phone supports. */
    val refreshHzMax: Float? = null,
    val updatedAt: Long = 0L,
    /** Why each metric is or is not available. A metric missing here is unavailable. */
    val availability: Map<SystemMetric, MetricAvailability> = emptyMap(),
    /** Where each metric was read from. */
    val sources: Map<SystemMetric, String> = emptyMap(),
    /** When the snapshot was taken, on the monotonic clock. */
    val measuredAtElapsedNanos: Long = 0L
) {
    /**
     * The state of one metric.
     *
     * A metric with no value and no recorded state was never collected, which is
     * different from one that was collected and is unavailable.
     */
    fun availabilityOf(metric: SystemMetric): MetricAvailability =
        availability[metric] ?: if (isPresent(metric)) {
            MetricAvailability.AVAILABLE
        } else {
            MetricAvailability.UNSUPPORTED
        }

    /** The collector that produced this metric, when it is known. */
    fun sourceOf(metric: SystemMetric): String? = sources[metric]

    private fun isPresent(metric: SystemMetric): Boolean = when (metric) {
        SystemMetric.CPU_PERCENT -> cpuPercent != null
        SystemMetric.CPU_FREQ_MHZ -> cpuFreqMHz != null
        SystemMetric.GPU_NAME -> gpuName != null
        SystemMetric.GPU_FREQ_MHZ -> gpuFreqMHz != null
        SystemMetric.BATTERY_LEVEL -> batteryLevel != null
        SystemMetric.BATTERY_TEMP_C -> batteryTempC != null
        SystemMetric.POWER_WATTS -> powerWatts != null
        SystemMetric.RAM_USED_GB -> ramUsedGb != null
        SystemMetric.RAM_TOTAL_GB -> ramTotalGb != null
        SystemMetric.RAM_PERCENT -> ramPercent != null
        SystemMetric.THERMAL_MAX_C -> thermalMaxC != null
        SystemMetric.CPU_TEMP_C -> cpuTempC != null
        SystemMetric.GPU_PERCENT -> gpuPercent != null
        SystemMetric.CPU_CORES -> cpuCoreLoadPct.any { it != null }
        SystemMetric.DDR_FREQ_MHZ -> ddrFreqMHz != null
        SystemMetric.THREAD_LOAD -> threadLoads.isNotEmpty()
        SystemMetric.THERMAL_STATUS -> thermalStatus != null
        SystemMetric.BATTERY_CURRENT_MA -> batteryCurrentMa != null
        SystemMetric.BATTERY_VOLTAGE_MV -> batteryVoltageMv != null
        SystemMetric.BATTERY_CYCLES -> batteryCycles != null
        SystemMetric.REFRESH_HZ -> refreshHz != null
    }
}

/**
 * Temperatures a phone can actually report.
 *
 * Several devices return a near-100 value (99.9 is common) from a thermal or
 * battery sensor that is absent or uncalibrated. A phone switches off long before
 * 100 °C, so such a reading is a placeholder, never a real heat reading. These
 * helpers discard it instead of letting it become a "peak" or a chart maximum.
 */
const val MAX_BATTERY_TEMP_C = 70f
const val MAX_HOTSPOT_TEMP_C = 85f

/**
 * Null, NaN and infinities are not readings. Every value shown to the user goes
 * through one of these helpers, so a bad number becomes "--" instead of "NaN".
 */
fun Float?.finiteOrNull(): Float? = this?.takeIf { !it.isNaN() && !it.isInfinite() }
fun Float.finiteOrZero(): Float = finiteOrNull() ?: 0f

/** Zero is the "no reading" sentinel, so only values strictly above it count. */
fun Float?.plausibleTempC(max: Float): Float? =
    this?.takeIf { !it.isNaN() && !it.isInfinite() && it > 0f && it <= max }

/**
 * The phone temperature shown to the user.
 *
 * The battery sensor is the one every phone exposes in a known unit. The maximum
 * of every thermal sensor can name a hotspot deep inside the chip, which is not
 * the temperature of the phone in the hand, so it is only a fallback. Placeholder
 * values are rejected before either source is used.
 */
fun SystemMetrics.deviceTemperatureC(): Float? =
    batteryTempC.plausibleTempC(MAX_BATTERY_TEMP_C)
        ?: thermalMaxC.plausibleTempC(MAX_HOTSPOT_TEMP_C)

/** Plain name of Android's thermal mitigation level, or "--" when the device reports none. */
fun thermalStatusLabel(status: Int?): String = when (status) {
    null -> "--"
    0 -> "None"
    1 -> "Light"
    2 -> "Moderate"
    3 -> "Severe"
    4 -> "Critical"
    5 -> "Emergency"
    else -> "Shutdown"
}

/** A recorded gameplay / app session. */
data class SessionRecord(
    val id: String,
    val appPackage: String,
    val appLabel: String,
    val startedAt: Long,
    val durationMs: Long,
    val avgFps: Float,
    val maxFps: Float,
    val minFps: Float,
    val low1Percent: Float,
    val low5Percent: Float,
    val smoothness: Float,
    val totalFrames: Int,
    val jankFrames: Int,
    val avgFrameTimeMs: Float,
    val maxFrameTimeMs: Float,
    val maxTempC: Float?,
    val avgCpu: Float?,
    val fpsSeries: List<Float>,
    val cpuSeries: List<Float>,
    val tempSeries: List<Float>,
    /** Mean frame time per second, in milliseconds - this is the jitter signal. */
    val frameTimeSeries: List<Float> = emptyList(),
    /** Battery level per second, in percent. */
    val batterySeries: List<Float> = emptyList(),
    /** Longest frame of the run, in milliseconds. */
    val longestFrameMs: Float = 0f,
    /** Seconds in which the frame rate fell below the target. */
    val dropSeconds: Int = 0,
    /**
     * The parts of the run that were measured from different apps or different sources.
     *
     * The frame rate of two providers is not the same kind of number, so the run is
     * split where the app or the provider changed instead of one series being drawn
     * across the boundary.
     */
    val segments: List<SessionSegment> = emptyList(),
    /** Seconds of the run that had no reading at all. */
    val gapSeconds: Int = 0,
    /** Highest thermal mitigation level seen in the run (0 = none). */
    val peakThermalStatus: Int? = null,
    /** Seconds in which the device reported thermal mitigation. */
    val throttledSeconds: Int = 0,
    /** Thermal mitigation level per second, for the chart. */
    val thermalStatusSeries: List<Float> = emptyList(),
    /**
     * When each recorded second happened, in milliseconds since the recording started.
     *
     * The buckets of a run are one second long, but a run that lost its readings for a
     * while has a gap, and after a gap the next bucket covers more than one second.
     * The charts need the real moment of every reading, otherwise a gap silently
     * moves the rest of the run to the left.
     *
     * Empty for runs that were recorded before this was kept. The charts then fall
     * back to one second per sample and say that they did.
     */
    val seriesTimesMs: List<Long> = emptyList(),
    /** Mean change between consecutive frame times, in milliseconds. */
    val jitterMs: Float? = null,
    /** Spread of the per-second frame rate, in fps². */
    val fpsVariance: Float? = null,
    /** Mean battery power draw during the run, in watts. */
    val avgPowerW: Float? = null,
    /** The observed frame-rate cap per second; zero means no confirmed cap yet. */
    val capSeries: List<Float> = emptyList(),
    /** Every confirmed change of the game's frame-rate cap. */
    val capChanges: List<CapChange> = emptyList(),
    /** Seconds in which the cap was lowered while thermal mitigation was active. */
    val thermalCapSeconds: Int = 0,
    /** Scene's ≥45 FPS smoothness: share of the steady run at or above 45 fps. */
    val sceneSmoothnessPercent: Float? = null,
    /** Device facts captured when Record was pressed; older runs leave these blank. */
    val device: SessionDeviceInfo = SessionDeviceInfo(),
    /** Power in watts per second, when the device reports a battery current. */
    val powerSeries: List<Float> = emptyList(),
    /** Fastest CPU core clock per second, in MHz. */
    val cpuFreqSeries: List<Float> = emptyList(),
    /** GPU clock per second, in MHz. */
    val gpuFreqSeries: List<Float> = emptyList(),
    /** Named CPU/SoC sensor temperature per second, in °C, when the device names one. */
    val cpuTempSeries: List<Float> = emptyList(),
    /** Max of the real thermal sensors per second; the honest hotspot fallback. */
    val socTempSeries: List<Float> = emptyList(),
    /** Battery sensor temperature per second, in °C. Never mixed with chip sensors. */
    val batteryTempSeries: List<Float> = emptyList(),
    /** Real GPU busy time per second, in percent, on devices that expose it. */
    val gpuPercentSeries: List<Float> = emptyList(),
    /** Names of the CPU clusters found on this device, in a fixed order. */
    val cpuGroupNames: List<String> = emptyList(),
    /** Load per cluster, in the same order as [cpuGroupNames]; null means no reading. */
    val cpuGroupSeries: List<List<Float?>> = emptyList(),
    /** Clock per cluster, in the same order as [cpuGroupNames]; null means no reading. */
    val cpuGroupFreqSeries: List<List<Float?>> = emptyList(),
    /** Real load of every physical core, one list per core, aligned with the seconds. */
    val perCoreLoadSeries: List<List<Float?>> = emptyList(),
    /** Real clock of every physical core, one list per core, aligned with the seconds. */
    val perCoreFreqSeries: List<List<Int?>> = emptyList(),
    /** Memory controller clock per second, in MHz. */
    val ddrFreqSeries: List<Int> = emptyList(),
    /** Busiest thread names of the measured app, in a fixed order. */
    val threadNames: List<String> = emptyList(),
    /** Mean CPU share of each thread, in the same order as [threadNames]. */
    val threadAvgLoads: List<Float> = emptyList(),
    /** Peak CPU share of each thread, in the same order as [threadNames]. */
    val threadMaxLoads: List<Float> = emptyList(),
    /** Mean battery current in mA during the run, when the device reports it. */
    val avgCurrentMa: Float? = null,
    /** Battery voltage in mV during the run, when the device reports it. */
    val voltageMv: Int? = null,
    /** Battery charge cycles at the time of the run, when the platform reports them. */
    val batteryCycles: Int? = null,
    /** A short raw collector snapshot captured when the run was stopped. */
    val shellLogs: String = "",
    /** A note the user writes for this run. */
    val note: String = "",
    /**
     * The panel's refresh rate during the run, in Hz, kept apart from the game's
     * frame rate. Null when no source could report it; never a guessed number.
     */
    val displayHz: Float? = null
)

/** Device facts stored with a run so an old session still shows the right test setup. */
data class SessionDeviceInfo(
    val model: String? = null,
    val platform: String? = null,
    val resolution: String? = null,
    val osVersion: String? = null,
    /** Active performance mode captured with the run; "Balanced" when unknown. */
    val profile: String? = null
)

/** A confirmed change of the rate the game was presenting at. */
data class CapChange(
    /** Seconds from the start of the run. */
    val second: Int,
    val fromFps: Int?,
    val toFps: Int,
    /** Android's thermal level at that moment, when the device reported one. */
    val thermalStatus: Int? = null,
    /** The real battery/SoC temperature at that moment, in °C; null when unavailable. */
    val temperatureC: Float? = null,
    /** "heat" when mitigation was active and the rate went down, else "measured". */
    val cause: String = "measured"
)

/**
 * One continuous stretch of a session that was measured from one app with one source.
 */
data class SessionSegment(
    val appPackage: String,
    val source: String,
    /** Where the segment starts, measured from the beginning of the session. */
    val startOffsetMs: Long,
    /** Where the segment ends, measured from the beginning of the session. */
    val endOffsetMs: Long,
    /** The frames that were counted in this segment. */
    val frames: Int,
    /** The average frame rate of this segment. */
    val averageFps: Float
)

/**
 * One reading of the live dashboard, with the moment it was taken.
 *
 * The moment is kept per reading and not per round: the frame rate is measured
 * every few hundred milliseconds and the temperature every few seconds, and a
 * graph that pretended both happened at the same time would be a lie.
 */
data class LivePoint(val timeMs: Long, val value: Float)

/**
 * The short memory of the live readings.
 *
 * It only exists so the graphs on the dashboard have something to draw. It is
 * bounded, so a phone that runs all night does not collect a history of the
 * whole night.
 *
 * The readings of a metric are nullable on purpose. They are filled on a
 * background thread and read on the screen, and a reader that is told that a
 * reading can be missing has to look. A reader that is told that it cannot be
 * missing trusts the promise and crashes when it is broken.
 */
data class LiveHistory(
    val fps: List<LivePoint?> = emptyList(),
    val frameTimeMs: List<LivePoint?> = emptyList(),
    val cpuPercent: List<LivePoint?> = emptyList(),
    val temperatureC: List<LivePoint?> = emptyList(),
    val ramPercent: List<LivePoint?> = emptyList(),
    val gpuPercent: List<LivePoint?> = emptyList()
)

/** Aggregated numbers for the session that is currently being recorded. */
data class LiveStats(
    val avgFps: Float = 0f,
    val maxFps: Float = 0f,
    val minFps: Float = 0f,
    val low1Percent: Float = 0f,
    val low5Percent: Float = 0f,
    val smoothness: Float = 0f,
    val totalFrames: Int = 0,
    val jankFrames: Int = 0,
    val avgFrameTimeMs: Float = 0f,
    val maxFrameTimeMs: Float = 0f,
    val durationMs: Long = 0L,
    val maxTempC: Float? = null,
    val avgCpu: Float? = null,
    val peakThermalStatus: Int? = null,
    val throttledSeconds: Int = 0
)


/**
 * The part of a run where the app was at its own top rate.
 *
 * A game often runs at a lower rate before the action starts - a lobby at 90
 * fps and the fight at 120 - and those slower seconds are the chosen rate,
 * not a dropped frame. The first time the run reaches its peak is where the
 * real measurement begins.
 */
fun List<Float>.steadyWindow(): List<Float> {
    if (isEmpty()) return emptyList()
    val peak = max()
    if (peak <= 0f) return this
    val index = indexOfFirst { it >= peak * 0.9f }
    return if (index <= 0) this else drop(index)
}
