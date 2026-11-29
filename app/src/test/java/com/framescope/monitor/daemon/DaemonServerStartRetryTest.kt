package com.framescope.monitor.daemon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket

/** A taken port must not permanently poison a daemon server instance. */
@RunWith(RobolectricTestRunner::class)
class DaemonServerStartRetryTest {

    @Test
    fun `a port conflict can be retried after the port is freed`() {
        val port = 27_915
        val blocker = ServerSocket(port, 1, InetAddress.getByName("127.0.0.1"))
        val server = DaemonServer(
            port = port,
            token = "retry-token",
            telemetry = object : TelemetrySource {
                override fun collect() = DaemonFrame(timestampMs = 1L, fps = 120f)
            },
            intervalMs = 50L
        )

        assertTrue(runCatching { server.start() }.isFailure)

        blocker.close()
        server.start()
        try {
            Socket(InetAddress.getByName("127.0.0.1"), port).use { socket ->
                socket.soTimeout = 3_000
                val writer = socket.getOutputStream().bufferedWriter()
                val reader = socket.getInputStream().bufferedReader()
                writer.write("${DaemonProtocol.AUTH_PREFIX}retry-token")
                writer.newLine()
                writer.flush()
                // OK must arrive before the first telemetry frame.
                assertEquals(DaemonProtocol.OK, reader.readLine())
                assertTrue(DaemonProtocol.decode(reader.readLine()) != null)
            }
        } finally {
            server.stop()
        }
    }

    @Test
    fun `stopping the server closes an authenticated client socket`() {
        val port = 27_916
        val server = DaemonServer(
            port = port,
            token = "stop-token",
            telemetry = object : TelemetrySource {
                override fun collect() = DaemonFrame(timestampMs = 1L, fps = 120f)
            },
            intervalMs = 500L
        )
        server.start()
        val socket = Socket(InetAddress.getByName("127.0.0.1"), port)
        try {
            socket.soTimeout = 3_000
            val writer = socket.getOutputStream().bufferedWriter()
            val reader = socket.getInputStream().bufferedReader()
            writer.write("${DaemonProtocol.AUTH_PREFIX}stop-token")
            writer.newLine()
            writer.flush()
            assertEquals(DaemonProtocol.OK, reader.readLine())

            server.stop()

            var closed = false
            repeat(5) {
                if (reader.readLine() == null) closed = true
            }
            assertTrue("the client socket stayed open after stop()", closed)
        } finally {
            server.stop()
            runCatching { socket.close() }
        }
    }
}
