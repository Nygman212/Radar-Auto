package com.example

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.example.heatmap.HeatmapClusterEngine
import com.example.heatmap.HeatmapColorScheme
import com.example.heatmap.RadarHeatmapTileProvider
import com.example.heatmap.SabreAlertHistoryStore
import com.example.phone.DiagnosticsContent
import com.example.state.RadarAppState
import com.example.state.RoadAlert
import com.example.state.SabreAlertType
import com.example.state.SabreHistoricalAlert
import com.example.state.TelemetryStats
import com.example.state.UnidenConnectionState
import com.example.ui.theme.RadarHudTheme
import com.example.uniden.BleHexPacketEntry
import com.example.uniden.BlePacketDirection
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.tan

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SabreHeatmapAndDiagnosticsTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `SabreAlertHistoryStore dedupes short-interval repeats, amplifies repeat trips, and filters bad coordinates`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = SabreAlertHistoryStore(context)
        store.clearAll()

        val t0 = 1_700_000_000_000L
        val trapAlert = RoadAlert(
            id = "sabre_1",
            type = SabreAlertType.SPEED_TRAP,
            label = "Speed Trap",
            description = "Motorcycle CHP radar",
            lat = 34.0522,
            lng = -118.2437,
            timestampSec = t0 / 1_000L,
            confidenceThumbs = 4,
            roadName = "I-10 East"
        )
        val invalidNan = trapAlert.copy(id = "bad_nan", lat = Double.NaN)
        val invalidOob = trapAlert.copy(id = "bad_oob", lat = 92.0)

        assertTrue(store.recordAlerts(listOf(invalidNan, invalidOob, trapAlert), nowMs = t0))
        val firstSave = store.historyFlow.first()
        assertEquals(1, firstSave.size)
        assertEquals(1, firstSave.first().hitCount)
        assertEquals("I-10 East", firstSave.first().roadName)

        // Repeated poll 2 minutes later within 100m should NOT inflate hitCount
        assertTrue(
            store.recordAlerts(
                listOf(trapAlert.copy(id = "sabre_1_poll", confidenceThumbs = 6)),
                nowMs = t0 + 120_000L
            )
        )
        val afterQuickPoll = store.historyFlow.first()
        assertEquals(1, afterQuickPoll.size)
        assertEquals(1, afterQuickPoll.first().hitCount)
        assertEquals(6, afterQuickPoll.first().totalConfidenceThumbs)

        // Sighting 30 minutes later on a separate pass SHOULD increment hitCount
        assertTrue(
            store.recordAlerts(
                listOf(trapAlert.copy(id = "sabre_1_repeat", lat = 34.0524, lng = -118.2436)),
                nowMs = t0 + 30 * 60_000L
            )
        )
        val afterSecondTrip = store.historyFlow.first()
        assertEquals(1, afterSecondTrip.size)
        assertEquals(2, afterSecondTrip.first().hitCount)
        assertTrue(afterSecondTrip.first().threatWeight > 3.6)

        store.clearAll()
        assertTrue(store.historyFlow.first().isEmpty())
    }

    @Test
    fun `HeatmapClusterEngine filters SABRE enforcement types and aggregates nearby trap corridors`() {
        val police1 = SabreHistoricalAlert(
            id = "p1",
            lat = 34.0500,
            lng = -118.2500,
            type = SabreAlertType.POLICE,
            roadName = "US-101 N",
            hitCount = 3,
            totalConfidenceThumbs = 5,
            lastSeenMs = 1_700_000_500_000L
        )
        val trapNear = SabreHistoricalAlert(
            id = "t1",
            lat = 34.0510,
            lng = -118.2505,
            type = SabreAlertType.SPEED_TRAP,
            roadName = "US-101 N",
            hitCount = 2,
            totalConfidenceThumbs = 4,
            lastSeenMs = 1_700_000_900_000L
        )
        val hazardOther = SabreHistoricalAlert(
            id = "h1",
            lat = 34.1200,
            lng = -118.3000,
            type = SabreAlertType.HAZARD,
            roadName = "I-405",
            hitCount = 1,
            lastSeenMs = 1_700_000_100_000L
        )

        val all = listOf(police1, trapNear, hazardOther)
        val enforcementOnly = HeatmapClusterEngine.filterSabreHistory(all, enforcementOnly = true)
        assertEquals(2, enforcementOnly.size)
        assertTrue(enforcementOnly.none { it.type == SabreAlertType.HAZARD })

        val zones = HeatmapClusterEngine.buildSabreZones(enforcementOnly)
        assertEquals(1, zones.size)
        val zone = zones.first()
        assertEquals(5, zone.totalReports)
        assertEquals("US-101 N", zone.roadName)
        assertEquals(SabreAlertType.POLICE, zone.dominantType)
    }

    @Test
    fun `RadarHeatmapTileProvider SABRE_TRAP scheme renders non-empty tiles at historical trap coords`() {
        val alertLat = 34.0522
        val alertLng = -118.2437
        val spot = SabreHistoricalAlert(
            id = "trap_la",
            lat = alertLat,
            lng = alertLng,
            type = SabreAlertType.SPEED_TRAP,
            roadName = "I-110",
            hitCount = 4,
            totalConfidenceThumbs = 7
        )
        val provider = RadarHeatmapTileProvider(colorScheme = HeatmapColorScheme.SABRE_TRAP)
        assertTrue(provider.updateSabreAlerts(listOf(spot)))
        assertFalse(provider.updateSabreAlerts(listOf(spot)))

        val zoom = 12
        val n = 1 shl zoom
        val tx = floor(((alertLng + 180.0) / 360.0) * n).toInt()
        val latRad = Math.toRadians(alertLat)
        val ty = floor((1.0 - ln(tan(latRad) + 1.0 / cos(latRad)) / PI) / 2.0 * n).toInt()

        val tile = provider.getTile(tx, ty, zoom)
        assertNotNull(tile)
        assertEquals(256, tile?.width)
        assertEquals(256, tile?.height)
        assertTrue((tile?.data?.size ?: 0) > 100)

        val farTile = provider.getTile((tx + 50) % n, (ty + 50) % n, zoom)
        assertNull(farTile)
    }

    @Test
    fun `DiagnosticsContent displays raw R8 BLE hex packets, filters unmapped frames, searches hex, and dispatches controls`() {
        val matchedRx = BleHexPacketEntry(
            id = 101L,
            timestampMs = 1_700_000_000_000L,
            direction = BlePacketDirection.RX_NOTIFY,
            characteristicUuid = "B612",
            byteCount = 9,
            hexBytes = "AA 55 01 01 06 00 00 87 8E",
            asciiPreview = ".U.......",
            parseSummary = "ALERT: Ka 34.702 GHz • 6 bars • Front",
            isParserMatch = true
        )
        val missedRx = BleHexPacketEntry(
            id = 102L,
            timestampMs = 1_700_000_001_000L,
            direction = BlePacketDirection.RX_NOTIFY,
            characteristicUuid = "FFE9",
            byteCount = 4,
            hexBytes = "DE AD BE EF",
            asciiPreview = "....",
            parseSummary = "Unmapped UUID FFE9 (missed by active filter)",
            isParserMatch = false
        )
        val txWrite = BleHexPacketEntry(
            id = 103L,
            timestampMs = 1_700_000_002_000L,
            direction = BlePacketDirection.TX_WRITE,
            characteristicUuid = "B611",
            byteCount = 6,
            hexBytes = "AA 55 10 00 00 00",
            asciiPreview = ".U....",
            parseSummary = "CMD Mute queued",
            isParserMatch = true
        )

        var backClicked = false
        var pausedClicked = false
        var clearedClicked = false
        var muteTxClicked = false
        var markTxClicked = false
        var scanClicked = false

        composeRule.setContent {
            RadarHudTheme {
                DiagnosticsContent(
                    entries = listOf(txWrite, missedRx, matchedRx),
                    totalCaptured = 3L,
                    isPaused = false,
                    unidenState = UnidenConnectionState.Connected("Uniden R8", "00:11:22:33:44:55"),
                    telemetryStats = TelemetryStats(packetsReceived = 2L, alertsParsed = 1L, rssiDbm = -58),
                    isScanningBle = false,
                    r8Muted = false,
                    onNavigateBack = { backClicked = true },
                    onTogglePause = { pausedClicked = true },
                    onClear = { clearedClicked = true },
                    onExportText = { "AA 55" },
                    onSendMuteTx = { muteTxClicked = true },
                    onSendMarkTx = { markTxClicked = true },
                    onToggleScanBle = { scanClicked = true }
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Diagnostics").assertIsDisplayed()
        composeRule.onNodeWithText("1 MISSED").assertIsDisplayed()

        // Scroll list to verify both matched RX and unmapped missed packet rows render in the hex stream
        composeRule.onNodeWithTag("diagnostics_hex_stream_list")
            .performScrollToNode(hasTestTag("diagnostics_packet_row_102"))
        composeRule.onNodeWithText("DE AD BE EF").assertIsDisplayed()
        composeRule.onNodeWithText("MISSED").assertIsDisplayed()

        composeRule.onNodeWithTag("diagnostics_hex_stream_list")
            .performScrollToNode(hasTestTag("diagnostics_packet_row_101"))
        composeRule.onNodeWithText("AA 55 01 01 06 00 00 87 8E").assertIsDisplayed()

        // Filter to Unmapped / Missed only
        composeRule.onNodeWithTag("diagnostics_hex_stream_list")
            .performScrollToNode(hasTestTag("diagnostics_filter_unmapped"))
        composeRule.onNodeWithTag("diagnostics_filter_unmapped").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("diagnostics_hex_stream_list")
            .performScrollToNode(hasTestTag("diagnostics_packet_row_102"))
        composeRule.onNodeWithText("DE AD BE EF").assertIsDisplayed()
        composeRule.onNodeWithText("AA 55 01 01 06 00 00 87 8E").assertDoesNotExist()

        // Back to All and search by hex
        composeRule.onNodeWithTag("diagnostics_hex_stream_list")
            .performScrollToNode(hasTestTag("diagnostics_filter_all"))
        composeRule.onNodeWithTag("diagnostics_filter_all").performClick()
        composeRule.onNodeWithTag("diagnostics_search_input").performTextInput("87 8E")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("diagnostics_hex_stream_list")
            .performScrollToNode(hasTestTag("diagnostics_packet_row_101"))
        composeRule.onNodeWithText("AA 55 01 01 06 00 00 87 8E").assertIsDisplayed()
        composeRule.onNodeWithText("DE AD BE EF").assertDoesNotExist()

        // Action callbacks (scroll back to top header & TX probe card)
        composeRule.onNodeWithTag("diagnostics_hex_stream_list")
            .performScrollToNode(hasTestTag("diagnostics_tx_mute_button"))
        composeRule.onNodeWithTag("diagnostics_tx_mute_button").performClick()
        composeRule.onNodeWithTag("diagnostics_tx_mark_button").performClick()
        composeRule.onNodeWithTag("diagnostics_scan_ble_button").performClick()
        composeRule.onNodeWithTag("diagnostics_hex_stream_list")
            .performScrollToNode(hasTestTag("diagnostics_back_button"))
        composeRule.onNodeWithTag("diagnostics_pause_button").performClick()
        composeRule.onNodeWithTag("diagnostics_clear_button").performClick()
        composeRule.onNodeWithTag("diagnostics_back_button").performClick()
        composeRule.waitForIdle()

        assertTrue(pausedClicked)
        assertTrue(clearedClicked)
        assertTrue(muteTxClicked)
        assertTrue(markTxClicked)
        assertTrue(scanClicked)
        assertTrue(backClicked)
    }

    @Test
    fun `DiagnosticsContent renders SABRE v1_2 IPC Trace card with TX and RX raw JSON payloads`() {
        var testClicked = false
        var clearClicked = false
        val sabreIpc = RadarAppState.SabreIpcDiagnostics(
            pluginPackage = "app.sabre.wzsabre",
            pluginName = "WZSabre",
            pluginVersion = "2.3",
            resolvedReceiver = "app.sabre.wzsabre/.MainBroadcastReceiver",
            advertisedRequestAction = "app.sabre.wzsabre.FETCH",
            handshakeConfirmed = true,
            lastAlertCount = 2,
            lastSummary = "IPC reply OK: 2 alert(s) from app.sabre.wzsabre",
            traceLog = listOf(
                RadarAppState.SabreIpcLogEntry(
                    timestampMs = 1_700_000_005_000L,
                    direction = RadarAppState.SabreIpcDirection.RX,
                    summary = """FETCH OK: 2 alert(s) from app.sabre.wzsabre | data={"alerts":[{"type":"POLICE"}]}"""
                ),
                RadarAppState.SabreIpcLogEntry(
                    timestampMs = 1_700_000_004_000L,
                    direction = RadarAppState.SabreIpcDirection.TX,
                    summary = """FETCH (app.sabre.wzsabre.FETCH) -> app.sabre.wzsabre/.MainBroadcastReceiver | data={"latitude":40.7128,"longitude":-74.006,"radius":16093.44}"""
                )
            )
        )

        composeRule.setContent {
            RadarHudTheme {
                DiagnosticsContent(
                    entries = emptyList(),
                    totalCaptured = 0L,
                    isPaused = false,
                    unidenState = UnidenConnectionState.Disconnected,
                    telemetryStats = TelemetryStats(),
                    isScanningBle = false,
                    r8Muted = false,
                    onNavigateBack = {},
                    onTogglePause = {},
                    onClear = {},
                    onExportText = { "" },
                    onSendMuteTx = {},
                    onSendMarkTx = {},
                    onToggleScanBle = {},
                    sabreIpc = sabreIpc,
                    onTestSabreIpc = { testClicked = true },
                    onClearSabreIpc = { clearClicked = true }
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("diagnostics_hex_stream_list")
            .performScrollToNode(hasTestTag("diagnostics_sabre_ipc_card"))
        composeRule.onNodeWithText("SABRE v1.2 IPC TRACE").assertIsDisplayed()
        composeRule.onNodeWithText("IPC OK").assertIsDisplayed()
        composeRule.onNodeWithTag("diagnostics_sabre_trace_log").assertIsDisplayed()
        composeRule.onNodeWithTag("diagnostics_sabre_test_button").performClick()
        composeRule.onNodeWithTag("diagnostics_sabre_clear_button").performClick()
        composeRule.waitForIdle()

        assertTrue(testClicked)
        assertTrue(clearClicked)
    }
}
