package com.framescope.monitor.core

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONObject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class OverlayStyle { PILL, COMPACT, CLASSIC, DETAILED, RTSS }
enum class ThemeMode { SYSTEM, LIGHT, DARK }

/** A single persisted setting exposed as a [StateFlow]. */
class Pref<T> internal constructor(
    private val sp: SharedPreferences,
    internal val key: String,
    private val default: T
) {
    private val _flow = MutableStateFlow(read(sp, key, default))
    val flow: StateFlow<T> = _flow.asStateFlow()

    var value: T
        get() = _flow.value
        set(v) {
            _flow.value = v
            write(sp, key, v)
        }

    fun reset() {
        value = default
    }

    /** Re-reads the stored value, used after a backup is restored. */
    fun reload() {
        _flow.value = read(sp, key, default)
    }

    companion object {
        @Suppress("UNCHECKED_CAST")
        internal fun <T> read(sp: SharedPreferences, key: String, default: T): T = when (default) {
            is Boolean -> sp.getBoolean(key, default) as T
            is Int -> sp.getInt(key, default) as T
            is Float -> sp.getFloat(key, default) as T
            is Long -> sp.getLong(key, default) as T
            is String -> (sp.getString(key, default) ?: default) as T
            else -> default
        }

        internal fun <T> write(sp: SharedPreferences, key: String, value: T) {
            when (value) {
                is Boolean -> sp.edit().putBoolean(key, value).apply()
                is Int -> sp.edit().putInt(key, value).apply()
                is Float -> sp.edit().putFloat(key, value).apply()
                is Long -> sp.edit().putLong(key, value).apply()
                is String -> sp.edit().putString(key, value).apply()
                else -> Unit
            }
        }
    }
}

/** All app settings, backed by SharedPreferences. */
class AppSettings(context: Context) {

    private val sp = context.getSharedPreferences(PORTABLE_PREFS, Context.MODE_PRIVATE)
    private val local = context.getSharedPreferences(DEVICE_PREFS, Context.MODE_PRIVATE).also {
        migrateLegacyConnectionSettings(sp, it)
    }

    /**
     * The master switch for the measurement.
     *
     * With it off nothing is sampled and no overlay is drawn, so the app costs
     * nothing and the user can tell at a glance that it is not running.
     */
    val measurementEnabled = Pref(sp, "measurement_enabled", true)

    /**
     * True after either Shizuku or the local ADB bridge answered a real command.
     *
     * The setup is a one-time thing: the phone remembers the key, so the app
     * must not ask for the setup again after the first success.
     */
    val setupCompleted = Pref(local, "setup_completed", false)

    /**
     * The phone stays paired to Qstats' own ADB key after the first Wireless
     * Debugging setup. A reboot only needs "Start Daemon", never a new pairing.
     */
    val daemonPaired = Pref(local, "daemon_paired", false)
    val daemonPort = Pref(local, "daemon_port", 27910)
    val daemonToken = Pref(local, "daemon_token", "")
    internal val daemonRequiresProof = Pref(local, "daemon_requires_proof", false)

    internal fun saveDaemonConnection(port: Int, token: String) {
        require(port in 1024..65535 && TOKEN.matches(token)) { "Invalid helper credentials" }
        check(local.edit().putInt("daemon_port", port).putString("daemon_token", token)
            .putBoolean("daemon_requires_proof", true).commit()) { "Helper credentials could not be saved" }
        daemonPort.reload()
        daemonRequiresProof.reload()
        daemonToken.reload()
    }

    val overlayEnabled = Pref(sp, "overlay_enabled", false)
    val overlayStyle = Pref(sp, "overlay_style", OverlayStyle.CLASSIC.name)
    val overlayRows = Pref(sp, "overlay_rows", "FPS,FRAME,CPU,GPU,TEMP,HEAT,BAT,MEM")
    val overlayOpacity = Pref(sp, "overlay_opacity", 0.88f)
    val overlayScale = Pref(sp, "overlay_scale", 1.0f)
    val overlayX = Pref(sp, "overlay_x", 0.03f)
    val overlayY = Pref(sp, "overlay_y", 0.14f)
    val overlayShowGraph = Pref(sp, "overlay_graph", true)
    val overlayGraphHeight = Pref(sp, "overlay_graph_h", 54)
    val overlayClickThrough = Pref(sp, "overlay_click_through", false)

    /**
     * Scene-style control: tapping the Pill starts or stops a recording.
     * Kept optional so a user who wants pure pass-through can still disable touches.
     */
    val overlayPillTapToRecord = Pref(sp, "overlay_pill_tap_record", true)

    val protectBankApps = Pref(sp, "protect_bank_apps", true)
    val protectedApps = Pref(sp, "protected_apps", "")

    /**
     * The metric cards the dashboard shows.
     *
     * The list is a set of keys, so a card that is removed from the app does not
     * take the choice of the user with it.
     */
    val dashboardCards = Pref(sp, "dashboard_cards", "fps,cpu,gpu,temp,ram,power")

    /** The graphs the dashboard shows, in the same way. */
    val dashboardGraphs = Pref(sp, "dashboard_graphs", "fps,frame,cpu,gpu,temp,ram")

    val fpsThreshold = Pref(sp, "fps_threshold", 45)
    val sampleIntervalMs = Pref(sp, "sample_interval", 400)
    val monitorWhileBackground = Pref(sp, "monitor_background", true)

    val themeMode = Pref(sp, "theme_mode", ThemeMode.SYSTEM.name)
    val dynamicColor = Pref(sp, "dynamic_color", true)

    fun protectedPackages(): Set<String> =
        protectedApps.value.split(",").map { it.trim() }.filter { it.isNotEmpty() }.toSet()

    fun setProtectedPackages(packages: Set<String>) {
        protectedApps.value = packages.joinToString(",")
    }

    /**
     * Every stored preference as JSON, with the type of each value kept intact so a backup
     * restores floats as floats and not as doubles.
     */
    fun exportAll(): JSONObject {
        val out = JSONObject()
        val portableKeys = allPrefs().mapTo(hashSetOf()) { it.key }
        sp.all.forEach { (key, value) ->
            if (key !in portableKeys) return@forEach
            val entry = JSONObject()
            when (value) {
                is Boolean -> { entry.put("t", "b"); entry.put("v", value) }
                is Int -> { entry.put("t", "i"); entry.put("v", value) }
                is Float -> { entry.put("t", "f"); entry.put("v", value.toDouble()) }
                is Long -> { entry.put("t", "l"); entry.put("v", value) }
                is String -> { entry.put("t", "s"); entry.put("v", value) }
                else -> return@forEach
            }
            out.put(key, entry)
        }
        return out
    }

    /** Restores preferences produced by [exportAll] and refreshes the live values. */
    fun importAll(json: JSONObject) = prepareImport(json).invoke()

    internal fun prepareImport(json: JSONObject): () -> Unit {
        val editor = sp.edit()
        json.keys().forEach { key ->
            val pref = allPrefs().firstOrNull { it.key == key } ?: return@forEach
            val entry = requireNotNull(json.optJSONObject(key)) { "Invalid preference entry" }
            val expected = when (pref.value) {
                is Boolean -> "b"
                is Int -> "i"
                is Float -> "f"
                is Long -> "l"
                is String -> "s"
                else -> return@forEach
            }
            require(entry.optString("t") == expected) { "Invalid preference type for $key" }
            val value = entry.opt("v")
            require(when (expected) {
                "b" -> value is Boolean
                "i" -> value is Int
                "l" -> value is Int || value is Long
                "f" -> value is Number && value.toFloat().isFinite()
                "s" -> value is String
                else -> false
            }) { "Invalid preference value for $key" }
            when (expected) {
                "b" -> editor.putBoolean(key, value as Boolean)
                "i" -> editor.putInt(key, value as Int)
                "f" -> editor.putFloat(key, (value as Number).toFloat())
                "l" -> editor.putLong(key, (value as Number).toLong())
                "s" -> editor.putString(key, value as String)
            }
        }
        return {
            check(editor.commit()) { "Settings could not be saved" }
            refresh()
        }
    }

    /** Re-reads every setting from disk, so a restored backup takes effect at once. */
    fun refresh() {
        allPrefs().forEach { it.reload() }
    }

    private fun allPrefs(): List<Pref<*>> = listOf(
        overlayEnabled, overlayStyle, overlayRows, overlayOpacity, overlayScale,
        overlayX, overlayY, overlayShowGraph, overlayGraphHeight, overlayClickThrough,
        overlayPillTapToRecord,
        protectBankApps, protectedApps,
        dashboardCards, dashboardGraphs,
        fpsThreshold, sampleIntervalMs, monitorWhileBackground,
        measurementEnabled,
        themeMode, dynamicColor
    )

    companion object {
        internal const val PORTABLE_PREFS = "framescope"
        internal const val DEVICE_PREFS = "framescope_device"
        private val LOCAL_KEYS = listOf("setup_completed", "daemon_paired", "daemon_port", "daemon_token", "daemon_requires_proof")
        private val TOKEN = Regex("[0-9a-fA-F]{64}")

        @Synchronized
        internal fun migrateLegacyConnectionSettings(prefs: SharedPreferences, device: SharedPreferences): Boolean {
            val values = prefs.all
            if (LOCAL_KEYS.none(values::containsKey)) return true
            // Keep the local copy if upgrading is interrupted after its commit.
            val write = device.edit()
            LOCAL_KEYS.filterNot(device::contains).forEach { key ->
                when (key) {
                    "daemon_port" -> (values[key] as? Int)?.takeIf { it in 1024..65535 }
                        ?.let { write.putInt(key, it) }
                    "daemon_token" -> (values[key] as? String)?.takeIf(TOKEN::matches)
                        ?.let { write.putString(key, it) }
                    "setup_completed", "daemon_paired" -> (values[key] as? Boolean)?.let { write.putBoolean(key, it) }
                }
            }
            return write.commit() && removeLegacyConnectionSettings(prefs)
        }

        internal fun removeLegacyConnectionSettings(prefs: SharedPreferences): Boolean {
            val editor = prefs.edit()
            LOCAL_KEYS.forEach(editor::remove)
            return editor.commit()
        }
    }
}
