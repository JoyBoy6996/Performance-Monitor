package com.framescope.monitor.adb

import android.content.Context
import android.content.Intent
import android.provider.Settings
import com.framescope.monitor.core.AppSettings
import com.framescope.monitor.daemon.DaemonLaunch
import com.framescope.monitor.daemon.DaemonProtocol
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
                val paired = session.pair(AdbSession.LOOPBACK, port, code)
                if (!paired) fail("The pairing code was rejected")
                else {
                    settings.daemonPaired.value = true
                    settings.setupCompleted.value = true
                    DaemonNotifier.clear(context)
                    busy.set(false)
                    startDaemon()
                    return@launch
                }
            } catch (e: Exception) {
                fail(e.message ?: "Pairing failed")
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
                val previousPort = settings.daemonPort.value
                val previous = settings.daemonToken.value
                val port = availableDaemonPort()
                val token = DaemonLaunch.newToken()
                val result = hub.execShizukuSetup(DaemonLaunch.command(port, token, context.packageName, context.applicationInfo.sourceDir))
                check(result.ok) { (result.err + "\n" + result.out).replace(token, "[redacted]").trim().ifBlank { "The helper could not launch." } }
                try {
                    verifyDaemon(port, token)
                } catch (failure: Exception) {
                    retireDaemon(port, token)
                    val log = runCatching {
                        hub.execShizukuSetup("tail -c 3000 /data/local/tmp/qstats_daemon_$port.log").let { it.out + "\n" + it.err }
                    }.getOrDefault("").replace(token, "[redacted]").trim()
                    error("Activation failed: ${failure.message}" + "\n" + log.ifBlank { "No startup log was available." })
                }
                retireDaemon(previousPort, previous)
                settings.daemonPort.value = port
                settings.daemonToken.value = token
                settings.setupCompleted.value = true
                _state.value = DaemonSetupState.ACTIVE
                _message.value = "Independent helper connected. Check live FPS before stopping Shizuku. Reactivate after reboot or if the helper stops."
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
            val ready = runCatching {
                Socket().use { socket ->
                    socket.connect(java.net.InetSocketAddress(AdbSession.LOOPBACK, port), 500)
                    socket.soTimeout = 15_000
                    val writer = socket.getOutputStream().bufferedWriter()
                    writer.write(DaemonProtocol.HEALTH_AUTH_PREFIX + token)
                    writer.newLine()
                    writer.flush()
                    val reader = socket.getInputStream().bufferedReader()
                    val response = reader.readLine() ?: error("Helper closed the connection")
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
                if (!session.connect(AdbSession.LOOPBACK, port)) {
                    fail("ADB refused the connection. Pair again if this phone was reset.")
                    return@launch
                }
                val previousToken = settings.daemonToken.value
                val previousPort = settings.daemonPort.value
                val token = DaemonLaunch.newToken()
                val daemonPort = availableDaemonPort()
                session.shell(DaemonLaunch.command(daemonPort, token))
                try {
                    verifyDaemon(daemonPort, token)
                } catch (failure: Exception) {
                    retireDaemon(daemonPort, token)
                    throw failure
                }
                retireDaemon(previousPort, previousToken)
                settings.daemonPort.value = daemonPort
                settings.daemonToken.value = token
                settings.setupCompleted.value = true
                _state.value = DaemonSetupState.ACTIVE
                _message.value = "UID 2000 Daemon active — you can turn off Wireless Debugging now."
                withContext(Dispatchers.Main) { DaemonNotifier.showStarted(context) }
                busy.set(false)
                runCatching { session.disconnect() }
            } catch (e: Exception) {
                fail(e.message ?: "The daemon could not be started")
            }
        }
    }

    private fun availableDaemonPort(): Int =
        java.net.ServerSocket(0, 1, InetAddress.getByName(AdbSession.LOOPBACK)).use { it.localPort }

    private fun retireDaemon(port: Int, token: String) {
        if (token.length >= 32 && port in 1024..65535) stopPreviousDaemon(port, token)
    }

    /** Asks a running daemon to STOP with its saved token, if it still answers. */
    private fun stopPreviousDaemon(port: Int, token: String): Boolean = runCatching {
        Socket(InetAddress.getByName(AdbSession.LOOPBACK), port).use { socket ->
            socket.soTimeout = 1_000
            val writer = socket.getOutputStream().bufferedWriter()
            writer.write("${DaemonProtocol.AUTH_PREFIX}$token")
            writer.newLine()
            writer.write(DaemonProtocol.STOP)
            writer.newLine()
            writer.flush()
            socket.getInputStream().bufferedReader().readLine() == DaemonProtocol.OK
        }
    }.getOrDefault(false)

    private fun fail(reason: String) {
        _state.value = DaemonSetupState.FAILED
        _message.value = reason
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
