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

    private fun observe() {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val repo = app.packageRepo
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
                            val refs = (entry as? RepoDeviceEntry)?.effectiveDriverRefs.orEmpty().filterNot { it in localDrivers }
                            RepoItem(
                                source = snapshot.source,
                                entry = entry,
                                localVersion = device?.devicePackage?.version ?: driver?.version,
                                builtIn = device?.isBuiltIn == true || driver?.isBuiltIn == true,
                                dependencies = refs,
                                unavailable = refs.filterNot { it in available },
                                busy = "${entry.kind}:${entry.id}" in pending,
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
        if (!item.canInstall || key in busy.value) return
        busy.update { it + key }
        execute {
            val pending = item.dependencies.filter { app.driverRepository.find(it) == null }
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
