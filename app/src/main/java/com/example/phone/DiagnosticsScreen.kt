package com.example.phone

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.BluetoothSearching
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.state.AircraftTarget
import com.example.state.EnforcementRiskState
import com.example.state.PollingModeState
import com.example.state.TelemetryStats
import com.example.state.UnidenAutomationState
import com.example.state.UnidenConnectionState
import com.example.ui.theme.CockpitCard
import com.example.ui.theme.CockpitCardElevated
import com.example.ui.theme.CockpitDivider
import com.example.ui.theme.CockpitObsidian
import com.example.ui.theme.CockpitOutline
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.ElectricCyanDim
import com.example.ui.theme.LaserCrimson
import com.example.ui.theme.LaserCrimsonDim
import com.example.ui.theme.MonoFontFamily
import com.example.ui.theme.RadarAmber
import com.example.ui.theme.RadarAmberDim
import com.example.ui.theme.RadarTheme
import com.example.ui.theme.SignalEmerald
import com.example.ui.theme.SignalEmeraldDim
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import com.example.uniden.BleHexPacketEntry
import com.example.uniden.BlePacketDirection
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class DiagnosticsPacketFilter(val label: String) {
    ALL("All"),
    RX("RX Only"),
    TX("TX Cmds"),
    UNMAPPED("Unmapped / Missed"),
    GATT("GATT Events")
}

@Composable
fun DiagnosticsScreen(
    viewModel: RadarHudViewModel,
    onNavigateBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val entries by viewModel.bleHexPackets.collectAsStateWithLifecycle()
    val isPaused by viewModel.bleHexPaused.collectAsStateWithLifecycle()
    val totalCaptured by viewModel.bleTotalPacketsCaptured.collectAsStateWithLifecycle()
    val unidenState by viewModel.unidenConnectionState.collectAsStateWithLifecycle()
    val telemetryStats by viewModel.telemetryStats.collectAsStateWithLifecycle()
    val isScanningBle by viewModel.isScanningBle.collectAsStateWithLifecycle()
    val r8Muted by viewModel.r8Muted.collectAsStateWithLifecycle()
    val pollingMode by viewModel.pollingModeState.collectAsStateWithLifecycle()
    val unidenAutomation by viewModel.unidenAutomation.collectAsStateWithLifecycle()
    val enforcementRisk by viewModel.enforcementRisk.collectAsStateWithLifecycle()
    val aircraftTargets by viewModel.aircraftTargets.collectAsStateWithLifecycle()

    DiagnosticsContent(
        entries = entries,
        totalCaptured = totalCaptured,
        isPaused = isPaused,
        unidenState = unidenState,
        telemetryStats = telemetryStats,
        isScanningBle = isScanningBle,
        r8Muted = r8Muted,
        onNavigateBack = onNavigateBack,
        onTogglePause = { viewModel.toggleBleHexPause() },
        onClear = { viewModel.clearBleHexPackets() },
        onExportText = { viewModel.exportBleHexReport() },
        onSendMuteTx = { viewModel.toggleMuteR8() },
        onSendMarkTx = { viewModel.sendUserMarkR8() },
        onToggleScanBle = {
            if (isScanningBle) viewModel.stopBleScan() else viewModel.startBleScan()
        },
        modifier = modifier,
        pollingMode = pollingMode,
        unidenAutomation = unidenAutomation,
        enforcementRisk = enforcementRisk,
        aircraftTargets = aircraftTargets
    )
}

@Composable
fun DiagnosticsContent(
    entries: List<BleHexPacketEntry>,
    totalCaptured: Long,
    isPaused: Boolean,
    unidenState: UnidenConnectionState,
    telemetryStats: TelemetryStats,
    isScanningBle: Boolean,
    r8Muted: Boolean,
    onNavigateBack: () -> Unit,
    onTogglePause: () -> Unit,
    onClear: () -> Unit,
    onExportText: () -> String,
    onSendMuteTx: () -> Unit,
    onSendMarkTx: () -> Unit,
    onToggleScanBle: () -> Unit,
    modifier: Modifier = Modifier,
    pollingMode: PollingModeState = PollingModeState(),
    unidenAutomation: UnidenAutomationState = UnidenAutomationState(),
    enforcementRisk: EnforcementRiskState = EnforcementRiskState(),
    aircraftTargets: List<AircraftTarget> = emptyList()
) {
    var selectedFilter by rememberSaveable { mutableStateOf(DiagnosticsPacketFilter.ALL) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var copiedNotice by remember { mutableStateOf(false) }
    val clipboard = LocalClipboardManager.current
    val timeFormatter = remember { SimpleDateFormat("HH:mm:ss.SSS", Locale.US) }

    val unmappedCount = remember(entries) { entries.count { !it.isParserMatch } }

    val filteredEntries = remember(entries, selectedFilter, searchQuery) {
        val byDir = when (selectedFilter) {
            DiagnosticsPacketFilter.ALL -> entries
            DiagnosticsPacketFilter.RX -> entries.filter {
                it.direction == BlePacketDirection.RX_NOTIFY || it.direction == BlePacketDirection.RX_READ
            }
            DiagnosticsPacketFilter.TX -> entries.filter { it.direction == BlePacketDirection.TX_WRITE }
            DiagnosticsPacketFilter.UNMAPPED -> entries.filter { !it.isParserMatch }
            DiagnosticsPacketFilter.GATT -> entries.filter { it.direction == BlePacketDirection.GATT_EVENT }
        }
        val trimmed = searchQuery.trim()
        if (trimmed.isEmpty()) {
            byDir
        } else {
            val needle = trimmed.lowercase(Locale.US)
            byDir.filter { entry ->
                entry.hexBytes.lowercase(Locale.US).contains(needle) ||
                    entry.characteristicUuid.lowercase(Locale.US).contains(needle) ||
                    entry.parseSummary.lowercase(Locale.US).contains(needle) ||
                    entry.asciiPreview.lowercase(Locale.US).contains(needle)
            }
        }
    }

    val isConnected = unidenState is UnidenConnectionState.Connected

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .testTag("diagnostics_hex_stream_list"),
        contentPadding = PaddingValues(start = 16.dp, top = 12.dp, end = 16.dp, bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Header bar
        item(key = "diag_header") {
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
                    IconButton(
                        onClick = onNavigateBack,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("diagnostics_back_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back",
                            tint = ElectricCyan
                        )
                    }
                    Column {
                        Text(
                            text = "Diagnostics",
                            style = MaterialTheme.typography.headlineMedium
                        )
                        Text(
                            text = "Uniden R8 BLE Hex Byte Stream",
                            style = MaterialTheme.typography.bodySmall,
                            color = TextSecondary
                        )
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = onTogglePause,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("diagnostics_pause_button")
                    ) {
                        Icon(
                            imageVector = if (isPaused) Icons.Default.PlayArrow else Icons.Default.Pause,
                            contentDescription = if (isPaused) "Resume stream" else "Pause stream",
                            tint = if (isPaused) SignalEmerald else ElectricCyan
                        )
                    }
                    IconButton(
                        onClick = {
                            clipboard.setText(AnnotatedString(onExportText()))
                            copiedNotice = true
                        },
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("diagnostics_copy_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.ContentCopy,
                            contentDescription = "Copy raw hex stream",
                            tint = if (copiedNotice) SignalEmerald else TextSecondary
                        )
                    }
                    IconButton(
                        onClick = {
                            copiedNotice = false
                            onClear()
                        },
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("diagnostics_clear_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.DeleteSweep,
                            contentDescription = "Clear hex stream",
                            tint = TextSecondary
                        )
                    }
                }
            }
        }

        if (copiedNotice) {
            item(key = "diag_copied_notice") {
                Text(
                    text = "Copied ${entries.size} BLE frame(s) to clipboard.",
                    style = MaterialTheme.typography.labelSmall,
                    color = SignalEmerald
                )
            }
        }

        // BLE GATT Link & TX Command Probe Card
        item(key = "diag_status_card") {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                border = BorderStroke(
                    1.dp,
                    when {
                        unmappedCount > 0 -> RadarAmber.copy(alpha = 0.7f)
                        isConnected -> SignalEmerald.copy(alpha = 0.65f)
                        else -> ElectricCyan.copy(alpha = 0.4f)
                    }
                ),
                shape = RoundedCornerShape(18.dp)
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
                                tint = ElectricCyan
                            )
                            Column {
                                val statusText = when (unidenState) {
                                    is UnidenConnectionState.Connected ->
                                        "Connected: ${unidenState.deviceName} (${unidenState.deviceAddress})"
                                    is UnidenConnectionState.Connecting ->
                                        "Connecting to ${unidenState.deviceName}..."
                                    is UnidenConnectionState.Scanning ->
                                        "Scanning for Uniden R8..."
                                    is UnidenConnectionState.PairingRequired -> unidenState.message
                                    is UnidenConnectionState.Error -> unidenState.message
                                    UnidenConnectionState.Disconnected ->
                                        "Disconnected • Connect R8 or tap a TX probe"
                                }
                                Text(
                                    text = statusText,
                                    style = MaterialTheme.typography.titleMedium
                                )
                                val rssiPart = telemetryStats.rssiDbm?.let { " • RSSI $it dBm" } ?: ""
                                Text(
                                    text = "Captured $totalCaptured • Parsed ${telemetryStats.alertsParsed} • Buffered ${entries.size}/250$rssiPart" +
                                        if (isPaused) " • PAUSED" else "",
                                    fontFamily = MonoFontFamily,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (isPaused) RadarAmber else TextSecondary
                                )
                            }
                        }

                        if (unmappedCount > 0) {
                            val colors = RadarTheme.colors
                            SolidStatusBadge(
                                text = "$unmappedCount MISSED",
                                containerColor = colors.dangerBg,
                                contentColor = colors.onDanger
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = onSendMuteTx,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("diagnostics_tx_mute_button")
                        ) {
                            Icon(
                                imageVector = if (r8Muted) {
                                    Icons.AutoMirrored.Filled.VolumeOff
                                } else {
                                    Icons.AutoMirrored.Filled.VolumeUp
                                },
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = if (r8Muted) "Unmute" else "Mute",
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.labelMedium
                            )
                        }
                        OutlinedButton(
                            onClick = onSendMarkTx,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("diagnostics_tx_mark_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.BookmarkAdd,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = "Mark",
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.labelMedium
                            )
                        }
                        FilledTonalButton(
                            onClick = onToggleScanBle,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("diagnostics_scan_ble_button")
                        ) {
                            if (isScanningBle) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(14.dp),
                                    strokeWidth = 2.dp
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(
                                    text = "Stop",
                                    maxLines = 1,
                                    softWrap = false,
                                    style = MaterialTheme.typography.labelMedium
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.BluetoothSearching,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(
                                    text = "Scan",
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis,
                                    style = MaterialTheme.typography.labelMedium
                                )
                            }
                        }
                    }
                }
            }
        }

        // Intelligence & Quota Health Card
        item(key = "diag_intelligence_quota") {
            val leCount = aircraftTargets.count { it.isLikelyLawEnforcementOrbit }
            val orbitCount = aircraftTargets.count { it.orbitDetected }
            val feedName = aircraftTargets.firstOrNull()?.feedSource ?: "Standby"
            Surface(
                color = CockpitCardElevated,
                border = BorderStroke(1.dp, ElectricCyan.copy(alpha = 0.45f)),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("diagnostics_intelligence_card")
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = "INTELLIGENCE, POLLING & QUOTA HEALTH",
                        style = MaterialTheme.typography.labelSmall,
                        color = ElectricCyan
                    )
                    Text(
                        text = "Polling: ${pollingMode.tier.label} (SABRE ${pollingMode.sabreIntervalSec}s • Air ${pollingMode.aircraftIntervalSec}s • Saved ${pollingMode.estimatedCallsSaved} calls)",
                        fontFamily = MonoFontFamily,
                        fontSize = 11.sp,
                        color = TextPrimary
                    )
                    Text(
                        text = "R8 Mode: ${unidenAutomation.activeMode.displayName} (${if (unidenAutomation.autoModeEnabled) "Auto" else "Manual"}) • BSM Filtered: ${unidenAutomation.bsmFilteredCount}" +
                            (unidenAutomation.lastBsmReason?.let { " [$it]" } ?: ""),
                        fontFamily = MonoFontFamily,
                        fontSize = 11.sp,
                        color = TextPrimary
                    )
                    Text(
                        text = "Risk Score: ${enforcementRisk.score}/100 (${enforcementRisk.tier.label}) • Aircraft: ${aircraftTargets.size} ($leCount LE / $orbitCount Orbit via $feedName)",
                        fontFamily = MonoFontFamily,
                        fontSize = 11.sp,
                        color = TextSecondary
                    )
                }
            }
        }

        // Uniden R8 Protocol Framing Reference Card
        item(key = "diag_protocol_spec") {
            Surface(
                color = CockpitCardElevated,
                border = BorderStroke(1.dp, CockpitOutline),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = "R8 / R8w DUAL PROTOCOL SUPPORT",
                        style = MaterialTheme.typography.labelSmall,
                        color = ElectricCyan
                    )
                    Text(
                        text = "R8w CSV (6EB675AB): <Active>,<Mute>,<Band:KA/K/X/LA>,<Dir>,<Sig>,[Freq] • POI: 15005991",
                        fontFamily = MonoFontFamily,
                        fontSize = 11.sp,
                        color = TextPrimary
                    )
                    Text(
                        text = "Legacy Bin (B612/B611): AA 55 <Type> <Band: 01=X 02=K 03=Ka 04=Laser> <Sig> <Dir> <Flags>",
                        fontFamily = MonoFontFamily,
                        fontSize = 11.sp,
                        color = TextSecondary
                    )
                }
            }
        }

        // Filter Chips + Hex Search Bar
        item(key = "diag_filters_search") {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    DiagnosticsPacketFilter.entries.forEach { filter ->
                        val count = when (filter) {
                            DiagnosticsPacketFilter.ALL -> entries.size
                            DiagnosticsPacketFilter.RX -> entries.count {
                                it.direction == BlePacketDirection.RX_NOTIFY || it.direction == BlePacketDirection.RX_READ
                            }
                            DiagnosticsPacketFilter.TX -> entries.count { it.direction == BlePacketDirection.TX_WRITE }
                            DiagnosticsPacketFilter.UNMAPPED -> unmappedCount
                            DiagnosticsPacketFilter.GATT -> entries.count { it.direction == BlePacketDirection.GATT_EVENT }
                        }
                        FilterChip(
                            selected = selectedFilter == filter,
                            onClick = { selectedFilter = filter },
                            label = {
                                Text(
                                    text = "${filter.label} ($count)",
                                    style = MaterialTheme.typography.labelSmall
                                )
                            },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = if (filter == DiagnosticsPacketFilter.UNMAPPED && count > 0) {
                                    RadarAmberDim
                                } else {
                                    ElectricCyanDim
                                },
                                selectedLabelColor = if (filter == DiagnosticsPacketFilter.UNMAPPED && count > 0) {
                                    RadarAmber
                                } else {
                                    ElectricCyan
                                }
                            ),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("diagnostics_filter_${filter.name.lowercase(Locale.US)}")
                        )
                    }
                }

                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("diagnostics_search_input"),
                    label = { Text("Filter hex bytes, UUID, or parser summary") },
                    placeholder = { Text("e.g. AA 55, B612, Unmapped") },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                    trailingIcon = {
                        if (searchQuery.isNotEmpty()) {
                            IconButton(
                                onClick = { searchQuery = "" },
                                modifier = Modifier.size(48.dp)
                            ) {
                                Icon(Icons.Default.Close, contentDescription = "Clear filter")
                            }
                        }
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp)
                )
            }
        }

        // Raw Hex Packet List
        if (filteredEntries.isEmpty()) {
            item(key = "diag_empty_state") {
                Surface(
                    color = CockpitObsidian,
                    border = BorderStroke(1.dp, CockpitOutline.copy(alpha = 0.7f)),
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(28.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Terminal,
                                contentDescription = null,
                                tint = TextMuted,
                                modifier = Modifier.size(32.dp)
                            )
                            Text(
                                text = if (entries.isEmpty()) {
                                    "No raw BLE hex packets captured yet.\nConnect your Uniden R8 or press Mute TX / Mark TX above to inspect live frames."
                                } else {
                                    "No frames match filter '${selectedFilter.label}'" +
                                        if (searchQuery.isNotBlank()) " and \"$searchQuery\"." else "."
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                color = TextMuted,
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                }
            }
        } else {
            items(filteredEntries, key = { it.id }) { entry ->
                DiagnosticsHexPacketRow(
                    entry = entry,
                    timeText = timeFormatter.format(Date(entry.timestampMs))
                )
            }
        }
    }
}

@Composable
private fun DiagnosticsHexPacketRow(
    entry: BleHexPacketEntry,
    timeText: String
) {
    val colors = RadarTheme.colors
    val dirBg = when {
        !entry.isParserMatch -> colors.dangerBg
        entry.direction == BlePacketDirection.TX_WRITE -> colors.warningBg
        entry.direction == BlePacketDirection.RX_NOTIFY -> colors.successBg
        entry.direction == BlePacketDirection.RX_READ -> colors.infoBg
        else -> colors.cardElevated
    }
    val dirFg = when {
        !entry.isParserMatch -> colors.onDanger
        entry.direction == BlePacketDirection.TX_WRITE -> colors.onWarning
        entry.direction == BlePacketDirection.RX_NOTIFY -> colors.onSuccess
        entry.direction == BlePacketDirection.RX_READ -> colors.onInfo
        else -> colors.textPrimary
    }

    Surface(
        color = colors.card,
        border = BorderStroke(
            width = if (!entry.isParserMatch) 1.5.dp else 1.dp,
            color = if (!entry.isParserMatch) colors.dangerBg else colors.outline
        ),
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("diagnostics_packet_row_${entry.id}")
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = timeText,
                    fontFamily = MonoFontFamily,
                    fontSize = 11.sp,
                    color = colors.textMuted
                )
                Surface(
                    color = dirBg,
                    shape = RoundedCornerShape(5.dp)
                ) {
                    Text(
                        text = entry.direction.badge,
                        fontFamily = MonoFontFamily,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        color = dirFg,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
                Text(
                    text = entry.characteristicUuid,
                    fontFamily = MonoFontFamily,
                    fontSize = 12.sp,
                    color = colors.accent,
                    fontWeight = FontWeight.SemiBold
                )
                if (entry.byteCount > 0) {
                    Text(
                        text = "${entry.byteCount}B",
                        fontFamily = MonoFontFamily,
                        fontSize = 11.sp,
                        color = colors.textSecondary
                    )
                }
                Spacer(modifier = Modifier.weight(1f))
                if (entry.direction == BlePacketDirection.RX_NOTIFY ||
                    entry.direction == BlePacketDirection.RX_READ
                ) {
                    Surface(
                        color = if (entry.isParserMatch) colors.successBg else colors.dangerBg,
                        shape = RoundedCornerShape(5.dp)
                    ) {
                        Text(
                            text = if (entry.isParserMatch) "MATCH" else "MISSED",
                            fontFamily = MonoFontFamily,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (entry.isParserMatch) colors.onSuccess else colors.onDanger,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }
            }

            Text(
                text = entry.hexBytes,
                fontFamily = MonoFontFamily,
                fontSize = 12.sp,
                lineHeight = 16.sp,
                fontWeight = FontWeight.SemiBold,
                color = colors.textPrimary,
                modifier = Modifier.fillMaxWidth()
            )

            if (entry.asciiPreview.isNotBlank()) {
                Surface(
                    color = CockpitCardElevated,
                    shape = RoundedCornerShape(6.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "ASCII: ${entry.asciiPreview}",
                        fontFamily = MonoFontFamily,
                        fontSize = 11.sp,
                        lineHeight = 15.sp,
                        color = ElectricCyan,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }

            HorizontalDivider(color = CockpitDivider.copy(alpha = 0.5f))

            Text(
                text = entry.parseSummary,
                fontFamily = MonoFontFamily,
                fontSize = 11.sp,
                color = if (!entry.isParserMatch) RadarAmber else TextSecondary
            )
        }
    }
}
