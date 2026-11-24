package com.example

import android.app.Application
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.view.View
import androidx.test.core.app.ApplicationProvider
import com.example.auto.AutoRightActionRailView
import com.example.auto.RadarNavScreen
import com.example.auto.RightRailAction
import com.example.sabre.SabreClient
import com.example.state.FilterMode
import com.example.state.RadarAppState
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class HudLayoutAndWzSabreV23FixTest {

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

    private fun installFakeWzSabre(uid: Int = 10455) {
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
        val pkgInfo = PackageInfo().apply {
            packageName = "app.sabre.wzsabre"
            applicationInfo = appInfo
            receivers = arrayOf(mainReceiver)
        }
        shadowPm.installPackage(pkgInfo)
    }

    // ── PART 1: HUD Layout Stability & Right-Edge Action Rail ──

    @Test
    fun `locked top HUD margins stay anchored at fixed 8dp bezel with zero dynamic vertical drop`() {
        val margins1x = RadarNavScreen.computeLockedTopHudMarginsPx(density = 1.0f)
        assertEquals(8, margins1x.top)
        assertEquals(8, margins1x.left)
        assertEquals(8, margins1x.right)
        assertEquals(8, margins1x.bottom)

        val margins2x = RadarNavScreen.computeLockedTopHudMarginsPx(density = 2.0f)
        assertEquals(16, margins2x.top)
        assertEquals(16, margins2x.left)
        assertEquals(16, margins2x.right)
        assertEquals(16, margins2x.bottom)
    }

    @Test
    fun `AutoRightActionRailView renders 3 tactile 48dp buttons, updates context icon, and hit-tests cleanly`() {
        val rail = AutoRightActionRailView(ctx)
        assertEquals(3, rail.childCount)
        assertFalse(rail.isNavigatingContext)

        // Verify >= 48dp minimum touch targets on every button
        val minPx = (48f * ctx.resources.displayMetrics.density).toInt()
        for (i in 0 until rail.childCount) {
            val child = rail.getChildAt(i)
            assertTrue("Rail button $i must have minimumWidth >= 48dp", child.minimumWidth >= minPx)
            assertTrue("Rail button $i must have minimumHeight >= 48dp", child.minimumHeight >= minPx)
        }

        // Toggle active navigation -> smart context switches to Detour
        rail.updateState(isNight = false, isNavigating = true)
        assertTrue(rail.isNavigatingContext)
        assertEquals("Find fastest detour", rail.getChildAt(1).contentDescription)

        // Measure and layout to verify hit-testing coordinates for all 3 slots
        val widthSpec = View.MeasureSpec.makeMeasureSpec(200, View.MeasureSpec.AT_MOST)
        val heightSpec = View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.AT_MOST)
        rail.measure(widthSpec, heightSpec)
        rail.layout(0, 0, rail.measuredWidth, rail.measuredHeight)

        val btn0 = rail.getChildAt(0)
        val btn1 = rail.getChildAt(1)
        val btn2 = rail.getChildAt(2)
        assertEquals(
            RightRailAction.SEARCH,
            rail.hitTest(btn0.left + btn0.width / 2f, btn0.top + btn0.height / 2f)
        )
        assertEquals(
            RightRailAction.SMART_CONTEXT,
            rail.hitTest(btn1.left + btn1.width / 2f, btn1.top + btn1.height / 2f)
        )
        assertEquals(
            RightRailAction.SETTINGS,
            rail.hitTest(btn2.left + btn2.width / 2f, btn2.top + btn2.height / 2f)
        )
    }

    // ── PART 2: WzSabre v2.3 Unified Receiver, Raw RX Logging, 20s Timeout, Caching & AltStartup ──

    @Test
    fun `unified BroadcastReceiver shares single exported registration for HANDSHAKE and FETCH responses`() {
        val rx1 = SabreClient.ensureUnifiedReceiverRegistered(ctx, extraPluginPkg = "app.sabre.wzsabre")
        val rx2 = SabreClient.ensureUnifiedReceiverRegistered(ctx, extraPluginPkg = "app.sabre.wzsabre")

        assertSame("HANDSHAKE and FETCH must share the exact same BroadcastReceiver instance", rx1, rx2)
        assertTrue(SabreClient.isUnifiedReceiverRegistered())
        assertTrue("Receiver must be registered with RECEIVER_EXPORTED", SabreClient.wasUnifiedReceiverExported())

        val actions = SabreClient.getUnifiedReceiverActions()
        assertTrue(
            "Unified filter must include host SABRE_HANDSHAKE_RESPONSE",
            actions.contains("${ctx.packageName}.SABRE_HANDSHAKE_RESPONSE")
        )
        assertTrue(
            "Unified filter must include host SABRE_FETCH_RESPONSE",
            actions.contains("${ctx.packageName}.SABRE_FETCH_RESPONSE")
        )
    }

    @Test
    fun `raw RX logging records RX RAW FETCH BROADCAST with extra keys and 600-char truncated data before filtering or JSON parsing`() {
        installFakeWzSabre()
        val rx = SabreClient.ensureUnifiedReceiverRegistered(ctx, extraPluginPkg = "app.sabre.wzsabre")
        val oversizedMalformedData = "NOT_VALID_JSON_" + "X".repeat(750)
        val fetchReply = Intent("${ctx.packageName}.SABRE_FETCH_RESPONSE").apply {
            putExtra("data", oversizedMalformedData)
            putExtra("batch_id", 2)
            putExtra("custom_debug_key", "late_reply")
        }

        // Invoke onReceive directly with malformed non-JSON data (no active fetch accumulator)
        rx.onReceive(ctx, fetchReply)

        val trace = RadarAppState.sabreIpcDiagnostics.value.traceLog
        val rawEntry = trace.firstOrNull { it.summary.contains("RX: RAW FETCH BROADCAST") }
        assertNotNull("Expected immediate RX: RAW FETCH BROADCAST log before filtering/parsing", rawEntry)
        val msg = rawEntry!!.summary
        assertTrue("Trace must list all intent extra keys", msg.contains("keys=[batch_id, custom_debug_key, data]"))
        assertTrue("Oversized raw data must be truncated cleanly at 600 chars", msg.contains("[truncated, ${oversizedMalformedData.length} chars]"))
        assertTrue("Receiver must remain registered after receiving malformed/late reply", SabreClient.isUnifiedReceiverRegistered())
    }

    @Test
    fun `FETCH timeout is 20000ms and session handshake stays cached without repeating HANDSHAKE`() = runBlocking {
        installFakeWzSabre()
        assertEquals(20_000L, SabreClient.FETCH_TIMEOUT_MS)

        // Simulate handshake ACK from WzSabre v2.3
        val ackJson = """
            {
              "id": "wzsabre-2.3",
              "name": "WZSabre",
              "version": "2.3",
              "request_action": "app.sabre.wzsabre.REQUEST",
              "alternative_startup_activity": "app.sabre.wzsabre.AltStartupActivity"
            }
        """.trimIndent()
        SabreClient.notifyExternalHandshakeAck(ackJson, "app.sabre.wzsabre")
        assertTrue(SabreClient.isHandshakeCached("app.sabre.wzsabre"))

        // Calling performHandshake without forceRefresh must reuse cache immediately and send ZERO broadcasts
        val shadowApp = shadowOf(ctx)
        shadowApp.clearBroadcastIntents()
        val cachedOk = client.performHandshake("app.sabre.wzsabre", forceRefresh = false)
        assertTrue(cachedOk)
        assertTrue(
            "Cached session handshake must NOT re-send HANDSHAKE broadcast",
            shadowApp.broadcastIntents.isEmpty()
        )
        assertTrue(
            "Unified receiver must remain registered",
            SabreClient.isUnifiedReceiverRegistered()
        )
    }

    @Test
    fun `Launch WZSabre builds SABRE v1_1+ AltStartupActivity intent with FLAG_ACTIVITY_NEW_TASK and callback extras`() {
        // 1. Default without cached handshake ACK (direct WzSabre v2.3 support)
        val defaultIntent = client.buildPluginLaunchIntent("app.sabre.wzsabre")
        assertNotNull(defaultIntent)
        assertEquals("app.sabre.wzsabre", defaultIntent!!.component?.packageName)
        assertEquals("app.sabre.wzsabre.AltStartupActivity", defaultIntent.component?.className)
        assertTrue(
            "Intent must include FLAG_ACTIVITY_NEW_TASK",
            (defaultIntent.flags and Intent.FLAG_ACTIVITY_NEW_TASK) != 0
        )
        assertEquals(ctx.packageName, defaultIntent.getStringExtra("callback_app"))
        assertEquals(MainActivity::class.java.name, defaultIntent.getStringExtra("callback_component"))

        // 2. Handshake ACK advertising custom alternative_startup_activity
        val ackJson = """
            {
              "name": "WZSabre",
              "version": "2.3",
              "request_action": "app.sabre.wzsabre.REQUEST",
              "alternative_startup_activity": "app.sabre.wzsabre.AltStartupActivity"
            }
        """.trimIndent()
        val profile = SabreClient.parseDiscoveryResponse("app.sabre.wzsabre", ackJson)
        assertEquals("app.sabre.wzsabre.AltStartupActivity", profile?.alternativeStartupActivity)
        SabreClient.notifyExternalHandshakeAck(ackJson, "app.sabre.wzsabre")

        val advertisedIntent = client.buildPluginLaunchIntent("app.sabre.wzsabre")
        assertEquals("app.sabre.wzsabre.AltStartupActivity", advertisedIntent?.component?.className)
        assertEquals(ctx.packageName, advertisedIntent?.getStringExtra("callback_app"))
        assertEquals(MainActivity::class.java.name, advertisedIntent?.getStringExtra("callback_component"))
    }
}
