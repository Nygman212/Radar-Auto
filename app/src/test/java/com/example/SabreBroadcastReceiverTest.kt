package com.example

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Process
import androidx.test.core.app.ApplicationProvider
import com.example.sabre.SabreBroadcastReceiver
import com.example.sabre.SabreClient
import com.example.state.FilterMode
import com.example.state.RadarAppState
import com.example.state.SabreAlertType
import com.example.state.SabreStatus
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
class SabreBroadcastReceiverTest {

    private lateinit var ctx: Application

    @Before
    fun setup() {
        ctx = ApplicationProvider.getApplicationContext()
        RadarAppState.updateSabreAlerts(emptyList(), emptyList(), FilterMode.NO_FIX)
        RadarAppState.updateSabreDiagnostic(null)
    }

    private fun installFakeWzSabre(uid: Int = 10455) {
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
    }

    @Test
    fun `manifest registers exported SabreBroadcastReceiver for wzsabre actions`() {
        val resolveFetch = ctx.packageManager.queryBroadcastReceivers(
            Intent(SabreClient.ACTION_FETCH_RESPONSE),
            PackageManager.MATCH_ALL
        )
        assertTrue(
            "Expected SabreBroadcastReceiver in manifest for app.sabre.FETCH_RESPONSE",
            resolveFetch.any { it.activityInfo?.name == SabreBroadcastReceiver::class.java.name }
        )
        val info = resolveFetch.first { it.activityInfo?.name == SabreBroadcastReceiver::class.java.name }.activityInfo
        assertTrue(info.exported)

        val resolveHostFetch = ctx.packageManager.queryBroadcastReceivers(
            Intent("${ctx.packageName}.SABRE_FETCH_RESPONSE"),
            PackageManager.MATCH_ALL
        )
        assertTrue(
            "Expected SabreBroadcastReceiver in manifest for host SABRE_FETCH_RESPONSE",
            resolveHostFetch.any { it.activityInfo?.name == SabreBroadcastReceiver::class.java.name }
        )
    }

    @Test
    fun `accepts verified app sabre wzsabre broadcast and parses radar alert JSON`() {
        val pluginUid = 10455
        installFakeWzSabre(uid = pluginUid)
        shadowOf(ctx).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)

        val payload = """
            {
              "protocol_version": 1,
              "data": [
                {
                  "alert_id": "wz-police-1",
                  "type": "POLICE",
                  "subtype": "POLICE_HIDING",
                  "latitude": 37.3382,
                  "longitude": -121.8863,
                  "reliability": 8,
                  "road_name": "I-280 N"
                },
                {
                  "alert_id": "wz-invalid-coord",
                  "type": "CAMERA",
                  "latitude": 145.0,
                  "longitude": -121.0
                }
              ]
            }
        """.trimIndent()

        val intent = Intent("${ctx.packageName}.SABRE_FETCH_RESPONSE").apply {
            putExtra("data", payload)
        }

        val outcome = SabreBroadcastReceiver.processValidatedIntent(
            context = ctx,
            intent = intent,
            sentFromPackage = "app.sabre.wzsabre",
            sentFromUid = pluginUid
        )

        assertTrue(outcome.accepted)
        assertEquals("app.sabre.wzsabre", outcome.verifiedSource)
        assertEquals(1, outcome.alertsParsed)
        assertEquals(SabreStatus.PLUGIN_ACTIVE, RadarAppState.sabreStatus.value)
        assertEquals("app.sabre.wzsabre", RadarAppState.sabrePluginPackage.value)
        val stored = RadarAppState.rawSabreAlerts.value
        assertEquals(1, stored.size)
        assertEquals("wz-police-1", stored.first().id)
        assertEquals(SabreAlertType.POLICE, stored.first().type)
        assertEquals("I-280 N", stored.first().roadName)
        assertEquals(8, stored.first().confidenceThumbs)
    }

    @Test
    fun `rejects untrusted sender package and UID mismatch spoofing attempts`() {
        val pluginUid = 10455
        installFakeWzSabre(uid = pluginUid)

        val intent = Intent(SabreClient.ACTION_FETCH_RESPONSE).apply {
            putExtra("data", """{"alerts":[{"id":"spoof","type":"POLICE","lat":37.3,"lng":-121.8}]}""")
        }

        val untrustedPkgOutcome = SabreBroadcastReceiver.processValidatedIntent(
            context = ctx,
            intent = intent,
            sentFromPackage = "com.evil.spoofer",
            sentFromUid = 10999
        )
        assertFalse(untrustedPkgOutcome.accepted)
        assertNotNull(untrustedPkgOutcome.rejectionReason)
        assertTrue(RadarAppState.rawSabreAlerts.value.isEmpty())

        val uidMismatchOutcome = SabreBroadcastReceiver.processValidatedIntent(
            context = ctx,
            intent = intent,
            sentFromPackage = "app.sabre.wzsabre",
            sentFromUid = 10999
        )
        assertFalse(uidMismatchOutcome.accepted)
        assertTrue(uidMismatchOutcome.rejectionReason!!.contains("UID mismatch"))
        assertTrue(RadarAppState.rawSabreAlerts.value.isEmpty())
    }

    @Test
    fun `handles missing location permission cleanly while ingesting valid wzsabre alerts`() {
        val pluginUid = 10455
        installFakeWzSabre(uid = pluginUid)
        shadowOf(ctx).denyPermissions(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION
        )

        val intent = Intent(SabreBroadcastReceiver.ACTION_WZSABRE_RESPONSE).apply {
            putExtra("alerts_json", """{"alerts":[{"id":"cam-99","type":"CAMERA","lat":34.05,"lng":-118.24,"street":"US-101"}]}""")
        }

        val outcome = SabreBroadcastReceiver.processValidatedIntent(
            context = ctx,
            intent = intent,
            sentFromPackage = "app.sabre.wzsabre",
            sentFromUid = pluginUid
        )

        assertTrue(outcome.accepted)
        assertEquals(1, outcome.alertsParsed)
        assertEquals(FilterMode.NO_FIX, RadarAppState.filterMode.value)
        assertTrue(RadarAppState.sabreDiagnostic.value.orEmpty().contains("Grant Location"))
    }

    @Test
    fun `processes handshake response and unsupported actions safely`() {
        installFakeWzSabre(uid = Process.myUid())

        val handshakeIntent = Intent("${ctx.packageName}.SABRE_HANDSHAKE_RESPONSE").apply {
            putExtra("data", """{"protocol_version":1,"status":"ok"}""")
        }
        val hsOutcome = SabreBroadcastReceiver.processValidatedIntent(
            context = ctx,
            intent = handshakeIntent,
            sentFromPackage = "app.sabre.wzsabre",
            sentFromUid = Process.myUid()
        )
        assertTrue(hsOutcome.accepted)
        assertTrue(hsOutcome.isHandshake)

        val badActionOutcome = SabreBroadcastReceiver.processValidatedIntent(
            context = ctx,
            intent = Intent("com.unrelated.ACTION"),
            sentFromPackage = "app.sabre.wzsabre",
            sentFromUid = Process.myUid()
        )
        assertFalse(badActionOutcome.accepted)
    }
}
