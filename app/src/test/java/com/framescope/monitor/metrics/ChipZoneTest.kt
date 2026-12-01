package com.framescope.monitor.metrics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The named thermal zones of the device.
 *
 * A zone holds a temperature only when it names a sensor of the processor.
 * The other zones hold a level, a state or the temperature of another part of
 * the phone, and a number of them is small enough to look like a very cold
 * processor.
 */
class ChipZoneTest {

    @Test
    fun `the sensors of the processor are read`() {
        assertEquals(41.0f, chipZoneCelsius("cpu-0", 41_000L)!!, 0.01f)
        assertEquals(56.5f, chipZoneCelsius("cpuss-2", 56_500L)!!, 0.01f)
        assertEquals(52.0f, chipZoneCelsius("gold", 52_000L)!!, 0.01f)
        assertEquals(54.0f, chipZoneCelsius("prime", 54_000L)!!, 0.01f)
        assertEquals(49.0f, chipZoneCelsius("tsens0", 49_000L)!!, 0.01f)
    }

    @Test
    fun `the state of the cooling is not a temperature`() {
        // "socd" holds the state of the cooling of the chip: 8 to 10.
        assertNull(chipZoneCelsius("socd", 8L))
        assertNull(chipZoneCelsius("socd", 10L))
    }

    @Test
    fun `the levels of the battery are not temperatures`() {
        assertNull(chipZoneCelsius("bcl", 0L))
        assertNull(chipZoneCelsius("ibat", 1_500L))
        assertNull(chipZoneCelsius("vbat", 4_200L))
        assertNull(chipZoneCelsius("battery", 37_000L))
    }

    @Test
    fun `the other parts of the phone are not temperatures of the processor`() {
        assertNull(chipZoneCelsius("ap_therm", 40_000L))
        assertNull(chipZoneCelsius("skin", 33_000L))
        assertNull(chipZoneCelsius("charger", 41_000L))
        assertNull(chipZoneCelsius("usb", 41_000L))
        assertNull(chipZoneCelsius("pa", 41_000L))
        assertNull(chipZoneCelsius("camera-0", 41_000L))
        assertNull(chipZoneCelsius("gpu-0", 55_000L))
        assertNull(chipZoneCelsius("ddr-0", 48_000L))
        assertNull(chipZoneCelsius("aoss", 44_000L))
        assertNull(chipZoneCelsius("video", 46_000L))
    }

    @Test
    fun `a zone of the SoC package is not a sensor of the processor`() {
        // The app has no reading of the SoC package, so the zone is left
        // alone until the app really reads one.
        assertFalse(isChipZoneType("soc-thermal"))
        assertFalse(isChipZoneType("soc_thermal"))
        assertFalse(isChipZoneType("soc"))
        assertNull(chipZoneCelsius("soc-thermal", 61_200L))
    }

    @Test
    fun `a reading that is not believable is not read`() {
        assertNull(chipZoneCelsius("cpu-0", 0L))
        assertNull(chipZoneCelsius("cpu-0", -5_000L))
        assertNull(chipZoneCelsius("cpu-0", 120_000L))
    }

    @Test
    fun `a zone that reads in degrees is read as it is`() {
        assertEquals(41.5f, chipZoneCelsius("cpu-0", 41_500L)!!, 0.01f)
        assertEquals(41.0f, chipZoneCelsius("cpu-0", 41L)!!, 0.01f)
    }

    @Test
    fun `the name of the zone is read as whole words`() {
        assertTrue(isChipZoneType("cpu-0"))
        assertTrue(isChipZoneType("CPU_THERM"))
        assertFalse(isChipZoneType("socd"))
        assertFalse(isChipZoneType("gpu-1"))
    }
}
