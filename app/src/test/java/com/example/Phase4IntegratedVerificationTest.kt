package com.example

import android.graphics.Color
import android.graphics.Rect
import androidx.car.app.CarContext
import androidx.car.app.model.Distance
import androidx.car.app.navigation.model.Trip
import com.example.auto.AutoHudTextFit
import com.example.auto.AutoViewportMetrics
import com.example.auto.CarMapOverlayRenderer
import com.example.auto.CarNavigationTemplateHelper
import com.example.auto.ClusterNavigationController
import com.example.auto.RadarNavScreen
import com.example.overlays.MachEVehicleDrawable
import com.example.service.DrivingEnvironmentMode
import com.example.service.PerformanceTelemetryEngine
import com.example.service.RouteBreadcrumbRepository
import com.example.service.SpeedAutoZoomController
import com.example.state.ActiveThreatCategory
import com.example.state.ActiveThreatItem
import com.example.state.ActiveThreatSource
import com.example.state.LatLngPoint
import com.example.state.ManeuverDirection
import com.example.state.NavStepPreview
import com.example.state.PerformanceBenchmarkCategory
import com.example.state.PerformanceMetricType
import com.example.state.RadarHudSettings
import com.example.state.RenderedBreadcrumbSegment
import com.example.state.RouteDestination
import com.example.state.VehicleAvatarAppearance
import com.example.state.VehicleAvatarModel
import com.example.state.VehicleIdentity
import com.example.state.VehiclePaintColor
import com.example.state.VehicleProfile
import com.example.state.VehicleProfileClassifier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.abs

/**
 * Integrated Phase 4 (Steps 1–7) verification suite validating:
 * - Item 2: Garage ordering, per-vehicle Map Icon Scale, 45-day Guest prune & reconnect reset
 * - Item 3: Bluetooth WEARABLE (0x0700) blocking, manual pairing whitelist & detector association
 * - Item 4: Performance benchmarks (including restored 0-30, 0-40, 20-40 + rounded km/h),
 *           removal of Braking Distance / 1,000 m / 2,500 m, Imperial default, individual reset
 * - Item 5: SYNC 3 Cluster TravelEstimate (Imperial/Metric + recalculation hold),
 *           strictly gated 1.2x text scale, Hotspot bottom ticker deduplication
 * - Item 6: SYNC 3 strictly gated 17.5 stationary zoom (0–5 mph), 15–30 mph -0.6 taper,
 *           14% stableArea.height avatar [72..140] × Map Icon Scale, opaque-body padding parity,
 *           150 m breadcrumb gap bridging & live avatar tail snapping
 * - Item 7: Hard SYNC 4A regression guard (17.0 zoom, 150% Mach-E 156dp avatar, 1.0x HUD text)
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Phase4IntegratedVerificationTest {

    // ── Item 2: Garage, Reordering, Map Icon Scale & 45-Day Guest Auto-Prune ──────────────

    @Test
    fun item2_garageReorderingMapIconScaleAnd45DayGuestPrune() {
        val t0 = 1_750_000_000_000L
        val seededSingle = VehicleProfileClassifier.ensureBaseProfiles(
            stored = emptyMap(),
            nowMs = t0
        )
        assertEquals(1, seededSingle.size)
        assertEquals(VehicleProfile.PRESET_MACH_E_ID, seededSingle.values.single().id)

        val flex = VehicleProfile.presetFordFlex().copy(sortOrder = 1)
        val mustang = VehicleProfile.presetMustang().copy(sortOrder = 2)
        val profiles = VehicleProfileClassifier.ensureBaseProfiles(
            stored = seededSingle + mapOf(flex.id to flex, mustang.id to mustang),
            nowMs = t0
        )

        val initialGarage = VehicleProfileClassifier.orderedSectionProfiles(profiles.values, isGuestSection = false)
        assertEquals(3, initialGarage.size)
        val secondId = initialGarage[1].id
        val firstId = initialGarage[0].id

        // Move second item UP -> swaps cleanly with first
        val movedUp = VehicleProfileClassifier.moveProfileWithinSection(profiles, secondId, -1)
        val afterUp = VehicleProfileClassifier.orderedSectionProfiles(movedUp.values, isGuestSection = false)
        assertEquals(secondId, afterUp[0].id)
        assertEquals(firstId, afterUp[1].id)

        // Moving top item further UP is a boundary no-op
        val boundaryUp = VehicleProfileClassifier.moveProfileWithinSection(movedUp, secondId, -1)
        assertEquals(afterUp.map { it.id }, VehicleProfileClassifier.orderedSectionProfiles(boundaryUp.values, false).map { it.id })

        // Move back DOWN -> restores original order
        val movedDown = VehicleProfileClassifier.moveProfileWithinSection(movedUp, secondId, +1)
        val afterDown = VehicleProfileClassifier.orderedSectionProfiles(movedDown.values, isGuestSection = false)
        assertEquals(firstId, afterDown[0].id)
        assertEquals(secondId, afterDown[1].id)

        // Per-vehicle Map Icon Scale options: 1.0x - 2.5x (Mach-E defaults to 1.5x, Flex to 1.0x)
        assertEquals(listOf(1.0f, 1.25f, 1.5f, 2.0f, 2.5f), VehicleProfile.MAP_ICON_SCALE_OPTIONS)
        assertEquals(1.5f, VehicleProfile.presetMachE().effectiveMapIconScale(), 0.001f)
        assertEquals(1.0f, VehicleProfile.presetFordFlex().effectiveMapIconScale(), 0.001f)
        assertEquals(1.25f, VehicleProfile.presetFordFlex().copy(mapIconScale = 1.25f).effectiveMapIconScale(), 0.001f)

        // 45-day Guest auto-prune resets on reconnect
        val guestIdentity = VehicleIdentity(
            bluetoothAddress = "AA:BB:CC:DD:EE:01",
            bluetoothName = "Hertz Rental Malibu"
        )
        val (guestProfile, _) = VehicleProfileClassifier.matchOrCreateProfile(guestIdentity, profiles, nowMs = t0)
        assertTrue(guestProfile.isRentalGuest)
        assertEquals(45, guestProfile.guestDaysRemaining(t0))

        // At day 44 -> still retained; reconnecting resets countdown back to 45 days
        val day44 = t0 + 44L * VehicleProfile.ONE_DAY_MS
        assertFalse(guestProfile.isGuestExpired(day44))
        val withGuest = profiles + (guestProfile.id to guestProfile)
        val (reconnected, _) = VehicleProfileClassifier.resolveActiveProfileForConnection(
            identity = guestIdentity,
            profiles = withGuest,
            nowMs = day44
        )
        assertEquals(day44, reconnected.lastConnectedAtMs)
        assertEquals(45, reconnected.guestDaysRemaining(day44))

        // 46 days after reconnect -> pruned automatically when inactive
        val day90 = day44 + 46L * VehicleProfile.ONE_DAY_MS
        assertTrue(reconnected.isGuestExpired(day90))
        val pruned = VehicleProfileClassifier.pruneExpiredGuestProfiles(
            profiles = profiles + (reconnected.id to reconnected),
            nowMs = day90,
            activeProfileId = VehicleProfile.DEFAULT_STANDALONE_ID
        )
        assertFalse("Expired guest must be pruned after 45 days", pruned.containsKey(reconnected.id))
    }

    // ── Item 3: Bluetooth Whitelist (WEARABLE 0x0700 Block) & Detector Association ────────

    @Test
    fun item3_bluetoothWearableBlockedAndManualPairingAssociatesDetector() {
        assertEquals(0x0700, VehicleProfileClassifier.BLUETOOTH_MAJOR_CLASS_WEARABLE)
        assertTrue(VehicleProfileClassifier.isWearableDevice(0x0700, "Unknown Device"))
        assertTrue(VehicleProfileClassifier.isWearableDevice(null, "Galaxy Watch 7"))
        assertTrue(VehicleProfileClassifier.isWearableDevice(null, "Pixel Watch 3"))
        assertFalse(VehicleProfileClassifier.isWearableDevice(0x0400, "Ford SYNC 3"))

        val flexPreset = VehicleProfile.presetFordFlex()
        val standalone = VehicleProfile.defaultStandalone()
        val base = VehicleProfileClassifier.ensureBaseProfiles(
            stored = linkedMapOf(
                standalone.id to standalone,
                VehicleProfile.PRESET_MACH_E_ID to VehicleProfile.presetMachE(),
                flexPreset.id to flexPreset
            ),
            nowMs = 10_000L
        )

        // Unwhitelisted Bluetooth device (or watch) never auto-creates or auto-activates a vehicle
        val watchIdentity = VehicleIdentity(bluetoothAddress = "11:22:33:44:55:66", bluetoothName = "Galaxy Watch 6")
        val (watchResolved, watchMutated) = VehicleProfileClassifier.resolveActiveProfileForConnection(watchIdentity, base)
        assertEquals(VehicleProfile.DEFAULT_STANDALONE_ID, watchResolved.id)
        assertFalse(watchMutated)

        val unknownBtIdentity = VehicleIdentity(bluetoothAddress = "AA:11:BB:22:CC:33", bluetoothName = "Bose QuietComfort")
        val (unknownResolved, unknownMutated) = VehicleProfileClassifier.resolveActiveProfileForConnection(unknownBtIdentity, base)
        assertEquals(VehicleProfile.DEFAULT_STANDALONE_ID, unknownResolved.id)
        assertFalse(unknownMutated)

        // Explicit Garage pairing button establishes whitelisted vehicle and associates connected detector
        val pairedFlex = VehicleProfileClassifier.establishVehicleFromBluetooth(
            deviceAddress = "DE:AD:BE:EF:18:01",
            deviceName = "2018 Ford Flex SYNC 3",
            profiles = base,
            connectedDetectorName = "Uniden R8",
            connectedDetectorAddress = "F0:99:19:00:12:34",
            nowMs = 20_000L
        )
        assertEquals(VehicleProfile.PRESET_FORD_FLEX_ID, pairedFlex.id)
        assertEquals("DE:AD:BE:EF:18:01", pairedFlex.bluetoothAddress)
        assertEquals("Uniden R8", pairedFlex.lastDetectorUsed)
        assertEquals("F0:99:19:00:12:34", pairedFlex.associatedDetectorAddress)
        assertFalse(pairedFlex.isRentalGuest)

        // Once whitelisted, runtime connection auto-activates cleanly
        val updatedMap = base + (pairedFlex.id to pairedFlex)
        val (autoActivated, _) = VehicleProfileClassifier.resolveActiveProfileForConnection(
            identity = VehicleIdentity(bluetoothAddress = "DE:AD:BE:EF:18:01", bluetoothName = "SYNC"),
            profiles = updatedMap,
            nowMs = 90_000L
        )
        assertEquals(VehicleProfile.PRESET_FORD_FLEX_ID, autoActivated.id)
    }

    // ── Item 4: Performance Benchmarks (Step 4 + Step 7 Pre-Audit Addition) & Units ───────

    @Test
    fun item4_performanceBenchmarksExactCatalogTriggersUnitsAndReset() {
        // Imperial default
        assertFalse("Imperial must be default unit system", RadarHudSettings().useMetricUnits)

        // Verify exact ordered Imperial & Metric benchmark lists (Braking, 1,000 m, 2,500 m removed)
        val standingImp = PerformanceMetricType.forCategoryAndUnits(PerformanceBenchmarkCategory.STANDING, useMetricUnits = false)
        assertEquals(
            listOf(
                PerformanceMetricType.ZERO_TO_30_MPH,
                PerformanceMetricType.ZERO_TO_40_MPH,
                PerformanceMetricType.ZERO_TO_55_MPH,
                PerformanceMetricType.ZERO_TO_60_MPH,
                PerformanceMetricType.ZERO_TO_75_MPH,
                PerformanceMetricType.ZERO_TO_80_MPH,
                PerformanceMetricType.ZERO_TO_100_MPH
            ),
            standingImp
        )
        val standingMet = PerformanceMetricType.forCategoryAndUnits(PerformanceBenchmarkCategory.STANDING, useMetricUnits = true)
        assertEquals(
            listOf(
                PerformanceMetricType.ZERO_TO_50_KMH,
                PerformanceMetricType.ZERO_TO_65_KMH,
                PerformanceMetricType.ZERO_TO_90_KMH,
                PerformanceMetricType.ZERO_TO_100_KMH,
                PerformanceMetricType.ZERO_TO_120_KMH,
                PerformanceMetricType.ZERO_TO_130_KMH,
                PerformanceMetricType.ZERO_TO_160_KMH
            ),
            standingMet
        )

        val rollingImp = PerformanceMetricType.forCategoryAndUnits(PerformanceBenchmarkCategory.ROLLING, useMetricUnits = false)
        assertEquals(
            listOf(
                PerformanceMetricType.ROLL_5_TO_60_MPH,
                PerformanceMetricType.ROLL_15_TO_35_MPH,
                PerformanceMetricType.ROLL_20_TO_40_MPH,
                PerformanceMetricType.ROLL_20_TO_50_MPH,
                PerformanceMetricType.ROLL_30_TO_60_MPH,
                PerformanceMetricType.ROLL_40_TO_70_MPH
            ),
            rollingImp
        )
        val rollingMet = PerformanceMetricType.forCategoryAndUnits(PerformanceBenchmarkCategory.ROLLING, useMetricUnits = true)
        assertEquals(
            listOf(
                PerformanceMetricType.ROLL_8_TO_100_KMH,
                PerformanceMetricType.ROLL_25_TO_55_KMH,
                PerformanceMetricType.ROLL_30_TO_65_KMH,
                PerformanceMetricType.ROLL_30_TO_80_KMH,
                PerformanceMetricType.ROLL_50_TO_100_KMH,
                PerformanceMetricType.ROLL_65_TO_115_KMH
            ),
            rollingMet
        )

        val distImp = PerformanceMetricType.forCategoryAndUnits(PerformanceBenchmarkCategory.DISTANCE, useMetricUnits = false)
        assertEquals(
            listOf(
                PerformanceMetricType.EIGHTH_MILE,
                PerformanceMetricType.QUARTER_MILE,
                PerformanceMetricType.DIST_500M
            ),
            distImp
        )
        val distMet = PerformanceMetricType.forCategoryAndUnits(PerformanceBenchmarkCategory.DISTANCE, useMetricUnits = true)
        assertEquals(
            listOf(
                PerformanceMetricType.DIST_200M,
                PerformanceMetricType.DIST_400M,
                PerformanceMetricType.DIST_500M
            ),
            distMet
        )

        // Confirm Braking Distance, 1,000 m, and 2,500 m are absent across all enum entries
        val allNames = PerformanceMetricType.entries.map { it.name }
        assertFalse(allNames.any { it.contains("BRAK", ignoreCase = true) })
        assertFalse(allNames.any { it.contains("1000") || it.contains("2500") })

        // Simulate GPS speed sweep 0 -> 45 mph in Imperial mode and confirm restored 0-30, 0-40, 20-40 record
        val engine = PerformanceTelemetryEngine()
        var nowMs = 10_000L
        engine.onSpeedSample(speedMph = 0.0, timestampMs = nowMs, tripSessionId = "trip_imp", useMetricUnits = false)
        val sweepMph = listOf(0.5, 4.0, 10.0, 18.0, 20.5, 25.0, 31.0, 36.0, 41.0, 44.0)
        sweepMph.forEach { mph ->
            nowMs += 400L
            engine.onSpeedSample(speedMph = mph, timestampMs = nowMs, tripSessionId = "trip_imp", useMetricUnits = false)
        }
        val impState = engine.buildSummary()
        assertNotNull("Restored 0-30 mph must record", impState.allTimeBests[PerformanceMetricType.ZERO_TO_30_MPH])
        assertNotNull("Restored 0-40 mph must record", impState.allTimeBests[PerformanceMetricType.ZERO_TO_40_MPH])
        assertNotNull("Restored 20-40 mph must record", impState.allTimeBests[PerformanceMetricType.ROLL_20_TO_40_MPH])

        // Simulate GPS speed sweep 0 -> 45 mph in Metric mode and confirm rounded km/h equivalents record
        nowMs += 1_000L
        engine.onSpeedSample(speedMph = 0.0, timestampMs = nowMs, tripSessionId = "trip_met", useMetricUnits = true)
        sweepMph.forEach { mph ->
            nowMs += 400L
            engine.onSpeedSample(speedMph = mph, timestampMs = nowMs, tripSessionId = "trip_met", useMetricUnits = true)
        }
        val metState = engine.buildSummary()
        assertNotNull("Restored 0-50 km/h must record", metState.allTimeBests[PerformanceMetricType.ZERO_TO_50_KMH])
        assertNotNull("Restored 0-65 km/h must record", metState.allTimeBests[PerformanceMetricType.ZERO_TO_65_KMH])
        assertNotNull("Restored 30-65 km/h must record", metState.allTimeBests[PerformanceMetricType.ROLL_30_TO_65_KMH])

        // Individual high-score reset clears ONLY the targeted benchmark
        engine.resetMetric(PerformanceMetricType.ZERO_TO_30_MPH)
        val afterReset = engine.buildSummary()
        assertNull("Targeted 0-30 mph score must be cleared", afterReset.allTimeBests[PerformanceMetricType.ZERO_TO_30_MPH])
        assertNotNull("Unrelated 0-40 mph score must remain intact", afterReset.allTimeBests[PerformanceMetricType.ZERO_TO_40_MPH])
        assertTrue(afterReset.recentRuns.none { it.metricType == PerformanceMetricType.ZERO_TO_30_MPH })
    }

    // ── Item 5: Ford Flex (SYNC 3) Cluster Telemetry, HUD Layout & Hotspot Deduplication ──

    @Test
    fun item5_sync3ClusterTravelEstimateUnitsRecalcHoldAndHotspotDedup() {
        val dest = RouteDestination(
            placeId = "dest_flex",
            name = "Home",
            address = "123 Main St",
            lat = 40.76,
            lng = -73.98
        )
        val liveStep = NavStepPreview(
            instruction = "Turn right onto Maple Ave",
            roadName = "Maple Ave",
            distanceMeters = 900,
            remainingMeters = 8_047, // 5.0 miles
            remainingSeconds = 600,  // 10 min
            maneuverDirection = ManeuverDirection.RIGHT
        )

        val emittedTrips = mutableListOf<Trip>()
        val controller = ClusterNavigationController(
            carContext = allocateWithoutConstructor(CarContext::class.java),
            tripSinkOverride = { emittedTrips.add(it) },
            onStopNavigationFromCar = {}
        )
        val flexProfile = VehicleProfile.presetFordFlex()

        // 1. Imperial emission -> non-zero Destination TravelEstimate in miles
        controller.syncState(
            destination = dest,
            step = liveStep,
            currentRoadName = "Jericho Tpke",
            currentSpeedMps = 18.0,
            drivingEnvironmentMode = DrivingEnvironmentMode.CITY,
            isTripCompleted = false,
            nowEpochMs = 1_000L,
            useMetricUnits = false
        )
        assertEquals(1, emittedTrips.size)
        val impEst = emittedTrips.last().destinationTravelEstimates.single()
        assertTrue("Imperial distance must be > 0", impEst.remainingDistance!!.displayDistance > 4.5)
        assertEquals(Distance.UNIT_MILES_P1, impEst.remainingDistance!!.displayUnit)
        assertEquals(600L, impEst.remainingTimeSeconds)

        // 2. Metric emission -> non-zero Destination TravelEstimate in kilometers
        controller.syncState(
            destination = dest,
            step = liveStep.copy(remainingMeters = 7_500, remainingSeconds = 560),
            currentRoadName = "Jericho Tpke",
            currentSpeedMps = 18.0,
            drivingEnvironmentMode = DrivingEnvironmentMode.CITY,
            isTripCompleted = false,
            nowEpochMs = 2_500L,
            useMetricUnits = true
        )
        val metEst = emittedTrips.last().destinationTravelEstimates.single()
        assertEquals(7.5, metEst.remainingDistance!!.displayDistance, 0.2)
        assertEquals(Distance.UNIT_KILOMETERS_P1, metEst.remainingDistance!!.displayUnit)
        assertEquals(560L, metEst.remainingTimeSeconds)

        // 3. Brief recalculation -> holds last valid non-zero TravelEstimate while preserving step
        controller.syncState(
            destination = dest,
            step = liveStep.copy(remainingMeters = 0, remainingSeconds = 0, isRecalculating = true),
            currentRoadName = "Jericho Tpke",
            currentSpeedMps = 18.0,
            drivingEnvironmentMode = DrivingEnvironmentMode.CITY,
            isTripCompleted = false,
            nowEpochMs = 4_000L,
            useMetricUnits = true
        )
        val recalcTrip = emittedTrips.last()
        val recalcEst = recalcTrip.destinationTravelEstimates.single()
        assertTrue("Recalculating must never emit zeroed distance", recalcEst.remainingDistance!!.displayDistance > 5.0)
        assertTrue("Recalculating must hold positive remaining time", recalcEst.remainingTimeSeconds >= 500L)

        // 4. Duplicate bottom-bar Hotspot ticker suppressed when top HOTSPOT banner is active
        val hotspotThreat = ActiveThreatItem(
            id = "hotspot_1",
            category = ActiveThreatCategory.HOTSPOT,
            badgeLabel = "HOTSPOT",
            shortLabel = "Hotspot",
            primaryHeader = "HOTSPOT AHEAD",
            contextSubtitle = "Repeat Ka zone",
            source = ActiveThreatSource.HEATMAP,
            formattedDistance = "0.2 mi",
            isHotspot = true
        )
        val unsuppressed = RadarNavScreen.formatGaugeFooterStatus(
            themeShort = "DARK",
            riskScore = 60,
            riskScoreEnabled = true,
            isMapPanned = false,
            isInPanMode = false,
            isAutoZoomPaused = false,
            speedAutoZoomEnabled = true,
            nearestAlertLabel = null,
            nearestAlertDistanceMiles = null,
            primaryThreat = hotspotThreat,
            suppressHotspotTicker = false
        )
        assertTrue(unsuppressed.contains("Hotspot") && unsuppressed.contains("HEATMAP"))

        val suppressed = RadarNavScreen.formatGaugeFooterStatus(
            themeShort = "DARK",
            riskScore = 60,
            riskScoreEnabled = true,
            isMapPanned = false,
            isInPanMode = false,
            isAutoZoomPaused = false,
            speedAutoZoomEnabled = true,
            nearestAlertLabel = null,
            nearestAlertDistanceMiles = null,
            primaryThreat = hotspotThreat,
            suppressHotspotTicker = true
        )
        assertEquals("Bottom Hotspot ticker must suppress when top HOTSPOT banner is active", "", suppressed)
    }

    // ── Item 6: Ford Flex (SYNC 3) Zoom, Avatar Sizing, Normalization & Breadcrumbs ───────

    @Test
    fun item6_sync3ZoomAvatarPaddingNormalizationAndContinuousBreadcrumbs() {
        val sync3 = AutoViewportMetrics.compute(
            surfaceWidthPx = 800,
            surfaceHeightPx = 480,
            surfaceDpi = 160,
            visibleArea = Rect(64, 0, 800, 480),
            stableArea = Rect(64, 0, 800, 460)
        )
        assertTrue("800x480 @ 160dpi must enter compact/low-DPI gate", sync3.isCompactLowDpi)
        assertEquals(AutoHudTextFit.COMPACT_LOW_DPI_TEXT_SCALE, sync3.hudTextScaleMultiplier, 0.001f)
        assertEquals(SpeedAutoZoomController.COMPACT_LOW_DPI_ZOOM_OFFSET, sync3.zoomOffset, 0.001)

        // 1. Stationary / low-speed (0–5 mph): 17.5 street-level minimum with ZERO -0.6 pull-out
        assertTrue(sync3.isStationarySpeedMph(0.0))
        assertTrue(sync3.isStationarySpeedMph(5.0))
        assertFalse(sync3.isStationarySpeedMph(6.0))
        assertEquals(
            17.5,
            SpeedAutoZoomController.targetZoomForSpeed(0.0, isSatelliteMode = true, zoomOffset = -0.6, isCompactLowDpi = true),
            0.001
        )
        assertEquals(
            17.5,
            SpeedAutoZoomController.targetZoomForSpeed(5.0, isSatelliteMode = false, zoomOffset = -0.6, isCompactLowDpi = true),
            0.001
        )

        // Smooth taper of -0.6 zoom offset across 15–30 mph
        assertEquals(0.0, SpeedAutoZoomController.effectiveZoomOffsetForSpeed(15.0, -0.6, isCompactLowDpi = true), 0.001)
        assertEquals(-0.3, SpeedAutoZoomController.effectiveZoomOffsetForSpeed(22.5, -0.6, isCompactLowDpi = true), 0.001)
        assertEquals(-0.6, SpeedAutoZoomController.effectiveZoomOffsetForSpeed(30.0, -0.6, isCompactLowDpi = true), 0.001)

        // Stationary camera focal centering stays inside stableArea below top HUD
        val stationaryFocus = sync3.computeCameraFocalOffset(
            topOccupiedPx = 96,
            bottomOccupiedPx = 72,
            isStationary = true
        )
        assertTrue("Stationary focus must push avatar down below top banner", stationaryFocus.offsetY > 0)

        // 2. Viewport-proportional avatar (14% of stableArea.height clamped [72, 140]) × Map Icon Scale
        // 14% of 460 = 64.4 -> clamped to 72px base
        assertEquals(72, sync3.vehicleAvatarSizePx)
        assertEquals(72, sync3.resolveVehicleAvatarSizePx(1.0f))
        assertEquals(90, sync3.resolveVehicleAvatarSizePx(1.25f))
        assertEquals(108, sync3.resolveVehicleAvatarSizePx(1.5f))

        // Day vs Night opaque-body padding normalization yields uniform visual weight
        val flexDay = MachEVehicleDrawable.createBitmap(
            sizePx = 128,
            headlightsOn = false,
            model = VehicleAvatarModel.FLEX,
            paintColor = VehiclePaintColor.CARBONIZED_GRAY,
            appearance = VehicleAvatarAppearance(model = VehicleAvatarModel.FLEX, paintColor = VehiclePaintColor.CARBONIZED_GRAY)
        )
        val flexNight = MachEVehicleDrawable.createBitmap(
            sizePx = 128,
            headlightsOn = true,
            model = VehicleAvatarModel.FLEX,
            paintColor = VehiclePaintColor.CARBONIZED_GRAY,
            appearance = VehicleAvatarAppearance(model = VehicleAvatarModel.FLEX, paintColor = VehiclePaintColor.CARBONIZED_GRAY)
        )
        val dayOpaqueBounds = measureOpaqueBounds(flexDay)
        val nightOpaqueBounds = measureOpaqueBounds(flexNight)
        assertTrue(
            "Day and night opaque vehicle body height must match closely after normalization (day=${dayOpaqueBounds.height()}, night=${nightOpaqueBounds.height()})",
            abs(dayOpaqueBounds.height() - nightOpaqueBounds.height()) <= 8
        )

        // 3. Breadcrumb trail bridges gaps up to 40 m (Build 64 10.2b-2 anti-crisscross) and splits > 40 m gaps
        // ~25 m gap between segClose1 end and segClose2 start (~0.00022 deg latitude)
        val segClose1 = RenderedBreadcrumbSegment(40.7500, -73.9800, 40.7505, -73.9800, tripCount = 1, lastRecordedAtMs = 1_000L)
        val segClose2 = RenderedBreadcrumbSegment(40.75072, -73.9800, 40.7512, -73.9800, tripCount = 1, lastRecordedAtMs = 2_000L)
        val activeCloseChains = CarMapOverlayRenderer.batchSegmentsIntoChains(listOf(segClose1, segClose2), activeSessionCutoffMs = 0L)
        assertEquals("25 m gap (<= 40 m) must bridge into a single continuous breadcrumb chain", 1, activeCloseChains.size)
        assertTrue(activeCloseChains.single().points.size >= 4)

        val archivedCloseChains = CarMapOverlayRenderer.batchSegmentsIntoChains(listOf(segClose1, segClose2))
        assertEquals("Archived collinear chain still bridges 25 m gap into 1 simplified chain", 1, archivedCloseChains.size)
        assertTrue(archivedCloseChains.single().points.size >= 2)

        // ~100 m gap between seg1 end and seg2 start (~0.0009 deg latitude) exceeds 40 m anti-crisscross limit
        val seg1 = RenderedBreadcrumbSegment(40.7500, -73.9800, 40.7505, -73.9800, tripCount = 1, lastRecordedAtMs = 1_000L)
        val seg2 = RenderedBreadcrumbSegment(40.7514, -73.9800, 40.7520, -73.9800, tripCount = 1, lastRecordedAtMs = 2_000L)
        val activeSplitChains = CarMapOverlayRenderer.batchSegmentsIntoChains(listOf(seg1, seg2), activeSessionCutoffMs = 0L)
        assertEquals("100 m gap (> 40 m) must split into 2 chains to prevent corridor crisscrossing", 2, activeSplitChains.size)

        // Live tail anchors directly to interpolated avatar coordinate within 40 m (and rejects > 40 m cross-corridor jumps)
        val liveAvatar = LatLngPoint(40.75225, -73.9800) // ~28 m ahead of seg2 end
        val tail = CarMapOverlayRenderer.computeLiveTailSegment(
            liveAvatarPoint = liveAvatar,
            segments = listOf(seg1, seg2)
        )
        assertNotNull("Live tail must connect nearest breadcrumb within 40 m to avatar", tail)
        assertEquals(liveAvatar, tail!!.points.last())
        assertNull(
            "Live tail > 40 m away must not bridge across corridors",
            CarMapOverlayRenderer.computeLiveTailSegment(
                liveAvatarPoint = LatLngPoint(40.7526, -73.9800), // ~66 m ahead
                segments = listOf(seg1, seg2)
            )
        )

        // Road-snap stitching prepends anchor when within 40 m
        val stitched = RouteBreadcrumbRepository.stitchPathFromAnchor(
            anchor = LatLngPoint(40.7500, -73.9800),
            snappedPath = listOf(LatLngPoint(40.75025, -73.9800), LatLngPoint(40.7505, -73.9800))
        )
        assertEquals(LatLngPoint(40.7500, -73.9800), stitched.first())
    }

    // ── Item 7: Hard SYNC 4A Regression Guard ─────────────────────────────────────────────

    @Test
    fun item7_sync4aRegressionGuardPreserved() {
        val sync4a = AutoViewportMetrics.compute(
            surfaceWidthPx = 1200,
            surfaceHeightPx = 1920,
            surfaceDpi = 240,
            visibleArea = Rect(0, 0, 1200, 1800),
            stableArea = Rect(0, 100, 1200, 1700)
        )
        assertFalse("SYNC 4A portrait must NEVER trigger compact/low-DPI branch", sync4a.isCompactLowDpi)
        assertEquals(AutoHudTextFit.STANDARD_TEXT_SCALE, sync4a.hudTextScaleMultiplier, 0.001f)
        assertEquals(0.0, sync4a.zoomOffset, 0.001)

        // SYNC 4A stationary zoom remains 17.0 (< 3 mph), NOT 17.5
        assertEquals(
            17.0,
            SpeedAutoZoomController.targetZoomForSpeed(0.0, isSatelliteMode = false, zoomOffset = sync4a.zoomOffset, isCompactLowDpi = sync4a.isCompactLowDpi),
            0.001
        )
        assertTrue(sync4a.isStationarySpeedMph(2.0))
        assertFalse("SYNC 4A stationary threshold remains < 3 mph", sync4a.isStationarySpeedMph(4.0))

        // SYNC 4A 150% Mustang Mach-E avatar stays locked at exact 156dp (= 234px @ 240dpi / 1.5 density)
        assertEquals(156, sync4a.vehicleAvatarSizePx)
        assertEquals(234, sync4a.resolveVehicleAvatarSizePx(VehicleProfile.presetMachE().effectiveMapIconScale()))
        assertEquals(156f, sync4a.resolveVehicleAvatarSizePx(1.5f) / sync4a.surfaceDensity, 0.5f)
    }

    private fun measureOpaqueBounds(bitmap: android.graphics.Bitmap): Rect {
        var minX = bitmap.width
        var minY = bitmap.height
        var maxX = -1
        var maxY = -1
        for (y in 0 until bitmap.height) {
            for (x in 0 until bitmap.width) {
                if (Color.alpha(bitmap.getPixel(x, y)) >= 245) {
                    if (x < minX) minX = x
                    if (y < minY) minY = y
                    if (x > maxX) maxX = x
                    if (y > maxY) maxY = y
                }
            }
        }
        return if (maxX >= minX && maxY >= minY) Rect(minX, minY, maxX + 1, maxY + 1) else Rect()
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> allocateWithoutConstructor(clazz: Class<T>): T {
        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val field = unsafeClass.getDeclaredField("theUnsafe").apply { isAccessible = true }
        val unsafe = field.get(null)
        val allocMethod = unsafeClass.getMethod("allocateInstance", Class::class.java)
        return allocMethod.invoke(unsafe, clazz) as T
    }
}
