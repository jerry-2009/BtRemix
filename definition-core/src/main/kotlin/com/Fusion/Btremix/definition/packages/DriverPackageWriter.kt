package com.Fusion.Btremix.definition.packages

import com.Fusion.Btremix.definition.json.JsonWriter
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Deterministic ZIP writer for standalone `.drpkg` driver packages (`driverFormat = 1`).
 */
object DriverPackageWriter {

    const val DETERMINISTIC_MTIME_MILLIS: Long = DevicePackageWriter.DETERMINISTIC_MTIME_MILLIS
    private const val PACKAGE_ENTRY = "package.json"

    fun encode(
        driverId: String,
        version: String,
        displayName: String,
        driverBytes: ByteArray,
        driverEntry: String = PackageDriver.DEFAULT_ENTRY,
        author: String? = null,
        description: String? = null,
        driverFormat: Int = DriverPackageFormat.CURRENT,
        fixedMtimeMillis: Long? = DETERMINISTIC_MTIME_MILLIS,
    ): ByteArray {
        require(driverFormat in DriverPackageFormat.SUPPORTED) { "Unsupported driverFormat: $driverFormat" }
        require(driverId.isNotBlank() && PACKAGE_ID_REGEX.matches(driverId)) { "Invalid driverId: $driverId" }
        require(version.isNotBlank()) { "Driver version must not be blank" }
        require(displayName.isNotBlank()) { "Driver displayName must not be blank" }
        val driver = PackageDriver.fromBytes(driverBytes, driverEntry, DriverRole.STANDALONE)
        val metadata = packageJson(
            driverId = driverId,
            version = version,
            displayName = displayName,
            driver = driver,
            author = author,
            description = description,
            driverFormat = driverFormat,
        )
        val output = ByteArrayOutputStream()
        ZipOutputStream(output).use { zip ->
            zip.writeEntry(PACKAGE_ENTRY, metadata.toByteArray(Charsets.UTF_8), fixedMtimeMillis)
            zip.writeEntry(driver.entry, driver.bytes, fixedMtimeMillis)
        }
        return output.toByteArray()
    }

    fun packageJson(
        driverId: String,
        version: String,
        displayName: String,
        driver: PackageDriver,
        author: String? = null,
        description: String? = null,
        driverFormat: Int = DriverPackageFormat.CURRENT,
    ): String = buildString {
        require(driverFormat in DriverPackageFormat.SUPPORTED)
        append("{\n")
        append("  \"driverFormat\": $driverFormat,\n")
        append("  \"id\": ${JsonWriter.quote(driverId)},\n")
        append("  \"version\": ${JsonWriter.quote(version)},\n")
        append("  \"displayName\": ${JsonWriter.quote(displayName)},\n")
        if (!author.isNullOrBlank()) {
            append("  \"author\": ${JsonWriter.quote(author)},\n")
        }
        if (!description.isNullOrBlank()) {
            append("  \"description\": ${JsonWriter.quote(description)},\n")
        }
        append("  \"driver\": {\n")
        append("    \"runtime\": ${JsonWriter.quote(PackageDriver.RUNTIME)},\n")
        append("    \"entry\": ${JsonWriter.quote(driver.entry)},\n")
        append("    \"sha256\": ${JsonWriter.quote(driver.sha256)}\n")
        append("  }\n")
        append("}\n")
    }

    private fun ZipOutputStream.writeEntry(name: String, bytes: ByteArray, fixedMtimeMillis: Long?) {
        val zipEntry = ZipEntry(name).apply {
            if (fixedMtimeMillis != null) time = fixedMtimeMillis
        }
        putNextEntry(zipEntry)
        write(bytes)
        closeEntry()
    }
}
