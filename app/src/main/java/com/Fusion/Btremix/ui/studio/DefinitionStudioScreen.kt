package com.Fusion.Btremix.ui.studio

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Redo
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.AutoAwesomeMosaic
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.FolderCopy
import androidx.compose.material.icons.rounded.InstallMobile
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.Fusion.Btremix.definition.json.JsonValue
import com.Fusion.Btremix.definition.validator.ValidationSeverity
import com.Fusion.Btremix.device.runtime.DeviceAction
import com.Fusion.Btremix.ui.components.DcCard
import com.Fusion.Btremix.ui.theme.DcShapes
import com.Fusion.Btremix.ui.theme.DcSpacing
import com.Fusion.Btremix.ui.theme.statusColors

/**
 * Definition Studio v2: Visual + Lossless JSON-AST bidirectional workbench.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DefinitionStudioScreen(
    state: StudioUiState,
    onEditorChange: (String) -> Unit,
    onValidate: () -> Unit,
    onSaveDraft: (String) -> Unit,
    onLoadDraft: (String) -> Unit,
    onDeleteDraft: (String) -> Unit,
    onToggleSimulation: () -> Unit,
    onAction: (DeviceAction) -> Unit,
    onSelectTarget: (Int) -> Unit,
    onNotificationHex: (String) -> Unit,
    onInject: () -> Unit,
    onExport: (Uri) -> Unit,
    onDismissMessage: () -> Unit,
    modifier: Modifier = Modifier,
    onChangeGate: (String, String) -> Unit = { _, _ -> },
    onResetGates: () -> Unit = {},
    onSelectTab: (StudioTab) -> Unit = {},
    onJumpToFinding: (String) -> Unit = {},
    onPatch: ((JsonValue.Object) -> JsonValue.Object) -> Unit = {},
    onUndo: () -> Unit = {},
    onRedo: () -> Unit = {},
    onFormatJson: () -> Unit = {},
    onSelectTemplate: (String) -> Unit = {},
    onSelectInstalledPackage: (String) -> Unit = {},
    onImportJson: (Uri) -> Unit = {},
    onImportFixture: (Uri) -> Unit = {},
    onInstallToApp: (Boolean) -> Unit = {},
    onDismissInstallConflict: () -> Unit = {},
    onTogglePreviewScope: () -> Unit = {},
) {
    var showDraftsSheet by remember { mutableStateOf(false) }
    var showTemplatesSheet by remember { mutableStateOf(false) }
    var showFindingsSheet by remember { mutableStateOf(false) }
    var showExportMenu by remember { mutableStateOf(false) }

    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null) onExport(uri)
    }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) onImportJson(uri)
    }
    val fixtureLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) onImportFixture(uri)
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = DcSpacing.screenPadding),
        verticalArrangement = Arrangement.spacedBy(DcSpacing.sm),
    ) {
        // Compact Workbench Header
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = DcSpacing.xs),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    state.definitionId?.let { "$it · v${state.version}" } ?: "未命名定义",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                ValidationStatusPill(
                    state = state,
                    onClick = {
                        onValidate()
                        if (state.errorCount > 0 || state.warningCount > 0) showFindingsSheet = true
                    },
                )
            }

            IconButton(onClick = onUndo, enabled = state.canUndo, modifier = Modifier.size(34.dp)) {
                Icon(Icons.AutoMirrored.Rounded.Undo, contentDescription = "撤销", modifier = Modifier.size(20.dp))
            }
            IconButton(onClick = onRedo, enabled = state.canRedo, modifier = Modifier.size(34.dp)) {
                Icon(Icons.AutoMirrored.Rounded.Redo, contentDescription = "重做", modifier = Modifier.size(20.dp))
            }
            IconButton(onClick = { showTemplatesSheet = true }, modifier = Modifier.size(34.dp)) {
                Icon(Icons.Rounded.AutoAwesomeMosaic, contentDescription = "模板与导入", modifier = Modifier.size(20.dp))
            }
            IconButton(onClick = { showDraftsSheet = true }, modifier = Modifier.size(34.dp)) {
                Icon(Icons.Rounded.FolderCopy, contentDescription = "草稿箱", modifier = Modifier.size(20.dp))
            }
            Box {
                IconButton(onClick = { showExportMenu = true }, modifier = Modifier.size(34.dp)) {
                    Icon(Icons.Rounded.MoreVert, contentDescription = "安装与导出", modifier = Modifier.size(20.dp))
                }
                DropdownMenu(expanded = showExportMenu, onDismissRequest = { showExportMenu = false }) {
                    DropdownMenuItem(
                        text = { Text("安装到本机 BtRemix") },
                        leadingIcon = { Icon(Icons.Rounded.InstallMobile, contentDescription = null) },
                        enabled = state.definitionId != null,
                        onClick = {
                            showExportMenu = false
                            onInstallToApp(false)
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("导出 .dcpkg 文件") },
                        leadingIcon = { Icon(Icons.Rounded.FileDownload, contentDescription = null) },
                        enabled = state.definitionId != null,
                        onClick = {
                            showExportMenu = false
                            exportLauncher.launch("${state.definitionId}-${state.version}.dcpkg")
                        },
                    )
                }
            }
        }

        state.message?.let { message ->
            Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = MaterialTheme.shapes.large) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = DcSpacing.md, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        message,
                        Modifier.weight(1f),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                    TextButton(onClick = onDismissMessage) { Text("好") }
                }
            }
        }

        // 6-Tab Workspace Bar
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            StudioTab.entries.forEach { tab ->
                val selected = state.activeTab == tab
                Surface(
                    onClick = { onSelectTab(tab) },
                    shape = DcShapes.pill,
                    color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHighest,
                ) {
                    Text(
                        text = tab.label,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                        style = MaterialTheme.typography.labelLarge,
                        color = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        // Active Tab Body
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            when (state.activeTab) {
                StudioTab.INFO -> VisualOrSyntaxFallback(
                    parsedRoot = state.parsedRoot,
                    syntaxError = state.jsonParseError,
                    onJumpToCode = { onSelectTab(StudioTab.CODE) },
                ) { root ->
                    StudioManifestTab(root = root, onPatch = onPatch)
                }
                StudioTab.PROTOCOL -> VisualOrSyntaxFallback(
                    parsedRoot = state.parsedRoot,
                    syntaxError = state.jsonParseError,
                    onJumpToCode = { onSelectTab(StudioTab.CODE) },
                ) { root ->
                    StudioProtocolTab(
                        root = root,
                        onPatch = onPatch,
                        onJumpToCode = { onSelectTab(StudioTab.CODE) },
                    )
                }
                StudioTab.LOGIC -> VisualOrSyntaxFallback(
                    parsedRoot = state.parsedRoot,
                    syntaxError = state.jsonParseError,
                    onJumpToCode = { onSelectTab(StudioTab.CODE) },
                ) { root ->
                    StudioLogicTab(
                        root = root,
                        onPatch = onPatch,
                        onJumpToCode = { onSelectTab(StudioTab.CODE) },
                    )
                }
                StudioTab.UI -> VisualOrSyntaxFallback(
                    parsedRoot = state.parsedRoot,
                    syntaxError = state.jsonParseError,
                    onJumpToCode = { onSelectTab(StudioTab.CODE) },
                ) { root ->
                    StudioUiDesignerTab(root = root, onPatch = onPatch)
                }
                StudioTab.PREVIEW -> StudioPreviewTab(
                    state = state,
                    onToggleSimulation = onToggleSimulation,
                    onImportFixture = { fixtureLauncher.launch(arrayOf("*/*")) },
                    onTogglePreviewScope = onTogglePreviewScope,
                    onAction = onAction,
                    onChangeGate = onChangeGate,
                    onResetGates = onResetGates,
                    onSelectTarget = onSelectTarget,
                    onNotificationHex = onNotificationHex,
                    onInject = onInject,
                )
                StudioTab.CODE -> StudioCodeTab(
                    state = state,
                    onEditorChange = onEditorChange,
                    onValidate = onValidate,
                    onFormat = onFormatJson,
                )
            }
        }
    }

    if (showDraftsSheet) {
        StudioDraftsSheet(
            drafts = state.drafts,
            onDismiss = { showDraftsSheet = false },
            onSaveDraft = onSaveDraft,
            onLoadDraft = onLoadDraft,
            onDeleteDraft = onDeleteDraft,
        )
    }

    if (showTemplatesSheet) {
        StudioTemplatesSheet(
            installedPackages = state.installedPackages,
            onDismiss = { showTemplatesSheet = false },
            onSelectTemplate = onSelectTemplate,
            onSelectInstalledPackage = onSelectInstalledPackage,
            onImportJsonFile = { importLauncher.launch(arrayOf("application/json", "text/plain", "*/*")) },
        )
    }

    if (showFindingsSheet) {
        ValidationFindingsSheet(
            state = state,
            onDismiss = { showFindingsSheet = false },
            onJump = { path ->
                showFindingsSheet = false
                onJumpToFinding(path)
            },
        )
    }

    state.pendingInstallConflict?.let { conflictId ->
        AlertDialog(
            onDismissRequest = onDismissInstallConflict,
            title = { Text("覆盖已安装定义包？") },
            text = { Text("设备定义包「$conflictId」已存在，是否用当前 Studio 版本覆盖安装？") },
            confirmButton = {
                Button(onClick = { onInstallToApp(true) }) { Text("覆盖安装") }
            },
            dismissButton = {
                TextButton(onClick = onDismissInstallConflict) { Text("取消") }
            },
        )
    }
}

@Composable
private fun VisualOrSyntaxFallback(
    parsedRoot: JsonValue.Object?,
    syntaxError: String?,
    onJumpToCode: () -> Unit,
    content: @Composable (JsonValue.Object) -> Unit,
) {
    if (parsedRoot != null) {
        content(parsedRoot)
    } else {
        DcCard(Modifier.fillMaxWidth()) {
            Column(verticalArrangement = Arrangement.spacedBy(DcSpacing.sm)) {
                Text("JSON 语法无法解析", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.error)
                Text(syntaxError ?: "请检查括号、引号或逗号格式", style = MaterialTheme.typography.bodySmall)
                OutlinedButton(onClick = onJumpToCode) { Text("前往源码页修复") }
            }
        }
    }
}

@Composable
private fun ValidationStatusPill(state: StudioUiState, onClick: () -> Unit) {
    val errCount = state.errorCount
    val warnCount = state.warningCount
    val (bg, fg, icon, text) = when {
        errCount > 0 -> Quad(
            MaterialTheme.colorScheme.errorContainer,
            MaterialTheme.colorScheme.onErrorContainer,
            Icons.Rounded.ErrorOutline,
            "$errCount 个错误" + if (warnCount > 0) " · $warnCount 警告" else "",
        )
        warnCount > 0 -> Quad(
            MaterialTheme.statusColors.warning.copy(alpha = 0.16f),
            MaterialTheme.statusColors.warning,
            Icons.Rounded.WarningAmber,
            "$warnCount 个警告",
        )
        else -> Quad(
            MaterialTheme.statusColors.running.copy(alpha = 0.16f),
            MaterialTheme.statusColors.running,
            Icons.Rounded.CheckCircle,
            "校验通过 · Schema v${state.schemaVersion ?: 2}",
        )
    }

    Surface(
        onClick = onClick,
        shape = DcShapes.pill,
        color = bg,
        modifier = Modifier.padding(top = 2.dp),
    ) {
        Row(
            Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(icon, contentDescription = null, tint = fg, modifier = Modifier.size(14.dp))
            Text(text, style = MaterialTheme.typography.labelSmall, color = fg)
        }
    }
}

private data class Quad<A, B, C, D>(val a: A, val b: B, val c: C, val d: D)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ValidationFindingsSheet(
    state: StudioUiState,
    onDismiss: () -> Unit,
    onJump: (String) -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = DcSpacing.screenPadding)
                .padding(bottom = DcSpacing.xl),
            verticalArrangement = Arrangement.spacedBy(DcSpacing.sm),
        ) {
            Text("校验诊断详情 (点击定位)", style = MaterialTheme.typography.titleMedium)
            state.errors.forEach { err ->
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.errorContainer,
                    modifier = Modifier.fillMaxWidth().clickable { onJump("$") },
                ) {
                    Text(err, Modifier.padding(10.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onErrorContainer)
                }
            }
            state.findings.forEach { finding ->
                val isErr = finding.severity == ValidationSeverity.ERROR
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = if (isErr) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier.fillMaxWidth().clickable { onJump(finding.path) },
                ) {
                    Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            "${if (isErr) "错误" else "警告"} · ${finding.path}",
                            style = MaterialTheme.typography.labelMedium,
                            fontFamily = FontFamily.Monospace,
                            color = if (isErr) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.statusColors.warning,
                        )
                        Text(
                            finding.message,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (isErr) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            }
        }
    }
}
