package com.Fusion.Btremix.definition

import com.Fusion.Btremix.definition.json.DefinitionJsonCodec
import com.Fusion.Btremix.definition.matcher.DefinitionMatcher
import com.Fusion.Btremix.definition.validator.DefinitionValidationException
import com.Fusion.Btremix.definition.validator.DefinitionValidator
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GattV6ValidationTest {
    @Test
    fun v6SplitGattAndChannels_passesValidationAndContributesDeclaredServices() {
        val definition = DefinitionJsonCodec.decode(validV6SplitGatt())
        val services = DefinitionMatcher.declaredServiceUuids(definition)

        assertTrue(UUID.fromString(DEFAULT_SERVICE) in services)
        assertTrue(UUID.fromString(BULK_SERVICE) in services)
        assertTrue(UUID.fromString(BATTERY_SERVICE) in services)
    }

    @Test
    fun v5Gatt_rejectsV6SplitCharacteristicsFramingChannelsAndRefresh() {
        val v5Split = validV6SplitGatt()
            .replace("\"schemaVersion\": 6,", "\"schemaVersion\": 5,")
        val failure = validationFailure(v5Split)

        assertTrue(failure.errors.any { it.path == "protocol.transport.writeCharacteristic" })
        assertTrue(failure.errors.any { it.path == "protocol.transport.notifyCharacteristic" })
        assertTrue(failure.errors.any { it.path == "protocol.transport.mtu" })
        assertTrue(failure.errors.any { it.path == "protocol.transport.maxWriteChunkBytes" })
        assertTrue(failure.errors.any { it.path == "protocol.transport.channels" })
        assertTrue(failure.errors.any { it.path == "protocol.framing" })
        assertTrue(failure.errors.any { it.path == "actions.anc.setMode.refresh" })
        assertTrue(failure.errors.any { it.path == "states.ancMode.notify.matcher" })
        assertTrue(failure.errors.any { it.path == "protocol.transactions.bulk.tx.channel" })
        assertTrue(failure.errors.any { it.path == "states.bulkState.notify.channel" })
        assertTrue(failure.errors.any { it.path == "triggers.bulkTrigger.channel" })
    }

    @Test
    fun v6Gatt_rejectsInvalidMtuChunkBytesChannelNamesAndMixedCharacteristics() {
        val badMtu = validV6SplitGatt().replace("\"mtu\": 247,", "\"mtu\": 18,")
        assertTrue(validationFailure(badMtu).errors.any { it.path == "protocol.transport.mtu" })

        val badChunk = validV6SplitGatt().replace("\"maxWriteChunkBytes\": 64,", "\"maxWriteChunkBytes\": 0,")
        assertTrue(validationFailure(badChunk).errors.any { it.path == "protocol.transport.maxWriteChunkBytes" })

        val mixedChar = validV6SplitGatt().replace(
            "\"writeCharacteristic\": \"$DEFAULT_WRITE\",",
            "\"characteristic\": \"$DEFAULT_WRITE\", \"writeCharacteristic\": \"$DEFAULT_WRITE\",",
        )
        assertTrue(validationFailure(mixedChar).errors.any { it.path == "protocol.transport.characteristic" })

        val reservedChannel = validV6SplitGatt().replace("\"bulk\": {", "\"default\": {")
        assertTrue(validationFailure(reservedChannel).errors.any { it.path == "protocol.transport.channels.default" })

        val unknownTxChannel = validV6SplitGatt().replace("\"channel\": \"bulk\",", "\"channel\": \"missing\",")
        assertTrue(validationFailure(unknownTxChannel).errors.any { it.path == "protocol.transactions.bulk.tx.channel" })
    }

    @Test
    fun v6Triggers_allowSameMatcherOnDifferentChannelsButRejectSameChannelOverlap() {
        val disjointChannels = DefinitionJsonCodec.decode(
            validV6SplitGatt().replace(
                "\"triggers\": {",
                """
                "triggers": {
                  "defaultTrigger": {
                    "matcher": { "command": 85 },
                    "program": [{ "op": "state.set", "key": "bulkSeen", "value": true }]
                  },
                """.trimIndent(),
            ),
        )
        assertEquals(emptyList<Any>(), DefinitionValidator.validate(disjointChannels))

        val sameChannelOverlap = validationFailure(
            validV6SplitGatt().replace(
                "\"triggers\": {",
                """
                "triggers": {
                  "bulkOverlap": {
                    "channel": "bulk",
                    "matcher": { "command": 85 },
                    "program": [{ "op": "state.set", "key": "bulkSeen", "value": true }]
                  },
                """.trimIndent(),
            ),
        )
        assertTrue(sameChannelOverlap.errors.any { it.path == "triggers.bulkTrigger.matcher" && it.message.contains("overlaps") })
    }

    @Test
    fun v6ChannelOnlyGatt_permitsStandardServiceCharNotifyWhenBulkChannelOnly() {
        val definition = DefinitionJsonCodec.decode(channelOnlyV6Gatt())
        assertEquals(emptyList<Any>(), DefinitionValidator.validate(definition))
    }

    @Test
    fun v6ChannelOnlyGatt_rejectsDefaultChannelNotifyMatcherAndTriggers() {
        val defaultNotifyMatcher = validationFailure(
            channelOnlyV6Gatt().replace(
                "\"battery\": {",
                """
                "defaultNotify": {
                  "type": "integer",
                  "default": 0,
                  "notify": {
                    "matcher": { "command": 14 },
                    "decode": { "at": [{ "var": "raw" }, 0] }
                  }
                },
                "battery": {
                """.trimIndent(),
            ),
        )
        assertTrue(
            defaultNotifyMatcher.errors.any {
                it.path == "states.defaultNotify.notify.channel" &&
                    it.message == "default channel has no declared GATT characteristic"
            },
        )

        val defaultTrigger = validationFailure(
            channelOnlyV6Gatt().replace(
                "\"triggers\": {",
                """
                "triggers": {
                  "defaultTrigger": {
                    "matcher": { "command": 86 },
                    "program": [{ "op": "state.set", "key": "bulkSeen", "value": true }]
                  },
                """.trimIndent(),
            ),
        )
        assertTrue(
            defaultTrigger.errors.any {
                it.path == "triggers.defaultTrigger.channel" &&
                    it.message == "default channel has no declared GATT characteristic"
            },
        )
    }

    @Test
    fun v6ChannelOnlyGatt_rejectsDefaultChannelScriptStepsButAllowsChannelTransactionRequest() {
        val bulkRequestAllowed = DefinitionJsonCodec.decode(
            channelOnlyV6Gatt().replace(
                "\"actions\": {",
                """
                "actions": {
                  "bulk.script": {
                    "displayName": "Bulk Script",
                    "script": [{ "op": "session.request", "request": "bulk.tx", "timeoutMs": 50 }]
                  },
                """.trimIndent(),
            ),
        )
        assertEquals(emptyList<Any>(), DefinitionValidator.validate(bulkRequestAllowed))

        val initSendFailure = validationFailure(
            channelOnlyV6Gatt().replace(
                "\"transactions\": {",
                """
                "initialize": [
                  { "program": [{ "op": "session.send", "bytes": "01 02" }] }
                ],
                "transactions": {
                """.trimIndent(),
            ),
        )
        assertTrue(
            initSendFailure.errors.any {
                it.path == "protocol.initialization[0].program[0]" &&
                    it.message == "default channel has no declared GATT characteristic"
            },
        )

        val actionWaitFailure = validationFailure(
            channelOnlyV6Gatt().replace(
                "\"actions\": {",
                """
                "actions": {
                  "bad.wait": {
                    "displayName": "Bad Wait",
                    "script": [{ "op": "session.waitFor", "matcher": { "command": 17 }, "timeoutMs": 50 }]
                  },
                  "nested.if": {
                    "displayName": "Nested If",
                    "script": [
                      {
                        "op": "if",
                        "condition": { "eq": [1, 1] },
                        "then": [{ "op": "session.send", "bytes": "01" }]
                      }
                    ]
                  },
                """.trimIndent(),
            ),
        )
        assertTrue(
            actionWaitFailure.errors.any {
                it.path == "actions.bad.wait.script[0]" &&
                    it.message == "default channel has no declared GATT characteristic"
            },
        )
        assertTrue(
            actionWaitFailure.errors.any {
                it.path == "actions.nested.if.script[0].then[0]" &&
                    it.message == "default channel has no declared GATT characteristic"
            },
        )

        val triggerOnFrameFailure = validationFailure(
            channelOnlyV6Gatt().replace(
                "\"program\": [{ \"op\": \"state.set\", \"key\": \"bulkSeen\", \"value\": true }]",
                """
                "program": [
                  {
                    "op": "session.onFrame",
                    "matcher": { "command": 86 },
                    "program": [{ "op": "state.set", "key": "bulkSeen", "value": true }]
                  }
                ]
                """.trimIndent(),
            ),
        )
        assertTrue(
            triggerOnFrameFailure.errors.any {
                it.path == "triggers.bulkTrigger.program[0]" &&
                    it.message == "default channel has no declared GATT characteristic"
            },
        )
    }

    private fun validationFailure(json: String): DefinitionValidationException =
        runCatching { DefinitionJsonCodec.decode(json) }.exceptionOrNull() as? DefinitionValidationException
            ?: error("Expected validation failure")

    private companion object {
        const val DEFAULT_SERVICE = "0000fe2c-0000-1000-8000-00805f9b34fb"
        const val DEFAULT_WRITE = "0000fe2d-0000-1000-8000-00805f9b34fb"
        const val DEFAULT_NOTIFY = "0000fe2e-0000-1000-8000-00805f9b34fb"
        const val BULK_SERVICE = "0000fe30-0000-1000-8000-00805f9b34fb"
        const val BULK_CHAR = "0000fe31-0000-1000-8000-00805f9b34fb"
        const val BATTERY_SERVICE = "0000180f-0000-1000-8000-00805f9b34fb"
        const val BATTERY_CHAR = "00002a19-0000-1000-8000-00805f9b34fb"

        fun validV6SplitGatt() = """
            {
              "manifest": {
                "id": "test.v6.validation",
                "displayName": "V6 Validation",
                "version": "1.0.0",
                "schemaVersion": 6,
                "runtimeApi": 1,
                "requires": ["transport.gattStream", "transport.gattSplitCharacteristics"],
                "matchers": [{ "type": "namePrefix", "value": "V6" }]
              },
              "protocol": {
                "transport": {
                  "type": "gatt",
                  "service": "$DEFAULT_SERVICE",
                  "writeCharacteristic": "$DEFAULT_WRITE",
                  "notifyCharacteristic": "$DEFAULT_NOTIFY",
                  "mtu": 247,
                  "maxWriteChunkBytes": 64,
                  "channels": {
                    "bulk": {
                      "service": "$BULK_SERVICE",
                      "characteristic": "$BULK_CHAR",
                      "withResponse": true
                    }
                  }
                },
                "framing": {
                  "codec": "segmented",
                  "splitter": { "function": "lengthPrefixed", "maxFrameBytes": 4096 },
                  "request": [
                    { "role": "magic", "width": 2, "hex": "AA 55" },
                    { "role": "command", "width": 1 },
                    { "role": "length", "width": 2, "order": "little" },
                    { "role": "payload", "inLength": true }
                  ],
                  "response": [
                    { "role": "magic", "width": 2, "hex": "AA 55" },
                    { "role": "command", "width": 1 },
                    { "role": "length", "width": 2, "order": "little" },
                    { "role": "payload", "inLength": true }
                  ]
                },
                "transactions": {
                  "anc.set": { "requestCommand": 1, "requestPayload": "01", "expectedCommand": 1 },
                  "anc.get": { "requestCommand": 2, "requestPayload": "02", "expectedCommand": 2 },
                  "bulk.tx": { "channel": "bulk", "requestCommand": 16, "requestPayload": "01", "expectsResponse": false }
                }
              },
              "states": {
                "ancMode": {
                  "type": "integer",
                  "default": 0,
                  "notify": {
                    "matcher": { "command": 14 },
                    "decode": { "at": [{ "var": "raw" }, 0] }
                  }
                },
                "bulkState": {
                  "type": "integer",
                  "default": 0,
                  "notify": {
                    "channel": "bulk",
                    "matcher": { "command": 17 },
                    "decode": { "at": [{ "var": "raw" }, 0] }
                  }
                },
                "battery": {
                  "type": "integer",
                  "default": 50,
                  "notify": {
                    "service": "$BATTERY_SERVICE",
                    "characteristic": "$BATTERY_CHAR",
                    "decode": { "at": [{ "var": "raw" }, 0] }
                  }
                },
                "bulkSeen": { "type": "boolean", "default": false }
              },
              "actions": {
                "anc.setMode": {
                  "displayName": "Set ANC",
                  "transaction": "anc.set",
                  "refresh": ["anc.get"]
                }
              },
              "triggers": {
                "bulkTrigger": {
                  "channel": "bulk",
                  "matcher": { "command": 85 },
                  "program": [{ "op": "state.set", "key": "bulkSeen", "value": true }]
                }
              }
            }
        """.trimIndent()

        fun channelOnlyV6Gatt() = """
            {
              "manifest": {
                "id": "test.v6.channel_only",
                "displayName": "V6 Channel Only",
                "version": "1.0.0",
                "schemaVersion": 6,
                "runtimeApi": 1,
                "requires": ["transport.gattStream", "transport.gattSplitCharacteristics"],
                "matchers": [{ "type": "namePrefix", "value": "V6" }]
              },
              "protocol": {
                "transport": {
                  "type": "gatt",
                  "service": "$DEFAULT_SERVICE",
                  "channels": {
                    "bulk": {
                      "service": "$BULK_SERVICE",
                      "characteristic": "$BULK_CHAR",
                      "withResponse": true
                    }
                  }
                },
                "framing": {
                  "codec": "segmented",
                  "splitter": { "function": "lengthPrefixed", "maxFrameBytes": 4096 },
                  "request": [
                    { "role": "magic", "width": 2, "hex": "AA 55" },
                    { "role": "command", "width": 1 },
                    { "role": "length", "width": 2, "order": "little" },
                    { "role": "payload", "inLength": true }
                  ],
                  "response": [
                    { "role": "magic", "width": 2, "hex": "AA 55" },
                    { "role": "command", "width": 1 },
                    { "role": "length", "width": 2, "order": "little" },
                    { "role": "payload", "inLength": true }
                  ]
                },
                "transactions": {
                  "bulk.tx": { "channel": "bulk", "requestCommand": 16, "requestPayload": "01", "expectsResponse": false }
                }
              },
              "states": {
                "bulkState": {
                  "type": "integer",
                  "default": 0,
                  "notify": {
                    "channel": "bulk",
                    "matcher": { "command": 17 },
                    "decode": { "at": [{ "var": "raw" }, 0] }
                  }
                },
                "battery": {
                  "type": "integer",
                  "default": 50,
                  "notify": {
                    "service": "$BATTERY_SERVICE",
                    "characteristic": "$BATTERY_CHAR",
                    "decode": { "at": [{ "var": "raw" }, 0] }
                  }
                },
                "bulkSeen": { "type": "boolean", "default": false }
              },
              "actions": {
                "bulk.push": {
                  "displayName": "Bulk Push",
                  "transaction": "bulk.tx"
                }
              },
              "triggers": {
                "bulkTrigger": {
                  "channel": "bulk",
                  "matcher": { "command": 85 },
                  "program": [{ "op": "state.set", "key": "bulkSeen", "value": true }]
                }
              }
            }
        """.trimIndent()
    }
}
