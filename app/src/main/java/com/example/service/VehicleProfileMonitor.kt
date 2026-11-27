package com.example.service

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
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
    }

    private var headsetProxy: BluetoothHeadset? = null
    private var receiverRegistered = false
    private var isStarted = false
    private var lastBtAddress: String? = null
    private var lastBtName: String? = null
    private var carInfoCollectorJob: Job? = null
    private var profilesCollectorJob: Job? = null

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

        profilesCollectorJob = scope.launch {
            settingsStore.vehicleProfilesFlow.collect { profiles ->
                RadarAppState.updateVehicleProfiles(profiles)
                recomputeActiveProfile(profilesOverride = profiles)
            }
        }

        carInfoCollectorJob = scope.launch {
            RadarAppState.carHardwareModelInfo.collect {
                recomputeActiveProfile()
            }
        }

        registerHfpReceiver()
        bindHeadsetProxyIfPermitted()
        recomputeActiveProfile()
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

        val candidate = connected.firstOrNull { device ->
            val name = runCatching { device.name }.getOrNull()
            !isIgnoredDetectorName(name)
        }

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
        if (isIgnoredDetectorName(name)) return
        val address = runCatching { device.address }.getOrNull()?.trim()
        lastBtAddress = address?.takeIf { it.isNotEmpty() }
        lastBtName = name?.takeIf { it.isNotEmpty() }
        recomputeActiveProfile()
    }

    private fun recomputeActiveProfile(
        profilesOverride: Map<String, VehicleProfile>? = null
    ) {
        val identity = buildCombinedIdentity(
            btAddress = lastBtAddress,
            btName = lastBtName,
            carHardwareInfo = RadarAppState.carHardwareModelInfo.value
        )
        RadarAppState.updateConnectedVehicleIdentity(identity)

        val currentProfiles = profilesOverride ?: RadarAppState.vehicleProfiles.value
        val (resolvedProfile, shouldPersist) = if (identity != null) {
            VehicleProfileClassifier.matchOrCreateProfile(identity, currentProfiles)
        } else {
            val standalone = currentProfiles[VehicleProfile.DEFAULT_STANDALONE_ID]
                ?: VehicleProfile.defaultStandalone()
            standalone to false
        }

        val previousProfile = RadarAppState.activeVehicleProfile.value
        if (previousProfile != resolvedProfile) {
            RadarAppState.applyActiveVehicleProfile(resolvedProfile)
            val rentalSuffix = if (resolvedProfile.isRentalGuest) ", Rental/Guest" else ""
            RadarAppState.appendLog(
                "VEHICLE",
                "Active profile: ${resolvedProfile.displayName} (${resolvedProfile.avatarModel.shortName}, cluster=${resolvedProfile.clusterTelemetryMode.shortLabel}$rentalSuffix)"
            )
        }

        if (shouldPersist) {
            scope.launch(Dispatchers.IO) {
                runCatching { settingsStore.saveVehicleProfile(resolvedProfile) }
            }
        }
    }
}
