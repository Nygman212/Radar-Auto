package com.example

import com.example.uniden.BlePacketDirection
import com.example.uniden.BlePacketLogger
import com.example.uniden.UnidenPacketParser
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.UUID

class BlePacketLoggerTest {

    @Before
    fun setUp() {
        BlePacketLogger.clear()
        BlePacketLogger.setPaused(false)
    }

    @After
    fun tearDown() {
        BlePacketLogger.clear()
        BlePacketLogger.setPaused(false)
    }

    @Test
    fun `formatHex and formatAsciiPreview render uppercase hex and printable ASCII`() {
        val raw = byteArrayOf(0xAA.toByte(), 0x55, 0x10, 0x4B, 0x61, 0x00)
        assertEquals("AA 55 10 4B 61 00", BlePacketLogger.formatHex(raw))
        assertEquals("..Ka.".length + 1, BlePacketLogger.formatAsciiPreview(raw).length)
        assertEquals("...Ka.", BlePacketLogger.formatAsciiPreview(raw))
        assertEquals("<empty>", BlePacketLogger.formatHex(ByteArray(0)))
        assertEquals("B612", BlePacketLogger.shortUuid(UnidenPacketParser.NOTIFY_CHAR_UUID))
    }

    @Test
    fun `logPacket captures unmapped and TX frames, honors pause, and caps buffer at 250`() {
        val vendorUuid = UUID.fromString("0000ffe9-0000-1000-8000-00805f9b34fb")
        BlePacketLogger.logPacket(
            direction = BlePacketDirection.RX_NOTIFY,
            characteristicUuid = vendorUuid,
            bytes = byteArrayOf(0x01, 0x02, 0x7F.toByte()),
            parseSummary = "Unmapped UUID (missed by active filter)",
            isParserMatch = false,
            timestampMs = 1_700_000_000_000L
        )
        BlePacketLogger.logPacket(
            direction = BlePacketDirection.TX_WRITE,
            characteristicUuid = UnidenPacketParser.COMMAND_CHAR_UUID,
            bytes = UnidenPacketParser.buildMuteCommand(),
            parseSummary = "CMD writeType=DEFAULT queued",
            isParserMatch = true,
            timestampMs = 1_700_000_000_500L
        )

        val entries = BlePacketLogger.entries.value
        assertEquals(2, entries.size)
        assertEquals(2L, BlePacketLogger.totalPacketsCaptured.value)
        // Newest entry is prepended first
        assertEquals(BlePacketDirection.TX_WRITE, entries[0].direction)
        assertEquals("B611", entries[0].characteristicUuid)
        assertTrue(entries[0].hexBytes.startsWith("AA 55 10"))
        assertFalse(entries[1].isParserMatch)
        assertEquals("FFE9", entries[1].characteristicUuid)
        assertEquals("01 02 7F", entries[1].hexBytes)

        val report = BlePacketLogger.exportTextReport()
        assertTrue(report.contains("FFE9 (3B) | 01 02 7F"))
        assertTrue(report.contains("B611 (6B) | AA 55 10"))

        BlePacketLogger.setPaused(true)
        BlePacketLogger.logPacket(
            direction = BlePacketDirection.RX_NOTIFY,
            characteristicUuid = UnidenPacketParser.NOTIFY_CHAR_UUID,
            bytes = byteArrayOf(0xAA.toByte(), 0x55, 0x00, 0x00, 0x00, 0x00),
            parseSummary = "Paused frame",
            isParserMatch = true
        )
        assertEquals(2, BlePacketLogger.entries.value.size)
        assertEquals(3L, BlePacketLogger.totalPacketsCaptured.value)

        BlePacketLogger.setPaused(false)
        for (i in 1..260) {
            BlePacketLogger.logPacket(
                direction = BlePacketDirection.RX_NOTIFY,
                characteristicUuid = UnidenPacketParser.NOTIFY_CHAR_UUID,
                bytes = byteArrayOf(i.toByte()),
                parseSummary = "Frame #$i",
                isParserMatch = true
            )
        }
        assertEquals(250, BlePacketLogger.entries.value.size)

        BlePacketLogger.clear()
        assertTrue(BlePacketLogger.entries.value.isEmpty())
        assertEquals(0L, BlePacketLogger.totalPacketsCaptured.value)
    }
}
