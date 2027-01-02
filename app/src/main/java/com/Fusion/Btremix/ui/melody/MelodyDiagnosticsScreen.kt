package com.Fusion.Btremix.ui.melody

import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import org.json.JSONObject
import org.json.JSONArray
import android.content.Intent
import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.Fusion.Btremix.BtRemixApplication
import com.Fusion.Btremix.BuildConfig
import com.Fusion.Btremix.melody.api.MelodyCallPolicy
import com.Fusion.Btremix.melody.bridge.MelodyDiagnosticStore
import com.Fusion.Btremix.melody.bridge.MelodyHostUpdateState
import com.Fusion.Btremix.melody.bridge.MelodyHostUpdateTracker
import com.Fusion.Btremix.melody.hook.anchor.MelodyAnchorCatalog
import com.Fusion.Btremix.ui.components.DcListGroup
import com.Fusion.Btremix.ui.components.DcListItem
import com.Fusion.Btremix.ui.components.DcCard
import com.Fusion.Btremix.ui.components.DcDivider
import com.Fusion.Btremix.ui.components.DcSectionHeader
import com.Fusion.Btremix.ui.theme.DcShapes
import com.Fusion.Btremix.ui.theme.DcSpacing
import java.io.File

private enum class DiagTab(val label: String) {
    HOST_UPDATE("宿主更新"),
    LOG("日志"),
}

/**
 * "Melody 诊断" (M5.4 D-28/D-29).
 *
 * The page is split into two tabs so the M6 host-update/anchor report and the forwarded diagnostic
 * events no longer share one scroll: [DiagTab.HOST_UPDATE] carries the anchor report and rescan
 * action, [DiagTab.LOG] carries the host-side capture switch plus the event buffer and its
 * share/clear actions - the dump is plain `evt=` lines, the same text `adb logcat -s BtRemixMelody`
 * would show. App-side log settings live with the 原始日志 viewer instead.
 */
@Composable
fun MelodyDiagnosticsScreen(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val app = context.applicationContext as? BtRemixApplication
    var tab by remember { mutableStateOf(DiagTab.HOST_UPDATE) }
    var message by remember { mutableStateOf<String?>(null) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val counts by MelodyDiagnosticStore.counts.collectAsState()
    val managedMacs = app?.melodySupport?.managedMacsFlow?.collectAsState()?.value ?: emptyList()
    val diagnosticsEnabled = app?.moduleStatus?.diagnosticsEnabled?.collectAsState()?.value ?: false
    val transportV2Enabled = app?.moduleStatus?.transportV2Enabled?.collectAsState()?.value ?: true
    val hostUpdate by MelodyHostUpdateTracker.state.collectAsState()

    Column(modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            DiagTab.entries.forEach { entry ->
                FilterChip(
                    selected = tab == entry,
                    onClick = { tab = entry },
                    label = { Text(entry.label) },
                    shape = DcShapes.pill,
                )
            }
        }
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            when (tab) {
                DiagTab.HOST_UPDATE -> HostUpdatePage(
                    state = hostUpdate,
                    managedMacs = managedMacs,
                    onRescan = {
                        MelodyHostUpdateTracker.requestRescan(context)
                        message = "已清除锚点缓存；下次打开 Melody 时重新定位"
                    },
                    message = message,
                )

                DiagTab.LOG -> LogPage(
                    diagnosticsEnabled = diagnosticsEnabled,
                    onToggleDiagnostics = { app?.moduleStatus?.setDiagnosticsEnabled(it) },
                    transportV2Enabled = transportV2Enabled,
                    onToggleTransportV2 = { app?.moduleStatus?.setTransportV2Enabled(it) },
                    buffered = counts.buffered,
                    dropped = counts.dropped,
                    message = message,
                    onExport = {
                        if (app != null) scope.launch {
                            try {
                                val file = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { exportZip(app) }
                                val uri = androidx.core.content.FileProvider.getUriForFile(app, app.packageName + ".diagnostics", file)
                                val intent = Intent(Intent.ACTION_SEND).apply {
                                    type = "application/zip"
                                    putExtra(Intent.EXTRA_STREAM, uri)
                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                }
                                context.startActivity(Intent.createChooser(intent, "分享诊断包"))
                                message = "已生成脱敏诊断包"
                            } catch (_: Exception) {
                                message = "生成或分享诊断包失败"
                            }
                        }
                    },
                    onClear = {
                        MelodyDiagnosticStore.clear()
                        message = "已清空缓冲"
                    },
                )
            }
        }
    }
}

/** 宿主更新 / 锚点: which Melody build was seen, whether the anchors re-located, and a rescan action. */
@Composable
private fun HostUpdatePage(
    state: MelodyHostUpdateState?,
    managedMacs: List<String>,
    onRescan: () -> Unit,
    message: String?,
) {
    HostUpdateSection(state = state, onRescan = onRescan)
    val context = LocalContext.current
    OutlinedButton(onClick = {
        val copied = runCatching {
            val summary = anchorSummary(context)
            val clipboard = requireNotNull(context.getSystemService(android.content.ClipboardManager::class.java))
            clipboard.setPrimaryClip(android.content.ClipData.newPlainText("Melody", summary))
        }.isSuccess
        android.widget.Toast.makeText(context, if (copied) "已复制锚点诊断摘要" else "复制失败", android.widget.Toast.LENGTH_SHORT).show()
    }) { Text("复制锚点诊断摘要") }
    DcCard {
        Column(verticalArrangement = Arrangement.spacedBy(DcSpacing.xs)) {
            KeyValue("宿主包", MelodyCallPolicy.HOST_PACKAGE)
            KeyValue("托管设备", if (managedMacs.isEmpty()) "无" else managedMacs.joinToString(", "))
        }
    }
    message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
}

/** 日志: the host-side capture switch, the forwarded-event buffer, and the share/clear actions. */
@Composable
private fun LogPage(
    diagnosticsEnabled: Boolean,
    onToggleDiagnostics: (Boolean) -> Unit,
    transportV2Enabled: Boolean,
    onToggleTransportV2: (Boolean) -> Unit,
    buffered: Int,
    dropped: Int,
    message: String?,
    onExport: () -> Unit,
    onClear: () -> Unit,
) {
    DcSectionHeader(title = "诊断")
    DcListGroup {
        DcListItem(
            title = "诊断采集",
            subtitle = "已连接的宿主会同步开关，未连接时将在下次连接时同步",
            trailing = { Switch(checked = diagnosticsEnabled, onCheckedChange = onToggleDiagnostics) },
        )
        DcListItem(
            title = "IPC 传输 v2（共享内存）",
            subtitle = "默认开启；关闭后重启宿主可回退至旧版 IMelodyBridge 通道",
            trailing = { Switch(checked = transportV2Enabled, onCheckedChange = onToggleTransportV2) },
        )
    }

    DcSectionHeader(title = "事件缓冲")
    Text(
        "开启后记录 Melody 宿主回传的连接、重定向、锚点和版本检查事件。" +
            "若一直为 0，请确认模块已在 Melody 生效，并连接受管理的设备后打开耳机面板。",
        style = MaterialTheme.typography.bodySmall,
    )
    KeyValue("缓冲事件", "$buffered 条（已丢弃 $dropped 条）")
    message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Button(onClick = onExport) { Text("导出诊断包 (.zip)") }
        OutlinedButton(onClick = onClear) { Text("清空") }
    }
    Text(
        "包含脱敏日志、锚点及包状态，分享前请检查日志内容。",
        style = MaterialTheme.typography.bodySmall,
    )
    Text(
        "关闭采集会保留已有事件。缓冲仅保存在内存中，重启本应用前请先导出。",
        style = MaterialTheme.typography.bodySmall,
    )
}

@Composable
private fun KeyValue(key: String, value: String) {
    Row(Modifier.fillMaxWidth()) {
        Text(key, Modifier.weight(0.35f), style = MaterialTheme.typography.bodyMedium)
        Text(
            value,
            Modifier.weight(0.65f),
            style = MaterialTheme.typography.bodyMedium,
            fontFamily = FontFamily.Monospace,
        )
    }
}

/**
 * M6 "宿主更新 / 锚点" block: shows which Melody build was seen, whether the anchors were re-located,
 * and - when something failed - which feature is degraded, by human label. The rescan action clears the
 * persisted report so the next host start pays for a full DexKit pass again.
 */
@Composable
private fun HostUpdateSection(state: MelodyHostUpdateState?, onRescan: () -> Unit) {
    DcDivider()
    Text("宿主更新 / 锚点", style = MaterialTheme.typography.titleMedium)
    if (state == null) {
        Text("未检测到 com.oplus.melody（未安装或读不到）。", style = MaterialTheme.typography.bodySmall)
        return
    }
    val status = when {
        state.awaitingHost -> "已检测到更新，等待宿主启动后重新定位"
        state.updateDetected -> "已检测到更新；锚点已重新定位"
        state.resolved -> "锚点已就绪（安装未变化）"
        else -> "尚未收到锚点报告（打开一次 Melody 详情页）"
    }
    DcCard {
        Column(verticalArrangement = Arrangement.spacedBy(DcSpacing.xs)) {
            KeyValue("宿主版本", state.version ?: "读不到")
            KeyValue("上次提示版本", state.previousVersion ?: "-")
            KeyValue("安装指纹", state.installId)
            KeyValue("适配状态", status)
            if (state.resolved) {
                KeyValue("锚点命中", "${state.hits}/${state.total}")
                state.report?.processes?.forEach { process ->
                    KeyValue("· ${process.processName.substringAfterLast('.')}", "${process.hits}/${process.total}")
                }
            }
        }
    }
    if (state.missingIds.isNotEmpty()) {
        Text("未命中（对应功能降级）：", style = MaterialTheme.typography.bodySmall)
        state.missingIds.forEach { id ->
            Text("· ${MelodyAnchorCatalog.labelOf(id)}  ($id)", style = MaterialTheme.typography.bodySmall)
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        OutlinedButton(onClick = onRescan) { Text("重新扫描锚点") }
    }
}

internal fun anchorSummary(context: android.content.Context): String {
    val hosts = JSONObject()
    for (pkg in com.Fusion.Btremix.melody.api.MelodyAnchorBroadcast.TRUSTED_HOSTS) {
        val info = runCatching { context.packageManager.getPackageInfo(pkg, 0) }.getOrNull()
        val report = com.Fusion.Btremix.melody.bridge.MelodyAnchorStore.read(context, pkg)
        val host = JSONObject()
            .put("versionName", info?.versionName ?: report?.version ?: JSONObject.NULL)
            .put("versionCode", info?.longVersionCode ?: JSONObject.NULL)
            .put("installId", report?.installId ?: JSONObject.NULL)
        val processes = JSONObject()
        for (process in report?.processes.orEmpty()) {
            val rows = org.json.JSONArray()
            for (entry in process.anchors) {
                rows.put(JSONObject().put("id", entry.id).put("level", entry.level.wire)
                    .put("class", entry.className ?: JSONObject.NULL).put("candidates", entry.candidates)
                    .put("members", JSONObject(entry.members.mapValues { it.value.substringAfter("->") })))
            }
            processes.put(process.processName, JSONObject().put("hits", process.hits)
                .put("missing", process.misses.size).put("anchors", rows))
        }
        hosts.put(pkg, host.put("processes", processes))
    }
    return hosts.toString()
}

internal fun redactMac(text: String): String =
    Regex("(?i)(?:[0-9a-f]{2}[:-]){5}[0-9a-f]{2}|(?<![0-9a-f])[0-9a-f]{12}(?![0-9a-f])")
        .replace(text) { match ->
            match.value.filter { it.isLetterOrDigit() }.take(6).uppercase().chunked(2).joinToString(":") + ":**:**:**"
        }

private suspend fun exportZip(app: BtRemixApplication): File {
    val versions = JSONObject()
    val anchors = JSONObject()
    com.Fusion.Btremix.core.hook.ScopeRestarter.DEFAULT_SCOPES.forEach { id ->
        val version = runCatching { app.packageManager.getPackageInfo(id, 0) }.getOrNull()
        versions.put(id, version?.let { "${it.versionName} (${it.longVersionCode})" } ?: "未安装或不可见")
        com.Fusion.Btremix.melody.bridge.MelodyAnchorStore.read(app, id)?.let {
            anchors.put(id, JSONObject(com.Fusion.Btremix.melody.api.MelodyAnchorReport.encode(it)))
        }
    }
    val hook = app.hookGateway.state.value
    anchors.put("hits", hook.coverage.hits).put("total", hook.coverage.total)
        .put("missing", JSONArray(hook.missingAnchorIds))
    val summary = JSONObject().put("versionName", BuildConfig.VERSION_NAME).put("versionCode", BuildConfig.VERSION_CODE)
        .put("android", Build.VERSION.RELEASE).put("model", Build.MODEL).put("systemBuild", Build.DISPLAY)
        .put("systemVersion", com.Fusion.Btremix.platform.systemVersion())
        .put("module", app.moduleStatus.status.value.status.name).put("hosts", versions)
        .put("keepAliveBound", com.Fusion.Btremix.keepalive.BluetoothKeepAliveService.isBound())
    val packages = JSONObject().put("devices", JSONArray(app.packageRepository.packages.value.map {
        JSONObject().put("id", it.packageId).put("version", it.devicePackage.version).put("enabled", it.enabled)
            .put("disabledModels", JSONArray(it.disabledDeviceIds))
    })).put("drivers", JSONArray(app.driverRepository.drivers.value.map {
        JSONObject().put("id", it.driverId).put("version", it.version).put("enabled", true)
    })).put("overrides", JSONArray(app.overrides.state.value.map { (mac, item) ->
        JSONObject().put("mac", mac).put("mode", item.mode.name).put("definitionId", item.definitionId)
            .put("hasIcon", item.customIconPath != null).put("hasName", item.customName != null)
            .put("hasCompanionMac", item.companionMac != null)
    }))
    val dir = File(app.cacheDir, "diagnostics").apply { mkdirs() }
    dir.listFiles()?.filter { it.lastModified() < System.currentTimeMillis() - 86400000 }?.forEach { it.delete() }
    val file = File.createTempFile("diagnostics-", ".zip", dir)
    writeDiagnostics(file, mapOf(
        "summary.json" to summary.toString(2),
        "anchors.json" to anchors.toString(2),
        "packages.json" to packages.toString(2),
        "melody_events.log" to MelodyDiagnosticStore.snapshot().joinToString("\n"),
        "app_logs.log" to app.logger.entries.first().joinToString("\n"),
    ))
    return file
}

internal fun writeDiagnostics(file: File, entries: Map<String, String>) {
    java.util.zip.ZipOutputStream(file.outputStream().buffered()).use { zip ->
        entries.forEach { (name, content) ->
            zip.putNextEntry(java.util.zip.ZipEntry(name))
            zip.write(redactMac(content).toByteArray())
            zip.closeEntry()
        }
    }
}
