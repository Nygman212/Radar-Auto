package com.example

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.pm.PackageInfo
import android.location.Location
import androidx.test.core.app.ApplicationProvider
import com.example.sabre.SabreClient
import com.example.state.SabreAlertType
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SabreClientTest {

    @Test
    fun `parses Waze and SABRE v1_2 JSON alert payloads accurately`() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val client = SabreClient(ctx)
        val json = """
            {
              "alerts": [
                {
                  "uuid": "abc-123",
                  "type": "POLICE",
                  "subtype": "POLICE_HIDING",
                  "street": "I-280 N",
                  "nThumbsUp": 4,
                  "location": { "y": 37.3382, "x": -121.8863 }
                },
                {
                  "id": "haz-456",
                  "type": "HAZARD",
                  "subtype": "HAZARD_ON_ROAD_OBJECT",
                  "lat": 37.3500,
                  "lng": -121.9000,
                  "roadName": "US-101 N"
                }
              ]
            }
        """.trimIndent()

        val parsed = client.parseSabreJson(json, source = "SABRE Plugin")
        assertEquals(2, parsed.size)
        assertEquals(SabreAlertType.POLICE, parsed[0].type)
        assertEquals("I-280 N", parsed[0].roadName)
        assertEquals(4, parsed[0].confidenceThumbs)
        assertEquals(SabreAlertType.HAZARD, parsed[1].type)
        assertEquals("US-101 N", parsed[1].roadName)

        val sabreV12Json = """
            {
              "protocol_version": 1,
              "data": [
                {
                  "alert_id": "sabre-789",
                  "type": "CAMERA",
                  "subtype": "SPEED_CAMERA",
                  "latitude": 37.4100,
                  "longitude": -122.0500,
                  "reliability": 7,
                  "road_name": "CA-85 S",
                  "timestamp": 1700000000
                }
              ]
            }
        """.trimIndent()

        val parsedV12 = client.parseSabreJson(sabreV12Json, source = "SABRE Plugin (app.sabre.wzsabre)")
        assertEquals(1, parsedV12.size)
        assertEquals("sabre-789", parsedV12[0].id)
        assertEquals(SabreAlertType.CAMERA, parsedV12[0].type)
        assertEquals(7, parsedV12[0].confidenceThumbs)
        assertEquals("CA-85 S", parsedV12[0].roadName)
        assertEquals(1700000000L, parsedV12[0].timestampSec)
    }

    @Test
    fun `resolvePluginReceiverComponent falls back to MainBroadcastReceiver and honors discovered receivers`() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val client = SabreClient(ctx)

        val fallback = client.resolvePluginReceiverComponent("app.sabre.wzsabre")
        assertEquals(
            ComponentName("app.sabre.wzsabre", "app.sabre.wzsabre.MainBroadcastReceiver"),
            fallback
        )

        val shadowPm = shadowOf(ctx.packageManager)
        val pkgInfo = PackageInfo().apply { packageName = "app.sabre.wzsabre" }
        shadowPm.installPackage(pkgInfo)
        val customReceiver = ComponentName("app.sabre.wzsabre", "app.sabre.wzsabre.SabreReceiver")
        shadowPm.addOrUpdateReceiver(ActivityInfo().apply {
            packageName = customReceiver.packageName
            name = customReceiver.className
            exported = true
        })
        val requestAction = SabreClient.defaultRequestActionFor("app.sabre.wzsabre")
        shadowPm.addIntentFilterForReceiver(
            customReceiver,
            IntentFilter(requestAction)
        )

        assertEquals("app.sabre.wzsabre", client.detectInstalledPlugin(forceRefresh = true))
        val discovered = client.resolvePluginReceiverComponent(
            "app.sabre.wzsabre",
            preferredAction = requestAction
        )
        assertEquals(customReceiver, discovered)
    }

    @Test
    fun `buildFetchRequestDataJson includes WzSabre v2_3 lat lon radius_m alongside standard SABRE v1_2 fields`() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val client = SabreClient(ctx)
        val location = Location("gps").apply {
            latitude = 37.3382
            longitude = -121.8863
        }
        val responseAction = "${ctx.packageName}.SABRE_FETCH_RESPONSE"

        val jsonStr = client.buildFetchRequestDataJson(
            location = location,
            lookaheadMiles = 3.0,
            responseAction = responseAction,
            requestId = "req-001"
        )
        val obj = JSONObject(jsonStr)
        assertEquals("req-001", obj.getString("request_id"))
        assertEquals(responseAction, obj.getString("response_action"))
        assertEquals(ctx.packageName, obj.getString("package_name"))
        assertEquals(37.3382, obj.getDouble("lat"), 0.0001)
        assertEquals(-121.8863, obj.getDouble("lon"), 0.0001)
        assertEquals(16093.44, obj.getDouble("radius_m"), 0.01)
        assertEquals(37.3382, obj.getDouble("latitude"), 0.0001)
        assertEquals(-121.8863, obj.getDouble("longitude"), 0.0001)
        assertEquals(16093.44, obj.getDouble("radius"), 0.01)
        assertEquals(9, obj.length())
    }

    @Test
    fun `buildPluginLaunchIntent attaches callback extras and new task flag for non-Activity contexts`() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val client = SabreClient(ctx)
        val shadowPm = shadowOf(ctx.packageManager)

        val altActivity = ComponentName("app.sabre.wzsabre", "app.sabre.wzsabre.AltStartupActivity")
        shadowPm.addOrUpdateActivity(ActivityInfo().apply {
            packageName = altActivity.packageName
            name = altActivity.className
            exported = true
        })
        shadowPm.addIntentFilterForActivity(
            altActivity,
            IntentFilter(SabreClient.ACTION_ALTERNATIVE_STARTUP)
        )

        val launchIntent = client.buildPluginLaunchIntent("app.sabre.wzsabre", ctx)
        assertNotNull(launchIntent)
        requireNotNull(launchIntent)
        assertEquals(altActivity, launchIntent.component)
        assertEquals(ctx.packageName, launchIntent.getStringExtra("callback_app"))
        assertEquals(MainActivity::class.java.name, launchIntent.getStringExtra("callback_component"))
        assertTrue((launchIntent.flags and Intent.FLAG_ACTIVITY_NEW_TASK) != 0)
    }
}

