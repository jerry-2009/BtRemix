package com.Fusion.Btremix.ui.definitions

import android.app.Application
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
import com.Fusion.Btremix.definition.repo.RepoSemVer
import com.Fusion.Btremix.definition.repo.RepoSourceConfig
import com.Fusion.Btremix.definition.repo.RepoSourceSnapshot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal data class RepoItem(
    val source: RepoSourceConfig,
    val entry: RepoEntry,
    val localVersion: String?,
    val builtIn: Boolean,
    val dependencies: List<String>,
    val unavailable: List<String>,
    val busy: Boolean,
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

    fun matches(query: String): Boolean =
        listOfNotNull(entry.id, entry.displayName, entry.author, entry.description).any { it.contains(query, true) } ||
            (entry is RepoDeviceEntry && (entry.capabilities.any { it.contains(query, true) } ||
                entry.devices.any { it.id.contains(query, true) || it.displayName.contains(query, true) }))
}

internal data class RepoUiState(
    val sources: List<RepoSourceSnapshot> = emptyList(),
    val items: List<RepoItem> = emptyList(),
    val error: String? = null,
)

class PackageRepoViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as BtRemixApplication
    private val busy = MutableStateFlow(emptySet<String>())
    private val feedback = Channel<String>(Channel.BUFFERED)
    internal val messages = feedback.receiveAsFlow()
    private val uiState = MutableStateFlow(RepoUiState())
    internal val state = uiState.asStateFlow()

    init {
        observe()
    }

    internal val progress = MutableStateFlow<String?>(null)
    internal val bonded = MutableStateFlow<List<String>>(emptyList())

    internal fun updateAll() {
        val queue = state.value.updates
        if (queue.isEmpty() || busy.value.isNotEmpty() || state.value.items.any { it.busy }) return
        busy.value = setOf("*")
        execute {
            var success = 0
            try {
                queue.forEachIndexed { index, item ->
                    progress.value = "更新中 ${index + 1}/${queue.size} · ${item.entry.displayName}"
                    try {
                        val ok = when (val e = item.entry) {
                            is RepoDriverEntry -> app.packageRepo.installDriver(item.source.id, e) is DriverInstallResult.Installed
                            is RepoDeviceEntry -> app.packageRepo.installDevice(item.source.id, e).result is PackageInstallResult.Installed
                        }
                        if (ok) success++
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        // Independent packages can still succeed.
                    }
                }
                feedback.send("更新完成，成功 $success，失败 ${queue.size - success}")
            } finally {
                progress.value = null
                busy.value = emptySet()
            }
        }
    }

    private fun observe() {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val repo = app.packageRepo
                launch {
                    app.deviceDiscovery.refresh()
                    app.deviceDiscovery.devices.collect { devices ->
                        bonded.value = devices.filter { it.bonded }.mapNotNull { it.name }
                    }
                }
                if (repo.snapshots.value.any { it.source.enabled && !it.loading && it.index == null }) {
                    launch { repo.refreshAll() }
                }
                combine(repo.snapshots, app.packageRepository.packages, app.driverRepository.drivers, busy) {
                        snapshots, packages, drivers, pending ->
                    val localDevices = packages.associateBy { it.packageId }
                    val localDrivers = drivers.associateBy { it.driverId }
                    val active = snapshots.filter { it.source.enabled }
                    val available = active.flatMap { it.index?.drivers.orEmpty() }.map { it.id }.toSet()
                    val items = active.flatMap { snapshot ->
                        val index = snapshot.index ?: return@flatMap emptyList()
                        (index.devices + index.drivers).map { entry ->
                            val device = localDevices[entry.id]?.takeIf { entry is RepoDeviceEntry }
                            val driver = localDrivers[entry.id]?.takeIf { entry is RepoDriverEntry }
                            val refs = (entry as? RepoDeviceEntry)?.effectiveDriverRefs.orEmpty().filter { id ->
                                val local = localDrivers[id]
                                local == null || (!local.isBuiltIn && active.any { src ->
                                    src.index?.drivers.orEmpty().any { it.id == id && RepoSemVer.compare(it.version, local.version) > 0 }
                                })
                            }
                            RepoItem(
                                source = snapshot.source,
                                entry = entry,
                                localVersion = device?.devicePackage?.version ?: driver?.version,
                                builtIn = device?.isBuiltIn == true || driver?.isBuiltIn == true,
                                dependencies = refs.map { id ->
                                    val local = localDrivers[id]
                                    val latest = active.flatMap { it.index?.drivers.orEmpty() }.filter { it.id == id }
                                        .maxWithOrNull { a, b -> RepoSemVer.compare(a.version, b.version) }
                                    if (local != null) "$id (${local.version} → ${latest?.version})" else id
                                },
                                unavailable = refs.filterNot { it in available },
                                busy = "*" in pending || "${entry.kind}:${entry.id}" in pending,
                            )
                        }
                    }
                    RepoUiState(snapshots, items)
                }.collect { uiState.value = it }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                uiState.value = RepoUiState(error = "读取仓库配置失败：${error.message}")
            }
        }
    }

    private fun execute(block: suspend () -> Unit) {
        viewModelScope.launch {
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
        val key = "${entry.kind}:${entry.id}"
        if ("*" in busy.value || !item.canInstall || key in busy.value) return
        busy.update { it + key }
        execute {
            val pending = (entry as? RepoDeviceEntry)?.effectiveDriverRefs.orEmpty().filter { app.driverRepository.find(it) == null }
            try {
                val extra = when (entry) {
                    is RepoDriverEntry -> {
                        check(app.packageRepo.installDriver(item.source.id, entry) is DriverInstallResult.Installed)
                        ""
                    }
                    is RepoDeviceEntry -> {
                        val result = app.packageRepo.installDevice(item.source.id, entry)
                        check(result.result is PackageInstallResult.Installed)
                        result.installedDrivers.takeIf { it.isNotEmpty() }
                            ?.joinToString("、", prefix = "，同时安装了驱动 ") { it.driverInstalled.displayName }.orEmpty()
                    }
                }
                val action = if (item.localVersion == null) "安装" else "更新"
                val detail = "${entry.displayName} v${entry.version}$extra"
                app.activity.record(ActivityKind.PACKAGE, "从仓库${action}包", detail, packageId = entry.id)
                feedback.send("已$action $detail")
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                val installed = pending.filter { app.driverRepository.find(it) != null }
                if (installed.isEmpty()) throw error
                installed.forEach { app.activity.record(ActivityKind.PACKAGE, "已安装依赖驱动", it, packageId = it) }
                val detail = if (error is PackageException) error.error.display() else error.message.orEmpty()
                feedback.send("驱动 " + installed.joinToString("、") + " 已安装，设备包安装失败 $detail")
            } finally {
                busy.update { it - key }
            }
        }
    }
}

internal val RepoUiState.updates get() = items.filter { it.localVersion != null && it.canInstall }
    .groupBy { it.entry.kind to it.entry.id }.values
    .map { group -> group.maxWith { a, b -> RepoSemVer.compare(a.entry.version, b.entry.version) } }
    .sortedBy { it.entry is RepoDeviceEntry }

internal fun matchesBonded(name: String, candidate: String): Boolean {
    fun compact(value: String) = value.lowercase().filter { it.isLetterOrDigit() }
    val a = compact(name)
    val b = compact(candidate)
    if (minOf(a.length, b.length) >= 4 && (a in b || b in a)) return true
    fun tokens(value: String) = value.lowercase().split(Regex("[^\\p{L}\\p{N}]+"))
        .filter { it.length >= 2 }.toSet()
    val common = tokens(name).intersect(tokens(candidate))
    return common.size >= 2 || common.any { it.length >= 4 && it.any(Char::isDigit) }
}
