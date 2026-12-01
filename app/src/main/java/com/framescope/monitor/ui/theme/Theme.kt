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
 * Every value has a light and a dark endpoint picked against its own tonal surface.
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
    good = FrameScopePalette.Dark.textSuccess,
    onGood = FrameScopePalette.Dark.background,
    goodContainer = FrameScopePalette.Dark.successMuted,
    onGoodContainer = FrameScopePalette.Dark.textSuccess,
    warn = FrameScopePalette.Dark.textWarning,
    onWarn = FrameScopePalette.Dark.background,
    warnContainer = FrameScopePalette.Dark.warningMuted,
    onWarnContainer = FrameScopePalette.Dark.textWarning,
    critical = FrameScopePalette.Dark.textError,
    onCritical = FrameScopePalette.Dark.background,
    criticalContainer = FrameScopePalette.Dark.errorMuted,
    onCriticalContainer = FrameScopePalette.Dark.textError,
    idle = FrameScopePalette.Dark.textSecondary,
    track = FrameScopePalette.Dark.accentMuted,
    grid = FrameScopePalette.Dark.borderEmphasized,
    gridStrong = FrameScopePalette.Dark.textSecondary
)

private val LightStatus = StatusColors(
    good = FrameScopePalette.Light.textSuccess,
    onGood = Color(0xFFFFFFFF),
    goodContainer = FrameScopePalette.Light.successMuted,
    onGoodContainer = FrameScopePalette.Light.green,
    warn = FrameScopePalette.Light.textWarning,
    onWarn = Color(0xFFFFFFFF),
    warnContainer = FrameScopePalette.Light.warningMuted,
    onWarnContainer = FrameScopePalette.Light.yellow,
    critical = FrameScopePalette.Light.textError,
    onCritical = Color(0xFFFFFFFF),
    criticalContainer = FrameScopePalette.Light.errorMuted,
    onCriticalContainer = FrameScopePalette.Light.red,
    idle = FrameScopePalette.Light.textSecondary,
    track = FrameScopePalette.Light.accentMuted,
    grid = FrameScopePalette.Light.borderEmphasized,
    gridStrong = FrameScopePalette.Light.textSecondary
)

/**
 * The colours of the metrics themselves.
 *
 * A frame rate is green, a frame time is blue, the CPU is violet. These are not
 * "good" and "bad": they tell which line is which when several of them share a
 * chart. Each theme has its own endpoint, but the identity of a line never
 * changes when the phone switches theme.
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
    fps = FrameScopePalette.Dark.green,
    frameTime = FrameScopePalette.Dark.blue,
    cpu = FrameScopePalette.Dark.purple,
    gpu = FrameScopePalette.Dark.teal,
    temperature = FrameScopePalette.Dark.orange,
    ram = FrameScopePalette.Dark.cyan,
    power = FrameScopePalette.Dark.pink,
    battery = FrameScopePalette.Dark.yellow
)

private val LightMetricColors = MetricColors(
    fps = FrameScopePalette.Light.green,
    frameTime = FrameScopePalette.Light.blue,
    cpu = FrameScopePalette.Light.purple,
    gpu = FrameScopePalette.Light.teal,
    temperature = FrameScopePalette.Light.orange,
    ram = FrameScopePalette.Light.cyan,
    power = FrameScopePalette.Light.pink,
    battery = FrameScopePalette.Light.yellow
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

/**
 * The dark scheme: a cool blue primary on near-black tonal steps.
 *
 * Green is never a button colour here, so a green trace still reads as a
 * frame-rate reading rather than as an affirmative action.
 */
private val DarkScheme = darkColorScheme(
    primary = FrameScopePalette.Dark.accent,
    onPrimary = FrameScopePalette.Dark.background,
    primaryContainer = FrameScopePalette.Dark.accentMuted,
    onPrimaryContainer = FrameScopePalette.Dark.textPrimary,
    secondary = FrameScopePalette.Dark.textSecondary,
    onSecondary = FrameScopePalette.Dark.background,
    secondaryContainer = FrameScopePalette.Dark.surfaceMuted,
    onSecondaryContainer = FrameScopePalette.Dark.textPrimary,
    tertiary = FrameScopePalette.Dark.textInfo,
    onTertiary = FrameScopePalette.Dark.background,
    tertiaryContainer = FrameScopePalette.Dark.accentMuted,
    onTertiaryContainer = FrameScopePalette.Dark.textPrimary,
    error = FrameScopePalette.Dark.error,
    onError = FrameScopePalette.Dark.background,
    errorContainer = FrameScopePalette.Dark.errorMuted,
    onErrorContainer = FrameScopePalette.Dark.textError,
    background = FrameScopePalette.Dark.background,
    onBackground = FrameScopePalette.Dark.textPrimary,
    surface = FrameScopePalette.Dark.surface,
    onSurface = FrameScopePalette.Dark.textPrimary,
    surfaceVariant = FrameScopePalette.Dark.surfaceMuted,
    onSurfaceVariant = FrameScopePalette.Dark.textSecondary,
    surfaceContainerLowest = FrameScopePalette.Dark.background,
    surfaceContainerLow = FrameScopePalette.Dark.background,
    surfaceContainer = FrameScopePalette.Dark.surface,
    surfaceContainerHigh = FrameScopePalette.Dark.surfaceMuted,
    surfaceContainerHighest = FrameScopePalette.Dark.surfaceRaised,
    surfaceTint = FrameScopePalette.Dark.accent,
    inverseSurface = FrameScopePalette.Dark.textPrimary,
    inverseOnSurface = FrameScopePalette.Dark.background,
    outline = FrameScopePalette.Dark.borderEmphasized,
    outlineVariant = FrameScopePalette.Dark.border,
    scrim = Color(0xFF000000)
)

/** The same tonal instrument case in daylight. */
private val LightScheme = lightColorScheme(
    primary = FrameScopePalette.Light.accent,
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = FrameScopePalette.Light.accentMuted,
    onPrimaryContainer = FrameScopePalette.Light.textPrimary,
    secondary = FrameScopePalette.Light.textSecondary,
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = FrameScopePalette.Light.surfaceMuted,
    onSecondaryContainer = FrameScopePalette.Light.textPrimary,
    tertiary = FrameScopePalette.Light.textInfo,
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = FrameScopePalette.Light.accentMuted,
    onTertiaryContainer = FrameScopePalette.Light.textPrimary,
    error = FrameScopePalette.Light.error,
    onError = Color(0xFFFFFFFF),
    errorContainer = FrameScopePalette.Light.errorMuted,
    onErrorContainer = FrameScopePalette.Light.textError,
    background = FrameScopePalette.Light.background,
    onBackground = FrameScopePalette.Light.textPrimary,
    surface = FrameScopePalette.Light.surface,
    onSurface = FrameScopePalette.Light.textPrimary,
    surfaceVariant = FrameScopePalette.Light.surfaceMuted,
    onSurfaceVariant = FrameScopePalette.Light.textSecondary,
    surfaceContainerLowest = FrameScopePalette.Light.surface,
    surfaceContainerLow = FrameScopePalette.Light.background,
    surfaceContainer = FrameScopePalette.Light.surfaceMuted,
    surfaceContainerHigh = FrameScopePalette.Light.accentMuted,
    surfaceContainerHighest = FrameScopePalette.Light.surfaceRaised,
    surfaceTint = FrameScopePalette.Light.accent,
    inverseSurface = FrameScopePalette.Light.accent,
    inverseOnSurface = Color(0xFFFFFFFF),
    outline = FrameScopePalette.Light.textSecondary,
    outlineVariant = FrameScopePalette.Light.borderEmphasized,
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
