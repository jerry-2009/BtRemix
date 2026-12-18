package com.Fusion.Btremix.tools.btxc

import com.Fusion.Btremix.definition.json.JsonValue
import com.Fusion.Btremix.definition.packages.DriverPackageFormat
import com.Fusion.Btremix.definition.packages.DriverPackageReader
import com.Fusion.Btremix.definition.packages.DriverPackageValidator
import com.Fusion.Btremix.definition.packages.DriverPackageWriter
import com.Fusion.Btremix.definition.packages.PackageDriver
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path

/** Result of compiling a standalone `driver.btdsl.json5` source into a `.drpkg` archive. */
data class CompiledDriverPackage(
    val driverId: String,
    val version: String,
    val displayName: String,
    val drpkgBytes: ByteArray,
    val packageJson: String,
)

/**
 * Compiles a `driver.btdsl.json5` manifest and its `driver/<name>.js` script into a deterministic
 * standalone `.drpkg` driver package (`driverFormat = 1`).
 */
class DriverPackCompiler {
    fun compile(entryFile: Path): CompiledDriverPackage {
        val normalizedEntry = entryFile.toAbsolutePath().normalize()
        val fileLabel = normalizedEntry.toString()
        if (!Files.isRegularFile(normalizedEntry, LinkOption.NOFOLLOW_LINKS)) {
            throw BtxcException("Driver source does not exist: $normalizedEntry")
        }
        val parsed = Json5Parser.parse(Files.readString(normalizedEntry), fileLabel) as? JsonValue.Object
            ?: throw BtxcException("Driver root must be an object", SourceSpan(fileLabel, 1, 1))

        val forbiddenKeys = parsed.values.keys.filter { it in FORBIDDEN_DEVICE_KEYS }
        if (forbiddenKeys.isNotEmpty()) {
            throw BtxcException(
                "Driver source must not contain device definition sections: ${forbiddenKeys.joinToString()}",
                SourceSpan(fileLabel, 1, 1),
            )
        }
        val unknownKeys = parsed.values.keys.filter { it !in ALLOWED_DRIVER_KEYS }
        if (unknownKeys.isNotEmpty()) {
            throw BtxcException(
                "Unknown driver manifest field(s): ${unknownKeys.joinToString()}",
                SourceSpan(fileLabel, 1, 1),
            )
        }

        val driverFormat = (parsed.values["driverFormat"] as? JsonValue.NumberValue)?.raw?.toIntOrNull()
            ?: DriverPackageFormat.CURRENT
        if (driverFormat !in DriverPackageFormat.SUPPORTED) {
            throw BtxcException("Unsupported driverFormat=$driverFormat", SourceSpan(fileLabel, 1, 1))
        }

        val driverId = (parsed.values["id"] as? JsonValue.StringValue)?.value?.takeIf { it.isNotBlank() }
            ?: throw BtxcException("Driver manifest requires non-blank 'id'", SourceSpan(fileLabel, 1, 1))
        val version = (parsed.values["version"] as? JsonValue.StringValue)?.value?.takeIf { it.isNotBlank() }
            ?: throw BtxcException("Driver manifest requires non-blank 'version'", SourceSpan(fileLabel, 1, 1))
        val displayName = (parsed.values["displayName"] as? JsonValue.StringValue)?.value?.takeIf { it.isNotBlank() }
            ?: throw BtxcException("Driver manifest requires non-blank 'displayName'", SourceSpan(fileLabel, 1, 1))
        val author = optionalString(parsed.values["author"], "author", fileLabel)
        val description = optionalString(parsed.values["description"], "description", fileLabel)

        val driverSpec = parsed.values["driver"]?.let {
            (it as? JsonValue.Object)?.values
                ?: throw BtxcException("driver must be an object", SourceSpan(fileLabel, 1, 1))
        }
        if (driverSpec != null) {
            val bad = driverSpec.keys.filter { it !in setOf("entry", "runtime") }
            if (bad.isNotEmpty()) {
                throw BtxcException("Unsupported driver field(s): ${bad.joinToString()}", SourceSpan(fileLabel, 1, 1))
            }
            if ("runtime" in driverSpec && driverSpec["runtime"] != JsonValue.StringValue(PackageDriver.RUNTIME)) {
                throw BtxcException("Unsupported driver runtime '${driverSpec["runtime"]}'", SourceSpan(fileLabel, 1, 1))
            }
        }
        val entry = driverSpec?.get("entry")?.let {
            (it as? JsonValue.StringValue)?.value
                ?: throw BtxcException("Invalid driver.entry", SourceSpan(fileLabel, 1, 1))
        } ?: PackageDriver.DEFAULT_ENTRY
        if (".." in entry || !Regex("""driver/[A-Za-z0-9._-]+\.js""").matches(entry)) {
            throw BtxcException("Invalid driver.entry '$entry'", SourceSpan(fileLabel, 1, 1))
        }

        val dir = normalizedEntry.parent
        val scriptFile = dir.resolve(entry)
        if (Files.isSymbolicLink(scriptFile.parent) || !Files.isRegularFile(scriptFile, LinkOption.NOFOLLOW_LINKS)) {
            throw BtxcException("Missing or unsafe driver script: $scriptFile", SourceSpan(fileLabel, 1, 1))
        }
        val scriptBytes = Files.newInputStream(scriptFile, LinkOption.NOFOLLOW_LINKS).use {
            it.readNBytes(PackageDriver.MAX_BYTES + 1)
        }
        if (scriptBytes.size > PackageDriver.MAX_BYTES) {
            throw BtxcException("Driver exceeds 256 KiB: $scriptFile", SourceSpan(fileLabel, 1, 1))
        }

        val drpkgBytes = DriverPackageWriter.encode(
            driverId = driverId,
            version = version,
            displayName = displayName,
            driverBytes = scriptBytes,
            driverEntry = entry,
            author = author,
            description = description,
            driverFormat = driverFormat,
            fixedMtimeMillis = DriverPackageWriter.DETERMINISTIC_MTIME_MILLIS,
        )
        val raw = DriverPackageReader().read(drpkgBytes, "$driverId-$version.drpkg")
        DriverPackageValidator().validate(raw)

        return CompiledDriverPackage(
            driverId = driverId,
            version = version,
            displayName = displayName,
            drpkgBytes = drpkgBytes,
            packageJson = raw.packageJson,
        )
    }

    private fun optionalString(value: JsonValue?, field: String, fileLabel: String): String? = when (value) {
        null, JsonValue.NullValue -> null
        is JsonValue.StringValue -> value.value
        else -> throw BtxcException("'$field' must be a string", SourceSpan(fileLabel, 1, 1))
    }

    companion object {
        const val DRIVER_MANIFEST_FILENAME = "driver.btdsl.json5"
        private val ALLOWED_DRIVER_KEYS = setOf("driverFormat", "id", "version", "displayName", "author", "description", "driver")
        private val FORBIDDEN_DEVICE_KEYS = setOf(
            "manifest", "protocol", "states", "actions", "triggers", "ui", "melody", "enums", "driverRef",
        )
    }
}
