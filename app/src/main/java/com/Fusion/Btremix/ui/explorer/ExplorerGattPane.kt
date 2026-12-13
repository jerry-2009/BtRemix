package com.Fusion.Btremix.ui.explorer

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BookmarkAdd
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.NotificationsNone
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Send
import androidx.compose.material.icons.rounded.UnfoldLess
import androidx.compose.material.icons.rounded.UnfoldMore
import androidx.compose.material3.AlertDialog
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.Fusion.Btremix.core.bluetooth.api.BleCharacteristic
import com.Fusion.Btremix.core.bluetooth.api.BleCharacteristicProperty
import com.Fusion.Btremix.core.bluetooth.api.BleService
import com.Fusion.Btremix.ui.components.DcCard
import com.Fusion.Btremix.ui.components.DcDivider
import com.Fusion.Btremix.ui.theme.DcShapes
import com.Fusion.Btremix.ui.theme.DcSpacing
import com.Fusion.Btremix.ui.theme.statusColors
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID

@Composable
internal fun ExplorerGattPane(
    state: ExplorerUiState,
    onRead: (BleCharacteristic) -> Unit,
    onWrite: (BleCharacteristic, String, Boolean) -> Unit,
    onWriteBytes: (BleCharacteristic, ByteArray, Boolean, Int, Long) -> Unit,
    onToggleNotifications: (BleCharacteristic) -> Unit,
    onReadDescriptor: (BleCharacteristic, UUID) -> Unit,
    onReadAllReadable: () -> Unit,
    onSubscribeAllNotifiable: () -> Unit,
    onUnsubscribeAll: () -> Unit,
    onSavePreset: (String, String, Boolean) -> Unit,
    onDeletePreset: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val clipboard = LocalClipboardManager.current
    var gattQuery by rememberSaveable { mutableStateOf("") }
    var onlyActiveOrWritable by rememberSaveable { mutableStateOf(false) }
    var expandedServices by remember { mutableStateOf<Map<String, Boolean>>(emptyMap()) }
    var writeTarget by remember { mutableStateOf<BleCharacteristic?>(null) }

    val filteredServices = remember(state.services, gattQuery, onlyActiveOrWritable, state.notifying) {
        val needle = gattQuery.trim().lowercase()
        state.services.mapNotNull { service ->
            val serviceName = BleUuidCatalog.serviceName(service.uuid)?.lowercase().orEmpty()
            val serviceMatches = needle.isEmpty() ||
                service.uuid.toString().lowercase().contains(needle) ||
                BleUuidCatalog.shortUuid(service.uuid).lowercase().contains(needle) ||
                serviceName.contains(needle)
            val matchingChars = service.characteristics.filter { ch ->
                val chKey = "${ch.serviceUuid}/${ch.uuid}"
                val activeOk = !onlyActiveOrWritable ||
                    chKey in state.notifying ||
                    BleCharacteristicProperty.WRITE in ch.properties ||
                    BleCharacteristicProperty.WRITE_WITHOUT_RESPONSE in ch.properties
                val queryOk = serviceMatches ||
                    ch.uuid.toString().lowercase().contains(needle) ||
                    BleUuidCatalog.shortUuid(ch.uuid).lowercase().contains(needle) ||
                    (BleUuidCatalog.characteristicName(ch.uuid)?.lowercase()?.contains(needle) == true)
                activeOk && queryOk
            }
            if (matchingChars.isEmpty() && !(serviceMatches && !onlyActiveOrWritable && service.characteristics.isEmpty())) {
                null
            } else {
                service.copy(characteristics = matchingChars)
            }
        }
    }

    val allExpanded = filteredServices.isNotEmpty() && filteredServices.all { expandedServices[it.uuid.toString()] != false }

    Column(modifier = modifier.fillMaxWidth()) {
        OutlinedTextField(
            value = gattQuery,
            onValueChange = { gattQuery = it },
            modifier = Modifier.fillMaxWidth(),
            placeholder = { Text("搜索服务 / 特征 UUID 或名称") },
            leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
            trailingIcon = {
                if (gattQuery.isNotEmpty()) {
                    IconButton(onClick = { gattQuery = "" }) {
                        Icon(Icons.Rounded.Close, contentDescription = "清除")
                    }
                }
            },
            singleLine = true,
            shape = MaterialTheme.shapes.large,
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(vertical = DcSpacing.sm),
            horizontalArrangement = Arrangement.spacedBy(DcSpacing.sm),
        ) {
            FilterChip(
                selected = false,
                onClick = {
                    val target = !allExpanded
                    expandedServices = filteredServices.associate { it.uuid.toString() to target }
                },
                leadingIcon = {
                    Icon(
                        if (allExpanded) Icons.Rounded.UnfoldLess else Icons.Rounded.UnfoldMore,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                },
                label = { Text(if (allExpanded) "全部折叠" else "全部展开") },
                shape = DcShapes.pill,
            )
            FilterChip(
                selected = onlyActiveOrWritable,
                onClick = { onlyActiveOrWritable = !onlyActiveOrWritable },
                label = { Text("仅可写/已订阅") },
                shape = DcShapes.pill,
            )
            FilterChip(
                selected = false,
                enabled = !state.busy && state.services.isNotEmpty(),
                onClick = onReadAllReadable,
                label = { Text("读全部") },
                shape = DcShapes.pill,
            )
            FilterChip(
                selected = state.notifying.isNotEmpty(),
                enabled = state.services.isNotEmpty(),
                onClick = {
                    if (state.notifying.isEmpty()) onSubscribeAllNotifiable() else onUnsubscribeAll()
                },
                label = { Text(if (state.notifying.isEmpty()) "订阅全部" else "取消全部订阅 (${state.notifying.size})") },
                shape = DcShapes.pill,
            )
        }

        if (state.services.isEmpty()) {
            Box(Modifier.fillMaxWidth().padding(vertical = DcSpacing.xl), contentAlignment = Alignment.Center) {
                Text("正在发现 GATT 服务…", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else if (filteredServices.isEmpty()) {
            Box(Modifier.fillMaxWidth().padding(vertical = DcSpacing.xl), contentAlignment = Alignment.Center) {
                Text("没有匹配过滤条件的 GATT 特征", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(bottom = DcSpacing.lg),
                verticalArrangement = Arrangement.spacedBy(DcSpacing.sm),
            ) {
                items(filteredServices, key = { it.uuid.toString() }) { service ->
                    val expanded = expandedServices[service.uuid.toString()] != false
                    ServiceGroupCard(
                        service = service,
                        expanded = expanded,
                        onToggleExpand = {
                            val id = service.uuid.toString()
                            expandedServices = expandedServices + (id to !expanded)
                        },
                        onCopyUuid = { clipboard.setText(AnnotatedString(service.uuid.toString())) },
                        state = state,
                        onRead = onRead,
                        onOpenWrite = { writeTarget = it },
                        onToggleNotifications = onToggleNotifications,
                        onReadDescriptor = onReadDescriptor,
                        onCopyText = { clipboard.setText(AnnotatedString(it)) },
                    )
                }
            }
        }
    }

    writeTarget?.let { target ->
        WriteCharacteristicSheet(
            characteristic = target,
            busy = state.busy,
            history = state.writeHistory,
            presets = state.presets,
            onDismiss = { writeTarget = null },
            onSendBytes = { bytes, withResponse, repeatCount, intervalMs ->
                onWriteBytes(target, bytes, withResponse, repeatCount, intervalMs)
            },
            onSendHex = { hex, withResponse ->
                onWrite(target, hex, withResponse)
            },
            onSavePreset = onSavePreset,
            onDeletePreset = onDeletePreset,
        )
    }
}

@Composable
private fun ServiceGroupCard(
    service: BleService,
    expanded: Boolean,
    onToggleExpand: () -> Unit,
    onCopyUuid: () -> Unit,
    state: ExplorerUiState,
    onRead: (BleCharacteristic) -> Unit,
    onOpenWrite: (BleCharacteristic) -> Unit,
    onToggleNotifications: (BleCharacteristic) -> Unit,
    onReadDescriptor: (BleCharacteristic, UUID) -> Unit,
    onCopyText: (String) -> Unit,
) {
    val sigName = BleUuidCatalog.serviceName(service.uuid)
    val shortUuid = BleUuidCatalog.shortUuid(service.uuid)

    DcCard(modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(0.dp)) {
        Column(Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onToggleExpand)
                    .padding(horizontal = DcSpacing.md, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            sigName ?: "自定义服务",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Surface(
                            shape = DcShapes.pill,
                            color = MaterialTheme.colorScheme.secondaryContainer,
                        ) {
                            Text(
                                shortUuid,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                            )
                        }
                        if (!service.isPrimary) {
                            Text("次级", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    Text(
                        service.uuid.toString(),
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    "${service.characteristics.size}",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                IconButton(onClick = onCopyUuid, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Rounded.ContentCopy, contentDescription = "复制服务 UUID", modifier = Modifier.size(16.dp))
                }
                Icon(
                    if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            if (expanded) {
                service.characteristics.forEach { characteristic ->
                    DcDivider()
                    CharacteristicCardBody(
                        state = state,
                        characteristic = characteristic,
                        onRead = onRead,
                        onOpenWrite = onOpenWrite,
                        onToggleNotifications = onToggleNotifications,
                        onReadDescriptor = onReadDescriptor,
                        onCopyText = onCopyText,
                    )
                }
            }
        }
    }
}

@Composable
private fun CharacteristicCardBody(
    state: ExplorerUiState,
    characteristic: BleCharacteristic,
    onRead: (BleCharacteristic) -> Unit,
    onOpenWrite: (BleCharacteristic) -> Unit,
    onToggleNotifications: (BleCharacteristic) -> Unit,
    onReadDescriptor: (BleCharacteristic, UUID) -> Unit,
    onCopyText: (String) -> Unit,
) {
    val key = "${characteristic.serviceUuid}/${characteristic.uuid}"
    val props = characteristic.properties
    val isNotifying = key in state.notifying
    val valueState = state.valueStates[key]
    val valueBytes = valueState?.current ?: state.values[key]
    var format by rememberSaveable(key) { mutableStateOf(PayloadFormat.HEX) }
    var descriptorsExpanded by rememberSaveable(key) { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = DcSpacing.md, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    BleUuidCatalog.characteristicName(characteristic.uuid)
                        ?: "特征 ${BleUuidCatalog.shortUuid(characteristic.uuid)}",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                )
                Text(
                    characteristic.uuid.toString(),
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
                if (BleCharacteristicProperty.READ in props) {
                    IconButton(onClick = { onRead(characteristic) }, enabled = !state.busy, modifier = Modifier.size(36.dp)) {
                        Icon(Icons.Rounded.Download, contentDescription = "Read", modifier = Modifier.size(20.dp))
                    }
                }
                if (BleCharacteristicProperty.WRITE in props || BleCharacteristicProperty.WRITE_WITHOUT_RESPONSE in props) {
                    IconButton(onClick = { onOpenWrite(characteristic) }, modifier = Modifier.size(36.dp)) {
                        Icon(Icons.Rounded.Edit, contentDescription = "Write", modifier = Modifier.size(20.dp))
                    }
                }
                if (BleCharacteristicProperty.NOTIFY in props || BleCharacteristicProperty.INDICATE in props) {
                    IconButton(onClick = { onToggleNotifications(characteristic) }, modifier = Modifier.size(36.dp)) {
                        Icon(
                            if (isNotifying) Icons.Rounded.NotificationsActive else Icons.Rounded.NotificationsNone,
                            contentDescription = if (isNotifying) "Unsubscribe" else "Subscribe",
                            tint = if (isNotifying) MaterialTheme.statusColors.running else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }
        }

        // Property badges + Descriptor trigger
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            props.forEach { prop -> PropertyBadge(prop) }
            if (characteristic.descriptors.isNotEmpty()) {
                Surface(
                    onClick = { descriptorsExpanded = !descriptorsExpanded },
                    shape = DcShapes.pill,
                    color = MaterialTheme.colorScheme.surfaceContainerHighest,
                ) {
                    Text(
                        "Desc (${characteristic.descriptors.size})",
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        if (valueBytes != null) {
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surfaceContainerHighest,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        val meta = buildString {
                            append("${valueBytes.size}B")
                            valueState?.let {
                                append(" · ${it.updatedAt.atZone(ZoneId.systemDefault()).format(CHAR_TIME)}")
                                if (it.updateCount > 1) append(" · #${it.updateCount}")
                            }
                        }
                        Text(meta, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                            listOf(PayloadFormat.HEX, PayloadFormat.UTF8, PayloadFormat.UINT8, PayloadFormat.INT16_LE).forEach { candidate ->
                                val selected = format == candidate
                                Surface(
                                    onClick = { format = candidate },
                                    shape = DcShapes.pill,
                                    color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHigh,
                                ) {
                                    Text(
                                        candidate.label,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                            IconButton(onClick = { onCopyText(BlePayloadCodec.format(valueBytes, format)) }, modifier = Modifier.size(24.dp)) {
                                Icon(Icons.Rounded.ContentCopy, contentDescription = "复制数值", modifier = Modifier.size(14.dp))
                            }
                        }
                    }

                    BlePayloadCodec.smartSummary(characteristic.uuid, valueBytes)?.let { summary ->
                        Text(summary, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                    }

                    if (format == PayloadFormat.HEX && valueState?.previous != null) {
                        val diffSet = BlePayloadCodec.diffByteIndices(valueState.previous, valueBytes)
                        DiffHexText(bytes = valueBytes, diffIndices = diffSet)
                    } else {
                        Text(
                            BlePayloadCodec.format(valueBytes, format),
                            fontFamily = FontFamily.Monospace,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
        }

        if (descriptorsExpanded && characteristic.descriptors.isNotEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surfaceContainer, MaterialTheme.shapes.small)
                    .padding(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                characteristic.descriptors.forEach { desc ->
                    val descKey = "${characteristic.serviceUuid}/${characteristic.uuid}/${desc.uuid}"
                    val descBytes = state.descriptorValues[descKey]
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                BleUuidCatalog.descriptorName(desc.uuid) ?: BleUuidCatalog.shortUuid(desc.uuid),
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Medium,
                            )
                            Text(
                                descBytes?.let { "${it.toHex()} (${BlePayloadCodec.format(it, PayloadFormat.UTF8)})" } ?: desc.uuid.toString(),
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        TextButton(onClick = { onReadDescriptor(characteristic, desc.uuid) }, enabled = !state.busy) {
                            Text("读取")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PropertyBadge(property: BleCharacteristicProperty) {
    val (short, tint) = when (property) {
        BleCharacteristicProperty.READ -> "READ" to MaterialTheme.colorScheme.primary
        BleCharacteristicProperty.WRITE -> "WRITE" to MaterialTheme.colorScheme.tertiary
        BleCharacteristicProperty.WRITE_WITHOUT_RESPONSE -> "WNR" to MaterialTheme.colorScheme.secondary
        BleCharacteristicProperty.NOTIFY -> "NOTIFY" to MaterialTheme.statusColors.running
        BleCharacteristicProperty.INDICATE -> "IND" to MaterialTheme.statusColors.warning
        BleCharacteristicProperty.BROADCAST -> "BC" to MaterialTheme.colorScheme.onSurfaceVariant
        BleCharacteristicProperty.SIGNED_WRITE -> "SW" to MaterialTheme.colorScheme.onSurfaceVariant
    }
    Surface(shape = DcShapes.pill, color = tint.copy(alpha = 0.14f)) {
        Text(
            short,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
            style = MaterialTheme.typography.labelSmall,
            color = tint,
            fontWeight = FontWeight.Medium,
        )
    }
}

@Composable
internal fun DiffHexText(bytes: ByteArray, diffIndices: Set<Int>) {
    val highlightColor = MaterialTheme.colorScheme.primary
    val highlightBg = MaterialTheme.colorScheme.primaryContainer
    val annotated = remember(bytes, diffIndices, highlightColor, highlightBg) {
        buildAnnotatedString {
            bytes.forEachIndexed { index, byte ->
                if (index > 0) append(' ')
                val hex = "%02X".format(byte.toInt() and 0xff)
                if (index in diffIndices) {
                    withStyle(SpanStyle(color = highlightColor, background = highlightBg, fontWeight = FontWeight.Bold)) {
                        append(hex)
                    }
                } else {
                    append(hex)
                }
            }
        }
    }
    Text(
        text = annotated,
        fontFamily = FontFamily.Monospace,
        style = MaterialTheme.typography.bodySmall,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun WriteCharacteristicSheet(
    characteristic: BleCharacteristic,
    busy: Boolean,
    history: List<WriteHistoryEntry>,
    presets: List<WritePreset>,
    onDismiss: () -> Unit,
    onSendBytes: (ByteArray, Boolean, Int, Long) -> Unit,
    onSendHex: (String, Boolean) -> Unit,
    onSavePreset: (String, String, Boolean) -> Unit,
    onDeletePreset: (String) -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val supportsWrite = BleCharacteristicProperty.WRITE in characteristic.properties
    val supportsWnr = BleCharacteristicProperty.WRITE_WITHOUT_RESPONSE in characteristic.properties
    var withResponse by remember(characteristic) { mutableStateOf(supportsWrite) }
    var inputFormat by rememberSaveable(characteristic.uuid.toString()) { mutableStateOf(WriteInputFormat.HEX) }
    var inputText by rememberSaveable(characteristic.uuid.toString()) { mutableStateOf("") }
    var repeatEnabled by remember { mutableStateOf(false) }
    var repeatCountText by remember { mutableStateOf("3") }
    var intervalText by remember { mutableStateOf("200") }
    var showSavePresetDialog by remember { mutableStateOf(false) }

    val parsedResult = remember(inputText, inputFormat) {
        if (inputText.isBlank()) null else BlePayloadCodec.parseWriteInput(inputText, inputFormat)
    }
    val parsedBytes = parsedResult?.getOrNull()
    val parseError = parsedResult?.exceptionOrNull()?.message

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = DcSpacing.screenPadding)
                .padding(bottom = DcSpacing.xl),
            verticalArrangement = Arrangement.spacedBy(DcSpacing.sm),
        ) {
            Text(
                "写入特征 · ${BleUuidCatalog.labelWithShortUuid(characteristic.uuid)}",
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                characteristic.uuid.toString(),
                style = MaterialTheme.typography.labelSmall,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            if (supportsWrite && supportsWnr) {
                Row(horizontalArrangement = Arrangement.spacedBy(DcSpacing.sm)) {
                    FilterChip(
                        selected = withResponse,
                        onClick = { withResponse = true },
                        label = { Text("With Response") },
                        shape = DcShapes.pill,
                    )
                    FilterChip(
                        selected = !withResponse,
                        onClick = { withResponse = false },
                        label = { Text("Without Response") },
                        shape = DcShapes.pill,
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(DcSpacing.xs),
            ) {
                WriteInputFormat.entries.forEach { fmt ->
                    FilterChip(
                        selected = inputFormat == fmt,
                        onClick = { inputFormat = fmt },
                        label = { Text(fmt.label) },
                        shape = DcShapes.pill,
                    )
                }
            }

            OutlinedTextField(
                value = inputText,
                onValueChange = { inputText = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("数据 (${inputFormat.label})") },
                placeholder = { Text(inputFormat.placeholder) },
                isError = parseError != null,
                supportingText = {
                    when {
                        parseError != null -> Text(parseError, color = MaterialTheme.colorScheme.error)
                        parsedBytes != null -> Text("预览 (${parsedBytes.size}B): ${parsedBytes.toHex()}", fontFamily = FontFamily.Monospace)
                    }
                },
                shape = MaterialTheme.shapes.large,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(DcSpacing.sm),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FilterChip(
                    selected = repeatEnabled,
                    onClick = { repeatEnabled = !repeatEnabled },
                    leadingIcon = { Icon(Icons.Rounded.Replay, contentDescription = null, modifier = Modifier.size(16.dp)) },
                    label = { Text("循环发包") },
                    shape = DcShapes.pill,
                )
                if (repeatEnabled) {
                    OutlinedTextField(
                        value = repeatCountText,
                        onValueChange = { repeatCountText = it.filter(Char::isDigit) },
                        modifier = Modifier.weight(1f),
                        label = { Text("次数") },
                        singleLine = true,
                    )
                    OutlinedTextField(
                        value = intervalText,
                        onValueChange = { intervalText = it.filter(Char::isDigit) },
                        modifier = Modifier.weight(1f),
                        label = { Text("间隔 ms") },
                        singleLine = true,
                    )
                }
            }

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(DcSpacing.sm)) {
                OutlinedButton(
                    enabled = parsedBytes != null,
                    onClick = { showSavePresetDialog = true },
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Rounded.BookmarkAdd, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("存为预设")
                }
                Button(
                    enabled = !busy && parsedBytes != null,
                    onClick = {
                        val bytes = parsedBytes ?: return@Button
                        val repeat = if (repeatEnabled) repeatCountText.toIntOrNull()?.coerceIn(1, 50) ?: 1 else 1
                        val interval = intervalText.toLongOrNull()?.coerceIn(20L, 10_000L) ?: 200L
                        onSendBytes(bytes, withResponse, repeat, interval)
                    },
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Rounded.Send, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("发送")
                }
            }

            if (presets.isNotEmpty()) {
                DcDivider()
                Text("快捷预设 (${presets.size})", style = MaterialTheme.typography.titleSmall)
                presets.forEach { preset ->
                    Surface(
                        shape = MaterialTheme.shapes.medium,
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(
                                Modifier
                                    .weight(1f)
                                    .clickable {
                                        inputFormat = WriteInputFormat.HEX
                                        inputText = preset.hex
                                        withResponse = preset.withResponse
                                    },
                            ) {
                                Text(preset.name, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                                Text(preset.hex, style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace)
                            }
                            TextButton(enabled = !busy, onClick = { onSendHex(preset.hex, preset.withResponse) }) {
                                Text("发送")
                            }
                            IconButton(onClick = { onDeletePreset(preset.id) }, modifier = Modifier.size(32.dp)) {
                                Icon(Icons.Rounded.DeleteOutline, contentDescription = "删除预设", modifier = Modifier.size(18.dp))
                            }
                        }
                    }
                }
            }

            if (history.isNotEmpty()) {
                DcDivider()
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Icon(Icons.Rounded.History, contentDescription = null, modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text("最近发送记录", style = MaterialTheme.typography.titleSmall)
                }
                history.take(8).forEach { record ->
                    Surface(
                        shape = MaterialTheme.shapes.medium,
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(
                                Modifier
                                    .weight(1f)
                                    .clickable {
                                        inputFormat = WriteInputFormat.HEX
                                        inputText = record.payload.toHex()
                                        withResponse = record.withResponse
                                    },
                            ) {
                                Text(record.payload.toHex(), style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                                Text(
                                    "${BleUuidCatalog.shortUuid(record.characteristicUuid)} · ${if (record.withResponse) "WithResp" else "NoResp"}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            TextButton(enabled = !busy, onClick = { onSendBytes(record.payload, record.withResponse, 1, 200L) }) {
                                Text("重发")
                            }
                        }
                    }
                }
            }
        }
    }

    if (showSavePresetDialog) {
        var presetName by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showSavePresetDialog = false },
            title = { Text("保存指令预设") },
            text = {
                OutlinedTextField(
                    value = presetName,
                    onValueChange = { presetName = it },
                    label = { Text("预设名称") },
                    placeholder = { Text("例如：查询电量") },
                    singleLine = true,
                )
            },
            confirmButton = {
                Button(
                    enabled = presetName.isNotBlank() && parsedBytes != null,
                    onClick = {
                        parsedBytes?.let { bytes ->
                            onSavePreset(presetName, bytes.toHex(), withResponse)
                        }
                        showSavePresetDialog = false
                    },
                ) { Text("保存") }
            },
            dismissButton = {
                TextButton(onClick = { showSavePresetDialog = false }) { Text("取消") }
            },
        )
    }
}

private val CHAR_TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss.SSS")
