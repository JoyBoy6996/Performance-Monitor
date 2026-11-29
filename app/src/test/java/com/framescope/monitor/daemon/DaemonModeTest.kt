package com.framescope.monitor.daemon

import org.junit.Assert.assertEquals
import org.junit.Test

/** Losing the daemon must fall back to the old Basic path, not break the app. */
class DaemonModeTest {

    @Test
    fun `a connected daemon upgrades the badge`() {
        assertEquals(
            "Mode: Shell Daemon (UID 2000)",
            shellModeLabel(shellModeFor(true))
        )
    }

    @Test
    fun `a missing daemon keeps Basic mode`() {
        assertEquals("Mode: Basic", shellModeLabel(shellModeFor(false)))
    }
}
