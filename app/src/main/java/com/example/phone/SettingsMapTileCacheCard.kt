package com.example.phone

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.service.MapTileCachePolicy
import com.example.service.MapTileCacheStats
import com.example.state.DEFAULT_MAP_TILE_CACHE_MAX_MB
import com.example.state.MAX_MAP_TILE_CACHE_MAX_MB
import com.example.state.MIN_MAP_TILE_CACHE_MAX_MB
import com.example.state.sanitizeMapTileCacheMaxMb
import com.example.ui.theme.MonoFontFamily
import com.example.ui.theme.RadarTheme
import java.text.NumberFormat
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Settings card showing durable 21-day map tile cache disk usage (configurable 250–750 MB cap),
 * API calls & estimated mobile data saved, and a safe one-tap Clear Map Cache control.
 */
@Composable
internal fun SettingsMapTileCacheCard(
    viewModel: RadarHudViewModel,
    embeddedInAccordion: Boolean = false,
    mapTileCacheMaxMb: Int? = null,
    isMotionLocked: Boolean = false,
    onRequirePassengerConfirm: () -> Unit = {}
) {
    val stats by viewModel.mapTileCacheStats.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val effectiveCapMb = sanitizeMapTileCacheMaxMb(mapTileCacheMaxMb ?: settings.mapTileCacheMaxMb)

    LaunchedEffect(Unit) {
        viewModel.refreshMapTileCacheStats()
    }

    MapTileCacheCardContent(
        stats = stats,
        onRefresh = { viewModel.refreshMapTileCacheStats() },
        onClearCache = { viewModel.clearMapTileCache() },
        embeddedInAccordion = embeddedInAccordion,
        mapTileCacheMaxMb = effectiveCapMb,
        onCommitMapTileCacheMaxMb = { capMb ->
            viewModel.setMapTileCacheMaxMb(sanitizeMapTileCacheMaxMb(capMb))
        },
        isMotionLocked = isMotionLocked,
        onRequirePassengerConfirm = onRequirePassengerConfirm
    )
}

@Composable
internal fun MapTileCacheCardContent(
    stats: MapTileCacheStats,
    onRefresh: () -> Unit,
    onClearCache: () -> Unit,
    embeddedInAccordion: Boolean = false,
    mapTileCacheMaxMb: Int = sanitizeMapTileCacheMaxMb(
        (stats.maxBytes / (1024L * 1024L)).toInt().takeIf { it > 0 } ?: DEFAULT_MAP_TILE_CACHE_MAX_MB
    ),
    onCommitMapTileCacheMaxMb: (Int) -> Unit = {},
    isMotionLocked: Boolean = false,
    onRequirePassengerConfirm: () -> Unit = {}
) {
    val colors = RadarTheme.colors
    var showConfirmClear by rememberSaveable { mutableStateOf(false) }
    val numberFmt = NumberFormat.getIntegerInstance(Locale.US)

    val persistedCapMb = sanitizeMapTileCacheMaxMb(mapTileCacheMaxMb)
    var sliderCapMb by remember(persistedCapMb) {
        mutableFloatStateOf(persistedCapMb.toFloat())
    }
    val previewCapMb = sanitizeMapTileCacheMaxMb(sliderCapMb.roundToInt())
    val effectiveMaxBytes = MapTileCachePolicy.computeCacheMaxBytes(previewCapMb)
    val usedFraction = if (effectiveMaxBytes <= 0L) {
        0f
    } else {
        (stats.usedBytes.toDouble() / effectiveMaxBytes.toDouble()).toFloat().coerceIn(0f, 1f)
    }

    if (showConfirmClear) {
        AlertDialog(
            onDismissRequest = { showConfirmClear = false },
            title = { Text(stringResource(R.string.map_tile_cache_confirm_title)) },
            text = { Text(stringResource(R.string.map_tile_cache_confirm_body)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        showConfirmClear = false
                        if (isMotionLocked) {
                            onRequirePassengerConfirm()
                        } else {
                            onClearCache()
                        }
                    },
                    modifier = Modifier.testTag("confirm_clear_map_cache_button")
                ) {
                    Text(
                        text = stringResource(R.string.map_tile_cache_clear),
                        color = colors.dangerAccent,
                        fontWeight = FontWeight.Bold
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { showConfirmClear = false }) {
                    Text("Cancel")
                }
            }
        )
    }

    Card(
        colors = CardDefaults.cardColors(
            containerColor = if (embeddedInAccordion) colors.cardElevated else colors.card
        ),
        border = BorderStroke(1.dp, colors.outline),
        shape = RoundedCornerShape(if (embeddedInAccordion) 14.dp else 18.dp),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("map_tile_cache_card")
    ) {
        Column(
            modifier = Modifier.padding(if (embeddedInAccordion) 14.dp else 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Default.Storage,
                        contentDescription = null,
                        tint = colors.accent
                    )
                    Column {
                        Text(
                            text = stringResource(R.string.map_tile_cache_title),
                            style = MaterialTheme.typography.titleMedium,
                            color = colors.textPrimary
                        )
                        Text(
                            text = stringResource(R.string.map_tile_cache_subtitle),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.textSecondary
                        )
                    }
                }
                SolidStatusBadge(
                    text = "${stats.retentionDays}D • $previewCapMb MB",
                    containerColor = colors.accentContainer,
                    contentColor = colors.onAccentContainer,
                    modifier = Modifier.testTag("map_cache_cap_badge")
                )
            }

            // Storage Usage Progress
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Storage Used",
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.textSecondary
                    )
                    Text(
                        text = "${stats.formattedUsedMb()} / $previewCapMb MB",
                        fontFamily = MonoFontFamily,
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                        color = colors.textPrimary,
                        modifier = Modifier.testTag("map_cache_storage_text")
                    )
                }
                LinearProgressIndicator(
                    progress = { usedFraction },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(8.dp)
                        .clip(RoundedCornerShape(4.dp)),
                    color = if (usedFraction > 0.85f) colors.warningAccent else colors.accent,
                    trackColor = colors.cardElevated
                )
                Text(
                    text = "${numberFmt.format(stats.cachedTileCount)} cached map tiles on device",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textMuted,
                    modifier = Modifier.testTag("map_cache_tile_count_text")
                )
            }

            // Configurable 250–750 MB Max Cache Size Slider (visible in Standard & Enthusiast)
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = "Max Cache Limit",
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.textPrimary
                        )
                        if (isMotionLocked) {
                            Icon(
                                imageVector = Icons.Default.Lock,
                                contentDescription = "Motion locked",
                                tint = colors.warningAccent,
                                modifier = Modifier.size(14.dp)
                            )
                        }
                    }
                    Text(
                        text = if (previewCapMb == DEFAULT_MAP_TILE_CACHE_MAX_MB) {
                            "$previewCapMb MB (Default)"
                        } else {
                            "$previewCapMb MB"
                        },
                        fontFamily = MonoFontFamily,
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                        color = colors.accent,
                        modifier = Modifier.testTag("map_cache_cap_value_text")
                    )
                }
                Slider(
                    value = sliderCapMb,
                    onValueChange = { raw ->
                        sliderCapMb = sanitizeMapTileCacheMaxMb(raw.roundToInt()).toFloat()
                    },
                    valueRange = MIN_MAP_TILE_CACHE_MAX_MB.toFloat()..MAX_MAP_TILE_CACHE_MAX_MB.toFloat(),
                    steps = 9,
                    onValueChangeFinished = {
                        val committedCapMb = sanitizeMapTileCacheMaxMb(sliderCapMb.roundToInt())
                        if (isMotionLocked) {
                            sliderCapMb = persistedCapMb.toFloat()
                            onRequirePassengerConfirm()
                        } else {
                            sliderCapMb = committedCapMb.toFloat()
                            if (committedCapMb != persistedCapMb) {
                                onCommitMapTileCacheMaxMb(committedCapMb)
                            }
                        }
                    },
                    colors = SliderDefaults.colors(
                        thumbColor = colors.accent,
                        activeTrackColor = colors.accent,
                        inactiveTrackColor = colors.outline
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("map_cache_cap_slider")
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "$MIN_MAP_TILE_CACHE_MAX_MB MB",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.textMuted
                    )
                    Text(
                        text = "$DEFAULT_MAP_TILE_CACHE_MAX_MB MB default",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.textMuted
                    )
                    Text(
                        text = "$MAX_MAP_TILE_CACHE_MAX_MB MB",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.textMuted
                    )
                }
            }

            // API Calls Saved + Estimated Data Saved Metric Chips
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = colors.cardElevated,
                    border = BorderStroke(1.dp, colors.divider),
                    modifier = Modifier.weight(1f)
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.map_tile_cache_api_saved),
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.textSecondary
                        )
                        Text(
                            text = numberFmt.format(stats.apiCallsSaved),
                            fontFamily = MonoFontFamily,
                            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.ExtraBold),
                            color = colors.successAccent,
                            modifier = Modifier.testTag("map_cache_api_saved_value")
                        )
                        Text(
                            text = if (stats.apiCallsSaved + stats.networkFetches > 0L) {
                                "${stats.hitRatePercent}% cache hit rate"
                            } else {
                                "Ready to save calls"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.textMuted,
                            modifier = Modifier.testTag("map_cache_hit_rate_text")
                        )
                    }
                }

                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = colors.cardElevated,
                    border = BorderStroke(1.dp, colors.divider),
                    modifier = Modifier.weight(1f)
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.map_tile_cache_data_saved),
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.textSecondary
                        )
                        Text(
                            text = stats.formattedDataSaved(),
                            fontFamily = MonoFontFamily,
                            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.ExtraBold),
                            color = colors.accent,
                            modifier = Modifier.testTag("map_cache_data_saved_value")
                        )
                        Text(
                            text = "Shared Phone & Auto",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.textMuted
                        )
                    }
                }
            }

            if (!stats.lastStatusMessage.isNullOrBlank()) {
                Text(
                    text = stats.lastStatusMessage,
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.successAccent,
                    modifier = Modifier.testTag("map_cache_status_message")
                )
            }

            // Action Row
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedButton(
                    onClick = onRefresh,
                    enabled = !stats.isClearing,
                    border = BorderStroke(1.dp, colors.outline),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("map_cache_refresh_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Refresh,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = stringResource(R.string.map_tile_cache_refresh),
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                OutlinedButton(
                    onClick = {
                        if (isMotionLocked) {
                            onRequirePassengerConfirm()
                        } else {
                            showConfirmClear = true
                        }
                    },
                    enabled = !stats.isClearing,
                    border = BorderStroke(1.dp, colors.dangerAccent.copy(alpha = 0.65f)),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.dangerAccent),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("map_cache_clear_button")
                ) {
                    Icon(
                        imageVector = if (isMotionLocked) Icons.Default.Lock else Icons.Default.DeleteSweep,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = if (stats.isClearing) "Clearing…" else stringResource(R.string.map_tile_cache_clear_short),
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}
