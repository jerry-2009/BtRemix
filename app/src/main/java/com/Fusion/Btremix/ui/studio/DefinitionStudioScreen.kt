package com.Fusion.Btremix.ui.studio

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.Fusion.Btremix.definition.api.StateDefinitionType
import com.Fusion.Btremix.definition.api.effectiveEnumValues
import com.Fusion.Btremix.definition.simulator.StudioPreview
import com.Fusion.Btremix.definition.validator.ValidationSeverity
import com.Fusion.Btremix.device.runtime.DeviceAction
import com.Fusion.Btremix.device.runtime.StateValue
import com.Fusion.Btremix.ui.components.DcCard
import com.Fusion.Btremix.ui.renderer.DefinitionDevicePage
import com.Fusion.Btremix.ui.theme.DcShapes
import com.Fusion.Btremix.ui.theme.DcSpacing

/**
 * Third-party developer studio: edit, validate, simulate and export a Definition without writing
 * Kotlin or touching source control.
 */
@Composable
fun DefinitionStudioScreen(
    state: StudioUiState,
    onEditorChange: (String) -> Unit,
    onValidate: () -> Unit,
    onSaveDraft: (String) -> Unit,
    onLoadDraft: (String) -> Unit,
    onDeleteDraft: (String) -> Unit,
    onToggleSimulation: () -> Unit,
    onAction: (DeviceAction) -> Unit,
    onSelectTarget: (Int) -> Unit,
    onNotificationHex: (String) -> Unit,
    onInject: () -> Unit,
    onExport: (Uri) -> Unit,
    onDismissMessage: () -> Unit,
    modifier: Modifier = Modifier,
    onChangeGate: (String, String) -> Unit = { _, _ -> },
    onResetGates: () -> Unit = {},
) {
    var draftName by rememberSaveable { mutableStateOf("") }
    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null) onExport(uri)
    }
    Column(
        modifier.verticalScroll(rememberScrollState()).padding(DcSpacing.screenPadding),
        verticalArrangement = Arrangement.spacedBy(DcSpacing.md),
    ) {
        Column {
            Text("Definition Studio", style = MaterialTheme.typography.headlineSmall)
            Text(
                "Author a .dcpkg definition, validate it, simulate it and export it — no build step.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        state.message?.let { message ->
            Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = MaterialTheme.shapes.large) {
                Row(Modifier.fillMaxWidth().padding(DcSpacing.md), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        message,
                        Modifier.weight(1f),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                    TextButton(onClick = onDismissMessage) { Text("Dismiss") }
                }
            }
        }
        val errors = state.errors + state.findings.filter { it.severity == ValidationSeverity.ERROR }
            .map { "ERROR · ${it.path}: ${it.message}" }
        val warnings = state.findings.filter { it.severity == ValidationSeverity.WARNING }
        if (warnings.isNotEmpty()) {
            DcCard(Modifier.fillMaxWidth()) {
                Column(verticalArrangement = Arrangement.spacedBy(DcSpacing.xs)) {
                    Text("Warnings · ${warnings.size}", style = MaterialTheme.typography.titleSmall)
                    warnings.forEach {
                        Text("WARNING · ${it.path}: ${it.message}", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
        if (errors.isNotEmpty()) {
            Surface(color = MaterialTheme.colorScheme.errorContainer, shape = MaterialTheme.shapes.large) {
                Column(
                    Modifier.fillMaxWidth().padding(DcSpacing.md),
                    verticalArrangement = Arrangement.spacedBy(DcSpacing.xs),
                ) {
                    Text("Validation errors", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onErrorContainer)
                    errors.forEach { error ->
                        Text(error, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onErrorContainer)
                    }
                }
            }
        }

        OutlinedTextField(
            value = state.editor,
            onValueChange = onEditorChange,
            modifier = Modifier.fillMaxWidth(),
            label = { Text("definition.json") },
            textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
            shape = MaterialTheme.shapes.large,
            // Keep the primary actions reachable without scrolling on a phone-sized viewport.
            minLines = 8,
            maxLines = 14,
        )

        Row(horizontalArrangement = Arrangement.spacedBy(DcSpacing.sm)) {
            FilledTonalButton(onClick = onValidate, modifier = Modifier.weight(1f)) { Text("Validate") }
            OutlinedButton(onClick = onToggleSimulation, enabled = !state.busy, modifier = Modifier.weight(1f)) {
                Text(if (state.simulator == null) "Simulate" else "Stop simulation")
            }
        }
        OutlinedButton(
            enabled = state.definitionId != null,
            onClick = { exportLauncher.launch("${state.definitionId}-${state.version}.dcpkg") },
            modifier = Modifier.fillMaxWidth(),
        ) { Text("Export .dcpkg") }

        state.definitionId?.let { id ->
            Text(
                "Parsed: $id v${state.version} · schema ${state.schemaVersion}",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Text("Drafts", style = MaterialTheme.typography.titleMedium)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(DcSpacing.sm)) {
            OutlinedTextField(
                value = draftName,
                onValueChange = { draftName = it },
                modifier = Modifier.weight(1f),
                label = { Text("Draft name") },
                singleLine = true,
                shape = MaterialTheme.shapes.large,
            )
            Button(onClick = { onSaveDraft(draftName) }, enabled = draftName.isNotBlank()) { Text("Save") }
        }
        if (state.drafts.isEmpty()) {
            Text("No drafts yet", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            state.drafts.forEach { draft ->
                DcCard(modifier = Modifier.fillMaxWidth()) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(draft.name, style = MaterialTheme.typography.bodyMedium)
                            Text(
                                listOfNotNull(draft.definitionId, draft.version).joinToString(" · ").ifBlank { "unreadable" },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        TextButton(onClick = { onLoadDraft(draft.name) }) { Text("Load") }
                        TextButton(onClick = { onDeleteDraft(draft.name) }) { Text("Delete") }
                    }
                }
            }
        }

        state.preview?.let { preview ->
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            GateControls(preview, onChangeGate, onResetGates)
            if (state.simulator == null) {
                Text("Start simulation to send actions to the virtual device.")
            }
            DefinitionDevicePage(
                definition = preview.definition,
                state = preview.entries,
                onAction = onAction,
                actionsEnabled = state.simulator != null,
            )
        }
        state.simulator?.let { simulator ->
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            SimulatorSection(simulator, onSelectTarget, onNotificationHex, onInject)
        }
    }
}

@Composable
private fun SimulatorSection(
    simulator: SimulatorUiState,
    onSelectTarget: (Int) -> Unit,
    onNotificationHex: (String) -> Unit,
    onInject: () -> Unit,
) {
    Text("Simulator", style = MaterialTheme.typography.titleMedium)
    Text(
        "${simulator.definition.id} v${simulator.definition.manifest.version} — actions and notifications run against an in-memory device.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    simulator.actionError?.let { error ->
        Surface(color = MaterialTheme.colorScheme.errorContainer, shape = MaterialTheme.shapes.large) {
            Text(
                "$error",
                Modifier.fillMaxWidth().padding(DcSpacing.md),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onErrorContainer,
            )
        }
    }

    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    Text("Inject notification", style = MaterialTheme.typography.titleMedium)
    if (simulator.notifyTargets.isEmpty()) {
        Text("This definition declares no notification characteristics.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    } else {
        Row(horizontalArrangement = Arrangement.spacedBy(DcSpacing.sm)) {
            simulator.notifyTargets.forEachIndexed { index, target ->
                Surface(
                    onClick = { onSelectTarget(index) },
                    color = if (index == simulator.selectedTarget) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHighest,
                    contentColor = if (index == simulator.selectedTarget) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                    shape = DcShapes.pill,
                ) {
                    Text(
                        target.characteristicUuid.toString().take(8),
                        Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(DcSpacing.sm)) {
            OutlinedTextField(
                value = simulator.notificationHex,
                onValueChange = onNotificationHex,
                modifier = Modifier.weight(1f),
                label = { Text("Notification HEX") },
                placeholder = { Text("4D") },
                singleLine = true,
                shape = MaterialTheme.shapes.large,
            )
            Button(onClick = onInject) { Text("Inject") }
        }
    }

    Spacer(Modifier.height(DcSpacing.xs))
    Text("Recorded writes (${simulator.writes.size})", style = MaterialTheme.typography.titleMedium)
    if (simulator.writes.isEmpty()) {
        Text("No writes yet", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    } else {
        simulator.writes.takeLast(20).forEach { write ->
            Text(write, style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace)
        }
    }
    simulator.message?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary) }
}

@Composable
internal fun GateControls(
    preview: StudioPreview,
    onChange: (String, String) -> Unit,
    onReset: () -> Unit,
) {
    if (preview.keys.isNotEmpty()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Preview states", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            TextButton(onClick = onReset, enabled = preview.overrides.isNotEmpty()) { Text("Reset overrides") }
        }
        Text("Overrides affect this preview only.", style = MaterialTheme.typography.bodySmall)
    }
    preview.keys.forEach { key ->
        val model = preview.definition.states.getValue(key)
        val value = preview.entries[key]?.value
        DcCard(Modifier.fillMaxWidth()) {
            Column(verticalArrangement = Arrangement.spacedBy(DcSpacing.xs)) {
                Text(if (key in preview.overrides) "$key · overridden" else key)
                when (model.type) {
                    StateDefinitionType.BOOLEAN -> Switch(
                        checked = (value as? StateValue.BooleanValue)?.value == true,
                        onCheckedChange = { onChange(key, it.toString()) },
                    )
                    StateDefinitionType.ENUM -> model.effectiveEnumValues(preview.definition.enums).forEach { (id, label) ->
                        TextButton(onClick = { onChange(key, id) }) {
                            Text(if (value == StateValue.StringValue(id)) "✓ $label" else label)
                        }
                    }
                    else -> {
                        var input by remember(key, value, key in preview.overrides) {
                            mutableStateOf(value.asInput())
                        }
                        val valid = preview.parseValue(key, input) != null
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            OutlinedTextField(
                                value = input,
                                onValueChange = { input = it },
                                label = { Text(if (model.type == StateDefinitionType.BYTES) "HEX" else model.type.name) },
                                modifier = Modifier.weight(1f),
                                singleLine = true,
                                isError = !valid,
                            )
                            TextButton(enabled = valid, onClick = { onChange(key, input) }) { Text("Apply") }
                        }
                    }
                }
            }
        }
    }
    preview.panel?.let { panel ->
        Text("Melody preview", style = MaterialTheme.typography.titleMedium)
        Text("ANC · " + panel.modes.joinToString(" / ").ifEmpty { "—" })
        panel.groups.forEach { group ->
            DcCard(Modifier.fillMaxWidth()) {
                Column(verticalArrangement = Arrangement.spacedBy(DcSpacing.sm)) {
                    Text(group.title, style = MaterialTheme.typography.titleSmall)
                    group.rows.forEach { row ->
                        Text(
                            listOfNotNull(
                                row.title,
                                row.target?.let { "LINK → $it" } ?: row.kind,
                                row.options.takeIf { it.isNotEmpty() }?.joinToString(" / "),
                                if (!row.enabled) "Disabled" else null,
                            ).joinToString(" · "),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
            }
        }
    }
}

private fun StateValue?.asInput(): String = when (this) {
    is StateValue.StringValue -> value
    is StateValue.IntValue -> value.toString()
    is StateValue.LongValue -> value.toString()
    is StateValue.FloatValue -> value.toString()
    is StateValue.DoubleValue -> value.toString()
    is StateValue.BytesValue -> value.joinToString(" ") { "%02X".format(it) }
    else -> ""
}
