package com.Fusion.Btremix.definition.packages

/** Origin of a registered [DriverPackage]. */
enum class DriverPackageSource {
    BUILT_IN,
    INSTALLED,
}

/** Container versions understood by [DriverPackageReader] and [DriverPackageValidator]. */
object DriverPackageFormat {
    const val CURRENT: Int = 1
    val SUPPORTED: IntRange = 1..1
}

/** Defensive size and entry bounds enforced while streaming `.drpkg` archives into memory. */
data class DriverPackageLimits(
    val maxArchiveBytes: Long = 2L * 1024 * 1024,
    val maxTotalUncompressedBytes: Long = 4L * 1024 * 1024,
    val maxEntries: Int = 16,
    val maxSingleFileBytes: Long = PackageDriver.MAX_BYTES.toLong(),
)

/** Validated `.drpkg` standalone protocol driver package ready for registry registration. */
data class DriverPackage(
    val driverId: String,
    val version: String,
    val displayName: String,
    val driver: PackageDriver,
    val author: String? = null,
    val description: String? = null,
    val sourceName: String = "$driverId.${DriverPackageStore.PACKAGE_EXTENSION}",
    val source: DriverPackageSource = DriverPackageSource.INSTALLED,
    val driverFormat: Int = DriverPackageFormat.CURRENT,
) {
    val isBuiltIn: Boolean get() = source == DriverPackageSource.BUILT_IN
    val sha256: String get() = driver.sha256
}

/** Unvalidated contents extracted from a `.drpkg` archive before [DriverPackageValidator] runs. */
data class RawDriverPackage(
    val sourceName: String,
    val packageJson: String,
    val driver: PackageDriver,
)
