package com.example

import android.app.Application
import android.bluetooth.BluetoothGattCharacteristic
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.location.Location
import android.os.Looper
import android.view.View
import androidx.core.content.ContextCompat
import androidx.navigation.compose.ComposeNavigator
import androidx.navigation.compose.composable
import androidx.navigation.createGraph
import androidx.test.core.app.ApplicationProvider
import com.example.auto.HudSpeedRadarGaugeView
import com.example.auto.MapThemeResolver
import com.example.auto.RadarBandMeterRenderer
import com.example.auto.TripSummaryOverlayView
import com.example.sabre.SabreBroadcastReceiver
import com.example.sabre.SabreClient
import com.example.service.RadarForegroundService
import com.example.state.ActiveTripTelemetry
import com.example.state.AppThemeMode
import com.example.state.BandIntensitySnapshot
import com.example.state.FilterMode
import com.example.state.MapStyleMode
import com.example.state.MapViewTheme
import com.example.state.RadarAppState
import com.example.state.RadarBand
import com.example.state.RadarDirection
import com.example.state.RadarHudSettings
import com.example.state.RouteDestination
import com.example.state.SabreAlertType
import com.example.state.TripSummary
import com.example.state.UnidenAlert
import com.example.state.UnidenConnectionState
import com.example.trip.TripSessionTracker
import com.example.trip.TripSummaryStore
import com.example.ui.theme.BadgeTextWhite
import com.example.ui.theme.DayRadarColors
import com.example.ui.theme.NightRadarColors
import com.example.uniden.UnidenPacketParser
import com.example.uniden.UnidenPacketParser.ParsedR8Packet
import org.json.JSONObject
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
import org.robolectric.Shadows
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AllWorkstreamsVerificationTest {

    private lateinit var appContext: Application

    @Before
    fun setup() {
        appContext = ApplicationProvider.getApplicationContext()
        RadarAppState.updateSettings(RadarHudSettings())
        RadarAppState.updateSabreAlerts(emptyList(), emptyList(), FilterMode.NO_FIX)
        RadarAppState.updateSabreIpcDiagnostics { RadarAppState.SabreIpcDiagnostics() }
    }

    @After
    fun tearDown() {
        RadarAppState.resetSessionLifecycleForTest()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    // ── Workstream 1: Uniden R8w Native BLE ASCII CSV (6EB675AB) & POI Status (15005991) ──

    @Test
    fun `parses exact captured Uniden R8w 6EB675AB ASCII CSV Ka-band frames`() {
        // Exact bytes observed in live R8w Diagnostics capture: "1,00,KA,1,28,34.725,0"
        val liveCapture1 = "1,00,KA,1,28,34.725,0".toByteArray(Charsets.US_ASCII)
        assertTrue(UnidenPacketParser.looksLikeAsciiCsvFrame(liveCapture1))
        val parsed1 = UnidenPacketParser.parseAlertPacket(liveCapture1)
        assertTrue("Expected Alert packet for live Ka capture", parsed1 is ParsedR8Packet.Alert)
        val alert1 = (parsed1 as ParsedR8Packet.Alert).alert
        assertEquals(RadarBand.KA, alert1.band)
        assertEquals(RadarDirection.FRONT, alert1.direction)
        assertEquals(34.725, alert1.frequencyGhz!!, 0.001)
        assertTrue("Signal bars should normalize into 1..8", alert1.signalBars in 6..8)
        assertFalse(alert1.isMuted)

        // Second live frame with signal 27: "1,00,KA,1,27,34.725,0"
        val liveCapture2 = "1,00,KA,1,27,34.725,0".toByteArray(Charsets.US_ASCII)
        val parsed2 = UnidenPacketParser.parseAlertPacket(liveCapture2)
        assertTrue(parsed2 is ParsedR8Packet.Alert)
        val alert2 = (parsed2 as ParsedR8Packet.Alert).alert
        assertEquals(RadarBand.KA, alert2.band)
        assertEquals(34.725, alert2.frequencyGhz!!, 0.001)

        // Idle heartbeat returns Heartbeat (no false alert)
        val idle = "0,00,00,0,00,0.000,0".toByteArray(Charsets.US_ASCII)
        assertTrue(UnidenPacketParser.looksLikeAsciiCsvFrame(idle))
        assertTrue(UnidenPacketParser.parseAlertPacket(idle) is ParsedR8Packet.Heartbeat)

        // K-band side muted, Laser rear, MRCD front
        val kParsed = UnidenPacketParser.parseAlertPacket("1,01,K,2,18,24.150,1".toByteArray(Charsets.US_ASCII))
        assertTrue(kParsed is ParsedR8Packet.Alert)
        val kMuted = (kParsed as ParsedR8Packet.Alert).alert
        assertEquals(RadarBand.K, kMuted.band)
        assertEquals(RadarDirection.SIDE, kMuted.direction)
        assertEquals(24.150, kMuted.frequencyGhz!!, 0.001)
        assertTrue(kMuted.isMuted)

        val laserParsed = UnidenPacketParser.parseAlertPacket("1,00,LASER,3,30,0,0".toByteArray(Charsets.US_ASCII))
        assertTrue(laserParsed is ParsedR8Packet.Alert)
        val laserRear = (laserParsed as ParsedR8Packet.Alert).alert
        assertEquals(RadarBand.LASER, laserRear.band)
        assertEquals(RadarDirection.REAR, laserRear.direction)
        assertEquals(8, laserRear.signalBars)

        val mrcdParsed = UnidenPacketParser.parseAlertPacket("1,00,MRCD,1,20,24.100,0".toByteArray(Charsets.US_ASCII))
        assertTrue(mrcdParsed is ParsedR8Packet.Alert)
        assertEquals(RadarBand.MRCD, (mrcdParsed as ParsedR8Packet.Alert).alert.band)
    }

    @Test
    fun `selectGattPair prioritizes Uniden R8w 6EB675AB over legacy B612 and recognizes 15005991`() {
        assertTrue(UnidenPacketParser.isR8wAlertsCharacteristic(UnidenPacketParser.R8W_ALERTS_CHAR_UUID))
        assertTrue(UnidenPacketParser.isR8wPoiStatusCharacteristic(UnidenPacketParser.R8W_POI_STATUS_CHAR_UUID))

        val candidates = listOf(
            UnidenPacketParser.GattCharacteristicDescriptor(
                serviceUuid = UnidenPacketParser.UNIDEN_SERVICE_UUID,
                characteristicUuid = UnidenPacketParser.NOTIFY_CHAR_UUID,
                properties = BluetoothGattCharacteristic.PROPERTY_NOTIFY
            ),
            UnidenPacketParser.GattCharacteristicDescriptor(
                serviceUuid = UnidenPacketParser.R8W_SERVICE_UUID,
                characteristicUuid = UnidenPacketParser.R8W_ALERTS_CHAR_UUID,
                properties = BluetoothGattCharacteristic.PROPERTY_NOTIFY
            ),
            UnidenPacketParser.GattCharacteristicDescriptor(
                serviceUuid = UnidenPacketParser.R8W_SERVICE_UUID,
                characteristicUuid = UnidenPacketParser.R8W_POI_STATUS_CHAR_UUID,
                properties = BluetoothGattCharacteristic.PROPERTY_NOTIFY or BluetoothGattCharacteristic.PROPERTY_WRITE
            )
        )
        val pair = UnidenPacketParser.selectGattPair(candidates)
        assertEquals(UnidenPacketParser.R8W_ALERTS_CHAR_UUID, pair.notify?.characteristicUuid)
        assertTrue(pair.profileLabel.contains("6EB675AB"))
    }

    // ── Workstream 2: Auto / Day / Night Map Fix ──

    @Test
    fun `Auto Day Night and Satellite map themes resolve natively via TomTom or dark cockpit grid when key missing`() {
        val fakeKey = "tt_workstream_key"
        val autoDark = MapThemeResolver.resolveTileStack(
            isDark = true,
            viewTheme = MapViewTheme.AUTO_ADAPTIVE,
            tomTomApiKeyOverride = fakeKey
        )
        assertEquals("TomTomBasicNight", autoDark.baseTileSource.name())
        assertFalse(autoDark.invertBaseColors)
        assertNull(MapThemeResolver.colorFilterForTileStack(autoDark, isDark = true))

        val autoLight = MapThemeResolver.resolveTileStack(
            isDark = false,
            viewTheme = MapViewTheme.AUTO_ADAPTIVE,
            tomTomApiKeyOverride = fakeKey
        )
        assertEquals("TomTomBasicMain", autoLight.baseTileSource.name())
        assertFalse(autoLight.invertBaseColors)
        assertNull(MapThemeResolver.colorFilterForTileStack(autoLight, isDark = false))

        val forcedSat = MapThemeResolver.resolveTileStack(
            isDark = true,
            viewTheme = MapViewTheme.SATELLITE,
            tomTomApiKeyOverride = fakeKey
        )
        assertEquals("TomTomSatelliteMain", forcedSat.baseTileSource.name())
        assertNull(forcedSat.overlayTileSource)
        assertTrue(forcedSat.useUprightVectorLabels)
        assertEquals(fakeKey, forcedSat.vectorLabelApiKey)

        val missingKeyStack = MapThemeResolver.resolveTileStack(
            isDark = true,
            viewTheme = MapViewTheme.STEALTH_DARK,
            tomTomApiKeyOverride = null
        )
        assertTrue(missingKeyStack.requiresTomTomKey)
        assertEquals("TomTomKeyRequiredGrid", missingKeyStack.baseTileSource.name())
    }

    // ── Workstream 3: Android Auto Highway Radar Assets & HUD Gauge ──

    @Test
    fun `Android Auto Highway Radar vector drawables load and HudSpeedRadarGaugeView draws arrows and bogeys`() {
        val drawableIds = listOf(
            R.drawable.ic_zoom_in,
            R.drawable.ic_zoom_out,
            R.drawable.ic_recenter,
            R.drawable.ic_map_layers,
            R.drawable.ic_report_alert,
            R.drawable.ic_settings_gear
        )
        drawableIds.forEach { resId ->
            assertNotNull("Missing drawable $resId", ContextCompat.getDrawable(appContext, resId))
        }

        val view = HudSpeedRadarGaugeView(appContext)
        view.updateTelemetry(
            speedMph = 76.0,
            speedLimitMph = 65,
            activeRadar = UnidenAlert(
                id = "ka_live",
                band = RadarBand.KA,
                frequencyGhz = 34.725,
                signalBars = 7,
                direction = RadarDirection.FRONT,
                isMuted = false
            ),
            unidenState = UnidenConnectionState.Connected("R8w", "AA:BB:CC:DD:EE:FF"),
            isMuted = false,
            isNight = true,
            bogeyCount = 3
        )
        view.measure(
            View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.AT_MOST)
        )
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        val bmp = Bitmap.createBitmap(
            view.measuredWidth.coerceAtLeast(1),
            view.measuredHeight.coerceAtLeast(1),
            Bitmap.Config.ARGB_8888
        )
        view.draw(Canvas(bmp))
        assertTrue(view.measuredWidth > 0 && view.measuredHeight > 0)
    }

    // ── Workstream 4: WZSabre IPC v1.2 Request & Broadened Response Handling ──

    @Test
    fun `SabreClient v1_2 request payload contains WzSabre v2_3 lat lon radius_m and standard SABRE v1_2 fields`() {
        val client = SabreClient(appContext)
        val loc = Location("gps").apply {
            latitude = 34.0522
            longitude = -118.2437
        }
        val jsonStr = client.buildFetchRequestDataJson(
            location = loc,
            lookaheadMiles = 10.0,
            responseAction = "${appContext.packageName}.SABRE_FETCH_RESPONSE",
            requestId = "req_123"
        )
        val obj = JSONObject(jsonStr)
        assertEquals(9, obj.length())
        assertEquals("req_123", obj.getString("request_id"))
        assertEquals(34.0522, obj.getDouble("lat"), 0.0001)
        assertEquals(-118.2437, obj.getDouble("lon"), 0.0001)
        assertTrue(obj.getDouble("radius_m") >= 16093.44)
        assertEquals(34.0522, obj.getDouble("latitude"), 0.0001)
        assertEquals(-118.2437, obj.getDouble("longitude"), 0.0001)
        assertTrue(obj.getDouble("radius") >= 16093.44)
        assertEquals(obj.getDouble("radius"), obj.getDouble("radius_m"), 0.001)
        assertEquals("${appContext.packageName}.SABRE_FETCH_RESPONSE", obj.getString("response_action"))
        assertEquals(appContext.packageName, obj.getString("package_name"))
    }

    @Test
    fun `SabreBroadcastReceiver accepts broadened WZSabre actions and updates SabreIpcDiagnostics`() {
        val pluginUid = 10512
        val shadowPm = shadowOf(appContext.packageManager)
        val appInfo = ApplicationInfo().apply {
            packageName = "app.sabre.wzsabre"
            uid = pluginUid
        }
        shadowPm.installPackage(PackageInfo().apply {
            packageName = "app.sabre.wzsabre"
            applicationInfo = appInfo
        })

        val intent = Intent(SabreBroadcastReceiver.ACTION_ALERTS_RESPONSE).apply {
            putExtra(
                "result",
                """{"alerts":[{"id":"wz_99","type":"POLICE","lat":34.06,"lng":-118.25,"road_name":"I-10 W"}]}"""
            )
        }
        val outcome = SabreBroadcastReceiver.processValidatedIntent(
            context = appContext,
            intent = intent,
            sentFromPackage = "app.sabre.wzsabre",
            sentFromUid = pluginUid
        )
        assertTrue(outcome.accepted)
        assertEquals(1, outcome.alertsParsed)
        val diag = RadarAppState.sabreIpcDiagnostics.value
        assertTrue(diag.handshakeConfirmed)
        assertEquals(1, diag.lastAlertCount)
        assertNotNull(diag.lastResponseAtMs)
    }

    // ── Workstream 5: Settings Access Never Lost After Switching Tabs / Diagnostics ──

    @Test
    fun `navigateToTab cleanly switches to Settings even after visiting Diagnostics Co-Pilot and other tabs`() {
        val navController = androidx.navigation.NavHostController(appContext).apply {
            navigatorProvider.addNavigator(ComposeNavigator())
            graph = createGraph(startDestination = "cockpit") {
                listOf("cockpit", "navigate", "devices", "settings", ROUTE_DIAGNOSTICS, ROUTE_COPILOT).forEach { r ->
                    composable(r) {}
                }
            }
        }
        navController.navigate("devices")
        navController.navigate(ROUTE_DIAGNOSTICS)
        assertEquals(ROUTE_DIAGNOSTICS, navController.currentDestination?.route)

        navigateToTab(navController, "settings")
        assertEquals("settings", navController.currentDestination?.route)

        navController.navigate(ROUTE_COPILOT)
        assertEquals(ROUTE_COPILOT, navController.currentDestination?.route)

        navigateToTab(navController, "navigate")
        assertEquals("navigate", navController.currentDestination?.route)

        navigateToTab(navController, "settings")
        assertEquals("settings", navController.currentDestination?.route)
    }

    // ── Workstream 6: Restart Crash Prevention (FGS API 34+ Permissions & Stale Exit Flag) ──

    @Test
    fun `RadarForegroundService safely defers start without crashing when permissions are revoked on Android 14+`() {
        assertFalse(RadarForegroundService.hasAnyForegroundPermission(appContext))
        val started = RadarForegroundService.start(appContext)
        assertFalse("FGS start must gracefully defer instead of throwing SecurityException", started)
        assertFalse(
            "CarConnection provider check must return false when Android Auto host is absent",
            RadarForegroundService.isCarConnectionProviderAvailable(appContext)
        )
    }

    @Test
    fun `stale shouldExitApp flag from previous Android Auto disconnect clears cleanly on restart`() {
        RadarAppState.onCarConnected()
        RadarAppState.onCarDisconnected()
        assertTrue(RadarAppState.shouldExitApp.value)

        RadarAppState.acknowledgeExitHandled()
        assertFalse("Restart must clear stale exit flag so MainActivity does not immediately finish", RadarAppState.shouldExitApp.value)
    }

    // ── Workstream 7: Dedicated Android Auto Radar Band Intensity Dashboard (X, K, Ka) ──

    @Test
    fun `RadarAppState bandDashboardState tracks live X K Ka intensities frequencies directions and clears cleanly`() {
        val kaAlert = UnidenAlert(
            id = "ka_1",
            band = RadarBand.KA,
            frequencyGhz = 34.725,
            signalBars = 7,
            direction = RadarDirection.FRONT,
            isMuted = false
        )
        RadarAppState.updateActiveRadarAlert(kaAlert)

        val kAlert = UnidenAlert(
            id = "k_1",
            band = RadarBand.K,
            frequencyGhz = 24.150,
            signalBars = 4,
            direction = RadarDirection.SIDE,
            isMuted = true
        )
        RadarAppState.updateActiveRadarAlert(kAlert)

        val xAlert = UnidenAlert(
            id = "x_1",
            band = RadarBand.X,
            frequencyGhz = 10.525,
            signalBars = 2,
            direction = RadarDirection.REAR,
            isMuted = false
        )
        RadarAppState.updateActiveRadarAlert(xAlert)

        val dash = RadarAppState.bandDashboardState.value
        assertTrue(dash.hasAnyActiveBand)

        assertTrue(dash.kaBand.isActive)
        assertEquals(7, dash.kaBand.signalBars)
        assertEquals(7, dash.kaBand.peakBars)
        assertEquals("34.725 GHz", dash.kaBand.formattedFrequencyLabel())
        assertEquals("███████░", dash.kaBand.visualBarString())
        assertEquals(RadarDirection.FRONT, dash.kaBand.direction)

        assertTrue(dash.kBand.isActive)
        assertEquals(4, dash.kBand.signalBars)
        assertEquals("24.150 GHz", dash.kBand.formattedFrequencyLabel())
        assertEquals("████░░░░", dash.kBand.visualBarString())
        assertTrue(dash.kBand.isMuted)

        assertTrue(dash.xBand.isActive)
        assertEquals(2, dash.xBand.signalBars)
        assertEquals("10.525 GHz", dash.xBand.formattedFrequencyLabel())
        assertEquals("██░░░░░░", dash.xBand.visualBarString())
        assertEquals(RadarDirection.REAR, dash.xBand.direction)

        // Laser alert activates dedicated laser indicator
        RadarAppState.updateActiveRadarAlert(
            UnidenAlert(
                id = "laser_1",
                band = RadarBand.LASER,
                frequencyGhz = null,
                signalBars = 8,
                direction = RadarDirection.REAR,
                isMuted = false
            )
        )
        assertTrue(RadarAppState.bandDashboardState.value.laserActive)
        assertEquals(RadarDirection.REAR, RadarAppState.bandDashboardState.value.laserDirection)

        // Clearing alert resets active signals while preserving standby nominal ranges
        RadarAppState.updateActiveRadarAlert(null)
        val cleared = RadarAppState.bandDashboardState.value
        assertFalse(cleared.hasAnyActiveBand)
        assertEquals("33.4–36.0 GHz", cleared.kaBand.formattedFrequencyLabel())
        assertEquals("24.05–24.25 GHz", cleared.kBand.formattedFrequencyLabel())
        assertEquals("10.50–10.55 GHz", cleared.xBand.formattedFrequencyLabel())
    }

    @Test
    fun `RadarBandMeterRenderer draws per-band visual bar meters and unified X K Ka cockpit spectrum`() {
        val kaSnap = BandIntensitySnapshot(
            band = RadarBand.KA,
            signalBars = 7,
            peakBars = 8,
            frequencyGhz = 34.725,
            direction = RadarDirection.FRONT,
            isActive = true
        )
        val kStandby = BandIntensitySnapshot(
            band = RadarBand.K,
            signalBars = 0,
            peakBars = 3,
            frequencyGhz = null,
            isActive = false
        )

        val darkRowBmp = RadarBandMeterRenderer.renderBandRowBarBitmap(kaSnap, isDark = true)
        assertEquals(192, darkRowBmp.width)
        assertEquals(128, darkRowBmp.height)

        val lightRowBmp = RadarBandMeterRenderer.renderBandRowBarBitmap(kStandby, isDark = false)
        assertEquals(192, lightRowBmp.width)
        assertEquals(128, lightRowBmp.height)

        RadarAppState.updateActiveRadarAlert(
            UnidenAlert(
                id = "ka_render",
                band = RadarBand.KA,
                frequencyGhz = 34.725,
                signalBars = 6,
                direction = RadarDirection.FRONT,
                isMuted = false
            )
        )
        val spectrumDark = RadarBandMeterRenderer.renderFullDashboardSpectrumBitmap(
            dashboard = RadarAppState.bandDashboardState.value,
            connectionState = UnidenConnectionState.Connected("Uniden R8w", "AA:BB:CC:DD:EE:FF"),
            speedMph = 72.0,
            speedLimitMph = 65,
            isMuted = false,
            isDark = true
        )
        assertEquals(560, spectrumDark.width)
        assertEquals(560, spectrumDark.height)

        val spectrumLight = RadarBandMeterRenderer.renderFullDashboardSpectrumBitmap(
            dashboard = RadarAppState.bandDashboardState.value,
            connectionState = UnidenConnectionState.Disconnected,
            speedMph = 0.0,
            speedLimitMph = null,
            isMuted = true,
            isDark = false
        )
        assertEquals(560, spectrumLight.width)
        assertEquals(560, spectrumLight.height)
    }

    // ── Workstream 8: Day/Night/System App Theme & High-Contrast Warning Badges ──

    @Test
    fun `AppThemeMode cycles cleanly and overrides map darkness across System Day and Night`() {
        assertEquals(AppThemeMode.DAY, AppThemeMode.SYSTEM.next())
        assertEquals(AppThemeMode.NIGHT, AppThemeMode.DAY.next())
        assertEquals(AppThemeMode.SYSTEM, AppThemeMode.NIGHT.next())

        // SYSTEM follows host darkness
        assertTrue(MapThemeResolver.resolveEffectiveDarkMode(AppThemeMode.SYSTEM, hostIsDark = true))
        assertFalse(MapThemeResolver.resolveEffectiveDarkMode(AppThemeMode.SYSTEM, hostIsDark = false))

        // DAY always forces light even when host is dark
        assertFalse(MapThemeResolver.resolveEffectiveDarkMode(AppThemeMode.DAY, hostIsDark = true))
        val dayResolved = MapThemeResolver.resolve(
            mode = MapStyleMode.AUTO,
            carHeadlightsDarkMode = true,
            appThemeMode = AppThemeMode.DAY,
            viewTheme = MapViewTheme.AUTO_ADAPTIVE
        )
        assertFalse("AppThemeMode.DAY must override dark host when map is AUTO", dayResolved.isDark)

        // NIGHT always forces dark even when host is light
        assertTrue(MapThemeResolver.resolveEffectiveDarkMode(AppThemeMode.NIGHT, hostIsDark = false))
        val nightResolved = MapThemeResolver.resolve(
            mode = MapStyleMode.AUTO,
            carHeadlightsDarkMode = false,
            appThemeMode = AppThemeMode.NIGHT,
            viewTheme = MapViewTheme.AUTO_ADAPTIVE
        )
        assertTrue("AppThemeMode.NIGHT must override light host when map is AUTO", nightResolved.isDark)
    }

    @Test
    fun `high-contrast solid warning palettes use pure white text on solid danger warning and success badges`() {
        assertEquals(BadgeTextWhite, NightRadarColors.onDanger)
        assertEquals(BadgeTextWhite, NightRadarColors.onWarning)
        assertEquals(BadgeTextWhite, NightRadarColors.onSuccess)
        assertEquals(BadgeTextWhite, DayRadarColors.onDanger)
        assertEquals(BadgeTextWhite, DayRadarColors.onWarning)
        assertEquals(BadgeTextWhite, DayRadarColors.onSuccess)
        assertTrue(NightRadarColors.isDark)
        assertFalse(DayRadarColors.isDark)
    }

    // ── Workstream 9: Android Auto Trip Summary Overlay on Destination Arrival ──

    @Test
    fun `TripSessionTracker tracks deduplicated alerted speed traps and persists speedTrapsCount`() {
        val tracker = TripSessionTracker()
        val startMs = 1_700_000_000_000L
        tracker.startSession(nowMs = startMs, destination = "Santa Monica Pier")

        val loc1 = Location("gps").apply {
            latitude = 34.0522
            longitude = -118.2437
            speed = 26.82f // ~60 mph
        }
        val loc2 = Location("gps").apply {
            latitude = 34.0567 // ~500m north
            longitude = -118.2437
            speed = 29.06f // ~65 mph
        }
        tracker.onLocationSample(loc1, nowMs = startMs + 10_000L)
        tracker.onLocationSample(loc2, nowMs = startMs + 40_000L)

        // Speed trap + Police + Camera count as speed traps; duplicate ID deduplicates; construction does not count
        tracker.onSabreAlert("trap_1", SabreAlertType.SPEED_TRAP, nowMs = startMs + 15_000L)
        tracker.onSabreAlert("trap_1", SabreAlertType.SPEED_TRAP, nowMs = startMs + 18_000L)
        tracker.onSabreAlert("police_1", SabreAlertType.POLICE, nowMs = startMs + 22_000L)
        tracker.onSabreAlert("cam_1", SabreAlertType.CAMERA, nowMs = startMs + 25_000L)
        tracker.onSabreAlert("work_1", SabreAlertType.CONSTRUCTION, nowMs = startMs + 28_000L)
        tracker.onRadarAlert("KA_34.725", nowMs = startMs + 30_000L)

        val summary = tracker.finishSession(nowMs = startMs + 60_000L, forceSave = true)
        assertNotNull(summary)
        summary!!
        assertEquals("Santa Monica Pier", summary.destinationName)
        assertEquals(3, summary.speedTrapsCount)
        assertEquals(1, summary.radarAlertsCount)
        assertEquals(4, summary.alertedSpeedTrapsEncountered)
        assertEquals(4, summary.hazardAlertsCount)
        assertTrue(summary.distanceMiles > 0.25)
        assertTrue(summary.averageSpeedMph > 0.0)

        val roundTripped = TripSummaryStore.deserializeTrips(TripSummaryStore.serializeTrips(listOf(summary)))
        assertEquals(1, roundTripped.size)
        assertEquals(3, roundTripped.first().speedTrapsCount)
        assertEquals(4, roundTripped.first().alertedSpeedTrapsEncountered)
    }

    @Test
    fun `reaching destination publishes completedTripSummary and TripSummaryOverlayView renders all metrics`() {
        val dest = RouteDestination(
            placeId = "place_la_pier",
            name = "Santa Monica Pier",
            address = "200 Santa Monica Pier, CA",
            lat = 34.0094,
            lng = -118.4973
        )
        RadarAppState.startNavigation(dest)
        RadarAppState.updateActiveTrip(
            ActiveTripTelemetry(
                isActive = true,
                startedAtMs = System.currentTimeMillis() - 1_200_000L,
                distanceMeters = 29_611.9, // ~18.4 mi
                averageSpeedMph = 58.6,
                maxSpeedMph = 72.0,
                radarAlertsCount = 2,
                hazardAlertsCount = 3,
                speedTrapsCount = 1,
                destinationName = dest.name
            )
        )

        // Manual stop does not pop the destination-arrival overlay
        RadarAppState.markTripCompleted(reason = "Navigation stopped", arrivedAtDestination = false)
        assertNull(RadarAppState.completedTripSummary.value)

        // Reaching destination publishes the Trip Summary overlay snapshot
        RadarAppState.markTripCompleted(
            reason = "Arrived at ${dest.name}",
            destinationName = dest.name,
            arrivedAtDestination = true
        )
        val published = RadarAppState.completedTripSummary.value
        assertNotNull("Destination arrival must publish completedTripSummary", published)
        published!!
        assertEquals("Santa Monica Pier", published.destinationName)
        assertEquals(3, published.alertedSpeedTrapsEncountered)

        // Render TripSummaryOverlayView in both Night and Day modes
        val overlay = TripSummaryOverlayView(appContext)
        overlay.updateSummary(published, isNight = true)
        assertEquals("18.4 mi", overlay.distanceText)
        assertEquals("59 mph", overlay.avgSpeedText)
        assertEquals("3", overlay.speedTrapsText)
        assertEquals("Santa Monica Pier", overlay.destinationText)
        assertTrue(overlay.breakdownText.contains("2 Radar"))
        assertTrue(overlay.breakdownText.contains("1 Reported Trap"))

        val compactHeader = TripSummaryOverlayView.formatCompactHeaderText(published)
        assertTrue(compactHeader.contains("18.4 mi"))
        assertTrue(compactHeader.contains("59 mph avg"))
        assertTrue(compactHeader.contains("3 speed traps"))

        overlay.measure(
            View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.AT_MOST)
        )
        overlay.layout(0, 0, overlay.measuredWidth, overlay.measuredHeight)
        val bmp = Bitmap.createBitmap(
            overlay.measuredWidth.coerceAtLeast(1),
            overlay.measuredHeight.coerceAtLeast(1),
            Bitmap.Config.ARGB_8888
        )
        overlay.draw(Canvas(bmp))
        assertTrue(overlay.measuredWidth > 0 && overlay.measuredHeight > 0)

        overlay.refreshTheme(isNight = false)
        overlay.draw(Canvas(bmp))

        // Dismiss clears the overlay state cleanly
        RadarAppState.dismissCompletedTripSummary()
        assertNull(RadarAppState.completedTripSummary.value)
    }
}
