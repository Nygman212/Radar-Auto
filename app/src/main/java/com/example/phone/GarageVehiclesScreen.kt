package com.example.phone

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed as gridItemsIndexed
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.BluetoothConnected
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Garage
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.overlays.MachEVehicleDrawable
import com.example.state.AmbientWeatherSnapshot
import com.example.state.MysteryAnimationFrame
import com.example.state.RadarAppState
import com.example.state.VehicleProfile
import com.example.state.VehicleProfileClassifier
import com.example.ui.theme.RadarTheme

/**
 * Dedicated "Garage & Vehicles" management view (phone-only; never shown on Android Auto).
 *
 * - Vertical stack on compact screens and responsive 2-column grid on wide screens (no horizontal
 *   swipe carousel, no drag-and-drop).
 * - Vehicles grouped into permanently pinned **Garage** and temporary 45-day auto-pruned **Guest**.
 * - Includes "Link Car BT" picker/pairing button to whitelist car MAC addresses and associate
 *   any connected radar detector with the vehicle.
 * - Above 5 mph, gates Garage setup edits behind a one-tap "I'm a Passenger" confirmation
 *   (unlocked until app restart or manual re-lock) while keeping live views and profile switching open.
 */
@Composable
fun GarageVehiclesScreen(
    viewModel: RadarHudViewModel,
    isExpandedWidth: Boolean = false,
    onNavigateBack: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    BackHandler(onBack = onNavigateBack)

    val colors = RadarTheme.colors
    val lifecycleOwner = LocalLifecycleOwner.current
    val vehicleProfilesMap by viewModel.vehicleProfiles.collectAsStateWithLifecycle()
    val activeVehicleProfile by viewModel.activeVehicleProfile.collectAsStateWithLifecycle()
    val connectedVehicleIdentity by viewModel.connectedVehicleIdentity.collectAsStateWithLifecycle()
    val unidenConnectionState by viewModel.unidenConnectionState.collectAsStateWithLifecycle()
    val ambientWeather by viewModel.ambientWeather.collectAsStateWithLifecycle()
    val pairedDevices by viewModel.pairedDevices.collectAsStateWithLifecycle()
    val permissions by viewModel.permissions.collectAsStateWithLifecycle()
    val currentSpeedMph by viewModel.currentSpeedMph.collectAsStateWithLifecycle()
    val passengerOverrideConfirmed by viewModel.passengerOverrideConfirmed.collectAsStateWithLifecycle()

    val hasBluetoothPermission = permissions.bluetoothConnectGranted
    val isMovingAboveLockSpeed = currentSpeedMph > RadarAppState.PASSENGER_LOCK_SPEED_THRESHOLD_MPH
    val areSetupEditsLocked = isMovingAboveLockSpeed && !passengerOverrideConfirmed

    var expandedVehicleId by rememberSaveable { mutableStateOf<String?>(null) }
    var showBluetoothLinkSheet by rememberSaveable { mutableStateOf(false) }
    var showPassengerPromptDialog by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        viewModel.refreshPairedDevices()
    }

    // Refresh paired Bluetooth devices automatically upon returning from system Bluetooth Settings
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.refreshPairedDevices()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Auto-collapse open edit panels if vehicle begins moving > 5 mph while unconfirmed
    LaunchedEffect(areSetupEditsLocked) {
        if (areSetupEditsLocked) {
            expandedVehicleId = null
            showBluetoothLinkSheet = false
        }
    }

    val garageVehicles = remember(vehicleProfilesMap) {
        VehicleProfileClassifier.orderedSectionProfiles(vehicleProfilesMap.values, isGuestSection = false)
    }
    val guestVehicles = remember(vehicleProfilesMap) {
        VehicleProfileClassifier.orderedSectionProfiles(vehicleProfilesMap.values, isGuestSection = true)
    }

    LaunchedEffect(vehicleProfilesMap) {
        val currentOpen = expandedVehicleId
        if (currentOpen != null && !vehicleProfilesMap.containsKey(currentOpen)) {
            expandedVehicleId = null
        }
    }

    val toggleExpand: (String) -> Unit = { targetId ->
        if (areSetupEditsLocked) {
            showPassengerPromptDialog = true
        } else {
            expandedVehicleId = if (expandedVehicleId == targetId) null else targetId
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .testTag("garage_vehicles_screen")
    ) {
        // Dedicated Top Bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            IconButton(
                onClick = onNavigateBack,
                modifier = Modifier
                    .size(48.dp)
                    .testTag("garage_back_button")
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = stringResource(R.string.garage_back_cd),
                    tint = colors.textPrimary
                )
            }
            Text(
                text = stringResource(R.string.garage_screen_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
        }

        // Primary Garage Actions Row: Link/Pair Car Bluetooth + Add Car
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            val linkBtCd = stringResource(R.string.garage_link_bt_cd)
            FilledTonalButton(
                onClick = {
                    if (areSetupEditsLocked) {
                        showPassengerPromptDialog = true
                    } else {
                        viewModel.refreshPairedDevices()
                        showBluetoothLinkSheet = true
                    }
                },
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .semantics { contentDescription = linkBtCd }
                    .testTag("garage_link_car_bt_button")
            ) {
                Icon(
                    imageVector = Icons.Default.BluetoothConnected,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = stringResource(R.string.garage_link_bt_label),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )
            }

            val addCd = stringResource(R.string.garage_add_vehicle_cd)
            OutlinedButton(
                onClick = {
                    if (areSetupEditsLocked) {
                        showPassengerPromptDialog = true
                    } else {
                        val newId = viewModel.addCustomGarageVehicle()
                        expandedVehicleId = newId
                    }
                },
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .semantics { contentDescription = addCd }
                    .testTag("garage_add_vehicle_button")
            ) {
                Icon(
                    imageVector = Icons.Default.Add,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = stringResource(R.string.garage_add_vehicle_label),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    softWrap = false
                )
            }
        }

        // Motion-Safety "I'm a Passenger" Banner (> 5 mph lock or session-unlocked re-lock chip)
        if (areSetupEditsLocked || passengerOverrideConfirmed) {
            GaragePassengerMotionBanner(
                currentSpeedMph = currentSpeedMph,
                areSetupEditsLocked = areSetupEditsLocked,
                passengerOverrideConfirmed = passengerOverrideConfirmed,
                onConfirmPassenger = { viewModel.confirmPassengerOverride() },
                onRelockPassenger = {
                    viewModel.clearPassengerOverride()
                    if (isMovingAboveLockSpeed) {
                        expandedVehicleId = null
                    }
                },
                modifier = Modifier
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 8.dp)
            )
        }

        if (isExpandedWidth) {
            LazyVerticalGrid(
                columns = GridCells.Fixed(2),
                modifier = Modifier
                    .fillMaxSize()
                    .testTag("garage_vehicles_grid"),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                item(key = "header_garage", span = { GridItemSpan(maxLineSpan) }) {
                    GarageSectionHeader(
                        icon = Icons.Default.Garage,
                        title = stringResource(R.string.garage_section_title),
                        subtitle = stringResource(R.string.garage_section_subtitle),
                        count = garageVehicles.size,
                        testTag = "garage_section_header"
                    )
                }

                if (garageVehicles.isEmpty()) {
                    item(key = "empty_garage", span = { GridItemSpan(maxLineSpan) }) {
                        GarageEmptySectionBanner(
                            text = stringResource(R.string.garage_section_empty),
                            testTag = "garage_section_empty"
                        )
                    }
                } else {
                    gridItemsIndexed(
                        items = garageVehicles,
                        key = { _, profile -> "garage_${profile.id}" },
                        span = { _, profile ->
                            if (expandedVehicleId == profile.id && !areSetupEditsLocked) {
                                GridItemSpan(maxLineSpan)
                            } else {
                                GridItemSpan(1)
                            }
                        }
                    ) { index, profile ->
                        GarageVehicleCard(
                            profile = profile,
                            isExpanded = expandedVehicleId == profile.id,
                            isActiveVehicle = profile.id == activeVehicleProfile.id,
                            isLiveConnected = connectedVehicleIdentity != null && profile.id == activeVehicleProfile.id,
                            isFirstInSection = index == 0,
                            isLastInSection = index == garageVehicles.lastIndex,
                            editsLocked = areSetupEditsLocked,
                            connectedIdentity = connectedVehicleIdentity,
                            ambientWeather = ambientWeather,
                            pairedDevices = pairedDevices,
                            hasBluetoothPermission = hasBluetoothPermission,
                            onToggleExpand = { toggleExpand(profile.id) },
                            onSwitchActive = { viewModel.switchActiveVehicleProfile(profile.id) },
                            onRequestPassengerUnlock = { showPassengerPromptDialog = true },
                            onMoveUp = { viewModel.moveVehicleProfile(profile.id, -1) },
                            onMoveDown = { viewModel.moveVehicleProfile(profile.id, +1) },
                            onSaveProfile = { viewModel.saveVehicleProfile(it) },
                            onSetGaragePin = { pin -> viewModel.setVehicleGaragePin(profile.id, pin) },
                            onForgetVehicle = {
                                if (expandedVehicleId == profile.id) expandedVehicleId = null
                                viewModel.deleteVehicleProfile(profile.id)
                            },
                            onRefreshPairedDevices = { viewModel.refreshPairedDevices() }
                        )
                    }
                }

                item(key = "header_guest", span = { GridItemSpan(maxLineSpan) }) {
                    Column {
                        Spacer(modifier = Modifier.height(6.dp))
                        GarageSectionHeader(
                            icon = Icons.Default.Schedule,
                            title = stringResource(R.string.garage_guest_section_title),
                            subtitle = stringResource(R.string.garage_guest_section_subtitle),
                            count = guestVehicles.size,
                            testTag = "guest_section_header"
                        )
                    }
                }

                if (guestVehicles.isEmpty()) {
                    item(key = "empty_guest", span = { GridItemSpan(maxLineSpan) }) {
                        GarageEmptySectionBanner(
                            text = stringResource(R.string.garage_guest_empty),
                            testTag = "guest_section_empty"
                        )
                    }
                } else {
                    gridItemsIndexed(
                        items = guestVehicles,
                        key = { _, profile -> "guest_${profile.id}" },
                        span = { _, profile ->
                            if (expandedVehicleId == profile.id && !areSetupEditsLocked) {
                                GridItemSpan(maxLineSpan)
                            } else {
                                GridItemSpan(1)
                            }
                        }
                    ) { index, profile ->
                        GarageVehicleCard(
                            profile = profile,
                            isExpanded = expandedVehicleId == profile.id,
                            isActiveVehicle = profile.id == activeVehicleProfile.id,
                            isLiveConnected = connectedVehicleIdentity != null && profile.id == activeVehicleProfile.id,
                            isFirstInSection = index == 0,
                            isLastInSection = index == guestVehicles.lastIndex,
                            editsLocked = areSetupEditsLocked,
                            connectedIdentity = connectedVehicleIdentity,
                            ambientWeather = ambientWeather,
                            pairedDevices = pairedDevices,
                            hasBluetoothPermission = hasBluetoothPermission,
                            onToggleExpand = { toggleExpand(profile.id) },
                            onSwitchActive = { viewModel.switchActiveVehicleProfile(profile.id) },
                            onRequestPassengerUnlock = { showPassengerPromptDialog = true },
                            onMoveUp = { viewModel.moveVehicleProfile(profile.id, -1) },
                            onMoveDown = { viewModel.moveVehicleProfile(profile.id, +1) },
                            onSaveProfile = { viewModel.saveVehicleProfile(it) },
                            onSetGaragePin = { pin -> viewModel.setVehicleGaragePin(profile.id, pin) },
                            onForgetVehicle = {
                                if (expandedVehicleId == profile.id) expandedVehicleId = null
                                viewModel.deleteVehicleProfile(profile.id)
                            },
                            onRefreshPairedDevices = { viewModel.refreshPairedDevices() }
                        )
                    }
                }

                item(key = "bottom_spacer", span = { GridItemSpan(maxLineSpan) }) {
                    Spacer(modifier = Modifier.height(24.dp))
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .testTag("garage_vehicles_list"),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                item(key = "header_garage") {
                    GarageSectionHeader(
                        icon = Icons.Default.Garage,
                        title = stringResource(R.string.garage_section_title),
                        subtitle = stringResource(R.string.garage_section_subtitle),
                        count = garageVehicles.size,
                        testTag = "garage_section_header"
                    )
                }

                if (garageVehicles.isEmpty()) {
                    item(key = "empty_garage") {
                        GarageEmptySectionBanner(
                            text = stringResource(R.string.garage_section_empty),
                            testTag = "garage_section_empty"
                        )
                    }
                } else {
                    itemsIndexed(
                        items = garageVehicles,
                        key = { _, profile -> "garage_${profile.id}" }
                    ) { index, profile ->
                        GarageVehicleCard(
                            profile = profile,
                            isExpanded = expandedVehicleId == profile.id,
                            isActiveVehicle = profile.id == activeVehicleProfile.id,
                            isLiveConnected = connectedVehicleIdentity != null && profile.id == activeVehicleProfile.id,
                            isFirstInSection = index == 0,
                            isLastInSection = index == garageVehicles.lastIndex,
                            editsLocked = areSetupEditsLocked,
                            connectedIdentity = connectedVehicleIdentity,
                            ambientWeather = ambientWeather,
                            pairedDevices = pairedDevices,
                            hasBluetoothPermission = hasBluetoothPermission,
                            onToggleExpand = { toggleExpand(profile.id) },
                            onSwitchActive = { viewModel.switchActiveVehicleProfile(profile.id) },
                            onRequestPassengerUnlock = { showPassengerPromptDialog = true },
                            onMoveUp = { viewModel.moveVehicleProfile(profile.id, -1) },
                            onMoveDown = { viewModel.moveVehicleProfile(profile.id, +1) },
                            onSaveProfile = { viewModel.saveVehicleProfile(it) },
                            onSetGaragePin = { pin -> viewModel.setVehicleGaragePin(profile.id, pin) },
                            onForgetVehicle = {
                                if (expandedVehicleId == profile.id) expandedVehicleId = null
                                viewModel.deleteVehicleProfile(profile.id)
                            },
                            onRefreshPairedDevices = { viewModel.refreshPairedDevices() }
                        )
                    }
                }

                item(key = "header_guest") {
                    Column {
                        Spacer(modifier = Modifier.height(6.dp))
                        GarageSectionHeader(
                            icon = Icons.Default.Schedule,
                            title = stringResource(R.string.garage_guest_section_title),
                            subtitle = stringResource(R.string.garage_guest_section_subtitle),
                            count = guestVehicles.size,
                            testTag = "guest_section_header"
                        )
                    }
                }

                if (guestVehicles.isEmpty()) {
                    item(key = "empty_guest") {
                        GarageEmptySectionBanner(
                            text = stringResource(R.string.garage_guest_empty),
                            testTag = "guest_section_empty"
                        )
                    }
                } else {
                    itemsIndexed(
                        items = guestVehicles,
                        key = { _, profile -> "guest_${profile.id}" }
                    ) { index, profile ->
                        GarageVehicleCard(
                            profile = profile,
                            isExpanded = expandedVehicleId == profile.id,
                            isActiveVehicle = profile.id == activeVehicleProfile.id,
                            isLiveConnected = connectedVehicleIdentity != null && profile.id == activeVehicleProfile.id,
                            isFirstInSection = index == 0,
                            isLastInSection = index == guestVehicles.lastIndex,
                            editsLocked = areSetupEditsLocked,
                            connectedIdentity = connectedVehicleIdentity,
                            ambientWeather = ambientWeather,
                            pairedDevices = pairedDevices,
                            hasBluetoothPermission = hasBluetoothPermission,
                            onToggleExpand = { toggleExpand(profile.id) },
                            onSwitchActive = { viewModel.switchActiveVehicleProfile(profile.id) },
                            onRequestPassengerUnlock = { showPassengerPromptDialog = true },
                            onMoveUp = { viewModel.moveVehicleProfile(profile.id, -1) },
                            onMoveDown = { viewModel.moveVehicleProfile(profile.id, +1) },
                            onSaveProfile = { viewModel.saveVehicleProfile(it) },
                            onSetGaragePin = { pin -> viewModel.setVehicleGaragePin(profile.id, pin) },
                            onForgetVehicle = {
                                if (expandedVehicleId == profile.id) expandedVehicleId = null
                                viewModel.deleteVehicleProfile(profile.id)
                            },
                            onRefreshPairedDevices = { viewModel.refreshPairedDevices() }
                        )
                    }
                }

                item(key = "bottom_spacer") {
                    Spacer(modifier = Modifier.height(24.dp))
                }
            }
        }
    }

    if (showBluetoothLinkSheet && !areSetupEditsLocked) {
        GarageBluetoothLinkSheet(
            pairedDevices = pairedDevices,
            savedProfiles = vehicleProfilesMap,
            connectedIdentity = connectedVehicleIdentity,
            unidenConnectionState = unidenConnectionState,
            hasBluetoothPermission = hasBluetoothPermission,
            onRefreshDevices = { viewModel.refreshPairedDevices() },
            onSelectBluetoothCar = { address, name ->
                val linked = viewModel.establishVehicleFromBluetooth(address, name)
                showBluetoothLinkSheet = false
                if (linked != null) {
                    expandedVehicleId = linked.id
                }
            },
            onDismiss = { showBluetoothLinkSheet = false }
        )
    }

    if (showPassengerPromptDialog && areSetupEditsLocked) {
        GaragePassengerConfirmDialog(
            onConfirmPassenger = {
                viewModel.confirmPassengerOverride()
                showPassengerPromptDialog = false
            },
            onDismiss = { showPassengerPromptDialog = false }
        )
    }
}

@Composable
private fun GarageSectionHeader(
    icon: ImageVector,
    title: String,
    subtitle: String,
    count: Int,
    testTag: String
) {
    val colors = RadarTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 2.dp, vertical = 2.dp)
            .testTag(testTag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = colors.accent,
            modifier = Modifier.size(20.dp)
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = colors.textPrimary
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = colors.textSecondary
            )
        }
        Surface(
            shape = RoundedCornerShape(50),
            color = colors.cardElevated,
            border = BorderStroke(1.dp, colors.outline)
        ) {
            Text(
                text = count.toString(),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
                color = colors.textPrimary,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
            )
        }
    }
}

@Composable
private fun GarageEmptySectionBanner(
    text: String,
    testTag: String
) {
    val colors = RadarTheme.colors
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = colors.cardElevated,
        border = BorderStroke(1.dp, colors.outline),
        modifier = Modifier
            .fillMaxWidth()
            .testTag(testTag)
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = colors.textSecondary,
            modifier = Modifier.padding(14.dp)
        )
    }
}

/**
 * Compact Settings entry card that launches the dedicated [GarageVehiclesScreen],
 * replacing the old inline vehicle paint studio inside Settings.
 */
@Composable
internal fun SettingsGarageEntryCard(
    activeProfile: VehicleProfile,
    garageCount: Int,
    guestCount: Int,
    ambientWeather: AmbientWeatherSnapshot?,
    onOpenGarage: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = RadarTheme.colors
    val appearance = remember(activeProfile) { activeProfile.toAvatarAppearance() }
    val topDown = appearance.isConvertibleTopDown(ambientWeather)
    val miniAvatar = remember(appearance, topDown) {
        MachEVehicleDrawable.createBitmap(
            sizePx = 112,
            headlightsOn = true,
            model = appearance.model,
            paintColor = appearance.effectivePaintColor,
            stripeStyle = appearance.effectiveStripeStyle,
            isDeadReckoning = false,
            appearance = appearance,
            convertibleTopDown = topDown,
            mysteryAnimationFrame = MysteryAnimationFrame.STATIC
        ).asImageBitmap()
    }
    val openCd = stringResource(R.string.settings_garage_card_cd)

    Surface(
        onClick = onOpenGarage,
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, colors.outline),
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 78.dp)
            .semantics { contentDescription = openCd }
            .testTag("settings_open_garage_card")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(56.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color(0xFF0F172A))
                    .border(1.dp, Color(0xFF334155), RoundedCornerShape(14.dp)),
                contentAlignment = Alignment.Center
            ) {
                Image(
                    bitmap = miniAvatar,
                    contentDescription = null,
                    modifier = Modifier.size(50.dp)
                )
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Text(
                    text = stringResource(R.string.settings_garage_card_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = activeProfile.displayName,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = colors.accent,
                    maxLines = 2,
                    softWrap = true,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = stringResource(
                        R.string.settings_garage_card_subtitle,
                        garageCount,
                        guestCount
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Icon(
                imageVector = Icons.Default.ChevronRight,
                contentDescription = null,
                tint = colors.textMuted,
                modifier = Modifier.size(22.dp)
            )
        }
    }
}
