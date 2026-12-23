package com.example

import com.example.auto.ClusterNavigationController
import com.example.auto.DrivingSessionPanelView
import com.example.auto.TurnManeuverHudView
import com.example.phone.DIAGNOSTICS_CH19_QUIPS
import com.example.service.AddressDisplayFormatter
import com.example.service.DiagnosticBundleExporter
import com.example.service.DiagnosticExportMode
import com.example.service.GpsSignalLossMonitor
import com.example.service.NavigatorHolder
import com.example.service.RadarForegroundService
import com.example.service.RouteBadgeKind
import com.example.service.TbtStepWatchdog
import com.example.service.TbtWatchdogAction
import com.example.service.UniversalRoadFormatter
import com.example.state.ActiveNavigationState
import com.example.state.GpsLossMuteState
import com.example.state.ManeuverDirection
import com.example.state.NavStepPreview
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipInputStream

/**
 * Final consolidated verification suite for Phase 11.21.1 (Build 111 / `111.11.21.1`):
 * 1. One-button Diagnostic `.zip` Export (both SANITIZED and FULL_RAW modes, 8 entries,
 *    always-on secret redaction, Bandit CH 19 exclusion, streaming CarHardware writer).
 * 2. Universal Road Formatter & Shield Ordering (`BUG-05`), all 13 Tri-State crossing aliases,
 *    permanent Cuomo/MCB -> Tappan Zee Bridge rewrite, US+Canada shield cap <= 2, Cluster plain
 *    text fallback, `"Unknown"` pass-through, and legacy formatter compatibility.
 * 3. Session Band Pills (`-` zero-count, `1..99`, `99+`, locked min-width clamp, untouched
 *    ultra-compact summary).
 * 4. Work-garage-safe 2s per-source solid-lock Garage Mute release (Carbon `110.11.21.1e`).
 * 5. Moving-speed city parallel-street / cross-street blip rejection (Carbon `110.11.21.1e`).
 * 6. Directional turn-advance guard, Watchdog Case-0 bypass block, ETA clamp, and `<= 150 ft`
 *    arrival badge gating (Carbon `110.11.21.1e`).
 */
class Step11211VerificationTest {

    // -------------------------------------------------------------------------
    // 1. Diagnostic `.zip` Export Engine
    // -------------------------------------------------------------------------

    @Test
    fun diagnosticBundleExporter_buildExportFilenameUsesUtcStampAndModeTag() {
        val fixedNowMs = 1_766_435_486_000L // 2025-12-22T20:31:26Z
        assertEquals(
            "radarhud_diagnostics_sanitized_20251222_203126.zip",
            DiagnosticBundleExporter.buildExportFilename(DiagnosticExportMode.SANITIZED, fixedNowMs)
        )
        assertEquals(
            "radarhud_diagnostics_raw_20251222_203126.zip",
            DiagnosticBundleExporter.buildExportFilename(DiagnosticExportMode.FULL_RAW, fixedNowMs)
        )
    }

    @Test
    fun diagnosticBundleExporter_writesAll8Entries_scrubsSanitized_preservesRaw_andAlwaysRedactsSecrets() {
        val fixedNowMs = 1_766_435_486_000L
        val privateAddress = "123 Secret Manor Rd"
        val privatePlace = "Mom's House"
        val sampleMac = "AA:BB:CC:DD:EE:FF"
        val sampleVin = "1FA6P8CF5H5100001"
        val sampleCoords = "41.0534, -73.5387"
        val sampleLabeledCoords = "lat=41.0534 lon=-73.5387"
        val sampleLocPair = "loc=41.0534,-73.5387"
        val sampleOdometer = "odoM=42150.5"
        val sampleVoice = "Heard: navigate home"
        val fakeApiKey = "AIzaSyFakeTestSecretKeyValue123456"
        val fakeBearer = "eyFakeBearerTokenValue98765"
        val fakeUrl = "https://user:pass@api.example.com/v1/route?key=$fakeApiKey&token=tok999"

        val commonPayload = buildString {
            appendLine("url=$fakeUrl")
            appendLine("Authorization: Bearer $fakeBearer")
            appendLine("x-api-key: $fakeApiKey")
            appendLine("pos=$sampleCoords")
            appendLine(sampleLabeledCoords)
            appendLine(sampleLocPair)
            appendLine("bt=$sampleMac")
            appendLine("vin=$sampleVin")
            appendLine(sampleOdometer)
            appendLine("VOICE \"$sampleVoice\"")
            appendLine("dest=$privatePlace ($privateAddress)")
        }
        val extraLiterals = listOf(privateAddress, privatePlace)

        val expectedEntries = setOf(
            DiagnosticBundleExporter.ENTRY_MANIFEST_JSON,
            DiagnosticBundleExporter.ENTRY_SYSTEM_SNAPSHOT,
            DiagnosticBundleExporter.ENTRY_SETTINGS_SNAPSHOT,
            DiagnosticBundleExporter.ENTRY_APP_ACTIVITY_LOG,
            DiagnosticBundleExporter.ENTRY_BLE_PACKET_LOG,
            DiagnosticBundleExporter.ENTRY_CAR_HARDWARE_SNOOP_LOG,
            DiagnosticBundleExporter.ENTRY_OSM_CAMERA_SYNC_LOG,
            DiagnosticBundleExporter.ENTRY_CRASH_RING_BUFFER
        )

        // SANITIZED mode
        val sanitizedOut = ByteArrayOutputStream()
        val sanitizedSummary = DiagnosticBundleExporter.writeBundleZip(
            output = sanitizedOut,
            mode = DiagnosticExportMode.SANITIZED,
            manifestJson = "",
            systemSnapshotText = commonPayload,
            settingsSnapshotJson = "{\"mode\":\"sanitized\",\"vin\":\"$sampleVin\"}",
            appActivityLogText = commonPayload,
            bleLogText = "RX mac=$sampleMac url=$fakeUrl\n",
            osmCameraSyncLogText = "GET $fakeUrl\n",
            crashRingReportText = "No crashes. $sampleCoords\n",
            carHardwareStreamWriter = { stream ->
                stream.write("STREAM $sampleOdometer vin=$sampleVin key=$fakeApiKey\n".toByteArray(Charsets.UTF_8))
                stream.close() // Must NOT close parent ZipOutputStream
            },
            extraSensitiveLiterals = extraLiterals,
            nowMs = fixedNowMs,
            versionName = "111.11.21.1",
            versionCode = 111
        )
        assertEquals(8, sanitizedSummary.entryCount)
        assertTrue(sanitizedSummary.carHardwareHasPersistedData)
        val sanitizedEntries = unzipEntries(sanitizedOut.toByteArray())
        assertEquals(expectedEntries, sanitizedEntries.keys)

        val sanitizedManifest = sanitizedEntries.getValue(DiagnosticBundleExporter.ENTRY_MANIFEST_JSON)
        assertTrue(sanitizedManifest.contains("\"banditCh19Excluded\": true"))

        val sanitizedAllText = sanitizedEntries.values.joinToString("\n")
        // Always-on secrets redacted
        assertFalse(sanitizedAllText.contains(fakeApiKey))
        assertFalse(sanitizedAllText.contains(fakeBearer))
        assertFalse(sanitizedAllText.contains("user:pass@"))
        assertFalse(sanitizedAllText.contains("tok999"))
        // Personal/location identifiers scrubbed in SANITIZED
        assertFalse(sanitizedAllText.contains("41.0534"))
        assertFalse(sanitizedAllText.contains("-73.5387"))
        assertFalse(sanitizedAllText.contains(sampleMac))
        assertFalse(sanitizedAllText.contains(sampleVin))
        assertFalse(sanitizedAllText.contains("odoM=42150.5"))
        assertFalse(sanitizedAllText.contains("navigate home"))
        assertFalse(sanitizedAllText.contains(privateAddress))
        assertFalse(sanitizedAllText.contains(privatePlace))
        assertTrue(sanitizedEntries.getValue(DiagnosticBundleExporter.ENTRY_CAR_HARDWARE_SNOOP_LOG).contains(DiagnosticBundleExporter.REDACTED_ODOMETER))
        // Zero Bandit CH 19 quips in any entry
        DIAGNOSTICS_CH19_QUIPS.forEach { quip ->
            assertFalse("Bandit CH 19 quip leaked into diagnostic bundle: $quip", sanitizedAllText.contains(quip, ignoreCase = true))
        }

        // FULL_RAW mode
        val rawOut = ByteArrayOutputStream()
        val rawSummary = DiagnosticBundleExporter.writeBundleZip(
            output = rawOut,
            mode = DiagnosticExportMode.FULL_RAW,
            manifestJson = "",
            systemSnapshotText = commonPayload,
            settingsSnapshotJson = "{\"mode\":\"raw\",\"vin\":\"$sampleVin\"}",
            appActivityLogText = commonPayload,
            bleLogText = "RX mac=$sampleMac url=$fakeUrl\n",
            osmCameraSyncLogText = "GET $fakeUrl\n",
            crashRingReportText = "No crashes. $sampleCoords\n",
            carHardwareStreamWriter = { stream ->
                stream.write("STREAM $sampleOdometer vin=$sampleVin key=$fakeApiKey\n".toByteArray(Charsets.UTF_8))
                stream.close()
            },
            extraSensitiveLiterals = extraLiterals,
            nowMs = fixedNowMs,
            versionName = "111.11.21.1",
            versionCode = 111
        )
        assertEquals(8, rawSummary.entryCount)
        assertTrue(rawSummary.carHardwareHasPersistedData)
        val rawEntries = unzipEntries(rawOut.toByteArray())
        assertEquals(expectedEntries, rawEntries.keys)

        val rawManifest = rawEntries.getValue(DiagnosticBundleExporter.ENTRY_MANIFEST_JSON)
        assertTrue(rawManifest.contains("\"banditCh19Excluded\": true"))

        val rawAllText = rawEntries.values.joinToString("\n")
        // Secrets STILL redacted in FULL_RAW
        assertFalse(rawAllText.contains(fakeApiKey))
        assertFalse(rawAllText.contains(fakeBearer))
        assertFalse(rawAllText.contains("user:pass@"))
        assertFalse(rawAllText.contains("tok999"))
        // PII/location/hardware preserved in FULL_RAW
        assertTrue(rawAllText.contains("41.0534"))
        assertTrue(rawAllText.contains("-73.5387"))
        assertTrue(rawAllText.contains(sampleMac))
        assertTrue(rawAllText.contains(sampleVin))
        assertTrue(rawAllText.contains("odoM=42150.5"))
        assertTrue(rawAllText.contains("navigate home"))
        assertTrue(rawAllText.contains(privateAddress))
        assertTrue(rawAllText.contains(privatePlace))
        DIAGNOSTICS_CH19_QUIPS.forEach { quip ->
            assertFalse("Bandit CH 19 quip leaked into raw bundle: $quip", rawAllText.contains(quip, ignoreCase = true))
        }
    }

    // -------------------------------------------------------------------------
    // 2. Universal Road Formatter, 13 Crossings & Plain Cluster Fallback
    // -------------------------------------------------------------------------

    @Test
    fun universalRoadFormatter_enforcesBug05OrderingAndBareStateStrip() {
        val i287 = UniversalRoadFormatter.formatRoad(
            raw = "Cross Westchester Expy E • I-287 E",
            supportsRouteShields = true,
            preserveHouseNumber = false
        )
        assertEquals("I-287 E • Cross Westchester Expy", i287.plainText)
        assertEquals(1, i287.badges.size)
        assertEquals(RouteBadgeKind.INTERSTATE, i287.badges.first().kind)
        assertEquals("287", i287.badges.first().routeNumber)
        assertEquals("E", i287.badges.first().direction)

        val bryant = UniversalRoadFormatter.formatRoad(
            raw = "County Hwy 153 • Bryant Ave",
            supportsRouteShields = true,
            preserveHouseNumber = false
        )
        assertEquals("Bryant Ave • CH 153", bryant.plainText)
        assertEquals(1, bryant.badges.size)
        assertEquals(RouteBadgeKind.COUNTY_ROUTE, bryant.badges.first().kind)
        assertEquals("153", bryant.badges.first().routeNumber)

        val i95 = UniversalRoadFormatter.formatRoad(
            raw = "New York • I-95 S",
            supportsRouteShields = true,
            preserveHouseNumber = false
        )
        assertEquals("I-95 S", i95.plainText)
        assertEquals(1, i95.badges.size)
        assertEquals(RouteBadgeKind.INTERSTATE, i95.badges.first().kind)
    }

    @Test
    fun universalRoadFormatter_coversAll13CrossingsAndRewritesCuomoAndMcbToTappanZee() {
        val tunnels = listOf(
            "Queens-Midtown Tunnel" to "QMT",
            "Lincoln Tunnel" to "LINCOLN TNL",
            "Hugh L. Carey Tunnel" to "BBT",
            "Holland Tunnel" to "HOLLAND"
        )
        tunnels.forEach { (raw, _) ->
            val display = UniversalRoadFormatter.formatRoad(raw, supportsRouteShields = true)
            assertEquals("Expected TUNNEL_CROSSING for '$raw'", RouteBadgeKind.TUNNEL_CROSSING, display.badges.single().kind)
            assertEquals("TNL", display.badges.single().plainPrefix)
        }

        val bridges = listOf(
            "Tappan Zee Bridge",
            "Outerbridge Crossing",
            "Manhattan Bridge",
            "Brooklyn Bridge",
            "Williamsburg Bridge",
            "Ed Koch Queensboro Bridge",
            "George Washington Bridge",
            "Triborough Bridge",
            "Verrazzano-Narrows Bridge"
        )
        bridges.forEach { raw ->
            val display = UniversalRoadFormatter.formatRoad(raw, supportsRouteShields = true)
            assertEquals("Expected BRIDGE_CROSSING for '$raw'", RouteBadgeKind.BRIDGE_CROSSING, display.badges.single().kind)
            assertEquals("BRG", display.badges.single().plainPrefix)
        }

        listOf(
            "Governor Mario M. Cuomo Bridge",
            "Mario Cuomo Bridge",
            "MCB",
            "Governor Mario M. Cuomo Bridge East"
        ).forEach { alias ->
            val rewritten = UniversalRoadFormatter.rewriteTappanZeeAliases(alias)
            assertTrue("Expected Tappan Zee Bridge rewrite for '$alias', got '$rewritten'", rewritten.contains("Tappan Zee Bridge"))
            assertFalse("Rewrite must never keep Cuomo: '$rewritten'", rewritten.contains("Cuomo", ignoreCase = true))
            assertFalse("Rewrite must never keep MCB: '$rewritten'", Regex("""\bMCB\b""", RegexOption.IGNORE_CASE).containsMatchIn(rewritten))

            val formatted = UniversalRoadFormatter.formatRoad(alias, supportsRouteShields = true)
            assertTrue(formatted.plainText.startsWith("Tappan Zee Bridge"))
            assertEquals(RouteBadgeKind.BRIDGE_CROSSING, formatted.badges.single().kind)
            assertFalse(formatted.plainText.contains("Cuomo", ignoreCase = true))
            assertFalse(Regex("""\bMCB\b""", RegexOption.IGNORE_CASE).containsMatchIn(formatted.plainText))
        }
    }

    @Test
    fun universalRoadFormatter_capsUsAndCanadaShieldsAt2_handlesUnknownAndClusterPlainFallback() {
        val multi = UniversalRoadFormatter.formatRoad(
            raw = "I-287 E • US-1 N • ON-401 E • Trans-Canada Hwy 1",
            supportsRouteShields = true
        )
        assertTrue("Shield count must be capped at 2, got ${multi.badges.size}", multi.badges.size <= UniversalRoadFormatter.MAX_CONCURRENT_SHIELDS)
        assertEquals(2, multi.badges.size)
        assertEquals(RouteBadgeKind.INTERSTATE, multi.badges.first().kind)

        val unknown = UniversalRoadFormatter.formatRoad("Unknown", supportsRouteShields = true)
        assertEquals("Unknown", unknown.plainText)
        assertTrue(unknown.badges.isEmpty())

        assertEquals("Bryant Ave • CH 153", ClusterNavigationController.formatClusterPlainRoad("County Hwy 153 • Bryant Ave"))
        assertEquals("", ClusterNavigationController.formatClusterPlainRoad("Unknown"))
        assertEquals("", ClusterNavigationController.formatClusterPlainRoad("   "))

        // Legacy formatter compatibility intact
        assertEquals("Bryant Ave", AddressDisplayFormatter.stripHouseNumber("45 Bryant Ave"))
        assertEquals("I-287 E", AddressDisplayFormatter.formatCurrentRoadForDisplay("I-287 E", ActiveNavigationState()))
    }

    // -------------------------------------------------------------------------
    // 3. Session Band Pills (`-` Zero-Count, Locked Min-Width, Summary Intact)
    // -------------------------------------------------------------------------

    @Test
    fun sessionBandPills_formatDashAndOverflow_clampToSlot_andKeepUltraCompactSummary() {
        assertEquals("Ka -", DrivingSessionPanelView.formatSessionBandPillText("Ka", 0))
        assertEquals("K 1", DrivingSessionPanelView.formatSessionBandPillText("K", 1))
        assertEquals("M 99+", DrivingSessionPanelView.formatSessionBandPillText("M", 120))

        assertEquals(
            44,
            DrivingSessionPanelView.computeLockedBandPillMinWidthPx(
                maxSampleTextWidthPx = 54f,
                horizontalPaddingPx = 8,
                maxSlotWidthPx = 44
            )
        )
        assertEquals(
            48,
            DrivingSessionPanelView.computeLockedBandPillMinWidthPx(
                maxSampleTextWidthPx = 39.2f,
                horizontalPaddingPx = 8,
                maxSlotWidthPx = 64
            )
        )

        assertEquals(
            "01:00 • AVG 45 • MAX 62",
            DrivingSessionPanelView.formatUltraCompactSingleRowSummary(
                elapsedMs = 60_000L,
                avgSpeedMph = 45.0,
                maxSpeedMph = 62.0
            )
        )
    }

    // -------------------------------------------------------------------------
    // 4. Work-Garage-Safe 2s Per-Source Solid-Lock Garage Mute Release (e)
    // -------------------------------------------------------------------------

    @Test
    fun garageMutePerSourceSolidLock_rejectsSporadicOrShort_andReleasesForEachSourceAt0Mph() {
        val empty = GpsSignalLossMonitor.SolidLockSourceStreak()

        // Sporadic pings (> 1_500ms gap) reset back to 1
        val t0 = 10_000L
        val s1 = GpsSignalLossMonitor.updateSolidLockSourceStreak(empty, isSolidNow = true, nowMs = t0)
        val sGap = GpsSignalLossMonitor.updateSolidLockSourceStreak(s1, isSolidNow = true, nowMs = t0 + 1_600L)
        assertEquals(1, sGap.consecutiveTicks)
        assertFalse(
            GpsSignalLossMonitor.shouldReleaseGarageMuteOnPerSourceSolidLock(
                phoneGnss = sGap,
                carLoc = empty,
                detectorGps = empty,
                nowMs = t0 + 1_600L
            )
        )

        // 3 consecutive ticks spanning < 2_000ms do NOT release yet
        val t1 = t0 + 900L
        val t2 = t0 + 1_800L
        val fastPhone = GpsSignalLossMonitor.updateSolidLockSourceStreak(
            GpsSignalLossMonitor.updateSolidLockSourceStreak(s1, true, t1),
            true,
            t2
        )
        assertEquals(3, fastPhone.consecutiveTicks)
        assertFalse(
            GpsSignalLossMonitor.shouldReleaseGarageMuteOnPerSourceSolidLock(
                phoneGnss = fastPhone,
                carLoc = empty,
                detectorGps = empty,
                nowMs = t2
            )
        )

        // 2 ticks spanning >= 2_000ms (with gap > 1_500ms or < 3 ticks) do NOT release
        val twoTick = GpsSignalLossMonitor.updateSolidLockSourceStreak(s1, true, t0 + 1_200L)
        assertFalse(
            GpsSignalLossMonitor.isSolidLockStreakQualified(twoTick, nowMs = t0 + 2_200L)
        )

        // Qualified streak (>= 3 ticks, <= 1_500ms gap, >= 2_000ms hold, <= 1_500ms recency)
        val qualified = GpsSignalLossMonitor.updateSolidLockSourceStreak(
            GpsSignalLossMonitor.updateSolidLockSourceStreak(
                GpsSignalLossMonitor.updateSolidLockSourceStreak(empty, true, t0),
                true,
                t0 + 1_000L
            ),
            true,
            t0 + 2_000L
        )
        assertEquals(3, qualified.consecutiveTicks)

        // Independent release for EACH single source (Phone-only, CAR_LOC-only, Detector-only)
        assertTrue(
            GpsSignalLossMonitor.shouldReleaseGarageMuteOnPerSourceSolidLock(
                phoneGnss = qualified,
                carLoc = empty,
                detectorGps = empty,
                nowMs = t0 + 2_000L
            )
        )
        assertTrue(
            GpsSignalLossMonitor.shouldReleaseGarageMuteOnPerSourceSolidLock(
                phoneGnss = empty,
                carLoc = qualified,
                detectorGps = empty,
                nowMs = t0 + 2_000L
            )
        )
        assertTrue(
            GpsSignalLossMonitor.shouldReleaseGarageMuteOnPerSourceSolidLock(
                phoneGnss = empty,
                carLoc = empty,
                detectorGps = qualified,
                nowMs = t0 + 2_000L
            )
        )

        // Stale recency (> 1_500ms after last solid tick) no longer qualifies
        assertFalse(
            GpsSignalLossMonitor.shouldReleaseGarageMuteOnPerSourceSolidLock(
                phoneGnss = qualified,
                carLoc = empty,
                detectorGps = empty,
                nowMs = t0 + 3_600L
            )
        )

        // Transition guard clears active garage mute immediately on per-source solid lock release
        val releasedState = RadarForegroundService.resolveEffectiveGpsLossTransitionState(
            nextState = GpsLossMuteState(isGpsLost = true, isMutedForGpsLoss = true),
            isNextGeofenceGarage = true,
            isNextSavedGarage = true,
            retainNextSavedZoneMute = true,
            isSimulationIsolationActive = false,
            hasLivePhoneGnssFix = true,
            movingFalseGarageGuarded = false,
            isDetectorGpsLost = true,
            isDetectorGpsLostInMatchingGarageZone = true,
            hasPerSourceSolidLockRelease = true
        )
        assertFalse(releasedState.isGpsLost)
        assertFalse(releasedState.isMutedForGpsLoss)
    }

    // -------------------------------------------------------------------------
    // 5. Moving-Speed City Parallel-Street Blip Rejection (e)
    // -------------------------------------------------------------------------

    @Test
    fun movingCityParallelStreetBlipGuard_rejectsMisalignedBlipsAndAllowsRouteTurnOrStepAdvance() {
        // Rejects misaligned Scott Circle / Soundview Ave blips at 20-27 mph going straight
        assertTrue(
            RadarForegroundService.shouldRejectMovingCityParallelStreetBlip(
                speedMph = 24.0,
                currentCommittedStreet = "Prospect St",
                candidateStreet = "Soundview Ave",
                activeRouteStepRoad = "Prospect St",
                headingDeltaFromCommittedDeg = 8.0,
                stepIndexAdvanced = false,
                consecutiveCandidateTicks = 1
            )
        )
        assertTrue(
            RadarForegroundService.shouldRejectMovingCityParallelStreetBlip(
                speedMph = 27.0,
                currentCommittedStreet = "White Plains Rd",
                candidateStreet = "Scott Circle",
                activeRouteStepRoad = "White Plains Rd",
                headingDeltaFromCommittedDeg = 35.0,
                stepIndexAdvanced = false,
                consecutiveCandidateTicks = 1
            )
        )

        // Allows active-route step match
        assertFalse(
            RadarForegroundService.shouldRejectMovingCityParallelStreetBlip(
                speedMph = 24.0,
                currentCommittedStreet = "Prospect St",
                candidateStreet = "Soundview Ave",
                activeRouteStepRoad = "Soundview Ave",
                headingDeltaFromCommittedDeg = 8.0,
                stepIndexAdvanced = false,
                consecutiveCandidateTicks = 1
            )
        )

        // Allows sharp turn (> 45 deg)
        assertFalse(
            RadarForegroundService.shouldRejectMovingCityParallelStreetBlip(
                speedMph = 22.0,
                currentCommittedStreet = "Prospect St",
                candidateStreet = "Soundview Ave",
                activeRouteStepRoad = "Prospect St",
                headingDeltaFromCommittedDeg = 60.0,
                stepIndexAdvanced = false,
                consecutiveCandidateTicks = 1
            )
        )

        // Allows stepIndexAdvanced == true
        assertFalse(
            RadarForegroundService.shouldRejectMovingCityParallelStreetBlip(
                speedMph = 20.0,
                currentCommittedStreet = "Prospect St",
                candidateStreet = "Soundview Ave",
                activeRouteStepRoad = "Prospect St",
                headingDeltaFromCommittedDeg = 5.0,
                stepIndexAdvanced = true,
                consecutiveCandidateTicks = 1
            )
        )
    }

    // -------------------------------------------------------------------------
    // 6. Turn-Advance, Watchdog Case-0, ETA Clamp & <= 150 ft Arrival Badge (e)
    // -------------------------------------------------------------------------

    @Test
    fun directionalTurnAdvance_watchdogCase0_etaClamp_andArrivalBadgeRules() {
        // NavigatorHolder does NOT prematurely advance a directional turn before the vertex outside 9.0 m blind fallback
        assertEquals(9.0, NavigatorHolder.DIRECTIONAL_TURN_BLIND_FALLBACK_RADIUS_METERS, 0.0001)
        assertFalse(
            NavigatorHolder.shouldAdvanceActiveManeuverStep(
                maneuverDirection = ManeuverDirection.LEFT,
                distanceToManeuverMeters = 18.0,
                projectedProgressMeters = null,
                stepTargetOffsetMeters = null,
                vehicleBearingDeg = null,
                approachLegBearingDeg = null,
                nextLegBearingDeg = null
            )
        )
        assertTrue(
            NavigatorHolder.shouldAdvanceActiveManeuverStep(
                maneuverDirection = ManeuverDirection.LEFT,
                distanceToManeuverMeters = 8.5,
                projectedProgressMeters = null,
                stepTargetOffsetMeters = null,
                vehicleBearingDeg = null,
                approachLegBearingDeg = null,
                nextLegBearingDeg = null
            )
        )
        // With projection present, approaching before anchor (+8m) must NOT advance
        assertFalse(
            NavigatorHolder.shouldAdvanceActiveManeuverStep(
                maneuverDirection = ManeuverDirection.RIGHT,
                distanceToManeuverMeters = 8.0,
                projectedProgressMeters = 100.0,
                stepTargetOffsetMeters = 104.0,
                vehicleBearingDeg = null,
                approachLegBearingDeg = 0.0,
                nextLegBearingDeg = 90.0
            )
        )

        // TbtStepWatchdog Case-0 blocks < 25 m bypass on directional turns
        val watchdog = TbtStepWatchdog()
        val blockedAction = watchdog.evaluateStep(
            stepIndex = 1,
            totalSteps = 5,
            distanceToManeuverMeters = 20.0,
            distanceToNextManeuverMeters = 180.0,
            speedMph = 18.0,
            vehicleBearingDeg = 0.0,
            nextLegBearingDeg = 90.0,
            currentLegBearingDeg = 0.0,
            nowMs = 1_000L,
            projectedProgressMeters = 90.0,
            stepCumulativeOffsetMeters = 110.0,
            maneuverDirection = ManeuverDirection.RIGHT
        )
        assertEquals(TbtWatchdogAction.None, blockedAction)

        // ETA clamp rules
        assertEquals(60, NavigatorHolder.clampDisplayedRemainingSeconds(remainingSeconds = 20, remainingMeters = 300.0, remainingTurnManeuvers = 0))
        assertEquals(1, NavigatorHolder.clampDisplayedRemainingSeconds(remainingSeconds = 0, remainingMeters = 80.0, remainingTurnManeuvers = 0))
        assertEquals(60, NavigatorHolder.clampDisplayedRemainingSeconds(remainingSeconds = 0, remainingMeters = 20.0, remainingTurnManeuvers = 1))
        assertEquals(0, NavigatorHolder.clampDisplayedRemainingSeconds(remainingSeconds = 0, remainingMeters = 20.0, remainingTurnManeuvers = 0))

        // Arrival badge requires <= 150 ft on ARRIVE steps
        val arriveClose = NavStepPreview(
            instruction = "Arrive at destination",
            roadName = "Main St",
            distanceMeters = 45,
            remainingMeters = 45,
            remainingSeconds = 10,
            maneuverDirection = ManeuverDirection.ARRIVE
        )
        val arriveFar = NavStepPreview(
            instruction = "Arrive at destination",
            roadName = "Main St",
            distanceMeters = 60,
            remainingMeters = 60,
            remainingSeconds = 15,
            maneuverDirection = ManeuverDirection.ARRIVE
        )
        val midTurnClose = NavStepPreview(
            instruction = "Turn left onto Main St",
            roadName = "Main St",
            distanceMeters = 20,
            remainingMeters = 20,
            remainingSeconds = 60,
            maneuverDirection = ManeuverDirection.LEFT
        )
        assertTrue(TurnManeuverHudView.isArrivalBadgeState(arriveClose))
        assertFalse(TurnManeuverHudView.isArrivalBadgeState(arriveFar))
        assertFalse(TurnManeuverHudView.isArrivalBadgeState(midTurnClose))
    }

    private fun unzipEntries(zipBytes: ByteArray): Map<String, String> {
        val result = LinkedHashMap<String, String>()
        ZipInputStream(ByteArrayInputStream(zipBytes)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                val content = zis.readBytes().toString(Charsets.UTF_8)
                result[entry.name] = content
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
        assertNotNull(result)
        return result
    }
}
