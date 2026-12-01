package com.framescope.monitor.metrics

import com.framescope.monitor.core.FPS_SAMPLE_STALE_MS
import com.framescope.monitor.core.FpsState
import com.framescope.monitor.core.MetricAvailability
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** A missed poll is held for the same app, but never past the freshness window. */
class ReadingHoldTest {

    private fun reading(ageMs: Long = 80L) = FpsState(
        fps = 120f,
        frameTimeMs = 8.3f,
        valid = true,
        availability = MetricAvailability.AVAILABLE,
        sampleAgeMs = ageMs
    )

    @Test
    fun `a missed poll of the same app keeps the real source`() {
        val hold = ReadingHold()
        hold.publish(reading(), "com.example.game", 1_000L)
        val carried = hold.onFailedPoll("com.example.game", 1_200L, 9_000_000L)
        assertNotNull(carried)
        assertEquals(120f, carried!!.fps)
        assertEquals(280L, carried.sampleAgeMs)
    }

    @Test
    fun `the hold ends when three polls failed and the sample is old`() {
        val hold = ReadingHold()
        hold.publish(reading(), "com.example.game", 1_000L)
        repeat(3) { index ->
            assertNotNull(hold.onFailedPoll("com.example.game", 1_000L + index * 100L, 0L))
        }
        assertNull(
            hold.onFailedPoll(
                "com.example.game",
                1_000L + FPS_SAMPLE_STALE_MS + 1L,
                0L
            )
        )
    }

    @Test
    fun `a younger sample is still held after three polls`() {
        val hold = ReadingHold()
        hold.publish(reading(), "com.example.game", 1_000L)
        repeat(3) { index ->
            assertNotNull(hold.onFailedPoll("com.example.game", 1_000L + index * 100L, 0L))
        }
        assertNotNull(hold.onFailedPoll("com.example.game", 1_100L, 0L))
    }

    @Test
    fun `first failed poll expires an already old sample`() {
        val hold = ReadingHold()
        hold.publish(reading(), "com.example.game", 1_000L)
        assertNull(hold.onFailedPoll("com.example.game", 1_000L + FPS_SAMPLE_STALE_MS, 0L))
    }

    @Test
    fun `changing the app clears the hold at once`() {
        val hold = ReadingHold()
        hold.publish(reading(), "com.example.game", 1_000L)
        assertNull(hold.onFailedPoll("com.example.launcher", 1_100L, 0L))
    }
}
