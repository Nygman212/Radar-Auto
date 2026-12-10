package com.example.phone

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.HelpOutline
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.service.ApiKeySource
import com.example.service.ApiKeyVault
import com.example.service.ApiKeyVerificationState
import com.example.service.ApiKeyVerificationStatus
import com.example.service.CustomApiKeyEntry
import com.example.ui.theme.MonoFontFamily
import com.example.ui.theme.RadarTheme
import kotlinx.coroutines.launch

private const val GEMINI_PORTAL_URL = "https://aistudio.google.com/apikey"
private const val TOMTOM_PORTAL_URL = "https://developer.tomtom.com"

internal data class ApiKeyStatusPillModel(
    val label: String,
    val containerColor: Color,
    val contentColor: Color
)

@Composable
internal fun resolveApiKeyStatusPill(
    source: ApiKeySource,
    verification: ApiKeyVerificationStatus
): ApiKeyStatusPillModel {
    val colors = RadarTheme.colors
    return when {
        verification.state == ApiKeyVerificationState.VERIFYING -> ApiKeyStatusPillModel(
            label = "Testing…",
            containerColor = colors.accentContainer,
            contentColor = colors.onAccentContainer
        )
        verification.state == ApiKeyVerificationState.INVALID -> ApiKeyStatusPillModel(
            label = "Invalid Key",
            containerColor = colors.dangerBg,
            contentColor = colors.onDanger
        )
        verification.state == ApiKeyVerificationState.VALID && source != ApiKeySource.NONE -> ApiKeyStatusPillModel(
            label = "Verified",
            containerColor = colors.successBg,
            contentColor = colors.onSuccess
        )
        source == ApiKeySource.IN_APP_VAULT -> ApiKeyStatusPillModel(
            label = "Saved",
            containerColor = colors.successBg,
            contentColor = colors.onSuccess
        )
        source == ApiKeySource.BUILD_CONFIG -> ApiKeyStatusPillModel(
            label = "Using Build Key",
            containerColor = colors.accentContainer,
            contentColor = colors.onAccentContainer
        )
        else -> ApiKeyStatusPillModel(
            label = "Not Configured — Using Free Default",
            containerColor = colors.cardElevated,
            contentColor = colors.textSecondary
        )
    }
}

@Composable
internal fun SettingsApiKeysSection(
    viewModel: RadarHudViewModel,
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
    isMotionLocked: Boolean,
    onRequirePassengerConfirm: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = RadarTheme.colors
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val vaultState by viewModel.apiKeyVaultState.collectAsStateWithLifecycle()

    val activeKeyCount = remember(vaultState) {
        (if (vaultState.hasEffectiveGeminiKey) 1 else 0) +
            (if (vaultState.hasEffectiveTomTomKey) 1 else 0) +
            vaultState.customKeys.size
    }

    var geminiInput by remember { mutableStateOf("") }
    var geminiFeedback by remember { mutableStateOf<String?>(null) }
    var geminiFeedbackIsError by remember { mutableStateOf(false) }

    var tomTomInput by remember { mutableStateOf("") }
    var tomTomFeedback by remember { mutableStateOf<String?>(null) }
    var tomTomFeedbackIsError by remember { mutableStateOf(false) }

    var showAddCustomForm by rememberSaveable { mutableStateOf(false) }
    var customNameInput by remember { mutableStateOf("") }
    var customKeyInput by remember { mutableStateOf("") }
    var customFormError by remember { mutableStateOf<String?>(null) }

    var replacingCustomId by remember { mutableStateOf<String?>(null) }
    var replaceCustomKeyInput by remember { mutableStateOf("") }
    var replaceCustomError by remember { mutableStateOf<String?>(null) }

    val guardMotionLock: (() -> Unit) -> Unit = { action ->
        if (isMotionLocked) {
            onRequirePassengerConfirm()
        } else {
            action()
        }
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = colors.card),
        border = BorderStroke(
            colors.cardBorderWidth,
            if (expanded) colors.accent.copy(alpha = 0.55f) else colors.outline
        ),
        shape = RoundedCornerShape(18.dp),
        modifier = modifier
            .fillMaxWidth()
            .animateContentSize()
            .testTag("settings_api_keys_card")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Single clean collapsible header row
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .clickable(role = Role.Button, onClick = onToggleExpanded)
                    .testTag("settings_api_keys_header"),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Key,
                        contentDescription = null,
                        tint = colors.accent,
                        modifier = Modifier.size(20.dp)
                    )
                    Text(
                        text = "API Keys & Integrations",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.headerText,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = if (activeKeyCount > 0) colors.successBg else colors.cardElevated,
                        border = BorderStroke(
                            1.dp,
                            if (activeKeyCount > 0) colors.successAccent.copy(alpha = 0.4f) else colors.outline
                        ),
                        modifier = Modifier.testTag("settings_api_keys_count_pill")
                    ) {
                        Text(
                            text = "$activeKeyCount Active",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = if (activeKeyCount > 0) colors.onSuccess else colors.textSecondary,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                    Icon(
                        imageVector = if (expanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                        contentDescription = if (expanded) "Collapse API Keys & Integrations" else "Expand API Keys & Integrations",
                        tint = colors.textSecondary,
                        modifier = Modifier.size(22.dp)
                    )
                }
            }

            if (expanded) {
                if (isMotionLocked) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = colors.warningBg.copy(alpha = 0.25f),
                        border = BorderStroke(1.dp, colors.warningAccent.copy(alpha = 0.5f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("settings_api_keys_motion_lock_banner")
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                modifier = Modifier.weight(1f),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Lock,
                                    contentDescription = null,
                                    tint = colors.warningAccent,
                                    modifier = Modifier.size(16.dp)
                                )
                                Text(
                                    text = "Key editing locked above 5 MPH",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.textPrimary
                                )
                            }
                            TextButton(
                                onClick = onRequirePassengerConfirm,
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("settings_api_keys_passenger_unlock_button")
                            ) {
                                Text(
                                    text = "Passenger Unlock",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.warningAccent
                                )
                            }
                        }
                    }
                }

                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = colors.cardElevated,
                    border = BorderStroke(1.dp, colors.outline),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("settings_api_keys_byok_summary_banner")
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = "Free Zero-Key Mode vs. Optional BYOK Upgrade",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.accent
                        )
                        Text(
                            text = "RadarHUD works out of the box with zero API keys using OpenStreetMap tiles, OSRM routing, Photon search, and Open-Meteo weather. Optionally add your own free-tier TomTom key (Satellite/Hybrid & Live Traffic) or Google Gemini key (AI Co-Pilot & Threat Briefs) below.",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.textSecondary
                        )
                    }
                }

                // Built-in Block 1: Google Gemini
                BuiltInApiKeyBlock(
                    serviceName = "Google Gemini",
                    serviceSubtitle = "AI Co-Pilot & Threat Brief",
                    source = vaultState.geminiSource,
                    maskedKey = vaultState.geminiMasked,
                    hasInAppKey = vaultState.hasInAppGeminiKey,
                    hasBuildConfigKey = vaultState.hasBuildConfigGeminiKey,
                    verification = vaultState.geminiVerification,
                    keyInput = geminiInput,
                    onKeyInputChange = {
                        geminiInput = it
                        geminiFeedback = null
                    },
                    feedbackMessage = geminiFeedback,
                    feedbackIsError = geminiFeedbackIsError,
                    guideSteps = "1. Open https://aistudio.google.com/apikey and sign in with your Google account.\n" +
                        "2. Tap \"Create API key\" (Gemini Flash & Flash-Lite include a free tier for Co-Pilot & Threat Briefs).\n" +
                        "3. Paste your key above and tap Test & Save. Stored encrypted on-device via Android Keystore.",
                    portalLabel = "Get Free Key at aistudio.google.com/apikey",
                    onOpenPortal = { launchBrowserUrl(context, GEMINI_PORTAL_URL) },
                    testTagPrefix = "gemini_api_key",
                    onTestAndSave = {
                        guardMotionLock {
                            val candidate = geminiInput.trim()
                            if (candidate.isNotEmpty()) {
                                geminiFeedback = null
                                scope.launch {
                                    val result = viewModel.validateAndSaveGeminiApiKey(candidate)
                                    when (result.state) {
                                        ApiKeyVerificationState.VALID -> {
                                            geminiInput = ""
                                            geminiFeedback = result.message
                                            geminiFeedbackIsError = false
                                        }
                                        ApiKeyVerificationState.NETWORK_ERROR -> {
                                            geminiInput = ""
                                            geminiFeedback = result.message
                                            geminiFeedbackIsError = false
                                        }
                                        else -> {
                                            geminiFeedback = result.message
                                            geminiFeedbackIsError = true
                                        }
                                    }
                                }
                            }
                        }
                    },
                    onTestActive = {
                        guardMotionLock {
                            geminiFeedback = null
                            scope.launch {
                                val result = viewModel.validateActiveGeminiApiKey()
                                geminiFeedback = result.message
                                geminiFeedbackIsError = result.state == ApiKeyVerificationState.INVALID
                            }
                        }
                    },
                    onClearKey = {
                        guardMotionLock {
                            viewModel.clearGeminiApiKey()
                            geminiInput = ""
                            geminiFeedbackIsError = false
                            geminiFeedback = if (vaultState.hasBuildConfigGeminiKey) {
                                "Cleared in-app key. Reverted to build key."
                            } else {
                                "Cleared in-app Gemini key."
                            }
                        }
                    }
                )

                HorizontalDivider(color = colors.divider)

                // Built-in Block 2: TomTom
                BuiltInApiKeyBlock(
                    serviceName = "TomTom",
                    serviceSubtitle = "Maps, Live Traffic & Routing",
                    source = vaultState.tomTomSource,
                    maskedKey = vaultState.tomTomMasked,
                    hasInAppKey = vaultState.hasInAppTomTomKey,
                    hasBuildConfigKey = vaultState.hasBuildConfigTomTomKey,
                    verification = vaultState.tomTomVerification,
                    keyInput = tomTomInput,
                    onKeyInputChange = {
                        tomTomInput = it
                        tomTomFeedback = null
                    },
                    feedbackMessage = tomTomFeedback,
                    feedbackIsError = tomTomFeedbackIsError,
                    guideSteps = "1. Create a free developer account at https://developer.tomtom.com (no credit card required for free tier).\n" +
                        "2. Copy your API key from the TomTom Developer Dashboard (unlocks Vector Maps, Satellite/Hybrid & Live Traffic).\n" +
                        "3. Paste your key above and tap Test & Save. Already-cached 21-day map tiles remain intact.",
                    portalLabel = "Get Free Key at developer.tomtom.com",
                    onOpenPortal = { launchBrowserUrl(context, TOMTOM_PORTAL_URL) },
                    testTagPrefix = "tomtom_api_key",
                    onTestAndSave = {
                        guardMotionLock {
                            val candidate = tomTomInput.trim()
                            if (candidate.isNotEmpty()) {
                                tomTomFeedback = null
                                scope.launch {
                                    val result = viewModel.validateAndSaveTomTomApiKey(candidate)
                                    when (result.state) {
                                        ApiKeyVerificationState.VALID -> {
                                            tomTomInput = ""
                                            tomTomFeedback = result.message
                                            tomTomFeedbackIsError = false
                                        }
                                        ApiKeyVerificationState.NETWORK_ERROR -> {
                                            tomTomInput = ""
                                            tomTomFeedback = result.message
                                            tomTomFeedbackIsError = false
                                        }
                                        else -> {
                                            tomTomFeedback = result.message
                                            tomTomFeedbackIsError = true
                                        }
                                    }
                                }
                            }
                        }
                    },
                    onTestActive = {
                        guardMotionLock {
                            tomTomFeedback = null
                            scope.launch {
                                val result = viewModel.validateActiveTomTomApiKey()
                                tomTomFeedback = result.message
                                tomTomFeedbackIsError = result.state == ApiKeyVerificationState.INVALID
                            }
                        }
                    },
                    onClearKey = {
                        guardMotionLock {
                            viewModel.clearTomTomApiKey()
                            tomTomInput = ""
                            tomTomFeedbackIsError = false
                            tomTomFeedback = if (vaultState.hasBuildConfigTomTomKey) {
                                "Cleared in-app key. Reverted to build key."
                            } else {
                                "Cleared in-app TomTom key."
                            }
                        }
                    }
                )

                // Optional Custom Keys Section (only rendered when added or when inline add form is open)
                if (vaultState.customKeys.isNotEmpty()) {
                    HorizontalDivider(color = colors.divider)
                    Text(
                        text = "Custom API Keys (${vaultState.customKeys.size}/${ApiKeyVault.MAX_CUSTOM_KEYS})",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.textSecondary
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        vaultState.customKeys.forEach { entry ->
                            CustomApiKeyRow(
                                entry = entry,
                                isReplacing = replacingCustomId == entry.id,
                                replaceInput = replaceCustomKeyInput,
                                replaceError = replaceCustomError,
                                onReplaceInputChange = {
                                    replaceCustomKeyInput = it
                                    replaceCustomError = null
                                },
                                onStartReplace = {
                                    guardMotionLock {
                                        replacingCustomId = entry.id
                                        replaceCustomKeyInput = ""
                                        replaceCustomError = null
                                    }
                                },
                                onCancelReplace = {
                                    replacingCustomId = null
                                    replaceCustomKeyInput = ""
                                    replaceCustomError = null
                                },
                                onConfirmReplace = {
                                    guardMotionLock {
                                        val res = viewModel.updateCustomApiKey(
                                            id = entry.id,
                                            name = entry.name,
                                            key = replaceCustomKeyInput
                                        )
                                        res.fold(
                                            onSuccess = {
                                                replacingCustomId = null
                                                replaceCustomKeyInput = ""
                                                replaceCustomError = null
                                            },
                                            onFailure = { err ->
                                                replaceCustomError = err.message ?: "Enter a valid API key."
                                            }
                                        )
                                    }
                                },
                                onRemove = {
                                    guardMotionLock {
                                        if (replacingCustomId == entry.id) {
                                            replacingCustomId = null
                                            replaceCustomKeyInput = ""
                                        }
                                        viewModel.removeCustomApiKey(entry.id)
                                    }
                                }
                            )
                        }
                    }
                }

                if (showAddCustomForm) {
                    HorizontalDivider(color = colors.divider)
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = colors.cardElevated,
                        border = BorderStroke(1.dp, colors.accent.copy(alpha = 0.45f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("custom_api_key_add_form")
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = "Add Custom API Key",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.textPrimary
                            )
                            OutlinedTextField(
                                value = customNameInput,
                                onValueChange = {
                                    customNameInput = it
                                    customFormError = null
                                },
                                label = { Text("Key Name") },
                                placeholder = { Text("e.g. Google Maps, Mapbox, CARTO") },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("custom_api_key_name_input")
                            )
                            OutlinedTextField(
                                value = customKeyInput,
                                onValueChange = {
                                    customKeyInput = it
                                    customFormError = null
                                },
                                label = { Text("API Key") },
                                placeholder = { Text("Paste API key…") },
                                singleLine = true,
                                visualTransformation = PasswordVisualTransformation(),
                                keyboardOptions = KeyboardOptions(
                                    keyboardType = KeyboardType.Password,
                                    imeAction = ImeAction.Done
                                ),
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("custom_api_key_value_input")
                            )
                            if (!customFormError.isNullOrBlank()) {
                                Text(
                                    text = customFormError.orEmpty(),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.dangerAccent
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                FilledTonalButton(
                                    onClick = {
                                        guardMotionLock {
                                            val result = viewModel.addCustomApiKey(customNameInput, customKeyInput)
                                            result.fold(
                                                onSuccess = {
                                                    customNameInput = ""
                                                    customKeyInput = ""
                                                    customFormError = null
                                                    showAddCustomForm = false
                                                },
                                                onFailure = { err ->
                                                    customFormError = err.message ?: "Unable to save custom key."
                                                }
                                            )
                                        }
                                    },
                                    enabled = customNameInput.isNotBlank() && customKeyInput.isNotBlank(),
                                    colors = settingsThemePrimaryButtonColors(),
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp)
                                        .testTag("custom_api_key_save_button")
                                ) {
                                    Text("Save", maxLines = 1, softWrap = false)
                                }
                                OutlinedButton(
                                    onClick = {
                                        customNameInput = ""
                                        customKeyInput = ""
                                        customFormError = null
                                        showAddCustomForm = false
                                    },
                                    border = BorderStroke(1.dp, colors.outline),
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp)
                                        .testTag("custom_api_key_cancel_button")
                                ) {
                                    Text("Cancel", maxLines = 1, softWrap = false)
                                }
                            }
                        }
                    }
                } else if (vaultState.customKeys.size < ApiKeyVault.MAX_CUSTOM_KEYS) {
                    OutlinedButton(
                        onClick = {
                            guardMotionLock {
                                showAddCustomForm = true
                                customFormError = null
                            }
                        },
                        border = BorderStroke(1.dp, colors.outline),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("settings_add_custom_api_key_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Add,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "+ Add API Key (${vaultState.customKeys.size}/${ApiKeyVault.MAX_CUSTOM_KEYS})",
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun BuiltInApiKeyBlock(
    serviceName: String,
    serviceSubtitle: String,
    source: ApiKeySource,
    maskedKey: String,
    hasInAppKey: Boolean,
    hasBuildConfigKey: Boolean,
    verification: ApiKeyVerificationStatus,
    keyInput: String,
    onKeyInputChange: (String) -> Unit,
    feedbackMessage: String?,
    feedbackIsError: Boolean,
    guideSteps: String,
    portalLabel: String,
    onOpenPortal: () -> Unit,
    testTagPrefix: String,
    onTestAndSave: () -> Unit,
    onTestActive: () -> Unit,
    onClearKey: () -> Unit
) {
    val colors = RadarTheme.colors
    val statusPill = resolveApiKeyStatusPill(source = source, verification = verification)
    val isTesting = verification.state == ApiKeyVerificationState.VERIFYING
    var guideExpanded by rememberSaveable(testTagPrefix) { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .animateContentSize()
            .testTag("${testTagPrefix}_block"),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 8.dp)
            ) {
                Text(
                    text = serviceName,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = serviceSubtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Surface(
                shape = RoundedCornerShape(50),
                color = statusPill.containerColor,
                modifier = Modifier.testTag("${testTagPrefix}_status_pill")
            ) {
                Text(
                    text = statusPill.label,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = statusPill.contentColor,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp)
                )
            }
        }

        // Read-only masked key readout (fixed 12-bullet prefix + last 6 chars only)
        Surface(
            shape = RoundedCornerShape(10.dp),
            color = colors.cardElevated,
            border = BorderStroke(1.dp, colors.outline),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = when (source) {
                            ApiKeySource.IN_APP_VAULT -> "Active In-App Key (Encrypted)"
                            ApiKeySource.BUILD_CONFIG -> "Active Build Key (.env Fallback)"
                            ApiKeySource.NONE -> "Active Key"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.textMuted
                    )
                    Text(
                        text = maskedKey,
                        fontFamily = MonoFontFamily,
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (source == ApiKeySource.NONE) colors.textMuted else colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("${testTagPrefix}_masked_readout")
                    )
                }
                if (source != ApiKeySource.NONE && !isTesting && verification.state != ApiKeyVerificationState.VALID) {
                    TextButton(
                        onClick = onTestActive,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("${testTagPrefix}_retest_button")
                    ) {
                        Text(
                            text = "Test",
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.accent
                        )
                    }
                }
            }
        }

        // Paste / Replace Key input (never pre-populated with saved raw key)
        OutlinedTextField(
            value = keyInput,
            onValueChange = onKeyInputChange,
            label = { Text(if (hasInAppKey) "Replace Key" else "Paste API Key") },
            placeholder = { Text("Paste new $serviceName key…") },
            singleLine = true,
            enabled = !isTesting,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Password,
                imeAction = ImeAction.Done
            ),
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("${testTagPrefix}_input")
        )

        // Test & Save + Clear Key action row
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            FilledTonalButton(
                onClick = onTestAndSave,
                enabled = keyInput.isNotBlank() && !isTesting,
                colors = settingsThemePrimaryButtonColors(),
                shape = RoundedCornerShape(12.dp),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                modifier = Modifier
                    .weight(1.35f)
                    .heightIn(min = 48.dp)
                    .testTag("${testTagPrefix}_test_save_button")
            ) {
                if (isTesting) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = contrastSafeOnAccent(colors.accent)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Testing…", maxLines = 1, softWrap = false)
                } else {
                    Text("Test & Save", maxLines = 1, softWrap = false)
                }
            }

            OutlinedButton(
                onClick = onClearKey,
                enabled = hasInAppKey && !isTesting,
                border = BorderStroke(
                    1.dp,
                    if (hasInAppKey) colors.outline else colors.outline.copy(alpha = 0.4f)
                ),
                shape = RoundedCornerShape(12.dp),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .testTag("${testTagPrefix}_clear_button")
            ) {
                Text(
                    text = if (hasBuildConfigKey && hasInAppKey) "Clear Override" else "Clear Key",
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        val displayFeedback = feedbackMessage ?: verification.message?.takeIf {
            it.isNotBlank() && verification.state != ApiKeyVerificationState.UNVERIFIED
        }
        if (!displayFeedback.isNullOrBlank()) {
            val isErr = feedbackIsError || verification.state == ApiKeyVerificationState.INVALID
            Text(
                text = ApiKeyVault.redactSecrets(displayFeedback),
                style = MaterialTheme.typography.labelSmall,
                color = if (isErr) colors.dangerAccent else colors.successAccent,
                modifier = Modifier.testTag("${testTagPrefix}_feedback")
            )
        }

        // Collapsible "How to get a free key" accordion
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = colors.cardElevated.copy(alpha = 0.65f),
            border = BorderStroke(1.dp, colors.outline.copy(alpha = 0.6f)),
            modifier = Modifier
                .fillMaxWidth()
                .animateContentSize()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .clickable(role = Role.Button) { guideExpanded = !guideExpanded }
                        .testTag("${testTagPrefix}_guide_toggle"),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.HelpOutline,
                            contentDescription = null,
                            tint = colors.accent,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = "How to Get a Free Key",
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.textPrimary
                        )
                    }
                    Icon(
                        imageVector = if (guideExpanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                        contentDescription = if (guideExpanded) "Hide key setup guide" else "Show key setup guide",
                        tint = colors.textSecondary,
                        modifier = Modifier.size(18.dp)
                    )
                }

                if (guideExpanded) {
                    Text(
                        text = guideSteps,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textSecondary
                    )
                    OutlinedButton(
                        onClick = onOpenPortal,
                        border = BorderStroke(1.dp, colors.accent.copy(alpha = 0.6f)),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .padding(bottom = 6.dp)
                            .testTag("${testTagPrefix}_portal_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                            contentDescription = null,
                            tint = colors.accent,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = portalLabel,
                            color = colors.accent,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CustomApiKeyRow(
    entry: CustomApiKeyEntry,
    isReplacing: Boolean,
    replaceInput: String,
    replaceError: String?,
    onReplaceInputChange: (String) -> Unit,
    onStartReplace: () -> Unit,
    onCancelReplace: () -> Unit,
    onConfirmReplace: () -> Unit,
    onRemove: () -> Unit
) {
    val colors = RadarTheme.colors
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = colors.cardElevated,
        border = BorderStroke(1.dp, colors.outline),
        modifier = Modifier
            .fillMaxWidth()
            .animateContentSize()
            .testTag("custom_api_key_item_${entry.id}")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 8.dp)
                ) {
                    Text(
                        text = entry.name,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = entry.maskedKey(),
                        fontFamily = MonoFontFamily,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(
                        onClick = onStartReplace,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("custom_api_key_replace_button_${entry.id}")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Edit,
                            contentDescription = "Replace ${entry.name} key",
                            tint = colors.accent,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Replace", style = MaterialTheme.typography.labelSmall, color = colors.accent)
                    }
                    TextButton(
                        onClick = onRemove,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                        colors = ButtonDefaults.textButtonColors(contentColor = colors.dangerAccent),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("custom_api_key_remove_button_${entry.id}")
                    ) {
                        Icon(
                            imageVector = Icons.Default.DeleteOutline,
                            contentDescription = "Remove ${entry.name} key",
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Remove", style = MaterialTheme.typography.labelSmall)
                    }
                }
            }

            if (isReplacing) {
                OutlinedTextField(
                    value = replaceInput,
                    onValueChange = onReplaceInputChange,
                    label = { Text("New key for ${entry.name}") },
                    placeholder = { Text("Paste replacement API key…") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Password,
                        imeAction = ImeAction.Done
                    ),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("custom_api_key_replace_input_${entry.id}")
                )
                if (!replaceError.isNullOrBlank()) {
                    Text(
                        text = replaceError,
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.dangerAccent
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilledTonalButton(
                        onClick = onConfirmReplace,
                        enabled = replaceInput.isNotBlank(),
                        colors = settingsThemePrimaryButtonColors(),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("custom_api_key_replace_save_${entry.id}")
                    ) {
                        Text("Save", maxLines = 1, softWrap = false)
                    }
                    OutlinedButton(
                        onClick = onCancelReplace,
                        border = BorderStroke(1.dp, colors.outline),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("custom_api_key_replace_cancel_${entry.id}")
                    ) {
                        Text("Cancel", maxLines = 1, softWrap = false)
                    }
                }
            }
        }
    }
}

private fun launchBrowserUrl(context: Context, url: String) {
    runCatching {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }
}
