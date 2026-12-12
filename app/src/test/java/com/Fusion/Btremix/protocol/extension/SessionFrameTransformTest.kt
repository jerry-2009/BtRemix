package com.Fusion.Btremix.protocol.extension

import com.Fusion.Btremix.core.bluetooth.api.BleDevice
import com.Fusion.Btremix.definition.json.DefinitionJsonCodec
import com.Fusion.Btremix.definition.session.DefinitionSessionFactory
import com.Fusion.Btremix.definition.session.FakeRfcommConnection
import com.Fusion.Btremix.device.runtime.ActionResult
import com.Fusion.Btremix.device.runtime.DefaultDeviceRuntime
import com.Fusion.Btremix.device.runtime.DeviceAction
import com.Fusion.Btremix.device.runtime.DeviceLifecycleState
import com.Fusion.Btremix.device.runtime.StateValue
import com.Fusion.Btremix.protocol.FakeByteStream
import com.Fusion.Btremix.protocol.api.FrameLayoutSpec
import com.Fusion.Btremix.protocol.api.FrameSegmentRole
import com.Fusion.Btremix.protocol.api.FrameSegmentSpec
import com.Fusion.Btremix.protocol.api.FrameSplitterRegistry
import com.Fusion.Btremix.protocol.api.FrameSplitterSpec
import com.Fusion.Btremix.protocol.api.FramingSpec
import com.Fusion.Btremix.protocol.api.Packet
import com.Fusion.Btremix.protocol.api.SegmentedFramingSpec
import com.Fusion.Btremix.protocol.api.SessionFrameTransformHolder
import com.Fusion.Btremix.protocol.codec.framed.SegmentedFrameCodec
import com.Fusion.Btremix.protocol.stream.BadFrameDiagnostic
import com.Fusion.Btremix.protocol.stream.StreamTransport
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionFrameTransformTest {
    private val clock = Clock.fixed(Instant.parse("2026-10-03T00:00:00Z"), ZoneOffset.UTC)

    @Test
    fun v2Extension_receivesConfig_returnsStructuredValues_andInstallsPacketPayloadCipher(): Unit = runBlocking {
        withTimeout(5_000) {
            val closedFlag = AtomicBoolean(false)
            val seenConfig = mutableMapOf<String, ExtensionValue>()
            val cipherExt = object : ProtocolExtension {
                override val id = "test.v2.cipher"
                override val apiVersion = ProtocolExtension.API_VERSION_2
                override val entries = setOf("handshake")
                override fun create(runtime: ExtensionRuntime): ProtocolExtensionInstance {
                    seenConfig.putAll(runtime.config)
                    val xorKey = ((runtime.config["xorKey"] as? ExtensionValue.Int64)?.value ?: 0L).toInt()
                    return object : ProtocolExtensionInstance {
                        override suspend fun execute(
                            entry: String,
                            input: ByteArray,
                            io: ControlledProtocolIo,
                        ): ExtensionResult {
                            val transform = object : SessionFrameTransform {
                                override val scope = TransformScope.PACKET_PAYLOAD
                                override fun onOutbound(context: FrameTransformContext): ByteArray =
                                    if (context.command == 0x20) {
                                        ByteArray(context.bytes.size) { i -> (context.bytes[i].toInt() xor xorKey).toByte() }
                                    } else {
                                        context.bytes
                                    }

                                override fun onInbound(context: FrameTransformContext): ByteArray =
                                    if (context.command == 0xA0) {
                                        ByteArray(context.bytes.size) { i -> (context.bytes[i].toInt() xor xorKey).toByte() }
                                    } else {
                                        context.bytes
                                    }

                                override fun close() {
                                    closedFlag.set(true)
                                }
                            }
                            return ExtensionResult.Success(
                                output = input,
                                values = mapOf("keyId" to ExtensionValue.Int64(42L), "cipher" to ExtensionValue.Text("xor")),
                                frameTransform = transform,
                            )
                        }
                    }
                }
            }

            val registry = ProtocolExtensionRegistry(listOf(cipherExt))
            val definition = DefinitionJsonCodec.decode(extensionV2Json, extensionRegistry = registry)
            val codec = definition.protocolFactory().packetCodec as SegmentedFrameCodec
            val connection = FakeRfcommConnection(name = "CipherBuds")
            val observedWirePayloads = mutableListOf<ByteArray>()
            connection.onWrite = { bytes ->
                val pkt = codec.decodeRequest(bytes)
                if (pkt.command == 0x20) {
                    observedWirePayloads += pkt.payload.clone()
                    // Reply with same encrypted payload (peer echoes encrypted bytes)
                    connection.emit(codec.encodeResponse(Packet(0xA0, payload = pkt.payload)))
                }
            }

            val factory = DefinitionSessionFactory(
                runtime = DefaultDeviceRuntime(clock),
                dispatcher = Dispatchers.Unconfined,
                extensionRegistry = registry,
            )
            val session = factory.openStream(BleDevice("AA:BB:CC:DD:EE:03", "CipherBuds"), connection, definition)
            assertEquals(DeviceLifecycleState.Ready, session.lifecycle.value)
            assertEquals(ExtensionValue.Int64(0x5AL), seenConfig["xorKey"])
            assertEquals(StateValue.LongValue(42L), session.state.value("sessionKeyId"))

            // ping action sends [0x11, 0x22] -> wire payload must be XOR 0x5A -> [0x4B, 0x78],
            // response comes back encrypted [0x4B, 0x78] -> decrypted to [0x11, 0x22] -> raw[1] == 0x22!
            val result = session.execute(DeviceAction("ping"))
            assertEquals(ActionResult.Success(StateValue.IntValue(0x22)), result)
            assertArrayEquals(byteArrayOf(0x4B, 0x78), observedWirePayloads.single())

            session.close()
            assertTrue("SessionFrameTransform.close() must run on session close", closedFlag.get())
        }
    }

    @Test
    fun encryptedSpan_andSandboxRejection_doNotKillStreamReaderCoroutine(): Unit = runBlocking {
        withTimeout(5_000) {
            val framing = FramingSpec(
                splitter = FrameSplitterSpec(function = FrameSplitterRegistry.LENGTH_PREFIXED),
                segmented = SegmentedFramingSpec(
                    request = FrameLayoutSpec(
                        listOf(
                            FrameSegmentSpec(FrameSegmentRole.MAGIC, width = 1, constant = byteArrayOf(0xAA.toByte())),
                            FrameSegmentSpec(FrameSegmentRole.LENGTH, width = 1, includeInLength = false),
                            FrameSegmentSpec(FrameSegmentRole.COMMAND, width = 1, includeInLength = true),
                            FrameSegmentSpec(FrameSegmentRole.PAYLOAD, includeInLength = true),
                        ),
                    ),
                    response = FrameLayoutSpec(
                        listOf(
                            FrameSegmentSpec(FrameSegmentRole.MAGIC, width = 1, constant = byteArrayOf(0xBB.toByte())),
                            FrameSegmentSpec(FrameSegmentRole.LENGTH, width = 1, includeInLength = false),
                            FrameSegmentSpec(FrameSegmentRole.COMMAND, width = 1, includeInLength = true),
                            FrameSegmentSpec(FrameSegmentRole.PAYLOAD, includeInLength = true),
                        ),
                    ),
                ),
            )
            val codec = SegmentedFrameCodec(framing)
            val holder = SessionFrameTransformHolder()
            holder.install(
                object : SessionFrameTransform {
                    override val scope = TransformScope.ENCRYPTED_SPAN
                    override fun onInbound(context: FrameTransformContext): ByteArray {
                        val span = context.bytes.clone()
                        if (span[2] == 0xFF.toByte()) error("simulated decrypt failure")
                        if (span[2] == 0xFE.toByte()) return ByteArray(SessionFrameTransformHolder.MAX_TRANSFORM_BYTES + 1)
                        // Decrypt command + payload bytes after [magic(1), len(1)]
                        for (i in 2 until span.size) span[i] = (span[i].toInt() xor 0x33).toByte()
                        return span
                    }
                },
            )

            val stream = FakeByteStream()
            val transport = StreamTransport(stream, codec, Dispatchers.Unconfined, transformHolder = holder)
            val packets = mutableListOf<Packet>()
            val badFrames = mutableListOf<BadFrameDiagnostic>()
            val packetJob = launch(Dispatchers.Unconfined) { transport.packets().collect { packets += it } }
            val badJob = launch(Dispatchers.Unconfined) { transport.badFrameEvents.collect { badFrames += it } }
            stream.awaitSubscriber()

            // 1. Frame triggering transform exception -> BadFrameDiagnostic
            stream.emit(byteArrayOf(0xBB.toByte(), 0x02, 0xFF.toByte(), 0x01))
            // 2. Frame exceeding 8 KB limit -> BadFrameDiagnostic
            stream.emit(byteArrayOf(0xBB.toByte(), 0x02, 0xFE.toByte(), 0x01))
            // 3. Subsequent valid encrypted frame: plaintext [BB, 03, cmd=0x0E, 0x12, 0x34] -> xor 0x33 from idx 2 -> [BB, 03, 0x3D, 0x21, 0x07]
            val deferredValid = async(start = CoroutineStart.UNDISPATCHED) { transport.packets().first() }
            stream.emit(byteArrayOf(0xBB.toByte(), 0x03, (0x0E xor 0x33).toByte(), (0x12 xor 0x33).toByte(), (0x34 xor 0x33).toByte()))
            val decoded = deferredValid.await()
            yield()

            assertEquals(2L, transport.badFrameCount)
            assertEquals(2, badFrames.size)
            assertEquals(0x0E, decoded.command)
            assertArrayEquals(byteArrayOf(0x12, 0x34), decoded.payload)

            packetJob.cancel()
            badJob.cancel()
            holder.close()
            transport.close()
        }
    }

    private companion object {
        val extensionV2Json = """
            {
              "manifest": {
                "id": "test.ext.v2",
                "displayName": "Cipher Buds",
                "version": "1.0.0",
                "schemaVersion": 6,
                "runtimeApi": 2,
                "extensions": [
                  {
                    "id": "test.v2.cipher",
                    "apiVersion": 2,
                    "entry": "handshake",
                    "config": { "xorKey": 90 }
                  }
                ],
                "matchers": [{"type": "nameExact", "value": "CipherBuds"}]
              },
              "protocol": {
                "transport": {
                  "type": "rfcomm",
                  "service": "00001101-0000-1000-8000-00805f9b34fb"
                },
                "framing": {
                  "codec": "segmented",
                  "splitter": {"function": "lengthPrefixed"},
                  "request": [
                    {"role": "magic", "width": 1, "hex": "AA"},
                    {"role": "command", "width": 1},
                    {"role": "length", "width": 1},
                    {"role": "payload", "inLength": true}
                  ],
                  "response": [
                    {"role": "magic", "width": 1, "hex": "BB"},
                    {"role": "command", "width": 1},
                    {"role": "length", "width": 1},
                    {"role": "payload", "inLength": true}
                  ]
                },
                "transactions": {
                  "ping": {
                    "requestCommand": 32,
                    "requestPayload": "11 22",
                    "matcher": {"command": 160}
                  }
                },
                "initialize": [
                  {
                    "required": true,
                    "program": [
                      {"op": "extension.execute", "extension": "test.v2.cipher", "entry": "handshake", "input": {"hex": "01"}, "timeoutMs": 1000, "intoValues": "extOut"},
                      {"op": "state.set", "key": "sessionKeyId", "value": {"field": [{"var": "extOut"}, "keyId"]}}
                    ]
                  }
                ]
              },
              "states": {
                "sessionKeyId": {"type": "integer"},
                "echoByte": {"type": "integer"}
              },
              "actions": {
                "ping": {
                  "displayName": "Ping",
                  "transaction": "ping",
                  "resultState": "echoByte",
                  "result": {"at": [{"var": "raw"}, 1]}
                }
              }
            }
        """.trimIndent()
    }
}
