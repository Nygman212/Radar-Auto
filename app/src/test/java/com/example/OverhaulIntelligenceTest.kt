package com.example

import android.content.Context
import android.location.Location
import androidx.test.core.app.ApplicationProvider
import com.example.audio.AlertAudioManager
import com.example.audio.AlertTonePattern
import com.example.audio.AlertToneSynthesizer
import com.example.auto.RadarNavScreen
import com.example.heatmap.EnforcementRiskEngine
import com.example.overlays.AircraftOrbitTracker
import com.example.overlays.MapOverlaysRepository
import com.example.service.AdaptivePollingPolicy
import com.example.service.RadarForegroundService
import com.example.service.UnidenTelemetryCoordinator
import com.example.state.AircraftTarget
import com.example.state.AverageSpeedZoneState
import com.example.state.GeoLockoutRule
import com.example.state.HeatMapCluster
import com.example.state.LatLngPoint
import com.example.state.PollingTier
import com.example.state.R8TelemetryRecord
import com.example.state.RadarAppState
import com.example.state.RadarBand
import com.example.state.RadarDirection
import com.example.state.RadarHudSettings
import com.example.state.RiskTier
import com.example.state.RoadAlert
import com.example.state.SabreAlertType
import com.example.state.SettingsStore
import com.example.state.TrafficIncident
import com.example.state.TrafficIncidentCategory
import com.example.state.UnidenAlert
import com.example.state.UnidenSensitivityMode
import com.example.trip.AverageSpeedZoneTracker
import com.example.trip.TripSessionTracker
import com.example.uniden.BsmFilterAndModeController
import com.example.uniden.UnidenR8BleManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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
class OverhaulIntelligenceTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        RadarAppState.resetSessionLifecycleForTest()
        RadarAppState.updateSettings(RadarHudSettings())
    }

    @After
    fun tearDown() {
        AlertToneSynthesizer.playbackRunnerForTest = null
        AlertToneSynthesizer.stopActiveTone()
        RadarAppState.onSetR8SensitivityModeRequested = null
        RadarAppState.onToggleAverageSpeedSimulatorRequested = null
        RadarAppState.clearR8CommandFeedback()
        RadarAppState.resetSessionLifecycleForTest()
        RadarAppState.updateSettings(RadarHudSettings())
    }

    @Test
    fun `AlertToneSynthesizer generates distinct bounded PCM waveforms and concise TTS formatting`() {
        val patterns = AlertTonePattern.entries
        val generated = patterns.associateWith { AlertToneSynthesizer.generateTonePcm(it, signalBars = 6) }

        generated.forEach { (pattern, samples) ->
            assertTrue("${pattern.name} must produce non-empty PCM samples", samples.isNotEmpty())
            assertTrue(
                "${pattern.name} must contain non-zero audible signal",
                samples.any { it.toInt() != 0 }
            )
            assertTrue(
                "${pattern.name} samples must stay within 16-bit PCM bounds",
                samples.all { it >= Short.MIN_VALUE && it <= Short.MAX_VALUE }
            )
        }

        // Ka, K, Laser, and Instant-On must have distinct tone mappings & distinct waveforms
        assertEquals(AlertTonePattern.KA_DOUBLE_CHIRP, AlertToneSynthesizer.patternForRadar(RadarBand.KA, false))
        assertEquals(AlertTonePattern.K_SOFT_PIP, AlertToneSynthesizer.patternForRadar(RadarBand.K, false))
        assertEquals(AlertTonePattern.LASER_SIREN_WARBLE, AlertToneSynthesizer.patternForRadar(RadarBand.LASER, false))
        assertEquals(AlertTonePattern.INSTANT_ON_URGENT, AlertToneSynthesizer.patternForRadar(RadarBand.KA, true))

        assertNotEquals(
            generated.getValue(AlertTonePattern.KA_DOUBLE_CHIRP).toList(),
            generated.getValue(AlertTonePattern.K_SOFT_PIP).toList()
        )
        assertNotEquals(
            generated.getValue(AlertTonePattern.LASER_SIREN_WARBLE).toList(),
            generated.getValue(AlertTonePattern.INSTANT_ON_URGENT).toList()
        )

        // Concise TTS stays crisp when paired after a band tone
        val kaAlert = UnidenAlert("ka_1", RadarBand.KA, 34.712, signalBars = 6, direction = RadarDirection.FRONT, isMuted = false)
        assertEquals("K A, 34.7, ahead", AlertAudioManager.formatRadarSpeech(kaAlert, concise = true))

        val laserAlert = UnidenAlert("la_1", RadarBand.LASER, null, signalBars = 8, direction = RadarDirection.REAR, isMuted = false)
        assertEquals("Laser, behind", AlertAudioManager.formatRadarSpeech(laserAlert, concise = true))

        // Geiger ramp accelerates cleanly as signal bars climb 1 -> 8
        assertTrue(AlertAudioManager.geigerIntervalMs(1) > AlertAudioManager.geigerIntervalMs(5))
        assertTrue(AlertAudioManager.geigerIntervalMs(5) > AlertAudioManager.geigerIntervalMs(8))
        assertEquals(275L, AlertAudioManager.geigerIntervalMs(8))
    }

    @Test
    fun `EnforcementRiskEngine computes bounded 0-100 risk score and segments route by threat`() {
        val nowMs = 1_710_000_000_000L
        val carPt = LatLngPoint(34.0500, -118.2500)
        val cluster = HeatMapCluster(
            id = "c1",
            centerLat = 34.0520,
            centerLng = -118.2500,
            roadName = "I-5",
            encounterCount = 5,
            threatScore = 6.0,
            dominantBand = RadarBand.KA,
            dominantFrequencyGhz = 34.71,
            dominantTags = emptyList(),
            peakHoursSummary = "8am-10am",
            latestAiExplanation = null,
            encounters = emptyList()
        )
        val policeAlert = RoadAlert(
            id = "sabre_p1",
            type = SabreAlertType.POLICE,
            label = "Police",
            description = "Motorcycle patrol",
            lat = 34.0540,
            lng = -118.2500,
            timestampSec = nowMs / 1000L,
            distanceMiles = 0.4,
            lateralMeters = 5.0,
            roadName = "I-5"
        )
        val activeKa = UnidenAlert("r8_1", RadarBand.KA, 34.71, signalBars = 6, direction = RadarDirection.FRONT, isMuted = false)
        val lePlane = AircraftTarget(
            icao24 = "a12345",
            callsign = "CHP12",
            lat = 34.0510,
            lng = -118.2510,
            altitudeFeet = 1800,
            speedKnots = 85,
            headingDeg = 90.0,
            isLikelyLawEnforcementOrbit = true,
            orbitDetected = true
        )

        val criticalRisk = EnforcementRiskEngine.computeRiskState(
            carPoint = carPt,
            clusters = listOf(cluster),
            aheadAlerts = listOf(policeAlert),
            activeRadar = activeKa,
            recentR8Telemetry = listOf(R8TelemetryRecord(activeKa, speedMph = 70.0, recordedAtMs = nowMs - 2_000L)),
            aircraftTargets = listOf(lePlane),
            nowMs = nowMs
        )
        assertTrue("Composite critical score must be in 80..100, got ${criticalRisk.score}", criticalRisk.score in 80..100)
        assertEquals(RiskTier.CRITICAL, criticalRisk.tier)
        assertTrue(criticalRisk.factors.isNotEmpty())
        assertEquals(20, criticalRisk.radarPoints)
        assertEquals(20, criticalRisk.aircraftPoints)

        val clearRisk = EnforcementRiskEngine.computeRiskState(
            carPoint = carPt,
            clusters = emptyList(),
            aheadAlerts = emptyList(),
            activeRadar = null,
            recentR8Telemetry = emptyList(),
            aircraftTargets = emptyList(),
            nowMs = nowMs
        )
        assertEquals(0, clearRisk.score)
        assertEquals(RiskTier.LOW, clearRisk.tier)

        // Route segmentation creates ~420m threat-colored chunks with POLICE near midpoint -> CRITICAL
        val route = listOf(
            LatLngPoint(34.0500, -118.2500),
            LatLngPoint(34.0540, -118.2500),
            LatLngPoint(34.0580, -118.2500),
            LatLngPoint(34.0630, -118.2500)
        )
        val segments = EnforcementRiskEngine.segmentRouteByRisk(
            routePoints = route,
            clusters = listOf(cluster),
            alertsAhead = listOf(policeAlert),
            trafficIncidents = listOf(
                TrafficIncident(
                    id = "inc1",
                    category = TrafficIncidentCategory.ACCIDENT,
                    description = "Crash right lane",
                    roadNumber = "I-5",
                    lat = 34.0600,
                    lng = -118.2500,
                    magnitude = 3
                )
            )
        )
        assertTrue("Expected multi-segment route risk output", segments.size >= 2)
        assertTrue(segments.any { it.riskTier == RiskTier.CRITICAL })
        assertTrue(segments.any { it.riskTier == RiskTier.MODERATE || it.riskTier == RiskTier.HIGH || it.riskTier == RiskTier.CRITICAL })
    }

    @Test
    fun `MapOverlaysRepository parses airplanes_live v2 and AircraftOrbitTracker flags LE and circling tracks`() {
        val sampleJson = """
            {
              "ac": [
                {
                  "hex": "a90b12",
                  "flight": "SHERIFF1",
                  "r": "N911SO",
                  "t": "H125",
                  "lat": 34.0522,
                  "lon": -118.2437,
                  "alt_baro": 1650,
                  "gs": 72.4,
                  "track": 90.0,
                  "dbFlags": 2
                },
                {
                  "hex": "abc999",
                  "flight": "UAL442",
                  "r": "N812UA",
                  "t": "B738",
                  "lat": 34.1200,
                  "lon": -118.3000,
                  "alt_baro": 28500,
                  "gs": 440.0,
                  "track": 275.0,
                  "dbFlags": 0
                },
                {
                  "hex": "ground1",
                  "flight": "GND",
                  "lat": 34.01,
                  "lon": -118.20,
                  "alt_baro": "ground",
                  "gs": 5.0
                }
              ]
            }
        """.trimIndent()

        val parsed = MapOverlaysRepository.parseAirplanesLiveJson(sampleJson)
        assertEquals("Ground targets should be filtered out", 2, parsed.size)
        val leRaw = parsed.first()
        assertEquals("airplanes.live", leRaw.feedSource)
        assertEquals(2, leRaw.dbFlags)
        assertEquals("H125", leRaw.aircraftType)

        // Feed rotating headings across 30s -> cumulative turn >= 180 deg triggers orbitDetected
        val tracker = AircraftOrbitTracker()
        val headings = listOf(0.0, 90.0, 180.0, 270.0)
        var evaluated: List<AircraftTarget> = emptyList()
        headings.forEachIndexed { idx, h ->
            evaluated = tracker.enrichAndEvaluate(
                rawTargets = listOf(
                    leRaw.copy(headingDeg = h),
                    parsed[1].copy(headingDeg = 275.0)
                ),
                nowMs = 1_000_000L + idx * 10_000L
            )
        }
        val patrol = evaluated.first { it.icao24 == "a90b12" }
        val airliner = evaluated.first { it.icao24 == "abc999" }

        assertTrue("Cumulative turn >= 270 deg must trigger orbitDetected", patrol.orbitDetected)
        assertTrue(patrol.cumulativeTurnDeg >= 260.0)
        assertTrue(patrol.isLikelyLawEnforcementOrbit)
        assertNotNull(patrol.lawEnforcementMatchReason)

        assertFalse("High-altitude straight-flying airliner must NOT flag LE", airliner.isLikelyLawEnforcementOrbit)
        assertFalse(airliner.orbitDetected)
    }

    @Test
    fun `BsmFilterAndModeController suppresses moving 24_15 K-band BSM while protecting Ka and enforcing speed hysteresis`() {
        val controller = BsmFilterAndModeController()
        val settings = RadarHudSettings(
            bsmFilterEnabled = true,
            autoR8ModeEnabled = true,
            cityMaxMph = 35,
            highwayMinMph = 55
        )
        val baseMs = 5_000_000L

        // Moving at 55 mph across 400m with steady 3-bar K 24.15 GHz -> should classify as BSM
        val loc1 = Location("gps").apply { latitude = 34.0500; longitude = -118.2500; speed = 25f }
        val loc2 = Location("gps").apply { latitude = 34.0540; longitude = -118.2500; speed = 25f } // ~444m north
        val kBsm = UnidenAlert("k1", RadarBand.K, 24.152, signalBars = 3, direction = RadarDirection.SIDE, isMuted = false)

        val firstEval = controller.evaluateBsm(kBsm, loc1, speedMph = 55.0, settings = settings, sabreAlerts = emptyList(), nowMs = baseMs)
        assertFalse("Initial K packet shouldn't suppress before co-movement verified", firstEval.isLikelyBsm)

        val secondEval = controller.evaluateBsm(kBsm, loc2, speedMph = 55.0, settings = settings, sabreAlerts = emptyList(), nowMs = baseMs + 4_000L)
        assertTrue("Persistent moving K 24.152 GHz across >250m should be flagged as BSM", secondEval.isLikelyBsm)
        assertTrue(secondEval.shouldSuppressAudio)
        assertTrue(controller.totalBsmFilteredCount >= 1)

        // Ka-band alert is NEVER suppressed by BSM filter even in identical geometry
        val kaAlert = UnidenAlert("ka1", RadarBand.KA, 34.712, signalBars = 3, direction = RadarDirection.SIDE, isMuted = false)
        val kaEval = controller.evaluateBsm(kaAlert, loc2, speedMph = 55.0, settings = settings, sabreAlerts = emptyList(), nowMs = baseMs + 5_000L)
        assertFalse(kaEval.isLikelyBsm)
        assertFalse(kaEval.shouldSuppressAudio)

        // Speed-based R8 mode hysteresis & 15s cooldown: AUTO -> CITY below 31 mph (35 - 4)
        assertNull("33 mph is within hysteresis band (35 - 4)", controller.evaluateAutoModeSwitch(33.0, settings, nowMs = baseMs))
        assertEquals(UnidenSensitivityMode.CITY, controller.evaluateAutoModeSwitch(28.0, settings, nowMs = baseMs))

        // Within 15s cooldown, even jumping to 70 mph must wait
        assertNull("Must respect 15s switch cooldown", controller.evaluateAutoModeSwitch(70.0, settings, nowMs = baseMs + 5_000L))

        // After 15s cooldown, >= 59 mph switches directly to HIGHWAY
        assertEquals(UnidenSensitivityMode.HIGHWAY, controller.evaluateAutoModeSwitch(62.0, settings, nowMs = baseMs + 16_000L))
    }

    @Test
    fun `AverageSpeedZoneTracker calculates live zone average, recommended exit speed, and simulator state`() {
        val tracker = AverageSpeedZoneTracker()
        val loc = Location("gps").apply { latitude = 34.0500; longitude = -118.2500; speed = 25f }

        val simStart = tracker.toggleSimulator(loc, postedLimitMph = 55, nowMs = 100_000L)
        assertTrue(simStart.active)
        assertTrue(simStart.isSimulated)
        assertTrue("Simulated initial pace (~65.5 mph) should exceed 55 mph limit", simStart.isOverLimit)
        assertNotNull(simStart.recommendedExitSpeedMph)
        assertTrue("Recommended exit speed (${simStart.recommendedExitSpeedMph}) must be <= limit (55)", simStart.recommendedExitSpeedMph!! <= 55.0)
        assertTrue(simStart.distanceRemainingMiles > 1.0)

        // Toggle again stops simulated zone
        val simStop = tracker.toggleSimulator(loc, postedLimitMph = 55, nowMs = 102_000L)
        assertFalse(simStop.active)
    }

    @Test
    fun `AdaptivePollingPolicy enters PARKED after 45s stopped and saves calls`() {
        val policy = AdaptivePollingPolicy()
        val settings = RadarHudSettings(sabrePollingIntervalSec = 20, adaptivePollingEnabled = true)

        val hwy = policy.onSpeedSample(speedMph = 68.0, settings = settings, nowMs = 1_000L)
        assertEquals(PollingTier.HIGHWAY, hwy.tier)
        assertEquals(15, hwy.sabreIntervalSec)

        // Slow to < 2 mph -> still CITY until 45s elapses
        val justStopped = policy.onSpeedSample(speedMph = 0.5, settings = settings, nowMs = 10_000L)
        assertEquals(PollingTier.CITY, justStopped.tier)

        val parked = policy.onSpeedSample(speedMph = 0.0, settings = settings, nowMs = 56_000L)
        assertEquals(PollingTier.PARKED, parked.tier)
        assertEquals(120, parked.sabreIntervalSec)
        assertEquals(0, parked.speedLimitIntervalSec)

        assertEquals(2, policy.recordSkippedPoll(2))
    }

    @Test
    fun `SettingsStore persists and restores all new overhaul configuration toggles`() = runBlocking {
        val store = SettingsStore(context)
        val custom = RadarHudSettings(
            alertTonesEnabled = false,
            geigerTicksEnabled = false,
            bsmFilterEnabled = false,
            autoR8ModeEnabled = true,
            cityMaxMph = 30,
            highwayMinMph = 60,
            adaptivePollingEnabled = false,
            riskScoreEnabled = false,
            averageSpeedZonesEnabled = false
        )
        store.saveSettings(custom)
        val restored = store.settingsFlow.first()

        assertFalse(restored.alertTonesEnabled)
        assertFalse(restored.geigerTicksEnabled)
        assertFalse(restored.bsmFilterEnabled)
        assertTrue(restored.autoR8ModeEnabled)
        assertEquals(30, restored.cityMaxMph)
        assertEquals(60, restored.highwayMinMph)
        assertFalse(restored.adaptivePollingEnabled)
        assertFalse(restored.riskScoreEnabled)
        assertFalse(restored.averageSpeedZonesEnabled)

        // Restore clean defaults
        store.saveSettings(RadarHudSettings())
    }

    @Test
    fun `UnidenTelemetryCoordinator enforces saved GPS lockouts on K-band while protecting Ka-band`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val audioManager = AlertAudioManager(context)
        val bleManager = UnidenR8BleManager(context, scope, onAlertReceived = {}, onMuteStateUpdated = {})
        val coordinator = UnidenTelemetryCoordinator(context, scope, bleManager, audioManager, TripSessionTracker())
        AlertToneSynthesizer.playbackRunnerForTest = { _, _, onDone -> onDone() }
        try {
            val loc = Location("gps").apply {
                latitude = 34.0522
                longitude = -118.2437
                speed = 20f // ~44.7 mph (above low-speed quiet threshold)
            }
            RadarAppState.updateLocation(loc)
            RadarAppState.updateSettings(
                RadarHudSettings(
                    autoLockoutsEnabled = true,
                    lowSpeedQuietMph = 0,
                    silentLowLevelAlerts = false,
                    bsmFilterEnabled = false,
                    autoAiR8ThreatSummary = false
                )
            )
            val savedLockout = GeoLockoutRule(
                id = "lock_k_1",
                lat = 34.0522,
                lng = -118.2437,
                band = RadarBand.K,
                frequencyGhz = 24.150,
                roadName = "Main St",
                enabled = true
            )
            val kAlert = UnidenAlert(
                id = "k_locked",
                band = RadarBand.K,
                frequencyGhz = 24.151,
                signalBars = 5,
                direction = RadarDirection.FRONT,
                isMuted = false
            )
            coordinator.handleAlert(
                alert = kAlert,
                cachedAutoMuteZones = emptyList(),
                cachedLockoutRules = listOf(savedLockout),
                nowMs = 10_000_000L
            ) {}

            assertNotNull(
                "Saved K-band GPS lockout must populate suppression reason",
                RadarAppState.activeAlertSuppressionReason.value
            )
            assertTrue(
                RadarAppState.activeAlertSuppressionReason.value!!.contains("Lockout", ignoreCase = true)
            )

            // Ka-band at the exact same coordinates must NEVER be locked out
            val kaAlert = UnidenAlert(
                id = "ka_live",
                band = RadarBand.KA,
                frequencyGhz = 34.712,
                signalBars = 6,
                direction = RadarDirection.FRONT,
                isMuted = false
            )
            coordinator.handleAlert(
                alert = kaAlert,
                cachedAutoMuteZones = emptyList(),
                cachedLockoutRules = listOf(savedLockout),
                nowMs = 10_002_000L
            ) {}

            assertNull(
                "Ka-band must never be suppressed by GPS lockouts",
                RadarAppState.activeAlertSuppressionReason.value
            )
            assertEquals(RadarBand.KA, RadarAppState.activeThreatEvent.value?.radarBand)
        } finally {
            coordinator.cancelJobs()
            audioManager.shutdown()
            scope.cancel()
        }
    }

    @Test
    fun `UnidenTelemetryCoordinator increments BSM counter without posting popup banner`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val audioManager = AlertAudioManager(context)
        val bleManager = UnidenR8BleManager(context, scope, onAlertReceived = {}, onMuteStateUpdated = {})
        val coordinator = UnidenTelemetryCoordinator(context, scope, bleManager, audioManager, TripSessionTracker())
        AlertToneSynthesizer.playbackRunnerForTest = { _, _, onDone -> onDone() }
        var completedEncounters = 0
        try {
            RadarAppState.updateSettings(
                RadarHudSettings(
                    bsmFilterEnabled = true,
                    lowSpeedQuietMph = 0,
                    silentLowLevelAlerts = false,
                    autoAiR8ThreatSummary = false
                )
            )
            val loc1 = Location("gps").apply { latitude = 34.0500; longitude = -118.2500; speed = 25f }
            val loc2 = Location("gps").apply { latitude = 34.0545; longitude = -118.2500; speed = 25f } // ~500m north
            val kBsm1 = UnidenAlert("k_bsm_1", RadarBand.K, 24.152, signalBars = 3, direction = RadarDirection.SIDE, isMuted = false)
            val kBsm2 = UnidenAlert("k_bsm_2", RadarBand.K, 24.152, signalBars = 3, direction = RadarDirection.SIDE, isMuted = false)

            RadarAppState.updateLocation(loc1)
            coordinator.handleAlert(kBsm1, emptyList(), emptyList(), nowMs = 20_000_000L) {
                completedEncounters++
            }
            val bannerBeforeBsm = RadarAppState.activeThreatEvent.value

            RadarAppState.updateLocation(loc2)
            coordinator.handleAlert(kBsm2, emptyList(), emptyList(), nowMs = 20_004_000L) {
                completedEncounters++
            }

            assertTrue(
                "BSM counter must increment when moving K-band BSM is filtered",
                RadarAppState.unidenAutomation.value.bsmFilteredCount >= 1
            )
            assertNull(
                "Active K-band alert must be cleared when classified as BSM",
                RadarAppState.activeRadarAlert.value
            )
            assertEquals(
                "BSM-filtered packet must NOT post a new popup threat banner",
                bannerBeforeBsm?.id,
                RadarAppState.activeThreatEvent.value?.id
            )
            assertEquals("BSM packets must not complete trap encounters", 0, completedEncounters)
        } finally {
            coordinator.cancelJobs()
            audioManager.shutdown()
            scope.cancel()
        }
    }

    @Test
    fun `AlertAudioManager plays tones when TTS is off, releases focus cleanly, and guards Geiger during primary tone`() {
        val audioManager = AlertAudioManager(context)
        val playedPatterns = mutableListOf<AlertTonePattern>()
        try {
            RadarAppState.updateSettings(
                RadarHudSettings(
                    ttsEnabled = false,
                    alertTonesEnabled = true,
                    geigerTicksEnabled = true,
                    audioDuckingEnabled = true
                )
            )
            AlertToneSynthesizer.playbackRunnerForTest = { pattern, _, onDone ->
                playedPatterns.add(pattern)
                onDone()
            }

            val kaAlert = UnidenAlert("ka_tone", RadarBand.KA, 34.71, signalBars = 6, direction = RadarDirection.FRONT, isMuted = false)
            audioManager.speakRadarAlert(kaAlert, isInstantOn = false)
            assertEquals(listOf(AlertTonePattern.KA_DOUBLE_CHIRP), playedPatterns)
            assertFalse("Audio focus must be abandoned after tone completes when TTS is off", audioManager.hasAudioFocusForTest)

            val policeAlert = RoadAlert(
                id = "p_tone",
                type = SabreAlertType.POLICE,
                label = "Police",
                description = "Median",
                lat = 34.05,
                lng = -118.25,
                timestampSec = 1_700_000_000L,
                distanceMiles = 0.5,
                lateralMeters = 0.0
            )
            audioManager.speakSabreAlert(policeAlert)
            assertEquals(AlertTonePattern.POLICE_AHEAD_CHIME, playedPatterns.last())
            assertFalse("Audio focus must be abandoned after SABRE chime when TTS is off", audioManager.hasAudioFocusForTest)

            audioManager.previewBandTone(RadarBand.LASER, isInstantOn = false)
            assertEquals(AlertTonePattern.LASER_SIREN_WARBLE, playedPatterns.last())
            assertFalse("Audio focus must be abandoned after band preview when TTS is off", audioManager.hasAudioFocusForTest)

            // Hold primary tone open and confirm Geiger tick cannot interrupt it
            var finishPrimary: (() -> Unit)? = null
            AlertToneSynthesizer.playbackRunnerForTest = { pattern, _, onDone ->
                playedPatterns.add(pattern)
                if (pattern != AlertTonePattern.GEIGER_TICK) {
                    finishPrimary = onDone
                } else {
                    onDone()
                }
            }
            val countBeforeHold = playedPatterns.size
            audioManager.speakRadarAlert(kaAlert, isInstantOn = true)
            assertTrue(AlertToneSynthesizer.isPrimaryTonePlaying())
            audioManager.maybePlayGeigerTick(kaAlert, nowMs = 50_000L)
            assertEquals(
                "Geiger tick must not fire while primary alert tone is playing",
                countBeforeHold + 1,
                playedPatterns.size
            )
            finishPrimary?.invoke()
            assertFalse(AlertToneSynthesizer.isPrimaryTonePlaying())
            assertFalse(audioManager.hasAudioFocusForTest)
        } finally {
            audioManager.shutdown()
        }
    }

    @Test
    fun `Threat route signature invalidates when alerts swap locations with identical list size`() {
        val route = listOf(LatLngPoint(34.0500, -118.2500), LatLngPoint(34.0800, -118.2500))
        val alertMile1 = RoadAlert(
            id = "p_1",
            type = SabreAlertType.POLICE,
            label = "Police",
            description = "Mile 1",
            lat = 34.0550,
            lng = -118.2500,
            timestampSec = 1000L
        )
        val alertMile3 = RoadAlert(
            id = "p_2",
            type = SabreAlertType.POLICE,
            label = "Police",
            description = "Mile 3",
            lat = 34.0750,
            lng = -118.2500,
            timestampSec = 1005L
        )
        val sig1 = RadarForegroundService.computeThreatSegmentsSignature(route, listOf(alertMile1), emptyList(), emptyList())
        val sig2 = RadarForegroundService.computeThreatSegmentsSignature(route, listOf(alertMile3), emptyList(), emptyList())
        assertNotEquals("Swapping an alert at a different mile marker must invalidate threat route cache", sig1, sig2)
    }

    @Test
    fun `Shared AverageSpeedZoneTracker and offline R8 mode switching keep state and feedback synchronized`() {
        RadarAppState.onToggleAverageSpeedSimulatorRequested = null
        RadarAppState.requestToggleAverageSpeedSimulator()
        assertTrue(RadarAppState.averageSpeedZone.value.active)
        assertTrue(RadarAppState.averageSpeedZoneTracker.isActive())

        RadarAppState.requestToggleAverageSpeedSimulator()
        assertFalse(RadarAppState.averageSpeedZone.value.active)
        assertFalse(RadarAppState.averageSpeedZoneTracker.isActive())

        RadarAppState.onSetR8SensitivityModeRequested = null
        val sent = RadarAppState.requestSetR8SensitivityMode(UnidenSensitivityMode.HIGHWAY)
        assertFalse(sent)
        assertEquals(UnidenSensitivityMode.HIGHWAY, RadarAppState.unidenAutomation.value.activeMode)
        val feedback = RadarAppState.lastR8CommandFeedback.value
        assertNotNull(feedback)
        assertEquals("MODE", feedback!!.command)
        assertFalse(feedback.deliveredToHardware)
        assertTrue(feedback.message.contains("Highway", ignoreCase = true))
    }

    @Test
    fun `RadarNavScreen merges Average Speed Zone with compact Traffic Incident tag on top-left pill`() {
        val avgZone = AverageSpeedZoneState(
            zoneId = "z1",
            roadName = "I-5",
            speedLimitMph = 55,
            totalDistanceMiles = 2.0,
            distanceRemainingMiles = 1.2,
            currentAverageMph = 61.0,
            recommendedExitSpeedMph = 51.0,
            isOverLimit = true,
            active = true
        )
        val solo = RadarNavScreen.formatAvgZoneTopLeftText(avgZone, leadIncident = null)
        assertEquals("AVG ZONE 61 mph (Lim 55) • Exit ≤ 51 mph", solo)

        val incident = TrafficIncident(
            id = "inc_1",
            category = TrafficIncidentCategory.ACCIDENT,
            description = "Right lane blocked",
            roadNumber = "I-5",
            lat = 34.06,
            lng = -118.25,
            delaySeconds = 420,
            magnitude = 3
        )
        val merged = RadarNavScreen.formatAvgZoneTopLeftText(avgZone, leadIncident = incident)
        assertTrue(merged.startsWith("AVG ZONE 61 mph (Lim 55) • Exit ≤ 51 mph"))
        assertTrue("Merged pill must append compact incident tag with delay", merged.contains("⚠ Crash +7m"))
    }
}
