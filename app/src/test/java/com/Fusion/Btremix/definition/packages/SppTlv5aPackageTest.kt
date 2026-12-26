package com.Fusion.Btremix.definition.packages

import com.Fusion.Btremix.definition.api.DeviceMatchRule
import com.Fusion.Btremix.definition.api.LoadedDeviceDefinition
import com.Fusion.Btremix.definition.api.MelodySectionPresentation
import com.Fusion.Btremix.definition.api.UiNode
import com.Fusion.Btremix.definition.api.effectiveEnumValues
import com.Fusion.Btremix.definition.json.JsonParser
import com.Fusion.Btremix.definition.json.JsonValue
import com.Fusion.Btremix.melody.api.MelodyPanelRowKind
import com.Fusion.Btremix.melody.api.MelodyProviderMerge
import com.Fusion.Btremix.melody.config.MelodyManagedDevice
import com.Fusion.Btremix.melody.projection.MelodyProjectionBuilder
import com.Fusion.Btremix.melody.projection.MelodyTemplateSource
import com.Fusion.Btremix.tools.btxc.BundlePackCompiler
import java.nio.file.Files
import java.nio.file.Path
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SppTlv5aPackageTest {
    private val builder = MelodyProjectionBuilder(
        MelodyTemplateSource { Files.readString(Path.of("src/main").resolve(it)) },
    )

    @Test
    fun all21ModelsHaveUniqueIdsAndExposePhoneSpatialAudio() {
        assertEquals(21, models.size)
        assertEquals(21, models.map { it.id }.toSet().size)
        for (model in models) {
            assertTrue(model.id, "spatial" in model.manifest.capabilities)
            val melody = requireNotNull(model.effectiveMelody) { model.id }
            assertFalse(model.id, "sound" in melody.panel.hideSections)
            val envelope = JsonParser.parse(project(model)) as JsonValue.Object
            val whitelist = envelope.values.getValue("whitelist") as JsonValue.Object
            val function = whitelist.values.getValue("function") as JsonValue.Object
            assertEquals(model.id, JsonParser.parse("[0,1]"), function.values["spatialTypes"])
        }
    }

    @Test
    fun deviceNameMatchingDisambiguatesAllModels() {
        val expectations = listOf(
            "HUAWEI FreeBuds 3" to "huawei.3",
            "HUAWEI FreeBuds 4" to "huawei.4",
            "HUAWEI FreeBuds 4E" to "huawei.4e",
            "HUAWEI FreeBuds 5" to "huawei.5",
            "HUAWEI FreeBuds 5i" to "huawei.5i",
            "HUAWEI FreeBuds SE 4 ANC" to "huawei.se4anc",
            "HUAWEI FreeBuds 6" to "huawei.6",
            "HUAWEI FreeBuds 6i" to "huawei.6i",
            "HUAWEI FreeBuds Pro 2" to "huawei.pro2",
            "HUAWEI FreeBuds Pro 3" to "huawei.pro3",
            "HUAWEI FreeBuds Pro 4" to "huawei.pro4",
            "HUAWEI FreeBuds Pro 5" to "huawei.pro5",
            "HUAWEI FreeBuds 7i" to "huawei.7i",
            "HUAWEI FreeBuds 7" to "huawei.7",
            "HUAWEI FreeClip" to "huawei.clip",
            "HUAWEI FreeClip 2" to "huawei.clip2",
            "HUAWEI FreeClip 2 典藏版" to "huawei.clip2.collector",
            "HUAWEI FreeArc" to "huawei.freearc",
            "HUAWEI Eyewear" to "huawei.eyewear",
            "HUAWEI Eyewear 3" to "huawei.eyewear",
            "HUAWEI Eyewear 2" to "huawei.eyewear2",
            "荣耀亲选耳机 X5s Pro" to "honor.x5spro",
        )
        for ((name, expectedId) in expectations) {
            val matched = models.filter { model ->
                model.manifest.matchers.any { m ->
                    m is DeviceMatchRule.NameRegex && Regex(m.pattern).containsMatchIn(name)
                }
            }.maxByOrNull { model ->
                model.manifest.matchers.filterIsInstance<DeviceMatchRule.NameRegex>()
                    .filter { Regex(it.pattern).containsMatchIn(name) }
                    .maxOf { it.priority }
            }
            assertEquals("name=$name", expectedId, matched?.id)
        }
    }

    @Test
    fun noiseControlButtonsMatchExpected3Mode2ModeAndNoneCounts() {
        val threeModes = listOf("anc", "off", "ambient")
        val twoModes = listOf("anc", "off")
        val threeModeIds = setOf(
            "huawei.5i", "huawei.se4anc", "huawei.6i", "huawei.pro2",
            "huawei.pro3", "huawei.pro5", "huawei.7i", "huawei.7", "honor.x5spro",
        )
        val twoModeIds = setOf(
            "huawei.3", "huawei.4", "huawei.4e", "huawei.5", "huawei.6", "huawei.pro4",
        )
        val noAncIds = setOf(
            "huawei.clip", "huawei.clip2", "huawei.clip2.collector",
            "huawei.freearc", "huawei.eyewear", "huawei.eyewear2",
        )
        assertEquals(9, threeModeIds.size)
        assertEquals(6, twoModeIds.size)
        assertEquals(6, noAncIds.size)

        for (model in models) {
            val expected = when (model.id) {
                in threeModeIds -> threeModes
                in twoModeIds -> twoModes
                in noAncIds -> emptyList()
                else -> error("Unclassified model: ${model.id}")
            }
            val anc = MelodyProviderMerge.ancOf(project(model))
            val modes = anc?.modes.orEmpty()
            assertEquals(model.id, expected, modes.map { it.state })
            assertEquals(model.id, expected.map { threeModes.indexOf(it) }, modes.map { it.protocolIndex })
            if (expected.isNotEmpty()) {
                assertEquals(model.id, expected.toSet(), model.states["ancMode"]?.effectiveEnumValues(model.enums).orEmpty().keys)
                assertEquals(model.id, "anc.setMode", anc?.modeAction)
                assertEquals(model.id, "mode", anc?.modeParam)
            }
        }
    }

    @Test
    fun couiHalfSheetLinkTargetsAreUniqueAndValidPerModel() {
        val allowedTargets = setOf("device", "eq", "gestures", "multipoint")
        for (model in models) {
            val linkSections = collectSections(model.effectiveUi.children)
                .filter { it.melodyPresentation == MelodySectionPresentation.LINK }
            val targets = linkSections.map { it.linkTarget }
            assertEquals(model.id, targets.size, targets.toSet().size)
            for (target in targets) {
                assertTrue("${model.id} invalid target=$target", target in allowedTargets)
            }
        }
    }

    @Test
    fun customEqualizerModelsExposeTenValidBands() {
        val expectedCustomEq = setOf(
            "huawei.se4anc", "huawei.6i", "huawei.pro2",
            "huawei.pro5", "huawei.7i", "huawei.7", "huawei.freearc",
        )
        for (model in models) {
            val eqSection = collectSections(model.effectiveUi.children)
                .firstOrNull { it.linkTarget == "eq" }
            val eqNodes = eqSection?.children?.filterIsInstance<UiNode.Equalizer>().orEmpty()
            if (model.id in expectedCustomEq) {
                assertEquals(model.id, 1, eqNodes.size)
                val eq = eqNodes.single()
                assertTrue(model.id, eq.showCurve)
                assertEquals(model.id, 10, eq.bands.size)
                assertTrue(model.id, eq.bands.all { it.state in model.states && it.action in model.actions })
            } else {
                assertTrue(model.id, eqNodes.isEmpty())
            }
        }
    }

    @Test
    fun melodyPanelProjectsInlineControlsAcrossMultipleGroupsAndRoutesComplexControlsToCoui() {
        val threeGroupIds = setOf(
            "huawei.4", "huawei.4e", "huawei.5", "huawei.5i", "huawei.6", "huawei.6i",
            "huawei.pro2", "huawei.pro3", "huawei.pro5", "huawei.7i", "huawei.7",
            "huawei.clip2", "huawei.clip2.collector",
        )
        val twoGroupIds = setOf("huawei.se4anc", "huawei.freearc", "huawei.eyewear2")

        for (model in models) {
            val groups = MelodyProviderMerge.panelOf(project(model), model.id)?.groups.orEmpty()
            val allRows = groups.flatMap { it.rows }

            // No raw slider row may leak into Melody (e.g. FreeBuds 3 9-level dial opens in COUI).
            assertTrue("${model.id} leaked SLIDER row", allRows.none { it.kind == MelodyPanelRowKind.SLIDER })

            when (model.id) {
                in threeGroupIds -> {
                    assertEquals(model.id, 3, groups.size)
                    assertTrue("${model.id} titles=${groups.map { it.title }}", groups.none { it.title == "高级功能" })
                }
                in twoGroupIds -> {
                    assertEquals(model.id, 2, groups.size)
                    assertTrue("${model.id} titles=${groups.map { it.title }}", groups.none { it.title == "高级功能" })
                }
            }
        }

        val pro5 = models.first { it.id == "huawei.pro5" }
        val pro5Groups = MelodyProviderMerge.panelOf(project(pro5), pro5.id)!!.groups
        assertEquals(listOf("降噪与音效", "佩戴与功能", "操控与设备"), pro5Groups.map { it.title })
        assertEquals(MelodyPanelRowKind.SEGMENTED, pro5Groups[0].rows.first { it.state == "ancLevel" }.kind)
        assertEquals(MelodyPanelRowKind.SEGMENTED, pro5Groups[0].rows.first { it.state == "eq.preset" }.kind)
        assertEquals(MelodyPanelRowKind.SEGMENTED, pro5Groups[0].rows.first { it.state == "audio.spatial" }.kind)
        assertEquals(MelodyPanelRowKind.SWITCH, pro5Groups[0].rows.first { it.state == "audio.upscaling" }.kind)
        assertEquals(MelodyPanelRowKind.SWITCH, pro5Groups[0].rows.first { it.state == "audio.lowLatency" }.kind)
        assertEquals(MelodyPanelRowKind.SWITCH, pro5Groups[0].rows.first { it.state == "audio.adaptiveVolume" }.kind)
        assertTrue(pro5Groups[0].rows.any { it.kind == MelodyPanelRowKind.LINK && it.target == "eq" })
        assertEquals(MelodyPanelRowKind.SWITCH, pro5Groups[1].rows.first { it.state == "wear.autoPause" }.kind)
        assertEquals(MelodyPanelRowKind.SWITCH, pro5Groups[1].rows.first { it.state == "audio.multipoint" }.kind)
        assertEquals(MelodyPanelRowKind.SWITCH, pro5Groups[1].rows.first { it.state == "device.caseSound" }.kind)
        assertEquals(MelodyPanelRowKind.SEGMENTED, pro5Groups[1].rows.first { it.state == "device.earTipMaterial" }.kind)
        assertEquals(MelodyPanelRowKind.SWITCH, pro5Groups[1].rows.first { it.state == "controls.voiceControl" }.kind)
        assertEquals(MelodyPanelRowKind.SWITCH, pro5Groups[1].rows.first { it.state == "controls.headMotion" }.kind)
        assertEquals(
            listOf("gestures", "device"),
            pro5Groups[2].rows.filter { it.kind == MelodyPanelRowKind.LINK }.map { it.target },
        )

        val clip2 = models.first { it.id == "huawei.clip2" }
        val clip2Groups = MelodyProviderMerge.panelOf(project(clip2), clip2.id)!!.groups
        assertEquals(listOf("音效与空间音频", "佩戴与功能", "操控与设备"), clip2Groups.map { it.title })
        assertEquals(MelodyPanelRowKind.SEGMENTED, clip2Groups[0].rows.first { it.state == "eq.preset" }.kind)
        assertEquals(MelodyPanelRowKind.SEGMENTED, clip2Groups[0].rows.first { it.state == "audio.spatial" }.kind)
        assertEquals(MelodyPanelRowKind.SEGMENTED, clip2Groups[0].rows.first { it.state == "audio.spatialScene" }.kind)
        assertEquals(MelodyPanelRowKind.SWITCH, clip2Groups[0].rows.first { it.state == "audio.lowLatency" }.kind)
        assertEquals(MelodyPanelRowKind.SWITCH, clip2Groups[0].rows.first { it.state == "audio.noisyVolumeBoost" }.kind)
        assertEquals(MelodyPanelRowKind.SWITCH, clip2Groups[1].rows.first { it.state == "wear.autoPause" }.kind)
        assertEquals(MelodyPanelRowKind.SWITCH, clip2Groups[1].rows.first { it.state == "device.dropReminder" }.kind)
        assertEquals(
            listOf("gestures", "device"),
            clip2Groups[2].rows.filter { it.kind == MelodyPanelRowKind.LINK }.map { it.target },
        )
    }

    private fun collectSections(nodes: List<UiNode>): List<UiNode.Section> = buildList {
        for (node in nodes) {
            when (node) {
                is UiNode.Section -> {
                    add(node)
                    addAll(collectSections(node.children))
                }
                is UiNode.Column -> addAll(collectSections(node.children))
                else -> Unit
            }
        }
    }

    private fun project(model: LoadedDeviceDefinition): String {
        val device = MelodyManagedDevice(
            "00:11:22:33:44:55", model.manifest.displayName, model, requireNotNull(model.effectiveMelody),
        )
        return builder.build(device, liveState = emptyMap())
    }

    companion object {
        private val models by lazy {
            BundlePackCompiler().compile(Path.of("../packs/spp.tlv5a")).devicePackage.devices.map { it.definition }
        }
    }
}
