package com.framescope.monitor.ui.screens
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Upload
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.framescope.monitor.AppContainer
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.framescope.monitor.adb.DaemonSetupState
import com.framescope.monitor.daemon.HelperConnection
import com.framescope.monitor.core.Backup
import com.framescope.monitor.core.ProtectedApps
import com.framescope.monitor.core.ThemeMode
import com.framescope.monitor.daemon.shellModeFor
import com.framescope.monitor.daemon.shellModeLabel
import com.framescope.monitor.shell.AccessState
import com.framescope.monitor.shell.AdbAuthState
import com.framescope.monitor.ui.FrameScopeScreen
import com.framescope.monitor.ui.Diagnostics
import com.framescope.monitor.ui.components.MetricLine
import com.framescope.monitor.ui.components.MonoField
import com.framescope.monitor.ui.components.Panel
import com.framescope.monitor.ui.components.PanelDivider
import com.framescope.monitor.ui.components.SectionHeader
import com.framescope.monitor.ui.components.SegmentedOptions
import com.framescope.monitor.ui.components.SettingRow
import com.framescope.monitor.ui.components.StatusPill
import com.framescope.monitor.ui.components.TerminalBlock
import com.framescope.monitor.ui.components.ValueSlider
import com.framescope.monitor.ui.theme.Space
import com.framescope.monitor.ui.theme.status
import kotlinx.coroutines.launch

/** A failure that would otherwise close the app is shown where the user tapped. */
/**
 * The name of an app that has none of its own.
 *
 * A system plugin has no label a person would recognise, so the name is built
 * from the package: the last two parts, with the dots turned into spaces.
 */
internal fun readableAppName(packageName: String, label: String): String {
    val trimmed = label.trim()
    if (trimmed.isNotEmpty() && trimmed != packageName) return trimmed
    val parts = packageName.split('.').filter { it.isNotBlank() }
    if (parts.size <= 1) return packageName
    return parts.takeLast(2).joinToString(" ")
        .replace('_', ' ')
        .replaceFirstChar { it.uppercase() }
}

private fun Throwable.describe(): String {
    val detail = message?.takeIf { it.isNotBlank() }
    return if (detail != null) "$detail (${javaClass.simpleName})" else javaClass.name
}

@Composable
fun SettingsScreen(
    container: AppContainer,
    bottomPadding: Dp = Space.xl,
    onOpenTools: () -> Unit = {}
) {
    val context = LocalContext.current
    val settings = container.settings
    val status by container.hub.status.collectAsState()
    val setupCompleted by settings.setupCompleted.flow.collectAsState()
    val diagnostic by container.engine.diagnostic.collectAsState()
    val themeMode by settings.themeMode.flow.collectAsState()
    val dynamicColor by settings.dynamicColor.flow.collectAsState()
    val protectApps by settings.protectBankApps.flow.collectAsState()
    val measuring by settings.measurementEnabled.flow.collectAsState()
    val threshold by settings.fpsThreshold.flow.collectAsState()
    val interval by settings.sampleIntervalMs.flow.collectAsState()
    val extraProtected by settings.protectedApps.flow.collectAsState()
    val dashboardCards = DashboardMetric.keysOf(
        settings.dashboardCards.flow.collectAsState().value
    )
    val dashboardGraphs = DashboardMetric.keysOf(
        settings.dashboardGraphs.flow.collectAsState().value
    )

    var installed by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    val pkg = remember {
        runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0)
        }.getOrNull()
    }
    var checking by remember { mutableStateOf(false) }
    var connectMessage by remember { mutableStateOf<String?>(null) }
    var adbMessage by remember { mutableStateOf<String?>(null) }
    var backupMessage by remember { mutableStateOf<String?>(null) }
    val adbAuth by container.hub.adbAuthState.collectAsState()
    val shizukuActive = status.state == AccessState.READY &&
        status.shellSource == "Shizuku"
    val dumpActive = status.state == AccessState.READY &&
        status.shellSource == "App shell (DUMP)"
    val daemonState by container.daemon.state.collectAsState()
    val daemonMessage by container.daemon.message.collectAsState()
    val daemonConnected by container.daemonClient.connected.collectAsState()
    val telemetryRunning by container.engine.monitoring.collectAsState()
    val helperSaved by remember(settings) {
        settings.daemonToken.flow.map { it.isNotBlank() }.distinctUntilChanged()
    }.collectAsState(initial = settings.daemonToken.value.isNotBlank())
    val helperProof by settings.daemonRequiresProof.flow.collectAsState()
    val connection by container.daemonClient.connection.collectAsState()
    val helperStatus = helperStatusLabel(measuring, telemetryRunning, helperSaved, helperProof, connection)
    val daemonPaired by settings.daemonPaired.flow.collectAsState()
    var manualPairingPort by remember { mutableStateOf("") }
    var manualConnectPort by remember { mutableStateOf("") }
    val pairingPort = manualPairingPort.toIntOrNull()?.takeIf { it in 1024..65535 }
    val connectPort = manualConnectPort.toIntOrNull()?.takeIf { it in 1024..65535 }
    val portValueInvalid = (manualPairingPort.isNotBlank() && pairingPort == null) ||
        (manualConnectPort.isNotBlank() && connectPort == null)
    val notificationLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            container.daemon.beginPairing(pairingPort)
        } else {
            connectMessage = "Notifications are needed for the pairing reply box."
        }
    }
    // The other ways to get a shell are folded away when the app already has
    // one, and opened when it does not.
    var showAlternativeSetup by remember(dumpActive) { mutableStateOf(!dumpActive) }
    val scope = rememberCoroutineScope()

    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val text = runCatching {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { reader ->
                        val result = StringBuilder()
                        val buffer = CharArray(8192)
                        while (true) {
                            val count = reader.read(buffer)
                            if (count < 0) break
                            require(result.length + count <= 32 * 1024 * 1024) { "Backup is too large" }
                            result.append(buffer, 0, count)
                        }
                        result.toString()
                    }
                }
            }.getOrNull()
            if (text.isNullOrBlank()) {
                backupMessage = "That file could not be read."
            } else {
                backupMessage = runCatching {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        Backup.import(text, container.store, settings)
                    }
                }.fold(
                    onSuccess = { result ->
                        val counts = result.committed
                        "Sessions: ${counts.inserted} inserted, ${counts.replaced} replaced, " +
                            "${counts.duplicates} duplicates, ${result.rejected} rejected, " +
                            "${counts.retentionPruned} skipped by retention. " +
                            when (result.settings) {
                                Backup.SettingsRestore.ABSENT -> "No settings in backup."
                                Backup.SettingsRestore.APPLIED -> "Settings restored."
                                Backup.SettingsRestore.FAILED -> "Settings could not be restored."
                            }
                    },
                    onFailure = { error -> "Restore failed: ${com.framescope.monitor.core.ShellLogs.redact(error.message ?: "Unknown error")}" }
                )
            }
        }
    }

    val usageAccessLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { }

    LaunchedEffect(Unit) {
        installed = runCatching {
            val pm = context.packageManager
            pm.getInstalledApplications(0)
                .filter { ProtectedApps.isProtected(it.packageName) }
                .filter { app ->
                    // A system plugin that cannot be opened is not an app the
                    // user recognises. A banking app that is on the list is
                    // never dropped.
                    app.packageName in ProtectedApps.KNOWN ||
                        pm.getLaunchIntentForPackage(app.packageName) != null
                }
                .map { it.packageName to pm.getApplicationLabel(it).toString() }
                .sortedBy { it.second }
        }.getOrDefault(emptyList())
    }

    FrameScopeScreen(
        title = "Settings",
        subtitle = "Access, privacy and monitoring",
        bottomPadding = bottomPadding
    ) {
        item {
            Panel(contentPadding = 0.dp) {
                SettingRow(
                    title = "Frame rate measurement",
                    supporting = if (measuring) {
                        "Running: the frame rate is sampled and the overlay follows."
                    } else {
                        "Off: nothing is sampled and the overlay is hidden."
                    },
                    trailing = {
                        if (measuring) {
                            OutlinedButton(onClick = { settings.measurementEnabled.value = false }) {
                                Text("Pause")
                            }
                        } else {
                            FilledTonalButton(onClick = { settings.measurementEnabled.value = true }) {
                                Text("Resume")
                            }
                        }
                    }
                )
            }
        }

        item { SectionHeader("Tools") }

        item {
            Panel(contentPadding = 0.dp) {
                SettingRow(
                    title = "Device facts and shell",
                    supporting = "The facts of the device and a privileged shell",
                    leading = {
                        Icon(
                            imageVector = Icons.Rounded.Terminal,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp)
                        )
                    },
                    onClick = onOpenTools
                )
                PanelDivider()
                SettingRow(
                    title = "Copy last crash",
                    supporting = "The last crash of the app, if there was one",
                    leading = {
                        Icon(
                            imageVector = Icons.Rounded.BugReport,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp)
                        )
                    },
                    onClick = {
                        val crash = com.framescope.monitor.core.CrashLog.last(context)
                        Diagnostics.copy(
                            context,
                            crash ?: "No crash was recorded on this device."
                        )
                        backupMessage = if (crash == null) {
                            "No crash was recorded on this device."
                        } else {
                            "Last crash copied - paste it here."
                        }
                    }
                )
            }
        }

        item { SectionHeader("Permissions & Shell Access") }

        // The on-phone upgrade. It is optional: with no daemon the fixed Basic
        // path below keeps working exactly as before.
        item {
            Panel(contentPadding = 0.dp) {
                SettingRow(
                    title = "Shell Daemon (No PC)",
                    supporting = if (daemonPaired) {
                        "Wireless ADB is paired. Pair again if Android rejects the stored key."
                    } else {
                        "Pair with Wireless Debugging to start the helper on this phone."
                    },
                    trailing = {
                        StatusPill(
                            text = if (daemonState in setOf(DaemonSetupState.CONNECTING, DaemonSetupState.DISCOVERING,
                                    DaemonSetupState.PAIRING)) "Starting helper" else helperStatus,
                            color = if (daemonConnected || daemonPaired) {
                                MaterialTheme.status.good
                            } else {
                                MaterialTheme.status.warn
                            }
                        )
                    }
                )
                PanelDivider()
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(Space.lg),
                    horizontalArrangement = Arrangement.spacedBy(Space.sm)
                ) {
                    FilledTonalButton(
                        onClick = {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                                ContextCompat.checkSelfPermission(
                                    context,
                                    Manifest.permission.POST_NOTIFICATIONS
                                ) != PackageManager.PERMISSION_GRANTED
                            ) {
                                notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                            } else {
                                container.daemon.beginPairing(pairingPort)
                            }
                        }
                    ) {
                        Text(if (daemonPaired) "Re-pair" else "Pair via Wireless Debugging")
                    }
                    OutlinedButton(onClick = { container.daemon.startDaemon(connectPort) }) {
                        Text("Start Daemon")
                    }
                }
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = Space.lg)
                ) {
                    OutlinedTextField(
                        value = manualPairingPort,
                        onValueChange = { manualPairingPort = it },
                        label = { Text("Pairing port (optional)") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = manualConnectPort,
                        onValueChange = { manualConnectPort = it },
                        label = { Text("Connect port (optional)") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (portValueInvalid) {
                        Text(
                            text = "Use a port between 1024 and 65535.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }
                val mode = shellModeLabel(shellModeFor(daemonConnected))
                Text(
                    text = mode,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = Space.lg, vertical = Space.sm)
                )
                if (daemonMessage.isNotBlank()) {
                    Text(
                        text = daemonMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = Space.lg, vertical = Space.sm)
                    )
                }
            }
        }

        // One status at the top of the section. Five cards each with their own
        // badge said five different things about the same question: does the
        // app have a shell it can read the hardware with.
        item {
            Panel(contentPadding = 0.dp) {
                SettingRow(
                    title = when {
                        dumpActive -> "Active (Permanent Shell)"
                        shizukuActive -> "Active (Shizuku)"
                        status.state == AccessState.READY -> "Active"
                        else -> "No shell access yet"
                    },
                    supporting = when {
                        dumpActive ->
                            "The app reads the frame timings in its own shell. It lasts until " +
                                "the app is removed and needs nothing else."
                        shizukuActive ->
                            "Shizuku is running and Qstats may use it. It lasts while Shizuku runs."
                        else ->
                            "Pick one way below. Shizuku, the local ADB bridge or the permanent " +
                                "shell access all give the same readings."
                    },
                    trailing = {
                        StatusPill(
                            text = when {
                                dumpActive -> "Permanent Shell"
                                shizukuActive -> "Shizuku"
                                status.commandVerified -> "Verified"
                                !status.permissionGranted -> "Permission needed"
                                !status.binderAvailable -> "Shizuku stopped"
                                status.state == AccessState.UNAVAILABLE -> "Connection error"
                                status.userServiceConnected -> "Verifying"
                                else -> "Connecting"
                            },
                            color = if (dumpActive || shizukuActive ||
                                status.state == AccessState.READY
                            ) {
                                MaterialTheme.status.good
                            } else {
                                MaterialTheme.status.warn
                            }
                        )
                    }
                )
            }
        }

        item {
            Panel(contentPadding = 0.dp) {
                SettingRow(
                    title = if (dumpActive) {
                        "One-Time ADB (DUMP)"
                    } else {
                        "Shizuku service"
                    },
                    supporting = status.detail.ifBlank {
                        if (setupCompleted) {
                            "Setup was verified previously. Shell access is temporary and is available only while Shizuku is running."
                        } else {
                            diagnostic ?: "Shizuku is preferred; the local ADB bridge is used only when Shizuku is not answering."
                        }
                    },
                    trailing = {
                        StatusPill(
                            text = when {
                                status.commandVerified -> "Verified"
                                !status.permissionGranted -> "Permission needed"
                                !status.binderAvailable -> "Shizuku stopped"
                                status.state == AccessState.UNAVAILABLE -> "Connection error"
                                status.userServiceConnected -> "Verifying"
                                else -> "Connecting"
                            },
                            color = if (status.state == AccessState.READY) {
                                MaterialTheme.status.good
                            } else {
                                MaterialTheme.status.warn
                            }
                        )
                    }
                )
                PanelDivider()
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(Space.lg),
                    horizontalArrangement = Arrangement.spacedBy(Space.sm)
                ) {
                    FilledTonalButton(
                        enabled = !checking,
                        onClick = {
                            checking = true
                            connectMessage = "Checking the connection..."
                            scope.launch {
                                runCatching { container.hub.refresh(forceReconnect = true) }
                                    .onFailure { connectMessage = it.describe() }
                                    .onSuccess { connectMessage = it.detail.ifBlank { "Connection checked." } }
                                checking = false
                            }
                        }
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Text("Check status", modifier = Modifier.padding(start = Space.sm))
                    }
                    OutlinedButton(
                        enabled = !checking,
                        onClick = {
                            checking = true
                            connectMessage = "Asking for permission..."
                            scope.launch {
                                runCatching {
                                    container.hub.requestPermission()
                                    container.hub.refresh(forceReconnect = true)
                                }.onFailure { connectMessage = it.describe() }
                                    .onSuccess { connectMessage = it.detail.ifBlank { "Connection checked." } }
                                checking = false
                            }
                        }
                    ) {
                        Text(
                            when {
                                status.permissionGranted -> "Reconnect"
                                setupCompleted -> "Grant permission again"
                                else -> "Request permission"
                            }
                        )
                    }
                }
                val message = connectMessage
                if (message != null) {
                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = Space.lg, vertical = Space.sm)
                    )
                }
            }
        }

        // The other ways to get a shell. When the app already has one, they
        // are folded away: they are an alternative, not a requirement.
        item {
            Panel(contentPadding = 0.dp) {
                SettingRow(
                    title = "Alternative setup methods (Shizuku / ADB)",
                    supporting = if (showAlternativeSetup) {
                        "Every way of getting a shell for the app, one after the other."
                    } else {
                        "The app already reads the hardware by itself. These are the other ways."
                    },
                    trailing = {
                        IconButton(onClick = { showAlternativeSetup = !showAlternativeSetup }) {
                            Icon(
                                imageVector = if (showAlternativeSetup) {
                                    Icons.Rounded.ExpandLess
                                } else {
                                    Icons.Rounded.ExpandMore
                                },
                                contentDescription = if (showAlternativeSetup) {
                                    "Hide the alternative setup methods"
                                } else {
                                    "Show the alternative setup methods"
                                },
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                )
            }
        }

        item {
            Panel {
                Text("Activate with Shizuku", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Start Shizuku and grant Qstats access to launch the monitoring helper. You can stop Shizuku after activation. Activate again after reboot or if Android stops the helper.",
                    style = MaterialTheme.typography.bodyMedium
                )
                FilledTonalButton(
                    enabled = daemonState != DaemonSetupState.CONNECTING,
                    onClick = { container.daemon.startWithShizuku(container.hub) }
                ) { Text("Activate monitoring") }
                Text(
                    helperStatus,
                    style = MaterialTheme.typography.labelLarge
                )
                if (helperSaved && !helperProof) {
                    Text("The saved helper needs reactivation. Use Shizuku or Wireless ADB to create a verified connection.")
                } else if (connection == HelperConnection.AUTHENTICATION_FAILED) {
                    Text("Activate again. Grant Shizuku access or re-pair Wireless ADB if Android rejects its key.")
                }
                if (telemetryRunning && connection == HelperConnection.REACTIVATION_REQUIRED) {
                    Text("Start Shizuku and activate monitoring again, or reactivate using Wireless ADB.")
                }
                if (daemonMessage.isNotBlank()) Text(daemonMessage)
            }
        }

        item {
            Panel(contentPadding = 0.dp) {
                Column(Modifier.padding(Space.lg)) {
                    Text(
                        text = "Diagnostic permission (DUMP)",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Spacer(Modifier.height(Space.xs))
                    Text(
                        text = "Allows supported diagnostic reads under the app identity. Device restrictions still apply. The grant can remain after reboot, until revoked or the app is uninstalled.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(Space.md))
                    val dumpGranted = container.hub.hasDumpPermission()
                    Text(
                        text = if (dumpGranted) {
                            "Granted - the app reads the frame timings by itself."
                        } else {
                            "Not granted yet."
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Spacer(Modifier.height(Space.sm))
                    Row(horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
                        FilledTonalButton(
                            enabled = !dumpGranted,
                            onClick = {
                                scope.launch {
                                    container.hub.tryGrantDumpPermission()
                                    container.hub.refresh()
                                }
                            }
                        ) {
                            Text("Grant it now")
                        }
                        OutlinedButton(onClick = {
                            Diagnostics.copy(
                                context,
                                "pm grant ${context.packageName} android.permission.DUMP"
                            )
                        }) {
                            Text("Copy the command")
                        }
                    }
                }
            }
        }

        if (showAlternativeSetup) {

        item {
            Panel(contentPadding = 0.dp) {
                SetupOption(
                    title = "Start Shizuku",
                    // The permanent shell access makes Shizuku an alternative
                    // and not a requirement, and a badge that says the opposite
                    // sends the user after a setup that is not needed.
                    badge = if (dumpActive) "Alternative" else "Required",
                    description = "For phones without Wi-Fi, use ShizukuNext: start it from USB debugging, no PC needed. Grant Qstats permission above. Official Shizuku and wireless debugging work too. Qstats checks a real UserService command before it reports Connected.",
                    context = context
                )
            }
        }

        item { SectionHeader("Local ADB bridge (optional)") }

        item {
            Panel(contentPadding = 0.dp) {
                Column(Modifier.padding(Space.lg)) {
                    Text(
                        text = if (dumpActive) {
                            "Permanent shell access is on — no setup needed"
                        } else {
                            "One-time setup, then it reconnects by itself"
                        },
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Spacer(Modifier.height(Space.sm))
                    Text(
                        text = when {
                            dumpActive ->
                                "No ADB bridge, key, Wi‑Fi, PC or Shizuku is needed. The permanent " +
                                    "shell access above already reads the frame timings."
                            shizukuActive ->
                                "Shizuku is running with Qstats granted permission. It gives live FPS with no " +
                                    "ADB key and no Wi‑Fi. Turn on “Start on boot” so it comes back after every " +
                                    "restart. No Shizuku? Connect the phone to a PC with USB once, run " +
                                    "'adb tcpip 5555', unplug, then tap Set up bridge here."
                            else ->
                                "Easiest: keep Shizuku-Next running with Qstats granted permission. It gives " +
                                    "live FPS with no ADB key and no Wi‑Fi. Turn on “Start on boot” so it comes " +
                                    "back after every restart — that is the whole one-time setup. No Shizuku? " +
                                    "Connect the phone to a PC with USB once, run 'adb tcpip 5555', unplug, " +
                                    "then tap Set up bridge here and approve the “Allow USB debugging?” prompt. " +
                                    "Wireless debugging is another way to open the same port."
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(Space.md))
                    val adbLine = when {
                        dumpActive ->
                            "Diagnostic permission (DUMP) is active — Qstats reads live FPS from its own " +
                                "shell. No ADB bridge or key is needed; this survives every restart."
                        shizukuActive ->
                            "Shizuku is active — Qstats has shell access and reads live FPS. No ADB key is " +
                                "needed. Keep Shizuku “Start on boot” ON; it reconnects by itself after every " +
                                "restart."
                        status.adbReady && status.adbAuthorised ->
                            "Bridge: connected on 127.0.0.1:5555. Key saved — auto-reconnect is on."
                        status.adbReady ->
                            "Bridge: connected on 127.0.0.1:5555 — live FPS works now. Key not saved. " +
                                "Start Shizuku-Next and grant Qstats permission; then no key is needed."
                        adbAuth == AdbAuthState.PROMPT_SENT ->
                            "Bridge: waiting for the “Allow USB debugging?” prompt on your phone. " +
                                "Tick “Always allow”, tap Allow, then Reconnect."
                        adbAuth == AdbAuthState.STORED ->
                            "Bridge: key is trusted. Keep Shizuku running (or Wireless debugging ON); " +
                                "the port opens and reconnects by itself."
                        status.commandVerified ->
                            "Shizuku is active. Grant Qstats permission in Shizuku; the bridge then " +
                                "opens by itself. If it stays here, tap Set up bridge once."
                        status.detail.contains("permission", ignoreCase = true) ->
                            "Grant Qstats permission in Shizuku, then the bridge opens by itself."
                        else -> "Bridge: not set up yet. Start Shizuku (USB debugging works, no Wi-Fi needed), " +
                            "grant Qstats permission, then tap Set up bridge if needed."
                    }
                    Text(
                        text = adbLine,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    if (!shizukuActive && !dumpActive) {
                        Spacer(Modifier.height(Space.xs))
                        val fingerprint = status.adbFingerprint
                        Text(
                            text = if (fingerprint.isBlank()) {
                                "Key fingerprint: --"
                            } else {
                                "Key fingerprint: $fingerprint"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    val message = adbMessage
                    if (message != null) {
                        Spacer(Modifier.height(Space.sm))
                        Text(
                            text = message,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Spacer(Modifier.height(Space.md))
                    Row(horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
                        FilledTonalButton(
                            enabled = !checking,
                            onClick = {
                                checking = true
                                adbMessage = "Opening the local ADB bridge..."
                                scope.launch {
                                    val result = runCatching { container.hub.setupAdbBridge() }
                                        .getOrElse { it.describe() }
                                    val refreshed = runCatching { container.hub.refresh() }
                                        .getOrNull()
                                    if (refreshed?.commandVerified == true) {
                                        settings.setupCompleted.value = true
                                    }
                                    adbMessage = result
                                    checking = false
                                }
                            }
                        ) {
                            Text("Set up bridge")
                        }
                        OutlinedButton(
                            enabled = !checking,
                            onClick = {
                                checking = true
                                adbMessage = "Reconnecting to the local ADB bridge..."
                                scope.launch {
                                    val result = runCatching {
                                        container.hub.refresh(forceReconnect = true)
                                    }.getOrNull()
                                    adbMessage = result?.detail?.ifBlank { "Bridge rechecked." }
                                        ?: "Bridge recheck failed."
                                    checking = false
                                }
                            }
                        ) {
                            Text("Reconnect")
                        }
                        // Forgets that the phone keeps the key. The next setup
                        // starts from scratch, which is what a phone needs
                        // after its trust was dropped - a wipe, a change of the
                        // debugging authorisation, or a ROM that never kept
                        // the key in the first place.
                        OutlinedButton(
                            enabled = !checking && status.adbAuthorised,
                            onClick = {
                                checking = true
                                adbMessage = "Forgetting the saved key..."
                                scope.launch {
                                    container.hub.resetAdbAuthorisation()
                                    val refreshed = runCatching {
                                        container.hub.refresh()
                                    }.getOrNull()
                                    adbMessage = refreshed?.detail?.ifBlank {
                                        "The saved key was forgotten. Tap Set up bridge to pair again."
                                    } ?: "The saved key was forgotten."
                                    checking = false
                                }
                            }
                        ) {
                            Text("Forget key")
                        }
                    }
                    if (!shizukuActive && !dumpActive && status.adbReady && !status.adbAuthorised) {
                        Spacer(Modifier.height(Space.xs))
                        FilledTonalButton(
                            enabled = !checking,
                            onClick = {
                                checking = true
                                adbMessage = "Installing Qstats' key with Shizuku..."
                                scope.launch {
                                    val result = runCatching { container.hub.installKeyWithShizuku() }
                                        .getOrElse { it.describe() }
                                    val refreshed = runCatching { container.hub.refresh() }
                                        .getOrNull()
                                    if (refreshed?.adbAuthorised == true) {
                                        settings.setupCompleted.value = true
                                    }
                                    adbMessage = result
                                    checking = false
                                }
                            }
                        ) {
                            Text("Install key")
                        }
                    }
                    Spacer(Modifier.height(Space.sm))
                    Row(horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
                        OutlinedButton(
                            onClick = {
                                runCatching {
                                    context.startActivity(
                                        Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
                                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    )
                                }.onFailure { adbMessage = it.describe() }
                            }
                        ) {
                            Text("Developer options")
                        }
                        OutlinedButton(
                            onClick = {
                                Diagnostics.copy(
                                    context,
                                    "Qstats local ADB setup - pick ONE way to open port 5555\n" +
                                        "\n" +
                                        "A) NO Wi-Fi, NO Shizuku (PC + USB cable, one time):\n" +
                                        "   1. Developer options -> USB debugging ON.\n" +
                                        "   2. Connect phone to PC with USB cable.\n" +
                                        "   3. On the PC run: adb tcpip 5555\n" +
                                        "   4. Unplug the cable.\n" +
                                        "   5. In Qstats tap Set up bridge.\n" +
                                        "   6. On the phone prompt tick “Always allow” and match: ${status.adbFingerprint}\n" +
                                        "\n" +
                                        "B) NO PC: install ShizukuNext, start it from USB debugging, grant Qstats permission, then tap Set up bridge.\n" +
                                        "\n" +
                                        "After the key is saved once, Qstats reconnects by itself on 127.0.0.1 - offline, no PC and no Wi-Fi needed."
                                )
                                adbMessage = "Setup steps copied - paste them where needed."
                            }
                        ) {
                            Text("Copy steps")
                        }
                    }
                }
            }
        }

        item {
            Panel(contentPadding = 0.dp) {
                SettingRow(
                    title = "Usage access",
                    supporting = if (hasUsageAccess(context)) {
                        "On. Qstats can use it when the window manager cannot name the foreground app."
                    } else {
                        "Off. Open settings, find Qstats and switch it on."
                    },
                    trailing = {
                        OutlinedButton(
                            onClick = {
                                runCatching {
                                    usageAccessLauncher.launch(
                                        Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)
                                    )
                                }
                            }
                        ) {
                            Text("Open settings")
                        }
                    }
                )
            }
        }

        }

        item { SectionHeader("Banking app protection") }

        item {
            Panel(contentPadding = 0.dp) {
                SettingRow(
                    title = "Hide overlay in banking apps",
                    supporting = "No root, no accessibility, no device admin. The overlay steps " +
                        "aside for banking and payment apps.",
                    trailing = {
                        Switch(
                            checked = protectApps,
                            onCheckedChange = { settings.protectBankApps.value = it }
                        )
                    }
                )
                if (installed.isEmpty()) {
                    Text(
                        text = "No banking app detected on this device.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(Space.lg)
                    )
                } else {
                    PanelDivider()
                    installed.forEach { (pkg, label) ->
                        SettingRow(
                            title = readableAppName(pkg, label),
                            supporting = pkg,
                            titleMaxLines = 1,
                            trailing = {
                                val extra = extraProtected.split(",").map { it.trim() }
                                    .filter { it.isNotEmpty() }
                                val enabled = pkg in ProtectedApps.KNOWN || pkg in extra
                                Switch(
                                    checked = enabled,
                                    onCheckedChange = { checked ->
                                        val current = extra.toMutableSet()
                                        if (checked) current.add(pkg) else current.remove(pkg)
                                        settings.setProtectedPackages(current)
                                    }
                                )
                            }
                        )
                    }
                }
            }
        }

        item { SectionHeader("Monitoring") }

        item {
            Panel(contentPadding = 0.dp) {
                Column(Modifier.padding(horizontal = Space.lg, vertical = Space.md)) {
                    ValueSlider(
                        label = "Sampling interval",
                        valueText = "$interval ms",
                        value = interval.toFloat(),
                        onValueChange = { settings.sampleIntervalMs.value = it.toInt() },
                        valueRange = 200f..2000f,
                        steps = 8
                    )
                    ValueSlider(
                        label = "Smoothness target",
                        valueText = "$threshold fps",
                        value = threshold.toFloat(),
                        onValueChange = { settings.fpsThreshold.value = it.toInt() },
                        valueRange = 24f..120f,
                        steps = 19
                    )
                }
            }
        }

        item { SectionHeader("Dashboard") }

        item {
            Panel {
                Text(
                    text = "What the Monitor screen shows",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = Space.sm)
                )
                DashboardCustomisation(
                    cards = dashboardCards,
                    graphs = dashboardGraphs,
                    onCardsChange = { keys ->
                        settings.dashboardCards.value =
                            DashboardMetric.cards.filter { it.key in keys }.joinToString(",") { it.key }
                    },
                    onGraphsChange = { keys ->
                        settings.dashboardGraphs.value =
                            DashboardMetric.graphs.filter { it.key in keys }.joinToString(",") { it.key }
                    }
                )
            }
        }

        item { SectionHeader("Appearance") }

        item {
            Panel(contentPadding = 0.dp) {
                Column(Modifier.padding(horizontal = Space.lg, vertical = Space.md)) {
                    SegmentedOptions(
                        options = listOf("System", "Light", "Dark"),
                        selected = themeMode.lowercase().replaceFirstChar { it.uppercase() },
                        onSelect = { picked ->
                            val mode = ThemeMode.entries.firstOrNull {
                                it.name.equals(picked, ignoreCase = true)
                            }
                            settings.themeMode.value = (mode ?: ThemeMode.SYSTEM).name
                        }
                    )
                }
                PanelDivider()
                SettingRow(
                    title = "Material You colours",
                    supporting = "Follow the wallpaper palette instead of the built-in one.",
                    trailing = {
                        Switch(
                            checked = dynamicColor,
                            onCheckedChange = { settings.dynamicColor.value = it }
                        )
                    }
                )
            }
        }

        item { SectionHeader("Backup") }

        item {
            Panel(contentPadding = 0.dp) {
                SettingRow(
                    title = "Export backup",
                    supporting = "Writes every recorded session and all settings into one JSON file.",
                    trailing = {
                        Icon(
                            imageVector = Icons.Rounded.Upload,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp)
                        )
                    },
                    onClick = {
                        runCatching {
                            val file = Backup.export(context, container.store, settings)
                            val uri = FileProvider.getUriForFile(
                                context,
                                "${context.packageName}.files",
                                file
                            )
                            val send = Intent(Intent.ACTION_SEND).apply {
                                type = "application/json"
                                putExtra(Intent.EXTRA_STREAM, uri)
                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            }
                            context.startActivity(Intent.createChooser(send, "Export Qstats backup"))
                            backupMessage = "Backup ready to share."
                        }.onFailure {
                            backupMessage = "The backup could not be created."
                        }
                    }
                )
                PanelDivider()
                SettingRow(
                    title = "Import backup",
                    supporting = "Reads a backup file and puts your sessions and settings back.",
                    trailing = {
                        Icon(
                            imageVector = Icons.Rounded.Download,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp)
                        )
                    },
                    onClick = { importLauncher.launch(arrayOf("application/json", "text/plain")) }
                )
                backupMessage?.let { message ->
                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(Space.lg)
                    )
                }
            }
        }

        item { SectionHeader("About") }

        item {
            Panel {
                MetricLine(
                    label = "Version",
                    value = buildString {
                        append(pkg?.versionName ?: "unknown")
                        append(" (")
                        append(pkg?.let { info ->
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                                info.longVersionCode
                            } else {
                                @Suppress("DEPRECATION")
                                info.versionCode.toLong()
                            }
                        } ?: 0L)
                        append(")")
                    },
                    accent = MaterialTheme.colorScheme.onSurface
                )
                MetricLine(
                    label = "Android",
                    value = "API ${Build.VERSION.SDK_INT}",
                    accent = MaterialTheme.colorScheme.onSurface
                )
                MetricLine(
                    label = "Privilege model",
                    value = "shell, no root required",
                    accent = MaterialTheme.colorScheme.onSurface
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = Space.sm),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Shield,
                        contentDescription = null,
                        tint = MaterialTheme.status.good,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = "No accessibility, no device admin, no hooking.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = Space.sm)
                    )
                }
            }
        }
    }
}

@Composable
private fun SetupOption(
    title: String,
    description: String,
    context: Context,
    command: String? = null,
    footnote: String? = null,
    badge: String? = null
) {
    Column(Modifier.padding(Space.lg)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface
            )
            if (badge != null) {
                Spacer(Modifier.width(Space.sm))
                // A requirement is not a health reading, so it stays a neutral chip.
                StatusPill(
                    text = badge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textColor = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        Text(
            text = description,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = Space.xs)
        )
        if (command != null) {
            Spacer(Modifier.size(Space.md))
            TerminalBlock(
                text = command,
                onCopy = {
                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    clipboard.setPrimaryClip(ClipData.newPlainText("Qstats command", command))
                }
            )
        }
        if (footnote != null) {
            Text(
                text = footnote,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = Space.sm)
            )
        }
    }
}


internal fun helperStatusLabel(
    enabled: Boolean, monitoring: Boolean, saved: Boolean, proof: Boolean, connection: HelperConnection
): String = when {
    !saved -> "Helper not activated"
    !enabled -> "Monitoring disabled · credentials saved"
    !monitoring -> "Monitoring idle · credentials saved"
    connection == HelperConnection.CONNECTED && !proof -> "Legacy helper connected"
    connection == HelperConnection.CONNECTED -> "Verified helper connected"
    !proof -> "Legacy helper · reactivate"
    connection == HelperConnection.IDLE -> "Helper subscription idle"
    else -> connection.label
}
