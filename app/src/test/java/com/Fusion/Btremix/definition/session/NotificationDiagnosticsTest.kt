package com.Fusion.Btremix.definition.session

import com.Fusion.Btremix.core.activity.ActivityKind
import com.Fusion.Btremix.core.activity.ActivityRepository
import com.Fusion.Btremix.core.bluetooth.api.BleDevice
import com.Fusion.Btremix.core.logging.InMemoryLogger
import com.Fusion.Btremix.definition.json.DefinitionJsonCodec
import com.Fusion.Btremix.device.runtime.DefaultDeviceRuntime
import com.Fusion.Btremix.device.runtime.DeviceEvent
import com.Fusion.Btremix.device.runtime.StateValue
import com.Fusion.Btremix.protocol.api.Packet
import com.Fusion.Btremix.protocol.codec.framed.SegmentedFrameCodec
import com.Fusion.Btremix.ui.explorer.MonitorDirection
import com.Fusion.Btremix.ui.explorer.MonitorEntry
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationDiagnosticsTest {
    private val clock = Clock.fixed(Instant.parse("2026-10-03T00:00:00Z"), ZoneOffset.UTC)

    @Test
    fun throttlingAndRingBuffer_enforceFirstFiveThenOnePerFifty_andCap64(): Unit {
        val recorder = DecodeDiagnosticsRecorder(clock)
        val emitted = mutableListOf<DecodeDiagnosticEvent>()
        val hugePayload = ByteArray(100) { it.toByte() }
        val preview = DecodeOutcome.preview(hugePayload)
        assertEquals(DecodeOutcome.MAX_PREVIEW_BYTES, preview.size)

        // First decoder: emit 60 failures -> failures 1..5 and 55 are emitted; 6..54 and 56..60 throttled
        repeat(60) {
            recorder.record(DecodeOutcome.Failed("notify:a", "a", "bad frame", preview))?.let { emitted += it }
        }
        assertEquals(listOf(1L, 2L, 3L, 4L, 5L, 55L), emitted.map { it.failureCountForDecoder })
        assertEquals(60L, recorder.decodeFailureCount.get())

        // Emit 70 distinct decoders to overflow the 64-entry ring buffer -> total size caps at 64
        repeat(70) { idx ->
            assertNotNull(recorder.record(DecodeOutcome.Failed("decoder:$idx", null, "err $idx", byteArrayOf(1))))
        }
        assertEquals(DecodeDiagnosticsRecorder.RING_CAPACITY, recorder.recentEvents().size)
        assertEquals("decoder:6", recorder.recentEvents().first().decoderId)
        assertEquals("decoder:69", recorder.recentEvents().last().decoderId)
        assertNull(recorder.record(DecodeOutcome.Failed("notify:a", "a", "throttled 61st", preview)))
    }

    @Test
    fun malformedInboundPayload_emitsDiagnosticToActivityAndMonitor_andKeepsCoroutinesAlive(): Unit = runBlocking {
        withTimeout(5_000) {
            val definition = DefinitionJsonCodec.decode(diagDefinitionJson)
            val codec = definition.protocolFactory().packetCodec as SegmentedFrameCodec
            val connection = FakeRfcommConnection(name = "DiagBuds")
            val factory = DefinitionSessionFactory(
                runtime = DefaultDeviceRuntime(clock),
                dispatcher = Dispatchers.Unconfined,
            )
            val session = factory.openStream(BleDevice("AA:BB:CC:DD:EE:04", "DiagBuds"), connection, definition)

            val activityRepo = ActivityRepository(InMemoryLogger(), clock = clock)
            val eventDeferred = async(start = CoroutineStart.UNDISPATCHED) {
                session.events.first { it is DeviceEvent.DecodeDiagnostic }
            }
            val eventForwarder = launch(Dispatchers.Unconfined) {
                session.events.collect { activityRepo.recordEvent(session.device.id, it) }
            }

            // 1. Malformed short payload triggers index out of bounds during decode
            connection.emit(codec.encodeResponse(Packet(command = 0x0E, payload = byteArrayOf(0x01))))
            val diagEvent = eventDeferred.await() as DeviceEvent.DecodeDiagnostic
            assertEquals("notify:battery", diagEvent.decoderId)
            assertEquals("battery", diagEvent.stateKey)
            assertEquals(1L, diagEvent.failureCount)

            val activities = activityRepo.entries.first()
            assertTrue(activities.any { it.kind == ActivityKind.ERROR && it.title == "解码失败" && it.detail!!.contains("notify:battery") })

            val monitorEntry = MonitorEntry(
                timestamp = diagEvent.timestamp,
                direction = MonitorDirection.DIAGNOSTIC,
                serviceUuid = UUID(0L, 0L),
                characteristicUuid = UUID(0L, 0L),
                payload = diagEvent.payloadPreview,
                detail = "${diagEvent.decoderId}: ${diagEvent.error}",
            )
            assertTrue(monitorEntry.matches("diagnostic"))
            assertTrue(monitorEntry.matches("notify:battery"))

            // 2. Notification subscription coroutine MUST remain alive and decode subsequent valid frame!
            connection.emit(codec.encodeResponse(Packet(command = 0x0E, payload = byteArrayOf(0x01, 0x00, 88))))
            assertEquals(StateValue.IntValue(88), session.state.value("battery"))

            eventForwarder.cancel()
            session.close()
        }
    }

    private companion object {
        val diagDefinitionJson = """
            {
              "manifest": {
                "id": "test.diag.v6",
                "displayName": "Diag Buds",
                "version": "1.0.0",
                "schemaVersion": 6,
                "runtimeApi": 2,
                "matchers": [{"type": "nameExact", "value": "DiagBuds"}]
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
                }
              },
              "states": {
                "battery": {
                  "type": "integer",
                  "notify": {
                    "matcher": {"command": 14},
                    "decode": {"at": [{"var": "raw"}, 2]}
                  }
                }
              },
              "actions": {}
            }
        """.trimIndent()
    }
}
