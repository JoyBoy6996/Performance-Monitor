package com.framescope.monitor.metrics

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.framescope.monitor.core.AppSettings
import com.framescope.monitor.core.Backup
import com.framescope.monitor.core.FpsState
import com.framescope.monitor.core.FrameCoverage
import com.framescope.monitor.core.SystemMetrics
import kotlinx.coroutines.runBlocking
import java.io.File
import java.util.TimeZone
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class PhaseTwoSessionTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private fun checkpoint(id: String = "run") = SessionCheckpoint(
        id, "game", "Game", 1_700_000_000_000, 5000,
        listOf(SessionSample(id, 1000, 60f, 16f, 30f, 0, 35f, 80, 20,
            ordinal = 0, measuredPackage = "game", source = "TIMESTATS")),
        0, listOf(16_000_000), FrameCoverage(1, 0, 0, 16_000_000, 5_000_000_000, false), false
    )

    @Test fun durationIgnoresWallClockAndTimezoneChanges() {
        var wall = 1_700_000_000_000L
        val started = wall
        var elapsed = 10_000L
        val logger = SessionLogger(SessionStore(context), { wall }, { elapsed })
        val previous = TimeZone.getDefault()
        try {
            logger.start("game", "Game", null)
            logger.onSample(FpsState(fps = 60f, frameTimeMs = 16f, valid = true), SystemMetrics(), 60)
            wall += 3_600_000
            elapsed += 1000
            logger.onSample(FpsState(fps = 60f, frameTimeMs = 16f, valid = true), SystemMetrics(), 60)
            TimeZone.setDefault(TimeZone.getTimeZone("Asia/Kolkata"))
            wall -= 7_200_000
            elapsed += 1000
            val result = logger.stop(60)!!
            assertEquals(started, result.startedAt)
            assertEquals(2000L, result.durationMs)
            assertTrue(result.seriesTimesMs.all { it in 0L..2000L })
        } finally {
            TimeZone.setDefault(previous)
        }
    }

    @Test fun repeatedCheckpointAndRecoveryPreserveSamplesAndCoverage() {
        runBlocking {
            val store = SessionStore(context)
            val payload = checkpoint()
            store.checkpoint(payload).await()
            store.checkpoint(payload).await()
            repeat(2) {
                val recovered = SessionStore(context).sessions.value.single()
                assertTrue(recovered.interrupted)
                assertEquals(5000L, recovered.durationMs)
                assertEquals(listOf(60f), recovered.fpsSeries)
                assertEquals(listOf(16_000_000L), recovered.frameIntervalsNs)
                assertEquals(payload.coverage, recovered.frameCoverage)
                assertEquals("TIMESTATS", recovered.segments.single().source)
            }
        }
    }

    @Test fun saveFeedbackFollowsTheFinalizationTransaction() {
        runBlocking {
            val store = SessionStore(context)
            val logger = SessionLogger(store, { 10L }, { 100L })
            logger.start("game", "Game", null)
            logger.onSample(FpsState(fps = 60f, frameTimeMs = 16f, valid = true), SystemMetrics(), 60)
            context.openOrCreateDatabase("framescope_sessions.db", Context.MODE_PRIVATE, null).use {
                it.execSQL("CREATE TRIGGER reject_save BEFORE INSERT ON session_records BEGIN SELECT RAISE(ABORT, 'test save failure'); END")
            }
            assertNotNull(logger.stop(60))
            store.importRecords(emptyList()).await()
            assertEquals(RecordingSaveStatus.FAILED, logger.saveStatus.value)
            assertTrue(store.sessions.value.isEmpty())
            context.openOrCreateDatabase("framescope_sessions.db", Context.MODE_PRIVATE, null).use {
                it.execSQL("DROP TRIGGER reject_save")
            }
            logger.start("game", "Game", null)
            logger.onSample(FpsState(fps = 60f, frameTimeMs = 16f, valid = true), SystemMetrics(), 60)
            assertNotNull(logger.stop(60))
            store.importRecords(emptyList()).await()
            assertEquals(RecordingSaveStatus.SAVED, logger.saveStatus.value)
            assertEquals(1, store.sessions.value.size)
        }
    }

    @Test fun failedFirstFinalizationPreservesTailAsRecoverableCheckpoint() {
        runBlocking {
            val store = SessionStore(context)
            val batch = checkpoint()
            context.openOrCreateDatabase("framescope_sessions.db", Context.MODE_PRIVATE, null).use {
                it.execSQL("CREATE TRIGGER reject_summary BEFORE INSERT ON session_records BEGIN SELECT RAISE(ABORT, 'test summary failure'); END")
            }
            val record = store.recordFromJson("""{"id":"run","durationMs":5000}""")
            assertTrue(runCatching { store.finalizeRecording(record, batch).await() }.isFailure)
            context.openOrCreateDatabase("framescope_sessions.db", Context.MODE_PRIVATE, null).use {
                it.execSQL("DROP TRIGGER reject_summary")
            }
            val recovered = SessionStore(context).sessions.value.single()
            assertTrue(recovered.interrupted)
            assertEquals(listOf(60f), recovered.fpsSeries)
            assertEquals("run", recovered.id)
        }
    }

    @Test fun normalFinalizationAtomicallyRetiresCheckpoint() {
        runBlocking {
            val store = SessionStore(context)
            val payload = checkpoint()
            store.checkpoint(payload).await()
            val record = store.recordFromJson("""{"id":"run","durationMs":6000}""")
            store.finalizeRecording(record, payload).await()
            val restored = SessionStore(context).sessions.value.single()
            assertFalse(restored.interrupted)
            assertEquals(6000L, restored.durationMs)
        }
    }

    @Test fun legacyMigrationSkipsCorruptionAndDoesNotResurrectDeletedSessions() {
        runBlocking {
            val dir = File(context.filesDir, "sessions").apply { mkdirs() }
            File(dir, "valid.json").writeText("""{"id":"legacy","durationMs":1234,"fpsSeries":[60]}""")
            File(dir, "broken.json").writeText("{")
            val store = SessionStore(context)
            assertEquals("legacy", store.sessions.value.single().id)
            store.delete("legacy")
            store.importRecords(emptyList()).await() // Barrier for the preceding delete.
            assertTrue(File(dir, "valid.json").exists())
            assertTrue(SessionStore(context).sessions.value.isEmpty())
        }
    }

    @Test fun failedCheckpointRollsBackSamplesAndPreservesOlderCheckpoint() {
        runBlocking {
            val store = SessionStore(context)
            store.checkpoint(checkpoint()).await()
            val db = context.openOrCreateDatabase("framescope_sessions.db", Context.MODE_PRIVATE, null)
            db.use {
                it.execSQL("CREATE TRIGGER reject_checkpoint BEFORE INSERT ON session_checkpoints BEGIN SELECT RAISE(ABORT, 'test storage failure'); END")
            }
            val later = checkpoint().let { it.copy(offsetMs = 9000, samples = it.samples.map { s -> s.copy(ordinal = 1) }) }
            assertTrue(runCatching { store.checkpoint(later).await() }.isFailure)
            val recovered = SessionStore(context).sessions.value.single()
            assertEquals(5000L, recovered.durationMs)
            assertEquals(1, recovered.fpsSeries.size)
        }
    }

    @Test fun migrationFailureLeavesNoPartialImportAndRetriesAfterRestart() {
        runBlocking {
            // Create the schema, then emulate an upgrade that has not migrated JSON yet.
            SessionStore(context)
            val dir = File(context.filesDir, "sessions").apply { mkdirs() }
            File(dir, "a.json").writeText("""{"id":"first","fpsSeries":[60]}""")
            File(dir, "b.json").writeText("""{"id":"blocked","fpsSeries":[30]}""")
            context.openOrCreateDatabase("framescope_sessions.db", Context.MODE_PRIVATE, null).use {
                it.delete("session_metadata", "key = ?", arrayOf("legacy_json_migrated"))
                it.execSQL("CREATE TRIGGER reject_migration BEFORE INSERT ON session_records WHEN NEW.id = 'blocked' BEGIN SELECT RAISE(ABORT, 'test migration failure'); END")
            }
            assertTrue(SessionStore(context).sessions.value.isEmpty())
            assertEquals(2, dir.listFiles()!!.size)
            context.openOrCreateDatabase("framescope_sessions.db", Context.MODE_PRIVATE, null).use {
                it.execSQL("DROP TRIGGER reject_migration")
            }
            assertEquals(setOf("first", "blocked"), SessionStore(context).sessions.value.map { it.id }.toSet())
        }
    }

    @Test fun restartedElapsedClockDoesNotContinueInterruptedSessions() {
        runBlocking {
            val store = SessionStore(context)
            store.checkpoint(checkpoint()).await()
            val restarted = SessionStore(context)
            var elapsed = 100L
            val logger = SessionLogger(restarted, { 10L }, { elapsed })
            logger.start("game", "Game", null)
            logger.onSample(FpsState(fps = 60f, frameTimeMs = 16f, valid = true), SystemMetrics(), 60)
            elapsed += 600
            val record = logger.stop(60)!!
            assertEquals(600L, record.durationMs)
            assertNotEquals("run", record.id)
            assertTrue(record.frameIntervalsNs.isEmpty())
            val interrupted = restarted.sessions.value.first { it.id == "run" }
            assertEquals(5000L, interrupted.durationMs)
        }
    }

    @Test fun boundedSummaryMarksTruncationAndKeepsDuration() {
        val logger = SessionLogger(SessionStore(context), { 1000L }, { 100L }, summarySampleLimit = 2)
        logger.start("game", "Game", null)
        for (fps in listOf(40f, 50f, 60f)) {
            logger.onSample(FpsState(fps = fps, frameTimeMs = 16f, valid = true), SystemMetrics(), 60)
        }
        val record = logger.stop(60)!!
        assertTrue(record.sampleHistoryTruncated)
        assertEquals(50f, record.minFps, 0f)
    }

    @Test fun restoreSeparatesValidDuplicatesMalformedAndSettingsOnly() {
        runBlocking {
            val store = SessionStore(context)
            val settings = AppSettings(context)
            val first = Backup.import("""{"sessions":[{"id":"a"},{"id":"a"},42]}""", store, settings)
            assertEquals(2, first.parsed)
            assertEquals(1, first.rejected)
            assertEquals(1, first.committed.inserted)
            assertEquals(1, first.committed.duplicates)
            val repeat = Backup.import("""{"version":1,"sessions":[{"id":"a"}]}""", store, settings)
            assertEquals(1, repeat.committed.duplicates)
            val settingsOnly = Backup.import("""{"version":1,"settings":{}}""", store, settings)
            assertEquals(Backup.SettingsRestore.APPLIED, settingsOnly.settings)
            assertEquals(0, settingsOnly.committed.inserted)
            assertTrue(runCatching { Backup.import("""{"version":2,"sessions":[]}""", store, settings) }.isFailure)
        }
    }

    @Test fun malformedSettingsAreReportedSeparatelyFromCommittedSessions() {
        runBlocking {
            val store = SessionStore(context)
            val settings = AppSettings(context)
            val result = Backup.import(
                """{"version":1,"sessions":[{"id":"good"}],"settings":{"measurement_enabled":{"t":"b","v":123}}}""",
                store, settings
            )
            assertEquals(1, result.committed.inserted)
            assertEquals(Backup.SettingsRestore.FAILED, result.settings)
        }
    }

    @Test fun upgradeFromSchema15PreservesAnExistingSessionAndAddsRecovery() {
        runBlocking {
            context.openOrCreateDatabase("framescope_sessions.db", Context.MODE_PRIVATE, null).use { db ->
                db.execSQL("""
                    CREATE TABLE session_records (
                        id TEXT PRIMARY KEY, app_package TEXT, app_label TEXT, started_at INTEGER,
                        duration_ms INTEGER, avg_fps REAL, min_fps REAL, max_fps REAL, low1_percent REAL,
                        low5_percent REAL, smoothness REAL, jank_frames INTEGER, total_frames INTEGER,
                        avg_frame_time_ms REAL, max_frame_time_ms REAL, longest_frame_ms REAL, drop_seconds INTEGER,
                        fps_series TEXT, cpu_series TEXT, temp_series TEXT, battery_series TEXT, frame_time_series TEXT,
                        segments TEXT, frame_coverage TEXT, frame_intervals_ns TEXT
                    )
                """.trimIndent())
                db.execSQL("CREATE TABLE session_samples (id INTEGER PRIMARY KEY, session_id TEXT)")
                db.execSQL("INSERT INTO session_records (id, app_package, app_label, started_at, duration_ms, fps_series) VALUES ('old', 'game', 'Game', 1, 1234, '[60]')")
                db.version = 15
            }
            val existing = SessionStore(context).sessions.value.single()
            assertEquals("old", existing.id)
            assertEquals(1234L, existing.durationMs)
            assertEquals(listOf(60f), existing.fpsSeries)
            assertFalse(existing.interrupted)
            context.openOrCreateDatabase("framescope_sessions.db", Context.MODE_PRIVATE, null).use {
                assertEquals(17, it.version)
                assertTrue(it.rawQuery("SELECT * FROM session_checkpoints", null).use { cursor -> cursor.count == 0 })
            }
        }
    }

    @Test fun retentionSkipsIncomingRowsWithoutDeletingExistingHistory() {
        runBlocking {
            val store = SessionStore(context)
            val records = (1..101).map { index ->
                store.recordFromJson("""{"id":"item_$index","startedAt":$index}""")
            }
            val result = store.importRecords(records).await()
            assertEquals(100, result.inserted)
            assertEquals(1, result.retentionPruned)
            assertEquals(100, store.sessions.value.size)
            assertTrue(store.sessions.value.none { it.id == "item_1" })
        }
    }

    @Test fun transactionFailureDoesNotCommitEarlierRestoreRows() {
        runBlocking {
            val store = SessionStore(context)
            context.openOrCreateDatabase("framescope_sessions.db", Context.MODE_PRIVATE, null).use {
                it.execSQL("CREATE TRIGGER reject_import BEFORE INSERT ON session_records WHEN NEW.id = 'blocked' BEGIN SELECT RAISE(ABORT, 'test transaction failure'); END")
            }
            val records = listOf(
                store.recordFromJson("""{"id":"first","startedAt":2}"""),
                store.recordFromJson("""{"id":"blocked","startedAt":1}""")
            )
            assertTrue(runCatching { store.importRecords(records).await() }.isFailure)
            assertTrue(SessionStore(context).sessions.value.isEmpty())
        }
    }
}
