package com.framescope.monitor.metrics

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Which app is in front of the user.
 *
 * The window manager names the resumed activity, which is the exact answer and
 * includes the home screen. Usage access only knows what was used recently and
 * keeps naming the previous app for minutes, so it may fill a missing answer
 * but may never replace an exact one.
 */
class ForegroundDetectorTest {

    private fun privileged(pkg: String) =
        ForegroundDetector.Detection(pkg, ForegroundDetector.Source.PRIVILEGED, true)

    private fun usage(pkg: String) =
        ForegroundDetector.Detection(pkg, ForegroundDetector.Source.USAGE_STATS, false)

    @Test
    fun `the home screen stays the answer even when usage still names a game`() {
        val now = 1_000_000L
        val chosen = chooseForeground(
            privileged = privileged("com.android.launcher3"),
            usage = usage("com.pubg.imobile"),
            lastUsedAt = mapOf(
                "com.android.launcher3" to now - 600_000L,
                "com.pubg.imobile" to now
            )
        )

        assertEquals("com.android.launcher3", chosen.packageName)
    }

    @Test
    fun `an exact app answer is not replaced by a coarse one`() {
        val chosen = chooseForeground(
            privileged = privileged("com.pubg.imobile"),
            usage = usage("com.other.app"),
            lastUsedAt = mapOf(
                "com.pubg.imobile" to 900_000L,
                "com.other.app" to 1_000_000L
            )
        )

        assertEquals("com.pubg.imobile", chosen.packageName)
    }

    @Test
    fun `the window manager wins when both answers are about the same time`() {
        val now = 1_000_000L
        val chosen = chooseForeground(
            privileged = privileged("com.android.launcher3"),
            usage = usage("com.pubg.imobile"),
            lastUsedAt = mapOf(
                "com.android.launcher3" to now,
                "com.pubg.imobile" to now - 500L
            )
        )

        assertEquals("com.android.launcher3", chosen.packageName)
    }

    @Test
    fun `without usage access the window manager answers`() {
        val chosen = chooseForeground(
            privileged = privileged("com.pubg.imobile"),
            usage = ForegroundDetector.Detection(
                null, ForegroundDetector.Source.NONE, false
            ),
            lastUsedAt = emptyMap()
        )

        assertEquals("com.pubg.imobile", chosen.packageName)
    }

    @Test
    fun `without the window manager the usage access answers`() {
        val chosen = chooseForeground(
            privileged = ForegroundDetector.Detection(
                null, ForegroundDetector.Source.NONE, false
            ),
            usage = usage("com.pubg.imobile"),
            lastUsedAt = mapOf("com.pubg.imobile" to 1_000_000L)
        )

        assertEquals("com.pubg.imobile", chosen.packageName)
    }

    @Test
    fun `both answers naming the same app are the same answer`() {
        val chosen = chooseForeground(
            privileged = privileged("com.pubg.imobile"),
            usage = usage("com.pubg.imobile"),
            lastUsedAt = emptyMap()
        )

        assertEquals("com.pubg.imobile", chosen.packageName)
    }
}
