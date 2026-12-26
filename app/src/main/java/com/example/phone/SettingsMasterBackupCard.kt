package com.example.phone

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material.icons.filled.Key
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.service.MasterBackupSummary
import com.example.ui.theme.RadarTheme

internal val MASTER_BACKUP_OPEN_MIME_TYPES: Array<String> = arrayOf(
    "application/zip",
    "application/x-zip-compressed",
    "application/octet-stream"
)

/**
 * Full-fidelity Master App Backup & Restore card embedded in Settings -> Trips & Storage.
 * Uses zero-permission Android Storage Access Framework (`CreateDocument` / `OpenDocument`)
 * and enforces the `> 5 mph` passenger motion lock (`isMotionLocked`).
 */
@Composable
internal fun SettingsMasterBackupCard(
    viewModel: RadarHudViewModel,
    isMotionLocked: Boolean = false,
    onRequirePassengerConfirm: () -> Unit = {},
    onLaunchExportOverride: ((suggestedFileName: String) -> Unit)? = null,
    onLaunchRestoreOverride: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val colors = RadarTheme.colors
    val backupState by viewModel.masterBackupState.collectAsStateWithLifecycle()
    var showConfirmRestoreDialog by rememberSaveable { mutableStateOf(false) }

    val exportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/zip")
    ) { uri: Uri? ->
        if (uri != null) {
            viewModel.exportMasterBackupToUri(
                uri = uri,
                includeApiKeys = backupState.includeApiKeys
            )
        }
    }

    val restoreLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            viewModel.restoreMasterBackupFromUri(
                uri = uri,
                restoreApiKeysIfPresent = backupState.includeApiKeys
            )
        }
    }

    fun guardPassengerAction(action: () -> Unit) {
        if (isMotionLocked) {
            onRequirePassengerConfirm()
        } else {
            action()
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .testTag("settings_master_backup_card"),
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
                    imageVector = Icons.Default.Archive,
                    contentDescription = stringResource(R.string.master_backup_title),
                    tint = colors.accent,
                    modifier = Modifier.size(20.dp)
                )
                Text(
                    text = stringResource(R.string.master_backup_title),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.textPrimary
                )
            }
            SolidStatusBadge(
                text = stringResource(R.string.master_backup_badge),
                containerColor = colors.accentContainer,
                contentColor = colors.onAccentContainer,
                modifier = Modifier.testTag("master_backup_full_zip_badge")
            )
        }

        Text(
            text = stringResource(R.string.master_backup_subtitle),
            style = MaterialTheme.typography.bodySmall,
            color = colors.textSecondary
        )

        ToggleSettingRow(
            icon = Icons.Default.Key,
            title = stringResource(R.string.master_backup_include_api_keys_title),
            subtitle = stringResource(R.string.master_backup_include_api_keys_subtitle),
            checked = backupState.includeApiKeys,
            onCheckedChange = { include ->
                guardPassengerAction {
                    viewModel.setMasterBackupIncludeApiKeys(include)
                }
            },
            testTag = "master_backup_include_api_keys_toggle"
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            val isExporting = backupState.isWorking &&
                backupState.activeOperation == MasterBackupOperation.EXPORT
            val isRestoring = backupState.isWorking &&
                backupState.activeOperation == MasterBackupOperation.RESTORE

            Button(
                onClick = {
                    guardPassengerAction {
                        val suggested = viewModel.defaultMasterBackupFileName()
                        if (onLaunchExportOverride != null) {
                            onLaunchExportOverride(suggested)
                        } else {
                            exportLauncher.launch(suggested)
                        }
                    }
                },
                enabled = !backupState.isWorking,
                shape = RoundedCornerShape(12.dp),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.accent,
                    contentColor = contrastSafeOnAccent(colors.accent)
                ),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .testTag("master_backup_export_button")
            ) {
                Icon(
                    imageVector = Icons.Default.FileUpload,
                    contentDescription = stringResource(R.string.master_backup_export_cd),
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = if (isExporting) {
                        stringResource(R.string.master_backup_exporting_button)
                    } else {
                        stringResource(R.string.master_backup_export_button)
                    },
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )
            }

            OutlinedButton(
                onClick = {
                    guardPassengerAction {
                        showConfirmRestoreDialog = true
                    }
                },
                enabled = !backupState.isWorking,
                border = BorderStroke(1.dp, colors.outline),
                shape = RoundedCornerShape(12.dp),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .testTag("master_backup_restore_button")
            ) {
                Icon(
                    imageVector = Icons.Default.FileDownload,
                    contentDescription = stringResource(R.string.master_backup_restore_cd),
                    tint = colors.textPrimary,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = if (isRestoring) {
                        stringResource(R.string.master_backup_restoring_button)
                    } else {
                        stringResource(R.string.master_backup_restore_button)
                    },
                    style = MaterialTheme.typography.labelLarge,
                    color = colors.textPrimary,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        if (backupState.isWorking) {
            LinearProgressIndicator(
                color = colors.accent,
                trackColor = colors.cardElevated,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("master_backup_progress_indicator")
            )
        }

        val statusMessage = backupState.statusMessage
        if (!statusMessage.isNullOrBlank()) {
            MasterBackupStatusBanner(
                message = statusMessage,
                isError = backupState.isError,
                summary = backupState.lastSummary
            )
        }
    }

    if (showConfirmRestoreDialog) {
        AlertDialog(
            onDismissRequest = { showConfirmRestoreDialog = false },
            containerColor = colors.card,
            titleContentColor = colors.textPrimary,
            textContentColor = colors.textSecondary,
            modifier = Modifier.testTag("master_backup_confirm_restore_dialog"),
            title = {
                Text(
                    text = stringResource(R.string.master_backup_confirm_dialog_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = stringResource(R.string.master_backup_confirm_dialog_body),
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Text(
                        text = if (backupState.includeApiKeys) {
                            stringResource(R.string.master_backup_confirm_dialog_keys_on_note)
                        } else {
                            stringResource(R.string.master_backup_confirm_dialog_keys_off_note)
                        },
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium,
                        color = colors.accent
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        showConfirmRestoreDialog = false
                        if (onLaunchRestoreOverride != null) {
                            onLaunchRestoreOverride()
                        } else {
                            restoreLauncher.launch(MASTER_BACKUP_OPEN_MIME_TYPES)
                        }
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.accent,
                        contentColor = contrastSafeOnAccent(colors.accent)
                    ),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("master_backup_confirm_restore_button")
                ) {
                    Text(text = stringResource(R.string.master_backup_confirm_choose_zip))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showConfirmRestoreDialog = false },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("master_backup_cancel_restore_button")
                ) {
                    Text(
                        text = stringResource(R.string.master_backup_confirm_cancel),
                        color = colors.textSecondary
                    )
                }
            }
        )
    }
}

@Composable
private fun MasterBackupStatusBanner(
    message: String,
    isError: Boolean,
    summary: MasterBackupSummary?
) {
    val colors = RadarTheme.colors
    val borderColor = if (isError) colors.dangerAccent else colors.accent
    val bgColor = if (isError) {
        colors.dangerBg.copy(alpha = 0.28f)
    } else {
        colors.cardElevated
    }

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = bgColor,
        border = BorderStroke(1.dp, borderColor.copy(alpha = 0.55f)),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("master_backup_status_banner")
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = if (isError) Icons.Default.ErrorOutline else Icons.Default.CheckCircle,
                    contentDescription = if (isError) "Backup error" else "Backup succeeded",
                    tint = if (isError) colors.dangerAccent else colors.successAccent,
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Medium,
                    color = colors.textPrimary,
                    modifier = Modifier.weight(1f)
                )
            }

            if (!isError && summary != null) {
                val detailLine = buildString {
                    append("${summary.vehiclesCount} vehicles • ")
                    append("${summary.customThemesCount} themes • ")
                    append("${summary.savedTripsCount} trips • ")
                    append("${summary.favoritesCount} favorites • ")
                    append("${summary.learnedRoadControlsCount + summary.osmRoadControlNodesCount} road controls • ")
                    append("${summary.performanceRunsCount} runs • ")
                    append("${summary.breadcrumbsCount} crumbs")
                }
                Text(
                    text = detailLine,
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.textSecondary
                )
                if (summary.crossPackageRestore) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        SolidStatusBadge(
                            text = stringResource(R.string.master_backup_cross_package_badge),
                            containerColor = colors.accentContainer,
                            contentColor = colors.onAccentContainer,
                            modifier = Modifier.testTag("master_backup_cross_package_badge")
                        )
                        Text(
                            text = "${summary.manifest.sourceApplicationId} → ${summary.targetApplicationId}",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}
