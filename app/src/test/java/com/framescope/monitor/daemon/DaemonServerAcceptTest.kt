package com.framescope.monitor.daemon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.net.InetAddress
import java.net.Socket

/** A token-holding peer gets the real loopback stream. */
@RunWith(RobolectricTestRunner::class)
class DaemonServerAcceptTest {

    @Test
    fun `a correct token is accepted and one frame is streamed`() {
        val port = 27_912
        val frame = DaemonFrame(timestampMs = 1L, fps = 120f, frameTimeMs = 8.3f)
        val server = DaemonServer(
            port = port,
            token = "correct-token",
            telemetry = object : TelemetrySource {
                override fun collect() = frame
            },
            intervalMs = 50L
        )
        server.start()
        try {
            Socket(InetAddress.getByName("127.0.0.1"), port).use { socket ->
                socket.soTimeout = 3_000
                val writer = socket.getOutputStream().bufferedWriter()
                val reader = socket.getInputStream().bufferedReader()
                writer.write("${DaemonProtocol.AUTH_PREFIX}correct-token")
                writer.newLine()
                writer.flush()
                assertEquals(DaemonProtocol.OK, reader.readLine())
                val decoded = DaemonProtocol.decode(reader.readLine())!!
                assertEquals(120f, decoded.fps!!, 0.01f)
                assertEquals(8.3f, decoded.frameTimeMs!!, 0.01f)
                assertTrue(decoded.timestampMs == 1L)
            }
        } finally {
            server.stop()
        }
    }
}
