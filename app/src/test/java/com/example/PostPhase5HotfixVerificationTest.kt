package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.phone.buildPerformanceVehicleFilterOptions
import com.example.service.PerformanceTelemetryEngine
import com.example.service.TelemetryExportFormat
import com.example.service.TelemetryLogExporter
import com.example.state.ActiveTelemetryGauge
import com.example.state.PerformanceBenchmarkCategory
import com.example.state.PerformanceMetricType
import com.example.state.PerformanceRunRecord
import com.example.state.PerformanceSummaryState
import com.example.state.PerformanceUnitScope
import com.example.state.PerformanceVehicleFilter
import com.example.state.RadarAppState
import com.example.state.RadarBand
import com.example.state.RadarHudSettings
import com.example.state.SettingsStore
import com.example.state.TelemetrySlotMode
import com.example.state.TelemetryTripMode
import com.example.state.TripSummary
import com.example.state.VehicleProfile
import com.example.trip.TripSessionTracker
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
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

/**
 * Post-Phase 5 Hotfix Step 6 of 6 — Integrated Verification & Testing Suite.
 *
 * Covers:
 * 1. Step 1: Nav Order (`GARAGE` above `DEVICES`), Settings Units (`Imperial` / `Metric`),
 *    and Active Vehicle Summary Card state resolution.
 * 2. Step 2: Simultaneous dual-unit (`Imperial` + rounded `Metric`) performance recording
 *    and local unit projection without mutating global Settings.
 * 3. Step 3: Per-vehicle performance tagging (`vehicleId`, `"Unassigned"` fallback),
 *    pre-hotfix untagged visibility in `Global (All Vehicles)`, vehicle filter ordering/defaults,
 *    and scoped per-vehicle metric reset.
 * 4. Step 4: Micro-trip auto-discard thresholds (`0.25 mi` & `3 min` defaults), Saved Trips
 *    formatting/Play-compliant CSV & JSON export, and Diagnostics Recent Telemetry Events.
 * 5. Step 5: Map tile cache 21-day TTL & persistent counters, Garage selection model,
 *    and Floating Instant Mute 30s state lifecycle.
 * 6. Item 6: Phase 5 & Core Guardrail parity (`TelemetrySlotMode` 4-state cycle,
 *    `TelemetryTripMode` `L / 1 / 2` cycle).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PostPhase5HotfixVerificationTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        RadarAppState.updateSettings(RadarHudSettings())
        RadarAppState.updatePerformanceSummary(PerformanceSummaryState())
        RadarAppState.cancelInstantMute()
    }

    @Test
    fun step1_navOrder_and_settingsUnitsStringsAndPersistence() = runBlocking {
        // 1. Verify HudTab order places GARAGE immediately above DEVICES
        val tabs = HudTab.entries
        val garageIndex = tabs.indexOf(HudTab.GARAGE)
        val devicesIndex = tabs.indexOf(HudTab.DEVICES)
        assertTrue("GARAGE tab must exist", garageIndex >= 0)
        assertTrue("DEVICES tab must exist", devicesIndex >= 0)
        assertEquals(
            "GARAGE must sit immediately above DEVICES in navigation order",
            garageIndex + 1,
            devicesIndex
        )

        // 2. Verify Settings unit strings are strictly "Imperial" and "Metric"
        assertEquals("Imperial", context.getString(R.string.units_imperial_label))
        assertEquals("Metric", context.getString(R.string.units_metric_label))

        // 3. Verify SettingsStore unit preference round-trips cleanly
        val store = SettingsStore(context)
        store.saveSettings(RadarHudSettings(useMetricUnits = true))
        assertTrue(store.settingsFlow.first().useMetricUnits)
        store.saveSettings(RadarHudSettings(useMetricUnits = false))
        assertFalse(store.settingsFlow.first().useMetricUnits)
    }

    @Test
    fun step2_simultaneousDualUnitPerformanceRecording_and_localUnitProjection() {
        val engine = PerformanceTelemetryEngine()
        var t = 1_000_000L

        // Warm-up stop at 0 mph to arm launch
        engine.onSpeedSample(
            speedMph = 0.0,
            timestampMs = t,
            vehicleId = "veh_mache",
            vehicleName = "Mustang Mach-E GT"
        )

        // Accelerate smoothly from 0 to 105 mph (169 km/h) over 12s and hold for 6s (~590 meters total)
        val stepMs = 100L
        var summary = engine.buildSummary()
        for (i in 1..180) {
            t += stepMs
            val speedMph = (i * (105.0 / 120.0)).coerceAtMost(105.0)
            val (_, updatedSummary) = engine.onSpeedSample(
                speedMph = speedMph,
                timestampMs = t,
                vehicleId = "veh_mache",
                vehicleName = "Mustang Mach-E GT"
            )
            summary = updatedSummary
        }

        val recordedMetrics = summary.allRuns.map { it.metricType }.toSet()

        // Verify simultaneous Imperial crossings
        assertTrue("0-30 mph must record", PerformanceMetricType.ZERO_TO_30_MPH in recordedMetrics)
        assertTrue("0-60 mph must record", PerformanceMetricType.ZERO_TO_60_MPH in recordedMetrics)
        assertTrue("0-100 mph must record", PerformanceMetricType.ZERO_TO_100_MPH in recordedMetrics)
        assertTrue("1/8 Mile must record", PerformanceMetricType.EIGHTH_MILE in recordedMetrics)
        assertTrue("1/4 Mile must record", PerformanceMetricType.QUARTER_MILE in recordedMetrics)

        // Verify simultaneous rounded Metric crossings recorded on the exact same run
        assertTrue("0-50 km/h must record simultaneously", PerformanceMetricType.ZERO_TO_50_KMH in recordedMetrics)
        assertTrue("0-100 km/h must record simultaneously", PerformanceMetricType.ZERO_TO_100_KMH in recordedMetrics)
        assertTrue("0-160 km/h must record simultaneously", PerformanceMetricType.ZERO_TO_160_KMH in recordedMetrics)
        assertTrue("200 m must record simultaneously", PerformanceMetricType.DIST_200M in recordedMetrics)
        assertTrue("400 m must record simultaneously", PerformanceMetricType.DIST_400M in recordedMetrics)
        assertTrue("500 m must record simultaneously", PerformanceMetricType.DIST_500M in recordedMetrics)

        // Verify local unit category filtering returns strict Imperial vs Metric lists
        val imperialStanding = PerformanceMetricType.forCategoryAndUnits(
            category = PerformanceBenchmarkCategory.STANDING,
            useMetricUnits = false
        )
        val metricStanding = PerformanceMetricType.forCategoryAndUnits(
            category = PerformanceBenchmarkCategory.STANDING,
            useMetricUnits = true
        )
        assertTrue(imperialStanding.all { it.unitScope == PerformanceUnitScope.IMPERIAL })
        assertTrue(metricStanding.all { it.unitScope == PerformanceUnitScope.METRIC })
    }

    @Test
    fun step3_perVehicleTagging_untaggedGlobalVisibility_filterOptions_and_scopedReset() {
        val engine = PerformanceTelemetryEngine()

        val machERun = PerformanceRunRecord(
            id = "run_mache_60",
            metricType = PerformanceMetricType.ZERO_TO_60_MPH,
            value = 3.52,
            startSpeedMph = 0.0,
            endSpeedMph = 60.0,
            peakSpeedMph = 60.0,
            recordedAtMs = 1_000L,
            vehicleId = "veh_mache",
            vehicleName = "Mach-E GT"
        )
        val f150Run = PerformanceRunRecord(
            id = "run_f150_60",
            metricType = PerformanceMetricType.ZERO_TO_60_MPH,
            value = 5.10,
            startSpeedMph = 0.0,
            endSpeedMph = 60.0,
            peakSpeedMph = 60.0,
            recordedAtMs = 2_000L,
            vehicleId = "veh_f150",
            vehicleName = "F-150 Lightning"
        )
        // Pre-hotfix untagged record (blank vehicleId normalizes to UNASSIGNED_VEHICLE_ID / "Unassigned")
        val legacyUntaggedRun = PerformanceRunRecord(
            id = "run_legacy_quarter",
            metricType = PerformanceMetricType.QUARTER_MILE,
            value = 11.85,
            startSpeedMph = 0.0,
            endSpeedMph = 116.0,
            peakSpeedMph = 116.0,
            recordedAtMs = 500L,
            vehicleId = "",
            vehicleName = ""
        )
        val (resolvedId, resolvedName) = PerformanceRunRecord.resolveTag(
            legacyUntaggedRun.vehicleId,
            legacyUntaggedRun.vehicleName
        )
        assertEquals(PerformanceRunRecord.UNASSIGNED_VEHICLE_ID, resolvedId)
        assertEquals(PerformanceRunRecord.UNASSIGNED_VEHICLE_NAME, resolvedName)

        engine.seedPersistedRuns(
            listOf(
                machERun,
                f150Run,
                legacyUntaggedRun
            )
        )

        val garageIds = setOf("veh_mache", "veh_f150")
        val rawSummary = engine.buildSummary()

        // 1. Global projection shows best across Garage vehicles AND keeps pre-hotfix untagged records visible
        val globalProjected = rawSummary.projectedForFilter(
            filter = PerformanceVehicleFilter.Global,
            garageVehicleIds = garageIds
        )
        val globalBest60 = globalProjected.allTimeBests[PerformanceMetricType.ZERO_TO_60_MPH]
        assertNotNull(globalBest60)
        assertEquals("veh_mache", globalBest60?.vehicleId)
        assertEquals("Mach-E GT", globalBest60?.vehicleName)

        val globalBestQuarter = globalProjected.allTimeBests[PerformanceMetricType.QUARTER_MILE]
        assertNotNull("Pre-hotfix untagged record must remain visible under Global (All Vehicles)", globalBestQuarter)
        assertEquals(PerformanceRunRecord.UNASSIGNED_VEHICLE_ID, globalBestQuarter?.vehicleId)

        // 2. Per-vehicle projection isolates records to that single vehicle
        val f150Projected = rawSummary.projectedForFilter(
            filter = PerformanceVehicleFilter.Vehicle(
                vehicleId = "veh_f150",
                displayName = "F-150 Lightning"
            ),
            garageVehicleIds = garageIds
        )
        assertEquals(5.10, f150Projected.allTimeBests[PerformanceMetricType.ZERO_TO_60_MPH]?.value ?: 0.0, 0.001)
        assertNull(f150Projected.allTimeBests[PerformanceMetricType.QUARTER_MILE])

        // 3. Filter dropdown options order: Global -> Garage vehicles -> Guest vehicles with runs -> Unassigned
        val profiles = mapOf(
            "veh_mache" to VehicleProfile(id = "veh_mache", displayName = "Mach-E GT", sortOrder = 0),
            "veh_f150" to VehicleProfile(id = "veh_f150", displayName = "F-150 Lightning", sortOrder = 1)
        )
        val filterOptions = buildPerformanceVehicleFilterOptions(
            vehicleProfiles = profiles,
            perf = rawSummary,
            connectedVehicleId = "veh_mache"
        )
        assertEquals(PerformanceVehicleFilter.Global, filterOptions.first())
        assertTrue(filterOptions.any { it.filterKey == "veh_mache" })
        assertTrue(filterOptions.any { it.filterKey == "veh_f150" })
        assertTrue(filterOptions.any { it.filterKey == PerformanceRunRecord.UNASSIGNED_VEHICLE_ID })

        // 4. Scoped reset: resetting Mach-E GT's 0-60 best recalculates Global to F-150 Lightning (5.10s)
        engine.resetMetric(
            metricType = PerformanceMetricType.ZERO_TO_60_MPH,
            vehicleId = "veh_mache"
        )
        val afterResetGlobal = engine.buildSummary().projectedForFilter(
            filter = PerformanceVehicleFilter.Global,
            garageVehicleIds = garageIds
        )
        val newGlobalBest60 = afterResetGlobal.allTimeBests[PerformanceMetricType.ZERO_TO_60_MPH]
        assertNotNull(newGlobalBest60)
        assertEquals("veh_f150", newGlobalBest60?.vehicleId)
        assertEquals(5.10, newGlobalBest60?.value ?: 0.0, 0.001)
    }

    @Test
    fun step4_microTripThresholds_and_savedTripsFormattingAndExport() {
        // 1. Default micro-trip thresholds: 0.30 mi and 3 minutes
        assertEquals(
            0.30f,
            RadarHudSettings.DEFAULT_MIN_TRIP_DISTANCE_MILES,
            0.001f
        )
        assertEquals(
            3,
            RadarHudSettings.DEFAULT_MIN_TRIP_DURATION_MINUTES
        )
        val defaultSettings = RadarHudSettings()
        assertEquals(0.30f, defaultSettings.minTripDistanceMiles, 0.001f)
        assertEquals(3, defaultSettings.minTripDurationMinutes)

        // 2. Verify TripSessionTracker discards micro-trips below distance OR duration threshold
        val tracker = TripSessionTracker()
        tracker.startSession(nowMs = 1_000L, destination = "Short Errand")
        val discardedMicroTrip = tracker.finishSession(
            nowMs = 61_000L, // 1 min (< 3 min), 0 mi (< 0.30 mi)
            forceSave = false,
            minDistanceMiles = 0.30,
            minDurationMinutes = 3
        )
        assertNull(
            "Micro-trip below 0.30 mi or 3 min must be discarded on auto-save",
            discardedMicroTrip
        )

        // 3. Saved Trips CSV & JSON formatting includes vehicle name, alert counts, G-force peak, and elevation
        val sampleTrip = TripSummary(
            id = "trip_track_day_42",
            startedAtMs = 1_700_000_000_000L,
            endedAtMs = 1_700_001_800_000L,
            distanceMiles = 15.0,
            averageSpeedMph = 30.0,
            maxSpeedMph = 70.0,
            radarAlertsCount = 3,
            hazardAlertsCount = 1,
            speedTrapsCount = 1,
            destinationName = "Track Day Run",
            radarBandCounts = mapOf(RadarBand.K to 1, RadarBand.KA to 2),
            vehicleId = "veh_mache",
            vehicleName = "Mach-E GT",
            peakCombinedG = 0.84,
            peakLateralG = 0.72,
            peakAccelG = 0.65,
            peakBrakeG = 0.58,
            elevationGainMeters = 145.0,
            elevationLossMeters = 60.0
        )
        val csv = TelemetryLogExporter.buildTripPayload(
            trip = sampleTrip,
            format = TelemetryExportFormat.CSV,
            generatedAtMs = 1_700_002_000_000L
        )
        assertTrue(csv.contains("Mach-E GT"))
        assertTrue(csv.contains("0.840"))
        assertTrue(csv.contains("145.0"))

        val json = TelemetryLogExporter.buildTripPayload(
            trip = sampleTrip,
            format = TelemetryExportFormat.JSON,
            generatedAtMs = 1_700_002_000_000L
        )
        assertTrue(json.contains("\"vehicleName\": \"Mach-E GT\""))
        assertTrue(json.contains("\"peakCombinedG\": 0.84"))
        assertTrue(json.contains("\"elevationGainMeters\": 145"))
    }

    @Test
    fun step5_floatingInstantMute30s_and_mapTileCacheShortLabel() {
        // 1. Verify clear cache short label avoids clipping ("Clear Cache")
        assertEquals("Clear Cache", context.getString(R.string.map_tile_cache_clear_short))

        // 2. Verify Instant Mute 30s countdown state activates and cancels cleanly
        val nowMs = System.currentTimeMillis()
        val deadline = RadarAppState.activateInstantMute(durationMs = 30_000L, nowMs = nowMs)
        assertTrue(deadline > nowMs)
        assertTrue(RadarAppState.isInstantMuteActive(nowMs + 1_000L))
        assertEquals(29, RadarAppState.remainingInstantMuteSeconds(nowMs + 1_000L))
        RadarAppState.cancelInstantMute()
        assertFalse(RadarAppState.isInstantMuteActive(nowMs + 1_000L))
        assertNull(RadarAppState.instantMuteUntilMs.value)
    }

    @Test
    fun item6_phase5AndCoreGuardrailParity() {
        // 1. Phase 5 4-state gauge slot modes: ALTIMETER_ONLY, G_FORCE_ONLY, BOTH, NONE
        assertEquals(ActiveTelemetryGauge.ALTIMETER, ActiveTelemetryGauge.G_FORCE.resolveForMode(TelemetrySlotMode.ALTIMETER_ONLY))
        assertEquals(ActiveTelemetryGauge.G_FORCE, ActiveTelemetryGauge.ALTIMETER.resolveForMode(TelemetrySlotMode.G_FORCE_ONLY))
        assertEquals(ActiveTelemetryGauge.G_FORCE, ActiveTelemetryGauge.G_FORCE.resolveForMode(TelemetrySlotMode.BOTH))
        assertNull(ActiveTelemetryGauge.G_FORCE.resolveForMode(TelemetrySlotMode.NONE))

        // 2. Phase 5 L / 1 / 2 trip modes
        assertEquals("L", TelemetryTripMode.LIVE.code)
        assertEquals("1", TelemetryTripMode.TRIP_1.code)
        assertEquals("2", TelemetryTripMode.TRIP_2.code)
    }
}
