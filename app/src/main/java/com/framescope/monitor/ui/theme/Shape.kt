package com.framescope.monitor.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Material 3 shapes. Panels are generously rounded so a screen of readings
 * reads as a set of instruments, not a wall of tables.
 */
val FrameScopeShapes = Shapes(
    extraSmall = RoundedCornerShape(FrameScopePalette.radiusInner),
    small = RoundedCornerShape(FrameScopePalette.radiusElement),
    medium = RoundedCornerShape(FrameScopePalette.radiusContainer),
    large = RoundedCornerShape(FrameScopePalette.radiusContainer),
    extraLarge = RoundedCornerShape(FrameScopePalette.radiusPage)
)

/**
 * Spacing scale on an 8dp rhythm, with 4dp available for tight pairs.
 * Reusable components take these tokens instead of literal padding so a
 * layout change is one edit rather than a sweep through every screen.
 */
object Space {
    val xxs: Dp = 4.dp
    val xs: Dp = 8.dp
    val sm: Dp = 16.dp
    val md: Dp = 24.dp
    val lg: Dp = 32.dp
    val xl: Dp = 48.dp

    /** Horizontal page gutter. */
    val gutter: Dp = 16.dp

    /** Gutter on medium and expanded windows. */
    val gutterWide: Dp = 24.dp

    /** Smallest comfortable touch target. */
    val touch: Dp = 48.dp
}
