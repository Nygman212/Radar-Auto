package com.example

import com.example.auto.HeadingSmoother
import com.example.auto.RadarNavHudBinder
import com.example.auto.RadarNavSurfaceController
import com.example.db.AlertHistoryEntity
import com.example.db.AlertSource
import com.example.db.AutoMuteZoneEntity
import com.example.heatmap.HeatmapOsmdroidOverlay
import com.example.heatmap.RadarHeatmapTileProvider
import com.example.phone.computePhoneRouteOverlaySignature
import com.example.phone.resolvePhoneActiveRlcCamerasForRoadControlFilter
import com.example.phone.resolvePhoneEventAlphaIfVisible
import com.example.phone.resolvePhoneRenderableTrafficCameras
import com.example.phone.shouldKeepPhoneMapActive
import com.example.phone.shouldReorderCarMarkerToTargetSlot
import com.example.service.ApiKeyVault
import com.example.service.ExternalRoadControlNode
import com.example.service.MasterBackupManager
import com.example.service.RadarForegroundService
import com.example.service.RoadControlLearningEngine
import com.example.state.AaDisplayShapeClass
import com.example.state.AaVehicleDisplayConfig
import com.example.state.AaViewportDiagnosticsSnapshot
import com.example.state.ActiveCameraAlert
import com.example.state.AlertEncounter
import com.example.state.EvTelemetryState
import com.example.state.LatLngPoint
import com.example.state.MapStyleMode
import com.example.state.RadarAppState
import com.example.state.RadarBand
import com.example.state.RadarBandDashboardState
import com.example.state.RadarCommand
import com.example.state.RadarDirection
import com.example.state.RadarHudSettings
import com.example.state.RoadControlType
import com.example.state.RouteDestination
import com.example.state.TelemetryTripEndReason
import com.example.state.TrafficCamera
import com.example.state.TrafficCameraType
import com.example.state.TrafficIncident
import com.example.state.TrafficIncidentCategory
import com.example.state.UnidenAlert
import com.example.state.VehicleAvatarModel
import com.example.state.VehiclePaintColor
import com.example.state.VehicleProfile
import com.example.state.ViewportBoundsPx
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Pure-JVM JUnit 4 verification suite for Step 117.11.21.7 Final (Build 117).
 *
 * Strictly zero Robolectric, zero `android.graphics.*`, zero `Overlay.<clinit>`,
 * and zero `AutoViewportMetrics` constructors.
 */
class Step11217OptVerificationTest {

    // -------------------------------------------------------------------------
    // Test 1: C2-OPUS-01 + C2-AUD-17 + C2-OPT-29
    // -------------------------------------------------------------------------
    @Test
    fun `test 1 - profile and in-memory gps preserve settings version and hydration honors gps and 30-field avatar projection`() {
        RadarAppState.resetSessionLifecycleForTest()
        val v0 = RadarAppState.currentSettingsVersion()
        val machE = VehicleProfile.presetMachE(
            paintColor = VehiclePaintColor.GRABBER_BLUE
        )
        RadarAppState.applyActiveVehicleProfile(machE)
        assertEquals(
            "applyActiveVehicleProfile must not increment settingsMutationVersion",
            v0,
            RadarAppState.currentSettingsVersion()
        )

        RadarAppState.updateLastValidGpsFixInMemory(26.3683, -80.1289)
        assertEquals(
            "updateLastValidGpsFixInMemory must not increment settingsMutationVersion",
            v0,
            RadarAppState.currentSettingsVersion()
        )

        val saved = RadarHudSettings(
            lastValidGpsLat = 25.0000,
            lastValidGpsLng = -80.0000,
            vehicleAvatarModel = VehicleAvatarModel.FLEX,
            vehiclePaintColor = VehiclePaintColor.OXFORD_WHITE
        )
        val expectedAppearance = machE.toAvatarAppearance()
        val projected = RadarAppState.projectProfileAppearanceOntoSettings(saved, machE)
        assertEquals(expectedAppearance.model, projected.vehicleAvatarModel)
        assertEquals(expectedAppearance.paintColor, projected.vehiclePaintColor)
        assertEquals(expectedAppearance.effectiveStripeStyle, projected.vehicleStripeStyle)
        assertEquals(expectedAppearance.mustangBodyStyle, projected.mustangBodyStyle)
        assertEquals(expectedAppearance.convertibleSoftTopColor, projected.convertibleSoftTopColor)
        assertEquals(expectedAppearance.convertibleInteriorColor, projected.convertibleInteriorColor)
        assertEquals(expectedAppearance.convertibleRoofMode, projected.convertibleRoofMode)
        assertEquals(expectedAppearance.clampedConvertibleMinTempF, projected.convertibleMinTempF)
        assertEquals(expectedAppearance.flexRoofFinish, projected.flexRoofFinish)
        assertEquals(expectedAppearance.flexRoofRails, projected.flexRoofRails)
        assertEquals(expectedAppearance.lucidRoofStyle, projected.lucidRoofStyle)
        assertEquals(expectedAppearance.lucidRoofArchTrim, projected.lucidRoofArchTrim)
        assertEquals(expectedAppearance.mysteryVehicleVariant, projected.mysteryVehicleVariant)
        assertEquals(expectedAppearance.mysteryTestAnimationsEnabled, projected.mysteryTestAnimationsEnabled)
        assertEquals(expectedAppearance.genericRoofStyle, projected.genericRoofStyle)
        assertEquals(expectedAppearance.sunroofPanelType, projected.sunroofPanelType)
        assertEquals(expectedAppearance.roofCargoBoxStyle, projected.roofCargoBoxStyle)
        assertEquals(expectedAppearance.headlightTemp, projected.headlightTemp)
        assertEquals(expectedAppearance.pickupCabStyle, projected.pickupCabStyle)
        assertEquals(expectedAppearance.pickupBedLength, projected.pickupBedLength)
        assertEquals(expectedAppearance.specialModEnabled, projected.specialModEnabled)
        assertEquals(expectedAppearance.riderHelmetColor, projected.riderHelmetColor)
        assertEquals(expectedAppearance.customBodyColorHex, projected.customBodyColorHex)
        assertEquals(expectedAppearance.customStripeColorHex, projected.customStripeColorHex)
        assertEquals(expectedAppearance.paintFinish, projected.paintFinish)
        assertEquals(expectedAppearance.reactiveBrakeLightsEnabled, projected.reactiveBrakeLightsEnabled)
        assertEquals(expectedAppearance.reactiveAlertHaloMode, projected.reactiveAlertHaloMode)
        assertEquals(expectedAppearance.reactiveSlipstreamEnabled, projected.reactiveSlipstreamEnabled)
        assertEquals(expectedAppearance.clampedReactiveSlipstreamMinMph, projected.reactiveSlipstreamMinMph)
        assertEquals(machE.clusterTelemetryMode, projected.clusterTelemetryMode)

        assertTrue(
            "hydrateSettingsIfUnchanged must succeed when settings version stayed v0",
            RadarAppState.hydrateSettingsIfUnchanged(v0, saved)
        )
        val hydrated = RadarAppState.settings.value
        assertEquals(26.3683, hydrated.lastValidGpsLat!!, 1e-6)
        assertEquals(-80.1289, hydrated.lastValidGpsLng!!, 1e-6)
        assertEquals(VehicleAvatarModel.MACH_E, hydrated.vehicleAvatarModel)
        assertEquals(VehiclePaintColor.GRABBER_BLUE, hydrated.vehiclePaintColor)

        // Disk persistence throttle: < 5,000 m & < 300,000 ms => false; past either => true
        assertFalse(
            RadarForegroundService.shouldPersistLastValidGpsFixToDisk(
                prevDiskLat = 26.3683,
                prevDiskLng = -80.1289,
                prevDiskPersistElapsedMs = 1_000L,
                newLat = 26.3690,
                newLng = -80.1290,
                nowElapsedMs = 299_000L
            )
        )
        assertTrue(
            RadarForegroundService.shouldPersistLastValidGpsFixToDisk(
                prevDiskLat = 26.3683,
                prevDiskLng = -80.1289,
                prevDiskPersistElapsedMs = 1_000L,
                newLat = 26.3690,
                newLng = -80.1290,
                nowElapsedMs = 301_000L
            )
        )
        assertTrue(
            RadarForegroundService.shouldPersistLastValidGpsFixToDisk(
                prevDiskLat = 26.3683,
                prevDiskLng = -80.1289,
                prevDiskPersistElapsedMs = 1_000L,
                newLat = 26.4283, // ~6.7 km north
                newLng = -80.1289,
                nowElapsedMs = 5_000L
            )
        )
    }

    // -------------------------------------------------------------------------
    // Test 2: C2-AUD-11 + C2-AUD-12
    // -------------------------------------------------------------------------
    @Test
    fun `test 2 - standalone passenger override lifecycle and FinishCarApp cold-start bypass`() {
        RadarAppState.resetSessionLifecycleForTest()
        assertFalse(RadarAppState.carSessionActive.value)

        RadarAppState.confirmPassengerOverride()
        assertTrue(RadarAppState.passengerOverrideConfirmed.value)

        RadarAppState.updatePassengerMotionSpeedSample(
            speedMph = 18.0,
            accuracyMeters = 4.0f,
            isCarHardwareSpeed = false,
            nowMs = 1_000L
        )
        assertTrue(
            "Standalone passenger override must survive motion sample when !carSessionActive",
            RadarAppState.passengerOverrideConfirmed.value
        )

        RadarAppState.evaluatePassengerMotionLockStaleness(nowMs = 60_000L)
        assertTrue(
            "Standalone passenger override must survive staleness eval when !carSessionActive",
            RadarAppState.passengerOverrideConfirmed.value
        )

        RadarAppState.notifyTelemetryTripEnded(TelemetryTripEndReason.END_TRIP_ACTION)
        assertFalse(
            "Passenger override must clear on END_TRIP_ACTION",
            RadarAppState.passengerOverrideConfirmed.value
        )

        RadarAppState.confirmPassengerOverride()
        assertTrue(RadarAppState.passengerOverrideConfirmed.value)
        RadarAppState.onCarDisconnected()
        assertFalse(
            "Passenger override must clear immediately on onCarDisconnected()",
            RadarAppState.passengerOverrideConfirmed.value
        )

        // FinishCarApp bypasses pending cold-start queue when service is stopped
        RadarAppState.setServiceRunning(false)
        RadarAppState.setCommandCollectorAttached(false)
        RadarAppState.drainPendingColdStartCommands()
        RadarAppState.dispatch(RadarCommand.FinishCarApp)
        assertTrue(
            "FinishCarApp must never be enqueued in pendingColdStartCommands",
            RadarAppState.drainPendingColdStartCommands().isEmpty()
        )
    }

    // -------------------------------------------------------------------------
    // Test 3: C2-OPUS-02 + C2-OPT-21 + C2-OPT-31 + C2-AUD-18
    // -------------------------------------------------------------------------
    @Test
    fun `test 3 - band lock across interleaved K alert, EV heartbeat, telemetry throttle, and raw speed write`() {
        var state = RadarBandDashboardState()
        for (t in longArrayOf(0L, 2_000L, 4_000L, 6_000L)) {
            state = RadarAppState.computeNextBandDashboardState(
                current = state,
                alert = UnidenAlert(
                    id = "ka_lock",
                    band = RadarBand.KA,
                    frequencyGhz = 34.700,
                    signalBars = 6,
                    maxBars = 8,
                    direction = RadarDirection.FRONT,
                    isMuted = false,
                    timestampMs = t
                ),
                nowMs = t
            )
        }
        val afterInterleavedK = RadarAppState.computeNextBandDashboardState(
            current = state,
            alert = UnidenAlert(
                id = "k_interleaved",
                band = RadarBand.K,
                frequencyGhz = 24.150,
                signalBars = 3,
                maxBars = 8,
                direction = RadarDirection.REAR,
                isMuted = false,
                timestampMs = 6_200L
            ),
            nowMs = 6_200L
        )
        assertTrue(afterInterleavedK.kaBand.isActive)
        assertEquals(6, afterInterleavedK.kaBand.signalBars)
        assertTrue(afterInterleavedK.kBand.isActive)
        assertEquals(3, afterInterleavedK.kBand.signalBars)

        // EV telemetry 60,000 ms heartbeat when semantically equal
        val evBase = EvTelemetryState(
            batteryPercent = 72.0f,
            currentRangeMiles = 200.0,
            isElectricSourceActive = true,
            updatedAtMs = 10_000L
        )
        assertFalse(
            RadarAppState.shouldPublishEvTelemetry(
                published = evBase,
                candidate = evBase.copy(updatedAtMs = 69_999L)
            )
        )
        assertTrue(
            RadarAppState.shouldPublishEvTelemetry(
                published = evBase,
                candidate = evBase.copy(updatedAtMs = 70_000L)
            )
        )

        // Back-to-back telemetry packets update StateFlow synchronously while LiveData throttles < 1,000 ms
        RadarAppState.resetTelemetryStats()
        RadarAppState.recordTelemetryPacket(isAlert = true, nowMs = 10_000L)
        RadarAppState.recordTelemetryPacket(isAlert = false, nowMs = 10_000L)
        assertEquals(2L, RadarAppState.telemetryStats.value.packetsReceived)
        assertEquals(1L, RadarAppState.telemetryStats.value.alertsParsed)
        assertTrue(
            RadarAppState.shouldPublishTelemetryStatsLiveData(
                previousPacketsReceived = 0L,
                lastPublishedAtMs = 0L,
                nowMs = 10_000L
            )
        )
        assertFalse(
            RadarAppState.shouldPublishTelemetryStatsLiveData(
                previousPacketsReceived = 1L,
                lastPublishedAtMs = 10_000L,
                nowMs = 10_500L
            )
        )
        assertTrue(
            RadarAppState.shouldPublishTelemetryStatsLiveData(
                previousPacketsReceived = 1L,
                lastPublishedAtMs = 10_000L,
                nowMs = 11_000L
            )
        )

        // Raw location speed write gate for DR/tunnel paths
        assertNull(
            RadarAppState.resolveRawLocationSpeedWrite(
                applyRawSpeed = false,
                hasSpeed = true,
                rawMph = 61.0,
                currentMph = 50.0
            )
        )
        assertEquals(
            61.0,
            RadarAppState.resolveRawLocationSpeedWrite(
                applyRawSpeed = true,
                hasSpeed = true,
                rawMph = 61.0,
                currentMph = 50.0
            )!!,
            1e-6
        )
    }

    // -------------------------------------------------------------------------
    // Test 4: C1-OPUS-01 + C1-OPT-06
    // -------------------------------------------------------------------------
    @Test
    fun `test 4 - external road control loader distinguishes empty from corrupt json and counts consistently`() {
        val tempDir = Files.createTempDirectory("step11217_rc_").toFile()
        try {
            val missingFile = File(tempDir, "missing.json")
            val missingLoaded = RoadControlLearningEngine.loadPersistedExternalNodesOrNull(missingFile)
            assertNotNull(missingLoaded)
            assertTrue(missingLoaded!!.isEmpty())
            assertTrue(RoadControlLearningEngine.shouldPersistMergedExternalNodes(missingLoaded))

            val zeroByteFile = File(tempDir, "zero.json").apply { createNewFile() }
            val zeroLoaded = RoadControlLearningEngine.loadPersistedExternalNodesOrNull(zeroByteFile)
            assertNotNull(zeroLoaded)
            assertTrue(zeroLoaded!!.isEmpty())
            assertTrue(RoadControlLearningEngine.shouldPersistMergedExternalNodes(zeroLoaded))

            val emptyValidFile = File(tempDir, "empty_valid.json").apply {
                writeText("""{"version":1,"nodes":[]}""")
            }
            val emptyValidLoaded = RoadControlLearningEngine.loadPersistedExternalNodesOrNull(emptyValidFile)
            assertNotNull(emptyValidLoaded)
            assertTrue(emptyValidLoaded!!.isEmpty())
            assertTrue(RoadControlLearningEngine.shouldPersistMergedExternalNodes(emptyValidLoaded))

            val corruptFile = File(tempDir, "corrupt.json").apply {
                writeText("""{"version":1,"nodes":[{"id":"n1","controlType":"STOP_SIGN"""")
            }
            val corruptLoaded = RoadControlLearningEngine.loadPersistedExternalNodesOrNull(corruptFile)
            assertNull("Corrupt non-empty cache must return null", corruptLoaded)
            assertFalse(RoadControlLearningEngine.shouldPersistMergedExternalNodes(corruptLoaded))

            val validFile = File(tempDir, "valid.json")
            val nodes = listOf(
                ExternalRoadControlNode(
                    id = "stop_1",
                    controlType = RoadControlType.STOP_SIGN,
                    latitude = 26.3680,
                    longitude = -80.1280,
                    roadName = "Palmetto Park Rd"
                ),
                ExternalRoadControlNode(
                    id = "sig_2",
                    controlType = RoadControlType.TRAFFIC_LIGHT,
                    latitude = 26.3690,
                    longitude = -80.1290,
                    roadName = "Federal Hwy"
                ),
                ExternalRoadControlNode(
                    id = "stop_3",
                    controlType = RoadControlType.STOP_SIGN,
                    latitude = 26.3700,
                    longitude = -80.1300,
                    roadName = "2nd Ave"
                )
            )
            assertTrue(RoadControlLearningEngine.savePersistedExternalNodes(validFile, nodes))
            assertEquals(
                RoadControlLearningEngine.loadPersistedExternalNodes(validFile).size,
                RoadControlLearningEngine.countPersistedExternalNodes(validFile)
            )
            assertEquals(3, RoadControlLearningEngine.countPersistedExternalNodes(validFile))
        } finally {
            tempDir.deleteRecursively()
        }
    }

    // -------------------------------------------------------------------------
    // Test 5: C1-AUD-06 + C1-AUD-07 + C1-OPT-13
    // -------------------------------------------------------------------------
    @Test
    fun `test 5 - master backup staged commit preserves crash ring buffer, sweeps orphan stages, and rejects zip traversal`() {
        val tempDir = Files.createTempDirectory("step11217_mb_").toFile()
        try {
            val filesDir = File(tempDir, "files").apply { mkdirs() }
            val stagedDir = File(tempDir, "staged").apply { mkdirs() }

            val crashRing = File(filesDir, "radarhud_crash_ring_buffer.json").apply {
                writeText("""{"events":[1]}""")
            }
            val staleSidecar = File(filesDir, "stale_sidecar.json").apply {
                writeText("""{"stale":true}""")
            }
            File(stagedDir, "fresh_sidecar.json").apply {
                writeText("""{"fresh":true}""")
            }

            val restoredCount = MasterBackupManager.commitStagedFilesDirContent(
                filesDir = filesDir,
                stagedFilesDirRoot = stagedDir
            )
            assertEquals(1, restoredCount)
            assertTrue(File(filesDir, "fresh_sidecar.json").isFile)
            assertFalse(staleSidecar.exists())
            assertTrue(crashRing.isFile)
            assertEquals("""{"events":[1]}""", crashRing.readText())

            // Orphan stage sweep spares activeStageDirName
            val orphanStage = File(filesDir, ".mb_restore_orphan").apply {
                mkdirs()
                File(this, "leftover.json").writeText("{}")
            }
            val activeStage = File(filesDir, ".mb_restore_active").apply {
                mkdirs()
                File(this, "inflight.json").writeText("{}")
            }
            val swept = MasterBackupManager.sweepOrphanedFilesDirRestoreStages(
                filesDir = filesDir,
                activeStageDirName = activeStage.name
            )
            assertEquals(1, swept)
            assertFalse(orphanStage.exists())
            assertTrue(activeStage.isDirectory)

            // ZIP traversal rejection
            val traversalZip = File(tempDir, "traversal.zip")
            ZipOutputStream(FileOutputStream(traversalZip)).use { zos ->
                zos.putNextEntry(ZipEntry("../evil.txt"))
                zos.write("nope".toByteArray())
                zos.closeEntry()
            }
            try {
                MasterBackupManager.validateZipCentralDirectoryNoSymlinksOrTraversal(traversalZip)
                fail("Expected traversal ZIP entry '../evil.txt' to be rejected")
            } catch (expected: IllegalArgumentException) {
                assertTrue(expected.message.orEmpty().isNotBlank())
            }
        } finally {
            tempDir.deleteRecursively()
        }
    }

    // -------------------------------------------------------------------------
    // Test 6: C2-OPT-26 + C2-AUD-14 + C2-AUD-16
    // -------------------------------------------------------------------------
    @Test
    fun `test 6 - road control adaptive throttle, canonical road name precedence, and threat segment signature`() {
        assertFalse(
            RadarForegroundService.shouldRunRoadControlEvalNow(
                nowMs = 1_500L,
                lastEvalAtMs = 1_000L,
                speedMph = 45.0,
                nearestSurfacedStopMeters = 200.0
            )
        )
        assertTrue(
            RadarForegroundService.shouldRunRoadControlEvalNow(
                nowMs = 1_250L,
                lastEvalAtMs = 1_000L,
                speedMph = 10.0,
                nearestSurfacedStopMeters = 200.0
            )
        )
        assertTrue(
            RadarForegroundService.shouldRunRoadControlEvalNow(
                nowMs = 1_250L,
                lastEvalAtMs = 1_000L,
                speedMph = 35.0,
                nearestSurfacedStopMeters = 60.0
            )
        )
        assertTrue(
            RadarForegroundService.shouldRunRoadControlEvalNow(
                nowMs = 1_010L,
                lastEvalAtMs = 1_000L,
                speedMph = 65.0,
                nearestSurfacedStopMeters = 500.0,
                forceImmediate = true
            )
        )

        // Canonical road-name precedence
        val emptyRoute = emptyList<LatLngPoint>()
        assertEquals(
            "I-95 North",
            RadarForegroundService.resolveCanonicalActiveRoadNameForControlEval(
                routePoints = emptyRoute,
                currentRoadName = "I-95 North",
                activeNavCurrentRoad = "Glades Rd",
                navStepRoadName = "NW 2nd Ave",
                lastKnownStreet = "Palmetto Park Rd"
            )
        )
        assertEquals(
            "Glades Rd",
            RadarForegroundService.resolveCanonicalActiveRoadNameForControlEval(
                routePoints = emptyRoute,
                currentRoadName = "Unknown",
                activeNavCurrentRoad = "Glades Rd",
                navStepRoadName = "NW 2nd Ave",
                lastKnownStreet = "Palmetto Park Rd"
            )
        )
        assertEquals(
            "NW 2nd Ave",
            RadarForegroundService.resolveCanonicalActiveRoadNameForControlEval(
                routePoints = emptyRoute,
                currentRoadName = " ",
                activeNavCurrentRoad = "Unknown",
                navStepRoadName = "NW 2nd Ave",
                lastKnownStreet = "Palmetto Park Rd"
            )
        )
        assertEquals(
            "Palmetto Park Rd",
            RadarForegroundService.resolveCanonicalActiveRoadNameForControlEval(
                routePoints = emptyRoute,
                currentRoadName = null,
                activeNavCurrentRoad = "",
                navStepRoadName = "Unknown",
                lastKnownStreet = "Palmetto Park Rd"
            )
        )

        // Equal-length alternative routes and isCritical flips produce distinct signatures
        val routeA = listOf(
            LatLngPoint(26.3600, -80.1200),
            LatLngPoint(26.3650, -80.1200),
            LatLngPoint(26.3700, -80.1200),
            LatLngPoint(26.3750, -80.1200),
            LatLngPoint(26.3800, -80.1200)
        )
        val routeB = listOf(
            LatLngPoint(26.3600, -80.1200),
            LatLngPoint(26.3650, -80.1350),
            LatLngPoint(26.3700, -80.1350),
            LatLngPoint(26.3750, -80.1350),
            LatLngPoint(26.3800, -80.1200)
        )
        assertNotEquals(
            RadarForegroundService.computeThreatSegmentsSignaturePure(routeA),
            RadarForegroundService.computeThreatSegmentsSignaturePure(routeB)
        )

        val nonCriticalInc = TrafficIncident(
            id = "inc_1",
            category = TrafficIncidentCategory.JAM,
            description = "Slow traffic",
            magnitude = 2,
            lat = 26.3700,
            lng = -80.1200
        )
        val criticalInc = nonCriticalInc.copy(magnitude = 3)
        assertFalse(nonCriticalInc.isCritical)
        assertTrue(criticalInc.isCritical)
        assertNotEquals(
            RadarForegroundService.computeThreatSegmentsSignaturePure(routeA, incidents = listOf(nonCriticalInc)),
            RadarForegroundService.computeThreatSegmentsSignaturePure(routeA, incidents = listOf(criticalInc))
        )
    }

    // -------------------------------------------------------------------------
    // Test 7: C2-AUD-10 + C2-OPT-17
    // -------------------------------------------------------------------------
    @Test
    fun `test 7 - mute zone semantics ignore hit counters and AlertHistoryEntity maps legacy source and skips SABRE`() {
        val baseZone = AutoMuteZoneEntity(
            id = "z1",
            source = AlertSource.RADAR.name,
            lat = 26.3683,
            lng = -80.1289,
            radiusMeters = 180.0,
            radarBand = RadarBand.K.name,
            hitCount = 1,
            lastMatchedAtMs = 1_000L,
            enabled = true
        )
        assertTrue(
            RadarForegroundService.haveEquivalentActiveMuteZoneSemantics(
                listOf(baseZone),
                listOf(baseZone.copy(hitCount = 99, lastMatchedAtMs = 999_999L))
            )
        )
        assertFalse(
            RadarForegroundService.haveEquivalentActiveMuteZoneSemantics(
                listOf(baseZone),
                listOf(baseZone.copy(radiusMeters = 250.0))
            )
        )
        assertFalse(
            RadarForegroundService.haveEquivalentActiveMuteZoneSemantics(
                listOf(baseZone),
                listOf(baseZone.copy(radarBand = RadarBand.X.name))
            )
        )
        assertFalse(
            RadarForegroundService.haveEquivalentActiveMuteZoneSemantics(
                listOf(baseZone),
                listOf(baseZone.copy(enabled = false))
            )
        )

        val legacyEntity = AlertHistoryEntity(
            id = "legacy_1",
            source = "LEGACY_IMPORT",
            lat = 26.3683,
            lng = -80.1289,
            occurredAtMs = 1_000L,
            startedAtMs = 1_000L,
            endedAtMs = 5_000L,
            radarBand = RadarBand.K.name
        )
        assertEquals(AlertSource.RADAR, legacyEntity.alertSource())
        val legacyEncounter = legacyEntity.toAlertEncounter()
        assertNotNull(legacyEncounter)
        assertEquals(RadarBand.K, legacyEncounter!!.band)

        val sabreEntity = legacyEntity.copy(id = "sabre_1", source = AlertSource.SABRE.name)
        assertNull(sabreEntity.toAlertEncounter())
    }

    // -------------------------------------------------------------------------
    // Test 8: C2-OPT-18 + C2-OPT-30
    // -------------------------------------------------------------------------
    @Test
    fun `test 8 - AaViewportDiagnosticsSnapshot hasSameGeometryAs matches geometryKey and ApiKeyVault redacts secrets`() {
        val snapA = AaViewportDiagnosticsSnapshot(
            isLiveSession = true,
            capturedAtMs = 1_000L,
            surfaceWidthPx = 1920,
            surfaceHeightPx = 720,
            surfaceDpi = 240,
            visibleBounds = ViewportBoundsPx(0, 0, 1306, 720),
            stableBounds = ViewportBoundsPx(0, 0, 1306, 720),
            detectedShape = AaDisplayShapeClass.RIGHT_WING_TEARDROP,
            effectiveShape = AaDisplayShapeClass.RIGHT_WING_TEARDROP,
            activeVehicleKey = "MACH_E#123456",
            activeDisplayConfig = AaVehicleDisplayConfig.DEFAULT
        )
        val snapSameGeomDifferentMeta = snapA.copy(isLiveSession = false, capturedAtMs = 99_999L)
        val snapDiffTrim = snapA.copy(
            activeDisplayConfig = AaVehicleDisplayConfig.DEFAULT.copy(topTrimDp = 12)
        )
        val snapDiffBounds = snapA.copy(
            visibleBounds = ViewportBoundsPx(0, 0, 1280, 720)
        )

        assertEquals(snapA.geometryKey == snapSameGeomDifferentMeta.geometryKey, snapA.hasSameGeometryAs(snapSameGeomDifferentMeta))
        assertTrue(snapA.hasSameGeometryAs(snapSameGeomDifferentMeta))
        assertEquals(snapA.geometryKey == snapDiffTrim.geometryKey, snapA.hasSameGeometryAs(snapDiffTrim))
        assertFalse(snapA.hasSameGeometryAs(snapDiffTrim))
        assertEquals(snapA.geometryKey == snapDiffBounds.geometryKey, snapA.hasSameGeometryAs(snapDiffBounds))
        assertFalse(snapA.hasSameGeometryAs(snapDiffBounds))

        try {
            val testSecret = "AIzaSyTestLiteralSecretValue123456"
            ApiKeyVault.setBuildConfigKeysForTesting(geminiKey = testSecret, tomTomKey = null)
            val redactedLiteral = ApiKeyVault.redactSecrets("leak=$testSecret")
            assertFalse(redactedLiteral.contains(testSecret))
            assertTrue(redactedLiteral.contains("[REDACTED]"))

            val redactedQuery = ApiKeyVault.redactSecrets("https://api.example.com/v1?key=SECRET123&fmt=json")
            assertFalse(redactedQuery.contains("SECRET123"))
            assertTrue(redactedQuery.contains("[REDACTED]"))

            val redactedBearer = ApiKeyVault.redactSecrets("Authorization: Bearer TOKEN789")
            assertFalse(redactedBearer.contains("TOKEN789"))
            assertTrue(redactedBearer.contains("[REDACTED]"))

            val clean = "Speed 65 mph on I-95 North"
            assertEquals(clean, ApiKeyVault.redactSecrets(clean))
        } finally {
            ApiKeyVault.resetForTesting()
        }
    }

    // -------------------------------------------------------------------------
    // Test 9: C3-OPUS-01 + C3-OPT-01..03
    // -------------------------------------------------------------------------
    @Test
    fun `test 9 - heatmap tile safety, dirty transfer window, refresh gate, stable sort, circular chord, and reflection check`() {
        val oomResult = RadarHeatmapTileProvider.runTileRenderSafely<String> {
            throw OutOfMemoryError("simulated oom")
        }
        assertEquals(RadarHeatmapTileProvider.Companion.TileRenderOutcome.FAILED_TRANSIENT, oomResult.first)
        assertNull(oomResult.second)

        try {
            RadarHeatmapTileProvider.runTileRenderSafely<String> {
                throw CancellationException("cancelled")
            }
            fail("Expected CancellationException to be rethrown")
        } catch (_: CancellationException) {
            // expected
        }

        val emptyWin = RadarHeatmapTileProvider.computeDirtyPixelTransferWindow(10, 5, 0, 10)
        assertEquals(0, emptyWin.width)
        assertEquals(0, emptyWin.height)
        val win = RadarHeatmapTileProvider.computeDirtyPixelTransferWindow(
            dirtyMinX = 4,
            dirtyMaxX = 13,
            dirtyMinY = 2,
            dirtyMaxY = 6,
            stride = 256
        )
        assertEquals(2 * 256 + 4, win.offset)
        assertEquals(10, win.width)
        assertEquals(5, win.height)

        val baseEnc = AlertEncounter(
            id = "enc_1",
            lat = 26.3683,
            lng = -80.1289,
            band = RadarBand.KA,
            peakBars = 4
        )
        assertFalse(
            RadarHeatmapTileProvider.shouldRefreshLiveEncounterHeatmapEntry(
                previous = baseEnc,
                candidate = baseEnc.copy(lat = 26.36832) // ~2.2 m < 8 m
            )
        )
        assertTrue(
            RadarHeatmapTileProvider.shouldRefreshLiveEncounterHeatmapEntry(
                previous = baseEnc,
                candidate = baseEnc.copy(lat = 26.36842) // ~13.3 m > 8 m
            )
        )
        assertTrue(
            RadarHeatmapTileProvider.shouldRefreshLiveEncounterHeatmapEntry(
                previous = baseEnc,
                candidate = baseEnc.copy(band = RadarBand.K)
            )
        )
        assertTrue(
            RadarHeatmapTileProvider.shouldRefreshLiveEncounterHeatmapEntry(
                previous = baseEnc,
                candidate = baseEnc.copy(peakBars = 8, peakStrengthTen = 10)
            )
        )

        val wx = doubleArrayOf(3.0, 2.0, 2.0, 1.0, 2.0)
        val sortedIdx = RadarHeatmapTileProvider.stableMergeSortIndicesByWx(wx)
        assertEquals(listOf(3, 1, 2, 4, 0), sortedIdx.toList())

        assertTrue(RadarHeatmapTileProvider.verifyCircularChordCoversAllPositiveKernelWeights(28))

        // Reflection only — never trigger HeatmapOsmdroidOverlay.<clinit>
        val bitmapPaintField = HeatmapOsmdroidOverlay::class.java.getDeclaredField("bitmapPaint")
        assertEquals("bitmapPaint", bitmapPaintField.name)
    }

    // -------------------------------------------------------------------------
    // Test 10: C3-OPUS-02 + C3-OPT-05, 09 + C3-AUD-03
    // -------------------------------------------------------------------------
    @Test
    fun `test 10 - surface release resets framing, overlay rebuild gate, headlight memo key, and circle size clamp`() {
        assertNull(RadarNavSurfaceController.resetOverviewFramingOnSurfaceRelease(12345))

        assertTrue(
            RadarNavSurfaceController.shouldRebuildLocationOverlays(
                nowMs = 1_100L,
                lastRebuildAtMs = 1_000L,
                currentLat = 26.3683,
                currentLon = -80.1289,
                lastRebuildLat = 26.3683,
                lastRebuildLon = -80.1289,
                dataOrStyleChanged = true
            )
        )
        assertFalse(
            RadarNavSurfaceController.shouldRebuildLocationOverlays(
                nowMs = 1_500L,
                lastRebuildAtMs = 1_000L,
                currentLat = 26.36831,
                currentLon = -80.1289,
                lastRebuildLat = 26.3683,
                lastRebuildLon = -80.1289
            )
        )
        assertTrue(
            RadarNavSurfaceController.shouldRebuildLocationOverlays(
                nowMs = 2_000L,
                lastRebuildAtMs = 1_000L,
                currentLat = 26.3683,
                currentLon = -80.1289,
                lastRebuildLat = 26.3683,
                lastRebuildLon = -80.1289
            )
        )
        assertTrue(
            RadarNavSurfaceController.shouldRebuildLocationOverlays(
                nowMs = 1_200L,
                lastRebuildAtMs = 1_000L,
                currentLat = 26.3686, // ~33 m >= 20 m
                currentLon = -80.1289,
                lastRebuildLat = 26.3683,
                lastRebuildLon = -80.1289
            )
        )

        val keyBase = RadarNavSurfaceController.buildHeadlightEvalMemoKey(
            liveLat = 26.3683,
            liveLon = -80.1289,
            persistedLat = null,
            persistedLon = null,
            nowEpochMs = 120_000L,
            modeOrdinal = 0,
            offsetMinutes = 0,
            carIsDarkMode = false,
            isPrecipitating = false
        )
        val keySameMinute = RadarNavSurfaceController.buildHeadlightEvalMemoKey(
            liveLat = 26.3683,
            liveLon = -80.1289,
            persistedLat = null,
            persistedLon = null,
            nowEpochMs = 179_999L,
            modeOrdinal = 0,
            offsetMinutes = 0,
            carIsDarkMode = false,
            isPrecipitating = false
        )
        val keyNextMinute = RadarNavSurfaceController.buildHeadlightEvalMemoKey(
            liveLat = 26.3683,
            liveLon = -80.1289,
            persistedLat = null,
            persistedLon = null,
            nowEpochMs = 180_000L,
            modeOrdinal = 0,
            offsetMinutes = 0,
            carIsDarkMode = false,
            isPrecipitating = false
        )
        val keyRaining = RadarNavSurfaceController.buildHeadlightEvalMemoKey(
            liveLat = 26.3683,
            liveLon = -80.1289,
            persistedLat = null,
            persistedLon = null,
            nowEpochMs = 120_000L,
            modeOrdinal = 0,
            offsetMinutes = 0,
            carIsDarkMode = false,
            isPrecipitating = true
        )
        assertEquals(keyBase, keySameMinute)
        assertNotEquals(keyBase, keyNextMinute)
        assertNotEquals(keyBase, keyRaining)

        assertEquals(1, RadarNavSurfaceController.normalizeCircleDrawableSizePx(0))
        assertEquals(1, RadarNavSurfaceController.normalizeCircleDrawableSizePx(-12))
        assertEquals(42, RadarNavSurfaceController.normalizeCircleDrawableSizePx(42))
    }

    // -------------------------------------------------------------------------
    // Test 11: C4-OPT-01..02, 04 + C4-OPUS-01
    // -------------------------------------------------------------------------
    @Test
    fun `test 11 - top-right alert tick gate, static camera banner render key, and primitive viewport input key`() {
        assertFalse(RadarNavHudBinder.shouldRefreshTopRightAlertOnHudTick())
        assertTrue(RadarNavHudBinder.shouldRefreshTopRightAlertOnHudTick(hasActiveCameraAlert = true))
        assertTrue(RadarNavHudBinder.shouldRefreshTopRightAlertOnHudTick(anyAlertCardVisible = true))

        val camera = TrafficCamera(
            id = "cam_1",
            type = TrafficCameraType.SPEED_CAMERA,
            lat = 26.3683,
            lng = -80.1289,
            speedLimitMph = 45,
            roadName = "Glades Rd"
        )
        val muteSettings = RadarHudSettings(
            speedCameraAlertsEnabled = true,
            redLightCameraAlertsEnabled = true,
            muteAllAlertsUnderSpeedLimit = true
        )
        val key330 = RadarNavHudBinder.buildStaticCameraBannerRenderKey(
            activeCameraAlert = ActiveCameraAlert(camera = camera, distanceMeters = 330),
            speedMph = 50.0,
            speedLimitMph = 45,
            settings = muteSettings
        )
        val key310 = RadarNavHudBinder.buildStaticCameraBannerRenderKey(
            activeCameraAlert = ActiveCameraAlert(camera = camera, distanceMeters = 310),
            speedMph = 50.0,
            speedLimitMph = 45,
            settings = muteSettings
        )
        val keyUnderLimit = RadarNavHudBinder.buildStaticCameraBannerRenderKey(
            activeCameraAlert = ActiveCameraAlert(camera = camera, distanceMeters = 310),
            speedMph = 40.0,
            speedLimitMph = 45,
            settings = muteSettings
        )
        assertTrue(key330.shouldRender)
        assertFalse(key330.isWithinCritical320m)
        assertTrue(key310.isWithinCritical320m)
        assertFalse(key310.underLimitMuted)
        assertTrue(keyUnderLimit.underLimitMuted)

        val vpA = RadarNavHudBinder.buildViewportComputeInputKey(
            visLeft = 0, visTop = 0, visRight = 1306, visBottom = 720,
            stableLeft = 0, stableTop = 0, stableRight = 1306, stableBottom = 720,
            surfaceW = 1920, surfaceH = 720, surfaceDpi = 240
        )
        val vpSame = RadarNavHudBinder.buildViewportComputeInputKey(
            visLeft = 0, visTop = 0, visRight = 1306, visBottom = 720,
            stableLeft = 0, stableTop = 0, stableRight = 1306, stableBottom = 720,
            surfaceW = 1920, surfaceH = 720, surfaceDpi = 240
        )
        val vpMutated = RadarNavHudBinder.buildViewportComputeInputKey(
            visLeft = 0, visTop = 0, visRight = 1280, visBottom = 720,
            stableLeft = 0, stableTop = 0, stableRight = 1306, stableBottom = 720,
            surfaceW = 1920, surfaceH = 720, surfaceDpi = 240
        )
        assertEquals(vpA, vpSame)
        assertNotEquals(vpA, vpMutated)
    }

    // -------------------------------------------------------------------------
    // Test 12: C4-OPT-06, 08..10 + C4-OPUS-02
    // -------------------------------------------------------------------------
    @Test
    fun `test 12 - phone map wake boundary, camera spatial dedupe, mrcd immunity, marker slot, route sig, and heading steps`() {
        assertTrue(
            shouldKeepPhoneMapActive(
                isLifecycleResumed = true,
                isMapTabActive = true,
                carSessionActive = true,
                allowPhoneMapDuringCarSession = false,
                lastPhoneMapInteractionAtMs = 10_000L,
                nowMs = 70_000L
            )
        )
        assertFalse(
            shouldKeepPhoneMapActive(
                isLifecycleResumed = true,
                isMapTabActive = true,
                carSessionActive = true,
                allowPhoneMapDuringCarSession = false,
                lastPhoneMapInteractionAtMs = 10_000L,
                nowMs = 70_001L
            )
        )

        // Lowest-index spatial dedupe promotes mrcdVerified while preserving first entry id
        val firstCam = TrafficCamera(
            id = "cam_first",
            type = TrafficCameraType.RED_LIGHT_CAMERA,
            lat = 26.3683,
            lng = -80.1289,
            mrcdVerified = false
        )
        val dupVerifiedCam = TrafficCamera(
            id = "cam_second_dup",
            type = TrafficCameraType.RED_LIGHT_CAMERA,
            lat = 26.36835, // ~5.5 m away
            lng = -80.1289,
            mrcdVerified = true
        )
        val deduped = resolvePhoneRenderableTrafficCameras(
            isRouteInProgress = true,
            trafficCameras = listOf(firstCam, dupVerifiedCam),
            speedCamEnabled = true,
            redLightCamEnabled = true
        )
        assertEquals(1, deduped.size)
        assertEquals("cam_first", deduped.first().id)
        assertTrue(deduped.first().mrcdVerified)

        // mrcdVerified immunity holds even far behind car heading North
        val alphaVerified = resolvePhoneEventAlphaIfVisible(
            eventLat = 26.3600, // ~900 m south (behind)
            eventLng = -80.1289,
            carPoint = LatLngPoint(26.3683, -80.1289),
            carHeadingDeg = 0.0,
            mrcdVerified = true
        )
        assertEquals(1.0f, alphaVerified!!, 1e-4f)
        val alphaUnverified = resolvePhoneEventAlphaIfVisible(
            eventLat = 26.3600,
            eventLng = -80.1289,
            carPoint = LatLngPoint(26.3683, -80.1289),
            carHeadingDeg = 0.0,
            mrcdVerified = false
        )
        assertNull(alphaUnverified)

        // Post-audit regression: MRCD-verified traffic cameras > 250 ft behind car along a
        // northbound corridor must still be culled by BOTH phone camera resolvers.
        val northboundRoute = listOf(
            LatLngPoint(26.3600, -80.1289),
            LatLngPoint(26.3683, -80.1289),
            LatLngPoint(26.3760, -80.1289)
        )
        val northboundCar = LatLngPoint(26.3683, -80.1289)
        val passedMrcdRlc = TrafficCamera(
            id = "passed_mrcd_rlc",
            type = TrafficCameraType.RED_LIGHT_CAMERA,
            lat = 26.3670, // ~145 m (~475 ft) behind car along corridor
            lng = -80.1289,
            mrcdVerified = true
        )
        val renderedPassed = resolvePhoneRenderableTrafficCameras(
            isRouteInProgress = true,
            trafficCameras = listOf(passedMrcdRlc),
            speedCamEnabled = true,
            redLightCamEnabled = true,
            carPoint = northboundCar,
            carHeadingDeg = 0.0,
            routePoints = northboundRoute
        )
        val activeRlcPassed = resolvePhoneActiveRlcCamerasForRoadControlFilter(
            trafficCameras = listOf(passedMrcdRlc),
            redLightCamEnabled = true,
            carPoint = northboundCar,
            carHeadingDeg = 0.0,
            routePoints = northboundRoute
        )
        assertTrue(renderedPassed.isEmpty())
        assertTrue(activeRlcPassed.isEmpty())

        assertFalse(shouldReorderCarMarkerToTargetSlot(overlayCount = 5, currentCarIdx = 2, firstRoutePillIdx = 3))
        assertTrue(shouldReorderCarMarkerToTargetSlot(overlayCount = 5, currentCarIdx = 1, firstRoutePillIdx = 3))
        assertFalse(shouldReorderCarMarkerToTargetSlot(overlayCount = 5, currentCarIdx = 4, firstRoutePillIdx = -1))

        val dest = RouteDestination("p1", "Work", "123 Main", 26.38, -80.12)
        val ptsFull = listOf(
            LatLngPoint(26.3600, -80.1200),
            LatLngPoint(26.3700, -80.1200),
            LatLngPoint(26.3800, -80.1200)
        )
        val ptsTrimmed = ptsFull.drop(1)
        val sigFull = computePhoneRouteOverlaySignature(
            rawActivePts = ptsFull,
            routeAlternatives = emptyList(),
            selectedRouteIndex = 0,
            isDarkMap = true,
            mapStyleMode = MapStyleMode.DARK,
            activeDestination = dest,
            density = 2.0f
        )
        val sigTrimmed = computePhoneRouteOverlaySignature(
            rawActivePts = ptsTrimmed,
            routeAlternatives = emptyList(),
            selectedRouteIndex = 0,
            isDarkMap = true,
            mapStyleMode = MapStyleMode.DARK,
            activeDestination = dest,
            density = 2.0f
        )
        assertNotEquals(sigFull, sigTrimmed)

        // HeadingSmoother.Session 1-step vs 8-step divergence lock (C4-OPUS-02)
        val sessionOneStep = HeadingSmoother.Session()
        sessionOneStep.update(targetDeg = 0f, speedMps = 15f)
        val after1 = sessionOneStep.update(targetDeg = 90f, speedMps = 15f)

        val sessionEightSteps = HeadingSmoother.Session()
        sessionEightSteps.update(targetDeg = 0f, speedMps = 15f)
        var after8 = 0f
        repeat(8) {
            after8 = sessionEightSteps.update(targetDeg = 90f, speedMps = 15f)
        }
        assertEquals(46.8f, after1, 0.05f)
        assertTrue("8 steps must converge well past 1 step (after1=$after1, after8=$after8)", after8 > after1 + 35f)
        assertTrue("8 steps must converge near 90° (got $after8)", abs(90f - after8) < 5f)
    }
}
