package com.Fusion.Btremix.protocol.api

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class TlvScannerTest {
    @Test
    fun tlv_bigAndLittleEndianWidths_roundTripAndScan() {
        val spec = TlvLayoutSpec(
            order = TlvOrder.TLV,
            tagWidth = 2,
            tagOrder = Endianness.BIG,
            lengthWidth = 2,
            lengthOrder = Endianness.LITTLE,
            lengthScope = TlvLengthScope.VALUE_ONLY,
            offset = 2,
        )
        val scanner = TlvScanner(spec)
        val entries = linkedMapOf(
            0x0102 to byteArrayOf(0xAA.toByte(), 0xBB.toByte()),
            0x0304 to byteArrayOf(0x01, 0x02, 0x03),
        )
        val encoded = scanner.encode(entries)
        // offset=2 (2 zero bytes) + tag(2 BE) + len(2 LE) + 2 + tag(2 BE) + len(2 LE) + 3 = 15
        assertEquals(15, encoded.size)
        assertEquals(0x01, encoded[2].toInt() and 0xff)
        assertEquals(0x02, encoded[3].toInt() and 0xff)
        assertEquals(0x02, encoded[4].toInt() and 0xff)
        assertEquals(0x00, encoded[5].toInt() and 0xff)

        val decoded = scanner.scan(encoded)
        assertEquals(setOf(0x0102, 0x0304), decoded.keys)
        assertArrayEquals(byteArrayOf(0xAA.toByte(), 0xBB.toByte()), decoded[0x0102])
        assertArrayEquals(byteArrayOf(0x01, 0x02, 0x03), decoded[0x0304])
    }

    @Test
    fun ltv_typeAndValueScope_toleratesUnknownAndOutOfOrderTags() {
        // Xiaomi RCSP style: [length = 1(tag) + value.size][tag][value...]
        val spec = TlvLayoutSpec(
            order = TlvOrder.LTV,
            tagWidth = 1,
            lengthWidth = 1,
            lengthScope = TlvLengthScope.TYPE_AND_VALUE,
            offset = 0,
        )
        val scanner = TlvScanner(spec)
        val frame = scanner.encode(
            linkedMapOf(
                0x19 to byteArrayOf(0x42), // unknown extra tag before target
                0x07 to byteArrayOf(80, 75, 100), // battery L/R/C
            ),
        )
        val scanned = scanner.scan(frame)
        assertArrayEquals(byteArrayOf(80, 75, 100), scanned[0x07])
        assertArrayEquals(byteArrayOf(0x42), scanned[0x19])
    }

    @Test
    fun entireRecordScope_andScanAll_preservesRepeatedTags() {
        val spec = TlvLayoutSpec(
            order = TlvOrder.TLV,
            tagWidth = 1,
            lengthWidth = 1,
            lengthScope = TlvLengthScope.ENTIRE_RECORD,
        )
        val scanner = TlvScanner(spec)
        // tag=1, len=4 (1+1+2), val=[0x0A, 0x0B]; tag=1, len=3 (1+1+1), val=[0x0C]
        val raw = byteArrayOf(0x01, 0x04, 0x0A, 0x0B, 0x01, 0x03, 0x0C)
        val all = scanner.scanAll(raw)
        assertEquals(2, all[0x01]?.size)
        assertArrayEquals(byteArrayOf(0x0A, 0x0B), all[0x01]!![0])
        assertArrayEquals(byteArrayOf(0x0C), all[0x01]!![1])
        assertArrayEquals(byteArrayOf(0x0C), scanner.scan(raw)[0x01])
    }

    @Test
    fun truncatedTail_stopsCleanlyWhenAllowedAndThrowsWhenDisallowed() {
        val truncated = byteArrayOf(0x01, 0x02, 0xAA.toByte(), 0xBB.toByte(), 0x02, 0x05, 0xFF.toByte())
        val lenient = TlvScanner(TlvLayoutSpec(allowTrailingPadding = true))
        val scanned = lenient.scan(truncated)
        assertEquals(1, scanned.size)
        assertArrayEquals(byteArrayOf(0xAA.toByte(), 0xBB.toByte()), scanned[0x01])

        val strict = TlvScanner(TlvLayoutSpec(allowTrailingPadding = false))
        assertThrows(IllegalArgumentException::class.java) {
            strict.scan(truncated)
        }
    }

    @Test
    fun protocolPrimitives_tlvMapAndAllowTrailingBytes() {
        val batterySchema = MessageSchema(
            fields = listOf(
                Field("left", ProtocolPrimitives.uint8),
                Field("right", ProtocolPrimitives.uint8),
            ),
            allowTrailingBytes = true,
        )
        val layout = TlvLayoutSpec(order = TlvOrder.LTV, lengthScope = TlvLengthScope.TYPE_AND_VALUE)
        val outerSchema = MessageSchema(
            fields = listOf(
                Field("op", ProtocolPrimitives.uint8),
                Field("tlvs", ProtocolPrimitives.tlvMap(layout, mapOf(0x07 to batterySchema))),
            ),
            allowTrailingBytes = true,
        )
        val codec = MessageCodec(outerSchema)
        val encoded = codec.encode(
            Message.of(
                "op" to 0x02,
                "tlvs" to linkedMapOf(
                    0x07 to Message.of("left" to 85, "right" to 90),
                    0x09 to byteArrayOf(0x01, 0x02),
                ),
            ),
        )
        val decoded = codec.decode(encoded)
        assertEquals(0x02, decoded.asMap()["op"])
        @Suppress("UNCHECKED_CAST")
        val tlvs = decoded.asMap()["tlvs"] as Map<Int, Any>
        val batteryMsg = tlvs[0x07] as Message
        assertEquals(85, batteryMsg.asMap()["left"])
        assertEquals(90, batteryMsg.asMap()["right"])
        assertTrue(tlvs[0x09] is ByteArray)
        assertArrayEquals(byteArrayOf(0x01, 0x02), tlvs[0x09] as ByteArray)
    }
}
