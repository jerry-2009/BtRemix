package com.Fusion.Btremix.ui.definitions

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.ExpandMore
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
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.Fusion.Btremix.definition.packages.DriverRole
import com.Fusion.Btremix.definition.packages.InstalledPackage
import com.Fusion.Btremix.ui.components.DcCard
import com.Fusion.Btremix.ui.components.DcDivider
import com.Fusion.Btremix.ui.components.DcEmptyState
import com.Fusion.Btremix.ui.components.DcErrorState
import com.Fusion.Btremix.ui.components.DcLoadingState
import com.Fusion.Btremix.ui.components.DcSectionHeader
import com.Fusion.Btremix.ui.components.DcStatusChip
import com.Fusion.Btremix.ui.components.DcTopBar
import com.Fusion.Btremix.ui.theme.DcMotion
import com.Fusion.Btremix.ui.theme.DcShapes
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
    repoUpdateCount: Int = 0,
    onCancelInstall: () -> Unit = onDismissMessage,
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
                    androidx.compose.material3.BadgedBox(badge = {
                        if (repoUpdateCount > 0) {
                            androidx.compose.material3.Badge {
                                androidx.compose.material3.Text(repoUpdateCount.toString())
                            }
                        }
                    }) { Icon(Icons.Rounded.CloudDownload, contentDescription = "打开包仓库") }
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
        AnimatedVisibility(
            visible = state.error != null,
            enter = fadeIn(DcMotion.defaultEffects) + expandVertically(DcMotion.spatialIntSize),
            exit = fadeOut(DcMotion.defaultEffects) + shrinkVertically(DcMotion.spatialIntSize),
        ) {
            state.error?.let { message ->
                Box(Modifier.padding(DcSpacing.md)) { DcErrorState(message = message, onRetry = onDismissError) }
            }
        }
        AnimatedVisibility(
            visible = state.message != null,
            enter = fadeIn(DcMotion.defaultEffects) + expandVertically(DcMotion.spatialIntSize),
            exit = fadeOut(DcMotion.defaultEffects) + shrinkVertically(DcMotion.spatialIntSize),
        ) {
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
        }
        AnimatedContent(
            targetState = state.loading to state.activeTab,
            transitionSpec = {
                if (initialState.first != targetState.first) {
                    fadeIn(tween(240)) togetherWith fadeOut(tween(180))
                } else {
                    val forward = targetState.second.ordinal > initialState.second.ordinal
                    (slideInHorizontally(tween(240, easing = DcMotion.fastOutSlowIn)) {
                        if (forward) it / 8 else -it / 8
                    } + fadeIn(tween(220))) togetherWith
                        (slideOutHorizontally(tween(180, easing = DcMotion.fastOutSlowIn)) {
                            if (forward) -it / 8 else it / 8
                        } + fadeOut(tween(150)))
                }
            },
            label = "definitions-tab-content",
            modifier = Modifier.weight(1f).fillMaxWidth(),
        ) { (loading, activeTab) ->
            when {
                loading -> DcLoadingState(rows = 3)
                activeTab == DefinitionsTab.DEVICES -> DevicePackagesTab(
                    packages = state.packages,
                    onOpenRepo = onOpenRepo,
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
    }
    if (state.stage != InstallStage.IDLE) {
        InstallPackageSheet(
            state = state,
            onDismiss = onCancelInstall,
            onDismissDone = onDismissMessage,
            onDismissError = onDismissError,
            onConfirmInstall = onConfirmInstall,
            onConfirmReplace = onConfirmReplace,
        )
    }
}

@Composable
private fun DevicePackagesTab(
    packages: List<InstalledPackage>,
    onOpenRepo: () -> Unit,
    onToggle: (String, Boolean) -> Unit,
    onOpenDetail: (String) -> Unit,
    onUninstall: (String) -> Unit,
) {
    if (packages.isEmpty()) {
        DcEmptyState(
            title = "还没有设备包",
            description = "安装 .dcpkg 后，匹配的设备会出现在设备页",
            actionLabel = "打开在线包仓库",
            onAction = onOpenRepo,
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
                    modifier = Modifier.animateItem(
                        fadeInSpec = spring(),
                        placementSpec = DcMotion.spatialIntOffset,
                        fadeOutSpec = spring(),
                    ),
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
                    modifier = Modifier.animateItem(
                        fadeInSpec = spring(),
                        placementSpec = DcMotion.spatialIntOffset,
                        fadeOutSpec = spring(),
                    ),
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
    modifier: Modifier = Modifier,
) {
    var menuOpen by remember { mutableStateOf(false) }
    val refs = pkg.devicePackage.referencedDriverIds
    val pkgDriver = pkg.devicePackage.devices.singleOrNull()?.driver
    DcCard(modifier = modifier, onClick = onOpenDetail) {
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
    modifier: Modifier = Modifier,
) {
    var menuOpen by remember { mutableStateOf(false) }
    DcCard(modifier = modifier) {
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
    onDismissDone: () -> Unit,
    onDismissError: () -> Unit,
    onConfirmInstall: () -> Unit,
    onConfirmReplace: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val maxSheetHeight = (LocalConfiguration.current.screenHeightDp * 0.78f).dp
    val conflict = state.stage == InstallStage.CONFLICT
    val dismissHandler = when (state.stage) {
        InstallStage.DONE -> onDismissDone
        InstallStage.ERROR -> onDismissError
        else -> onDismiss
    }

    ModalBottomSheet(
        onDismissRequest = dismissHandler,
        sheetState = sheetState,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = maxSheetHeight),
        ) {
            // Fixed header so the title and conflict badge never scroll away.
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = DcSpacing.screenPadding)
                    .padding(bottom = DcSpacing.sm),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    if (state.importKind == ImportKind.DRIVER_PACKAGE) "安装协议驱动包" else "安装设备包",
                    style = MaterialTheme.typography.titleLarge,
                )
                if (conflict) {
                    DcStatusChip(text = "发现已安装版本", color = MaterialTheme.colorScheme.error)
                }
            }

            // Bounded scrollable body.
            Column(
                modifier = Modifier
                    .weight(1f, fill = false)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = DcSpacing.screenPadding),
                verticalArrangement = Arrangement.spacedBy(DcSpacing.sm),
            ) {
                when (state.stage) {
                    InstallStage.READING -> {
                        Text("校验中…", style = MaterialTheme.typography.bodyMedium)
                        com.Fusion.Btremix.ui.components.DcSkeletonBlock(height = 20.dp)
                        com.Fusion.Btremix.ui.components.DcSkeletonBlock(height = 14.dp)
                    }
                    InstallStage.PREVIEW, InstallStage.CONFLICT -> {
                        if (state.importKind == ImportKind.DRIVER_PACKAGE) {
                            state.driverPreview?.let { preview ->
                                DriverPreviewContent(preview, conflict = conflict)
                            }
                        } else {
                            state.preview?.let { preview ->
                                PreviewContent(preview, conflict = conflict)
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
                Spacer(Modifier.height(DcSpacing.sm))
            }

            // Sticky bottom action bar so Install/Cancel never require scrolling.
            when (state.stage) {
                InstallStage.PREVIEW, InstallStage.CONFLICT -> {
                    DcDivider()
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .navigationBarsPadding()
                            .padding(horizontal = DcSpacing.screenPadding, vertical = DcSpacing.md),
                        horizontalArrangement = Arrangement.spacedBy(DcSpacing.sm),
                    ) {
                        OutlinedButton(
                            onClick = onDismiss,
                            shape = DcShapes.pill,
                            modifier = Modifier.weight(1f),
                        ) { Text("取消") }
                        Button(
                            onClick = if (conflict) onConfirmReplace else onConfirmInstall,
                            shape = DcShapes.pill,
                            modifier = Modifier.weight(1f),
                        ) { Text(if (conflict) "替换升级" else "安装") }
                    }
                }
                InstallStage.DONE -> {
                    DcDivider()
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .navigationBarsPadding()
                            .padding(horizontal = DcSpacing.screenPadding, vertical = DcSpacing.md),
                    ) {
                        Button(
                            onClick = onDismissDone,
                            shape = DcShapes.pill,
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text("完成") }
                    }
                }
                InstallStage.ERROR -> {
                    DcDivider()
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .navigationBarsPadding()
                            .padding(horizontal = DcSpacing.screenPadding, vertical = DcSpacing.md),
                    ) {
                        OutlinedButton(
                            onClick = onDismissError,
                            shape = DcShapes.pill,
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text("关闭") }
                    }
                }
                else -> Spacer(Modifier.navigationBarsPadding().height(DcSpacing.md))
            }
        }
    }
}

@Composable
private fun PreviewContent(preview: PackagePreviewUi, conflict: Boolean) {
    val hasMultipleDevices = preview.devices.size > 1 ||
        preview.devices.singleOrNull()?.definitionId != preview.packageId

    DcCard {
        Column(
            modifier = Modifier.animateContentSize(DcMotion.spatialIntSize),
            verticalArrangement = Arrangement.spacedBy(DcSpacing.xs),
        ) {
            Text(preview.displayName, style = MaterialTheme.typography.titleMedium)
            Text(
                "${preview.packageId} · v${preview.version}",
                style = DcType.mono,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            preview.author?.let { Text("作者 $it", style = MaterialTheme.typography.bodySmall) }
            preview.description?.let { ExpandableText(text = it, key = "pkg-desc:${preview.packageId}") }
            Text(
                "能力 ${preview.capabilities.size} · 匹配规则 ${preview.matcherCount} · 资源 ${preview.assetCount}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (preview.driverRefIds.isNotEmpty()) {
                CollapsibleTagList(
                    title = "驱动依赖",
                    items = preview.driverRefIds,
                    key = "pkg-refs:${preview.packageId}",
                )
            }
            if (!hasMultipleDevices && preview.devices.singleOrNull()?.hasOverlayScript == true) {
                DcStatusChip(text = "含覆盖脚本", color = MaterialTheme.colorScheme.secondary)
            }
            if (conflict) {
                Text(
                    "已安装 v${preview.existingVersion}，继续将替换现有版本",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }

    if (hasMultipleDevices) {
        CollapsibleDevicesCard(
            devices = preview.devices,
            key = "pkg-devices:${preview.packageId}",
        )
    }
}

@Composable
private fun DriverPreviewContent(preview: DriverPreviewUi, conflict: Boolean) {
    DcCard {
        Column(
            modifier = Modifier.animateContentSize(DcMotion.spatialIntSize),
            verticalArrangement = Arrangement.spacedBy(DcSpacing.xs),
        ) {
            Text(preview.displayName, style = MaterialTheme.typography.titleMedium)
            Text(
                "${preview.driverId} · v${preview.version}",
                style = DcType.mono,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            preview.author?.let { Text("作者 $it", style = MaterialTheme.typography.bodySmall) }
            preview.description?.let { ExpandableText(text = it, key = "drv-desc:${preview.driverId}") }
            Text(
                "SHA-256 ${preview.sha256Prefix} · ${preview.sizeBytes} B",
                style = DcType.mono,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (conflict) {
                Text(
                    "已安装 v${preview.existingVersion}，升级后将立即作用于引用此驱动的设备包",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
                if (preview.referencingPackageIds.isNotEmpty()) {
                    CollapsibleTagList(
                        title = "受影响设备包",
                        items = preview.referencingPackageIds,
                        key = "drv-refs:${preview.driverId}",
                    )
                }
            }
        }
    }
}

@Composable
private fun ExpandableText(text: String, key: String) {
    var expanded by rememberSaveable(key) { mutableStateOf(false) }
    var canExpand by remember(key, text) { mutableStateOf(false) }
    Column(modifier = Modifier.animateContentSize(DcMotion.spatialIntSize)) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            maxLines = if (expanded) Int.MAX_VALUE else 3,
            overflow = TextOverflow.Ellipsis,
            onTextLayout = { result ->
                if (!expanded && result.hasVisualOverflow) canExpand = true
            },
        )
        if (canExpand || expanded) {
            TextButton(
                onClick = { expanded = !expanded },
                contentPadding = PaddingValues(horizontal = 0.dp, vertical = 2.dp),
            ) {
                Text(if (expanded) "收起" else "展开全文", style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

@Composable
private fun CollapsibleTagList(title: String, items: List<String>, key: String) {
    if (items.size <= 3) {
        Text(
            "$title：${items.joinToString("、")}",
            style = DcType.mono,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        return
    }
    var expanded by rememberSaveable(key) { mutableStateOf(false) }
    Column(modifier = Modifier.animateContentSize(DcMotion.spatialIntSize)) {
        Text(
            text = if (expanded) {
                "$title（${items.size}）：${items.joinToString("、")}"
            } else {
                "$title（${items.size}）：${items.take(3).joinToString("、")} 等"
            },
            style = DcType.mono,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        TextButton(
            onClick = { expanded = !expanded },
            contentPadding = PaddingValues(horizontal = 0.dp, vertical = 2.dp),
        ) {
            Text(if (expanded) "收起" else "查看全部 ${items.size} 项", style = MaterialTheme.typography.labelMedium)
        }
    }
}

@Composable
private fun CollapsibleDevicesCard(devices: List<BundledDevicePreviewUi>, key: String) {
    var expanded by rememberSaveable(key) { mutableStateOf(false) }
    val chevronRotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = DcMotion.fastSpatial,
        label = "preview-devices-chevron",
    )
    val summary = remember(devices) {
        val head = devices.take(3).joinToString("、") { it.displayName }
        if (devices.size > 3) "$head 等 ${devices.size} 个配置" else head
    }

    DcCard(contentPadding = PaddingValues(0.dp)) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded }
                    .padding(horizontal = DcSpacing.md, vertical = DcSpacing.sm),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(DcSpacing.sm),
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        "包含的设备配置（${devices.size}）",
                        style = MaterialTheme.typography.titleSmall,
                    )
                    if (!expanded) {
                        Text(
                            summary,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Icon(
                    imageVector = Icons.Rounded.ExpandMore,
                    contentDescription = if (expanded) "收起" else "展开",
                    modifier = Modifier.graphicsLayer { rotationZ = chevronRotation },
                )
            }
            AnimatedVisibility(
                visible = expanded,
                enter = fadeIn(DcMotion.defaultEffects) + expandVertically(DcMotion.spatialIntSize),
                exit = fadeOut(DcMotion.defaultEffects) + shrinkVertically(DcMotion.spatialIntSize),
            ) {
                Column {
                    DcDivider()
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 220.dp),
                        contentPadding = PaddingValues(horizontal = DcSpacing.md, vertical = DcSpacing.xs),
                        verticalArrangement = Arrangement.spacedBy(DcSpacing.xs),
                    ) {
                        items(devices, key = { it.definitionId }) { device ->
                            Surface(
                                shape = MaterialTheme.shapes.small,
                                color = MaterialTheme.colorScheme.surfaceContainerHighest,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(
                                    modifier = Modifier.padding(horizontal = DcSpacing.sm, vertical = 6.dp),
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    Text(
                                        "${device.displayName} · ${device.matcherCount} 条规则",
                                        style = MaterialTheme.typography.bodySmall,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        listOfNotNull(device.definitionId, device.driverRefId).joinToString(" · "),
                                        style = DcType.mono,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    if (device.hasOverlayScript) {
                                        Text(
                                            "含覆盖脚本",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.secondary,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
