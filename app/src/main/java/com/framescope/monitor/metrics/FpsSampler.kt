package com.framescope.monitor.metrics

import android.content.Context
import android.os.Build
import android.os.SystemClock
import com.framescope.monitor.core.FPS_SAMPLE_STALE_MS
import com.framescope.monitor.core.FpsSourceKind
import com.framescope.monitor.core.FpsState
import com.framescope.monitor.core.MetricAvailability
import com.framescope.monitor.core.clearedFpsState
import com.framescope.monitor.core.finiteOrNull
import com.framescope.monitor.core.fpsIdleState
import com.framescope.monitor.shell.AccessState
import com.framescope.monitor.shell.Parsers
import com.framescope.monitor.shell.ShellCommands
import com.framescope.monitor.shell.ShellHub
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Samples real frame timings from SurfaceFlinger and system graphics pipelines.
 *
 * The measurement has one rule above all others: a number is only ever published when it
 * can be attributed to the app that is in front of the user. When that cannot be
 * established the answer is "no data", with the reason, rather than a plausible looking
 * number that belongs to some other surface.
 *
 * The providers are tried in order of how well they can be attributed, and each one keeps
 * its own state:
 *
 * 1. SurfaceFlinger's frame counters for the app, which count the frames it presented.
 * 2. The presentation timestamps of that very layer, when the build still keeps them.
 *    They are the frames themselves, not a count between two clock readings, and they
 *    are used whenever they are there - this is the source a desktop frame meter reads.
 * 3. The app's own graphics pipeline, which only describes that app's UI thread.
 */
class FpsSampler(
    private val hub: ShellHub,
    var context: Context? = null
) {

    private val _state = MutableStateFlow(FpsState())
    val state: StateFlow<FpsState> = _state.asStateFlow()

    /**
     * The panel's own refresh rate, measured from SurfaceFlinger.
     *
     * Kept apart from the frame rate: the panel can run at 144 Hz while the game
     * presents 90. A display rate has never been a game frame rate, and the two
     * are shown and stored separately.
     */
    private val _displayHz = MutableStateFlow<Float?>(null)
    val displayHz: StateFlow<Float?> = _displayHz.asStateFlow()

    /** When the shell last answered with a display period, and when to ask again. */
    @Volatile
    private var displayHzAtMs = 0L
    @Volatile
    private var lastDisplayHzAttemptMs = 0L

    /**
     * The fastest panel period seen in this process.
     *
     * An LTPO screen reports 120 Hz while idle and 144 Hz only while it is being
     * touched. The newest shell answer is right for "what rate is the screen in
     * right now", but it is wrong as a ceiling: a real 144 frame read taken just
     * after a scroll must not be cut down because the next dump still says 120.
     * The game path keeps using the instantaneous rate; only ordinary apps use
     * this remembered panel ceiling.
     */
    @Volatile
    private var peakShellHz: Float? = null

    /**
     * The most recent active-layer latency dump, used for the first FPS reading too.
     *
     * The display refresh is already read once at the start of every poll. That
     * same dump holds the recent frame timestamps, so reusing it here fills the
     * pill on the first poll without paying for a second privileged command.
     */
    @Volatile
    private var lastActiveLatencyDump: String = ""
    @Volatile
    private var lastActiveLatencyAtMs = 0L

    private val detector = ForegroundDetector(hub)

    /**
     * The last answer about the app in front, and when it was taken.
     *
     * Asking the window manager is a privileged `dumpsys` call. Doing it on
     * every poll would cost as much as the measurement itself, so a known
     * answer is reused for a short while.
     */
    private var lastDetection: ForegroundDetector.Detection? = null
    private var lastDetectionAtMs = 0L

    /** The app in front of the user, as far as it is known. */
    @Volatile
    var foregroundApp: String? = null
        private set

    /**
     * The app actually on screen, before the remembered game target is chosen.
     *
     * The measured target can be a paused game while the user is back in Qstats.
     * The dashboard needs the real foreground app so that case is shown as
     * standby instead of an error about a backgrounded package.
     */
    @Volatile
    var detectedForegroundApp: String? = null
        private set

    /**
     * The last real reading, kept only while the same app stays in front.
     *
     * A missed poll is not a stopped game. The reading is held for at most three
     * failed polls and [FPS_SAMPLE_STALE_MS]. Changing the foreground app, or
     * coming back to Qstats, clears it in the same tick.
     */
    private val readingHold = ReadingHold()
    private var activeTargetPackage: String? = null
    private var activeDetectedPackage: String? = null

    /** The layer of the current foreground app, reused until it stops presenting. */
    private var cachedLayerPackage: String? = null
    private var cachedLayerName: String? = null
    private var cachedLayerIdleTicks = 0

    /** Cached answer about whether the current target owns a game-style surface. */
    private var gameCheckPackage: String? = null
    private var gameCheckResult = false
    private var gameCheckAtMs = 0L

    /** The layer the current reading was taken from. */
    @Volatile
    var measuredLayer: String? = null
        private set

    /**
     * The package of FrameScope itself.
     *
     * It is read from the build so the name is never written twice.
     */
    private val ownPackage: String = runCatching {
        Class.forName("com.framescope.monitor.BuildConfig")
            .getField("APPLICATION_ID")
            .get(null) as String
    }.getOrDefault("com.framescope.monitor")

    /** Where the foreground answer came from. */
    @Volatile
    var foregroundSource: ForegroundDetector.Source = ForegroundDetector.Source.NONE
        private set

    /** Whether the foreground answer is known to be exact. */
    @Volatile
    var foregroundConfident: Boolean = false
        private set

    /** Why the current target was chosen, or why none could be chosen. */
    @Volatile
    var targetReason: String = ""
        private set

    /** The thermal level of the latest poll, used only to label a cap as heat-related. */
    @Volatile
    private var currentThermalStatus: Int? = null

    /** Tracks the rate the game actually presents at, independent of the user's target. */
    private val capTracker = GameCapTracker()

    private val _reports = MutableStateFlow<Map<String, String>>(emptyMap())
    val reports: StateFlow<Map<String, String>> = _reports.asStateFlow()

    /**
     * The counters the device printed the last time it was asked.
     *
     * This is the text that decides the frame rate of a game. When the number
     * is wrong, this text says why.
     */
    @Volatile
    var lastCounterDump: String = ""
        private set

    /** The text the foreground query answered with the last time it ran. */
    @Volatile
    var lastForegroundOutput: String = ""
        private set

    /**
     * The last app that was measured.
     *
     * FrameScope itself is never measured, so this is the app that was in front
     * of the user before the app was opened - the game, usually. The diagnostics
     * need that name to ask SurfaceFlinger about the right layers.
     */
    private val _lastMeasuredPackage = MutableStateFlow<String?>(null)
    val lastMeasuredPackage: StateFlow<String?> = _lastMeasuredPackage.asStateFlow()

    /** When that app was last in front, on the elapsed clock. */
    private var lastMeasuredAtMs = 0L

    /**
     * The device-wide frame counter over the last second.
     *
     * A game's own timestats entry can stay frozen while it presents hundreds
     * of frames; the total at the top of the dump is the counter that moves. A
     * one-second baseline answers quickly when a scene changes, and the cap
     * settling below keeps that shorter window from overshooting 90 or 120.
     */
    private val globalHistory = ArrayDeque<Pair<Long, Long>>()

    /**
     * Why the device-wide counter has no reading this poll.
     *
     * A short window is only a delay: the next poll must arrive quickly so the
     * window can finish. A failed dump is different - then the slow per-layer
     * fallbacks are the only way to get a reading. Keeping them apart stops the
     * game from getting stuck on an old number.
     */
    private var globalWindowPending = false
    private var globalCounterUnavailable = false

    /**
     * When the own layer of the game last answered.
     *
     * While it answers, the device-wide counter is only a fallback and its
     * dump - the counters of every layer of the phone - buys nothing. The
     * fallback is warmed up again as soon as the own layer stops answering.
     */
    private var ownLayerWorkedAtMs = 0L

    /**
     * The frame counters of SurfaceFlinger.
     *
     * This is the source that works for games: a game draws into a buffer
     * queue that keeps no frame timeline, so its presentation timestamps are
     * empty, but SurfaceFlinger still counts the frames it presents.
     */
    private val counters = FpsPollingEngine(hub, ownPackage)

    /** Counts the frames of the primary provider. */
    private val latencyCounter = FrameCounter(DEFAULT_FRAME_BUDGET_NS)
    private val sceneFpsCalculator = SceneFpsCalculator(windowMs = 500L, staleTimeoutMs = 350L)

    /** The layer the rolling Scene calculator belongs to; frames of two layers never mix. */
    private var sceneCalculatorLayer = ""

    /**
     * Cumulative counters of the Scene-style timestamp source.
     *
     * A `--latency` dump is a ring of the last presents, not a lifetime counter.
     * The session logger expects a counter that only grows, so the new frames of
     * each poll are added here instead of publishing the size of one window.
     */
    private var sceneTotalFrames = 0L
    private var sceneJankFrames = 0L
    private var sceneLastTimestampNs = 0L
    private var sceneLastFreshAtMs = 0L
    private var sceneLayerKey = ""

    /** Counts the frames of the gfxinfo provider. */
    private val gfxCounter = FrameCounter(DEFAULT_FRAME_BUDGET_NS)

    /** Which provider produced the reading that is on screen. */
    private var activeSource: FpsSourceKind = FpsSourceKind.NONE

    /**
     * Whether the target of this poll is a game.
     *
     * A game is held to the caps it runs at - 60, 90, 120 - because the
     * compositor adds a few frames on top of them. An ordinary app is not: it
     * is shown exactly what it presented, so 138 stays 138 and 125 stays 125.
     */
    private var measuringGame = false

    /** Set when a layer was found but has not drawn two frames yet. */
    private var pendingWarmUpReason: String? = null

    /** Why the layer was found but has nothing to show, when it is not warming up. */
    private var pendingWarmUpAvailability: MetricAvailability = MetricAvailability.WARMING_UP

    /**
     * The app of the last real reading, and when it was taken.
     *
     * An app that was measured a moment ago and now presents no frames is
     * idle: it is on the screen and it is simply not drawing. An app that was
     * never measured is still warming up, and the two must not look the same
     * on the pill.
     */
    private var lastReadingPackage: String? = null
    private var lastReadingAtMs = 0L

    /** When the layer sweep may run again. */
    private var sweepNextAttemptAt = 0L

    /**
     * When a screen with no frames may be re-checked against the app's layers.
     *
     * A counter that stands still is not proof that nothing is drawing: a game
     * owns several surfaces and SurfaceFlinger counts them one by one, so the
     * surface the counters named can be a still one while another one draws.
     */
    private var idleSweepNextAt = 0L

    /** The fastest rate the display of the phone supports, and when it was read. */
    private var hardwareMaxHz: Float? = null
    private var hardwareMaxHzAtMs = 0L

    private val history = ArrayDeque<Float>()

    /**
     * The last five published readings, oldest last.
     *
     * Each entry is (uptime ms, FPS). The user of the overlay and the raw
     * probe can read this after the game closes, so the poll that named BGMI
     * real FPS and the poll that named it 144 or 0 can be compared by hand.
     */
    private val debugFrameLog = ArrayDeque<Pair<Long, Float>>(5)

    /** Reads the last five published readings; oldest last. */
    fun debugFrameLog(): List<Pair<Long, Float>> = debugFrameLog.toList()

    /**
     * The same readings as a text block, for the raw probe.
     *
     * Each line is `<uptime-ms> <FPS>`; the newest is last. The user reads
     * this after the game closes to see what the overlay showed for the last
     * polls, including polls that said 0 or read as the panel's 144.
     */
    fun debugFrameLogText(): String =
        debugFrameLog.joinToString("\n") { (at, fps) -> "$at $fps" }

    // --- gfxinfo provider state ----------------------------------------------------

    private var gfxNextAttemptAt = 0L
    private var gfxFailures = 0

    init {
        detector.context = context
    }

    fun reset() {
        latencyCounter.reset()
        gfxCounter.reset()
        resetSceneCounters()
        history.clear()
        activeSource = FpsSourceKind.NONE
        measuredLayer = null
        detectedForegroundApp = null
        activeTargetPackage = null
        activeDetectedPackage = null
        clearHeldReading()
        clearLayerCache()
        sweepNextAttemptAt = 0L
        idleSweepNextAt = 0L
        globalHistory.clear()
        globalWindowPending = false
        globalCounterUnavailable = false
        lastActiveLatencyDump = ""
        lastActiveLatencyAtMs = 0L
        currentThermalStatus = null
        capTracker.reset()
        gameCheckPackage = null
        gameCheckResult = false
        gameCheckAtMs = 0L
        _state.value = FpsState()
    }

    /** Drops the held number so no poll can bring it back. */
    private fun clearHeldReading() = readingHold.clear()

    /** The layer list is only needed again when the app changes or its layer dies. */
    private fun clearLayerCache() {
        cachedLayerPackage = null
        cachedLayerName = null
        cachedLayerIdleTicks = 0
    }

    private fun resetSceneCounters() {
        sceneTotalFrames = 0L
        sceneJankFrames = 0L
        sceneLastTimestampNs = 0L
        sceneLastFreshAtMs = 0L
        sceneLayerKey = ""
        sceneCalculatorLayer = ""
        sceneFpsCalculator.reset()
    }

    /**
     * Takes one measurement.
     *
     * @param targetFps the refresh rate the frame budget is derived from
     */
    suspend fun sample(targetFps: Int = 60, thermalStatus: Int? = null): FpsState {
        currentThermalStatus = thermalStatus?.takeIf { it in 0..6 }
        updateDisplayHzFromShell()
        val nowUptime = monotonicNowNs()
        detector.context = context
        val nowMs = SystemClock.elapsedRealtime()
        val cachedDetection = lastDetection
        val detection = if (
            cachedDetection != null &&
            cachedDetection.known &&
            nowMs - lastDetectionAtMs < FOREGROUND_TTL_MS
        ) {
            cachedDetection
        } else {
            detector.detect().also {
                lastDetection = it
                lastDetectionAtMs = nowMs
                lastForegroundOutput = detector.lastOutput
            }
        }

        foregroundSource = detection.source
        foregroundConfident = detection.confident

        val detected = detection.packageName
        detectedForegroundApp = detected

        // The raw probe must keep naming the last real game even while FrameScope
        // or the launcher is in front, so `_lastMeasuredPackage` is only ever
        // updated for a game. The live FPS below uses the app actually on screen:
        // the device-wide presented-frame counter measures the current screen for
        // any app, not only games.
        val remembered = _lastMeasuredPackage.value
        val rememberedFresh = !remembered.isNullOrBlank() && !isNonGame(remembered) &&
            nowMs - lastMeasuredAtMs < REMEMBERED_TARGET_MS
        val detectedGame = !detected.isNullOrBlank() && detected != ownPackage &&
            !isNonGame(detected)

        // FrameScope's own overlay is never the game. While it is dragged over a
        // match, the compositor presents that window at the panel rate, and the
        // device-wide counter then reads 144 - those are not frames the game drew.
        // When the overlay takes input focus, keep measuring the last real game
        // from its own layer instead of switching to Qstats' own windows.
        val pkg = targetForMeasurement(detected, ownPackage, remembered, rememberedFresh)

        // A change of target is a boundary: the old number belongs to another app.
        // Qstats in front is standby even when an overlay focus still names the
        // game behind it, so that case clears the pill too.
        val foregroundChanged = !detected.isNullOrBlank() && detected != activeDetectedPackage
        if (pkg != activeTargetPackage || foregroundChanged || detected == ownPackage) {
            clearHeldReading()
            clearLayerCache()
            activeTargetPackage = pkg
            activeDetectedPackage = detected
        }

        // The active-layer probe below settles its reading before game detection
        // runs, using the classification left by the previous poll. When the
        // target is no longer the last measured game, this poll is a home screen
        // or a normal app: a real 138 is 138, never a game's 120. A game that is
        // still in front keeps its classification, so the game path and all of
        // its caps stay exactly as they were.
        if (measuringGame && pkg != remembered) measuringGame = false

        if (pkg.isNullOrBlank()) {
            return publishUnavailable(
                source = "no source",
                kind = FpsSourceKind.NONE,
                reason = detection.detail ?: "Waiting for a foreground app",
                availability = if (detection.detail?.contains("Shizuku") == true) {
                    MetricAvailability.SHIZUKU_REQUIRED
                } else {
                    MetricAvailability.PERMISSION_REQUIRED
                },
                nowUptime = nowUptime
            )
        }

        // The app in front is known, but the frame timing needs SurfaceFlinger, which
        // needs a privileged shell. The command fails immediately when there is none, so
        // the app name stays right and the frame rate says why it is missing.
        if (hub.status.value.state != AccessState.READY) {
            return publishUnavailable(
                source = "no source",
                kind = FpsSourceKind.NONE,
                reason = "No privileged shell is connected (Shizuku or local ADB), " +
                    "so the frame rate of $pkg cannot be measured",
                availability = MetricAvailability.SHIZUKU_REQUIRED,
                nowUptime = nowUptime
            )
        }

        // Scene-style immediate reading: the active-layer `--latency` dump already
        // carries the last presents, so the pill can show a real FPS on the very
        // first poll instead of waiting for a counter baseline. Qstats' own window
        // is never measured: its frames belong to the app, not to the game.
        val fromActiveLatency = sampleFromActiveLatency(
            pkg = pkg,
            nowUptime = nowUptime,
            allowActiveLayer = detected != ownPackage && pkg != ownPackage
        )
        if (fromActiveLatency != null) return fromActiveLatency

        // TimeStats prints nothing until it is switched on. Do this before the
        // game-layer check below: that check reads the same dump, and a first
        // poll that saw an empty dump cached "not a game" for ten seconds.
        counters.ensureReady()

        // A game is measured only from its own layer. Scene FPS Meter does the same:
        // it reads the present timestamps of the surface the game draws into, so a
        // moving overlay or a status-bar update cannot add frames to the reading.
        // A normal app (Chrome, a browser, a chat app) is NOT a game just because
        // it is in front: its own surface can be perfectly still while the screen
        // is drawing, and the device-wide counter is then the real screen FPS.
        val gameTarget = (detectedGame || (rememberedFresh && pkg == remembered)) &&
            looksLikeGameTarget(pkg, nowMs)
        measuringGame = gameTarget

        if (pkg != foregroundApp) {
            // Reset only the per-layer baselines. Never blank the published FPS
            // here: usage access is approximate and flips between the game and
            // the launcher, and every flip used to blank the pill to "--".
            onTargetChanged()
        }
        foregroundApp = pkg
        if (detectedGame) {
            _lastMeasuredPackage.value = detected
            lastMeasuredAtMs = nowMs
        } else if (rememberedFresh && remembered != null && pkg == remembered) {
            // The game is still the measurement target even though the overlay
            // window holds the input focus. Keep that target fresh while it is
            // being measured from its own layer.
            lastMeasuredAtMs = nowMs
        }

        pendingWarmUpReason = null

        // The device-wide counter counts every surface the compositor presents.
        // On the home screen and other apps it IS the live screen FPS, so it is
        // tried first: it cannot be blocked by a slow per-layer probe.
        // A game is measured by the frames of its own layer: that is the only
        // number that belongs to the game, and BGMI at its 120 fps cap must
        // read 120 and not the rate of the panel.
        //
        // For a game, warm the device-wide baseline with one quick read before
        // the slow layer probes. Their dumps can take longer than the two-second
        // baseline window, which used to clear it on every poll and leave the
        // fallback with no window to measure at all.
        //
        // The warm-up is only needed when the own layer of the game is not
        // answering. When it does answer, the device-wide read is a whole
        // device dump that buys nothing: it is the fallback, and the fallback
        // is only needed when the first source fails.
        val ownLayerAnswers = nowMs - ownLayerWorkedAtMs < OWN_LAYER_TRUST_MS
        val earlyGlobalReading = if (gameTarget && !ownLayerAnswers) {
            readGlobalFrames(pkg, nowUptime, appPackage = pkg)
        } else null

        // A game is measured from the frames of its own layer. That is the
        // only number that belongs to the game: BGMI at its 120 fps cap
        // presents 120 frames a second in its own surface, and the phone and
        // the processor decide whether it can hold that rate. The device-wide
        // counter is the fallback for a game whose own counter is frozen.
        suspend fun readOwnLayer(): FpsState? =
            sampleFromSceneLatency(pkg, nowUptime)
                ?: sampleFromCounters(pkg, targetFps, nowUptime)
                // Fallbacks for a game whose own counter entry is frozen. The
                // unnamed "active layer" probe is not used: while the pill is
                // dragged it answers for Qstats' own surface at 144 Hz.
                ?: sampleFromLatency(pkg, targetFps, nowUptime)
                ?: sampleFromGfxInfo(pkg, targetFps, nowUptime)

        // Every other app is measured from the frames that APP presented, the
        // same way a game is: the present timestamps of its own window, and
        // then the frames its graphics pipeline drew over the last 550 ms.
        // That is the real rate of the app - 144 when it really draws 144,
        // 138 when frames are missed, 60 for a video, 30 for a slow screen.
        //
        // It used to publish the rate the panel can do - a constant 144 on
        // this phone - so every app read 144 whatever it was really doing.
        // The panel's rate is the ceiling of the reading and is shown beside
        // it, but it is never the reading itself.
        suspend fun readAppWindow(): FpsState? =
            sampleFromSceneLatency(pkg, nowUptime)
                ?: sampleFromGfxInfo(pkg, targetFps, nowUptime)
                ?: sampleFromCounters(pkg, targetFps, nowUptime)
                ?: sampleFromLatency(pkg, targetFps, nowUptime)

        // The layer read has a budget so that a cancelled layer dump cannot
        // consume the whole poll: the honest device-wide fallback has to fit
        // inside the sample timeout.
        val fromOwnLayer = if (gameTarget) {
            withTimeoutOrNull(OWN_LAYER_BUDGET_MS) { readOwnLayer() }
        } else {
            withTimeoutOrNull(OWN_LAYER_BUDGET_MS) { readAppWindow() }
        }
        if (fromOwnLayer != null) {
            ownLayerWorkedAtMs = nowMs
            return fromOwnLayer
        }

        // The frames the DISPLAY presented are the last resort for a screen
        // that is not a game. They belong to the screen, not to the app, so
        // they are only published when the app itself has no layer that can
        // be read.
        val fromGlobalEarly = if (!gameTarget) {
            sampleFromGlobalCounter(pkg, nowUptime, appPackage = pkg, displayCounter = true)
        } else null
        if (fromGlobalEarly != null) return fromGlobalEarly

        // A short window is only a delay; the next poll must arrive quickly so
        // the window can finish. Do not start second-long layer probes here,
        // they used to push the next poll past the window forever.
        if (!gameTarget && globalWindowPending && !globalCounterUnavailable) {
            return publishUnavailable(
                source = "SurfaceFlinger presented frames",
                kind = FpsSourceKind.TIMESTATS,
                reason = "Waiting for the next frame window of $pkg",
                availability = MetricAvailability.WARMING_UP,
                nowUptime = nowUptime
            )
        }

        // A game's own layer can stop answering entirely (many ROMs keep no
        // present counter for the game's buffer). Without this fallback the pill
        // blanks to "--" mid-match and restarts, which is the gap the user sees.
        // The counter is labelled honestly as SurfaceFlinger presented frames.
        if (gameTarget) {
            // Read again while the baseline is warm: this number is current.
            val fromGlobalLate = sampleFromGlobalCounter(pkg, nowUptime, appPackage = pkg)
            if (fromGlobalLate != null) return fromGlobalLate
            // If the second read failed, the early window is still real. Show it
            // with its true age instead of blanking the pill.
            if (earlyGlobalReading != null) return publishGlobalFrames(earlyGlobalReading)
            if (globalWindowPending && !globalCounterUnavailable) {
                return publishUnavailable(
                    source = "SurfaceFlinger presented frames",
                    kind = FpsSourceKind.TIMESTATS,
                    reason = "Waiting for the next frame window of $pkg",
                    availability = MetricAvailability.WARMING_UP,
                    nowUptime = nowUptime
                )
            }
        }

        // A layer was found and it is still warming up - that is a better answer
        // than "no source".
        val warmUp = pendingWarmUpReason
        if (warmUp != null) {
            return publishUnavailable(
                source = "SurfaceFlinger latency",
                kind = FpsSourceKind.SURFACE_FLAINGER_LATENCY,
                reason = warmUp,
                availability = pendingWarmUpAvailability,
                nowUptime = nowUptime
            )
        }

        return publishUnavailable(
            source = "no source",
            kind = FpsSourceKind.NONE,
            reason = "No frame source could be attributed to $pkg",
            availability = MetricAvailability.UNSUPPORTED,
            nowUptime = nowUptime
        )
    }

    /**
     * Asks every layer for its latency on its own.
     *
     * The layers of the app in front come first. A game can own a dozen of them
     * and only one is drawing, so the newest ones are asked first and the rest
     * is left out. When the app's own layers cannot be found, the newest layers
     * of the device are asked instead - the surface that drew last belongs to
     * the app in front.
     */
    private suspend fun sampleLayersOneByOne(
        pkg: String,
        list: String
    ): List<LayerSample> {
        val candidates = layerNamesFor(list, pkg, ownLimit = 6, newestLimit = 6)
        if (candidates.isEmpty()) return emptyList()

        // The whole sweep has a budget. A layer that hangs the shell must not
        // hold the measurement hostage, so the sweep stops when it is used up.
        val deadline = SystemClock.elapsedRealtime() + SWEEP_BUDGET_MS
        val samples = mutableListOf<LayerSample>()
        for (name in candidates) {
            if (SystemClock.elapsedRealtime() > deadline) break

            val dump = hub.execOrNull(ShellCommands.surfaceLatencyOfLayer(name), 900)?.out.orEmpty()
            if (dump.isNotBlank()) samples += parseLayerLatencies("@@@$name\n$dump")
        }
        return samples
    }

    /** One usable device-wide frame-count window, kept until it is published. */
    private data class GlobalFpsReading(
        val fps: Float,
        val frameTimeMs: Float,
        val layer: String,
        /** True when the counter is the display's own, not a layer's. */
        val display: Boolean = false,
        val totalFrames: Long,
        val elapsedMs: Long,
        val appPackage: String?,
        val nowUptime: Long,
        val readAtElapsedMs: Long = SystemClock.elapsedRealtime()
    )

    /**
     * Reads the device-wide counter and advances its baseline without publishing.
     *
     * The per-layer counter of a game can stay frozen while the game keeps
     * presenting frames; on this device the total at the top of the timestats
     * dump grows by the real frame count (264 frames in two seconds for a game
     * running at 120). The growth over the one-second window is the reading, and
     * it cannot pick a wrong layer because it names no layer. That also makes it
     * the live screen FPS of the home screen or any non-game app.
     *
     * The read is separated from the publish so a game can keep this baseline
     * warm while it tries its own layers first. Previously the slow layer dumps
     * made every poll older than the two-second window, so the baseline was
     * cleared and the fallback never had a window to measure.
     */
    private suspend fun readGlobalFrames(
        pkg: String,
        nowUptime: Long,
        appPackage: String? = pkg,
        displayCounter: Boolean = false
    ): GlobalFpsReading? {
        // The whole device is printed for this one number. The gate keeps it
        // to one dump a second; the counters grow into a window in that time.
        if (!HeavyDumpGate.take(SystemClock.elapsedRealtime())) return null

        val dump = hub.execOrNull(
            ShellCommands.surfaceTotalFrames(),
            GLOBAL_COUNTER_TIMEOUT_MS
        )?.out.orEmpty()
        // The counter of the display itself is the number of frames the screen
        // presented - the rate a home screen scrolls at. The counter of a layer
        // is the number of frames that layer drew, which is what a game needs
        // and what a standing screen does not have.
        val layerFrames = layerPresentedFrames(dump)
        val displayFrames = displayPresentedFrames(dump)
        // The counter of the display is the rate of the screen. The counter of
        // one layer is the rate of that layer, and a standing layer of a
        // launcher has none - the window layer of the app in front is measured
        // instead, which is the layer that really draws while a finger is on
        // the glass.
        val frames = if (displayCounter) displayFrames else layerFrames
        if (frames == null) {
            // The dump did not answer. The slow per-layer sources may still work.
            globalCounterUnavailable = true
            globalWindowPending = false
            return null
        }
        globalCounterUnavailable = false

        val nowMs = SystemClock.elapsedRealtime()
        // A baseline left over from the game or from a long pause is not a frame
        // window; dividing by it would report an average of old history. Start
        // a fresh window and answer on the next poll instead.
        if (globalHistory.lastOrNull()?.let { nowMs - it.first > GLOBAL_COUNTER_STALE_MS } == true) {
            globalHistory.clear()
        }
        val newest = globalHistory.lastOrNull()
        if (newest != null && frames < newest.second) {
            // The counter restarted. Its previous samples no longer describe
            // the same timeline, so this poll starts a fresh window.
            globalHistory.clear()
            globalHistory.addLast(nowMs to frames)
            globalWindowPending = true
            return null
        }
        globalHistory.addLast(nowMs to frames)
        // Keep the window near a second, but never throw away the previous
        // sample. A game poll can be slow; without this the old sample is pruned
        // before the next poll and the counter never gets a window at all.
        while (
            globalHistory.size > 2 &&
            nowMs - globalHistory.first().first > GLOBAL_COUNTER_WINDOW_MS
        ) globalHistory.removeFirst()

        val baseline = globalHistory.first()
        val elapsedMs = nowMs - baseline.first
        if (elapsedMs < MIN_COUNTER_WINDOW_MS) {
            globalWindowPending = true
            return null
        }
        val fps = (frames - baseline.second) * 1_000f / elapsedMs
        // The display counter is the live screen for an ordinary app, so it is
        // judged against the panel ceiling. A game fallback still uses the exact
        // instantaneous rate it used before.
        val displayHz = rateHzForReading()
        if (!isPlausibleFps(fps, displayHz)) {
            globalWindowPending = false
            return null
        }
        globalWindowPending = false

        // This counter sees every surface the compositor presents while the game
        // is in front, not only the game's own frames. A few extra status-bar or
        // overlay frames can therefore push a 90 fps lobby to 92 or a 120 fps
        // match to 129. Hold the number at the cap it just crossed; never push a
        // reading upward, and leave every other source untouched.
        val settledFps = settleReading(fps, displayHz)
        return GlobalFpsReading(
            fps = settledFps,
            frameTimeMs = 1_000f / settledFps,
            layer = if (displayCounter) {
                "the display"
            } else {
                "the frames presented while $pkg was in front"
            },
            display = displayCounter,
            totalFrames = frames - baseline.second,
            elapsedMs = elapsedMs,
            appPackage = appPackage,
            nowUptime = nowUptime,
            readAtElapsedMs = nowMs
        )
    }

    /** Publishes a device-wide window read on this poll or held as a fallback. */
    private fun publishGlobalFrames(reading: GlobalFpsReading): FpsState {
        activeSource = FpsSourceKind.TIMESTATS
        measuredLayer = reading.layer
        val ageMs = (SystemClock.elapsedRealtime() - reading.readAtElapsedMs).coerceAtLeast(0L)
        publish(
            fps = reading.fps,
            frameTimeMs = reading.frameTimeMs,
            source = if (reading.display) {
                "the frames the display presented"
            } else {
                "SurfaceFlinger presented frames"
            },
            kind = FpsSourceKind.TIMESTATS,
            layer = if (reading.display) "the display" else reading.layer,
            totalFrames = reading.totalFrames,
            jankFrames = 0L,
            sampleAgeMs = ageMs,
            windowMs = reading.elapsedMs,
            appPackage = reading.appPackage,
            nowUptime = reading.nowUptime
        )
        return _state.value
    }

    /** Reads and immediately publishes the device-wide presented-frame counter. */
    private suspend fun sampleFromGlobalCounter(
        pkg: String,
        nowUptime: Long,
        appPackage: String? = pkg,
        displayCounter: Boolean = false
    ): FpsState? {
        val reading = readGlobalFrames(pkg, nowUptime, appPackage, displayCounter) ?: return null
        return publishGlobalFrames(reading)
    }

    /**
     * Scene-style FPS from the active layer's present timestamps.
     *
     * This is the first thing tried because a single `--latency` dump already
     * holds the last ~127 presents. The rate is those frames over their own time
     * span, so it is real on the first poll - unlike a cumulative counter, which
     * needs two reads and a short wait. The dump read for the display refresh at
     * the start of this poll is reused when it is still fresh, so the pill does
     * not pay for a second shell command before it can show a number.
     *
     * Qstats' own surface is never a measurement target. If its window is in
     * front, the active layer can only be its own UI, so this source is skipped.
     */
    private suspend fun sampleFromActiveLatency(
        pkg: String,
        nowUptime: Long,
        allowActiveLayer: Boolean
    ): FpsState? {
        if (!allowActiveLayer) return null
        val nowMs = SystemClock.elapsedRealtime()
        val dump = lastActiveLatencyDump.takeIf {
            it.isNotBlank() && nowMs - lastActiveLatencyAtMs <= ACTIVE_LATENCY_CACHE_MS
        } ?: hub.execOrNull(
            ShellCommands.surfaceLatencyDefault(),
            ACTIVE_LATENCY_TIMEOUT_MS
        )?.out.orEmpty()
        if (dump.isBlank()) return null
        // This dump was fetched for the frame timestamps. Its header also tells
        // the panel period; remember the fastest mode for non-game ceilings only.
        rememberPeakHzFromDump(dump)

        val sample = parseLayerLatencies("@@@active\n$dump").firstOrNull() ?: return null
        val presents = sample.presents
        if (presents.size < MIN_EXACT_FRAMES) return null

        val nowUptimeNs = monotonicNowNs()
        val nowElapsedNs = SystemClock.elapsedRealtimeNanos()
        val ageNs = presentationAgeNs(presents.last(), nowUptimeNs, nowElapsedNs) ?: return null
        val deltas = presents.zipWithNext { a, b -> b - a }
        // This rejects a standing surface and a buffer that refreshed after a
        // long idle gap: neither series can describe a live frame rate.
        val stats = computeFrameStats(deltas) ?: return null
        val fps = stats.fps
        val displayHz = rateHzForReading()
        if (fps < MIN_GAME_FPS || !isPlausibleFps(fps, displayHz)) return null
        val settled = settleReading(fps, displayHz)

        activeSource = FpsSourceKind.SURFACE_FLAINGER_LATENCY
        measuredLayer = "the active presented layer"
        targetReason = "active layer present timestamps"
        publish(
            fps = settled,
            frameTimeMs = 1_000f / settled,
            source = "SurfaceFlinger frame times",
            kind = FpsSourceKind.SURFACE_FLAINGER_LATENCY,
            layer = measuredLayer,
            totalFrames = presents.size.toLong(),
            jankFrames = stats.jank.toLong(),
            sampleAgeMs = ageNs / 1_000_000L,
            windowMs = deltas.sum() / 1_000_000L,
            low1PercentFps = lowPercentFps(deltas, 1),
            low5PercentFps = lowPercentFps(deltas, 5),
            appPackage = pkg,
            nowUptime = nowUptime
        )
        return _state.value
    }

    /**
     * The primary provider: the frames SurfaceFlinger counted for the app.
     *
     * The counters are cumulative, so this is the growth over a one second
     * window divided by the length of that window. The window is a second and
     * not the gap between two polls: a game at 120 fps presents 48 frames in
     * 400 ms, and one dump that arrives late moves that rate by several
     * frames, while over a second it moves it by less than one.
     *
     * Once the counters name the layer, its own presentation timestamps are
     * asked for. When the build keeps them, they are the exact frames and
     * they answer first; when it does not - Android is deprecating the frame
     * tracker - the counters are the whole answer. A screen that is standing
     * still presents nothing, and there the display refresh rate is shown
     * instead of a zero that would look like a broken app.
     */
    private suspend fun sampleFromCounters(
        pkg: String,
        targetFps: Int,
        nowUptime: Long
    ): FpsState? {
        val displayHz = rateHzForReading()
        val tick = counters.tick(pkg, displayHz) ?: return null
        measuredLayer = tick.layer
        lastCounterDump = tick.raw

        val windowSeconds = if (tick.windowNs > 0L) tick.windowNs / 1_000_000_000.0 else 0.0
        if (windowSeconds <= 0.0) return null

        // The counter is a cumulative total. It only says something when it
        // grew during this window. A standing counter - a game that froze, an
        // app that went idle, or a surface that stopped presenting - is NOT a
        // zero frame rate. Publishing 0 here is what made the overlay show
        // "0.0 fps / 0.0 ms" even though the game had been measured correctly
        // moments before. The old sampler kept its last reading instead.
        val idle = tick.staticScreen && tick.belongsToApp
        if (idle || tick.frames <= 0L) return null
        // When the game does not name its surface, the engine falls back to the
        // layer that grew most. That could be any other app; its rate must never
        // be published as the game's. Let the global counter answer instead.
        if (!tick.belongsToApp) return null
        val fps: Double = tick.fps
        if (fps <= 0.0) return null
        // When the layer named its display rate, the counters already clamped
        // the growth to it - and that rate is bucketed in 30 Hz steps, so a
        // 165 Hz panel reads as 180 and must not be judged against 165.
        if (tick.displayRefreshRate == null && !isPlausibleFps(fps.toFloat(), displayHz)) {
            return null
        }

        // The exact frame times of the layer the counters picked. They are the
        // frames themselves, so they are preferred over the count as soon as
        // two dumps of them exist.
        //
        // This is asked even when the counters say nothing is drawing: a game
        // can keep its own frame counter still - the counter of a layer that
        // renders into a buffer queue is not always advanced - while its frames
        // are presented. The timestamps are then the truth, and they already
        // carry their own freshness check, so an idle screen still falls
        // through to the display rate below.
        val exact = sampleExactLatency(pkg, tick.layer, targetFps)
        if (exact != null) return exact

        activeSource = FpsSourceKind.TIMESTATS

        // The counters are described by their own report: a SurfaceFlinger
        // dump is hundreds of lines, and putting it in a StateFlow on every
        // poll would cost more than the measurement did.
        _reports.value = retainReport(
            _reports.value,
            pkg,
            buildString {
                appendLine("app: $pkg")
                appendLine("source: SurfaceFlinger counters")
                appendLine("layer: ${tick.layer}")
                appendLine("frames in this window: ${tick.frames}")
                appendLine("janky frames: ${tick.janky}")
                appendLine("window: ${(windowSeconds * 1000.0).toLong()} ms")
                tick.renderRate?.let { appendLine("render rate: $it fps") }
                tick.displayRefreshRate?.let { appendLine("display refresh rate: $it Hz") }
            }
        )

        // The counter sees the game plus the small compositor overhead, so a
        // 90 fps lobby can read 93 and a 120 fps match 129. Settle a small
        // overshoot onto the real cap; never push a low reading upward.
        val settledFps = settleReading(fps.toFloat(), displayHz)
        publish(
            fps = settledFps,
            frameTimeMs = if (settledFps > 0f) (1000f / settledFps).toFloat() else 0f,
            source = "SurfaceFlinger counters",
            kind = FpsSourceKind.TIMESTATS,
            layer = tick.layer,
            totalFrames = tick.frames,
            jankFrames = tick.janky,
            sampleAgeMs = 0L,
            windowMs = (windowSeconds * 1000.0).toLong(),
            appPackage = pkg,
            nowUptime = nowUptime
        )
        return _state.value
    }

    /**
     * The monotonic clock in nanoseconds, on every supported API.
     *
     * `SystemClock.uptimeNanos()` only exists from API 35. On older builds the
     * millisecond uptime is the same clock with less precision, which is enough
     * for the age check below. The elapsed clock is still offered separately,
     * so a timestamp stamped on either clock stays plausible.
     */
    private fun monotonicNowNs(): Long =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            SystemClock.uptimeNanos()
        } else {
            SystemClock.uptimeMillis() * 1_000_000L
        }

    /**
     * How old a presentation timestamp is, on whichever clock the device used.
     *
     * SurfaceFlinger can stamp frames with `CLOCK_MONOTONIC` (uptime) or with
     * `CLOCK_ELAPSED` (elapsed realtime). The two clocks differ by all the time
     * the phone spent asleep - on this device that difference was 134117 ms.
     * Comparing an elapsed-realtime timestamp with uptime is what printed that
     * age even for a frame that had just been drawn.
     *
     * Both clocks are offered because the source is not named in the dump. Only
     * an age that is small on one of them can describe a live frame; the smaller
     * of the plausible answers is the age shown in the overlay.
     */
    private fun presentationAgeNs(
        newestNs: Long,
        nowUptimeNs: Long,
        nowElapsedNs: Long,
        maxAgeNs: Long = FRAME_MAX_AGE_NS
    ): Long? {
        if (newestNs <= 0L) return null
        val uptimeAge = nowUptimeNs - newestNs
        val elapsedAge = nowElapsedNs - newestNs
        val plausible = listOf(uptimeAge, elapsedAge).filter { it in 0L..maxAgeNs }
        return plausible.minOrNull()
    }

    /**
     * The exact presentation times of one layer.
     *
     * `dumpsys SurfaceFlinger --latency <layer>` answers with the timestamps
     * SurfaceFlinger recorded for every frame the layer presented. Nothing has
     * to be divided by a clock the two processes share, so a slow dump cannot
     * move the number - the only thing a desktop frame meter does differently
     * is draw it.
     *
     * Nothing is published when the layer has no timestamps: a game on a build
     * that has deprecated the frame tracker answers with nothing, and the
     * counters are then the only source.
     */
    private suspend fun sampleExactLatency(
        pkg: String,
        layer: String,
        targetFps: Int
    ): FpsState? {
        // The counters print the layer name, which is exactly what `--latency`
        // compares against. A list entry wrapped in `RequestedLayerState{...}`
        // is not a name, so the wrapper is removed before the layer is asked.
        val name = surfaceLayerName(layer)
        if (name.isBlank()) return null

        val dump = hub.execOrNull(
            ShellCommands.surfaceLatencyOfLayer(name),
            EXACT_LATENCY_TIMEOUT_MS
        )?.out.orEmpty()
        if (dump.isBlank()) return null
        rememberPeakHzFromDump(dump)

        val sample = parseLayerLatencies("@@@$name\n$dump").firstOrNull() ?: return null
        if (sample.presents.size < MIN_EXACT_FRAMES) return null

        // The presentation times are on CLOCK_MONOTONIC. The app asks about
        // both clocks it can compare with, so a build that reports the other
        // one is not mistaken for a layer that stopped drawing.
        val uptime = monotonicNowNs()
        val elapsed = SystemClock.elapsedRealtimeNanos()
        val newest = sample.presents.last()
        val ageNs = presentationAgeNs(newest, uptime, elapsed) ?: return null

        // Use SceneFpsCalculator for the FPS value: deduplication prevents
        // ring-buffer overlaps from inflating the count, and the stale timeout
        // drops to 0 when no new frames arrive. A game owns several layers, so
        // the rolling window must start again whenever the layer changes.
        if (sceneCalculatorLayer != name) {
            sceneFpsCalculator.reset()
            sceneCalculatorLayer = name
        }
        val displayHz = rateHzForReading() ?: 60f
        val sceneResult = sceneFpsCalculator.calculate(
            sample.presents, displayHz, SystemClock.elapsedRealtime()
        )
        if (!sceneResult.isSceneActive || sceneResult.fps <= 0) return null
        val fps = sceneResult.fps.toFloat()
        if (!isPlausibleFps(fps, displayHz)) return null
        val settled = settleReading(fps, displayHz)

        activeSource = FpsSourceKind.SURFACE_FLAINGER_LATENCY
        measuredLayer = layer

        publish(
            fps = settled,
            frameTimeMs = 1_000f / settled,
            source = "SurfaceFlinger frame times",
            kind = FpsSourceKind.SURFACE_FLAINGER_LATENCY,
            layer = layer,
            totalFrames = sample.presents.size.toLong(),
            jankFrames = sceneResult.jankFrames.toLong(),
            sampleAgeMs = ageNs / 1_000_000L,
            windowMs = (sceneResult.avgFrameTimeMs * sceneResult.fps).toLong().coerceAtLeast(0L),
            low1PercentFps = null,
            low5PercentFps = null,
            appPackage = pkg,
            nowUptime = uptime
        )
        return _state.value
    }

    /** A launcher or a system surface is never the game the user is measuring. */
    private fun isNonGame(pkg: String): Boolean = Parsers.isForegroundNoise(pkg)

    /**
     * True only when the app owns a game-style drawing surface.
     *
     * The foreground name alone is not enough: Chrome or a chat app is not a
     * game, even though usage access reports it in front. SurfaceFlinger names
     * a game's buffer `SurfaceView[package/Activity](BLAST)`; normal apps use
     * names like `ChromeChildSurface` and are measured with the screen-wide
     * counter instead. The answer is cached briefly because the dump is large.
     */
    private suspend fun looksLikeGameTarget(pkg: String, nowMs: Long): Boolean {
        if (isNonGame(pkg)) return false
        if (gameCheckPackage == pkg && nowMs - gameCheckAtMs < GAME_CHECK_TTL_MS) {
            return gameCheckResult
        }
        val dump = hub.execOrNull(
            ShellCommands.surfaceTimeStatsDumpOf(pkg), GAME_CHECK_TIMEOUT_MS
        )?.out.orEmpty()
        val game = TimeStats.readAllUnfiltered(dump).any { reading ->
            TimeStats.belongsTo(reading, pkg) && FpsSampler.isGameLayerName(reading.layer)
        }
        gameCheckPackage = pkg
        gameCheckResult = game
        gameCheckAtMs = nowMs
        return game
    }

    /**
     * True when a frame rate can belong to this screen.
     *
     * A screen cannot present more frames than it refreshes, so a number above
     * that is a counter that was read wrong and not a frame rate.
     */
    private fun isPlausibleFps(fps: Float): Boolean =
        isPlausibleFps(fps, rateHzForReading())

    /**
     * Removes the few extra frames the compositor adds on top of a game's cap.
     *
     * The device-wide counter is the only source that keeps counting when a
     * game's own entry is frozen, but it counts every surface, so 90 can appear
     * as 92 and 120 as 129. Only a small overshoot above a normal game cap is
     * pulled down; a reading below a cap is never inflated, and a game running
     * at a rate that is not one of these steps is published as measured.
     */
    /**
     * The reading as it is published.
     *
     * A game is settled onto the cap it runs at, because the compositor adds a
     * few frames on top of the game's own rate. An ordinary app is not: the
     * frames it presented are the number, so 138 stays 138.
     */
    internal fun settleReading(fps: Float, displayHz: Float?, isGame: Boolean = measuringGame): Float {
        if (isGame) return settleToGameCap(fps, displayHz)
        // No screen presents more frames than it refreshes. A reading above the
        // panel is held at the panel, and a reading below it is left alone.
        val ceiling = displayHz?.takeIf { it > 0f }
        if (ceiling != null && fps > ceiling) return ceiling
        return fps
    }

    internal fun settleToGameCap(fps: Float, displayHz: Float?): Float {
        val ceiling = displayHz?.takeIf { it > 0f }
        if (ceiling != null && fps > ceiling * 1.02f && fps <= ceiling * 1.5f) {
            // The device-wide counter also sees the overlay and status bar, so a
            // 120 fps match can read 133. No screen presents more frames than it
            // refreshes: hold that overshoot at the ceiling, never above it. An
            // absurd reading is left for the plausibility check to reject.
            return ceiling
        }
        // Only real game rates belong here. Fractional panel multipliers such as
        // 0.8 × 144 = 115.2 used to pull a genuine 120 down to 115.2 and a 90 down
        // to 86.4 on a 144 Hz screen, which was a measurement error, not a cap.
        // Some ROMs do not report the current refresh rate at all, so the standard
        // rates are also the fallback ceiling: 133 sits just above 120 and is a
        // compositor overshoot, while a genuine 144 is left untouched.
        val caps = buildList {
            addAll(listOf(30f, 45f, 60f, 72f, 90f, 120f, 144f, 165f))
            if (ceiling != null) add(ceiling)
        }
            .filter { cap -> ceiling == null || cap <= ceiling * 1.02f }
            .distinct()
            .sortedDescending()
        for (cap in caps) {
            val tolerance = if (cap >= 120f) 1.12f else 1.08f
            if (fps > cap && fps <= cap * tolerance) return cap
        }
        return fps
    }

    /** The frame rate of the slowest given share of frame intervals. */
    private fun lowPercentFps(deltas: List<Long>, percent: Int): Float? {
        // The same sanitized intervals that computeFrameStats uses: a 4.5 s shell
        // stall is a missing poll, not a 0.2 fps frame of the game.
        val usable = sanitizeFrameIntervals(deltas)
        if (usable.size < 2) return null
        val slowestFirst = usable.sortedDescending()
        val index = ((slowestFirst.size - 1) * percent / 100).coerceIn(0, slowestFirst.lastIndex)
        val frameMs = slowestFirst[index] / 1_000_000f
        return if (frameMs > 0f) 1000f / frameMs else null
    }

    /**
     * The refresh rate of the panel itself, not the rate of this app's window.
     *
     * SurfaceFlinger's latency header is the first choice because it measures the
     * screen the phone is actually presenting. DisplayManager is the fallback for
     * builds without a privileged shell; it reports the window's rate, which is
     * why the interface used to stop at 120 on a 144 Hz panel.
     */
    private fun refreshRateHz(): Float? {
        val now = SystemClock.elapsedRealtime()
        val shell = _displayHz.value?.takeIf {
            it > 0f && now - displayHzAtMs < DISPLAY_HZ_EXPIRE_MS
        }
        val ctx = context ?: return shell
        val hardware = hardwareMaxHz(now, ctx)
        // The panel can do more than it does at this very moment. An LTPO
        // screen holds 120 Hz while it is idle and reaches 144 Hz while a
        // finger is on it, and SurfaceFlinger reports the rate it is running
        // at now. The ceiling has to be the fastest the panel can do, or a
        // scroll that really runs at 144 is cut down to the idle rate.
        return maxOf(shell ?: 0f, hardware ?: 0f).takeIf { it > 0f }
    }

    /**
     * The ceiling used for a non-game reading.
     *
     * Scene's pill judges app frames against what the panel can present, not
     * against the slower mode it settled into while the screen was idle. The
     * fastest rate ever seen in the latency dump and the fastest supported mode
     * are both real hardware facts; a stale 120 dump must never cap a live 144.
     */
    private fun nonGameCeilingHz(): Float? {
        val now = SystemClock.elapsedRealtime()
        val shellNow = _displayHz.value?.takeIf {
            it > 0f && now - displayHzAtMs < DISPLAY_HZ_EXPIRE_MS
        }
        val hardware = context?.let { hardwareMaxHz(now, it) }
        return maxOf(shellNow ?: 0f, peakShellHz ?: 0f, hardware ?: 0f)
            .takeIf { it > 0f }
    }

    /**
     * The rate used to judge one reading. A game keeps the exact instantaneous
     * rate and every cap it had before; only ordinary apps get the panel ceiling.
     */
    private fun rateHzForReading(): Float? =
        if (measuringGame) refreshRateHz() else nonGameCeilingHz()

    /** Keep the fastest panel rate seen in a latency dump, without changing the live rate. */
    private fun rememberPeakHz(hz: Float) {
        val peak = peakShellHz
        if (peak == null || hz > peak) peakShellHz = hz
    }

    /** A latency dump fetched for an FPS reading can reveal a faster panel mode too. */
    private fun rememberPeakHzFromDump(dump: String) {
        refreshHzFromLatencyDump(dump)?.let { rememberPeakHz(it) }
    }

    /**
     * The fastest rate the display of the phone supports.
     *
     * This is the hardware, not the mode the window of this app happens to be
     * held at. It is read from the display manager, which answers without a
     * shell, and it is kept for a few seconds because it cannot change while
     * the app runs.
     */
    private fun hardwareMaxHz(nowMs: Long, ctx: Context): Float? {
        if (hardwareMaxHzAtMs != 0L && nowMs - hardwareMaxHzAtMs < HARDWARE_HZ_EXPIRE_MS) {
            return hardwareMaxHz
        }
        val rate = NativeCollectors(ctx.applicationContext).refreshRate().value
        if (rate != null && rate > 0f) {
            hardwareMaxHz = rate
            hardwareMaxHzAtMs = nowMs
        }
        return hardwareMaxHz
    }

    /** Refreshes the panel rate at most once every few seconds. */
    private suspend fun updateDisplayHzFromShell() {
        val now = SystemClock.elapsedRealtime()
        if (now - lastDisplayHzAttemptMs < DISPLAY_HZ_RETRY_MS) return
        lastDisplayHzAttemptMs = now
        val dump = hub.execOrNull(
            ShellCommands.surfaceLatencyDefault(),
            DISPLAY_HZ_TIMEOUT_MS
        )?.out.orEmpty()
        lastActiveLatencyDump = dump
        lastActiveLatencyAtMs = now
        val hz = refreshHzFromLatencyDump(dump)
        if (hz != null) {
            displayHzAtMs = now
            _displayHz.value = hz
            // Remember the fastest the panel ever reported. SurfaceFlinger drops
            // back to the idle rate between touch events; that must not become
            // the ceiling for the app frames measured in the meantime.
            rememberPeakHz(hz)
        }
    }

    /**
     * The primary provider: the presentation timestamps of one verified layer.
     *
     * Returns null when no layer of the app could be verified, so that the caller can try
     * the next provider. When a layer was verified but has not drawn enough frames yet,
     * the answer is a warming up state rather than a fallback reading.
     */
    private suspend fun sampleFromLatency(
        pkg: String,
        targetFps: Int,
        nowUptime: Long
    ): FpsState? {
        // The names are taken from the layer list here, not in the shell: a list
        // entry is a "RequestedLayerState{name parentId=..}" descriptor and
        // SurfaceFlinger compares the name it is asked for character for
        // character. Handing over the descriptor asked for a layer that does not
        // exist, and the answer was the refresh period alone.
        // The Scene-style probe caches the one layer that is really drawing.
        // Reuse it here too: a failed timestamp probe must not pay for a full
        // `--list` dump on every tick of a match.
        val cached = cachedLayerName?.takeIf { cachedLayerPackage == pkg && it.isNotBlank() }
        val list = if (cached == null) {
            hub.execOrNull(ShellCommands.surfaceList(), LIST_TIMEOUT_MS)?.out.orEmpty()
        } else ""
        val own = cached?.let(::listOf) ?: layerNamesFor(list, pkg)
        var dump = if (own.isEmpty()) "" else hub.execOrNull(
            ShellCommands.surfaceLatencyOfNames(own),
            LATENCY_TIMEOUT_MS
        )?.out.orEmpty()
        var samples = parseLayerLatencies(dump)

        // No layer of the app answered. A game can render into a surface that does
        // not carry its package name, so the newest layers are checked as well and
        // the one that drew last wins.
        // A cached layer that stops answering has to be replaced by a fresh list,
        // but only after two quiet polls - a lobby can recreate its SurfaceView.
        if (samples.isEmpty() && cached != null && ++cachedLayerIdleTicks >= 2) {
            clearLayerCache()
            pendingWarmUpReason = "Cached layer of $pkg stopped presenting"
            return null
        }
        var fallbackDump = ""
        if (samples.isEmpty() && cached == null) {
            val newest = layerNamesFor(list, "", ownLimit = 0, newestLimit = 12)
            if (newest.isNotEmpty()) {
                fallbackDump = hub.execOrNull(
                    ShellCommands.surfaceLatencyOfNames(newest),
                    LATENCY_TIMEOUT_MS
                )?.out.orEmpty()
                if (fallbackDump.isNotBlank()) {
                    samples = parseLayerLatencies(fallbackDump)
                }
            }
        }

        // The shell carries a limited amount of text. A game with many surfaces
        // fills it, and the dump then arrives cut in half - the layers that come
        // last, the ones that are drawing, are the ones that are missing. A cut
        // dump is thrown away and every layer is asked on its own instead.
        val cut = dump.contains("output truncated", ignoreCase = true) ||
            fallbackDump.contains("output truncated", ignoreCase = true)
        if (cut) {
            samples = emptyList()
            dump = "the shell cut this dump short, every layer was asked on its own"
            fallbackDump = ""
        }

        // Nothing answered. Every layer is asked on its own now: a game that owns
        // many surfaces can make one command for all of them too slow, and then
        // the whole dump is lost. One layer at a time gives each of them its own
        // time and keeps the ones that answer.
        if (samples.isEmpty() && SystemClock.elapsedRealtime() >= sweepNextAttemptAt) {
            val oneByOne = sampleLayersOneByOne(pkg, list)
            sweepNextAttemptAt = SystemClock.elapsedRealtime() + SWEEP_COOLDOWN_MS
            if (oneByOne.isNotEmpty()) {
                samples = oneByOne
                dump = "one layer at a time:\n" + oneByOne.joinToString("\n") { it.name }
            }
        }

        // A layer keeps its last frames in the ring buffer long after the app
        // stopped drawing. Those frames are history, not a measurement. Refuse
        // them before selection so a stale surface of another app can never be
        // called the foreground app's FPS. The age is worked out on whichever
        // clock the device stamped the frames with, so deep sleep cannot turn a
        // live frame into a "134117 ms old" reading.
        val nowElapsedNs = SystemClock.elapsedRealtimeNanos()
        val fresh = samples.mapNotNull { sample ->
            val newest = sample.presents.lastOrNull() ?: return@mapNotNull null
            val ageNs = presentationAgeNs(newest, nowUptime, nowElapsedNs) ?: return@mapNotNull null
            sample to ageNs
        }
        val freshSamples = fresh.map { it.first }
        val staleCount = samples.size - freshSamples.size
        if (freshSamples.isEmpty()) {
            if (cached != null && ++cachedLayerIdleTicks >= 2) clearLayerCache()
            val (idleAvailability, idleReason) = idleOrWarmingUp(pkg)
            pendingWarmUpAvailability = idleAvailability
            pendingWarmUpReason = if (idleAvailability == MetricAvailability.IDLE) {
                idleReason
            } else {
                "No layer of $pkg presented a frame recently"
            }
            val staleNote = if (staleCount > 0) "\n$staleCount layer(s) had only old frames" else ""
            _reports.value = retainReport(
                _reports.value,
                pkg,
                buildProbeReport(pkg, dump) + staleNote
            )
            return null
        }

        val report = buildProbeReport(pkg, dump) +
            if (fallbackDump.isBlank()) "" else {
                "\nfallback (newest layers):\n" + buildProbeReport(pkg, fallbackDump)
            } +
            if (staleCount > 0) "\nignored $staleCount layer(s) with old frames" else ""
        _reports.value = retainReport(_reports.value, pkg, report)
        // FrameScope's own overlay and the system bars present frames of their
        // own. They are never the game, so they are removed before any layer is
        // chosen - including the unnamed last resort.
        val usableSamples = freshSamples.filterNot { isNoiseLayer(it.name, ownPackage) }
        if (usableSamples.isEmpty()) {
            if (cached != null && ++cachedLayerIdleTicks >= 2) clearLayerCache()
            val (idleAvailability, idleReason) = idleOrWarmingUp(pkg)
            pendingWarmUpAvailability = idleAvailability
            pendingWarmUpReason = if (idleAvailability == MetricAvailability.IDLE) {
                idleReason
            } else {
                "No layer of $pkg presented a frame recently"
            }
            return null
        }

        // A game draws into a surface named after its engine, so the layer that
        // carries the package name is often missing. An unnamed layer is kept
        // only when its own timestamps prove it is drawing continuously. That
        // check is what rejects the idle 2.6 fps surface this device once named
        // as the game, without rejecting the real game surface.
        fun unnamedIsGame(sample: LayerSample): Boolean {
            if (packageEvidenceOf(sample.name, pkg) != PackageEvidence.NONE) return true
            if (sample.presents.size < MIN_UNATTRIBUTED_FRAMES) return false
            val deltas = sample.presents.zipWithNext { a, b -> b - a }.filter { it > 0L }
            val stats = computeFrameStats(deltas) ?: return false
            return stats.fps >= MIN_UNATTRIBUTED_FPS
        }
        val candidates = usableSamples.filter { unnamedIsGame(it) }
        if (candidates.isEmpty()) {
            pendingWarmUpReason = "No continuously drawing layer of $pkg was found"
            return null
        }

        // A game owns several surfaces. The one named after its activity is often
        // only a UI layer that presents at a fraction of the engine's rate; the
        // engine's own surface presents the frames the player sees. Of all the
        // layers that proved they are drawing, the fastest one is the game.
        val measured = candidates.mapNotNull { sample ->
            val deltas = sample.presents.zipWithNext { a, b -> b - a }.filter { it > 0L }
            val stats = computeFrameStats(deltas) ?: return@mapNotNull null
            Triple(sample, stats, packageEvidenceOf(sample.name, pkg))
        }.maxByOrNull { it.second.fps } ?: run {
            pendingWarmUpReason = "Waiting for ${pkg} to present frames"
            return null
        }
        val target = measured.first
        val ownStats = measured.second
        val attributed = measured.third != PackageEvidence.NONE
        val sampleAgeNs = fresh.first { it.first === target }.second
        targetReason = "fastest continuously drawing layer ${target.name} " +
            "(${if (attributed) "exact package match" else "attributed by continuous drawing"})"

        // Switching provider starts a new baseline: the counters of one provider say
        // nothing about the frames of another.
        if (activeSource != FpsSourceKind.SURFACE_FLAINGER_LATENCY) {
            latencyCounter.reset(target.name)
        }
        activeSource = FpsSourceKind.SURFACE_FLAINGER_LATENCY
        measuredLayer = target.name
        cachedLayerPackage = pkg
        cachedLayerName = target.name
        cachedLayerIdleTicks = 0

        val budgetNs = frameBudgetNs(targetFps)
        latencyCounter.frameBudgetNs = budgetNs

        val result = latencyCounter.onSample(target.name, target.presents, nowUptime)

        // The timestamps themselves are the frames, so they are the reading. A
        // rolling counter that only sees a few new frames per dump underreports
        // a game running at 90-120 as 24, which is what the overlay showed.
        val rawFps = ownStats.fps
        // An idle UI surface presents a handful of frames a second. Calling
        // that the game produced 4 fps was wrong; it is not a frame rate of
        // the game and is refused instead of replacing a real reading.
        if (rawFps < MIN_GAME_FPS || !isPlausibleFps(rawFps)) {
            pendingWarmUpReason = "Waiting for ${target.name} to present frames"
            return null
        }
        // The presentation timestamps are exact, but this path used to bypass the
        // cap and let the overlay show 133 on a 120 Hz screen.
        val fps = settleReading(rawFps, rateHzForReading())

        publish(
            fps = fps,
            frameTimeMs = if (fps == rawFps) ownStats.frameTimeMs else 1000f / fps,
            source = "SurfaceFlinger latency",
            kind = FpsSourceKind.SURFACE_FLAINGER_LATENCY,
            layer = target.name,
            totalFrames = latencyCounter.totalUniqueFrames,
            jankFrames = latencyCounter.totalJankFrames,
            sampleAgeMs = sampleAgeNs / 1_000_000L,
            windowMs = result.windowMs,
            low1PercentFps = latencyCounter.low1PercentFps(),
            low5PercentFps = latencyCounter.low5PercentFps(),
            appPackage = pkg,
            nowUptime = nowUptime
        )
        return _state.value
    }

    /** One valid present-timestamp reading of a layer. */
    private data class SceneLatencyReading(
        val layer: String,
        val fps: Float,
        val ageMs: Long,
        val frames: Int,
        val windowMs: Long,
        val presents: List<Long>
    )

    /**
     * FPS from the hardware present timestamps - the method Scene FPS Meter uses.
     *
     * `dumpsys SurfaceFlinger --latency <layer>` answers with the last presents of
     * one layer. The frame rate is the number of frames over the span of their
     * timestamps, so neither a slow shell call nor the sampling interval can move
     * it. Pending and sentinel timestamps are dropped by the parser. TimeStats
     * counters are only a fallback for builds that keep no present timestamps.
     *
     * Only layers whose name carries the game's package are read here. The old
     * unnamed "active layer" probe answered for Qstats' own overlay while it was
     * dragged, so its 144 Hz frames were published as the game's FPS. A layer that
     * cannot be attributed is never used for a game.
     */
    private suspend fun sampleFromSceneLatency(
        pkg: String,
        nowUptime: Long
    ): FpsState? {
        val nowUptimeNs = monotonicNowNs()
        val nowElapsedNs = SystemClock.elapsedRealtimeNanos()
        val readings = mutableListOf<SceneLatencyReading>()

        fun consider(layer: String, dump: String) {
            if (dump.isBlank()) return
            rememberPeakHzFromDump(dump)
            if (isNoiseLayer(layer, ownPackage)) return
            val sample = parseLayerLatencies("@@@$layer\n$dump").firstOrNull() ?: return
            val presents = sample.presents.filter { it > 0L && it < Long.MAX_VALUE }
            if (presents.size < MIN_EXACT_FRAMES) return
            val spanNs = presents.last() - presents.first()
            if (spanNs <= 0L) return
            // The age is only for the report. Some builds stamp presents on a
            // clock this process cannot match; throwing the span away then made
            // a live game read "--". Freshness is checked below by looking for
            // NEW timestamps since the last poll, which needs no shared clock.
            val ageNs = presentationAgeNs(presents.last(), nowUptimeNs, nowElapsedNs)
            val ageMs = ageNs?.let { it / 1_000_000L } ?: 0L
            val fps = (presents.size - 1) * 1_000_000_000f / spanNs
            // An idle surface presents a handful of frames a second. Calling
            // that the game's FPS would be the wrong number again.
            if (fps < MIN_GAME_FPS || !isPlausibleFps(fps)) return
            readings += SceneLatencyReading(
                layer = layer,
                fps = fps,
                ageMs = ageMs,
                frames = presents.size,
                windowMs = spanNs / 1_000_000L,
                presents = presents
            )
        }

        // A game usually names its buffer after its package. Asking those layers
        // by name is what keeps the overlay, the system bars and another app from
        // being published as the game's frame rate. The third argument is zero on
        // purpose: a "newest layer" fallback would pick the pill while it is
        // dragged over the game.
        //
        // The full `--list` dump is expensive under load. Once this app's layer
        // is known, ask it directly and only sweep again when that layer stops
        // presenting for two polls - a lobby can recreate its SurfaceView.
        val cached = cachedLayerName?.takeIf { it.isNotBlank() && cachedLayerPackage == pkg }
        val names = if (cached != null) {
            listOf(cached)
        } else {
            val list = hub.execOrNull(ShellCommands.surfaceList(), LIST_TIMEOUT_MS)?.out.orEmpty()
            layerNamesFor(list, pkg, ownLimit = 8, newestLimit = 0)
        }
        if (names.isEmpty()) {
            if (cached != null && ++cachedLayerIdleTicks >= 2) clearLayerCache()
            return null
        }
        for (name in names) {
            val dump = hub.execOrNull(
                ShellCommands.surfaceLatencyOfLayer(name), EXACT_LATENCY_TIMEOUT_MS
            )?.out.orEmpty()
            consider(name, dump)
        }
        if (readings.isEmpty() && cached != null && ++cachedLayerIdleTicks >= 2) {
            clearLayerCache()
        }

        // Prefer a layer that names the game, then the fastest one that proved
        // it is drawing. A game owns several surfaces and only the engine's own
        // buffer presents the frames the player sees.
        val best = readings.maxWithOrNull(
            compareBy<SceneLatencyReading> { it.layer.contains(pkg, ignoreCase = true) }
                .thenBy { it.fps }
        ) ?: return null

        // Only the frames that arrived since the last poll are new. The dump is a
        // ring of recent presents, so counting the whole window every time would
        // make a session report several times the frames the game really drew.
        val key = "$pkg|${best.layer}"
        if (sceneLayerKey != key) {
            sceneLayerKey = key
            sceneTotalFrames = 0L
            sceneJankFrames = 0L
            sceneLastTimestampNs = 0L
            sceneLastFreshAtMs = 0L
        }
        val newPresents = if (sceneLastTimestampNs > 0L) {
            best.presents.filter { it > sceneLastTimestampNs }
        } else best.presents
        // Scene drops a reading when the surface stops producing NEW frames.
        // This works even when the device's present timestamps use a clock this
        // process cannot compare: the ring buffer stops changing, so the FPS is
        // refused instead of being held forever.
        val nowElapsedMs = SystemClock.elapsedRealtime()
        if (newPresents.isEmpty()) {
            // Two idle polls mean this surface was recreated. The next poll pays
            // for one `--list` sweep and caches the layer that replaced it.
            if (++cachedLayerIdleTicks >= 2) clearLayerCache()
            if (sceneLastFreshAtMs == 0L ||
                nowElapsedMs - sceneLastFreshAtMs > SCENE_STALE_MS
            ) return null
        } else {
            sceneLastFreshAtMs = nowElapsedMs
            cachedLayerPackage = pkg
            cachedLayerName = best.layer
            cachedLayerIdleTicks = 0
        }
        val newDeltas = newPresents.zipWithNext { a, b -> b - a }
        sceneTotalFrames += newPresents.size
        sceneJankFrames += computeFrameStats(newDeltas)?.jank?.toLong() ?: 0L
        if (newPresents.isNotEmpty()) sceneLastTimestampNs = newPresents.last()

        // A few compositor frames on top make 90 read as 93 and 120 as 129.
        // Settle a small overshoot onto the cap, never push a low reading up.
        val settled = settleReading(best.fps, rateHzForReading())
        activeSource = FpsSourceKind.SURFACE_FLAINGER_LATENCY
        measuredLayer = best.layer
        pendingWarmUpReason = null
        publish(
            fps = settled,
            frameTimeMs = 1_000f / settled,
            source = "SurfaceFlinger frame times",
            kind = FpsSourceKind.SURFACE_FLAINGER_LATENCY,
            layer = best.layer,
            totalFrames = sceneTotalFrames,
            jankFrames = sceneJankFrames,
            sampleAgeMs = best.ageMs,
            windowMs = best.windowMs,
            low1PercentFps = lowPercentFps(best.presents.zipWithNext { a, b -> b - a }, 1),
            low5PercentFps = lowPercentFps(best.presents.zipWithNext { a, b -> b - a }, 5),
            appPackage = pkg,
            nowUptime = nowUptime
        )
        return _state.value
    }

    /**
     * The app's own graphics pipeline.
     *
     * This describes the frames the app's UI thread produced. For an app that draws its
     * interface in the normal way that is the app's frame rate; for a game that renders
     * through its own engine it is not the game's frame rate. The source is named so the
     * user can tell the two apart.
     */
    private suspend fun sampleFromGfxInfo(
        pkg: String,
        targetFps: Int,
        nowUptime: Long
    ): FpsState? {
        val now = SystemClock.elapsedRealtimeNanos()
        if (now < gfxNextAttemptAt) return null

        val out = hub.execOrNull(ShellCommands.gfxInfo(pkg), 2_000)?.out.orEmpty()
        val timestamps = Parsers.parseGfxFrameStats(out)
        if (timestamps.size < 4) {
            gfxNextAttemptAt = now + backoffNanos(++gfxFailures)
            return null
        }
        // gfxinfo also keeps a short history. A frame that is no longer recent
        // is a paused app, not a live frame rate, and must not publish an old age.
        val ageNs = presentationAgeNs(timestamps.last(), nowUptime, now) ?: run {
            gfxNextAttemptAt = now + backoffNanos(++gfxFailures)
            return null
        }

        gfxFailures = 0
        gfxNextAttemptAt = 0L

        if (activeSource != FpsSourceKind.GFXINFO) {
            gfxCounter.reset(pkg)
        }
        activeSource = FpsSourceKind.GFXINFO
        measuredLayer = pkg
        gfxCounter.frameBudgetNs = frameBudgetNs(targetFps)

        val result = gfxCounter.onSample(pkg, timestamps, nowUptime)
        // The frames of the last 550 ms. On a 144 Hz panel that is about 79
        // frames, well inside the history the system keeps, so a scroll that
        // runs at the rate of the panel reaches it - the frames are counted
        // over their own window instead of over the one of the counter.
        val windowFps = gfxWindowFps(timestamps, nowUptime, now)
        val rawFps = windowFps ?: result.recentFps
        // A number that no screen can show is a timestamp that was read wrong,
        // not a frame rate. The 144 Hz panel cannot present 298 frames, and
        // that is what the interface showed before this check.
        if (rawFps != null && rawFps > 0f && !isPlausibleFps(rawFps)) return null
        if (rawFps == null || rawFps <= 0f) {
            val (availability, reason) = idleOrWarmingUp(pkg)
            return publishUnavailable(
                source = "gfxinfo",
                kind = FpsSourceKind.GFXINFO,
                reason = reason,
                availability = availability,
                nowUptime = nowUptime
            )
        }
        // This path also used to publish the raw reading, so the overlay could
        // show more than the screen refreshes even after the other paths were fixed.
        val fps = settleReading(rawFps, rateHzForReading())

        publish(
            fps = fps,
            frameTimeMs = if (fps == rawFps) (result.frameTimeMs ?: (1000f / fps)) else 1000f / fps,
            source = "gfxinfo (app UI thread)",
            kind = FpsSourceKind.GFXINFO,
            layer = pkg,
            totalFrames = gfxCounter.totalUniqueFrames,
            jankFrames = gfxCounter.totalJankFrames,
            sampleAgeMs = ageNs / 1_000_000L,
            windowMs = result.windowMs,
            low1PercentFps = gfxCounter.low1PercentFps(),
            low5PercentFps = gfxCounter.low5PercentFps(),
            appPackage = pkg,
            nowUptime = nowUptime
        )
        return _state.value
    }

    /** Starts the per-layer counters again because the app in front changed. */
    private fun onTargetChanged() {
        latencyCounter.reset()
        gfxCounter.reset()
        resetSceneCounters()
        // A cap belongs to the app that was measured. A different app must not
        // inherit the old one's 90 or 120 reading.
        capTracker.reset()
        // The counters are cumulative per layer, so a new app starts a new
        // baseline instead of being credited with the previous app's frames.
        counters.reset()
        activeSource = FpsSourceKind.NONE
        measuredLayer = null
        history.clear()
        sweepNextAttemptAt = 0L
        idleSweepNextAt = 0L
        // The last real reading belongs to the app that made it. A new app has
        // never been measured, so it is warming up and not idle.
        lastReadingPackage = null
        lastReadingAtMs = 0L
        pendingWarmUpAvailability = MetricAvailability.WARMING_UP
        // The published FPS is deliberately left untouched. The device-wide
        // counter is continuous and replaces it within one poll; blanking here
        // made the pill show "--" on every approximate foreground flip.
    }

    /** Publishes a measurement. */
    private fun publish(
        fps: Float,
        frameTimeMs: Float,
        source: String,
        kind: FpsSourceKind,
        layer: String?,
        totalFrames: Long,
        jankFrames: Long,
        sampleAgeMs: Long,
        windowMs: Long,
        low1PercentFps: Float? = null,
        low5PercentFps: Float? = null,
        appPackage: String? = null,
        nowUptime: Long
    ) {
        // A number this old is not a live reading at all: it cannot be held, even
        // for the same app. Publishing it as AVAILABLE is what produced
        // "Stable 120 FPS" with a 2277 ms old sample.
        if (sampleAgeMs > FPS_SAMPLE_STALE_MS || fps <= 0f) {
            publishUnavailable(
                source = source,
                kind = kind,
                reason = "The last frame sample is too old to show",
                availability = MetricAvailability.STALE,
                nowUptime = nowUptime,
                appPackage = appPackage
            )
            return
        }

        history.addLast(fps)
        while (history.size > HISTORY_SIZE) history.removeFirst()
        debugFrameLog.addLast(SystemClock.uptimeMillis() to fps)
        while (debugFrameLog.size > 5) debugFrameLog.removeFirst()

        // The cap is confirmed from several real readings, so a single slow poll
        // cannot turn 120 into a "cap" of 60. Thermal level only labels the change.
        val cap = capTracker.update(fps, SystemClock.elapsedRealtime(), currentThermalStatus)

        // The last five readings are also written to a file so they survive
        // the game closing: the user opens FrameScope, runs the raw probe,
        // and reads the file or the probe text to compare the poll that said
        // 0 or 144 with the polls that said real FPS.
        runCatching {
            val text = debugFrameLogText()
            if (text.isNotBlank()) context?.filesDir?.resolve("fps_debug.txt")?.writeText(text)
        }

        val reading = FpsState(
            fps = fps,
            frameTimeMs = frameTimeMs,
            history = history.toList(),
            totalFrames = totalFrames.toInt(),
            jankFrames = jankFrames.toInt(),
            source = source,
            surface = layer,
            valid = true,
            reason = null,
            availability = MetricAvailability.AVAILABLE,
            measuredAtElapsedNanos = SystemClock.elapsedRealtimeNanos(),
            sampleAgeMs = sampleAgeMs,
            measurementWindowMs = windowMs,
            sourceKind = kind,
            low1PercentFps = low1PercentFps,
            low5PercentFps = low5PercentFps,
            appPackage = appPackage,
            detectedCapFps = cap?.fps,
            capCause = cap?.cause
        )
        _state.value = reading
        // From here on a failed poll may hold this reading, but only for the app
        // that produced it and only until the shared freshness window runs out.
        readingHold.publish(reading, appPackage ?: detectedForegroundApp, SystemClock.elapsedRealtime())
        lastReadingPackage = reading.appPackage ?: detectedForegroundApp
        lastReadingAtMs = SystemClock.uptimeMillis()
    }

    /**
     * The state of an app that has nothing to draw right now.
     *
     * An app that was measured a moment ago and now presents no frames is
     * idle, and its frame rate is a real zero. An app that was never measured
     * is still warming up: the reading is about to arrive.
     */
    private fun idleOrWarmingUp(pkg: String): Pair<MetricAvailability, String> =
        if (fpsIdleState(lastReadingPackage == pkg) == MetricAvailability.IDLE) {
            MetricAvailability.IDLE to "The app is not drawing any frames right now"
        } else {
            MetricAvailability.WARMING_UP to "Waiting for $pkg to report frames"
        }

    /**
     * Builds a "no new reading" state.
     *
     * A state that cannot report frames is cleared in the same tick: no old FPS,
     * no old frame time and no old cap. The moment `No signal` or a stale sample
     * reaches the engine, the dashboard and the pill both show their idle value.
     */
    private fun rememberLastReading(
        source: String,
        kind: FpsSourceKind,
        reason: String,
        availability: MetricAvailability
    ): FpsState = clearedFpsState(
        previous = _state.value,
        source = source,
        kind = kind,
        reason = reason,
        availability = availability,
        nowElapsedNanos = SystemClock.elapsedRealtimeNanos()
    )

    /** Publishes the absence of a measurement, and why. */
    private fun publishUnavailable(
        source: String,
        kind: FpsSourceKind,
        reason: String,
        availability: MetricAvailability,
        nowUptime: Long,
        appPackage: String? = null
    ): FpsState {
        val target = appPackage ?: foregroundApp
        // Qstats on screen is standby; the game behind it is not being watched.
        if (detectedForegroundApp == ownPackage) clearHeldReading()
        val carried = readingHold.onFailedPoll(
            pkg = target,
            nowMs = SystemClock.elapsedRealtime(),
            nowNanos = SystemClock.elapsedRealtimeNanos()
        )
        if (carried != null) {
            _state.value = carried
            return carried
        }

        clearHeldReading()
        val state = rememberLastReading(source, kind, reason, availability)
        _state.value = state
        return state
    }

    /**
     * The frame budget a frame has to meet to count as smooth.
     *
     * Derived from the refresh rate the user is aiming for, so a 120 Hz panel is judged
     * against 8.3 ms and not against 16.6 ms.
     */
    private fun frameBudgetNs(targetFps: Int): Long {
        val fps = targetFps.takeIf { it > 0 } ?: 60
        return 1_000_000_000L / fps
    }

    /**
     * How long to wait before the next attempt of a provider that keeps failing.
     *
     * The wait grows with every failure and is capped, so a provider that cannot work
     * on this device stops costing a shell round trip on every poll.
     */
    private fun backoffNanos(failures: Int): Long {
        val step = failures.coerceIn(1, 6)
        return BASE_BACKOFF_NS * (1L shl (step - 1))
    }

    companion object {
        private const val HISTORY_SIZE = 60
        private const val BASE_BACKOFF_NS = 2_000_000_000L
        private const val DEFAULT_FRAME_BUDGET_NS = 16_666_666L

        /** How often the small latency dump is asked for the panel period. */
        private const val DISPLAY_HZ_RETRY_MS = 3_000L

        /** How long a shell answer stays fresh. */
        private const val DISPLAY_HZ_EXPIRE_MS = 15_000L

        private const val DISPLAY_HZ_TIMEOUT_MS = 2_000L

        /**
         * The app whose FPS may be published.
         *
         * Qstats' own window is never a measurement target. When the pill takes
         * input focus during a drag, the last real game is kept instead: the
         * overlay's own 144 Hz frames are not game frames.
         */
        internal fun targetForMeasurement(
            detected: String?,
            ownPackage: String,
            remembered: String?,
            rememberedFresh: Boolean
        ): String? = when {
            detected.isNullOrBlank() -> if (rememberedFresh) remembered else null
            detected == ownPackage -> if (rememberedFresh) remembered else null
            else -> detected
        }

        /** Generic game-surface names; no game or package is written into the code. */
        internal fun isGameLayerName(layer: String): Boolean {
            val name = layer.lowercase()
            return (name.contains("surfaceview[") && name.contains("/")) ||
                name.contains("gameactivity") ||
                name.contains("unityplayeractivity") ||
                name.contains("glsurfaceview") ||
                name.contains("ue4")
        }

        /**
         * How long a known app in front is trusted.
         *
         * The privileged lookup is a `dumpsys window`, which costs more than the
         * measurement it enables. An app switch is visible within this window,
         * and the frame counters are attributed per layer anyway.
         */
        private const val FOREGROUND_TTL_MS = 1_000L

        /** How long the layer sweep may run in total. */
        private const val SWEEP_BUDGET_MS = 3_000L

        /**
         * How long the layer list may take.
         *
         * The list is what the names come from: `--latency` only answers to the
         * exact layer name, and a list entry is a descriptor around it.
         */
        private const val LIST_TIMEOUT_MS = 3_000L

        /**
         * How long the exact timestamps of one known layer may take.
         *
         * That is one small dump, not a sweep, so it has to be quick: it runs
         * on every poll, after the counters have already named the layer.
         */
        private const val EXACT_LATENCY_TIMEOUT_MS = 1_200L

        /**
         * The active-layer dump is one small command and is tried before every
         * other source, so it must answer quickly enough to fill the pill at once.
         */
        private const val ACTIVE_LATENCY_TIMEOUT_MS = 1_200L

        /**
         * How long the display refresh dump may be reused as the first FPS reading.
         * One poll is far shorter than this, so the pill never waits for a second
         * shell command; the timestamp freshness check still rejects old frames.
         */
        private const val ACTIVE_LATENCY_CACHE_MS = 1_000L

        /** Fewer frames than this say nothing about a frame rate. */
        private const val MIN_EXACT_FRAMES = 8

        /** The first `totalFrames` of the dump is the device-wide counter. */
        private val GLOBAL_FRAMES_RE = Regex("""totalFrames\s*=\s*(\d+)""")

        /** A game that is drawing does not present four frames a second. */
        private const val MIN_GAME_FPS = 20f

        /** How long the device-wide counter may take to answer. */
        private const val GLOBAL_COUNTER_TIMEOUT_MS = 3_000L

        /**
         * How long a game's own layer sources get before the honest device-wide
         * fallback is used. The rest of the sample budget is left for that
         * fallback, so a slow layer dump can no longer blank the overlay.
         */
        private const val OWN_LAYER_BUDGET_MS = 1_800L

        /** How long a game-surface check may take, and how long it is trusted. */
        private const val GAME_CHECK_TIMEOUT_MS = 3_000L
        private const val GAME_CHECK_TTL_MS = 10_000L

        /** The counter difference is taken over about one second, not one poll. */
        private const val GLOBAL_COUNTER_WINDOW_MS = 1_000L

        /** A baseline older than this is history, not a live frame window. */
        private const val GLOBAL_COUNTER_STALE_MS = 2_000L

        /** A window shorter than this makes a counter difference meaningless. */
        private const val MIN_COUNTER_WINDOW_MS = 500L

        /**
         * An unnamed layer has to prove it is drawing before it can be called
         * the game. A short burst or an idle surface is not a frame rate.
         */
        private const val MIN_UNATTRIBUTED_FRAMES = 8
        private const val MIN_UNATTRIBUTED_FPS = 24f

        /**
         * How long the own layer of the game keeps the device-wide fallback
         * switched off.
         */
        private const val OWN_LAYER_TRUST_MS = 10_000L

        /**
         * How long the game that was just in front stays the measurement target
         * when FrameScope's own window or the launcher takes the focus.
         */
        private const val REMEMBERED_TARGET_MS = 600_000L

        /**
         * How old the newest frame of a layer may be to still be its meter.
         *
         * This matches the overlay's own stale window. A layer that stopped
         * drawing before that is history, not the surface the user is looking
         * at; its last frames are refused instead of being shown with an age.
         */
        private const val FRAME_MAX_AGE_NS = FPS_SAMPLE_STALE_MS * 1_000_000L

        /**
         * How long a layer reading stays live when its ring buffer stops
         * changing. Scene drops stale frames the same way; checking for NEW
         * timestamps also works on builds whose clocks cannot be compared.
         */
        private const val SCENE_STALE_MS = 1_000L

        /**
         * How long the latency dump of a package's layers may take.
         *
         * It used to be nine seconds, which was longer than the whole sample
         * was allowed to take - the sample was cancelled before it arrived.
         * The counters answer first now, so this only matters for a phone where
         * the counters are missing.
         */
        private const val LATENCY_TIMEOUT_MS = 4_000L

        /** How long the app waits before it sweeps the layers again. */
        private const val SWEEP_COOLDOWN_MS = 4_000L

        /**
         * How often a screen with no frames is re-checked layer by layer.
         *
         * The check asks every layer of the app in one round trip, so it is not
         * free; two or three times a second would be wasted on a screen that is
         * genuinely standing still.
         */
        private const val IDLE_SWEEP_COOLDOWN_MS = 3_000L

        /** How long the fastest rate of the display is kept. */
        private const val HARDWARE_HZ_EXPIRE_MS = 30_000L
    }
}

/** One confirmed rate the game is presenting at, and why it is labelled that way. */
private data class CapReading(val fps: Int, val cause: String)

/**
 * Finds the rate the game is really capped at from the frames it presents.
 *
 * The user's target and the panel's refresh rate are only ceilings; a hot phone can
 * present 90 on a 120 Hz screen, and the player can change the in-game setting from
 * 90 back to 120. Only a stretch of similar readings becomes a cap, so one slow poll
 * is never mistaken for a change. A new, different stretch is confirmed within a few
 * polls, which is what lets an upward change be caught instead of staying on 90.
 */
private class GameCapTracker {
    private val recent = ArrayDeque<Pair<Long, Float>>()
    private var cap: Int? = null
    private var cause: String? = null
    private var pending: Int? = null
    private var pendingCount = 0
    private var highest: Int? = null

    fun reset() {
        recent.clear()
        cap = null
        cause = null
        pending = null
        pendingCount = 0
        highest = null
    }

    fun update(
        fps: Float,
        nowMs: Long,
        thermalStatus: Int?
    ): CapReading? {
        val reading = fps.finiteOrNull()?.takeIf { it > 0f } ?: return current()
        recent.addLast(nowMs to reading)
        while (recent.size > 14 || (recent.size > 1 && nowMs - recent.first().first > 5_000L)) {
            recent.removeFirst()
        }

        // A long window is right for a noisy average, but it makes a genuine
        // change wait for the median to turn. A tight run of new readings is a
        // stronger signal: three polls lock a new higher rate, two lock a drop
        // while the phone is in thermal mitigation. This is what catches the
        // player changing 90 back to 120 in-game instead of staying on 90.
        val previous = cap
        if (previous != null && recent.size >= 3) {
            val tail = recent.map { it.second }.takeLast(3)
            val spread = tail.max() - tail.min()
            val shifted = if (thermalStatus != null && thermalStatus!! > 0) {
                tail.all { it < previous * 0.88f }
            } else {
                tail.all { it > previous * 1.12f }
            }
            val enough = if (thermalStatus != null && thermalStatus!! > 0) 2 else 3
            val tailMedian = tail.sorted()[1]
            if (shifted && spread <= tailMedian * 0.12f && recent.size >= enough) {
                val fast = snap(tailMedian)
                val wentDown = fast < previous
                if (fast != previous) {
                    cap = fast
                    cause = if (wentDown && (thermalStatus ?: 0) > 0) "heat" else "measured"
                    if (highest == null || fast > highest!!) highest = fast
                    pending = null
                    pendingCount = 0
                    return current()
                }
            }
        }

        if (recent.size < 4) return current()

        val sorted = recent.map { it.second }.sorted()
        val median = sorted[sorted.size / 2]
        // A cap is a plateau. Wildly different rates in the same window are a
        // scene change or stutter, not proof of a new cap.
        val steady = sorted.count { kotlin.math.abs(it - median) <= median * 0.12f }
        if (steady < (sorted.size + 1) / 2) return current()

        val candidate = snap(median)
        if (current() == null) {
            // The first reading has nothing to compare against. Even on a warm
            // phone it is only the rate we saw, not proof of a heat downshift.
            cap = candidate
            cause = "measured"
            highest = candidate
            return current()
        }
        if (candidate == cap) {
            // A heat label is only true while mitigation is active. Once it clears,
            // the same plateau is just the rate the game is presenting at now.
            if (cause == "heat" && (thermalStatus ?: 0) == 0) cause = "measured"
            pending = null
            pendingCount = 0
            return current()
        }

        if (pending != candidate) {
            pending = candidate
            pendingCount = 1
        } else {
            pendingCount++
        }
        val currentCap = previous ?: return current()
        val droppingInHeat = candidate < currentCap && (thermalStatus ?: 0) > 0
        val needed = if (droppingInHeat) 2 else 3
        if (pendingCount < needed) return current()

        cap = candidate
        cause = if (droppingInHeat || ((thermalStatus ?: 0) > 0 && highest != null && candidate < highest!!)) {
            "heat"
        } else {
            "measured"
        }
        if (highest == null || candidate > highest!!) highest = candidate
        pending = null
        pendingCount = 0
        return current()
    }

    /** Snaps to a real game rate when the reading is close to one; else the median itself. */
    private fun snap(median: Float): Int {
        // Only rates a game can actually be set to. The panel's refresh rate is a
        // ceiling for measurement, never a frame rate we claim the game produced:
        // a 150 Hz SurfaceFlinger bucket is a 144 Hz screen, not a 150 fps game.
        val candidates = listOf(30, 45, 60, 72, 80, 90, 100, 120, 144, 165)
        val near = candidates.minByOrNull { kotlin.math.abs(it - median) }
        if (near != null && kotlin.math.abs(near - median) <= maxOf(4f, median * 0.06f)) return near
        return kotlin.math.round(median).toInt().coerceAtLeast(1)
    }

    private fun current(): CapReading? = cap?.let { CapReading(it, cause ?: "measured") }
}

/**
 * The age of a frame reading on the monotonic clock.
 *
 * The reading is stamped with this clock, so its age never jumps when wall time
 * changes. The pill and the dashboard use it to decide whether a number is
 * still live; a wall clock produced the old "134117 ms old" line.
 */
internal fun keptReadingAgeMs(nowElapsedNs: Long, measuredAtElapsedNs: Long): Long =
    ((nowElapsedNs - measuredAtElapsedNs) / 1_000_000L).coerceAtLeast(0L)

/**
 * The rate of the frames that were completed in the last 550 ms.
 *
 * The frames are counted over their own window. A 144 Hz panel presents
 * about 79 frames in that time, so the answer is the rate of the panel while
 * a finger is on the glass and not the rate of the idle screen.
 *
 * The frames are stamped on whichever clock the system used, so both clocks
 * are offered and the one that holds the more frames of the window wins.
 */
internal fun gfxWindowFps(
    timestamps: List<Long>,
    nowUptimeNs: Long,
    nowElapsedNs: Long,
    windowNs: Long = 550_000_000L
): Float? {
    if (timestamps.size < 2) return null
    val uptimeFrames = timestamps.filter { nowUptimeNs - it in 0L..windowNs }
    val elapsedFrames = timestamps.filter { nowElapsedNs - it in 0L..windowNs }
    val frames = if (uptimeFrames.size >= elapsedFrames.size) uptimeFrames else elapsedFrames
    if (frames.size < 2) return null
    // The order of the frames is not the order of the dump: the window is
    // counted over the oldest and the newest of them, whatever order they
    // were written in.
    val span = frames.max() - frames.min()
    if (span <= 0L) return null
    return (frames.size - 1) * 1_000_000_000f / span
}
