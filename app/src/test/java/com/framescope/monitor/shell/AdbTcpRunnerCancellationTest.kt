package com.framescope.monitor.shell

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.lang.reflect.Constructor
import java.net.Socket
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * A cancelled poll must not be reported as a broken ADB bridge.
 *
 * The polling engine cancels a command when the next sample is due. If that
 * cancellation is wrapped in ShellUnavailable, the hub marks the bridge dead
 * and closes a session that was perfectly healthy.
 */
class AdbTcpRunnerCancellationTest {

    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun `cancellation keeps the ADB session alive`() = runBlocking {
        val runner = AdbTcpRunner(host = "127.0.0.1", port = 5555, keys = AdbKeyStore(temp.newFolder()))
        val socket = CancellingSocket()
        val session = newSession(runner, socket)

        val field = AdbTcpRunner::class.java.getDeclaredField("session")
        field.isAccessible = true
        field.set(runner, session)

        try {
            runner.exec("dumpsys SurfaceFlinger --latency", 1_000)
            fail("a cancelled command must not return a result")
        } catch (e: CancellationException) {
            assertEquals("poll cancelled", e.message)
        }

        assertEquals("a cancelled poll must not close the socket", 0, socket.closeCount.get())
        assertSame(
            "a cancelled poll must not discard the healthy session",
            session,
            field.get(runner)
        )
        assertTrue(
            "a cancelled poll must not be recorded as a bridge failure",
            runner.unavailableReason().startsWith("No ADB bridge on")
        )
        runner.cleanup()
    }

    private fun newSession(runner: AdbTcpRunner, socket: Socket): Any {
        val sessionClass = AdbTcpRunner::class.java.declaredClasses
            .first { it.simpleName == "AdbSession" }
        @Suppress("UNCHECKED_CAST")
        val constructor = sessionClass.getDeclaredConstructor(
            Socket::class.java,
            AdbKeyStore::class.java,
            Function0::class.java,
            Function0::class.java
        ) as Constructor<Any>
        constructor.isAccessible = true
        return constructor.newInstance(socket, AdbKeyStore(temp.newFolder()), { true }, { Unit })
    }

    /** A socket whose read fails exactly as a cancelled coroutine would. */
    private class CancellingSocket : Socket() {
        val closeCount = AtomicInteger(0)

        override fun isConnected(): Boolean = true
        override fun isClosed(): Boolean = false
        override fun isInputShutdown(): Boolean = false
        override fun isOutputShutdown(): Boolean = false
        override fun setSoTimeout(timeout: Int) = Unit

        override fun getInputStream(): InputStream = object : InputStream() {
            override fun read(): Int = throw CancellationException("poll cancelled")
            override fun read(b: ByteArray, off: Int, len: Int): Int =
                throw CancellationException("poll cancelled")
        }

        override fun getOutputStream(): OutputStream = ByteArrayOutputStream()
        override fun close() {
            closeCount.incrementAndGet()
        }
    }
}
