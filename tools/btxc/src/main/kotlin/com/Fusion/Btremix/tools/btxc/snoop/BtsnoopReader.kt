package com.Fusion.Btremix.tools.btxc.snoop

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.Path

enum class PacketDirection {
    TX,
    RX,
}

enum class HciPacketType {
    CMD,
    ACL,
    SCO,
    EVT,
    OTHER,
}

data class BtsnoopPacket(
    val frameIndex: Int,
    val timestampSec: Double,
    val direction: PacketDirection,
    val hciType: HciPacketType,
    val payload: ByteArray,
)

class BtsnoopParseException(message: String) : IllegalArgumentException(message)

/**
 * Pure-JVM RFC 1761 BTSnoop v1 reader supporting Datalink 1002 (HCI UART H4) and 2001 (HCI Monitor).
 */
object BtsnoopReader {
    private val MAGIC = "btsnoop\u0000".encodeToByteArray()
    private const val HEADER_BYTES = 16
    private const val RECORD_HEADER_BYTES = 24
    const val DATALINK_HCI_UART_H4 = 1002
    const val DATALINK_HCI_MONITOR = 2001

    fun read(path: Path): List<BtsnoopPacket> = read(Files.readAllBytes(path))

    fun read(bytes: ByteArray): List<BtsnoopPacket> {
        if (bytes.size < HEADER_BYTES) {
            throw BtsnoopParseException("BTSnoop file too short (${bytes.size} bytes, expected >= $HEADER_BYTES)")
        }
        val header = ByteBuffer.wrap(bytes, 0, HEADER_BYTES).order(ByteOrder.BIG_ENDIAN)
        val magic = ByteArray(8).also { header.get(it) }
        if (!magic.contentEquals(MAGIC)) {
            throw BtsnoopParseException("Invalid BTSnoop magic header")
        }
        val version = header.getInt()
        if (version != 1) {
            throw BtsnoopParseException("Unsupported BTSnoop version $version (expected 1)")
        }
        val datalink = header.getInt()
        if (datalink != DATALINK_HCI_UART_H4 && datalink != DATALINK_HCI_MONITOR) {
            throw BtsnoopParseException("Unsupported BTSnoop datalink $datalink (expected 1002 or 2001)")
        }

        val packets = mutableListOf<BtsnoopPacket>()
        var offset = HEADER_BYTES
        var frameIndex = 0
        var firstTimestampUs: Long? = null

        while (offset < bytes.size) {
            if (offset + RECORD_HEADER_BYTES > bytes.size) {
                throw BtsnoopParseException("Truncated BTSnoop record header at offset $offset")
            }
            val rec = ByteBuffer.wrap(bytes, offset, RECORD_HEADER_BYTES).order(ByteOrder.BIG_ENDIAN)
            val originalLen = rec.getInt().toLong() and 0xFFFF_FFFFL
            val includedLen = rec.getInt().toLong() and 0xFFFF_FFFFL
            val flags = rec.getInt().toLong() and 0xFFFF_FFFFL
            rec.getInt() // cumulative drops
            val timestampUs = rec.getLong()
            offset += RECORD_HEADER_BYTES

            if (includedLen > Int.MAX_VALUE || offset + includedLen.toInt() > bytes.size) {
                throw BtsnoopParseException(
                    "Truncated BTSnoop record payload at offset $offset (expected $includedLen bytes, remaining ${bytes.size - offset})",
                )
            }
            val len = includedLen.toInt()
            val raw = bytes.copyOfRange(offset, offset + len)
            offset += len
            frameIndex++

            val baseTs = firstTimestampUs ?: timestampUs.also { firstTimestampUs = it }
            val timestampSec = (timestampUs - baseTs) / 1_000_000.0

            val decoded = when (datalink) {
                DATALINK_HCI_UART_H4 -> decodeH4(raw, flags, originalLen)
                DATALINK_HCI_MONITOR -> decodeMonitor(raw, flags)
                else -> null
            } ?: continue

            packets += BtsnoopPacket(
                frameIndex = frameIndex,
                timestampSec = timestampSec,
                direction = decoded.first,
                hciType = decoded.second,
                payload = decoded.third,
            )
        }
        return packets
    }

    private fun decodeH4(
        raw: ByteArray,
        flags: Long,
        @Suppress("UNUSED_PARAMETER") originalLen: Long,
    ): Triple<PacketDirection, HciPacketType, ByteArray>? {
        if (raw.isEmpty()) return null
        val direction = if ((flags and 0x01L) == 0L) PacketDirection.TX else PacketDirection.RX
        val type = when (raw[0].toInt() and 0xFF) {
            0x01 -> HciPacketType.CMD
            0x02 -> HciPacketType.ACL
            0x03 -> HciPacketType.SCO
            0x04 -> HciPacketType.EVT
            else -> HciPacketType.OTHER
        }
        return Triple(direction, type, raw.copyOfRange(1, raw.size))
    }

    private fun decodeMonitor(
        raw: ByteArray,
        flags: Long,
    ): Triple<PacketDirection, HciPacketType, ByteArray>? {
        val opcode = (flags and 0xFFFFL).toInt()
        return when (opcode) {
            0x0002 -> Triple(PacketDirection.TX, HciPacketType.CMD, raw)
            0x0003 -> Triple(PacketDirection.RX, HciPacketType.EVT, raw)
            0x0004 -> Triple(PacketDirection.TX, HciPacketType.ACL, raw)
            0x0005 -> Triple(PacketDirection.RX, HciPacketType.ACL, raw)
            0x0006 -> Triple(PacketDirection.TX, HciPacketType.SCO, raw)
            0x0007 -> Triple(PacketDirection.RX, HciPacketType.SCO, raw)
            else -> null
        }
    }
}
