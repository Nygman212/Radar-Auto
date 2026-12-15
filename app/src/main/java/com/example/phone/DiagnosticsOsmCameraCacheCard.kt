package com.example.phone

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.service.ApiKeyVault
import com.example.service.OsmCameraSyncLogStats
import com.example.service.OsmCameraSyncLogger
import com.example.service.OverpassCameraClient
import com.example.service.TrafficCameraRepository
import com.example.state.RadarHudSettings
import com.example.state.TrafficCameraDbStatus
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.MonoFontFamily
import com.example.ui.theme.RadarAmber
import com.example.ui.theme.RadarTheme
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val DIAGNOSTICS_CAMERA_RADIUS_OPTIONS_MI = RadarHudSettings.ALLOWED_CAMERA_DOWNLOAD_RADII_MI

/**
 * Consolidated `OSM Traffic Camera Cache` diagnostic card rendered inside [DiagnosticsScreen].
 *
 * Hosts the relocated regional OSM/Overpass camera cache controls (download radius selector,
 * weekly Wi-Fi auto-refresh toggle, manual "Sync Now" action, and 1.5s hold-to-clear cache)
 * alongside optional persisted Overpass Endpoint URL override and Keystore-encrypted Bearer API
 * key inputs.
 */
@Composable
fun DiagnosticsOsmCameraCacheCard(
    trafficCameraDbStatus: TrafficCameraDbStatus,
    cachedCameraCount: Int,
    cameraDownloadRadiusMi: Int,
    cameraWeeklyWifiAutoRefreshEnabled: Boolean,
    overpassEndpointUrl: String,
    hasOverpassApiKey: Boolean,
    overpassApiKeyMasked: String,
    statusBadgeText: String,
    statusIsOk: Boolean,
    onSelectRadiusMi: (Int) -> Unit,
    onToggleWeeklyWifi: (Boolean) -> Unit,
    onSyncNow: () -> Unit,
    onClearCache: () -> Unit,
    onSaveOverpassEndpointUrl: (String) -> Result<String>,
    onResetOverpassEndpointUrl: () -> Unit,
    onSaveOverpassApiKey: (String) -> Boolean,
    onClearOverpassApiKey: () -> Boolean,
    modifier: Modifier = Modifier,
    osmSyncLogStats: OsmCameraSyncLogStats = OsmCameraSyncLogger.stats.value,
    osmSyncLogFeedback: String? = null,
    osmSyncLogFeedbackIsError: Boolean = false,
    onExportSyncLog: () -> Unit = {},
    onDeleteSyncLog: () -> Unit = {},
    expanded: Boolean = true,
    onToggleExpanded: () -> Unit = {},
    onOpenMapCamerasSettings: (() -> Unit)? = null
) {
    val colors = RadarTheme.colors

    val totalCount = if (cachedCameraCount > 0) cachedCameraCount else trafficCameraDbStatus.totalCameraCount
    val speedCount = trafficCameraDbStatus.speedCameraCount
    val redLightCount = trafficCameraDbStatus.redLightCameraCount
    val combinedCount = trafficCameraDbStatus.combinedCameraCount
    val selectedRadiusMi = RadarHudSettings.normalizeCameraDownloadRadiusMi(cameraDownloadRadiusMi)

    val nowMs = remember(trafficCameraDbStatus.lastUpdatedMs, trafficCameraDbStatus.isRefreshing) {
        System.currentTimeMillis()
    }
    val lastUpdatedLabel = remember(trafficCameraDbStatus.lastUpdatedMs, nowMs) {
        formatDiagnosticsCameraLastUpdated(trafficCameraDbStatus.lastUpdatedMs, nowMs)
    }
    val nextAutoRefreshLabel = remember(
        trafficCameraDbStatus.lastUpdatedMs,
        cameraWeeklyWifiAutoRefreshEnabled,
        nowMs
    ) {
        formatDiagnosticsCameraNextRefresh(
            lastUpdatedMs = trafficCameraDbStatus.lastUpdatedMs,
            weeklyWifiEnabled = cameraWeeklyWifiAutoRefreshEnabled,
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
    val headerSummaryOneLine = remember(
        trafficCameraDbStatus.isRefreshing,
        trafficCameraDbStatus.lastRefreshWasError,
        lastUpdatedLabel,
        speedCount,
        redLightCount,
        combinedCount
    ) {
        val syncLabel = when {
            trafficCameraDbStatus.isRefreshing -> "Syncing…"
            trafficCameraDbStatus.lastRefreshWasError -> "Sync err • $lastUpdatedLabel"
            else -> "Last synced: $lastUpdatedLabel"
        }
        val countsShort = buildString {
            append("$speedCount SC / $redLightCount RLC")
            if (combinedCount > 0) {
                append(" / $combinedCount Dual")
            }
        }
        "$syncLabel • $countsShort"
    }

    val normalizedCustomEndpoint = remember(overpassEndpointUrl) {
        OverpassCameraClient.normalizeCustomEndpointUrl(overpassEndpointUrl)
    }
    val activeEndpointSummary = remember(normalizedCustomEndpoint) {
        val customHost = OverpassCameraClient.extractEndpointHost(normalizedCustomEndpoint)
        if (customHost != null) {
            "Custom ($customHost)"
        } else {
            val defaultHost = OverpassCameraClient.extractEndpointHost(
                OverpassCameraClient.PRIMARY_OVERPASS_URL
            ) ?: "overpass-api.de"
            "Default ($defaultHost + fallbacks)"
        }
    }

    var endpointDraft by rememberSaveable { mutableStateOf(overpassEndpointUrl) }
    var endpointFeedback by remember { mutableStateOf<String?>(null) }
    var endpointFeedbackIsError by remember { mutableStateOf(false) }

    LaunchedEffect(overpassEndpointUrl) {
        endpointDraft = overpassEndpointUrl
    }

    var apiKeyDraft by remember { mutableStateOf("") }
    var showApiKeyPlaintext by remember { mutableStateOf(false) }
    var apiKeyFeedback by remember { mutableStateOf<String?>(null) }
    var apiKeyFeedbackIsError by remember { mutableStateOf(false) }

    DiagnosticsAccordionCard(
        title = stringResource(R.string.diagnostics_osm_camera_cache_title),
        summaryOneLine = headerSummaryOneLine,
        expanded = expanded,
        onToggle = onToggleExpanded,
        testTag = "diagnostics_osm_camera_cache_card",
        icon = Icons.Default.CameraAlt,
        severity = null,
        statusBadgeText = null,
        trailingHeaderContent = onOpenMapCamerasSettings?.let { openSettings ->
            {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .clickable(
                            role = Role.Button,
                            onClickLabel = "Open Map, Cameras and Navigation Settings",
                            onClick = openSettings
                        )
                        .testTag("diagnostics_osm_settings_chip")
                ) {
                    Surface(
                        color = colors.accentContainer,
                        border = BorderStroke(1.dp, colors.accent.copy(alpha = 0.55f)),
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Text(
                            text = "Settings ↗",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.onAccentContainer,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp)
                        )
                    }
                }
            }
        },
        modifier = modifier
    ) {
        // Cached Counts, Endpoint & Sync Summary Panel
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = colors.cardElevated,
            border = BorderStroke(1.dp, colors.outline.copy(alpha = 0.7f)),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("diagnostics_osm_status_summary_box")
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = countsSummaryText,
                        fontFamily = MonoFontFamily,
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontWeight = FontWeight.SemiBold,
                            fontFeatureSettings = "tnum"
                        ),
                        color = colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 8.dp)
                            .testTag("diagnostics_osm_counts_value")
                    )
                    DiagnosticsStatusChip(
                        text = statusBadgeText,
                        isOk = statusIsOk,
                        modifier = Modifier.testTag("diagnostics_osm_camera_status_chip")
                    )
                }
                    DiagnosticsOsmStatusRow(
                        label = "Last Updated",
                        value = lastUpdatedLabel,
                        valueColor = if (trafficCameraDbStatus.lastUpdatedMs > 0L) colors.textPrimary else colors.textMuted,
                        valueTestTag = "diagnostics_osm_last_updated_value"
                    )
                    trafficCameraDbStatus.lastMirrorLabel?.takeIf { it.isNotBlank() }?.let { mirrorLabel ->
                        val isFallback = OverpassCameraClient.isFallbackLabel(mirrorLabel)
                        DiagnosticsOsmStatusRow(
                            label = "Last Server",
                            value = "$mirrorLabel server",
                            valueColor = if (isFallback) colors.warningAccent else colors.textPrimary,
                            valueTestTag = "diagnostics_osm_last_mirror_value"
                        )
                    }
                    DiagnosticsOsmStatusRow(
                        label = "Next Auto-Refresh",
                        value = nextAutoRefreshLabel,
                        valueColor = if (cameraWeeklyWifiAutoRefreshEnabled) colors.accent else colors.textMuted,
                        valueTestTag = "diagnostics_osm_next_refresh_value"
                    )
                    DiagnosticsOsmStatusRow(
                        label = "Active Endpoint",
                        value = activeEndpointSummary,
                        valueColor = if (normalizedCustomEndpoint != null) colors.warningAccent else colors.textPrimary,
                        valueTestTag = "diagnostics_osm_active_endpoint_value"
                    )
                    DiagnosticsOsmStatusRow(
                        label = "API Key",
                        value = if (hasOverpassApiKey) "[SET] ($overpassApiKeyMasked)" else "[NONE]",
                        valueColor = if (hasOverpassApiKey) colors.successAccent else colors.textMuted,
                        valueTestTag = "diagnostics_osm_api_key_status_value"
                    )
                }
            }

            // Relocated Download Radius Selector: 10 mi | 15 mi | 25 mi
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = stringResource(R.string.diagnostics_osm_download_radius_label),
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.textSecondary
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("diagnostics_osm_radius_chips_row"),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    DIAGNOSTICS_CAMERA_RADIUS_OPTIONS_MI.forEach { radiusMi ->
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
                                    onClick = { onSelectRadiusMi(radiusMi) }
                                )
                                .testTag("diagnostics_osm_radius_chip_$radiusMi")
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

            // Relocated Weekly Wi-Fi Auto-Refresh Toggle
            ToggleSettingRow(
                icon = Icons.Default.Wifi,
                title = stringResource(R.string.diagnostics_osm_weekly_wifi_title),
                subtitle = stringResource(R.string.diagnostics_osm_weekly_wifi_subtitle),
                checked = cameraWeeklyWifiAutoRefreshEnabled,
                onCheckedChange = onToggleWeeklyWifi,
                testTag = "diagnostics_osm_weekly_wifi_toggle"
            )

            // Relocated Manual "Sync Now" Button + Subtle Hold-to-Clear
            BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                val stackActionsVertically = maxWidth < 320.dp
                val renderSyncButton: @Composable (Modifier) -> Unit = { buttonModifier ->
                    FilledTonalButton(
                        onClick = onSyncNow,
                        enabled = !trafficCameraDbStatus.isRefreshing,
                        colors = settingsThemePrimaryButtonColors(),
                        shape = RoundedCornerShape(12.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                        modifier = buttonModifier
                            .heightIn(min = 48.dp)
                            .testTag("diagnostics_osm_sync_now_button")
                    ) {
                        if (trafficCameraDbStatus.isRefreshing) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = contrastSafeOnAccent(colors.accent)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = stringResource(R.string.diagnostics_osm_syncing_button),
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
                                text = stringResource(R.string.diagnostics_osm_sync_now_button),
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                val renderClearButton: @Composable (Modifier, String) -> Unit = { clearModifier, idleLabel ->
                    HoldToResetSurface(
                        enabled = !trafficCameraDbStatus.isRefreshing,
                        onHoldComplete = onClearCache,
                        shape = RoundedCornerShape(12.dp),
                        containerColor = colors.card,
                        borderColor = colors.dangerAccent.copy(alpha = 0.55f),
                        modifier = clearModifier,
                        testTag = "diagnostics_osm_clear_cache_button"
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
                        renderSyncButton(Modifier.fillMaxWidth())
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
                        renderSyncButton(Modifier.weight(1f))
                        if (totalCount > 0) {
                            renderClearButton(Modifier.width(96.dp), "Clear")
                        }
                    }
                }
            }

            // Inline live progress / success / error feedback
            trafficCameraDbStatus.lastRefreshMessage?.takeIf { it.isNotBlank() }?.let { feedback ->
                val feedbackColor = when {
                    trafficCameraDbStatus.isRefreshing -> colors.accent
                    trafficCameraDbStatus.lastRefreshWasError -> colors.dangerAccent
                    else -> colors.successAccent
                }
                Text(
                    text = ApiKeyVault.redactSecrets(feedback),
                    style = MaterialTheme.typography.labelSmall,
                    color = feedbackColor,
                    modifier = Modifier.testTag("diagnostics_osm_refresh_feedback")
                )
            }

            // Concise per-attempt failure summary on error (e.g., Primary: HTTP 504, Fallback 1: Timeout, Fallback 2: HTTP 429)
            val failureSummary = trafficCameraDbStatus.lastFailureSummary?.trim()?.takeIf { it.isNotBlank() }
            if (!trafficCameraDbStatus.isRefreshing && trafficCameraDbStatus.lastRefreshWasError && failureSummary != null) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = colors.warningBg.copy(alpha = 0.55f),
                    border = BorderStroke(1.dp, colors.dangerAccent.copy(alpha = 0.45f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("diagnostics_osm_failure_summary_box")
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.diagnostics_osm_failure_summary_label),
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.dangerAccent
                        )
                        Text(
                            text = ApiKeyVault.redactSecrets(failureSummary),
                            fontFamily = MonoFontFamily,
                            fontSize = 11.sp,
                            lineHeight = 15.sp,
                            color = colors.textPrimary,
                            modifier = Modifier.testTag("diagnostics_osm_failure_summary")
                        )
                    }
                }
            }

            HorizontalDivider(thickness = 1.dp, color = colors.divider.copy(alpha = 0.6f))

            // Disk-backed OSM Sync Activity Log status + Export / Delete actions
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Description,
                            contentDescription = null,
                            tint = colors.accent,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = stringResource(R.string.diagnostics_osm_sync_log_label),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Text(
                        text = osmSyncLogStats.formatCompactStatus(),
                        fontFamily = MonoFontFamily,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFeatureSettings = "tnum"
                        ),
                        color = if (osmSyncLogStats.entryCount > 0) colors.accent else colors.textMuted,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("diagnostics_osm_sync_log_stats")
                    )
                }

                BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                    val stackLogActions = maxWidth < 300.dp
                    val hasLogData = osmSyncLogStats.entryCount > 0 || osmSyncLogStats.sizeBytes > 0L
                    val renderExportLogButton: @Composable (Modifier) -> Unit = { btnMod ->
                        FilledTonalButton(
                            onClick = onExportSyncLog,
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                            modifier = btnMod
                                .heightIn(min = 48.dp)
                                .testTag("diagnostics_osm_export_log_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Share,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = stringResource(R.string.diagnostics_osm_export_log_button),
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.labelMedium
                            )
                        }
                    }
                    val renderDeleteLogButton: @Composable (Modifier) -> Unit = { btnMod ->
                        OutlinedButton(
                            onClick = onDeleteSyncLog,
                            enabled = hasLogData,
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                            modifier = btnMod
                                .heightIn(min = 48.dp)
                                .testTag("diagnostics_osm_delete_log_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.DeleteOutline,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = stringResource(R.string.diagnostics_osm_delete_log_button),
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.labelMedium
                            )
                        }
                    }

                    if (stackLogActions) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            renderExportLogButton(Modifier.fillMaxWidth())
                            renderDeleteLogButton(Modifier.fillMaxWidth())
                        }
                    } else {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            renderExportLogButton(Modifier.weight(1f))
                            renderDeleteLogButton(Modifier.weight(1f))
                        }
                    }
                }

                osmSyncLogFeedback?.takeIf { it.isNotBlank() }?.let { logFeedback ->
                    Text(
                        text = ApiKeyVault.redactSecrets(logFeedback),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (osmSyncLogFeedbackIsError) colors.dangerAccent else colors.successAccent,
                        modifier = Modifier.testTag("diagnostics_osm_sync_log_feedback")
                    )
                }
            }

            HorizontalDivider(thickness = 1.dp, color = colors.divider.copy(alpha = 0.6f))

            // Persisted Override 1: Overpass Endpoint URL
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Link,
                        contentDescription = null,
                        tint = colors.accent,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = stringResource(R.string.diagnostics_overpass_url_label),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.textPrimary
                    )
                }
                OutlinedTextField(
                    value = endpointDraft,
                    onValueChange = { next ->
                        endpointDraft = next
                        endpointFeedback = null
                        endpointFeedbackIsError = false
                    },
                    placeholder = {
                        Text(
                            text = OverpassCameraClient.PRIMARY_OVERPASS_URL,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            fontSize = 12.sp
                        )
                    },
                    singleLine = true,
                    isError = endpointFeedbackIsError,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Uri,
                        imeAction = ImeAction.Done
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("diagnostics_overpass_url_input")
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    FilledTonalButton(
                        onClick = {
                            val result = onSaveOverpassEndpointUrl(endpointDraft)
                            result.fold(
                                onSuccess = { saved ->
                                    endpointDraft = saved
                                    endpointFeedbackIsError = false
                                    endpointFeedback = if (saved.isBlank()) {
                                        "Using default Primary + Fallback Overpass mirrors."
                                    } else {
                                        val host = OverpassCameraClient.extractEndpointHost(saved) ?: saved
                                        "Custom endpoint saved ($host)."
                                    }
                                },
                                onFailure = { err ->
                                    endpointFeedbackIsError = true
                                    endpointFeedback = err.localizedMessage
                                        ?: "Enter a valid http:// or https:// URL."
                                }
                            )
                        },
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("diagnostics_overpass_url_save_button")
                    ) {
                        Text(
                            text = stringResource(R.string.diagnostics_overpass_url_save_button),
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    OutlinedButton(
                        onClick = {
                            endpointDraft = ""
                            endpointFeedbackIsError = false
                            endpointFeedback = "Reset to default Primary + Fallback mirrors."
                            onResetOverpassEndpointUrl()
                        },
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("diagnostics_overpass_url_reset_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.RestartAlt,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = stringResource(R.string.diagnostics_overpass_url_reset_button),
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                Text(
                    text = endpointFeedback ?: stringResource(R.string.diagnostics_overpass_url_helper),
                    style = MaterialTheme.typography.bodySmall,
                    color = when {
                        endpointFeedbackIsError -> colors.dangerAccent
                        endpointFeedback != null -> colors.successAccent
                        else -> colors.textSecondary
                    },
                    modifier = Modifier.testTag("diagnostics_overpass_url_feedback")
                )
            }

            HorizontalDivider(thickness = 1.dp, color = colors.divider.copy(alpha = 0.6f))

            // Persisted Override 2: Optional API Key (Keystore-encrypted Bearer auth)
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Key,
                            contentDescription = null,
                            tint = colors.accent,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = stringResource(R.string.diagnostics_overpass_api_key_label),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    DiagnosticsStatusChip(
                        text = if (hasOverpassApiKey) "[SET]" else "[NONE]",
                        isOk = hasOverpassApiKey,
                        modifier = Modifier.testTag("diagnostics_overpass_api_key_badge")
                    )
                }
                OutlinedTextField(
                    value = apiKeyDraft,
                    onValueChange = { next ->
                        apiKeyDraft = next
                        apiKeyFeedback = null
                        apiKeyFeedbackIsError = false
                    },
                    placeholder = {
                        Text(
                            text = if (hasOverpassApiKey) {
                                "Saved ($overpassApiKeyMasked) — enter new key to replace"
                            } else {
                                stringResource(R.string.diagnostics_overpass_api_key_placeholder)
                            },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            fontSize = 12.sp
                        )
                    },
                    singleLine = true,
                    visualTransformation = if (showApiKeyPlaintext) {
                        VisualTransformation.None
                    } else {
                        PasswordVisualTransformation()
                    },
                    trailingIcon = {
                        IconButton(
                            onClick = { showApiKeyPlaintext = !showApiKeyPlaintext },
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("diagnostics_overpass_api_key_visibility_toggle")
                        ) {
                            Icon(
                                imageVector = if (showApiKeyPlaintext) {
                                    Icons.Default.VisibilityOff
                                } else {
                                    Icons.Default.Visibility
                                },
                                contentDescription = if (showApiKeyPlaintext) {
                                    "Hide Overpass API key"
                                } else {
                                    "Show Overpass API key"
                                }
                            )
                        }
                    },
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Password,
                        autoCorrectEnabled = false,
                        imeAction = ImeAction.Done
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("diagnostics_overpass_api_key_input")
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    FilledTonalButton(
                        onClick = {
                            val sanitized = ApiKeyVault.sanitizeApiKey(apiKeyDraft)
                            if (sanitized == null) {
                                apiKeyFeedbackIsError = true
                                apiKeyFeedback = "Enter a valid non-placeholder API key (or tap Clear Key)."
                            } else {
                                val saved = onSaveOverpassApiKey(sanitized)
                                apiKeyDraft = ""
                                showApiKeyPlaintext = false
                                apiKeyFeedbackIsError = !saved
                                apiKeyFeedback = if (saved) {
                                    "API key saved encrypted via Android Keystore."
                                } else {
                                    "Unable to persist encrypted API key."
                                }
                            }
                        },
                        enabled = apiKeyDraft.isNotBlank(),
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("diagnostics_overpass_api_key_save_button")
                    ) {
                        Text(
                            text = stringResource(R.string.diagnostics_overpass_api_key_save_button),
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    OutlinedButton(
                        onClick = {
                            onClearOverpassApiKey()
                            apiKeyDraft = ""
                            showApiKeyPlaintext = false
                            apiKeyFeedbackIsError = false
                            apiKeyFeedback = "API key cleared — auth headers omitted."
                        },
                        enabled = hasOverpassApiKey,
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("diagnostics_overpass_api_key_clear_button")
                    ) {
                        Text(
                            text = stringResource(R.string.diagnostics_overpass_api_key_clear_button),
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                Text(
                    text = apiKeyFeedback ?: stringResource(R.string.diagnostics_overpass_api_key_helper),
                    style = MaterialTheme.typography.bodySmall,
                    color = when {
                        apiKeyFeedbackIsError -> colors.dangerAccent
                        apiKeyFeedback != null -> colors.successAccent
                        else -> colors.textSecondary
                    },
                    modifier = Modifier.testTag("diagnostics_overpass_api_key_feedback")
                )
            }

            // 1-line WzSabre merge note
            Text(
                text = stringResource(R.string.diagnostics_osm_wzsabre_merge_note),
                style = MaterialTheme.typography.bodySmall,
                color = colors.textMuted,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.testTag("diagnostics_osm_wzsabre_merge_note")
            )
    }
}

@Composable
private fun DiagnosticsOsmStatusRow(
    label: String,
    value: String,
    valueColor: androidx.compose.ui.graphics.Color,
    valueTestTag: String
) {
    val colors = RadarTheme.colors
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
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
            text = value,
            fontFamily = MonoFontFamily,
            style = MaterialTheme.typography.labelSmall,
            color = valueColor,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.testTag(valueTestTag)
        )
    }
}

private fun formatDiagnosticsCameraLastUpdated(lastUpdatedMs: Long, nowMs: Long): String {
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

private fun formatDiagnosticsCameraNextRefresh(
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
