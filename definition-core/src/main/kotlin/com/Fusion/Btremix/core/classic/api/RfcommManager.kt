package com.Fusion.Btremix.core.classic.api

import com.Fusion.Btremix.core.transport.api.ByteStream
import com.Fusion.Btremix.core.transport.api.TransportState
import java.util.UUID
import kotlinx.coroutines.flow.StateFlow

/** Target endpoint for an RFCOMM/SPP connection attempt. */
sealed interface RfcommTarget {
    data class ServiceUuid(val uuid: UUID) : RfcommTarget
    data class Channel(val channel: Int, val secure: Boolean? = null) : RfcommTarget {
        init {
            require(channel in MIN_CHANNEL..MAX_CHANNEL) {
                "RFCOMM channel must be $MIN_CHANNEL..$MAX_CHANNEL"
            }
        }
    }

    companion object {
        const val MIN_CHANNEL: Int = 1
        const val MAX_CHANNEL: Int = 30
    }
}

/** PnP / Device ID identity (BLE DIS `0x2A50` or classic DIP `0x1200`). */
data class ClassicDeviceId(
    val vendorIdSource: Int,
    val vendorId: Int,
    val productId: Int,
    val productVersion: Int = 0,
) {
    companion object {
        const val VENDOR_ID_SOURCE_BLUETOOTH_SIG: Int = 1
        const val VENDOR_ID_SOURCE_USB_IF: Int = 2

        val DIS_SERVICE_UUID: UUID = UUID.fromString("0000180a-0000-1000-8000-00805f9b34fb")
        val PNP_ID_CHARACTERISTIC_UUID: UUID = UUID.fromString("00002a50-0000-1000-8000-00805f9b34fb")

        /** Parses standard 7-byte little-endian BLE DIS PnP ID (`0x2A50`). */
        fun parsePnpId(bytes: ByteArray): ClassicDeviceId? {
            if (bytes.size < 7) return null
            val source = bytes[0].toInt() and 0xff
            val vendorId = (bytes[1].toInt() and 0xff) or ((bytes[2].toInt() and 0xff) shl 8)
            val productId = (bytes[3].toInt() and 0xff) or ((bytes[4].toInt() and 0xff) shl 8)
            val productVersion = (bytes[5].toInt() and 0xff) or ((bytes[6].toInt() and 0xff) shl 8)
            return ClassicDeviceId(
                vendorIdSource = source,
                vendorId = vendorId,
                productId = productId,
                productVersion = productVersion,
            )
        }
    }
}

/** Optional lookup providing cached or stack-discovered [ClassicDeviceId]s by MAC. */
fun interface ClassicDeviceIdProvider {
    fun deviceId(address: String): ClassicDeviceId?
}

/** One paired (bonded) classic Bluetooth device. */
data class ClassicDevice(
    val address: String,
    val name: String? = null,
    val bonded: Boolean = true,
    val serviceUuids: List<UUID> = emptyList(),
    val deviceId: ClassicDeviceId? = null,
)

/** A connected RFCOMM socket to a classic Bluetooth device. */
interface RfcommConnection : ByteStream {
    val address: String
    val name: String?
    val state: StateFlow<TransportState>
}

/**
 * Classic Bluetooth (RFCOMM/SPP) backend.
 *
 * Only bonded devices are exposed: SPP requires a prior system pairing, and classic discovery is
 * unreliable on Android 12+ with `neverForLocation`. This is a transport backend like the BLE one;
 * it knows nothing about any specific device or protocol.
 */
interface RfcommManager {
    /** Bonded classic devices, or an empty list when Bluetooth is off or unavailable. */
    suspend fun bondedDevices(): List<ClassicDevice>

    suspend fun connect(address: String, serviceUuid: UUID): RfcommConnection

    /**
     * Tries ordered service candidates and returns the first connection that succeeds.
     *
     * The default preserves simple backends and tests; the Android backend may try both secure and
     * insecure sockets for every candidate, regardless of whether SDP currently lists it.
     */
    suspend fun connect(address: String, serviceUuids: List<UUID>): RfcommConnection {
        require(serviceUuids.isNotEmpty()) { "At least one RFCOMM service UUID is required" }
        return connect(address, serviceUuids.first())
    }

    /**
     * Tries ordered RFCOMM targets (service UUIDs and/or fixed channels) and returns the first
     * connection that succeeds.
     */
    suspend fun connectTargets(address: String, targets: List<RfcommTarget>): RfcommConnection {
        require(targets.isNotEmpty()) { "At least one RFCOMM target is required" }
        val uuids = targets.filterIsInstance<RfcommTarget.ServiceUuid>().map(RfcommTarget.ServiceUuid::uuid)
        if (uuids.isNotEmpty()) return connect(address, uuids)
        throw RfcommException("RFCOMM backend does not support fixed channel targets")
    }

    suspend fun close()
}

class RfcommException(message: String, cause: Throwable? = null) : IllegalStateException(message, cause)
