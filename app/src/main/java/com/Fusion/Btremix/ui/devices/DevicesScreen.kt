package com.Fusion.Btremix.ui.devices

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.collectAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.Fusion.Btremix.device.registry.DeviceConnectionState
import com.Fusion.Btremix.device.registry.DeviceEntry
import com.Fusion.Btremix.ui.components.DcCard
import com.Fusion.Btremix.ui.components.DcEmptyState
import com.Fusion.Btremix.ui.components.DcErrorState
import com.Fusion.Btremix.ui.components.DcFilterChips
import com.Fusion.Btremix.ui.components.DcRefreshButton
import com.Fusion.Btremix.ui.components.DcStatusDot
import com.Fusion.Btremix.ui.components.DcTopBar
import com.Fusion.Btremix.ui.theme.DcMotion
import com.Fusion.Btremix.ui.theme.DcShapes
import com.Fusion.Btremix.ui.theme.DcSpacing
import com.Fusion.Btremix.ui.theme.statusColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun DevicesScreen(
    state: DevicesUiState,
    artworkFor: (String) -> ImageBitmap?,
    onFilter: (DeviceFilter) -> Unit,
    onRefresh: () -> Unit,
    onToggleScan: () -> Unit,
    onConnect: (DeviceEntry) -> Unit,
    onRequestPermission: () -> Unit,
    onDismissError: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxSize()) {
        val app = androidx.compose.ui.platform.LocalContext.current.applicationContext as? com.Fusion.Btremix.BtRemixApplication
        val configs = app?.overrides?.state?.collectAsState()?.value
        DcTopBar(
            title = "设备",
            subtitle = "已安装设备包匹配到的附近与已配对设备",
            actions = {
                OverrideButton()
                DcRefreshButton(onClick = onRefresh)
            },
        )
        DcFilterChips(
            options = DeviceFilter.entries.map { it.label },
            selected = state.filter.label,
            onSelect = { label -> DeviceFilter.entries.firstOrNull { it.label == label }?.let(onFilter) },
        )
        AnimatedVisibility(
            visible = state.error != null,
            enter = fadeIn(DcMotion.defaultEffects) + expandVertically(DcMotion.spatialIntSize),
            exit = fadeOut(DcMotion.defaultEffects) + shrinkVertically(DcMotion.spatialIntSize),
        ) {
            state.error?.let { message ->
                Box(Modifier.padding(DcSpacing.md)) {
                    DcErrorState(message = message, onRetry = onDismissError)
                }
            }
        }
        AnimatedVisibility(
            visible = !state.permissionGranted,
            enter = fadeIn(DcMotion.defaultEffects) + expandVertically(DcMotion.spatialIntSize),
            exit = fadeOut(DcMotion.defaultEffects) + shrinkVertically(DcMotion.spatialIntSize),
        ) {
            PermissionCard(onRequestPermission)
        }
        AnimatedContent(
            targetState = state.filter to state.devices.isEmpty(),
            transitionSpec = {
                (fadeIn(tween(240, easing = DcMotion.fastOutSlowIn)) +
                    slideInVertically(tween(260, easing = DcMotion.fastOutSlowIn)) { it / 16 }) togetherWith
                    fadeOut(tween(160, easing = DcMotion.fastOutSlowIn))
            },
            label = "devices-content-transition",
            modifier = Modifier.weight(1f).fillMaxWidth(),
        ) { (_, isEmpty) ->
            if (isEmpty) {
                DcEmptyState(
                    title = "暂无设备",
                    description = if (state.permissionGranted) {
                        "安装并启用设备包后，已配对或已发现的设备会显示在这里"
                    } else {
                        "授予蓝牙权限后可发现附近的设备"
                    },
                    actionLabel = if (state.permissionGranted) null else "授予权限",
                    onAction = if (state.permissionGranted) null else onRequestPermission,
                )
            } else {
                LazyVerticalGrid(
                    // Exactly two compact cards per row; a fixed count keeps the artwork small on
                    // wide phones instead of stretching each card to fill the screen.
                    columns = GridCells.Fixed(2),
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(
                        start = DcSpacing.screenPadding,
                        end = DcSpacing.screenPadding,
                        top = DcSpacing.md,
                        bottom = DcSpacing.contentBottomInset,
                    ),
                    horizontalArrangement = Arrangement.spacedBy(DcSpacing.gridGutter),
                    verticalArrangement = Arrangement.spacedBy(DcSpacing.gridGutter),
                ) {
                    items(state.devices, key = { it.key }) { entry ->
                        DeviceCard(
                            entry = entry,
                            artwork = rememberArtwork(
                                { app?.artwork?.artworkFor(entry.mac, entry.definitionId) ?: artworkFor(entry.definitionId) },
                                entry.mac + "|" + entry.definitionId, entry.packageVersion + configs?.get(entry.key)?.revision,
                            ),
                            onClick = { onConnect(entry) },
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

@Composable
private fun PermissionCard(onRequestPermission: () -> Unit) {
    DcCard(
        modifier = Modifier.padding(horizontal = DcSpacing.screenPadding, vertical = DcSpacing.sm),
        containerColor = MaterialTheme.colorScheme.secondaryContainer,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(DcSpacing.sm)) {
            Text(
                "需要蓝牙权限",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
            )
            Text(
                "扫描与连接设备需要 BLUETOOTH_SCAN 与 BLUETOOTH_CONNECT；已安装的设备包列表仍然可见。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
            )
            Button(onClick = onRequestPermission) { Text("授权") }
        }
    }
}

@Composable
private fun DeviceCard(
    entry: DeviceEntry,
    artwork: ImageBitmap?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val statusColor = when (entry.state) {
        DeviceConnectionState.CONNECTED -> MaterialTheme.statusColors.running
        DeviceConnectionState.CONNECTING -> MaterialTheme.statusColors.warning
        DeviceConnectionState.ERROR -> MaterialTheme.statusColors.error
        DeviceConnectionState.DISCONNECTED -> MaterialTheme.statusColors.idle
    }
    val statusLabel = when (entry.state) {
        DeviceConnectionState.CONNECTED -> "已连接"
        DeviceConnectionState.CONNECTING -> "连接中"
        DeviceConnectionState.ERROR -> "连接失败"
        DeviceConnectionState.DISCONNECTED -> "未连接"
    }
    DcCard(modifier = modifier, onClick = onClick, contentPadding = PaddingValues(0.dp)) {
        Column {
            Box(
                Modifier
                    .fillMaxWidth()
                    .aspectRatio(1.4f)
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                contentAlignment = Alignment.Center,
            ) {
                if (artwork != null) {
                    Image(artwork, contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                } else {
                    Monogram(entry.packageDisplayName)
                }
                Column(
                    modifier = Modifier.align(Alignment.TopEnd).padding(DcSpacing.sm),
                    horizontalAlignment = Alignment.End,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Surface(
                        shape = DcShapes.pill,
                        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.88f),
                    ) {
                        DcStatusDot(
                            color = statusColor,
                            label = statusLabel,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        )
                    }
                    OverrideButton(entry.mac, compactIcon = true)
                }
            }
            Column(Modifier.padding(DcSpacing.sm), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    entry.name ?: entry.packageDisplayName,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    listOfNotNull(entry.author, entry.deviceType).joinToString(" · ").ifBlank { entry.packageId },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
internal fun Monogram(label: String) {
    val initial = label.trim().firstOrNull()?.uppercase() ?: "?"
    Box(
        Modifier
            .size(56.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.primaryContainer),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            initial,
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.onPrimaryContainer,
        )
    }
}

/** Loads artwork off the main thread; the provider caches, so repeated compositions are cheap. */
@Composable
fun rememberArtwork(provider: (String) -> ImageBitmap?, definitionId: String, version: String? = null): ImageBitmap? {
    val state by produceState<ImageBitmap?>(initialValue = null, definitionId, version) {
        value = withContext(Dispatchers.IO) { provider(definitionId) }
    }
    return state
}
