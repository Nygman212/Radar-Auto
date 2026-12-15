package com.example.phone

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.BluetoothConnected
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material.icons.filled.Garage
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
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
import com.example.state.AmbientWeatherSnapshot
import com.example.state.GarageBackupCodec
import com.example.state.RadarAppState
import com.example.state.VehicleProfile
import com.example.state.VehicleProfileClassifier
import com.example.ui.theme.RadarTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Dedicated "Garage & Vehicles" management view (phone-only; never shown on Android Auto).
 *
 * - Vertical single-expansion accordion on compact screens and stable side-by-side Master-Detail
 *   list + editor pane on unfolded/wide screens (no dynamic grid span mutations, no drag-and-drop).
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
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val carHardwareIsElectric by RadarAppState.carHardwareIsElectric.collectAsStateWithLifecycle()
    val useMetricUnits = settings.useMetricUnits

    val hasBluetoothPermission = permissions.bluetoothConnectGranted
    val isMovingAboveLockSpeed = currentSpeedMph > RadarAppState.PASSENGER_LOCK_SPEED_THRESHOLD_MPH
    val areSetupEditsLocked = isMovingAboveLockSpeed && !passengerOverrideConfirmed

    var expandedVehicleId by rememberSaveable { mutableStateOf<String?>(null) }
    var showBluetoothLinkSheet by rememberSaveable { mutableStateOf(false) }
    var showAddVehicleSheet by rememberSaveable { mutableStateOf(false) }
    var showPassengerPromptDialog by rememberSaveable { mutableStateOf(false) }

    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    // Play-compliant SAF Export JSON launcher (`CreateDocument("application/json")`)
    val exportJsonLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        coroutineScope.launch {
            val (payloadJson, exportedCount) = viewModel.exportGarageProfilesJson()
            val writeResult = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openOutputStream(uri)?.use { stream ->
                        stream.write(payloadJson.toByteArray(Charsets.UTF_8))
                        stream.flush()
                    } ?: error("Unable to open selected document for writing.")
                }
            }
            val message = writeResult.fold(
                onSuccess = {
                    context.getString(R.string.garage_export_success_snackbar, exportedCount)
                },
                onFailure = { err ->
                    context.getString(
                        R.string.garage_export_error_snackbar,
                        err.message ?: "Write error"
                    )
                }
            )
            snackbarHostState.showSnackbar(message)
        }
    }

    // Play-compliant SAF Import JSON launcher (`OpenDocument()`)
    val importJsonLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        if (areSetupEditsLocked) {
            showPassengerPromptDialog = true
            return@rememberLauncherForActivityResult
        }
        coroutineScope.launch {
            val readResult = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openInputStream(uri)?.use { stream ->
                        stream.readBytes().toString(Charsets.UTF_8)
                    } ?: error("Unable to read selected JSON file.")
                }
            }
            val message = readResult.fold(
                onSuccess = { rawJson ->
                    when (val result = viewModel.importGarageProfilesJson(rawJson)) {
                        is GarageBackupCodec.ImportResult.Success ->
                            context.getString(
                                R.string.garage_import_success_snackbar,
                                result.importedCount
                            )
                        is GarageBackupCodec.ImportResult.Error ->
                            context.getString(
                                R.string.garage_import_error_snackbar,
                                result.reason
                            )
                    }
                },
                onFailure = { err ->
                    context.getString(
                        R.string.garage_import_error_snackbar,
                        err.message ?: "Read error"
                    )
                }
            )
            snackbarHostState.showSnackbar(message)
        }
    }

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

    // Auto-collapse inline edit panels if vehicle begins moving > 5 mph while unconfirmed
    LaunchedEffect(areSetupEditsLocked, isExpandedWidth) {
        if (areSetupEditsLocked) {
            if (!isExpandedWidth) {
                expandedVehicleId = null
            }
            showBluetoothLinkSheet = false
            showAddVehicleSheet = false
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

    val effectiveSelectedProfile: VehicleProfile? = remember(
        expandedVehicleId,
        vehicleProfilesMap,
        activeVehicleProfile,
        garageVehicles,
        guestVehicles
    ) {
        expandedVehicleId?.let { vehicleProfilesMap[it] }
            ?: vehicleProfilesMap[activeVehicleProfile.id]
            ?: garageVehicles.firstOrNull()
            ?: guestVehicles.firstOrNull()
    }

    val toggleExpand: (String) -> Unit = { targetId ->
        if (isExpandedWidth) {
            expandedVehicleId = targetId
        } else if (areSetupEditsLocked) {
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
                        showAddVehicleSheet = true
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

        // Step 9.6.5: Garage JSON Backup Row (Export JSON / Import JSON via SAF)
        // Kept crisp single-line without mid-word wrapping on folded < 600dp panes
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            val exportCd = stringResource(R.string.garage_export_json_cd)
            OutlinedButton(
                onClick = {
                    exportJsonLauncher.launch(GarageBackupCodec.DEFAULT_BACKUP_FILENAME)
                },
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .semantics { contentDescription = exportCd }
                    .testTag("garage_export_json_button")
            ) {
                Icon(
                    imageVector = Icons.Default.FileUpload,
                    contentDescription = null,
                    modifier = Modifier.size(17.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = stringResource(R.string.garage_export_json_label),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )
            }

            val importCd = stringResource(R.string.garage_import_json_cd)
            OutlinedButton(
                onClick = {
                    if (areSetupEditsLocked) {
                        showPassengerPromptDialog = true
                    } else {
                        importJsonLauncher.launch(
                            arrayOf("application/json", "text/json", "text/plain", "*/*")
                        )
                    }
                },
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .semantics { contentDescription = importCd }
                    .testTag("garage_import_json_button")
            ) {
                Icon(
                    imageVector = Icons.Default.FileDownload,
                    contentDescription = null,
                    modifier = Modifier.size(17.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = stringResource(R.string.garage_import_json_label),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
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
                    if (!isExpandedWidth && isMovingAboveLockSpeed) {
                        expandedVehicleId = null
                    }
                },
                modifier = Modifier
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 8.dp)
            )
        }

        if (isExpandedWidth) {
            // Unfolded Master-Detail layout: persistent vehicle list on the left, dedicated
            // scrollable editor pane on the right. Avoids dynamic LazyVerticalGrid span mutations
            // that caused tapped vehicles to shift/disappear or crash on rapid switching.
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                LazyColumn(
                    modifier = Modifier
                        .weight(0.45f)
                        .fillMaxHeight()
                        .testTag("garage_vehicles_list"),
                    contentPadding = PaddingValues(bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    // Always-visible Theme Engine slot at the top of Garage in both Standard and Enthusiast modes
                    item(key = "top_of_garage_theme_engine") {
                        GarageCockpitThemeSection(
                            viewModel = viewModel,
                            areSetupEditsLocked = areSetupEditsLocked,
                            onRequestPassengerUnlock = { showPassengerPromptDialog = true }
                        )
                    }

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
                                isExpanded = false,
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
                                onRefreshPairedDevices = { viewModel.refreshPairedDevices() },
                                isSelectedInMasterPane = profile.id == effectiveSelectedProfile?.id,
                                allowInlineExpand = false,
                                useMetricUnits = useMetricUnits,
                                carHardwareIsElectric = carHardwareIsElectric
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
                                isExpanded = false,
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
                                onRefreshPairedDevices = { viewModel.refreshPairedDevices() },
                                isSelectedInMasterPane = profile.id == effectiveSelectedProfile?.id,
                                allowInlineExpand = false,
                                useMetricUnits = useMetricUnits,
                                carHardwareIsElectric = carHardwareIsElectric
                            )
                        }
                    }

                    item(key = "bottom_spacer") {
                        Spacer(modifier = Modifier.height(24.dp))
                    }
                }

                GarageUnfoldedDetailPane(
                    selectedProfile = effectiveSelectedProfile,
                    activeVehicleId = activeVehicleProfile.id,
                    connectedIdentity = connectedVehicleIdentity,
                    ambientWeather = ambientWeather,
                    pairedDevices = pairedDevices,
                    hasBluetoothPermission = hasBluetoothPermission,
                    areSetupEditsLocked = areSetupEditsLocked,
                    useMetricUnits = useMetricUnits,
                    carHardwareIsElectric = carHardwareIsElectric,
                    onSwitchActive = { id -> viewModel.switchActiveVehicleProfile(id) },
                    onConfirmPassenger = { viewModel.confirmPassengerOverride() },
                    onSaveProfile = { viewModel.saveVehicleProfile(it) },
                    onSetGaragePin = { id, pin -> viewModel.setVehicleGaragePin(id, pin) },
                    onForgetVehicle = { id ->
                        if (expandedVehicleId == id) expandedVehicleId = null
                        viewModel.deleteVehicleProfile(id)
                    },
                    onRefreshPairedDevices = { viewModel.refreshPairedDevices() },
                    modifier = Modifier
                        .weight(0.55f)
                        .fillMaxHeight()
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .testTag("garage_vehicles_list"),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                item(key = "top_of_garage_theme_engine") {
                    GarageCockpitThemeSection(
                        viewModel = viewModel,
                        areSetupEditsLocked = areSetupEditsLocked,
                        onRequestPassengerUnlock = { showPassengerPromptDialog = true }
                    )
                }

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
                            onRefreshPairedDevices = { viewModel.refreshPairedDevices() },
                            useMetricUnits = useMetricUnits,
                            carHardwareIsElectric = carHardwareIsElectric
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
                            onRefreshPairedDevices = { viewModel.refreshPairedDevices() },
                            useMetricUnits = useMetricUnits,
                            carHardwareIsElectric = carHardwareIsElectric
                        )
                    }
                }

                item(key = "bottom_spacer") {
                    Spacer(modifier = Modifier.height(24.dp))
                }
            }
        }
    }

    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.BottomCenter
    ) {
        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .padding(horizontal = 16.dp, vertical = 14.dp)
                .testTag("garage_backup_snackbar_host")
        )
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

    if (showAddVehicleSheet && !areSetupEditsLocked) {
        GarageAddVehicleSheet(
            existingProfiles = vehicleProfilesMap,
            onAddCustomVehicle = {
                val newId = viewModel.addCustomGarageVehicle()
                showAddVehicleSheet = false
                expandedVehicleId = newId
            },
            onAddPresetVehicle = { presetId ->
                val newId = viewModel.addPresetGarageVehicle(presetId)
                showAddVehicleSheet = false
                expandedVehicleId = newId
            },
            onDismiss = { showAddVehicleSheet = false }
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
private fun GarageUnfoldedDetailPane(
    selectedProfile: VehicleProfile?,
    activeVehicleId: String,
    connectedIdentity: com.example.state.VehicleIdentity?,
    ambientWeather: AmbientWeatherSnapshot?,
    pairedDevices: List<com.example.state.PairedBtDevice>,
    hasBluetoothPermission: Boolean,
    areSetupEditsLocked: Boolean,
    useMetricUnits: Boolean = false,
    carHardwareIsElectric: Boolean? = null,
    onSwitchActive: (String) -> Unit,
    onConfirmPassenger: () -> Unit,
    onSaveProfile: (VehicleProfile) -> Unit,
    onSetGaragePin: (String, Boolean) -> Unit,
    onForgetVehicle: (String) -> Unit,
    onRefreshPairedDevices: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = RadarTheme.colors

    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, colors.outline),
        modifier = modifier.testTag("garage_detail_pane")
    ) {
        if (selectedProfile == null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(24.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Garage,
                        contentDescription = null,
                        tint = colors.textMuted,
                        modifier = Modifier.size(36.dp)
                    )
                    Text(
                        text = stringResource(R.string.garage_detail_select_prompt),
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.textSecondary
                    )
                }
            }
        } else {
            val isActive = selectedProfile.id == activeVehicleId
            val isLiveConnected = connectedIdentity != null && isActive
            val appearance = remember(selectedProfile) { selectedProfile.toAvatarAppearance() }
            val convertibleTopDown = appearance.isConvertibleTopDown(ambientWeather)

            key(selectedProfile.id) {
                val scrollState = rememberScrollState()
                Column(
                    modifier = Modifier.fillMaxSize()
                ) {
                    // Selected vehicle header bar inside right pane (pinned at top)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Text(
                                text = selectedProfile.displayName,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = colors.textPrimary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.testTag("garage_detail_title_${selectedProfile.id}")
                            )
                            Text(
                                text = when {
                                    isLiveConnected -> stringResource(R.string.garage_live_badge_label)
                                    isActive -> stringResource(R.string.garage_active_badge_label)
                                    selectedProfile.isRentalGuest -> stringResource(R.string.garage_guest_badge_label)
                                    else -> stringResource(R.string.garage_badge_label)
                                },
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = if (isLiveConnected) colors.successAccent else colors.accent
                            )
                        }

                        if (!isActive) {
                            val switchCd = stringResource(
                                R.string.garage_switch_active_cd,
                                selectedProfile.displayName
                            )
                            Surface(
                                onClick = { onSwitchActive(selectedProfile.id) },
                                shape = RoundedCornerShape(10.dp),
                                color = colors.accent.copy(alpha = 0.16f),
                                border = BorderStroke(1.dp, colors.accent.copy(alpha = 0.6f)),
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .semantics { contentDescription = switchCd }
                                    .testTag("garage_detail_switch_active_${selectedProfile.id}")
                            ) {
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
                                ) {
                                    Text(
                                        text = stringResource(R.string.garage_switch_active_label),
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.Bold,
                                        color = colors.accent,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }
                            }
                        }
                    }

                    if (areSetupEditsLocked) {
                        HorizontalDivider(
                            thickness = 1.dp,
                            color = colors.divider,
                            modifier = Modifier.padding(horizontal = 16.dp)
                        )
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .verticalScroll(scrollState)
                                .padding(20.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Lock,
                                    contentDescription = null,
                                    tint = colors.accent,
                                    modifier = Modifier.size(20.dp)
                                )
                                Text(
                                    text = stringResource(R.string.garage_detail_motion_locked_title),
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = colors.textPrimary
                                )
                            }
                            Text(
                                text = stringResource(R.string.garage_detail_motion_locked_body),
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.textSecondary
                            )
                            FilledTonalButton(
                                onClick = onConfirmPassenger,
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("garage_detail_passenger_unlock")
                            ) {
                                Text(
                                    text = stringResource(R.string.garage_passenger_confirm_button),
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }
                    } else {
                        GarageVehicleExpandedEditor(
                            profile = selectedProfile,
                            appearance = appearance,
                            convertibleTopDown = convertibleTopDown,
                            isActiveVehicle = isActive,
                            connectedIdentity = connectedIdentity,
                            ambientWeather = ambientWeather,
                            pairedDevices = pairedDevices,
                            hasBluetoothPermission = hasBluetoothPermission,
                            onSaveProfile = onSaveProfile,
                            onSetGaragePin = { pin -> onSetGaragePin(selectedProfile.id, pin) },
                            onForgetVehicle = { onForgetVehicle(selectedProfile.id) },
                            onRefreshPairedDevices = onRefreshPairedDevices,
                            showTopDivider = true,
                            scrollableSectionsState = scrollState,
                            useMetricUnits = useMetricUnits,
                            carHardwareIsElectric = carHardwareIsElectric,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        }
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
