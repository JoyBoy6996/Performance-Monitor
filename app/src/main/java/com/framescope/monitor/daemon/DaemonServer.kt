package com.framescope.monitor.daemon

import java.io.BufferedWriter
import java.io.OutputStreamWriter
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * Loopback-only telemetry server.
 *
 * A socket from any process on the device must present the per-launch token
 * before a single frame is sent. No abstract Unix socket is used: SELinux
 * blocks an app from connecting to a shell-owned one, while 127.0.0.1 works.
 */
internal class DaemonServer(
    private val port: Int,
    private val token: String,
    private val telemetry: TelemetrySource = DaemonTelemetry(),
    private val intervalMs: Long = 400L,
    private val onStopRequested: () -> Unit = {}
) {
    private val running = AtomicBoolean(false)
    @Volatile private var server: ServerSocket? = null
    @Volatile private var latestFrame: String? = null
    @Volatile private var collectorStatus = "starting"
    private val clients = Collections.newSetFromMap(
        java.util.concurrent.ConcurrentHashMap<Socket, Boolean>()
    )

    fun start() {
        if (!running.compareAndSet(false, true)) return
        // Bind first. If the port is taken, leave the instance retryable.
        val bound = try {
            ServerSocket(port, 8, InetAddress.getByName("127.0.0.1"))
        } catch (e: Exception) {
            running.set(false)
            throw e
        }
        server = bound
        latestFrame = null
        collectorStatus = "starting"
        thread(name = "qstats-collector", isDaemon = true) {
            while (running.get() && server === bound) {
                val started = System.nanoTime()
                runCatching { telemetry.collect() }
                    .onSuccess {
                        if (server === bound) {
                            latestFrame = DaemonProtocol.encode(it)
                            collectorStatus = "ready"
                        }
                    }
                    .onFailure { collectorStatus = "failed: ${it.javaClass.simpleName}" }
                Thread.sleep((intervalMs - (System.nanoTime() - started) / 1_000_000).coerceAtLeast(20))
            }
        }
        thread(name = "qstats-daemon-accept", isDaemon = true) {
            while (running.get()) {
                val socket = runCatching { server?.accept() }.getOrNull() ?: break
                // Serving the client inline held the accept loop hostage: one
                // authenticated peer that kept its socket open blocked every
                // later connection until it disconnected.
                thread(name = "qstats-daemon-client", isDaemon = true) {
                    Client(socket).serve()
                }
            }
        }
    }

    fun stop() {
        running.set(false)
        telemetry.close()
        runCatching { server?.close() }
        server = null
        // A blocked read on an accepted socket otherwise keeps its feed thread
        // alive after the server has stopped.
        clients.forEach { runCatching { it.close() } }
        clients.clear()
    }

    private inner class Client(private val socket: Socket) {
        private val writer = BufferedWriter(OutputStreamWriter(socket.getOutputStream()))
        private val feedStarted = AtomicBoolean(false)
        @Volatile
        private var authenticated = false

        @Synchronized
        private fun send(line: String) {
            runCatching {
                writer.write(line)
                writer.newLine()
                writer.flush()
            }
        }

        /** No frame is written before the token has been accepted and OK sent. */
        private fun startFeed() {
            if (!feedStarted.compareAndSet(false, true)) return
            thread(name = "qstats-daemon-feed", isDaemon = true) {
                while (authenticated && running.get() && !socket.isClosed) {
                    latestFrame?.let { send(it) }
                    try {
                        Thread.sleep(intervalMs)
                    } catch (_: InterruptedException) {
                        break
                    }
                }
            }
        }

        fun serve() {
            clients.add(socket)
            val reader = socket.getInputStream().bufferedReader()
            while (running.get()) {
                val line = runCatching { reader.readLine() }.getOrNull() ?: break
                when {
                    line.startsWith(DaemonProtocol.HEALTH_AUTH_PREFIX) -> {
                        val offered = line.removePrefix(DaemonProtocol.HEALTH_AUTH_PREFIX).toByteArray(StandardCharsets.UTF_8)
                        if (MessageDigest.isEqual(token.toByteArray(StandardCharsets.UTF_8), offered)) {
                            send(org.json.JSONObject().apply {
                                put("type", "health")
                                put("version", DaemonProtocol.VERSION)
                                put("uid", android.os.Process.myUid())
                                put("pid", android.os.Process.myPid())
                                put("collector", collectorStatus)
                            }.toString())
                        } else send(DaemonProtocol.ERROR)
                        break
                    }
                    line.startsWith(DaemonProtocol.AUTH_PREFIX) -> {
                        val offered = line.removePrefix(DaemonProtocol.AUTH_PREFIX).toByteArray(StandardCharsets.UTF_8)
                        val expected = token.toByteArray(StandardCharsets.UTF_8)
                        if (authenticated || MessageDigest.isEqual(expected, offered)) {
                            authenticated = true
                            send(DaemonProtocol.OK)
                            startFeed()
                        } else {
                            send(DaemonProtocol.ERROR)
                            break
                        }
                    }
                    !authenticated -> {
                        // No command, not even PING or STOP, is honoured before the
                        // token. An unauthenticated peer gets no control channel.
                        send(DaemonProtocol.ERROR)
                        break
                    }
                    line == DaemonProtocol.STOP -> {
                        send(DaemonProtocol.OK)
                        stop()
                        onStopRequested()
                    }
                    line == DaemonProtocol.PING -> send("PONG")
                }
            }
            clients.remove(socket)
            runCatching { socket.close() }
        }
    }
}
