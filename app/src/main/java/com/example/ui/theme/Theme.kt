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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.state.AppThemeMode
import com.example.state.RadarAppState
import com.example.theme.ResolvedRuntimeTheme
import com.example.theme.RuntimeThemeResolver

/**
 * Semantic adaptive color palette for Night (dark), Day (light), and Bandit / Channel 19
 * (Black & Gold) driving modes.
 * All critical alerts and warnings use solid high-contrast badges with pure white text
 * so warnings are effortlessly legible on both dark and bright displays.
 */
@Immutable
data class RadarColorPalette(
    val isDark: Boolean,
    val isBanditMode: Boolean = false,
    val cardBorderWidth: Dp = 1.dp,
    val cardCornerRadius: Dp = 12.dp,
    val canvas: Color,
    val chromeSurface: Color,
    val card: Color,
    val cardElevated: Color,
    val outline: Color,
    val divider: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val textMuted: Color,
    val headerText: Color = textPrimary,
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
    isBanditMode = false,
    cardBorderWidth = 1.dp,
    canvas = CockpitObsidian,
    chromeSurface = CockpitSlate,
    card = CockpitCard,
    cardElevated = CockpitCardElevated,
    outline = CockpitOutline,
    divider = CockpitDivider,
    textPrimary = TextPrimary,
    textSecondary = TextSecondary,
    textMuted = TextMuted,
    headerText = TextPrimary,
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
    isBanditMode = false,
    cardBorderWidth = 1.dp,
    canvas = DaylightCanvas,
    chromeSurface = DaylightSurface,
    card = DaylightCard,
    cardElevated = DaylightCardElevated,
    outline = DaylightOutline,
    divider = DaylightDivider,
    textPrimary = DaylightTextPrimary,
    textSecondary = DaylightTextSecondary,
    textMuted = DaylightTextMuted,
    headerText = DaylightTextPrimary,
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

val BanditRadarColors = RadarColorPalette(
    isDark = true,
    isBanditMode = true,
    cardBorderWidth = 2.5.dp,
    canvas = BanditGlossBlack,
    chromeSurface = BanditGlossBlack,
    card = BanditDeepCharcoal,
    cardElevated = BanditCharcoalElevated,
    outline = BanditMetallicGold,
    divider = BanditGoldDivider,
    textPrimary = TextPrimary,
    textSecondary = BanditWarmGoldSecondary,
    textMuted = BanditWarmGoldMuted,
    headerText = BanditWarmGoldHeader,
    accent = BanditMetallicGold,
    accentContainer = BanditGoldContainer,
    onAccentContainer = BanditMetallicGold,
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

private val BanditCockpitColorScheme = darkColorScheme(
    primary = BanditMetallicGold,
    onPrimary = BanditGlossBlack,
    primaryContainer = BanditGoldContainer,
    onPrimaryContainer = BanditMetallicGold,
    secondary = RadarAmber,
    onSecondary = BanditGlossBlack,
    secondaryContainer = WarningBadgeNight,
    onSecondaryContainer = BadgeTextWhite,
    tertiary = SignalEmerald,
    onTertiary = BanditGlossBlack,
    tertiaryContainer = SuccessBadgeSolid,
    onTertiaryContainer = BadgeTextWhite,
    error = DangerBadgeNight,
    onError = BadgeTextWhite,
    errorContainer = DangerBadgeNight,
    onErrorContainer = BadgeTextWhite,
    background = BanditGlossBlack,
    onBackground = TextPrimary,
    surface = BanditGlossBlack,
    onSurface = TextPrimary,
    surfaceVariant = BanditDeepCharcoal,
    onSurfaceVariant = BanditWarmGoldSecondary,
    surfaceContainerLowest = BanditGlossBlack,
    surfaceContainerLow = BanditDeepCharcoal,
    surfaceContainer = BanditDeepCharcoal,
    surfaceContainerHigh = BanditCharcoalElevated,
    surfaceContainerHighest = BanditGoldContainer,
    outline = BanditMetallicGold,
    outlineVariant = BanditGoldDivider
)

private val CockpitShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(22.dp)
)

private fun buildThemeShapes(cornerRadiusDp: Int): Shapes {
    val r = cornerRadiusDp.coerceIn(4, 20)
    return Shapes(
        small = RoundedCornerShape((r - 2).coerceAtLeast(4).dp),
        medium = RoundedCornerShape(r.dp),
        large = RoundedCornerShape((r + 4).coerceAtMost(24).dp)
    )
}

private fun darkenForDayLegibility(color: Color): Color {
    return if (color.luminance() > 0.45f) {
        lerp(color, Color(0xFF0F172A), 0.48f)
    } else {
        color
    }
}

private fun buildCustomDarkPalette(runtime: ResolvedRuntimeTheme): RadarColorPalette {
    val bg = Color(runtime.backgroundArgb)
    val card = Color(runtime.cardSurfaceArgb)
    val cardElevated = lerp(card, Color.White, 0.06f)
    val chromeSurface = lerp(bg, card, 0.45f)
    val border = Color(runtime.borderArgb)
    val divider = lerp(card, border, 0.55f)
    val accent = Color(runtime.headerAccentArgb)
    val accentContainer = lerp(card, accent, 0.22f)
    // Strictly preserve protected tactical safety colors (danger/warning/success badges & accents).
    return NightRadarColors.copy(
        isDark = true,
        isBanditMode = false,
        cardBorderWidth = runtime.borderWidthDp.dp,
        cardCornerRadius = runtime.cornerRadiusDp.dp,
        canvas = bg,
        chromeSurface = chromeSurface,
        card = card,
        cardElevated = cardElevated,
        outline = border,
        divider = divider,
        headerText = accent,
        accent = accent,
        accentContainer = accentContainer,
        onAccentContainer = accent
    )
}

private fun buildCustomDayFallbackPalette(runtime: ResolvedRuntimeTheme): RadarColorPalette {
    // Glare-safe Day fallback: preserve crisp light canvas/cards & dark text while retaining
    // readable theme accent, border thickness, and corner geometry.
    val dayAccent = darkenForDayLegibility(Color(runtime.headerAccentArgb))
    val dayAccentContainer = lerp(DaylightCard, dayAccent, 0.14f)
    val dayOutline = lerp(DaylightOutline, dayAccent, 0.35f)
    return DayRadarColors.copy(
        isDark = false,
        isBanditMode = false,
        cardBorderWidth = runtime.borderWidthDp.dp,
        cardCornerRadius = runtime.cornerRadiusDp.dp,
        outline = dayOutline,
        headerText = dayAccent,
        accent = dayAccent,
        accentContainer = dayAccentContainer,
        onAccentContainer = dayAccent
    )
}

private fun buildCustomDarkColorScheme(runtime: ResolvedRuntimeTheme) = DarkCockpitColorScheme.copy(
    primary = Color(runtime.headerAccentArgb),
    onPrimary = if (Color(runtime.headerAccentArgb).luminance() > 0.5f) {
        Color(0xFF090E18)
    } else {
        BadgeTextWhite
    },
    primaryContainer = lerp(Color(runtime.cardSurfaceArgb), Color(runtime.headerAccentArgb), 0.22f),
    onPrimaryContainer = TextPrimary,
    background = Color(runtime.backgroundArgb),
    surface = lerp(Color(runtime.backgroundArgb), Color(runtime.cardSurfaceArgb), 0.45f),
    surfaceVariant = Color(runtime.cardSurfaceArgb),
    surfaceContainerLowest = Color(runtime.backgroundArgb),
    surfaceContainerLow = lerp(Color(runtime.backgroundArgb), Color(runtime.cardSurfaceArgb), 0.45f),
    surfaceContainer = Color(runtime.cardSurfaceArgb),
    surfaceContainerHigh = lerp(Color(runtime.cardSurfaceArgb), Color.White, 0.06f),
    surfaceContainerHighest = Color(runtime.borderArgb),
    outline = Color(runtime.borderArgb),
    outlineVariant = lerp(Color(runtime.cardSurfaceArgb), Color(runtime.borderArgb), 0.55f)
)

private fun buildCustomDayFallbackColorScheme(runtime: ResolvedRuntimeTheme): androidx.compose.material3.ColorScheme {
    val dayAccent = darkenForDayLegibility(Color(runtime.headerAccentArgb))
    val dayAccentContainer = lerp(DaylightCard, dayAccent, 0.14f)
    val dayOutline = lerp(DaylightOutline, dayAccent, 0.35f)
    return LightDaylightColorScheme.copy(
        primary = dayAccent,
        onPrimary = BadgeTextWhite,
        primaryContainer = dayAccentContainer,
        onPrimaryContainer = DaylightTextPrimary,
        outline = dayOutline
    )
}

@Composable
fun resolveDarkTheme(appThemeMode: AppThemeMode, banditModeEnabled: Boolean = false): Boolean {
    if (banditModeEnabled) return true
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
    banditModeEnabled: Boolean = RadarAppState.banditModeEnabled.collectAsState().value,
    content: @Composable () -> Unit
) {
    val driverMode = RadarAppState.driverMode.collectAsState().value
    val cockpitThemeState = RadarAppState.cockpitThemeState.collectAsState().value
    val runtimeTheme = remember(driverMode, banditModeEnabled, cockpitThemeState) {
        RuntimeThemeResolver.resolve(
            driverMode = driverMode,
            banditModeEnabled = banditModeEnabled,
            themeState = cockpitThemeState
        )
    }

    val isDark = resolveDarkTheme(appThemeMode, runtimeTheme.isBanditOverride)
    val radarColors = remember(runtimeTheme, isDark) {
        when {
            runtimeTheme.isBanditOverride -> BanditRadarColors
            runtimeTheme.isCustomOrNonDefaultActive && isDark -> buildCustomDarkPalette(runtimeTheme)
            runtimeTheme.isCustomOrNonDefaultActive -> buildCustomDayFallbackPalette(runtimeTheme)
            isDark -> NightRadarColors
            else -> DayRadarColors
        }
    }
    val colorScheme = remember(runtimeTheme, isDark) {
        when {
            runtimeTheme.isBanditOverride -> BanditCockpitColorScheme
            runtimeTheme.isCustomOrNonDefaultActive && isDark -> buildCustomDarkColorScheme(runtimeTheme)
            runtimeTheme.isCustomOrNonDefaultActive -> buildCustomDayFallbackColorScheme(runtimeTheme)
            isDark -> DarkCockpitColorScheme
            else -> LightDaylightColorScheme
        }
    }
    val typography = remember(runtimeTheme) {
        if (!runtimeTheme.isBanditOverride && runtimeTheme.isCustomOrNonDefaultActive) {
            buildCockpitTypography(
                headerFont = runtimeTheme.spec.ui.headerFont,
                telemetryFont = runtimeTheme.spec.ui.telemetryFont
            )
        } else {
            RadarHudTypography
        }
    }
    val shapes = remember(runtimeTheme) {
        if (!runtimeTheme.isBanditOverride && runtimeTheme.isCustomOrNonDefaultActive) {
            buildThemeShapes(runtimeTheme.cornerRadiusDp)
        } else {
            CockpitShapes
        }
    }

    CompositionLocalProvider(LocalRadarColors provides radarColors) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = typography,
            shapes = shapes,
            content = content
        )
    }
}
