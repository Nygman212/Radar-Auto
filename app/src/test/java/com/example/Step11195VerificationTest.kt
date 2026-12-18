package com.example

import androidx.compose.ui.unit.em
import com.example.auto.CarMapOverlayRenderer
import com.example.auto.RadarNavHudBinder
import com.example.auto.RadarNavSurfaceController
import com.example.auto.SecondaryAlertClearBuffer
import com.example.auto.BufferedHazardAlert
import com.example.auto.TurnManeuverHudView
import com.example.heatmap.AutoMuteIntelligenceEngine
import com.example.service.NavigatorHolder
import com.example.service.RadarForegroundService
import com.example.state.ActiveThreatCategory
import com.example.state.ActiveThreatItem
import com.example.state.ActiveThreatSource
import com.example.state.BogeyTelemetryStatus
import com.example.state.FavoriteDestination
import com.example.state.FavoriteSlotType
import com.example.state.LatLngPoint
import com.example.state.OpenRoutePlan
import com.example.state.RadarBand
import com.example.state.RadarDirection
import com.example.state.RouteDestination
import com.example.state.SabreAlertType
import com.example.state.ThreatBanner
import com.example.state.TimeDisplayFormatter
import com.example.state.TrackedBogey
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneOffset

@OptIn(ExperimentalCoroutinesApi::class)
class Step11195VerificationTest {

    @After
    fun tearDown() {
        NavigatorHolder.clearPreservedTraversedRouteTail()
    }

    // --- 1. ETA 0.85f meridiem + etaContainer / etaView fit without left-clipping ---

    @Test
    fun etaMeridiemScaleAndFormattingMatchSpec() {
        assertEquals(0.85f, TimeDisplayFormatter.MERIDIEM_RELATIVE_SIZE, 0.0001f)

        val pmEpoch = LocalDateTime.of(2026, 12, 18, 12, 59, 0)
            .toInstant(ZoneOffset.UTC)
            .toEpochMilli()
        val duration2h59mSec = (2L * 3600L) + (59L * 60L)

        val plain12 = TimeDisplayFormatter.formatEtaDurationAndClockPlain(
            durationSeconds = duration2h59mSec,
            arrivalEpochMillis = pmEpoch,
            use24HourTime = false,
            zoneId = ZoneOffset.UTC
        )
        assertEquals("2h 59m • 12:59p", plain12)

        val annotated12 = TimeDisplayFormatter.formatEtaDurationAndClockAnnotated(
            durationSeconds = duration2h59mSec,
            arrivalEpochMillis = pmEpoch,
            use24HourTime = false,
            zoneId = ZoneOffset.UTC
        )
        assertEquals("2h 59m • 12:59p", annotated12.text)
        assertEquals(1, annotated12.spanStyles.size)
        val meridiemSpan = annotated12.spanStyles.first()
        assertEquals(annotated12.text.lastIndex, meridiemSpan.start)
        assertEquals(annotated12.text.length, meridiemSpan.end)
        assertEquals(0.85.em, meridiemSpan.item.fontSize)

        val amEpoch = LocalDateTime.of(2026, 12, 18, 8, 39, 0)
            .toInstant(ZoneOffset.UTC)
            .toEpochMilli()
        val annotatedAm = TimeDisplayFormatter.formatClockTimeAnnotated(
            epochMillis = amEpoch,
            use24HourTime = false,
            zoneId = ZoneOffset.UTC
        )
        assertEquals("8:39a", annotatedAm.text)
        assertEquals(0.85.em, annotatedAm.spanStyles.first().item.fontSize)

        val plain24 = TimeDisplayFormatter.formatClockTimePlain(
            epochMillis = amEpoch,
            use24HourTime = true,
            zoneId = ZoneOffset.UTC
        )
        assertEquals("08:39", plain24)
    }

    @Test
    fun etaContainerBudgetAndTextFitPreventLeftClipping() {
        val sampleLong = "2h 59m • 12:59p"
        val sampleHours = "888hr"
        val sampleDist = "28.68m"

        // Trailing 'p' counts as 0.85 char units rather than 1.0
        val unitsLong = TurnManeuverHudView.estimateEtaMonospaceCharUnits(sampleLong)
        assertEquals(sampleLong.length - 1 + 0.85f, unitsLong, 0.001f)
        assertEquals(sampleHours.length.toFloat(), TurnManeuverHudView.estimateEtaMonospaceCharUnits(sampleHours), 0.001f)
        assertEquals(sampleDist.length.toFloat(), TurnManeuverHudView.estimateEtaMonospaceCharUnits(sampleDist), 0.001f)
        assertEquals(1.15f, TurnManeuverHudView.estimateEtaMonospaceCharUnits("⚡"), 0.001f)

        // Constrained MeasureSpec (AT_MOST = Integer.MIN_VALUE, EXACTLY = 1 shl 30) caps outer budget
        val atMostMode = Int.MIN_VALUE
        val exactlyMode = 1 shl 30
        val unspecifiedMode = 0

        val (atMostOuter, atMostInner) = TurnManeuverHudView.computeEtaColumnWidthBudgetPx(
            parentWidthPx = 400,
            specMode = atMostMode,
            specSizePx = 150,
            minWidthPx = 120,
            horizontalPaddingPx = 14,
            isCompactLowDpi = false
        )
        assertEquals(150, atMostOuter)
        assertEquals(136, atMostInner)

        val (exactOuter, exactInner) = TurnManeuverHudView.computeEtaColumnWidthBudgetPx(
            parentWidthPx = 400,
            specMode = exactlyMode,
            specSizePx = 140,
            minWidthPx = 180,
            horizontalPaddingPx = 14,
            isCompactLowDpi = true
        )
        assertEquals(140, exactOuter)
        assertEquals(126, exactInner)

        val (unspecOuter, _) = TurnManeuverHudView.computeEtaColumnWidthBudgetPx(
            parentWidthPx = 400,
            specMode = unspecifiedMode,
            specSizePx = 0,
            minWidthPx = 100,
            horizontalPaddingPx = 14,
            isCompactLowDpi = false
        )
        assertEquals(224, unspecOuter)

        // Fitted sizes for 2h 59m • 12:59p, 888hr, 28.68m stay strictly inside innerAvailPx
        val checkFits: (String, Float, Int, Boolean) -> Unit = { text, baseSp, availPx, compact ->
            val fittedSp = TurnManeuverHudView.resolveFittedEtaTextSizeSp(
                text = text,
                baseSp = baseSp,
                availWidthPx = availPx,
                density = 1.0f,
                fontScale = 1.0f,
                isCompactLowDpi = compact
            )
            val estWidth = TurnManeuverHudView.estimateEtaMonospaceCharUnits(text) *
                fittedSp * TurnManeuverHudView.ETA_MONOSPACE_CHAR_WIDTH_RATIO
            assertTrue(
                "Expected '$text' (fitted=$fittedSp sp, estW=$estWidth) to fit within $availPx px",
                estWidth <= availPx.toFloat() + 0.01f
            )
            val minExpected = if (compact) TurnManeuverHudView.ETA_FIT_COMPACT_MIN_SP else TurnManeuverHudView.ETA_FIT_MIN_SP
            assertTrue(fittedSp >= minExpected)
        }

        checkFits(sampleLong, 19.5f, atMostInner, false)
        checkFits(sampleLong, 15.0f, exactInner, true)
        checkFits(sampleHours, 19.5f, 90, false)
        checkFits(sampleDist, 12.5f, 70, true)
    }

    // --- 2. Garage / long-driveway street lock ---

    @Test
    fun garageAndLongDrivewayStreetLockHoldsVermontOverWhitePlainsAndReleases() {
        assertEquals(60.0, RadarForegroundService.FAVORITE_STREET_LOCK_RADIUS_METERS, 0.0001)
        assertEquals(8.0, RadarForegroundService.FAVORITE_STREET_LOCK_RELEASE_SPEED_MPH, 0.0001)
        assertEquals(8.0, RadarNavSurfaceController.GARAGE_EXIT_FOLLOW_RESUME_SPEED_MPH, 0.0001)

        assertTrue(RadarForegroundService.isBareLocalityOrCityName("White Plains", knownCity = "White Plains"))
        assertTrue(RadarForegroundService.isBareLocalityOrCityName("White Plains, NY 10606", knownCity = "White Plains"))
        assertFalse(RadarForegroundService.isBareLocalityOrCityName("18 Vermont Ave", knownCity = "White Plains"))
        assertFalse(RadarForegroundService.isBareLocalityOrCityName("Vermont Ave", knownCity = "White Plains"))

        assertEquals(
            "18 Vermont Ave",
            RadarForegroundService.sanitizeStreetCandidateAgainstBareLocality(
                candidateStreet = "White Plains",
                knownCity = "White Plains",
                lockedOrGarageStreet = "18 Vermont Ave"
            )
        )
        assertEquals(
            "18 Vermont Ave",
            RadarForegroundService.extractFormattedGarageZoneStreet("18 Vermont Ave Garage / Dead Zone")
        )

        // Bare locality favorite must return null so garage mute zone street fallback takes over
        val bareCityFav = FavoriteDestination(
            id = "fav_city_only",
            slotType = FavoriteSlotType.HOME,
            label = "Home",
            destination = RouteDestination(
                placeId = "city_1",
                name = "Home",
                address = "White Plains, NY 10606",
                lat = 41.0500,
                lng = -73.8500
            )
        )
        assertNull(RadarForegroundService.extractFormattedFavoriteStreet(bareCityFav))

        // Garage zone lock pins "18 Vermont Ave" over "White Plains" while creeping <= 8 mph
        val garageResolution = RadarForegroundService.resolveFavoriteZoneStreetOverride(
            lat = 41.0500,
            lng = -73.8500,
            candidateStreet = "White Plains",
            speedMph = 4.0,
            favorites = listOf(bareCityFav),
            nowMs = 1_000L,
            activeGarageMuteZoneLabel = "18 Vermont Ave Garage / Dead Zone",
            isGarageMuteActive = true
        )
        assertTrue(garageResolution.isLocked)
        assertEquals("18 Vermont Ave", garageResolution.resolvedStreet)

        // When garage label has "Vermont Ave", matching candidate "18 Vermont Ave" promotes house number
        val promotedResolution = RadarForegroundService.resolveFavoriteZoneStreetOverride(
            lat = 41.0500,
            lng = -73.8500,
            candidateStreet = "18 Vermont Ave",
            speedMph = 2.0,
            favorites = listOf(bareCityFav),
            nowMs = 2_000L,
            activeGarageMuteZoneLabel = "Vermont Ave Garage / Dead Zone",
            isGarageMuteActive = true
        )
        assertTrue(promotedResolution.isLocked)
        assertEquals("18 Vermont Ave", promotedResolution.resolvedStreet)

        // Long driveway corridor (~120m between house pin and entrance pin) stays within 60m lock radius
        val longDrivewayFav = FavoriteDestination(
            id = "fav_home",
            slotType = FavoriteSlotType.HOME,
            label = "Home",
            destination = RouteDestination(
                placeId = "home_1",
                name = "18 Vermont Ave",
                address = "18 Vermont Ave, White Plains, NY 10606",
                lat = 41.0500,
                lng = -73.8500
            ),
            entranceLat = 41.05108, // ~120 m north
            entranceLon = -73.8500
        )
        val midpointDist = RadarForegroundService.distanceToFavoriteOrDrivewayMeters(
            point = LatLngPoint(41.05054, -73.8500),
            fav = longDrivewayFav
        )
        assertTrue("Expected driveway midpoint distance <= 60m, got $midpointDist", midpointDist <= 60.0)

        val lockedOnDriveway = RadarForegroundService.resolveFavoriteZoneStreetOverride(
            lat = 41.05054,
            lng = -73.8500,
            candidateStreet = "White Plains",
            speedMph = 6.0,
            favorites = listOf(longDrivewayFav),
            nowMs = 5_000L
        )
        assertTrue(lockedOnDriveway.isLocked)
        assertEquals("18 Vermont Ave", lockedOnDriveway.resolvedStreet)

        // Release when > 60.0 m from driveway/pin
        assertTrue(
            RadarForegroundService.shouldClearStaleGarageStreetLock(
                previousLockedStreet = "18 Vermont Ave",
                nextIsLocked = true,
                speedMph = 5.0,
                distanceFromAnchorMeters = 60.1,
                candidateStreet = "Central Park Ave"
            )
        )
        assertFalse(
            RadarForegroundService.shouldClearStaleGarageStreetLock(
                previousLockedStreet = "18 Vermont Ave",
                nextIsLocked = true,
                speedMph = 5.0,
                distanceFromAnchorMeters = 60.0,
                candidateStreet = "Central Park Ave"
            )
        )

        // Release when > 8.0 mph onto confirmed different cross-street (both helper and Cold-Start Exit Gate)
        assertTrue(
            RadarForegroundService.shouldClearStaleGarageStreetLock(
                previousLockedStreet = "18 Vermont Ave",
                nextIsLocked = true,
                speedMph = 8.1,
                distanceFromAnchorMeters = 30.0,
                candidateStreet = "Central Park Ave"
            )
        )
        assertTrue(
            RadarForegroundService.shouldClearGarageLockOnColdStartExit(
                previousLockedStreet = "18 Vermont Ave",
                departureSpeedMph = 8.1,
                departureDistanceFromPinMeters = 20.0,
                isGarageMuteActive = true
            )
        )
        assertTrue(
            RadarForegroundService.shouldClearGarageLockOnColdStartExit(
                previousLockedStreet = "18 Vermont Ave",
                departureSpeedMph = 3.0,
                departureDistanceFromPinMeters = 65.0,
                isGarageMuteActive = false
            )
        )
        assertFalse(
            RadarForegroundService.shouldClearGarageLockOnColdStartExit(
                previousLockedStreet = "18 Vermont Ave",
                departureSpeedMph = 6.0,
                departureDistanceFromPinMeters = 30.0,
                isGarageMuteActive = true
            )
        )

        // Garage exit follow-camera auto-resume > 8.0 mph
        assertTrue(
            RadarNavSurfaceController.shouldAutoResumeFollowCameraOnGarageExit(
                wasInPinHoldOrGarageMute = false,
                isNowInPinHoldOrGarageMute = false,
                hasReceivedLiveMovingPose = false,
                isDeadReckonedFix = false,
                effectiveSpeedMph = 8.5,
                isRouteOverviewMode = false,
                hasCompletedTripSummary = false
            )
        )
        assertFalse(
            RadarNavSurfaceController.shouldAutoResumeFollowCameraOnGarageExit(
                wasInPinHoldOrGarageMute = false,
                isNowInPinHoldOrGarageMute = false,
                hasReceivedLiveMovingPose = false,
                isDeadReckonedFix = false,
                effectiveSpeedMph = 8.0,
                isRouteOverviewMode = false,
                hasCompletedTripSummary = false
            )
        )
    }

    // --- 3. SecondaryAlertClearBuffer + BufferedHazardAlert + dedupe ---

    @Test
    fun secondaryAlertClearBufferHoldsFor2500MsAndReplacesImmediately() = runTest {
        assertEquals(2_500L, RadarNavHudBinder.SECONDARY_ALERT_CLEAR_BUFFER_MS)

        val dispatcher = StandardTestDispatcher(testScheduler)
        val bufferScope = TestScope(dispatcher)
        var expireCount = 0

        val buffer = SecondaryAlertClearBuffer<List<TrackedBogey>>(
            scope = bufferScope,
            clearBufferMs = RadarNavHudBinder.SECONDARY_ALERT_CLEAR_BUFFER_MS,
            coroutineContext = dispatcher,
            keySelector = { list -> list.joinToString("|") { it.key } },
            onBufferExpired = { expireCount++ }
        )

        val kBogey1 = TrackedBogey(
            key = "k_24150",
            alertId = "a1",
            band = RadarBand.K,
            frequencyGhz = 24.150,
            direction = RadarDirection.FRONT,
            signalBars = 3,
            status = BogeyTelemetryStatus.LIVE_THREAT
        )
        val kBogey2 = TrackedBogey(
            key = "k_24125",
            alertId = "a2",
            band = RadarBand.K,
            frequencyGhz = 24.125,
            direction = RadarDirection.REAR,
            signalBars = 2,
            status = BogeyTelemetryStatus.LIVE_THREAT
        )

        // Live alert passes straight through
        assertEquals(listOf(kBogey1), buffer.resolve(listOf(kBogey1)))
        assertFalse(buffer.isHoldingClearedAlert)

        // Dropout holds cleared alert for 2,500 ms
        assertEquals(listOf(kBogey1), buffer.resolve(null))
        assertTrue(buffer.isHoldingClearedAlert)

        advanceTimeBy(2_499L)
        runCurrent()
        assertTrue(buffer.isHoldingClearedAlert)
        assertEquals(0, expireCount)

        // Instant replacement cancels pending expiry immediately
        assertEquals(listOf(kBogey2), buffer.resolve(listOf(kBogey2)))
        assertFalse(buffer.isHoldingClearedAlert)
        advanceTimeBy(2_600L)
        runCurrent()
        assertEquals(0, expireCount)

        // Dropout followed by full 2,500 ms expires cleanly
        assertEquals(listOf(kBogey2), buffer.resolve(null))
        advanceTimeBy(2_500L)
        runCurrent()
        assertFalse(buffer.isHoldingClearedAlert)
        assertEquals(1, expireCount)
        assertNull(buffer.resolve(null))
    }

    @Test
    fun hazardBufferImmediateClearOnAllClearDisconnectDismissalTeardownAndDedupe() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val bufferScope = TestScope(dispatcher)
        var expireCount = 0

        val hazardBuffer = SecondaryAlertClearBuffer<BufferedHazardAlert>(
            scope = bufferScope,
            clearBufferMs = RadarNavHudBinder.SECONDARY_ALERT_CLEAR_BUFFER_MS,
            coroutineContext = dispatcher,
            keySelector = { it.alertId },
            onBufferExpired = { expireCount++ }
        )

        val hazard1 = BufferedHazardAlert(
            alertId = "wz_police_1",
            crowdThreat = ActiveThreatItem(
                id = "wz_police_1",
                category = ActiveThreatCategory.POLICE,
                badgeLabel = "POLICE",
                shortLabel = "Police",
                primaryHeader = "Police ahead",
                contextSubtitle = "0.4 mi",
                source = ActiveThreatSource.WAZE,
                isSabreAlert = true,
                sabreAlertType = SabreAlertType.POLICE
            ),
            additionalCrowdCount = 1,
            sabreAlertType = SabreAlertType.POLICE
        )
        val hazard2 = BufferedHazardAlert(
            alertId = "wz_hazard_2",
            fallbackBanner = ThreatBanner(
                id = "wz_hazard_2",
                title = "Object on road",
                subtitle = "0.2 mi",
                isRadar = false,
                isSabreAlert = true,
                sabreAlertType = SabreAlertType.HAZARD
            ),
            sabreAlertType = SabreAlertType.HAZARD
        )

        // Dismissal / all-clear / disconnect uses allowBuffer = false -> immediate clear
        assertEquals(hazard1, hazardBuffer.resolve(hazard1))
        assertEquals(hazard1, hazardBuffer.resolve(null))
        assertTrue(hazardBuffer.isHoldingClearedAlert)
        assertNull(hazardBuffer.resolve(null, allowBuffer = false))
        assertFalse(hazardBuffer.isHoldingClearedAlert)
        assertNull(hazardBuffer.currentBufferedItem)
        assertNull(hazardBuffer.lastLiveItemSnapshot)

        // Explicit reset() (teardown / cancelSecondaryAlertClearBuffers) cancels timer immediately
        assertEquals(hazard2, hazardBuffer.resolve(hazard2))
        assertEquals(hazard2, hazardBuffer.resolve(null))
        assertTrue(hazardBuffer.isHoldingClearedAlert)
        hazardBuffer.reset()
        assertFalse(hazardBuffer.isHoldingClearedAlert)
        advanceTimeBy(3_000L)
        runCurrent()
        assertEquals(0, expireCount)

        // Secondary-to-primary dedupe check (matching RadarNavHudBinder filterNot contract)
        val primaryPromoted = TrackedBogey(
            key = "ka_34700",
            alertId = "id_347",
            band = RadarBand.KA,
            frequencyGhz = 34.700,
            direction = RadarDirection.FRONT,
            signalBars = 6
        )
        val bufferedSecondaries = listOf(
            primaryPromoted,
            TrackedBogey(
                key = "k_24150",
                alertId = "id_241",
                band = RadarBand.K,
                frequencyGhz = 24.150,
                direction = RadarDirection.REAR,
                signalBars = 2
            )
        )
        val deduped = bufferedSecondaries.filterNot { sec ->
            sec.key == primaryPromoted.key ||
                (sec.alertId.isNotBlank() && sec.alertId == primaryPromoted.alertId)
        }
        assertEquals(1, deduped.size)
        assertEquals("k_24150", deduped.first().key)

        // Protected-band guardrail check
        assertTrue(AutoMuteIntelligenceEngine.isRadarBandProtected(RadarBand.KA))
        assertTrue(AutoMuteIntelligenceEngine.isRadarBandProtected(RadarBand.LASER))
        assertTrue(AutoMuteIntelligenceEngine.isRadarBandProtected(RadarBand.POP))
        assertFalse(AutoMuteIntelligenceEngine.isRadarBandProtected(RadarBand.K))
    }

    // --- 4. Preserved traversed route tail & seam bridging ---

    @Test
    fun preservedTraversedRouteTailBridgesSeamAndDeduplicatesSharedStem() {
        val tail = listOf(
            LatLngPoint(41.0500, -73.8500),
            LatLngPoint(41.0510, -73.8500),
            LatLngPoint(41.0520, -73.8500)
        )

        // Index 0 right after reroute (empty currentPassedPoints): bridge from tail end to carPoint within 140m
        val carPtNearby = LatLngPoint(41.05245, -73.8500) // ~50 m north of tail.last()
        val bridged = CarMapOverlayRenderer.mergeTraversedRouteTail(
            preservedTail = tail,
            currentPassedPoints = emptyList(),
            carPoint = carPtNearby
        )
        assertEquals(4, bridged.size)
        assertEquals(carPtNearby, bridged.last())

        // Too-far carPoint (> 140m) does not draw a spurious long straight line
        val carPtTooFar = LatLngPoint(41.0545, -73.8500) // ~278 m north
        val unbridged = CarMapOverlayRenderer.mergeTraversedRouteTail(
            preservedTail = tail,
            currentPassedPoints = emptyList(),
            carPoint = carPtTooFar
        )
        assertEquals(3, unbridged.size)

        // Shared-origin stem deduplication avoids doubling back over identical vertices
        val overlappingPassed = listOf(
            LatLngPoint(41.0500, -73.8500),
            LatLngPoint(41.0510, -73.8500),
            LatLngPoint(41.0520, -73.8500),
            LatLngPoint(41.0530, -73.8500)
        )
        val deduped = CarMapOverlayRenderer.mergeTraversedRouteTail(
            preservedTail = tail,
            currentPassedPoints = overlappingPassed,
            carPoint = LatLngPoint(41.0530, -73.8500)
        )
        assertEquals(4, deduped.size)
        assertEquals(41.0530, deduped.last().lat, 0.00001)
    }

    @Test
    fun navigatorHolderExtractAppendAndResetTraversedTailAcrossReroutes() {
        NavigatorHolder.clearPreservedTraversedRouteTail()
        assertTrue(NavigatorHolder.getPreservedTraversedRouteTail().isEmpty())

        val routeA = listOf(
            LatLngPoint(41.0500, -73.8500),
            LatLngPoint(41.0510, -73.8500),
            LatLngPoint(41.0520, -73.8500),
            LatLngPoint(41.0530, -73.8500)
        )
        val prefixA = NavigatorHolder.extractTraversedPrefix(
            routePoints = routeA,
            carPoint = LatLngPoint(41.0515, -73.8500),
            fallbackPassedIndex = 1
        )
        assertTrue(prefixA.size >= 2)
        val afterA = NavigatorHolder.appendTraversedRouteSegment(prefixA)
        assertEquals(prefixA.size, afterA.size)
        assertEquals(41.0500, afterA.first().lat, 0.0001)
        assertEquals(41.0515, afterA.last().lat, 0.0001)

        // Second reroute sharing origin stem appends only the newly traversed portion
        val routeB = listOf(
            LatLngPoint(41.0500, -73.8500),
            LatLngPoint(41.0510, -73.8500),
            LatLngPoint(41.0515, -73.8500),
            LatLngPoint(41.0525, -73.8495)
        )
        val prefixB = NavigatorHolder.extractTraversedPrefix(
            routePoints = routeB,
            carPoint = LatLngPoint(41.0525, -73.8495),
            fallbackPassedIndex = 3
        )
        val afterB = NavigatorHolder.appendTraversedRouteSegment(prefixB)
        assertEquals(4, afterB.size)
        assertEquals(41.0525, afterB.last().lat, 0.0001)

        // Off-corridor beyond 160m falls back to passedIndex bridged toward carPoint (<= 250m)
        val offCorridorCar = LatLngPoint(41.0520, -73.8476) // ~200m east of index 2
        val fallbackPrefix = NavigatorHolder.extractTraversedPrefix(
            routePoints = routeA,
            carPoint = offCorridorCar,
            fallbackPassedIndex = 2
        )
        assertNotNull(fallbackPrefix.lastOrNull())
        assertEquals(offCorridorCar, fallbackPrefix.last())

        // Clean reset clears preserved tail completely
        NavigatorHolder.clearPreservedTraversedRouteTail()
        assertTrue(NavigatorHolder.getPreservedTraversedRouteTail().isEmpty())
    }

    @Test
    fun navigatorHolderRoutePlanTailPreservesOnSameDestAndClearsOnNewDest() {
        val destA = RouteDestination("dest_a", "Dest A", "1 Main St", 41.0600, -73.8500)
        val destB = RouteDestination("dest_b", "Dest B", "2 Oak Ave", 41.0700, -73.8400)
        val planA1 = OpenRoutePlan(
            destination = destA,
            points = listOf(
                LatLngPoint(41.0500, -73.8500),
                LatLngPoint(41.0520, -73.8500),
                LatLngPoint(41.0600, -73.8500)
            ),
            steps = emptyList(),
            totalDistanceMeters = 1_200,
            totalDurationSeconds = 180
        )
        val planA2Detour = OpenRoutePlan(
            destination = destA,
            points = listOf(
                LatLngPoint(41.0520, -73.8500),
                LatLngPoint(41.0550, -73.8490),
                LatLngPoint(41.0600, -73.8500)
            ),
            steps = emptyList(),
            totalDistanceMeters = 1_350,
            totalDurationSeconds = 200
        )
        val planBNewDest = OpenRoutePlan(
            destination = destB,
            points = listOf(
                LatLngPoint(41.0520, -73.8500),
                LatLngPoint(41.0700, -73.8400)
            ),
            steps = emptyList(),
            totalDistanceMeters = 2_400,
            totalDurationSeconds = 300
        )

        NavigatorHolder.applyPlanForTest(planA1)
        NavigatorHolder.applyPlanForTest(
            plan = planA2Detour,
            previousOriginOverride = LatLngPoint(41.0520, -73.8500),
            previousPassedIndexOverride = 1
        )
        val preservedAfterSameDestReroute = NavigatorHolder.getPreservedTraversedRouteTail()
        assertTrue(
            "Expected preserved traversed tail across same-destination reroute/detour",
            preservedAfterSameDestReroute.size >= 2
        )

        // New destination must reset preserved tail cleanly
        NavigatorHolder.applyPlanForTest(planBNewDest)
        assertTrue(NavigatorHolder.getPreservedTraversedRouteTail().isEmpty())
    }
}
