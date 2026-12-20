package com.Fusion.Btremix.melody.projection

import com.Fusion.Btremix.definition.api.UiNode
import com.Fusion.Btremix.definition.json.DefinitionJsonCodec
import com.Fusion.Btremix.definition.packages.DevicePackageReader
import com.Fusion.Btremix.definition.packages.DevicePackageValidator
import com.Fusion.Btremix.definition.packages.DevicePackageWriter
import com.Fusion.Btremix.definition.validator.DefinitionValidator
import com.Fusion.Btremix.device.runtime.StateValue
import com.Fusion.Btremix.melody.api.MelodyAncRedirectPolicy
import com.Fusion.Btremix.melody.api.MelodyAncStates
import com.Fusion.Btremix.melody.api.MelodyEarphoneProjection
import com.Fusion.Btremix.melody.api.MelodyProviderMerge
import com.Fusion.Btremix.melody.api.WireValue
import com.Fusion.Btremix.melody.config.MelodyManagedDevice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AutomaticProjectionTest {
    private val mac = "AA:BB:CC:DD:EE:01"

    private fun project(
        level: String = """{"type":"enum","enumValues":{"auto":"自动","medium":"中","low":"低","high":"高"}}""",
        parameterType: String = "string",
        panel: String = "",
    ): String {
        val source = """
            {
              "manifest":{"id":"test.auto","displayName":"Test","version":"1","schemaVersion":6,"runtimeApi":2,
                "matchers":[{"type":"nameExact","value":"Test"}]},
              "protocol":{},
              "states":{
                "battery.left":{"type":"integer","min":0,"max":100},
                "battery.leftCharging":{"type":"boolean"},
                "ancMode":{"type":"enum","enumValues":{"off":"关闭","anc":"降噪","transparency":"通透","adaptive":"自适应"}},
                "ancLevel":$level,
                "wear.left":{"type":"boolean"},
                "wear.right":{"type":"boolean"},
                "wear.autoPause":{"type":"boolean"}
              },
              "actions":{
                "anc.setMode":{"displayName":"模式","parameters":[{"name":"value","type":"string"}]},
                "anc.setLevel":{"displayName":"强度","parameters":[{"name":"level","type":"$parameterType"}]},
                "wear.setAutoPause":{"displayName":"自动暂停","parameters":[{"name":"enabled","type":"boolean"}]}
              },
              "melody":{"support":{"name":"Test"}$panel}
            }
        """.trimIndent()
        assertEquals(emptyList<Any>(), DefinitionValidator.lint(source))
        val bytes = DevicePackageWriter.encode("test.auto", "1", source)
        val pack = DevicePackageValidator().validate(DevicePackageReader().read(bytes))
        assertEquals(1, pack.packageFormat)
        val definition = pack.primaryDevice.definition
        assertEquals(listOf("std.battery", "std.anc", "std.wear"), definition.effectiveUi.children.map { it.id })
        assertTrue(definition.effectiveUi.children.all { it is UiNode.Section })
        val device = MelodyManagedDevice(
            mac = mac,
            name = "Test",
            definition = definition,
            melody = requireNotNull(definition.melody),
        )
        return MelodyProjectionBuilder(MelodyTemplateSource { null }).build(device)
    }

    @Test
    fun minimalPackage_exposesNativeAndCustomRowsWithoutDuplicateControls() {
        val envelope = project()
        assertTrue(envelope.contains("\"noiseReductionMode\""))
        val policy = requireNotNull(MelodyProviderMerge.ancOf(envelope))
        assertEquals(listOf(1, 5, 2, 10), policy.modes.map { it.modeType })
        assertEquals("anc.setMode", policy.modeAction)
        assertEquals("value", policy.modeParam)
        val panel = MelodyProviderMerge.panelOf(envelope, "Fallback")
        assertEquals("高级功能", panel.sectionTitle)
        assertEquals(setOf("devices", "control", "other", "earphone", "about", "my", "guide"), panel.hideSections)
        val row = panel.effectiveGroups.flatMap { it.rows }.single()
        assertEquals("wear.setAutoPause", row.action)
        assertEquals("enabled", row.param)
        val bindings = MelodyProviderMerge.bindingsOf(envelope)
        assertEquals("battery.leftCharging", bindings.batteryLeftCharging)
        val wear = mapOf("wear.left" to true, "wear.right" to false)
        assertEquals(false, bindings.bothInEar(wear::get))
        assertEquals(true, bindings.bothInEar { key -> true.takeIf { key.startsWith("wear.") } })
        assertNull(bindings.bothInEar { key -> true.takeIf { key == "wear.left" } })
    }

    @Test
    fun enumStrength_roundTripsOriginalKeysThroughLiveProjectionAndRedirect() {
        val policy = requireNotNull(MelodyProviderMerge.ancOf(project()))
        val strength = requireNotNull(policy.strength)
        assertEquals(listOf(3, 8, 4, 7), strength.levels.map { it.modeType })
        for (key in listOf("auto", "medium", "low", "high")) {
            val raw = mapOf("ancLevel" to WireValue.Text(key))
            val level = MelodyAncStates.levelOfStates(raw, strength = strength)
            val live = MelodyEarphoneProjection.from("ready", null, "anc", policy.modes, level, strength)
            val index = strength.levels.first { it.enumValue == key }.protocolIndex
            assertEquals(index, live.noiseModeIndex)
            val redirect = MelodyAncRedirectPolicy.decide(mac, index, true, policy, null)
            assertEquals(
                MelodyAncRedirectPolicy.Decision.Redirect("anc.setLevel", mapOf("level" to StateValue.StringValue(key))),
                redirect,
            )
        }
        assertNull(MelodyAncStates.levelOfStates(mapOf("ancLevel" to WireValue.Text("unknown")), strength = strength))
    }

    @Test
    fun integerStrength_respectsStepAndExplicitEmptyPanel() {
        val envelope = project(
            """{"type":"integer","min":1,"max":11,"step":2}""",
            "integer",
            ""","panel":{"hideSections":[],"sectionTitle":"工具"}""",
        )
        val panel = MelodyProviderMerge.panelOf(envelope, "Fallback")
        assertEquals("工具", panel.sectionTitle)
        assertTrue(panel.hideSections.isEmpty())
        val policy = requireNotNull(MelodyProviderMerge.ancOf(envelope))
        val levels = requireNotNull(policy.strength).levels
        assertEquals(listOf(1, 5, 11), levels.map { it.level })
        assertEquals(
            MelodyAncRedirectPolicy.Decision.Redirect("anc.setLevel", mapOf("level" to StateValue.IntValue(5))),
            MelodyAncRedirectPolicy.decide(mac, levels[1].protocolIndex, true, policy, null),
        )
    }

    @Test
    fun eqPresetWithOff_isNotMistakenForANativeAncMode() {
        val definition = DefinitionJsonCodec.decode(
            """
            {
              "manifest":{"id":"test.eq","displayName":"Test","version":"1","schemaVersion":6,
                "matchers":[{"type":"nameExact","value":"Test"}]},
              "states":{"eq.preset":{"type":"enum","enumValues":{"off":"关闭","bass":"低音"}}},
              "melody":{"support":{"name":"Test"}}
            }
            """.trimIndent(),
        )
        assertTrue(MelodyCapabilityMap.ancPlan(definition).isEmpty)
        assertEquals("eq.preset", MelodyUiRouting.advancedGroup(definition)?.rows?.single()?.state)
    }

    @Test
    fun unrecognizedEnumStrength_remainsAvailableAsACustomRow() {
        val envelope = project("""{"type":"enum","enumValues":{"soft":"柔和","strong":"强"}}""")
        assertNull(requireNotNull(MelodyProviderMerge.ancOf(envelope)).strength)
        val rows = MelodyProviderMerge.panelOf(envelope, "Fallback").effectiveGroups.flatMap { it.rows }
        assertEquals(listOf("anc.setLevel", "wear.setAutoPause"), rows.map { it.action })
    }
}
