package com.framescope.monitor.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Astryx Neutral 0.7.17, expressed as Compose values.
 *
 * These are the resolved values of `@astryxdesign/theme-neutral`'s semantic
 * tokens (`--color-*`, `--radius-*`, `--font-size-*`). The Android app has no
 * web/StyleX layer, so the published theme is used here as the design spec and
 * applied through Compose's own token types. Nothing in this file is a new
 * dependency: it is a literal transcription of the Astryx neutral palette.
 *
 * The app's own status and metric palettes stay separate. In this app green
 * means "healthy frame rate", not "brand", so those meanings are kept distinct
 * from the neutral chrome even when the chrome follows Astryx.
 */
object AstryxNeutral {

    /** Semantic light-mode endpoints of the neutral theme. */
    object Light {
        val background: Color = Color(0xFFF1F1F1)
        val surface: Color = Color(0xFFFFFFFF)
        val surfaceMuted: Color = Color(0xFFF1F1F1)
        val accent: Color = Color(0xFF1B1B1B)
        val accentMuted: Color = Color(0xFFD4D4D4)

        val textPrimary: Color = Color(0xFF000000)
        val textSecondary: Color = Color(0xFF474747)
        val textDisabled: Color = Color(0xFF919191)
        val textInfo: Color = Color(0xFF0067CE)
        val textSuccess: Color = Color(0xFF2F7D33)
        val textWarning: Color = Color(0xFF836700)
        val textError: Color = Color(0xFFC0262C)

        val success: Color = Color(0xFF198100)
        val successMuted: Color = Color(0xFFBCE0BB)
        val warning: Color = Color(0xFFF8C723)
        val warningMuted: Color = Color(0xFFFAE19E)
        val errorMuted: Color = Color(0xFFFFC4BE)

        val border: Color = Color(0x14000000)
        val borderEmphasized: Color = Color(0xFFD4D4D4)

        val blue: Color = Color(0xFF003978)
        val cyan: Color = Color(0xFF004351)
        val green: Color = Color(0xFF00490B)
        val orange: Color = Color(0xFF622700)
        val pink: Color = Color(0xFF70003F)
        val purple: Color = Color(0xFF5C0E6C)
        val red: Color = Color(0xFF76000C)
        val teal: Color = Color(0xFF00463D)
        val yellow: Color = Color(0xFF4B3900)
    }

    /** Semantic dark-mode endpoints of the neutral theme. */
    object Dark {
        val background: Color = Color(0xFF1B1B1B)
        val surface: Color = Color(0xFF262626)
        val surfaceMuted: Color = Color(0xFF303030)
        val accent: Color = Color(0xFFF1F1F1)
        val accentMuted: Color = Color(0xFF474747)

        val textPrimary: Color = Color(0xFFFFFFFF)
        val textSecondary: Color = Color(0xFFC6C6C6)
        val textDisabled: Color = Color(0xFF525252)
        val textInfo: Color = Color(0xFFA1CAFF)
        val textSuccess: Color = Color(0xFF90CA90)
        val textWarning: Color = Color(0xFFEEC448)
        val textError: Color = Color(0xFFFFAEA7)

        val success: Color = Color(0xFF64AF4C)
        val successMuted: Color = Color(0xFF2B422B)
        val warning: Color = Color(0xFFFFCE2F)
        val warningMuted: Color = Color(0xFF453A1C)
        val errorMuted: Color = Color(0xFF5B2B28)

        val border: Color = Color(0x1AFFFFFF)
        val borderEmphasized: Color = Color(0xFF525252)

        val blue: Color = Color(0xFFA1CAFF)
        val cyan: Color = Color(0xFF85D5E9)
        val green: Color = Color(0xFF90CA90)
        val orange: Color = Color(0xFFFFB37E)
        val pink: Color = Color(0xFFFFA9CA)
        val purple: Color = Color(0xFFEAACF8)
        val red: Color = Color(0xFFFFAEA7)
        val teal: Color = Color(0xFF90D7C8)
        val yellow: Color = Color(0xFFEEC448)
    }

    /** `--radius-*` from the theme, mapped to Compose's dp scale (rem = 16sp). */
    val radiusInner: Dp = 6.dp
    val radiusElement: Dp = 10.dp
    val radiusContainer: Dp = 12.dp
    val radiusPage: Dp = 28.dp

    /** `--font-size-*` from the theme. Numbers keep the app's monospace family. */
    val sizeCaption = 10.sp
    val sizeFootnote = 12.sp
    val sizeBody = 14.sp
    val sizeTitle3 = 17.sp
    val sizeTitle2 = 20.sp
    val sizeTitle1 = 24.sp
    val sizeLargeTitle = 28.sp
}
