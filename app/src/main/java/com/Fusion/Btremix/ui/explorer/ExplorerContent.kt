package com.Fusion.Btremix.ui.explorer

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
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
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.Fusion.Btremix.core.bluetooth.api.BleCharacteristic
import com.Fusion.Btremix.core.bluetooth.api.BleConnection
import com.Fusion.Btremix.core.bluetooth.api.BleConnectionPriority
import com.Fusion.Btremix.core.bluetooth.api.BleDevice
import com.Fusion.Btremix.core.bluetooth.api.BleScanResult
import com.Fusion.Btremix.core.bluetooth.api.ConnectionState
import com.Fusion.Btremix.core.classic.api.ClassicDevice
import com.Fusion.Btremix.device.runtime.DeviceAction
import com.Fusion.Btremix.ui.components.DcCard
import com.Fusion.Btremix.ui.components.DcStatusDot
import com.Fusion.Btremix.ui.renderer.DefinitionDevicePage
import com.Fusion.Btremix.ui.theme.DcShapes
import com.Fusion.Btremix.ui.theme.DcSpacing
import com.Fusion.Btremix.ui.theme.statusColors
import java.util.UUID

/**
 * Scan & paired device list with filtering, RSSI bars, sort lock, pinning, and expandable raw AD.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DeviceList(
    state: ExplorerUiState,
    onConnect: (BleDevice) -> Unit,
    modifier: Modifier = Modifier,
    onConnectRaw: (BleDevice) -> Unit = onConnect,
    onQueryChange: (String) -> Unit = {},
    onToggleHideUnnamed: () -> Unit = {},
    onMinRssiChange: (Int?) -> Unit = {},
    onToggleOnlyMatched: () -> Unit = {},
    onToggleSortLocked: () -> Unit = {},
    onSourceChange: (ExplorerScanSource) -> Unit = {},
    onTogglePin: (String) -> Unit = {},
    onConnectByMac: ((String) -> Unit)? = null,
) {
    val filter = state.filter
    val needle = filter.query.trim().lowercase()
    var showMacDialog by remember { mutableStateOf(false) }

    val filteredScan = remember(state.devices, state.matches, filter, needle) {
        state.devices.filter { result ->
            val match = state.matches[result.device.id]
            val nameOk = !filter.hideUnnamed || !result.device.name.isNullOrBlank()
            val rssiOk = filter.minRssi == null || result.rssi >= filter.minRssi
            val matchOk = !filter.onlyMatched || match != null
            val queryOk = needle.isEmpty() ||
                (result.device.name?.lowercase()?.contains(needle) == true) ||
                result.device.address.lowercase().contains(needle) ||
                (match?.displayName?.lowercase()?.contains(needle) == true) ||
                (match?.packageId?.lowercase()?.contains(needle) == true) ||
                (match?.definitionId?.lowercase()?.contains(needle) == true) ||
                result.serviceUuids.any { it.toString().lowercase().contains(needle) } ||
                result.manufacturerData.keys.any { "%04x".format(it).contains(needle) }
            nameOk && rssiOk && matchOk && queryOk
        }
    }

    val bondedSource = if (state.allBondedDevices.isNotEmpty()) state.allBondedDevices else state.classicDevices
    val filteredBonded = remember(bondedSource, state.matches, filter, needle) {
        bondedSource.filter { pair ->
            val match = state.matches[pair.address]
            val matchOk = !filter.onlyMatched || match != null
            val queryOk = needle.isEmpty() ||
                (pair.name?.lowercase()?.contains(needle) == true) ||
                pair.address.lowercase().contains(needle)
            matchOk && queryOk
        }
    }

    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(bottom = DcSpacing.sm),
            horizontalArrangement = Arrangement.spacedBy(DcSpacing.sm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ViewTab(
                label = "附近 BLE (${filteredScan.size})",
                selected = filter.source == ExplorerScanSource.BLE,
                modifier = Modifier.weight(1f),
                onSelect = { onSourceChange(ExplorerScanSource.BLE) },
            )
            ViewTab(
                label = "已配对 (${filteredBonded.size})",
                selected = filter.source == ExplorerScanSource.BONDED,
                modifier = Modifier.weight(1f),
                onSelect = { onSourceChange(ExplorerScanSource.BONDED) },
            )
            if (onConnectByMac != null) {
                OutlinedButton(onClick = { showMacDialog = true }) {
                    Text("MAC直连")
                }
            }
        }

        OutlinedTextField(
            value = filter.query,
            onValueChange = onQueryChange,
            modifier = Modifier.fillMaxWidth(),
            placeholder = { Text("搜索名称 / MAC / UUID / 厂商ID") },
            leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
            trailingIcon = {
                if (filter.query.isNotEmpty()) {
                    IconButton(onClick = { onQueryChange("") }) {
                        Icon(Icons.Rounded.Close, contentDescription = "清除")
                    }
                }
            },
            singleLine = true,
            shape = MaterialTheme.shapes.large,
        )

        FlowRow(
            modifier = Modifier.fillMaxWidth().padding(vertical = DcSpacing.xs),
            horizontalArrangement = Arrangement.spacedBy(DcSpacing.xs),
            verticalArrangement = Arrangement.spacedBy(0.dp),
        ) {
            FilterChip(
                selected = filter.hideUnnamed,
                onClick = onToggleHideUnnamed,
                label = { Text("隐藏无名") },
                shape = DcShapes.pill,
            )
            FilterChip(
                selected = filter.minRssi != null,
                onClick = {
                    val next = when (filter.minRssi) {
                        null -> -80
                        -80 -> -65
                        else -> null
                    }
                    onMinRssiChange(next)
                },
                label = { Text(filter.minRssi?.let { "RSSI ≥ $it" } ?: "信号不限") },
                shape = DcShapes.pill,
            )
            FilterChip(
                selected = filter.onlyMatched,
                onClick = onToggleOnlyMatched,
                label = { Text("仅已匹配") },
                shape = DcShapes.pill,
            )
            FilterChip(
                selected = filter.sortLocked,
                onClick = onToggleSortLocked,
                leadingIcon = { Icon(Icons.Rounded.PushPin, contentDescription = null, modifier = Modifier.size(16.dp)) },
                label = { Text(if (filter.sortLocked) "排序已锁" else "锁定排序") },
                shape = DcShapes.pill,
            )
        }

        // Single LazyColumn keeps scrolling smooth and guarantees one ScrollAction container.
        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(bottom = DcSpacing.lg),
            verticalArrangement = Arrangement.spacedBy(DcSpacing.sm),
        ) {
            if (filter.source == ExplorerScanSource.BLE) {
                item(key = "nearby-header") {
                    SectionHeader(
                        title = if (state.scanning) "附近 BLE 设备 · 扫描中" else "附近 BLE 设备",
                        count = filteredScan.size,
                    )
                }
                if (filteredScan.isEmpty()) {
                    item(key = "nearby-empty") {
                        Text(
                            if (state.devices.isEmpty()) "暂未发现设备，点击右上角「扫描」开始" else "没有符合过滤条件的设备",
                            Modifier.padding(vertical = 18.dp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                } else {
                    items(filteredScan, key = { "scan:${it.device.id}" }) { result ->
                        ScanResultRow(
                            result = result,
                            match = state.matches[result.device.id],
                            pinned = result.device.id in state.pinnedDeviceIds,
                            advCount = state.scanCounts[result.device.id] ?: 1,
                            onTogglePin = { onTogglePin(result.device.id) },
                            onConnect = { onConnect(result.device) },
                            onConnectRaw = { onConnectRaw(result.device) },
                        )
                    }
                }
            }

            if (filteredBonded.isNotEmpty()) {
                item(key = "classic-header") {
                    SectionHeader(title = "已配对蓝牙设备", count = filteredBonded.size)
                }
                items(filteredBonded, key = { "classic:${it.address}" }) { pair ->
                    PairedDeviceRow(pair, state.matches[pair.address], onConnect, onConnectRaw)
                }
            } else if (filter.source == ExplorerScanSource.BONDED) {
                item(key = "bonded-empty") {
                    Text(
                        "暂无已配对蓝牙设备",
                        Modifier.padding(vertical = 18.dp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }

    if (showMacDialog && onConnectByMac != null) {
        var macInput by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showMacDialog = false },
            title = { Text("按 MAC 地址直连 Raw GATT") },
            text = {
                OutlinedTextField(
                    value = macInput,
                    onValueChange = { macInput = it.uppercase() },
                    label = { Text("蓝牙 MAC 地址") },
                    placeholder = { Text("AA:BB:CC:DD:EE:FF") },
                    singleLine = true,
                )
            },
            confirmButton = {
                Button(
                    enabled = macInput.isNotBlank(),
                    onClick = {
                        showMacDialog = false
                        onConnectByMac(macInput)
                    },
                ) { Text("连接") }
            },
            dismissButton = {
                TextButton(onClick = { showMacDialog = false }) { Text("取消") }
            },
        )
    }
}

@Composable
private fun SectionHeader(title: String, count: Int) {
    Row(
        Modifier.fillMaxWidth().padding(top = DcSpacing.sm, bottom = DcSpacing.xs),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        Surface(shape = DcShapes.pill, color = MaterialTheme.colorScheme.secondaryContainer) {
            Text(
                "$count",
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 2.dp),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
            )
        }
    }
}

@Composable
private fun ScanResultRow(
    result: BleScanResult,
    match: DeviceDefinitionMatch?,
    pinned: Boolean,
    advCount: Int,
    onTogglePin: () -> Unit,
    onConnect: () -> Unit,
    onConnectRaw: () -> Unit,
) {
    val clipboard = LocalClipboardManager.current
    var adExpanded by rememberSaveable(result.device.id) { mutableStateOf(false) }

    DcCard(modifier = Modifier.fillMaxWidth(), onClick = onConnect) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                SignalStrengthBars(result.rssi)
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        result.device.name?.takeIf { it.isNotBlank() } ?: "未命名设备",
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        result.device.address,
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text("${result.rssi} dBm", style = MaterialTheme.typography.labelMedium)
                    if (advCount > 1) {
                        Text("×$advCount", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                IconButton(onClick = onTogglePin, modifier = Modifier.size(32.dp)) {
                    Icon(
                        if (pinned) Icons.Rounded.Star else Icons.Rounded.StarOutline,
                        contentDescription = if (pinned) "取消置顶" else "置顶设备",
                        tint = if (pinned) MaterialTheme.statusColors.warning else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                if (match != null) {
                    MatchBadge(match)
                } else {
                    Text("未匹配定义", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (result.isConnectable == false) {
                    Surface(shape = DcShapes.pill, color = MaterialTheme.colorScheme.surfaceContainerHighest) {
                        Text("不可连接", Modifier.padding(horizontal = 8.dp, vertical = 2.dp), style = MaterialTheme.typography.labelSmall)
                    }
                }
            }

            if (result.manufacturerData.isNotEmpty()) {
                Text(
                    "厂商数据: ${manufacturerHex(result.manufacturerData)}",
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (result.serviceUuids.isNotEmpty()) {
                Text(
                    "广播服务: ${result.serviceUuids.joinToString { BleUuidCatalog.labelWithShortUuid(it) }}",
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { adExpanded = !adExpanded }, contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp)) {
                    Icon(
                        if (adExpanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(2.dp))
                    Text("广播详情", style = MaterialTheme.typography.labelMedium)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (match != null) {
                        OutlinedButton(
                            onClick = onConnectRaw,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        ) { Text("Raw GATT", style = MaterialTheme.typography.labelMedium) }
                    }
                    Button(
                        onClick = onConnect,
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 4.dp),
                    ) { Text("连接", style = MaterialTheme.typography.labelMedium) }
                }
            }

            if (adExpanded) {
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.surfaceContainerHighest,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        result.txPowerLevel?.let {
                            Text("TX Power: $it dBm", style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace)
                        }
                        if (result.serviceData.isNotEmpty()) {
                            result.serviceData.forEach { (uuid, data) ->
                                Text(
                                    "Service Data (${BleUuidCatalog.shortUuid(uuid)}): ${data.toHex()}",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontFamily = FontFamily.Monospace,
                                )
                            }
                        }
                        if (result.serviceUuids.isNotEmpty()) {
                            result.serviceUuids.forEach { uuid ->
                                Text(
                                    "UUID: $uuid",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontFamily = FontFamily.Monospace,
                                )
                            }
                        }
                        result.rawBytes?.let { raw ->
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    "Raw AD (${raw.size}B): ${raw.toHex()}",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontFamily = FontFamily.Monospace,
                                    modifier = Modifier.weight(1f),
                                )
                                IconButton(
                                    onClick = { clipboard.setText(AnnotatedString(raw.toHex())) },
                                    modifier = Modifier.size(26.dp),
                                ) {
                                    Icon(Icons.Rounded.ContentCopy, contentDescription = "复制 Raw AD", modifier = Modifier.size(14.dp))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SignalStrengthBars(rssi: Int) {
    val activeBars = when {
        rssi >= -60 -> 4
        rssi >= -72 -> 3
        rssi >= -85 -> 2
        else -> 1
    }
    val activeColor = when {
        rssi >= -68 -> MaterialTheme.statusColors.running
        rssi >= -82 -> MaterialTheme.statusColors.warning
        else -> MaterialTheme.colorScheme.error
    }
    val inactiveColor = MaterialTheme.colorScheme.outlineVariant
    Row(
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.Bottom,
        modifier = Modifier.height(18.dp),
    ) {
        listOf(5.dp, 9.dp, 13.dp, 17.dp).forEachIndexed { index, barHeight ->
            Box(
                Modifier
                    .width(3.dp)
                    .height(barHeight)
                    .background(
                        color = if (index < activeBars) activeColor else inactiveColor,
                        shape = DcShapes.pill,
                    ),
            )
        }
    }
}

@Composable
private fun PairedDeviceRow(
    pair: ClassicDevice,
    match: DeviceDefinitionMatch?,
    onConnect: (BleDevice) -> Unit,
    onConnectRaw: (BleDevice) -> Unit,
) {
    val device = BleDevice(id = pair.address, name = pair.name, address = pair.address)
    DcCard(modifier = Modifier.fillMaxWidth(), onClick = { onConnect(device) }) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(pair.name ?: "已配对设备", fontWeight = FontWeight.Medium)
                    Text(pair.address, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                }
                OutlinedButton(
                    onClick = { onConnectRaw(device) },
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                ) { Text("Raw GATT", style = MaterialTheme.typography.labelMedium) }
            }
            if (match != null) {
                MatchBadge(match)
            } else {
                Text(
                    "已配对 · 无 SPP 定义（可尝试 Raw GATT 连接）",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun MatchBadge(match: DeviceDefinitionMatch) {
    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer,
        shape = DcShapes.pill,
        modifier = Modifier.padding(top = 2.dp),
    ) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
            Text(
                "已匹配 ${match.displayName} v${match.version}" +
                    when (match.matchedBy) {
                        DeviceDefinitionMatch.MATCH_GATT -> " · GATT"
                        DeviceDefinitionMatch.MATCH_CLASSIC -> " · SPP"
                        else -> ""
                    },
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
            )
            Text(
                "${match.definitionId} · 优先级 ${match.priority} · ${match.rule}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
            )
        }
    }
}

/**
 * Connected device workbench: Link bar (MTU/RSSI/Priority/Skeleton), full-height 4-tab layout
 * (GATT, Monitor, Device Panel, Logs) with Monitor & Logs available even for unmatched devices.
 */
@Composable
fun ConnectionDetails(
    state: ExplorerUiState,
    onRead: (BleCharacteristic) -> Unit,
    onWrite: (BleCharacteristic, String, Boolean) -> Unit,
    onToggleNotifications: (BleCharacteristic) -> Unit,
    onAction: (DeviceAction) -> Unit,
    onSelectView: (ExplorerView) -> Unit,
    onClearActionError: () -> Unit,
    onMonitorQuery: (String) -> Unit = {},
    onClearMonitor: () -> Unit = {},
    onWriteBytes: (BleCharacteristic, ByteArray, Boolean, Int, Long) -> Unit = { c, b, wr, _, _ ->
        onWrite(c, b.toHex(), wr)
    },
    onReadDescriptor: (BleCharacteristic, UUID) -> Unit = { _, _ -> },
    onReadAllReadable: () -> Unit = {},
    onSubscribeAllNotifiable: () -> Unit = {},
    onUnsubscribeAll: () -> Unit = {},
    onRequestMtu: (Int) -> Unit = {},
    onRefreshRssi: () -> Unit = {},
    onSetPriority: (BleConnectionPriority) -> Unit = {},
    onToggleMonitorDirection: (MonitorDirection) -> Unit = {},
    onToggleMonitorPaused: () -> Unit = {},
    onToggleMonitorDiff: () -> Unit = {},
    onSavePreset: (String, String, Boolean) -> Unit = { _, _, _ -> },
    onDeletePreset: (String) -> Unit = {},
    onClearLogs: () -> Unit = {},
    onOpenLogSettings: (() -> Unit)? = null,
    onGenerateToStudio: (() -> Unit)? = null,
    onClearStatusMessage: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val device = state.connectedDevice ?: return
    val definition = state.connectedDefinition
    var showMtuDialog by remember { mutableStateOf(false) }

    Column(modifier = modifier.fillMaxWidth()) {
        // Link Diagnostics Card
        DcCard(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = DcSpacing.md, vertical = 10.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(device.name ?: "未知设备", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(device.address, style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace)
                            DcStatusDot(
                                color = when (state.connectionState) {
                                    ConnectionState.Ready -> MaterialTheme.statusColors.running
                                    is ConnectionState.Error -> MaterialTheme.colorScheme.error
                                    ConnectionState.Disconnected -> MaterialTheme.statusColors.idle
                                    else -> MaterialTheme.statusColors.warning
                                },
                                label = state.connectionState.label(),
                            )
                        }
                    }
                    if (onGenerateToStudio != null && state.supportsRawGatt) {
                        OutlinedButton(
                            onClick = onGenerateToStudio,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        ) {
                            Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("生成定义", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }

                if (definition != null) {
                    Text(
                        "定义 ${definition.id} v${definition.manifest.version}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }

                if (state.supportsRawGatt) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        LinkPill("MTU ${state.currentMtu}", onClick = { showMtuDialog = true })
                        LinkPill(
                            text = state.liveRssi?.let { "RSSI $it" } ?: "刷新 RSSI",
                            onClick = onRefreshRssi,
                        )
                        LinkPill(
                            text = when (state.connectionPriority) {
                                BleConnectionPriority.BALANCED -> "优先级:均衡"
                                BleConnectionPriority.HIGH -> "优先级:高速"
                                BleConnectionPriority.LOW_POWER -> "优先级:省电"
                            },
                            onClick = {
                                val next = when (state.connectionPriority) {
                                    BleConnectionPriority.BALANCED -> BleConnectionPriority.HIGH
                                    BleConnectionPriority.HIGH -> BleConnectionPriority.LOW_POWER
                                    BleConnectionPriority.LOW_POWER -> BleConnectionPriority.BALANCED
                                }
                                onSetPriority(next)
                            },
                        )
                    }
                }
            }
        }

        state.statusMessage?.let { msg ->
            Surface(
                color = MaterialTheme.colorScheme.secondaryContainer,
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier.fillMaxWidth().padding(top = DcSpacing.xs),
            ) {
                Row(Modifier.padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(msg, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSecondaryContainer)
                    TextButton(onClick = onClearStatusMessage) { Text("好") }
                }
            }
        }

        // Always-available Workbench Tabs
        Row(
            Modifier.fillMaxWidth().padding(vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (state.supportsRawGatt) {
                ViewTab("GATT (${state.services.size})", state.view == ExplorerView.GATT, Modifier.weight(1f)) {
                    onSelectView(ExplorerView.GATT)
                }
            }
            ViewTab("抓包 (${state.monitor.size})", state.view == ExplorerView.MONITOR, Modifier.weight(1f)) {
                onSelectView(ExplorerView.MONITOR)
            }
            if (definition != null) {
                ViewTab("设备面板", state.view == ExplorerView.DEVICE, Modifier.weight(1f)) {
                    onSelectView(ExplorerView.DEVICE)
                }
            }
            ViewTab("日志", state.view == ExplorerView.LOGS, Modifier.weight(0.8f)) {
                onSelectView(ExplorerView.LOGS)
            }
        }

        when {
            state.view == ExplorerView.MONITOR -> ExplorerMonitorPane(
                definition = definition,
                state = state,
                onQuery = onMonitorQuery,
                onToggleDirection = onToggleMonitorDirection,
                onTogglePaused = onToggleMonitorPaused,
                onToggleDiff = onToggleMonitorDiff,
                onClear = onClearMonitor,
                modifier = Modifier.weight(1f),
            )
            state.view == ExplorerView.LOGS -> ExplorerLogsPane(
                logs = state.logs,
                onClear = onClearLogs,
                onOpenLogSettings = onOpenLogSettings,
                modifier = Modifier.weight(1f),
            )
            definition != null && (state.view == ExplorerView.DEVICE || !state.supportsRawGatt) -> {
                Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())) {
                    state.actionError?.let { error ->
                        ActionErrorBanner(error, onClearActionError)
                        Spacer(Modifier.height(8.dp))
                    }
                    DefinitionDevicePage(
                        definition = definition,
                        state = state.definitionState,
                        onAction = onAction,
                    )
                }
            }
            else -> ExplorerGattPane(
                state = state,
                onRead = onRead,
                onWrite = onWrite,
                onWriteBytes = onWriteBytes,
                onToggleNotifications = onToggleNotifications,
                onReadDescriptor = onReadDescriptor,
                onReadAllReadable = onReadAllReadable,
                onSubscribeAllNotifiable = onSubscribeAllNotifiable,
                onUnsubscribeAll = onUnsubscribeAll,
                onSavePreset = onSavePreset,
                onDeletePreset = onDeletePreset,
                modifier = Modifier.weight(1f),
            )
        }
    }

    if (showMtuDialog) {
        var customMtu by remember { mutableStateOf(state.currentMtu.coerceAtLeast(247).toString()) }
        AlertDialog(
            onDismissRequest = { showMtuDialog = false },
            title = { Text("请求 ATT MTU") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("当前 MTU: ${state.currentMtu}（单包最大有效载荷 ${state.currentMtu - 3} 字节）", style = MaterialTheme.typography.bodySmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(23, 185, 247, 517).forEach { preset ->
                            FilterChip(
                                selected = customMtu == preset.toString(),
                                onClick = { customMtu = preset.toString() },
                                label = { Text("$preset") },
                                shape = DcShapes.pill,
                            )
                        }
                    }
                    OutlinedTextField(
                        value = customMtu,
                        onValueChange = { customMtu = it.filter(Char::isDigit) },
                        label = { Text("目标 MTU (23..517)") },
                        singleLine = true,
                    )
                }
            },
            confirmButton = {
                Button(
                    enabled = customMtu.toIntOrNull()?.let { it in BleConnection.DEFAULT_ATT_MTU..BleConnection.MAX_ATT_MTU } == true,
                    onClick = {
                        customMtu.toIntOrNull()?.let(onRequestMtu)
                        showMtuDialog = false
                    },
                ) { Text("请求协商") }
            },
            dismissButton = {
                TextButton(onClick = { showMtuDialog = false }) { Text("取消") }
            },
        )
    }
}

@Composable
private fun LinkPill(text: String, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = DcShapes.pill,
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
    ) {
        Text(
            text,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun ViewTab(label: String, selected: Boolean, modifier: Modifier, onSelect: () -> Unit) {
    Surface(
        modifier = modifier.clickable(onClick = onSelect),
        shape = DcShapes.pill,
        color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHighest,
    ) {
        Box(Modifier.padding(vertical = 8.dp, horizontal = 4.dp), contentAlignment = Alignment.Center) {
            Text(
                label,
                style = MaterialTheme.typography.labelMedium,
                color = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun ActionErrorBanner(error: DefinitionActionError, onDismiss: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.errorContainer, shape = MaterialTheme.shapes.large) {
        Row(Modifier.fillMaxWidth().padding(DcSpacing.md), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "${error.code}: ${error.message}",
                Modifier.weight(1f),
                color = MaterialTheme.colorScheme.onErrorContainer,
                style = MaterialTheme.typography.bodySmall,
            )
            TextButton(onClick = onDismiss) { Text("关闭") }
        }
    }
}

private fun ConnectionState.label(): String = when (this) {
    ConnectionState.Disconnected -> "未连接"
    ConnectionState.Connecting -> "连接中"
    ConnectionState.Connected -> "已连接"
    ConnectionState.DiscoveringServices -> "发现服务中"
    ConnectionState.Ready -> "就绪"
    ConnectionState.Disconnecting -> "断开中"
    is ConnectionState.Error -> "错误: ${error.message}"
}

private fun manufacturerHex(data: Map<Int, ByteArray>): String = data.entries.joinToString(" · ") { (id, value) ->
    "%04X: %s".format(id, value.toHex())
}
