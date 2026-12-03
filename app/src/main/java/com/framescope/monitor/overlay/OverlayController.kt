package com.framescope.monitor.overlay

import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Starts and stops the floating overlay service.
 *
 * @param onEnabled called whenever the overlay is turned on. The measurement
 * starts with it: a pill that appears with "-- FPS" on it is not a reading.
 * @param onDisabled called whenever the overlay is turned off. The measurement
 * goes with it: with the overlay gone there is nothing to show the frame rate
 * on, and a sampler that keeps asking the compositor for counters is work the
 * phone does for nothing.
 */
class OverlayController(
    private val context: Context,
    private val onEnabled: () -> Unit = {},
    private val onDisabled: () -> Unit = {},
    private val canDrawOverlays: () -> Boolean = { Settings.canDrawOverlays(context) },
    private val startService: () -> Unit = {
        ContextCompat.startForegroundService(context, Intent(context, OverlayService::class.java))
    },
    private val stopService: () -> Unit = {
        context.stopService(Intent(context, OverlayService::class.java))
        Unit
    }
) {

    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running.asStateFlow()

    /** True when the last start was refused because the overlay permission is gone. */
    private val _permissionRequired = MutableStateFlow(false)
    val permissionRequired: StateFlow<Boolean> = _permissionRequired.asStateFlow()

    fun start() {
        // Starting an overlay that is already there would start the service a
        // second time and the measurement with it.
        if (_running.value) return
        // A service without the permission only shows a notification. Without
        // this check the measurement would run while there is no pill at all.
        if (!canDrawOverlays()) {
            _permissionRequired.value = true
            return
        }
        _permissionRequired.value = false
        val started = runCatching(startService)
        if (started.isFailure) {
            // Some ROMs refuse a foreground service from the background. The
            // switch must not claim to be on when there is no window on screen.
            _permissionRequired.value = true
            return
        }
        _running.value = true
        onEnabled()
    }

    fun stop() {
        if (!_running.value) {
            _permissionRequired.value = false
            return
        }
        _running.value = false
        // The state is cleared first: the measurement switch watches the
        // overlay, and it must see the overlay as already gone.
        onDisabled()
        runCatching(stopService)
    }

    /**
     * Called by the service when it really goes away: the system can kill a
     * foreground service, and the user can revoke the overlay permission while
     * a game is running. In both cases the state and the measurement must stop
     * with the window, or the app keeps polling for a pill nobody can see.
     */
    internal fun serviceStopped(permissionRevoked: Boolean = false) {
        if (permissionRevoked) _permissionRequired.value = true
        if (!_running.value) return
        _running.value = false
        onDisabled()
    }

    fun toggle() {
        if (_running.value) stop() else start()
    }
}
