package com.example.phone

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Key
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.state.UnidenConnectionState
import com.example.state.UnidenDetectorModel
import com.example.ui.theme.RadarTheme
import kotlin.math.roundToInt

@Composable
fun CopilotScreen(
    viewModel: RadarHudViewModel,
    onNavigateBack: () -> Unit = {},
    onOpenApiKeysSettings: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val colors = RadarTheme.colors
    val copilotState by viewModel.copilotState.collectAsStateWithLifecycle()
    val history by viewModel.copilotHistory.collectAsStateWithLifecycle()
    val speedMph by viewModel.currentSpeedMph.collectAsStateWithLifecycle()
    val unidenState by viewModel.unidenConnectionState.collectAsStateWithLifecycle()
    val detectorCapabilities by viewModel.activeDetectorCapabilities.collectAsStateWithLifecycle()
    val filteredAlerts by viewModel.filteredSabreAlerts.collectAsStateWithLifecycle()
    val apiKeyVaultState by viewModel.apiKeyVaultState.collectAsStateWithLifecycle()
    val hasGeminiKey = apiKeyVaultState.hasEffectiveGeminiKey
    var promptText by remember { mutableStateOf("") }

    val isDetectorConnected = unidenState is UnidenConnectionState.Connected
    val connectedDeviceName = (unidenState as? UnidenConnectionState.Connected)?.deviceName
    val activeDetectorName = remember(isDetectorConnected, detectorCapabilities.modelName, connectedDeviceName) {
        if (isDetectorConnected) {
            val baseName = detectorCapabilities.modelName.takeIf { it.isNotBlank() } ?: "Radar Detector"
            UnidenDetectorModel.displayModelName(baseName, connectedDeviceName)
        } else {
            "radar detector"
        }
    }
    val activeDetectorShortCode = remember(
        isDetectorConnected,
        detectorCapabilities.adapterType,
        detectorCapabilities.shortName,
        connectedDeviceName
    ) {
        if (isDetectorConnected) {
            if (detectorCapabilities.adapterType == com.example.state.AdapterType.V1_GEN2) {
                "V1 Gen2"
            } else {
                val baseShort = detectorCapabilities.shortName.takeIf { it.isNotBlank() }?.uppercase() ?: "DET"
                UnidenDetectorModel.displayShortCode(baseShort, connectedDeviceName)
            }
        } else {
            "DET"
        }
    }

    val quickPrompts = remember(isDetectorConnected, activeDetectorName, activeDetectorShortCode) {
        listOf(
            "Brief me on current alerts ahead",
            if (isDetectorConnected) {
                "Explain Ka 34.7 vs 35.5 vs MRCD on $activeDetectorName"
            } else {
                "Explain Ka 34.7 vs 35.5 vs MRCD radar alerts"
            },
            "Recommended corridor width for dense highways",
            if (isDetectorConnected) {
                "Why is $activeDetectorShortCode BLE single-client exclusive?"
            } else {
                "Why is detector BLE single-client exclusive?"
            }
        )
    }

    val submitPrompt = {
        val q = promptText.trim()
        if (hasGeminiKey && q.isNotBlank() && copilotState !is CopilotUiState.Loading) {
            promptText = ""
            viewModel.askCopilot(q)
        }
    }

    Column(modifier = modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(colors.chromeSurface)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                IconButton(
                    onClick = onNavigateBack,
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("copilot_back_button")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "Back",
                        tint = colors.textPrimary
                    )
                }
                Surface(
                    shape = CircleShape,
                    color = colors.accentContainer,
                    modifier = Modifier.size(36.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            Icons.Default.AutoAwesome,
                            contentDescription = null,
                            tint = colors.onAccentContainer,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
                Column {
                    Text(
                        "RadarHUD Co-Pilot",
                        style = MaterialTheme.typography.titleLarge,
                        color = colors.textPrimary
                    )
                    Text(
                        text = if (isDetectorConnected) {
                            "Grounded in live $activeDetectorName, SABRE & route state"
                        } else {
                            "Grounded in live radar detector, SABRE & route state"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textSecondary
                    )
                }
            }

            Row(
                modifier = Modifier.padding(start = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                ContextGroundingChip("${speedMph.roundToInt()} MPH")
                ContextGroundingChip(
                    if (isDetectorConnected) "$activeDetectorShortCode LINKED" else "DET STBY"
                )
                ContextGroundingChip("${filteredAlerts.size} AHEAD")
            }
        }
        HorizontalDivider(thickness = 1.dp, color = colors.divider)

        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (!hasGeminiKey) {
                item(key = "copilot_missing_key_setup") {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = colors.card),
                        border = BorderStroke(1.dp, colors.accent.copy(alpha = 0.45f)),
                        shape = RoundedCornerShape(18.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("copilot_missing_key_card")
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(18.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Surface(
                                shape = CircleShape,
                                color = colors.accentContainer,
                                modifier = Modifier.size(48.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = Icons.Default.Key,
                                        contentDescription = null,
                                        tint = colors.onAccentContainer
                                    )
                                }
                            }
                            Text(
                                text = "Gemini API Key Needed",
                                style = MaterialTheme.typography.titleMedium,
                                color = colors.textPrimary,
                                textAlign = TextAlign.Center
                            )
                            Text(
                                text = "Add your Google Gemini API key to enable live AI Co-Pilot Q&A and Threat Briefs. Free-tier keys are available at aistudio.google.com.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = colors.textSecondary,
                                textAlign = TextAlign.Center
                            )
                            FilledTonalButton(
                                onClick = onOpenApiKeysSettings,
                                colors = settingsThemePrimaryButtonColors(),
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .testTag("copilot_configure_api_key_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Key,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("Configure in Settings → API Keys")
                            }
                        }
                    }
                }
            } else if (history.isEmpty() && copilotState is CopilotUiState.Idle) {
                item {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = colors.card),
                        border = BorderStroke(1.dp, colors.outline),
                        shape = RoundedCornerShape(18.dp)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(18.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Surface(
                                shape = CircleShape,
                                color = colors.accentContainer,
                                modifier = Modifier.size(48.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        Icons.Default.AutoAwesome,
                                        contentDescription = null,
                                        tint = colors.onAccentContainer
                                    )
                                }
                            }
                            Text(
                                "Ready for Telemetry Q&A",
                                style = MaterialTheme.typography.titleMedium,
                                color = colors.textPrimary
                            )
                            Text(
                                text = "Tap a quick prompt below or ask about Ka band frequencies, corridor tuning, or live hazards.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = colors.textSecondary,
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                }
                item {
                    FlowWrapRow(
                        horizontalSpacing = 8.dp,
                        verticalSpacing = 6.dp
                    ) {
                        quickPrompts.forEach { preset ->
                            AssistChip(
                                onClick = { viewModel.askCopilot(preset) },
                                label = { Text(preset, style = MaterialTheme.typography.bodyMedium) }
                            )
                        }
                    }
                }
            }

            when (val state = copilotState) {
                CopilotUiState.Loading -> {
                    item {
                        Card(
                            colors = CardDefaults.cardColors(containerColor = colors.card),
                            border = BorderStroke(1.dp, colors.accent.copy(alpha = 0.5f)),
                            shape = RoundedCornerShape(18.dp)
                        ) {
                            Row(
                                modifier = Modifier.padding(16.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(20.dp),
                                    strokeWidth = 2.dp,
                                    color = colors.accent
                                )
                                Text(
                                    "Analyzing live telemetry...",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = colors.textPrimary
                                )
                            }
                        }
                    }
                }
                is CopilotUiState.Streaming -> {
                    item {
                        Card(
                            colors = CardDefaults.cardColors(containerColor = colors.cardElevated),
                            border = BorderStroke(1.dp, colors.accent.copy(alpha = 0.6f)),
                            shape = RoundedCornerShape(18.dp)
                        ) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text("STREAMING", style = MaterialTheme.typography.labelSmall, color = colors.accent)
                                Text(state.text, style = MaterialTheme.typography.bodyLarge, color = colors.textPrimary)
                            }
                        }
                    }
                }
                is CopilotUiState.Error -> {
                    if (hasGeminiKey) {
                        item {
                            HighContrastWarningBanner(
                                title = "Co-Pilot Error",
                                message = state.message,
                                isDanger = true,
                                icon = Icons.Default.ErrorOutline
                            )
                        }
                    }
                }
                CopilotUiState.Idle, is CopilotUiState.Success -> Unit
            }

            items(history, key = { it.id }) { exchange ->
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End
                    ) {
                        Surface(
                            shape = RoundedCornerShape(16.dp, 16.dp, 4.dp, 16.dp),
                            color = colors.accentContainer,
                            border = BorderStroke(1.dp, colors.accent.copy(alpha = 0.4f)),
                            modifier = Modifier.widthIn(max = 300.dp)
                        ) {
                            Text(
                                text = exchange.question,
                                style = MaterialTheme.typography.bodyMedium,
                                color = colors.onAccentContainer,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                            )
                        }
                    }

                    Card(
                        colors = CardDefaults.cardColors(containerColor = colors.card),
                        border = BorderStroke(1.dp, colors.outline),
                        shape = RoundedCornerShape(4.dp, 18.dp, 18.dp, 18.dp)
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "CO-PILOT BRIEF",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.successAccent
                                )
                                IconButton(
                                    onClick = { viewModel.speakAiBrief(exchange.answer.take(220)) },
                                    modifier = Modifier.size(48.dp)
                                ) {
                                    Icon(
                                        Icons.AutoMirrored.Filled.VolumeUp,
                                        contentDescription = "Speak answer",
                                        tint = colors.successAccent
                                    )
                                }
                            }
                            Text(
                                text = exchange.answer,
                                style = MaterialTheme.typography.bodyLarge,
                                color = colors.textPrimary
                            )
                        }
                    }
                }
            }
            item { Spacer(modifier = Modifier.height(4.dp)) }
        }

        HorizontalDivider(thickness = 1.dp, color = colors.divider)
        Surface(color = colors.chromeSurface) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = promptText,
                    onValueChange = { promptText = it },
                    enabled = hasGeminiKey,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("copilot_prompt_input"),
                    placeholder = {
                        Text(
                            if (hasGeminiKey) {
                                "Ask about radar bands, hazards, or route setup..."
                            } else {
                                "Configure a Gemini API key in Settings to start..."
                            }
                        )
                    },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(onSend = { submitPrompt() }),
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp)
                )
                Button(
                    onClick = { submitPrompt() },
                    enabled = hasGeminiKey && promptText.isNotBlank() && copilotState !is CopilotUiState.Loading,
                    modifier = Modifier
                        .size(52.dp)
                        .testTag("copilot_send_button"),
                    contentPadding = PaddingValues(0.dp)
                ) {
                    Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Send")
                }
            }
        }
    }
}

@Composable
private fun ContextGroundingChip(text: String) {
    val colors = RadarTheme.colors
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = colors.card,
        border = BorderStroke(1.dp, colors.outline)
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = colors.accent,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
        )
    }
}
