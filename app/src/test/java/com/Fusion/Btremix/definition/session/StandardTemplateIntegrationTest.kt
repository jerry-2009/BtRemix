package com.Fusion.Btremix.definition.session

import com.Fusion.Btremix.definition.api.UiNode
import com.Fusion.Btremix.definition.json.JsonParser
import com.Fusion.Btremix.definition.json.JsonValue
import com.Fusion.Btremix.definition.packages.DevicePackageReader
import com.Fusion.Btremix.definition.packages.DevicePackageValidator
import com.Fusion.Btremix.definition.simulator.DeviceSimulator
import com.Fusion.Btremix.device.runtime.ActionResult
import com.Fusion.Btremix.device.runtime.DeviceAction
import com.Fusion.Btremix.device.runtime.StateValue
import com.Fusion.Btremix.melody.api.MelodyProviderMerge
import com.Fusion.Btremix.melody.config.MelodyManagedDevice
import com.Fusion.Btremix.melody.projection.MelodyProjectionBuilder
import com.Fusion.Btremix.melody.projection.MelodyTemplateSource
import com.Fusion.Btremix.scripting.api.ScriptExpression
import com.Fusion.Btremix.tools.btxc.BtxcCompiler
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StandardTemplateIntegrationTest {
    private val source = Path.of("../packs/examples/standard-earbuds/device.btdsl.json5")
    private val compiled = BtxcCompiler().compile(source)
    private val definition = DevicePackageValidator().validate(DevicePackageReader().read(compiled.dcpkgBytes)).primaryDevice.definition

    @Test
    fun compactExample_derivesControlsGateAndBridgeRoutesAfterPackageRoundTrip() {
        assertTrue(Files.readAllLines(source).size <= 80)
        assertTrue(compiled.warnings.isEmpty())
        assertFalse(compiled.definitionJson.contains("\"ui\""))
        assertNull(definition.melody?.bindings)
        val sections = definition.effectiveUi.children.map { it as UiNode.Section }
        assertEquals(listOf("std.battery", "std.anc", "std.wear"), sections.map { it.id })
        assertEquals(3, sections.first().children.filterIsInstance<UiNode.Progress>().size)
        val slider = sections[1].children.filterIsInstance<UiNode.Slider>().single()
        assertEquals("anc.setLevel", slider.action)
        assertEquals(
            ScriptExpression.Equals(ScriptExpression.State("ancMode"), ScriptExpression.Literal(StateValue.StringValue("anc"))),
            slider.enabledWhen,
        )

        val melody = requireNotNull(definition.melody)
        assertTrue(melody.support.suppressMelodyTransport)
        val device = MelodyManagedDevice("00:11:22:33:44:55", melody.support.name, definition, melody)
        val builder = MelodyProjectionBuilder(MelodyTemplateSource { Files.readString(Path.of("src/main").resolve(it)) })
        val envelope = builder.build(device)
        val whitelist = (JsonParser.parse(envelope) as JsonValue.Object).values.getValue("whitelist") as JsonValue.Object
        val function = whitelist.values.getValue("function") as JsonValue.Object
        assertEquals(3, (function.values.getValue("noiseReductionMode") as JsonValue.Array).values.size)
        val policy = requireNotNull(MelodyProviderMerge.ancOf(envelope))
        assertEquals(listOf(1, 5, 2), policy.modes.map { it.modeType })
        assertEquals("anc.setMode", policy.modeAction)
        assertEquals("mode", policy.modeParam)
        assertEquals("level", policy.strengthParam)
        assertEquals(listOf(1, 3, 5), requireNotNull(policy.strength).levels.map { it.level })
        assertEquals("battery.leftCharging", MelodyProviderMerge.bindingsOf(envelope).batteryLeftCharging)
        val panel = MelodyProviderMerge.panelOf(envelope, "Fallback")
        assertEquals("高级功能", panel.sectionTitle)
        val pause = panel.effectiveGroups.flatMap { it.rows }.single { it.action == "wear.setAutoPause" }
        assertEquals("enabled", pause.param)
    }

    @Test
    fun compactExample_decodesNotificationsAndSendsConfiguredControlBytes(): Unit = runBlocking {
        val simulator = DeviceSimulator(definition)
        val session = simulator.start()
        try {
            val target = simulator.notifyTargets.single()
            fun frame(command: Int, vararg payload: Int) =
                byteArrayOf(0xaa.toByte(), 0x55, command.toByte(), payload.size.toByte(), 0) +
                    payload.map { it.toByte() }.toByteArray()

            simulator.injectNotification(target, frame(0x90, 0xd2, 80, 0xff) + frame(0x41, 2))
            withTimeout(3000) {
                // The simulator replays one emission while the session attaches its collector.
                session.state.entries.first { it["battery.left"]?.value == StateValue.IntValue(82) }
                simulator.injectNotification(target, frame(0x42, 4) + frame(0x43, 1, 1, 0))
                session.state.entries.first {
                    it["wear.both"]?.value == StateValue.BooleanValue(true) &&
                        it["ancMode"]?.value == StateValue.StringValue("ambient") &&
                        it["ancLevel"]?.value == StateValue.IntValue(4) &&
                        it["battery.left"]?.value == StateValue.IntValue(82)
                }
            }
            assertEquals(StateValue.BooleanValue(true), session.state.value("battery.leftCharging"))
            assertEquals(StateValue.IntValue(80), session.state.value("battery.right"))
            assertNull(session.state.value("battery.case"))

            suspend fun control(id: String, param: String, value: StateValue, expected: ByteArray) {
                assertEquals(ActionResult.Success(value), session.execute(DeviceAction(id, mapOf(param to value))))
                assertArrayEquals(expected, simulator.writes.last().data)
            }
            control("anc.setMode", "mode", StateValue.StringValue("anc"), frame(0x30, 5))
            control("anc.setLevel", "level", StateValue.IntValue(3), frame(0x31, 3))
            control("wear.setAutoPause", "enabled", StateValue.BooleanValue(true), frame(0x32, 1))
        } finally {
            simulator.stop()
        }
    }
}
