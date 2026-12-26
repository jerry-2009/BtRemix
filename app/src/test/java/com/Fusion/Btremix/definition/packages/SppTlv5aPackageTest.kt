package com.Fusion.Btremix.definition.packages

import com.Fusion.Btremix.definition.api.DeviceMatchRule
import com.Fusion.Btremix.definition.api.LoadedDeviceDefinition
import com.Fusion.Btremix.definition.api.MelodySectionPresentation
import com.Fusion.Btremix.definition.api.UiNode
import com.Fusion.Btremix.definition.api.effectiveEnumValues
import com.Fusion.Btremix.definition.json.JsonParser
import com.Fusion.Btremix.definition.json.JsonValue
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
            val linkSections = model.effectiveUi.children.filterIsInstance<UiNode.Section>()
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
            val eqSection = model.effectiveUi.children.filterIsInstance<UiNode.Section>()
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
