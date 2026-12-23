package com.Fusion.Btremix.ui.shell

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.Fusion.Btremix.BtRemixApplication
import com.Fusion.Btremix.core.hook.ScopeRestarter
import kotlinx.coroutines.flow.*

@Composable
internal fun RestartDialog(dismiss: () -> Unit, confirm: (Set<String>) -> Unit) {
    var selected by remember { mutableStateOf(ScopeRestarter.DEFAULT_SCOPES.toSet()) }
    val risk = ScopeRestarter.targets.any { it.packageName in selected && it.warning != null }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text("重启作用域") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                ScopeRestarter.targets.forEach { target ->
                    Row(Modifier.padding(vertical = 6.dp)) {
                        val id = target.packageName
                        Checkbox(id in selected, { selected = if (it) selected + id else selected - id })
                        Column {
                            Text(target.title)
                            Text(id, style = MaterialTheme.typography.labelSmall)
                            Text(target.purpose)
                            target.warning?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                        }
                    }
                }
            }
        },
        dismissButton = { TextButton(dismiss) { Text("取消") } },
        confirmButton = {
            TextButton({ confirm(selected) }, enabled = selected.isNotEmpty()) {
                Text("确认重启 (已选 ${selected.size} 项)",
                    color = if (risk) MaterialTheme.colorScheme.error else androidx.compose.ui.graphics.Color.Unspecified)
            }
        },
    )
}

@Composable
internal fun ConfigurationNotice(app: BtRemixApplication, restart: () -> Unit) {
    val context = LocalContext.current
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(app) {
        combine(app.packageRepository.packages, app.driverRepository.drivers, app.overrides.state) { a, b, c -> Triple(a, b, c) }
            .drop(1).collectLatest {
                visible = false
                kotlinx.coroutines.delay(650)
                visible = true
                kotlinx.coroutines.delay(6500)
                visible = false
            }
    }
    if (visible) androidx.compose.ui.window.Popup(alignment = androidx.compose.ui.Alignment.BottomCenter) {
        Surface(Modifier.navigationBarsPadding().padding(12.dp), shape = MaterialTheme.shapes.large,
            tonalElevation = 8.dp, shadowElevation = 6.dp) {
            Column(Modifier.padding(14.dp)) {
                Text("设备配置已变更，建议重启蓝牙或相关作用域以刷新缓存")
                Row {
                    TextButton({
                        visible = false
                        context.startActivity(android.content.Intent(android.provider.Settings.ACTION_BLUETOOTH_SETTINGS))
                    }) { Text("蓝牙设置") }
                    TextButton({ visible = false; restart() }) { Text("重启作用域") }
                }
            }
        }
    }
}
