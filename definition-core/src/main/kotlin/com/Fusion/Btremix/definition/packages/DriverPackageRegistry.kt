package com.Fusion.Btremix.definition.packages

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Keeps loaded standalone protocol drivers keyed by `driverId`.
 *
 * Built-in drivers cannot be overwritten or removed by installed `.drpkg` packages.
 */
class DriverPackageRegistry {
    private val lock = Any()
    private val mutableDrivers = MutableStateFlow<List<DriverPackage>>(emptyList())

    /** All registered drivers, built-ins first, then installed drivers by id. */
    val drivers: StateFlow<List<DriverPackage>> = mutableDrivers.asStateFlow()

    fun all(): List<DriverPackage> = mutableDrivers.value

    fun find(driverId: String): DriverPackage? = mutableDrivers.value.firstOrNull { it.driverId == driverId }

    fun register(driverToRegister: DriverPackage, allowReplace: Boolean = false): DriverPackage = synchronized(lock) {
        val current = mutableDrivers.value
        val existing = current.firstOrNull { it.driverId == driverToRegister.driverId }
        if (existing != null) {
            if (existing.isBuiltIn && !driverToRegister.isBuiltIn) {
                throw PackageException(
                    PackageError.PackageConflict(
                        packageId = driverToRegister.driverId,
                        detail = "cannot replace built-in driver '${driverToRegister.driverId}'",
                        path = "package.json.id",
                    ),
                )
            }
            if (!allowReplace) {
                throw PackageException(
                    PackageError.PackageConflict(
                        packageId = driverToRegister.driverId,
                        detail = "driver '${driverToRegister.driverId}' is already registered",
                        path = "package.json.id",
                    ),
                )
            }
        }
        publish(current.filterNot { it.driverId == driverToRegister.driverId } + driverToRegister)
        driverToRegister
    }

    /** Atomically replaces all installed drivers while preserving built-ins. */
    fun replaceInstalled(drivers: List<DriverPackage>): List<DriverPackage> = synchronized(lock) {
        val builtIns = mutableDrivers.value.filter { it.isBuiltIn }
        val builtInIds = builtIns.mapTo(mutableSetOf()) { it.driverId }
        val installed = drivers
            .filter { !it.isBuiltIn }
            .filterNot { it.driverId in builtInIds }
        publish(builtIns + installed)
    }

    fun remove(driverId: String): Boolean = synchronized(lock) {
        val existing = mutableDrivers.value.firstOrNull { it.driverId == driverId } ?: return false
        if (existing.isBuiltIn) {
            throw PackageException(
                PackageError.PackageConflict(
                    packageId = driverId,
                    detail = "cannot remove built-in driver '$driverId'",
                ),
            )
        }
        publish(mutableDrivers.value.filterNot { it.driverId == driverId })
        true
    }

    fun clear() = synchronized(lock) { publish(emptyList()) }

    private fun publish(drivers: List<DriverPackage>): List<DriverPackage> {
        val sorted = drivers.sortedWith(
            compareBy({ it.source.ordinal }, { it.driverId }),
        )
        mutableDrivers.value = sorted
        return sorted
    }
}
