package com.example

import android.content.Context
import android.location.Location
import android.view.View
import androidx.test.core.app.ApplicationProvider
import com.example.ai.formatAiErrorMessage
import com.example.ai.isAppCheckTokenError
import com.example.auto.AutoIncidentReportOverlayView
import com.example.auto.CarMapOverlayRenderer
import com.example.auto.DrivingSessionPanelView
import com.example.auto.ReportOverlayHit
import com.example.auto.TurnManeuverHudView
import com.example.db.RouteBreadcrumbEntity
import com.example.service.GpsSignalLossMonitor
import com.example.service.OverpassCameraClient
import com.example.service.PerformanceTelemetryEngine
import com.example.service.RouteBreadcrumbRepository
import com.example.service.SpeedSourceArbitrator
import com.example.service.TomTomRoutingClient
import com.example.service.TrafficCameraAlertEngine
import com.example.service.TrafficCameraRepository
import com.example.state.ActiveTripTelemetry
import com.example.state.FreeDriveLocationInfo
import com.example.state.GpsLossMuteState
import com.example.state.GpsLossZone
import com.example.state.LaneDirection
import com.example.state.LaneGuidanceOption
import com.example.state.ManeuverDirection
import com.example.state.NavStepPreview
import com.example.state.PerformanceMetricType
import com.example.state.RadarHudSettings
import com.example.state.RoadAlert
import com.example.state.SabreAlertType
import com.example.state.SpeedLimitSource
import com.example.state.TelemetrySpeedSource
import com.example.state.TrafficCamera
import com.example.state.TrafficCameraType
import com.example.uniden.UnidenPacketParser
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class V15UnifiedFeaturesTest {

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    // ── Batch A.1: Lane Choice Indicators (<= 500 ft) ──

    @Test
    fun `TomTom lane sections parse recommended lanes and TurnManeuverHudView shows them only within 500 ft`() {
        val routeJson = JSONObject(
            """
            {
              "sections": [
                {
                  "sectionType": "LANES",
                  "startPointIndex": 10,
                  "endPointIndex": 15,
                  "lanes": [
                    { "directions": ["LEFT"], "follow": "NONE" },
                    { "directions": ["STRAIGHT"], "follow": "NONE" },
                    { "directions": ["STRAIGHT", "RIGHT"], "follow": "RIGHT" }
                  ]
                }
              ]
            }
            """.trimIndent()
        )
        val sections = TomTomRoutingClient.parseLaneSections(routeJson)
        assertEquals(1, sections.size)
        val lanes = sections.first().lanes
        assertEquals(3, lanes.size)
        assertFalse(lanes[0].isRecommended)
        assertFalse(lanes[1].isRecommended)
        assertTrue(lanes[2].isRecommended)
        assertEquals(listOf(LaneDirection.STRAIGHT, LaneDirection.RIGHT), lanes[2].directions)

        val turnView = TurnManeuverHudView(context)
        val farStep = NavStepPreview(
            instruction = "Turn right onto Sunset Blvd",
            roadName = "Sunset Blvd",
            distanceMeters = 450, // > 153m (~500 ft)
            remainingMeters = 1200,
            remainingSeconds = 60,
            maneuverDirection = ManeuverDirection.RIGHT,
            laneGuidance = lanes
        )
        turnView.updateManeuver(farStep, isNight = true)
        assertFalse("Lane guidance must stay hidden beyond 500 ft", turnView.isLaneGuidanceVisible)

        val imminentStep = farStep.copy(distanceMeters = 140) // ~459 ft <= 500 ft
        turnView.updateManeuver(imminentStep, isNight = true)
        assertTrue("Lane guidance must appear within 500 ft", turnView.isLaneGuidanceVisible)
        assertEquals(3, turnView.renderedLaneCount)
    }

    // ── Batch A.2: 7-Day Map Breadcrumbs ──

    @Test
    fun `7-day breadcrumb aggregation prunes stale records and thickens cyan-to-amber ramp on repeats`() {
        val nowMs = 1_750_000_000_000L
        val eightDaysAgo = nowMs - (8L * 24L * 60L * 60L * 1_000L)
        val key = RouteBreadcrumbRepository.buildCorridorKey(34.0520, -118.2430, 34.0525, -118.2430)

        val entities = listOf(
            // Expired (> 7 days)
            RouteBreadcrumbEntity(1, 34.0500, -118.2400, 34.0505, -118.2400, "expired_key", eightDaysAgo, "old_trip"),
            // 4 repeat trips on the same corridor within 7 days
            RouteBreadcrumbEntity(2, 34.0520, -118.2430, 34.0525, -118.2430, key, nowMs - 400_000L, "trip_1"),
            RouteBreadcrumbEntity(3, 34.0520, -118.2430, 34.0525, -118.2430, key, nowMs - 300_000L, "trip_2"),
            RouteBreadcrumbEntity(4, 34.0520, -118.2430, 34.0525, -118.2430, key, nowMs - 200_000L, "trip_3"),
            RouteBreadcrumbEntity(5, 34.0520, -118.2430, 34.0525, -118.2430, key, nowMs - 100_000L, "trip_4")
        )

        val aggregated = RouteBreadcrumbRepository.aggregateSegments(entities, nowMs = nowMs)
        assertEquals(1, aggregated.size)
        assertEquals(4, aggregated.first().tripCount)

        val (color1x, width1x) = CarMapOverlayRenderer.styleForBreadcrumbTripCount(1)
        val (color2x, width2x) = CarMapOverlayRenderer.styleForBreadcrumbTripCount(2)
        val (color4x, width4x) = CarMapOverlayRenderer.styleForBreadcrumbTripCount(4)
        assertTrue("Width must grow on repeat trips", width1x < width2x && width2x < width4x)
        assertTrue("Color shifts from Cyan to Warm Amber", color1x != color4x)
    }

    // ── Batch A.3: Lower-Left Sabre/Waze Incident Reporting Overlay ──

    @Test
    fun `AutoIncidentReportOverlayView exposes 6 Sabre Waze incident options and hit-tests Cancel`() {
        val overlay = AutoIncidentReportOverlayView(context)
        overlay.visibility = View.VISIBLE
        assertEquals(6, overlay.optionCount)

        val expectedTypes = setOf(
            SabreAlertType.POLICE,
            SabreAlertType.SPEED_TRAP,
            SabreAlertType.ACCIDENT,
            SabreAlertType.HAZARD,
            SabreAlertType.CONSTRUCTION,
            SabreAlertType.WEATHER
        )
        assertEquals(expectedTypes, AutoIncidentReportOverlayView.DEFAULT_OPTIONS.map { it.alertType }.toSet())

        val widthSpec = View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY)
        val heightSpec = View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.AT_MOST)
        overlay.measure(widthSpec, heightSpec)
        overlay.layout(0, 0, overlay.measuredWidth, overlay.measuredHeight)

        // Tap bottom strip where Cancel lives
        val cancelHit = overlay.hitTestLocal(
            localX = overlay.measuredWidth * 0.5f,
            localY = overlay.measuredHeight - 25f
        )
        assertEquals(ReportOverlayHit.Cancel, cancelHit)
    }

    // ── Batch B: Free-Drive Location Box, Fixed Lower Now Traveling, Avg Speed & Altitude Toggle ──

    @Test
    fun `DrivingSessionPanelView renders Free-Drive box, Top-Right Avg plus optional Altitude pill, and fixed Now Traveling bar`() {
        val panel = DrivingSessionPanelView(context)
        val nowMs = 1_750_000_000_000L
        val trip = ActiveTripTelemetry(
            isActive = true,
            startedAtMs = nowMs - 600_000L, // 10 minutes
            distanceMeters = 16_093.44, // 10.0 mi
            averageSpeedMph = 60.0,
            maxSpeedMph = 72.0
        )
        val freeDrive = FreeDriveLocationInfo(
            streetName = "Mulholland Dr",
            city = "Los Angeles",
            state = "CA",
            altitudeFeet = 1420
        )

        // Free-drive mode, altitude toggle OFF
        panel.updateSession(
            trip = trip,
            isNight = true,
            nowMs = nowMs,
            isFreeDrive = true,
            freeDriveLocation = freeDrive,
            showAltitudeInStatusPill = false,
            bearingDeg = 90.0,
            currentRoadName = "Mulholland Dr",
            gpsLossMuteState = GpsLossMuteState()
        )
        assertTrue(panel.isFreeDriveBoxVisible)
        assertEquals("Mulholland Dr", panel.freeDriveStreetText)
        assertEquals("Los Angeles, CA", panel.freeDriveCityStateText)
        assertEquals("ALT 1,420 ft", panel.freeDriveAltitudeText)
        assertEquals("AVG 60 mph", panel.statusSummaryPillText)
        assertTrue(panel.nowTravelingBarText.contains("Mulholland Dr"))

        // Active navigation mode, altitude toggle ON
        panel.updateSession(
            trip = trip,
            isNight = true,
            nowMs = nowMs,
            isFreeDrive = false,
            freeDriveLocation = freeDrive,
            showAltitudeInStatusPill = true,
            bearingDeg = 90.0,
            currentRoadName = "Mulholland Dr",
            gpsLossMuteState = GpsLossMuteState()
        )
        assertFalse("Free-Drive Location Box must hide during active navigation", panel.isFreeDriveBoxVisible)
        assertEquals("AVG 60 mph • ALT 1,420 ft", panel.statusSummaryPillText)
    }

    // ── Batch C.1: Speed & Red-Light Camera Database + Individual Toggles ──

    @Test
    fun `OSM Overpass and SABRE camera parsing classifies Speed and Red-Light cameras and honors individual toggles`() {
        val osmJson = """
            {
              "elements": [
                {
                  "id": 1001,
                  "lat": 34.0550,
                  "lon": -118.2437,
                  "tags": { "highway": "speed_camera", "maxspeed": "45 mph", "name": "Wilshire Blvd" }
                },
                {
                  "id": 1002,
                  "lat": 34.0540,
                  "lon": -118.2437,
                  "tags": { "enforcement": "red_light", "name": "Figueroa St" }
                }
              ]
            }
        """.trimIndent()
        val osmCameras = OverpassCameraClient.parseOverpassJson(osmJson)
        assertEquals(2, osmCameras.size)
        assertEquals(TrafficCameraType.SPEED_CAMERA, osmCameras[0].type)
        assertEquals(45, osmCameras[0].speedLimitMph)
        assertEquals(TrafficCameraType.RED_LIGHT_CAMERA, osmCameras[1].type)

        val sabreRedLight = TrafficCameraRepository.classifySabreCamera(
            RoadAlert(
                id = "waze_99",
                type = SabreAlertType.CAMERA,
                label = "Traffic Camera",
                description = "Red light camera ahead",
                lat = 34.0545,
                lng = -118.2437,
                timestampSec = 1_750_000_000L,
                distanceMiles = 0.2,
                roadName = "Grand Ave"
            )
        )
        assertNotNull(sabreRedLight)
        assertEquals(TrafficCameraType.RED_LIGHT_CAMERA, sabreRedLight!!.type)

        val carLoc = Location("gps").apply {
            latitude = 34.0522
            longitude = -118.2437
            bearing = 0f // Heading North toward both cameras
            speed = 15f
        }
        // Only Speed Camera enabled -> must select osm_1001 and ignore closer osm_1002 red-light camera
        val speedOnlySettings = RadarHudSettings(
            speedCameraAlertsEnabled = true,
            redLightCameraAlertsEnabled = false
        )
        val alertSpeedOnly = TrafficCameraAlertEngine.findNearestAheadCamera(carLoc, osmCameras, speedOnlySettings)
        assertNotNull(alertSpeedOnly)
        assertEquals(TrafficCameraType.SPEED_CAMERA, alertSpeedOnly!!.camera.type)

        // Both disabled -> must suppress all camera alerts
        val bothOff = RadarHudSettings(
            speedCameraAlertsEnabled = false,
            redLightCameraAlertsEnabled = false
        )
        assertNull(TrafficCameraAlertEngine.findNearestAheadCamera(carLoc, osmCameras, bothOff))
    }

    // ── Batch C.2: Radar Mute on GPS Loss (Parking Garages / Dead Zones) ──

    @Test
    fun `GpsSignalLossMonitor prompts on new garage drop, saves and mutes, auto-mutes saved zones, and releases on GPS recovery`() {
        val monitor = GpsSignalLossMonitor()
        val t0 = 1_750_000_000_000L
        val entryLoc = Location("gps").apply {
            latitude = 34.0522
            longitude = -118.2437
            accuracy = 8f
        }

        // Good GPS fix outside garage
        monitor.onLocationUpdate(entryLoc, "Main St", emptyList(), nowMs = t0)
        assertFalse(monitor.currentState().isGpsLost)

        // 7 seconds pass with no GPS fix -> signal lost inside unsaved garage -> prompt to save
        val (lostState, matched) = monitor.onWatchdogTick(emptyList(), nowMs = t0 + 7_000L)
        assertTrue(lostState.isGpsLost)
        assertFalse(lostState.isMutedForGpsLoss)
        assertTrue(lostState.shouldPromptSaveZone)
        assertNull(matched)

        // User taps "Mute & Save Zone"
        val (mutedState, savedZone) = monitor.confirmMuteAndBuildZone(nowMs = t0 + 8_000L)
        assertTrue(mutedState.isMutedForGpsLoss)
        assertFalse(mutedState.shouldPromptSaveZone)
        assertNotNull(savedZone)

        // Vehicle exits garage -> GPS lock recovers -> mute releases automatically
        val recoveredLoc = Location("gps").apply {
            latitude = 34.0524
            longitude = -118.2437
            accuracy = 10f
        }
        val (recoveredState, _) = monitor.onLocationUpdate(recoveredLoc, "Main St", listOf(savedZone!!), nowMs = t0 + 60_000L)
        assertFalse(recoveredState.isGpsLost)
        assertFalse(recoveredState.isMutedForGpsLoss)

        // Next day: vehicle enters the same saved garage -> auto-mutes immediately without prompting!
        val (autoMuted, matchedZone) = monitor.onWatchdogTick(listOf(savedZone), nowMs = t0 + 68_000L)
        assertTrue(autoMuted.isGpsLost)
        assertTrue(autoMuted.isMutedForGpsLoss)
        assertFalse(autoMuted.shouldPromptSaveZone)
        assertEquals(savedZone.id, matchedZone?.id)
    }

    // ── Batch C.3: Performance Statistics & Telemetry ──

    @Test
    fun `PerformanceTelemetryEngine computes 0-30, 0-40, 0-60, 20-40, 30-60, Quarter Mile, excludes Braking Distance, and tracks All-Time vs Trip Bests`() {
        val engine = PerformanceTelemetryEngine()
        var t = 1_000_000L
        val allRecorded = mutableListOf<PerformanceMetricType>()

        // Standstill arm
        engine.onSpeedSample(0.0, t, "trip_a")

        // Linear acceleration at 10 mph/sec from 0 to 110 mph over 11s, then hold 110 mph past 1,320 ft
        for (sec in 1..15) {
            t += 1_000L
            val mph = (sec * 10.0).coerceAtMost(110.0)
            val (recs, _) = engine.onSpeedSample(mph, t, "trip_a")
            allRecorded.addAll(recs.map { it.metricType })
        }

        assertTrue(PerformanceMetricType.ZERO_TO_30_MPH in allRecorded)
        assertTrue(PerformanceMetricType.ZERO_TO_40_MPH in allRecorded)
        assertTrue(PerformanceMetricType.ZERO_TO_60_MPH in allRecorded)
        assertTrue(PerformanceMetricType.ROLL_20_TO_40_MPH in allRecorded)
        assertTrue(PerformanceMetricType.ROLL_30_TO_60_MPH in allRecorded)
        assertTrue(PerformanceMetricType.QUARTER_MILE in allRecorded)

        // Phase 4 Step 4: Braking Distance is completely removed — hard stop emits zero braking records
        t += 1_000L; engine.onSpeedSample(60.0, t, "trip_a")
        t += 1_000L; engine.onSpeedSample(40.0, t, "trip_a")
        t += 1_000L; engine.onSpeedSample(20.0, t, "trip_a")
        t += 1_000L
        val (brakeRecs, summary) = engine.onSpeedSample(0.0, t, "trip_a")
        assertTrue("Braking Distance must remain removed in Phase 4", brakeRecs.isEmpty())

        assertNotNull(summary.bestZeroTo60)
        assertNotNull(summary.bestQuarterMile)
        assertEquals(summary.bestZeroTo60!!.value, summary.tripBestZeroTo60!!.value, 0.001)

        // Reset trip -> Trip Best clears while All-Time Best remains intact
        engine.startNewTrip()
        val afterReset = engine.buildSummary()
        assertNotNull(afterReset.bestZeroTo60)
        assertNull(afterReset.tripBestZeroTo60)
    }

    // ── Batch C.4: Speed & Speed Limit Priority + Firebase App Check Error Handling ──

    @Test
    fun `SpeedSourceArbitrator prioritizes Uniden R8 speed and limit with automatic TomTom fallback`() {
        val arb = SpeedSourceArbitrator()
        val t0 = 1_750_000_000_000L

        arb.onGpsSpeed(62.0)
        arb.onTomTomSpeedLimit(55)
        val fallback = arb.resolve(r8Connected = false, nowMs = t0)
        assertEquals(62.0, fallback.speedMph, 0.01)
        assertEquals(55, fallback.speedLimitMph)
        assertEquals(TelemetrySpeedSource.TOMTOM_GPS, fallback.snapshot.speedSource)
        assertEquals(SpeedLimitSource.TOMTOM, fallback.snapshot.speedLimitSource)

        // Uniden R8 connected & fresh -> overrides GPS & TomTom
        arb.onR8Telemetry(speedMph = 67.5, speedLimitMph = 65, nowMs = t0 + 500L)
        val r8Primary = arb.resolve(r8Connected = true, nowMs = t0 + 1_000L)
        assertEquals(67.5, r8Primary.speedMph, 0.01)
        assertEquals(65, r8Primary.speedLimitMph)
        assertEquals(TelemetrySpeedSource.UNIDEN_R8, r8Primary.snapshot.speedSource)
        assertEquals(SpeedLimitSource.UNIDEN_R8, r8Primary.snapshot.speedLimitSource)

        // R8 speed goes stale (> 3.5s) -> falls back seamlessly to GPS/TomTom
        val staleFallback = arb.resolve(r8Connected = true, nowMs = t0 + 25_000L)
        assertEquals(62.0, staleFallback.speedMph, 0.01)
        assertEquals(55, staleFallback.speedLimitMph)
        assertEquals(TelemetrySpeedSource.TOMTOM_GPS, staleFallback.snapshot.speedSource)
        assertEquals(SpeedLimitSource.TOMTOM, staleFallback.snapshot.speedLimitSource)

        // Verify R8 packet parser extracts SPD and LIM telemetry frames cleanly
        val parsed = UnidenPacketParser.parseSpeedAndLimitTelemetry("SPD=71.5,LIM=65".toByteArray())
        assertNotNull(parsed)
        assertEquals(71.5, parsed!!.speedMph!!, 0.01)
        assertEquals(65, parsed.speedLimitMph)
    }

    @Test
    fun `AppCheckInit detects invalid App Check token errors and formats user-friendly guidance`() {
        val err = RuntimeException("HTTP 403: Firebase App Check token is invalid.")
        assertTrue(isAppCheckTokenError(err))
        val formatted = formatAiErrorMessage(err, "Fallback error")
        assertTrue(formatted.contains("App Check"))
        assertFalse(formatted.contains("HTTP 403"))
    }
}
