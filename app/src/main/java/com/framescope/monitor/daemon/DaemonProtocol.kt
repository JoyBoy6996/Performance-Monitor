package com.framescope.monitor.daemon

import org.json.JSONArray
import org.json.JSONObject

/**
 * Newline-delimited JSON between the shell daemon and the app.
 *
 * The socket is bound to loopback and gated by a random token. The payload is
 * deliberately small so two to four samples a second cost almost nothing.
 */
internal object DaemonProtocol {
    const val HEALTH_AUTH_PREFIX = "HEALTH_AUTH "
    const val VERSION = 2
    const val AUTH_PREFIX = "AUTH "
    const val OK = "OK"
    const val ERROR = "ERR"
    const val PING = "PING"
    const val STOP = "STOP"

    fun encode(frame: DaemonFrame): String = JSONObject().apply {
        put("intervals_ns", JSONArray(frame.frameIntervalsNs))
        put("producer", frame.producerId)
        put("sequence", frame.sequence)
        put("epoch", frame.epoch)
        put("layer", frame.layer)
        put("present_end_ns", frame.presentationEndNs)
        put("elapsed_ms", frame.capturedElapsedMs)
        put("t", frame.timestampMs)
        put("pkg", frame.foregroundPackage)
        putFloat("fps", frame.fps)
        putFloat("ft", frame.frameTimeMs)
        if (frame.sampleAgeMs > 0L) put("age", frame.sampleAgeMs)
        putFloat("cpu", frame.cpuPercent)
        putFloats("cores", frame.coreLoads)
        putInts("freqs", frame.coreFreqMHz)
        putFloat("gpu", frame.gpuPercent)
        putInt("gclk", frame.gpuFreqMHz)
        putFloat("temp", frame.thermalMaxC)
        putFloat("power", frame.batteryPowerW)
        putInt("ram", frame.ramPercent)
        val threads = JSONArray()
        frame.topThreads.forEach { thread ->
            threads.put(JSONObject().put("n", thread.name).put("p", thread.percent.toDouble()))
        }
        put("threads", threads)
    }.toString()

    fun decode(line: String): DaemonFrame? = runCatching {
        val obj = JSONObject(line)
        DaemonFrame(
            frameIntervalsNs = obj.optJSONArray("intervals_ns")?.let { values ->
                if (values.length() > 1024) return@runCatching null
                List(values.length()) { index ->
                    val value = values.optLong(index)
                    if (value <= 0 || value == Long.MAX_VALUE) return@runCatching null
                    value
                }
            }.orEmpty(),
            producerId = obj.optString("producer", "").takeIf { it.isNotBlank() },
            sequence = obj.optLong("sequence"),
            epoch = obj.optLong("epoch"),
            layer = obj.optString("layer", "").takeIf { it.isNotBlank() },
            presentationEndNs = obj.optLong("present_end_ns"),
            capturedElapsedMs = if (obj.isNull("elapsed_ms")) null else obj.optLong("elapsed_ms", -1),
            timestampMs = obj.optLong("t", 0L),
            foregroundPackage = obj.optString("pkg").takeIf { it.isNotBlank() },
            fps = obj.optFloat("fps"),
            frameTimeMs = obj.optFloat("ft"),
            sampleAgeMs = obj.optLong("age", 0L).coerceAtLeast(0L),
            cpuPercent = obj.optFloat("cpu"),
            coreLoads = obj.optFloats("cores"),
            coreFreqMHz = obj.optInts("freqs"),
            gpuPercent = obj.optFloat("gpu"),
            gpuFreqMHz = obj.optInt("gclk"),
            thermalMaxC = obj.optFloat("temp"),
            batteryPowerW = obj.optFloat("power"),
            ramPercent = obj.optInt("ram"),
            topThreads = obj.optJSONArray("threads")?.let { array ->
                (0 until array.length()).mapNotNull { index ->
                    val thread = array.optJSONObject(index) ?: return@mapNotNull null
                    val name = thread.optString("n")
                    if (name.isBlank()) null else DaemonThread(name, thread.optDouble("p", 0.0).toFloat())
                }
            }.orEmpty()
        )
    }.getOrNull()

    private fun JSONObject.putFloat(key: String, value: Float?) {
        if (value != null && value.isFinite()) put(key, value.toDouble())
    }

    private fun JSONObject.putInt(key: String, value: Int?) {
        if (value != null && value > 0) put(key, value)
    }

    private fun JSONObject.putFloats(key: String, values: List<Float?>) {
        if (values.isEmpty()) return
        val array = JSONArray()
        values.forEach { value -> if (value != null && value.isFinite()) array.put(value.toDouble()) else array.put(JSONObject.NULL) }
        put(key, array)
    }

    private fun JSONObject.putInts(key: String, values: List<Int?>) {
        if (values.isEmpty()) return
        val array = JSONArray()
        values.forEach { value -> if (value != null && value > 0) array.put(value) else array.put(JSONObject.NULL) }
        put(key, array)
    }

    private fun JSONObject.optFloat(key: String): Float? =
        if (isNull(key)) null else optDouble(key, Double.NaN).takeIf { it.isFinite() }?.toFloat()

    private fun JSONObject.optInt(key: String): Int? =
        if (isNull(key)) null else optInt(key, -1).takeIf { it > 0 }

    private fun JSONObject.optFloats(key: String): List<Float?> {
        val array = optJSONArray(key) ?: return emptyList()
        return (0 until array.length()).map { index ->
            if (array.isNull(index)) null else array.optDouble(index, Double.NaN).takeIf { it.isFinite() }?.toFloat()
        }
    }

    private fun JSONObject.optInts(key: String): List<Int?> {
        val array = optJSONArray(key) ?: return emptyList()
        return (0 until array.length()).map { index ->
            if (array.isNull(index)) null else array.optInt(index, -1).takeIf { it > 0 }
        }
    }
}
