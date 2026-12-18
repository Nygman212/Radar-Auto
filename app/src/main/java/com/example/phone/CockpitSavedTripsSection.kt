package com.example.phone

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material.icons.filled.Terrain
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.service.TelemetryExportFormat
import com.example.service.TelemetryLogExporter
import com.example.state.RadarAppState
import com.example.state.TimeDisplayFormatter
import com.example.state.TripSummary
import com.example.trip.TripSummaryStore
import com.example.ui.theme.MonoFontFamily
import com.example.ui.theme.RadarTheme
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

private val SAVED_TRIP_COMPACT_DATE_FMT: DateTimeFormatter =
    DateTimeFormatter.ofPattern("MMM d", Locale.US)

private val SAVED_TRIP_DETAIL_DATE_FMT: DateTimeFormatter =
    DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.US)

/**
 * Pure-JVM compact Saved Trip timestamp formatter honoring [use24HourTime] via
 * [TimeDisplayFormatter] (e.g. `Dec 18, 6:54p` in 12h or `Dec 18, 18:54` in 24h).
 */
internal fun formatSavedTripCompactTimestamp(
    epochMillis: Long,
    use24HourTime: Boolean,
    zoneId: ZoneId = ZoneId.systemDefault(),
    locale: Locale = Locale.US
): String {
    val dateFormatter = if (locale == Locale.US) {
        SAVED_TRIP_COMPACT_DATE_FMT
    } else {
        DateTimeFormatter.ofPattern("MMM d", locale)
    }
    val datePart = Instant.ofEpochMilli(epochMillis).atZone(zoneId).format(dateFormatter)
    val clockPart = TimeDisplayFormatter.formatClockTimePlain(
        epochMillis = epochMillis,
        use24HourTime = use24HourTime,
        zoneId = zoneId
    )
    return "$datePart, $clockPart"
}

/**
 * Pure-JVM detailed Saved Trip timestamp formatter honoring [use24HourTime] via
 * [TimeDisplayFormatter] (e.g. `Dec 18, 2026 • 6:54p` in 12h or `Dec 18, 2026 • 18:54` in 24h).
 */
internal fun formatSavedTripDetailTimestamp(
    epochMillis: Long,
    use24HourTime: Boolean,
    zoneId: ZoneId = ZoneId.systemDefault(),
    locale: Locale = Locale.US
): String {
    val dateFormatter = if (locale == Locale.US) {
        SAVED_TRIP_DETAIL_DATE_FMT
    } else {
        DateTimeFormatter.ofPattern("MMM d, yyyy", locale)
    }
    val datePart = Instant.ofEpochMilli(epochMillis).atZone(zoneId).format(dateFormatter)
    val clockPart = TimeDisplayFormatter.formatClockTimePlain(
        epochMillis = epochMillis,
        use24HourTime = use24HourTime,
        zoneId = zoneId
    )
    return "$datePart • $clockPart"
}

private data class TripSafExportRequest(
    val fileName: String,
    val mimeType: String
)

private class CreateTripDocumentContract : ActivityResultContract<TripSafExportRequest, Uri?>() {
    override fun createIntent(context: Context, input: TripSafExportRequest): Intent {
        return Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = input.mimeType
            putExtra(Intent.EXTRA_TITLE, input.fileName)
        }
    }

    override fun parseResult(resultCode: Int, intent: Intent?): Uri? {
        if (resultCode != Activity.RESULT_OK) return null
        return intent?.data
    }
}

private data class PendingTripExport(
    val trip: TripSummary,
    val format: TelemetryExportFormat
)

/**
 * Collapsible Saved Trips section mounted on the Cockpit tab (collapsed by default).
 * Lists all stored trips (up to 30 FIFO, with up to 5 pinned trips protected from auto-eviction)
 * with collision-free headers, vehicle & duration metadata, tap-to-expand inline details
 * (alert breakdown, start/end timestamps, Phase 5 G-force peak & elevation gain/loss),
 * theme-skinned Pin / Star toggle, single-trip delete, and Play-compliant CSV/JSON export
 * via FileProvider Share Sheet or Storage Access Framework (`ACTION_CREATE_DOCUMENT`).
 */
@Composable
internal fun CockpitSavedTripsSection(
    viewModel: RadarHudViewModel,
    useMetricUnits: Boolean,
    modifier: Modifier = Modifier
) {
    val colors = RadarTheme.colors
    val context = LocalContext.current
    val rawTrips by viewModel.tripHistory.collectAsStateWithLifecycle()
    val activeVehicleProfile by viewModel.activeVehicleProfile.collectAsStateWithLifecycle()
    val carHardwareIsElectric by RadarAppState.carHardwareIsElectric.collectAsStateWithLifecycle()
    val appSettings by RadarAppState.settings.collectAsStateWithLifecycle()
    val use24HourTime = appSettings.use24HourTime
    val isActiveVehicleEv = remember(activeVehicleProfile, carHardwareIsElectric) {
        activeVehicleProfile.isResolvedElectricVehicle(carHardwareIsElectric)
    }
    val trips = remember(rawTrips) {
        val (pinned, unpinned) = rawTrips.partition { it.isPinned }
        pinned.sortedByDescending { it.endedAtMs } + unpinned.sortedByDescending { it.endedAtMs }
    }
    val pinnedCount = remember(trips) { trips.count { it.isPinned } }
    val unpinnedCount = trips.size - pinnedCount

    var expandedTripId by rememberSaveable { mutableStateOf<String?>(null) }
    var confirmDeleteTrip by remember { mutableStateOf<TripSummary?>(null) }
    var confirmClearAll by remember { mutableStateOf(false) }
    var exportChoiceDialog by remember { mutableStateOf<PendingTripExport?>(null) }
    var pendingSafExport by remember { mutableStateOf<PendingTripExport?>(null) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var isErrorStatus by remember { mutableStateOf(false) }

    val safLauncher = rememberLauncherForActivityResult(
        contract = CreateTripDocumentContract()
    ) { uri ->
        val pending = pendingSafExport
        pendingSafExport = null
        if (uri == null || pending == null) return@rememberLauncherForActivityResult
        isErrorStatus = false
        statusMessage = "Saving ${pending.format.label}..."
        viewModel.saveTripSummaryToSafUri(
            uri = uri,
            trip = pending.trip,
            format = pending.format
        ) { result ->
            result.fold(
                onSuccess = { msg ->
                    isErrorStatus = false
                    statusMessage = msg
                },
                onFailure = { err ->
                    isErrorStatus = true
                    statusMessage = "Export failed: ${err.localizedMessage ?: "unknown error"}"
                }
            )
        }
    }

    val subtitle = if (trips.isEmpty()) {
        "No trips recorded yet"
    } else {
        val latest = trips.maxByOrNull { it.endedAtMs } ?: trips.first()
        val pinnedSuffix = if (pinnedCount > 0) " • Pinned $pinnedCount/${TripSummaryStore.MAX_PINNED_TRIPS}" else ""
        "${trips.size} saved$pinnedSuffix • Latest: ${latest.displayVehicleName} (${latest.formatDurationCompact()})"
    }

    val badgeText = if (pinnedCount > 0) {
        "${trips.size} • Pinned $pinnedCount/${TripSummaryStore.MAX_PINNED_TRIPS}"
    } else {
        "${trips.size}"
    }

    CollapsibleSectionCard(
        title = stringResource(R.string.cockpit_saved_trips_title),
        subtitle = subtitle,
        icon = Icons.Default.History,
        badgeText = badgeText,
        badgeColor = if (trips.isNotEmpty()) colors.accentContainer else colors.cardElevated,
        badgeContentColor = if (trips.isNotEmpty()) colors.onAccentContainer else colors.textSecondary,
        initiallyExpanded = false,
        testTag = "cockpit_saved_trips_section",
        modifier = modifier
    ) {
        if (trips.isEmpty()) {
            Text(
                text = stringResource(R.string.cockpit_saved_trips_empty),
                style = MaterialTheme.typography.bodySmall,
                color = colors.textSecondary,
                modifier = Modifier.testTag("cockpit_saved_trips_empty_text")
            )
        } else {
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
                    Text(
                        text = "${trips.size}/${TripSummaryStore.MAX_SAVED_TRIPS} saved • Tap a card for details",
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (pinnedCount > 0) {
                        Surface(
                            color = colors.accentContainer,
                            shape = RoundedCornerShape(8.dp),
                            border = BorderStroke(1.dp, colors.accent.copy(alpha = 0.6f)),
                            modifier = Modifier.testTag("cockpit_saved_trips_pinned_badge")
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.PushPin,
                                    contentDescription = null,
                                    tint = colors.accent,
                                    modifier = Modifier.size(12.dp)
                                )
                                Text(
                                    text = "Pinned $pinnedCount/${TripSummaryStore.MAX_PINNED_TRIPS}",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontFamily = MonoFontFamily,
                                    color = colors.onAccentContainer,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }
                    }
                }
                TextButton(
                    onClick = { confirmClearAll = true },
                    enabled = unpinnedCount > 0,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("cockpit_saved_trips_clear_all_button")
                ) {
                    Text(
                        text = stringResource(R.string.cockpit_saved_trips_clear_all),
                        color = if (unpinnedCount > 0) colors.dangerAccent else colors.textSecondary.copy(alpha = 0.5f),
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }

            if (!statusMessage.isNullOrBlank()) {
                Text(
                    text = statusMessage!!,
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = MonoFontFamily,
                    color = if (isErrorStatus) colors.dangerAccent else colors.successAccent,
                    modifier = Modifier.testTag("cockpit_saved_trips_status")
                )
            }

            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                trips.forEach { trip ->
                    val isExpanded = expandedTripId == trip.id
                    SavedTripExpandableCard(
                        trip = trip,
                        isExpanded = isExpanded,
                        useMetricUnits = useMetricUnits,
                        isActiveVehicleEv = isActiveVehicleEv,
                        compactDateText = formatSavedTripCompactTimestamp(
                            epochMillis = trip.endedAtMs,
                            use24HourTime = use24HourTime,
                            locale = Locale.getDefault()
                        ),
                        startDateText = formatSavedTripDetailTimestamp(
                            epochMillis = trip.startedAtMs,
                            use24HourTime = use24HourTime,
                            locale = Locale.getDefault()
                        ),
                        endDateText = formatSavedTripDetailTimestamp(
                            epochMillis = trip.endedAtMs,
                            use24HourTime = use24HourTime,
                            locale = Locale.getDefault()
                        ),
                        onToggleExpand = {
                            expandedTripId = if (isExpanded) null else trip.id
                        },
                        onTogglePin = {
                            viewModel.toggleTripPinned(trip.id) { result ->
                                result.fold(
                                    onSuccess = { nowPinned ->
                                        isErrorStatus = false
                                        statusMessage = if (nowPinned) {
                                            "Trip pinned (${pinnedCount + 1}/${TripSummaryStore.MAX_PINNED_TRIPS})"
                                        } else {
                                            "Trip unpinned"
                                        }
                                    },
                                    onFailure = { err ->
                                        isErrorStatus = true
                                        statusMessage = err.message ?: TripSummaryStore.MAX_PINNED_REACHED_MESSAGE
                                    }
                                )
                            }
                        },
                        onRequestExport = { format ->
                            exportChoiceDialog = PendingTripExport(trip = trip, format = format)
                        },
                        onRequestDelete = {
                            confirmDeleteTrip = trip
                        }
                    )
                }
            }
        }
    }

    // Export choice dialog: Share via FileProvider vs. Save to Files via SAF
    exportChoiceDialog?.let { pending ->
        AlertDialog(
            onDismissRequest = { exportChoiceDialog = null },
            title = {
                Text(
                    text = stringResource(
                        R.string.cockpit_saved_trip_export_dialog_title,
                        pending.format.label
                    )
                )
            },
            text = {
                Text(text = stringResource(R.string.cockpit_saved_trip_export_dialog_body))
            },
            confirmButton = {
                Button(
                    onClick = {
                        exportChoiceDialog = null
                        isErrorStatus = false
                        statusMessage = "Preparing ${pending.format.label} share..."
                        viewModel.shareTripSummary(
                            activityContext = context,
                            trip = pending.trip,
                            format = pending.format
                        ) { result ->
                            result.fold(
                                onSuccess = { msg ->
                                    isErrorStatus = false
                                    statusMessage = msg
                                },
                                onFailure = { err ->
                                    isErrorStatus = true
                                    statusMessage = "Share failed: ${err.localizedMessage ?: "unknown error"}"
                                }
                            )
                        }
                    },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("trip_export_share_confirm_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Share,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(stringResource(R.string.cockpit_saved_trip_export_share))
                }
            },
            dismissButton = {
                OutlinedButton(
                    onClick = {
                        exportChoiceDialog = null
                        pendingSafExport = pending
                        val suggestedName = TelemetryLogExporter.buildTripExportFilename(
                            trip = pending.trip,
                            format = pending.format
                        )
                        safLauncher.launch(
                            TripSafExportRequest(
                                fileName = suggestedName,
                                mimeType = pending.format.mimeType
                            )
                        )
                    },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("trip_export_saf_confirm_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Download,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(stringResource(R.string.cockpit_saved_trip_export_save))
                }
            }
        )
    }

    // Single-trip delete confirmation dialog
    confirmDeleteTrip?.let { trip ->
        val tripTitle = trip.destinationName?.takeIf { it.isNotBlank() }
            ?: stringResource(R.string.cockpit_saved_trip_default_title)
        AlertDialog(
            onDismissRequest = { confirmDeleteTrip = null },
            title = { Text(stringResource(R.string.cockpit_saved_trip_delete_confirm_title)) },
            text = {
                Text(stringResource(R.string.cockpit_saved_trip_delete_confirm_body, tripTitle))
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (expandedTripId == trip.id) {
                            expandedTripId = null
                        }
                        viewModel.deleteTrip(trip.id)
                        confirmDeleteTrip = null
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.dangerBg,
                        contentColor = colors.onDanger
                    ),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("trip_delete_confirm_button")
                ) {
                    Text(stringResource(R.string.cockpit_saved_trip_delete))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { confirmDeleteTrip = null },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.garage_passenger_prompt_cancel))
                }
            }
        )
    }

    // Clear unpinned trips confirmation dialog (pinned trips are preserved)
    if (confirmClearAll) {
        val confirmBody = if (pinnedCount > 0) {
            "Clear $unpinnedCount unpinned saved ${if (unpinnedCount == 1) "trip" else "trips"}? Your $pinnedCount pinned ${if (pinnedCount == 1) "trip" else "trips"} will be preserved."
        } else {
            stringResource(R.string.cockpit_saved_trips_clear_confirm_body, trips.size)
        }
        AlertDialog(
            onDismissRequest = { confirmClearAll = false },
            title = { Text(stringResource(R.string.cockpit_saved_trips_clear_confirm_title)) },
            text = {
                Text(confirmBody)
            },
            confirmButton = {
                Button(
                    onClick = {
                        expandedTripId = null
                        viewModel.clearTripHistory()
                        confirmClearAll = false
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.dangerBg,
                        contentColor = colors.onDanger
                    ),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("cockpit_saved_trips_clear_all_confirm_button")
                ) {
                    Text(stringResource(R.string.cockpit_saved_trips_clear_all))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { confirmClearAll = false },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.garage_passenger_prompt_cancel))
                }
            }
        )
    }
}

@Composable
private fun SavedTripExpandableCard(
    trip: TripSummary,
    isExpanded: Boolean,
    useMetricUnits: Boolean,
    isActiveVehicleEv: Boolean,
    compactDateText: String,
    startDateText: String,
    endDateText: String,
    onToggleExpand: () -> Unit,
    onTogglePin: () -> Unit,
    onRequestExport: (TelemetryExportFormat) -> Unit,
    onRequestDelete: () -> Unit
) {
    val colors = RadarTheme.colors
    val chevronRotation by animateFloatAsState(
        targetValue = if (isExpanded) 180f else 0f,
        animationSpec = tween(durationMillis = 180),
        label = "tripChevronRotation"
    )
    val defaultTitle = stringResource(R.string.cockpit_saved_trip_default_title)
    val tripTitle = trip.destinationName?.takeIf { it.isNotBlank() } ?: defaultTitle

    val distText = if (useMetricUnits) {
        String.format(Locale.US, "%.1f km", trip.distanceMiles * 1.609344)
    } else {
        String.format(Locale.US, "%.1f mi", trip.distanceMiles)
    }
    val avgSpeed = if (useMetricUnits) (trip.averageSpeedMph * 1.609344).roundToInt() else trip.averageSpeedMph.roundToInt()
    val maxSpeed = if (useMetricUnits) (trip.maxSpeedMph * 1.609344).roundToInt() else trip.maxSpeedMph.roundToInt()
    val speedUnit = if (useMetricUnits) "km/h" else "mph"

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = colors.cardElevated,
        border = BorderStroke(
            width = 1.dp,
            color = when {
                isExpanded -> colors.accent.copy(alpha = 0.65f)
                trip.isPinned -> colors.accent.copy(alpha = 0.55f)
                else -> colors.outline.copy(alpha = 0.7f)
            }
        ),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("saved_trip_card_${trip.id}")
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            // Collapsed card face (always visible; tapping toggles detail drawer)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clickable(onClick = onToggleExpand)
                    .padding(horizontal = 12.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                // Row 1: Subtle pin icon (if pinned) + Title + guaranteed horizontal spacing + timestamp + expand chevron
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (trip.isPinned) {
                        Icon(
                            imageVector = Icons.Default.PushPin,
                            contentDescription = "Pinned trip",
                            tint = colors.accent,
                            modifier = Modifier
                                .size(15.dp)
                                .testTag("saved_trip_pinned_icon_${trip.id}")
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                    }
                    Text(
                        text = tripTitle,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Text(
                        text = compactDateText,
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.textSecondary,
                        maxLines = 1,
                        softWrap = false
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Icon(
                        imageVector = Icons.Default.ExpandMore,
                        contentDescription = stringResource(
                            if (isExpanded) R.string.cockpit_saved_trip_collapse_cd
                            else R.string.cockpit_saved_trip_expand_cd
                        ),
                        tint = colors.textSecondary,
                        modifier = Modifier
                            .size(18.dp)
                            .rotate(chevronRotation)
                    )
                }

                // Row 2: Vehicle name + Trip duration on collapsed face
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Surface(
                        color = colors.accentContainer.copy(alpha = 0.75f),
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.weight(1f, fill = false)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.DirectionsCar,
                                contentDescription = null,
                                tint = colors.onAccentContainer,
                                modifier = Modifier.size(13.dp)
                            )
                            Text(
                                text = trip.displayVehicleName,
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.onAccentContainer,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.testTag("saved_trip_vehicle_${trip.id}")
                            )
                        }
                    }

                    Surface(
                        color = colors.card,
                        shape = RoundedCornerShape(8.dp),
                        border = BorderStroke(1.dp, colors.outline.copy(alpha = 0.5f))
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Schedule,
                                contentDescription = null,
                                tint = colors.textSecondary,
                                modifier = Modifier.size(13.dp)
                            )
                            Text(
                                text = trip.formatDurationCompact(),
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = MonoFontFamily,
                                color = colors.textPrimary,
                                maxLines = 1,
                                softWrap = false,
                                modifier = Modifier.testTag("saved_trip_duration_${trip.id}")
                            )
                        }
                    }
                }

                // Row 3: Compact numeric metrics summary
                val evUsedSuffix = trip.evBatteryUsedPercent
                    ?.takeIf { isActiveVehicleEv && it >= 0 }
                    ?.let { " • ⚡ $it% used" }
                    .orEmpty()
                Text(
                    text = "$distText • Avg $avgSpeed $speedUnit (Max $maxSpeed) • ${trip.totalAlerts} alerts$evUsedSuffix",
                    fontFamily = MonoFontFamily,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.accent,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }

            // Tap-to-expand inline detail panel
            AnimatedVisibility(
                visible = isExpanded,
                enter = expandVertically(tween(200)) + fadeIn(tween(150)),
                exit = shrinkVertically(tween(180)) + fadeOut(tween(120))
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 12.dp, end = 12.dp, bottom = 12.dp)
                        .testTag("saved_trip_details_${trip.id}"),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    HorizontalDivider(thickness = 1.dp, color = colors.divider)

                    // Start & End Timestamps
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = stringResource(R.string.cockpit_saved_trip_timestamps_label),
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.accent
                        )
                        Text(
                            text = "Start: $startDateText",
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = MonoFontFamily,
                            color = colors.textSecondary
                        )
                        Text(
                            text = "End:   $endDateText (${trip.formatDurationCompact()})",
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = MonoFontFamily,
                            color = colors.textSecondary
                        )
                    }

                    // Alert Breakdown
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = stringResource(R.string.cockpit_saved_trip_alerts_label),
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.accent
                        )
                        FlowWrapRow(
                            horizontalSpacing = 6.dp,
                            verticalSpacing = 6.dp
                        ) {
                            TripDetailPill(
                                label = "Radar: ${trip.radarAlertsCount}",
                                highlighted = trip.radarAlertsCount > 0
                            )
                            TripDetailPill(
                                label = "Speed Traps: ${trip.speedTrapsCount}",
                                highlighted = trip.speedTrapsCount > 0
                            )
                            TripDetailPill(
                                label = "Hazards: ${trip.hazardAlertsCount}",
                                highlighted = trip.hazardAlertsCount > 0
                            )
                            trip.evBatteryUsedPercent
                                ?.takeIf { isActiveVehicleEv && it >= 0 }
                                ?.let { evUsed ->
                                    TripDetailPill(
                                        label = "⚡ $evUsed% used",
                                        highlighted = true
                                    )
                                }
                            trip.radarBandCounts.entries
                                .filter { it.value > 0 }
                                .sortedBy { it.key.ordinal }
                                .forEach { (band, count) ->
                                    TripDetailPill(
                                        label = "${band.displayName}: $count",
                                        highlighted = true
                                    )
                                }
                        }
                    }

                    // Phase 5 G-Force peak & elevation gain/loss (when available)
                    if (trip.hasTelemetryStats) {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = colors.card,
                            border = BorderStroke(1.dp, colors.outline.copy(alpha = 0.65f)),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("saved_trip_telemetry_${trip.id}")
                        ) {
                            Column(
                                modifier = Modifier.padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Terrain,
                                        contentDescription = null,
                                        tint = colors.accent,
                                        modifier = Modifier.size(15.dp)
                                    )
                                    Text(
                                        text = stringResource(R.string.cockpit_saved_trip_telemetry_label),
                                        style = MaterialTheme.typography.labelMedium,
                                        color = colors.textPrimary
                                    )
                                }
                                if (trip.hasGForceStats) {
                                    val gParts = buildList {
                                        trip.peakCombinedG?.takeIf { it > 0.005 }?.let {
                                            add(String.format(Locale.US, "Peak %.2fg", it))
                                        }
                                        trip.peakLateralG?.takeIf { it > 0.005 }?.let {
                                            add(String.format(Locale.US, "Lat %.2fg", it))
                                        }
                                        trip.peakAccelG?.takeIf { it > 0.005 }?.let {
                                            add(String.format(Locale.US, "Acc %.2fg", it))
                                        }
                                        trip.peakBrakeG?.takeIf { it > 0.005 }?.let {
                                            add(String.format(Locale.US, "Brk %.2fg", it))
                                        }
                                    }
                                    if (gParts.isNotEmpty()) {
                                        Text(
                                            text = "G-Force: ${gParts.joinToString(" • ")}",
                                            style = MaterialTheme.typography.bodySmall,
                                            fontFamily = MonoFontFamily,
                                            color = colors.textSecondary
                                        )
                                    }
                                }
                                if (trip.hasElevationStats) {
                                    val gainM = trip.elevationGainMeters ?: 0.0
                                    val lossM = trip.elevationLossMeters ?: 0.0
                                    val elevText = if (useMetricUnits) {
                                        String.format(
                                            Locale.US,
                                            "Elevation: +%d m gain • -%d m loss",
                                            gainM.roundToInt(),
                                            lossM.roundToInt()
                                        )
                                    } else {
                                        String.format(
                                            Locale.US,
                                            "Elevation: +%d ft gain • -%d ft loss",
                                            (gainM * 3.28084).roundToInt(),
                                            (lossM * 3.28084).roundToInt()
                                        )
                                    }
                                    Text(
                                        text = elevText,
                                        style = MaterialTheme.typography.bodySmall,
                                        fontFamily = MonoFontFamily,
                                        color = colors.textSecondary
                                    )
                                }
                            }
                        }
                    }

                    // Single-trip action row: Pin/Unpin, Export CSV, Export JSON, Delete
                    val onAccentColor = contrastSafeOnAccent(colors.accent)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = onTogglePin,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                            shape = RoundedCornerShape(10.dp),
                            colors = ButtonDefaults.outlinedButtonColors(
                                containerColor = if (trip.isPinned) colors.accent else colors.cardElevated,
                                contentColor = if (trip.isPinned) onAccentColor else colors.textPrimary
                            ),
                            border = BorderStroke(
                                1.dp,
                                if (trip.isPinned) colors.accent else colors.accent.copy(alpha = 0.7f)
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("saved_trip_pin_${trip.id}")
                        ) {
                            Icon(
                                imageVector = if (trip.isPinned) Icons.Default.Star else Icons.Default.StarBorder,
                                contentDescription = if (trip.isPinned) "Unpin trip" else "Pin trip",
                                tint = if (trip.isPinned) onAccentColor else colors.accent,
                                modifier = Modifier.size(15.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = if (trip.isPinned) "Pinned" else "Pin",
                                style = MaterialTheme.typography.labelMedium,
                                color = if (trip.isPinned) onAccentColor else colors.textPrimary,
                                maxLines = 1,
                                softWrap = false
                            )
                        }

                        OutlinedButton(
                            onClick = { onRequestExport(TelemetryExportFormat.CSV) },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, colors.accent.copy(alpha = 0.7f)),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("saved_trip_export_csv_${trip.id}")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Share,
                                contentDescription = null,
                                tint = colors.accent,
                                modifier = Modifier.size(15.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = stringResource(R.string.cockpit_saved_trip_export_csv),
                                style = MaterialTheme.typography.labelMedium,
                                color = colors.textPrimary,
                                maxLines = 1,
                                softWrap = false
                            )
                        }

                        OutlinedButton(
                            onClick = { onRequestExport(TelemetryExportFormat.JSON) },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, colors.accent.copy(alpha = 0.7f)),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("saved_trip_export_json_${trip.id}")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Share,
                                contentDescription = null,
                                tint = colors.accent,
                                modifier = Modifier.size(15.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = stringResource(R.string.cockpit_saved_trip_export_json),
                                style = MaterialTheme.typography.labelMedium,
                                color = colors.textPrimary,
                                maxLines = 1,
                                softWrap = false
                            )
                        }

                        OutlinedButton(
                            onClick = onRequestDelete,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, colors.dangerAccent.copy(alpha = 0.75f)),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("saved_trip_delete_${trip.id}")
                        ) {
                            Icon(
                                imageVector = Icons.Default.DeleteOutline,
                                contentDescription = null,
                                tint = colors.dangerAccent,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = stringResource(R.string.cockpit_saved_trip_delete),
                                style = MaterialTheme.typography.labelMedium,
                                color = colors.dangerAccent,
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
private fun TripDetailPill(
    label: String,
    highlighted: Boolean
) {
    val colors = RadarTheme.colors
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = if (highlighted) colors.accentContainer else colors.card,
        border = BorderStroke(
            1.dp,
            if (highlighted) colors.accent.copy(alpha = 0.5f) else colors.outline.copy(alpha = 0.6f)
        )
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            fontFamily = MonoFontFamily,
            color = if (highlighted) colors.onAccentContainer else colors.textSecondary,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
        )
    }
}
