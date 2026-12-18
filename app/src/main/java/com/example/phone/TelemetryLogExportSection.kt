package com.example.phone

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContract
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
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.service.TelemetryExportFormat
import com.example.service.TelemetryExportScope
import com.example.service.TelemetryLogExporter
import com.example.service.TelemetryLogStorageStats
import com.example.state.TelemetryGaugeState
import com.example.ui.theme.MonoFontFamily
import com.example.ui.theme.RadarTheme
import java.util.Locale

private data class SafCreateRequest(
    val fileName: String,
    val mimeType: String
)

/**
 * Dynamic-MIME Storage Access Framework (`ACTION_CREATE_DOCUMENT`) contract so a single launcher
 * cleanly supports both CSV (`text/csv`) and JSON (`application/json`) without storage permissions.
 */
private class CreateTelemetryDocumentContract : ActivityResultContract<SafCreateRequest, Uri?>() {
    override fun createIntent(context: Context, input: SafCreateRequest): Intent {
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

/**
 * Default scope for 1-tap CSV/JSON telemetry exports so recent drives appear at the top
 * newest-first while keeping `All`, `Trip 1`, `Trip 2`, and `Live` chips selectable.
 */
val DEFAULT_TELEMETRY_EXPORT_SCOPE: TelemetryExportScope = TelemetryExportScope.LAST_24H

/**
 * Pure-JVM scope helper caption clarifying newest-first row ordering and active export window
 * cleanly without clipping on narrow (`< 600dp`) screens.
 */
fun formatTelemetryExportScopeCaption(scope: TelemetryExportScope): String = when (scope) {
    TelemetryExportScope.LAST_24H -> "Last 24h • Newest-first rows (recent drives on top)"
    TelemetryExportScope.ALL -> "All retained logs • Newest-first rows"
    TelemetryExportScope.LIVE -> "Current live session • Newest-first rows"
    TelemetryExportScope.TRIP_1 -> "Trip 1 log window • Newest-first rows"
    TelemetryExportScope.TRIP_2 -> "Trip 2 log window • Newest-first rows"
}

/**
 * Reusable phone-only Telemetry Log Storage (25 MB FIFO) & Play-Compliant Export panel
 * rendered in both Phone Telemetry Settings and the Diagnostics screen.
 */
@Composable
internal fun TelemetryLogExportPanel(
    viewModel: RadarHudViewModel,
    testTagPrefix: String,
    wrapInCard: Boolean = false
) {
    val context = LocalContext.current
    val storageStats by viewModel.telemetryLogStorageStats.collectAsStateWithLifecycle()
    val gaugeState by viewModel.telemetryGaugeState.collectAsStateWithLifecycle()

    LaunchedEffect(Unit) {
        viewModel.refreshTelemetryLogStorageStats()
    }

    var selectedScope by rememberSaveable { mutableStateOf(DEFAULT_TELEMETRY_EXPORT_SCOPE) }
    var selectedFormat by rememberSaveable { mutableStateOf(TelemetryExportFormat.CSV) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var isErrorStatus by remember { mutableStateOf(false) }
    var isBusy by remember { mutableStateOf(false) }

    val safLauncher = rememberLauncherForActivityResult(
        contract = CreateTelemetryDocumentContract()
    ) { uri ->
        if (uri == null) {
            isBusy = false
            return@rememberLauncherForActivityResult
        }
        isBusy = true
        isErrorStatus = false
        statusMessage = "Saving ${selectedFormat.label} (${selectedScope.label})..."
        viewModel.saveTelemetryLogToSafUri(
            uri = uri,
            scope = selectedScope,
            format = selectedFormat
        ) { result ->
            isBusy = false
            result.fold(
                onSuccess = { msg ->
                    isErrorStatus = false
                    statusMessage = msg
                },
                onFailure = { err ->
                    isErrorStatus = true
                    statusMessage = "Save failed: ${err.localizedMessage ?: "unknown error"}"
                }
            )
        }
    }

    val panelContent: @Composable () -> Unit = {
        TelemetryLogExportContent(
            storageStats = storageStats,
            gaugeState = gaugeState,
            selectedScope = selectedScope,
            selectedFormat = selectedFormat,
            statusMessage = statusMessage,
            isErrorStatus = isErrorStatus,
            isBusy = isBusy,
            testTagPrefix = testTagPrefix,
            onSelectScope = { selectedScope = it },
            onSelectFormat = { selectedFormat = it },
            onShareClick = {
                isBusy = true
                isErrorStatus = false
                statusMessage = "Preparing ${selectedFormat.label} share (${selectedScope.label})..."
                viewModel.shareTelemetryLog(
                    activityContext = context,
                    scope = selectedScope,
                    format = selectedFormat
                ) { result ->
                    isBusy = false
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
            onSaveClick = {
                val suggestedName = TelemetryLogExporter.buildTimestampedFilename(
                    scope = selectedScope,
                    format = selectedFormat
                )
                safLauncher.launch(
                    SafCreateRequest(
                        fileName = suggestedName,
                        mimeType = selectedFormat.mimeType
                    )
                )
            }
        )
    }

    if (wrapInCard) {
        val colors = RadarTheme.colors
        Card(
            colors = CardDefaults.cardColors(containerColor = colors.card),
            border = BorderStroke(1.dp, colors.accent.copy(alpha = 0.45f)),
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("${testTagPrefix}_card")
        ) {
            Column(modifier = Modifier.padding(14.dp)) {
                panelContent()
            }
        }
    } else {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("${testTagPrefix}_section")
        ) {
            panelContent()
        }
    }
}

@Composable
private fun TelemetryLogExportContent(
    storageStats: TelemetryLogStorageStats,
    gaugeState: TelemetryGaugeState,
    selectedScope: TelemetryExportScope,
    selectedFormat: TelemetryExportFormat,
    statusMessage: String?,
    isErrorStatus: Boolean,
    isBusy: Boolean,
    testTagPrefix: String,
    onSelectScope: (TelemetryExportScope) -> Unit,
    onSelectFormat: (TelemetryExportFormat) -> Unit,
    onShareClick: () -> Unit,
    onSaveClick: () -> Unit
) {
    val colors = RadarTheme.colors
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        // Title + 25 MB FIFO badge
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 8.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Storage,
                    contentDescription = null,
                    tint = colors.accent,
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    text = stringResource(R.string.telemetry_log_export_title),
                    style = MaterialTheme.typography.titleSmall,
                    color = colors.textPrimary
                )
            }
            SolidStatusBadge(
                text = stringResource(R.string.telemetry_log_fifo_badge),
                containerColor = colors.accentContainer,
                contentColor = colors.onAccentContainer,
                modifier = Modifier.testTag("${testTagPrefix}_fifo_badge")
            )
        }

        Text(
            text = stringResource(R.string.telemetry_log_export_subtitle),
            style = MaterialTheme.typography.bodySmall,
            color = colors.textSecondary
        )

        // 25 MB FIFO Storage Readout & Progress Bar
        Surface(
            color = colors.cardElevated,
            shape = RoundedCornerShape(12.dp),
            border = BorderStroke(1.dp, colors.outline),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("${testTagPrefix}_storage_box")
        ) {
            Column(
                modifier = Modifier.padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = storageStats.formatCompactSummary(),
                        style = MaterialTheme.typography.labelMedium,
                        fontFamily = MonoFontFamily,
                        color = colors.textPrimary,
                        modifier = Modifier.testTag("${testTagPrefix}_storage_usage")
                    )
                    val segLabel = if (storageStats.prunedSegmentCount > 0) {
                        "${storageStats.segmentCount} seg • ${storageStats.prunedSegmentCount} pruned"
                    } else {
                        "${storageStats.segmentCount} seg"
                    }
                    Text(
                        text = segLabel,
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = MonoFontFamily,
                        color = colors.textSecondary
                    )
                }
                LinearProgressIndicator(
                    progress = { storageStats.usageFraction },
                    color = if (storageStats.usageFraction >= 0.85f) colors.warningAccent else colors.accent,
                    trackColor = colors.outline.copy(alpha = 0.35f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                        .clip(RoundedCornerShape(3.dp))
                )
                // Preserved exact Trip 1 & Trip 2 4-way peak metadata summary
                val t1 = gaugeState.trip1Bucket
                val t2 = gaugeState.trip2Bucket
                Text(
                    text = String.format(
                        Locale.US,
                        "Trip 1 Peaks: Acc %.2fg • Brk %.2fg • L %.2fg • R %.2fg",
                        t1.peakAccelG,
                        t1.peakBrakeG,
                        t1.peakLeftG,
                        t1.peakRightG
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = MonoFontFamily,
                    color = colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.testTag("${testTagPrefix}_trip1_peaks")
                )
                Text(
                    text = String.format(
                        Locale.US,
                        "Trip 2 Peaks: Acc %.2fg • Brk %.2fg • L %.2fg • R %.2fg",
                        t2.peakAccelG,
                        t2.peakBrakeG,
                        t2.peakLeftG,
                        t2.peakRightG
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = MonoFontFamily,
                    color = colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.testTag("${testTagPrefix}_trip2_peaks")
                )
            }
        }

        // Trip Slot Scope Picker: All / Last 24h / Live / Trip 1 / Trip 2
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = stringResource(R.string.telemetry_log_scope_label),
                style = MaterialTheme.typography.labelMedium,
                color = colors.accent
            )
            FlowWrapRow(
                horizontalSpacing = 6.dp,
                verticalSpacing = 6.dp
            ) {
                TelemetryExportScope.entries.forEach { scope ->
                    FilterChip(
                        selected = selectedScope == scope,
                        onClick = { onSelectScope(scope) },
                        label = {
                            Text(
                                text = scope.label,
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 1,
                                softWrap = false
                            )
                        },
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("${testTagPrefix}_scope_${scope.fileSlug}")
                    )
                }
            }
            Text(
                text = formatTelemetryExportScopeCaption(selectedScope),
                style = MaterialTheme.typography.labelSmall,
                color = colors.textSecondary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.testTag("${testTagPrefix}_scope_hint")
            )
        }

        // Format Picker: CSV / JSON
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = stringResource(R.string.telemetry_log_format_label),
                style = MaterialTheme.typography.labelMedium,
                color = colors.accent
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                TelemetryExportFormat.entries.forEach { fmt ->
                    val selected = selectedFormat == fmt
                    val tag = "${testTagPrefix}_format_${fmt.extension}"
                    if (selected) {
                        Button(
                            onClick = { onSelectFormat(fmt) },
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag(tag),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = colors.accent,
                                contentColor = if (colors.isDark) colors.canvas else colors.onDanger
                            )
                        ) {
                            Text(
                                text = fmt.label,
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    } else {
                        OutlinedButton(
                            onClick = { onSelectFormat(fmt) },
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag(tag),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                            border = BorderStroke(1.dp, colors.outline)
                        ) {
                            Text(
                                text = fmt.label,
                                style = MaterialTheme.typography.labelMedium,
                                color = colors.textPrimary,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                }
            }
        }

        // Dual Action Row: Share (FileProvider Share Sheet) + Save (SAF ACTION_CREATE_DOCUMENT)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                onClick = onShareClick,
                enabled = !isBusy,
                shape = RoundedCornerShape(12.dp),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.accent,
                    contentColor = if (colors.isDark) colors.canvas else colors.onDanger
                ),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .testTag("${testTagPrefix}_share_button")
            ) {
                Icon(
                    imageVector = Icons.Default.Share,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "${stringResource(R.string.telemetry_log_share_button)} ${selectedFormat.label}",
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )
            }

            OutlinedButton(
                onClick = onSaveClick,
                enabled = !isBusy,
                shape = RoundedCornerShape(12.dp),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                border = BorderStroke(1.dp, colors.accent),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .testTag("${testTagPrefix}_save_button")
            ) {
                Icon(
                    imageVector = Icons.Default.Download,
                    contentDescription = null,
                    tint = colors.accent,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "${stringResource(R.string.telemetry_log_save_button)} ${selectedFormat.label}",
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.textPrimary,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        if (!statusMessage.isNullOrBlank()) {
            Text(
                text = statusMessage,
                style = MaterialTheme.typography.labelSmall,
                fontFamily = MonoFontFamily,
                color = if (isErrorStatus) colors.dangerAccent else colors.successAccent,
                modifier = Modifier.testTag("${testTagPrefix}_status")
            )
        }
    }
}
