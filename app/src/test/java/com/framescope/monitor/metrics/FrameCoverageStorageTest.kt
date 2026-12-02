package com.framescope.monitor.metrics

import androidx.test.core.app.ApplicationProvider
import com.framescope.monitor.core.FrameCoverage
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class FrameCoverageStorageTest {
    @Test fun legacyJsonAndCoverageExportRemainReadable() {
        val store = SessionStore(ApplicationProvider.getApplicationContext())
        val legacy = store.recordFromJson("""{"id":"legacy","low1Percent":45}""")
        assertNull(legacy.frameCoverage)
        assertEquals(45f, legacy.low1Percent, 0f)
        val record = legacy.copy(frameCoverage = FrameCoverage(1, 2, 3, 4, 5, true))
        val restored = store.recordFromJson(store.toJson(record))
        assertEquals(record.frameCoverage, restored.frameCoverage)
        assertEquals(45f, restored.low1Percent, 0f)
    }
}
