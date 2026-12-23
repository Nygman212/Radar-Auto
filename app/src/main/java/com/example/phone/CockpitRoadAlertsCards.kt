package com.example.phone

import androidx.compose.animation.animateColor
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Navigation
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.ReportProblem
import androidx.compose.material.icons.filled.Route
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.ThumbDown
import androidx.compose.material.icons.filled.ThumbUp
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.auto.DrivingSessionPanelView
import com.example.auto.RouteShieldDrawableFactory
import com.example.service.UniversalRoadFormatter
import com.example.state.ActiveThreatCategory
import com.example.state.ActiveThreatUiState
import com.example.state.ActiveTripTelemetry
import com.example.state.CrowdVoteType
import com.example.state.FilterMode
import com.example.state.HeatMapCluster
import com.example.state.MapViewTheme
import com.example.state.RadarAppState
import com.example.state.RadarDirection
import com.example.state.RoadAlert
import com.example.state.SabreAlertType
import com.example.state.ThreatDistanceFormatter
import com.example.state.ThreatSummaryStatus
import com.example.state.TripSummary
import com.example.state.UnidenConnectionState
import com.example.ui.theme.MonoFontFamily
import com.example.ui.theme.RadarTheme
import java.util.Locale

@Composable
internal fun RouteAndTripCombinedCard(
    destinationName: String?,
    instruction: String?,
    roadName: String?,
    distanceMeters: Int?,
    trip: ActiveTripTelemetry,
    latestSavedTrip: TripSummary?,
    onOpenRoute: () -> Unit,
    onStopGuidance: () -> Unit,
    onSaveTrip: () -> Unit,
    detectorShortName: String = "Radar"
) {
    val tc = RadarTheme.colors
    val activeVehicleProfile by RadarAppState.activeVehicleProfile.collectAsStateWithLifecycle()
    val carHardwareIsElectric by RadarAppState.carHardwareIsElectric.collectAsStateWithLifecycle()
    val settings by RadarAppState.settings.collectAsStateWithLifecycle()
    val isActiveVehicleEv = activeVehicleProfile.isResolvedElectricVehicle(carHardwareIsElectric)
    val isSatelliteHalo = settings.mapViewTheme == MapViewTheme.SATELLITE
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        border = BorderStroke(tc.cardBorderWidth, MaterialTheme.colorScheme.outline),
        shape = RoundedCornerShape(18.dp),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("cockpit_route_trip_card")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Dedicated non-truncated section title + action button
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = tc.accentContainer,
                        modifier = Modifier.size(30.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Default.Route,
                                contentDescription = null,
                                tint = tc.onAccentContainer,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                    Text(
                        text = stringResource(R.string.cockpit_route_trip_title),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = tc.headerText,
                        maxLines = 2
                    )
                }
                Spacer(modifier = Modifier.width(6.dp))
                if (destinationName != null) {
                    OutlinedButton(
                        onClick = onStopGuidance,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("stop_guidance_button")
                    ) {
                        Text("Stop", maxLines = 1, softWrap = false)
                    }
                } else {
                    FilledTonalButton(
                        onClick = onOpenRoute,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("open_route_button")
                    ) {
                        Text("Route", maxLines = 1, softWrap = false)
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    imageVector = if (destinationName != null) Icons.Default.Navigation else Icons.Default.DirectionsCar,
                    contentDescription = null,
                    tint = tc.accent,
                    modifier = Modifier.size(20.dp)
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = destinationName ?: "Cruise Mode Active",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = tc.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    val subtitle = when {
                        instruction != null && distanceMeters != null ->
                            "${formatMetersShort(distanceMeters)} • $instruction"
                        destinationName != null -> "Calculating turn-by-turn route..."
                        else -> "Monitoring ahead cone without active destination"
                    }
                    val cleanRoadName = roadName?.trim().orEmpty()
                    val formattedRoad = remember(cleanRoadName) {
                        UniversalRoadFormatter.formatRoad(
                            raw = cleanRoadName,
                            supportsRouteShields = true,
                            preserveHouseNumber = false
                        )
                    }
                    val (roadAnnotated, roadInlineContent) = remember(formattedRoad, isSatelliteHalo) {
                        RouteShieldDrawableFactory.buildComposeInlineText(
                            display = formattedRoad,
                            isSatelliteHalo = isSatelliteHalo,
                            badgeSizeSp = 12.sp
                        )
                    }
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = tc.textSecondary,
                        maxLines = if (formattedRoad.plainText.isNotEmpty()) 1 else 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (formattedRoad.plainText.isNotEmpty()) {
                        Text(
                            text = roadAnnotated,
                            inlineContent = roadInlineContent,
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Medium,
                            color = tc.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.testTag("cockpit_route_trip_road_name")
                        )
                    }
                }
            }

            HorizontalDivider(thickness = 1.dp, color = tc.divider)

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("trip_summary_metrics_row"),
                verticalAlignment = Alignment.CenterVertically
            ) {
                TripStatColumn(
                    label = "DISTANCE",
                    value = String.format(Locale.US, "%.1f mi", trip.distanceMiles),
                    modifier = Modifier.weight(1f)
                )
                VerticalDivider(
                    modifier = Modifier.height(38.dp),
                    thickness = 1.dp,
                    color = tc.divider
                )
                TripStatColumn(
                    label = "AVG SPD",
                    value = "${trip.averageSpeedMph.toInt()} mph",
                    modifier = Modifier.weight(1f)
                )
                VerticalDivider(
                    modifier = Modifier.height(38.dp),
                    thickness = 1.dp,
                    color = tc.divider
                )
                TripStatColumn(
                    label = "ALERTS",
                    value = "${trip.totalAlerts}",
                    subValue = "${trip.radarAlertsCount} $detectorShortName",
                    modifier = Modifier.weight(1f)
                )
            }

            SessionBandCounterPillsRow(trip = trip)

            if (trip.isActive || latestSavedTrip != null) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("trip_summary_footer_row"),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (latestSavedTrip != null) {
                        val evUsedSuffix = latestSavedTrip.evBatteryUsedPercent
                            ?.takeIf { isActiveVehicleEv && it >= 0 }
                            ?.let { " • ⚡ $it% used" }
                            .orEmpty()
                        Text(
                            text = String.format(
                                Locale.US,
                                "Last saved: %.1f mi • Avg %d mph • %d alerts%s",
                                latestSavedTrip.distanceMiles,
                                latestSavedTrip.averageSpeedMph.toInt(),
                                latestSavedTrip.totalAlerts,
                                evUsedSuffix
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            color = tc.textMuted,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                    } else {
                        Spacer(modifier = Modifier.weight(1f))
                    }
                    if (trip.isActive) {
                        OutlinedButton(
                            onClick = onSaveTrip,
                            shape = RoundedCornerShape(50),
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                            modifier = Modifier
                                .widthIn(min = 84.dp)
                                .heightIn(min = 48.dp)
                                .testTag("save_trip_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Save,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "Save",
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TripStatColumn(
    label: String,
    value: String,
    subValue: String? = null,
    modifier: Modifier = Modifier
) {
    val tc = RadarTheme.colors
    Column(
        modifier = modifier.padding(horizontal = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            fontSize = 10.sp,
            color = tc.textMuted,
            maxLines = 1,
            softWrap = false
        )
        Text(
            text = value,
            fontFamily = MonoFontFamily,
            fontWeight = FontWeight.Bold,
            style = MaterialTheme.typography.titleSmall,
            fontSize = 13.sp,
            color = tc.accent,
            maxLines = 1,
            softWrap = false
        )
        if (!subValue.isNullOrBlank()) {
            Text(
                text = subValue,
                fontFamily = MonoFontFamily,
                style = MaterialTheme.typography.labelSmall,
                fontSize = 10.sp,
                color = tc.textSecondary,
                maxLines = 1,
                softWrap = false
            )
        }
    }
}

@Composable
internal fun SessionBandCounterPillsRow(
    trip: ActiveTripTelemetry,
    modifier: Modifier = Modifier
) {
    val filteredAlerts by RadarAppState.filteredSabreAlerts.collectAsStateWithLifecycle()
    val wazeCount = maxOf(trip.hazardAlertsCount, trip.speedTrapsCount)
    val isWazeAlertLive = filteredAlerts.isNotEmpty()
    Row(
        modifier = modifier
            .fillMaxWidth()
            .testTag("session_band_counter_pills_row"),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        SessionBandCounterPill(
            label = DrivingSessionPanelView.formatSessionBandPillText("Ka", trip.kaBandCount),
            isActive = trip.kaBandCount > 0,
            activeFillColor = Color(0xFFDC2626),
            activeStrokeColor = Color(0xFFFCA5A5),
            testTag = "session_pill_ka",
            modifier = Modifier.weight(1f)
        )
        SessionBandCounterPill(
            label = DrivingSessionPanelView.formatSessionBandPillText("K", trip.kBandCount),
            isActive = trip.kBandCount > 0,
            activeFillColor = Color(0xFFD97706),
            activeStrokeColor = Color(0xFFFCD34D),
            testTag = "session_pill_k",
            modifier = Modifier.weight(1f)
        )
        SessionBandCounterPill(
            label = DrivingSessionPanelView.formatSessionBandPillText("L", trip.laserBandCount),
            isActive = trip.laserBandCount > 0,
            activeFillColor = Color(0xFF9333EA),
            activeStrokeColor = Color(0xFFD8B4FE),
            testTag = "session_pill_lsr",
            modifier = Modifier.weight(1f)
        )
        SessionBandCounterPill(
            label = DrivingSessionPanelView.formatSessionBandPillText("X", trip.xBandCount),
            isActive = trip.xBandCount > 0,
            activeFillColor = Color(0xFF059669),
            activeStrokeColor = Color(0xFF6EE7B7),
            testTag = "session_pill_x",
            modifier = Modifier.weight(1f)
        )
        SessionBandCounterPill(
            label = DrivingSessionPanelView.formatSessionBandPillText("M", trip.mrcdPopCount),
            isActive = trip.mrcdPopCount > 0,
            activeFillColor = Color(0xFFB45309),
            activeStrokeColor = Color(0xFFFDE68A),
            testTag = "session_pill_mrcd",
            modifier = Modifier.weight(1f)
        )
        SessionBandCounterPill(
            label = DrivingSessionPanelView.formatSessionBandPillText("W", wazeCount),
            isActive = wazeCount > 0 || isWazeAlertLive,
            activeFillColor = Color(0xFF0EA5E9),
            activeStrokeColor = Color(0xFF7DD3FC),
            testTag = "session_pill_waze",
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
private fun SessionBandCounterPill(
    label: String,
    isActive: Boolean,
    activeFillColor: Color,
    activeStrokeColor: Color,
    testTag: String,
    modifier: Modifier = Modifier
) {
    val bgColor = if (isActive) activeFillColor else Color(0xFF1E293B)
    val borderColor = if (isActive) activeStrokeColor else Color(0xFF334155)
    val textColor = if (isActive) Color.White else Color(0xFF94A3B8)
    Box(
        modifier = modifier
            .defaultMinSize(minWidth = 42.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(bgColor)
            .border(1.dp, borderColor, RoundedCornerShape(6.dp))
            .padding(horizontal = 3.dp, vertical = 4.dp)
            .testTag(testTag),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            fontFamily = MonoFontFamily,
            fontWeight = FontWeight.Bold,
            fontSize = 10.sp,
            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
            color = textColor,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Clip,
            textAlign = TextAlign.Center
        )
    }
}

@Composable
internal fun AiIntelligenceHubCard(
    recentAlertsCount: Int,
    threatStatus: ThreatSummaryStatus,
    briefState: AiBriefUiState,
    onSummarizeR8: () -> Unit,
    onGenerateBrief: () -> Unit,
    onSpeak: (String) -> Unit,
    onOpenApiKeysSettings: () -> Unit = {}
) {
    val tc = RadarTheme.colors
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    val activeCapabilities by RadarAppState.activeDetectorCapabilities.collectAsStateWithLifecycle()
    val unidenState by RadarAppState.unidenConnectionState.collectAsStateWithLifecycle()
    val apiKeyVaultState by com.example.service.ApiKeyVault.state.collectAsStateWithLifecycle()
    val hasGeminiKey = apiKeyVaultState.hasEffectiveGeminiKey
    val isDetectorConnected = unidenState is UnidenConnectionState.Connected
    val detectorShortLabel = if (isDetectorConnected) {
        activeCapabilities.shortName.ifBlank { "DET" }
    } else {
        "Threat"
    }
    val detectorTelemetryShort = if (isDetectorConnected) {
        activeCapabilities.shortName.ifBlank { "DET" }
    } else {
        "detector"
    }
    val detectorFullLabel = if (isDetectorConnected) {
        activeCapabilities.modelName.ifBlank { "radar detector" }
    } else {
        "radar detector"
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        border = BorderStroke(
            tc.cardBorderWidth,
            when {
                tc.isBanditMode -> tc.outline
                selectedTab == 0 -> tc.warningAccent.copy(alpha = 0.4f)
                else -> tc.accent.copy(alpha = 0.4f)
            }
        ),
        shape = RoundedCornerShape(18.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.AutoAwesome,
                        contentDescription = null,
                        tint = if (selectedTab == 0) tc.warningAccent else tc.accent
                    )
                    Text(
                        text = "AI Threat Intelligence",
                        style = MaterialTheme.typography.titleMedium,
                        color = tc.headerText,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))

                // Segmented switcher between Detector Threat Triage and Full Drive Brief
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(tc.cardElevated)
                        .border(1.dp, tc.outline, RoundedCornerShape(10.dp))
                        .padding(3.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    SegmentTabPill(
                        text = "$detectorShortLabel Triage",
                        selected = selectedTab == 0,
                        accent = tc.warningAccent,
                        onClick = { selectedTab = 0 }
                    )
                    SegmentTabPill(
                        text = "Drive Brief",
                        selected = selectedTab == 1,
                        accent = tc.accent,
                        onClick = { selectedTab = 1 }
                    )
                }
            }

            if (selectedTab == 0) {
                R8ThreatSection(
                    recentAlertsCount = recentAlertsCount,
                    status = threatStatus,
                    detectorShortLabel = detectorTelemetryShort,
                    detectorFullLabel = detectorFullLabel,
                    hasGeminiKey = hasGeminiKey,
                    onSummarizeAndSpeak = onSummarizeR8,
                    onSpeakAgain = onSpeak,
                    onOpenApiKeysSettings = onOpenApiKeysSettings
                )
            } else {
                DriveBriefSection(
                    state = briefState,
                    detectorFullLabel = detectorFullLabel,
                    hasGeminiKey = hasGeminiKey,
                    onGenerateBrief = onGenerateBrief,
                    onSpeakBrief = onSpeak,
                    onOpenApiKeysSettings = onOpenApiKeysSettings
                )
            }
        }
    }
}

@Composable
private fun SegmentTabPill(
    text: String,
    selected: Boolean,
    accent: Color,
    onClick: () -> Unit
) {
    val tc = RadarTheme.colors
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .heightIn(min = 40.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(if (selected) accent.copy(alpha = 0.18f) else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp)
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = if (selected) accent else tc.textSecondary,
            maxLines = 1,
            softWrap = false
        )
    }
}

@Composable
private fun R8ThreatSection(
    recentAlertsCount: Int,
    status: ThreatSummaryStatus,
    detectorShortLabel: String,
    detectorFullLabel: String,
    hasGeminiKey: Boolean = true,
    onSummarizeAndSpeak: () -> Unit,
    onSpeakAgain: (String) -> Unit,
    onOpenApiKeysSettings: () -> Unit = {}
) {
    val tc = RadarTheme.colors
    val isAnalyzing = status is ThreatSummaryStatus.Analyzing
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (!hasGeminiKey) {
            GeminiKeyNeededInlineCta(
                description = "Add a Google Gemini API key in Settings → API Keys & Integrations to generate AI Threat Briefs.",
                testTagPrefix = "threat_brief_missing_key",
                onOpenApiKeysSettings = onOpenApiKeysSettings
            )
            return
        }
        Text(
            text = if (recentAlertsCount == 0) "No recent $detectorShortLabel hits buffered"
            else "$recentAlertsCount recent $detectorShortLabel telemetry event(s)",
            style = MaterialTheme.typography.labelSmall,
            color = tc.textSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        FilledTonalButton(
            onClick = onSummarizeAndSpeak,
            enabled = !isAnalyzing,
            shape = RoundedCornerShape(50),
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .testTag("r8_threat_summary_button"),
            colors = ButtonDefaults.filledTonalButtonColors(
                containerColor = tc.warningBg,
                contentColor = tc.onWarning
            )
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.VolumeUp,
                contentDescription = null,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = if (isAnalyzing) "Analyzing..." else "Summarize TTS",
                maxLines = 1,
                softWrap = false
            )
        }

        when (status) {
            ThreatSummaryStatus.Idle -> {
                Text(
                    text = "Evaluates recent $detectorFullLabel band, frequency, direction, and signal strength telemetry and reads the threat level via TTS.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = tc.textSecondary
                )
            }
            is ThreatSummaryStatus.Analyzing -> {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = tc.warningAccent)
                    Text(
                        text = "Analyzing ${status.alertsCount} recent $detectorShortLabel telemetry event(s)...",
                        style = MaterialTheme.typography.bodyMedium,
                        color = tc.textSecondary
                    )
                }
            }
            is ThreatSummaryStatus.Error -> {
                HighContrastWarningBanner(
                    title = "Threat Summary Unavailable",
                    message = status.message,
                    isDanger = true,
                    icon = Icons.Default.ErrorOutline
                )
            }
            is ThreatSummaryStatus.Ready -> {
                val summary = status.summary
                val (badgeBg, badgeFg) = when (summary.threatLevel.uppercase()) {
                    "CRITICAL", "HIGH" -> tc.dangerBg to tc.onDanger
                    "ELEVATED" -> tc.warningBg to tc.onWarning
                    else -> tc.successBg to tc.onSuccess
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    SolidStatusBadge(
                        text = summary.threatLevel.uppercase(),
                        containerColor = badgeBg,
                        contentColor = badgeFg
                    )
                    Text(
                        text = summary.headline,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Text(
                    text = summary.spokenSummary,
                    style = MaterialTheme.typography.bodyMedium,
                    color = tc.textSecondary
                )
                if (summary.recommendation.isNotBlank()) {
                    Text(
                        text = summary.recommendation,
                        style = MaterialTheme.typography.labelSmall,
                        color = tc.accent
                    )
                }
                OutlinedButton(
                    onClick = { onSpeakAgain(summary.spokenSummary) },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("speak_r8_threat_button")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.VolumeUp,
                        contentDescription = null,
                        tint = tc.successAccent,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Read Aloud")
                }
            }
        }
    }
}

@Composable
private fun DriveBriefSection(
    state: AiBriefUiState,
    detectorFullLabel: String,
    hasGeminiKey: Boolean = true,
    onGenerateBrief: () -> Unit,
    onSpeakBrief: (String) -> Unit,
    onOpenApiKeysSettings: () -> Unit = {}
) {
    val tc = RadarTheme.colors
    val isLoading = state is AiBriefUiState.Loading
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (!hasGeminiKey) {
            GeminiKeyNeededInlineCta(
                description = "Add a Google Gemini API key in Settings → API Keys & Integrations to generate live Drive Briefs.",
                testTagPrefix = "drive_brief_missing_key",
                onOpenApiKeysSettings = onOpenApiKeysSettings
            )
            return
        }
        Text(
            text = "Live corridor & detector synthesis",
            style = MaterialTheme.typography.labelSmall,
            color = tc.textSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        FilledTonalButton(
            onClick = onGenerateBrief,
            enabled = !isLoading,
            shape = RoundedCornerShape(50),
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .testTag("generate_ai_brief_button"),
            colors = ButtonDefaults.filledTonalButtonColors(
                containerColor = tc.accentContainer,
                contentColor = tc.onAccentContainer
            )
        ) {
            Icon(
                imageVector = Icons.Default.AutoAwesome,
                contentDescription = null,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = if (state is AiBriefUiState.Success) "Refresh Brief" else "Brief Me",
                maxLines = 1,
                softWrap = false
            )
        }

        when (state) {
            AiBriefUiState.Idle -> {
                Text(
                    text = "Synthesizes active $detectorFullLabel hits, ahead-on-my-road alerts, and active route status into a concise driver briefing.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = tc.textSecondary
                )
            }
            AiBriefUiState.Loading -> {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = tc.accent)
                    Text(
                        text = "Synthesizing live telemetry...",
                        style = MaterialTheme.typography.bodyMedium,
                        color = tc.textSecondary
                    )
                }
            }
            is AiBriefUiState.Error -> {
                HighContrastWarningBanner(
                    title = "Drive Brief Error",
                    message = state.message,
                    isDanger = true,
                    icon = Icons.Default.ErrorOutline
                )
            }
            is AiBriefUiState.Success -> {
                val brief = state.brief
                val (riskBg, riskFg) = when (brief.riskLevel.uppercase()) {
                    "HIGH" -> tc.dangerBg to tc.onDanger
                    "ELEVATED" -> tc.warningBg to tc.onWarning
                    else -> tc.successBg to tc.onSuccess
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    SolidStatusBadge(
                        text = brief.riskLevel.uppercase(),
                        containerColor = riskBg,
                        contentColor = riskFg
                    )
                    Text(
                        text = brief.headline,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (brief.briefing.isNotBlank()) {
                    Text(
                        text = brief.briefing,
                        style = MaterialTheme.typography.bodyMedium,
                        color = tc.textSecondary
                    )
                }
                if (brief.recommendedAction.isNotBlank()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(tc.cardElevated)
                            .padding(12.dp)
                    ) {
                        Text(
                            text = brief.recommendedAction,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
                if (brief.speakableSummary.isNotBlank()) {
                    OutlinedButton(
                        onClick = { onSpeakBrief(brief.speakableSummary) },
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("speak_ai_brief_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.VolumeUp,
                            contentDescription = null,
                            tint = tc.successAccent,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Speak")
                    }
                }
            }
        }
    }
}

@Composable
private fun GeminiKeyNeededInlineCta(
    description: String,
    testTagPrefix: String,
    onOpenApiKeysSettings: () -> Unit
) {
    val tc = RadarTheme.colors
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(tc.cardElevated)
            .border(1.dp, tc.accent.copy(alpha = 0.4f), RoundedCornerShape(14.dp))
            .padding(14.dp)
            .testTag("${testTagPrefix}_card"),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = Icons.Default.AutoAwesome,
                contentDescription = null,
                tint = tc.accent,
                modifier = Modifier.size(18.dp)
            )
            Text(
                text = "Gemini API Key Required",
                style = MaterialTheme.typography.titleSmall,
                color = tc.textPrimary
            )
        }
        Text(
            text = description,
            style = MaterialTheme.typography.bodySmall,
            color = tc.textSecondary
        )
        FilledTonalButton(
            onClick = onOpenApiKeysSettings,
            colors = settingsThemePrimaryButtonColors(),
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .testTag("${testTagPrefix}_button")
        ) {
            Text(
                text = "Configure in Settings → API Keys",
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
internal fun AheadHeaderRow(
    filterMode: FilterMode,
    count: Int,
    onPollNow: () -> Unit
) {
    val tc = RadarTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("cockpit_ahead_header_row"),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = stringResource(R.string.ahead_alerts_title),
                    style = MaterialTheme.typography.titleLarge,
                    color = if (tc.isDark) Color(0xFFF1F5F9) else Color(0xFF0F172A),
                    maxLines = 1,
                    softWrap = false
                )
                SolidStatusBadge(
                    text = "$count",
                    containerColor = if (count > 0) tc.warningBg else tc.cardElevated,
                    contentColor = if (count > 0) tc.onWarning else tc.textSecondary
                )
            }
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = tc.accentContainer
            ) {
                Text(
                    text = filterMode.label.uppercase(Locale.US),
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = tc.onAccentContainer,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                )
            }
        }
        IconButton(
            onClick = onPollNow,
            modifier = Modifier
                .size(48.dp)
                .testTag("poll_sabre_button")
        ) {
            Icon(
                imageVector = Icons.Default.Refresh,
                contentDescription = stringResource(R.string.poll_sabre_now),
                tint = tc.accent
            )
        }
    }
}

@Composable
internal fun ClearRoadEmptyState(filterMode: FilterMode) {
    val tc = RadarTheme.colors
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        border = BorderStroke(tc.cardBorderWidth, MaterialTheme.colorScheme.outline),
        shape = RoundedCornerShape(18.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Surface(
                shape = CircleShape,
                color = tc.successAccent.copy(alpha = 0.16f),
                modifier = Modifier.size(52.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Default.CheckCircle,
                        contentDescription = null,
                        tint = tc.successAccent,
                        modifier = Modifier.size(30.dp)
                    )
                }
            }
            Text(
                text = stringResource(R.string.no_alerts_ahead),
                style = MaterialTheme.typography.titleMedium,
                color = tc.headerText,
                textAlign = TextAlign.Center
            )
            Text(
                text = if (filterMode == FilterMode.NO_FIX) {
                    "Start HUD service with Location permission to activate corridor & cone filtering."
                } else {
                    "Cross-street and opposite-direction reports are suppressed automatically."
                },
                style = MaterialTheme.typography.bodyMedium,
                color = tc.textSecondary,
                textAlign = TextAlign.Center
            )
        }
    }
}

@Composable
internal fun UnifiedPriorityThreatCard(
    state: ActiveThreatUiState,
    onTapPrimaryThreat: () -> Unit,
    driverMode: com.example.state.DriverMode = com.example.state.DriverMode.ENTHUSIAST,
    modifier: Modifier = Modifier
) {
    val primary = state.primaryThreat ?: return
    val tc = RadarTheme.colors
    val isGhostTail = primary.isGhostTail

    val ghostPulseColor = if (isGhostTail) {
        val transition = rememberInfiniteTransition(label = "io_ghost_tail_pulse")
        val animated by transition.animateColor(
            initialValue = Color(0xFFEF4444),
            targetValue = Color(0xFFF59E0B),
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 850),
                repeatMode = RepeatMode.Reverse
            ),
            label = "io_ghost_border_color"
        )
        animated
    } else {
        Color(0xFFEF4444)
    }

    val accentColor = when {
        isGhostTail -> ghostPulseColor
        primary.isSilent && primary.category != ActiveThreatCategory.HOTSPOT -> Color(0xFF64748B)
        primary.category == ActiveThreatCategory.RADAR || primary.category == ActiveThreatCategory.POLICE ->
            Color(0xFFEF4444)
        primary.category == ActiveThreatCategory.HAZARD || primary.category == ActiveThreatCategory.HOTSPOT ->
            Color(0xFFF59E0B)
        else -> tc.accent
    }
    val badgeBg = when {
        isGhostTail -> Color(0xFFB91C1C)
        primary.category == ActiveThreatCategory.RADAR || primary.category == ActiveThreatCategory.POLICE ->
            if (primary.isSilent) Color(0xFF475569) else Color(0xFFDC2626)
        primary.category == ActiveThreatCategory.HAZARD ->
            if (primary.isSilent) Color(0xFF475569) else Color(0xFFD97706)
        else -> Color(0xFFB45309)
    }
    val primaryBadgeText = if (isGhostTail) "IO HIT" else primary.badgeLabel
    val directionPillText = if (primary.isRadar) {
        when (primary.radarDirection) {
            RadarDirection.FRONT -> "▲ FRONT"
            RadarDirection.REAR -> "▼ REAR"
            RadarDirection.SIDE -> "◀▶ SIDE"
            else -> null
        }
    } else {
        null
    }
    val showRadarBars = primary.isRadar && (primary.radarSignalBars > 0 || primary.radarBand != null)
    val cardBorderModifier = if (isGhostTail) {
        Modifier.drawWithContent {
            drawContent()
            val strokePx = 2.dp.toPx()
            val inset = strokePx / 2f
            drawRoundRect(
                color = ghostPulseColor,
                topLeft = Offset(inset, inset),
                size = Size(size.width - strokePx, size.height - strokePx),
                cornerRadius = CornerRadius(14.dp.toPx(), 14.dp.toPx()),
                style = Stroke(
                    width = strokePx,
                    pathEffect = PathEffect.dashPathEffect(
                        intervals = floatArrayOf(18f, 10f),
                        phase = 0f
                    )
                )
            )
        }
    } else {
        Modifier
    }

    Card(
        colors = CardDefaults.cardColors(
            containerColor = if (isGhostTail) {
                MaterialTheme.colorScheme.surfaceContainerHigh
            } else {
                MaterialTheme.colorScheme.surfaceContainer
            }
        ),
        border = if (isGhostTail) null else BorderStroke(1.5.dp, accentColor),
        shape = RoundedCornerShape(14.dp),
        modifier = modifier
            .fillMaxWidth()
            .heightIn(max = if (showRadarBars) 96.dp else 84.dp)
            .then(cardBorderModifier)
            .clickable(onClick = onTapPrimaryThreat)
            .testTag("unified_priority_threat_card")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 7.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = badgeBg,
                    modifier = Modifier.testTag("priority_threat_category_badge")
                ) {
                    Text(
                        text = primaryBadgeText,
                        color = Color.White,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                    )
                }
                if (isGhostTail) {
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = Color(0xFF9A3412),
                        border = BorderStroke(1.dp, Color(0xFFFBBF24)),
                        modifier = Modifier.testTag("io_ghost_tail_badge")
                    ) {
                        Text(
                            text = "IO • ${primary.ghostTailRemainingSec.coerceIn(1, 6)}s",
                            color = Color(0xFFFEF3C7),
                            fontFamily = MonoFontFamily,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                            maxLines = 1,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                } else if (primary.isInstantOnHit && primary.isRadar) {
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = Color(0xFF991B1B),
                        border = BorderStroke(1.dp, Color(0xFFF59E0B)),
                        modifier = Modifier.testTag("io_active_hit_badge")
                    ) {
                        Text(
                            text = "IO HIT",
                            color = Color(0xFFFEF3C7),
                            fontFamily = MonoFontFamily,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }
                if (directionPillText != null) {
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = Color(0xFF1E293B),
                        modifier = Modifier.testTag("priority_threat_direction_pill")
                    ) {
                        Text(
                            text = directionPillText,
                            color = Color.White,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }
                if (primary.isCorrelatedThreat) {
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = Color(0xFFDC2626)
                    ) {
                        Text(
                            text = "CONFIRMED",
                            color = Color.White,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }
                Spacer(modifier = Modifier.weight(1f))
                if (primary.mutedRemainingSeconds > 0) {
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = Color(0xFFB91C1C)
                    ) {
                        Text(
                            text = "MUTED ${primary.mutedRemainingSeconds}s",
                            color = Color.White,
                            fontFamily = MonoFontFamily,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }
                if (state.additionalThreatsCount > 0) {
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = Color(0xFF1E293B),
                        border = BorderStroke(1.dp, Color(0xFF475569)),
                        modifier = Modifier.testTag("priority_threat_more_badge")
                    ) {
                        Text(
                            text = "+${state.additionalThreatsCount} MORE",
                            color = Color(0xFFE2E8F0),
                            fontFamily = MonoFontFamily,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }
            }

            val headerText = com.example.state.DriverModeSilo.formatThreatHeaderForMode(driverMode, primary)
            val rawSubtitleText = com.example.state.DriverModeSilo.formatThreatSubtitleForMode(driverMode, primary)
            val isInlineWazeCard = !primary.isRadar && primary.isSabreAlert
            val sanitizedWazeSub = if (isInlineWazeCard) {
                com.example.state.ActiveThreatResolver.sanitizeWazeAlertDescriptorSubtitle(
                    rawText = rawSubtitleText,
                    primaryHeaderOrLabel = headerText
                )
            } else {
                rawSubtitleText
            }
            val primaryDisplayLine = if (isInlineWazeCard) {
                com.example.auto.TopLeftWazeHazardHudView.formatInlineWazePrimaryText(headerText, sanitizedWazeSub)
            } else {
                headerText
            }

            Text(
                text = primaryDisplayLine,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = if (isInlineWazeCard) 2 else 1,
                overflow = TextOverflow.Ellipsis
            )

            if (!isInlineWazeCard && rawSubtitleText.isNotBlank()) {
                Text(
                    text = rawSubtitleText,
                    style = MaterialTheme.typography.bodySmall,
                    color = tc.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            if (showRadarBars) {
                val maxBars = primary.radarMaxBars.coerceAtLeast(1)
                val litBars = primary.radarSignalBars.coerceIn(0, maxBars)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(5.dp)
                        .testTag("priority_threat_signal_bars"),
                    horizontalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    for (idx in 0 until maxBars) {
                        val lit = idx < litBars
                        val barColor = when {
                            !lit -> Color(0xFF475569).copy(alpha = 0.35f)
                            isGhostTail -> if (idx >= maxBars / 2) Color(0xFFEF4444) else Color(0xFFF59E0B)
                            primary.isSilent -> Color(0xFF94A3B8)
                            idx >= 5 || primary.isCritical -> Color(0xFFEF4444)
                            idx >= 3 -> Color(0xFFF59E0B)
                            else -> Color(0xFF10B981)
                        }
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(5.dp)
                                .clip(RoundedCornerShape(2.dp))
                                .background(barColor)
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun PredictiveHotspotBanner(
    cluster: HeatMapCluster,
    distanceMiles: Double,
    mutedRemainingSec: Int = 0,
    onTapToMute: (() -> Unit)? = null,
    onOpenHeatMap: () -> Unit
) {
    val tc = RadarTheme.colors
    val formattedDist = ThreatDistanceFormatter.formatDistanceMiles(distanceMiles).uppercase(Locale.US)
    Card(
        colors = CardDefaults.cardColors(containerColor = tc.warningAccent.copy(alpha = 0.14f)),
        border = BorderStroke(1.dp, if (mutedRemainingSec > 0) tc.dangerAccent else tc.warningAccent.copy(alpha = 0.65f)),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = { (onTapToMute ?: onOpenHeatMap).invoke() })
            .testTag("predictive_hotspot_banner")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "HOTSPOT • $formattedDist AHEAD",
                        style = MaterialTheme.typography.labelSmall,
                        color = tc.warningAccent
                    )
                    if (mutedRemainingSec > 0) {
                        SolidStatusBadge(
                            text = "MUTED ${mutedRemainingSec}s",
                            containerColor = tc.dangerBg,
                            contentColor = tc.onDanger
                        )
                    }
                }
                val freq = cluster.dominantFrequencyGhz?.let { String.format(Locale.US, " %.2fG", it) }.orEmpty()
                Text(
                    text = "${cluster.dominantBand.displayName}$freq on ${cluster.roadName} (${cluster.encounterCount} hits)",
                    style = MaterialTheme.typography.titleMedium
                )
                if (cluster.dominantTags.isNotEmpty()) {
                    Text(
                        text = cluster.dominantTags.joinToString(" • ") { it.label },
                        style = MaterialTheme.typography.bodySmall,
                        color = tc.textSecondary
                    )
                }
            }
            Icon(
                imageVector = if (mutedRemainingSec > 0) Icons.AutoMirrored.Filled.VolumeOff else Icons.Default.Radar,
                contentDescription = if (mutedRemainingSec > 0) "Hotspot muted" else "Tap to mute hotspot",
                tint = if (mutedRemainingSec > 0) tc.dangerAccent else tc.warningAccent
            )
        }
    }
}

@Composable
internal fun RoadAlertItemCard(
    alert: RoadAlert,
    mutedRemainingSec: Int = 0,
    onTapToMute: () -> Unit = {},
    onVote: (CrowdVoteType) -> Unit = {}
) {
    val tc = RadarTheme.colors
    val badgeColor = when {
        mutedRemainingSec > 0 -> tc.textMuted
        alert.type == SabreAlertType.POLICE || alert.type == SabreAlertType.SPEED_TRAP -> tc.accent
        alert.type == SabreAlertType.ACCIDENT -> tc.dangerAccent
        else -> tc.warningAccent
    }
    val icon = when (alert.type) {
        SabreAlertType.POLICE, SabreAlertType.SPEED_TRAP -> Icons.Default.Shield
        SabreAlertType.ACCIDENT -> Icons.Default.ReportProblem
        else -> Icons.Default.Warning
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        border = BorderStroke(1.dp, if (mutedRemainingSec > 0) tc.dangerAccent.copy(alpha = 0.65f) else badgeColor.copy(alpha = 0.35f)),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("road_alert_card_${alert.id}")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onTapToMute)
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = badgeColor.copy(alpha = 0.16f),
                        modifier = Modifier.size(44.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(icon, contentDescription = alert.label, tint = badgeColor)
                        }
                    }
                    Column {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = alert.label,
                                style = MaterialTheme.typography.titleMedium,
                                color = badgeColor
                            )
                            SolidStatusBadge(
                                text = if (mutedRemainingSec > 0) "MUTED ${mutedRemainingSec}s" else "TAP MUTE",
                                containerColor = if (mutedRemainingSec > 0) tc.dangerBg else tc.accentContainer,
                                contentColor = if (mutedRemainingSec > 0) tc.onDanger else tc.onAccentContainer
                            )
                        }
                        val detail = buildString {
                            append(alert.description)
                            if (alert.roadName.isNotBlank()) append(" • ${alert.roadName}")
                        }
                        Text(
                            text = detail,
                            style = MaterialTheme.typography.bodyMedium,
                            color = tc.textSecondary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "${alert.source} • ${alert.lateralMeters.toInt()}m offset • +${alert.confidenceThumbs}",
                            style = MaterialTheme.typography.labelSmall,
                            color = tc.textMuted
                        )
                    }
                }
                Spacer(modifier = Modifier.width(8.dp))
                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        text = ThreatDistanceFormatter.formatDistanceMiles(alert.distanceMiles),
                        fontFamily = MonoFontFamily,
                        fontWeight = FontWeight.Bold,
                        fontSize = 18.sp,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "AHEAD",
                        style = MaterialTheme.typography.labelSmall,
                        color = tc.textMuted
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = { onVote(CrowdVoteType.CONFIRM) },
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = tc.successAccent),
                    border = BorderStroke(1.dp, tc.successAccent.copy(alpha = 0.55f)),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("confirm_alert_${alert.id}")
                ) {
                    Icon(Icons.Default.ThumbUp, contentDescription = null, tint = tc.successAccent, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Still There", style = MaterialTheme.typography.labelSmall)
                }
                OutlinedButton(
                    onClick = { onVote(CrowdVoteType.NOT_THERE) },
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = tc.textSecondary),
                    border = BorderStroke(1.dp, tc.outline),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("dismiss_alert_${alert.id}")
                ) {
                    Icon(Icons.Default.ThumbDown, contentDescription = null, tint = tc.textSecondary, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Not There", style = MaterialTheme.typography.labelSmall)
                }
            }
        }
    }
}
