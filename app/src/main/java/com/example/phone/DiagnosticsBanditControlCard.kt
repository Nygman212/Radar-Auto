package com.example.phone

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.FlashOn
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.NightsStay
import androidx.compose.material.icons.filled.Radio
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.WbSunny
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.overlays.BanditAvatarRenderState
import com.example.overlays.BanditVehicleAvatarRenderer
import com.example.state.AmbientWeatherSnapshot
import com.example.state.BanditModePreferences
import com.example.state.MysteryAnimationFrame
import com.example.state.RadarAppState
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.MonoFontFamily
import com.example.ui.theme.RadarAmber
import com.example.ui.theme.RadarAmberDim
import com.example.ui.theme.RadarTheme
import com.example.ui.theme.TextSecondary
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

private val BanditPreviewAsphaltDark = Color(0xFF0A0D13)
private val BanditPreviewAsphaltMid = Color(0xFF141923)
private val BanditMetallicGoldColor = Color(0xFFD4AF37)

/**
 * Hardcoded pool of 15 trademark-safe CB-radio / road-movie quips displayed in the
 * top CH 19 status banner when Bandit Mode is enabled. Excluded from "Copy Full System Snapshot".
 */
val DIAGNOSTICS_CH19_QUIPS: List<String> = listOf(
    "Breaker 1-9, you got your ears on? Telemetry nominal.",
    "Eastbound and down. All sensors green.",
    "Smokey's got his ears on. Stay sharp.",
    "Keep the shiny side up and the greasy side down.",
    "We got a clear ten-twenty ahead. Hammer down.",
    "Mercy sakes alive, looks like we got us a clean corridor.",
    "10-4 good buddy, radar sweep locked and loaded.",
    "Watch for county mounties in the median strip.",
    "Bear in the air reported on the far side of the loop.",
    "Nothing but green lights and clean asphalt on Channel 19.",
    "Plain wrapper clocked near the mile marker—ease off the throttle.",
    "Put the pedal to the metal, all five bands scanning clean.",
    "Front door is clear, back door is covered. Roll on.",
    "Static's low and the antenna's tuned—10-2 loud and clear.",
    "Long way to go and a short time to get there. Stay frosty."
)

/**
 * Glowing amber `CH 19` badge paired with a single-line monospace tap-to-cycle quip banner
 * rendered at the top of `DiagnosticsScreen.kt` when Bandit Mode is ON.
 */
@Composable
fun DiagnosticsCh19StatusBanner(
    quipIndex: Int,
    onAdvanceQuip: () -> Unit,
    modifier: Modifier = Modifier
) {
    if (com.example.BuildConfig.IS_PLAY_STORE) return
    val colors = RadarTheme.colors
    val safeQuips = DIAGNOSTICS_CH19_QUIPS
    val activeQuip = safeQuips[quipIndex.mod(safeQuips.size)]
    val tapCd = stringResource(R.string.diagnostics_bandit_quip_tap_cd)
    val quipTextColor = if (colors.isDark) Color(0xFFFDE68A) else Color(0xFF92400E)

    Surface(
        color = if (colors.isDark) RadarAmberDim.copy(alpha = 0.32f) else RadarAmber.copy(alpha = 0.14f),
        border = BorderStroke(colors.cardBorderWidth, if (colors.isBanditMode) colors.outline else RadarAmber.copy(alpha = 0.85f)),
        shape = RoundedCornerShape(14.dp),
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onAdvanceQuip)
            .semantics { contentDescription = tapCd }
            .testTag("diagnostics_ch19_status_banner")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    Brush.horizontalGradient(
                        colors = listOf(
                            RadarAmber.copy(alpha = 0.22f),
                            Color.Transparent
                        )
                    )
                )
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Surface(
                color = RadarAmber,
                shape = RoundedCornerShape(8.dp),
                shadowElevation = 6.dp,
                modifier = Modifier.testTag("diagnostics_ch19_badge")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Radio,
                        contentDescription = null,
                        tint = Color(0xFF0F172A),
                        modifier = Modifier.size(13.dp)
                    )
                    Text(
                        text = stringResource(R.string.diagnostics_bandit_ch19_badge),
                        fontFamily = MonoFontFamily,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.ExtraBold,
                        color = Color(0xFF0F172A),
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }

            Text(
                text = activeQuip,
                fontFamily = MonoFontFamily,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = quipTextColor,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    .testTag("diagnostics_ch19_quip_text")
            )
        }
    }
}

/**
 * Compact "Channel 19 / Bandit Mode" control card near the top of `DiagnosticsScreen.kt`
 * (just below "Diagnostics Menu Active"). Responsive across folded (< 600dp) and unfolded (>= 600dp) panes.
 */
@Composable
fun DiagnosticsChannel19BanditCard(
    banditPreferences: BanditModePreferences,
    onToggleBanditMode: (Boolean) -> Unit,
    onToggleBanditCarAvatar: (Boolean) -> Unit,
    onToggleBanditAlertFlashes: (Boolean) -> Unit,
    onToggleBanditVoicePrompts: (Boolean) -> Unit,
    onToggleBanditRogerBeep: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    onTestCbAudio: (() -> Unit)? = {},
    isTestCbAudioEnabled: Boolean = banditPreferences.banditModeEnabled &&
        banditPreferences.banditVoicePromptsEnabled
) {
    if (com.example.BuildConfig.IS_PLAY_STORE) return
    val colors = RadarTheme.colors
    val isMasterOn = banditPreferences.banditModeEnabled
    val primaryTextColor = if (colors.isDark) Color(0xFFF1F5F9) else Color(0xFF0F172A)
    val secondaryTextColor = if (colors.isDark) TextSecondary else Color(0xFF475569)

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        border = BorderStroke(
            width = if (isMasterOn) 2.5.dp else 1.dp,
            color = if (isMasterOn) colors.outline else ElectricCyan.copy(alpha = 0.45f)
        ),
        shape = RoundedCornerShape(16.dp),
        modifier = modifier
            .fillMaxWidth()
            .testTag("diagnostics_bandit_mode_card")
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Card Header Row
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
                        imageVector = Icons.Default.Radio,
                        contentDescription = null,
                        tint = if (isMasterOn) RadarAmber else ElectricCyan,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = stringResource(R.string.diagnostics_bandit_card_title),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = if (isMasterOn) RadarAmber else ElectricCyan,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Surface(
                    color = if (isMasterOn) RadarAmber else colors.cardElevated,
                    shape = RoundedCornerShape(6.dp),
                    modifier = Modifier.testTag("diagnostics_bandit_mode_status_chip")
                ) {
                    Text(
                        text = stringResource(
                            if (isMasterOn) {
                                R.string.diagnostics_bandit_badge_on
                            } else {
                                R.string.diagnostics_bandit_badge_off
                            }
                        ),
                        fontFamily = MonoFontFamily,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (isMasterOn) Color(0xFF0F172A) else secondaryTextColor,
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
                    )
                }
            }

            // Master Switch Row: Bandit Mode (OFF by default)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .toggleable(
                        value = isMasterOn,
                        role = Role.Switch,
                        onValueChange = onToggleBanditMode
                    )
                    .padding(vertical = 4.dp)
                    .testTag("diagnostics_bandit_mode_toggle"),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = stringResource(R.string.diagnostics_bandit_master_title),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = primaryTextColor
                    )
                    Text(
                        text = stringResource(
                            if (isMasterOn) {
                                R.string.diagnostics_bandit_master_subtitle_on
                            } else {
                                R.string.diagnostics_bandit_master_subtitle_off
                            }
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (isMasterOn) RadarAmber else secondaryTextColor
                    )
                }
                Switch(
                    checked = isMasterOn,
                    onCheckedChange = null,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = Color(0xFF0F172A),
                        checkedTrackColor = RadarAmber,
                        checkedBorderColor = RadarAmber
                    ),
                    modifier = Modifier.testTag("diagnostics_bandit_mode_switch")
                )
            }

            // Expandable 4 Sub-Toggles + "Test CB Audio" Placeholder Button Slot when Bandit Mode is ON
            AnimatedVisibility(
                visible = isMasterOn,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut()
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    HorizontalDivider(color = colors.divider.copy(alpha = 0.45f))

                    val isCarAvatarOn = banditPreferences.banditCarAvatarEnabled
                    val isVoicePromptsOn = banditPreferences.banditVoicePromptsEnabled
                    val ambientWeather by RadarAppState.ambientWeather.collectAsStateWithLifecycle()

                    BanditLiveMiniPreviewCard(
                        banditModeEnabled = isMasterOn,
                        banditCarAvatarEnabled = isCarAvatarOn,
                        ambientWeather = ambientWeather
                    )

                    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                        val isWideLayout = maxWidth >= 600.dp
                        if (isWideLayout) {
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    verticalAlignment = Alignment.Top
                                ) {
                                    BanditSubToggleRow(
                                        icon = Icons.Default.DirectionsCar,
                                        title = stringResource(R.string.diagnostics_bandit_car_avatar_title),
                                        subtitle = stringResource(R.string.diagnostics_bandit_car_avatar_subtitle),
                                        checked = isCarAvatarOn,
                                        enabled = true,
                                        onCheckedChange = onToggleBanditCarAvatar,
                                        rowTestTag = "diagnostics_bandit_car_avatar_toggle",
                                        switchTestTag = "diagnostics_bandit_car_avatar_switch",
                                        modifier = Modifier.weight(1f)
                                    )
                                    BanditSubToggleRow(
                                        icon = Icons.Default.FlashOn,
                                        title = stringResource(R.string.diagnostics_bandit_alert_flashes_title),
                                        subtitle = stringResource(
                                            if (isCarAvatarOn) {
                                                R.string.diagnostics_bandit_alert_flashes_subtitle
                                            } else {
                                                R.string.diagnostics_bandit_alert_flashes_disabled_subtitle
                                            }
                                        ),
                                        checked = banditPreferences.banditAlertFlashesEnabled,
                                        enabled = isCarAvatarOn,
                                        onCheckedChange = onToggleBanditAlertFlashes,
                                        rowTestTag = "diagnostics_bandit_alert_flashes_toggle",
                                        switchTestTag = "diagnostics_bandit_alert_flashes_switch",
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    verticalAlignment = Alignment.Top
                                ) {
                                    BanditSubToggleRow(
                                        icon = Icons.Default.RecordVoiceOver,
                                        title = stringResource(R.string.diagnostics_bandit_voice_prompts_title),
                                        subtitle = stringResource(R.string.diagnostics_bandit_voice_prompts_subtitle),
                                        checked = isVoicePromptsOn,
                                        enabled = true,
                                        onCheckedChange = onToggleBanditVoicePrompts,
                                        rowTestTag = "diagnostics_bandit_voice_prompts_toggle",
                                        switchTestTag = "diagnostics_bandit_voice_prompts_switch",
                                        modifier = Modifier.weight(1f)
                                    )
                                    BanditSubToggleRow(
                                        icon = Icons.Default.GraphicEq,
                                        title = stringResource(R.string.diagnostics_bandit_roger_beep_title),
                                        subtitle = stringResource(
                                            if (isVoicePromptsOn) {
                                                R.string.diagnostics_bandit_roger_beep_subtitle
                                            } else {
                                                R.string.diagnostics_bandit_roger_beep_disabled_subtitle
                                            }
                                        ),
                                        checked = banditPreferences.banditRogerBeepEnabled,
                                        enabled = isVoicePromptsOn,
                                        onCheckedChange = onToggleBanditRogerBeep,
                                        rowTestTag = "diagnostics_bandit_roger_beep_toggle",
                                        switchTestTag = "diagnostics_bandit_roger_beep_switch",
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            }
                        } else {
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                BanditSubToggleRow(
                                    icon = Icons.Default.DirectionsCar,
                                    title = stringResource(R.string.diagnostics_bandit_car_avatar_title),
                                    subtitle = stringResource(R.string.diagnostics_bandit_car_avatar_subtitle),
                                    checked = isCarAvatarOn,
                                    enabled = true,
                                    onCheckedChange = onToggleBanditCarAvatar,
                                    rowTestTag = "diagnostics_bandit_car_avatar_toggle",
                                    switchTestTag = "diagnostics_bandit_car_avatar_switch"
                                )
                                BanditSubToggleRow(
                                    icon = Icons.Default.FlashOn,
                                    title = stringResource(R.string.diagnostics_bandit_alert_flashes_title),
                                    subtitle = stringResource(
                                        if (isCarAvatarOn) {
                                            R.string.diagnostics_bandit_alert_flashes_subtitle
                                        } else {
                                            R.string.diagnostics_bandit_alert_flashes_disabled_subtitle
                                        }
                                    ),
                                    checked = banditPreferences.banditAlertFlashesEnabled,
                                    enabled = isCarAvatarOn,
                                    onCheckedChange = onToggleBanditAlertFlashes,
                                    rowTestTag = "diagnostics_bandit_alert_flashes_toggle",
                                    switchTestTag = "diagnostics_bandit_alert_flashes_switch"
                                )
                                BanditSubToggleRow(
                                    icon = Icons.Default.RecordVoiceOver,
                                    title = stringResource(R.string.diagnostics_bandit_voice_prompts_title),
                                    subtitle = stringResource(R.string.diagnostics_bandit_voice_prompts_subtitle),
                                    checked = isVoicePromptsOn,
                                    enabled = true,
                                    onCheckedChange = onToggleBanditVoicePrompts,
                                    rowTestTag = "diagnostics_bandit_voice_prompts_toggle",
                                    switchTestTag = "diagnostics_bandit_voice_prompts_switch"
                                )
                                BanditSubToggleRow(
                                    icon = Icons.Default.GraphicEq,
                                    title = stringResource(R.string.diagnostics_bandit_roger_beep_title),
                                    subtitle = stringResource(
                                        if (isVoicePromptsOn) {
                                            R.string.diagnostics_bandit_roger_beep_subtitle
                                        } else {
                                            R.string.diagnostics_bandit_roger_beep_disabled_subtitle
                                        }
                                    ),
                                    checked = banditPreferences.banditRogerBeepEnabled,
                                    enabled = isVoicePromptsOn,
                                    onCheckedChange = onToggleBanditRogerBeep,
                                    rowTestTag = "diagnostics_bandit_roger_beep_toggle",
                                    switchTestTag = "diagnostics_bandit_roger_beep_switch"
                                )
                            }
                        }
                    }

                    // Live "Test CB Audio" button (plays sample CB roger beep + Channel 19 callout)
                    val buttonEnabled = isTestCbAudioEnabled && onTestCbAudio != null
                    OutlinedButton(
                        onClick = { onTestCbAudio?.invoke() },
                        enabled = buttonEnabled,
                        border = BorderStroke(
                            width = 1.dp,
                            color = if (buttonEnabled) RadarAmber.copy(alpha = 0.75f) else colors.outline.copy(alpha = 0.35f)
                        ),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("diagnostics_bandit_test_cb_audio_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.VolumeUp,
                            contentDescription = null,
                            tint = if (buttonEnabled) RadarAmber else secondaryTextColor,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.diagnostics_bandit_test_cb_audio_button),
                            color = if (buttonEnabled) RadarAmber else secondaryTextColor,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.labelMedium
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun BanditSubToggleRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    rowTestTag: String,
    switchTestTag: String,
    modifier: Modifier = Modifier
) {
    val colors = RadarTheme.colors
    val primaryTextColor = if (colors.isDark) Color(0xFFF1F5F9) else Color(0xFF0F172A)
    val secondaryTextColor = if (colors.isDark) TextSecondary else Color(0xFF475569)

    Surface(
        color = colors.cardElevated.copy(alpha = if (enabled) 0.7f else 0.35f),
        border = BorderStroke(
            width = 1.dp,
            color = if (enabled && checked) RadarAmber.copy(alpha = 0.55f) else colors.outline.copy(alpha = 0.5f)
        ),
        shape = RoundedCornerShape(12.dp),
        modifier = modifier
            .fillMaxWidth()
            .alpha(if (enabled) 1f else 0.5f)
            .clip(RoundedCornerShape(12.dp))
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                onValueChange = onCheckedChange
            )
            .testTag(rowTestTag)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = if (enabled && checked) RadarAmber else secondaryTextColor,
                    modifier = Modifier.size(17.dp)
                )
                Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = primaryTextColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        fontSize = 11.sp,
                        lineHeight = 14.sp,
                        color = secondaryTextColor,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Box(
                contentAlignment = Alignment.Center
            ) {
                Switch(
                    checked = checked,
                    onCheckedChange = null,
                    enabled = enabled,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = Color(0xFF0F172A),
                        checkedTrackColor = RadarAmber,
                        checkedBorderColor = RadarAmber
                    ),
                    modifier = Modifier.testTag(switchTestTag)
                )
            }
        }
    }
}

/**
 * Compact dark-asphalt live mini-preview card for the 1977 "Bandit" fastback coupe inside
 * [DiagnosticsChannel19BanditCard] when Bandit Mode is ON.
 *
 * Ephemeral Preview Discipline:
 * - Never mutates DataStore preferences or Garage [com.example.state.VehicleProfile] storage.
 * - Defaults to Daytime DRL (`Headlights OFF`, taillights lit) so the gold hood crest and
 *   shaker scoop stay unobstructed.
 * - `Preview T-Tops Off` temporarily removes the smoked-glass panels (keeping the center
 *   black-and-gold T-bar spine intact) regardless of live ambient weather.
 * - `Test Alert Flash` animates the ~2.5 Hz alternating high-beam and amber CB alert flashes,
 *   forcing `alertFlashesAllowed = true` strictly for this preview even when the active car's
 *   `Alert Perimeter Halo` is `Off`.
 * - Resets cleanly on screen exit or when Bandit Mode is turned OFF.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BanditLiveMiniPreviewCard(
    banditModeEnabled: Boolean,
    banditCarAvatarEnabled: Boolean,
    ambientWeather: AmbientWeatherSnapshot?,
    modifier: Modifier = Modifier
) {
    var previewHeadlightsOn by remember(banditModeEnabled) { mutableStateOf(false) }
    var previewTTopsOff by remember(banditModeEnabled) { mutableStateOf(false) }
    var previewAlertFlashActive by remember(banditModeEnabled) { mutableStateOf(false) }
    var previewFlashTick by remember(banditModeEnabled) { mutableIntStateOf(0) }

    DisposableEffect(banditModeEnabled) {
        onDispose {
            previewHeadlightsOn = false
            previewTTopsOff = false
            previewAlertFlashActive = false
            previewFlashTick = 0
        }
    }

    LaunchedEffect(banditModeEnabled, previewAlertFlashActive) {
        if (!banditModeEnabled || !previewAlertFlashActive) {
            previewFlashTick = 0
        } else {
            while (banditModeEnabled && previewAlertFlashActive) {
                delay(BanditAvatarRenderState.PREVIEW_FLASH_HALF_CYCLE_MS)
                previewFlashTick = (previewFlashTick + 1) % MysteryAnimationFrame.PHASE_STEP_COUNT
            }
        }
    }

    val previewBanditState = remember(
        banditModeEnabled,
        ambientWeather,
        previewTTopsOff,
        previewAlertFlashActive,
        previewFlashTick
    ) {
        BanditAvatarRenderState.resolve(
            banditModeEnabled = banditModeEnabled,
            banditCarAvatarEnabled = true,
            banditAlertFlashesEnabled = previewAlertFlashActive,
            weather = ambientWeather,
            hasLiveBogeyOrPoliceAlert = previewAlertFlashActive,
            rawPhaseTick = previewFlashTick,
            alertFlashesAllowed = true,
            tTopsOpenOverride = if (previewTTopsOff) true else null,
            ignoreCarAvatarToggle = true,
            forceAlertFlashesAllowed = previewAlertFlashActive
        )
    }

    val borderColor = if (banditCarAvatarEnabled) {
        BanditMetallicGoldColor
    } else {
        BanditMetallicGoldColor.copy(alpha = 0.45f)
    }

    val dayStateLabel = stringResource(R.string.diagnostics_bandit_preview_state_day)
    val nightStateLabel = stringResource(R.string.diagnostics_bandit_preview_state_night)
    val tTopsOpenLabel = stringResource(R.string.diagnostics_bandit_preview_state_ttops_open)
    val tTopsClosedLabel = stringResource(R.string.diagnostics_bandit_preview_state_ttops_closed)
    val flashStateLabel = stringResource(R.string.diagnostics_bandit_preview_state_flash)

    Surface(
        color = BanditPreviewAsphaltDark,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.3.dp, borderColor),
        modifier = modifier
            .fillMaxWidth()
            .testTag("diagnostics_bandit_live_mini_preview")
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        Brush.horizontalGradient(
                            colors = listOf(
                                BanditPreviewAsphaltDark,
                                BanditPreviewAsphaltMid.copy(alpha = 0.85f),
                                BanditPreviewAsphaltDark
                            )
                        )
                    )
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Dark-asphalt track lane stage with metallic gold kerb accents and vector Bandit coupe
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(88.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(BanditPreviewAsphaltDark)
                        .border(
                            width = 1.dp,
                            color = BanditMetallicGoldColor.copy(
                                alpha = if (banditCarAvatarEnabled) 0.72f else 0.30f
                            ),
                            shape = RoundedCornerShape(10.dp)
                        )
                ) {
                    Canvas(
                        modifier = Modifier
                            .fillMaxSize()
                            .alpha(if (banditCarAvatarEnabled) 1f else 0.42f)
                            .testTag("diagnostics_bandit_preview_canvas")
                    ) {
                        val kerbWidth = 3.5.dp.toPx()
                        val stripeCount = 6
                        val stripeHeight = size.height / stripeCount
                        for (i in 0 until stripeCount) {
                            val stripeColor = if (i % 2 == 0) {
                                BanditMetallicGoldColor
                            } else {
                                Color(0xFF334155)
                            }
                            drawRect(
                                color = stripeColor.copy(alpha = 0.65f),
                                topLeft = Offset(0f, i * stripeHeight),
                                size = Size(kerbWidth, stripeHeight)
                            )
                            drawRect(
                                color = stripeColor.copy(alpha = 0.65f),
                                topLeft = Offset(size.width - kerbWidth, i * stripeHeight),
                                size = Size(kerbWidth, stripeHeight)
                            )
                        }

                        val dstSize = (size.minDimension * 0.90f).roundToInt().coerceAtLeast(36)
                        val offsetPx = (size.minDimension - dstSize) * 0.5f
                        drawIntoCanvas { canvas ->
                            canvas.save()
                            canvas.translate(offsetPx, offsetPx)
                            BanditVehicleAvatarRenderer.drawBanditTTopCoupe(
                                canvas = canvas.nativeCanvas,
                                w = dstSize.toFloat(),
                                h = dstSize.toFloat(),
                                cx = dstSize * 0.5f,
                                size = dstSize,
                                headlightsOn = previewHeadlightsOn,
                                banditState = previewBanditState,
                                isDeadReckoning = false,
                                tTopsOpenOverride = previewBanditState.tTopsOpen,
                                alertFlashPhaseOverride = previewBanditState.alertFlashPhase
                            )
                            canvas.restore()
                        }
                    }
                }

                // Bandit Coupe Metadata & Ephemeral Preview Status Readout
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .alpha(if (banditCarAvatarEnabled) 1f else 0.6f),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Surface(
                            color = BanditMetallicGoldColor.copy(alpha = 0.20f),
                            shape = RoundedCornerShape(6.dp),
                            border = BorderStroke(1.dp, BanditMetallicGoldColor.copy(alpha = 0.78f))
                        ) {
                            Text(
                                text = stringResource(R.string.diagnostics_bandit_preview_badge),
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = MonoFontFamily,
                                fontWeight = FontWeight.Bold,
                                color = BanditMetallicGoldColor,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                        Text(
                            text = stringResource(R.string.diagnostics_bandit_preview_title),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Text(
                        text = stringResource(R.string.diagnostics_bandit_preview_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.SemiBold,
                        color = Color(0xFFE2E8F0),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("diagnostics_bandit_preview_subtitle")
                    )
                    Text(
                        text = buildString {
                            append(if (previewHeadlightsOn) nightStateLabel else dayStateLabel)
                            append(" • ")
                            append(if (previewBanditState.tTopsOpen) tTopsOpenLabel else tTopsClosedLabel)
                            if (previewAlertFlashActive) {
                                append(" • ")
                                append(flashStateLabel)
                            }
                        },
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = MonoFontFamily,
                        color = Color(0xFF94A3B8),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("diagnostics_bandit_preview_state_caption")
                    )
                }
            }

            // Ephemeral Preview-Only Chips Row
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .background(BanditPreviewAsphaltMid.copy(alpha = 0.72f))
                    .padding(horizontal = 12.dp, vertical = 8.dp)
                    .testTag("diagnostics_bandit_preview_chips_row")
            ) {
                BanditEphemeralPreviewChip(
                    label = if (previewHeadlightsOn) {
                        stringResource(R.string.theme_preview_chip_headlights_night)
                    } else {
                        stringResource(R.string.theme_preview_chip_headlights_day)
                    },
                    icon = if (previewHeadlightsOn) Icons.Default.NightsStay else Icons.Default.LightMode,
                    isActive = previewHeadlightsOn,
                    onClick = { previewHeadlightsOn = !previewHeadlightsOn },
                    testTag = "diagnostics_bandit_preview_headlights_chip"
                )

                BanditEphemeralPreviewChip(
                    label = stringResource(R.string.diagnostics_bandit_preview_chip_ttops_off),
                    icon = Icons.Default.WbSunny,
                    isActive = previewTTopsOff,
                    onClick = { previewTTopsOff = !previewTTopsOff },
                    testTag = "diagnostics_bandit_preview_ttops_chip"
                )

                BanditEphemeralPreviewChip(
                    label = stringResource(R.string.theme_preview_chip_test_flash),
                    icon = Icons.Default.FlashOn,
                    isActive = previewAlertFlashActive,
                    onClick = { previewAlertFlashActive = !previewAlertFlashActive },
                    testTag = "diagnostics_bandit_preview_alert_flash_chip"
                )
            }

            if (!banditCarAvatarEnabled) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(BanditMetallicGoldColor.copy(alpha = 0.14f))
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                        .testTag("diagnostics_bandit_preview_avatar_off_caption")
                ) {
                    Text(
                        text = stringResource(R.string.diagnostics_bandit_preview_avatar_off),
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = MonoFontFamily,
                        color = Color(0xFFFDE68A),
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }
    }
}

@Composable
private fun BanditEphemeralPreviewChip(
    label: String,
    icon: ImageVector,
    isActive: Boolean,
    onClick: () -> Unit,
    testTag: String
) {
    val containerColor = if (isActive) {
        BanditMetallicGoldColor.copy(alpha = 0.22f)
    } else {
        Color(0xFF0F172A).copy(alpha = 0.78f)
    }
    val borderColor = if (isActive) {
        BanditMetallicGoldColor
    } else {
        Color(0xFF475569).copy(alpha = 0.72f)
    }
    val contentColor = if (isActive) {
        BanditMetallicGoldColor
    } else {
        Color(0xFFE2E8F0)
    }

    Surface(
        color = containerColor,
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(if (isActive) 1.4.dp else 1.dp, borderColor),
        modifier = Modifier
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable(role = Role.Checkbox, onClick = onClick)
            .testTag(testTag)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = contentColor,
                modifier = Modifier.size(16.dp)
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = if (isActive) FontWeight.Bold else FontWeight.SemiBold,
                color = contentColor,
                maxLines = 1
            )
        }
    }
}
