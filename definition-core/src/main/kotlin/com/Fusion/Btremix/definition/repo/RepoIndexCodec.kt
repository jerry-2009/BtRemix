package com.Fusion.Btremix.definition.repo

import com.Fusion.Btremix.definition.json.JsonParseException
import com.Fusion.Btremix.definition.json.JsonParser
import com.Fusion.Btremix.definition.json.JsonValue
import com.Fusion.Btremix.definition.json.JsonWriter
import com.Fusion.Btremix.definition.packages.PACKAGE_ID_REGEX
import java.time.Instant
import java.time.format.DateTimeParseException

internal fun jsonString(value: String?): JsonValue = value?.let(JsonValue::StringValue) ?: JsonValue.NullValue
internal fun jsonNumber(value: Number) = JsonValue.NumberValue(value.toString())

object RepoIndexCodec {
    const val MAX_BYTES = 2L * 1024 * 1024
    private val digestPattern = Regex("[0-9a-f]{64}")

    fun parse(json: String): RepoIndex {
        if (json.length > MAX_BYTES || json.toByteArray().size > MAX_BYTES) throw RepoError.TooLarge(MAX_BYTES)
        val root = try {
            JsonParser.parse(json) as? JsonValue.Object ?: invalid("根节点")
        } catch (error: JsonParseException) {
            invalid(error.message.orEmpty())
        } catch (_: StackOverflowError) {
            invalid("嵌套过深")
        }
        if (root.positiveInt("schemaVersion") != 1) invalid("不支持的 schemaVersion")
        val updatedAt = root.required("updatedAt")
        try {
            Instant.parse(updatedAt)
        } catch (_: DateTimeParseException) {
            invalid("updatedAt")
        }
        return RepoIndex(
            repoId = root.required("repoId"),
            name = root.required("name"),
            updatedAt = updatedAt,
            description = root.optional("description"),
            homepage = root.optional("homepage"),
            drivers = root.entries("drivers") {
                RepoDriverEntry(
                    id = required("id"), displayName = required("displayName"), version = required("version"),
                    url = required("url"), sizeBytes = size(), sha256 = optional("sha256"),
                    author = optional("author"), description = optional("description"),
                    minRuntime = optional("minRuntime"), driverFormat = positiveInt("driverFormat"),
                )
            },
            devices = root.entries("devices") {
                RepoDeviceEntry(
                    id = required("id"), displayName = required("displayName"), version = required("version"),
                    url = required("url"), sizeBytes = size(), sha256 = optional("sha256"),
                    author = optional("author"), description = optional("description"),
                    minRuntime = optional("minRuntime"), packageFormat = positiveInt("packageFormat"),
                    schemaVersion = positiveInt("schemaVersion"), deviceType = optional("deviceType"),
                    driverRef = optional("driverRef")?.also { if (!PACKAGE_ID_REGEX.matches(it)) invalid("driverRef") },
                    deviceCount = if ("deviceCount" in values) positiveInt("deviceCount") else 1,
                    driverRefs = optionalArray("driverRefs").map {
                        (it as? JsonValue.StringValue)?.value?.takeIf(PACKAGE_ID_REGEX::matches) ?: invalid("driverRefs")
                    },
                    devices = optionalArray("devices").map { item ->
                        val obj = item as? JsonValue.Object ?: invalid("devices")
                        RepoBundledDeviceSummary(
                            id = obj.required("id").also { if (!PACKAGE_ID_REGEX.matches(it)) invalid("devices.id") },
                            displayName = obj.required("displayName"),
                            deviceType = obj.optional("deviceType"),
                            driverRef = obj.optional("driverRef")?.also { if (!PACKAGE_ID_REGEX.matches(it)) invalid("driverRef") },
                            capabilities = obj.optionalArray("capabilities").map {
                                (it as? JsonValue.StringValue)?.value ?: invalid("devices.capabilities")
                            },
                        )
                    },
                    capabilities = array("capabilities").map {
                        (it as? JsonValue.StringValue)?.value ?: invalid("capabilities")
                    },
                ).also { entry ->
                    if (entry.driverRefs.distinct().size != entry.driverRefs.size ||
                        (entry.driverRefs.isNotEmpty() && entry.driverRef != null && entry.driverRefs.singleOrNull() != entry.driverRef)
                    ) invalid("driverRefs")
                    if (entry.devices.isNotEmpty() && (entry.devices.size != entry.deviceCount ||
                            entry.devices.distinctBy { it.id }.size != entry.deviceCount)
                    ) invalid("devices")
                }
            },
        )
    }

    private fun JsonValue.Object.optionalArray(key: String) = if (key in values) array(key) else emptyList()

    private fun <T : RepoEntry> JsonValue.Object.entries(key: String, read: JsonValue.Object.() -> T): List<T> {
        val ids = mutableSetOf<String>()
        return array(key).map {
            val entry = (it as? JsonValue.Object ?: invalid(key)).read()
            if (!PACKAGE_ID_REGEX.matches(entry.id) || !ids.add(entry.id)) invalid("$key 中的 ID 无效或重复")
            if (!entry.sha256.isNullOrEmpty() && !digestPattern.matches(entry.sha256.orEmpty())) invalid("sha256")
            entry
        }
    }

    private fun invalid(field: String): Nothing = throw RepoError.InvalidIndex(field)

    private fun JsonValue.Object.array(key: String) = (values[key] as? JsonValue.Array)?.values ?: invalid(key)

    private fun JsonValue.Object.optional(key: String): String? = when (val value = values[key]) {
        null, JsonValue.NullValue -> null
        is JsonValue.StringValue -> value.value
        else -> invalid(key)
    }

    private fun JsonValue.Object.required(key: String) = optional(key)?.takeIf(String::isNotBlank) ?: invalid(key)

    private fun JsonValue.Object.positiveInt(key: String) =
        (values[key] as? JsonValue.NumberValue)?.raw?.toIntOrNull()?.takeIf { it > 0 } ?: invalid(key)

    private fun JsonValue.Object.size() =
        (values["sizeBytes"] as? JsonValue.NumberValue)?.raw?.toLongOrNull()?.takeIf { it > 0 } ?: invalid("sizeBytes")

    fun writePretty(index: RepoIndex): String = JsonWriter.writePretty(
        JsonValue.Object(
            linkedMapOf(
                "schemaVersion" to jsonNumber(index.schemaVersion),
                "repoId" to jsonString(index.repoId),
                "name" to jsonString(index.name),
                "description" to jsonString(index.description),
                "homepage" to jsonString(index.homepage),
                "updatedAt" to jsonString(index.updatedAt),
                "drivers" to JsonValue.Array(index.drivers.sortedBy { it.id }.map(::encode)),
                "devices" to JsonValue.Array(index.devices.sortedBy { it.id }.map(::encode)),
            ),
        ),
    )

    private fun encode(entry: RepoEntry) = JsonValue.Object(buildMap {
        put("id", jsonString(entry.id))
        put("displayName", jsonString(entry.displayName))
        put("version", jsonString(entry.version))
        put("author", jsonString(entry.author))
        put("description", jsonString(entry.description))
        if (entry is RepoDeviceEntry) {
            put("deviceType", jsonString(entry.deviceType))
            put("capabilities", JsonValue.Array(entry.capabilities.map(::jsonString)))
            put("driverRef", jsonString(entry.effectiveDriverRefs.singleOrNull()))
            put("driverRefs", JsonValue.Array(entry.driverRefs.map(::jsonString)))
            put("deviceCount", jsonNumber(entry.deviceCount))
            put("devices", JsonValue.Array(entry.devices.map { device ->
                JsonValue.Object(linkedMapOf(
                    "id" to jsonString(device.id),
                    "displayName" to jsonString(device.displayName),
                    "deviceType" to jsonString(device.deviceType),
                    "driverRef" to jsonString(device.driverRef),
                    "capabilities" to JsonValue.Array(device.capabilities.map(::jsonString)),
                ))
            }))
        }
        put("url", jsonString(entry.url))
        put("sha256", jsonString(entry.sha256))
        put("sizeBytes", jsonNumber(entry.sizeBytes))
        when (entry) {
            is RepoDriverEntry -> put("driverFormat", jsonNumber(entry.driverFormat))
            is RepoDeviceEntry -> {
                put("packageFormat", jsonNumber(entry.packageFormat))
                put("schemaVersion", jsonNumber(entry.schemaVersion))
            }
        }
        put("minRuntime", jsonString(entry.minRuntime))
    })
}
