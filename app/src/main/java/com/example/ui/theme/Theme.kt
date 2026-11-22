package com.example.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.example.state.AppThemeMode

/**
 * Semantic adaptive color palette for both Night (dark) and Day (light) driving modes.
 * All critical alerts and warnings use solid high-contrast badges with pure white text
 * so warnings are effortlessly legible on both dark and bright displays.
 */
@Immutable
data class RadarColorPalette(
    val isDark: Boolean,
    val canvas: Color,
    val chromeSurface: Color,
    val card: Color,
    val cardElevated: Color,
    val outline: Color,
    val divider: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val textMuted: Color,
    val accent: Color,
    val accentContainer: Color,
    val onAccentContainer: Color,
    val dangerBg: Color,
    val onDanger: Color,
    val warningBg: Color,
    val onWarning: Color,
    val successBg: Color,
    val onSuccess: Color,
    val infoBg: Color,
    val onInfo: Color,
    val successAccent: Color,
    val warningAccent: Color,
    val dangerAccent: Color
)

val NightRadarColors = RadarColorPalette(
    isDark = true,
    canvas = CockpitObsidian,
    chromeSurface = CockpitSlate,
    card = CockpitCard,
    cardElevated = CockpitCardElevated,
    outline = CockpitOutline,
    divider = CockpitDivider,
    textPrimary = TextPrimary,
    textSecondary = TextSecondary,
    textMuted = TextMuted,
    accent = ElectricCyan,
    accentContainer = ElectricCyanDim,
    onAccentContainer = ElectricCyan,
    dangerBg = DangerBadgeNight,
    onDanger = BadgeTextWhite,
    warningBg = WarningBadgeNight,
    onWarning = BadgeTextWhite,
    successBg = SuccessBadgeSolid,
    onSuccess = BadgeTextWhite,
    infoBg = InfoBadgeSolid,
    onInfo = BadgeTextWhite,
    successAccent = SignalEmerald,
    warningAccent = RadarAmber,
    dangerAccent = LaserCrimson
)

val DayRadarColors = RadarColorPalette(
    isDark = false,
    canvas = DaylightCanvas,
    chromeSurface = DaylightSurface,
    card = DaylightCard,
    cardElevated = DaylightCardElevated,
    outline = DaylightOutline,
    divider = DaylightDivider,
    textPrimary = DaylightTextPrimary,
    textSecondary = DaylightTextSecondary,
    textMuted = DaylightTextMuted,
    accent = DaylightCyan,
    accentContainer = DaylightCyanContainer,
    onAccentContainer = DaylightCyan,
    dangerBg = DangerBadgeDay,
    onDanger = BadgeTextWhite,
    warningBg = WarningBadgeDay,
    onWarning = BadgeTextWhite,
    successBg = SuccessBadgeSolid,
    onSuccess = BadgeTextWhite,
    infoBg = InfoBadgeSolid,
    onInfo = BadgeTextWhite,
    successAccent = DaylightEmerald,
    warningAccent = WarningBadgeDay,
    dangerAccent = DangerBadgeDay
)

val LocalRadarColors = staticCompositionLocalOf { NightRadarColors }

object RadarTheme {
    val colors: RadarColorPalette
        @Composable
        get() = LocalRadarColors.current
}

private val DarkCockpitColorScheme = darkColorScheme(
    primary = ElectricCyan,
    onPrimary = CockpitObsidian,
    primaryContainer = ElectricCyanDim,
    onPrimaryContainer = TextPrimary,
    secondary = RadarAmber,
    onSecondary = CockpitObsidian,
    secondaryContainer = WarningBadgeNight,
    onSecondaryContainer = BadgeTextWhite,
    tertiary = SignalEmerald,
    onTertiary = CockpitObsidian,
    tertiaryContainer = SuccessBadgeSolid,
    onTertiaryContainer = BadgeTextWhite,
    error = DangerBadgeNight,
    onError = BadgeTextWhite,
    errorContainer = DangerBadgeNight,
    onErrorContainer = BadgeTextWhite,
    background = CockpitObsidian,
    onBackground = TextPrimary,
    surface = CockpitSlate,
    onSurface = TextPrimary,
    surfaceVariant = CockpitCard,
    onSurfaceVariant = TextSecondary,
    surfaceContainerLowest = CockpitObsidian,
    surfaceContainerLow = CockpitSlate,
    surfaceContainer = CockpitCard,
    surfaceContainerHigh = CockpitCardElevated,
    surfaceContainerHighest = CockpitOutline,
    outline = CockpitOutline,
    outlineVariant = CockpitDivider
)

private val LightDaylightColorScheme = lightColorScheme(
    primary = DaylightCyan,
    onPrimary = BadgeTextWhite,
    primaryContainer = DaylightCyanContainer,
    onPrimaryContainer = DaylightTextPrimary,
    secondary = WarningBadgeDay,
    onSecondary = BadgeTextWhite,
    secondaryContainer = WarningBadgeDay,
    onSecondaryContainer = BadgeTextWhite,
    tertiary = DaylightEmerald,
    onTertiary = BadgeTextWhite,
    tertiaryContainer = DaylightEmeraldContainer,
    onTertiaryContainer = DaylightTextPrimary,
    error = DangerBadgeDay,
    onError = BadgeTextWhite,
    errorContainer = DangerBadgeDay,
    onErrorContainer = BadgeTextWhite,
    background = DaylightCanvas,
    onBackground = DaylightTextPrimary,
    surface = DaylightSurface,
    onSurface = DaylightTextPrimary,
    surfaceVariant = DaylightCardElevated,
    onSurfaceVariant = DaylightTextSecondary,
    surfaceContainerLowest = DaylightSurface,
    surfaceContainerLow = DaylightCanvas,
    surfaceContainer = DaylightCard,
    surfaceContainerHigh = DaylightCardElevated,
    surfaceContainerHighest = DaylightOutline,
    outline = DaylightOutline,
    outlineVariant = DaylightDivider
)

private val CockpitShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(22.dp)
)

@Composable
fun resolveDarkTheme(appThemeMode: AppThemeMode): Boolean {
    val systemDark = isSystemInDarkTheme()
    return when (appThemeMode) {
        AppThemeMode.SYSTEM -> systemDark
        AppThemeMode.DAY -> false
        AppThemeMode.NIGHT -> true
    }
}

@Composable
fun RadarHudTheme(
    appThemeMode: AppThemeMode = AppThemeMode.SYSTEM,
    content: @Composable () -> Unit
) {
    val isDark = resolveDarkTheme(appThemeMode)
    val radarColors = if (isDark) NightRadarColors else DayRadarColors
    val colorScheme = if (isDark) DarkCockpitColorScheme else LightDaylightColorScheme

    CompositionLocalProvider(LocalRadarColors provides radarColors) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = RadarHudTypography,
            shapes = CockpitShapes,
            content = content
        )
    }
}
