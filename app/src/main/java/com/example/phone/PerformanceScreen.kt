package com.example.phone

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.TrendingUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.state.PerformanceBenchmarkCategory
import com.example.state.PerformanceMetricType
import com.example.ui.theme.RadarTheme

/**
 * Dedicated top-level Performance Statistics & Telemetry dashboard for the Phone app.
 *
 * Syncs live with Settings' Imperial/Metric toggle and renders:
 * - Live Speed & Telemetry Source Priority badge (Uniden R8 Primary vs TomTom / GPS Fallback)
 * - All-Time Highlights (Best 0–60 mph / 0–100 km/h & Best 1/4 Mile / 400 m)
 * - Current Trip Best card with 1-tap Reset Trip and Clear All
 * - Standing Acceleration benchmarks (0–55/60/75/80/100 mph or 0–90/100/120/130/160 km/h)
 * - Rolling / Mid-Range benchmarks (5–60/15–35/20–50/30–60/40–70 mph or 8–100/25–55/30–80/50–100/65–115 km/h)
 * - Distance Runs with elapsed time + trap speed (1/8 mi / 200 m, 1/4 mi / 400 m, 500 m)
 * - 2-second hold-to-reset with OK confirmation on every recorded high score
 * - Collapsible Recent Runs section (collapsed by default)
 */
@Composable
fun PerformanceScreen(
    viewModel: RadarHudViewModel,
    isExpandedWidth: Boolean = false,
    modifier: Modifier = Modifier
) {
    val colors = RadarTheme.colors
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val useMetric = settings.useMetricUnits
    val perf by viewModel.performanceSummary.collectAsStateWithLifecycle()
    val speedMph by viewModel.currentSpeedMph.collectAsStateWithLifecycle()
    val speedLimitMph by viewModel.speedLimitMph.collectAsStateWithLifecycle()
    val speedSource by viewModel.speedSourceSnapshot.collectAsStateWithLifecycle()

    var showClearDialog by remember { mutableStateOf(false) }
    var pendingResetMetric by remember { mutableStateOf<PerformanceMetricType?>(null) }
    var recentRunsExpanded by remember { mutableStateOf(false) }

    val standingMetrics = remember(useMetric) {
        PerformanceMetricType.forCategoryAndUnits(PerformanceBenchmarkCategory.STANDING, useMetric)
    }
    val rollingMetrics = remember(useMetric) {
        PerformanceMetricType.forCategoryAndUnits(PerformanceBenchmarkCategory.ROLLING, useMetric)
    }
    val distanceMetrics = remember(useMetric) {
        PerformanceMetricType.forCategoryAndUnits(PerformanceBenchmarkCategory.DISTANCE, useMetric)
    }
    val visibleRecentRuns = remember(perf.recentRuns, useMetric) {
        perf.recentRuns.filter { it.metricType.matchesUnits(useMetric) }
    }

    if (showClearDialog) {
        AlertDialog(
            onDismissRequest = { showClearDialog = false },
            title = { Text(stringResource(R.string.perf_clear_all_title)) },
            text = { Text(stringResource(R.string.perf_clear_all_body)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        showClearDialog = false
                        viewModel.clearPerformanceRecords()
                    },
                    modifier = Modifier.testTag("perf_confirm_clear_button")
                ) {
                    Text(stringResource(R.string.perf_clear_records), color = colors.dangerAccent)
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearDialog = false }) {
                    Text(stringResource(R.string.perf_reset_cancel))
                }
            }
        )
    }

    val metricToReset = pendingResetMetric
    if (metricToReset != null) {
        AlertDialog(
            onDismissRequest = { pendingResetMetric = null },
            title = {
                Text(stringResource(R.string.perf_reset_metric_title, metricToReset.label))
            },
            text = {
                Text(stringResource(R.string.perf_reset_metric_body, metricToReset.label))
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingResetMetric = null
                        viewModel.resetPerformanceMetric(metricToReset)
                    },
                    modifier = Modifier.testTag("perf_reset_metric_ok_button")
                ) {
                    Text(stringResource(R.string.perf_reset_ok), color = colors.dangerAccent)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { pendingResetMetric = null },
                    modifier = Modifier.testTag("perf_reset_metric_cancel_button")
                ) {
                    Text(stringResource(R.string.perf_reset_cancel))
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
                            color = if (perf.isLaunchArmed) colors.accent else colors.textSecondary,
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
                    perf = perf,
                    useMetricUnits = useMetric
                )
            }

            item(key = "perf_all_time_hero") {
                AllTimeRecordsHeroCard(
                    perf = perf,
                    useMetricUnits = useMetric,
                    onRequestResetMetric = { pendingResetMetric = it }
                )
            }

            item(key = "perf_trip_best_card") {
                TripBestCard(
                    perf = perf,
                    useMetricUnits = useMetric,
                    onResetTrip = { viewModel.resetPerformanceTrip() },
                    onRequestClearAll = { showClearDialog = true }
                )
            }

            item(key = "perf_standing_accel") {
                BenchmarkCategoryCard(
                    title = stringResource(R.string.perf_standing_accel),
                    icon = Icons.Filled.Speed,
                    metrics = standingMetrics,
                    perf = perf,
                    useMetricUnits = useMetric,
                    showTrapSpeed = false,
                    onRequestResetMetric = { pendingResetMetric = it },
                    testTag = "perf_standing_card"
                )
            }

            item(key = "perf_rolling_accel") {
                BenchmarkCategoryCard(
                    title = stringResource(R.string.perf_rolling_accel),
                    icon = Icons.Filled.TrendingUp,
                    metrics = rollingMetrics,
                    perf = perf,
                    useMetricUnits = useMetric,
                    showTrapSpeed = false,
                    onRequestResetMetric = { pendingResetMetric = it },
                    testTag = "perf_rolling_card"
                )
            }

            item(key = "perf_distance_runs") {
                BenchmarkCategoryCard(
                    title = stringResource(R.string.perf_distance_runs),
                    icon = Icons.Filled.Flag,
                    metrics = distanceMetrics,
                    perf = perf,
                    useMetricUnits = useMetric,
                    showTrapSpeed = true,
                    onRequestResetMetric = { pendingResetMetric = it },
                    testTag = "perf_distance_card"
                )
            }

            item(key = "perf_recent_runs_collapsible") {
                CollapsibleRecentRunsCard(
                    runs = visibleRecentRuns,
                    useMetricUnits = useMetric,
                    expanded = recentRunsExpanded,
                    onToggleExpanded = { recentRunsExpanded = !recentRunsExpanded }
                )
            }
        }
    }
}
