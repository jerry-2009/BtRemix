package com.Fusion.Btremix.ui.renderer

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.Fusion.Btremix.definition.api.LoadedDeviceDefinition
import com.Fusion.Btremix.definition.api.StateDefinitionType
import com.Fusion.Btremix.definition.api.UiLayoutMode
import com.Fusion.Btremix.definition.api.UiNode
import com.Fusion.Btremix.definition.api.effectiveEnumValues
import com.Fusion.Btremix.definition.ui.UiGateResult
import com.Fusion.Btremix.definition.ui.UiNodeGateEvaluator
import com.Fusion.Btremix.definition.ui.stateLabel
import com.Fusion.Btremix.device.runtime.DeviceAction
import com.Fusion.Btremix.device.runtime.StateEntry
import com.Fusion.Btremix.device.runtime.StateValue
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.basic.Button
import io.github.suqi8.coui.kmp.basic.ButtonDefaults
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.LinearProgressIndicator
import io.github.suqi8.coui.kmp.basic.SliderDefaults
import io.github.suqi8.coui.kmp.basic.SmallTitle
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.preference.ArrowPreference
import io.github.suqi8.coui.kmp.preference.RadioButtonLocation
import io.github.suqi8.coui.kmp.preference.RadioButtonPreference
import io.github.suqi8.coui.kmp.preference.SliderPreference
import io.github.suqi8.coui.kmp.preference.SwitchPreference
import io.github.suqi8.coui.kmp.theme.COUITheme
import io.github.suqi8.coui.kmp.window.WindowDialog

internal fun LoadedDeviceDefinition.hasVisibleContent(
    nodes: List<UiNode>,
    values: Map<String, StateValue>,
): Boolean = nodes.any { node ->
    val gate = UiNodeGateEvaluator.evaluate(node, true, this, values)
    gate.visible && when (node) {
        is UiNode.Section -> hasVisibleContent(node.children, values)
        is UiNode.Column -> hasVisibleContent(node.children, values)
        else -> true
    }
}

@Composable
fun CouiDefinitionSectionContent(
    definition: LoadedDeviceDefinition,
    section: UiNode.Section,
    state: Map<String, StateEntry>,
    onAction: (DeviceAction) -> Unit,
    modifier: Modifier = Modifier,
    onOpenLink: ((String) -> Unit)? = null,
    actionsEnabled: Boolean = true,
) {
    val values = remember(state) { state.mapValues { (_, entry) -> entry.value } }
    val gate = UiNodeGateEvaluator.evaluate(section, actionsEnabled, definition, values)
    if (!gate.visible) return
    val renderer = CouiRenderer(definition, values, onAction, onOpenLink)
    Column(modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        renderer.Blocks(section.children, gate.enabled, generated = false)
    }
}

@Composable
fun CouiDefinitionDevicePage(
    definition: LoadedDeviceDefinition,
    state: Map<String, StateEntry>,
    onAction: (DeviceAction) -> Unit,
    modifier: Modifier = Modifier,
    onOpenLink: ((String) -> Unit)? = null,
    actionsEnabled: Boolean = true,
) {
    val values = remember(state) { state.mapValues { (_, entry) -> entry.value } }
    val renderer = CouiRenderer(definition, values, onAction, onOpenLink)
    val layout = definition.effectiveUi
    Column(modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(layout.title ?: definition.displayName, style = COUITheme.textStyles.headlineS)
        renderer.Blocks(layout.children, actionsEnabled)
    }
}

private data class VisibleNode(val node: UiNode, val gate: UiGateResult, val generated: Boolean) {
    val standalone: Boolean get() = node is UiNode.Button || node is UiNode.Section
}

private class CouiRenderer(
    val definition: LoadedDeviceDefinition,
    val values: Map<String, StateValue>,
    val onAction: (DeviceAction) -> Unit,
    val onOpenLink: ((String) -> Unit)?,
) {
    // Evaluate columns before grouping so hidden nodes never leave orphan dividers.
    private fun groups(nodes: List<UiNode>, parentEnabled: Boolean, generated: Boolean?): List<List<VisibleNode>> {
        val blocks = mutableListOf<MutableList<VisibleNode>>()
        fun append(node: UiNode, enabled: Boolean, isGenerated: Boolean) {
            val gate = UiNodeGateEvaluator.evaluate(node, enabled, definition, values)
            if (!gate.visible) return
            if (node is UiNode.Column) {
                node.children.forEach { append(it, gate.enabled, isGenerated) }
                return
            }
            if (node is UiNode.Section && !definition.hasVisibleContent(node.children, values)) return
            val item = VisibleNode(node, gate, isGenerated)
            val previous = blocks.lastOrNull()
            if (previous != null && !previous.first().standalone && !item.standalone) {
                previous.add(item)
            } else {
                blocks.add(mutableListOf(item))
            }
        }

        val mode = definition.effectiveUi.mode
        nodes.forEachIndexed { index, node ->
            val isGenerated = generated ?: (mode == UiLayoutMode.AUTO ||
                (mode == UiLayoutMode.MERGE && index >= definition.ui.children.size))
            append(node, parentEnabled, isGenerated)
        }
        return blocks
    }

    @Composable
    fun Blocks(nodes: List<UiNode>, parentEnabled: Boolean, generated: Boolean? = null) {
        groups(nodes, parentEnabled, generated).forEach { group ->
            val first = group.first()
            when (val node = first.node) {
                is UiNode.Section -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SmallTitle(text = node.title, insideMargin = PaddingValues(horizontal = 16.dp))
                    Blocks(node.children, first.gate.enabled, first.generated)
                }
                is UiNode.Button -> Button(
                    onClick = { onAction(DeviceAction(node.action, node.args)) },
                    enabled = first.gate.enabled,
                    colors = ButtonDefaults.buttonColorsPrimary(),
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(node.label) }
                else -> Card(Modifier.fillMaxWidth()) {
                    group.forEachIndexed { index, item ->
                        if (index > 0) {
                            Spacer(
                                Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp)
                                    .height(0.5.dp)
                                    .background(COUITheme.colorScheme.divider),
                            )
                        }
                        key(item.node) { Preference(item) }
                    }
                }
            }
        }
    }

    private fun dispatch(action: String, value: StateValue) {
        onAction(DeviceAction(action, mapOf(actionParameter(definition, action) to value)))
    }

    @Composable
    private fun Preference(item: VisibleNode) {
        val (node, gate, generated) = item
        val colors = COUITheme.colorScheme
        val styles = COUITheme.textStyles
        when (node) {
            is UiNode.Switch -> SwitchPreference(
                title = definition.stateLabel(node.state, generated),
                checked = (values[node.state] as? StateValue.BooleanValue)?.value ?: false,
                enabled = gate.enabled,
                onCheckedChange = { dispatch(node.action, StateValue.BooleanValue(it)) },
            )
            is UiNode.Equalizer -> GraphicEq(node, definition, values, gate.enabled, true, onAction)
            is UiNode.Slider -> SliderRow(node, gate.enabled, generated)
            is UiNode.Link -> ArrowPreference(
                title = node.title,
                summary = node.subtitleState?.let { displayValue(values[it]) },
                enabled = gate.enabled && onOpenLink != null,
                onClick = { onOpenLink?.invoke(node.target) },
            )
            is UiNode.Value -> BasicComponent(
                title = definition.stateLabel(node.state, generated),
                enabled = gate.enabled,
                endActions = {
                    val unit = definition.states[node.state]?.unit?.let { " $it" }.orEmpty()
                    Text(
                        displayValue(values[node.state], generated) + unit,
                        style = styles.bodyXL,
                        color = colors.labelSecondary,
                    )
                },
            )
            is UiNode.Text -> Text(
                text = node.text ?: node.state?.let { displayValue(values[it]) }.orEmpty(),
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                style = styles.bodyM,
                color = if (gate.enabled) colors.labelSecondary else colors.disabledNeutral,
            )
            is UiNode.Segmented -> ChoicePreference(
                title = definition.stateLabel(node.state, generated),
                options = gate.allowedOptions.distinct(),
                labels = definition.states[node.state]?.effectiveEnumValues(definition.enums).orEmpty(),
                selected = (values[node.state] as? StateValue.StringValue)?.value,
                enabled = gate.enabled,
                onSelect = { dispatch(node.action, StateValue.StringValue(it)) },
            )
            is UiNode.Progress -> Column(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                val value = values[node.state]
                val charging = node.chargingState?.let { values[it] } == StateValue.BooleanValue(true)
                val unit = definition.states[node.state]?.unit?.let { " $it" } ?: if (generated && value != null) "%" else ""
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(definition.stateLabel(node.state, generated), Modifier.weight(1f), style = styles.bodyM)
                    Text(
                        displayValue(value, generated) + unit + if (charging) " · 充电中" else "",
                        style = styles.bodyM,
                        color = colors.labelSecondary,
                    )
                }
                LinearProgressIndicator(
                    progress = numericValue(value).toFloat().coerceIn(0f, 100f) / 100f,
                    modifier = Modifier.fillMaxWidth(),
                    enabled = gate.enabled,
                )
            }
            is UiNode.Column, is UiNode.Section, is UiNode.Button -> error("Expected a preference row")
        }
    }

    @Composable
    private fun SliderRow(node: UiNode.Slider, enabled: Boolean, generated: Boolean) {
        val model = definition.states[node.state]
        val range = (model?.min?.toFloat() ?: 0f)..(model?.max?.toFloat() ?: 100f)
        val stepCount = steps(model?.step, range)
        val value = values[node.state]
        val external = numericValue(value).toFloat()
        var dragging by remember(node.state) { mutableStateOf(false) }
        var local by remember(node.state) { mutableStateOf(external) }
        LaunchedEffect(external, dragging) { if (!dragging) local = external }
        val unitSuffix = model?.unit?.let { " $it" }.orEmpty()
        val shown = if (dragging || value != null) {
            if (model?.type == StateDefinitionType.INTEGER) local.toInt().toString() + unitSuffix
            else "%.1f%s".format(local, unitSuffix)
        } else {
            displayValue(value, generated)
        }
        SliderPreference(
            title = definition.stateLabel(node.state, generated),
            valueText = shown,
            value = local.coerceIn(range.start, range.endInclusive),
            valueRange = range,
            steps = stepCount,
            enabled = enabled,
            hapticEffect = if (stepCount > 0) {
                SliderDefaults.SliderHapticEffect.Step
            } else {
                SliderDefaults.SliderHapticEffect.Edge
            },
            onValueChange = {
                dragging = true
                local = it
            },
            onValueChangeFinished = {
                dragging = false
                dispatch(node.action, numericArgument(model?.type, local.toDouble()))
            },
        )
    }
}

@Composable
private fun ChoicePreference(
    title: String,
    options: List<String>,
    labels: Map<String, String>,
    selected: String?,
    enabled: Boolean,
    onSelect: (String) -> Unit,
) {
    fun label(option: String) = labels[option]?.takeIf { it.isNotBlank() } ?: option

    var openedOptions by remember { mutableStateOf<List<String>?>(null) }
    var show by remember { mutableStateOf(false) }
    ArrowPreference(
        title = title,
        enabled = enabled,
        endActions = {
            Text(
                text = selected?.let(::label) ?: "未选择",
                style = COUITheme.textStyles.bodyM,
                color = if (enabled) COUITheme.colorScheme.labelSecondary else COUITheme.colorScheme.disabledNeutral,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        onClick = {
            if (openedOptions == null) {
                openedOptions = options
                show = true
            }
        },
    )

    // Keep the original rows through the exit animation. Never apply an old index to new options.
    val entries = openedOptions ?: return
    val valid = enabled && entries == options
    LaunchedEffect(valid) {
        if (!valid) show = false
    }
    WindowDialog(
        show = show && valid,
        title = title,
        onDismissRequest = { show = false },
        onDismissFinished = { openedOptions = null },
        customContent = {
            val listState = rememberLazyListState(
                initialFirstVisibleItemIndex = entries.indexOf(selected).coerceAtLeast(0),
            )
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxWidth().selectableGroup(),
            ) {
                items(entries, key = { it }) { option ->
                    RadioButtonPreference(
                        title = label(option),
                        selected = selected == option,
                        radioButtonLocation = RadioButtonLocation.End,
                        onClick = {
                            if (show && valid) {
                                show = false
                                if (option != selected) onSelect(option)
                            }
                        },
                    )
                }
            }
        },
    ) {
        DialogButtonBar(
            negative = DialogButtonBarAction(text = "取消") { show = false },
            positive = null,
        )
    }
}
