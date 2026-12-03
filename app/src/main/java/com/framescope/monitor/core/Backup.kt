package com.framescope.monitor.core

import android.content.Context
import com.framescope.monitor.metrics.SessionStore
import com.framescope.monitor.metrics.SessionImportCounts
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * A portable file containing session history and user preferences.
 *
 * It exists so the app never has to be uninstalled to be replaced. Export it before an update,
 * import it afterwards, and the history survives.
 */
object Backup {

    const val FILE_NAME = "framescope-backup.json"
    private const val VERSION = 1

    /** Writes the backup into the cache directory and returns the file. */
    fun export(context: Context, store: SessionStore, settings: AppSettings): File {
        val sessions = JSONArray()
        store.sessions.value.forEach { sessions.put(JSONObject(store.toJson(it))) }
        val payload = JSONObject().apply {
            put("version", VERSION)
            put("exportedAt", System.currentTimeMillis())
            put("settings", settings.exportAll())
            put("sessions", sessions)
        }
        val directory = File(context.cacheDir, "backups").apply { mkdirs() }
        val file = File(directory, FILE_NAME)
        file.writeText(payload.toString())
        return file
    }

    enum class SettingsRestore { ABSENT, APPLIED, FAILED }

    data class RestoreResult(
        val parsed: Int,
        val rejected: Int,
        val committed: SessionImportCounts,
        val settings: SettingsRestore
    )

    /**
     * Parsed counts valid entries, including duplicate IDs. Only committed inserts and
     * replacements modify SQLite. Retention prunes incoming rows without deleting history.
     */
    suspend fun import(text: String, store: SessionStore, settings: AppSettings): RestoreResult {
        val payload = JSONObject(text)
        if (payload.has("version")) {
            val version = payload.opt("version")
            require(version is Number && version.toDouble() == VERSION.toDouble()) { "Unsupported backup version" }
        }
        require(payload.has("sessions") || payload.has("settings")) { "Invalid backup format" }
        val sessions = if (payload.has("sessions")) {
            requireNotNull(payload.optJSONArray("sessions")) { "Invalid session list" }
        } else JSONArray()
        val preferences = if (payload.has("settings")) {
            requireNotNull(payload.optJSONObject("settings")) { "Invalid settings format" }
        } else null
        val applySettings = preferences?.let { runCatching { settings.prepareImport(it) }.getOrNull() }
        val records = (0 until sessions.length()).mapNotNull { index ->
            runCatching { store.recordFromJson(sessions.getJSONObject(index).toString()) }.getOrNull()
        }
        val committed = if (records.isEmpty()) SessionImportCounts() else store.importRecords(records).await()
        val settingsResult = when {
            preferences == null -> SettingsRestore.ABSENT
            applySettings == null -> SettingsRestore.FAILED
            runCatching { applySettings() }.isSuccess -> SettingsRestore.APPLIED
            else -> SettingsRestore.FAILED
        }
        return RestoreResult(records.size, sessions.length() - records.size, committed, settingsResult)
    }
}
