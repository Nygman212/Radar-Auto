package com.example

import android.location.Location
import com.example.db.PerformanceRunEntity
import com.example.phone.NEUTRAL_FALLBACK_VEHICLE_APPEARANCE
import com.example.phone.TABULAR_NUMS_FEATURE
import com.example.phone.resolveRecordOwnerAvatarAppearance
import com.example.service.PerformanceTelemetryEngine
import com.example.state.ConvertibleSoftTopColor
import com.example.state.DriverMode
import com.example.state.FlexRoofFinish
import com.example.state.FlexRoofRails
import com.example.state.PerformanceMetricType
import com.example.state.PerformanceRunRecord
import com.example.state.PerformanceVehicleFilter
import com.example.state.RadarAppState
import com.example.state.RouteDestination
import com.example.state.VehicleAvatarModel
import com.example.state.VehicleIdentity
import com.example.state.VehiclePaintColor
import com.example.state.VehicleProfile
import com.example.state.VehicleStripeStyle
import com.example.trip.TripSessionTracker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PrePhase8PerformanceUpdateVerificationTest {

    @Before
    fun setUp() {
        RadarAppState.resetSessionLifecycleForTest()
    }

    @Test
    fun task1_recordOwnerVehicleAvatar_resolvesStrictlyFromRecordVehicleId_andFallsBackToGenericSilhouette() {
        val machEProfile = VehicleProfile(
            id = "mach_e_gt",
            displayName = "Mach-E GT",
            avatarModel = VehicleAvatarModel.MACH_E,
            paintColor = VehiclePaintColor.GRABBER_BLUE,
            stripeStyle = VehicleStripeStyle.WHITE
        )
        val flexProfile = VehicleProfile(
            id = "ford_flex_ecoboost",
            displayName = "Ford Flex Limited",
            avatarModel = VehicleAvatarModel.FLEX,
            paintColor = VehiclePaintColor.VELOCITY_BLUE,
            stripeStyle = VehicleStripeStyle.NONE,
            flexRoofFinish = FlexRoofFinish.GLOSS_BLACK,
            flexRoofRails = FlexRoofRails.SILVER
        )
        val bmwE93Profile = VehicleProfile(
            id = "bmw_e93_335i",
            displayName = "BMW E93 335i",
            avatarModel = VehicleAvatarModel.BMW_E93,
            paintColor = VehiclePaintColor.OXFORD_WHITE,
            convertibleSoftTopColor = ConvertibleSoftTopColor.TAN_SADDLE
        )
        val profiles = mapOf(
            machEProfile.id to machEProfile,
            flexProfile.id to flexProfile,
            bmwE93Profile.id to bmwE93Profile
        )

        // Currently connected vehicle is Mach-E GT, while the winning records belong to Ford Flex and BMW E93.
        RadarAppState.updateVehicleProfiles(profiles)
        RadarAppState.applyActiveVehicleProfile(machEProfile)
        RadarAppState.updateConnectedVehicleIdentity(
            VehicleIdentity(bluetoothName = "MACH-E", bluetoothAddress = "AA:BB:CC:DD:EE:01")
        )

        val flexWinningRecord = PerformanceRunRecord(
            id = "rec_flex_60",
            metricType = PerformanceMetricType.ZERO_TO_60_MPH,
            value = 4.85,
            startSpeedMph = 0.0,
            endSpeedMph = 60.0,
            peakSpeedMph = 63.0,
            recordedAtMs = 1_000L,
            vehicleId = flexProfile.id,
            vehicleName = flexProfile.displayName
        )
        val bmwWinningRecord = PerformanceRunRecord(
            id = "rec_bmw_60_0",
            metricType = PerformanceMetricType.ZERO_TO_60_TO_0_MPH,
            value = 7.40,
            startSpeedMph = 4.65,
            endSpeedMph = 2.75,
            peakSpeedMph = 62.0,
            recordedAtMs = 2_000L,
            vehicleId = bmwE93Profile.id,
            vehicleName = bmwE93Profile.displayName,
            accelSplitSeconds = 4.65,
            decelSplitSeconds = 2.75
        )
        val unassignedLegacyRecord = PerformanceRunRecord(
            id = "rec_legacy",
            metricType = PerformanceMetricType.QUARTER_MILE,
            value = 12.90,
            startSpeedMph = 0.0,
            endSpeedMph = 111.0,
            peakSpeedMph = 111.0,
            recordedAtMs = 3_000L,
            vehicleId = PerformanceRunRecord.UNASSIGNED_VEHICLE_ID,
            vehicleName = PerformanceRunRecord.UNASSIGNED_VEHICLE_NAME
        )
        val deletedGuestRecord = PerformanceRunRecord(
            id = "rec_deleted_guest",
            metricType = PerformanceMetricType.EIGHTH_MILE,
            value = 8.40,
            startSpeedMph = 0.0,
            endSpeedMph = 87.0,
            peakSpeedMph = 87.0,
            recordedAtMs = 4_000L,
            vehicleId = "deleted_rental_car_id",
            vehicleName = "Deleted Rental Malibu"
        )

        val flexAppearance = resolveRecordOwnerAvatarAppearance(flexWinningRecord, profiles)
        assertEquals(VehicleAvatarModel.FLEX, flexAppearance.model)
        assertEquals(VehiclePaintColor.VELOCITY_BLUE, flexAppearance.paintColor)
        assertEquals(FlexRoofFinish.GLOSS_BLACK, flexAppearance.flexRoofFinish)
        assertEquals(FlexRoofRails.SILVER, flexAppearance.flexRoofRails)

        val bmwAppearance = resolveRecordOwnerAvatarAppearance(bmwWinningRecord, profiles)
        assertEquals(VehicleAvatarModel.BMW_E93, bmwAppearance.model)
        assertEquals(VehiclePaintColor.OXFORD_WHITE, bmwAppearance.paintColor)

        val legacyAppearance = resolveRecordOwnerAvatarAppearance(unassignedLegacyRecord, profiles)
        assertEquals(NEUTRAL_FALLBACK_VEHICLE_APPEARANCE, legacyAppearance)
        assertEquals(VehicleAvatarModel.GENERIC_SEDAN, legacyAppearance.model)

        val deletedGuestAppearance = resolveRecordOwnerAvatarAppearance(deletedGuestRecord, profiles)
        assertEquals(NEUTRAL_FALLBACK_VEHICLE_APPEARANCE, deletedGuestAppearance)

        assertEquals("tnum", TABULAR_NUMS_FEATURE)
    }

    @Test
    fun task2_holdLastTripPerformanceAndTripValues_untilNewTripStarts() {
        val engine = PerformanceTelemetryEngine()

        // Complete a 0-60 run during Trip 1.
        engine.onSpeedSample(speedMph = 0.0, timestampMs = 1_000L, tripSessionId = "trip_1")
        engine.onSpeedSample(speedMph = 10.0, timestampMs = 1_500L, tripSessionId = "trip_1")
        engine.onSpeedSample(speedMph = 35.0, timestampMs = 2_800L, tripSessionId = "trip_1")
        val (_, duringTrip) = engine.onSpeedSample(speedMph = 62.0, timestampMs = 4_200L, tripSessionId = "trip_1")

        assertNotNull("Trip 0-60 best must exist during active trip", duringTrip.tripBests[PerformanceMetricType.ZERO_TO_60_MPH])
        assertFalse(duringTrip.isHoldingLastTrip)

        // Stop/end the trip: last-trip performance values must remain held on screen.
        engine.markTripStopped()
        val afterStop = engine.buildSummary()
        assertTrue("Engine must flag isHoldingLastTrip after trip stops", afterStop.isHoldingLastTrip)
        assertNotNull(
            "Trip 0-60 best must remain held after trip ends",
            afterStop.tripBests[PerformanceMetricType.ZERO_TO_60_MPH]
        )

        // Parked / sub-1 mph GPS jitter after stopping must NOT wipe held trip values.
        engine.onSpeedSample(speedMph = 0.0, timestampMs = 10_000L, tripSessionId = "trip_1")
        val (_, afterJitter) = engine.onSpeedSample(speedMph = 0.4, timestampMs = 11_000L, tripSessionId = "trip_1")
        assertTrue(afterJitter.isHoldingLastTrip)
        assertNotNull(afterJitter.tripBests[PerformanceMetricType.ZERO_TO_60_MPH])

        // Verify TripSessionTracker also holds completed trip metrics until a new trip starts.
        val tripTracker = TripSessionTracker()
        val loc1 = Location("gps").apply {
            latitude = 37.3861
            longitude = -122.0839
            speed = 15.0f
            accuracy = 4.0f
            time = 1_000L
        }
        val loc2 = Location("gps").apply {
            latitude = 37.3961
            longitude = -122.0839
            speed = 25.0f
            accuracy = 4.0f
            time = 20_000L
        }
        tripTracker.startSession(nowMs = 1_000L, destination = "Laguna Seca")
        tripTracker.onLocationSample(location = loc1, nowMs = 1_000L)
        val completedTripTelemetry = tripTracker.onLocationSample(location = loc2, nowMs = 20_000L)
        assertTrue(completedTripTelemetry.distanceMiles > 0.5)

        tripTracker.holdCurrentTripUntilNextStart()
        assertTrue(tripTracker.isHoldingLastTripMetrics)
        // Stationary GPS updates after trip end must keep the held trip values intact.
        val parkedLoc = Location("gps").apply {
            latitude = 37.3961
            longitude = -122.0839
            speed = 0.0f
            accuracy = 4.0f
            time = 25_000L
        }
        val parkedAfterTrip = tripTracker.onLocationSample(location = parkedLoc, nowMs = 25_000L)
        assertEquals(completedTripTelemetry.distanceMiles, parkedAfterTrip.distanceMiles, 0.0001)
        assertEquals("Laguna Seca", parkedAfterTrip.destinationName)

        // Starting a new trip resets held values cleanly.
        engine.startNewTrip("trip_2")
        val afterNewTrip = engine.buildSummary()
        assertFalse(afterNewTrip.isHoldingLastTrip)
        assertTrue("Held trip bests must clear when a new trip starts", afterNewTrip.tripBests.isEmpty())
        assertNotNull("All-time best must remain intact", afterNewTrip.allTimeBests[PerformanceMetricType.ZERO_TO_60_MPH])

        tripTracker.startSession(nowMs = 50_000L, destination = "Sonoma Raceway")
        assertFalse(tripTracker.isHoldingLastTripMetrics)
        val newTripTelemetry = tripTracker.snapshot(nowMs = 51_000L)
        assertEquals(0.0, newTripTelemetry.distanceMiles, 0.0001)
        assertEquals("Sonoma Raceway", newTripTelemetry.destinationName)
    }

    @Test
    fun task3_accelBrake0X0_cascadesAcrossAllTiers_excludesOvershoot_andInterpolatesSubSecond() {
        val engine = PerformanceTelemetryEngine()
        val vehicleId = "mach_e_gt"
        val vehicleName = "Mach-E GT"

        // Continuous run: 0 -> 103 mph -> 0 mph
        // Standstill at t = 960ms (0.0 mph < 1.0 mph), crosses 1.0 mph at t0 = 1000ms on way to 5.0 mph at 1160ms
        engine.onSpeedSample(speedMph = 0.0, timestampMs = 960L, vehicleId = vehicleId, vehicleName = vehicleName)
        engine.onSpeedSample(speedMph = 5.0, timestampMs = 1_160L, vehicleId = vehicleId, vehicleName = vehicleName)
        // Cross 60.0 mph and 100 km/h (62.137 mph) between t = 4000ms (50 mph) and t = 5000ms (70 mph):
        // 60.0 mph upward crossing t1 = 4500ms -> T_accel(0-60) = 4500 - 1000 = 3.50s
        engine.onSpeedSample(speedMph = 50.0, timestampMs = 4_000L, vehicleId = vehicleId, vehicleName = vehicleName)
        engine.onSpeedSample(speedMph = 70.0, timestampMs = 5_000L, vehicleId = vehicleId, vehicleName = vehicleName)
        // Cross 80.0 mph and 130 km/h (80.778 mph) between t = 5000ms (70 mph) and t = 7000ms (90 mph):
        // 80.0 mph upward crossing t1 = 6000ms -> T_accel(0-80) = 6000 - 1000 = 5.00s
        engine.onSpeedSample(speedMph = 90.0, timestampMs = 7_000L, vehicleId = vehicleId, vehicleName = vehicleName)
        // Cross 160 km/h (99.419 mph) and 100.0 mph between t = 7000ms (90 mph) and t = 9600ms (103 mph):
        // 100.0 mph upward crossing fraction = (100 - 90) / (103 - 90) = 10/13 of 2600ms = 2000ms -> t1 = 9000ms -> T_accel(0-100) = 8.00s
        engine.onSpeedSample(speedMph = 103.0, timestampMs = 9_600L, vehicleId = vehicleId, vehicleName = vehicleName)

        // Hold above 100 mph briefly (overshoot time must be excluded from T_total):
        // At t = 10600ms still at 102.0 mph
        engine.onSpeedSample(speedMph = 102.0, timestampMs = 10_600L, vehicleId = vehicleId, vehicleName = vehicleName)

        // Begin braking:
        // Pass downward through 100.0 mph and 160 km/h between t = 10600ms (102 mph) and t = 11600ms (82 mph):
        // 100.0 mph downward crossing fraction = (102 - 100) / (102 - 82) = 2/20 = 0.1 of 1000ms -> t2 = 10700ms
        engine.onSpeedSample(speedMph = 82.0, timestampMs = 11_600L, vehicleId = vehicleId, vehicleName = vehicleName)
        // Pass downward through 130 km/h and 80.0 mph between t = 11600ms (82 mph) and t = 12600ms (62 mph):
        // 80.0 mph downward crossing fraction = (82 - 80) / (82 - 62) = 2/20 = 0.1 of 1000ms -> t2 = 11700ms
        engine.onSpeedSample(speedMph = 62.0, timestampMs = 12_600L, vehicleId = vehicleId, vehicleName = vehicleName)
        // Pass downward through 60.0 mph between t = 12600ms (62 mph) and t = 13600ms (42 mph):
        // 60.0 mph downward crossing fraction = (62 - 60) / (62 - 42) = 2/20 = 0.1 of 1000ms -> t2 = 12700ms
        engine.onSpeedSample(speedMph = 42.0, timestampMs = 13_600L, vehicleId = vehicleId, vehicleName = vehicleName)
        // Continue braking down to standstill (<= 1.0 mph) between t = 13600ms (42 mph) and t = 15650ms (1.0 mph):
        // At t = 15650ms speed hits 1.0 mph -> t3 = 15650ms
        val (_, state) = engine.onSpeedSample(
            speedMph = 1.0,
            timestampMs = 15_650L,
            vehicleId = vehicleId,
            vehicleName = vehicleName
        )

        val best0600 = state.allTimeBests[PerformanceMetricType.ZERO_TO_60_TO_0_MPH]
        val best0800 = state.allTimeBests[PerformanceMetricType.ZERO_TO_80_TO_0_MPH]
        val best01000 = state.allTimeBests[PerformanceMetricType.ZERO_TO_100_TO_0_MPH]
        val bestMetric100 = state.allTimeBests[PerformanceMetricType.ZERO_TO_100_TO_0_KMH]
        val bestMetric130 = state.allTimeBests[PerformanceMetricType.ZERO_TO_130_TO_0_KMH]
        val bestMetric160 = state.allTimeBests[PerformanceMetricType.ZERO_TO_160_TO_0_KMH]

        assertNotNull("0-60-0 mph must record from cascaded run", best0600)
        assertNotNull("0-80-0 mph must record from cascaded run", best0800)
        assertNotNull("0-100-0 mph must record from cascaded run", best01000)
        assertNotNull("0-100-0 km/h must record simultaneously", bestMetric100)
        assertNotNull("0-130-0 km/h must record simultaneously", bestMetric130)
        assertNotNull("0-160-0 km/h must record simultaneously", bestMetric160)

        // Verify 0-60-0 mph math:
        // T_accel = 3.50s (1000ms -> 4500ms)
        // T_decel = 2.95s (12700ms -> 15650ms)
        // Overshoot (4500ms -> 12700ms = 8.20s above 60 mph) is strictly excluded!
        // T_total = 3.50 + 2.95 = 6.45s
        val rec0600 = best0600!!
        assertEquals(3.50, rec0600.resolvedAccelSplitSeconds!!, 0.02)
        assertEquals(2.95, rec0600.resolvedDecelSplitSeconds!!, 0.02)
        assertEquals(6.45, rec0600.value, 0.02)
        assertEquals("mach_e_gt", rec0600.vehicleId)
        assertEquals("0–60: 3.50s • 60–0: 2.95s", rec0600.formattedAccelBrakeSplits())

        // Verify 0-80-0 mph math:
        // T_accel = 5.00s (1000ms -> 6000ms)
        // T_decel = 3.95s (11700ms -> 15650ms)
        // T_total = 8.95s
        val rec0800 = best0800!!
        assertEquals(5.00, rec0800.resolvedAccelSplitSeconds!!, 0.02)
        assertEquals(3.95, rec0800.resolvedDecelSplitSeconds!!, 0.02)
        assertEquals(8.95, rec0800.value, 0.02)

        // Verify 0-100-0 mph math:
        // T_accel = 8.00s (1000ms -> 9000ms)
        // T_decel = 4.95s (10700ms -> 15650ms)
        // T_total = 12.95s (1.70s overshoot between 9000ms and 10700ms excluded!)
        val rec01000 = best01000!!
        assertEquals(8.00, rec01000.resolvedAccelSplitSeconds!!, 0.02)
        assertEquals(4.95, rec01000.resolvedDecelSplitSeconds!!, 0.02)
        assertEquals(12.95, rec01000.value, 0.02)

        // Verify Room entity persistence round-trip preserves accelSplitSeconds & decelSplitSeconds
        val persisted = PerformanceRunEntity.fromModel(rec01000).toModel()!!
        assertEquals(rec01000.value, persisted.value, 0.001)
        assertEquals(rec01000.resolvedAccelSplitSeconds!!, persisted.resolvedAccelSplitSeconds!!, 0.001)
        assertEquals(rec01000.resolvedDecelSplitSeconds!!, persisted.resolvedDecelSplitSeconds!!, 0.001)
        assertEquals("mach_e_gt", persisted.vehicleId)
    }

    @Test
    fun task3_accelBrake0X0_abortsWhenOvershootExceeds20s_orReAcceleratesMoreThan5MphDuringDecel() {
        val engine = PerformanceTelemetryEngine()

        // Case A: Stay above 60 mph for > 20s before braking -> must auto-abort 0-60-0
        engine.onSpeedSample(speedMph = 0.0, timestampMs = 1_000L)
        engine.onSpeedSample(speedMph = 20.0, timestampMs = 2_000L)
        engine.onSpeedSample(speedMph = 65.0, timestampMs = 5_000L) // crosses 60 mph around 4.55s
        // Cruise above 60 mph for 22 seconds (> 20s limit)
        engine.onSpeedSample(speedMph = 66.0, timestampMs = 15_000L)
        engine.onSpeedSample(speedMph = 65.0, timestampMs = 27_500L)
        // Now brake to 0
        engine.onSpeedSample(speedMph = 30.0, timestampMs = 29_000L)
        val (_, stateAfterOvershootAbort) = engine.onSpeedSample(speedMph = 0.0, timestampMs = 31_000L)

        assertNull(
            "0-60-0 must auto-abort when speed stays above target for > 20s",
            stateAfterOvershootAbort.allTimeBests[PerformanceMetricType.ZERO_TO_60_TO_0_MPH]
        )

        // Case B: Cross 60 mph, begin braking below 60 mph, then re-accelerate > 5 mph before reaching 0
        engine.onSpeedSample(speedMph = 0.0, timestampMs = 40_000L)
        engine.onSpeedSample(speedMph = 30.0, timestampMs = 42_000L)
        engine.onSpeedSample(speedMph = 64.0, timestampMs = 44_500L)
        // Drop below 60 mph into DECEL phase down to 30 mph
        engine.onSpeedSample(speedMph = 30.0, timestampMs = 46_000L)
        // Re-accelerate by +6.5 mph (> 5.0 mph threshold) to 36.5 mph before reaching standstill
        engine.onSpeedSample(speedMph = 36.5, timestampMs = 47_000L)
        // Then stop
        val (_, stateAfterReaccelAbort) = engine.onSpeedSample(speedMph = 0.0, timestampMs = 49_500L)

        assertNull(
            "0-60-0 must auto-abort when driver re-accelerates > 5 mph during deceleration",
            stateAfterReaccelAbort.allTimeBests[PerformanceMetricType.ZERO_TO_60_TO_0_MPH]
        )
    }

    @Test
    fun task3_standardDriverMode_keepsBackgroundAccelBrakeRecordingActive_andGlobalResetTargetsOwnerVehicle() {
        // Switch app to STANDARD mode (which hides the Performance tab in UI)
        RadarAppState.updateDriverMode(DriverMode.STANDARD)
        assertEquals(DriverMode.STANDARD, RadarAppState.driverMode.value)

        val engine = PerformanceTelemetryEngine()

        // Record a 0-60-0 run in Ford Flex while in STANDARD mode
        engine.onSpeedSample(speedMph = 0.0, timestampMs = 1_000L, vehicleId = "ford_flex_id", vehicleName = "Ford Flex")
        engine.onSpeedSample(speedMph = 30.0, timestampMs = 2_500L, vehicleId = "ford_flex_id", vehicleName = "Ford Flex")
        engine.onSpeedSample(speedMph = 62.0, timestampMs = 4_500L, vehicleId = "ford_flex_id", vehicleName = "Ford Flex")
        engine.onSpeedSample(speedMph = 30.0, timestampMs = 6_000L, vehicleId = "ford_flex_id", vehicleName = "Ford Flex")
        val (_, afterFlexRun) = engine.onSpeedSample(
            speedMph = 0.5,
            timestampMs = 7_500L,
            vehicleId = "ford_flex_id",
            vehicleName = "Ford Flex"
        )

        val flexRun = afterFlexRun.allTimeBests[PerformanceMetricType.ZERO_TO_60_TO_0_MPH]
        assertNotNull("Background 0-60-0 recording must remain active in STANDARD mode", flexRun)
        assertEquals("ford_flex_id", flexRun!!.vehicleId)

        // Now switch to Mach-E GT and record a faster 0-60-0 run
        engine.onSpeedSample(speedMph = 0.0, timestampMs = 20_000L, vehicleId = "mach_e_id", vehicleName = "Mach-E GT")
        engine.onSpeedSample(speedMph = 35.0, timestampMs = 21_200L, vehicleId = "mach_e_id", vehicleName = "Mach-E GT")
        engine.onSpeedSample(speedMph = 62.0, timestampMs = 22_800L, vehicleId = "mach_e_id", vehicleName = "Mach-E GT")
        engine.onSpeedSample(speedMph = 25.0, timestampMs = 24_000L, vehicleId = "mach_e_id", vehicleName = "Mach-E GT")
        val (_, afterMachERun) = engine.onSpeedSample(
            speedMph = 0.5,
            timestampMs = 25_100L,
            vehicleId = "mach_e_id",
            vehicleName = "Mach-E GT"
        )

        val garageIds = setOf("ford_flex_id", "mach_e_id")
        val globalBeforeReset = afterMachERun.projectedForFilter(
            filter = PerformanceVehicleFilter.Global,
            garageVehicleIds = garageIds
        )
        val globalWinner = globalBeforeReset.allTimeBests[PerformanceMetricType.ZERO_TO_60_TO_0_MPH]
        assertNotNull(globalWinner)
        assertEquals("mach_e_id", globalWinner!!.vehicleId)

        // Resetting the winning record from Global view clears only the owning vehicle (Mach-E GT)
        // and promotes Ford Flex's 0-60-0 record to Global best.
        engine.resetMetric(
            metricType = PerformanceMetricType.ZERO_TO_60_TO_0_MPH,
            vehicleId = globalWinner.vehicleId
        )
        val globalAfterReset = engine.buildSummary().projectedForFilter(
            filter = PerformanceVehicleFilter.Global,
            garageVehicleIds = garageIds
        )
        val newGlobalWinner = globalAfterReset.allTimeBests[PerformanceMetricType.ZERO_TO_60_TO_0_MPH]
        assertNotNull("Ford Flex 0-60-0 record must remain intact after resetting Mach-E GT", newGlobalWinner)
        assertEquals("ford_flex_id", newGlobalWinner!!.vehicleId)
    }

    @Test
    fun task2_radarAppState_holdsTripBestsOnStop_andClearsWhenNewNavigationStarts() {
        val run60 = PerformanceRunRecord(
            id = "trip_run_1",
            metricType = PerformanceMetricType.ZERO_TO_60_MPH,
            value = 3.80,
            startSpeedMph = 0.0,
            endSpeedMph = 60.0,
            peakSpeedMph = 62.0,
            recordedAtMs = 1_000L,
            vehicleId = "mach_e_gt",
            vehicleName = "Mach-E GT"
        )
        RadarAppState.updatePerformanceSummary(
            RadarAppState.performanceSummary.value.copy(
                allTimeBests = mapOf(PerformanceMetricType.ZERO_TO_60_MPH to run60),
                tripBests = mapOf(PerformanceMetricType.ZERO_TO_60_MPH to run60),
                isHoldingLastTrip = false
            )
        )

        // Stop navigation: tripBests must be retained and marked as holding last trip
        RadarAppState.stopNavigation(markTripEnded = true)
        assertTrue(RadarAppState.performanceSummary.value.isHoldingLastTrip)
        assertEquals(
            3.80,
            RadarAppState.performanceSummary.value.tripBests[PerformanceMetricType.ZERO_TO_60_MPH]?.value ?: 0.0,
            0.001
        )

        // Start a new navigation trip: held tripBests clear cleanly while allTimeBests remain
        RadarAppState.startNavigation(
            RouteDestination(
                placeId = "pch_1",
                name = "Pacific Coast Hwy",
                address = "CA-1",
                lat = 36.5,
                lng = -121.9
            )
        )
        assertFalse(RadarAppState.performanceSummary.value.isHoldingLastTrip)
        assertTrue(RadarAppState.performanceSummary.value.tripBests.isEmpty())
        assertEquals(
            3.80,
            RadarAppState.performanceSummary.value.allTimeBests[PerformanceMetricType.ZERO_TO_60_MPH]?.value ?: 0.0,
            0.001
        )
    }
}
