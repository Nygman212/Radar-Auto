package com.example.phone

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.state.DriverModeSilo
import com.example.state.DriverModeUiPolicy
import com.example.state.RadarAppState
import com.example.state.RadarBand
import com.example.state.RadarHudSettings
import com.example.state.StandardMasterToggleState
import com.example.ui.theme.RadarTheme
import kotlin.math.roundToInt

internal fun formatAutoMuteDelaysTonesSubSummary(
    xKAutoMuteDelaySec: Int,
    kaMrcdOtherAutoMuteDelaySec: Int,
    alertTonesEnabled: Boolean,
    isStandardMode: Boolean
): String {
    val autoMutePart = when {
        xKAutoMuteDelaySec <= 0 && kaMrcdOtherAutoMuteDelaySec <= 0 -> "Auto-Mute Off"
        isStandardMode -> "Auto-Mute ${xKAutoMuteDelaySec}s/${kaMrcdOtherAutoMuteDelaySec}s"
        xKAutoMuteDelaySec > 0 && kaMrcdOtherAutoMuteDelaySec > 0 ->
            "X/K ${xKAutoMuteDelaySec}s • Ka ${kaMrcdOtherAutoMuteDelaySec}s"
        xKAutoMuteDelaySec > 0 -> "X/K ${xKAutoMuteDelaySec}s • Ka Off"
        else -> "X/K Off • Ka ${kaMrcdOtherAutoMuteDelaySec}s"
    }
    val tonesPart = if (alertTonesEnabled) "Band Tones On" else "Band Tones Off"
    return "$autoMutePart • $tonesPart"
}

/**
 * Audio & Voice Alerts controls mounted inside the Audio & Voice accordion.
 */
@Composable
internal fun SettingsAudioVoiceContent(
    viewModel: RadarHudViewModel,
    settings: RadarHudSettings,
    uiPolicy: DriverModeUiPolicy = DriverModeSilo.uiPolicyFor(RadarAppState.driverMode.value),
    isMotionLocked: Boolean = false,
    onRequirePassengerConfirm: () -> Unit = {}
) {
    val colors = RadarTheme.colors
    var autoMuteTonesExpanded by rememberSaveable { mutableStateOf(false) }
    var testAudioExpanded by rememberSaveable { mutableStateOf(false) }
    var lockedSliderBounceKey by remember { mutableIntStateOf(0) }
    var retainedAutoMuteXkSec by rememberSaveable { mutableStateOf<Int?>(null) }
    var retainedAutoMuteKaSec by rememberSaveable { mutableStateOf<Int?>(null) }

    fun guardPassengerEdit(action: () -> Unit) {
        if (isMotionLocked) {
            onRequirePassengerConfirm()
        } else {
            action()
        }
    }

    fun guardPassengerSliderEdit(action: () -> Unit) {
        if (isMotionLocked) {
            lockedSliderBounceKey++
            onRequirePassengerConfirm()
        } else {
            action()
        }
    }

    val autoMuteTonesSummary = formatAutoMuteDelaysTonesSubSummary(
        xKAutoMuteDelaySec = settings.xKAutoMuteDelaySec,
        kaMrcdOtherAutoMuteDelaySec = settings.kaMrcdOtherAutoMuteDelaySec,
        alertTonesEnabled = settings.alertTonesEnabled,
        isStandardMode = !uiPolicy.showGranularAudioSlidersAndPreviews
    )
    val testAudioSummary = if (uiPolicy.showGranularAudioSlidersAndPreviews) {
        "Preview Ka, Laser, I/O, K tones & voice ducking"
    } else {
        "Test spoken voice alert & navigation ducking"
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("section_audio_voice"),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        if (isMotionLocked) {
            Card(
                colors = CardDefaults.cardColors(containerColor = colors.cardElevated),
                border = BorderStroke(1.dp, colors.accent.copy(alpha = 0.5f)),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("settings_audio_motion_lock_banner")
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Lock,
                        contentDescription = "Motion locked",
                        tint = colors.accent,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = "Locked above 5 mph — tap any control to confirm passenger access.",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textSecondary,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }

        // Core quick toggles always visible at top
        ToggleSettingRow(
            icon = Icons.Default.RecordVoiceOver,
            title = "Spoken TTS Threat Alerts",
            subtitle = "Announce Uniden R8 hits and imminent police ahead",
            checked = settings.ttsEnabled,
            onCheckedChange = { enabled ->
                guardPassengerEdit { viewModel.saveSettings(settings.copy(ttsEnabled = enabled)) }
            }
        )
        HorizontalDivider(thickness = 1.dp, color = colors.divider)
        ToggleSettingRow(
            icon = Icons.Default.GraphicEq,
            title = "Navigation Audio Ducking",
            subtitle = stringResource(R.string.audio_ducking_threat_only_subtitle),
            checked = settings.audioDuckingEnabled,
            onCheckedChange = { enabled ->
                guardPassengerEdit {
                    viewModel.saveSettings(settings.copy(audioDuckingEnabled = enabled))
                }
            }
        )
        HorizontalDivider(thickness = 1.dp, color = colors.divider)
        ToggleSettingRow(
            icon = Icons.AutoMirrored.Filled.VolumeOff,
            title = stringResource(R.string.mute_all_under_speed_limit_title),
            subtitle = stringResource(R.string.mute_all_under_speed_limit_subtitle),
            checked = settings.muteAllAlertsUnderSpeedLimit,
            onCheckedChange = { enabled ->
                guardPassengerEdit {
                    viewModel.saveSettings(settings.copy(muteAllAlertsUnderSpeedLimit = enabled))
                }
            },
            testTag = "toggle_mute_all_under_speed_limit"
        )
        HorizontalDivider(thickness = 1.dp, color = colors.divider)
        ToggleSettingRow(
            icon = Icons.Default.Tune,
            title = "Silent Low-Level Alerts (Visual Only)",
            subtitle = "Show 1–2 bar radar hits & non-police road hazards with no voice or beep",
            checked = settings.silentLowLevelAlerts,
            onCheckedChange = { enabled ->
                guardPassengerEdit {
                    viewModel.saveSettings(settings.copy(silentLowLevelAlerts = enabled))
                }
            },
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
                    guardPassengerEdit {
                        viewModel.saveSettings(
                            settings.copy(silentXBandAlerts = !settings.silentXBandAlerts)
                        )
                    }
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
                    guardPassengerEdit {
                        viewModel.saveSettings(
                            settings.copy(silentKBandAlerts = !settings.silentKBandAlerts)
                        )
                    }
                },
                label = { Text("Mute K-Band") },
                colors = settingsThemeFilterChipColors(),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("chip_silent_k_band")
            )
        }

        // Sub-Accordion 6: Auto-Mute Delays & Tones
        SettingsSubAccordionCard(
            title = "Auto-Mute Delays & Tones",
            subtitle = autoMuteTonesSummary,
            icon = Icons.AutoMirrored.Filled.VolumeOff,
            expanded = autoMuteTonesExpanded,
            onToggleExpanded = { autoMuteTonesExpanded = !autoMuteTonesExpanded },
            testTag = "settings_sub_accordion_auto_mute_tones"
        ) {
            if (uiPolicy.showGranularAudioSlidersAndPreviews) {
                key(lockedSliderBounceKey) {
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
                            guardPassengerSliderEdit {
                                viewModel.saveSettings(
                                    settings.copy(
                                        xKAutoMuteDelaySec = v.roundToInt().coerceIn(0, 20)
                                    )
                                )
                            }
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
                            guardPassengerSliderEdit {
                                viewModel.saveSettings(
                                    settings.copy(
                                        kaMrcdOtherAutoMuteDelaySec = v.roundToInt().coerceIn(0, 20)
                                    )
                                )
                            }
                        },
                        testTag = "slider_auto_mute_ka_other"
                    )
                }
                Text(
                    text = stringResource(R.string.auto_mute_split_caption),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textSecondary
                )
            } else {
                val currentAutoMutePair =
                    settings.xKAutoMuteDelaySec to settings.kaMrcdOtherAutoMuteDelaySec
                val standardAutoMuteDefaultPair =
                    DriverModeSilo.DEFAULT_STANDARD_XK_AUTO_MUTE_SEC to
                        DriverModeSilo.DEFAULT_STANDARD_KA_AUTO_MUTE_SEC
                val retainedCustomPair = if (
                    retainedAutoMuteXkSec != null && retainedAutoMuteKaSec != null
                ) {
                    retainedAutoMuteXkSec!! to retainedAutoMuteKaSec!!
                } else {
                    null
                }
                val autoMuteToggleState = DriverModeSilo.resolveStandardMasterToggleState(
                    currentValue = currentAutoMutePair,
                    offValue = 0 to 0,
                    standardDefaultValue = standardAutoMuteDefaultPair,
                    isActive = { (xk, ka) -> xk > 0 || ka > 0 }
                )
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
                val standardAutoMuteSubtitle = when {
                    autoMuteToggleState == StandardMasterToggleState.CUSTOM ->
                        "Custom tuning active (${settings.xKAutoMuteDelaySec}s X/K • ${settings.kaMrcdOtherAutoMuteDelaySec}s Ka/Other) — tap to turn off without losing your tuning"
                    autoMuteToggleState == StandardMasterToggleState.OFF && retainedCustomPair != null ->
                        "Off — tap to restore your custom ${retainedCustomPair.first}s X/K • ${retainedCustomPair.second}s Ka/Other tuning"
                    else -> stringResource(
                        R.string.settings_standard_auto_mute_subtitle,
                        activeXkSec,
                        activeKaSec
                    )
                }
                StandardMasterToggleRow(
                    icon = Icons.AutoMirrored.Filled.VolumeOff,
                    title = stringResource(R.string.settings_standard_auto_mute_title),
                    subtitle = standardAutoMuteSubtitle,
                    toggleState = autoMuteToggleState,
                    onToggle = {
                        guardPassengerEdit {
                            val result = DriverModeSilo.cycleStandardMasterToggle(
                                currentValue = currentAutoMutePair,
                                offValue = 0 to 0,
                                standardDefaultValue = standardAutoMuteDefaultPair,
                                retainedCustomValue = retainedCustomPair,
                                isActive = { (xk, ka) -> xk > 0 || ka > 0 }
                            )
                            retainedAutoMuteXkSec = result.retainedCustomValue?.first
                            retainedAutoMuteKaSec = result.retainedCustomValue?.second
                            viewModel.saveSettings(
                                settings.copy(
                                    xKAutoMuteDelaySec = result.nextValue.first,
                                    kaMrcdOtherAutoMuteDelaySec = result.nextValue.second
                                )
                            )
                        }
                    },
                    testTag = "toggle_simplified_auto_mute"
                )
                if (autoMuteToggleState != StandardMasterToggleState.OFF) {
                    key(lockedSliderBounceKey) {
                        SliderSettingRow(
                            title = stringResource(R.string.auto_mute_xk_title),
                            value = activeXkSec.coerceIn(1, 20).toFloat(),
                            valueRange = 1f..20f,
                            steps = 18,
                            valueFormatter = { v -> "${v.roundToInt().coerceIn(1, 20)}s" },
                            onValueCommitted = { v ->
                                guardPassengerSliderEdit {
                                    retainedAutoMuteXkSec = null
                                    retainedAutoMuteKaSec = null
                                    viewModel.saveSettings(
                                        DriverModeSilo.applyStandardAutoMutePrimaryDelay(
                                            settings = settings,
                                            delaySeconds = v.roundToInt().coerceIn(1, 20)
                                        )
                                    )
                                }
                            },
                            testTag = "slider_auto_mute_xk"
                        )
                    }
                }
            }
            HorizontalDivider(thickness = 1.dp, color = colors.divider)
            ToggleSettingRow(
                icon = Icons.Default.AutoAwesome,
                title = "Auto AI Threat Triage",
                subtitle = "Summarize multi-hit R8 bursts into concise voice cues",
                checked = settings.autoAiR8ThreatSummary,
                onCheckedChange = { enabled ->
                    guardPassengerEdit {
                        viewModel.saveSettings(settings.copy(autoAiR8ThreatSummary = enabled))
                    }
                }
            )
            HorizontalDivider(thickness = 1.dp, color = colors.divider)
            ToggleSettingRow(
                icon = Icons.AutoMirrored.Filled.VolumeUp,
                title = stringResource(R.string.band_tones_title),
                subtitle = "Play distinct synthesized tone before concise TTS cue",
                checked = settings.alertTonesEnabled,
                onCheckedChange = { enabled ->
                    guardPassengerEdit {
                        viewModel.saveSettings(settings.copy(alertTonesEnabled = enabled))
                    }
                },
                testTag = "toggle_alert_tones"
            )
            ToggleSettingRow(
                icon = Icons.Default.GraphicEq,
                title = stringResource(R.string.geiger_ticks_title),
                subtitle = "Scale pulse cadence up as Uniden signal bars increase",
                checked = settings.geigerTicksEnabled,
                onCheckedChange = { enabled ->
                    guardPassengerEdit {
                        viewModel.saveSettings(settings.copy(geigerTicksEnabled = enabled))
                    }
                },
                testTag = "toggle_geiger_ticks"
            )
            ToggleSettingRow(
                icon = Icons.Default.GraphicEq,
                title = "Duck Music on Alert Tones",
                subtitle = "Lower music during band tones and active Geiger ticking (off = mix over music)",
                checked = settings.duckMusicOnAlertTones,
                onCheckedChange = { enabled ->
                    guardPassengerEdit {
                        viewModel.saveSettings(settings.copy(duckMusicOnAlertTones = enabled))
                    }
                },
                testTag = "toggle_duck_music_alert_tones"
            )
            HorizontalDivider(thickness = 1.dp, color = colors.divider)
            ToggleSettingRow(
                icon = Icons.AutoMirrored.Filled.VolumeOff,
                title = stringResource(R.string.volume_key_quick_mute_title),
                subtitle = stringResource(R.string.volume_key_quick_mute_subtitle),
                checked = settings.volumeKeyQuickMuteEnabled,
                onCheckedChange = { enabled ->
                    guardPassengerEdit {
                        viewModel.saveSettings(settings.copy(volumeKeyQuickMuteEnabled = enabled))
                    }
                },
                testTag = "toggle_volume_key_quick_mute"
            )
        }

        // Sub-Accordion 7: Test Alert & Ducking Audio
        SettingsSubAccordionCard(
            title = "Test Alert & Ducking Audio",
            subtitle = testAudioSummary,
            icon = Icons.AutoMirrored.Filled.VolumeUp,
            expanded = testAudioExpanded,
            onToggleExpanded = { testAudioExpanded = !testAudioExpanded },
            testTag = "settings_sub_accordion_test_audio"
        ) {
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
                Spacer(modifier = Modifier.height(4.dp))
            }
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
}
