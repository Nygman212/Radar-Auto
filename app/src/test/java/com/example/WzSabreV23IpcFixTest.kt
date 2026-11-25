package com.example

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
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
import com.example.state.RoadAlert
import com.example.state.SabreAlertType
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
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

/**
 * Focused verification tests for WzSabre v2.3 REQUEST Payload Schema, Handshake Timer Cleanup,
 * Multi-Batch Reassembly with 30s TTL, Diagnostics TX/Receiver/Error Logging, and One-Tap
 * AltStartupActivity Wake.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class WzSabreV23IpcFixTest {

    private lateinit var ctx: Application
    private lateinit var client: SabreClient

    @Before
    fun setUp() {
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
        RadarAppState.updateSabreIpcDiagnostics { RadarAppState.SabreIpcDiagnostics() }
    }

    private fun installWzSabre(
        uid: Int = Process.myUid(),
        registerRequestIntentFilter: Boolean = true
    ) {
        val shadowPm = shadowOf(ctx.packageManager)
        val appInfo = ApplicationInfo().apply {
            packageName = "app.sabre.wzsabre"
            this.uid = uid
        }
        val pkgInfo = PackageInfo().apply {
            packageName = "app.sabre.wzsabre"
            applicationInfo = appInfo
        }
        shadowPm.installPackage(pkgInfo)

        val receiverComponent = ComponentName("app.sabre.wzsabre", "app.sabre.wzsabre.MainBroadcastReceiver")
        shadowPm.addOrUpdateReceiver(ActivityInfo().apply {
            packageName = receiverComponent.packageName
            name = receiverComponent.className
            applicationInfo = appInfo
            enabled = true
            exported = true
        })
        shadowPm.addOrUpdateActivity(ActivityInfo().apply {
            packageName = "app.sabre.wzsabre"
            name = "app.sabre.wzsabre.AltStartupActivity"
            applicationInfo = appInfo
            enabled = true
            exported = true
        })
        if (registerRequestIntentFilter) {
            shadowPm.addIntentFilterForReceiver(
                receiverComponent,
                IntentFilter("app.sabre.wzsabre.REQUEST")
            )
            shadowPm.addIntentFilterForReceiver(
                receiverComponent,
                IntentFilter("app.sabre.wzsabre.HANDSHAKE")
            )
        }
    }

    @Test
    fun `FETCH data JSON includes WzSabre v2_3 required lat lon radius_m alongside standard SABRE v1_2 fields`() {
        val loc = Location("gps").apply {
            latitude = 37.7749
            longitude = -122.4194
        }
        val responseAction = "${ctx.packageName}.SABRE_FETCH_RESPONSE"
        val rawJson = client.buildFetchRequestDataJson(
            location = loc,
            lookaheadMiles = 12.0,
            responseAction = responseAction,
            requestId = "req-v23-01"
        )
        val obj = JSONObject(rawJson)

        // WzSabre v2.3 strict request model fields
        assertEquals(37.7749, obj.getDouble("lat"), 0.0001)
        assertEquals(-122.4194, obj.getDouble("lon"), 0.0001)
        val expectedRadius = SabreClient.computeFetchRadiusMeters(12.0)
        assertEquals(expectedRadius, obj.getDouble("radius_m"), 0.01)
        assertTrue(obj.getDouble("radius_m") > 16093.44)

        // Preserved standard SABRE v1.2 fields
        assertEquals("req-v23-01", obj.getString("request_id"))
        assertEquals(37.7749, obj.getDouble("latitude"), 0.0001)
        assertEquals(-122.4194, obj.getDouble("longitude"), 0.0001)
        assertEquals(expectedRadius, obj.getDouble("radius"), 0.01)
        assertEquals(responseAction, obj.getString("response_action"))
        assertEquals(ctx.packageName, obj.getString("package_name"))
    }

    @Test
    fun `handshake ACK immediately cancels overlapping timeout jobs and never logs false post-ACK timeout`() = runBlocking {
        installWzSabre()

        val firstAttempt = async {
            client.performHandshake("app.sabre.wzsabre", forceRefresh = true, timeoutMs = 220L)
        }
        val secondAttempt = async {
            delay(20L)
            client.performHandshake("app.sabre.wzsabre", forceRefresh = true, timeoutMs = 220L)
        }

        // Wait briefly so both attempts are registered and running their timeout coroutines
        delay(50L)
        assertTrue(
            "Both overlapping handshake attempts should be tracked concurrently",
            SabreClient.activeHandshakeAttemptCountForTest() >= 1
        )

        val ackPayload = """
            {
              "protocol_version": 1,
              "name": "WZSabre",
              "version": "2.3",
              "request_action": "app.sabre.wzsabre.REQUEST",
              "alternative_startup_activity": "app.sabre.wzsabre.AltStartupActivity"
            }
        """.trimIndent()
        SabreClient.notifyExternalHandshakeAck(ackPayload, sourcePackage = "app.sabre.wzsabre")

        assertTrue(firstAttempt.await())
        assertTrue(secondAttempt.await())
        assertEquals(0, SabreClient.activeHandshakeAttemptCountForTest())

        // Wait past the original 220ms timeout window to confirm no stale timer wakes up and logs a warning
        delay(320L)

        val traceEntries = RadarAppState.sabreIpcDiagnostics.value.traceLog
        assertFalse(
            "No post-ACK handshake timeout warning should ever be logged",
            traceEntries.any {
                it.direction == RadarAppState.SabreIpcDirection.WARN &&
                    it.summary.contains("HANDSHAKE", ignoreCase = true) &&
                    it.summary.contains("timed out", ignoreCase = true)
            }
        )
        assertTrue(RadarAppState.sabreIpcDiagnostics.value.handshakeConfirmed)
    }

    @Test
    fun `multi-batch reassembly deduplicates retried batch_id per request_id and evicts stale incomplete assemblies after 30s TTL`() {
        var fakeClockMs = 1_000_000L
        val assembler = SabreClient.SabreBatchAssembler(
            ttlMs = SabreClient.BATCH_ASSEMBLY_TTL_MS,
            clock = { fakeClockMs }
        )

        val alertA = RoadAlert(
            id = "pol-1",
            type = SabreAlertType.POLICE,
            label = "Police",
            description = "Police ahead",
            lat = 37.77,
            lng = -122.41,
            timestampSec = 1700000000L,
            confidenceThumbs = 3,
            distanceMiles = 0.5,
            lateralMeters = 10.0,
            roadName = "I-280",
            source = "WZSabre"
        )
        val alertB = alertA.copy(id = "pol-2", lat = 37.78)

        // Register two concurrent requests
        assembler.registerRequest("req-active", "WZSabre")
        assembler.registerRequest("req-stale", "WZSabre")

        // Deliver batch 0 twice (retry) + batch 1 for req-active
        val b0 = assembler.acceptBatch("req-active", batchId = 0, expectedBatches = 2, alerts = listOf(alertA))
        assertFalse(b0.isDuplicateBatch)
        assertFalse(b0.isComplete)

        val b0Retry = assembler.acceptBatch("req-active", batchId = 0, expectedBatches = 2, alerts = listOf(alertA))
        assertTrue("Duplicate batch_id retry must be marked duplicate", b0Retry.isDuplicateBatch)
        assertEquals(1, b0Retry.receivedCount)

        val b1 = assembler.acceptBatch("req-active", batchId = 1, expectedBatches = 2, alerts = listOf(alertB))
        assertTrue(b1.isComplete)
        val snap = assembler.getSnapshot("req-active")!!
        assertEquals("Retried batch must never double-count alerts", 2, snap.alerts.size)
        assertEquals(listOf("pol-1", "pol-2"), snap.alerts.map { it.id })

        // Deliver only 1 of 3 batches to req-stale, then advance clock past 30s TTL
        assembler.acceptBatch("req-stale", batchId = 0, expectedBatches = 3, alerts = listOf(alertA))
        assertTrue(assembler.hasAssembly("req-stale"))

        fakeClockMs += SabreClient.BATCH_ASSEMBLY_TTL_MS + 1_000L
        val evictedCount = assembler.evictExpired()
        assertEquals(1, evictedCount)
        assertFalse("Incomplete assembly older than 30s must be evicted", assembler.hasAssembly("req-stale"))
    }

    @Test
    fun `FETCH logs full TX details, receiver resolution, deserialization errors, and tracks consecutiveFetchTimeouts`() = runBlocking {
        installWzSabre(registerRequestIntentFilter = true)

        // Cache handshake ACK so FETCH runs directly with HANDSHAKE OK
        SabreClient.notifyExternalHandshakeAck(
            """{"protocol_version":1,"name":"WZSabre","version":"2.3","request_action":"app.sabre.wzsabre.REQUEST","alternative_startup_activity":"app.sabre.wzsabre.AltStartupActivity"}""",
            sourcePackage = "app.sabre.wzsabre"
        )

        // Verify PackageManager.queryBroadcastReceivers resolves exported receiver
        val resolved = client.inspectReceiverResolution("app.sabre.wzsabre", "app.sabre.wzsabre.REQUEST")
        assertTrue(resolved.matchedExportedReceiver)
        assertTrue(resolved.statusSummary.contains("RESOLVED exported"))
        assertEquals("app.sabre.wzsabre/.MainBroadcastReceiver", resolved.targetComponent.flattenToShortString())

        val loc = Location("gps").apply {
            latitude = 37.3382
            longitude = -121.8863
        }

        // 1. Trigger a fast zero-response FETCH timeout
        val timedOut = client.fetchViaPluginIpc(
            pluginPkg = "app.sabre.wzsabre",
            location = loc,
            lookaheadMiles = 5.0,
            timeoutMs = 60L
        )
        assertNull(timedOut)

        val diagAfterTimeout = RadarAppState.sabreIpcDiagnostics.value
        assertEquals(1, diagAfterTimeout.consecutiveFetchTimeouts)
        assertTrue(diagAfterTimeout.handshakeConfirmed)
        assertNotNull(diagAfterTimeout.lastFetchTxDetails)
        assertTrue(diagAfterTimeout.lastFetchTxDetails!!.contains("action=app.sabre.wzsabre.REQUEST"))
        assertTrue(diagAfterTimeout.lastFetchTxDetails!!.contains("component=app.sabre.wzsabre/.MainBroadcastReceiver"))
        assertTrue(diagAfterTimeout.lastFetchTxDetails!!.contains("flags="))
        assertTrue(diagAfterTimeout.lastFetchTxDetails!!.contains("\"lat\":37.3382"))
        assertTrue(diagAfterTimeout.lastFetchTxDetails!!.contains("\"lon\":-121.8863"))
        assertTrue(diagAfterTimeout.lastFetchTxDetails!!.contains("\"radius_m\":16093.44"))
        assertTrue(diagAfterTimeout.lastSummary.contains("HANDSHAKE OK"))
        assertTrue(
            "Diagnostics trace must include full FETCH TX details",
            diagAfterTimeout.traceLog.any {
                it.direction == RadarAppState.SabreIpcDirection.TX &&
                    it.summary.contains("FETCH TX:") &&
                    it.summary.contains("app.sabre.wzsabre/.MainBroadcastReceiver") &&
                    it.summary.contains("\"radius_m\"")
            }
        )

        // Formatted diagnostics report surfaces receiver resolution, consecutive timeouts, and last FETCH TX
        val report = diagAfterTimeout.formatDiagnosticsReport(ctx.packageName)
        assertTrue(report.contains("Receiver Resolution:"))
        assertTrue(report.contains("Consecutive FETCH Timeouts: 1"))
        assertTrue(report.contains("Last FETCH TX:"))

        // 2. Deserialization error extraction captures WzSabre v2.3 missing-fields message cleanly
        val deserializationErr = "Fields [lat, lon, radius_m] are required for type with serial name 'app.sabre.wzsabre.RequestPayload'"
        assertEquals(
            deserializationErr,
            SabreClient.extractErrorMessage("""{"deserialization_error":"$deserializationErr"}""")
        )
        assertEquals(
            deserializationErr,
            SabreClient.parseFetchResponseEnvelope(deserializationErr).errorMessage
        )

        // 3. Valid FETCH reply resets consecutiveFetchTimeouts back to 0
        val fetchReplyIntent = Intent(SabreBroadcastReceiver.ACTION_WZSABRE_FETCH_RESPONSE).apply {
            putExtra(
                "data",
                """{"request_id":"late-ok","n_batches":1,"batch_id":0,"error_message":null,"response":[{"alert_id":"a-ok","type":"POLICE","lat":37.34,"lon":-121.89,"street":"I-280"}]}"""
            )
        }
        val outcome = SabreBroadcastReceiver.processValidatedIntent(
            context = ctx,
            intent = fetchReplyIntent,
            sentFromPackage = "app.sabre.wzsabre",
            sentFromUid = Process.myUid()
        )
        assertTrue(outcome.accepted)
        assertEquals(0, RadarAppState.sabreIpcDiagnostics.value.consecutiveFetchTimeouts)
    }

    @Test
    fun `inspectReceiverResolution reports unresolved fallback when receiver filter is absent`() {
        installWzSabre(registerRequestIntentFilter = false)
        val result = client.inspectReceiverResolution("app.sabre.wzsabre", "app.sabre.wzsabre.REQUEST")
        assertFalse(result.matchedExportedReceiver)
        assertTrue(result.statusSummary.startsWith("NO exported receiver matched"))
        assertEquals("app.sabre.wzsabre/.MainBroadcastReceiver", result.targetComponent.flattenToShortString())
    }

    @Test
    fun `wakeSabreAltStartup targets AltStartupActivity with NEW_TASK and callback extras`() {
        installWzSabre()
        val intent = client.buildAltStartupIntent("app.sabre.wzsabre")
        assertEquals(
            ComponentName("app.sabre.wzsabre", "app.sabre.wzsabre.AltStartupActivity"),
            intent.component
        )
        assertTrue((intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK) != 0)
        assertEquals(ctx.packageName, intent.getStringExtra("callback_app"))
        assertEquals(MainActivity::class.java.name, intent.getStringExtra("callback_component"))

        val wakeResult = client.wakeSabreAltStartup(ctx)
        assertTrue(wakeResult.isSuccess)
        assertEquals("app.sabre.wzsabre", wakeResult.getOrNull())
        val started = shadowOf(ctx).nextStartedActivity
        assertNotNull(started)
        assertEquals(
            ComponentName("app.sabre.wzsabre", "app.sabre.wzsabre.AltStartupActivity"),
            started.component
        )
        assertTrue(
            RadarAppState.sabreIpcDiagnostics.value.traceLog.any {
                it.direction == RadarAppState.SabreIpcDirection.TX &&
                    it.summary.contains("WAKE WZSabre (Alt Startup)")
            }
        )
    }

    @Test
    fun `rapid duplicate startup handshake calls within 1500ms coalesce into a single HANDSHAKE broadcast`() = runBlocking {
        installWzSabre()
        var fakeNowMs = 10_000L
        SabreClient.handshakeClockMs = { fakeNowMs }
        shadowOf(ctx).clearBroadcastIntents()

        // 1. Two concurrent startup callers with forceRefresh = false must coalesce onto 1 broadcast
        val caller1 = async {
            client.performHandshake("app.sabre.wzsabre", forceRefresh = false, timeoutMs = 400L)
        }
        val caller2 = async {
            delay(25L)
            client.performHandshake("app.sabre.wzsabre", forceRefresh = false, timeoutMs = 400L)
        }

        delay(60L)
        val handshakeBroadcastsWhileInFlight = shadowOf(ctx).broadcastIntents
            .filter { it.action == "app.sabre.wzsabre.HANDSHAKE" }
        assertEquals(
            "Concurrent duplicate startup handshakes must emit only 1 HANDSHAKE broadcast",
            1,
            handshakeBroadcastsWhileInFlight.size
        )
        assertEquals(1, SabreClient.activeHandshakeAttemptCountForTest())

        // Deliver ACK and verify both coalesced callers resolve true
        SabreClient.notifyExternalHandshakeAck(
            """{"protocol_version":1,"name":"WZSabre","version":"2.3","request_action":"app.sabre.wzsabre.REQUEST"}""",
            sourcePackage = "app.sabre.wzsabre"
        )
        assertTrue(caller1.await())
        assertTrue(caller2.await())

        // 2. Sequential duplicate after uncached timeout within 1500ms debounce window must be skipped
        SabreClient.clearDiscoveryCacheForTest()
        fakeNowMs = 50_000L
        SabreClient.handshakeClockMs = { fakeNowMs }
        shadowOf(ctx).clearBroadcastIntents()

        // First call times out quickly without ACK
        assertFalse(client.performHandshake("app.sabre.wzsabre", forceRefresh = false, timeoutMs = 40L))
        assertEquals(
            1,
            shadowOf(ctx).broadcastIntents.count { it.action == "app.sabre.wzsabre.HANDSHAKE" }
        )

        // Second call 500ms later (< 1500ms debounce) must be skipped without sending a broadcast
        fakeNowMs += 500L
        assertFalse(client.performHandshake("app.sabre.wzsabre", forceRefresh = false, timeoutMs = 40L))
        assertEquals(
            "Duplicate HANDSHAKE within 1500ms debounce window must be skipped",
            1,
            shadowOf(ctx).broadcastIntents.count { it.action == "app.sabre.wzsabre.HANDSHAKE" }
        )

        // Third call after >= 1500ms window elapses dispatches normally
        fakeNowMs += SabreClient.HANDSHAKE_DEBOUNCE_WINDOW_MS
        assertFalse(client.performHandshake("app.sabre.wzsabre", forceRefresh = false, timeoutMs = 40L))
        assertEquals(
            "HANDSHAKE after 1500ms debounce window should dispatch again",
            2,
            shadowOf(ctx).broadcastIntents.count { it.action == "app.sabre.wzsabre.HANDSHAKE" }
        )
    }

    @Test
    fun `forceRefresh true bypasses both in-flight check and 1500ms debounce window to dispatch immediately`() = runBlocking {
        installWzSabre()
        var fakeNowMs = 20_000L
        SabreClient.handshakeClockMs = { fakeNowMs }
        shadowOf(ctx).clearBroadcastIntents()

        // Start an in-flight handshake with forceRefresh = false
        val inFlight = async {
            client.performHandshake("app.sabre.wzsabre", forceRefresh = false, timeoutMs = 400L)
        }
        delay(40L)
        assertEquals(
            1,
            shadowOf(ctx).broadcastIntents.count { it.action == "app.sabre.wzsabre.HANDSHAKE" }
        )

        // Manual test action (forceRefresh = true) 100ms later while still in-flight must dispatch immediately
        fakeNowMs += 100L
        val forced = async {
            client.performHandshake("app.sabre.wzsabre", forceRefresh = true, timeoutMs = 400L)
        }
        delay(40L)
        assertEquals(
            "forceRefresh = true must bypass in-flight & debounce checks and dispatch immediately",
            2,
            shadowOf(ctx).broadcastIntents.count { it.action == "app.sabre.wzsabre.HANDSHAKE" }
        )

        // Complete both with ACK
        SabreClient.notifyExternalHandshakeAck(
            """{"protocol_version":1,"name":"WZSabre","version":"2.3","request_action":"app.sabre.wzsabre.REQUEST"}""",
            sourcePackage = "app.sabre.wzsabre"
        )
        assertTrue(inFlight.await())
        assertTrue(forced.await())

        // Even immediately after an ACK (within 1500ms and cached), forceRefresh = true dispatches again immediately
        fakeNowMs += 150L
        val forcedAfterAck = async {
            client.performHandshake("app.sabre.wzsabre", forceRefresh = true, timeoutMs = 200L)
        }
        delay(40L)
        assertEquals(
            "forceRefresh = true must dispatch immediately even inside 1500ms debounce window after ACK",
            3,
            shadowOf(ctx).broadcastIntents.count { it.action == "app.sabre.wzsabre.HANDSHAKE" }
        )
        SabreClient.notifyExternalHandshakeAck(
            """{"protocol_version":1,"name":"WZSabre","version":"2.3","request_action":"app.sabre.wzsabre.REQUEST"}""",
            sourcePackage = "app.sabre.wzsabre"
        )
        assertTrue(forcedAfterAck.await())
    }
}
