package com.Fusion.Btremix.device.registry

import com.Fusion.Btremix.fluidcloud.FluidCloudProtocol
import com.Fusion.Btremix.melody.api.MelodyArtworkContract
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import com.Fusion.Btremix.definition.json.JsonParser
import com.Fusion.Btremix.definition.json.JsonValue
import com.Fusion.Btremix.definition.json.JsonWriter
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

enum class OverrideMode { AUTO, MANUAL, EXCLUDED }

data class DeviceOverride(
    val mode: OverrideMode = OverrideMode.AUTO,
    val packageId: String? = null,
    val definitionId: String? = null,
    val customName: String? = null,
    val customIconPath: String? = null,
    val revision: Long = 0,
    val companionMac: String? = null,
)

fun overrideKey(mac: String): String = mac.trim().uppercase().replace('-', ':').also {
    require(Regex("([A-F0-9]{2}:){5}[A-F0-9]{2}").matches(it))
}

class DeviceOverrideStore(private val root: File) {
    private val file = File(root, "device-overrides.json")
    private fun icon(key: String) = File(root, "custom-artwork/${overrideKey(key)}.png")
    private val mutable = MutableStateFlow(load())
    val state = mutable.asStateFlow()

    private fun load(): Map<String, DeviceOverride> {
        if (!file.exists()) return emptyMap()
        val json = runCatching { JsonParser.parse(file.readText()) as JsonValue.Object }.getOrNull() ?: return emptyMap()
        return json.values.mapNotNull { (key, raw) ->
            runCatching {
                val item = (raw as JsonValue.Object).values
                fun field(name: String) = (item[name] as? JsonValue.StringValue)?.value
                val normalizedKey = overrideKey(key)
                normalizedKey to DeviceOverride(
                    OverrideMode.valueOf(requireNotNull(field("mode"))), field("packageId"), field("definitionId"),
                    field("customName"), field("customIconPath")?.let { icon(normalizedKey).path },
                    (item["revision"] as? JsonValue.NumberValue)?.raw?.toLongOrNull() ?: 0,
                    field("companionMac")?.let { runCatching { overrideKey(it) }.getOrNull() }
                        ?.takeUnless { it == normalizedKey },
                )
            }.getOrNull()
        }.toMap()
    }

    fun companionMacOf(mac: String): String? = runCatching {
        val key = overrideKey(mac)
        state.value[key]?.companionMac?.takeUnless { it == key }
    }.getOrNull()

    fun bytes(mac: String): ByteArray? = runCatching {
        val key = overrideKey(mac)
        if (state.value[key]?.customIconPath == null) return null
        icon(key).takeIf { it.length() <= FluidCloudProtocol.MAX_INLINE_ICON_BYTES }
            ?.readBytes()?.takeIf { MelodyArtworkContract.isValidPng(it) }
    }.getOrNull()

    private fun File.replaceBytes(data: ByteArray) {
        parentFile!!.mkdirs()
        val temp = File(parentFile, "$name.tmp")
        temp.writeBytes(data)
        Files.move(temp.toPath(), toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }

    @Synchronized
    fun save(mac: String, value: DeviceOverride, png: ByteArray? = null) {
        val key = overrideKey(mac)
        val manual = value.mode == OverrideMode.MANUAL
        require(!manual || (!value.packageId.isNullOrBlank() && !value.definitionId.isNullOrBlank()))
        val normalizedCompanion = value.companionMac
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?.let(::overrideKey)
            ?.takeUnless { it == key }
        if (png != null) {
            require(png.size <= FluidCloudProtocol.MAX_INLINE_ICON_BYTES && MelodyArtworkContract.isValidPng(png))
            icon(key).replaceBytes(png)
        }
        val updated = value.copy(
            packageId = value.packageId.takeIf { manual },
            definitionId = value.definitionId.takeIf { manual },
            customName = value.customName?.trim()?.takeIf { it.isNotEmpty() },
            customIconPath = if (png != null || value.customIconPath != null) icon(key).path else null,
            revision = 0,
            companionMac = normalizedCompanion,
        )
        val next = mutable.value.toMutableMap()
        if (updated == DeviceOverride()) next.remove(key)
        else next[key] = updated.copy(revision = System.currentTimeMillis())
        val json = JsonValue.Object(next.mapValues { (_, item) ->
            JsonValue.Object(buildMap {
                put("mode", JsonValue.StringValue(item.mode.name))
                item.packageId?.let { put("packageId", JsonValue.StringValue(it)) }
                item.definitionId?.let { put("definitionId", JsonValue.StringValue(it)) }
                item.customName?.let { put("customName", JsonValue.StringValue(it)) }
                item.customIconPath?.let { put("customIconPath", JsonValue.StringValue(it)) }
                item.companionMac?.let { put("companionMac", JsonValue.StringValue(it)) }
                put("revision", JsonValue.NumberValue(item.revision.toString()))
            })
        })
        file.replaceBytes(JsonWriter.write(json).toByteArray())
        mutable.value = next
        if (updated.customIconPath == null) icon(key).delete()
    }
}
