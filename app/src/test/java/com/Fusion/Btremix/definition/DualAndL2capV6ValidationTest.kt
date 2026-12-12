package com.Fusion.Btremix.definition

import com.Fusion.Btremix.definition.json.DefinitionJsonCodec
import com.Fusion.Btremix.definition.validator.DefinitionValidator
import org.junit.Assert.assertTrue
import org.junit.Test

class DualAndL2capV6ValidationTest {
    @Test
    fun v5Schema_rejectsL2capDualFallbackChannelsAndBootstrapPhase() {
        val l2capV5 = DefinitionJsonCodec.decode(
            validL2capJson.replace("\"schemaVersion\": 6,", "\"schemaVersion\": 5,"),
            validate = false,
        )
        val l2capErrors = DefinitionValidator.validate(l2capV5)
        assertTrue(l2capErrors.any { it.path == "protocol.transport.type" })
        assertTrue(l2capErrors.any { it.path == "protocol.transport.psm" })

        val rfcommFallbackV5 = DefinitionJsonCodec.decode(
            validRfcommFallbackJson.replace("\"schemaVersion\": 6,", "\"schemaVersion\": 5,"),
            validate = false,
        )
        val rfcommErrors = DefinitionValidator.validate(rfcommFallbackV5)
        assertTrue(rfcommErrors.any { it.path == "protocol.transport.fallbackChannels" })
    }

    @Test
    fun v6Schema_acceptsRfcommFallbackL2capDualConcurrentAndDualHandoff() {
        listOf(
            validRfcommFallbackJson,
            validL2capJson,
            validDualConcurrentJson,
            validDualHandoffJson,
        ).forEach { json ->
            val errors = DefinitionValidator.validate(DefinitionJsonCodec.decode(json))
            assertTrue("Expected zero errors, got $errors", errors.isEmpty())
        }
    }

    @Test
    fun v6Schema_rejectsInvalidFallbackChannelsDualConfigAndDynamicStates() {
        val badFallback = DefinitionJsonCodec.decode(
            validRfcommFallbackJson.replace("[4, 9]", "[0, 31, 4, 4]"),
            validate = false,
        )
        val badFallbackErrors = DefinitionValidator.validate(badFallback)
        assertTrue(badFallbackErrors.any { it.path == "protocol.transport.fallbackChannels[0]" })
        assertTrue(badFallbackErrors.any { it.path == "protocol.transport.fallbackChannels[1]" })
        assertTrue(badFallbackErrors.any { it.path == "protocol.transport.fallbackChannels" })

        val badHandoff = DefinitionJsonCodec.decode(
            validDualHandoffJson
                .replace("\"primaryChannel\": \"spp\",", "\"primaryChannel\": \"ble\",")
                .replace("\"dynamicChannelState\": \"sppChannel\"", "\"dynamicChannelState\": \"bleReady\""),
            validate = false,
        )
        val badHandoffErrors = DefinitionValidator.validate(badHandoff)
        assertTrue(badHandoffErrors.any { it.path == "protocol.transport.primaryChannel" })
        assertTrue(badHandoffErrors.any { it.path == "protocol.transport.channels.spp.dynamicChannelState" })

        val badConcurrent = DefinitionJsonCodec.decode(
            validDualConcurrentJson
                .replace("\"requiredChannels\": [\"ble\"]", "\"requiredChannels\": [\"missing\"]")
                .replace("\"channel\": \"ble\",", "")
                .replace(
                    "{ \"op\": \"session.send\", \"channel\": \"spp\", \"bytes\": \"FA 02 00 FB\" }",
                    "{ \"op\": \"ble.read\", \"service\": \"0000180f-0000-1000-8000-00805f9b34fb\", \"characteristic\": \"00002a19-0000-1000-8000-00805f9b34fb\", \"into\": \"x\" }",
                ),
            validate = false,
        )
        val badConcurrentErrors = DefinitionValidator.validate(badConcurrent)
        assertTrue(badConcurrentErrors.any { it.path == "protocol.transport.requiredChannels" })
        assertTrue(badConcurrentErrors.any { it.path == "protocol.transactions.blePing.channel" })
        assertTrue(badConcurrentErrors.any { it.path == "actions.sendRaw.script[0]" })
    }

    private val validRfcommFallbackJson = """
        {
          "manifest": {
            "id": "test.rfcomm.v6",
            "displayName": "RFCOMM Fallback",
            "version": "1.0.0",
            "schemaVersion": 6,
            "requires": ["transport.rfcommChannelFallback"],
            "matchers": [{ "type": "namePrefix", "value": "Buds" }]
          },
          "protocol": {
            "transport": {
              "type": "rfcomm",
              "service": "00001101-0000-1000-8000-00805f9b34fb",
              "fallbackChannels": [4, 9]
            },
            "framing": {
              "codec": "framed",
              "header": 250,
              "trailer": 251,
              "checksum": "none",
              "splitter": { "function": "delimited", "maxFrameBytes": 256 }
            }
          }
        }
    """.trimIndent()

    private val validL2capJson = """
        {
          "manifest": {
            "id": "test.l2cap.v6",
            "displayName": "L2CAP",
            "version": "1.0.0",
            "schemaVersion": 6,
            "requires": ["transport.l2cap"],
            "matchers": [{ "type": "namePrefix", "value": "L2" }]
          },
          "protocol": {
            "transport": {
              "type": "l2cap",
              "psm": "0x0081",
              "l2capMode": "le_coc"
            },
            "framing": {
              "codec": "framed",
              "header": 250,
              "trailer": 251,
              "checksum": "none",
              "splitter": { "function": "delimited", "maxFrameBytes": 256 }
            }
          }
        }
    """.trimIndent()

    private val validDualConcurrentJson = """
        {
          "manifest": {
            "id": "test.dual.concurrent",
            "displayName": "Dual Concurrent",
            "version": "1.0.0",
            "schemaVersion": 6,
            "requires": ["transport.dual"],
            "matchers": [{ "type": "namePrefix", "value": "Dual" }]
          },
          "protocol": {
            "transport": {
              "type": "dual",
              "mode": "concurrent",
              "requiredChannels": ["ble"],
              "channels": {
                "ble": {
                  "type": "gatt",
                  "service": "0000fe2c-0000-1000-8000-00805f9b34fb",
                  "characteristic": "0000fe2d-0000-1000-8000-00805f9b34fb"
                },
                "spp": {
                  "type": "rfcomm",
                  "service": "00001101-0000-1000-8000-00805f9b34fb",
                  "fallbackChannels": [5],
                  "framing": {
                    "codec": "framed",
                    "header": 250,
                    "trailer": 251,
                    "checksum": "none",
                    "splitter": { "function": "delimited", "maxFrameBytes": 256 }
                  }
                }
              }
            },
            "transactions": {
              "blePing": { "channel": "ble", "requestCommand": 1, "expectedCommand": 129 },
              "sppPing": { "channel": "spp", "requestCommand": 2, "expectedCommand": 130 }
            }
          },
          "actions": {
            "sendRaw": {
              "displayName": "Send Raw",
              "script": [
                { "op": "session.send", "channel": "spp", "bytes": "FA 02 00 FB" }
              ]
            }
          }
        }
    """.trimIndent()

    private val validDualHandoffJson = """
        {
          "manifest": {
            "id": "test.dual.handoff",
            "displayName": "Dual Handoff",
            "version": "1.0.0",
            "schemaVersion": 6,
            "requires": ["transport.dual"],
            "matchers": [{ "type": "namePrefix", "value": "Handoff" }]
          },
          "protocol": {
            "transport": {
              "type": "dual",
              "mode": "handoff",
              "bootstrapChannel": "ble",
              "primaryChannel": "spp",
              "closeBootstrapOnHandoff": true,
              "channels": {
                "ble": {
                  "type": "gatt",
                  "service": "0000fe2c-0000-1000-8000-00805f9b34fb",
                  "characteristic": "0000fe2d-0000-1000-8000-00805f9b34fb"
                },
                "spp": {
                  "type": "rfcomm",
                  "service": "00001101-0000-1000-8000-00805f9b34fb",
                  "dynamicChannelState": "sppChannel",
                  "framing": {
                    "codec": "framed",
                    "header": 250,
                    "trailer": 251,
                    "checksum": "none",
                    "splitter": { "function": "delimited", "maxFrameBytes": 256 }
                  }
                }
              }
            },
            "transactions": {
              "auth": { "channel": "ble", "requestCommand": 1, "expectedCommand": 129 },
              "status": { "channel": "spp", "requestCommand": 2, "expectedCommand": 130 }
            },
            "initialize": [
              { "phase": "bootstrap", "transaction": "auth" },
              { "phase": "primary", "transaction": "status" }
            ]
          },
          "states": {
            "bleReady": { "type": "boolean", "default": false },
            "sppChannel": { "type": "integer", "default": 4 }
          }
        }
    """.trimIndent()
}
