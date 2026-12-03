package com.framescope.monitor.daemon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The bootstrap stays inside the installed APK and survives the ADB socket. */
class DaemonLaunchTest {

    private val token = "0123456789abcdef".repeat(4)

    @Test
    fun `the command launches the APK class detached from adb`() {
        val command = DaemonLaunch.command(27_910, token)
        assertTrue(command.contains("pm path com.qstats.fpsmonitor"))
        assertTrue(command.contains("/system/bin/app_process"))
        assertTrue(command.contains("com.qstats.fpsmonitor.daemon.QstatsDaemonMain"))
        assertTrue(command.contains("--port 27910"))
        assertTrue(command.contains("--token $token"))
        assertTrue(command.contains("trap '' HUP"))
        assertTrue(command.contains("</dev/null"))
        assertTrue(command.contains("/data/local/tmp/qstats_daemon_27910.log"))
    }

    @Test
    fun `submission does not depend on the launcher's transient pid`() {
        val command = DaemonLaunch.command(27_910, token)
        assertTrue(command.contains("command -v nohup"))
        assertTrue(command.contains("command -v setsid"))
        assertTrue(command.endsWith("echo ${DaemonLaunch.LAUNCHED}"))
        assertFalse(command.contains("kill -0"))
    }

    @Test
    fun `the command has no socket path and no latency clear`() {
        val command = DaemonLaunch.command(27_910, token)
        assertFalse(command.contains("latency-clear"))
        assertFalse(command.contains("abstract"))
    }

    @Test
    fun `each launch gets a fresh 256 bit token`() {
        val first = DaemonLaunch.newToken()
        val second = DaemonLaunch.newToken()
        assertEquals(64, first.length)
        assertNotEquals(first, second)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `a short token is refused`() {
        DaemonLaunch.command(27_910, "abc")
    }
}
