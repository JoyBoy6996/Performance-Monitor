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
    private val onAuthenticated: () -> Unit = {},
    private val onStopRequested: () -> Unit = {}
) {
    private val running = AtomicBoolean(false)
    @Volatile private var server: ServerSocket? = null
    private val subscriberSignal = Object()
    @Volatile private var idleGeneration = 0L
    private val feeds = java.util.concurrent.ConcurrentHashMap.newKeySet<Client>()
    @Volatile private var collectorStatus = "starting"
    private val clients = Collections.newSetFromMap(
        java.util.concurrent.ConcurrentHashMap<Socket, Boolean>()
    )

    @Synchronized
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
        collectorStatus = "starting"
        thread(name = "qstats-collector", isDaemon = true) {
            val producerId = java.util.UUID.randomUUID().toString()
            var sequence = 0L
            var collecting = false
            var generation = idleGeneration
            try {
                while (running.get() && server === bound) {
                    if (collecting && generation != idleGeneration) {
                        telemetry.close()
                        collecting = false
                    }
                    if (feeds.isEmpty()) {
                        collectorStatus = "idle"
                        synchronized(subscriberSignal) {
                            while (feeds.isEmpty() && running.get() && server === bound) subscriberSignal.wait()
                        }
                        continue
                    }
                    generation = idleGeneration
                    collecting = true
                    val started = System.nanoTime()
                    runCatching { telemetry.collect() }
                        .onSuccess {
                            if (server === bound && generation == idleGeneration && feeds.isNotEmpty()) {
                                val encoded = DaemonProtocol.encode(it.copy(producerId = producerId, sequence = ++sequence))
                                synchronized(subscriberSignal) {
                                    if (generation == idleGeneration) feeds.forEach { client -> client.offer(encoded) }
                                }
                                collectorStatus = "ready"
                            }
                        }
                        .onFailure { collectorStatus = "failed: ${it.javaClass.simpleName}" }
                    val wait = (intervalMs - (System.nanoTime() - started) / 1_000_000).coerceAtLeast(20)
                    synchronized(subscriberSignal) {
                        if (running.get() && feeds.isNotEmpty()) subscriberSignal.wait(wait)
                    }
                }
            } finally {
                if (collecting) telemetry.close()
            }
        }
        thread(name = "qstats-daemon-accept", isDaemon = true) {
            while (running.get() && server === bound) {
                val socket = runCatching { bound.accept() }.getOrNull() ?: break
                // Serving the client inline held the accept loop hostage: one
                // authenticated peer that kept its socket open blocked every
                // later connection until it disconnected.
                synchronized(this) {
                    if (server !== bound || clients.size >= MAX_CLIENTS) {
                        socket.close()
                    } else {
                        clients.add(socket)
                        thread(name = "qstats-daemon-client", isDaemon = true) {
                            try {
                                Client(socket).serve()
                            } catch (_: java.io.IOException) {
                                // A peer can close at any point during socket setup.
                            } finally {
                                clients.remove(socket)
                                runCatching { socket.close() }
                            }
                        }
                    }
                }
            }
        }
    }

    @Synchronized
    fun stop() {
        running.set(false)
        runCatching { server?.close() }
        server = null
        // A blocked read on an accepted socket otherwise keeps its feed thread
        // alive after the server has stopped.
        clients.forEach { runCatching { it.close() } }
        clients.clear()
        synchronized(subscriberSignal) { subscriberSignal.notifyAll() }
    }

    private inner class Client(private val socket: Socket) {
        private val writer = BufferedWriter(OutputStreamWriter(socket.getOutputStream()))
        private val frames = java.util.concurrent.ArrayBlockingQueue<String>(64)

        fun offer(frame: String) {
            if (!frames.offer(frame)) runCatching { socket.close() }
        }

        private var feed: Thread? = null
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
            if (feed != null) return
            synchronized(subscriberSignal) {
                val wasIdle = feeds.isEmpty()
                feeds.add(this)
                if (wasIdle) subscriberSignal.notifyAll()
            }
            feed = thread(name = "qstats-daemon-feed", isDaemon = true) {
                try {
                    while (running.get() && !socket.isClosed) send(frames.take())
                } catch (_: InterruptedException) {
                    // The socket owner stopped the feed.
                }
            }
        }

        fun serve() {
            socket.soTimeout = 2_000
            val reader = socket.getInputStream().bufferedReader()
            val authDeadline = System.nanoTime() + 2_000_000_000L
            var proofSent = false
            try {
                while (running.get()) {
                    val line = runCatching {
                        reader.readBoundedLine(DaemonProtocol.MAX_COMMAND_LENGTH,
                            if (authenticated) null else authDeadline)
                    }.getOrNull() ?: break
                    when {
                        !authenticated && !proofSent && line.startsWith(DaemonProtocol.PROVE_PREFIX) -> {
                            val proof = DaemonProtocol.proof(token, line.removePrefix(DaemonProtocol.PROVE_PREFIX))
                            send(proof ?: DaemonProtocol.ERROR)
                            if (proof == null) break
                            proofSent = true
                        }
                        line.startsWith(DaemonProtocol.HEALTH_AUTH_PREFIX) -> {
                            val offered = line.removePrefix(DaemonProtocol.HEALTH_AUTH_PREFIX).toByteArray(StandardCharsets.UTF_8)
                            if (MessageDigest.isEqual(token.toByteArray(StandardCharsets.UTF_8), offered)) {
                                onAuthenticated()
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
                            if (MessageDigest.isEqual(expected, offered)) {
                                authenticated = true
                                onAuthenticated()
                                socket.soTimeout = 0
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
            } finally {
                synchronized(subscriberSignal) {
                    if (feeds.remove(this) && feeds.isEmpty()) {
                        idleGeneration++
                        subscriberSignal.notifyAll()
                    }
                }
                feed?.interrupt()
            }
        }
    }

    private companion object {
        const val MAX_CLIENTS = 8
    }
}
