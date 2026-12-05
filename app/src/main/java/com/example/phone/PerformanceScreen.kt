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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.TrendingUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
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
import com.example.state.PerformanceBenchmarkCategory
import com.example.state.PerformanceMetricType
import com.example.state.PerformanceRunRecord
import com.example.state.PerformanceSummaryState
import com.example.state.PerformanceVehicleFilter
import com.example.state.VehicleProfile
import com.example.state.VehicleProfileClassifier
import com.example.ui.theme.RadarTheme

private data class PendingPerformanceResetTarget(
    val metric: PerformanceMetricType,
    val vehicleId: String,
    val holderVehicleName: String,
    val isFromGlobalView: Boolean
)

/**
 * Pure helper constructing the ordered Performance screen vehicle filter dropdown options:
 * 1. [PerformanceVehicleFilter.Global] (saved Garage vehicles only)
 * 2. Every saved Garage vehicle in Garage sort order
 * 3. Any Guest vehicle that is currently connected or has recorded runs (excluded from Global)
 * 4. `Unassigned` whenever unassigned / pre-hotfix untagged runs exist (excluded from Global)
 */
internal fun buildPerformanceVehicleFilterOptions(
    vehicleProfiles: Map<String, VehicleProfile>,
    perf: PerformanceSummaryState,
    connectedVehicleId: String?
): List<PerformanceVehicleFilter> {
    val garageProfiles = VehicleProfileClassifier
        .orderedSectionProfiles(vehicleProfiles.values, isGuestSection = false)
        .filter { !it.isStandaloneDefault }
    val recordedIds = perf.recordedVehicleIds()
    val guestProfiles = VehicleProfileClassifier
        .orderedSectionProfiles(vehicleProfiles.values, isGuestSection = true)
        .filter { profile ->
            !profile.isStandaloneDefault &&
                (profile.id in recordedIds || profile.id == connectedVehicleId)
        }
    val hasUnassignedRuns = PerformanceRunRecord.UNASSIGNED_VEHICLE_ID in recordedIds

    return buildList {
        add(PerformanceVehicleFilter.Global)
        garageProfiles.forEach { profile ->
            add(
                PerformanceVehicleFilter.Vehicle(
                    vehicleId = profile.id,
                    displayName = profile.displayName,
                    isGuest = false,
                    isUnassigned = false
                )
            )
        }
        guestProfiles.forEach { profile ->
            add(
                PerformanceVehicleFilter.Vehicle(
                    vehicleId = profile.id,
                    displayName = profile.displayName,
                    isGuest = true,
                    isUnassigned = false
                )
            )
        }
        if (hasUnassignedRuns) {
            add(
                PerformanceVehicleFilter.Vehicle(
                    vehicleId = PerformanceRunRecord.UNASSIGNED_VEHICLE_ID,
                    displayName = PerformanceRunRecord.UNASSIGNED_VEHICLE_NAME,
                    isGuest = false,
                    isUnassigned = true
                )
            )
        }
    }
}

/**
 * Dedicated top-level Performance Statistics & Telemetry dashboard for the Phone app.
 *
 * Records both Imperial and rounded Metric benchmarks simultaneously in the background,
 * tags every run with the active vehicle, provides a compact vehicle filter dropdown paired
 * cleanly with the local in-tab Imperial / Metric display toggle, and scopes 2-second
 * hold-to-reset and Clear Records actions accurately per vehicle:
 * - Garage-only Global leaderboard (excludes temporary/Guest cars while preserving legacy untagged runs)
 * - In `"Global (All Vehicles)"`, hides any `"Current Vehicle"`, `"Active Vehicle"`, or connected-car
 *   banner/header—showing only the filter dropdown and local `Imperial / Metric` toggle at the top
 * - Renders a compact (`22dp`, `shrink-0`) top-down record-owner vehicle avatar next to each personal
 *   best in `"Global (All Vehicles)"`, resolved strictly from that winning record's `vehicleId`
 * - Includes the dual-unit `Accel-Brake (0–X–0)` benchmark group (`0–60–0`, `0–80–0`, `0–100–0 mph`
 *   and `0–100–0`, `0–130–0`, `0–160–0 km/h`) with `T_total` and `0–X` / `X–0` segment splits
 */
@Composable
fun PerformanceScreen(
    viewModel: RadarHudViewModel,
    isExpandedWidth: Boolean = false,
    modifier: Modifier = Modifier
) {
    val colors = RadarTheme.colors
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    var localUseMetricOverride by rememberSaveable { mutableStateOf<Boolean?>(null) }
    val useMetric = localUseMetricOverride ?: settings.useMetricUnits
    val rawPerf by viewModel.performanceSummary.collectAsStateWithLifecycle()
    val vehicleProfiles by viewModel.vehicleProfiles.collectAsStateWithLifecycle()
    val activeVehicleProfile by viewModel.activeVehicleProfile.collectAsStateWithLifecycle()
    val connectedVehicleIdentity by viewModel.connectedVehicleIdentity.collectAsStateWithLifecycle()
    val ambientWeather by viewModel.ambientWeather.collectAsStateWithLifecycle()
    val speedMph by viewModel.currentSpeedMph.collectAsStateWithLifecycle()
    val speedLimitMph by viewModel.speedLimitMph.collectAsStateWithLifecycle()
    val speedSource by viewModel.speedSourceSnapshot.collectAsStateWithLifecycle()

    val liveConnectedVehicleId = remember(connectedVehicleIdentity, activeVehicleProfile) {
        if (connectedVehicleIdentity != null && !activeVehicleProfile.isStandaloneDefault) {
            activeVehicleProfile.id
        } else {
            null
        }
    }
    var manualFilterKey by rememberSaveable { mutableStateOf<String?>(null) }
    var lastObservedConnectedId by rememberSaveable { mutableStateOf(liveConnectedVehicleId) }
    LaunchedEffect(liveConnectedVehicleId) {
        if (liveConnectedVehicleId != lastObservedConnectedId) {
            lastObservedConnectedId = liveConnectedVehicleId
            manualFilterKey = null
        }
    }

    val garageVehicleIds = remember(vehicleProfiles) {
        vehicleProfiles.values
            .filter { !it.isRentalGuest && !it.isStandaloneDefault }
            .map { it.id }
            .toSet()
    }
    val vehicleNamesById = remember(vehicleProfiles) {
        vehicleProfiles.mapValues { it.value.displayName }
    }
    val filterOptions = remember(vehicleProfiles, rawPerf, liveConnectedVehicleId) {
        buildPerformanceVehicleFilterOptions(
            vehicleProfiles = vehicleProfiles,
            perf = rawPerf,
            connectedVehicleId = liveConnectedVehicleId
        )
    }
    val effectiveFilterKey = manualFilterKey ?: liveConnectedVehicleId ?: PerformanceVehicleFilter.GLOBAL_KEY
    val activeFilter = remember(filterOptions, effectiveFilterKey) {
        filterOptions.firstOrNull { it.filterKey == effectiveFilterKey }
            ?: PerformanceVehicleFilter.Global
    }
    val perf = remember(rawPerf, activeFilter, garageVehicleIds) {
        rawPerf.projectedForFilter(
            filter = activeFilter,
            garageVehicleIds = garageVehicleIds
        )
    }
    val isGlobalView = activeFilter is PerformanceVehicleFilter.Global

    var showClearDialog by remember { mutableStateOf(false) }
    var pendingResetTarget by remember { mutableStateOf<PendingPerformanceResetTarget?>(null) }
    var recentRunsExpanded by remember { mutableStateOf(false) }

    val standingMetrics = remember(useMetric) {
        PerformanceMetricType.forCategoryAndUnits(PerformanceBenchmarkCategory.STANDING, useMetric)
    }
    val rollingMetrics = remember(useMetric) {
        PerformanceMetricType.forCategoryAndUnits(PerformanceBenchmarkCategory.ROLLING, useMetric)
    }
    val accelBrakeMetrics = remember(useMetric) {
        PerformanceMetricType.forCategoryAndUnits(PerformanceBenchmarkCategory.ACCEL_BRAKE, useMetric)
    }
    val distanceMetrics = remember(useMetric) {
        PerformanceMetricType.forCategoryAndUnits(PerformanceBenchmarkCategory.DISTANCE, useMetric)
    }
    val visibleRecentRuns = remember(perf.recentRuns, useMetric) {
        perf.recentRuns.filter { it.metricType.matchesUnits(useMetric) }
    }

    val requestResetForMetric: (PerformanceMetricType) -> Unit = { metric ->
        val record = perf.allTimeBests[metric] ?: perf.tripBests[metric]
        when (val filter = activeFilter) {
            is PerformanceVehicleFilter.Vehicle -> {
                pendingResetTarget = PendingPerformanceResetTarget(
                    metric = metric,
                    vehicleId = filter.vehicleId,
                    holderVehicleName = filter.displayName,
                    isFromGlobalView = false
                )
            }
            PerformanceVehicleFilter.Global -> {
                if (record != null) {
                    pendingResetTarget = PendingPerformanceResetTarget(
                        metric = metric,
                        vehicleId = record.vehicleId,
                        holderVehicleName = record.resolvedVehicleDisplayName(vehicleNamesById),
                        isFromGlobalView = true
                    )
                }
            }
        }
    }

    if (showClearDialog) {
        val vehicleFilter = activeFilter as? PerformanceVehicleFilter.Vehicle
        val clearTitle = if (vehicleFilter != null) {
            stringResource(R.string.perf_clear_vehicle_title, vehicleFilter.displayName)
        } else {
            stringResource(R.string.perf_clear_global_title)
        }
        val clearBody = if (vehicleFilter != null) {
            stringResource(R.string.perf_clear_vehicle_body, vehicleFilter.displayName)
        } else {
            stringResource(R.string.perf_clear_global_body)
        }
        AlertDialog(
            onDismissRequest = { showClearDialog = false },
            title = { Text(clearTitle) },
            text = { Text(clearBody) },
            confirmButton = {
                TextButton(
                    onClick = {
                        showClearDialog = false
                        val targetIds = if (vehicleFilter != null) {
                            setOf(vehicleFilter.vehicleId)
                        } else {
                            garageVehicleIds + PerformanceRunRecord.UNASSIGNED_VEHICLE_ID
                        }
                        viewModel.clearPerformanceRecords(vehicleIds = targetIds)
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

    val resetTarget = pendingResetTarget
    if (resetTarget != null) {
        val dialogTitle = stringResource(
            R.string.perf_reset_metric_vehicle_title,
            resetTarget.metric.label,
            resetTarget.holderVehicleName
        )
        val dialogBody = if (resetTarget.isFromGlobalView) {
            stringResource(
                R.string.perf_reset_metric_global_body,
                resetTarget.metric.label,
                resetTarget.holderVehicleName
            )
        } else {
            stringResource(
                R.string.perf_reset_metric_vehicle_body,
                resetTarget.metric.label,
                resetTarget.holderVehicleName
            )
        }
        AlertDialog(
            onDismissRequest = { pendingResetTarget = null },
            title = { Text(dialogTitle) },
            text = { Text(dialogBody) },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingResetTarget = null
                        viewModel.resetPerformanceMetric(
                            metricType = resetTarget.metric,
                            vehicleId = resetTarget.vehicleId
                        )
                    },
                    modifier = Modifier.testTag("perf_reset_metric_ok_button")
                ) {
                    Text(stringResource(R.string.perf_reset_ok), color = colors.dangerAccent)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { pendingResetTarget = null },
                    modifier = Modifier.testTag("perf_reset_metric_cancel_button")
                ) {
                    Text(stringResource(R.string.perf_reset_cancel))
                }
            }
        )
    }

    BoxWithConstraints(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter
    ) {
        val isSplitColumnLayout = isExpandedWidth || maxWidth >= 600.dp

        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .then(if (isSplitColumnLayout) Modifier.widthIn(max = 980.dp) else Modifier)
                .testTag("performance_screen_list"),
            contentPadding = PaddingValues(start = 16.dp, top = 12.dp, end = 16.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item(key = "perf_filter_and_units_controls") {
                PerformanceFilterAndUnitsBar(
                    activeFilter = activeFilter,
                    filterOptions = filterOptions,
                    onSelectFilter = { chosen -> manualFilterKey = chosen.filterKey },
                    useMetric = useMetric,
                    onSelectUnits = { isMetric -> localUseMetricOverride = isMetric }
                )
            }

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
                            text = perf.liveRunStatusForUnits(useMetric),
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontFeatureSettings = TABULAR_NUMS_FEATURE
                            ),
                            color = if (perf.isLaunchArmed) colors.accent else colors.textSecondary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.testTag("perf_live_status_text")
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
                    onRequestResetMetric = requestResetForMetric,
                    showVehicleAttribution = isGlobalView,
                    vehicleNamesById = vehicleNamesById,
                    vehicleProfiles = vehicleProfiles,
                    ambientWeather = ambientWeather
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

            if (isSplitColumnLayout) {
                item(key = "perf_split_row_standing_rolling") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.Top
                    ) {
                        Box(modifier = Modifier.weight(1f)) {
                            BenchmarkCategoryCard(
                                title = stringResource(R.string.perf_standing_accel),
                                icon = Icons.Filled.Speed,
                                metrics = standingMetrics,
                                perf = perf,
                                useMetricUnits = useMetric,
                                showTrapSpeed = false,
                                onRequestResetMetric = requestResetForMetric,
                                testTag = "perf_standing_card",
                                showVehicleAttribution = isGlobalView,
                                vehicleNamesById = vehicleNamesById,
                                vehicleProfiles = vehicleProfiles,
                                ambientWeather = ambientWeather
                            )
                        }
                        Box(modifier = Modifier.weight(1f)) {
                            BenchmarkCategoryCard(
                                title = stringResource(R.string.perf_rolling_accel),
                                icon = Icons.Filled.TrendingUp,
                                metrics = rollingMetrics,
                                perf = perf,
                                useMetricUnits = useMetric,
                                showTrapSpeed = false,
                                onRequestResetMetric = requestResetForMetric,
                                testTag = "perf_rolling_card",
                                showVehicleAttribution = isGlobalView,
                                vehicleNamesById = vehicleNamesById,
                                vehicleProfiles = vehicleProfiles,
                                ambientWeather = ambientWeather
                            )
                        }
                    }
                }
                item(key = "perf_split_row_accel_brake_distance") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.Top
                    ) {
                        Box(modifier = Modifier.weight(1f)) {
                            BenchmarkCategoryCard(
                                title = stringResource(R.string.perf_accel_brake),
                                icon = Icons.Filled.SwapHoriz,
                                metrics = accelBrakeMetrics,
                                perf = perf,
                                useMetricUnits = useMetric,
                                showTrapSpeed = false,
                                onRequestResetMetric = requestResetForMetric,
                                testTag = "perf_accel_brake_card",
                                showVehicleAttribution = isGlobalView,
                                vehicleNamesById = vehicleNamesById,
                                vehicleProfiles = vehicleProfiles,
                                ambientWeather = ambientWeather
                            )
                        }
                        Box(modifier = Modifier.weight(1f)) {
                            BenchmarkCategoryCard(
                                title = stringResource(R.string.perf_distance_runs),
                                icon = Icons.Filled.Flag,
                                metrics = distanceMetrics,
                                perf = perf,
                                useMetricUnits = useMetric,
                                showTrapSpeed = true,
                                onRequestResetMetric = requestResetForMetric,
                                testTag = "perf_distance_card",
                                showVehicleAttribution = isGlobalView,
                                vehicleNamesById = vehicleNamesById,
                                vehicleProfiles = vehicleProfiles,
                                ambientWeather = ambientWeather
                            )
                        }
                    }
                }
            } else {
                item(key = "perf_standing_accel") {
                    BenchmarkCategoryCard(
                        title = stringResource(R.string.perf_standing_accel),
                        icon = Icons.Filled.Speed,
                        metrics = standingMetrics,
                        perf = perf,
                        useMetricUnits = useMetric,
                        showTrapSpeed = false,
                        onRequestResetMetric = requestResetForMetric,
                        testTag = "perf_standing_card",
                        showVehicleAttribution = isGlobalView,
                        vehicleNamesById = vehicleNamesById,
                        vehicleProfiles = vehicleProfiles,
                        ambientWeather = ambientWeather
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
                        onRequestResetMetric = requestResetForMetric,
                        testTag = "perf_rolling_card",
                        showVehicleAttribution = isGlobalView,
                        vehicleNamesById = vehicleNamesById,
                        vehicleProfiles = vehicleProfiles,
                        ambientWeather = ambientWeather
                    )
                }

                item(key = "perf_accel_brake") {
                    BenchmarkCategoryCard(
                        title = stringResource(R.string.perf_accel_brake),
                        icon = Icons.Filled.SwapHoriz,
                        metrics = accelBrakeMetrics,
                        perf = perf,
                        useMetricUnits = useMetric,
                        showTrapSpeed = false,
                        onRequestResetMetric = requestResetForMetric,
                        testTag = "perf_accel_brake_card",
                        showVehicleAttribution = isGlobalView,
                        vehicleNamesById = vehicleNamesById,
                        vehicleProfiles = vehicleProfiles,
                        ambientWeather = ambientWeather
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
                        onRequestResetMetric = requestResetForMetric,
                        testTag = "perf_distance_card",
                        showVehicleAttribution = isGlobalView,
                        vehicleNamesById = vehicleNamesById,
                        vehicleProfiles = vehicleProfiles,
                        ambientWeather = ambientWeather
                    )
                }
            }

            item(key = "perf_recent_runs_collapsible") {
                CollapsibleRecentRunsCard(
                    runs = visibleRecentRuns,
                    useMetricUnits = useMetric,
                    expanded = recentRunsExpanded,
                    onToggleExpanded = { recentRunsExpanded = !recentRunsExpanded },
                    showVehicleAttribution = isGlobalView,
                    vehicleNamesById = vehicleNamesById,
                    vehicleProfiles = vehicleProfiles,
                    ambientWeather = ambientWeather
                )
            }
        }
    }
}

@Composable
private fun PerformanceFilterAndUnitsBar(
    activeFilter: PerformanceVehicleFilter,
    filterOptions: List<PerformanceVehicleFilter>,
    onSelectFilter: (PerformanceVehicleFilter) -> Unit,
    useMetric: Boolean,
    onSelectUnits: (Boolean) -> Unit
) {
    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val sideBySide = maxWidth >= 420.dp
        if (sideBySide) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                PerformanceVehicleFilterDropdown(
                    activeFilter = activeFilter,
                    filterOptions = filterOptions,
                    onSelectFilter = onSelectFilter,
                    modifier = Modifier.weight(1.3f)
                )
                PerformanceUnitsToggleRow(
                    useMetric = useMetric,
                    onSelectUnits = onSelectUnits,
                    modifier = Modifier.weight(1f)
                )
            }
        } else {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                PerformanceVehicleFilterDropdown(
                    activeFilter = activeFilter,
                    filterOptions = filterOptions,
                    onSelectFilter = onSelectFilter,
                    modifier = Modifier.fillMaxWidth()
                )
                PerformanceUnitsToggleRow(
                    useMetric = useMetric,
                    onSelectUnits = onSelectUnits,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }
}

@Composable
private fun PerformanceVehicleFilterDropdown(
    activeFilter: PerformanceVehicleFilter,
    filterOptions: List<PerformanceVehicleFilter>,
    onSelectFilter: (PerformanceVehicleFilter) -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = RadarTheme.colors
    var expanded by remember { mutableStateOf(false) }
    val globalLabel = stringResource(R.string.perf_filter_global)
    val guestBadge = stringResource(R.string.perf_filter_guest_badge)
    val selectedLabel = when (activeFilter) {
        PerformanceVehicleFilter.Global -> globalLabel
        is PerformanceVehicleFilter.Vehicle -> if (activeFilter.isGuest) {
            "${activeFilter.displayName} ($guestBadge)"
        } else {
            activeFilter.displayName
        }
    }

    Box(modifier = modifier) {
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = colors.card,
            border = BorderStroke(1.dp, colors.accent.copy(alpha = 0.45f)),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clickable { expanded = true }
                .testTag("perf_vehicle_filter_dropdown")
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = if (activeFilter is PerformanceVehicleFilter.Global) {
                            Icons.Filled.Public
                        } else {
                            Icons.Filled.DirectionsCar
                        },
                        contentDescription = stringResource(R.string.perf_filter_vehicle_cd),
                        tint = colors.accent,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = selectedLabel,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.textPrimary,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Icon(
                    imageVector = Icons.Filled.ArrowDropDown,
                    contentDescription = null,
                    tint = colors.textSecondary,
                    modifier = Modifier.size(20.dp)
                )
            }
        }

        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            modifier = Modifier.testTag("perf_vehicle_filter_menu")
        ) {
            filterOptions.forEachIndexed { index, option ->
                val isSelected = option.filterKey == activeFilter.filterKey
                val isFirstGuestOrUnassigned = index > 0 &&
                    option is PerformanceVehicleFilter.Vehicle &&
                    (option.isGuest || option.isUnassigned) &&
                    filterOptions[index - 1].let { prev ->
                        prev is PerformanceVehicleFilter.Global ||
                            (prev is PerformanceVehicleFilter.Vehicle && !prev.isGuest && !prev.isUnassigned)
                    }
                if (isFirstGuestOrUnassigned) {
                    HorizontalDivider(thickness = 1.dp, color = colors.divider)
                }
                val optionTitle = when (option) {
                    PerformanceVehicleFilter.Global -> globalLabel
                    is PerformanceVehicleFilter.Vehicle -> option.displayName
                }
                val optionBadge = when {
                    option is PerformanceVehicleFilter.Global -> stringResource(R.string.perf_filter_garage_only_note)
                    option is PerformanceVehicleFilter.Vehicle && option.isGuest -> guestBadge
                    else -> null
                }
                DropdownMenuItem(
                    text = {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = optionTitle,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (isSelected) colors.accent else colors.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (optionBadge != null) {
                                Text(
                                    text = optionBadge,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.textMuted,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }
                    },
                    leadingIcon = {
                        Icon(
                            imageVector = if (option is PerformanceVehicleFilter.Global) {
                                Icons.Filled.Public
                            } else {
                                Icons.Filled.DirectionsCar
                            },
                            contentDescription = null,
                            tint = if (isSelected) colors.accent else colors.textSecondary,
                            modifier = Modifier.size(18.dp)
                        )
                    },
                    trailingIcon = if (isSelected) {
                        {
                            Icon(
                                imageVector = Icons.Filled.Check,
                                contentDescription = null,
                                tint = colors.accent,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    } else {
                        null
                    },
                    onClick = {
                        expanded = false
                        onSelectFilter(option)
                    },
                    modifier = Modifier.testTag("perf_vehicle_filter_option_${option.filterKey}")
                )
            }
        }
    }
}

@Composable
private fun PerformanceUnitsToggleRow(
    useMetric: Boolean,
    onSelectUnits: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = RadarTheme.colors
    Row(
        modifier = modifier.testTag("perf_units_toggle_row"),
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        val unitOptions = listOf(
            false to stringResource(R.string.units_imperial_label),
            true to stringResource(R.string.units_metric_label)
        )
        unitOptions.forEach { (isMetricOption, label) ->
            val selected = useMetric == isMetricOption
            val tag = if (isMetricOption) "perf_units_metric" else "perf_units_imperial"
            if (selected) {
                Button(
                    onClick = { onSelectUnits(isMetricOption) },
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag(tag),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.accent,
                        contentColor = if (colors.isDark) colors.canvas else colors.onDanger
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
                    onClick = { onSelectUnits(isMetricOption) },
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag(tag),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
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
