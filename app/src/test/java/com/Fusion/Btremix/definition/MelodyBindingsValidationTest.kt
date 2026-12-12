package com.Fusion.Btremix.definition

import com.Fusion.Btremix.definition.validator.DefinitionValidator
import com.Fusion.Btremix.definition.validator.ValidationSeverity
import org.junit.Assert.assertTrue
import org.junit.Test

class MelodyBindingsValidationTest {

    @Test
    fun v5WithBindings_isRejectedWithError() {
        val json = """
            {
              "manifest": {
                "id": "lab.bindings.v5",
                "displayName": "Bindings V5",
                "version": "1.0.0",
                "schemaVersion": 5,
                "matchers": [{ "type": "nameExact", "value": "BV5" }]
              },
              "melody": {
                "support": { "name": "BV5" },
                "bindings": { "battery": { "left": "earL" } }
              },
              "states": {
                "earL": { "type": "integer", "default": 0 }
              },
              "actions": {},
              "ui": { "title": "BV5", "children": [] }
            }
        """.trimIndent()
        val errors = DefinitionValidator.lint(json).filter { it.severity == ValidationSeverity.ERROR }
        assertTrue(errors.any { it.path == "melody.bindings" })
    }

    @Test
    fun v6ValidatesBindingTargetsTypesStrengthModes_andWarnsWhenAncMissingExplicitBindings() {
        val badJson = """
            {
              "manifest": {
                "id": "lab.bindings.v6bad",
                "displayName": "Bad Bindings",
                "version": "1.0.0",
                "schemaVersion": 6,
                "runtimeApi": 2,
                "matchers": [{ "type": "nameExact", "value": "Bad" }]
              },
              "melody": {
                "support": { "name": "Bad" },
                "bindings": {
                  "battery": { "left": "wrongType", "leftCharging": "wrongType" },
                  "anc": {
                    "modeState": "wrongAncType",
                    "modeAction": "missingAction",
                    "levelState": "missingState",
                    "levelAction": "realAction",
                    "levelParam": "missingParam"
                  },
                  "wear": { "bothInEar": "strState" }
                },
                "anc": {
                  "uiVersion": 1,
                  "modes": [
                    { "modeType": 1, "protocolIndex": 0, "state": "nonexistentEnumKey" }
                  ],
                  "strength": {
                    "state": "wrongType",
                    "action": "missingStrengthAction",
                    "levels": [{ "modeType": 3, "protocolIndex": 10, "level": 1 }]
                  }
                }
              },
              "states": {
                "wrongType": { "type": "string", "default": "" },
                "wrongAncType": { "type": "integer", "default": 0 },
                "strState": { "type": "string", "default": "" },
                "ancMode": {
                  "type": "enum",
                  "default": "off",
                  "enumValues": { "off": "Off", "anc": "ANC" }
                }
              },
              "actions": {
                "realAction": {
                  "displayName": "Real",
                  "parameters": [{ "name": "val", "type": "integer" }]
                }
              },
              "ui": {
                "title": "Bad",
                "children": [
                  { "type": "link", "title": "EQ", "target": "evilRoute", "subtitleState": "unknownSub" }
                ]
              }
            }
        """.trimIndent()
        val errors = DefinitionValidator.lint(badJson).filter { it.severity == ValidationSeverity.ERROR }
        val errorPaths = errors.map { it.path }.toSet()
        assertTrue("melody.bindings.battery.left" in errorPaths)
        assertTrue("melody.bindings.battery.leftCharging" in errorPaths)
        assertTrue("melody.bindings.anc.modeState" in errorPaths)
        assertTrue("melody.bindings.anc.modeAction" in errorPaths)
        assertTrue("melody.bindings.anc.levelState" in errorPaths)
        assertTrue("melody.bindings.anc.levelParam" in errorPaths)
        assertTrue("melody.bindings.wear.bothInEar" in errorPaths)
        assertTrue("melody.anc.modes[0].state" in errorPaths)
        assertTrue("melody.anc.strength.state" in errorPaths)
        assertTrue("melody.anc.strength.action" in errorPaths)
        assertTrue("ui.children[0].target" in errorPaths)
        assertTrue("ui.children[0].subtitleState" in errorPaths)

        val missingBindingJson = """
            {
              "manifest": {
                "id": "lab.bindings.v6warn",
                "displayName": "Warn",
                "version": "1.0.0",
                "schemaVersion": 6,
                "runtimeApi": 2,
                "matchers": [{ "type": "nameExact", "value": "Warn" }]
              },
              "melody": {
                "support": { "name": "Warn" },
                "anc": {
                  "uiVersion": 1,
                  "modes": [{ "modeType": 1, "protocolIndex": 0, "state": "off" }]
                }
              },
              "states": {
                "ancMode": { "type": "enum", "default": "off", "enumValues": { "off": "Off" } }
              },
              "actions": {},
              "ui": { "title": "Warn", "children": [] }
            }
        """.trimIndent()
        val findings = DefinitionValidator.lint(missingBindingJson)
        assertTrue(findings.none { it.severity == ValidationSeverity.ERROR })
        assertTrue(findings.any { it.severity == ValidationSeverity.WARNING && it.path == "melody.bindings.anc" })
    }
}
