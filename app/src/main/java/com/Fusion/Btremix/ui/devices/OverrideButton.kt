package com.Fusion.Btremix.ui.devices

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.Fusion.Btremix.BtRemixApplication
import com.Fusion.Btremix.device.registry.*
import com.Fusion.Btremix.device.session.CompanionScanCandidate
import com.Fusion.Btremix.device.session.GattCompanionResolver
import com.Fusion.Btremix.fluidcloud.FluidCloudProtocol
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collect
import java.io.ByteArrayOutputStream

@Composable
internal fun OverrideButton(mac: String? = null, compactIcon: Boolean = false) {
    if (mac != null && mac.isBlank()) return
    val app = LocalContext.current.applicationContext as? BtRemixApplication ?: return
    var open by remember { mutableStateOf(false) }
    var address by remember(mac) { mutableStateOf(mac) }
    if (compactIcon) {
        Surface(
            modifier = Modifier
                .size(30.dp)
                .clip(CircleShape)
                .clickable(role = Role.Button, onClickLabel = "设备覆写设置") {
                    address = mac
                    open = true
                },
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.88f),
            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.Rounded.Tune,
                    contentDescription = "覆写设置",
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    } else {
        TextButton({ address = mac; open = true }) { Text(if (mac == null) "管理配对" else "覆写设置") }
    }
    if (!open) return
    val configs by app.overrides.state.collectAsState()
    val key = address?.uppercase()
    if (key == null) {
        val paired by app.deviceRegistry.paired.collectAsState()
        val devices by app.deviceRegistry.devices.collectAsState()
        LaunchedEffect(Unit) { app.deviceRegistry.refresh() }
        AlertDialog(onDismissRequest = { open = false }, title = { Text("已配对设备") }, text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                paired.forEach { device ->
                    val label = when {
                        configs[device.key]?.mode == OverrideMode.EXCLUDED -> "已排除"
                        devices.none { it.mac.equals(device.mac, true) } -> "未匹配"
                        else -> "已匹配"
                    }
                    TextButton({ address = device.key }) { Text("$label · ${device.name.orEmpty()}\n${device.mac}") }
                }
            }
        }, confirmButton = { TextButton({ open = false }) { Text("关闭") } })
        return
    }
    val installed by app.packageRepository.packages.collectAsState()
    val definitions = installed.flatMap { it.devicePackage.devices }
    var draft by remember(key) { mutableStateOf(configs[key] ?: DeviceOverride()) }
    var companionInput by remember(key) { mutableStateOf(configs[key]?.companionMac.orEmpty()) }
    var scanningCompanion by remember(key) { mutableStateOf(false) }
    var scanCandidates by remember(key) { mutableStateOf<List<CompanionScanCandidate>>(emptyList()) }
    var scanError by remember(key) { mutableStateOf<String?>(null) }
    var uri by remember(key) { mutableStateOf<android.net.Uri?>(null) }
    val picker = rememberLauncherForActivityResult(PickVisualMedia()) { if (it != null) uri = it }
    val scope = rememberCoroutineScope()
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }

    val companionTrimmed = companionInput.trim()
    val parsedCompanion = companionTrimmed.takeIf { it.isNotEmpty() }?.let { runCatching { overrideKey(it) }.getOrNull() }
    val companionValid = companionTrimmed.isEmpty() || (parsedCompanion != null && parsedCompanion != key)

    LaunchedEffect(scanningCompanion, key) {
        if (!scanningCompanion) return@LaunchedEffect
        scanError = null
        try {
            val seen = LinkedHashMap<String, CompanionScanCandidate>()
            app.gattCompanionResolver.scanCandidates(excludeAddress = key).collect { candidate ->
                seen[candidate.address] = candidate
                scanCandidates = seen.values
                    .sortedWith(
                        compareByDescending<CompanionScanCandidate> {
                            GattCompanionResolver.macMatchingByteCount(key, it.address)
                        }.thenByDescending { it.rssi },
                    )
                    .take(12)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Throwable) {
            scanError = e.message ?: "扫描失败"
            scanningCompanion = false
        }
    }

    fun save(reset: Boolean) {
        scanningCompanion = false
        saving = true
        val selected = uri.takeUnless { reset }
        val value = if (reset) DeviceOverride() else draft.copy(companionMac = parsedCompanion)
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val png = selected?.let {
                        val source = ImageDecoder.createSource(app.contentResolver, it)
                        val bitmap = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                            val scale = minOf(1f, 192f / maxOf(info.size.width, info.size.height))
                            decoder.setTargetSize((info.size.width * scale).toInt().coerceAtLeast(1),
                                (info.size.height * scale).toInt().coerceAtLeast(1))
                        }
                        val out = ByteArrayOutputStream()
                        check(bitmap.copy(Bitmap.Config.ARGB_8888, false).compress(Bitmap.CompressFormat.PNG, 100, out))
                        out.toByteArray().also { bytes -> require(bytes.size <= FluidCloudProtocol.MAX_INLINE_ICON_BYTES) }
                    }
                    app.overrides.save(key, value, png)
                    app.gattCompanionResolver.invalidate(key)
                }
                open = false
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                error = true
            } finally {
                saving = false
            }
        }
    }
    AlertDialog(onDismissRequest = { if (!saving) { scanningCompanion = false; open = false } }, title = { Text("设备覆写设置") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Text(key)
            OutlinedTextField(draft.customName.orEmpty(), { draft = draft.copy(customName = it.take(60)) },
                label = { Text("自定义昵称") }, singleLine = true)
            Row {
                TextButton({ picker.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly)) }) {
                    Text(if (uri != null || draft.customIconPath != null) "更换图标" else "选择图标")
                }
                TextButton({ uri = null; draft = draft.copy(customIconPath = null) }) { Text("清除图标") }
            }
            Spacer(Modifier.height(4.dp))
            OutlinedTextField(
                value = companionInput,
                onValueChange = { companionInput = it.take(17) },
                label = { Text("伴随 BLE 地址（可选）") },
                placeholder = { Text("例如 AA:BB:CC:DD:EE:FF") },
                isError = !companionValid,
                singleLine = true,
                supportingText = {
                    Text(
                        if (!companionValid) "请输入有效且不同于本设备的 MAC 地址"
                        else "双 MAC 耳机控制通道 BLE 地址，留空则自动查找",
                    )
                },
            )
            Row {
                TextButton(
                    onClick = { scanningCompanion = !scanningCompanion },
                    enabled = !saving,
                ) {
                    Text(if (scanningCompanion) "停止扫描" else "扫描附近 BLE")
                }
                TextButton(
                    onClick = { companionInput = "" },
                    enabled = !saving && companionInput.isNotBlank(),
                ) {
                    Text("清除")
                }
            }
            scanError?.let { msg ->
                Text(msg, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
            if (scanningCompanion || scanCandidates.isNotEmpty()) {
                if (scanningCompanion && scanCandidates.isEmpty()) {
                    Text("正在扫描附近 BLE 设备…", style = MaterialTheme.typography.bodySmall)
                }
                scanCandidates.take(8).forEach { candidate ->
                    TextButton(
                        onClick = {
                            companionInput = candidate.address.uppercase()
                            scanningCompanion = false
                        },
                        enabled = !saving,
                    ) {
                        Text("${candidate.name ?: "未命名"} · ${candidate.address} (${candidate.rssi} dBm)")
                    }
                }
            }
            Spacer(Modifier.height(4.dp))
            OverrideMode.entries.forEach { mode ->
                Row(
                    Modifier.fillMaxWidth().clickable { draft = draft.copy(mode = mode) },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(draft.mode == mode, { draft = draft.copy(mode = mode) })
                    Text(listOf("自动匹配", "手动绑定（启用定义后生效）", "排除托管")[mode.ordinal])
                }
            }
            if (draft.mode == OverrideMode.MANUAL) definitions.forEach { d ->
                TextButton({ draft = draft.copy(packageId = d.packageId, definitionId = d.definitionId) }) {
                    val selected = draft.packageId == d.packageId && draft.definitionId == d.definitionId
                    Text((if (selected) "✓ " else "") + d.displayName + " · " + d.packageId)
                }
            }
            if (error) Text("保存失败，请检查图片和可用空间", color = MaterialTheme.colorScheme.error)
            TextButton({ save(true) }, enabled = !saving) { Text("恢复默认") }
        }
    }, dismissButton = { TextButton({ scanningCompanion = false; open = false }, enabled = !saving) { Text("取消") } },
        confirmButton = {
            TextButton(
                { save(false) },
                enabled = !saving && companionValid && (draft.mode != OverrideMode.MANUAL ||
                    definitions.any { it.packageId == draft.packageId && it.definitionId == draft.definitionId }),
            ) { Text("保存") }
        })
}
