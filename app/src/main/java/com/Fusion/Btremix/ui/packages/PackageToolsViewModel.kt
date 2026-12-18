package com.Fusion.Btremix.ui.packages

import android.app.Application
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.Fusion.Btremix.BtRemixApplication
import com.Fusion.Btremix.definition.api.LoadedDeviceDefinition
import com.Fusion.Btremix.definition.json.JsonParser
import com.Fusion.Btremix.definition.json.JsonValue
import com.Fusion.Btremix.definition.packages.DevicePackage
import com.Fusion.Btremix.definition.packages.DriverInstallResult
import com.Fusion.Btremix.definition.packages.DriverPackage
import com.Fusion.Btremix.definition.packages.DriverPackageStore
import com.Fusion.Btremix.definition.packages.DriverRole
import com.Fusion.Btremix.definition.packages.PackageError
import com.Fusion.Btremix.definition.packages.PackageException
import com.Fusion.Btremix.definition.packages.PackageInstallResult
import com.Fusion.Btremix.definition.packages.PackageLimits
import com.Fusion.Btremix.definition.packages.PackageLoadFailure
import com.Fusion.Btremix.definition.packages.asPackageError
import java.io.File
import java.util.zip.ZipInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class PackageToolsTab { DEVICES, DRIVERS }

/** One row in the developer tools device-package list. */
data class PackageListItem(
    val packageId: String,
    val displayName: String,
    val version: String,
    val sourceName: String,
    val isBuiltIn: Boolean,
    val capabilities: List<String>,
    val matcherCount: Int,
    val assetCount: Int,
    val driverRefId: String? = null,
    val hasOverlayScript: Boolean = false,
)

/** One row in the developer tools driver-package list. */
data class DriverListItem(
    val driverId: String,
    val displayName: String,
    val version: String,
    val sourceName: String,
    val sha256Prefix: String,
    val isBuiltIn: Boolean,
    val referencingPackageIds: List<String> = emptyList(),
)

/** A package failure paired with the file it came from, ready for display. */
data class PackageErrorItem(
    val sourceName: String?,
    val error: PackageError,
)

/** Asks the user to confirm replacing an already installed package id. */
data class ReplacePrompt(
    val packageId: String,
    val displayName: String,
    val existingVersion: String,
    val candidateVersion: String,
)

/** Asks the user to confirm replacing an already installed driver id. */
data class DriverReplacePrompt(
    val driverId: String,
    val displayName: String,
    val existingVersion: String,
    val candidateVersion: String,
    val referencingPackageIds: List<String> = emptyList(),
)

/** Renders a registered package's `ui` section without connecting to a device. */
data class PackageUiPreview(
    val packageId: String,
    val displayName: String,
    val version: String,
    val definition: LoadedDeviceDefinition,
)

data class PackageToolsUiState(
    val packages: List<PackageListItem> = emptyList(),
    val loading: Boolean = false,
    val installing: Boolean = false,
    val errors: List<PackageErrorItem> = emptyList(),
    val selectedPackageId: String? = null,
    val replacePrompt: ReplacePrompt? = null,
    val preview: PackageUiPreview? = null,
    val message: String? = null,
    val activeTab: PackageToolsTab = PackageToolsTab.DEVICES,
    val drivers: List<DriverListItem> = emptyList(),
    val selectedDriverId: String? = null,
    val driverReplacePrompt: DriverReplacePrompt? = null,
)

/**
 * Developer tools state for installing, listing and removing `.dcpkg` device packages and
 * `.drpkg` standalone protocol driver packages.
 */
class PackageToolsViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as BtRemixApplication
    private val bootstrap = app.packageBootstrap
    private val driverBootstrap = app.driverBootstrap
    private val manager = app.packages
    private val driverManager = app.drivers
    private val mutableState = MutableStateFlow(PackageToolsUiState(loading = true))
    val state: StateFlow<PackageToolsUiState> = mutableState.asStateFlow()

    private var pendingInstallFile: File? = null
    private var pendingSourceName: String? = null
    private var pendingIsDriver: Boolean = false

    init {
        viewModelScope.launch {
            manager.packages.collect { packages ->
                mutableState.update { current ->
                    current.copy(
                        packages = packages.map(::toListItem),
                        drivers = driverManager.drivers.value.map(::toDriverItem),
                    )
                }
            }
        }
        viewModelScope.launch {
            driverManager.drivers.collect { drivers ->
                mutableState.update { current ->
                    current.copy(drivers = drivers.map(::toDriverItem))
                }
            }
        }
        viewModelScope.launch {
            bootstrap.ready.collect { ready ->
                mutableState.update { it.copy(loading = !(ready && driverBootstrap.ready.value)) }
            }
        }
        viewModelScope.launch {
            driverBootstrap.ready.collect { ready ->
                mutableState.update { it.copy(loading = !(ready && bootstrap.ready.value)) }
            }
        }
        viewModelScope.launch {
            bootstrap.failures.collect { failures ->
                val all = driverBootstrap.failures.value + failures
                mutableState.update { it.copy(errors = all.map(::toErrorItem)) }
            }
        }
        viewModelScope.launch {
            driverBootstrap.failures.collect { failures ->
                val all = failures + bootstrap.failures.value
                mutableState.update { it.copy(errors = all.map(::toErrorItem)) }
            }
        }
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                driverBootstrap.loadIfNeeded()
                bootstrap.loadIfNeeded()
            }
        }
    }

    fun selectTab(tab: PackageToolsTab) {
        mutableState.update { it.copy(activeTab = tab) }
    }

    /** Re-reads drivers first, then built-in definitions and installed device packages. */
    fun reload() {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                driverBootstrap.load()
                bootstrap.load()
            }
        }
    }

    fun install(uri: Uri) {
        if (mutableState.value.installing) return
        clearPendingInstall()
        viewModelScope.launch {
            mutableState.update {
                it.copy(installing = true, message = null, replacePrompt = null, driverReplacePrompt = null)
            }
            val outcome = withContext(Dispatchers.IO) {
                runCatching {
                    val file = copyToCache(uri)
                    val sourceName = displayName(uri) ?: file.name
                    val bytes = file.readBytes()
                    val isDriver = detectIsDriver(bytes, sourceName)
                    commitInstall(file, bytes, sourceName, isDriver = isDriver, replace = false)
                }.getOrElse { failure ->
                    InstallOutcome.Failed(null, PackageErrorItem(null, failure.asPackageError(uri.lastPathSegment)))
                }
            }
            consume(outcome)
        }
    }

    fun confirmReplace() {
        val file = pendingInstallFile ?: return
        val sourceName = pendingSourceName ?: file.name
        val isDriver = pendingIsDriver
        pendingInstallFile = null
        pendingSourceName = null
        pendingIsDriver = false
        viewModelScope.launch {
            mutableState.update { it.copy(installing = true, replacePrompt = null, driverReplacePrompt = null) }
            val outcome = withContext(Dispatchers.IO) {
                commitInstall(file, file.readBytes(), sourceName, isDriver = isDriver, replace = true)
            }
            consume(outcome)
        }
    }

    fun cancelReplace() {
        clearPendingInstall()
        mutableState.update { it.copy(replacePrompt = null, driverReplacePrompt = null) }
    }

    fun delete(packageId: String) {
        viewModelScope.launch {
            val failure = withContext(Dispatchers.IO) {
                runCatching { manager.uninstall(packageId) }.exceptionOrNull()?.asPackageError(packageId)
            }
            if (failure == null) {
                mutableState.update {
                    it.copy(
                        message = "Removed $packageId",
                        selectedPackageId = null,
                        preview = it.preview?.takeUnless { preview -> preview.packageId == packageId },
                    )
                }
            } else {
                mutableState.update { it.copy(errors = listOf(PackageErrorItem(packageId, failure)) + it.errors) }
            }
        }
    }

    fun deleteDriver(driverId: String) {
        viewModelScope.launch {
            val failure = withContext(Dispatchers.IO) {
                runCatching { driverManager.uninstall(driverId) }.exceptionOrNull()?.asPackageError(driverId)
            }
            if (failure == null) {
                mutableState.update { it.copy(message = "Removed driver $driverId", selectedDriverId = null) }
            } else {
                mutableState.update { it.copy(errors = listOf(PackageErrorItem(driverId, failure)) + it.errors) }
            }
        }
    }

    /** Opens the developer-tools UI preview for a registered package. */
    fun preview(packageId: String) {
        val packageToPreview = manager.registry.find(packageId) ?: return
        mutableState.update {
            it.copy(
                preview = PackageUiPreview(
                    packageId = packageToPreview.packageId,
                    displayName = packageToPreview.displayName,
                    version = packageToPreview.version,
                    definition = packageToPreview.definition,
                ),
            )
        }
    }

    fun dismissPreview() = mutableState.update { it.copy(preview = null) }

    fun select(packageId: String?) {
        mutableState.update { it.copy(selectedPackageId = if (it.selectedPackageId == packageId) null else packageId) }
    }

    fun selectDriver(driverId: String?) {
        mutableState.update { it.copy(selectedDriverId = if (it.selectedDriverId == driverId) null else driverId) }
    }

    fun dismissMessage() = mutableState.update { it.copy(message = null) }

    fun clearErrors() = mutableState.update { it.copy(errors = emptyList()) }

    private fun commitInstall(
        file: File,
        bytes: ByteArray,
        sourceName: String,
        isDriver: Boolean,
        replace: Boolean,
    ): InstallOutcome = runCatching {
        if (isDriver) {
            when (val result = driverManager.install(bytes, sourceName, replace)) {
                is DriverInstallResult.Installed -> InstallOutcome.Installed(
                    tempFile = file,
                    message = if (result.replacedExisting) {
                        "Upgraded driver ${result.driverInstalled.driverId}"
                    } else {
                        "Installed driver ${result.driverInstalled.driverId}"
                    },
                    targetTab = PackageToolsTab.DRIVERS,
                )
                is DriverInstallResult.Conflict -> InstallOutcome.NeedsDriverReplace(
                    tempFile = file,
                    sourceName = sourceName,
                    prompt = DriverReplacePrompt(
                        driverId = result.existing.driverId,
                        displayName = result.candidate.displayName,
                        existingVersion = result.existing.version,
                        candidateVersion = result.candidate.version,
                        referencingPackageIds = result.referencingPackageIds,
                    ),
                )
            }
        } else {
            when (val result = manager.install(bytes, sourceName, replace)) {
                is PackageInstallResult.Installed -> InstallOutcome.Installed(
                    tempFile = file,
                    message = "Installed ${result.packageInstalled.packageId}",
                    targetTab = PackageToolsTab.DEVICES,
                )
                is PackageInstallResult.Conflict -> InstallOutcome.NeedsReplace(
                    tempFile = file,
                    sourceName = sourceName,
                    prompt = ReplacePrompt(
                        packageId = result.existing.packageId,
                        displayName = result.candidate.displayName,
                        existingVersion = result.existing.version,
                        candidateVersion = result.candidate.version,
                    ),
                )
            }
        }
    }.getOrElse { failure ->
        InstallOutcome.Failed(tempFile = file, error = PackageErrorItem(sourceName, failure.asPackageError(sourceName)))
    }

    private fun consume(outcome: InstallOutcome) {
        when (outcome) {
            is InstallOutcome.Installed -> {
                outcome.tempFile.delete()
                mutableState.update {
                    it.copy(
                        installing = false,
                        activeTab = outcome.targetTab,
                        message = outcome.message,
                    )
                }
            }
            is InstallOutcome.NeedsReplace -> {
                pendingInstallFile = outcome.tempFile
                pendingSourceName = outcome.sourceName
                pendingIsDriver = false
                mutableState.update { it.copy(installing = false, replacePrompt = outcome.prompt) }
            }
            is InstallOutcome.NeedsDriverReplace -> {
                pendingInstallFile = outcome.tempFile
                pendingSourceName = outcome.sourceName
                pendingIsDriver = true
                mutableState.update { it.copy(installing = false, driverReplacePrompt = outcome.prompt) }
            }
            is InstallOutcome.Failed -> {
                outcome.tempFile?.delete()
                mutableState.update {
                    it.copy(installing = false, errors = listOf(outcome.error) + it.errors)
                }
            }
        }
    }

    private fun detectIsDriver(bytes: ByteArray, sourceName: String): Boolean {
        if (sourceName.endsWith(".${DriverPackageStore.PACKAGE_EXTENSION}", ignoreCase = true)) return true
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
        }.getOrNull() ?: return false
        val obj = runCatching { JsonParser.parse(pkgJson) as? JsonValue.Object }.getOrNull() ?: return false
        return "driverFormat" in obj.values
    }

    private fun clearPendingInstall() {
        pendingInstallFile?.delete()
        pendingInstallFile = null
        pendingSourceName = null
        pendingIsDriver = false
    }

    private fun copyToCache(uri: Uri): File {
        val context = getApplication<Application>()
        return try {
            val directory = File(context.cacheDir, INSTALL_CACHE_DIRECTORY).apply { mkdirs() }
            val file = File(directory, "install-${System.nanoTime()}.pkg")
            val input = context.contentResolver.openInputStream(uri)
                ?: throw PackageException(PackageError.StorageFailure("cannot open the selected file"))
            input.use { source -> file.outputStream().use { target -> source.copyTo(target) } }
            if (file.length() > MAX_ARCHIVE_BYTES) {
                val length = file.length()
                file.delete()
                throw PackageException(
                    PackageError.SizeLimitExceeded(
                        detail = "archive is $length bytes, limit is $MAX_ARCHIVE_BYTES bytes",
                        path = uri.lastPathSegment,
                    ),
                )
            }
            file
        } catch (error: PackageException) {
            throw error
        } catch (error: Exception) {
            throw PackageException(PackageError.StorageFailure(error.message ?: "cannot read the selected file"))
        }
    }

    private fun displayName(uri: Uri): String? = runCatching {
        getApplication<Application>().contentResolver
            .query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
    }.getOrNull()

    private fun toListItem(packageItem: DevicePackage) = PackageListItem(
        packageId = packageItem.packageId,
        displayName = packageItem.displayName,
        version = packageItem.version,
        sourceName = packageItem.sourceName,
        isBuiltIn = packageItem.isBuiltIn,
        capabilities = packageItem.capabilities,
        matcherCount = packageItem.matcherCount,
        assetCount = packageItem.assets.size,
        driverRefId = packageItem.definition.driverRef?.id,
        hasOverlayScript = packageItem.driver?.role == DriverRole.OVERLAY,
    )

    private fun toDriverItem(driverItem: DriverPackage) = DriverListItem(
        driverId = driverItem.driverId,
        displayName = driverItem.displayName,
        version = driverItem.version,
        sourceName = driverItem.sourceName,
        sha256Prefix = driverItem.sha256.take(12),
        isBuiltIn = driverItem.isBuiltIn,
        referencingPackageIds = driverManager.referencingPackagesOf(driverItem.driverId),
    )

    private fun toErrorItem(failure: PackageLoadFailure) = PackageErrorItem(failure.sourceName, failure.error)

    private sealed interface InstallOutcome {
        val tempFile: File?

        data class Installed(
            override val tempFile: File,
            val message: String,
            val targetTab: PackageToolsTab,
        ) : InstallOutcome

        data class NeedsReplace(
            override val tempFile: File,
            val sourceName: String,
            val prompt: ReplacePrompt,
        ) : InstallOutcome

        data class NeedsDriverReplace(
            override val tempFile: File,
            val sourceName: String,
            val prompt: DriverReplacePrompt,
        ) : InstallOutcome

        data class Failed(override val tempFile: File?, val error: PackageErrorItem) : InstallOutcome
    }

    companion object {
        private const val INSTALL_CACHE_DIRECTORY = "package-install"
        private val MAX_ARCHIVE_BYTES = PackageLimits().maxArchiveBytes
    }
}
