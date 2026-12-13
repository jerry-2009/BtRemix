package com.Fusion.Btremix.ui.studio

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.Fusion.Btremix.definition.json.JsonValue
import com.Fusion.Btremix.ui.components.DcCard
import com.Fusion.Btremix.ui.theme.DcShapes
import com.Fusion.Btremix.ui.theme.DcSpacing
import com.Fusion.Btremix.ui.theme.statusColors

@Composable
internal fun StudioLogicTab(
    root: JsonValue.Object,
    onPatch: ((JsonValue.Object) -> JsonValue.Object) -> Unit,
    onJumpToCode: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val states = remember(root) { StudioDocumentPatcher.readStates(root) }
    val actions = remember(root) { StudioDocumentPatcher.readActions(root) }
    val transactions = remember(root) { StudioDocumentPatcher.readTransactions(root) }
    val messages = remember(root) { StudioDocumentPatcher.readMessages(root) }
    val transport = remember(root) { StudioDocumentPatcher.readTransport(root) }

    var editingState by remember { mutableStateOf<StudioDocumentPatcher.StateDraft?>(null) }
    var isNewState by remember { mutableStateOf(false) }
    var editingAction by remember { mutableStateOf<StudioDocumentPatcher.ActionDraft?>(null) }
    var isNewAction by remember { mutableStateOf(false) }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(bottom = DcSpacing.xl),
        verticalArrangement = Arrangement.spacedBy(DcSpacing.md),
    ) {
        // States section
        DcCard(Modifier.fillMaxWidth()) {
            Column(verticalArrangement = Arrangement.spacedBy(DcSpacing.sm)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("设备状态 (States · ${states.size})", style = MaterialTheme.typography.titleMedium)
                        Text("保存设备属性值，可绑定 GATT Notify 自动更新", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Button(onClick = {
                        isNewState = true
                        editingState = StudioDocumentPatcher.StateDraft(
                            key = "state_${states.size + 1}",
                            displayName = "新状态",
                            defaultText = "false",
                            notifyService = transport.service,
                            notifyCharacteristic = transport.notifyCharacteristic.ifBlank { transport.characteristic },
                        )
                    }) {
                        Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("状态")
                    }
                }

                if (states.isEmpty()) {
                    Text("暂无状态", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    states.forEach { st ->
                        DcCard(Modifier.fillMaxWidth(), containerColor = MaterialTheme.colorScheme.surfaceContainerHighest) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Text(st.displayName.ifBlank { st.key }, fontWeight = FontWeight.SemiBold)
                                        Surface(shape = DcShapes.pill, color = MaterialTheme.colorScheme.primaryContainer) {
                                            Text(
                                                st.type,
                                                Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                            )
                                        }
                                        if (st.notifyCharacteristic.isNotBlank()) {
                                            Icon(
                                                Icons.Rounded.NotificationsActive,
                                                contentDescription = "Notify",
                                                tint = MaterialTheme.statusColors.running,
                                                modifier = Modifier.size(16.dp),
                                            )
                                        }
                                    }
                                    Text(
                                        buildString {
                                            append("key=${st.key}")
                                            if (st.defaultText.isNotBlank()) append(" · 默认=${st.defaultText}${st.unit}")
                                            if (st.min != null || st.max != null) append(" · 范围 ${st.min ?: ""}..${st.max ?: ""}")
                                        },
                                        style = MaterialTheme.typography.labelSmall,
                                        fontFamily = FontFamily.Monospace,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                IconButton(onClick = { isNewState = false; editingState = st }, modifier = Modifier.size(32.dp)) {
                                    Icon(Icons.Rounded.Edit, contentDescription = "编辑状态", modifier = Modifier.size(18.dp))
                                }
                                IconButton(
                                    onClick = { onPatch { StudioDocumentPatcher.patchStates(it, states.filterNot { item -> item.key == st.key }) } },
                                    modifier = Modifier.size(32.dp),
                                ) {
                                    Icon(Icons.Rounded.DeleteOutline, contentDescription = "删除状态", modifier = Modifier.size(18.dp))
                                }
                            }
                        }
                    }
                }
            }
        }

        // Actions section
        DcCard(Modifier.fillMaxWidth()) {
            Column(verticalArrangement = Arrangement.spacedBy(DcSpacing.sm)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("设备动作 (Actions · ${actions.size})", style = MaterialTheme.typography.titleMedium)
                        Text("UI 控件触发的指令行为", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Button(onClick = {
                        isNewAction = true
                        editingAction = StudioDocumentPatcher.ActionDraft(
                            id = "action_${actions.size + 1}",
                            displayName = "新动作",
                            parameters = listOf(StudioDocumentPatcher.ActionParameterDraft("value", "boolean")),
                            resultState = states.firstOrNull()?.key,
                            transaction = transactions.firstOrNull()?.name,
                        )
                    }) {
                        Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("动作")
                    }
                }

                if (actions.isEmpty()) {
                    Text("暂无动作", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    actions.forEach { act ->
                        DcCard(Modifier.fillMaxWidth(), containerColor = MaterialTheme.colorScheme.surfaceContainerHighest) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Text(act.displayName.ifBlank { act.id }, fontWeight = FontWeight.SemiBold)
                                        if (act.isScript) {
                                            Surface(shape = DcShapes.pill, color = MaterialTheme.colorScheme.tertiaryContainer) {
                                                Text(
                                                    "Script (${act.scriptStepCount}步)",
                                                    Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onTertiaryContainer,
                                                )
                                            }
                                        }
                                    }
                                    Text(
                                        buildString {
                                            append("id=${act.id}")
                                            act.transaction?.let { append(" · tx=$it") }
                                            act.resultState?.let { append(" · state=$it") }
                                        },
                                        style = MaterialTheme.typography.labelSmall,
                                        fontFamily = FontFamily.Monospace,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                if (act.isScript) {
                                    IconButton(onClick = onJumpToCode, modifier = Modifier.size(32.dp)) {
                                        Icon(Icons.Rounded.Code, contentDescription = "源码查看脚本", modifier = Modifier.size(18.dp))
                                    }
                                } else {
                                    IconButton(onClick = { isNewAction = false; editingAction = act }, modifier = Modifier.size(32.dp)) {
                                        Icon(Icons.Rounded.Edit, contentDescription = "编辑动作", modifier = Modifier.size(18.dp))
                                    }
                                }
                                IconButton(
                                    onClick = { onPatch { StudioDocumentPatcher.patchActions(it, actions.filterNot { item -> item.id == act.id }) } },
                                    modifier = Modifier.size(32.dp),
                                ) {
                                    Icon(Icons.Rounded.DeleteOutline, contentDescription = "删除动作", modifier = Modifier.size(18.dp))
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    editingState?.let { initial ->
        StateEditorSheet(
            initial = initial,
            isNew = isNewState,
            onDismiss = { editingState = null },
            onSave = { updated ->
                val next = if (isNewState) {
                    states.filterNot { it.key == updated.key } + updated
                } else {
                    states.map { if (it.key == initial.key) updated else it }
                }
                onPatch { StudioDocumentPatcher.patchStates(it, next) }
                editingState = null
            },
        )
    }

    editingAction?.let { initial ->
        ActionEditorSheet(
            initial = initial,
            isNew = isNewAction,
            stateKeys = states.map { it.key },
            transactions = transactions,
            messages = messages,
            onDismiss = { editingAction = null },
            onSave = { updated ->
                val next = if (isNewAction) {
                    actions.filterNot { it.id == updated.id } + updated
                } else {
                    actions.map { if (it.id == initial.id) updated else it }
                }
                onPatch { StudioDocumentPatcher.patchActions(it, next) }
                editingAction = null
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun StateEditorSheet(
    initial: StudioDocumentPatcher.StateDraft,
    isNew: Boolean,
    onDismiss: () -> Unit,
    onSave: (StudioDocumentPatcher.StateDraft) -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var key by remember(initial) { mutableStateOf(initial.key) }
    var type by remember(initial) { mutableStateOf(initial.type) }
    var displayName by remember(initial) { mutableStateOf(initial.displayName) }
    var defaultText by remember(initial) { mutableStateOf(initial.defaultText) }
    var unit by remember(initial) { mutableStateOf(initial.unit) }
    var minText by remember(initial) { mutableStateOf(initial.min?.toString() ?: "") }
    var maxText by remember(initial) { mutableStateOf(initial.max?.toString() ?: "") }
    var stepText by remember(initial) { mutableStateOf(initial.step?.toString() ?: "") }
    var enumMap by remember(initial) { mutableStateOf(initial.enumValues) }
    var enumNewId by remember { mutableStateOf("") }
    var enumNewLabel by remember { mutableStateOf("") }

    var notifyService by remember(initial) { mutableStateOf(initial.notifyService) }
    var notifyChar by remember(initial) { mutableStateOf(initial.notifyCharacteristic) }
    var notifyPreset by remember(initial) { mutableStateOf(initial.notifyPreset) }
    var notifyOffsetText by remember(initial) { mutableStateOf(initial.notifyOffset.toString()) }

    val stateTypes = listOf("boolean", "integer", "number", "enum", "string", "bytes")

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = DcSpacing.screenPadding)
                .padding(bottom = DcSpacing.xl),
            verticalArrangement = Arrangement.spacedBy(DcSpacing.sm),
        ) {
            Text(if (isNew) "新建状态" else "编辑状态", style = MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(DcSpacing.sm)) {
                OutlinedTextField(value = key, onValueChange = { key = it }, label = { Text("状态键 Key") }, modifier = Modifier.weight(1f), singleLine = true)
                OutlinedTextField(value = displayName, onValueChange = { displayName = it }, label = { Text("显示名称") }, modifier = Modifier.weight(1f), singleLine = true)
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                stateTypes.forEach { t ->
                    FilterChip(selected = type == t, onClick = { type = t }, label = { Text(t) }, shape = DcShapes.pill)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(DcSpacing.sm)) {
                OutlinedTextField(value = defaultText, onValueChange = { defaultText = it }, label = { Text("默认值") }, modifier = Modifier.weight(1f), singleLine = true)
                OutlinedTextField(value = unit, onValueChange = { unit = it }, label = { Text("单位 (如 %)") }, modifier = Modifier.weight(1f), singleLine = true)
            }

            if (type == "integer" || type == "number") {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(value = minText, onValueChange = { minText = it }, label = { Text("最小值") }, modifier = Modifier.weight(1f), singleLine = true)
                    OutlinedTextField(value = maxText, onValueChange = { maxText = it }, label = { Text("最大值") }, modifier = Modifier.weight(1f), singleLine = true)
                    OutlinedTextField(value = stepText, onValueChange = { stepText = it }, label = { Text("步长") }, modifier = Modifier.weight(1f), singleLine = true)
                }
            }

            if (type == "enum") {
                Text("枚举选项", style = MaterialTheme.typography.titleSmall)
                enumMap.forEach { (id, label) ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("$id → $label", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                        IconButton(onClick = { enumMap = enumMap - id }, modifier = Modifier.size(28.dp)) {
                            Icon(Icons.Rounded.DeleteOutline, contentDescription = "移除枚举", modifier = Modifier.size(16.dp))
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(value = enumNewId, onValueChange = { enumNewId = it }, label = { Text("枚举值") }, modifier = Modifier.weight(1f), singleLine = true)
                    OutlinedTextField(value = enumNewLabel, onValueChange = { enumNewLabel = it }, label = { Text("中文标题") }, modifier = Modifier.weight(1f), singleLine = true)
                    OutlinedButton(
                        enabled = enumNewId.isNotBlank(),
                        onClick = {
                            enumMap = enumMap + (enumNewId.trim() to enumNewLabel.ifBlank { enumNewId }.trim())
                            enumNewId = ""
                            enumNewLabel = ""
                        },
                    ) { Text("+") }
                }
            }

            Text("Notify 自动更新绑定向导 (可选)", style = MaterialTheme.typography.titleSmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                StudioDocumentPatcher.NotifyDecodePreset.entries
                    .filter { it != StudioDocumentPatcher.NotifyDecodePreset.CUSTOM || initial.notifyDecodeCustomJson != null }
                    .forEach { preset ->
                        FilterChip(
                            selected = notifyPreset == preset,
                            onClick = { notifyPreset = preset },
                            label = { Text(preset.label) },
                            shape = DcShapes.pill,
                        )
                    }
            }

            if (notifyPreset != StudioDocumentPatcher.NotifyDecodePreset.NONE) {
                OutlinedTextField(
                    value = notifyService,
                    onValueChange = { notifyService = it },
                    label = { Text("Notify Service UUID") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                )
                OutlinedTextField(
                    value = notifyChar,
                    onValueChange = { notifyChar = it },
                    label = { Text("Notify Characteristic UUID") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                )
                if (notifyPreset in setOf(
                        StudioDocumentPatcher.NotifyDecodePreset.RAW_AT,
                        StudioDocumentPatcher.NotifyDecodePreset.UINT16_LE,
                        StudioDocumentPatcher.NotifyDecodePreset.UINT16_BE,
                    )
                ) {
                    OutlinedTextField(
                        value = notifyOffsetText,
                        onValueChange = { notifyOffsetText = it.filter(Char::isDigit) },
                        label = { Text("字节偏移量 (从 0 开始)") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                    )
                }
            }

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(DcSpacing.sm)) {
                TextButton(onClick = onDismiss, modifier = Modifier.weight(1f)) { Text("取消") }
                Button(
                    enabled = key.isNotBlank(),
                    onClick = {
                        onSave(
                            initial.copy(
                                key = key.trim(),
                                type = type,
                                displayName = displayName.trim(),
                                defaultText = defaultText,
                                unit = unit.trim(),
                                min = minText.toDoubleOrNull(),
                                max = maxText.toDoubleOrNull(),
                                step = stepText.toDoubleOrNull(),
                                enumValues = enumMap,
                                notifyService = notifyService.trim(),
                                notifyCharacteristic = notifyChar.trim(),
                                notifyPreset = notifyPreset,
                                notifyOffset = notifyOffsetText.toIntOrNull() ?: 0,
                            ),
                        )
                    },
                    modifier = Modifier.weight(1f),
                ) { Text("保存") }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun ActionEditorSheet(
    initial: StudioDocumentPatcher.ActionDraft,
    isNew: Boolean,
    stateKeys: List<String>,
    transactions: List<StudioDocumentPatcher.TransactionDraft>,
    messages: List<StudioDocumentPatcher.MessageDraft>,
    onDismiss: () -> Unit,
    onSave: (StudioDocumentPatcher.ActionDraft) -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var id by remember(initial) { mutableStateOf(initial.id) }
    var displayName by remember(initial) { mutableStateOf(initial.displayName) }
    var resultState by remember(initial) { mutableStateOf(initial.resultState) }
    var selectedTx by remember(initial) { mutableStateOf(initial.transaction) }
    var parameters by remember(initial) { mutableStateOf(initial.parameters) }
    var argBindings by remember(initial) { mutableStateOf(initial.argumentBindings) }

    var newParamName by remember { mutableStateOf("") }
    var newParamType by remember { mutableStateOf("boolean") }

    val txMsgFields = remember(selectedTx, transactions, messages) {
        val tx = transactions.firstOrNull { it.name == selectedTx }
        val msg = messages.firstOrNull { it.name == tx?.requestMessage }
        msg?.fields.orEmpty()
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = DcSpacing.screenPadding)
                .padding(bottom = DcSpacing.xl),
            verticalArrangement = Arrangement.spacedBy(DcSpacing.sm),
        ) {
            Text(if (isNew) "新建动作" else "编辑动作", style = MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(DcSpacing.sm)) {
                OutlinedTextField(value = id, onValueChange = { id = it }, label = { Text("动作 ID") }, modifier = Modifier.weight(1f), singleLine = true)
                OutlinedTextField(value = displayName, onValueChange = { displayName = it }, label = { Text("显示名称") }, modifier = Modifier.weight(1f), singleLine = true)
            }

            Text("关联事务 (Transaction)", style = MaterialTheme.typography.labelMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(selected = selectedTx == null, onClick = { selectedTx = null }, label = { Text("无") }, shape = DcShapes.pill)
                transactions.forEach { tx ->
                    FilterChip(selected = selectedTx == tx.name, onClick = { selectedTx = tx.name }, label = { Text(tx.name) }, shape = DcShapes.pill)
                }
            }

            Text("成功后更新状态 (resultState)", style = MaterialTheme.typography.labelMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(selected = resultState == null, onClick = { resultState = null }, label = { Text("无") }, shape = DcShapes.pill)
                stateKeys.forEach { st ->
                    FilterChip(selected = resultState == st, onClick = { resultState = st }, label = { Text(st) }, shape = DcShapes.pill)
                }
            }

            Text("动作参数 (Parameters)", style = MaterialTheme.typography.titleSmall)
            parameters.forEachIndexed { idx, p ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("${p.name} (${p.type})", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                    IconButton(onClick = { parameters = parameters.filterIndexed { i, _ -> i != idx } }, modifier = Modifier.size(28.dp)) {
                        Icon(Icons.Rounded.DeleteOutline, contentDescription = "移除参数", modifier = Modifier.size(16.dp))
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(value = newParamName, onValueChange = { newParamName = it }, label = { Text("参数名") }, modifier = Modifier.weight(1f), singleLine = true)
                FilterChip(
                    selected = true,
                    onClick = {
                        newParamType = when (newParamType) {
                            "boolean" -> "integer"
                            "integer" -> "enum"
                            "enum" -> "string"
                            else -> "boolean"
                        }
                    },
                    label = { Text(newParamType) },
                    shape = DcShapes.pill,
                )
                OutlinedButton(
                    enabled = newParamName.isNotBlank(),
                    onClick = {
                        parameters = parameters + StudioDocumentPatcher.ActionParameterDraft(newParamName.trim(), newParamType)
                        newParamName = ""
                    },
                ) { Text("+") }
            }

            if (txMsgFields.isNotEmpty() && parameters.isNotEmpty()) {
                Text("消息字段映射 (Arguments)", style = MaterialTheme.typography.titleSmall)
                txMsgFields.forEach { field ->
                    val bound = argBindings[field.name]
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("消息字段「${field.name}」◀──", style = MaterialTheme.typography.labelSmall)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            FilterChip(
                                selected = bound == null,
                                onClick = { argBindings = argBindings - field.name },
                                label = { Text("未绑定") },
                                shape = DcShapes.pill,
                            )
                            parameters.forEach { p ->
                                FilterChip(
                                    selected = bound == p.name,
                                    onClick = { argBindings = argBindings + (field.name to p.name) },
                                    label = { Text("arg.${p.name}") },
                                    shape = DcShapes.pill,
                                )
                            }
                        }
                    }
                }
            }

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(DcSpacing.sm)) {
                TextButton(onClick = onDismiss, modifier = Modifier.weight(1f)) { Text("取消") }
                Button(
                    enabled = id.isNotBlank(),
                    onClick = {
                        onSave(
                            initial.copy(
                                id = id.trim(),
                                displayName = displayName.trim(),
                                parameters = parameters,
                                resultState = resultState,
                                transaction = selectedTx,
                                argumentBindings = argBindings,
                            ),
                        )
                    },
                    modifier = Modifier.weight(1f),
                ) { Text("保存") }
            }
        }
    }
}
