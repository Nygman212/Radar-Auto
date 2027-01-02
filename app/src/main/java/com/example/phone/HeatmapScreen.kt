package com.example.phone

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DoNotDisturbOn
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Traffic
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Upload
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.auto.MapThemeResolver
import com.example.db.AlertSource
import com.example.heatmap.IntelPackCodec
import com.example.heatmap.IntelPackExportOptions
import com.example.heatmap.IntelPackPreviewSummary
import com.example.state.HeatmapBandQuickFilter
import com.example.state.HeatmapRoadControlPin
import com.example.state.HeatmapTimeWindow
import com.example.state.RadarAppState
import com.example.state.RadarBand
import com.example.state.RoadControlSource
import com.example.state.RoadControlType
import com.example.ui.theme.MonoFontFamily
import com.example.ui.theme.RadarTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

internal enum class HeatmapSourceFilter(val label: String) {
    ALL("All Alerts"),
    RADAR("Radar"),
    SABRE("SABRE")
}

/**
 * Pure-JVM resolver for which source-filter chips are visible on the Heatmap filter card.
 * Returns an empty list when Waze/SABRE heatmap overlay is disabled so no standalone Radar chip
 * renders while all radar encounters remain visible.
 */
internal fun resolveVisibleHeatmapSourceFilters(showWazeHeatmap: Boolean): List<HeatmapSourceFilter> {
    return if (!showWazeHeatmap) {
        emptyList()
    } else {
        listOf(HeatmapSourceFilter.ALL, HeatmapSourceFilter.SABRE)
    }
}

/**
 * Pure-JVM resolver mapping the user's selected [HeatmapSourceFilter] and [showWazeHeatmap]
 * toggle to the effective layer filter applied on the Heatmap screen.
 */
internal fun resolveEffectiveHeatmapSourceFilter(
    showWazeHeatmap: Boolean,
    selectedFilter: HeatmapSourceFilter
): HeatmapSourceFilter {
    return when {
        !showWazeHeatmap -> HeatmapSourceFilter.RADAR
        selectedFilter == HeatmapSourceFilter.RADAR -> HeatmapSourceFilter.ALL
        else -> selectedFilter
    }
}

/**
 * Phone-only dedicated Alert Heatmap, Granular Cluster Signature Muting,
 * Directional MRCD Geofences, Weak-Signal Auto-Mute Suggestions, and JSON Backup screen.
 * Intentionally excluded from Android Auto so drivers review historical spots safely on phone.
 *
 * Adapts to a canonical Supporting Pane 2-column layout on Expanded widths (>= 600dp) so the
 * heatmap remains permanently visible while inspecting clusters, suggestions, and mute zones.
 */
@Composable
fun HeatmapScreen(
    viewModel: RadarHudViewModel,
    isExpandedWidth: Boolean = false,
    onShowFeedback: (String, String?, (() -> Unit)?) -> Unit = { _, _, _ -> },
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val colors = RadarTheme.colors

    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val carDarkMode by RadarAppState.carDarkMode.collectAsStateWithLifecycle()
    var initialGpsLocation by remember {
        mutableStateOf(
            viewModel.currentLocation.value?.takeIf {
                it.latitude.isFinite() && it.longitude.isFinite()
            }
        )
    }
    LaunchedEffect(viewModel) {
        val existing = initialGpsLocation
        if (existing != null) {
            HeatmapViewModelDelegate.seedInitialDiscreteRoadControlAnchorIfUnset(
                existing.latitude,
                existing.longitude
            )
            return@LaunchedEffect
        }
        val firstFix = viewModel.currentLocation.first { loc ->
            loc != null && loc.latitude.isFinite() && loc.longitude.isFinite()
        }
        if (firstFix != null) {
            initialGpsLocation = firstFix
            HeatmapViewModelDelegate.seedInitialDiscreteRoadControlAnchorIfUnset(
                firstFix.latitude,
                firstFix.longitude
            )
        }
    }
    val displayRadarEncounters by viewModel.filteredDisplayRadarEncounters.collectAsStateWithLifecycle()
    val displaySabreHistory by viewModel.filteredDisplaySabreHistory.collectAsStateWithLifecycle()
    val spatialClusters by viewModel.spatialHeatmapClusters.collectAsStateWithLifecycle()
    val allGroups by viewModel.heatmapAlertGroups.collectAsStateWithLifecycle()
    val suggestions by viewModel.autoMuteSuggestions.collectAsStateWithLifecycle()
    val savedZones by viewModel.autoMuteZones.collectAsStateWithLifecycle()
    val rejectedSuggestions by viewModel.rejectedSuggestions.collectAsStateWithLifecycle()
    val totalRetainedCount by viewModel.totalRetainedAlertsCount.collectAsStateWithLifecycle()

    val timeWindow by viewModel.heatmapTimeWindow.collectAsStateWithLifecycle()
    val bandQuickFilter by viewModel.heatmapBandQuickFilter.collectAsStateWithLifecycle()
    val showMutedAlerts by viewModel.showMutedHeatmapAlerts.collectAsStateWithLifecycle()
    val showCountCircles by viewModel.showHeatmapCountCircles.collectAsStateWithLifecycle()
    val showMuteZonesOverlay by viewModel.showMuteZonesOverlay.collectAsStateWithLifecycle()
    val showRoadControlsOverlay by viewModel.showRoadControlsOverlay.collectAsStateWithLifecycle()
    val roadControlPins by viewModel.heatmapRoadControlPins.collectAsStateWithLifecycle()
    val verifiedManualRoadControls by viewModel.verifiedManualRoadControlPins.collectAsStateWithLifecycle()
    val shareIntelState by viewModel.shareIntelUiState.collectAsStateWithLifecycle()
    val isProjectionMotionLocked by viewModel.isPassengerMotionLocked.collectAsStateWithLifecycle()
    val passengerOverrideConfirmed by viewModel.passengerOverrideConfirmed.collectAsStateWithLifecycle()
    val isMotionLocked = isProjectionMotionLocked && !passengerOverrideConfirmed
    var pendingPassengerAction by remember { mutableStateOf<(() -> Unit)?>(null) }
    val guardPassengerEdit: (() -> Unit) -> Unit = { action ->
        if (isMotionLocked) {
            pendingPassengerAction = action
        } else {
            action()
        }
    }
    val selectedIntelTotals = remember(shareIntelState.selectedTileIds, shareIntelState.tileCounts) {
        computeSelectedIntelExportTotals(
            selectedTileIds = shareIntelState.selectedTileIds,
            tileCounts = shareIntelState.tileCounts
        )
    }

    val showWazeHeatmap = settings.showWazeHeatmapEnabled
    var sourceFilter by rememberSaveable { mutableStateOf(HeatmapSourceFilter.ALL) }
    val effectiveSourceFilter = resolveEffectiveHeatmapSourceFilter(showWazeHeatmap, sourceFilter)
    var selectedSpatialClusterId by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedSabreGroupId by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedRoadControlId by rememberSaveable { mutableStateOf<String?>(null) }
    var lastResolvedRoadControlPin by remember { mutableStateOf<HeatmapRoadControlPin?>(null) }
    var includeAutoLearnedAndCachedOsm by rememberSaveable { mutableStateOf(false) }
    var alertClustersExpanded by rememberSaveable { mutableStateOf(false) }
    var lastRestoreSummary by rememberSaveable { mutableStateOf<String?>(null) }
    var roadControlsExpanded by rememberSaveable { mutableStateOf(false) }
    var suggestionsExpanded by rememberSaveable { mutableStateOf(false) }
    var muteZonesExpanded by rememberSaveable { mutableStateOf(false) }
    var pendingManualInsertCoords by remember { mutableStateOf<Pair<Double, Double>?>(null) }
    var mapFocusPoint by remember { mutableStateOf<Pair<Double, Double>?>(null) }
    var mapFocusZoom by remember { mutableStateOf(14.8) }
    var mapFocusNonce by remember { mutableStateOf(0) }
    var showIntelExportSheet by rememberSaveable { mutableStateOf(false) }
    var pendingIntelExportOptions by remember { mutableStateOf<IntelPackExportOptions?>(null) }
    var isExportingIntelPack by remember { mutableStateOf(false) }
    var pendingIntelImportPreview by remember {
        mutableStateOf<Pair<String, IntelPackPreviewSummary>?>(null)
    }
    var isImportingIntelPack by remember { mutableStateOf(false) }
    var showManageIntelPacksSheet by rememberSaveable { mutableStateOf(false) }
    var removingIntelPackId by remember { mutableStateOf<String?>(null) }

    BackHandler(enabled = shareIntelState.isShareIntelMode) {
        showIntelExportSheet = false
        pendingIntelExportOptions = null
        pendingIntelImportPreview = null
        showManageIntelPacksSheet = false
        viewModel.exitShareIntelMode(clearSelection = true)
    }

    fun focusMapAt(lat: Double, lon: Double, zoom: Double) {
        HeatmapViewModelDelegate.updateDiscreteRoadControlAnchor(lat, lon)
        mapFocusPoint = lat to lon
        mapFocusZoom = zoom
        mapFocusNonce++
    }

    val visibleRadarForHeat = remember(
        displayRadarEncounters,
        effectiveSourceFilter,
        shareIntelState.isShareIntelMode
    ) {
        if (!shareIntelState.isShareIntelMode && effectiveSourceFilter == HeatmapSourceFilter.SABRE) {
            emptyList()
        } else {
            displayRadarEncounters
        }
    }
    val visibleSabreForHeat = remember(displaySabreHistory, effectiveSourceFilter, showWazeHeatmap) {
        if (!showWazeHeatmap || effectiveSourceFilter == HeatmapSourceFilter.RADAR) {
            emptyList()
        } else {
            displaySabreHistory
        }
    }
    val visibleSpatialClusters = remember(
        spatialClusters,
        effectiveSourceFilter,
        shareIntelState.isShareIntelMode
    ) {
        if (!shareIntelState.isShareIntelMode && effectiveSourceFilter == HeatmapSourceFilter.SABRE) {
            emptyList()
        } else {
            spatialClusters
        }
    }
    val visibleSabreGroups = remember(allGroups, effectiveSourceFilter, showWazeHeatmap) {
        if (!showWazeHeatmap || effectiveSourceFilter == HeatmapSourceFilter.RADAR) {
            emptyList()
        } else {
            allGroups.filter { it.source == AlertSource.SABRE }
        }
    }

    val selectedSpatialCluster = remember(visibleSpatialClusters, selectedSpatialClusterId) {
        visibleSpatialClusters.firstOrNull { it.id == selectedSpatialClusterId }
    }
    val selectedSabreGroup = remember(visibleSabreGroups, selectedSabreGroupId) {
        visibleSabreGroups.firstOrNull { it.id == selectedSabreGroupId }
    }
    val selectedRoadControl = remember(
        roadControlPins,
        selectedRoadControlId,
        showRoadControlsOverlay,
        lastResolvedRoadControlPin
    ) {
        if (!showRoadControlsOverlay) {
            null
        } else {
            roadControlPins.firstOrNull { it.id == selectedRoadControlId }
                ?: lastResolvedRoadControlPin?.takeIf { it.id == selectedRoadControlId }
        }
    }

    val useDarkMap = MapThemeResolver.resolve(
        mode = settings.mapStyleMode,
        carHeadlightsDarkMode = carDarkMode,
        viewTheme = settings.mapViewTheme,
        appThemeMode = settings.appThemeMode
    ).isDark

    // Zero-permission SAF JSON Export (Curated default vs. Full opt-in)
    val exportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val fullMode = includeAutoLearnedAndCachedOsm
        scope.launch {
            runCatching {
                val payload = viewModel.exportHeatmapBackupJson(
                    includeAutoLearnedAndCachedOsm = fullMode
                )
                withContext(Dispatchers.IO) {
                    context.contentResolver.openOutputStream(uri)?.use { out ->
                        out.write(payload.toByteArray(Charsets.UTF_8))
                        out.flush()
                    } ?: error("Unable to open destination file")
                }
            }.onSuccess {
                val msg = if (fullMode) {
                    context.getString(R.string.heatmap_backup_export_full_success)
                } else {
                    context.getString(R.string.heatmap_backup_export_curated_success)
                }
                onShowFeedback(msg, null, null)
            }.onFailure { err ->
                onShowFeedback(
                    err.localizedMessage ?: context.getString(R.string.heatmap_backup_export_failed),
                    null,
                    null
                )
            }
        }
    }

    // Zero-permission SAF JSON Import (Merge & Deduplicate)
    val importLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            runCatching {
                val raw = withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use {
                        it.readText()
                    } ?: error("Unable to read backup file")
                }
                viewModel.importHeatmapBackupJson(raw).getOrThrow()
            }.onSuccess { plan ->
                val summary = plan.summaryMessage()
                lastRestoreSummary = summary
                onShowFeedback(summary, null, null)
            }.onFailure { err ->
                onShowFeedback(
                    err.localizedMessage ?: context.getString(R.string.heatmap_backup_import_invalid),
                    null,
                    null
                )
            }
        }
    }

    // Zero-permission SAF Intel Pack .json Export
    val intelPackExportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        val options = pendingIntelExportOptions
        pendingIntelExportOptions = null
        if (uri == null || options == null) {
            isExportingIntelPack = false
            return@rememberLauncherForActivityResult
        }
        isExportingIntelPack = true
        scope.launch {
            runCatching {
                val (doc, payload) = viewModel.exportIntelPackJson(options).getOrThrow()
                withContext(Dispatchers.IO) {
                    context.contentResolver.openOutputStream(uri)?.use { out ->
                        out.write(payload.toByteArray(Charsets.UTF_8))
                        out.flush()
                    } ?: error("Unable to open destination file")
                }
                IntelPackCodec.summarizePack(doc)
            }.onSuccess { summary ->
                isExportingIntelPack = false
                showIntelExportSheet = false
                viewModel.exitShareIntelMode(clearSelection = true)
                onShowFeedback(
                    "Exported Intel Pack (${summary.totalItemCount} item(s) across ${summary.tileCount} tile(s))",
                    null,
                    null
                )
            }.onFailure { err ->
                isExportingIntelPack = false
                onShowFeedback(
                    err.localizedMessage ?: "Failed to export Intel Pack",
                    null,
                    null
                )
            }
        }
    }

    // Zero-permission SAF Intel Pack .json Import Preview
    val intelPackImportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            runCatching {
                val raw = withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use {
                        it.readText()
                    } ?: error("Unable to read Intel Pack file")
                }
                val (_, preview) = viewModel.previewIntelPackJson(raw).getOrThrow()
                raw to preview
            }.onSuccess { previewPair ->
                pendingIntelImportPreview = previewPair
            }.onFailure { err ->
                onShowFeedback(
                    err.localizedMessage ?: "Invalid or unsupported Intel Pack file",
                    null,
                    null
                )
            }
        }
    }

    fun toggleShareIntelMode() {
        if (shareIntelState.isShareIntelMode) {
            showIntelExportSheet = false
            pendingIntelExportOptions = null
            pendingIntelImportPreview = null
            showManageIntelPacksSheet = false
            viewModel.exitShareIntelMode(clearSelection = true)
        } else {
            selectedSpatialClusterId = null
            selectedSabreGroupId = null
            selectedRoadControlId = null
            lastResolvedRoadControlPin = null
            pendingManualInsertCoords = null
            viewModel.enterShareIntelMode()
        }
    }

    val shareIntelToolbarBlock: @Composable () -> Unit = {
        FlowWrapRow(horizontalSpacing = 8.dp, verticalSpacing = 6.dp) {
            FilterChip(
                selected = shareIntelState.isShareIntelMode,
                onClick = { toggleShareIntelMode() },
                label = {
                    Text(
                        text = if (shareIntelState.isShareIntelMode) "Share Intel: On" else "Share Intel",
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Default.Share,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                },
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = colors.accentContainer,
                    selectedLabelColor = colors.onAccentContainer,
                    selectedLeadingIconColor = colors.onAccentContainer
                ),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("heatmap_share_intel_toggle")
            )

            if (shareIntelState.isShareIntelMode) {
                FilterChip(
                    selected = false,
                    onClick = {
                        intelPackImportLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
                    },
                    label = {
                        Text(
                            text = "Import Pack",
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Default.Download,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                    },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("heatmap_share_intel_import_button")
                )

                FilterChip(
                    selected = showManageIntelPacksSheet,
                    onClick = { showManageIntelPacksSheet = true },
                    label = {
                        Text(
                            text = "Imported Packs (${shareIntelState.importedPacks.size})",
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Default.Layers,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                    },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = colors.accentContainer,
                        selectedLabelColor = colors.onAccentContainer,
                        selectedLeadingIconColor = colors.onAccentContainer
                    ),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("heatmap_share_intel_manage_packs_button")
                )
            }
        }
    }

    val headerBlock: @Composable () -> Unit = {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.Top
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.heatmap_title),
                    style = MaterialTheme.typography.headlineMedium,
                    color = colors.textPrimary
                )
                Text(
                    text = stringResource(R.string.heatmap_subtitle),
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.textSecondary
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = colors.accentContainer,
                border = BorderStroke(1.dp, colors.accent.copy(alpha = 0.5f)),
                modifier = Modifier.testTag("rolling_db_badge")
            ) {
                Text(
                    text = "${timeWindow.shortLabel.uppercase(Locale.US)} • $totalRetainedCount",
                    fontFamily = MonoFontFamily,
                    fontWeight = FontWeight.Bold,
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.onAccentContainer,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                )
            }
        }
    }

    val mapCardBlock: @Composable (Modifier) -> Unit = { mapModifier ->
        GroupedAlertHeatmapCard(
            currentLocation = initialGpsLocation,
            radarEncounters = visibleRadarForHeat,
            sabreHistory = visibleSabreForHeat,
            spatialClusters = visibleSpatialClusters,
            sabreGroups = visibleSabreGroups,
            selectedSpatialClusterId = selectedSpatialCluster?.id,
            selectedSabreGroupId = selectedSabreGroup?.id,
            savedZones = savedZones,
            showCountCircles = showCountCircles,
            showMutedZones = showMuteZonesOverlay,
            focusTarget = mapFocusPoint,
            focusNonce = mapFocusNonce,
            focusZoomLevel = mapFocusZoom,
            useDarkMap = useDarkMap,
            viewTheme = settings.mapViewTheme,
            onSpatialClusterTapped = { cluster ->
                selectedSabreGroupId = null
                selectedRoadControlId = null
                lastResolvedRoadControlPin = null
                selectedSpatialClusterId = cluster.id
                focusMapAt(cluster.centerLat, cluster.centerLng, 14.8)
            },
            onSabreGroupTapped = { group ->
                selectedSpatialClusterId = null
                selectedRoadControlId = null
                lastResolvedRoadControlPin = null
                selectedSabreGroupId = group.id
                focusMapAt(group.centerLat, group.centerLng, 14.8)
            },
            roadControlPins = roadControlPins,
            selectedRoadControlId = selectedRoadControl?.id,
            showRoadControls = showRoadControlsOverlay,
            onRoadControlTapped = { pin ->
                selectedSpatialClusterId = null
                selectedSabreGroupId = null
                lastResolvedRoadControlPin = pin
                selectedRoadControlId = pin.id
                focusMapAt(pin.latitude, pin.longitude, 17.2)
            },
            onRoadControlLongPressed = { lat, lon, zoomLevel ->
                when (evaluateHeatmapLongPressGate(showRoadControlsOverlay, zoomLevel)) {
                    HeatmapLongPressGateResult.ZOOMED_OUT -> {
                        Toast.makeText(
                            context,
                            "Zoom in closer (>= 16.5x) to add or edit a road control",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                    HeatmapLongPressGateResult.AUTO_ENABLE_AND_PROCEED,
                    HeatmapLongPressGateResult.PROCEED -> {
                        HeatmapViewModelDelegate.updateDiscreteRoadControlAnchor(lat, lon)
                        if (!showRoadControlsOverlay) {
                            viewModel.setShowRoadControlsOverlay(true)
                        }
                        val existingPin = viewModel.findActiveHeatmapRoadControlNear(lat, lon)
                        if (existingPin != null) {
                            selectedSpatialClusterId = null
                            selectedSabreGroupId = null
                            lastResolvedRoadControlPin = existingPin
                            selectedRoadControlId = existingPin.id
                            focusMapAt(existingPin.latitude, existingPin.longitude, 17.2)
                        } else {
                            pendingManualInsertCoords = lat to lon
                        }
                    }
                }
            },
            onMapViewportSettled = { lat, lon ->
                HeatmapViewModelDelegate.updateDiscreteRoadControlAnchor(lat, lon)
            },
            isShareIntelMode = shareIntelState.isShareIntelMode,
            selectedIntelTileIds = shareIntelState.selectedTileIds,
            intelTileCounts = shareIntelState.tileCounts,
            onToggleIntelTile = { tileId -> viewModel.toggleIntelExportTile(tileId) },
            modifier = mapModifier
        )
    }

    val controlsAndListsBlock: LazyListScope.() -> Unit = {
        // Layer Toggles, Quick Filters & Weak Signal Cutoff Card
        item(key = "heatmap_filters_card", contentType = "filters") {
            Card(
                colors = CardDefaults.cardColors(containerColor = colors.card),
                border = BorderStroke(1.dp, colors.outline),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    // Row 1: Map Overlay & Visibility Layer Toggles
                    FlowWrapRow(horizontalSpacing = 8.dp, verticalSpacing = 6.dp) {
                        FilterChip(
                            selected = showCountCircles,
                            onClick = { viewModel.setShowHeatmapCountCircles(!showCountCircles) },
                            label = {
                                Text(
                                    text = if (showCountCircles) {
                                        "${stringResource(R.string.heatmap_toggle_count_circles)}: On"
                                    } else {
                                        "${stringResource(R.string.heatmap_toggle_count_circles)}: Off"
                                    },
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis
                                )
                            },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Default.Layers,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                            },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = colors.accentContainer,
                                selectedLabelColor = colors.onAccentContainer,
                                selectedLeadingIconColor = colors.onAccentContainer
                            ),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("toggle_count_circles")
                        )

                        FilterChip(
                            selected = showMuteZonesOverlay,
                            onClick = { viewModel.setShowMuteZonesOverlay(!showMuteZonesOverlay) },
                            label = {
                                Text(
                                    text = "${stringResource(R.string.heatmap_toggle_mute_zones)} (${savedZones.count { it.enabled }})",
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis
                                )
                            },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Default.DoNotDisturbOn,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                            },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = colors.warningAccent.copy(alpha = 0.18f),
                                selectedLabelColor = colors.warningAccent,
                                selectedLeadingIconColor = colors.warningAccent
                            ),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("toggle_muted_zone_rings")
                        )

                        FilterChip(
                            selected = showMutedAlerts,
                            onClick = { viewModel.setShowMutedHeatmapAlerts(!showMutedAlerts) },
                            label = {
                                Text(
                                    text = if (showMutedAlerts) {
                                        stringResource(R.string.heatmap_toggle_show_muted)
                                    } else {
                                        stringResource(R.string.heatmap_toggle_hide_muted)
                                    },
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis
                                )
                            },
                            leadingIcon = {
                                Icon(
                                    imageVector = if (showMutedAlerts) Icons.Default.Visibility else Icons.Default.VisibilityOff,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                            },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = colors.warningAccent.copy(alpha = 0.2f),
                                selectedLabelColor = colors.warningAccent,
                                selectedLeadingIconColor = colors.warningAccent
                            ),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("toggle_show_muted_alerts")
                        )

                        FilterChip(
                            selected = showRoadControlsOverlay,
                            onClick = {
                                val next = !showRoadControlsOverlay
                                viewModel.setShowRoadControlsOverlay(next)
                                if (!next) {
                                    selectedRoadControlId = null
                                    lastResolvedRoadControlPin = null
                                }
                            },
                            label = {
                                val baseLabel = stringResource(R.string.heatmap_toggle_road_controls)
                                Text(
                                    text = if (roadControlPins.isNotEmpty()) {
                                        "$baseLabel (${roadControlPins.size})"
                                    } else {
                                        baseLabel
                                    },
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis
                                )
                            },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Default.Traffic,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                            },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = colors.dangerBg,
                                selectedLabelColor = colors.onDanger,
                                selectedLeadingIconColor = colors.onDanger
                            ),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("toggle_road_controls_overlay")
                        )
                    }

                    // Row 2: Quick Band Filter Chips (All, Ka, K, X, MRCD, Laser)
                    if (effectiveSourceFilter != HeatmapSourceFilter.SABRE) {
                        FlowWrapRow(horizontalSpacing = 8.dp, verticalSpacing = 6.dp) {
                            HeatmapBandQuickFilter.entries.forEach { quickBand ->
                                val selected = bandQuickFilter == quickBand
                                val isThreatBand = quickBand == HeatmapBandQuickFilter.KA ||
                                    quickBand == HeatmapBandQuickFilter.LASER
                                FilterChip(
                                    selected = selected,
                                    onClick = { viewModel.setHeatmapBandQuickFilter(quickBand) },
                                    label = {
                                        Text(
                                            text = quickBand.label,
                                            fontFamily = MonoFontFamily,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            softWrap = false
                                        )
                                    },
                                    colors = FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = when {
                                            isThreatBand -> colors.dangerBg
                                            quickBand == HeatmapBandQuickFilter.MRCD -> colors.warningBg
                                            else -> colors.accentContainer
                                        },
                                        selectedLabelColor = when {
                                            isThreatBand -> colors.onDanger
                                            quickBand == HeatmapBandQuickFilter.MRCD -> colors.onWarning
                                            else -> colors.onAccentContainer
                                        }
                                    ),
                                    modifier = Modifier
                                        .heightIn(min = 48.dp)
                                        .testTag("quick_band_${quickBand.name.lowercase(Locale.US)}")
                                )
                            }
                        }
                    }

                    // Row 3: Time Window (7d, 30d, 90d, All) + Source Filter (Waze/SABRE gated by Settings)
                    val visibleSourceFilters = resolveVisibleHeatmapSourceFilters(showWazeHeatmap)
                    FlowWrapRow(horizontalSpacing = 8.dp, verticalSpacing = 6.dp) {
                        HeatmapTimeWindow.entries.forEach { window ->
                            FilterChip(
                                selected = timeWindow == window,
                                onClick = { viewModel.setHeatmapTimeWindow(window) },
                                label = {
                                    Text(
                                        text = window.shortLabel,
                                        fontFamily = MonoFontFamily,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = colors.accentContainer,
                                    selectedLabelColor = colors.onAccentContainer
                                ),
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("time_window_${window.shortLabel.lowercase(Locale.US)}")
                            )
                        }
                        if (visibleSourceFilters.isNotEmpty()) {
                            visibleSourceFilters.forEach { filter ->
                                FilterChip(
                                    selected = effectiveSourceFilter == filter,
                                    onClick = { sourceFilter = filter },
                                    label = {
                                        Text(
                                            text = filter.label,
                                            maxLines = 1,
                                            softWrap = false,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    },
                                    colors = FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = colors.cardElevated,
                                        selectedLabelColor = colors.accent
                                    ),
                                    modifier = Modifier
                                        .heightIn(min = 48.dp)
                                        .testTag("heatmap_source_${filter.name.lowercase(Locale.US)}")
                                )
                            }
                        }
                    }

                    HorizontalDivider(color = colors.divider)

                    // Weak Signal Filter (Peak Strength 1-4/10, default <= 2/10)
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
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
                                    imageVector = Icons.Default.Tune,
                                    contentDescription = null,
                                    tint = colors.accent,
                                    modifier = Modifier.size(16.dp)
                                )
                                Text(
                                    text = stringResource(R.string.heatmap_weak_signal_title),
                                    style = MaterialTheme.typography.labelLarge,
                                    color = colors.textPrimary
                                )
                            }
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = colors.accentContainer
                            ) {
                                Text(
                                    text = "Hide ≤ ${settings.heatmapWeakSignalThresholdTen}/10",
                                    fontFamily = MonoFontFamily,
                                    fontWeight = FontWeight.Bold,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.onAccentContainer,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                )
                            }
                        }
                        Slider(
                            value = settings.heatmapWeakSignalThresholdTen.toFloat(),
                            onValueChange = { raw ->
                                viewModel.setHeatmapWeakSignalThreshold(raw.roundToInt().coerceIn(1, 4))
                            },
                            valueRange = 1f..4f,
                            steps = 2,
                            colors = SliderDefaults.colors(
                                thumbColor = colors.accent,
                                activeTrackColor = colors.accent
                            ),
                            modifier = Modifier.testTag("weak_signal_threshold_slider")
                        )
                        Text(
                            text = stringResource(R.string.heatmap_weak_signal_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.textSecondary
                        )
                    }

                }
            }
        }

        // Accordion 0 (Collapsed by default): Alert Clusters (Radar spatial clusters + optional SABRE groups)
        val totalAlertClusterCount = visibleSpatialClusters.size + visibleSabreGroups.size
        item(key = "alert_clusters_header", contentType = "accordion_header") {
            HeatmapAccordionHeader(
                title = "Alert Clusters",
                count = totalAlertClusterCount,
                expanded = alertClustersExpanded,
                onToggle = { alertClustersExpanded = !alertClustersExpanded },
                icon = Icons.Default.Layers,
                iconTint = colors.accent,
                badgeContainerColor = if (totalAlertClusterCount > 0) {
                    colors.accentContainer
                } else {
                    colors.cardElevated
                },
                badgeContentColor = if (totalAlertClusterCount > 0) {
                    colors.onAccentContainer
                } else {
                    colors.textSecondary
                },
                testTag = "accordion_alert_clusters"
            )
        }

        if (alertClustersExpanded) {
            if (visibleSpatialClusters.isEmpty() && visibleSabreGroups.isEmpty()) {
                item(key = "empty_alert_clusters", contentType = "empty") {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = colors.card),
                        border = BorderStroke(1.dp, colors.outline),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("empty_alert_clusters_card")
                    ) {
                        Text(
                            text = if (totalRetainedCount == 0) {
                                if (showWazeHeatmap) {
                                    "No alerts logged yet. Uniden R8 sessions (excluding BSM & weak false hits) and SABRE alerts populate your heatmap as you drive."
                                } else {
                                    "No radar alerts logged yet. Uniden R8 sessions (excluding BSM & weak false hits) populate your heatmap as you drive."
                                }
                            } else {
                                "No alert clusters match the current band, time window, weak-signal, or mute filters."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.textSecondary,
                            modifier = Modifier.padding(14.dp)
                        )
                    }
                }
            } else {
                item(key = "alert_clusters_list", contentType = "alert_clusters") {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = colors.card),
                        border = BorderStroke(1.dp, colors.outline),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("alert_clusters_list_card")
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text(
                                text = "Alert Clusters ($totalAlertClusterCount) — tap to inspect signatures:",
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.textSecondary
                            )
                            FlowWrapRow(horizontalSpacing = 8.dp, verticalSpacing = 6.dp) {
                                visibleSpatialClusters.take(10).forEach { cluster ->
                                    val isSelected = cluster.id == selectedSpatialCluster?.id
                                    val tint = when {
                                        cluster.isFullyMuted -> colors.textMuted
                                        cluster.dominantBand == RadarBand.KA ||
                                            cluster.dominantBand == RadarBand.LASER -> colors.dangerAccent
                                        cluster.dominantBand == RadarBand.MRCD -> colors.warningAccent
                                        else -> colors.accent
                                    }
                                    Surface(
                                        onClick = {
                                            selectedSabreGroupId = null
                                            selectedRoadControlId = null
                                            lastResolvedRoadControlPin = null
                                            selectedSpatialClusterId = cluster.id
                                            focusMapAt(cluster.centerLat, cluster.centerLng, 14.8)
                                        },
                                        shape = RoundedCornerShape(10.dp),
                                        color = if (isSelected) tint.copy(alpha = 0.22f) else colors.cardElevated,
                                        border = BorderStroke(1.dp, if (isSelected) tint else colors.outline),
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .testTag("heatmap_cluster_chip_${cluster.id}")
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            if (cluster.hasMutedSignatures) {
                                                Icon(
                                                    imageVector = Icons.AutoMirrored.Filled.VolumeOff,
                                                    contentDescription = "Contains muted signature",
                                                    tint = colors.warningAccent,
                                                    modifier = Modifier.size(14.dp)
                                                )
                                            }
                                            Text(
                                                text = "${cluster.dominantBand.displayName} ×${cluster.totalSessionCount}",
                                                fontFamily = MonoFontFamily,
                                                fontWeight = FontWeight.Bold,
                                                style = MaterialTheme.typography.labelMedium,
                                                color = tint,
                                                maxLines = 1,
                                                softWrap = false
                                            )
                                            Text(
                                                text = cluster.roadName,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = colors.textPrimary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                }

                                visibleSabreGroups.take(6).forEach { group ->
                                    val isSelected = group.id == selectedSabreGroup?.id
                                    Surface(
                                        onClick = {
                                            selectedSpatialClusterId = null
                                            selectedRoadControlId = null
                                            lastResolvedRoadControlPin = null
                                            selectedSabreGroupId = group.id
                                            focusMapAt(group.centerLat, group.centerLng, 14.8)
                                        },
                                        shape = RoundedCornerShape(10.dp),
                                        color = if (isSelected) colors.warningAccent.copy(alpha = 0.22f) else colors.cardElevated,
                                        border = BorderStroke(1.dp, if (isSelected) colors.warningAccent else colors.outline),
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .testTag("heatmap_group_chip_${group.id}")
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            Text(
                                                text = "${group.primaryLabel} ×${group.hitCount}",
                                                fontFamily = MonoFontFamily,
                                                fontWeight = FontWeight.Bold,
                                                style = MaterialTheme.typography.labelMedium,
                                                color = colors.warningAccent
                                            )
                                            Text(
                                                text = group.roadName,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = colors.textPrimary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // SABRE Group Inspector Card (when tapping a SABRE pin/chip)
        item(key = "sabre_inspector", contentType = "inspector") {
            AnimatedVisibility(
                visible = selectedSabreGroup != null,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut()
            ) {
                selectedSabreGroup?.let { group ->
                    HeatmapGroupInspectorCard(
                        group = group,
                        onAutoMuteGroup = { target, radius ->
                            val created = viewModel.createAutoMuteZoneFromGroup(target, radius)
                            if (created != null) {
                                selectedSabreGroupId = null
                                onShowFeedback(
                                    "Auto-muted ${target.primaryLabel} at ${target.roadName}",
                                    "Undo"
                                ) {
                                    viewModel.deleteAutoMuteZone(created.id)
                                }
                            }
                        },
                        onDismiss = { selectedSabreGroupId = null }
                    )
                }
            }
        }

        // Accordion 1 (Collapsed by default): Verified / Manual Road Controls (canvas OSM nodes excluded)
        item(key = "verified_road_controls_accordion", contentType = "accordion_header") {
            HeatmapAccordionHeader(
                title = "Verified / Manual Road Controls",
                count = verifiedManualRoadControls.size,
                expanded = roadControlsExpanded,
                onToggle = { roadControlsExpanded = !roadControlsExpanded },
                icon = Icons.Default.Traffic,
                iconTint = colors.successAccent,
                badgeContainerColor = if (verifiedManualRoadControls.isNotEmpty()) {
                    colors.successAccent.copy(alpha = 0.16f)
                } else {
                    colors.cardElevated
                },
                badgeContentColor = if (verifiedManualRoadControls.isNotEmpty()) {
                    colors.successAccent
                } else {
                    colors.textSecondary
                },
                testTag = "accordion_verified_road_controls"
            )
        }

        if (roadControlsExpanded) {
            if (verifiedManualRoadControls.isEmpty()) {
                item(key = "empty_verified_road_controls", contentType = "empty") {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = colors.card),
                        border = BorderStroke(1.dp, colors.outline),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("empty_verified_road_controls_card")
                    ) {
                        Text(
                            text = "No manual or verified road-control overrides yet. Regional OSM/API controls stay on the map canvas; zoom in (>= 16.5x) and long-press the map or confirm any pin to manage it here.",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.textSecondary,
                            modifier = Modifier.padding(14.dp)
                        )
                    }
                }
            } else {
                items(
                    items = verifiedManualRoadControls,
                    key = { "verified_rc_${it.id}" },
                    contentType = { "verified_road_control" }
                ) { pin ->
                    VerifiedManualRoadControlRow(
                        pin = pin,
                        selected = pin.id == selectedRoadControl?.id,
                        onClick = {
                            if (!showRoadControlsOverlay) {
                                viewModel.setShowRoadControlsOverlay(true)
                            }
                            selectedSpatialClusterId = null
                            selectedSabreGroupId = null
                            lastResolvedRoadControlPin = pin
                            selectedRoadControlId = pin.id
                            focusMapAt(pin.latitude, pin.longitude, 17.2)
                        }
                    )
                }
            }
        }

        // Accordion 2 (Collapsed by default): Multi-Trip Weak K/X Auto-Mute Suggestions (Ka, Laser, MRCD Exempt)
        item(key = "suggestions_header", contentType = "accordion_header") {
            HeatmapAccordionHeader(
                title = "Auto-Mute Suggestions",
                count = suggestions.size,
                expanded = suggestionsExpanded,
                onToggle = { suggestionsExpanded = !suggestionsExpanded },
                icon = Icons.Default.AutoFixHigh,
                iconTint = colors.warningAccent,
                badgeContainerColor = if (suggestions.isNotEmpty()) colors.warningBg else colors.cardElevated,
                badgeContentColor = if (suggestions.isNotEmpty()) colors.onWarning else colors.textSecondary,
                testTag = "accordion_auto_mute_suggestions"
            )
        }

        if (suggestionsExpanded) {
            if (suggestions.isEmpty()) {
                item(key = "empty_suggestions", contentType = "empty") {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = colors.card),
                        border = BorderStroke(1.dp, colors.outline),
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("empty_suggestions_card")
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(18.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Shield,
                                contentDescription = null,
                                tint = colors.successAccent,
                                modifier = Modifier.size(28.dp)
                            )
                            Text(
                                text = "No Pending Auto-Mute Suggestions",
                                style = MaterialTheme.typography.titleSmall,
                                color = colors.textPrimary,
                                textAlign = TextAlign.Center
                            )
                            Text(
                                text = "Filtered weak K and X alerts that repeat on 2+ separate trips appear here for one-tap review. Ka, Laser, and MRCD are never auto-suggested.",
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.textSecondary,
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                }
            } else {
                items(
                    items = suggestions,
                    key = { it.fingerprintKey },
                    contentType = { "suggestion" }
                ) { suggestion ->
                    AutoMuteSuggestionCard(
                        suggestion = suggestion,
                        onFocusOnMap = { target ->
                            focusMapAt(target.centerLat, target.centerLng, 15.2)
                        },
                        onAccept = { target ->
                            val zone = viewModel.acceptAutoMuteSuggestion(target)
                            onShowFeedback(
                                "Auto-mute saved for ${target.band.displayName} at ${target.roadName}",
                                "Undo"
                            ) {
                                viewModel.deleteAutoMuteZone(zone.id)
                            }
                        },
                        onReject = { target ->
                            viewModel.rejectAutoMuteSuggestion(target)
                            onShowFeedback("Dismissed suggestion at ${target.roadName}", null, null)
                        }
                    )
                }
            }
        }

        // Accordion 3 (Collapsed by default): Remembered Geofenced Auto-Mute Zones
        item(key = "mute_zones_header", contentType = "accordion_header") {
            HeatmapAccordionHeader(
                title = "Mute Zones",
                count = savedZones.size,
                expanded = muteZonesExpanded,
                onToggle = { muteZonesExpanded = !muteZonesExpanded },
                icon = Icons.Default.DoNotDisturbOn,
                iconTint = colors.accent,
                badgeContainerColor = if (savedZones.isNotEmpty()) colors.accentContainer else colors.cardElevated,
                badgeContentColor = if (savedZones.isNotEmpty()) colors.onAccentContainer else colors.textSecondary,
                testTag = "accordion_mute_zones"
            )
        }

        if (muteZonesExpanded) {
            if (rejectedSuggestions.isNotEmpty()) {
                item(key = "reset_rejected_suggestions_row", contentType = "action") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End
                    ) {
                        TextButton(
                            onClick = {
                                viewModel.resetRejectedSuggestions()
                                onShowFeedback(
                                    "Restored ${rejectedSuggestions.size} dismissed suggestion(s)",
                                    null,
                                    null
                                )
                            },
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("reset_rejected_suggestions_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Refresh,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Reset Dismissed (${rejectedSuggestions.size})")
                        }
                    }
                }
            }

            if (savedZones.isEmpty()) {
                item(key = "empty_mute_zones", contentType = "empty") {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = colors.card),
                        border = BorderStroke(1.dp, colors.outline),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = "No mute zones saved yet. Tap any cluster on the heatmap to mute individual K, X, or directional MRCD signatures.",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.textSecondary,
                            modifier = Modifier.padding(14.dp)
                        )
                    }
                }
            } else {
                items(
                    items = savedZones,
                    key = { it.id },
                    contentType = { "mute_zone" }
                ) { zone ->
                    SavedAutoMuteZoneCard(
                        zone = zone,
                        onFocusOnMap = { target ->
                            viewModel.setShowMuteZonesOverlay(true)
                            focusMapAt(target.lat, target.lng, 15.2)
                        },
                        onToggleEnabled = { id -> viewModel.toggleAutoMuteZone(id) },
                        onDelete = { id ->
                            viewModel.deleteAutoMuteZone(id)
                            onShowFeedback("Removed mute zone", null, null)
                        }
                    )
                }
            }
        }

        // Section 4: Data Backup & Hygiene (Zero-Permission SAF JSON Export / Import)
        item(key = "heatmap_backup_card", contentType = "backup") {
            Card(
                colors = CardDefaults.cardColors(containerColor = colors.card),
                border = BorderStroke(1.dp, colors.outline),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("heatmap_backup_card")
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = stringResource(R.string.heatmap_backup_title),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = colors.textPrimary
                    )
                    Text(
                        text = stringResource(R.string.heatmap_backup_description),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textSecondary
                    )
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = colors.cardElevated,
                        border = BorderStroke(
                            width = 1.dp,
                            color = if (includeAutoLearnedAndCachedOsm) {
                                colors.accent.copy(alpha = 0.55f)
                            } else {
                                colors.outline
                            }
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .toggleable(
                                value = includeAutoLearnedAndCachedOsm,
                                role = Role.Switch,
                                onValueChange = { includeAutoLearnedAndCachedOsm = it }
                            )
                            .testTag("heatmap_backup_full_mode_row")
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Text(
                                    text = stringResource(R.string.heatmap_backup_include_full_label),
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = colors.textPrimary
                                )
                                Text(
                                    text = stringResource(R.string.heatmap_backup_include_full_caption),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.textSecondary
                                )
                            }
                            Switch(
                                checked = includeAutoLearnedAndCachedOsm,
                                onCheckedChange = null,
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = colors.card,
                                    checkedTrackColor = colors.accent,
                                    uncheckedThumbColor = colors.textSecondary,
                                    uncheckedTrackColor = colors.card
                                ),
                                modifier = Modifier.testTag("heatmap_backup_full_mode_switch")
                            )
                        }
                    }
                    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                        val stackVertically = maxWidth < 310.dp
                        val exportButton: @Composable (Modifier) -> Unit = { btnModifier ->
                            OutlinedButton(
                                onClick = {
                                    val stamp = SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(Date())
                                    exportLauncher.launch("radarhud_heatmap_$stamp.json")
                                },
                                border = BorderStroke(1.dp, colors.accent.copy(alpha = 0.6f)),
                                shape = RoundedCornerShape(12.dp),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                                modifier = btnModifier
                                    .heightIn(min = 48.dp)
                                    .testTag("export_heatmap_json_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Upload,
                                    contentDescription = null,
                                    tint = colors.accent,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = stringResource(R.string.heatmap_export_json),
                                    color = colors.textPrimary,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        val importButton: @Composable (Modifier) -> Unit = { btnModifier ->
                            OutlinedButton(
                                onClick = {
                                    importLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
                                },
                                border = BorderStroke(1.dp, colors.outline),
                                shape = RoundedCornerShape(12.dp),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                                modifier = btnModifier
                                    .heightIn(min = 48.dp)
                                    .testTag("import_heatmap_json_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Download,
                                    contentDescription = null,
                                    tint = colors.textPrimary,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = stringResource(R.string.heatmap_import_json),
                                    color = colors.textPrimary,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        if (stackVertically) {
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                exportButton(Modifier.fillMaxWidth())
                                importButton(Modifier.fillMaxWidth())
                            }
                        } else {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                exportButton(Modifier.weight(1f))
                                importButton(Modifier.weight(1f))
                            }
                        }
                    }
                    AnimatedVisibility(
                        visible = lastRestoreSummary != null,
                        enter = expandVertically() + fadeIn(),
                        exit = shrinkVertically() + fadeOut()
                    ) {
                        lastRestoreSummary?.let { summaryText ->
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = colors.cardElevated,
                                border = BorderStroke(1.dp, colors.successAccent.copy(alpha = 0.5f)),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("heatmap_restore_summary_banner")
                            ) {
                                Text(
                                    text = summaryText,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.textPrimary,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (isExpandedWidth) {
        Row(
            modifier = modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp, vertical = 12.dp)
                .testTag("heatmap_review_screen"),
            horizontalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Column(
                modifier = Modifier
                    .weight(1.15f)
                    .fillMaxHeight()
                    .testTag("heatmap_expanded_map_pane"),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                headerBlock()
                shareIntelToolbarBlock()
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                ) {
                    mapCardBlock(Modifier.fillMaxSize())
                    if (shareIntelState.isShareIntelMode) {
                        ShareIntelFloatingSelectionBar(
                            totals = selectedIntelTotals,
                            isExpandedWidth = true,
                            onCancel = { viewModel.exitShareIntelMode(clearSelection = true) },
                            onExport = { showIntelExportSheet = true },
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .padding(horizontal = 12.dp, vertical = 12.dp)
                                .navigationBarsPadding()
                        )
                    }
                }
            }
            LazyColumn(
                modifier = Modifier
                    .weight(0.85f)
                    .fillMaxHeight()
                    .testTag("heatmap_expanded_inspector_pane"),
                contentPadding = PaddingValues(bottom = 32.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
                content = controlsAndListsBlock
            )
        }
    } else if (shareIntelState.isShareIntelMode) {
        // Compact (< 600dp) Share Intel Mode: expand map to full screen with toolbar & floating bar
        Column(
            modifier = modifier
                .fillMaxSize()
                .padding(start = 12.dp, top = 8.dp, end = 12.dp, bottom = 8.dp)
                .testTag("heatmap_review_screen"),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Share Intel Mode",
                    style = MaterialTheme.typography.titleLarge,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = colors.accentContainer,
                    border = BorderStroke(1.dp, colors.accent.copy(alpha = 0.5f)),
                    modifier = Modifier.testTag("share_intel_tile_cap_badge")
                ) {
                    Text(
                        text = "${selectedIntelTotals.tileCount}/${IntelPackCodec.MAX_SELECTED_TILES} TILES",
                        fontFamily = MonoFontFamily,
                        fontWeight = FontWeight.Bold,
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.onAccentContainer,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                    )
                }
            }
            shareIntelToolbarBlock()
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .testTag("heatmap_share_intel_fullscreen_map_pane")
            ) {
                mapCardBlock(Modifier.fillMaxSize())
                ShareIntelFloatingSelectionBar(
                    totals = selectedIntelTotals,
                    isExpandedWidth = false,
                    onCancel = { viewModel.exitShareIntelMode(clearSelection = true) },
                    onExport = { showIntelExportSheet = true },
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(horizontal = 10.dp, vertical = 10.dp)
                        .navigationBarsPadding()
                )
            }
        }
    } else {
        Column(
            modifier = modifier
                .fillMaxSize()
                .testTag("heatmap_review_screen")
        ) {
            // Top 45%: Compact header + Share Intel entry + pinned map canvas
            Column(
                modifier = Modifier
                    .weight(0.45f)
                    .fillMaxWidth()
                    .padding(start = 12.dp, top = 8.dp, end = 12.dp, bottom = 8.dp)
                    .testTag("heatmap_compact_map_pane"),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = stringResource(R.string.heatmap_title),
                        style = MaterialTheme.typography.titleLarge,
                        color = colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    FilterChip(
                        selected = false,
                        onClick = { toggleShareIntelMode() },
                        label = {
                            Text(
                                text = "Share Intel",
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                        },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Default.Share,
                                contentDescription = null,
                                modifier = Modifier.size(15.dp)
                            )
                        },
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("heatmap_share_intel_toggle")
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = colors.accentContainer,
                        border = BorderStroke(1.dp, colors.accent.copy(alpha = 0.5f)),
                        modifier = Modifier.testTag("rolling_db_badge")
                    ) {
                        Text(
                            text = "${timeWindow.shortLabel.uppercase(Locale.US)} • $totalRetainedCount",
                            fontFamily = MonoFontFamily,
                            fontWeight = FontWeight.Bold,
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.onAccentContainer,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                        )
                    }
                }
                mapCardBlock(
                    Modifier
                        .weight(1f)
                        .fillMaxWidth()
                )
            }

            HorizontalDivider(thickness = 1.dp, color = colors.divider)

            // Bottom 55%: Scrollable filters, cluster list, Auto-Mute Suggestions & Mute Zones
            LazyColumn(
                modifier = Modifier
                    .weight(0.55f)
                    .fillMaxWidth()
                    .testTag("heatmap_compact_controls_pane"),
                contentPadding = PaddingValues(start = 14.dp, top = 12.dp, end = 14.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                content = controlsAndListsBlock
            )
        }
    }

    // Modal Bottom Sheet for tapping a spatial radar cluster
    if (!shareIntelState.isShareIntelMode) {
        selectedSpatialCluster?.let { cluster ->
        ClusterSignatureBottomSheet(
            cluster = cluster,
            onMuteSignature = { signature, radiusMeters, matchHeading ->
                val created = viewModel.muteClusterSignature(
                    cluster = cluster,
                    signature = signature,
                    radiusMeters = radiusMeters,
                    matchHeading = matchHeading
                )
                if (created != null) {
                    onShowFeedback(
                        "Muted ${signature.displayLabel} at ${cluster.roadName}",
                        "Undo"
                    ) {
                        viewModel.deleteAutoMuteZone(created.id)
                    }
                }
            },
            onUnmuteSignature = { signature ->
                viewModel.unmuteClusterSignature(signature)
                onShowFeedback("Unmuted ${signature.displayLabel}", null, null)
            },
            onUpdateZoneHeading = { zoneId, matchHeading ->
                viewModel.updateAutoMuteZoneHeadingMatch(zoneId, matchHeading)
            },
            onUpdateZoneRadius = { zoneId, radiusMeters ->
                viewModel.updateAutoMuteZoneRadius(zoneId, radiusMeters)
            },
            onDeleteEvent = { eventId ->
                viewModel.deleteEncounterById(eventId)
                onShowFeedback("Deleted alert event from history", null, null)
            },
            onDeleteCluster = { targetCluster ->
                viewModel.deleteClusterEncounters(targetCluster.allEncounterIds)
                selectedSpatialClusterId = null
                onShowFeedback(
                    "Deleted ${targetCluster.totalSessionCount} event(s) from ${targetCluster.roadName}",
                    null,
                    null
                )
            },
            onDismiss = { selectedSpatialClusterId = null }
        )
    }

    // Compact Modal Bottom Sheet for inspecting & editing a Road Control pin on the Heatmap
    selectedRoadControl?.let { pin ->
        HeatmapRoadControlBottomSheet(
            pin = pin,
            onSwitchType = { target ->
                val nextType = target.controlType.toggled()
                viewModel.switchHeatmapRoadControlType(target)
                onShowFeedback(
                    "Switched & locked to ${nextType.label}",
                    null,
                    null
                )
            },
            onConfirm = { target ->
                viewModel.confirmHeatmapRoadControl(target)
                selectedRoadControlId = null
                lastResolvedRoadControlPin = null
                onShowFeedback(
                    "Confirmed & locked ${target.controlType.label}",
                    null,
                    null
                )
            },
            onDeleteAndIgnore = { target ->
                viewModel.deleteAndIgnoreHeatmapRoadControl(target)
                selectedRoadControlId = null
                lastResolvedRoadControlPin = null
                onShowFeedback(
                    "Deleted & ignored ${target.controlType.label} spot (~25 m)",
                    null,
                    null
                )
            },
            onDismiss = {
                selectedRoadControlId = null
                lastResolvedRoadControlPin = null
            },
            onToggleRlcMrcdMute = { target, enabled ->
                viewModel.setTrafficLightRlcMrcdLockout(target, enabled)
                onShowFeedback(
                    if (enabled) {
                        "Muted RLC & associated MRCD (MRCD Confirmed)"
                    } else {
                        "Unmuted RLC & associated MRCD"
                    },
                    null,
                    null
                )
            },
            isPassengerMotionLocked = isMotionLocked,
            onGuardPassengerEdit = guardPassengerEdit,
            onDemoteRlcPromotion = { target ->
                viewModel.demoteHeatmapRoadControlFromRlc(target)
                lastResolvedRoadControlPin = target.copy(
                    isMrcdPromotedRlc = false,
                    isDemotedFromRlc = true
                )
                onShowFeedback(
                    "Demoted ${target.roadName.ifBlank { "intersection" }} back to Traffic Light",
                    null,
                    null
                )
            },
            onRestoreRlcPromotion = { target ->
                viewModel.restoreHeatmapRoadControlToRlc(target)
                lastResolvedRoadControlPin = target.copy(
                    isDemotedFromRlc = false
                )
                onShowFeedback(
                    "Restored MRCD camera promotion at ${target.roadName.ifBlank { "intersection" }}",
                    null,
                    null
                )
            }
        )
    }

    // Manual Road Control type chooser opened on zoomed-in (>= 16.5x) long-press with no pin within 25 m
    pendingManualInsertCoords?.let { (lat, lon) ->
        HeatmapManualRoadControlInsertDialog(
            latitude = lat,
            longitude = lon,
            onConfirmInsert = { controlType, roadName ->
                pendingManualInsertCoords = null
                if (!showRoadControlsOverlay) {
                    viewModel.setShowRoadControlsOverlay(true)
                }
                viewModel.insertOrResolveHeatmapRoadControl(
                    controlType = controlType,
                    latitude = lat,
                    longitude = lon,
                    roadName = roadName
                ) { resolvedId ->
                    selectedSpatialClusterId = null
                    selectedSabreGroupId = null
                    lastResolvedRoadControlPin = null
                    selectedRoadControlId = resolvedId
                    focusMapAt(lat, lon, 17.2)
                }
                onShowFeedback(
                    "Saved manual ${controlType.label} override",
                    null,
                    null
                )
            },
            onDismiss = { pendingManualInsertCoords = null }
        )
    }
    } // end if (!shareIntelState.isShareIntelMode)

    // Share Intel Mode: Responsive Export Sheet -> SAF CreateDocument(.json)
    if (showIntelExportSheet) {
        ShareIntelExportSheet(
            selectedTileIds = shareIntelState.selectedTileIds,
            tileCounts = shareIntelState.tileCounts,
            prefs = shareIntelState.prefs,
            isExpandedWidth = isExpandedWidth,
            isExporting = isExportingIntelPack,
            onUpdateContributorHandle = { rawHandle ->
                viewModel.updateIntelContributorHandle(rawHandle)
            },
            onRegenerateScoutHandle = {
                viewModel.regenerateIntelScoutHandle()
            },
            onSetExportAnonymously = { anonymous ->
                viewModel.setIntelExportAnonymously(anonymous)
            },
            onExportPack = { options ->
                pendingIntelExportOptions = options
                intelPackExportLauncher.launch(
                    buildIntelPackExportFilename(
                        regionTags = options.regionTags,
                        createdAtMs = options.createdAtMs
                    )
                )
            },
            onDismiss = {
                if (!isExportingIntelPack) {
                    showIntelExportSheet = false
                }
            },
            roadFilter = shareIntelState.roadFilter,
            onSelectRoadFilter = viewModel::setIntelExportRoadFilter,
            homeWorkIntersection = shareIntelState.homeWorkIntersection,
            onDropHomeWorkTiles = viewModel::dropIntelExportTiles
        )
    }

    pendingPassengerAction?.let { deferredAction ->
        GaragePassengerConfirmDialog(
            onConfirmPassenger = {
                viewModel.confirmPassengerOverride()
                pendingPassengerAction = null
                deferredAction()
            },
            onDismiss = {
                pendingPassengerAction = null
            }
        )
    }

    // Share Intel Mode: Responsive Import Preview Sheet
    pendingIntelImportPreview?.let { (rawJson, previewSummary) ->
        ShareIntelImportPreviewSheet(
            summary = previewSummary,
            isExpandedWidth = isExpandedWidth,
            isImporting = isImportingIntelPack,
            onConfirmImport = { importOptions ->
                isImportingIntelPack = true
                scope.launch {
                    val result = viewModel.importIntelPackJson(
                        rawJson = rawJson,
                        options = importOptions
                    )
                    isImportingIntelPack = false
                    result.onSuccess { imported ->
                        pendingIntelImportPreview = null
                        onShowFeedback(imported.summaryMessage(), null, null)
                    }.onFailure { err ->
                        onShowFeedback(
                            err.localizedMessage ?: "Failed to import Intel Pack",
                            null,
                            null
                        )
                    }
                }
            },
            onDismiss = {
                if (!isImportingIntelPack) {
                    pendingIntelImportPreview = null
                }
            }
        )
    }

    // Share Intel Mode: Responsive Manage Imported Packs Sheet
    if (showManageIntelPacksSheet) {
        ShareIntelManagePacksSheet(
            importedPacks = shareIntelState.importedPacks,
            isExpandedWidth = isExpandedWidth,
            removingPackId = removingIntelPackId,
            onRemovePack = { packId ->
                removingIntelPackId = packId
                scope.launch {
                    val result = viewModel.removeImportedIntelPack(packId)
                    removingIntelPackId = null
                    result.onSuccess { removed ->
                        if (removed != null) {
                            onShowFeedback(
                                "Removed Intel Pack from ${removed.contributorHandle} (${removed.tileIds.size} tile(s))",
                                null,
                                null
                            )
                        }
                    }.onFailure { err ->
                        onShowFeedback(
                            err.localizedMessage ?: "Failed to remove imported Intel Pack",
                            null,
                            null
                        )
                    }
                }
            },
            onDismiss = {
                if (removingIntelPackId == null) {
                    showManageIntelPacksSheet = false
                }
            }
        )
    }
}

/**
 * Pure-JVM builder for privacy-safe SAF Intel Pack filenames (`intel_pack_REGION_YYYY-MM.json`).
 */
internal fun buildIntelPackExportFilename(
    regionTags: List<String>,
    createdAtMs: Long = System.currentTimeMillis()
): String {
    val primaryRegion = regionTags
        .asSequence()
        .map { sanitizeIntelRegionTagInput(it) }
        .firstOrNull { it.isNotEmpty() }
        ?: "GLOBAL"
    val yearMonth = IntelPackCodec.coarsenTimestampToYearMonth(createdAtMs)
    return "intel_pack_${primaryRegion}_${yearMonth}.json"
}

@Composable
private fun ShareIntelFloatingSelectionBar(
    totals: SelectedIntelExportTotals,
    isExpandedWidth: Boolean,
    onCancel: () -> Unit,
    onExport: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = RadarTheme.colors
    val canExport = totals.tileCount > 0 && totals.totalItemCount > 0
    val countsBreakdown = remember(totals) {
        val parts = buildList {
            if (totals.hotspotCount > 0) add("${totals.hotspotCount} hot")
            if (totals.lockoutCount > 0) add("${totals.lockoutCount} lock")
            if (totals.roadControlCount > 0) add("${totals.roadControlCount} ctrl")
            if (totals.cameraCount > 0) add("${totals.cameraCount} cam")
        }
        if (parts.isEmpty()) "Tap populated tiles" else parts.joinToString(" • ")
    }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = colors.canvas.copy(alpha = 0.95f),
        border = BorderStroke(1.25.dp, colors.accent.copy(alpha = 0.65f)),
        tonalElevation = 8.dp,
        shadowElevation = 6.dp,
        modifier = modifier
            .fillMaxWidth()
            .widthIn(max = if (isExpandedWidth) 640.dp else 520.dp)
            .testTag("share_intel_floating_bar")
    ) {
        if (isExpandedWidth) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = "${totals.tileCount} / ${IntelPackCodec.MAX_SELECTED_TILES} tiles • ${totals.totalItemCount} item(s)",
                        style = MaterialTheme.typography.titleSmall,
                        fontFamily = MonoFontFamily,
                        fontWeight = FontWeight.Bold,
                        color = colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = countsBreakdown,
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                OutlinedButton(
                    onClick = onCancel,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("share_intel_bar_cancel_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Cancel")
                }
                Button(
                    onClick = onExport,
                    enabled = canExport,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.accent,
                        contentColor = MaterialTheme.colorScheme.onPrimary
                    ),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("share_intel_bar_export_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Upload,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Export…")
                }
            }
        } else {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "${totals.tileCount} / ${IntelPackCodec.MAX_SELECTED_TILES} tiles",
                        style = MaterialTheme.typography.labelLarge,
                        fontFamily = MonoFontFamily,
                        fontWeight = FontWeight.Bold,
                        color = colors.textPrimary,
                        maxLines = 1,
                        softWrap = false
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = countsBreakdown,
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedButton(
                        onClick = onCancel,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("share_intel_bar_cancel_button")
                    ) {
                        Text("Cancel")
                    }
                    Button(
                        onClick = onExport,
                        enabled = canExport,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colors.accent,
                            contentColor = MaterialTheme.colorScheme.onPrimary
                        ),
                        modifier = Modifier
                            .weight(1.25f)
                            .heightIn(min = 48.dp)
                            .testTag("share_intel_bar_export_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Upload,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Export…")
                    }
                }
            }
        }
    }
}

@Composable
private fun HeatmapAccordionHeader(
    title: String,
    count: Int,
    expanded: Boolean,
    onToggle: () -> Unit,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    iconTint: androidx.compose.ui.graphics.Color,
    badgeContainerColor: androidx.compose.ui.graphics.Color,
    badgeContentColor: androidx.compose.ui.graphics.Color,
    testTag: String
) {
    val colors = RadarTheme.colors
    Surface(
        onClick = onToggle,
        shape = RoundedCornerShape(14.dp),
        color = colors.card,
        border = BorderStroke(
            width = 1.dp,
            color = if (expanded) colors.accent.copy(alpha = 0.45f) else colors.outline
        ),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .testTag(testTag)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = iconTint,
                modifier = Modifier.size(18.dp)
            )
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = badgeContainerColor
            ) {
                Text(
                    text = count.toString(),
                    fontFamily = MonoFontFamily,
                    fontWeight = FontWeight.Bold,
                    style = MaterialTheme.typography.labelSmall,
                    color = badgeContentColor,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                )
            }
            Icon(
                imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                contentDescription = if (expanded) "Collapse $title" else "Expand $title",
                tint = colors.textSecondary,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

@Composable
private fun VerifiedManualRoadControlRow(
    pin: HeatmapRoadControlPin,
    selected: Boolean,
    onClick: () -> Unit
) {
    val colors = RadarTheme.colors
    val isStopSign = pin.controlType == RoadControlType.STOP_SIGN
    val typeAccent = if (isStopSign) colors.dangerAccent else colors.accent
    val sourceLabel = if (pin.source == RoadControlSource.USER_LOCKED) "Manual" else "Verified"
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(12.dp),
        color = if (selected) typeAccent.copy(alpha = 0.14f) else colors.card,
        border = BorderStroke(
            width = 1.dp,
            color = if (selected) typeAccent else colors.outline
        ),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .testTag("verified_road_control_row_${pin.id}")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Surface(
                shape = RoundedCornerShape(6.dp),
                color = if (isStopSign) colors.dangerBg else colors.accentContainer
            ) {
                Text(
                    text = pin.controlType.shortLabel,
                    fontFamily = MonoFontFamily,
                    fontWeight = FontWeight.Bold,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (isStopSign) colors.onDanger else colors.onAccentContainer,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
                )
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = pin.roadName.ifBlank { pin.controlType.label },
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = String.format(Locale.US, "%.5f, %.5f", pin.latitude, pin.longitude),
                    fontFamily = MonoFontFamily,
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.textSecondary,
                    maxLines = 1,
                    softWrap = false
                )
            }
            if (pin.isRlcMrcdMuted) {
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = colors.successAccent.copy(alpha = 0.16f),
                    border = BorderStroke(1.dp, colors.successAccent.copy(alpha = 0.45f))
                ) {
                    Text(
                        text = "RLC Muted",
                        fontFamily = MonoFontFamily,
                        fontWeight = FontWeight.SemiBold,
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.successAccent,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                if (pin.userLocked) {
                    Icon(
                        imageVector = Icons.Default.Lock,
                        contentDescription = null,
                        tint = colors.successAccent,
                        modifier = Modifier.size(12.dp)
                    )
                }
                Text(
                    text = sourceLabel,
                    fontFamily = MonoFontFamily,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (pin.userLocked) colors.successAccent else colors.textSecondary,
                    maxLines = 1,
                    softWrap = false
                )
            }
        }
    }
}
