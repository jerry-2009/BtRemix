package com.Fusion.Btremix.driver

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Compact Big-Endian binary command codec (`BTCM`) carrying raw `SEND` / binary `SET` bytes. */
object DriverCommandWire {
    private val MAGIC = byteArrayOf('B'.code.toByte(), 'T'.code.toByte(), 'C'.code.toByte(), 'M'.code.toByte())
    const val VERSION: Int = 1
    private const val FLAG_RAW_BYTES = 1

    fun encode(commands: List<DriverCommand>): ByteArray {
        require(commands.size <= DriverLimits.OPERATIONS) { "Command count exceeds ${DriverLimits.OPERATIONS}" }
        val outBytes = ByteArrayOutputStream()
        DataOutputStream(outBytes).use { out ->
            out.write(MAGIC)
            out.writeByte(VERSION)
            out.writeShort(commands.size)
            for (cmd in commands) {
                val raw = cmd.rawBytes
                if (cmd.op == Operation.SEND && raw != null) {
                    require(raw.size <= DriverLimits.SEND_BYTES) { "SEND payload exceeds ${DriverLimits.SEND_BYTES} bytes" }
                }
                out.writeByte(cmd.op.ordinal)
                out.writeByte(if (raw != null) FLAG_RAW_BYTES else 0)
                writeShortString(out, cmd.key)
                writeShortString(out, cmd.type)
                val body = raw ?: cmd.value.toByteArray(Charsets.UTF_8)
                out.writeInt(body.size)
                out.write(body)
            }
        }
        return outBytes.toByteArray().also {
            require(it.size <= DriverLimits.MESSAGE_BYTES) { "Encoded commands exceed ${DriverLimits.MESSAGE_BYTES} bytes" }
        }
    }

    fun decode(data: ByteArray): List<DriverCommand> {
        require(data.size >= 7) { "Driver command batch too short: ${data.size}" }
        require(data.size <= DriverLimits.MESSAGE_BYTES) { "Driver command batch exceeds ${DriverLimits.MESSAGE_BYTES} bytes" }
        val buf = ByteBuffer.wrap(data).order(ByteOrder.BIG_ENDIAN)
        for (i in MAGIC.indices) {
            require(buf.get() == MAGIC[i]) { "Invalid driver command magic" }
        }
        val version = buf.get().toInt() and 0xFF
        require(version == VERSION) { "Unsupported driver command version: $version" }
        val count = buf.short.toInt() and 0xFFFF
        require(count in 0..DriverLimits.OPERATIONS) { "Invalid command count: $count" }

        val out = ArrayList<DriverCommand>(count)
        repeat(count) {
            require(buf.remaining() >= 2) { "Truncated command header" }
            val opOrd = buf.get().toInt() and 0xFF
            require(opOrd < Operation.entries.size) { "Invalid operation ordinal: $opOrd" }
            val op = Operation.entries[opOrd]
            val flags = buf.get().toInt() and 0xFF
            val hasRaw = (flags and FLAG_RAW_BYTES) != 0
            val key = readShortString(buf)
            val type = readShortString(buf)
            require(buf.remaining() >= 4) { "Truncated command body length" }
            val len = buf.int
            require(len >= 0 && len <= buf.remaining()) { "Invalid command body length: $len" }
            val body = ByteArray(len)
            buf.get(body)
            if (hasRaw) {
                if (op == Operation.SEND) {
                    require(len <= DriverLimits.SEND_BYTES) { "SEND payload exceeds ${DriverLimits.SEND_BYTES} bytes" }
                }
                out += DriverCommand(op = op, key = key, type = type, rawBytes = body)
            } else {
                out += DriverCommand(op = op, key = key, textValue = String(body, Charsets.UTF_8), type = type)
            }
        }
        require(!buf.hasRemaining()) { "Trailing bytes in driver command batch: ${buf.remaining()}" }
        return out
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
}
