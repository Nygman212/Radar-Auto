package com.example.phone

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Traffic
import androidx.compose.material.icons.filled.Upload
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.Whatshot
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.heatmap.HomeWorkTileIntersection
import com.example.heatmap.ImportedIntelPackRecord
import com.example.heatmap.IntelConflictRule
import com.example.heatmap.IntelImportMode
import com.example.heatmap.IntelLockoutTrust
import com.example.heatmap.IntelPackCodec
import com.example.heatmap.IntelPackExportOptions
import com.example.heatmap.IntelPackImportOptions
import com.example.heatmap.IntelPackPreviewSummary
import com.example.heatmap.IntelRoadFilter
import com.example.heatmap.IntelSharePrefs
import com.example.heatmap.IntelTileCountSummary
import com.example.ui.theme.MonoFontFamily
import com.example.ui.theme.RadarTheme
import java.util.Locale

private const val MAX_INTEL_REGION_TAGS = 12
private const val MAX_INTEL_REGION_TAG_LENGTH = 40

/**
 * Aggregated per-layer exportable item totals across the currently selected `0.25° × 0.25°` tiles.
 */
data class SelectedIntelExportTotals(
    val tileCount: Int,
    val hotspotCount: Int,
    val lockoutCount: Int,
    val roadControlCount: Int,
    val cameraCount: Int
) {
    val totalItemCount: Int
        get() = hotspotCount + lockoutCount + roadControlCount + cameraCount

    fun enabledItemCount(
        includeHotspots: Boolean,
        includeLockouts: Boolean,
        includeRoadControls: Boolean,
        includeCameras: Boolean
    ): Int {
        var total = 0
        if (includeHotspots) total += hotspotCount
        if (includeLockouts) total += lockoutCount
        if (includeRoadControls) total += roadControlCount
        if (includeCameras) total += cameraCount
        return total
    }
}

/**
 * Pure-JVM aggregator computing per-layer item totals across [selectedTileIds].
 */
fun computeSelectedIntelExportTotals(
    selectedTileIds: Set<String>,
    tileCounts: Map<String, IntelTileCountSummary>
): SelectedIntelExportTotals {
    val normalizedIds = IntelPackCodec.normalizeSelectedTileIds(selectedTileIds)
    var hotspots = 0
    var lockouts = 0
    var roadControls = 0
    var cameras = 0
    for (tileId in normalizedIds) {
        val summary = tileCounts[tileId] ?: continue
        hotspots += summary.hotspotCount
        lockouts += summary.lockoutCount
        roadControls += summary.roadControlCount
        cameras += summary.cameraCount
    }
    return SelectedIntelExportTotals(
        tileCount = normalizedIds.size,
        hotspotCount = hotspots,
        lockoutCount = lockouts,
        roadControlCount = roadControls,
        cameraCount = cameras
    )
}

/**
 * Pure-JVM sanitizer for user-entered or derived regional tag chips (e.g., `US-NY`).
 */
fun sanitizeIntelRegionTagInput(raw: String): String {
    val cleaned = raw.trim()
        .uppercase(Locale.US)
        .replace(Regex("""\s+"""), "-")
        .filter { ch -> ch in 'A'..'Z' || ch in '0'..'9' || ch == '-' || ch == '_' }
        .trim('-', '_')
    return cleaned.take(MAX_INTEL_REGION_TAG_LENGTH)
}

/**
 * Pure-JVM helper deriving coarse default regional tag chips (e.g., `US-NY`, `US-CA`, `US`, `CA`)
 * from the geographic centroids of [selectedTileIds]. Never performs network lookups.
 */
fun deriveDefaultIntelRegionTags(selectedTileIds: Set<String>): List<String> {
    val normalized = IntelPackCodec.normalizeSelectedTileIds(selectedTileIds)
    if (normalized.isEmpty()) return emptyList()
    val derived = LinkedHashSet<String>()
    for (tileId in normalized) {
        val key = IntelPackCodec.parseTileId(tileId) ?: continue
        val bounds = IntelPackCodec.tileBounds(key)
        val lat = bounds.centerLat
        val lon = bounds.centerLon
        val tag = when {
            lat in 40.4..45.1 && lon in -79.8..-71.8 -> "US-NY"
            lat in 38.9..41.4 && lon in -75.6..-73.8 -> "US-NJ"
            lat in 41.0..42.1 && lon in -73.8..-71.7 -> "US-CT"
            lat in 41.2..42.9 && lon in -73.6..-69.9 -> "US-MA"
            lat in 39.7..42.3 && lon in -80.6..-74.6 -> "US-PA"
            lat in 32.5..42.1 && lon in -124.5..-114.1 -> "US-CA"
            lat in 25.8..36.6 && lon in -106.7..-93.5 -> "US-TX"
            lat in 24.4..31.1 && lon in -87.7..-79.9 -> "US-FL"
            lat in 37.0..42.5 && lon in -91.6..-87.0 -> "US-IL"
            lat in 45.5..49.1 && lon in -124.8..-116.9 -> "US-WA"
            lat in 36.9..41.1 && lon in -109.1..-102.0 -> "US-CO"
            lat in 30.3..35.1 && lon in -85.7..-80.8 -> "US-GA"
            lat in 33.8..36.6 && lon in -84.4..-75.4 -> "US-NC"
            lat in 36.5..39.5 && lon in -83.7..-75.2 -> "US-VA"
            lat in 24.4..49.5 && lon in -125.0..-66.9 -> "US"
            lat in 41.7..60.0 && lon in -141.0..-52.6 -> "CA"
            lat in 35.0..71.0 && lon in -11.0..32.0 -> "EU"
            lat in -44.0..-10.0 && lon in 112.0..154.0 -> "AU"
            else -> {
                val ns = if (lat >= 0.0) "N" else "S"
                val ew = if (lon >= 0.0) "E" else "W"
                String.format(
                    Locale.US,
                    "GRID-%02d%s-%03d%s",
                    kotlin.math.abs(lat.toInt()),
                    ns,
                    kotlin.math.abs(lon.toInt()),
                    ew
                )
            }
        }
        derived.add(tag)
        if (derived.size >= MAX_INTEL_REGION_TAGS) break
    }
    return derived.toList()
}

/**
 * Pure-JVM warning copy formatter for [HomeWorkTileIntersection] naming Home, Work, or Home & Work
 * alongside the intersecting tile count.
 */
internal fun formatHomeWorkWarningLabel(intersection: HomeWorkTileIntersection): String {
    val affectedArea = when {
        intersection.hasHomeIntersection && intersection.hasWorkIntersection -> "Home & Work"
        intersection.hasHomeIntersection -> "Home"
        intersection.hasWorkIntersection -> "Work"
        else -> return ""
    }
    val tileCount = intersection.intersectingTileIds.size
    val tileNoun = if (tileCount == 1) "tile" else "tiles"
    return "Selection overlaps $affectedArea ($tileCount $tileNoun)"
}

/**
 * Responsive Share Intel Mode Export sheet.
 * - Compact (`< 600 dp`): edge-to-edge Material 3 [ModalBottomSheet].
 * - Unfolded (`>= 600 dp`): centered width-capped dialog (`maxWidth = 600.dp`) with a 2-column
 *   internal layout (left: road filter, layer toggles & regional tags; right: contributor identity
 *   & privacy summary), full-width Home/Work tile warning banner when applicable, and pinned bottom
 *   Export CTA.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ShareIntelExportSheet(
    selectedTileIds: Set<String>,
    tileCounts: Map<String, IntelTileCountSummary>,
    prefs: IntelSharePrefs,
    isExpandedWidth: Boolean = false,
    isExporting: Boolean = false,
    initialRegionTags: List<String> = emptyList(),
    onUpdateContributorHandle: (String) -> Unit,
    onRegenerateScoutHandle: () -> Unit,
    onSetExportAnonymously: (Boolean) -> Unit,
    onExportPack: (IntelPackExportOptions) -> Unit,
    onDismiss: () -> Unit,
    roadFilter: IntelRoadFilter = IntelRoadFilter.ALL_ROADS,
    onSelectRoadFilter: (IntelRoadFilter) -> Unit = {},
    homeWorkIntersection: HomeWorkTileIntersection = HomeWorkTileIntersection(),
    onDropHomeWorkTiles: (Set<String>) -> Unit = {}
) {
    val colors = RadarTheme.colors
    val totals = remember(selectedTileIds, tileCounts) {
        computeSelectedIntelExportTotals(selectedTileIds, tileCounts)
    }
    var includeHotspots by remember { mutableStateOf(true) }
    var includeLockouts by remember { mutableStateOf(true) }
    var includeRoadControls by remember { mutableStateOf(true) }
    var includeCameras by remember { mutableStateOf(true) }

    var handleDraft by remember { mutableStateOf(prefs.contributorHandle) }
    LaunchedEffect(prefs.contributorHandle) {
        handleDraft = prefs.contributorHandle
    }
    var exportAnonymously by remember { mutableStateOf(prefs.exportAnonymously) }
    LaunchedEffect(prefs.exportAnonymously) {
        exportAnonymously = prefs.exportAnonymously
    }
    var rotateHandleForExport by rememberSaveable(prefs.rotateHandlePerExport) {
        mutableStateOf(prefs.rotateHandlePerExport)
    }

    val seededTags = remember(selectedTileIds, initialRegionTags) {
        val cleanedInitial = initialRegionTags
            .map { sanitizeIntelRegionTagInput(it) }
            .filter { it.isNotEmpty() }
            .distinct()
            .take(MAX_INTEL_REGION_TAGS)
        if (cleanedInitial.isNotEmpty()) cleanedInitial else deriveDefaultIntelRegionTags(selectedTileIds)
    }
    var regionTags by remember(seededTags) { mutableStateOf(seededTags) }
    var newTagInput by remember { mutableStateOf("") }

    val enabledItemCount = totals.enabledItemCount(
        includeHotspots = includeHotspots,
        includeLockouts = includeLockouts,
        includeRoadControls = includeRoadControls,
        includeCameras = includeCameras
    )
    val canExport = !isExporting && totals.tileCount > 0 && enabledItemCount > 0
    val currentMonth = remember {
        IntelPackCodec.coarsenTimestampToYearMonth(System.currentTimeMillis())
    }

    fun addRegionTag() {
        val cleaned = sanitizeIntelRegionTagInput(newTagInput)
        if (cleaned.isNotEmpty() && cleaned !in regionTags && regionTags.size < MAX_INTEL_REGION_TAGS) {
            regionTags = regionTags + cleaned
        }
        newTagInput = ""
    }

    ShareIntelResponsiveContainer(
        isExpandedWidth = isExpandedWidth,
        title = "Export Intel Pack",
        subtitle = "${totals.tileCount}/${IntelPackCodec.MAX_SELECTED_TILES} tile(s) • $enabledItemCount item(s)",
        headerIcon = Icons.Default.Upload,
        headerTint = colors.accent,
        sheetTestTag = "share_intel_export_sheet",
        closeButtonTestTag = "share_intel_export_close_button",
        onDismiss = onDismiss,
        bottomBar = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(
                    onClick = onDismiss,
                    enabled = !isExporting,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("share_intel_export_cancel_button")
                ) {
                    Text("Cancel")
                }
                Button(
                    onClick = {
                        val sanitizedHandle = IntelPackCodec.sanitizeContributorHandle(
                            raw = handleDraft,
                            fallback = prefs.contributorHandle.ifBlank { IntelPackCodec.ANONYMOUS_CONTRIBUTOR_HANDLE }
                        )
                        if (!exportAnonymously && sanitizedHandle != prefs.contributorHandle) {
                            onUpdateContributorHandle(sanitizedHandle)
                        }
                        onExportPack(
                            IntelPackExportOptions(
                                selectedTileIds = IntelPackCodec.normalizeSelectedTileIds(selectedTileIds).toSet(),
                                includeHotspots = includeHotspots,
                                includeLockouts = includeLockouts,
                                includeRoadControls = includeRoadControls,
                                includeCameras = includeCameras,
                                contributorHandle = if (exportAnonymously) {
                                    IntelPackCodec.ANONYMOUS_CONTRIBUTOR_HANDLE
                                } else {
                                    sanitizedHandle
                                },
                                exportAnonymously = exportAnonymously,
                                regionTags = regionTags,
                                roadFilter = roadFilter,
                                rotateHandleForExport = !exportAnonymously && rotateHandleForExport
                            )
                        )
                    },
                    enabled = canExport,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.accent,
                        contentColor = MaterialTheme.colorScheme.onPrimary
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("share_intel_export_confirm_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Upload,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = if (isExporting) "Exporting…" else "Export .json",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    ) { useTwoColumns ->
        val leftColumnContent: @Composable () -> Unit = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                ShareIntelSectionHeader(
                    title = "Road Filter",
                    trailing = roadFilter.shortLabel
                )
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("share_intel_road_filter_selector")
                    ) {
                        IntelRoadFilter.entries.forEach { option ->
                            val isSelected = roadFilter == option
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = if (isSelected) colors.accentContainer else colors.cardElevated,
                                border = BorderStroke(
                                    width = 1.dp,
                                    color = if (isSelected) colors.accent else colors.outline
                                ),
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .heightIn(min = 48.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .selectable(
                                        selected = isSelected,
                                        role = Role.RadioButton,
                                        onClick = { onSelectRoadFilter(option) }
                                    )
                                    .testTag("share_intel_road_filter_${option.name.lowercase(Locale.US)}")
                            ) {
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
                                ) {
                                    Text(
                                        text = option.shortLabel,
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                        color = if (isSelected) colors.onAccentContainer else colors.textSecondary,
                                        maxLines = 1,
                                        softWrap = false,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                    Text(
                        text = when (roadFilter) {
                            IntelRoadFilter.ALL_ROADS ->
                                "Exports every eligible ground-truth item in selected tiles."
                            IntelRoadFilter.THIN_SURFACE_STREETS ->
                                "Thins dense neighborhood streets while keeping primary roads and corridors."
                            IntelRoadFilter.HIGHWAYS_ONLY ->
                                "Exports highway, freeway, and interstate corridors only."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textSecondary
                    )
                }

                ShareIntelSectionHeader(
                    title = "Ground-Truth Layers",
                    trailing = "$enabledItemCount selected"
                )
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    ShareIntelLayerToggleRow(
                        icon = Icons.Default.Whatshot,
                        iconTint = colors.dangerAccent,
                        title = "Verified Hotspots",
                        subtitle = "Aggregated radar detections",
                        count = totals.hotspotCount,
                        checked = includeHotspots,
                        onCheckedChange = { includeHotspots = it },
                        testTag = "share_intel_export_toggle_hotspots"
                    )
                    ShareIntelLayerToggleRow(
                        icon = Icons.Default.Lock,
                        iconTint = colors.accent,
                        title = "Directional Lockouts",
                        subtitle = "Ka, Laser & POP excluded",
                        count = totals.lockoutCount,
                        checked = includeLockouts,
                        onCheckedChange = { includeLockouts = it },
                        testTag = "share_intel_export_toggle_lockouts"
                    )
                    ShareIntelLayerToggleRow(
                        icon = Icons.Default.Traffic,
                        iconTint = colors.successAccent,
                        title = "Manual Road Controls",
                        subtitle = "Confirmed manual overrides only",
                        count = totals.roadControlCount,
                        checked = includeRoadControls,
                        onCheckedChange = { includeRoadControls = it },
                        testTag = "share_intel_export_toggle_road_controls"
                    )
                    ShareIntelLayerToggleRow(
                        icon = Icons.Default.CameraAlt,
                        iconTint = colors.warningAccent,
                        title = "MRCD Cameras",
                        subtitle = "MRCD-confirmed cameras only",
                        count = totals.cameraCount,
                        checked = includeCameras,
                        onCheckedChange = { includeCameras = it },
                        testTag = "share_intel_export_toggle_cameras"
                    )
                }

                ShareIntelSectionHeader(
                    title = "Regional Tags",
                    trailing = "${regionTags.size}/$MAX_INTEL_REGION_TAGS"
                )
                if (regionTags.isNotEmpty()) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        regionTags.forEach { tag ->
                            ShareIntelRemovableTagChip(
                                tag = tag,
                                onRemove = { regionTags = regionTags.filterNot { it == tag } }
                            )
                        }
                    }
                } else {
                    Text(
                        text = "No regional tags yet. Add a region code such as US-NY.",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textSecondary
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = newTagInput,
                        onValueChange = { raw ->
                            if (raw.length <= MAX_INTEL_REGION_TAG_LENGTH) {
                                newTagInput = raw
                            }
                        },
                        singleLine = true,
                        label = { Text("Add region tag (e.g. US-NY)") },
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { addRegionTag() }),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("share_intel_region_tag_input")
                    )
                    OutlinedButton(
                        onClick = { addRegionTag() },
                        enabled = sanitizeIntelRegionTagInput(newTagInput).isNotEmpty() &&
                            regionTags.size < MAX_INTEL_REGION_TAGS,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("share_intel_region_tag_add_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Add,
                            contentDescription = "Add regional tag",
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Add")
                    }
                }
            }
        }

        val rightColumnContent: @Composable () -> Unit = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                ShareIntelSectionHeader(
                    title = "Contributor Identity",
                    trailing = currentMonth
                )
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = colors.cardElevated,
                    border = BorderStroke(1.dp, colors.outline),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            OutlinedTextField(
                                value = if (exportAnonymously) {
                                    IntelPackCodec.ANONYMOUS_CONTRIBUTOR_HANDLE
                                } else {
                                    handleDraft
                                },
                                onValueChange = { updated ->
                                    if (!exportAnonymously && updated.length <= 32) {
                                        handleDraft = updated
                                    }
                                },
                                enabled = !exportAnonymously,
                                singleLine = true,
                                label = { Text("Pseudonymous handle") },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Default.Person,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp)
                                    )
                                },
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                                keyboardActions = KeyboardActions(
                                    onDone = {
                                        if (!exportAnonymously) {
                                            onUpdateContributorHandle(handleDraft)
                                        }
                                    }
                                ),
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("share_intel_handle_input")
                            )
                            IconButton(
                                onClick = {
                                    if (!exportAnonymously) {
                                        onRegenerateScoutHandle()
                                    }
                                },
                                enabled = !exportAnonymously,
                                modifier = Modifier.testTag("share_intel_regenerate_handle_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Refresh,
                                    contentDescription = "Regenerate pseudonymous handle",
                                    tint = if (exportAnonymously) colors.textMuted else colors.accent
                                )
                            }
                        }

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .toggleable(
                                    value = exportAnonymously,
                                    role = Role.Switch,
                                    onValueChange = { checked ->
                                        exportAnonymously = checked
                                        onSetExportAnonymously(checked)
                                    }
                                )
                                .padding(horizontal = 4.dp, vertical = 4.dp)
                                .testTag("share_intel_anonymous_toggle"),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Export Anonymously",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = colors.textPrimary
                                )
                                Text(
                                    text = "Replaces your handle with Anonymous in the pack",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.textSecondary
                                )
                            }
                            Switch(
                                checked = exportAnonymously,
                                onCheckedChange = null,
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
                                    checkedTrackColor = colors.accent
                                )
                            )
                        }

                        HorizontalDivider(color = colors.divider)

                        val rotateEnabled = !exportAnonymously
                        val rotateChecked = rotateEnabled && rotateHandleForExport
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .toggleable(
                                    value = rotateChecked,
                                    enabled = rotateEnabled,
                                    role = Role.Switch,
                                    onValueChange = { checked ->
                                        rotateHandleForExport = checked
                                    }
                                )
                                .padding(horizontal = 4.dp, vertical = 4.dp)
                                .testTag("share_intel_rotate_handle_toggle"),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Rotate Handle This Export",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (rotateEnabled) colors.textPrimary else colors.textMuted
                                )
                                Text(
                                    text = if (rotateEnabled) {
                                        "Uses a one-time Scout handle for this pack without changing your saved handle"
                                    } else {
                                        "Disabled while exporting anonymously"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (rotateEnabled) colors.textSecondary else colors.textMuted
                                )
                            }
                            Switch(
                                checked = rotateChecked,
                                onCheckedChange = null,
                                enabled = rotateEnabled,
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
                                    checkedTrackColor = colors.accent
                                )
                            )
                        }
                    }
                }

                // Privacy scrubbing summary card
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = colors.accentContainer.copy(alpha = 0.55f),
                    border = BorderStroke(1.dp, colors.accent.copy(alpha = 0.55f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("share_intel_privacy_summary_card")
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.Top
                    ) {
                        Icon(
                            imageVector = Icons.Default.Shield,
                            contentDescription = null,
                            tint = colors.accent,
                            modifier = Modifier
                                .padding(top = 2.dp)
                                .size(20.dp)
                        )
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                text = "Privacy Scrubbing Active",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold,
                                color = colors.textPrimary
                            )
                            Text(
                                text = "YYYY-MM timestamps • zero breadcrumbs, garages, Home/Work, or API keys",
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.textPrimary
                            )
                        }
                    }
                }
            }
        }

        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            if (homeWorkIntersection.hasIntersection) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = colors.warningAccent.copy(alpha = 0.16f),
                    border = BorderStroke(1.dp, colors.warningAccent),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("share_intel_home_work_warning_card")
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.Top
                        ) {
                            Icon(
                                imageVector = Icons.Default.Warning,
                                contentDescription = null,
                                tint = colors.warningAccent,
                                modifier = Modifier
                                    .padding(top = 2.dp)
                                    .size(20.dp)
                            )
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Text(
                                    text = formatHomeWorkWarningLabel(homeWorkIntersection),
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.Bold,
                                    color = colors.textPrimary
                                )
                                Text(
                                    text = "Saved Home/Work pins are never exported, but dropping overlapping tiles prevents coarse neighborhood inference.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.textPrimary
                                )
                            }
                        }
                        OutlinedButton(
                            onClick = {
                                onDropHomeWorkTiles(homeWorkIntersection.intersectingTileIds)
                            },
                            enabled = !isExporting,
                            border = BorderStroke(1.dp, colors.warningAccent),
                            colors = ButtonDefaults.outlinedButtonColors(
                                contentColor = colors.warningAccent
                            ),
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag("share_intel_drop_home_work_tiles_button")
                        ) {
                            Text(
                                text = "Drop Home/Work Tiles",
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }

            if (useTwoColumns) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    verticalAlignment = Alignment.Top
                ) {
                    Box(modifier = Modifier.weight(1f)) { leftColumnContent() }
                    Box(modifier = Modifier.weight(1f)) { rightColumnContent() }
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    leftColumnContent()
                    rightColumnContent()
                }
            }
        }
    }
}

/**
 * Responsive Share Intel Mode Import Preview sheet.
 * - Compact (`< 600 dp`): edge-to-edge Material 3 [ModalBottomSheet].
 * - Unfolded (`>= 600 dp`): centered width-capped dialog (`maxWidth = 600.dp`) with a 2-column
 *   internal layout (left: pack header summary & layer toggles; right: Import Mode, Lockout Trust
 *   with inline amber safety banner, and Conflict Rule) and pinned bottom Import CTA.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ShareIntelImportPreviewSheet(
    summary: IntelPackPreviewSummary,
    isExpandedWidth: Boolean = false,
    isImporting: Boolean = false,
    onConfirmImport: (IntelPackImportOptions) -> Unit,
    onDismiss: () -> Unit
) {
    val colors = RadarTheme.colors
    var importMode by remember(summary.packId) { mutableStateOf(IntelImportMode.MERGE) }
    var lockoutTrust by remember(summary.packId) { mutableStateOf(IntelLockoutTrust.SEND_TO_SUGGESTIONS) }
    var conflictRule by remember(summary.packId) { mutableStateOf(IntelConflictRule.KEEP_MINE) }

    var includeHotspots by remember(summary.packId) { mutableStateOf(summary.hotspotCount > 0) }
    var includeLockouts by remember(summary.packId) { mutableStateOf(summary.lockoutCount > 0) }
    var includeRoadControls by remember(summary.packId) { mutableStateOf(summary.roadControlCount > 0) }
    var includeCameras by remember(summary.packId) { mutableStateOf(summary.cameraCount > 0) }

    val selectedCount = (if (includeHotspots) summary.hotspotCount else 0) +
        (if (includeLockouts) summary.lockoutCount else 0) +
        (if (includeRoadControls) summary.roadControlCount else 0) +
        (if (includeCameras) summary.cameraCount else 0)
    val canImport = !isImporting && selectedCount > 0

    ShareIntelResponsiveContainer(
        isExpandedWidth = isExpandedWidth,
        title = "Import Intel Pack",
        subtitle = "${summary.contributorHandle} • ${summary.createdMonth} • ${summary.tileCount} tile(s)",
        headerIcon = Icons.Default.Download,
        headerTint = colors.successAccent,
        sheetTestTag = "share_intel_import_preview_sheet",
        closeButtonTestTag = "share_intel_import_close_button",
        onDismiss = onDismiss,
        bottomBar = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(
                    onClick = onDismiss,
                    enabled = !isImporting,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("share_intel_import_cancel_button")
                ) {
                    Text("Cancel")
                }
                Button(
                    onClick = {
                        onConfirmImport(
                            IntelPackImportOptions(
                                importMode = importMode,
                                lockoutTrust = lockoutTrust,
                                conflictRule = conflictRule,
                                includeHotspots = includeHotspots,
                                includeLockouts = includeLockouts,
                                includeRoadControls = includeRoadControls,
                                includeCameras = includeCameras,
                                selectedTileIds = summary.tileIds.toSet()
                            )
                        )
                    },
                    enabled = canImport,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.successAccent,
                        contentColor = MaterialTheme.colorScheme.onPrimary
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("share_intel_import_confirm_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Download,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = if (isImporting) "Importing…" else "Import $selectedCount item(s)",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    ) { useTwoColumns ->
        val leftColumnContent: @Composable () -> Unit = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                // Pack summary card
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = colors.cardElevated,
                    border = BorderStroke(1.dp, colors.outline),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("share_intel_import_summary_card")
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Person,
                                    contentDescription = null,
                                    tint = colors.accent,
                                    modifier = Modifier.size(16.dp)
                                )
                                Text(
                                    text = summary.contributorHandle,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = colors.textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Text(
                                text = "${summary.createdMonth} • ${summary.tileCount} tile(s)",
                                style = MaterialTheme.typography.labelMedium,
                                fontFamily = MonoFontFamily,
                                color = colors.textSecondary
                            )
                        }

                        if (summary.regionTags.isNotEmpty()) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                summary.regionTags.forEach { tag ->
                                    ShareIntelStaticBadge(
                                        label = tag,
                                        containerColor = colors.accentContainer,
                                        contentColor = colors.onAccentContainer
                                    )
                                }
                            }
                        }

                        // Ka / Laser / POP permanent safety note
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = colors.card,
                            border = BorderStroke(
                                1.dp,
                                if (summary.blockedProtectedLockoutCount > 0) {
                                    colors.warningAccent.copy(alpha = 0.65f)
                                } else {
                                    colors.outline
                                }
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("share_intel_import_safety_note")
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Shield,
                                    contentDescription = null,
                                    tint = if (summary.blockedProtectedLockoutCount > 0) {
                                        colors.warningAccent
                                    } else {
                                        colors.successAccent
                                    },
                                    modifier = Modifier.size(16.dp)
                                )
                                Text(
                                    text = if (summary.blockedProtectedLockoutCount > 0) {
                                        "${summary.blockedProtectedLockoutCount} Ka/Laser/POP lockout(s) blocked — safety bands remain permanently protected."
                                    } else {
                                        "Ka, Laser, and POP lockouts are permanently blocked for safety."
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.textPrimary
                                )
                            }
                        }
                    }
                }

                ShareIntelSectionHeader(
                    title = "Layers to Import",
                    trailing = "$selectedCount/${summary.totalItemCount}"
                )
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    ShareIntelLayerToggleRow(
                        icon = Icons.Default.Whatshot,
                        iconTint = colors.dangerAccent,
                        title = "Verified Hotspots",
                        subtitle = "Historical radar detections",
                        count = summary.hotspotCount,
                        checked = includeHotspots,
                        enabled = summary.hotspotCount > 0,
                        onCheckedChange = { includeHotspots = it },
                        testTag = "share_intel_import_toggle_hotspots"
                    )
                    ShareIntelLayerToggleRow(
                        icon = Icons.Default.Lock,
                        iconTint = colors.accent,
                        title = "Directional Lockouts",
                        subtitle = if (lockoutTrust == IntelLockoutTrust.SEND_TO_SUGGESTIONS) {
                            "Queued in Suggestions for review"
                        } else {
                            "Activated immediately on import"
                        },
                        count = summary.lockoutCount,
                        checked = includeLockouts,
                        enabled = summary.lockoutCount > 0,
                        onCheckedChange = { includeLockouts = it },
                        testTag = "share_intel_import_toggle_lockouts"
                    )
                    ShareIntelLayerToggleRow(
                        icon = Icons.Default.Traffic,
                        iconTint = colors.successAccent,
                        title = "Manual Road Controls",
                        subtitle = "Confirmed traffic lights & stops",
                        count = summary.roadControlCount,
                        checked = includeRoadControls,
                        enabled = summary.roadControlCount > 0,
                        onCheckedChange = { includeRoadControls = it },
                        testTag = "share_intel_import_toggle_road_controls"
                    )
                    ShareIntelLayerToggleRow(
                        icon = Icons.Default.CameraAlt,
                        iconTint = colors.warningAccent,
                        title = "MRCD Cameras",
                        subtitle = "Validated MRCD cameras",
                        count = summary.cameraCount,
                        checked = includeCameras,
                        enabled = summary.cameraCount > 0,
                        onCheckedChange = { includeCameras = it },
                        testTag = "share_intel_import_toggle_cameras"
                    )
                }
            }
        }

        val rightColumnContent: @Composable () -> Unit = {
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                // Import Mode
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    ShareIntelSectionHeader(title = "Import Mode")
                    ShareIntelSegmentedPair(
                        leftLabel = "Merge",
                        leftSelected = importMode == IntelImportMode.MERGE,
                        leftTestTag = "share_intel_mode_merge",
                        onSelectLeft = { importMode = IntelImportMode.MERGE },
                        rightLabel = "Overwrite Selected Tiles",
                        rightSelected = importMode == IntelImportMode.OVERWRITE_TILES,
                        rightTestTag = "share_intel_mode_overwrite",
                        onSelectRight = { importMode = IntelImportMode.OVERWRITE_TILES }
                    )
                    Text(
                        text = if (importMode == IntelImportMode.MERGE) {
                            "Adds new pack intel alongside your local data."
                        } else {
                            "Replaces local ground-truth records inside this pack's ${summary.tileCount} tile(s)."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textSecondary
                    )
                }

                // Lockout Trust (defaults to Send to Suggestions)
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    ShareIntelSectionHeader(title = "Lockout Trust")
                    ShareIntelSegmentedPair(
                        leftLabel = "Send to Suggestions",
                        leftSelected = lockoutTrust == IntelLockoutTrust.SEND_TO_SUGGESTIONS,
                        leftTestTag = "share_intel_trust_suggestions",
                        onSelectLeft = { lockoutTrust = IntelLockoutTrust.SEND_TO_SUGGESTIONS },
                        rightLabel = "Add as Active",
                        rightSelected = lockoutTrust == IntelLockoutTrust.ADD_AS_ACTIVE,
                        rightTestTag = "share_intel_trust_active",
                        onSelectRight = { lockoutTrust = IntelLockoutTrust.ADD_AS_ACTIVE }
                    )
                    AnimatedVisibility(
                        visible = lockoutTrust == IntelLockoutTrust.ADD_AS_ACTIVE,
                        enter = fadeIn() + expandVertically(),
                        exit = fadeOut() + shrinkVertically()
                    ) {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = colors.warningAccent.copy(alpha = 0.16f),
                            border = BorderStroke(1.dp, colors.warningAccent),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 4.dp)
                                .testTag("share_intel_active_lockout_warning")
                        ) {
                            Row(
                                modifier = Modifier.padding(10.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.Top
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Warning,
                                    contentDescription = null,
                                    tint = colors.warningAccent,
                                    modifier = Modifier
                                        .padding(top = 2.dp)
                                        .size(18.dp)
                                )
                                Text(
                                    text = "Imported lockouts will mute matching alerts immediately. Ka, Laser, and POP remain permanently protected.",
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = FontWeight.Medium,
                                    color = colors.textPrimary
                                )
                            }
                        }
                    }
                }

                // Conflict Rule
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    ShareIntelSectionHeader(title = "Conflict Rule")
                    ShareIntelSegmentedPair(
                        leftLabel = "Keep Mine",
                        leftSelected = conflictRule == IntelConflictRule.KEEP_MINE,
                        leftTestTag = "share_intel_conflict_keep_mine",
                        onSelectLeft = { conflictRule = IntelConflictRule.KEEP_MINE },
                        rightLabel = "Prefer Imported",
                        rightSelected = conflictRule == IntelConflictRule.PREFER_IMPORTED,
                        rightTestTag = "share_intel_conflict_prefer_imported",
                        onSelectRight = { conflictRule = IntelConflictRule.PREFER_IMPORTED }
                    )
                    Text(
                        text = if (conflictRule == IntelConflictRule.KEEP_MINE) {
                            "Preserves your existing local records when coordinates overlap."
                        } else {
                            "Updates overlapping local records with values from this pack."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textSecondary
                    )
                }
            }
        }

        if (useTwoColumns) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalAlignment = Alignment.Top
            ) {
                Box(modifier = Modifier.weight(1f)) { leftColumnContent() }
                Box(modifier = Modifier.weight(1f)) { rightColumnContent() }
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                leftColumnContent()
                rightColumnContent()
            }
        }
    }
}

/**
 * Responsive Share Intel Mode Manage Imported Packs sheet.
 * Lists all imported packs with handle, `YYYY-MM` month, region tags, tile/item counts,
 * and a 1-tap **Remove Imported Pack** confirmation action.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ShareIntelManagePacksSheet(
    importedPacks: List<ImportedIntelPackRecord>,
    isExpandedWidth: Boolean = false,
    removingPackId: String? = null,
    onRemovePack: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val colors = RadarTheme.colors
    var pendingRemovePack by remember { mutableStateOf<ImportedIntelPackRecord?>(null) }

    ShareIntelResponsiveContainer(
        isExpandedWidth = isExpandedWidth,
        title = "Imported Intel Packs",
        subtitle = "${importedPacks.size} pack(s) installed",
        headerIcon = Icons.Default.Layers,
        headerTint = colors.accent,
        sheetTestTag = "share_intel_manage_packs_sheet",
        closeButtonTestTag = "share_intel_manage_close_button",
        scrollableBody = false,
        onDismiss = onDismiss,
        bottomBar = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                Button(
                    onClick = onDismiss,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.accent,
                        contentColor = MaterialTheme.colorScheme.onPrimary
                    ),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("share_intel_manage_done_button")
                ) {
                    Text("Done")
                }
            }
        }
    ) { _ ->
        if (importedPacks.isEmpty()) {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = colors.cardElevated,
                border = BorderStroke(1.dp, colors.outline),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("share_intel_manage_empty_state")
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 28.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Public,
                        contentDescription = null,
                        tint = colors.accent,
                        modifier = Modifier.size(32.dp)
                    )
                    Text(
                        text = "No imported Intel Packs",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = colors.textPrimary
                    )
                    Text(
                        text = "Import a shared .json Intel Pack to review its tiles, contributor, and 1-tap removal controls here.",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textSecondary
                    )
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 460.dp)
                    .testTag("share_intel_manage_packs_list"),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                contentPadding = PaddingValues(vertical = 2.dp)
            ) {
                items(
                    items = importedPacks,
                    key = { it.packId }
                ) { pack ->
                    val hotspotCount = pack.importedHotspotIds.size
                    val lockoutCount = pack.importedLockoutIds.size + pack.importedSuggestedLockoutIds.size
                    val controlCount = pack.importedRoadControlIds.size
                    val cameraCount = pack.importedCameraIds.size
                    val totalItems = hotspotCount + lockoutCount + controlCount + cameraCount
                    val isRemoving = removingPackId == pack.packId

                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = colors.cardElevated,
                        border = BorderStroke(1.dp, colors.outline),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("share_intel_pack_card_${pack.packId}")
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Person,
                                        contentDescription = null,
                                        tint = colors.accent,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Text(
                                        text = pack.contributorHandle,
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = colors.textPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Text(
                                    text = pack.createdMonth,
                                    style = MaterialTheme.typography.labelMedium,
                                    fontFamily = MonoFontFamily,
                                    color = colors.textSecondary
                                )
                            }

                            if (pack.regionTags.isNotEmpty()) {
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    pack.regionTags.forEach { tag ->
                                        ShareIntelStaticBadge(
                                            label = tag,
                                            containerColor = colors.accentContainer,
                                            contentColor = colors.onAccentContainer
                                        )
                                    }
                                }
                            }

                            Text(
                                text = buildString {
                                    append("${pack.tileIds.size} tile(s) • $totalItems item(s)")
                                    val breakdown = buildList {
                                        if (hotspotCount > 0) add("$hotspotCount hotspot(s)")
                                        if (lockoutCount > 0) add("$lockoutCount lockout(s)")
                                        if (controlCount > 0) add("$controlCount road ctrl")
                                        if (cameraCount > 0) add("$cameraCount camera(s)")
                                    }
                                    if (breakdown.isNotEmpty()) {
                                        append(" (${breakdown.joinToString(" • ")})")
                                    }
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.textSecondary
                            )

                            OutlinedButton(
                                onClick = { pendingRemovePack = pack },
                                enabled = !isRemoving,
                                border = BorderStroke(1.dp, colors.dangerAccent.copy(alpha = 0.7f)),
                                colors = ButtonDefaults.outlinedButtonColors(
                                    contentColor = colors.dangerAccent
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .testTag("share_intel_remove_pack_${pack.packId}")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.DeleteOutline,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = if (isRemoving) "Removing…" else "Remove Imported Pack",
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    pendingRemovePack?.let { target ->
        val totalItems = target.importedHotspotIds.size +
            target.importedLockoutIds.size +
            target.importedSuggestedLockoutIds.size +
            target.importedRoadControlIds.size +
            target.importedCameraIds.size
        AlertDialog(
            onDismissRequest = { pendingRemovePack = null },
            containerColor = colors.card,
            titleContentColor = colors.textPrimary,
            textContentColor = colors.textSecondary,
            title = { Text("Remove Imported Pack?") },
            text = {
                Text(
                    "Remove $totalItems imported item(s) across ${target.tileIds.size} tile(s) contributed by ${target.contributorHandle} (${target.createdMonth})? Your own local records remain intact."
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        val packId = target.packId
                        pendingRemovePack = null
                        onRemovePack(packId)
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.dangerBg,
                        contentColor = colors.onDanger
                    ),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("share_intel_confirm_remove_button")
                ) {
                    Text("Remove")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { pendingRemovePack = null },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("share_intel_cancel_remove_button")
                ) {
                    Text("Cancel")
                }
            }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ShareIntelResponsiveContainer(
    isExpandedWidth: Boolean,
    title: String,
    subtitle: String,
    headerIcon: ImageVector,
    headerTint: Color,
    sheetTestTag: String,
    closeButtonTestTag: String,
    onDismiss: () -> Unit,
    scrollableBody: Boolean = true,
    bottomBar: @Composable () -> Unit,
    content: @Composable (useTwoColumns: Boolean) -> Unit
) {
    val colors = RadarTheme.colors

    val chromeContent: @Composable (Modifier) -> Unit = { containerModifier ->
        Column(
            modifier = containerModifier
                .fillMaxWidth()
                .testTag(sheetTestTag)
        ) {
            // Header row
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = headerTint.copy(alpha = 0.16f),
                    border = BorderStroke(1.dp, headerTint.copy(alpha = 0.45f)),
                    modifier = Modifier.size(40.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = headerIcon,
                            contentDescription = null,
                            tint = headerTint,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = MonoFontFamily,
                        color = colors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.testTag(closeButtonTestTag)
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Close $title",
                        tint = colors.textSecondary
                    )
                }
            }

            HorizontalDivider(color = colors.divider)

            // Body (scrollable when needed, with container-based 2-column switch >= 520dp)
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
            ) {
                val useTwoColumns = isExpandedWidth && maxWidth >= 520.dp
                val bodyModifier = Modifier
                    .fillMaxWidth()
                    .then(if (scrollableBody) Modifier.verticalScroll(rememberScrollState()) else Modifier)
                    .padding(horizontal = 16.dp, vertical = 14.dp)
                Box(modifier = bodyModifier) {
                    content(useTwoColumns)
                }
            }

            HorizontalDivider(color = colors.divider)

            // Pinned bottom CTA bar
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp)
            ) {
                bottomBar()
            }
        }
    }

    if (isExpandedWidth) {
        Dialog(
            onDismissRequest = onDismiss,
            properties = DialogProperties(usePlatformDefaultWidth = false)
        ) {
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = colors.card,
                contentColor = colors.textPrimary,
                border = BorderStroke(colors.cardBorderWidth, colors.outline),
                tonalElevation = 6.dp,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp, vertical = 20.dp)
                    .widthIn(max = 600.dp)
                    .heightIn(max = 680.dp)
            ) {
                chromeContent(Modifier)
            }
        }
    } else {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = onDismiss,
            sheetState = sheetState,
            containerColor = colors.card,
            contentColor = colors.textPrimary
        ) {
            chromeContent(Modifier.navigationBarsPadding())
        }
    }
}

@Composable
private fun ShareIntelSectionHeader(
    title: String,
    trailing: String? = null
) {
    val colors = RadarTheme.colors
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Bold,
            color = colors.headerText
        )
        if (!trailing.isNullOrBlank()) {
            Text(
                text = trailing,
                style = MaterialTheme.typography.labelSmall,
                fontFamily = MonoFontFamily,
                color = colors.textSecondary
            )
        }
    }
}

@Composable
private fun ShareIntelLayerToggleRow(
    icon: ImageVector,
    iconTint: Color,
    title: String,
    subtitle: String,
    count: Int,
    checked: Boolean,
    enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit,
    testTag: String
) {
    val colors = RadarTheme.colors
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = colors.cardElevated,
        border = BorderStroke(
            1.dp,
            if (checked && enabled) iconTint.copy(alpha = 0.45f) else colors.outline
        ),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .clip(RoundedCornerShape(10.dp))
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                onValueChange = onCheckedChange
            )
            .testTag(testTag)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (enabled) iconTint else colors.textMuted,
                modifier = Modifier.size(20.dp)
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = if (enabled) colors.textPrimary else colors.textMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Text(
                text = count.toString(),
                style = MaterialTheme.typography.labelMedium,
                fontFamily = MonoFontFamily,
                fontWeight = FontWeight.Bold,
                color = if (count > 0 && enabled) colors.textPrimary else colors.textMuted
            )
            Switch(
                checked = checked && enabled,
                onCheckedChange = null,
                enabled = enabled,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
                    checkedTrackColor = colors.accent
                )
            )
        }
    }
}

@Composable
private fun ShareIntelSegmentedPair(
    leftLabel: String,
    leftSelected: Boolean,
    leftTestTag: String,
    onSelectLeft: () -> Unit,
    rightLabel: String,
    rightSelected: Boolean,
    rightTestTag: String,
    onSelectRight: () -> Unit
) {
    val colors = RadarTheme.colors
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = colors.canvas,
        border = BorderStroke(1.dp, colors.outline),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(3.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            ShareIntelSegmentButton(
                label = leftLabel,
                selected = leftSelected,
                onClick = onSelectLeft,
                modifier = Modifier
                    .weight(1f)
                    .testTag(leftTestTag)
            )
            ShareIntelSegmentButton(
                label = rightLabel,
                selected = rightSelected,
                onClick = onSelectRight,
                modifier = Modifier
                    .weight(1f)
                    .testTag(rightTestTag)
            )
        }
    }
}

@Composable
private fun ShareIntelSegmentButton(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = RadarTheme.colors
    val bgColor = if (selected) colors.accentContainer else Color.Transparent
    val borderColor = if (selected) colors.accent else Color.Transparent
    val textColor = if (selected) colors.onAccentContainer else colors.textSecondary

    Surface(
        shape = RoundedCornerShape(8.dp),
        color = bgColor,
        border = if (selected) BorderStroke(1.dp, borderColor) else null,
        modifier = modifier
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(8.dp))
            .selectable(
                selected = selected,
                role = Role.RadioButton,
                onClick = onClick
            )
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp)
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                color = textColor,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun ShareIntelRemovableTagChip(
    tag: String,
    onRemove: () -> Unit
) {
    val colors = RadarTheme.colors
    Box(
        modifier = Modifier
            .minimumInteractiveComponentSize()
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onRemove)
            .testTag("share_intel_region_tag_chip_$tag"),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            shape = RoundedCornerShape(10.dp),
            color = colors.accentContainer,
            border = BorderStroke(1.dp, colors.accent.copy(alpha = 0.55f))
        ) {
            Row(
                modifier = Modifier.padding(start = 10.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = tag,
                    style = MaterialTheme.typography.labelMedium,
                    fontFamily = MonoFontFamily,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.onAccentContainer
                )
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = "Remove tag $tag",
                    tint = colors.onAccentContainer,
                    modifier = Modifier.size(14.dp)
                )
            }
        }
    }
}

@Composable
private fun ShareIntelStaticBadge(
    label: String,
    containerColor: Color,
    contentColor: Color
) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = containerColor
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            fontFamily = MonoFontFamily,
            fontWeight = FontWeight.SemiBold,
            color = contentColor,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
        )
    }
}
