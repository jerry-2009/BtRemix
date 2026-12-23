package com.Fusion.Btremix.ui.definitions

import androidx.compose.animation.animateContentSize
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import com.Fusion.Btremix.definition.repo.RepoDeviceEntry
import com.Fusion.Btremix.definition.repo.RepoError
import com.Fusion.Btremix.definition.repo.RepoPackageKind
import com.Fusion.Btremix.definition.repo.RepoSourceConfig
import com.Fusion.Btremix.definition.repo.RepoSourceSnapshot
import com.Fusion.Btremix.definition.repo.RepoUrls
import com.Fusion.Btremix.ui.components.DcCard
import com.Fusion.Btremix.ui.components.DcEmptyState
import com.Fusion.Btremix.ui.components.DcErrorState
import com.Fusion.Btremix.ui.components.DcFilterChips
import com.Fusion.Btremix.ui.components.DcLoadingState
import com.Fusion.Btremix.ui.components.DcRefreshButton
import com.Fusion.Btremix.ui.components.DcSectionHeader
import com.Fusion.Btremix.ui.components.DcStatusChip
import com.Fusion.Btremix.ui.components.DcTopBar
import com.Fusion.Btremix.ui.theme.DcShapes
import com.Fusion.Btremix.ui.theme.DcSpacing
import com.Fusion.Btremix.ui.theme.DcType
import kotlinx.coroutines.flow.StateFlow

private val REPO_TABS = listOf(RepoPackageKind.DEVICE, RepoPackageKind.DRIVER)
private val RepoSourceConfig.label get() = name.ifBlank { url }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PackageRepoScreen(viewModel: PackageRepoViewModel, onBack: () -> Unit) {
    val state by viewModel.state.collectAsState()
    val context = LocalContext.current
    LaunchedEffect(viewModel) {
        viewModel.messages.collect { Toast.makeText(context, it, Toast.LENGTH_LONG).show() }
    }
    var manage by rememberSaveable { mutableStateOf(false) }
    var sourceId by rememberSaveable { mutableStateOf<String?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    var tab by rememberSaveable { mutableStateOf(0) }
    val active = remember(state.sources) { state.sources.filter { it.source.enabled } }
    val labels = remember(active) {
        val used = mutableSetOf("全部源")
        active.associate { snapshot ->
            val base = snapshot.source.label
            var label = base
            var i = 2
            while (!used.add(label)) label = "$base (${i++})"
            snapshot.source.id to label
        }
    }
    val filterOptions = remember(labels) { listOf("全部源") + labels.values }
    val selected = sourceId?.takeIf { it in labels }
    val matches = remember(state.items, selected, query) {
        val needle = query.trim()
        state.items.filter { (selected == null || it.source.id == selected) && (needle.isEmpty() || it.matches(needle)) }
            .groupBy { it.entry.kind }
    }
    val rows = matches[REPO_TABS[tab]].orEmpty()
    val (recommended, others) = remember(rows) { rows.partition { it.recommended } }
    val list = rememberLazyListState()
    LaunchedEffect(selected, tab, query) {
        if (list.firstVisibleItemIndex != 0 || list.firstVisibleItemScrollOffset != 0) {
            list.scrollToItem(0)
        }
    }
    val loading = remember(active) { active.any { it.loading } }
    val failed = remember(active) { active.filter { it.error != null } }
    val onInstall: (RepoItem) -> Unit = remember(viewModel) { viewModel::install }
    Column(Modifier.fillMaxSize()) {
        DcTopBar(title = "包仓库", onBack = onBack, actions = {
            IconButton(onClick = { manage = true }) {
                Icon(Icons.Rounded.Tune, contentDescription = "管理源")
            }
            DcRefreshButton(onClick = { viewModel.refresh() }, enabled = !loading)
        })
        DcFilterChips(
            options = filterOptions,
            selected = labels[selected] ?: "全部源",
            onSelect = { label -> sourceId = labels.entries.find { it.value == label }?.key },
        )
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            singleLine = true,
            leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
            placeholder = { Text("搜索名称、ID、作者、简介或能力") },
            shape = DcShapes.small,
            modifier = Modifier.fillMaxWidth().padding(horizontal = DcSpacing.screenPadding, vertical = DcSpacing.sm),
        )
        PrimaryTabRow(selectedTabIndex = tab) {
            REPO_TABS.forEachIndexed { index, kind ->
                val name = if (index == 0) "设备包" else "协议包"
                Tab(
                    selected = index == tab,
                    onClick = { tab = index },
                    text = { Text("$name (${matches[kind].orEmpty().size})") },
                )
            }
        }
        if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        BatchUpdateBar(
            updatesCount = state.updates.size,
            progressFlow = viewModel.progress,
            onUpdateAll = viewModel::updateAll,
        )
        LazyColumn(
            state = list,
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(DcSpacing.sm),
            contentPadding = PaddingValues(
                start = DcSpacing.screenPadding, end = DcSpacing.screenPadding,
                top = DcSpacing.md, bottom = DcSpacing.contentBottomInset,
            ),
        ) {
            state.error?.let { item(key = "error:state") { DcErrorState(it, onRetry = { viewModel.refresh() }) } }
            if (failed.isNotEmpty()) {
                item(key = "error:sources") {
                    val first = failed.first()
                    val label = if (failed.size == 1) first.source.label else "${failed.size} 个源"
                    DcErrorState("$label 同步失败：${first.error?.message}", onRetry = {
                        failed.forEach { viewModel.refresh(it.source.id) }
                    })
                }
            }
            if (recommended.isNotEmpty()) {
                item(key = "header:recommended") { Text("匹配你已配对设备的推荐") }
                items(recommended, key = { "recommended:" + it.key }, contentType = { "package" }) { row ->
                    PackageCard(row, labels[row.source.id] ?: row.source.label, onInstall)
                }
                if (others.isNotEmpty()) item(key = "header:others") { Text("其他设备包") }
            }
            when {
                others.isNotEmpty() -> items(others, key = { it.key }, contentType = { "package" }) { row ->
                    PackageCard(row, labels[row.source.id] ?: row.source.label, onInstall)
                }
                recommended.isNotEmpty() -> Unit
                state.error != null -> Unit
                loading || state.sources.isEmpty() -> item(key = "state:loading") { DcLoadingState() }
                active.isEmpty() -> item(key = "state:no-sources") {
                    DcEmptyState("没有启用的源", "启用一个源或添加自定义源即可浏览。", actionLabel = "管理源", onAction = { manage = true })
                }
                else -> item(key = "state:empty") {
                    DcEmptyState("没有匹配的包", "请检查源的同步状态，或更换筛选条件。")
                }
            }
        }
    }
    if (manage) {
        ModalBottomSheet(onDismissRequest = { manage = false }) {
            SourceList(state.sources, viewModel)
        }
    }
}

@Composable
private fun BatchUpdateBar(
    updatesCount: Int,
    progressFlow: StateFlow<String?>,
    onUpdateAll: () -> Unit,
) {
    val progress by progressFlow.collectAsState()
    if (progress != null) {
        Text(progress.orEmpty())
    } else if (updatesCount > 0) {
        Button(onUpdateAll) { Text("一键更新全部 ($updatesCount)") }
    }
}

@Composable
private fun PackageCard(row: RepoItem, source: String, onInstall: (RepoItem) -> Unit) {
    val entry = row.entry
    val colors = MaterialTheme.colorScheme
    val capabilitiesText = remember(entry) {
        (entry as? RepoDeviceEntry)?.capabilities?.takeIf { it.isNotEmpty() }?.joinToString(" · ")
    }
    val devicesText = remember(entry) {
        (entry as? RepoDeviceEntry)?.takeIf { it.deviceCount > 1 }?.devices?.joinToString(" · ") { it.displayName }
    }
    val unavailableText = remember(row.unavailable) {
        row.unavailable.takeIf { it.isNotEmpty() }?.joinToString("、")
    }
    val dependenciesText = remember(row.dependencies) {
        row.dependencies.takeIf { it.isNotEmpty() }?.joinToString("、")
    }
    DcCard {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(DcSpacing.sm)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(DcSpacing.sm)) {
                Text(entry.displayName, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                DcStatusChip(row.status, if (row.canInstall) colors.primary else colors.onSurfaceVariant)
            }
            Text(entry.id, style = DcType.mono, color = colors.onSurfaceVariant)
            val version = row.localVersion?.takeIf { it != entry.version }?.let { "本地 v$it · " }.orEmpty()
            Text("${version}v${entry.version} · $source", style = MaterialTheme.typography.labelMedium)
            entry.author?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            entry.description?.let {
                Text(it, style = MaterialTheme.typography.bodyMedium, maxLines = 4, overflow = TextOverflow.Ellipsis)
            }
            if (capabilitiesText != null) {
                Text(capabilitiesText, style = MaterialTheme.typography.bodySmall, color = colors.primary)
            }
            if (entry is RepoDeviceEntry && devicesText != null) {
                var devicesExpanded by rememberSaveable(row.key) { mutableStateOf(false) }
                var devicesOverflow by remember(row.key) { mutableStateOf(false) }
                DcStatusChip("含 ${entry.deviceCount} 个配置", colors.secondary)
                Column(Modifier.animateContentSize(com.Fusion.Btremix.ui.theme.DcMotion.spatialIntSize)) {
                    Text(
                        devicesText,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = if (devicesExpanded) Int.MAX_VALUE else 2,
                        overflow = TextOverflow.Ellipsis,
                        onTextLayout = { result ->
                            if (!devicesExpanded && result.hasVisualOverflow) devicesOverflow = true
                        },
                    )
                    if (devicesOverflow || devicesExpanded) {
                        TextButton(
                            onClick = { devicesExpanded = !devicesExpanded },
                            contentPadding = PaddingValues(horizontal = 0.dp, vertical = 2.dp),
                        ) {
                            Text(
                                if (devicesExpanded) "收起" else "展开全部 ${entry.deviceCount} 个",
                                style = MaterialTheme.typography.labelMedium,
                            )
                        }
                    }
                }
            }
            if (unavailableText != null) {
                Text("启用的源中缺少驱动 $unavailableText", color = colors.error)
            } else if (dependenciesText != null && row.canInstall) {
                Text("将同步安装或更新驱动 $dependenciesText", color = colors.primary)
            }
            if (row.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            FilledTonalButton(onClick = { onInstall(row) }, enabled = row.canInstall, modifier = Modifier.align(Alignment.End)) {
                Text(row.action)
            }
        }
    }
}

@Composable
private fun SourceList(sources: List<RepoSourceSnapshot>, viewModel: PackageRepoViewModel) {
    var adding by rememberSaveable { mutableStateOf(false) }
    LazyColumn(
        contentPadding = PaddingValues(horizontal = DcSpacing.screenPadding, vertical = DcSpacing.md),
        verticalArrangement = Arrangement.spacedBy(DcSpacing.sm),
    ) {
        item {
            DcSectionHeader("管理源") {
                Button(onClick = { adding = true }) { Text("添加源") }
            }
        }
        items(sources, key = { it.source.id }) { snapshot ->
            val source = snapshot.source
            val index = snapshot.index
            val status = when {
                !source.enabled -> "已停用"
                snapshot.loading -> "同步中…"
                snapshot.error != null -> snapshot.error?.message.orEmpty()
                index == null -> "等待同步"
                else -> "已同步 · ${index.devices.size} 个设备包 · ${index.drivers.size} 个协议包"
            }
            DcCard {
                Column(Modifier.fillMaxWidth()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(source.label, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                        if (source.isOfficial) {
                            DcStatusChip("官方", MaterialTheme.colorScheme.primary, Modifier.padding(end = DcSpacing.sm))
                        }
                        Switch(source.enabled, onCheckedChange = { viewModel.setEnabled(source.id, it) })
                    }
                    Text(source.url, style = MaterialTheme.typography.bodySmall)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            status, Modifier.weight(1f), style = MaterialTheme.typography.labelMedium,
                            color = if (snapshot.error == null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                        )
                        DcRefreshButton({ viewModel.refresh(source.id) }, enabled = source.enabled && !snapshot.loading)
                        if (!source.isOfficial) {
                            IconButton(onClick = { viewModel.remove(source.id) }) {
                                Icon(Icons.Rounded.Delete, contentDescription = "删除源")
                            }
                        }
                    }
                }
            }
        }
    }
    if (adding) {
        AddSourceDialog(sources, onDismiss = { adding = false }) { url, name ->
            viewModel.add(url, name)
            adding = false
        }
    }
}

@Composable
private fun AddSourceDialog(
    sources: List<RepoSourceSnapshot>,
    onDismiss: () -> Unit,
    onAdd: (String, String) -> Unit,
) {
    var url by rememberSaveable { mutableStateOf("") }
    var name by rememberSaveable { mutableStateOf("") }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("添加自定义源") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(DcSpacing.sm)) {
                OutlinedTextField(
                    value = url,
                    onValueChange = {
                        url = it
                        error = null
                    },
                    label = { Text("HTTPS 仓库地址") },
                    singleLine = true,
                    isError = error != null,
                    supportingText = { Text(error ?: "支持仓库根目录或 index.json") },
                )
                OutlinedTextField(
                    value = name, onValueChange = { name = it }, label = { Text("名称（选填）") },
                    singleLine = true, supportingText = { Text("留空时采用索引中的名称") },
                )
                Text("请只添加信任的源。安装设备包时可能从其他启用的源下载所需驱动。")
            }
        },
        confirmButton = {
            TextButton(enabled = url.isNotBlank(), onClick = {
                try {
                    val normalized = RepoUrls.normalizeIndexUrl(url)
                    if (sources.any { it.source.url == normalized || normalized in it.source.fallbackUrls }) {
                        throw RepoError.DuplicateSource()
                    }
                    onAdd(normalized, name)
                } catch (invalid: RepoError) {
                    error = invalid.message
                }
            }) { Text("添加") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}
