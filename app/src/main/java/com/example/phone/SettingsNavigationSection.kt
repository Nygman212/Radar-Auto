package com.example.phone

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.AltRoute
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Landscape
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.Navigation
import androidx.compose.material.icons.filled.ReportProblem
import androidx.compose.material.icons.filled.Route
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Traffic
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.BuildConfig
import com.example.R
import com.example.db.LearnedRoadControlEntity
import com.example.overlays.MachEHeadlightController
import com.example.service.ROAD_CONTROL_RADIUS_OPTIONS_MI
import com.example.service.RoadControlLearningEngine
import com.example.state.ActiveTelemetryGauge
import com.example.state.DriverModeSilo
import com.example.state.DriverModeUiPolicy
import com.example.state.HighwayFollowZoomMode
import com.example.state.MachEHeadlightMode
import com.example.state.MapStyleMode
import com.example.state.MapViewTheme
import com.example.state.RadarAppState
import com.example.state.RadarHudSettings
import com.example.state.RoadControlCacheSyncState
import com.example.state.SabreStatus
import com.example.state.TelemetrySlotMode
import com.example.state.TelemetryTripMode
import com.example.state.TwistyDetourCap
import com.example.state.TwistyLevel
import com.example.state.WazeAlertFilterConfig
import com.example.ui.theme.MonoFontFamily
import com.example.ui.theme.RadarTheme
import java.text.SimpleDateFormat
import java.time.Instant
import java.time.ZoneId
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 2-minute (`120_000L`) refresh cadence for solar/daytime and relative-time displays in
 * Navigation, Cameras, and Road Controls settings (`AUD-12`).
 */
const val SOLAR_TICKER_INTERVAL_MS: Long = 120_000L

/**
 * Quantizes valid GPS coordinates to 0.01 deg (~1.1 km) for solar sunrise/sunset UI calculations
 * so continuous 1-5 Hz driving telemetry does not trigger recomposition churn.
 */
internal fun quantizeSolarCoordinates(
    latitude: Double?,
    longitude: Double?
): Pair<Double, Double>? {
    if (latitude == null || longitude == null) return null
    if (!MachEHeadlightController.isValidGpsCoordinates(latitude, longitude)) return null
    return ((latitude * 100.0).roundToInt() / 100.0) to ((longitude * 100.0).roundToInt() / 100.0)
}

/**
 * Cancellation-safe 2-minute `produceState` clock ticker (`AUD-12`) replacing per-recomposition
 * `System.currentTimeMillis()` / `ZonedDateTime.now()` calls for solar & relative-time UI.
 */
@Composable
internal fun rememberTwoMinuteClockEpochMs(
    intervalMs: Long = SOLAR_TICKER_INTERVAL_MS
): Long {
    val safeIntervalMs = intervalMs.coerceAtLeast(1_000L)
    val initialNowMs = remember(safeIntervalMs) { System.currentTimeMillis() }
    val nowMs by produceState(initialValue = initialNowMs, key1 = safeIntervalMs) {
        while (true) {
            try {
                delay(safeIntervalMs)
            } catch (ce: CancellationException) {
                throw ce
            }
            value = System.currentTimeMillis()
        }
    }
    return nowMs
}

private data class TelemetrySettingsUiSnapshot(
    val activeGauge: ActiveTelemetryGauge,
    val tripMode: TelemetryTripMode,
    val liveAutoClearDeadlineMs: Long?,
    val lastResetFeedback: String?,
    val calibrationFeedback: String?
)

/**
 * Pure-JVM relative timestamp formatter for regional OSM cache sync summaries.
 */
internal fun formatOsmCacheLastUpdated(
    lastSyncEpochMs: Long,
    nowMs: Long = System.currentTimeMillis()
): String {
    if (lastSyncEpochMs <= 0L) return "Never synced"
    val ageMs = (nowMs - lastSyncEpochMs).coerceAtLeast(0L)
    val ageMinutes = ageMs / 60_000L
    val ageHours = ageMs / 3_600_000L
    val ageDays = ageMs / 86_400_000L
    return when {
        ageMinutes < 1L -> "Just now"
        ageMinutes < 60L -> "${ageMinutes}m ago"
        ageHours < 24L -> "${ageHours}h ago"
        ageDays <= 14L -> "${ageDays}d ago"
        else -> SimpleDateFormat("MMM d", Locale.US).format(Date(lastSyncEpochMs))
    }
}

/**
 * Pure-JVM 1-line summary formatter for the Cameras & WzSabre top-level accordion header.
 */
internal fun formatCamerasWzSabreAccordionSummary(
    speedCameraCount: Int,
    redLightCameraCount: Int,
    wazeEnabledCount: Int,
    wazeTotalCount: Int = WazeAlertFilterConfig.TOTAL_CATEGORY_COUNT,
    sabreHandshakeConfirmed: Boolean,
    sabreHasError: Boolean
): String {
    val sabrePart = when {
        sabreHasError -> "WzSabre Err"
        sabreHandshakeConfirmed -> "WzSabre OK"
        else -> "WzSabre Standby"
    }
    return "$sabrePart • $speedCameraCount SC / $redLightCameraCount RLC • $wazeEnabledCount/$wazeTotalCount Waze"
}

/**
 * Pure-JVM 1-line summary formatter for the Road Controls top-level accordion header.
 */
internal fun formatRoadControlsAccordionSummary(
    showRoadControlsEnabled: Boolean,
    syncState: RoadControlCacheSyncState
): String {
    val pinState = if (showRoadControlsEnabled) "Pins On" else "Off"
    val cachePart = when {
        syncState.isSyncing -> "Syncing OSM…"
        syncState.totalCachedCount > 0 ->
            "${syncState.cachedTrafficLightCount} Lights • ${syncState.cachedStopSignCount} Stops"
        else -> "No OSM Cache"
    }
    return "$pinState • $cachePart"
}

/**
 * Pure-JVM 1-line summary formatter for the HUD, Gauges & Timing top-level accordion header.
 */
internal fun formatHudGaugesTimingAccordionSummary(
    topHudFontLabel: String,
    upcomingStepsCount: Int,
    showAltitudeInStatusPill: Boolean,
    isStandardMode: Boolean,
    telemetrySlotLabel: String
): String {
    val altPart = if (showAltitudeInStatusPill) "Alt On" else "Alt Off"
    return if (isStandardMode) {
        "$topHudFontLabel HUD • $upcomingStepsCount Steps • $altPart"
    } else {
        "$topHudFontLabel HUD • $upcomingStepsCount Steps • $telemetrySlotLabel"
    }
}

/**
 * Reusable collapsed-by-default nested sub-accordion styled identically to Waze Filters.
 * Read-only expand/collapse toggles remain responsive at any speed regardless of motion lock.
 */
@Composable
internal fun SettingsSubAccordionCard(
    title: String,
    subtitle: String,
    icon: ImageVector,
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
    testTag: String,
    badgeText: String? = null,
    badgeTestTag: String? = null,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    val colors = RadarTheme.colors
    val chevronRotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = tween(durationMillis = 200),
        label = "settingsSubAccordionChevron_$testTag"
    )

    Card(
        colors = CardDefaults.cardColors(containerColor = colors.cardElevated),
        border = BorderStroke(
            width = 1.dp,
            color = if (expanded) colors.accent.copy(alpha = 0.55f) else colors.outline
        ),
        shape = RoundedCornerShape(14.dp),
        modifier = modifier
            .fillMaxWidth()
            .animateContentSize()
            .testTag(testTag)
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .clickable(
                        role = Role.Button,
                        onClick = onToggleExpanded
                    )
                    .testTag("${testTag}_header")
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = colors.accent,
                    modifier = Modifier.size(18.dp)
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (!badgeText.isNullOrBlank()) {
                    SolidStatusBadge(
                        text = badgeText,
                        containerColor = colors.accentContainer,
                        contentColor = colors.onAccentContainer,
                        modifier = if (badgeTestTag != null) Modifier.testTag(badgeTestTag) else Modifier
                    )
                }
                Icon(
                    imageVector = Icons.Default.ExpandMore,
                    contentDescription = if (expanded) "Collapse $title" else "Expand $title",
                    tint = if (expanded) colors.accent else colors.textSecondary,
                    modifier = Modifier
                        .size(22.dp)
                        .rotate(chevronRotation)
                )
            }

            if (expanded) {
                HorizontalDivider(thickness = 1.dp, color = colors.divider)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    content = content
                )
            }
        }
    }
}

/**
 * Full content for Accordion 5 (**Navigation & Map** — Map + Routing only):
 * - Map Base Layer, Theme & Lighting Schedule (Both modes)
 * - TomTom Traffic, Speed Auto-Zoom + Highway Follow-Zoom (`WIDE`/`TIGHT`), Route Avoidances (Both modes)
 * - Enthusiast-only Driver's Route (`> 5 mi`) master toggle + Windingness / Hilliness / Max Detour Cap
 * - Collapsed-by-default **Map Overlays & Headlights** sub-accordion (SABRE Heatmap, NEXRAD Weather,
 *   Enthusiast-only Overhead Aircraft, and Headlight Mode + Sunrise/Sunset Offset)
 */
@Composable
internal fun SettingsNavigationAndMapContent(
    viewModel: RadarHudViewModel,
    settings: RadarHudSettings,
    uiPolicy: DriverModeUiPolicy = DriverModeSilo.uiPolicyFor(RadarAppState.driverMode.value),
    isMotionLocked: Boolean,
    onRequirePassengerConfirm: () -> Unit
) {
    val colors = RadarTheme.colors
    val carDarkMode by RadarAppState.carDarkMode.collectAsStateWithLifecycle()
    val solarCoordsFlow = remember(viewModel) {
        RadarAppState.currentLocation
            .map { loc ->
                loc?.takeIf { MachEHeadlightController.isValidGpsFix(it) }?.let { valid ->
                    quantizeSolarCoordinates(valid.latitude, valid.longitude)
                }
            }
            .distinctUntilChanged()
    }
    val initialSolarCoords = remember(viewModel) {
        RadarAppState.currentLocation.value
            ?.takeIf { MachEHeadlightController.isValidGpsFix(it) }
            ?.let { valid -> quantizeSolarCoordinates(valid.latitude, valid.longitude) }
    }
    val solarCoords by solarCoordsFlow.collectAsStateWithLifecycle(initialValue = initialSolarCoords)

    val isPrecipitatingFlow = remember(viewModel) {
        RadarAppState.ambientWeather
            .map { it?.isPrecipitating == true }
            .distinctUntilChanged()
    }
    val initialIsPrecipitating = remember(viewModel) {
        RadarAppState.ambientWeather.value?.isPrecipitating == true
    }
    val isPrecipitating by isPrecipitatingFlow.collectAsStateWithLifecycle(
        initialValue = initialIsPrecipitating
    )

    val normalizedMapTheme = settings.mapViewTheme.normalizedForTomTom()
    val tomTomKeyRevision by RadarAppState.tomTomKeyRevision.collectAsStateWithLifecycle()
    val hasTomTomKey = remember(tomTomKeyRevision) {
        com.example.service.MapsConfig.hasConfiguredTomTomKey()
    }
    val activeMapProviderLabel = if (hasTomTomKey) {
        "TomTom BYOK (Vector Street, Satellite & Live Traffic)"
    } else {
        "OpenStreetMap Free Default (Street Map & OSRM Routing)"
    }

    val solarNowMs = rememberTwoMinuteClockEpochMs()
    val solarNow = remember(solarNowMs) {
        Instant.ofEpochMilli(solarNowMs).atZone(ZoneId.systemDefault())
    }
    val headlightsNowOn = remember(
        settings.machEHeadlightMode,
        settings.headlightSolarOffsetMinutes,
        solarCoords,
        carDarkMode,
        solarNow,
        settings.lastValidGpsLat,
        settings.lastValidGpsLng,
        isPrecipitating
    ) {
        MachEHeadlightController.shouldEnableHeadlights(
            mode = settings.machEHeadlightMode,
            offsetMinutes = settings.headlightSolarOffsetMinutes,
            latitude = solarCoords?.first,
            longitude = solarCoords?.second,
            carIsDarkMode = carDarkMode,
            now = solarNow,
            persistedLatitude = settings.lastValidGpsLat,
            persistedLongitude = settings.lastValidGpsLng,
            isPrecipitating = isPrecipitating
        )
    }
    val daytimeWindowSummary = remember(
        solarCoords,
        settings.headlightSolarOffsetMinutes,
        solarNow,
        settings.lastValidGpsLat,
        settings.lastValidGpsLng
    ) {
        MachEHeadlightController.formatDaytimeWindowSummary(
            latitude = solarCoords?.first,
            longitude = solarCoords?.second,
            offsetMinutes = settings.headlightSolarOffsetMinutes,
            now = solarNow,
            persistedLatitude = settings.lastValidGpsLat,
            persistedLongitude = settings.lastValidGpsLng
        )
    }

    var lockedSliderBounceKey by remember { mutableIntStateOf(0) }
    fun guardPassengerEdit(action: () -> Unit) {
        if (isMotionLocked) {
            onRequirePassengerConfirm()
        } else {
            action()
        }
    }
    fun guardPassengerSliderEdit(action: () -> Unit) {
        if (isMotionLocked) {
            lockedSliderBounceKey++
            onRequirePassengerConfirm()
        } else {
            action()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("section_map_style"),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (isMotionLocked) {
            Card(
                colors = CardDefaults.cardColors(containerColor = colors.cardElevated),
                border = BorderStroke(1.dp, colors.accent.copy(alpha = 0.5f)),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("settings_navigation_map_motion_lock_banner")
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Lock,
                        contentDescription = "Motion locked",
                        tint = colors.accent,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = "Locked above 5 mph — tap any control to confirm passenger access.",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textSecondary,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }

        // 1. Map View, Style & Overlays
        Text(
            text = "Active Map Provider: $activeMapProviderLabel",
            style = MaterialTheme.typography.bodySmall,
            color = colors.textSecondary,
            modifier = Modifier.testTag("settings_active_map_provider_label")
        )

        Text(
            text = "Map View Layer (Street / Satellite / Hybrid)",
            style = MaterialTheme.typography.labelMedium,
            color = colors.accent
        )
        val isSatelliteOrHybridSelected = normalizedMapTheme == MapViewTheme.SATELLITE && hasTomTomKey
        FlowWrapRow(
            horizontalSpacing = 8.dp,
            verticalSpacing = 6.dp
        ) {
            FilterChip(
                selected = !isSatelliteOrHybridSelected,
                onClick = {
                    guardPassengerEdit {
                        val streetTarget = if (normalizedMapTheme == MapViewTheme.SATELLITE) {
                            MapViewTheme.AUTO_ADAPTIVE
                        } else {
                            normalizedMapTheme
                        }
                        viewModel.saveSettings(settings.copy(mapViewTheme = streetTarget))
                    }
                },
                label = { Text("Street") },
                colors = settingsThemeFilterChipColors(),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("settings_map_layer_chip_street")
            )
            FilterChip(
                selected = isSatelliteOrHybridSelected,
                enabled = hasTomTomKey,
                onClick = {
                    guardPassengerEdit {
                        if (hasTomTomKey) {
                            viewModel.saveSettings(settings.copy(mapViewTheme = MapViewTheme.SATELLITE))
                        }
                    }
                },
                label = { Text(if (hasTomTomKey) "Satellite / Hybrid" else "Satellite / Hybrid (Requires TomTom Key)") },
                colors = settingsThemeFilterChipColors(),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("settings_map_layer_chip_satellite_hybrid")
            )
        }
        if (!hasTomTomKey) {
            Text(
                text = "Free Zero-Key Mode uses OpenStreetMap street tiles (Day & Night). Add a free TomTom API key in API Keys & Services to unlock Satellite/Hybrid imagery and live traffic flow.",
                style = MaterialTheme.typography.bodySmall,
                color = colors.textSecondary,
                modifier = Modifier.testTag("settings_map_provider_byok_note")
            )
        }

        HorizontalDivider(thickness = 1.dp, color = colors.divider)

        Text(
            text = "Map Theme & Palette",
            style = MaterialTheme.typography.labelMedium,
            color = colors.accent
        )
        FlowWrapRow(
            horizontalSpacing = 8.dp,
            verticalSpacing = 6.dp
        ) {
            MapViewTheme.PRIMARY_THEMES.forEach { theme ->
                val requiresTomTom = theme == MapViewTheme.SATELLITE
                val chipEnabled = !requiresTomTom || hasTomTomKey
                FilterChip(
                    selected = normalizedMapTheme == theme && chipEnabled,
                    enabled = chipEnabled,
                    onClick = {
                        guardPassengerEdit {
                            if (chipEnabled) {
                                viewModel.saveSettings(settings.copy(mapViewTheme = theme))
                            }
                        }
                    },
                    label = {
                        Text(
                            if (requiresTomTom && !hasTomTomKey) {
                                "${theme.shortLabel} (TomTom Key)"
                            } else {
                                theme.shortLabel
                            }
                        )
                    },
                    colors = settingsThemeFilterChipColors(),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("settings_map_view_chip_${theme.name.lowercase()}")
                )
            }
        }

        HorizontalDivider(thickness = 1.dp, color = colors.divider)

        Text(
            text = "Auto Map Lighting Schedule",
            style = MaterialTheme.typography.labelMedium,
            color = colors.textSecondary
        )
        FlowWrapRow(
            horizontalSpacing = 8.dp,
            verticalSpacing = 6.dp
        ) {
            MapStyleMode.entries.forEach { mode ->
                FilterChip(
                    selected = settings.mapStyleMode == mode,
                    onClick = {
                        guardPassengerEdit {
                            val syncedViewTheme = when {
                                mode == MapStyleMode.DARK && settings.mapViewTheme == MapViewTheme.DAYLIGHT_CRISP ->
                                    MapViewTheme.AUTO_ADAPTIVE
                                mode == MapStyleMode.LIGHT && settings.mapViewTheme == MapViewTheme.STEALTH_DARK ->
                                    MapViewTheme.AUTO_ADAPTIVE
                                else -> settings.mapViewTheme
                            }
                            viewModel.saveSettings(
                                settings.copy(
                                    mapStyleMode = mode,
                                    mapViewTheme = syncedViewTheme
                                )
                            )
                        }
                    },
                    label = { Text(mode.label) },
                    colors = settingsThemeFilterChipColors(),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("map_style_chip_${mode.name.lowercase()}")
                )
            }
        }

        HorizontalDivider(thickness = 1.dp, color = colors.divider)

        ToggleSettingRow(
            icon = Icons.Default.Traffic,
            title = "TomTom Orbis Traffic & Incidents",
            subtitle = "Overlay live Orbis flow tiles and incident markers on map",
            checked = settings.showTrafficLayer,
            onCheckedChange = { enabled ->
                guardPassengerEdit { viewModel.saveSettings(settings.copy(showTrafficLayer = enabled)) }
            },
            testTag = "settings_toggle_traffic"
        )
        ToggleSettingRow(
            icon = Icons.Default.Speed,
            title = stringResource(R.string.speed_auto_zoom_title),
            subtitle = stringResource(R.string.speed_auto_zoom_subtitle),
            checked = settings.speedAutoZoomEnabled,
            onCheckedChange = { enabled ->
                guardPassengerEdit { viewModel.saveSettings(settings.copy(speedAutoZoomEnabled = enabled)) }
            },
            testTag = "settings_toggle_speed_auto_zoom"
        )
        AnimatedVisibility(
            visible = settings.speedAutoZoomEnabled,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut()
        ) {
            HighwayFollowZoomSelector(
                selectedMode = settings.highwayFollowZoomMode,
                isMotionLocked = isMotionLocked,
                onSelectMode = { mode ->
                    guardPassengerEdit {
                        if (mode != settings.highwayFollowZoomMode) {
                            viewModel.saveSettings(settings.copy(highwayFollowZoomMode = mode))
                        }
                    }
                }
            )
        }
        ToggleSettingRow(
            icon = Icons.AutoMirrored.Filled.AltRoute,
            title = stringResource(R.string.avoid_tolls_label),
            subtitle = "Exclude toll roads from TomTom Extended Routing & Matrix ETAs",
            checked = settings.avoidTolls,
            onCheckedChange = { enabled ->
                guardPassengerEdit { if (enabled != settings.avoidTolls) viewModel.toggleAvoidTolls() }
            },
            testTag = "settings_toggle_avoid_tolls"
        )
        ToggleSettingRow(
            icon = Icons.AutoMirrored.Filled.AltRoute,
            title = stringResource(R.string.avoid_highways_label),
            subtitle = "Prefer surface roads over motorways when routing",
            checked = settings.avoidHighways,
            onCheckedChange = { enabled ->
                guardPassengerEdit { if (enabled != settings.avoidHighways) viewModel.toggleAvoidHighways() }
            },
            testTag = "settings_toggle_avoid_highways"
        )
        // Enthusiast-only Driver's Route (> 5 mi) controls
        if (uiPolicy.isEnthusiastMode) {
            HorizontalDivider(thickness = 1.dp, color = colors.divider)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("settings_twisty_route_section"),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                ToggleSettingRow(
                    icon = Icons.Default.Route,
                    title = "Driver's Route (> 5 mi)",
                    subtitle = "Prefer winding scenic backroads on initial TomTom route plans",
                    checked = settings.twistyRouteEnabled,
                    onCheckedChange = { enabled ->
                        guardPassengerEdit { viewModel.setTwistyRouteEnabled(enabled) }
                    },
                    testTag = "settings_toggle_twisty_route"
                )
                AnimatedVisibility(
                    visible = settings.twistyRouteEnabled,
                    enter = expandVertically() + fadeIn(),
                    exit = shrinkVertically() + fadeOut()
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 28.dp, top = 2.dp, bottom = 4.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "Windingness",
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.accent
                        )
                        FlowWrapRow(
                            horizontalSpacing = 8.dp,
                            verticalSpacing = 6.dp
                        ) {
                            TwistyLevel.entries.forEach { level ->
                                FilterChip(
                                    selected = settings.twistyWindingness == level,
                                    onClick = {
                                        guardPassengerEdit { viewModel.setTwistyWindingness(level) }
                                    },
                                    label = {
                                        Text(
                                            text = level.label,
                                            maxLines = 1,
                                            softWrap = false,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    },
                                    colors = settingsThemeFilterChipColors(),
                                    modifier = Modifier
                                        .heightIn(min = 48.dp)
                                        .testTag("settings_twisty_windingness_${level.name.lowercase()}")
                                )
                            }
                        }

                        Text(
                            text = "Hilliness",
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.accent
                        )
                        FlowWrapRow(
                            horizontalSpacing = 8.dp,
                            verticalSpacing = 6.dp
                        ) {
                            TwistyLevel.entries.forEach { level ->
                                FilterChip(
                                    selected = settings.twistyHilliness == level,
                                    onClick = {
                                        guardPassengerEdit { viewModel.setTwistyHilliness(level) }
                                    },
                                    label = {
                                        Text(
                                            text = level.label,
                                            maxLines = 1,
                                            softWrap = false,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    },
                                    colors = settingsThemeFilterChipColors(),
                                    modifier = Modifier
                                        .heightIn(min = 48.dp)
                                        .testTag("settings_twisty_hilliness_${level.name.lowercase()}")
                                )
                            }
                        }

                        Text(
                            text = "Max Detour Cap",
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.accent
                        )
                        FlowWrapRow(
                            horizontalSpacing = 8.dp,
                            verticalSpacing = 6.dp
                        ) {
                            TwistyDetourCap.entries.forEach { cap ->
                                FilterChip(
                                    selected = settings.twistyMaxDetourCap == cap,
                                    onClick = {
                                        guardPassengerEdit { viewModel.setTwistyMaxDetourCap(cap) }
                                    },
                                    label = {
                                        Text(
                                            text = cap.label,
                                            maxLines = 1,
                                            softWrap = false,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    },
                                    colors = settingsThemeFilterChipColors(),
                                    modifier = Modifier
                                        .heightIn(min = 48.dp)
                                        .testTag("settings_twisty_detour_cap_${cap.name.lowercase()}")
                                )
                            }
                        }
                    }
                }
                Text(
                    text = "Applies to initial TomTom route plans (5–500 mi); omitted on zero-key OSRM fallback.",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textSecondary,
                    modifier = Modifier.testTag("settings_twisty_route_note")
                )
            }
        }

        // Collapsed-by-default Map Overlays & Headlights sub-accordion
        HorizontalDivider(thickness = 1.dp, color = colors.divider)
        var overlaysHeadlightsExpanded by rememberSaveable { mutableStateOf(false) }
        SettingsSubAccordionCard(
            title = "Map Overlays & Headlights",
            subtitle = "Heatmap, NEXRAD, aircraft & headlight automation",
            icon = Icons.Default.Layers,
            badgeText = if (headlightsNowOn) "Lights ON" else "DRL",
            expanded = overlaysHeadlightsExpanded,
            onToggleExpanded = { overlaysHeadlightsExpanded = !overlaysHeadlightsExpanded },
            testTag = "settings_sub_accordion_map_overlays_headlights"
        ) {
            ToggleSettingRow(
                icon = Icons.Default.Layers,
                title = "SABRE Trap Heatmap Overlay",
                subtitle = "Highlight recurring speed trap zones on map",
                checked = settings.showSabreHeatmapLayer,
                onCheckedChange = { enabled ->
                    guardPassengerEdit { viewModel.saveSettings(settings.copy(showSabreHeatmapLayer = enabled)) }
                }
            )
            ToggleSettingRow(
                icon = Icons.Default.Layers,
                title = "NEXRAD Weather Radar Layer",
                subtitle = "Overlay live precipitation tiles",
                checked = settings.showWeatherRadarLayer,
                onCheckedChange = { enabled ->
                    guardPassengerEdit { viewModel.saveSettings(settings.copy(showWeatherRadarLayer = enabled)) }
                }
            )
            if (uiPolicy.showGranularNavigationSliders) {
                ToggleSettingRow(
                    icon = Icons.Default.Layers,
                    title = "Overhead Aircraft Layer",
                    subtitle = "Show nearby ADS-B enforcement aircraft",
                    checked = settings.showAircraftLayer,
                    onCheckedChange = { enabled ->
                        guardPassengerEdit { viewModel.saveSettings(settings.copy(showAircraftLayer = enabled)) }
                    },
                    testTag = "settings_toggle_aircraft_layer"
                )
            }

            // Headlight Mode & Sunrise/Sunset Solar Offset (single offset control)
            HorizontalDivider(thickness = 1.dp, color = colors.divider)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.DirectionsCar,
                        contentDescription = null,
                        tint = colors.accent,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = stringResource(R.string.mache_headlight_section_title),
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.accent
                    )
                }
                SolidStatusBadge(
                    text = if (headlightsNowOn) "Headlights ON" else "Daytime DRL",
                    containerColor = colors.accentContainer,
                    contentColor = colors.onAccentContainer
                )
            }
            FlowWrapRow(
                horizontalSpacing = 8.dp,
                verticalSpacing = 6.dp
            ) {
                MachEHeadlightMode.entries.forEach { mode ->
                    FilterChip(
                        selected = settings.machEHeadlightMode == mode,
                        onClick = {
                            guardPassengerEdit {
                                viewModel.saveSettings(settings.copy(machEHeadlightMode = mode))
                            }
                        },
                        label = {
                            Text(
                                text = mode.shortLabel,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                        },
                        colors = settingsThemeFilterChipColors(),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("mache_headlight_mode_${mode.name.lowercase()}")
                    )
                }
            }
            Text(
                text = stringResource(R.string.mache_headlight_auto_dark_note),
                style = MaterialTheme.typography.bodySmall,
                color = colors.textSecondary
            )
            if (uiPolicy.showGranularNavigationSliders && settings.machEHeadlightMode == MachEHeadlightMode.SUNRISE_SUNSET) {
                key(lockedSliderBounceKey) {
                    SliderSettingRow(
                        title = stringResource(R.string.mache_headlight_offset_title),
                        value = settings.headlightSolarOffsetMinutes.toFloat(),
                        valueRange = 0f..100f,
                        valueFormatter = { "${it.roundToInt()} min" },
                        onValueCommitted = { offset ->
                            guardPassengerSliderEdit {
                                viewModel.saveSettings(
                                    settings.copy(headlightSolarOffsetMinutes = offset.roundToInt().coerceIn(0, 100))
                                )
                            }
                        },
                        testTag = "mache_headlight_offset_slider"
                    )
                }
                Text(
                    text = "$daytimeWindowSummary • Auto-refreshes every 2 min",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textSecondary
                )
            }
        }
    }
}

/**
 * Full content for Accordion 6 (**HUD, Gauges & Timing**):
 * - Top visible in BOTH modes (guarantees non-empty `STANDARD` drawer):
 *   - Top HUD Text Size (`Standard / Large / XL`)
 *   - Cockpit Upcoming Steps (`3 | 4`)
 *   - Altitude in Top-Right Status Pill
 * - Enthusiast-only collapsed-by-default `rememberSaveable` sub-accordions:
 *   - **Speedometer Telemetry & G-Force** (Slot selector, AA toggle, L/1/2, Comet Tail, Zero/Calibrate)
 *   - **Driving & Corridor Filters**
 *   - **Turn Preview Timing (Highway & City)**
 */
@Composable
internal fun SettingsHudGaugesTimingContent(
    viewModel: RadarHudViewModel,
    settings: RadarHudSettings,
    uiPolicy: DriverModeUiPolicy = DriverModeSilo.uiPolicyFor(RadarAppState.driverMode.value),
    isMotionLocked: Boolean,
    onRequirePassengerConfirm: () -> Unit
) {
    val colors = RadarTheme.colors
    var telemetryExpanded by rememberSaveable { mutableStateOf(false) }
    var corridorFiltersExpanded by rememberSaveable { mutableStateOf(false) }
    var turnPreviewExpanded by rememberSaveable { mutableStateOf(false) }

    fun guardPassengerEdit(action: () -> Unit) {
        if (isMotionLocked) {
            onRequirePassengerConfirm()
        } else {
            action()
        }
    }

    val isHighwayPreset = abs(settings.corridorWidthMeters - 45f) < 3f &&
        abs(settings.lookaheadMiles - 6.0f) < 0.3f &&
        abs(settings.alertThresholdMiles - 1.5f) < 0.2f
    val isCityPreset = abs(settings.corridorWidthMeters - 30f) < 3f &&
        abs(settings.lookaheadMiles - 2.5f) < 0.3f &&
        abs(settings.alertThresholdMiles - 0.8f) < 0.2f
    val corridorPresetBadge = when {
        isHighwayPreset -> "Highway"
        isCityPreset -> "City"
        else -> "Custom"
    }
    val turnPreviewBadge = if (RadarHudSettings.isTurnPreviewAlways(settings.clampedHighwayPreGateLookaheadMiles)) {
        "Always"
    } else {
        String.format(Locale.US, "%.1f mi", settings.clampedHighwayPreGateLookaheadMiles)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("section_hud_gauges_timing"),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (isMotionLocked) {
            Card(
                colors = CardDefaults.cardColors(containerColor = colors.cardElevated),
                border = BorderStroke(1.dp, colors.accent.copy(alpha = 0.5f)),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("settings_hud_gauges_timing_motion_lock_banner")
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Lock,
                        contentDescription = "Motion locked",
                        tint = colors.accent,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = "Locked above 5 mph — tap any control to confirm passenger access.",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textSecondary,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }

        // 1. Top HUD Text Scale (Both modes)
        Box(modifier = Modifier.fillMaxWidth()) {
            SettingsTopHudFontScaleSection(viewModel = viewModel)
            if (isMotionLocked) {
                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .clickable(
                            role = Role.Button,
                            onClick = onRequirePassengerConfirm
                        )
                        .testTag("settings_top_hud_font_scale_motion_lock_overlay")
                )
            }
        }

        // 2. Cockpit Upcoming Steps (3 | 4) (Both modes)
        HorizontalDivider(thickness = 1.dp, color = colors.divider)
        val selectedUpcomingSteps = settings.clampedCockpitUpcomingStepsCount
        Column(
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.testTag("settings_cockpit_upcoming_steps_section")
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 8.dp)
                ) {
                    Text(
                        text = stringResource(R.string.cockpit_upcoming_steps_title),
                        style = MaterialTheme.typography.titleSmall,
                        color = colors.textPrimary
                    )
                    Text(
                        text = stringResource(R.string.cockpit_upcoming_steps_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textSecondary
                    )
                }
                SolidStatusBadge(
                    text = "$selectedUpcomingSteps",
                    containerColor = colors.accentContainer,
                    contentColor = colors.onAccentContainer,
                    modifier = Modifier.testTag("settings_cockpit_upcoming_steps_badge")
                )
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("settings_cockpit_upcoming_steps_row"),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                val stepOptions = listOf(
                    RadarHudSettings.MIN_COCKPIT_UPCOMING_STEPS_COUNT to stringResource(R.string.cockpit_upcoming_steps_option_3),
                    RadarHudSettings.MAX_COCKPIT_UPCOMING_STEPS_COUNT to stringResource(R.string.cockpit_upcoming_steps_option_4)
                )
                stepOptions.forEach { (stepCount, label) ->
                    val selected = selectedUpcomingSteps == stepCount
                    val tag = "settings_cockpit_upcoming_steps_$stepCount"
                    if (selected) {
                        Button(
                            onClick = {
                                guardPassengerEdit { viewModel.setCockpitUpcomingStepsCount(stepCount) }
                            },
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag(tag),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = colors.accent,
                                contentColor = contrastSafeOnAccent(colors.accent)
                            )
                        ) {
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    } else {
                        OutlinedButton(
                            onClick = {
                                guardPassengerEdit { viewModel.setCockpitUpcomingStepsCount(stepCount) }
                            },
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag(tag),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                            border = BorderStroke(1.dp, colors.outline)
                        ) {
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelMedium,
                                color = colors.textPrimary,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }

        // 3. Altitude in Top-Right Status Pill (Both modes)
        HorizontalDivider(thickness = 1.dp, color = colors.divider)
        ToggleSettingRow(
            icon = Icons.Default.Landscape,
            title = stringResource(R.string.altitude_pill_title),
            subtitle = stringResource(R.string.altitude_pill_subtitle),
            checked = settings.showAltitudeInStatusPill,
            onCheckedChange = { enabled ->
                guardPassengerEdit { viewModel.setShowAltitudeInStatusPill(enabled) }
            },
            testTag = "settings_toggle_altitude_pill"
        )

        // 3b. Compact Trip Pill (Thin Nav) & Quick Reroute / ETA Deadband (Both modes)
        HorizontalDivider(thickness = 1.dp, color = colors.divider)
        ToggleSettingRow(
            icon = Icons.Default.Navigation,
            title = "Compact Trip Pill (Thin Nav)",
            subtitle = "Collapse turn card to a 1-line pill in steady cruise; auto-wakes for turns and priority alerts",
            checked = settings.thinNavEnabled,
            onCheckedChange = { guardPassengerEdit { viewModel.setThinNavEnabled(it) } },
            testTag = "settings_toggle_compact_trip_pill"
        )

        HorizontalDivider(thickness = 1.dp, color = colors.divider)
        val selectedEtaDeadbandMinutes = settings.clampedThinNavEtaDeadbandMinutes
        Column(
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.testTag("settings_thin_nav_deadband_section")
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 8.dp)
                ) {
                    Text(
                        text = "Quick Reroute / ETA Deadband",
                        style = MaterialTheme.typography.titleSmall,
                        color = colors.textPrimary
                    )
                    Text(
                        text = "Suppress minor ETA jitter and nuisance reroutes within deadband",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textSecondary
                    )
                }
                SolidStatusBadge(
                    text = "±${settings.clampedThinNavEtaDeadbandMinutes} min",
                    containerColor = colors.accentContainer,
                    contentColor = colors.onAccentContainer,
                    modifier = Modifier.testTag("settings_thin_nav_deadband_badge")
                )
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("settings_thin_nav_deadband_row"),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                RadarHudSettings.ALLOWED_THIN_NAV_ETA_DEADBAND_MINUTES.forEach { mins ->
                    FilterChip(
                        selected = selectedEtaDeadbandMinutes == mins,
                        onClick = {
                            guardPassengerEdit { viewModel.setThinNavEtaDeadbandMinutes(mins) }
                        },
                        label = {
                            Text(
                                text = "±$mins min",
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                        },
                        colors = settingsThemeFilterChipColors(),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("settings_thin_nav_deadband_$mins")
                    )
                }
            }
        }

        // 4. Enthusiast-only Speedometer Telemetry & G-Force sub-accordion
        if (uiPolicy.showAdvancedTelemetryControls) {
            HorizontalDivider(thickness = 1.dp, color = colors.divider)
            SettingsSubAccordionCard(
                title = "Speedometer Telemetry & G-Force",
                subtitle = "Slot selector, AA toggle, L/1/2, comet tail & zero calibration",
                icon = Icons.Default.Speed,
                badgeText = settings.telemetrySlotMode.shortLabel,
                expanded = telemetryExpanded,
                onToggleExpanded = { telemetryExpanded = !telemetryExpanded },
                testTag = "settings_sub_accordion_telemetry_gforce"
            ) {
                SettingsTelemetrySlotEnthusiastContent(
                    viewModel = viewModel,
                    settings = settings,
                    isMotionLocked = isMotionLocked,
                    onRequirePassengerConfirm = onRequirePassengerConfirm
                )
            }
        }

        // 5. Enthusiast-only Driving & Corridor Filters sub-accordion
        if (uiPolicy.showCorridorFiltersCard) {
            HorizontalDivider(thickness = 1.dp, color = colors.divider)
            SettingsSubAccordionCard(
                title = "Driving & Corridor Filters",
                subtitle = String.format(
                    Locale.US,
                    "Alert %.1f mi • Lookahead %.1f mi • Poll %ds",
                    settings.alertThresholdMiles,
                    settings.lookaheadMiles,
                    settings.sabrePollingIntervalSec
                ),
                icon = Icons.Default.Tune,
                badgeText = corridorPresetBadge,
                expanded = corridorFiltersExpanded,
                onToggleExpanded = { corridorFiltersExpanded = !corridorFiltersExpanded },
                testTag = "settings_sub_accordion_corridor_filters"
            ) {
                SettingsCorridorFiltersContent(
                    viewModel = viewModel,
                    settings = settings,
                    uiPolicy = uiPolicy,
                    isMotionLocked = isMotionLocked,
                    onRequirePassengerConfirm = onRequirePassengerConfirm,
                    includeTurnPreviewTiming = false
                )
            }
        }

        // 6. Enthusiast-only Turn Preview Timing (Highway & City) sub-accordion
        if (uiPolicy.showCorridorFiltersCard &&
            uiPolicy.showGranularCorridorSliders &&
            uiPolicy.showTurnPreviewTimingCards &&
            !uiPolicy.isStandardMode
        ) {
            HorizontalDivider(thickness = 1.dp, color = colors.divider)
            SettingsSubAccordionCard(
                title = "Turn Preview Timing (Highway & City)",
                subtitle = "Early NEXT preview distance & back-to-back THEN stacking",
                icon = Icons.Default.Navigation,
                badgeText = turnPreviewBadge,
                expanded = turnPreviewExpanded,
                onToggleExpanded = { turnPreviewExpanded = !turnPreviewExpanded },
                testTag = "settings_sub_accordion_turn_preview_timing"
            ) {
                SettingsTurnPreviewTimingContent(
                    viewModel = viewModel,
                    settings = settings,
                    uiPolicy = uiPolicy,
                    isMotionLocked = isMotionLocked,
                    onRequirePassengerConfirm = onRequirePassengerConfirm
                )
            }
        }
    }
}

@Composable
private fun HighwayFollowZoomSelector(
    selectedMode: HighwayFollowZoomMode,
    isMotionLocked: Boolean,
    onSelectMode: (HighwayFollowZoomMode) -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = RadarTheme.colors
    val options = listOf(
        HighwayFollowZoomMode.WIDE to stringResource(R.string.highway_follow_zoom_wide),
        HighwayFollowZoomMode.TIGHT to stringResource(R.string.highway_follow_zoom_tight)
    )

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 28.dp, top = 2.dp, bottom = 4.dp)
            .testTag("settings_highway_follow_zoom_section"),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = stringResource(R.string.highway_follow_zoom_title),
                    style = MaterialTheme.typography.titleSmall,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (isMotionLocked) {
                    Icon(
                        imageVector = Icons.Default.Lock,
                        contentDescription = null,
                        tint = colors.warningAccent,
                        modifier = Modifier.size(14.dp)
                    )
                }
            }
            Text(
                text = stringResource(R.string.highway_follow_zoom_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = colors.textSecondary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }

        Surface(
            shape = RoundedCornerShape(999.dp),
            color = colors.cardElevated,
            border = BorderStroke(1.dp, colors.outline),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("settings_highway_follow_zoom_pill")
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(3.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                options.forEach { (mode, label) ->
                    val isSelected = selectedMode == mode
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(999.dp))
                            .background(if (isSelected) colors.accent else Color.Transparent)
                            .selectable(
                                selected = isSelected,
                                role = Role.RadioButton,
                                onClick = { onSelectMode(mode) }
                            )
                            .testTag("settings_highway_follow_zoom_${mode.name.lowercase()}"),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                            color = if (isSelected) contrastSafeOnAccent(colors.accent) else colors.textPrimary,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 12.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsTelemetrySlotEnthusiastContent(
    viewModel: RadarHudViewModel,
    settings: RadarHudSettings,
    isMotionLocked: Boolean,
    onRequirePassengerConfirm: () -> Unit
) {
    val colors = RadarTheme.colors
    val telemetryUiFlow = remember(viewModel) {
        viewModel.telemetryGaugeState
            .map { state ->
                TelemetrySettingsUiSnapshot(
                    activeGauge = state.activeGauge,
                    tripMode = state.tripMode,
                    liveAutoClearDeadlineMs = state.liveAutoClearDeadlineMs,
                    lastResetFeedback = state.lastResetFeedback,
                    calibrationFeedback = state.calibrationFeedback
                )
            }
            .distinctUntilChanged()
    }
    val initialTelemetryUi = remember(viewModel) {
        val state = viewModel.telemetryGaugeState.value
        TelemetrySettingsUiSnapshot(
            activeGauge = state.activeGauge,
            tripMode = state.tripMode,
            liveAutoClearDeadlineMs = state.liveAutoClearDeadlineMs,
            lastResetFeedback = state.lastResetFeedback,
            calibrationFeedback = state.calibrationFeedback
        )
    }
    val telemetryUi by telemetryUiFlow.collectAsStateWithLifecycle(initialValue = initialTelemetryUi)

    val isParkedForCalFlow = remember(viewModel) {
        viewModel.currentSpeedMph
            .map { it < com.example.service.TelemetryGaugeTracker.PARKED_CALIBRATION_MAX_MPH }
            .distinctUntilChanged()
    }
    val initialIsParkedForCal = remember(viewModel) {
        viewModel.currentSpeedMph.value < com.example.service.TelemetryGaugeTracker.PARKED_CALIBRATION_MAX_MPH
    }
    val isParkedForCal by isParkedForCalFlow.collectAsStateWithLifecycle(initialValue = initialIsParkedForCal)

    var lockedSliderBounceKey by remember { mutableIntStateOf(0) }
    fun guardPassengerEdit(action: () -> Unit) {
        if (isMotionLocked) {
            onRequirePassengerConfirm()
        } else {
            action()
        }
    }
    fun guardPassengerSliderEdit(action: () -> Unit) {
        if (isMotionLocked) {
            lockedSliderBounceKey++
            onRequirePassengerConfirm()
        } else {
            action()
        }
    }

    Column(
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("settings_telemetry_slot_section")
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 8.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Speed,
                    contentDescription = null,
                    tint = colors.accent,
                    modifier = Modifier.size(18.dp)
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.telemetry_slot_settings_title),
                        style = MaterialTheme.typography.titleSmall,
                        color = colors.textPrimary
                    )
                    Text(
                        text = stringResource(R.string.telemetry_slot_settings_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textSecondary
                    )
                }
            }
            val slotBadgeText = when (settings.telemetrySlotMode) {
                TelemetrySlotMode.BOTH -> {
                    val face = when (telemetryUi.activeGauge) {
                        ActiveTelemetryGauge.G_FORCE -> "G-Force"
                        ActiveTelemetryGauge.ALTIMETER -> "Altimeter"
                    }
                    "Both • $face"
                }
                else -> settings.telemetrySlotMode.shortLabel
            }
            SolidStatusBadge(
                text = slotBadgeText,
                containerColor = colors.accentContainer,
                contentColor = colors.onAccentContainer,
                modifier = Modifier.testTag("settings_telemetry_slot_badge")
            )
        }

        val slotRows = listOf(
            listOf(TelemetrySlotMode.ALTIMETER_ONLY, TelemetrySlotMode.G_FORCE_ONLY),
            listOf(TelemetrySlotMode.BOTH, TelemetrySlotMode.NONE)
        )
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            slotRows.forEach { pair ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    pair.forEach { mode ->
                        val selected = settings.telemetrySlotMode == mode
                        val labelRes = when (mode) {
                            TelemetrySlotMode.ALTIMETER_ONLY -> R.string.telemetry_slot_mode_altimeter_only
                            TelemetrySlotMode.G_FORCE_ONLY -> R.string.telemetry_slot_mode_g_force_only
                            TelemetrySlotMode.BOTH -> R.string.telemetry_slot_mode_both
                            TelemetrySlotMode.NONE -> R.string.telemetry_slot_mode_none
                        }
                        val tag = "telemetry_slot_mode_${mode.name.lowercase()}"
                        if (selected) {
                            Button(
                                onClick = { guardPassengerEdit { viewModel.setTelemetrySlotMode(mode) } },
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag(tag),
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = colors.accent,
                                    contentColor = contrastSafeOnAccent(colors.accent)
                                )
                            ) {
                                Text(
                                    text = stringResource(labelRes),
                                    style = MaterialTheme.typography.labelMedium,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        } else {
                            OutlinedButton(
                                onClick = { guardPassengerEdit { viewModel.setTelemetrySlotMode(mode) } },
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag(tag),
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                                border = BorderStroke(1.dp, colors.outline)
                            ) {
                                Text(
                                    text = stringResource(labelRes),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = colors.textPrimary,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }
        }

        ToggleSettingRow(
            icon = Icons.Default.DirectionsCar,
            title = stringResource(R.string.telemetry_slot_auto_toggle_title),
            subtitle = stringResource(R.string.telemetry_slot_auto_toggle_subtitle),
            checked = settings.showTelemetryGaugeOnAuto,
            onCheckedChange = { enabled ->
                guardPassengerEdit { viewModel.setShowTelemetryGaugeOnAuto(enabled) }
            },
            testTag = "settings_toggle_telemetry_on_auto"
        )

        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = stringResource(R.string.telemetry_trip_selector_title),
                style = MaterialTheme.typography.labelLarge,
                color = colors.accent
            )
            TelemetryTripModeSelectorRow(
                selectedMode = telemetryUi.tripMode,
                liveAutoClearDeadlineMs = telemetryUi.liveAutoClearDeadlineMs,
                onSelect = { mode -> guardPassengerEdit { viewModel.setTelemetryTripMode(mode) } },
                onHoldReset = { mode -> guardPassengerEdit { viewModel.resetTelemetryTripBucket(mode) } },
                testTagPrefix = "settings_telemetry_trip",
                compact = false
            )
            Text(
                text = stringResource(R.string.telemetry_trip_selector_caption),
                style = MaterialTheme.typography.bodySmall,
                color = colors.textSecondary
            )
            telemetryUi.lastResetFeedback?.takeIf { it.isNotBlank() }?.let { feedback ->
                Text(
                    text = feedback,
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.successAccent,
                    modifier = Modifier.testTag("settings_telemetry_reset_feedback")
                )
            }
        }

        key(lockedSliderBounceKey) {
            SliderSettingRow(
                title = stringResource(R.string.telemetry_comet_tail_title),
                value = settings.gForceCometTailSeconds.coerceIn(0f, 5f),
                valueRange = 0f..5f,
                steps = 9,
                valueFormatter = { raw ->
                    val snapped = ((raw * 2f).roundToInt() / 2f).coerceIn(0f, 5f)
                    if (snapped <= 0.01f) "Off" else String.format(Locale.US, "%.1fs", snapped)
                },
                onValueCommitted = { raw ->
                    guardPassengerSliderEdit {
                        val snapped = ((raw * 2f).roundToInt() / 2f).coerceIn(0f, 5f)
                        viewModel.setGForceCometTailSeconds(snapped)
                    }
                },
                testTag = "slider_gforce_comet_tail"
            )
        }
        Text(
            text = stringResource(R.string.telemetry_comet_tail_caption),
            style = MaterialTheme.typography.bodySmall,
            color = colors.textSecondary
        )

        OutlinedButton(
            onClick = { guardPassengerEdit { viewModel.calibrateGForceZero() } },
            enabled = isParkedForCal,
            border = BorderStroke(1.dp, if (isParkedForCal) colors.accent else colors.outline),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .testTag("button_zero_calibrate_gforce")
        ) {
            Icon(
                imageVector = Icons.Default.Tune,
                contentDescription = null,
                tint = if (isParkedForCal) colors.accent else colors.textMuted,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = stringResource(R.string.telemetry_zero_calibrate_button),
                style = MaterialTheme.typography.labelLarge,
                color = if (isParkedForCal) colors.textPrimary else colors.textMuted,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis
            )
        }
        Text(
            text = stringResource(
                if (isParkedForCal) R.string.telemetry_zero_calibrate_parked_hint
                else R.string.telemetry_zero_calibrate_moving_hint
            ),
            style = MaterialTheme.typography.bodySmall,
            color = colors.textSecondary
        )
        telemetryUi.calibrationFeedback?.takeIf { it.isNotBlank() }?.let { calFeedback ->
            Text(
                text = calFeedback,
                style = MaterialTheme.typography.labelSmall,
                color = colors.successAccent,
                modifier = Modifier.testTag("settings_gforce_calibration_feedback")
            )
        }
    }
}

@Composable
internal fun SettingsCorridorFiltersContent(
    viewModel: RadarHudViewModel,
    settings: RadarHudSettings,
    uiPolicy: DriverModeUiPolicy = DriverModeSilo.uiPolicyFor(RadarAppState.driverMode.value),
    isMotionLocked: Boolean = false,
    onRequirePassengerConfirm: () -> Unit = {},
    includeTurnPreviewTiming: Boolean = true
) {
    if (!uiPolicy.showCorridorFiltersCard) return
    val colors = RadarTheme.colors
    var lockedSliderBounceKey by remember { mutableIntStateOf(0) }
    fun guardPassengerEdit(action: () -> Unit) {
        if (isMotionLocked) {
            onRequirePassengerConfirm()
        } else {
            action()
        }
    }
    fun guardPassengerSliderEdit(action: () -> Unit) {
        if (isMotionLocked) {
            lockedSliderBounceKey++
            onRequirePassengerConfirm()
        } else {
            action()
        }
    }
    val isHighwayPreset = abs(settings.corridorWidthMeters - 45f) < 3f &&
        abs(settings.lookaheadMiles - 6.0f) < 0.3f &&
        abs(settings.alertThresholdMiles - 1.5f) < 0.2f
    val isCityPreset = abs(settings.corridorWidthMeters - 30f) < 3f &&
        abs(settings.lookaheadMiles - 2.5f) < 0.3f &&
        abs(settings.alertThresholdMiles - 0.8f) < 0.2f
    val activePresetBadge = when {
        isHighwayPreset -> "Highway"
        isCityPreset -> "City"
        else -> "Custom"
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("section_corridor_filters"),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                Text(
                    text = "Driving & Corridor Filters",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.accent
                )
                Text(
                    text = String.format(
                        Locale.US,
                        "Alert %.1f mi • Lookahead %.1f mi • Poll %ds",
                        settings.alertThresholdMiles,
                        settings.lookaheadMiles,
                        settings.sabrePollingIntervalSec
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textSecondary
                )
            }
            SolidStatusBadge(
                text = activePresetBadge,
                containerColor = colors.accentContainer,
                contentColor = colors.onAccentContainer
            )
        }

        FlowWrapRow(
            horizontalSpacing = 8.dp,
            verticalSpacing = 6.dp
        ) {
            FilterChip(
                selected = isHighwayPreset,
                onClick = {
                    guardPassengerEdit {
                        viewModel.saveSettings(
                            settings.copy(
                                alertThresholdMiles = 1.5f,
                                corridorWidthMeters = 45f,
                                lookaheadMiles = 6.0f
                            )
                        )
                    }
                },
                label = { Text("Highway (6 mi)") },
                colors = settingsThemeFilterChipColors(),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("corridor_preset_highway")
            )
            FilterChip(
                selected = isCityPreset,
                onClick = {
                    guardPassengerEdit {
                        viewModel.saveSettings(
                            settings.copy(
                                alertThresholdMiles = 0.8f,
                                corridorWidthMeters = 30f,
                                lookaheadMiles = 2.5f
                            )
                        )
                    }
                },
                label = { Text("City (2.5 mi)") },
                colors = settingsThemeFilterChipColors(),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("corridor_preset_city")
            )
        }

        if (uiPolicy.showGranularCorridorSliders) {
            key(lockedSliderBounceKey) {
                SliderSettingRow(
                    title = "Heads-Up Alert Proximity",
                    value = settings.alertThresholdMiles,
                    valueRange = 0.5f..3.0f,
                    valueFormatter = { String.format(Locale.US, "%.1f mi", it) },
                    onValueCommitted = { miles ->
                        guardPassengerSliderEdit {
                            viewModel.saveSettings(settings.copy(alertThresholdMiles = miles))
                        }
                    },
                    testTag = "slider_corridor_alert_proximity"
                )
                SliderSettingRow(
                    title = "Route Corridor Half-Width",
                    value = settings.corridorWidthMeters,
                    valueRange = 25f..80f,
                    valueFormatter = { "${it.roundToInt()} m" },
                    onValueCommitted = { width ->
                        guardPassengerSliderEdit {
                            viewModel.saveSettings(settings.copy(corridorWidthMeters = width))
                        }
                    },
                    testTag = "slider_corridor_half_width"
                )
                SliderSettingRow(
                    title = "Forward Lookahead Horizon",
                    value = settings.lookaheadMiles,
                    valueRange = 2.0f..10.0f,
                    valueFormatter = { String.format(Locale.US, "%.1f mi", it) },
                    onValueCommitted = { horizon ->
                        guardPassengerSliderEdit {
                            viewModel.saveSettings(settings.copy(lookaheadMiles = horizon))
                        }
                    },
                    testTag = "slider_corridor_lookahead"
                )
                SliderSettingRow(
                    title = "SABRE Polling Interval",
                    value = settings.sabrePollingIntervalSec.toFloat(),
                    valueRange = 10f..60f,
                    valueFormatter = { "${it.roundToInt()} s" },
                    onValueCommitted = { sec ->
                        guardPassengerSliderEdit {
                            viewModel.saveSettings(settings.copy(sabrePollingIntervalSec = sec.roundToInt()))
                        }
                    },
                    testTag = "slider_sabre_polling_interval"
                )
            }

            if (includeTurnPreviewTiming && uiPolicy.showTurnPreviewTimingCards && !uiPolicy.isStandardMode) {
                SettingsTurnPreviewTimingContent(
                    viewModel = viewModel,
                    settings = settings,
                    uiPolicy = uiPolicy,
                    isMotionLocked = isMotionLocked,
                    onRequirePassengerConfirm = onRequirePassengerConfirm
                )
            }
        }
    }
}

@Composable
internal fun SettingsTurnPreviewTimingContent(
    viewModel: RadarHudViewModel,
    settings: RadarHudSettings,
    uiPolicy: DriverModeUiPolicy = DriverModeSilo.uiPolicyFor(RadarAppState.driverMode.value),
    isMotionLocked: Boolean = false,
    onRequirePassengerConfirm: () -> Unit = {}
) {
    if (!uiPolicy.showTurnPreviewTimingCards || uiPolicy.isStandardMode) return
    val colors = RadarTheme.colors
    val playCompliantAaLayoutEnabled by viewModel.playCompliantAaLayoutEnabled.collectAsStateWithLifecycle()
    val isNativeAaLayout = playCompliantAaLayoutEnabled ||
        settings.playCompliantAaLayoutEnabled ||
        BuildConfig.IS_PLAY_STORE
    var lockedSliderBounceKey by remember { mutableIntStateOf(0) }
    fun guardPassengerSliderEdit(action: () -> Unit) {
        if (isMotionLocked) {
            lockedSliderBounceKey++
            onRequirePassengerConfirm()
        } else {
            action()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("section_turn_preview_timing"),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Card 1: Highway Turn Preview Timing (Enthusiast Mode Only)
        Card(
            colors = CardDefaults.cardColors(containerColor = colors.cardElevated),
            border = BorderStroke(1.dp, colors.outline),
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("corridor_highway_turn_tolerances_group")
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Navigation,
                                contentDescription = null,
                                tint = colors.accent,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = "Highway Turn Preview Timing",
                                style = MaterialTheme.typography.titleSmall,
                                color = colors.accent,
                                maxLines = 2,
                                softWrap = true,
                                modifier = Modifier.weight(1f)
                            )
                        }
                        Text(
                            text = "Controls when the early NEXT banner appears and when back-to-back highway turns combine into THEN.",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.textSecondary
                        )
                        key(lockedSliderBounceKey) {
                            SliderSettingRow(
                                title = "Early \"NEXT\" Preview Distance",
                                value = RadarHudSettings.toHighwayPreGateSliderPosition(
                                    settings.clampedHighwayPreGateLookaheadMiles
                                ),
                                valueRange = RadarHudSettings.MIN_HIGHWAY_PRE_GATE_LOOKAHEAD_MILES..RadarHudSettings.SLIDER_ALWAYS_HIGHWAY_PRE_GATE_LOOKAHEAD_MILES,
                                steps = 7,
                                valueFormatter = {
                                    val resolved = RadarHudSettings.fromHighwayPreGateSliderPosition(it)
                                    if (RadarHudSettings.isTurnPreviewAlways(resolved)) {
                                        "Always"
                                    } else {
                                        String.format(Locale.US, "%.1f mi", resolved)
                                    }
                                },
                                onValueCommitted = { pos ->
                                    guardPassengerSliderEdit {
                                        viewModel.saveSettings(
                                            settings.copy(
                                                highwayPreGateLookaheadMiles = RadarHudSettings.fromHighwayPreGateSliderPosition(pos)
                                            )
                                        )
                                    }
                                },
                                testTag = "slider_corridor_highway_pre_gate_lookahead"
                            )
                            if (!isNativeAaLayout) {
                                SliderSettingRow(
                                    title = "Back-to-Back Turn Gap (\"THEN\")",
                                    value = RadarHudSettings.toHighwayCompoundGapSliderPosition(
                                        settings.clampedHighwayCompoundTurnGapMiles
                                    ),
                                    valueRange = RadarHudSettings.MIN_HIGHWAY_COMPOUND_TURN_GAP_MILES..RadarHudSettings.SLIDER_ALWAYS_HIGHWAY_COMPOUND_TURN_GAP_MILES,
                                    steps = 13,
                                    valueFormatter = {
                                        val resolved = RadarHudSettings.fromHighwayCompoundGapSliderPosition(it)
                                        if (RadarHudSettings.isTurnPreviewAlways(resolved)) {
                                            "Always"
                                        } else {
                                            String.format(Locale.US, "%.1f mi", resolved)
                                        }
                                    },
                                    onValueCommitted = { pos ->
                                        guardPassengerSliderEdit {
                                            viewModel.saveSettings(
                                                settings.copy(
                                                    highwayCompoundTurnGapMiles = RadarHudSettings.fromHighwayCompoundGapSliderPosition(pos)
                                                )
                                            )
                                        }
                                    },
                                    testTag = "slider_corridor_highway_compound_turn_gap"
                                )
                            } else {
                                Text(
                                    text = "Native Android Auto active — \"THEN\" turn gap hidden (single \"NEXT\" strip only).",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.textMuted,
                                    modifier = Modifier.testTag("corridor_highway_then_native_aa_note")
                                )
                            }
                        }
                    }
                }

                // Card 2: City Turn Preview Timing (Enthusiast Mode Only)
                Card(
                    colors = CardDefaults.cardColors(containerColor = colors.cardElevated),
                    border = BorderStroke(1.dp, colors.outline),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("corridor_city_turn_tolerances_group")
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.AltRoute,
                                contentDescription = null,
                                tint = colors.accent,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = "City Turn Preview Timing",
                                style = MaterialTheme.typography.titleSmall,
                                color = colors.accent,
                                maxLines = 2,
                                softWrap = true,
                                modifier = Modifier.weight(1f)
                            )
                        }
                        Text(
                            text = "Controls when the early NEXT banner appears and when back-to-back street turns combine into THEN.",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.textSecondary
                        )
                        key(lockedSliderBounceKey) {
                            SliderSettingRow(
                                title = "Early \"NEXT\" Preview Distance",
                                value = RadarHudSettings.toCityPreGateSliderPosition(
                                    settings.clampedCityPreGateLookaheadMiles
                                ),
                                valueRange = RadarHudSettings.MIN_CITY_PRE_GATE_LOOKAHEAD_MILES..RadarHudSettings.SLIDER_ALWAYS_CITY_PRE_GATE_LOOKAHEAD_MILES,
                                steps = 13,
                                valueFormatter = {
                                    val resolved = RadarHudSettings.fromCityPreGateSliderPosition(it)
                                    if (RadarHudSettings.isTurnPreviewAlways(resolved)) {
                                        "Always"
                                    } else {
                                        String.format(Locale.US, "%.1f mi", resolved)
                                    }
                                },
                                onValueCommitted = { pos ->
                                    guardPassengerSliderEdit {
                                        viewModel.saveSettings(
                                            settings.copy(
                                                cityPreGateLookaheadMiles = RadarHudSettings.fromCityPreGateSliderPosition(pos)
                                            )
                                        )
                                    }
                                },
                                testTag = "slider_corridor_city_pre_gate_lookahead"
                            )
                            if (!isNativeAaLayout) {
                                SliderSettingRow(
                                    title = "Back-to-Back Turn Gap (\"THEN\")",
                                    value = RadarHudSettings.toCityCompoundGapSliderPosition(
                                        settings.clampedCityCompoundTurnGapMiles
                                    ),
                                    valueRange = RadarHudSettings.MIN_CITY_COMPOUND_TURN_GAP_MILES..RadarHudSettings.SLIDER_ALWAYS_CITY_COMPOUND_TURN_GAP_MILES,
                                    steps = 9,
                                    valueFormatter = {
                                        val resolved = RadarHudSettings.fromCityCompoundGapSliderPosition(it)
                                        if (RadarHudSettings.isTurnPreviewAlways(resolved)) {
                                            "Always"
                                        } else {
                                            val approxFeet = ((resolved * 5280f) / 50f).roundToInt() * 50
                                            String.format(Locale.US, "%.2f mi (~%d ft)", resolved, approxFeet)
                                        }
                                    },
                                    onValueCommitted = { pos ->
                                        guardPassengerSliderEdit {
                                            viewModel.saveSettings(
                                                settings.copy(
                                                    cityCompoundTurnGapMiles = RadarHudSettings.fromCityCompoundGapSliderPosition(pos)
                                                )
                                            )
                                        }
                                    },
                                    testTag = "slider_corridor_city_compound_turn_gap"
                                )
                            } else {
                                Text(
                                    text = "Native Android Auto active — \"THEN\" turn gap hidden (single \"NEXT\" strip only).",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.textMuted,
                                    modifier = Modifier.testTag("corridor_city_then_native_aa_note")
                                )
                            }
                        }
                    }
                }

        Text(
            text = if (isNativeAaLayout) {
                "Native Android Auto layout is active: \"THEN\" sliders are collapsed because Native AA displays a single \"NEXT\" strip."
            } else {
                "Note: \"THEN\" stacking applies to the Custom Android Auto HUD. Native Android Auto supports only a single \"NEXT\" strip."
            },
            style = MaterialTheme.typography.bodySmall,
            color = colors.textMuted,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp)
                .testTag("corridor_turn_preview_native_aa_note")
        )
    }
}

/**
 * Full content for Accordion 5 (**Cameras & WzSabre**):
 * - WzSabre v2.3 IPC Status Card (preserving existing IPC card colors untouched)
 * - Speed & Red-Light Camera proximity alert toggles (Both modes)
 * - Direct OSM Camera Download (`10 / 15 / 25 mi` radius, 7-day Wi-Fi refresh, Sync Now / Clear)
 * - Collapsed-by-default (`rememberSaveable { mutableStateOf(false) }`) Waze Filters sub-dropdown
 *   with live `"X/7 Active"` badge visible on its collapsed header (Both modes, `> 5 mph` gated)
 */
@Composable
internal fun SettingsCamerasAndWzSabreContent(
    viewModel: RadarHudViewModel,
    settings: RadarHudSettings,
    uiPolicy: DriverModeUiPolicy = DriverModeSilo.uiPolicyFor(RadarAppState.driverMode.value),
    isMotionLocked: Boolean,
    onRequirePassengerConfirm: () -> Unit
) {
    val colors = RadarTheme.colors
    val sabreStatus by viewModel.sabreStatus.collectAsStateWithLifecycle()
    val sabreIpc by viewModel.sabreIpcDiagnostics.collectAsStateWithLifecycle()
    val sabrePluginPkg by viewModel.sabrePluginPackage.collectAsStateWithLifecycle()
    val cameraDbStatus by viewModel.trafficCameraDbStatus.collectAsStateWithLifecycle()

    var wazeFiltersExpanded by rememberSaveable { mutableStateOf(false) }
    val wazeChevronRotation by animateFloatAsState(
        targetValue = if (wazeFiltersExpanded) 180f else 0f,
        animationSpec = tween(durationMillis = 200),
        label = "settingsWazeFiltersChevron"
    )

    fun guardPassengerEdit(action: () -> Unit) {
        if (isMotionLocked) {
            onRequirePassengerConfirm()
        } else {
            action()
        }
    }

    val selectedCameraRadiusMi = settings.clampedCameraDownloadRadiusMi
    val relativeNowMs = rememberTwoMinuteClockEpochMs()
    val cameraLastUpdatedLabel = remember(
        cameraDbStatus.lastUpdatedMs,
        cameraDbStatus.isRefreshing,
        relativeNowMs
    ) {
        formatOsmCacheLastUpdated(cameraDbStatus.lastUpdatedMs, nowMs = relativeNowMs)
    }
    val wazeEnabledCount = settings.wazeAlertFilters.enabledCategoryCount
    val wazeActiveBadge = "$wazeEnabledCount/${WazeAlertFilterConfig.TOTAL_CATEGORY_COUNT} Active"

    val ipcHasError = !sabreIpc.lastErrorMessage.isNullOrBlank() ||
        sabreStatus == SabreStatus.ERROR ||
        sabreIpc.consecutiveFetchTimeouts > 0
    val ipcConnected = sabreIpc.handshakeConfirmed || sabreStatus == SabreStatus.PLUGIN_ACTIVE
    val ipcBadgeText = when {
        !sabreIpc.lastErrorMessage.isNullOrBlank() || sabreStatus == SabreStatus.ERROR -> "PLUGIN ERROR"
        sabreIpc.consecutiveFetchTimeouts > 0 -> "TIMEOUT"
        ipcConnected -> "HANDSHAKE OK"
        else -> "AWAITING ACK"
    }
    val ipcBadgeColor = when {
        ipcHasError -> colors.dangerAccent
        ipcConnected -> colors.successAccent
        else -> colors.warningAccent
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("section_cameras_and_wzsabre"),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // 1. WzSabre v2.3 IPC Status Card (card styling/colors preserved untouched)
        Card(
            colors = CardDefaults.cardColors(containerColor = colors.card),
            border = BorderStroke(
                colors.cardBorderWidth,
                when {
                    sabreIpc.handshakeConfirmed -> colors.successAccent.copy(alpha = 0.5f)
                    sabrePluginPkg != null -> colors.accent.copy(alpha = 0.45f)
                    else -> colors.outline
                }
            ),
            shape = RoundedCornerShape(colors.cardCornerRadius),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("settings_wzsabre_ipc_status_card")
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Hub,
                            contentDescription = null,
                            tint = colors.warningAccent,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = "WzSabre v2.3 IPC",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    SolidStatusBadge(
                        text = ipcBadgeText,
                        containerColor = when {
                            ipcHasError -> colors.dangerBg
                            ipcConnected -> colors.successBg
                            else -> colors.warningBg
                        },
                        contentColor = when {
                            ipcHasError -> colors.onDanger
                            ipcConnected -> colors.onSuccess
                            else -> colors.onWarning
                        },
                        modifier = Modifier.testTag("settings_wzsabre_ipc_status_badge")
                    )
                }

                Text(
                    text = when {
                        sabrePluginPkg != null -> {
                            val identity = listOfNotNull(
                                sabreIpc.pluginName,
                                sabreIpc.pluginVersion?.let { "v$it" }
                            ).joinToString(" ")
                            if (identity.isNotBlank()) {
                                "Plugin Detected: $identity ($sabrePluginPkg)"
                            } else {
                                "Plugin Detected: $sabrePluginPkg (WzSabre v2.3 IPC)"
                            }
                        }
                        else -> "No WzSabre plugin detected — install WzSabre for live crowdsourced alerts."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textSecondary
                )

                Surface(
                    color = colors.cardElevated,
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, colors.outline),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Text(
                            text = "IPC: $ipcBadgeText • Alerts: ${sabreIpc.lastAlertCount}",
                            fontFamily = MonoFontFamily,
                            style = MaterialTheme.typography.labelSmall,
                            color = ipcBadgeColor
                        )
                        if (sabreIpc.consecutiveFetchTimeouts > 0) {
                            Text(
                                text = "Consecutive FETCH Timeouts: ${sabreIpc.consecutiveFetchTimeouts}",
                                fontFamily = MonoFontFamily,
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.warningAccent
                            )
                        }
                        sabreIpc.lastErrorMessage?.takeIf { it.isNotBlank() }?.let { err ->
                            Text(
                                text = "Error: $err",
                                fontFamily = MonoFontFamily,
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.dangerAccent
                            )
                        }
                        Text(
                            text = sabreIpc.lastSummary,
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.textSecondary
                        )
                    }
                }
            }
        }

        // 2. Speed & Red-Light Camera Alert Toggles (Both modes)
        HorizontalDivider(thickness = 1.dp, color = colors.divider)
        ToggleSettingRow(
            icon = Icons.Default.CameraAlt,
            title = stringResource(R.string.speed_camera_alerts_title),
            subtitle = stringResource(R.string.speed_camera_alerts_subtitle),
            checked = settings.speedCameraAlertsEnabled,
            onCheckedChange = { enabled ->
                guardPassengerEdit { viewModel.setSpeedCameraAlertsEnabled(enabled) }
            },
            testTag = "toggle_speed_camera_alerts"
        )
        ToggleSettingRow(
            icon = Icons.Default.Traffic,
            title = stringResource(R.string.red_light_camera_alerts_title),
            subtitle = stringResource(R.string.red_light_camera_alerts_subtitle),
            checked = settings.redLightCameraAlertsEnabled,
            onCheckedChange = { enabled ->
                guardPassengerEdit { viewModel.setRedLightCameraAlertsEnabled(enabled) }
            },
            testTag = "toggle_red_light_camera_alerts"
        )

        // 3. Direct OSM Camera Download (10 / 15 / 25 mi radius, 7-day Wi-Fi refresh, Sync Now / Clear)
        HorizontalDivider(thickness = 1.dp, color = colors.divider)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("section_settings_osm_camera_download"),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.CloudDownload,
                        contentDescription = null,
                        tint = colors.accent,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = "Direct OSM Camera Download",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.accent,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                SolidStatusBadge(
                    text = "${cameraDbStatus.speedCameraCount} SC / ${cameraDbStatus.redLightCameraCount} RLC",
                    containerColor = colors.accentContainer,
                    contentColor = colors.onAccentContainer,
                    modifier = Modifier.testTag("settings_osm_camera_counts_badge")
                )
            }

            Surface(
                shape = RoundedCornerShape(12.dp),
                color = colors.cardElevated,
                border = BorderStroke(1.dp, colors.outline.copy(alpha = 0.7f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    val dualPart = if (cameraDbStatus.combinedCameraCount > 0) {
                        " • ${cameraDbStatus.combinedCameraCount} Dual"
                    } else {
                        ""
                    }
                    Text(
                        text = "${cameraDbStatus.speedCameraCount} Speed • ${cameraDbStatus.redLightCameraCount} Red-Light$dualPart (${cameraDbStatus.totalCameraCount} total)",
                        fontFamily = MonoFontFamily,
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontWeight = FontWeight.SemiBold,
                            fontFeatureSettings = "tnum"
                        ),
                        color = colors.textPrimary
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        if (cameraDbStatus.isRefreshing) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(14.dp),
                                strokeWidth = 2.dp,
                                color = colors.accent
                            )
                        }
                        Text(
                            text = if (cameraDbStatus.isRefreshing) {
                                cameraDbStatus.lastRefreshMessage?.takeIf { it.isNotBlank() }
                                    ?: "Syncing regional OSM cameras..."
                            } else {
                                "Last updated: $cameraLastUpdatedLabel"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = when {
                                cameraDbStatus.isRefreshing -> colors.accent
                                cameraDbStatus.lastRefreshWasError -> colors.warningAccent
                                else -> colors.textSecondary
                            },
                            modifier = Modifier.testTag("settings_osm_camera_status_line")
                        )
                    }
                    val cameraFeedbackMsg = if (!cameraDbStatus.isRefreshing) {
                        cameraDbStatus.lastRefreshMessage?.takeIf { it.isNotBlank() }
                            ?: if (cameraDbStatus.lastRefreshWasError) {
                                cameraDbStatus.lastFailureSummary?.takeIf { it.isNotBlank() }
                            } else {
                                null
                            }
                    } else {
                        null
                    }
                    if (cameraFeedbackMsg != null) {
                        Text(
                            text = cameraFeedbackMsg,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (cameraDbStatus.lastRefreshWasError) {
                                colors.warningAccent
                            } else {
                                colors.successAccent
                            },
                            modifier = Modifier.testTag("settings_osm_camera_sync_feedback")
                        )
                    }
                }
            }

            if (isMotionLocked) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = colors.cardElevated),
                    border = BorderStroke(1.dp, colors.accent.copy(alpha = 0.5f)),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("settings_osm_camera_motion_lock_banner")
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Lock,
                            contentDescription = "Motion locked",
                            tint = colors.accent,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = "Locked above 5 mph — tap any cache action to confirm passenger access.",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.textSecondary,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "Camera Download Radius",
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.textSecondary
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("settings_osm_camera_radius_row"),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    RadarHudSettings.ALLOWED_CAMERA_DOWNLOAD_RADII_MI.forEach { radiusMi ->
                        val selected = selectedCameraRadiusMi == radiusMi
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = if (selected) colors.accent else colors.cardElevated,
                            border = BorderStroke(
                                width = 1.dp,
                                color = if (selected) colors.accent else colors.outline
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .selectable(
                                    selected = selected,
                                    role = Role.RadioButton,
                                    onClick = {
                                        guardPassengerEdit {
                                            viewModel.setCameraDownloadRadiusMi(radiusMi)
                                        }
                                    }
                                )
                                .testTag("settings_osm_camera_radius_chip_$radiusMi")
                        ) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 6.dp, vertical = 10.dp)
                            ) {
                                Text(
                                    text = "$radiusMi mi",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                    color = if (selected) contrastSafeOnAccent(colors.accent) else colors.textPrimary,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }

            ToggleSettingRow(
                icon = Icons.Default.Wifi,
                title = stringResource(R.string.diagnostics_osm_weekly_wifi_title),
                subtitle = stringResource(R.string.diagnostics_osm_weekly_wifi_subtitle),
                checked = settings.cameraWeeklyWifiAutoRefreshEnabled,
                onCheckedChange = { enabled ->
                    guardPassengerEdit { viewModel.setCameraWeeklyWifiAutoRefreshEnabled(enabled) }
                },
                testTag = "settings_osm_camera_weekly_wifi_toggle"
            )

            BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                val stackActions = maxWidth < 300.dp
                val renderSyncNow: @Composable (Modifier) -> Unit = { btnMod ->
                    FilledTonalButton(
                        onClick = {
                            guardPassengerEdit { viewModel.refreshRegionalCamerasNow() }
                        },
                        enabled = !cameraDbStatus.isRefreshing,
                        colors = settingsThemePrimaryButtonColors(),
                        shape = RoundedCornerShape(12.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                        modifier = btnMod
                            .heightIn(min = 48.dp)
                            .testTag("settings_osm_camera_sync_now_button")
                    ) {
                        if (cameraDbStatus.isRefreshing) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = contrastSafeOnAccent(colors.accent)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "Syncing...",
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Default.CloudDownload,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "Sync Now",
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
                val renderClearCache: @Composable (Modifier) -> Unit = { clearMod ->
                    HoldToResetSurface(
                        enabled = !cameraDbStatus.isRefreshing,
                        onHoldComplete = {
                            guardPassengerEdit { viewModel.clearCachedTrafficCameras() }
                        },
                        shape = RoundedCornerShape(12.dp),
                        containerColor = colors.cardElevated,
                        borderColor = colors.dangerAccent.copy(alpha = 0.55f),
                        modifier = clearMod,
                        testTag = "settings_osm_camera_clear_cache_button"
                    ) { isHolding ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .padding(horizontal = 10.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally)
                        ) {
                            Icon(
                                imageVector = Icons.Default.DeleteOutline,
                                contentDescription = null,
                                tint = if (isHolding) colors.dangerAccent else colors.textSecondary,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = if (isHolding) "Hold 1.5s…" else "Clear Cache",
                                style = MaterialTheme.typography.labelMedium,
                                color = if (isHolding) colors.dangerAccent else colors.textPrimary,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                if (stackActions) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        renderSyncNow(Modifier.fillMaxWidth())
                        renderClearCache(Modifier.fillMaxWidth())
                    }
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        renderSyncNow(Modifier.weight(1f))
                        renderClearCache(Modifier.weight(1f))
                    }
                }
            }

            Text(
                text = "Updates add and merge new regional cameras while preserving existing cached marks. Hold Clear Cache to wipe and start fresh.",
                style = MaterialTheme.typography.bodySmall,
                color = colors.textSecondary,
                modifier = Modifier.testTag("settings_osm_camera_additive_note")
            )
        }

        // 4. Show Waze on Heatmap Toggle (OFF by default — Radar-only Heatmap unless enabled)
        HorizontalDivider(thickness = 1.dp, color = colors.divider)
        ToggleSettingRow(
            icon = Icons.Default.Map,
            title = "Show Waze on Heatmap",
            subtitle = "OFF by default — Heatmap shows Radar only unless enabled",
            checked = settings.showWazeHeatmapEnabled,
            onCheckedChange = { enabled ->
                guardPassengerEdit { viewModel.setShowWazeHeatmapEnabled(enabled) }
            },
            testTag = "toggle_show_waze_heatmap"
        )

        // 5. Collapsed-by-default Waze Filters Sub-Dropdown (Both modes, active count badge on header)
        HorizontalDivider(thickness = 1.dp, color = colors.divider)
        Card(
            colors = CardDefaults.cardColors(containerColor = colors.cardElevated),
            border = BorderStroke(
                width = 1.dp,
                color = if (wazeFiltersExpanded) colors.accent.copy(alpha = 0.55f) else colors.outline
            ),
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier
                .fillMaxWidth()
                .animateContentSize()
                .testTag("settings_waze_filters_sub_dropdown")
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 56.dp)
                        .clickable(
                            role = Role.Button,
                            onClick = { wazeFiltersExpanded = !wazeFiltersExpanded }
                        )
                        .testTag("settings_waze_filters_sub_dropdown_header")
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.FilterList,
                        contentDescription = null,
                        tint = colors.accent,
                        modifier = Modifier.size(18.dp)
                    )
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            text = "Waze Filters",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "Map pins, HUD banners, voice cues & Risk Score",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    SolidStatusBadge(
                        text = wazeActiveBadge,
                        containerColor = colors.accentContainer,
                        contentColor = colors.onAccentContainer,
                        modifier = Modifier.testTag("settings_waze_filters_active_badge")
                    )
                    Icon(
                        imageVector = Icons.Default.ExpandMore,
                        contentDescription = if (wazeFiltersExpanded) "Collapse Waze Filters" else "Expand Waze Filters",
                        tint = if (wazeFiltersExpanded) colors.accent else colors.textSecondary,
                        modifier = Modifier
                            .size(22.dp)
                            .rotate(wazeChevronRotation)
                    )
                }

                if (wazeFiltersExpanded) {
                    HorizontalDivider(thickness = 1.dp, color = colors.divider)
                    Box(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
                        SettingsWazeAlertFiltersContent(
                            viewModel = viewModel,
                            settings = settings,
                            isMotionLocked = isMotionLocked,
                            onRequirePassengerConfirm = onRequirePassengerConfirm,
                            showHeader = false
                        )
                    }
                }
            }
        }
    }
}

/**
 * 7-toggle Waze Alert Filters block mounted inside the collapsed-by-default Waze Filters
 * sub-dropdown in Accordion 5 (**Cameras & WzSabre**), available in BOTH Standard and Enthusiast
 * driver modes and passenger-gated above 5 mph.
 */
@Composable
internal fun SettingsWazeAlertFiltersContent(
    viewModel: RadarHudViewModel,
    settings: RadarHudSettings,
    isMotionLocked: Boolean,
    onRequirePassengerConfirm: () -> Unit,
    showHeader: Boolean = true
) {
    val colors = RadarTheme.colors
    val filters = settings.wazeAlertFilters
    val enabledCount = filters.enabledCategoryCount
    val badgeText = "$enabledCount/${WazeAlertFilterConfig.TOTAL_CATEGORY_COUNT} Active"

    fun applyFilterEdit(transform: (WazeAlertFilterConfig) -> WazeAlertFilterConfig) {
        if (isMotionLocked) {
            onRequirePassengerConfirm()
        } else {
            viewModel.updateWazeAlertFilters(transform)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("section_waze_alert_filters"),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (showHeader) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.FilterList,
                        contentDescription = null,
                        tint = colors.accent,
                        modifier = Modifier.size(18.dp)
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Waze Alert Filters",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.accent
                        )
                        Text(
                            text = "Filter WzSabre map pins, HUD banners, voice cues & Risk Score",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.textSecondary
                        )
                    }
                }
                SolidStatusBadge(
                    text = badgeText,
                    containerColor = colors.accentContainer,
                    contentColor = colors.onAccentContainer
                )
            }
        }

        if (isMotionLocked) {
            Card(
                colors = CardDefaults.cardColors(containerColor = colors.cardElevated),
                border = BorderStroke(1.dp, colors.accent.copy(alpha = 0.5f)),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("waze_alert_filters_motion_lock_banner")
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Lock,
                        contentDescription = "Motion locked",
                        tint = colors.accent,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = "Locked above 5 mph — tap any toggle to confirm passenger access.",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textSecondary,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }

        ToggleSettingRow(
            icon = Icons.Default.Shield,
            title = "Police & Speed Traps",
            subtitle = "Police reports, hidden officers, speed traps, and mobile cameras",
            checked = filters.policeEnabled,
            onCheckedChange = { checked -> applyFilterEdit { it.copy(policeEnabled = checked) } },
            testTag = "waze_filter_toggle_police"
        )
        HorizontalDivider(thickness = 1.dp, color = colors.divider)
        ToggleSettingRow(
            icon = Icons.Default.ReportProblem,
            title = "Accidents & Crashes",
            subtitle = "Minor and major collisions along your corridor",
            checked = filters.accidentsEnabled,
            onCheckedChange = { checked -> applyFilterEdit { it.copy(accidentsEnabled = checked) } },
            testTag = "waze_filter_toggle_accidents"
        )
        HorizontalDivider(thickness = 1.dp, color = colors.divider)
        ToggleSettingRow(
            icon = Icons.Default.WarningAmber,
            title = "Road Closures",
            subtitle = "Closed roads and blocked lanes reported by Waze",
            checked = filters.roadClosuresEnabled,
            onCheckedChange = { checked -> applyFilterEdit { it.copy(roadClosuresEnabled = checked) } },
            testTag = "waze_filter_toggle_road_closures"
        )
        HorizontalDivider(thickness = 1.dp, color = colors.divider)
        ToggleSettingRow(
            icon = Icons.Default.Warning,
            title = "Road Hazards",
            subtitle = "Objects on road, construction, potholes, animals, and emergency vehicles",
            checked = filters.roadHazardsEnabled,
            onCheckedChange = { checked -> applyFilterEdit { it.copy(roadHazardsEnabled = checked) } },
            testTag = "waze_filter_toggle_road_hazards"
        )
        HorizontalDivider(thickness = 1.dp, color = colors.divider)
        ToggleSettingRow(
            icon = Icons.Default.DirectionsCar,
            title = "Stopped Car on Shoulder",
            subtitle = "Vehicles stopped on the shoulder (default OFF to reduce highway chatter)",
            checked = filters.shoulderCarEnabled,
            onCheckedChange = { checked -> applyFilterEdit { it.copy(shoulderCarEnabled = checked) } },
            testTag = "waze_filter_toggle_shoulder_car"
        )
        HorizontalDivider(thickness = 1.dp, color = colors.divider)
        ToggleSettingRow(
            icon = Icons.Default.Landscape,
            title = "Weather Hazards",
            subtitle = "Fog, hail, flooding, ice, and severe weather advisories",
            checked = filters.weatherHazardsEnabled,
            onCheckedChange = { checked -> applyFilterEdit { it.copy(weatherHazardsEnabled = checked) } },
            testTag = "waze_filter_toggle_weather_hazards"
        )
        HorizontalDivider(thickness = 1.dp, color = colors.divider)
        ToggleSettingRow(
            icon = Icons.Default.Traffic,
            title = "Traffic Jams",
            subtitle = "Heavy or standstill traffic alerts (remains silent visual-only)",
            checked = filters.trafficJamsEnabled,
            onCheckedChange = { checked -> applyFilterEdit { it.copy(trafficJamsEnabled = checked) } },
            testTag = "waze_filter_toggle_traffic_jams"
        )
    }
}

/**
 * Clean-cut 0.5-mi Road Controls Manager mounted inside Accordion 6 (**Road Controls**),
 * available in BOTH Standard and Enthusiast modes and passenger-gated above 5 mph:
 * - Master Show Road Controls toggle
 * - Regional OSM Road Control Download (10 / 15 / 25 mi radius, 7-day Wi-Fi refresh, Sync Now / Clear Cache)
 * - 1.5s hold-to-reset local overrides + Heatmap tab management pointer
 */
@Composable
internal fun SettingsRoadControlsContent(
    viewModel: RadarHudViewModel,
    settings: RadarHudSettings,
    isMotionLocked: Boolean,
    onRequirePassengerConfirm: () -> Unit
) {
    val colors = RadarTheme.colors
    val learnedControls by viewModel.learnedRoadControls.collectAsStateWithLifecycle()
    val upcomingControlsCountFlow = remember(viewModel) {
        viewModel.upcomingRoadControls
            .map { it.size }
            .distinctUntilChanged()
    }
    val initialUpcomingControlsCount = remember(viewModel) {
        viewModel.upcomingRoadControls.value.size
    }
    val upcomingControlsCount by upcomingControlsCountFlow.collectAsStateWithLifecycle(
        initialValue = initialUpcomingControlsCount
    )
    val syncState by viewModel.roadControlCacheSyncState.collectAsStateWithLifecycle()
    var manualSyncRequested by remember { mutableStateOf(false) }
    var sawManualSyncRunning by remember { mutableStateOf(false) }
    var manualSyncCompletedCount by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(syncState.isSyncing, syncState.lastError, syncState.totalCachedCount) {
        if (syncState.isSyncing) {
            if (manualSyncRequested) {
                sawManualSyncRunning = true
                manualSyncCompletedCount = null
            }
        } else if (manualSyncRequested && sawManualSyncRunning) {
            manualSyncRequested = false
            sawManualSyncRunning = false
            if (syncState.lastError.isNullOrBlank()) {
                manualSyncCompletedCount = syncState.totalCachedCount
            }
        } else if (manualSyncRequested && !syncState.lastError.isNullOrBlank()) {
            manualSyncRequested = false
            sawManualSyncRunning = false
            manualSyncCompletedCount = null
        }
    }

    val overridePartition = remember(learnedControls) {
        RoadControlLearningEngine.partitionManualRoadControlOverrides(
            learnedControls.map { control ->
                LearnedRoadControlEntity(
                    id = control.id,
                    controlType = control.controlType.name,
                    latitude = control.latitude,
                    longitude = control.longitude,
                    headingDeg = control.headingDeg,
                    roadName = control.roadName,
                    stopCount = control.stopCount,
                    passThroughCount = control.passThroughCount,
                    avgStopDurationMs = control.avgStopDurationMs,
                    status = control.status.name,
                    createdAtMs = control.createdAtMs,
                    lastSeenAtMs = control.lastSeenAtMs,
                    userLocked = control.userLocked,
                    userDeleted = control.userDeleted
                )
            }
        )
    }
    val customOverrideCount = overridePartition.activeOverrides.size
    val hiddenOverrideCount = overridePartition.tombstones.size
    val totalManualOverrides = customOverrideCount + hiddenOverrideCount
    val hasManualOverrides = totalManualOverrides > 0
    val selectedRadiusMi = settings.clampedRoadControlDownloadRadiusMi
    val relativeNowMs = rememberTwoMinuteClockEpochMs()
    val lastUpdatedLabel = remember(syncState.lastSyncEpochMs, syncState.isSyncing, relativeNowMs) {
        formatOsmCacheLastUpdated(syncState.lastSyncEpochMs, nowMs = relativeNowMs)
    }
    val badgeLabel = if (settings.showRoadControlsEnabled) "Pins On" else "Off"

    fun guardPassengerEdit(action: () -> Unit) {
        if (isMotionLocked) {
            onRequirePassengerConfirm()
        } else {
            action()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("section_road_controls"),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Traffic,
                    contentDescription = null,
                    tint = colors.accent,
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    text = "0.5-mi Road Controls",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.accent
                )
            }
            SolidStatusBadge(
                text = badgeLabel,
                containerColor = if (settings.showRoadControlsEnabled) {
                    colors.accentContainer
                } else {
                    colors.cardElevated
                },
                contentColor = if (settings.showRoadControlsEnabled) {
                    colors.onAccentContainer
                } else {
                    colors.textSecondary
                },
                modifier = Modifier.testTag("road_controls_status_badge")
            )
        }

        if (isMotionLocked) {
            Card(
                colors = CardDefaults.cardColors(containerColor = colors.cardElevated),
                border = BorderStroke(1.dp, colors.accent.copy(alpha = 0.5f)),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("road_controls_motion_lock_banner")
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Lock,
                        contentDescription = "Motion locked",
                        tint = colors.accent,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = "Locked above 5 mph — tap any control to confirm passenger access.",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textSecondary,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }

        ToggleSettingRow(
            icon = Icons.Default.Traffic,
            title = "Show Upcoming Traffic Lights & Stop Signs (0.5 mi)",
            subtitle = "Display low-clutter stop-sign and signal pins within 0.5 mi along your route or heading ($upcomingControlsCount active ahead)",
            checked = settings.showRoadControlsEnabled,
            onCheckedChange = { enabled ->
                guardPassengerEdit { viewModel.setShowRoadControlsEnabled(enabled) }
            },
            testTag = "toggle_show_road_controls"
        )

        HorizontalDivider(thickness = 1.dp, color = colors.divider)

        // Compact OSM Road Control Download Controls
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("section_osm_road_control_download"),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.CloudDownload,
                        contentDescription = null,
                        tint = colors.accent,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = "OSM Road Control Download",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.accent,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                SolidStatusBadge(
                    text = "${syncState.totalCachedCount} Cached",
                    containerColor = if (syncState.totalCachedCount > 0) colors.accentContainer else colors.cardElevated,
                    contentColor = if (syncState.totalCachedCount > 0) colors.onAccentContainer else colors.textSecondary,
                    modifier = Modifier.testTag("osm_road_controls_cached_badge")
                )
            }

            Surface(
                shape = RoundedCornerShape(12.dp),
                color = colors.cardElevated,
                border = BorderStroke(1.dp, colors.outline.copy(alpha = 0.7f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("osm_road_controls_status_box")
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = "${syncState.cachedTrafficLightCount} Traffic Lights • ${syncState.cachedStopSignCount} Stop Signs",
                        fontFamily = MonoFontFamily,
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontWeight = FontWeight.SemiBold,
                            fontFeatureSettings = "tnum"
                        ),
                        color = colors.textPrimary,
                        modifier = Modifier.testTag("osm_road_controls_counts_value")
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        if (syncState.isSyncing) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(14.dp),
                                strokeWidth = 2.dp,
                                color = colors.accent
                            )
                        }
                        val providerSuffix = syncState.lastProviderName
                            ?.takeIf { it.isNotBlank() }
                            ?.let { " • $it" }
                            .orEmpty()
                        Text(
                            text = if (syncState.isSyncing) {
                                "Syncing regional OSM intersections..."
                            } else {
                                "Last updated: $lastUpdatedLabel$providerSuffix"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = if (syncState.isSyncing) colors.accent else colors.textSecondary,
                            modifier = Modifier.testTag("osm_road_controls_last_updated_value")
                        )
                    }
                    val roadControlErrMsg = syncState.lastError?.takeIf { it.isNotBlank() && !syncState.isSyncing }
                    val completedCount = manualSyncCompletedCount?.takeIf { !syncState.isSyncing }
                    if (roadControlErrMsg != null) {
                        Text(
                            text = roadControlErrMsg,
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.warningAccent,
                            modifier = Modifier.testTag("osm_road_controls_error_text")
                        )
                    } else if (completedCount != null) {
                        Text(
                            text = "Sync complete — $completedCount regional marks cached.",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.successAccent,
                            modifier = Modifier.testTag("osm_road_controls_sync_feedback")
                        )
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "Road-Control Download Radius",
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.textSecondary
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("osm_road_controls_radius_row"),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    ROAD_CONTROL_RADIUS_OPTIONS_MI.forEach { radiusMi ->
                        val selected = selectedRadiusMi == radiusMi
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = if (selected) colors.accent else colors.cardElevated,
                            border = BorderStroke(
                                width = 1.dp,
                                color = if (selected) colors.accent else colors.outline
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .selectable(
                                    selected = selected,
                                    role = Role.RadioButton,
                                    onClick = {
                                        guardPassengerEdit {
                                            viewModel.setRoadControlDownloadRadiusMi(radiusMi)
                                        }
                                    }
                                )
                                .testTag("osm_road_controls_radius_chip_$radiusMi")
                        ) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 6.dp, vertical = 10.dp)
                            ) {
                                Text(
                                    text = "$radiusMi mi",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                    color = if (selected) contrastSafeOnAccent(colors.accent) else colors.textPrimary,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }

            ToggleSettingRow(
                icon = Icons.Default.Wifi,
                title = "7-Day Wi-Fi Auto-Refresh",
                subtitle = "Automatically refresh cached regional traffic lights & stop signs every 7 days on Wi-Fi",
                checked = settings.roadControlWeeklyWifiAutoRefreshEnabled,
                onCheckedChange = { enabled ->
                    guardPassengerEdit {
                        viewModel.setRoadControlWeeklyWifiAutoRefreshEnabled(enabled)
                    }
                },
                testTag = "toggle_osm_road_controls_weekly_wifi"
            )

            BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                val stackActions = maxWidth < 300.dp
                val renderSyncNow: @Composable (Modifier) -> Unit = { btnMod ->
                    FilledTonalButton(
                        onClick = {
                            guardPassengerEdit {
                                manualSyncRequested = true
                                sawManualSyncRunning = false
                                manualSyncCompletedCount = null
                                viewModel.syncOsmRoadControlsNow(forceRefresh = true)
                            }
                        },
                        enabled = !syncState.isSyncing,
                        colors = settingsThemePrimaryButtonColors(),
                        shape = RoundedCornerShape(12.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                        modifier = btnMod
                            .heightIn(min = 48.dp)
                            .testTag("button_sync_osm_road_controls_now")
                    ) {
                        if (syncState.isSyncing) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = contrastSafeOnAccent(colors.accent)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "Syncing...",
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Default.CloudDownload,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "Sync Now",
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
                val renderClearCache: @Composable (Modifier) -> Unit = { clearMod ->
                    OutlinedButton(
                        onClick = {
                            guardPassengerEdit { viewModel.clearOsmRoadControlsCache() }
                        },
                        enabled = !syncState.isSyncing,
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, colors.dangerAccent.copy(alpha = 0.55f)),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                        modifier = clearMod
                            .heightIn(min = 48.dp)
                            .testTag("button_clear_osm_road_controls_cache")
                    ) {
                        Icon(
                            imageVector = Icons.Default.DeleteOutline,
                            contentDescription = null,
                            tint = colors.dangerAccent,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "Clear Cache",
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.textPrimary,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                if (stackActions) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        renderSyncNow(Modifier.fillMaxWidth())
                        renderClearCache(Modifier.fillMaxWidth())
                    }
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        renderSyncNow(Modifier.weight(1f))
                        renderClearCache(Modifier.weight(1f))
                    }
                }
            }

            Text(
                text = "Updates merge new regional intersections into your cache without erasing existing marks. Use Clear Cache to reset.",
                style = MaterialTheme.typography.bodySmall,
                color = colors.textSecondary,
                modifier = Modifier.testTag("osm_road_controls_additive_note")
            )
        }

        Text(
            text = "Best-effort & provider-dependent: Uses regional OpenStreetMap intersection data plus your local manual overrides. Visual map pins only — never overrides live road signs, signals, or radar/Waze alerts.",
            style = MaterialTheme.typography.bodySmall,
            color = colors.textSecondary,
            modifier = Modifier.testTag("road_controls_best_effort_note")
        )

        HorizontalDivider(thickness = 1.dp, color = colors.divider)

        // Heatmap management pointer + preserved 1.5s Hold-to-Reset local overrides
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = colors.cardElevated,
            border = BorderStroke(1.dp, colors.outline.copy(alpha = 0.7f)),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("road_controls_heatmap_pointer")
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Map,
                    contentDescription = null,
                    tint = colors.accent,
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    text = "To add, edit, or hide individual traffic lights or stop signs, manage pins directly on the Heatmap tab.",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textSecondary,
                    modifier = Modifier.weight(1f)
                )
            }
        }

        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val stackResetHeader = maxWidth < 300.dp
            val renderClearOverrides: @Composable (Modifier) -> Unit = { clearMod ->
                HoldToResetSurface(
                    enabled = hasManualOverrides,
                    onHoldComplete = {
                        guardPassengerEdit { viewModel.clearLearnedRoadControls() }
                    },
                    shape = RoundedCornerShape(10.dp),
                    containerColor = colors.cardElevated,
                    borderColor = if (hasManualOverrides) {
                        colors.dangerAccent.copy(alpha = 0.6f)
                    } else {
                        colors.outline
                    },
                    modifier = clearMod,
                    testTag = "clear_all_learned_road_controls_button"
                ) { isHolding ->
                    Row(
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally)
                    ) {
                        Icon(
                            imageVector = Icons.Default.DeleteOutline,
                            contentDescription = null,
                            tint = when {
                                !hasManualOverrides -> colors.textMuted
                                isHolding -> colors.dangerAccent
                                else -> colors.textSecondary
                            },
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = if (isHolding) "Hold 1.5s…" else "Hold to Reset Overrides",
                            style = MaterialTheme.typography.labelSmall,
                            color = when {
                                !hasManualOverrides -> colors.textMuted
                                isHolding -> colors.dangerAccent
                                else -> colors.textPrimary
                            },
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            if (stackResetHeader) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Text(
                            text = "Local Overrides ($totalManualOverrides)",
                            style = MaterialTheme.typography.titleSmall,
                            color = colors.accent,
                            modifier = Modifier.testTag("local_road_control_overrides_header")
                        )
                        Text(
                            text = "$customOverrideCount custom • $hiddenOverrideCount hidden (25m OSM mute)",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.textSecondary
                        )
                    }
                    renderClearOverrides(Modifier.fillMaxWidth())
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                        Text(
                            text = "Local Overrides ($totalManualOverrides)",
                            style = MaterialTheme.typography.titleSmall,
                            color = colors.accent,
                            modifier = Modifier.testTag("local_road_control_overrides_header")
                        )
                        Text(
                            text = "$customOverrideCount custom • $hiddenOverrideCount hidden (25m OSM mute)",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.textSecondary
                        )
                    }
                    renderClearOverrides(Modifier)
                }
            }
        }

        Text(
            text = "Reset also clears Directional Stop-Sign Auto-Ignores.",
            style = MaterialTheme.typography.bodySmall,
            color = colors.textSecondary,
            modifier = Modifier.testTag("road_controls_reset_auto_ignores_note")
        )
    }
}
