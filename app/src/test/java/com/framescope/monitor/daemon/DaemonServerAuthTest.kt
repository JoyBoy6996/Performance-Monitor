package com.framescope.monitor.daemon

import org.junit.Assert.assertEquals
import org.junit.Test
import java.net.InetAddress
import java.net.Socket

/** A loopback client without the token gets no telemetry at all. */
class DaemonServerAuthTest {

    @Test
    fun `a wrong token is rejected before any frame is sent`() {
        val port = 27_911
        val server = DaemonServer(port, "correct-token", intervalMs = 50L)
        server.start()
        try {
            Socket(InetAddress.getByName("127.0.0.1"), port).use { socket ->
                socket.soTimeout = 2_000
                val writer = socket.getOutputStream().bufferedWriter()
                writer.write("${DaemonProtocol.AUTH_PREFIX}wrong-token")
                writer.newLine()
                writer.flush()
                assertEquals(DaemonProtocol.ERROR, socket.getInputStream().bufferedReader().readLine())
            }
        } finally {
            server.stop()
        }
    }
}
