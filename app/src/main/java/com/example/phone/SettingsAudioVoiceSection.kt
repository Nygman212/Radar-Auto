package com.example.phone

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.state.DriverModeSilo
import com.example.state.DriverModeUiPolicy
import com.example.state.RadarAppState
import com.example.state.RadarHudSettings
import com.example.state.RadarBand
import com.example.ui.theme.RadarTheme
import kotlin.math.roundToInt

/**
 * Audio & Voice Alerts controls mounted inside Accordion 3 (**Audio, Voice & Waze**).
 */
@Composable
internal fun SettingsAudioVoiceContent(
    viewModel: RadarHudViewModel,
    settings: RadarHudSettings,
    uiPolicy: DriverModeUiPolicy = DriverModeSilo.uiPolicyFor(RadarAppState.driverMode.value)
) {
    val colors = RadarTheme.colors

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("section_audio_voice"),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        ToggleSettingRow(
            icon = Icons.Default.RecordVoiceOver,
            title = "Spoken TTS Threat Alerts",
            subtitle = "Announce Uniden R8 hits and imminent police ahead",
            checked = settings.ttsEnabled,
            onCheckedChange = { viewModel.saveSettings(settings.copy(ttsEnabled = it)) }
        )
        HorizontalDivider(thickness = 1.dp, color = colors.divider)
        ToggleSettingRow(
            icon = Icons.Default.GraphicEq,
            title = "Navigation Audio Ducking",
            subtitle = stringResource(R.string.audio_ducking_threat_only_subtitle),
            checked = settings.audioDuckingEnabled,
            onCheckedChange = { viewModel.saveSettings(settings.copy(audioDuckingEnabled = it)) }
        )
        HorizontalDivider(thickness = 1.dp, color = colors.divider)
        ToggleSettingRow(
            icon = Icons.AutoMirrored.Filled.VolumeOff,
            title = stringResource(R.string.mute_all_under_speed_limit_title),
            subtitle = stringResource(R.string.mute_all_under_speed_limit_subtitle),
            checked = settings.muteAllAlertsUnderSpeedLimit,
            onCheckedChange = {
                viewModel.saveSettings(settings.copy(muteAllAlertsUnderSpeedLimit = it))
            },
            testTag = "toggle_mute_all_under_speed_limit"
        )
        HorizontalDivider(thickness = 1.dp, color = colors.divider)
        ToggleSettingRow(
            icon = Icons.Default.Tune,
            title = "Silent Low-Level Alerts (Visual Only)",
            subtitle = "Show 1–2 bar radar hits & non-police road hazards with no voice or beep",
            checked = settings.silentLowLevelAlerts,
            onCheckedChange = { viewModel.saveSettings(settings.copy(silentLowLevelAlerts = it)) },
            testTag = "toggle_silent_low_level"
        )
        Text(
            text = "Optionally present entire radar bands silently (visual card only, no audio):",
            style = MaterialTheme.typography.bodySmall,
            color = colors.textSecondary
        )
        FlowWrapRow(
            horizontalSpacing = 8.dp,
            verticalSpacing = 6.dp
        ) {
            FilterChip(
                selected = settings.silentXBandAlerts,
                onClick = {
                    viewModel.saveSettings(settings.copy(silentXBandAlerts = !settings.silentXBandAlerts))
                },
                label = { Text("Mute X-Band") },
                colors = settingsThemeFilterChipColors(),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("chip_silent_x_band")
            )
            FilterChip(
                selected = settings.silentKBandAlerts,
                onClick = {
                    viewModel.saveSettings(settings.copy(silentKBandAlerts = !settings.silentKBandAlerts))
                },
                label = { Text("Mute K-Band") },
                colors = settingsThemeFilterChipColors(),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("chip_silent_k_band")
            )
        }
        HorizontalDivider(thickness = 1.dp, color = colors.divider)
        if (uiPolicy.showGranularAudioSlidersAndPreviews) {
            SliderSettingRow(
                title = stringResource(R.string.auto_mute_xk_title),
                value = settings.xKAutoMuteDelaySec.coerceIn(0, 20).toFloat(),
                valueRange = 0f..20f,
                steps = 19,
                valueFormatter = { v ->
                    val sec = v.roundToInt().coerceIn(0, 20)
                    if (sec == 0) "Off" else "${sec}s"
                },
                onValueCommitted = { v ->
                    viewModel.saveSettings(
                        settings.copy(xKAutoMuteDelaySec = v.roundToInt().coerceIn(0, 20))
                    )
                },
                testTag = "slider_auto_mute_xk"
            )
            SliderSettingRow(
                title = stringResource(R.string.auto_mute_ka_other_title),
                value = settings.kaMrcdOtherAutoMuteDelaySec.coerceIn(0, 20).toFloat(),
                valueRange = 0f..20f,
                steps = 19,
                valueFormatter = { v ->
                    val sec = v.roundToInt().coerceIn(0, 20)
                    if (sec == 0) "Off" else "${sec}s"
                },
                onValueCommitted = { v ->
                    viewModel.saveSettings(
                        settings.copy(kaMrcdOtherAutoMuteDelaySec = v.roundToInt().coerceIn(0, 20))
                    )
                },
                testTag = "slider_auto_mute_ka_other"
            )
            Text(
                text = stringResource(R.string.auto_mute_split_caption),
                style = MaterialTheme.typography.bodySmall,
                color = colors.textSecondary
            )
        } else {
            val simplifiedAutoMuteOn = DriverModeSilo.isSimplifiedAutoMuteEnabled(settings)
            val activeXkSec = if (settings.xKAutoMuteDelaySec > 0) {
                settings.xKAutoMuteDelaySec
            } else {
                DriverModeSilo.DEFAULT_STANDARD_XK_AUTO_MUTE_SEC
            }
            val activeKaSec = if (settings.kaMrcdOtherAutoMuteDelaySec > 0) {
                settings.kaMrcdOtherAutoMuteDelaySec
            } else {
                DriverModeSilo.DEFAULT_STANDARD_KA_AUTO_MUTE_SEC
            }
            ToggleSettingRow(
                icon = Icons.AutoMirrored.Filled.VolumeOff,
                title = stringResource(R.string.settings_standard_auto_mute_title),
                subtitle = stringResource(
                    R.string.settings_standard_auto_mute_subtitle,
                    activeXkSec,
                    activeKaSec
                ),
                checked = simplifiedAutoMuteOn,
                onCheckedChange = { enabled ->
                    viewModel.saveSettings(DriverModeSilo.applySimplifiedAutoMuteToggle(settings, enabled))
                },
                testTag = "toggle_simplified_auto_mute"
            )
            if (simplifiedAutoMuteOn) {
                SliderSettingRow(
                    title = stringResource(R.string.auto_mute_xk_title),
                    value = activeXkSec.coerceIn(1, 20).toFloat(),
                    valueRange = 1f..20f,
                    steps = 18,
                    valueFormatter = { v -> "${v.roundToInt().coerceIn(1, 20)}s" },
                    onValueCommitted = { v ->
                        viewModel.saveSettings(
                            DriverModeSilo.applyStandardAutoMutePrimaryDelay(
                                settings = settings,
                                delaySeconds = v.roundToInt().coerceIn(1, 20)
                            )
                        )
                    },
                    testTag = "slider_auto_mute_xk"
                )
            }
        }
        HorizontalDivider(thickness = 1.dp, color = colors.divider)
        ToggleSettingRow(
            icon = Icons.Default.AutoAwesome,
            title = "Auto AI Threat Triage",
            subtitle = "Summarize multi-hit R8 bursts into concise voice cues",
            checked = settings.autoAiR8ThreatSummary,
            onCheckedChange = { viewModel.saveSettings(settings.copy(autoAiR8ThreatSummary = it)) }
        )
        HorizontalDivider(thickness = 1.dp, color = colors.divider)
        ToggleSettingRow(
            icon = Icons.AutoMirrored.Filled.VolumeUp,
            title = stringResource(R.string.band_tones_title),
            subtitle = "Play distinct synthesized tone before concise TTS cue",
            checked = settings.alertTonesEnabled,
            onCheckedChange = { viewModel.saveSettings(settings.copy(alertTonesEnabled = it)) },
            testTag = "toggle_alert_tones"
        )
        ToggleSettingRow(
            icon = Icons.Default.GraphicEq,
            title = stringResource(R.string.geiger_ticks_title),
            subtitle = "Scale pulse cadence up as Uniden signal bars increase",
            checked = settings.geigerTicksEnabled,
            onCheckedChange = { viewModel.saveSettings(settings.copy(geigerTicksEnabled = it)) },
            testTag = "toggle_geiger_ticks"
        )
        HorizontalDivider(thickness = 1.dp, color = colors.divider)
        ToggleSettingRow(
            icon = Icons.AutoMirrored.Filled.VolumeOff,
            title = stringResource(R.string.volume_key_quick_mute_title),
            subtitle = stringResource(R.string.volume_key_quick_mute_subtitle),
            checked = settings.volumeKeyQuickMuteEnabled,
            onCheckedChange = { viewModel.saveSettings(settings.copy(volumeKeyQuickMuteEnabled = it)) },
            testTag = "toggle_volume_key_quick_mute"
        )
        if (uiPolicy.showGranularAudioSlidersAndPreviews) {
            Text(
                text = "Preview band & Instant-On tones:",
                style = MaterialTheme.typography.bodySmall,
                color = colors.textSecondary
            )
            FlowWrapRow(
                horizontalSpacing = 8.dp,
                verticalSpacing = 6.dp
            ) {
                FilledTonalButton(
                    onClick = { viewModel.previewBandTone(RadarBand.KA) },
                    colors = settingsThemePrimaryButtonColors(),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("preview_tone_ka")
                ) { Text("Test Ka") }
                FilledTonalButton(
                    onClick = { viewModel.previewBandTone(RadarBand.LASER) },
                    colors = settingsThemePrimaryButtonColors(),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("preview_tone_laser")
                ) { Text("Test Laser") }
                FilledTonalButton(
                    onClick = { viewModel.previewBandTone(RadarBand.KA, isInstantOn = true) },
                    colors = settingsThemePrimaryButtonColors(),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("preview_tone_io")
                ) { Text("Test I/O") }
                FilledTonalButton(
                    onClick = { viewModel.previewBandTone(RadarBand.K) },
                    colors = settingsThemePrimaryButtonColors(),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("preview_tone_k")
                ) { Text("Test K") }
            }
        }
        Spacer(modifier = Modifier.height(4.dp))
        FilledTonalButton(
            onClick = { viewModel.testAudioDucking() },
            colors = settingsThemePrimaryButtonColors(),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .testTag("test_audio_button")
        ) {
            Icon(Icons.AutoMirrored.Filled.VolumeUp, contentDescription = null)
            Spacer(modifier = Modifier.width(8.dp))
            Text(stringResource(R.string.test_voice_alert))
        }
    }
}
