package com.framescope.monitor.daemon

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

enum class HelperConnection(val label: String) {
    IDLE("Subscription idle"), CONNECTING("Connecting to helper"), CONNECTED("Helper connected"),
    RECONNECTING("Reconnecting to helper"), AUTHENTICATION_FAILED("Helper authentication failed")
}

/**
 * The app's side of the daemon stream.
 *
 * It reconnects on its own after a reboot or a daemon restart. A connection
 * that fails authentication is closed and reported; no frame is accepted from
 * an unauthenticated socket.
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
    fun start(port: Int, token: String, requireProof: Boolean = false) {
        if (running.get()) return
        val running = AtomicBoolean(true)
        this.running = running
        _connection.value = HelperConnection.CONNECTING
        worker = thread(name = "qstats-daemon-client", isDaemon = true) {
            while (running.get()) {
                val socket = Socket()
                activeSocket = socket
                val connected = runCatching {
                    check(running.get())
                    socket.connect(InetSocketAddress("127.0.0.1", port), 500)
                    socket.soTimeout = 15_000
                }.isSuccess
                if (!connected) {
                    runCatching { socket.close() }
                    _connected.value = false
                    if (running.get() && _connection.value != HelperConnection.AUTHENTICATION_FAILED) {
                        _connection.value = HelperConnection.RECONNECTING
                    }
                    if (running.get()) sleep()
                    continue
                }
                if (!running.get()) {
                    socket.close()
                    break
                }
                try {
                    val writer = socket.getOutputStream().bufferedWriter()
                    val reader = socket.getInputStream().bufferedReader()
                    if (requireProof) {
                        try {
                            DaemonProtocol.verifyPeer(reader, writer, token)
                        } catch (_: java.io.IOException) {
                            if (running.get()) _connection.value = HelperConnection.AUTHENTICATION_FAILED
                            throw java.io.IOException("Helper authentication failed")
                        }
                    }
                    writer.write("${DaemonProtocol.AUTH_PREFIX}$token")
                    writer.newLine()
                    writer.flush()
                    val response = reader.readBoundedLine(DaemonProtocol.MAX_COMMAND_LENGTH, System.nanoTime() + 2_000_000_000L)
                    if (response != DaemonProtocol.OK) {
                        if (running.get()) _connection.value = if (response == DaemonProtocol.ERROR)
                            HelperConnection.AUTHENTICATION_FAILED else HelperConnection.RECONNECTING
                        _connected.value = false
                        // A rejected token must not become a tight reconnect loop.
                        runCatching { socket.close() }
                        if (running.get()) sleep()
                        continue
                    }
                    _frame.value = null
                    _connected.value = true
                    _connection.value = HelperConnection.CONNECTED
                    while (running.get()) {
                        val line = reader.readBoundedLine(DaemonProtocol.MAX_FRAME_LENGTH, System.nanoTime() + 15_000_000_000L) ?: break
                        DaemonProtocol.decode(line)?.let {
                            if (recordingFrames.accept(it)) _frame.value = it
                        }
                    }
                } catch (_: Exception) {
                    // A daemon that vanishes mid-frame must not kill this thread.
                    // The next pass reconnects from the saved token.
                    _connected.value = false
                } finally {
                    recordingFrames.disconnected()
                    _connected.value = false
                    if (running.get() && _connection.value == HelperConnection.CONNECTED) {
                        _connection.value = HelperConnection.RECONNECTING
                    }
                    runCatching { socket.close() }
                }
                if (running.get()) sleep()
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
        recordingFrames.disconnected()
        worker = null
        _connection.value = HelperConnection.IDLE
    }

    private fun sleep() {
        try {
            Thread.sleep(1_000L)
        } catch (_: InterruptedException) {
            // The stop flag ends the loop on the next pass.
        }
    }
}
