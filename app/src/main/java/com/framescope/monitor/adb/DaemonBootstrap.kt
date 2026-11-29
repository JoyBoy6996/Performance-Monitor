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
        if (settings.daemonPaired.value || DaemonLaunch.isToken(settings.daemonToken.value)) {
            DaemonSetupState.PAIRED
        } else {
            DaemonSetupState.NOT_PAIRED
        }
    )
    val state: StateFlow<DaemonSetupState> = _state.asStateFlow()

    private val _message = MutableStateFlow("")
    val message: StateFlow<String> = _message.asStateFlow()

    @Volatile
    private var pairingPort: Int? = null

    /**
     * The one-time ADB route. A PC connected by USB runs the printed line once;
     * nothing here needs Wireless Debugging, Wi-Fi, pairing or a notification
     * reply. The token is kept, so the app reconnects over loopback by itself.
     */
    fun prepareOneTimeAdb(): Pair<Int, String> {
        val port = settings.daemonPort.value.takeIf { it in 1024..65535 } ?: 27910
        val token = settings.daemonToken.value
            .takeIf { DaemonLaunch.isToken(it) } ?: DaemonLaunch.newToken()
        settings.daemonPort.value = port
        settings.daemonToken.value = token
        settings.setupCompleted.value = true
        _state.value = DaemonSetupState.PAIRED
        _message.value = "Paste the command into adb shell once. No Wi-Fi or Wireless Debugging needed."
        return port to token
    }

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
                // A second Start must not leave the old daemon holding the port
                // with a token the app is about to forget. Stop it through its
                // own authenticated command before launching the replacement.
                val previousToken = settings.daemonToken.value
                val previousPort = settings.daemonPort.value
                if (previousToken.length >= 32 && previousPort in 1024..65535) {
                    stopPreviousDaemon(previousPort, previousToken)
                    delay(250L)
                }
                val token = DaemonLaunch.newToken()
                val daemonPort = settings.daemonPort.value.takeIf { it in 1024..65535 } ?: 27910
                val launched = session.shell(DaemonLaunch.command(daemonPort, token))
                // A silent shell is not a running daemon. Never save a token for
                // a process that may not exist, or the UI would lie about it.
                if (!launched.contains("qstats-daemon-launched")) {
                    fail("The shell did not start the daemon. See /data/local/tmp/qstats_daemon.log.")
                    return@launch
                }
                var answering = false
                repeat(10) {
                    if (daemonAnswers(daemonPort, token)) {
                        answering = true
                        return@repeat
                    }
                    delay(200L)
                }
                if (!answering) {
                    fail("The daemon did not answer on loopback. See /data/local/tmp/qstats_daemon.log.")
                    return@launch
                }
                settings.daemonToken.value = token
                settings.daemonPort.value = daemonPort
                settings.setupCompleted.value = true
                _state.value = DaemonSetupState.ACTIVE
                _message.value = "UID 2000 Daemon active — you can turn off Wireless Debugging now."
                withContext(Dispatchers.Main) { DaemonNotifier.showStarted(context) }
                runCatching { session.disconnect() }
            } catch (e: Exception) {
                fail(e.message ?: "The daemon could not be started")
            }
        }
    }

    /** A real authenticated PING, not just a printed shell marker. */
    private fun daemonAnswers(port: Int, token: String): Boolean = runCatching {
        Socket(InetAddress.getByName(AdbSession.LOOPBACK), port).use { socket ->
            socket.soTimeout = 1_000
            val writer = socket.getOutputStream().bufferedWriter()
            val reader = socket.getInputStream().bufferedReader()
            writer.write("${DaemonProtocol.AUTH_PREFIX}$token")
            writer.newLine()
            writer.flush()
            if (reader.readLine() != DaemonProtocol.OK) return@use false
            writer.write(DaemonProtocol.PING)
            writer.newLine()
            writer.flush()
            reader.readLine() == "PONG"
        }
    }.getOrDefault(false)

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
