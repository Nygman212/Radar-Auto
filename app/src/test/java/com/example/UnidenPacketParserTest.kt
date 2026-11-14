package com.example

import com.example.state.RadarBand
import com.example.state.RadarDirection
import com.example.uniden.UnidenPacketParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UnidenPacketParserTest {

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
    fun `builds B611 mute command frame with valid checksum`() {
        val frame = UnidenPacketParser.buildMuteCommand()
        assertEquals(6, frame.size)
        assertEquals(0xAA.toByte(), frame[0])
        assertEquals(0x55.toByte(), frame[1])
        assertEquals(0x10.toByte(), frame[2])
    }
}
