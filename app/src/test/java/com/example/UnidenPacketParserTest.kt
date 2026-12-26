package com.example

import android.content.Context
import android.bluetooth.BluetoothGattCharacteristic
import androidx.test.core.app.ApplicationProvider
import com.example.state.RadarAppState
import com.example.state.RadarBand
import com.example.state.RadarCommand
import com.example.state.RadarDirection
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
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
class UnidenPacketParserTest {

    @After
    fun tearDown() {
        RadarAppState.resetSessionLifecycleForTest()
        RadarAppState.setServiceRunning(false)
        RadarAppState.updateUnidenConnectionState(UnidenConnectionState.Disconnected)
        RadarAppState.clearR8CommandFeedback()
    }

    @Test
    fun `decodes framed Ka 34_712 GHz front alert packet`() {
        // Header 0xAA 0x55, type=0x01, band=0x03 (Ka), bars=0x06, dir=0x01 (Front), flags=0x00, freq=34712 MHz (0x87 0x98)
        val packet = byteArrayOf(
            0xAA.toByte(), 0x55.toByte(),
            0x01, 0x03, 0x06, 0x01, 0x00,
            0x87.toByte(), 0x98.toByte()
        )
        val parsed = UnidenPacketParser.parseAlertPacket(packet)
        assertTrue(parsed is UnidenPacketParser.ParsedR8Packet.Alert)
        val alert = (parsed as UnidenPacketParser.ParsedR8Packet.Alert).alert
        assertEquals(RadarBand.KA, alert.band)
        assertEquals(6, alert.signalBars)
        assertEquals(RadarDirection.FRONT, alert.direction)
        assertEquals(false, alert.isMuted)
        assertEquals(34.712, alert.frequencyGhz ?: 0.0, 0.001)
    }

    @Test
    fun `builds B611 mute and user mark command frames with valid checksum`() {
        val mute = UnidenPacketParser.buildMuteCommand()
        assertEquals(6, mute.size)
        assertEquals(0xAA.toByte(), mute[0])
        assertEquals(0x55.toByte(), mute[1])
        assertEquals(0x10.toByte(), mute[2])

        val mark = UnidenPacketParser.buildUserMarkCommand()
        assertEquals(6, mark.size)
        assertEquals(0x11.toByte(), mark[2])
    }

    @Test
    fun `selectGattPair resolves Uniden B6xx, Nordic UART NUS, and vendor fallback ignoring system GAP services`() {
        val gapUuid = UUID.fromString("00001800-0000-1000-8000-00805f9b34fb")
        val gapChar = UUID.fromString("00002a00-0000-1000-8000-00805f9b34fb")

        // Case 1: B611/B612 takes top priority even when NUS also exists
        val b6xxPair = UnidenPacketParser.selectGattPair(
            listOf(
                UnidenPacketParser.GattCharacteristicDescriptor(
                    serviceUuid = UnidenPacketParser.NUS_SERVICE_UUID,
                    characteristicUuid = UnidenPacketParser.NUS_RX_COMMAND_UUID,
                    properties = BluetoothGattCharacteristic.PROPERTY_WRITE
                ),
                UnidenPacketParser.GattCharacteristicDescriptor(
                    serviceUuid = UnidenPacketParser.UNIDEN_SERVICE_UUID,
                    characteristicUuid = UnidenPacketParser.COMMAND_CHAR_UUID,
                    properties = BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE
                ),
                UnidenPacketParser.GattCharacteristicDescriptor(
                    serviceUuid = UnidenPacketParser.UNIDEN_SERVICE_UUID,
                    characteristicUuid = UnidenPacketParser.NOTIFY_CHAR_UUID,
                    properties = BluetoothGattCharacteristic.PROPERTY_NOTIFY
                )
            )
        )
        assertEquals("Uniden B6xx", b6xxPair.profileLabel)
        assertEquals(UnidenPacketParser.COMMAND_CHAR_UUID, b6xxPair.command?.characteristicUuid)
        assertEquals(UnidenPacketParser.NOTIFY_CHAR_UUID, b6xxPair.notify?.characteristicUuid)

        // Case 2: Nordic UART (R8w / R4 Nordic bridge)
        val nusPair = UnidenPacketParser.selectGattPair(
            listOf(
                UnidenPacketParser.GattCharacteristicDescriptor(
                    serviceUuid = gapUuid,
                    characteristicUuid = gapChar,
                    properties = BluetoothGattCharacteristic.PROPERTY_WRITE
                ),
                UnidenPacketParser.GattCharacteristicDescriptor(
                    serviceUuid = UnidenPacketParser.NUS_SERVICE_UUID,
                    characteristicUuid = UnidenPacketParser.NUS_RX_COMMAND_UUID,
                    properties = BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE
                ),
                UnidenPacketParser.GattCharacteristicDescriptor(
                    serviceUuid = UnidenPacketParser.NUS_SERVICE_UUID,
                    characteristicUuid = UnidenPacketParser.NUS_TX_NOTIFY_UUID,
                    properties = BluetoothGattCharacteristic.PROPERTY_NOTIFY
                )
            )
        )
        assertEquals("Nordic UART (NUS)", nusPair.profileLabel)
        assertEquals(UnidenPacketParser.NUS_RX_COMMAND_UUID, nusPair.command?.characteristicUuid)
        assertEquals(UnidenPacketParser.NUS_TX_NOTIFY_UUID, nusPair.notify?.characteristicUuid)

        // Case 3: Custom vendor GATT (ignores standard 0x1800 service)
        val customSvc = UUID.fromString("12345678-0000-1000-8000-00805f9b34fb")
        val customWrite = UUID.fromString("12345679-0000-1000-8000-00805f9b34fb")
        val customNotify = UUID.fromString("1234567a-0000-1000-8000-00805f9b34fb")
        val vendorPair = UnidenPacketParser.selectGattPair(
            listOf(
                UnidenPacketParser.GattCharacteristicDescriptor(
                    serviceUuid = gapUuid,
                    characteristicUuid = gapChar,
                    properties = BluetoothGattCharacteristic.PROPERTY_WRITE
                ),
                UnidenPacketParser.GattCharacteristicDescriptor(
                    serviceUuid = customSvc,
                    characteristicUuid = customWrite,
                    properties = BluetoothGattCharacteristic.PROPERTY_WRITE
                ),
                UnidenPacketParser.GattCharacteristicDescriptor(
                    serviceUuid = customSvc,
                    characteristicUuid = customNotify,
                    properties = BluetoothGattCharacteristic.PROPERTY_INDICATE
                )
            )
        )
        assertEquals("Custom Vendor GATT", vendorPair.profileLabel)
        assertEquals(customWrite, vendorPair.command?.characteristicUuid)
        assertEquals(customNotify, vendorPair.notify?.characteristicUuid)
    }

    @Test
    fun `preferredWriteType respects characteristic write properties`() {
        assertEquals(
            BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT,
            UnidenPacketParser.preferredWriteType(BluetoothGattCharacteristic.PROPERTY_WRITE)
        )
        assertEquals(
            BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE,
            UnidenPacketParser.preferredWriteType(BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE)
        )
    }

    @Test
    fun `sendR8Mute and sendR8UserMark report hardware delivery truth and trigger auto-connect when unlinked`() {
        val collectorScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val dispatched = mutableListOf<RadarCommand>()
        val collectJob = collectorScope.launch {
            RadarAppState.commands.collect { dispatched.add(it) }
        }
        try {
            RadarAppState.setServiceRunning(true)
            RadarAppState.setCommandCollectorAttached(true)
            RadarAppState.updateUnidenConnectionState(UnidenConnectionState.Disconnected)

            val disconnectedMute = RadarAppState.sendR8Mute()
            assertFalse(disconnectedMute.deliveredToHardware)
            assertTrue(dispatched.any { it is RadarCommand.AutoConnectR8 })
            assertNotNull(RadarAppState.lastR8CommandFeedback.value)

            val disconnectedMark = RadarAppState.sendR8UserMark()
            assertFalse(disconnectedMark.deliveredToHardware)

            RadarAppState.updateUnidenConnectionState(
                UnidenConnectionState.Connected("Uniden R8", "AA:BB:CC:DD:EE:FF")
            )
            RadarAppState.setR8Muted(muted = false, dispatchHardwareCommand = false)

            val connectedMute = RadarAppState.sendR8Mute()
            assertTrue(connectedMute.deliveredToHardware)
            assertTrue(dispatched.any { it is RadarCommand.MuteR8 })

            val connectedMark = RadarAppState.sendR8UserMark()
            assertTrue(connectedMark.deliveredToHardware)
            assertTrue(dispatched.any { it is RadarCommand.UserMarkR8 })
        } finally {
            RadarAppState.setCommandCollectorAttached(false)
            collectJob.cancel()
            collectorScope.cancel()
        }
    }

    @Test
    fun `bleManager streams real-time R8 alert and heartbeat telemetry including promoted vendor characteristics`() {
        BlePacketLogger.clear()
        val context = ApplicationProvider.getApplicationContext<Context>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val receivedAlerts = mutableListOf<UnidenAlert?>()
        val muteStates = mutableListOf<Boolean>()
        val manager = UnidenR8BleManager(
            context = context,
            scope = scope,
            onAlertReceived = { receivedAlerts.add(it) },
            onMuteStateUpdated = { muteStates.add(it) }
        )

        // Framed Ka 34.712 GHz alert on secondary custom vendor notify UUID (auto-promoted on 0xAA 0x55 header)
        val customVendorUuid = UUID.fromString("0000fff1-0000-1000-8000-00805f9b34fb")
        val vendorChar = BluetoothGattCharacteristic(
            customVendorUuid,
            BluetoothGattCharacteristic.PROPERTY_NOTIFY,
            0
        )
        val kaFrame = byteArrayOf(
            0xAA.toByte(), 0x55.toByte(),
            0x01, 0x03, 0x07, 0x03, 0x01, // Ka, 7 bars, Rear, Muted=true
            0x87.toByte(), 0x98.toByte()    // 34.712 GHz
        )
        manager.handleNotificationBytes(null, vendorChar, kaFrame)

        assertEquals(1, receivedAlerts.size)
        val alert = receivedAlerts.last()
        assertNotNull(alert)
        assertEquals(RadarBand.KA, alert!!.band)
        assertEquals(7, alert.signalBars)
        assertEquals(RadarDirection.REAR, alert.direction)
        assertTrue(alert.isMuted)
        assertTrue(muteStates.last())
        assertTrue(RadarAppState.telemetryStats.value.packetsReceived >= 1L)
        assertTrue(
            BlePacketLogger.entries.value.any {
                it.direction == BlePacketDirection.RX_NOTIFY && it.isParserMatch
            }
        )

        // Heartbeat clears active alert while updating mute status
        val b612Char = BluetoothGattCharacteristic(
            UnidenPacketParser.NOTIFY_CHAR_UUID,
            BluetoothGattCharacteristic.PROPERTY_NOTIFY,
            0
        )
        val heartbeat = byteArrayOf(0xAA.toByte(), 0x55.toByte(), 0x00, 0x00, 0x00, 0x00, 0x00)
        manager.handleNotificationBytes(null, b612Char, heartbeat)
        assertNull(receivedAlerts.last())
        assertFalse(muteStates.last())
        BlePacketLogger.clear()
    }
}
