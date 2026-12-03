package com.framescope.monitor.overlay

import android.view.WindowManager
import kotlin.math.roundToInt

internal fun overlayWindowFlags(passThrough: Boolean): Int =
    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
        WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
        if (passThrough) WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE else 0

internal fun overlayWindowOpacity(requested: Float, passThrough: Boolean, systemLimit: Float): Float {
    val preferred = requested.takeIf(Float::isFinite)?.coerceIn(0.3f, 1f) ?: 0.8f
    return if (passThrough) preferred.coerceAtMost(systemLimit.coerceIn(0f, 1f)) else preferred
}

internal fun clampOverlayOffset(offset: Int, available: Int, window: Int): Int =
    offset.coerceIn(0, (available - window).coerceAtLeast(0))

internal fun savedOverlayOffset(fraction: Float, available: Int, window: Int): Int =
    clampOverlayOffset(((fraction.takeIf(Float::isFinite) ?: 0f) * available).roundToInt(), available, window)
