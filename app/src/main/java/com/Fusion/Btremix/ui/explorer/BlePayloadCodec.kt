package com.Fusion.Btremix.ui.explorer

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID

enum class PayloadFormat(val label: String) {
    HEX("HEX"),
    UTF8("UTF-8"),
    UINT8("UInt8"),
    INT16_LE("Int16 LE"),
    UINT16_LE("UInt16 LE"),
    UINT16_BE("UInt16 BE"),
    UINT32_LE("UInt32 LE"),
    BINARY("BIN"),
}

enum class WriteInputFormat(val label: String, val placeholder: String) {
    HEX("HEX", "01 A0 FF"),
    UTF8("UTF-8", "hello"),
    UINT8("UInt8", "1, 160, 255"),
    UINT16_LE("UInt16 LE", "1024"),
    UINT16_BE("UInt16 BE", "1024"),
    UINT32_LE("UInt32 LE", "65536"),
}

/** Multi-format decoder, input parser, and byte-level diff helper for BLE payloads. */
object BlePayloadCodec {
    private val UTF8_READABLE_UUIDS = setOf(0x2A00, 0x2A24, 0x2A25, 0x2A26, 0x2A27, 0x2A28, 0x2A29)

    fun format(bytes: ByteArray, format: PayloadFormat): String {
        if (bytes.isEmpty()) return "<empty>"
        return when (format) {
            PayloadFormat.HEX -> bytes.joinToString(" ") { "%02X".format(it.toInt() and 0xff) }
            PayloadFormat.UTF8 -> decodePrintableUtf8(bytes)
            PayloadFormat.UINT8 -> bytes.joinToString(", ") { (it.toInt() and 0xff).toString() }
            PayloadFormat.INT16_LE -> if (bytes.size >= 2) {
                ByteBuffer.wrap(bytes, 0, 2).order(ByteOrder.LITTLE_ENDIAN).short.toString()
            } else {
                "需要至少 2 字节 (${bytes.size})"
            }
            PayloadFormat.UINT16_LE -> if (bytes.size >= 2) {
                val value = (bytes[0].toInt() and 0xff) or ((bytes[1].toInt() and 0xff) shl 8)
                "$value (0x%04X)".format(value)
            } else {
                "需要至少 2 字节 (${bytes.size})"
            }
            PayloadFormat.UINT16_BE -> if (bytes.size >= 2) {
                val value = ((bytes[0].toInt() and 0xff) shl 8) or (bytes[1].toInt() and 0xff)
                "$value (0x%04X)".format(value)
            } else {
                "需要至少 2 字节 (${bytes.size})"
            }
            PayloadFormat.UINT32_LE -> if (bytes.size >= 4) {
                val value = ByteBuffer.wrap(bytes, 0, 4).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xffffffffL
                "$value (0x%08X)".format(value)
            } else {
                "需要至少 4 字节 (${bytes.size})"
            }
            PayloadFormat.BINARY -> bytes.joinToString(" ") {
                Integer.toBinaryString(it.toInt() and 0xff).padStart(8, '0')
            }
        }
    }

    /** Produces a human-friendly inline hint for well-known Bluetooth SIG characteristics. */
    fun smartSummary(characteristicUuid: UUID, bytes: ByteArray): String? {
        if (bytes.isEmpty()) return null
        val code = BleUuidCatalog.sig16BitCode(characteristicUuid)
        return when {
            code == 0x2A19 -> "电量 ${bytes[0].toInt() and 0xff}%"
            code == 0x2A50 && bytes.size >= 7 -> {
                val src = bytes[0].toInt() and 0xff
                val vid = (bytes[1].toInt() and 0xff) or ((bytes[2].toInt() and 0xff) shl 8)
                val pid = (bytes[3].toInt() and 0xff) or ((bytes[4].toInt() and 0xff) shl 8)
                val ver = (bytes[5].toInt() and 0xff) or ((bytes[6].toInt() and 0xff) shl 8)
                "PnP src=$src VID=0x%04X PID=0x%04X Ver=0x%04X".format(vid, pid, ver)
            }
            code != null && code in UTF8_READABLE_UUIDS -> decodePrintableUtf8(bytes)
            else -> null
        }
    }

    fun parseWriteInput(text: String, format: WriteInputFormat): Result<ByteArray> = runCatching {
        val trimmed = text.trim()
        require(trimmed.isNotEmpty()) { "请输入要发送的数据" }
        when (format) {
            WriteInputFormat.HEX -> {
                val cleaned = trimmed.replace(Regex("0[xX]"), "")
                val tokens = cleaned.split(Regex("[\\s,:-]+")).filter(String::isNotBlank)
                val bytes = if (tokens.size == 1 && tokens[0].length > 2 && tokens[0].length % 2 == 0) {
                    tokens[0].chunked(2).map { chunk ->
                        chunk.toIntOrNull(16)?.toByte() ?: error("无效的 HEX 字节: $chunk")
                    }
                } else {
                    tokens.map { token ->
                        require(token.length in 1..2) { "无效的 HEX 字节: $token" }
                        token.toIntOrNull(16)?.toByte() ?: error("无效的 HEX 字节: $token")
                    }
                }
                bytes.toByteArray()
            }
            WriteInputFormat.UTF8 -> text.toByteArray(Charsets.UTF_8)
            WriteInputFormat.UINT8 -> {
                val tokens = trimmed.split(Regex("[\\s,;]+")).filter(String::isNotBlank)
                tokens.map { token ->
                    val n = token.toIntOrNull() ?: error("无效的 UInt8 数值: $token")
                    require(n in 0..255) { "UInt8 超出范围 (0..255): $n" }
                    n.toByte()
                }.toByteArray()
            }
            WriteInputFormat.UINT16_LE -> {
                val n = parseIntToken(trimmed, 0L..0xffffL, "UInt16")
                byteArrayOf((n and 0xff).toByte(), ((n shr 8) and 0xff).toByte())
            }
            WriteInputFormat.UINT16_BE -> {
                val n = parseIntToken(trimmed, 0L..0xffffL, "UInt16")
                byteArrayOf(((n shr 8) and 0xff).toByte(), (n and 0xff).toByte())
            }
            WriteInputFormat.UINT32_LE -> {
                val n = parseIntToken(trimmed, 0L..0xffffffffL, "UInt32")
                byteArrayOf(
                    (n and 0xff).toByte(),
                    ((n shr 8) and 0xff).toByte(),
                    ((n shr 16) and 0xff).toByte(),
                    ((n shr 24) and 0xff).toByte(),
                )
            }
        }
    }

    /** Returns byte indices in [current] that differ from [previous] (or new trailing bytes). */
    fun diffByteIndices(previous: ByteArray?, current: ByteArray): Set<Int> {
        if (previous == null) return emptySet()
        return buildSet {
            for (index in current.indices) {
                if (index >= previous.size || previous[index] != current[index]) add(index)
            }
        }
    }

    private fun parseIntToken(token: String, range: LongRange, label: String): Long {
        val value = if (token.startsWith("0x", ignoreCase = true)) {
            token.substring(2).toLongOrNull(16)
        } else {
            token.toLongOrNull()
        } ?: error("无效的 $label 数值: $token")
        require(value in range) { "$label 超出范围 (${range.first}..${range.last})" }
        return value
    }

    private fun decodePrintableUtf8(bytes: ByteArray): String {
        val text = bytes.toString(Charsets.UTF_8)
        return buildString(text.length) {
            text.forEach { ch ->
                append(if (ch == '\n' || ch == '\r' || ch == '\t' || ch.code >= 0x20) ch else '·')
            }
        }
    }
}
