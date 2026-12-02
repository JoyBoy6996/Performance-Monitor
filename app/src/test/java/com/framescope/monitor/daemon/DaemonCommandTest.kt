package com.framescope.monitor.daemon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DaemonCommandTest {
    @Test
    fun capturesCompletedCommandOutput() {
        assertEquals("ready", boundedDaemonCommand("sh", "-c", "printf ready"))
    }

    @Test(timeout = 6000)
    fun terminatesACommandThatNeverClosesItsOutput() {
        val started = System.nanoTime()
        assertEquals("", boundedDaemonCommand("sh", "-c", "exec sleep 20"))
        assertTrue((System.nanoTime() - started) / 1_000_000 < 5000)
    }
}
