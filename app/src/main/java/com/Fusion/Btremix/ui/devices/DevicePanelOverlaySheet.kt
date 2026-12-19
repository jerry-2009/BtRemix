package com.Fusion.Btremix.ui.devices

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.Fusion.Btremix.device.runtime.DeviceAction
import com.Fusion.Btremix.device.runtime.DeviceLifecycleState
import com.Fusion.Btremix.ui.renderer.CouiDefinitionDevicePage
import com.Fusion.Btremix.ui.renderer.CouiDefinitionSectionContent
import com.Fusion.Btremix.ui.renderer.hasVisibleContent
import com.Fusion.Btremix.ui.shell.DevicePanelDeepLink
import io.github.suqi8.coui.kmp.basic.ButtonDefaults
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.CardDefaults
import io.github.suqi8.coui.kmp.basic.Icon
import io.github.suqi8.coui.kmp.basic.IconButton
import io.github.suqi8.coui.kmp.basic.RotatingProgressIndicator
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.basic.TextButton
import io.github.suqi8.coui.kmp.theme.COUITheme
import io.github.suqi8.coui.kmp.window.WindowBottomSheet

@Composable
fun DevicePanelOverlaySheet(
    state: SessionUiState,
    initialTab: String,
    onAction: (DeviceAction) -> Unit,
    onRetry: () -> Unit,
    onClearActionError: () -> Unit,
    onOpenFullPage: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var activeTab by remember(state.mac, initialTab) { mutableStateOf(initialTab) }
    var showSheet by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { showSheet = true }

    val stateValues = remember(state.state) { state.state.mapValues { (_, entry) -> entry.value } }
    val targetSection = remember(activeTab, state.definition, stateValues) {
        val definition = state.definition
        if (activeTab == DevicePanelDeepLink.DEFAULT_TAB || definition == null) null
        else definition.visibleSection(activeTab, stateValues)?.takeIf {
            definition.hasVisibleContent(it.children, stateValues)
        }
    }
    val hasContent = remember(state.definition, stateValues, targetSection) {
        targetSection != null || state.definition?.let {
            it.hasVisibleContent(it.effectiveUi.children, stateValues)
        } == true
    }
    val title = targetSection?.title ?: state.name ?: state.packageDisplayName ?: "设备控制"
    val maxHeight = (LocalConfiguration.current.screenHeightDp * 0.78f).dp
    val openLink: (String) -> Unit = { target ->
        val clean = target.trim().lowercase()
        if (clean in DevicePanelDeepLink.ALLOWED_TABS) {
            activeTab = clean
        } else {
            onOpenFullPage(activeTab)
        }
    }

    WindowBottomSheet(
        show = showSheet,
        title = title,
        backgroundColor = COUITheme.colorScheme.surfaceWithCard,
        enableWindowDim = true,
        allowDismiss = true,
        enableNestedScroll = true,
        onDismissRequest = { showSheet = false },
        onDismissFinished = onDismiss,
        endAction = {
            IconButton(onClick = { showSheet = false }) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = "关闭",
                    tint = COUITheme.colorScheme.labelPrimary,
                )
            }
        },
    ) {
        val scrollState = key(state.mac, activeTab) { rememberScrollState() }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = maxHeight)
                .verticalScroll(scrollState)
                .padding(horizontal = 16.dp)
                .windowInsetsPadding(
                    WindowInsets.navigationBars.only(WindowInsetsSides.Bottom)
                        .union(WindowInsets(bottom = 12.dp)),
                ),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OverlaySheetHeader(
                title = title,
                deviceName = state.name ?: state.packageDisplayName ?: state.mac,
                state = state,
                onOpenFullPage = { onOpenFullPage(activeTab) },
            )
            state.actionError?.let { OverlayMessage(it, "关闭", onClearActionError, isError = true) }
            when {
                state.opening -> Card(Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        RotatingProgressIndicator()
                        Text(
                            text = "正在加载设备状态…",
                            style = COUITheme.textStyles.bodyM,
                            color = COUITheme.colorScheme.labelSecondary,
                        )
                    }
                }
                state.error != null -> OverlayMessage(
                    message = "无法连接设备，请确认设备已开机并在附近。",
                    action = "重试",
                    onClick = onRetry,
                    isError = true,
                    details = state.error,
                )
                state.definition == null -> OverlayMessage(
                    message = "此设备没有匹配的设备包，未提供控制项。",
                    action = "打开完整页",
                    onClick = { onOpenFullPage(activeTab) },
                )
                !hasContent -> OverlayMessage(
                    message = "当前没有可显示的控制项。",
                    action = "打开完整页",
                    onClick = { onOpenFullPage(activeTab) },
                )
                targetSection != null -> CouiDefinitionSectionContent(
                    definition = state.definition,
                    section = targetSection,
                    state = state.state,
                    onAction = onAction,
                    onOpenLink = openLink,
                )
                else -> {
                    if (activeTab != DevicePanelDeepLink.DEFAULT_TAB) {
                        Text(
                            text = "当前分区暂不可用，已显示全部控制项。",
                            style = COUITheme.textStyles.bodyS,
                            color = COUITheme.colorScheme.labelSecondary,
                        )
                    }
                    CouiDefinitionDevicePage(
                        definition = state.definition,
                        state = state.state,
                        onAction = onAction,
                        onOpenLink = openLink,
                    )
                }
            }
        }
    }
}

@Composable
private fun OverlaySheetHeader(
    title: String,
    deviceName: String,
    state: SessionUiState,
    onOpenFullPage: () -> Unit,
) {
    val colors = COUITheme.colorScheme
    val connectingColor = if (colors.isDark) Color(0xFFFFC35C) else Color(0xFF925400)
    val (label, tint) = when {
        state.opening -> "连接中" to connectingColor
        state.error != null || state.lifecycle is DeviceLifecycleState.Error -> "错误" to colors.error
        state.lifecycle == DeviceLifecycleState.Ready ||
            state.lifecycle == DeviceLifecycleState.Connected ||
            state.lifecycle == DeviceLifecycleState.RefreshingState -> "已连接" to colors.primary
        state.lifecycle == DeviceLifecycleState.Disconnected -> "未连接" to colors.labelSecondary
        else -> "连接中" to connectingColor
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (deviceName.isNotBlank() && deviceName != title) {
                Text(
                    text = deviceName,
                    modifier = Modifier.weight(1f, fill = false),
                    style = COUITheme.textStyles.bodyS,
                    color = colors.labelSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                text = label,
                color = tint,
                style = COUITheme.textStyles.bodyXS,
                modifier = Modifier
                    .background(tint.copy(alpha = 0.14f), RoundedCornerShape(percent = 50))
                    .padding(horizontal = 10.dp, vertical = 4.dp),
            )
        }
        TextButton(
            text = "完整页",
            onClick = onOpenFullPage,
            minWidth = 0.dp,
            colors = ButtonDefaults.textButtonColorsBorderless(),
        )
    }
}

@Composable
private fun OverlayMessage(
    message: String,
    action: String,
    onClick: () -> Unit,
    isError: Boolean = false,
    details: String? = null,
) {
    val colors = COUITheme.colorScheme
    var expanded by remember(details) { mutableStateOf(false) }
    val buttons = ButtonDefaults.textButtonColorsBorderless(
        textColor = if (isError) colors.labelPrimary else colors.primary,
    )
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.defaultColors(color = if (isError) colors.containerRed else colors.cardBackground),
    ) {
        Text(
            text = message,
            style = COUITheme.textStyles.bodyM,
            color = if (isError) colors.labelPrimary else colors.labelSecondary,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp),
        )
        Row(Modifier.align(Alignment.End).padding(4.dp)) {
            if (!details.isNullOrBlank()) {
                TextButton(
                    text = if (expanded) "收起详情" else "查看详情",
                    onClick = { expanded = !expanded },
                    minWidth = 0.dp,
                    colors = buttons,
                )
            }
            TextButton(text = action, onClick = onClick, minWidth = 0.dp, colors = buttons)
        }
        if (expanded && details != null) {
            Text(details, Modifier.padding(16.dp), style = COUITheme.textStyles.bodyS, color = colors.labelPrimary)
        }
    }
}
