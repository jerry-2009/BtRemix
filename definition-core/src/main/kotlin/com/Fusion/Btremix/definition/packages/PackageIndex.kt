package com.Fusion.Btremix.definition.packages

import com.Fusion.Btremix.definition.json.JsonParseException
import com.Fusion.Btremix.definition.json.JsonParser
import com.Fusion.Btremix.definition.json.JsonValue

internal data class IndexedDevice(
    val id: String,
    val entry: String,
    val driver: PackageDriver?,
    val icon: String?,
)

/** Shared by archive reading and validation so a copied raw package is checked again. */
internal class PackageIndex(
    val format: Int,
    val id: String,
    val version: String,
    val devices: List<IndexedDevice>,
    val displayName: String? = null,
    val author: String? = null,
    val description: String? = null,
    val homepage: String? = null,
    val minRuntime: String? = null,
) {
    companion object {
        private fun invalid(field: String, reason: String): Nothing =
            throw PackageException(PackageError.UnsupportedFormat(reason, "package.json.$field"))

        private fun JsonValue.Object.optional(key: String): String? = when (val item = values[key]) {
            null, JsonValue.NullValue -> null
            is JsonValue.StringValue -> item.value
            else -> invalid(key, "expected string")
        }

        private fun JsonValue.Object.required(key: String): String =
            optional(key)?.takeIf { it.isNotBlank() } ?: invalid(key, "$key is required")

        private fun JsonValue.Object.id(): String = required("id").also {
            if (!PACKAGE_ID_REGEX.matches(it)) invalid("id", "invalid id '$it'")
        }

        private fun JsonValue.Object.entry(): String {
            val path = optional("entry")?.takeIf { it.isNotBlank() }
                ?: throw PackageException(PackageError.MissingEntry("entry", "package.json.entry"))
            requireSafePackagePath(path)
            if (!path.endsWith(".json", true) || path == "package.json") invalid("entry", "expected definition JSON")
            return path
        }

        fun parse(
            json: String,
            drivers: Map<String, PackageDriver>,
            assets: List<String>,
            limits: PackageLimits,
        ): PackageIndex {
            val root = try {
                JsonParser.parse(json) as? JsonValue.Object ?: invalid("", "expected object")
            } catch (error: JsonParseException) {
                invalid("", "invalid JSON: ${error.message}")
            }
            val format = (root.values["packageFormat"] as? JsonValue.NumberValue)?.raw?.toIntOrNull()
            if (format == null || format !in DevicePackageFormat.SUPPORTED) {
                invalid("packageFormat", "unsupported packageFormat $format")
            }
            val id = root.id()
            val version = root.required("version")
            val fallback = "assets/icon.png".takeIf { it in assets }
            if (format != DevicePackageFormat.MULTI_DEVICE) {
                if ("devices" in root.values || drivers.size > 1) invalid("devices", "single device only")
                val driver = drivers.values.singleOrNull()
                val role = verifyDriver(root, driver)
                val device = IndexedDevice(id, root.entry(), role?.let { driver?.withRole(it) }, fallback)
                return PackageIndex(format, id, version, listOf(device))
            }
            if ("driver" in root.values || "entry" in root.values) invalid("devices", "unexpected top-level entry or driver")
            val array = (root.values["devices"] as? JsonValue.Array)?.values
            if (array.isNullOrEmpty()) invalid("devices", "expected non-empty array")
            if (array.size > limits.maxDevicesPerPackage) {
                throw PackageException(PackageError.SizeLimitExceeded("too many devices", "package.json.devices"))
            }
            val ids = mutableSetOf<String>()
            val paths = mutableSetOf<String>()
            val used = mutableMapOf<String, PackageDriver>()
            val devices = array.mapIndexed { i, value ->
                val field = "devices[$i]"
                val obj = value as? JsonValue.Object ?: invalid(field, "expected object")
                val deviceId = obj.id()
                val entry = obj.entry()
                if (!ids.add(deviceId) || !paths.add(entry)) invalid(field, "duplicate id or entry")
                val icon = obj.optional("icon")?.also {
                    requireSafePackagePath(it)
                    if (!it.startsWith("assets/") || !it.endsWith(".png", true)) invalid("$field.icon", "expected PNG asset")
                    if (it !in assets) throw PackageException(PackageError.MissingEntry(it, "package.json.$field.icon"))
                } ?: "assets/devices/$deviceId/icon.png".takeIf { it in assets } ?: fallback
                val driver = obj.values["driver"]?.let {
                    val spec = it as? JsonValue.Object ?: invalid("$field.driver", "expected object")
                    val path = spec.required("entry")
                    val script = drivers[path]
                    val role = verifyDriverObject(spec, script)
                    val shared = used.getOrPut(path) { checkNotNull(script).withRole(role) }
                    if (role != shared.role) invalid("$field.driver.role", "inconsistent shared driver roles")
                    shared
                }
                IndexedDevice(deviceId, entry, driver, icon)
            }
            if (used.keys != drivers.keys) invalid("devices", "unreferenced driver script")
            return PackageIndex(
                format, id, version, devices, root.required("displayName"), root.optional("author"),
                root.optional("description"), root.optional("homepage"), root.optional("minRuntime"),
            )
        }
    }
}
