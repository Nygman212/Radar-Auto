package com.example.phone

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.Landscape
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Navigation
import androidx.compose.material.icons.filled.ReportProblem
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.BuildConfig
import com.example.R
import com.example.overlays.MachEHeadlightController
import com.example.service.TrafficCameraRepository
import com.example.state.ActiveTelemetryGauge
import com.example.state.DriverModeSilo
import com.example.state.DriverModeUiPolicy
import com.example.state.MachEHeadlightMode
import com.example.state.MapStyleMode
import com.example.state.MapViewTheme
import com.example.state.RadarAppState
import com.example.state.RadarHudSettings
import com.example.state.TelemetrySlotMode
import com.example.state.WazeAlertFilterConfig
import com.example.ui.theme.MonoFontFamily
import com.example.ui.theme.RadarTheme
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

private val CAMERA_RADIUS_OPTIONS_MI = listOf(25, 50, 100)

/**
 * Upgraded & relocated Direct OSM Regional Speed & Red-Light Camera Database card mounted directly
 * inside Accordion 4 (**Map, Cameras & Navigation**).
 *
 * Bound directly to [com.example.state.TrafficCameraDbStatus] and [RadarHudViewModel] direct
 * regional download, radius, weekly Wi-Fi auto-refresh, and 1.5s hold-to-clear actions with zero
 * CSV/GeoJSON file-import or SAF launchers.
 */
@Composable
internal fun SettingsTrafficCameraDatabaseCard(
    viewModel: RadarHudViewModel,
    settings: RadarHudSettings,
    isMotionLocked: Boolean,
    onRequirePassengerConfirm: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = RadarTheme.colors
    val dbStatus by viewModel.trafficCameraDbStatus.collectAsStateWithLifecycle()
    val trafficCameras by viewModel.trafficCameras.collectAsStateWithLifecycle()

    fun guardPassengerEdit(action: () -> Unit) {
        if (isMotionLocked) {
            onRequirePassengerConfirm()
        } else {
            action()
        }
    }

    val totalCount = if (trafficCameras.isNotEmpty()) trafficCameras.size else dbStatus.totalCameraCount
    val speedCount = dbStatus.speedCameraCount
    val redLightCount = dbStatus.redLightCameraCount
    val combinedCount = dbStatus.combinedCameraCount
    val selectedRadiusMi = RadarHudSettings.normalizeCameraDownloadRadiusMi(dbStatus.cameraDownloadRadiusMi)
    val weeklyWifiEnabled = dbStatus.cameraWeeklyWifiAutoRefreshEnabled

    val nowMs = remember(dbStatus.lastUpdatedMs, dbStatus.isRefreshing) { System.currentTimeMillis() }
    val lastUpdatedLabel = remember(dbStatus.lastUpdatedMs, nowMs) {
        formatCameraLastUpdatedLabel(dbStatus.lastUpdatedMs, nowMs)
    }
    val nextAutoRefreshLabel = remember(dbStatus.lastUpdatedMs, weeklyWifiEnabled, nowMs) {
        formatCameraNextRefreshLabel(
            lastUpdatedMs = dbStatus.lastUpdatedMs,
            weeklyWifiEnabled = weeklyWifiEnabled,
            nowMs = nowMs
        )
    }
    val countsSummaryText = remember(speedCount, redLightCount, combinedCount, totalCount) {
        buildString {
            append("$speedCount Speed (SC) • $redLightCount Red-Light (RLC)")
            if (combinedCount > 0) {
                append(" • $combinedCount Dual")
            }
            append(" • $totalCount Total")
        }
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = colors.cardElevated),
        border = BorderStroke(1.dp, colors.outline),
        shape = RoundedCornerShape(14.dp),
        modifier = modifier
            .fillMaxWidth()
            .testTag("section_traffic_camera_db")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Card Header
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
                        imageVector = Icons.Default.CameraAlt,
                        contentDescription = null,
                        tint = colors.accent,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = "Speed & Red-Light Cameras",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                SolidStatusBadge(
                    text = if (totalCount > 0) "$totalCount Total" else "Empty",
                    containerColor = if (totalCount > 0) colors.accentContainer else colors.card,
                    contentColor = if (totalCount > 0) colors.onAccentContainer else colors.textSecondary,
                    modifier = Modifier.testTag("camera_db_total_badge")
                )
            }

            if (isMotionLocked) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = colors.card,
                    border = BorderStroke(1.dp, colors.warningAccent.copy(alpha = 0.55f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("camera_db_motion_lock_banner")
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Lock,
                            contentDescription = "Motion locked",
                            tint = colors.warningAccent,
                            modifier = Modifier.size(16.dp)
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

            // Cached Counts & Sync Timestamps Panel
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = colors.card,
                border = BorderStroke(1.dp, colors.outline.copy(alpha = 0.7f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("camera_db_status_summary_box")
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = countsSummaryText,
                        fontFamily = MonoFontFamily,
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontWeight = FontWeight.SemiBold,
                            fontFeatureSettings = "tnum"
                        ),
                        color = colors.textPrimary,
                        modifier = Modifier.testTag("camera_db_counts_value")
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Last Updated",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.textSecondary,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .weight(1f, fill = false)
                                .padding(end = 8.dp)
                        )
                        Text(
                            text = lastUpdatedLabel,
                            fontFamily = MonoFontFamily,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (dbStatus.lastUpdatedMs > 0L) colors.textPrimary else colors.textMuted,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.testTag("camera_db_last_overpass_refresh_time")
                        )
                    }
                    dbStatus.lastMirrorLabel?.takeIf { it.isNotBlank() }?.let { mirrorLabel ->
                        val isFallback = mirrorLabel.equals(
                            com.example.service.OverpassCameraClient.FALLBACK_LABEL,
                            ignoreCase = true
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Last Server",
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.textSecondary,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier
                                    .weight(1f, fill = false)
                                    .padding(end = 8.dp)
                            )
                            Text(
                                text = "$mirrorLabel server",
                                fontFamily = MonoFontFamily,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (isFallback) colors.warningAccent else colors.textPrimary,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.testTag("camera_db_last_mirror_source")
                            )
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Next Auto-Refresh",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.textSecondary,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .weight(1f, fill = false)
                                .padding(end = 8.dp)
                        )
                        Text(
                            text = nextAutoRefreshLabel,
                            fontFamily = MonoFontFamily,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (weeklyWifiEnabled) colors.accent else colors.textMuted,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.testTag("camera_db_next_refresh_time")
                        )
                    }
                }
            }

            // Compact Radius Selector Chips: 25 mi | 50 mi | 100 mi (non-clipping segmented pills)
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "Download Radius",
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.textSecondary
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("camera_db_radius_chips_row"),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    CAMERA_RADIUS_OPTIONS_MI.forEach { radiusMi ->
                        val selected = selectedRadiusMi == radiusMi
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = if (selected) colors.accent else colors.card,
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
                                        guardPassengerEdit { viewModel.setCameraDownloadRadiusMi(radiusMi) }
                                    }
                                )
                                .testTag("camera_db_radius_chip_$radiusMi")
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

            // Primary 1-Tap Update Cameras Now Button + Subtle Hold-to-Clear (responsive for narrow 2-column panes)
            BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                val stackActionsVertically = maxWidth < 320.dp
                val renderUpdateButton: @Composable (Modifier) -> Unit = { buttonModifier ->
                    FilledTonalButton(
                        onClick = {
                            guardPassengerEdit { viewModel.refreshRegionalCamerasNow() }
                        },
                        enabled = !dbStatus.isRefreshing,
                        colors = settingsThemePrimaryButtonColors(),
                        shape = RoundedCornerShape(12.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                        modifier = buttonModifier
                            .heightIn(min = 48.dp)
                            .testTag("camera_db_refresh_osm_button")
                    ) {
                        if (dbStatus.isRefreshing) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = contrastSafeOnAccent(colors.accent)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "Updating Cameras…",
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
                                text = "Update Cameras Now",
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                val renderClearButton: @Composable (Modifier, String) -> Unit = { clearModifier, idleLabel ->
                    HoldToResetSurface(
                        enabled = !dbStatus.isRefreshing,
                        onHoldComplete = {
                            guardPassengerEdit { viewModel.clearCachedTrafficCameras() }
                        },
                        shape = RoundedCornerShape(12.dp),
                        containerColor = colors.card,
                        borderColor = colors.dangerAccent.copy(alpha = 0.55f),
                        modifier = clearModifier,
                        testTag = "camera_db_clear_button"
                    ) { isHolding ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .padding(horizontal = 8.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally)
                        ) {
                            Icon(
                                imageVector = Icons.Default.DeleteOutline,
                                contentDescription = "Hold 1.5 seconds to clear cached cameras",
                                tint = if (isHolding) colors.dangerAccent else colors.textSecondary,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = if (isHolding) "Hold 1.5s…" else idleLabel,
                                style = MaterialTheme.typography.labelMedium,
                                color = if (isHolding) colors.dangerAccent else colors.textSecondary,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                if (stackActionsVertically) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        renderUpdateButton(Modifier.fillMaxWidth())
                        if (totalCount > 0) {
                            renderClearButton(Modifier.fillMaxWidth(), "Hold to Clear Cache")
                        }
                    }
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        renderUpdateButton(Modifier.weight(1f))
                        if (totalCount > 0) {
                            renderClearButton(Modifier.width(96.dp), "Clear")
                        }
                    }
                }
            }

            // Inline live progress / success / error feedback
            dbStatus.lastRefreshMessage?.takeIf { it.isNotBlank() }?.let { feedback ->
                val feedbackColor = when {
                    dbStatus.isRefreshing -> colors.accent
                    dbStatus.lastRefreshWasError -> colors.dangerAccent
                    else -> colors.successAccent
                }
                Text(
                    text = feedback,
                    style = MaterialTheme.typography.labelSmall,
                    color = feedbackColor,
                    modifier = Modifier.testTag("camera_db_refresh_feedback")
                )
            }

            HorizontalDivider(thickness = 1.dp, color = colors.divider)

            // Weekly Wi-Fi Auto-Refresh Toggle (Default ON)
            ToggleSettingRow(
                icon = Icons.Default.Wifi,
                title = "Auto-Refresh Weekly on Wi-Fi",
                subtitle = "Silently refresh regional OpenStreetMap cameras every 7 days on unmetered Wi-Fi",
                checked = weeklyWifiEnabled,
                onCheckedChange = { enabled ->
                    guardPassengerEdit { viewModel.setCameraWeeklyWifiAutoRefreshEnabled(enabled) }
                },
                testTag = "camera_db_weekly_wifi_toggle"
            )

            // Speed & Red-Light Camera Alert Toggles
            HorizontalDivider(thickness = 1.dp, color = colors.divider)
            ToggleSettingRow(
                icon = Icons.Default.CameraAlt,
                title = stringResource(R.string.speed_camera_alerts_title),
                subtitle = "${stringResource(R.string.speed_camera_alerts_subtitle)} ($totalCount cached)",
                checked = settings.speedCameraAlertsEnabled,
                onCheckedChange = { viewModel.setSpeedCameraAlertsEnabled(it) },
                testTag = "toggle_speed_camera_alerts"
            )
            ToggleSettingRow(
                icon = Icons.Default.Traffic,
                title = stringResource(R.string.red_light_camera_alerts_title),
                subtitle = stringResource(R.string.red_light_camera_alerts_subtitle),
                checked = settings.redLightCameraAlertsEnabled,
                onCheckedChange = { viewModel.setRedLightCameraAlertsEnabled(it) },
                testTag = "toggle_red_light_camera_alerts"
            )

            // 1-line WzSabre merge note
            Text(
                text = "Live WzSabre cameras merge automatically when installed.",
                style = MaterialTheme.typography.bodySmall,
                color = colors.textMuted,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.testTag("camera_db_wzsabre_merge_note")
            )
        }
    }
}

private fun formatCameraLastUpdatedLabel(lastUpdatedMs: Long, nowMs: Long): String {
    if (lastUpdatedMs <= 0L) return "Not downloaded yet"
    val diffMs = (nowMs - lastUpdatedMs).coerceAtLeast(0L)
    return when {
        diffMs < 60_000L -> "Just now"
        diffMs < 3_600_000L -> "${diffMs / 60_000L}m ago"
        diffMs < 86_400_000L -> {
            val hours = diffMs / 3_600_000L
            val timeStr = SimpleDateFormat("h:mm a", Locale.US).format(Date(lastUpdatedMs))
            "${hours}h ago ($timeStr)"
        }
        else -> SimpleDateFormat("MMM d, yyyy", Locale.US).format(Date(lastUpdatedMs))
    }
}

private fun formatCameraNextRefreshLabel(
    lastUpdatedMs: Long,
    weeklyWifiEnabled: Boolean,
    nowMs: Long
): String {
    if (!weeklyWifiEnabled) return "Off"
    if (lastUpdatedMs <= 0L) return "On Wi-Fi"
    val nextMs = lastUpdatedMs + TrafficCameraRepository.WEEKLY_REFRESH_INTERVAL_MS
    return if (nextMs <= nowMs) {
        "On Wi-Fi"
    } else {
        "${SimpleDateFormat("MMM d", Locale.US).format(Date(nextMs))} (On Wi-Fi)"
    }
}

/**
 * Full content for Accordion 4 (**Map, Cameras & Navigation**):
 * - Map View, Style & Overlays
 * - Upgraded Direct OSM Camera Database Card (`SettingsTrafficCameraDatabaseCard`)
 * - 0.5-mi Road Controls (Traffic Lights & Stop Signs + Learned Intersections)
 * - Headlight Mode & Sunrise/Sunset offset
 * - Top HUD Text Size
 * - Cockpit Upcoming Steps (`3 | 4`)
 * - Corridor Filters & Turn Preview Timing (Enthusiast)
 * - Speedometer Telemetry Slot & G-Force controls (Enthusiast)
 */
@Composable
internal fun SettingsMapCamerasAndNavigationContent(
    viewModel: RadarHudViewModel,
    settings: RadarHudSettings,
    uiPolicy: DriverModeUiPolicy = DriverModeSilo.uiPolicyFor(RadarAppState.driverMode.value),
    isMotionLocked: Boolean,
    onRequirePassengerConfirm: () -> Unit
) {
    val colors = RadarTheme.colors
    val carDarkMode by RadarAppState.carDarkMode.collectAsStateWithLifecycle()
    val currentLocation by RadarAppState.currentLocation.collectAsStateWithLifecycle()
    val ambientWeather by RadarAppState.ambientWeather.collectAsStateWithLifecycle()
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
    val headlightsNowOn = MachEHeadlightController.shouldEnableHeadlights(
        mode = settings.machEHeadlightMode,
        offsetMinutes = settings.headlightSolarOffsetMinutes,
        location = currentLocation,
        carIsDarkMode = carDarkMode,
        persistedLatitude = settings.lastValidGpsLat,
        persistedLongitude = settings.lastValidGpsLng,
        isPrecipitating = ambientWeather?.isPrecipitating == true
    )
    val daytimeWindowSummary = MachEHeadlightController.formatDaytimeWindowSummary(
        latitude = currentLocation?.takeIf { MachEHeadlightController.isValidGpsFix(it) }?.latitude,
        longitude = currentLocation?.takeIf { MachEHeadlightController.isValidGpsFix(it) }?.longitude,
        offsetMinutes = settings.headlightSolarOffsetMinutes,
        persistedLatitude = settings.lastValidGpsLat,
        persistedLongitude = settings.lastValidGpsLng
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("section_map_style"),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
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
                    val streetTarget = if (normalizedMapTheme == MapViewTheme.SATELLITE) {
                        MapViewTheme.AUTO_ADAPTIVE
                    } else {
                        normalizedMapTheme
                    }
                    viewModel.saveSettings(settings.copy(mapViewTheme = streetTarget))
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
                    if (hasTomTomKey) {
                        viewModel.saveSettings(settings.copy(mapViewTheme = MapViewTheme.SATELLITE))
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
                        if (chipEnabled) {
                            viewModel.saveSettings(settings.copy(mapViewTheme = theme))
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
            onCheckedChange = { viewModel.saveSettings(settings.copy(showTrafficLayer = it)) },
            testTag = "settings_toggle_traffic"
        )
        ToggleSettingRow(
            icon = Icons.Default.Speed,
            title = stringResource(R.string.speed_auto_zoom_title),
            subtitle = stringResource(R.string.speed_auto_zoom_subtitle),
            checked = settings.speedAutoZoomEnabled,
            onCheckedChange = { viewModel.saveSettings(settings.copy(speedAutoZoomEnabled = it)) },
            testTag = "settings_toggle_speed_auto_zoom"
        )
        ToggleSettingRow(
            icon = Icons.AutoMirrored.Filled.AltRoute,
            title = stringResource(R.string.avoid_tolls_label),
            subtitle = "Exclude toll roads from TomTom Extended Routing & Matrix ETAs",
            checked = settings.avoidTolls,
            onCheckedChange = { if (it != settings.avoidTolls) viewModel.toggleAvoidTolls() },
            testTag = "settings_toggle_avoid_tolls"
        )
        ToggleSettingRow(
            icon = Icons.AutoMirrored.Filled.AltRoute,
            title = stringResource(R.string.avoid_highways_label),
            subtitle = "Prefer surface roads over motorways when routing",
            checked = settings.avoidHighways,
            onCheckedChange = { if (it != settings.avoidHighways) viewModel.toggleAvoidHighways() },
            testTag = "settings_toggle_avoid_highways"
        )
        ToggleSettingRow(
            icon = Icons.Default.Layers,
            title = "SABRE Trap Heatmap Overlay",
            subtitle = "Highlight recurring speed trap zones on map",
            checked = settings.showSabreHeatmapLayer,
            onCheckedChange = { viewModel.saveSettings(settings.copy(showSabreHeatmapLayer = it)) }
        )
        ToggleSettingRow(
            icon = Icons.Default.Layers,
            title = "NEXRAD Weather Radar Layer",
            subtitle = "Overlay live precipitation tiles",
            checked = settings.showWeatherRadarLayer,
            onCheckedChange = { viewModel.saveSettings(settings.copy(showWeatherRadarLayer = it)) }
        )
        if (uiPolicy.showGranularNavigationSliders) {
            ToggleSettingRow(
                icon = Icons.Default.Layers,
                title = "Overhead Aircraft Layer",
                subtitle = "Show nearby ADS-B enforcement aircraft",
                checked = settings.showAircraftLayer,
                onCheckedChange = { viewModel.saveSettings(settings.copy(showAircraftLayer = it)) },
                testTag = "settings_toggle_aircraft_layer"
            )
        }
        ToggleSettingRow(
            icon = Icons.Default.Landscape,
            title = stringResource(R.string.altitude_pill_title),
            subtitle = stringResource(R.string.altitude_pill_subtitle),
            checked = settings.showAltitudeInStatusPill,
            onCheckedChange = { viewModel.setShowAltitudeInStatusPill(it) },
            testTag = "settings_toggle_altitude_pill"
        )

        // 2. Upgraded Direct OSM Camera Database Card
        HorizontalDivider(thickness = 1.dp, color = colors.divider)
        SettingsTrafficCameraDatabaseCard(
            viewModel = viewModel,
            settings = settings,
            isMotionLocked = isMotionLocked,
            onRequirePassengerConfirm = onRequirePassengerConfirm
        )

        // 3. 0.5-mi Road Controls (Traffic Lights & Stop Signs + Learned Intersections)
        HorizontalDivider(thickness = 1.dp, color = colors.divider)
        SettingsRoadControlsContent(
            viewModel = viewModel,
            settings = settings,
            isMotionLocked = isMotionLocked,
            onRequirePassengerConfirm = onRequirePassengerConfirm
        )

        // 4. Headlight Mode & Sunrise/Sunset Solar Offset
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
                    onClick = { viewModel.saveSettings(settings.copy(machEHeadlightMode = mode)) },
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
            SliderSettingRow(
                title = stringResource(R.string.mache_headlight_offset_title),
                value = settings.headlightSolarOffsetMinutes.toFloat(),
                valueRange = 0f..100f,
                valueFormatter = { "${it.roundToInt()} min" },
                onValueCommitted = {
                    viewModel.saveSettings(
                        settings.copy(headlightSolarOffsetMinutes = it.roundToInt().coerceIn(0, 100))
                    )
                },
                testTag = "mache_headlight_offset_slider"
            )
            Text(
                text = "$daytimeWindowSummary • Auto-refreshes every 2 min",
                style = MaterialTheme.typography.bodySmall,
                color = colors.textSecondary
            )
        }

        // 5. Top HUD Text Scale
        HorizontalDivider(thickness = 1.dp, color = colors.divider)
        SettingsTopHudFontScaleSection(viewModel = viewModel)

        // 6. Cockpit Upcoming Steps (3 | 4)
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
                            onClick = { viewModel.setCockpitUpcomingStepsCount(stepCount) },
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
                            onClick = { viewModel.setCockpitUpcomingStepsCount(stepCount) },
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

        // 7. Corridor Filters & Turn Preview Timing (Enthusiast-only)
        if (uiPolicy.showCorridorFiltersCard) {
            HorizontalDivider(thickness = 1.dp, color = colors.divider)
            SettingsCorridorFiltersContent(
                viewModel = viewModel,
                settings = settings,
                uiPolicy = uiPolicy
            )
        }

        // 8. Speedometer Telemetry Slot & G-Force Controls (Enthusiast-only so user is never stranded if set to None)
        if (uiPolicy.showAdvancedTelemetryControls) {
            HorizontalDivider(thickness = 1.dp, color = colors.divider)
            SettingsTelemetrySlotEnthusiastContent(
                viewModel = viewModel,
                settings = settings
            )
        }
    }
}

@Composable
private fun SettingsTelemetrySlotEnthusiastContent(
    viewModel: RadarHudViewModel,
    settings: RadarHudSettings
) {
    val colors = RadarTheme.colors
    val telemetryGaugeState by viewModel.telemetryGaugeState.collectAsStateWithLifecycle()
    val currentSpeedMph by viewModel.currentSpeedMph.collectAsStateWithLifecycle()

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
                    val face = when (telemetryGaugeState.activeGauge) {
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
                                onClick = { viewModel.setTelemetrySlotMode(mode) },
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
                                onClick = { viewModel.setTelemetrySlotMode(mode) },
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
            onCheckedChange = { viewModel.setShowTelemetryGaugeOnAuto(it) },
            testTag = "settings_toggle_telemetry_on_auto"
        )

        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = stringResource(R.string.telemetry_trip_selector_title),
                style = MaterialTheme.typography.labelLarge,
                color = colors.accent
            )
            TelemetryTripModeSelectorRow(
                selectedMode = telemetryGaugeState.tripMode,
                liveAutoClearDeadlineMs = telemetryGaugeState.liveAutoClearDeadlineMs,
                onSelect = { viewModel.setTelemetryTripMode(it) },
                onHoldReset = { viewModel.resetTelemetryTripBucket(it) },
                testTagPrefix = "settings_telemetry_trip",
                compact = false
            )
            Text(
                text = stringResource(R.string.telemetry_trip_selector_caption),
                style = MaterialTheme.typography.bodySmall,
                color = colors.textSecondary
            )
            telemetryGaugeState.lastResetFeedback?.takeIf { it.isNotBlank() }?.let { feedback ->
                Text(
                    text = feedback,
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.successAccent,
                    modifier = Modifier.testTag("settings_telemetry_reset_feedback")
                )
            }
        }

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
                val snapped = ((raw * 2f).roundToInt() / 2f).coerceIn(0f, 5f)
                viewModel.setGForceCometTailSeconds(snapped)
            },
            testTag = "slider_gforce_comet_tail"
        )
        Text(
            text = stringResource(R.string.telemetry_comet_tail_caption),
            style = MaterialTheme.typography.bodySmall,
            color = colors.textSecondary
        )

        val isParkedForCal = currentSpeedMph < com.example.service.TelemetryGaugeTracker.PARKED_CALIBRATION_MAX_MPH
        OutlinedButton(
            onClick = { viewModel.calibrateGForceZero() },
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
        telemetryGaugeState.calibrationFeedback?.takeIf { it.isNotBlank() }?.let { calFeedback ->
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
    uiPolicy: DriverModeUiPolicy = DriverModeSilo.uiPolicyFor(RadarAppState.driverMode.value)
) {
    if (!uiPolicy.showCorridorFiltersCard) return
    val colors = RadarTheme.colors
    val playCompliantAaLayoutEnabled by viewModel.playCompliantAaLayoutEnabled.collectAsStateWithLifecycle()
    val isNativeAaLayout = playCompliantAaLayoutEnabled ||
        settings.playCompliantAaLayoutEnabled ||
        BuildConfig.IS_PLAY_STORE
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
                    viewModel.saveSettings(
                        settings.copy(
                            alertThresholdMiles = 1.5f,
                            corridorWidthMeters = 45f,
                            lookaheadMiles = 6.0f
                        )
                    )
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
                    viewModel.saveSettings(
                        settings.copy(
                            alertThresholdMiles = 0.8f,
                            corridorWidthMeters = 30f,
                            lookaheadMiles = 2.5f
                        )
                    )
                },
                label = { Text("City (2.5 mi)") },
                colors = settingsThemeFilterChipColors(),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("corridor_preset_city")
            )
        }

        if (uiPolicy.showGranularCorridorSliders) {
            SliderSettingRow(
                title = "Heads-Up Alert Proximity",
                value = settings.alertThresholdMiles,
                valueRange = 0.5f..3.0f,
                valueFormatter = { String.format(Locale.US, "%.1f mi", it) },
                onValueCommitted = { viewModel.saveSettings(settings.copy(alertThresholdMiles = it)) },
                testTag = "slider_corridor_alert_proximity"
            )
            SliderSettingRow(
                title = "Route Corridor Half-Width",
                value = settings.corridorWidthMeters,
                valueRange = 25f..80f,
                valueFormatter = { "${it.roundToInt()} m" },
                onValueCommitted = { viewModel.saveSettings(settings.copy(corridorWidthMeters = it)) },
                testTag = "slider_corridor_half_width"
            )
            SliderSettingRow(
                title = "Forward Lookahead Horizon",
                value = settings.lookaheadMiles,
                valueRange = 2.0f..10.0f,
                valueFormatter = { String.format(Locale.US, "%.1f mi", it) },
                onValueCommitted = { viewModel.saveSettings(settings.copy(lookaheadMiles = it)) },
                testTag = "slider_corridor_lookahead"
            )
            SliderSettingRow(
                title = "SABRE Polling Interval",
                value = settings.sabrePollingIntervalSec.toFloat(),
                valueRange = 10f..60f,
                valueFormatter = { "${it.roundToInt()} s" },
                onValueCommitted = {
                    viewModel.saveSettings(settings.copy(sabrePollingIntervalSec = it.roundToInt()))
                },
                testTag = "slider_sabre_polling_interval"
            )

            if (uiPolicy.showTurnPreviewTimingCards && !uiPolicy.isStandardMode) {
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
                            onValueCommitted = {
                                viewModel.saveSettings(
                                    settings.copy(
                                        highwayPreGateLookaheadMiles = RadarHudSettings.fromHighwayPreGateSliderPosition(it)
                                    )
                                )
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
                                onValueCommitted = {
                                    viewModel.saveSettings(
                                        settings.copy(
                                            highwayCompoundTurnGapMiles = RadarHudSettings.fromHighwayCompoundGapSliderPosition(it)
                                        )
                                    )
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
                            onValueCommitted = {
                                viewModel.saveSettings(
                                    settings.copy(
                                        cityPreGateLookaheadMiles = RadarHudSettings.fromCityPreGateSliderPosition(it)
                                    )
                                )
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
                                onValueCommitted = {
                                    viewModel.saveSettings(
                                        settings.copy(
                                            cityCompoundTurnGapMiles = RadarHudSettings.fromCityCompoundGapSliderPosition(it)
                                        )
                                    )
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
    }
}

/**
 * 7-toggle Waze Alert Filters block mounted inside Accordion 3 (**Audio, Voice & Waze**),
 * available in BOTH Standard and Enthusiast driver modes and passenger-gated above 5 mph.
 */
@Composable
internal fun SettingsWazeAlertFiltersContent(
    viewModel: RadarHudViewModel,
    settings: RadarHudSettings,
    isMotionLocked: Boolean,
    onRequirePassengerConfirm: () -> Unit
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
 * 0.5-mi Traffic Lights & Stop Signs + Learned Intersections Manager mounted inside
 * Accordion 4 (**Map, Cameras & Navigation**), passenger-gated above 5 mph.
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
    val upcomingControls by viewModel.upcomingRoadControls.collectAsStateWithLifecycle()
    val confirmedCount = learnedControls.count { it.status == com.example.state.RoadControlStatus.CONFIRMED }
    val candidateCount = learnedControls.count { it.status == com.example.state.RoadControlStatus.CANDIDATE }
    val dismissedCount = learnedControls.count { it.status == com.example.state.RoadControlStatus.DISMISSED }

    val badgeLabel = when {
        settings.showRoadControlsEnabled && settings.roadControlLearningEnabled -> "Pins + Learn"
        settings.showRoadControlsEnabled -> "Pins On"
        settings.roadControlLearningEnabled -> "Learn On"
        else -> "Off"
    }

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
                containerColor = if (settings.showRoadControlsEnabled || settings.roadControlLearningEnabled) {
                    colors.accentContainer
                } else {
                    colors.cardElevated
                },
                contentColor = if (settings.showRoadControlsEnabled || settings.roadControlLearningEnabled) {
                    colors.onAccentContainer
                } else {
                    colors.textSecondary
                }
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
            subtitle = "Display low-clutter stop-sign and signal pins within 0.5 mi along your route or heading (${upcomingControls.size} active ahead)",
            checked = settings.showRoadControlsEnabled,
            onCheckedChange = { enabled ->
                guardPassengerEdit { viewModel.setShowRoadControlsEnabled(enabled) }
            },
            testTag = "toggle_show_road_controls"
        )

        ToggleSettingRow(
            icon = Icons.Default.Navigation,
            title = "Learn Personal Stop Signs & Traffic Lights",
            subtitle = "Automatically learn intersections from repeat full stops on your daily routes (promotes after 2+ stops across separate trips)",
            checked = settings.roadControlLearningEnabled,
            onCheckedChange = { enabled ->
                guardPassengerEdit { viewModel.setRoadControlLearningEnabled(enabled) }
            },
            testTag = "toggle_learn_road_controls"
        )

        Text(
            text = "Best-effort & provider-dependent: Combines regional OpenStreetMap intersection data with your locally learned stops. Visual map pins only — never overrides live road signs, signals, or radar/Waze alerts.",
            style = MaterialTheme.typography.bodySmall,
            color = colors.textSecondary,
            modifier = Modifier.testTag("road_controls_best_effort_note")
        )

        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val stackLearnedHeader = maxWidth < 300.dp
            val renderClearLearned: @Composable (Modifier) -> Unit = { clearMod ->
                HoldToResetSurface(
                    enabled = true,
                    onHoldComplete = {
                        guardPassengerEdit { viewModel.clearLearnedRoadControls() }
                    },
                    shape = RoundedCornerShape(10.dp),
                    containerColor = colors.cardElevated,
                    borderColor = colors.dangerAccent.copy(alpha = 0.6f),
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
                            tint = if (isHolding) colors.dangerAccent else colors.textSecondary,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = if (isHolding) "Hold 1.5s…" else "Hold to Clear All",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (isHolding) colors.dangerAccent else colors.textPrimary,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            if (stackLearnedHeader) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Text(
                            text = "Learned Intersections (${learnedControls.size})",
                            style = MaterialTheme.typography.titleSmall,
                            color = colors.accent,
                            modifier = Modifier.testTag("learned_intersections_header")
                        )
                        Text(
                            text = "$confirmedCount confirmed • $candidateCount candidates • $dismissedCount dismissed (25m OSM mute)",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.textSecondary
                        )
                    }
                    if (learnedControls.isNotEmpty()) {
                        renderClearLearned(Modifier.fillMaxWidth())
                    }
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                        Text(
                            text = "Learned Intersections (${learnedControls.size})",
                            style = MaterialTheme.typography.titleSmall,
                            color = colors.accent,
                            modifier = Modifier.testTag("learned_intersections_header")
                        )
                        Text(
                            text = "$confirmedCount confirmed • $candidateCount candidates • $dismissedCount dismissed (25m OSM mute)",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.textSecondary
                        )
                    }
                    if (learnedControls.isNotEmpty()) {
                        renderClearLearned(Modifier)
                    }
                }
            }
        }

        if (learnedControls.isEmpty()) {
            Text(
                text = "No learned intersections saved yet. Enable learning above to build your personal stop-sign and traffic-light map.",
                style = MaterialTheme.typography.bodySmall,
                color = colors.textSecondary,
                modifier = Modifier.testTag("learned_intersections_empty_state")
            )
        } else {
            Column(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("learned_intersections_list")
            ) {
                learnedControls.take(25).forEach { node ->
                    Card(
                        colors = CardDefaults.cardColors(containerColor = colors.cardElevated),
                        border = BorderStroke(1.dp, colors.outline),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("learned_road_control_item_${node.id}")
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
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
                                        text = node.roadName?.takeIf { it.isNotBlank() }
                                            ?: String.format(Locale.US, "%.4f, %.4f", node.latitude, node.longitude),
                                        style = MaterialTheme.typography.titleSmall,
                                        color = colors.textPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = "${node.controlType.label} • ${node.stopCount} stops / ${node.passThroughCount} passes • ${node.distinctTripCount} trips",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = colors.textSecondary
                                    )
                                }
                                SolidStatusBadge(
                                    text = node.status.label.uppercase(Locale.US),
                                    containerColor = when (node.status) {
                                        com.example.state.RoadControlStatus.CONFIRMED -> colors.successBg
                                        com.example.state.RoadControlStatus.CANDIDATE -> colors.accentContainer
                                        com.example.state.RoadControlStatus.DISMISSED -> colors.card
                                    },
                                    contentColor = when (node.status) {
                                        com.example.state.RoadControlStatus.CONFIRMED -> colors.onSuccess
                                        com.example.state.RoadControlStatus.CANDIDATE -> colors.onAccentContainer
                                        com.example.state.RoadControlStatus.DISMISSED -> colors.textMuted
                                    }
                                )
                            }

                            FlowWrapRow(
                                horizontalSpacing = 6.dp,
                                verticalSpacing = 6.dp
                            ) {
                                if (node.status != com.example.state.RoadControlStatus.CONFIRMED) {
                                    OutlinedButton(
                                        onClick = {
                                            guardPassengerEdit { viewModel.confirmRoadControl(node.id) }
                                        },
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                        border = BorderStroke(1.dp, colors.accent),
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .testTag("road_control_confirm_${node.id}")
                                    ) {
                                        Text(
                                            text = "Confirm",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = colors.accent
                                        )
                                    }
                                }
                                if (node.status != com.example.state.RoadControlStatus.DISMISSED) {
                                    OutlinedButton(
                                        onClick = {
                                            guardPassengerEdit { viewModel.dismissRoadControl(node.id) }
                                        },
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                        border = BorderStroke(1.dp, colors.outline),
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .testTag("road_control_dismiss_${node.id}")
                                    ) {
                                        Text(
                                            text = "Dismiss (25m Mute)",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = colors.textSecondary
                                        )
                                    }
                                }
                                OutlinedButton(
                                    onClick = {
                                        guardPassengerEdit { viewModel.toggleRoadControlType(node.id) }
                                    },
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                    border = BorderStroke(1.dp, colors.outline),
                                    modifier = Modifier
                                        .heightIn(min = 48.dp)
                                        .testTag("road_control_switch_type_${node.id}")
                                ) {
                                    val nextLabel = if (node.controlType == com.example.state.RoadControlType.STOP_SIGN) {
                                        "Switch to Light"
                                    } else {
                                        "Switch to Stop"
                                    }
                                    Text(
                                        text = nextLabel,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = colors.textPrimary
                                    )
                                }
                                OutlinedButton(
                                    onClick = {
                                        guardPassengerEdit { viewModel.deleteRoadControl(node.id) }
                                    },
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                    border = BorderStroke(1.dp, colors.dangerAccent.copy(alpha = 0.5f)),
                                    modifier = Modifier
                                        .heightIn(min = 48.dp)
                                        .testTag("road_control_delete_${node.id}")
                                ) {
                                    Text(
                                        text = "Delete",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = colors.dangerAccent
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
