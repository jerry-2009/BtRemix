package com.Fusion.Btremix.ui.home

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.BluetoothConnected
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.HourglassTop
import androidx.compose.material.icons.rounded.Inventory2
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.Fusion.Btremix.core.activity.ActivityEntry
import com.Fusion.Btremix.core.activity.ActivityKind
import com.Fusion.Btremix.core.hook.ModuleStatusUi
import com.Fusion.Btremix.core.hook.api.ModuleStatus
import com.Fusion.Btremix.device.registry.DeviceEntry
import com.Fusion.Btremix.ui.components.DcCard
import com.Fusion.Btremix.ui.components.DcEmptyState
import com.Fusion.Btremix.ui.components.DcRefreshButton
import com.Fusion.Btremix.ui.components.DcSectionHeader
import com.Fusion.Btremix.ui.components.DcSkeletonBlock
import com.Fusion.Btremix.ui.components.DcStatTile
import com.Fusion.Btremix.ui.components.DcStatusDot
import com.Fusion.Btremix.ui.theme.DcMotion
import com.Fusion.Btremix.ui.theme.DcShapes
import com.Fusion.Btremix.ui.theme.DcSpacing
import com.Fusion.Btremix.ui.theme.DcType
import com.Fusion.Btremix.ui.theme.ExpressiveShapeKind
import com.Fusion.Btremix.ui.theme.rememberExpressiveMorphShape
import com.Fusion.Btremix.ui.theme.statusColors
import kotlinx.coroutines.delay
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Composable
fun HomeScreen(
    state: HomeUiState,
    onRefresh: () -> Unit,
    onQuickRestartScope: () -> Unit,
    onDexAdapt: () -> Unit,
    onOpenDiagnostics: () -> Unit,
    onOpenDevices: () -> Unit,
    onOpenDefinitions: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var menuOpen by remember { mutableStateOf(false) }
    val menuRotation by animateFloatAsState(
        targetValue = if (menuOpen) 90f else 0f,
        animationSpec = DcMotion.fastSpatial,
        label = "home-menu-rotation",
    )
    val connectedDevices = remember(state.devices) {
        state.devices.filter { it.connected }
    }

    Column(modifier.fillMaxWidth()) {
        HomeHeroHeader(
            moduleStatus = state.moduleStatus,
            menuOpen = menuOpen,
            menuRotation = menuRotation,
            onToggleMenu = { menuOpen = !menuOpen },
            onDismissMenu = { menuOpen = false },
            onRefresh = onRefresh,
            onQuickRestartScope = onQuickRestartScope,
            onDexAdapt = onDexAdapt,
        )

        AnimatedContent(
            targetState = state.loading,
            transitionSpec = {
                fadeIn(tween(260)) togetherWith fadeOut(tween(180))
            },
            label = "home-loading-transition",
        ) { loading ->
            if (loading) {
                HomeLoadingSkeleton()
            } else {
                LazyColumn(
                    contentPadding = PaddingValues(
                        start = DcSpacing.screenPadding,
                        end = DcSpacing.screenPadding,
                        top = DcSpacing.xs,
                        bottom = DcSpacing.contentBottomInset,
                    ),
                    verticalArrangement = Arrangement.spacedBy(DcSpacing.md),
                ) {
                    item(key = "hero-status") {
                        ExpressiveEntrance(index = 0) {
                            state.moduleStatus?.let { status ->
                                ModuleStatusHeroCard(
                                    status = status,
                                    onOpenDetail = onOpenDiagnostics,
                                )
                            }
                        }
                    }

                    item(key = "quick-actions") {
                        ExpressiveEntrance(index = 1) {
                            QuickActionsRow(
                                onQuickRestartScope = onQuickRestartScope,
                                onDexAdapt = onDexAdapt,
                            )
                        }
                    }

                    item(key = "bento-metrics") {
                        ExpressiveEntrance(index = 2) {
                            BentoMetricsRow(
                                activeSessions = state.activeSessions,
                                connectedDevices = state.connectedDevices,
                                installedPackages = state.installedPackages,
                                enabledPackages = state.enabledPackages,
                                onOpenDevices = onOpenDevices,
                                onOpenDefinitions = onOpenDefinitions,
                            )
                        }
                    }

                    item(key = "connected-banner") {
                        AnimatedVisibility(
                            visible = connectedDevices.isNotEmpty(),
                            enter = fadeIn(DcMotion.defaultEffects) + expandVertically(DcMotion.spatialIntSize),
                            exit = fadeOut(DcMotion.defaultEffects) + shrinkVertically(DcMotion.spatialIntSize),
                        ) {
                            ConnectedDevicesStrip(
                                devices = connectedDevices,
                                onOpenDevices = onOpenDevices,
                            )
                        }
                    }

                    item(key = "activity-header") {
                        ExpressiveEntrance(index = 3) {
                            DcSectionHeader(
                                title = "最近活动",
                                trailing = {
                                    ActivityCountPill(count = state.activities.size)
                                },
                            )
                        }
                    }

                    if (state.activities.isEmpty()) {
                        item(key = "activity-empty") {
                            ExpressiveEntrance(index = 4) {
                                DcEmptyState(
                                    title = "暂无活动",
                                    description = "连接设备或安装设备包后，这里会显示最近的操作记录",
                                )
                            }
                        }
                    } else {
                        itemsIndexed(
                            items = state.activities,
                            key = { _, entry -> entry.id },
                        ) { idx, entry ->
                            ExpressiveEntrance(index = (4 + idx).coerceAtMost(8)) {
                                ActivityRow(
                                    entry = entry,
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
            }
        }
    }
}

@Composable
private fun HomeHeroHeader(
    moduleStatus: ModuleStatusUi?,
    menuOpen: Boolean,
    menuRotation: Float,
    onToggleMenu: () -> Unit,
    onDismissMenu: () -> Unit,
    onRefresh: () -> Unit,
    onQuickRestartScope: () -> Unit,
    onDexAdapt: () -> Unit,
) {
    val statusColors = MaterialTheme.statusColors
    val isRunning = moduleStatus?.status == ModuleStatus.RUNNING
    val pillColor = when (moduleStatus?.status) {
        ModuleStatus.RUNNING -> statusColors.running
        ModuleStatus.WARNING -> statusColors.warning
        ModuleStatus.ERROR -> statusColors.error
        ModuleStatus.STOPPED, null -> statusColors.idle
    }
    val pillLabel = when (moduleStatus?.status) {
        ModuleStatus.RUNNING -> "运行中"
        ModuleStatus.WARNING -> "待处理"
        ModuleStatus.ERROR -> "异常"
        ModuleStatus.STOPPED -> "未激活"
        null -> "初始化"
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(
                start = DcSpacing.screenPadding,
                end = DcSpacing.screenPadding,
                top = DcSpacing.md,
                bottom = DcSpacing.sm,
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(DcSpacing.xs),
        ) {
            Text(
                "MelodyLink",
                style = MaterialTheme.typography.displaySmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Surface(
                shape = DcShapes.pill,
                color = pillColor.copy(alpha = 0.14f),
            ) {
                AnimatedContent(
                    targetState = pillLabel to isRunning,
                    transitionSpec = {
                        (fadeIn(DcMotion.defaultEffects) + scaleIn(initialScale = 0.9f)) togetherWith
                            (fadeOut(DcMotion.defaultEffects) + scaleOut(targetScale = 0.9f))
                    },
                    label = "home-header-status-pill",
                ) { (label, running) ->
                    DcStatusDot(
                        color = pillColor,
                        label = "首页 · $label",
                        pulsing = running,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                }
            }
        }

        Row(
            horizontalArrangement = Arrangement.spacedBy(DcSpacing.xs),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(
                shape = DcShapes.pill,
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
            ) {
                DcRefreshButton(onClick = onRefresh)
            }
            Box {
                FilledTonalIconButton(
                    onClick = onToggleMenu,
                    colors = IconButtonDefaults.filledTonalIconButtonColors(
                        containerColor = MaterialTheme.colorScheme.secondaryContainer,
                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    ),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.MoreHoriz,
                        contentDescription = "更多操作",
                        modifier = Modifier.graphicsLayer { rotationZ = menuRotation },
                    )
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = onDismissMenu) {
                    DropdownMenuItem(
                        text = { Text("刷新状态") },
                        leadingIcon = { Icon(Icons.Rounded.Bolt, contentDescription = null) },
                        onClick = { onDismissMenu(); onRefresh() },
                    )
                    DropdownMenuItem(
                        text = { Text("快速重启作用域") },
                        leadingIcon = { Icon(Icons.Rounded.RestartAlt, contentDescription = null) },
                        onClick = { onDismissMenu(); onQuickRestartScope() },
                    )
                    DropdownMenuItem(
                        text = { Text("Dex 适配") },
                        leadingIcon = { Icon(Icons.Rounded.AutoFixHigh, contentDescription = null) },
                        onClick = { onDismissMenu(); onDexAdapt() },
                    )
                }
            }
        }
    }
}

@Composable
private fun ModuleStatusHeroCard(
    status: ModuleStatusUi,
    onOpenDetail: () -> Unit,
) {
    val statusColors = MaterialTheme.statusColors
    val containerColor = when (status.status) {
        ModuleStatus.RUNNING -> MaterialTheme.colorScheme.primaryContainer
        ModuleStatus.WARNING -> MaterialTheme.colorScheme.tertiaryContainer
        ModuleStatus.ERROR -> MaterialTheme.colorScheme.errorContainer
        ModuleStatus.STOPPED -> MaterialTheme.colorScheme.surfaceContainerHigh
    }
    val contentColor = when (status.status) {
        ModuleStatus.RUNNING -> MaterialTheme.colorScheme.onPrimaryContainer
        ModuleStatus.WARNING -> MaterialTheme.colorScheme.onTertiaryContainer
        ModuleStatus.ERROR -> MaterialTheme.colorScheme.onErrorContainer
        ModuleStatus.STOPPED -> MaterialTheme.colorScheme.onSurface
    }
    val accentColor = when (status.status) {
        ModuleStatus.RUNNING -> MaterialTheme.colorScheme.primary
        ModuleStatus.WARNING -> statusColors.warning
        ModuleStatus.ERROR -> MaterialTheme.colorScheme.error
        ModuleStatus.STOPPED -> statusColors.idle
    }
    val emblemKind = when (status.status) {
        ModuleStatus.RUNNING -> ExpressiveShapeKind.SOFT_BURST
        ModuleStatus.WARNING -> ExpressiveShapeKind.CLOVER
        ModuleStatus.ERROR, ModuleStatus.STOPPED -> ExpressiveShapeKind.SQUIRCLE
    }
    val icon = when (status.status) {
        ModuleStatus.RUNNING -> Icons.Rounded.CheckCircle
        ModuleStatus.WARNING -> Icons.Rounded.HourglassTop
        ModuleStatus.ERROR -> Icons.Rounded.ErrorOutline
        ModuleStatus.STOPPED -> Icons.Rounded.RadioButtonUnchecked
    }

    val morphShape = rememberExpressiveMorphShape(emblemKind)
    val ambientAngleState = if (status.status == ModuleStatus.RUNNING) {
        val spinTransition = rememberInfiniteTransition(label = "hero-emblem-spin")
        spinTransition.animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 18_000, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "hero-emblem-angle",
        )
    } else {
        null
    }

    DcCard(
        onClick = onOpenDetail,
        containerColor = containerColor,
        contentPadding = PaddingValues(DcSpacing.lg),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(DcSpacing.md)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(DcSpacing.md),
            ) {
                Box(
                    modifier = Modifier.size(64.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .size(64.dp)
                            .graphicsLayer { rotationZ = ambientAngleState?.value ?: 0f }
                            .clip(morphShape)
                            .background(accentColor.copy(alpha = 0.22f)),
                    )
                    AnimatedContent(
                        targetState = icon,
                        transitionSpec = {
                            (scaleIn(DcMotion.bouncySpatial, initialScale = 0.5f) + fadeIn()) togetherWith
                                (scaleOut(targetScale = 0.5f) + fadeOut())
                        },
                        label = "hero-status-icon",
                    ) { targetIcon ->
                        Icon(
                            imageVector = targetIcon,
                            contentDescription = null,
                            tint = accentColor,
                            modifier = Modifier.size(30.dp),
                        )
                    }
                }

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    AnimatedContent(
                        targetState = status.title,
                        transitionSpec = { fadeIn(DcMotion.defaultEffects) togetherWith fadeOut(DcMotion.defaultEffects) },
                        label = "hero-status-title",
                    ) { title ->
                        Text(
                            title,
                            style = MaterialTheme.typography.titleLarge,
                            color = contentColor,
                        )
                    }
                    Text(
                        status.description,
                        style = MaterialTheme.typography.bodyMedium,
                        color = contentColor.copy(alpha = 0.8f),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(DcSpacing.xs),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    status.version?.let { version ->
                        Surface(
                            shape = DcShapes.pill,
                            color = contentColor.copy(alpha = 0.1f),
                        ) {
                            Text(
                                version,
                                style = DcType.mono,
                                color = contentColor,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            )
                        }
                    }
                    status.coverage?.let { coverage ->
                        Surface(
                            shape = DcShapes.pill,
                            color = contentColor.copy(alpha = 0.1f),
                        ) {
                            Text(
                                "锚点 $coverage",
                                style = MaterialTheme.typography.labelMedium,
                                color = contentColor,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            )
                        }
                    }
                }
                Button(
                    onClick = onOpenDetail,
                    shape = DcShapes.pill,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = accentColor,
                        contentColor = Color.White,
                    ),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                ) {
                    Text("查看诊断")
                }
            }
        }
    }
}

@Composable
private fun QuickActionsRow(
    onQuickRestartScope: () -> Unit,
    onDexAdapt: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(DcSpacing.gridGutter),
    ) {
        QuickActionPill(
            title = "重启作用域",
            subtitle = "重新加载宿主",
            icon = Icons.Rounded.RestartAlt,
            containerColor = MaterialTheme.colorScheme.secondaryContainer,
            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
            onClick = onQuickRestartScope,
            modifier = Modifier.weight(1f),
        )
        QuickActionPill(
            title = "Dex 适配",
            subtitle = "刷新锚点缓存",
            icon = Icons.Rounded.AutoFixHigh,
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            contentColor = MaterialTheme.colorScheme.onSurface,
            onClick = onDexAdapt,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun QuickActionPill(
    title: String,
    subtitle: String,
    icon: ImageVector,
    containerColor: Color,
    contentColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    DcCard(
        modifier = modifier,
        onClick = onClick,
        containerColor = containerColor,
        contentPadding = PaddingValues(horizontal = DcSpacing.md, vertical = 12.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(DcSpacing.sm),
        ) {
            Box(
                Modifier
                    .size(36.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(contentColor.copy(alpha = 0.12f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(icon, contentDescription = null, tint = contentColor, modifier = Modifier.size(20.dp))
            }
            Column(Modifier.weight(1f)) {
                Text(
                    title,
                    style = MaterialTheme.typography.titleSmall,
                    color = contentColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = contentColor.copy(alpha = 0.72f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun BentoMetricsRow(
    activeSessions: Int,
    connectedDevices: Int,
    installedPackages: Int,
    enabledPackages: Int,
    onOpenDevices: () -> Unit,
    onOpenDefinitions: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(DcSpacing.gridGutter),
    ) {
        DcStatTile(
            value = activeSessions.toString(),
            label = "活跃会话",
            supportingText = "实时控制",
            icon = Icons.Rounded.Bolt,
            containerColor = MaterialTheme.colorScheme.primaryContainer,
            onClick = onOpenDevices,
            modifier = Modifier.weight(1f),
        )
        DcStatTile(
            value = connectedDevices.toString(),
            label = "已连接设备",
            supportingText = "蓝牙在线",
            icon = Icons.Rounded.BluetoothConnected,
            containerColor = MaterialTheme.colorScheme.secondaryContainer,
            onClick = onOpenDevices,
            modifier = Modifier.weight(1f),
        )
        DcStatTile(
            value = installedPackages.toString(),
            label = "已安装包",
            supportingText = "$enabledPackages 已启用",
            icon = Icons.Rounded.Extension,
            containerColor = MaterialTheme.colorScheme.tertiaryContainer,
            onClick = onOpenDefinitions,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun ConnectedDevicesStrip(
    devices: List<DeviceEntry>,
    onOpenDevices: () -> Unit,
) {
    val label = remember(devices) {
        devices.joinToString(" · ") { it.name ?: it.packageDisplayName }
    }
    DcCard(
        onClick = onOpenDevices,
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentPadding = PaddingValues(horizontal = DcSpacing.md, vertical = 12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(DcSpacing.sm),
        ) {
            DcStatusDot(
                color = MaterialTheme.statusColors.running,
                pulsing = true,
            )
            Column(Modifier.weight(1f)) {
                Text(
                    "当前在线设备（${devices.size}）",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.statusColors.running,
                )
                Text(
                    label,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Icon(
                Icons.Rounded.ChevronRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun ActivityCountPill(count: Int) {
    Surface(
        shape = DcShapes.pill,
        color = MaterialTheme.colorScheme.secondaryContainer,
    ) {
        AnimatedContent(
            targetState = count,
            transitionSpec = { fadeIn(DcMotion.defaultEffects) togetherWith fadeOut(DcMotion.defaultEffects) },
            label = "activity-count",
        ) { value ->
            Text(
                "$value 条",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp),
            )
        }
    }
}

@Composable
private fun ActivityRow(
    entry: ActivityEntry,
    modifier: Modifier = Modifier,
) {
    var expanded by rememberSaveable(entry.id) { mutableStateOf(false) }
    val statusColors = MaterialTheme.statusColors
    val accent = when (entry.kind) {
        ActivityKind.ERROR -> statusColors.error
        ActivityKind.CONNECTION -> statusColors.running
        ActivityKind.PACKAGE, ActivityKind.HOOK -> MaterialTheme.colorScheme.primary
        ActivityKind.GATT -> MaterialTheme.colorScheme.secondary
        ActivityKind.NOTIFICATION -> statusColors.idle
    }
    val icon = when (entry.kind) {
        ActivityKind.ERROR -> Icons.Rounded.ErrorOutline
        ActivityKind.CONNECTION -> Icons.Rounded.Link
        ActivityKind.PACKAGE -> Icons.Rounded.Inventory2
        ActivityKind.HOOK -> Icons.Rounded.Tune
        ActivityKind.GATT -> Icons.Rounded.BluetoothConnected
        ActivityKind.NOTIFICATION -> Icons.Rounded.Notifications
    }
    val detail = entry.deviceLabel ?: entry.detail

    DcCard(
        modifier = modifier.animateContentSize(DcMotion.spatialIntSize),
        onClick = if (detail != null) { { expanded = !expanded } } else null,
        contentPadding = PaddingValues(horizontal = DcSpacing.md, vertical = 12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(DcSpacing.sm),
        ) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(accent.copy(alpha = 0.14f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(icon, contentDescription = null, tint = accent, modifier = Modifier.size(20.dp))
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(DcSpacing.xs),
                ) {
                    if (entry.kind == ActivityKind.CONNECTION) {
                        DcStatusDot(color = accent, pulsing = false)
                    }
                    Text(
                        entry.title,
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = if (expanded) Int.MAX_VALUE else 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (detail != null) {
                    Text(
                        detail,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = if (expanded) Int.MAX_VALUE else 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Text(
                TIME_FORMAT.format(entry.timestamp.atZone(ZoneId.systemDefault())),
                style = DcType.mono,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun HomeLoadingSkeleton() {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = DcSpacing.screenPadding, vertical = DcSpacing.xs),
        verticalArrangement = Arrangement.spacedBy(DcSpacing.md),
    ) {
        DcCard(contentPadding = PaddingValues(DcSpacing.lg)) {
            Column(verticalArrangement = Arrangement.spacedBy(DcSpacing.md)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(DcSpacing.md),
                ) {
                    DcSkeletonBlock(modifier = Modifier.size(64.dp), height = 64.dp)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(DcSpacing.sm)) {
                        DcSkeletonBlock(modifier = Modifier.fillMaxWidth(0.55f), height = 22.dp)
                        DcSkeletonBlock(height = 14.dp)
                    }
                }
                DcSkeletonBlock(height = 36.dp)
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(DcSpacing.gridGutter)) {
            DcCard(modifier = Modifier.weight(1f)) { DcSkeletonBlock(height = 36.dp) }
            DcCard(modifier = Modifier.weight(1f)) { DcSkeletonBlock(height = 36.dp) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(DcSpacing.gridGutter)) {
            repeat(3) {
                DcCard(modifier = Modifier.weight(1f)) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(DcSpacing.xs),
                    ) {
                        DcSkeletonBlock(modifier = Modifier.width(32.dp), height = 32.dp)
                        DcSkeletonBlock(modifier = Modifier.fillMaxWidth(0.6f), height = 24.dp)
                        DcSkeletonBlock(height = 12.dp)
                    }
                }
            }
        }
        Spacer(Modifier.height(DcSpacing.sm))
        DcSkeletonBlock(modifier = Modifier.width(96.dp), height = 18.dp)
        DcCard { DcSkeletonBlock(height = 38.dp) }
    }
}

/**
 * Staggered expressive entrance: each block rises smoothly into place once per composition.
 */
@Composable
private fun ExpressiveEntrance(
    index: Int,
    content: @Composable () -> Unit,
) {
    var visible by rememberSaveable(index) { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (!visible) {
            delay(index * 45L)
            visible = true
        }
    }
    val offsetPx = with(LocalDensity.current) { 20.dp.toPx() }
    val alphaState = animateFloatAsState(
        targetValue = if (visible) 1f else 0f,
        animationSpec = DcMotion.defaultEffects,
        label = "entrance-alpha-$index",
    )
    val translationYState = animateFloatAsState(
        targetValue = if (visible) 0f else offsetPx,
        animationSpec = DcMotion.defaultSpatial,
        label = "entrance-y-$index",
    )
    Box(
        modifier = Modifier.graphicsLayer {
            alpha = alphaState.value
            translationY = translationYState.value
        },
    ) {
        content()
    }
}

private val TIME_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")
