package com.Fusion.Btremix.ui.definitions

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.Fusion.Btremix.definition.packages.DriverRole
import com.Fusion.Btremix.definition.packages.InstalledPackage
import com.Fusion.Btremix.ui.components.DcCard
import com.Fusion.Btremix.ui.components.DcEmptyState
import com.Fusion.Btremix.ui.components.DcErrorState
import com.Fusion.Btremix.ui.components.DcLoadingState
import com.Fusion.Btremix.ui.components.DcSectionHeader
import com.Fusion.Btremix.ui.components.DcStatusChip
import com.Fusion.Btremix.ui.components.DcTopBar
import com.Fusion.Btremix.ui.theme.DcSpacing
import com.Fusion.Btremix.ui.theme.DcType

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DefinitionsScreen(
    state: DefinitionsUiState,
    onImport: (Uri) -> Unit,
    onToggle: (String, Boolean) -> Unit,
    onOpenDetail: (String) -> Unit,
    onUninstall: (String) -> Unit,
    onConfirmInstall: () -> Unit,
    onConfirmReplace: () -> Unit,
    onDismissMessage: () -> Unit,
    onDismissError: () -> Unit,
    modifier: Modifier = Modifier,
    onSelectTab: (DefinitionsTab) -> Unit = {},
    onUninstallDriver: (String) -> Unit = {},
    onOpenRepo: () -> Unit = {},
) {
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(onImport)
    }
    Column(modifier = modifier.fillMaxSize()) {
        DcTopBar(
            title = "定义",
            subtitle = "设备包、协议驱动与匹配规则",
            actions = {
                IconButton(onClick = onOpenRepo) {
                    Icon(Icons.Rounded.CloudDownload, contentDescription = "打开包仓库")
                }
            },
        )
        PrimaryTabRow(selectedTabIndex = state.activeTab.ordinal) {
            Tab(
                selected = state.activeTab == DefinitionsTab.DEVICES,
                onClick = { onSelectTab(DefinitionsTab.DEVICES) },
                text = { Text("设备包 (${state.packages.size})") },
            )
            Tab(
                selected = state.activeTab == DefinitionsTab.DRIVERS,
                onClick = { onSelectTab(DefinitionsTab.DRIVERS) },
                text = { Text("驱动包 (${state.drivers.size})") },
            )
        }
        Spacer(Modifier.height(DcSpacing.sm))
        Column(Modifier.padding(horizontal = DcSpacing.screenPadding), verticalArrangement = Arrangement.spacedBy(DcSpacing.sm)) {
            Button(
                onClick = { picker.launch(arrayOf("*/*")) },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(20.dp))
                Text(
                    if (state.activeTab == DefinitionsTab.DRIVERS) {
                        "  导入驱动包 / 设备包"
                    } else {
                        "  安装设备包 / 驱动包"
                    },
                )
            }
            Text(
                if (state.activeTab == DefinitionsTab.DRIVERS) {
                    "已加载驱动包 ${state.drivers.size} 个 · 内置 ${state.drivers.count { it.isBuiltIn }} 个"
                } else {
                    "已安装设备包 ${state.packages.size} 个 · ${state.packages.count { it.enabled }} 启用"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        state.error?.let { message ->
            Box(Modifier.padding(DcSpacing.md)) { DcErrorState(message = message, onRetry = onDismissError) }
        }
        state.message?.let { message ->
            Box(Modifier.padding(horizontal = DcSpacing.md, vertical = DcSpacing.xs)) {
                DcCard {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(DcSpacing.sm)) {
                        Text(message, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                        TextButton(onClick = onDismissMessage) { Text("知道了") }
                    }
                }
            }
        }
        when {
            state.loading -> DcLoadingState(rows = 3)
            state.activeTab == DefinitionsTab.DEVICES -> DevicePackagesTab(
                packages = state.packages,
                onImportClick = { picker.launch(arrayOf("*/*")) },
                onToggle = onToggle,
                onOpenDetail = onOpenDetail,
                onUninstall = onUninstall,
            )
            else -> DriverPackagesTab(
                drivers = state.drivers,
                onImportClick = { picker.launch(arrayOf("*/*")) },
                onUninstallDriver = onUninstallDriver,
            )
        }
    }
    if (state.stage != InstallStage.IDLE) {
        InstallPackageSheet(
            state = state,
            onDismiss = onDismissMessage,
            onDismissError = onDismissError,
            onConfirmInstall = onConfirmInstall,
            onConfirmReplace = onConfirmReplace,
        )
    }
}

@Composable
private fun DevicePackagesTab(
    packages: List<InstalledPackage>,
    onImportClick: () -> Unit,
    onToggle: (String, Boolean) -> Unit,
    onOpenDetail: (String) -> Unit,
    onUninstall: (String) -> Unit,
) {
    if (packages.isEmpty()) {
        DcEmptyState(
            title = "还没有设备包",
            description = "安装 .dcpkg 后，匹配的设备会出现在设备页",
            actionLabel = "安装设备包",
            onAction = onImportClick,
        )
    } else {
        LazyColumn(
            contentPadding = PaddingValues(
                start = DcSpacing.screenPadding,
                end = DcSpacing.screenPadding,
                top = DcSpacing.md,
                bottom = DcSpacing.contentBottomInset,
            ),
            verticalArrangement = Arrangement.spacedBy(DcSpacing.sm),
        ) {
            item { DcSectionHeader(title = "已安装设备包") }
            items(packages, key = { it.packageId }) { pkg ->
                PackageCard(
                    pkg = pkg,
                    onToggle = { enabled -> onToggle(pkg.packageId, enabled) },
                    onOpenDetail = { onOpenDetail(pkg.packageId) },
                    onUninstall = { onUninstall(pkg.packageId) },
                )
            }
        }
    }
}

@Composable
private fun DriverPackagesTab(
    drivers: List<DriverItemUi>,
    onImportClick: () -> Unit,
    onUninstallDriver: (String) -> Unit,
) {
    if (drivers.isEmpty()) {
        DcEmptyState(
            title = "还没有驱动包",
            description = "导入 .drpkg 后，引用该协议驱动的设备包即可启用",
            actionLabel = "导入驱动包",
            onAction = onImportClick,
        )
    } else {
        LazyColumn(
            contentPadding = PaddingValues(
                start = DcSpacing.screenPadding,
                end = DcSpacing.screenPadding,
                top = DcSpacing.md,
                bottom = DcSpacing.contentBottomInset,
            ),
            verticalArrangement = Arrangement.spacedBy(DcSpacing.sm),
        ) {
            item { DcSectionHeader(title = "已加载协议驱动") }
            items(drivers, key = { it.driverId }) { driver ->
                DriverCard(
                    driver = driver,
                    onUninstall = { onUninstallDriver(driver.driverId) },
                )
            }
        }
    }
}

@Composable
private fun PackageCard(
    pkg: InstalledPackage,
    onToggle: (Boolean) -> Unit,
    onOpenDetail: () -> Unit,
    onUninstall: () -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }
    val refs = pkg.devicePackage.referencedDriverIds
    val pkgDriver = pkg.devicePackage.devices.singleOrNull()?.driver
    DcCard(onClick = onOpenDetail) {
        Column(verticalArrangement = Arrangement.spacedBy(DcSpacing.xs)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(DcSpacing.sm)) {
                Box(
                    Modifier
                        .size(44.dp)
                        .clip(MaterialTheme.shapes.medium)
                        .background(MaterialTheme.colorScheme.primaryContainer),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.Rounded.Extension,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.size(24.dp),
                    )
                }
                Column(Modifier.weight(1f)) {
                    Text(pkg.devicePackage.displayName, style = MaterialTheme.typography.titleMedium)
                    Text(
                        listOfNotNull(pkg.devicePackage.author, pkg.packageId).joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text("v${pkg.devicePackage.version}", style = DcType.mono, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Box {
                    IconButton(onClick = { menuOpen = true }) {
                        Icon(Icons.Rounded.MoreVert, contentDescription = "更多")
                    }
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        DropdownMenuItem(text = { Text("查看详情") }, onClick = { menuOpen = false; onOpenDetail() })
                        if (!pkg.isBuiltIn) {
                            DropdownMenuItem(text = { Text("卸载") }, onClick = { menuOpen = false; onUninstall() })
                        }
                    }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(DcSpacing.sm)) {
                if (pkg.isBuiltIn) DcStatusChip(text = "内置", color = MaterialTheme.colorScheme.primary)
                if (!pkg.enabled) DcStatusChip(text = "已禁用", color = MaterialTheme.colorScheme.outline)
                when {
                    pkg.devicePackage.isMultiDevice ->
                        DcStatusChip(text = "含 ${pkg.devicePackage.devices.size} 个配置", color = MaterialTheme.colorScheme.secondary)
                    refs.isNotEmpty() && pkgDriver?.role == DriverRole.OVERLAY ->
                        DcStatusChip(text = "引用驱动 + 覆盖脚本", color = MaterialTheme.colorScheme.secondary)
                    refs.isNotEmpty() ->
                        DcStatusChip(text = "引用驱动", color = MaterialTheme.colorScheme.secondary)
                    pkgDriver != null ->
                        DcStatusChip(text = "内联驱动", color = MaterialTheme.colorScheme.secondary)
                }
                Spacer(Modifier.weight(1f))
                Switch(checked = pkg.enabled, onCheckedChange = onToggle)
            }
            if (refs.isNotEmpty()) {
                Text("驱动依赖 " + refs.sorted().joinToString("、"), style = DcType.mono)
            }
        }
    }
}

@Composable
private fun DriverCard(
    driver: DriverItemUi,
    onUninstall: () -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }
    DcCard {
        Column(verticalArrangement = Arrangement.spacedBy(DcSpacing.xs)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(DcSpacing.sm)) {
                Box(
                    Modifier
                        .size(44.dp)
                        .clip(MaterialTheme.shapes.medium)
                        .background(MaterialTheme.colorScheme.secondaryContainer),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.Rounded.Memory,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.size(24.dp),
                    )
                }
                Column(Modifier.weight(1f)) {
                    Text(driver.displayName, style = MaterialTheme.typography.titleMedium)
                    Text(
                        listOfNotNull(driver.author, driver.driverId).joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text("v${driver.version}", style = DcType.mono, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (!driver.isBuiltIn) {
                    Box {
                        IconButton(onClick = { menuOpen = true }) {
                            Icon(Icons.Rounded.MoreVert, contentDescription = "更多")
                        }
                        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                            DropdownMenuItem(
                                text = { Text("卸载") },
                                onClick = {
                                    menuOpen = false
                                    onUninstall()
                                },
                            )
                        }
                    }
                }
            }
            driver.description?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(DcSpacing.sm)) {
                if (driver.isBuiltIn) DcStatusChip(text = "内置", color = MaterialTheme.colorScheme.primary)
                DcStatusChip(text = "SHA ${driver.sha256Prefix}", color = MaterialTheme.colorScheme.outline)
                DcStatusChip(
                    text = "引用设备 ${driver.referencingPackageIds.size}",
                    color = if (driver.referencingPackageIds.isEmpty()) MaterialTheme.colorScheme.outline else MaterialTheme.colorScheme.secondary,
                )
            }
            if (driver.referencingPackageNames.isNotEmpty()) {
                Text(
                    "被引用：${driver.referencingPackageNames.joinToString("、")}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun InstallPackageSheet(
    state: DefinitionsUiState,
    onDismiss: () -> Unit,
    onDismissError: () -> Unit,
    onConfirmInstall: () -> Unit,
    onConfirmReplace: () -> Unit,
) {
    androidx.compose.material3.ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = DcSpacing.screenPadding),
            verticalArrangement = Arrangement.spacedBy(DcSpacing.sm),
        ) {
            Text(
                if (state.importKind == ImportKind.DRIVER_PACKAGE) "安装协议驱动包" else "安装设备包",
                style = MaterialTheme.typography.titleLarge,
            )
            when (state.stage) {
                InstallStage.READING -> {
                    Text("校验中…", style = MaterialTheme.typography.bodyMedium)
                    com.Fusion.Btremix.ui.components.DcSkeletonBlock(height = 20.dp)
                    com.Fusion.Btremix.ui.components.DcSkeletonBlock(height = 14.dp)
                }
                InstallStage.PREVIEW, InstallStage.CONFLICT -> {
                    if (state.importKind == ImportKind.DRIVER_PACKAGE) {
                        state.driverPreview?.let { preview ->
                            DriverPreviewContent(preview, conflict = state.stage == InstallStage.CONFLICT)
                        }
                    } else {
                        state.preview?.let { preview ->
                            PreviewContent(preview, conflict = state.stage == InstallStage.CONFLICT)
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(DcSpacing.sm)) {
                        TextButton(onClick = onDismiss) { Text("取消") }
                        if (state.stage == InstallStage.CONFLICT) {
                            FilledTonalButton(onClick = onConfirmReplace) { Text("替换升级") }
                        } else {
                            FilledTonalButton(onClick = onConfirmInstall) { Text("安装") }
                        }
                    }
                }
                InstallStage.INSTALLING -> Text("安装中…", style = MaterialTheme.typography.bodyMedium)
                InstallStage.DONE -> Text(state.message ?: "安装成功", style = MaterialTheme.typography.bodyMedium)
                InstallStage.ERROR -> {
                    DcErrorState(message = state.error ?: "安装失败", onRetry = onDismissError)
                }
                InstallStage.IDLE -> Unit
            }
            Spacer(Modifier.height(DcSpacing.lg))
        }
    }
}

@Composable
private fun PreviewContent(preview: PackagePreviewUi, conflict: Boolean) {
    DcCard {
        Column(verticalArrangement = Arrangement.spacedBy(DcSpacing.xs)) {
            Text(preview.displayName, style = MaterialTheme.typography.titleMedium)
            Text("${preview.packageId} · v${preview.version}", style = DcType.mono, color = MaterialTheme.colorScheme.onSurfaceVariant)
            preview.author?.let { Text("作者 $it", style = MaterialTheme.typography.bodySmall) }
            preview.description?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            Text("能力 ${preview.capabilities.size} · 匹配规则 ${preview.matcherCount} · 资源 ${preview.assetCount}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (preview.driverRefIds.isNotEmpty()) {
                Text("驱动依赖 " + preview.driverRefIds.joinToString("、"), style = DcType.mono)
            }
            if (preview.devices.size > 1 || preview.devices.singleOrNull()?.definitionId != preview.packageId) {
                Text("包含的设备配置（${preview.devices.size}）", style = MaterialTheme.typography.titleSmall)
                preview.devices.forEach { device ->
                    Text("${device.displayName} · ${device.matcherCount} 条规则")
                    Text(listOfNotNull(device.definitionId, device.driverRefId).joinToString(" · "), style = DcType.mono)
                    if (device.hasOverlayScript) Text("含覆盖脚本", style = MaterialTheme.typography.bodySmall)
                }
            } else if (preview.devices.singleOrNull()?.hasOverlayScript == true) {
                Text("含覆盖脚本", style = MaterialTheme.typography.bodySmall)
            }
            if (conflict) {
                Text(
                    "⚠ 已安装 v${preview.existingVersion}，是否替换？",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

@Composable
private fun DriverPreviewContent(preview: DriverPreviewUi, conflict: Boolean) {
    DcCard {
        Column(verticalArrangement = Arrangement.spacedBy(DcSpacing.xs)) {
            Text(preview.displayName, style = MaterialTheme.typography.titleMedium)
            Text("${preview.driverId} · v${preview.version}", style = DcType.mono, color = MaterialTheme.colorScheme.onSurfaceVariant)
            preview.author?.let { Text("作者 $it", style = MaterialTheme.typography.bodySmall) }
            preview.description?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            Text("SHA-256 ${preview.sha256Prefix} · ${preview.sizeBytes} B", style = DcType.mono, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (conflict) {
                val refHint = if (preview.referencingPackageIds.isNotEmpty()) {
                    "；升级后将立即作用于 ${preview.referencingPackageIds.size} 个引用设备包（${preview.referencingPackageIds.joinToString("、")}）"
                } else {
                    ""
                }
                Text(
                    "⚠ 已安装 v${preview.existingVersion}，是否替换升级$refHint？",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}
