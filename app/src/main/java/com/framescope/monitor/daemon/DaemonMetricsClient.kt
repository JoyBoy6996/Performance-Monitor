package com.framescope.monitor.daemon

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

enum class HelperConnection(val label: String) {
    IDLE("Subscription idle"), CONNECTING("Connecting to helper"), CONNECTED("Helper connected"),
    RECONNECTING("Reconnecting to helper"), AUTHENTICATION_FAILED("Helper authentication failed"),
    REACTIVATION_REQUIRED("Helper unavailable · reactivate monitoring")
}

/**
 * The app's side of the daemon stream.
 *
 * It reconnects to a surviving helper without an activation transport. A helper
 * that dies or is lost on reboot must be activated again.
 */
class DaemonMetricsClient {
    private val _connection = MutableStateFlow(HelperConnection.IDLE)
    val connection = _connection.asStateFlow()

    private val _connected = MutableStateFlow(false)
    val connected: StateFlow<Boolean> = _connected.asStateFlow()

    private val _frame = MutableStateFlow<DaemonFrame?>(null)
    val frame: StateFlow<DaemonFrame?> = _frame.asStateFlow()

    private val recordingFrames = RecordingFrameQueue()

    internal fun beginRecordingFrames() = recordingFrames.begin()
    internal fun drainRecordingFrames(final: Boolean = false) = recordingFrames.drain(final)

    private var running = AtomicBoolean(false)
    @Volatile private var activeSocket: Socket? = null
    private var worker: Thread? = null

    @Synchronized
    fun start(port: Int, token: String) {
        if (running.get()) return
        val running = AtomicBoolean(true)
        this.running = running
        _connection.value = HelperConnection.CONNECTING
        worker = thread(name = "qstats-daemon-client", isDaemon = true) {
            var failures = 0
            while (running.get()) {
                val socket = Socket()
                activeSocket = socket
                var authenticated = false
                var rejected = false
                try {
                    if (!running.get()) break
                    socket.connect(InetSocketAddress("127.0.0.1", port), 500)
                    socket.soTimeout = 2_000
                    val writer = socket.getOutputStream().bufferedWriter()
                    val reader = socket.getInputStream().bufferedReader()
                    DaemonProtocol.verifyPeer(reader, writer, token)
                    writer.write("${DaemonProtocol.AUTH_PREFIX}$token")
                    writer.newLine()
                    writer.flush()
                    val response = reader.readBoundedLine(
                        DaemonProtocol.MAX_COMMAND_LENGTH, System.nanoTime() + 2_000_000_000L
                    )
                    if (response == DaemonProtocol.ERROR) throw DaemonIdentityException()
                    if (response != DaemonProtocol.OK) throw IOException("Helper subscription interrupted")
                    socket.soTimeout = 15_000
                    authenticated = true
                    failures = 0
                    _connected.value = true
                    _connection.value = HelperConnection.CONNECTED
                    while (running.get()) {
                        val line = reader.readBoundedLine(
                            DaemonProtocol.MAX_FRAME_LENGTH, System.nanoTime() + 15_000_000_000L
                        ) ?: break
                        DaemonProtocol.decode(line)?.let {
                            if (recordingFrames.accept(it)) _frame.value = it
                        }
                    }
                } catch (_: DaemonIdentityException) {
                    rejected = true
                } catch (_: IOException) {
                    // A lost connection is eligible for reconnect while monitoring is active.
                } finally {
                    if (authenticated) recordingFrames.disconnected()
                    _connected.value = false
                    _frame.value = null
                    runCatching { socket.close() }
                }
                if (!running.get()) break
                if (!authenticated && failures < 2) failures++
                _connection.value = when {
                    rejected -> HelperConnection.AUTHENTICATION_FAILED
                    failures >= 2 -> HelperConnection.REACTIVATION_REQUIRED
                    else -> HelperConnection.RECONNECTING
                }
                sleep(if (rejected || failures >= 2) 5_000L else 1_000L)
            }
        }
    }

    @Synchronized
    fun stop() {
        running.set(false)
        _connected.value = false
        runCatching { activeSocket?.close() }
        activeSocket = null
        worker?.interrupt()
        worker?.join(4_000L)
        _frame.value = null
        worker = null
        _connection.value = HelperConnection.IDLE
    }

    private fun sleep(delayMs: Long) {
        try {
            Thread.sleep(delayMs)
        } catch (_: InterruptedException) {
            // The stop flag ends the loop on the next pass.
        }
    }
}
