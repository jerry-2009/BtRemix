package com.Fusion.Btremix.protocol.stream

import com.Fusion.Btremix.protocol.FakeByteStream
import com.Fusion.Btremix.protocol.api.Endianness
import com.Fusion.Btremix.protocol.api.FrameLayoutSpec
import com.Fusion.Btremix.protocol.api.FrameSegmentRole
import com.Fusion.Btremix.protocol.api.FrameSegmentSpec
import com.Fusion.Btremix.protocol.api.FrameSplitterRegistry
import com.Fusion.Btremix.protocol.api.FrameSplitterSpec
import com.Fusion.Btremix.protocol.api.FramingSpec
import com.Fusion.Btremix.protocol.api.Packet
import com.Fusion.Btremix.protocol.api.ReassemblyMode
import com.Fusion.Btremix.protocol.api.ReassemblySpec
import com.Fusion.Btremix.protocol.api.SegmentedFramingSpec
import com.Fusion.Btremix.protocol.api.TransactionRequest
import com.Fusion.Btremix.protocol.api.TransactionResult
import com.Fusion.Btremix.protocol.api.TransactionRuntime
import com.Fusion.Btremix.protocol.codec.framed.SegmentedFrameCodec
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PacketReassemblerTest {
    @Test
    fun indicatorBitMode_reassemblesInterleavedGroupsAndStripsHeaders() {
        val reassembler = PacketReassembler(
            ReassemblySpec(
                mode = ReassemblyMode.INDICATOR_BIT,
                indicatorHeader = "frag",
                moreFragmentsMask = 0x01,
                stripHeaderBytes = 1,
                groupBy = listOf("command", "sequence"),
            ),
        )

        assertEquals(
            ReassemblyOutcome.Pending,
            reassembler.offer(Packet(0x10, 1, byteArrayOf(0xAA.toByte(), 1, 2), headers = mapOf("frag" to 0x01))),
        )
        // Interleaved second sequence
        assertEquals(
            ReassemblyOutcome.Pending,
            reassembler.offer(Packet(0x10, 2, byteArrayOf(0xBB.toByte(), 9), headers = mapOf("frag" to 0x01))),
        )
        // Final fragment for sequence 1
        val out1 = reassembler.offer(Packet(0x10, 1, byteArrayOf(0xAA.toByte(), 3, 4), headers = mapOf("frag" to 0x00)))
        assertTrue(out1 is ReassemblyOutcome.Complete)
        assertArrayEquals(byteArrayOf(1, 2, 3, 4), (out1 as ReassemblyOutcome.Complete).packet.payload)

        // Final fragment for sequence 2
        val out2 = reassembler.offer(Packet(0x10, 2, byteArrayOf(0xBB.toByte(), 10), headers = mapOf("frag" to 0x00)))
        assertTrue(out2 is ReassemblyOutcome.Complete)
        assertArrayEquals(byteArrayOf(9, 10), (out2 as ReassemblyOutcome.Complete).packet.payload)
    }

    @Test
    fun countAndIndexMode_reassemblesOutOfOrderFragments() {
        val reassembler = PacketReassembler(
            ReassemblySpec(
                mode = ReassemblyMode.COUNT_AND_INDEX,
                totalCountOffset = 0,
                indexOffset = 1,
                indexBase = 0,
                stripHeaderBytes = 2,
                groupBy = listOf("command"),
            ),
        )

        // Fragment 2 of 3 arrives first
        assertEquals(
            ReassemblyOutcome.Pending,
            reassembler.offer(Packet(0x20, payload = byteArrayOf(3, 2, 0x30, 0x31))),
        )
        // Fragment 0 of 3 arrives second
        assertEquals(
            ReassemblyOutcome.Pending,
            reassembler.offer(Packet(0x20, payload = byteArrayOf(3, 0, 0x10, 0x11))),
        )
        // Fragment 1 of 3 arrives last -> emits ordered 0, 1, 2
        val complete = reassembler.offer(Packet(0x20, payload = byteArrayOf(3, 1, 0x20)))
        assertTrue(complete is ReassemblyOutcome.Complete)
        assertArrayEquals(
            byteArrayOf(0x10, 0x11, 0x20, 0x30, 0x31),
            (complete as ReassemblyOutcome.Complete).packet.payload,
        )
    }

    @Test
    fun maxTotalBytesAndTimeoutEviction_protectAgainstIncompleteStreams() {
        var nowMs = 1_000L
        val reassembler = PacketReassembler(
            spec = ReassemblySpec(
                mode = ReassemblyMode.INDICATOR_BIT,
                indicatorHeader = "frag",
                moreFragmentsMask = 0x01,
                maxTotalBytes = 4,
                timeoutMs = 500L,
            ),
            clockMs = { nowMs },
        )

        // Overflow drops group
        assertEquals(
            ReassemblyOutcome.Pending,
            reassembler.offer(Packet(0x01, payload = byteArrayOf(1, 2, 3), headers = mapOf("frag" to 1))),
        )
        val dropped = reassembler.offer(Packet(0x01, payload = byteArrayOf(4, 5), headers = mapOf("frag" to 0)))
        assertTrue(dropped is ReassemblyOutcome.Dropped)

        // Timeout evicts stale partial buffer so subsequent final frame starts fresh
        assertEquals(
            ReassemblyOutcome.Pending,
            reassembler.offer(Packet(0x02, payload = byteArrayOf(9, 9), headers = mapOf("frag" to 1))),
        )
        nowMs += 600L
        val fresh = reassembler.offer(Packet(0x02, payload = byteArrayOf(7, 8), headers = mapOf("frag" to 0)))
        assertTrue(fresh is ReassemblyOutcome.Complete)
        assertArrayEquals(byteArrayOf(7, 8), (fresh as ReassemblyOutcome.Complete).packet.payload)
    }

    @Test
    fun streamTransportAndTransactionRuntime_receiveReassembledMultiFrameResponse(): Unit = runBlocking {
        val layout = FrameLayoutSpec(
            listOf(
                FrameSegmentSpec(FrameSegmentRole.MAGIC, width = 2, constant = byteArrayOf(0xAA.toByte(), 0x55)),
                FrameSegmentSpec(FrameSegmentRole.COMMAND, width = 1),
                FrameSegmentSpec(FrameSegmentRole.SEQUENCE, width = 1, order = Endianness.BIG),
                FrameSegmentSpec(FrameSegmentRole.STATUS, width = 1, name = "more"),
                FrameSegmentSpec(FrameSegmentRole.LENGTH, width = 1),
                FrameSegmentSpec(FrameSegmentRole.PAYLOAD, includeInLength = true),
            ),
        )
        val reassembly = ReassemblySpec(
            mode = ReassemblyMode.INDICATOR_BIT,
            indicatorHeader = "more",
            moreFragmentsMask = 0x01,
            groupBy = listOf("command", "sequence"),
        )
        val codec = SegmentedFrameCodec(
            FramingSpec(
                splitter = FrameSplitterSpec(function = FrameSplitterRegistry.LENGTH_PREFIXED),
                segmented = SegmentedFramingSpec(layout, layout),
                reassembly = reassembly,
            ),
        )
        val stream = FakeByteStream()
        val transport = StreamTransport(stream, codec, Dispatchers.Unconfined, reassembly = reassembly)
        val runtime = TransactionRuntime(transport, codec, codec)

        stream.onWrite = { frame: ByteArray ->
            val req = codec.decode(frame)
            stream.emit(
                codec.encode(
                    Packet(
                        command = 0x80,
                        sequence = req.sequence,
                        payload = byteArrayOf(1, 2, 3),
                        headers = mapOf("more" to 0x01),
                    ),
                ),
            )
            stream.emit(
                codec.encode(
                    Packet(
                        command = 0x80,
                        sequence = req.sequence,
                        payload = byteArrayOf(4, 5, 6),
                        headers = mapOf("more" to 0x00),
                    ),
                ),
            )
        }

        val result = runtime.execute(
            TransactionRequest(
                request = Packet(0x01, payload = byteArrayOf(0x00)),
                expectedCommand = 0x80,
                timeout = 500.milliseconds,
            ),
        )
        assertTrue(result is TransactionResult.Success)
        assertArrayEquals(
            byteArrayOf(1, 2, 3, 4, 5, 6),
            (result as TransactionResult.Success).response.payload,
        )
        transport.close()
    }
}
