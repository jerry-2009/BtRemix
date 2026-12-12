package com.Fusion.Btremix.protocol.api

import com.Fusion.Btremix.protocol.extension.FrameTransformContext
import com.Fusion.Btremix.protocol.extension.SessionFrameTransform
import com.Fusion.Btremix.protocol.extension.TransformScope
import java.io.Closeable

/**
 * Thread-safe, session-scoped owner of an optional [SessionFrameTransform] installed by a v2
 * [com.Fusion.Btremix.protocol.extension.ProtocolExtension]. Enforces the 8 KB output limit and
 * ensures defensive copying on every hook boundary.
 */
class SessionFrameTransformHolder : Closeable {
    @Volatile
    var transform: SessionFrameTransform? = null
        private set

    fun install(next: SessionFrameTransform) {
        val previous = transform
        transform = next
        if (previous != null && previous !== next) {
            runCatching { previous.close() }
        }
    }

    override fun close() {
        val current = transform
        transform = null
        if (current != null) {
            runCatching { current.close() }
        }
    }

    fun applyOutboundPayload(channel: String, packet: Packet): Packet {
        val active = transform ?: return packet
        if (active.scope != TransformScope.PACKET_PAYLOAD) return packet
        val updated = active.onOutbound(
            FrameTransformContext(
                channel = channel,
                command = packet.command,
                sequence = packet.sequence,
                headers = packet.headers,
                bytes = packet.payload.clone(),
            ),
        ) ?: return packet
        require(updated.size <= MAX_TRANSFORM_BYTES) {
            "Frame transform outbound payload is ${updated.size} bytes; limit is $MAX_TRANSFORM_BYTES"
        }
        return packet.copy(payload = updated.clone())
    }

    fun applyOutboundSpan(channel: String, packet: Packet, frameBytes: ByteArray): ByteArray {
        val active = transform ?: return frameBytes
        if (active.scope != TransformScope.ENCRYPTED_SPAN) return frameBytes
        val updated = active.onOutbound(
            FrameTransformContext(
                channel = channel,
                command = packet.command,
                sequence = packet.sequence,
                headers = packet.headers,
                bytes = frameBytes.clone(),
            ),
        ) ?: return frameBytes
        require(updated.size <= MAX_TRANSFORM_BYTES) {
            "Frame transform outbound frame is ${updated.size} bytes; limit is $MAX_TRANSFORM_BYTES"
        }
        return updated.clone()
    }

    fun applyInboundPayload(channel: String, packet: Packet): Packet {
        val active = transform ?: return packet
        if (active.scope != TransformScope.PACKET_PAYLOAD) return packet
        val updated = active.onInbound(
            FrameTransformContext(
                channel = channel,
                command = packet.command,
                sequence = packet.sequence,
                headers = packet.headers,
                bytes = packet.payload.clone(),
            ),
        ) ?: return packet
        require(updated.size <= MAX_TRANSFORM_BYTES) {
            "Frame transform inbound payload is ${updated.size} bytes; limit is $MAX_TRANSFORM_BYTES"
        }
        return packet.copy(payload = updated.clone())
    }

    fun applyInboundSpan(channel: String, frameBytes: ByteArray): ByteArray {
        val active = transform ?: return frameBytes
        if (active.scope != TransformScope.ENCRYPTED_SPAN) return frameBytes
        val updated = active.onInbound(
            FrameTransformContext(
                channel = channel,
                command = 0,
                sequence = null,
                headers = emptyMap(),
                bytes = frameBytes.clone(),
            ),
        ) ?: return frameBytes
        require(updated.size <= MAX_TRANSFORM_BYTES) {
            "Frame transform inbound frame is ${updated.size} bytes; limit is $MAX_TRANSFORM_BYTES"
        }
        return updated.clone()
    }

    companion object {
        const val MAX_TRANSFORM_BYTES: Int = 8192
    }
}

/**
 * Decorates a [PacketCodec] with a [SessionFrameTransformHolder] for outbound encoding and
 * non-stream inbound decoding (e.g., unframed GATT).
 */
class TransformingPacketCodec(
    private val delegate: PacketCodec,
    private val holder: SessionFrameTransformHolder,
    private val channel: String = "default",
) : PacketCodec {
    override fun encode(packet: Packet): ByteArray {
        val transformedPayload = holder.applyOutboundPayload(channel, packet)
        val encoded = delegate.encode(transformedPayload)
        return holder.applyOutboundSpan(channel, transformedPayload, encoded)
    }

    override fun decode(bytes: ByteArray): Packet {
        val unwrapped = holder.applyInboundSpan(channel, bytes)
        val packet = delegate.decode(unwrapped)
        return holder.applyInboundPayload(channel, packet)
    }
}
