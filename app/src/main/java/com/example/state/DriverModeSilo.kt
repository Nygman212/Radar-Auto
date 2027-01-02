package com.example.state

import com.example.service.DrivingEnvironmentMode
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Phase 7 dedicated Driver Mode silo.
 *
 * Isolates all Enthusiast vs. Standard driver mode state, safe v34->v35 upgrade defaults,
 * independent profile snapshot serialization (`enthusiastProfile` and `standardProfile`),
 * non-destructive mode switching logic, and tiered UI visibility rules in one central module.
 */
enum class DriverMode(
    val label: String,
    val shortLabel: String,
    val subtitle: String
) {
    ENTHUSIAST(
        label = "Enthusiast",
        shortLabel = "Enthusiast",
        subtitle = "Full telemetry, HUD gauges & granular radar/BSM controls"
    ),
    STANDARD(
        label = "Standard",
        shortLabel = "Standard",
        subtitle = "Streamlined everyday HUD with calm gauge & alert defaults"
    );

    companion object {
        /** Existing installs upgrading from v34 default to ENTHUSIAST so current settings and tabs remain unchanged. */
        val DEFAULT_UPGRADE_MODE: DriverMode = ENTHUSIAST

        fun fromStorageName(raw: String?): DriverMode {
            val cleaned = raw?.trim().orEmpty()
            if (cleaned.isEmpty()) return DEFAULT_UPGRADE_MODE
            return entries.firstOrNull { it.name.equals(cleaned, ignoreCase = true) }
                ?: DEFAULT_UPGRADE_MODE
        }
    }
}

/**
 * Immutable snapshot container holding the active [DriverMode] UI complexity level alongside
 * the unified shared [RadarHudSettings] state (mirrored into [enthusiastProfile] and
 * [standardProfile] for source compatibility with pre-Option-A callers).
 */
data class DriverModeProfilesState(
    val activeMode: DriverMode = DriverMode.DEFAULT_UPGRADE_MODE,
    val enthusiastProfile: RadarHudSettings = RadarHudSettings(),
    val standardProfile: RadarHudSettings = DriverModeSilo.createDefaultStandardProfile()
) {
    val unifiedSettings: RadarHudSettings
        get() = profileFor(activeMode)

    fun profileFor(mode: DriverMode): RadarHudSettings = when (mode) {
        DriverMode.ENTHUSIAST -> enthusiastProfile
        DriverMode.STANDARD -> standardProfile
    }
}

/**
 * Tri-state visual & behavioral status for combined Standard-mode master toggles under
 * Option A unified shared settings:
 * - [OFF]: Feature group is disabled (any saved custom Enthusiast values are retained for restore).
 * - [ON]: Feature group is active using Standard preset defaults.
 * - [CUSTOM]: Feature group is active with custom Enthusiast tuning (muted/amber indicator in Standard UI).
 */
enum class StandardMasterToggleState {
    OFF,
    ON,
    CUSTOM
}

/**
 * Result of a non-destructive Standard master toggle tap (`Custom -> OFF -> restores Custom`).
 */
data class StandardMasterToggleCycleResult<T>(
    val nextState: StandardMasterToggleState,
    val nextValue: T,
    val retainedCustomValue: T?
)

/**
 * Effective corridor and polling parameters resolved for the active [DriverMode] and
 * [DrivingEnvironmentMode] without mutating stored `enthusiastProfile` custom preferences.
 */
data class EffectiveCorridorParameters(
    val lookaheadMiles: Double,
    val alertThresholdMiles: Double,
    val corridorWidthMeters: Double,
    val sabrePollingIntervalSec: Int
)

/**
 * Effective pre-gate turn lookahead and compound turn gap (`THEN`) tolerances resolved for
 * the active [DriverMode] without overwriting stored `enthusiastProfile` preferences.
 */
data class EffectiveTurnPreviewTolerances(
    val highwayPreGateLookaheadMiles: Float = DriverModeSilo.STANDARD_LOCKED_HIGHWAY_PRE_GATE_LOOKAHEAD_MILES,
    val cityPreGateLookaheadMiles: Float = DriverModeSilo.STANDARD_LOCKED_CITY_PRE_GATE_LOOKAHEAD_MILES,
    val highwayCompoundTurnGapMiles: Float = DriverModeSilo.STANDARD_LOCKED_HIGHWAY_COMPOUND_TURN_GAP_MILES,
    val cityCompoundTurnGapMiles: Float = DriverModeSilo.STANDARD_LOCKED_CITY_COMPOUND_TURN_GAP_MILES
)

/**
 * Active heading-gated GPS lockout zone cue displayed when driving in `STANDALONE_GPS` mode
 * (no BLE detector connected, e.g. standalone Uniden R7) inside a known false-alert zone.
 */
data class StandaloneLockoutCue(
    val zoneId: String,
    val band: RadarBand,
    val frequencyGhz: Double? = null,
    val roadName: String = "",
    val radiusMeters: Double = 120.0,
    val distanceMeters: Double = 0.0,
    val bearingDeg: Double? = null
)

/**
 * Centralized Phase 7 UI & control-tier visibility policy for [DriverMode.ENTHUSIAST] vs. [DriverMode.STANDARD].
 *
 * Note: `Diagnostics` visibility is intentionally excluded from this policy so Phase 6's 7-tap
 * `diagnosticsUnlocked` state controls Diagnostics independently in both Standard and Enthusiast modes.
 */
data class DriverModeUiPolicy(
    val mode: DriverMode,
    val showPerformanceTab: Boolean,
    val showAdvancedTelemetryControls: Boolean,
    val showGranularNavigationSliders: Boolean,
    val showGranularAudioSlidersAndPreviews: Boolean,
    val showGranularCorridorSliders: Boolean,
    val showFullBsmManufacturerDrawerAndLockoutSliders: Boolean,
    val showMicroTripSlidersAndSimulators: Boolean,
    val showCorridorFiltersCard: Boolean = mode == DriverMode.ENTHUSIAST,
    val showTurnPreviewTimingCards: Boolean = mode == DriverMode.ENTHUSIAST,
    val showCityHighwaySpeedTriggerSliders: Boolean = mode == DriverMode.ENTHUSIAST,
    val showCockpitBandBogeyDeepDive: Boolean = mode == DriverMode.ENTHUSIAST,
    val showCockpitSpeedSourceDiagnosticsCaption: Boolean = mode == DriverMode.ENTHUSIAST,
    val showTechnicalRadarFrequencyDetails: Boolean = mode == DriverMode.ENTHUSIAST,
    val showSessionBandHitCounterBadges: Boolean = mode == DriverMode.ENTHUSIAST,
    val showAmbientMapLockoutRings: Boolean = mode == DriverMode.ENTHUSIAST
) {
    val isStandardMode: Boolean
        get() = mode == DriverMode.STANDARD

    val isEnthusiastMode: Boolean
        get() = mode == DriverMode.ENTHUSIAST
}

object DriverModeSilo {

    const val DEFAULT_STANDARD_XK_AUTO_MUTE_SEC: Int = 4
    const val DEFAULT_STANDARD_KA_AUTO_MUTE_SEC: Int = 10
    const val DEFAULT_STANDARD_LOW_SPEED_QUIET_MPH: Int = 25

    /** Locked `STANDARD` mode speed-adaptive hysteresis thresholds (`>= 55 mph` sustained 3s -> Highway; `<= 38 mph` -> City). */
    const val STANDARD_LOCKED_HIGHWAY_MIN_MPH: Int = 55
    const val STANDARD_LOCKED_CITY_MAX_MPH: Int = 38
    const val STANDARD_HIGHWAY_SUSTAINED_DWELL_MS: Long = 3_000L

    const val STANDARD_HIGHWAY_LOOKAHEAD_MILES: Double = 6.0
    const val STANDARD_HIGHWAY_ALERT_THRESHOLD_MILES: Double = 1.5
    const val STANDARD_HIGHWAY_CORRIDOR_WIDTH_METERS: Double = 45.0
    const val STANDARD_HIGHWAY_SABRE_POLL_SEC: Int = 15

    const val STANDARD_CITY_LOOKAHEAD_MILES: Double = 2.5
    const val STANDARD_CITY_ALERT_THRESHOLD_MILES: Double = 0.8
    const val STANDARD_CITY_CORRIDOR_WIDTH_METERS: Double = 30.0
    const val STANDARD_CITY_SABRE_POLL_SEC: Int = 25

    /** JSON-safe sentinel for Turn Preview Timing "Always" mode (`-1f`). */
    const val TURN_PREVIEW_ALWAYS: Float = RadarHudSettings.TURN_PREVIEW_ALWAYS

    /** Locked `STANDARD` mode turn pre-gate lookahead and compound turn gap (`THEN`) defaults (`Always`). */
    const val STANDARD_LOCKED_HIGHWAY_PRE_GATE_LOOKAHEAD_MILES: Float = TURN_PREVIEW_ALWAYS
    const val STANDARD_LOCKED_CITY_PRE_GATE_LOOKAHEAD_MILES: Float = TURN_PREVIEW_ALWAYS
    const val STANDARD_LOCKED_HIGHWAY_COMPOUND_TURN_GAP_MILES: Float = TURN_PREVIEW_ALWAYS
    const val STANDARD_LOCKED_CITY_COMPOUND_TURN_GAP_MILES: Float = TURN_PREVIEW_ALWAYS

    /** Locked `STANDARD` mode runtime defaults for lockout geometry and IO Ka ghost tail duration. */
    const val STANDARD_DEFAULT_LOCKOUT_RADIUS_METERS: Int = 150
    const val STANDARD_DEFAULT_LOCKOUT_HEADING_CONE_DEG: Int = 45
    const val STANDARD_IO_KA_GHOST_TAIL_DURATION_SEC: Int = 6

    private val ENTHUSIAST_UI_POLICY = DriverModeUiPolicy(
        mode = DriverMode.ENTHUSIAST,
        showPerformanceTab = true,
        showAdvancedTelemetryControls = true,
        showGranularNavigationSliders = true,
        showGranularAudioSlidersAndPreviews = true,
        showGranularCorridorSliders = true,
        showFullBsmManufacturerDrawerAndLockoutSliders = true,
        showMicroTripSlidersAndSimulators = true,
        showCorridorFiltersCard = true,
        showTurnPreviewTimingCards = true,
        showCityHighwaySpeedTriggerSliders = true,
        showCockpitBandBogeyDeepDive = true,
        showCockpitSpeedSourceDiagnosticsCaption = true,
        showTechnicalRadarFrequencyDetails = true,
        showSessionBandHitCounterBadges = true,
        showAmbientMapLockoutRings = true
    )

    private val STANDARD_UI_POLICY = DriverModeUiPolicy(
        mode = DriverMode.STANDARD,
        showPerformanceTab = false,
        showAdvancedTelemetryControls = false,
        showGranularNavigationSliders = false,
        showGranularAudioSlidersAndPreviews = false,
        showGranularCorridorSliders = false,
        showFullBsmManufacturerDrawerAndLockoutSliders = false,
        showMicroTripSlidersAndSimulators = false,
        showCorridorFiltersCard = false,
        showTurnPreviewTimingCards = false,
        showCityHighwaySpeedTriggerSliders = false,
        showCockpitBandBogeyDeepDive = false,
        showCockpitSpeedSourceDiagnosticsCaption = false,
        showTechnicalRadarFrequencyDetails = false,
        showSessionBandHitCounterBadges = false,
        showAmbientMapLockoutRings = false
    )

    /**
     * Returns the centralized UI & control-tier policy for [mode].
     */
    fun uiPolicyFor(mode: DriverMode): DriverModeUiPolicy = when (mode) {
        DriverMode.ENTHUSIAST -> ENTHUSIAST_UI_POLICY
        DriverMode.STANDARD -> STANDARD_UI_POLICY
    }

    /**
     * Returns true when the `Performance` navigation tab/row should be visible in the
     * unfolded left rail (`>= 600dp`) and folded `< 600dp` More sheet.
     */
    fun isPerformanceTabVisible(mode: DriverMode): Boolean =
        uiPolicyFor(mode).showPerformanceTab

    /**
     * Returns the effective City maximum speed trigger (mph) from the unified shared settings
     * (`15..50 mph`) regardless of UI complexity [mode] under Option A unified settings.
     */
    fun effectiveCityMaxMph(
        mode: DriverMode,
        settings: RadarHudSettings
    ): Int = settings.cityMaxMph.coerceIn(15, 50)

    /**
     * Returns the effective Highway minimum speed trigger (mph) from the unified shared settings
     * (`cityMax + 10 .. 80 mph`) regardless of UI complexity [mode] under Option A unified settings.
     */
    fun effectiveHighwayMinMph(
        mode: DriverMode,
        settings: RadarHudSettings
    ): Int {
        val cityMax = effectiveCityMaxMph(mode, settings)
        return settings.highwayMinMph.coerceIn(cityMax + 10, 80)
    }

    /**
     * Resolves the effective corridor & SABRE polling parameters from the unified shared settings
     * without wiping or overriding Enthusiast customizations when viewing [DriverMode.STANDARD] UI.
     */
    fun resolveEffectiveCorridorParameters(
        mode: DriverMode,
        settings: RadarHudSettings,
        environmentMode: DrivingEnvironmentMode
    ): EffectiveCorridorParameters {
        return EffectiveCorridorParameters(
            lookaheadMiles = settings.lookaheadMiles.toDouble(),
            alertThresholdMiles = settings.alertThresholdMiles.toDouble(),
            corridorWidthMeters = settings.corridorWidthMeters.toDouble(),
            sabrePollingIntervalSec = settings.sabrePollingIntervalSec
        )
    }

    /**
     * Returns the effective Highway Turn Pre-Gate Lookahead distance (miles) from the unified
     * shared settings regardless of UI complexity [mode].
     */
    fun effectiveHighwayPreGateLookaheadMiles(
        mode: DriverMode,
        settings: RadarHudSettings
    ): Float = settings.clampedHighwayPreGateLookaheadMiles

    /**
     * Returns the effective City Turn Pre-Gate Lookahead distance (miles) from the unified
     * shared settings regardless of UI complexity [mode].
     */
    fun effectiveCityPreGateLookaheadMiles(
        mode: DriverMode,
        settings: RadarHudSettings
    ): Float = settings.clampedCityPreGateLookaheadMiles

    /**
     * Returns the effective Highway Compound Turn Gap (`THEN`) distance (miles) from the unified
     * shared settings regardless of UI complexity [mode].
     */
    fun effectiveHighwayCompoundTurnGapMiles(
        mode: DriverMode,
        settings: RadarHudSettings
    ): Float = settings.clampedHighwayCompoundTurnGapMiles

    /**
     * Returns the effective City Compound Turn Gap (`THEN`) distance (miles) from the unified
     * shared settings regardless of UI complexity [mode].
     */
    fun effectiveCityCompoundTurnGapMiles(
        mode: DriverMode,
        settings: RadarHudSettings
    ): Float = settings.clampedCityCompoundTurnGapMiles

    /**
     * Resolves all four turn preview and compound turn gap (`THEN`) tolerances from the unified
     * shared settings regardless of UI complexity [mode].
     */
    fun resolveEffectiveTurnPreviewTolerances(
        mode: DriverMode,
        settings: RadarHudSettings
    ): EffectiveTurnPreviewTolerances = EffectiveTurnPreviewTolerances(
        highwayPreGateLookaheadMiles = effectiveHighwayPreGateLookaheadMiles(mode, settings),
        cityPreGateLookaheadMiles = effectiveCityPreGateLookaheadMiles(mode, settings),
        highwayCompoundTurnGapMiles = effectiveHighwayCompoundTurnGapMiles(mode, settings),
        cityCompoundTurnGapMiles = effectiveCityCompoundTurnGapMiles(mode, settings)
    )

    /**
     * Returns the effective default GPS lockout radius (meters) from the unified shared settings
     * (`100..300 m`) regardless of UI complexity [mode].
     */
    fun effectiveDefaultLockoutRadiusMeters(
        mode: DriverMode,
        settings: RadarHudSettings
    ): Int = settings.defaultLockoutRadiusMeters.coerceIn(100, 300)

    /**
     * Returns the effective default GPS lockout heading cone (degrees) from the unified shared
     * settings (`20..60°`) regardless of UI complexity [mode].
     */
    fun effectiveDefaultLockoutHeadingConeDeg(
        mode: DriverMode,
        settings: RadarHudSettings
    ): Int = settings.defaultLockoutHeadingConeDeg.coerceIn(20, 60)

    /**
     * Returns the effective Instant-On Ka ghost tail duration (seconds) from the unified shared
     * settings (`0..10 s`) regardless of UI complexity [mode].
     */
    fun effectiveIoKaGhostTailDurationSec(
        mode: DriverMode,
        settings: RadarHudSettings
    ): Int = settings.ioKaGhostTailDurationSec.coerceIn(0, 10)

    /**
     * Formats the calm, muted-contrast `STANDALONE_GPS` lockout HUD pill text for [mode].
     * - [DriverMode.STANDARD]: `"LOCKOUT ZONE • IGNORE DETECTOR"`
     * - [DriverMode.ENTHUSIAST]: `"KNOWN LOCKOUT • IGNORE R7 • <Band/Freq>"`
     */
    fun formatStandaloneLockoutPillText(
        mode: DriverMode,
        cue: StandaloneLockoutCue
    ): String {
        return when (mode) {
            DriverMode.STANDARD -> "LOCKOUT ZONE • IGNORE DETECTOR"
            DriverMode.ENTHUSIAST -> {
                val bandFreq = if (cue.frequencyGhz != null && cue.frequencyGhz > 0.0) {
                    "${cue.band.displayName} ${String.format(Locale.US, "%.3f GHz", cue.frequencyGhz)}"
                } else {
                    "${cue.band.displayName}-Band"
                }
                "KNOWN LOCKOUT • IGNORE R7 • $bandFreq"
            }
        }
    }

    /**
     * Formats the secondary context line for the Phone Cockpit standalone lockout card in [mode].
     */
    fun formatStandaloneLockoutSubtitle(
        mode: DriverMode,
        cue: StandaloneLockoutCue
    ): String {
        val cleanRoad = cue.roadName.trim()
        return when (mode) {
            DriverMode.STANDARD -> {
                if (cleanRoad.isNotEmpty()) {
                    "Known false alert zone on $cleanRoad • Phone chimes muted"
                } else {
                    "Known false alert zone • Phone chimes muted"
                }
            }
            DriverMode.ENTHUSIAST -> {
                val roadPart = cleanRoad.ifEmpty { "Directional GPS Lockout" }
                val radiusPart = "${cue.radiusMeters.roundToInt()}m radius"
                "$roadPart • $radiusPart • Phone audio muted"
            }
        }
    }

    /**
     * Formats a primary threat header according to [mode], hiding raw GHz frequencies in
     * [DriverMode.STANDARD] while preserving full frequency readout in [DriverMode.ENTHUSIAST].
     */
    fun formatThreatHeaderForMode(
        mode: DriverMode,
        item: ActiveThreatItem
    ): String {
        if (uiPolicyFor(mode).showTechnicalRadarFrequencyDetails || !item.isRadar) {
            return item.primaryHeader
        }
        return when (item.radarBand) {
            RadarBand.LASER -> "LASER DETECTED"
            RadarBand.KA -> "KA-BAND RADAR"
            RadarBand.K -> "K-BAND RADAR"
            RadarBand.X -> "X-BAND RADAR"
            RadarBand.MRCD -> "MRCD RADAR"
            RadarBand.GATSO -> "GATSO RADAR"
            RadarBand.POP -> "POP RADAR"
            RadarBand.UNKNOWN, null -> item.primaryHeader
        }
    }

    /**
     * Formats a primary threat subtitle according to [mode], omitting raw radar gun family
     * identifiers in [DriverMode.STANDARD] while preserving full RF details in [DriverMode.ENTHUSIAST].
     */
    fun formatThreatSubtitleForMode(
        mode: DriverMode,
        item: ActiveThreatItem
    ): String {
        if (uiPolicyFor(mode).showTechnicalRadarFrequencyDetails || !item.isRadar) {
            return item.contextSubtitle
        }
        return buildList {
            if (item.isCorrelatedThreat) add("Confirmed by Waze")
            if (item.radarSignalBars > 0) add("Signal ${item.radarSignalBars}/${item.radarMaxBars}")
            if (item.isSilent || item.mutedRemainingSeconds > 0) add("Muted") else add("Active Alert")
        }.joinToString(" • ").ifBlank { item.contextSubtitle }
    }

    /**
     * Simplified single-click Auto-Mute toggle state for [DriverMode.STANDARD].
     */
    fun isSimplifiedAutoMuteEnabled(settings: RadarHudSettings): Boolean =
        settings.xKAutoMuteDelaySec > 0 || settings.kaMrcdOtherAutoMuteDelaySec > 0

    /**
     * Applies a single-click Auto-Mute toggle in [DriverMode.STANDARD], using sensible
     * default delays (`4s X/K • 10s Ka/MRCD`) when enabled and `0s (Off)` when disabled.
     */
    fun applySimplifiedAutoMuteToggle(
        settings: RadarHudSettings,
        enabled: Boolean
    ): RadarHudSettings {
        return if (enabled) {
            settings.copy(
                xKAutoMuteDelaySec = if (settings.xKAutoMuteDelaySec > 0) {
                    settings.xKAutoMuteDelaySec
                } else {
                    DEFAULT_STANDARD_XK_AUTO_MUTE_SEC
                },
                kaMrcdOtherAutoMuteDelaySec = if (settings.kaMrcdOtherAutoMuteDelaySec > 0) {
                    settings.kaMrcdOtherAutoMuteDelaySec
                } else {
                    DEFAULT_STANDARD_KA_AUTO_MUTE_SEC
                }
            )
        } else {
            settings.copy(
                xKAutoMuteDelaySec = 0,
                kaMrcdOtherAutoMuteDelaySec = 0
            )
        }
    }

    /**
     * Updates the primary Auto-Mute delay slider in [DriverMode.STANDARD], keeping Auto-Mute
     * active (`1..20s`) and ensuring the secondary Ka/MRCD delay stays active (`>= DEFAULT_STANDARD_KA_AUTO_MUTE_SEC`
     * or `>= clampedDelaySec`) without exposing the granular split-band Ka curve in Standard mode.
     */
    fun applyStandardAutoMutePrimaryDelay(
        settings: RadarHudSettings,
        delaySeconds: Int
    ): RadarHudSettings {
        val clampedDelay = delaySeconds.coerceIn(1, 20)
        val currentKa = if (settings.kaMrcdOtherAutoMuteDelaySec > 0) {
            settings.kaMrcdOtherAutoMuteDelaySec
        } else {
            DEFAULT_STANDARD_KA_AUTO_MUTE_SEC
        }
        return settings.copy(
            xKAutoMuteDelaySec = clampedDelay,
            kaMrcdOtherAutoMuteDelaySec = currentKa.coerceIn(1, 20)
        )
    }

    /**
     * Simplified single-click Low-Speed Quiet Ride toggle state for [DriverMode.STANDARD].
     */
    fun isSimplifiedLowSpeedQuietEnabled(settings: RadarHudSettings): Boolean =
        settings.lowSpeedQuietMph > 0

    /**
     * Applies a single-click Low-Speed Quiet Ride toggle in [DriverMode.STANDARD], using
     * the sensible `25 mph` threshold when enabled and `0 mph (Off)` when disabled.
     */
    fun applySimplifiedLowSpeedQuietToggle(
        settings: RadarHudSettings,
        enabled: Boolean
    ): RadarHudSettings {
        return if (enabled) {
            settings.copy(
                lowSpeedQuietMph = if (settings.lowSpeedQuietMph > 0) {
                    settings.lowSpeedQuietMph
                } else {
                    DEFAULT_STANDARD_LOW_SPEED_QUIET_MPH
                }
            )
        } else {
            settings.copy(lowSpeedQuietMph = 0)
        }
    }

    /**
     * Builds sensible defaults for [DriverMode.STANDARD], including defaulting the Phase 5
     * single-slot HUD gauge (Altimeter / G-Force) to [TelemetrySlotMode.NONE] and locking
     * the speed-adaptive hysteresis thresholds to `38 / 55 mph` while preserving global
     * device/vehicle fields from [base].
     */
    fun createDefaultStandardProfile(
        base: RadarHudSettings = RadarHudSettings()
    ): RadarHudSettings {
        val defaultSettings = RadarHudSettings(
            telemetrySlotMode = TelemetrySlotMode.NONE,
            cityMaxMph = STANDARD_LOCKED_CITY_MAX_MPH,
            highwayMinMph = STANDARD_LOCKED_HIGHWAY_MIN_MPH,
            highwayPreGateLookaheadMiles = STANDARD_LOCKED_HIGHWAY_PRE_GATE_LOOKAHEAD_MILES,
            cityPreGateLookaheadMiles = STANDARD_LOCKED_CITY_PRE_GATE_LOOKAHEAD_MILES,
            highwayCompoundTurnGapMiles = STANDARD_LOCKED_HIGHWAY_COMPOUND_TURN_GAP_MILES,
            cityCompoundTurnGapMiles = STANDARD_LOCKED_CITY_COMPOUND_TURN_GAP_MILES
        )
        return mergeProfileOntoGlobalState(
            profileSnapshot = defaultSettings,
            currentGlobal = base
        )
    }

    /**
     * Merges a mode profile snapshot onto the current global/device state so device-level
     * and vehicle-bound fields (e.g., paired R8 MAC address, last valid GPS coordinates,
     * developer Diagnostics unlock flag, and active Garage vehicle avatar projection) stay
     * synchronized across mode switches without overwriting mode-specific preferences.
     */
    fun mergeProfileOntoGlobalState(
        profileSnapshot: RadarHudSettings,
        currentGlobal: RadarHudSettings
    ): RadarHudSettings {
        return profileSnapshot.copy(
            preferredR8Address = currentGlobal.preferredR8Address.ifBlank { profileSnapshot.preferredR8Address },
            lastValidGpsLat = currentGlobal.lastValidGpsLat,
            lastValidGpsLng = currentGlobal.lastValidGpsLng,
            diagnosticsUnlocked = currentGlobal.diagnosticsUnlocked,
            hasMarkedSupportGiven = currentGlobal.hasMarkedSupportGiven || profileSnapshot.hasMarkedSupportGiven,
            vehicleAvatarModel = currentGlobal.vehicleAvatarModel,
            vehiclePaintColor = currentGlobal.vehiclePaintColor,
            vehicleStripeStyle = currentGlobal.vehicleStripeStyle,
            mustangBodyStyle = currentGlobal.mustangBodyStyle,
            convertibleSoftTopColor = currentGlobal.convertibleSoftTopColor,
            convertibleInteriorColor = currentGlobal.convertibleInteriorColor,
            convertibleRoofMode = currentGlobal.convertibleRoofMode,
            convertibleMinTempF = currentGlobal.convertibleMinTempF,
            flexRoofFinish = currentGlobal.flexRoofFinish,
            flexRoofRails = currentGlobal.flexRoofRails,
            lucidRoofStyle = currentGlobal.lucidRoofStyle,
            lucidRoofArchTrim = currentGlobal.lucidRoofArchTrim,
            genericRoofStyle = currentGlobal.genericRoofStyle,
            sunroofPanelType = currentGlobal.sunroofPanelType,
            roofCargoBoxStyle = currentGlobal.roofCargoBoxStyle,
            headlightTemp = currentGlobal.headlightTemp,
            pickupCabStyle = currentGlobal.pickupCabStyle,
            pickupBedLength = currentGlobal.pickupBedLength,
            specialModEnabled = currentGlobal.specialModEnabled,
            riderHelmetColor = currentGlobal.riderHelmetColor,
            customBodyColorHex = currentGlobal.customBodyColorHex,
            customStripeColorHex = currentGlobal.customStripeColorHex,
            paintFinish = currentGlobal.paintFinish,
            reactiveBrakeLightsEnabled = currentGlobal.reactiveBrakeLightsEnabled,
            reactiveAlertHaloMode = currentGlobal.reactiveAlertHaloMode,
            reactiveSlipstreamEnabled = currentGlobal.reactiveSlipstreamEnabled,
            reactiveSlipstreamMinMph = currentGlobal.reactiveSlipstreamMinMph,
            mysteryVehicleVariant = currentGlobal.mysteryVehicleVariant,
            mysteryTestAnimationsEnabled = currentGlobal.mysteryTestAnimationsEnabled,
            clusterTelemetryMode = currentGlobal.clusterTelemetryMode,
            topHudFontScale = TopHudFontScale.snap(currentGlobal.topHudFontScale),
            phoneAlertCardSize = currentGlobal.phoneAlertCardSize,
            use24HourTime = currentGlobal.use24HourTime,
            playCompliantAaLayoutEnabled = currentGlobal.playCompliantAaLayoutEnabled,
            cameraDownloadRadiusMi = currentGlobal.clampedCameraDownloadRadiusMi,
            cameraWeeklyWifiAutoRefreshEnabled = currentGlobal.cameraWeeklyWifiAutoRefreshEnabled,
            roadControlDownloadRadiusMi = currentGlobal.clampedRoadControlDownloadRadiusMi,
            roadControlWeeklyWifiAutoRefreshEnabled = currentGlobal.roadControlWeeklyWifiAutoRefreshEnabled,
            overpassEndpointUrl = currentGlobal.overpassEndpointUrl,
            showWazeHeatmapEnabled = currentGlobal.showWazeHeatmapEnabled,
            garageMuteAllowKa = currentGlobal.garageMuteAllowKa,
            garageMuteAllowLaser = currentGlobal.garageMuteAllowLaser,
            garageMuteAllowPop = currentGlobal.garageMuteAllowPop,
            garagePriorityExemptZoneIds = currentGlobal.garagePriorityExemptZoneIds,
            twistyRouteEnabled = currentGlobal.twistyRouteEnabled,
            twistyWindingness = currentGlobal.twistyWindingness,
            twistyHilliness = currentGlobal.twistyHilliness,
            twistyMaxDetourCap = currentGlobal.twistyMaxDetourCap,
            mapTileCacheMaxMb = currentGlobal.clampedMapTileCacheMaxMb,
            thinNavEnabled = currentGlobal.thinNavEnabled,
            thinNavEtaDeadbandMinutes = currentGlobal.clampedThinNavEtaDeadbandMinutes
        )
    }

    /**
     * Resolves the tri-state Standard master toggle indicator (`OFF`, `ON`, or `CUSTOM`) from
     * explicit activity and preset-match flags.
     */
    fun resolveStandardMasterToggleState(
        isActive: Boolean,
        matchesStandardPreset: Boolean
    ): StandardMasterToggleState = when {
        !isActive -> StandardMasterToggleState.OFF
        matchesStandardPreset -> StandardMasterToggleState.ON
        else -> StandardMasterToggleState.CUSTOM
    }

    /**
     * Pure-JVM tri-state resolver comparing [currentValue] against [offValue] and
     * [standardDefaultValue] so combined Standard master toggles display `ON`, `OFF`, or
     * muted/amber `CUSTOM`.
     */
    fun <T> resolveStandardMasterToggleState(
        currentValue: T,
        offValue: T,
        standardDefaultValue: T,
        isActive: (T) -> Boolean = { it != offValue }
    ): StandardMasterToggleState = when {
        !isActive(currentValue) -> StandardMasterToggleState.OFF
        currentValue == standardDefaultValue -> StandardMasterToggleState.ON
        else -> StandardMasterToggleState.CUSTOM
    }

    /**
     * Pure-JVM non-destructive Standard master toggle cycle helper:
     * - `CUSTOM (Active)` -> `OFF` (retains [currentValue] in `retainedCustomValue`)
     * - `ON (Standard)` -> `OFF` (preserves any existing [retainedCustomValue])
     * - `OFF` -> restores active [retainedCustomValue] as `CUSTOM` (or `ON` if it matches
     *   [standardDefaultValue]), or activates [standardDefaultValue] as `ON` when none is saved.
     */
    fun <T> cycleStandardMasterToggle(
        currentValue: T,
        offValue: T,
        standardDefaultValue: T,
        retainedCustomValue: T? = null,
        isActive: (T) -> Boolean = { it != offValue }
    ): StandardMasterToggleCycleResult<T> {
        val currentState = resolveStandardMasterToggleState(
            currentValue = currentValue,
            offValue = offValue,
            standardDefaultValue = standardDefaultValue,
            isActive = isActive
        )
        return when (currentState) {
            StandardMasterToggleState.CUSTOM -> StandardMasterToggleCycleResult(
                nextState = StandardMasterToggleState.OFF,
                nextValue = offValue,
                retainedCustomValue = currentValue
            )
            StandardMasterToggleState.ON -> StandardMasterToggleCycleResult(
                nextState = StandardMasterToggleState.OFF,
                nextValue = offValue,
                retainedCustomValue = retainedCustomValue
            )
            StandardMasterToggleState.OFF -> {
                val restored = retainedCustomValue?.takeIf { isActive(it) }
                if (restored != null) {
                    val restoredState = resolveStandardMasterToggleState(
                        currentValue = restored,
                        offValue = offValue,
                        standardDefaultValue = standardDefaultValue,
                        isActive = isActive
                    )
                    StandardMasterToggleCycleResult(
                        nextState = restoredState,
                        nextValue = restored,
                        retainedCustomValue = if (restoredState == StandardMasterToggleState.CUSTOM) {
                            restored
                        } else {
                            null
                        }
                    )
                } else {
                    StandardMasterToggleCycleResult(
                        nextState = StandardMasterToggleState.ON,
                        nextValue = standardDefaultValue,
                        retainedCustomValue = null
                    )
                }
            }
        }
    }

    /**
     * One-time Option A unified settings migration folding legacy `enthusiastProfile` and
     * `standardProfile` snapshots into one active shared [RadarHudSettings] state.
     *
     * Priority: active mode's current settings ([liveSettings]) take primary precedence; when
     * migrating from [DriverMode.STANDARD], any customized Enthusiast-only or previously locked
     * settings from [enthusiastProfile] are preserved non-destructively wherever [liveSettings]
     * still holds Standard locked/default values.
     */
    fun migrateToUnifiedSettings(
        activeMode: DriverMode,
        liveSettings: RadarHudSettings,
        enthusiastProfile: RadarHudSettings?,
        standardProfile: RadarHudSettings? = null
    ): RadarHudSettings {
        val defaults = RadarHudSettings()
        val sanitizedLive = liveSettings.copy(
            mapTileCacheMaxMb = liveSettings.clampedMapTileCacheMaxMb,
            thinNavEtaDeadbandMinutes = liveSettings.clampedThinNavEtaDeadbandMinutes
        )
        if (activeMode == DriverMode.ENTHUSIAST || enthusiastProfile == null) {
            return sanitizedLive
        }
        val enth = enthusiastProfile
        val migratedCityMax = if (
            (sanitizedLive.cityMaxMph == STANDARD_LOCKED_CITY_MAX_MPH || sanitizedLive.cityMaxMph == defaults.cityMaxMph) &&
            enth.cityMaxMph != defaults.cityMaxMph
        ) {
            enth.cityMaxMph.coerceIn(15, 50)
        } else {
            sanitizedLive.cityMaxMph.coerceIn(15, 50)
        }
        val migratedHighwayMin = if (
            (sanitizedLive.highwayMinMph == STANDARD_LOCKED_HIGHWAY_MIN_MPH || sanitizedLive.highwayMinMph == defaults.highwayMinMph) &&
            enth.highwayMinMph != defaults.highwayMinMph
        ) {
            enth.highwayMinMph.coerceIn(migratedCityMax + 10, 80)
        } else {
            sanitizedLive.highwayMinMph.coerceIn(migratedCityMax + 10, 80)
        }

        fun <T> preserveEnthusiastIfLiveAtDefault(
            liveVal: T,
            enthVal: T,
            defaultVal: T
        ): T = if (liveVal == defaultVal && enthVal != defaultVal) enthVal else liveVal

        return sanitizedLive.copy(
            alertThresholdMiles = preserveEnthusiastIfLiveAtDefault(
                sanitizedLive.alertThresholdMiles,
                enth.alertThresholdMiles,
                defaults.alertThresholdMiles
            ),
            corridorWidthMeters = preserveEnthusiastIfLiveAtDefault(
                sanitizedLive.corridorWidthMeters,
                enth.corridorWidthMeters,
                defaults.corridorWidthMeters
            ),
            lookaheadMiles = preserveEnthusiastIfLiveAtDefault(
                sanitizedLive.lookaheadMiles,
                enth.lookaheadMiles,
                defaults.lookaheadMiles
            ),
            sabrePollingIntervalSec = preserveEnthusiastIfLiveAtDefault(
                sanitizedLive.sabrePollingIntervalSec,
                enth.sabrePollingIntervalSec,
                defaults.sabrePollingIntervalSec
            ),
            autoLockoutPassCount = preserveEnthusiastIfLiveAtDefault(
                sanitizedLive.autoLockoutPassCount,
                enth.autoLockoutPassCount,
                defaults.autoLockoutPassCount
            ).coerceIn(2, 8),
            defaultLockoutRadiusMeters = preserveEnthusiastIfLiveAtDefault(
                sanitizedLive.defaultLockoutRadiusMeters,
                enth.defaultLockoutRadiusMeters,
                defaults.defaultLockoutRadiusMeters
            ).coerceIn(100, 300),
            defaultLockoutHeadingConeDeg = preserveEnthusiastIfLiveAtDefault(
                sanitizedLive.defaultLockoutHeadingConeDeg,
                enth.defaultLockoutHeadingConeDeg,
                defaults.defaultLockoutHeadingConeDeg
            ).coerceIn(20, 60),
            ioKaGhostTailDurationSec = preserveEnthusiastIfLiveAtDefault(
                sanitizedLive.ioKaGhostTailDurationSec,
                enth.ioKaGhostTailDurationSec,
                defaults.ioKaGhostTailDurationSec
            ).coerceIn(0, 10),
            xBandMinAlertBars = preserveEnthusiastIfLiveAtDefault(
                sanitizedLive.clampedXBandMinAlertBars,
                enth.clampedXBandMinAlertBars,
                defaults.clampedXBandMinAlertBars
            ),
            bsmSuppressionThreshold = preserveEnthusiastIfLiveAtDefault(
                sanitizedLive.bsmSuppressionThreshold,
                enth.bsmSuppressionThreshold,
                defaults.bsmSuppressionThreshold
            ).coerceIn(1, 8),
            enabledBsmManufacturers = preserveEnthusiastIfLiveAtDefault(
                sanitizedLive.enabledBsmManufacturers,
                enth.enabledBsmManufacturers,
                defaults.enabledBsmManufacturers
            ),
            cityMaxMph = migratedCityMax,
            highwayMinMph = migratedHighwayMin,
            speedThresholdMarginPercent = preserveEnthusiastIfLiveAtDefault(
                sanitizedLive.speedThresholdMarginPercent,
                enth.speedThresholdMarginPercent,
                defaults.speedThresholdMarginPercent
            ).coerceIn(-15, 25),
            xKAutoMuteDelaySec = preserveEnthusiastIfLiveAtDefault(
                sanitizedLive.xKAutoMuteDelaySec,
                enth.xKAutoMuteDelaySec,
                defaults.xKAutoMuteDelaySec
            ).coerceIn(0, 20),
            kaMrcdOtherAutoMuteDelaySec = preserveEnthusiastIfLiveAtDefault(
                sanitizedLive.kaMrcdOtherAutoMuteDelaySec,
                enth.kaMrcdOtherAutoMuteDelaySec,
                defaults.kaMrcdOtherAutoMuteDelaySec
            ).coerceIn(0, 20),
            heatmapWeakSignalThresholdTen = preserveEnthusiastIfLiveAtDefault(
                sanitizedLive.heatmapWeakSignalThresholdTen,
                enth.heatmapWeakSignalThresholdTen,
                defaults.heatmapWeakSignalThresholdTen
            ).coerceIn(1, 4),
            arrivalDebriefDurationSec = preserveEnthusiastIfLiveAtDefault(
                sanitizedLive.arrivalDebriefDurationSec,
                enth.arrivalDebriefDurationSec,
                defaults.arrivalDebriefDurationSec
            ).coerceIn(0, 60),
            tbtHighwayAdvanceMiles = preserveEnthusiastIfLiveAtDefault(
                sanitizedLive.tbtHighwayAdvanceMiles,
                enth.tbtHighwayAdvanceMiles,
                defaults.tbtHighwayAdvanceMiles
            ).coerceIn(0.5f, 3.0f),
            tbtSurfaceAdvanceFeet = preserveEnthusiastIfLiveAtDefault(
                sanitizedLive.tbtSurfaceAdvanceFeet,
                enth.tbtSurfaceAdvanceFeet,
                defaults.tbtSurfaceAdvanceFeet
            ).coerceIn(300, 1500),
            telemetrySlotMode = if (
                sanitizedLive.telemetrySlotMode == TelemetrySlotMode.NONE &&
                enth.telemetrySlotMode != TelemetrySlotMode.NONE
            ) {
                enth.telemetrySlotMode
            } else {
                sanitizedLive.telemetrySlotMode
            },
            activeTelemetryGauge = preserveEnthusiastIfLiveAtDefault(
                sanitizedLive.activeTelemetryGauge,
                enth.activeTelemetryGauge,
                defaults.activeTelemetryGauge
            ),
            telemetryTripMode = preserveEnthusiastIfLiveAtDefault(
                sanitizedLive.telemetryTripMode,
                enth.telemetryTripMode,
                defaults.telemetryTripMode
            ),
            showTelemetryGaugeOnAuto = preserveEnthusiastIfLiveAtDefault(
                sanitizedLive.showTelemetryGaugeOnAuto,
                enth.showTelemetryGaugeOnAuto,
                defaults.showTelemetryGaugeOnAuto
            ),
            gForceCometTailSeconds = preserveEnthusiastIfLiveAtDefault(
                sanitizedLive.gForceCometTailSeconds,
                enth.gForceCometTailSeconds,
                defaults.gForceCometTailSeconds
            ),
            gForceCalibrationLatOffset = preserveEnthusiastIfLiveAtDefault(
                sanitizedLive.gForceCalibrationLatOffset,
                enth.gForceCalibrationLatOffset,
                defaults.gForceCalibrationLatOffset
            ),
            gForceCalibrationLongOffset = preserveEnthusiastIfLiveAtDefault(
                sanitizedLive.gForceCalibrationLongOffset,
                enth.gForceCalibrationLongOffset,
                defaults.gForceCalibrationLongOffset
            ),
            minTripDistanceMiles = preserveEnthusiastIfLiveAtDefault(
                sanitizedLive.minTripDistanceMiles,
                enth.minTripDistanceMiles,
                defaults.minTripDistanceMiles
            ),
            minTripDurationMinutes = preserveEnthusiastIfLiveAtDefault(
                sanitizedLive.minTripDurationMinutes,
                enth.minTripDurationMinutes,
                defaults.minTripDurationMinutes
            ),
            cockpitUpcomingStepsCount = preserveEnthusiastIfLiveAtDefault(
                sanitizedLive.clampedCockpitUpcomingStepsCount,
                enth.clampedCockpitUpcomingStepsCount,
                defaults.clampedCockpitUpcomingStepsCount
            ),
            highwayPreGateLookaheadMiles = if (
                sanitizedLive.clampedHighwayPreGateLookaheadMiles == STANDARD_LOCKED_HIGHWAY_PRE_GATE_LOOKAHEAD_MILES &&
                enth.clampedHighwayPreGateLookaheadMiles != defaults.clampedHighwayPreGateLookaheadMiles
            ) {
                enth.clampedHighwayPreGateLookaheadMiles
            } else {
                sanitizedLive.clampedHighwayPreGateLookaheadMiles
            },
            cityPreGateLookaheadMiles = if (
                sanitizedLive.clampedCityPreGateLookaheadMiles == STANDARD_LOCKED_CITY_PRE_GATE_LOOKAHEAD_MILES &&
                enth.clampedCityPreGateLookaheadMiles != defaults.clampedCityPreGateLookaheadMiles
            ) {
                enth.clampedCityPreGateLookaheadMiles
            } else {
                sanitizedLive.clampedCityPreGateLookaheadMiles
            },
            highwayCompoundTurnGapMiles = if (
                sanitizedLive.clampedHighwayCompoundTurnGapMiles == STANDARD_LOCKED_HIGHWAY_COMPOUND_TURN_GAP_MILES &&
                enth.clampedHighwayCompoundTurnGapMiles != defaults.clampedHighwayCompoundTurnGapMiles
            ) {
                enth.clampedHighwayCompoundTurnGapMiles
            } else {
                sanitizedLive.clampedHighwayCompoundTurnGapMiles
            },
            cityCompoundTurnGapMiles = if (
                sanitizedLive.clampedCityCompoundTurnGapMiles == STANDARD_LOCKED_CITY_COMPOUND_TURN_GAP_MILES &&
                enth.clampedCityCompoundTurnGapMiles != defaults.clampedCityCompoundTurnGapMiles
            ) {
                enth.clampedCityCompoundTurnGapMiles
            } else {
                sanitizedLive.clampedCityCompoundTurnGapMiles
            },
            twistyRouteEnabled = preserveEnthusiastIfLiveAtDefault(
                sanitizedLive.twistyRouteEnabled,
                enth.twistyRouteEnabled,
                defaults.twistyRouteEnabled
            ),
            twistyWindingness = preserveEnthusiastIfLiveAtDefault(
                sanitizedLive.twistyWindingness,
                enth.twistyWindingness,
                defaults.twistyWindingness
            ),
            twistyHilliness = preserveEnthusiastIfLiveAtDefault(
                sanitizedLive.twistyHilliness,
                enth.twistyHilliness,
                defaults.twistyHilliness
            ),
            twistyMaxDetourCap = preserveEnthusiastIfLiveAtDefault(
                sanitizedLive.twistyMaxDetourCap,
                enth.twistyMaxDetourCap,
                defaults.twistyMaxDetourCap
            ),
            mapTileCacheMaxMb = sanitizeMapTileCacheMaxMb(
                preserveEnthusiastIfLiveAtDefault(
                    sanitizedLive.clampedMapTileCacheMaxMb,
                    enth.clampedMapTileCacheMaxMb,
                    defaults.clampedMapTileCacheMaxMb
                )
            ),
            thinNavEnabled = preserveEnthusiastIfLiveAtDefault(
                sanitizedLive.thinNavEnabled,
                enth.thinNavEnabled,
                defaults.thinNavEnabled
            ),
            thinNavEtaDeadbandMinutes = RadarHudSettings.sanitizeThinNavEtaDeadbandMinutes(
                preserveEnthusiastIfLiveAtDefault(
                    sanitizedLive.clampedThinNavEtaDeadbandMinutes,
                    enth.clampedThinNavEtaDeadbandMinutes,
                    defaults.clampedThinNavEtaDeadbandMinutes
                )
            )
        )
    }

    /**
     * Applies a non-destructive UI complexity mode switch between [DriverMode.ENTHUSIAST] and
     * [DriverMode.STANDARD] under Option A unified shared settings.
     *
     * All active settings in [currentLiveSettings] stay intact in the single shared state
     * (never wiping or resetting Enthusiast customizations), while [DriverModeUiPolicy] controls
     * which UI panels and granular sliders are shown.
     */
    fun applyModeSwitch(
        currentState: DriverModeProfilesState,
        currentLiveSettings: RadarHudSettings,
        targetMode: DriverMode
    ): Pair<DriverModeProfilesState, RadarHudSettings> {
        val unified = currentLiveSettings.copy(
            mapTileCacheMaxMb = currentLiveSettings.clampedMapTileCacheMaxMb,
            thinNavEtaDeadbandMinutes = currentLiveSettings.clampedThinNavEtaDeadbandMinutes
        )
        val updatedState = currentState.copy(
            activeMode = targetMode,
            enthusiastProfile = unified,
            standardProfile = unified
        )
        return updatedState to unified
    }

    /**
     * Records a live settings edit into the unified shared settings state so both UI complexity
     * levels observe the exact same active configuration without wiping hidden Enthusiast fields.
     */
    fun recordSettingsEdit(
        currentState: DriverModeProfilesState,
        updatedSettings: RadarHudSettings
    ): DriverModeProfilesState {
        val unified = updatedSettings.copy(
            mapTileCacheMaxMb = updatedSettings.clampedMapTileCacheMaxMb,
            thinNavEtaDeadbandMinutes = updatedSettings.clampedThinNavEtaDeadbandMinutes
        )
        return currentState.copy(
            enthusiastProfile = unified,
            standardProfile = unified
        )
    }

    /**
     * Encodes a [RadarHudSettings] profile snapshot to a compact, deterministic JSON string
     * for DataStore persistence.
     */
    fun encodeProfileSnapshot(settings: RadarHudSettings): String {
        val json = JSONObject()
        json.put("appThemeMode", settings.appThemeMode.name)
        json.put("alertThresholdMiles", settings.alertThresholdMiles.toDouble())
        json.put("corridorWidthMeters", settings.corridorWidthMeters.toDouble())
        json.put("lookaheadMiles", settings.lookaheadMiles.toDouble())
        json.put("sabrePollingIntervalSec", settings.sabrePollingIntervalSec)
        json.put("ttsEnabled", settings.ttsEnabled)
        json.put("audioDuckingEnabled", settings.audioDuckingEnabled)
        json.put("mapStyleMode", settings.mapStyleMode.name)
        json.put("mapViewTheme", settings.mapViewTheme.name)
        json.put("mapHeadingUp", settings.mapHeadingUp)
        json.put("autoAiR8ThreatSummary", settings.autoAiR8ThreatSummary)
        json.put("autoLockoutsEnabled", settings.autoLockoutsEnabled)
        json.put("autoLockoutPassCount", settings.autoLockoutPassCount)
        json.put("defaultLockoutRadiusMeters", settings.defaultLockoutRadiusMeters.coerceIn(100, 300))
        json.put("defaultLockoutHeadingConeDeg", settings.defaultLockoutHeadingConeDeg.coerceIn(20, 60))
        json.put("ioKaGhostTailDurationSec", settings.ioKaGhostTailDurationSec.coerceIn(0, 10))
        json.put("lowSpeedQuietMph", settings.lowSpeedQuietMph)
        json.put("quietBelowSpeedLimit", settings.quietBelowSpeedLimit)
        json.put("showHeatmapLayer", settings.showHeatmapLayer)
        json.put("showSabreHeatmapLayer", settings.showSabreHeatmapLayer)
        json.put("showWeatherRadarLayer", settings.showWeatherRadarLayer)
        json.put("showAircraftLayer", settings.showAircraftLayer)
        json.put("showTrafficLayer", settings.showTrafficLayer)
        json.put("showDrivingSessionPanel", settings.showDrivingSessionPanel)
        json.put("silentLowLevelAlerts", settings.silentLowLevelAlerts)
        json.put("silentXBandAlerts", settings.silentXBandAlerts)
        json.put("xBandMinAlertBars", settings.clampedXBandMinAlertBars)
        json.put("silentKBandAlerts", settings.silentKBandAlerts)
        json.put(
            "enabledPoiCategories",
            JSONArray(settings.enabledPoiCategories.map { it.name }.sorted())
        )
        json.put("avoidTolls", settings.avoidTolls)
        json.put("avoidHighways", settings.avoidHighways)
        json.put("alertTonesEnabled", settings.alertTonesEnabled)
        json.put("geigerTicksEnabled", settings.geigerTicksEnabled)
        json.put("bsmFilterEnabled", settings.bsmFilterEnabled)
        json.put("bsmSuppressionThreshold", settings.bsmSuppressionThreshold)
        json.put(
            "enabledBsmManufacturers",
            JSONArray(settings.enabledBsmManufacturers.map { it.name }.sorted())
        )
        json.put("autoR8ModeEnabled", settings.autoR8ModeEnabled)
        json.put("cityMaxMph", settings.cityMaxMph)
        json.put("highwayMinMph", settings.highwayMinMph)
        json.put("adaptivePollingEnabled", settings.adaptivePollingEnabled)
        json.put("riskScoreEnabled", settings.riskScoreEnabled)
        json.put("averageSpeedZonesEnabled", settings.averageSpeedZonesEnabled)
        json.put("speedAutoZoomEnabled", settings.speedAutoZoomEnabled)
        json.put("highwayFollowZoomMode", settings.highwayFollowZoomMode.name)
        json.put("speedThresholdSuppressionEnabled", settings.speedThresholdSuppressionEnabled)
        json.put("speedThresholdMarginPercent", settings.speedThresholdMarginPercent)
        json.put("xKAutoMuteDelaySec", settings.xKAutoMuteDelaySec)
        json.put("kaMrcdOtherAutoMuteDelaySec", settings.kaMrcdOtherAutoMuteDelaySec)
        json.put("heatmapWeakSignalThresholdTen", settings.heatmapWeakSignalThresholdTen)
        json.put("showBreadcrumbs7Day", settings.showBreadcrumbs7Day)
        json.put("arrivalDebriefDurationSec", settings.arrivalDebriefDurationSec)
        json.put("tbtHighwayAdvanceMiles", settings.tbtHighwayAdvanceMiles.toDouble())
        json.put("tbtSurfaceAdvanceFeet", settings.tbtSurfaceAdvanceFeet)
        json.put("showAltitudeInStatusPill", settings.showAltitudeInStatusPill)
        json.put("speedCameraAlertsEnabled", settings.speedCameraAlertsEnabled)
        json.put("redLightCameraAlertsEnabled", settings.redLightCameraAlertsEnabled)
        json.put("cameraDownloadRadiusMi", settings.clampedCameraDownloadRadiusMi)
        json.put("cameraWeeklyWifiAutoRefreshEnabled", settings.cameraWeeklyWifiAutoRefreshEnabled)
        json.put("overpassEndpointUrl", settings.overpassEndpointUrl)
        json.put("muteAllAlertsUnderSpeedLimit", settings.muteAllAlertsUnderSpeedLimit)
        json.put("machEHeadlightMode", settings.machEHeadlightMode.name)
        json.put("headlightSolarOffsetMinutes", settings.headlightSolarOffsetMinutes)
        json.put("useMetricUnits", settings.useMetricUnits)
        json.put("telemetrySlotMode", settings.telemetrySlotMode.name)
        json.put("activeTelemetryGauge", settings.activeTelemetryGauge.name)
        json.put("telemetryTripMode", settings.telemetryTripMode.name)
        json.put("showTelemetryGaugeOnAuto", settings.showTelemetryGaugeOnAuto)
        json.put("gForceCometTailSeconds", settings.gForceCometTailSeconds.toDouble())
        json.put("gForceCalibrationLatOffset", settings.gForceCalibrationLatOffset)
        json.put("gForceCalibrationLongOffset", settings.gForceCalibrationLongOffset)
        json.put("minTripDistanceMiles", settings.minTripDistanceMiles.toDouble())
        json.put("minTripDurationMinutes", settings.minTripDurationMinutes)
        json.put("cockpitUpcomingStepsCount", settings.clampedCockpitUpcomingStepsCount)
        json.put("highwayPreGateLookaheadMiles", settings.clampedHighwayPreGateLookaheadMiles.toDouble())
        json.put("cityPreGateLookaheadMiles", settings.clampedCityPreGateLookaheadMiles.toDouble())
        json.put("highwayCompoundTurnGapMiles", settings.clampedHighwayCompoundTurnGapMiles.toDouble())
        json.put("cityCompoundTurnGapMiles", settings.clampedCityCompoundTurnGapMiles.toDouble())
        json.put("wazeFilterPolice", settings.wazeAlertFilters.policeEnabled)
        json.put("wazeFilterAccidents", settings.wazeAlertFilters.accidentsEnabled)
        json.put("wazeFilterRoadClosures", settings.wazeAlertFilters.roadClosuresEnabled)
        json.put("wazeFilterRoadHazards", settings.wazeAlertFilters.roadHazardsEnabled)
        json.put("wazeFilterShoulderCar", settings.wazeAlertFilters.shoulderCarEnabled)
        json.put("wazeFilterWeatherHazards", settings.wazeAlertFilters.weatherHazardsEnabled)
        json.put("wazeFilterTrafficJams", settings.wazeAlertFilters.trafficJamsEnabled)
        json.put("showRoadControlsEnabled", settings.showRoadControlsEnabled)
        json.put("roadControlLearningEnabled", settings.roadControlLearningEnabled)
        json.put("roadControlDownloadRadiusMi", settings.clampedRoadControlDownloadRadiusMi)
        json.put("roadControlWeeklyWifiAutoRefreshEnabled", settings.roadControlWeeklyWifiAutoRefreshEnabled)
        json.put("showWazeHeatmapEnabled", settings.showWazeHeatmapEnabled)
        json.put("garageMuteAllowKa", settings.garageMuteAllowKa)
        json.put("garageMuteAllowLaser", settings.garageMuteAllowLaser)
        json.put("garageMuteAllowPop", settings.garageMuteAllowPop)
        json.put(
            "garagePriorityExemptZoneIds",
            JSONArray(settings.garagePriorityExemptZoneIds.filter { it.isNotBlank() }.sorted())
        )
        json.put("twistyRouteEnabled", settings.twistyRouteEnabled)
        json.put("twistyWindingness", settings.twistyWindingness.name)
        json.put("twistyHilliness", settings.twistyHilliness.name)
        json.put("twistyMaxDetourCap", settings.twistyMaxDetourCap.name)
        json.put("mapTileCacheMaxMb", settings.clampedMapTileCacheMaxMb)
        json.put("thinNavEnabled", settings.thinNavEnabled)
        json.put("thinNavEtaDeadbandMinutes", settings.clampedThinNavEtaDeadbandMinutes)
        return json.toString()
    }

    /**
     * Decodes a [RadarHudSettings] profile snapshot from JSON, falling back gracefully to
     * [fallback] for any missing or corrupt fields.
     */
    fun decodeProfileSnapshot(
        rawJson: String?,
        fallback: RadarHudSettings
    ): RadarHudSettings {
        if (rawJson.isNullOrBlank()) return fallback
        return try {
            val json = JSONObject(rawJson)
            val bsmSet = if (json.has("enabledBsmManufacturers")) {
                val arr = json.optJSONArray("enabledBsmManufacturers")
                if (arr != null) {
                    buildSet {
                        for (i in 0 until arr.length()) {
                            val name = arr.optString(i)
                            BsmManufacturer.entries.firstOrNull { it.name == name }?.let(::add)
                        }
                    }
                } else {
                    fallback.enabledBsmManufacturers
                }
            } else {
                fallback.enabledBsmManufacturers
            }

            val poiSet = if (json.has("enabledPoiCategories")) {
                val arr = json.optJSONArray("enabledPoiCategories")
                if (arr != null) {
                    buildSet {
                        for (i in 0 until arr.length()) {
                            val name = arr.optString(i)
                            PoiCategory.entries.firstOrNull { it.name == name }?.let(::add)
                        }
                    }
                } else {
                    fallback.enabledPoiCategories
                }
            } else {
                fallback.enabledPoiCategories
            }

            val garageExemptZoneIds = if (json.has("garagePriorityExemptZoneIds")) {
                val arr = json.optJSONArray("garagePriorityExemptZoneIds")
                if (arr != null) {
                    buildSet {
                        for (i in 0 until arr.length()) {
                            val zoneId = arr.optString(i).trim()
                            if (zoneId.isNotEmpty()) add(zoneId)
                        }
                    }
                } else {
                    fallback.garagePriorityExemptZoneIds
                }
            } else {
                fallback.garagePriorityExemptZoneIds
            }

            val cityMax = json.optInt("cityMaxMph", fallback.cityMaxMph).coerceIn(15, 50)
            val highwayMin = json.optInt("highwayMinMph", fallback.highwayMinMph).coerceIn(cityMax + 10, 80)

            fallback.copy(
                appThemeMode = json.optString("appThemeMode", fallback.appThemeMode.name).let { name ->
                    AppThemeMode.entries.firstOrNull { it.name == name } ?: fallback.appThemeMode
                },
                alertThresholdMiles = json.optDouble(
                    "alertThresholdMiles",
                    fallback.alertThresholdMiles.toDouble()
                ).toFloat(),
                corridorWidthMeters = json.optDouble(
                    "corridorWidthMeters",
                    fallback.corridorWidthMeters.toDouble()
                ).toFloat(),
                lookaheadMiles = json.optDouble(
                    "lookaheadMiles",
                    fallback.lookaheadMiles.toDouble()
                ).toFloat(),
                sabrePollingIntervalSec = json.optInt("sabrePollingIntervalSec", fallback.sabrePollingIntervalSec),
                ttsEnabled = json.optBoolean("ttsEnabled", fallback.ttsEnabled),
                audioDuckingEnabled = json.optBoolean("audioDuckingEnabled", fallback.audioDuckingEnabled),
                mapStyleMode = json.optString("mapStyleMode", fallback.mapStyleMode.name).let { name ->
                    MapStyleMode.entries.firstOrNull { it.name == name } ?: fallback.mapStyleMode
                },
                mapViewTheme = json.optString("mapViewTheme", fallback.mapViewTheme.name).let { name ->
                    MapViewTheme.entries.firstOrNull { it.name == name } ?: fallback.mapViewTheme
                },
                mapHeadingUp = json.optBoolean("mapHeadingUp", fallback.mapHeadingUp),
                autoAiR8ThreatSummary = json.optBoolean("autoAiR8ThreatSummary", fallback.autoAiR8ThreatSummary),
                autoLockoutsEnabled = json.optBoolean("autoLockoutsEnabled", fallback.autoLockoutsEnabled),
                autoLockoutPassCount = json.optInt("autoLockoutPassCount", fallback.autoLockoutPassCount).coerceIn(2, 8),
                defaultLockoutRadiusMeters = json.optInt(
                    "defaultLockoutRadiusMeters",
                    fallback.defaultLockoutRadiusMeters
                ).coerceIn(100, 300),
                defaultLockoutHeadingConeDeg = json.optInt(
                    "defaultLockoutHeadingConeDeg",
                    fallback.defaultLockoutHeadingConeDeg
                ).coerceIn(20, 60),
                ioKaGhostTailDurationSec = json.optInt(
                    "ioKaGhostTailDurationSec",
                    fallback.ioKaGhostTailDurationSec
                ).coerceIn(0, 10),
                lowSpeedQuietMph = json.optInt("lowSpeedQuietMph", fallback.lowSpeedQuietMph),
                quietBelowSpeedLimit = json.optBoolean("quietBelowSpeedLimit", fallback.quietBelowSpeedLimit),
                showHeatmapLayer = json.optBoolean("showHeatmapLayer", fallback.showHeatmapLayer),
                showSabreHeatmapLayer = json.optBoolean("showSabreHeatmapLayer", fallback.showSabreHeatmapLayer),
                showWeatherRadarLayer = json.optBoolean("showWeatherRadarLayer", fallback.showWeatherRadarLayer),
                showAircraftLayer = json.optBoolean("showAircraftLayer", fallback.showAircraftLayer),
                showTrafficLayer = json.optBoolean("showTrafficLayer", fallback.showTrafficLayer),
                showDrivingSessionPanel = json.optBoolean("showDrivingSessionPanel", fallback.showDrivingSessionPanel),
                silentLowLevelAlerts = json.optBoolean("silentLowLevelAlerts", fallback.silentLowLevelAlerts),
                silentXBandAlerts = json.optBoolean("silentXBandAlerts", fallback.silentXBandAlerts),
                xBandMinAlertBars = json.optInt(
                    "xBandMinAlertBars",
                    fallback.clampedXBandMinAlertBars
                ).coerceIn(
                    RadarHudSettings.MIN_X_BAND_MIN_ALERT_BARS,
                    RadarHudSettings.MAX_X_BAND_MIN_ALERT_BARS
                ),
                silentKBandAlerts = json.optBoolean("silentKBandAlerts", fallback.silentKBandAlerts),
                enabledPoiCategories = poiSet,
                avoidTolls = json.optBoolean("avoidTolls", fallback.avoidTolls),
                avoidHighways = json.optBoolean("avoidHighways", fallback.avoidHighways),
                alertTonesEnabled = json.optBoolean("alertTonesEnabled", fallback.alertTonesEnabled),
                geigerTicksEnabled = json.optBoolean("geigerTicksEnabled", fallback.geigerTicksEnabled),
                bsmFilterEnabled = json.optBoolean("bsmFilterEnabled", fallback.bsmFilterEnabled),
                bsmSuppressionThreshold = json.optInt("bsmSuppressionThreshold", fallback.bsmSuppressionThreshold).coerceIn(1, 8),
                enabledBsmManufacturers = bsmSet,
                autoR8ModeEnabled = json.optBoolean("autoR8ModeEnabled", fallback.autoR8ModeEnabled),
                cityMaxMph = cityMax,
                highwayMinMph = highwayMin,
                adaptivePollingEnabled = json.optBoolean("adaptivePollingEnabled", fallback.adaptivePollingEnabled),
                riskScoreEnabled = json.optBoolean("riskScoreEnabled", fallback.riskScoreEnabled),
                averageSpeedZonesEnabled = json.optBoolean("averageSpeedZonesEnabled", fallback.averageSpeedZonesEnabled),
                speedAutoZoomEnabled = json.optBoolean("speedAutoZoomEnabled", fallback.speedAutoZoomEnabled),
                highwayFollowZoomMode = json.optString(
                    "highwayFollowZoomMode",
                    fallback.highwayFollowZoomMode.name
                ).let { name ->
                    HighwayFollowZoomMode.entries.firstOrNull { it.name.equals(name.trim(), ignoreCase = true) }
                        ?: fallback.highwayFollowZoomMode
                },
                speedThresholdSuppressionEnabled = json.optBoolean("speedThresholdSuppressionEnabled", fallback.speedThresholdSuppressionEnabled),
                speedThresholdMarginPercent = json.optInt("speedThresholdMarginPercent", fallback.speedThresholdMarginPercent).coerceIn(-15, 25),
                xKAutoMuteDelaySec = json.optInt("xKAutoMuteDelaySec", fallback.xKAutoMuteDelaySec).coerceIn(0, 20),
                kaMrcdOtherAutoMuteDelaySec = json.optInt("kaMrcdOtherAutoMuteDelaySec", fallback.kaMrcdOtherAutoMuteDelaySec).coerceIn(0, 20),
                heatmapWeakSignalThresholdTen = json.optInt("heatmapWeakSignalThresholdTen", fallback.heatmapWeakSignalThresholdTen).coerceIn(1, 4),
                showBreadcrumbs7Day = json.optBoolean("showBreadcrumbs7Day", fallback.showBreadcrumbs7Day),
                arrivalDebriefDurationSec = json.optInt("arrivalDebriefDurationSec", fallback.arrivalDebriefDurationSec).coerceIn(0, 60),
                tbtHighwayAdvanceMiles = json.optDouble(
                    "tbtHighwayAdvanceMiles",
                    fallback.tbtHighwayAdvanceMiles.toDouble()
                ).toFloat().coerceIn(0.5f, 3.0f),
                tbtSurfaceAdvanceFeet = json.optInt("tbtSurfaceAdvanceFeet", fallback.tbtSurfaceAdvanceFeet).coerceIn(300, 1500),
                showAltitudeInStatusPill = json.optBoolean("showAltitudeInStatusPill", fallback.showAltitudeInStatusPill),
                speedCameraAlertsEnabled = json.optBoolean("speedCameraAlertsEnabled", fallback.speedCameraAlertsEnabled),
                redLightCameraAlertsEnabled = json.optBoolean("redLightCameraAlertsEnabled", fallback.redLightCameraAlertsEnabled),
                cameraDownloadRadiusMi = RadarHudSettings.normalizeCameraDownloadRadiusMi(
                    json.optInt("cameraDownloadRadiusMi", fallback.clampedCameraDownloadRadiusMi)
                ),
                cameraWeeklyWifiAutoRefreshEnabled = json.optBoolean(
                    "cameraWeeklyWifiAutoRefreshEnabled",
                    fallback.cameraWeeklyWifiAutoRefreshEnabled
                ),
                overpassEndpointUrl = json.optString(
                    "overpassEndpointUrl",
                    fallback.overpassEndpointUrl
                ).trim(),
                muteAllAlertsUnderSpeedLimit = json.optBoolean("muteAllAlertsUnderSpeedLimit", fallback.muteAllAlertsUnderSpeedLimit),
                machEHeadlightMode = json.optString("machEHeadlightMode", fallback.machEHeadlightMode.name).let { name ->
                    MachEHeadlightMode.entries.firstOrNull { it.name == name } ?: fallback.machEHeadlightMode
                },
                headlightSolarOffsetMinutes = json.optInt("headlightSolarOffsetMinutes", fallback.headlightSolarOffsetMinutes).coerceIn(0, 100),
                useMetricUnits = json.optBoolean("useMetricUnits", fallback.useMetricUnits),
                telemetrySlotMode = json.optString("telemetrySlotMode", fallback.telemetrySlotMode.name).let { name ->
                    TelemetrySlotMode.fromStorageName(name)
                },
                activeTelemetryGauge = json.optString("activeTelemetryGauge", fallback.activeTelemetryGauge.name).let { name ->
                    ActiveTelemetryGauge.fromStorageName(name)
                },
                telemetryTripMode = json.optString("telemetryTripMode", fallback.telemetryTripMode.name).let { name ->
                    TelemetryTripMode.fromStorageName(name)
                },
                showTelemetryGaugeOnAuto = json.optBoolean("showTelemetryGaugeOnAuto", fallback.showTelemetryGaugeOnAuto),
                gForceCometTailSeconds = json.optDouble(
                    "gForceCometTailSeconds",
                    fallback.gForceCometTailSeconds.toDouble()
                ).toFloat().coerceIn(
                    TelemetryGaugeState.MIN_COMET_TAIL_SECONDS,
                    TelemetryGaugeState.MAX_COMET_TAIL_SECONDS
                ),
                gForceCalibrationLatOffset = json.optDouble(
                    "gForceCalibrationLatOffset",
                    fallback.gForceCalibrationLatOffset
                ).takeIf { it.isFinite() }?.coerceIn(-1.5, 1.5) ?: fallback.gForceCalibrationLatOffset,
                gForceCalibrationLongOffset = json.optDouble(
                    "gForceCalibrationLongOffset",
                    fallback.gForceCalibrationLongOffset
                ).takeIf { it.isFinite() }?.coerceIn(-1.5, 1.5) ?: fallback.gForceCalibrationLongOffset,
                minTripDistanceMiles = json.optDouble(
                    "minTripDistanceMiles",
                    fallback.minTripDistanceMiles.toDouble()
                ).toFloat().coerceIn(
                    RadarHudSettings.MIN_TRIP_DISTANCE_MILES,
                    RadarHudSettings.MAX_TRIP_DISTANCE_MILES
                ),
                minTripDurationMinutes = json.optInt("minTripDurationMinutes", fallback.minTripDurationMinutes).coerceIn(
                    RadarHudSettings.MIN_TRIP_DURATION_MINUTES,
                    RadarHudSettings.MAX_TRIP_DURATION_MINUTES
                ),
                cockpitUpcomingStepsCount = json.optInt(
                    "cockpitUpcomingStepsCount",
                    fallback.clampedCockpitUpcomingStepsCount
                ).coerceIn(
                    RadarHudSettings.MIN_COCKPIT_UPCOMING_STEPS_COUNT,
                    RadarHudSettings.MAX_COCKPIT_UPCOMING_STEPS_COUNT
                ),
                highwayPreGateLookaheadMiles = RadarHudSettings.snapHighwayPreGateLookaheadMiles(
                    json.optDouble(
                        "highwayPreGateLookaheadMiles",
                        fallback.clampedHighwayPreGateLookaheadMiles.toDouble()
                    ).toFloat()
                ),
                cityPreGateLookaheadMiles = RadarHudSettings.snapCityPreGateLookaheadMiles(
                    json.optDouble(
                        "cityPreGateLookaheadMiles",
                        fallback.clampedCityPreGateLookaheadMiles.toDouble()
                    ).toFloat()
                ),
                highwayCompoundTurnGapMiles = RadarHudSettings.snapHighwayCompoundTurnGapMiles(
                    json.optDouble(
                        "highwayCompoundTurnGapMiles",
                        fallback.clampedHighwayCompoundTurnGapMiles.toDouble()
                    ).toFloat()
                ),
                cityCompoundTurnGapMiles = RadarHudSettings.snapCityCompoundTurnGapMiles(
                    json.optDouble(
                        "cityCompoundTurnGapMiles",
                        fallback.clampedCityCompoundTurnGapMiles.toDouble()
                    ).toFloat()
                ),
                wazeAlertFilters = WazeAlertFilterConfig(
                    policeEnabled = json.optBoolean("wazeFilterPolice", fallback.wazeAlertFilters.policeEnabled),
                    accidentsEnabled = json.optBoolean("wazeFilterAccidents", fallback.wazeAlertFilters.accidentsEnabled),
                    roadClosuresEnabled = json.optBoolean("wazeFilterRoadClosures", fallback.wazeAlertFilters.roadClosuresEnabled),
                    roadHazardsEnabled = json.optBoolean("wazeFilterRoadHazards", fallback.wazeAlertFilters.roadHazardsEnabled),
                    shoulderCarEnabled = json.optBoolean("wazeFilterShoulderCar", fallback.wazeAlertFilters.shoulderCarEnabled),
                    weatherHazardsEnabled = json.optBoolean("wazeFilterWeatherHazards", fallback.wazeAlertFilters.weatherHazardsEnabled),
                    trafficJamsEnabled = json.optBoolean("wazeFilterTrafficJams", fallback.wazeAlertFilters.trafficJamsEnabled)
                ),
                showRoadControlsEnabled = json.optBoolean("showRoadControlsEnabled", fallback.showRoadControlsEnabled),
                roadControlLearningEnabled = json.optBoolean("roadControlLearningEnabled", fallback.roadControlLearningEnabled),
                roadControlDownloadRadiusMi = com.example.service.sanitizeRoadControlRadiusMi(
                    json.optInt("roadControlDownloadRadiusMi", fallback.clampedRoadControlDownloadRadiusMi)
                ),
                roadControlWeeklyWifiAutoRefreshEnabled = json.optBoolean(
                    "roadControlWeeklyWifiAutoRefreshEnabled",
                    fallback.roadControlWeeklyWifiAutoRefreshEnabled
                ),
                showWazeHeatmapEnabled = json.optBoolean(
                    "showWazeHeatmapEnabled",
                    fallback.showWazeHeatmapEnabled
                ),
                garageMuteAllowKa = json.optBoolean("garageMuteAllowKa", fallback.garageMuteAllowKa),
                garageMuteAllowLaser = json.optBoolean("garageMuteAllowLaser", fallback.garageMuteAllowLaser),
                garageMuteAllowPop = json.optBoolean("garageMuteAllowPop", fallback.garageMuteAllowPop),
                garagePriorityExemptZoneIds = garageExemptZoneIds,
                twistyRouteEnabled = json.optBoolean("twistyRouteEnabled", fallback.twistyRouteEnabled),
                twistyWindingness = json.optString("twistyWindingness", fallback.twistyWindingness.name).let { name ->
                    TwistyLevel.entries.firstOrNull { it.name.equals(name.trim(), ignoreCase = true) }
                        ?: fallback.twistyWindingness
                },
                twistyHilliness = json.optString("twistyHilliness", fallback.twistyHilliness.name).let { name ->
                    TwistyLevel.entries.firstOrNull { it.name.equals(name.trim(), ignoreCase = true) }
                        ?: fallback.twistyHilliness
                },
                twistyMaxDetourCap = json.optString("twistyMaxDetourCap", fallback.twistyMaxDetourCap.name).let { name ->
                    TwistyDetourCap.entries.firstOrNull { it.name.equals(name.trim(), ignoreCase = true) }
                        ?: fallback.twistyMaxDetourCap
                },
                mapTileCacheMaxMb = sanitizeMapTileCacheMaxMb(
                    json.optInt("mapTileCacheMaxMb", fallback.clampedMapTileCacheMaxMb)
                ),
                thinNavEnabled = json.optBoolean("thinNavEnabled", fallback.thinNavEnabled),
                thinNavEtaDeadbandMinutes = RadarHudSettings.sanitizeThinNavEtaDeadbandMinutes(
                    json.optInt("thinNavEtaDeadbandMinutes", fallback.clampedThinNavEtaDeadbandMinutes)
                )
            )
        } catch (_: Exception) {
            fallback
        }
    }
}
