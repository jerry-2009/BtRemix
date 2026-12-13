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
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun StudioManifestTab(
    root: JsonValue.Object,
    onPatch: ((JsonValue.Object) -> JsonValue.Object) -> Unit,
    modifier: Modifier = Modifier,
) {
    val manifest = remember(root) { StudioDocumentPatcher.readManifest(root) }
    val matchers = remember(root) { StudioDocumentPatcher.readMatchers(root) }

    var editingMatcherIndex by remember { mutableStateOf<Int?>(null) } // -1 means new
    var capInput by remember { mutableStateOf("") }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(bottom = DcSpacing.xl),
        verticalArrangement = Arrangement.spacedBy(DcSpacing.md),
    ) {
        DcCard(Modifier.fillMaxWidth()) {
            Column(verticalArrangement = Arrangement.spacedBy(DcSpacing.sm)) {
                Text("设备包信息 (Manifest)", style = MaterialTheme.typography.titleMedium)

                OutlinedTextField(
                    value = manifest.displayName,
                    onValueChange = { v -> onPatch { StudioDocumentPatcher.patchManifest(it, manifest.copy(displayName = v)) } },
                    label = { Text("显示名称") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    shape = MaterialTheme.shapes.large,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(DcSpacing.sm)) {
                    OutlinedTextField(
                        value = manifest.id,
                        onValueChange = { v -> onPatch { StudioDocumentPatcher.patchManifest(it, manifest.copy(id = v)) } },
                        label = { Text("包 ID") },
                        placeholder = { Text("vendor.device") },
                        modifier = Modifier.weight(1.5f),
                        singleLine = true,
                        shape = MaterialTheme.shapes.large,
                    )
                    OutlinedTextField(
                        value = manifest.version,
                        onValueChange = { v -> onPatch { StudioDocumentPatcher.patchManifest(it, manifest.copy(version = v)) } },
                        label = { Text("版本") },
                        placeholder = { Text("1.0.0") },
                        modifier = Modifier.weight(1f),
                        singleLine = true,
                        shape = MaterialTheme.shapes.large,
                    )
                }

                Text("Schema 版本", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(2, 3, 4, 5, 6).forEach { ver ->
                        FilterChip(
                            selected = manifest.schemaVersion == ver,
                            onClick = { onPatch { StudioDocumentPatcher.patchManifest(it, manifest.copy(schemaVersion = ver)) } },
                            label = { Text("v$ver") },
                            shape = DcShapes.pill,
                        )
                    }
                    FilterChip(
                        selected = manifest.runtimeApi >= 2,
                        onClick = {
                            val nextApi = if (manifest.runtimeApi >= 2) 1 else 2
                            onPatch { StudioDocumentPatcher.patchManifest(it, manifest.copy(runtimeApi = nextApi)) }
                        },
                        label = { Text("Runtime API v${manifest.runtimeApi}") },
                        shape = DcShapes.pill,
                    )
                }

                Row(horizontalArrangement = Arrangement.spacedBy(DcSpacing.sm)) {
                    OutlinedTextField(
                        value = manifest.deviceType,
                        onValueChange = { v -> onPatch { StudioDocumentPatcher.patchManifest(it, manifest.copy(deviceType = v)) } },
                        label = { Text("设备类型 (可选)") },
                        placeholder = { Text("headset / watch / band") },
                        modifier = Modifier.weight(1f),
                        singleLine = true,
                        shape = MaterialTheme.shapes.large,
                    )
                    OutlinedTextField(
                        value = manifest.author,
                        onValueChange = { v -> onPatch { StudioDocumentPatcher.patchManifest(it, manifest.copy(author = v)) } },
                        label = { Text("作者 (可选)") },
                        modifier = Modifier.weight(1f),
                        singleLine = true,
                        shape = MaterialTheme.shapes.large,
                    )
                }

                OutlinedTextField(
                    value = manifest.description,
                    onValueChange = { v -> onPatch { StudioDocumentPatcher.patchManifest(it, manifest.copy(description = v)) } },
                    label = { Text("简介描述 (可选)") },
                    modifier = Modifier.fillMaxWidth(),
                    maxLines = 3,
                    shape = MaterialTheme.shapes.large,
                )

                Text("能力标签 (Capabilities)", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (manifest.capabilities.isNotEmpty()) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        manifest.capabilities.forEach { cap ->
                            InputChip(
                                selected = true,
                                onClick = {
                                    onPatch {
                                        StudioDocumentPatcher.patchManifest(
                                            it,
                                            manifest.copy(capabilities = manifest.capabilities - cap),
                                        )
                                    }
                                },
                                label = { Text(cap) },
                                trailingIcon = { Icon(Icons.Rounded.Close, contentDescription = "移除", modifier = Modifier.size(16.dp)) },
                                shape = DcShapes.pill,
                            )
                        }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(DcSpacing.sm)) {
                    OutlinedTextField(
                        value = capInput,
                        onValueChange = { capInput = it },
                        modifier = Modifier.weight(1f),
                        label = { Text("添加能力标签") },
                        placeholder = { Text("battery / noise-control") },
                        singleLine = true,
                        shape = MaterialTheme.shapes.large,
                    )
                    OutlinedButton(
                        enabled = capInput.isNotBlank(),
                        onClick = {
                            val tag = capInput.trim()
                            if (tag !in manifest.capabilities) {
                                onPatch {
                                    StudioDocumentPatcher.patchManifest(
                                        it,
                                        manifest.copy(capabilities = manifest.capabilities + tag),
                                    )
                                }
                            }
                            capInput = ""
                        },
                    ) { Text("添加") }
                }
            }
        }

        // Matchers builder
        DcCard(Modifier.fillMaxWidth()) {
            Column(verticalArrangement = Arrangement.spacedBy(DcSpacing.sm)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("设备匹配规则 (${matchers.size})", style = MaterialTheme.typography.titleMedium)
                        Text("决定扫描或连接时如何识别该设备", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Button(onClick = { editingMatcherIndex = -1 }) {
                        Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("规则")
                    }
                }

                if (matchers.isEmpty()) {
                    Text(
                        "至少需要一条匹配规则才能通过校验",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                } else {
                    matchers.forEachIndexed { index, matcher ->
                        DcCard(
                            modifier = Modifier.fillMaxWidth(),
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                        ) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text("${matcherTypeLabel(matcher.type)} · 优先级 ${matcher.priority}", fontWeight = FontWeight.Medium)
                                    Text(
                                        matcherSummary(matcher),
                                        style = MaterialTheme.typography.bodySmall,
                                        fontFamily = FontFamily.Monospace,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                IconButton(onClick = { editingMatcherIndex = index }) {
                                    Icon(Icons.Rounded.Edit, contentDescription = "编辑规则", modifier = Modifier.size(18.dp))
                                }
                                IconButton(onClick = {
                                    onPatch {
                                        StudioDocumentPatcher.patchMatchers(it, matchers.filterIndexed { i, _ -> i != index })
                                    }
                                }) {
                                    Icon(Icons.Rounded.DeleteOutline, contentDescription = "删除规则", modifier = Modifier.size(18.dp))
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    editingMatcherIndex?.let { idx ->
        val initial = if (idx in matchers.indices) matchers[idx] else StudioDocumentPatcher.MatcherDraft()
        MatcherEditorSheet(
            initial = initial,
            onDismiss = { editingMatcherIndex = null },
            onSave = { updated ->
                val nextList = if (idx in matchers.indices) {
                    matchers.toMutableList().apply { set(idx, updated) }
                } else {
                    matchers + updated
                }
                onPatch { StudioDocumentPatcher.patchMatchers(it, nextList) }
                editingMatcherIndex = null
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun MatcherEditorSheet(
    initial: StudioDocumentPatcher.MatcherDraft,
    onDismiss: () -> Unit,
    onSave: (StudioDocumentPatcher.MatcherDraft) -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var type by remember(initial) { mutableStateOf(initial.type) }
    var value by remember(initial) { mutableStateOf(initial.value) }
    var companyIdText by remember(initial) { mutableStateOf(if (initial.companyId > 0) "0x%04X".format(initial.companyId) else "") }
    var prefix by remember(initial) { mutableStateOf(initial.prefix) }
    var ouiText by remember(initial) { mutableStateOf(initial.values.joinToString(", ")) }
    var priorityText by remember(initial) { mutableStateOf(initial.priority.toString()) }

    val types = listOf("namePrefix", "nameExact", "nameRegex", "serviceUuid", "manufacturerData", "addressRegex", "macOui")

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = DcSpacing.screenPadding)
                .padding(bottom = DcSpacing.xl),
            verticalArrangement = Arrangement.spacedBy(DcSpacing.sm),
        ) {
            Text("编辑匹配规则", style = MaterialTheme.typography.titleMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                types.forEach { candidate ->
                    FilterChip(
                        selected = type == candidate,
                        onClick = {
                            type = candidate
                            priorityText = StudioDocumentPatcher.defaultMatcherPriority(candidate).toString()
                        },
                        label = { Text(matcherTypeLabel(candidate)) },
                        shape = DcShapes.pill,
                    )
                }
            }

            when (type) {
                "manufacturerData" -> {
                    OutlinedTextField(
                        value = companyIdText,
                        onValueChange = { companyIdText = it },
                        label = { Text("厂商 Company ID (如 0x004C 或 76)") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                    )
                    OutlinedTextField(
                        value = prefix,
                        onValueChange = { prefix = it },
                        label = { Text("数据前缀 HEX (可选，如 0102)") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                    )
                }
                "macOui" -> {
                    OutlinedTextField(
                        value = ouiText,
                        onValueChange = { ouiText = it },
                        label = { Text("MAC OUI 前缀 (逗号分隔，如 AABBCC)") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                    )
                }
                else -> {
                    OutlinedTextField(
                        value = value,
                        onValueChange = { value = it },
                        label = {
                            Text(
                                when (type) {
                                    "serviceUuid" -> "服务 UUID"
                                    "nameRegex", "addressRegex" -> "正则表达式"
                                    else -> "匹配值"
                                },
                            )
                        },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                    )
                }
            }

            OutlinedTextField(
                value = priorityText,
                onValueChange = { priorityText = it.filter(Char::isDigit) },
                label = { Text("优先级 (数值越大越优先)") },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
            )

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(DcSpacing.sm)) {
                TextButton(onClick = onDismiss, modifier = Modifier.weight(1f)) { Text("取消") }
                Button(
                    onClick = {
                        val cid = parseIntFlexible(companyIdText) ?: 0
                        val priority = priorityText.toIntOrNull() ?: StudioDocumentPatcher.defaultMatcherPriority(type)
                        val ouiList = ouiText.split(Regex("[,\\s]+")).map { it.trim() }.filter { it.isNotEmpty() }
                        onSave(
                            StudioDocumentPatcher.MatcherDraft(
                                type = type,
                                value = value.trim(),
                                companyId = cid,
                                prefix = prefix.trim(),
                                values = ouiList,
                                priority = priority,
                            ),
                        )
                    },
                    modifier = Modifier.weight(1f),
                ) { Text("保存") }
            }
        }
    }
}

private fun matcherTypeLabel(type: String): String = when (type) {
    "namePrefix" -> "名称前缀"
    "nameExact" -> "精确名称"
    "nameRegex" -> "名称正则"
    "serviceUuid" -> "服务 UUID"
    "manufacturerData" -> "厂商广播数据"
    "addressRegex" -> "MAC 正则"
    "macOui" -> "MAC OUI"
    else -> type
}

private fun matcherSummary(matcher: StudioDocumentPatcher.MatcherDraft): String = when (matcher.type) {
    "manufacturerData" -> "companyId=0x%04X prefix=%s".format(matcher.companyId, matcher.prefix.ifBlank { "*" })
    "macOui" -> matcher.values.joinToString(", ")
    else -> matcher.value
}

internal fun parseIntFlexible(raw: String): Int? {
    val t = raw.trim()
    if (t.isEmpty()) return null
    return if (t.startsWith("0x", ignoreCase = true)) t.substring(2).toIntOrNull(16) else t.toIntOrNull()
}
