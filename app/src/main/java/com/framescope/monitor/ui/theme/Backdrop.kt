package com.framescope.monitor.ui.theme

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import kotlin.math.max

/**
 * The app background.
 *
 * A vertical tonal gradient with two very quiet glows in the corner. The glows are
 * static: on a measuring tool the background has to stay still, because anything
 * that moves reads as a live reading and there is nothing live about the backdrop.
 */
@Composable
fun AppBackdrop(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    Box(modifier.fillMaxSize()) {
        BackdropWash(Modifier.fillMaxSize())
        content()
    }
}

/**
 * The gradient and glows of the app background on their own.
 *
 * The heading of a screen uses this as well, so the frosted panel in front of the
 * heading sits in the same light as the rest of the screen.
 */
@Composable
fun BackdropWash(modifier: Modifier = Modifier) {
    val surfaces = LocalSurfaceColors.current
    val colors = MaterialTheme.colorScheme
    Canvas(modifier) {
        drawRect(
            brush = Brush.verticalGradient(
                colors = listOf(surfaces.backdropTop, surfaces.backdropBottom),
                endY = size.height
            )
        )
        val glowRadius = max(size.width, size.height) * 0.85f
        drawRect(
            brush = Brush.radialGradient(
                colors = listOf(
                    colors.primaryContainer.copy(alpha = 0.24f),
                    Color.Transparent
                ),
                center = Offset(size.width * 0.84f, -size.height * 0.06f),
                radius = glowRadius
            )
        )
        drawRect(
            brush = Brush.radialGradient(
                colors = listOf(
                    colors.secondaryContainer.copy(alpha = 0.16f),
                    Color.Transparent
                ),
                center = Offset(-size.width * 0.12f, size.height * 0.88f),
                radius = glowRadius * 0.82f
            )
        )
    }
}
