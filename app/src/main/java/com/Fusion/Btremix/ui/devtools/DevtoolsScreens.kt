package com.Fusion.Btremix.ui.devtools

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Divider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.Fusion.Btremix.ui.explorer.ConnectionDetails
import com.Fusion.Btremix.ui.explorer.DeviceList
import com.Fusion.Btremix.ui.explorer.ExplorerViewModel
import com.Fusion.Btremix.ui.melody.MelodyDiagnosticsScreen
import com.Fusion.Btremix.ui.studio.DefinitionStudioScreen
import com.Fusion.Btremix.ui.studio.StudioViewModel
import com.Fusion.Btremix.ui.theme.DcSpacing

/**
 * Developer tools (D-UI-1): Explorer, Studio and Melody diagnostics, reached from
 * `Settings → 开发者` instead of the first-level tabs.
 *
 * These wrappers reuse the existing screens verbatim rather than rewriting them; only the entry
 * point changed.
 */
@Composable
fun ExplorerScreen(
    viewModel: ExplorerViewModel,
    modifier: Modifier = Modifier,
    onOpenInStudio: (String) -> Unit = {},
    onOpenLogSettings: (() -> Unit)? = null,
) {
    val state by viewModel.state.collectAsState()
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        viewModel.updatePermissionStatus { permission ->
            ContextCompat.checkSelfPermission(context, permission) == android.content.pm.PackageManager.PERMISSION_GRANTED
        }
    }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.updatePermissionStatus { permission ->
                    ContextCompat.checkSelfPermission(context, permission) == android.content.pm.PackageManager.PERMISSION_GRANTED
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    Column(modifier.fillMaxSize().padding(horizontal = DcSpacing.screenPadding)) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = DcSpacing.xs, bottom = DcSpacing.sm),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                if (state.connectedDevice == null) "BLE 调试台 · 扫描 / Raw AD / 直连" else "BLE 调试台 · 实时会话",
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (state.connectedDevice == null) {
                Button(onClick = {
                    if (state.permissionGranted) viewModel.toggleScan()
                    else permissionLauncher.launch(viewModel.requiredPermissions())
                }) { Text(if (state.scanning) "停止扫描" else "扫描") }
            } else {
                OutlinedButton(onClick = viewModel::disconnect) { Text("断开连接") }
            }
        }
        state.error?.let { message ->
            Surface(color = MaterialTheme.colorScheme.errorContainer, shape = MaterialTheme.shapes.large) {
                Row(Modifier.fillMaxWidth().padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(message, Modifier.weight(1f), color = MaterialTheme.colorScheme.onErrorContainer, style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = viewModel::clearError) { Text("关闭") }
                }
            }
            Spacer(Modifier.height(8.dp))
        }
        if (!state.permissionGranted) {
            Text(
                "需要蓝牙权限才能搜索并连接附近设备。",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
            )
            TextButton(onClick = { permissionLauncher.launch(viewModel.requiredPermissions()) }) { Text("授予权限") }
        }
        if (state.connectedDevice == null) {
            DeviceList(
                state = state,
                onConnect = { viewModel.connect(it, rawOnly = false) },
                onConnectRaw = { viewModel.connect(it, rawOnly = true) },
                onQueryChange = viewModel::setScanQuery,
                onToggleHideUnnamed = viewModel::toggleHideUnnamed,
                onMinRssiChange = viewModel::setMinRssi,
                onToggleOnlyMatched = viewModel::toggleOnlyMatched,
                onToggleSortLocked = viewModel::toggleSortLocked,
                onSourceChange = viewModel::setScanSource,
                onTogglePin = viewModel::togglePinDevice,
                onConnectByMac = { mac -> viewModel.connectByMac(mac, rawOnly = true) },
                modifier = Modifier.weight(1f),
            )
        } else {
            ConnectionDetails(
                state = state,
                onRead = viewModel::read,
                onWrite = viewModel::write,
                onToggleNotifications = viewModel::toggleNotifications,
                onAction = viewModel::executeAction,
                onSelectView = viewModel::setView,
                onClearActionError = viewModel::clearActionError,
                onMonitorQuery = viewModel::setMonitorQuery,
                onClearMonitor = viewModel::clearMonitor,
                onWriteBytes = viewModel::writeBytes,
                onReadDescriptor = viewModel::readDescriptor,
                onReadAllReadable = viewModel::readAllReadable,
                onSubscribeAllNotifiable = viewModel::subscribeAllNotifiable,
                onUnsubscribeAll = viewModel::unsubscribeAll,
                onRequestMtu = viewModel::requestMtu,
                onRefreshRssi = viewModel::refreshRssi,
                onSetPriority = viewModel::setConnectionPriority,
                onToggleMonitorDirection = viewModel::toggleMonitorDirection,
                onToggleMonitorPaused = viewModel::toggleMonitorPaused,
                onToggleMonitorDiff = viewModel::toggleMonitorShowDiff,
                onSavePreset = viewModel::savePreset,
                onDeletePreset = viewModel::deletePreset,
                onClearLogs = viewModel::clearLogs,
                onOpenLogSettings = onOpenLogSettings,
                onGenerateToStudio = { onOpenInStudio(viewModel.generateDefinitionSkeleton()) },
                onClearStatusMessage = viewModel::clearStatusMessage,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
fun StudioScreen(viewModel: StudioViewModel, modifier: Modifier = Modifier) {
    val state by viewModel.state.collectAsState()
    DefinitionStudioScreen(
        state = state,
        onEditorChange = viewModel::updateEditor,
        onValidate = { viewModel.validate() },
        onChangeGate = viewModel::changeGate,
        onResetGates = viewModel::resetGates,
        onSaveDraft = viewModel::saveDraft,
        onLoadDraft = viewModel::loadDraft,
        onDeleteDraft = viewModel::deleteDraft,
        onToggleSimulation = {
            if (state.simulator == null) viewModel.startSimulation() else viewModel.stopSimulation()
        },
        onAction = viewModel::runSimulatorAction,
        onSelectTarget = viewModel::selectNotifyTarget,
        onNotificationHex = viewModel::setNotificationHex,
        onInject = viewModel::injectNotification,
        onExport = viewModel::export,
        onDismissMessage = viewModel::dismissMessage,
        onSelectTab = viewModel::selectTab,
        onJumpToFinding = viewModel::jumpToFinding,
        onPatch = viewModel::applyVisualPatch,
        onUndo = viewModel::undo,
        onRedo = viewModel::redo,
        onFormatJson = viewModel::formatJson,
        onSelectTemplate = viewModel::loadTemplate,
        onSelectInstalledPackage = viewModel::loadFromInstalledPackage,
        onImportJson = viewModel::importJson,
        onImportFixture = viewModel::importFixture,
        onInstallToApp = viewModel::installToApp,
        onDismissInstallConflict = viewModel::dismissInstallConflict,
        onTogglePreviewScope = viewModel::togglePreviewScope,
        modifier = modifier,
    )
}

@Composable
fun MelodyDiagnosticsRoute(modifier: Modifier = Modifier) {
    MelodyDiagnosticsScreen(modifier)
}
