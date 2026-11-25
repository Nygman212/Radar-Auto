package com.example

import android.app.Application
import android.bluetooth.BluetoothGattCharacteristic
import android.content.Context
import android.content.Intent
import android.location.Location
import android.os.Process
import androidx.test.core.app.ApplicationProvider
import com.example.audio.AlertAudioManager
import com.example.auto.MapThemeResolver
import com.example.heatmap.HeatmapClusterEngine
import com.example.heatmap.HeatmapColorScheme
import com.example.heatmap.RadarHeatmapTileProvider
import com.example.phone.RadarHudViewModel
import com.example.sabre.SabreBroadcastReceiver
import com.example.sabre.SabreClient
import com.example.service.RadarForegroundService
import com.example.service.SpeedLimitProvider
import com.example.state.MapStyleMode
import com.example.state.MapViewTheme
import com.example.state.RadarAppState
import com.example.state.RadarBand
import com.example.state.RadarDirection
import com.example.state.SabreAlertType
import com.example.state.SabreHistoricalAlert
import com.example.state.UnidenAlert
import com.example.state.UnidenConnectionState
import com.example.uniden.BlePacketDirection
import com.example.uniden.BlePacketLogger
import com.example.uniden.UnidenPacketParser
import com.example.uniden.UnidenR8BleManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SystemStressTest {

    @After
    fun tearDown() {
        BlePacketLogger.setPaused(false)
        BlePacketLogger.clear()
        RadarAppState.cancelInstantMute()
        RadarAppState.setServiceRunning(false)
        RadarAppState.updateUnidenConnectionState(UnidenConnectionState.Disconnected)
    }

    @Test
    fun `RadarHudViewModel BLE scan and connect reject cleanly without FGS crash when BT permissions denied`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        RadarAppState.setServiceRunning(false)
        RadarAppState.updateUnidenConnectionState(UnidenConnectionState.Disconnected)
        val viewModel = RadarHudViewModel(app)

        viewModel.startBleScan()
        assertFalse(RadarAppState.serviceRunning.value)
        assertTrue(RadarAppState.unidenConnectionState.value is UnidenConnectionState.PairingRequired)

        RadarAppState.updateUnidenConnectionState(UnidenConnectionState.Disconnected)
        viewModel.connectR8ByAddress("   ")
        assertTrue(RadarAppState.unidenConnectionState.value is UnidenConnectionState.Disconnected)

        viewModel.connectR8ByAddress("AA:BB:CC:DD:EE:FF")
        assertFalse(RadarAppState.serviceRunning.value)
        assertTrue(RadarAppState.unidenConnectionState.value is UnidenConnectionState.PairingRequired)
    }

    @Test
    fun `UnidenR8BleManager handles 80-packet mixed burst, secondary 0xAA55 promotion, unmapped UUIDs, and 250-entry log cap`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val receivedAlerts = mutableListOf<UnidenAlert?>()
        val muteUpdates = mutableListOf<Boolean>()
        val manager = UnidenR8BleManager(
            context = context,
            scope = scope,
            onAlertReceived = { receivedAlerts.add(it) },
            onMuteStateUpdated = { muteUpdates.add(it) }
        )

        BlePacketLogger.clear()
        BlePacketLogger.setPaused(false)

        val b612Char = BluetoothGattCharacteristic(
            UnidenPacketParser.NOTIFY_CHAR_UUID,
            BluetoothGattCharacteristic.PROPERTY_NOTIFY,
            0
        )
        val unmappedChar = BluetoothGattCharacteristic(
            UUID.fromString("0000ffe9-0000-1000-8000-00805f9b34fb"),
            BluetoothGattCharacteristic.PROPERTY_NOTIFY,
            0
        )
        val secondaryPromoteChar = BluetoothGattCharacteristic(
            UUID.fromString("0000ffe1-0000-1000-8000-00805f9b34fb"),
            BluetoothGattCharacteristic.PROPERTY_NOTIFY,
            0
        )

        // 1) Framed 0xAA 0x55 Ka/K/Laser/POP/MRCD alerts + malformed frames + heartbeats
        val bandCodes = listOf(0x03, 0x02, 0x04, 0x05, 0x06, 0x01)
        for (i in 0 until 60) {
            val band = bandCodes[i % bandCodes.size].toByte()
            val frame = when (i % 5) {
                0 -> byteArrayOf(
                    0xAA.toByte(), 0x55.toByte(),
                    0x01, band, ((i % 8) + 1).toByte(), 0x01, (i % 2).toByte(),
                    0x87.toByte(), 0x8E.toByte() // 34702 MHz = 34.702 GHz
                )
                1 -> byteArrayOf(0xAA.toByte(), 0x55.toByte(), 0x00, 0x00, 0x00, 0x00, 0x01) // Muted heartbeat
                2 -> byteArrayOf(0x01, 0x7F.toByte(), 0x05, 0x02, 0x00) // Unknown band byte -> logged mismatch
                3 -> byteArrayOf(0x01, 0x02) // Truncated short heartbeat
                else -> byteArrayOf() // Empty frame
            }
            manager.handleNotificationBytes(null, b612Char, frame)
        }

        // 2) Random payload on unmapped UUID without 0xAA55 header -> logged as unmapped mismatch without alert
        val beforeCount = receivedAlerts.size
        manager.handleNotificationBytes(null, unmappedChar, byteArrayOf(0x11, 0x22, 0x33, 0x44))
        assertEquals(beforeCount, receivedAlerts.size)
        val latestUnmapped = BlePacketLogger.entries.value.first()
        assertFalse(latestUnmapped.isParserMatch)
        assertTrue(latestUnmapped.parseSummary.contains("Unmapped UUID"))

        // 3) Valid 0xAA55 alert on secondary characteristic triggers auto-promotion
        val kaFrame = byteArrayOf(
            0xAA.toByte(), 0x55.toByte(),
            0x01, 0x03, 0x07, 0x01, 0x00,
            0x87.toByte(), 0x8E.toByte()
        )
        manager.handleNotificationBytes(null, secondaryPromoteChar, kaFrame)
        val lastAlert = receivedAlerts.lastOrNull()
        assertNotNull(lastAlert)
        assertEquals(RadarBand.KA, lastAlert?.band)
        assertEquals(7, lastAlert?.signalBars)
        assertEquals(RadarDirection.FRONT, lastAlert?.direction)
        assertEquals(34.702, lastAlert?.frequencyGhz ?: 0.0, 0.001)

        // 4) Unconnected write attempts must fail safely without exceptions
        assertFalse(manager.isCommandChannelReady())
        assertFalse(manager.sendMuteCommand())
        assertFalse(manager.sendUserMarkCommand())

        // 5) Overflow BlePacketLogger beyond 250 cap & verify pause + export + clear
        for (k in 0 until 260) {
            BlePacketLogger.logPacket(
                direction = BlePacketDirection.RX_NOTIFY,
                characteristicUuid = b612Char.uuid,
                bytes = byteArrayOf(0xAA.toByte(), 0x55.toByte(), 0x01, 0x03, (k and 0x07).toByte(), 0x01, 0x00),
                parseSummary = "Burst #$k",
                isParserMatch = true
            )
        }
        assertEquals(250, BlePacketLogger.entries.value.size)
        val capturedBeforePause = BlePacketLogger.totalPacketsCaptured.value
        BlePacketLogger.setPaused(true)
        BlePacketLogger.logPacket(
            direction = BlePacketDirection.TX_WRITE,
            characteristicLabel = "B611",
            bytes = UnidenPacketParser.buildMuteCommand(),
            parseSummary = "Paused check"
        )
        assertEquals(capturedBeforePause + 1L, BlePacketLogger.totalPacketsCaptured.value)
        assertFalse(BlePacketLogger.entries.value.first().parseSummary == "Paused check")

        val report = BlePacketLogger.exportTextReport()
        assertTrue(report.contains("Burst #259"))
        BlePacketLogger.clear()
        assertTrue(BlePacketLogger.entries.value.isEmpty())
        assertEquals(0L, BlePacketLogger.totalPacketsCaptured.value)
        scope.cancel()
    }

    @Test
    fun `SpeedLimitProvider queries TomTom Reverse Geocoding, caches, holds single empty gap, and applies failure cooldown`() = runBlocking {
        var mode = "OK_MPH"
        val requestedUrls = mutableListOf<String>()

        val mockClient = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val url = chain.request().url.toString()
                requestedUrls.add(url)
                val (code, body) = when (mode) {
                    "OK_MPH" -> 200 to """
                        {
                          "addresses": [
                            {
                              "address": {
                                "routeNumbers": ["I-35"],
                                "streetName": "Interstate 35",
                                "speedLimit": "65MPH"
                              }
                            }
                          ]
                        }
                    """.trimIndent()
                    "EMPTY" -> 200 to """{"addresses": []}"""
                    else -> 503 to "Service Unavailable"
                }
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(code)
                    .message(if (code == 200) "OK" else "ERR")
                    .body(body.toResponseBody("application/json".toMediaType()))
                    .build()
            })
            .build()

        val provider = SpeedLimitProvider(client = mockClient)
        val loc1 = Location("gps").apply { latitude = 30.2672; longitude = -97.7431 }

        // 1) Fetches TomTom Reverse Geocoding speed limit & road name
        val first = provider.maybeFetchRoadLimit(loc1, nowMs = 100_000L, apiKeyOverride = "demo_key").getOrThrow()
        assertEquals(65, first.limitMph)
        assertEquals("I-35 • Interstate 35", first.roadName)
        assertEquals("TOMTOM_SPEED_LIMIT", first.source)
        assertTrue(requestedUrls.first().contains("api.tomtom.com/search/2/reverseGeocode/"))
        assertTrue(requestedUrls.first().contains("returnSpeedLimit=true"))

        // 2) Within cooldown & distance -> returns CACHE without HTTP call
        val countBeforeCache = requestedUrls.size
        val cached = provider.maybeFetchRoadLimit(loc1, nowMs = 105_000L, apiKeyOverride = "demo_key").getOrThrow()
        assertEquals(65, cached.limitMph)
        assertEquals("CACHE", cached.source)
        assertEquals(countBeforeCache, requestedUrls.size)

        // 3) 1st empty response holds prior 65 mph limit ("HELD"); 2nd consecutive empty clears it
        mode = "EMPTY"
        val loc2 = Location("gps").apply { latitude = 30.2700; longitude = -97.7431 }
        val held = provider.maybeFetchRoadLimit(loc2, nowMs = 120_000L, apiKeyOverride = "demo_key").getOrThrow()
        assertEquals(65, held.limitMph)
        assertEquals("HELD", held.source)

        val loc3 = Location("gps").apply { latitude = 30.2730; longitude = -97.7431 }
        val cleared = provider.maybeFetchRoadLimit(loc3, nowMs = 140_000L, apiKeyOverride = "demo_key").getOrThrow()
        assertNull(cleared.limitMph)

        // 4) Server error triggers deterministic 12s cooldown using injected nowMs
        mode = "HTTP_503"
        val loc4 = Location("gps").apply { latitude = 30.2760; longitude = -97.7431 }
        val failed = provider.maybeFetchRoadLimit(loc4, nowMs = 160_000L, apiKeyOverride = "demo_key")
        assertTrue(failed.isFailure)
        assertFalse(provider.shouldQuery(loc4, nowMs = 165_000L))
        assertTrue(provider.shouldQuery(loc4, nowMs = 173_000L))
    }

    @Test
    fun `SabreBroadcastReceiver rejects oversized, malformed, and spoofed UIDs while parsing multi-schema payloads`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val validAction = "${context.packageName}${SabreBroadcastReceiver.SUFFIX_FETCH_RESPONSE}"

        // 1) Spoofed UID mismatch rejected
        val selfIntent = Intent(validAction).putExtra("data", "[]")
        val uidMismatch = SabreBroadcastReceiver.processValidatedIntent(
            context = context,
            intent = selfIntent,
            sentFromPackage = context.packageName,
            sentFromUid = Process.myUid() + 999
        )
        assertFalse(uidMismatch.accepted)
        assertTrue(uidMismatch.rejectionReason.orEmpty().contains("UID mismatch"))

        // 2) Untrusted third-party sender rejected
        val untrusted = SabreBroadcastReceiver.processValidatedIntent(
            context = context,
            intent = selfIntent,
            sentFromPackage = "com.evil.spoof",
            sentFromUid = 10123
        )
        assertFalse(untrusted.accepted)
        assertTrue(untrusted.rejectionReason.orEmpty().contains("Untrusted sender"))

        // 3) Oversized (>1MB) payload rejected cleanly
        val hugePayload = "{" + "a".repeat(SabreBroadcastReceiver.MAX_PAYLOAD_CHARS + 10)
        val hugeOutcome = SabreBroadcastReceiver.processValidatedIntent(
            context = context,
            intent = Intent(validAction).putExtra("data", hugePayload),
            sentFromPackage = context.packageName,
            sentFromUid = Process.myUid()
        )
        assertFalse(hugeOutcome.accepted)
        assertTrue(hugeOutcome.rejectionReason.orEmpty().contains("Empty or oversized"))

        // 4) Malformed JSON rejected cleanly
        val malformedOutcome = SabreBroadcastReceiver.processValidatedIntent(
            context = context,
            intent = Intent(validAction).putExtra("alerts_json", "{not_valid_json"),
            sentFromPackage = context.packageName,
            sentFromUid = Process.myUid()
        )
        assertFalse(malformedOutcome.accepted)

        // 5) Valid multi-schema array + invalid coordinate filtering
        val client = SabreClient(context)
        val topLevelArray = """
            [
              {"id": "a1", "type": "POLICE", "lat": 30.267, "lng": -97.743, "street": "I-35"},
              {"id": "bad_lat", "type": "POLICE", "lat": 99.0, "lng": -97.743},
              {"id": "a2", "type": "SPEED_CAMERA", "latitude": 30.270, "longitude": -97.740, "thumbsUp": 4}
            ]
        """.trimIndent()
        val topOutcome = SabreBroadcastReceiver.processValidatedIntent(
            context = context,
            intent = Intent(SabreBroadcastReceiver.ACTION_WZSABRE_RESPONSE).putExtra("waze_alerts", topLevelArray),
            sentFromPackage = context.packageName,
            sentFromUid = Process.myUid()
        )
        assertTrue(topOutcome.accepted)
        assertEquals(2, topOutcome.alertsParsed)

        val directParsed = client.parseSabreJson(
            """{"radar_alerts":[{"id":"r1","type":"SPEED_TRAP","lat":30.28,"lng":-97.75}]}""",
            source = "StressTest"
        )
        assertEquals(1, directParsed.size)
        assertEquals(SabreAlertType.SPEED_TRAP, directParsed.first().type)
    }

    @Test
    fun `MapThemeResolver all 4 TomTom themes and RadarHeatmapTileProvider 500-alert stress generate valid tiles across zooms`() {
        assertEquals(4, MapViewTheme.entries.size)
        for (theme in MapViewTheme.entries) {
            val lightDecision = MapThemeResolver.resolve(MapStyleMode.LIGHT, carHeadlightsDarkMode = false, viewTheme = theme, hourOfDay = 12)
            val nightDecision = MapThemeResolver.resolve(MapStyleMode.DARK, carHeadlightsDarkMode = true, viewTheme = theme, hourOfDay = 23)
            assertNotNull(lightDecision)
            val darkStack = MapThemeResolver.resolveTileStack(
                isDark = nightDecision.isDark,
                viewTheme = theme,
                tomTomApiKeyOverride = "demo_tomtom_key"
            )
            assertNotNull(darkStack.baseTileSource)
            assertFalse(darkStack.requiresTomTomKey)
            assertFalse(darkStack.invertBaseColors)
            if (theme == MapViewTheme.SATELLITE) {
                assertNull(darkStack.overlayTileSource)
                assertTrue(darkStack.useUprightVectorLabels)
            }
        }
        val missingKeyStack = MapThemeResolver.resolveTileStack(
            isDark = true,
            viewTheme = MapViewTheme.STEALTH_DARK,
            tomTomApiKeyOverride = ""
        )
        assertTrue(missingKeyStack.requiresTomTomKey)
        assertEquals("TomTomKeyRequiredGrid", missingKeyStack.baseTileSource.name())
        assertNotEquals(
            MapThemeResolver.loadingBackgroundArgb(isDark = true),
            MapThemeResolver.loadingBackgroundArgb(isDark = false)
        )

        // 500 historical SABRE alerts across Austin corridor + antimeridian + invalid coords
        val history = buildList {
            repeat(498) { idx ->
                add(
                    SabreHistoricalAlert(
                        id = "h_$idx",
                        lat = 30.25 + (idx % 20) * 0.002,
                        lng = -97.76 + (idx / 20) * 0.002,
                        type = if (idx % 3 == 0) SabreAlertType.SPEED_TRAP else SabreAlertType.POLICE,
                        roadName = "I-35",
                        hitCount = (idx % 5) + 1
                    )
                )
            }
            add(SabreHistoricalAlert(id = "bad_nan", lat = Double.NaN, lng = -97.75, type = SabreAlertType.POLICE))
            add(SabreHistoricalAlert(id = "anti_1", lat = 0.0, lng = 179.9995, type = SabreAlertType.POLICE, hitCount = 3))
        }

        val zones = HeatmapClusterEngine.buildSabreZones(history)
        assertTrue(zones.isNotEmpty())
        assertTrue(zones.zipWithNext().all { (a, b) -> a.trapScore >= b.trapScore })

        val tileProvider = RadarHeatmapTileProvider(colorScheme = HeatmapColorScheme.SABRE_TRAP)
        assertTrue(tileProvider.updateSabreAlerts(history))
        assertFalse(tileProvider.updateSabreAlerts(history))

        // Render tiles across zooms 4, 10, 14, 18 around an exact grid point (30.266, -97.744)
        for (z in listOf(4, 10, 14, 18)) {
            val (wx, wy) = RadarHeatmapTileProvider.latLngToWorldFraction(30.266, -97.744)
            val n = 1 shl z
            val tx = (wx * n).toInt().coerceIn(0, n - 1)
            val ty = (wy * n).toInt().coerceIn(0, n - 1)
            val bmp = tileProvider.getTileBitmap(tx, ty, z)
            assertNotNull("Expected bitmap tile at zoom=$z ($tx,$ty)", bmp)
            assertEquals(256, bmp!!.width)
            assertEquals(256, bmp.height)
            bmp.recycle()

            val pngTile = tileProvider.getTile(tx, ty, z)
            assertNotNull("Expected PNG tile at zoom=$z", pngTile)
            assertTrue(pngTile!!.data.size > 100)
        }
        assertNull(tileProvider.getTileBitmap(0, 0, zoom = 2))
        assertNull(tileProvider.getTileBitmap(0, -1, zoom = 10))
    }

    @Test
    fun `RadarForegroundService enrichLocationSpeed handles sub-500ms callbacks and AlertAudioManager enforces instant mute`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val service = RadarForegroundService()

        val l0 = Location("gps").apply { latitude = 30.2670; longitude = -97.7430; time = 1_000L }
        val r0 = service.enrichLocationSpeed(l0)
        assertFalse(r0.hasSpeed())

        // Sub-500ms updates must NOT overwrite baseline l0
        val lSub1 = Location("network").apply { latitude = 30.2671; longitude = -97.7430; time = 1_200L }
        val lSub2 = Location("gps").apply { latitude = 30.2672; longitude = -97.7430; time = 1_400L }
        assertFalse(service.enrichLocationSpeed(lSub1).hasSpeed())
        assertFalse(service.enrichLocationSpeed(lSub2).hasSpeed())

        // After >= 0.5s since l0 (dt = 1.0s), movement derives real m/s speed (~22 m/s)
        val l1s = Location("gps").apply { latitude = 30.2672; longitude = -97.7430; time = 2_000L }
        val derived = service.enrichLocationSpeed(l1s)
        assertTrue(derived.hasSpeed())
        assertTrue(derived.speed > 15f && derived.speed < 35f)

        // AlertAudioManager deduplication + 30s max Instant Mute suppression + shutdown
        val audio = AlertAudioManager(context)
        val kaAlert = UnidenAlert(
            id = "ka_stress",
            band = RadarBand.KA,
            frequencyGhz = 34.702,
            signalBars = 6,
            direction = RadarDirection.FRONT,
            isMuted = false
        )
        assertTrue(audio.shouldAnnounceRadar(kaAlert, nowMs = 50_000L))
        assertFalse(audio.shouldAnnounceRadar(kaAlert, nowMs = 55_000L))
        assertTrue(audio.shouldAnnounceRadar(kaAlert, nowMs = 65_000L))

        // Even if 60s is requested, the 30s maximum mute duration cap is enforced
        RadarAppState.activateInstantMute(60_000L, nowMs = 70_000L)
        assertEquals(30, RadarAppState.remainingInstantMuteSeconds(70_000L))
        assertFalse(audio.shouldAnnounceRadar(kaAlert, nowMs = 71_000L))
        assertFalse(RadarAppState.isInstantMuteActive(100_000L))
        audio.silenceRadarSpeech()
        RadarAppState.cancelInstantMute()
        audio.shutdown()
    }
}
