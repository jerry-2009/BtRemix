package com.Fusion.Btremix.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.BatterySaver
import androidx.compose.material.icons.rounded.BluetoothConnected
import androidx.compose.material.icons.rounded.BlurOn
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.Contrast
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.NewReleases
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.PictureInPictureAlt
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.Fusion.Btremix.core.settings.AppSettings
import com.Fusion.Btremix.core.settings.ThemeMode
import com.Fusion.Btremix.ui.components.DcBottomContentInset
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
    Column(modifier.fillMaxSize()) {
        DcTopBar(title = "设置", subtitle = "连接提醒、运行保活、外观与关于")
        Column(
            Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = DcSpacing.screenPadding),
        ) {
            DcSectionHeader(title = "连接与提醒")
            ConnectionSettingsGroup(
                settings = settings,
                onAutoSessionOnBluetoothConnect = onAutoSessionOnBluetoothConnect,
                onFluidCloudCapsule = onFluidCloudCapsule,
                onMelodyConnectedPopup = onMelodyConnectedPopup,
            )

            DcSectionHeader(title = "运行与启动")
            RuntimeSettingsGroup(
                settings = settings,
                onBackgroundRun = onBackgroundRun,
                onStartOnBoot = onStartOnBoot,
                onExcludeFromRecents = onExcludeFromRecents,
            )

            DcSectionHeader(title = "系统保活")
            DcListGroup {
                DcListItem(
                    title = "蓝牙进程绑定保活",
                    subtitle = "在 LSPosed 中勾选系统蓝牙并重连耳机后生效",
                    leadingIcon = Icons.Rounded.Link,
                    trailing = {
                        DcStatusChip(
                            text = if (keepAliveBound) "已绑定" else "未绑定",
                            color = if (keepAliveBound) {
                                MaterialTheme.statusColors.running
                            } else {
                                MaterialTheme.statusColors.idle
                            },
                        )
                    },
                )
                DcDivider()
                DcListItem(
                    title = "忽略电池优化",
                    subtitle = if (ignoringBatteryOptimizations) {
                        "已允许后台持续运行（点击可查看系统应用设置）"
                    } else {
                        "建议开启，防止系统在后台清理进程"
                    },
                    leadingIcon = Icons.Rounded.BatterySaver,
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
                DcDivider()
                NavRow(
                    title = "系统自启动 / 后台运行设置",
                    subtitle = "打开系统应用详情配置自启动与后台权限",
                    leadingIcon = Icons.Rounded.Tune,
                    external = true,
                    onClick = onAppDetails,
                )
            }

            DcSectionHeader(title = "外观")
            DcListGroup {
                SwitchRow(
                    title = "动态取色（跟随壁纸）",
                    checked = settings.dynamicColor,
                    onChange = onDynamicColor,
                    subtitle = "开启后跟随系统壁纸生成 Material 3 动态配色",
                    leadingIcon = Icons.Rounded.Palette,
                )
                DcDivider()
                SegmentedSettingRow(
                    title = "主题",
                    subtitle = "当前：${settings.themeMode.label}",
                    options = ThemeMode.entries,
                    selected = settings.themeMode,
                    labelOf = { it.label },
                    onSelect = onThemeMode,
                    leadingIcon = Icons.Rounded.Contrast,
                )
                DcDivider()
                // The switch is inverted: "底栏半透明" on == reduceTransparency off.
                SwitchRow(
                    title = "底栏半透明",
                    checked = !settings.reduceTransparency,
                    onChange = { translucent -> onReduceTransparency(!translucent) },
                    subtitle = "开启底部导航栏液态玻璃半透明效果",
                    leadingIcon = Icons.Rounded.BlurOn,
                )
            }

            DcSectionHeader(title = "关于")
            DcListGroup {
                DcListItem(
                    title = "当前版本",
                    leadingIcon = Icons.Rounded.NewReleases,
                    trailing = {
                        DcStatusChip(
                            text = "v$version",
                            color = MaterialTheme.colorScheme.primary,
                        )
                    },
                    onClick = onAbout,
                )
                DcDivider()
                NavRow(
                    title = "新手引导",
                    subtitle = "重新查看授权、设备包、设置与缓存刷新引导",
                    leadingIcon = Icons.Rounded.Explore,
                    onClick = onOpenOnboarding,
                )
                DcDivider()
                NavRow(
                    title = "关于模块",
                    subtitle = "MelodyLink 介绍、运行环境与开源致谢",
                    leadingIcon = Icons.Rounded.Info,
                    onClick = onAbout,
                )
                DcDivider()
                NavRow(
                    title = "开发者",
                    subtitle = "Melody 诊断、BLE Explorer 与定义 Studio",
                    leadingIcon = Icons.Rounded.Code,
                    onClick = onDeveloper,
                )
            }
            DcBottomContentInset()
        }
    }
}

@Composable
internal fun ConnectionSettingsGroup(
    settings: AppSettings,
    onAutoSessionOnBluetoothConnect: (Boolean) -> Unit,
    onFluidCloudCapsule: (Boolean) -> Unit,
    onMelodyConnectedPopup: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    DcListGroup(modifier) {
        SwitchRow(
            title = "蓝牙连接时自动建立会话",
            checked = settings.autoSessionOnBluetoothConnect,
            onChange = onAutoSessionOnBluetoothConnect,
            subtitle = "蓝牙连接后自动拉起设备协议会话，支撑电量与面板同步",
            leadingIcon = Icons.Rounded.BluetoothConnected,
        )
        DcDivider()
        SwitchRow(
            title = "流体云状态胶囊",
            checked = settings.fluidCloudCapsule,
            onChange = onFluidCloudCapsule,
            subtitle = "协议连接成功后通过设备服务弹出电量胶囊（需在 LSPosed 勾选设备服务）",
            leadingIcon = Icons.Rounded.NotificationsActive,
        )
        DcDivider()
        SwitchRow(
            title = "设备连接弹窗",
            checked = settings.melodyConnectedPopup,
            onChange = onMelodyConnectedPopup,
            subtitle = "协议连接成功后调用无线耳机原生弹窗显示电量（可与流体云胶囊并存）",
            leadingIcon = Icons.Rounded.PictureInPictureAlt,
        )
    }
}

@Composable
internal fun RuntimeSettingsGroup(
    settings: AppSettings,
    onBackgroundRun: (Boolean) -> Unit,
    onStartOnBoot: (Boolean) -> Unit,
    onExcludeFromRecents: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    DcListGroup(modifier) {
        SwitchRow(
            title = "后台运行",
            checked = settings.backgroundRun,
            onChange = onBackgroundRun,
            subtitle = "离开设备控制页后保持当前协议会话在线",
            leadingIcon = Icons.Rounded.Layers,
        )
        DcDivider()
        SwitchRow(
            title = "开机启动",
            checked = settings.startOnBoot,
            onChange = onStartOnBoot,
            subtitle = "系统重启后自动恢复服务与自动会话监听",
            leadingIcon = Icons.Rounded.PowerSettingsNew,
        )
        DcDivider()
        SwitchRow(
            title = "在最近任务中隐藏",
            checked = settings.excludeFromRecents,
            onChange = onExcludeFromRecents,
            subtitle = "在系统最近任务列表中隐藏主界面卡片",
            leadingIcon = Icons.Rounded.VisibilityOff,
        )
    }
}

@Composable
internal fun <T> SegmentedSettingRow(
    title: String,
    subtitle: String,
    options: List<T>,
    selected: T,
    labelOf: (T) -> String,
    onSelect: (T) -> Unit,
    leadingIcon: ImageVector? = null,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxWidth()) {
        DcListItem(
            title = title,
            subtitle = subtitle,
            leadingIcon = leadingIcon,
        )
        SingleChoiceSegmentedButtonRow(
            Modifier
                .fillMaxWidth()
                .padding(start = DcSpacing.md, end = DcSpacing.md, bottom = DcSpacing.md),
        ) {
            options.forEachIndexed { index, option ->
                SegmentedButton(
                    selected = option == selected,
                    onClick = { onSelect(option) },
                    shape = SegmentedButtonDefaults.itemShape(index = index, count = options.size),
                    label = {
                        Text(
                            labelOf(option),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                )
            }
        }
    }
}

@Composable
internal fun SwitchRow(
    title: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
    subtitle: String? = null,
    leadingIcon: ImageVector? = null,
    modifier: Modifier = Modifier,
) {
    DcListItem(
        title = title,
        subtitle = subtitle,
        leadingIcon = leadingIcon,
        modifier = modifier.toggleable(
            value = checked,
            role = Role.Switch,
            onValueChange = onChange,
        ),
        trailing = {
            Switch(
                checked = checked,
                onCheckedChange = null,
                thumbContent = if (checked) {
                    {
                        Icon(
                            imageVector = Icons.Rounded.Check,
                            contentDescription = null,
                            modifier = Modifier.size(SwitchDefaults.IconSize),
                        )
                    }
                } else {
                    null
                },
            )
        },
    )
}

@Composable
internal fun NavRow(
    title: String,
    subtitle: String? = null,
    leadingIcon: ImageVector? = null,
    external: Boolean = false,
    onClick: () -> Unit,
) {
    DcListItem(
        title = title,
        subtitle = subtitle,
        leadingIcon = leadingIcon,
        onClick = onClick,
        trailing = {
            Icon(
                imageVector = if (external) {
                    Icons.AutoMirrored.Rounded.OpenInNew
                } else {
                    Icons.Rounded.ChevronRight
                },
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = if (external) Modifier.size(18.dp) else Modifier,
            )
        },
    )
}
