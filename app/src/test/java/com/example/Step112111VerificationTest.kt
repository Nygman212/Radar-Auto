package com.example

import com.example.auto.AutoViewportMetrics
import com.example.auto.CameraFocalOffsetInterpolator
import com.example.auto.CameraFocalOffsetPx
import com.example.auto.RadarNavHudBinder
import com.example.auto.RadarNavSurfaceController
import com.example.phone.resolvePhoneMapVerticalOffsetYPx
import com.example.phone.shouldPreCullPhoneRoadControlUnderCar
import com.example.service.ExternalRoadControlNode
import com.example.service.GpsSignalLossMonitor
import com.example.service.GpsSignalLossMonitor.Companion.SolidLockSource
import com.example.service.OverpassRoadControlProvider
import com.example.service.RoadControlLearningEngine
import com.example.state.CarVerticalAnchorPreviewState
import com.example.state.GpsLossMuteState
import com.example.state.GpsLossZone
import com.example.state.LatLngPoint
import com.example.state.RadarAppState
import com.example.state.RoadControlSource
import com.example.state.RoadControlStatus
import com.example.state.RoadControlType
import com.example.state.UpcomingRoadControl
import com.example.state.ViewportBoundsPx
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/**
 * Pure-JVM JUnit 4 verification suite for Step 121.11.21.11 Final
 * (Build 121 Road-Test Hotfix Final Verification `[AUD-121-01..09]`).
 *
 * Strictly zero Robolectric and zero Android framework static-initializer dependencies
 * (`Overlay.<clinit>`, `android.graphics.Rect`, `Paint`, `Bitmap`).
 */
class Step112111VerificationTest {

    private fun destPoint(origin: LatLngPoint, bearingDeg: Double, distanceMeters: Double): LatLngPoint {
        val earthRadiusMeters = 6_371_000.0
        val angularDist = distanceMeters / earthRadiusMeters
        val brng = Math.toRadians(bearingDeg)
        val lat1 = Math.toRadians(origin.lat)
        val lon1 = Math.toRadians(origin.lng)
        val lat2 = asin(
            sin(lat1) * cos(angularDist) +
                cos(lat1) * sin(angularDist) * cos(brng)
        )
        val lon2 = lon1 + atan2(
            sin(brng) * sin(angularDist) * cos(lat1),
            cos(angularDist) - sin(lat1) * sin(lat2)
        )
        return LatLngPoint(Math.toDegrees(lat2), Math.toDegrees(lon2))
    }

    // =========================================================================
    // Vector 1 ([AUD-121-01]): Speed Hysteresis Deadbands (Standard & Compact Low-DPI)
    // =========================================================================

    @Test
    fun seamA_speedHysteresis_standardAndCompactLowDpiDeadbands_andNullStatelessFallback() {
        assertEquals(1.8, AutoViewportMetrics.STANDARD_STATIONARY_ENTER_MPH, 1e-6)
        assertEquals(3.8, AutoViewportMetrics.STANDARD_MOVING_EXIT_MPH, 1e-6)
        assertEquals(3.8, AutoViewportMetrics.COMPACT_LOW_DPI_STATIONARY_ENTER_MPH, 1e-6)
        assertEquals(5.8, AutoViewportMetrics.COMPACT_LOW_DPI_MOVING_EXIT_MPH, 1e-6)
        assertEquals(700L, AutoViewportMetrics.MOVING_GLIDE_DOWN_DURATION_MS)
        assertEquals(850L, AutoViewportMetrics.STATIONARY_FLOAT_UP_DURATION_MS)

        // Standard display hysteresis (isCompactLowDpi = false): [1.8, 3.8] mph deadband
        assertTrue(
            AutoViewportMetrics.resolveStationaryCameraStateWithHysteresis(
                speedMph = 1.8,
                previousIsStationary = false,
                isCompactLowDpi = false
            )
        )
        assertTrue(
            AutoViewportMetrics.resolveStationaryCameraStateWithHysteresis(
                speedMph = 2.7,
                previousIsStationary = true,
                isCompactLowDpi = false
            )
        )
        assertTrue(
            AutoViewportMetrics.resolveStationaryCameraStateWithHysteresis(
                speedMph = 3.79,
                previousIsStationary = true,
                isCompactLowDpi = false
            )
        )
        assertFalse(
            AutoViewportMetrics.resolveStationaryCameraStateWithHysteresis(
                speedMph = 3.8,
                previousIsStationary = true,
                isCompactLowDpi = false
            )
        )
        assertFalse(
            AutoViewportMetrics.resolveStationaryCameraStateWithHysteresis(
                speedMph = 2.2,
                previousIsStationary = false,
                isCompactLowDpi = false
            )
        )
        assertFalse(
            AutoViewportMetrics.resolveStationaryCameraStateWithHysteresis(
                speedMph = 1.81,
                previousIsStationary = false,
                isCompactLowDpi = false
            )
        )
        assertTrue(
            AutoViewportMetrics.resolveStationaryCameraStateWithHysteresis(
                speedMph = 1.8,
                previousIsStationary = false,
                isCompactLowDpi = false
            )
        )

        // Stateless fallback when previousIsStationary == null
        assertTrue(
            AutoViewportMetrics.resolveStationaryCameraStateWithHysteresis(
                speedMph = 0.0,
                previousIsStationary = null,
                isCompactLowDpi = false
            )
        )
        assertFalse(
            AutoViewportMetrics.resolveStationaryCameraStateWithHysteresis(
                speedMph = 35.0,
                previousIsStationary = null,
                isCompactLowDpi = false
            )
        )
        assertTrue(
            AutoViewportMetrics.resolveStationaryCameraStateWithHysteresis(
                speedMph = Double.NaN,
                previousIsStationary = false,
                isCompactLowDpi = false
            )
        )

        // Compact low-DPI hysteresis (isCompactLowDpi = true): [3.8, 5.8] mph deadband
        assertTrue(
            AutoViewportMetrics.resolveStationaryCameraStateWithHysteresis(
                speedMph = 3.8,
                previousIsStationary = false,
                isCompactLowDpi = true
            )
        )
        assertTrue(
            AutoViewportMetrics.resolveStationaryCameraStateWithHysteresis(
                speedMph = 4.9,
                previousIsStationary = true,
                isCompactLowDpi = true
            )
        )
        assertFalse(
            AutoViewportMetrics.resolveStationaryCameraStateWithHysteresis(
                speedMph = 5.8,
                previousIsStationary = true,
                isCompactLowDpi = true
            )
        )
        assertFalse(
            AutoViewportMetrics.resolveStationaryCameraStateWithHysteresis(
                speedMph = 4.2,
                previousIsStationary = false,
                isCompactLowDpi = true
            )
        )
        assertTrue(
            AutoViewportMetrics.resolveStationaryCameraStateWithHysteresis(
                speedMph = 3.8,
                previousIsStationary = false,
                isCompactLowDpi = true
            )
        )
    }

    // =========================================================================
    // Vector 2 ([AUD-121-02]): Cubic Ease-In-Out CameraFocalOffsetInterpolator
    // =========================================================================

    @Test
    fun seamA_cubicEaseInOutInterpolator_700msDown_850msFloatUp_midFlightRetarget_and0msNonFollowReset() {
        assertEquals(0f, AutoViewportMetrics.cubicEaseInOut(0f), 1e-6f)
        assertEquals(0.0625f, AutoViewportMetrics.cubicEaseInOut(0.25f), 1e-6f)
        assertEquals(0.5f, AutoViewportMetrics.cubicEaseInOut(0.5f), 1e-6f)
        assertEquals(0.9375f, AutoViewportMetrics.cubicEaseInOut(0.75f), 1e-6f)
        assertEquals(1f, AutoViewportMetrics.cubicEaseInOut(1f), 1e-6f)

        val stationaryOffset = CameraFocalOffsetPx(40, -104)
        val movingOffset = CameraFocalOffsetPx(0, 18)
        val interpolator = CameraFocalOffsetInterpolator()

        // Initialize at stationary (40, -104), then glide down to moving (0, 18) over 700 ms
        assertEquals(stationaryOffset, interpolator.resetImmediate(stationaryOffset))
        assertFalse(interpolator.isAnimating(0L))

        assertEquals(
            stationaryOffset,
            interpolator.updateTarget(target = movingOffset, nowUptimeMs = 0L)
        )
        assertTrue(interpolator.isAnimating(350L))
        assertEquals(CameraFocalOffsetPx(20, -43), interpolator.sample(350L))
        assertEquals(movingOffset, interpolator.sample(700L))
        assertFalse(interpolator.isAnimating(700L))

        // Float back up to stationary (40, -104) at t = 1,000 ms over 850 ms
        assertEquals(
            movingOffset,
            interpolator.updateTarget(target = stationaryOffset, nowUptimeMs = 1_000L)
        )
        assertTrue(interpolator.isAnimating(1_425L))
        assertEquals(CameraFocalOffsetPx(20, -43), interpolator.sample(1_425L))
        assertEquals(stationaryOffset, interpolator.sample(1_850L))
        assertFalse(interpolator.isAnimating(1_850L))

        // Mid-flight retarget continuity: start gliding down at t = 2,000 ms, reverse mid-flight at t = 2,350 ms
        interpolator.updateTarget(target = movingOffset, nowUptimeMs = 2_000L)
        val midFlightPos = interpolator.sample(2_350L)
        assertEquals(CameraFocalOffsetPx(20, -43), midFlightPos)
        val retargetStart = interpolator.updateTarget(target = stationaryOffset, nowUptimeMs = 2_350L)
        assertEquals(midFlightPos, retargetStart)
        assertEquals(midFlightPos, interpolator.sample(2_350L))
        assertTrue(interpolator.isAnimating(2_775L))
        assertEquals(stationaryOffset, interpolator.sample(3_200L))
        assertFalse(interpolator.isAnimating(3_200L))

        // Immediate 0 ms reset for pan / North-Up / overview
        assertEquals(CameraFocalOffsetPx(0, 0), interpolator.resetImmediate())
        assertEquals(CameraFocalOffsetPx(0, 0), interpolator.sample(3_200L))
        assertFalse(interpolator.isAnimating(3_200L))

        // Surface release clears initialized state so next first-frame update snaps immediately
        interpolator.clearForSurfaceRelease()
        assertEquals(stationaryOffset, interpolator.updateTarget(stationaryOffset, nowUptimeMs = 4_000L))
        assertFalse(interpolator.isAnimating(4_000L))
    }

    // =========================================================================
    // Vector 3 ([AUD-121-03]): Garage Car-Position Preview Envelope & Zero-Hop Focal Blend
    // =========================================================================

    @Test
    fun seamA_garagePreviewSlideEnvelope_750msSlide_1400msHold_900msFloat_andZeroHopFocalBlend() {
        val preview = CarVerticalAnchorPreviewState(
            profileId = "mach_e",
            targetAnchorPct = 76,
            startedAtUptimeMs = 10_000L
        )
        assertEquals(3_050L, preview.totalDurationMs)

        // Envelope: 750 ms slide (50 -> 76), 1,400 ms hold (76), 900 ms float-back (76 -> 50)
        assertNull(preview.evaluatePreviewAnchorPct(9_999L))
        assertEquals(50.0f, preview.evaluatePreviewAnchorPct(10_000L)!!, 1e-4f)
        assertEquals(63.0f, preview.evaluatePreviewAnchorPct(10_375L)!!, 1e-4f)
        assertEquals(76.0f, preview.evaluatePreviewAnchorPct(10_750L)!!, 1e-4f)
        assertEquals(76.0f, preview.evaluatePreviewAnchorPct(11_450L)!!, 1e-4f)
        assertEquals(76.0f, preview.evaluatePreviewAnchorPct(12_150L)!!, 1e-4f)
        assertEquals(63.0f, preview.evaluatePreviewAnchorPct(12_600L)!!, 1e-4f)
        assertNull(preview.evaluatePreviewAnchorPct(13_050L))

        // Zero-hop blend between stationary safe-box focal offset (50f) and moving 76% anchor
        val stableBounds = ViewportBoundsPx(left = 80, top = 0, right = 1280, bottom = 720)
        val stationaryAt0Mph = RadarNavSurfaceController.resolveAuthoritativeMapCenterOffsetPx(
            mapHeadingUp = true,
            isFollowLocked = true,
            canvasWidthPx = 1280,
            canvasHeightPx = 720,
            liveSpeedMph = 0.0,
            aaCarVerticalAnchorPct = 76,
            stableBoundsPx = stableBounds,
            measuredTopOccupiedPx = 110,
            measuredBottomOccupiedPx = 120,
            measuredRightOccupiedPx = 96,
            previewAnchorPct = null
        )
        val previewStartAt50 = RadarNavSurfaceController.resolveAuthoritativeMapCenterOffsetPx(
            mapHeadingUp = true,
            isFollowLocked = true,
            canvasWidthPx = 1280,
            canvasHeightPx = 720,
            liveSpeedMph = 0.0,
            aaCarVerticalAnchorPct = 76,
            stableBoundsPx = stableBounds,
            measuredTopOccupiedPx = 110,
            measuredBottomOccupiedPx = 120,
            measuredRightOccupiedPx = 96,
            previewAnchorPct = 50f
        )
        val movingAt76 = RadarNavSurfaceController.resolveAuthoritativeMapCenterOffsetPx(
            mapHeadingUp = true,
            isFollowLocked = true,
            canvasWidthPx = 1280,
            canvasHeightPx = 720,
            liveSpeedMph = 25.0,
            aaCarVerticalAnchorPct = 76,
            stableBoundsPx = stableBounds,
            measuredTopOccupiedPx = 110,
            measuredBottomOccupiedPx = 120,
            measuredRightOccupiedPx = 96,
            previewAnchorPct = null
        )
        val previewHoldAt76 = RadarNavSurfaceController.resolveAuthoritativeMapCenterOffsetPx(
            mapHeadingUp = true,
            isFollowLocked = true,
            canvasWidthPx = 1280,
            canvasHeightPx = 720,
            liveSpeedMph = 0.0,
            aaCarVerticalAnchorPct = 76,
            stableBoundsPx = stableBounds,
            measuredTopOccupiedPx = 110,
            measuredBottomOccupiedPx = 120,
            measuredRightOccupiedPx = 96,
            previewAnchorPct = 76f
        )
        assertEquals(stationaryAt0Mph, previewStartAt50)
        assertEquals(movingAt76, previewHoldAt76)

        // 1:1 parity with RadarNavHudBinder and Phone Map vertical offset resolver
        val binderPreviewHold = RadarNavHudBinder.resolveHudSafeZoneCameraFocalOffsetPx(
            mapHeadingUp = true,
            isMapPanned = false,
            isInPanMode = false,
            canvasWidthPx = 1280,
            canvasHeightPx = 720,
            liveSpeedMph = 0.0,
            aaCarVerticalAnchorPct = 76,
            stableBoundsPx = stableBounds,
            measuredTopOccupiedPx = 110,
            measuredBottomOccupiedPx = 120,
            measuredRightOccupiedPx = 96,
            previewAnchorPct = 76f
        )
        assertEquals(previewHoldAt76, binderPreviewHold)

        val phoneStationaryOffset = resolvePhoneMapVerticalOffsetYPx(
            mapHeadingUp = true,
            isFollowLocked = true,
            canvasHeightPx = 1000,
            aaCarVerticalAnchorPct = 76,
            safeTopInsetPx = 120,
            safeBottomInsetPx = 160,
            liveSpeedMph = 0.0,
            previewAnchorPct = null
        )
        val phonePreviewAt50 = resolvePhoneMapVerticalOffsetYPx(
            mapHeadingUp = true,
            isFollowLocked = true,
            canvasHeightPx = 1000,
            aaCarVerticalAnchorPct = 76,
            safeTopInsetPx = 120,
            safeBottomInsetPx = 160,
            liveSpeedMph = 0.0,
            previewAnchorPct = 50f
        )
        val phoneMovingAt76 = resolvePhoneMapVerticalOffsetYPx(
            mapHeadingUp = true,
            isFollowLocked = true,
            canvasHeightPx = 1000,
            aaCarVerticalAnchorPct = 76,
            safeTopInsetPx = 120,
            safeBottomInsetPx = 160,
            liveSpeedMph = 25.0,
            previewAnchorPct = null
        )
        val phonePreviewAt76 = resolvePhoneMapVerticalOffsetYPx(
            mapHeadingUp = true,
            isFollowLocked = true,
            canvasHeightPx = 1000,
            aaCarVerticalAnchorPct = 76,
            safeTopInsetPx = 120,
            safeBottomInsetPx = 160,
            liveSpeedMph = 0.0,
            previewAnchorPct = 76f
        )
        assertEquals(phoneStationaryOffset, phonePreviewAt50)
        assertEquals(phoneMovingAt76, phonePreviewAt76)

        // Immediate cancellation conditions (> 2.5 mph, !isFollowLocked, !mapHeadingUp, overview, debrief)
        assertEquals(2.5, CarVerticalAnchorPreviewState.PREVIEW_CANCEL_SPEED_MPH, 1e-6)
        assertFalse(
            CarVerticalAnchorPreviewState.shouldCancelImmediate(
                liveSpeedMph = 2.5,
                mapHeadingUp = true,
                isFollowLocked = true,
                isOverviewMode = false,
                hasCompletedTripSummary = false
            )
        )
        assertTrue(
            CarVerticalAnchorPreviewState.shouldCancelImmediate(
                liveSpeedMph = 2.6,
                mapHeadingUp = true,
                isFollowLocked = true,
                isOverviewMode = false
            )
        )
        assertTrue(
            CarVerticalAnchorPreviewState.shouldCancelImmediate(
                liveSpeedMph = 0.0,
                mapHeadingUp = false,
                isFollowLocked = true,
                isOverviewMode = false
            )
        )
        assertTrue(
            CarVerticalAnchorPreviewState.shouldCancelImmediate(
                liveSpeedMph = 0.0,
                mapHeadingUp = true,
                isFollowLocked = false,
                isOverviewMode = false
            )
        )
        assertTrue(
            CarVerticalAnchorPreviewState.shouldCancelImmediate(
                liveSpeedMph = 0.0,
                mapHeadingUp = true,
                isFollowLocked = true,
                isOverviewMode = true
            )
        )
        assertTrue(
            CarVerticalAnchorPreviewState.shouldCancelImmediate(
                liveSpeedMph = 0.0,
                mapHeadingUp = true,
                isFollowLocked = true,
                isOverviewMode = false,
                hasCompletedTripSummary = true
            )
        )

        // RadarAppState trigger & clear lifecycle
        try {
            RadarAppState.clearCarVerticalAnchorPreview()
            assertNull(RadarAppState.carVerticalAnchorPreview.value)
            RadarAppState.triggerCarVerticalAnchorPreview(
                profileId = "mach_e",
                targetAnchorPct = 76,
                startedAtUptimeMs = 10_000L
            )
            val published = RadarAppState.carVerticalAnchorPreview.value
            assertNotNull(published)
            assertEquals("mach_e", published?.profileId)
            assertEquals(76, published?.targetAnchorPct)
            assertEquals(10_000L, published?.startedAtUptimeMs)

            RadarAppState.clearCarVerticalAnchorPreview()
            assertNull(RadarAppState.carVerticalAnchorPreview.value)
        } finally {
            RadarAppState.clearCarVerticalAnchorPreview()
        }
    }

    // =========================================================================
    // Vector 4 ([AUD-121-04..05]): Outdoor Sky-Lock & Corroborated Departure Garage Release
    // vs South Kensico Concrete Deck Guard
    // =========================================================================

    @Test
    fun seamB_outdoorSkyLockAndCorroboratedDeparture_releasesWithin3To5s_blocksR8wRearm_andKeepsSouthKensicoMuted() {
        // "fused" provider eligibility vs hardware "gps"
        assertFalse(
            GpsSignalLossMonitor.isEligiblePhoneGnssProviderForSolidLock(
                provider = "fused",
                hasExplicitOutdoorPhoneSkyLock = false
            )
        )
        assertTrue(
            GpsSignalLossMonitor.isEligiblePhoneGnssProviderForSolidLock(
                provider = "fused",
                hasExplicitOutdoorPhoneSkyLock = true
            )
        )
        assertTrue(
            GpsSignalLossMonitor.isEligiblePhoneGnssProviderForSolidLock(
                provider = "gps",
                hasExplicitOutdoorPhoneSkyLock = false
            )
        )

        // Path A: Outdoor Fused Sky-Lock (usedInFix = 6 >= 4, phoneAcc = 11.0f <= 15.0f, !isPhoneFixStale)
        assertTrue(
            GpsSignalLossMonitor.isConfirmedOutdoorSkyOrDepartureLock(
                hasExplicitFreshGnssStatus = true,
                satellitesUsedInFix = 6,
                isIndoorSatelliteLoss = false,
                phoneAccuracyMeters = 11.0f,
                isPhoneFixStale = false
            )
        )

        // Path B: Corroborated Crisp Departure (phoneAcc = 8.0f <= 12.0f, bestAcc = 3.0f <= 6.0f + exit gate or speed >= 2.5 mph)
        assertTrue(
            GpsSignalLossMonitor.isConfirmedOutdoorSkyOrDepartureLock(
                hasExplicitFreshGnssStatus = false,
                satellitesUsedInFix = 0,
                isIndoorSatelliteLoss = false,
                phoneAccuracyMeters = 8.0f,
                isPhoneFixStale = false,
                bestLiveNonDrAccuracyMeters = 3.0f,
                isDeadReckoned = false,
                passedSolidLockExitGate = true,
                liveSpeedMph = 0.0
            )
        )
        assertTrue(
            GpsSignalLossMonitor.isConfirmedOutdoorSkyOrDepartureLock(
                hasExplicitFreshGnssStatus = false,
                satellitesUsedInFix = 0,
                isIndoorSatelliteLoss = false,
                phoneAccuracyMeters = 8.0f,
                isPhoneFixStale = false,
                bestLiveNonDrAccuracyMeters = 3.0f,
                isDeadReckoned = false,
                passedSolidLockExitGate = false,
                liveSpeedMph = 4.0
            )
        )

        // Stateful Saved Garage Mute release within 3 ticks / 2,200 ms & no R8w GPS:LOST re-arm
        val homeGarageZone = GpsLossZone(
            id = "zone_home_garage",
            label = "Home Garage",
            entryLat = 41.02520,
            entryLng = -73.76810,
            radiusMeters = 150.0,
            enabled = true
        )
        val savedZones = listOf(homeGarageZone)
        val monitor = GpsSignalLossMonitor()

        // Arm Saved Garage Mute inside home garage at t = 1,000 ms
        val (armedState, _) = monitor.onCoordinatesUpdate(
            lat = 41.02520,
            lng = -73.76810,
            accuracyMeters = 120.0f,
            roadName = "Oakwood Ave",
            savedZones = savedZones,
            nowMs = 1_000L,
            speedMph = 0.0,
            isDetectorGpsLost = true
        )
        assertTrue(armedState.isMutedForGpsLoss)
        assertEquals("zone_home_garage", armedState.matchedZoneId)

        // Vehicle pulls out onto street inside 150 m radius at 5.0 mph while R8w still lags with GPS:LOST,
        // and phone confirms outdoor sky-lock across 3 ticks spanning 2,200 ms (t = 2,000 -> 3,100 -> 4,200 ms)
        assertFalse(
            monitor.recordSolidLockSourceTick(
                source = SolidLockSource.PHONE_GNSS,
                rawIsSolid = true,
                nowMs = 2_000L,
                isDetectorGpsLostInSavedGarageZone = true,
                isIndoorPhoneGnssSatelliteLossInSavedGarageZone = false,
                hasRealPhoneSatelliteSkyLock = true,
                hasConfirmedOutdoorSkyOrDepartureLock = true
            )
        )
        assertFalse(
            monitor.recordSolidLockSourceTick(
                source = SolidLockSource.PHONE_GNSS,
                rawIsSolid = true,
                nowMs = 3_100L,
                isDetectorGpsLostInSavedGarageZone = true,
                isIndoorPhoneGnssSatelliteLossInSavedGarageZone = false,
                hasRealPhoneSatelliteSkyLock = true,
                hasConfirmedOutdoorSkyOrDepartureLock = true
            )
        )
        val releasedAt2200Ms = monitor.recordSolidLockSourceTick(
            source = SolidLockSource.PHONE_GNSS,
            rawIsSolid = true,
            nowMs = 4_200L,
            isDetectorGpsLostInSavedGarageZone = true,
            isIndoorPhoneGnssSatelliteLossInSavedGarageZone = false,
            hasRealPhoneSatelliteSkyLock = true,
            hasConfirmedOutdoorSkyOrDepartureLock = true
        )
        assertTrue(releasedAt2200Ms)

        assertTrue(
            GpsSignalLossMonitor.shouldReleaseGarageMuteOnTwoSecondSolidLock(
                isGarageMuteActive = true,
                nowMs = 4_200L,
                phoneGnssLockSinceMs = 2_000L,
                phoneGnssLastFixAtMs = 4_200L,
                isDetectorGpsLostInSavedGarageZone = true,
                minPostLossSinceMs = 1_000L,
                hasConfirmedOutdoorSkyOrDepartureLock = true
            )
        )

        val (releasedState, _) = monitor.onCoordinatesUpdate(
            lat = 41.02530,
            lng = -73.76805,
            accuracyMeters = 8.0f,
            roadName = "Oakwood Ave",
            savedZones = savedZones,
            nowMs = 4_200L,
            speedMph = 5.0,
            isDetectorGpsLost = true,
            hasPerSourceSolidLockRelease = releasedAt2200Ms,
            hasConfirmedOutdoorSkyOrDepartureLock = true
        )
        assertFalse(releasedState.isMutedForGpsLoss)
        assertFalse(releasedState.isGpsLost)
        assertTrue(monitor.wasLastReleasedByTwoSecondSolidLock())

        // Subsequent onCoordinatesUpdate & onWatchdogTick with lagging R8w GPS:LOST MUST NOT re-arm Garage Mute
        val (postReleaseCoordState, _) = monitor.onCoordinatesUpdate(
            lat = 41.02535,
            lng = -73.76800,
            accuracyMeters = 8.0f,
            roadName = "Oakwood Ave",
            savedZones = savedZones,
            nowMs = 5_200L,
            speedMph = 5.0,
            isDetectorGpsLost = true,
            hasPerSourceSolidLockRelease = false,
            hasConfirmedOutdoorSkyOrDepartureLock = true
        )
        assertFalse(postReleaseCoordState.isMutedForGpsLoss)
        assertFalse(postReleaseCoordState.isGpsLost)

        val (postReleaseWatchdogState, _) = monitor.onWatchdogTick(
            savedZones = savedZones,
            nowMs = 12_000L,
            liveGnssSpeedMph = 5.0,
            isDetectorGpsLost = true,
            fallbackLat = 41.02538,
            fallbackLng = -73.76798,
            hasPerSourceSolidLockRelease = false,
            hasConfirmedOutdoorSkyOrDepartureLock = true
        )
        assertFalse(postReleaseWatchdogState.isMutedForGpsLoss)
        assertFalse(postReleaseWatchdogState.isGpsLost)

        assertFalse(
            GpsSignalLossMonitor.evaluateGeofenceGarageZone(
                lat = 41.02535,
                lng = -73.76800,
                speedMph = 5.0,
                savedZones = savedZones,
                isGpsSignalDegradedOrLost = false,
                isDetectorGpsLost = true,
                hasConfirmedOutdoorSkyOrDepartureLock = true
            ).isGeofenceGarageMuteActive
        )
        val syntheticMuted = GpsLossMuteState(
            isGpsLost = false,
            isMutedForGpsLoss = true,
            matchedZoneId = "zone_home_garage",
            matchedZoneLabel = "Home Garage"
        )
        assertFalse(
            GpsSignalLossMonitor.shouldRetainGeofenceGarageMute(
                state = syntheticMuted,
                lat = 41.02535,
                lng = -73.76800,
                speedMph = 5.0,
                savedZones = savedZones,
                nowMs = 5_200L,
                isGpsSignalDegradedOrLost = false,
                isDetectorGpsLost = true,
                hasConfirmedOutdoorSkyOrDepartureLock = true
            )
        )
        assertFalse(
            GpsSignalLossMonitor.advanceGeofenceGarageMuteStateForSpeed(
                state = syntheticMuted,
                lat = 41.02535,
                lng = -73.76800,
                speedMph = 5.0,
                savedZones = savedZones,
                nowMs = 5_200L,
                isGpsSignalDegradedOrLost = false,
                isDetectorGpsLost = true,
                hasConfirmedOutdoorSkyOrDepartureLock = true
            ).isMutedForGpsLoss
        )

        // South Kensico Concrete Deck Guard:
        // (1) Confirmed indoor satellite loss (usedInFix = 1) -> false
        assertFalse(
            GpsSignalLossMonitor.isConfirmedOutdoorSkyOrDepartureLock(
                hasExplicitFreshGnssStatus = true,
                satellitesUsedInFix = 1,
                isIndoorSatelliteLoss = true,
                phoneAccuracyMeters = 9.0f,
                isPhoneFixStale = false,
                bestLiveNonDrAccuracyMeters = 3.5f,
                passedSolidLockExitGate = true,
                liveSpeedMph = 6.0
            )
        )
        // (2) Uncorroborated CAR_LOC (bestAcc = 3.5f, coarse 18.0f Wi-Fi FLP, no fresh GnssStatus) -> false
        val uncorroboratedDeckLock = GpsSignalLossMonitor.isConfirmedOutdoorSkyOrDepartureLock(
            hasExplicitFreshGnssStatus = false,
            satellitesUsedInFix = 0,
            isIndoorSatelliteLoss = false,
            phoneAccuracyMeters = 18.0f,
            isPhoneFixStale = false,
            bestLiveNonDrAccuracyMeters = 3.5f,
            isDeadReckoned = false,
            passedSolidLockExitGate = true,
            liveSpeedMph = 6.0
        )
        assertFalse(uncorroboratedDeckLock)

        val southKensicoZone = GpsLossZone(
            id = "zone_south_kensico",
            label = "South Kensico Garage",
            entryLat = 41.03380,
            entryLng = -73.76640,
            radiusMeters = 150.0,
            enabled = true
        )
        val deckZones = listOf(southKensicoZone)
        val deckMonitor = GpsSignalLossMonitor()
        val (deckArmed, _) = deckMonitor.onCoordinatesUpdate(
            lat = 41.03380,
            lng = -73.76640,
            accuracyMeters = 110.0f,
            roadName = "S Kensico Ave",
            savedZones = deckZones,
            nowMs = 1_000L,
            speedMph = 4.0,
            isDetectorGpsLost = true
        )
        assertTrue(deckArmed.isMutedForGpsLoss)

        for (tickMs in listOf(2_000L, 3_000L, 4_000L, 5_000L)) {
            assertFalse(
                deckMonitor.recordSolidLockSourceTick(
                    source = SolidLockSource.CAR_LOC,
                    rawIsSolid = true,
                    nowMs = tickMs,
                    isDetectorGpsLostInSavedGarageZone = true,
                    isIndoorPhoneGnssSatelliteLossInSavedGarageZone = false,
                    hasRealPhoneSatelliteSkyLock = false,
                    hasConfirmedOutdoorSkyOrDepartureLock = uncorroboratedDeckLock
                )
            )
            val (stillMuted, _) = deckMonitor.onCoordinatesUpdate(
                lat = 41.03382,
                lng = -73.76638,
                accuracyMeters = 18.0f,
                roadName = "S Kensico Ave",
                savedZones = deckZones,
                nowMs = tickMs,
                speedMph = 6.0,
                isDetectorGpsLost = true,
                hasPerSourceSolidLockRelease = false,
                hasConfirmedOutdoorSkyOrDepartureLock = uncorroboratedDeckLock
            )
            assertTrue(stillMuted.isMutedForGpsLoss)
            assertEquals("zone_south_kensico", stillMuted.matchedZoneId)
        }
    }

    // =========================================================================
    // Vector 5 ([AUD-121-06..09]): All Five Road-Control Fixes (C1..C5)
    // =========================================================================

    @Test
    fun seamC_allFiveRoadControlFixes_newYorkToVermontStopRescue_andArterialServiceClutterElimination() {
        val origin = LatLngPoint(41.02100, -73.77100)

        // (C1) Off-route > 22 m & > 50 deg excursion on New York Ave during Active Nav -> vehicle cone fallback
        val plannedNorthEnd = destPoint(origin, 0.0, 300.0)
        val activeRoutePolyline = listOf(origin, plannedNorthEnd)
        val carOffRouteLateral30m = destPoint(destPoint(origin, 0.0, 80.0), 90.0, 30.0)
        val carTurnedOntoNewYorkAve = destPoint(destPoint(origin, 0.0, 80.0), 90.0, 8.0)
        val carOnPlannedCorridor = destPoint(destPoint(origin, 0.0, 80.0), 90.0, 4.0)

        assertTrue(
            RoadControlLearningEngine.shouldFallbackToVehicleConeDuringOffRouteActiveNav(
                carPt = carOffRouteLateral30m,
                carHeadingDeg = 0.0,
                routePoints = activeRoutePolyline
            )
        )
        assertTrue(
            RoadControlLearningEngine.shouldFallbackToVehicleConeDuringOffRouteActiveNav(
                carPt = carTurnedOntoNewYorkAve,
                carHeadingDeg = 85.0,
                routePoints = activeRoutePolyline
            )
        )
        assertFalse(
            RoadControlLearningEngine.shouldFallbackToVehicleConeDuringOffRouteActiveNav(
                carPt = carOnPlannedCorridor,
                carHeadingDeg = 4.0,
                routePoints = activeRoutePolyline
            )
        )

        // (C2) Stop-bar hold (-12.0 m at <= 15 mph, -4.0 m at > 15 mph) & Phone Map under-car pre-cull exemption
        assertEquals(-12.0, RoadControlLearningEngine.resolveStopSignMinAheadMeters(4.0), 1e-6)
        assertEquals(-4.0, RoadControlLearningEngine.resolveStopSignMinAheadMeters(25.0), 1e-6)
        assertFalse(
            shouldPreCullPhoneRoadControlUnderCar(
                controlType = RoadControlType.STOP_SIGN,
                distToCarMeters = 3.0,
                signedAheadMeters = 1.5,
                liveSpeedMph = 2.0
            )
        )
        assertFalse(
            shouldPreCullPhoneRoadControlUnderCar(
                controlType = RoadControlType.STOP_SIGN,
                distToCarMeters = 8.0,
                signedAheadMeters = -10.0,
                liveSpeedMph = 2.0
            )
        )
        assertTrue(
            shouldPreCullPhoneRoadControlUnderCar(
                controlType = RoadControlType.STOP_SIGN,
                distToCarMeters = 14.0,
                signedAheadMeters = -14.0,
                liveSpeedMph = 2.0
            )
        )

        // (C3) Beveled 90-deg T-junction (New York Ave -> Vermont Ave):
        // STOP_SIGN 9.5 m past bevel entry vertex (<= 14.0 m) while car is 85 m away -> true,
        // while a post-turn STOP_SIGN 35.0 m down Vermont Ave -> false
        assertEquals(14.0, RoadControlLearningEngine.T_JUNCTION_BEVEL_STOP_VERTEX_TOLERANCE_METERS, 1e-6)
        val bevelEntryVertex = LatLngPoint(41.02150, -73.77050)
        val newYorkApproachStart = destPoint(bevelEntryVertex, 180.0, 140.0) // heading 0 deg North
        val bevelExitVertex = destPoint(bevelEntryVertex, 45.0, 12.0)       // 12 m 45-deg bevel chord
        val vermontLegEnd = destPoint(bevelExitVertex, 90.0, 140.0)         // heading 90 deg East
        val beveledTJunctionRoute = listOf(
            newYorkApproachStart,
            bevelEntryVertex,
            bevelExitVertex,
            vermontLegEnd
        )
        val car85mBeforeTurn = destPoint(bevelEntryVertex, 180.0, 85.0)
        val stop9_5mPastBevelEntry = destPoint(bevelEntryVertex, 45.0, 9.5)
        val postTurnStop35mDownVermont = destPoint(bevelExitVertex, 90.0, 35.0)

        assertTrue(
            RoadControlLearningEngine.isStopSignOnCurrentApproachBeforeSharpTurn(
                carPt = car85mBeforeTurn,
                stopPt = stop9_5mPastBevelEntry,
                carHeadingDeg = 0.0,
                routePoints = beveledTJunctionRoute,
                controlRoadName = "New York Ave",
                activeRouteRoadName = "New York Ave"
            )
        )
        assertFalse(
            RoadControlLearningEngine.isStopSignOnCurrentApproachBeforeSharpTurn(
                carPt = car85mBeforeTurn,
                stopPt = postTurnStop35mDownVermont,
                carHeadingDeg = 0.0,
                routePoints = beveledTJunctionRoute,
                controlRoadName = "Vermont Ave",
                activeRouteRoadName = "New York Ave"
            )
        )

        // (C4) Overpass parent-way query, parking-lot service stop exclusion, residential enrichment,
        // disk persistence round-trip, and un-enriched blank-name arterial curb-stop suppression
        val overpassQuery = OverpassRoadControlProvider.buildOverpassRoadControlsQuery(
            centerLat = 41.02150,
            centerLon = -73.77050,
            radiusMiles = 15,
            timeoutSec = 20
        )
        assertTrue(overpassQuery.contains("way(bn.ctrl)[\"highway\"]"))
        assertFalse(overpassQuery.contains("way["))

        assertTrue(
            OverpassRoadControlProvider.isExcludedNonStreetStopHighwayClass(
                highwayClass = "service",
                serviceTag = "parking_aisle"
            )
        )
        assertFalse(
            OverpassRoadControlProvider.isExcludedNonStreetStopHighwayClass(
                highwayClass = "residential"
            )
        )

        val overpassJson = """
            {
              "elements": [
                {
                  "type": "node",
                  "id": 1001,
                  "lat": 41.01910,
                  "lon": -73.76510,
                  "tags": { "highway": "stop" }
                },
                {
                  "type": "node",
                  "id": 1002,
                  "lat": 41.02152,
                  "lon": -73.77048,
                  "tags": { "highway": "stop" }
                },
                {
                  "type": "way",
                  "id": 2001,
                  "nodes": [1001, 1991],
                  "tags": { "highway": "service", "service": "parking_aisle" }
                },
                {
                  "type": "way",
                  "id": 2002,
                  "nodes": [1002, 1992],
                  "tags": { "highway": "residential", "name": "New York Ave" }
                }
              ]
            }
        """.trimIndent()

        val parsedNodes = OverpassRoadControlProvider.parseOverpassRoadControlsJson(overpassJson)
        assertEquals(1, parsedNodes.size)
        val enrichedNewYorkStop: ExternalRoadControlNode = parsedNodes.single()
        assertEquals(RoadControlType.STOP_SIGN, enrichedNewYorkStop.controlType)
        assertEquals("New York Ave", enrichedNewYorkStop.roadName)
        assertEquals("residential", enrichedNewYorkStop.highwayClass)
        assertTrue(enrichedNewYorkStop.isWayEnriched)

        val tempDir = Files.createTempDirectory("step112111_way_enriched").toFile()
        try {
            val cacheFile = File(tempDir, "osm_road_controls_v121.json")
            assertTrue(RoadControlLearningEngine.savePersistedExternalNodes(cacheFile, parsedNodes))
            val reloadedNodes = RoadControlLearningEngine.loadPersistedExternalNodes(cacheFile)
            assertEquals(1, reloadedNodes.size)
            val reloaded = reloadedNodes.single()
            assertEquals("New York Ave", reloaded.roadName)
            assertEquals("residential", reloaded.highwayClass)
            assertTrue(reloaded.isWayEnriched)
        } finally {
            tempDir.deleteRecursively()
        }

        assertEquals(3.5, RoadControlLearningEngine.UNENRICHED_ARTERIAL_STOP_MAX_CROSS_TRACK_METERS, 1e-6)
        assertTrue(
            RoadControlLearningEngine.shouldSuppressUnenrichedBlankNameArterialStopSign(
                controlType = RoadControlType.STOP_SIGN,
                controlRoadName = "",
                isWayEnriched = false,
                crossTrackMeters = 6.2,
                userLocked = false,
                isExternalOsm = true,
                activeRouteRoadName = "New York 22 • Post Road",
                postedSpeedLimitMph = 35,
                currentSpeedMph = 34.0,
                isTurnOrRampApproach = false
            )
        )
        assertFalse(
            RoadControlLearningEngine.shouldSuppressUnenrichedBlankNameArterialStopSign(
                controlType = RoadControlType.STOP_SIGN,
                controlRoadName = "New York Ave",
                isWayEnriched = true,
                crossTrackMeters = 6.2,
                activeRouteRoadName = "New York 22 • Post Road",
                postedSpeedLimitMph = 35,
                currentSpeedMph = 34.0,
                isTurnOrRampApproach = false
            )
        )
        assertFalse(
            RoadControlLearningEngine.shouldSuppressUnenrichedBlankNameArterialStopSign(
                controlType = RoadControlType.STOP_SIGN,
                controlRoadName = "",
                isWayEnriched = false,
                crossTrackMeters = 6.2,
                activeRouteRoadName = "New York 22 • Post Road",
                postedSpeedLimitMph = 35,
                currentSpeedMph = 18.0,
                isTurnOrRampApproach = true
            )
        )

        // (C5) 32.0 m opposite-corner stop-sign clustering, 33.4 m distinct block preservation,
        // USER_LOCKED exemption, and nearest-3 forward stop-sign display cap
        assertEquals(32.0, RoadControlLearningEngine.ACTIVE_ROUTE_STOP_SIGN_CLUSTER_METERS, 1e-6)

        val cornerStopA = UpcomingRoadControl(
            id = "stop_corner_a",
            controlType = RoadControlType.STOP_SIGN,
            latitude = origin.lat,
            longitude = origin.lng,
            distanceMeters = 45,
            roadName = "Post Rd",
            source = RoadControlSource.OSM,
            status = RoadControlStatus.CONFIRMED
        )
        val oppositeCornerPt27m = destPoint(origin, 25.0, 27.0)
        val cornerStopB27m = UpcomingRoadControl(
            id = "stop_corner_b_27m",
            controlType = RoadControlType.STOP_SIGN,
            latitude = oppositeCornerPt27m.lat,
            longitude = oppositeCornerPt27m.lng,
            distanceMeters = 68,
            roadName = "Post Rd",
            source = RoadControlSource.OSM,
            status = RoadControlStatus.CONFIRMED
        )
        val collapsedPair = RoadControlLearningEngine.clusterActiveRouteUpcomingRoadControls(
            listOf(cornerStopA, cornerStopB27m)
        )
        assertEquals(listOf("stop_corner_a"), collapsedPair.map { it.id })

        val nextBlockPt33_4m = destPoint(origin, 0.0, 33.4)
        val nextBlockStop33_4m = UpcomingRoadControl(
            id = "stop_next_block_33_4m",
            controlType = RoadControlType.STOP_SIGN,
            latitude = nextBlockPt33_4m.lat,
            longitude = nextBlockPt33_4m.lng,
            distanceMeters = 78,
            roadName = "Post Rd",
            source = RoadControlSource.OSM,
            status = RoadControlStatus.CONFIRMED
        )
        val distinctBlocks = RoadControlLearningEngine.clusterActiveRouteUpcomingRoadControls(
            listOf(cornerStopA, nextBlockStop33_4m)
        )
        assertEquals(listOf("stop_corner_a", "stop_next_block_33_4m"), distinctBlocks.map { it.id })

        val userLockedNearbyPt = destPoint(origin, 0.0, 12.0)
        val userLockedStop = UpcomingRoadControl(
            id = "stop_user_locked",
            controlType = RoadControlType.STOP_SIGN,
            latitude = userLockedNearbyPt.lat,
            longitude = userLockedNearbyPt.lng,
            distanceMeters = 57,
            roadName = "Post Rd",
            source = RoadControlSource.USER_LOCKED,
            status = RoadControlStatus.CONFIRMED
        )
        val clusteredWithUserLocked = RoadControlLearningEngine.clusterActiveRouteUpcomingRoadControls(
            listOf(cornerStopA, cornerStopB27m, userLockedStop)
        )
        assertTrue(clusteredWithUserLocked.any { it.id == "stop_user_locked" })

        val fiveStraightCorridorStops = (1..5).map { idx ->
            val pt = destPoint(origin, 0.0, idx * 80.0)
            UpcomingRoadControl(
                id = "corridor_stop_$idx",
                controlType = RoadControlType.STOP_SIGN,
                latitude = pt.lat,
                longitude = pt.lng,
                distanceMeters = idx * 80,
                roadName = "Post Rd",
                source = RoadControlSource.OSM,
                status = RoadControlStatus.CONFIRMED
            )
        }
        val cappedStops = RoadControlLearningEngine.applyForwardRoadControlDisplayCap(fiveStraightCorridorStops)
        assertEquals(
            listOf("corridor_stop_1", "corridor_stop_2", "corridor_stop_3"),
            cappedStops.map { it.id }
        )

        val cappedWithLocked = RoadControlLearningEngine.applyForwardRoadControlDisplayCap(
            fiveStraightCorridorStops + userLockedStop
        )
        assertEquals(3, cappedWithLocked.count { it.source != RoadControlSource.USER_LOCKED })
        assertTrue(cappedWithLocked.any { it.id == "stop_user_locked" })
    }
}
