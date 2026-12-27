package com.example.phone

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.GpsFixed
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.BuildConfig
import com.example.R
import com.example.auto.CarHardwareSnoopLogger
import com.example.state.AdapterType
import com.example.state.DriverMode
import com.example.ui.theme.RadarTheme

private enum class FirstInstallRadarChoice(
    val title: String,
    val subtitle: String,
    val adapterType: AdapterType,
    val isStandaloneGpsOnly: Boolean = false
) {
    AUTO_DETECT(
        title = "Auto-Detect Hardware",
        subtitle = "Automatically pairs with Uniden R4/R8/R9 or Valentine One Gen2 over BLE",
        adapterType = AdapterType.AUTO
    ),
    UNIDEN(
        title = "Uniden (R4 / R8 / R9)",
        subtitle = "Full Ka/K/MRCD telemetry, directional arrows (R8/R9) & quiet-ride lockouts",
        adapterType = AdapterType.UNIDEN
    ),
    V1_GEN2(
        title = "Valentine One (V1 Gen2)",
        subtitle = "ESP protocol bogey table, directional arrows & All-Bogeys / Logic modes",
        adapterType = AdapterType.V1_GEN2
    ),
    STANDALONE_GPS(
        title = "No Detector (Standalone GPS)",
        subtitle = "Use WzSabre Waze alerts, OpenStreetMap speed cameras, and map HUD without BLE radar",
        adapterType = AdapterType.AUTO,
        isStandaloneGpsOnly = true
    )
}

/**
 * First-install setup wizard modal sheet displayed strictly when
 * `hasCompletedFirstInstallSetup == false` on a genuine fresh install.
 * Never interrupts existing/upgrading installs and never blocks Android Auto `CarAppService`.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FirstInstallSetupWizard(
    viewModel: RadarHudViewModel,
    onOpenApiKeysSettings: () -> Unit,
    onFinished: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val colors = RadarTheme.colors
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val activeDriverMode by viewModel.driverMode.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val apiKeyVaultState by viewModel.apiKeyVaultState.collectAsStateWithLifecycle()
    val permissions by viewModel.permissions.collectAsStateWithLifecycle()

    DisposableEffect(lifecycleOwner, viewModel) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.refreshPermissions()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    var selectedMode by rememberSaveable { mutableStateOf(activeDriverMode) }
    var selectedRadarChoice by rememberSaveable {
        mutableStateOf(
            when (settings.adapterType) {
                AdapterType.UNIDEN -> FirstInstallRadarChoice.UNIDEN
                AdapterType.V1_GEN2 -> FirstInstallRadarChoice.V1_GEN2
                AdapterType.AUTO -> FirstInstallRadarChoice.AUTO_DETECT
            }
        )
    }

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    val masterBackupState by viewModel.masterBackupState.collectAsStateWithLifecycle()
    val wizardRestoreLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            viewModel.restoreMasterBackupFromUri(
                uri = uri,
                restoreApiKeysIfPresent = true,
                markFirstInstallComplete = true
            ) { result ->
                if (result.isSuccess) {
                    onFinished()
                }
            }
        }
    }

    val commitAndFinish: () -> Unit = {
        if (selectedMode != activeDriverMode) {
            viewModel.setDriverMode(selectedMode)
        }
        viewModel.selectAdapterType(selectedRadarChoice.adapterType)
        viewModel.completeFirstInstallSetup()
        onFinished()
    }
    val latestCommitAndFinish by rememberUpdatedState(commitAndFinish)

    var hasWizardPromptedCarDataThisSession by remember { mutableStateOf(false) }
    var pendingFinishAfterCarDataPrompt by remember { mutableStateOf(false) }
    val wizardCarDataLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) {
        viewModel.refreshPermissions()
        if (pendingFinishAfterCarDataPrompt) {
            pendingFinishAfterCarDataPrompt = false
            latestCommitAndFinish()
        }
    }

    ModalBottomSheet(
        onDismissRequest = {
            viewModel.completeFirstInstallSetup()
            onFinished()
        },
        sheetState = sheetState,
        containerColor = colors.card,
        contentColor = colors.textPrimary,
        modifier = modifier.testTag("first_install_setup_wizard_sheet")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 600.dp)
                .align(Alignment.CenterHorizontally)
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 18.dp)
                .padding(bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Header + Skip button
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
                    Surface(
                        shape = CircleShape,
                        color = colors.accentContainer,
                        modifier = Modifier.size(40.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Default.Radar,
                                contentDescription = null,
                                tint = colors.onAccentContainer,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                    }
                    Column {
                        Text(
                            text = "Welcome to RadarHUD",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                            color = colors.textPrimary
                        )
                        Text(
                            text = "Quick 3-step setup • Ready to drive immediately",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.textSecondary
                        )
                    }
                }
                TextButton(
                    onClick = {
                        viewModel.completeFirstInstallSetup()
                        onFinished()
                    },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("first_install_wizard_skip_button")
                ) {
                    Text(
                        text = "Skip",
                        style = MaterialTheme.typography.labelLarge,
                        color = colors.textSecondary
                    )
                }
            }

            HorizontalDivider(thickness = 1.dp, color = colors.divider)

            Surface(
                shape = RoundedCornerShape(12.dp),
                color = colors.cardElevated,
                border = BorderStroke(1.dp, colors.outline),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("first_install_wizard_restore_backup_card")
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = stringResource(R.string.master_backup_wizard_restore_prompt),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textSecondary,
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 8.dp)
                    )
                    OutlinedButton(
                        onClick = {
                            wizardRestoreLauncher.launch(MASTER_BACKUP_OPEN_MIME_TYPES)
                        },
                        enabled = !masterBackupState.isWorking,
                        border = BorderStroke(1.dp, colors.accent),
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("first_install_wizard_restore_backup_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.FileDownload,
                            contentDescription = stringResource(R.string.master_backup_restore_cd),
                            tint = colors.accent,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = if (masterBackupState.isWorking) {
                                stringResource(R.string.master_backup_restoring_button)
                            } else {
                                stringResource(R.string.master_backup_wizard_restore_button)
                            },
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.accent,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            if (masterBackupState.isError && !masterBackupState.statusMessage.isNullOrBlank()) {
                Text(
                    text = masterBackupState.statusMessage.orEmpty(),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.dangerAccent,
                    modifier = Modifier.testTag("first_install_wizard_restore_error_text")
                )
            }

            // Android Auto Car Data (EV / Fuel & Mileage) Permission Card
            val isCarDataGranted = permissions.allCarDataGranted
            Card(
                colors = CardDefaults.cardColors(containerColor = colors.cardElevated),
                border = BorderStroke(
                    width = 1.dp,
                    color = if (isCarDataGranted) {
                        colors.successAccent.copy(alpha = 0.55f)
                    } else {
                        colors.accent.copy(alpha = 0.55f)
                    }
                ),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("wizard_car_data_permission_card")
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = if (isCarDataGranted) {
                                Icons.Default.CheckCircle
                            } else {
                                Icons.Default.DirectionsCar
                            },
                            contentDescription = null,
                            tint = if (isCarDataGranted) colors.successAccent else colors.accent,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = "Android Auto Car Data (EV / Fuel & Mileage)",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.textPrimary,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    if (isCarDataGranted) {
                        Text(
                            text = "Car Data Permission Granted • Live EV battery & efficiency telemetry ready.",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.successAccent
                        )
                    } else {
                        Text(
                            text = "Enables live EV battery state-of-charge, fuel level, and odometer efficiency on Android Auto.",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.textSecondary
                        )
                        OutlinedButton(
                            onClick = {
                                if (!hasWizardPromptedCarDataThisSession) {
                                    hasWizardPromptedCarDataThisSession = true
                                    pendingFinishAfterCarDataPrompt = false
                                    runCatching {
                                        wizardCarDataLauncher.launch(
                                            arrayOf(
                                                CarHardwareSnoopLogger.PERMISSION_CAR_FUEL,
                                                CarHardwareSnoopLogger.PERMISSION_CAR_MILEAGE
                                            )
                                        )
                                    }.onFailure {
                                        openWizardAppDetailsSettings(context)
                                    }
                                } else {
                                    openWizardAppDetailsSettings(context)
                                }
                            },
                            border = BorderStroke(1.dp, colors.accent),
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag("wizard_grant_car_data_button")
                        ) {
                            Text(
                                text = "Grant Car Data Permission",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.accent
                            )
                        }
                    }
                }
            }

            // 1. Driving Mode: Standard vs. Enthusiast
            Text(
                text = "1. Driving Mode",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = colors.accent
            )
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                WizardOptionRow(
                    icon = Icons.Default.DirectionsCar,
                    title = "Standard Mode (Recommended Baseline)",
                    subtitle = "Clean, low-clutter cockpit & Android Auto HUD with quiet defaults, priority threat alerts, and streamlined settings.",
                    selected = selectedMode == DriverMode.STANDARD,
                    onClick = { selectedMode = DriverMode.STANDARD },
                    testTag = "wizard_mode_standard"
                )
                WizardOptionRow(
                    icon = Icons.Default.Speed,
                    title = "Enthusiast Mode",
                    subtitle = "Unlocks Performance 0–60 / 1/4-mile telemetry, multi-bogey frequency readouts, G-meter, and granular corridor tuning.",
                    selected = selectedMode == DriverMode.ENTHUSIAST,
                    onClick = { selectedMode = DriverMode.ENTHUSIAST },
                    testTag = "wizard_mode_enthusiast"
                )
            }

            HorizontalDivider(thickness = 1.dp, color = colors.divider)

            // 2. Maps & AI: Free Zero-Key Mode vs. Optional BYOK
            Text(
                text = "2. Maps & AI (Zero-Key Ready)",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = colors.accent
            )
            Card(
                colors = CardDefaults.cardColors(containerColor = colors.cardElevated),
                border = BorderStroke(1.dp, colors.accent.copy(alpha = 0.55f)),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("wizard_maps_ai_card")
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Layers,
                            contentDescription = null,
                            tint = colors.accent,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = "Free Zero-Key Mode Active by Default",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.textPrimary,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    Text(
                        text = "OpenStreetMap street tiles, OSRM turn-by-turn routing, Photon place search, and Open-Meteo weather work immediately with zero API keys.",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textSecondary
                    )
                    Text(
                        text = "Optional BYOK Upgrade: Add free-tier TomTom (Satellite/Hybrid & Live Traffic) or Google Gemini (AI Co-Pilot & Threat Briefs) keys anytime.",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textSecondary
                    )
                    OutlinedButton(
                        onClick = {
                            commitAndFinish()
                            onOpenApiKeysSettings()
                        },
                        border = BorderStroke(1.dp, colors.accent.copy(alpha = 0.6f)),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("wizard_configure_byok_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Key,
                            contentDescription = null,
                            tint = colors.accent,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = if (apiKeyVaultState.hasEffectiveTomTomKey || apiKeyVaultState.hasEffectiveGeminiKey) {
                                "Manage API Keys (TomTom / Gemini)"
                            } else {
                                "Optional: Configure TomTom / Gemini Keys"
                            },
                            color = colors.accent,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            HorizontalDivider(thickness = 1.dp, color = colors.divider)

            // 3. Radar Hardware
            Text(
                text = "3. Radar Hardware",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = colors.accent
            )
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                FirstInstallRadarChoice.entries.forEach { choice ->
                    WizardOptionRow(
                        icon = if (choice.isStandaloneGpsOnly) Icons.Default.GpsFixed else Icons.Default.Bluetooth,
                        title = choice.title,
                        subtitle = choice.subtitle,
                        selected = selectedRadarChoice == choice,
                        onClick = { selectedRadarChoice = choice },
                        testTag = "wizard_radar_choice_${choice.name.lowercase()}"
                    )
                }
            }

            Surface(
                shape = RoundedCornerShape(12.dp),
                color = colors.cardElevated.copy(alpha = 0.7f),
                border = BorderStroke(1.dp, colors.outline),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("wizard_free_support_note_card")
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = stringResource(R.string.first_install_starter_car_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textSecondary,
                        modifier = Modifier.testTag("wizard_starter_car_note_text")
                    )
                    Text(
                        text = stringResource(R.string.first_install_free_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textSecondary,
                        modifier = Modifier.testTag("wizard_free_note_text")
                    )
                    if (!BuildConfig.IS_PLAY_STORE) {
                        Text(
                            text = stringResource(R.string.first_install_support_note, SUPPORT_EMAIL),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.textSecondary,
                            modifier = Modifier.testTag("wizard_support_note_text")
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(2.dp))

            FilledTonalButton(
                onClick = {
                    if (!permissions.carFuelGranted && !hasWizardPromptedCarDataThisSession) {
                        hasWizardPromptedCarDataThisSession = true
                        pendingFinishAfterCarDataPrompt = true
                        runCatching {
                            wizardCarDataLauncher.launch(
                                arrayOf(
                                    CarHardwareSnoopLogger.PERMISSION_CAR_FUEL,
                                    CarHardwareSnoopLogger.PERMISSION_CAR_MILEAGE
                                )
                            )
                        }.onFailure {
                            pendingFinishAfterCarDataPrompt = false
                            latestCommitAndFinish()
                        }
                    } else {
                        latestCommitAndFinish()
                    }
                },
                colors = settingsThemePrimaryButtonColors(),
                shape = RoundedCornerShape(14.dp),
                contentPadding = PaddingValues(horizontal = 18.dp, vertical = 14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 52.dp)
                    .testTag("wizard_start_driving_button")
            ) {
                Icon(
                    imageVector = Icons.Default.AutoAwesome,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "Start Driving",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}

@Composable
private fun WizardOptionRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    selected: Boolean,
    onClick: () -> Unit,
    testTag: String
) {
    val colors = RadarTheme.colors
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = if (selected) colors.accentContainer.copy(alpha = 0.35f) else colors.cardElevated,
        border = BorderStroke(
            width = if (selected) 1.5.dp else 1.dp,
            color = if (selected) colors.accent else colors.outline
        ),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .testTag(testTag)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (selected) colors.accent else colors.textSecondary,
                modifier = Modifier.size(22.dp)
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold,
                    color = colors.textPrimary
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textSecondary
                )
            }
            if (selected) {
                Icon(
                    imageVector = Icons.Default.CheckCircle,
                    contentDescription = "Selected",
                    tint = colors.accent,
                    modifier = Modifier.size(20.dp)
                )
            }
        }
    }
}

private fun openWizardAppDetailsSettings(context: Context) {
    runCatching {
        val intent = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", context.packageName, null)
        ).apply {
            if (context !is Activity) {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
        context.startActivity(intent)
    }
}
