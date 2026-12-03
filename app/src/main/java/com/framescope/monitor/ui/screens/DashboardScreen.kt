package com.framescope.monitor.ui.screens
import com.framescope.monitor.daemon.HelperConnection
import com.framescope.monitor.core.measurementLabel
import com.framescope.monitor.core.positiveMeasurementText

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import com.framescope.monitor.ui.Diagnostics
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import android.content.Context
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.framescope.monitor.AppContainer
import com.framescope.monitor.BuildConfig
import com.framescope.monitor.core.CrashLog
import com.framescope.monitor.core.FpsState
import com.framescope.monitor.core.isFpsReadingIdle
import com.framescope.monitor.core.SystemMetric
import com.framescope.monitor.core.SystemMetrics
import com.framescope.monitor.core.deviceTemperatureC
import com.framescope.monitor.core.finiteOrNull
import com.framescope.monitor.core.thermalStatusLabel
import com.framescope.monitor.shell.AccessState
import com.framescope.monitor.ui.components.BarMeter
import com.framescope.monitor.ui.components.FpsGauge
import com.framescope.monitor.ui.components.InfoRow
import com.framescope.monitor.ui.components.MetricLine
import com.framescope.monitor.ui.components.MiniStat
import com.framescope.monitor.ui.components.Panel
import com.framescope.monitor.ui.components.SectionHeader
import com.framescope.monitor.ui.components.Sparkline
import com.framescope.monitor.ui.components.StatCell
import com.framescope.monitor.ui.components.StatusPill
import com.framescope.monitor.ui.components.TerminalBlock
import com.framescope.monitor.ui.components.fpsStateColor
import com.framescope.monitor.ui.theme.FrameScopePalette
import com.framescope.monitor.ui.theme.MonoBlock
import com.framescope.monitor.ui.theme.MonoInline
import com.framescope.monitor.ui.theme.metric
import com.framescope.monitor.ui.theme.Space
import com.framescope.monitor.ui.theme.status
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

@Composable
fun DashboardScreen(
    container: AppContainer,
    onOpenSettings: () -> Unit,
    bottomPadding: Dp = Space.xl,
    onRequestScreenRecord: () -> Unit = {}
) {
    val monitoring by container.engine.monitoring.collectAsState()
    val helperStatus by container.daemonClient.connection.collectAsState()
    val saveStatus by container.engine.recordingSaveStatus.collectAsState()
    val fps by container.engine.fps.collectAsState()
    val system by container.engine.system.collectAsState()
    val live by container.engine.live.collectAsState()
    val recording by container.engine.recording.collectAsState()
    val foreground by container.engine.foregroundApp.collectAsState()
    val screenForeground by container.engine.screenForegroundApp.collectAsState()
    val selfForeground = screenForeground == BuildConfig.APPLICATION_ID
    val status by container.hub.status.collectAsState()
    val diagnostic by container.engine.diagnostic.collectAsState()
    val liveSeries by container.engine.liveSeries.collectAsState()
    val liveHistory by container.engine.liveHistory.collectAsState()
    var customising by remember { mutableStateOf(false) }
    val cardKeys = container.settings.dashboardCards.flow.collectAsState().value
        .let { DashboardMetric.keysOf(it) }
    val graphKeys = container.settings.dashboardGraphs.flow.collectAsState().value
        .let { DashboardMetric.keysOf(it) }
    val scope = rememberCoroutineScope()
    val layer by container.engine.measuredLayer.collectAsState()
    val threshold = container.settings.fpsThreshold.flow.collectAsState().value
    val context = LocalContext.current
    var crash by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { crash = CrashLog.last(context) }
    val measuring by container.settings.measurementEnabled.flow.collectAsState()
    val setupDone by container.settings.setupCompleted.flow.collectAsState()

    val accessColor = if (status.state == AccessState.READY) {
        MaterialTheme.status.good
    } else {
        MaterialTheme.status.warn
    }

    // The screen owns its own header. A header that floats over the list lets
    // the content scroll under it, and the numbers of the chart end up behind
    // the title and the status bar.
    val screenBg = MaterialTheme.colorScheme.background
    val listState = rememberLazyListState()

    // The memory of the phone, as a pair of numbers a person can read. The
    // kernel hands it over with seven decimals; the card shows one.
    val liveSystem = system.copy(
        ramUsedGb = system.ramUsedGb?.let { Math.round(it * 10f) / 10f },
        ramTotalGb = system.ramTotalGb?.let { Math.round(it * 10f) / 10f }
    )

    // The cards that have something to say. A metric that cannot be read is
    // left out of the line that names the reason, when the reason would point
    // at a problem that is not there: a paused measurement and a GPU the
    // chip does not publish are not faults, and the panel above the cards
    // already says the measurement is paused.
    val liveMetrics = DashboardMetric.fromKeys(cardKeys, DashboardMetric.cards)
        .filterNot { metric ->
            when (metric) {
                DashboardMetric.FPS, DashboardMetric.FRAME_TIME -> !measuring
                DashboardMetric.GPU -> status.state == AccessState.READY &&
                    system.gpuPercent == null
                else -> false
            }
        }

    Column(modifier = Modifier.fillMaxSize().background(screenBg)) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(screenBg)
                .statusBarsPadding()
                .padding(horizontal = Space.gutter)
                .padding(top = Space.sm, bottom = Space.sm)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = "Monitor",
                        style = MaterialTheme.typography.headlineLarge,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = when {
                            !measuring -> "Monitoring disabled"
                            !monitoring -> "Monitoring idle"
                            selfForeground -> "Standby · open an app or game to measure"
                            else -> foreground?.let { "Monitoring $it" } ?: "Waiting for a foreground app"
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                StatusPill(
                    text = when {
                        helperStatus == HelperConnection.CONNECTED -> "Helper connected"
                        status.commandVerified -> "Shell verified"
                        helperStatus == HelperConnection.CONNECTING || helperStatus == HelperConnection.RECONNECTING -> "Connecting to helper"
                        !status.binderAvailable -> "Shizuku stopped"
                        !status.permissionGranted -> "Permission needed"
                        status.state == AccessState.UNAVAILABLE -> "Connection error"
                        status.userServiceConnected -> "Verifying"
                        else -> "Connecting"
                    },
                    color = accessColor,
                    modifier = Modifier.padding(start = Space.sm)
                )
            }
        }

        LazyColumn(
                state = listState,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .clipToBounds(),
                contentPadding = PaddingValues(
                    start = Space.gutter,
                    end = Space.gutter,
                    top = Space.sm,
                    bottom = bottomPadding
                ),
                verticalArrangement = Arrangement.spacedBy(Space.sm)
            ) {
            if (crash != null) {
                item { CrashPanel(crash.orEmpty(), context) }
            }

            if (monitoring && measuring &&
                (helperStatus == HelperConnection.REACTIVATION_REQUIRED ||
                    helperStatus == HelperConnection.AUTHENTICATION_FAILED)
            ) {
                item {
                    AccessBanner(
                        title = helperStatus.label,
                        detail = "Open Settings to activate monitoring with Shizuku or Wireless ADB. Other measurement sources can still be used when available.",
                        onOpenSettings = onOpenSettings
                    )
                }
            } else if (status.state != AccessState.READY && helperStatus == HelperConnection.IDLE) {
                // Shizuku only gates the readings that genuinely need a privileged shell.
                // The native ones - battery, memory, refresh rate - keep working, so this
                // is a note about what is missing rather than a blocker for everything.
                item {
                    AccessBanner(
                        title = if (setupDone) "Frame timing needs Shizuku" else "Privileged access needed",
                        detail = if (setupDone) {
                            status.detail.ifBlank {
                                "Shizuku is not answering, so the frame rate and the CPU and GPU " +
                                    "readings are paused. Battery, memory and refresh rate keep working."
                            }
                        } else {
                            status.detail.ifBlank {
                                "Run the one-time setup to unlock the frame rate. Battery, memory " +
                                    "and refresh rate work without it."
                            }
                        },
                        onOpenSettings = onOpenSettings
                    )
                }
            } else if (!selfForeground && !fps.valid && !diagnostic.isNullOrBlank()) {
                item {
                    AccessBanner(
                        title = "No frame data yet",
                        detail = diagnostic.orEmpty(),
                        onOpenSettings = onOpenSettings
                    )
                }
            }

            // The reading comes first. Everything below it explains the reading.
            item {
                HeroPanel(
                    fps = if (measuring && !selfForeground) fps else FpsState(),
                    layer = if (measuring && !selfForeground) layer else null,
                    threshold = threshold,
                    system = system,
                    standby = selfForeground
                )
            }

            item {
                MeasurementPanel(
                    measuring = measuring,
                    onToggle = {
                    // One action turns the measurement on, and the overlay uses
                    // the same one: the two cannot drift apart.
                    if (measuring) {
                        container.settings.measurementEnabled.value = false
                    } else {
                        container.engine.startMeasurement()
                    }
                }
                )
            }

            if (selfForeground) {
                item {
                    SelfMeasureNotice()
                }
            }

            item {
                SectionHeader("Live metrics") {
                    TextButton(
                        onClick = { customising = !customising },
                        modifier = Modifier.padding(end = Space.sm)
                    ) {
                        Text(if (customising) "Done" else "Customise")
                    }
                }
            }

            if (customising) {
                item {
                    Panel {
                        Text(
                            text = "Choose what the dashboard shows",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.height(Space.sm))
                        DashboardCustomisation(
                            cards = cardKeys,
                            graphs = graphKeys,
                            onCardsChange = { keys ->
                                container.settings.dashboardCards.value =
                                    DashboardMetric.cards.filter { it.key in keys }.joinToString(",") { it.key }
                            },
                            onGraphsChange = { keys ->
                                container.settings.dashboardGraphs.value =
                                    DashboardMetric.graphs.filter { it.key in keys }.joinToString(",") { it.key }
                            }
                        )
                    }
                }
            }

            item {
                LiveMetricCards(
                    fps = if (measuring && !selfForeground) fps else FpsState(),
                    system = liveSystem,
                    history = liveHistory,
                    threshold = threshold,
                    metrics = liveMetrics,
                    standby = selfForeground
                )
            }

            // The readings the grid above does not carry. They used to live in a
            // second grid of their own, which showed the CPU, the temperature, the
            // memory and the power a second time.
            item {
                // A chip that does not expose a GPU node has no clock to show.
                // An empty "--" next to "needs Shizuku" sends the user looking for
                // a problem that is not there.
                DeviceExtrasPanel(
                    system = system,
                    showGpu = system.gpuFreqMHz != null || status.state != AccessState.READY
                )
            }

            // A graph without readings is left out, and so is the title of the
            // section: an empty section says less than no section.
            val chosenGraphs = DashboardMetric.fromKeys(graphKeys, DashboardMetric.graphs)
                .filter { livePointsOf(it, liveHistory).size >= 2 }
            if (chosenGraphs.isNotEmpty()) {
                item { SectionHeader("Live graphs") }

                item {
                    LiveGraphs(
                        fps = if (measuring) fps else FpsState(),
                        system = system,
                        history = liveHistory,
                        threshold = threshold,
                        metrics = chosenGraphs
                    )
                }
            }

            item { SectionHeader("Frame rate history") }

            item { HistoryPanel(fps = fps, series = liveSeries, layer = layer, threshold = threshold) }

            item { SectionHeader("Session") }

            item {
                SessionPanel(
                    recording = recording,
                    saveStatus = saveStatus,
                    avgFps = live.avgFps,
                    maxFps = live.maxFps,
                    minFps = live.minFps,
                    low1 = live.low1Percent,
                    low5 = live.low5Percent,
                    smoothness = live.smoothness,
                    totalFrames = live.totalFrames,
                    jankFrames = live.jankFrames,
                    durationMs = live.durationMs,
                    maxTempC = live.maxTempC,
                    avgCpu = live.avgCpu,
                    peakThermalStatus = live.peakThermalStatus,
                    throttledSeconds = live.throttledSeconds,
                    threshold = threshold,
                    onToggleRecording = {
                        if (recording) {
                            container.engine.stopRecordingManually()
                        } else {
                            onRequestScreenRecord()
                        }
                    }
                )
            }

            item { SectionHeader("Device") }

            item { DevicePanel(system) }

            item { DiagnosticsRow(container = container) }
        }
    }
}

@Composable
private fun AccessBanner(title: String, detail: String, onOpenSettings: () -> Unit) {
    val warn = MaterialTheme.status.warn
    Panel(
        containerColor = MaterialTheme.status.warnContainer,
        borderColor = MaterialTheme.status.warnContainer,
        contentColor = MaterialTheme.status.onWarnContainer
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = Icons.Rounded.Warning,
                contentDescription = null,
                tint = warn,
                modifier = Modifier.size(20.dp)
            )
            Column(Modifier.padding(start = Space.md).weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.status.onWarnContainer
                )
                Text(
                    text = detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.status.onWarnContainer,
                    modifier = Modifier.padding(top = Space.xs)
                )
            }
            Spacer(Modifier.width(Space.sm))
            Button(
                onClick = onOpenSettings,
                colors = ButtonDefaults.buttonColors(
                    containerColor = warn,
                    contentColor = MaterialTheme.status.onWarn
                )
            ) {
                Text("Set up")
            }
        }
    }
}

@Composable
private fun HeroPanel(
    fps: FpsState,
    layer: String?,
    threshold: Int,
    system: SystemMetrics,
    standby: Boolean = false
) {
    val readingAvailable = !standby && !isFpsReadingIdle(fps)
    val shownFps = if (readingAvailable) fps.fps else 0f
    val stateColor = if (standby) MaterialTheme.status.idle else frameRateStatusColor(fps, threshold)
    val ceiling = maxOf(threshold * 1.6f, 90f)
    val stateText = if (standby) "Standby" else frameRateStatus(fps, threshold)
    val palette = MaterialTheme.metric

    Panel(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh) {
        BoxWithConstraints {
            // The gauge and the numbers only sit side by side when there is room for both.
            // On a narrow phone the reading stays square and the numbers go under it.
            val stacked = maxWidth < 320.dp

            val details: @Composable ColumnScope.() -> Unit = {
                // The state of the reading, in words. The gauge already carries the
                // colour, so this chip is only the name of the state.
                StatusPill(
                    text = stateText,
                    color = stateColor,
                    textColor = MaterialTheme.colorScheme.onSurface
                )
                Spacer(Modifier.height(Space.md))

                // The numbers of the reading, each on its own scale. The frame rate
                // of the panel, the frame rate the game asks for and the frame rate
                // that was measured are three different things and are told apart.
                Row(Modifier.fillMaxWidth()) {
                    MiniStat(
                        // The smoothness floor of the app, not the rate of the
                        // panel. The panel is told apart further down.
                        label = "Smooth",
                        value = "$threshold",
                        unit = "fps",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f)
                    )
                    MiniStat(
                        label = "Cap",
                        value = fps.detectedCapFps?.takeIf { readingAvailable }?.toString() ?: "--",
                        unit = "fps",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f)
                    )
                    MiniStat(
                        label = "Frame time",
                        value = if (readingAvailable) String.format("%.1f", fps.frameTimeMs) else "--",
                        unit = "ms",
                        color = palette.frameTime,
                        modifier = Modifier.weight(1f)
                    )
                }
                Spacer(Modifier.height(Space.sm))
                Row(Modifier.fillMaxWidth()) {
                    MiniStat(
                        label = "1% frame low",
                        value = fps.low1PercentFps?.takeIf { readingAvailable }
                            ?.let { String.format("%.0f", it) } ?: "--",
                        unit = "fps",
                        color = palette.fps,
                        modifier = Modifier.weight(1f)
                    )
                    MiniStat(
                        label = "5% frame low",
                        value = fps.low5PercentFps?.takeIf { readingAvailable }
                            ?.let { String.format("%.0f", it) } ?: "--",
                        unit = "fps",
                        color = palette.fps,
                        modifier = Modifier.weight(1f)
                    )
                    MiniStat(
                        // The rate of the panel itself. It is not the target of
                        // the game, and saying so keeps the two apart.
                        label = "Display",
                        // The rate the panel can do. The kernel gives it as a
                        // float with four decimals - "120.0000 Hz" is noise -
                        // and a screen that can do 144 says so.
                        value = (system.refreshHzMax ?: system.refreshHz)
                            ?.let { "${it.roundToInt()} Hz" } ?: "--",
                        unit = "",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f)
                    )
                }

                Spacer(Modifier.height(Space.sm))
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Spacer(Modifier.height(Space.sm))

                // Where the number comes from and how old it is. A frame rate
                // without these cannot be judged.
                InfoRow(
                    label = "Source",
                    value = fps.measurementLabel(),
                    valueColor = MaterialTheme.colorScheme.onSurfaceVariant
                )
                InfoRow(
                    label = "Sample age",
                    value = if (readingAvailable) "${fps.sampleAgeMs} ms" else "--",
                    valueColor = MaterialTheme.colorScheme.onSurfaceVariant
                )
                InfoRow(
                    label = "Measured over",
                    value = if (readingAvailable) "${fps.measurementWindowMs} ms" else "--",
                    valueColor = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (readingAvailable && !fps.capCause.isNullOrBlank()) {
                    InfoRow(
                        label = "Cap cause",
                        value = fps.capCause,
                        valueColor = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (!readingAvailable && !fps.reason.isNullOrBlank()) {
                    Text(
                        text = fps.reason,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = Space.xs)
                    )
                }
                if (readingAvailable && layer != null && fps.source.startsWith("SurfaceFlinger")) {
                    Text(
                        text = layer,
                        style = MonoInline.copy(fontSize = FrameScopePalette.sizeCaption),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = Space.xs)
                    )
                }
            }

            if (stacked) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    FpsGauge(
                        value = shownFps,
                        target = threshold,
                        maxValue = ceiling,
                        diameter = 184.dp
                    )
                    Spacer(Modifier.height(Space.md))
                    Column(Modifier.fillMaxWidth()) { details() }
                }
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    FpsGauge(
                        value = shownFps,
                        target = threshold,
                        maxValue = ceiling,
                        diameter = 152.dp
                    )
                    Spacer(Modifier.width(Space.lg))
                    Column(Modifier.weight(1f)) { details() }
                }
            }
        }
    }
}

/**
 * Qstats measures the app in front of it. While Qstats itself is in front the
 * last target is paused in the background; that is standby, not a failed reading.
 */
@Composable
private fun SelfMeasureNotice() {
    Panel(
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        borderColor = MaterialTheme.colorScheme.outlineVariant
    ) {
        Text(
            text = "Switch to an app or game to measure",
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurface
        )
        Text(
            text = "Frame rate is paused while Qstats is in front. The reading returns " +
                "as soon as another app takes the screen.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = Space.xs)
        )
    }
}

/**
 * The master switch of the measurement.
 *
 * With it off nothing is sampled and no overlay is drawn, so the state of the
 * app is visible at a glance instead of having to be guessed from a stale
 * reading.
 */
@Composable
private fun MeasurementPanel(measuring: Boolean, onToggle: () -> Unit) {
    Panel {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = if (measuring) "Measurement is running" else "Measurement paused",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = if (measuring) {
                        "The frame rate is sampled and the overlay follows."
                    } else {
                        "Nothing is sampled and the overlay is hidden."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = Space.xs)
                )
            }
            Spacer(Modifier.width(Space.md))
            if (measuring) {
                FilledTonalButton(
                    onClick = onToggle,
                    colors = ButtonDefaults.filledTonalButtonColors(
                        containerColor = MaterialTheme.status.criticalContainer,
                        contentColor = MaterialTheme.status.onCriticalContainer
                    )
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Stop,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Text("Pause", modifier = Modifier.padding(start = Space.sm))
                }
            } else {
                FilledTonalButton(onClick = onToggle) {
                    Icon(
                        imageVector = Icons.Rounded.PlayArrow,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Text("Resume", modifier = Modifier.padding(start = Space.sm))
                }
            }
        }
    }
}

/**
 * The last crash, if the app died on the previous run.
 *
 * Without this the only sign of a crash is an app that does not open.
 */
@Composable
private fun CrashPanel(text: String, context: Context) {
    var dismissed by remember { mutableStateOf(false) }
    if (dismissed) return

    Panel {
        Text(
            text = "The app crashed on the last run",
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.status.critical
        )
        Text(
            text = text,
            style = MonoBlock,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = Space.sm)
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = Space.sm),
            horizontalArrangement = Arrangement.spacedBy(Space.sm)
        ) {
            OutlinedButton(onClick = { Diagnostics.copy(context, text) }) {
                Text("Copy")
            }
            OutlinedButton(
                onClick = {
                    CrashLog.clear(context)
                    dismissed = true
                }
            ) {
                Text("Dismiss")
            }
        }
    }
}

/**
 * What the last sample attempt saw, layer by layer.
 *
 * When a reading is wrong this is the evidence: which layers the app owned,
 * how many frames each returned and why one was kept and the others dropped.
 */
/** Makes copied evidence harmless if it is pasted into a shell by mistake. */
private fun shellSafeText(text: String): String =
    text.lines().joinToString("\n") { line -> if (line.isBlank()) "#" else "# $line" }

/**
 * One button that copies the evidence for a wrong reading.
 *
 * The output goes to the clipboard so it can be pasted straight into a chat,
 * which is far easier than reading it off a phone screen.
 */
@Composable
private fun DiagnosticsRow(container: AppContainer) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val status by container.hub.status.collectAsState()
    val lastMeasured by container.engine.lastMeasuredPackage.collectAsState()
    val layer by container.engine.measuredLayer.collectAsState()
    var message by remember { mutableStateOf<String?>(null) }
    var running by remember { mutableStateOf(false) }
    var probeOutput by remember { mutableStateOf("") }
    var probing by remember { mutableStateOf(false) }
    // The raw output is folded away until it is asked for.
    var showRawOutput by remember { mutableStateOf(false) }

    Panel {
        Text(
            text = "Wrong numbers? Copy the diagnostics and send them over. It shows exactly " +
                "what FrameScope saw.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = Space.md),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Space.sm)
        ) {
            FilledTonalButton(
                enabled = !probing,
                onClick = {
                    probing = true
                    probeOutput = "Reading the layers..."
                    scope.launch {
                        val pkg = lastMeasured
                        val result = container.hub.execOrNull(
                            Diagnostics.probeCommand(pkg, layer, container.engine.debugFrameLogText()),
                            20_000
                        )
                        probeOutput = if (result == null) {
                            "No privileged shell is connected. Start Shizuku or set up the local ADB bridge."
                        } else {
                            (result.out + "\n" + result.err).trim()
                        }
                        probing = false
                    }
                },
                modifier = Modifier
                    .weight(1f)
                    .height(44.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Refresh,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    if (lastMeasured.isNullOrBlank()) "Raw probe" else "Raw probe (${lastMeasured})",
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = Space.sm)
                )
            }
            FilledTonalButton(
                enabled = !running,
                onClick = {
                    running = true
                    message = null
                    scope.launch {
                        // One button means one clipboard: the report and the raw
                        // probe for the last measured game are copied together.
                        val pkg = lastMeasured
                        val probe = container.hub.execOrNull(
                            Diagnostics.probeCommand(
                                pkg,
                                layer,
                                container.engine.debugFrameLogText()
                            ),
                            20_000
                        )
                        val probeText = probe?.let { (it.out + "\n" + it.err).trim() }
                            ?.takeIf { it.isNotEmpty() }
                            ?: "The raw probe could not run."
                        probeOutput = probeText
                        val result = container.hub.execOrNull(Diagnostics.command, 20_000)
                        val shell = result?.let { (it.out + "\n" + it.err).trim() }
                            ?.takeIf { it.isNotEmpty() }
                            ?: "Shizuku is unavailable. Start it and complete setup first."
                        val report = com.framescope.monitor.metrics.DiagnosticsReport.build(
                            context = context,
                            hub = container.hub,
                            engine = container.engine,
                            settings = container.settings,
                            shellOutput = shell
                        )
                        val text = report + "\n\n--- raw probe for " +
                            (pkg ?: "the last app") + " ---\n" + probeText
                        Diagnostics.copy(context, shellSafeText(text))
                        message = "Copied report + raw probe - paste it in the chat."
                        running = false
                    }
                },
                modifier = Modifier.size(44.dp),
                shape = MaterialTheme.shapes.medium,
                contentPadding = PaddingValues(0.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.ContentCopy,
                    contentDescription = "Copy the report and the raw probe",
                    modifier = Modifier.size(18.dp)
                )
            }
        }
        if (message != null) {
            Text(
                text = message.orEmpty(),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = Space.sm)
            )
        }
        // The probe runs by itself when the screen opens so the answer is ready to
        // read, but it never touches the clipboard. Copy all already includes the
        // raw probe, and an automatic copy here would overwrite the full report the
        // user just copied as soon as this screen opens again.
        LaunchedEffect(Unit) {
            val pkg = lastMeasured
            val result = container.hub.execOrNull(
                Diagnostics.probeCommand(pkg, layer, container.engine.debugFrameLogText()),
                20_000
            )
            probeOutput = if (result == null) {
                "No privileged shell is connected. Start Shizuku or set up the local ADB bridge."
            } else {
                (result.out + "\n" + result.err).trim()
            }
        }

        if (probeOutput.isNotEmpty()) {
            Spacer(Modifier.height(Space.md))
            // The raw answer of the device is forty lines of terminal output.
            // It is the evidence for a wrong reading, so it belongs to the
            // diagnostics - but it is not read on the screen, and it is folded
            // away until it is asked for.
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { showRawOutput = !showRawOutput },
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (showRawOutput) {
                        "Hide raw SurfaceFlinger output"
                    } else {
                        "Show raw SurfaceFlinger output"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.weight(1f)
                )
                Icon(
                    imageVector = if (showRawOutput) {
                        Icons.Rounded.ExpandLess
                    } else {
                        Icons.Rounded.ExpandMore
                    },
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp)
                )
            }
            if (showRawOutput) {
                Spacer(Modifier.height(Space.sm))
                Text(
                    text = "What SurfaceFlinger answers for " +
                        (lastMeasured ?: "the last app") + " - a screenshot of this is enough to fix it.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(Space.sm))
                // The same marker is printed by the probe, but it is easy to miss in
                // a long terminal block. Showing it here means the capture is always
                // identifiable by eye, even before the text is copied anywhere.
                Text(
                    text = "captured_from=${lastMeasured ?: "none"} at=" +
                        (container.engine.debugFrameLog().lastOrNull()?.first?.toString() ?: "0"),
                    style = MonoInline.copy(fontSize = FrameScopePalette.sizeCaption),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(Space.xs))
                TerminalBlock(text = probeOutput, maxLines = 40)
            }
        }
    }
}

/**
 * The readings the telemetry grid does not carry.
 *
 * The grid above shows the CPU, the GPU, the temperature, the memory and the
 * power. What is left - the clock of the GPU, the battery, the thermal state
 * and how far the phone has cooled - belongs here, so no number is shown
 * twice on the same screen.
 */
@Composable
private fun DeviceExtrasPanel(system: SystemMetrics, showGpu: Boolean = true) {
    val temp = system.deviceTemperatureC()
    val tempColor = when {
        temp == null -> MaterialTheme.colorScheme.onSurface
        temp >= 45 -> MaterialTheme.status.critical
        temp >= 38 -> MaterialTheme.status.warn
        else -> MaterialTheme.status.good
    }

    Panel {
        Row {
            if (showGpu) {
                StatCell(
                    label = "GPU clock",
                    value = system.gpuFreqMHz?.toString() ?: "--",
                    unit = system.gpuFreqMHz?.let { "MHz" } ?: "",
                    accent = MaterialTheme.colorScheme.onSurface,
                    availability = system.availabilityOf(SystemMetric.GPU_FREQ_MHZ),
                    modifier = Modifier.weight(1f).padding(end = Space.sm)
                )
                VerticalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            }
            StatCell(
                label = "Battery",
                value = system.batteryLevel?.toString() ?: "--",
                unit = "%",
                accent = MaterialTheme.status.good,
                meter = system.batteryLevel?.let { it / 100f },
                availability = system.availabilityOf(SystemMetric.BATTERY_LEVEL),
                modifier = Modifier.weight(1f).padding(start = Space.sm)
            )
        }
        HorizontalDivider(
            modifier = Modifier.padding(vertical = Space.md),
            color = MaterialTheme.colorScheme.outlineVariant
        )
        system.thermalStatus?.let { status ->
            MetricLine(
                label = "Thermal state",
                value = thermalStatusLabel(status),
                accent = if (status > 0) MaterialTheme.status.warn else MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        MetricLine(
            label = "Temperature now",
            value = temp?.let { String.format("%.1f°C", it) } ?: "--",
            accent = tempColor
        )
        MetricLine(
            label = "Peak since the run",
            value = system.tempPeakC?.let { String.format("%.1f°C", it) } ?: "--",
            accent = MaterialTheme.status.warn
        )
        MetricLine(
            label = "Cooled from peak",
            value = system.tempCooledC?.let { String.format("%.1f°C", it) } ?: "--",
            accent = if ((system.tempCooledC ?: 0f) >= 0.1f) {
                MaterialTheme.status.good
            } else MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun HistoryPanel(fps: FpsState, series: List<Float>, layer: String?, threshold: Int) {
    val history = series.ifEmpty { fps.history }.filter { it.finiteOrNull() != null }
    val stateColor = fpsStateColor(fps.fps, threshold)
    val min = history.minOrNull()
    val avg = if (history.isEmpty()) null else history.average().toFloat().finiteOrNull()
    val max = history.maxOrNull()

    Panel {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "${history.size} seconds",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = "Smoothness floor: $threshold fps",
                style = MonoInline,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Sparkline(
            values = history,
            modifier = Modifier
                .fillMaxWidth()
                .height(150.dp)
                .padding(top = Space.md),
            color = stateColor,
            target = threshold.toFloat()
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = Space.sm),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            MiniStat(label = "Min", value = min?.let { String.format("%.0f", it) } ?: "--")
            MiniStat(label = "Average", value = avg?.let { String.format("%.0f", it) } ?: "--")
            MiniStat(label = "Max", value = max?.let { String.format("%.0f", it) } ?: "--")
        }
    }
}

@Composable
private fun SessionPanel(
    recording: Boolean,
    saveStatus: com.framescope.monitor.metrics.RecordingSaveStatus,
    avgFps: Float,
    maxFps: Float,
    minFps: Float,
    low1: Float,
    low5: Float,
    smoothness: Float?,
    totalFrames: Int,
    jankFrames: Int,
    durationMs: Long,
    maxTempC: Float?,
    avgCpu: Float?,
    peakThermalStatus: Int?,
    throttledSeconds: Int,
    threshold: Int,
    onToggleRecording: () -> Unit
) {

    Panel {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(Modifier.weight(1f).padding(end = Space.sm), verticalAlignment = Alignment.CenterVertically) {
                if (recording) {
                    Box(
                        Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.status.critical)
                    )
                    Spacer(Modifier.width(Space.sm))
                }
                Text(
                    text = if (recording) "Recording" else saveStatus.label ?: "Ready to record",
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }

            if (recording) {
                FilledTonalButton(
                    onClick = onToggleRecording,
                    colors = ButtonDefaults.filledTonalButtonColors(
                        containerColor = MaterialTheme.status.criticalContainer,
                        contentColor = MaterialTheme.status.onCriticalContainer
                    )
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Stop,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Text("Stop", modifier = Modifier.padding(start = Space.sm))
                }
            } else {
                FilledTonalButton(onClick = onToggleRecording) {
                    Icon(
                        imageVector = Icons.Rounded.PlayArrow,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Text("Record", modifier = Modifier.padding(start = Space.sm))
                }
            }
        }

        Spacer(Modifier.height(Space.sm))
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        if (avgFps <= 0f) {
            Text(
                text = "Averages, lows and jank appear once the recording has samples.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = Space.md)
            )
        } else {
            Row(Modifier.padding(top = Space.sm)) {
            StatCell(
                label = "Average",
                value = String.format("%.1f", avgFps),
                unit = "fps",
                accent = MaterialTheme.status.good,
                modifier = Modifier.weight(1f).padding(end = Space.sm)
            )
            StatCell(
                label = "Max / min",
                value = "${maxFps.roundToInt()} / ${minFps.roundToInt()}",
                accent = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f).padding(horizontal = Space.sm)
            )
            StatCell(
                label = "Smooth",
                value = smoothness?.roundToInt()?.toString() ?: "—",
                unit = if (smoothness != null) "%" else "",
                accent = MaterialTheme.status.good,
                modifier = Modifier.weight(1f).padding(start = Space.sm)
            )
        }
            Row(Modifier.padding(top = Space.md)) {
                StatCell(
                    label = "1% sample low",
                    value = positiveMeasurementText(low1, 1) ?: "—",
                    accent = MaterialTheme.status.warn,
                    modifier = Modifier.weight(1f).padding(end = Space.sm)
                )
                StatCell(
                    label = "5% sample low",
                    value = positiveMeasurementText(low5, 1) ?: "—",
                    accent = MaterialTheme.status.warn,
                    modifier = Modifier.weight(1f).padding(horizontal = Space.sm)
                )
                StatCell(
                    label = "Jank",
                    value = if (totalFrames > 0) "$jankFrames / $totalFrames" else "—",
                    accent = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f).padding(start = Space.sm)
                )
            }
        }

        Spacer(Modifier.height(Space.sm))
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        MetricLine(
            label = "Duration",
            value = String.format("%d:%02d", durationMs / 60000, (durationMs / 1000) % 60),
            accent = MaterialTheme.colorScheme.onSurface
        )
        if (maxTempC != null) {
            MetricLine(
                label = "Peak temperature",
                value = "${maxTempC.roundToInt()}°C",
                accent = MaterialTheme.status.warn
            )
        }
        if (peakThermalStatus != null) {
            MetricLine(
                label = "Thermal state",
                value = thermalStatusLabel(peakThermalStatus),
                accent = if (peakThermalStatus > 0) {
                    MaterialTheme.status.warn
                } else MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (throttledSeconds > 0) {
            MetricLine(
                label = "Throttled time",
                value = String.format("%d:%02d", throttledSeconds / 60, throttledSeconds % 60),
                accent = MaterialTheme.status.warn
            )
        }
        if (avgCpu != null) {
            MetricLine(
                label = "Average CPU",
                value = "${avgCpu.roundToInt()}%",
                accent = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        MetricLine(
            label = "Smoothness target",
            value = "$threshold fps",
            accent = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun DevicePanel(system: SystemMetrics) {
    Panel {
        MetricLine(
            label = "GPU",
            value = system.gpuName?.take(34) ?: "--",
            accent = MaterialTheme.colorScheme.onSurface
        )
        MetricLine(
            label = "Refresh rate",
            value = system.refreshHz?.let { "${it.roundToInt()} Hz" } ?: "--",
            accent = MaterialTheme.status.good
        )
        MetricLine(
            label = "CPU clock",
            value = system.cpuFreqMHz?.let { "$it MHz" } ?: "--",
            accent = MaterialTheme.colorScheme.onSurface
        )
        MetricLine(
            label = "Memory",
            value = system.ramTotalGb?.let { total ->
                "${String.format("%.1f", system.ramUsedGb ?: 0f)} / ${String.format("%.1f", total)} GB"
            } ?: "--",
            accent = MaterialTheme.colorScheme.onSurface
        )
        system.cpuPercent?.let { cpu ->
            Spacer(Modifier.height(Space.sm))
            BarMeter(
                value = cpu / 100f,
                modifier = Modifier.fillMaxWidth(),
                color = MaterialTheme.metric.cpu
            )
        }
    }
}
