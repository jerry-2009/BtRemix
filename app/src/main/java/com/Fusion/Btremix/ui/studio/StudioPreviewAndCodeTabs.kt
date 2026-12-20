package com.Fusion.Btremix.ui.studio

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.Fusion.Btremix.definition.api.StateDefinitionType
import com.Fusion.Btremix.definition.api.effectiveEnumValues
import com.Fusion.Btremix.definition.validator.ValidationSeverity
import com.Fusion.Btremix.device.runtime.DeviceAction
import com.Fusion.Btremix.device.runtime.StateValue
import com.Fusion.Btremix.ui.components.DcCard
import com.Fusion.Btremix.ui.components.DcDivider
import com.Fusion.Btremix.ui.renderer.DefinitionDevicePage
import com.Fusion.Btremix.ui.theme.DcShapes
import com.Fusion.Btremix.ui.theme.DcSpacing

@Composable
internal fun StudioPreviewTab(
    state: StudioUiState,
    onToggleSimulation: () -> Unit,
    onImportFixture: () -> Unit,
    onTogglePreviewScope: () -> Unit,
    onAction: (DeviceAction) -> Unit,
    onChangeGate: (String, String) -> Unit,
    onResetGates: () -> Unit,
    onSelectTarget: (Int) -> Unit,
    onNotificationHex: (String) -> Unit,
    onInject: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(bottom = DcSpacing.xl),
        verticalArrangement = Arrangement.spacedBy(DcSpacing.md),
    ) {
        val preview = state.preview
        if (preview == null) {
            DcCard(Modifier.fillMaxWidth()) {
                Text(
                    "当前定义尚未通过校验，修复错误后即可实时预览与模拟。",
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            return@Column
        }

        // Simulator control bar
        DcCard(Modifier.fillMaxWidth()) {
            Column(verticalArrangement = Arrangement.spacedBy(DcSpacing.sm)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(DcSpacing.sm)) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            if (state.simulator != null) "模拟设备运行中" else "实时渲染预览",
                            style = MaterialTheme.typography.titleSmall,
                        )
                        Text(
                            if (state.simulator == null) "启动虚拟设备或导入 .btfixture.json5 离线回放"
                            else "${preview.definition.id} v${preview.definition.manifest.version}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Button(onClick = onToggleSimulation, enabled = !state.busy) {
                        Icon(
                            if (state.simulator == null) Icons.Rounded.PlayArrow else Icons.Rounded.Stop,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(if (state.simulator == null) "启动模拟" else "停止模拟")
                    }
                }
                OutlinedButton(
                    onClick = onImportFixture,
                    enabled = !state.busy,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Rounded.UploadFile, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("导入 .btfixture.json5 回放")
                }
            }
        }

        state.fixtureReplay?.let { replay ->
            FixtureReplayResultCard(replay)
        }

        // Rendered device page
        DcCard(Modifier.fillMaxWidth()) {
            DefinitionDevicePage(
                definition = preview.definition,
                state = preview.entries,
                onAction = onAction,
                actionsEnabled = state.simulator != null,
            )
        }

        // Interactive state playground (all states or gate states)
        StatePlaygroundSection(
            preview = preview,
            showAll = state.showAllPreviewStates,
            onToggleScope = onTogglePreviewScope,
            onChange = onChangeGate,
            onReset = onResetGates,
        )

        state.simulator?.let { sim ->
            SimulatorConsoleCard(
                simulator = sim,
                onSelectTarget = onSelectTarget,
                onNotificationHex = onNotificationHex,
                onInject = onInject,
            )
        }
    }
}

@Composable
private fun FixtureReplayResultCard(replay: FixtureReplayUiState) {
    DcCard(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(DcSpacing.xs)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Fixture 回放 · ${replay.suiteName}",
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.titleSmall,
                )
                Text(
                    if (replay.error != null) "错误" else "${replay.passedCount}/${replay.totalCount} 通过",
                    style = MaterialTheme.typography.labelMedium,
                    color = if (replay.error == null && replay.passedCount == replay.totalCount) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.error
                    },
                )
            }
            Text(
                replay.fileName,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            replay.error?.let { err ->
                Text(err, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
            replay.cases.forEach { caseResult ->
                val status = if (caseResult.passed) "PASS" else "FAIL"
                val color = if (caseResult.passed) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                Text(
                    "$status · ${caseResult.name} (${caseResult.stepsExecuted} steps)",
                    style = MaterialTheme.typography.labelMedium,
                    color = color,
                )
                caseResult.failure?.let { f ->
                    Text(
                        "Step #${f.stepIndex} (${f.opName}): ${f.message}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                    f.detail?.takeIf { it.isNotBlank() }?.let { detail ->
                        Text(
                            detail,
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StatePlaygroundSection(
    preview: StudioPreview,
    showAll: Boolean,
    onToggleScope: () -> Unit,
    onChange: (String, String) -> Unit,
    onReset: () -> Unit,
) {
    val visibleKeys = if (showAll) preview.allKeys else preview.keys.ifEmpty { preview.allKeys }
    if (visibleKeys.isNotEmpty()) {
        DcCard(Modifier.fillMaxWidth()) {
            Column(verticalArrangement = Arrangement.spacedBy(DcSpacing.sm)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("状态调试器", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    if (preview.keys.isNotEmpty() && preview.allKeys.size > preview.keys.size) {
                        FilterChip(
                            selected = showAll,
                            onClick = onToggleScope,
                            label = { Text(if (showAll) "全部 (${preview.allKeys.size})" else "仅门控 (${preview.keys.size})") },
                            shape = DcShapes.pill,
                        )
                    }
                    TextButton(onClick = onReset, enabled = preview.overrides.isNotEmpty()) { Text("重置") }
                }

                visibleKeys.forEach { key ->
                    val model = preview.definition.states.getValue(key)
                    val value = preview.entries[key]?.value
                    Surface(
                        shape = MaterialTheme.shapes.medium,
                        color = MaterialTheme.colorScheme.surfaceContainerHighest,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                buildString {
                                    append(model.displayName ?: key)
                                    if (model.displayName != null) append(" ($key)")
                                    if (key in preview.overrides) append(" · 已覆写")
                                },
                                style = MaterialTheme.typography.labelLarge,
                            )
                            when (model.type) {
                                StateDefinitionType.BOOLEAN -> Switch(
                                    checked = (value as? StateValue.BooleanValue)?.value == true,
                                    onCheckedChange = { onChange(key, it.toString()) },
                                )
                                StateDefinitionType.ENUM -> FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    model.effectiveEnumValues(preview.definition.enums).forEach { (id, label) ->
                                        FilterChip(
                                            selected = value == StateValue.StringValue(id),
                                            onClick = { onChange(key, id) },
                                            label = { Text(label) },
                                            shape = DcShapes.pill,
                                        )
                                    }
                                }
                                else -> {
                                    var input by remember(key, value, key in preview.overrides) {
                                        mutableStateOf(value.asInputString())
                                    }
                                    val valid = preview.parseStateValue(key, input) != null
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        OutlinedTextField(
                                            value = input,
                                            onValueChange = { input = it },
                                            label = { Text(if (model.type == StateDefinitionType.BYTES) "HEX" else model.type.name) },
                                            modifier = Modifier.weight(1f),
                                            singleLine = true,
                                            isError = !valid,
                                        )
                                        TextButton(enabled = valid, onClick = { onChange(key, input) }) { Text("应用") }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    preview.panel?.let { panel ->
        DcCard(Modifier.fillMaxWidth()) {
            Column(verticalArrangement = Arrangement.spacedBy(DcSpacing.sm)) {
                Text("Melody 面板预览", style = MaterialTheme.typography.titleMedium)
                Text("ANC · " + panel.modes.joinToString(" / ").ifEmpty { "—" }, style = MaterialTheme.typography.bodySmall)
                panel.groups.forEach { group ->
                    Surface(
                        shape = MaterialTheme.shapes.medium,
                        color = MaterialTheme.colorScheme.surfaceContainerHighest,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(group.title, style = MaterialTheme.typography.titleSmall)
                            group.rows.forEach { row ->
                                Text(
                                    listOfNotNull(
                                        row.title,
                                        row.target?.let { "LINK → $it" } ?: row.kind,
                                        row.options.takeIf { it.isNotEmpty() }?.joinToString(" / "),
                                        if (!row.enabled) "禁用" else null,
                                    ).joinToString(" · "),
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SimulatorConsoleCard(
    simulator: SimulatorUiState,
    onSelectTarget: (Int) -> Unit,
    onNotificationHex: (String) -> Unit,
    onInject: () -> Unit,
) {
    DcCard(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(DcSpacing.sm)) {
            Text("虚拟设备控制台", style = MaterialTheme.typography.titleMedium)
            simulator.actionError?.let { error ->
                Surface(color = MaterialTheme.colorScheme.errorContainer, shape = MaterialTheme.shapes.medium) {
                    Text(
                        error,
                        Modifier.fillMaxWidth().padding(10.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                    )
                }
            }
            Text("注入通知 (Notify)", style = MaterialTheme.typography.titleSmall)
            if (simulator.notifyTargets.isEmpty()) {
                Text("此定义未声明 Notify 特征。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(DcSpacing.xs),
                ) {
                    simulator.notifyTargets.forEachIndexed { index, target ->
                        FilterChip(
                            selected = index == simulator.selectedTarget,
                            onClick = { onSelectTarget(index) },
                            label = { Text(target.characteristicUuid.toString().take(8)) },
                            shape = DcShapes.pill,
                        )
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(DcSpacing.sm)) {
                    OutlinedTextField(
                        value = simulator.notificationHex,
                        onValueChange = onNotificationHex,
                        modifier = Modifier.weight(1f),
                        label = { Text("通知 HEX") },
                        placeholder = { Text("4D") },
                        singleLine = true,
                        shape = MaterialTheme.shapes.large,
                    )
                    Button(onClick = onInject) { Text("注入") }
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Text("已记录写入 (${simulator.writes.size})", style = MaterialTheme.typography.titleSmall)
            if (simulator.writes.isEmpty()) {
                Text("暂无写入记录", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                simulator.writes.takeLast(20).forEach { write ->
                    Text(write, style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace)
                }
            }
            simulator.message?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary) }
        }
    }
}

@Composable
internal fun StudioCodeTab(
    state: StudioUiState,
    onEditorChange: (String) -> Unit,
    onValidate: () -> Unit,
    onFormat: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val clipboard = LocalClipboardManager.current
    val errors = state.errors + state.findings.filter { it.severity == ValidationSeverity.ERROR }
        .map { "错误 · ${it.path}: ${it.message}" }
    val warnings = state.findings.filter { it.severity == ValidationSeverity.WARNING }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(bottom = DcSpacing.xl),
        verticalArrangement = Arrangement.spacedBy(DcSpacing.sm),
    ) {
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(DcSpacing.xs),
        ) {
            FilledTonalButton(onClick = onValidate) {
                Icon(Icons.Rounded.CheckCircle, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("校验")
            }
            OutlinedButton(onClick = onFormat) {
                Icon(Icons.Rounded.AutoFixHigh, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("格式化")
            }
            OutlinedButton(onClick = { clipboard.setText(AnnotatedString(state.editor)) }) {
                Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("复制")
            }
            OutlinedButton(onClick = { clipboard.getText()?.text?.let(onEditorChange) }) {
                Icon(Icons.Rounded.ContentPaste, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("粘贴")
            }
        }

        if (errors.isNotEmpty()) {
            Surface(color = MaterialTheme.colorScheme.errorContainer, shape = MaterialTheme.shapes.large) {
                Column(Modifier.fillMaxWidth().padding(DcSpacing.md), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("校验错误 (${errors.size})", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onErrorContainer)
                    errors.forEach { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onErrorContainer) }
                }
            }
        }
        if (warnings.isNotEmpty()) {
            DcCard(Modifier.fillMaxWidth()) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("警告 (${warnings.size})", style = MaterialTheme.typography.titleSmall)
                    warnings.forEach { Text("警告 · ${it.path}: ${it.message}", style = MaterialTheme.typography.bodySmall) }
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
            minLines = 18,
            maxLines = 40,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun StudioDraftsSheet(
    drafts: List<DraftSummary>,
    onDismiss: () -> Unit,
    onSaveDraft: (String) -> Unit,
    onLoadDraft: (String) -> Unit,
    onDeleteDraft: (String) -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var draftName by rememberSaveable { mutableStateOf("") }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = DcSpacing.screenPadding)
                .padding(bottom = DcSpacing.xl),
            verticalArrangement = Arrangement.spacedBy(DcSpacing.sm),
        ) {
            Text("草稿箱", style = MaterialTheme.typography.titleMedium)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(DcSpacing.sm)) {
                OutlinedTextField(
                    value = draftName,
                    onValueChange = { draftName = it },
                    modifier = Modifier.weight(1f),
                    label = { Text("草稿名称") },
                    singleLine = true,
                    shape = MaterialTheme.shapes.large,
                )
                Button(
                    enabled = draftName.isNotBlank(),
                    onClick = {
                        onSaveDraft(draftName)
                        draftName = ""
                    },
                ) { Text("保存") }
            }

            if (drafts.isEmpty()) {
                Text("暂无草稿", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                drafts.forEach { draft ->
                    DcCard(Modifier.fillMaxWidth()) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(draft.name, fontWeight = FontWeight.Medium)
                                Text(
                                    listOfNotNull(draft.definitionId, draft.version).joinToString(" · ").ifBlank { "未校验" },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            TextButton(onClick = { onLoadDraft(draft.name); onDismiss() }) { Text("载入") }
                            IconButton(onClick = { onDeleteDraft(draft.name) }) {
                                Icon(Icons.Rounded.DeleteOutline, contentDescription = "删除草稿")
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun StudioTemplatesSheet(
    installedPackages: List<InstalledPackageSummary>,
    onDismiss: () -> Unit,
    onSelectTemplate: (String) -> Unit,
    onSelectInstalledPackage: (String) -> Unit,
    onImportJsonFile: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = DcSpacing.screenPadding)
                .padding(bottom = DcSpacing.xl),
            verticalArrangement = Arrangement.spacedBy(DcSpacing.sm),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("模板与导入", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                OutlinedButton(onClick = { onImportJsonFile(); onDismiss() }) {
                    Icon(Icons.Rounded.UploadFile, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("导入 .json")
                }
            }

            Text("内置快速模板", style = MaterialTheme.typography.titleSmall)
            StudioTemplates.all.forEach { template ->
                DcCard(
                    modifier = Modifier.fillMaxWidth(),
                    onClick = { onSelectTemplate(template.id); onDismiss() },
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(template.title, fontWeight = FontWeight.SemiBold)
                        Text(template.subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }

            if (installedPackages.isNotEmpty()) {
                DcDivider()
                Text("从本机已定义包克隆修改", style = MaterialTheme.typography.titleSmall)
                installedPackages.forEach { pkg ->
                    DcCard(
                        modifier = Modifier.fillMaxWidth(),
                        onClick = { onSelectInstalledPackage(pkg.definitionId); onDismiss() },
                    ) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(pkg.displayName, fontWeight = FontWeight.Medium)
                                Text(
                                    "${pkg.definitionId} · v${pkg.version}" + if (pkg.isBuiltIn) " (内置)" else "",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Text("载入", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }
            }
        }
    }
}

private fun StateValue?.asInputString(): String = when (this) {
    is StateValue.StringValue -> value
    is StateValue.IntValue -> value.toString()
    is StateValue.LongValue -> value.toString()
    is StateValue.FloatValue -> value.toString()
    is StateValue.DoubleValue -> value.toString()
    is StateValue.BytesValue -> value.joinToString(" ") { "%02X".format(it) }
    else -> ""
}
