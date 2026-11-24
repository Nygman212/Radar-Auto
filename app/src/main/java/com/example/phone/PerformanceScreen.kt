package com.example.phone

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.EmojiEvents
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.state.PerformanceMetricType
import com.example.state.PerformanceRunRecord
import com.example.state.PerformanceSummaryState
import com.example.state.SpeedSourceSnapshot
import com.example.state.TelemetrySpeedSource
import com.example.ui.theme.DisplayFontFamily
import com.example.ui.theme.MonoFontFamily
import com.example.ui.theme.RadarTheme
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Dedicated top-level Performance Statistics & Telemetry dashboard for the Phone app.
 *
 * Tracks and renders:
 * - Live Speed & Telemetry Source Priority badge (Uniden R8 Primary vs TomTom / GPS Fallback)
 * - All-Time Records hero card (Best 0–60 mph & Best Quarter Mile)
 * - Current Trip Best card with 1-tap Reset Trip
 * - Acceleration Splits grid: 0–30, 0–40, 0–60, 20–40, 30–60 mph (Trip Best vs All-Time Best)
 * - Distance & Braking cards: Quarter Mile & Braking Distance
 * - Recent Recorded Runs feed with Clear All confirmation
 */
@Composable
fun PerformanceScreen(
    viewModel: RadarHudViewModel,
    isExpandedWidth: Boolean = false,
    modifier: Modifier = Modifier
) {
    val colors = RadarTheme.colors
    val perf by viewModel.performanceSummary.collectAsStateWithLifecycle()
    val speedMph by viewModel.currentSpeedMph.collectAsStateWithLifecycle()
    val speedLimitMph by viewModel.speedLimitMph.collectAsStateWithLifecycle()
    val speedSource by viewModel.speedSourceSnapshot.collectAsStateWithLifecycle()
    var showClearDialog by remember { mutableStateOf(false) }

    if (showClearDialog) {
        AlertDialog(
            onDismissRequest = { showClearDialog = false },
            title = { Text("Clear All Performance Records?") },
            text = {
                Text("This permanently removes all saved All-Time High/Low runs, acceleration splits, and trip bests.")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showClearDialog = false
                        viewModel.clearPerformanceRecords()
                    },
                    modifier = Modifier.testTag("perf_confirm_clear_button")
                ) {
                    Text("Clear All", color = colors.dangerAccent)
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }

    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .then(if (isExpandedWidth) Modifier.widthIn(max = 820.dp) else Modifier)
                .testTag("performance_screen_list"),
            contentPadding = PaddingValues(start = 16.dp, top = 12.dp, end = 16.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item(key = "perf_header") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.perf_screen_title),
                            style = MaterialTheme.typography.headlineMedium,
                            color = colors.textPrimary
                        )
                        Text(
                            text = perf.liveRunStatus,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (perf.isLaunchArmed || perf.isBrakingActive) colors.accent else colors.textSecondary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    SpeedSourcePill(speedSource = speedSource)
                }
            }

            item(key = "perf_live_telemetry") {
                LivePerformanceBannerCard(
                    speedMph = speedMph,
                    speedLimitMph = speedLimitMph,
                    speedSource = speedSource,
                    perf = perf
                )
            }

            item(key = "perf_all_time_hero") {
                AllTimeRecordsHeroCard(perf = perf)
            }

            item(key = "perf_trip_best_card") {
                TripBestCard(
                    perf = perf,
                    onResetTrip = { viewModel.resetPerformanceTrip() },
                    onRequestClearAll = { showClearDialog = true }
                )
            }

            item(key = "perf_accel_splits") {
                AccelerationSplitsCard(perf = perf)
            }

            item(key = "perf_distance_braking") {
                DistanceAndBrakingCard(perf = perf)
            }

            item(key = "perf_recent_header") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = stringResource(R.string.perf_recent_runs),
                        style = MaterialTheme.typography.titleMedium,
                        color = colors.textPrimary
                    )
                    SolidStatusBadge(
                        text = "${perf.recentRuns.size} runs",
                        containerColor = colors.accentContainer,
                        contentColor = colors.onAccentContainer
                    )
                }
            }

            if (perf.recentRuns.isEmpty()) {
                item(key = "perf_recent_empty") {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = colors.card),
                        border = BorderStroke(1.dp, colors.outline),
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(20.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Timer,
                                contentDescription = null,
                                tint = colors.accent,
                                modifier = Modifier.size(30.dp)
                            )
                            Text(
                                text = stringResource(R.string.perf_empty_runs),
                                style = MaterialTheme.typography.bodyMedium,
                                color = colors.textSecondary
                            )
                        }
                    }
                }
            } else {
                items(
                    items = perf.recentRuns.take(20),
                    key = { it.id }
                ) { run ->
                    RecentPerformanceRunRow(run = run)
                }
            }
        }
    }
}

@Composable
private fun SpeedSourcePill(speedSource: SpeedSourceSnapshot) {
    val colors = RadarTheme.colors
    val isR8 = speedSource.speedSource == TelemetrySpeedSource.UNIDEN_R8
    SolidStatusBadge(
        text = if (isR8) "R8 PRIMARY" else "TOMTOM / GPS",
        containerColor = if (isR8) colors.successBg else colors.accentContainer,
        contentColor = if (isR8) colors.onSuccess else colors.onAccentContainer
    )
}

@Composable
private fun LivePerformanceBannerCard(
    speedMph: Double,
    speedLimitMph: Int?,
    speedSource: SpeedSourceSnapshot,
    perf: PerformanceSummaryState
) {
    val colors = RadarTheme.colors
    val statusAccent = when {
        perf.isBrakingActive -> colors.dangerAccent
        perf.isLaunchArmed -> colors.successAccent
        else -> colors.accent
    }
    Card(
        colors = CardDefaults.cardColors(containerColor = colors.card),
        border = BorderStroke(1.2.dp, statusAccent.copy(alpha = 0.7f)),
        shape = RoundedCornerShape(18.dp),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("perf_live_telemetry_card")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "LIVE SPEED",
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.textSecondary
                )
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(
                        text = speedMph.roundToInt().toString(),
                        fontFamily = DisplayFontFamily,
                        fontWeight = FontWeight.Bold,
                        style = MaterialTheme.typography.displayLarge,
                        color = colors.textPrimary
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "MPH",
                        style = MaterialTheme.typography.titleSmall,
                        color = colors.accent,
                        modifier = Modifier.padding(bottom = 6.dp)
                    )
                }
            }
            Column(
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                SolidStatusBadge(
                    text = when {
                        perf.isBrakingActive -> "BRAKING TEST"
                        perf.isLaunchArmed -> "LAUNCH ARMED"
                        else -> "STANDBY"
                    },
                    containerColor = when {
                        perf.isBrakingActive -> colors.dangerBg
                        perf.isLaunchArmed -> colors.successBg
                        else -> colors.cardElevated
                    },
                    contentColor = when {
                        perf.isBrakingActive -> colors.onDanger
                        perf.isLaunchArmed -> colors.onSuccess
                        else -> colors.textSecondary
                    }
                )
                Text(
                    text = buildString {
                        append("Limit: ${speedLimitMph?.let { "$it mph" } ?: "--"}")
                        append(" (${speedSource.speedLimitSource.shortBadge})")
                    },
                    fontFamily = MonoFontFamily,
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.textSecondary
                )
            }
        }
    }
}

@Composable
private fun AllTimeRecordsHeroCard(perf: PerformanceSummaryState) {
    val colors = RadarTheme.colors
    Card(
        colors = CardDefaults.cardColors(containerColor = colors.card),
        border = BorderStroke(1.dp, colors.accent.copy(alpha = 0.45f)),
        shape = RoundedCornerShape(18.dp),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("perf_all_time_card")
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Filled.EmojiEvents,
                    contentDescription = null,
                    tint = colors.warningAccent,
                    modifier = Modifier.size(22.dp)
                )
                Text(
                    text = stringResource(R.string.perf_all_time_records),
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.textPrimary
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                HeroRecordTile(
                    label = "BEST 0–60 MPH",
                    value = perf.bestZeroTo60?.formattedValue() ?: "--.--s",
                    sublabel = perf.bestZeroTo60?.let { "All-Time Best" } ?: "Awaiting launch",
                    modifier = Modifier.weight(1f)
                )
                HeroRecordTile(
                    label = "BEST 1/4 MILE",
                    value = perf.bestQuarterMile?.let { String.format(Locale.US, "%.2fs", it.value) } ?: "--.--s",
                    sublabel = perf.bestQuarterMile?.let {
                        "@ ${it.endSpeedMph.roundToInt()} mph trap"
                    } ?: "1,320 ft run",
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
private fun HeroRecordTile(
    label: String,
    value: String,
    sublabel: String,
    modifier: Modifier = Modifier
) {
    val colors = RadarTheme.colors
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = colors.cardElevated,
        border = BorderStroke(1.dp, colors.outline),
        modifier = modifier
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = colors.accent
            )
            Text(
                text = value,
                fontFamily = MonoFontFamily,
                fontWeight = FontWeight.Bold,
                style = MaterialTheme.typography.headlineMedium,
                color = colors.textPrimary,
                maxLines = 1
            )
            Text(
                text = sublabel,
                style = MaterialTheme.typography.bodySmall,
                color = colors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun TripBestCard(
    perf: PerformanceSummaryState,
    onResetTrip: () -> Unit,
    onRequestClearAll: () -> Unit
) {
    val colors = RadarTheme.colors
    Card(
        colors = CardDefaults.cardColors(containerColor = colors.card),
        border = BorderStroke(1.dp, colors.outline),
        shape = RoundedCornerShape(18.dp),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("perf_trip_best_card")
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.Flag,
                        contentDescription = null,
                        tint = colors.accent,
                        modifier = Modifier.size(20.dp)
                    )
                    Text(
                        text = stringResource(R.string.perf_trip_bests),
                        style = MaterialTheme.typography.titleMedium,
                        color = colors.textPrimary
                    )
                }
                SolidStatusBadge(
                    text = if (perf.isHoldingLastTrip && perf.tripBests.isNotEmpty()) {
                        stringResource(R.string.perf_last_trip_held)
                    } else {
                        "${perf.tripBests.size} recorded"
                    },
                    containerColor = if (perf.isHoldingLastTrip && perf.tripBests.isNotEmpty()) {
                        colors.accentContainer
                    } else {
                        colors.cardElevated
                    },
                    contentColor = if (perf.isHoldingLastTrip && perf.tripBests.isNotEmpty()) {
                        colors.onAccentContainer
                    } else {
                        colors.textSecondary
                    }
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                CompactTripStatTile(
                    label = "TRIP 0–60",
                    value = perf.tripBestZeroTo60?.formattedValue() ?: "--",
                    modifier = Modifier.weight(1f)
                )
                CompactTripStatTile(
                    label = "TRIP 1/4 MI",
                    value = perf.tripBestQuarterMile?.let { String.format(Locale.US, "%.2fs", it.value) } ?: "--",
                    modifier = Modifier.weight(1f)
                )
                CompactTripStatTile(
                    label = "TRIP BRAKE",
                    value = perf.tripBests[PerformanceMetricType.BRAKING_DISTANCE]?.formattedValue() ?: "--",
                    modifier = Modifier.weight(1f)
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedButton(
                    onClick = onResetTrip,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("perf_reset_trip_button"),
                    border = BorderStroke(1.dp, colors.outline)
                ) {
                    Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(stringResource(R.string.perf_reset_trip))
                }
                OutlinedButton(
                    onClick = onRequestClearAll,
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.dangerAccent),
                    border = BorderStroke(1.dp, colors.dangerAccent.copy(alpha = 0.55f)),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("perf_clear_all_button")
                ) {
                    Icon(Icons.Filled.DeleteOutline, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(stringResource(R.string.perf_clear_records))
                }
            }
        }
    }
}

@Composable
private fun CompactTripStatTile(
    label: String,
    value: String,
    modifier: Modifier = Modifier
) {
    val colors = RadarTheme.colors
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = colors.cardElevated,
        modifier = modifier
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = colors.textSecondary,
                maxLines = 1
            )
            Text(
                text = value,
                fontFamily = MonoFontFamily,
                fontWeight = FontWeight.Bold,
                style = MaterialTheme.typography.titleMedium,
                color = colors.textPrimary,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun AccelerationSplitsCard(perf: PerformanceSummaryState) {
    val colors = RadarTheme.colors
    val accelMetrics = listOf(
        PerformanceMetricType.ZERO_TO_30,
        PerformanceMetricType.ZERO_TO_40,
        PerformanceMetricType.ZERO_TO_60,
        PerformanceMetricType.TWENTY_TO_40,
        PerformanceMetricType.THIRTY_TO_60
    )

    Card(
        colors = CardDefaults.cardColors(containerColor = colors.card),
        border = BorderStroke(1.dp, colors.outline),
        shape = RoundedCornerShape(18.dp),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("perf_accel_splits_card")
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Filled.Speed,
                    contentDescription = null,
                    tint = colors.accent,
                    modifier = Modifier.size(20.dp)
                )
                Text(
                    text = stringResource(R.string.perf_accel_splits),
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.textPrimary
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "METRIC",
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.textSecondary,
                    modifier = Modifier.weight(1.3f)
                )
                Text(
                    text = "TRIP BEST",
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.textSecondary,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = "ALL-TIME",
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.accent,
                    modifier = Modifier.weight(1f)
                )
            }

            HorizontalDivider(thickness = 1.dp, color = colors.divider)

            accelMetrics.forEachIndexed { idx, metric ->
                val tripBest = perf.tripBests[metric]
                val allTimeBest = perf.allTimeBests[metric]
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = metric.label,
                        style = MaterialTheme.typography.titleSmall,
                        color = colors.textPrimary,
                        modifier = Modifier.weight(1.3f)
                    )
                    Text(
                        text = tripBest?.formattedValue() ?: "--.--s",
                        fontFamily = MonoFontFamily,
                        fontWeight = FontWeight.SemiBold,
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (tripBest != null) colors.textPrimary else colors.textMuted,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = allTimeBest?.formattedValue() ?: "--.--s",
                        fontFamily = MonoFontFamily,
                        fontWeight = FontWeight.Bold,
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (allTimeBest != null) colors.accent else colors.textMuted,
                        modifier = Modifier.weight(1f)
                    )
                }
                if (idx < accelMetrics.lastIndex) {
                    HorizontalDivider(thickness = 1.dp, color = colors.divider.copy(alpha = 0.5f))
                }
            }
        }
    }
}

@Composable
private fun DistanceAndBrakingCard(perf: PerformanceSummaryState) {
    val colors = RadarTheme.colors
    val qmTrip = perf.tripBests[PerformanceMetricType.QUARTER_MILE]
    val qmAll = perf.allTimeBests[PerformanceMetricType.QUARTER_MILE]
    val brakeTrip = perf.tripBests[PerformanceMetricType.BRAKING_DISTANCE]
    val brakeAll = perf.allTimeBests[PerformanceMetricType.BRAKING_DISTANCE]

    Card(
        colors = CardDefaults.cardColors(containerColor = colors.card),
        border = BorderStroke(1.dp, colors.outline),
        shape = RoundedCornerShape(18.dp),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("perf_distance_braking_card")
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = stringResource(R.string.perf_distance_braking),
                style = MaterialTheme.typography.titleMedium,
                color = colors.textPrimary
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                MetricComparisonTile(
                    title = "Quarter Mile",
                    tripValue = qmTrip?.formattedValue() ?: "--.--s",
                    allTimeValue = qmAll?.formattedValue() ?: "--.--s",
                    modifier = Modifier.weight(1f)
                )
                MetricComparisonTile(
                    title = "Braking Distance",
                    tripValue = brakeTrip?.formattedValue() ?: "-- ft",
                    allTimeValue = brakeAll?.formattedValue() ?: "-- ft",
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
private fun MetricComparisonTile(
    title: String,
    tripValue: String,
    allTimeValue: String,
    modifier: Modifier = Modifier
) {
    val colors = RadarTheme.colors
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = colors.cardElevated,
        border = BorderStroke(1.dp, colors.outline),
        modifier = modifier
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = colors.textPrimary
            )
            Text(
                text = "Trip: $tripValue",
                fontFamily = MonoFontFamily,
                style = MaterialTheme.typography.bodySmall,
                color = colors.textSecondary
            )
            Text(
                text = "Best: $allTimeValue",
                fontFamily = MonoFontFamily,
                fontWeight = FontWeight.Bold,
                style = MaterialTheme.typography.bodyMedium,
                color = colors.accent
            )
        }
    }
}

@Composable
private fun RecentPerformanceRunRow(run: PerformanceRunRecord) {
    val colors = RadarTheme.colors
    val dateFmt = remember { SimpleDateFormat("MMM d • h:mm a", Locale.getDefault()) }
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = colors.card,
        border = BorderStroke(1.dp, colors.outline),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = run.metricType.label,
                    style = MaterialTheme.typography.titleSmall,
                    color = colors.textPrimary
                )
                Text(
                    text = "${dateFmt.format(Date(run.recordedAtMs))} • Peak ${run.peakSpeedMph.roundToInt()} mph",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textSecondary
                )
            }
            Text(
                text = run.formattedValue(),
                fontFamily = MonoFontFamily,
                fontWeight = FontWeight.Bold,
                style = MaterialTheme.typography.titleMedium,
                color = colors.accent
            )
        }
    }
}
