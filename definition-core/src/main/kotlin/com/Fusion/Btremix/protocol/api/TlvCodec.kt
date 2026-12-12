package com.Fusion.Btremix.protocol.api

/** Ordering of tag and length bytes within a TLV/LTV record. */
enum class TlvOrder { TLV, LTV }

/** Defines which bytes are covered by the decoded TLV record length field. */
enum class TlvLengthScope { VALUE_ONLY, TYPE_AND_VALUE, ENTIRE_RECORD }

/** Declarative specification for scanning and encoding vendor-neutral TLV/LTV frames. */
data class TlvLayoutSpec(
    val order: TlvOrder = TlvOrder.TLV,
    val tagWidth: Int = 1,
    val tagOrder: Endianness = Endianness.BIG,
    val lengthWidth: Int = 1,
    val lengthOrder: Endianness = Endianness.BIG,
    val lengthScope: TlvLengthScope = TlvLengthScope.VALUE_ONLY,
    val offset: Int = 0,
    val allowTrailingPadding: Boolean = true,
) {
    init {
        require(tagWidth == 1 || tagWidth == 2 || tagWidth == 4) {
            "TLV tagWidth must be 1, 2, or 4, got $tagWidth"
        }
        require(lengthWidth == 1 || lengthWidth == 2 || lengthWidth == 4) {
            "TLV lengthWidth must be 1, 2, or 4, got $lengthWidth"
        }
        require(offset >= 0) { "TLV offset must not be negative: $offset" }
    }
}

/** Scans and encodes Tag-Length-Value / Length-Tag-Value byte payloads safely. */
class TlvScanner(private val spec: TlvLayoutSpec) {
    private val headerWidth: Int = spec.tagWidth + spec.lengthWidth

    /** Scans [bytes] and keeps the last observed value per tag in encounter order. */
    fun scan(bytes: ByteArray): Map<Int, ByteArray> {
        val result = LinkedHashMap<Int, ByteArray>()
        scanAll(bytes).forEach { (tag, values) ->
            if (values.isNotEmpty()) {
                result[tag] = values.last()
            }
        }
        return result
    }

    /** Scans [bytes] and preserves all repeated values for each tag in encounter order. */
    fun scanAll(bytes: ByteArray): Map<Int, List<ByteArray>> {
        if (bytes.size < spec.offset) {
            if (spec.allowTrailingPadding) return emptyMap()
            throw IllegalArgumentException("Payload length ${bytes.size} is smaller than TLV offset ${spec.offset}")
        }
        val result = LinkedHashMap<Int, MutableList<ByteArray>>()
        var pos = spec.offset
        while (pos < bytes.size) {
            if (bytes.size - pos < headerWidth) {
                if (spec.allowTrailingPadding) break
                throw IllegalArgumentException("Truncated TLV header at offset $pos")
            }
            val rawTag: Int
            val rawLength: Long
            when (spec.order) {
                TlvOrder.TLV -> {
                    rawTag = readUnsignedIntExact(bytes, pos, spec.tagWidth, spec.tagOrder)
                    rawLength = readUnsignedLong(bytes, pos + spec.tagWidth, spec.lengthWidth, spec.lengthOrder)
                }
                TlvOrder.LTV -> {
                    rawLength = readUnsignedLong(bytes, pos, spec.lengthWidth, spec.lengthOrder)
                    rawTag = readUnsignedIntExact(bytes, pos + spec.lengthWidth, spec.tagWidth, spec.tagOrder)
                }
            }
            val valueLenLong = when (spec.lengthScope) {
                TlvLengthScope.VALUE_ONLY -> rawLength
                TlvLengthScope.TYPE_AND_VALUE -> rawLength - spec.tagWidth
                TlvLengthScope.ENTIRE_RECORD -> rawLength - headerWidth
            }
            if (valueLenLong > Int.MAX_VALUE) {
                if (spec.allowTrailingPadding) break
                throw IllegalArgumentException("TLV length overflows Int at offset $pos: $rawLength")
            }
            val valueLen = valueLenLong.toInt()
            val valueStart = pos + headerWidth
            if (valueLen < 0 || valueStart + valueLen > bytes.size) {
                if (spec.allowTrailingPadding) break
                throw IllegalArgumentException(
                    "Invalid TLV value length $valueLen at offset $pos (remaining ${bytes.size - valueStart})",
                )
            }
            val value = bytes.copyOfRange(valueStart, valueStart + valueLen)
            result.getOrPut(rawTag) { mutableListOf() }.add(value)
            pos = valueStart + valueLen
        }
        return result
    }

    /** Encodes [entries] into a binary payload according to [spec], with [spec.offset] zero-padded. */
    fun encode(entries: Map<Int, ByteArray>): ByteArray {
        val writer = ByteWriter()
        repeat(spec.offset) { writer.writeByte(0) }
        val maxTag = maxUnsigned(spec.tagWidth)
        val maxLen = maxUnsigned(spec.lengthWidth)
        entries.forEach { (tag, value) ->
            val unsignedTag = tag.toLong() and 0xffffffffL
            require(unsignedTag in 0L..maxTag) {
                "TLV tag 0x${unsignedTag.toString(16)} does not fit in ${spec.tagWidth} byte(s)"
            }
            val encodedLenLong = when (spec.lengthScope) {
                TlvLengthScope.VALUE_ONLY -> value.size.toLong()
                TlvLengthScope.TYPE_AND_VALUE -> value.size.toLong() + spec.tagWidth
                TlvLengthScope.ENTIRE_RECORD -> value.size.toLong() + headerWidth
            }
            require(encodedLenLong in 0L..maxLen) {
                "TLV encoded length $encodedLenLong does not fit in ${spec.lengthWidth} byte(s)"
            }
            when (spec.order) {
                TlvOrder.TLV -> {
                    writeUnsigned(writer, unsignedTag, spec.tagWidth, spec.tagOrder)
                    writeUnsigned(writer, encodedLenLong, spec.lengthWidth, spec.lengthOrder)
                }
                TlvOrder.LTV -> {
                    writeUnsigned(writer, encodedLenLong, spec.lengthWidth, spec.lengthOrder)
                    writeUnsigned(writer, unsignedTag, spec.tagWidth, spec.tagOrder)
                }
            }
            writer.writeBytes(value)
        }
        return writer.toByteArray()
    }

    private fun readUnsignedLong(bytes: ByteArray, offset: Int, width: Int, order: Endianness): Long {
        var acc = 0L
        for (i in 0 until width) {
            val byteIndex = if (order == Endianness.BIG) offset + i else offset + (width - 1 - i)
            acc = (acc shl 8) or (bytes[byteIndex].toLong() and 0xffL)
        }
        return acc
    }

    private fun readUnsignedIntExact(bytes: ByteArray, offset: Int, width: Int, order: Endianness): Int {
        val value = readUnsignedLong(bytes, offset, width, order)
        return value.toInt()
    }

    private fun writeUnsigned(writer: ByteWriter, value: Long, width: Int, order: Endianness) {
        for (i in 0 until width) {
            val shift = if (order == Endianness.BIG) (width - 1 - i) * 8 else i * 8
            writer.writeByte(((value ushr shift) and 0xffL).toInt())
        }
    }

    private fun maxUnsigned(width: Int): Long = when (width) {
        1 -> 0xffL
        2 -> 0xffffL
        4 -> 0xffffffffL
        else -> error("Unsupported width $width")
    }
}
