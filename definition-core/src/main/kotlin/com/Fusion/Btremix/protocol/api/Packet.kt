package com.Fusion.Btremix.protocol.api

data class Packet(
    val command: Int,
    val sequence: Int? = null,
    val payload: ByteArray = byteArrayOf(),
    val headers: Map<String, Int> = emptyMap(),
    val layoutId: String? = null,
    val channel: String = "default",
) {
    init {
        require(command in 0..MAX_COMMAND) { "Command must fit in 24 bits" }
        require(sequence == null || sequence in 0..0xffff) { "Sequence must fit in UInt16" }
    }

    fun copyPayload(): ByteArray = payload.clone()

    override fun equals(other: Any?): Boolean = other is Packet &&
        command == other.command &&
        sequence == other.sequence &&
        payload.contentEquals(other.payload) &&
        headers == other.headers &&
        layoutId == other.layoutId &&
        channel == other.channel

    override fun hashCode(): Int {
        var result = command
        result = 31 * result + (sequence ?: 0)
        result = 31 * result + payload.contentHashCode()
        result = 31 * result + headers.hashCode()
        result = 31 * result + (layoutId?.hashCode() ?: 0)
        result = 31 * result + channel.hashCode()
        return result
    }
}

interface PacketEncoder {
    fun encode(packet: Packet): ByteArray
}

interface PacketDecoder {
    fun decode(bytes: ByteArray): Packet
}

/** A codec that can both encode and decode packets. */
interface PacketCodec : PacketEncoder, PacketDecoder

const val MAX_COMMAND: Int = 0xffffff

/** Simple wire format: command, optional sequence, then payload. */
class SimplePacketCodec(private val includesSequence: Boolean = true) : PacketCodec {
    override fun encode(packet: Packet): ByteArray {
        require(packet.command in 0..0xff) { "Simple packet command must fit in UInt8" }
        if (includesSequence) require(packet.sequence != null) { "Packet sequence is required" }
        val output = ByteArray(1 + (if (includesSequence) 1 else 0) + packet.payload.size)
        output[0] = packet.command.toByte()
        var offset = 1
        if (includesSequence) output[offset++] = packet.sequence!!.toByte()
        packet.payload.copyInto(output, offset)
        return output
    }

    override fun decode(bytes: ByteArray): Packet {
        val headerSize = 1 + (if (includesSequence) 1 else 0)
        require(bytes.size >= headerSize) { "Packet is shorter than its header" }
        var offset = 1
        val sequence = if (includesSequence) bytes[offset++].toInt() and 0xff else null
        return Packet(bytes[0].toInt() and 0xff, sequence, bytes.copyOfRange(offset, bytes.size))
    }
}
