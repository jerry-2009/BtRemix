package com.Fusion.Btremix.protocol.codec.framed

import com.Fusion.Btremix.definition.json.DefinitionJsonCodec
import com.Fusion.Btremix.definition.validator.DefinitionValidator
import com.Fusion.Btremix.protocol.FakeByteStream
import com.Fusion.Btremix.protocol.api.ChecksumAlgorithm
import com.Fusion.Btremix.protocol.api.ChecksumCoverage
import com.Fusion.Btremix.protocol.api.ChecksumSpec
import com.Fusion.Btremix.protocol.api.Endianness
import com.Fusion.Btremix.protocol.api.FrameLayoutSpec
import com.Fusion.Btremix.protocol.api.FrameSegmentRole
import com.Fusion.Btremix.protocol.api.FrameSegmentSpec
import com.Fusion.Btremix.protocol.api.FramingSpec
import com.Fusion.Btremix.protocol.api.Packet
import com.Fusion.Btremix.protocol.api.PacketMatcherSpec
import com.Fusion.Btremix.protocol.api.SegmentedFramingSpec
import com.Fusion.Btremix.protocol.api.StatusRuleSpec
import com.Fusion.Btremix.protocol.api.TransactionError
import com.Fusion.Btremix.protocol.api.TransactionRequest
import com.Fusion.Btremix.protocol.api.TransactionResult
import com.Fusion.Btremix.protocol.api.TransactionRuntime
import com.Fusion.Btremix.protocol.stream.StreamTransport
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SegmentedInboundAndStatusTest {
    @Test
    fun v6MultiInbound_splitsDistinctMagicsPopulatesLayoutIdAndStatusHeaders() {
        val definition = DefinitionJsonCodec.decode(v6MultiInboundJson)
        val codec = definition.protocolFactory().packetCodec as SegmentedFrameCodec
        val splitter = codec.accumulator()

        // Layout "response": AA 55 [cmd:1] [seq:2 LE] [len:1] [status:1] [payload]
        val responseWire = byteArrayOf(
            0xAA.toByte(), 0x55,
            0x10, // cmd
            0x34, 0x12, // seq = 0x1234
            0x02, // len = status(1) + payload(1)
            0x00, // status = 0
            0x42, // payload
        )
        // Layout "notify": BB 66 [cmd:1] [len:1] [payload]
        val notifyWire = byteArrayOf(
            0xBB.toByte(), 0x66,
            0x22, // cmd
            0x02, // len = payload(2)
            0x07, 0x08,
        )

        // Feed garbage + split first chunk + coalesced second chunk
        val combined = byteArrayOf(0x99.toByte(), 0x00) + responseWire + notifyWire
        val part1 = splitter.feed(combined.copyOfRange(0, 5))
        assertTrue(part1.isEmpty())
        val part2 = splitter.feed(combined.copyOfRange(5, combined.size))
        assertEquals(2, part2.size)

        val decodedResp = codec.decode(part2[0])
        assertEquals(0x10, decodedResp.command)
        assertEquals(0x1234, decodedResp.sequence)
        assertEquals(mapOf("status" to 0), decodedResp.headers)
        assertEquals("response", decodedResp.layoutId)
        assertEquals(listOf<Byte>(0x42), decodedResp.payload.toList())

        val decodedNotify = codec.decode(part2[1])
        assertEquals(0x22, decodedNotify.command)
        assertEquals(null, decodedNotify.sequence)
        assertEquals(emptyMap<String, Int>(), decodedNotify.headers)
        assertEquals("notify", decodedNotify.layoutId)
        assertEquals(listOf<Byte>(0x07, 0x08), decodedNotify.payload.toList())

        // PacketMatcherSpec filters by layoutId and headers
        assertTrue(
            PacketMatcherSpec(layoutId = "response", headers = mapOf("status" to 0))
                .matches(decodedResp, requestSequence = null),
        )
        assertTrue(
            !PacketMatcherSpec(layoutId = "notify")
                .matches(decodedResp, requestSequence = null),
        )
    }

    @Test
    fun v5StatusSegment_remainsOpaqueAndDoesNotPopulatePacketHeaders() {
        val definition = DefinitionJsonCodec.decode(v5WithStatusSegmentJson)
        val codec = definition.protocolFactory().packetCodec as SegmentedFrameCodec
        // Response: FE DC [cmd=0x0E] [status=0x05] [len=0x0001 BE] [payload=0x77] EF
        val wire = byteArrayOf(
            0xFE.toByte(), 0xDC.toByte(),
            0x0E,
            0x05,
            0x00, 0x01,
            0x77,
            0xEF.toByte(),
        )
        val packet = codec.decode(wire)
        assertEquals(Packet(0x0E, null, byteArrayOf(0x77)), packet)
        assertTrue(packet.headers.isEmpty())
        assertEquals(null, packet.layoutId)
    }

    @Test
    fun transactionRuntime_statusRuleFailsFastWithoutRetrying(): Unit = runBlocking {
        val definition = DefinitionJsonCodec.decode(v6MultiInboundJson)
        val codec = definition.protocolFactory().packetCodec as SegmentedFrameCodec
        val stream = FakeByteStream()
        val transport = StreamTransport(stream, codec, Dispatchers.Unconfined)
        val runtime = TransactionRuntime(transport, codec, codec)

        val request = definition.protocolFactory().transaction("getInfo").copy(retries = 3)
        // Simulate peer returning non-zero status=0x03 immediately
        val errorResponse = byteArrayOf(
            0xAA.toByte(), 0x55,
            0x90.toByte(),
            0x00, 0x00, // seq=0
            0x01, // len=1 (status only)
            0x03, // non-zero status -> ProtocolStatusError
        )
        stream.onWrite = {
            stream.emit(errorResponse)
        }
        val result = runtime.execute(request)
        assertTrue(result is TransactionResult.Failure)
        val error = (result as TransactionResult.Failure).error
        assertTrue(error is TransactionError.ProtocolStatusError)
        val statusErr = error as TransactionError.ProtocolStatusError
        assertEquals("status", statusErr.header)
        assertEquals(0x03, statusErr.statusCode)
        // failFast = true -> only 1 write despite retries = 3
        assertEquals(1, stream.writes.size)
        transport.close()
    }

    @Test
    fun magiclessSinglePacketLayout_decodesAndValidatesOnlyInV6() {
        val magiclessLayout = FrameLayoutSpec(
            listOf(
                FrameSegmentSpec(FrameSegmentRole.COMMAND, width = 1, includeInChecksum = true),
                FrameSegmentSpec(FrameSegmentRole.LENGTH, width = 1, includeInChecksum = true),
                FrameSegmentSpec(FrameSegmentRole.PAYLOAD, includeInLength = true, includeInChecksum = true),
                FrameSegmentSpec(FrameSegmentRole.CHECKSUM, width = 1),
            ),
        )
        val spec = FramingSpec(
            checksum = ChecksumSpec(ChecksumAlgorithm.SUM8, coverage = ChecksumCoverage.SEGMENTS),
            segmented = SegmentedFramingSpec(magiclessLayout, magiclessLayout),
            allowSequence16 = true,
            requireMagic = false,
        )
        val codec = SegmentedFrameCodec(spec)
        val encoded = codec.encode(Packet(0x05, payload = byteArrayOf(0x11, 0x22)))
        assertEquals(Packet(0x05, payload = byteArrayOf(0x11, 0x22)), codec.decode(encoded))

        val v5Bad = DefinitionJsonCodec.decode(
            v6MultiInboundJson
                .replace("\"schemaVersion\": 6,", "\"schemaVersion\": 5,")
                .replace("\"statusRule\": { \"header\": \"status\", \"ok\": 0, \"failFast\": true },", ""),
            validate = false,
        )
        val v5Errors = DefinitionValidator.validate(v5Bad)
        assertTrue(v5Errors.any { it.path == "protocol.framing.inbound" })
    }

    private val v6MultiInboundJson = """
        {
          "manifest": {
            "id": "test.segmented.inbound",
            "displayName": "Segmented Inbound",
            "version": "1.0.0",
            "schemaVersion": 6,
            "requires": ["framing.segmented", "framing.inboundLayouts", "framing.statusRule"],
            "matchers": [{ "type": "namePrefix", "value": "Seg" }]
          },
          "protocol": {
            "transport": {
              "type": "rfcomm",
              "service": "00001101-0000-1000-8000-00805f9b34fb"
            },
            "framing": {
              "codec": "segmented",
              "splitter": { "function": "lengthPrefixed", "maxFrameBytes": 256 },
              "request": [
                { "role": "magic", "width": 2, "hex": "AA 55" },
                { "role": "command", "width": 1 },
                { "role": "sequence", "width": 2, "order": "little" },
                { "role": "length", "width": 1 },
                { "role": "payload", "inLength": true }
              ],
              "inbound": {
                "response": [
                  { "role": "magic", "width": 2, "hex": "AA 55" },
                  { "role": "command", "width": 1 },
                  { "role": "sequence", "width": 2, "order": "little" },
                  { "role": "length", "width": 1 },
                  { "role": "status", "name": "status", "width": 1, "inLength": true },
                  { "role": "payload", "inLength": true }
                ],
                "notify": [
                  { "role": "magic", "width": 2, "hex": "BB 66" },
                  { "role": "command", "width": 1 },
                  { "role": "length", "width": 1 },
                  { "role": "payload", "inLength": true }
                ]
              }
            },
            "transactions": {
              "getInfo": {
                "requestCommand": 16,
                "expectedCommand": 144,
                "timeoutMs": 300,
                "statusRule": { "header": "status", "ok": 0, "failFast": true },
                "matcher": { "command": 144, "sequence": "request", "layoutId": "response" }
              }
            }
          }
        }
    """.trimIndent()

    private val v5WithStatusSegmentJson = """
        {
          "manifest": {
            "id": "test.segmented.v5",
            "displayName": "Segmented v5",
            "version": "1.0.0",
            "schemaVersion": 5,
            "matchers": [{ "type": "namePrefix", "value": "Seg5" }]
          },
          "protocol": {
            "transport": {
              "type": "rfcomm",
              "service": "00001101-0000-1000-8000-00805f9b34fb"
            },
            "framing": {
              "codec": "segmented",
              "splitter": { "function": "lengthPrefixed", "maxFrameBytes": 256 },
              "request": [
                { "role": "magic", "width": 2, "hex": "FE DC" },
                { "role": "command", "width": 1 },
                { "role": "length", "width": 2, "order": "big" },
                { "role": "payload", "inLength": true },
                { "role": "constant", "width": 1, "hex": "EF" }
              ],
              "response": [
                { "role": "magic", "width": 2, "hex": "FE DC" },
                { "role": "command", "width": 1 },
                { "role": "status", "width": 1 },
                { "role": "length", "width": 2, "order": "big" },
                { "role": "payload", "inLength": true },
                { "role": "constant", "width": 1, "hex": "EF" }
              ]
            }
          }
        }
    """.trimIndent()
}
