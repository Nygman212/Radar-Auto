package com.example.auto

import android.Manifest
import android.location.Location
import androidx.car.app.CarContext
import androidx.car.app.OnRequestPermissionsListener
import androidx.car.app.hardware.CarHardwareManager
import androidx.car.app.hardware.common.CarValue
import androidx.car.app.hardware.common.OnCarDataAvailableListener
import androidx.car.app.hardware.info.Accelerometer
import androidx.car.app.hardware.info.CarHardwareLocation
import androidx.car.app.hardware.info.CarInfo
import androidx.car.app.hardware.info.CarSensors
import androidx.car.app.hardware.info.Compass
import androidx.car.app.hardware.info.EnergyLevel
import androidx.car.app.hardware.info.EnergyProfile
import androidx.car.app.hardware.info.Gyroscope
import androidx.car.app.hardware.info.Mileage
import androidx.car.app.hardware.info.Model
import androidx.car.app.hardware.info.Speed
import androidx.car.app.hardware.info.TollCard
import androidx.core.content.ContextCompat
import com.example.service.SelfModeDriveReplayEngine
import com.example.state.RadarAppState

/**
 * Session-scoped Android Auto `CarHardwareManager` telemetry multiplexer (`CarInfo` + `CarSensors`).
 *
 * Owned by [RadarCarAppService]'s `Session.lifecycle` (`ON_CREATE`/`ON_START` -> [attach],
 * `ON_DESTROY` -> [detach]) so listeners survive screen transitions without leaking [CarContext].
 *
 * Isolation guarantees:
 * - Guards all hardware registrations on `carContext.carAppApiLevel >= 3`.
 * - Partitions missing CarHardware permissions into a primary safe batch (`CAR_FUEL`,
 *   `CAR_MILEAGE`, `ACCESS_FINE_LOCATION`) and an isolated `CAR_SPEED` batch, invoking each
 *   `carContext.requestPermissions(...)` call inside its own `runCatching` block so Android 15+
 *   `CAR_SPEED` `SecurityException` restrictions (Issue 392934344) never abort `CAR_FUEL` or
 *   `CAR_MILEAGE` prompting or channel registration.
 * - Registers and unregisters every one of the 10 `CarInfo` / `CarSensors` channels inside its own
 *   independent `runCatching` block so a `SecurityException`, `IllegalStateException`, or
 *   `UnsupportedOperationException` on one channel logs to [CarHardwareSnoopLogger] without
 *   aborting any sibling channel.
 * - Preserves live speed and vehicle model forwarding to [RadarAppState.updateCarHardwareSpeedMps]
 *   and [RadarAppState.updateCarHardwareModelInfo] for `SpeedSourceArbitrator` and
 *   `TunnelDeadReckoningEngine`.
 */
class CarHardwareTelemetryBridge(
    private val carContext: CarContext
) {
    private var isAttached: Boolean = false
    private var sessionStarted: Boolean = false
    private var primaryPermissionsRequested: Boolean = false
    private var speedPermissionRequested: Boolean = false
    private var lowApiLogged: Boolean = false
    private var lastDarkMode: Boolean? = null

    private var modelFetched: Boolean = false
    private var energyProfileFetched: Boolean = false
    private var energyLevelRegistered: Boolean = false
    private var speedRegistered: Boolean = false
    private var mileageRegistered: Boolean = false
    private var tollRegistered: Boolean = false
    private var locationRegistered: Boolean = false
    private var accelerometerRegistered: Boolean = false
    private var gyroscopeRegistered: Boolean = false
    private var compassRegistered: Boolean = false

    private var carSensorsFallbackLogged: Boolean = false
    private val skippedChannels = mutableSetOf<CarHardwareChannel>()

    @Volatile
    private var lastDedicatedCarSpeedAtMs: Long = 0L
    @Volatile
    private var lastForwardedCarLocAtMs: Long = 0L

    /**
     * True when all `CarSensors` channels are unavailable/skipped and telemetry has fallen back
     * cleanly to `CarInfo` + phone GNSS/IMU sensors.
     */
    val isCarSensorsFallbackActive: Boolean
        get() = CAR_SENSOR_CHANNELS.all { it in skippedChannels }

    private val modelListener = OnCarDataAvailableListener<Model> { model ->
        runIsolatedCallback(CarHardwareChannel.MODEL, "onModelAvailable") {
            CarHardwareSnoopLogger.logModel(model)
            val make = model.manufacturer.value
            val modelName = model.name.value
            val year = model.year.value
            RadarAppState.updateCarHardwareModelInfo(
                make = make,
                model = modelName,
                year = year
            )
        }
    }

    private val energyProfileListener = OnCarDataAvailableListener<EnergyProfile> { profile ->
        runIsolatedCallback(CarHardwareChannel.ENERGY_PROFILE, "onEnergyProfileAvailable") {
            CarHardwareSnoopLogger.logEnergyProfile(profile)
            val fuelTypes = profile.fuelTypes
            if (fuelTypes.status == CarValue.STATUS_SUCCESS) {
                val list = fuelTypes.value
                if (list != null) {
                    RadarAppState.updateCarHardwareEnergyProfile(
                        isElectric = list.contains(EnergyProfile.FUEL_TYPE_ELECTRIC)
                    )
                }
            }
        }
    }

    private val energyLevelListener = OnCarDataAvailableListener<EnergyLevel> { level ->
        runIsolatedCallback(CarHardwareChannel.ENERGY_LEVEL, "onEnergyLevelAvailable") {
            val nowMs = System.currentTimeMillis()
            CarHardwareSnoopLogger.logEnergyLevel(level, nowMs = nowMs)
            val batteryPct = level.batteryPercent
                .takeIf { it.status == CarValue.STATUS_SUCCESS }
                ?.value
            val rangeRemainingMeters = level.rangeRemainingMeters
                .takeIf { it.status == CarValue.STATUS_SUCCESS }
                ?.value
            val isLow = level.energyIsLow
                .takeIf { it.status == CarValue.STATUS_SUCCESS }
                ?.value
            if (batteryPct != null || rangeRemainingMeters != null) {
                RadarAppState.updateCarHardwareEnergyLevel(
                    batteryPercent = batteryPct,
                    rangeRemainingMeters = rangeRemainingMeters,
                    isLow = isLow,
                    updatedAtMs = nowMs
                )
            }
        }
    }

    private val speedListener = OnCarDataAvailableListener<Speed> { speed ->
        runIsolatedCallback(CarHardwareChannel.SPEED, "onSpeedAvailable") {
            val nowMs = System.currentTimeMillis()
            CarHardwareSnoopLogger.logSpeed(speed, nowMs = nowMs)

            if (RadarAppState.isSimulationLoopActive.value ||
                SelfModeDriveReplayEngine.isRunning.value ||
                SelfModeDriveReplayEngine.isSyntheticReplayActive()
            ) {
                return@runIsolatedCallback
            }
            // Prefer head-unit displaySpeedMetersPerSecond (matches cluster/dash readout), falling back to rawSpeedMetersPerSecond.
            val vehicleSpeedMps = speed.displaySpeedMetersPerSecond.value?.toDouble()
                ?: speed.rawSpeedMetersPerSecond.value?.toDouble()
            if (vehicleSpeedMps != null && vehicleSpeedMps.isFinite() && vehicleSpeedMps >= 0.0) {
                lastDedicatedCarSpeedAtMs = nowMs
                RadarAppState.updateCarHardwareSpeedMps(vehicleSpeedMps, updatedAtMs = nowMs)
            }
        }
    }

    private val mileageListener = OnCarDataAvailableListener<Mileage> { mileage ->
        runIsolatedCallback(CarHardwareChannel.MILEAGE, "onMileageAvailable") {
            CarHardwareSnoopLogger.logMileage(mileage)
        }
    }

    private val tollListener = OnCarDataAvailableListener<TollCard> { tollCard ->
        runIsolatedCallback(CarHardwareChannel.TOLL_CARD, "onTollCardAvailable") {
            CarHardwareSnoopLogger.logTollCard(tollCard)
        }
    }

    private val carLocationListener = OnCarDataAvailableListener<CarHardwareLocation> { carLocation ->
        runIsolatedCallback(CarHardwareChannel.CAR_HARDWARE_LOCATION, "onCarHardwareLocationAvailable") {
            val nowMs = System.currentTimeMillis()
            CarHardwareSnoopLogger.logCarHardwareLocation(carLocation, nowMs = nowMs)

            if (RadarAppState.isSimulationLoopActive.value ||
                SelfModeDriveReplayEngine.isRunning.value ||
                SelfModeDriveReplayEngine.isSyntheticReplayActive()
            ) {
                return@runIsolatedCallback
            }

            val locCarValue = carLocation.location
            if (locCarValue.status != CarValue.STATUS_SUCCESS) return@runIsolatedCallback
            val carLoc = locCarValue.value ?: return@runIsolatedCallback
            if (!carLoc.latitude.isFinite() || !carLoc.longitude.isFinite()) return@runIsolatedCallback
            if (carLoc.latitude == 0.0 && carLoc.longitude == 0.0) return@runIsolatedCallback

            // When dedicated CAR_SPEED is denied or stale (> 3s), forward wheel-fused CarHardwareLocation.speed
            // into RadarAppState so TelemetrySpeedSource.CAR_HARDWARE stays live inside concrete garages.
            val dedicatedSpeedAgeMs = nowMs - lastDedicatedCarSpeedAtMs
            val dedicatedSpeedFresh = lastDedicatedCarSpeedAtMs > 0L &&
                dedicatedSpeedAgeMs in 0L..DEDICATED_CAR_SPEED_STALE_MS
            val accuracyValid = !carLoc.hasAccuracy() ||
                (carLoc.accuracy.isFinite() && carLoc.accuracy <= MAX_CAR_LOC_ACCURACY_METERS)
            if (!dedicatedSpeedFresh &&
                carLoc.hasSpeed() &&
                carLoc.speed.isFinite() &&
                carLoc.speed >= 0f &&
                accuracyValid
            ) {
                RadarAppState.updateCarHardwareSpeedMps(
                    speedMps = carLoc.speed.toDouble(),
                    updatedAtMs = nowMs
                )
            }

            // Throttle CAR_LOC forwarding to ~4-5 Hz (220 ms) while preserving full 10 Hz snoop logging above.
            val elapsedSinceForwardMs = nowMs - lastForwardedCarLocAtMs
            if (lastForwardedCarLocAtMs == 0L ||
                elapsedSinceForwardMs < 0L ||
                elapsedSinceForwardMs >= CAR_LOCATION_FORWARD_MIN_INTERVAL_MS
            ) {
                lastForwardedCarLocAtMs = nowMs
                val cloned = Location(carLoc).apply {
                    provider = CAR_HARDWARE_LOCATION_PROVIDER
                }
                RadarAppState.updateCarHardwareLocation(cloned, updatedAtMs = nowMs)
            }
        }
    }

    private val accelerometerListener = OnCarDataAvailableListener<Accelerometer> { accelerometer ->
        runIsolatedCallback(CarHardwareChannel.ACCELEROMETER, "onAccelerometerAvailable") {
            CarHardwareSnoopLogger.logAccelerometer(accelerometer)
        }
    }

    private val gyroscopeListener = OnCarDataAvailableListener<Gyroscope> { gyroscope ->
        runIsolatedCallback(CarHardwareChannel.GYROSCOPE, "onGyroscopeAvailable") {
            CarHardwareSnoopLogger.logGyroscope(gyroscope)
        }
    }

    private val compassListener = OnCarDataAvailableListener<Compass> { compass ->
        runIsolatedCallback(CarHardwareChannel.COMPASS, "onCompassAvailable") {
            CarHardwareSnoopLogger.logCompass(compass)
        }
    }

    /**
     * Attaches the bridge to the active Android Auto session. Safe to invoke on both `ON_CREATE`
     * and `ON_START`: opens the snoop session once, checks/requests missing CarHardware
     * permissions defensively, and registers any unattached `CarInfo` / `CarSensors` channels.
     */
    fun attach() {
        isAttached = true

        val currentDarkMode = runCatching { carContext.isDarkMode }.getOrDefault(false)
        if (!sessionStarted) {
            sessionStarted = true
            lastDarkMode = currentDarkMode
            CarHardwareSnoopLogger.startSession(carContext)
        } else if (lastDarkMode != currentDarkMode) {
            onDarkModeChanged(currentDarkMode)
        }

        val apiLevel = runCatching { carContext.carAppApiLevel }.getOrDefault(0)
        if (apiLevel < MIN_CAR_HARDWARE_API_LEVEL) {
            if (!lowApiLogged) {
                lowApiLogged = true
                for (channel in CarHardwareChannel.entries) {
                    CarHardwareSnoopLogger.logChannelStatus(
                        channel = channel,
                        status = CarHardwareChannelStatus.UNIMPLEMENTED,
                        detail = "carAppApiLevel=$apiLevel (< $MIN_CAR_HARDWARE_API_LEVEL)"
                    )
                }
                RadarAppState.appendLog(
                    "AUTO-HW",
                    "CarHardware telemetry skipped: carAppApiLevel=$apiLevel (< $MIN_CAR_HARDWARE_API_LEVEL)"
                )
            }
            return
        }

        checkAndRequestMissingPermissions()
        registerAllPendingChannels()
    }

    /**
     * Records a `CarContext.isDarkMode` / headlight transition inside the active snoop session.
     */
    fun onDarkModeChanged(isDarkMode: Boolean) {
        if (lastDarkMode == isDarkMode) return
        lastDarkMode = isDarkMode
        CarHardwareSnoopLogger.logDarkModeChanged(isDarkMode)
    }

    /**
     * Tears down all active `CarInfo` and `CarSensors` listeners, clears live `RadarAppState`
     * CarHardware speed/model caches, and writes the structured session footer to disk.
     */
    fun detach() {
        if (!isAttached && !sessionStarted) return
        isAttached = false

        val hardwareManager = runCatching {
            carContext.getCarService(CarHardwareManager::class.java)
        }.getOrNull()

        if (hardwareManager != null) {
            val carInfo = runCatching { hardwareManager.carInfo }.getOrNull()
            val carSensors = runCatching { hardwareManager.carSensors }.getOrNull()

            if (carInfo != null) {
                if (energyLevelRegistered) {
                    runCatching { carInfo.removeEnergyLevelListener(energyLevelListener) }
                }
                if (speedRegistered) {
                    runCatching { carInfo.removeSpeedListener(speedListener) }
                }
                if (mileageRegistered) {
                    runCatching { carInfo.removeMileageListener(mileageListener) }
                }
                if (tollRegistered) {
                    runCatching { carInfo.removeTollListener(tollListener) }
                }
            }

            if (carSensors != null) {
                if (locationRegistered) {
                    runCatching { carSensors.removeCarHardwareLocationListener(carLocationListener) }
                }
                if (accelerometerRegistered) {
                    runCatching { carSensors.removeAccelerometerListener(accelerometerListener) }
                }
                if (gyroscopeRegistered) {
                    runCatching { carSensors.removeGyroscopeListener(gyroscopeListener) }
                }
                if (compassRegistered) {
                    runCatching { carSensors.removeCompassListener(compassListener) }
                }
            }
        }

        modelFetched = false
        energyProfileFetched = false
        energyLevelRegistered = false
        speedRegistered = false
        mileageRegistered = false
        tollRegistered = false
        locationRegistered = false
        accelerometerRegistered = false
        gyroscopeRegistered = false
        compassRegistered = false
        primaryPermissionsRequested = false
        speedPermissionRequested = false
        lowApiLogged = false
        carSensorsFallbackLogged = false
        skippedChannels.clear()
        lastDedicatedCarSpeedAtMs = 0L
        lastForwardedCarLocAtMs = 0L

        RadarAppState.updateCarHardwareSpeedMps(null)
        RadarAppState.updateCarHardwareLocation(null)
        RadarAppState.updateCarHardwareEnergyLevel(null, null, null)
        RadarAppState.updateCarHardwareEnergyProfile(null)
        RadarAppState.updateCarHardwareModelInfo(make = null, model = null, year = null)

        if (sessionStarted) {
            sessionStarted = false
            CarHardwareSnoopLogger.endSession(
                reason = "SESSION_DESTROY",
                isDarkMode = lastDarkMode
            )
        }
    }

    private fun checkAndRequestMissingPermissions() {
        val permSnapshot = CarHardwareSnoopLogger.snapshotPermissions(carContext)
        val (primarySafeBatch, isolatedSpeedBatch) =
            partitionMissingCarHardwarePermissions(permSnapshot)

        if (primarySafeBatch.isNotEmpty()) {
            if (primaryPermissionsRequested) return
            primaryPermissionsRequested = true
            runCatching {
                carContext.requestPermissions(
                    primarySafeBatch,
                    OnRequestPermissionsListener { grantedPermissions, rejectedPermissions ->
                        if (!isAttached) return@OnRequestPermissionsListener
                        handlePermissionsCallback(
                            batchLabel = "primary",
                            grantedPermissions = grantedPermissions,
                            rejectedPermissions = rejectedPermissions
                        )
                        requestIsolatedSpeedPermission(isolatedSpeedBatch)
                    }
                )
            }.onFailure { err ->
                logRequestPermissionsFailure(batchLabel = "primary", err = err)
                requestIsolatedSpeedPermission(isolatedSpeedBatch)
            }
            return
        }

        requestIsolatedSpeedPermission(isolatedSpeedBatch)
    }

    private fun requestIsolatedSpeedPermission(isolatedSpeedBatch: List<String>) {
        if (!isAttached || isolatedSpeedBatch.isEmpty() || speedPermissionRequested) return
        speedPermissionRequested = true
        runCatching {
            carContext.requestPermissions(
                isolatedSpeedBatch,
                OnRequestPermissionsListener { grantedPermissions, rejectedPermissions ->
                    if (!isAttached) return@OnRequestPermissionsListener
                    handlePermissionsCallback(
                        batchLabel = "CAR_SPEED",
                        grantedPermissions = grantedPermissions,
                        rejectedPermissions = rejectedPermissions
                    )
                }
            )
        }.onFailure { err ->
            if (err is SecurityException) {
                CarHardwareSnoopLogger.logChannelStatus(
                    channel = CarHardwareChannel.SPEED,
                    status = CarHardwareChannelStatus.DENIED,
                    detail = "CAR_SPEED requestPermissions SecurityException: ${err.message ?: "restricted"}"
                )
            }
            logRequestPermissionsFailure(batchLabel = "CAR_SPEED", err = err)
        }
    }

    private fun handlePermissionsCallback(
        batchLabel: String,
        grantedPermissions: List<String>,
        rejectedPermissions: List<String>
    ) {
        val grantedSummary = grantedPermissions.joinToString(",") { it.substringAfterLast('.') }
            .ifEmpty { "none" }
        val rejectedSummary = rejectedPermissions.joinToString(",") { it.substringAfterLast('.') }
            .ifEmpty { "none" }
        RadarAppState.appendLog(
            "AUTO-HW",
            "CarHardware permissions callback ($batchLabel): granted=[$grantedSummary] rejected=[$rejectedSummary]"
        )
        logPermissionTransition(grantedPermissions, rejectedPermissions)
        if (grantedPermissions.isNotEmpty()) {
            // Allow channels previously skipped due to SecurityException to re-register now
            skippedChannels.clear()
            registerAllPendingChannels()
        }
    }

    private fun logRequestPermissionsFailure(batchLabel: String, err: Throwable) {
        val reason = when (err) {
            is SecurityException -> "SecurityException/DENIED"
            is IllegalStateException -> "IllegalStateException/UNAVAILABLE"
            is UnsupportedOperationException -> "UnsupportedOperationException/UNIMPLEMENTED"
            else -> err.javaClass.simpleName
        }
        RadarAppState.appendLog(
            "AUTO-HW",
            "carContext.requestPermissions ($batchLabel) skipped ($reason): ${err.message ?: "no detail"}"
        )
    }

    private fun logPermissionTransition(
        grantedPermissions: List<String>,
        rejectedPermissions: List<String>
    ) {
        val detail = "granted=[${grantedPermissions.joinToString(",") { it.substringAfterLast('.') }}] " +
            "rejected=[${rejectedPermissions.joinToString(",") { it.substringAfterLast('.') }}]"
        for (rejected in rejectedPermissions) {
            when (rejected) {
                CarHardwareSnoopLogger.PERMISSION_CAR_SPEED -> {
                    CarHardwareSnoopLogger.logChannelStatus(
                        channel = CarHardwareChannel.SPEED,
                        status = CarHardwareChannelStatus.DENIED,
                        detail = "CAR_SPEED rejected ($detail)"
                    )
                }
                CarHardwareSnoopLogger.PERMISSION_CAR_FUEL -> {
                    CarHardwareSnoopLogger.logChannelStatus(
                        channel = CarHardwareChannel.ENERGY_LEVEL,
                        status = CarHardwareChannelStatus.DENIED,
                        detail = "CAR_FUEL rejected ($detail)"
                    )
                }
                CarHardwareSnoopLogger.PERMISSION_CAR_MILEAGE -> {
                    CarHardwareSnoopLogger.logChannelStatus(
                        channel = CarHardwareChannel.MILEAGE,
                        status = CarHardwareChannelStatus.DENIED,
                        detail = "CAR_MILEAGE rejected ($detail)"
                    )
                }
                Manifest.permission.ACCESS_FINE_LOCATION -> {
                    CarHardwareSnoopLogger.logChannelStatus(
                        channel = CarHardwareChannel.CAR_HARDWARE_LOCATION,
                        status = CarHardwareChannelStatus.DENIED,
                        detail = "ACCESS_FINE_LOCATION rejected ($detail)"
                    )
                }
            }
        }
    }

    private fun registerAllPendingChannels() {
        val hardwareManager = runCatching {
            carContext.getCarService(CarHardwareManager::class.java)
        }.getOrElse { err ->
            logManagerFailure(err, "getCarService(CarHardwareManager)")
            return
        }

        val executor = runCatching { ContextCompat.getMainExecutor(carContext) }.getOrElse { err ->
            logManagerFailure(err, "getMainExecutor")
            return
        }

        val carInfo = runCatching { hardwareManager.carInfo }.getOrElse { err ->
            logCarInfoGroupFailure(err)
            null
        }
        if (carInfo != null) {
            registerCarInfoChannels(carInfo, executor)
        }

        val carSensors = runCatching { hardwareManager.carSensors }.getOrElse { err ->
            logCarSensorsGroupFailure(err)
            null
        }
        if (carSensors != null) {
            registerCarSensorChannels(carSensors, executor)
            if (isCarSensorsFallbackActive) {
                logCarSensorsFallbackOnce("all sensor channels unavailable/skipped")
            }
        } else {
            logCarSensorsFallbackOnce("CarSensors binding unavailable")
        }
    }

    private fun registerCarInfoChannels(
        carInfo: CarInfo,
        executor: java.util.concurrent.Executor
    ) {
        // 1. Model (one-shot fetch)
        if (!modelFetched && CarHardwareChannel.MODEL !in skippedChannels) {
            runIsolatedChannelRegistration(CarHardwareChannel.MODEL, "fetchModel") {
                carInfo.fetchModel(executor, modelListener)
                modelFetched = true
            }
        }

        // 2. EnergyProfile (one-shot fetch)
        if (!energyProfileFetched && CarHardwareChannel.ENERGY_PROFILE !in skippedChannels) {
            runIsolatedChannelRegistration(CarHardwareChannel.ENERGY_PROFILE, "fetchEnergyProfile") {
                carInfo.fetchEnergyProfile(executor, energyProfileListener)
                energyProfileFetched = true
            }
        }

        // 3. EnergyLevel (continuous listener)
        if (!energyLevelRegistered && CarHardwareChannel.ENERGY_LEVEL !in skippedChannels) {
            runIsolatedChannelRegistration(CarHardwareChannel.ENERGY_LEVEL, "addEnergyLevelListener") {
                carInfo.addEnergyLevelListener(executor, energyLevelListener)
                energyLevelRegistered = true
            }
        }

        // 4. Speed (continuous listener -> feeds RadarAppState wheel-speed fallback)
        if (!speedRegistered && CarHardwareChannel.SPEED !in skippedChannels) {
            runIsolatedChannelRegistration(CarHardwareChannel.SPEED, "addSpeedListener") {
                carInfo.addSpeedListener(executor, speedListener)
                speedRegistered = true
            }
        }

        // 5. Mileage (continuous listener)
        if (!mileageRegistered && CarHardwareChannel.MILEAGE !in skippedChannels) {
            runIsolatedChannelRegistration(CarHardwareChannel.MILEAGE, "addMileageListener") {
                carInfo.addMileageListener(executor, mileageListener)
                mileageRegistered = true
            }
        }

        // 6. TollCard (continuous listener)
        if (!tollRegistered && CarHardwareChannel.TOLL_CARD !in skippedChannels) {
            runIsolatedChannelRegistration(CarHardwareChannel.TOLL_CARD, "addTollListener") {
                carInfo.addTollListener(executor, tollListener)
                tollRegistered = true
            }
        }
    }

    private fun registerCarSensorChannels(
        carSensors: CarSensors,
        executor: java.util.concurrent.Executor
    ) {
        // 7. CarHardwareLocation (continuous listener)
        if (!locationRegistered && CarHardwareChannel.CAR_HARDWARE_LOCATION !in skippedChannels) {
            runIsolatedChannelRegistration(
                CarHardwareChannel.CAR_HARDWARE_LOCATION,
                "addCarHardwareLocationListener"
            ) {
                carSensors.addCarHardwareLocationListener(
                    CarSensors.UPDATE_RATE_NORMAL,
                    executor,
                    carLocationListener
                )
                locationRegistered = true
            }
        }

        // 8. Accelerometer (continuous listener, rate-throttled inside CarHardwareSnoopLogger)
        if (!accelerometerRegistered && CarHardwareChannel.ACCELEROMETER !in skippedChannels) {
            runIsolatedChannelRegistration(
                CarHardwareChannel.ACCELEROMETER,
                "addAccelerometerListener"
            ) {
                carSensors.addAccelerometerListener(
                    CarSensors.UPDATE_RATE_NORMAL,
                    executor,
                    accelerometerListener
                )
                accelerometerRegistered = true
            }
        }

        // 9. Gyroscope (continuous listener, rate-throttled inside CarHardwareSnoopLogger)
        if (!gyroscopeRegistered && CarHardwareChannel.GYROSCOPE !in skippedChannels) {
            runIsolatedChannelRegistration(
                CarHardwareChannel.GYROSCOPE,
                "addGyroscopeListener"
            ) {
                carSensors.addGyroscopeListener(
                    CarSensors.UPDATE_RATE_NORMAL,
                    executor,
                    gyroscopeListener
                )
                gyroscopeRegistered = true
            }
        }

        // 10. Compass (continuous listener, rate-throttled inside CarHardwareSnoopLogger)
        if (!compassRegistered && CarHardwareChannel.COMPASS !in skippedChannels) {
            runIsolatedChannelRegistration(
                CarHardwareChannel.COMPASS,
                "addCompassListener"
            ) {
                carSensors.addCompassListener(
                    CarSensors.UPDATE_RATE_NORMAL,
                    executor,
                    compassListener
                )
                compassRegistered = true
            }
        }
    }

    private inline fun runIsolatedChannelRegistration(
        channel: CarHardwareChannel,
        operation: String,
        block: () -> Unit
    ) {
        runCatching {
            block()
        }.onFailure { err ->
            when (err) {
                is SecurityException -> {
                    skippedChannels.add(channel)
                    CarHardwareSnoopLogger.logChannelException(
                        channel = channel,
                        throwable = err,
                        detail = "$operation denied"
                    )
                    if (channel == CarHardwareChannel.SPEED) {
                        RadarAppState.appendLog(
                            "AUTO-SPEED",
                            "CAR_SPEED denied by head unit; wheel-speed fallback disabled"
                        )
                    }
                }
                is UnsupportedOperationException -> {
                    skippedChannels.add(channel)
                    CarHardwareSnoopLogger.logChannelException(
                        channel = channel,
                        throwable = err,
                        detail = "$operation unsupported"
                    )
                }
                is IllegalStateException -> {
                    // Transient lifecycle/host state error: log UNAVAILABLE and allow retry on ON_START
                    CarHardwareSnoopLogger.logChannelException(
                        channel = channel,
                        throwable = err,
                        detail = "$operation unavailable"
                    )
                }
                else -> {
                    skippedChannels.add(channel)
                    CarHardwareSnoopLogger.logChannelException(
                        channel = channel,
                        throwable = err,
                        detail = "$operation failed"
                    )
                }
            }
        }
    }

    private fun logManagerFailure(err: Throwable, operation: String) {
        for (channel in CarHardwareChannel.entries) {
            if (channel !in skippedChannels) {
                CarHardwareSnoopLogger.logChannelException(
                    channel = channel,
                    throwable = err,
                    detail = operation
                )
                if (err is SecurityException || err is UnsupportedOperationException) {
                    skippedChannels.add(channel)
                }
            }
        }
        RadarAppState.appendLog(
            "AUTO-HW",
            "CarHardwareManager unavailable ($operation): ${err.javaClass.simpleName}"
        )
    }

    private fun logCarInfoGroupFailure(err: Throwable) {
        val infoChannels = listOf(
            CarHardwareChannel.MODEL,
            CarHardwareChannel.ENERGY_PROFILE,
            CarHardwareChannel.ENERGY_LEVEL,
            CarHardwareChannel.SPEED,
            CarHardwareChannel.MILEAGE,
            CarHardwareChannel.TOLL_CARD
        )
        for (channel in infoChannels) {
            if (channel !in skippedChannels) {
                CarHardwareSnoopLogger.logChannelException(
                    channel = channel,
                    throwable = err,
                    detail = "carInfo"
                )
                if (err is SecurityException || err is UnsupportedOperationException) {
                    skippedChannels.add(channel)
                }
            }
        }
    }

    private inline fun runIsolatedCallback(
        channel: CarHardwareChannel,
        operation: String,
        block: () -> Unit
    ) {
        runCatching {
            block()
        }.onFailure { err ->
            CarHardwareSnoopLogger.logChannelException(
                channel = channel,
                throwable = err,
                detail = "$operation callback failed"
            )
            if (channel in CAR_SENSOR_CHANNELS) {
                logCarSensorsFallbackOnce("$operation threw ${err.javaClass.simpleName}")
            }
        }
    }

    private fun logCarSensorsGroupFailure(err: Throwable) {
        for (channel in CAR_SENSOR_CHANNELS) {
            if (channel !in skippedChannels) {
                CarHardwareSnoopLogger.logChannelException(
                    channel = channel,
                    throwable = err,
                    detail = "carSensors"
                )
                if (err is SecurityException || err is UnsupportedOperationException || err !is IllegalStateException) {
                    skippedChannels.add(channel)
                }
            }
        }
        logCarSensorsFallbackOnce("carSensors threw ${err.javaClass.simpleName}")
    }

    private fun logCarSensorsFallbackOnce(reason: String) {
        if (carSensorsFallbackLogged) return
        carSensorsFallbackLogged = true
        RadarAppState.appendLog(
            "AUTO-HW",
            "CarSensors fallback active ($reason); continuing with CarInfo + phone GNSS/IMU"
        )
    }

    companion object {
        private const val MIN_CAR_HARDWARE_API_LEVEL: Int = 3
        const val CAR_HARDWARE_LOCATION_PROVIDER: String = "car_hardware"
        private const val DEDICATED_CAR_SPEED_STALE_MS: Long = 3_000L
        private const val CAR_LOCATION_FORWARD_MIN_INTERVAL_MS: Long = 220L
        private const val MAX_CAR_LOC_ACCURACY_METERS: Float = 25f

        private val CAR_SENSOR_CHANNELS: List<CarHardwareChannel> = listOf(
            CarHardwareChannel.CAR_HARDWARE_LOCATION,
            CarHardwareChannel.ACCELEROMETER,
            CarHardwareChannel.GYROSCOPE,
            CarHardwareChannel.COMPASS
        )

        private val PRIMARY_SAFE_PERMISSIONS: List<String> = listOf(
            CarHardwareSnoopLogger.PERMISSION_CAR_FUEL,
            CarHardwareSnoopLogger.PERMISSION_CAR_MILEAGE,
            Manifest.permission.ACCESS_FINE_LOCATION
        )

        /**
         * Pure-JVM helper partitioning missing CarHardware permissions into a primary safe batch
         * (`CAR_FUEL`, `CAR_MILEAGE`, `ACCESS_FINE_LOCATION` — strictly excluding `CAR_SPEED`) and
         * an isolated `CAR_SPEED` batch so Android 15+ `SecurityException` restrictions on
         * `CAR_SPEED` (Issue 392934344) never abort `CAR_FUEL` or `CAR_MILEAGE` permission prompts.
         */
        internal fun partitionMissingCarHardwarePermissions(
            permSnapshot: Map<String, Boolean>
        ): Pair<List<String>, List<String>> {
            val primarySafeBatch = PRIMARY_SAFE_PERMISSIONS.filter { permSnapshot[it] != true }
            val isolatedSpeedBatch =
                if (permSnapshot[CarHardwareSnoopLogger.PERMISSION_CAR_SPEED] != true) {
                    listOf(CarHardwareSnoopLogger.PERMISSION_CAR_SPEED)
                } else {
                    emptyList()
                }
            return primarySafeBatch to isolatedSpeedBatch
        }
    }
}
