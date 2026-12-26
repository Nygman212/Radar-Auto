package com.example

import android.location.Location
import com.example.db.RouteBreadcrumbDao
import com.example.db.RouteBreadcrumbEntity
import com.example.service.AddressDisplayFormatter
import com.example.service.RadarForegroundService
import com.example.service.RouteBreadcrumbRepository
import com.example.service.TelemetryGaugeTracker
import com.example.service.TunnelDeadReckoningEngine
import com.example.state.ActiveTripTelemetry
import com.example.state.EvRangeEstimator
import com.example.state.FavoriteDestination
import com.example.state.FavoriteDestinationsStore
import com.example.state.FavoriteSlotType
import com.example.state.GpsLossMuteState
import com.example.state.GpsLossZone
import com.example.state.HomeGarageParkingOrientation
import com.example.state.ParkedVehiclePin
import com.example.state.ParkedVehiclePinJsonCodec
import com.example.state.RadarAppState
import com.example.state.RouteDestination
import com.example.state.VehicleProfile
import kotlinx.coroutines.test.runTest
import org.junit.After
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

/**
 * Consolidated JUnit 4 verification suite for Build 110 (`110.11.20.8`).
 * Uses RobolectricTestRunner (matching Step11207HotfixTest) because android.jar stubs
 * org.json.JSONObject and android.location.Location on the bare JVM unit-test classpath.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Step11208HotfixTest {

    private class FakeRouteBreadcrumbDao : RouteBreadcrumbDao {
        val inserted = mutableListOf<RouteBreadcrumbEntity>()

        override suspend fun getAllSegments(): List<RouteBreadcrumbEntity> =
            inserted.sortedWith(compareBy<RouteBreadcrumbEntity> { it.recordedAtMs }.thenBy { it.id })

        override suspend fun getRecentSince(cutoffMs: Long, limit: Int): List<RouteBreadcrumbEntity> =
            inserted.filter { it.recordedAtMs >= cutoffMs }.takeLast(limit).reversed()

        override suspend fun countSince(cutoffMs: Long): Int =
            inserted.count { it.recordedAtMs >= cutoffMs }

        override suspend fun countAll(): Int = inserted.size

        override suspend fun insertSegment(entity: RouteBreadcrumbEntity) {
            inserted.add(entity)
        }

        override suspend fun insertSegments(entities: List<RouteBreadcrumbEntity>) {
            inserted.addAll(entities)
        }

        override suspend fun pruneBefore(cutoffMs: Long): Int {
            val before = inserted.size
            inserted.removeAll { it.recordedAtMs < cutoffMs }
            return before - inserted.size
        }

        override suspend fun deleteOldestSegments(count: Int): Int {
            val toDrop = count.coerceAtMost(inserted.size)
            repeat(toDrop) { inserted.removeAt(0) }
            return toDrop
        }

        override suspend fun deleteAll() {
            inserted.clear()
        }
    }

    @Before
    fun setUp() {
        RadarAppState.resetSessionLifecycleForTest()
    }

    @After
    fun tearDown() {
        RadarAppState.resetSessionLifecycleForTest()
    }

    @Test
    fun parkedVehiclePinCodecRoundTripsAltitudeAndNoGpsFlagAndLegacyJson() {
        val t0 = 1_700_005_000_000L
        val encoded = ParkedVehiclePinJsonCodec.encode(
            mapOf(
                "veh_garage" to ParkedVehiclePin(
                    vehicleId = "veh_garage",
                    lat = 41.0500,
                    lon = -73.8500,
                    entryBearingDeg = 45f,
                    savedAtMs = t0,
                    isAtHomeGarage = false,
                    altitudeMeters = 84.5,
                    isNoGpsParkingSpot = true
                ),
                "veh_outdoor" to ParkedVehiclePin(
                    vehicleId = "veh_outdoor",
                    lat = 41.0600,
                    lon = -73.8600,
                    entryBearingDeg = 180f,
                    savedAtMs = t0,
                    isAtHomeGarage = false,
                    altitudeMeters = 9_500.0, // out of -500..6000 range -> normalized to null
                    isNoGpsParkingSpot = false
                )
            )
        )
        val decoded = ParkedVehiclePinJsonCodec.decode(encoded)
        assertTrue(decoded["veh_garage"]?.isNoGpsParkingSpot == true)
        assertEquals(84.5, decoded["veh_garage"]!!.altitudeMeters!!, 1e-6)
        assertTrue(decoded["veh_outdoor"]?.isNoGpsParkingSpot == false)
        assertNull(decoded["veh_outdoor"]?.altitudeMeters)

        // Legacy JSON omitting altitudeMeters and isNoGpsParkingSpot defaults safely
        val legacyDecoded = ParkedVehiclePinJsonCodec.decode(
            """[{"vehicleId":"veh_legacy","lat":41.05,"lon":-73.85,"savedAtMs":$t0,"isAtHomeGarage":true}]"""
        )
        assertTrue(legacyDecoded["veh_legacy"]?.isAtHomeGarage == true)
        assertFalse(legacyDecoded["veh_legacy"]?.isNoGpsParkingSpot == true)
        assertNull(legacyDecoded["veh_legacy"]?.altitudeMeters)

        // FavoriteDestinationsStore JSON round-trip for pinZoneStreetOverride (trimmed / blank -> null)
        val withOverride = FavoriteDestination(
            id = FavoriteDestinationsStore.HOME_ID,
            slotType = FavoriteSlotType.HOME,
            label = "Home",
            destination = RouteDestination(
                placeId = "home_place",
                name = "Home",
                address = "White Plains, NY 10606",
                lat = 41.0500,
                lng = -73.8500
            ),
            updatedAtMs = t0,
            entranceLat = 41.0509,
            entranceLon = -73.8500,
            pinZoneStreetOverride = "  Vermont Ave  "
        )
        val withoutOverride = FavoriteDestination(
            id = FavoriteDestinationsStore.WORK_ID,
            slotType = FavoriteSlotType.WORK,
            label = "Work",
            destination = RouteDestination(
                placeId = "work_place",
                name = "Office",
                address = "100 Main St, Stamford, CT",
                lat = 41.0534,
                lng = -73.5387
            ),
            updatedAtMs = t0 + 100L,
            pinZoneStreetOverride = "   "
        )
        val favDecoded = FavoriteDestinationsStore.deserialize(
            FavoriteDestinationsStore.serialize(listOf(withOverride, withoutOverride))
        )
        assertEquals(2, favDecoded.size)
        val decodedHome = favDecoded.first { it.id == FavoriteDestinationsStore.HOME_ID }
        assertEquals("Vermont Ave", decodedHome.pinZoneStreetOverride)
        assertEquals("Vermont Ave", decodedHome.cleanPinZoneStreetOverride)
        assertTrue(decodedHome.hasEntrancePin)
        val decodedWork = favDecoded.first { it.id == FavoriteDestinationsStore.WORK_ID }
        assertNull(decodedWork.pinZoneStreetOverride)
        assertNull(decodedWork.cleanPinZoneStreetOverride)

        // Outdoor vs dead-zone vs matched-zone candidate classification
        val solidFix = Location("gps").apply {
            latitude = 41.0600
            longitude = -73.8600
            accuracy = 8f
        }
        val outdoorPin = RadarForegroundService.resolveParkedVehiclePinCandidate(
            vehicleId = "veh_1",
            lastSolidGpsLocation = solidFix,
            currentLocation = solidFix,
            entryBearingDeg = 180f,
            isInGpsDeadZoneOrGarage = false,
            matchedGarageZone = null,
            favorites = emptyList(),
            savedGpsLossZones = emptyList(),
            nowMs = t0
        )
        assertNotNull(outdoorPin)
        assertFalse(outdoorPin!!.isNoGpsParkingSpot)

        val deadZonePin = RadarForegroundService.resolveParkedVehiclePinCandidate(
            vehicleId = "veh_1",
            lastSolidGpsLocation = solidFix,
            currentLocation = solidFix,
            entryBearingDeg = 180f,
            isInGpsDeadZoneOrGarage = true,
            matchedGarageZone = null,
            favorites = emptyList(),
            savedGpsLossZones = emptyList(),
            nowMs = t0
        )
        assertNotNull(deadZonePin)
        assertTrue(deadZonePin!!.isNoGpsParkingSpot)

        val garageZone = GpsLossZone(
            id = "zone_underground",
            label = "Downtown Garage",
            entryLat = 41.0550,
            entryLng = -73.8550,
            radiusMeters = 150.0,
            enabled = true
        )
        val matchedZonePin = RadarForegroundService.resolveParkedVehiclePinCandidate(
            vehicleId = "veh_1",
            lastSolidGpsLocation = null,
            currentLocation = null,
            entryBearingDeg = 90f,
            isInGpsDeadZoneOrGarage = false,
            matchedGarageZone = garageZone,
            favorites = emptyList(),
            savedGpsLossZones = listOf(garageZone),
            nowMs = t0
        )
        assertNotNull(matchedZonePin)
        assertTrue(matchedZonePin!!.isNoGpsParkingSpot)
        assertEquals(41.0550, matchedZonePin.lat, 1e-6)
        assertEquals(-73.8550, matchedZonePin.lon, 1e-6)
    }

    @Test
    fun favoriteStreetOverrideTakesPriorityAndBlankFallsBackToUnknownInNoGpsZone() {
        val homeLat = 41.0500
        val homeLng = -73.8500
        val homeWithOverride = FavoriteDestination(
            id = FavoriteDestinationsStore.HOME_ID,
            slotType = FavoriteSlotType.HOME,
            label = "Home",
            destination = RouteDestination(
                placeId = "p_home",
                name = "Home",
                address = "14 Guernsey Ave, White Plains, NY 10606",
                lat = homeLat,
                lng = homeLng
            ),
            entranceLat = 41.0509,
            entranceLon = homeLng,
            pinZoneStreetOverride = "Vermont Avenue"
        )
        assertEquals(
            "Vermont Ave",
            RadarForegroundService.extractFormattedFavoriteStreet(homeWithOverride)
        )

        // Blocks "Prospect St" bleed in driveway zone
        val lockedHome = RadarForegroundService.resolveFavoriteZoneStreetOverride(
            lat = 41.05045,
            lng = homeLng,
            candidateStreet = "Prospect St",
            speedMph = 5.0,
            favorites = listOf(homeWithOverride),
            nowMs = 10_000L
        )
        assertTrue(lockedHome.isLocked)
        assertEquals("Vermont Ave", lockedHome.resolvedStreet)

        // Same-street house number promotes while staying locked
        val promotedHome = RadarForegroundService.resolveFavoriteZoneStreetOverride(
            lat = 41.05085,
            lng = homeLng,
            candidateStreet = "18 Vermont Ave",
            speedMph = 6.0,
            favorites = listOf(homeWithOverride),
            nowMs = 11_000L,
            previousState = lockedHome.nextState
        )
        assertTrue(promotedHome.isLocked)
        assertEquals("18 Vermont Ave", promotedHome.resolvedStreet)

        // Releases cleanly after sustained > 8 mph dwell on a real cross-street
        val dwellStart = RadarForegroundService.resolveFavoriteZoneStreetOverride(
            lat = 41.0509,
            lng = homeLng,
            candidateStreet = "Central Park Ave",
            speedMph = 14.0,
            favorites = listOf(homeWithOverride),
            nowMs = 12_000L,
            previousState = promotedHome.nextState,
            bearingDeg = 90.0
        )
        assertTrue(dwellStart.isLocked)
        assertEquals("Vermont Ave", dwellStart.resolvedStreet)

        val released = RadarForegroundService.resolveFavoriteZoneStreetOverride(
            lat = 41.0509,
            lng = homeLng,
            candidateStreet = "Central Park Ave",
            speedMph = 16.0,
            favorites = listOf(homeWithOverride),
            nowMs = 15_000L,
            previousState = dwellStart.nextState,
            bearingDeg = 92.0
        )
        assertFalse(released.isLocked)
        assertEquals("Central Park Ave", released.resolvedStreet)

        // Work with blank override in no-GPS parking zone -> holds "Unknown", blocking bleed
        val workLat = 41.0534
        val workLng = -73.5387
        val workBlankOverride = FavoriteDestination(
            id = FavoriteDestinationsStore.WORK_ID,
            slotType = FavoriteSlotType.WORK,
            label = "Work",
            destination = RouteDestination(
                placeId = "p_work",
                name = "Office",
                address = "Stamford, CT",
                lat = workLat,
                lng = workLng
            ),
            entranceLat = workLat,
            entranceLon = workLng,
            pinZoneStreetOverride = null
        )
        val blockedWashington = RadarForegroundService.resolveFavoriteZoneStreetOverride(
            lat = workLat,
            lng = workLng,
            candidateStreet = "Washington Blvd",
            speedMph = 4.0,
            favorites = listOf(workBlankOverride),
            nowMs = 20_000L,
            isGarageMuteActive = true,
            isNoGpsParkingZone = true
        )
        assertTrue(blockedWashington.isLocked)
        assertEquals(AddressDisplayFormatter.UNKNOWN_ROAD_PLACEHOLDER, blockedWashington.resolvedStreet)

        val blockedNorthState = RadarForegroundService.resolveFavoriteZoneStreetOverride(
            lat = workLat,
            lng = workLng,
            candidateStreet = "North State St",
            speedMph = 5.0,
            favorites = listOf(workBlankOverride),
            nowMs = 21_000L,
            previousState = blockedWashington.nextState,
            isGarageMuteActive = true,
            isNoGpsParkingZone = true
        )
        assertTrue(blockedNorthState.isLocked)
        assertEquals(AddressDisplayFormatter.UNKNOWN_ROAD_PLACEHOLDER, blockedNorthState.resolvedStreet)

        // LowSpeedStreetSwitchDebouncer: Tick-1 commit exiting "Unknown" -> "North State St",
        // and rejects "Unknown" after a real street is committed.
        val debouncer = AddressDisplayFormatter.LowSpeedStreetSwitchDebouncer()
        assertTrue(AddressDisplayFormatter.isUncommittedPlaceholderStreet(AddressDisplayFormatter.UNKNOWN_ROAD_PLACEHOLDER))
        assertFalse(AddressDisplayFormatter.isUncommittedPlaceholderStreet("North State St"))

        val tick1Real = debouncer.evaluate(
            currentStreet = AddressDisplayFormatter.UNKNOWN_ROAD_PLACEHOLDER,
            candidateStreet = "North State St",
            speedMph = 6.0,
            lat = workLat,
            lng = workLng,
            bearingDeg = 90.0,
            nowMs = 25_000L
        )
        assertEquals("North State St", tick1Real)

        val rejectUnknownAfterCommit = debouncer.evaluate(
            currentStreet = "North State St",
            candidateStreet = AddressDisplayFormatter.UNKNOWN_ROAD_PLACEHOLDER,
            speedMph = 0.0,
            lat = workLat,
            lng = workLng,
            bearingDeg = 90.0,
            nowMs = 26_000L
        )
        assertEquals("North State St", rejectUnknownAfterCommit)
    }

    @Test
    fun resolveParkedVehiclePinPreservesIndoorDrSpotSeparatelyFromEntrancePinWithAltitude() {
        val t0 = 1_700_010_000_000L
        val entranceLat = 41.0500
        val entranceLng = -73.8500
        val indoorSpot = TunnelDeadReckoningEngine.projectForward(
            lat = entranceLat,
            lng = entranceLng,
            bearingDeg = 90.0,
            distanceMeters = 120.0
        )
        val garageFav = FavoriteDestination(
            id = FavoriteDestinationsStore.WORK_ID,
            slotType = FavoriteSlotType.WORK,
            label = "Work Garage",
            destination = RouteDestination(
                placeId = "work_garage",
                name = "Work Garage",
                address = "100 Main St",
                lat = entranceLat,
                lng = entranceLng
            ),
            entranceLat = entranceLat,
            entranceLon = entranceLng
        )
        val solidEntryFix = Location("gps").apply {
            latitude = entranceLat
            longitude = entranceLng
            accuracy = 8f
            altitude = 12.0
        }
        val indoorDrPose = Location(TunnelDeadReckoningEngine.PROVIDER_DEAD_RECKONING).apply {
            latitude = indoorSpot.lat
            longitude = indoorSpot.lng
            accuracy = 15f
        }

        val resolved = RadarForegroundService.resolveParkedVehiclePinCandidate(
            vehicleId = "veh_ev",
            lastSolidGpsLocation = solidEntryFix,
            currentLocation = indoorDrPose,
            entryBearingDeg = 90f,
            isInGpsDeadZoneOrGarage = true,
            matchedGarageZone = null,
            favorites = listOf(garageFav),
            savedGpsLossZones = emptyList(),
            nowMs = t0,
            parkedAltitudeMeters = 67.2
        )
        assertNotNull(resolved)
        assertTrue(resolved!!.isNoGpsParkingSpot)
        assertEquals(indoorSpot.lat, resolved.lat, 1e-6)
        assertEquals(indoorSpot.lng, resolved.lon, 1e-6)
        assertEquals(67.2, resolved.altitudeMeters!!, 1e-6)
        // Entrance Pin remains untouched at the street mouth
        assertEquals(entranceLat, garageFav.entranceLat!!, 1e-6)
        assertEquals(entranceLng, garageFav.entranceLon!!, 1e-6)

        // Pose beyond 400.0 m cap is rejected in favor of solid Entry Fix
        val farDrSpot = TunnelDeadReckoningEngine.projectForward(
            lat = entranceLat,
            lng = entranceLng,
            bearingDeg = 90.0,
            distanceMeters = RadarForegroundService.PARKED_PIN_INDOOR_POSE_MAX_DISTANCE_METERS + 50.0
        )
        val farDrPose = Location(TunnelDeadReckoningEngine.PROVIDER_DEAD_RECKONING).apply {
            latitude = farDrSpot.lat
            longitude = farDrSpot.lng
            accuracy = 15f
        }
        val cappedFallback = RadarForegroundService.resolveParkedVehiclePinCandidate(
            vehicleId = "veh_ev",
            lastSolidGpsLocation = solidEntryFix,
            currentLocation = farDrPose,
            entryBearingDeg = 90f,
            isInGpsDeadZoneOrGarage = true,
            matchedGarageZone = null,
            favorites = listOf(garageFav),
            savedGpsLossZones = emptyList(),
            nowMs = t0,
            parkedAltitudeMeters = 67.2
        )
        assertNotNull(cappedFallback)
        assertEquals(entranceLat, cappedFallback!!.lat, 1e-6)
        assertEquals(entranceLng, cappedFallback.lon, 1e-6)
        assertEquals(67.2, cappedFallback.altitudeMeters!!, 1e-6)
    }

    @Test
    fun noGpsGarageExitColdStartDrRunsUnderGarageMuteAndSeedsBarometerAltitude() {
        val t0 = 1_700_020_000_000L
        val garagePin = ParkedVehiclePin(
            vehicleId = "veh_1",
            lat = 41.0500,
            lon = -73.8500,
            entryBearingDeg = 90f,
            savedAtMs = t0,
            isAtHomeGarage = false,
            altitudeMeters = 92.5,
            isNoGpsParkingSpot = true
        )
        val engine = TunnelDeadReckoningEngine()
        assertTrue(
            TunnelDeadReckoningEngine.shouldUseNoGpsGarageExitColdStartDr(
                garagePin,
                HomeGarageParkingOrientation.NOSE_IN_FORWARD
            )
        )
        RadarAppState.updateGpsLossMuteState(
            GpsLossMuteState(
                isGpsLost = true,
                isMutedForGpsLoss = true,
                matchedZoneId = "zone_garage_1"
            )
        )

        val entered = engine.enterColdStartParkedPinPure(
            pin = garagePin,
            orientation = HomeGarageParkingOrientation.NOSE_IN_FORWARD,
            nowMs = t0
        )
        assertNotNull(entered)
        assertEquals(
            TunnelDeadReckoningEngine.ColdStartParkedPinBranch.NO_GPS_GARAGE_EXIT_DR,
            entered!!.branch
        )
        assertTrue(engine.isNoGpsGarageExitColdStartDrActive())
        assertTrue(engine.isAnyColdStartDrActive())
        assertTrue(engine.isPotentiallyInDropout(t0))

        // Seed barometer altitude immediately without NaN and refuse re-seed once locked
        val tracker = TelemetryGaugeTracker()
        assertFalse(tracker.seedBarometerAltitudeFromParkedPin(Double.NaN, t0))
        assertFalse(tracker.seedBarometerAltitudeFromParkedPin(7_000.0, t0))
        assertTrue(tracker.seedBarometerAltitudeFromParkedPin(garagePin.altitudeMeters!!, t0))
        val seededAlt = tracker.snapshot().currentAltitudeMeters
        assertNotNull(seededAlt)
        assertTrue(seededAlt!!.isFinite())
        assertEquals(92.5, seededAlt, 1e-4)
        assertFalse(tracker.seedBarometerAltitudeFromParkedPin(150.0, t0 + 1_000L))
        assertEquals(92.5, tracker.snapshot().currentAltitudeMeters!!, 1e-4)

        // Supply high speed (25 mph) under active GARAGE MUTE; DR must NOT freeze and must clamp to 15 mph
        engine.onCarHardwareSpeed(25.0 * 0.44704, nowMs = t0 + 500L)
        val tick1 = engine.tick(
            nowMs = t0 + 1_000L,
            context = TunnelDeadReckoningEngine.DeadReckoningContext(isGarageMuteActive = true)
        )
        assertNotNull(tick1)
        assertTrue(tick1!!.state.isActive)
        assertFalse(tick1.state.isImuStopped)
        assertEquals(
            TunnelDeadReckoningEngine.COLD_START_GARAGE_EXIT_DR_MAX_SPEED_MPS,
            tick1.state.speedMps,
            1e-4
        )
        val movedAfterTick1 = tick1.location.latitude != garagePin.lat ||
            tick1.location.longitude != garagePin.lon
        assertTrue("Expected NO_GPS_GARAGE_EXIT_DR to propagate under GARAGE MUTE", movedAfterTick1)

        // Clean exit on 3 consecutive outdoor Solid-Lock fixes
        val startPt = com.example.state.LatLngPoint(tick1.location.latitude, tick1.location.longitude)
        var exited = false
        for (i in 1..3) {
            val pt = TunnelDeadReckoningEngine.projectForward(startPt.lat, startPt.lng, 90.0, i * 10.0)
            val gate = engine.evaluateColdStartSolidLockPure(
                lat = pt.lat,
                lng = pt.lng,
                accuracyMeters = 6f,
                speedMps = 6.0,
                bearingDeg = 90.0,
                arbitratedSpeedMph = 13.4,
                nowMs = t0 + 1_000L + i * 1_000L
            )
            if (gate.solidLockPassed) {
                exited = true
                assertFalse(gate.isColdStartActive)
            }
        }
        assertTrue("Expected outdoor Solid-Lock to exit NO_GPS_GARAGE_EXIT_DR", exited)

        // Legacy outdoor/non-no-GPS spot still uses PIN_HOLD
        val outdoorPin = garagePin.copy(isNoGpsParkingSpot = false, altitudeMeters = null)
        val outdoorEntered = engine.enterColdStartParkedPinPure(
            pin = outdoorPin,
            orientation = HomeGarageParkingOrientation.NOSE_IN_FORWARD,
            nowMs = t0 + 10_000L
        )
        assertNotNull(outdoorEntered)
        assertEquals(
            TunnelDeadReckoningEngine.ColdStartParkedPinBranch.PIN_HOLD,
            outdoorEntered!!.branch
        )
        assertFalse(engine.isNoGpsGarageExitColdStartDrActive())
        assertFalse(engine.isAnyColdStartDrActive())
    }

    @Test
    fun indoorDrBreadcrumbBypassRecordsMovingDrWhileKeepingRawDegradedGnssBlocked() = runTest {
        assertFalse(
            RouteBreadcrumbRepository.shouldConnectGap(
                previousTripSessionId = "s1",
                currentTripSessionId = "s1",
                elapsedMs = 2_000L,
                distanceMeters = 12.0,
                horizontalAccuracyMeters = 65f,
                allowDeadReckoningPose = false
            )
        )
        assertTrue(
            RouteBreadcrumbRepository.shouldConnectGap(
                previousTripSessionId = "s1",
                currentTripSessionId = "s1",
                elapsedMs = 2_000L,
                distanceMeters = 12.0,
                horizontalAccuracyMeters = 65f,
                allowDeadReckoningPose = true
            )
        )
        assertTrue(
            RouteBreadcrumbRepository.shouldSplitPolylineSegment(
                previousTripSessionId = "s1",
                currentTripSessionId = "s1",
                elapsedMs = 2_000L,
                distanceMeters = 12.0,
                horizontalAccuracyMeters = 65f,
                allowDeadReckoningPose = false
            )
        )
        assertFalse(
            RouteBreadcrumbRepository.shouldSplitPolylineSegment(
                previousTripSessionId = "s1",
                currentTripSessionId = "s1",
                elapsedMs = 2_000L,
                distanceMeters = 12.0,
                horizontalAccuracyMeters = 65f,
                allowDeadReckoningPose = true
            )
        )

        val dao = FakeRouteBreadcrumbDao()
        val repo = RouteBreadcrumbRepository(dao)
        val t0 = 1_700_030_000_000L
        val originLat = 41.0500
        val originLng = -73.8500

        fun makeFix(provider: String, distMeters: Double, acc: Float, timeMs: Long): Location {
            val pt = TunnelDeadReckoningEngine.projectForward(originLat, originLng, 90.0, distMeters)
            return Location(provider).apply {
                latitude = pt.lat
                longitude = pt.lng
                bearing = 90f
                accuracy = acc
                time = timeMs
            }
        }

        // Raw degraded GNSS fix (> 35m) stays blocked when allowDeadReckoningPose = false
        assertFalse(
            repo.recordLocation(
                location = makeFix("gps", 0.0, 65f, t0),
                speedMph = 8.0,
                tripSessionId = "sess_1",
                nowMs = t0,
                isDeadReckoned = false,
                enableFreeDriveRoadSnap = false,
                allowDeadReckoningPose = false
            )
        )
        // Moving DR fix stays blocked when allowDeadReckoningPose = false
        assertFalse(
            repo.recordLocation(
                location = makeFix(TunnelDeadReckoningEngine.PROVIDER_DEAD_RECKONING, 0.0, 15f, t0 + 1_000L),
                speedMph = 8.0,
                tripSessionId = "sess_1",
                nowMs = t0 + 1_000L,
                isDeadReckoned = true,
                enableFreeDriveRoadSnap = false,
                allowDeadReckoningPose = false
            )
        )
        // Stationary DR fix (<= 1.5 mph) stays blocked even with allowDeadReckoningPose = true
        assertFalse(
            repo.recordLocation(
                location = makeFix(TunnelDeadReckoningEngine.PROVIDER_DEAD_RECKONING, 0.0, 15f, t0 + 2_000L),
                speedMph = 1.0,
                tripSessionId = "sess_1",
                nowMs = t0 + 2_000L,
                isDeadReckoned = true,
                enableFreeDriveRoadSnap = false,
                allowDeadReckoningPose = true
            )
        )
        // Moving DR poses (allowDeadReckoningPose = true, 6.0 mph, >= 8 m spacing) seed & persist cleanly
        repo.recordLocation(
            location = makeFix(TunnelDeadReckoningEngine.PROVIDER_DEAD_RECKONING, 0.0, 15f, t0 + 3_000L),
            speedMph = 6.0,
            tripSessionId = "sess_1",
            nowMs = t0 + 3_000L,
            isDeadReckoned = true,
            enableFreeDriveRoadSnap = false,
            allowDeadReckoningPose = true
        )
        repo.recordLocation(
            location = makeFix(TunnelDeadReckoningEngine.PROVIDER_DEAD_RECKONING, 12.0, 15f, t0 + 6_000L),
            speedMph = 6.0,
            tripSessionId = "sess_1",
            nowMs = t0 + 6_000L,
            isDeadReckoned = true,
            enableFreeDriveRoadSnap = false,
            allowDeadReckoningPose = true
        )
        val recordedThird = repo.recordLocation(
            location = makeFix(TunnelDeadReckoningEngine.PROVIDER_DEAD_RECKONING, 24.0, 15f, t0 + 9_000L),
            speedMph = 6.0,
            tripSessionId = "sess_1",
            nowMs = t0 + 9_000L,
            isDeadReckoned = true,
            enableFreeDriveRoadSnap = false,
            allowDeadReckoningPose = true
        )
        assertTrue("Expected moving indoor DR segment to record with allowDeadReckoningPose = true", recordedThird)
        assertTrue("Expected persisted breadcrumb rows in fake DAO", dao.inserted.isNotEmpty())
    }

    @Test
    fun motorwayGuardBlocksTaylorStreetResidentialFallbackInCongestedTraffic() {
        assertEquals(35, RadarForegroundService.MOTORWAY_GUARD_RESIDENTIAL_LIMIT_MAX_MPH)

        // Congested traffic (~22 mph) on active I-95 S motorway step blocks residential fallback
        assertTrue(
            RadarForegroundService.shouldBlockResidentialFallbackOnMotorway(
                isActiveNav = true,
                isActiveNavHighwayStep = true,
                expectedStreet = "I-95 S",
                geocoderThoroughfare = "Taylor Street",
                roadUseTags = emptyList()
            )
        )
        assertTrue(
            RadarForegroundService.shouldRejectNonMotorwayTomTomSampleOnActiveMotorway(
                isActiveNav = true,
                isActiveNavHighwayStep = true,
                resolvedRoadName = "Taylor Street",
                resolvedFormattedAddress = "42 Taylor Street, Stamford, CT",
                resolvedRoadUseTags = listOf("residential"),
                resolvedLimitMph = 25
            )
        )
        // Limit <= 35 mph rejected even if road tags claim motorway
        assertTrue(
            RadarForegroundService.shouldRejectNonMotorwayTomTomSampleOnActiveMotorway(
                isActiveNav = true,
                isActiveNavHighwayStep = true,
                resolvedRoadName = "I-95 S",
                resolvedFormattedAddress = "I-95 S",
                resolvedRoadUseTags = listOf("motorway"),
                resolvedLimitMph = 35
            )
        )
        // Real motorway sample with highway limit allowed
        assertFalse(
            RadarForegroundService.shouldRejectNonMotorwayTomTomSampleOnActiveMotorway(
                isActiveNav = true,
                isActiveNavHighwayStep = true,
                resolvedRoadName = "I-95 S",
                resolvedFormattedAddress = "I-95 S",
                resolvedRoadUseTags = listOf("motorway"),
                resolvedLimitMph = 65
            )
        )
        // Non-motorway city driving does not block Taylor Street
        assertFalse(
            RadarForegroundService.shouldBlockResidentialFallbackOnMotorway(
                isActiveNav = true,
                isActiveNavHighwayStep = false,
                expectedStreet = "Main St",
                geocoderThoroughfare = "Taylor Street",
                roadUseTags = listOf("residential")
            )
        )
        assertFalse(
            RadarForegroundService.shouldRejectNonMotorwayTomTomSampleOnActiveMotorway(
                isActiveNav = true,
                isActiveNavHighwayStep = false,
                resolvedRoadName = "Taylor Street",
                resolvedFormattedAddress = "42 Taylor Street, Stamford, CT",
                resolvedRoadUseTags = listOf("residential"),
                resolvedLimitMph = 25
            )
        )
    }

    @Test
    fun evEconomyBaselinePersistsIntoFreeDriveAfterTripCompletionAndResetsOnExplicitReset() {
        val t0 = 1_700_040_000_000L
        assertTrue(
            RadarAppState.shouldPreserveEvBaselineAcrossRouteTransition(
                hasActiveTripBaseline = true,
                sessionDrivenMiles = 0.5,
                activeBatteryPercent = 80f
            )
        )
        assertFalse(
            RadarAppState.shouldPreserveEvBaselineAcrossRouteTransition(
                hasActiveTripBaseline = true,
                sessionDrivenMiles = 0.0,
                activeBatteryPercent = 80f
            )
        )

        RadarAppState.applyActiveVehicleProfile(VehicleProfile.presetMachE())
        RadarAppState.updateCarHardwareEnergyProfile(true)
        RadarAppState.updateActiveTrip(ActiveTripTelemetry(startedAtMs = t0, distanceMeters = 0.0))
        RadarAppState.updateCarHardwareEnergyLevel(
            batteryPercent = 80f,
            rangeRemainingMeters = (240.0 * EvRangeEstimator.METERS_PER_MILE).toFloat(),
            isLow = false,
            updatedAtMs = t0
        )
        RadarAppState.updateActiveTrip(
            ActiveTripTelemetry(
                startedAtMs = t0,
                distanceMeters = 10.0 * EvRangeEstimator.METERS_PER_MILE
            )
        )
        RadarAppState.updateCarHardwareEnergyLevel(
            batteryPercent = 76f,
            rangeRemainingMeters = (226.0 * EvRangeEstimator.METERS_PER_MILE).toFloat(),
            isLow = false,
            updatedAtMs = t0 + 600_000L
        )
        val initialAvg = RadarAppState.evTelemetryState.value.tripAvgMiPerKwh
        val initialIns = RadarAppState.evTelemetryState.value.recentWindowMiPerKwh
        assertNotNull(initialAvg)
        assertNotNull(initialIns)

        // Arrival / markTripCompleted -> Free Drive preserves Avg & Ins for moved trips
        RadarAppState.markTripCompleted(reason = "Arrived", arrivedAtDestination = true)
        assertEquals(initialAvg!!, RadarAppState.evTelemetryState.value.tripAvgMiPerKwh!!, 1e-6)
        assertEquals(initialIns!!, RadarAppState.evTelemetryState.value.recentWindowMiPerKwh!!, 1e-6)

        // stopNavigation -> Free Drive preserves Avg & Ins
        RadarAppState.stopNavigation(markTripEnded = false)
        assertEquals(initialAvg, RadarAppState.evTelemetryState.value.tripAvgMiPerKwh!!, 1e-6)
        assertEquals(initialIns, RadarAppState.evTelemetryState.value.recentWindowMiPerKwh!!, 1e-6)

        // endActiveRouteEarly -> Free Drive preserves Avg & Ins
        RadarAppState.endActiveRouteEarly()
        assertEquals(initialAvg, RadarAppState.evTelemetryState.value.tripAvgMiPerKwh!!, 1e-6)
        assertEquals(initialIns, RadarAppState.evTelemetryState.value.recentWindowMiPerKwh!!, 1e-6)

        // Explicit saveAndResetTrip resets cleanly
        RadarAppState.saveAndResetTrip()
        assertNull(RadarAppState.evTelemetryState.value.tripAvgMiPerKwh)
        assertNull(RadarAppState.evTelemetryState.value.recentWindowMiPerKwh)

        // Re-seed and verify charging rise resets cleanly
        RadarAppState.updateActiveTrip(ActiveTripTelemetry(startedAtMs = t0 + 700_000L, distanceMeters = 0.0))
        RadarAppState.updateCarHardwareEnergyLevel(
            batteryPercent = 76f,
            rangeRemainingMeters = (226.0 * EvRangeEstimator.METERS_PER_MILE).toFloat(),
            isLow = false,
            updatedAtMs = t0 + 700_000L
        )
        RadarAppState.updateActiveTrip(
            ActiveTripTelemetry(
                startedAtMs = t0 + 700_000L,
                distanceMeters = 10.0 * EvRangeEstimator.METERS_PER_MILE
            )
        )
        RadarAppState.updateCarHardwareEnergyLevel(
            batteryPercent = 72f,
            rangeRemainingMeters = (212.0 * EvRangeEstimator.METERS_PER_MILE).toFloat(),
            isLow = false,
            updatedAtMs = t0 + 1_300_000L
        )
        assertNotNull(RadarAppState.evTelemetryState.value.tripAvgMiPerKwh)
        RadarAppState.updateCarHardwareEnergyLevel(
            batteryPercent = 85f,
            rangeRemainingMeters = (255.0 * EvRangeEstimator.METERS_PER_MILE).toFloat(),
            isLow = false,
            updatedAtMs = t0 + 1_900_000L
        )
        assertNull(RadarAppState.evTelemetryState.value.tripAvgMiPerKwh)

        // Profile switch resets cleanly
        val secondEv = VehicleProfile.presetMachE().copy(id = "veh_ev_2", displayName = "Rivian R1S")
        RadarAppState.applyActiveVehicleProfile(secondEv)
        assertNull(RadarAppState.evTelemetryState.value.tripAvgMiPerKwh)
    }
}
