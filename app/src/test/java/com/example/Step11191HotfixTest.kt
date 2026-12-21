package com.example

import com.example.auto.TurnSubPillBinder
import com.example.heatmap.AlertEncounterTracker
import com.example.phone.formatCockpitEvEfficiencySummary
import com.example.service.NavigatorHolder
import com.example.service.OfflineReturnRouteCache
import com.example.service.TunnelDeadReckoningEngine
import com.example.state.EvEfficiencyUnit
import com.example.state.EvRangeEstimator
import com.example.state.EvTelemetryState
import com.example.state.FavoriteDestination
import com.example.state.FavoriteSlotType
import com.example.state.HomeGarageParkingOrientation
import com.example.state.LatLngPoint
import com.example.state.ManeuverDirection
import com.example.state.OpenRoutePlan
import com.example.state.OpenRouteStep
import com.example.state.ParkedVehiclePin
import com.example.state.RadarAppState
import com.example.state.RadarBand
import com.example.state.RadarDirection
import com.example.state.RouteDestination
import com.example.state.UnidenAlert
import com.example.trip.TripSessionTracker
import com.example.uniden.RadarAdapterCoordinator
import com.example.uniden.RadarSessionState
import com.example.uniden.SessionManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class Step11191HotfixTest {

    @Test
    fun kaMidPassMuteCommitsSinglePeakEncounter() {
        RadarAppState.resetSessionLifecycleForTest()
        RadarAdapterCoordinator.resetMuteLatchForTest()
        val tracker = AlertEncounterTracker("trip_ka_1")
        val tripTracker = TripSessionTracker()
        val sessionManager = SessionManager()
        val t0 = 1_700_000_000_000L
        tripTracker.startSession(t0)

        val frontPeak = UnidenAlert(
            id = "ka_1",
            band = RadarBand.KA,
            frequencyGhz = 34.700,
            frequencyMhz = 34_700,
            signalBars = 8,
            maxBars = 8,
            direction = RadarDirection.FRONT,
            isMuted = false,
            timestampMs = t0
        )
        assertEquals(
            RadarSessionState.ACTIVE,
            sessionManager.onPacket(frontPeak, nowMs = t0, speedMph = 55.0, lat = 42.3000, lng = -83.2000).state
        )
        assertNull(
            tracker.onAlertPacketAtCoordinates(
                alert = frontPeak,
                lat = 42.3000,
                lng = -83.2000,
                bearingDeg = 0.0,
                speedMph = 55.0,
                speedLimitMph = 55,
                roadName = "I-96 E",
                sabreAlerts = emptyList(),
                nowMs = t0
            )
        )
        assertEquals(
            1,
            tripTracker.onRadarAlert(
                alertKey = "KA_34700",
                band = RadarBand.KA,
                nowMs = t0,
                lat = 42.3000,
                lng = -83.2000,
                frequencyMhz = 34_700,
                speedMph = 55.0
            ).radarAlertsCount
        )

        // User mutes mid-pass -> BTreqMUTE:1 opens 4,000 ms post-mute TX silence holdover.
        val muteAt = t0 + 500L
        RadarAdapterCoordinator.openPostMuteTxSilenceHoldover(expectedMuted = true, nowMs = muteAt)
        val afterSilenceAt = muteAt + 2_100L
        assertTrue(RadarAdapterCoordinator.isPostMuteTxSilenceHoldoverActive(afterSilenceAt))
        assertEquals(true, RadarAdapterCoordinator.getPostMuteTxHoldoverExpectedMuted(afterSilenceAt))
        assertNull(tracker.flushIfIdle(nowMs = afterSilenceAt))
        assertTrue(tracker.hasActiveSession())

        // Detector resumes as muted Rear pass-by 2.15 s later within +/-15 MHz & 10s moving bridge.
        val rearAt = afterSilenceAt + 50L
        val rearMuted = UnidenAlert(
            id = "ka_1_rear",
            band = RadarBand.KA,
            frequencyGhz = 34.702,
            frequencyMhz = 34_702,
            signalBars = 4,
            maxBars = 8,
            direction = RadarDirection.REAR,
            isMuted = true,
            hardwareMuteCode = 2,
            timestampMs = rearAt
        )
        RadarAdapterCoordinator.clearPostMuteTxSilenceHoldover()
        assertFalse(RadarAdapterCoordinator.isPostMuteTxSilenceHoldoverActive(rearAt))
        assertNull(
            tracker.onAlertPacketAtCoordinates(
                alert = rearMuted,
                lat = 42.3012,
                lng = -83.2000,
                bearingDeg = 0.0,
                speedMph = 55.0,
                speedLimitMph = 55,
                roadName = "I-96 E",
                sabreAlerts = emptyList(),
                nowMs = rearAt
            )
        )
        assertEquals(
            1,
            tripTracker.onRadarAlert(
                alertKey = "KA_34702_REAR",
                band = RadarBand.KA,
                nowMs = rearAt,
                lat = 42.3012,
                lng = -83.2000,
                frequencyMhz = 34_702,
                speedMph = 55.0
            ).radarAlertsCount
        )

        // Detector emits 0&0&0&0 clear -> encounter flushes once with true peak 8/8 and Ka pass-by exemption.
        assertNull(
            tracker.onAlertPacketAtCoordinates(
                alert = null,
                lat = 42.3020,
                lng = -83.2000,
                bearingDeg = 0.0,
                speedMph = 55.0,
                speedLimitMph = 55,
                roadName = "I-96 E",
                sabreAlerts = emptyList(),
                nowMs = rearAt + 500L
            )
        )
        val committed = tracker.flushIfIdle(nowMs = rearAt + AlertEncounterTracker.IDLE_FLUSH_MS)
        assertNotNull(committed)
        committed!!
        assertEquals(RadarBand.KA, committed.band)
        assertEquals(8, committed.peakBars)
        assertEquals(RadarDirection.FRONT, committed.direction)
        assertEquals(RadarDirection.REAR, committed.endDirection)
        assertFalse(committed.isMovingFollowSource)
        assertTrue(AlertEncounterTracker.isHeatmapEligible(committed))
        assertFalse(
            AlertEncounterTracker.isMovingFollowEncounter(
                travelDistanceMeters = 1_200.0,
                durationMs = 30_000L,
                speedMph = 55.0,
                startDirection = RadarDirection.FRONT,
                endDirection = RadarDirection.REAR,
                hadDirectionPassBy = true,
                band = RadarBand.KA
            )
        )
        assertEquals(1, tripTracker.snapshot(rearAt + 5_000L).radarAlertsCount)
    }

    @Test
    fun evUnitConversionsRoundTripInvertedBoundsAndLabels() {
        val canonical = 2.6
        val whPerMi = EvRangeEstimator.fromMiPerKwh(canonical, EvEfficiencyUnit.WH_PER_MI)
        val kwhPer100Km = EvRangeEstimator.fromMiPerKwh(canonical, EvEfficiencyUnit.KWH_PER_100KM)
        val whPerKm = EvRangeEstimator.fromMiPerKwh(canonical, EvEfficiencyUnit.WH_PER_KM)
        val kmPerKwh = EvRangeEstimator.fromMiPerKwh(canonical, EvEfficiencyUnit.KM_PER_KWH)

        assertEquals("384.6", EvRangeEstimator.formatEfficiencyOneDecimal(canonical, EvEfficiencyUnit.WH_PER_MI))
        assertEquals("23.9", EvRangeEstimator.formatEfficiencyOneDecimal(canonical, EvEfficiencyUnit.KWH_PER_100KM))
        assertEquals("239.0", EvRangeEstimator.formatEfficiencyOneDecimal(canonical, EvEfficiencyUnit.WH_PER_KM))
        assertEquals("4.2", EvRangeEstimator.formatEfficiencyOneDecimal(canonical, EvEfficiencyUnit.KM_PER_KWH))

        assertEquals(canonical, EvRangeEstimator.toMiPerKwh(whPerMi, EvEfficiencyUnit.WH_PER_MI), 1e-6)
        assertEquals(canonical, EvRangeEstimator.toMiPerKwh(kwhPer100Km, EvEfficiencyUnit.KWH_PER_100KM), 1e-6)
        assertEquals(canonical, EvRangeEstimator.toMiPerKwh(whPerKm, EvEfficiencyUnit.WH_PER_KM), 1e-6)
        assertEquals(canonical, EvRangeEstimator.toMiPerKwh(kmPerKwh, EvEfficiencyUnit.KM_PER_KWH), 1e-6)

        val usBounds = EvRangeEstimator.displayEfficiencyBounds(EvEfficiencyUnit.MI_PER_KWH)
        assertEquals(0.5, usBounds.first, 1e-6)
        assertEquals(8.0, usBounds.second, 1e-6)

        val whMiBounds = EvRangeEstimator.displayEfficiencyBounds(EvEfficiencyUnit.WH_PER_MI)
        assertEquals(125.0, whMiBounds.first, 1e-6)
        assertEquals(2000.0, whMiBounds.second, 1e-6)
        assertTrue(whMiBounds.first < whMiBounds.second)

        val kwh100Bounds = EvRangeEstimator.displayEfficiencyBounds(EvEfficiencyUnit.KWH_PER_100KM)
        assertTrue(kwh100Bounds.first < kwh100Bounds.second)

        val nowMs = 1_700_000_500_000L
        val liveEv = EvTelemetryState(
            batteryPercent = 72f,
            currentRangeMiles = 180.0,
            estimatedArrivalPercent = 64,
            estimatedArrivalRangeMiles = 158.0,
            isElectricSourceActive = true,
            updatedAtMs = nowMs,
            tripAvgMiPerKwh = canonical,
            recentWindowMiPerKwh = 3.1
        )
        assertEquals("⚡ 64%", TurnSubPillBinder.formatActiveTripArrivalEvPercent(liveEv, nowMs = nowMs))
        assertEquals(
            "⚡ ~64%",
            TurnSubPillBinder.formatActiveTripArrivalEvPercent(liveEv.copy(batteryPercent = null), nowMs = nowMs)
        )
        val aaLabel = TurnSubPillBinder.formatEvEfficiencySummary(
            evTelemetry = liveEv,
            useMetricUnits = false,
            nowMs = nowMs,
            efficiencyUnit = EvEfficiencyUnit.MI_PER_KWH
        )
        val cockpitLabel = formatCockpitEvEfficiencySummary(
            evTelemetry = liveEv,
            useMetricUnits = false,
            nowMs = nowMs,
            efficiencyUnit = EvEfficiencyUnit.MI_PER_KWH
        )
        assertEquals("Avg: 2.6 • Ins: 3.1", aaLabel)
        assertEquals(aaLabel, cockpitLabel)
        assertEquals(
            "Avg: 384.6 • Ins: 322.6",
            TurnSubPillBinder.formatEvEfficiencySummary(
                evTelemetry = liveEv,
                useMetricUnits = false,
                nowMs = nowMs,
                efficiencyUnit = EvEfficiencyUnit.WH_PER_MI
            )
        )
    }

    @Test
    fun evInstantWindowRespondsWithinOneAndHalfMiles() {
        val t0 = 1_700_001_000_000L
        var samples = emptyList<EvRangeEstimator.EvEfficiencySample>()
        val baselineMiPerKwh = 3.2
        val usableKwh = 91.0
        val startRangeMiles = 250.0
        val stepDistances = listOf(0.0, 0.3, 0.6, 0.9, 1.2, 1.4)
        stepDistances.forEachIndexed { idx, miles ->
            // Heavy-foot ~1.6 mi/kWh drain: consumes ~2x nominal range & ~0.96% SoC over 1.4 mi.
            val effectiveRangeDropMiles = miles * (baselineMiPerKwh / 1.6)
            val rangeMeters = ((startRangeMiles - effectiveRangeDropMiles) * EvRangeEstimator.METERS_PER_MILE).toFloat()
            val soc = (80.0 - ((miles / 1.6) / usableKwh) * 100.0).toFloat()
            samples = EvRangeEstimator.appendEfficiencySample(
                samples = samples,
                tripDistanceMiles = miles,
                batteryPercent = soc,
                timestampMs = t0 + idx * 12_000L,
                rangeRemainingMeters = rangeMeters
            )
        }

        val updatedIns = EvRangeEstimator.computeRecentWindowMiPerKwh(
            samples = samples,
            usableBatteryKwh = usableKwh,
            effectiveBaselineMiPerKwh = baselineMiPerKwh,
            previousRecentWindowMiPerKwh = baselineMiPerKwh
        )
        assertNotNull(updatedIns)
        // Expected single 0.35 EMA step from 3.2 toward ~1.6 -> ~2.64 mi/kWh within 1.4 mi.
        assertTrue("Expected instant efficiency to respond down within 1.4 mi, got $updatedIns", updatedIns!! < 2.85)
        assertTrue(updatedIns in EvRangeEstimator.RECENT_EFFICIENCY_MIN_MI_PER_KWH..EvRangeEstimator.RECENT_EFFICIENCY_MAX_MI_PER_KWH)

        // Verify strict 0.5..8.0 clamping under extreme low and extreme regen spikes.
        val lowSamples = listOf(
            EvRangeEstimator.EvEfficiencySample(0.0, 80.0f, t0, (250.0 * EvRangeEstimator.METERS_PER_MILE).toFloat()),
            EvRangeEstimator.EvEfficiencySample(1.2, 74.0f, t0 + 60_000L, (238.0 * EvRangeEstimator.METERS_PER_MILE).toFloat())
        )
        val clampedLow = EvRangeEstimator.computeRecentWindowMiPerKwh(
            samples = lowSamples,
            usableBatteryKwh = usableKwh,
            effectiveBaselineMiPerKwh = baselineMiPerKwh,
            previousRecentWindowMiPerKwh = null
        )!!
        assertEquals(EvRangeEstimator.RECENT_EFFICIENCY_MIN_MI_PER_KWH, clampedLow, 1e-6)

        val highSamples = listOf(
            EvRangeEstimator.EvEfficiencySample(0.0, 80.0f, t0, (250.0 * EvRangeEstimator.METERS_PER_MILE).toFloat()),
            EvRangeEstimator.EvEfficiencySample(1.2, 80.0f, t0 + 60_000L, (249.70 * EvRangeEstimator.METERS_PER_MILE).toFloat())
        )
        val clampedHigh = EvRangeEstimator.computeRecentWindowMiPerKwh(
            samples = highSamples,
            usableBatteryKwh = usableKwh,
            effectiveBaselineMiPerKwh = baselineMiPerKwh,
            previousRecentWindowMiPerKwh = null
        )!!
        assertEquals(EvRangeEstimator.RECENT_EFFICIENCY_MAX_MI_PER_KWH, clampedHigh, 1e-6)
    }

    @Test
    fun parkedPinSolidLockAndHomeBackedInExitBearing() {
        val engine = TunnelDeadReckoningEngine()
        val t0 = 1_700_002_000_000L
        val homePin = ParkedVehiclePin(
            vehicleId = "veh_home",
            lat = 42.3314,
            lon = -83.0458,
            entryBearingDeg = 31f,
            savedAtMs = t0 - 60_000L,
            isAtHomeGarage = true
        )

        // Nose-In default holds exact parked pin even if car hardware speed starts moving.
        val holdStart = engine.enterColdStartParkedPinPure(homePin, HomeGarageParkingOrientation.NOSE_IN_FORWARD, t0)!!
        assertEquals(TunnelDeadReckoningEngine.ColdStartParkedPinBranch.PIN_HOLD, holdStart.branch)
        engine.onCarHardwareSpeed(4.5, nowMs = t0 + 500L)
        val holdTick = engine.tickColdStartParkedPinPure(nowMs = t0 + 2_000L)
        assertEquals(homePin.lat, holdTick.lat, 1e-7)
        assertEquals(homePin.lon, holdTick.lng, 1e-7)
        assertEquals(0.0, holdTick.state.imputedDistanceMeters, 1e-6)

        // Backed-In (Nose-Out) reverses 31 deg -> 211 deg, advances via CAR_SPEED, and caps at 150 m / 30 s.
        val backedStart = engine.enterColdStartParkedPinPure(homePin, HomeGarageParkingOrientation.BACKED_IN_NOSE_OUT, t0)!!
        assertEquals(TunnelDeadReckoningEngine.ColdStartParkedPinBranch.HOME_BACKED_IN_DR, backedStart.branch)
        assertEquals(211.0, backedStart.bearingDeg, 1e-4)

        var lastStep = backedStart
        for (sec in 1..35) {
            val now = t0 + sec * 1_000L
            engine.onCarHardwareSpeed(10.0, nowMs = now)
            lastStep = engine.tickColdStartParkedPinPure(nowMs = now)
        }
        assertTrue(lastStep.state.isCapped)
        assertEquals(TunnelDeadReckoningEngine.HOME_BACKED_IN_MAX_DISTANCE_METERS, lastStep.state.imputedDistanceMeters, 0.5)
        assertTrue(lastStep.state.elapsedMs <= TunnelDeadReckoningEngine.HOME_BACKED_IN_MAX_DURATION_MS)
        assertEquals(211.0, lastStep.bearingDeg, 1.0)

        // Solid-Lock Anti-Ping-Pong Exit Gate rejects noisy fixes until 3 accurate agreeing fixes pass
        // (tested inside the <= 60 m / <= 8 mph garage zone so unconditional departure release does not short-circuit).
        engine.onCarHardwareSpeed(0.0, nowMs = t0 + 35_500L)
        engine.enterColdStartParkedPinPure(homePin, HomeGarageParkingOrientation.NOSE_IN_FORWARD, t0 + 35_500L)
        val noisy = engine.evaluateColdStartSolidLockPure(
            lat = 42.3315,
            lng = -83.0457,
            accuracyMeters = 45f,
            speedMps = 2.0,
            bearingDeg = 211.0,
            nowMs = t0 + 36_000L
        )
        assertTrue(noisy.suppressedFix)
        assertTrue(noisy.isColdStartActive)
        assertFalse(noisy.solidLockPassed)

        val fix1 = engine.evaluateColdStartSolidLockPure(
            lat = 42.33152, lng = -83.04572, accuracyMeters = 8f, speedMps = 2.0, bearingDeg = 211.0, nowMs = t0 + 37_000L
        )
        assertTrue(fix1.suppressedFix)
        assertFalse(fix1.solidLockPassed)

        val fix2 = engine.evaluateColdStartSolidLockPure(
            lat = 42.33154, lng = -83.04574, accuracyMeters = 8f, speedMps = 2.0, bearingDeg = 212.0, nowMs = t0 + 38_000L
        )
        assertTrue(fix2.suppressedFix)
        assertFalse(fix2.solidLockPassed)

        val fix3 = engine.evaluateColdStartSolidLockPure(
            lat = 42.33156, lng = -83.04576, accuracyMeters = 8f, speedMps = 2.0, bearingDeg = 210.0, nowMs = t0 + 39_000L
        )
        assertFalse(fix3.suppressedFix)
        assertFalse(fix3.isColdStartActive)
        assertTrue(fix3.solidLockPassed)
    }

    @Test
    fun offlineReturnRouteDedupMatchingAndTieBreaker() {
        val origin = LatLngPoint(42.3314, -83.0458)
        val lastTripOrigin = LatLngPoint(42.4000, -83.1000)
        val favorites = listOf(
            FavoriteDestination(
                id = "home",
                slotType = FavoriteSlotType.HOME,
                label = "Home",
                destination = RouteDestination("home_pin", "Home", "", 42.4500, -83.1500),
                entranceLat = 42.4510,
                entranceLon = -83.1510
            ),
            FavoriteDestination(
                id = "work",
                slotType = FavoriteSlotType.WORK,
                label = "Work",
                destination = RouteDestination("work_pin", "Work", "", 42.5000, -83.2000)
            ),
            // Duplicate within <= 250 m of Home Entrance Pin -> must be deduped out
            FavoriteDestination(
                id = "near_home_dup",
                slotType = FavoriteSlotType.CUSTOM,
                label = "Home Bakery",
                destination = RouteDestination("near_home", "Home Bakery", "", 42.4514, -83.1514)
            ),
            // Close (< 400 m from origin) -> must be skipped
            FavoriteDestination(
                id = "too_close",
                slotType = FavoriteSlotType.CUSTOM,
                label = "Corner Cafe",
                destination = RouteDestination("too_close", "Corner Cafe", "", 42.3322, -83.0462)
            ),
            FavoriteDestination(
                id = "fav_1",
                slotType = FavoriteSlotType.CUSTOM,
                label = "Gym",
                destination = RouteDestination("fav_1", "Gym", "", 42.5500, -83.2500)
            ),
            FavoriteDestination(
                id = "fav_2",
                slotType = FavoriteSlotType.CUSTOM,
                label = "Airport",
                destination = RouteDestination("fav_2", "Airport", "", 42.2162, -83.3554)
            ),
            FavoriteDestination(
                id = "fav_3_over_cap",
                slotType = FavoriteSlotType.CUSTOM,
                label = "Mall",
                destination = RouteDestination("fav_3", "Mall", "", 42.6000, -83.3000)
            )
        )

        val targets = OfflineReturnRouteCache.buildReturnTargets(origin, lastTripOrigin, favorites)
        assertEquals(5, targets.size)
        assertEquals(listOf("Last Trip Start", "Home", "Work", "Gym", "Airport"), targets.map { it.destName })
        assertEquals(42.4510, targets[1].destLat, 1e-6) // Honored Home Entrance Pin

        val cache = OfflineReturnRouteCache(storageFile = null)
        val now = 1_700_010_000_000L
        val homeTarget = targets[1]
        val samplePts = listOf(origin, LatLngPoint(42.4510, -83.1510))
        val sampleSteps = listOf(
            OpenRouteStep("Head north", "Woodward Ave", origin.lat, origin.lng, 12_000, 900, ManeuverDirection.STRAIGHT)
        )
        val basePlan = OpenRoutePlan(
            destination = homeTarget.toRouteDestination(),
            points = samplePts,
            steps = sampleSteps,
            totalDistanceMeters = 12_000,
            totalDurationSeconds = 900
        )

        // Fresh 6 h pre-fetch gate vs 14 d playback TTL
        cache.putFromPlan(origin, homeTarget, basePlan, cachedAtMs = now)
        assertTrue(cache.hasFreshCachedRoute(origin, homeTarget.toLatLngPoint(), nowMs = now + 5L * 3_600_000L))
        assertFalse(cache.hasFreshCachedRoute(origin, homeTarget.toLatLngPoint(), nowMs = now + 6L * 3_600_000L))
        assertNotNull(cache.findMatchingCachedRoute(listOf(origin), homeTarget.toLatLngPoint(), nowMs = now + 13L * 86_400_000L))
        assertNull(cache.findMatchingCachedRoute(listOf(origin), homeTarget.toLatLngPoint(), nowMs = now + 14L * 86_400_000L + 1L))

        // Closer origin wins even if older; equal origin distance picks newest cachedAtMs
        cache.clear()
        val anchorOrigin = LatLngPoint(42.3314, -83.0458)
        val closerOrigin = LatLngPoint(42.3321, -83.0458) // ~78 m north
        val fartherOrigin = LatLngPoint(42.3335, -83.0458) // ~233 m north (inside 350 m playback radius)
        cache.putFromPlan(closerOrigin, homeTarget, basePlan, cachedAtMs = now - 10_000L)
        cache.putFromPlan(fartherOrigin, homeTarget, basePlan, cachedAtMs = now)
        val bestClosest = cache.findMatchingCachedRoute(listOf(anchorOrigin), homeTarget.toLatLngPoint(), nowMs = now)!!
        assertEquals(closerOrigin.lat, bestClosest.originLat, 1e-6)

        cache.clear()
        val entryOld = OfflineReturnRouteCache.CachedReturnRouteEntry(
            originLat = closerOrigin.lat,
            originLon = closerOrigin.lng,
            destId = homeTarget.destId,
            destName = "OldRoute",
            destLat = homeTarget.destLat,
            destLon = homeTarget.destLon,
            cachedAtMs = now - 5_000L,
            totalDistanceMeters = 12_000,
            totalDurationSeconds = 900,
            points = samplePts,
            steps = sampleSteps
        )
        val entryNewSameOrigin = entryOld.copy(destName = "NewRoute", cachedAtMs = now)
        cache.put(entryOld)
        cache.put(entryNewSameOrigin)
        val newestAtOrigin = cache.findMatchingCachedRoute(listOf(anchorOrigin), homeTarget.toLatLngPoint(), nowMs = now)!!
        assertEquals("NewRoute", newestAtOrigin.destName)
    }

    @Test
    fun offlineCachedRouteClearAndCallbackTeardown() {
        RadarAppState.resetSessionLifecycleForTest()
        NavigatorHolder.cleanup()

        val dest = RouteDestination("dest_home", "Home", "123 Main St", 42.4510, -83.1510)
        val pts = listOf(LatLngPoint(42.3314, -83.0458), LatLngPoint(42.4510, -83.1510))
        val steps = listOf(
            OpenRouteStep("Head north", "Woodward Ave", pts[0].lat, pts[0].lng, 12_000, 900, ManeuverDirection.STRAIGHT),
            OpenRouteStep("Arrive at Home", "", pts[1].lat, pts[1].lng, 0, 0, ManeuverDirection.ARRIVE)
        )
        val cachedPlan = OpenRoutePlan(
            destination = dest,
            points = pts,
            steps = steps,
            totalDistanceMeters = 12_000,
            totalDurationSeconds = 900,
            routingProvider = OfflineReturnRouteCache.CACHED_OFFLINE_PROVIDER_LABEL
        )
        val livePlanBlankProvider = cachedPlan.copy(routingProvider = "")

        // Cached offline route surfaces notice and clears on live replacement even when provider is blank.
        NavigatorHolder.applyPlanForTest(cachedPlan, isCachedOfflinePlan = true)
        assertTrue(NavigatorHolder.isUsingCachedOfflineRoute.value)
        assertEquals(OfflineReturnRouteCache.CACHED_OFFLINE_PROVIDER_LABEL, RadarAppState.trafficSavingsNotice.value)

        NavigatorHolder.applyPlanForTest(livePlanBlankProvider, isCachedOfflinePlan = false)
        assertFalse(NavigatorHolder.isUsingCachedOfflineRoute.value)
        assertNull(RadarAppState.trafficSavingsNotice.value)

        // Trip arrival & exit must clear CACHED • OFFLINE cleanly.
        NavigatorHolder.applyPlanForTest(cachedPlan, isCachedOfflinePlan = true)
        assertEquals(OfflineReturnRouteCache.CACHED_OFFLINE_PROVIDER_LABEL, RadarAppState.trafficSavingsNotice.value)
        RadarAppState.markTripCompleted()
        assertNull(RadarAppState.trafficSavingsNotice.value)

        // Stop guidance & cleanup clear cached state and pending prefetch / callback state cleanly.
        NavigatorHolder.applyPlanForTest(cachedPlan, isCachedOfflinePlan = true)
        NavigatorHolder.stopGuidance()
        assertFalse(NavigatorHolder.isUsingCachedOfflineRoute.value)
        assertNull(RadarAppState.trafficSavingsNotice.value)

        val target = OfflineReturnRouteCache.ReturnRouteTarget("t1", "Home", "", 42.4510, -83.1510, 1)
        NavigatorHolder.enqueuePendingPrefetchForTest(pts[0], target)
        assertTrue(NavigatorHolder.hasPendingReturnRoutePrefetch())
        NavigatorHolder.clearPendingPrefetchForTest()
        assertFalse(NavigatorHolder.hasPendingReturnRoutePrefetch())
        assertFalse(NavigatorHolder.isNetworkCallbackRegistered())

        NavigatorHolder.applyPlanForTest(cachedPlan, isCachedOfflinePlan = true)
        NavigatorHolder.enqueuePendingPrefetchForTest(pts[0], target)
        NavigatorHolder.cleanup()
        assertFalse(NavigatorHolder.hasPendingReturnRoutePrefetch())
        assertFalse(NavigatorHolder.isUsingCachedOfflineRoute.value)
        assertNull(RadarAppState.trafficSavingsNotice.value)
        assertFalse(NavigatorHolder.isNetworkCallbackRegistered())
    }
}
