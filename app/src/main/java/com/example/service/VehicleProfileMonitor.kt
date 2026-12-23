package com.example.service

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHeadset
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.util.Log
import androidx.core.content.ContextCompat
import com.example.state.RadarAppState
import com.example.state.SettingsStore
import com.example.state.TelemetryTripEndReason
import com.example.state.UnidenConnectionState
import com.example.state.VehicleIdentity
import com.example.state.VehicleProfile
import com.example.state.VehicleProfileClassifier
import com.example.uniden.UnidenR8BleManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Monitors the active vehicle connection via Bluetooth HFP ([BluetoothProfile.HEADSET]) and
 * Android Auto [androidx.car.app.hardware.info.CarInfo] fallback to automatically load and
 * persist per-vehicle [VehicleProfile]s (avatar appearance + cluster telemetry preference only).
 *
 * Strictly ignores radar detector BLE devices (Uniden R8 / R4) and never stores detector state
 * inside vehicle profiles.
 */
class VehicleProfileMonitor(
    private val context: Context,
    private val scope: CoroutineScope,
    private val settingsStore: SettingsStore
) {

    companion object {
        private const val TAG = "VehicleProfileMonitor"
        private const val LAST_CONNECTED_PERSIST_INTERVAL_MS = 15L * 60_000L

        internal fun hasMeaningfulProfileActivationChange(
            previous: VehicleProfile,
            resolved: VehicleProfile
        ): Boolean = previous.copy(lastConnectedAtMs = 0L) != resolved.copy(lastConnectedAtMs = 0L)

        internal fun isIgnoredDetectorName(name: String?): Boolean {
            if (name.isNullOrBlank()) return false
            return name.contains("Uniden", ignoreCase = true) ||
                name.contains("R8", ignoreCase = true) ||
                name.contains("R4", ignoreCase = true)
        }

        internal fun buildCombinedIdentity(
            btAddress: String?,
            btName: String?,
            carHardwareInfo: VehicleIdentity?
        ): VehicleIdentity? {
            val cleanBtAddr = btAddress?.trim()?.takeIf { it.isNotEmpty() }
            val cleanBtName = btName?.trim()?.takeIf { it.isNotEmpty() && !isIgnoredDetectorName(it) }
            val candidate = VehicleIdentity(
                bluetoothAddress = if (cleanBtName != null || !isIgnoredDetectorName(btName)) cleanBtAddr else null,
                bluetoothName = cleanBtName,
                carMake = carHardwareInfo?.carMake?.trim()?.takeIf { it.isNotEmpty() },
                carModel = carHardwareInfo?.carModel?.trim()?.takeIf { it.isNotEmpty() },
                carYear = carHardwareInfo?.carYear?.takeIf { it > 1990 }
            )
            return candidate.takeIf { it.hasVehicleSignal }
        }

        internal fun resolveEffectiveConnectedIdentity(
            identity: VehicleIdentity?,
            profiles: Map<String, VehicleProfile>
        ): VehicleIdentity? {
            if (identity == null) return null
            val isWhitelistedMatch = identity.bluetoothAddress?.let { mac ->
                VehicleProfileClassifier.isWhitelistedBluetoothMac(mac, profiles)
            } == true
            val hasCarInfo = !identity.carMake.isNullOrBlank() || !identity.carModel.isNullOrBlank()
            return when {
                isWhitelistedMatch -> identity
                hasCarInfo -> identity.copy(
                    bluetoothAddress = null,
                    bluetoothName = null
                )
                else -> null
            }
        }
    }

    private var headsetProxy: BluetoothHeadset? = null
    private var receiverRegistered = false
    private var isStarted = false
    private var lastBtAddress: String? = null
    private var lastBtName: String? = null
    private var lastAutoActivatedProfileId: String? = null
    private var carInfoCollectorJob: Job? = null
    private var profilesCollectorJob: Job? = null
    private var detectorCollectorJob: Job? = null

    private val bluetoothManager: BluetoothManager?
        get() = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager

    private val bluetoothAdapter: BluetoothAdapter?
        get() = bluetoothManager?.adapter

    private val profileListener = object : BluetoothProfile.ServiceListener {
        override fun onServiceConnected(profile: Int, proxy: BluetoothProfile?) {
            if (profile == BluetoothProfile.HEADSET && proxy is BluetoothHeadset) {
                headsetProxy = proxy
                refreshConnectedHeadsetDevice()
            }
        }

        override fun onServiceDisconnected(profile: Int) {
            if (profile == BluetoothProfile.HEADSET) {
                headsetProxy = null
            }
        }
    }

    private val hfpReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            when (intent?.action) {
                BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED -> {
                    val state = intent.getIntExtra(
                        BluetoothProfile.EXTRA_STATE,
                        BluetoothProfile.STATE_DISCONNECTED
                    )
                    if (state == BluetoothProfile.STATE_CONNECTED) {
                        @Suppress("DEPRECATION")
                        val device = intent.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE)
                        if (device != null) {
                            applyDiscoveredBtDevice(device)
                        } else {
                            refreshConnectedHeadsetDevice()
                        }
                    } else if (state == BluetoothProfile.STATE_DISCONNECTED) {
                        refreshConnectedHeadsetDevice()
                    }
                }
                BluetoothAdapter.ACTION_STATE_CHANGED -> {
                    val btState = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)
                    if (btState == BluetoothAdapter.STATE_OFF || btState == BluetoothAdapter.STATE_TURNING_OFF) {
                        lastBtAddress = null
                        lastBtName = null
                        recomputeActiveProfile()
                    } else if (btState == BluetoothAdapter.STATE_ON) {
                        bindHeadsetProxyIfPermitted()
                    }
                }
            }
        }
    }

    fun start() {
        if (isStarted) return
        isStarted = true

        scope.launch(Dispatchers.IO) {
            runCatching {
                settingsStore.ensureGarageInitializedOnce()
                val (_, removedGuestIds) = settingsStore.pruneExpiredGuestProfilesWithRemovedIds(
                    activeProfileId = RadarAppState.activeVehicleProfile.value.id
                )
                if (removedGuestIds.isNotEmpty()) {
                    runCatching {
                        com.example.db.RadarAlertDatabase.getInstance(context)
                            .performanceRunDao()
                            .deleteByVehicleIds(removedGuestIds.toList())
                    }
                    RadarAppState.requestDeleteVehiclePerformanceRuns(removedGuestIds)
                }
            }
        }

        profilesCollectorJob = scope.launch {
            settingsStore.vehicleProfilesFlow.collect { profiles ->
                recomputeActiveProfile(profilesOverride = profiles)
            }
        }

        carInfoCollectorJob = scope.launch {
            RadarAppState.carHardwareModelInfo.collect {
                recomputeActiveProfile()
            }
        }

        detectorCollectorJob = scope.launch {
            RadarAppState.unidenConnectionState.collect { connState ->
                if (connState is UnidenConnectionState.Connected) {
                    val detectorLabel = connState.deviceName.trim().ifEmpty { "Uniden R8" }
                    val detectorAddr = connState.deviceAddress.trim().takeIf { it.isNotEmpty() }
                    recordLastDetectorForActiveVehicle(detectorLabel, detectorAddr)
                }
            }
        }

        registerHfpReceiver()
        bindHeadsetProxyIfPermitted()
        recomputeActiveProfile()
    }

    private fun recordLastDetectorForActiveVehicle(
        detectorLabel: String,
        detectorAddress: String?
    ) {
        val active = RadarAppState.activeVehicleProfile.value
        val nextAddress = detectorAddress ?: active.associatedDetectorAddress
        if (active.lastDetectorUsed == detectorLabel && active.associatedDetectorAddress == nextAddress) {
            return
        }
        val updated = active.copy(
            lastDetectorUsed = detectorLabel,
            associatedDetectorAddress = nextAddress
        )
        RadarAppState.applyActiveVehicleProfile(updated)
        scope.launch(Dispatchers.IO) {
            runCatching { settingsStore.saveVehicleProfile(updated) }
        }
    }

    fun refreshNow() {
        if (!isStarted) return
        if (headsetProxy == null) {
            bindHeadsetProxyIfPermitted()
        } else {
            refreshConnectedHeadsetDevice()
        }
        recomputeActiveProfile()
    }

    fun stop() {
        if (!isStarted) return
        isStarted = false
        carInfoCollectorJob?.cancel()
        carInfoCollectorJob = null
        profilesCollectorJob?.cancel()
        profilesCollectorJob = null
        detectorCollectorJob?.cancel()
        detectorCollectorJob = null
        if (receiverRegistered) {
            runCatching { context.unregisterReceiver(hfpReceiver) }
            receiverRegistered = false
        }
        headsetProxy?.let { proxy ->
            runCatching { bluetoothAdapter?.closeProfileProxy(BluetoothProfile.HEADSET, proxy) }
        }
        headsetProxy = null
        lastBtAddress = null
        lastBtName = null
    }

    private fun registerHfpReceiver() {
        if (receiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED)
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
        }
        runCatching {
            ContextCompat.registerReceiver(
                context,
                hfpReceiver,
                filter,
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
            receiverRegistered = true
        }.onFailure { err ->
            Log.w(TAG, "Failed to register HFP BroadcastReceiver: ${err.message}")
        }
    }

    @SuppressLint("MissingPermission")
    private fun bindHeadsetProxyIfPermitted() {
        if (!UnidenR8BleManager.hasBluetoothPermissions(context)) return
        val adapter = bluetoothAdapter ?: return
        if (!adapter.isEnabled) return
        runCatching {
            adapter.getProfileProxy(context, profileListener, BluetoothProfile.HEADSET)
        }.onFailure { err ->
            Log.w(TAG, "Unable to bind BluetoothHeadset proxy: ${err.message}")
        }
    }

    @SuppressLint("MissingPermission")
    private fun refreshConnectedHeadsetDevice() {
        if (!UnidenR8BleManager.hasBluetoothPermissions(context)) {
            lastBtAddress = null
            lastBtName = null
            recomputeActiveProfile()
            return
        }
        val connected = runCatching {
            headsetProxy?.connectedDevices.orEmpty()
        }.getOrElse { emptyList() }

        val eligible = connected.filter { device ->
            val name = runCatching { device.name }.getOrNull()
            val majorClass = runCatching { device.bluetoothClass?.majorDeviceClass ?: 0 }.getOrElse { 0 }
            !isIgnoredDetectorName(name) &&
                majorClass != BluetoothClass.Device.Major.WEARABLE &&
                !VehicleProfileClassifier.isWearableDevice(majorClass, name)
        }

        // Prefer a whitelisted car MAC if multiple non-wearable HFP devices are connected
        val savedProfiles = RadarAppState.vehicleProfiles.value
        val candidate = eligible.firstOrNull { device ->
            val addr = runCatching { device.address }.getOrNull()
            VehicleProfileClassifier.isWhitelistedBluetoothMac(addr, savedProfiles)
        } ?: eligible.firstOrNull()

        if (candidate != null) {
            applyDiscoveredBtDevice(candidate)
        } else {
            lastBtAddress = null
            lastBtName = null
            recomputeActiveProfile()
        }
    }

    @SuppressLint("MissingPermission")
    private fun applyDiscoveredBtDevice(device: BluetoothDevice) {
        if (!UnidenR8BleManager.hasBluetoothPermissions(context)) return
        val name = runCatching { device.name }.getOrNull()?.trim()
        val majorClass = runCatching { device.bluetoothClass?.majorDeviceClass ?: 0 }.getOrElse { 0 }
        if (isIgnoredDetectorName(name)) return
        if (majorClass == BluetoothClass.Device.Major.WEARABLE ||
            VehicleProfileClassifier.isWearableDevice(majorClass, name)
        ) {
            Log.d(TAG, "Ignoring WEARABLE (0x0700) Bluetooth device: $name")
            return
        }
        val address = runCatching { device.address }.getOrNull()?.trim()
        lastBtAddress = address?.takeIf { it.isNotEmpty() }
        lastBtName = name?.takeIf { it.isNotEmpty() }
        recomputeActiveProfile()
    }

    private fun recomputeActiveProfile(
        profilesOverride: Map<String, VehicleProfile>? = null
    ) {
        val currentProfiles = profilesOverride ?: RadarAppState.vehicleProfiles.value
        val identity = buildCombinedIdentity(
            btAddress = lastBtAddress,
            btName = lastBtName,
            carHardwareInfo = RadarAppState.carHardwareModelInfo.value
        )

        val isWhitelistedMatch = identity?.bluetoothAddress?.let { mac ->
            VehicleProfileClassifier.isWhitelistedBluetoothMac(mac, currentProfiles)
        } == true

        // Only surface connected vehicle identity when a whitelisted BT MAC or CarInfo is present;
        // strip unwhitelisted Bluetooth fields whenever CarInfo is present alongside untrusted BT.
        val effectiveConnectedIdentity = resolveEffectiveConnectedIdentity(
            identity = identity,
            profiles = currentProfiles
        )
        val previousConnectedIdentity = RadarAppState.connectedVehicleIdentity.value
        val hadTrustedBtConnection = previousConnectedIdentity?.bluetoothAddress != null
        val hasTrustedBtConnection = effectiveConnectedIdentity?.bluetoothAddress != null && isWhitelistedMatch

        RadarAppState.updateConnectedVehicleIdentity(effectiveConnectedIdentity)

        if (hadTrustedBtConnection && !hasTrustedBtConnection) {
            RadarAppState.notifyTelemetryTripEnded(TelemetryTripEndReason.TRUSTED_VEHICLE_BT_DISCONNECT)
        } else if (!hadTrustedBtConnection && hasTrustedBtConnection) {
            RadarAppState.notifyTelemetryTripResumed()
        }

        val previousProfile = RadarAppState.activeVehicleProfile.value

        if (effectiveConnectedIdentity != null) {
            val nowMs = System.currentTimeMillis()
            val (resolvedProfile, shouldPersist) = VehicleProfileClassifier.resolveActiveProfileForConnection(
                identity = effectiveConnectedIdentity,
                profiles = currentProfiles,
                nowMs = nowMs
            )
            lastAutoActivatedProfileId = resolvedProfile.id
            val meaningfulChange = hasMeaningfulProfileActivationChange(previousProfile, resolvedProfile)
            if (meaningfulChange) {
                RadarAppState.applyActiveVehicleProfile(resolvedProfile)
                val rentalSuffix = if (resolvedProfile.isRentalGuest) ", Guest" else ""
                RadarAppState.appendLog(
                    "VEHICLE",
                    "Auto-activated whitelisted profile: ${resolvedProfile.displayName} (${resolvedProfile.avatarModel.shortName}, cluster=${resolvedProfile.clusterTelemetryMode.shortLabel}$rentalSuffix)"
                )
            }
            val persistTimestampDue = meaningfulChange ||
                (nowMs - previousProfile.lastConnectedAtMs) >= LAST_CONNECTED_PERSIST_INTERVAL_MS
            if (shouldPersist && persistTimestampDue) {
                scope.launch(Dispatchers.IO) {
                    runCatching { settingsStore.saveVehicleProfile(resolvedProfile) }
                }
            }
        } else {
            // If a previously auto-activated whitelisted car disconnected, return cleanly to Standalone;
            // otherwise preserve any manual profile selection made in Garage.
            if (lastAutoActivatedProfileId != null && previousProfile.id == lastAutoActivatedProfileId) {
                lastAutoActivatedProfileId = null
                val standalone = currentProfiles[VehicleProfile.DEFAULT_STANDALONE_ID]
                    ?: currentProfiles[VehicleProfile.PRESET_MACH_E_ID]
                    ?: currentProfiles.values.firstOrNull()
                    ?: VehicleProfile.presetMachE()
                if (previousProfile != standalone) {
                    RadarAppState.applyActiveVehicleProfile(standalone)
                }
            } else {
                val refreshed = currentProfiles[previousProfile.id]
                    ?: currentProfiles[VehicleProfile.PRESET_MACH_E_ID]
                    ?: currentProfiles[VehicleProfile.DEFAULT_STANDALONE_ID]
                    ?: currentProfiles.values.firstOrNull()
                    ?: VehicleProfile.presetMachE()
                if (refreshed != previousProfile) {
                    RadarAppState.applyActiveVehicleProfile(refreshed)
                }
            }
        }
    }
}
