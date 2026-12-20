package com.Fusion.Btremix.definition.packages

import com.Fusion.Btremix.core.bluetooth.api.BleScanResult
import com.Fusion.Btremix.core.bluetooth.api.BleService
import com.Fusion.Btremix.definition.api.DeviceMatchInput
import com.Fusion.Btremix.definition.api.DeviceMatchRule
import com.Fusion.Btremix.definition.api.LoadedDeviceDefinition
import com.Fusion.Btremix.definition.matcher.DefinitionMatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** A matching package together with the rule and priority that produced the match. */
data class DevicePackageMatch(
    val devicePackage: DevicePackage,
    val device: PackagedDevice,
    val priority: Int,
    val rule: DeviceMatchRule,
)

/**
 * Keeps the set of loaded device packages, keyed by `packageId`.
 *
 * A single active version per id is allowed. Registering an installed package over a built-in
 * package is always rejected; replacing an installed package requires `allowReplace = true`.
 */
class DevicePackageRegistry(
    private val enabled: (PackagedDevice) -> Boolean = { true },
) {
    private val lock = Any()
    private val mutablePackages = MutableStateFlow<List<DevicePackage>>(emptyList())

    /** All registered packages, built-ins first, then installed packages by id. */
    val packages: StateFlow<List<DevicePackage>> = mutablePackages.asStateFlow()

    fun all(): List<DevicePackage> = mutablePackages.value

    fun find(packageId: String): DevicePackage? = mutablePackages.value.firstOrNull { it.packageId == packageId }

    private var devicesByDefinitionId = emptyMap<String, PackagedDevice>()
    private var packagesByDefinitionId = emptyMap<String, DevicePackage>()

    fun findDevice(definitionId: String) = synchronized(lock) { devicesByDefinitionId[definitionId] }

    fun findEnabledDevice(definitionId: String) = findDevice(definitionId)?.takeIf(enabled)

    fun findPackageByDefinition(definitionId: String) = synchronized(lock) { packagesByDefinitionId[definitionId] }

    private fun conflict(candidate: DevicePackage, owners: Map<String, DevicePackage>): PackageError? {
        for (device in candidate.devices) {
            val owner = owners[device.definitionId] ?: continue
            if (owner.packageId != candidate.packageId) {
                return PackageError.DefinitionConflict(device.definitionId, owner.packageId, candidate.packageId)
            }
        }
        return null
    }

    internal fun checkDefinitions(candidate: DevicePackage) = synchronized(lock) {
        conflict(candidate, packagesByDefinitionId)?.let { throw PackageException(it) }
    }

    fun register(packageToRegister: DevicePackage, allowReplace: Boolean = false): DevicePackage = synchronized(lock) {
        val current = mutablePackages.value
        val existing = current.firstOrNull { it.packageId == packageToRegister.packageId }
        if (existing != null) {
            if (existing.isBuiltIn && !packageToRegister.isBuiltIn) {
                throw PackageException(
                    PackageError.PackageConflict(
                        packageId = packageToRegister.packageId,
                        detail = "cannot replace built-in package '${packageToRegister.packageId}'",
                        path = "package.json.id",
                    ),
                )
            }
            if (!allowReplace) {
                throw PackageException(
                    PackageError.PackageConflict(
                        packageId = packageToRegister.packageId,
                        detail = "package '${packageToRegister.packageId}' is already registered",
                        path = "package.json.id",
                    ),
                )
            }
        }
        checkDefinitions(packageToRegister)
        publish(current.filterNot { it.packageId == packageToRegister.packageId } + packageToRegister)
        packageToRegister
    }

    /**
     * Atomically replaces all installed packages while preserving built-ins. Used by startup
     * reload so that a corrupt package dropping out cannot leave a stale registration behind.
     */
    fun replaceInstalled(
        packages: List<DevicePackage>,
        onRejected: (PackageError) -> Unit = {},
    ): List<DevicePackage> = synchronized(lock) {
        val accepted = mutablePackages.value.filter { it.isBuiltIn }.associateBy { it.packageId }.toMutableMap()
        val owners = mutableMapOf<String, DevicePackage>()
        accepted.values.forEach { pkg -> pkg.devices.forEach { owners[it.definitionId] = pkg } }
        for (pkg in packages.filterNot { it.isBuiltIn }.sortedBy { it.packageId }) {
            val error = if (pkg.packageId in accepted) {
                PackageError.PackageConflict(pkg.packageId, "package already registered")
            } else conflict(pkg, owners)
            if (error != null) {
                onRejected(error)
                continue
            }
            accepted[pkg.packageId] = pkg
            pkg.devices.forEach { owners[it.definitionId] = pkg }
        }
        publish(accepted.values.toList())
    }

    fun remove(packageId: String): Boolean = synchronized(lock) {
        val existing = mutablePackages.value.firstOrNull { it.packageId == packageId } ?: return false
        if (existing.isBuiltIn) {
            throw PackageException(
                PackageError.PackageConflict(
                    packageId = packageId,
                    detail = "cannot remove built-in package '$packageId'",
                ),
            )
        }
        publish(mutablePackages.value.filterNot { it.packageId == packageId })
        true
    }

    fun clear() = synchronized(lock) { publish(emptyList()) }

    fun definitions(): List<LoadedDeviceDefinition> = mutablePackages.value.flatMap { it.devices }.map { it.definition }

    /**
     * Finds the highest-priority matching package for a neutral input (MELODY_BRIDGE_SPEC §11.3) and
     * reports which rule matched, preserving registry order on ties. The extra detail lets the UI (and
     * the Melody registry) show why a device was recognised instead of silently applying a definition.
     */
    fun match(input: DeviceMatchInput): DevicePackageMatch? = mutablePackages.value
        .asSequence()
        .flatMap { pkg -> pkg.devices.asSequence().filter(enabled).map { pkg to it } }
        .mapNotNull { (pkg, device) ->
            DefinitionMatcher.rank(device.definition, input)?.let { match ->
                DevicePackageMatch(pkg, device, match.priority, match.rule)
            }
        }
        .maxByOrNull { it.priority }

    /** Scan-time convenience; equivalent to matching [DeviceMatchInput.Advertisement]. */
    fun match(scan: BleScanResult): DevicePackageMatch? = match(DeviceMatchInput.Advertisement(scan))

    /**
     * Connect-time match over discovered GATT services, used when the advertised scan data did not
     * identify the device. Ties keep registry order, like [match].
     */
    fun match(services: List<BleService>): DevicePackageMatch? = mutablePackages.value
        .asSequence()
        .flatMap { pkg -> pkg.devices.asSequence().filter(enabled).map { pkg to it } }
        .mapNotNull { (pkg, device) ->
            DefinitionMatcher.rankServices(device.definition, services)?.let { match ->
                DevicePackageMatch(pkg, device, match.priority, match.rule)
            }
        }
        .maxByOrNull { it.priority }

    /** Finds the highest-priority matching package for a scan result. */
    fun findMatch(scan: BleScanResult): DevicePackage? = match(scan)?.devicePackage

    /** Finds the highest-priority matching package for a neutral input. */
    fun findMatch(input: DeviceMatchInput): DevicePackage? = match(input)?.devicePackage

    private fun publish(packages: List<DevicePackage>): List<DevicePackage> {
        val sorted = packages.sortedWith(
            compareBy({ it.source.ordinal }, { it.packageId }),
        )
        if (sorted == mutablePackages.value) return mutablePackages.value
        devicesByDefinitionId = sorted.flatMap { it.devices }.associateBy { it.definitionId }
        packagesByDefinitionId = buildMap {
            sorted.forEach { pkg -> pkg.devices.forEach { put(it.definitionId, pkg) } }
        }
        mutablePackages.value = sorted
        return sorted
    }
}
