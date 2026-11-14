package com.example.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp

private val CockpitColorScheme = darkColorScheme(
    primary = ElectricCyan,
    onPrimary = CockpitObsidian,
    primaryContainer = ElectricCyanDim,
    onPrimaryContainer = ElectricCyan,
    secondary = RadarAmber,
    onSecondary = CockpitObsidian,
    secondaryContainer = RadarAmberDim,
    onSecondaryContainer = RadarAmber,
    tertiary = SignalEmerald,
    onTertiary = CockpitObsidian,
    tertiaryContainer = SignalEmeraldDim,
    onTertiaryContainer = SignalEmerald,
    error = LaserCrimson,
    onError = TextPrimary,
    errorContainer = LaserCrimsonDim,
    onErrorContainer = LaserCrimson,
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

private val CockpitShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(22.dp)
)

@Composable
fun RadarHudTheme(
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = CockpitColorScheme,
        typography = RadarHudTypography,
        shapes = CockpitShapes,
        content = content
    )
}
