package com.example

import android.app.Application
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.location.Location
import android.os.Process
import androidx.test.core.app.ApplicationProvider
import com.example.sabre.SabreBroadcastReceiver
import com.example.sabre.SabreClient
import com.example.state.FilterMode
import com.example.state.RadarAppState
import com.example.state.SabreAlertType
import com.example.state.SabreStatus
import kotlinx.coroutines.runBlocking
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SabreV12IpcTest {

    private lateinit var ctx: Application
    private lateinit var client: SabreClient

    @Before
    fun setup() {
        ctx = ApplicationProvider.getApplicationContext()
        client = SabreClient(ctx)
        SabreClient.clearDiscoveryCacheForTest()
        RadarAppState.clearSabreIpcTrace()
        RadarAppState.updateSabreAlerts(emptyList(), emptyList(), FilterMode.NO_FIX)
        RadarAppState.updateSabreIpcDiagnostics { RadarAppState.SabreIpcDiagnostics() }
    }

    @After
    fun tearDown() {
        SabreClient.clearDiscoveryCacheForTest()
        RadarAppState.clearSabreIpcTrace()
    }

    private fun installFakeWzSabreWithReceiver(uid: Int = 10455) {
        val shadowPm = shadowOf(ctx.packageManager)
        val appInfo = ApplicationInfo().apply {
            packageName = "app.sabre.wzsabre"
            this.uid = uid
        }
        val mainReceiver = ActivityInfo().apply {
            packageName = "app.sabre.wzsabre"
            name = "app.sabre.wzsabre.MainBroadcastReceiver"
            enabled = true
            exported = true
        }
        val hiddenReceiver = ActivityInfo().apply {
            packageName = "app.sabre.wzsabre"
            name = "app.sabre.wzsabre.InternalReceiver"
            enabled = true
            exported = false
        }
        val pkgInfo = PackageInfo().apply {
            packageName = "app.sabre.wzsabre"
            applicationInfo = appInfo
            receivers = arrayOf(hiddenReceiver, mainReceiver)
        }
        shadowPm.installPackage(pkgInfo)
    }

    @Test
    fun `handshake broadcast uses plugin-prefixed HANDSHAKE action, explicit MainBroadcastReceiver, and clean 3-field data JSON`() {
        installFakeWzSabreWithReceiver()
        val responseAction = "${ctx.packageName}.SABRE_HANDSHAKE_RESPONSE"
        val dataJson = client.buildHandshakeDataJson(responseAction = responseAction)
        val receiverComp = client.resolvePluginReceiverComponent(
            "app.sabre.wzsabre",
            SabreClient.handshakeActionFor("app.sabre.wzsabre")
        )
        val intent = client.buildHandshakeIntent("app.sabre.wzsabre", receiverComp, dataJson)

        assertEquals("app.sabre.wzsabre.HANDSHAKE", intent.action)
        assertEquals("app.sabre.wzsabre", intent.component?.packageName)
        assertEquals("app.sabre.wzsabre.MainBroadcastReceiver", intent.component?.className)
        assertEquals(setOf("data"), intent.extras?.keySet())

        val json = JSONObject(intent.getStringExtra("data")!!)
        val expectedKeys = setOf("protocol_version", "package_name", "response_action")
        val actualKeys = buildSet { json.keys().forEachRemaining { add(it) } }
        assertEquals("Handshake JSON must contain strictly the 3 SABRE v1.2 fields", expectedKeys, actualKeys)
        assertEquals(1, json.getInt("protocol_version"))
        assertEquals(ctx.packageName, json.getString("package_name"))
        assertEquals(responseAction, json.getString("response_action"))
    }

    @Test
    fun `parseDiscoveryResponse extracts WZSabre 2_3 advertised actions and supported_sources`() {
        val discoveryJson = """
            {
              "id": "wzsabre-2.3",
              "name": "WZSabre",
              "version": "2.3",
              "request_action": "app.sabre.wzsabre.REQUEST",
              "report_action": "app.sabre.wzsabre.REPORT",
              "confirm_action": "app.sabre.wzsabre.CONFIRM",
              "deny_action": "app.sabre.wzsabre.DENY",
              "supported_sources": [
                { "id": "waze_live", "name": "Waze Live" },
                "community_cam"
              ]
            }
        """.trimIndent()

        val profile = SabreClient.parseDiscoveryResponse("app.sabre.wzsabre", discoveryJson)
        assertNotNull(profile)
        assertEquals("WZSabre", profile!!.pluginName)
        assertEquals("2.3", profile.pluginVersion)
        assertEquals("app.sabre.wzsabre.REQUEST", profile.requestAction)
        assertEquals("app.sabre.wzsabre.REPORT", profile.reportAction)
        assertEquals("app.sabre.wzsabre.CONFIRM", profile.confirmAction)
        assertEquals("app.sabre.wzsabre.DENY", profile.denyAction)
        assertEquals(2, profile.supportedSources.size)
        assertEquals("Waze Live (waze_live), community_cam", profile.formattedSourcesSummary())
    }

    @Test
    fun `resolveFetchAction returns single advertised request_action or defaults to plugin REQUEST`() {
        val profileWithAction = SabreClient.SabreDiscoveryProfile(
            pluginPackage = "app.sabre.wzsabre",
            requestAction = "app.sabre.wzsabre.CUSTOM_REQUEST"
        )
        assertEquals(
            "app.sabre.wzsabre.CUSTOM_REQUEST",
            client.resolveFetchAction("app.sabre.wzsabre", profileWithAction)
        )
        assertEquals(
            "app.sabre.wzsabre.REQUEST",
            client.resolveFetchAction("app.sabre.wzsabre", null)
        )
    }

    @Test
    fun `outgoing FETCH intent uses explicit MainBroadcastReceiver, WzSabre v2_3 plus SABRE v1_2 data JSON, and dynamic meter radius`() {
        installFakeWzSabreWithReceiver()
        val loc = Location("gps").apply {
            latitude = 40.7128
            longitude = -74.0060
            bearing = 85f
        }
        val responseAction = "${ctx.packageName}.SABRE_FETCH_RESPONSE"
        val dataJson = client.buildFetchRequestDataJson(
            location = loc,
            lookaheadMiles = 5.0,
            responseAction = responseAction,
            requestId = "req-strict-12"
        )
        val fetchAction = client.resolveFetchAction("app.sabre.wzsabre", null)
        val receiverComp = client.resolvePluginReceiverComponent("app.sabre.wzsabre", fetchAction)
        val fetchIntent = client.buildFetchIntent(fetchAction, receiverComp, dataJson)

        assertEquals("app.sabre.wzsabre.REQUEST", fetchIntent.action)
        assertEquals("app.sabre.wzsabre", fetchIntent.component?.packageName)
        assertEquals("app.sabre.wzsabre.MainBroadcastReceiver", fetchIntent.component?.className)
        assertEquals(setOf("data"), fetchIntent.extras?.keySet())

        val json = JSONObject(fetchIntent.getStringExtra("data")!!)
        val expectedKeys = setOf(
            "request_id",
            "lat",
            "lon",
            "radius_m",
            "latitude",
            "longitude",
            "radius",
            "response_action",
            "package_name"
        )
        val actualKeys = buildSet { json.keys().forEachRemaining { add(it) } }
        assertEquals("FETCH JSON must contain WzSabre v2.3 (lat, lon, radius_m) + SABRE v1.2 fields", expectedKeys, actualKeys)
        assertEquals("req-strict-12", json.getString("request_id"))
        assertEquals(40.7128, json.getDouble("lat"), 0.0001)
        assertEquals(-74.0060, json.getDouble("lon"), 0.0001)
        assertEquals(16093.44, json.getDouble("radius_m"), 0.01)
        assertEquals(40.7128, json.getDouble("latitude"), 0.0001)
        assertEquals(-74.0060, json.getDouble("longitude"), 0.0001)
        assertEquals(16093.44, json.getDouble("radius"), 0.01)
        assertEquals(responseAction, json.getString("response_action"))
        assertEquals(ctx.packageName, json.getString("package_name"))

        // Larger lookahead scales both radius_m and radius dynamically above 16093.44m
        val wideJson = JSONObject(
            client.buildFetchRequestDataJson(
                location = loc,
                lookaheadMiles = 15.0,
                responseAction = responseAction,
                requestId = "req-wide"
            )
        )
        assertTrue("15-mile lookahead should scale radius_m above 25000m", wideJson.getDouble("radius_m") > 25_000.0)
        assertEquals(wideJson.getDouble("radius"), wideJson.getDouble("radius_m"), 0.001)
    }

    @Test
    fun `discoverExportedReceivers filters only exported enabled receivers from plugin manifest`() {
        installFakeWzSabreWithReceiver()
        val exported = client.discoverExportedReceivers("app.sabre.wzsabre")
        assertTrue(exported.any { it.className == "app.sabre.wzsabre.MainBroadcastReceiver" })
        assertFalse(exported.any { it.className == "app.sabre.wzsabre.InternalReceiver" })
        assertTrue(
            RadarAppState.sabreIpcDiagnostics.value.discoveredReceivers.any {
                it.contains("MainBroadcastReceiver")
            }
        )
    }

    @Test
    fun `parseFetchResponseEnvelope parses SABRE v1_2 response, error_message, and multi-batch reassembly including partial on timeout`() {
        // 1. Multi-batch complete reassembly (n_batches = 2)
        val batch0 = """
            {
              "request_id": "req-batch-1",
              "n_batches": 2,
              "batch_id": 0,
              "error_message": null,
              "response": [
                {"alert_id": "a1", "type": "POLICE", "latitude": 40.75, "longitude": -73.98, "street": "I-495"}
              ]
            }
        """.trimIndent()
        val batch1 = """
            {
              "request_id": "req-batch-1",
              "n_batches": 2,
              "batch_id": 1,
              "error_message": null,
              "response": [
                {"alert_id": "a2", "type": "HAZARD", "latitude": 40.76, "longitude": -73.97, "street": "LIE"}
              ]
            }
        """.trimIndent()

        val accumulator = SabreClient.FetchBatchAccumulator("req-batch-1", "SABRE Plugin (app.sabre.wzsabre)")
        val o0 = accumulator.acceptPayload(batch0)
        assertTrue(o0.accepted)
        assertFalse(o0.isComplete)
        assertEquals(1, o0.receivedCount)
        assertEquals(2, o0.expectedBatches)

        // Duplicate delivery of batch 0 must be deduplicated cleanly
        val dup = accumulator.acceptPayload(batch0)
        assertTrue(dup.accepted)
        assertTrue(dup.isDuplicateBatch)
        assertFalse(dup.isComplete)

        val o1 = accumulator.acceptPayload(batch1)
        assertTrue(o1.accepted)
        assertFalse(o1.isDuplicateBatch)
        assertTrue(o1.isComplete)
        assertTrue(accumulator.completion.isCompleted)

        val snapshot = accumulator.currentSnapshot()
        assertEquals(2, snapshot.alerts.size)
        assertNull(snapshot.errorMessage)
        assertEquals(listOf("a1", "a2"), snapshot.alerts.map { it.id })

        // 2. Partial batch snapshot when timeout fires before batch 1 arrives
        val partialAcc = SabreClient.FetchBatchAccumulator("req-partial", "SABRE Plugin (app.sabre.wzsabre)")
        partialAcc.acceptPayload(
            """{"request_id":"req-partial","n_batches":3,"batch_id":0,"error_message":null,"response":[{"id":"p1","type":"SPEED_TRAP","lat":40.71,"lon":-74.00}]}"""
        )
        assertFalse(partialAcc.completion.isCompleted)
        val partialSnap = partialAcc.currentSnapshot()
        assertEquals(1, partialSnap.receivedBatches)
        assertEquals(3, partialSnap.expectedBatches)
        assertEquals(1, partialSnap.alerts.size)
        assertFalse(partialSnap.isComplete)

        // 3. Error envelope parses error_message cleanly
        val errEnv = SabreClient.parseFetchResponseEnvelope(
            """{"request_id":"req-err","n_batches":1,"batch_id":0,"error_message":"Waze rate limit exceeded","response":null}"""
        )
        assertEquals("Waze rate limit exceeded", errEnv.errorMessage)
        assertTrue(errEnv.alerts.isEmpty())
    }

    @Test
    fun `receiver accepts wzsabre handshake discovery response caches profile and logs raw RX data`() {
        installFakeWzSabreWithReceiver(uid = Process.myUid())

        val discoveryJson = """
            {
              "protocol_version": 1,
              "name": "WZSabre",
              "version": "2.3",
              "request_action": "app.sabre.wzsabre.REQUEST",
              "supported_sources": [{"id": "waze", "name": "Waze"}]
            }
        """.trimIndent()

        val intent = Intent(SabreBroadcastReceiver.ACTION_WZSABRE_HANDSHAKE_RESPONSE).apply {
            putExtra("data", discoveryJson)
        }
        val outcome = SabreBroadcastReceiver.processValidatedIntent(
            context = ctx,
            intent = intent,
            sentFromPackage = "app.sabre.wzsabre",
            sentFromUid = Process.myUid()
        )

        assertTrue(outcome.accepted)
        assertTrue(outcome.isHandshake)
        val cached = SabreClient.getCachedDiscoveryProfile("app.sabre.wzsabre")
        assertNotNull(cached)
        assertEquals("app.sabre.wzsabre.REQUEST", cached!!.requestAction)

        val diag = RadarAppState.sabreIpcDiagnostics.value
        assertTrue(diag.handshakeConfirmed)
        assertNull(diag.lastErrorMessage)
        assertEquals("WZSabre", diag.pluginName)
        assertEquals("2.3", diag.pluginVersion)
        assertEquals("app.sabre.wzsabre.REQUEST", diag.advertisedRequestAction)
        assertTrue(diag.traceLog.any { it.direction == RadarAppState.SabreIpcDirection.RX && it.summary.contains("data=") })
    }

    @Test
    fun `receiver explicitly logs error_message and sets SabreStatus ERROR on plugin error reply`() {
        installFakeWzSabreWithReceiver(uid = Process.myUid())

        val errorPayload = """{"request_id":"r1","error_message":"Invalid radius parameter","response":[]}"""
        val intent = Intent(SabreBroadcastReceiver.ACTION_WZSABRE_FETCH_RESPONSE).apply {
            putExtra("data", errorPayload)
        }
        val outcome = SabreBroadcastReceiver.processValidatedIntent(
            context = ctx,
            intent = intent,
            sentFromPackage = "app.sabre.wzsabre",
            sentFromUid = Process.myUid()
        )

        assertTrue(outcome.accepted)
        assertEquals(SabreStatus.ERROR, RadarAppState.sabreStatus.value)
        val diag = RadarAppState.sabreIpcDiagnostics.value
        assertEquals("Invalid radius parameter", diag.lastErrorMessage)
        assertTrue(
            "Live IPC Trace must explicitly log error_message and raw data",
            diag.traceLog.any {
                it.direction == RadarAppState.SabreIpcDirection.WARN &&
                    it.summary.contains("error_message=Invalid radius parameter") &&
                    it.summary.contains("data=")
            }
        )
    }

    @Test
    fun `receiver logs WARN trace on untrusted sender rejection`() {
        installFakeWzSabreWithReceiver(uid = 10455)

        val intent = Intent(SabreBroadcastReceiver.ACTION_WZSABRE_FETCH_RESPONSE).apply {
            putExtra("data", """{"response":[]}""")
        }
        val outcome = SabreBroadcastReceiver.processValidatedIntent(
            context = ctx,
            intent = intent,
            sentFromPackage = "com.untrusted.fake",
            sentFromUid = 10999
        )

        assertFalse(outcome.accepted)
        val traces = RadarAppState.sabreIpcDiagnostics.value.traceLog
        assertTrue(traces.any { it.direction == RadarAppState.SabreIpcDirection.WARN && it.summary.contains("Rejected") })
    }

    @Test
    fun `fetchAlerts blocks zero GPS and returns IDLE when no plugin installed with no HTTP Direct Feed fallback`() = runBlocking {
        // Without plugin installed -> returns IDLE cleanly (no Direct Feed HTTP fallback)
        val validLoc = Location("gps").apply {
            latitude = 40.7128
            longitude = -74.0060
        }
        val (noPluginStatus, noPluginAlerts) = client.fetchAlerts(
            location = validLoc,
            lookaheadMiles = 5.0,
            forcePluginProbe = true
        )
        assertEquals(SabreStatus.IDLE, noPluginStatus)
        assertTrue(noPluginAlerts.isEmpty())

        // With plugin installed and (0.0, 0.0) GPS -> blocked with WARN trace
        installFakeWzSabreWithReceiver()
        assertFalse(SabreClient.isValidGpsCoordinates(0.0, 0.0))
        assertFalse(SabreClient.isValidGpsCoordinates(Double.NaN, -74.0))
        assertTrue(SabreClient.isValidGpsCoordinates(40.7128, -74.0060))

        val zeroLoc = Location("gps").apply {
            latitude = 0.0
            longitude = 0.0
        }
        val (_, alerts) = client.fetchAlerts(
            location = zeroLoc,
            lookaheadMiles = 5.0,
            forcePluginProbe = true
        )
        assertTrue(alerts.isEmpty())
        val warnLogs = RadarAppState.sabreIpcDiagnostics.value.traceLog
        assertTrue(
            "Expected WARN trace when skipping FETCH for (0.0, 0.0)",
            warnLogs.any { it.direction == RadarAppState.SabreIpcDirection.WARN && it.summary.contains("invalid/zero GPS") }
        )
    }

    @Test
    fun `parseSabreJson handles null fields, unknown fields, response wrappers, GeoJSON, and retains all alert types`() {
        val trickyJson = """
            {
              "protocol_version": 1,
              "unknown_root_meta": {"foo": "bar"},
              "response": [
                {"alert_id":"null-test-1","type":"POLICE","subtype":null,"street":null,"road_name":"I-95 N","lat":"40.8123","lon":"-73.9211","n_confirmations":null,"extra_v23_flag":true},
                {"id":"custom-type-2","type":"CUSTOM_WZSABRE_EVENT","latitude":40.8200,"longitude":-73.9300,"description":null}
              ]
            }
        """.trimIndent()

        val parsed = SabreClient.parseSabreJson(trickyJson, source = "WZSabre")
        assertEquals(2, parsed.size)
        assertEquals("null-test-1", parsed[0].id)
        assertEquals(SabreAlertType.POLICE, parsed[0].type)
        assertEquals("I-95 N", parsed[0].roadName)
        assertEquals(40.8123, parsed[0].lat, 0.0001)
        assertEquals(-73.9211, parsed[0].lng, 0.0001)
        assertEquals(1, parsed[0].confidenceThumbs)
        assertEquals("custom-type-2", parsed[1].id)
        assertEquals(SabreAlertType.OTHER, parsed[1].type)
        assertFalse(parsed[1].description.equals("null", ignoreCase = true))
    }

    @Test
    fun `handshake discovery payload is distinguished from fetch response and raw preview truncates at 600 chars`() {
        val handshakeEcho = """{"protocol_version":1,"name":"WZSabre","version":"2.3","request_action":"app.sabre.wzsabre.REQUEST","supported_sources":["waze"]}"""
        val emptyResponseReply = """{"request_id":"fetch-42","n_batches":1,"batch_id":0,"error_message":null,"response":[]}"""

        assertTrue(SabreClient.isHandshakeDiscoveryPayload(handshakeEcho))
        assertFalse(SabreClient.isHandshakeDiscoveryPayload(emptyResponseReply))
        assertTrue(SabreClient.matchesExpectedRequestId(emptyResponseReply, "fetch-42"))
        assertFalse(SabreClient.matchesExpectedRequestId(emptyResponseReply, "fetch-99"))

        assertEquals(600, SabreClient.MAX_TRACE_PAYLOAD_CHARS)
        val hugeJson = """{"response":[""" + "x".repeat(900) + "]}"
        val preview = SabreClient.formatRawPayloadPreview(hugeJson)
        assertTrue(preview.startsWith(hugeJson.take(600)))
        assertTrue(preview.contains("truncated"))
        assertTrue(preview.length < 660)
    }

    @Test
    fun `IPC trace ring buffer caps at 40 entries newest first and formats copyable report`() {
        for (i in 1..45) {
            RadarAppState.appendSabreIpcTrace(
                RadarAppState.SabreIpcDirection.TX,
                "Probe packet #$i"
            )
        }
        val diag = RadarAppState.sabreIpcDiagnostics.value
        assertEquals(40, diag.traceLog.size)
        assertEquals("Probe packet #45", diag.traceLog.first().summary)
        assertEquals("Probe packet #6", diag.traceLog.last().summary)

        val report = diag.copy(
            pluginPackage = "app.sabre.wzsabre",
            pluginName = "WZSabre",
            pluginVersion = "2.3",
            resolvedReceiver = "app.sabre.wzsabre/.MainBroadcastReceiver",
            advertisedRequestAction = "app.sabre.wzsabre.REQUEST",
            supportedSourcesSummary = "Waze (waze)"
        ).formatDiagnosticsReport(ctx.packageName)

        assertTrue(report.contains("Host Package: ${ctx.packageName}"))
        assertTrue(report.contains("Plugin Package: app.sabre.wzsabre"))
        assertTrue(report.contains("Advertised request_action: app.sabre.wzsabre.REQUEST"))
        assertTrue(report.contains("Probe packet #45"))

        RadarAppState.clearSabreIpcTrace()
        assertTrue(RadarAppState.sabreIpcDiagnostics.value.traceLog.isEmpty())
    }
}
