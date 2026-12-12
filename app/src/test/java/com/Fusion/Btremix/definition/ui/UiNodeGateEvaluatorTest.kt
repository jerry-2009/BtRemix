package com.Fusion.Btremix.definition.ui

import com.Fusion.Btremix.definition.api.ActionDefinition
import com.Fusion.Btremix.definition.api.ActionParameterDefinition
import com.Fusion.Btremix.definition.api.DefinitionManifest
import com.Fusion.Btremix.definition.api.DefinitionRuntimeApi
import com.Fusion.Btremix.definition.api.DefinitionSchema
import com.Fusion.Btremix.definition.api.DeviceMatchRule
import com.Fusion.Btremix.definition.api.LoadedDeviceDefinition
import com.Fusion.Btremix.definition.api.MelodyAncDefinition
import com.Fusion.Btremix.definition.api.MelodyAncMode
import com.Fusion.Btremix.definition.api.MelodySectionDefinition
import com.Fusion.Btremix.definition.api.MelodySupportDefinition
import com.Fusion.Btremix.definition.api.StateDefinition
import com.Fusion.Btremix.definition.api.StateDefinitionType
import com.Fusion.Btremix.definition.api.UiNode
import com.Fusion.Btremix.definition.api.UiSchema
import com.Fusion.Btremix.device.runtime.StateValue
import com.Fusion.Btremix.scripting.api.ScriptExpression
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UiNodeGateEvaluatorTest {

    private fun sampleDefinition(): LoadedDeviceDefinition {
        val visibleExpr = ScriptExpression.State("cap.wind")
        val enabledExpr = ScriptExpression.Equals(
            ScriptExpression.State("ready"),
            ScriptExpression.Literal(StateValue.BooleanValue(true)),
        )
        return LoadedDeviceDefinition(
            manifest = DefinitionManifest(
                id = "lab.gate.test",
                displayName = "GateTest",
                version = "1.0.0",
                schemaVersion = DefinitionSchema.VERSION_V6,
                runtimeApi = DefinitionRuntimeApi.V2,
                matchers = listOf(DeviceMatchRule.NameExact("GateTest")),
            ),
            states = mapOf(
                "cap.wind" to StateDefinition("cap.wind", StateDefinitionType.BOOLEAN),
                "ready" to StateDefinition("ready", StateDefinitionType.BOOLEAN),
                "battery.left" to StateDefinition("battery.left", StateDefinitionType.INTEGER),
                "ancMode" to StateDefinition(
                    key = "ancMode",
                    type = StateDefinitionType.ENUM,
                    enumValues = mapOf("off" to "Off", "anc" to "ANC", "wind" to "Wind"),
                ),
            ),
            actions = mapOf(
                "anc.setMode" to ActionDefinition(
                    id = "anc.setMode",
                    displayName = "Set Mode",
                    parameters = listOf(
                        ActionParameterDefinition(
                            name = "mode",
                            type = StateDefinitionType.ENUM,
                            enumValues = mapOf("off" to "Off", "anc" to "ANC", "wind" to "Wind"),
                        ),
                    ),
                ),
            ),
            ui = UiSchema(
                children = listOf(
                    UiNode.Segmented(
                        state = "ancMode",
                        action = "anc.setMode",
                        options = listOf("off", "anc", "wind"),
                        optionGates = mapOf("wind" to visibleExpr),
                        enabledWhen = enabledExpr,
                    ),
                    UiNode.Switch(
                        state = "ready",
                        action = "anc.setMode",
                        visibleWhen = visibleExpr,
                    ),
                ),
            ),
            melody = MelodySectionDefinition(
                support = MelodySupportDefinition(name = "GateTest"),
                anc = MelodyAncDefinition(
                    modes = listOf(
                        MelodyAncMode(modeType = 1, protocolIndex = 0, state = "off"),
                        MelodyAncMode(modeType = 5, protocolIndex = 1, state = "anc"),
                        MelodyAncMode(modeType = 10, protocolIndex = 2, state = "wind", visibleWhen = visibleExpr),
                    ),
                ),
            ),
        )
    }

    @Test
    fun evaluate_filtersOptionsPropagatesParentEnabled_andDegradesMissingStatesSafely() {
        val def = sampleDefinition()
        val segmented = def.ui.children[0] as UiNode.Segmented
        val gatedSwitch = def.ui.children[1]

        // Missing gating states degrade safely to false -> switch hidden, wind option filtered, disabled
        val cold = UiNodeGateEvaluator.evaluate(segmented, parentEnabled = true, def, emptyMap())
        assertTrue(cold.visible)
        assertFalse(cold.enabled)
        assertEquals(listOf("off", "anc"), cold.allowedOptions)
        assertFalse(UiNodeGateEvaluator.evaluate(gatedSwitch, parentEnabled = true, def, emptyMap()).visible)

        // Parent disabled overrides child enabled even when child enabledWhen is true
        val readyNoWind = mapOf(
            "ready" to StateValue.BooleanValue(true),
            "cap.wind" to StateValue.BooleanValue(false),
        )
        val disabledParent = UiNodeGateEvaluator.evaluate(segmented, parentEnabled = false, def, readyNoWind)
        assertFalse(disabledParent.enabled)

        // With ready=true & cap.wind=true: all options visible and enabled
        val allReady = mapOf(
            "ready" to StateValue.BooleanValue(true),
            "cap.wind" to StateValue.BooleanValue(true),
        )
        val open = UiNodeGateEvaluator.evaluate(segmented, parentEnabled = true, def, allReady)
        assertTrue(open.visible)
        assertTrue(open.enabled)
        assertEquals(listOf("off", "anc", "wind"), open.allowedOptions)
        assertTrue(UiNodeGateEvaluator.evaluate(gatedSwitch, parentEnabled = true, def, allReady).visible)
    }

    @Test
    fun segmentedWithAllOptionsFilteredOut_becomesInvisible() {
        val def = sampleDefinition()
        val onlyWindSegmented = UiNode.Segmented(
            state = "ancMode",
            action = "anc.setMode",
            options = listOf("wind"),
            optionGates = mapOf("wind" to ScriptExpression.State("cap.wind")),
        )
        val hidden = UiNodeGateEvaluator.evaluate(
            onlyWindSegmented,
            parentEnabled = true,
            def,
            mapOf("cap.wind" to StateValue.BooleanValue(false)),
        )
        assertFalse(hidden.visible)
        assertEquals(emptyList<String>(), hidden.allowedOptions)
    }

    @Test
    fun collectGatingStateKeys_andFingerprint_ignoreNonGatingStates() {
        val def = sampleDefinition()
        assertEquals(setOf("cap.wind", "ready"), UiNodeGateEvaluator.collectGatingStateKeys(def))

        val fp1 = UiNodeGateEvaluator.gatingFingerprint(
            def,
            mapOf(
                "cap.wind" to StateValue.BooleanValue(true),
                "ready" to StateValue.BooleanValue(false),
                "battery.left" to StateValue.IntValue(80),
            ),
        )
        val fp2 = UiNodeGateEvaluator.gatingFingerprint(
            def,
            mapOf(
                "cap.wind" to StateValue.BooleanValue(true),
                "ready" to StateValue.BooleanValue(false),
                "battery.left" to StateValue.IntValue(20),
            ),
        )
        val fp3 = UiNodeGateEvaluator.gatingFingerprint(
            def,
            mapOf(
                "cap.wind" to StateValue.BooleanValue(false),
                "ready" to StateValue.BooleanValue(false),
            ),
        )
        assertEquals(fp1, fp2)
        assertNotEquals(fp1, fp3)
    }
}
