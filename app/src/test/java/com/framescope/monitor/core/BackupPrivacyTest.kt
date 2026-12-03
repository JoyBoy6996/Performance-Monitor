package com.framescope.monitor.core

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.framescope.monitor.metrics.SessionStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class BackupPrivacyTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val token = "a1".repeat(32)

    @Test fun upgradeKeepsLocalCredentialsButPortableExportExcludesThem() {
        val legacy = context.getSharedPreferences("framescope", Context.MODE_PRIVATE)
        legacy.edit().putString("daemon_token", token).putInt("daemon_port", 29000)
            .putBoolean("daemon_paired", true).putBoolean("setup_completed", true)
            .putInt("fps_threshold", 90).putString("unknown_credential", "keep out").commit()
        val settings = AppSettings(context)
        assertTrue(settings.daemonPaired.value)
        assertTrue(settings.setupCompleted.value)
        assertEquals(29000, settings.daemonPort.value)
        assertEquals(token, settings.daemonToken.value)
        assertFalse(legacy.contains("daemon_token"))
        val text = Backup.export(context, SessionStore(context), settings).readText()
        assertFalse(text.contains(token))
        assertFalse(text.contains("daemon_"))
        assertFalse(text.contains("unknown_credential"))
        assertFalse(text.contains("setup_completed"))
        assertTrue(text.contains("fps_threshold"))
    }

    @Test fun portableLegacyRestoreCannotActivateAnotherDevicesHelper() = runBlocking {
        val settings = AppSettings(context)
        val result = Backup.import(
            """{"sessions":[{"id":"old"}],"settings":{"daemon_token":{"t":"s","v":"$token"},
            "setup_completed":{"t":"b","v":true},"daemon_paired":{"t":"b","v":true},
            "fps_threshold":{"t":"i","v":90}}}""",
            SessionStore(context), settings
        )
        assertEquals(1, result.committed.inserted)
        assertEquals(Backup.SettingsRestore.APPLIED, result.settings)
        assertEquals("", settings.daemonToken.value)
        assertFalse(settings.setupCompleted.value)
        assertFalse(settings.daemonPaired.value)
        assertEquals(90, settings.fpsThreshold.value)
    }

    @Test fun restoreScrubsLegacyConnectionKeysAndLeavesUserPreferences() {
        val legacy = context.getSharedPreferences("framescope", Context.MODE_PRIVATE)
        legacy.edit().putString("daemon_token", token).putBoolean("daemon_paired", true)
            .putBoolean("setup_completed", true).putInt("fps_threshold", 120).commit()
        AppSettings.removeLegacyConnectionSettings(legacy)
        val settings = AppSettings(context)
        assertEquals("", settings.daemonToken.value)
        assertFalse(settings.daemonPaired.value)
        assertEquals(120, settings.fpsThreshold.value)
    }

    @Test fun preBackupMigrationDoesNotRequireApplicationStartup() {
        val portable = context.getSharedPreferences(AppSettings.PORTABLE_PREFS, Context.MODE_PRIVATE)
        val local = context.getSharedPreferences(AppSettings.DEVICE_PREFS, Context.MODE_PRIVATE)
        portable.edit().putString("daemon_token", token).putInt("fps_threshold", 120).commit()
        assertTrue(AppSettings.migrateLegacyConnectionSettings(portable, local))
        assertFalse(portable.contains("daemon_token"))
        assertEquals(token, local.getString("daemon_token", null))
        assertEquals(120, portable.getInt("fps_threshold", 0))
    }

    @Test fun malformedLegacyCredentialValuesFailClosed() {
        val legacy = context.getSharedPreferences("framescope", Context.MODE_PRIVATE)
        legacy.edit().putBoolean("daemon_token", true).putString("daemon_port", "29000")
            .putString("daemon_paired", "true").commit()
        val settings = AppSettings(context)
        assertEquals("", settings.daemonToken.value)
        assertEquals(27910, settings.daemonPort.value)
        assertFalse(settings.daemonPaired.value)
        assertFalse(legacy.contains("daemon_token"))
    }

    @Test fun sessionDiagnosticsAreRedactedThroughJsonRoundTrip() {
        val store = SessionStore(context)
        val record = store.recordFromJson("""{"id":"old","fpsSeries":[59.75]}""").copy(
            shellLogs = "shell_uid=2000\nAUTH $token\npairing_code=123456\nrsa_private_pkcs8=fixture"
        )
        val serialized = store.toJson(record)
        assertFalse(serialized.contains(token))
        assertFalse(serialized.contains("123456"))
        assertFalse(serialized.contains("fixture"))
        assertEquals(listOf(59.75f), store.recordFromJson(serialized).fpsSeries)
        assertEquals("shell_uid=2000", ShellLogs.head(record.shellLogs))
    }

    @Test fun androidBackupRulesAllowOnlyPortablePreferences() {
        for (name in listOf("backup_rules", "data_extraction_rules")) {
            val xml = DocumentBuilderFactory.newInstance().newDocumentBuilder()
                .parse(File("src/main/res/xml/$name.xml"))
            val includes = xml.getElementsByTagName("include")
            assertEquals(if (name == "backup_rules") 1 else 2, includes.length)
            for (index in 0 until includes.length) {
                val include = includes.item(index) as Element
                assertEquals("sharedpref", include.getAttribute("domain"))
                assertEquals("framescope.xml", include.getAttribute("path"))
            }
        }
        val paths = File("src/main/res/xml/file_paths.xml").readText()
        assertFalse(paths.contains("path=\".\""))
    }
}
