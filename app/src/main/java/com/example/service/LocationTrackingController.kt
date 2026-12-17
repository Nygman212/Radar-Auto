package com.example.service

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Looper
import androidx.core.content.ContextCompat
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal data class LocationCadence(
    val intervalMs: Long,
    val minUpdateIntervalMs: Long,
    val isStationaryPowerSave: Boolean
)

internal class LocationSpeedEnricher {
    private var lastSpeedSampleLocation: Location? = null

    fun enrich(incoming: Location, suppressSpeedDerivation: Boolean = false): Location {
        val copy = Location(incoming)
        if (suppressSpeedDerivation) {
            return copy
        }
        val prev = lastSpeedSampleLocation
        if (prev == null || incoming.time < prev.time) {
            lastSpeedSampleLocation = Location(incoming)
            return copy
        }
        val dtSec = (incoming.time - prev.time) / 1000.0
        if (copy.hasSpeed()) {
            lastSpeedSampleLocation = Location(incoming)
            return copy
        }
        if (dtSec >= 0.5) {
            lastSpeedSampleLocation = Location(incoming)
            val accuracyOk = !incoming.hasAccuracy() || incoming.accuracy <= 45f
            if (dtSec <= 10.0 && accuracyOk) {
                val distMeters = prev.distanceTo(incoming)
                val derivedMps = (distMeters / dtSec).toFloat()
                if (derivedMps in 0f..90f) {
                    copy.speed = if (derivedMps < 0.45f) 0f else derivedMps
                }
            }
        }
        return copy
    }

    fun reset() {
        lastSpeedSampleLocation = null
    }
}

/**
 * Coordinates Fused Location + fallback system [LocationManager] tracking, speed derivation,
 * and adaptive stationary vs. driving GPS polling cadence to reduce idle battery drain.
 */
internal class LocationTrackingController(
    private val context: Context,
    private val scope: CoroutineScope,
    private val onLocationSample: (Location) -> Unit,
    private val speedEnricher: LocationSpeedEnricher = LocationSpeedEnricher()
) {
    private val fusedLocationClient: FusedLocationProviderClient =
        LocationServices.getFusedLocationProviderClient(context)
    private val locationManager: LocationManager? =
        context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager

    private var locationTrackingStarted = false
    private var fallbackLocationRegistered = false
    private var fusedFixReceived = false
    private var locationFallbackWatchdogJob: Job? = null
    private var stationarySinceMs: Long? = null
    private var activeCadence: LocationCadence = ACTIVE_DRIVING_CADENCE
    @Volatile
    private var coldStartParkedPinActive: Boolean = false

    private val fusedLocationCallback = object : LocationCallback() {
        override fun onLocationResult(result: LocationResult) {
            result.lastLocation?.let { loc ->
                fusedFixReceived = true
                if (fallbackLocationRegistered) {
                    unregisterFallbackLocationListener()
                }
                onLocationSample(loc)
            }
        }
    }

    private val systemLocationListener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            onLocationSample(location)
        }

        override fun onProviderEnabled(provider: String) = Unit
        override fun onProviderDisabled(provider: String) = Unit
    }

    fun hasLocationPermission(): Boolean {
        return ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
    }

    @SuppressLint("MissingPermission")
    fun start() {
        if (!hasLocationPermission() || locationTrackingStarted) return

        activeCadence = ACTIVE_DRIVING_CADENCE
        stationarySinceMs = null
        locationTrackingStarted = true
        fusedFixReceived = false

        val fusedRegistered = requestFusedUpdates(activeCadence, fetchLastLocation = true)
        if (!fusedRegistered) {
            registerFallbackLocationListener()
            if (!fallbackLocationRegistered) {
                locationTrackingStarted = false
            }
        } else {
            locationFallbackWatchdogJob?.cancel()
            locationFallbackWatchdogJob = scope.launch {
                delay(10_000L)
                if (!fusedFixReceived && locationTrackingStarted && !fallbackLocationRegistered) {
                    registerFallbackLocationListener()
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    fun setColdStartParkedPinActive(active: Boolean) {
        val changed = coldStartParkedPinActive != active
        coldStartParkedPinActive = active
        if (changed) {
            speedEnricher.reset()
        }
        if (active && locationTrackingStarted && activeCadence != ACTIVE_DRIVING_CADENCE) {
            stationarySinceMs = null
            activeCadence = ACTIVE_DRIVING_CADENCE
            requestFusedUpdates(ACTIVE_DRIVING_CADENCE, fetchLastLocation = false)
        }
    }

    fun isColdStartParkedPinActive(): Boolean = coldStartParkedPinActive

    /**
     * Relaxes GPS update cadence gently when the vehicle has been stationary for 45+ seconds
     * with no active turn-by-turn route, and snaps immediately back to 1 Hz when moving or routing.
     */
    @SuppressLint("MissingPermission")
    fun updateMotionState(
        speedMph: Double,
        isNavigating: Boolean,
        nowMs: Long = System.currentTimeMillis(),
        allowExternalWake: Boolean = false
    ) {
        if (!locationTrackingStarted) return
        val wakeThresholdMph = if (coldStartParkedPinActive) {
            COLD_START_WAKE_SPEED_MPH
        } else {
            STATIONARY_THRESHOLD_MPH
        }
        val isExternalWake = allowExternalWake && speedMph.isFinite() && speedMph >= wakeThresholdMph
        if (!fusedFixReceived && !isExternalWake) return
        val cadenceSpeedMph = if (coldStartParkedPinActive && isExternalWake) {
            maxOf(speedMph, STATIONARY_THRESHOLD_MPH)
        } else {
            speedMph
        }
        val nextCadence = computeAdaptiveCadence(
            speedMph = cadenceSpeedMph,
            isNavigating = isNavigating || coldStartParkedPinActive,
            stationarySinceMs = stationarySinceMs,
            nowMs = nowMs
        ).also { (cadence, nextStationarySince) ->
            stationarySinceMs = nextStationarySince
        }.first

        if (nextCadence != activeCadence) {
            activeCadence = nextCadence
            requestFusedUpdates(nextCadence, fetchLastLocation = false)
        }
    }

    /**
     * Immediately wakes GPS polling out of [STATIONARY_CADENCE] (4,000ms) back to
     * [ACTIVE_DRIVING_CADENCE] (1,500ms) when external speed telemetry (car hardware speed or
     * Uniden R8 GPS speed >= 2.0 mph, or >= 0.5 mph during Cold-Start Parked-Pin Mode)
     * confirms movement while exiting a garage.
     */
    @SuppressLint("MissingPermission")
    fun wakeFromExternalSpeed(
        speedMph: Double,
        isNavigating: Boolean,
        nowMs: Long = System.currentTimeMillis()
    ) {
        val wakeThresholdMph = if (coldStartParkedPinActive) {
            COLD_START_WAKE_SPEED_MPH
        } else {
            STATIONARY_THRESHOLD_MPH
        }
        if (!speedMph.isFinite() || speedMph < wakeThresholdMph) return
        updateMotionState(
            speedMph = speedMph,
            isNavigating = isNavigating,
            nowMs = nowMs,
            allowExternalWake = true
        )
    }

    internal fun currentCadenceForTest(): LocationCadence = activeCadence

    @SuppressLint("MissingPermission")
    private fun requestFusedUpdates(cadence: LocationCadence, fetchLastLocation: Boolean): Boolean {
        val request = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, cadence.intervalMs)
            .setMinUpdateIntervalMillis(cadence.minUpdateIntervalMs)
            .build()

        return runCatching {
            if (fetchLastLocation && !coldStartParkedPinActive) {
                fusedLocationClient.lastLocation.addOnSuccessListener { lastLoc ->
                    if (lastLoc != null && !coldStartParkedPinActive) {
                        onLocationSample(lastLoc)
                    }
                }
            }
            fusedLocationClient.requestLocationUpdates(
                request,
                fusedLocationCallback,
                Looper.getMainLooper()
            )
            true
        }.getOrDefault(false)
    }

    @SuppressLint("MissingPermission")
    private fun registerFallbackLocationListener() {
        if (!hasLocationPermission() || fallbackLocationRegistered) return
        val lm = locationManager ?: return
        runCatching {
            when {
                runCatching { lm.isProviderEnabled(LocationManager.GPS_PROVIDER) }.getOrDefault(false) -> {
                    lm.requestLocationUpdates(
                        LocationManager.GPS_PROVIDER,
                        1_500L,
                        2f,
                        systemLocationListener,
                        Looper.getMainLooper()
                    )
                    fallbackLocationRegistered = true
                }
                runCatching { lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER) }.getOrDefault(false) -> {
                    lm.requestLocationUpdates(
                        LocationManager.NETWORK_PROVIDER,
                        2_500L,
                        5f,
                        systemLocationListener,
                        Looper.getMainLooper()
                    )
                    fallbackLocationRegistered = true
                }
            }
        }
    }

    private fun unregisterFallbackLocationListener() {
        if (!fallbackLocationRegistered) return
        fallbackLocationRegistered = false
        runCatching { locationManager?.removeUpdates(systemLocationListener) }
    }

    fun enrichLocationSpeed(
        incoming: Location,
        suppressSpeedDerivation: Boolean = coldStartParkedPinActive
    ): Location = speedEnricher.enrich(incoming, suppressSpeedDerivation)

    fun stop() {
        locationFallbackWatchdogJob?.cancel()
        locationFallbackWatchdogJob = null
        locationTrackingStarted = false
        fusedFixReceived = false
        stationarySinceMs = null
        coldStartParkedPinActive = false
        speedEnricher.reset()
        runCatching { fusedLocationClient.removeLocationUpdates(fusedLocationCallback) }
        unregisterFallbackLocationListener()
    }

    companion object {
        const val COLD_START_WAKE_SPEED_MPH = 0.5
        const val STATIONARY_THRESHOLD_MPH = 2.0
        const val STATIONARY_DWELL_MS = 45_000L

        val ACTIVE_DRIVING_CADENCE = LocationCadence(
            intervalMs = 1_500L,
            minUpdateIntervalMs = 1_000L,
            isStationaryPowerSave = false
        )

        val STATIONARY_CADENCE = LocationCadence(
            intervalMs = 4_000L,
            minUpdateIntervalMs = 2_000L,
            isStationaryPowerSave = true
        )

        internal fun computeAdaptiveCadence(
            speedMph: Double,
            isNavigating: Boolean,
            stationarySinceMs: Long?,
            nowMs: Long
        ): Pair<LocationCadence, Long?> {
            if (isNavigating || speedMph >= STATIONARY_THRESHOLD_MPH) {
                return ACTIVE_DRIVING_CADENCE to null
            }
            val since = stationarySinceMs ?: nowMs
            val isLongStationary = (nowMs - since) >= STATIONARY_DWELL_MS
            val cadence = if (isLongStationary) STATIONARY_CADENCE else ACTIVE_DRIVING_CADENCE
            return cadence to since
        }
    }
}
