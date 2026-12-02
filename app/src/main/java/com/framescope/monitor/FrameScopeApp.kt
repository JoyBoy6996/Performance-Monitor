package com.framescope.monitor

import android.app.Application
import android.content.Context
import com.framescope.monitor.core.AppSettings
import com.framescope.monitor.core.CrashLog
import com.framescope.monitor.adb.DaemonBootstrap
import com.framescope.monitor.daemon.DaemonMetricsClient
import com.framescope.monitor.metrics.MetricsEngine
import com.framescope.monitor.metrics.SessionStore
import com.framescope.monitor.overlay.OverlayController
import com.framescope.monitor.shell.ShellHub
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

/** Application entry point and dependency container. */
class FrameScopeApp : Application() {

    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        // Installed first: a crash before this point would be lost.
        CrashLog.install(this)
        // A failure here must not leave a black screen without a trace.
        runCatching {
            container = AppContainer(this)
            container.engine.androidContext = applicationContext
            container.engine.start()
        }.onFailure { CrashLog.write(this, it) }
        // The Shizuku connection check runs in the background and a
        // failure there must never take the interface down with it.
        val app = runCatching { container }.getOrNull() ?: return
        app.scope.launch(Dispatchers.IO) {
            runCatching {
                com.framescope.monitor.core.ProtectedApps.scanInstalled(applicationContext)
                app.hub.refresh()
            }
        }
    }

    override fun onTerminate() {
        if (::container.isInitialized) container.cleanup()
        super.onTerminate()
    }
}

class AppContainer(context: Context) {
    // A failure in any background check is written to the crash log and shown
    // in diagnostics. It must never take the interface down with it.
    private val crashHandler = CoroutineExceptionHandler { _, error ->
        CrashLog.write(context.applicationContext, error)
    }
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + crashHandler)
    val settings = AppSettings(context)
    val hub = ShellHub(context.applicationContext)
    val store = SessionStore(context)
    val daemon = DaemonBootstrap(context.applicationContext, settings)
    val daemonClient = DaemonMetricsClient()
    val engine = MetricsEngine(hub, settings, store, daemonClient, context.applicationContext)
    // The overlay and the measurement are one thing to the user. Turning the
    // overlay on starts the measurement with it, so the pill has a number the
    // moment it appears; turning it off stops the measurement with it, so the
    // phone is not asked for frame counters that nobody is looking at.
    //
    // A recording that is running is left alone: it keeps its own state and
    // it is not closed behind the user's back.
    val overlay = OverlayController(
        context = context.applicationContext,
        onEnabled = { engine.startMeasurement() },
        onDisabled = {
            if (!engine.recording.value) engine.stopMeasurement()
        }
    )

    init {
        // A saved token means the daemon was launched before. Reconnect on its
        // own after a reboot; with no token the Basic path is left untouched.
        // A replacement daemon gets a new token, so the client has to be rebuilt
        // or it would keep offering the old one in a reconnect loop.
        scope.launch {
            var connectedKey: Pair<Int, String>? = null
            settings.daemonToken.flow.collect { token ->
                val port = settings.daemonPort.value
                val key = if (token.length >= 32 && port in 1024..65535) {
                    port to token
                } else null
                if (key == connectedKey) return@collect
                kotlinx.coroutines.withContext(Dispatchers.IO) {
                    daemonClient.stop()
                    if (key != null) daemonClient.start(port, token)
                }
                connectedKey = key
            }
        }

        // The overlay follows the master switch: with the measurement off
        // nothing is drawn, and it comes back when the measurement is resumed.
        var resumeOverlay = false
        scope.launch {
            settings.measurementEnabled.flow.collect { enabled ->
                if (!enabled) {
                    if (overlay.running.value) {
                        resumeOverlay = true
                        overlay.stop()
                    }
                } else if (resumeOverlay) {
                    resumeOverlay = false
                    overlay.start()
                }
            }
        }
    }

    fun cleanup() {
        engine.stop()
        daemonClient.stop()
        hub.cleanup()
        scope.cancel()
    }
}
