package com.Fusion.Btremix.ui.explorer

import java.util.UUID
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BlePayloadCodecTest {
    @Test
    fun format_decodesMultipleRepresentations() {
        val bytes = byteArrayOf(0x34, 0x12, 0x41, 0x42)

        assertEquals("34 12 41 42", BlePayloadCodec.format(bytes, PayloadFormat.HEX))
        assertEquals("4·AB", BlePayloadCodec.format(bytes, PayloadFormat.UTF8))
        assertEquals("52, 18, 65, 66", BlePayloadCodec.format(bytes, PayloadFormat.UINT8))
        assertEquals("4660", BlePayloadCodec.format(bytes, PayloadFormat.INT16_LE))
        assertEquals("4660 (0x1234)", BlePayloadCodec.format(bytes, PayloadFormat.UINT16_LE))
        assertEquals("13330 (0x3412)", BlePayloadCodec.format(bytes, PayloadFormat.UINT16_BE))
    }

    @Test
    fun smartSummary_recognizesBatteryAndDeviceName() {
        val batteryChar = UUID.fromString("00002a19-0000-1000-8000-00805f9b34fb")
        val nameChar = UUID.fromString("00002a00-0000-1000-8000-00805f9b34fb")

        assertEquals("电量 78%", BlePayloadCodec.smartSummary(batteryChar, byteArrayOf(78)))
        assertEquals("MyBuds", BlePayloadCodec.smartSummary(nameChar, "MyBuds".toByteArray()))
    }

    @Test
    fun parseWriteInput_handlesAllFormatsAndRejectsInvalid() {
        assertArrayEquals(
            byteArrayOf(0x01, 0xA0.toByte(), 0xFF.toByte()),
            BlePayloadCodec.parseWriteInput("01 A0 FF", WriteInputFormat.HEX).getOrThrow(),
        )
        assertArrayEquals(
            byteArrayOf(0x01, 0xA0.toByte(), 0xFF.toByte()),
            BlePayloadCodec.parseWriteInput("01a0ff", WriteInputFormat.HEX).getOrThrow(),
        )
        assertArrayEquals(
            byteArrayOf(0x48, 0x69),
            BlePayloadCodec.parseWriteInput("Hi", WriteInputFormat.UTF8).getOrThrow(),
        )
        assertArrayEquals(
            byteArrayOf(1, 200.toByte()),
            BlePayloadCodec.parseWriteInput("1, 200", WriteInputFormat.UINT8).getOrThrow(),
        )
        assertArrayEquals(
            byteArrayOf(0x00, 0x04),
            BlePayloadCodec.parseWriteInput("1024", WriteInputFormat.UINT16_LE).getOrThrow(),
        )
        assertArrayEquals(
            byteArrayOf(0x04, 0x00),
            BlePayloadCodec.parseWriteInput("1024", WriteInputFormat.UINT16_BE).getOrThrow(),
        )
        assertTrue(BlePayloadCodec.parseWriteInput("ZZ", WriteInputFormat.HEX).isFailure)
        assertTrue(BlePayloadCodec.parseWriteInput("300", WriteInputFormat.UINT8).isFailure)
    }

    @Test
    fun diffByteIndices_highlightsChangedPositions() {
        val prev = byteArrayOf(0x01, 0x02, 0x03)
        val curr = byteArrayOf(0x01, 0x09, 0x03, 0x04)

        assertEquals(setOf(1, 3), BlePayloadCodec.diffByteIndices(prev, curr))
        assertTrue(BlePayloadCodec.diffByteIndices(null, curr).isEmpty())
    }
}
