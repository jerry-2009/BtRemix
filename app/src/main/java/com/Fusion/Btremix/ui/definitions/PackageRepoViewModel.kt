package com.Fusion.Btremix.ui.definitions

import android.app.Application
import androidx.compose.runtime.Immutable
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.Fusion.Btremix.BtRemixApplication
import com.Fusion.Btremix.core.activity.ActivityKind
import com.Fusion.Btremix.definition.packages.DriverInstallResult
import com.Fusion.Btremix.definition.packages.PackageException
import com.Fusion.Btremix.definition.packages.PackageInstallResult
import com.Fusion.Btremix.definition.repo.RepoDeviceEntry
import com.Fusion.Btremix.definition.repo.RepoDriverEntry
import com.Fusion.Btremix.definition.repo.RepoEntry
import com.Fusion.Btremix.definition.repo.RepoInstallPhase
import com.Fusion.Btremix.definition.repo.RepoInstallProgress
import com.Fusion.Btremix.definition.repo.RepoSemVer
import com.Fusion.Btremix.definition.repo.RepoSourceConfig
import com.Fusion.Btremix.definition.repo.RepoSourceSnapshot
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch

@Immutable
internal data class RepoItem(
    val source: RepoSourceConfig,
    val entry: RepoEntry,
    val localVersion: String?,
    val builtIn: Boolean,
    val dependencies: List<String>,
    val unavailable: List<String>,
    val busy: Boolean = false,
    val recommended: Boolean = false,
) {
    val key = "${source.id}:${entry.kind}:${entry.id}"
    private val newer = localVersion != null && RepoSemVer.compare(entry.version, localVersion) > 0
    private val installed = localVersion != null && !newer
    val status = when {
        builtIn -> "内置"
        localVersion == null -> "未安装"
        newer -> "可更新"
        else -> "已安装"
    }
    val missing = unavailable.isNotEmpty()
    val action = when {
        busy -> "安装中…"
        builtIn || installed -> status
        missing -> "缺少驱动"
        newer && dependencies.isNotEmpty() -> "更新（含驱动）"
        newer -> "更新"
        dependencies.isNotEmpty() -> "安装（含驱动）"
        else -> "安装"
    }
    val canInstall = !busy && !missing && !builtIn && !installed

    fun matches(query: String): Boolean {
        if (query.isEmpty()) return true
        if (entry.id.contains(query, true) ||
            entry.displayName.contains(query, true) ||
            entry.author?.contains(query, true) == true ||
            entry.description?.contains(query, true) == true
        ) return true
        if (entry is RepoDeviceEntry) {
            if (entry.capabilities.any { it.contains(query, true) }) return true
            if (entry.devices.any { it.id.contains(query, true) || it.displayName.contains(query, true) }) return true
        }
        return false
    }
}

@Immutable
internal data class RepoUiState(
    val sources: List<RepoSourceSnapshot> = emptyList(),
    val items: List<RepoItem> = emptyList(),
    val error: String? = null,
    val hasLoaded: Boolean = false,
    val updates: List<RepoItem> = computeRepoUpdates(items),
)

@Immutable
internal data class RepoInstallDialogState(
    val id: Long = 0L,
    val title: String,
    val subtitle: String,
    val stageText: String,
    val progress: Float? = null,
    val detailText: String? = null,
    val batchLabel: String? = null,
    val finished: Boolean = false,
    val failed: Boolean = false,
    val resultMessage: String? = null,
)

class PackageRepoViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as BtRemixApplication
    private val dialogIds = AtomicLong(0L)
    private val installActive = AtomicBoolean(false)
    private val _installDialog = MutableStateFlow<RepoInstallDialogState?>(null)
    internal val installDialog: StateFlow<RepoInstallDialogState?> = _installDialog.asStateFlow()
    private val feedback = Channel<String>(Channel.BUFFERED)
    internal val messages = feedback.receiveAsFlow()
    private val uiState = MutableStateFlow(RepoUiState())
    internal val state = uiState.asStateFlow()
    private var observeJob: Job? = null

    init {
        observe()
    }

    internal fun dismissInstallDialog() {
        if (_installDialog.value?.finished == true) _installDialog.value = null
    }

    internal fun updateAll() {
        val queue = state.value.updates
        if (queue.isEmpty() || !installActive.compareAndSet(false, true)) return
        val dialogId = dialogIds.incrementAndGet()
        _installDialog.value = RepoInstallDialogState(
            id = dialogId,
            title = "批量更新",
            subtitle = "共 ${queue.size} 项",
            stageText = "正在准备更新…",
            progress = null,
            batchLabel = "1 / ${queue.size}",
        )
        execute {
            var success = 0
            try {
                queue.forEachIndexed { index, item ->
                    val batchLabel = "${index + 1} / ${queue.size}"
                    val entry = item.entry
                    val subtitle = "${entry.displayName} v${entry.version}"
                    _installDialog.value = RepoInstallDialogState(
                        id = dialogId,
                        title = "批量更新",
                        subtitle = subtitle,
                        stageText = "正在连接仓库…",
                        progress = null,
                        batchLabel = batchLabel,
                    )
                    val onProgress: (RepoInstallProgress) -> Unit = { p ->
                        _installDialog.value = mapInstallProgressToDialog(dialogId, "批量更新", subtitle, batchLabel, p)
                    }
                    try {
                        val ok = when (entry) {
                            is RepoDriverEntry -> app.packageRepo.installDriver(item.source.id, entry, onProgress = onProgress) is DriverInstallResult.Installed
                            is RepoDeviceEntry -> app.packageRepo.installDevice(item.source.id, entry, onProgress = onProgress).result is PackageInstallResult.Installed
                        }
                        if (ok) success++
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        // Independent packages can still succeed.
                    }
                }
                val failed = queue.size - success
                _installDialog.value = RepoInstallDialogState(
                    id = dialogId,
                    title = "批量更新",
                    subtitle = "共 ${queue.size} 项",
                    stageText = if (failed == 0) "全部更新完成" else "更新完成",
                    progress = 1f,
                    detailText = "100%",
                    finished = true,
                    failed = failed > 0,
                    resultMessage = "成功 $success 项，失败 $failed 项",
                )
            } catch (e: CancellationException) {
                _installDialog.value = null
                throw e
            } finally {
                installActive.set(false)
            }
        }
    }

    private fun observe() {
        observeJob?.cancel()
        observeJob = viewModelScope.launch(Dispatchers.IO) {
            try {
                val repo = app.packageRepo
                app.deviceDiscovery.refresh()
                val bondedQueriesFlow = app.deviceDiscovery.devices
                    .map { devices ->
                        devices.asSequence()
                            .filter { it.bonded }
                            .mapNotNull { it.name?.takeIf(String::isNotBlank) }
                            .distinct()
                            .sorted()
                            .toList()
                    }
                    .distinctUntilChanged()
                    .map { names -> names.map(::parseBondedQuery) }
                if (repo.snapshots.value.any { it.source.enabled && !it.loading && it.index == null }) {
                    launch { repo.refreshAll() }
                }
                var cachedBondedQueries: List<BondedQuery>? = null
                val bondedMatchCache = HashMap<RepoDeviceEntry, Boolean>()
                combine(
                    repo.snapshots,
                    app.packageRepository.packages,
                    app.driverRepository.drivers,
                    bondedQueriesFlow,
                ) { snapshots, packages, drivers, bondedQueries ->
                    if (bondedQueries !== cachedBondedQueries) {
                        cachedBondedQueries = bondedQueries
                        bondedMatchCache.clear()
                    }
                    val localDevices = packages.associateBy { it.packageId }
                    val localDrivers = drivers.associateBy { it.driverId }
                    val active = snapshots.filter { it.source.enabled }
                    val latestDrivers = buildMap<String, RepoDriverEntry> {
                        active.forEach { snapshot ->
                            snapshot.index?.drivers.orEmpty().forEach { driver ->
                                val existing = get(driver.id)
                                if (existing == null || RepoSemVer.compare(driver.version, existing.version) > 0) {
                                    put(driver.id, driver)
                                }
                            }
                        }
                    }
                    val items = active.flatMap { snapshot ->
                        val index = snapshot.index ?: return@flatMap emptyList()
                        (index.devices + index.drivers).map { entry ->
                            val device = localDevices[entry.id]?.takeIf { entry is RepoDeviceEntry }
                            val driver = localDrivers[entry.id]?.takeIf { entry is RepoDriverEntry }
                            val refs = (entry as? RepoDeviceEntry)?.effectiveDriverRefs.orEmpty().filter { id ->
                                val local = localDrivers[id]
                                val latest = latestDrivers[id]
                                local == null || (!local.isBuiltIn && latest != null && RepoSemVer.compare(latest.version, local.version) > 0)
                            }
                            val recommended = entry is RepoDeviceEntry &&
                                bondedMatchCache.getOrPut(entry) { matchesAnyBonded(entry, bondedQueries) }
                            RepoItem(
                                source = snapshot.source,
                                entry = entry,
                                localVersion = device?.devicePackage?.version ?: driver?.version,
                                builtIn = device?.isBuiltIn == true || driver?.isBuiltIn == true,
                                dependencies = refs.map { id ->
                                    val local = localDrivers[id]
                                    val latest = latestDrivers[id]
                                    if (local != null) "$id (${local.version} → ${latest?.version})" else id
                                },
                                unavailable = refs.filterNot { it in latestDrivers },
                                busy = false,
                                recommended = recommended,
                            )
                        }
                    }
                    RepoUiState(snapshots, items, hasLoaded = true)
                }.conflate().collect { uiState.value = it }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                uiState.value = RepoUiState(error = "读取仓库配置失败：${error.message}", hasLoaded = true)
            }
        }
    }

    private fun execute(block: suspend () -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                block()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                val message = if (error is PackageException) error.error.display() else error.message.orEmpty()
                feedback.send("操作失败：$message")
            }
        }
    }

    fun refresh(id: String? = null) {
        if (state.value.error != null) {
            observe()
            return
        }
        execute { if (id == null) app.packageRepo.refreshAll() else app.packageRepo.refreshSource(id) }
    }

    fun setEnabled(id: String, enabled: Boolean) = execute { app.packageRepo.setSourceEnabled(id, enabled) }

    fun remove(id: String) = execute { app.packageRepo.removeCustomSource(id) }

    fun add(url: String, name: String) = execute {
        app.packageRepo.addCustomSource(url, name)
    }

    internal fun install(item: RepoItem) {
        val entry = item.entry
        if (!item.canInstall || !installActive.compareAndSet(false, true)) return
        val dialogId = dialogIds.incrementAndGet()
        val subtitle = "v${entry.version}"
        _installDialog.value = RepoInstallDialogState(
            id = dialogId,
            title = entry.displayName,
            subtitle = subtitle,
            stageText = "正在连接仓库…",
            progress = null,
        )
        val onProgress: (RepoInstallProgress) -> Unit = { p ->
            _installDialog.value = mapInstallProgressToDialog(dialogId, entry.displayName, subtitle, null, p)
        }
        execute {
            val pending = (entry as? RepoDeviceEntry)?.effectiveDriverRefs.orEmpty().filter { app.driverRepository.find(it) == null }
            try {
                val extra = when (entry) {
                    is RepoDriverEntry -> {
                        check(app.packageRepo.installDriver(item.source.id, entry, onProgress = onProgress) is DriverInstallResult.Installed)
                        ""
                    }
                    is RepoDeviceEntry -> {
                        val result = app.packageRepo.installDevice(item.source.id, entry, onProgress = onProgress)
                        check(result.result is PackageInstallResult.Installed)
                        result.installedDrivers.takeIf { it.isNotEmpty() }
                            ?.joinToString("、", prefix = "，同时安装了驱动 ") { it.driverInstalled.displayName }.orEmpty()
                    }
                }
                val action = if (item.localVersion == null) "安装" else "更新"
                val detail = "${entry.displayName} v${entry.version}$extra"
                app.activity.record(ActivityKind.PACKAGE, "从仓库${action}包", detail, packageId = entry.id)
                _installDialog.value = RepoInstallDialogState(
                    id = dialogId,
                    title = entry.displayName,
                    subtitle = subtitle,
                    stageText = "下载并安装完成",
                    progress = 1f,
                    detailText = "100%",
                    finished = true,
                    failed = false,
                    resultMessage = "已$action $detail",
                )
            } catch (error: CancellationException) {
                _installDialog.value = null
                throw error
            } catch (error: Exception) {
                val installed = pending.filter { app.driverRepository.find(it) != null }
                val detail = if (error is PackageException) error.error.display() else error.message.orEmpty()
                val message = if (installed.isEmpty()) {
                    detail.ifBlank { "未知错误" }
                } else {
                    installed.forEach { app.activity.record(ActivityKind.PACKAGE, "已安装依赖驱动", it, packageId = it) }
                    "驱动 " + installed.joinToString("、") + " 已安装，设备包安装失败：$detail"
                }
                _installDialog.value = RepoInstallDialogState(
                    id = dialogId,
                    title = entry.displayName,
                    subtitle = subtitle,
                    stageText = "安装失败",
                    progress = null,
                    finished = true,
                    failed = true,
                    resultMessage = message,
                )
            } finally {
                installActive.set(false)
            }
        }
    }
}

internal fun mapInstallProgressToDialog(
    id: Long,
    title: String,
    subtitle: String,
    batchLabel: String?,
    progress: RepoInstallProgress,
): RepoInstallDialogState {
    val (stageText, fraction, detailText) = when (progress.phase) {
        RepoInstallPhase.DOWNLOADING_PACKAGE -> Triple(
            "正在下载 ${progress.targetName}…",
            progress.fraction?.let { (it * 0.85f).coerceIn(0f, 0.85f) },
            formatByteProgress(progress.downloadedBytes, progress.totalBytes),
        )
        RepoInstallPhase.VERIFYING -> Triple(
            "正在校验安装包…",
            0.90f,
            "校验完整性与清单",
        )
        RepoInstallPhase.DOWNLOADING_DRIVER -> Triple(
            "正在下载依赖驱动 ${progress.targetName}…",
            progress.fraction?.let { (0.90f + it * 0.05f).coerceIn(0.90f, 0.95f) } ?: 0.92f,
            formatByteProgress(progress.downloadedBytes, progress.totalBytes),
        )
        RepoInstallPhase.INSTALLING_DRIVER -> Triple(
            "正在安装依赖驱动 ${progress.targetName}…",
            0.96f,
            "注册协议驱动",
        )
        RepoInstallPhase.INSTALLING -> Triple(
            "正在安装 ${progress.targetName}…",
            0.98f,
            "写入本地包仓库",
        )
    }
    return RepoInstallDialogState(
        id = id,
        title = title,
        subtitle = subtitle,
        stageText = stageText,
        progress = fraction,
        detailText = detailText,
        batchLabel = batchLabel,
    )
}

private fun formatBytes(bytes: Long): String = when {
    bytes >= 1024L * 1024L -> String.format(Locale.US, "%.1f MB", bytes / (1024f * 1024f))
    bytes >= 1024L -> "${bytes / 1024L} KB"
    else -> "$bytes B"
}

internal fun formatByteProgress(downloaded: Long, total: Long): String {
    val safeDownloaded = downloaded.coerceAtLeast(0L)
    if (total <= 0L) return formatBytes(safeDownloaded)
    val clamped = safeDownloaded.coerceAtMost(total)
    val percent = ((clamped * 100L) / total).coerceIn(0L, 100L)
    return "${formatBytes(clamped)} / ${formatBytes(total)} · $percent%"
}

private fun computeRepoUpdates(items: List<RepoItem>): List<RepoItem> =
    items.filter { it.localVersion != null && it.canInstall }
        .groupBy { it.entry.kind to it.entry.id }.values
        .map { group -> group.maxWith { a, b -> RepoSemVer.compare(a.entry.version, b.entry.version) } }
        .sortedBy { it.entry is RepoDeviceEntry }

internal data class BondedQuery(
    val compact: String,
    val tokens: Set<String>,
)

private fun Char.isUnicodeAlnum(): Boolean =
    isLetterOrDigit() || Character.getType(this).let {
        it == Character.LETTER_NUMBER.toInt() || it == Character.OTHER_NUMBER.toInt()
    }

internal fun parseBondedQuery(value: String): BondedQuery {
    val lower = value.lowercase()
    val compact = StringBuilder(lower.length)
    val tokens = mutableSetOf<String>()
    var tokenStart = -1
    for (i in lower.indices) {
        val ch = lower[i]
        if (ch.isLetterOrDigit()) compact.append(ch)
        if (ch.isUnicodeAlnum()) {
            if (tokenStart < 0) tokenStart = i
        } else if (tokenStart >= 0) {
            if (i - tokenStart >= 2) tokens.add(lower.substring(tokenStart, i))
            tokenStart = -1
        }
    }
    if (tokenStart >= 0 && lower.length - tokenStart >= 2) {
        tokens.add(lower.substring(tokenStart))
    }
    return BondedQuery(compact.toString(), tokens)
}

internal fun matchesBonded(a: BondedQuery, b: BondedQuery): Boolean {
    if (minOf(a.compact.length, b.compact.length) >= 4 &&
        (a.compact in b.compact || b.compact in a.compact)
    ) return true
    var commonCount = 0
    for (token in a.tokens) {
        if (token in b.tokens) {
            commonCount++
            if (commonCount >= 2 || (token.length >= 4 && token.any(Char::isDigit))) return true
        }
    }
    return false
}

internal fun matchesBonded(name: String, candidate: String): Boolean =
    matchesBonded(parseBondedQuery(name), parseBondedQuery(candidate))

private fun matchesAnyBonded(entry: RepoDeviceEntry, bondedQueries: List<BondedQuery>): Boolean {
    if (bondedQueries.isEmpty()) return false
    fun matchesLabel(label: String): Boolean {
        val candidate = parseBondedQuery(label)
        return bondedQueries.any { matchesBonded(it, candidate) }
    }
    if (matchesLabel(entry.displayName) || matchesLabel(entry.id)) return true
    return entry.devices.any { matchesLabel(it.displayName) || matchesLabel(it.id) }
}
