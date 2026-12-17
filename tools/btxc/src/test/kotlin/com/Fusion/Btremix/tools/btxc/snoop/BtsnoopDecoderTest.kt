package com.Fusion.Btremix.tools.btxc.snoop

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

internal object SyntheticBtsnoopBuilder {
    fun buildLog(datalink: Int, records: List<RawRecord>): ByteArray {
        val out = ByteArrayOutputStream()
        out.write("btsnoop\u0000".encodeToByteArray())
        out.write(u32Be(1))
        out.write(u32Be(datalink))
        for (rec in records) {
            out.write(u32Be(rec.data.size))
            out.write(u32Be(rec.data.size))
            out.write(u32Be(rec.flags))
            out.write(u32Be(0))
            out.write(i64Be(rec.timestampUs))
            out.write(rec.data)
        }
        return out.toByteArray()
    }

    data class RawRecord(val flags: Int, val timestampUs: Long, val data: ByteArray)

    fun h4Acl(handle: Int, pb: Int, directionTx: Boolean, timestampUs: Long, payload: ByteArray): RawRecord {
        val flags = if (directionTx) 0 else 1
        val hdr = (handle and 0x0FFF) or ((pb and 0x03) shl 12)
        val pkt = ByteArray(1 + 4 + payload.size)
        pkt[0] = 0x02
        pkt[1] = (hdr and 0xFF).toByte()
        pkt[2] = ((hdr ushr 8) and 0xFF).toByte()
        pkt[3] = (payload.size and 0xFF).toByte()
        pkt[4] = ((payload.size ushr 8) and 0xFF).toByte()
        System.arraycopy(payload, 0, pkt, 5, payload.size)
        return RawRecord(flags, timestampUs, pkt)
    }

    fun monitorAcl(handle: Int, pb: Int, directionTx: Boolean, timestampUs: Long, payload: ByteArray): RawRecord {
        val flags = if (directionTx) 0x0004 else 0x0005
        val hdr = (handle and 0x0FFF) or ((pb and 0x03) shl 12)
        val pkt = ByteArray(4 + payload.size)
        pkt[0] = (hdr and 0xFF).toByte()
        pkt[1] = ((hdr ushr 8) and 0xFF).toByte()
        pkt[2] = (payload.size and 0xFF).toByte()
        pkt[3] = ((payload.size ushr 8) and 0xFF).toByte()
        System.arraycopy(payload, 0, pkt, 4, payload.size)
        return RawRecord(flags, timestampUs, pkt)
    }

    fun h4LeConnComplete(handle: Int, macBigEndian: ByteArray, timestampUs: Long): RawRecord {
        val macLe = macBigEndian.reversedArray()
        val evt = byteArrayOf(
            0x04, // H4 EVT
            0x3E, // LE Meta
            19,   // param len
            0x01, // subevent LE Connection Complete
            0x00, // status = 0
            (handle and 0xFF).toByte(),
            ((handle ushr 8) and 0xFF).toByte(),
            0x00, // role
            0x00, // peer addr type
        ) + macLe + ByteArray(7)
        return RawRecord(flags = 3, timestampUs = timestampUs, data = evt)
    }

    fun h4ClassicConnComplete(handle: Int, macBigEndian: ByteArray, timestampUs: Long): RawRecord {
        val macLe = macBigEndian.reversedArray()
        val evt = byteArrayOf(
            0x04, // H4 EVT
            0x03, // Connection Complete
            11,   // param len
            0x00, // status = 0
            (handle and 0xFF).toByte(),
            ((handle ushr 8) and 0xFF).toByte(),
        ) + macLe + byteArrayOf(0x01, 0x00)
        return RawRecord(flags = 3, timestampUs = timestampUs, data = evt)
    }

    fun l2cap(cid: Int, payload: ByteArray): ByteArray {
        val out = ByteArray(4 + payload.size)
        out[0] = (payload.size and 0xFF).toByte()
        out[1] = ((payload.size ushr 8) and 0xFF).toByte()
        out[2] = (cid and 0xFF).toByte()
        out[3] = ((cid ushr 8) and 0xFF).toByte()
        System.arraycopy(payload, 0, out, 4, payload.size)
        return out
    }

    private fun u32Be(v: Int): ByteArray = ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(v).array()
    private fun i64Be(v: Long): ByteArray = ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN).putLong(v).array()
}

class BtsnoopDecoderTest {
    @Test
    fun decodesH4_macFilter_aclReassembly_att_rfcomm_and_leCoc() {
        val targetMac = byteArrayOf(0xAA.toByte(), 0xBB.toByte(), 0xCC.toByte(), 0xDD.toByte(), 0xEE.toByte(), 0x01)
        val otherMac = byteArrayOf(0x11, 0x22, 0x33, 0x44, 0x55, 0x66)

        val t0 = 1_000_000_000L
        // Split ATT write across two ACL fragments on handle 0x0040
        val attWriteL2cap = SyntheticBtsnoopBuilder.l2cap(
            cid = 0x0004,
            payload = byteArrayOf(0x12, 0x12, 0x00, 0xAA.toByte(), 0x55, 0x10, 0x00, 0x00),
        )
        val frag1 = attWriteL2cap.copyOfRange(0, 6)
        val frag2 = attWriteL2cap.copyOfRange(6, attWriteL2cap.size)

        val attNotifyL2cap = SyntheticBtsnoopBuilder.l2cap(
            cid = 0x0004,
            payload = byteArrayOf(0x1B, 0x15, 0x00, 0xAA.toByte(), 0x55, 0x90.toByte(), 0x03, 0x00, 0x50, 0x41, 0x5F),
        )
        val attMtuRsp = SyntheticBtsnoopBuilder.l2cap(
            cid = 0x0004,
            payload = byteArrayOf(0x03, 0xF7.toByte(), 0x00), // MTU = 247
        )

        // Classic signaling on handle 0x000B -> RFCOMM PSM 0x0003, TX scid=0x0041, peer dcid=0x0051
        val sigConnReq = SyntheticBtsnoopBuilder.l2cap(0x0001, byteArrayOf(0x02, 0x01, 0x04, 0x00, 0x03, 0x00, 0x41, 0x00))
        val sigConnRsp = SyntheticBtsnoopBuilder.l2cap(0x0001, byteArrayOf(0x03, 0x01, 0x08, 0x00, 0x51, 0x00, 0x41, 0x00, 0x00, 0x00, 0x00, 0x00))
        // RFCOMM UIH on serverChannel=2 (DLCI=4 => addr=(4<<2)|3=0x13), P/F=1 with 1 credit byte + 3B info + FCS
        val rfcommPayload = byteArrayOf(0xFE.toByte(), 0xDC.toByte(), 0xBA.toByte())
        val rfcommFrame = byteArrayOf(0x13, 0xFF.toByte(), ((rfcommPayload.size shl 1) or 1).toByte(), 0x01) + rfcommPayload + byteArrayOf(0x00)
        val rfcommL2cap = SyntheticBtsnoopBuilder.l2cap(0x0051, rfcommFrame)

        // LE CoC on handle 0x0040 -> PSM 0x0081, scid=0x0042, dcid=0x0062
        val leCocReq = SyntheticBtsnoopBuilder.l2cap(0x0005, byteArrayOf(0x14, 0x02, 0x0A, 0x00, 0x81.toByte(), 0x00, 0x42, 0x00, 0, 1, 0, 1, 4, 0))
        val leCocRsp = SyntheticBtsnoopBuilder.l2cap(0x0005, byteArrayOf(0x15, 0x02, 0x0A, 0x00, 0x62, 0x00, 0, 1, 0, 1, 4, 0, 0, 0))
        val leCocSdu = SyntheticBtsnoopBuilder.l2cap(0x0062, byteArrayOf(0x03, 0x00, 0x01, 0x02, 0x03))

        // Noise packet on other handle 0x0099 that should be filtered out by --mac
        val otherWrite = SyntheticBtsnoopBuilder.l2cap(0x0004, byteArrayOf(0x52, 0x10, 0x00, 0x99.toByte()))

        val rawLog = SyntheticBtsnoopBuilder.buildLog(
            datalink = BtsnoopReader.DATALINK_HCI_UART_H4,
            records = listOf(
                SyntheticBtsnoopBuilder.h4LeConnComplete(0x0040, targetMac, t0),
                SyntheticBtsnoopBuilder.h4ClassicConnComplete(0x000B, targetMac, t0 + 10_000),
                SyntheticBtsnoopBuilder.h4LeConnComplete(0x0099, otherMac, t0 + 20_000),
                SyntheticBtsnoopBuilder.h4Acl(0x0040, 0x00, false, t0 + 30_000, attMtuRsp),
                SyntheticBtsnoopBuilder.h4Acl(0x0040, 0x00, true, t0 + 100_000, frag1),
                SyntheticBtsnoopBuilder.h4Acl(0x0040, 0x01, true, t0 + 110_000, frag2),
                SyntheticBtsnoopBuilder.h4Acl(0x0040, 0x00, false, t0 + 200_000, attNotifyL2cap),
                SyntheticBtsnoopBuilder.h4Acl(0x0099, 0x00, true, t0 + 250_000, otherWrite),
                SyntheticBtsnoopBuilder.h4Acl(0x000B, 0x00, true, t0 + 300_000, sigConnReq),
                SyntheticBtsnoopBuilder.h4Acl(0x000B, 0x00, false, t0 + 310_000, sigConnRsp),
                SyntheticBtsnoopBuilder.h4Acl(0x000B, 0x00, true, t0 + 320_000, rfcommL2cap),
                SyntheticBtsnoopBuilder.h4Acl(0x0040, 0x00, true, t0 + 400_000, leCocReq),
                SyntheticBtsnoopBuilder.h4Acl(0x0040, 0x00, false, t0 + 410_000, leCocRsp),
                SyntheticBtsnoopBuilder.h4Acl(0x0040, 0x00, true, t0 + 420_000, leCocSdu),
            ),
        )

        val packets = BtsnoopReader.read(rawLog)
        val trace = HciL2capDecoder.decode(packets, macFilter = "aa:bb:cc:dd:ee:01")

        assertEquals(4, trace.frames.size)
        assertEquals(247, trace.attMtuByHandle[0x0040])

        assertEquals("att:0x0012", trace.frames[0].channel)
        assertEquals(PacketDirection.TX, trace.frames[0].direction)
        assertArrayEquals(byteArrayOf(0xAA.toByte(), 0x55, 0x10, 0x00, 0x00), trace.frames[0].payload)

        assertEquals("att:0x0015", trace.frames[1].channel)
        assertEquals(PacketDirection.RX, trace.frames[1].direction)
        assertArrayEquals(byteArrayOf(0xAA.toByte(), 0x55, 0x90.toByte(), 0x03, 0x00, 0x50, 0x41, 0x5F), trace.frames[1].payload)

        assertEquals("rfcomm:2", trace.frames[2].channel)
        assertArrayEquals(rfcommPayload, trace.frames[2].payload)

        assertEquals("l2cap:0x0081", trace.frames[3].channel)
        assertArrayEquals(byteArrayOf(0x01, 0x02, 0x03), trace.frames[3].payload)
    }

    @Test
    fun decodesHciMonitor2001_andRejectsCorruptHeader() {
        val attWrite = SyntheticBtsnoopBuilder.l2cap(0x0004, byteArrayOf(0x52, 0x10, 0x00, 0x01, 0x02))
        val rawLog = SyntheticBtsnoopBuilder.buildLog(
            datalink = BtsnoopReader.DATALINK_HCI_MONITOR,
            records = listOf(SyntheticBtsnoopBuilder.monitorAcl(0x0001, 0x00, true, 500_000L, attWrite)),
        )
        val trace = HciL2capDecoder.decode(BtsnoopReader.read(rawLog))
        assertEquals(1, trace.frames.size)
        assertEquals("att:0x0010", trace.frames.single().channel)
        assertArrayEquals(byteArrayOf(0x01, 0x02), trace.frames.single().payload)

        assertThrows(BtsnoopParseException::class.java) {
            BtsnoopReader.read(byteArrayOf(1, 2, 3))
        }
    }
}
