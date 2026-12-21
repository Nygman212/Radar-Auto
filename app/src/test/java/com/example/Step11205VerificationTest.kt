package com.example

import com.example.auto.HotspotCountdownAlertView
import com.example.phone.formatCompactVersionLabel
import com.example.service.OsmRefreshThrottleSnapshot
import com.example.service.RoadControlLearningEngine
import com.example.service.TrafficCameraRepository
import com.example.state.ActiveTelemetryGauge
import com.example.state.DriverMode
import com.example.state.DriverModeSilo
import com.example.state.LatLngPoint
import com.example.state.RadarHudSettings
import com.example.state.TelemetrySlotMode
import com.example.state.TelemetryTripMode
import com.example.state.TrafficCamera
import com.example.state.TrafficCameraType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Lean pure-JVM JUnit 4 verification suite (zero Robolectric) for Phase 11.20.5
 * (`5a-1`, `5a-2`, `5b-1`) hotfix contracts.
 */
class Step11205VerificationTest {

    @Test
    fun mergeAdditiveOsmCameras_preservesExistingDedupesAndFailsClosed() {
        val baseTime = 1_700_000_000_000L
        val newerTime = baseTime + 60_000L

        val existingSpeed = TrafficCamera(
            id = "osm-1",
            type = TrafficCameraType.SPEED_CAMERA,
            lat = 37.774900,
            lng = -122.419400,
            bearingDeg = null,
            speedLimitMph = null,
            roadName = "",
            source = "OSM",
            updatedAtMs = baseTime
        )
        val existingRedLight = TrafficCamera(
            id = "osm-2",
            type = TrafficCameraType.RED_LIGHT_CAMERA,
            lat = 37.784900,
            lng = -122.409400,
            bearingDeg = 180.0,
            speedLimitMph = 35,
            roadName = "Market St",
            source = "OSM",
            updatedAtMs = baseTime
        )
        val existing = listOf(existingSpeed, existingRedLight)

        // Fail closed when incoming is empty
        assertEquals(existing, TrafficCameraRepository.mergeAdditiveOsmCameras(existing, emptyList()))

        // Fail closed when incoming contains only invalid coordinates
        val invalidIncoming = listOf(
            TrafficCamera(
                id = "bad-1",
                type = TrafficCameraType.SPEED_CAMERA,
                lat = Double.NaN,
                lng = -122.4,
                updatedAtMs = newerTime
            ),
            TrafficCamera(
                id = "",
                type = TrafficCameraType.SPEED_CAMERA,
                lat = 37.77,
                lng = -122.41,
                updatedAtMs = newerTime
            )
        )
        assertEquals(existing, TrafficCameraRepository.mergeAdditiveOsmCameras(existing, invalidIncoming))

        // Additive merge with exact-ID metadata upgrade, tight proximity+type dedupe,
        // distinct-type co-location preservation, and a new regional camera.
        val incoming = listOf(
            // Exact ID match for osm-1: upgrades missing metadata and refreshes timestamp
            TrafficCamera(
                id = "osm-1",
                type = TrafficCameraType.SPEED_CAMERA,
                lat = 37.774900,
                lng = -122.419400,
                bearingDeg = 90.0,
                speedLimitMph = 45,
                roadName = "Van Ness Ave",
                source = "OSM",
                updatedAtMs = newerTime
            ),
            // Different ID, ~11 m north of osm-2, same RED_LIGHT_CAMERA type -> dedupe
            TrafficCamera(
                id = "osm-2-dup",
                type = TrafficCameraType.RED_LIGHT_CAMERA,
                lat = 37.785000,
                lng = -122.409400,
                bearingDeg = 270.0,
                speedLimitMph = 40,
                roadName = "Should Keep Existing",
                source = "OSM",
                updatedAtMs = newerTime
            ),
            // Distinct type (SPEED_CAMERA) at exact same spot as osm-2 (RED_LIGHT_CAMERA) -> keep
            TrafficCamera(
                id = "osm-2-speed",
                type = TrafficCameraType.SPEED_CAMERA,
                lat = 37.784900,
                lng = -122.409400,
                bearingDeg = 180.0,
                speedLimitMph = 35,
                roadName = "Market St",
                source = "OSM",
                updatedAtMs = newerTime
            ),
            // Brand new distant camera -> append while preserving existing marks
            TrafficCamera(
                id = "osm-3-new",
                type = TrafficCameraType.COMBINED,
                lat = 37.804900,
                lng = -122.429400,
                bearingDeg = 0.0,
                speedLimitMph = 30,
                roadName = "Bay St",
                source = "OSM",
                updatedAtMs = newerTime
            )
        )

        val merged = TrafficCameraRepository.mergeAdditiveOsmCameras(existing, incoming)
        assertEquals(4, merged.size)

        val byId = merged.associateBy { it.id }
        val mergedSpeed = byId.getValue("osm-1")
        assertEquals(TrafficCameraType.SPEED_CAMERA, mergedSpeed.type)
        assertEquals(90.0, mergedSpeed.bearingDeg ?: -1.0, 1e-6)
        assertEquals(45, mergedSpeed.speedLimitMph)
        assertEquals("Van Ness Ave", mergedSpeed.roadName)
        assertEquals(newerTime, mergedSpeed.updatedAtMs)

        val mergedRlc = byId.getValue("osm-2")
        assertEquals("Market St", mergedRlc.roadName)
        assertEquals(180.0, mergedRlc.bearingDeg ?: -1.0, 1e-6)
        assertEquals(newerTime, mergedRlc.updatedAtMs)
        assertFalse(byId.containsKey("osm-2-dup"))

        assertTrue(byId.containsKey("osm-2-speed"))
        assertTrue(byId.containsKey("osm-3-new"))

        // Exact ID match with differing type promotes to COMBINED
        val promoted = TrafficCameraRepository.mergeAdditiveOsmCameras(
            existing = listOf(existingSpeed),
            incoming = listOf(
                existingSpeed.copy(
                    type = TrafficCameraType.RED_LIGHT_CAMERA,
                    updatedAtMs = newerTime
                )
            )
        )
        assertEquals(1, promoted.size)
        assertEquals(TrafficCameraType.COMBINED, promoted.single().type)
    }

    @Test
    fun migrateToUnifiedSettings_preservesEnthusiastTelemetrySlotAndRespectsLiveSelection() {
        val enthusiastProfile = RadarHudSettings(
            telemetrySlotMode = TelemetrySlotMode.BOTH,
            activeTelemetryGauge = ActiveTelemetryGauge.ALTIMETER,
            telemetryTripMode = TelemetryTripMode.TRIP_1,
            showTelemetryGaugeOnAuto = false,
            gForceCometTailSeconds = 3.5f
        )

        // Standard live settings with NONE + defaults should inherit Enthusiast telemetry preferences
        val standardLiveWithNone = RadarHudSettings(
            telemetrySlotMode = TelemetrySlotMode.NONE
        )
        val migratedFromStandard = DriverModeSilo.migrateToUnifiedSettings(
            activeMode = DriverMode.STANDARD,
            liveSettings = standardLiveWithNone,
            enthusiastProfile = enthusiastProfile,
            standardProfile = standardLiveWithNone
        )
        assertEquals(TelemetrySlotMode.BOTH, migratedFromStandard.telemetrySlotMode)
        assertEquals(ActiveTelemetryGauge.ALTIMETER, migratedFromStandard.activeTelemetryGauge)
        assertEquals(TelemetryTripMode.TRIP_1, migratedFromStandard.telemetryTripMode)
        assertFalse(migratedFromStandard.showTelemetryGaugeOnAuto)
        assertEquals(3.5f, migratedFromStandard.gForceCometTailSeconds, 1e-4f)

        // Explicit non-NONE live telemetrySlotMode must NOT be overwritten
        val liveExplicit = RadarHudSettings(
            telemetrySlotMode = TelemetrySlotMode.G_FORCE_ONLY
        )
        val migratedPreservingLive = DriverModeSilo.migrateToUnifiedSettings(
            activeMode = DriverMode.STANDARD,
            liveSettings = liveExplicit,
            enthusiastProfile = enthusiastProfile.copy(telemetrySlotMode = TelemetrySlotMode.ALTIMETER_ONLY),
            standardProfile = standardLiveWithNone
        )
        assertEquals(TelemetrySlotMode.G_FORCE_ONLY, migratedPreservingLive.telemetrySlotMode)
    }

    @Test
    fun shouldRefreshOsmRoadControls_throttlesAutoAndBypassesOnForceRefresh() {
        val anchor = LatLngPoint(37.7749, -122.4194)
        val t0 = 1_700_000_000_000L
        val lastSuccess = OsmRefreshThrottleSnapshot(
            anchor = anchor,
            refreshedAtMs = t0,
            radiusMi = 10
        )

        // Immediate repeat at same location/radius: suppressed when forceRefresh = false
        assertFalse(
            RoadControlLearningEngine.shouldRefreshOsmRoadControls(
                currentPoint = anchor,
                sanitizedRadiusMi = 10,
                nowMs = t0 + 1_000L,
                lastSuccess = lastSuccess,
                lastFailureAtMs = 0L,
                forceRefresh = false
            )
        )
        // Same immediate repeat: allowed when forceRefresh = true
        assertTrue(
            RoadControlLearningEngine.shouldRefreshOsmRoadControls(
                currentPoint = anchor,
                sanitizedRadiusMi = 10,
                nowMs = t0 + 1_000L,
                lastSuccess = lastSuccess,
                lastFailureAtMs = 0L,
                forceRefresh = true
            )
        )

        // Inside 30 s failure backoff: suppressed when forceRefresh = false
        val failureTime = t0 + 5_000L
        assertFalse(
            RoadControlLearningEngine.shouldRefreshOsmRoadControls(
                currentPoint = anchor,
                sanitizedRadiusMi = 10,
                nowMs = failureTime + 10_000L,
                lastSuccess = null,
                lastFailureAtMs = failureTime,
                forceRefresh = false
            )
        )
        // Inside 30 s failure backoff: bypassed when forceRefresh = true
        assertTrue(
            RoadControlLearningEngine.shouldRefreshOsmRoadControls(
                currentPoint = anchor,
                sanitizedRadiusMi = 10,
                nowMs = failureTime + 10_000L,
                lastSuccess = null,
                lastFailureAtMs = failureTime,
                forceRefresh = true
            )
        )

        // Radius upgrade & TTL elapsed trigger refresh even when forceRefresh = false
        assertTrue(
            RoadControlLearningEngine.shouldRefreshOsmRoadControls(
                currentPoint = anchor,
                sanitizedRadiusMi = 15,
                nowMs = t0 + 1_000L,
                lastSuccess = lastSuccess,
                lastFailureAtMs = 0L,
                forceRefresh = false
            )
        )
        assertTrue(
            RoadControlLearningEngine.shouldRefreshOsmRoadControls(
                currentPoint = anchor,
                sanitizedRadiusMi = 10,
                nowMs = t0 + RoadControlLearningEngine.OSM_REFRESH_TTL_MS,
                lastSuccess = lastSuccess,
                lastFailureAtMs = 0L,
                forceRefresh = false
            )
        )

        // Non-finite coordinates always fail closed, even when forceRefresh = true
        assertFalse(
            RoadControlLearningEngine.shouldRefreshOsmRoadControls(
                currentPoint = LatLngPoint(Double.NaN, -122.4194),
                sanitizedRadiusMi = 10,
                nowMs = t0,
                lastSuccess = null,
                lastFailureAtMs = 0L,
                forceRefresh = true
            )
        )
        assertFalse(
            RoadControlLearningEngine.shouldRefreshOsmRoadControls(
                currentPoint = LatLngPoint(37.7749, Double.POSITIVE_INFINITY),
                sanitizedRadiusMi = 10,
                nowMs = t0,
                lastSuccess = null,
                lastFailureAtMs = 0L,
                forceRefresh = true
            )
        )
    }

    @Test
    fun hotspotCountdownHeaderLetterSpacing_keepsDefaultWhenFittingAndTrimsWhenTight() {
        assertEquals(
            HotspotCountdownAlertView.HEADER_DEFAULT_LETTER_SPACING,
            HotspotCountdownAlertView.resolveHeaderLetterSpacing(
                naturalTextWidthPx = 120f,
                availableWidthPx = 160
            ),
            1e-6f
        )
        assertEquals(
            HotspotCountdownAlertView.HEADER_DEFAULT_LETTER_SPACING,
            HotspotCountdownAlertView.resolveHeaderLetterSpacing(
                naturalTextWidthPx = 160f,
                availableWidthPx = 160
            ),
            1e-6f
        )
        assertEquals(
            0f,
            HotspotCountdownAlertView.resolveHeaderLetterSpacing(
                naturalTextWidthPx = 160.5f,
                availableWidthPx = 160
            ),
            1e-6f
        )
        assertEquals(
            0f,
            HotspotCountdownAlertView.resolveHeaderLetterSpacing(
                naturalTextWidthPx = 100f,
                availableWidthPx = 0
            ),
            1e-6f
        )
        assertEquals(
            0f,
            HotspotCountdownAlertView.resolveHeaderLetterSpacing(
                naturalTextWidthPx = Float.NaN,
                availableWidthPx = 160
            ),
            1e-6f
        )
        assertTrue(HotspotCountdownAlertView.MIN_SINGLE_LINE_TEXT_SP < HotspotCountdownAlertView.COMPACT_HEADER_BASE_TEXT_SP)
        assertTrue(HotspotCountdownAlertView.COMPACT_HEADER_BASE_TEXT_SP < HotspotCountdownAlertView.HEADER_BASE_TEXT_SP)
    }

    @Test
    fun formatCompactVersionLabel_rendersCompactAndFullPreservingVersionAndBuild() {
        val compact = formatCompactVersionLabel(
            versionName = "106.11.20.5",
            versionCode = 106,
            isCompactWidth = true
        )
        val full = formatCompactVersionLabel(
            versionName = "106.11.20.5",
            versionCode = 106,
            isCompactWidth = false
        )
        assertEquals("v106.11.20.5 (#106)", compact)
        assertEquals("v106.11.20.5 (Build 106)", full)
        assertTrue(compact.length < full.length)
        assertTrue(compact.contains("106.11.20.5") && compact.contains("106"))
        assertTrue(full.contains("106.11.20.5") && full.contains("106"))

        // Leading 'v' / 'V' is normalized without doubling
        assertEquals(
            "v105.11.20.5b-1 (#105)",
            formatCompactVersionLabel("v105.11.20.5b-1", 105, isCompactWidth = true)
        )
        assertEquals(
            "v105.11.20.5b-1 (Build 105)",
            formatCompactVersionLabel("V105.11.20.5b-1", 105, isCompactWidth = false)
        )
    }
}
