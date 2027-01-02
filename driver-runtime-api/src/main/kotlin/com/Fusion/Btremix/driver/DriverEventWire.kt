package com.Fusion.Btremix.driver

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

enum class DriverEventKind(val code: Int) {
    CONNECT(1),
    DISCONNECT(2),
    BYTES(3),
    TIMER(4),
    ACTION(5),
    ;

    companion object {
        fun fromCode(code: Int): DriverEventKind =
            entries.firstOrNull { it.code == code }
                ?: throw IllegalArgumentException("Unknown DriverEventKind code: $code")
    }
}

sealed interface DriverWireValue {
    data class Bool(val value: Boolean) : DriverWireValue
    data class Int32(val value: Int) : DriverWireValue
    data class Int64(val value: Long) : DriverWireValue
    data class Float64(val value: Double) : DriverWireValue
    data class Text(val value: String) : DriverWireValue
    data class Bytes(val value: ByteArray) : DriverWireValue {
        override fun equals(other: Any?): Boolean = other is Bytes && value.contentEquals(other.value)
        override fun hashCode(): Int = value.contentHashCode()
    }
}

data class DriverBinaryEvent(
    val kind: DriverEventKind,
    val channel: String = "",
    val id: String = "",
    val token: String = "",
    val text: String = "",
    val timerId: Int = 0,
    val states: Map<String, DriverWireValue> = emptyMap(),
    val params: Map<String, DriverWireValue> = emptyMap(),
    val payload: ByteArray = ByteArray(0),
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is DriverBinaryEvent) return false
        return kind == other.kind &&
            channel == other.channel &&
            id == other.id &&
            token == other.token &&
            text == other.text &&
            timerId == other.timerId &&
            states == other.states &&
            params == other.params &&
            payload.contentEquals(other.payload)
    }

    override fun hashCode(): Int {
        var result = kind.hashCode()
        result = 31 * result + channel.hashCode()
        result = 31 * result + id.hashCode()
        result = 31 * result + token.hashCode()
        result = 31 * result + text.hashCode()
        result = 31 * result + timerId
        result = 31 * result + states.hashCode()
        result = 31 * result + params.hashCode()
        result = 31 * result + payload.contentHashCode()
        return result
    }
}

/** Compact Big-Endian binary event codec (`BTEV`) carrying raw bytes with zero hex expansion. */
object DriverEventWire {
    private val MAGIC = byteArrayOf('B'.code.toByte(), 'T'.code.toByte(), 'E'.code.toByte(), 'V'.code.toByte())
    const val VERSION: Int = 1

    private const val TAG_BOOL = 1
    private const val TAG_INT32 = 2
    private const val TAG_INT64 = 3
    private const val TAG_FLOAT64 = 4
    private const val TAG_TEXT = 5
    private const val TAG_BYTES = 6

    fun isEncoded(data: ByteArray): Boolean =
        data.size >= MAGIC.size &&
            data[0] == MAGIC[0] &&
            data[1] == MAGIC[1] &&
            data[2] == MAGIC[2] &&
            data[3] == MAGIC[3]

    fun encode(event: DriverBinaryEvent): ByteArray {
        val outBytes = ByteArrayOutputStream()
        DataOutputStream(outBytes).use { out ->
            out.write(MAGIC)
            out.writeByte(VERSION)
            out.writeByte(event.kind.code)
            writeShortString(out, event.channel)
            writeShortString(out, event.id)
            writeShortString(out, event.token)
            writeShortString(out, event.text)
            out.writeInt(event.timerId)
            writeMap(out, event.states)
            writeMap(out, event.params)
            out.writeInt(event.payload.size)
            out.write(event.payload)
        }
        return outBytes.toByteArray().also {
            require(it.size <= DriverLimits.MESSAGE_BYTES) {
                "Encoded driver event exceeds ${DriverLimits.MESSAGE_BYTES} bytes"
            }
        }
    }

    fun decode(data: ByteArray): DriverBinaryEvent {
        require(data.size >= 10) { "Driver event too short: ${data.size}" }
        require(data.size <= DriverLimits.MESSAGE_BYTES) { "Driver event exceeds ${DriverLimits.MESSAGE_BYTES} bytes" }
        val buf = ByteBuffer.wrap(data).order(ByteOrder.BIG_ENDIAN)
        require(isEncoded(data)) { "Invalid driver event magic" }
        buf.position(MAGIC.size)
        val version = buf.get().toInt() and 0xFF
        require(version == VERSION) { "Unsupported driver event version: $version" }
        val kind = DriverEventKind.fromCode(buf.get().toInt() and 0xFF)
        val channel = readShortString(buf)
        val id = readShortString(buf)
        val token = readShortString(buf)
        val text = readShortString(buf)
        require(buf.remaining() >= 4) { "Truncated timerId" }
        val timerId = buf.int
        val states = readMap(buf)
        val params = readMap(buf)
        require(buf.remaining() >= 4) { "Truncated payload length" }
        val payloadLen = buf.int
        require(payloadLen >= 0 && payloadLen <= buf.remaining()) { "Invalid payload length: $payloadLen" }
        val payload = ByteArray(payloadLen)
        buf.get(payload)
        require(!buf.hasRemaining()) { "Trailing bytes in driver event: ${buf.remaining()}" }
        return DriverBinaryEvent(kind, channel, id, token, text, timerId, states, params, payload)
    }

    private fun writeShortString(out: DataOutputStream, text: String) {
        val utf8 = text.toByteArray(Charsets.UTF_8)
        require(utf8.size <= 0xFFFF) { "String exceeds u16 length" }
        out.writeShort(utf8.size)
        out.write(utf8)
    }

    private fun readShortString(buf: ByteBuffer): String {
        require(buf.remaining() >= 2) { "Truncated u16 string length" }
        val len = buf.short.toInt() and 0xFFFF
        require(len <= buf.remaining()) { "Truncated u16 string body" }
        val raw = ByteArray(len)
        buf.get(raw)
        return String(raw, Charsets.UTF_8)
    }

    private fun writeMap(out: DataOutputStream, map: Map<String, DriverWireValue>) {
        out.writeShort(map.size)
        for ((k, v) in map) {
            writeShortString(out, k)
            when (v) {
                is DriverWireValue.Bool -> { out.writeByte(TAG_BOOL); out.writeByte(if (v.value) 1 else 0) }
                is DriverWireValue.Int32 -> { out.writeByte(TAG_INT32); out.writeInt(v.value) }
                is DriverWireValue.Int64 -> { out.writeByte(TAG_INT64); out.writeLong(v.value) }
                is DriverWireValue.Float64 -> { out.writeByte(TAG_FLOAT64); out.writeDouble(v.value) }
                is DriverWireValue.Text -> {
                    out.writeByte(TAG_TEXT)
                    val utf8 = v.value.toByteArray(Charsets.UTF_8)
                    out.writeInt(utf8.size)
                    out.write(utf8)
                }
                is DriverWireValue.Bytes -> {
                    out.writeByte(TAG_BYTES)
                    out.writeInt(v.value.size)
                    out.write(v.value)
                }
            }
        }
    }

    private fun readMap(buf: ByteBuffer): Map<String, DriverWireValue> {
        require(buf.remaining() >= 2) { "Truncated map count" }
        val count = buf.short.toInt() and 0xFFFF
        require(count <= buf.remaining()) { "Invalid map count: $count" }
        val out = LinkedHashMap<String, DriverWireValue>(count)
        repeat(count) {
            val key = readShortString(buf)
            require(buf.hasRemaining()) { "Truncated value tag" }
            val value = when (val tag = buf.get().toInt() and 0xFF) {
                TAG_BOOL -> {
                    require(buf.hasRemaining()) { "Truncated Bool" }
                    DriverWireValue.Bool(buf.get().toInt() != 0)
                }
                TAG_INT32 -> {
                    require(buf.remaining() >= 4) { "Truncated Int32" }
                    DriverWireValue.Int32(buf.int)
                }
                TAG_INT64 -> {
                    require(buf.remaining() >= 8) { "Truncated Int64" }
                    DriverWireValue.Int64(buf.long)
                }
                TAG_FLOAT64 -> {
                    require(buf.remaining() >= 8) { "Truncated Float64" }
                    DriverWireValue.Float64(buf.double)
                }
                TAG_TEXT -> {
                    require(buf.remaining() >= 4) { "Truncated Text len" }
                    val len = buf.int
                    require(len >= 0 && len <= buf.remaining()) { "Invalid Text len: $len" }
                    val raw = ByteArray(len); buf.get(raw)
                    DriverWireValue.Text(String(raw, Charsets.UTF_8))
                }
                TAG_BYTES -> {
                    require(buf.remaining() >= 4) { "Truncated Bytes len" }
                    val len = buf.int
                    require(len >= 0 && len <= buf.remaining()) { "Invalid Bytes len: $len" }
                    val raw = ByteArray(len); buf.get(raw)
                    DriverWireValue.Bytes(raw)
                }
                else -> throw IllegalArgumentException("Unknown DriverWireValue tag: $tag")
            }
            out[key] = value
        }
        return out
    }
}
