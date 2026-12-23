package com.Fusion.Btremix.definition.packages

import com.Fusion.Btremix.definition.api.LoadedDeviceDefinition
import com.Fusion.Btremix.definition.api.UiNode
import com.Fusion.Btremix.definition.api.effectiveEnumValues
import com.Fusion.Btremix.definition.json.JsonParser
import com.Fusion.Btremix.definition.json.JsonValue
import com.Fusion.Btremix.device.runtime.StateEntry
import com.Fusion.Btremix.device.runtime.StateSource
import com.Fusion.Btremix.device.runtime.StateValue
import com.Fusion.Btremix.melody.api.MelodyPanelRowKind
import com.Fusion.Btremix.melody.api.MelodyProviderMerge
import com.Fusion.Btremix.melody.config.MelodyManagedDevice
import com.Fusion.Btremix.melody.projection.MelodyProjectionBuilder
import com.Fusion.Btremix.melody.projection.MelodyTemplateSource
import com.Fusion.Btremix.tools.btxc.BundlePackCompiler
import com.Fusion.Btremix.ui.devices.visibleSection
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SonyAudioPackageTest {
    private val builder = MelodyProjectionBuilder(
        MelodyTemplateSource { Files.readString(Path.of("src/main").resolve(it)) },
    )

    @Test
    fun everyModel_exposesPhoneSpatialAudioWithoutAnEarphoneCommand() {
        assertEquals(63, models.size)
        for (model in models) {
            val melody = requireNotNull(model.effectiveMelody) { model.id }
            assertFalse(model.id, "sound" in melody.panel.hideSections)
            assertFalse(model.id, "audio.setSpatial" in model.actions)
            val envelope = JsonParser.parse(project(model)) as JsonValue.Object
            val whitelist = envelope.values.getValue("whitelist") as JsonValue.Object
            val function = whitelist.values.getValue("function") as JsonValue.Object
            assertEquals(model.id, JsonParser.parse("[0,1]"), function.values["spatialTypes"])
        }
    }

    @Test
    fun noiseControl_agreesAcrossDevicePageActionAndMelody() {
        val threeModes = listOf("anc", "off", "ambient")
        val noiseCancelling = models.filter { "anc" in it.manifest.capabilities && it.id != "sony.wfc510" }
            .map { it.id }.toSet()
        for (model in models) {
            val expected = when {
                model.id == "sony.wfc510" -> listOf("off", "ambient")
                model.id in noiseCancelling -> threeModes
                else -> emptyList()
            }
            assertEquals(model.id, model.ui.children, model.effectiveUi.children)
            val controls = model.effectiveUi.children.filterIsInstance<UiNode.Section>()
                .flatMap { it.children }.filterIsInstance<UiNode.Segmented>().filter { it.state == "ancMode" }
            assertEquals(model.id, expected, controls.flatMap { it.options })
            val state = model.states["ancMode"]
            val parameter = model.actions["anc.setMode"]?.parameters?.single()
            assertEquals(model.id, expected.toSet(), state?.effectiveEnumValues(model.enums).orEmpty().keys)
            assertEquals(model.id, expected.toSet(), parameter?.effectiveEnumValues(model.enums).orEmpty().keys)
            val anc = MelodyProviderMerge.ancOf(project(model))
            val modes = anc?.modes.orEmpty()
            assertEquals(model.id, expected, modes.map { it.state })
            assertEquals(model.id, expected.map { threeModes.indexOf(it) }, modes.map { it.protocolIndex })
            if (expected.isNotEmpty()) {
                assertEquals(model.id, null, anc?.strength)
                assertEquals(model.id, "anc.setMode", anc?.modeAction)
                assertEquals(model.id, "mode", anc?.modeParam)
            }
        }
        assertTrue(noiseCancelling.containsAll(listOf("sony.wf1000xm3", "sony.wh1000xm3")))
        assertEquals(18, noiseCancelling.size)
    }

    @Test
    fun ambientLevel_routesToOneVisibleSheetInsteadOfAHostSlider() {
        val values = mapOf("available.anc" to StateValue.BooleanValue(true))
        val ready = values.mapValues { StateEntry(it.value, Instant.EPOCH, StateSource.NOTIFICATION) }
        assertEquals(18, models.count { "ancLevel" in it.states })
        for (model in models) {
            val before = MelodyProviderMerge.panelOf(project(model), model.id).groups.flatMap { it.rows }
            assertFalse(model.id, before.any { it.target == "device" })
            val rows = MelodyProviderMerge.panelOf(project(model, ready), model.id).groups.flatMap { it.rows }
            assertFalse(model.id, rows.any { it.state == "ancLevel" || it.action == "anc.setLevel" })
            val links = rows.filter { it.kind == MelodyPanelRowKind.LINK && it.target == "device" }
            if ("ancLevel" !in model.states) {
                assertTrue(model.id, links.isEmpty())
                continue
            }
            assertEquals(model.id, 1, links.size)
            val link = links.single()
            assertFalse(model.id, link.unavailable)
            val section = requireNotNull(model.visibleSection(requireNotNull(link.target), values)) { model.id }
            assertEquals(model.id, section.title, link.title)
            val slider = section.children.filterIsInstance<UiNode.Slider>().single()
            assertEquals(model.id, "ancLevel", slider.state)
            assertEquals(model.id, "anc.setLevel", slider.action)
            assertTrue(model.id, section.children.filterIsInstance<UiNode.Switch>().any { it.action == "anc.setFocusOnVoice" })
        }
    }

    @Test
    fun equalizerSectionsExposeAllBandsWhenReady() {
        val ready = mapOf("available.eq" to StateValue.BooleanValue(true))
        val sizes = models.mapNotNull { model ->
            val section = model.visibleSection("eq", ready) ?: return@mapNotNull null
            val eq = section.children.filterIsInstance<UiNode.Equalizer>().single()
            assertTrue(eq.showCurve)
            assertTrue(eq.bands.all { it.state in model.states && it.action in model.actions })
            eq.bands.size
        }
        assertEquals(setOf(6, 10), sizes.toSet())
    }

    private fun project(model: LoadedDeviceDefinition, liveState: Map<String, StateEntry> = emptyMap()): String {
        val device = MelodyManagedDevice(
            "00:11:22:33:44:55", model.manifest.displayName, model, requireNotNull(model.effectiveMelody),
        )
        return builder.build(device, liveState = liveState)
    }

    companion object {
        private val models by lazy {
            BundlePackCompiler().compile(Path.of("../packs/sony.audio")).devicePackage.devices.map { it.definition }
        }
    }
}
