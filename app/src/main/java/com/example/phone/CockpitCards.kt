package com.example.phone

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Navigation
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.state.NavSdkStatus
import com.example.ui.theme.MonoFontFamily
import com.example.ui.theme.RadarTheme

/**
 * Compact active-navigation trip info bar for the phone app Cockpit tab.
 * Syncs live with TomTom route state (ETA clock time, remaining distance respecting
 * Imperial/Metric preference, and remaining duration) and stays hidden when idle.
 */
@Composable
internal fun CockpitActiveTripInfoBar(
    destinationName: String,
    etaClockText: String,
    distanceText: String,
    remainingTimeText: String,
    trafficDelayMinutes: Int = 0,
    onOpenNavigateTab: () -> Unit,
    modifier: Modifier = Modifier
) {
    val tc = RadarTheme.colors
    val remainingAccent = when {
        trafficDelayMinutes >= 5 -> tc.dangerAccent
        trafficDelayMinutes >= 2 -> tc.warningAccent
        else -> tc.successAccent
    }
    Card(
        colors = CardDefaults.cardColors(containerColor = tc.card),
        border = BorderStroke(1.2.dp, tc.accent.copy(alpha = 0.55f)),
        shape = RoundedCornerShape(16.dp),
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onOpenNavigateTab)
            .heightIn(min = 48.dp)
            .testTag("cockpit_active_trip_info_card")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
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
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Navigation,
                        contentDescription = stringResource(R.string.cockpit_trip_info_title),
                        tint = tc.accent,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = destinationName,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = tc.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("cockpit_trip_info_destination")
                    )
                }
                if (trafficDelayMinutes >= 2) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = remainingAccent.copy(alpha = 0.16f),
                        border = BorderStroke(1.dp, remainingAccent.copy(alpha = 0.55f))
                    ) {
                        Text(
                            text = "+${trafficDelayMinutes}m traffic",
                            fontFamily = MonoFontFamily,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = remainingAccent,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                CockpitTripInfoCell(
                    label = stringResource(R.string.cockpit_trip_eta_label),
                    value = etaClockText,
                    valueColor = tc.accent,
                    valueTestTag = "cockpit_trip_info_eta",
                    modifier = Modifier.weight(1f)
                )
                VerticalDivider(
                    modifier = Modifier.height(30.dp),
                    thickness = 1.dp,
                    color = tc.divider
                )
                CockpitTripInfoCell(
                    label = stringResource(R.string.cockpit_trip_distance_label),
                    value = distanceText,
                    valueColor = tc.textPrimary,
                    valueTestTag = "cockpit_trip_info_distance",
                    modifier = Modifier.weight(1f)
                )
                VerticalDivider(
                    modifier = Modifier.height(30.dp),
                    thickness = 1.dp,
                    color = tc.divider
                )
                CockpitTripInfoCell(
                    label = stringResource(R.string.cockpit_trip_remaining_label),
                    value = remainingTimeText,
                    valueColor = remainingAccent,
                    valueTestTag = "cockpit_trip_info_remaining",
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
private fun CockpitTripInfoCell(
    label: String,
    value: String,
    valueColor: Color,
    valueTestTag: String,
    modifier: Modifier = Modifier
) {
    val tc = RadarTheme.colors
    Column(
        modifier = modifier.padding(horizontal = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = tc.textMuted,
            maxLines = 1,
            softWrap = false
        )
        Text(
            text = value,
            fontFamily = MonoFontFamily,
            fontWeight = FontWeight.ExtraBold,
            fontSize = 15.sp,
            style = MaterialTheme.typography.titleSmall.copy(fontFeatureSettings = "tnum"),
            color = valueColor,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.testTag(valueTestTag)
        )
    }
}

/**
 * Shared cockpit onboarding banner. Telemetry and road-alert card modules live in
 * [CockpitTelemetryCards.kt] and [CockpitRoadAlertsCards.kt].
 */
@Composable
internal fun OnboardingActionCard(
    navStatus: NavSdkStatus,
    navMessage: String,
    permissionsGranted: Boolean,
    onAcceptTerms: () -> Unit,
    onOpenDevices: () -> Unit
) {
    val tc = RadarTheme.colors
    Card(
        colors = CardDefaults.cardColors(containerColor = tc.warningAccent.copy(alpha = 0.14f)),
        border = BorderStroke(1.dp, tc.warningAccent.copy(alpha = 0.55f)),
        shape = RoundedCornerShape(18.dp)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(Icons.Default.Warning, contentDescription = null, tint = tc.warningAccent)
                Text(
                    text = "Pre-Drive Setup Required",
                    style = MaterialTheme.typography.titleMedium,
                    color = tc.warningAccent
                )
            }
            Text(
                text = navMessage,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (navStatus == NavSdkStatus.TERMS_REQUIRED ||
                    navStatus == NavSdkStatus.UNINITIALIZED ||
                    navStatus == NavSdkStatus.ERROR
                ) {
                    Button(
                        onClick = onAcceptTerms,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("accept_terms_button"),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = tc.warningBg,
                            contentColor = tc.onWarning
                        )
                    ) {
                        Text(
                            if (navStatus == NavSdkStatus.ERROR) "Retry TomTom Nav"
                            else stringResource(R.string.accept_nav_terms)
                        )
                    }
                }
                if (!permissionsGranted) {
                    OutlinedButton(
                        onClick = onOpenDevices,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("open_permissions_button")
                    ) {
                        Text("Permissions")
                    }
                }
            }
        }
    }
}
