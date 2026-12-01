package com.framescope.monitor.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp

/**
 * Two families on purpose: the interface is set in the system sans, every number is set in
 * monospace so digits keep their column while they tick.
 */
private val Ui = FontFamily.Default
private val Mono = FontFamily.Monospace

private val TrimmedLineHeight = LineHeightStyle(
    alignment = LineHeightStyle.Alignment.Center,
    trim = LineHeightStyle.Trim.None
)

private fun instrumentText(
    family: FontFamily,
    weight: FontWeight,
    size: TextUnit,
    lineHeight: TextUnit,
    tracking: TextUnit = 0.sp
) = TextStyle(
    fontFamily = family,
    fontWeight = weight,
    fontSize = size,
    lineHeight = lineHeight,
    letterSpacing = tracking,
    lineHeightStyle = TrimmedLineHeight
)

/**
 * Material 3 type scale, tightened for a dense instrument panel.
 *
 * Display styles stay monospaced because they carry readings, while the
 * interface styles use the platform sans. The scale is a step larger than the
 * old one: headings lead the screen and a value can be read at a glance
 * without leaning towards the display.
 */
val FrameScopeTypography = Typography(
    displayLarge = instrumentText(Mono, FontWeight.Bold, 40.sp, 44.sp, (-1.5).sp),
    displayMedium = instrumentText(Mono, FontWeight.Bold, 32.sp, 38.sp, (-1).sp),
    displaySmall = instrumentText(Mono, FontWeight.Bold, 26.sp, 32.sp, (-0.5).sp),
    headlineLarge = instrumentText(Ui, FontWeight.SemiBold, 32.sp, 40.sp, (-0.3).sp),
    headlineMedium = instrumentText(Ui, FontWeight.SemiBold, 24.sp, 30.sp),
    headlineSmall = instrumentText(Ui, FontWeight.SemiBold, 20.sp, 26.sp),
    titleLarge = instrumentText(Ui, FontWeight.SemiBold, 22.sp, 28.sp),
    titleMedium = instrumentText(Ui, FontWeight.Medium, 16.sp, 22.sp, 0.1.sp),
    titleSmall = instrumentText(Ui, FontWeight.Medium, 14.sp, 20.sp, 0.1.sp),
    bodyLarge = instrumentText(Ui, FontWeight.Normal, 16.sp, 24.sp, 0.1.sp),
    bodyMedium = instrumentText(Ui, FontWeight.Normal, 14.sp, 20.sp, 0.15.sp),
    bodySmall = instrumentText(Ui, FontWeight.Normal, 12.sp, 16.sp, 0.2.sp),
    labelLarge = instrumentText(Ui, FontWeight.Medium, 14.sp, 20.sp, 0.1.sp),
    labelMedium = instrumentText(Ui, FontWeight.Medium, 12.sp, 16.sp, 0.3.sp),
    labelSmall = instrumentText(Ui, FontWeight.Medium, 11.sp, 16.sp, 0.3.sp)
)

/** Large readouts, e.g. the frame rate on the hero gauge. */
val MonoHero = instrumentText(Mono, FontWeight.Bold, 56.sp, 60.sp, (-2).sp)

/** Value inside a statistic cell. */
val MonoValue = instrumentText(Mono, FontWeight.Bold, 22.sp, 26.sp, (-0.5).sp)

/** Value on the right hand side of a key/value row. */
val MonoInline = instrumentText(Mono, FontWeight.Medium, 14.sp, 20.sp, (-0.2).sp)

/** Small mono caption, used for units and hints next to numbers. */
val MonoCaption = instrumentText(Mono, FontWeight.Medium, 12.sp, 16.sp)

/** Group label above a block of content. */
val SectionLabel = instrumentText(Ui, FontWeight.Medium, 12.sp, 16.sp, 0.6.sp)

/** Monospace body copy, used for shell output. */
val MonoBlock = instrumentText(Mono, FontWeight.Normal, 13.sp, 18.sp)
