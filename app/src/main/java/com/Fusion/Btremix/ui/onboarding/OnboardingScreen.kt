package com.Fusion.Btremix.ui.onboarding

import android.content.Intent
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.Fusion.Btremix.core.hook.ModuleStatusUi
import com.Fusion.Btremix.core.hook.ScopeRestarter
import com.Fusion.Btremix.core.hook.api.ModuleStatus
import com.Fusion.Btremix.core.permissions.BatteryOptimizationHelper
import com.Fusion.Btremix.core.settings.AppSettings
import com.Fusion.Btremix.ui.components.*
import com.Fusion.Btremix.ui.settings.ConnectionSettingsGroup
import com.Fusion.Btremix.ui.settings.RuntimeSettingsGroup
import com.Fusion.Btremix.ui.settings.SettingsViewModel
import com.Fusion.Btremix.ui.theme.*
import kotlinx.coroutines.delay

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun OnboardingScreen(
    wizard: OnboardingViewModel,
    controls: SettingsViewModel,
    settings: AppSettings,
    onRepo: () -> Unit,
    onDiagnostics: () -> Unit,
    onFinish: () -> Unit,
) {
    val context = LocalContext.current
    val step by wizard.currentStep.collectAsState()
    val btSettingsOpened by wizard.bluetoothSettingsOpened.collectAsState()
    val module by controls.moduleStatus.collectAsState()
    val keepAlive by controls.keepAliveStatus.collectAsState()
    val packages by wizard.packages.collectAsState()
    val drivers by wizard.drivers.collectAsState()
    val active = module.status == ModuleStatus.RUNNING ||
        (module.status == ModuleStatus.WARNING && module.coverage != null)

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { wizard.refresh() }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        wizard.refresh()
        if (!wizard.bluetoothGranted) {
            Toast.makeText(context, "未获得蓝牙权限，可在应用详情中授权", Toast.LENGTH_SHORT).show()
        }
    }
    val autoPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        wizard.refresh()
        controls.onAutoSessionPermissionResult(wizard.bluetoothGranted)
    }
    val requested by controls.autoSessionPermissionRequest.collectAsState()
    val denied by controls.autoSessionPermissionDenied.collectAsState()
    LaunchedEffect(requested) {
        if (requested) {
            controls.consumeAutoSessionPermissionRequest()
            autoPermission.launch(controls.requiredPermissions())
        }
    }
    LaunchedEffect(denied) {
        if (denied) {
            controls.consumeAutoSessionPermissionDenied()
            Toast.makeText(context, "需要蓝牙权限才能自动建立会话", Toast.LENGTH_SHORT).show()
        }
    }

    val back = { if (!step.canGoBack) onFinish() else wizard.goTo(step.previous()) }
    BackHandler(onBack = back)
    Column(Modifier.fillMaxSize().navigationBarsPadding().padding(horizontal = DcSpacing.screenPadding)) {
        StepHeader(step, wizard::goTo, onFinish)
        AnimatedContent(
            targetState = step,
            modifier = Modifier.weight(1f).fillMaxWidth(),
            transitionSpec = {
                val forward = targetState.ordinal > initialState.ordinal
                val enter = slideInHorizontally(
                    tween(DcMotion.PAGE_TRANSITION_MS, easing = DcMotion.fastOutSlowIn),
                ) { if (forward) it / 5 else -it / 5 } +
                    fadeIn(tween(DcMotion.PAGE_TRANSITION_MS, easing = DcMotion.fastOutSlowIn)) +
                    scaleIn(
                        initialScale = 0.97f,
                        animationSpec = tween(DcMotion.PAGE_TRANSITION_MS, easing = DcMotion.fastOutSlowIn),
                    )
                val exit = slideOutHorizontally(
                    tween(240, easing = DcMotion.fastOutSlowIn),
                ) { if (forward) -it / 5 else it / 5 } +
                    fadeOut(tween(180, easing = DcMotion.fastOutSlowIn)) +
                    scaleOut(
                        targetScale = 0.97f,
                        animationSpec = tween(240, easing = DcMotion.fastOutSlowIn),
                    )
                enter togetherWith exit
            },
            label = "onboarding-step-content",
        ) { currentStep ->
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(vertical = DcSpacing.sm),
                verticalArrangement = Arrangement.spacedBy(DcSpacing.md),
            ) {
                when (currentStep) {
                    OnboardingStep.WELCOME -> Welcome(module, active, keepAlive.bound, wizard::refresh, onDiagnostics)
                    OnboardingStep.PERMISSIONS -> Permissions(wizard) { permission.launch(controls.requiredPermissions()) }
                    OnboardingStep.PACKAGES -> {
                        OnboardingEntrance(0) {
                            Text(
                                "在线包仓库会根据已配对的耳机推荐设备包，并自动安装缺失的驱动。",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        OnboardingEntrance(1) {
                            SetupCard("已安装 ${packages.size} 个设备包 · ${drivers.size} 个驱动") {
                                val names = packages.map { it.devicePackage.displayName } + drivers.map { it.displayName }
                                AnimatedVisibility(
                                    visible = names.isNotEmpty(),
                                    enter = fadeIn(DcMotion.defaultEffects) + expandVertically(DcMotion.spatialIntSize),
                                    exit = fadeOut(DcMotion.defaultEffects) + shrinkVertically(DcMotion.spatialIntSize),
                                ) {
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(DcSpacing.xs),
                                        verticalArrangement = Arrangement.spacedBy(DcSpacing.xs),
                                    ) {
                                        names.take(6).forEach { DcStatusChip(it, MaterialTheme.colorScheme.primary) }
                                    }
                                }
                                Button(onClick = onRepo, shape = DcShapes.pill) { Text("打开在线包仓库") }
                            }
                        }
                        OnboardingEntrance(2) {
                            Text(
                                "已有离线包？可在「定义」页顶部导入 .dcpkg 或 .drpkg 文件。",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    OnboardingStep.SETTINGS -> CommonSettings(settings, controls)
                    OnboardingStep.CACHE -> Cache(
                        wizard,
                        evaluateReadiness(
                            active, wizard.bluetoothGranted, wizard.ignoringBattery,
                            packages.size, settings.autoSessionOnBluetoothConnect,
                        ),
                    )
                    OnboardingStep.BLUETOOTH_REFRESH -> BluetoothRefreshStep(
                        opened = btSettingsOpened,
                        onOpenBluetoothSettings = {
                            wizard.markBluetoothSettingsOpened()
                            runCatching { context.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) }
                                .onFailure { Toast.makeText(context, "请手动打开系统蓝牙设置", Toast.LENGTH_SHORT).show() }
                        },
                    )
                }
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(vertical = DcSpacing.sm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AnimatedVisibility(
                visible = step.canGoBack,
                enter = fadeIn(DcMotion.defaultEffects) + expandHorizontally(),
                exit = fadeOut(DcMotion.defaultEffects) + shrinkHorizontally(),
            ) {
                TextButton(onClick = back) { Text("上一步") }
            }
            Spacer(Modifier.weight(1f))
            Button(
                onClick = { if (step.isLast) onFinish() else wizard.goTo(step.next()) },
                shape = DcShapes.pill,
                modifier = Modifier.animateContentSize(DcMotion.spatialIntSize),
            ) {
                val label = when {
                    step == OnboardingStep.WELCOME -> "开始配置"
                    step.isLast -> "完成并进入首页"
                    else -> "下一步"
                }
                AnimatedContent(
                    targetState = label,
                    transitionSpec = {
                        (fadeIn(tween(180)) + scaleIn(initialScale = 0.92f)) togetherWith
                            (fadeOut(tween(120)) + scaleOut(targetScale = 0.92f))
                    },
                    label = "onboarding-primary-label",
                ) { text ->
                    Text(text)
                }
            }
        }
    }
}

@Composable
private fun StepHeader(step: OnboardingStep, goTo: (OnboardingStep) -> Unit, skip: () -> Unit) {
    Row(Modifier.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Surface(shape = DcShapes.pill, color = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)) {
            Row(
                Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("步骤 ", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                AnimatedContent(
                    targetState = step.ordinal + 1,
                    transitionSpec = {
                        val up = targetState > initialState
                        (slideInVertically(DcMotion.spatialIntOffset) { if (up) it else -it } + fadeIn(DcMotion.defaultEffects)) togetherWith
                            (slideOutVertically(DcMotion.spatialIntOffset) { if (up) -it else it } + fadeOut(DcMotion.defaultEffects))
                    },
                    label = "onboarding-step-number",
                ) { num ->
                    Text("$num", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                }
                Text(
                    " / ${OnboardingStep.entries.size}",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
        AnimatedContent(
            targetState = step,
            modifier = Modifier.weight(1f).padding(start = DcSpacing.sm),
            transitionSpec = {
                val forward = targetState.ordinal > initialState.ordinal
                (slideInHorizontally(tween(220, easing = DcMotion.fastOutSlowIn)) { if (forward) it / 4 else -it / 4 } +
                    fadeIn(tween(200))) togetherWith
                    (slideOutHorizontally(tween(160, easing = DcMotion.fastOutSlowIn)) { if (forward) -it / 4 else it / 4 } +
                        fadeOut(tween(120)))
            },
            label = "onboarding-step-title",
        ) { target ->
            Text(target.title, style = MaterialTheme.typography.titleMedium, maxLines = 1)
        }
        AnimatedVisibility(
            visible = !step.isLast,
            enter = fadeIn(DcMotion.defaultEffects) + scaleIn(initialScale = 0.9f),
            exit = fadeOut(DcMotion.defaultEffects) + scaleOut(targetScale = 0.9f),
        ) {
            TextButton(onClick = skip) { Text("跳过") }
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(DcSpacing.xs)) {
        OnboardingStep.entries.forEach { target ->
            val color by animateColorAsState(
                if (target <= step) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
                animationSpec = DcMotion.colorEffects,
                label = "step-progress-${target.name}",
            )
            val barHeight by animateDpAsState(
                targetValue = if (target == step) 7.dp else 5.dp,
                animationSpec = DcMotion.fastSpatialDp,
                label = "step-progress-height-${target.name}",
            )
            Box(
                Modifier
                    .weight(1f)
                    .height(32.dp)
                    .semantics { contentDescription = target.title }
                    .clickable { goTo(target) },
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(barHeight)
                        .background(color, DcShapes.pill),
                )
            }
        }
    }
}

@Composable
private fun OnboardingEntrance(index: Int, content: @Composable () -> Unit) {
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(index * 45L)
        visible = true
    }
    val offsetPx = with(LocalDensity.current) { 14.dp.toPx() }
    val alpha by animateFloatAsState(
        targetValue = if (visible) 1f else 0f,
        animationSpec = DcMotion.defaultEffects,
        label = "onboarding-entrance-alpha-$index",
    )
    val translationY by animateFloatAsState(
        targetValue = if (visible) 0f else offsetPx,
        animationSpec = DcMotion.defaultSpatial,
        label = "onboarding-entrance-y-$index",
    )
    Box(
        Modifier.graphicsLayer {
            this.alpha = alpha
            this.translationY = translationY
        },
    ) {
        content()
    }
}

@Composable
private fun SetupCard(
    title: String,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    DcCard(modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.animateContentSize(DcMotion.spatialIntSize),
            verticalArrangement = Arrangement.spacedBy(DcSpacing.sm),
        ) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            content()
        }
    }
}

@Composable
private fun Welcome(module: ModuleStatusUi, active: Boolean, bound: Boolean, refresh: () -> Unit, diagnostics: () -> Unit) {
    OnboardingEntrance(0) {
        DcCard(Modifier.fillMaxWidth(), containerColor = MaterialTheme.colorScheme.primaryContainer) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(DcSpacing.md),
            ) {
                val shape = rememberExpressiveMorphShape(if (active) ExpressiveShapeKind.SOFT_BURST else ExpressiveShapeKind.CLOVER)
                val rotation by rememberInfiniteTransition(label = "welcome-emblem-spin").animateFloat(
                    initialValue = 0f,
                    targetValue = 360f,
                    animationSpec = infiniteRepeatable(
                        animation = tween(durationMillis = 18_000, easing = LinearEasing),
                        repeatMode = RepeatMode.Restart,
                    ),
                    label = "welcome-emblem-angle",
                )
                Box(Modifier.size(64.dp), contentAlignment = Alignment.Center) {
                    Box(
                        Modifier
                            .size(64.dp)
                            .graphicsLayer { rotationZ = rotation }
                            .clip(shape)
                            .background(MaterialTheme.colorScheme.primary),
                    )
                    AnimatedContent(
                        targetState = active,
                        transitionSpec = {
                            (scaleIn(DcMotion.bouncySpatial, initialScale = 0.6f) + fadeIn()) togetherWith
                                (scaleOut(targetScale = 0.6f) + fadeOut())
                        },
                        label = "welcome-emblem-icon",
                    ) { isActive ->
                        Icon(
                            imageVector = if (isActive) Icons.Rounded.CheckCircle else Icons.Rounded.Headphones,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimary,
                            modifier = Modifier.size(30.dp),
                        )
                    }
                }
                Text(
                    "欢迎使用\nMelodyLinkNeo",
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                )
            }
        }
    }
    OnboardingEntrance(1) {
        SetupCard("LSPosed · ${module.title}") {
            Text(
                module.description,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text("锚点覆盖率 ${module.coverage ?: "暂无报告"}", style = DcType.mono)
            ReadyDot(bound, if (bound) "蓝牙保活已绑定" else "蓝牙保活未绑定")
            Row(horizontalArrangement = Arrangement.spacedBy(DcSpacing.xs)) {
                FilledTonalButton(onClick = refresh, shape = DcShapes.pill) { Text("刷新检测") }
                TextButton(onClick = diagnostics) { Text("查看诊断") }
            }
        }
    }
    OnboardingEntrance(2) {
        Column(verticalArrangement = Arrangement.spacedBy(DcSpacing.sm)) {
            Text(
                "请在 LSPosed 中启用模块并勾选以下推荐作用域。暂未激活也可继续配置。",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            DcListGroup {
                ScopeRestarter.targets.forEachIndexed { index, target ->
                    if (index > 0) DcDivider()
                    DcListItem(
                        target.title,
                        subtitle = listOfNotNull(target.packageName, target.purpose, target.warning).joinToString("\n"),
                    )
                }
            }
        }
    }
}

@Composable
private fun ReadyDot(ready: Boolean, label: String) {
    DcStatusDot(if (ready) MaterialTheme.statusColors.running else MaterialTheme.statusColors.idle, label = label)
}

@Composable
private fun Permissions(wizard: OnboardingViewModel, request: () -> Unit) {
    val context = LocalContext.current
    OnboardingEntrance(0) {
        SetupCard("蓝牙扫描与连接") {
            Text(
                "授权后可发现耳机，并在下一步根据已配对设备推荐设备包。",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            AnimatedContent(
                targetState = wizard.bluetoothGranted,
                transitionSpec = {
                    (fadeIn(DcMotion.defaultEffects) + scaleIn(initialScale = 0.92f)) togetherWith
                        (fadeOut(DcMotion.defaultEffects) + scaleOut(targetScale = 0.92f))
                },
                label = "bt-permission-state",
            ) { granted ->
                if (granted) ReadyDot(true, "已授权")
                else Button(onClick = request, shape = DcShapes.pill) { Text("授予蓝牙权限") }
            }
        }
    }
    OnboardingEntrance(1) {
        SetupCard("忽略电池优化") {
            Text(
                "减少系统在后台中断耳机会话的情况。",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            AnimatedContent(
                targetState = wizard.ignoringBattery,
                transitionSpec = {
                    (fadeIn(DcMotion.defaultEffects) + scaleIn(initialScale = 0.92f)) togetherWith
                        (fadeOut(DcMotion.defaultEffects) + scaleOut(targetScale = 0.92f))
                },
                label = "battery-opt-state",
            ) { ignored ->
                if (ignored) ReadyDot(true, "已忽略")
                else FilledTonalButton(
                    onClick = { BatteryOptimizationHelper.openBatteryOptimizationSettings(context) },
                    shape = DcShapes.pill,
                ) {
                    Text("打开电池优化设置")
                }
            }
        }
    }
    OnboardingEntrance(2) {
        SetupCard("系统自启动与后台权限（可选）") {
            Text(
                "如需在重启后恢复服务，请在系统中允许自启动和后台运行。",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            TextButton(onClick = { BatteryOptimizationHelper.openAppDetails(context) }) { Text("打开应用详情") }
        }
    }
}

@Composable
private fun CommonSettings(settings: AppSettings, controls: SettingsViewModel) {
    OnboardingEntrance(0) {
        Text(
            "更改会立即保存，之后可在「设置」中调整。",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    OnboardingEntrance(1) {
        Column(verticalArrangement = Arrangement.spacedBy(DcSpacing.sm)) {
            Text("连接与提醒", style = MaterialTheme.typography.titleMedium)
            ConnectionSettingsGroup(
                settings = settings,
                onAutoSessionOnBluetoothConnect = controls::setAutoSessionOnBluetoothConnect,
                onFluidCloudCapsule = controls::setFluidCloudCapsule,
                onMelodyConnectedPopup = controls::setMelodyConnectedPopup,
            )
        }
    }
    OnboardingEntrance(2) {
        Column(verticalArrangement = Arrangement.spacedBy(DcSpacing.sm)) {
            Text("运行与启动", style = MaterialTheme.typography.titleMedium)
            RuntimeSettingsGroup(
                settings = settings,
                onBackgroundRun = controls::setBackgroundRun,
                onStartOnBoot = controls::setStartOnBoot,
                onExcludeFromRecents = controls::setExcludeFromRecents,
            )
        }
    }
}

@Composable
private fun Cache(wizard: OnboardingViewModel, items: List<ReadinessItem>) {
    val context = LocalContext.current
    OnboardingEntrance(0) {
        SetupCard("配置摘要 · ${items.count { it.ready }} / ${items.size} 项就绪") {
            items.forEach { ReadyDot(it.ready, "${it.title} · ${if (it.ready) "已就绪" else "未就绪"}") }
        }
    }
    OnboardingEntrance(1) {
        SetupCard("重启作用域刷新缓存（推荐，需 Root）") {
            Text(
                "重新加载无线耳机、无线设置与设备服务以刷新配置缓存。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            AnimatedVisibility(
                visible = wizard.cacheRefreshed,
                enter = fadeIn(DcMotion.defaultEffects) + expandVertically(DcMotion.spatialIntSize),
                exit = fadeOut(DcMotion.defaultEffects) + shrinkVertically(DcMotion.spatialIntSize),
            ) {
                DcStatusChip("已刷新", MaterialTheme.statusColors.running)
            }
            Button(onClick = { wizard.showRestart = true }, shape = DcShapes.pill) {
                Icon(Icons.Rounded.RestartAlt, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.size(6.dp))
                Text("选择并重启作用域")
            }
        }
    }
    OnboardingEntrance(2) {
        SetupCard("Dex 适配（清除锚点缓存）") {
            Text(
                "仅在系统更新 Melody 后锚点异常时使用，一般首次配置无需点击。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            TextButton(onClick = {
                wizard.rescan()
                Toast.makeText(context, "已请求重新扫描锚点", Toast.LENGTH_SHORT).show()
            }) { Text("清除锚点缓存") }
        }
    }
}

@Composable
private fun BluetoothRefreshStep(
    opened: Boolean,
    onOpenBluetoothSettings: () -> Unit,
) {
    OnboardingEntrance(0) {
        DcCard(Modifier.fillMaxWidth(), containerColor = MaterialTheme.colorScheme.primaryContainer) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(DcSpacing.md),
            ) {
                Box(
                    Modifier
                        .size(56.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Bluetooth,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier.size(28.dp),
                    )
                }
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        "最后一步：开关蓝牙",
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                    Text(
                        "关闭再打开一次系统蓝牙，刷新设备缓存",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.85f),
                    )
                }
            }
        }
    }
    OnboardingEntrance(1) {
        SetupCard("操作步骤") {
            BluetoothInstructionRow(number = "1", text = "点击下方按钮打开「系统蓝牙设置」")
            BluetoothInstructionRow(number = "2", text = "先关闭系统蓝牙开关，等待约 2~3 秒")
            BluetoothInstructionRow(number = "3", text = "再重新打开系统蓝牙并连接耳机，刷新系统面板缓存")
            AnimatedVisibility(
                visible = opened,
                enter = fadeIn(DcMotion.defaultEffects) + expandVertically(DcMotion.spatialIntSize),
                exit = fadeOut(DcMotion.defaultEffects) + shrinkVertically(DcMotion.spatialIntSize),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(DcSpacing.xs),
                ) {
                    DcStatusChip("已前往蓝牙设置", MaterialTheme.statusColors.running)
                    Text(
                        "完成开关后即可点击右下角进入首页",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Button(
                onClick = onOpenBluetoothSettings,
                shape = DcShapes.pill,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.Rounded.Bluetooth, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.size(8.dp))
                Text("打开系统蓝牙设置")
            }
        }
    }
    OnboardingEntrance(2) {
        DcCard(Modifier.fillMaxWidth()) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(DcSpacing.sm),
                verticalAlignment = Alignment.Top,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Info,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(top = 2.dp).size(20.dp),
                )
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("补充提示", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "若此前首次在 LSPosed 中勾选了系统蓝牙作用域，完成引导后建议重启手机一次以完全生效。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun BluetoothInstructionRow(number: String, text: String) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(DcSpacing.sm),
    ) {
        Box(
            Modifier
                .size(26.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.secondaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                number,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
            )
        }
        Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
    }
}
