package com.Fusion.Btremix.definition.session

import com.Fusion.Btremix.core.bluetooth.api.BleDevice
import com.Fusion.Btremix.definition.api.UiNode
import com.Fusion.Btremix.definition.api.effectiveEnumValues
import com.Fusion.Btremix.definition.json.DefinitionJsonCodec
import com.Fusion.Btremix.device.runtime.ActionResult
import com.Fusion.Btremix.device.runtime.DefaultDeviceRuntime
import com.Fusion.Btremix.device.runtime.DeviceAction
import com.Fusion.Btremix.device.runtime.DeviceLifecycleState
import com.Fusion.Btremix.device.runtime.StateChange
import com.Fusion.Btremix.device.runtime.StateSource
import com.Fusion.Btremix.device.runtime.StateValue
import com.Fusion.Btremix.protocol.api.Packet
import com.Fusion.Btremix.protocol.codec.framed.SegmentedFrameCodec
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class InboundDecoderTest {
    private val clock = Clock.fixed(Instant.parse("2026-10-03T00:00:00Z"), ZoneOffset.UTC)

    @Test
    fun inboundDecoder_atomicallyUpdatesSixStatesWithSingleSnapshot_andRespectsSkipWhenAndMissingTag(): Unit = runBlocking {
        withTimeout(5_000) {
            val definition = DefinitionJsonCodec.decode(v6DefinitionJson)
            val codec = definition.protocolFactory().packetCodec as SegmentedFrameCodec
            val connection = FakeRfcommConnection(name = "TestBuds")
            val factory = DefinitionSessionFactory(
                runtime = DefaultDeviceRuntime(clock),
                dispatcher = Dispatchers.Unconfined,
            )
            val session = factory.openStream(BleDevice("AA:BB:CC:DD:EE:01", "TestBuds"), connection, definition)
            assertEquals(DeviceLifecycleState.Ready, session.lifecycle.value)

            // Seed right battery with a prior value so we can verify 0xFF offline sentinel does not overwrite it.
            session.state.set("battery.right", StateValue.IntValue(65), StateSource.NOTIFICATION)

            val snapshots = mutableListOf<Map<String, StateValue>>()
            val snapshotJob = launch(Dispatchers.Unconfined) {
                session.state.entries.collect { entries ->
                    snapshots += entries.mapValues { (_, e) -> e.value }
                }
            }
            val collectedChanges = async(start = CoroutineStart.UNDISPATCHED) {
                session.state.changes.take(6).toList()
            }

            // LTV payload with Tag 0x07 (len = 1 + 3 = 4): L=80 (charging=0), R=0xFF (sentinel/offline), C=55 (charging=1 -> 0xB7 = 183)
            // Preceded by unknown tag 0x19 (len = 2, val = 0xAA) and status byte 0x00 at offset 0 of message?
            // Note: rcspBatteryLtv has offset=1 (skips opcode byte 0x02 at payload[0]), leaving LTV at payload[1..]
            val payload = byteArrayOf(
                0x02, // opcode byte skipped by offset=1
                0x02, 0x19, 0xAA.toByte(), // unknown extra LTV
                0x04, 0x07, 80, 70, 0xB7.toByte(), // tag 0x07: L=80, R=70, C=55+charging(128)
            )
            val beforeBatchCount = snapshots.size
            connection.emit(codec.encodeResponse(Packet(command = 0x0E, payload = payload)))

            val changes: List<StateChange> = collectedChanges.await()
            assertEquals(6, changes.size)
            assertEquals("Single atomic snapshot emission expected for 6 states", beforeBatchCount + 1, snapshots.size)

            assertEquals(StateValue.IntValue(80), session.state.value("battery.left"))
            assertEquals(StateValue.BooleanValue(false), session.state.value("charging.left"))
            assertEquals(StateValue.IntValue(70), session.state.value("battery.right"))
            assertEquals(StateValue.BooleanValue(false), session.state.value("charging.right"))
            assertEquals(StateValue.IntValue(55), session.state.value("battery.case"))
            assertEquals(StateValue.BooleanValue(true), session.state.value("charging.case"))

            // Now emit with Tag 0x00 and Right = 0xFF (sentinel): right battery & charging.right MUST NOT be overwritten!
            val offlinePayload = byteArrayOf(
                0x02,
                0x04, 0x00, 75, 0xFF.toByte(), 54,
            )
            connection.emit(codec.encodeResponse(Packet(command = 0x0E, payload = offlinePayload)))
            assertEquals(StateValue.IntValue(75), session.state.value("battery.left"))
            assertEquals(StateValue.IntValue(70), session.state.value("battery.right")) // untouched!
            assertEquals(StateValue.BooleanValue(false), session.state.value("charging.right")) // untouched!
            assertEquals(StateValue.IntValue(54), session.state.value("battery.case"))

            // Emit without tag 0x07 or 0x00 -> DecodeOutcome.Skipped(TAG_NOT_FOUND), no failure recorded
            val missingTagPayload = byteArrayOf(0x02, 0x02, 0x19, 0x11)
            val support = DeclarativeProtocolSupport(definition, clock) { k -> session.state.value(k) }
            val outcome = support.decodeInbound(definition.protocol.inboundDecoders.getValue("battery.tlv"), missingTagPayload)
            assertEquals(DecodeOutcome.Skipped(DecodeSkipReason.TAG_NOT_FOUND), outcome)

            snapshotJob.cancel()
            session.close()
        }
    }

    @Test
    fun responseMessage_outboundDefaults_argOrPatch_andBidirectionalEnums(): Unit = runBlocking {
        withTimeout(5_000) {
            val definition = DefinitionJsonCodec.decode(v6DefinitionJson)
            val codec = definition.protocolFactory().packetCodec as SegmentedFrameCodec
            val connection = FakeRfcommConnection(name = "TestBuds")

            val sentPackets = mutableListOf<Packet>()
            connection.onWrite = { bytes ->
                val req = codec.decodeRequest(bytes)
                sentPackets += req
                when (req.command) {
                    0x20 -> {
                        // Response to anc.get: [modeCode=2 (transparency), level=14]
                        connection.emit(codec.encodeResponse(Packet(command = 0xA0, payload = byteArrayOf(0x02, 14))))
                    }
                    0x21 -> {
                        // Response to anc.set: echoes [modeCode, level]
                        val echo = byteArrayOf(req.payload[1], req.payload[2])
                        connection.emit(codec.encodeResponse(Packet(command = 0xA1, payload = echo)))
                    }
                }
            }

            // Segmented node omitted options -> derived from ancMode enumRef
            val segmented = definition.ui.children.single { it is UiNode.Segmented } as UiNode.Segmented
            assertTrue(segmented.options.isEmpty())
            assertEquals(listOf("off", "anc", "transparency"), definition.states.getValue("ancMode").effectiveEnumValues(definition.enums).keys.toList())

            val factory = DefinitionSessionFactory(
                runtime = DefaultDeviceRuntime(clock),
                dispatcher = Dispatchers.Unconfined,
            )
            val session = factory.openStream(BleDevice("AA:BB:CC:DD:EE:02", "TestBuds"), connection, definition)

            // 1. Declarative action using responseMessage + action.result referencing msg.mode
            val getResult = session.execute(DeviceAction("anc.fetch"))
            assertTrue(getResult is ActionResult.Success)
            assertEquals(StateValue.StringValue("transparency"), (getResult as ActionResult.Success).value)
            assertEquals(StateValue.StringValue("transparency"), session.state.value("ancMode"))

            // 2. Scripted step using intoParsed
            val scriptResult = session.execute(DeviceAction("anc.scriptLevel"))
            assertEquals(ActionResult.Success(StateValue.IntValue(14)), scriptResult)

            // 3. Patch action anc.setMode passes only {"value": "anc"}; header uses transaction.defaultArguments (0x68),
            //    level uses field.default ("state":"ancLevel" -> 10), mode uses action.arguments (encodeEnum -> 1).
            session.state.set("ancLevel", StateValue.IntValue(10), StateSource.RUNTIME)
            val setModeResult = session.execute(DeviceAction("anc.setMode", mapOf("value" to StateValue.StringValue("anc"))))
            assertEquals(ActionResult.Success(StateValue.StringValue("anc")), setModeResult)
            val modePacket = sentPackets.last()
            assertEquals(0x21, modePacket.command)
            // [header=0x68 (from tx defaultArguments), mode=1 (from action arg), level=10 (from state)]
            assertEquals(listOf(0x68, 0x01, 10), modePacket.payload.map { it.toInt() and 0xff })

            // 4. Patch action anc.setLevel passes only {"level": 18}; mode falls back via argOr("value", state("ancMode")) -> "anc" -> 1!
            val setLevelResult = session.execute(DeviceAction("anc.setLevel", mapOf("level" to StateValue.IntValue(18))))
            assertEquals(ActionResult.Success(StateValue.IntValue(18)), setLevelResult)
            val levelPacket = sentPackets.last()
            assertEquals(listOf(0x99, 0x01, 18), levelPacket.payload.map { it.toInt() and 0xff })

            session.close()
        }
    }

    private companion object {
        val v6DefinitionJson = """
            {
              "manifest": {
                "id": "test.inbound.v6",
                "displayName": "Test V6",
                "version": "1.0.0",
                "schemaVersion": 6,
                "runtimeApi": 2,
                "matchers": [{"type": "nameExact", "value": "TestBuds"}]
              },
              "enums": {
                "ancMode": [
                  {"code": 0, "key": "off", "label": "Off"},
                  {"code": 1, "key": "anc", "label": "ANC"},
                  {"code": 2, "key": "transparency", "label": "Transparency"}
                ]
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
                "tlvLayouts": {
                  "rcspBatteryLtv": {
                    "order": "ltv",
                    "tagWidth": 1,
                    "lengthWidth": 1,
                    "lengthScope": "typeAndValue",
                    "offset": 1
                  }
                },
                "messages": {
                  "batteryTlvPayload": {
                    "fields": [
                      {"name": "leftRaw", "type": "uint8"},
                      {"name": "rightRaw", "type": "uint8"},
                      {"name": "caseRaw", "type": "uint8"}
                    ]
                  },
                  "ancState": {
                    "fields": [
                      {"name": "mode", "type": "uint8"},
                      {"name": "level", "type": "uint8"}
                    ]
                  },
                  "setAnc": {
                    "fields": [
                      {"name": "header", "type": "uint8", "default": 16},
                      {"name": "mode", "type": "uint8", "default": {"encodeEnum": ["ancMode", {"argOr": ["value", {"state": "ancMode"}]}]}},
                      {"name": "level", "type": "uint8", "default": {"argOr": ["level", {"state": "ancLevel"}]}}
                    ]
                  }
                },
                "transactions": {
                  "anc.get": {
                    "requestCommand": 32,
                    "responseMessage": "ancState",
                    "matcher": {"command": 160}
                  },
                  "anc.set": {
                    "requestCommand": 33,
                    "requestMessage": "setAnc",
                    "responseMessage": "ancState",
                    "defaultArguments": {
                      "header": 104
                    },
                    "matcher": {"command": 161}
                  }
                },
                "inboundDecoders": {
                  "battery.tlv": {
                    "matcher": {"command": 14, "payloadPrefix": "02"},
                    "tlv": {"layout": "rcspBatteryLtv", "tags": [7, "0x00"]},
                    "message": "batteryTlvPayload",
                    "skipWhen": {
                      "battery.left": {"eq": [{"field": [{"var": "msg"}, "leftRaw"]}, 255]},
                      "charging.left": {"eq": [{"field": [{"var": "msg"}, "leftRaw"]}, 255]},
                      "battery.right": {"eq": [{"field": [{"var": "msg"}, "rightRaw"]}, 255]},
                      "charging.right": {"eq": [{"field": [{"var": "msg"}, "rightRaw"]}, 255]},
                      "battery.case": {"eq": [{"field": [{"var": "msg"}, "caseRaw"]}, 255]},
                      "charging.case": {"eq": [{"field": [{"var": "msg"}, "caseRaw"]}, 255]}
                    },
                    "writes": {
                      "battery.left": {"bitAnd": [{"field": [{"var": "msg"}, "leftRaw"]}, 127]},
                      "charging.left": {"eq": [{"bitAnd": [{"field": [{"var": "msg"}, "leftRaw"]}, 128]}, 128]},
                      "battery.right": {"bitAnd": [{"field": [{"var": "msg"}, "rightRaw"]}, 127]},
                      "charging.right": {"eq": [{"bitAnd": [{"field": [{"var": "msg"}, "rightRaw"]}, 128]}, 128]},
                      "battery.case": {"bitAnd": [{"field": [{"var": "msg"}, "caseRaw"]}, 127]},
                      "charging.case": {"eq": [{"bitAnd": [{"field": [{"var": "msg"}, "caseRaw"]}, 128]}, 128]}
                    }
                  }
                }
              },
              "states": {
                "ancMode": {"type": "enum", "enumRef": "ancMode", "default": "off"},
                "ancLevel": {"type": "integer", "default": 10},
                "battery.left": {"type": "integer"},
                "charging.left": {"type": "boolean"},
                "battery.right": {"type": "integer"},
                "charging.right": {"type": "boolean"},
                "battery.case": {"type": "integer"},
                "charging.case": {"type": "boolean"}
              },
              "actions": {
                "anc.fetch": {
                  "displayName": "Fetch ANC",
                  "transaction": "anc.get",
                  "resultState": "ancMode",
                  "result": {"decodeEnum": ["ancMode", {"field": [{"var": "response"}, "mode"]}]}
                },
                "anc.setMode": {
                  "displayName": "Set ANC mode",
                  "parameters": [{"name": "value", "type": "enum", "enumRef": "ancMode"}],
                  "transaction": "anc.set",
                  "arguments": {"mode": {"encodeEnum": ["ancMode", {"arg": "value"}]}},
                  "resultState": "ancMode",
                  "result": {"decodeEnum": ["ancMode", {"field": [{"var": "msg"}, "mode"]}]}
                },
                "anc.setLevel": {
                  "displayName": "Set ANC level",
                  "parameters": [{"name": "level", "type": "integer"}],
                  "transaction": "anc.set",
                  "defaults": {"header": 153},
                  "arguments": {"level": {"arg": "level"}},
                  "resultState": "ancLevel",
                  "result": {"field": [{"var": "msg"}, "level"]}
                },
                "anc.scriptLevel": {
                  "displayName": "Read ANC level via script",
                  "script": [
                    {"op": "session.request", "request": "anc.get", "intoParsed": "parsed"},
                    {"op": "return", "value": {"field": [{"var": "parsed"}, "level"]}}
                  ]
                }
              },
              "ui": {
                "children": [
                  {"type": "segmented", "state": "ancMode", "action": "anc.setMode"}
                ]
              }
            }
        """.trimIndent()
    }
}
