package com.framescope.monitor.ui.screens
import com.framescope.monitor.core.liveNumber
import com.framescope.monitor.core.measurementLabel

import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.framescope.monitor.AppContainer
import com.framescope.monitor.core.OverlayStyle
import com.framescope.monitor.core.deviceTemperatureC
import com.framescope.monitor.core.finiteOrNull
import com.framescope.monitor.ui.FrameScopeScreen
import com.framescope.monitor.ui.components.ChipRow
import com.framescope.monitor.ui.components.Panel
import com.framescope.monitor.ui.components.SectionHeader
import com.framescope.monitor.ui.components.SegmentedOptions
import com.framescope.monitor.ui.components.SettingRow
import com.framescope.monitor.ui.components.Sparkline
import com.framescope.monitor.ui.components.ValueSlider
import com.framescope.monitor.ui.theme.FrameScopePalette
import com.framescope.monitor.ui.theme.MonoBlock
import com.framescope.monitor.ui.theme.Space
import com.framescope.monitor.ui.theme.status
import java.util.Locale

private val ALL_ROWS = listOf(
    "FPS", "FRAME", "SRC", "CPU", "CPUF", "GPU", "TEMP", "HEAT", "BAT", "POWER", "MEM", "REFRESH", "APP"
)

private val STYLE_LABELS = listOf("Pill", "Compact", "Classic", "Detailed", "RTSS")

/**
 * Whether the row toggles change anything for the style that is chosen.
 *
 * The pill is one number and the compact meter drops the rows, so the toggles
 * do nothing there. The three wide styles show the rows, and there they are
 * the setting that matters.
 */
internal fun rowsApplyToStyle(style: String): Boolean = when (style.trim().uppercase()) {
    "PILL", "COMPACT" -> false
    else -> true
}

@Composable
fun OverlayScreen(
    container: AppContainer,
    onRequestOverlayPermission: () -> Unit,
    bottomPadding: Dp = Space.xl
) {
    val context = LocalContext.current
    val settings = container.settings
    val running by container.overlay.running.collectAsState()
    val permissionRequired by container.overlay.permissionRequired.collectAsState()
    val fps by container.engine.fps.collectAsState()
    val system by container.engine.system.collectAsState()
    val style by settings.overlayStyle.flow.collectAsState()
    val rows by settings.overlayRows.flow.collectAsState()
    val opacity by settings.overlayOpacity.flow.collectAsState()
    val scale by settings.overlayScale.flow.collectAsState()
    val showGraph by settings.overlayShowGraph.flow.collectAsState()
    val graphHeight by settings.overlayGraphHeight.flow.collectAsState()
    val passThrough by settings.overlayClickThrough.flow.collectAsState()
    val pillTapToRecord by settings.overlayPillTapToRecord.flow.collectAsState()
    val threshold = settings.fpsThreshold.flow.collectAsState().value
    val previewKeys = remember(rows) { rows.split(",").map(String::trim).filter(String::isNotEmpty) }
    val previewRows = remember(previewKeys, fps, system) { previewKeys.map { it to overlayRowValue(it, fps, system) } }

    var canDraw by remember { mutableStateOf(Settings.canDrawOverlays(context)) }
    var showAllPreviews by remember { mutableStateOf(false) }
    LifecycleResumeEffect(Unit) {
        canDraw = Settings.canDrawOverlays(context)
        onPauseOrDispose { }
    }

    FrameScopeScreen(
        title = "Overlay",
        subtitle = "Live telemetry on top of any app",
        bottomPadding = bottomPadding
    ) {
        // One card at the top: what the overlay will look like, how it is moved
        // and the button that starts it. Three cards said the same thing three
        // times and pushed the controls down.
        item {
            Panel {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = if (running) "Overlay is running" else "Overlay is off",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = when {
                                (permissionRequired && !Settings.canDrawOverlays(context)) || !canDraw -> "Overlay permission required"
                                permissionRequired -> "Overlay could not start"
                                passThrough -> "Touch pass-through is on"
                                style.equals("PILL", ignoreCase = true) && pillTapToRecord ->
                                    "Drag to move · Tap to start or stop recording"
                                style.equals("PILL", ignoreCase = true) -> "Drag to move"
                                else -> "Drag to move · Tap to collapse"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = Space.xs)
                        )
                    }
                    Spacer(Modifier.width(Space.md))
                    if (running) {
                        FilledTonalButton(
                            onClick = { container.overlay.stop() },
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
                        FilledTonalButton(
                            onClick = {
                                if (Settings.canDrawOverlays(context)) container.overlay.start() else onRequestOverlayPermission()
                            }
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.PlayArrow,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Text("Start", modifier = Modifier.padding(start = Space.sm))
                        }
                    }
                }

                if (!canDraw) {
                    Spacer(Modifier.height(Space.md))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(MaterialTheme.shapes.small)
                            .background(MaterialTheme.status.warnContainer)
                            .padding(Space.md),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Warning,
                            contentDescription = null,
                            tint = MaterialTheme.status.warn,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = "\"Display over other apps\" permission is missing.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.status.onWarnContainer,
                            modifier = Modifier.padding(start = Space.sm)
                        )
                    }
                }

                Spacer(Modifier.height(Space.md))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = if (showAllPreviews) {
                            "All five overlay styles, full width."
                        } else {
                            "Preview of the selected style."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedButton(onClick = { showAllPreviews = !showAllPreviews }) {
                        Text(if (showAllPreviews) "Selected style" else "All styles")
                    }
                }

                Spacer(Modifier.height(Space.sm))
                if (showAllPreviews) {
                    OverlayStyle.entries.forEach { styleOption ->
                        HudPreview(
                            fpsText = fps.liveNumber(fps.fps, 0) ?: "--",
                            frameText = fps.liveNumber(fps.frameTimeMs, 1)?.let { "$it ms" } ?: "",
                            cpuText = system.cpuPercent.finiteOrNull()?.let { "CPU ${it.toInt()}%" } ?: "",
                            history = fps.history,
                            style = styleOption.name,
                            rows = previewRows,
                            showGraph = showGraph,
                            threshold = threshold,
                            label = styleOption.name,
                            caption = fps.measurementLabel()
                        )
                    }
                } else {
                    HudPreview(
                        fpsText = fps.liveNumber(fps.fps, 0) ?: "--",
                        frameText = fps.liveNumber(fps.frameTimeMs, 1)?.let { "$it ms" } ?: "",
                        cpuText = system.cpuPercent.finiteOrNull()?.let { "CPU ${it.toInt()}%" } ?: "",
                        history = fps.history,
                        style = style,
                        rows = previewRows,
                        showGraph = showGraph,
                        threshold = threshold,
                        label = style,
                        caption = fps.measurementLabel()
                    )
                }
            }
        }

        item { SectionHeader("Style") }

        item {
            Panel(contentPadding = 0.dp) {
                Column(Modifier.padding(Space.lg)) {
                    SegmentedOptions(
                        options = STYLE_LABELS,
                        selected = style.lowercase().replaceFirstChar { it.uppercase() },
                        onSelect = { picked ->
                            val enumValue = OverlayStyle.entries.firstOrNull {
                                it.name.equals(picked, ignoreCase = true)
                            }
                            settings.overlayStyle.value = (enumValue ?: OverlayStyle.CLASSIC).name
                        }
                    )
                    Text(
                        text = "Pill is the small meter with one number. Compact drops the frame time, " +
                            "Classic keeps it, Detailed shows every row, RTSS uses an Afterburner block.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = Space.md)
                    )
                }
                SettingRow(
                    title = "Touch pass-through",
                    supporting = if (passThrough) "Lets touches pass through where Android allows it. Turn off to drag or use the overlay."
                        else "The overlay handles touches inside its bounds.",
                    trailing = {
                        Switch(checked = passThrough, onCheckedChange = { settings.overlayClickThrough.value = it },
                            modifier = Modifier.semantics { contentDescription = "Touch pass-through" })
                    }
                )
                if (style.equals("PILL", ignoreCase = true)) {
                    Spacer(Modifier.height(Space.md))
                    SettingRow(
                        title = "Tap pill to record",
                        supporting = "Available in interactive mode. Tap once to start recording and again to stop.",
                        trailing = {
                            Switch(
                                checked = pillTapToRecord,
                                enabled = !passThrough,
                                onCheckedChange = { settings.overlayPillTapToRecord.value = it }
                            )
                        }
                    )
                }
            }
        }

        item { SectionHeader("Rows") }

        item {
            Panel {
                // The pill and the compact meter show one number. The rows are
                // what the three wide styles show, and a chip that does nothing
                // says nothing about it.
                val rowsApply = rowsApplyToStyle(style)
                if (!rowsApply) {
                    Text(
                        text = "Row toggles apply to Classic, Detailed & RTSS styles",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(Space.sm))
                }
                ChipRow(
                    options = ALL_ROWS,
                    selected = rows.split(",").map { it.trim() }.filter { it.isNotEmpty() }.toSet(),
                    onToggle = { option ->
                        val current = rows.split(",").map { it.trim() }
                            .filter { it.isNotEmpty() }.toMutableSet()
                        if (!current.add(option)) current.remove(option)
                        settings.overlayRows.value = current.joinToString(",")
                    },
                    dimmed = if (rowsApply) emptySet() else ALL_ROWS.toSet()
                )
            }
        }

        item { SectionHeader("Appearance") }

        item {
            Panel(contentPadding = 0.dp) {
                Column(Modifier.padding(Space.lg)) {
                    ValueSlider(
                        label = "Opacity",
                        valueText = "${(opacity * 100).toInt()}%",
                        value = opacity,
                        onValueChange = { settings.overlayOpacity.value = it },
                        valueRange = 0.3f..1f
                    )
                    ValueSlider(
                        label = "Scale",
                        valueText = String.format(Locale.US, "%.1fx", scale),
                        value = scale,
                        onValueChange = { settings.overlayScale.value = it },
                        valueRange = 0.7f..1.6f
                    )
                }
                SettingRow(
                    title = "Show graph",
                    supporting = "Draws the frame rate curve inside the overlay.",
                    trailing = {
                        Switch(
                            checked = showGraph,
                            onCheckedChange = { settings.overlayShowGraph.value = it }
                        )
                    }
                )
                if (showGraph) {
                    Column(Modifier.padding(Space.lg)) {
                        ValueSlider(
                            label = "Graph height",
                            valueText = "$graphHeight px",
                            value = graphHeight.toFloat(),
                            onValueChange = { settings.overlayGraphHeight.value = it.toInt() },
                            valueRange = 24f..140f
                        )
                    }
                }
            }
        }
    }
}

/**
 * A faithful mock of the floating widget, so what the user configures here is what they get
 * on top of the game.
 */
@Composable
private fun HudPreview(
    fpsText: String,
    frameText: String,
    cpuText: String,
    history: List<Float>,
    style: String,
    rows: List<Pair<String, String>>,
    showGraph: Boolean,
    threshold: Int,
    label: String,
    caption: String = "Preview of the floating widget"
) {
    if (style.uppercase() == "PILL") {
        PillPreview(
            fpsText = fpsText,
            frameText = frameText,
            label = label,
            caption = caption
        )
        return
    }

    val expanded = style.uppercase() != "COMPACT"
    val graphVisible = showGraph && style.uppercase() != "RTSS"

    Panel {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(MaterialTheme.shapes.small)
                .background(HudBackground)
                .padding(Space.md)
        ) {
            Column {
                Text(
                    text = label.uppercase(),
                    style = MonoBlock.copy(fontSize = 9.sp, letterSpacing = 1.sp),
                    color = HudMuted
                )
                Spacer(Modifier.height(Space.xs))
                if (style.uppercase() == "RTSS" || style.uppercase() == "DETAILED") {
                    Text(
                        text = "QSTATS",
                        style = MonoBlock.copy(fontSize = 9.sp, letterSpacing = 1.sp),
                        color = HudMuted
                    )
                    Spacer(Modifier.height(Space.xs))
                }
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(
                        text = fpsText,
                        style = MonoBlock.copy(
                            fontSize = 26.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = (-1).sp
                        ),
                        color = HudGood
                    )
                    Spacer(Modifier.width(Space.sm))
                    Text(
                        text = frameText,
                        style = MonoBlock.copy(fontSize = 11.sp),
                        color = HudText,
                        modifier = Modifier.padding(bottom = Space.xs)
                    )
                    Spacer(Modifier.weight(1f))
                    if (cpuText.isNotEmpty()) {
                        Text(
                            text = cpuText,
                            style = MonoBlock.copy(fontSize = 10.sp),
                            color = HudMuted
                        )
                    }
                }
                if (expanded && graphVisible) {
                    Spacer(Modifier.height(Space.xs))
                    Sparkline(
                        values = history,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(46.dp),
                        color = HudGood,
                        target = threshold.toFloat(),
                        trackColor = FrameScopePalette.Dark.accentMuted,
                        gridColor = FrameScopePalette.Dark.borderEmphasized
                    )
                }
                if (expanded && style.uppercase() != "COMPACT") {
                    Spacer(Modifier.height(Space.xs))
                    rows.take(6).forEach { (label, value) ->
                        Row(Modifier.fillMaxWidth().padding(vertical = 1.dp)) {
                            Text(
                                text = label,
                                style = MonoBlock.copy(fontSize = 9.sp),
                                color = HudMuted,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                text = value,
                                style = MonoBlock.copy(fontSize = 11.sp),
                                color = HudText
                            )
                        }
                    }
                }
            }
        }
        Text(
            text = caption,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = Space.sm)
        )
    }
}

/**
 * The pill, drawn the way the widget draws it: one number, one unit, and the
 * frame time once the widget is expanded.
 */
@Composable
private fun PillPreview(
    fpsText: String,
    frameText: String,
    label: String,
    caption: String
) {
    Panel {
        Text(
            text = label.uppercase(),
            style = MonoBlock.copy(fontSize = 9.sp, letterSpacing = 1.sp),
            color = HudMuted
        )
        Spacer(Modifier.height(Space.xs))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(percent = 50))
                    .background(HudBackground)
                    .padding(horizontal = Space.md, vertical = Space.xs)
            ) {
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(
                        text = fpsText,
                        style = MonoBlock.copy(
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = (-0.5).sp
                        ),
                        color = HudGood
                    )
                    Spacer(Modifier.width(Space.xs))
                    Text(
                        text = "FPS",
                        style = MonoBlock.copy(fontSize = 8.sp),
                        color = HudMuted,
                        modifier = Modifier.padding(bottom = Space.xs)
                    )
                    if (frameText.isNotEmpty()) {
                        Spacer(Modifier.width(Space.sm))
                        Text(
                            text = frameText,
                            style = MonoBlock.copy(fontSize = 10.sp),
                            color = HudMuted,
                            modifier = Modifier.padding(bottom = 1.dp)
                        )
                    }
                }
            }
            Spacer(Modifier.width(Space.md))
            Text(
                text = "Drag it anywhere. Tap it to show or hide the frame time.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Text(
            text = caption,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = Space.sm)
        )
    }
}

/** The same values the floating widget shows, so the preview cannot drift from it. */
private fun overlayRowValue(
    key: String,
    fps: com.framescope.monitor.core.FpsState,
    system: com.framescope.monitor.core.SystemMetrics
): String = when (key.uppercase()) {
    "FPS" -> fps.liveNumber(fps.fps, 0) ?: "--"
    "FRAME" -> fps.liveNumber(fps.frameTimeMs, 1)?.let { "$it ms" } ?: "--"
    "CPU" -> system.cpuPercent.finiteOrNull()?.let { "${it.toInt()}%" } ?: "--"
    "CPUF" -> system.cpuFreqMHz?.let { "$it MHz" } ?: "--"
    "GPU" -> system.gpuFreqMHz?.let { "$it MHz" } ?: system.gpuName?.let { it.take(14) } ?: "--"
    "TEMP" -> system.deviceTemperatureC()?.let { "${it.toInt()}°" } ?: "--"
    "HEAT" -> system.tempPeakC.finiteOrNull()?.let { peak ->
        "↑${peak.toInt()}° ↓${(system.tempCooledC.finiteOrNull() ?: 0f).toInt()}°"
    } ?: "--"
    "BAT" -> system.batteryLevel?.let { "$it%" } ?: "--"
    "POWER" -> system.powerWatts.finiteOrNull()?.let { "${String.format("%.2f", it)} W" } ?: "--"
    "MEM" -> system.ramPercent?.let { "$it%" } ?: "--"
    "REFRESH" -> system.refreshHz.finiteOrNull()?.let { "${it.toInt()} Hz" } ?: "--"
    "SRC" -> fps.measurementLabel()
    "APP" -> fps.surface?.substringAfterLast('/')?.substringBefore('#') ?: "--"
    else -> "--"
}

// The floating widget is always dark, even when the app is in its light theme.
// These are the same neutral dark endpoints the overlay WindowManager views use.
private val HudBackground = FrameScopePalette.Dark.background.copy(alpha = 0.94f)
private val HudText = FrameScopePalette.Dark.textPrimary
private val HudMuted = FrameScopePalette.Dark.textSecondary
private val HudGood = FrameScopePalette.Dark.textSuccess
