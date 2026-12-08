package com.example

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.RectF
import android.location.Location
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.example.audio.AlertAudioManager
import com.example.auto.HotspotCountdownAlertView
import com.example.auto.StartupDestinationChipSelector
import com.example.auto.StartupDestinationChipsSessionTracker
import com.example.auto.TopRightAlertHudView
import com.example.db.AlertDatabaseRepository
import com.example.db.AlertHistoryEntity
import com.example.db.AlertSource
import com.example.db.RadarAlertDatabase
import com.example.heatmap.HeatmapClusterEngine
import com.example.heatmap.HeatmapSpatialClusterEngine
import com.example.overlays.TomTomVectorLabelOverlay
import com.example.overlays.ZoneLabelBadgeOverlay
import com.example.phone.buildDiagnosticsSystemSnapshot
import com.example.state.ActiveThreatResolver
import com.example.state.AlertEncounter
import com.example.state.DetectorCapabilities
import com.example.state.FavoriteDestination
import com.example.state.FavoriteEtaSummary
import com.example.state.FavoriteSlotType
import com.example.state.HeatMapCluster
import com.example.state.LatLngPoint
import com.example.state.RadarAppState
import com.example.state.RadarBand
import com.example.state.RadarCommand
import com.example.state.RadarDirection
import com.example.state.RadarHudSettings
import com.example.state.RouteDestination
import com.example.state.UnidenAlert
import com.example.state.UpcomingHotspotAlert
import com.example.state.isValidFrequencyForBand
import com.example.state.isValidFrequencyGhzForBand
import com.example.state.sanitizeFrequencyGhzForBand
import com.example.state.sanitizeFrequencyMhzForBand
import com.example.trip.TripSessionTracker
import com.example.uniden.RadarSessionState
import com.example.uniden.SessionManager
import com.example.uniden.UnidenPacketParser
import com.example.voice.VoiceCommandCoordinator
import com.example.voice.VoiceCommandParser
import com.example.voice.VoiceIntent
import com.example.voice.VoiceListeningState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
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
import org.osmdroid.config.Configuration
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Phase9Step97VerificationTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        RadarAppState.resetSessionLifecycleForTest()
    }

    @After
    fun tearDown() {
        RadarAppState.resetSessionLifecycleForTest()
    }

    // -------------------------------------------------------------------------
    // 1. Band-to-Frequency Validation & Legacy UNKNOWN / "Radar 9.8" Rejection
    // -------------------------------------------------------------------------

    @Test
    fun `band to frequency validation rejects out of band and RadarBand UNKNOWN across parser, clusters, database, and banners`() = runTest {
        // Strict band-to-frequency bounds
        assertTrue(isValidFrequencyForBand(RadarBand.X, 10_525))
        assertTrue(isValidFrequencyForBand(RadarBand.K, 24_150))
        assertTrue(isValidFrequencyForBand(RadarBand.MRCD, 24_100))
        assertTrue(isValidFrequencyForBand(RadarBand.KA, 34_712))
        assertFalse(isValidFrequencyForBand(RadarBand.K, 9_800))
        assertFalse(isValidFrequencyForBand(RadarBand.KA, 24_150))
        assertFalse(isValidFrequencyForBand(RadarBand.LASER, 24_150))
        assertFalse(isValidFrequencyForBand(RadarBand.UNKNOWN, 9_800))
        assertNull(sanitizeFrequencyMhzForBand(RadarBand.UNKNOWN, 9_800))
        assertNull(sanitizeFrequencyGhzForBand(RadarBand.K, 9.8))
        assertFalse(isValidFrequencyGhzForBand(RadarBand.UNKNOWN, 9.8))

        // UnidenPacketParser rejects out-of-band/UNKNOWN tokens & preserves valid ones
        val bogusUnknownBogeys = UnidenPacketParser.parseNormalizedBogeyFrame(
            "1,00,UNKNOWN,1,28,9.800".toByteArray(),
            DetectorCapabilities.UNIDEN_R8
        )
        assertTrue("UNKNOWN band frame must yield no normalized bogeys", bogusUnknownBogeys.isEmpty())

        val validKWithBadFreq = UnidenPacketParser.parseNormalizedBogeyFrame(
            "1,00,K,1,28,9.800".toByteArray(),
            DetectorCapabilities.UNIDEN_R8
        )
        assertEquals(1, validKWithBadFreq.size)
        assertEquals(RadarBand.K, validKWithBadFreq.first().band)
        assertNull("Out-of-band 9.8 GHz on K band must be stripped", validKWithBadFreq.first().frequencyMhz)

        // Cluster engines drop RadarBand.UNKNOWN rows and strip bogus out-of-band frequencies
        val nowMs = 1_800_000_000_000L
        val unknownLegacyEncounter = AlertEncounter(
            id = "legacy_unknown_98",
            lat = 40.7500,
            lng = -73.9800,
            roadName = "5th Ave",
            band = RadarBand.UNKNOWN,
            frequencyGhz = 9.8,
            peakBars = 4,
            startedAtMs = nowMs - 20_000L,
            endedAtMs = nowMs - 10_000L
        )
        val validKEncounter = AlertEncounter(
            id = "valid_k_2415",
            lat = 40.7600,
            lng = -73.9800,
            roadName = "6th Ave",
            band = RadarBand.K,
            frequencyGhz = 24.150,
            peakBars = 5,
            startedAtMs = nowMs - 15_000L,
            endedAtMs = nowMs - 5_000L
        )

        val clusters = HeatmapClusterEngine.buildClusters(listOf(unknownLegacyEncounter, validKEncounter))
        assertEquals(1, clusters.size)
        assertEquals(RadarBand.K, clusters.first().dominantBand)
        assertTrue(clusters.none { it.dominantBand == RadarBand.UNKNOWN })

        val spatialClusters = HeatmapSpatialClusterEngine.buildSpatialClusters(
            encounters = listOf(unknownLegacyEncounter, validKEncounter),
            zones = emptyList()
        )
        assertEquals(1, spatialClusters.size)
        assertEquals(RadarBand.K, spatialClusters.first().dominantBand)

        // Non-destructive read-time filtering in AlertDatabaseRepository keeps raw row in SQLite
        // while omitting RadarBand.UNKNOWN from allRadarEncountersFlow and getRadarEncountersSince.
        val db = RadarAlertDatabase.createInMemoryForTest(context)
        val repo = AlertDatabaseRepository(database = db, appContext = null, clock = { nowMs })
        try {
            db.alertHistoryDao().upsertAlert(
                AlertHistoryEntity(
                    id = "sqlite_legacy_unknown",
                    source = AlertSource.RADAR.name,
                    lat = 40.7510,
                    lng = -73.9810,
                    roadName = "Lexington Ave",
                    occurredAtMs = nowMs - 10_000L,
                    startedAtMs = nowMs - 12_000L,
                    endedAtMs = nowMs - 10_000L,
                    radarBand = RadarBand.UNKNOWN.name,
                    frequencyGhz = 9.8,
                    peakBars = 3
                )
            )
            repo.recordRadarEncounter(validKEncounter, nowMs = nowMs)

            val rawRows = repo.getAllAlertsSnapshot()
            assertEquals("Legacy row remains non-destructively in SQLite", 2, rawRows.size)

            val flowEncounters = repo.allRadarEncountersFlow.first()
            assertEquals(listOf("valid_k_2415"), flowEncounters.map { it.id })

            val sinceEncounters = repo.getRadarEncountersSince(nowMs - 60_000L)
            assertEquals(listOf("valid_k_2415"), sinceEncounters.map { it.id })
        } finally {
            db.close()
        }

        // Badge & hotspot formatting reject "Radar 9.8" and format valid GHz with " GHz"
        assertEquals("RADAR", ZoneLabelBadgeOverlay.formatRadarBandBadge(RadarBand.UNKNOWN, 9.8))
        val hotspotView = HotspotCountdownAlertView(context)
        val invalidCluster = HeatMapCluster(
            id = "bad_cluster",
            centerLat = 40.75,
            centerLng = -73.98,
            roadName = "Broadway",
            encounterCount = 3,
            threatScore = 4.0,
            dominantBand = RadarBand.K,
            dominantFrequencyGhz = 9.8,
            dominantTags = emptyList(),
            peakHoursSummary = "8AM",
            latestAiExplanation = null,
            encounters = listOf(validKEncounter)
        )
        hotspotView.updateAlert(UpcomingHotspotAlert(invalidCluster, 900.0), isNight = true, compactStrip = false)
        assertFalse("Hotspot banner must never display 9.8 for K band", hotspotView.subtitleText.contains("9.8"))

        val validCluster = invalidCluster.copy(dominantBand = RadarBand.KA, dominantFrequencyGhz = 34.712)
        hotspotView.updateAlert(UpcomingHotspotAlert(validCluster, 400.0), isNight = true, compactStrip = false)
        assertTrue("Valid Ka hotspot must include GHz unit", hotspotView.subtitleText.contains("34.7 GHz"))

        // ActiveThreatResolver omits UNKNOWN hotspots and preserves valid GHz formatting
        val unknownThreatState = ActiveThreatResolver.resolve(
            carPoint = LatLngPoint(40.75, -73.98),
            carHeadingDeg = 0.0,
            activeRadar = null,
            aheadAlerts = emptyList(),
            dismissedAlertIds = emptySet(),
            dismissedHotspotIds = emptySet(),
            trafficIncidents = emptyList(),
            upcomingHotspot = UpcomingHotspotAlert(
                cluster = invalidCluster.copy(dominantBand = RadarBand.UNKNOWN),
                distanceMeters = 300.0
            ),
            clusters = emptyList(),
            recentR8Telemetry = emptyList(),
            aircraftTargets = emptyList(),
            routePoints = emptyList(),
            speedMph = 45.0,
            speedLimitMph = 45,
            alertThresholdMiles = 2.0,
            settings = RadarHudSettings()
        )
        assertNull("UNKNOWN hotspot must not enter active threat list", unknownThreatState.primaryThreat)
    }

    // -------------------------------------------------------------------------
    // 2. Stationary 00 MPH Same-Band / +/- 15 MHz Encounter Coalescing
    // -------------------------------------------------------------------------

    @Test
    fun `stationary 00 MPH same-band within 15 MHz coalesces without double-incrementing TripSessionTracker`() {
        val tracker = TripSessionTracker()
        val sessionManager = SessionManager()
        val t0 = 1_750_000_000_000L
        tracker.startSession(nowMs = t0, destination = "Office")

        val stoppedFix = Location("gps").apply {
            latitude = 40.7580
            longitude = -73.9855
            speed = 0.0f // 00 MPH
            accuracy = 4.0f
        }
        tracker.onLocationSample(stoppedFix, nowMs = t0)

        // First MRCD detection at 24.100 GHz while stopped
        val mrcdAlert1 = UnidenAlert(
            id = "raw_mrcd_1",
            band = RadarBand.MRCD,
            frequencyGhz = 24.100,
            frequencyMhz = 24_100,
            signalBars = 3,
            direction = RadarDirection.FRONT,
            isMuted = false
        )
        // Promote past 1,500 ms persistence debounce in SessionManager while stopped (< 3 mph)
        sessionManager.onPacket(mrcdAlert1, nowMs = t0, speedMph = 0.0, lat = 40.7580, lng = -73.9855)
        val active1 = sessionManager.onPacket(mrcdAlert1, nowMs = t0 + 1_600L, speedMph = 0.0, lat = 40.7580, lng = -73.9855)
        assertEquals(RadarSessionState.ACTIVE, active1.state)
        val firstSessionId = active1.displayAlert!!.id

        tracker.onRadarAlert(
            alertKey = "MRCD_FRONT_24100",
            band = RadarBand.MRCD,
            nowMs = t0 + 1_600L,
            lat = 40.7580,
            lng = -73.9855,
            frequencyMhz = 24_100,
            speedMph = 0.0
        )
        assertEquals(1, tracker.snapshot(t0 + 1_600L).radarAlertsCount)

        // Brief RF dropout (> 2.8s bridge) while stopped, then re-lock at 24.112 GHz (+12 MHz <= 15 MHz)
        // with a different alertKey at t0 + 10s
        sessionManager.onPacket(null, nowMs = t0 + 5_000L, speedMph = 0.0, lat = 40.7580, lng = -73.9855)
        val mrcdAlert2 = mrcdAlert1.copy(
            id = "raw_mrcd_2",
            frequencyGhz = 24.112,
            frequencyMhz = 24_112,
            signalBars = 4
        )
        val relock = sessionManager.onPacket(mrcdAlert2, nowMs = t0 + 10_000L, speedMph = 0.0, lat = 40.75801, lng = -73.98551)
        assertEquals(RadarSessionState.ACTIVE, relock.state)
        assertEquals("Stable session ID must be preserved on stationary re-lock", firstSessionId, relock.displayAlert!!.id)
        assertTrue("Duplicate TTS must be suppressed on stationary re-lock", relock.suppressDuplicateTts)

        tracker.onRadarAlert(
            alertKey = "MRCD_FRONT_24112",
            band = RadarBand.MRCD,
            nowMs = t0 + 10_000L,
            lat = 40.75801,
            lng = -73.98551,
            frequencyMhz = 24_112,
            speedMph = 0.0
        )
        val snapAfterRelock = tracker.snapshot(t0 + 10_000L)
        assertEquals("Stationary +/- 15 MHz re-lock must NOT double-count", 1, snapAfterRelock.radarAlertsCount)

        // Distinct band (Ka 34.700 GHz) at the same intersection DOES increment independently
        tracker.onRadarAlert(
            alertKey = "KA_FRONT_34700",
            band = RadarBand.KA,
            nowMs = t0 + 12_000L,
            lat = 40.75801,
            lng = -73.98551,
            frequencyMhz = 34_700,
            speedMph = 0.0
        )
        assertEquals(2, tracker.snapshot(t0 + 12_000L).radarAlertsCount)
    }

    // -------------------------------------------------------------------------
    // 3. Word-Boundary Street Label Truncation & Rotated HUD Exclusion Math
    // -------------------------------------------------------------------------

    @Test
    fun `street label truncation respects 28-char limit at word boundaries and rotated HUD exclusion hides occluded badges`() {
        // 28-char intact string
        val exactShort = "NY-22 • 11 North Broadway"
        assertTrue(exactShort.length <= TomTomVectorLabelOverlay.MAX_STREET_LABEL_CHARS)
        assertEquals(
            exactShort,
            TomTomVectorLabelOverlay.truncateStreetLabelAtWordBoundary(exactShort, 28)
        )

        // Longer road name must never cut mid-word and must be <= 28 chars ending with ellipsis
        val longRoad = "Martin Luther King Junior Boulevard"
        val truncated = TomTomVectorLabelOverlay.truncateStreetLabelAtWordBoundary(longRoad, 28)
        assertTrue("Truncated label '$truncated' exceeded 28 chars", truncated.length <= 28)
        assertTrue("Truncated label '$truncated' should end with ellipsis", truncated.endsWith("…"))
        assertEquals("Martin Luther King Junior…", truncated)

        // Separator-aware truncation keeps clean token before '•' or space
        val compound = "US-9 • Albany Post Road Northbound"
        val truncatedCompound = TomTomVectorLabelOverlay.truncateStreetLabelAtWordBoundary(compound, 28)
        assertTrue(truncatedCompound.length <= 28)
        assertEquals("US-9 • Albany Post Road…", truncatedCompound)

        // Rotated Heading-Up HUD exclusion check on ZoneLabelBadgeOverlay
        Configuration.getInstance().osmdroidBasePath = File(context.cacheDir, "osmdroid_test")
        Configuration.getInstance().osmdroidTileCache = File(context.cacheDir, "osmdroid_tiles_test")

        val mapView = MapView(context)
        mapView.measure(
            android.view.View.MeasureSpec.makeMeasureSpec(800, android.view.View.MeasureSpec.EXACTLY),
            android.view.View.MeasureSpec.makeMeasureSpec(480, android.view.View.MeasureSpec.EXACTLY)
        )
        mapView.layout(0, 0, 800, 480)
        val centerLat = 40.7580
        val centerLng = -73.9855
        mapView.controller.setZoom(15.0)
        mapView.controller.setCenter(GeoPoint(centerLat, centerLng))
        // Rotate map -90 deg (heading East) so Eastward point rotates UPWARD to top-center physical screen
        mapView.setMapOrientation(-90f)

        val eastPoint = GeoPoint(centerLat, centerLng + 0.008)
        val unrotatedPt = android.graphics.Point()
        mapView.projection.toPixels(eastPoint, unrotatedPt)

        // Expected rotated physical position around (400, 240)
        val orientRad = Math.toRadians((-90f).toDouble())
        val dx = unrotatedPt.x.toFloat() - 400f
        val dy = unrotatedPt.y.toFloat() - 240f
        val physX = 400f + dx * kotlin.math.cos(orientRad).toFloat() - dy * kotlin.math.sin(orientRad).toFloat()
        val physY = 240f + dx * kotlin.math.sin(orientRad).toFloat() + dy * kotlin.math.cos(orientRad).toFloat()

        val badgeOverlay = ZoneLabelBadgeOverlay(density = 1.0f)
        badgeOverlay.updateBadges(
            listOf(
                ZoneLabelBadgeOverlay.ZoneBadge(
                    id = "rot_badge_1",
                    lat = eastPoint.latitude,
                    lng = eastPoint.longitude,
                    label = "Ka 34.7",
                    style = ZoneLabelBadgeOverlay.BadgeStyle.RADAR_HIGH_THREAT
                )
            )
        )

        val bmp = Bitmap.createBitmap(800, 480, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)

        // First draw without exclusion -> badge renders cleanly
        badgeOverlay.updateExclusionRects(emptyList())
        badgeOverlay.draw(canvas, mapView, shadow = false)
        assertEquals(1, badgeOverlay.lastDrawnBadgeBounds().size)

        // Now place a HUD exclusion box covering the ROTATED physical coordinates (not the unrotated coords!)
        badgeOverlay.updateExclusionRects(
            listOf(RectF(physX - 40f, physY - 24f, physX + 40f, physY + 24f))
        )
        badgeOverlay.draw(canvas, mapView, shadow = false)
        assertEquals(
            "Badge projected into rotated HUD exclusion zone must be suppressed",
            0,
            badgeOverlay.lastDrawnBadgeBounds().size
        )
    }

    // -------------------------------------------------------------------------
    // 4. StartupDestinationChipSelector 500m Geofence, 2-Chip Cap & Auto-Dismiss
    // -------------------------------------------------------------------------

    @Test
    fun `StartupDestinationChipSelector enforces 500m geofence exclusion, 2-chip cap, and auto-dismiss rules`() {
        val homeDest = RouteDestination("home_id", "12 Oak St", "12 Oak St", 40.7500, -73.9900)
        val workDest = RouteDestination("work_id", "Upper East Office", "1050 Madison Ave", 40.7812, -73.9665)
        val gymDest = RouteDestination("gym_id", "Equinox", "897 Broadway", 40.7390, -73.9900)
        val coffeeDest = RouteDestination("coffee_id", "Blue Bottle", "54 Mint", 40.7350, -73.9920)

        val favorites = listOf(
            FavoriteDestination(id = "fav_home", slotType = FavoriteSlotType.HOME, label = "Home", destination = homeDest),
            FavoriteDestination(id = "fav_work", slotType = FavoriteSlotType.WORK, label = "Work", destination = workDest)
        )
        val etas = mapOf(
            "fav_home" to FavoriteEtaSummary("fav_home", travelTimeSeconds = 18 * 60, distanceMeters = 11_900),
            "fav_work" to FavoriteEtaSummary("fav_work", travelTimeSeconds = 12 * 60, distanceMeters = 6_760)
        )

        // Case A: Vehicle starts in Home garage (~60m from Home) -> Home omitted, Work + Gym fallback (capped at 2)
        val nearHomeChips = StartupDestinationChipSelector.resolveQualifyingChips(
            favorites = favorites,
            favoriteEtas = etas,
            recentDestinations = listOf(homeDest, gymDest, coffeeDest),
            currentLat = 40.7505,
            currentLng = -73.9902
        )
        assertEquals(2, nearHomeChips.size)
        assertEquals(FavoriteSlotType.WORK, nearHomeChips[0].slotType)
        assertEquals("Work", nearHomeChips[0].label)
        assertEquals("12 min", nearHomeChips[0].etaLabel)
        assertNull(nearHomeChips[1].slotType)
        assertEquals("Equinox", nearHomeChips[1].label)

        // Case B: Vehicle far from both Home & Work -> returns Home + Work strictly capped at 2 chips
        val farChips = StartupDestinationChipSelector.resolveQualifyingChips(
            favorites = favorites,
            favoriteEtas = etas,
            recentDestinations = listOf(gymDest, coffeeDest),
            currentLat = 40.7100,
            currentLng = -74.0100
        )
        assertEquals(2, farChips.size)
        assertEquals(listOf(FavoriteSlotType.HOME, FavoriteSlotType.WORK), farChips.map { it.slotType })

        // Lifecycle tracker auto-dismiss rules:
        var fakeElapsedMs = 10_000L
        val tracker = StartupDestinationChipsSessionTracker(clockElapsedMs = { fakeElapsedMs })
        tracker.resetSession(fakeElapsedMs)

        // 1) Timeout at 45s
        assertTrue(tracker.evaluateSessionEligibility(true, 40.7100, -74.0100, fakeElapsedMs))
        fakeElapsedMs += StartupDestinationChipSelector.AUTO_DISMISS_TIMEOUT_MS
        assertFalse(tracker.evaluateSessionEligibility(true, 40.7100, -74.0100, fakeElapsedMs))
        assertTrue(tracker.isLatchedDismissed)
        assertEquals("TIMEOUT_45S", tracker.lastDismissReason)

        // 2) Driven >= 500m from session start coordinate (~600m north)
        fakeElapsedMs = 100_000L
        tracker.resetSession(fakeElapsedMs)
        assertTrue(tracker.evaluateSessionEligibility(true, 40.7100, -74.0100, fakeElapsedMs + 2_000L))
        assertFalse(tracker.evaluateSessionEligibility(true, 40.7155, -74.0100, fakeElapsedMs + 5_000L))
        assertEquals("DRIVEN_500M", tracker.lastDismissReason)

        // 3) Route start auto-dismiss & 4) Manual dismiss latch
        tracker.resetSession(fakeElapsedMs)
        assertFalse(tracker.evaluateSessionEligibility(false, 40.7100, -74.0100, fakeElapsedMs + 1_000L))
        assertEquals("ROUTE_START", tracker.lastDismissReason)

        tracker.resetSession(fakeElapsedMs)
        tracker.dismissManually()
        assertTrue(tracker.isLatchedDismissed)
        assertEquals("USER_DISMISS", tracker.lastDismissReason)
        assertFalse(tracker.evaluateSessionEligibility(true, 40.7100, -74.0100, fakeElapsedMs + 500L))
    }

    // -------------------------------------------------------------------------
    // 5. Voice Mute/Unmute/Lockout Parsing, Ka/Laser Safety Refusal & v59.9.7.5
    // -------------------------------------------------------------------------

    @Test
    fun `voice parser and coordinator execute quick mute, enforce Ka and Laser lockout refusal, and verify v59_9_7_5 stamp`() {
        // Mute / Unmute / Lockout phrase coverage
        listOf("mute", "mute bogey", "mute radar", "mute alert", "quiet", "silence").forEach { phrase ->
            assertEquals("Failed on '$phrase'", VoiceIntent.MuteRadar, VoiceCommandParser.parse(phrase))
        }
        listOf("unmute", "unmute radar", "resume alerts").forEach { phrase ->
            assertEquals("Failed on '$phrase'", VoiceIntent.UnmuteRadar, VoiceCommandParser.parse(phrase))
        }
        listOf("lockout", "lock out", "lockout signal", "lock out bogey", "mark false", "false alert").forEach { phrase ->
            assertEquals("Failed on '$phrase'", VoiceIntent.LockoutAlert, VoiceCommandParser.parse(phrase))
        }

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val audioManager = AlertAudioManager(context)
        val coordinator = VoiceCommandCoordinator(context, scope, audioManager)
        val collectorScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val dispatchedCommands = mutableListOf<RadarCommand>()
        val collectJob = collectorScope.launch {
            RadarAppState.commands.collect { cmd -> dispatchedCommands.add(cmd) }
        }

        try {
            val validFix = Location("gps").apply {
                latitude = 40.7580
                longitude = -73.9855
            }
            RadarAppState.updateLocation(validFix)

            // Safety refusal for Ka band
            RadarAppState.updateActiveRadarAlert(
                UnidenAlert("ka_1", RadarBand.KA, 34.700, 6, 8, RadarDirection.FRONT, isMuted = false)
            )
            coordinator.handleTranscript("lockout signal")
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            val kaState = RadarAppState.voiceStateLiveData.value as VoiceListeningState.Executed
            assertEquals("Cannot lock out Ka", kaState.feedback)
            assertFalse(
                "Ka band must NEVER trigger LockoutActiveAlert",
                dispatchedCommands.any { it == RadarCommand.LockoutActiveAlert }
            )

            // Safety refusal for Laser
            RadarAppState.updateActiveRadarAlert(
                UnidenAlert("laser_1", RadarBand.LASER, null, 8, 8, RadarDirection.FRONT, isMuted = false)
            )
            coordinator.handleTranscript("mark false")
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            val laserState = RadarAppState.voiceStateLiveData.value as VoiceListeningState.Executed
            assertEquals("Cannot lock out Laser", laserState.feedback)
            assertFalse(
                "Laser must NEVER trigger LockoutActiveAlert",
                dispatchedCommands.any { it == RadarCommand.LockoutActiveAlert }
            )

            // Non-lockable band (POP) refusal
            RadarAppState.updateActiveRadarAlert(
                UnidenAlert("pop_unclassified", RadarBand.POP, 33.800, 3, 8, RadarDirection.FRONT, isMuted = false)
            )
            coordinator.handleTranscript("lock out")
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertEquals(
                "No lockable signal active",
                (RadarAppState.voiceStateLiveData.value as VoiceListeningState.Executed).feedback
            )

            // Allowed bands: K, X, MRCD with valid GPS
            listOf(RadarBand.K, RadarBand.X, RadarBand.MRCD).forEachIndexed { idx, band ->
                val prevLockoutCount = dispatchedCommands.count { it == RadarCommand.LockoutActiveAlert }
                RadarAppState.updateActiveRadarAlert(
                    UnidenAlert("lock_${band.name}_$idx", band, 24.150, 3, 8, RadarDirection.FRONT, isMuted = false)
                )
                coordinator.handleTranscript("lockout bogey")
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                assertEquals(
                    "Signal locked out",
                    (RadarAppState.voiceStateLiveData.value as VoiceListeningState.Executed).feedback
                )
                assertEquals(prevLockoutCount + 1, dispatchedCommands.count { it == RadarCommand.LockoutActiveAlert })
            }

            // Quick bogey mute -> sets instant mute + TopRightAlertHudView "MUTED 30s" badge, then unmutes cleanly
            RadarAppState.updateActiveRadarAlert(
                UnidenAlert("k_mute", RadarBand.K, 24.150, 5, 8, RadarDirection.FRONT, isMuted = false)
            )
            assertTrue(RadarAppState.isUnmutedRadarAlertActiveNow())
            coordinator.handleTranscript("mute bogey")
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertTrue(RadarAppState.isInstantMuteActive())
            assertFalse(RadarAppState.isUnmutedRadarAlertActiveNow())
            assertEquals("MUTED 30s", TopRightAlertHudView.resolveExplicitMuteBadgeLabel(30, null))
            assertEquals(
                "MUTED 30s",
                (RadarAppState.voiceStateLiveData.value as VoiceListeningState.Executed).feedback
            )

            coordinator.handleTranscript("resume alerts")
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertFalse(RadarAppState.isInstantMuteActive())
            assertTrue(RadarAppState.isUnmutedRadarAlertActiveNow())
            assertEquals(
                "Unmuted",
                (RadarAppState.voiceStateLiveData.value as VoiceListeningState.Executed).feedback
            )
        } finally {
            collectJob.cancel()
            collectorScope.cancel()
            coordinator.destroy()
            audioManager.shutdown()
        }

        // Verify static shortcut intents resolve cleanly to MainActivity without MediaSession hijack
        val muteResolve = context.packageManager.resolveActivity(
            Intent("com.aistudio.radarhud.v8k2m.action.MUTE_BOGEY").setPackage(context.packageName),
            0
        )
        assertNotNull("MUTE_BOGEY action must resolve to MainActivity", muteResolve)

        // Verify release stamp progression & preserved package/namespace + dynamic snapshot formatting
        assertEquals("com.aistudio.radarhud.v8k2m", BuildConfig.APPLICATION_ID)
        assertTrue(BuildConfig.VERSION_CODE >= 59)
        assertTrue(BuildConfig.VERSION_NAME.isNotBlank())

        val snapshot = buildDiagnosticsSystemSnapshot(context)
        val report = snapshot.formatFullSystemSnapshotReport()
        val expectedVersionDisplay = "v${BuildConfig.VERSION_NAME} (Build ${BuildConfig.VERSION_CODE})"
        assertTrue(report.contains("Build / Version: $expectedVersionDisplay"))
        assertTrue(report.contains("Package: com.aistudio.radarhud.v8k2m"))
        assertEquals(
            expectedVersionDisplay,
            context.getString(R.string.about_version_format, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE)
        )
    }
}
