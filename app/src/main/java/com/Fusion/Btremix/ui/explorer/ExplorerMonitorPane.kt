package com.Fusion.Btremix.ui.explorer

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.Fusion.Btremix.core.logging.LogCategory
import com.Fusion.Btremix.core.logging.LogEntry
import com.Fusion.Btremix.definition.api.LoadedDeviceDefinition
import com.Fusion.Btremix.ui.components.DcDivider
import com.Fusion.Btremix.ui.components.DcStatusDot
import com.Fusion.Btremix.ui.theme.DcShapes
import com.Fusion.Btremix.ui.theme.DcSpacing
import com.Fusion.Btremix.ui.theme.statusColors
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Composable
internal fun ExplorerMonitorPane(
    definition: LoadedDeviceDefinition?,
    state: ExplorerUiState,
    onQuery: (String) -> Unit,
    onToggleDirection: (MonitorDirection) -> Unit,
    onTogglePaused: () -> Unit,
    onToggleDiff: () -> Unit,
    onClear: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val clipboard = LocalClipboardManager.current
    val debugger = remember(definition) { definition?.let(::ProtocolDebugger) }
    val filtered = remember(state.monitor, state.monitorQuery, state.monitorDirections) {
        state.monitor.filter { it.matches(state.monitorQuery, state.monitorDirections) }.asReversed()
    }
    var expandedKey by remember { mutableStateOf<Long?>(null) }

    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "抓包 (${filtered.size}/${state.monitor.size})",
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = onTogglePaused) {
                Icon(
                    if (state.monitorPaused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                    contentDescription = if (state.monitorPaused) "继续抓包" else "暂停抓包",
                    tint = if (state.monitorPaused) MaterialTheme.statusColors.warning else MaterialTheme.colorScheme.onSurface,
                )
            }
            TextButton(
                enabled = state.monitor.isNotEmpty(),
                onClick = { clipboard.setText(AnnotatedString(formatMonitorExport(state.monitor, debugger))) },
            ) { Text("导出复制") }
            TextButton(enabled = state.monitor.isNotEmpty(), onClick = onClear) { Text("清空") }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(bottom = DcSpacing.sm),
            horizontalArrangement = Arrangement.spacedBy(DcSpacing.xs),
        ) {
            MonitorDirection.entries.forEach { dir ->
                FilterChip(
                    selected = dir in state.monitorDirections,
                    onClick = { onToggleDirection(dir) },
                    label = { Text(dir.label()) },
                    shape = DcShapes.pill,
                )
            }
            FilterChip(
                selected = state.monitorShowDiff,
                onClick = onToggleDiff,
                label = { Text("Byte Diff") },
                shape = DcShapes.pill,
            )
        }

        OutlinedTextField(
            value = state.monitorQuery,
            onValueChange = onQuery,
            modifier = Modifier.fillMaxWidth(),
            placeholder = { Text("过滤方向、UUID 或 HEX") },
            leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
            trailingIcon = {
                if (state.monitorQuery.isNotEmpty()) {
                    IconButton(onClick = { onQuery("") }) {
                        Icon(Icons.Rounded.Close, contentDescription = "清除")
                    }
                }
            },
            singleLine = true,
            shape = MaterialTheme.shapes.large,
        )

        if (filtered.isEmpty()) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Text(
                    if (state.monitor.isEmpty()) "尚未捕获到 GATT 数据包" else "没有符合过滤条件的数据包",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f).fillMaxWidth().padding(top = DcSpacing.sm),
                contentPadding = PaddingValues(bottom = DcSpacing.lg),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                items(filtered, key = { "${it.seqId}:${it.timestamp}" }) { entry ->
                    val expanded = expandedKey == entry.seqId
                    MonitorPacketRow(
                        entry = entry,
                        debugger = debugger,
                        showDiff = state.monitorShowDiff,
                        expanded = expanded,
                        onToggleExpand = { expandedKey = if (expanded) null else entry.seqId },
                        onCopy = { clipboard.setText(AnnotatedString(entry.payload.toHex())) },
                    )
                    DcDivider()
                }
            }
        }
    }
}

@Composable
private fun MonitorPacketRow(
    entry: MonitorEntry,
    debugger: ProtocolDebugger?,
    showDiff: Boolean,
    expanded: Boolean,
    onToggleExpand: () -> Unit,
    onCopy: () -> Unit,
) {
    val isDiagnostic = entry.direction == MonitorDirection.DIAGNOSTIC
    val badgeColor = when (entry.direction) {
        MonitorDirection.READ -> MaterialTheme.colorScheme.primary
        MonitorDirection.WRITE -> MaterialTheme.colorScheme.tertiary
        MonitorDirection.NOTIFY -> MaterialTheme.statusColors.running
        MonitorDirection.DIAGNOSTIC -> MaterialTheme.colorScheme.error
    }
    val decode = remember(entry, debugger) {
        if (!isDiagnostic && debugger != null) debugger.decode(entry.payload) else null
    }
    val diffIndices = remember(entry, showDiff) {
        if (showDiff) BlePayloadCodec.diffByteIndices(entry.previousPayload, entry.payload) else emptySet()
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onToggleExpand)
            .padding(vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Surface(shape = DcShapes.pill, color = badgeColor.copy(alpha = 0.14f)) {
                Text(
                    entry.direction.label(),
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                    style = MaterialTheme.typography.labelSmall,
                    color = badgeColor,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            Text(
                entry.timestamp.atZone(ZoneId.systemDefault()).format(MONITOR_TIME),
                style = MaterialTheme.typography.labelSmall,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.weight(1f))
            if (!isDiagnostic) {
                Text(
                    BleUuidCatalog.labelWithShortUuid(entry.characteristicUuid),
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        if (diffIndices.isNotEmpty()) {
            DiffHexText(entry.payload, diffIndices)
        } else {
            Text(
                entry.payload.toHex().ifEmpty { "<empty>" },
                fontFamily = FontFamily.Monospace,
                style = MaterialTheme.typography.bodySmall,
            )
        }

        entry.detail?.let {
            Text(
                it,
                style = MaterialTheme.typography.labelSmall,
                color = if (isDiagnostic) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        if (decode != null) {
            if (decode.error != null) {
                Text("解码: ${decode.error}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
            } else {
                Text(
                    "cmd ${decode.commandLabel}${decode.sequence?.let { " · seq $it" } ?: ""} · ${decode.messageName}: " +
                        decode.fields.joinToString(", ") { "${it.name}=${it.value}" },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }

        if (expanded) {
            Surface(
                shape = MaterialTheme.shapes.small,
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text("长度 ${entry.payload.size} B · Seq #${entry.seqId}", style = MaterialTheme.typography.labelSmall)
                        IconButton(onClick = onCopy, modifier = Modifier.size(28.dp)) {
                            Icon(Icons.Rounded.ContentCopy, contentDescription = "复制 HEX", modifier = Modifier.size(16.dp))
                        }
                    }
                    if (!isDiagnostic) {
                        Text("UUID: ${entry.characteristicUuid}", style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace)
                    }
                    Text(
                        "UTF-8: ${BlePayloadCodec.format(entry.payload, PayloadFormat.UTF8)}",
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                    )
                    Text(
                        "UInt8: ${BlePayloadCodec.format(entry.payload, PayloadFormat.UINT8)}",
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                    )
                }
            }
        }
    }
}

@Composable
internal fun ExplorerLogsPane(
    logs: List<LogEntry>,
    onClear: () -> Unit,
    modifier: Modifier = Modifier,
    onOpenLogSettings: (() -> Unit)? = null,
) {
    val clipboard = LocalClipboardManager.current
    var categoryFilter by remember { mutableStateOf<LogCategory?>(null) }
    val visible = remember(logs, categoryFilter) {
        val filtered = if (categoryFilter == null) logs else logs.filter { it.category == categoryFilter }
        filtered.asReversed()
    }

    Column(modifier = modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("会话日志 (${visible.size})", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            if (onOpenLogSettings != null) {
                TextButton(onClick = onOpenLogSettings) { Text("日志设置") }
            }
            TextButton(
                enabled = logs.isNotEmpty(),
                onClick = {
                    clipboard.setText(
                        AnnotatedString(
                            logs.joinToString("\n") { entry ->
                                "${entry.timestamp} ${entry.category} ${entry.message}" +
                                    (entry.deviceId?.let { " device=$it" } ?: "") +
                                    (entry.uuid?.let { " uuid=$it" } ?: "") +
                                    (entry.data?.let { " data=${it.toHex()}" } ?: "")
                            },
                        ),
                    )
                },
            ) { Text("复制") }
            IconButton(onClick = onClear, enabled = logs.isNotEmpty()) {
                Icon(Icons.Rounded.DeleteSweep, contentDescription = "清空日志")
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(bottom = DcSpacing.sm),
            horizontalArrangement = Arrangement.spacedBy(DcSpacing.xs),
        ) {
            FilterChip(
                selected = categoryFilter == null,
                onClick = { categoryFilter = null },
                label = { Text("全部") },
                shape = DcShapes.pill,
            )
            LogCategory.entries.forEach { category ->
                FilterChip(
                    selected = categoryFilter == category,
                    onClick = { categoryFilter = if (categoryFilter == category) null else category },
                    label = { Text(category.name) },
                    shape = DcShapes.pill,
                )
            }
        }

        if (visible.isEmpty()) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Text("暂无日志记录", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(bottom = DcSpacing.lg),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                items(visible) { entry ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        DcStatusDot(
                            color = when (entry.category) {
                                LogCategory.ERROR -> MaterialTheme.colorScheme.error
                                LogCategory.NOTIFICATION -> MaterialTheme.statusColors.running
                                else -> MaterialTheme.colorScheme.primary
                            },
                            modifier = Modifier.padding(top = 5.dp),
                        )
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                "${entry.timestamp.atZone(ZoneId.systemDefault()).format(LOG_TIME)} · ${entry.category.name} · ${entry.message}",
                                style = MaterialTheme.typography.bodySmall,
                            )
                            entry.uuid?.let {
                                Text(it, style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            entry.data?.let {
                                Text(it.toHex(), style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.primary)
                            }
                        }
                    }
                    DcDivider()
                }
            }
        }
    }
}

private fun MonitorDirection.label(): String = when (this) {
    MonitorDirection.READ -> "READ"
    MonitorDirection.WRITE -> "WRITE"
    MonitorDirection.NOTIFY -> "NOTIFY"
    MonitorDirection.DIAGNOSTIC -> "DIAG"
}

private val MONITOR_TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss.SSS")
private val LOG_TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss")
