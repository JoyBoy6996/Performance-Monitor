package com.framescope.monitor.shell

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * How far the debugging authorisation on the phone has come.
 */
enum class AdbAuthState {
    /** The phone has not been asked yet. */
    UNKNOWN,

    /** The key was handed over and the phone is waiting for the user. */
    PROMPT_SENT,

    /** The phone keeps the key, so no prompt will come back. */
    STORED
}

/**
 * What the hub needs from an ADB runner in order to repair the bridge.
 */
interface AdbBridgeRepairer {
    /** Finds the ADB daemon the phone started itself, or null. */
    suspend fun discoverLocalAdbPort(): Int?

    /** Asks that daemon to move to [target]. Returns true when it accepted. */
    suspend fun requestTcpPort(target: Int, sourcePort: Int): Boolean
}

/**
 * Minimal ADB client that communicates with `adbd` over local TCP.
 *
 * Implements persistent RSA authentication, single-time key exchange,
 * and exponential backoff reconnection logic to ensure prompts are never looped.
 */
class AdbTcpRunner(
    @Volatile var host: String = "127.0.0.1",
    @Volatile var port: Int = 5555,
    private val keys: AdbKeyStore
) : ShellRunner, AdbBridgeRepairer {

    /** The phone already trusts our key, so a silent reconnect can be attempted. */
    val authorisationStored: Boolean get() = keys.authorisationStored

    private val mutex = Mutex()
    private var session: AdbSession? = null

    @Volatile
    private var lastError: String? = null

    @Volatile
    private var lastFailureAt = 0L

    @Volatile
    private var failureCount = 0

    @Volatile
    private var keyOfferUsed = false

    private val _authState = MutableStateFlow(AdbAuthState.UNKNOWN)
    val authState: StateFlow<AdbAuthState> = _authState.asStateFlow()

    init {
        if (keys.authorisationStored) {
            _authState.value = AdbAuthState.STORED
            keyOfferUsed = true
        } else if (keys.keyWasOffered) {
            // The key was handed over before, but this ROM did not keep it in
            // its own key store. The phone would show the "Allow USB
            // debugging?" dialog again on every start of the app, and that
            // dialog is the loop this flag ends. Only an explicit re-check
            // may offer the key again.
            keyOfferUsed = true
        }
    }

    fun retarget(newHost: String, newPort: Int) {
        if (host != newHost || port != newPort) {
            host = newHost
            port = newPort
            closeSession()
        }
    }

    fun resetAuthorisation() {
        keyOfferUsed = false
        // The user asked for a new prompt, so the phone may be asked again.
        keys.clearKeyOffered()
        failureCount = 0
        lastFailureAt = 0L
        lastError = null
        _authState.value = if (keys.authorisationStored) AdbAuthState.STORED else AdbAuthState.UNKNOWN
        closeSession()
    }

    override suspend fun isAvailable(): Boolean = probe(allowKeyOffer = true)

    /** Reconnect without ever showing the "Allow USB debugging?" prompt. */
    suspend fun isAvailableSilently(): Boolean = probe(allowKeyOffer = false)

    private suspend fun probe(allowKeyOffer: Boolean): Boolean = mutex.withLock {
        val current = session
        if (current != null && current.isAlive) {
            return@withLock true
        }

        val opened = try {
            openSession(force = true, allowKeyOffer = allowKeyOffer)
        } catch (e: Exception) {
            lastError = e.message
            lastFailureAt = System.currentTimeMillis()
            failureCount++
            null
        }

        if (opened == null) {
            closeSession()
            return@withLock false
        }

        val probe = try {
            opened.exec(PROBE_COMMAND, PROBE_TIMEOUT_MS)
        } catch (e: Exception) {
            lastError = e.message ?: "The ADB bridge did not answer"
            closeSession()
            return@withLock false
        }

        if (!probe.out.contains(PROBE_MARK)) {
            lastError = "The ADB bridge on $host:$port answered, but running commands failed."
            closeSession()
            return@withLock false
        }

        lastError = null
        failureCount = 0
        session = opened
        true
    }

    /**
     * Proves the phone kept our key by opening a fresh session without offering
     * it again. If adbd accepts the signature silently, the trust is real and
     * future launches may reconnect without showing a prompt.
     */
    suspend fun verifyStoredKey(): Boolean = mutex.withLock {
        closeSession()
        val opened = try {
            openSessionAt(
                host,
                port,
                force = true,
                handshakeTimeoutMs = HANDSHAKE_TIMEOUT_MS,
                allowKeyOffer = false
            )
        } catch (e: Exception) {
            val message = e.message.orEmpty()
            val rejected = message.contains("authentication rejected", ignoreCase = true) ||
                message.contains("re-authorisation", ignoreCase = true) ||
                message.contains("authorization", ignoreCase = true)
            if (rejected) {
                keys.clearAuthorisationStored()
                keyOfferUsed = false
                _authState.value = AdbAuthState.UNKNOWN
                lastError = "The phone no longer remembers this ADB key. " +
                    "Accept the prompt again with “Always allow”."
            } else {
                // A reboot or a debugging toggle changes the port. That is not
                // the same as losing trust: keep the key so the next refresh
                // can find the new port without showing the prompt again.
                lastError = "The ADB key is saved, but the bridge is not answering " +
                    "on $host:$port yet. (${message.ifBlank { "no reason" }})"
            }
            lastFailureAt = System.currentTimeMillis()
            failureCount++
            return@withLock false
        }

        val probe = try {
            opened.exec(PROBE_COMMAND, PROBE_TIMEOUT_MS)
        } catch (e: Exception) {
            lastError = e.message ?: "The ADB bridge did not answer"
            runCatching { opened.close() }
            return@withLock false
        }
        if (!probe.out.contains(PROBE_MARK)) {
            lastError = "The ADB bridge answered but did not run commands."
            runCatching { opened.close() }
            return@withLock false
        }

        keys.markAuthorisationStored()
        keyOfferUsed = true
        lastError = null
        failureCount = 0
        session = opened
        _authState.value = AdbAuthState.STORED
        true
    }

    /**
     * Confirms the phone kept our key by opening a second silent socket. Unlike
     * [verifyStoredKey], the live session stays untouched, so a bridge that is
     * working right now is never thrown away just to prove persistence.
     */
    suspend fun confirmSavedKey(): Boolean = mutex.withLock {
        val opened = try {
            openSessionAt(
                host,
                port,
                force = true,
                handshakeTimeoutMs = HANDSHAKE_TIMEOUT_MS,
                allowKeyOffer = false
            )
        } catch (e: Exception) {
            lastError = e.message
            return@withLock false
        }
        val ok = try {
            opened.exec(PROBE_COMMAND, PROBE_TIMEOUT_MS).out.contains(PROBE_MARK)
        } catch (e: Exception) {
            lastError = e.message ?: "The ADB bridge did not answer"
            false
        }
        runCatching { opened.close() }
        ok
    }

    /**
     * Installs our public key through a privileged shell that is already
     * available (Shizuku, or the app's own shell with DUMP). Doing this before
     * any ADB socket exists means the phone trusts the key in advance: the
     * prompt is a one-time event and a port reset never asks again.
     */
    suspend fun trustKeyWith(
        exec: suspend (String, Long) -> ShellResult
    ): Boolean {
        val result = runCatching { exec(storeKeyCommand(), STORE_KEY_TIMEOUT_MS) }.getOrNull()
            ?: return false
        val ok = result.ok && result.out.contains(KEYS_OK_MARKER)
        if (ok) {
            keys.markAuthorisationStored()
            _authState.value = AdbAuthState.STORED
        }
        return ok
    }

    fun fingerprint(): String = keys.publicKeyFingerprint()

    override suspend fun unavailableReason(): String = lastError
        ?: "No ADB bridge on $host:$port. Open it one way: PC + USB once with 'adb tcpip 5555', " +
            "start ShizukuNext, or turn on Wireless debugging."

    override suspend fun exec(command: String, timeoutMs: Long): ShellResult = mutex.withLock {
        val active = session?.takeIf { it.isAlive } ?: try {
            openSession()
        } catch (e: ShellUnavailable) {
            lastError = e.message
            lastFailureAt = System.currentTimeMillis()
            failureCount++
            throw e
        } catch (e: Exception) {
            lastError = e.message ?: "Unknown error"
            lastFailureAt = System.currentTimeMillis()
            failureCount++
            throw ShellUnavailable(lastError ?: "Cannot reach the ADB bridge")
        }

        try {
            val res = active.exec(command, timeoutMs)
            failureCount = 0
            lastError = null
            res
        } catch (e: CancellationException) {
            // Cancelling a poll is not a bridge failure. Wrapping it in
            // ShellUnavailable kept the mutex holder waiting and closed a
            // perfectly healthy session.
            throw e
        } catch (e: Exception) {
            lastError = e.message ?: "The ADB command failed"
            closeSession()
            failureCount++
            throw ShellUnavailable(lastError ?: "The ADB command failed")
        }
    }

    private fun openSession(force: Boolean = false, allowKeyOffer: Boolean = true): AdbSession =
        openSessionAt(host, port, force, HANDSHAKE_TIMEOUT_MS, allowKeyOffer)

    private fun openSessionAt(
        targetHost: String,
        targetPort: Int,
        force: Boolean = false,
        handshakeTimeoutMs: Int = HANDSHAKE_TIMEOUT_MS,
        allowKeyOffer: Boolean = true
    ): AdbSession {
        val cooling = System.currentTimeMillis() - lastFailureAt
        val requiredBackoff = (BASE_BACKOFF_MS * (1 shl minOf(failureCount, 4))).coerceIn(BASE_BACKOFF_MS, MAX_BACKOFF_MS)
        if (!force && lastFailureAt > 0L && cooling < requiredBackoff && lastError != null) {
            throw ShellUnavailable(lastError!!)
        }

        val socket = Socket()
        try {
            socket.connect(InetSocketAddress(targetHost, targetPort), CONNECT_TIMEOUT_MS)
            socket.tcpNoDelay = true
            socket.soTimeout = handshakeTimeoutMs

            val session = AdbSession(
                socket = socket,
                keys = keys,
                canOfferKey = { allowKeyOffer && !keyOfferUsed },
                onKeyOffered = {
                    keyOfferUsed = true
                    // The key is on its way to the phone. It is written to the
                    // app's own storage as well, so the next start of the app
                    // does not offer it again and the phone does not ask
                    // again.
                    keys.markKeyOffered()
                    _authState.value = AdbAuthState.PROMPT_SENT
                }
            )

            session.handshake()

            lastFailureAt = 0L
            failureCount = 0
            lastError = null
            keyOfferUsed = true
            // The phone accepted our key, however it got there. Remembering
            // that on disk is what stops the dialog from coming back after a
            // restart of the app.
            keys.markKeyOffered()

            // A silent signature means the phone already had the key: that is
            // real persistent trust. A key we just offered is different - a
            // prompt can be approved for this one connection only. Mark it as
            // stored only when the key is really present in adb_keys.
            val alreadyTrusted = !session.offeredKey
            val storedByShell = if (alreadyTrusted) false else {
                runCatching {
                    session.exec(storeKeyCommand(), STORE_KEY_TIMEOUT_MS)
                }.getOrDefault(ShellResult(-1, "")).out.contains(KEYS_OK_MARKER)
            }
            if (alreadyTrusted || storedByShell) {
                keys.markAuthorisationStored()
                _authState.value = AdbAuthState.STORED
            } else {
                _authState.value = if (session.offeredKey) AdbAuthState.PROMPT_SENT
                else AdbAuthState.UNKNOWN
                lastError = "The phone accepted this connection but did not save Qstats' key. " +
                    "Keep Shizuku ON with permission granted, then tap Set up bridge again."
            }

            return session
        } catch (e: Exception) {
            runCatching { socket.close() }
            throw ShellUnavailable(describe(e, targetHost, targetPort))
        }
    }

    private fun closeSession() {
        runCatching { session?.close() }
        session = null
    }

    fun cleanup() {
        closeSession()
    }

    private fun storeKeyCommand(): String {
        val payload = keys.publicKeyPayload()
        return "grep -qF '$payload' /data/misc/adb/adb_keys 2>/dev/null || " +
            "echo '$payload' >> /data/misc/adb/adb_keys; " +
            "grep -qF '$payload' /data/misc/adb/adb_keys && echo $KEYS_OK_MARKER"
    }

    private fun describe(e: Exception, targetHost: String, targetPort: Int): String = when (e) {
        is ShellUnavailable -> e.message ?: "ADB connection error"
        is java.net.ConnectException -> "Nothing is listening on $targetHost:$targetPort. " +
            "Start Shizuku, or turn on Wireless debugging."
        is SocketTimeoutException -> "The ADB bridge on $targetHost:$targetPort timed out."
        else -> e.message ?: "Cannot reach the ADB bridge on $targetHost:$targetPort"
    }

    override suspend fun discoverLocalAdbPort(): Int? {
        val pool = Executors.newFixedThreadPool(SCAN_THREADS) { runnable ->
            Thread(runnable, "adbd-scan").apply { isDaemon = true }
        }
        val found = AtomicInteger(-1)
        val latch = CountDownLatch(1)
        try {
            for (candidate in SCAN_RANGE) {
                pool.execute {
                    if (found.get() >= 0) return@execute
                    val socket = Socket()
                    val open = try {
                        socket.connect(InetSocketAddress(LOOPBACK, candidate), SCAN_CONNECT_MS)
                        true
                    } catch (e: Exception) {
                        false
                    } finally {
                        runCatching { socket.close() }
                    }
                    if (!open) return@execute

                    val s = try {
                        openRawSession(candidate)
                    } catch (e: Exception) {
                        null
                    }
                    if (s != null) {
                        val speaksAdb = runCatching { s.probeAdbd() }.getOrDefault(false)
                        s.close()
                        if (speaksAdb && found.compareAndSet(-1, candidate)) latch.countDown()
                    }
                }
            }
            latch.await(SCAN_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        } finally {
            pool.shutdownNow()
        }
        return found.get().takeIf { it >= 0 }
    }

    private fun openRawSession(port: Int): AdbSession {
        val socket = Socket()
        try {
            socket.connect(InetSocketAddress(LOOPBACK, port), SCAN_CONNECT_MS)
            socket.tcpNoDelay = true
            socket.soTimeout = SCAN_HANDSHAKE_MS
            return AdbSession(socket, keys)
        } catch (e: Exception) {
            runCatching { socket.close() }
            throw e
        }
    }

    override suspend fun requestTcpPort(target: Int, sourcePort: Int): Boolean {
        val s = try {
            openSessionAt(host, sourcePort, force = true, handshakeTimeoutMs = HANDSHAKE_TIMEOUT_MS)
        } catch (e: Exception) {
            return false
        }
        return try {
            s.openService("tcpip:$target")
        } catch (e: Exception) {
            false
        } finally {
            s.close()
        }
    }

    private class AdbSession(
        private val socket: Socket,
        private val keys: AdbKeyStore,
        private val canOfferKey: () -> Boolean = { true },
        private val onKeyOffered: () -> Unit = {}
    ) {
        private val input = BufferedInputStream(socket.getInputStream(), 64 * 1024)
        private val output: OutputStream = socket.getOutputStream()
        private var localId = 0
        var supportsShellV2 = false
            private set
        var offeredKey = false
            private set

        val isAlive: Boolean
            get() = !socket.isClosed && socket.isConnected && !socket.isInputShutdown && !socket.isOutputShutdown

        fun close() {
            runCatching { socket.close() }
        }

        fun probeAdbd(): Boolean {
            val banner = "host::\u0000"
            send("CNXN", 0x01000001, MAX_PAYLOAD, banner.toByteArray(Charsets.UTF_8))
            val response = readMessage() ?: return false
            return response.command == "AUTH" || response.command == "CNXN"
        }

        private fun offerKey() {
            if (!canOfferKey()) {
                throw ShellUnavailable(
                    "Waiting for wireless debugging authorization to be confirmed on the phone."
                )
            }
            send("AUTH", AUTH_RSAPUBLICKEY, 0, keys.publicKeyPayload().toByteArray(Charsets.UTF_8))
            offeredKey = true
            onKeyOffered()
            runCatching { socket.soTimeout = PROMPT_WAIT_TIMEOUT_MS }
        }

        fun handshake() {
            val banner = "host::features=shell_v2,cmd\u0000"
            send("CNXN", 0x01000001, MAX_PAYLOAD, banner.toByteArray(Charsets.UTF_8))

            var tokens = 0
            while (true) {
                val msg = try {
                    readMessage()
                } catch (e: SocketTimeoutException) {
                    throw ShellUnavailable(
                        if (offeredKey) {
                            "Waiting for \"Allow wireless debugging?\" confirmation on your phone screen."
                        } else {
                            "The ADB bridge did not answer in time."
                        }
                    )
                } ?: throw ShellUnavailable("The ADB bridge closed the connection during the handshake.")

                when (msg.command) {
                    "CNXN" -> {
                        val deviceBanner = String(msg.data, Charsets.UTF_8).trim { it <= ' ' }
                        supportsShellV2 = deviceBanner.contains("shell_v2")
                        return
                    }
                    "AUTH" -> {
                        if (msg.arg0 == AUTH_TOKEN) {
                            tokens++
                            when {
                                tokens == 1 -> {
                                    val signature = keys.sign(msg.data)
                                    if (signature != null) {
                                        send("AUTH", AUTH_SIGNATURE, 0, signature)
                                    } else {
                                        offerKey()
                                    }
                                }
                                !offeredKey -> {
                                    offerKey()
                                }
                                else -> throw ShellUnavailable(
                                    "ADB authentication rejected. Please ensure \"Always allow\" is checked."
                                )
                            }
                        }
                    }
                    "STLS" -> throw ShellUnavailable("TLS requested by ADB daemon which is not supported.")
                    else -> Unit
                }
            }
        }

        fun openService(service: String): Boolean {
            socket.soTimeout = 4_000
            val id = ++localId
            send("OPEN", id, 0, (service + "\u0000").toByteArray(Charsets.UTF_8))
            repeat(8) {
                val msg = try {
                    readMessage()
                } catch (e: Exception) {
                    return false
                } ?: return false
                if (msg.command == "OKAY") return true
                if (msg.command == "FAIL") return false
            }
            return false
        }

        fun exec(command: String, timeoutMs: Long): ShellResult {
            socket.soTimeout = timeoutMs.toInt().coerceIn(500, 120_000)
            val service = if (supportsShellV2) "shell,v2,raw:" else "shell:"
            val id = ++localId
            send("OPEN", id, 0, (service + command + "\u0000").toByteArray(Charsets.UTF_8))

            val raw = ByteArrayOutputStream()
            var timedOut = false
            while (true) {
                val msg = try {
                    readMessage()
                } catch (e: SocketTimeoutException) {
                    timedOut = true
                    null
                } ?: break
                when (msg.command) {
                    "OKAY" -> Unit
                    "WRTE" -> if (msg.arg1 == id || msg.arg0 == id) raw.write(msg.data)
                    "CLSE" -> if (msg.arg1 == id || msg.arg0 == id) break
                    "AUTH" -> throw ShellUnavailable("Device requested ADB re-authorisation.")
                    else -> Unit
                }
            }

            val bytes = raw.toByteArray()
            var out: String
            var err = ""
            var exit = -1
            if (supportsShellV2) {
                val parsed = parseShellV2(bytes)
                out = parsed.stdout
                err = parsed.stderr
                exit = parsed.exitCode
                if (out.isEmpty() && err.isEmpty() && exit < 0 && bytes.isNotEmpty()) {
                    out = String(bytes, Charsets.UTF_8)
                }
            } else {
                out = String(bytes, Charsets.UTF_8)
            }

            if (timedOut) {
                throw ShellUnavailable("The command timed out after ${timeoutMs}ms.")
            }

            return ShellResult(code = exit, out = out, err = err)
        }

        private data class ShellV2Output(val stdout: String, val stderr: String, val exitCode: Int)

        private fun parseShellV2(payload: ByteArray): ShellV2Output {
            var i = 0
            val stdout = ByteArrayOutputStream()
            val stderr = ByteArrayOutputStream()
            var exit = -1
            while (i + 5 <= payload.size) {
                val id = payload[i].toInt() and 0xFF
                val len = (payload[i + 1].toInt() and 0xFF) or
                    ((payload[i + 2].toInt() and 0xFF) shl 8) or
                    ((payload[i + 3].toInt() and 0xFF) shl 16) or
                    ((payload[i + 4].toInt() and 0xFF) shl 24)
                i += 5
                if (len < 0 || i + len > payload.size) break
                when (id) {
                    SHELL_ID_STDOUT -> stdout.write(payload, i, len)
                    SHELL_ID_STDERR -> stderr.write(payload, i, len)
                    SHELL_ID_EXIT -> if (len >= 1) exit = payload[i].toInt() and 0xFF
                }
                i += len
            }
            return ShellV2Output(
                stdout = String(stdout.toByteArray(), Charsets.UTF_8),
                stderr = String(stderr.toByteArray(), Charsets.UTF_8),
                exitCode = exit
            )
        }

        private fun send(command: String, arg0: Int, arg1: Int, data: ByteArray) {
            val cmd = commandToMagic(command)
            val magic = cmd xor -0x1
            val header = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN)
            header.putInt(cmd)
            header.putInt(arg0)
            header.putInt(arg1)
            header.putInt(data.size)
            header.putInt(dataChecksum(data))
            header.putInt(magic)
            synchronized(output) {
                output.write(header.array())
                if (data.isNotEmpty()) output.write(data)
                output.flush()
            }
        }

        private fun readMessage(): AdbMessage? {
            val header = ByteArray(24)
            var read = 0
            while (read < 24) {
                val count = input.read(header, read, 24 - read)
                if (count < 0) return null
                read += count
            }
            val buf = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
            val command = magicToCommand(buf.getInt())
            val arg0 = buf.getInt()
            val arg1 = buf.getInt()
            val length = buf.getInt()
            val checksum = buf.getInt()
            val magic = buf.getInt()

            if (length < 0 || length > MAX_PAYLOAD) return null
            val data = ByteArray(length)
            var dataRead = 0
            while (dataRead < length) {
                val count = input.read(data, dataRead, length - dataRead)
                if (count < 0) return null
                dataRead += count
            }
            return AdbMessage(command, arg0, arg1, data)
        }

        private fun dataChecksum(data: ByteArray): Int {
            var sum = 0
            for (b in data) sum += (b.toInt() and 0xFF)
            return sum
        }

        private fun commandToMagic(cmd: String): Int {
            require(cmd.length == 4)
            return (cmd[0].code and 0xFF) or
                ((cmd[1].code and 0xFF) shl 8) or
                ((cmd[2].code and 0xFF) shl 16) or
                ((cmd[3].code and 0xFF) shl 24)
        }

        private fun magicToCommand(magic: Int): String {
            val chars = charArrayOf(
                (magic and 0xFF).toChar(),
                ((magic shr 8) and 0xFF).toChar(),
                ((magic shr 16) and 0xFF).toChar(),
                ((magic shr 24) and 0xFF).toChar()
            )
            return String(chars)
        }
    }

    private data class AdbMessage(
        val command: String,
        val arg0: Int,
        val arg1: Int,
        val data: ByteArray
    )

    companion object {
        private const val AUTH_TOKEN = 1
        private const val AUTH_SIGNATURE = 2
        private const val AUTH_RSAPUBLICKEY = 3
        private const val SHELL_ID_STDOUT = 1
        private const val SHELL_ID_STDERR = 2
        private const val SHELL_ID_EXIT = 3
        private const val MAX_PAYLOAD = 256 * 1024
        private const val CONNECT_TIMEOUT_MS = 3_000
        private const val HANDSHAKE_TIMEOUT_MS = 25_000
        private const val PROMPT_WAIT_TIMEOUT_MS = 60_000
        private const val BASE_BACKOFF_MS = 2_000L
        private const val MAX_BACKOFF_MS = 30_000L
        private const val PROBE_TIMEOUT_MS = 5_000L
        private const val PROBE_MARK = "__framescope_ok__"

        private const val LOOPBACK = "127.0.0.1"
        private const val SCAN_FROM = 35_000
        private const val SCAN_TO = 45_000
        private val SCAN_RANGE = SCAN_FROM..SCAN_TO
        private const val SCAN_THREADS = 48
        private const val SCAN_CONNECT_MS = 80
        private const val SCAN_HANDSHAKE_MS = 2_000
        private const val SCAN_TIMEOUT_MS = 8_000L
        private const val PROBE_COMMAND = "echo $PROBE_MARK"
        private const val STORE_KEY_TIMEOUT_MS = 5_000L
        private const val KEYS_OK_MARKER = "__framescope_keys_ok__"
    }
}
