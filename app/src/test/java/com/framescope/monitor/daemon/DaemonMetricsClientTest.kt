package com.framescope.monitor.daemon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The app's client only accepts frames from an authenticated daemon socket. */
@RunWith(RobolectricTestRunner::class)
class DaemonMetricsClientTest {

    @Test
    fun `a daemon frame reaches the app after authentication`() {
        val port = 27_913
        val frame = DaemonFrame(timestampMs = 7L, fps = 117.5f, frameTimeMs = 8.5f)
        val server = DaemonServer(
            port = port,
            token = "token",
            telemetry = object : TelemetrySource {
                override fun collect() = frame
            },
            intervalMs = 50L
        )
        server.start()
        val client = DaemonMetricsClient()
        try {
            client.start(port, "token")
            assertTrue(waitFor { client.connected.value })
            assertTrue(waitFor { client.frame.value != null })
            assertEquals(117.5f, client.frame.value!!.fps!!, 0.01f)
        } finally {
            client.stop()
            server.stop()
        }
    }

    @Test
    fun `a wrong token never produces a frame`() {
        val port = 27_914
        val frame = DaemonFrame(timestampMs = 7L, fps = 117.5f)
        val server = DaemonServer(
            port = port,
            token = "right",
            telemetry = object : TelemetrySource {
                override fun collect() = frame
            },
            intervalMs = 50L
        )
        server.start()
        val client = DaemonMetricsClient()
        try {
            client.start(port, "wrong")
            Thread.sleep(600L)
            assertEquals(false, client.connected.value)
            assertEquals(null, client.frame.value)
        } finally {
            client.stop()
            server.stop()
        }
    }

    private fun waitFor(condition: () -> Boolean): Boolean {
        repeat(60) {
            if (condition()) return true
            Thread.sleep(50L)
        }
        return condition()
    }
}
