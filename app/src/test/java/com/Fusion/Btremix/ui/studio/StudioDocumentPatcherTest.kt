package com.Fusion.Btremix.ui.studio

import com.Fusion.Btremix.definition.api.DefinitionSchema
import com.Fusion.Btremix.definition.api.TransportType
import com.Fusion.Btremix.definition.json.DefinitionJsonCodec
import com.Fusion.Btremix.definition.json.JsonValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StudioDocumentPatcherTest {
    @Test
    fun templates_allDecodeAndPassValidation() {
        StudioTemplates.all.forEach { template ->
            val decoded = DefinitionJsonCodec.decode(template.json, validate = true)
            assertTrue("Template ${template.id} has empty matchers", decoded.manifest.matchers.isNotEmpty())
        }
    }

    @Test
    fun losslessPatching_preservesAdvancedV6Sections() {
        val advancedV6 = """
            {
              "manifest": {
                "id": "lab.advanced",
                "displayName": "Advanced",
                "version": "1.0.0",
                "schemaVersion": 6,
                "runtimeApi": 2,
                "matchers": [{ "type": "namePrefix", "value": "Adv", "priority": 50 }]
              },
              "protocol": {
                "endianness": "little",
                "packet": { "includesSequence": true },
                "transport": {
                  "type": "gatt",
                  "service": "0000ffe0-0000-1000-8000-00805f9b34fb",
                  "characteristic": "0000ffe1-0000-1000-8000-00805f9b34fb"
                },
                "tlvLayouts": {
                  "basic": { "tagWidth": 1, "lengthWidth": 1 }
                },
                "messages": {
                  "ping": { "fields": [{ "name": "seq", "type": "uint8" }] }
                },
                "transactions": {
                  "ping": { "requestCommand": 1, "requestMessage": "ping", "expectsResponse": false }
                }
              },
              "states": {
                "enabled": { "type": "boolean", "displayName": "开关", "default": false }
              },
              "actions": {
                "custom.script": {
                  "displayName": "脚本动作",
                  "script": [{ "op": "return", "value": true }]
                }
              },
              "ui": {
                "title": "Advanced",
                "children": [
                  { "type": "section", "title": "Main", "children": [{ "type": "switch", "state": "enabled", "action": "custom.script" }] }
                ]
              },
              "melody": {
                "support": { "name": "Adv", "productType": 2, "supportSpp": false }
              }
            }
        """.trimIndent()

        var root = StudioDocumentPatcher.parseRootObject(advancedV6).getOrThrow()
        assertEquals(listOf("tlvLayouts"), StudioDocumentPatcher.hasAdvancedProtocolFeatures(root))

        val manifest = StudioDocumentPatcher.readManifest(root)
        root = StudioDocumentPatcher.patchManifest(root, manifest.copy(displayName = "Advanced Renamed", version = "1.2.0"))

        val transport = StudioDocumentPatcher.readTransport(root)
        root = StudioDocumentPatcher.patchTransport(root, transport.copy(splitCharacteristics = true, writeCharacteristic = "0000ffe2-0000-1000-8000-00805f9b34fb", notifyCharacteristic = "0000ffe3-0000-1000-8000-00805f9b34fb"))

        val states = StudioDocumentPatcher.readStates(root)
        val batteryState = StudioDocumentPatcher.StateDraft(
            key = "battery",
            type = "integer",
            displayName = "电量",
            defaultText = "90",
            min = 0.0,
            max = 100.0,
            notifyService = "0000180f-0000-1000-8000-00805f9b34fb",
            notifyCharacteristic = "00002a19-0000-1000-8000-00805f9b34fb",
            notifyPreset = StudioDocumentPatcher.NotifyDecodePreset.UINT16_LE,
            notifyOffset = 0,
        )
        root = StudioDocumentPatcher.patchStates(root, states + batteryState)

        val uiChildren = StudioDocumentPatcher.readUiChildren(root)
        val gateJson = StudioDocumentPatcher.buildEqualsGateJson("enabled", "true", "boolean")
        val nextUi = uiChildren + StudioDocumentPatcher.UiNodeDraft(
            type = "progress",
            state = "battery",
            visibleWhenJson = gateJson,
        )
        root = StudioDocumentPatcher.patchUiSchema(root, "Advanced UI", nextUi)

        val serialized = StudioDocumentPatcher.writeRoot(root)
        val decoded = DefinitionJsonCodec.decode(serialized, validate = true)

        assertEquals("Advanced Renamed", decoded.displayName)
        assertEquals("1.2.0", decoded.manifest.version)
        assertEquals(DefinitionSchema.VERSION_V6, decoded.manifest.schemaVersion)
        assertEquals(TransportType.GATT, decoded.protocol.transport?.type)
        assertNotNull(decoded.protocol.tlvLayouts["basic"])
        assertNotNull(decoded.melody)
        assertNotNull(decoded.actions["custom.script"]?.script)
        assertTrue("battery" in decoded.states)
        assertEquals(2, decoded.ui.children.size)
        assertTrue(root.values["melody"] is JsonValue.Object)
    }

    @Test
    fun byteLayoutStrip_computesSequentialOffsets() {
        val spans = StudioDocumentPatcher.estimateFieldByteSpans(
            listOf(
                StudioDocumentPatcher.FieldDraft("cmd", "uint8"),
                StudioDocumentPatcher.FieldDraft("level", "uint16"),
                StudioDocumentPatcher.FieldDraft("tag", "bytes", length = 3),
            ),
        )
        assertEquals(0, spans[0].startOffset)
        assertEquals(1, spans[0].byteLength)
        assertEquals(1, spans[1].startOffset)
        assertEquals(2, spans[1].byteLength)
        assertEquals(3, spans[2].startOffset)
        assertEquals(3, spans[2].byteLength)
    }
}
