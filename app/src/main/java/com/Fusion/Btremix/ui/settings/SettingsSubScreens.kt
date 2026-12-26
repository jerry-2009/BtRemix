package com.Fusion.Btremix.ui.settings

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BluetoothSearching
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.FilterList
import androidx.compose.material.icons.rounded.MonitorHeart
import androidx.compose.material.icons.rounded.ReceiptLong
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.Fusion.Btremix.core.logging.LogCategory
import com.Fusion.Btremix.core.logging.LogEntry
import com.Fusion.Btremix.core.settings.AppSettings
import com.Fusion.Btremix.core.settings.LogLevel
import com.Fusion.Btremix.core.settings.LogRetention
import com.Fusion.Btremix.ui.components.DcBottomContentInset
import com.Fusion.Btremix.ui.components.DcDivider
import com.Fusion.Btremix.ui.components.DcEmptyState
import com.Fusion.Btremix.ui.components.DcFilterChips
import com.Fusion.Btremix.ui.components.DcListGroup
import com.Fusion.Btremix.ui.components.DcSectionHeader
import com.Fusion.Btremix.ui.components.DcStatusDot
import com.Fusion.Btremix.ui.components.DcTopBar
import com.Fusion.Btremix.ui.theme.DcMotion
import com.Fusion.Btremix.ui.theme.DcSpacing
import com.Fusion.Btremix.ui.theme.DcType
import com.Fusion.Btremix.ui.theme.statusColors
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Composable
fun LogsScreen(
    logs: List<LogEntry>,
    settings: AppSettings,
    onToggleLogging: (Boolean) -> Unit,
    onLogLevel: (LogLevel) -> Unit,
    onLogRetention: (LogRetention) -> Unit,
    onClear: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var filter by remember { mutableStateOf(ALL_LOGS) }
    val categories = listOf(ALL_LOGS) + LogCategory.entries.map { it.label }
    val visible = if (filter == ALL_LOGS) logs else logs.filter { it.category.label == filter }

    Column(modifier.fillMaxWidth()) {
        DcTopBar(
            title = "BLE 原始日志",
            onBack = onBack,
            actions = {
                IconButton(onClick = onClear) { Icon(Icons.Rounded.DeleteSweep, contentDescription = "清空") }
            },
        )
        Column(Modifier.padding(horizontal = DcSpacing.screenPadding)) {
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.secondaryContainer,
                modifier = Modifier.fillMaxWidth().padding(bottom = DcSpacing.sm),
            ) {
                Text(
                    "此日志仅记录 BLE Explorer 的扫描、连接与 GATT 通信事件",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.padding(horizontal = DcSpacing.md, vertical = DcSpacing.sm),
                )
            }
            DcSectionHeader(title = "日志设置")
            DcListGroup {
                SwitchRow(
                    title = "启用日志",
                    checked = settings.loggingEnabled,
                    onChange = onToggleLogging,
                    leadingIcon = Icons.Rounded.ReceiptLong,
                )
                DcDivider()
                SegmentedSettingRow(
                    title = "日志级别",
                    subtitle = "当前：${settings.logLevel.label}",
                    options = LogLevel.entries,
                    selected = settings.logLevel,
                    labelOf = { it.label },
                    onSelect = onLogLevel,
                    leadingIcon = Icons.Rounded.FilterList,
                )
                DcDivider()
                SegmentedSettingRow(
                    title = "日志保存时间",
                    subtitle = "当前：${settings.logRetention.label}",
                    options = LogRetention.entries,
                    selected = settings.logRetention,
                    labelOf = { it.label },
                    onSelect = onLogRetention,
                    leadingIcon = Icons.Rounded.Schedule,
                )
            }
            DcSectionHeader(title = "运行记录")
        }
        DcFilterChips(options = categories, selected = filter, onSelect = { filter = it })
        AnimatedContent(
            targetState = filter to visible.isEmpty(),
            transitionSpec = {
                (fadeIn(tween(220, easing = DcMotion.fastOutSlowIn)) +
                    slideInVertically(tween(240, easing = DcMotion.fastOutSlowIn)) { it / 16 }) togetherWith
                    fadeOut(tween(140, easing = DcMotion.fastOutSlowIn))
            },
            label = "logs-content-transition",
        ) { (_, isEmpty) ->
            if (isEmpty) {
                DcEmptyState(title = "暂无日志", description = "启用日志并连接设备后，这里会显示运行记录")
            } else {
                LazyColumn(
                    contentPadding = PaddingValues(
                        start = DcSpacing.screenPadding,
                        end = DcSpacing.screenPadding,
                        top = DcSpacing.md,
                        bottom = DcSpacing.contentBottomInset,
                    ),
                    verticalArrangement = Arrangement.spacedBy(DcSpacing.xs),
                ) {
                    items(visible.reversed()) { entry ->
                        Row(
                            Modifier.fillMaxWidth().animateItem(placementSpec = DcMotion.spatialIntOffset),
                            horizontalArrangement = Arrangement.spacedBy(DcSpacing.sm),
                        ) {
                            DcStatusDot(color = entry.category.dotColor(), modifier = Modifier.padding(top = 6.dp))
                            Column(Modifier.weight(1f)) {
                                Text(entry.message, style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    entry.category.label + (entry.deviceId?.let { " · $it" } ?: ""),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Text(
                                LOG_TIME.format(entry.timestamp.atZone(ZoneId.systemDefault())),
                                style = DcType.mono,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LogCategory.dotColor() = when (this) {
    LogCategory.ERROR -> MaterialTheme.statusColors.error
    LogCategory.NOTIFICATION -> MaterialTheme.colorScheme.primary
    else -> MaterialTheme.statusColors.idle
}

private const val ALL_LOGS = "全部"

/** Chinese labels for the log filter chips; the enum names are implementation detail. */
private val LogCategory.label: String
    get() = when (this) {
        LogCategory.SCAN -> "扫描"
        LogCategory.CONNECTION -> "连接"
        LogCategory.GATT -> "GATT"
        LogCategory.NOTIFICATION -> "通知"
        LogCategory.ERROR -> "错误"
    }

/** Settings → 开发者 (D-UI-1): the developer tools moved here, hidden by default. */
@Composable
fun DeveloperScreen(
    developerMode: Boolean,
    onToggleDeveloperMode: (Boolean) -> Unit,
    onOpenMelodyDiagnostics: () -> Unit,
    onOpenExplorer: () -> Unit,
    onOpenStudio: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxSize()) {
        DcTopBar(title = "开发者", onBack = onBack)
        Column(
            Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = DcSpacing.screenPadding),
        ) {
            DcSectionHeader(title = "开发者模式")
            DcListGroup {
                SwitchRow(
                    title = "启用开发者模式",
                    checked = developerMode,
                    onChange = onToggleDeveloperMode,
                    subtitle = "在设备会话页显示原始状态与事件；入口保持可见",
                    leadingIcon = Icons.Rounded.BugReport,
                )
            }
            DcSectionHeader(title = "工具")
            DcListGroup {
                NavRow(
                    title = "Melody 诊断",
                    subtitle = "宿主 Hook 状态、锚点定位与桥接诊断",
                    leadingIcon = Icons.Rounded.MonitorHeart,
                    onClick = onOpenMelodyDiagnostics,
                )
                DcDivider()
                NavRow(
                    title = "BLE Explorer",
                    subtitle = "BLE 扫描、GATT 调试、抓包与原始日志",
                    leadingIcon = Icons.Rounded.BluetoothSearching,
                    onClick = onOpenExplorer,
                )
                DcDivider()
                NavRow(
                    title = "定义 Studio",
                    subtitle = "设备定义编辑、校验与模拟运行",
                    leadingIcon = Icons.Rounded.Code,
                    onClick = onOpenStudio,
                )
            }
            DcBottomContentInset()
        }
    }
}

private val LOG_TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss")
