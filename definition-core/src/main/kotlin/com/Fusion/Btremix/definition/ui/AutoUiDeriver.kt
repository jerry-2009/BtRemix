package com.Fusion.Btremix.definition.ui

import com.Fusion.Btremix.definition.api.ActionDefinition
import com.Fusion.Btremix.definition.api.DefinitionSchema
import com.Fusion.Btremix.definition.api.LoadedDeviceDefinition
import com.Fusion.Btremix.definition.api.StandardCapabilityCatalog
import com.Fusion.Btremix.definition.api.StandardCapabilityCatalog.Domain
import com.Fusion.Btremix.definition.api.StateDefinition
import com.Fusion.Btremix.definition.api.StateDefinitionType
import com.Fusion.Btremix.definition.api.UiLayoutMode
import com.Fusion.Btremix.definition.api.UiNode
import com.Fusion.Btremix.definition.api.UiSchema
import com.Fusion.Btremix.definition.api.effectiveEnumValues
import com.Fusion.Btremix.device.runtime.StateValue
import com.Fusion.Btremix.scripting.api.ScriptExpression

object AutoUiDeriver {
    fun mode(definition: LoadedDeviceDefinition): UiLayoutMode {
        if (definition.manifest.schemaVersion < DefinitionSchema.VERSION_V6) return UiLayoutMode.EXPLICIT
        definition.ui.mode?.let { return it }
        return if (definition.ui.children.isEmpty() && StandardCapabilityCatalog.containsStandardKey(definition)) {
            UiLayoutMode.AUTO
        } else {
            UiLayoutMode.EXPLICIT
        }
    }

    fun resolve(definition: LoadedDeviceDefinition): UiSchema {
        val mode = mode(definition)
        if (mode == UiLayoutMode.EXPLICIT) return definition.ui
        val manual = if (mode == UiLayoutMode.MERGE) definition.ui.children else emptyList()
        val used = References().apply { collect(manual) }
        val sections = linkedMapOf<Domain?, MutableList<UiNode>>()
        fun emit(domain: Domain?, node: UiNode) {
            sections.getOrPut(domain) { mutableListOf() }.add(node)
        }
        val catalog = StandardCapabilityCatalog
        for (state in catalog.states(definition)) {
            val entry = catalog.match(state) ?: continue
            if (!used.states.add(state.key)) continue
            val writer = catalog.writer(definition, state)?.takeIf { used.actions.add(it.id) }
            val gate = if (state.key == "ancLevel") ancGate(definition) else null
            val node = if (entry.domain == Domain.BATTERY && state.type == StateDefinitionType.INTEGER) {
                val charging = definition.states["${state.key}Charging"]?.takeIf {
                    it.type == StateDefinitionType.BOOLEAN && used.states.add(it.key)
                }
                UiNode.Progress(state.key, chargingState = charging?.key)
            } else {
                control(state, writer, gate)
            }
            emit(entry.domain, node)
        }
        for ((id, button) in catalog.buttons) {
            val action = definition.actions[id] ?: continue
            if (action.parameters.none { it.required } && used.actions.add(id)) {
                emit(button.first, UiNode.Button(action.displayName.takeUnless { it == id } ?: button.second, id))
            }
        }
        if (mode == UiLayoutMode.AUTO) {
            val byResult = definition.actions.values.groupBy { it.resultState }
            for (state in definition.states.values) {
                if (state.key in used.states) continue
                val id = byResult[state.key]?.singleOrNull()?.id ?: setterName(state.key)
                val writer = catalog.writer(definition, state, id)?.takeIf {
                    state.type in editableTypes && used.actions.add(it.id)
                }
                emit(null, control(state, writer))
            }
            for ((id, action) in definition.actions) {
                if (id in used.actions) continue
                // A button must never dispatch an incomplete argument list.
                val node = if (action.parameters.none { it.required }) {
                    UiNode.Button(action.displayName, id)
                } else {
                    UiNode.Text(text = "${action.displayName}（需要参数）")
                }
                emit(null, node)
            }
        }
        val generated = (Domain.entries + null).mapNotNull { domain ->
            val nodes = sections[domain] ?: return@mapNotNull null
            UiNode.Section(domain?.title ?: "更多功能", id = domain?.id ?: "extra", children = nodes)
        }
        return definition.ui.copy(children = manual + generated, mode = mode)
    }

    private fun setterName(key: String): String {
        val prefix = key.substringBeforeLast('.', "")
        val name = key.substringAfterLast('.').replaceFirstChar(Char::uppercase)
        return if (prefix.isEmpty()) "set$name" else "$prefix.set$name"
    }

    private val editableTypes = setOf(
        StateDefinitionType.BOOLEAN, StateDefinitionType.ENUM, StateDefinitionType.INTEGER, StateDefinitionType.NUMBER,
    )

    private fun control(state: StateDefinition, action: ActionDefinition?, gate: ScriptExpression? = null): UiNode {
        if (action == null) return UiNode.Value(state.key, enabledWhen = gate)
        return when (state.type) {
            StateDefinitionType.BOOLEAN -> UiNode.Switch(state.key, action.id)
            StateDefinitionType.ENUM -> UiNode.Segmented(state.key, action.id, enabledWhen = gate)
            StateDefinitionType.INTEGER, StateDefinitionType.NUMBER -> UiNode.Slider(state.key, action.id, enabledWhen = gate)
            else -> UiNode.Value(state.key)
        }
    }

    private fun ancGate(definition: LoadedDeviceDefinition): ScriptExpression? {
        val mode = definition.states["ancMode"] ?: return null
        if ("anc" !in mode.effectiveEnumValues(definition.enums)) return null
        return ScriptExpression.Equals(ScriptExpression.State(mode.key), ScriptExpression.Literal(StateValue.StringValue("anc")))
    }

    private class References {
        val states = mutableSetOf<String>()
        val actions = mutableSetOf<String>()

        fun collect(nodes: List<UiNode>) {
            for (node in nodes) {
                when (node) {
                    is UiNode.Section -> collect(node.children)
                    is UiNode.Column -> collect(node.children)
                    is UiNode.Link -> node.subtitleState?.let(states::add)
                    is UiNode.Text -> node.state?.let(states::add)
                    is UiNode.Progress -> {
                        states.add(node.state)
                        node.chargingState?.let(states::add)
                    }
                    is UiNode.Value -> states.add(node.state)
                    is UiNode.Button -> actions.add(node.action)
                    is UiNode.Switch -> record(node.state, node.action)
                    is UiNode.Equalizer -> {
                        node.bands.forEach { record(it.state, it.action) }
                        node.resetAction?.let(actions::add)
                    }
                    is UiNode.Slider -> record(node.state, node.action)
                    is UiNode.Segmented -> record(node.state, node.action)
                }
            }
        }

        private fun record(state: String, action: String) {
            states.add(state)
            actions.add(action)
        }
    }
}

fun LoadedDeviceDefinition.stateLabel(key: String, generated: Boolean = effectiveUi !== ui): String {
    val state = states[key] ?: return key
    state.displayName?.takeIf { it.isNotBlank() }?.let { return it }
    return if (generated) StandardCapabilityCatalog.match(state)?.title ?: key else key
}
