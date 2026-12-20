package com.Fusion.Btremix.definition.packages

import com.Fusion.Btremix.definition.api.LoadedDeviceDefinition

/** Where a registered package came from. Built-in packages ship inside the APK. */
enum class DevicePackageSource { BUILT_IN, INSTALLED }

/** Supported `.dcpkg` container versions. */
object DevicePackageFormat {
    const val CURRENT: Int = 1
    const val MULTI_DEVICE: Int = 3
    val SUPPORTED: IntRange = 1..3
}

data class PackageLimits(
    val maxArchiveBytes: Long = 10L * 1024 * 1024,
    val maxTotalUncompressedBytes: Long = 25L * 1024 * 1024,
    val maxEntries: Int = 256,
    val maxSingleFileBytes: Long = 5L * 1024 * 1024,
    val maxDriverBytes: Long = PackageDriver.MAX_BYTES.toLong(),
    val maxTotalDriverBytes: Long = 1024L * 1024,
    val maxDevicesPerPackage: Int = 64,
)

data class PackagedDevice(
    val packageId: String,
    val definitionId: String,
    val entryPath: String,
    val definition: LoadedDeviceDefinition,
    val driver: PackageDriver? = null,
    val iconPath: String? = null,
    // Include the owner version in StateFlow equality even for artwork-only upgrades.
    val packageVersion: String = definition.manifest.version,
) {
    val displayName: String get() = definition.manifest.displayName
    val version: String get() = definition.manifest.version
    val capabilities: List<String> get() = definition.manifest.capabilities.toList()
    val matcherCount: Int get() = definition.manifest.matchers.size
}

data class DevicePackage(
    val packageId: String,
    val version: String,
    val displayName: String,
    val author: String? = null,
    val description: String? = null,
    val homepage: String? = null,
    val minRuntime: String? = null,
    val sourceName: String,
    val devices: List<PackagedDevice>,
    val assets: List<String> = emptyList(),
    val source: DevicePackageSource = DevicePackageSource.INSTALLED,
    val packageFormat: Int = DevicePackageFormat.CURRENT,
) {
    init {
        require(devices.isNotEmpty())
        require(devices.all { it.packageId == packageId && it.definitionId == it.definition.id })
        require(devices.distinctBy { it.definitionId }.size == devices.size)
    }

    val isMultiDevice: Boolean get() = devices.size > 1
    val primaryDevice: PackagedDevice get() = devices.first()
    val capabilities: List<String> get() = devices.flatMap { it.capabilities }.distinct()
    val matcherCount: Int get() = devices.sumOf { it.matcherCount }
    val referencedDriverIds: Set<String> get() = devices.mapNotNull { it.definition.driverRef?.id }.toSet()
    val hasInlineScripts: Boolean get() = devices.any { it.driver != null }
    val maxSchemaVersion: Int get() = devices.maxOf { it.definition.manifest.schemaVersion }
    val isBuiltIn: Boolean get() = source == DevicePackageSource.BUILT_IN

    companion object {
        fun builtIn(
            definition: LoadedDeviceDefinition,
            sourceName: String = definition.manifest.id,
        ): DevicePackage = DevicePackage(
            packageId = definition.manifest.id,
            version = definition.manifest.version,
            displayName = definition.manifest.displayName,
            author = definition.manifest.author,
            description = definition.manifest.description,
            homepage = definition.manifest.homepage,
            minRuntime = definition.manifest.minRuntime,
            sourceName = sourceName,
            devices = listOf(
                PackagedDevice(
                    packageId = definition.manifest.id,
                    definitionId = definition.manifest.id,
                    entryPath = DevicePackageWriter.DEFAULT_ENTRY,
                    definition = definition,
                ),
            ),
            assets = emptyList(),
            source = DevicePackageSource.BUILT_IN,
            packageFormat = DevicePackageFormat.CURRENT,
        )
    }
}

data class RawDeviceEntry(
    val definitionId: String,
    val entryPath: String,
    val definitionJson: String,
    val driver: PackageDriver? = null,
    val iconPath: String? = null,
)

data class RawDevicePackage(
    val sourceName: String,
    val packageFormat: Int,
    val packageJson: String,
    val entries: List<RawDeviceEntry>,
    val assets: List<String>,
)
