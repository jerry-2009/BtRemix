package com.Fusion.Btremix.device.session

import com.Fusion.Btremix.core.bluetooth.BleRepository
import com.Fusion.Btremix.core.bluetooth.api.BleDevice
import com.Fusion.Btremix.core.classic.api.RfcommManager
import com.Fusion.Btremix.definition.api.DeviceMatchInput
import com.Fusion.Btremix.definition.api.LoadedDeviceDefinition
import com.Fusion.Btremix.definition.matcher.DefinitionMatcher
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** UI-neutral BLE advertisement summary exposed to product UI without leaking transport types. */
data class CompanionScanCandidate(
    val address: String,
    val name: String?,
    val rssi: Int,
)

/**
 * Generic, zero-protocol-extension companion BLE resolver for dual-MAC devices.
 *
 * Contains zero vendor names, UUIDs, company IDs, or driver VM hooks. Resolution order is:
 * 1. Persisted user binding ([manualOverride], highest priority).
 * 2. In-memory cache of a previously verified sibling MAC ([cached]).
 * 3. Same-definition matcher discovery across bonded devices and an active BLE scan, ranked
 *    generically by MAC similarity, name affinity, and RSSI.
 *
 * Callers always keep the logical (Classic) MAC on the resulting session so UI and Melody stay
 * bound to the audio device even when GATT connects to a sibling BLE address.
 */
class GattCompanionResolver(
    private val ble: BleRepository,
    private val rfcomm: RfcommManager,
    private val companionOverrideOf: (String) -> String? = { null },
    private val scanTimeoutMs: Long = DEFAULT_SCAN_TIMEOUT_MS,
    private val settleWindowMs: Long = DEFAULT_SETTLE_WINDOW_MS,
) {
    private val cache = ConcurrentHashMap<String, BleDevice>()

    fun manualOverride(sessionMac: String, sessionName: String? = null): BleDevice? {
        val logicalNorm = SessionRegistry.normalize(sessionMac)
        val rawTarget = companionOverrideOf(sessionMac)?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val targetNorm = SessionRegistry.normalize(rawTarget)
        if (targetNorm == logicalNorm) return null
        return BleDevice(id = targetNorm, name = sessionName, address = targetNorm)
    }

    fun cached(sessionMac: String): BleDevice? = cache[SessionRegistry.normalize(sessionMac)]

    fun remember(sessionMac: String, companion: BleDevice) {
        cache[SessionRegistry.normalize(sessionMac)] = companion
    }

    fun invalidate(sessionMac: String) {
        cache.remove(SessionRegistry.normalize(sessionMac))
    }

    /** Neutral BLE scan stream for the manual companion-binding picker UI. */
    fun scanCandidates(excludeAddress: String? = null): Flow<CompanionScanCandidate> {
        val excludedNorm = excludeAddress?.let(SessionRegistry::normalize)
        return ble.scanCompanion()
            .filter { result -> excludedNorm == null || SessionRegistry.normalize(result.device.address) != excludedNorm }
            .map { result ->
                CompanionScanCandidate(
                    address = SessionRegistry.normalize(result.device.address),
                    name = result.device.name,
                    rssi = result.rssi,
                )
            }
    }

    /**
     * Checks bonded devices matching the same [definition] (excluding [device] and [excludeAddresses])
     * and returns the highest-scoring sibling.
     */
    suspend fun findBondedCompanion(
        device: BleDevice,
        definition: LoadedDeviceDefinition,
        excludeAddresses: Set<String> = emptySet(),
    ): BleDevice? {
        val logicalNorm = SessionRegistry.normalize(device.address)
        val normalizedExcluded = excludeAddresses.mapTo(HashSet()) { SessionRegistry.normalize(it) }
        val bonded = runCatching { rfcomm.bondedDevices() }.getOrDefault(emptyList())
        return bonded.asSequence()
            .mapNotNull { candidate ->
                val candidateNorm = SessionRegistry.normalize(candidate.address)
                if (candidateNorm == logicalNorm || candidateNorm in normalizedExcluded) return@mapNotNull null
                if (!DefinitionMatcher.matches(definition, DeviceMatchInput.Classic(candidate))) return@mapNotNull null
                val score = scoreCandidate(
                    logicalMac = logicalNorm,
                    logicalName = device.name,
                    candidateMac = candidateNorm,
                    candidateName = candidate.name,
                    rssi = Int.MIN_VALUE,
                )
                ScoredCandidate(
                    device = BleDevice(id = candidate.address, name = candidate.name, address = candidate.address),
                    score = score,
                )
            }
            .maxByOrNull { it.score }
            ?.device
    }

    /**
     * Runs a bounded BLE scan filtering candidates that match the same [definition], ranking them
     * generically by MAC similarity, name affinity, and RSSI.
     */
    suspend fun scanForCompanion(
        device: BleDevice,
        definition: LoadedDeviceDefinition,
        excludeAddresses: Set<String> = emptySet(),
    ): BleDevice? {
        val logicalNorm = SessionRegistry.normalize(device.address)
        val normalizedExcluded = excludeAddresses.mapTo(HashSet()) { SessionRegistry.normalize(it) }
        val best = AtomicReference<ScoredCandidate?>(null)
        try {
            withTimeoutOrNull(scanTimeoutMs) {
                coroutineScope {
                    var settleJob: Job? = null
                    lateinit var collectorJob: Job
                    collectorJob = launch {
                        try {
                            ble.scanCompanion().collect { result ->
                                val candidateNorm = SessionRegistry.normalize(result.device.address)
                                if (candidateNorm == logicalNorm || candidateNorm in normalizedExcluded) return@collect
                                if (!DefinitionMatcher.matches(definition, result)) return@collect
                                val score = scoreCandidate(
                                    logicalMac = logicalNorm,
                                    logicalName = device.name,
                                    candidateMac = candidateNorm,
                                    candidateName = result.device.name,
                                    rssi = result.rssi,
                                )
                                val current = best.get()
                                if (current == null || score > current.score) {
                                    best.set(ScoredCandidate(result.device, score))
                                }
                                if (score.isHighConfidence) {
                                    settleJob?.cancel()
                                    collectorJob.cancel()
                                } else if (settleJob == null) {
                                    settleJob = launch {
                                        delay(settleWindowMs)
                                        collectorJob.cancel()
                                    }
                                }
                            }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Throwable) {
                            // Keep the best matching candidate discovered before scan failed.
                        } finally {
                            settleJob?.cancel()
                        }
                    }
                    collectorJob.join()
                    settleJob?.cancel()
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            // Keep the best matching candidate discovered so far.
        }
        return best.get()?.device
    }

    internal data class CandidateScore(
        val macMatchingBytes: Int,
        val macPrefixBytes: Int,
        val nameAffinity: Int,
        val rssi: Int,
    ) : Comparable<CandidateScore> {
        val isHighConfidence: Boolean get() = macMatchingBytes >= HIGH_CONFIDENCE_MAC_BYTES

        override fun compareTo(other: CandidateScore): Int = compareValuesBy(
            this,
            other,
            CandidateScore::macMatchingBytes,
            CandidateScore::macPrefixBytes,
            CandidateScore::nameAffinity,
            CandidateScore::rssi,
        )
    }

    private data class ScoredCandidate(
        val device: BleDevice,
        val score: CandidateScore,
    )

    companion object {
        const val DEFAULT_SCAN_TIMEOUT_MS: Long = 6_000L
        const val DEFAULT_SETTLE_WINDOW_MS: Long = 1_200L
        private const val HIGH_CONFIDENCE_MAC_BYTES: Int = 4

        /** Number of matching octet positions (0..6) between two MAC addresses. */
        fun macMatchingByteCount(macA: String, macB: String): Int {
            val a = parseMacBytes(macA) ?: return 0
            val b = parseMacBytes(macB) ?: return 0
            var matches = 0
            for (i in 0 until 6) {
                if (a[i] == b[i]) matches++
            }
            return matches
        }

        internal fun scoreCandidate(
            logicalMac: String,
            logicalName: String?,
            candidateMac: String,
            candidateName: String?,
            rssi: Int,
        ): CandidateScore {
            val a = parseMacBytes(logicalMac)
            val b = parseMacBytes(candidateMac)
            var matchingBytes = 0
            var prefixBytes = 0
            if (a != null && b != null) {
                var prefixOpen = true
                for (i in 0 until 6) {
                    if (a[i] == b[i]) {
                        matchingBytes++
                        if (prefixOpen) prefixBytes++
                    } else {
                        prefixOpen = false
                    }
                }
            }
            val logicalNorm = logicalName?.trim()?.lowercase(Locale.ROOT).orEmpty()
            val candNorm = candidateName?.trim()?.lowercase(Locale.ROOT).orEmpty()
            val nameAffinity = when {
                logicalNorm.isEmpty() || candNorm.isEmpty() -> 0
                candNorm.startsWith(logicalNorm) && candNorm.length > logicalNorm.length -> 2
                candNorm == logicalNorm || logicalNorm.startsWith(candNorm) -> 1
                else -> 0
            }
            return CandidateScore(
                macMatchingBytes = matchingBytes,
                macPrefixBytes = prefixBytes,
                nameAffinity = nameAffinity,
                rssi = rssi,
            )
        }

        private fun parseMacBytes(mac: String): ByteArray? {
            val parts = mac.trim().uppercase(Locale.ROOT).replace('-', ':').split(':')
            if (parts.size != 6) return null
            val bytes = ByteArray(6)
            for (i in 0 until 6) {
                val value = parts[i].toIntOrNull(16) ?: return null
                if (parts[i].length != 2 || value !in 0..0xFF) return null
                bytes[i] = value.toByte()
            }
            return bytes
        }
    }
}
