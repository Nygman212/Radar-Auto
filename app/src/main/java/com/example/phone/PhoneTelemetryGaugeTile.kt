package com.example.phone

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.example.R
import com.example.state.ActiveTelemetryGauge
import com.example.state.TelemetryGaugeState
import com.example.state.TelemetrySlotMode
import com.example.state.TelemetryTripMode
import com.example.ui.theme.MonoFontFamily
import com.example.ui.theme.RadarTheme

/**
 * Single-slot phone telemetry gauge tile rendered beside the speedometer in Cockpit HUD.
 * - Embeds [PhoneTelemetryGaugeCanvasView] for hardware-accelerated, cached-bitmap,
 *   zero-allocation 60 fps rendering of both the circular G-Force meter (with fading comet tail
 *   & 4-way peak-hold markers) and the dynamically scaling Altimeter elevation line graph.
 * - In [TelemetrySlotMode.BOTH], tapping the gauge face swaps between G-Force and Altimeter while
 *   both continue tracking continuously in the background. No-op in single-gauge modes.
 * - Embeds the shared `L / 1 / 2` trip selector with press-and-hold reset on `1` and `2`.
 */
@Composable
fun PhoneTelemetryGaugeTile(
    state: TelemetryGaugeState,
    useMetricUnits: Boolean,
    onTapSwap: () -> Unit,
    onSelectTripMode: (TelemetryTripMode) -> Unit,
    onHoldResetTrip: (TelemetryTripMode) -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false
) {
    val activeFace = state.visibleGauge ?: return
    val colors = RadarTheme.colors
    val canSwap = state.slotMode == TelemetrySlotMode.BOTH
    val primaryValue = state.formatPrimaryValue(useMetricUnits)
    val secondarySummary = state.formatSecondarySummary(useMetricUnits)
    val isGForce = activeFace == ActiveTelemetryGauge.G_FORCE
    val accentColor = if (isGForce) colors.accent else colors.successAccent
    val swapHint = stringResource(R.string.telemetry_tap_to_swap_hint)

    val tileDescription = buildString {
        append(activeFace.label)
        append(" gauge, ")
        append(primaryValue)
        if (secondarySummary.isNotBlank()) {
            append(", ")
            append(secondarySummary)
        }
        append(", trip mode ")
        append(state.tripMode.label)
        if (canSwap) {
            append(". ")
            append(swapHint)
        }
    }

    Surface(
        shape = RoundedCornerShape(if (compact) 12.dp else 14.dp),
        color = colors.cardElevated,
        border = BorderStroke(1.dp, accentColor.copy(alpha = 0.55f)),
        modifier = modifier
            .testTag("phone_telemetry_gauge_tile")
            .semantics { contentDescription = tileDescription }
    ) {
        Column(
            modifier = Modifier.padding(
                horizontal = if (compact) 8.dp else 10.dp,
                vertical = if (compact) 6.dp else 8.dp
            ),
            verticalArrangement = Arrangement.spacedBy(if (compact) 5.dp else 7.dp)
        ) {
            // Interactive Gauge Face (tap-to-swap strictly enabled in BOTH mode only)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .then(
                        if (canSwap) {
                            Modifier.clickable(
                                role = Role.Button,
                                onClickLabel = swapHint,
                                onClick = onTapSwap
                            )
                        } else {
                            Modifier
                        }
                    )
                    .padding(horizontal = 4.dp, vertical = 3.dp)
                    .testTag("phone_telemetry_gauge_face"),
                verticalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = if (isGForce) "G-FORCE" else "ALTIMETER",
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 0.6.sp
                            ),
                            color = accentColor,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (!isGForce && state.isAltitudeLocked) {
                            Text(
                                text = if (state.isBarometricAltitude) "BARO" else "GPS",
                                fontFamily = MonoFontFamily,
                                fontSize = 8.sp,
                                fontWeight = FontWeight.Bold,
                                color = colors.textMuted,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        if (state.tripMode == TelemetryTripMode.LIVE && state.liveAutoClearDeadlineMs != null) {
                            Text(
                                text = "10s",
                                fontFamily = MonoFontFamily,
                                fontSize = 8.sp,
                                fontWeight = FontWeight.Bold,
                                color = colors.warningAccent,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                        if (canSwap) {
                            Icon(
                                imageVector = Icons.Default.SwapHoriz,
                                contentDescription = swapHint,
                                tint = colors.textSecondary,
                                modifier = Modifier
                                    .size(14.dp)
                                    .testTag("phone_telemetry_swap_indicator")
                            )
                        }
                    }
                }

                if (isGForce) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val dialDp = if (compact) 48.dp else 62.dp
                        AndroidView(
                            factory = { ctx ->
                                PhoneTelemetryGaugeCanvasView(ctx).apply {
                                    updateState(state, useMetricUnits, colors.isDark)
                                }
                            },
                            update = { view ->
                                view.updateState(state, useMetricUnits, colors.isDark)
                            },
                            modifier = Modifier
                                .size(dialDp)
                                .testTag("phone_telemetry_gforce_canvas")
                        )

                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Text(
                                text = primaryValue,
                                fontFamily = MonoFontFamily,
                                fontWeight = FontWeight.ExtraBold,
                                fontSize = if (compact) 16.sp else 20.sp,
                                lineHeight = if (compact) 18.sp else 22.sp,
                                style = MaterialTheme.typography.titleMedium.copy(
                                    fontFeatureSettings = "tnum"
                                ),
                                color = colors.textPrimary,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.testTag("phone_telemetry_primary_value")
                            )
                            Text(
                                text = secondarySummary,
                                fontFamily = MonoFontFamily,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = if (compact) 9.5.sp else 11.sp,
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontFeatureSettings = "tnum"
                                ),
                                color = colors.textSecondary,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.testTag("phone_telemetry_secondary_value")
                            )
                        }
                    }
                } else {
                    // Altimeter: live elevation + signed net gain/loss above dynamically scaling line graph
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.Bottom
                        ) {
                            Text(
                                text = primaryValue,
                                fontFamily = MonoFontFamily,
                                fontWeight = FontWeight.ExtraBold,
                                fontSize = if (compact) 15.sp else 18.sp,
                                lineHeight = if (compact) 17.sp else 20.sp,
                                style = MaterialTheme.typography.titleMedium.copy(
                                    fontFeatureSettings = "tnum"
                                ),
                                color = colors.textPrimary,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.testTag("phone_telemetry_primary_value")
                            )
                            Text(
                                text = secondarySummary,
                                fontFamily = MonoFontFamily,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = if (compact) 9.sp else 10.5.sp,
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontFeatureSettings = "tnum"
                                ),
                                color = colors.textSecondary,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.testTag("phone_telemetry_secondary_value")
                            )
                        }
                        AndroidView(
                            factory = { ctx ->
                                PhoneTelemetryGaugeCanvasView(ctx).apply {
                                    updateState(state, useMetricUnits, colors.isDark)
                                }
                            },
                            update = { view ->
                                view.updateState(state, useMetricUnits, colors.isDark)
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(if (compact) 36.dp else 48.dp)
                                .testTag("phone_telemetry_altimeter_canvas")
                        )
                    }
                }
            }

            // Shared L / 1 / 2 Trip Selector with press-and-hold reset on 1 and 2
            TelemetryTripModeSelectorRow(
                selectedMode = state.tripMode,
                liveAutoClearDeadlineMs = state.liveAutoClearDeadlineMs,
                onSelect = onSelectTripMode,
                onHoldReset = onHoldResetTrip,
                testTagPrefix = "phone_telemetry_trip",
                compact = true
            )
        }
    }
}

/**
 * Reusable `L / 1 / 2` trip selector used on both the Phone HUD gauge tile and Phone Settings.
 * - Tap `L`, `1`, or `2` to switch active trip accumulator across both G-Force and Altimeter.
 * - Press-and-hold `1` or `2` to reset both gauges for that trip bucket (haptic confirmation).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun TelemetryTripModeSelectorRow(
    selectedMode: TelemetryTripMode,
    liveAutoClearDeadlineMs: Long?,
    onSelect: (TelemetryTripMode) -> Unit,
    onHoldReset: (TelemetryTripMode) -> Unit,
    testTagPrefix: String,
    modifier: Modifier = Modifier,
    compact: Boolean = false
) {
    val colors = RadarTheme.colors
    val haptic = LocalHapticFeedback.current
    val holdHint = stringResource(R.string.telemetry_trip_selector_caption)

    Row(
        modifier = modifier
            .fillMaxWidth()
            .testTag("${testTagPrefix}_row"),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        TelemetryTripMode.entries.forEach { mode ->
            val selected = selectedMode == mode
            val containerColor = if (selected) colors.accent else colors.card
            val contentColor = if (selected) {
                if (colors.isDark) colors.canvas else colors.onDanger
            } else {
                colors.textPrimary
            }
            val borderColor = if (selected) colors.accent else colors.outline
            val labelText = if (compact) {
                mode.code
            } else {
                "${mode.code} • ${mode.label}"
            }
            val accessibilityText = buildString {
                append(mode.label)
                append(" trip mode")
                if (selected) append(", selected")
                if (mode.supportsHoldReset) {
                    append(". Press and hold to reset ")
                    append(mode.label)
                } else if (liveAutoClearDeadlineMs != null) {
                    append(". Clearing shortly after trip end")
                }
            }

            Box(
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(containerColor)
                    .border(1.dp, borderColor, RoundedCornerShape(10.dp))
                    .combinedClickable(
                        role = Role.Button,
                        onClickLabel = "Select ${mode.label}",
                        onLongClickLabel = if (mode.supportsHoldReset) holdHint else null,
                        onClick = { onSelect(mode) },
                        onLongClick = if (mode.supportsHoldReset) {
                            {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                onHoldReset(mode)
                            }
                        } else {
                            null
                        }
                    )
                    .semantics { contentDescription = accessibilityText }
                    .testTag("${testTagPrefix}_${mode.code.lowercase()}"),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = labelText,
                    fontFamily = MonoFontFamily,
                    fontWeight = FontWeight.Bold,
                    fontSize = if (compact) 13.sp else 12.sp,
                    color = contentColor,
                    maxLines = 1,
                    softWrap = false
                )
            }
        }
    }
}
