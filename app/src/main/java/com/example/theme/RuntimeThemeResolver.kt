package com.example.theme

import com.example.state.DriverMode
import com.example.state.RadarAppState

/**
 * Single immutable ephemeral runtime theme snapshot consumed by Phone Compose UI,
 * Phone & Android Auto maps, Android Auto HUD views, telemetry gauges, and alert audio.
 *
 * Precedence: Bandit Mode > active Settings Theme (in ENTHUSIAST mode) > Default.
 * Never mutates saved Garage [com.example.state.VehicleProfile] records or Performance avatars.
 */
data class ResolvedRuntimeTheme(
    val isBanditOverride: Boolean,
    val isCustomOrNonDefaultActive: Boolean,
    val spec: CockpitThemeSpec,
    val activeSwatchIndex: Int,
    val activeSwatch: ThemeColorSwatch?,
    val themeAudioCuesEnabled: Boolean,
    val pitWallPreferences: PitWallPreferences = PitWallPreferences()
) {
    val backgroundArgb: Int
        get() = ThemeColorUtils.parseArgb(spec.ui.backgroundColor, DEFAULT_BG_ARGB)

    val cardSurfaceArgb: Int
        get() = ThemeColorUtils.parseArgb(spec.ui.cardSurfaceColor, DEFAULT_CARD_ARGB)

    val borderArgb: Int
        get() = ThemeColorUtils.parseArgb(spec.ui.borderColor, DEFAULT_BORDER_ARGB)

    val headerAccentArgb: Int
        get() = ThemeColorUtils.parseArgb(spec.ui.headerAccentColor, DEFAULT_ACCENT_ARGB)

    val routeColorArgb: Int
        get() = spec.ui.routeColorPreset.argb

    val gForceTrailArgb: Int
        get() = ThemeColorUtils.parseArgb(spec.ui.gauges.gForceTrailColor, DEFAULT_ACCENT_ARGB)

    val altimeterLineArgb: Int
        get() = ThemeColorUtils.parseArgb(spec.ui.gauges.altimeterLineColor, DEFAULT_ACCENT_ARGB)

    val altimeterFillArgb: Int
        get() = ThemeColorUtils.parseArgb(spec.ui.gauges.altimeterFillColor, DEFAULT_ALTIMETER_FILL_ARGB)

    val alertFlashArgb: Int
        get() = ThemeColorUtils.parseArgb(spec.vehicle.alertFlashColor, DEFAULT_ACCENT_ARGB)

    val borderWidthDp: Float
        get() = spec.ui.borderWidthDp

    val cornerRadiusDp: Int
        get() = spec.ui.cornerRadiusDp

    val sessionCardTitle: String
        get() = spec.labels.sessionCardTitle

    val hasCustomVehicleArtwork: Boolean
        get() = !isBanditOverride &&
            isCustomOrNonDefaultActive &&
            !spec.isBuiltIn &&
            (spec.vehicle.resolveAssetForSwatch(activeSwatchIndex) != null || spec.vehicle.layers.base != null)

    /**
     * True when the built-in **Pit Wall** theme is active in `ENTHUSIAST` mode (with Bandit Mode OFF)
     * AND [PitWallPreferences.pitWallCarAvatarEnabled] is enabled.
     *
     * When `pitWallCarAvatarEnabled == false`, the Racing Red HUD + Pit Radio cues remain active while
     * the map renders the user's normal Garage [com.example.state.VehicleProfile].
     */
    val isPitWallVectorAvatarActive: Boolean
        get() = !isBanditOverride &&
            isCustomOrNonDefaultActive &&
            spec.id == CockpitThemeSpec.PIT_WALL_THEME_ID &&
            pitWallPreferences.pitWallCarAvatarEnabled

    val signature: String
        get() = buildString {
            append(if (isBanditOverride) "bandit" else spec.id)
            append(':')
            append(spec.version)
            append(':')
            append(activeSwatchIndex)
            append(':')
            append(if (isCustomOrNonDefaultActive) '1' else '0')
            append(':')
            append(if (themeAudioCuesEnabled) '1' else '0')
            if (!isBanditOverride && isCustomOrNonDefaultActive && spec.id == CockpitThemeSpec.PIT_WALL_THEME_ID) {
                append(':')
                append(pitWallPreferences.renderSignature)
            }
        }

    companion object {
        private const val DEFAULT_BG_ARGB = 0xFF090E18.toInt()
        private const val DEFAULT_CARD_ARGB = 0xFF161F30.toInt()
        private const val DEFAULT_BORDER_ARGB = 0xFF2B3952.toInt()
        private const val DEFAULT_ACCENT_ARGB = 0xFF00E5FF.toInt()
        private const val DEFAULT_ALTIMETER_FILL_ARGB = 0x3300E5FF

        val DEFAULT = ResolvedRuntimeTheme(
            isBanditOverride = false,
            isCustomOrNonDefaultActive = false,
            spec = CockpitThemeSpec.DEFAULT,
            activeSwatchIndex = 0,
            activeSwatch = null,
            themeAudioCuesEnabled = true,
            pitWallPreferences = PitWallPreferences()
        )
    }
}

object RuntimeThemeResolver {

    /**
     * Resolves the effective ephemeral runtime theme according to strict precedence:
     * 1. Bandit Mode (highest priority, forces Channel 19 styling until exited)
     * 2. Active Settings Theme (only when [driverMode] == [DriverMode.ENTHUSIAST])
     * 3. Default theme (fallback and STANDARD mode suppression without deleting saved themes)
     *
     * Vehicle Map Avatar Precedence:
     * `Bandit` > `Custom .zip PNG` > `Pit Wall Vector Race Car` (when `Pit Wall` active + `ENTHUSIAST` + `pitWallCarAvatarEnabled`) > `Garage VehicleProfile`.
     */
    fun resolve(
        driverMode: DriverMode = RadarAppState.driverMode.value,
        banditModeEnabled: Boolean = RadarAppState.banditModeEnabled.value,
        themeState: CockpitThemeState = RadarAppState.cockpitThemeState.value,
        pitWallPreferences: PitWallPreferences = RadarAppState.pitWallPreferences.value
    ): ResolvedRuntimeTheme {
        val normalizedPitWall = pitWallPreferences.normalized()
        if (banditModeEnabled) {
            return ResolvedRuntimeTheme(
                isBanditOverride = true,
                isCustomOrNonDefaultActive = false,
                spec = CockpitThemeSpec.DEFAULT,
                activeSwatchIndex = 0,
                activeSwatch = null,
                themeAudioCuesEnabled = themeState.themeAudioCuesEnabled,
                pitWallPreferences = normalizedPitWall
            )
        }

        if (driverMode != DriverMode.ENTHUSIAST) {
            return ResolvedRuntimeTheme(
                isBanditOverride = false,
                isCustomOrNonDefaultActive = false,
                spec = CockpitThemeSpec.DEFAULT,
                activeSwatchIndex = 0,
                activeSwatch = null,
                themeAudioCuesEnabled = themeState.themeAudioCuesEnabled,
                pitWallPreferences = normalizedPitWall
            )
        }

        val active = themeState.activeTheme
        val isNonDefault = active.id != CockpitThemeSpec.DEFAULT_THEME_ID
        val swatchIndex = if (isNonDefault) themeState.selectedSwatchIndexFor(active.id) else 0
        val swatch = if (isNonDefault) active.vehicle.colorSwatches.getOrNull(swatchIndex) else null

        return ResolvedRuntimeTheme(
            isBanditOverride = false,
            isCustomOrNonDefaultActive = isNonDefault,
            spec = active,
            activeSwatchIndex = swatchIndex,
            activeSwatch = swatch,
            themeAudioCuesEnabled = themeState.themeAudioCuesEnabled,
            pitWallPreferences = normalizedPitWall
        )
    }

    fun current(): ResolvedRuntimeTheme = resolve()
}
