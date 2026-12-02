package com.framescope.monitor.shell

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import com.framescope.monitor.core.AppSettings
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

enum class AccessState { READY, NEEDS_SETUP, UNAVAILABLE }

data class AccessStatus(
    val state: AccessState = AccessState.NEEDS_SETUP,
    val detail: String = "",
    val checkedAt: Long = 0L,
    val permissionGranted: Boolean = false,
    val binderAvailable: Boolean = false,
    val userServiceConnected: Boolean = false,
    val commandVerified: Boolean = false,
    /** Which pipe actually answered the last command. */
    val shellSource: String = "Shizuku",
    val adbReady: Boolean = false,
    val adbAuthorised: Boolean = false,
    val adbFingerprint: String = ""
)

/**
 * Privileged execution hub.
 *
 * Order of preference:
 *
 * - The app's own shell, when the user granted DUMP once. It is kept first
 *   because it gives the whole answer without a binder limit.
 * - Shizuku UserService, the default and safest route.
 * - A local ADB bridge on 127.0.0.1, restored as a convenience fallback. Its
 *   key is stored once, so after the one-time authorization the app reconnects
 *   by itself. It is only used when the two routes above did not answer.
 *
 * Only one transport serves a command. A failed transport never produces a
 * made-up value: callers still receive `--` through [ShellUnavailable].
 */
class ShellHub(
    val shizukuRunner: ShizukuRunner,
    private val appContext: Context? = null,
    private val adbPort: Int = DEFAULT_ADB_PORT
) {

    constructor(context: Context? = null) : this(
        ShizukuRunner(context),
        context?.applicationContext,
        DEFAULT_ADB_PORT
    )

    private val adbKeys = AdbKeyStore(
        appContext?.filesDir
            ?: File(System.getProperty("java.io.tmpdir", "."), "framescope-adb-test"),
        appContext
    )
    private val settings = appContext?.let { AppSettings(it) }
    private val adb = AdbTcpRunner(port = adbPort, keys = adbKeys)
    private val adbRepairer: AdbBridgeRepairer get() = adb

    private val _status = MutableStateFlow(AccessStatus())
    val status: StateFlow<AccessStatus> = _status.asStateFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError.asStateFlow()

    /** Which transport answered the last hardware (procfs/sysfs) telemetry read. */
    private val _telemetryShell = MutableStateFlow("None")
    val telemetryShell: StateFlow<String> = _telemetryShell.asStateFlow()

    /** True while the privileged AIDL UserService is connected. */
    fun hasPrivilegedShell(): Boolean =
        shizukuRunner.connectionState.value == ShizukuRunner.ConnectionState.READY

    private val _adbReady = MutableStateFlow(false)
    private val _adbReason = MutableStateFlow("")
    val adbAuthState: StateFlow<AdbAuthState> = adb.authState

    private val statusScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val adbSetupMutex = Mutex()

    // Shizuku often becomes READY a moment after the permission popup is closed.
    // Refresh() alone cannot open the bridge then, because the key is not stored
    // yet. Remember the transition so setup runs once by itself.
    private var lastShizukuReady = false
    private var adbAutoSetupAttempted = false

    init {
        statusScope.launch {
            combine(
                shizukuRunner.connectionState,
                shizukuRunner.connectionDetails,
                shizukuRunner.errorMessage,
                _adbReady,
                _adbReason
            ) { state, details, error, adbReady, adbReason ->
                accessStatus(state, details, error, adbReady, adbReason)
            }.collect { status ->
                _status.value = status
                val ready = shizukuRunner.connectionState.value == ShizukuRunner.ConnectionState.READY
                if (!ready) {
                    lastShizukuReady = false
                } else if (!lastShizukuReady) {
                    lastShizukuReady = true
                    if (!adbAutoSetupAttempted && !adb.authorisationStored && !_adbReady.value) {
                        adbAutoSetupAttempted = true
                        statusScope.launch { runCatching { setupAdbBridge() } }
                    }
                }
            }
        }
    }

    suspend fun refresh(forceReconnect: Boolean = false): AccessStatus = withContext(Dispatchers.IO) {
        val state = shizukuRunner.refresh(forceReconnect)
        // A privileged shell may hand the app the permission it needs to read
        // the frame timelines by itself. It is asked for once.
        if (state == ShizukuRunner.ConnectionState.READY) {
            tryGrantDumpPermission()
        }
        // A ROM may save the key when the user ticks "Always allow" without the
        // app being able to write adb_keys itself. In that case the app's own
        // stamp stays false, so remember that setup once succeeded and keep
        // trying a silent reconnect instead of asking again every launch.
        val setupDone = settings?.setupCompleted?.value == true
        val adbWanted = adb.authorisationStored || _adbReady.value || forceReconnect || setupDone
        val adbOk = if (!adbWanted) {
            false
        } else {
            runCatching { ensureAdbBridge(allowSetup = forceReconnect) }.getOrDefault(false)
        }
        publishAdbState(adbOk)
        _status.value
    }

    suspend fun requestPermission(): Boolean = shizukuRunner.requestPermission()

    /**
     * One-time local ADB setup.
     *
     * Shizuku opens the loopback port using USB debugging - no wireless
     * debugging and no PC are required when it is available. If it is not, the
     * app looks for an already-open local ADB port and moves it to the fixed
     * port. The RSA key is saved as soon as the phone accepts it.
     */
    suspend fun setupAdbBridge(): String = withContext(Dispatchers.IO) {
        adbSetupMutex.withLock {
            adb.retarget(LOOPBACK, adbPort)

            // A prompt that was offered but never approved leaves the runner with
            // no way to offer the key again. An explicit setup must show a fresh
            // "Allow USB debugging?" dialog so the user can tick Always allow.
            if (adb.authState.value == AdbAuthState.PROMPT_SENT && !adb.authorisationStored) {
                adb.resetAuthorisation()
                publishAdbState(false)
            }

            // Give Shizuku one fresh chance first. Without a privileged shell the
            // app cannot install its key or open an ADB port on a stock ROM.
            if (shizukuHelper() == null) {
                runCatching { shizukuRunner.refresh(forceReconnect = true) }
            }

            // The USB debugging prompt the user sees while starting Shizuku is for
            // Shizuku's key, not ours. Install our own key with the already-available
            // privileged shell first, so FrameScope never needs a second prompt.
            val keyInstalled = trustKeyWithShell(shizukuHelper())

            if (runCatching { ensureAdbBridge(allowSetup = true) }.getOrDefault(false)) {
                finishAdbSetup(keyInstalled)
            } else {
                publishAdbState(false)
                watchForPromptApproval()
                adbSetupFailureMessage()
            }
        }
    }

    /**
     * Installs Qstats' own key with an already running Shizuku server.
     *
     * The "Allow USB debugging?" prompt shown while starting Shizuku is for
     * Shizuku's key, not Qstats'. Ticking "Always allow" there therefore never
     * makes this app's key trusted. This explicit repair path writes our public
     * key into adb_keys with Shizuku's shell rights and verifies it silently.
     */
    suspend fun installKeyWithShizuku(): String = withContext(Dispatchers.IO) {
        adbSetupMutex.withLock keyInstall@{
            val state = shizukuRunner.refresh(forceReconnect = true)
            if (state != ShizukuRunner.ConnectionState.READY) {
                return@keyInstall "Shizuku is not running. Start Shizuku-Next, grant Qstats " +
                    "permission, then tap Install key again."
            }
            if (!shizukuRunner.connectionDetails.value.permissionGranted &&
                !runCatching { shizukuRunner.requestPermission() }.getOrDefault(false)
            ) {
                return@keyInstall "Grant Qstats permission inside Shizuku-Next, then tap Install key again."
            }

            val helper = shizukuHelper()
                ?: return@keyInstall "Shizuku is running but its shell is not ready yet. Try again."
            if (!trustKeyWithShell(helper)) {
                return@keyInstall "This ROM blocks writing /data/misc/adb/adb_keys. No problem: " +
                    "Shizuku is already giving Qstats shell access, so no ADB key is needed. " +
                    "Keep Shizuku Start-on-boot ON."
            }

            adb.retarget(LOOPBACK, adbPort)
            if (!runCatching { ensureAdbBridge(allowSetup = true) }.getOrDefault(false)) {
                return@keyInstall "Qstats' key is now trusted, but port $adbPort is not open. " +
                    "Start Shizuku or Wireless debugging, then tap Reconnect."
            }

            settings?.setupCompleted?.value = true
            publishAdbState(true)
            if (runCatching { adb.confirmSavedKey() }.getOrDefault(false)) {
                adbSuccessMessage()
            } else {
                "Qstats' key was installed with Shizuku. ADB is live; if this ROM still drops " +
                    "trust after a reboot, keep Shizuku Start-on-boot enabled."
            }
        }
    }

    /**
     * Brings the loopback bridge back silently after a reboot or a debugging
     * toggle. The key stays saved, so this must not show the prompt again.
     *
     * A normal app cannot open an ADB socket from a USB cable: only a
     * privileged shell can start adbd. Shizuku is therefore tried first, then
     * any existing local ADB port is moved to the fixed port.
     */
    private suspend fun ensureAdbBridge(allowSetup: Boolean = false): Boolean {
        // Never offer the key on an automatic reconnect: if the phone really
        // saved it, the handshake succeeds silently. If it did not, the user
        // gets an honest status instead of a prompt loop.
        val silentProbe = !allowSetup && !adb.authorisationStored
        val live = if (silentProbe) {
            runCatching { adb.isAvailableSilently() }.getOrDefault(false)
        } else {
            runCatching { adb.isAvailable() }.getOrDefault(false)
        }
        if (live) return true

        val helper = shizukuHelper()
        if (helper != null && runCatching { bootstrapAdbPort(helper) }.getOrDefault(false)) {
            return true
        }

        val mayDiscover = allowSetup || helper != null || adb.authorisationStored
        if (mayDiscover) {
            val discovered = runCatching { adbRepairer.discoverLocalAdbPort() }.getOrNull()
            if (discovered != null && discovered != adbPort &&
                runCatching { adbRepairer.requestTcpPort(adbPort, discovered) }.getOrDefault(false)
            ) {
                delay(1_200)
                if (runCatching { adb.isAvailable() }.getOrDefault(false)) return true
            }
        }

        if (hasDumpPermission() && runCatching { bootstrapAdbPort(null) }.getOrDefault(false)) {
            return true
        }
        return false
    }

    private fun shizukuHelper(): ShellRunner? = shizukuRunner
        .takeIf { it.connectionState.value == ShizukuRunner.ConnectionState.READY }

    /** Uses Shizuku (or DUMP) to place our key on the phone before ADB starts. */
    private suspend fun trustKeyWithShell(helper: ShellRunner?): Boolean {
        if (helper == null && !hasDumpPermission()) return false
        return adb.trustKeyWith { command, timeout ->
            when {
                helper != null -> helper.exec(command, timeout)
                else -> execLocalShell(command, timeout)
            }
        }
    }

    /** Tells the truth about which prerequisite is actually missing. */
    private suspend fun adbSetupFailureMessage(): String {
        val reason = adb.unavailableReason()
        val shellHint = when (shizukuRunner.connectionState.value) {
            ShizukuRunner.ConnectionState.READY ->
                "Shizuku is running but could not start adbd on $LOOPBACK:$adbPort."
            ShizukuRunner.ConnectionState.NOT_RUNNING ->
                "Start Shizuku and grant permission. With USB debugging ON, " +
                    "Qstats can then open the bridge by itself."
            ShizukuRunner.ConnectionState.PERMISSION_DENIED ->
                "Grant Qstats the Shizuku permission so it can open the bridge."
            else -> "Shizuku is not ready yet."
        }
        return "Could not open the local ADB bridge. $reason $shellHint " +
            "Watch the phone for the “Allow USB debugging?” dialog, tick “Always allow” " +
            "and tap Allow, then tap Reconnect. If no dialog appears, connect USB to a PC " +
            "once, run 'adb tcpip 5555', unplug, then tap Set up bridge here. " +
            "Or turn on Wireless debugging and tap Set up bridge again."
    }

    /**
     * The phone prompt is often approved a moment after the socket timed out.
     * Keep checking briefly instead of stranding the user on a permanent
     * "waiting for the prompt" screen.
     */
    private fun watchForPromptApproval() {
        statusScope.launch {
            repeat(PROMPT_WATCH_ATTEMPTS) {
                delay(PROMPT_WATCH_INTERVAL_MS)
                if (_adbReady.value) return@launch
                if (adb.authState.value != AdbAuthState.PROMPT_SENT &&
                    !adb.authorisationStored
                ) return@launch
                if (runCatching { adb.isAvailable() }.getOrDefault(false)) {
                    publishAdbState(true)
                    return@launch
                }
            }
        }
    }

    /**
     * A working bridge is a working bridge. ensureAdbBridge() already ran a real
     * command on it, so shell access is live regardless of whether the ROM kept
     * our key. Persistence only affects auto-reconnect later; it must never
     * throw away a session that is answering right now.
     */
    private suspend fun finishAdbSetup(keyInstalledByShell: Boolean): String {
        // ensureAdbBridge() already ran a real probe on this session. isAvailable()
        // confirms it is still alive without offering a key or closing anything.
        // Never call verifyStoredKey() here: it closes the session, so a ROM that
        // will not keep the key would throw away a bridge that works right now.
        val live = runCatching { adb.isAvailable() }.getOrDefault(false)
        if (!live) {
            publishAdbState(false)
            return "The bridge stopped answering right after setup. " + adbSetupFailureMessage()
        }

        publishAdbState(true)
        val keyStoredByApp = adb.authorisationStored || keyInstalledByShell
        // The phone can save the key when "Always allow" is ticked even when the
        // ROM refuses our in-shell write. Confirm with a second, silent socket
        // without closing the live bridge, so the saved key is finally recorded.
        val confirmedByDevice = !keyStoredByApp &&
            runCatching { adb.confirmSavedKey() }.getOrDefault(false)
        val keyStored = keyStoredByApp || confirmedByDevice
        return if (keyStored) {
            adbSuccessMessage()
        } else {
            "Local ADB bridge is live on $LOOPBACK:$adbPort — live FPS and telemetry work " +
                "right now. This ROM did not save Qstats' key. Start Shizuku-Next with Qstats " +
                "permission granted, then tap “Install key” once; Qstats will write its own " +
                "key and reconnect silently afterwards."
        }
    }

    private suspend fun bootstrapAdbPort(helper: ShellRunner?): Boolean {
        // ROMs differ in which property they honour. Try the known variants
        // instead of giving up after one rejected command.
        val commands = listOf(
            "setprop service.adb.tcp.port $adbPort; " +
                "setprop persist.adb.tcp.port $adbPort; stop adbd; start adbd",
            "setprop service.adb.tcp.port $adbPort; setprop ctl.restart adbd",
            "setprop persist.adb.tcp.port $adbPort; stop adbd; start adbd"
        )
        for (command in commands) {
            val accepted = runCatching {
                when {
                    helper != null -> helper.exec(command, 8_000).ok
                    hasDumpPermission() -> execLocalShell(command, 8_000).ok
                    else -> false
                }
            }.getOrDefault(false)
            if (!accepted) continue
            repeat(6) {
                delay(700)
                if (runCatching { adb.isAvailable() }.getOrDefault(false)) return true
            }
        }
        // A rejected restart must not leave adbd stopped. Bring it back before
        // reporting failure, so Wireless debugging still works.
        runCatching {
            when {
                helper != null -> helper.exec("start adbd", 3_000)
                hasDumpPermission() -> execLocalShell("start adbd", 3_000)
                else -> null
            }
        }
        return false
    }

    private suspend fun publishAdbState(ready: Boolean) {
        _adbReady.value = ready
        _adbReason.value = if (ready) {
            ""
        } else if (adb.authorisationStored) {
            adb.unavailableReason()
        } else {
            "Local ADB bridge is off. Start Shizuku to open it, or tap Set up bridge."
        }
        publishStatus()
    }

    /** Recomputes the status and hands it to the interface. */
    private fun publishStatus() {
        _status.value = accessStatus(
            shizukuRunner.connectionState.value,
            shizukuRunner.connectionDetails.value,
            shizukuRunner.errorMessage.value,
            _adbReady.value,
            _adbReason.value
        )
    }

    private fun adbSuccessMessage(): String =
        "Local ADB bridge is live on $LOOPBACK:$adbPort. It reconnects automatically."

    fun adbFingerprint(): String = adb.fingerprint()

    suspend fun adbReason(): String = adb.unavailableReason()

    /** Drops the stored trust so the phone shows the pairing prompt again. */
    suspend fun resetAdbAuthorisation() {
        adb.resetAuthorisation()
        adbKeys.clearAuthorisationStored()
        adbAutoSetupAttempted = false
        publishAdbState(false)
    }

    suspend fun exec(command: String, timeoutMs: Long = 8_000): ShellResult = withContext(Dispatchers.IO) {
        // The app's own shell is tried first when it holds the DUMP permission.
        // A command that is not there takes the whole answer with it, so a
        // shell that answers nothing falls through to the next transport.
        if (hasDumpPermission()) {
            val local = execLocalShell(command, timeoutMs)
            if (local.ok && local.out.isNotBlank()) {
                _lastError.value = null
                return@withContext local
            }
        }

        if (shizukuRunner.connectionState.value == ShizukuRunner.ConnectionState.READY) {
            try {
                val result = shizukuRunner.exec(command, timeoutMs)
                _lastError.value = if (result.status == ShellExecutionStatus.SUCCESS) {
                    null
                } else {
                    result.err.ifBlank { "Command ${result.status.name.lowercase()}." }
                }
                return@withContext result
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Shizuku may die between checks. Give the local bridge a turn.
            }
        }

        if (_adbReady.value || adb.authorisationStored) {
            try {
                val result = adb.exec(command, timeoutMs)
                _adbReady.value = true
                _lastError.value = null
                return@withContext result
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _adbReady.value = false
                _lastError.value = e.message ?: "Local ADB bridge did not answer"
                throw e
            }
        }

        val reason = shizukuRunner.errorMessage.value?.takeIf { it.isNotBlank() }
            ?: "No privileged shell is connected. Start Shizuku or set up the local ADB bridge."
        _lastError.value = reason
        throw ShellUnavailable(reason)
    }

    /**
     * Runs a hardware telemetry read on a shell that may see the hardware.
     *
     * Android 16 hides procfs/sysfs CPU, thermal and GPU nodes from an
     * ordinary app, so the app's own process cannot answer a telemetry read.
     * The two shells that can are the Shizuku UserService and the local ADB
     * bridge - both run as the `shell` user (uid 2000) and read the same
     * nodes. An unprivileged answer of zero is worse than no answer, so the
     * app's own shell never serves one.
     */
    suspend fun execTelemetry(command: String, timeoutMs: Long = 8_000): ShellResult = withContext(Dispatchers.IO) {
        if (hasPrivilegedShell()) {
            try {
                val result = shizukuRunner.exec(command, timeoutMs)
                // The label is an observation of the answer, not of the route
                // that was tried. A failed UserService read has no shell.
                _telemetryShell.value = "Shizuku"
                _lastError.value = null
                return@withContext result
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _telemetryShell.value = "None"
                _lastError.value = e.message ?: "Shizuku telemetry read failed"
                throw e
            }
        }

        // The local ADB bridge is a `shell` session as well, so it reads the
        // hardware nodes the same way the UserService does. Without it the
        // CPU, GPU, temperature, power and memory rows stay empty for
        // everyone who does not run Shizuku.
        if (_adbReady.value || adb.authorisationStored) {
            _telemetryShell.value = "Local ADB bridge"
            try {
                val result = adb.exec(command, timeoutMs)
                _adbReady.value = true
                _lastError.value = null
                return@withContext result
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _adbReady.value = false
                _lastError.value = e.message ?: "Local ADB bridge did not answer"
                throw e
            }
        }

        _telemetryShell.value = "None"
        val reason = shizukuRunner.errorMessage.value?.takeIf { it.isNotBlank() }
            ?: "No privileged shell is connected. Start Shizuku or set up the local ADB bridge " +
            "to read hardware telemetry."
        _lastError.value = reason
        throw ShellUnavailable(reason)
    }

    suspend fun execOrNull(command: String, timeoutMs: Long = 8_000): ShellResult? =
        withContext(Dispatchers.IO) {
            try {
                exec(command, timeoutMs)
            } catch (e: CancellationException) {
                throw e
            } catch (_: ShellUnavailable) {
                null
            }
        }

    /** True when the user granted the app the right to run dumpsys itself. */
    fun hasDumpPermission(): Boolean {
        val ctx = appContext ?: return false
        return ContextCompat.checkSelfPermission(ctx, Manifest.permission.DUMP) ==
            PackageManager.PERMISSION_GRANTED
    }

    /**
     * Runs a command in the app's own shell.
     *
     * The process runs with the app's own rights, so it may be given the
     * permission to read the frame timelines of every app on the phone. The
     * answer is not cut short on the way out, which matters: the dump of a
     * game is bigger than what a binder call may carry.
     */
    private fun execLocalShell(command: String, timeoutMs: Long): ShellResult {
        return try {
            val process = ProcessBuilder("sh", "-c", command)
                .redirectErrorStream(false)
                .start()
            process.outputStream.close()
            val stdout = StringBuilder()
            val stderr = StringBuilder()
            val outThread = Thread {
                runCatching {
                    process.inputStream.bufferedReader().use { stdout.append(it.readText()) }
                }
            }.apply { isDaemon = true; start() }
            val errThread = Thread {
                runCatching {
                    process.errorStream.bufferedReader().use { stderr.append(it.readText()) }
                }
            }.apply { isDaemon = true; start() }

            val finished = process.waitFor(timeoutMs.coerceIn(100L, 30_000L), TimeUnit.MILLISECONDS)
            if (!finished) {
                process.destroyForcibly()
                outThread.join(200L)
                errThread.join(200L)
                return ShellResult(-1, stdout.toString(), "Command timed out", ShellExecutionStatus.TIMEOUT)
            }
            // The process is gone, but the reader threads may not have taken
            // everything out of the pipe yet. The dump of a game is bigger
            // than a pipe buffer, so a reader that is cut short loses exactly
            // the layers that were drawing. The wait is therefore generous,
            // and a reader that is still busy afterwards says so instead of
            // handing over a half answer that looks complete.
            outThread.join(LOCAL_SHELL_DRAIN_MS)
            errThread.join(LOCAL_SHELL_DRAIN_MS)
            val truncated = outThread.isAlive || errThread.isAlive
            val code = process.exitValue()
            val status = if (code == 0) ShellExecutionStatus.SUCCESS else ShellExecutionStatus.FAILURE
            _lastError.value = null
            ShellResult(
                code = code,
                out = if (truncated) {
                    stdout.toString() + "\n[output may be incomplete]"
                } else {
                    stdout.toString()
                },
                err = stderr.toString(),
                status = status
            )
        } catch (e: Exception) {
            _lastError.value = e.message ?: "The app's own shell failed"
            ShellResult(-1, "", e.message.orEmpty(), ShellExecutionStatus.FAILURE)
        }
    }

    /**
     * Asks for the DUMP permission once, through Shizuku.
     *
     * The permission can only be granted by hand, but a privileged shell may
     * do it for the app it belongs to. When it works, the app no longer needs
     * Shizuku for the frame rate.
     *
     * `pm grant` only hands out a permission that carries the `development`
     * flag, and DUMP does. A ROM that keeps the app out of that path - some
     * of them block `pm grant` from the shell - refuses it, and the refusal
     * is reported instead of being swallowed.
     *
     * A failed attempt is not final: the app tries again later, because the
     * first attempt may have happened while the package was still being
     * installed or while the shell was not ready yet.
     */
    private var dumpGrantAttempted = false
    private var dumpGrantLastAttemptAt = 0L

    /**
     * How long the app waits before it asks for the one-time permission again.
     *
     * A refused attempt is not final, but it must not be repeated on every
     * poll either.
     */
    @Volatile
    var dumpGrantRetryDelayMs: Long = DUMP_GRANT_RETRY_MS

    /** Why the last attempt to get the permission failed, when it did. */
    @Volatile
    private var dumpGrantReason: String? = null

    /** Launch setup commands specifically with Shizuku's shell identity. */
    suspend fun execShizukuSetup(command: String): ShellResult =
        shizukuRunner.exec(command, 10_000)

    suspend fun tryGrantDumpPermission(): Boolean {
        if (hasDumpPermission()) {
            dumpGrantAttempted = true
            dumpGrantReason = null
            return true
        }
        val ctx = appContext ?: return false
        val now = System.currentTimeMillis()
        if (dumpGrantAttempted && now - dumpGrantLastAttemptAt < dumpGrantRetryDelayMs) {
            return false
        }
        dumpGrantAttempted = true
        dumpGrantLastAttemptAt = now
        return runCatching {
            val result = shizukuRunner.exec(
                "pm grant ${ctx.packageName} ${Manifest.permission.DUMP}",
                5_000
            )
            val granted = result.ok && hasDumpPermission()
            if (!granted) {
                dumpGrantReason = result.err.ifBlank {
                    "The shell refused to hand over ${Manifest.permission.DUMP}."
                }.trim()
            } else {
                dumpGrantReason = null
            }
            // The reason belongs in the status right away. Without this the
            // screen keeps the text of the last refresh and the refusal is
            // never seen.
            publishStatus()
            granted
        }.getOrElse { error ->
            dumpGrantReason = error.message ?: "The permission could not be requested."
            publishStatus()
            false
        }
    }

    /** Why the one-time permission was not granted, when it was refused. */
    fun dumpGrantFailureReason(): String? = dumpGrantReason

    fun cleanup() {
        statusScope.cancel()
        adb.cleanup()
        shizukuRunner.cleanup()
    }

    private fun accessStatus(
        state: ShizukuRunner.ConnectionState,
        details: ShizukuRunner.ConnectionDetails,
        error: String?,
        adbReady: Boolean,
        adbReason: String
    ): AccessStatus {
        val adbAuthorised = adb.authorisationStored
        val fingerprint = adb.fingerprint()
        // The one-time permission is the quiet route: it lets the app read the
        // frame timelines by itself. When the shell refused it, the reason
        // belongs in the status, otherwise the app looks like it never tried.
        val dumpReason = dumpGrantFailureReason()?.let {
            " The one-time permission was refused: $it"
        }.orEmpty()

        // Shizuku is the preferred route whenever it answers.
        if (state == ShizukuRunner.ConnectionState.READY) {
            return AccessStatus(
                state = AccessState.READY,
                detail = dumpReason.trim(),
                checkedAt = System.currentTimeMillis(),
                permissionGranted = details.permissionGranted,
                binderAvailable = details.binderAvailable,
                userServiceConnected = details.userServiceConnected,
                commandVerified = details.commandVerified,
                shellSource = "Shizuku",
                adbReady = adbReady,
                adbAuthorised = adbAuthorised,
                adbFingerprint = fingerprint
            )
        }

        // The app's own shell is enough on its own: with the DUMP permission
        // it reads the frame timelines of every app without Shizuku.
        if (hasDumpPermission()) {
            return AccessStatus(
                state = AccessState.READY,
                detail = "One-Time ADB (DUMP) active",
                checkedAt = System.currentTimeMillis(),
                permissionGranted = true,
                binderAvailable = details.binderAvailable,
                userServiceConnected = false,
                commandVerified = true,
                shellSource = "App shell (DUMP)",
                adbReady = adbReady,
                adbAuthorised = adbAuthorised,
                adbFingerprint = fingerprint
            )
        }

        if (adbReady) {
            return AccessStatus(
                state = AccessState.READY,
                detail = (if (adbAuthorised) {
                    "Local ADB bridge connected on $LOOPBACK:$adbPort. Key saved — it reconnects automatically."
                } else {
                    "Local ADB bridge connected on $LOOPBACK:$adbPort for this session. " +
                        "Key not saved — repeat setup once after reboot or USB debugging toggle."
                }) + dumpReason,
                checkedAt = System.currentTimeMillis(),
                permissionGranted = true,
                binderAvailable = false,
                userServiceConnected = false,
                commandVerified = true,
                shellSource = "Local ADB bridge",
                adbReady = true,
                adbAuthorised = adbAuthorised,
                adbFingerprint = fingerprint
            )
        }

        val accessState = when (state) {
            ShizukuRunner.ConnectionState.PERMISSION_DENIED,
            ShizukuRunner.ConnectionState.CONNECTING -> AccessState.NEEDS_SETUP
            ShizukuRunner.ConnectionState.NOT_RUNNING,
            ShizukuRunner.ConnectionState.ERROR -> AccessState.UNAVAILABLE
            ShizukuRunner.ConnectionState.READY -> AccessState.READY
        }
        val shizukuReason = error ?: when (state) {
            ShizukuRunner.ConnectionState.NOT_RUNNING ->
                "Shizuku is not running. Cached data remains available."
            ShizukuRunner.ConnectionState.PERMISSION_DENIED ->
                "Grant Qstats Shizuku permission to enable privileged operations."
            ShizukuRunner.ConnectionState.CONNECTING ->
                "Connecting to Shizuku UserService. Cached data remains available."
            ShizukuRunner.ConnectionState.ERROR -> "Shizuku UserService connection error."
            ShizukuRunner.ConnectionState.READY -> ""
        }
        val detail = if (adbAuthorised && adbReason.isNotBlank()) {
            "$adbReason $shizukuReason$dumpReason"
        } else {
            "$shizukuReason$dumpReason"
        }
        return AccessStatus(
            state = accessState,
            detail = detail,
            checkedAt = System.currentTimeMillis(),
            permissionGranted = details.permissionGranted,
            binderAvailable = details.binderAvailable,
            userServiceConnected = details.userServiceConnected,
            commandVerified = details.commandVerified,
            shellSource = "None",
            adbReady = false,
            adbAuthorised = adbAuthorised,
            adbFingerprint = fingerprint
        )
    }

    companion object {
        const val DEFAULT_ADB_PORT = 5555
        private const val LOOPBACK = "127.0.0.1"
        private const val PROMPT_WATCH_ATTEMPTS = 30
        private const val PROMPT_WATCH_INTERVAL_MS = 2_000L

        /** How long the app waits before it asks for the one-time permission again. */
        private const val DUMP_GRANT_RETRY_MS = 30_000L

        /**
         * How long the reader of the app's own shell may take to empty the pipe.
         *
         * The counters of a game are hundreds of kilobytes, so the reader has
         * to be given the time to take all of it.
         */
        private const val LOCAL_SHELL_DRAIN_MS = 2_000L
    }
}
