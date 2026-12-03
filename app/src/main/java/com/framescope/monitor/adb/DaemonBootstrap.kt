package com.framescope.monitor.adb

import android.content.Context
import android.content.Intent
import android.provider.Settings
import com.framescope.monitor.core.AppSettings
import com.framescope.monitor.core.ShellLogs
import com.framescope.monitor.daemon.DaemonLaunch
import com.framescope.monitor.daemon.DaemonProtocol
import com.framescope.monitor.daemon.readBoundedLine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.InetAddress
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean

/** What the one-time setup is doing, in words the Settings card can show. */
enum class DaemonSetupState {
    NOT_PAIRED,
    DISCOVERING,
    WAITING_FOR_CODE,
    PAIRING,
    CONNECTING,
    PAIRED,
    ACTIVE,
    FAILED
}

/**
 * The whole on-phone bootstrap: pair once, then launch the detached daemon.
 *
 * No PC, no Shizuku and no root are involved. Every privileged step goes
 * through the phone's own Wireless Debugging (ADB over TLS) connection.
 */
class DaemonBootstrap(
    private val context: Context,
    private val settings: AppSettings
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val busy = AtomicBoolean(false)

    private val _state = MutableStateFlow(
        if (settings.daemonPaired.value) DaemonSetupState.PAIRED else DaemonSetupState.NOT_PAIRED
    )
    val state: StateFlow<DaemonSetupState> = _state.asStateFlow()

    private val _message = MutableStateFlow("")
    val message: StateFlow<String> = _message.asStateFlow()

    @Volatile
    private var pairingPort: Int? = null

    /** Step 1: find the pairing port and ask the user for the 6-digit code. */
    fun beginPairing(manualPort: Int? = null) {
        if (!busy.compareAndSet(false, true)) return
        _state.value = DaemonSetupState.DISCOVERING
        _message.value = "Looking for Wireless Debugging..."
        scope.launch {
            try {
                val port = manualPort ?: WirelessAdbDiscovery(context).discover(
                    WirelessAdbDiscovery.PAIRING,
                    WirelessAdbDiscovery.TIMEOUT_MS
                )
                if (port == null) {
                    fail("Pairing port not found. Turn on Wireless Debugging, tap 'Pair device with pairing code', then try again.")
                    return@launch
                }
                pairingPort = port
                _state.value = DaemonSetupState.WAITING_FOR_CODE
                _message.value = "Enter the 6-digit code in the Qstats notification."
                // The pairing window waits for user input; release the guard so
                // the notification reply can start the next step.
                busy.set(false)
                withContext(Dispatchers.Main) {
                    DaemonNotifier.showPairing(context)
                    openDeveloperOptions()
                }
            } catch (e: Exception) {
                fail(e.message ?: "Pairing could not start")
            }
        }
    }

    /** Step 2: the notification reply arrives here. */
    fun pairWithCode(code: String) {
        if (code.length != 6 || code.any { it !in '0'..'9' }) return
        val port = pairingPort ?: run {
            fail("The pairing window closed. Tap Pair again and enter the fresh code.")
            return
        }
        if (!busy.compareAndSet(false, true)) return
        _state.value = DaemonSetupState.PAIRING
        _message.value = "Pairing with this phone..."
        scope.launch {
            try {
                val session = AdbSession(context)
                val paired = try {
                    session.pair(AdbSession.LOOPBACK, port, code)
                } finally {
                    runCatching { session.disconnect() }
                }
                if (!paired) fail("The pairing code was rejected")
                else {
                    pairingPort = null
                    settings.daemonPaired.value = true
                    settings.setupCompleted.value = true
                    DaemonNotifier.clear(context)
                    busy.set(false)
                    startDaemon()
                    return@launch
                }
            } catch (e: Exception) {
                fail("Pairing failed. Open a fresh pairing window and retry.")
            }
        }
    }

    /** Activate an independent helper using the authorized Shizuku UserService. */
    fun startWithShizuku(hub: com.framescope.monitor.shell.ShellHub) {
        if (!busy.compareAndSet(false, true)) return
        _state.value = DaemonSetupState.CONNECTING
        _message.value = "Starting independent monitoring through Shizuku…"
        scope.launch {
            try {
                val identity = hub.execShizukuSetup("id -u")
                check(identity.ok && identity.out.trim() in setOf("2000", "0")) {
                    "Start Shizuku and grant Qstats access, then retry."
                }
                hub.tryGrantDumpPermission()
                activate(context.applicationInfo.sourceDir) { command ->
                    hub.execShizukuSetup(command).let { it.out + "\n" + it.err }
                }
                _message.value = "Independent helper connected. Check live FPS before stopping Shizuku. Reactivate after reboot or if the helper stops."
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                fail(e.message ?: "Activation failed")
            } finally {
                busy.set(false)
            }
        }
    }

    private suspend fun verifyDaemon(port: Int, token: String) {
        var lastFailure = "No telemetry frame received"
        repeat(3) {
            currentCoroutineContext().ensureActive()
            val ready = runCatching {
                Socket().use { socket ->
                    socket.connect(java.net.InetSocketAddress(AdbSession.LOOPBACK, port), 500)
                    socket.soTimeout = 2_000
                    val writer = socket.getOutputStream().bufferedWriter()
                    val reader = socket.getInputStream().bufferedReader()
                    DaemonProtocol.verifyPeer(reader, writer, token)
                    writer.write(DaemonProtocol.HEALTH_AUTH_PREFIX + token)
                    writer.newLine()
                    writer.flush()
                    val response = reader.readBoundedLine(2048, System.nanoTime() + 2_000_000_000L) ?: error("Helper closed the connection")
                    check(response != DaemonProtocol.ERROR) { "Helper rejected the health request" }
                    val health = org.json.JSONObject(response)
                    check(health.optString("type") == "health" &&
                        health.optInt("version") == DaemonProtocol.VERSION &&
                        health.optInt("uid", -1) in setOf(0, 2000) &&
                        health.optInt("pid") > 0) { "Helper identity or protocol verification failed" }
                    true
                }
            }.onFailure { lastFailure = it.message ?: it.javaClass.simpleName }.getOrDefault(false)
            if (ready) return
            delay(250)
        }
        error("Helper connection failed on port $port: $lastFailure")
    }

    /** Step 3 (and the only step after a reboot): launch the daemon. */
    fun startDaemon(manualPort: Int? = null) {
        if (!busy.compareAndSet(false, true)) return
        _state.value = DaemonSetupState.CONNECTING
        _message.value = "Connecting to Wireless Debugging..."
        scope.launch {
            try {
                val port = manualPort ?: WirelessAdbDiscovery(context).discover(
                    WirelessAdbDiscovery.CONNECT,
                    WirelessAdbDiscovery.TIMEOUT_MS
                )
                if (port == null) {
                    fail("Connect port not found. Turn Wireless Debugging on, then tap Start Daemon.")
                    return@launch
                }
                val session = AdbSession(context)
                try {
                    if (!session.connect(AdbSession.LOOPBACK, port)) {
                        fail("ADB refused the connection. Pair again if this phone was reset.")
                        return@launch
                    }
                    activate { command -> session.shell(command) }
                    _message.value = "UID 2000 Daemon active — you can turn off Wireless Debugging now."
                    withContext(Dispatchers.Main) { DaemonNotifier.showStarted(context) }
                } finally {
                    runCatching { session.disconnect() }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                fail(e.message ?: "The daemon could not be started")
            } finally {
                busy.set(false)
            }
        }
    }

    private suspend fun activate(apk: String? = null, shell: suspend (String) -> String) {
        val previousPort = settings.daemonPort.value
        val previousToken = settings.daemonToken.value
        val previousRequiresProof = settings.daemonRequiresProof.value
        val candidate = launchVerifiedDaemon(::availableDaemonPort, DaemonLaunch::newToken,
            launch = { port, token -> shell(DaemonLaunch.command(port, token, context.packageName, apk)) },
            readLog = { port -> shell("tail -c 3000 ${DaemonLaunch.logPath(port)}") },
            verify = ::verifyDaemon,
            retire = { port, token -> retireDaemon(port, token, requireProof = true) })
        // No suspension between verification and publishing the new credentials.
        try {
            settings.saveDaemonConnection(candidate.first, candidate.second)
        } catch (failure: Exception) {
            retireDaemon(candidate.first, candidate.second, requireProof = true)
            throw failure
        }
        settings.setupCompleted.value = true
        _state.value = DaemonSetupState.ACTIVE
        retireDaemon(previousPort, previousToken, previousRequiresProof)
    }

    internal fun close() {
        scope.cancel()
    }

    private fun availableDaemonPort(): Int =
        java.net.ServerSocket(0, 1, InetAddress.getByName(AdbSession.LOOPBACK)).use { it.localPort }

    private fun retireDaemon(port: Int, token: String, requireProof: Boolean) {
        if (token.length >= 32 && port in 1024..65535) stopPreviousDaemon(port, token, requireProof)
    }

    /** Asks a running daemon to STOP with its saved token, if it still answers. */
    private fun stopPreviousDaemon(port: Int, token: String, requireProof: Boolean): Boolean = runCatching {
        Socket().use { socket ->
            socket.connect(java.net.InetSocketAddress(AdbSession.LOOPBACK, port), 500)
            socket.soTimeout = 1_000
            val writer = socket.getOutputStream().bufferedWriter()
            val reader = socket.getInputStream().bufferedReader()
            if (requireProof) DaemonProtocol.verifyPeer(reader, writer, token)
            writer.write("${DaemonProtocol.AUTH_PREFIX}$token")
            writer.newLine()
            writer.write(DaemonProtocol.STOP)
            writer.newLine()
            writer.flush()
            reader.readBoundedLine(DaemonProtocol.MAX_COMMAND_LENGTH, System.nanoTime() + 1_000_000_000L) == DaemonProtocol.OK
        }
    }.getOrDefault(false)

    private fun fail(reason: String) {
        _state.value = DaemonSetupState.FAILED
        _message.value = ShellLogs.redact(reason)
        busy.set(false)
    }

    private fun openDeveloperOptions() {
        val intent = Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(intent) }.onFailure {
            runCatching {
                context.startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        }
    }
}


/** Retry only a bind conflict reported by the candidate. Each attempt gets fresh credentials. */
internal suspend fun launchVerifiedDaemon(
    allocatePort: () -> Int,
    newToken: () -> String,
    launch: suspend (Int, String) -> String,
    readLog: suspend (Int) -> String,
    verify: suspend (Int, String) -> Unit,
    retire: (Int, String) -> Unit
): Pair<Int, String> {
    repeat(3) {
        currentCoroutineContext().ensureActive()
        val port = allocatePort()
        val token = newToken()
        var cleanupCandidate = true
        try {
            val output = launch(port, token)
            if (output.lineSequence().any { it.trim() == DaemonLaunch.PORT_CONFLICT }) {
                cleanupCandidate = false
                return@repeat
            }
            check(output.lineSequence().any { it.trim() == DaemonLaunch.LAUNCHED }) {
                output.replace(token, "[redacted]").trim().ifBlank { "The helper could not launch." }
            }
            try {
                verify(port, token)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val log = readLog(port).replace(token, "[redacted]").trim()
                if (log.lineSequence().any { it.trim() == DaemonLaunch.PORT_CONFLICT }) {
                    cleanupCandidate = false
                    return@repeat
                }
                error(ShellLogs.redact("Activation failed: ${e.message}\n" + log.ifBlank { "No startup log was available." }))
            }
            currentCoroutineContext().ensureActive()
            cleanupCandidate = false
            return port to token
        } finally {
            if (cleanupCandidate) withContext(NonCancellable) { retire(port, token) }
        }
    }
    error("Helper could not bind a port after 3 attempts")
}
