package com.Fusion.Btremix.definition.ui

import com.Fusion.Btremix.definition.api.StandardCapabilityCatalog
import com.Fusion.Btremix.definition.api.UiLayoutMode
import com.Fusion.Btremix.definition.api.UiNode
import com.Fusion.Btremix.definition.json.DefinitionJsonCodec
import com.Fusion.Btremix.definition.json.DefinitionJsonException
import com.Fusion.Btremix.definition.validator.DefinitionValidator
import com.Fusion.Btremix.device.runtime.StateValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoUiAndMelodyDeriverTest {
    private fun source(
        ui: String = "",
        panel: String = "",
        version: Int = 6,
    ) = """
        {
          "manifest":{"id":"test.derived","displayName":"Test","version":"1","schemaVersion":$version,
            "matchers":[{"type":"nameExact","value":"Test"}]},
          "protocol":{},
          "states":{
            "battery.left":{"type":"integer","min":0,"max":100},
            "battery.leftCharging":{"type":"boolean"},
            "ancMode":{"type":"enum","enumValues":{"off":"关闭","anc":"降噪","ambient":"通透"}},
            "ancLevel":{"type":"integer","min":1,"max":5},
            "wear.both":{"type":"boolean"},
            "wear.autoPause":{"type":"boolean"},
            "eq.preset":{"type":"enum","enumValues":{"flat":"标准","bass":"低音"}},
            "audio.spatial":{"type":"boolean"},
            "controls.leftTap":{"type":"enum","enumValues":{"play":"播放"}},
            "device.firmwareVersion":{"type":"string"},
            "custom.enabled":{"type":"boolean"}
          },
          "actions":{
            "battery.refresh":{"displayName":"刷新"},
            "anc.setMode":{"displayName":"选择","parameters":[{"name":"mode","type":"string"}]},
            "anc.setLevel":{"displayName":"等级","parameters":[{"name":"level","type":"integer"}]},
            "wear.setAutoPause":{"displayName":"自动暂停","parameters":[{"name":"enabled","type":"boolean"}]},
            "eq.setPreset":{"displayName":"预设","parameters":[{"name":"preset","type":"string"}]},
            "audio.setSpatial":{"displayName":"空间","parameters":[{"name":"value","type":"boolean"}]},
            "controls.setLeftTap":{"displayName":"操作","parameters":[{"name":"value","type":"string"}]},
            "device.findRight":{"displayName":"查找"},
            "custom.set":{"displayName":"自定义","parameters":[{"name":"value","type":"boolean"}],"resultState":"custom.enabled"},
            "custom.refresh":{"displayName":"更新"}
          },
          "melody":{"support":{"name":"Test"}$panel}
          $ui
        }
    """.trimIndent()

    @Test
    fun minimalV6_isStrictlyValidAndProducesOrderedSectionsAndBindings() {
        assertEquals(emptyList<Any>(), DefinitionValidator.lint(source()))
        val definition = DefinitionJsonCodec.decode(source())
        assertTrue(definition.ui.children.isEmpty())
        assertNull(definition.melody?.bindings)
        val schema = definition.effectiveUi
        assertEquals(UiLayoutMode.AUTO, schema.mode)
        val sections = schema.children.map { it as UiNode.Section }
        assertEquals(StandardCapabilityCatalog.Domain.entries.map { it.id } + "extra", sections.map { it.id })
        val meter = sections[0].children.first() as UiNode.Progress
        assertEquals("battery.left", meter.state)
        assertEquals("battery.leftCharging", meter.chargingState)
        assertEquals(2, sections[0].children.size)
        assertTrue(sections[1].children.first() is UiNode.Segmented)
        val slider = sections[1].children.last() as UiNode.Slider
        assertFalse(UiNodeGateEvaluator.evaluate(slider, true, definition, emptyMap()).enabled)
        val active = mapOf("ancMode" to StateValue.StringValue("anc"))
        assertTrue(UiNodeGateEvaluator.evaluate(slider, true, definition, active).enabled)
        assertTrue("ancMode" in UiNodeGateEvaluator.collectGatingStateKeys(definition))
        assertTrue(sections[2].children.last() is UiNode.Switch)
        assertTrue(sections[3].children.single() is UiNode.Segmented)
        assertTrue(sections[4].children.single() is UiNode.Switch)
        assertTrue(sections[5].children.single() is UiNode.Segmented)
        assertTrue(sections[6].children.last() is UiNode.Button)
        assertEquals("custom.set", (sections.last().children.first() as UiNode.Switch).action)
        assertEquals("custom.refresh", (sections.last().children.last() as UiNode.Button).action)
        val bindings = requireNotNull(definition.effectiveMelody?.bindings)
        assertEquals("battery.leftCharging", bindings.battery?.leftCharging)
        assertNull(bindings.battery?.right)
        assertEquals("wear.both", bindings.wear?.bothInEar)
        assertEquals("mode", bindings.anc?.modeParam)
        assertEquals("level", bindings.anc?.levelParam)
        assertNull(definition.copy(melody = null).effectiveMelody)
    }

    @Test
    fun merge_preservesNestedReferencesAndAppendsOnlyMissingStandardRows() {
        val raw = source(ui = ""","ui":{"mode":"merge","children":[{"type":"column","children":[
            {"type":"value","state":"ancMode"},{"type":"button","action":"battery.refresh","label":"手写"}
        ]}]}""")
        assertTrue(DefinitionValidator.lint(raw).isEmpty())
        val definition = DefinitionJsonCodec.decode(raw)
        val nodes = definition.effectiveUi.children
        assertSame(definition.ui.children.single(), nodes.first())
        val sections = nodes.filterIsInstance<UiNode.Section>()
        assertEquals(7, sections.size)
        assertFalse(sections.first().children.any { it is UiNode.Button })
        assertTrue(sections[1].children.single() is UiNode.Slider)
        assertEquals("高级功能", definition.effectiveMelody?.panel?.sectionTitle)
    }

    @Test
    fun explicitOrLegacyLayouts_preserveDefaultsAndManualNodes() {
        for (raw in listOf(
            source(version = 5),
            source(ui = ""","ui":{"mode":"EXPLICIT"}"""),
            source(ui = ""","ui":{"children":[{"type":"value","state":"wear.both"}]}"""),
        )) {
            val definition = DefinitionJsonCodec.decode(raw)
            assertSame(definition.ui, definition.effectiveUi)
            assertTrue(requireNotNull(definition.effectiveMelody).panel.hideSections.isEmpty())
            assertNull(definition.effectiveMelody?.panel?.sectionTitle)
        }
    }

    @Test
    fun auto_ignoresManualLayoutButRespectsExplicitPanelAndBindings() {
        val definition = DefinitionJsonCodec.decode(
            source(
                ui = ""","ui":{"mode":"auto","children":[{"type":"text","text":"unused"}]}""",
                panel = ""","panel":{"hideSections":[],"sectionTitle":"自选"},"bindings":{"wear":{"bothInEar":"custom.enabled"}}""",
            ),
        )
        assertTrue(definition.effectiveUi.children.first() is UiNode.Section)
        val melody = requireNotNull(definition.effectiveMelody)
        assertTrue(melody.panel.hasExplicitHideSections)
        assertTrue(melody.panel.hideSections.isEmpty())
        assertEquals("自选", melody.panel.sectionTitle)
        assertEquals("custom.enabled", melody.bindings?.wear?.bothInEar)
        assertNull(melody.bindings?.anc)
    }

    @Test
    fun incompatibleWriter_cannotDispatchAnIncompleteAction() {
        val raw = source().replace(""""name":"level","type":"integer"""", """"name":"level","type":"boolean"""")
        val nodes = DefinitionJsonCodec.decode(raw).effectiveUi.children.filterIsInstance<UiNode.Section>()
            .flatMap { it.children }
        assertTrue(nodes.filterIsInstance<UiNode.Value>().any { it.state == "ancLevel" })
        assertFalse(nodes.any { it is UiNode.Slider || it is UiNode.Button && it.action == "anc.setLevel" })
    }

    @Test
    fun strictLint_stillChecksUnknownFieldsAndIgnoredReferences() {
        val raw = source(ui = ""","ui":{"mode":"auto","typo":0,"children":[{"type":"value","state":"missing"}]}""")
        val paths = DefinitionValidator.lint(raw).map { it.path }
        assertTrue("ui.typo" in paths)
        assertTrue("ui.children[0].state" in paths)
        assertFalse("ui.mode" in paths)
    }

    @Test(expected = DefinitionJsonException::class)
    fun invalidMode_isRejected() {
        DefinitionJsonCodec.decode(source(ui = ""","ui":{"mode":"other"}"""))
    }
}
