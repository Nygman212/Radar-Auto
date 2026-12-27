package com.example

import android.Manifest
import com.example.auto.CarHardwareSnoopLogger
import com.example.auto.CarHardwareTelemetryBridge
import com.example.auto.CarMapOverlayRenderer
import com.example.auto.TurnSubPillBinder
import com.example.phone.PermissionStatusSnapshot
import com.example.phone.buildAndroidAutoCarDataHealthItem
import com.example.phone.buildRequiredPhoneStartupPermissions
import com.example.phone.formatCockpitEvEfficiencySummary
import com.example.service.AddressDisplayFormatter
import com.example.service.DrivingEnvironmentMode
import com.example.service.LocationDrivingModeClassifier
import com.example.service.RadarForegroundService
import com.example.service.RoadControlLearningEngine
import com.example.service.RouteBreadcrumbRepository
import com.example.service.SpeedLimitProvider
import com.example.state.DriverMode
import com.example.state.EvEfficiencyUnit
import com.example.state.EvTelemetryState
import com.example.state.RadarHudSettings
import com.example.state.RoadControlSource
import com.example.state.RoadControlStatus
import com.example.state.RoadControlType
import com.example.state.UpcomingRoadControl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM JUnit 4 verification suite for Step 118.11.21.8 Final (Build 118).
 *
 * Strictly zero Robolectric and zero unmocked Android framework calls (`isReturnDefaultValues`
 * is intentionally not enabled in `app/build.gradle.kts`).
 */
class Step11218VerificationTest {

    // -------------------------------------------------------------------------
    // Test 1: Startup & Bridge CarHardware Permissions + Health Item
    // -------------------------------------------------------------------------
    @Test
    fun startupAndBridgePermissions_includeCarFuelAndMileageUnconditionally_andIsolateCarSpeed() {
        val permsApi35 = buildRequiredPhoneStartupPermissions(sdkInt = 35)
        assertTrue(permsApi35.contains(CarHardwareSnoopLogger.PERMISSION_CAR_FUEL))
        assertTrue(permsApi35.contains(CarHardwareSnoopLogger.PERMISSION_CAR_MILEAGE))
        assertFalse(permsApi35.contains(CarHardwareSnoopLogger.PERMISSION_CAR_SPEED))
        assertTrue(permsApi35.contains(Manifest.permission.BLUETOOTH_SCAN))
        assertTrue(permsApi35.contains(Manifest.permission.BLUETOOTH_CONNECT))
        assertTrue(permsApi35.contains(Manifest.permission.POST_NOTIFICATIONS))
        assertTrue(permsApi35.contains(Manifest.permission.ACCESS_FINE_LOCATION))
        assertTrue(permsApi35.contains(Manifest.permission.RECORD_AUDIO))

        val permsApi30 = buildRequiredPhoneStartupPermissions(sdkInt = 30)
        assertTrue(permsApi30.contains(CarHardwareSnoopLogger.PERMISSION_CAR_FUEL))
        assertTrue(permsApi30.contains(CarHardwareSnoopLogger.PERMISSION_CAR_MILEAGE))
        assertFalse(permsApi30.contains(CarHardwareSnoopLogger.PERMISSION_CAR_SPEED))
        assertFalse(permsApi30.contains(Manifest.permission.BLUETOOTH_SCAN))
        assertFalse(permsApi30.contains(Manifest.permission.BLUETOOTH_CONNECT))
        assertFalse(permsApi30.contains(Manifest.permission.POST_NOTIFICATIONS))
        assertTrue(permsApi30.contains(Manifest.permission.ACCESS_FINE_LOCATION))
        assertTrue(permsApi30.contains(Manifest.permission.RECORD_AUDIO))

        val defaultSnapshot = PermissionStatusSnapshot(
            fineLocationGranted = true,
            bluetoothScanGranted = true,
            bluetoothConnectGranted = true,
            postNotificationsGranted = true,
            recordAudioGranted = true
        )
        assertTrue(defaultSnapshot.allCarDataGranted)
        assertTrue(defaultSnapshot.allCoreGranted)
        assertTrue(defaultSnapshot.canStartForegroundService)

        val deniedFuelSnapshot = PermissionStatusSnapshot(
            fineLocationGranted = true,
            bluetoothScanGranted = true,
            bluetoothConnectGranted = true,
            postNotificationsGranted = true,
            recordAudioGranted = true,
            carFuelGranted = false,
            carMileageGranted = true
        )
        assertFalse(deniedFuelSnapshot.allCarDataGranted)
        assertFalse(deniedFuelSnapshot.allCoreGranted)
        assertTrue(deniedFuelSnapshot.canStartForegroundService)

        val (primarySafeBatch, isolatedSpeedBatch) =
            CarHardwareTelemetryBridge.partitionMissingCarHardwarePermissions(
                permSnapshot = mapOf(
                    CarHardwareSnoopLogger.PERMISSION_CAR_FUEL to false,
                    CarHardwareSnoopLogger.PERMISSION_CAR_MILEAGE to false,
                    Manifest.permission.ACCESS_FINE_LOCATION to false,
                    CarHardwareSnoopLogger.PERMISSION_CAR_SPEED to false
                )
            )
        assertEquals(
            listOf(
                CarHardwareSnoopLogger.PERMISSION_CAR_FUEL,
                CarHardwareSnoopLogger.PERMISSION_CAR_MILEAGE,
                Manifest.permission.ACCESS_FINE_LOCATION
            ),
            primarySafeBatch
        )
        assertFalse(primarySafeBatch.contains(CarHardwareSnoopLogger.PERMISSION_CAR_SPEED))
        assertEquals(listOf(CarHardwareSnoopLogger.PERMISSION_CAR_SPEED), isolatedSpeedBatch)

        val healthOkBoth = buildAndroidAutoCarDataHealthItem(
            carFuelGranted = true,
            carMileageGranted = true
        )
        assertTrue(healthOkBoth.isOk)

        val healthOkFuelOnly = buildAndroidAutoCarDataHealthItem(
            carFuelGranted = true,
            carMileageGranted = false
        )
        assertTrue(healthOkFuelOnly.isOk)

        val healthDeniedFuel = buildAndroidAutoCarDataHealthItem(
            carFuelGranted = false,
            carMileageGranted = true
        )
        assertFalse(healthDeniedFuel.isOk)
    }

    // -------------------------------------------------------------------------
    // Test 2: EV Efficiency Readout Auto-Hide vs 0.0 mi Warmup
    // -------------------------------------------------------------------------
    @Test
    fun evEfficiencyReadout_autoHidesWithoutLiveEnergyFeed_andPreservesZeroMileWarmupWhenFed() {
        val nowMs = 1_700_000_000_000L

        val emptyFeedEv = EvTelemetryState(
            isElectricSourceActive = true,
            batteryPercent = null,
            currentRangeMiles = null,
            tripAvgMiPerKwh = null,
            recentWindowMiPerKwh = null,
            updatedAtMs = nowMs
        )
        assertFalse(TurnSubPillBinder.hasLiveEvEnergyFeed(emptyFeedEv, nowMs))
        assertFalse(TurnSubPillBinder.hasActiveEvEfficiencyReadout(emptyFeedEv, nowMs))
        assertEquals(
            "",
            TurnSubPillBinder.formatEvEfficiencySummary(
                evTelemetry = emptyFeedEv,
                useMetricUnits = false,
                nowMs = nowMs,
                efficiencyUnit = EvEfficiencyUnit.MI_PER_KWH
            )
        )
        assertEquals(
            "",
            formatCockpitEvEfficiencySummary(
                evTelemetry = emptyFeedEv,
                useMetricUnits = false,
                nowMs = nowMs,
                efficiencyUnit = EvEfficiencyUnit.MI_PER_KWH
            )
        )

        val warmupBatteryOnly = EvTelemetryState(
            isElectricSourceActive = true,
            batteryPercent = 62.0f,
            currentRangeMiles = null,
            tripAvgMiPerKwh = null,
            recentWindowMiPerKwh = null,
            updatedAtMs = nowMs - 5_000L
        )
        assertTrue(TurnSubPillBinder.hasLiveEvEnergyFeed(warmupBatteryOnly, nowMs))
        assertTrue(TurnSubPillBinder.hasActiveEvEfficiencyReadout(warmupBatteryOnly, nowMs))
        assertEquals(
            "Avg: -.- • Ins: -.-",
            TurnSubPillBinder.formatEvEfficiencySummary(
                evTelemetry = warmupBatteryOnly,
                useMetricUnits = false,
                nowMs = nowMs,
                efficiencyUnit = EvEfficiencyUnit.MI_PER_KWH
            )
        )

        val warmupRangeOnly = EvTelemetryState(
            isElectricSourceActive = true,
            batteryPercent = null,
            currentRangeMiles = 248.0,
            tripAvgMiPerKwh = null,
            recentWindowMiPerKwh = null,
            updatedAtMs = nowMs - 5_000L
        )
        assertTrue(TurnSubPillBinder.hasLiveEvEnergyFeed(warmupRangeOnly, nowMs))
        assertEquals(
            "Avg: -.- • Ins: -.-",
            TurnSubPillBinder.formatEvEfficiencySummary(
                evTelemetry = warmupRangeOnly,
                useMetricUnits = false,
                nowMs = nowMs,
                efficiencyUnit = EvEfficiencyUnit.MI_PER_KWH
            )
        )

        val numericFed = warmupBatteryOnly.copy(
            currentRangeMiles = 248.0,
            tripAvgMiPerKwh = 3.4,
            recentWindowMiPerKwh = 3.7
        )
        assertEquals(
            "Avg: 3.4 • Ins: 3.7",
            TurnSubPillBinder.formatEvEfficiencySummary(
                evTelemetry = numericFed,
                useMetricUnits = false,
                nowMs = nowMs,
                efficiencyUnit = EvEfficiencyUnit.MI_PER_KWH
            )
        )
    }

    // -------------------------------------------------------------------------
    // Test 3: Free-Drive Parcel House-Number Sanitizer
    // -------------------------------------------------------------------------
    @Test
    fun freeDriveRoadSanitizer_stripsMovingParcelNumbers_whilePreservingRoutesOrdinalsParkedAndActiveNav() {
        assertEquals(
            "E Linton Blvd",
            AddressDisplayFormatter.sanitizeFreeDriveRoadForSpeed(
                rawRoad = "100 E Linton Blvd",
                speedMph = 35.0,
                isActiveNavigation = false,
                isLockedFavoriteOrGarage = false
            )
        )
        assertEquals(
            "Glades Rd",
            AddressDisplayFormatter.sanitizeFreeDriveRoadForSpeed(
                rawRoad = "2499 Glades Rd",
                speedMph = 35.0,
                isActiveNavigation = false,
                isLockedFavoriteOrGarage = false
            )
        )
        assertEquals(
            "Northwest 31st Court",
            AddressDisplayFormatter.sanitizeFreeDriveRoadForSpeed(
                rawRoad = "6156 Northwest 31st Court",
                speedMph = 35.0,
                isActiveNavigation = false,
                isLockedFavoriteOrGarage = false
            )
        )
        assertEquals(
            "808 • Glades Rd",
            AddressDisplayFormatter.sanitizeFreeDriveRoadForSpeed(
                rawRoad = "808 • 2499 Glades Rd",
                speedMph = 35.0,
                isActiveNavigation = false,
                isLockedFavoriteOrGarage = false
            )
        )

        // Preserved placeholders, route shields, cardinals, and ordinal/numbered streets
        val preservedAtSpeed = listOf(
            "Unknown",
            "95 S",
            "I-95 S",
            "US-1 N",
            "SR-808",
            "A1A",
            "NW 2nd St",
            "NW 31st Ct",
            "5th Ave"
        )
        for (road in preservedAtSpeed) {
            assertEquals(
                "Expected '$road' to be preserved at 35 mph",
                road,
                AddressDisplayFormatter.sanitizeFreeDriveRoadForSpeed(
                    rawRoad = road,
                    speedMph = 35.0,
                    isActiveNavigation = false,
                    isLockedFavoriteOrGarage = false
                )
            )
        }

        // Parked / crawl Free Drive preserves parcel number
        assertEquals(
            "2499 Glades Rd",
            AddressDisplayFormatter.sanitizeFreeDriveRoadForSpeed(
                rawRoad = "2499 Glades Rd",
                speedMph = 0.0,
                isActiveNavigation = false,
                isLockedFavoriteOrGarage = false
            )
        )
        assertEquals(
            "2499 Glades Rd",
            AddressDisplayFormatter.sanitizeFreeDriveRoadForSpeed(
                rawRoad = "2499 Glades Rd",
                speedMph = 4.5,
                isActiveNavigation = false,
                isLockedFavoriteOrGarage = false
            )
        )

        // Locked favorite / garage preserves parcel number at moving speed
        assertEquals(
            "18 Vermont Ave",
            AddressDisplayFormatter.sanitizeFreeDriveRoadForSpeed(
                rawRoad = "18 Vermont Ave",
                speedMph = 35.0,
                isActiveNavigation = false,
                isLockedFavoriteOrGarage = true
            )
        )

        // Active Navigation arrival house number preserved
        assertEquals(
            "18 Vermont Ave",
            AddressDisplayFormatter.sanitizeFreeDriveRoadForSpeed(
                rawRoad = "18 Vermont Ave",
                speedMph = 35.0,
                isActiveNavigation = true,
                isLockedFavoriteOrGarage = false
            )
        )
    }

    // -------------------------------------------------------------------------
    // Test 4: Free-Drive Regime Unstick + Moving House-Number Snap Hold
    // -------------------------------------------------------------------------
    @Test
    fun freeDriveRegimeUnstick_triggersOn15MphLimitJump45DegTurnAndHighwayExit() {
        // 40 -> 65 mph jump
        assertTrue(
            SpeedLimitProvider.isFreeDriveRegimeUnstickTriggered(
                previousLimitMph = 40,
                candidateLimitMph = 65,
                vehicleHeadingDeg = 180.0,
                committedRoadHeadingDeg = 180.0,
                previousRoadName = "Glades Rd",
                candidateRoadName = "I-95 S",
                currentSpeedMph = 50.0
            )
        )
        // 65 -> 45 mph drop
        assertTrue(
            SpeedLimitProvider.isFreeDriveRegimeUnstickTriggered(
                previousLimitMph = 65,
                candidateLimitMph = 45,
                vehicleHeadingDeg = 180.0,
                committedRoadHeadingDeg = 180.0,
                previousRoadName = "I-95 S",
                candidateRoadName = "Glades Rd",
                currentSpeedMph = 42.0
            )
        )
        // >= 45° heading turn
        assertTrue(
            SpeedLimitProvider.isFreeDriveRegimeUnstickTriggered(
                previousLimitMph = 45,
                candidateLimitMph = 45,
                vehicleHeadingDeg = 180.0,
                committedRoadHeadingDeg = 270.0,
                previousRoadName = "Glades Rd",
                candidateRoadName = "Jog Rd",
                currentSpeedMph = 30.0
            )
        )
        // Highway-to-surface exit at <= 45 mph even without limit jump metadata
        assertTrue(
            SpeedLimitProvider.isFreeDriveRegimeUnstickTriggered(
                previousLimitMph = 45,
                candidateLimitMph = 45,
                vehicleHeadingDeg = 180.0,
                committedRoadHeadingDeg = 185.0,
                previousRoadName = "I-95 S",
                candidateRoadName = "Glades Rd",
                currentSpeedMph = 42.0
            )
        )
        // Steady aligned cruise
        assertFalse(
            SpeedLimitProvider.isFreeDriveRegimeUnstickTriggered(
                previousLimitMph = 65,
                candidateLimitMph = 65,
                vehicleHeadingDeg = 180.0,
                committedRoadHeadingDeg = 184.0,
                previousRoadName = "I-95 S",
                candidateRoadName = "I-95 S",
                currentSpeedMph = 68.0
            )
        )

        // Free-Drive moving > 5.0 mph away from favorites/destinations must NOT hold parcel house number
        assertFalse(
            RadarForegroundService.shouldPreserveNumberedRoadOverUnnumberedSnap(
                currentRoadName = "2499 Glades Rd",
                candidateRoadName = "Glades Rd",
                speedMph = 20.0,
                lockedFavoriteId = null,
                distanceToDestinationMeters = null,
                isExplicitHighway = false,
                isActiveNavigation = false
            )
        )
        // Active Navigation low-speed arrival hold preserved
        assertTrue(
            RadarForegroundService.shouldPreserveNumberedRoadOverUnnumberedSnap(
                currentRoadName = "18 Vermont Ave",
                candidateRoadName = "Vermont Avenue",
                speedMph = 15.0,
                lockedFavoriteId = null,
                distanceToDestinationMeters = null,
                isExplicitHighway = false,
                isActiveNavigation = true
            )
        )
        // Near destination / locked favorite hold preserved even in Free Drive
        assertTrue(
            RadarForegroundService.shouldPreserveNumberedRoadOverUnnumberedSnap(
                currentRoadName = "18 Vermont Ave",
                candidateRoadName = "Vermont Avenue",
                speedMph = 20.0,
                lockedFavoriteId = null,
                distanceToDestinationMeters = 40.0,
                isExplicitHighway = false,
                isActiveNavigation = false
            )
        )
    }

    // -------------------------------------------------------------------------
    // Test 5: LocationDrivingModeClassifier Stale Freeway Name Bounce Guard
    // -------------------------------------------------------------------------
    @Test
    fun drivingModeClassifier_blocksStaleFreewayNameBounceIn45MphSurfaceZone() {
        val settings = RadarHudSettings()

        // Already in CITY (e.g., exited I-95 S onto Glades Rd 45 mph); lingering "I-95 South"
        // roadName without live strict highway tags must stay in CITY with zero bounce.
        val cityClassifier = LocationDrivingModeClassifier(initialMode = DrivingEnvironmentMode.CITY)
        val afterExit = cityClassifier.evaluate(
            roadName = "I-95 South",
            roadUseTags = emptyList(),
            speedLimitMph = 45,
            speedMph = 32.0,
            nowMs = 1_000L,
            driverMode = DriverMode.STANDARD,
            settings = settings
        )
        assertEquals(DrivingEnvironmentMode.CITY, afterExit.mode)

        // Confirmed HIGHWAY corridor holds during genuine slow traffic (<= 15 mph).
        val hwyClassifier = LocationDrivingModeClassifier(initialMode = DrivingEnvironmentMode.HIGHWAY)
        val slowTrafficHold = hwyClassifier.evaluate(
            roadName = "I-95 S",
            roadUseTags = listOf("limitedaccess"),
            speedLimitMph = 65,
            speedMph = 10.0,
            nowMs = 1_000L,
            driverMode = DriverMode.STANDARD,
            settings = settings
        )
        assertEquals(DrivingEnvironmentMode.HIGHWAY, slowTrafficHold.mode)

        val slowTrafficNoTagsHold = hwyClassifier.evaluate(
            roadName = "Glades Rd",
            roadUseTags = emptyList(),
            speedLimitMph = 45,
            speedMph = 10.0,
            nowMs = 2_000L,
            driverMode = DriverMode.STANDARD,
            settings = settings
        )
        assertEquals(DrivingEnvironmentMode.HIGHWAY, slowTrafficNoTagsHold.mode)

        // Genuine limitedaccess promotion from CITY succeeds immediately (0 ms dwell).
        val limitedAccessPromotion = cityClassifier.evaluate(
            roadName = "I-95 S",
            roadUseTags = listOf("limitedaccess"),
            speedLimitMph = 65,
            speedMph = 35.0,
            nowMs = 5_000L,
            driverMode = DriverMode.STANDARD,
            settings = settings
        )
        assertEquals(DrivingEnvironmentMode.HIGHWAY, limitedAccessPromotion.mode)

        // High-speed highway promotion succeeds after sustained dwell (3_000 ms).
        val speedPromoter = LocationDrivingModeClassifier(initialMode = DrivingEnvironmentMode.CITY)
        val initialHighSpeed = speedPromoter.evaluate(
            roadName = "Glades Rd",
            roadUseTags = emptyList(),
            speedLimitMph = 50,
            speedMph = 62.0,
            nowMs = 10_000L,
            driverMode = DriverMode.STANDARD,
            settings = settings
        )
        assertEquals(DrivingEnvironmentMode.CITY, initialHighSpeed.mode)
        val sustainedHighSpeed = speedPromoter.evaluate(
            roadName = "Glades Rd",
            roadUseTags = emptyList(),
            speedLimitMph = 50,
            speedMph = 62.0,
            nowMs = 13_500L,
            driverMode = DriverMode.STANDARD,
            settings = settings
        )
        assertEquals(DrivingEnvironmentMode.HIGHWAY, sustainedHighSpeed.mode)
    }

    // -------------------------------------------------------------------------
    // Test 6: Free-Drive Road-Control Clustering, Signal Precedence, Motorway Gate
    // -------------------------------------------------------------------------
    @Test
    fun freeDriveRoadControls_clustersDividedBoulevards_enforcesSignalOverStopPrecedence_andGatesMotorways() {
        val baseLat = 26.358000
        val baseLng = -80.088000

        // 3 divided-boulevard TRAFFIC_LIGHT nodes within 55 m (~0 m, ~20 m, ~40 m)
        val sig1 = UpcomingRoadControl(
            id = "sig_1",
            controlType = RoadControlType.TRAFFIC_LIGHT,
            latitude = baseLat,
            longitude = baseLng,
            distanceMeters = 120,
            roadName = "Glades Rd",
            source = RoadControlSource.LEARNED,
            status = RoadControlStatus.CONFIRMED
        )
        val sig2 = UpcomingRoadControl(
            id = "sig_2",
            controlType = RoadControlType.TRAFFIC_LIGHT,
            latitude = baseLat + 0.000180,
            longitude = baseLng,
            distanceMeters = 140,
            roadName = "Glades Rd",
            source = RoadControlSource.OSM,
            status = RoadControlStatus.CONFIRMED
        )
        val sig3 = UpcomingRoadControl(
            id = "sig_3",
            controlType = RoadControlType.TRAFFIC_LIGHT,
            latitude = baseLat + 0.000360,
            longitude = baseLng,
            distanceMeters = 160,
            roadName = "Glades Rd",
            source = RoadControlSource.OSM,
            status = RoadControlStatus.CONFIRMED
        )
        // Non-locked slip-lane STOP_SIGN within 40 m of the signal (~27.8 m)
        val slipStop = UpcomingRoadControl(
            id = "slip_stop",
            controlType = RoadControlType.STOP_SIGN,
            latitude = baseLat + 0.000250,
            longitude = baseLng,
            distanceMeters = 148,
            roadName = "Glades Rd",
            source = RoadControlSource.OSM,
            status = RoadControlStatus.CONFIRMED
        )
        // Dual STOP_SIGN nodes within 32 m (~20 m apart), far north of the signal
        val stopA = UpcomingRoadControl(
            id = "stop_a",
            controlType = RoadControlType.STOP_SIGN,
            latitude = baseLat + 0.005000,
            longitude = baseLng,
            distanceMeters = 675,
            roadName = "NW 13th St",
            source = RoadControlSource.LEARNED,
            status = RoadControlStatus.CONFIRMED
        )
        val stopB = UpcomingRoadControl(
            id = "stop_b",
            controlType = RoadControlType.STOP_SIGN,
            latitude = baseLat + 0.005180,
            longitude = baseLng,
            distanceMeters = 695,
            roadName = "NW 13th St",
            source = RoadControlSource.OSM,
            status = RoadControlStatus.CONFIRMED
        )
        // USER_LOCKED pin right inside the signal cluster must survive
        val lockedPin = UpcomingRoadControl(
            id = "locked_stop",
            controlType = RoadControlType.STOP_SIGN,
            latitude = baseLat + 0.000090,
            longitude = baseLng,
            distanceMeters = 130,
            roadName = "Glades Rd",
            source = RoadControlSource.USER_LOCKED,
            status = RoadControlStatus.CONFIRMED
        )

        val clustered = RoadControlLearningEngine.clusterFreeDriveUpcomingRoadControls(
            controls = listOf(sig3, slipStop, stopB, sig1, lockedPin, sig2, stopA)
        )
        val survivingIds = clustered.map { it.id }

        assertEquals(3, clustered.size)
        assertEquals(1, clustered.count { it.controlType == RoadControlType.TRAFFIC_LIGHT })
        assertTrue(survivingIds.contains("sig_1"))
        assertFalse(survivingIds.contains("slip_stop"))
        assertTrue(survivingIds.contains("locked_stop"))
        assertTrue(survivingIds.contains("stop_a"))
        assertFalse(survivingIds.contains("stop_b"))

        // Grade-separated motorway gate
        assertTrue(
            RoadControlLearningEngine.shouldSuppressFreeDriveControlsOnGradeSeparatedMotorway(
                isFreeDrive = true,
                activeRoadName = "I-95 S",
                roadUseTags = emptyList(),
                postedSpeedLimitMph = 65,
                currentSpeedMph = 67.0
            )
        )
        assertFalse(
            RoadControlLearningEngine.shouldSuppressFreeDriveControlsOnGradeSeparatedMotorway(
                isFreeDrive = false,
                activeRoadName = "I-95 S",
                roadUseTags = emptyList(),
                postedSpeedLimitMph = 65,
                currentSpeedMph = 67.0
            )
        )
        assertFalse(
            RoadControlLearningEngine.shouldSuppressFreeDriveControlsOnGradeSeparatedMotorway(
                isFreeDrive = true,
                activeRoadName = "Bronx River Pkwy",
                roadUseTags = emptyList(),
                postedSpeedLimitMph = 45,
                currentSpeedMph = 45.0
            )
        )
        assertFalse(
            RoadControlLearningEngine.shouldSuppressFreeDriveControlsOnGradeSeparatedMotorway(
                isFreeDrive = true,
                activeRoadName = "Glades Rd",
                roadUseTags = emptyList(),
                postedSpeedLimitMph = 45,
                currentSpeedMph = 43.0
            )
        )
    }

    // -------------------------------------------------------------------------
    // Test 7: Live Breadcrumb Tail Anchor Compatibility + Auto-Resume Cutoff
    // -------------------------------------------------------------------------
    @Test
    fun liveBreadcrumbTail_rejectsStaleOrLateralCrossBlockAnchors_andResumesCleanlyAfterArrivalCutoff() {
        val nowMs = 1_700_000_200_000L
        val avatarLat = 26.358000
        val avatarLng = -80.088000
        val oldestHistoryLat = 26.357850 // ~16.7 m south of avatar
        val oldestHistoryLng = -80.088000

        // Stale segment (>= 120_000L ms old) rejected
        assertFalse(
            CarMapOverlayRenderer.isLiveTailSegmentAnchorCompatible(
                anchorLat = 26.357700,
                anchorLng = -80.088000,
                segBearingDeg = 0f,
                segLastRecordedAtMs = nowMs - 120_000L,
                avatarLat = avatarLat,
                avatarLng = avatarLng,
                currentTravelHeadingDeg = 0f,
                oldestHistoryLat = oldestHistoryLat,
                oldestHistoryLng = oldestHistoryLng,
                hasLiveHistory = true,
                nowMs = nowMs
            )
        )

        // Lateral cross-block segment (~95 m east, > 40 m from oldestHistory and > 45° misaligned) rejected
        assertFalse(
            CarMapOverlayRenderer.isLiveTailSegmentAnchorCompatible(
                anchorLat = avatarLat,
                anchorLng = avatarLng + 0.000950,
                segBearingDeg = 0f,
                segLastRecordedAtMs = nowMs - 5_000L,
                avatarLat = avatarLat,
                avatarLng = avatarLng,
                currentTravelHeadingDeg = 0f,
                oldestHistoryLat = oldestHistoryLat,
                oldestHistoryLng = oldestHistoryLng,
                hasLiveHistory = true,
                nowMs = nowMs
            )
        )

        // Fresh aligned segment within <= 40 m of oldestHistory accepted (~16.7 m south of oldestHistory)
        assertTrue(
            CarMapOverlayRenderer.isLiveTailSegmentAnchorCompatible(
                anchorLat = 26.357700,
                anchorLng = -80.088000,
                segBearingDeg = 0f,
                segLastRecordedAtMs = nowMs - 5_000L,
                avatarLat = avatarLat,
                avatarLng = avatarLng,
                currentTravelHeadingDeg = 0f,
                oldestHistoryLat = oldestHistoryLat,
                oldestHistoryLng = oldestHistoryLng,
                hasLiveHistory = true,
                nowMs = nowMs
            )
        )

        // Auto-resume after arrival cutoff flips true at >= 5.0 mph
        assertFalse(
            RouteBreadcrumbRepository.shouldAutoResumeBreadcrumbsAfterCutoff(
                isCutoffOrEndedLatched = true,
                speedMph = 4.9
            )
        )
        assertTrue(
            RouteBreadcrumbRepository.shouldAutoResumeBreadcrumbsAfterCutoff(
                isCutoffOrEndedLatched = true,
                speedMph = 5.0
            )
        )
    }
}
