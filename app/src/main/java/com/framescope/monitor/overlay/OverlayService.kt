package com.framescope.monitor.overlay
import com.framescope.monitor.core.liveNumber
import com.framescope.monitor.core.measurementLabel

import android.app.AppOpsManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.hardware.input.InputManager
import android.view.WindowInsets
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.framescope.monitor.BuildConfig
import com.framescope.monitor.FrameScopeApp
import com.framescope.monitor.MainActivity
import com.framescope.monitor.R
import com.framescope.monitor.core.AppSettings
import com.framescope.monitor.core.FpsState
import com.framescope.monitor.core.OverlayStyle
import com.framescope.monitor.core.SystemMetrics
import com.framescope.monitor.core.deviceTemperatureC
import com.framescope.monitor.core.finiteOrNull
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

// Astryx neutral dark palette for the floating window. Only the colours change:
// widths, scale, padding, text, touch handling and opacity stay as they were.
private val PanelFill = Color.parseColor("#E61B1B1B")
private val RtssFill = Color.parseColor("#D91B1B1B")
private val PanelHairline = Color.parseColor("#1AFFFFFF")
private val AmberHairline = Color.parseColor("#55EEC448")
private val PrimaryText = Color.parseColor("#F1F1F1")
private val SecondaryText = Color.parseColor("#C6C6C6")
private val MutedText = Color.parseColor("#9E9E9E")
private val GoodText = Color.parseColor("#90CA90")
private val AmberText = Color.parseColor("#EEC448")
private val RecordingText = Color.parseColor("#FFAEA7")

/** The inputs that decide what the floating window shows on this poll. */
private data class OverlayInputs(
    val fps: FpsState,
    val system: SystemMetrics,
    val protected: Boolean,
    val screen: String?
)

/**
 * Floating telemetry overlay that displays real-time FPS and system stats on top of any app.
 */
class OverlayService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var windowManager: WindowManager
    private var root: LinearLayout? = null
    private val overlayPermissionListener = AppOpsManager.OnOpChangedListener { _, _ ->
        recStatusHandler.post { if (!Settings.canDrawOverlays(this)) stopOverlayForPermission() }
    }
    private class ClickableOverlayLayout(context: Context) : LinearLayout(context) {
        override fun performClick(): Boolean = super.performClick()
    }
    private var params: WindowManager.LayoutParams? = null

    private var fpsText: TextView? = null
    private var unitText: TextView? = null
    private var frameText: TextView? = null
    private var recText: TextView? = null
    private var pillBackground: GradientDrawable? = null
    private var titleText: TextView? = null
    private var graphView: GraphView? = null
    private val rowViews = mutableMapOf<String, TextView>()
    private val rowLabels = mutableMapOf<String, TextView>()

    private val recStatusHandler = Handler(Looper.getMainLooper())
    private var recStatusRunnable: Runnable? = null
    private var recordingNow = false

    private var expanded = true
    private var dragStartX = 0f
    private var dragStartY = 0f
    private var startX = 0f
    private var startY = 0f
    private var dragging = false

    private var currentStyle = OverlayStyle.CLASSIC
    private var currentScale = 1.0f
    private var currentRows = ""
    private var showGraph = true
    private var graphHeight = 54

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        createChannel()

        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }

        // The permission can be revoked while the app is in the background. In
        // that case there is no window to draw and no reason to keep sampling.
        if (!Settings.canDrawOverlays(this)) {
            (applicationContext as? FrameScopeApp)?.container?.overlay?.serviceStopped()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }

        getSystemService(AppOpsManager::class.java).startWatchingMode(
            AppOpsManager.OPSTR_SYSTEM_ALERT_WINDOW, packageName, overlayPermissionListener
        )
        buildOverlay()
        if (root == null) {
            stopSelf()
            return
        }
        observe()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            (applicationContext as? FrameScopeApp)?.container?.overlay?.serviceStopped()
            removeOverlay()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        recStatusRunnable?.let { recStatusHandler.removeCallbacks(it) }
        recStatusRunnable = null
        scope.cancel()
        getSystemService(AppOpsManager::class.java).stopWatchingMode(overlayPermissionListener)
        recStatusHandler.removeCallbacksAndMessages(null)
        removeOverlay()
        // The system may have killed the service, or the user may have revoked
        // the permission. The controller's own stop path already cleared the
        // flag, so this is a no-op when the user stopped the overlay normally.
        (applicationContext as? FrameScopeApp)?.container?.overlay?.serviceStopped()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (root != null) buildOverlay()
    }

    private fun stopOverlayForPermission() {
        removeOverlay()
        (applicationContext as? FrameScopeApp)?.container?.overlay?.serviceStopped()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun removeOverlay() {
        root?.let { view -> runCatching { windowManager.removeViewImmediate(view) } }
        root = null
        params = null
        fpsText = null
        unitText = null
        frameText = null
        recText = null
        pillBackground = null
        titleText = null
        graphView = null
        rowViews.clear()
        rowLabels.clear()
        dragging = false
    }

    private fun fitInsetTypes(): Int = if (Build.VERSION.SDK_INT >= 30) {
        WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or
            WindowInsets.Type.mandatorySystemGestures()
    } else 0

    private fun usableSize(): Pair<Int, Int> {
        if (Build.VERSION.SDK_INT >= 30) {
            val metrics = windowManager.currentWindowMetrics
            val inset = metrics.windowInsets.getInsetsIgnoringVisibility(fitInsetTypes())
            return (metrics.bounds.width() - inset.left - inset.right).coerceAtLeast(1) to
                (metrics.bounds.height() - inset.top - inset.bottom).coerceAtLeast(1)
        }
        val size = android.graphics.Point()
        @Suppress("DEPRECATION")
        windowManager.defaultDisplay.getSize(size)
        return size.x.coerceAtLeast(1) to size.y.coerceAtLeast(1)
    }

    private fun applyWindowPolicy(layout: LinearLayout, lp: WindowManager.LayoutParams, settings: AppSettings) {
        val passive = settings.overlayClickThrough.value
        val limit = if (Build.VERSION.SDK_INT >= 31) {
            getSystemService(InputManager::class.java).maximumObscuringOpacityForTouch
        } else 1f
        lp.flags = overlayWindowFlags(passive)
        lp.alpha = overlayWindowOpacity(settings.overlayOpacity.value, passive, limit)
        layout.isClickable = !passive && (currentStyle != OverlayStyle.PILL || settings.overlayPillTapToRecord.value)
        layout.importantForAccessibility = if (passive) View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            else View.IMPORTANT_FOR_ACCESSIBILITY_YES
        if (layout.isClickable) {
            val action = if (currentStyle == OverlayStyle.PILL) "Start or stop recording" else "Expand or collapse metrics"
            ViewCompat.replaceAccessibilityAction(layout, AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_CLICK,
                action) { _, _ -> layout.performClick() }
        } else {
            ViewCompat.removeAccessibilityAction(layout, AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_CLICK.id)
        }
        if (passive) dragging = false
    }

    private fun buildOverlay() {
        graphView = null
        recText = null
        pillBackground = null
        // A rebuild is also how a permission change reaches the service. If the
        // user revoked the overlay while a view was attached, the early return
        // below used to leave that view on the screen with no live references.
        removeOverlay()
        if (!Settings.canDrawOverlays(this)) {
            stopOverlayForPermission()
            return
        }

        val app = applicationContext as? FrameScopeApp ?: return
        val settings = app.container.settings

        currentStyle = runCatching {
            OverlayStyle.valueOf(settings.overlayStyle.value)
        }.getOrDefault(OverlayStyle.CLASSIC)
        currentScale = settings.overlayScale.value.coerceIn(0.7f, 1.6f)
        currentRows = settings.overlayRows.value
        showGraph = settings.overlayShowGraph.value
        graphHeight = settings.overlayGraphHeight.value

        rowViews.clear()
        rowLabels.clear()

        when (currentStyle) {
            OverlayStyle.PILL -> buildPill(settings)
            OverlayStyle.RTSS -> buildRtss(settings)
            else -> buildStandard(settings)
        }
        applyExpandedState()
        updateRecordIndicator(
            (applicationContext as? FrameScopeApp)?.container?.engine?.recording?.value == true
        )
    }

    /**
     * A fixed width is the whole fix for the "popup covers the game" reports.
     *
     * With WRAP_CONTENT the weighted frame-time text asked for all the space the
     * window could get, so Classic, Detailed and RTSS grew to the screen width.
     * Each style now gets a small, known width and the window is created with
     * that exact size.
     */
    private fun overlayWidthPx(): Int {
        val styleWidth = when (currentStyle) {
            OverlayStyle.PILL -> 196f
            OverlayStyle.COMPACT -> 108f
            OverlayStyle.CLASSIC -> 126f
            OverlayStyle.DETAILED -> 138f
            OverlayStyle.RTSS -> 116f
        }
        val wanted = OverlayViews.dp(this, styleWidth * currentScale)
        val max = usableSize().first
        return wanted.coerceAtMost(max)
    }

    private fun buildPill(settings: AppSettings) {
        val layout = ClickableOverlayLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            val padH = OverlayViews.dp(this@OverlayService, 12f * currentScale)
            val padV = OverlayViews.dp(this@OverlayService, 6f * currentScale)
            setPadding(padH, padV, padH, padV)
            pillBackground = GradientDrawable().apply {
                cornerRadius = OverlayViews.dp(this@OverlayService, 100f).toFloat()
                setColor(PanelFill)
                setStroke(OverlayViews.dp(this@OverlayService, 1f), PanelHairline)
            }
            background = pillBackground
        }

        recText = OverlayViews.label(this, "●", MutedText).apply {
            textSize = 9f * currentScale
        }
        fpsText = OverlayViews.value(this, "--", GoodText, 16f * currentScale)
        unitText = OverlayViews.label(this, "FPS", MutedText).apply {
            textSize = 9f * currentScale
        }
        frameText = OverlayViews.value(this, "-- ms", SecondaryText, 11f * currentScale)

        layout.addView(recText, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { marginEnd = OverlayViews.dp(this@OverlayService, 4f) })
        layout.addView(fpsText)
        layout.addView(unitText, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { marginStart = OverlayViews.dp(this@OverlayService, 3f) })
        // The pill shows the reading and its frame time. The refresh rate of the
        // panel is not a reading of the app, so it has no place here: a pill that
        // says "80.6 FPS 12.4 ms 120 Hz" mixes the game with the screen. With the
        // last child gone the 12 dp end padding is now the whole right edge, so
        // the pill keeps its balance without a trailing gap.
        layout.addView(frameText, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { marginStart = OverlayViews.dp(this@OverlayService, 6f) })

        attachTouchAndWindow(layout, settings)
    }

    private fun buildRtss(settings: AppSettings) {
        val layout = ClickableOverlayLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = OverlayViews.dp(this@OverlayService, 8f * currentScale)
            setPadding(pad, pad, pad, pad)
            background = GradientDrawable().apply {
                cornerRadius = OverlayViews.dp(this@OverlayService, 6f).toFloat()
                setColor(RtssFill)
                setStroke(OverlayViews.dp(this@OverlayService, 1f), AmberHairline)
            }
        }

        titleText = OverlayViews.label(this, "QSTATS", AmberText).apply {
            textSize = 9f * currentScale
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        }
        layout.addView(titleText)

        val header = OverlayViews.row(this)
        fpsText = OverlayViews.value(this, "--", GoodText, 20f * currentScale)
        frameText = OverlayViews.value(this, "", AmberText, 12f * currentScale)
        header.addView(
            fpsText,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )
        header.addView(
            frameText,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        )
        layout.addView(header)

        populateRows(layout, settings, isRtss = true)
        attachTouchAndWindow(layout, settings)
    }

    private fun buildStandard(settings: AppSettings) {
        val layout = ClickableOverlayLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = OverlayViews.dp(this@OverlayService, 10f * currentScale)
            setPadding(pad, pad, pad, pad)
            background = GradientDrawable().apply {
                cornerRadius = OverlayViews.dp(this@OverlayService, 14f).toFloat()
                setColor(PanelFill)
                setStroke(OverlayViews.dp(this@OverlayService, 1f), PanelHairline)
            }
        }

        if (currentStyle == OverlayStyle.DETAILED) {
            titleText = OverlayViews.label(this, "QSTATS", MutedText).apply {
                textSize = 8f * currentScale
            }
            layout.addView(titleText)
        }

        val header = OverlayViews.row(this)
        fpsText = OverlayViews.value(this, "--", GoodText, 24f * currentScale)
        frameText = OverlayViews.value(this, "", SecondaryText, 12f * currentScale)
        header.addView(
            fpsText,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )
        header.addView(
            frameText,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        )
        layout.addView(header)

        if (showGraph && currentStyle != OverlayStyle.COMPACT) {
            graphView = GraphView(this).apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    OverlayViews.dp(this@OverlayService, graphHeight.toFloat() * currentScale)
                ).apply { topMargin = OverlayViews.dp(this@OverlayService, 4f) }
            }
            layout.addView(graphView)
        }

        if (currentStyle != OverlayStyle.COMPACT) {
            populateRows(layout, settings, isRtss = false)
        }

        attachTouchAndWindow(layout, settings)
    }

    private fun populateRows(layout: LinearLayout, settings: AppSettings, isRtss: Boolean) {
        val rows = settings.overlayRows.value.split(",")
            .map { it.trim().uppercase() }
            // Cap changes belong to a completed session, not to the live pill.
            .filter { it.isNotEmpty() && it != "CAP" }

        val labelColor = if (isRtss) AmberText else SecondaryText
        val valColor = if (isRtss) GoodText else PrimaryText

        for (row in rows) {
            val rowView = OverlayViews.row(this)
            val label = OverlayViews.label(this, row, labelColor).apply {
                textSize = 9f * currentScale
            }
            rowView.addView(label, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

            val value = OverlayViews.value(this, "--", valColor, 12f * currentScale)
            rowView.addView(
                value,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            )

            rowViews[row] = value
            rowLabels[row] = label
            layout.addView(rowView)
        }
    }

    private fun attachTouchAndWindow(layout: LinearLayout, settings: AppSettings) {
        val (availableWidth, availableHeight) = usableSize()
        val windowWidth = overlayWidthPx()
        layout.setOnClickListener { handleOverlayTap(settings) }
        layout.measure(View.MeasureSpec.makeMeasureSpec(windowWidth, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(availableHeight, View.MeasureSpec.AT_MOST))
        val lp = WindowManager.LayoutParams(
            windowWidth,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            overlayWindowFlags(settings.overlayClickThrough.value),
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            if (Build.VERSION.SDK_INT >= 30) {
                setFitInsetsTypes(fitInsetTypes())
                setFitInsetsIgnoringVisibility(true)
            }
            x = savedOverlayOffset(settings.overlayX.value, availableWidth, windowWidth)
            y = savedOverlayOffset(settings.overlayY.value, availableHeight, layout.measuredHeight)
        }
        params = lp
        applyWindowPolicy(layout, lp, settings)
        layout.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            if (root === layout && !dragging) {
                val (width, height) = usableSize()
                val x = clampOverlayOffset(lp.x, width, layout.width)
                val y = clampOverlayOffset(lp.y, height, layout.height)
                if (x != lp.x || y != lp.y) {
                    lp.x = x
                    lp.y = y
                    runCatching { windowManager.updateViewLayout(layout, lp) }
                }
            }
        }

        val touchSlop = android.view.ViewConfiguration.get(this).scaledTouchSlop
        layout.setOnTouchListener { v, event ->
            if (settings.overlayClickThrough.value) return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    dragStartX = event.rawX
                    dragStartY = event.rawY
                    startX = lp.x.toFloat()
                    startY = lp.y.toFloat()
                    dragging = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - dragStartX
                    val dy = event.rawY - dragStartY
                    if (!dragging && (kotlin.math.abs(dx) > touchSlop || kotlin.math.abs(dy) > touchSlop)) {
                        dragging = true
                    }
                    if (dragging) {
                        val (width, height) = usableSize()
                        lp.x = clampOverlayOffset((startX + if (layout.layoutDirection == View.LAYOUT_DIRECTION_RTL) -dx else dx).toInt(), width, layout.width)
                        lp.y = clampOverlayOffset((startY + dy).toInt(), height, layout.height)
                        runCatching { windowManager.updateViewLayout(layout, lp) }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (dragging) {
                        val (width, height) = usableSize()
                        settings.overlayX.value = (lp.x.toFloat() / width).coerceIn(0f, 1f)
                        settings.overlayY.value = (lp.y.toFloat() / height).coerceIn(0f, 1f)
                        dragging = false
                    } else {
                        // Only a real tap reaches here. A drag has already moved
                        // the window and must never toggle a recording.
                        v.performClick()
                    }
                    true
                }
                MotionEvent.ACTION_CANCEL -> { dragging = false; true }
                else -> false
            }
        }

        val added = runCatching { windowManager.addView(layout, lp) }
        if (added.isFailure) {
            // A ROM can refuse the window even with the permission granted.
            // Never leave the controller thinking a pill is on screen.
            root = null
            (applicationContext as? FrameScopeApp)?.container?.overlay?.serviceStopped()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }
        root = layout
    }

    /** A tap on the Pill is the Scene-style manual Record button. */
    private fun handleOverlayTap(settings: AppSettings) {
        if (currentStyle == OverlayStyle.PILL) {
            if (settings.overlayPillTapToRecord.value) toggleRecording()
            return
        }
        expanded = !expanded
        applyExpandedState()
    }

    /** Manual only: a tap starts when idle and stops when a run is active. */
    private fun toggleRecording() {
        val engine = (applicationContext as? FrameScopeApp)?.container?.engine ?: return
        if (engine.recording.value) {
            engine.stopRecordingManually()
        } else {
            engine.startRecording()
        }
        if (engine.recording.value) showRecordStatus(true, "● REC STARTED")
    }

    /** Brief, unmistakable feedback for the tap, then back to the steady state. */
    private fun showRecordStatus(recording: Boolean, label: String) {
        recStatusRunnable?.let { recStatusHandler.removeCallbacks(it) }
        updateRecordIndicator(recording, label)
        val restore = Runnable {
            recStatusRunnable = null
            updateRecordIndicator(recordingNow)
        }
        recStatusRunnable = restore
        recStatusHandler.postDelayed(restore, REC_STATUS_MS)
    }

    /** Shows the real recording state on the Pill, including runs started elsewhere. */
    private fun updateRecordIndicator(recording: Boolean, label: String? = null) {
        recordingNow = recording
        val color = if (recording) RecordingText else GoodText
        recText?.text = label ?: if (recording) "● REC" else "●"
        recText?.setTextColor(color)
        pillBackground?.setStroke(OverlayViews.dp(this, 1f), color)
    }

    private fun applyExpandedState() {
        val visibility = if (expanded) View.VISIBLE else View.GONE
        graphView?.visibility = visibility
        rowViews.values.forEach { it.parent?.let { p -> (p as? View)?.visibility = visibility } }
    }

    private fun observe() {
        val app = applicationContext as? FrameScopeApp ?: return
        val engine = app.container.engine
        val settings = app.container.settings

        scope.launch {
            combine(
                engine.fps,
                engine.system,
                engine.protectedForeground,
                engine.screenForegroundApp
            ) { fps, system, protected, screen -> OverlayInputs(fps, system, protected, screen) }
                .collect { (fps, system, protected, screen) ->
                    if (protected) {
                        root?.visibility = View.GONE
                        return@collect
                    } else {
                        root?.visibility = View.VISIBLE
                    }

                    // Qstats on screen is standby for the pill too, even when an
                    // overlay focus still names the game behind it.
                    val shown = if (screen == BuildConfig.APPLICATION_ID) FpsState() else fps
                    updateValues(shown, system, settings)
                }
        }

        // Rebuild only when structure or text size changes (style, rows, scale).
        // Scale changes the pixel width of the window, so it cannot be a restyle.
        scope.launch {
            combine(
                settings.overlayStyle.flow,
                settings.overlayRows.flow,
                settings.overlayScale.flow
            ) { style, rows, scale ->
                Triple(style, rows, scale)
            }.collect { (style, rows, scale) ->
                if (style != currentStyle.name || rows != currentRows || scale.coerceIn(0.7f, 1.6f) != currentScale) {
                    buildOverlay()
                }
            }
        }

        // Re-style in place for presentation properties
        scope.launch {
            combine(
                settings.overlayOpacity.flow,
                settings.overlayShowGraph.flow,
                settings.overlayGraphHeight.flow,
                settings.overlayClickThrough.flow,
                settings.overlayPillTapToRecord.flow
            ) { _, _, _, _, _ -> }.collect {
                restyleOverlay(settings)
            }
        }

        // Runs started from the dashboard must show the same REC state on the Pill.
        scope.launch {
            combine(engine.recording, engine.recordingSaveStatus, ::Pair).collect { (recording, status) ->
                when {
                    recording && recStatusRunnable != null -> Unit
                    recording || status.label == null -> updateRecordIndicator(recording)
                    status == com.framescope.monitor.metrics.RecordingSaveStatus.SAVING ->
                        updateRecordIndicator(false, "Saving…")
                    else -> showRecordStatus(false, when (status) {
                        com.framescope.monitor.metrics.RecordingSaveStatus.SAVED -> "Saved"
                        com.framescope.monitor.metrics.RecordingSaveStatus.NO_SAMPLES -> "No samples"
                        com.framescope.monitor.metrics.RecordingSaveStatus.RECOVERABLE -> "Checkpoint saved"
                        else -> "Save failed"
                    })
                }
            }
        }
    }

    private fun restyleOverlay(settings: AppSettings) {
        val rootLayout = root ?: return
        val lp = params ?: return
        if (!Settings.canDrawOverlays(this)) {
            stopOverlayForPermission()
            return
        }
        showGraph = settings.overlayShowGraph.value
        graphHeight = settings.overlayGraphHeight.value
        applyWindowPolicy(rootLayout, lp, settings)

        graphView?.let { gv ->
            gv.visibility = if (showGraph && expanded) View.VISIBLE else View.GONE
            val lpGraph = gv.layoutParams
            lpGraph?.height = OverlayViews.dp(this, graphHeight.toFloat() * currentScale)
            gv.layoutParams = lpGraph
        }

        runCatching { windowManager.updateViewLayout(rootLayout, lp) }
    }

    private fun updateValues(fpsState: FpsState, system: SystemMetrics, settings: AppSettings) {
        val target = settings.fpsThreshold.value
        val fpsVal = fpsState.fps

        // The age of a reading is never shown on the pill. The number is the
        // reading; how long ago it was taken is a detail of the measurement,
        // not of the game, and it kept appearing in the middle of a run.

        // The pill follows the monitor's state. The sampler may carry a reading
        // through a couple of missed polls of the same app, but a real "No
        // signal", warming up, no provider or stale sample clears it here at the
        // same moment it clears the dashboard.
        val idle = fpsShouldBeIdle(fpsState)
        val fpsLabel = fpsState.measurementLabel()
        val fpsNumber = fpsState.liveNumber(fpsVal, 1)
        val shownNumber = when {
            fpsNumber == null -> "—"
            fpsLabel == "Presented FPS" -> fpsNumber
            else -> "≈$fpsNumber"
        }
        fpsText?.let { view ->
            if (view.text.toString() != shownNumber) view.text = shownNumber
            val description = if (fpsNumber == null) fpsLabel else "$fpsLabel $fpsNumber"
            if (view.contentDescription != description) view.contentDescription = description
        }
        fpsText?.setTextColor(
            if (idle) MutedText else OverlayViews.fpsColor(fpsVal, target)
        )
        frameText?.text = pillFrameTimeText(fpsState.frameTimeMs, !idle)

        graphView?.setValues(
            if (idle) emptyList() else fpsState.history,
            target.toFloat()
        )

        val appName = (applicationContext as? FrameScopeApp)?.container?.engine?.foregroundApp?.value.orEmpty()
        titleText?.text = if (currentStyle == OverlayStyle.RTSS && appName.isNotBlank()) {
            appName.substringAfterLast('.').uppercase()
        } else {
            "QSTATS"
        }

        // Cap is deliberately absent: it belongs to the saved session detail,
        // never to the live overlay.
        rowViews["FPS"]?.text = shownNumber
        rowViews["FRAME"]?.text = if (idle) "--" else "%.1f ms".format(fpsState.frameTimeMs)
        rowViews["CPU"]?.text = system.cpuPercent.finiteOrNull()?.let { "${it.roundToInt()}%" } ?: "--"
        rowViews["CPUF"]?.text = system.cpuFreqMHz?.let { "$it MHz" } ?: "--"
        rowViews["GPU"]?.text = system.gpuFreqMHz?.let { "$it MHz" } ?: (system.gpuName ?: "--")
        val temperature = system.deviceTemperatureC().finiteOrNull()
        rowViews["TEMP"]?.text = temperature?.let { "%.1f°C".format(it) } ?: "--"
        // A warm phone throttles long before it is hot, so the temperature
        // carries its own warning colour.
        temperature?.let { rowViews["TEMP"]?.setTextColor(OverlayViews.temperatureColor(it)) }
        rowViews["HEAT"]?.text = system.tempPeakC.finiteOrNull()?.let { peak ->
            val cooled = system.tempCooledC.finiteOrNull() ?: 0f
            "↑%.1f°C ↓%.1f°C".format(peak, cooled)
        } ?: "--"
        rowViews["BAT"]?.text = system.batteryLevel?.let { "$it%" } ?: "--"
        rowViews["POWER"]?.text = system.powerWatts.finiteOrNull()?.let { "%.2f W".format(it) } ?: "--"
        val ramUsed = system.ramUsedGb.finiteOrNull()
        val ramTotal = system.ramTotalGb.finiteOrNull()
        rowViews["MEM"]?.text = if (ramUsed != null && ramTotal != null) {
            "%.1f/%.0fG".format(ramUsed, ramTotal)
        } else system.ramPercent?.let { "$it%" } ?: "--"
        rowViews["REFRESH"]?.text = system.refreshHz.finiteOrNull()?.let { "${it.roundToInt()} Hz" } ?: "--"
        rowViews["APP"]?.text = if (appName.isNotBlank()) appName.substringAfterLast('.') else "--"
        // Which provider the reading came from, so a number that is not the game's own
        // frame rate is not mistaken for one.
        rowViews["SRC"]?.text = fpsLabel
    }

    /** The short name of the provider a reading came from. */
    private fun sourceLabel(kind: FpsSourceKind): String = when (kind) {
        FpsSourceKind.SURFACE_FLAINGER_LATENCY -> "SF"
        FpsSourceKind.TIMESTATS -> "TS"
        FpsSourceKind.GFXINFO -> "GFX"
        FpsSourceKind.NONE -> "--"
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "FPS Overlay Monitor",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Shows live performance statistics on top of screen"
                setShowBadge(false)
            }
            val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, OverlayService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Qstats Overlay Active")
            .setContentText("Monitoring FPS and device telemetry")
            .setSmallIcon(R.drawable.ic_tile)
            .setContentIntent(openIntent)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop", stopIntent)
            .setOngoing(true)
            .setSilent(true)
            .build()
    }

    companion object {
        const val ACTION_STOP = "com.framescope.monitor.overlay.STOP"

        private const val REC_STATUS_MS = 1_500L
        private const val CHANNEL_ID = "framescope_overlay_channel"
        private const val NOTIFICATION_ID = 4040


    }
}
