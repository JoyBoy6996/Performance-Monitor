package com.framescope.monitor.ui.theme

import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.pow

/** The design tokens the screens rely on, so a future edit cannot quietly flatten them. */
class ThemeTokensTest {

    @Test
    fun `spacing follows an eight dp rhythm`() {
        assertEquals(4.dp, Space.xxs)
        assertEquals(8.dp, Space.xs)
        assertEquals(16.dp, Space.sm)
        assertEquals(24.dp, Space.md)
        assertEquals(32.dp, Space.lg)
        assertEquals(48.dp, Space.xl)
        assertEquals(16.dp, Space.gutter)
        assertEquals(24.dp, Space.gutterWide)
        assertTrue(Space.touch >= 48.dp)
    }

    @Test
    fun `radii grow from inner chips to page panels`() {
        assertTrue(FrameScopePalette.radiusInner < FrameScopePalette.radiusElement)
        assertTrue(FrameScopePalette.radiusElement < FrameScopePalette.radiusContainer)
        assertTrue(FrameScopePalette.radiusContainer < FrameScopePalette.radiusPage)
        assertTrue(FrameScopePalette.radiusPage >= 32.dp)
    }

    @Test
    fun `primary text stays readable on both backgrounds`() {
        assertTrue(
            contrast(FrameScopePalette.Dark.textPrimary, FrameScopePalette.Dark.background) >= 7f
        )
        assertTrue(
            contrast(FrameScopePalette.Light.textPrimary, FrameScopePalette.Light.background) >= 7f
        )
    }

    @Test
    fun `surface tokens use the tonal steps of the scheme`() {
        val scheme = darkColorScheme(
            background = Color(0xFF050505),
            surfaceContainerLowest = Color(0xFF000000),
            surfaceContainerLow = Color(0xFF0A0A0A),
            surfaceContainer = Color(0xFF111111),
            surfaceContainerHigh = Color(0xFF222222),
            outline = Color(0xFF444444),
            outlineVariant = Color(0xFF333333)
        )

        val tokens = surfaceColors(scheme)

        assertEquals(scheme.surfaceContainer, tokens.fill)
        assertEquals(scheme.surfaceContainerHigh, tokens.fillNested)
        assertEquals(scheme.surfaceContainerLowest, tokens.well)
        assertEquals(scheme.outlineVariant, tokens.hairline)
        assertEquals(scheme.outline, tokens.hairlineStrong)
        assertEquals(scheme.background, tokens.backdropTop)
        assertEquals(scheme.surfaceContainerLow, tokens.backdropBottom)
    }

    @Test
    fun `frame rate green is never the interactive accent`() {
        assertNotEquals(FrameScopePalette.Dark.accent, FrameScopePalette.Dark.green)
        assertNotEquals(FrameScopePalette.Light.accent, FrameScopePalette.Light.green)
        assertNotEquals(FrameScopePalette.Dark.accent, FrameScopePalette.Dark.success)
        assertNotEquals(FrameScopePalette.Light.accent, FrameScopePalette.Light.success)
    }

    private fun relativeLuminance(color: Color): Float {
        fun linear(channel: Float): Float = if (channel <= 0.04045f) {
            channel / 12.92f
        } else {
            ((channel + 0.055f) / 1.055f).pow(2.4f).toFloat()
        }
        return 0.2126f * linear(color.red) +
            0.7152f * linear(color.green) +
            0.0722f * linear(color.blue)
    }

    private fun contrast(first: Color, second: Color): Float {
        val a = relativeLuminance(first)
        val b = relativeLuminance(second)
        return (maxOf(a, b) + 0.05f) / (minOf(a, b) + 0.05f)
    }
}
