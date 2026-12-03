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

    @Test
    fun `idle server stops probing and a new subscription resumes without another collector`() {
        val loopback = java.net.InetAddress.getByName("127.0.0.1")
        val port = java.net.ServerSocket(0, 1, loopback).use { it.localPort }
        val polls = java.util.concurrent.atomic.AtomicInteger()
        val closes = java.util.concurrent.atomic.AtomicInteger()
        val server = DaemonServer(port, "token", telemetry = object : TelemetrySource {
            override fun collect(): DaemonFrame = DaemonFrame(timestampMs = polls.incrementAndGet().toLong())
            override fun close() { closes.incrementAndGet() }
        }, intervalMs = 25)
        val client = DaemonMetricsClient()
        server.start()
        try {
            assertEquals(0, polls.get())
            client.start(port, "token")
            client.start(port, "token")
            assertTrue(waitFor { client.frame.value != null })
            client.stop()
            assertTrue(waitFor { closes.get() == 1 })
            val idleCount = polls.get()
            assertEquals(null, client.frame.value)
            client.start(port, "token")
            assertTrue(waitFor { client.frame.value != null && polls.get() > idleCount })
            assertEquals(1, closes.get())
        } finally {
            client.stop()
            server.stop()
        }
    }

    @Test
    fun `an endpoint without proof never receives the authentication token`() {
        val loopback = java.net.InetAddress.getByName("127.0.0.1")
        val client = DaemonMetricsClient()
        java.net.ServerSocket(0, 1, loopback).use { listener ->
            listener.soTimeout = 3_000
            client.start(listener.localPort, "token")
            try {
                listener.accept().use { socket ->
                    socket.soTimeout = 3_000
                    val reader = socket.getInputStream().bufferedReader()
                    assertTrue(reader.readLine().startsWith(DaemonProtocol.PROVE_PREFIX))
                    socket.getOutputStream().write("ERR\n".toByteArray(Charsets.US_ASCII))
                    assertEquals(null, reader.readLine())
                    assertEquals(HelperConnection.AUTHENTICATION_FAILED, client.connection.value)
                }
            } finally {
                client.stop()
            }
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
