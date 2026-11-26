package com.example

import android.content.Context
import android.graphics.Color
import androidx.car.app.CarContext
import androidx.car.app.model.Distance
import androidx.car.app.navigation.NavigationManager
import androidx.car.app.navigation.NavigationManagerCallback
import androidx.car.app.navigation.model.LaneDirection as CarLaneDirection
import androidx.car.app.navigation.model.Trip
import androidx.test.core.app.ApplicationProvider
import com.example.auto.ClusterNavigationController
import com.example.overlays.MachEVehicleDrawable
import com.example.service.DrivingEnvironmentMode
import com.example.service.VehicleProfileMonitor
import com.example.state.ClusterTbtMode
import com.example.state.ClusterTelemetryMode
import com.example.state.DetectorSessionMode
import com.example.state.EffectiveClusterEmissionMode
import com.example.state.LaneDirection
import com.example.state.LaneGuidanceOption
import com.example.state.ManeuverDirection
import com.example.state.NavStepPreview
import com.example.state.NextNavStepPreview
import com.example.state.RadarAppState
import com.example.state.RouteDestination
import com.example.state.UnidenConnectionState
import com.example.state.VehicleAvatarModel
import com.example.state.VehicleIdentity
import com.example.state.VehiclePaintColor
import com.example.state.VehicleProfile
import com.example.state.VehicleProfileClassifier
import com.example.state.VehicleProfileJsonCodec
import com.example.state.VehicleStripeStyle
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
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.lang.reflect.Proxy
import java.util.TimeZone

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class Phase3AClusterProfilesAndStandaloneGpsTest {

    private var testScope: CoroutineScope? = null

    @After
    fun tearDown() {
        testScope?.cancel()
        testScope = null
        RadarAppState.setWasDetectorConnectedThisSession(false)
        RadarAppState.updateDetectorSessionMode(DetectorSessionMode.STANDALONE_GPS)
        RadarAppState.updateUnidenConnectionState(UnidenConnectionState.Disconnected)
    }

    // ── 1. Full Trip.Builder Payload Enrichment ───────────────────────────────────────────

    @Test
    fun buildNativeTripPopulatesCurrentRoadDestinationLanesImageAndSecondaryPreviewStep() {
        val destination = RouteDestination(
            placeId = "dest_ann_arbor",
            name = "Ann Arbor Downtown",
            address = "100 N Main St, Ann Arbor, MI",
            lat = 42.2808,
            lng = -83.7430
        )
        val step = NavStepPreview(
            instruction = "Keep right onto I-94 West toward Chicago",
            roadName = "I-94 W",
            distanceMeters = 1_609, // ~1.0 mi
            remainingMeters = 16_093, // ~10.0 mi
            remainingSeconds = 600,
            maneuverDirection = ManeuverDirection.RAMP_RIGHT,
            exitNumber = "177",
            isHighwayRoad = true,
            laneGuidance = listOf(
                LaneGuidanceOption(listOf(LaneDirection.STRAIGHT), isRecommended = false),
                LaneGuidanceOption(listOf(LaneDirection.STRAIGHT, LaneDirection.SLIGHT_RIGHT), isRecommended = true),
                LaneGuidanceOption(listOf(LaneDirection.RIGHT), isRecommended = true)
            ),
            nextStep = NextNavStepPreview(
                instruction = "Turn left onto S State St",
                roadName = "S State St",
                distanceMeters = 805,
                maneuverDirection = ManeuverDirection.LEFT
            )
        )

        val nowMs = 1_760_000_000_000L
        val trip = ClusterNavigationController.buildNativeTrip(
            destination = destination,
            step = step,
            currentRoadName = "US-23 South",
            currentSpeedMps = 29.0,
            nowEpochMs = nowMs,
            timeZone = TimeZone.getTimeZone("UTC"),
            includeManeuverStep = true
        )

        // Current Road
        assertEquals("US-23 South", trip.currentRoad?.toString())

        // Destination + Miles to Go + ETA
        assertEquals(1, trip.destinations.size)
        assertEquals("Ann Arbor Downtown", trip.destinations.first().name?.toString())
        assertEquals(1, trip.destinationTravelEstimates.size)
        val destEstimate = trip.destinationTravelEstimates.first()
        assertEquals(Distance.UNIT_MILES_P1, destEstimate.remainingDistance?.displayUnit)
        assertEquals(10.0, destEstimate.remainingDistance?.displayDistance ?: 0.0, 0.1)
        assertEquals(600L, destEstimate.remainingTimeSeconds)
        assertEquals(nowMs + 600_000L, destEstimate.arrivalTimeAtDestination?.timeSinceEpochMillis)

        // Primary Step + Lane Guidance + Lanes Image + Secondary Preview Step
        assertEquals(2, trip.steps.size)
        assertEquals(2, trip.stepTravelEstimates.size)

        val primaryStep = trip.steps[0]
        assertTrue(primaryStep.cue?.toString().orEmpty().contains("Exit 177"))
        assertEquals("I-94 W", primaryStep.road?.toString())
        assertNotNull(primaryStep.maneuver?.icon)
        assertEquals(3, primaryStep.lanes.size)
        assertNotNull("lanesImage must be attached whenever lanes are present", primaryStep.lanesImage)
        assertEquals(
            CarLaneDirection.SHAPE_STRAIGHT,
            primaryStep.lanes[0].directions.first().shape
        )
        assertFalse(primaryStep.lanes[0].directions.first().isRecommended)
        assertTrue(primaryStep.lanes[2].directions.first().isRecommended)

        val secondaryStep = trip.steps[1]
        assertTrue(secondaryStep.cue?.toString().orEmpty().contains("S State St"))
        assertEquals("S State St", secondaryStep.road?.toString())
        assertNotNull(secondaryStep.maneuver?.icon)
    }

    // ── 2. Dual Cluster Emission Modes & Vehicle Auto-Detect ─────────────────────────────

    @Test
    fun autoDetectResolvesMachEGatedFlexContinuousAndUnrecognizedContinuous() {
        val machEIdentity = VehicleIdentity(
            bluetoothAddress = "AA:BB:CC:11:22:33",
            bluetoothName = "Mustang Mach-E SYNC 4A",
            carMake = "Ford",
            carModel = "Mustang Mach-E",
            carYear = 2023
        )
        val flexIdentity = VehicleIdentity(
            bluetoothAddress = "AA:BB:CC:44:55:66",
            bluetoothName = "SYNC",
            carMake = "Ford",
            carModel = "Flex",
            carYear = 2018
        )
        val unrecognizedIdentity = VehicleIdentity(
            bluetoothAddress = "AA:BB:CC:77:88:99",
            bluetoothName = "Honda HandsFreeLink",
            carMake = "Honda",
            carModel = "Accord",
            carYear = 2021
        )

        assertEquals(
            EffectiveClusterEmissionMode.GATED,
            VehicleProfileClassifier.resolveEffectiveClusterMode(
                telemetryMode = ClusterTelemetryMode.AUTO,
                identity = machEIdentity
            )
        )
        assertEquals(
            EffectiveClusterEmissionMode.CONTINUOUS_FULL_TRIP,
            VehicleProfileClassifier.resolveEffectiveClusterMode(
                telemetryMode = ClusterTelemetryMode.AUTO,
                identity = flexIdentity
            )
        )
        assertEquals(
            EffectiveClusterEmissionMode.CONTINUOUS_FULL_TRIP,
            VehicleProfileClassifier.resolveEffectiveClusterMode(
                telemetryMode = ClusterTelemetryMode.AUTO,
                identity = unrecognizedIdentity
            )
        )

        // Explicit overrides take precedence over auto-detection
        assertEquals(
            EffectiveClusterEmissionMode.CONTINUOUS_FULL_TRIP,
            VehicleProfileClassifier.resolveEffectiveClusterMode(
                telemetryMode = ClusterTelemetryMode.CONTINUOUS_FULL_TRIP,
                identity = machEIdentity
            )
        )
        assertEquals(
            EffectiveClusterEmissionMode.GATED,
            VehicleProfileClassifier.resolveEffectiveClusterMode(
                telemetryMode = ClusterTelemetryMode.GATED,
                identity = flexIdentity
            )
        )
    }

    @Test
    fun syncStateStreamsContinuous1HzFullTripForFlexAndGatesDistantTurnsForMachE() {
        val dest = RouteDestination("p1", "Home", "123 Oak St", 42.3, -83.1)
        val farHighwayStep = NavStepPreview(
            instruction = "Take exit 42 toward M-14",
            roadName = "M-14 W",
            distanceMeters = 8_046, // 5.0 miles away (well outside 1.5 mi Gated threshold)
            remainingMeters = 32_186,
            remainingSeconds = 1_200,
            maneuverDirection = ManeuverDirection.RAMP_RIGHT,
            exitNumber = "42",
            isHighwayRoad = true,
            nextStep = NextNavStepPreview(
                instruction = "Turn right onto Maple Rd",
                roadName = "Maple Rd",
                distanceMeters = 1_200,
                maneuverDirection = ManeuverDirection.RIGHT
            )
        )

        val flexTrips = mutableListOf<Trip>()
        val flexController = ClusterNavigationController(
            carContext = dummyCarContext(),
            tripSinkOverride = { flexTrips.add(it) },
            onStopNavigationFromCar = {}
        )
        val flexProfile = VehicleProfile.presetFordFlex()

        // Tick 1 at t=1000ms -> Continuous Full-Trip includes primary + preview steps even at 5.0 mi out
        flexController.syncState(
            mode = ClusterTbtMode.SMART_HYBRID_GATED,
            destination = dest,
            step = farHighwayStep,
            currentRoadName = "I-94 W",
            currentSpeedMps = 31.0,
            drivingEnvironmentMode = DrivingEnvironmentMode.HIGHWAY,
            isTripCompleted = false,
            nowEpochMs = 1_000L,
            telemetryMode = ClusterTelemetryMode.AUTO,
            activeVehicleProfile = flexProfile
        )
        assertEquals(1, flexTrips.size)
        assertEquals(2, flexTrips.last().steps.size)
        assertEquals("I-94 W", flexTrips.last().currentRoad?.toString())

        // Tick 2 at t=2000ms (1 Hz later) -> streams continuously
        flexController.syncState(
            mode = ClusterTbtMode.SMART_HYBRID_GATED,
            destination = dest,
            step = farHighwayStep.copy(distanceMeters = 8_015, remainingMeters = 32_155),
            currentRoadName = "I-94 W",
            currentSpeedMps = 31.0,
            drivingEnvironmentMode = DrivingEnvironmentMode.HIGHWAY,
            isTripCompleted = false,
            nowEpochMs = 2_000L,
            telemetryMode = ClusterTelemetryMode.AUTO,
            activeVehicleProfile = flexProfile
        )
        assertEquals(2, flexTrips.size)
        assertEquals(2, flexTrips.last().steps.size)

        // Now compare Mach-E in AUTO (Gated): at 5.0 mi out, distant maneuver step is omitted
        val machETrips = mutableListOf<Trip>()
        val machEController = ClusterNavigationController(
            carContext = dummyCarContext(),
            tripSinkOverride = { machETrips.add(it) },
            onStopNavigationFromCar = {}
        )
        val machEProfile = VehicleProfile.presetMachE()
        machEController.syncState(
            mode = ClusterTbtMode.SMART_HYBRID_GATED,
            destination = dest,
            step = farHighwayStep,
            currentRoadName = "I-94 W",
            currentSpeedMps = 31.0,
            drivingEnvironmentMode = DrivingEnvironmentMode.HIGHWAY,
            isTripCompleted = false,
            nowEpochMs = 1_000L,
            telemetryMode = ClusterTelemetryMode.AUTO,
            activeVehicleProfile = machEProfile
        )
        assertEquals(1, machETrips.size)
        assertEquals(0, machETrips.last().steps.size)
        assertEquals(1, machETrips.last().destinations.size)

        // When Mach-E moves inside 1.5 mi highway threshold (2,000 m) -> steps turn ON
        machEController.syncState(
            mode = ClusterTbtMode.SMART_HYBRID_GATED,
            destination = dest,
            step = farHighwayStep.copy(distanceMeters = 2_000),
            currentRoadName = "I-94 W",
            currentSpeedMps = 31.0,
            drivingEnvironmentMode = DrivingEnvironmentMode.HIGHWAY,
            isTripCompleted = false,
            nowEpochMs = 2_000L,
            telemetryMode = ClusterTelemetryMode.AUTO,
            activeVehicleProfile = machEProfile
        )
        assertEquals(2, machETrips.size)
        assertEquals(2, machETrips.last().steps.size)
    }

    // ── 3. Per-Vehicle Profile Engine, JSON Purity & Ford Flex Avatar ─────────────────────

    @Test
    fun perVehicleProfilesMatchBindAndSerializeWithoutDetectorState() {
        val base = VehicleProfileClassifier.ensureBaseProfiles(emptyMap())
        assertTrue(base.containsKey(VehicleProfile.DEFAULT_STANDALONE_ID))
        assertTrue(base.containsKey(VehicleProfile.PRESET_MACH_E_ID))
        assertTrue(base.containsKey(VehicleProfile.PRESET_FORD_FLEX_ID))

        // User pre-edits Ford Flex offline to Rapid Red before ever connecting
        val preEditedFlex = base[VehicleProfile.PRESET_FORD_FLEX_ID]!!.copy(
            paintColor = VehiclePaintColor.RAPID_RED,
            clusterTelemetryMode = ClusterTelemetryMode.CONTINUOUS_FULL_TRIP
        )
        val updatedMap = base + (preEditedFlex.id to preEditedFlex)

        // First connection to 2018 Ford Flex binds BT MAC & preserves offline edits
        val flexBtIdentity = VehicleIdentity(
            bluetoothAddress = "11:22:33:44:55:66",
            bluetoothName = "Ford Flex SYNC 3",
            carMake = "Ford",
            carModel = "Flex",
            carYear = 2018
        )
        val (matchedFlex, shouldPersist) = VehicleProfileClassifier.matchOrCreateProfile(flexBtIdentity, updatedMap)
        assertTrue(shouldPersist)
        assertEquals(VehicleProfile.PRESET_FORD_FLEX_ID, matchedFlex.id)
        assertEquals(VehicleAvatarModel.FLEX, matchedFlex.avatarModel)
        assertEquals(VehiclePaintColor.RAPID_RED, matchedFlex.paintColor)
        assertEquals("11:22:33:44:55:66", matchedFlex.bluetoothAddress)

        // JSON codec round-trips cleanly and contains ZERO radar detector fields
        val encoded = VehicleProfileJsonCodec.encode(updatedMap + (matchedFlex.id to matchedFlex))
        assertFalse("Vehicle profiles must never store R8 state", encoded.contains("preferredR8", ignoreCase = true))
        assertFalse("Vehicle profiles must never store detector state", encoded.contains("detector", ignoreCase = true))
        val decoded = VehicleProfileJsonCodec.decode(encoded)
        assertEquals(matchedFlex, decoded[VehicleProfile.PRESET_FORD_FLEX_ID])

        // VehicleProfileMonitor ignores Uniden R8 Bluetooth names
        assertTrue(VehicleProfileMonitor.isIgnoredDetectorName("Uniden R8"))
        assertTrue(VehicleProfileMonitor.isIgnoredDetectorName("R8w-BLE"))
        assertNull(
            VehicleProfileMonitor.buildCombinedIdentity(
                btAddress = "DE:AD:BE:EF:00:01",
                btName = "Uniden R8",
                carHardwareInfo = null
            )
        )
    }

    @Test
    fun fordFlexAvatarRendersOpaqueSilhouetteAndDisablesStripes() {
        assertFalse(VehicleAvatarModel.FLEX.supportsStripes)
        assertEquals(
            VehicleStripeStyle.NONE,
            VehicleStripeStyle.normalizeForModel(VehicleAvatarModel.FLEX, VehicleStripeStyle.WHITE)
        )
        MachEVehicleDrawable.clearCache()
        val size = 200
        val nightBmp = MachEVehicleDrawable.createBitmap(
            sizePx = size,
            headlightsOn = true,
            model = VehicleAvatarModel.FLEX,
            paintColor = VehiclePaintColor.CARBONIZED_GRAY
        )
        val dayBmp = MachEVehicleDrawable.createBitmap(
            sizePx = size,
            headlightsOn = false,
            model = VehicleAvatarModel.FLEX,
            paintColor = VehiclePaintColor.CARBONIZED_GRAY
        )
        val bodyPixel = dayBmp.getPixel((size * 0.50f).toInt(), (size * 0.55f).toInt())
        assertTrue("Ford Flex body must render opaque pixels", Color.alpha(bodyPixel) > 200)
        val headlightPixel = nightBmp.getPixel((size * 0.28f).toInt(), (size * 0.08f).toInt())
        assertTrue("Ford Flex night icon must render forward headlight cones", Color.alpha(headlightPixel) > 20)
    }

    // ── 4. Ephemeral 6s Discovery & Mid-Drive Disconnect Guard ────────────────────────────

    @Test
    fun sessionDiscoveryTimeoutAndMidDriveDisconnectGuardBehaveCleanly() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        testScope = scope

        assertEquals(6_000L, UnidenR8BleManager.SESSION_DISCOVERY_SCAN_MS)

        val manager = UnidenR8BleManager(
            context = context,
            scope = scope,
            onAlertReceived = {},
            onMuteStateUpdated = {}
        )

        // 1. Startup passive discovery without BT permissions / detector transitions cleanly to STANDALONE_GPS
        manager.startSessionDiscoveryScan(preferredAddress = "AA:BB:CC:DD:EE:FF", resetSessionConnectedFlag = true)
        assertEquals(DetectorSessionMode.STANDALONE_GPS, RadarAppState.detectorSessionMode.value)
        assertEquals(UnidenConnectionState.Disconnected, RadarAppState.unidenConnectionState.value)
        assertFalse(manager.wasDetectorConnectedThisSession())
        assertFalse(manager.isReconnectScheduledForTest())

        // 2. Mid-Drive Disconnect Guard: when wasDetectorConnectedThisSession == false,
        //    a disconnect event MUST NOT emit an Error or schedule a reconnect loop.
        val firedBeforeConnect = manager.handleUnexpectedDisconnectPolicy(status = 133)
        assertFalse("Must suppress disconnect warnings when detector never connected", firedBeforeConnect)
        assertEquals(DetectorSessionMode.STANDALONE_GPS, RadarAppState.detectorSessionMode.value)
        assertEquals(UnidenConnectionState.Disconnected, RadarAppState.unidenConnectionState.value)
        assertFalse(manager.isReconnectScheduledForTest())

        // 3. After a genuine GATT connection in this session, a mid-drive drop fires the warning!
        manager.markSessionConnectedForTest(true)
        assertTrue(RadarAppState.wasDetectorConnectedThisSession.value)
        val firedAfterConnect = manager.handleUnexpectedDisconnectPolicy(status = 8)
        assertTrue("Must emit disconnect warning when detector drops mid-drive", firedAfterConnect)
        assertTrue(
            "Expected Error state on mid-drive drop, got ${RadarAppState.unidenConnectionState.value}",
            RadarAppState.unidenConnectionState.value is UnidenConnectionState.Error
        )
        assertTrue(
            (RadarAppState.unidenConnectionState.value as UnidenConnectionState.Error)
                .message.contains("Detector Disconnected", ignoreCase = true)
        )
    }

    // ── Helpers for Fake CarContext / NavigationManager ──────────────────────────────────

    private fun dummyCarContext(): CarContext {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val ctor = CarContext::class.java.declaredConstructors.firstOrNull { it.parameterTypes.size == 2 }
        if (ctor != null) {
            ctor.isAccessible = true
            val dispatcher = Class.forName("androidx.car.app.HostDispatcher").getDeclaredConstructor().apply {
                isAccessible = true
            }.newInstance()
            val manager = Class.forName("androidx.car.app.managers.ManagerCache").getDeclaredConstructor().apply {
                isAccessible = true
            }.newInstance()
            // Fallback via sun.misc.Unsafe if CarContext constructor signature differs
            return runCatching { allocateWithoutConstructor(CarContext::class.java) }.getOrElse {
                error("Cannot allocate CarContext: ${it.message}")
            }
        }
        return allocateWithoutConstructor(CarContext::class.java)
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> allocateWithoutConstructor(clazz: Class<T>): T {
        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val field = unsafeClass.getDeclaredField("theUnsafe").apply { isAccessible = true }
        val unsafe = field.get(null)
        val allocMethod = unsafeClass.getMethod("allocateInstance", Class::class.java)
        return allocMethod.invoke(unsafe, clazz) as T
    }
}
