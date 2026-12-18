package com.Fusion.Btremix.definition.packages

import com.Fusion.Btremix.definition.json.JsonParseException
import com.Fusion.Btremix.definition.json.JsonParser
import com.Fusion.Btremix.definition.json.JsonValue

/**
 * Validates the parsed contents of a `.drpkg` archive and produces a [DriverPackage].
 */
class DriverPackageValidator {

    fun validate(
        raw: RawDriverPackage,
        source: DriverPackageSource = DriverPackageSource.INSTALLED,
    ): DriverPackage {
        val root = try {
            JsonParser.parse(raw.packageJson)
        } catch (error: JsonParseException) {
            throw PackageException(
                PackageError.UnsupportedFormat(
                    detail = "package.json is not valid JSON: ${error.message}",
                    path = "package.json",
                ),
            )
        }
        val obj = root as? JsonValue.Object
            ?: throw PackageException(PackageError.UnsupportedFormat("package.json must be a JSON object", "package.json"))

        val driverFormat = (obj.values["driverFormat"] as? JsonValue.NumberValue)?.raw?.toIntOrNull()
        if (driverFormat == null || driverFormat !in DriverPackageFormat.SUPPORTED) {
            throw PackageException(
                PackageError.UnsupportedFormat(
                    detail = "unsupported driverFormat '${obj.values["driverFormat"]}'",
                    path = "package.json.driverFormat",
                ),
            )
        }

        val driverId = (obj.values["id"] as? JsonValue.StringValue)?.value
            ?.takeIf { it.isNotBlank() && PACKAGE_ID_REGEX.matches(it) }
            ?: throw PackageException(
                PackageError.MetadataMismatch(
                    detail = "package.json.id must be a valid driver identifier",
                    path = "package.json.id",
                ),
            )

        val version = (obj.values["version"] as? JsonValue.StringValue)?.value
            ?.takeIf { it.isNotBlank() }
            ?: throw PackageException(
                PackageError.MetadataMismatch(
                    detail = "package.json.version must be a non-blank string",
                    path = "package.json.version",
                ),
            )

        val displayName = (obj.values["displayName"] as? JsonValue.StringValue)?.value
            ?.takeIf { it.isNotBlank() }
            ?: throw PackageException(
                PackageError.MetadataMismatch(
                    detail = "package.json.displayName must be a non-blank string",
                    path = "package.json.displayName",
                ),
            )

        val author = optionalString(obj.values["author"], "package.json.author")
        val description = optionalString(obj.values["description"], "package.json.description")

        val driverObj = obj.values["driver"] as? JsonValue.Object
            ?: throw PackageException(
                PackageError.UnsupportedFormat("expected driver object", "package.json.driver"),
            )
        verifyDriverObject(driverObj, raw.driver, allowRole = false)

        return DriverPackage(
            driverId = driverId,
            version = version,
            displayName = displayName,
            driver = raw.driver,
            author = author,
            description = description,
            sourceName = raw.sourceName,
            source = source,
            driverFormat = driverFormat,
        )
    }

    private fun optionalString(value: JsonValue?, path: String): String? = when (value) {
        null, JsonValue.NullValue -> null
        is JsonValue.StringValue -> value.value.takeIf { it.isNotBlank() }
        else -> throw PackageException(
            PackageError.MetadataMismatch(detail = "$path must be a string", path = path),
        )
    }
}
