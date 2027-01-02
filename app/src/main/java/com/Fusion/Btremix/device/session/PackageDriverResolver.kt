package com.Fusion.Btremix.device.session

import com.Fusion.Btremix.definition.api.LoadedDeviceDefinition
import com.Fusion.Btremix.definition.packages.DevicePackageRegistry
import com.Fusion.Btremix.definition.packages.DriverPackageRegistry
import com.Fusion.Btremix.definition.session.ResolvedDriverBundle
import com.Fusion.Btremix.driver.DriverTrustDomain

/**
 * Never bind a stale definition to a script from its replacement. Each session gets its own VM,
 * and built-in/shared trusted drivers may share an isolated sandbox process while unknown third-party
 * drivers stay strictly dedicated.
 */
internal fun DevicePackageRegistry.resolveDriverBundle(
    definition: LoadedDeviceDefinition,
    drivers: DriverPackageRegistry,
): ResolvedDriverBundle? {
    val device = findEnabledDevice(definition.id)?.takeIf { it.definition === definition } ?: return null
    val packageBuiltIn = findPackageByDefinition(definition.id)?.isBuiltIn == true
    val ref = definition.driverRef ?: return device.driver?.let {
        val domain = if (packageBuiltIn) {
            DriverTrustDomain.BuiltInOrShared("pkg:${device.packageId}")
        } else {
            DriverTrustDomain.Isolated(definition.id)
        }
        ResolvedDriverBundle(base = it, trustDomain = domain)
    }
    val driverPkg = drivers.find(ref.id) ?: return null
    val domain = when {
        driverPkg.isBuiltIn && device.driver == null -> DriverTrustDomain.BuiltInOrShared(driverPkg.driverId)
        driverPkg.isBuiltIn && packageBuiltIn -> DriverTrustDomain.BuiltInOrShared("${driverPkg.driverId}:${device.packageId}")
        else -> DriverTrustDomain.Isolated(definition.id)
    }
    return ResolvedDriverBundle(base = driverPkg.driver, overlay = device.driver, trustDomain = domain)
}
