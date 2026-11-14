package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.sabre.SabreClient
import com.example.state.SabreAlertType
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SabreClientTest {

    @Test
    fun `parses Waze and SABRE JSON alert payloads accurately`() {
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
    }
}
