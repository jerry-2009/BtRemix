package com.Fusion.Btremix.device.session

import com.Fusion.Btremix.core.bluetooth.api.BleDevice
import com.Fusion.Btremix.core.bluetooth.BleRepository
import com.Fusion.Btremix.core.classic.api.RfcommManager
import com.Fusion.Btremix.definition.api.LoadedDeviceDefinition
import com.Fusion.Btremix.definition.api.TransportType
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Pure matching rules for associating a Classic audio endpoint (e.g. `QCY Crossky C50S` at
 * `C4:33:96:14:C3:AB`) with its separate BLE GATT control endpoint (e.g. `QCY Crossky C50S-APP`
 * at `C4:33:96:14:C3:FE`).
 */
object GattCompanionMatcher {
    const val QCY_MANUFACTURER_ID: Int = 0x521C
    const val QCY_SERVICE_UUID: String = "0000a001-0000-1000-8000-00805f9b34fb"
    const val ROSE_CERAMICS_SERVICE_UUID: String = "0000fdb3-0000-1000-8000-00805f9b34fb"

    private const val ZERO_ADDRESS: String = "00:00:00:00:00:00"
    private val QCY_CONTROL_ADDR_INDICES = intArrayOf(12, 11, 13, 16, 15, 14)
    private val QCY_OTHER_ADDR_INDICES = intArrayOf(19, 18, 20, 23, 22, 21)
    private val ROSE_CERAMICS_MODELS = setOf("roseceramicsx", "roselulix")
    private val COMPANION_PREFERRED_SERVICES = setOf(QCY_SERVICE_UUID, ROSE_CERAMICS_SERVICE_UUID)

    /** Extracts non-zero Classic MAC addresses encoded in a QCY `0x521C` manufacturer payload. */
    fun parseQcyManufacturerAddresses(data: ByteArray): List<String> = buildList {
        parseIndexedAddress(data, QCY_CONTROL_ADDR_INDICES)?.let(::add)
        parseIndexedAddress(data, QCY_OTHER_ADDR_INDICES)?.let(::add)
    }.distinct()

    /** True when [name] already identifies a dedicated BLE control companion endpoint. */
    fun isCompanionEndpointName(name: String?): Boolean {
        val normalized = normalizeName(name)
        return normalized.isNotEmpty() && (normalized.endsWith("app") || normalized == "ceramicsxble")
    }

    /** True when [candidateMac]/[candidateName]/[manufacturerData] belongs to [sessionMac]/[sessionName]. */
    fun matches(
        sessionMac: String,
        sessionName: String?,
        candidateMac: String,
        candidateName: String?,
        manufacturerData: Map<Int, ByteArray> = emptyMap(),
    ): Boolean {
        val normalizedSessionMac = SessionRegistry.normalize(sessionMac)
        val normalizedCandidateMac = SessionRegistry.normalize(candidateMac)
        if (normalizedCandidateMac == normalizedSessionMac) return false

        val sessionNorm = normalizeName(sessionName)
        val candidateNorm = normalizeName(candidateName)
        val exactAppName = sessionNorm.isNotEmpty() && candidateNorm == "${sessionNorm}app"
        val roseCeramicsCompanion = sessionNorm in ROSE_CERAMICS_MODELS && candidateNorm == "ceramicsxble"

        val qcyData = manufacturerData[QCY_MANUFACTURER_ID]
        if (qcyData != null) {
            val addressLinked = parseQcyManufacturerAddresses(qcyData)
                .any { SessionRegistry.normalize(it) == normalizedSessionMac }
            return addressLinked || exactAppName || (candidateNorm == "qcyapp" && sessionNorm.startsWith("qcy"))
        }
        return exactAppName || roseCeramicsCompanion
    }

    /** True when a GATT definition is known to commonly host its control service on a companion BLE MAC. */
    fun prefersCompanionScan(device: BleDevice, definition: LoadedDeviceDefinition): Boolean {
        val transport = definition.protocol.transport ?: return false
        if (transport.type != TransportType.GATT) return false
        if (isCompanionEndpointName(device.name)) return false
        return transport.service.lowercase(Locale.ROOT) in COMPANION_PREFERRED_SERVICES
    }

    private fun parseIndexedAddress(data: ByteArray, indices: IntArray): String? {
        if (indices.any { it !in data.indices }) return null
        val address = indices.joinToString(":") { index ->
            String.format(Locale.ROOT, "%02X", data[index].toInt() and 0xFF)
        }
        return address.takeUnless { it == ZERO_ADDRESS }
    }

    private fun normalizeName(value: String?): String =
        value.orEmpty().lowercase(Locale.ROOT).filter(Char::isLetterOrDigit)
}

/**
 * Resolves and caches companion BLE control endpoints for Classic-paired headsets.
 *
 * The cache is keyed by the normalized logical (Classic) MAC address so the resulting session and
 * Melody bridge stay bound to the headset's audio MAC even when GATT connects to a sibling BLE MAC.
 */
class GattCompanionResolver(
    private val ble: BleRepository,
    private val rfcomm: RfcommManager,
    private val scanTimeoutMs: Long = DEFAULT_SCAN_TIMEOUT_MS,
) {
    private val cache = ConcurrentHashMap<String, BleDevice>()

    fun cached(sessionMac: String): BleDevice? = cache[SessionRegistry.normalize(sessionMac)]

    fun remember(sessionMac: String, companion: BleDevice) {
        cache[SessionRegistry.normalize(sessionMac)] = companion
    }

    fun invalidate(sessionMac: String) {
        cache.remove(SessionRegistry.normalize(sessionMac))
    }

    suspend fun findBondedCompanion(device: BleDevice): BleDevice? {
        val bonded = runCatching { rfcomm.bondedDevices() }.getOrDefault(emptyList())
        val match = bonded.firstOrNull { candidate ->
            GattCompanionMatcher.matches(
                sessionMac = device.address,
                sessionName = device.name,
                candidateMac = candidate.address,
                candidateName = candidate.name,
            )
        } ?: return null
        return BleDevice(id = match.address, name = match.name, address = match.address)
    }

    suspend fun scanForCompanion(device: BleDevice): BleDevice? = try {
        withTimeoutOrNull(scanTimeoutMs) {
            ble.scanCompanion(manufacturerId = null)
                .filter { result ->
                    GattCompanionMatcher.matches(
                        sessionMac = device.address,
                        sessionName = device.name,
                        candidateMac = result.device.address,
                        candidateName = result.device.name,
                        manufacturerData = result.manufacturerData,
                    )
                }
                .firstOrNull()
                ?.device
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Throwable) {
        null
    }

    companion object {
        const val DEFAULT_SCAN_TIMEOUT_MS: Long = 6_000L
    }
}
