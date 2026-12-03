package com.framescope.monitor.metrics

import com.framescope.monitor.core.CapChange
import com.framescope.monitor.core.CpuGroupMetric
import com.framescope.monitor.core.FpsState
import com.framescope.monitor.core.ShellLogs
import com.framescope.monitor.core.LiveStats
import com.framescope.monitor.core.MAX_BATTERY_TEMP_C
import com.framescope.monitor.core.SessionDeviceInfo
import com.framescope.monitor.core.SessionRecord
import com.framescope.monitor.core.SessionSegment
import com.framescope.monitor.core.SystemMetrics
import com.framescope.monitor.core.deviceTemperatureC
import com.framescope.monitor.core.finiteOrNull
import com.framescope.monitor.core.plausibleTempC
import java.util.UUID
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** A chip/SoC sensor can legitimately read up to 110 C; battery sensors cannot. */
private const val MAX_CHIP_TEMP_C = 110f
private const val MAX_PENDING_SAMPLES = 2048
private const val MAX_SUMMARY_SAMPLES = 20_000
private const val MAX_SUMMARY_BUCKETS = 28_800

/** A stretch longer than this between polls is a pause, not a slow second. */
internal const val SESSION_GAP_THRESHOLD_MS = 2_000L

/**
 * The samples a session summary may judge.
 *
 * A reading taken just after a long poll stall describes the stall, not a slow
 * second of the game. Sentinels and impossible frame times are dropped too, so
 * MIN, AVG, MAX and the low percentages all see the same active run.
 */
internal fun activeSessionSamples(
    samples: List<SessionSample>,
    gapThresholdMs: Long = SESSION_GAP_THRESHOLD_MS
): List<SessionSample> = samples.filterIndexed { index, sample ->
    val fpsOk = sample.fps > 0f && sample.fps < 500f
    val frameTimeOk = sample.frameTimeMs > 0f && sample.frameTimeMs <= 250f
    val gapOk = index == 0 || sample.timestamp - samples[index - 1].timestamp <= gapThresholdMs
    fpsOk && frameTimeOk && gapOk
}

/** The mean of the slowest share of a session's per-second readings. */
internal fun lowPercentOf(values: List<Float>, percent: Int): Float? {
    val usable = values.filter { it > 0f && it < 500f }
    if (usable.isEmpty()) return null
    val count = ((usable.size * percent + 99) / 100).coerceAtLeast(1)
    return usable.sorted().take(count).average().toFloat()
}

/**
 * Telemetry snapshot captured on every sampling interval during a session.
 */
data class SessionSample(
    val sessionId: String,
    val timestamp: Long,
    val fps: Float,
    val frameTimeMs: Float,
    val cpuPercent: Float,
    val gpuFreqMHz: Int,
    val thermalMaxC: Float,
    val batteryLevel: Int,
    val ramPercent: Int,
    val thermalStatus: Int? = null,
    /** Battery power draw at this poll, in watts, when the device reports it. */
    val powerWatts: Float? = null,
    val ordinal: Long? = null,
    val measuredPackage: String? = null,
    val source: String? = null
)

/** Aligned per-second telemetry data bucket. */
data class SecondBucket(
    val fps: Float,
    val frameTimeMs: Float,
    val cpuPercent: Float,
    val tempC: Float,
    val batteryLevel: Float,
    val thermalStatus: Int? = null,
    val powerWatts: Float? = null,
    val cpuFreqMHz: Int = 0,
    val gpuFreqMHz: Int = 0,
    val cpuTempC: Float = 0f,
    /** Max of all plausible thermal sensors; not a battery reading. */
    val socTempC: Float = 0f,
    /** Battery skin sensor is kept separate and stays null when unreadable. */
    val batteryTempC: Float? = null,
    val gpuPercent: Float = 0f,
    val cpuGroups: List<CpuGroupMetric> = emptyList(),
    /** One load per real core, ordered by core number. */
    val coreLoads: List<Float?> = emptyList(),
    /** One clock per real core, in MHz, in the same order as [coreLoads]. */
    val coreFreqs: List<Int?> = emptyList(),
    /** Memory controller clock in MHz; zero means the device did not report one. */
    val ddrFreqMHz: Int = 0,
    /** Busiest threads at the end of this second. */
    val threads: List<com.framescope.monitor.core.ThreadLoad> = emptyList(),
    /** Mean battery current in mA; null when the platform does not report it. */
    val currentMa: Float? = null,
    val voltageMv: Int? = null,
    val cycles: Int? = null,
    /** The observed cap at the end of this second; zero means not confirmed yet. */
    val capFps: Float = 0f,
    /** "heat" only while thermal mitigation was active and the rate had dropped. */
    val capCause: String? = null,
    /**
     * When this second of the run happened, in milliseconds since the recording started.
     *
     * The buckets are one second long, but a run that lost the shell for a while has a
     * gap, and after a gap the next bucket covers more than one second. The charts need
     * the real moment of every reading, otherwise a gap silently moves the whole rest
     * of the run to the left.
     */
    val atMs: Long = 0L
)

/**
 * Handles background sampling during recording runs and builds complete [SessionRecord] models.
 *
 * The numbers of a session are built from the frame counter of the sampler, not from the
 * frame rate of each poll:
 *
 * - The frame total is the number of frames that were actually presented, counted once
 *   each. The sampler resets its counter when the app or the provider changes, and a
 *   reset is treated as a boundary rather than as a number to subtract.
 * - The first reading of a run is the baseline of the counter, so the run counts the
 *   frames that were presented from that moment on. The frames the counter had already
 *   seen belong to whatever came before the run and are not claimed by it.
 * - The jank count is the number of frame intervals that missed the frame budget.
 * - The 1% and 5% lows come from the frame times, and the session keeps the worst window
 *   of the run.
 * - The average is the unique frames divided by the time that was actually measured.
 *   Time without a reading is a gap, and a gap is not turned into data.
 */
enum class RecordingSaveStatus(val label: String?) {
    IDLE(null), SAVING("Saving session…"), SAVED("Session saved"),
    NO_SAMPLES("No measurements to save"),
    RECOVERABLE("Checkpoint saved for recovery on next launch"),
    FAILED("Session could not be finalized. Saved checkpoints may be recoverable.")
}

class SessionLogger(
    private val store: SessionStore,
    private val wallTimeMs: () -> Long = System::currentTimeMillis,
    private val elapsedTimeMs: () -> Long = android.os.SystemClock::elapsedRealtime,
    private val summarySampleLimit: Int = MAX_SUMMARY_SAMPLES
) {

    @Volatile
    var isRecording = false
        private set

    private var currentSessionId = ""
    private val _saveStatus = MutableStateFlow(RecordingSaveStatus.IDLE)
    val saveStatus = _saveStatus.asStateFlow()
    private var currentPackage = ""
    private var currentLabel = ""
    private var startedAt = 0L
    private var startedElapsedMs = 0L
    private var startBattery: Int? = null
    private var deviceInfo = SessionDeviceInfo()
    /** Real shell identity captured at the exact second Record was pressed. */
    private var initialShellLog: String = ""

    private var frameCoverage = FrameCoverageTracker()
    private var frameRecordingNs = 0L

    private val samples = ArrayDeque<SessionSample>()
    private val pendingSamples = ArrayDeque<SessionSample>()
    private var nextOrdinal = 0L
    private var nextCheckpointAtMs = 0L
    private var checkpointWrite: kotlinx.coroutines.Job? = null
    private var persistedIntervals = 0
    private var historyTruncated = false
    private val secondBuckets = ArrayDeque<SecondBucket>()

    private val bucketFps = ArrayList<Float>()
    private val bucketCpu = ArrayList<Float>()
    private val bucketTemp = ArrayList<Float>()
    private val bucketFrameTime = ArrayList<Float>()
    private val bucketBattery = ArrayList<Float>()
    private val bucketThermalStatus = ArrayList<Int>()
    private val bucketPower = ArrayList<Float>()
    private val bucketCpuFreq = ArrayList<Int>()
    private val bucketGpuFreq = ArrayList<Int>()
    private val bucketCpuTemp = ArrayList<Float>()
    private val bucketSocTemp = ArrayList<Float>()
    private val bucketBatteryTemp = ArrayList<Float>()
    private val bucketGpuPercent = ArrayList<Float>()
    private val bucketCpuGroups = ArrayList<List<CpuGroupMetric>>()
    private val bucketCoreLoads = ArrayList<List<Float?>>()
    private val bucketCoreFreqs = ArrayList<List<Int?>>()
    private val bucketDdrFreq = ArrayList<Int>()
    private val bucketThreads = ArrayList<List<com.framescope.monitor.core.ThreadLoad>>()
    private val bucketCurrent = ArrayList<Float>()
    private var lastVoltageMv: Int? = null
    private var lastCycles: Int? = null
    private val bucketCap = ArrayList<Int>()
    private val bucketCapCause = ArrayList<String>()
    private val capChanges = ArrayList<CapChange>()
    private var lastCapFps: Int? = null

    private var lastBucketSec = -1L
    // The privileged poll is slower than the one-second buckets, so a level stays
    // in force until the next reading instead of leaving a fake zero gap.
    private var lastThermalStatus: Int? = null

    private var lastTotalFrames = -1
    private var lastJankFrames = -1
    private var accumulatedFrames = 0
    private var accumulatedJank = 0
    private var observedSamples = 0
    private var maxFrameTimeSeen = 0f
    private var low1Seen = Float.MAX_VALUE
    private var low5Seen = Float.MAX_VALUE
    private var minFpsSeen = Float.MAX_VALUE
    private var maxFpsSeen = 0f
    /** The panel rate, never mixed with the game's frame rate. */
    private var displayHzSeen: Float? = null

    private val segments = ArrayList<SessionSegment>()
    private var segmentPackage = ""
    private var segmentSource = ""
    private var segmentStartMs = 0L
    private var segmentFrames = 0
    private var segmentFpsSum = 0f
    private var segmentSamples = 0

    private var firstValidAt = -1L
    private var lastValidAt = 0L
    private var gapMs = 0L

    @Synchronized
    fun start(
        packageName: String,
        label: String,
        initialBattery: Int?,
        device: SessionDeviceInfo = SessionDeviceInfo(),
        initialShellLog: String = ""
    ) {
        currentSessionId = UUID.randomUUID().toString()
        _saveStatus.value = RecordingSaveStatus.IDLE
        currentPackage = packageName
        currentLabel = label
        startedAt = wallTimeMs()
        startedElapsedMs = elapsedTimeMs()
        startBattery = initialBattery
        deviceInfo = device
        this.initialShellLog = initialShellLog.trim()
        isRecording = true

        samples.clear()
        pendingSamples.clear()
        nextOrdinal = 0L
        nextCheckpointAtMs = 0L
        checkpointWrite = null
        persistedIntervals = 0
        historyTruncated = false
        frameCoverage = FrameCoverageTracker()
        frameRecordingNs = 0L
        secondBuckets.clear()

        bucketFps.clear()
        bucketCpu.clear()
        bucketTemp.clear()
        bucketFrameTime.clear()
        bucketBattery.clear()
        bucketThermalStatus.clear()
        bucketPower.clear()
        bucketCpuFreq.clear()
        bucketGpuFreq.clear()
        bucketCpuTemp.clear()
        bucketSocTemp.clear()
        bucketBatteryTemp.clear()
        bucketGpuPercent.clear()
        bucketCpuGroups.clear()
        bucketCoreLoads.clear()
        bucketCoreFreqs.clear()
        bucketDdrFreq.clear()
        bucketThreads.clear()
        bucketCurrent.clear()
        lastVoltageMv = null
        lastCycles = null
        bucketCap.clear()
        bucketCapCause.clear()
        capChanges.clear()
        lastCapFps = null

        lastBucketSec = 0L
        lastThermalStatus = null
        lastTotalFrames = -1
        lastJankFrames = -1
        accumulatedFrames = 0
        accumulatedJank = 0
        observedSamples = 0
        maxFrameTimeSeen = 0f
        low1Seen = Float.MAX_VALUE
        low5Seen = Float.MAX_VALUE
        minFpsSeen = Float.MAX_VALUE
        maxFpsSeen = 0f
        displayHzSeen = null

        segments.clear()
        segmentPackage = ""
        segmentSource = ""
        segmentStartMs = 0L
        segmentFrames = 0
        segmentFpsSum = 0f
        segmentSamples = 0

        firstValidAt = -1L
        lastValidAt = 0L
        gapMs = 0L
    }

    /**
     * Replaces the placeholder start line with the real uid=2000 identity as soon
     * as the first privileged tick answers. Until then the honest "--" stays there;
     * no value is ever invented to fill the gap.
     */
    @Synchronized
    fun adoptTelemetry(
        detail: String,
        platform: String?,
        profile: String?,
        mode: String = ""
    ) {
        if (!isRecording) return
        if (detail.isNotBlank()) {
            // The line that says how the run was measured stays the first line.
            // The shell that answered later does not erase it, it only adds
            // its own answer under it.
            val first = initialShellLog.lineSequence()
                .firstOrNull { it.startsWith("Mode:") }
                .orEmpty()
            val modeLine = mode.ifBlank { first }
            initialShellLog = listOf(modeLine, detail.trim())
                .filter { it.isNotBlank() }
                .joinToString("\n")
        }
        deviceInfo = deviceInfo.copy(
            platform = platform?.takeIf { it.isNotBlank() }?.uppercase(java.util.Locale.US)
                ?: deviceInfo.platform,
            profile = profile?.takeIf { it.isNotBlank() } ?: deviceInfo.profile
        )
    }

    @Synchronized
    internal fun addFrameBatch(batch: com.framescope.monitor.daemon.DaemonFrame, startNs: Long, cutoffNs: Long) {
        if (isRecording) frameCoverage.append(batch, startNs, cutoffNs)
    }

    @Synchronized
    internal fun noteFrameLoss(missing: Long, discontinuities: Int) {
        frameCoverage.noteLoss(missing, discontinuities)
    }

    @Synchronized
    internal fun finishFrameCoverage(durationNs: Long) {
        frameRecordingNs = durationNs
    }

    @Synchronized
    fun onSample(fpsState: FpsState, metrics: SystemMetrics, targetFps: Int) {
        if (!isRecording || !fpsState.valid || fpsState.held) return

        val now = elapsedOffsetMs()
        val nowSec = now / 1000

        // The kernel's platform and the active performance mode come from the same
        // privileged batch as the rest of the telemetry. Keep the first real reading
        // so the session's device card never falls back to a guessed Build.HARDWARE.
        if (metrics.platform != null || metrics.performanceProfile != null) {
            deviceInfo = deviceInfo.copy(
                platform = metrics.platform?.takeIf { it.isNotBlank() } ?: deviceInfo.platform,
                profile = metrics.performanceProfile ?: deviceInfo.profile
            )
        }

        val fps = fpsState.fps.finiteOrNull() ?: 0f
        val frameTime = fpsState.frameTimeMs.finiteOrNull() ?: 0f
        val cpu = metrics.cpuPercent.finiteOrNull() ?: 0f
        val gpuFreq = metrics.gpuFreqMHz ?: 0
        // The named CPU/SoC sensor is the chip's own reading. The battery sensor is
        // kept strictly separate and may never become a "SOC" or "CPU" temperature.
        val chipTemp = (metrics.cpuTempC ?: metrics.thermalMaxC)
            .plausibleTempC(MAX_CHIP_TEMP_C)
        val temp = chipTemp ?: metrics.deviceTemperatureC() ?: 0f
        val battery = metrics.batteryLevel ?: 0
        val ram = metrics.ramPercent ?: 0
        val powerWatts = metrics.powerWatts.finiteOrNull()?.takeIf { it >= 0f }
        val thermalStatus = metrics.thermalStatus?.takeIf { it in 0..6 }
        if (thermalStatus != null) lastThermalStatus = thermalStatus
        val bucketStatus = thermalStatus ?: lastThermalStatus

        // The panel's rate is a static fact of the run, not a frame reading.
        // Keep it separately so a 144 Hz screen is never reported as 144 fps.
        metrics.refreshHz.finiteOrNull()?.takeIf { it > 0f }?.let { hz ->
            if (displayHzSeen == null || hz > displayHzSeen!!) displayHzSeen = hz
        }

        // The sampler has already confirmed this rate over several polls. A change
        // here is a real cap change - heat dropping 120 to 90, or the player setting
        // 120 again - and is stored with its second so the graph can be read back.
        val capFps = fpsState.detectedCapFps?.takeIf { it > 0 }
        val capCause = fpsState.capCause?.takeIf { it == "heat" || it == "measured" }
        if (capFps != null && capFps != lastCapFps) {
            if (capChanges.size == MAX_SUMMARY_BUCKETS) { historyTruncated = true; capChanges.removeAt(0) }
            capChanges.add(
                CapChange(
                    second = (now / 1000L).toInt().coerceAtLeast(0),
                    fromFps = lastCapFps,
                    toFps = capFps,
                    thermalStatus = thermalStatus,
                    // The real temperature of this cap moment, not the peak of
                    // the whole run and never a guessed "hot" number.
                    temperatureC = temp.finiteOrNull()?.takeIf { it > 0f },
                    cause = if (capCause == "heat") "heat" else "measured"
                )
            )
            lastCapFps = capFps
        }

        val sample = SessionSample(
            sessionId = currentSessionId,
            timestamp = now,
            fps = fps,
            frameTimeMs = frameTime,
            cpuPercent = cpu,
            gpuFreqMHz = gpuFreq,
            thermalMaxC = temp,
            batteryLevel = battery,
            ramPercent = ram,
            thermalStatus = thermalStatus,
            powerWatts = powerWatts,
            ordinal = nextOrdinal++,
            measuredPackage = fpsState.appPackage ?: currentPackage,
            source = fpsState.sourceKind.name
        )
        if (samples.size == summarySampleLimit) {
            samples.removeFirst()
            historyTruncated = true
        }
        if (pendingSamples.size == MAX_PENDING_SAMPLES) {
            pendingSamples.removeFirst()
            historyTruncated = true
        }
        samples.addLast(sample)
        pendingSamples.addLast(sample)
        observedSamples++

        // The frames that were presented since the last poll. The counter of the sampler
        // only ever grows while it is looking at the same target, so a target change
        // shows up as a number that went backwards and is treated as a boundary.
        val sameSource = segmentPackage == (fpsState.appPackage ?: currentPackage) &&
            segmentSource == fpsState.sourceKind.name
        if (!sameSource) {
            lastTotalFrames = -1
            lastJankFrames = -1
        }
        val frameDelta = if (lastTotalFrames >= 0 && fpsState.totalFrames >= lastTotalFrames) {
            fpsState.totalFrames - lastTotalFrames
        } else {
            0
        }
        accumulatedFrames += frameDelta
        lastTotalFrames = fpsState.totalFrames

        if (lastJankFrames >= 0 && fpsState.jankFrames >= lastJankFrames) {
            accumulatedJank += fpsState.jankFrames - lastJankFrames
        }
        lastJankFrames = fpsState.jankFrames

        if (fps > 0f) {
            if (fps > maxFpsSeen) maxFpsSeen = fps
            if (fps < minFpsSeen) minFpsSeen = fps
        }
        fpsState.low1PercentFps?.let { if (it > 0f && it < low1Seen) low1Seen = it }
        fpsState.low5PercentFps?.let { if (it > 0f && it < low5Seen) low5Seen = it }
        // A stalled poll is not a slow frame. It is left out of the chart and of
        // MAX frame time, exactly as it is left out of the low percentages.
        if (frameTime in 0f..250f && frameTime > maxFrameTimeSeen) {
            maxFrameTimeSeen = frameTime
        }

        // A stretch of time without a reading is a gap, not a slow second.
        if (firstValidAt < 0L) {
            firstValidAt = now
        } else {
            val delta = now - lastValidAt
            if (delta > GAP_THRESHOLD_MS) {
                gapMs += delta - GAP_THRESHOLD_MS
            }
        }
        lastValidAt = now

        updateSegment(fpsState, fps, now, frameDelta)

        bucketFps.add(fps)
        bucketFrameTime.add(frameTime)
        if (metrics.cpuPercent != null) bucketCpu.add(cpu)
        if (temp > 0f) bucketTemp.add(temp)
        if (battery > 0) bucketBattery.add(battery.toFloat())
        if (bucketStatus != null) bucketThermalStatus.add(bucketStatus)
        if (powerWatts != null) bucketPower.add(powerWatts)
        metrics.cpuFreqMHz?.let { if (it > 0) bucketCpuFreq.add(it) }
        metrics.gpuFreqMHz?.let { if (it > 0) bucketGpuFreq.add(it) }
        chipTemp?.let { bucketCpuTemp.add(it) }
        chipTemp?.let { bucketSocTemp.add(it) }
        metrics.batteryTempC?.plausibleTempC(MAX_BATTERY_TEMP_C)
            ?.let { bucketBatteryTemp.add(it) }
        metrics.gpuPercent?.finiteOrNull()?.let { bucketGpuPercent.add(it) }
        if (metrics.cpuGroups.isNotEmpty()) bucketCpuGroups.add(metrics.cpuGroups)
        if (metrics.cpuCoreLoadPct.any { it != null }) bucketCoreLoads.add(metrics.cpuCoreLoadPct)
        if (metrics.cpuCoreFreqMHz.any { it != null }) bucketCoreFreqs.add(metrics.cpuCoreFreqMHz)
        metrics.ddrFreqMHz?.takeIf { it > 0 }?.let { bucketDdrFreq.add(it) }
        if (metrics.threadLoads.isNotEmpty()) bucketThreads.add(metrics.threadLoads)
        metrics.batteryCurrentMa?.finiteOrNull()?.let { bucketCurrent.add(it) }
        metrics.batteryVoltageMv?.takeIf { it > 0 }?.let { lastVoltageMv = it }
        metrics.batteryCycles?.takeIf { it >= 0 }?.let { lastCycles = it }
        if (capFps != null) bucketCap.add(capFps)
        if (capFps != null && capCause != null) bucketCapCause.add(capCause)

        if (nowSec > lastBucketSec) {
            flushBucket(now)
            // Gap time is removed from the averages, not filled with a copy of the
            // last reading. A copied bucket looks like measured data on the chart.
            lastBucketSec = nowSec
        }
        checkpointIfDue(now)
    }

    /**
     * Keeps the run split into the stretches that were measured the same way.
     *
     * The frame rate of two providers is not the same kind of number, so a change of app
     * or of provider ends one segment and starts another.
     */
    private fun updateSegment(fpsState: FpsState, fps: Float, now: Long, frameDelta: Int) {
        val pkg = fpsState.appPackage ?: currentPackage
        val source = fpsState.sourceKind.name
        val offset = now

        if (segmentPackage != pkg || segmentSource != source) {
            closeSegment(offset)
            segmentPackage = pkg
            segmentSource = source
            segmentStartMs = offset
            segmentFrames = 0
            segmentFpsSum = 0f
            segmentSamples = 0
        }

        segmentSamples++
        segmentFpsSum += fps
        segmentFrames += frameDelta
    }

    private fun closeSegment(offset: Long) {
        if (segmentPackage.isEmpty() && segmentSource.isEmpty()) return
        if (segmentSamples == 0) return
        if (segments.size == MAX_SUMMARY_BUCKETS) { historyTruncated = true; segments.removeAt(0) }
        segments.add(
            SessionSegment(
                appPackage = segmentPackage,
                source = segmentSource,
                startOffsetMs = segmentStartMs,
                endOffsetMs = offset,
                frames = segmentFrames,
                averageFps = segmentFpsSum / segmentSamples
            )
        )
    }

    private fun flushBucket(atMs: Long) {
        if (bucketFps.isEmpty()) return
        val fps = bucketFps.average().toFloat()
        val frameTime = if (bucketFrameTime.isNotEmpty()) bucketFrameTime.average().toFloat() else (if (fps > 0f) 1000f / fps else 16.6f)
        val cpu = if (bucketCpu.isNotEmpty()) bucketCpu.average().toFloat() else 0f
        val temp = if (bucketTemp.isNotEmpty()) bucketTemp.average().toFloat() else 0f
        val battery = if (bucketBattery.isNotEmpty()) bucketBattery.last() else (startBattery?.toFloat() ?: 0f)
        // One level per second: the worst state in that second, so a brief spike
        // is not averaged away into "none".
        val thermalStatus = bucketThermalStatus.maxOrNull()
        val power = if (bucketPower.isNotEmpty()) bucketPower.average().toFloat() else null
        val averageCpuGroups = averageCpuGroups(bucketCpuGroups)
        val coreLoads = averageNullableFloats(bucketCoreLoads)
        val coreFreqs = averageNullableInts(bucketCoreFreqs)
        val ddr = if (bucketDdrFreq.isEmpty()) 0 else bucketDdrFreq.average().toInt()
        val currentMa = if (bucketCurrent.isEmpty()) null else bucketCurrent.average().toFloat()
        val threads = averageThreads(bucketThreads)
        // The last known cap is carried forward: a poll that said nothing does not
        // mean the game stopped being capped. Zero is kept only until one is known.
        val cap = bucketCap.lastOrNull() ?: lastCapFps ?: 0
        val capCause = bucketCapCause.lastOrNull()

        if (secondBuckets.size == MAX_SUMMARY_BUCKETS) {
            secondBuckets.removeAt(0)
            historyTruncated = true
        }
        secondBuckets.add(
            SecondBucket(
                atMs = atMs,
                fps = fps,
                frameTimeMs = frameTime,
                cpuPercent = cpu,
                tempC = temp,
                batteryLevel = battery,
                thermalStatus = thermalStatus,
                powerWatts = power,
                cpuFreqMHz = if (bucketCpuFreq.isEmpty()) 0 else bucketCpuFreq.average().toInt(),
                gpuFreqMHz = if (bucketGpuFreq.isEmpty()) 0 else bucketGpuFreq.average().toInt(),
                cpuTempC = if (bucketCpuTemp.isEmpty()) 0f else bucketCpuTemp.average().toFloat(),
                socTempC = if (bucketSocTemp.isEmpty()) 0f else bucketSocTemp.average().toFloat(),
                batteryTempC = if (bucketBatteryTemp.isEmpty()) {
                    null
                } else {
                    bucketBatteryTemp.average().toFloat()
                },
                gpuPercent = if (bucketGpuPercent.isEmpty()) 0f else bucketGpuPercent.average().toFloat(),
                cpuGroups = averageCpuGroups,
                coreLoads = coreLoads,
                coreFreqs = coreFreqs,
                ddrFreqMHz = ddr,
                threads = threads,
                currentMa = currentMa,
                voltageMv = lastVoltageMv,
                cycles = lastCycles,
                capFps = cap.toFloat(),
                capCause = capCause
            )
        )

        bucketFps.clear()
        bucketFrameTime.clear()
        bucketCpu.clear()
        bucketTemp.clear()
        bucketBattery.clear()
        bucketThermalStatus.clear()
        bucketPower.clear()
        bucketCpuFreq.clear()
        bucketGpuFreq.clear()
        bucketCpuTemp.clear()
        bucketSocTemp.clear()
        bucketBatteryTemp.clear()
        bucketGpuPercent.clear()
        bucketCpuGroups.clear()
        bucketCoreLoads.clear()
        bucketCoreFreqs.clear()
        bucketDdrFreq.clear()
        bucketThreads.clear()
        bucketCurrent.clear()
        bucketCap.clear()
        bucketCapCause.clear()
    }

    /** Averages one value per core across all polls in a second. */
    private fun averageNullableFloats(rows: List<List<Float?>>): List<Float?> {
        if (rows.isEmpty()) return emptyList()
        val size = rows.maxOf { it.size }
        return (0 until size).map { i ->
            val values = rows.mapNotNull { it.getOrNull(i)?.finiteOrNull() }
            if (values.isEmpty()) null else values.average().toFloat()
        }
    }

    /** Same as [averageNullableFloats] for the integer clock counters. */
    private fun averageNullableInts(rows: List<List<Int?>>): List<Int?> {
        if (rows.isEmpty()) return emptyList()
        val size = rows.maxOf { it.size }
        return (0 until size).map { i ->
            val values = rows.mapNotNull { it.getOrNull(i)?.takeIf { value -> value > 0 } }
            if (values.isEmpty()) null else values.average().toInt()
        }
    }

    /** Keeps the busiest threads in a stable order so their colours do not jump. */
    private fun averageThreads(rows: List<List<com.framescope.monitor.core.ThreadLoad>>):
        List<com.framescope.monitor.core.ThreadLoad> {
        if (rows.isEmpty()) return emptyList()
        return rows.first().mapNotNull { first ->
            val values = rows.mapNotNull { row ->
                row.firstOrNull { it.name == first.name }?.percent?.finiteOrNull()
            }
            if (values.isEmpty()) {
                null
            } else {
                com.framescope.monitor.core.ThreadLoad(first.name, values.average().toFloat())
            }
        }
    }

    /** Averages the per-cluster readings of one second into one stable row. */
    private fun averageCpuGroups(rows: List<List<CpuGroupMetric>>): List<CpuGroupMetric> {
        if (rows.isEmpty()) return emptyList()
        val names = rows.first().map { it.name }
        return names.map { name ->
            val percent = rows.mapNotNull { row ->
                row.firstOrNull { it.name == name }?.percent?.finiteOrNull()
            }.takeIf { it.isNotEmpty() }?.average()?.toFloat()
            val freq = rows.mapNotNull { row ->
                row.firstOrNull { it.name == name }?.freqMHz
            }.filter { it > 0 }.takeIf { it.isNotEmpty() }?.average()?.toInt()
            CpuGroupMetric(name, percent, freq)
        }
    }

    @Synchronized
    fun currentLiveStats(): LiveStats {
        if (!isRecording || samples.isEmpty()) return LiveStats()
        val measuredMs = measuredDurationMs()
        val avgFps = timeWeightedAverageFps(samples) ?: 0f
        val smoothness = if (accumulatedFrames > 0) {
            ((1f - (accumulatedJank.toFloat() / accumulatedFrames)) * 100f).coerceIn(0f, 100f)
        } else {
            null
        }
        val avgFt = samples.map { it.frameTimeMs }.average().toFloat()
        val maxTemp = samples.mapNotNull { it.thermalMaxC.plausibleTempC(MAX_CHIP_TEMP_C) }.maxOrNull()
        val avgCpu = samples.map { it.cpuPercent }.filter { it > 0f }.takeIf { it.isNotEmpty() }?.average()?.toFloat()
        val peakThermalStatus = samples.mapNotNull { it.thermalStatus }.maxOrNull()
        val throttledSeconds = secondBuckets.count { (it.thermalStatus ?: 0) > 0 }

        return LiveStats(
            avgFps = avgFps,
            maxFps = if (maxFpsSeen == 0f) 0f else maxFpsSeen,
            minFps = if (minFpsSeen == Float.MAX_VALUE) 0f else minFpsSeen,
            low1Percent = lowPercentOf(samples.map { it.fps }, 1) ?: 0f,
            low5Percent = lowPercentOf(samples.map { it.fps }, 5) ?: 0f,
            smoothness = smoothness,
            totalFrames = accumulatedFrames,
            jankFrames = accumulatedJank,
            avgFrameTimeMs = avgFt,
            maxFrameTimeMs = maxFrameTimeSeen,
            durationMs = measuredMs,
            maxTempC = maxTemp,
            avgCpu = avgCpu,
            peakThermalStatus = peakThermalStatus,
            throttledSeconds = throttledSeconds
        )
    }

    /**
     * Changes the app the run belongs to.
     *
     * Record is often pressed a moment before the game takes the screen: the
     * player taps Record in FrameScope and then switches. The run follows the
     * app that comes to the front in the first seconds, so the report names
     * the game and not the app that was in front when the button was pressed.
     *
     * Only the name of the run changes. The samples that were already
     * recorded stay as they are.
     */
    @Synchronized
    fun retarget(packageName: String, label: String) {
        if (!isRecording) return
        if (packageName.isBlank() || packageName == currentPackage) return
        currentPackage = packageName
        currentLabel = label
    }

    @Synchronized
    fun stop(targetFps: Int, shellLogs: String = ""): SessionRecord? {
        if (!isRecording) return null
        isRecording = false
        val duration = elapsedOffsetMs()
        flushBucket(duration)
        closeSegment(duration)
        if (samples.isEmpty()) {
            observeSave(store.discardEmptyCheckpoint(currentSessionId), RecordingSaveStatus.NO_SAMPLES)
            return null
        }

        // MIN, AVG, MAX, the low percentages and the frame-time chart all come
        // from the same sanitized seconds of the run. A poll stall is a missing
        // reading, never a 20 fps frame of a game whose slowest real second was 90.
        val activeSamples = activeSessionSamples(samples)
        if (activeSamples.isEmpty()) {
            observeSave(store.checkpoint(checkpointPayload(duration)), RecordingSaveStatus.RECOVERABLE)
            return null
        }

        val evaluationFps = activeSamples.map { it.fps }
        val sortedFps = evaluationFps.sorted()

        // The average is the frames that were presented divided by the time that was
        // actually measured, not the average of the per second readings. The sampler's
        // frame counter changes meaning between sources, so the span between readings
        // is the reliable denominator for every source.
        val avgFps = timeWeightedAverageFps(activeSamples) ?: sortedFps.average().toFloat()
        val maxFps = sortedFps.last()
        val minFps = sortedFps.first()

        // The lows are the slowest share of those same seconds, not an unrelated
        // counter from a live poll that may have included a shell stall.
        val low1 = lowPercentOf(evaluationFps, 1) ?: minFps
        val low5 = lowPercentOf(evaluationFps, 5) ?: minFps

        // The chart keeps its place on the time axis, but a stalled second is
        // left empty instead of drawing a 20 fps spike the summary rejects.
        val fpsSeries = secondBuckets.map { if (it.fps > 0f && it.fps < 500f) it.fps else 0f }
        val frameTimeSeries = secondBuckets.map {
            if (it.frameTimeMs > 0f && it.frameTimeMs <= 250f) it.frameTimeMs else 0f
        }

        val totalFrames = accumulatedFrames
        val smoothness = if (totalFrames > 0) {
            ((1f - (accumulatedJank.toFloat() / totalFrames)) * 100f).coerceIn(0f, 100f)
        } else null
        // Scene calls this "≥45 FPS Smoothness". It is not the target hold and
        // it is not the jank-free share, so all three stay separate.
        val sceneSmoothnessPercent = if (evaluationFps.isNotEmpty()) {
            (evaluationFps.count { it >= 45 }.toFloat() * 100f /
                evaluationFps.size).finiteOrNull()?.coerceIn(0f, 100f)
        } else null

        val avgFrameTime = if (activeSamples.isNotEmpty()) {
            activeSamples.map { it.frameTimeMs }.average().toFloat()
        } else if (avgFps > 0f) 1000f / avgFps else 16.6f

        val maxTemp = samples.mapNotNull { it.thermalMaxC.plausibleTempC(MAX_CHIP_TEMP_C) }.maxOrNull()
        val avgCpu = samples.map { it.cpuPercent }.filter { it > 0f }.takeIf { it.isNotEmpty() }?.average()?.toFloat()
        val peakThermalStatus = samples.mapNotNull { it.thermalStatus }.maxOrNull()
        val throttledSeconds = secondBuckets.count { (it.thermalStatus ?: 0) > 0 }
        // A device that never reports a level gets no chart, not a flat line of zeros.
        val thermalStatusSeries = if (samples.any { it.thermalStatus != null }) {
            secondBuckets.map { (it.thermalStatus ?: 0).toFloat() }
        } else emptyList()

        // Jitter is the mean change between consecutive frame times. A steady 60 fps
        // and a stuttering 60 fps have the same average but very different jitter.
        val frameTimes = activeSamples.map { it.frameTimeMs }.filter { it > 0f }
        val jitter = if (frameTimes.size >= 2) {
            (1 until frameTimes.size)
                .map { kotlin.math.abs(frameTimes[it] - frameTimes[it - 1]) }
                .average().toFloat()
        } else null
        // Variance describes how far the per-second rate wandered from its mean.
        val steadyFps = activeSamples.map { it.fps }.filter { it > 0f }
        val variance = if (steadyFps.size >= 2) {
            val mean = steadyFps.average()
            steadyFps.map { (it - mean) * (it - mean) }.average().toFloat()
        } else null
        val avgPower = secondBuckets.mapNotNull { it.powerWatts }
            .takeIf { it.isNotEmpty() }?.average()?.toFloat()
        val capSeries = secondBuckets.map { it.capFps }
        val thermalCapSeconds = secondBuckets.count { it.capCause == "heat" }

        val cpuGroupNames = secondBuckets.firstOrNull { it.cpuGroups.isNotEmpty() }
            ?.cpuGroups?.map { it.name }.orEmpty()
        val cpuGroupSeries = cpuGroupNames.map { name ->
            secondBuckets.map { bucket ->
                bucket.cpuGroups.firstOrNull { it.name == name }?.percent?.finiteOrNull()
            }
        }
        val cpuGroupFreqSeries = cpuGroupNames.map { name ->
            secondBuckets.map { bucket ->
                bucket.cpuGroups.firstOrNull { it.name == name }?.freqMHz?.toFloat()
            }
        }

        // One series per physical core; a device that only publishes some cores
        // simply leaves the others null instead of copying a neighbour's value.
        val coreCount = secondBuckets.maxOfOrNull { it.coreLoads.size } ?: 0
        val perCoreLoadSeries = (0 until coreCount).map { core ->
            secondBuckets.map { it.coreLoads.getOrNull(core) }
        }
        val perCoreFreqSeries = (0 until coreCount).map { core ->
            secondBuckets.map { it.coreFreqs.getOrNull(core) }
        }
        val ddrFreqSeries = secondBuckets.map { it.ddrFreqMHz }
        val threadNames = secondBuckets.firstOrNull { it.threads.isNotEmpty() }
            ?.threads?.map { it.name }.orEmpty()
        val threadAvgLoads = threadNames.map { name ->
            secondBuckets.mapNotNull { bucket ->
                bucket.threads.firstOrNull { it.name == name }?.percent?.finiteOrNull()
            }.takeIf { it.isNotEmpty() }?.average()?.toFloat() ?: 0f
        }
        val threadMaxLoads = threadNames.map { name ->
            secondBuckets.mapNotNull { bucket ->
                bucket.threads.firstOrNull { it.name == name }?.percent?.finiteOrNull()
            }.maxOrNull() ?: 0f
        }
        val avgCurrent = secondBuckets.mapNotNull { it.currentMa?.finiteOrNull() }
            .takeIf { it.isNotEmpty() }?.average()?.toFloat()
        val voltage = secondBuckets.firstNotNullOfOrNull { it.voltageMv }
        val cycles = secondBuckets.firstNotNullOfOrNull { it.cycles }

        val record = SessionRecord(
            frameIntervalsNs = frameCoverage.intervals.toList(),
            frameCoverage = frameCoverage.snapshot(frameRecordingNs, cutoffConfirmed = false),
            sampleHistoryTruncated = historyTruncated,
            id = currentSessionId,
            appPackage = currentPackage,
            appLabel = currentLabel.ifBlank { currentPackage.substringAfterLast('.') },
            startedAt = startedAt,
            durationMs = duration,
            avgFps = avgFps,
            maxFps = maxFps,
            minFps = minFps,
            low1Percent = low1,
            low5Percent = low5,
            smoothness = smoothness,
            totalFrames = totalFrames,
            jankFrames = accumulatedJank,
            avgFrameTimeMs = avgFrameTime,
            maxFrameTimeMs = maxFrameTimeSeen,
            maxTempC = maxTemp,
            avgCpu = avgCpu,
            fpsSeries = fpsSeries,
            seriesTimesMs = secondBuckets.map { it.atMs },
            cpuSeries = secondBuckets.map { it.cpuPercent },
            tempSeries = secondBuckets.map { it.tempC },
            frameTimeSeries = frameTimeSeries,
            batterySeries = secondBuckets.map { it.batteryLevel },
            longestFrameMs = maxFrameTimeSeen,
            dropSeconds = (activeSamples.zipWithNext().sumOf { (previous, current) ->
                val elapsed = current.timestamp - previous.timestamp
                if (previous.fps < targetFps && elapsed in 1..GAP_THRESHOLD_MS) elapsed else 0L
            } / 1000L).toInt(),
            segments = segments.toList(),
            gapSeconds = (gapMs / 1000L).toInt(),
            peakThermalStatus = peakThermalStatus,
            throttledSeconds = throttledSeconds,
            thermalStatusSeries = thermalStatusSeries,
            jitterMs = jitter,
            fpsVariance = variance,
            avgPowerW = avgPower,
            capSeries = capSeries,
            capChanges = capChanges.toList(),
            thermalCapSeconds = thermalCapSeconds,
            sceneSmoothnessPercent = sceneSmoothnessPercent,
            device = deviceInfo,
            powerSeries = secondBuckets.mapNotNull { it.powerWatts?.finiteOrNull() },
            cpuFreqSeries = secondBuckets.map { it.cpuFreqMHz.toFloat() },
            gpuFreqSeries = secondBuckets.map { it.gpuFreqMHz.toFloat() },
            cpuTempSeries = secondBuckets.map { it.cpuTempC },
            socTempSeries = secondBuckets.map { it.socTempC },
            // The temperature of the battery keeps the seconds of the run, so
            // it can stand in for the temperature of the chip on the same
            // second. A second without a reading is a zero and not a shift of
            // everything that comes after it.
            batteryTempSeries = secondBuckets.map { it.batteryTempC ?: 0f },
            gpuPercentSeries = secondBuckets.map { it.gpuPercent },
            cpuGroupNames = cpuGroupNames,
            cpuGroupSeries = cpuGroupSeries,
            cpuGroupFreqSeries = cpuGroupFreqSeries,
            perCoreLoadSeries = perCoreLoadSeries,
            perCoreFreqSeries = perCoreFreqSeries,
            ddrFreqSeries = ddrFreqSeries,
            threadNames = threadNames,
            threadAvgLoads = threadAvgLoads,
            threadMaxLoads = threadMaxLoads,
            avgCurrentMa = avgCurrent,
            voltageMv = voltage,
            batteryCycles = cycles,
            shellLogs = buildString {
                if (initialShellLog.isNotBlank()) appendLine(initialShellLog)
                if (shellLogs.isNotBlank()) appendLine(shellLogs.trim())
            }.trimEnd().let(ShellLogs::redact),
            displayHz = displayHzSeen
        )

        observeSave(store.finalizeRecording(record, checkpointPayload(duration)), RecordingSaveStatus.SAVED)
        return record
    }

    private fun observeSave(write: Deferred<*>, successfulState: RecordingSaveStatus) {
        val id = currentSessionId
        _saveStatus.value = RecordingSaveStatus.SAVING
        write.invokeOnCompletion { failure ->
            synchronized(this) {
                if (id == currentSessionId) {
                    _saveStatus.value = if (failure == null) successfulState else RecordingSaveStatus.FAILED
                }
            }
        }
    }

    private fun checkpointPayload(offset: Long) = SessionCheckpoint(
        currentSessionId, currentPackage, currentLabel, startedAt, offset,
        pendingSamples.toList(), persistedIntervals,
        frameCoverage.intervals.drop(persistedIntervals),
        frameCoverage.snapshot(0, cutoffConfirmed = false).copy(recordingNs = offset * 1_000_000L),
        historyTruncated
    )

    private fun checkpointIfDue(now: Long) {
        if (now < nextCheckpointAtMs || checkpointWrite != null) return
        nextCheckpointAtMs = now + 5_000L
        val payload = checkpointPayload(now)
        val write = store.checkpoint(payload)
        checkpointWrite = write
        write.invokeOnCompletion { failure ->
            synchronized(this) {
                if (checkpointWrite === write && currentSessionId == payload.id) {
                    checkpointWrite = null
                    if (failure == null) {
                        val last = payload.samples.lastOrNull()?.ordinal
                        while (last != null && (pendingSamples.firstOrNull()?.ordinal ?: Long.MAX_VALUE) <= last) {
                            pendingSamples.removeFirst()
                        }
                        persistedIntervals = payload.intervalStart + payload.intervals.size
                    }
                }
            }
        }
    }

    private fun elapsedOffsetMs(): Long = (elapsedTimeMs() - startedElapsedMs).coerceAtLeast(0)

    /**
     * Average of the readings over the span of time they actually cover.
     *
     * The sampler's frame counter means different things to different sources: some
     * publish the growth of a one second window and others a lifetime total. Taking
     * differences of it made a 120 fps match report 3 fps while max and min still
     * read 133 and 60. The span between readings is source independent, so each
     * reading is weighted by the time it covers and idle gaps are left out.
     */
    internal fun timeWeightedAverageFps(readings: List<SessionSample>): Float? {
        val usable = readings.filter { sample ->
            sample.fps.finiteOrNull()?.let { it > 0f } == true
        }
        if (usable.isEmpty()) return null
        if (usable.size == 1) return usable[0].fps

        var weighted = 0.0
        var spanMs = 0L
        for (i in 1 until usable.size) {
            val delta = usable[i].timestamp - usable[i - 1].timestamp
            if (delta <= 0L || delta > GAP_THRESHOLD_MS) continue
            weighted += usable[i].fps.toDouble() * delta
            spanMs += delta
        }
        return if (spanMs > 0L) {
            (weighted / spanMs).toFloat()
        } else {
            usable.map { it.fps }.average().toFloat()
        }
    }

    /** The time of the run that carried a reading, without the gaps. */
    private fun measuredDurationMs(): Long {
        if (firstValidAt < 0L || lastValidAt <= firstValidAt) return 0L
        return (lastValidAt - firstValidAt - gapMs).coerceAtLeast(0L)
    }

    companion object {
        /**
         * Two readings further apart than this are a gap rather than a slow second.
         *
         * The sampler polls several times a second, so anything beyond two seconds means
         * the app went away or the source stopped answering.
         */
        private const val GAP_THRESHOLD_MS = 2_000L
    }
}
