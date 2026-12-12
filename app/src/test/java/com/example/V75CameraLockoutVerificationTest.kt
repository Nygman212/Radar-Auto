package com.example

import android.content.Context
import android.location.Location
import androidx.test.core.app.ApplicationProvider
import com.example.audio.AlertAudioManager
import com.example.audio.AlertToneSynthesizer
import com.example.db.AlertHistoryEntity
import com.example.db.AlertSource
import com.example.db.AutoMuteOrigin
import com.example.db.AutoMuteZoneEntity
import com.example.heatmap.AutoMuteIntelligenceEngine
import com.example.heatmap.HeatmapBackupCodec
import com.example.lockout.LockoutEngine
import com.example.lockout.LockoutStore
import com.example.state.AlertEncounter
import com.example.state.DetectorCapabilities
import com.example.state.GeoLockoutRule
import com.example.state.RadarAppState
import com.example.state.RadarBand
import com.example.state.RadarDirection
import com.example.state.RadarHudSettings
import com.example.state.TrafficCamera
import com.example.state.TrafficCameraType
import com.example.state.UnidenAlert
import com.example.service.TrafficCameraAlertEngine
import com.example.service.UnidenTelemetryCoordinator
import com.example.trip.TripSessionTracker
import com.example.uniden.UnidenR8BleManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class V75CameraLockoutVerificationTest {

    private lateinit var context: Context
    private val baseLat = 34.0520
    private val baseLng = -118.2500

    private fun makeLocation(
        lat: Double,
        lng: Double,
        bearing: Float? = 0f,
        speedMph: Double? = 40.0
    ): Location {
        return Location("gps").apply {
            latitude = lat
            longitude = lng
            if (bearing != null) {
                this.bearing = bearing
            }
            if (speedMph != null) {
                this.speed = (speedMph / 2.23693629).toFloat()
            }
        }
    }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        resetRadarAppState()
    }

    @After
    fun tearDown() {
        AlertToneSynthesizer.playbackRunnerForTest = null
        resetRadarAppState()
    }

    private fun resetRadarAppState() {
        RadarAppState.clearPendingMrcdCameraSuggestions()
        RadarAppState.updateActiveRadarAlert(null)
        RadarAppState.updateActiveCameraAlert(null)
        RadarAppState.updateRfIntelligence(0, false, null)
        RadarAppState.updateLocation(makeLocation(baseLat, baseLng, bearing = 0f, speedMph = 0.0))
        RadarAppState.updateSpeedLimitMph(null)
        RadarAppState.setR8Muted(false)
        RadarAppState.updateSettings(RadarHudSettings())
        RadarAppState.updateActiveDetectorCapabilities(DetectorCapabilities.UNIDEN_R8)
    }

    @Test
    fun `camera audio suppression honors radius, heading cone, under-5-mph fallback, and keeps quiet HUD display`() {
        val cam = TrafficCamera(
            id = "cam_sc_01",
            type = TrafficCameraType.SPEED_CAMERA,
            lat = baseLat,
            lng = baseLng,
            bearingDeg = 0.0,
            speedLimitMph = 35,
            roadName = "Figueroa St"
        )
        val lockoutRule = LockoutEngine.createCameraLinkedLockoutRule(
            camera = cam,
            band = RadarBand.MRCD,
            frequencyGhz = 24.10,
            radiusMeters = 150.0,
            suppressCameraCallout = true
        )!!
        val settings = RadarHudSettings(
            speedCameraAlertsEnabled = true,
            redLightCameraAlertsEnabled = true,
            autoLockoutsEnabled = true,
            lowSpeedQuietMph = 0,
            muteAllAlertsUnderSpeedLimit = false,
            speedThresholdSuppressionEnabled = false
        )

        // 1. Inside lookahead (~111m south of camera), approaching North within cone at 35 mph -> muted
        val approachingLoc = makeLocation(lat = baseLat - 0.0010, lng = baseLng, bearing = 8f, speedMph = 35.0)
        assertTrue(
            TrafficCameraAlertEngine.isCameraSuppressedByLockout(
                camera = cam,
                lockouts = listOf(lockoutRule),
                vehicleHeadingDeg = 8.0,
                speedMph = 35.0,
                lastValidHeadingDeg = 8.0
            )
        )
        assertTrue(
            AlertAudioManager.shouldSuppressCameraCallout(
                camera = cam,
                lockouts = listOf(lockoutRule),
                location = approachingLoc,
                speedMph = 35.0,
                speedLimitMph = 35,
                settings = settings,
                lastValidHeadingDeg = 8.0
            )
        )

        // Quiet HUD display remains active with isSuppressedByLockout = true
        val aheadAlert = TrafficCameraAlertEngine.findNearestAheadCamera(approachingLoc, listOf(cam), settings)
        assertNotNull(aheadAlert)
        val hudCameraAlert = aheadAlert!!.copy(
            isSuppressedByLockout = TrafficCameraAlertEngine.isCameraSuppressedByLockout(
                camera = aheadAlert.camera,
                lockouts = listOf(lockoutRule),
                vehicleHeadingDeg = approachingLoc.bearing.toDouble(),
                speedMph = 35.0,
                lastValidHeadingDeg = 8.0
            ),
            matchedLockoutId = lockoutRule.id
        )
        assertTrue(hudCameraAlert.isSuppressedByLockout)
        assertEquals(lockoutRule.id, hudCameraAlert.matchedLockoutId)

        // 2. Under 5 mph fallback: raw GPS bearing drifts to 180 deg / missing while stopped at light,
        //    but lastValidHeadingDeg = 5 deg keeps audio suppressed inside heading cone
        val slowDriftingLoc = makeLocation(lat = baseLat - 0.0010, lng = baseLng, bearing = 180f, speedMph = 3.0)
        assertTrue(
            TrafficCameraAlertEngine.isCameraSuppressedByLockout(
                camera = cam,
                lockouts = listOf(lockoutRule),
                vehicleHeadingDeg = 180.0,
                speedMph = 3.0,
                lastValidHeadingDeg = 5.0
            )
        )
        assertTrue(
            AlertAudioManager.shouldSuppressCameraCallout(
                camera = cam,
                lockouts = listOf(lockoutRule),
                location = slowDriftingLoc,
                speedMph = 3.0,
                speedLimitMph = 35,
                settings = settings,
                lastValidHeadingDeg = 5.0
            )
        )

        // 3. Outside heading cone (heading South 180 deg or cross-street East 90 deg at 35 mph) -> NOT suppressed
        val oppositeLoc = makeLocation(lat = baseLat - 0.0010, lng = baseLng, bearing = 180f, speedMph = 35.0)
        assertFalse(
            TrafficCameraAlertEngine.isCameraSuppressedByLockout(
                camera = cam,
                lockouts = listOf(lockoutRule),
                vehicleHeadingDeg = 180.0,
                speedMph = 35.0,
                lastValidHeadingDeg = 180.0
            )
        )
        assertFalse(
            AlertAudioManager.shouldSuppressCameraCallout(
                camera = cam,
                lockouts = listOf(lockoutRule),
                location = oppositeLoc,
                speedMph = 35.0,
                speedLimitMph = 35,
                settings = settings,
                lastValidHeadingDeg = 180.0
            )
        )
        assertFalse(
            TrafficCameraAlertEngine.isCameraSuppressedByLockout(
                camera = cam,
                lockouts = listOf(lockoutRule),
                vehicleHeadingDeg = 90.0,
                speedMph = 35.0,
                lastValidHeadingDeg = 90.0
            )
        )

        // 4. NaN radius/tolerance safety: still uses safe bounds and doesn't crash or silently drop
        val nanRule = lockoutRule.copy(radiusMeters = Double.NaN, headingToleranceDeg = Double.NaN)
        assertTrue(
            TrafficCameraAlertEngine.isCameraSuppressedByLockout(
                camera = cam,
                lockouts = listOf(nanRule),
                vehicleHeadingDeg = 0.0,
                speedMph = 35.0
            )
        )
    }

    @Test
    fun `two-step matcher prioritizes linkedCameraId first then spatial 100m floor and directional modes`() {
        val cam = TrafficCamera(
            id = "cam_rlc_priority",
            type = TrafficCameraType.RED_LIGHT_CAMERA,
            lat = baseLat,
            lng = baseLng,
            bearingDeg = 0.0,
            roadName = "Sunset Blvd"
        )
        // Closer spatial rule (10m away) without direct link
        val closerSpatialRule = GeoLockoutRule(
            id = "rule_spatial_closer",
            lat = baseLat + 0.00009,
            lng = baseLng,
            radiusMeters = 120.0,
            band = RadarBand.MRCD,
            bearingDeg = 0.0,
            matchHeading = true,
            enabled = true,
            suppressCameraCallout = true,
            linkedCameraId = null
        )
        // Farther rule (75m away) with explicit linkedCameraId -> Step A must win
        val directLinkedRule = GeoLockoutRule(
            id = "rule_direct_linked",
            lat = baseLat + 0.00068,
            lng = baseLng,
            radiusMeters = 120.0,
            band = RadarBand.MRCD,
            bearingDeg = 0.0,
            matchHeading = true,
            enabled = true,
            suppressCameraCallout = true,
            linkedCameraId = cam.id
        )

        val directWinner = LockoutEngine.findMatchingCameraLockout(
            camera = cam,
            lockouts = listOf(closerSpatialRule, directLinkedRule),
            vehicleHeadingDeg = 0.0,
            speedMph = 30.0
        )
        assertEquals("rule_direct_linked", directWinner?.id)

        // Step B spatial fallback: rule with small 50m radius at ~90m distance still matches due to 100m floor
        val ruleAt90m = GeoLockoutRule(
            id = "rule_90m",
            lat = baseLat + 0.00081, // ~90 m north
            lng = baseLng,
            radiusMeters = 50.0, // clamped & floored to max(50, 100) = 100 m
            band = RadarBand.K,
            bearingDeg = 0.0,
            matchHeading = true,
            enabled = true,
            suppressCameraCallout = true
        )
        val ruleAt125m = ruleAt90m.copy(id = "rule_125m", lat = baseLat + 0.00113) // ~125 m north

        assertEquals(
            "rule_90m",
            LockoutEngine.findMatchingCameraLockout(
                camera = cam,
                lockouts = listOf(ruleAt125m, ruleAt90m),
                vehicleHeadingDeg = 0.0,
                speedMph = 30.0
            )?.id
        )
        assertNull(
            LockoutEngine.findMatchingCameraLockout(
                camera = cam,
                lockouts = listOf(ruleAt125m),
                vehicleHeadingDeg = 0.0,
                speedMph = 30.0
            )
        )

        // Directional vs Bidirectional vs Omnidirectional fallback
        assertNull(
            LockoutEngine.findMatchingCameraLockout(
                camera = cam,
                lockouts = listOf(ruleAt90m),
                vehicleHeadingDeg = 180.0,
                speedMph = 30.0,
                headingMode = LockoutEngine.CameraHeadingMatchMode.DIRECTIONAL
            )
        )
        assertEquals(
            "rule_90m",
            LockoutEngine.findMatchingCameraLockout(
                camera = cam,
                lockouts = listOf(ruleAt90m),
                vehicleHeadingDeg = 180.0,
                speedMph = 30.0,
                headingMode = LockoutEngine.CameraHeadingMatchMode.BIDIRECTIONAL
            )?.id
        )
        assertNull(
            LockoutEngine.findMatchingCameraLockout(
                camera = cam,
                lockouts = listOf(ruleAt90m),
                vehicleHeadingDeg = 90.0,
                speedMph = 30.0,
                headingMode = LockoutEngine.CameraHeadingMatchMode.BIDIRECTIONAL
            )
        )
        assertEquals(
            "rule_90m",
            LockoutEngine.findMatchingCameraLockout(
                camera = cam,
                lockouts = listOf(ruleAt90m),
                vehicleHeadingDeg = 90.0,
                speedMph = 30.0,
                headingMode = LockoutEngine.CameraHeadingMatchMode.OMNIDIRECTIONAL
            )?.id
        )
    }

    @Test
    fun `MRCD and GATSO within 100m confirm existing lockouts and mute while new intersections gate behind pass-1 approval`() {
        val cam = TrafficCamera(
            id = "cam_mrcd_100m",
            type = TrafficCameraType.COMBINED,
            lat = baseLat,
            lng = baseLng,
            bearingDeg = 0.0,
            speedLimitMph = 40,
            roadName = "Wilshire Blvd"
        )
        // Within 100m (~55m north of camera)
        val encounterLat = baseLat + 0.00050
        val encounterLng = baseLng

        // Case A: Existing MRCD intersection lockout gets mrcdConfirmed = true & linkedCameraId attached
        val existingRule = GeoLockoutRule(
            id = "existing_mrcd_zone",
            lat = baseLat + 0.0002,
            lng = baseLng,
            radiusMeters = 140.0,
            band = RadarBand.MRCD,
            frequencyGhz = 24.10,
            bearingDeg = 0.0,
            matchHeading = true,
            roadName = "Wilshire Blvd",
            passCount = 1,
            enabled = true,
            mrcdConfirmed = false,
            linkedCameraId = null
        )
        val existingZone = AutoMuteZoneEntity.fromGeoLockoutRule(existingRule, AutoMuteOrigin.MANUAL_HEATMAP)

        listOf(RadarBand.MRCD to 24.10, RadarBand.GATSO to 24.12).forEach { (band, freq) ->
            val enc = AlertEncounter(
                id = "enc_${band.name}",
                lat = encounterLat,
                lng = encounterLng,
                bearingDeg = 3.0,
                roadName = "Wilshire Blvd",
                band = band,
                frequencyGhz = freq,
                peakBars = 6,
                direction = RadarDirection.FRONT,
                speedMph = 35.0
            )
            val result = AutoMuteIntelligenceEngine.evaluateMrcdCameraConfirmation(
                encounter = enc,
                cachedCameras = listOf(cam),
                existingLockouts = listOf(existingRule),
                existingZones = listOf(existingZone)
            )
            assertTrue("${band.name} encounter should be flagged mrcdConfirmed", result.encounter.mrcdConfirmed)
            assertEquals(cam.id, result.encounter.linkedCameraId)
            assertNotNull(result.updatedLockout)
            assertTrue(result.updatedLockout!!.mrcdConfirmed)
            assertEquals(cam.id, result.updatedLockout!!.linkedCameraId)
            assertEquals(2, result.updatedLockout!!.passCount)
            assertNotNull(result.updatedZone)
            assertTrue(result.updatedZone!!.mrcdConfirmed)
            assertEquals(cam.id, result.updatedZone!!.linkedCameraId)
            assertFalse(result.requiresUserApproval)
            assertNull(result.fastTrackSuggestion)
        }

        // Case B: Brand-new intersection surfaces pass-1 approval suggestion without silent auto-muting
        val brandNewMrcdEncounter = AlertEncounter(
            id = "enc_new_mrcd",
            lat = encounterLat,
            lng = encounterLng,
            bearingDeg = 2.0,
            roadName = "Wilshire Blvd",
            band = RadarBand.MRCD,
            frequencyGhz = 24.10,
            peakBars = 6,
            direction = RadarDirection.FRONT,
            speedMph = 38.0
        )
        val newIntersectionResult = AutoMuteIntelligenceEngine.evaluateMrcdCameraConfirmation(
            encounter = brandNewMrcdEncounter,
            cachedCameras = listOf(cam),
            existingLockouts = emptyList(),
            existingZones = emptyList()
        )
        assertTrue(newIntersectionResult.encounter.mrcdConfirmed)
        assertEquals(cam.id, newIntersectionResult.encounter.linkedCameraId)
        assertNull(newIntersectionResult.updatedLockout)
        assertNull(newIntersectionResult.updatedZone)
        assertTrue(newIntersectionResult.requiresUserApproval)
        val suggestion = newIntersectionResult.fastTrackSuggestion
        assertNotNull(suggestion)
        assertTrue(suggestion!!.mrcdConfirmed)
        assertEquals(cam.id, suggestion.linkedCameraId)
        assertEquals(1, suggestion.distinctPasses)

        // Verify live coordinator behavior: confirmed lockout mutes (MUTED · LOCKOUT),
        // while brand-new intersection queues suggestion in pendingMrcdCameraSuggestions & stays UNMUTED
        AlertToneSynthesizer.playbackRunnerForTest = { _, _, onDone -> onDone() }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val bleManager = UnidenR8BleManager(context, scope, onAlertReceived = {}, onMuteStateUpdated = {})
        val audioManager = AlertAudioManager(context)
        RadarAppState.updateLocation(makeLocation(encounterLat, encounterLng, bearing = 0f, speedMph = 38.0))
        RadarAppState.updateSettings(
            RadarHudSettings(
                autoLockoutsEnabled = true,
                lowSpeedQuietMph = 0,
                bsmFilterEnabled = false,
                silentLowLevelAlerts = false,
                autoAiR8ThreatSummary = false
            )
        )

        val unconfirmedCoordinator = UnidenTelemetryCoordinator(
            context = context,
            scope = scope,
            bleManager = bleManager,
            audioManager = audioManager,
            tripTracker = TripSessionTracker(),
            onEvaluateLiveMrcdCameraConfirmation = { alert, _, _ ->
                // Simulate service finding brand-new camera intersection -> queue suggestion, return null
                RadarAppState.upsertPendingMrcdCameraSuggestion(suggestion)
                null
            }
        )
        try {
            val gatsoAlert = UnidenAlert(
                id = "live_gatso_new",
                band = RadarBand.GATSO,
                frequencyGhz = 24.12,
                signalBars = 6,
                direction = RadarDirection.FRONT,
                isMuted = false
            )
            unconfirmedCoordinator.handleAlert(
                alert = gatsoAlert,
                cachedAutoMuteZones = emptyList(),
                cachedLockoutRules = emptyList(),
                nowMs = 100_000L
            ) {}
            assertEquals(1, RadarAppState.pendingMrcdCameraSuggestions.value.size)
            assertEquals(suggestion.id, RadarAppState.pendingMrcdCameraSuggestions.value.first().id)
            assertFalse(
                "Pass-1 new intersection must NOT silently auto-mute",
                RadarAppState.activeRadarAlert.value?.isMuted == true
            )

            // Now approve suggestion -> confirm existing lockout mutes & tags MUTED · LOCKOUT
            val acceptedZone = AutoMuteIntelligenceEngine.createZoneFromSuggestion(suggestion)
            assertTrue(acceptedZone.mrcdConfirmed)
            assertEquals(cam.id, acceptedZone.linkedCameraId)
            assertTrue(acceptedZone.suppressCameraCallout)
            RadarAppState.removePendingMrcdCameraSuggestion(suggestion.id)

            val confirmedCoordinator = UnidenTelemetryCoordinator(
                context = context,
                scope = scope,
                bleManager = bleManager,
                audioManager = audioManager,
                tripTracker = TripSessionTracker(),
                onEvaluateLiveMrcdCameraConfirmation = { _, _, _ ->
                    AutoMuteIntelligenceEngine.evaluateMrcdCameraConfirmation(
                        encounter = brandNewMrcdEncounter,
                        cachedCameras = listOf(cam),
                        existingLockouts = listOf(acceptedZone.toGeoLockoutRule()!!),
                        existingZones = listOf(acceptedZone)
                    ).updatedLockout
                }
            )
            confirmedCoordinator.handleAlert(
                alert = UnidenAlert(
                    id = "live_mrcd_confirmed",
                    band = RadarBand.MRCD,
                    frequencyGhz = 24.10,
                    signalBars = 6,
                    direction = RadarDirection.FRONT,
                    isMuted = false
                ),
                cachedAutoMuteZones = listOf(acceptedZone),
                cachedLockoutRules = listOf(acceptedZone.toGeoLockoutRule()!!),
                nowMs = 110_000L
            ) {}
            assertTrue(RadarAppState.activeRadarAlert.value?.isMuted == true)
            val reason = RadarAppState.activeAlertSuppressionReason.value.orEmpty()
            assertTrue("Expected GPS Lockout reason, got: $reason", reason.contains("GPS Lockout"))
            assertTrue("Expected MRCD Confirmed tag, got: $reason", reason.contains("MRCD Confirmed"))
            val resolvedMute = com.example.state.RadarMuteReason.resolve(
                rawReason = reason,
                isLockedOut = true
            )
            assertEquals("MUTED · LOCKOUT", resolvedMute?.badgeLabel)
            confirmedCoordinator.cancelJobs()
        } finally {
            unconfirmedCoordinator.cancelJobs()
            audioManager.shutdown()
            scope.cancel()
        }
    }

    @Test
    fun `Ka, Laser, and POP bands are strictly protected even directly on top of a locked-out camera pin`() {
        val cam = TrafficCamera(
            id = "cam_protected_test",
            type = TrafficCameraType.COMBINED,
            lat = baseLat,
            lng = baseLng,
            bearingDeg = 0.0,
            roadName = "Olympic Blvd"
        )
        val settings = RadarHudSettings(
            autoLockoutsEnabled = true,
            lowSpeedQuietMph = 15,
            quietBelowSpeedLimit = true,
            bsmFilterEnabled = false,
            silentLowLevelAlerts = false,
            autoAiR8ThreatSummary = false
        )
        val loc = makeLocation(baseLat, baseLng, bearing = 0f, speedMph = 10.0)
        RadarAppState.updateLocation(loc)
        RadarAppState.updateSpeedLimitMph(35)
        RadarAppState.updateSettings(settings)

        AlertToneSynthesizer.playbackRunnerForTest = { _, _, onDone -> onDone() }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val bleManager = UnidenR8BleManager(context, scope, onAlertReceived = {}, onMuteStateUpdated = {})
        val audioManager = AlertAudioManager(context)
        val coordinator = UnidenTelemetryCoordinator(context, scope, bleManager, audioManager, TripSessionTracker())

        try {
            listOf(
                RadarBand.KA to 34.700,
                RadarBand.LASER to null,
                RadarBand.POP to 33.800
            ).forEachIndexed { idx, (band, freq) ->
                assertTrue(AutoMuteIntelligenceEngine.isRadarBandProtected(band))
                assertNull(LockoutEngine.createCameraLinkedLockoutRule(cam, band = band, frequencyGhz = freq))

                // Poisoned rule/zone right on top of the camera
                val poisonedRule = GeoLockoutRule(
                    id = "poison_${band.name}",
                    lat = baseLat,
                    lng = baseLng,
                    radiusMeters = 250.0,
                    band = band,
                    frequencyGhz = freq,
                    bearingDeg = 0.0,
                    matchHeading = true,
                    enabled = true,
                    linkedCameraId = cam.id,
                    mrcdConfirmed = true,
                    suppressCameraCallout = true
                )
                val poisonedZone = AutoMuteZoneEntity(
                    id = poisonedRule.id,
                    source = AlertSource.RADAR.name,
                    lat = baseLat,
                    lng = baseLng,
                    radiusMeters = 250.0,
                    radarBand = band.name,
                    frequencyGhz = freq,
                    bearingDeg = 0.0,
                    matchHeading = true,
                    enabled = true,
                    linkedCameraId = cam.id,
                    mrcdConfirmed = true,
                    suppressCameraCallout = true
                )

                val alert = UnidenAlert(
                    id = "protected_${band.name}",
                    band = band,
                    frequencyGhz = freq,
                    signalBars = 6,
                    direction = RadarDirection.FRONT,
                    isMuted = false
                )
                assertNull(LockoutEngine.findMatchingLockout(alert, loc, listOf(poisonedRule)))
                assertFalse(
                    LockoutEngine.evaluateSuppression(
                        alert = alert,
                        location = loc,
                        speedMph = 10.0,
                        speedLimitMph = 35,
                        settings = settings,
                        lockouts = listOf(poisonedRule)
                    ).shouldMuteAudio
                )
                assertNull(AutoMuteIntelligenceEngine.findMatchingRadarMuteZone(alert, loc, listOf(poisonedZone)))
                assertNull(LockoutEngine.findExistingLockoutForMrcdCamera(cam, listOf(poisonedRule), vehicleHeadingDeg = 0.0))

                val confirmRes = AutoMuteIntelligenceEngine.evaluateMrcdCameraConfirmation(
                    encounter = AlertEncounter(
                        id = "enc_protected_${band.name}",
                        lat = baseLat,
                        lng = baseLng,
                        bearingDeg = 0.0,
                        band = band,
                        frequencyGhz = freq,
                        peakBars = 6
                    ),
                    cachedCameras = listOf(cam),
                    existingLockouts = listOf(poisonedRule),
                    existingZones = listOf(poisonedZone)
                )
                assertNull(confirmRes.matchedCamera)
                assertNull(confirmRes.updatedLockout)
                assertNull(confirmRes.fastTrackSuggestion)
                assertFalse(confirmRes.requiresUserApproval)

                coordinator.handleAlert(
                    alert = alert,
                    cachedAutoMuteZones = listOf(poisonedZone),
                    cachedLockoutRules = listOf(poisonedRule),
                    nowMs = 200_000L + idx * 10_000L
                ) {}
                assertFalse(
                    "${band.name} must NEVER be muted by camera pin or geofence lockout",
                    RadarAppState.activeRadarAlert.value?.isMuted == true
                )
                assertFalse(
                    "${band.name} must NEVER emit a GPS Lockout suppression reason",
                    RadarAppState.activeAlertSuppressionReason.value.orEmpty().contains("Lockout", ignoreCase = true)
                )
            }
            assertTrue(RadarAppState.pendingMrcdCameraSuggestions.value.isEmpty())
        } finally {
            coordinator.cancelJobs()
            audioManager.shutdown()
            scope.cancel()
        }
    }

    @Test
    fun `LockoutStore and HeatmapBackupCodec round-trip suppressCameraCallout, linkedCameraId, and mrcdConfirmed`() {
        val ruleSuppressTrue = GeoLockoutRule(
            id = "rule_true",
            lat = baseLat,
            lng = baseLng,
            radiusMeters = 150.0,
            band = RadarBand.MRCD,
            frequencyGhz = 24.10,
            bearingDeg = 90.0,
            matchHeading = true,
            roadName = "Santa Monica Blvd",
            passCount = 3,
            enabled = true,
            createdAtMs = 1_700_000_000_000L,
            suppressCameraCallout = true,
            linkedCameraId = "cam_sm_01",
            mrcdConfirmed = true
        )
        val ruleSuppressFalse = GeoLockoutRule(
            id = "rule_false",
            lat = baseLat + 0.01,
            lng = baseLng + 0.01,
            radiusMeters = 120.0,
            band = RadarBand.K,
            frequencyGhz = 24.15,
            bearingDeg = 180.0,
            matchHeading = true,
            roadName = "La Brea Ave",
            passCount = 1,
            enabled = true,
            createdAtMs = 1_700_000_001_000L,
            suppressCameraCallout = false,
            linkedCameraId = "cam_lb_02",
            mrcdConfirmed = false
        )

        val serialized = LockoutStore.serializeRules(listOf(ruleSuppressTrue, ruleSuppressFalse))
        val deserialized = LockoutStore.deserializeRules(serialized)
        assertEquals(2, deserialized.size)

        assertTrue(deserialized[0].suppressCameraCallout)
        assertEquals("cam_sm_01", deserialized[0].linkedCameraId)
        assertTrue(deserialized[0].mrcdConfirmed)

        assertFalse(deserialized[1].suppressCameraCallout)
        assertEquals("cam_lb_02", deserialized[1].linkedCameraId)
        assertFalse(deserialized[1].mrcdConfirmed)

        // HeatmapBackupCodec round-trip (AlertHistoryEntity + AutoMuteZoneEntity + toGeoLockoutRule)
        val zone1 = AutoMuteZoneEntity.fromGeoLockoutRule(ruleSuppressTrue, AutoMuteOrigin.SUGGESTION_ACCEPTED)
        val zone2 = AutoMuteZoneEntity.fromGeoLockoutRule(ruleSuppressFalse, AutoMuteOrigin.LIVE_LOCKOUT)
        val history = AlertHistoryEntity.fromAlertEncounter(
            AlertEncounter(
                id = "hist_mrcd_1",
                lat = baseLat,
                lng = baseLng,
                bearingDeg = 90.0,
                roadName = "Santa Monica Blvd",
                band = RadarBand.MRCD,
                frequencyGhz = 24.10,
                peakBars = 7,
                startedAtMs = 1_700_000_000_000L,
                endedAtMs = 1_700_000_005_000L,
                linkedCameraId = "cam_sm_01",
                mrcdConfirmed = true
            )
        )

        val backupJson = HeatmapBackupCodec.encodeBackup(
            alerts = listOf(history),
            zones = listOf(zone1, zone2),
            rejected = emptyList(),
            exportedAtMs = 1_700_000_010_000L
        )
        val decodedPayload = HeatmapBackupCodec.decodeBackup(backupJson).getOrThrow()

        assertEquals(1, decodedPayload.alerts.size)
        val restoredAlert = decodedPayload.alerts.first().toEntity()
        assertEquals("cam_sm_01", restoredAlert.linkedCameraId)
        assertTrue(restoredAlert.mrcdConfirmed)
        val restoredEncounter = restoredAlert.toAlertEncounter()!!
        assertEquals("cam_sm_01", restoredEncounter.linkedCameraId)
        assertTrue(restoredEncounter.mrcdConfirmed)

        assertEquals(2, decodedPayload.autoMuteZones.size)
        val restoredZone1 = decodedPayload.autoMuteZones[0].toEntity()
        val restoredZone2 = decodedPayload.autoMuteZones[1].toEntity()

        assertTrue(restoredZone1.suppressCameraCallout)
        assertEquals("cam_sm_01", restoredZone1.linkedCameraId)
        assertTrue(restoredZone1.mrcdConfirmed)
        val restoredRule1 = restoredZone1.toGeoLockoutRule()!!
        assertTrue(restoredRule1.suppressCameraCallout)
        assertEquals("cam_sm_01", restoredRule1.linkedCameraId)
        assertTrue(restoredRule1.mrcdConfirmed)

        assertFalse(restoredZone2.suppressCameraCallout)
        assertEquals("cam_lb_02", restoredZone2.linkedCameraId)
        assertFalse(restoredZone2.mrcdConfirmed)
        val restoredRule2 = restoredZone2.toGeoLockoutRule()!!
        assertFalse(restoredRule2.suppressCameraCallout)
        assertEquals("cam_lb_02", restoredRule2.linkedCameraId)
        assertFalse(restoredRule2.mrcdConfirmed)
    }
}
