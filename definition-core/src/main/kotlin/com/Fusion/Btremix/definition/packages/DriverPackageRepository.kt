package com.Fusion.Btremix.definition.packages

import kotlinx.coroutines.flow.StateFlow

/** Repository facade for standalone `.drpkg` driver packages. */
class DriverPackageRepository(
    private val manager: DriverPackageManager,
) {
    val drivers: StateFlow<List<DriverPackage>> get() = manager.drivers

    fun find(driverId: String): DriverPackage? = manager.registry.find(driverId)

    fun referencingPackagesOf(driverId: String): List<String> = manager.referencingPackagesOf(driverId)

    fun load(bytes: ByteArray, sourceName: String): DriverPackage = manager.load(bytes, sourceName)

    fun install(bytes: ByteArray, sourceName: String, replace: Boolean = false): DriverInstallResult =
        manager.install(bytes, sourceName, replace)

    fun installLoaded(bytes: ByteArray, candidate: DriverPackage, replace: Boolean = false): DriverInstallResult =
        manager.installLoaded(bytes, candidate, replace)

    fun uninstall(driverId: String): Boolean = manager.uninstall(driverId)

    fun refresh(): List<PackageError> = manager.refreshInstalled()
}
