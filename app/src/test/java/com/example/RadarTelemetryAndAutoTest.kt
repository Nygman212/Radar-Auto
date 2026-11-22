package com.example

import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.example.service.MapsConfig
import com.example.state.RadarAppState
import com.example.state.RadarBand
import com.example.state.RadarDirection
import com.example.state.UnidenAlert
import com.example.state.UnidenConnectionState
import com.example.uniden.UnidenR8BleManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class RadarTelemetryAndAutoTest {

    @Test
    fun `MapsConfig exposes valid HTTPS TomTom API endpoints and sanitizes placeholder keys`() {
        assertTrue(MapsConfig.hasValidEndpointUrl(MapsConfig.TOMTOM_MAP_TILE_BASE_URL))
        assertTrue(MapsConfig.hasValidEndpointUrl(MapsConfig.TOMTOM_ORBIS_TRAFFIC_FLOW_TILE_BASE_URL))
        assertTrue(MapsConfig.hasValidEndpointUrl(MapsConfig.TOMTOM_ORBIS_TRAFFIC_INCIDENTS_TILE_BASE_URL))
        assertTrue(MapsConfig.hasValidEndpointUrl(MapsConfig.TOMTOM_SEARCH_BASE_URL))
        assertTrue(MapsConfig.hasValidEndpointUrl(MapsConfig.TOMTOM_ROUTING_BASE_URL))
        assertTrue(MapsConfig.hasValidEndpointUrl(MapsConfig.TOMTOM_MATRIX_ROUTING_URL))
        assertTrue(MapsConfig.hasValidEndpointUrl(MapsConfig.TOMTOM_TRAFFIC_INCIDENTS_V5_URL))
        assertTrue(MapsConfig.hasValidEndpointUrl(MapsConfig.NEXRAD_TILE_BASE_URL))
        assertFalse(MapsConfig.hasValidEndpointUrl(""))
        assertFalse(MapsConfig.hasValidEndpointUrl("http://insecure.example.com"))
        assertFalse(MapsConfig.hasValidEndpointUrl("https://example.com/YOUR_API_KEY"))
    }

    @Test
    fun `RadarAppState tracks telemetry packets and resets on disconnect`() {
        RadarAppState.resetTelemetryStats()
        RadarAppState.recordTelemetryPacket(isAlert = false)
        RadarAppState.recordTelemetryPacket(isAlert = true)
        RadarAppState.updateTelemetryRssi(-62)

        val stats = RadarAppState.telemetryStats.value
        assertEquals(2L, stats.packetsReceived)
        assertEquals(1L, stats.alertsParsed)
        assertEquals(-62, stats.rssiDbm)

        val alert = UnidenAlert(
            id = "test_ka",
            band = RadarBand.KA,
            frequencyGhz = 34.720,
            signalBars = 6,
            direction = RadarDirection.FRONT,
            isMuted = false
        )
        RadarAppState.updateActiveRadarAlert(alert)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertEquals(alert, RadarAppState.activeRadarAlertLiveData.value)

        RadarAppState.updateUnidenConnectionState(UnidenConnectionState.Disconnected)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertEquals(0L, RadarAppState.telemetryStats.value.packetsReceived)
        assertEquals(null, RadarAppState.activeRadarAlert.value)
    }

    @Test
    fun `UnidenR8BleManager reports missing permissions when ungranted`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        val manager = UnidenR8BleManager(
            context = context,
            scope = scope,
            onAlertReceived = {},
            onMuteStateUpdated = {}
        )
        assertFalse(manager.hasBluetoothPermissions())
        manager.startBleScan()
        assertTrue(RadarAppState.unidenConnectionState.value is UnidenConnectionState.PairingRequired)
    }
}
