package com.Fusion.Btremix.ui.devices

import androidx.compose.runtime.collectAsState
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.LinkOff
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.Fusion.Btremix.definition.api.LoadedDeviceDefinition
import com.Fusion.Btremix.definition.api.UiNode
import com.Fusion.Btremix.definition.ui.UiNodeGateEvaluator
import com.Fusion.Btremix.device.runtime.DeviceLifecycleState
import com.Fusion.Btremix.device.runtime.StateValue
import com.Fusion.Btremix.ui.components.DcCard
import com.Fusion.Btremix.ui.components.DcErrorState
import com.Fusion.Btremix.ui.components.DcLoadingState
import com.Fusion.Btremix.ui.components.DcMonoRow
import com.Fusion.Btremix.ui.components.DcSectionHeader
import com.Fusion.Btremix.ui.components.DcStatusChip
import com.Fusion.Btremix.ui.components.DcTopBar
import com.Fusion.Btremix.ui.renderer.DefinitionDevicePage
import com.Fusion.Btremix.ui.shell.DevicePanelDeepLink
import com.Fusion.Btremix.ui.theme.DcShapes
import com.Fusion.Btremix.ui.theme.DcSpacing
import com.Fusion.Btremix.ui.theme.DcType
import com.Fusion.Btremix.ui.theme.statusColors

@Composable
fun DeviceSessionScreen(
    state: SessionUiState,
    developerMode: Boolean,
    onBack: () -> Unit,
    onAction: (com.Fusion.Btremix.device.runtime.DeviceAction) -> Unit,
    onClearActionError: () -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
    pendingTab: String? = null,
    onTabRequest: (String?) -> Unit = {},
    onReleaseSession: () -> Unit = {},
) {
    val scroll = rememberScrollState()
    val requester = remember { BringIntoViewRequester() }
    val context = LocalContext.current
    val app = context.applicationContext as? com.Fusion.Btremix.BtRemixApplication
    val nickname = app?.overrides?.state?.collectAsState()?.value?.get(state.mac.uppercase())?.customName
    val target = remember(pendingTab, state.definition, state.state) {
        if (pendingTab == null || pendingTab == DevicePanelDeepLink.DEFAULT_TAB) null
        else state.definition?.visibleSection(pendingTab, state.state.mapValues { it.value.value })
    }
    LaunchedEffect(pendingTab, state.opening, state.error, target) {
        if (pendingTab == null || state.opening || state.error != null) return@LaunchedEffect
        withFrameNanos { } // Wait for measurement, including cold starts with a newly attached definition.
        if (target == null) {
            scroll.scrollTo(0)
            if (pendingTab != DevicePanelDeepLink.DEFAULT_TAB) {
                Toast.makeText(context, "当前设备没有可见的目标分区，已返回概览", Toast.LENGTH_SHORT).show()
            }
        } else {
            // Request a viewport-high rectangle so tall sections align at their title.
            requester.bringIntoView(Rect(0f, 0f, 1f, scroll.viewportSize.toFloat()))
        }
        onTabRequest(null)
    }
    Column(modifier.fillMaxWidth()) {
        DcTopBar(title = nickname ?: state.name ?: state.packageDisplayName ?: "设备会话", onBack = onBack, actions = { OverrideButton(state.mac) })
        when {
            state.opening -> DcLoadingState(rows = 3)
            state.error != null -> Column(Modifier.padding(DcSpacing.screenPadding)) {
                DcErrorState(message = state.error, onRetry = onRetry)
            }
            else -> Column(
                Modifier
                    .verticalScroll(scroll)
                    .padding(horizontal = DcSpacing.screenPadding),
                verticalArrangement = Arrangement.spacedBy(DcSpacing.md),
            ) {
                SessionHeaderCard(
                    state = state,
                    onReleaseSession = onReleaseSession,
                    onReconnect = onRetry,
                )
                state.actionError?.let { message ->
                    DcErrorState(message = message, onRetry = onClearActionError)
                }
                val definition = state.definition
                when {
                    state.released -> DcCard {
                        Text(
                            "会话已释放，设备连接通道已断开。如需继续控制，请点击重新连接。",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    definition == null -> DcCard {
                        Text(
                            "此设备没有匹配的设备包，未提供控制项。",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    else -> DefinitionDevicePage(
                        definition = definition,
                        state = state.state,
                        onAction = onAction,
                        onOpenLink = { tab ->
                            if (tab in DevicePanelDeepLink.ALLOWED_TABS) onTabRequest(tab)
                        },
                        sectionModifier = { section ->
                            if (section === target) Modifier.bringIntoViewRequester(requester) else Modifier
                        },
                    )
                }
                if (developerMode) {
                    DeveloperSection(state)
                }
                // The shell hides the bottom bar on this page and applies the navigation-bar inset,
                // so the old "clear the glass bar" reserve is no longer needed.
                Spacer(Modifier.height(DcSpacing.lg))
            }
        }
    }
}

@Composable
private fun SessionHeaderCard(
    state: SessionUiState,
    onReleaseSession: () -> Unit,
    onReconnect: () -> Unit,
) {
    val statusColor = when {
        state.released -> MaterialTheme.statusColors.idle
        state.lifecycle == DeviceLifecycleState.Ready ||
            state.lifecycle == DeviceLifecycleState.RefreshingState ||
            state.lifecycle == DeviceLifecycleState.Connected -> MaterialTheme.statusColors.running
        state.lifecycle == DeviceLifecycleState.Disconnected -> MaterialTheme.statusColors.idle
        state.lifecycle is DeviceLifecycleState.Error -> MaterialTheme.statusColors.error
        else -> MaterialTheme.statusColors.warning
    }
    val statusLabel = when {
        state.released -> "已释放"
        state.lifecycle == DeviceLifecycleState.Ready ||
            state.lifecycle == DeviceLifecycleState.RefreshingState ||
            state.lifecycle == DeviceLifecycleState.Connected -> "已连接"
        state.lifecycle == DeviceLifecycleState.Disconnected -> "未连接"
        state.lifecycle is DeviceLifecycleState.Error -> "错误"
        else -> "连接中"
    }
    DcCard {
        Column(verticalArrangement = Arrangement.spacedBy(DcSpacing.sm)) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(DcSpacing.sm),
            ) {
                Text(
                    state.name ?: state.packageDisplayName ?: state.mac,
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.headlineSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                DcStatusChip(text = statusLabel, color = statusColor)
            }
            listOfNotNull(state.author, state.deviceType).takeIf { it.isNotEmpty() }?.let { parts ->
                Text(
                    parts.joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Column {
                Text("会话时间", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(formatElapsed(state.elapsedSeconds), style = DcType.mono)
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("设备地址", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(state.mac, style = DcType.mono)
                }
                Spacer(Modifier.width(DcSpacing.sm))
                if (state.released) {
                    FilledTonalButton(
                        onClick = onReconnect,
                        enabled = state.mac.isNotBlank(),
                        shape = DcShapes.pill,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(4.dp))
                        Text("重新连接", style = MaterialTheme.typography.labelMedium)
                    }
                } else {
                    FilledTonalButton(
                        onClick = onReleaseSession,
                        enabled = state.mac.isNotBlank() && !state.releasing,
                        shape = DcShapes.pill,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = MaterialTheme.colorScheme.errorContainer,
                            contentColor = MaterialTheme.colorScheme.onErrorContainer,
                        ),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.LinkOff,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            if (state.releasing) "释放中…" else "释放会话",
                            style = MaterialTheme.typography.labelMedium,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DeveloperSection(state: SessionUiState) {
    DcSectionHeader(title = "开发者")
    DcCard {
        Column(verticalArrangement = Arrangement.spacedBy(DcSpacing.xs)) {
            if (state.state.isEmpty()) {
                Text("暂无状态", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                state.state.forEach { (key, entry) ->
                    DcMonoRow(label = key, value = entry.value.display())
                }
            }
            if (state.recentEvents.isNotEmpty()) {
                Text("最近事件", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                state.recentEvents.forEach { line ->
                    Text(line, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

private fun StateValue.display(): String = when (this) {
    is StateValue.BytesValue -> value.joinToString(" ") { "%02X".format(it) }
    is StateValue.ListValue -> value.joinToString { it.display() }
    else -> toString().substringAfter("(").removeSuffix(")")
}

private fun formatElapsed(seconds: Long): String {
    val hours = seconds / 3600
    val minutes = (seconds % 3600) / 60
    val secs = seconds % 60
    return "%02d:%02d:%02d".format(hours, minutes, secs)
}

internal fun LoadedDeviceDefinition.visibleSection(
    tab: String,
    values: Map<String, StateValue>,
): UiNode.Section? {
    fun find(nodes: List<UiNode>): UiNode.Section? {
        for (node in nodes) {
            if (!UiNodeGateEvaluator.isVisible(node.visibleWhen, this, values)) continue
            when (node) {
                is UiNode.Section -> {
                    if (node.linkTarget == tab || (tab == "eq" && node.children.any { it is UiNode.Equalizer })) return node
                    find(node.children)?.let { return it }
                }
                is UiNode.Column -> find(node.children)?.let { return it }
                else -> Unit
            }
        }
        return null
    }
    return find(effectiveUi.children)
}
