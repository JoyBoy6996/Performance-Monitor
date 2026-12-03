package com.framescope.monitor.core

import java.util.Locale

internal fun FpsState.measurementLabel(): String = when {
    availability == MetricAvailability.STALE || sampleAgeMs > FPS_SAMPLE_STALE_MS -> "Stale FPS"
    isFpsReadingIdle(this) -> "FPS unavailable"
    held -> "Last FPS reading"
    sourceKind == FpsSourceKind.SURFACE_FLAINGER_LATENCY -> "Presented FPS"
    sourceKind == FpsSourceKind.TIMESTATS -> "Counter-estimated FPS"
    else -> "UI-estimated FPS"
}

internal fun FpsState.liveNumber(value: Float, decimals: Int): String? =
    if (isFpsReadingIdle(this)) null else positiveMeasurementText(value, decimals)

internal fun positiveMeasurementText(value: Float?, decimals: Int): String? =
    value?.takeIf { it.isFinite() && it > 0 }?.let {
        String.format(Locale.getDefault(Locale.Category.FORMAT), "%.${decimals}f", it)
    }

internal fun SessionRecord.recordingQuality(): List<String> = buildList {
    if (interrupted) add("Interrupted recording · restored from a saved checkpoint")
    if (sampleHistoryTruncated) add("Sample history truncated")
    val coverage = frameCoverage
    if (coverage == null || coverage.recordingNs <= 0L) {
        add("Presented frame coverage unavailable")
    } else {
        val percent = (100.0 * coverage.coveredNs / coverage.recordingNs).toInt().coerceIn(0, 100)
        add("Presented frame coverage $percent%")
        if (coverage.missingBatches > 0) add("${coverage.missingBatches} batches lost")
        if (coverage.discontinuities > 0) add("${coverage.discontinuities} discontinuities")
        if (coverage.rawTruncated) add("Raw intervals truncated")
        if (coverage.cutoffConfirmed != true) add("Final frame delivery unverified")
    }
    add("1% frame low: " + (positiveMeasurementText(coverage?.frameLow1Fps, 1)
        ?.let { "$it fps" } ?: "unavailable with the recorded coverage"))
}

internal fun SessionRecord.singleFpsSource(): String? =
    segments.map { it.source }.distinct().singleOrNull()?.takeIf { source ->
        FpsSourceKind.entries.any { it != FpsSourceKind.NONE && it.name == source }
    }

internal fun SessionRecord.hasComparableFps(other: SessionRecord): Boolean =
    !interrupted && !other.interrupted && !sampleHistoryTruncated && !other.sampleHistoryTruncated &&
        singleFpsSource()?.let { it == other.singleFpsSource() } == true
