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
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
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
import com.example.ui.theme.CockpitCard
import com.example.ui.theme.CockpitCardElevated
import com.example.ui.theme.CockpitDivider
import com.example.ui.theme.CockpitOutline
import com.example.ui.theme.CockpitSlate
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.ElectricCyanDim
import com.example.ui.theme.LaserCrimson
import com.example.ui.theme.LaserCrimsonDim
import com.example.ui.theme.SignalEmerald
import com.example.ui.theme.TextSecondary
import kotlin.math.roundToInt

@Composable
fun CopilotScreen(
    viewModel: RadarHudViewModel,
    modifier: Modifier = Modifier
) {
    val copilotState by viewModel.copilotState.collectAsStateWithLifecycle()
    val history by viewModel.copilotHistory.collectAsStateWithLifecycle()
    val speedMph by viewModel.currentSpeedMph.collectAsStateWithLifecycle()
    val unidenState by viewModel.unidenConnectionState.collectAsStateWithLifecycle()
    val filteredAlerts by viewModel.filteredSabreAlerts.collectAsStateWithLifecycle()
    var promptText by remember { mutableStateOf("") }

    val quickPrompts = listOf(
        "Brief me on current alerts ahead",
        "Explain Ka 34.7 vs 35.5 vs MRCD on Uniden R8",
        "Recommended corridor width for dense highways",
        "Why is R8 BLE single-client exclusive?"
    )

    val submitPrompt = {
        val q = promptText.trim()
        if (q.isNotBlank() && copilotState !is CopilotUiState.Loading) {
            promptText = ""
            viewModel.askCopilot(q)
        }
    }

    Column(modifier = modifier.fillMaxSize()) {
        // Header + Live Telemetry Grounding Strip
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(CockpitSlate.copy(alpha = 0.72f))
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Surface(
                    shape = CircleShape,
                    color = ElectricCyanDim,
                    modifier = Modifier.size(38.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(Icons.Default.AutoAwesome, contentDescription = null, tint = ElectricCyan, modifier = Modifier.size(20.dp))
                    }
                }
                Column {
                    Text("RadarHUD Co-Pilot", style = MaterialTheme.typography.titleLarge)
                    Text(
                        text = "Grounded in live Uniden R8, SABRE, and route state",
                        style = MaterialTheme.typography.bodySmall,
                        color = TextSecondary
                    )
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ContextGroundingChip("${speedMph.roundToInt()} MPH")
                ContextGroundingChip(
                    if (unidenState is UnidenConnectionState.Connected) "R8 LINKED" else "R8 STBY"
                )
                ContextGroundingChip("${filteredAlerts.size} AHEAD")
            }
        }
        HorizontalDivider(thickness = 1.dp, color = CockpitDivider)

        // Conversation Stream
        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (history.isEmpty() && copilotState is CopilotUiState.Idle) {
                item {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = CockpitCard),
                        border = BorderStroke(1.dp, CockpitOutline),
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
                                color = ElectricCyanDim,
                                modifier = Modifier.size(48.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(Icons.Default.AutoAwesome, contentDescription = null, tint = ElectricCyan)
                                }
                            }
                            Text("Ready for Telemetry Q&A", style = MaterialTheme.typography.titleMedium)
                            Text(
                                text = "Tap a quick prompt below or ask about Ka band frequencies, ahead-on-my-road corridor tuning, or live hazards.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = TextSecondary,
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
                            colors = CardDefaults.cardColors(containerColor = CockpitCard),
                            border = BorderStroke(1.dp, ElectricCyan.copy(alpha = 0.5f)),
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
                                    color = ElectricCyan
                                )
                                Text("Analyzing telemetry with Gemini...", style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                    }
                }
                is CopilotUiState.Streaming -> {
                    item {
                        Card(
                            colors = CardDefaults.cardColors(containerColor = CockpitCardElevated),
                            border = BorderStroke(1.dp, ElectricCyan.copy(alpha = 0.6f)),
                            shape = RoundedCornerShape(18.dp)
                        ) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text("STREAMING", style = MaterialTheme.typography.labelSmall, color = ElectricCyan)
                                Text(state.text, style = MaterialTheme.typography.bodyLarge)
                            }
                        }
                    }
                }
                is CopilotUiState.Error -> {
                    item {
                        Card(
                            colors = CardDefaults.cardColors(containerColor = LaserCrimsonDim.copy(alpha = 0.5f)),
                            border = BorderStroke(1.dp, LaserCrimson.copy(alpha = 0.7f)),
                            shape = RoundedCornerShape(18.dp)
                        ) {
                            Row(
                                modifier = Modifier.padding(16.dp),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Default.ErrorOutline, contentDescription = null, tint = LaserCrimson)
                                Text(state.message, style = MaterialTheme.typography.bodyMedium)
                            }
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
                    // User query pill aligned right
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End
                    ) {
                        Surface(
                            shape = RoundedCornerShape(16.dp, 16.dp, 4.dp, 16.dp),
                            color = ElectricCyanDim,
                            border = BorderStroke(1.dp, ElectricCyan.copy(alpha = 0.4f)),
                            modifier = Modifier.widthIn(max = 300.dp)
                        ) {
                            Text(
                                text = exchange.question,
                                style = MaterialTheme.typography.bodyMedium,
                                color = ElectricCyan,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                            )
                        }
                    }

                    // Assistant response card
                    Card(
                        colors = CardDefaults.cardColors(containerColor = CockpitCard),
                        border = BorderStroke(1.dp, CockpitOutline),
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
                                    color = SignalEmerald
                                )
                                IconButton(
                                    onClick = { viewModel.speakAiBrief(exchange.answer.take(220)) },
                                    modifier = Modifier.size(48.dp)
                                ) {
                                    Icon(
                                        Icons.AutoMirrored.Filled.VolumeUp,
                                        contentDescription = "Speak answer",
                                        tint = SignalEmerald
                                    )
                                }
                            }
                            Text(
                                text = exchange.answer,
                                style = MaterialTheme.typography.bodyLarge
                            )
                        }
                    }
                }
            }
            item { Spacer(modifier = Modifier.height(4.dp)) }
        }

        // Bottom Docked Prompt Composer
        HorizontalDivider(thickness = 1.dp, color = CockpitDivider)
        Surface(color = CockpitSlate) {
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
                    modifier = Modifier
                        .weight(1f)
                        .testTag("copilot_prompt_input"),
                    placeholder = { Text("Ask about radar bands, hazards, or route setup...") },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(onSend = { submitPrompt() }),
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp)
                )
                Button(
                    onClick = { submitPrompt() },
                    enabled = promptText.isNotBlank() && copilotState !is CopilotUiState.Loading,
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
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = CockpitCard,
        border = BorderStroke(1.dp, CockpitOutline)
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = ElectricCyan,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
        )
    }
}
