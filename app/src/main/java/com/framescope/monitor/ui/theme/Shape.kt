package com.framescope.monitor.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Astryx Neutral radii: inner / element / container / page.
 *
 * The 4dp spacing grid is kept: rounding is a multiple of the same grid, and
 * panels keep the quiet 12dp container radius instead of the more decorative
 * 20dp shape they had before.
 */
val FrameScopeShapes = Shapes(
    extraSmall = RoundedCornerShape(AstryxNeutral.radiusInner),
    small = RoundedCornerShape(AstryxNeutral.radiusElement),
    medium = RoundedCornerShape(AstryxNeutral.radiusContainer),
    large = RoundedCornerShape(AstryxNeutral.radiusContainer),
    extraLarge = RoundedCornerShape(AstryxNeutral.radiusPage)
)

/**
 * Spacing scale. The app uses a 4dp grid; everything else is a multiple of it so panels,
 * rows and charts line up across screens.
 */
object Space {
    val xs: Dp = 4.dp
    val sm: Dp = 8.dp
    val md: Dp = 12.dp
    val lg: Dp = 16.dp
    val xl: Dp = 24.dp

    /** Horizontal page gutter. */
    val gutter: Dp = 16.dp
}
