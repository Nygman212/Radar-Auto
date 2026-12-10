package com.example.phone

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ui.theme.LaserCrimson
import com.example.ui.theme.MonoFontFamily
import com.example.ui.theme.RadarAmber
import com.example.ui.theme.RadarTheme
import com.example.ui.theme.SignalEmerald
import com.example.uniden.BinderSafeClipboard
import com.example.uniden.BleHexPacketEntry
import com.example.uniden.BlePacketDirection
import com.example.uniden.BlePacketLogger
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.ui.platform.LocalContext

enum class BleHexFilter(val label: String) {
    ALL("All"),
    RX("RX Only"),
    TX("TX Cmds"),
    UNPARSED("Unmapped / Missed")
}

@Composable
fun BleRawPacketConsoleCard(
    entries: List<BleHexPacketEntry>,
    totalCaptured: Long,
    isPaused: Boolean,
    onTogglePause: () -> Unit,
    onClear: () -> Unit,
    onExportText: () -> String,
    modifier: Modifier = Modifier,
    connectedModelName: String? = null,
    verboseRawBleEnabled: Boolean = false,
    onToggleVerboseRawBle: () -> Unit = {},
    bufferUsedBytes: Long = BlePacketLogger.computeTotalBytes(entries),
    onExportLogFile: (() -> Unit)? = null
) {
    val context = LocalContext.current
    val colors = RadarTheme.colors
    var selectedFilter by rememberSaveable { mutableStateOf(BleHexFilter.ALL) }
    var copiedNotice by remember { mutableStateOf(false) }
    var exportStatusNotice by remember { mutableStateOf<String?>(null) }
    val clipboard = LocalClipboardManager.current
    val timeFormatter = remember { SimpleDateFormat("HH:mm:ss.SSS", Locale.US) }

    val filteredEntries = remember(entries, selectedFilter) {
        when (selectedFilter) {
            BleHexFilter.ALL -> entries
            BleHexFilter.RX -> entries.filter {
                it.direction == BlePacketDirection.RX_NOTIFY || it.direction == BlePacketDirection.RX_READ
            }
            BleHexFilter.TX -> entries.filter { it.direction == BlePacketDirection.TX_WRITE }
            BleHexFilter.UNPARSED -> entries.filter { !it.isParserMatch }
        }
    }

    val triggerExportLog: () -> Unit = {
        copiedNotice = false
        if (onExportLogFile != null) {
            onExportLogFile()
            exportStatusNotice = "Exported ${entries.size} BLE frame(s) (.txt share)"
        } else {
            runCatching {
                val file = BlePacketLogger.shareExportLog(context)
                "Exported ${entries.size} BLE frame(s) (${file.name})"
            }.fold(
                onSuccess = { exportStatusNotice = it },
                onFailure = { err ->
                    exportStatusNotice = "Export failed: ${err.localizedMessage ?: "unknown error"}"
                }
            )
        }
    }

    Card(
        modifier = modifier
            .fillMaxWidth()
            .testTag("ble_hex_console_card"),
        colors = CardDefaults.cardColors(containerColor = colors.card),
        border = BorderStroke(
            colors.cardBorderWidth,
            if (entries.any { !it.isParserMatch }) RadarAmber.copy(alpha = 0.55f) else colors.outline
        ),
        shape = RoundedCornerShape(colors.cardCornerRadius)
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
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Default.Terminal,
                        contentDescription = null,
                        tint = colors.headerText
                    )
                    Column {
                        Text(
                            text = if (!connectedModelName.isNullOrBlank()) {
                                "$connectedModelName Raw BLE Hex Log"
                            } else {
                                "Radar Raw BLE Hex Log"
                            },
                            style = MaterialTheme.typography.titleMedium,
                            color = colors.headerText
                        )
                        Text(
                            text = "Captured: $totalCaptured • Showing: ${filteredEntries.size}/${BlePacketLogger.MAX_ENTRIES} • ${BlePacketLogger.formatUsedSpace(bufferUsedBytes)} / ${BlePacketLogger.formatMaxSpace()} FIFO" +
                                if (isPaused) " • PAUSED" else "",
                            fontFamily = MonoFontFamily,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (isPaused) RadarAmber else colors.textSecondary
                        )
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = onTogglePause,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("ble_hex_pause_button")
                    ) {
                        Icon(
                            imageVector = if (isPaused) Icons.Default.PlayArrow else Icons.Default.Pause,
                            contentDescription = if (isPaused) "Resume BLE packet capture" else "Pause BLE packet capture",
                            tint = if (isPaused) SignalEmerald else colors.accent
                        )
                    }
                    IconButton(
                        onClick = {
                            exportStatusNotice = null
                            val rawText = runCatching { onExportText() }
                                .getOrElse { BlePacketLogger.buildClipboardSafeLogText(context = context) }
                            val result = BinderSafeClipboard.copyTextSafely(
                                context = context,
                                rawText = com.example.service.ApiKeyVault.redactSecrets(rawText),
                                clipboard = clipboard,
                                label = "RadarHUD BLE Hex Log"
                            )
                            copiedNotice = result.copied
                            if (result.wasTruncated && result.copied) {
                                exportStatusNotice = "Copied latest ~240 KB — use Export Log for full file"
                            } else if (!result.copied) {
                                exportStatusNotice = "Clipboard copy failed — use Export Log for full file"
                            }
                        },
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("ble_hex_copy_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.ContentCopy,
                            contentDescription = "Copy raw BLE hex log",
                            tint = if (copiedNotice) SignalEmerald else colors.textSecondary
                        )
                    }
                    IconButton(
                        onClick = {
                            copiedNotice = false
                            exportStatusNotice = null
                            onClear()
                        },
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("ble_hex_clear_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.DeleteSweep,
                            contentDescription = "Clear BLE packet log",
                            tint = colors.textSecondary
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilledTonalButton(
                    onClick = triggerExportLog,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("ble_hex_export_log_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Share,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "Export Log (.txt)",
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                        softWrap = false
                    )
                }
                OutlinedButton(
                    onClick = {
                        copiedNotice = false
                        exportStatusNotice = "Cleared BLE hex log buffer."
                        onClear()
                    },
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("ble_hex_clear_log_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.DeleteSweep,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "Clear Log",
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }

            if (copiedNotice) {
                Text(
                    text = "Copied ${entries.size} BLE frame(s) to clipboard.",
                    style = MaterialTheme.typography.labelSmall,
                    color = SignalEmerald
                )
            }
            if (!exportStatusNotice.isNullOrBlank()) {
                Text(
                    text = exportStatusNotice!!,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (exportStatusNotice!!.startsWith("Export failed")) RadarAmber else SignalEmerald,
                    modifier = Modifier.testTag("ble_hex_export_status")
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                BleHexFilter.entries.forEach { filter ->
                    val count = when (filter) {
                        BleHexFilter.ALL -> entries.size
                        BleHexFilter.RX -> entries.count {
                            it.direction == BlePacketDirection.RX_NOTIFY || it.direction == BlePacketDirection.RX_READ
                        }
                        BleHexFilter.TX -> entries.count { it.direction == BlePacketDirection.TX_WRITE }
                        BleHexFilter.UNPARSED -> entries.count { !it.isParserMatch }
                    }
                    val isSelected = selectedFilter == filter
                    FilterChip(
                        selected = isSelected,
                        onClick = { selectedFilter = filter },
                        label = {
                            Text(
                                text = "${filter.label} ($count)",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (isSelected) colors.onAccentContainer else colors.textSecondary,
                                maxLines = 1,
                                softWrap = false
                            )
                        },
                        colors = FilterChipDefaults.filterChipColors(
                            containerColor = colors.canvas,
                            labelColor = colors.textSecondary,
                            selectedContainerColor = colors.accentContainer,
                            selectedLabelColor = colors.onAccentContainer
                        ),
                        border = FilterChipDefaults.filterChipBorder(
                            enabled = true,
                            selected = isSelected,
                            borderColor = colors.outline,
                            selectedBorderColor = colors.accent,
                            borderWidth = 1.dp,
                            selectedBorderWidth = 1.2.dp
                        ),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("ble_hex_filter_${filter.name.lowercase(Locale.US)}")
                    )
                }
                FilterChip(
                    selected = verboseRawBleEnabled,
                    onClick = onToggleVerboseRawBle,
                    label = {
                        Text(
                            text = if (verboseRawBleEnabled) "Verbose Raw: ON" else "Verbose Raw: OFF",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (verboseRawBleEnabled) RadarAmber else colors.textSecondary,
                            maxLines = 1,
                            softWrap = false
                        )
                    },
                    colors = FilterChipDefaults.filterChipColors(
                        containerColor = colors.canvas,
                        labelColor = colors.textSecondary,
                        selectedContainerColor = RadarAmber.copy(alpha = 0.18f),
                        selectedLabelColor = RadarAmber
                    ),
                    border = FilterChipDefaults.filterChipBorder(
                        enabled = true,
                        selected = verboseRawBleEnabled,
                        borderColor = colors.outline,
                        selectedBorderColor = RadarAmber,
                        borderWidth = 1.dp,
                        selectedBorderWidth = 1.2.dp
                    ),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("ble_hex_verbose_raw_toggle")
                )
            }

            Surface(
                color = colors.canvas,
                border = BorderStroke(1.dp, colors.outline.copy(alpha = 0.7f)),
                shape = RoundedCornerShape(colors.cardCornerRadius),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(260.dp)
            ) {
                if (filteredEntries.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(16.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Terminal,
                                contentDescription = null,
                                tint = colors.textMuted
                            )
                            Text(
                                text = if (entries.isEmpty()) {
                                    if (com.example.BuildConfig.IS_PLAY_STORE) {
                                        "Waiting for raw radar BLE packets...\nConnect detector to inspect byte frames."
                                    } else {
                                        "Waiting for raw radar BLE packets...\nConnect detector or tap Mute / User Mark to inspect byte frames."
                                    }
                                } else {
                                    "No packets match ${selectedFilter.label}."
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.textMuted
                            )
                        }
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxSize()
                            .testTag("ble_hex_packet_list")
                    ) {
                        items(filteredEntries, key = { it.id }) { entry ->
                            BlePacketRow(
                                entry = entry,
                                timeText = timeFormatter.format(Date(entry.timestampMs))
                            )
                            HorizontalDivider(color = colors.divider.copy(alpha = 0.6f))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BlePacketRow(
    entry: BleHexPacketEntry,
    timeText: String
) {
    val colors = RadarTheme.colors
    val badgeColor = when {
        !entry.isParserMatch -> LaserCrimson
        entry.direction == BlePacketDirection.TX_WRITE -> RadarAmber
        entry.direction == BlePacketDirection.RX_NOTIFY -> SignalEmerald
        entry.direction == BlePacketDirection.RX_READ -> colors.accent
        else -> colors.textSecondary
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(
                if (!entry.isParserMatch) LaserCrimson.copy(alpha = 0.08f) else colors.canvas
            )
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = timeText,
                fontFamily = MonoFontFamily,
                fontSize = 10.sp,
                color = colors.textMuted
            )
            Surface(
                color = badgeColor.copy(alpha = 0.18f),
                shape = RoundedCornerShape(4.dp)
            ) {
                Text(
                    text = entry.direction.badge,
                    fontFamily = MonoFontFamily,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    color = badgeColor,
                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                )
            }
            Text(
                text = entry.characteristicUuid,
                fontFamily = MonoFontFamily,
                fontSize = 11.sp,
                color = colors.accent,
                fontWeight = FontWeight.SemiBold
            )
            if (entry.byteCount > 0) {
                Text(
                    text = "${entry.byteCount}B",
                    fontFamily = MonoFontFamily,
                    fontSize = 10.sp,
                    color = colors.textSecondary
                )
            }
            Spacer(modifier = Modifier.weight(1f))
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = entry.hexBytes,
                fontFamily = MonoFontFamily,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                color = colors.textPrimary
            )
            if (entry.asciiPreview.isNotBlank()) {
                Surface(
                    color = colors.cardElevated,
                    shape = RoundedCornerShape(4.dp)
                ) {
                    Text(
                        text = entry.asciiPreview,
                        fontFamily = MonoFontFamily,
                        fontSize = 11.sp,
                        color = colors.textSecondary,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp)
                    )
                }
            }
        }

        Text(
            text = entry.parseSummary,
            fontFamily = MonoFontFamily,
            fontSize = 11.sp,
            color = if (!entry.isParserMatch) RadarAmber else colors.textSecondary
        )
    }
}
