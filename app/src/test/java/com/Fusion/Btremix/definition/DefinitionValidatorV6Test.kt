package com.Fusion.Btremix.definition

import com.Fusion.Btremix.definition.json.DefinitionJsonCodec
import com.Fusion.Btremix.definition.validator.DefinitionValidationException
import com.Fusion.Btremix.definition.validator.DefinitionValidator
import com.Fusion.Btremix.definition.validator.ValidationSeverity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DefinitionValidatorV6Test {
    @Test
    fun lint_treatsUnknownKeysAndLegacyInitializationAsErrorInV6_butWarningInV5() {
        val v5Json = baseDefinitionJson(
            schemaVersion = 5,
            extraRoot = """, "unknownTopKey": 123""",
            protocolBody = """
              "transport": {
                "type": "rfcomm",
                "service": "00001101-0000-1000-8000-00805f9b34fb"
              },
              "framing": {
                "codec": "segmented",
                "splitter": { "function": "lengthPrefixed", "maxFrameBytes": 1024 },
                "request": [
                  { "role": "magic", "width": 2, "hex": "FE DC" },
                  { "role": "command", "width": 1, "order": "big" },
                  { "role": "length", "width": 1, "order": "big" },
                  { "role": "payload", "includeInLength": true }
                ],
                "response": [
                  { "role": "magic", "width": 2, "hex": "FE DC" },
                  { "role": "command", "width": 1, "order": "big" },
                  { "role": "length", "width": 1, "order": "big" },
                  { "role": "payload", "includeInLength": true }
                ]
              },
              "transactions": {
                "ping": { "requestCommand": 1, "expectedPayloadTypes": [1] }
              },
              "initialization": [{ "transaction": "ping", "required": false }]
            """.trimIndent(),
        )
        val v5Findings = DefinitionValidator.lint(v5Json)
        assertTrue(v5Findings.none { it.severity == ValidationSeverity.ERROR })
        assertTrue(v5Findings.any { it.severity == ValidationSeverity.WARNING && it.path == "unknownTopKey" })
        assertTrue(v5Findings.any { it.severity == ValidationSeverity.WARNING && it.path == "protocol.initialization" })
        DefinitionJsonCodec.decode(v5Json, validate = true)

        val v6Json = baseDefinitionJson(
            schemaVersion = 6,
            extraRoot = """, "unknownTopKey": 123""",
            protocolBody = """
              "transport": {
                "type": "rfcomm",
                "service": "00001101-0000-1000-8000-00805f9b34fb"
              },
              "framing": {
                "codec": "segmented",
                "splitter": { "function": "lengthPrefixed", "maxFrameBytes": 1024 },
                "request": [
                  { "role": "magic", "width": 2, "hex": "FE DC" },
                  { "role": "command", "width": 1, "order": "big" },
                  { "role": "length", "width": 1, "order": "big" },
                  { "role": "payload", "includeInLength": true }
                ],
                "response": [
                  { "role": "magic", "width": 2, "hex": "FE DC" },
                  { "role": "command", "width": 1, "order": "big" },
                  { "role": "length", "width": 1, "order": "big" },
                  { "role": "payload", "includeInLength": true }
                ]
              },
              "transactions": {
                "ping": { "requestCommand": 1, "expectedPayloadTypes": [1] }
              },
              "initialization": [{ "transaction": "ping", "required": false }]
            """.trimIndent(),
        )
        val v6Findings = DefinitionValidator.lint(v6Json)
        assertTrue(v6Findings.any { it.severity == ValidationSeverity.ERROR && it.path == "unknownTopKey" })
        assertTrue(v6Findings.any { it.severity == ValidationSeverity.ERROR && it.path == "protocol.initialization" })
        assertTrue(v6Findings.any { it.severity == ValidationSeverity.ERROR && it.path == "protocol.transactions.ping.expectedPayloadTypes" })
        val ex = runCatching { DefinitionJsonCodec.decode(v6Json, validate = true) }.exceptionOrNull()
        assertTrue(ex is DefinitionValidationException)
    }

    @Test
    fun lint_enforcesV6EnumDefaultSegmentedOptionsButtonArgs_andUnknownExprStateRefs() {
        fun buildStrictJson(schemaVersion: Int): String = """
            {
              "manifest": {
                "id": "lab.lint.strict",
                "displayName": "Strict Lint",
                "version": "1.0.0",
                "schemaVersion": $schemaVersion,
                "runtimeApi": 1,
                "matchers": [{ "type": "nameExact", "value": "Strict" }]
              },
              "protocol": {
                "transport": {
                  "type": "rfcomm",
                  "service": "00001101-0000-1000-8000-00805f9b34fb"
                },
                "framing": {
                  "codec": "segmented",
                  "splitter": { "function": "lengthPrefixed", "maxFrameBytes": 1024 },
                  "request": [
                    { "role": "magic", "width": 2, "hex": "FE DC" },
                    { "role": "command", "width": 1, "order": "big" },
                    { "role": "length", "width": 1, "order": "big" },
                    { "role": "payload", "includeInLength": true }
                  ],
                  "response": [
                    { "role": "magic", "width": 2, "hex": "FE DC" },
                    { "role": "command", "width": 1, "order": "big" },
                    { "role": "length", "width": 1, "order": "big" },
                    { "role": "payload", "includeInLength": true }
                  ]
                },
                "messages": {
                  "setMode": { "fields": [{ "name": "mode", "type": "uint8" }] }
                },
                "transactions": {
                  "mode.set": { "requestCommand": 1, "requestMessage": "setMode", "matcher": { "command": 1 } }
                },
                "initialize": ${if (schemaVersion >= 6) """[{ "transaction": "mode.set", "required": false }]""" else """["mode.set"]"""}
              },
              "states": {
                "mode": {
                  "type": "enum",
                  "default": "typoDefault",
                  "enumValues": { "off": "Off", "anc": "ANC" },
                  "notify": {
                    ${if (schemaVersion >= 6) """"matcher": { "payloadType": 1 },""" else """"payloadType": 1,"""}
                    "decode": { "if": [{ "eq": [{ "state": "missingState" }, "off"] }, "off", "anc"] }
                  }
                }
              },
              "actions": {
                "mode.apply": {
                  "displayName": "Apply",
                  "parameters": [
                    { "name": "value", "type": "enum", "enumValues": { "off": "Off", "anc": "ANC" } }
                  ],
                  "transaction": "mode.set",
                  "arguments": { "mode": 1 }
                }
              },
              "ui": {
                "title": "Lint",
                "children": [
                  { "type": "segmented", "state": "mode", "action": "mode.apply", "options": ["off", "ghostOption"] },
                  { "type": "button", "label": "BadArgs", "action": "mode.apply", "args": { "unknownParam": 1, "value": "badEnum" } }
                ]
              }
            }
        """.trimIndent()

        val v5Findings = DefinitionValidator.lint(buildStrictJson(5))
        assertTrue(v5Findings.none { it.severity == ValidationSeverity.ERROR })
        val v5Paths = v5Findings.map { it.path }.toSet()
        assertTrue("states.mode.default" in v5Paths)
        assertTrue("states.mode.notify.decode" in v5Paths)
        assertTrue("ui.children[0].options" in v5Paths)
        assertTrue("ui.children[1].args.unknownParam" in v5Paths)
        assertTrue("ui.children[1].args.value" in v5Paths)

        val v6Findings = DefinitionValidator.lint(buildStrictJson(6))
        val v6Errors = v6Findings.filter { it.severity == ValidationSeverity.ERROR }.map { it.path }.toSet()
        assertEquals(emptyList<Any>(), v6Findings.filter { it.severity == ValidationSeverity.WARNING })
        assertTrue("states.mode.default" in v6Errors)
        assertTrue("states.mode.notify.decode" in v6Errors)
        assertTrue("ui.children[0].options" in v6Errors)
        assertTrue("ui.children[1].args.unknownParam" in v6Errors)
        assertTrue("ui.children[1].args.value" in v6Errors)
    }

    @Test
    fun lint_rejectsV6StringListInitializeAndNotifyPayloadType() {
        val v6BadLegacy = baseDefinitionJson(
            schemaVersion = 6,
            protocolBody = """
              "transport": { "type": "rfcomm", "service": "00001101-0000-1000-8000-00805f9b34fb" },
              "framing": {
                "codec": "segmented",
                "splitter": { "function": "lengthPrefixed", "maxFrameBytes": 1024 },
                "request": [
                  { "role": "magic", "width": 2, "hex": "FE DC" },
                  { "role": "command", "width": 1, "order": "big" },
                  { "role": "length", "width": 1, "order": "big" },
                  { "role": "payload", "includeInLength": true }
                ],
                "response": [
                  { "role": "magic", "width": 2, "hex": "FE DC" },
                  { "role": "command", "width": 1, "order": "big" },
                  { "role": "length", "width": 1, "order": "big" },
                  { "role": "payload", "includeInLength": true }
                ]
              },
              "transactions": {
                "ping": { "requestCommand": 1, "matcher": { "command": 1 } }
              },
              "initialize": ["ping"]
            """.trimIndent(),
            statesBody = """
              "bat": {
                "type": "integer",
                "default": 0,
                "notify": { "payloadType": 1, "decode": 50 }
              }
            """.trimIndent(),
        )
        val errors = DefinitionValidator.lint(v6BadLegacy).filter { it.severity == ValidationSeverity.ERROR }
        assertTrue(errors.any { it.path == "protocol.initialize" })
        assertTrue(errors.any { it.path == "states.bat.notify.payloadTypes" })
    }

    private fun baseDefinitionJson(
        schemaVersion: Int,
        extraRoot: String = "",
        protocolBody: String,
        statesBody: String = "",
    ): String = """
        {
          "manifest": {
            "id": "lab.lint.test",
            "displayName": "Lint Test",
            "version": "1.0.0",
            "schemaVersion": $schemaVersion,
            "matchers": [{ "type": "nameExact", "value": "Lint" }]
          },
          "protocol": {
            $protocolBody
          },
          "states": {
            $statesBody
          },
          "actions": {},
          "ui": { "title": "Lint", "children": [] }
          $extraRoot
        }
    """.trimIndent()
}
