package com.Fusion.Btremix.core.bluetooth

import com.Fusion.Btremix.protocol.api.ChecksumCoverage
import com.Fusion.Btremix.protocol.api.ChecksumSpec
import com.Fusion.Btremix.protocol.api.Endianness
import com.Fusion.Btremix.protocol.api.FrameSplitterSpec
import com.Fusion.Btremix.protocol.api.FramingLayout
import com.Fusion.Btremix.protocol.api.FramingSpec
import com.Fusion.Btremix.protocol.api.Packet
import com.Fusion.Btremix.protocol.codec.framed.FramedStreamCodec
import com.Fusion.Btremix.protocol.stream.StreamTransport
import java.io.File
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class GattByteStreamTest {
    @Test
    fun write_chunksPayloadIntoMaxPayloadBytes() = runBlocking {
        val chunks = mutableListOf<ByteArray>()
        val stream = GattByteStream(
            writeChunk = { chunks += it },
            incoming = { MutableSharedFlow() },
            maxPayloadBytes = { 20 },
        )
        val payload = ByteArray(45) { it.toByte() }

        stream.write(payload)

        assertEquals(listOf(20, 20, 5), chunks.map { it.size })
        assertArrayEquals(payload, chunks.fold(ByteArray(0)) { acc, bytes -> acc + bytes })
    }

    @Test
    fun write_adaptsDynamicallyWhenMtuChanges() = runBlocking {
        val chunks = mutableListOf<ByteArray>()
        var currentMaxPayload = 20
        val stream = GattByteStream(
            writeChunk = { chunks += it },
            incoming = { MutableSharedFlow() },
            maxPayloadBytes = { currentMaxPayload },
        )

        val first = ByteArray(25) { 0x01 }
        stream.write(first)
        assertEquals(listOf(20, 5), chunks.map { it.size })

        chunks.clear()
        currentMaxPayload = 244
        val second = ByteArray(250) { 0x02 }
        stream.write(second)
        assertEquals(listOf(244, 6), chunks.map { it.size })
    }

    @Test
    fun write_clampsNonPositiveMaxPayloadBytesToOne() = runBlocking {
        val chunks = mutableListOf<ByteArray>()
        val stream = GattByteStream(
            writeChunk = { chunks += it },
            incoming = { MutableSharedFlow() },
            maxPayloadBytes = { 0 },
        )

        stream.write(byteArrayOf(0x0A, 0x0B, 0x0C))

        assertEquals(listOf(1, 1, 1), chunks.map { it.size })
        assertArrayEquals(byteArrayOf(0x0A, 0x0B, 0x0C), chunks.fold(ByteArray(0)) { acc, b -> acc + b })
    }

    @Test
    fun write_emptyBytesInvokesWriteChunkZeroTimes() = runBlocking {
        var calls = 0
        val stream = GattByteStream(
            writeChunk = { calls++ },
            incoming = { MutableSharedFlow() },
        )

        stream.write(byteArrayOf())

        assertEquals(0, calls)
    }

    @Test
    fun close_preventsSubsequentWrites(): Unit = runBlocking {
        val stream = GattByteStream(
            writeChunk = {},
            incoming = { MutableSharedFlow() },
        )
        stream.close()

        assertThrows(IllegalStateException::class.java) {
            runBlocking { stream.write(byteArrayOf(0x01)) }
        }
    }

    @Test
    fun streamTransportOverGattByteStream_reassemblesSplitAndCoalescedFrames() = runBlocking {
        val inbound = MutableSharedFlow<ByteArray>(extraBufferCapacity = 16)
        val outboundChunks = mutableListOf<ByteArray>()
        val stream = GattByteStream(
            writeChunk = { outboundChunks += it },
            incoming = { inbound },
            maxPayloadBytes = { 20 },
        )
        val codec = FramedStreamCodec(
            FramingSpec(
                header = 0x3E,
                trailer = 0x3C,
                escape = 0x3D,
                escapeMask = 0xEF,
                checksum = ChecksumSpec.legacy("sum8").copy(coverage = ChecksumCoverage.BODY),
                layout = FramingLayout(
                    messageTypeOffset = 0,
                    sequenceOffset = 1,
                    lengthOffset = 2,
                    lengthBytes = 4,
                    lengthByteOrder = Endianness.BIG,
                ),
                splitter = FrameSplitterSpec("delimited", 4096),
            ),
        )
        val transport = StreamTransport(stream, codec, Dispatchers.Unconfined)

        // Outbound frame larger than 20B splits into multiple ATT chunks.
        val largePacket = Packet(0x0C, 0, ByteArray(25) { it.toByte() })
        transport.write(codec.encode(largePacket))
        assertTrue(outboundChunks.size >= 2)
        assertTrue(outboundChunks.all { it.size <= 20 })

        // Inbound: packet1 split across two chunks + packet2 coalesced in the second chunk.
        val packet1 = Packet(0x0E, 1, ByteArray(22) { (it + 1).toByte() })
        val packet2 = Packet(0x0F, 0, byteArrayOf(0x7F, 0x01))
        val wire1 = codec.encode(packet1)
        val wire2 = codec.encode(packet2)

        val collected = mutableListOf<Packet>()
        val job = launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
            transport.packets().take(2).toList(collected)
        }
        inbound.emit(wire1.copyOfRange(0, 20))
        inbound.emit(wire1.copyOfRange(20, wire1.size) + wire2)

        withTimeout(2_000) { job.join() }
        assertEquals(2, collected.size)
        assertEquals(packet1.command, collected[0].command)
        assertArrayEquals(packet1.payload, collected[0].payload)
        assertEquals(packet2.command, collected[1].command)
        assertArrayEquals(packet2.payload, collected[1].payload)

        transport.close()
    }

    @Test
    fun gattByteStreamSource_hasNoHigherLayerImports() {
        val candidates = listOf(
            File("../definition-runtime/src/main/kotlin/com/Fusion/Btremix/core/bluetooth/GattByteStream.kt"),
            File("definition-runtime/src/main/kotlin/com/Fusion/Btremix/core/bluetooth/GattByteStream.kt"),
        )
        val source = candidates.firstOrNull(File::isFile)
            ?: error("Cannot locate GattByteStream.kt from ${File("").absolutePath}")
        val text = source.readText()
        assertFalse(text.contains("com.Fusion.Btremix.device"))
        assertFalse(text.contains("com.Fusion.Btremix.definition"))
        assertFalse(text.contains("com.Fusion.Btremix.protocol"))
    }
}
