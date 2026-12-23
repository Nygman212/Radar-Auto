package com.example.phone

import android.graphics.Bitmap
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.CallMerge
import androidx.compose.material.icons.automirrored.filled.CallSplit
import androidx.compose.material.icons.automirrored.filled.RotateLeft
import androidx.compose.material.icons.automirrored.filled.RotateRight
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Navigation
import androidx.compose.material.icons.filled.RampLeft
import androidx.compose.material.icons.filled.RampRight
import androidx.compose.material.icons.filled.RoundaboutLeft
import androidx.compose.material.icons.filled.TurnLeft
import androidx.compose.material.icons.filled.TurnRight
import androidx.compose.material.icons.filled.TurnSharpLeft
import androidx.compose.material.icons.filled.TurnSharpRight
import androidx.compose.material.icons.filled.TurnSlightLeft
import androidx.compose.material.icons.filled.TurnSlightRight
import androidx.compose.material.icons.filled.UTurnLeft
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.auto.RouteShieldDrawableFactory
import com.example.service.NavigatorHolder
import com.example.service.UniversalRoadFormatter
import com.example.state.EvEfficiencyUnit
import com.example.state.EvRangeAlertTier
import com.example.state.EvRangeEstimator
import com.example.state.EvTelemetryState
import com.example.state.LaneDirection
import com.example.state.LaneGuidanceOption
import com.example.state.ManeuverDirection
import com.example.state.MapViewTheme
import com.example.state.NavSdkStatus
import com.example.state.RadarAppState
import com.example.ui.theme.MonoFontFamily
import com.example.ui.theme.RadarTheme
import java.util.Locale
import kotlin.math.roundToInt

/**
 * UI model for each subsequent upcoming step inside the expandable Cockpit Next Turn drawer.
 */
data class CockpitUpcomingTurnStepUiModel(
    val stepIndex: Int,
    val instruction: String,
    val roadName: String,
    val exitNumber: String?,
    val maneuverDirection: ManeuverDirection,
    val cumulativeDistanceMeters: Int,
    val thumbnailBitmap: Bitmap?
)

/**
 * Formats turn countdown / cumulative distances for the Cockpit Next Turn card:
 * - Imperial (`useMetricUnits = false`):
 *   - `< 1,000 ft`: rounded feet (e.g. `650 ft`, `85 ft`).
 *   - `>= 1,000 ft`: `0.1 mi` precision (e.g. `0.2 mi`, `1.4 mi`).
 * - Metric (`useMetricUnits = true`):
 *   - `< 1,000 m`: rounded meters (e.g. `250 m`).
 *   - `>= 1,000 m`: `0.1 km` precision (e.g. `1.2 km`).
 */
fun formatCockpitTurnDistance(
    distanceMeters: Int,
    useMetricUnits: Boolean
): String {
    val safeMeters = distanceMeters.coerceAtLeast(0)
    return if (useMetricUnits) {
        if (safeMeters < 1_000) {
            "$safeMeters m"
        } else {
            String.format(Locale.US, "%.1f km", safeMeters / 1000.0)
        }
    } else {
        val feet = (safeMeters * 3.2808399).roundToInt().coerceAtLeast(0)
        if (feet < 1_000) {
            val snappedFeet = when {
                feet >= 100 -> ((feet + 5) / 10) * 10
                feet >= 20 -> ((feet + 2) / 5) * 5
                else -> feet
            }
            "$snappedFeet ft"
        } else {
            val miles = (safeMeters / 1609.344).coerceAtLeast(0.1)
            String.format(Locale.US, "%.1f mi", miles)
        }
    }
}

/**
 * Maps a [ManeuverDirection] to a crisp Material vector icon.
 */
internal fun maneuverVectorIcon(direction: ManeuverDirection): ImageVector = when (direction) {
    ManeuverDirection.LEFT -> Icons.Default.TurnLeft
    ManeuverDirection.RIGHT -> Icons.Default.TurnRight
    ManeuverDirection.SLIGHT_LEFT -> Icons.Default.TurnSlightLeft
    ManeuverDirection.SLIGHT_RIGHT -> Icons.Default.TurnSlightRight
    ManeuverDirection.SHARP_LEFT -> Icons.Default.TurnSharpLeft
    ManeuverDirection.SHARP_RIGHT -> Icons.Default.TurnSharpRight
    ManeuverDirection.RAMP_LEFT, ManeuverDirection.FORK_LEFT -> Icons.Default.RampLeft
    ManeuverDirection.RAMP_RIGHT, ManeuverDirection.FORK_RIGHT -> Icons.Default.RampRight
    ManeuverDirection.MERGE,
    ManeuverDirection.MERGE_LEFT,
    ManeuverDirection.MERGE_RIGHT -> Icons.AutoMirrored.Filled.CallMerge
    ManeuverDirection.U_TURN -> Icons.Default.UTurnLeft
    ManeuverDirection.ROUNDABOUT -> Icons.Default.RoundaboutLeft
    ManeuverDirection.ARRIVE -> Icons.Default.Flag
    ManeuverDirection.DEPART,
    ManeuverDirection.STRAIGHT -> Icons.Default.ArrowUpward
}

/**
 * Maps a [LaneDirection] to a compact lane guidance arrow symbol.
 */
internal fun laneDirectionGlyph(direction: LaneDirection): String = when (direction) {
    LaneDirection.LEFT -> "↰"
    LaneDirection.SLIGHT_LEFT -> "↖"
    LaneDirection.SHARP_LEFT -> "⤶"
    LaneDirection.STRAIGHT -> "↑"
    LaneDirection.SLIGHT_RIGHT -> "↗"
    LaneDirection.RIGHT -> "↱"
    LaneDirection.SHARP_RIGHT -> "⤷"
    LaneDirection.LEFT_U_TURN -> "↶"
    LaneDirection.RIGHT_U_TURN -> "↷"
}

/**
 * Always-On Active-Route **"Next Turn & Intersection Preview"** card for `CockpitScreen`.
 *
 * - **Collapsed Default State**:
 *   - **Leading**: Pre-rendered `84dp x 84dp` static intersection [Bitmap] thumbnail from [IntersectionThumbnailRenderer].
 *   - **Center**: Directional maneuver icon, live countdown distance (`ft` when `< 1,000 ft`,
 *     `0.1 mi` precision when `>= 1,000 ft`, respecting Metric/Imperial setting), target street name
 *     / highway exit badge (`Exit 14B`), and lane guidance arrows within `1.5 mi` on highways or
 *     `750 ft` on surface streets.
 *   - **Trailing**: Subtle chevron toggle (`⌄` / `⌃`) with a compact `+3` or `+4` badge when upcoming steps exist.
 * - **Expanded Upcoming Directions Drawer**:
 *   - Displays the next **N** upcoming maneuvers (`3` or `4` based on `"Cockpit Upcoming Steps"`),
 *     each showing its pre-rendered `56dp x 56dp` static intersection [Bitmap], maneuver icon,
 *     cumulative distance from current position, and target street / exit name.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CockpitNextTurnPreviewCard(
    primaryDirection: ManeuverDirection,
    primaryDistanceMeters: Int,
    primaryInstruction: String,
    primaryRoadName: String,
    primaryExitNumber: String?,
    isHighwayRoad: Boolean,
    laneGuidance: List<LaneGuidanceOption>,
    primaryThumbnailBitmap: Bitmap?,
    upcomingSteps: List<CockpitUpcomingTurnStepUiModel>,
    configuredUpcomingCount: Int,
    isExpanded: Boolean,
    useMetricUnits: Boolean,
    onToggleExpanded: () -> Unit,
    modifier: Modifier = Modifier
) {
    val tc = RadarTheme.colors
    val liveSettings by RadarAppState.settings.collectAsStateWithLifecycle()
    val isSatelliteHalo = liveSettings.mapViewTheme == MapViewTheme.SATELLITE
    val distanceText = remember(primaryDistanceMeters, useMetricUnits) {
        formatCockpitTurnDistance(primaryDistanceMeters, useMetricUnits)
    }
    val cleanRoadName = primaryRoadName.trim()
    val cleanInstruction = primaryInstruction.trim()
    val formattedPrimaryTarget = remember(cleanRoadName, cleanInstruction) {
        val raw = when {
            cleanRoadName.isNotEmpty() -> cleanRoadName
            cleanInstruction.isNotEmpty() -> cleanInstruction
            else -> null
        }
        raw?.let {
            UniversalRoadFormatter.formatRoad(
                raw = it,
                supportsRouteShields = true,
                preserveHouseNumber = false
            )
        }
    }
    val primaryTargetText = formattedPrimaryTarget?.plainText?.takeIf { it.isNotEmpty() }
        ?: primaryDirection.shortLabel
    val (primaryTargetAnnotated, primaryTargetInlineContent) = remember(
        formattedPrimaryTarget,
        primaryTargetText,
        isSatelliteHalo
    ) {
        if (formattedPrimaryTarget != null && formattedPrimaryTarget.badges.isNotEmpty()) {
            RouteShieldDrawableFactory.buildComposeInlineText(
                display = formattedPrimaryTarget,
                isSatelliteHalo = isSatelliteHalo,
                badgeSizeSp = 14.sp
            )
        } else {
            AnnotatedString(primaryTargetText) to emptyMap()
        }
    }
    val formattedSecondaryAction = remember(cleanRoadName, cleanInstruction, primaryTargetText) {
        if (
            cleanRoadName.isNotEmpty() &&
            cleanInstruction.isNotEmpty() &&
            !cleanInstruction.equals(cleanRoadName, ignoreCase = true) &&
            !cleanInstruction.equals(primaryTargetText, ignoreCase = true)
        ) {
            UniversalRoadFormatter.formatRoad(
                raw = cleanInstruction,
                supportsRouteShields = true,
                preserveHouseNumber = false
            )
        } else {
            null
        }
    }
    val secondaryActionText = formattedSecondaryAction?.plainText?.takeIf { it.isNotEmpty() }
        ?: primaryDirection.shortLabel
    val (secondaryActionAnnotated, secondaryActionInlineContent) = remember(
        formattedSecondaryAction,
        secondaryActionText,
        isSatelliteHalo
    ) {
        if (formattedSecondaryAction != null && formattedSecondaryAction.badges.isNotEmpty()) {
            RouteShieldDrawableFactory.buildComposeInlineText(
                display = formattedSecondaryAction,
                isSatelliteHalo = isSatelliteHalo,
                badgeSizeSp = 12.sp
            )
        } else {
            AnnotatedString(secondaryActionText) to emptyMap()
        }
    }
    val cleanExit = primaryExitNumber?.trim()?.takeIf { it.isNotEmpty() }?.let { raw ->
        if (raw.startsWith("exit", ignoreCase = true)) raw else "Exit $raw"
    }

    val laneThresholdMeters = NavigatorHolder.laneGuidanceThresholdMeters(isHighwayRoad)
    val showLaneGuidance = laneGuidance.isNotEmpty() && primaryDistanceMeters in 0..laneThresholdMeters
    val hasUpcomingSteps = upcomingSteps.isNotEmpty()
    val badgeCount = configuredUpcomingCount.coerceIn(3, 4)

    Card(
        colors = CardDefaults.cardColors(containerColor = tc.card),
        border = BorderStroke(
            tc.cardBorderWidth,
            if (tc.isBanditMode) tc.outline else tc.accent.copy(alpha = 0.65f)
        ),
        shape = RoundedCornerShape(tc.cardCornerRadius),
        modifier = modifier
            .fillMaxWidth()
            .testTag("cockpit_next_turn_preview_card")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Leading: 84dp x 84dp pre-rendered static intersection Bitmap thumbnail
                CockpitIntersectionThumbnailBox(
                    bitmap = primaryThumbnailBitmap,
                    direction = primaryDirection,
                    size = IntersectionThumbnailRenderer.PRIMARY_THUMBNAIL_SIZE_DP.dp,
                    cornerRadius = 14.dp,
                    contentDescription = "Upcoming turn intersection preview: $primaryTargetText",
                    testTag = "cockpit_next_turn_primary_thumbnail"
                )

                // Center: Maneuver icon, live countdown distance, target street / exit badge, lane guidance
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = tc.accent.copy(alpha = 0.16f),
                            border = BorderStroke(1.dp, tc.accent.copy(alpha = 0.5f)),
                            modifier = Modifier.size(28.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = maneuverVectorIcon(primaryDirection),
                                    contentDescription = primaryDirection.shortLabel,
                                    tint = tc.accent,
                                    modifier = Modifier
                                        .size(18.dp)
                                        .testTag("cockpit_next_turn_maneuver_icon")
                                )
                            }
                        }

                        Text(
                            text = distanceText,
                            fontFamily = MonoFontFamily,
                            fontWeight = FontWeight.ExtraBold,
                            fontSize = 20.sp,
                            style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"),
                            color = tc.accent,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.testTag("cockpit_next_turn_distance")
                        )

                        if (cleanExit != null) {
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = tc.warningAccent.copy(alpha = 0.18f),
                                border = BorderStroke(1.dp, tc.warningAccent.copy(alpha = 0.65f)),
                                modifier = Modifier.testTag("cockpit_next_turn_exit_badge")
                            ) {
                                Text(
                                    text = cleanExit,
                                    fontFamily = MonoFontFamily,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = tc.warningAccent,
                                    maxLines = 1,
                                    softWrap = false,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                )
                            }
                        }
                    }

                    Text(
                        text = primaryTargetAnnotated,
                        inlineContent = primaryTargetInlineContent,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = tc.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("cockpit_next_turn_target_street")
                    )

                    Text(
                        text = secondaryActionAnnotated,
                        inlineContent = secondaryActionInlineContent,
                        style = MaterialTheme.typography.bodySmall,
                        color = tc.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("cockpit_next_turn_instruction")
                    )

                    if (showLaneGuidance) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                            modifier = Modifier
                                .padding(top = 2.dp)
                                .testTag("cockpit_next_turn_lane_guidance")
                        ) {
                            laneGuidance.take(6).forEachIndexed { laneIdx, lane ->
                                val glyphs = lane.directions
                                    .ifEmpty { listOf(LaneDirection.STRAIGHT) }
                                    .joinToString("") { laneDirectionGlyph(it) }
                                val recommended = lane.isRecommended
                                Surface(
                                    shape = RoundedCornerShape(6.dp),
                                    color = if (recommended) {
                                        tc.accentContainer
                                    } else {
                                        tc.cardElevated
                                    },
                                    border = BorderStroke(
                                        1.dp,
                                        if (recommended) tc.accent else tc.outline
                                    ),
                                    modifier = Modifier.testTag("cockpit_next_turn_lane_$laneIdx")
                                ) {
                                    Text(
                                        text = glyphs,
                                        fontFamily = MonoFontFamily,
                                        fontWeight = if (recommended) FontWeight.ExtraBold else FontWeight.Medium,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (recommended) tc.onAccentContainer else tc.textMuted,
                                        maxLines = 1,
                                        softWrap = false,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                    )
                                }
                            }
                        }
                    }
                }

                // Trailing: Subtle chevron toggle (⌄ / ⌃) with compact +3 or +4 badge when upcoming steps exist
                if (hasUpcomingSteps) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = if (isExpanded) tc.accentContainer else tc.cardElevated,
                        border = BorderStroke(
                            1.dp,
                            if (isExpanded) tc.accent else tc.outline
                        ),
                        modifier = Modifier
                            .widthIn(min = 48.dp)
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .clickable(
                                role = Role.Button,
                                onClick = onToggleExpanded
                            )
                            .semantics {
                                contentDescription = if (isExpanded) {
                                    "Collapse upcoming turn steps"
                                } else {
                                    "Expand next $badgeCount upcoming turn steps"
                                }
                            }
                            .testTag("cockpit_next_turn_expand_toggle")
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center
                        ) {
                            Text(
                                text = "+$badgeCount",
                                fontFamily = MonoFontFamily,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.ExtraBold,
                                color = if (isExpanded) tc.onAccentContainer else tc.accent,
                                maxLines = 1,
                                softWrap = false,
                                modifier = Modifier.testTag("cockpit_next_turn_upcoming_badge")
                            )
                            Text(
                                text = if (isExpanded) "⌃" else "⌄",
                                fontFamily = MonoFontFamily,
                                fontWeight = FontWeight.Bold,
                                style = MaterialTheme.typography.labelMedium,
                                color = if (isExpanded) tc.onAccentContainer else tc.textSecondary,
                                maxLines = 1,
                                softWrap = false,
                                modifier = Modifier.testTag("cockpit_next_turn_chevron_glyph")
                            )
                        }
                    }
                }
            }

            // Expandable Upcoming Directions Drawer (3 or 4 Steps)
            AnimatedVisibility(
                visible = isExpanded && hasUpcomingSteps,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("cockpit_next_turn_upcoming_drawer"),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    HorizontalDivider(thickness = 1.dp, color = tc.divider)

                    upcomingSteps.forEachIndexed { idx, stepItem ->
                        CockpitUpcomingTurnStepRow(
                            index = idx,
                            item = stepItem,
                            useMetricUnits = useMetricUnits,
                            isSatelliteHalo = isSatelliteHalo
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CockpitUpcomingTurnStepRow(
    index: Int,
    item: CockpitUpcomingTurnStepUiModel,
    useMetricUnits: Boolean,
    isSatelliteHalo: Boolean = false
) {
    val tc = RadarTheme.colors
    val distanceText = remember(item.cumulativeDistanceMeters, useMetricUnits) {
        formatCockpitTurnDistance(item.cumulativeDistanceMeters, useMetricUnits)
    }
    val cleanRoad = item.roadName.trim()
    val cleanInstr = item.instruction.trim()
    val formattedTarget = remember(cleanRoad, cleanInstr) {
        val raw = when {
            cleanRoad.isNotEmpty() -> cleanRoad
            cleanInstr.isNotEmpty() -> cleanInstr
            else -> null
        }
        raw?.let {
            UniversalRoadFormatter.formatRoad(
                raw = it,
                supportsRouteShields = true,
                preserveHouseNumber = false
            )
        }
    }
    val targetLabel = formattedTarget?.plainText?.takeIf { it.isNotEmpty() }
        ?: item.maneuverDirection.shortLabel
    val (targetAnnotated, targetInlineContent) = remember(
        formattedTarget,
        targetLabel,
        isSatelliteHalo
    ) {
        if (formattedTarget != null && formattedTarget.badges.isNotEmpty()) {
            RouteShieldDrawableFactory.buildComposeInlineText(
                display = formattedTarget,
                isSatelliteHalo = isSatelliteHalo,
                badgeSizeSp = 14.sp
            )
        } else {
            AnnotatedString(targetLabel) to emptyMap()
        }
    }
    val cleanExit = item.exitNumber?.trim()?.takeIf { it.isNotEmpty() }?.let { raw ->
        if (raw.startsWith("exit", ignoreCase = true)) raw else "Exit $raw"
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(tc.cardElevated.copy(alpha = 0.65f))
            .border(1.dp, tc.outline.copy(alpha = 0.6f), RoundedCornerShape(12.dp))
            .padding(8.dp)
            .testTag("cockpit_upcoming_step_row_$index"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // 56dp x 56dp pre-rendered static intersection Bitmap thumbnail
        CockpitIntersectionThumbnailBox(
            bitmap = item.thumbnailBitmap,
            direction = item.maneuverDirection,
            size = IntersectionThumbnailRenderer.SUBSEQUENT_THUMBNAIL_SIZE_DP.dp,
            cornerRadius = 10.dp,
            contentDescription = "Step ${index + 2} intersection thumbnail: $targetLabel",
            testTag = "cockpit_upcoming_step_thumb_$index"
        )

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(
                    imageVector = maneuverVectorIcon(item.maneuverDirection),
                    contentDescription = item.maneuverDirection.shortLabel,
                    tint = tc.accent,
                    modifier = Modifier
                        .size(16.dp)
                        .testTag("cockpit_upcoming_step_icon_$index")
                )
                Text(
                    text = distanceText,
                    fontFamily = MonoFontFamily,
                    fontWeight = FontWeight.Bold,
                    style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
                    color = tc.accent,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier.testTag("cockpit_upcoming_step_distance_$index")
                )
                if (cleanExit != null) {
                    Surface(
                        shape = RoundedCornerShape(5.dp),
                        color = tc.warningAccent.copy(alpha = 0.16f),
                        border = BorderStroke(1.dp, tc.warningAccent.copy(alpha = 0.55f))
                    ) {
                        Text(
                            text = cleanExit,
                            fontFamily = MonoFontFamily,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = tc.warningAccent,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                        )
                    }
                }
            }

            Text(
                text = targetAnnotated,
                inlineContent = targetInlineContent,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = tc.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.testTag("cockpit_upcoming_step_street_$index")
            )
        }
    }
}

@Composable
private fun CockpitIntersectionThumbnailBox(
    bitmap: Bitmap?,
    direction: ManeuverDirection,
    size: Dp,
    cornerRadius: Dp,
    contentDescription: String,
    testTag: String
) {
    val tc = RadarTheme.colors
    val shape = RoundedCornerShape(cornerRadius)
    val validBitmap = bitmap?.takeIf { !it.isRecycled }
    val imageBitmap = remember(validBitmap) { validBitmap?.asImageBitmap() }

    Box(
        modifier = Modifier
            .size(size)
            .clip(shape)
            .background(tc.canvas)
            .border(1.dp, tc.outline.copy(alpha = 0.75f), shape)
            .testTag(testTag),
        contentAlignment = Alignment.Center
    ) {
        if (imageBitmap != null) {
            Image(
                bitmap = imageBitmap,
                contentDescription = contentDescription,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            Icon(
                imageVector = maneuverVectorIcon(direction),
                contentDescription = contentDescription,
                tint = tc.accent,
                modifier = Modifier.size(size * 0.42f)
            )
        }
    }
}

private const val COCKPIT_EV_KM_PER_MILE = 1.609344
private const val COCKPIT_EV_RED_RANGE_MILES = 20.0
private const val COCKPIT_EV_AMBER_RANGE_MILES = 50.0
private const val COCKPIT_EV_RED_RANGE_KM = 32.0
private const val COCKPIT_EV_AMBER_RANGE_KM = 80.0
private const val COCKPIT_EV_STALE_WINDOW_MS = 15L * 60L * 1_000L
private val CockpitEvRedAccent = Color(0xFFEF4444)
private val CockpitEvAmberAccent = Color(0xFFF59E0B)

internal fun isCockpitEvTelemetryFresh(
    evTelemetry: EvTelemetryState?,
    nowMs: Long = System.currentTimeMillis()
): Boolean {
    if (evTelemetry == null || !evTelemetry.isElectricSourceActive) return false
    val updatedAt = evTelemetry.updatedAtMs
    if (updatedAt <= 0L) return true
    return (nowMs - updatedAt) <= COCKPIT_EV_STALE_WINDOW_MS
}

internal fun formatCockpitEvRange(
    rangeMiles: Double?,
    useMetricUnits: Boolean
): String {
    val cleanMi = rangeMiles?.takeIf { it.isFinite() && it >= 0.0 } ?: return ""
    return if (useMetricUnits) {
        "${(cleanMi * COCKPIT_EV_KM_PER_MILE).roundToInt().coerceAtLeast(0)} km"
    } else {
        "${cleanMi.roundToInt().coerceAtLeast(0)} mi"
    }
}

internal fun formatCockpitEvCurrentSummary(
    evTelemetry: EvTelemetryState?,
    useMetricUnits: Boolean,
    nowMs: Long = System.currentTimeMillis()
): String {
    if (!isCockpitEvTelemetryFresh(evTelemetry, nowMs)) return ""
    val state = evTelemetry ?: return ""
    val battPart = state.batteryPercent
        ?.takeIf { it.isFinite() && it >= 0f }
        ?.roundToInt()
        ?.coerceIn(0, 100)
        ?.let { "$it%" }
    val rangePart = formatCockpitEvRange(state.currentRangeMiles, useMetricUnits).ifEmpty { null }
    val body = listOfNotNull(battPart, rangePart).joinToString(" • ")
    return if (body.isEmpty()) "" else "⚡ $body"
}

internal fun formatCockpitEvArrivalSummary(
    evTelemetry: EvTelemetryState?,
    useMetricUnits: Boolean,
    nowMs: Long = System.currentTimeMillis()
): String {
    if (!isCockpitEvTelemetryFresh(evTelemetry, nowMs)) return ""
    val state = evTelemetry ?: return ""
    val arrivalPct = state.estimatedArrivalPercent?.coerceIn(0, 99) ?: return ""
    val prefix = if (state.batteryPercent == null) "~" else ""
    val arrivalRangePart = formatCockpitEvRange(state.estimatedArrivalRangeMiles, useMetricUnits)
        .ifEmpty { null }
    val body = listOfNotNull("$prefix$arrivalPct%", arrivalRangePart).joinToString(" • ")
    return "⚡ $body"
}

internal fun formatCockpitEvEfficiencySummary(
    evTelemetry: EvTelemetryState?,
    useMetricUnits: Boolean,
    nowMs: Long = System.currentTimeMillis(),
    efficiencyUnit: EvEfficiencyUnit = RadarAppState.resolveActiveEvEfficiencyUnit(useMetricUnits)
): String {
    if (!isCockpitEvTelemetryFresh(evTelemetry, nowMs)) return ""
    val state = evTelemetry ?: return ""
    val resolvedUnit = EvEfficiencyUnit.resolve(efficiencyUnit, useMetricUnits)
    val tripAvgPart = state.tripAvgMiPerKwh
        ?.takeIf { it.isFinite() && it > 0.0 }
        ?.let { raw ->
            val formatted = EvRangeEstimator.formatEfficiencyOneDecimal(raw, resolvedUnit)
            if (formatted == "--") null else "Avg: $formatted"
        }
    val recentPart = state.recentWindowMiPerKwh
        ?.takeIf { it.isFinite() && it > 0.0 }
        ?.let { raw ->
            val formatted = EvRangeEstimator.formatEfficiencyOneDecimal(raw, resolvedUnit)
            if (formatted == "--") null else "Ins: $formatted"
        }
    val parts = listOfNotNull(tripAvgPart, recentPart)
    if (parts.isEmpty()) return ""
    return parts.joinToString(" • ")
}

internal fun resolveCockpitEvRangeTier(
    rangeMiles: Double?,
    upstreamTier: EvRangeAlertTier,
    useMetricUnits: Boolean
): EvRangeAlertTier {
    val cleanMi = rangeMiles?.takeIf { it.isFinite() && it >= 0.0 }
    val thresholdTier = when {
        cleanMi == null -> EvRangeAlertTier.NORMAL
        useMetricUnits -> {
            val km = cleanMi * COCKPIT_EV_KM_PER_MILE
            when {
                km < COCKPIT_EV_RED_RANGE_KM -> EvRangeAlertTier.RED
                km < COCKPIT_EV_AMBER_RANGE_KM -> EvRangeAlertTier.AMBER
                else -> EvRangeAlertTier.NORMAL
            }
        }
        else -> when {
            cleanMi < COCKPIT_EV_RED_RANGE_MILES -> EvRangeAlertTier.RED
            cleanMi < COCKPIT_EV_AMBER_RANGE_MILES -> EvRangeAlertTier.AMBER
            else -> EvRangeAlertTier.NORMAL
        }
    }
    return when {
        thresholdTier == EvRangeAlertTier.RED || upstreamTier == EvRangeAlertTier.RED ->
            EvRangeAlertTier.RED
        thresholdTier == EvRangeAlertTier.AMBER || upstreamTier == EvRangeAlertTier.AMBER ->
            EvRangeAlertTier.AMBER
        else -> EvRangeAlertTier.NORMAL
    }
}

private fun cockpitEvTierTint(tier: EvRangeAlertTier, normalColor: Color): Color = when (tier) {
    EvRangeAlertTier.RED -> CockpitEvRedAccent
    EvRangeAlertTier.AMBER -> CockpitEvAmberAccent
    EvRangeAlertTier.NORMAL -> normalColor
}

/**
 * Compact active-navigation trip info bar for the phone app Cockpit tab.
 * Syncs live with TomTom route state (ETA clock time, remaining distance respecting
 * Imperial/Metric preference, and remaining duration), appends live EV battery/range
 * and estimated arrival readout when driving an EV with active telemetry, and stays
 * hidden when idle.
 */
@Composable
internal fun CockpitActiveTripInfoBar(
    destinationName: String,
    etaClockText: String,
    distanceText: String,
    remainingTimeText: String,
    trafficDelayMinutes: Int = 0,
    onOpenNavigateTab: () -> Unit,
    evTelemetryOverride: EvTelemetryState? = null,
    useMetricUnitsOverride: Boolean? = null,
    modifier: Modifier = Modifier
) {
    val tc = RadarTheme.colors
    val liveEvTelemetry by RadarAppState.evTelemetryState.collectAsStateWithLifecycle()
    val liveSettings by RadarAppState.settings.collectAsStateWithLifecycle()
    val activeVehicleProfile by RadarAppState.activeVehicleProfile.collectAsStateWithLifecycle()
    val evTelemetry = evTelemetryOverride ?: liveEvTelemetry
    val useMetricUnits = useMetricUnitsOverride ?: liveSettings.useMetricUnits
    val activeEfficiencyUnit = activeVehicleProfile.resolvedEvEfficiencyUnit(useMetricUnits)

    val currentEvSummary = formatCockpitEvCurrentSummary(evTelemetry, useMetricUnits)
    val arrivalEvSummary = formatCockpitEvArrivalSummary(evTelemetry, useMetricUnits)
    val efficiencyEvSummary = formatCockpitEvEfficiencySummary(
        evTelemetry = evTelemetry,
        useMetricUnits = useMetricUnits,
        efficiencyUnit = activeEfficiencyUnit
    )
    val currentEvTier = resolveCockpitEvRangeTier(
        rangeMiles = evTelemetry.currentRangeMiles,
        upstreamTier = evTelemetry.freeDriveAlertTier,
        useMetricUnits = useMetricUnits
    )
    val arrivalEvTier = resolveCockpitEvRangeTier(
        rangeMiles = evTelemetry.estimatedArrivalRangeMiles,
        upstreamTier = evTelemetry.arrivalAlertTier,
        useMetricUnits = useMetricUnits
    )

    val remainingAccent = when {
        trafficDelayMinutes >= 5 -> tc.dangerAccent
        trafficDelayMinutes >= 2 -> tc.warningAccent
        else -> tc.successAccent
    }
    Card(
        colors = CardDefaults.cardColors(containerColor = tc.card),
        border = BorderStroke(
            tc.cardBorderWidth,
            if (tc.isBanditMode) tc.outline else tc.accent.copy(alpha = 0.55f)
        ),
        shape = RoundedCornerShape(tc.cardCornerRadius),
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(tc.cardCornerRadius))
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

            if (currentEvSummary.isNotEmpty() || efficiencyEvSummary.isNotEmpty()) {
                HorizontalDivider(thickness = 1.dp, color = tc.divider)
                if (currentEvSummary.isNotEmpty()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("cockpit_trip_ev_row"),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        CockpitTripInfoCell(
                            label = "EV BATTERY",
                            value = currentEvSummary,
                            valueColor = cockpitEvTierTint(currentEvTier, tc.textPrimary),
                            valueTestTag = "cockpit_trip_ev_current",
                            modifier = Modifier.weight(1f)
                        )
                        if (arrivalEvSummary.isNotEmpty()) {
                            VerticalDivider(
                                modifier = Modifier.height(30.dp),
                                thickness = 1.dp,
                                color = tc.divider
                            )
                            CockpitTripInfoCell(
                                label = "EST. ARRIVAL",
                                value = arrivalEvSummary,
                                valueColor = cockpitEvTierTint(arrivalEvTier, tc.accent),
                                valueTestTag = "cockpit_trip_ev_arrival",
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
                if (efficiencyEvSummary.isNotEmpty()) {
                    CockpitEvEfficiencySubRow(
                        summary = efficiencyEvSummary,
                        testTag = "cockpit_trip_ev_efficiency"
                    )
                }
            }
        }
    }
}

/**
 * Standalone Phone Cockpit EV Battery & Range readout card.
 *
 * Displays live current battery %, remaining range (`mi` or `km` per [useMetricUnits]), and —
 * when an active trip provides an arrival estimate — estimated arrival battery % plus remaining
 * arrival range. Automatically hides when driving an ICE/Hybrid (`!isElectricSourceActive`) or
 * when EV telemetry is unavailable/stale.
 */
@Composable
internal fun CockpitEvTelemetryCard(
    evTelemetry: EvTelemetryState? = null,
    useMetricUnits: Boolean? = null,
    modifier: Modifier = Modifier
) {
    val liveEvTelemetry by RadarAppState.evTelemetryState.collectAsStateWithLifecycle()
    val liveSettings by RadarAppState.settings.collectAsStateWithLifecycle()
    val activeVehicleProfile by RadarAppState.activeVehicleProfile.collectAsStateWithLifecycle()
    val resolvedEv = evTelemetry ?: liveEvTelemetry
    val resolvedMetric = useMetricUnits ?: liveSettings.useMetricUnits
    val activeEfficiencyUnit = activeVehicleProfile.resolvedEvEfficiencyUnit(resolvedMetric)

    val currentSummary = formatCockpitEvCurrentSummary(resolvedEv, resolvedMetric)
    val efficiencySummary = formatCockpitEvEfficiencySummary(
        evTelemetry = resolvedEv,
        useMetricUnits = resolvedMetric,
        efficiencyUnit = activeEfficiencyUnit
    )
    if (currentSummary.isEmpty() && efficiencySummary.isEmpty()) return

    val arrivalSummary = formatCockpitEvArrivalSummary(resolvedEv, resolvedMetric)
    val currentTier = resolveCockpitEvRangeTier(
        rangeMiles = resolvedEv.currentRangeMiles,
        upstreamTier = resolvedEv.freeDriveAlertTier,
        useMetricUnits = resolvedMetric
    )
    val arrivalTier = resolveCockpitEvRangeTier(
        rangeMiles = resolvedEv.estimatedArrivalRangeMiles,
        upstreamTier = resolvedEv.arrivalAlertTier,
        useMetricUnits = resolvedMetric
    )
    val highestTier = when {
        currentTier == EvRangeAlertTier.RED ||
            (arrivalSummary.isNotEmpty() && arrivalTier == EvRangeAlertTier.RED) -> EvRangeAlertTier.RED
        currentTier == EvRangeAlertTier.AMBER ||
            (arrivalSummary.isNotEmpty() && arrivalTier == EvRangeAlertTier.AMBER) -> EvRangeAlertTier.AMBER
        else -> EvRangeAlertTier.NORMAL
    }

    val tc = RadarTheme.colors
    val borderColor = when (highestTier) {
        EvRangeAlertTier.RED -> CockpitEvRedAccent.copy(alpha = 0.85f)
        EvRangeAlertTier.AMBER -> CockpitEvAmberAccent.copy(alpha = 0.80f)
        EvRangeAlertTier.NORMAL -> if (tc.isBanditMode) tc.outline else tc.accent.copy(alpha = 0.55f)
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = tc.card),
        border = BorderStroke(tc.cardBorderWidth, borderColor),
        shape = RoundedCornerShape(tc.cardCornerRadius),
        modifier = modifier
            .fillMaxWidth()
            .testTag("cockpit_ev_telemetry_card")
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
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Bolt,
                        contentDescription = "EV Battery & Range",
                        tint = cockpitEvTierTint(highestTier, tc.accent),
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = "EV Battery & Range",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = tc.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                if (highestTier != EvRangeAlertTier.NORMAL) {
                    val badgeColor = if (highestTier == EvRangeAlertTier.RED) {
                        CockpitEvRedAccent
                    } else {
                        CockpitEvAmberAccent
                    }
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = badgeColor.copy(alpha = 0.16f),
                        border = BorderStroke(1.dp, badgeColor.copy(alpha = 0.65f)),
                        modifier = Modifier.testTag("cockpit_ev_alert_badge")
                    ) {
                        Text(
                            text = if (highestTier == EvRangeAlertTier.RED) "CRITICAL RANGE" else "LOW RANGE",
                            fontFamily = MonoFontFamily,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = badgeColor,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                        )
                    }
                }
            }

            if (currentSummary.isNotEmpty()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    CockpitTripInfoCell(
                        label = "CURRENT",
                        value = currentSummary,
                        valueColor = cockpitEvTierTint(currentTier, tc.textPrimary),
                        valueTestTag = "cockpit_ev_card_current",
                        modifier = Modifier.weight(1f)
                    )
                    if (arrivalSummary.isNotEmpty()) {
                        VerticalDivider(
                            modifier = Modifier.height(30.dp),
                            thickness = 1.dp,
                            color = tc.divider
                        )
                        CockpitTripInfoCell(
                            label = "EST. ARRIVAL",
                            value = arrivalSummary,
                            valueColor = cockpitEvTierTint(arrivalTier, tc.accent),
                            valueTestTag = "cockpit_ev_card_arrival",
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
            if (efficiencySummary.isNotEmpty()) {
                CockpitEvEfficiencySubRow(
                    summary = efficiencySummary,
                    testTag = "cockpit_ev_card_efficiency"
                )
            }
        }
    }
}

@Composable
private fun CockpitEvEfficiencySubRow(
    summary: String,
    testTag: String,
    modifier: Modifier = Modifier
) {
    val tc = RadarTheme.colors
    Row(
        modifier = modifier
            .fillMaxWidth()
            .testTag(testTag),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = summary,
            fontFamily = MonoFontFamily,
            fontWeight = FontWeight.SemiBold,
            style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
            color = tc.textSecondary,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis
        )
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
