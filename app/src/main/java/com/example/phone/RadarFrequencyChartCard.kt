package com.example.phone

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ShowChart
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.heatmap.ChartTimeWindow
import com.example.heatmap.RadarFrequencySeries
import com.example.ui.theme.CockpitCard
import com.example.ui.theme.CockpitCardElevated
import com.example.ui.theme.CockpitDivider
import com.example.ui.theme.CockpitOutline
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.ElectricCyanDim
import com.example.ui.theme.LaserCrimson
import com.example.ui.theme.MonoFontFamily
import com.example.ui.theme.RadarAmber
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextSecondary
import kotlin.math.roundToInt

/**
 * Interactive native Jetpack Compose time-series line/area chart visualizing radar alert
 * frequency over time (**when**) alongside dominant corridor location (**where**).
 *
 * Uses `drawWithCache` so [Path] and gradient [Brush] objects are only rebuilt when series data
 * or canvas dimensions change (zero per-frame draw allocations).
 */
@Composable
fun RadarFrequencyChartCard(
    series: RadarFrequencySeries,
    selectedWindow: ChartTimeWindow,
    onSelectWindow: (ChartTimeWindow) -> Unit,
    modifier: Modifier = Modifier
) {
    val points = series.points
    val defaultIndex = series.peakPoint?.bucketIndex ?: (points.size - 1).coerceAtLeast(0)
    var selectedBucketIndex by rememberSaveable(series.window) { mutableStateOf<Int?>(null) }

    val activeIndex = remember(selectedBucketIndex, points.size, defaultIndex) {
        val candidate = selectedBucketIndex
        if (candidate != null && candidate in points.indices) candidate else defaultIndex
    }
    val activePoint = points.getOrNull(activeIndex)

    Card(
        colors = CardDefaults.cardColors(containerColor = CockpitCard),
        border = BorderStroke(1.dp, CockpitOutline),
        shape = RoundedCornerShape(16.dp),
        modifier = modifier
            .fillMaxWidth()
            .testTag("radar_frequency_chart_card")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.AutoMirrored.Filled.ShowChart, contentDescription = null, tint = ElectricCyan)
                    Column {
                        Text(
                            text = "Alert Frequency Timeline",
                            style = MaterialTheme.typography.titleMedium
                        )
                        val subtitle = if (series.totalHits > 0 && series.topCorridorOverall != null) {
                            "${series.totalHits} hits • Hotspot: ${series.topCorridorOverall}"
                        } else if (series.totalHits > 0) {
                            "${series.totalHits} hits in ${selectedWindow.label} window"
                        } else {
                            "Awaiting radar hits in ${selectedWindow.label}"
                        }
                        Text(
                            text = subtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = TextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                if (series.peakPoint != null) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = ElectricCyanDim,
                        border = BorderStroke(1.dp, ElectricCyan.copy(alpha = 0.45f))
                    ) {
                        Text(
                            text = "PEAK ${series.peakPoint.totalCount}",
                            fontFamily = MonoFontFamily,
                            fontWeight = FontWeight.Bold,
                            style = MaterialTheme.typography.labelSmall,
                            color = ElectricCyan,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                }
            }

            FlowWrapRow(
                horizontalSpacing = 8.dp,
                verticalSpacing = 4.dp
            ) {
                ChartTimeWindow.entries.forEach { window ->
                    val selected = window == selectedWindow
                    FilterChip(
                        selected = selected,
                        onClick = {
                            selectedBucketIndex = null
                            onSelectWindow(window)
                        },
                        label = { Text(window.label) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = ElectricCyanDim,
                            selectedLabelColor = ElectricCyan
                        ),
                        modifier = Modifier.testTag("chart_window_${window.name.lowercase()}")
                    )
                }
            }

            val yMax = remember(series.maxBucketCount) {
                maxOf(series.maxBucketCount, 2)
            }
            val yMid = remember(yMax) { (yMax + 1) / 2 }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(146.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(
                    modifier = Modifier
                        .width(26.dp)
                        .height(128.dp),
                    verticalArrangement = Arrangement.SpaceBetween,
                    horizontalAlignment = Alignment.End
                ) {
                    Text(
                        text = "$yMax",
                        fontFamily = MonoFontFamily,
                        style = MaterialTheme.typography.labelSmall,
                        color = TextMuted
                    )
                    Text(
                        text = "$yMid",
                        fontFamily = MonoFontFamily,
                        style = MaterialTheme.typography.labelSmall,
                        color = TextMuted
                    )
                    Text(
                        text = "0",
                        fontFamily = MonoFontFamily,
                        style = MaterialTheme.typography.labelSmall,
                        color = TextMuted
                    )
                }
                Spacer(modifier = Modifier.width(6.dp))
                val latestPointsState = rememberUpdatedState(points)
                val latestYMaxState = rememberUpdatedState(yMax)
                val latestHasThreatsState = rememberUpdatedState(series.kaLaserHits > 0)
                val latestActiveIndexState = rememberUpdatedState(activeIndex)

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(136.dp)
                        .pointerInput(Unit) {
                            detectTapGestures { offset ->
                                val currentPoints = latestPointsState.value
                                if (currentPoints.isEmpty()) return@detectTapGestures
                                val width = size.width.toFloat().coerceAtLeast(1f)
                                val padPx = 12f
                                val usable = (width - padPx * 2f).coerceAtLeast(1f)
                                val fraction = ((offset.x - padPx) / usable).coerceIn(0f, 1f)
                                val idx = (fraction * (currentPoints.size - 1).coerceAtLeast(1)).roundToInt()
                                    .coerceIn(0, currentPoints.lastIndex)
                                selectedBucketIndex = idx
                            }
                        }
                        .testTag("radar_frequency_chart_canvas")
                ) {
                    Canvas(
                        modifier = Modifier
                            .fillMaxSize()
                            .drawWithCache {
                                val cachedPoints = latestPointsState.value
                                val cachedYMax = latestYMaxState.value
                                val hasThreats = latestHasThreatsState.value
                                val leftPad = 8.dp.toPx()
                                val rightPad = 8.dp.toPx()
                                val topPad = 10.dp.toPx()
                                val bottomPad = 12.dp.toPx()
                                val chartW = (size.width - leftPad - rightPad).coerceAtLeast(1f)
                                val chartH = (size.height - topPad - bottomPad).coerceAtLeast(1f)
                                val count = cachedPoints.size

                                val totalPath = Path()
                                val areaPath = Path()
                                val threatPath = Path()
                                val totalOffsets = ArrayList<Offset>(count)
                                val threatOffsets = ArrayList<Offset>(count)

                                if (count > 0) {
                                    val xStep = if (count > 1) chartW / (count - 1).toFloat() else 0f
                                    for (i in 0 until count) {
                                        val pt = cachedPoints[i]
                                        val x = if (count == 1) leftPad + chartW * 0.5f else leftPad + i * xStep
                                        val yTotal = topPad + chartH * (1f - (pt.totalCount.toFloat() / cachedYMax.toFloat()).coerceIn(0f, 1f))
                                        val yThreat = topPad + chartH * (1f - (pt.kaLaserCount.toFloat() / cachedYMax.toFloat()).coerceIn(0f, 1f))
                                        totalOffsets.add(Offset(x, yTotal))
                                        threatOffsets.add(Offset(x, yThreat))
                                    }

                                    totalPath.moveTo(totalOffsets[0].x, totalOffsets[0].y)
                                    threatPath.moveTo(threatOffsets[0].x, threatOffsets[0].y)
                                    areaPath.moveTo(totalOffsets[0].x, topPad + chartH)
                                    areaPath.lineTo(totalOffsets[0].x, totalOffsets[0].y)

                                    for (i in 1 until totalOffsets.size) {
                                        val prev = totalOffsets[i - 1]
                                        val curr = totalOffsets[i]
                                        val midX = (prev.x + curr.x) * 0.5f
                                        totalPath.cubicTo(midX, prev.y, midX, curr.y, curr.x, curr.y)
                                        areaPath.cubicTo(midX, prev.y, midX, curr.y, curr.x, curr.y)

                                        val tPrev = threatOffsets[i - 1]
                                        val tCurr = threatOffsets[i]
                                        threatPath.cubicTo(midX, tPrev.y, midX, tCurr.y, tCurr.x, tCurr.y)
                                    }
                                    areaPath.lineTo(totalOffsets.last().x, topPad + chartH)
                                    areaPath.close()
                                }

                                val areaBrush = Brush.verticalGradient(
                                    colors = listOf(
                                        ElectricCyan.copy(alpha = 0.28f),
                                        ElectricCyan.copy(alpha = 0.02f)
                                    ),
                                    startY = topPad,
                                    endY = topPad + chartH
                                )
                                val gridDash = PathEffect.dashPathEffect(floatArrayOf(8f, 8f), 0f)

                                onDrawBehind {
                                    // Horizontal gridlines (Top, Mid, Zero)
                                    for (g in 0..2) {
                                        val y = topPad + chartH * (g / 2f)
                                        drawLine(
                                            color = CockpitDivider,
                                            start = Offset(leftPad, y),
                                            end = Offset(leftPad + chartW, y),
                                            strokeWidth = 1.dp.toPx(),
                                            pathEffect = if (g < 2) gridDash else null
                                        )
                                    }

                                    if (totalOffsets.isNotEmpty()) {
                                        drawPath(path = areaPath, brush = areaBrush)

                                        drawPath(
                                            path = totalPath,
                                            color = ElectricCyan,
                                            style = Stroke(
                                                width = 2.6.dp.toPx(),
                                                cap = StrokeCap.Round,
                                                join = StrokeJoin.Round
                                            )
                                        )

                                        if (hasThreats) {
                                            drawPath(
                                                path = threatPath,
                                                color = LaserCrimson,
                                                style = Stroke(
                                                    width = 2.dp.toPx(),
                                                    cap = StrokeCap.Round,
                                                    join = StrokeJoin.Round
                                                )
                                            )
                                        }

                                        // Selected bucket vertical hairline + highlight marker
                                        val currentActiveIdx = latestActiveIndexState.value
                                        val selOffset = totalOffsets.getOrNull(currentActiveIdx)
                                        if (selOffset != null) {
                                            drawLine(
                                                color = RadarAmber.copy(alpha = 0.65f),
                                                start = Offset(selOffset.x, topPad),
                                                end = Offset(selOffset.x, topPad + chartH),
                                                strokeWidth = 1.2.dp.toPx(),
                                                pathEffect = gridDash
                                            )
                                        }

                                        for (i in totalOffsets.indices) {
                                            val ptOffset = totalOffsets[i]
                                            val isSelected = i == currentActiveIdx
                                            val hasHits = cachedPoints[i].totalCount > 0
                                            if (hasHits || isSelected) {
                                                drawCircle(
                                                    color = if (isSelected) RadarAmber else ElectricCyan,
                                                    radius = if (isSelected) 5.5.dp.toPx() else 3.2.dp.toPx(),
                                                    center = ptOffset
                                                )
                                                if (isSelected) {
                                                    drawCircle(
                                                        color = CockpitCard,
                                                        radius = 2.4.dp.toPx(),
                                                        center = ptOffset
                                                    )
                                                }
                                            }
                                            if (cachedPoints[i].kaLaserCount > 0) {
                                                drawCircle(
                                                    color = LaserCrimson,
                                                    radius = 3.dp.toPx(),
                                                    center = threatOffsets[i]
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                    ) {}
                }
            }

            if (points.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 32.dp),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    points.forEachIndexed { idx, pt ->
                        val isSel = idx == activeIndex
                        Text(
                            text = pt.label,
                            fontFamily = MonoFontFamily,
                            fontWeight = if (isSel) FontWeight.Bold else FontWeight.Normal,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (isSel) RadarAmber else TextMuted,
                            maxLines = 1
                        )
                    }
                }
            }

            // Selected time bucket readout ("when" + "where")
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = CockpitCardElevated,
                border = BorderStroke(1.dp, CockpitOutline),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("chart_selected_bucket_detail")
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 9.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (activePoint != null && activePoint.totalCount > 0) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                imageVector = Icons.Default.LocationOn,
                                contentDescription = null,
                                tint = RadarAmber,
                                modifier = Modifier.size(16.dp)
                            )
                            Column {
                                Text(
                                    text = "${activePoint.label} • ${activePoint.topRoadName}",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "${activePoint.totalCount} total • ${activePoint.kaLaserCount} Ka/Laser • ${activePoint.kOtherCount} K/Other",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = TextSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    } else {
                        Text(
                            text = if (series.totalHits == 0) {
                                "Tap chart points after radar hits log to inspect peak hours & corridors."
                            } else {
                                "${activePoint?.label ?: "Window"}: 0 hits recorded • Tap another point"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = TextSecondary,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }

            // Legend
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                ChartLegendItem(color = ElectricCyan, label = "All Visible Hits")
                ChartLegendItem(color = LaserCrimson, label = "Ka / Laser Threats")
                ChartLegendItem(color = RadarAmber, label = "Selected Time Slot")
            }
        }
    }
}

@Composable
private fun ChartLegendItem(
    color: androidx.compose.ui.graphics.Color,
    label: String
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .background(color = color, shape = CircleShape)
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = TextSecondary,
            maxLines = 1
        )
    }
}
