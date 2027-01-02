package com.Fusion.Btremix.driver

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DriverWireTest {

    @Test
    fun eventWire_roundTripsAllKindsAndRawBinaryBytes() {
        val raw = byteArrayOf(0x00, 0x01, 0x7F, 0x80.toByte(), 0xFE.toByte(), 0xFF.toByte())
        val event = DriverBinaryEvent(
            kind = DriverEventKind.BYTES,
            channel = "default",
            states = mapOf(
                "b" to DriverWireValue.Bool(true),
                "i" to DriverWireValue.Int32(-7),
                "l" to DriverWireValue.Int64(1234567890123L),
                "d" to DriverWireValue.Float64(2.5),
                "s" to DriverWireValue.Text("降噪"),
                "y" to DriverWireValue.Bytes(raw),
            ),
            payload = raw,
        )
        val encoded = DriverEventWire.encode(event)
        assertTrue(DriverEventWire.isEncoded(encoded))
        assertFalse(DriverEventWire.isEncoded("""{"kind":"bytes"}""".encodeToByteArray()))
        val decoded = DriverEventWire.decode(encoded)
        assertEquals(event, decoded)
        assertArrayEquals(raw, decoded.payload)

        for (kind in DriverEventKind.entries) {
            val simple = DriverBinaryEvent(kind = kind, channel = "ch", id = "id", token = "tok", text = "txt", timerId = 9)
            assertEquals(simple, DriverEventWire.decode(DriverEventWire.encode(simple)))
        }
    }

    @Test(expected = IllegalArgumentException::class)
    fun eventWire_rejectsTruncatedPayload() {
        val encoded = DriverEventWire.encode(DriverBinaryEvent(DriverEventKind.BYTES, channel = "d", payload = byteArrayOf(1, 2, 3)))
        DriverEventWire.decode(encoded.copyOf(encoded.size - 1))
    }

    @Test
    fun commandWire_roundTripsRawBinaryAndTextCommands() {
        val raw = byteArrayOf(0x00, 0xAA.toByte(), 0x55, 0xFF.toByte())
        val cmds = listOf(
            DriverCommand(Operation.SEND, key = "default", rawBytes = raw),
            DriverCommand(Operation.SET, key = "rawState", type = "bytes", rawBytes = byteArrayOf()),
            DriverCommand(Operation.SET, key = "battery", textValue = "88", type = "number"),
            DriverCommand(Operation.READY),
        )
        val encoded = DriverCommandWire.encode(cmds)
        val decoded = DriverCommandWire.decode(encoded)
        assertEquals(cmds, decoded)
        assertArrayEquals(raw, decoded[0].payloadBytes())
        assertEquals("00aa55ff", decoded[0].value)
        assertEquals(0, decoded[1].payloadBytes().size)
        assertEquals("88", decoded[2].value)
    }

    @Test(expected = IllegalArgumentException::class)
    fun commandWire_rejectsOversizedSendPayload() {
        DriverCommandWire.encode(listOf(DriverCommand(Operation.SEND, key = "d", rawBytes = ByteArray(DriverLimits.SEND_BYTES + 1))))
    }

    @Test(expected = IllegalArgumentException::class)
    fun commandWire_rejectsTruncatedBuffer() {
        val encoded = DriverCommandWire.encode(listOf(DriverCommand(Operation.SEND, key = "d", rawBytes = byteArrayOf(1, 2, 3))))
        DriverCommandWire.decode(encoded.copyOf(encoded.size - 2))
    }
}
