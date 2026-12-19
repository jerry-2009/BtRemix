package com.Fusion.Btremix.ui.definitions

import android.app.Application
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.Fusion.Btremix.BtRemixApplication
import com.Fusion.Btremix.definition.json.JsonParser
import com.Fusion.Btremix.definition.json.JsonValue
import com.Fusion.Btremix.definition.packages.DevicePackage
import com.Fusion.Btremix.definition.packages.DriverInstallResult
import com.Fusion.Btremix.definition.packages.DriverPackage
import com.Fusion.Btremix.definition.packages.DriverPackageStore
import com.Fusion.Btremix.definition.packages.DriverRole
import com.Fusion.Btremix.definition.packages.InstalledPackage
import com.Fusion.Btremix.definition.packages.PackageError
import com.Fusion.Btremix.definition.packages.PackageException
import com.Fusion.Btremix.definition.packages.PackageInstallResult
import com.Fusion.Btremix.definition.packages.PackageLimits
import com.Fusion.Btremix.definition.packages.asPackageError
import java.io.File
import java.util.zip.ZipInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Install sheet stages (DEVICE_CENTER_UI_PLAN §5.7). */
enum class InstallStage { IDLE, READING, PREVIEW, CONFLICT, INSTALLING, DONE, ERROR }

enum class DefinitionsTab { DEVICES, DRIVERS }

enum class ImportKind { DEVICE_PACKAGE, DRIVER_PACKAGE }

data class PackagePreviewUi(
    val packageId: String,
    val displayName: String,
    val version: String,
    val author: String?,
    val description: String?,
    val capabilities: List<String>,
    val matcherCount: Int,
    val assetCount: Int,
    val sizeBytes: Long,
    val existingVersion: String? = null,
    val driverRefId: String? = null,
    val hasOverlayScript: Boolean = false,
)

data class DriverItemUi(
    val driverId: String,
    val displayName: String,
    val version: String,
    val author: String?,
    val description: String?,
    val sha256Prefix: String,
    val isBuiltIn: Boolean,
    val referencingPackageIds: List<String>,
    val referencingPackageNames: List<String>,
)

data class DriverPreviewUi(
    val driverId: String,
    val displayName: String,
    val version: String,
    val author: String?,
    val description: String?,
    val sha256Prefix: String,
    val sizeBytes: Long,
    val existingVersion: String? = null,
    val referencingPackageIds: List<String> = emptyList(),
)

data class DefinitionsUiState(
    val activeTab: DefinitionsTab = DefinitionsTab.DEVICES,
    val packages: List<InstalledPackage> = emptyList(),
    val drivers: List<DriverItemUi> = emptyList(),
    val loading: Boolean = true,
    val stage: InstallStage = InstallStage.IDLE,
    val importKind: ImportKind = ImportKind.DEVICE_PACKAGE,
    val preview: PackagePreviewUi? = null,
    val driverPreview: DriverPreviewUi? = null,
    val message: String? = null,
    val error: String? = null,
)

/**
 * Definitions page state (DEVICE_CENTER_UI_PLAN §5.4/§5.7).
 *
 * Coordinates both device packages (`.dcpkg`) and standalone protocol driver packages (`.drpkg`).
 */
class DefinitionsViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as BtRemixApplication
    private val repository = app.packageRepository
    private val driverRepository = app.driverRepository
    private val bootstrap = app.packageBootstrap
    private val driverBootstrap = app.driverBootstrap

    private val local = MutableStateFlow(DefinitionsUiState())
    private var pendingFile: File? = null
    private var pendingSourceName: String? = null
    private var pendingImportKind: ImportKind = ImportKind.DEVICE_PACKAGE

    val state: StateFlow<DefinitionsUiState> = combine(
        repository.packages,
        driverRepository.drivers,
        bootstrap.ready,
        driverBootstrap.ready,
        local,
    ) { packages, drivers, pkgReady, drvReady, ui ->
        val packageById = packages.associateBy { it.packageId }
        val driverItems = drivers.map { drv ->
            val refIds = packages
                .filter { it.devicePackage.definition.driverRef?.id == drv.driverId }
                .map { it.packageId }
                .sorted()
            DriverItemUi(
                driverId = drv.driverId,
                displayName = drv.displayName,
                version = drv.version,
                author = drv.author,
                description = drv.description,
                sha256Prefix = drv.sha256.take(12),
                isBuiltIn = drv.isBuiltIn,
                referencingPackageIds = refIds,
                referencingPackageNames = refIds.map { id -> packageById[id]?.devicePackage?.displayName ?: id },
            )
        }
        ui.copy(
            packages = packages,
            drivers = driverItems,
            loading = !(pkgReady && drvReady),
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), DefinitionsUiState())

    fun selectTab(tab: DefinitionsTab) {
        local.update { it.copy(activeTab = tab) }
    }

    fun setEnabled(packageId: String, enabled: Boolean) {
        repository.setEnabled(packageId, enabled)
    }

    fun uninstall(packageId: String) {
        viewModelScope.launch {
            val failure = withContext(Dispatchers.IO) {
                runCatching { repository.uninstall(packageId) }.exceptionOrNull()?.asPackageError(packageId)
            }
            if (failure == null) {
                local.update { it.copy(message = "已卸载 $packageId") }
            } else {
                local.update { it.copy(error = failure.display()) }
            }
        }
    }

    fun uninstallDriver(driverId: String) {
        viewModelScope.launch {
            val failure = withContext(Dispatchers.IO) {
                runCatching { driverRepository.uninstall(driverId) }.exceptionOrNull()?.asPackageError(driverId)
            }
            if (failure == null) {
                local.update { it.copy(message = "已卸载驱动包 $driverId") }
            } else {
                local.update { it.copy(error = failure.display()) }
            }
        }
    }

    /** Reads, sniffs `.dcpkg`/`.drpkg`, and validates the picked file before previewing. */
    fun pick(uri: Uri) {
        clearPending()
        viewModelScope.launch {
            local.update {
                it.copy(
                    stage = InstallStage.READING,
                    error = null,
                    preview = null,
                    driverPreview = null,
                    message = null,
                )
            }
            val outcome = withContext(Dispatchers.IO) {
                runCatching {
                    val file = copyToCache(uri)
                    val sourceName = displayName(uri) ?: file.name
                    val bytes = file.readBytes()
                    val kind = detectImportKind(bytes, sourceName)
                    pendingFile = file
                    pendingSourceName = sourceName
                    pendingImportKind = kind
                    when (kind) {
                        ImportKind.DRIVER_PACKAGE -> {
                            val loaded = driverRepository.load(bytes, sourceName)
                            val existing = driverRepository.find(loaded.driverId)
                            val refs = driverRepository.referencingPackagesOf(loaded.driverId)
                            PickResult.Driver(loaded, file.length(), existing?.version, refs)
                        }
                        ImportKind.DEVICE_PACKAGE -> {
                            val loaded = app.packages.load(bytes, sourceName)
                            val missingRef = loaded.definition.driverRef?.id?.takeIf {
                                driverRepository.find(it) == null
                            }
                            if (missingRef != null) {
                                throw PackageException(
                                    PackageError.MissingDriverDependency(
                                        driverId = missingRef,
                                        packageId = loaded.packageId,
                                    ),
                                )
                            }
                            PickResult.Device(loaded, file.length())
                        }
                    }
                }
            }
            outcome.fold(
                onSuccess = { picked ->
                    when (picked) {
                        is PickResult.Device -> local.update {
                            it.copy(
                                stage = InstallStage.PREVIEW,
                                importKind = ImportKind.DEVICE_PACKAGE,
                                preview = picked.pkg.toPreview(picked.sizeBytes),
                                driverPreview = null,
                            )
                        }
                        is PickResult.Driver -> local.update {
                            it.copy(
                                stage = InstallStage.PREVIEW,
                                importKind = ImportKind.DRIVER_PACKAGE,
                                preview = null,
                                driverPreview = picked.pkg.toPreview(
                                    sizeBytes = picked.sizeBytes,
                                    existingVersion = picked.existingVersion,
                                    referencingPackageIds = picked.referencingPackageIds,
                                ),
                            )
                        }
                    }
                },
                onFailure = { failure ->
                    clearPending()
                    local.update {
                        it.copy(
                            stage = InstallStage.ERROR,
                            error = failure.asPackageError(uri.lastPathSegment).display(),
                        )
                    }
                },
            )
        }
    }

    /** Commits the previewed install; a conflicting id moves to the conflict stage instead. */
    fun confirmInstall() {
        install(replace = false)
    }

    fun confirmReplace() {
        install(replace = true)
    }

    private fun install(replace: Boolean) {
        val file = pendingFile ?: return
        val sourceName = pendingSourceName ?: file.name
        val kind = pendingImportKind
        viewModelScope.launch {
            local.update { it.copy(stage = InstallStage.INSTALLING, error = null) }
            when (kind) {
                ImportKind.DEVICE_PACKAGE -> installDevicePackage(file, sourceName, replace)
                ImportKind.DRIVER_PACKAGE -> installDriverPackage(file, sourceName, replace)
            }
        }
    }

    private suspend fun installDevicePackage(file: File, sourceName: String, replace: Boolean) {
        val outcome = withContext(Dispatchers.IO) {
            runCatching { repository.install(file.readBytes(), sourceName, replace) }
        }
        outcome.fold(
            onSuccess = { result ->
                when (result) {
                    is PackageInstallResult.Installed -> {
                        clearPending()
                        app.activity.record(
                            kind = com.Fusion.Btremix.core.activity.ActivityKind.PACKAGE,
                            title = "加载设备包",
                            detail = "${result.packageInstalled.displayName} v${result.packageInstalled.version}",
                            packageId = result.packageInstalled.packageId,
                        )
                        local.update {
                            it.copy(
                                stage = InstallStage.DONE,
                                activeTab = DefinitionsTab.DEVICES,
                                preview = null,
                                driverPreview = null,
                                message = "安装成功：${result.packageInstalled.displayName}",
                            )
                        }
                    }
                    is PackageInstallResult.Conflict -> local.update {
                        it.copy(
                            stage = InstallStage.CONFLICT,
                            preview = result.candidate.toPreview(file.length()).copy(existingVersion = result.existing.version),
                        )
                    }
                }
            },
            onFailure = { failure ->
                local.update { it.copy(stage = InstallStage.ERROR, error = failure.asPackageError(sourceName).display()) }
            },
        )
    }

    private suspend fun installDriverPackage(file: File, sourceName: String, replace: Boolean) {
        val outcome = withContext(Dispatchers.IO) {
            runCatching { driverRepository.install(file.readBytes(), sourceName, replace) }
        }
        outcome.fold(
            onSuccess = { result ->
                when (result) {
                    is DriverInstallResult.Installed -> {
                        clearPending()
                        app.activity.record(
                            kind = com.Fusion.Btremix.core.activity.ActivityKind.PACKAGE,
                            title = if (result.replacedExisting) "升级驱动包" else "加载驱动包",
                            detail = "${result.driverInstalled.displayName} v${result.driverInstalled.version}",
                            packageId = result.driverInstalled.driverId,
                        )
                        local.update {
                            it.copy(
                                stage = InstallStage.DONE,
                                activeTab = DefinitionsTab.DRIVERS,
                                preview = null,
                                driverPreview = null,
                                message = if (result.replacedExisting) {
                                    "已升级驱动包：${result.driverInstalled.displayName}"
                                } else {
                                    "驱动包安装成功：${result.driverInstalled.displayName}"
                                },
                            )
                        }
                    }
                    is DriverInstallResult.Conflict -> local.update {
                        it.copy(
                            stage = InstallStage.CONFLICT,
                            driverPreview = result.candidate.toPreview(
                                sizeBytes = file.length(),
                                existingVersion = result.existing.version,
                                referencingPackageIds = result.referencingPackageIds,
                            ),
                        )
                    }
                }
            },
            onFailure = { failure ->
                local.update { it.copy(stage = InstallStage.ERROR, error = failure.asPackageError(sourceName).display()) }
            },
        )
    }

    fun cancelInstall() {
        clearPending()
        local.update {
            it.copy(stage = InstallStage.IDLE, preview = null, driverPreview = null, error = null)
        }
    }

    fun dismissMessage() = local.update { it.copy(message = null, stage = InstallStage.IDLE) }

    fun dismissError() = local.update { it.copy(error = null, stage = InstallStage.IDLE) }

    fun reload() {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                driverBootstrap.load()
                bootstrap.load()
            }
        }
    }

    private fun clearPending() {
        pendingFile?.delete()
        pendingFile = null
        pendingSourceName = null
        pendingImportKind = ImportKind.DEVICE_PACKAGE
    }

    private fun detectImportKind(bytes: ByteArray, sourceName: String): ImportKind {
        if (sourceName.endsWith(".${DriverPackageStore.PACKAGE_EXTENSION}", ignoreCase = true)) {
            return ImportKind.DRIVER_PACKAGE
        }
        val pkgJson = runCatching {
            ZipInputStream(bytes.inputStream()).use { zip ->
                var entry = zip.nextEntry
                while (entry != null) {
                    if (!entry.isDirectory && entry.name == "package.json") {
                        return@use zip.readBytes().decodeToString()
                    }
                    entry = zip.nextEntry
                }
                null
            }
        }.getOrNull()
        if (pkgJson != null) {
            val obj = runCatching { JsonParser.parse(pkgJson) as? JsonValue.Object }.getOrNull()
            if (obj != null && "driverFormat" in obj.values) {
                return ImportKind.DRIVER_PACKAGE
            }
        }
        return ImportKind.DEVICE_PACKAGE
    }

    private fun DevicePackage.toPreview(sizeBytes: Long) = PackagePreviewUi(
        packageId = packageId,
        displayName = displayName,
        version = version,
        author = definition.manifest.author,
        description = definition.manifest.description,
        capabilities = capabilities,
        matcherCount = matcherCount,
        assetCount = assets.size,
        sizeBytes = sizeBytes,
        driverRefId = definition.driverRef?.id,
        hasOverlayScript = driver?.role == DriverRole.OVERLAY,
    )

    private fun DriverPackage.toPreview(
        sizeBytes: Long,
        existingVersion: String?,
        referencingPackageIds: List<String>,
    ) = DriverPreviewUi(
        driverId = driverId,
        displayName = displayName,
        version = version,
        author = author,
        description = description,
        sha256Prefix = sha256.take(12),
        sizeBytes = sizeBytes,
        existingVersion = existingVersion,
        referencingPackageIds = referencingPackageIds,
    )

    private fun copyToCache(uri: Uri): File {
        val context = getApplication<Application>()
        val directory = File(context.cacheDir, "package-install").apply { mkdirs() }
        val file = File(directory, "install-${System.nanoTime()}.pkg")
        val input = context.contentResolver.openInputStream(uri)
            ?: throw PackageException(PackageError.StorageFailure("无法读取所选文件"))
        input.use { source -> file.outputStream().use { target -> source.copyTo(target) } }
        if (file.length() > PackageLimits().maxArchiveBytes) {
            file.delete()
            throw PackageException(PackageError.SizeLimitExceeded("文件超过 10MB 上限", uri.lastPathSegment))
        }
        return file
    }

    private fun displayName(uri: Uri): String? = runCatching {
        getApplication<Application>().contentResolver
            .query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
    }.getOrNull()

    private sealed interface PickResult {
        data class Device(val pkg: DevicePackage, val sizeBytes: Long) : PickResult
        data class Driver(
            val pkg: DriverPackage,
            val sizeBytes: Long,
            val existingVersion: String?,
            val referencingPackageIds: List<String>,
        ) : PickResult
    }
}

internal fun PackageError.display(): String = when (this) {
    is PackageError.PackageConflict -> "${detail}"
    is PackageError.DefinitionInvalid -> "定义无效：${detail}"
    is PackageError.UnsupportedFormat -> "不支持的包格式：${detail}"
    is PackageError.SizeLimitExceeded -> "文件超出限制：${detail}"
    is PackageError.StorageFailure -> "存储失败：${detail}"
    is PackageError.InvalidZip -> "不是有效的包文件：${detail}"
    is PackageError.MissingEntry -> detail
    is PackageError.UnsafePath -> "不安全的包路径：${detail}"
    is PackageError.MetadataMismatch -> "包元数据不一致：${detail}"
    is PackageError.MissingDriverDependency -> "缺少所需驱动包：${driverId}，请先导入对应的驱动包（.drpkg）"
    is PackageError.DriverInUse -> "该驱动包正被以下设备包引用，无法卸载：${referencingPackageIds.joinToString("、")}"
}
