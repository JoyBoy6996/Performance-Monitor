package com.framescope.monitor.daemon

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The bootstrap stays inside the installed APK and survives the ADB socket. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class DaemonLaunchTest {

    private val token = "0123456789abcdef".repeat(4)

    private val script by lazy {
        ApplicationProvider.getApplicationContext<Application>().assets.open("up.sh")
            .bufferedReader().use { it.readText() }
    }

    private fun command(token: String = this.token) =
        DaemonLaunch.command(script, 27_910, token, "com.qstats.fpsmonitor", null)

    @Test
    fun `the command launches the APK class detached from adb`() {
        val command = command()
        assertTrue(command.startsWith("set -- 27910 $token com.qstats.fpsmonitor ''\n"))
        assertTrue(command.contains("/system/bin/app_process"))
        assertTrue(command.contains("com.qstats.fpsmonitor.daemon.QstatsDaemonMain"))
        assertTrue(command.contains("--startup-lease"))
        assertTrue(command.contains("trap '' HUP"))
        assertTrue(command.contains("< /dev/null"))
        assertTrue(command.contains("/data/local/tmp/qstats_daemon_"))
    }

    @Test
    fun `submission does not depend on the launcher's transient pid`() {
        val command = command()
        assertTrue(command.contains("command -v nohup"))
        assertTrue(command.contains("command -v setsid"))
        assertTrue(command.trimEnd().endsWith("echo ${DaemonLaunch.LAUNCHED}"))
        assertFalse(command.contains("kill -0"))
    }

    @Test
    fun `the command has no socket path and no latency clear`() {
        val command = command()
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
        command("abc")
    }
}
