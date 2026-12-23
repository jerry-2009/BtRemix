package com.Fusion.Btremix.definition.packages

import kotlinx.coroutines.flow.StateFlow

/** Outcome of installing a `.drpkg`. */
sealed interface DriverInstallResult {
    data class Installed(
        val driverInstalled: DriverPackage,
        val replacedExisting: Boolean = false,
    ) : DriverInstallResult

    /** The id is already installed; the caller must confirm a replacement. */
    data class Conflict(
        val candidate: DriverPackage,
        val existing: DriverPackage,
        val referencingPackageIds: List<String> = emptyList(),
    ) : DriverInstallResult
}

/**
 * Coordinates [DriverPackageStore] and [DriverPackageRegistry] with strict uninstall gating
 * when any built-in or installed device package references the driver.
 */
class DriverPackageManager(
    private val store: DriverPackageStore,
    private val reader: DriverPackageReader = DriverPackageReader(),
    private val validator: DriverPackageValidator = DriverPackageValidator(),
    val registry: DriverPackageRegistry = DriverPackageRegistry(),
    private val referencingDevicePackages: (String) -> List<String> = { emptyList() },
) {
    val drivers: StateFlow<List<DriverPackage>> get() = registry.drivers

    fun referencingPackagesOf(driverId: String): List<String> =
        referencingDevicePackages(driverId).distinct().sorted()

    fun registerBuiltIns(builtIns: List<DriverPackage>): List<PackageError> {
        val errors = mutableListOf<PackageError>()
        builtIns.forEach { pkg ->
            val builtIn = if (pkg.isBuiltIn) pkg else pkg.copy(source = DriverPackageSource.BUILT_IN)
            runCatching { registry.register(builtIn, allowReplace = true) }
                .onFailure { errors += it.asPackageError(builtIn.driverId) }
        }
        return errors
    }

    fun refreshInstalled(): List<PackageError> {
        val errors = mutableListOf<PackageError>()
        val loaded = store.list().mapNotNull { file ->
            runCatching { validator.validate(reader.read(file)) }
                .onFailure { errors += it.asPackageError(file.name) }
                .getOrNull()
        }
        registry.replaceInstalled(loaded)
        return errors
    }

    fun load(bytes: ByteArray, sourceName: String): DriverPackage =
        validator.validate(reader.read(bytes, sourceName))

    fun install(bytes: ByteArray, sourceName: String, replace: Boolean = false): DriverInstallResult =
        installLoaded(bytes, load(bytes, sourceName), replace)

    fun installLoaded(bytes: ByteArray, candidate: DriverPackage, replace: Boolean = false): DriverInstallResult {
        val existing = registry.find(candidate.driverId)
        if (existing != null && existing.isBuiltIn) {
            throw PackageException(
                PackageError.PackageConflict(
                    packageId = candidate.driverId,
                    detail = "cannot replace built-in driver '${candidate.driverId}'",
                    path = "package.json.id",
                ),
            )
        }
        if (existing != null && !replace) {
            return DriverInstallResult.Conflict(
                candidate = candidate,
                existing = existing,
                referencingPackageIds = referencingPackagesOf(candidate.driverId),
            )
        }

        val backup = if (store.exists(candidate.driverId)) store.read(store.packageFile(candidate.driverId)) else null
        store.write(candidate.driverId, bytes)
        try {
            registry.register(candidate, allowReplace = true)
        } catch (error: Throwable) {
            if (backup != null) store.write(candidate.driverId, backup) else store.delete(candidate.driverId)
            throw error
        }
        return DriverInstallResult.Installed(
            driverInstalled = candidate,
            replacedExisting = existing != null,
        )
    }

    fun uninstall(driverId: String): Boolean {
        val existing = registry.find(driverId) ?: return false
        if (existing.isBuiltIn) {
            throw PackageException(
                PackageError.PackageConflict(
                    packageId = driverId,
                    detail = "cannot remove built-in driver '$driverId'",
                ),
            )
        }
        val refs = referencingPackagesOf(driverId)
        if (refs.isNotEmpty()) {
            throw PackageException(PackageError.DriverInUse(driverId = driverId, referencingPackageIds = refs))
        }
        val deleted = store.delete(driverId)
        registry.remove(driverId)
        return deleted
    }
}
