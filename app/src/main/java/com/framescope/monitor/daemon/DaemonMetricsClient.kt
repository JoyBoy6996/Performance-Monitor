package com.framescope.monitor.daemon

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.net.InetAddress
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

    private val recordingFrames = ArrayDeque<DaemonFrame>()

    fun drainRecordingFrames(): List<DaemonFrame> = synchronized(recordingFrames) {
        recordingFrames.toList().also { recordingFrames.clear() }
    }

    private var running = AtomicBoolean(false)
    @Volatile private var activeSocket: Socket? = null
    private var worker: Thread? = null

    @Synchronized
    fun start(port: Int, token: String) {
        if (running.get()) return
        val running = AtomicBoolean(true)
        this.running = running
        worker = thread(name = "qstats-daemon-client", isDaemon = true) {
            while (running.get()) {
                val socket = runCatching {
                    Socket(InetAddress.getByName("127.0.0.1"), port).apply { soTimeout = 15_000 }
                }.getOrNull()
                if (socket == null) {
                    _connected.value = false
                    sleep()
                    continue
                }
                activeSocket = socket
                if (!running.get()) {
                    socket.close()
                    break
                }
                try {
                    val writer = socket.getOutputStream().bufferedWriter()
                    val reader = socket.getInputStream().bufferedReader()
                    writer.write("${DaemonProtocol.AUTH_PREFIX}$token")
                    writer.newLine()
                    writer.flush()
                    if (reader.readLine() != DaemonProtocol.OK) {
                        _connected.value = false
                        // A rejected token must not become a tight reconnect loop.
                        sleep()
                        continue
                    }
                    _connected.value = true
                    while (running.get()) {
                        val line = reader.readLine() ?: break
                        DaemonProtocol.decode(line)?.let {
                            _frame.value = it
                            if (it.frameIntervalsNs.isNotEmpty() && it.sampleAgeMs == 0L) {
                                synchronized(recordingFrames) {
                                    if (recordingFrames.size == 64) recordingFrames.removeFirst()
                                    recordingFrames.addLast(it)
                                }
                            }
                        }
                    }
                } catch (_: Exception) {
                    // A daemon that vanishes mid-frame must not kill this thread.
                    // The next pass reconnects from the saved token.
                    _connected.value = false
                } finally {
                    _connected.value = false
                    runCatching { socket.close() }
                }
                sleep()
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
        drainRecordingFrames()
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
