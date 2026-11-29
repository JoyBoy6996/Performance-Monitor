package com.framescope.monitor.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import com.framescope.monitor.core.ThemeMode

/**
 * Semantic colours.
 *
 * These are deliberately kept out of [androidx.compose.material3.ColorScheme]: a green frame
 * rate means "healthy", not "brand", and the brand colour stays free for interactive elements.
 * Every value has a light and a dark variant that was picked against its own surface, so the
 * palette stays legible in both themes and with Material You enabled.
 */
@Immutable
data class StatusColors(
    val good: Color,
    val onGood: Color,
    val goodContainer: Color,
    val onGoodContainer: Color,
    val warn: Color,
    val onWarn: Color,
    val warnContainer: Color,
    val onWarnContainer: Color,
    val critical: Color,
    val onCritical: Color,
    val criticalContainer: Color,
    val onCriticalContainer: Color,
    val idle: Color,
    /** Background of meters, tracks and disabled fills. */
    val track: Color,
    /** Hairlines inside charts. */
    val grid: Color,
    /** Emphasised hairlines, e.g. a threshold marker. */
    val gridStrong: Color
)

private val DarkStatus = StatusColors(
    good = AstryxNeutral.Dark.textSuccess,
    onGood = AstryxNeutral.Dark.background,
    goodContainer = AstryxNeutral.Dark.successMuted,
    onGoodContainer = AstryxNeutral.Dark.textSuccess,
    warn = AstryxNeutral.Dark.textWarning,
    onWarn = AstryxNeutral.Dark.background,
    warnContainer = AstryxNeutral.Dark.warningMuted,
    onWarnContainer = AstryxNeutral.Dark.textWarning,
    critical = AstryxNeutral.Dark.textError,
    onCritical = AstryxNeutral.Dark.background,
    criticalContainer = AstryxNeutral.Dark.errorMuted,
    onCriticalContainer = AstryxNeutral.Dark.textError,
    idle = AstryxNeutral.Dark.textSecondary,
    track = AstryxNeutral.Dark.accentMuted,
    grid = AstryxNeutral.Dark.borderEmphasized,
    gridStrong = AstryxNeutral.Dark.textSecondary
)

private val LightStatus = StatusColors(
    good = AstryxNeutral.Light.textSuccess,
    onGood = Color(0xFFFFFFFF),
    goodContainer = AstryxNeutral.Light.successMuted,
    onGoodContainer = AstryxNeutral.Light.green,
    warn = AstryxNeutral.Light.textWarning,
    onWarn = Color(0xFFFFFFFF),
    warnContainer = AstryxNeutral.Light.warningMuted,
    onWarnContainer = AstryxNeutral.Light.yellow,
    critical = AstryxNeutral.Light.textError,
    onCritical = Color(0xFFFFFFFF),
    criticalContainer = AstryxNeutral.Light.errorMuted,
    onCriticalContainer = AstryxNeutral.Light.red,
    idle = AstryxNeutral.Light.textSecondary,
    track = AstryxNeutral.Light.accentMuted,
    grid = AstryxNeutral.Light.borderEmphasized,
    gridStrong = AstryxNeutral.Light.textSecondary
)

/**
 * The colours of the metrics themselves.
 *
 * A frame rate is green, a frame time is blue, the CPU is violet. These are not
 * "good" and "bad": they tell which line is which when several of them share a
 * chart, and they stay the same in every theme so a reading never changes its
 * meaning because the phone switched to light mode.
 */
@Immutable
data class MetricColors(
    val fps: Color,
    val frameTime: Color,
    val cpu: Color,
    val gpu: Color,
    val temperature: Color,
    val ram: Color,
    val power: Color,
    val battery: Color
)

private val DarkMetricColors = MetricColors(
    fps = AstryxNeutral.Dark.green,
    frameTime = AstryxNeutral.Dark.blue,
    cpu = AstryxNeutral.Dark.purple,
    gpu = AstryxNeutral.Dark.teal,
    temperature = AstryxNeutral.Dark.orange,
    ram = AstryxNeutral.Dark.cyan,
    power = AstryxNeutral.Dark.pink,
    battery = AstryxNeutral.Dark.yellow
)

private val LightMetricColors = MetricColors(
    fps = AstryxNeutral.Light.green,
    frameTime = AstryxNeutral.Light.blue,
    cpu = AstryxNeutral.Light.purple,
    gpu = AstryxNeutral.Light.teal,
    temperature = AstryxNeutral.Light.orange,
    ram = AstryxNeutral.Light.cyan,
    power = AstryxNeutral.Light.pink,
    battery = AstryxNeutral.Light.yellow
)

/**
 * Whether repeating, decorative motion is allowed.
 *
 * It is switched off when the system asks for animations to be removed, which keeps the
 * breathing indicators from going on forever for people who turned them off on purpose.
 */
val LocalMotionEnabled = compositionLocalOf { true }

/**
 * Access the semantic palette from any composable: `MaterialTheme.status.good`.
 */
val LocalStatusColors = staticCompositionLocalOf { DarkStatus }

/** The colours of the metrics, reachable the same way as the other palettes. */
val LocalMetricColors = staticCompositionLocalOf { DarkMetricColors }

val MaterialTheme.status: StatusColors
    @Composable
    @ReadOnlyComposable
    get() = LocalStatusColors.current

val MaterialTheme.metric: MetricColors
    @Composable
    @ReadOnlyComposable
    get() = LocalMetricColors.current

private val DarkScheme = darkColorScheme(
    primary = AstryxNeutral.Dark.accent,
    onPrimary = AstryxNeutral.Dark.background,
    primaryContainer = AstryxNeutral.Dark.accentMuted,
    onPrimaryContainer = AstryxNeutral.Dark.textPrimary,
    // The chrome is neutral: green stays a frame-rate reading and never becomes a button colour.
    secondary = AstryxNeutral.Dark.textSecondary,
    onSecondary = AstryxNeutral.Dark.background,
    secondaryContainer = AstryxNeutral.Dark.surfaceMuted,
    onSecondaryContainer = AstryxNeutral.Dark.textPrimary,
    tertiary = AstryxNeutral.Dark.accentMuted,
    onTertiary = AstryxNeutral.Dark.background,
    tertiaryContainer = AstryxNeutral.Dark.surfaceMuted,
    onTertiaryContainer = AstryxNeutral.Dark.textPrimary,
    error = AstryxNeutral.Dark.textError,
    onError = AstryxNeutral.Dark.background,
    errorContainer = AstryxNeutral.Dark.errorMuted,
    onErrorContainer = AstryxNeutral.Dark.textError,
    background = AstryxNeutral.Dark.background,
    onBackground = AstryxNeutral.Dark.textPrimary,
    surface = AstryxNeutral.Dark.surface,
    onSurface = AstryxNeutral.Dark.textPrimary,
    surfaceVariant = AstryxNeutral.Dark.surfaceMuted,
    onSurfaceVariant = AstryxNeutral.Dark.textSecondary,
    surfaceContainerLowest = AstryxNeutral.Dark.background,
    surfaceContainerLow = AstryxNeutral.Dark.background,
    surfaceContainer = AstryxNeutral.Dark.surface,
    surfaceContainerHigh = AstryxNeutral.Dark.surfaceMuted,
    surfaceContainerHighest = AstryxNeutral.Dark.borderEmphasized,
    surfaceTint = AstryxNeutral.Dark.accent,
    inverseSurface = AstryxNeutral.Dark.textPrimary,
    inverseOnSurface = AstryxNeutral.Dark.background,
    outline = AstryxNeutral.Dark.borderEmphasized,
    outlineVariant = AstryxNeutral.Dark.border,
    scrim = Color(0xFF000000)
)

private val LightScheme = lightColorScheme(
    primary = AstryxNeutral.Light.accent,
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = AstryxNeutral.Light.accentMuted,
    onPrimaryContainer = AstryxNeutral.Light.textPrimary,
    secondary = AstryxNeutral.Light.textSecondary,
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = AstryxNeutral.Light.surfaceMuted,
    onSecondaryContainer = AstryxNeutral.Light.textPrimary,
    tertiary = AstryxNeutral.Light.accentMuted,
    onTertiary = AstryxNeutral.Light.textPrimary,
    tertiaryContainer = AstryxNeutral.Light.surfaceMuted,
    onTertiaryContainer = AstryxNeutral.Light.textPrimary,
    error = AstryxNeutral.Light.textError,
    onError = Color(0xFFFFFFFF),
    errorContainer = AstryxNeutral.Light.errorMuted,
    onErrorContainer = AstryxNeutral.Light.textError,
    background = AstryxNeutral.Light.background,
    onBackground = AstryxNeutral.Light.textPrimary,
    surface = AstryxNeutral.Light.surface,
    onSurface = AstryxNeutral.Light.textPrimary,
    surfaceVariant = AstryxNeutral.Light.surfaceMuted,
    onSurfaceVariant = AstryxNeutral.Light.textSecondary,
    surfaceContainerLowest = AstryxNeutral.Light.surface,
    surfaceContainerLow = AstryxNeutral.Light.background,
    surfaceContainer = AstryxNeutral.Light.surfaceMuted,
    surfaceContainerHigh = AstryxNeutral.Light.accentMuted,
    surfaceContainerHighest = AstryxNeutral.Light.borderEmphasized,
    surfaceTint = AstryxNeutral.Light.accent,
    inverseSurface = AstryxNeutral.Light.accent,
    inverseOnSurface = Color(0xFFFFFFFF),
    outline = AstryxNeutral.Light.borderEmphasized,
    outlineVariant = AstryxNeutral.Light.border,
    scrim = Color(0xFF000000)
)

@Composable
fun FrameScopeTheme(
    themeMode: ThemeMode = ThemeMode.SYSTEM,
    dynamicColor: Boolean = false,
    motionEnabled: Boolean = true,
    content: @Composable () -> Unit
) {
    val dark = when (themeMode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
    val context = LocalContext.current
    val colors = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
            if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        dark -> DarkScheme
        else -> LightScheme
    }
    MaterialTheme(
        colorScheme = colors,
        typography = FrameScopeTypography,
        shapes = FrameScopeShapes,
        content = {
            // Semantic colours survive a wallpaper change: the meaning of "healthy" cannot
            // depend on the wallpaper the user picked, so only light/dark is swapped.
            androidx.compose.runtime.CompositionLocalProvider(
                LocalStatusColors provides if (dark) DarkStatus else LightStatus,
                LocalMetricColors provides if (dark) DarkMetricColors else LightMetricColors,
                LocalSurfaceColors provides surfaceColors(colors),
                LocalMotionEnabled provides motionEnabled,
                content = content
            )
        }
    )
}
