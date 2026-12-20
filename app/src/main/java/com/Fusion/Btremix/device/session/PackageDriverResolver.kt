package com.Fusion.Btremix.device.session

import com.Fusion.Btremix.definition.api.LoadedDeviceDefinition
import com.Fusion.Btremix.definition.packages.DevicePackageRegistry
import com.Fusion.Btremix.definition.packages.DriverPackageRegistry
import com.Fusion.Btremix.definition.session.ResolvedDriverBundle

/** Never bind a stale definition to a script from its replacement. Each session creates its own VM. */
internal fun DevicePackageRegistry.resolveDriverBundle(
    definition: LoadedDeviceDefinition,
    drivers: DriverPackageRegistry,
): ResolvedDriverBundle? {
    val device = findEnabledDevice(definition.id)?.takeIf { it.definition === definition } ?: return null
    val ref = definition.driverRef ?: return device.driver?.let { ResolvedDriverBundle(base = it) }
    val base = drivers.find(ref.id)?.driver ?: return null
    return ResolvedDriverBundle(base = base, overlay = device.driver)
}
