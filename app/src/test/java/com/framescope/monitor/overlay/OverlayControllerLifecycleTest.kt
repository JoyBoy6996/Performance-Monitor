package com.framescope.monitor.overlay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/** The pill and the measurement are one switch, and the permission is real. */
@RunWith(RobolectricTestRunner::class)
class OverlayControllerLifecycleTest {

    @Test
    fun `a revoked overlay permission does not start the service or the sampler`() {
        var enabled = 0
        var started = 0
        val controller = OverlayController(
            context = RuntimeEnvironment.getApplication(),
            onEnabled = { enabled++ },
            canDrawOverlays = { false },
            startService = { started++ },
            stopService = { throw AssertionError("nothing was started") }
        )

        controller.start()

        assertFalse(controller.running.value)
        assertTrue(controller.permissionRequired.value)
        assertEquals(0, started)
        assertEquals(0, enabled)
    }

    @Test
    fun `a granted permission starts the pill and the measurement together`() {
        var enabled = 0
        var disabled = 0
        var started = 0
        var stopped = 0
        val controller = OverlayController(
            context = RuntimeEnvironment.getApplication(),
            onEnabled = { enabled++ },
            onDisabled = { disabled++ },
            canDrawOverlays = { true },
            startService = { started++ },
            stopService = { stopped++ }
        )

        controller.start()
        assertTrue(controller.running.value)
        assertFalse(controller.permissionRequired.value)
        assertEquals(1, started)
        assertEquals(1, enabled)

        controller.stop()
        assertFalse(controller.running.value)
        assertEquals(1, stopped)
        assertEquals(1, disabled)
    }

    @Test
    fun `a service killed by the system stops the measurement once`() {
        var enabled = 0
        var disabled = 0
        val controller = OverlayController(
            context = RuntimeEnvironment.getApplication(),
            onEnabled = { enabled++ },
            onDisabled = { disabled++ },
            canDrawOverlays = { true },
            startService = {},
            stopService = {}
        )

        controller.start()
        controller.serviceStopped()
        controller.serviceStopped()

        assertFalse(controller.running.value)
        assertEquals(1, enabled)
        assertEquals(1, disabled)
    }

    @Test
    fun `revocation while running clears overlay demand and reports permission`() {
        var stops = 0
        val controller = OverlayController(context = RuntimeEnvironment.getApplication(),
            onDisabled = { stops++ }, canDrawOverlays = { true }, startService = {}, stopService = {})
        controller.start()
        controller.serviceStopped(permissionRevoked = true)
        controller.serviceStopped()
        assertFalse(controller.running.value)
        assertTrue(controller.permissionRequired.value)
        assertEquals(1, stops)
    }

    @Test
    fun `a start refused by the ROM is not reported as running`() {
        var enabled = 0
        val controller = OverlayController(
            context = RuntimeEnvironment.getApplication(),
            onEnabled = { enabled++ },
            canDrawOverlays = { true },
            startService = { throw SecurityException("background start denied") },
            stopService = {}
        )

        controller.start()

        assertFalse(controller.running.value)
        assertTrue(controller.permissionRequired.value)
        assertEquals(0, enabled)
    }
}
