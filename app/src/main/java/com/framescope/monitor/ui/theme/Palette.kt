package com.framescope.monitor.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * The FrameScope palette.
 *
 * The chrome is a cool, tonal Material 3 scheme generated around an electric
 * blue seed. The metric colours are deliberately different from the chrome:
 * a green curve means a healthy frame rate, never "the brand colour". Every
 * entry has a light and a dark endpoint chosen against its own surface, so a
 * curve keeps its meaning when the phone switches theme.
 */
object FrameScopePalette {
    object Dark {
        val background = Color(0xFF0A101B)
        val surface = Color(0xFF111A29)
        val surfaceMuted = Color(0xFF1C2738)
        val surfaceRaised = Color(0xFF263449)
        val accent = Color(0xFFB7CCFF)
        val accentMuted = Color(0xFF304A77)

        val textPrimary = Color(0xFFF2F5FF)
        val textSecondary = Color(0xFFB4C0D6)
        val textDisabled = Color(0xFF77839A)
        val textInfo = Color(0xFFA9CBFF)

        // Meaningful colours. These are the semantic endpoints used by the
        // status pills, the meters and the charts.
        val success = Color(0xFF6CE7B0)
        val successMuted = Color(0xFF174B3C)
        val textSuccess = Color(0xFF86F0BE)
        val warning = Color(0xFFFFD37A)
        val warningMuted = Color(0xFF554015)
        val textWarning = Color(0xFFFFDE9A)
        val error = Color(0xFFFF9E9C)
        val errorMuted = Color(0xFF5B2429)
        val textError = Color(0xFFFFB4B2)

        val border = Color(0x29AFC2E8)
        val borderEmphasized = Color(0xFF465774)

        // One hue per metric. These stay legible on both surface tiers.
        val blue = Color(0xFF9CCBFF)
        val cyan = Color(0xFF8CDBEE)
        val green = Color(0xFF7CECB7)
        val orange = Color(0xFFFFB782)
        val pink = Color(0xFFFFAFD9)
        val purple = Color(0xFFD2BAFF)
        val red = Color(0xFFFFAEA7)
        val teal = Color(0xFF8AE7D6)
        val yellow = Color(0xFFF3DE8E)
    }

    object Light {
        val background = Color(0xFFEFF3FB)
        val surface = Color(0xFFFFFFFF)
        val surfaceMuted = Color(0xFFE7EDF9)
        val surfaceRaised = Color(0xFFDCE5F6)
        val accent = Color(0xFF3459B8)
        val accentMuted = Color(0xFFD5E1FF)

        val textPrimary = Color(0xFF101828)
        val textSecondary = Color(0xFF4B5974)
        val textDisabled = Color(0xFF8994A8)
        val textInfo = Color(0xFF0B5BC4)

        val success = Color(0xFF00865B)
        val successMuted = Color(0xFFC6EFDD)
        val textSuccess = Color(0xFF006B49)
        val warning = Color(0xFF9A6500)
        val warningMuted = Color(0xFFFFE8B2)
        val textWarning = Color(0xFF7A5100)
        val error = Color(0xFFC5372E)
        val errorMuted = Color(0xFFFFD4D2)
        val textError = Color(0xFFA32720)

        val border = Color(0x1A23344F)
        val borderEmphasized = Color(0xFFCAD5E8)

        val blue = Color(0xFF265DB6)
        val cyan = Color(0xFF007289)
        val green = Color(0xFF007F59)
        val orange = Color(0xFFA44B00)
        val pink = Color(0xFFA02C70)
        val purple = Color(0xFF6F3DB4)
        val red = Color(0xFFB3261E)
        val teal = Color(0xFF007565)
        val yellow = Color(0xFF7A5A00)
    }

    /** Expressive Material 3 corner radii. */
    val radiusInner: Dp = 8.dp
    val radiusElement: Dp = 16.dp
    val radiusContainer: Dp = 24.dp
    val radiusPage: Dp = 32.dp

    /** Type sizes shared by the custom mono readouts. */
    val sizeCaption = 11.sp
    val sizeFootnote = 12.sp
    val sizeBody = 14.sp
    val sizeTitle3 = 17.sp
    val sizeTitle2 = 20.sp
    val sizeTitle1 = 24.sp
    val sizeLargeTitle = 28.sp
}
