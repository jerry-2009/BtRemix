package com.Fusion.Btremix.ui.studio

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.material.icons.rounded.ArrowForward
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.Fusion.Btremix.definition.json.JsonValue
import com.Fusion.Btremix.ui.components.DcCard
import com.Fusion.Btremix.ui.theme.DcShapes
import com.Fusion.Btremix.ui.theme.DcSpacing

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun StudioProtocolTab(
    root: JsonValue.Object,
    onPatch: ((JsonValue.Object) -> JsonValue.Object) -> Unit,
    onJumpToCode: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val transport = remember(root) { StudioDocumentPatcher.readTransport(root) }
    val messages = remember(root) { StudioDocumentPatcher.readMessages(root) }
    val transactions = remember(root) { StudioDocumentPatcher.readTransactions(root) }
    val enums = remember(root) { StudioDocumentPatcher.readEnums(root) }
    val advancedFeatures = remember(root) { StudioDocumentPatcher.hasAdvancedProtocolFeatures(root) }

    var editingMessage by remember { mutableStateOf<StudioDocumentPatcher.MessageDraft?>(null) }
    var isNewMessage by remember { mutableStateOf(false) }
    var editingTx by remember { mutableStateOf<StudioDocumentPatcher.TransactionDraft?>(null) }
    var isNewTx by remember { mutableStateOf(false) }
    var editingEnum by remember { mutableStateOf<StudioDocumentPatcher.EnumTableDraft?>(null) }
    var isNewEnum by remember { mutableStateOf(false) }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(bottom = DcSpacing.xl),
        verticalArrangement = Arrangement.spacedBy(DcSpacing.md),
    ) {
        if (advancedFeatures.isNotEmpty()) {
            Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = MaterialTheme.shapes.large) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = DcSpacing.md, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("包含高级协议配置", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSecondaryContainer)
                        Text(
                            "已无损保留：${advancedFeatures.joinToString(", ")}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                    }
                    TextButton(onClick = onJumpToCode) {
                        Icon(Icons.Rounded.Code, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("源码")
                    }
                }
            }
        }

        // Transport card
        DcCard(Modifier.fillMaxWidth()) {
            Column(verticalArrangement = Arrangement.spacedBy(DcSpacing.sm)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("传输通道 (Transport)", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                    Switch(
                        checked = transport.enabled,
                        onCheckedChange = { onPatch { StudioDocumentPatcher.patchTransport(it, transport.copy(enabled = !transport.enabled)) } },
                    )
                }

                if (transport.enabled) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("gatt", "rfcomm", "l2cap").forEach { kind ->
                            FilterChip(
                                selected = transport.type == kind,
                                onClick = { onPatch { StudioDocumentPatcher.patchTransport(it, transport.copy(type = kind)) } },
                                label = { Text(kind.uppercase()) },
                                shape = DcShapes.pill,
                            )
                        }
                    }

                    OutlinedTextField(
                        value = transport.service,
                        onValueChange = { v -> onPatch { StudioDocumentPatcher.patchTransport(it, transport.copy(service = v)) } },
                        label = { Text(if (transport.type == "rfcomm") "SPP Service UUID" else "Service UUID") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        shape = MaterialTheme.shapes.large,
                    )

                    when (transport.type) {
                        "gatt" -> {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Text("读写特征分离 (v6)", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                                Switch(
                                    checked = transport.splitCharacteristics,
                                    onCheckedChange = { split ->
                                        onPatch { StudioDocumentPatcher.patchTransport(it, transport.copy(splitCharacteristics = split)) }
                                    },
                                )
                            }
                            if (transport.splitCharacteristics) {
                                OutlinedTextField(
                                    value = transport.writeCharacteristic,
                                    onValueChange = { v -> onPatch { StudioDocumentPatcher.patchTransport(it, transport.copy(writeCharacteristic = v)) } },
                                    label = { Text("Write Characteristic UUID") },
                                    modifier = Modifier.fillMaxWidth(),
                                    singleLine = true,
                                    textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                    shape = MaterialTheme.shapes.large,
                                )
                                OutlinedTextField(
                                    value = transport.notifyCharacteristic,
                                    onValueChange = { v -> onPatch { StudioDocumentPatcher.patchTransport(it, transport.copy(notifyCharacteristic = v)) } },
                                    label = { Text("Notify Characteristic UUID") },
                                    modifier = Modifier.fillMaxWidth(),
                                    singleLine = true,
                                    textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                    shape = MaterialTheme.shapes.large,
                                )
                            } else {
                                OutlinedTextField(
                                    value = transport.characteristic,
                                    onValueChange = { v -> onPatch { StudioDocumentPatcher.patchTransport(it, transport.copy(characteristic = v)) } },
                                    label = { Text("Characteristic UUID") },
                                    modifier = Modifier.fillMaxWidth(),
                                    singleLine = true,
                                    textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                    shape = MaterialTheme.shapes.large,
                                )
                            }
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(DcSpacing.sm), verticalAlignment = Alignment.CenterVertically) {
                                FilterChip(
                                    selected = transport.withResponse,
                                    onClick = {
                                        onPatch { StudioDocumentPatcher.patchTransport(it, transport.copy(withResponse = !transport.withResponse)) }
                                    },
                                    label = { Text(if (transport.withResponse) "With Response" else "No Response") },
                                    shape = DcShapes.pill,
                                )
                                OutlinedTextField(
                                    value = transport.mtu?.toString() ?: "",
                                    onValueChange = { v ->
                                        val parsed = v.filter(Char::isDigit).toIntOrNull()
                                        onPatch { StudioDocumentPatcher.patchTransport(it, transport.copy(mtu = parsed)) }
                                    },
                                    label = { Text("MTU (可选, v6)") },
                                    modifier = Modifier.weight(1f),
                                    singleLine = true,
                                    shape = MaterialTheme.shapes.large,
                                )
                            }
                        }
                        "rfcomm" -> {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Text("要求设备已配对 (bonded)", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                                Switch(
                                    checked = transport.bonded,
                                    onCheckedChange = { b -> onPatch { StudioDocumentPatcher.patchTransport(it, transport.copy(bonded = b)) } },
                                )
                            }
                        }
                        "l2cap" -> {
                            OutlinedTextField(
                                value = transport.psm?.toString() ?: "",
                                onValueChange = { v ->
                                    val psm = v.filter(Char::isDigit).toIntOrNull()
                                    onPatch { StudioDocumentPatcher.patchTransport(it, transport.copy(psm = psm)) }
                                },
                                label = { Text("L2CAP PSM (1..65535)") },
                                modifier = Modifier.fillMaxWidth(),
                                singleLine = true,
                            )
                        }
                    }

                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(
                            selected = transport.endianness == "little",
                            onClick = { onPatch { StudioDocumentPatcher.patchTransport(it, transport.copy(endianness = "little")) } },
                            label = { Text("小端 Little Endian") },
                            shape = DcShapes.pill,
                        )
                        FilterChip(
                            selected = transport.endianness == "big",
                            onClick = { onPatch { StudioDocumentPatcher.patchTransport(it, transport.copy(endianness = "big")) } },
                            label = { Text("大端 Big Endian") },
                            shape = DcShapes.pill,
                        )
                        FilterChip(
                            selected = transport.includesSequence,
                            onClick = {
                                onPatch { StudioDocumentPatcher.patchTransport(it, transport.copy(includesSequence = !transport.includesSequence)) }
                            },
                            label = { Text("包头含 Sequence") },
                            shape = DcShapes.pill,
                        )
                    }
                }
            }
        }

        // Messages designer with visual byte layout strip
        DcCard(Modifier.fillMaxWidth()) {
            Column(verticalArrangement = Arrangement.spacedBy(DcSpacing.sm)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("消息结构体 (Messages · ${messages.size})", style = MaterialTheme.typography.titleMedium)
                        Text("定义指令与响应的二进制字段布局", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Button(onClick = {
                        isNewMessage = true
                        editingMessage = StudioDocumentPatcher.MessageDraft(name = "message_${messages.size + 1}")
                    }) {
                        Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("消息")
                    }
                }

                if (messages.isEmpty()) {
                    Text("暂无消息定义", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    messages.forEach { msg ->
                        DcCard(
                            modifier = Modifier.fillMaxWidth(),
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                        ) {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    Text(msg.name, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                                    IconButton(onClick = { isNewMessage = false; editingMessage = msg }, modifier = Modifier.size(32.dp)) {
                                        Icon(Icons.Rounded.Edit, contentDescription = "编辑消息", modifier = Modifier.size(18.dp))
                                    }
                                    IconButton(
                                        onClick = {
                                            onPatch { StudioDocumentPatcher.patchMessages(it, messages.filterNot { m -> m.name == msg.name }) }
                                        },
                                        modifier = Modifier.size(32.dp),
                                    ) {
                                        Icon(Icons.Rounded.DeleteOutline, contentDescription = "删除消息", modifier = Modifier.size(18.dp))
                                    }
                                }
                                if (msg.fields.isNotEmpty()) {
                                    ByteLayoutStrip(msg.fields)
                                } else {
                                    Text("空负载 (0 字节)", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }
            }
        }

        // Transactions flow cards
        DcCard(Modifier.fillMaxWidth()) {
            Column(verticalArrangement = Arrangement.spacedBy(DcSpacing.sm)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("指令事务 (Transactions · ${transactions.size})", style = MaterialTheme.typography.titleMedium)
                        Text("关联命令号与请求/响应消息", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Button(onClick = {
                        isNewTx = true
                        editingTx = StudioDocumentPatcher.TransactionDraft(
                            name = "tx_${transactions.size + 1}",
                            requestCommand = 16 + transactions.size,
                            requestMessage = messages.firstOrNull()?.name,
                            expectedCommand = 144 + transactions.size,
                            responseMessage = messages.firstOrNull()?.name,
                        )
                    }) {
                        Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("事务")
                    }
                }

                if (transactions.isEmpty()) {
                    Text("暂无事务定义", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    transactions.forEach { tx ->
                        DcCard(
                            modifier = Modifier.fillMaxWidth(),
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                        ) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(tx.name, fontWeight = FontWeight.SemiBold)
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Surface(shape = DcShapes.pill, color = MaterialTheme.colorScheme.primaryContainer) {
                                            Text(
                                                "0x%02X".format(tx.requestCommand) + (tx.requestMessage?.let { " · $it" } ?: ""),
                                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                                style = MaterialTheme.typography.labelSmall,
                                                fontFamily = FontFamily.Monospace,
                                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                            )
                                        }
                                        Icon(Icons.Rounded.ArrowForward, contentDescription = null, modifier = Modifier.size(14.dp))
                                        Surface(shape = DcShapes.pill, color = MaterialTheme.colorScheme.secondaryContainer) {
                                            Text(
                                                if (!tx.expectsResponse) {
                                                    "无需响应"
                                                } else {
                                                    (tx.expectedCommand?.let { "0x%02X".format(it) } ?: "*") +
                                                        (tx.responseMessage?.let { " · $it" } ?: "")
                                                },
                                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                                style = MaterialTheme.typography.labelSmall,
                                                fontFamily = FontFamily.Monospace,
                                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                            )
                                        }
                                    }
                                }
                                IconButton(onClick = { isNewTx = false; editingTx = tx }, modifier = Modifier.size(32.dp)) {
                                    Icon(Icons.Rounded.Edit, contentDescription = "编辑事务", modifier = Modifier.size(18.dp))
                                }
                                IconButton(
                                    onClick = {
                                        onPatch { StudioDocumentPatcher.patchTransactions(it, transactions.filterNot { item -> item.name == tx.name }) }
                                    },
                                    modifier = Modifier.size(32.dp),
                                ) {
                                    Icon(Icons.Rounded.DeleteOutline, contentDescription = "删除事务", modifier = Modifier.size(18.dp))
                                }
                            }
                        }
                    }
                }
            }
        }

        // Shared Enums (v6)
        DcCard(Modifier.fillMaxWidth()) {
            Column(verticalArrangement = Arrangement.spacedBy(DcSpacing.sm)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("共享枚举表 (Enums · v6)", style = MaterialTheme.typography.titleMedium)
                        Text("可供消息字段、状态、动作复用", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    OutlinedButton(onClick = {
                        isNewEnum = true
                        editingEnum = StudioDocumentPatcher.EnumTableDraft(
                            id = "enum_${enums.size + 1}",
                            entries = listOf(StudioDocumentPatcher.EnumEntryDraft("off", 0, "关闭")),
                        )
                    }) { Text("+ 枚举") }
                }
                enums.forEach { table ->
                    DcCard(Modifier.fillMaxWidth(), containerColor = MaterialTheme.colorScheme.surfaceContainerHighest) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(table.id, fontWeight = FontWeight.Medium)
                                Text(
                                    table.entries.joinToString(", ") { "${it.code}:${it.key}(${it.label})" },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            IconButton(onClick = { isNewEnum = false; editingEnum = table }, modifier = Modifier.size(32.dp)) {
                                Icon(Icons.Rounded.Edit, contentDescription = "编辑枚举", modifier = Modifier.size(18.dp))
                            }
                            IconButton(
                                onClick = {
                                    onPatch { StudioDocumentPatcher.patchEnums(it, enums.filterNot { item -> item.id == table.id }) }
                                },
                                modifier = Modifier.size(32.dp),
                            ) {
                                Icon(Icons.Rounded.DeleteOutline, contentDescription = "删除枚举", modifier = Modifier.size(18.dp))
                            }
                        }
                    }
                }
            }
        }
    }

    editingMessage?.let { initial ->
        MessageEditorSheet(
            initial = initial,
            isNew = isNewMessage,
            onDismiss = { editingMessage = null },
            onSave = { updated ->
                val next = if (isNewMessage) {
                    messages.filterNot { it.name == updated.name } + updated
                } else {
                    messages.map { if (it.name == initial.name) updated else it }
                }
                onPatch { StudioDocumentPatcher.patchMessages(it, next) }
                editingMessage = null
            },
        )
    }

    editingTx?.let { initial ->
        TransactionEditorSheet(
            initial = initial,
            isNew = isNewTx,
            messageNames = messages.map { it.name },
            onDismiss = { editingTx = null },
            onSave = { updated ->
                val next = if (isNewTx) {
                    transactions.filterNot { it.name == updated.name } + updated
                } else {
                    transactions.map { if (it.name == initial.name) updated else it }
                }
                onPatch { StudioDocumentPatcher.patchTransactions(it, next) }
                editingTx = null
            },
        )
    }

    editingEnum?.let { initial ->
        EnumTableEditorSheet(
            initial = initial,
            onDismiss = { editingEnum = null },
            onSave = { updated ->
                val next = if (isNewEnum) {
                    enums.filterNot { it.id == updated.id } + updated
                } else {
                    enums.map { if (it.id == initial.id) updated else it }
                }
                onPatch { StudioDocumentPatcher.patchEnums(it, next) }
                editingEnum = null
            },
        )
    }
}

@Composable
private fun ByteLayoutStrip(fields: List<StudioDocumentPatcher.FieldDraft>) {
    val spans = remember(fields) { StudioDocumentPatcher.estimateFieldByteSpans(fields) }
    val palette = listOf(
        MaterialTheme.colorScheme.primaryContainer to MaterialTheme.colorScheme.onPrimaryContainer,
        MaterialTheme.colorScheme.secondaryContainer to MaterialTheme.colorScheme.onSecondaryContainer,
        MaterialTheme.colorScheme.tertiaryContainer to MaterialTheme.colorScheme.onTertiaryContainer,
    )
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        spans.forEachIndexed { index, span ->
            val (bg, fg) = palette[index % palette.size]
            Box(
                modifier = Modifier
                    .weight(span.byteLength.toFloat().coerceAtLeast(1f))
                    .background(bg, MaterialTheme.shapes.small)
                    .padding(horizontal = 6.dp, vertical = 6.dp),
            ) {
                Column {
                    Text(
                        span.fieldName,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = fg,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        "[${span.startOffset}..${span.startOffset + span.byteLength - 1}] ${span.type}",
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        color = fg.copy(alpha = 0.8f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun MessageEditorSheet(
    initial: StudioDocumentPatcher.MessageDraft,
    isNew: Boolean,
    onDismiss: () -> Unit,
    onSave: (StudioDocumentPatcher.MessageDraft) -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var name by remember(initial) { mutableStateOf(initial.name) }
    var fields by remember(initial) { mutableStateOf(initial.fields) }
    var newFieldName by remember { mutableStateOf("") }
    var newFieldType by remember { mutableStateOf("uint8") }
    var newFieldLength by remember { mutableStateOf("") }

    val fieldTypes = listOf("uint8", "int8", "uint16", "int16", "uint32", "int32", "enum", "bytes", "string")

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = DcSpacing.screenPadding)
                .padding(bottom = DcSpacing.xl),
            verticalArrangement = Arrangement.spacedBy(DcSpacing.sm),
        ) {
            Text(if (isNew) "新建消息结构" else "编辑消息结构", style = MaterialTheme.typography.titleMedium)
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text("消息名称") },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
            )

            if (fields.isNotEmpty()) {
                ByteLayoutStrip(fields)
                fields.forEachIndexed { idx, field ->
                    Surface(
                        shape = MaterialTheme.shapes.medium,
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(Modifier.padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("${field.name} : ${field.type}", fontWeight = FontWeight.Medium)
                                field.length?.let { Text("length=$it", style = MaterialTheme.typography.labelSmall) }
                            }
                            IconButton(
                                onClick = { fields = fields.filterIndexed { i, _ -> i != idx } },
                                modifier = Modifier.size(28.dp),
                            ) {
                                Icon(Icons.Rounded.DeleteOutline, contentDescription = "移除字段", modifier = Modifier.size(16.dp))
                            }
                        }
                    }
                }
            }

            Text("添加字段", style = MaterialTheme.typography.titleSmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                fieldTypes.forEach { ft ->
                    FilterChip(
                        selected = newFieldType == ft,
                        onClick = { newFieldType = ft },
                        label = { Text(ft) },
                        shape = DcShapes.pill,
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(DcSpacing.sm), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = newFieldName,
                    onValueChange = { newFieldName = it },
                    label = { Text("字段名") },
                    modifier = Modifier.weight(1.4f),
                    singleLine = true,
                )
                if (newFieldType == "bytes" || newFieldType == "string") {
                    OutlinedTextField(
                        value = newFieldLength,
                        onValueChange = { newFieldLength = it.filter(Char::isDigit) },
                        label = { Text("长度") },
                        modifier = Modifier.weight(0.8f),
                        singleLine = true,
                    )
                }
                OutlinedButton(
                    enabled = newFieldName.isNotBlank(),
                    onClick = {
                        val extraEnums = if (newFieldType == "enum") mapOf(0 to "off", 1 to "on") else emptyMap()
                        fields = fields + StudioDocumentPatcher.FieldDraft(
                            name = newFieldName.trim(),
                            type = newFieldType,
                            length = newFieldLength.toIntOrNull(),
                            enumValues = extraEnums,
                        )
                        newFieldName = ""
                        newFieldLength = ""
                    },
                ) { Text("添加") }
            }

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(DcSpacing.sm)) {
                TextButton(onClick = onDismiss, modifier = Modifier.weight(1f)) { Text("取消") }
                Button(
                    enabled = name.isNotBlank(),
                    onClick = { onSave(initial.copy(name = name.trim(), fields = fields)) },
                    modifier = Modifier.weight(1f),
                ) { Text("保存") }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun TransactionEditorSheet(
    initial: StudioDocumentPatcher.TransactionDraft,
    isNew: Boolean,
    messageNames: List<String>,
    onDismiss: () -> Unit,
    onSave: (StudioDocumentPatcher.TransactionDraft) -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var name by remember(initial) { mutableStateOf(initial.name) }
    var reqCmd by remember(initial) { mutableStateOf("0x%02X".format(initial.requestCommand)) }
    var reqMsg by remember(initial) { mutableStateOf(initial.requestMessage) }
    var expectsResp by remember(initial) { mutableStateOf(initial.expectsResponse) }
    var respCmd by remember(initial) { mutableStateOf(initial.expectedCommand?.let { "0x%02X".format(it) } ?: "") }
    var respMsg by remember(initial) { mutableStateOf(initial.responseMessage) }
    var timeoutText by remember(initial) { mutableStateOf(initial.timeoutMs?.toString() ?: "1000") }
    var retriesText by remember(initial) { mutableStateOf(initial.retries.toString()) }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = DcSpacing.screenPadding)
                .padding(bottom = DcSpacing.xl),
            verticalArrangement = Arrangement.spacedBy(DcSpacing.sm),
        ) {
            Text(if (isNew) "新建事务" else "编辑事务", style = MaterialTheme.typography.titleMedium)
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text("事务名称 (如 mode.set)") },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
            )
            OutlinedTextField(
                value = reqCmd,
                onValueChange = { reqCmd = it },
                label = { Text("请求命令号 (支持 0x11 或 17)") },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
            )
            Text("请求消息 (Request Message)", style = MaterialTheme.typography.labelMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(
                    selected = reqMsg == null,
                    onClick = { reqMsg = null },
                    label = { Text("无") },
                    shape = DcShapes.pill,
                )
                messageNames.forEach { msg ->
                    FilterChip(
                        selected = reqMsg == msg,
                        onClick = { reqMsg = msg },
                        label = { Text(msg) },
                        shape = DcShapes.pill,
                    )
                }
            }

            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("等待设备响应 (expectsResponse)", Modifier.weight(1f))
                Switch(checked = expectsResp, onCheckedChange = { expectsResp = it })
            }

            if (expectsResp) {
                OutlinedTextField(
                    value = respCmd,
                    onValueChange = { respCmd = it },
                    label = { Text("期望响应命令号 (如 0x91)") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                )
                Text("响应消息 (Response Message)", style = MaterialTheme.typography.labelMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(
                        selected = respMsg == null,
                        onClick = { respMsg = null },
                        label = { Text("无") },
                        shape = DcShapes.pill,
                    )
                    messageNames.forEach { msg ->
                        FilterChip(
                            selected = respMsg == msg,
                            onClick = { respMsg = msg },
                            label = { Text(msg) },
                            shape = DcShapes.pill,
                        )
                    }
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(DcSpacing.sm)) {
                OutlinedTextField(
                    value = timeoutText,
                    onValueChange = { timeoutText = it.filter(Char::isDigit) },
                    label = { Text("超时 ms") },
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                )
                OutlinedTextField(
                    value = retriesText,
                    onValueChange = { retriesText = it.filter(Char::isDigit) },
                    label = { Text("重试次数") },
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                )
            }

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(DcSpacing.sm)) {
                TextButton(onClick = onDismiss, modifier = Modifier.weight(1f)) { Text("取消") }
                Button(
                    enabled = name.isNotBlank() && parseIntFlexible(reqCmd) != null,
                    onClick = {
                        onSave(
                            StudioDocumentPatcher.TransactionDraft(
                                name = name.trim(),
                                requestCommand = parseIntFlexible(reqCmd) ?: 0,
                                requestMessage = reqMsg,
                                expectedCommand = if (expectsResp) parseIntFlexible(respCmd) else null,
                                responseMessage = if (expectsResp) respMsg else null,
                                timeoutMs = timeoutText.toLongOrNull(),
                                retries = retriesText.toIntOrNull() ?: 0,
                                expectsResponse = expectsResp,
                            ),
                        )
                    },
                    modifier = Modifier.weight(1f),
                ) { Text("保存") }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EnumTableEditorSheet(
    initial: StudioDocumentPatcher.EnumTableDraft,
    onDismiss: () -> Unit,
    onSave: (StudioDocumentPatcher.EnumTableDraft) -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var id by remember(initial) { mutableStateOf(initial.id) }
    var entries by remember(initial) { mutableStateOf(initial.entries) }
    var newKey by remember { mutableStateOf("") }
    var newCode by remember { mutableStateOf("") }
    var newLabel by remember { mutableStateOf("") }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = DcSpacing.screenPadding)
                .padding(bottom = DcSpacing.xl),
            verticalArrangement = Arrangement.spacedBy(DcSpacing.sm),
        ) {
            Text("编辑共享枚举表", style = MaterialTheme.typography.titleMedium)
            OutlinedTextField(
                value = id,
                onValueChange = { id = it },
                label = { Text("枚举 ID") },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
            )
            entries.forEachIndexed { idx, entry ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("${entry.code} → ${entry.key} (${entry.label})", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                    IconButton(onClick = { entries = entries.filterIndexed { i, _ -> i != idx } }, modifier = Modifier.size(28.dp)) {
                        Icon(Icons.Rounded.DeleteOutline, contentDescription = "移除", modifier = Modifier.size(16.dp))
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(value = newCode, onValueChange = { newCode = it.filter(Char::isDigit) }, label = { Text("数值") }, modifier = Modifier.weight(0.7f), singleLine = true)
                OutlinedTextField(value = newKey, onValueChange = { newKey = it }, label = { Text("键") }, modifier = Modifier.weight(1f), singleLine = true)
                OutlinedTextField(value = newLabel, onValueChange = { newLabel = it }, label = { Text("显示") }, modifier = Modifier.weight(1f), singleLine = true)
                OutlinedButton(
                    enabled = newCode.toIntOrNull() != null && newKey.isNotBlank(),
                    onClick = {
                        entries = entries + StudioDocumentPatcher.EnumEntryDraft(
                            key = newKey.trim(),
                            code = newCode.toInt(),
                            label = newLabel.ifBlank { newKey }.trim(),
                        )
                        newCode = ""
                        newKey = ""
                        newLabel = ""
                    },
                ) { Text("+") }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(DcSpacing.sm)) {
                TextButton(onClick = onDismiss, modifier = Modifier.weight(1f)) { Text("取消") }
                Button(enabled = id.isNotBlank() && entries.isNotEmpty(), onClick = { onSave(StudioDocumentPatcher.EnumTableDraft(id.trim(), entries)) }, modifier = Modifier.weight(1f)) {
                    Text("保存")
                }
            }
        }
    }
}
