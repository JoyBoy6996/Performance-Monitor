package com.framescope.monitor.overlay

import android.view.WindowManager.LayoutParams
import org.junit.Assert.*
import org.junit.Test

class OverlayWindowPolicyTest {
    @Test fun passiveAlwaysDropsTouchesAndUsesPlatformOpacityLimit() {
        val passive = overlayWindowFlags(true)
        val interactive = overlayWindowFlags(false)
        assertNotEquals(0, passive and LayoutParams.FLAG_NOT_TOUCHABLE)
        assertEquals(0, interactive and LayoutParams.FLAG_NOT_TOUCHABLE)
        assertNotEquals(0, interactive and LayoutParams.FLAG_NOT_TOUCH_MODAL)
        assertNotEquals(0, passive and LayoutParams.FLAG_NOT_FOCUSABLE)
        assertEquals(0.6f, overlayWindowOpacity(0.9f, true, 0.6f), 0f)
        assertEquals(0.9f, overlayWindowOpacity(0.9f, false, 0.6f), 0f)
        assertEquals(0.88f, overlayWindowOpacity(0.88f, true, 1f), 0f)
    }

    @Test fun savedPositionClampsMeasuredWindowToPortraitAndLandscapeBounds() {
        assertEquals(220, savedOverlayOffset(0.9f, 400, 180))
        assertEquals(630, savedOverlayOffset(0.9f, 700, 40))
        assertEquals(0, clampOverlayOffset(20, 120, 150))
        assertEquals(0, savedOverlayOffset(Float.NaN, 120, 60))
        assertEquals(0, clampOverlayOffset(-10, 120, 20))
    }
}
