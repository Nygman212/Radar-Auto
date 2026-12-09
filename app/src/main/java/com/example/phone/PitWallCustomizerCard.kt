package com.example.phone

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.FlashOn
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.NightlightRound
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.SportsMotorsports
import androidx.compose.material.icons.filled.WaterDrop
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.overlays.PitWallVehicleAvatarRenderer
import com.example.state.HeadlightTemp
import com.example.state.RadarAppState
import com.example.theme.PitWallLivery
import com.example.theme.PitWallPreferences
import com.example.theme.PitWallRaceClass
import com.example.ui.theme.MonoFontFamily
import com.example.ui.theme.RadarTheme
import kotlin.math.roundToInt

private val PitWallRacingRed = Color(0xFFE10600)
private val PitWallAsphaltDark = Color(0xFF0A0D13)
private val PitWallAsphaltMid = Color(0xFF141923)

/**
 * Ephemeral Pit Wall race-car customizer card rendered inline inside the top-of-Garage
 * Theme Engine card ONLY when `driverMode == DriverMode.ENTHUSIAST` and the active theme is
 * the built-in `Pit Wall` theme (with Bandit Mode off).
 *
 * Strictly isolated from persisted Garage [com.example.state.VehicleProfile] records.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PitWallCustomizerCard(
    viewModel: RadarHudViewModel,
    modifier: Modifier = Modifier
) {
    val colors = RadarTheme.colors
    val pitWallPrefs by viewModel.pitWallPreferences.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val ambientWeather by viewModel.ambientWeather.collectAsStateWithLifecycle()
    val currentSpeedMph by viewModel.currentSpeedMph.collectAsStateWithLifecycle()
    val passengerOverrideConfirmed by viewModel.passengerOverrideConfirmed.collectAsStateWithLifecycle()

    val normalizedPrefs = remember(pitWallPrefs) { pitWallPrefs.normalized() }
    val avatarEnabled = normalizedPrefs.pitWallCarAvatarEnabled
    val activeClass = normalizedPrefs.pitWallRaceClass
    val activeLiveryIndex = normalizedPrefs.clampedLiveryIndex
    val activeLivery = normalizedPrefs.activeLivery
    val effectiveCarNumber = normalizedPrefs.effectiveCarNumber
    val customCarNumber = normalizedPrefs.sanitizedCustomCarNumber
    val hasCustomNumber = customCarNumber.isNotEmpty()

    val isMovingAboveLockSpeed = currentSpeedMph > RadarAppState.PASSENGER_LOCK_SPEED_THRESHOLD_MPH
    val isMotionLocked = isMovingAboveLockSpeed && !passengerOverrideConfirmed
    val areAvatarPickersEnabled = avatarEnabled && !isMotionLocked
    val isParkedForRadioTest = currentSpeedMph < 3.0

    var showPassengerConfirmDialog by rememberSaveable { mutableStateOf(false) }

    val borderColor = if (avatarEnabled) {
        PitWallRacingRed.copy(alpha = 0.72f)
    } else {
        colors.outline.copy(alpha = 0.65f)
    }

    Surface(
        color = colors.cardElevated.copy(alpha = 0.86f),
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.2.dp, borderColor),
        modifier = modifier
            .fillMaxWidth()
            .testTag("pit_wall_customizer_card")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Card Header: Pit Wall Race Package + EPHEMERAL pill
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
                        imageVector = Icons.Default.SportsMotorsports,
                        contentDescription = null,
                        tint = PitWallRacingRed,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = stringResource(R.string.pit_wall_customizer_title),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Surface(
                    color = PitWallRacingRed.copy(alpha = 0.16f),
                    shape = RoundedCornerShape(6.dp),
                    border = BorderStroke(1.dp, PitWallRacingRed.copy(alpha = 0.65f))
                ) {
                    Text(
                        text = stringResource(R.string.pit_wall_customizer_badge),
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = MonoFontFamily,
                        fontWeight = FontWeight.Bold,
                        color = PitWallRacingRed,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }
            }

            // Motion Safeguard Banner (> 5 mph "I'm a Passenger" lock)
            if (isMovingAboveLockSpeed) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = if (isMotionLocked) {
                        colors.warningAccent.copy(alpha = 0.14f)
                    } else {
                        colors.successAccent.copy(alpha = 0.14f)
                    },
                    border = BorderStroke(
                        1.dp,
                        if (isMotionLocked) colors.warningAccent else colors.successAccent
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("pit_wall_motion_safeguard_banner")
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Lock,
                                contentDescription = null,
                                tint = if (isMotionLocked) colors.warningAccent else colors.successAccent,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = if (isMotionLocked) {
                                    stringResource(R.string.settings_driver_mode_motion_locked)
                                } else {
                                    stringResource(R.string.settings_driver_mode_passenger_override_active)
                                },
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.textPrimary
                            )
                        }
                        if (isMotionLocked) {
                            TextButton(
                                onClick = { showPassengerConfirmDialog = true },
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("pit_wall_passenger_confirm_button")
                            ) {
                                Text(
                                    text = stringResource(R.string.garage_passenger_confirm_button),
                                    fontWeight = FontWeight.Bold,
                                    color = colors.warningAccent
                                )
                            }
                        } else if (passengerOverrideConfirmed) {
                            TextButton(
                                onClick = { viewModel.clearPassengerOverride() },
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("pit_wall_passenger_relock_button")
                            ) {
                                Text(
                                    text = stringResource(R.string.garage_passenger_relock_button),
                                    fontWeight = FontWeight.SemiBold,
                                    color = colors.successAccent
                                )
                            }
                        }
                    }
                }
            }

            // Live Dark-Asphalt Mini-Preview
            PitWallLiveMiniPreview(
                preferences = normalizedPrefs,
                headlightTemp = settings.headlightTemp,
                isWetTrack = PitWallVehicleAvatarRenderer.isWetTrackActive(ambientWeather),
                avatarEnabled = avatarEnabled
            )

            // Theme Car Avatar Toggle (pitWallCarAvatarEnabled)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 12.dp)
                ) {
                    Text(
                        text = stringResource(R.string.pit_wall_avatar_toggle_title),
                        style = MaterialTheme.typography.titleSmall,
                        color = colors.textPrimary
                    )
                    Text(
                        text = stringResource(R.string.pit_wall_avatar_toggle_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textSecondary
                    )
                }
                Switch(
                    checked = avatarEnabled,
                    onCheckedChange = { enabled ->
                        if (!isMotionLocked) {
                            viewModel.setPitWallCarAvatarEnabled(enabled)
                        }
                    },
                    enabled = !isMotionLocked,
                    modifier = Modifier.testTag("pit_wall_car_avatar_switch")
                )
            }

            HorizontalDivider(thickness = 1.dp, color = colors.divider)

            // 5-Class Selector + Livery Swatch Picker + Custom 1–2 Digit Car Number
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .alpha(if (areAvatarPickersEnabled) 1f else 0.48f),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // 5-Class Selector Chips
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = stringResource(R.string.pit_wall_race_class_label),
                            style = MaterialTheme.typography.labelLarge,
                            color = colors.textPrimary
                        )
                        Text(
                            text = activeClass.displayName,
                            style = MaterialTheme.typography.labelMedium,
                            fontFamily = MonoFontFamily,
                            color = PitWallRacingRed,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("pit_wall_class_selector_row")
                    ) {
                        PitWallRaceClass.entries.forEach { raceClass ->
                            val isSelected = raceClass == activeClass
                            PitWallRaceClassChip(
                                raceClass = raceClass,
                                isSelected = isSelected,
                                enabled = areAvatarPickersEnabled,
                                onClick = { viewModel.setPitWallRaceClass(raceClass) }
                            )
                        }
                    }
                }

                // Curated Livery Swatch Picker for Active Class
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = stringResource(R.string.pit_wall_livery_label),
                            style = MaterialTheme.typography.labelLarge,
                            color = colors.textPrimary
                        )
                        Text(
                            text = "${activeLivery.displayName} • #${activeLivery.defaultNumber}",
                            style = MaterialTheme.typography.labelMedium,
                            fontFamily = MonoFontFamily,
                            color = colors.accent,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("pit_wall_livery_swatch_grid")
                    ) {
                        activeClass.liveries.forEachIndexed { index, livery ->
                            PitWallLiverySwatchChip(
                                index = index,
                                livery = livery,
                                isSelected = index == activeLiveryIndex,
                                enabled = areAvatarPickersEnabled,
                                onClick = { viewModel.setPitWallLiveryIndex(index) }
                            )
                        }
                    }
                }

                // Custom 1–2 Digit Car Number Input + "Default #XX" Reset Chip
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.pit_wall_car_number_label),
                            style = MaterialTheme.typography.labelLarge,
                            color = colors.textPrimary
                        )
                        Text(
                            text = if (hasCustomNumber) {
                                "Custom #$effectiveCarNumber (default #${activeLivery.defaultNumber})"
                            } else {
                                "Using livery default #${activeLivery.defaultNumber}"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.textSecondary
                        )
                    }

                    if (hasCustomNumber) {
                        OutlinedButton(
                            onClick = { viewModel.setPitWallCarNumber("") },
                            enabled = areAvatarPickersEnabled,
                            border = BorderStroke(1.dp, PitWallRacingRed.copy(alpha = 0.65f)),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("pit_wall_car_number_default_reset")
                        ) {
                            Icon(
                                imageVector = Icons.Default.RestartAlt,
                                contentDescription = null,
                                tint = PitWallRacingRed,
                                modifier = Modifier.size(15.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = stringResource(
                                    R.string.pit_wall_car_number_reset_default,
                                    activeLivery.defaultNumber
                                ),
                                style = MaterialTheme.typography.labelMedium,
                                fontFamily = MonoFontFamily,
                                color = PitWallRacingRed
                            )
                        }
                    }

                    OutlinedTextField(
                        value = customCarNumber,
                        onValueChange = { rawInput ->
                            if (areAvatarPickersEnabled) {
                                val digitsOnly = rawInput.filter { it in '0'..'9' }.take(2)
                                viewModel.setPitWallCarNumber(digitsOnly)
                            }
                        },
                        enabled = areAvatarPickersEnabled,
                        singleLine = true,
                        placeholder = {
                            Text(
                                text = activeLivery.defaultNumber,
                                style = TextStyle(
                                    fontFamily = MonoFontFamily,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 15.sp,
                                    textAlign = TextAlign.Center
                                ),
                                color = colors.textMuted,
                                modifier = Modifier.fillMaxWidth()
                            )
                        },
                        textStyle = TextStyle(
                            fontFamily = MonoFontFamily,
                            fontWeight = FontWeight.ExtraBold,
                            fontSize = 16.sp,
                            color = colors.textPrimary,
                            textAlign = TextAlign.Center
                        ),
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Number,
                            imeAction = ImeAction.Done
                        ),
                        shape = RoundedCornerShape(10.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = PitWallRacingRed,
                            unfocusedBorderColor = colors.outline,
                            cursorColor = PitWallRacingRed
                        ),
                        modifier = Modifier
                            .width(84.dp)
                            .heightIn(min = 48.dp)
                            .testTag("pit_wall_car_number_input")
                    )
                }
            }

            HorizontalDivider(thickness = 1.dp, color = colors.divider)

            // Parked "Test Pit Radio" Button (enabled ONLY when speedMph < 3f; shows "Park to test" when moving)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(
                    onClick = { viewModel.testPitRadioSample() },
                    enabled = isParkedForRadioTest,
                    border = BorderStroke(
                        width = 1.dp,
                        color = if (isParkedForRadioTest) {
                            PitWallRacingRed.copy(alpha = 0.8f)
                        } else {
                            colors.outline.copy(alpha = 0.35f)
                        }
                    ),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("pit_wall_test_radio_button")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.VolumeUp,
                        contentDescription = null,
                        tint = if (isParkedForRadioTest) PitWallRacingRed else colors.textMuted,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = stringResource(R.string.pit_wall_test_radio_button),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = if (isParkedForRadioTest) PitWallRacingRed else colors.textMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                if (!isParkedForRadioTest) {
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                        text = stringResource(R.string.pit_wall_test_radio_park_hint),
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = MonoFontFamily,
                        color = colors.warningAccent,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.testTag("pit_wall_test_radio_park_hint")
                    )
                }
            }
        }
    }

    if (showPassengerConfirmDialog) {
        GaragePassengerConfirmDialog(
            onConfirmPassenger = {
                viewModel.confirmPassengerOverride()
                showPassengerConfirmDialog = false
            },
            onDismiss = {
                showPassengerConfirmDialog = false
            }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PitWallLiveMiniPreview(
    preferences: PitWallPreferences,
    headlightTemp: HeadlightTemp,
    isWetTrack: Boolean,
    avatarEnabled: Boolean,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val colors = RadarTheme.colors
    val previewSizePx = remember(density) {
        with(density) { 88.dp.toPx().roundToInt().coerceIn(72, 320) }
    }

    // Ephemeral preview-only states: reset cleanly when leaving Garage or switching away from Pit Wall,
    // and never mutate persisted preferences.
    var previewHeadlightsOn by remember { mutableStateOf(false) }
    var previewWetTrackActive by remember { mutableStateOf(false) }
    var previewAlertFlashActive by remember { mutableStateOf(false) }
    var previewNowMs by remember { mutableLongStateOf(0L) }

    DisposableEffect(Unit) {
        onDispose {
            previewHeadlightsOn = false
            previewWetTrackActive = false
            previewAlertFlashActive = false
        }
    }

    val effectiveWetTrack = isWetTrack || previewWetTrackActive
    val tickerIntervalMs = PitWallVehicleAvatarRenderer.previewRainLightTickerIntervalMs(
        isWetTrackOrPreviewWet = effectiveWetTrack,
        previewAlertFlashActive = previewAlertFlashActive
    )

    LaunchedEffect(tickerIntervalMs) {
        if (tickerIntervalMs == null) {
            previewNowMs = 0L
            return@LaunchedEffect
        }
        previewNowMs = System.currentTimeMillis()
        while (true) {
            delay(tickerIntervalMs)
            previewNowMs = System.currentTimeMillis()
        }
    }

    val previewRawBitmap = remember(
        preferences.pitWallRaceClass,
        preferences.clampedLiveryIndex,
        preferences.effectiveCarNumber,
        headlightTemp,
        previewHeadlightsOn,
        effectiveWetTrack,
        previewAlertFlashActive,
        previewNowMs,
        previewSizePx
    ) {
        PitWallVehicleAvatarRenderer.createWithPixelSize(
            resources = context.resources,
            pixelSize = previewSizePx,
            preferences = preferences,
            headlightsOn = previewHeadlightsOn,
            headlightTemp = headlightTemp,
            isWetTrack = effectiveWetTrack,
            hasActiveBogeyOrGhostTail = previewAlertFlashActive,
            // Force alertFlashesAllowed = true strictly when Test Alert Flash is active so the
            // ~4.0 Hz strobe can be inspected even when the active Garage car's Alert Perimeter Halo is Off.
            alertFlashesAllowed = previewAlertFlashActive,
            isBraking = false,
            compactDpiMode = false,
            normalizePadding = false,
            nowMs = previewNowMs
        ).bitmap
    }
    val previewBitmap = remember(previewRawBitmap) {
        previewRawBitmap.takeIf { !it.isRecycled }?.asImageBitmap()
    }

    val activeLivery = preferences.activeLivery
    val previewBorderColor = if (avatarEnabled) {
        PitWallRacingRed
    } else {
        colors.outline.copy(alpha = 0.55f)
    }

    Surface(
        color = PitWallAsphaltDark,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.3.dp, previewBorderColor),
        modifier = modifier
            .fillMaxWidth()
            .testTag("pit_wall_live_mini_preview")
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        Brush.horizontalGradient(
                            colors = listOf(
                                PitWallAsphaltDark,
                                PitWallAsphaltMid,
                                PitWallAsphaltDark
                            )
                        )
                    )
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Dark-asphalt track lane box with FIA red/white kerbs and top-down vector race car
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(88.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(PitWallAsphaltDark)
                        .border(
                            width = 1.dp,
                            color = PitWallRacingRed.copy(alpha = if (avatarEnabled) 0.65f else 0.25f),
                            shape = RoundedCornerShape(10.dp)
                        )
                ) {
                    Canvas(
                        modifier = Modifier
                            .fillMaxSize()
                            .alpha(if (avatarEnabled) 1f else 0.38f)
                            .testTag("pit_wall_live_mini_preview_canvas")
                    ) {
                        val kerbWidth = 4.dp.toPx()
                        val stripeCount = 6
                        val stripeHeight = size.height / stripeCount
                        for (i in 0 until stripeCount) {
                            val kerbColor = if (i % 2 == 0) PitWallRacingRed else Color(0xFFE2E8F0)
                            drawRect(
                                color = kerbColor.copy(alpha = 0.72f),
                                topLeft = Offset(0f, i * stripeHeight),
                                size = Size(kerbWidth, stripeHeight)
                            )
                            drawRect(
                                color = kerbColor.copy(alpha = 0.72f),
                                topLeft = Offset(size.width - kerbWidth, i * stripeHeight),
                                size = Size(kerbWidth, stripeHeight)
                            )
                        }
                        val dstSize = (size.minDimension * 0.92f).roundToInt().coerceAtLeast(36)
                        val offsetPx = ((size.minDimension - dstSize) * 0.5f).roundToInt()
                        if (previewBitmap != null && !previewRawBitmap.isRecycled) {
                            drawImage(
                                image = previewBitmap,
                                dstOffset = IntOffset(offsetPx, offsetPx),
                                dstSize = IntSize(dstSize, dstSize)
                            )
                        }
                    }
                }

                // Active Race Package Telemetry Readout
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .alpha(if (avatarEnabled) 1f else 0.55f),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Surface(
                            color = PitWallRacingRed,
                            shape = RoundedCornerShape(6.dp)
                        ) {
                            Text(
                                text = "#${preferences.effectiveCarNumber}",
                                style = MaterialTheme.typography.labelLarge,
                                fontFamily = MonoFontFamily,
                                fontWeight = FontWeight.ExtraBold,
                                color = Color.White,
                                modifier = Modifier
                                    .padding(horizontal = 8.dp, vertical = 2.dp)
                                    .testTag("pit_wall_preview_car_number_badge")
                            )
                        }
                        Text(
                            text = preferences.pitWallRaceClass.displayName,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Text(
                        text = activeLivery.displayName,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = Color(0xFFE2E8F0),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        LiveryTriColorBar(livery = activeLivery)
                        Text(
                            text = when {
                                previewAlertFlashActive ->
                                    "FIA Rain Light: 4.0 Hz Bogey Strobe"
                                effectiveWetTrack ->
                                    "FIA Rain Light: 1.5 Hz Wet Pulse"
                                previewHeadlightsOn ->
                                    "Night Beams ON • FIA Rain Light"
                                else ->
                                    "Daytime DRL • FIA Rain Light"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = MonoFontFamily,
                            color = Color(0xFF94A3B8),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.testTag("pit_wall_preview_state_caption")
                        )
                    }
                }
            }

            // Ephemeral Preview-Only Chips Row (Daytime DRL / Night Headlights, Preview Wet Track, Test Alert Flash)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .background(PitWallAsphaltDark.copy(alpha = 0.92f))
                    .padding(horizontal = 12.dp, vertical = 8.dp)
                    .testTag("pit_wall_preview_chips_row")
            ) {
                FilterChip(
                    selected = previewHeadlightsOn,
                    onClick = { previewHeadlightsOn = !previewHeadlightsOn },
                    label = {
                        Text(
                            text = if (previewHeadlightsOn) "Night Headlights" else "Daytime DRL",
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1
                        )
                    },
                    leadingIcon = {
                        Icon(
                            imageVector = if (previewHeadlightsOn) {
                                Icons.Default.NightlightRound
                            } else {
                                Icons.Default.LightMode
                            },
                            contentDescription = null,
                            modifier = Modifier.size(15.dp)
                        )
                    },
                    colors = FilterChipDefaults.filterChipColors(
                        containerColor = Color(0xFF1E293B),
                        labelColor = Color(0xFFE2E8F0),
                        iconColor = Color(0xFFFBBF24),
                        selectedContainerColor = Color(0xFF1E3A5F),
                        selectedLabelColor = Color(0xFFE0F2FE),
                        selectedLeadingIconColor = Color(0xFF38BDF8)
                    ),
                    border = FilterChipDefaults.filterChipBorder(
                        enabled = true,
                        selected = previewHeadlightsOn,
                        borderColor = Color(0xFF475569),
                        selectedBorderColor = Color(0xFF38BDF8)
                    ),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("pit_wall_preview_headlights_chip")
                )

                FilterChip(
                    selected = previewWetTrackActive,
                    onClick = { previewWetTrackActive = !previewWetTrackActive },
                    label = {
                        Text(
                            text = "Preview Wet Track",
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1
                        )
                    },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Default.WaterDrop,
                            contentDescription = null,
                            modifier = Modifier.size(15.dp)
                        )
                    },
                    colors = FilterChipDefaults.filterChipColors(
                        containerColor = Color(0xFF1E293B),
                        labelColor = Color(0xFFE2E8F0),
                        iconColor = Color(0xFF38BDF8),
                        selectedContainerColor = Color(0xFF1E3A5F),
                        selectedLabelColor = Color(0xFFE0F2FE),
                        selectedLeadingIconColor = Color(0xFF7DD3FC)
                    ),
                    border = FilterChipDefaults.filterChipBorder(
                        enabled = true,
                        selected = previewWetTrackActive,
                        borderColor = Color(0xFF475569),
                        selectedBorderColor = Color(0xFF38BDF8)
                    ),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("pit_wall_preview_wet_track_chip")
                )

                FilterChip(
                    selected = previewAlertFlashActive,
                    onClick = { previewAlertFlashActive = !previewAlertFlashActive },
                    label = {
                        Text(
                            text = "Test Alert Flash",
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1
                        )
                    },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Default.FlashOn,
                            contentDescription = null,
                            modifier = Modifier.size(15.dp)
                        )
                    },
                    colors = FilterChipDefaults.filterChipColors(
                        containerColor = Color(0xFF1E293B),
                        labelColor = Color(0xFFE2E8F0),
                        iconColor = PitWallRacingRed,
                        selectedContainerColor = PitWallRacingRed.copy(alpha = 0.24f),
                        selectedLabelColor = Color.White,
                        selectedLeadingIconColor = PitWallRacingRed
                    ),
                    border = FilterChipDefaults.filterChipBorder(
                        enabled = true,
                        selected = previewAlertFlashActive,
                        borderColor = Color(0xFF475569),
                        selectedBorderColor = PitWallRacingRed
                    ),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("pit_wall_preview_alert_flash_chip")
                )
            }

            if (!avatarEnabled) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(PitWallRacingRed.copy(alpha = 0.14f))
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                        .testTag("pit_wall_preview_garage_fallback_banner")
                ) {
                    Text(
                        text = stringResource(R.string.pit_wall_preview_garage_active_hint),
                        style = MaterialTheme.typography.labelSmall,
                        color = Color(0xFFF8FAFC),
                        fontWeight = FontWeight.Medium
                    )
                }
            }
        }
    }
}

@Composable
private fun PitWallRaceClassChip(
    raceClass: PitWallRaceClass,
    isSelected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit
) {
    val colors = RadarTheme.colors
    val containerColor = if (isSelected) {
        PitWallRacingRed.copy(alpha = 0.18f)
    } else {
        colors.card.copy(alpha = 0.72f)
    }
    val borderColor = if (isSelected) {
        PitWallRacingRed
    } else {
        colors.outline
    }
    val textColor = if (isSelected) {
        Color.White
    } else {
        colors.textPrimary
    }

    Surface(
        color = containerColor,
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(if (isSelected) 1.6.dp else 1.dp, borderColor),
        modifier = Modifier
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable(
                enabled = enabled,
                role = Role.RadioButton,
                onClick = onClick
            )
            .testTag("pit_wall_class_chip_${raceClass.storageKey}")
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (isSelected) {
                Icon(
                    imageVector = Icons.Default.Check,
                    contentDescription = null,
                    tint = PitWallRacingRed,
                    modifier = Modifier.size(15.dp)
                )
            }
            Text(
                text = raceClass.shortLabel,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                color = textColor,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun PitWallLiverySwatchChip(
    index: Int,
    livery: PitWallLivery,
    isSelected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit
) {
    val colors = RadarTheme.colors
    val borderColor = if (isSelected) PitWallRacingRed else colors.outline
    val bgColor = if (isSelected) {
        PitWallRacingRed.copy(alpha = 0.14f)
    } else {
        colors.card.copy(alpha = 0.65f)
    }

    Surface(
        color = bgColor,
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(if (isSelected) 1.6.dp else 1.dp, borderColor),
        modifier = Modifier
            .heightIn(min = 48.dp)
            .widthIn(min = 120.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable(
                enabled = enabled,
                role = Role.RadioButton,
                onClick = onClick
            )
            .semantics { contentDescription = "${livery.displayName} #${livery.defaultNumber}" }
            .testTag("pit_wall_livery_swatch_$index")
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            LiveryTriColorCircle(
                livery = livery,
                isSelected = isSelected
            )
            Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                Text(
                    text = livery.displayName,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "#${livery.defaultNumber}",
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = MonoFontFamily,
                    color = if (isSelected) PitWallRacingRed else colors.textMuted
                )
            }
        }
    }
}

@Composable
private fun LiveryTriColorCircle(
    livery: PitWallLivery,
    isSelected: Boolean
) {
    val primaryColor = Color(livery.primaryArgb)
    val secondaryColor = Color(livery.secondaryArgb)
    val accentColor = Color(livery.accentArgb)

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(26.dp)
            .clip(CircleShape)
            .border(
                width = if (isSelected) 1.8.dp else 1.dp,
                color = if (isSelected) Color.White else Color(0xFF475569),
                shape = CircleShape
            )
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            drawArc(
                color = primaryColor,
                startAngle = -90f,
                sweepAngle = 200f,
                useCenter = true
            )
            drawArc(
                color = secondaryColor,
                startAngle = 110f,
                sweepAngle = 100f,
                useCenter = true
            )
            drawArc(
                color = accentColor,
                startAngle = 210f,
                sweepAngle = 60f,
                useCenter = true
            )
        }
    }
}

@Composable
private fun LiveryTriColorBar(livery: PitWallLivery) {
    Row(
        modifier = Modifier
            .width(30.dp)
            .height(8.dp)
            .clip(RoundedCornerShape(4.dp))
            .border(0.75.dp, Color(0xFF475569), RoundedCornerShape(4.dp))
    ) {
        Box(
            modifier = Modifier
                .weight(0.55f)
                .fillMaxSize()
                .background(Color(livery.primaryArgb))
        )
        Box(
            modifier = Modifier
                .weight(0.25f)
                .fillMaxSize()
                .background(Color(livery.secondaryArgb))
        )
        Box(
            modifier = Modifier
                .weight(0.20f)
                .fillMaxSize()
                .background(Color(livery.accentArgb))
        )
    }
}
