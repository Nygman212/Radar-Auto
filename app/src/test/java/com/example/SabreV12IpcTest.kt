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
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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
    fun `handshake payload includes SABRE v1_2 package_name protocol_version and response_action`() {
        val responseAction = "${ctx.packageName}.SABRE_HANDSHAKE_RESPONSE"
        val json = JSONObject(client.buildHandshakeDataJson(responseAction = responseAction, requestId = "req-123"))

        assertEquals(ctx.packageName, json.getString("package_name"))
        assertEquals(SabreClient.SABRE_PROTOCOL_VERSION, json.getInt("protocol_version"))
        assertEquals("1.2", json.getString("protocol_version_str"))
        assertEquals(responseAction, json.getString("response_action"))
        assertEquals("req-123", json.getString("request_id"))
        assertEquals(ctx.packageName, json.getString("response_package"))
    }

    @Test
    fun `parseDiscoveryResponse extracts WZSabre 2_3 advertised actions and supported_sources`() {
        val discoveryJson = """
            {
              "id": "wzsabre-2.3",
              "name": "WZSabre",
              "version": "2.3",
              "request_action": "app.sabre.wzsabre.FETCH",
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
        assertEquals("app.sabre.wzsabre.FETCH", profile.requestAction)
        assertEquals("app.sabre.wzsabre.REPORT", profile.reportAction)
        assertEquals("app.sabre.wzsabre.CONFIRM", profile.confirmAction)
        assertEquals("app.sabre.wzsabre.DENY", profile.denyAction)
        assertEquals(2, profile.supportedSources.size)
        assertEquals("waze_live", profile.supportedSources[0].id)
        assertEquals("Waze Live", profile.supportedSources[0].name)
        assertEquals("community_cam", profile.supportedSources[1].id)
        assertEquals("Waze Live (waze_live), community_cam", profile.formattedSourcesSummary())
    }

    @Test
    fun `resolveFetchActions prefers advertised request_action and falls back when absent`() {
        val profileWithAction = SabreClient.SabreDiscoveryProfile(
            pluginPackage = "app.sabre.wzsabre",
            requestAction = "app.sabre.wzsabre.CUSTOM_FETCH"
        )
        assertEquals(
            listOf("app.sabre.wzsabre.CUSTOM_FETCH"),
            client.resolveFetchActions("app.sabre.wzsabre", profileWithAction)
        )

        val fallbackActions = client.resolveFetchActions("app.sabre.wzsabre", null)
        assertTrue(fallbackActions.contains(SabreClient.ACTION_FETCH_REQUEST))
        assertTrue(fallbackActions.contains(SabreClient.ACTION_REQUEST_ALERTS))
        assertTrue(fallbackActions.contains("app.sabre.wzsabre.FETCH"))
    }

    @Test
    fun `buildFetchRequestDataJson embeds package_name source_id sources heading and radius`() {
        val profile = SabreClient.SabreDiscoveryProfile(
            pluginPackage = "app.sabre.wzsabre",
            requestAction = "app.sabre.wzsabre.FETCH",
            supportedSources = listOf(SabreClient.SabreSourceInfo(id = "waze_us", name = "Waze US"))
        )
        val loc = Location("gps").apply {
            latitude = 37.3382
            longitude = -121.8863
            bearing = 142f
        }
        val payload = JSONObject(
            client.buildFetchRequestDataJson(
                location = loc,
                lookaheadMiles = 4.0,
                responseAction = "${ctx.packageName}.SABRE_FETCH_RESPONSE",
                requestId = "fetch-99",
                discoveryProfile = profile
            )
        )

        assertEquals(ctx.packageName, payload.getString("package_name"))
        assertEquals("waze_us", payload.getString("source_id"))
        assertEquals("waze_us", payload.getString("source"))
        assertEquals(1, payload.getJSONArray("sources").length())
        assertEquals("waze_us", payload.getJSONArray("sources").getString(0))
        assertEquals(142, payload.getInt("heading"))
        assertTrue(payload.getInt("radius") >= 7_000)
        assertEquals(37.3382, payload.getDouble("lat"), 0.0001)
        assertEquals(-121.8863, payload.getDouble("lon"), 0.0001)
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
    fun `parseSabreJson supports SABRE v1_2 fields and subtypes`() {
        val json = """
            {
              "alerts": [
                {
                  "alert_id": "v12-1",
                  "type": "POLICE_VISIBLE",
                  "lat": 34.05,
                  "lon": -118.25,
                  "report_ts": 1700000123,
                  "n_confirmations": 11,
                  "road_name": "I-10 W"
                },
                {
                  "alert_id": "v12-2",
                  "type": "ACCIDENT_MINOR",
                  "lat": 34.06,
                  "lon": -118.26,
                  "n_confirmations": 4
                },
                {
                  "alert_id": "v12-3",
                  "type": "ROAD_CLOSED",
                  "lat": 34.07,
                  "lon": -118.27
                }
              ]
            }
        """.trimIndent()

        val alerts = SabreClient.parseSabreJson(json, source = "WZSabre")
        assertEquals(3, alerts.size)
        assertEquals(SabreAlertType.POLICE, alerts[0].type)
        assertEquals(1700000123L, alerts[0].timestampSec)
        assertEquals(11, alerts[0].confidenceThumbs)
        assertEquals("I-10 W", alerts[0].roadName)
        assertEquals(SabreAlertType.ACCIDENT, alerts[1].type)
        assertEquals(4, alerts[1].confidenceThumbs)
        assertEquals(SabreAlertType.CONSTRUCTION, alerts[2].type)
    }

    @Test
    fun `receiver accepts wzsabre handshake discovery response caches profile and clears fallback`() {
        installFakeWzSabreWithReceiver(uid = Process.myUid())
        RadarAppState.updateSabreIpcDiagnostics { it.copy(fallbackActive = true, handshakeConfirmed = false) }

        val discoveryJson = """
            {
              "protocol_version": 1,
              "name": "WZSabre",
              "version": "2.3",
              "request_action": "app.sabre.wzsabre.FETCH",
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
        assertEquals("app.sabre.wzsabre.FETCH", cached!!.requestAction)

        val diag = RadarAppState.sabreIpcDiagnostics.value
        assertTrue(diag.handshakeConfirmed)
        assertFalse(diag.fallbackActive)
        assertEquals("WZSabre", diag.pluginName)
        assertEquals("2.3", diag.pluginVersion)
        assertEquals("app.sabre.wzsabre.FETCH", diag.advertisedRequestAction)
        assertTrue(diag.traceLog.any { it.direction == RadarAppState.SabreIpcDirection.RX })
    }

    @Test
    fun `receiver logs WARN trace on untrusted sender rejection`() {
        installFakeWzSabreWithReceiver(uid = 10455)

        val intent = Intent(SabreBroadcastReceiver.ACTION_WZSABRE_FETCH_RESPONSE).apply {
            putExtra("data", """{"alerts":[]}""")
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
            advertisedRequestAction = "app.sabre.wzsabre.FETCH",
            supportedSourcesSummary = "Waze (waze)"
        ).formatDiagnosticsReport(ctx.packageName)

        assertTrue(report.contains("Host Package: ${ctx.packageName}"))
        assertTrue(report.contains("Plugin Package: app.sabre.wzsabre"))
        assertTrue(report.contains("Plugin Info: WZSabre 2.3"))
        assertTrue(report.contains("Advertised request_action: app.sabre.wzsabre.FETCH"))
        assertTrue(report.contains("Probe packet #45"))

        RadarAppState.clearSabreIpcTrace()
        assertTrue(RadarAppState.sabreIpcDiagnostics.value.traceLog.isEmpty())
    }
}
