package com.Fusion.Btremix.ui.devices

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.Fusion.Btremix.device.runtime.DeviceAction
import com.Fusion.Btremix.device.runtime.DeviceLifecycleState
import com.Fusion.Btremix.ui.components.DcErrorState
import com.Fusion.Btremix.ui.components.DcLoadingState
import com.Fusion.Btremix.ui.components.DcStatusChip
import com.Fusion.Btremix.ui.renderer.DefinitionDevicePage
import com.Fusion.Btremix.ui.renderer.DefinitionSectionContent
import com.Fusion.Btremix.ui.shell.DevicePanelDeepLink
import com.Fusion.Btremix.ui.theme.DcSpacing
import com.Fusion.Btremix.ui.theme.statusColors

/**
 * Focused modal bottom sheet for Tier-3 DeepLink section overlays (e.g. equalizer or gestures).
 *
 * Keeps zero `melody.*` imports and zero vendor names (`UiLayerPurityTest`).
 */
@OptIn(ExperimentalMaterial3Api::class)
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
    var activeTab by remember(initialTab) { mutableStateOf(initialTab) }
    LaunchedEffect(initialTab) { activeTab = initialTab }

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val stateValues = remember(state.state) { state.state.mapValues { (_, entry) -> entry.value } }
    val targetSection = remember(activeTab, state.definition, stateValues) {
        if (activeTab == DevicePanelDeepLink.DEFAULT_TAB) null
        else state.definition?.visibleSection(activeTab, stateValues)
    }
    val maxHeight = (LocalConfiguration.current.screenHeightDp * 0.78f).dp
    val openLink: (String) -> Unit = { target ->
        val clean = target.trim().lowercase()
        if (clean in DevicePanelDeepLink.ALLOWED_TABS) {
            activeTab = clean
        } else {
            onOpenFullPage(activeTab)
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        dragHandle = { BottomSheetDefaults.DragHandle() },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = maxHeight)
                .imePadding()
                .navigationBarsPadding(),
        ) {
            OverlaySheetHeader(
                title = targetSection?.title ?: state.name ?: state.packageDisplayName ?: "设备控制",
                deviceName = state.name ?: state.packageDisplayName ?: state.mac,
                lifecycle = state.lifecycle,
                onOpenFullPage = { onOpenFullPage(activeTab) },
                onDismiss = onDismiss,
            )

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = DcSpacing.screenPadding)
                    .padding(bottom = DcSpacing.lg),
                verticalArrangement = Arrangement.spacedBy(DcSpacing.md),
            ) {
                state.actionError?.let { error ->
                    DcErrorState(message = error, onRetry = onClearActionError)
                }

                when {
                    state.opening -> DcLoadingState(rows = 3)
                    state.error != null -> DcErrorState(message = state.error, onRetry = onRetry)
                    state.definition == null -> Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        shape = MaterialTheme.shapes.large,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(DcSpacing.md),
                            verticalArrangement = Arrangement.spacedBy(DcSpacing.sm),
                        ) {
                            Text(
                                text = "此设备没有匹配的设备包，未提供控制项。",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            TextButton(onClick = { onOpenFullPage(activeTab) }) {
                                Text("打开完整页")
                            }
                        }
                    }

                    targetSection != null -> DefinitionSectionContent(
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
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        DefinitionDevicePage(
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
}

@Composable
private fun OverlaySheetHeader(
    title: String,
    deviceName: String,
    lifecycle: DeviceLifecycleState,
    onOpenFullPage: () -> Unit,
    onDismiss: () -> Unit,
) {
    val statusColor = when (lifecycle) {
        DeviceLifecycleState.Ready,
        DeviceLifecycleState.Connected,
        DeviceLifecycleState.RefreshingState,
        -> MaterialTheme.statusColors.running
        DeviceLifecycleState.Disconnected -> MaterialTheme.statusColors.idle
        is DeviceLifecycleState.Error -> MaterialTheme.statusColors.error
        else -> MaterialTheme.statusColors.warning
    }
    val statusLabel = when (lifecycle) {
        DeviceLifecycleState.Ready,
        DeviceLifecycleState.Connected,
        DeviceLifecycleState.RefreshingState,
        -> "已连接"
        DeviceLifecycleState.Disconnected -> "未连接"
        is DeviceLifecycleState.Error -> "错误"
        else -> "连接中"
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = DcSpacing.screenPadding, end = DcSpacing.sm, bottom = DcSpacing.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(DcSpacing.sm),
            ) {
                if (deviceName.isNotBlank() && deviceName != title) {
                    Text(
                        text = deviceName,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                DcStatusChip(text = statusLabel, color = statusColor)
            }
        }
        Spacer(Modifier.padding(start = DcSpacing.xs))
        TextButton(onClick = onOpenFullPage) {
            Text("完整页")
        }
        IconButton(onClick = onDismiss) {
            Icon(imageVector = Icons.Rounded.Close, contentDescription = "关闭")
        }
    }
}
