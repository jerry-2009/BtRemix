package com.Fusion.Btremix.ui.settings

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.MenuBook
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.BluetoothAudio
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.MonitorHeart
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.Fusion.Btremix.core.hook.ModuleStatusUi
import com.Fusion.Btremix.core.hook.api.ModuleStatus
import com.Fusion.Btremix.ui.components.DcBottomContentInset
import com.Fusion.Btremix.ui.components.DcCard
import com.Fusion.Btremix.ui.components.DcDivider
import com.Fusion.Btremix.ui.components.DcListGroup
import com.Fusion.Btremix.ui.components.DcListItem
import com.Fusion.Btremix.ui.components.DcMonoRow
import com.Fusion.Btremix.ui.components.DcSectionHeader
import com.Fusion.Btremix.ui.components.DcStatusDot
import com.Fusion.Btremix.ui.components.DcTopBar
import com.Fusion.Btremix.ui.theme.DcMotion
import com.Fusion.Btremix.ui.theme.DcShapes
import com.Fusion.Btremix.ui.theme.DcSpacing
import com.Fusion.Btremix.ui.theme.DcType
import com.Fusion.Btremix.ui.theme.ExpressiveShapeKind
import com.Fusion.Btremix.ui.theme.rememberExpressiveMorphShape
import com.Fusion.Btremix.ui.theme.statusColors
import kotlinx.coroutines.delay

private const val REPO_URL = "https://github.com/jerry-2009/BtRemix"
private const val SOP_URL = "https://github.com/jerry-2009/BtRemix/blob/master/doc/AI_DEVICE_ADAPTATION_SOP.md"
private const val ISSUES_URL = "https://github.com/jerry-2009/BtRemix/issues"
private const val NOTICES_URL = "https://github.com/jerry-2009/BtRemix/blob/master/THIRD_PARTY_NOTICES.md"

private val EMBLEM_CYCLE = listOf(
    ExpressiveShapeKind.SOFT_BURST,
    ExpressiveShapeKind.COOKIE,
    ExpressiveShapeKind.CLOVER,
    ExpressiveShapeKind.SQUIRCLE,
)

private data class OpenSourceCredit(
    val name: String,
    val description: String,
    val url: String,
)

private val OPEN_SOURCE_CREDITS = listOf(
    OpenSourceCredit(
        name = "Jetpack Compose & Material 3",
        description = "声明式 UI 与 Material 3 Expressive 体系",
        url = "https://developer.android.com/compose",
    ),
    OpenSourceCredit(
        name = "QuickJS",
        description = "轻量级嵌入式 JavaScript 协议沙箱引擎",
        url = "https://bellard.org/quickjs/",
    ),
    OpenSourceCredit(
        name = "libxposed API",
        description = "现代 Xposed 模块接口规范",
        url = "https://github.com/libxposed/api",
    ),
    OpenSourceCredit(
        name = "DexKit",
        description = "高性能 DEX 字节码解析与动态锚点定位",
        url = "https://github.com/LuckyPray/DexKit",
    ),
    OpenSourceCredit(
        name = "Liquid-Glass-Android",
        description = "底部折射液态玻璃导航栏组件",
        url = "https://github.com/QWEA0/Liquid-Glass-Android",
    ),
    OpenSourceCredit(
        name = "COUI KMP",
        description = "系统风格半屏设备面板界面组件",
        url = "https://github.com/suqi8/coui-kmp",
    ),
    OpenSourceCredit(
        name = "HyperEars",
        description = "多款蓝牙耳机私有协议、状态机与型号画像参考 (silverpoetry · GPL-3.0)",
        url = "https://github.com/silverpoetry/HyperEars",
    ),
    OpenSourceCredit(
        name = "第三方开源声明与协议来源",
        description = "查看完整上游协议署名、修改说明与开源许可 (THIRD_PARTY_NOTICES.md)",
        url = NOTICES_URL,
    ),
)

@Composable
fun AboutScreen(
    versionName: String,
    versionCode: Int,
    applicationId: String,
    buildType: String,
    moduleStatus: ModuleStatusUi?,
    installedPackageCount: Int,
    installedDriverCount: Int,
    onOpenRepo: () -> Unit,
    onOpenDiagnostics: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val primaryAbi = remember { Build.SUPPORTED_ABIS.firstOrNull() ?: "unknown" }
    val deviceModel = remember { "${Build.MANUFACTURER} ${Build.MODEL}" }
    val androidVersion = remember { "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})" }
    val resourceSummary = "$installedPackageCount 设备包 · $installedDriverCount 驱动"

    val copySummary: () -> Unit = {
        val statusText = moduleStatus?.let { status ->
            status.title + (status.coverage?.let { " ($it)" } ?: "")
        } ?: "未知"
        val summary = buildString {
            appendLine("MelodyLinkNeo (BtRemix)")
            appendLine("应用版本: v$versionName ($versionCode)")
            appendLine("应用包名: $applicationId")
            appendLine("构建类型: $buildType")
            appendLine("模块接口: libxposed API 101")
            appendLine("模块状态: $statusText")
            appendLine("系统版本: $androidVersion")
            appendLine("设备型号: $deviceModel")
            appendLine("架构 ABI: $primaryAbi")
            appendLine("已安装资源: $resourceSummary")
        }.trimEnd()
        copyToClipboard(context, label = "BtRemix 版本信息", text = summary)
        Toast.makeText(context, "已复制版本信息", Toast.LENGTH_SHORT).show()
    }

    Column(modifier.fillMaxWidth()) {
        DcTopBar(title = "关于模块", onBack = onBack)
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = DcSpacing.screenPadding),
        ) {
            AboutEntrance(index = 0) {
                AboutHeroCard(
                    versionName = versionName,
                    versionCode = versionCode,
                    moduleStatus = moduleStatus,
                    onCopyVersion = copySummary,
                    onOpenDiagnostics = onOpenDiagnostics,
                )
            }

            AboutEntrance(index = 1) {
                Column {
                    DcSectionHeader(title = "核心特性")
                    HighlightsBentoGrid()
                }
            }

            AboutEntrance(index = 2) {
                Column {
                    DcSectionHeader(title = "项目与支持")
                    DcListGroup {
                        AboutActionRow(
                            title = "在线设备包仓库",
                            subtitle = "浏览并安装官方或自定义源的设备与驱动包",
                            icon = Icons.Rounded.CloudDownload,
                            badgeContainer = MaterialTheme.colorScheme.primaryContainer,
                            badgeContent = MaterialTheme.colorScheme.onPrimaryContainer,
                            external = false,
                            onClick = onOpenRepo,
                        )
                        DcDivider()
                        AboutActionRow(
                            title = "模块运行诊断",
                            subtitle = moduleStatus?.let { status ->
                                status.title + (status.coverage?.let { " · 锚点 $it" } ?: "")
                            } ?: "查看宿主状态与锚点覆盖",
                            icon = Icons.Rounded.MonitorHeart,
                            badgeContainer = MaterialTheme.colorScheme.secondaryContainer,
                            badgeContent = MaterialTheme.colorScheme.onSecondaryContainer,
                            external = false,
                            onClick = onOpenDiagnostics,
                        )
                        DcDivider()
                        AboutActionRow(
                            title = "GitHub 开源仓库",
                            subtitle = "github.com/jerry-2009/BtRemix",
                            icon = Icons.Rounded.Code,
                            badgeContainer = MaterialTheme.colorScheme.tertiaryContainer,
                            badgeContent = MaterialTheme.colorScheme.onTertiaryContainer,
                            external = true,
                            onClick = { openExternalUrl(context, REPO_URL) },
                        )
                        DcDivider()
                        AboutActionRow(
                            title = "设备适配指南",
                            subtitle = "查看 AI 设备适配与发布教程 (SOP)",
                            icon = Icons.AutoMirrored.Rounded.MenuBook,
                            badgeContainer = MaterialTheme.colorScheme.surfaceContainerHighest,
                            badgeContent = MaterialTheme.colorScheme.onSurface,
                            external = true,
                            onClick = { openExternalUrl(context, SOP_URL) },
                        )
                        DcDivider()
                        AboutActionRow(
                            title = "问题反馈与建议",
                            subtitle = "前往 GitHub Issues 提交缺陷或适配需求",
                            icon = Icons.Rounded.BugReport,
                            badgeContainer = MaterialTheme.colorScheme.errorContainer,
                            badgeContent = MaterialTheme.colorScheme.onErrorContainer,
                            external = true,
                            onClick = { openExternalUrl(context, ISSUES_URL) },
                        )
                    }
                }
            }

            AboutEntrance(index = 3) {
                Column {
                    DcSectionHeader(
                        title = "运行环境",
                        trailing = {
                            TextButton(
                                onClick = copySummary,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.ContentCopy,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(Modifier.size(4.dp))
                                Text("复制摘要", style = MaterialTheme.typography.labelMedium)
                            }
                        },
                    )
                    DcListGroup {
                        Column(Modifier.padding(vertical = DcSpacing.xs)) {
                            DcMonoRow(label = "应用版本", value = "v$versionName ($versionCode)")
                            DcDivider()
                            DcMonoRow(label = "应用包名", value = applicationId)
                            DcDivider()
                            DcMonoRow(label = "构建类型", value = buildType)
                            DcDivider()
                            DcMonoRow(label = "模块接口", value = "libxposed API 101")
                            DcDivider()
                            DcMonoRow(label = "系统版本", value = androidVersion)
                            DcDivider()
                            DcMonoRow(label = "设备型号", value = deviceModel)
                            DcDivider()
                            DcMonoRow(label = "架构 ABI", value = primaryAbi)
                            DcDivider()
                            DcMonoRow(label = "已安装资源", value = resourceSummary)
                        }
                    }
                }
            }

            AboutEntrance(index = 4) {
                Column {
                    DcSectionHeader(title = "开源组件与致谢")
                    DcListGroup {
                        OPEN_SOURCE_CREDITS.forEachIndexed { idx, credit ->
                            if (idx > 0) DcDivider()
                            DcListItem(
                                title = credit.name,
                                subtitle = credit.description,
                                onClick = { openExternalUrl(context, credit.url) },
                                trailing = {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                                        contentDescription = "打开链接",
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(18.dp),
                                    )
                                },
                            )
                        }
                    }
                }
            }

            AboutEntrance(index = 5) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = DcSpacing.xl, bottom = DcSpacing.sm),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = "Built by FusionBT",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                    Text(
                        text = "BtRemix · MelodyLinkNeo · GNU GPL v3.0",
                        style = DcType.mono.copy(fontSize = MaterialTheme.typography.labelSmall.fontSize),
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
                        textAlign = TextAlign.Center,
                    )
                }
            }

            DcBottomContentInset()
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AboutHeroCard(
    versionName: String,
    versionCode: Int,
    moduleStatus: ModuleStatusUi?,
    onCopyVersion: () -> Unit,
    onOpenDiagnostics: () -> Unit,
) {
    var emblemIndex by rememberSaveable { mutableIntStateOf(0) }
    val emblemKind = EMBLEM_CYCLE[emblemIndex % EMBLEM_CYCLE.size]
    val morphShape = rememberExpressiveMorphShape(emblemKind)

    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val emblemScale by animateFloatAsState(
        targetValue = if (pressed) 0.88f else 1f,
        animationSpec = DcMotion.bouncySpatial,
        label = "about-emblem-scale",
    )

    val spinTransition = rememberInfiniteTransition(label = "about-emblem-spin")
    val ambientAngle by spinTransition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 22_000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "about-emblem-angle",
    )

    val primary = MaterialTheme.colorScheme.primary
    val tertiary = MaterialTheme.colorScheme.tertiary
    val primaryContainer = MaterialTheme.colorScheme.primaryContainer
    val secondaryContainer = MaterialTheme.colorScheme.secondaryContainer
    val surfaceHigh = MaterialTheme.colorScheme.surfaceContainerHigh
    val onPrimaryContainer = MaterialTheme.colorScheme.onPrimaryContainer

    val statusColors = MaterialTheme.statusColors
    val statusColor = when (moduleStatus?.status) {
        ModuleStatus.RUNNING -> statusColors.running
        ModuleStatus.WARNING -> statusColors.warning
        ModuleStatus.ERROR -> statusColors.error
        ModuleStatus.STOPPED, null -> statusColors.idle
    }
    val statusLabel = when (moduleStatus?.status) {
        ModuleStatus.RUNNING -> "运行中"
        ModuleStatus.WARNING -> "待处理"
        ModuleStatus.ERROR -> "异常"
        ModuleStatus.STOPPED -> "未激活"
        null -> "检查中"
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = DcSpacing.xs),
        shape = DcShapes.extraLarge,
        color = primaryContainer,
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    Brush.linearGradient(
                        colors = listOf(
                            primaryContainer,
                            secondaryContainer.copy(alpha = 0.85f),
                            surfaceHigh.copy(alpha = 0.92f),
                        ),
                    ),
                ),
        ) {
            Canvas(modifier = Modifier.matchParentSize()) {
                drawCircle(
                    color = primary.copy(alpha = 0.14f),
                    radius = size.minDimension * 0.58f,
                    center = Offset(size.width * 0.88f, size.height * 0.12f),
                )
                drawCircle(
                    color = tertiary.copy(alpha = 0.12f),
                    radius = size.minDimension * 0.45f,
                    center = Offset(size.width * 0.12f, size.height * 0.9f),
                )
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = DcSpacing.lg, vertical = DcSpacing.xl),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(DcSpacing.md),
            ) {
                Box(
                    modifier = Modifier
                        .size(96.dp)
                        .graphicsLayer {
                            scaleX = emblemScale
                            scaleY = emblemScale
                        }
                        .clickable(
                            interactionSource = interactionSource,
                            indication = null,
                        ) {
                            emblemIndex = (emblemIndex + 1) % EMBLEM_CYCLE.size
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .size(96.dp)
                            .clip(CircleShape)
                            .background(primary.copy(alpha = 0.10f)),
                    )
                    Box(
                        modifier = Modifier
                            .size(84.dp)
                            .graphicsLayer { rotationZ = ambientAngle }
                            .clip(morphShape)
                            .background(primary.copy(alpha = 0.22f)),
                    )
                    Surface(
                        modifier = Modifier.size(58.dp),
                        shape = CircleShape,
                        color = primary.copy(alpha = 0.16f),
                    ) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Rounded.Headphones,
                                contentDescription = "切换徽标形状",
                                tint = primary,
                                modifier = Modifier.size(34.dp),
                            )
                        }
                    }
                }

                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(DcSpacing.xs),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(DcSpacing.sm),
                    ) {
                        Text(
                            text = "MelodyLink",
                            style = MaterialTheme.typography.headlineMedium,
                            fontWeight = FontWeight.Bold,
                            color = onPrimaryContainer,
                        )
                        Surface(
                            shape = DcShapes.pill,
                            color = onPrimaryContainer.copy(alpha = 0.12f),
                        ) {
                            Text(
                                text = "BtRemix",
                                style = DcType.mono.copy(
                                    fontSize = MaterialTheme.typography.labelMedium.fontSize,
                                    fontWeight = FontWeight.SemiBold,
                                ),
                                color = onPrimaryContainer,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp),
                            )
                        }
                    }
                    Text(
                        text = "跨品牌蓝牙音频设备中心 · 让更多耳机原生融入系统面板",
                        style = MaterialTheme.typography.bodyMedium,
                        color = onPrimaryContainer.copy(alpha = 0.82f),
                        textAlign = TextAlign.Center,
                    )
                }

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(DcSpacing.xs, Alignment.CenterHorizontally),
                    verticalArrangement = Arrangement.spacedBy(DcSpacing.xs),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    HeroMetaPill(
                        color = primary,
                        onClick = onCopyVersion,
                    ) {
                        Text(
                            text = "v$versionName",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onPrimary,
                        )
                    }
                    HeroMetaPill(
                        color = onPrimaryContainer.copy(alpha = 0.12f),
                    ) {
                        Text(
                            text = "Build $versionCode",
                            style = DcType.mono.copy(
                                fontSize = MaterialTheme.typography.labelMedium.fontSize,
                                lineHeight = MaterialTheme.typography.labelMedium.lineHeight,
                            ),
                            color = onPrimaryContainer,
                        )
                    }
                    HeroMetaPill(
                        color = statusColor.copy(alpha = 0.16f),
                        onClick = onOpenDiagnostics,
                    ) {
                        AnimatedContent(
                            targetState = statusLabel to (moduleStatus?.status == ModuleStatus.RUNNING),
                            transitionSpec = {
                                (fadeIn(DcMotion.defaultEffects) + scaleIn(initialScale = 0.9f)) togetherWith
                                    (fadeOut(DcMotion.defaultEffects) + scaleOut(targetScale = 0.9f))
                            },
                            label = "about-status-pill",
                        ) { (label, running) ->
                            DcStatusDot(
                                color = statusColor,
                                label = label,
                                labelStyle = MaterialTheme.typography.labelMedium,
                                pulsing = running,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HeroMetaPill(
    color: Color,
    onClick: (() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    Surface(
        modifier = Modifier
            .height(32.dp)
            .clip(DcShapes.pill)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier),
        shape = DcShapes.pill,
        color = color,
    ) {
        Box(
            modifier = Modifier.padding(horizontal = 12.dp),
            contentAlignment = Alignment.Center,
        ) {
            content()
        }
    }
}

@Composable
private fun HighlightsBentoGrid() {
    Column(verticalArrangement = Arrangement.spacedBy(DcSpacing.gridGutter)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(DcSpacing.gridGutter),
        ) {
            HighlightTile(
                title = "多通道蓝牙引擎",
                description = "支持 GATT、RFCOMM 与 L2CAP",
                icon = Icons.Rounded.BluetoothAudio,
                containerColor = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.weight(1f),
            )
            HighlightTile(
                title = "QuickJS 隔离沙箱",
                description = "独立进程执行协议脚本，最小权限隔离",
                icon = Icons.Rounded.Shield,
                containerColor = MaterialTheme.colorScheme.secondaryContainer,
                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.weight(1f),
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(DcSpacing.gridGutter),
        ) {
            HighlightTile(
                title = "包驱动设备生态",
                description = "设备包与驱动解耦分发，支持多型号合集",
                icon = Icons.Rounded.Extension,
                containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                modifier = Modifier.weight(1f),
            )
            HighlightTile(
                title = "系统面板原生桥接",
                description = "动态锚点定位与系统半屏控制面板投影",
                icon = Icons.Rounded.Tune,
                containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                contentColor = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun HighlightTile(
    title: String,
    description: String,
    icon: ImageVector,
    containerColor: Color,
    contentColor: Color,
    modifier: Modifier = Modifier,
) {
    DcCard(
        modifier = modifier,
        containerColor = containerColor,
        contentPadding = PaddingValues(DcSpacing.md),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(DcSpacing.sm)) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(contentColor.copy(alpha = 0.14f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = contentColor,
                    modifier = Modifier.size(20.dp),
                )
            }
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    color = contentColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodySmall,
                    color = contentColor.copy(alpha = 0.8f),
                    minLines = 2,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun AboutActionRow(
    title: String,
    subtitle: String,
    icon: ImageVector,
    badgeContainer: Color,
    badgeContent: Color,
    external: Boolean,
    onClick: () -> Unit,
) {
    DcListItem(
        title = title,
        subtitle = subtitle,
        onClick = onClick,
        leadingContent = {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(badgeContainer),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = badgeContent,
                    modifier = Modifier.size(20.dp),
                )
            }
        },
        trailing = {
            Icon(
                imageVector = if (external) Icons.AutoMirrored.Rounded.OpenInNew else Icons.Rounded.ChevronRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(if (external) 18.dp else 22.dp),
            )
        },
    )
}

@Composable
private fun AboutEntrance(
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
    val offsetPx = with(LocalDensity.current) { 18.dp.toPx() }
    val alphaState = animateFloatAsState(
        targetValue = if (visible) 1f else 0f,
        animationSpec = DcMotion.defaultEffects,
        label = "about-entrance-alpha-$index",
    )
    val translationYState = animateFloatAsState(
        targetValue = if (visible) 0f else offsetPx,
        animationSpec = DcMotion.defaultSpatial,
        label = "about-entrance-y-$index",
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

private fun openExternalUrl(context: Context, url: String) {
    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
    runCatching { context.startActivity(intent) }
        .onFailure {
            Toast.makeText(context, "无法打开链接，请检查浏览器", Toast.LENGTH_SHORT).show()
        }
}

private fun copyToClipboard(context: Context, label: String, text: String) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
}
