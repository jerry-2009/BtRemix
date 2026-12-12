package com.Fusion.Btremix.device.registry

import com.Fusion.Btremix.core.classic.api.ClassicDevice
import com.Fusion.Btremix.core.classic.api.ClassicDeviceId
import com.Fusion.Btremix.core.classic.api.ClassicDeviceIdProvider
import com.Fusion.Btremix.definition.json.JsonParser
import com.Fusion.Btremix.definition.json.JsonValue
import com.Fusion.Btremix.definition.json.JsonWriter
import com.Fusion.Btremix.device.runtime.DeviceSession
import com.Fusion.Btremix.device.session.SessionRegistry
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException

/** Cached non-name identity attributes discovered for one normalized MAC address. */
data class CachedDeviceIdentity(
    val mac: String,
    val serviceUuids: List<UUID> = emptyList(),
    val deviceId: ClassicDeviceId? = null,
)

/**
 * Persistent per-MAC cache of device identity attributes (`serviceUuids` and PnP `deviceId`).
 *
 * When a dual-mode or BLE headset exposes standard Device Information Service (`0x180A`) PnP ID
 * (`0x2A50`), [probeBleDeviceInformation] backfills this cache so future classic-only listings
 * still match by `deviceId` even after the user renames the headset.
 */
class DeviceIdentityCache(
    private val storageFile: File? = null,
) : ClassicDeviceIdProvider {
    private val lock = Any()
    private val entries = ConcurrentHashMap<String, CachedDeviceIdentity>()

    init {
        loadFromDisk()
    }

    fun get(mac: String): CachedDeviceIdentity? = entries[SessionRegistry.normalize(mac)]

    override fun deviceId(address: String): ClassicDeviceId? = get(address)?.deviceId

    fun all(): Map<String, CachedDeviceIdentity> = entries.toMap()

    fun recordDeviceId(mac: String, deviceId: ClassicDeviceId) {
        val key = SessionRegistry.normalize(mac)
        synchronized(lock) {
            val existing = entries[key]
            val updated = CachedDeviceIdentity(
                mac = key,
                serviceUuids = existing?.serviceUuids ?: emptyList(),
                deviceId = deviceId,
            )
            if (existing == updated) return
            entries[key] = updated
            persistToDisk()
        }
    }

    fun recordServiceUuids(mac: String, uuids: List<UUID>) {
        if (uuids.isEmpty()) return
        val key = SessionRegistry.normalize(mac)
        synchronized(lock) {
            val existing = entries[key]
            val merged = ((existing?.serviceUuids ?: emptyList()) + uuids).distinct()
            val updated = CachedDeviceIdentity(
                mac = key,
                serviceUuids = merged,
                deviceId = existing?.deviceId,
            )
            if (existing == updated) return
            entries[key] = updated
            persistToDisk()
        }
    }

    fun enrich(device: ClassicDevice): ClassicDevice {
        val cached = get(device.address) ?: return device
        val mergedUuids = (device.serviceUuids + cached.serviceUuids).distinct()
        val resolvedId = device.deviceId ?: cached.deviceId
        return if (mergedUuids == device.serviceUuids && resolvedId == device.deviceId) {
            device
        } else {
            device.copy(serviceUuids = mergedUuids, deviceId = resolvedId)
        }
    }

    fun clear() {
        synchronized(lock) {
            entries.clear()
            storageFile?.let { file -> runCatching { file.delete() } }
        }
    }

    /**
     * Best-effort read of BLE Device Information Service (`0x180A`) PnP ID (`0x2A50`).
     * Never throws for missing characteristics or peer errors.
     */
    suspend fun probeBleDeviceInformation(mac: String, session: DeviceSession): ClassicDeviceId? {
        val pnpChar = session.services.value
            .firstOrNull { it.uuid == ClassicDeviceId.DIS_SERVICE_UUID }
            ?.characteristics
            ?.firstOrNull { it.uuid == ClassicDeviceId.PNP_ID_CHARACTERISTIC_UUID }
            ?: return null
        val bytes = try {
            session.read(pnpChar)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            return null
        }
        val parsed = ClassicDeviceId.parsePnpId(bytes) ?: return null
        recordDeviceId(mac, parsed)
        return parsed
    }

    private fun loadFromDisk() {
        val file = storageFile ?: return
        if (!file.isFile) return
        runCatching {
            val root = JsonParser.parse(file.readText()) as? JsonValue.Object ?: return
            root.values.forEach { (rawMac, rawEntry) ->
                val obj = rawEntry as? JsonValue.Object ?: return@forEach
                val key = SessionRegistry.normalize(rawMac)
                val uuids = (obj.values["serviceUuids"] as? JsonValue.Array)?.values
                    ?.mapNotNull { (it as? JsonValue.StringValue)?.value }
                    ?.mapNotNull { raw -> runCatching { UUID.fromString(raw) }.getOrNull() }
                    ?.distinct()
                    ?: emptyList()
                val deviceId = (obj.values["deviceId"] as? JsonValue.Object)?.let { idObj ->
                    val source = (idObj.values["vendorIdSource"] as? JsonValue.NumberValue)?.raw?.toIntOrNull()
                    val vendorId = (idObj.values["vendorId"] as? JsonValue.NumberValue)?.raw?.toIntOrNull()
                    val productId = (idObj.values["productId"] as? JsonValue.NumberValue)?.raw?.toIntOrNull()
                    val productVersion = (idObj.values["productVersion"] as? JsonValue.NumberValue)?.raw?.toIntOrNull() ?: 0
                    if (source != null && vendorId != null && productId != null) {
                        ClassicDeviceId(source, vendorId, productId, productVersion)
                    } else {
                        null
                    }
                }
                entries[key] = CachedDeviceIdentity(mac = key, serviceUuids = uuids, deviceId = deviceId)
            }
        }
    }

    private fun persistToDisk() {
        val file = storageFile ?: return
        runCatching {
            file.parentFile?.mkdirs()
            val payload = JsonValue.Object(
                entries.toSortedMap().mapValues { (_, identity) ->
                    val fields = linkedMapOf<String, JsonValue>()
                    if (identity.serviceUuids.isNotEmpty()) {
                        fields["serviceUuids"] = JsonValue.Array(
                            identity.serviceUuids.map { JsonValue.StringValue(it.toString()) },
                        )
                    }
                    identity.deviceId?.let { id ->
                        fields["deviceId"] = JsonValue.Object(
                            linkedMapOf(
                                "vendorIdSource" to JsonValue.NumberValue(id.vendorIdSource.toString()),
                                "vendorId" to JsonValue.NumberValue(id.vendorId.toString()),
                                "productId" to JsonValue.NumberValue(id.productId.toString()),
                                "productVersion" to JsonValue.NumberValue(id.productVersion.toString()),
                            ),
                        )
                    }
                    JsonValue.Object(fields)
                },
            )
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeText(JsonWriter.write(payload))
            if (!tmp.renameTo(file)) {
                file.writeText(tmp.readText())
                tmp.delete()
            }
        }
    }
}
