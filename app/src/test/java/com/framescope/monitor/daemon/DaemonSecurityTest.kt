package com.framescope.monitor.daemon

import com.framescope.monitor.adb.isLocalAdbAdvertisement
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import android.app.Application
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class DaemonSecurityTest {
    private val loopback = InetAddress.getByName("127.0.0.1")
    private val token = "13".repeat(32)

    @Test fun remoteAdvertisementDoesNotSelectALoopbackPort() {
        val local = InetAddress.getByName("192.0.2.8")
        val remote = InetAddress.getByName("192.0.2.9")
        assertTrue(isLocalAdbAdvertisement(listOf(local), setOf(local)))
        assertTrue(isLocalAdbAdvertisement(listOf(loopback), setOf(local)))
        assertFalse(isLocalAdbAdvertisement(listOf(remote), setOf(local)))
    }

    @Test fun authenticHelperProvesItsIdentityBeforeHealthAndRejectsUnauthorizedStop() {
        val port = ServerSocket(0, 1, loopback).use { it.localPort }
        val server = DaemonServer(port, token, telemetry = object : TelemetrySource {
            override fun collect() = DaemonFrame(timestampMs = 1)
        })
        server.start()
        try {
            Socket(loopback, port).use { socket ->
                socket.soTimeout = 2_000
                val reader = socket.getInputStream().bufferedReader()
                val writer = socket.getOutputStream().bufferedWriter()
                writer.write("STOP\n")
                writer.flush()
                assertEquals(DaemonProtocol.ERROR, reader.readLine())
            }
            Socket(loopback, port).use { socket ->
                socket.soTimeout = 2_000
                val reader = socket.getInputStream().bufferedReader()
                val writer = socket.getOutputStream().bufferedWriter()
                DaemonProtocol.verifyPeer(reader, writer, token)
                writer.write(DaemonProtocol.HEALTH_AUTH_PREFIX + token + "\n")
                writer.flush()
                assertEquals("health", org.json.JSONObject(reader.readLine()).getString("type"))
            }
        } finally {
            server.stop()
        }
    }

    @Test fun invalidProofCannotAuthenticateAndOversizedLinesAreRejected() {
        val output = java.io.StringWriter()
        assertTrue(runCatching {
            DaemonProtocol.verifyPeer("fake\n".reader().buffered(), output.buffered(), token)
        }.isFailure)
        assertTrue(output.toString().startsWith(DaemonProtocol.PROVE_PREFIX))
        assertFalse(output.toString().contains(token))
        assertTrue(runCatching { ("x".repeat(129) + "\n").reader().buffered().readBoundedLine(128) }.isFailure)
        assertNull(DaemonProtocol.decode("malformed"))
        assertNull(DaemonProtocol.decode(" ".repeat(DaemonProtocol.MAX_FRAME_LENGTH + 1)))
        assertNull(DaemonProtocol.proof(token, "invalid"))
    }

    @Test fun machineValuesRoundTripUnderDecimalCommaAndTurkishLocales() {
        val original = Locale.getDefault()
        try {
            for (locale in listOf(Locale.GERMANY, Locale.forLanguageTag("tr-TR"), Locale.forLanguageTag("ar"))) {
                Locale.setDefault(locale)
                assertEquals("00abff", DaemonProtocol.hex(byteArrayOf(0, 0xab.toByte(), 0xff.toByte())))
                assertTrue(DaemonLaunch.newToken().matches(Regex("[0-9a-f]{64}")))
                val json = DaemonProtocol.encode(DaemonFrame(timestampMs = 5, fps = 59.75f))
                assertEquals(59.75f, DaemonProtocol.decode(json)?.fps)
                assertTrue(json.contains("59.75"))
            }
        } finally {
            Locale.setDefault(original)
        }
    }
}
