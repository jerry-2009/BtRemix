package com.Fusion.Btremix.melody.projection

import com.Fusion.Btremix.definition.json.DefinitionJsonCodec
import com.Fusion.Btremix.definition.json.JsonParser
import com.Fusion.Btremix.definition.json.JsonValue
import com.Fusion.Btremix.device.runtime.DeviceLifecycleState
import com.Fusion.Btremix.device.runtime.StateEntry
import com.Fusion.Btremix.device.runtime.StateSource
import com.Fusion.Btremix.device.runtime.StateValue
import com.Fusion.Btremix.melody.api.MelodyPanelRowKind
import com.Fusion.Btremix.melody.api.MelodyProviderMerge
import com.Fusion.Btremix.melody.bridge.MelodyGatingTracker
import com.Fusion.Btremix.melody.config.MelodyManagedDevice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DynamicMelodyProjectionTest {

    private val v6Definition = DefinitionJsonCodec.decode(
        """
        {
          "manifest": {
            "id": "lab.dynamic.projection",
            "displayName": "DynamicBuds",
            "version": "1.0.0",
            "schemaVersion": 6,
            "runtimeApi": 2,
            "capabilities": ["battery", "spatial"],
            "matchers": [{ "type": "nameExact", "value": "DynamicBuds" }]
          },
          "melody": {
            "support": { "name": "DynamicBuds", "productType": 2, "supportSpp": false },
            "panel": { "sectionTitle": "高级功能" },
            "bindings": {
              "battery": { "left": "earL", "right": "earR", "case": "earCase" },
              "anc": {
                "modeState": "noiseMode",
                "modeAction": "noise.setMode",
                "modeParam": "val"
              },
              "wear": { "bothInEar": "wearing" }
            },
            "anc": {
              "uiVersion": 1,
              "modes": [
                { "modeType": 1, "protocolIndex": 0, "state": "off" },
                { "modeType": 5, "protocolIndex": 1, "state": "anc" },
                { "modeType": 10, "protocolIndex": 2, "state": "wind", "visibleWhen": { "state": "cap.wind" } }
              ]
            }
          },
          "states": {
            "earL": { "type": "integer", "displayName": "Left", "default": 0 },
            "earR": { "type": "integer", "displayName": "Right", "default": 0 },
            "earCase": { "type": "integer", "displayName": "Case", "default": 0 },
            "wearing": { "type": "boolean", "default": false },
            "cap.wind": { "type": "boolean", "default": false },
            "cap.ldac": { "type": "boolean", "default": false },
            "eqEnabled": { "type": "boolean", "displayName": "Custom EQ", "default": true },
            "gameMode": { "type": "boolean", "displayName": "Low latency", "default": false },
            "noiseMode": {
              "type": "enum",
              "displayName": "Noise control",
              "enumValues": { "off": "Off", "anc": "ANC", "wind": "Wind" }
            }
          },
          "actions": {
            "noise.setMode": {
              "displayName": "Set ANC",
              "parameters": [{ "name": "val", "type": "enum", "enumValues": { "off": "Off", "anc": "ANC", "wind": "Wind" } }],
              "resultState": "noiseMode"
            },
            "gameMode.set": { "displayName": "Game mode", "resultState": "gameMode" },
            "eq.set": { "displayName": "EQ", "resultState": "eqEnabled" }
          },
          "ui": {
            "title": "DynamicBuds",
            "children": [
              {
                "type": "section",
                "title": "Hidden Section",
                "melodyPresentation": "hidden",
                "children": [
                  { "type": "switch", "state": "eqEnabled", "action": "eq.set" }
                ]
              },
              {
                "type": "section",
                "title": "Gaming",
                "children": [
                  { "type": "switch", "state": "gameMode", "action": "gameMode.set" },
                  { "type": "text", "text": "LDAC Active", "visibleWhen": { "state": "cap.ldac" } }
                ]
              },
              {
                "type": "section",
                "title": "10-Band EQ Studio",
                "melodyPresentation": "link",
                "linkTarget": "eq",
                "children": [
                  { "type": "switch", "state": "eqEnabled", "action": "eq.set" }
                ]
              }
            ]
          }
        }
        """.trimIndent(),
    )

    private fun entry(v: StateValue) =
        StateEntry(value = v, timestamp = java.time.Instant.EPOCH, source = StateSource.NOTIFICATION)

    @Test
    fun projectionBuilder_emitsEnvelopeV5_withBindingsLiveGatingMultiGroupAndLink() {
        val builder = MelodyProjectionBuilder(MelodyTemplateSource { null })
        val managed = MelodyManagedDevice(
            mac = "AA:BB:CC:DD:EE:FF",
            name = "DynamicBuds",
            definition = v6Definition,
            melody = requireNotNull(v6Definition.melody),
        )

        val liveOff = mapOf(
            "cap.wind" to entry(StateValue.BooleanValue(false)),
            "cap.ldac" to entry(StateValue.BooleanValue(false)),
        )
        val envOff = builder.build(managed, liveState = liveOff)
        val objOff = JsonParser.parse(envOff) as JsonValue.Object
        assertEquals(JsonValue.NumberValue("5"), objOff.values["version"])
        assertNotNull(objOff.values["bindings"])

        val bindings = MelodyProviderMerge.bindingsOf(envOff)
        assertEquals("earL", bindings.batteryLeft)
        assertEquals("earR", bindings.batteryRight)
        assertEquals(listOf("earCase", "battery.case", "battery.box"), bindings.batteryCaseKeys)
        assertEquals("noiseMode", bindings.ancModeState)
        assertEquals("noise.setMode", bindings.ancModeAction)
        assertEquals("val", bindings.ancModeParam)
        assertEquals(listOf("wearing", "bothInEar", "inEar"), bindings.wearKeys)

        val ancOff = requireNotNull(MelodyProviderMerge.ancOf(envOff))
        assertEquals(listOf("off", "anc"), ancOff.modes.map { it.state })

        val panelOff = MelodyProviderMerge.panelOf(envOff, "Fallback")
        assertTrue(panelOff.present)
        assertEquals(2, panelOff.effectiveGroups.size)
        assertEquals("melody_bridge_advanced", panelOff.effectiveGroups[0].key)
        assertEquals("melody_bridge_group_2", panelOff.effectiveGroups[1].key)
        assertEquals(listOf("gameMode"), panelOff.effectiveGroups[0].rows.map { it.state })
        val linkRow = panelOff.effectiveGroups[1].rows.single()
        assertEquals(MelodyPanelRowKind.LINK, linkRow.kind)
        assertEquals("eq", linkRow.target)

        // Flip gating capabilities to true
        val liveOn = mapOf(
            "cap.wind" to entry(StateValue.BooleanValue(true)),
            "cap.ldac" to entry(StateValue.BooleanValue(true)),
        )
        val envOn = builder.build(managed, liveState = liveOn)
        val ancOn = requireNotNull(MelodyProviderMerge.ancOf(envOn))
        assertEquals(listOf("off", "anc", "wind"), ancOn.modes.map { it.state })

        val panelOn = MelodyProviderMerge.panelOf(envOn, "Fallback")
        assertEquals(2, panelOn.effectiveGroups[0].rows.size)
        assertEquals("LDAC Active", panelOn.effectiveGroups[0].rows[1].title)
    }

    @Test
    fun gatingTracker_firesOnlyOnReadyOrGatingStateChange_ignoringBatteryChanges() {
        val tracker = MelodyGatingTracker()
        val mac = "AA:BB:CC:DD:EE:FF"

        assertFalse(
            tracker.shouldReproject(mac, v6Definition, DeviceLifecycleState.Connecting, emptyMap()),
        )
        assertTrue(
            tracker.shouldReproject(
                mac,
                v6Definition,
                DeviceLifecycleState.Ready,
                mapOf("earL" to StateValue.IntValue(90), "cap.wind" to StateValue.BooleanValue(false)),
            ),
        )
        // High-frequency battery update must NOT retrigger support invalidation
        assertFalse(
            tracker.shouldReproject(
                mac,
                v6Definition,
                DeviceLifecycleState.Ready,
                mapOf("earL" to StateValue.IntValue(50), "cap.wind" to StateValue.BooleanValue(false)),
            ),
        )
        // Gating state flip DOES retrigger support invalidation
        assertTrue(
            tracker.shouldReproject(
                mac,
                v6Definition,
                DeviceLifecycleState.Ready,
                mapOf("earL" to StateValue.IntValue(50), "cap.wind" to StateValue.BooleanValue(true)),
            ),
        )
    }
}
