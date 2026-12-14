package com.Fusion.Btremix.definition.session

import com.Fusion.Btremix.definition.api.FramingDefinition
import com.Fusion.Btremix.definition.api.LoadedDeviceDefinition
import com.Fusion.Btremix.protocol.api.FrameAccumulator
import com.Fusion.Btremix.protocol.api.Packet
import com.Fusion.Btremix.protocol.api.StreamCodec
import com.Fusion.Btremix.protocol.api.StreamCodecRegistry

internal fun LoadedDeviceDefinition.streamCodec(framing: FramingDefinition?): StreamCodec {
    if (framing != null) return StreamCodecRegistry.create(framing.codec, framing.toSpec())
        ?: error("Unknown framing codec '${framing.codec}'")
    require(manifest.requiresDriver) { "Definition '$id' has no protocol.framing" }
    return DriverChunks
}

/** Unframed sessions leave buffering, checksums and framing to JS. */
private object DriverChunks : StreamCodec {
    override val name = "driver"
    override fun accumulator() = object : FrameAccumulator {
        override fun feed(chunk: ByteArray) = listOf(chunk.copyOf())
        override fun reset() = Unit
    }
    override fun encode(packet: Packet) = packet.copyPayload()
    override fun decode(bytes: ByteArray) = Packet(command = 0, payload = bytes.copyOf())
}
