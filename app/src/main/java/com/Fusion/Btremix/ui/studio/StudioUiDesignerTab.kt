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
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.LinearScale
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Segment
import androidx.compose.material.icons.rounded.SmartButton
import androidx.compose.material.icons.rounded.TextFields
import androidx.compose.material.icons.rounded.ToggleOn
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.ViewAgenda
import androidx.compose.material.icons.rounded.ViewColumn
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
import androidx.compose.material3.Switch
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.Fusion.Btremix.definition.api.UiNode
import com.Fusion.Btremix.definition.json.JsonValue
import com.Fusion.Btremix.ui.components.DcCard
import com.Fusion.Btremix.ui.theme.DcShapes
import com.Fusion.Btremix.ui.theme.DcSpacing

private data class NodeEditTarget(val path: List<Int>, val node: StudioDocumentPatcher.UiNodeDraft)

@Composable
internal fun StudioUiDesignerTab(
    root: JsonValue.Object,
    onPatch: ((JsonValue.Object) -> JsonValue.Object) -> Unit,
    modifier: Modifier = Modifier,
) {
    val uiTitle = remember(root) { StudioDocumentPatcher.readUiTitle(root) }
    val children = remember(root) { StudioDocumentPatcher.readUiChildren(root) }
    val states = remember(root) { StudioDocumentPatcher.readStates(root) }
    val actions = remember(root) { StudioDocumentPatcher.readActions(root) }

    var paletteParentPath by remember { mutableStateOf<List<Int>?>(null) } // emptyList() = root
    var editTarget by remember { mutableStateOf<NodeEditTarget?>(null) }

    fun updateTree(transform: (List<StudioDocumentPatcher.UiNodeDraft>) -> List<StudioDocumentPatcher.UiNodeDraft>) {
        onPatch { doc -> StudioDocumentPatcher.patchUiSchema(doc, uiTitle, transform(children)) }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(bottom = DcSpacing.xl),
        verticalArrangement = Arrangement.spacedBy(DcSpacing.md),
    ) {
        DcCard(Modifier.fillMaxWidth()) {
            Column(verticalArrangement = Arrangement.spacedBy(DcSpacing.sm)) {
                Text("页面画布设置", style = MaterialTheme.typography.titleMedium)
                OutlinedTextField(
                    value = uiTitle,
                    onValueChange = { nextTitle ->
                        onPatch { StudioDocumentPatcher.patchUiSchema(it, nextTitle, children) }
                    },
                    label = { Text("设备面板标题 (ui.title)") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    shape = MaterialTheme.shapes.large,
                )
            }
        }

        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("组件编排树 (${children.size})", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            Button(onClick = { paletteParentPath = emptyList() }) {
                Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text("添加组件")
            }
        }

        if (children.isEmpty()) {
            DcCard(Modifier.fillMaxWidth()) {
                Text(
                    "画布为空，点击右上角「添加组件」拖拽式拼装开关、滑块、进度条和分段选择器。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            children.forEachIndexed { index, node ->
                UiNodeCard(
                    node = node,
                    path = listOf(index),
                    siblingCount = children.size,
                    indexInParent = index,
                    onMove = { path, delta -> updateTree { moveNodeAtPath(it, path, delta) } },
                    onDuplicate = { path -> updateTree { duplicateNodeAtPath(it, path) } },
                    onDelete = { path -> updateTree { deleteNodeAtPath(it, path) } },
                    onEdit = { path, target -> editTarget = NodeEditTarget(path, target) },
                    onAddChild = { path -> paletteParentPath = path },
                )
            }
        }
    }

    paletteParentPath?.let { parentPath ->
        ComponentPaletteSheet(
            onDismiss = { paletteParentPath = null },
            onPickType = { type ->
                val created = defaultNodeForType(type, states, actions)
                updateTree { insertNodeAtParent(it, parentPath, created) }
                paletteParentPath = null
                val newPath = if (parentPath.isEmpty()) {
                    listOf(children.size)
                } else {
                    parentPath + nodeAtPath(children, parentPath)?.children.orEmpty().size
                }
                editTarget = NodeEditTarget(newPath, created)
            },
        )
    }

    editTarget?.let { target ->
        UiNodePropertySheet(
            initial = target.node,
            states = states,
            actions = actions,
            onDismiss = { editTarget = null },
            onSave = { updated ->
                updateTree { replaceNodeAtPath(it, target.path, updated) }
                editTarget = null
            },
        )
    }
}

@Composable
private fun UiNodeCard(
    node: StudioDocumentPatcher.UiNodeDraft,
    path: List<Int>,
    siblingCount: Int,
    indexInParent: Int,
    onMove: (List<Int>, Int) -> Unit,
    onDuplicate: (List<Int>) -> Unit,
    onDelete: (List<Int>) -> Unit,
    onEdit: (List<Int>, StudioDocumentPatcher.UiNodeDraft) -> Unit,
    onAddChild: (List<Int>) -> Unit,
) {
    val isContainer = node.type == "section" || node.type == "column"
    DcCard(
        modifier = Modifier.fillMaxWidth(),
        containerColor = if (path.size == 1) MaterialTheme.colorScheme.surfaceContainerHigh else MaterialTheme.colorScheme.surfaceContainerHighest,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Icon(nodeTypeIcon(node.type), contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(nodeTypeLabel(node.type), fontWeight = FontWeight.SemiBold)
                        if (node.visibleWhenJson != null || node.enabledWhenJson != null) {
                            Surface(shape = DcShapes.pill, color = MaterialTheme.colorScheme.tertiaryContainer) {
                                Text(
                                    "条件门控",
                                    Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onTertiaryContainer,
                                )
                            }
                        }
                    }
                    Text(
                        nodeSummary(node),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                IconButton(enabled = indexInParent > 0, onClick = { onMove(path, -1) }, modifier = Modifier.size(28.dp)) {
                    Icon(Icons.Rounded.ArrowUpward, contentDescription = "上移", modifier = Modifier.size(16.dp))
                }
                IconButton(enabled = indexInParent < siblingCount - 1, onClick = { onMove(path, 1) }, modifier = Modifier.size(28.dp)) {
                    Icon(Icons.Rounded.ArrowDownward, contentDescription = "下移", modifier = Modifier.size(16.dp))
                }
                IconButton(onClick = { onEdit(path, node) }, modifier = Modifier.size(28.dp)) {
                    Icon(Icons.Rounded.Edit, contentDescription = "属性", modifier = Modifier.size(16.dp))
                }
                IconButton(onClick = { onDuplicate(path) }, modifier = Modifier.size(28.dp)) {
                    Icon(Icons.Rounded.ContentCopy, contentDescription = "复制", modifier = Modifier.size(16.dp))
                }
                IconButton(onClick = { onDelete(path) }, modifier = Modifier.size(28.dp)) {
                    Icon(Icons.Rounded.DeleteOutline, contentDescription = "删除", modifier = Modifier.size(16.dp))
                }
            }

            if (isContainer) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(start = 12.dp, top = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    node.children.forEachIndexed { childIndex, child ->
                        UiNodeCard(
                            node = child,
                            path = path + childIndex,
                            siblingCount = node.children.size,
                            indexInParent = childIndex,
                            onMove = onMove,
                            onDuplicate = onDuplicate,
                            onDelete = onDelete,
                            onEdit = onEdit,
                            onAddChild = onAddChild,
                        )
                    }
                    OutlinedButton(
                        onClick = { onAddChild(path) },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("向此容器添加子组件")
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun ComponentPaletteSheet(
    onDismiss: () -> Unit,
    onPickType: (String) -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val groups = listOf(
        "容器布局" to listOf("section", "column"),
        "交互控制" to listOf("switch", "slider", "segmented", "button"),
        "状态展示" to listOf("progress", "value", "text", "link"),
    )

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = DcSpacing.screenPadding)
                .padding(bottom = DcSpacing.xl),
            verticalArrangement = Arrangement.spacedBy(DcSpacing.md),
        ) {
            Text("选择 UI 组件", style = MaterialTheme.typography.titleMedium)
            groups.forEach { (groupTitle, types) ->
                Text(groupTitle, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    types.forEach { type ->
                        Surface(
                            onClick = { onPickType(type) },
                            shape = MaterialTheme.shapes.medium,
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        ) {
                            Row(
                                Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Icon(nodeTypeIcon(type), contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                                Text(nodeTypeLabel(type), style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun UiNodePropertySheet(
    initial: StudioDocumentPatcher.UiNodeDraft,
    states: List<StudioDocumentPatcher.StateDraft>,
    actions: List<StudioDocumentPatcher.ActionDraft>,
    onDismiss: () -> Unit,
    onSave: (StudioDocumentPatcher.UiNodeDraft) -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var title by remember(initial) { mutableStateOf(initial.title.orEmpty()) }
    var label by remember(initial) { mutableStateOf(initial.label.orEmpty()) }
    var text by remember(initial) { mutableStateOf(initial.text.orEmpty()) }
    var selectedState by remember(initial) { mutableStateOf(initial.state) }
    var selectedAction by remember(initial) { mutableStateOf(initial.action) }
    var options by remember(initial) { mutableStateOf(initial.options) }
    var target by remember(initial) { mutableStateOf(initial.target ?: "device") }
    var subtitleState by remember(initial) { mutableStateOf(initial.subtitleState) }

    val parsedVisibleGate = remember(initial.visibleWhenJson) {
        StudioDocumentPatcher.parseSimpleEqualsGate(initial.visibleWhenJson)
    }
    var useSimpleVisibleGate by remember(initial) { mutableStateOf(parsedVisibleGate != null) }
    var gateStateKey by remember(initial) { mutableStateOf(parsedVisibleGate?.stateKey ?: states.firstOrNull()?.key.orEmpty()) }
    var gateValue by remember(initial) { mutableStateOf(parsedVisibleGate?.valueText ?: "true") }

    val preferredStates = remember(initial.type, states) {
        val preferredTypes = when (initial.type) {
            "switch" -> setOf("boolean")
            "slider", "progress" -> setOf("integer", "number")
            "segmented" -> setOf("enum")
            else -> emptySet()
        }
        if (preferredTypes.isEmpty()) states
        else states.sortedBy { if (it.type in preferredTypes) 0 else 1 }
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
            Text("配置 ${nodeTypeLabel(initial.type)}", style = MaterialTheme.typography.titleMedium)

            when (initial.type) {
                "section" -> {
                    OutlinedTextField(value = title, onValueChange = { title = it }, label = { Text("分组标题") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                }
                "button" -> {
                    OutlinedTextField(value = label, onValueChange = { label = it }, label = { Text("按钮文字") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                }
                "text" -> {
                    OutlinedTextField(value = text, onValueChange = { text = it }, label = { Text("静态文本 (或下方绑定状态)") }, modifier = Modifier.fillMaxWidth())
                }
                "link" -> {
                    OutlinedTextField(value = title, onValueChange = { title = it }, label = { Text("跳转标题") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                    Text("跳转目标 (Target)", style = MaterialTheme.typography.labelMedium)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        UiNode.Link.ALLOWED_TARGETS.forEach { t ->
                            FilterChip(selected = target == t, onClick = { target = t }, label = { Text(t) }, shape = DcShapes.pill)
                        }
                    }
                }
            }

            if (initial.type in setOf("value", "progress", "switch", "slider", "segmented", "text")) {
                Text("绑定状态 (State)", style = MaterialTheme.typography.labelMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (initial.type == "text") {
                        FilterChip(selected = selectedState == null, onClick = { selectedState = null }, label = { Text("无") }, shape = DcShapes.pill)
                    }
                    preferredStates.forEach { st ->
                        FilterChip(
                            selected = selectedState == st.key,
                            onClick = {
                                selectedState = st.key
                                if (initial.type == "segmented" && st.enumValues.isNotEmpty()) {
                                    options = st.enumValues.keys.toList()
                                }
                            },
                            label = { Text("${st.displayName.ifBlank { st.key }} (${st.type})") },
                            shape = DcShapes.pill,
                        )
                    }
                }
            }

            if (initial.type == "link") {
                Text("副标题状态 (可选)", style = MaterialTheme.typography.labelMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(selected = subtitleState == null, onClick = { subtitleState = null }, label = { Text("无") }, shape = DcShapes.pill)
                    states.forEach { st ->
                        FilterChip(selected = subtitleState == st.key, onClick = { subtitleState = st.key }, label = { Text(st.key) }, shape = DcShapes.pill)
                    }
                }
            }

            if (initial.type in setOf("switch", "slider", "segmented", "button")) {
                Text("触发动作 (Action)", style = MaterialTheme.typography.labelMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    actions.forEach { act ->
                        FilterChip(
                            selected = selectedAction == act.id,
                            onClick = { selectedAction = act.id },
                            label = { Text(act.displayName.ifBlank { act.id }) },
                            shape = DcShapes.pill,
                        )
                    }
                }
            }

            if (initial.type == "segmented") {
                val stateEnumKeys = states.firstOrNull { it.key == selectedState }?.enumValues?.keys?.toList().orEmpty()
                if (stateEnumKeys.isNotEmpty()) {
                    Text("包含选项", style = MaterialTheme.typography.labelMedium)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        stateEnumKeys.forEach { opt ->
                            FilterChip(
                                selected = opt in options,
                                onClick = {
                                    options = if (opt in options) options - opt else options + opt
                                },
                                label = { Text(opt) },
                                shape = DcShapes.pill,
                            )
                        }
                    }
                }
            }

            // Simple Gate Wizard
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("按状态条件显示 (visibleWhen)", Modifier.weight(1f))
                Switch(checked = useSimpleVisibleGate, onCheckedChange = { useSimpleVisibleGate = it })
            }
            if (useSimpleVisibleGate && states.isNotEmpty()) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    states.forEach { st ->
                        FilterChip(
                            selected = gateStateKey == st.key,
                            onClick = { gateStateKey = st.key },
                            label = { Text(st.key) },
                            shape = DcShapes.pill,
                        )
                    }
                }
                OutlinedTextField(
                    value = gateValue,
                    onValueChange = { gateValue = it },
                    label = { Text("当等于此值时显示 (如 true / off / 1)") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                )
            }

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(DcSpacing.sm)) {
                TextButton(onClick = onDismiss, modifier = Modifier.weight(1f)) { Text("取消") }
                Button(
                    onClick = {
                        val gateStateType = states.firstOrNull { it.key == gateStateKey }?.type
                        val nextVisible = when {
                            useSimpleVisibleGate && gateStateKey.isNotBlank() ->
                                StudioDocumentPatcher.buildEqualsGateJson(gateStateKey, gateValue, gateStateType)
                            !useSimpleVisibleGate && parsedVisibleGate == null -> initial.visibleWhenJson
                            else -> null
                        }
                        onSave(
                            initial.copy(
                                title = title.takeIf { it.isNotBlank() },
                                label = label.takeIf { it.isNotBlank() },
                                text = text.takeIf { it.isNotBlank() },
                                state = selectedState,
                                action = selectedAction,
                                options = options,
                                target = target,
                                subtitleState = subtitleState,
                                visibleWhenJson = nextVisible,
                            ),
                        )
                    },
                    modifier = Modifier.weight(1f),
                ) { Text("保存") }
            }
        }
    }
}

private fun defaultNodeForType(
    type: String,
    states: List<StudioDocumentPatcher.StateDraft>,
    actions: List<StudioDocumentPatcher.ActionDraft>,
): StudioDocumentPatcher.UiNodeDraft {
    val firstAction = actions.firstOrNull()?.id
    val boolState = states.firstOrNull { it.type == "boolean" }?.key ?: states.firstOrNull()?.key
    val numState = states.firstOrNull { it.type == "integer" || it.type == "number" }?.key ?: states.firstOrNull()?.key
    val enumState = states.firstOrNull { it.type == "enum" }
    return when (type) {
        "section" -> StudioDocumentPatcher.UiNodeDraft(type = "section", title = "新分组")
        "column" -> StudioDocumentPatcher.UiNodeDraft(type = "column")
        "switch" -> StudioDocumentPatcher.UiNodeDraft(type = "switch", state = boolState, action = firstAction)
        "slider" -> StudioDocumentPatcher.UiNodeDraft(type = "slider", state = numState, action = firstAction)
        "segmented" -> StudioDocumentPatcher.UiNodeDraft(
            type = "segmented",
            state = enumState?.key ?: states.firstOrNull()?.key,
            action = firstAction,
            options = enumState?.enumValues?.keys?.toList().orEmpty(),
        )
        "button" -> StudioDocumentPatcher.UiNodeDraft(type = "button", label = "执行操作", action = firstAction)
        "progress" -> StudioDocumentPatcher.UiNodeDraft(type = "progress", state = numState ?: states.firstOrNull()?.key)
        "value" -> StudioDocumentPatcher.UiNodeDraft(type = "value", state = states.firstOrNull()?.key)
        "link" -> StudioDocumentPatcher.UiNodeDraft(type = "link", title = "高级设置", target = "device")
        else -> StudioDocumentPatcher.UiNodeDraft(type = "text", text = "提示文本")
    }
}

private fun nodeTypeLabel(type: String): String = when (type) {
    "section" -> "Section 分组"
    "column" -> "Column 纵向列"
    "switch" -> "Switch 开关"
    "slider" -> "Slider 滑块"
    "segmented" -> "Segmented 分段"
    "button" -> "Button 按钮"
    "progress" -> "Progress 进度条"
    "value" -> "Value 状态值"
    "text" -> "Text 文本"
    "link" -> "Link 跳转行"
    else -> type
}

private fun nodeTypeIcon(type: String): ImageVector = when (type) {
    "section" -> Icons.Rounded.FolderOpen
    "column" -> Icons.Rounded.ViewColumn
    "switch" -> Icons.Rounded.ToggleOn
    "slider" -> Icons.Rounded.Tune
    "segmented" -> Icons.Rounded.Segment
    "button" -> Icons.Rounded.SmartButton
    "progress" -> Icons.Rounded.LinearScale
    "value" -> Icons.Rounded.ViewAgenda
    "link" -> Icons.Rounded.Link
    else -> Icons.Rounded.TextFields
}

private fun nodeSummary(node: StudioDocumentPatcher.UiNodeDraft): String = when (node.type) {
    "section" -> "标题: ${node.title.orEmpty()} (${node.children.size} 个子组件)"
    "column" -> "${node.children.size} 个子组件"
    "text" -> node.text ?: "state=${node.state.orEmpty()}"
    "value", "progress" -> "state=${node.state.orEmpty()}"
    "switch", "slider" -> "state=${node.state.orEmpty()} → action=${node.action.orEmpty()}"
    "segmented" -> "state=${node.state.orEmpty()} (${node.options.joinToString("/")})"
    "button" -> "${node.label.orEmpty()} → action=${node.action.orEmpty()}"
    "link" -> "${node.title.orEmpty()} → ${node.target.orEmpty()}"
    else -> node.type
}

// --- Tree immutable manipulation helpers ---

private fun nodeAtPath(list: List<StudioDocumentPatcher.UiNodeDraft>, path: List<Int>): StudioDocumentPatcher.UiNodeDraft? {
    var current = list
    var found: StudioDocumentPatcher.UiNodeDraft? = null
    path.forEach { idx ->
        val node = current.getOrNull(idx) ?: return null
        found = node
        current = node.children
    }
    return found
}

private fun insertNodeAtParent(
    list: List<StudioDocumentPatcher.UiNodeDraft>,
    parentPath: List<Int>,
    node: StudioDocumentPatcher.UiNodeDraft,
): List<StudioDocumentPatcher.UiNodeDraft> {
    if (parentPath.isEmpty()) return list + node
    val head = parentPath.first()
    val tail = parentPath.drop(1)
    return list.mapIndexed { idx, item ->
        if (idx == head) item.copy(children = insertNodeAtParent(item.children, tail, node)) else item
    }
}

private fun replaceNodeAtPath(
    list: List<StudioDocumentPatcher.UiNodeDraft>,
    path: List<Int>,
    replacement: StudioDocumentPatcher.UiNodeDraft,
): List<StudioDocumentPatcher.UiNodeDraft> {
    if (path.isEmpty()) return list
    val head = path.first()
    val tail = path.drop(1)
    return list.mapIndexed { idx, item ->
        if (idx != head) item
        else if (tail.isEmpty()) replacement
        else item.copy(children = replaceNodeAtPath(item.children, tail, replacement))
    }
}

private fun deleteNodeAtPath(
    list: List<StudioDocumentPatcher.UiNodeDraft>,
    path: List<Int>,
): List<StudioDocumentPatcher.UiNodeDraft> {
    if (path.isEmpty()) return list
    val head = path.first()
    val tail = path.drop(1)
    return if (tail.isEmpty()) {
        list.filterIndexed { idx, _ -> idx != head }
    } else {
        list.mapIndexed { idx, item ->
            if (idx == head) item.copy(children = deleteNodeAtPath(item.children, tail)) else item
        }
    }
}

private fun duplicateNodeAtPath(
    list: List<StudioDocumentPatcher.UiNodeDraft>,
    path: List<Int>,
): List<StudioDocumentPatcher.UiNodeDraft> {
    if (path.isEmpty()) return list
    val head = path.first()
    val tail = path.drop(1)
    return if (tail.isEmpty()) {
        buildList {
            list.forEachIndexed { idx, item ->
                add(item)
                if (idx == head) add(item)
            }
        }
    } else {
        list.mapIndexed { idx, item ->
            if (idx == head) item.copy(children = duplicateNodeAtPath(item.children, tail)) else item
        }
    }
}

private fun moveNodeAtPath(
    list: List<StudioDocumentPatcher.UiNodeDraft>,
    path: List<Int>,
    delta: Int,
): List<StudioDocumentPatcher.UiNodeDraft> {
    if (path.isEmpty()) return list
    val head = path.first()
    val tail = path.drop(1)
    if (tail.isEmpty()) {
        val target = head + delta
        if (head !in list.indices || target !in list.indices) return list
        val mutable = list.toMutableList()
        val item = mutable.removeAt(head)
        mutable.add(target, item)
        return mutable
    }
    return list.mapIndexed { idx, item ->
        if (idx == head) item.copy(children = moveNodeAtPath(item.children, tail, delta)) else item
    }
}
