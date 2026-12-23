package com.Fusion.Btremix.definition.ui

import com.Fusion.Btremix.definition.api.LoadedDeviceDefinition
import com.Fusion.Btremix.definition.api.UiNode
import com.Fusion.Btremix.definition.api.effectiveEnumValues
import com.Fusion.Btremix.definition.api.expressionLookupContext
import com.Fusion.Btremix.device.runtime.StateValue
import com.Fusion.Btremix.scripting.api.ScriptEvaluationException
import com.Fusion.Btremix.scripting.api.ScriptExpression
import com.Fusion.Btremix.scripting.api.collectStaticReferences
import com.Fusion.Btremix.scripting.api.evaluateScriptExpressionSync

/** Result of evaluating a [UiNode]'s runtime gating expressions against a snapshot. */
data class UiGateResult(
    val visible: Boolean,
    val enabled: Boolean,
    val allowedOptions: List<String> = emptyList(),
)

/**
 * Pure Kotlin evaluator for D1 dynamic UI/ANC feature gating (`visibleWhen`, `enabledWhen`,
 * `optionFilter`). Safe on unready/missing states or runtime errors (degrades to `false`).
 */
object UiNodeGateEvaluator {

    fun isVisible(
        expression: ScriptExpression?,
        definition: LoadedDeviceDefinition,
        stateValues: Map<String, StateValue>,
    ): Boolean = evaluateBooleanGate(expression, definition, stateValues)

    fun isEnabled(
        expression: ScriptExpression?,
        definition: LoadedDeviceDefinition,
        stateValues: Map<String, StateValue>,
    ): Boolean = evaluateBooleanGate(expression, definition, stateValues)

    fun filterOptions(
        node: UiNode.Segmented,
        definition: LoadedDeviceDefinition,
        stateValues: Map<String, StateValue>,
    ): List<String> {
        val baseOptions = node.options.ifEmpty {
            definition.states[node.state]?.effectiveEnumValues(definition.enums)?.keys?.toList().orEmpty()
        }
        if (node.optionGates.isEmpty()) return baseOptions
        return baseOptions.filter { option ->
            evaluateBooleanGate(node.optionGates[option], definition, stateValues)
        }
    }

    fun evaluate(
        node: UiNode,
        parentEnabled: Boolean,
        definition: LoadedDeviceDefinition,
        stateValues: Map<String, StateValue>,
    ): UiGateResult {
        val visibleSelf = isVisible(node.visibleWhen, definition, stateValues)
        val enabledSelf = parentEnabled && isEnabled(node.enabledWhen, definition, stateValues)
        if (!visibleSelf) {
            return UiGateResult(visible = false, enabled = false, allowedOptions = emptyList())
        }
        return when (node) {
            is UiNode.Equalizer -> UiGateResult(
                visible = node.bands.isNotEmpty(),
                enabled = enabledSelf && node.bands.all { it.state in definition.states && it.action in definition.actions },
            )
            is UiNode.Segmented -> {
                val allowed = filterOptions(node, definition, stateValues)
                UiGateResult(
                    visible = allowed.isNotEmpty(),
                    enabled = enabledSelf,
                    allowedOptions = allowed,
                )
            }
            else -> UiGateResult(visible = true, enabled = enabledSelf, allowedOptions = emptyList())
        }
    }

    fun collectGatingStateKeys(definition: LoadedDeviceDefinition): Set<String> {
        val keys = linkedSetOf<String>()
        fun record(expr: ScriptExpression?) {
            if (expr != null) keys += expr.collectStaticReferences().states
        }
        fun walk(nodes: List<UiNode>) {
            nodes.forEach { node ->
                record(node.visibleWhen)
                record(node.enabledWhen)
                when (node) {
                    is UiNode.Column -> walk(node.children)
                    is UiNode.Section -> walk(node.children)
                    is UiNode.Segmented -> node.optionGates.values.forEach(::record)
                    else -> Unit
                }
            }
        }
        walk(definition.effectiveUi.children)
        definition.melody?.anc?.modes?.forEach { mode -> record(mode.visibleWhen) }
        return keys
    }

    fun gatingFingerprint(
        definition: LoadedDeviceDefinition,
        stateValues: Map<String, StateValue>,
    ): String {
        val keys = collectGatingStateKeys(definition)
        if (keys.isEmpty()) return ""
        return keys.sorted().joinToString("|") { key ->
            val encoded = stateValues[key]?.toString() ?: "<missing>"
            "$key=$encoded"
        }
    }

    private fun evaluateBooleanGate(
        expression: ScriptExpression?,
        definition: LoadedDeviceDefinition,
        stateValues: Map<String, StateValue>,
    ): Boolean {
        if (expression == null) return true
        return try {
            val value = evaluateScriptExpressionSync(
                expression = expression,
                snapshotStates = stateValues,
                lookupContext = definition.expressionLookupContext(),
                runtimeApi = definition.manifest.runtimeApi,
            )
            (value as? StateValue.BooleanValue)?.value ?: false
        } catch (_: ScriptEvaluationException) {
            false
        } catch (_: RuntimeException) {
            false
        }
    }
}
