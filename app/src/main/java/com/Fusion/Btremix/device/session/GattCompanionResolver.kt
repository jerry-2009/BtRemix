package com.Fusion.Btremix.device.session

import com.Fusion.Btremix.core.bluetooth.BleRepository
import com.Fusion.Btremix.core.bluetooth.api.BleDevice
import com.Fusion.Btremix.core.bluetooth.api.BleScanResult
import com.Fusion.Btremix.core.classic.api.RfcommManager
import com.Fusion.Btremix.definition.api.LoadedDeviceDefinition
import com.Fusion.Btremix.definition.json.JsonParser
import com.Fusion.Btremix.definition.json.JsonValue
import com.Fusion.Btremix.definition.json.JsonWriter
import com.Fusion.Btremix.definition.session.ResolvedDriverBundle
import com.Fusion.Btremix.driver.DriverCommand
import com.Fusion.Btremix.driver.DriverLoadBundle
import com.Fusion.Btremix.driver.DriverVm
import com.Fusion.Btremix.driver.DriverVmFactory
import com.Fusion.Btremix.driver.Operation
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.withTimeoutOrNull

/** Parsed resolver policy emitted by a sandboxed driver during load via `setCompanionResolver`. */
data class CompanionResolverConfig(
    val preferCompanion: Boolean,
    val scanTimeoutMs: Long,
    val manufacturerId: Int?,
)

/** Pre-connect routing decision derived solely from the device driver's companion resolver hook. */
sealed interface PreConnectCompanionDecision {
    data object DirectOnly : PreConnectCompanionDecision
    data object DirectThenFallback : PreConnectCompanionDecision
    data class Preferred(val target: BleDevice?, val fromBonded: Boolean = false) : PreConnectCompanionDecision
}

/**
 * Resolves and caches companion BLE control endpoints by delegating endpoint recognition to the
 * device's sandboxed QuickJS driver (`btremix.transport.setCompanionResolver`).
 *
 * The host contains zero vendor names, UUIDs, company IDs, or advertisement layouts. Every probe
 * runs in its own short-lived driver VM that is strictly closed before returning, so two isolated
 * VMs are never kept alive concurrently.
 *
 * The cache is keyed by the normalized logical (Classic) MAC address so the resulting session and
 * Melody bridge stay bound to the headset's audio MAC even when GATT connects to a sibling BLE MAC.
 */
class GattCompanionResolver(
    private val ble: BleRepository,
    private val rfcomm: RfcommManager,
    private val driverFactory: DriverVmFactory? = null,
    private val resolveDriverBundle: ((LoadedDeviceDefinition) -> ResolvedDriverBundle?)? = null,
    private val defaultScanTimeoutMs: Long = DEFAULT_SCAN_TIMEOUT_MS,
) {
    private val cache = ConcurrentHashMap<String, BleDevice>()

    fun cached(sessionMac: String): BleDevice? = cache[SessionRegistry.normalize(sessionMac)]

    fun remember(sessionMac: String, companion: BleDevice) {
        cache[SessionRegistry.normalize(sessionMac)] = companion
    }

    fun invalidate(sessionMac: String) {
        cache.remove(SessionRegistry.normalize(sessionMac))
    }

    /**
     * Loads the device's driver in a temporary VM to determine whether companion resolution should
     * run before a direct connection attempt, and if `preferCompanion` is enabled, resolves the
     * preferred companion from bonded devices or an active BLE scan.
     */
    suspend fun resolveBeforeDirect(
        device: BleDevice,
        definition: LoadedDeviceDefinition,
        excludeAddress: String? = null,
    ): PreConnectCompanionDecision {
        return withProbe(definition) { probe ->
            if (probe.isSelf(device)) {
                return@withProbe PreConnectCompanionDecision.DirectOnly
            }
            if (!probe.config.preferCompanion) {
                return@withProbe PreConnectCompanionDecision.DirectThenFallback
            }
            val bonded = findBondedMatch(device, probe, excludeAddress)
            if (bonded != null) {
                return@withProbe PreConnectCompanionDecision.Preferred(bonded, fromBonded = true)
            }
            val scanned = scanForCompanion(device, probe, excludeAddress)
            PreConnectCompanionDecision.Preferred(scanned, fromBonded = false)
        } ?: PreConnectCompanionDecision.DirectOnly
    }

    /**
     * Fallback companion lookup after a direct or bonded attempt fails. Opens a single temporary
     * probe VM, optionally checks bonded devices, then runs one bounded BLE scan.
     */
    suspend fun resolveFallback(
        device: BleDevice,
        definition: LoadedDeviceDefinition,
        excludeAddress: String? = null,
        includeBonded: Boolean = true,
    ): BleDevice? = withProbe(definition) { probe ->
        if (probe.isSelf(device)) return@withProbe null
        if (includeBonded) {
            findBondedMatch(device, probe, excludeAddress)?.let { return@withProbe it }
        }
        scanForCompanion(device, probe, excludeAddress)
    }

    private suspend fun findBondedMatch(
        device: BleDevice,
        probe: CompanionProbe,
        excludeAddress: String?,
    ): BleDevice? {
        val logicalNorm = SessionRegistry.normalize(device.address)
        val excludedNorm = excludeAddress?.let(SessionRegistry::normalize)
        val bonded = runCatching { rfcomm.bondedDevices() }.getOrDefault(emptyList())
        for (candidate in bonded) {
            val candidateNorm = SessionRegistry.normalize(candidate.address)
            if (candidateNorm == logicalNorm || candidateNorm == excludedNorm) continue
            if (probe.broken) return null
            if (probe.matchesBonded(device, candidate.address, candidate.name)) {
                return BleDevice(id = candidate.address, name = candidate.name, address = candidate.address)
            }
        }
        return null
    }

    private suspend fun scanForCompanion(
        device: BleDevice,
        probe: CompanionProbe,
        excludeAddress: String?,
    ): BleDevice? {
        if (probe.broken) return null
        val logicalNorm = SessionRegistry.normalize(device.address)
        val excludedNorm = excludeAddress?.let(SessionRegistry::normalize)
        val seen = object : LinkedHashMap<String, Unit>(MAX_SEEN_FINGERPRINTS, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Unit>?): Boolean =
                size > MAX_SEEN_FINGERPRINTS
        }
        return try {
            withTimeoutOrNull(probe.config.scanTimeoutMs) {
                ble.scanCompanion(manufacturerId = probe.config.manufacturerId)
                    .filter { result ->
                        val candidateNorm = SessionRegistry.normalize(result.device.address)
                        if (candidateNorm == logicalNorm || candidateNorm == excludedNorm) return@filter false
                        if (probe.broken) return@filter false
                        val fp = fingerprint(candidateNorm, result)
                        if (seen.containsKey(fp)) return@filter false
                        seen[fp] = Unit
                        probe.matchesScan(device, result)
                    }
                    .firstOrNull()
                    ?.device
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            null
        }
    }

    private suspend fun <T> withProbe(
        definition: LoadedDeviceDefinition,
        block: suspend (CompanionProbe) -> T,
    ): T? {
        if (!definition.manifest.requiresCompanionPeer) return null
        val factory = driverFactory ?: return null
        val resolved = resolveDriverBundle?.invoke(definition) ?: return null
        val configBytes = definition.driverRef?.config
            ?.let { JsonWriter.write(it).encodeToByteArray() }
            ?: "{}".encodeToByteArray()
        val bundle = DriverLoadBundle(
            baseSource = resolved.base.bytes,
            configJson = configBytes,
            overlaySource = resolved.overlay?.bytes,
        )
        var vm: DriverVm? = null
        return try {
            val opened = factory.open()
            vm = opened
            val loadCommands = opened.loadBundle(bundle)
            val config = parseConfig(loadCommands) ?: return null
            block(CompanionProbe(opened, config))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            null
        } finally {
            vm?.close()
        }
    }

    private fun parseConfig(commands: List<DriverCommand>): CompanionResolverConfig? {
        val raw = commands.lastOrNull { it.op == Operation.COMPANION && it.key == "config" }?.value
            ?: return null
        val obj = runCatching { JsonParser.parse(raw) as? JsonValue.Object }.getOrNull() ?: return null
        val preferCompanion = (obj.values["preferCompanion"] as? JsonValue.BooleanValue)?.value ?: false
        val scanTimeoutMs = (obj.values["scanTimeoutMs"] as? JsonValue.NumberValue)
            ?.raw?.toLongOrNull()
            ?.coerceIn(MIN_SCAN_TIMEOUT_MS, MAX_SCAN_TIMEOUT_MS)
            ?: defaultScanTimeoutMs.coerceIn(MIN_SCAN_TIMEOUT_MS, MAX_SCAN_TIMEOUT_MS)
        val manufacturerId = (obj.values["manufacturerId"] as? JsonValue.NumberValue)
            ?.raw?.toIntOrNull()
            ?.takeIf { it in 0..0xFFFF }
        return CompanionResolverConfig(
            preferCompanion = preferCompanion,
            scanTimeoutMs = scanTimeoutMs,
            manufacturerId = manufacturerId,
        )
    }

    private class CompanionProbe(
        private val vm: DriverVm,
        val config: CompanionResolverConfig,
    ) {
        var broken: Boolean = false
            private set

        suspend fun isSelf(session: BleDevice): Boolean {
            if (broken) return false
            val payload = JsonWriter.write(
                JsonValue.Object(
                    linkedMapOf(
                        "kind" to JsonValue.StringValue("companion.isSelf"),
                        "session" to endpointJson(session.address, session.name),
                    ),
                ),
            ).encodeToByteArray()
            return evalBoolean(payload, expectedKey = "isSelf")
        }

        suspend fun matchesBonded(session: BleDevice, candidateMac: String, candidateName: String?): Boolean {
            if (broken) return false
            val candidateObj = linkedMapOf<String, JsonValue>(
                "mac" to JsonValue.StringValue(candidateMac),
                "source" to JsonValue.StringValue("bonded"),
                "manufacturerData" to JsonValue.Object(emptyMap()),
                "serviceUuids" to JsonValue.Array(emptyList()),
            )
            if (candidateName != null) candidateObj["name"] = JsonValue.StringValue(candidateName)
            val payload = JsonWriter.write(
                JsonValue.Object(
                    linkedMapOf(
                        "kind" to JsonValue.StringValue("companion.match"),
                        "session" to endpointJson(session.address, session.name),
                        "candidate" to JsonValue.Object(candidateObj),
                    ),
                ),
            ).encodeToByteArray()
            return evalBoolean(payload, expectedKey = "match")
        }

        suspend fun matchesScan(session: BleDevice, result: BleScanResult): Boolean {
            if (broken) return false
            val mfgMap = linkedMapOf<String, JsonValue>()
            result.manufacturerData.entries.take(MAX_MANUFACTURER_ENTRIES).forEach { (id, bytes) ->
                if (bytes.size <= MAX_MANUFACTURER_PAYLOAD_BYTES) {
                    mfgMap[id.toString()] = JsonValue.StringValue(bytes.toHex())
                }
            }
            val uuids = result.serviceUuids.take(MAX_SERVICE_UUIDS).map {
                JsonValue.StringValue(it.toString().lowercase(Locale.ROOT))
            }
            val candidateObj = linkedMapOf<String, JsonValue>(
                "mac" to JsonValue.StringValue(result.device.address),
                "source" to JsonValue.StringValue("scan"),
                "rssi" to JsonValue.NumberValue(result.rssi.toString()),
                "manufacturerData" to JsonValue.Object(mfgMap),
                "serviceUuids" to JsonValue.Array(uuids),
            )
            result.device.name?.let { candidateObj["name"] = JsonValue.StringValue(it) }
            val payload = JsonWriter.write(
                JsonValue.Object(
                    linkedMapOf(
                        "kind" to JsonValue.StringValue("companion.match"),
                        "session" to endpointJson(session.address, session.name),
                        "candidate" to JsonValue.Object(candidateObj),
                    ),
                ),
            ).encodeToByteArray()
            return evalBoolean(payload, expectedKey = "match")
        }

        private suspend fun evalBoolean(event: ByteArray, expectedKey: String): Boolean {
            val commands = try {
                vm.dispatch(event)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                broken = true
                return false
            }
            // Companion hooks must stay side-effect free: reject any non-COMPANION/non-LOG command.
            if (commands.any { it.op != Operation.COMPANION && it.op != Operation.LOG }) {
                broken = true
                return false
            }
            val reply = commands.lastOrNull { it.op == Operation.COMPANION && it.key == expectedKey }
                ?: return false
            return reply.value == "true"
        }

        private fun endpointJson(mac: String, name: String?): JsonValue.Object {
            val map = linkedMapOf<String, JsonValue>("mac" to JsonValue.StringValue(mac))
            if (name != null) map["name"] = JsonValue.StringValue(name)
            return JsonValue.Object(map)
        }
    }

    companion object {
        const val DEFAULT_SCAN_TIMEOUT_MS: Long = 6_000L
        private const val MIN_SCAN_TIMEOUT_MS: Long = 1_000L
        private const val MAX_SCAN_TIMEOUT_MS: Long = 30_000L
        private const val MAX_SEEN_FINGERPRINTS: Int = 256
        private const val MAX_MANUFACTURER_ENTRIES: Int = 16
        private const val MAX_MANUFACTURER_PAYLOAD_BYTES: Int = 256
        private const val MAX_SERVICE_UUIDS: Int = 32

        private fun fingerprint(normalizedMac: String, result: BleScanResult): String = buildString {
            append(normalizedMac).append('|')
            append(result.device.name.orEmpty()).append('|')
            result.manufacturerData.entries.sortedBy { it.key }.forEach { (id, bytes) ->
                append(id).append('=').append(bytes.size).append(':').append(bytes.contentHashCode()).append(',')
            }
            append('|')
            result.serviceUuids.map { it.toString().lowercase(Locale.ROOT) }.sorted().forEach {
                append(it).append(',')
            }
        }

        private fun ByteArray.toHex(): String = buildString(size * 2) {
            for (byte in this@toHex) {
                append(HEX[(byte.toInt() ushr 4) and 0x0F])
                append(HEX[byte.toInt() and 0x0F])
            }
        }

        private const val HEX = "0123456789abcdef"
    }
}
