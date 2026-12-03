package com.framescope.monitor.daemon

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * The app's side of the daemon stream.
 *
 * It reconnects on its own after a reboot or a daemon restart. A connection
 * that fails authentication is closed and reported; no frame is accepted from
 * an unauthenticated socket.
 */
class DaemonMetricsClient {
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
                    sleep()
                    continue
                }
                if (!running.get()) {
                    socket.close()
                    break
                }
                try {
                    val writer = socket.getOutputStream().bufferedWriter()
                    val reader = socket.getInputStream().bufferedReader()
                    if (requireProof) DaemonProtocol.verifyPeer(reader, writer, token)
                    writer.write("${DaemonProtocol.AUTH_PREFIX}$token")
                    writer.newLine()
                    writer.flush()
                    if (reader.readBoundedLine(DaemonProtocol.MAX_COMMAND_LENGTH, System.nanoTime() + 2_000_000_000L) != DaemonProtocol.OK) {
                        _connected.value = false
                        // A rejected token must not become a tight reconnect loop.
                        runCatching { socket.close() }
                        if (running.get()) sleep()
                        continue
                    }
                    _frame.value = null
                    _connected.value = true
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
    }

    private fun sleep() {
        try {
            Thread.sleep(1_000L)
        } catch (_: InterruptedException) {
            // The stop flag ends the loop on the next pass.
        }
    }
}
