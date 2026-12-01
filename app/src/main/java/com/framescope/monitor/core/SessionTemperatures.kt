package com.framescope.monitor.core

/**
 * The temperature at which the chip is called hot.
 *
 * The warning of the app, the badge of the warning, the counter of the
 * seconds and the room that the report reserves for the warning all read this
 * one number. That is the only way they can never disagree with each other: a
 * warning is on the screen exactly when the chip was at or above it.
 */
internal const val TEMP_WARN_C = 90.0f

/**
 * The temperature that the chart of the run draws.
 *
 * A run of the newer app stores the temperature of the chip as the CPU
 * temperature, and a run of an older app stores it under the old name. The
 * sensor of the processor comes first in every list here: the temperature of
 * the chip is the reading of the processor, and the SoC series is the same
 * reading of the old app, not a second sensor.
 *
 * The list has one value for every second of the run, on the same seconds as
 * the frame rate. A second without a reading is a gap and not a drop to zero:
 * the line of the temperature has to sit above the line of the frame rate at
 * the same second, or the chart lies about the moment the chip was warm.
 *
 * This is the curve of the chart. The warning about a hot chip is a different
 * thing and never uses the battery: a battery is not a chip.
 */
fun SessionRecord.chartTemperatures(): List<Float> {
    val cpu = cpuTempSeries
    val soc = socTempSeries
    val legacy = tempSeries
    val size = maxOf(cpu.size, soc.size, legacy.size)
    if (size == 0) return batteryFallback()
    val values = (0 until size).map { index ->
        cpu.getOrNull(index)?.takeIf { it > 0f }
            ?: soc.getOrNull(index)?.takeIf { it > 0f }
            ?: legacy.getOrNull(index)?.takeIf { it > 0f }
            ?: Float.NaN
    }
    // The battery is not a chip. It only draws the chart of a run that measured
    // no temperature of the chip at all, and it never fills a gap of a chart
    // that has a reading of the chip somewhere else.
    if (values.none { it.isFinite() }) return batteryFallback()
    return values
}

/** The battery of a run that has no reading of the chip, as gaps. */
private fun SessionRecord.batteryFallback(): List<Float> =
    batteryTempSeries.map { it.takeIf { value -> value > 0f } ?: Float.NaN }

/**
 * The temperature of the chip, second by second.
 *
 * The battery is never part of it. A warning about a hot chip that was
 * triggered by the temperature of the battery is a false warning.
 */
fun SessionRecord.chipTemperatures(): List<Float> {
    val cpu = cpuTempSeries.filter { it > 0f }
    val soc = socTempSeries.filter { it > 0f }
    val legacy = tempSeries.filter { it > 0f }
    return cpu.ifEmpty { soc }.ifEmpty { legacy }
}

/**
 * The temperature of the chip on every second of the run.
 *
 * The sensor of the processor comes first, exactly as in the other lists: the
 * SoC series of the old app holds the same reading and is not a second
 * sensor. The battery is never part of it: the card of the CPU temperature
 * shows the chip, and a battery is not a chip. A second without a reading is
 * a gap in the line and not a drop to zero.
 */
fun SessionRecord.chipTemperatureSeries(): List<Float> {
    val cpu = cpuTempSeries
    val soc = socTempSeries
    val legacy = tempSeries
    val size = maxOf(cpu.size, soc.size, legacy.size)
    if (size == 0) return emptyList()
    return (0 until size).map { index ->
        cpu.getOrNull(index)?.takeIf { it > 0f }
            ?: soc.getOrNull(index)?.takeIf { it > 0f }
            ?: legacy.getOrNull(index)?.takeIf { it > 0f }
            ?: Float.NaN
    }
}

/**
 * True when the warning of a hot chip belongs on the screen and on the paper.
 *
 * The warning, the badge of the warning and the counter of the seconds all
 * read the same limit, so they can never disagree: the warning is there only
 * when the chip really reached the limit, and when it is there the badge
 * always carries at least one second.
 */
internal fun chipHeatWarning(peak: Float?, secondsAboveWarn: Int): Boolean =
    secondsAboveWarn >= 1 || (peak ?: 0f) >= TEMP_WARN_C

/**
 * True when the run carries a SoC reading that is not the reading of the
 * processor.
 *
 * A run of the old app wrote the temperature of the processor into the SoC
 * series as well, so both series hold the same numbers and the SoC series is
 * not a second sensor. A new run has no SoC sensor at all and stores the
 * "none" sentinel instead. Both of them are a SoC that is not there, and the
 * app must not claim a sensor it does not have.
 */
fun SessionRecord.hasIndependentSocSeries(): Boolean {
    val soc = socTempSeries.filter { it > 0f }
    val cpu = cpuTempSeries.filter { it > 0f }
    return soc.isNotEmpty() && soc != cpu
}
