package com.example.phone

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.EmojiEvents
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.overlays.MachEVehicleDrawable
import com.example.state.AmbientWeatherSnapshot
import com.example.state.PerformanceBenchmarkCategory
import com.example.state.PerformanceMetricType
import com.example.state.PerformanceRunRecord
import com.example.state.PerformanceSummaryState
import com.example.state.SpeedSourceSnapshot
import com.example.state.TelemetrySpeedSource
import com.example.state.VehicleAvatarAppearance
import com.example.state.VehicleAvatarModel
import com.example.state.VehiclePaintColor
import com.example.state.VehicleProfile
import com.example.state.VehicleStripeStyle
import com.example.ui.theme.DisplayFontFamily
import com.example.ui.theme.MonoFontFamily
import com.example.ui.theme.RadarTheme
import kotlinx.coroutines.withTimeoutOrNull
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

internal const val PERF_HOLD_RESET_DURATION_MS = 2_000L
internal const val TABULAR_NUMS_FEATURE = "tnum"

/**
 * Clean neutral generic top-down car silhouette used for legacy untagged (`unassigned`)
 * performance records or records whose Guest vehicle has been deleted/pruned.
 */
internal val NEUTRAL_FALLBACK_VEHICLE_APPEARANCE = VehicleAvatarAppearance(
    model = VehicleAvatarModel.GENERIC_SEDAN,
    paintColor = VehiclePaintColor.ICONIC_SILVER,
    stripeStyle = VehicleStripeStyle.NONE
)

/**
 * Resolves the top-down vehicle avatar appearance strictly from the winning record's stored
 * [PerformanceRunRecord.vehicleId] against [vehicleProfiles] (reflecting saved model, paint color,
 * roof finish/rails, and stripes such as Mach-E, Ford Flex, or BMW E93)—never from the currently
 * connected or active vehicle unless it owns that record.
 *
 * Falls back to [NEUTRAL_FALLBACK_VEHICLE_APPEARANCE] for legacy untagged records or deleted
 * Guest vehicles.
 */
internal fun resolveRecordOwnerAvatarAppearance(
    record: PerformanceRunRecord,
    vehicleProfiles: Map<String, VehicleProfile>
): VehicleAvatarAppearance {
    if (record.isUnassigned) {
        return NEUTRAL_FALLBACK_VEHICLE_APPEARANCE
    }
    val ownerProfile = vehicleProfiles[record.vehicleId]?.takeIf { !it.isStandaloneDefault }
    return ownerProfile?.toAvatarAppearance() ?: NEUTRAL_FALLBACK_VEHICLE_APPEARANCE
}

/**
 * Compact (`22dp`, `shrink-0`) top-down vehicle avatar resolved strictly from [record]'s
 * stored `vehicleId` using [MachEVehicleDrawable].
 */
@Composable
internal fun RecordOwnerVehicleAvatar(
    record: PerformanceRunRecord,
    vehicleProfiles: Map<String, VehicleProfile>,
    vehicleNamesById: Map<String, String>,
    ambientWeather: AmbientWeatherSnapshot? = null,
    testTag: String,
    modifier: Modifier = Modifier
) {
    val appearance = remember(record.vehicleId, vehicleProfiles) {
        resolveRecordOwnerAvatarAppearance(record, vehicleProfiles)
    }
    val ownerName = remember(record.vehicleId, record.vehicleName, vehicleNamesById) {
        record.resolvedVehicleDisplayName(vehicleNamesById)
    }
    val topDown = remember(appearance, ambientWeather) {
        appearance.isConvertibleTopDown(ambientWeather)
    }
    val rawBitmap = remember(appearance, topDown) {
        MachEVehicleDrawable.createBitmap(
            sizePx = 96,
            headlightsOn = false,
            appearance = appearance,
            convertibleTopDown = topDown,
            normalizePadding = true,
            compactMode = true
        )
    }
    val bitmap = remember(rawBitmap) { rawBitmap.takeIf { !it.isRecycled }?.asImageBitmap() }
    if (bitmap != null && !rawBitmap.isRecycled) {
        Image(
            bitmap = bitmap,
            contentDescription = stringResource(R.string.perf_record_owner_avatar_cd, ownerName),
            contentScale = ContentScale.Fit,
            modifier = modifier
                .requiredSize(22.dp)
                .testTag(testTag)
        )
    }
}

@Composable
internal fun SpeedSourcePill(speedSource: SpeedSourceSnapshot) {
    val colors = RadarTheme.colors
    val isR8 = speedSource.speedSource == TelemetrySpeedSource.UNIDEN_R8
    SolidStatusBadge(
        text = if (isR8) "R8 PRIMARY" else "TOMTOM / GPS",
        containerColor = if (isR8) colors.successBg else colors.accentContainer,
        contentColor = if (isR8) colors.onSuccess else colors.onAccentContainer
    )
}

@Composable
internal fun LivePerformanceBannerCard(
    speedMph: Double,
    speedLimitMph: Int?,
    speedSource: SpeedSourceSnapshot,
    perf: PerformanceSummaryState,
    useMetricUnits: Boolean
) {
    val colors = RadarTheme.colors
    val statusAccent = if (perf.isLaunchArmed) colors.successAccent else colors.accent
    val displaySpeed = if (useMetricUnits) {
        (speedMph * PerformanceMetricType.MPH_TO_KMH).roundToInt()
    } else {
        speedMph.roundToInt()
    }
    val speedUnitLabel = if (useMetricUnits) "KM/H" else "MPH"
    val limitText = speedLimitMph?.let { mph ->
        if (useMetricUnits) {
            "${(mph * PerformanceMetricType.MPH_TO_KMH).roundToInt()} km/h"
        } else {
            "$mph mph"
        }
    } ?: "--"

    Card(
        colors = CardDefaults.cardColors(containerColor = colors.card),
        border = BorderStroke(
            width = if (colors.isBanditMode) colors.cardBorderWidth else 1.2.dp,
            color = if (colors.isBanditMode && !perf.isLaunchArmed) colors.outline else statusAccent.copy(alpha = 0.7f)
        ),
        shape = RoundedCornerShape(18.dp),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("perf_live_telemetry_card")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = "LIVE SPEED",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (colors.isBanditMode) colors.headerText else colors.textSecondary
                    )
                    Row(verticalAlignment = Alignment.Bottom) {
                        Text(
                            text = displaySpeed.toString(),
                            fontFamily = DisplayFontFamily,
                            fontWeight = FontWeight.Bold,
                            style = MaterialTheme.typography.displayLarge.copy(
                                fontFeatureSettings = TABULAR_NUMS_FEATURE
                            ),
                            color = colors.textPrimary,
                            maxLines = 1,
                            softWrap = false
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = speedUnitLabel,
                            style = MaterialTheme.typography.titleSmall,
                            color = colors.accent,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.padding(bottom = 6.dp)
                        )
                    }
                }
                Column(
                    horizontalAlignment = Alignment.End,
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    SolidStatusBadge(
                        text = if (perf.isLaunchArmed) "LAUNCH ARMED" else "STANDBY",
                        containerColor = if (perf.isLaunchArmed) colors.successBg else colors.cardElevated,
                        contentColor = if (perf.isLaunchArmed) colors.onSuccess else colors.textSecondary
                    )
                    val hasResolvedSpeedLimit = speedLimitMph != null &&
                        speedSource.speedLimitSource != com.example.state.SpeedLimitSource.NONE
                    Text(
                        text = if (hasResolvedSpeedLimit) {
                            "Limit: $limitText (${speedSource.speedLimitSource.shortBadge})"
                        } else {
                            "Limit: $limitText"
                        },
                        fontFamily = MonoFontFamily,
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontFeatureSettings = TABULAR_NUMS_FEATURE
                        ),
                        color = colors.textSecondary,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
            Text(
                text = stringResource(R.string.perf_hold_reset_hint),
                style = MaterialTheme.typography.bodySmall,
                color = colors.textMuted
            )
        }
    }
}

@Composable
internal fun AllTimeRecordsHeroCard(
    perf: PerformanceSummaryState,
    useMetricUnits: Boolean,
    onRequestResetMetric: (PerformanceMetricType) -> Unit,
    showVehicleAttribution: Boolean = false,
    vehicleNamesById: Map<String, String> = emptyMap(),
    vehicleProfiles: Map<String, VehicleProfile> = emptyMap(),
    ambientWeather: AmbientWeatherSnapshot? = null
) {
    val colors = RadarTheme.colors
    val standingMetric = perf.primaryStandingMetric(useMetricUnits)
    val distanceMetric = perf.primaryDistanceMetric(useMetricUnits)
    val bestStanding = perf.allTimeBests[standingMetric]
    val bestDistance = perf.allTimeBests[distanceMetric]

    Card(
        colors = CardDefaults.cardColors(containerColor = colors.card),
        border = BorderStroke(
            width = colors.cardBorderWidth,
            color = if (colors.isBanditMode) colors.outline else colors.accent.copy(alpha = 0.45f)
        ),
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
                    color = colors.headerText
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                HeroRecordTile(
                    label = "BEST ${standingMetric.label.uppercase(Locale.US)}",
                    value = bestStanding?.formattedTimeOnly() ?: "--.--s",
                    sublabel = if (bestStanding != null) "All-Time Best" else "Awaiting launch",
                    record = bestStanding,
                    showVehicleAttribution = showVehicleAttribution,
                    vehicleProfiles = vehicleProfiles,
                    vehicleNamesById = vehicleNamesById,
                    ambientWeather = ambientWeather,
                    onHoldReset = { onRequestResetMetric(standingMetric) },
                    testTag = "perf_hero_${standingMetric.name.lowercase(Locale.US)}",
                    vehicleTag = "perf_hero_vehicle_${standingMetric.name.lowercase(Locale.US)}",
                    avatarTag = "perf_hero_avatar_${standingMetric.name.lowercase(Locale.US)}",
                    modifier = Modifier.weight(1f)
                )
                HeroRecordTile(
                    label = "BEST ${distanceMetric.label.uppercase(Locale.US)}",
                    value = bestDistance?.formattedTimeOnly() ?: "--.--s",
                    sublabel = bestDistance?.formattedTrapSpeed(useMetricUnits)?.let { "@ $it trap" }
                        ?: if (useMetricUnits) "400 m run" else "1,320 ft run",
                    record = bestDistance,
                    showVehicleAttribution = showVehicleAttribution,
                    vehicleProfiles = vehicleProfiles,
                    vehicleNamesById = vehicleNamesById,
                    ambientWeather = ambientWeather,
                    onHoldReset = { onRequestResetMetric(distanceMetric) },
                    testTag = "perf_hero_${distanceMetric.name.lowercase(Locale.US)}",
                    vehicleTag = "perf_hero_vehicle_${distanceMetric.name.lowercase(Locale.US)}",
                    avatarTag = "perf_hero_avatar_${distanceMetric.name.lowercase(Locale.US)}",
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
    record: PerformanceRunRecord?,
    showVehicleAttribution: Boolean,
    vehicleProfiles: Map<String, VehicleProfile>,
    vehicleNamesById: Map<String, String>,
    ambientWeather: AmbientWeatherSnapshot?,
    onHoldReset: () -> Unit,
    testTag: String,
    vehicleTag: String,
    avatarTag: String,
    modifier: Modifier = Modifier
) {
    val colors = RadarTheme.colors
    val hasRecord = record != null
    val vehicleAttribution = if (showVehicleAttribution) {
        record?.resolvedVehicleDisplayName(vehicleNamesById)
    } else {
        null
    }

    HoldToResetSurface(
        enabled = hasRecord,
        onHoldComplete = onHoldReset,
        shape = RoundedCornerShape(14.dp),
        containerColor = colors.cardElevated,
        borderColor = colors.outline,
        testTag = testTag,
        modifier = modifier
    ) { isHolding ->
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = if (isHolding) colors.dangerAccent else colors.accent,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = value,
                    fontFamily = MonoFontFamily,
                    fontWeight = FontWeight.Bold,
                    style = MaterialTheme.typography.headlineMedium.copy(
                        fontFeatureSettings = TABULAR_NUMS_FEATURE
                    ),
                    color = colors.textPrimary,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Clip
                )
                if (showVehicleAttribution && record != null) {
                    RecordOwnerVehicleAvatar(
                        record = record,
                        vehicleProfiles = vehicleProfiles,
                        vehicleNamesById = vehicleNamesById,
                        ambientWeather = ambientWeather,
                        testTag = avatarTag
                    )
                }
            }
            Text(
                text = if (isHolding) stringResource(R.string.perf_holding_reset_label) else sublabel,
                style = MaterialTheme.typography.bodySmall.copy(
                    fontFeatureSettings = TABULAR_NUMS_FEATURE
                ),
                color = if (isHolding) colors.dangerAccent else colors.textSecondary,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis
            )
            if (!isHolding && !vehicleAttribution.isNullOrBlank()) {
                Text(
                    text = vehicleAttribution,
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.textMuted,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.testTag(vehicleTag)
                )
            }
        }
    }
}

@Composable
internal fun TripBestCard(
    perf: PerformanceSummaryState,
    useMetricUnits: Boolean,
    onResetTrip: () -> Unit,
    onRequestClearAll: () -> Unit
) {
    val colors = RadarTheme.colors
    val standingMetric = perf.primaryStandingMetric(useMetricUnits)
    val shortDistMetric = perf.shortDistanceMetric(useMetricUnits)
    val primaryDistMetric = perf.primaryDistanceMetric(useMetricUnits)
    val activeTripCount = perf.tripBests.keys.count { it.matchesUnits(useMetricUnits) }

    Card(
        colors = CardDefaults.cardColors(containerColor = colors.card),
        border = BorderStroke(colors.cardBorderWidth, colors.outline),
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
                        color = colors.headerText
                    )
                }
                SolidStatusBadge(
                    text = if (perf.isHoldingLastTrip && activeTripCount > 0) {
                        stringResource(R.string.perf_last_trip_held)
                    } else {
                        "$activeTripCount recorded"
                    },
                    containerColor = if (perf.isHoldingLastTrip && activeTripCount > 0) {
                        colors.accentContainer
                    } else {
                        colors.cardElevated
                    },
                    contentColor = if (perf.isHoldingLastTrip && activeTripCount > 0) {
                        colors.onAccentContainer
                    } else {
                        colors.textSecondary
                    }
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                CompactTripStatTile(
                    label = if (useMetricUnits) "TRIP 0–100" else "TRIP 0–60",
                    value = perf.tripBests[standingMetric]?.formattedTimeOnly() ?: "--",
                    modifier = Modifier.weight(1f)
                )
                CompactTripStatTile(
                    label = if (useMetricUnits) "TRIP 200 M" else "TRIP 1/8 MI",
                    value = perf.tripBests[shortDistMetric]?.formattedTimeOnly() ?: "--",
                    modifier = Modifier.weight(1f)
                )
                CompactTripStatTile(
                    label = if (useMetricUnits) "TRIP 400 M" else "TRIP 1/4 MI",
                    value = perf.tripBests[primaryDistMetric]?.formattedTimeOnly() ?: "--",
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
                    Text(stringResource(R.string.perf_reset_trip), maxLines = 1, softWrap = false)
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
                    Text(stringResource(R.string.perf_clear_records), maxLines = 1, softWrap = false)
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
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = value,
                fontFamily = MonoFontFamily,
                fontWeight = FontWeight.Bold,
                style = MaterialTheme.typography.titleMedium.copy(
                    fontFeatureSettings = TABULAR_NUMS_FEATURE
                ),
                color = colors.textPrimary,
                maxLines = 1,
                softWrap = false
            )
        }
    }
}

@Composable
internal fun BenchmarkCategoryCard(
    title: String,
    icon: ImageVector,
    metrics: List<PerformanceMetricType>,
    perf: PerformanceSummaryState,
    useMetricUnits: Boolean,
    showTrapSpeed: Boolean,
    onRequestResetMetric: (PerformanceMetricType) -> Unit,
    testTag: String,
    showVehicleAttribution: Boolean = false,
    vehicleNamesById: Map<String, String> = emptyMap(),
    vehicleProfiles: Map<String, VehicleProfile> = emptyMap(),
    ambientWeather: AmbientWeatherSnapshot? = null
) {
    val colors = RadarTheme.colors
    Card(
        colors = CardDefaults.cardColors(containerColor = colors.card),
        border = BorderStroke(colors.cardBorderWidth, colors.outline),
        shape = RoundedCornerShape(18.dp),
        modifier = Modifier
            .fillMaxWidth()
            .testTag(testTag)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = colors.accent,
                    modifier = Modifier.size(20.dp)
                )
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.headerText
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "BENCHMARK",
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.textSecondary,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = "TRIP BEST",
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.textSecondary,
                    maxLines = 1,
                    softWrap = false,
                    textAlign = TextAlign.End,
                    modifier = Modifier.weight(0.75f)
                )
                Text(
                    text = "ALL-TIME",
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.accent,
                    maxLines = 1,
                    softWrap = false,
                    textAlign = TextAlign.End,
                    modifier = Modifier.weight(0.95f)
                )
            }

            HorizontalDivider(thickness = 1.dp, color = colors.divider)

            metrics.forEachIndexed { idx, metric ->
                val tripBest = perf.tripBests[metric]
                val allTimeBest = perf.allTimeBests[metric]
                val hasRecord = tripBest != null || allTimeBest != null

                HoldToResetRow(
                    metric = metric,
                    tripBest = tripBest,
                    allTimeBest = allTimeBest,
                    hasRecord = hasRecord,
                    useMetricUnits = useMetricUnits,
                    showTrapSpeed = showTrapSpeed,
                    showVehicleAttribution = showVehicleAttribution,
                    vehicleNamesById = vehicleNamesById,
                    vehicleProfiles = vehicleProfiles,
                    ambientWeather = ambientWeather,
                    onHoldReset = { onRequestResetMetric(metric) }
                )

                if (idx < metrics.lastIndex) {
                    HorizontalDivider(thickness = 1.dp, color = colors.divider.copy(alpha = 0.45f))
                }
            }
        }
    }
}

@Composable
private fun HoldToResetRow(
    metric: PerformanceMetricType,
    tripBest: PerformanceRunRecord?,
    allTimeBest: PerformanceRunRecord?,
    hasRecord: Boolean,
    useMetricUnits: Boolean,
    showTrapSpeed: Boolean,
    showVehicleAttribution: Boolean,
    vehicleNamesById: Map<String, String>,
    vehicleProfiles: Map<String, VehicleProfile>,
    ambientWeather: AmbientWeatherSnapshot?,
    onHoldReset: () -> Unit
) {
    val colors = RadarTheme.colors
    val isAccelBrake = metric.category == PerformanceBenchmarkCategory.ACCEL_BRAKE
    val metricLower = metric.name.lowercase(Locale.US)
    val vehicleAttribution = if (showVehicleAttribution) {
        allTimeBest?.resolvedVehicleDisplayName(vehicleNamesById)
    } else {
        null
    }

    HoldToResetSurface(
        enabled = hasRecord,
        onHoldComplete = onHoldReset,
        shape = RoundedCornerShape(10.dp),
        containerColor = if (hasRecord) colors.cardElevated.copy(alpha = 0.35f) else colors.card,
        borderColor = null,
        testTag = "perf_metric_row_$metricLower",
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
    ) { isHolding ->
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 6.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = metric.label,
                    style = MaterialTheme.typography.titleSmall.copy(
                        fontFeatureSettings = TABULAR_NUMS_FEATURE
                    ),
                    color = if (isHolding) colors.dangerAccent else colors.textPrimary,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )
                if (isHolding) {
                    Text(
                        text = stringResource(R.string.perf_holding_reset_label),
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.dangerAccent,
                        maxLines = 1,
                        softWrap = false
                    )
                } else if (isAccelBrake) {
                    Text(
                        text = metric.accelBrakePhaseBreakdownLabel(),
                        fontFamily = MonoFontFamily,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFeatureSettings = TABULAR_NUMS_FEATURE
                        ),
                        color = colors.textMuted,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("perf_phase_breakdown_$metricLower")
                    )
                }
            }
            Column(
                modifier = Modifier.weight(0.75f),
                horizontalAlignment = Alignment.End
            ) {
                Text(
                    text = tripBest?.formattedTimeOnly() ?: "--.--s",
                    fontFamily = MonoFontFamily,
                    fontWeight = FontWeight.SemiBold,
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontFeatureSettings = TABULAR_NUMS_FEATURE
                    ),
                    color = if (tripBest != null) colors.textPrimary else colors.textMuted,
                    textAlign = TextAlign.End,
                    maxLines = 1,
                    softWrap = false
                )
                if (showTrapSpeed) {
                    val trap = tripBest?.formattedTrapSpeed(useMetricUnits)
                    Text(
                        text = trap?.let { "@ $it" } ?: "--",
                        fontFamily = MonoFontFamily,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFeatureSettings = TABULAR_NUMS_FEATURE
                        ),
                        color = if (trap != null) colors.textSecondary else colors.textMuted,
                        textAlign = TextAlign.End,
                        maxLines = 1,
                        softWrap = false
                    )
                }
                if (isAccelBrake) {
                    val tripAccel = tripBest?.formattedAccelSplit()
                    val tripDecel = tripBest?.formattedDecelSplit()
                    if (tripAccel != null && tripDecel != null) {
                        Column(
                            horizontalAlignment = Alignment.End,
                            modifier = Modifier.testTag("perf_trip_splits_$metricLower")
                        ) {
                            Text(
                                text = "${metric.accelSplitShortLabel()}: $tripAccel",
                                fontFamily = MonoFontFamily,
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontFeatureSettings = TABULAR_NUMS_FEATURE
                                ),
                                color = colors.textSecondary,
                                textAlign = TextAlign.End,
                                maxLines = 1,
                                softWrap = false
                            )
                            Text(
                                text = "${metric.decelSplitShortLabel()}: $tripDecel",
                                fontFamily = MonoFontFamily,
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontFeatureSettings = TABULAR_NUMS_FEATURE
                                ),
                                color = colors.textSecondary,
                                textAlign = TextAlign.End,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    } else {
                        Text(
                            text = "--",
                            fontFamily = MonoFontFamily,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFeatureSettings = TABULAR_NUMS_FEATURE
                            ),
                            color = colors.textMuted,
                            textAlign = TextAlign.End,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
            }
            Column(
                modifier = Modifier.weight(0.95f),
                horizontalAlignment = Alignment.End
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.End)
                ) {
                    Text(
                        text = allTimeBest?.formattedTimeOnly() ?: "--.--s",
                        fontFamily = MonoFontFamily,
                        fontWeight = FontWeight.Bold,
                        style = MaterialTheme.typography.bodyMedium.copy(
                            fontFeatureSettings = TABULAR_NUMS_FEATURE
                        ),
                        color = if (allTimeBest != null) colors.accent else colors.textMuted,
                        textAlign = TextAlign.End,
                        maxLines = 1,
                        softWrap = false
                    )
                    if (showVehicleAttribution && allTimeBest != null) {
                        RecordOwnerVehicleAvatar(
                            record = allTimeBest,
                            vehicleProfiles = vehicleProfiles,
                            vehicleNamesById = vehicleNamesById,
                            ambientWeather = ambientWeather,
                            testTag = "perf_metric_avatar_$metricLower"
                        )
                    }
                }
                if (showTrapSpeed) {
                    val trap = allTimeBest?.formattedTrapSpeed(useMetricUnits)
                    Text(
                        text = trap?.let { "@ $it" } ?: "--",
                        fontFamily = MonoFontFamily,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFeatureSettings = TABULAR_NUMS_FEATURE
                        ),
                        color = if (trap != null) colors.accent.copy(alpha = 0.85f) else colors.textMuted,
                        textAlign = TextAlign.End,
                        maxLines = 1,
                        softWrap = false
                    )
                }
                if (isAccelBrake) {
                    val bestAccel = allTimeBest?.formattedAccelSplit()
                    val bestDecel = allTimeBest?.formattedDecelSplit()
                    if (bestAccel != null && bestDecel != null) {
                        Column(
                            horizontalAlignment = Alignment.End,
                            modifier = Modifier.testTag("perf_all_time_splits_$metricLower")
                        ) {
                            Text(
                                text = "${metric.accelSplitShortLabel()}: $bestAccel",
                                fontFamily = MonoFontFamily,
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontFeatureSettings = TABULAR_NUMS_FEATURE
                                ),
                                color = colors.accent.copy(alpha = 0.85f),
                                textAlign = TextAlign.End,
                                maxLines = 1,
                                softWrap = false
                            )
                            Text(
                                text = "${metric.decelSplitShortLabel()}: $bestDecel",
                                fontFamily = MonoFontFamily,
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontFeatureSettings = TABULAR_NUMS_FEATURE
                                ),
                                color = colors.accent.copy(alpha = 0.85f),
                                textAlign = TextAlign.End,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    } else {
                        Text(
                            text = "--",
                            fontFamily = MonoFontFamily,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFeatureSettings = TABULAR_NUMS_FEATURE
                            ),
                            color = colors.textMuted,
                            textAlign = TextAlign.End,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
                if (!vehicleAttribution.isNullOrBlank()) {
                    Text(
                        text = vehicleAttribution,
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.textMuted,
                        textAlign = TextAlign.End,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("perf_metric_vehicle_$metricLower")
                    )
                }
            }
        }
    }
}

@Composable
internal fun HoldToResetSurface(
    enabled: Boolean,
    onHoldComplete: () -> Unit,
    shape: RoundedCornerShape,
    containerColor: androidx.compose.ui.graphics.Color,
    borderColor: androidx.compose.ui.graphics.Color?,
    testTag: String,
    modifier: Modifier = Modifier,
    content: @Composable (isHolding: Boolean) -> Unit
) {
    val colors = RadarTheme.colors
    val haptics = LocalHapticFeedback.current
    var isHolding by remember { mutableStateOf(false) }
    var holdProgress by remember { mutableFloatStateOf(0f) }

    Surface(
        shape = shape,
        color = if (isHolding) colors.dangerBg.copy(alpha = 0.25f) else containerColor,
        border = when {
            isHolding -> BorderStroke(1.2.dp, colors.dangerAccent)
            borderColor != null -> BorderStroke(1.dp, borderColor)
            else -> null
        },
        modifier = modifier
            .clip(shape)
            .testTag(testTag)
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val downPos = down.position
                    val slop = viewConfiguration.touchSlop
                    val startedAt = System.currentTimeMillis()
                    isHolding = true
                    holdProgress = 0f
                    var completed = false
                    try {
                        while (true) {
                            val event = withTimeoutOrNull(40L) { awaitPointerEvent() }
                            if (event != null) {
                                val change = event.changes.firstOrNull { it.id == down.id }
                                if (change == null || !change.pressed || change.isConsumed) {
                                    break
                                }
                                if ((change.position - downPos).getDistance() > slop) {
                                    break
                                }
                            }
                            val elapsed = System.currentTimeMillis() - startedAt
                            holdProgress = (elapsed / PERF_HOLD_RESET_DURATION_MS.toFloat()).coerceIn(0f, 1f)
                            if (elapsed >= PERF_HOLD_RESET_DURATION_MS) {
                                completed = true
                                break
                            }
                        }
                        if (completed) {
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            onHoldComplete()
                        }
                    } finally {
                        isHolding = false
                        holdProgress = 0f
                    }
                }
            }
    ) {
        Box(modifier = Modifier.fillMaxWidth()) {
            content(isHolding)
            if (isHolding && holdProgress > 0f) {
                LinearProgressIndicator(
                    progress = { holdProgress },
                    color = colors.dangerAccent,
                    trackColor = colors.dangerAccent.copy(alpha = 0.18f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(3.dp)
                        .align(Alignment.BottomCenter)
                )
            }
        }
    }
}

@Composable
internal fun CollapsibleRecentRunsCard(
    runs: List<PerformanceRunRecord>,
    useMetricUnits: Boolean,
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
    showVehicleAttribution: Boolean = false,
    vehicleNamesById: Map<String, String> = emptyMap(),
    vehicleProfiles: Map<String, VehicleProfile> = emptyMap(),
    ambientWeather: AmbientWeatherSnapshot? = null
) {
    val colors = RadarTheme.colors
    Card(
        colors = CardDefaults.cardColors(containerColor = colors.card),
        border = BorderStroke(colors.cardBorderWidth, colors.outline),
        shape = RoundedCornerShape(18.dp),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("perf_recent_runs_card")
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .clickable(onClick = onToggleExpanded)
                    .padding(horizontal = 16.dp, vertical = 12.dp)
                    .testTag("perf_recent_runs_toggle"),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Filled.Timer,
                        contentDescription = null,
                        tint = colors.accent,
                        modifier = Modifier.size(20.dp)
                    )
                    Text(
                        text = stringResource(R.string.perf_recent_runs),
                        style = MaterialTheme.typography.titleMedium,
                        color = colors.headerText,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    SolidStatusBadge(
                        text = "${runs.size} runs",
                        containerColor = colors.accentContainer,
                        contentColor = colors.onAccentContainer
                    )
                    Icon(
                        imageVector = if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                        contentDescription = stringResource(R.string.perf_recent_runs_toggle_cd),
                        tint = colors.textSecondary
                    )
                }
            }

            AnimatedVisibility(visible = expanded) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 14.dp, end = 14.dp, bottom = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    HorizontalDivider(thickness = 1.dp, color = colors.divider)
                    if (runs.isEmpty()) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 14.dp, horizontal = 8.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Speed,
                                contentDescription = null,
                                tint = colors.accent,
                                modifier = Modifier.size(28.dp)
                            )
                            Text(
                                text = stringResource(R.string.perf_empty_runs),
                                style = MaterialTheme.typography.bodyMedium,
                                color = colors.textSecondary
                            )
                        }
                    } else {
                        runs.take(20).forEach { run ->
                            RecentPerformanceRunRow(
                                run = run,
                                useMetricUnits = useMetricUnits,
                                showVehicleAttribution = showVehicleAttribution,
                                vehicleNamesById = vehicleNamesById,
                                vehicleProfiles = vehicleProfiles,
                                ambientWeather = ambientWeather
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RecentPerformanceRunRow(
    run: PerformanceRunRecord,
    useMetricUnits: Boolean,
    showVehicleAttribution: Boolean = false,
    vehicleNamesById: Map<String, String> = emptyMap(),
    vehicleProfiles: Map<String, VehicleProfile> = emptyMap(),
    ambientWeather: AmbientWeatherSnapshot? = null
) {
    val colors = RadarTheme.colors
    val dateFmt = remember { SimpleDateFormat("MMM d • h:mm a", Locale.getDefault()) }
    val vehicleLabel = if (showVehicleAttribution) {
        run.resolvedVehicleDisplayName(vehicleNamesById)
    } else {
        null
    }
    val subtitle = buildString {
        if (!vehicleLabel.isNullOrBlank()) {
            append(vehicleLabel)
            append(" • ")
        }
        append(dateFmt.format(Date(run.recordedAtMs)))
        append(" • Peak ")
        append(run.formattedPeakSpeed(useMetricUnits))
    }
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = colors.cardElevated,
        border = BorderStroke(1.dp, colors.outline.copy(alpha = 0.6f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 8.dp)
            ) {
                Text(
                    text = run.metricType.label,
                    style = MaterialTheme.typography.titleSmall.copy(
                        fontFeatureSettings = TABULAR_NUMS_FEATURE
                    ),
                    color = colors.textPrimary,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontFeatureSettings = TABULAR_NUMS_FEATURE
                    ),
                    color = colors.textSecondary,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = run.formattedValue(useMetricUnits),
                    fontFamily = MonoFontFamily,
                    fontWeight = FontWeight.Bold,
                    style = MaterialTheme.typography.titleSmall.copy(
                        fontFeatureSettings = TABULAR_NUMS_FEATURE
                    ),
                    color = colors.accent,
                    maxLines = 1,
                    softWrap = false
                )
                if (showVehicleAttribution) {
                    RecordOwnerVehicleAvatar(
                        record = run,
                        vehicleProfiles = vehicleProfiles,
                        vehicleNamesById = vehicleNamesById,
                        ambientWeather = ambientWeather,
                        testTag = "perf_recent_run_avatar_${run.id}"
                    )
                }
            }
        }
    }
}
