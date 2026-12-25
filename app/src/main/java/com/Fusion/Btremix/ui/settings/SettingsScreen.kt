package com.Fusion.Btremix.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.Fusion.Btremix.core.settings.AppSettings
import com.Fusion.Btremix.core.settings.ThemeMode
import com.Fusion.Btremix.ui.components.DcDivider
import com.Fusion.Btremix.ui.components.DcListGroup
import com.Fusion.Btremix.ui.components.DcListItem
import com.Fusion.Btremix.ui.components.DcSectionHeader
import com.Fusion.Btremix.ui.components.DcStatusChip
import com.Fusion.Btremix.ui.components.DcTopBar
import com.Fusion.Btremix.ui.theme.DcSpacing
import com.Fusion.Btremix.ui.theme.statusColors

@Composable
fun SettingsScreen(
    settings: AppSettings,
    version: String,
    keepAliveBound: Boolean,
    onExcludeFromRecents: (Boolean) -> Unit,
    onAppDetails: () -> Unit,
    ignoringBatteryOptimizations: Boolean,
    onStartOnBoot: (Boolean) -> Unit,
    onFluidCloudCapsule: (Boolean) -> Unit,
    onMelodyConnectedPopup: (Boolean) -> Unit,
    onAutoSessionOnBluetoothConnect: (Boolean) -> Unit,
    onBackgroundRun: (Boolean) -> Unit,
    onRequestBatteryOptimization: () -> Unit,
    onDynamicColor: (Boolean) -> Unit,
    onReduceTransparency: (Boolean) -> Unit,
    onThemeMode: (ThemeMode) -> Unit,
    onOpenOnboarding: () -> Unit,
    onAbout: () -> Unit,
    onDeveloper: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxWidth()) {
        DcTopBar(title = "设置", subtitle = "模块行为、外观与关于")
        Column(
            Modifier
                .verticalScroll(rememberScrollState())
                .padding(horizontal = DcSpacing.screenPadding),
        ) {
            DcSectionHeader(title = "模块行为")
            DcListGroup {
                SwitchRow(
                    "流体云状态胶囊",
                    settings.fluidCloudCapsule,
                    onFluidCloudCapsule,
                    "协议连接成功后通过设备服务弹出电量胶囊（需在 LSPosed 勾选设备服务）",
                )
                DcDivider()
                SwitchRow(
                    "设备连接弹窗",
                    settings.melodyConnectedPopup,
                    onMelodyConnectedPopup,
                    "协议连接成功后调用无线耳机原生弹窗显示电量（可与流体云胶囊并存）",
                )
                DcDivider()
                SwitchRow("开机启动", settings.startOnBoot, onStartOnBoot)
                DcDivider()
                SwitchRow(
                    "蓝牙连接时自动建立会话",
                    settings.autoSessionOnBluetoothConnect,
                    onAutoSessionOnBluetoothConnect,
                )
                DcDivider()
                SwitchRow("在最近任务中隐藏", settings.excludeFromRecents, onExcludeFromRecents)
                DcDivider()
                DcListItem(
                    title = "蓝牙进程绑定保活 · " + if (keepAliveBound) "已绑定" else "未绑定",
                    subtitle = "在 LSPosed 中勾选系统蓝牙并重连耳机后生效",
                )
                DcDivider()
                NavRow("系统自启动 / 后台运行设置", "打开系统应用详情", onAppDetails)
                DcDivider()
                SwitchRow("后台运行", settings.backgroundRun, onBackgroundRun)
                DcDivider()
                DcListItem(
                    title = "忽略电池优化",
                    subtitle = if (ignoringBatteryOptimizations) {
                        "已允许后台持续运行（点击可查看系统应用设置）"
                    } else {
                        "建议开启，防止系统在后台清理进程"
                    },
                    trailing = {
                        DcStatusChip(
                            text = if (ignoringBatteryOptimizations) "已开启" else "去开启",
                            color = if (ignoringBatteryOptimizations) {
                                MaterialTheme.statusColors.running
                            } else {
                                MaterialTheme.statusColors.warning
                            },
                        )
                    },
                    onClick = onRequestBatteryOptimization,
                )
            }

            DcSectionHeader(title = "外观")
            DcListGroup {
                SwitchRow("动态取色（跟随壁纸）", settings.dynamicColor, onDynamicColor)
                DcDivider()
                ThemeModeRow(current = settings.themeMode, onThemeMode = onThemeMode)
                DcDivider()
                // The switch is inverted: "底栏半透明" on == reduceTransparency off.
                SwitchRow(
                    "底栏半透明",
                    !settings.reduceTransparency,
                ) { translucent -> onReduceTransparency(!translucent) }
            }

            DcSectionHeader(title = "关于")
            DcListGroup {
                DcListItem(
                    title = "当前版本",
                    trailing = {
                        DcStatusChip(
                            text = "v$version",
                            color = MaterialTheme.colorScheme.primary,
                        )
                    },
                    onClick = onAbout,
                )
                DcDivider()
                NavRow("新手引导", subtitle = "重新查看授权、设备包、设置与缓存刷新引导", onClick = onOpenOnboarding)
                DcDivider()
                NavRow("关于模块", subtitle = "MelodyLink 介绍、运行环境与开源致谢", onClick = onAbout)
                DcDivider()
                NavRow("开发者", subtitle = "Melody 诊断、BLE Explorer 与定义 Studio", onClick = onDeveloper)
            }
            Spacer(Modifier.height(DcSpacing.contentBottomInset))
        }
    }
}

@Composable
private fun ThemeModeRow(current: ThemeMode, onThemeMode: (ThemeMode) -> Unit) {
    Column(Modifier.padding(horizontal = DcSpacing.md, vertical = DcSpacing.md)) {
        Text("主题", style = MaterialTheme.typography.bodyLarge)
        Text(
            "当前：${current.label}",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        SingleChoiceSegmentedButtonRow(
            Modifier
                .fillMaxWidth()
                .padding(top = DcSpacing.sm),
        ) {
            ThemeMode.entries.forEachIndexed { index, mode ->
                SegmentedButton(
                    selected = mode == current,
                    onClick = { onThemeMode(mode) },
                    shape = SegmentedButtonDefaults.itemShape(index = index, count = ThemeMode.entries.size),
                    label = { Text(mode.label) },
                )
            }
        }
    }
}

@Composable
internal fun SwitchRow(title: String, checked: Boolean, onChange: (Boolean) -> Unit) =
    SwitchRow(title, checked, onChange, null)

@Composable
private fun SwitchRow(title: String, checked: Boolean, onChange: (Boolean) -> Unit, subtitle: String?) {
    DcListItem(
        subtitle = subtitle,
        title = title,
        trailing = { Switch(checked = checked, onCheckedChange = onChange) },
    )
}

@Composable
private fun NavRow(title: String, subtitle: String? = null, onClick: () -> Unit) {
    DcListItem(
        title = title,
        subtitle = subtitle,
        onClick = onClick,
        trailing = {
            Text(
                "→",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
    )
}
