package com.Fusion.Btremix.protocol.codec.framed

import com.Fusion.Btremix.protocol.api.Checksum
import com.Fusion.Btremix.protocol.api.ChecksumCoverage
import com.Fusion.Btremix.protocol.api.ChecksumRegistry
import com.Fusion.Btremix.protocol.api.Endianness
import com.Fusion.Btremix.protocol.api.FrameAccumulator
import com.Fusion.Btremix.protocol.api.FrameLayoutSpec
import com.Fusion.Btremix.protocol.api.FrameLayoutRules
import com.Fusion.Btremix.protocol.api.FrameSegmentRole
import com.Fusion.Btremix.protocol.api.FrameSplitterRegistry
import com.Fusion.Btremix.protocol.api.FramingSpec
import com.Fusion.Btremix.protocol.api.Packet
import com.Fusion.Btremix.protocol.api.SegmentedFramingSpec
import com.Fusion.Btremix.protocol.api.StreamCodec
import com.Fusion.Btremix.protocol.api.jsonName

/**
 * Vendor-neutral codec for ordered segment tables.
 *
 * Requests are encoded with the request table by [encode], responses are decoded with the response
 * table by [decode]. The explicit direction methods are available to diagnostics and tests that need
 * to inspect the other direction.
 */
class SegmentedFrameCodec(private val spec: FramingSpec) : StreamCodec {
    override val name: String = NAME
    private val layouts: SegmentedFramingSpec = requireNotNull(spec.segmented) {
        "Segmented codec requires request/response layouts"
    }
    private val checksumSpec = spec.checksum
    private val checksum: Checksum? = checksumSpec?.let(ChecksumRegistry::create)
    private val checksumWidthBytes: Int = (checksum?.widthBits ?: 0) / 8

    init {
        require(checksumSpec == null || checksumSpec.coverage == ChecksumCoverage.SEGMENTS) {
            "Segmented codecs require checksum coverage 'segments'"
        }
        val toValidate = buildList {
            add("request" to layouts.request)
            if (layouts.inboundLayouts.isEmpty()) {
                add("response" to layouts.response)
            } else {
                layouts.inboundLayouts.forEach { (id, layout) -> add("inbound.$id" to layout) }
            }
        }
        toValidate.forEach { (name, layout) ->
            val issues = FrameLayoutRules.validate(
                layout = layout,
                checksumWidth = checksumWidthBytes,
                checksumOrder = checksumSpec?.outputByteOrder,
                allowSequence16 = spec.allowSequence16,
                requireMagic = spec.requireMagic,
            )
            require(issues.isEmpty()) {
                "Invalid $name layout: ${issues.joinToString { "${it.parameter} ${it.message}" }}"
            }
        }
    }

    val requestCommandWidthBytes: Int? = layouts.request.commandWidthBytes
    val responseCommandWidthBytes: Int? = layouts.response.commandWidthBytes

    override fun accumulator(): FrameAccumulator {
        val inbound = layouts.effectiveInboundLayouts()
        val needsMultiSplitter = layouts.inboundLayouts.isNotEmpty() ||
            layouts.request != layouts.response ||
            !spec.requireMagic
        if (needsMultiSplitter) {
            val candidates = inbound.map { (id, layout) ->
                MultiLayoutLengthPrefixedFrameSplitter.CandidateLayout(
                    id = id,
                    layout = layout,
                    accept = { bytes -> runCatching { decodeWith(layout, bytes, id) }.isSuccess },
                )
            }
            return MultiLayoutLengthPrefixedFrameSplitter(
                candidates = candidates,
                maxFrameBytes = spec.splitter.maxFrameBytes,
            )
        }
        return FrameSplitterRegistry.create(spec.splitter.function, spec)
            ?: error(
                "Unknown frame splitter '${spec.splitter.function}', supported " +
                    FrameSplitterRegistry.names.sorted(),
            )
    }

    override fun encode(packet: Packet): ByteArray = encodeRequest(packet)

    /**
     * Inbound direction is discovered from the declared layouts. When `inboundLayouts` is declared
     * (v6+), candidates are tried in declaration order and the matched layout name is recorded in
     * [Packet.layoutId]; otherwise v1-v5 response-then-request fallback is preserved with `layoutId = null`.
     */
    override fun decode(bytes: ByteArray): Packet {
        if (layouts.inboundLayouts.isNotEmpty()) {
            var firstError: IllegalArgumentException? = null
            for ((id, layout) in layouts.inboundLayouts) {
                try {
                    return decodeWith(layout, bytes, layoutId = id)
                } catch (error: IllegalArgumentException) {
                    if (firstError == null) firstError = error
                }
            }
            throw firstError ?: SegmentedCodecException("No inbound layout matched frame")
        }
        return try {
            decodeResponse(bytes)
        } catch (responseError: IllegalArgumentException) {
            if (layouts.request == layouts.response) throw responseError
            try {
                decodeRequest(bytes)
            } catch (_: IllegalArgumentException) {
                throw responseError
            }
        }
    }

    fun encodeRequest(packet: Packet): ByteArray = encodeWith(layouts.request, packet)

    fun encodeResponse(packet: Packet): ByteArray = encodeWith(layouts.response, packet)

    fun decodeResponse(bytes: ByteArray): Packet = decodeWith(layouts.response, bytes)

    fun decodeRequest(bytes: ByteArray): Packet = decodeWith(layouts.request, bytes)

    private fun encodeWith(layout: FrameLayoutSpec, packet: Packet): ByteArray {
        val payload = packet.payload
        val initial = layout.resolvedOffsets(payload.size, checksumWidthBytes)
        val frame = ByteArray(initial.totalBytes)

        layout.segments.forEachIndexed { index, segment ->
            val offset = offsetOf(initial, index)
            when (segment.role) {
                FrameSegmentRole.MAGIC,
                FrameSegmentRole.CONSTANT,
                -> requireNotNull(segment.constant).copyInto(frame, offset)

                FrameSegmentRole.COMMAND -> writeInteger(
                    frame,
                    offset,
                    requireNotNull(segment.width),
                    segment.order,
                    packet.command,
                )

                FrameSegmentRole.SEQUENCE -> writeInteger(
                    frame,
                    offset,
                    requireNotNull(segment.width),
                    segment.order,
                    requireNotNull(packet.sequence) { "Frame layout declares a sequence but packet has none" },
                )

                FrameSegmentRole.STATUS -> writeInteger(
                    frame,
                    offset,
                    requireNotNull(segment.width),
                    segment.order,
                    packet.headers[segment.name ?: DEFAULT_STATUS_HEADER] ?: 0,
                )

                FrameSegmentRole.OPAQUE -> {
                    val headerValue = if (segment.capture && segment.name != null) packet.headers[segment.name] else null
                    if (headerValue != null) {
                        writeInteger(frame, offset, requireNotNull(segment.width), segment.order, headerValue)
                    }
                }

                FrameSegmentRole.PAYLOAD -> payload.copyInto(frame, offset)
                FrameSegmentRole.LENGTH,
                FrameSegmentRole.CHECKSUM,
                -> Unit
            }
        }

        val lengthValue = layout.segments.indices
            .filter { layout.segments[it].includeInLength }
            .sumOf(initial::width)
        val lengthSegment = layout.segments.indexOfFirst { it.role == FrameSegmentRole.LENGTH }
        writeInteger(
            frame,
            offsetOf(initial, lengthSegment),
            requireNotNull(layout.segments[lengthSegment].width),
            layout.segments[lengthSegment].order,
            lengthValue,
        )

        val checksumSegmentIndex = layout.segments.indexOfFirst { it.role == FrameSegmentRole.CHECKSUM }
        if (checksum != null && checksumSegmentIndex >= 0) {
            val covered = coverageBytes(layout, initial, frame)
            val value = checksum.calculate(covered)
            val segment = layout.segments[checksumSegmentIndex]
            writeInteger(
                frame,
                offsetOf(initial, checksumSegmentIndex),
                requireNotNull(segment.width),
                requireNotNull(checksumSpec).outputByteOrder,
                value,
            )
        }
        return frame
    }

    private fun decodeWith(
        layout: FrameLayoutSpec,
        bytes: ByteArray,
        layoutId: String? = null,
    ): Packet {
        val fixedBytes = layout.segments.sumOf { segment ->
            if (segment.role == FrameSegmentRole.PAYLOAD) 0 else segment.width ?: 0
        }
        val fixedLengthCoverage = layout.segments.sumOf { segment ->
            when {
                !segment.includeInLength -> 0
                segment.role == FrameSegmentRole.PAYLOAD -> 0
                else -> segment.width ?: 0
            }
        }
        val lengthIndex = layout.segments.indexOfFirst { it.role == FrameSegmentRole.LENGTH }
        require(lengthIndex >= 0) { "Frame layout has no length segment" }
        val lengthWidth = requireNotNull(layout.segments[lengthIndex].width)
        val lengthOffset = layout.segments.take(lengthIndex).sumOf { it.width ?: 0 }
        if (bytes.size < lengthOffset + lengthWidth) {
            throw SegmentedCodecException("Frame is shorter than its length field")
        }
        val lengthValue = readInteger(
            bytes,
            lengthOffset,
            lengthWidth,
            layout.segments[lengthIndex].order,
        )
        val payloadWidth = lengthValue - fixedLengthCoverage
        if (payloadWidth < 0) {
            throw SegmentedCodecException(
                "Declared length $lengthValue is smaller than the $fixedLengthCoverage-byte fixed span",
            )
        }
        val resolved = layout.resolvedOffsets(payloadWidth, checksumWidthBytes)
        if (resolved.totalBytes != bytes.size) {
            throw SegmentedCodecException(
                "Declared frame size ${resolved.totalBytes} does not match ${bytes.size} bytes",
            )
        }
        if (resolved.totalBytes != fixedBytes + payloadWidth) {
            throw SegmentedCodecException("Length field does not describe the frame span")
        }

        layout.segments.forEachIndexed { index, segment ->
            if (segment.role == FrameSegmentRole.MAGIC || segment.role == FrameSegmentRole.CONSTANT) {
                val accepted = segment.acceptedConstants()
                val actual = bytes.copyOfRange(
                    offsetOf(resolved, index),
                    offsetOf(resolved, index) + (segment.width ?: 0),
                )
                if (accepted.none { actual.contentEquals(it) }) {
                    throw SegmentedCodecException(
                        "${segment.role.jsonName} mismatch at bytes ${offsetOf(resolved, index)}.." +
                            "${offsetOf(resolved, index) + actual.size - 1}",
                    )
                }
            }
        }

        if (checksum != null) {
            val checksumIndex = layout.segments.indexOfFirst { it.role == FrameSegmentRole.CHECKSUM }
            if (checksumIndex < 0) throw SegmentedCodecException("Frame layout has no checksum segment")
            val segment = layout.segments[checksumIndex]
            val offset = offsetOf(resolved, checksumIndex)
            val actual = readInteger(
                bytes,
                offset,
                requireNotNull(segment.width),
                requireNotNull(checksumSpec).outputByteOrder,
            )
            val covered = coverageBytes(layout, resolved, bytes)
            val expected = checksum.calculate(covered)
            if (actual != expected) {
                throw SegmentedCodecException("Checksum mismatch: ${actual.hex()} != ${expected.hex()}")
            }
        }

        val commandIndex = layout.segments.indexOfFirst { it.role == FrameSegmentRole.COMMAND }
        if (commandIndex < 0) throw SegmentedCodecException("Frame layout has no command segment")
        val commandSegment = layout.segments[commandIndex]
        val command = readInteger(
            bytes,
            offsetOf(resolved, commandIndex),
            requireNotNull(commandSegment.width),
            commandSegment.order,
        )
        val sequenceIndex = layout.segments.indexOfFirst { it.role == FrameSegmentRole.SEQUENCE }
        val sequence = sequenceIndex.takeIf { it >= 0 }?.let { index ->
            readInteger(
                bytes,
                offsetOf(resolved, index),
                requireNotNull(layout.segments[index].width),
                layout.segments[index].order,
            )
        }
        val headers = linkedMapOf<String, Int>()
        layout.segments.forEachIndexed { index, segment ->
            if (segment.role == FrameSegmentRole.STATUS || (segment.role == FrameSegmentRole.OPAQUE && segment.capture)) {
                val width = requireNotNull(segment.width)
                val key = segment.name?.takeIf { it.isNotBlank() } ?: DEFAULT_STATUS_HEADER
                headers[key] = readInteger(
                    bytes,
                    offsetOf(resolved, index),
                    width,
                    segment.order,
                )
            }
        }
        val payloadIndex = layout.segments.indexOfFirst { it.role == FrameSegmentRole.PAYLOAD }
        val payloadOffset = offsetOf(resolved, payloadIndex)
        return Packet(
            command = command,
            sequence = sequence,
            payload = bytes.copyOfRange(payloadOffset, payloadOffset + payloadWidth),
            headers = headers,
            layoutId = layoutId,
        )
    }

    /**
     * Encodes and decodes the checksum span. On encode the length field is already populated. On
     * decode the wire bytes are used as-is so a corrupted length cannot accidentally be excluded.
     */
    private fun coverageBytes(
        layout: FrameLayoutSpec,
        resolved: com.Fusion.Btremix.protocol.api.ResolvedFrameLayout,
        bytes: ByteArray,
    ): ByteArray {
        val parts = layout.segments.indices
            .filter { layout.segments[it].includeInChecksum }
            .map { index -> bytes.copyOfRange(resolved.span(index).first, resolved.span(index).last + 1) }
        if (parts.isEmpty()) {
            throw SegmentedCodecException("Checksum coverage selects no segments")
        }
        return ByteArray(parts.sumOf { it.size }).also { output ->
            var offset = 0
            parts.forEach { part ->
                part.copyInto(output, offset)
                offset += part.size
            }
        }
    }

    private fun offsetOf(resolved: com.Fusion.Btremix.protocol.api.ResolvedFrameLayout, segmentIndex: Int): Int =
        if (segmentIndex == 0) 0 else (0 until segmentIndex).sumOf { resolved.width(it) }

    private fun writeInteger(bytes: ByteArray, offset: Int, width: Int, order: Endianness, value: Int) {
        val maximum = if (width == 4) 0xffffffffL else (1L shl (width * 8)) - 1
        require(value.toLong() in 0..maximum) { "Value $value does not fit in $width bytes" }
        repeat(width) { index ->
            val shift = if (order == Endianness.BIG) (width - 1 - index) * 8 else index * 8
            bytes[offset + index] = (value ushr shift).toByte()
        }
    }

    private fun readInteger(bytes: ByteArray, offset: Int, width: Int, order: Endianness): Int {
        var value = 0
        repeat(width) { index ->
            val shift = if (order == Endianness.BIG) (width - 1 - index) * 8 else index * 8
            value = value or ((bytes[offset + index].toInt() and 0xff) shl shift)
        }
        return value
    }

    private fun Int.hex(): String = "0x%0${checksumWidthBytes * 2}X".format(this)

    companion object {
        const val NAME: String = "segmented"
        const val DEFAULT_STATUS_HEADER: String = "status"
    }
}

class SegmentedCodecException(message: String) : IllegalArgumentException(message)

/**
 * Multi-layout length-prefixed frame splitter supporting heterogeneous inbound layouts (same magic,
 * distinct magics, different fixed header lengths, or magic-less single-frame layouts).
 */
private class MultiLayoutLengthPrefixedFrameSplitter(
    private val candidates: List<CandidateLayout>,
    private val maxFrameBytes: Int,
) : FrameAccumulator {
    data class CandidateLayout(
        val id: String,
        val layout: FrameLayoutSpec,
        val accept: (ByteArray) -> Boolean,
    ) {
        val magic: ByteArray? = layout.segments.firstOrNull()
            ?.takeIf { it.role == FrameSegmentRole.MAGIC }
            ?.constant
            ?.clone()
    }

    private val magics = candidates.mapNotNull { it.magic }
    private val hasMagiclessLayout = candidates.any { it.magic == null }
    private val maxMagicTail = ((magics.maxOfOrNull { it.size } ?: 1) - 1).coerceAtLeast(0)
    private var buffer = ByteArray(0)

    init {
        require(candidates.isNotEmpty()) { "At least one candidate layout is required" }
        require(maxFrameBytes > 0) { "maxFrameBytes must be positive" }
    }

    override fun feed(chunk: ByteArray): List<ByteArray> {
        if (chunk.isEmpty()) return emptyList()
        buffer = if (buffer.isEmpty()) chunk.clone() else buffer + chunk
        return parseAll()
    }

    override fun reject(frame: ByteArray): List<ByteArray> {
        val retained = buffer
        buffer = ByteArray(0)
        if (frame.size <= 1) {
            buffer = retained
            return emptyList()
        }
        buffer = frame + retained
        return parseAll(startSearchAt = 1)
    }

    override fun reset() {
        buffer = ByteArray(0)
    }

    private fun parseAll(startSearchAt: Int = 0): List<ByteArray> {
        val frames = mutableListOf<ByteArray>()
        var searchFrom = startSearchAt
        while (searchFrom < buffer.size) {
            val start = findNextStart(searchFrom)
            if (start < 0) {
                keepMagicTail()
                return frames
            }
            val matchingCandidates = candidates.filter { candidate ->
                val m = candidate.magic ?: return@filter true
                buffer.size - start >= m.size && m.indices.all { buffer[start + it] == m[it] }
            }
            if (matchingCandidates.isEmpty()) {
                searchFrom = start + 1
                continue
            }

            val sizes = matchingCandidates.map { it to candidateSize(it.layout, start) }
            val accepted = sizes.firstOrNull { (candidate, size) ->
                size != null &&
                    size in 1..(buffer.size - start) &&
                    candidate.accept(buffer.copyOfRange(start, start + size))
            }
            if (accepted != null) {
                val size = accepted.second!!
                frames += buffer.copyOfRange(start, start + size)
                searchFrom = start + size
                continue
            }

            val completeSizes = sizes.mapNotNull { it.second }.filter { it in 1..(buffer.size - start) }
            if (completeSizes.isNotEmpty()) {
                val rejectedSize = completeSizes.min()
                frames += buffer.copyOfRange(start, start + rejectedSize)
                searchFrom = start + rejectedSize
                continue
            }
            val awaitingMoreBytes = sizes.any { (_, size) ->
                size == null || size > buffer.size - start
            }
            if (awaitingMoreBytes) {
                buffer = buffer.copyOfRange(start, buffer.size)
                return frames
            }
            searchFrom = start + 1
        }
        buffer = ByteArray(0)
        return frames
    }

    private fun findNextStart(from: Int): Int {
        if (hasMagiclessLayout) return from
        if (magics.isEmpty() || from >= buffer.size) return -1
        for (offset in from until buffer.size) {
            if (magics.any { magic ->
                    offset + magic.size <= buffer.size &&
                        magic.indices.all { buffer[offset + it] == magic[it] }
                }
            ) {
                return offset
            }
        }
        return -1
    }

    private fun candidateSize(layout: FrameLayoutSpec, start: Int): Int? {
        val lengthIndex = layout.segments.indexOfFirst { it.role == FrameSegmentRole.LENGTH }
        if (lengthIndex < 0) return null
        val lengthOffset = layout.segments.take(lengthIndex).sumOf { it.width ?: 0 }
        val lengthSegment = layout.segments[lengthIndex]
        val lengthWidth = lengthSegment.width ?: return null
        if (buffer.size - start < lengthOffset + lengthWidth) return null
        var length = 0
        repeat(lengthWidth) { index ->
            val shift = if (lengthSegment.order == Endianness.BIG) {
                (lengthWidth - 1 - index) * 8
            } else {
                index * 8
            }
            length = length or ((buffer[start + lengthOffset + index].toInt() and 0xff) shl shift)
        }
        val fixedInside = layout.segments.sumOf { segment ->
            if (segment.includeInLength && segment.role != FrameSegmentRole.PAYLOAD) segment.width ?: 0 else 0
        }
        if (length < fixedInside) return -1
        val fixedOutside = layout.segments.sumOf { segment ->
            when {
                segment.includeInLength -> 0
                segment.role == FrameSegmentRole.PAYLOAD -> 0
                else -> segment.width ?: 0
            }
        }
        return (fixedOutside + length).takeIf { it <= maxFrameBytes } ?: -1
    }

    private fun keepMagicTail() {
        if (hasMagiclessLayout || maxMagicTail <= 0) {
            if (hasMagiclessLayout) return
            buffer = ByteArray(0)
            return
        }
        val keep = minOf(buffer.size, maxMagicTail)
        buffer = if (keep == 0) ByteArray(0) else buffer.copyOfRange(buffer.size - keep, buffer.size)
    }
}
