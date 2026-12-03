package com.framescope.monitor.daemon

import android.os.SystemClock
import com.framescope.monitor.core.FpsState
import com.framescope.monitor.metrics.LayerKind
import com.framescope.monitor.metrics.ReadingHold
import com.framescope.monitor.metrics.classifyLayer
import com.framescope.monitor.metrics.computeFrameStats
import com.framescope.monitor.metrics.layerNamesFor
import com.framescope.monitor.metrics.parseLayerLatencies
import com.framescope.monitor.metrics.surfaceLayerName
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Real hardware reads for the UID 2000 daemon.
 *
 * Everything here runs as shell inside the daemon process, outside the app's
 * sandbox. No value is invented: a path that cannot be read stays null.
 */
/** A source of real frames; the server only serialises what it is given. */
internal interface TelemetrySource {
    fun collect(): DaemonFrame
    fun close() {}
}

internal class DaemonTelemetry : TelemetrySource {
    private val fpsCollector = DaemonFpsCollector()
    private val readingHold = ReadingHold()
    private var previousCpu = emptyMap<Int, Pair<Long, Long>>()
    @Volatile private var hardware = DaemonFrame(timestampMs = 0)
    private var hardwareWorker: Thread? = null
    private val gpuLoad = UnavailableProbe()
    private val gpuClock = UnavailableProbe()
    @Volatile private var hardwarePackage: String? = null

    @Synchronized
    private fun startHardware() {
        if (hardwareWorker?.isAlive == true) return
        hardwareWorker = kotlin.concurrent.thread(name = "qstats-hardware", isDaemon = true) {
            while (!Thread.currentThread().isInterrupted) {
                runCatching {
                    val target = hardwarePackage
                    val cpu = cpuLoads()
                    hardware = DaemonFrame(
                        timestampMs = System.currentTimeMillis(),
                        foregroundPackage = target,
                        topThreads = target?.let { topThreads(it) }.orEmpty(),
                        cpuPercent = cpu.first,
                        coreLoads = cpu.second,
                        coreFreqMHz = coreFrequencies(cpu.second.size),
                        gpuPercent = gpuLoad.read(SystemClock.elapsedRealtime(), ::gpuPercent),
                        gpuFreqMHz = gpuClock.read(SystemClock.elapsedRealtime(), ::gpuFrequencyMHz),
                        thermalMaxC = thermalMaxC(),
                        batteryPowerW = batteryPowerWatts(),
                        ramPercent = ramPercent()
                    )
                }
                try { Thread.sleep(2000) } catch (_: InterruptedException) { break }
            }
        }
    }

    override fun close() {
        hardwareWorker?.let { worker ->
            worker.interrupt()
            worker.join()
        }
        hardwareWorker = null
        hardware = DaemonFrame(timestampMs = 0)
        hardwarePackage = null
        previousCpu = emptyMap()
        fpsCollector.reset()
        readingHold.clear()
    }

    override fun collect(): DaemonFrame {
        startHardware()
        val pkg = foregroundPackage()
        hardwarePackage = pkg
        val previousEpoch = fpsCollector.epoch
        val measured = fpsCollector.sample(pkg)
        if (fpsCollector.epoch != previousEpoch) readingHold.clear()
        val nowMs = System.currentTimeMillis()
        val elapsedMs = SystemClock.elapsedRealtime()
        var carriedAgeMs = 0L
        val fps = if (measured != null) {
            readingHold.publish(
                FpsState(
                    fps = measured.first,
                    frameTimeMs = measured.second,
                    valid = true,
                    measuredAtElapsedNanos = SystemClock.elapsedRealtimeNanos()
                ),
                pkg,
                elapsedMs
            )
            measured
        } else {
            // A missed shell poll is not a stopped game. Carry the last real
            // reading for the same app, with its age, until the shared hold
            // limit is reached. An app switch still clears it immediately.
            val held = readingHold.onFailedPoll(pkg, elapsedMs, SystemClock.elapsedRealtimeNanos())
            carriedAgeMs = held?.sampleAgeMs ?: 0L
            held?.takeIf { it.valid && it.fps > 0f }?.let { it.fps to it.frameTimeMs }
        }
        val snapshot = hardware.takeIf { System.currentTimeMillis() - it.timestampMs < 5000 }
            ?: DaemonFrame(timestampMs = 0)
        return snapshot.copy(
            timestampMs = nowMs,
            capturedElapsedMs = elapsedMs,
            epoch = fpsCollector.epoch,
            layer = fpsCollector.layer,
            presentationEndNs = if (measured != null) fpsCollector.presentationEndNs else 0,
            topThreads = snapshot.topThreads.takeIf { snapshot.foregroundPackage == pkg }.orEmpty(),
            foregroundPackage = pkg,
            frameIntervalsNs = if (measured != null) fpsCollector.frameIntervalsNs else emptyList(),
            fps = fps?.first,
            frameTimeMs = fps?.second,
            sampleAgeMs = carriedAgeMs
        )
    }

    /** The app actually on screen, from two shell answers that can disagree. */
    internal fun foregroundPackage(): String? {
        val output = shell(
            "sh", "-c",
            "dumpsys activity activities | grep -E 'mResumedActivity|topResumedActivity' | tail -n 2; " +
                "dumpsys window displays | grep mCurrentFocus | head -n 1"
        )
        return PACKAGE_RE.findAll(output)
            .map { it.groupValues[1] }
            .firstOrNull { it.contains('.') && !it.startsWith("com.android.systemui") }
    }

    private fun cpuLoads(): Pair<Float?, List<Float?>> {
        val lines = File("/proc/stat").readLines().filter { CPU_LINE.matches(it) }
        val current = mutableMapOf<Int, Pair<Long, Long>>()
        val loads = mutableListOf<Float?>()
        var totalIdle = 0L
        var totalAll = 0L
        var haveDelta = false
        lines.forEach { line ->
            val fields = line.split(Regex("\\s+"))
            val core = fields[0].removePrefix("cpu").toIntOrNull() ?: return@forEach
            val values = fields.drop(1).mapNotNull { it.toLongOrNull() }
            if (values.size < 5) return@forEach
            val idle = values[4] + values.getOrElse(5) { 0L }
            val total = values.sum()
            current[core] = idle to total
            val previous = previousCpu[core]
            val load = if (previous != null && total > previous.second) {
                val idleDelta = idle - previous.first
                val totalDelta = total - previous.second
                totalIdle += idleDelta
                totalAll += totalDelta
                haveDelta = true
                (100.0 * (1.0 - idleDelta.toDouble() / totalDelta)).toFloat().coerceIn(0f, 100f)
            } else null
            loads += load
        }
        previousCpu = current
        val total = if (haveDelta && totalAll > 0L) {
            (100.0 * (1.0 - totalIdle.toDouble() / totalAll)).toFloat().coerceIn(0f, 100f)
        } else null
        return total to loads
    }

    private fun coreFrequencies(count: Int): List<Int?> = (0 until count).map { core ->
        readInt("/sys/devices/system/cpu/cpu$core/cpufreq/scaling_cur_freq")
    }

    private fun gpuPercent(): Float? {
        readText("/sys/class/kgsl/kgsl-3d0/gpu_busy_percentage")
            ?.toFloatOrNull()?.takeIf { it in 0f..100f }?.let { return it }
        val busy = readText("/sys/class/kgsl/kgsl-3d0/gpubusy")?.split(Regex("\\s+"))
        if (busy != null && busy.size >= 2) {
            val used = busy[0].toFloatOrNull()
            val total = busy[1].toFloatOrNull()
            if (used != null && total != null && total > 0f) {
                return (used * 100f / total).coerceIn(0f, 100f)
            }
        }
        return listOf(
            "/sys/devices/platform/mali-t760/devfreq/device/busy_percent",
            "/sys/class/devfreq/mali/busy_percent"
        ).firstNotNullOfOrNull { path -> readText(path)?.toFloatOrNull() }
    }

    private fun gpuFrequencyMHz(): Int? {
        val khz = listOf(
            "/sys/class/kgsl/kgsl-3d0/devfreq/cur_freq",
            "/sys/class/kgsl/kgsl-3d0/clock",
            "/sys/class/devfreq/mali/cur_freq"
        ).firstNotNullOfOrNull { path -> readInt(path) } ?: return null
        return if (khz >= 10_000) khz / 1_000 else khz
    }

    private fun thermalMaxC(): Float? {
        val zones = File("/sys/class/thermal").listFiles().orEmpty()
        return zones.filter { it.name.startsWith("thermal_zone") }
            .mapNotNull { File(it, "temp").readTextOrNull()?.toFloatOrNull() }
            .map { if (it > 1_000f) it / 1_000f else it }
            .filter { it in 0f..110f }
            .maxOrNull()
    }

    private fun batteryPowerWatts(): Float? {
        val current = readDouble("/sys/class/power_supply/battery/current_now") ?: return null
        val voltage = readDouble("/sys/class/power_supply/battery/voltage_now") ?: return null
        val watts = (current * voltage / 1_000_000_000_000.0).toFloat()
        return if (watts in 0f..100f) watts else (watts * 1_000_000f).takeIf { it in 0f..100f }
    }

    private fun ramPercent(): Int? {
        val lines = File("/proc/meminfo").readLines()
        val total = lines.firstNotNullOfOrNull { it.readKb("MemTotal") }
        val available = lines.firstNotNullOfOrNull { it.readKb("MemAvailable") }
        return if (total != null && available != null && total > 0L) {
            (100L * (total - available) / total).toInt().coerceIn(0, 100)
        } else null
    }

    /** Real threads of the app in front, for the session's Top threads table. */
    internal fun topThreads(pkg: String): List<DaemonThread> {
        val pid = shell("pidof", pkg).trim().split(Regex("\\s+")).firstOrNull()?.toIntOrNull()
            ?: return emptyList()
        return shell("sh", "-c", "ps -T -p $pid -o pcpu,comm | tail -n +2")
            .lines().mapNotNull { line ->
                val fields = line.trim().split(Regex("\\s+"), limit = 2)
                val percent = fields.getOrNull(0)?.toFloatOrNull() ?: return@mapNotNull null
                val name = fields.getOrNull(1)?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                DaemonThread(name, percent.coerceIn(0f, 100f))
            }.sortedByDescending { it.percent }.take(8)
    }

    private fun readText(path: String): String? = File(path).readTextOrNull()?.trim()?.takeIf { it.isNotBlank() }

    private fun readInt(path: String): Int? = readText(path)?.toIntOrNull()

    private fun readDouble(path: String): Double? = readText(path)?.toDoubleOrNull()

    private fun String.readKb(label: String): Long? =
        takeIf { startsWith("$label:") }
            ?.substringAfter(':')?.trim()?.split(Regex("\\s+"))?.firstOrNull()?.toLongOrNull()

    private fun File.readTextOrNull(): String? = runCatching { readText() }.getOrNull()

    private fun shell(vararg command: String): String = boundedDaemonCommand(*command)

    companion object {
        private val PACKAGE_RE = Regex("""(?:[A-Za-z0-9_]+\.)+[A-Za-z0-9_]+(?=/)""")
        private val CPU_LINE = Regex("""cpu\d+\s+.*""")
    }
}

/**
 * Cached SurfaceFlinger layer for one foreground app.
 *
 * `--list` is expensive during a match. It is asked once for an app and only
 * repeated when the cached layer stops presenting for two ticks.
 */
internal class DaemonFpsCollector {
    private var packageName: String? = null
    private var candidates: List<String> = emptyList()
    private var candidateIndex = 0
    private var idleTicks = 0
    private var lastPresentNs = Long.MIN_VALUE
    private var lastFrames = -1L
    private var lastFramesAtMs = 0L

    var epoch = 0L
        private set
    var layer: String? = null
        private set
    var presentationEndNs = 0L
        private set

    var frameIntervalsNs: List<Long> = emptyList()
        private set

    fun reset() {
        epoch++
        packageName = null
        layer = null
        candidates = emptyList()
        candidateIndex = 0
        idleTicks = 0
        lastPresentNs = Long.MIN_VALUE
        presentationEndNs = 0L
        frameIntervalsNs = emptyList()
    }

    fun sample(pkg: String?): Pair<Float, Float>? {
        frameIntervalsNs = emptyList()
        if (pkg != packageName) {
            epoch++
            layer = null
            packageName = pkg
            candidates = emptyList()
            candidateIndex = 0
            idleTicks = 0
            lastPresentNs = Long.MIN_VALUE
            lastFrames = -1L
        }

        if (pkg.isNullOrBlank()) return null

        // `--list` is the expensive call. It is made once for an app, and again
        // only after every cached SurfaceView / VRI layer has been idle twice.
        if (candidates.isEmpty()) {
            val list = shell("dumpsys", "SurfaceFlinger", "--list")
            candidates = layerNamesFor(list, pkg, ownLimit = 8, newestLimit = 0)
                .map(::surfaceLayerName)
                .filter { it.isNotBlank() }
                .distinct()
                .sortedByDescending { classifyLayer(it) == LayerKind.SURFACE_VIEW }
            candidateIndex = 0
            idleTicks = 0
            lastPresentNs = Long.MIN_VALUE
            if (candidates.isEmpty()) return null
        }

        if (candidateIndex < candidates.size) {
            val name = candidates[candidateIndex]
            if (layer != name) {
                epoch++
                layer = name
                lastPresentNs = Long.MIN_VALUE
            }
            val presents = latencies(name)
            val latest = presents.lastOrNull()
            val nowNs = System.nanoTime()
            if (latest != null && latest in 1..nowNs &&
                nowNs - latest <= com.framescope.monitor.core.FPS_SAMPLE_STALE_MS * 1_000_000L) {
                val intervals = continuousPresentationIntervals(presents, lastPresentNs)
                if (intervals == null) {
                    epoch++
                    lastPresentNs = latest
                    idleTicks = 0
                    return null
                }
                val stats = computeFrameStats(intervals)
                if (stats != null) {
                    frameIntervalsNs = intervals
                    lastPresentNs = latest
                    presentationEndNs = latest
                    idleTicks = 0
                    return stats.fps to stats.frameTimeMs
                }
            }
            idleTicks++
            if (idleTicks >= 2) {
                // Try VRI (or the next SurfaceView) before abandoning the app.
                candidateIndex++
                idleTicks = 0
                lastPresentNs = Long.MIN_VALUE
            }
        }

        // No layer of this app presents frames: the BGMI lobby is still drawing
        // through the display, and the device-wide counter is the live rate.
        if (candidateIndex >= candidates.size) {
            candidates = emptyList()
            return null
        }
        return null
    }

    private fun latencies(name: String): List<Long> {
        val dump = shell("dumpsys", "SurfaceFlinger", "--latency", name)
        return parseLayerLatencies("@@@$name\n$dump").firstOrNull()?.presents.orEmpty()
    }

    /** The device-wide counter is the lobby fallback when no layer presents. */
    private fun globalFrames(): Pair<Float, Float>? {
        val dump = shell("dumpsys", "SurfaceFlinger", "--timestats", "-dump")
        val frames = FRAMES_RE.find(dump)?.groupValues?.get(1)?.toLongOrNull() ?: return null
        val now = System.currentTimeMillis()
        val previous = lastFrames
        val since = now - lastFramesAtMs
        lastFrames = frames
        lastFramesAtMs = now
        if (previous < 0L || frames < previous || since !in 500L..3_000L) return null
        val fps = (frames - previous) * 1_000f / since
        return fps.takeIf { it in 20f..500f }?.let { it to (1000f / it) }
    }

    private fun shell(vararg command: String): String = boundedDaemonCommand(*command)

    companion object {
        private val FRAMES_RE = Regex("""totalFrames\s*=\s*(\d+)""")
    }
}


/** Drain output concurrently so a full pipe cannot bypass the process timeout. */
internal fun boundedDaemonCommand(vararg command: String): String = runCatching {
    val process = ProcessBuilder(*command).redirectErrorStream(true).start()
    val output = StringBuilder()
    val reader = Thread {
        runCatching {
            process.inputStream.bufferedReader().use { stream ->
                val buffer = CharArray(4096)
                while (true) {
                    val count = stream.read(buffer)
                    if (count < 0) break
                    synchronized(output) {
                        if (output.length < 262144) {
                            output.append(buffer, 0, minOf(count, 262144 - output.length))
                        }
                    }
                }
            }
        }
    }.apply { isDaemon = true; start() }
    try {
        if (!process.waitFor(2, TimeUnit.SECONDS)) {
            process.destroyForcibly()
            ""
        } else {
            reader.join(500)
            synchronized(output) { output.toString() }
        }
    } finally {
        process.destroyForcibly()
        runCatching { process.inputStream.close() }
        runCatching { process.outputStream.close() }
        runCatching { process.errorStream.close() }
    }
}.getOrDefault("")


/** Null indicates that the producer cannot establish continuity with the previous batch. */
internal fun continuousPresentationIntervals(presents: List<Long>, previous: Long): List<Long>? {
    if (previous <= 0 || presents.isEmpty()) return null
    val start = presents.indexOf(previous)
    if (start < 0) return null
    val intervals = ArrayList<Long>(presents.lastIndex - start)
    for (index in start + 1..presents.lastIndex) {
        val current = presents[index]
        if (current == Long.MAX_VALUE || current <= presents[index - 1]) return null
        intervals.add(current - presents[index - 1])
    }
    return intervals
}


internal class UnavailableProbe {
    private var retryAt = 0L

    fun <T : Any> read(now: Long, probe: () -> T?): T? {
        if (now < retryAt) return null
        return probe().also { retryAt = if (it == null) now + 10_000L else 0L }
    }
}
