package com.Fusion.Btremix.ui.renderer

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.Fusion.Btremix.definition.api.LoadedDeviceDefinition
import com.Fusion.Btremix.definition.api.StateDefinitionType
import com.Fusion.Btremix.definition.api.UiLayoutMode
import com.Fusion.Btremix.definition.api.UiNode
import com.Fusion.Btremix.definition.api.effectiveEnumValues
import com.Fusion.Btremix.definition.ui.UiNodeGateEvaluator
import com.Fusion.Btremix.definition.ui.stateLabel
import com.Fusion.Btremix.device.runtime.DeviceAction
import com.Fusion.Btremix.device.runtime.StateEntry
import com.Fusion.Btremix.device.runtime.StateValue
import com.Fusion.Btremix.ui.theme.DcShapes
import com.Fusion.Btremix.ui.theme.DcSpacing

/** Renders a validated definition without knowing BLE, packets, or Android GATT. */
@Composable
fun DefinitionDevicePage(
    definition: LoadedDeviceDefinition,
    state: Map<String, StateEntry>,
    onAction: (DeviceAction) -> Unit,
    modifier: Modifier = Modifier,
    onOpenLink: ((String) -> Unit)? = null,
    actionsEnabled: Boolean = true,
    sectionModifier: (UiNode.Section) -> Modifier = { Modifier },
) {
    val stateValues = remember(state) { state.mapValues { (_, entry) -> entry.value } }
    Column(modifier.padding(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(DcSpacing.md)) {
        val layout = definition.effectiveUi
        Text(layout.title ?: definition.displayName, style = MaterialTheme.typography.headlineMedium)
        layout.children.forEachIndexed { index, node ->
            val generated = layout.mode == UiLayoutMode.AUTO ||
                (layout.mode == UiLayoutMode.MERGE && index >= definition.ui.children.size)
            DefinitionNode(node, definition, state, stateValues, actionsEnabled, onAction, onOpenLink, sectionModifier, generated)
        }
    }
}

/** Renders one visible [UiNode.Section]'s children directly (no outer card surface) for modal sheets. */
@Composable
fun DefinitionSectionContent(
    definition: LoadedDeviceDefinition,
    section: UiNode.Section,
    state: Map<String, StateEntry>,
    onAction: (DeviceAction) -> Unit,
    modifier: Modifier = Modifier,
    onOpenLink: ((String) -> Unit)? = null,
    actionsEnabled: Boolean = true,
) {
    val stateValues = remember(state) { state.mapValues { (_, entry) -> entry.value } }
    val gate = UiNodeGateEvaluator.evaluate(
        node = section,
        parentEnabled = actionsEnabled,
        definition = definition,
        stateValues = stateValues,
    )
    if (!gate.visible) return
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(DcSpacing.md)) {
        section.children.forEach { child ->
            DefinitionNode(
                node = child,
                definition = definition,
                state = state,
                stateValues = stateValues,
                parentEnabled = gate.enabled,
                onAction = onAction,
                onOpenLink = onOpenLink,
                sectionModifier = { Modifier },
                generated = false,
            )
        }
    }
}

@Composable
private fun DefinitionNode(
    node: UiNode,
    definition: LoadedDeviceDefinition,
    state: Map<String, StateEntry>,
    stateValues: Map<String, StateValue>,
    parentEnabled: Boolean,
    onAction: (DeviceAction) -> Unit,
    onOpenLink: ((String) -> Unit)?,
    sectionModifier: (UiNode.Section) -> Modifier,
    generated: Boolean,
) {
    val gate = UiNodeGateEvaluator.evaluate(node, parentEnabled, definition, stateValues)
    if (!gate.visible) return
    val enabled = gate.enabled
    when (node) {
        is UiNode.Column -> Column(verticalArrangement = Arrangement.spacedBy(DcSpacing.sm)) {
            node.children.forEach {
                DefinitionNode(it, definition, state, stateValues, enabled, onAction, onOpenLink, sectionModifier, generated)
            }
        }
        is UiNode.Section -> Surface(
            modifier = sectionModifier(node),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            shape = MaterialTheme.shapes.large,
        ) {
            Column(Modifier.padding(DcSpacing.md), verticalArrangement = Arrangement.spacedBy(DcSpacing.md)) {
                Text(node.title, style = MaterialTheme.typography.titleMedium)
                node.children.forEach {
                    DefinitionNode(it, definition, state, stateValues, enabled, onAction, onOpenLink, sectionModifier, generated)
                }
            }
        }
        is UiNode.Text -> Text(
            node.text ?: node.state?.let { displayValue(state[it]?.value) }.orEmpty(),
            color = if (enabled) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.38f),
        )
        is UiNode.Value -> {
            val entry = state[node.state]
            val definitionState = definition.states[node.state]
            Column {
                Text(
                    definition.stateLabel(node.state, generated),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    displayValue(entry?.value, generated) + (definitionState?.unit?.let { " $it" } ?: ""),
                    style = MaterialTheme.typography.headlineSmall,
                )
            }
        }
        is UiNode.Switch -> {
            val checked = (state[node.state]?.value as? StateValue.BooleanValue)?.value ?: false
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(definition.stateLabel(node.state, generated))
                Switch(
                    checked = checked,
                    enabled = enabled,
                    onCheckedChange = { onAction(DeviceAction(node.action, mapOf(actionParameter(definition, node.action) to StateValue.BooleanValue(it)))) },
                )
            }
        }
        is UiNode.Equalizer -> androidx.compose.material3.Card {
            GraphicEq(node, definition, state.mapValues { it.value.value }, enabled, false, onAction)
        }
        is UiNode.Slider -> {
            val model = definition.states[node.state]
            val range = (model?.min?.toFloat() ?: 0f)..(model?.max?.toFloat() ?: 100f)
            val external = numericValue(state[node.state]?.value).toFloat()
            var dragging by remember(node.state) { mutableStateOf(false) }
            var local by remember(node.state) { mutableStateOf(external) }
            LaunchedEffect(external, dragging) { if (!dragging) local = external }
            val unitSuffix = model?.unit?.let { " $it" }.orEmpty()
            val shown = if (dragging || state[node.state]?.value != null) {
                if (model?.type == StateDefinitionType.INTEGER) local.toInt().toString() + unitSuffix
                else "%.1f%s".format(local, unitSuffix)
            } else {
                displayValue(state[node.state]?.value, generated)
            }
            Column {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(definition.stateLabel(node.state, generated))
                    Text(shown, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Slider(
                    value = local.coerceIn(range.start, range.endInclusive),
                    enabled = enabled,
                    onValueChange = { dragging = true; local = it },
                    onValueChangeFinished = {
                        dragging = false
                        onAction(
                            DeviceAction(
                                node.action,
                                mapOf(actionParameter(definition, node.action) to numericArgument(model?.type, local.toDouble())),
                            ),
                        )
                    },
                    valueRange = range,
                    steps = steps(model?.step, range),
                )
            }
        }
        is UiNode.Button -> Button(
            onClick = { onAction(DeviceAction(node.action, node.args)) },
            enabled = enabled,
            modifier = Modifier.fillMaxWidth(),
        ) { Text(node.label) }
        is UiNode.Segmented -> Column(verticalArrangement = Arrangement.spacedBy(DcSpacing.sm)) {
            val effectiveOptions = gate.allowedOptions
            Text(
                definition.stateLabel(node.state, generated),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(DcSpacing.sm)) {
                effectiveOptions.forEach { option ->
                    val selected = (state[node.state]?.value as? StateValue.StringValue)?.value == option
                    Surface(
                        onClick = { onAction(DeviceAction(node.action, mapOf(actionParameter(definition, node.action) to StateValue.StringValue(option)))) },
                        enabled = enabled,
                        color = if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerHighest,
                        contentColor = if (selected) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                        shape = DcShapes.pill,
                    ) {
                        val label = if (!generated) option else {
                            definition.states[node.state]?.effectiveEnumValues(definition.enums)?.get(option) ?: option
                        }
                        Text(label, Modifier.padding(horizontal = 18.dp, vertical = 10.dp))
                    }
                }
            }
        }
        // A progress node renders as one self-contained meter block: a label/value line with the bar
        // underneath. A bare bar placed right after a `value` node for the same state reads as if it
        // belonged to the next row, so definitions should use `progress` alone for that state.
        is UiNode.Progress -> {
            val model = definition.states[node.state]
            val value = state[node.state]?.value
            val progress = numericValue(value).toFloat().coerceIn(0f, 100f) / 100f
            val charging = node.chargingState?.let { state[it]?.value } == StateValue.BooleanValue(true)
            val unit = model?.unit?.let { " $it" } ?: if (generated && value != null) "%" else ""
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(definition.stateLabel(node.state, generated), style = MaterialTheme.typography.labelLarge)
                    Text(
                        displayValue(value, generated) + unit + if (charging) " · 充电中" else "",
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
                LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
            }
        }
        is UiNode.Link -> Surface(
            onClick = { onOpenLink?.invoke(node.target) },
            enabled = enabled && onOpenLink != null,
            color = MaterialTheme.colorScheme.surfaceContainerHighest,
            shape = MaterialTheme.shapes.medium,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(node.title, style = MaterialTheme.typography.bodyLarge)
                    node.subtitleState?.let { sub ->
                        Text(
                            displayValue(state[sub]?.value),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

internal fun displayValue(value: StateValue?, generated: Boolean = false): String = when (value) {
    null -> "--"
    is StateValue.BooleanValue -> if (value.value) "On" else "Off"
    is StateValue.IntValue -> value.value.toString()
    is StateValue.LongValue -> value.value.toString()
    is StateValue.FloatValue -> value.value.toString()
    is StateValue.DoubleValue -> value.value.toString()
    is StateValue.StringValue -> value.value
    is StateValue.BytesValue -> value.value.joinToString(" ") { "%02X".format(it) }
    is StateValue.ListValue -> value.value.joinToString()
    is StateValue.MapValue -> value.value.toString()
}

internal fun numericValue(value: StateValue?): Double = when (value) {
    is StateValue.IntValue -> value.value.toDouble()
    is StateValue.LongValue -> value.value.toDouble()
    is StateValue.FloatValue -> value.value.toDouble()
    is StateValue.DoubleValue -> value.value
    else -> 0.0
}

internal fun actionParameter(definition: LoadedDeviceDefinition, action: String): String = definition.actions[action]?.parameters?.firstOrNull()?.name ?: "value"

internal fun numericArgument(type: StateDefinitionType?, value: Double): StateValue = when (type) {
    StateDefinitionType.INTEGER -> StateValue.IntValue(value.toInt())
    else -> StateValue.DoubleValue(value)
}

internal fun steps(step: Double?, range: ClosedFloatingPointRange<Float>): Int = step?.takeIf { it > 0 }?.let { ((range.endInclusive - range.start) / it).toInt().coerceAtLeast(0) - 1 }?.coerceAtLeast(0) ?: 0
