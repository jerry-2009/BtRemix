package com.Fusion.Btremix.core.l2cap.api

import com.Fusion.Btremix.core.transport.api.ByteStream
import com.Fusion.Btremix.core.transport.api.TransportState
import kotlinx.coroutines.flow.StateFlow

/** L2CAP socket transport mode. */
enum class L2capTransportMode {
    LE_COC,
    CLASSIC_L2CAP,
}

/** Target endpoint for an L2CAP connection attempt. */
data class L2capTarget(
    val psm: Int,
    val mode: L2capTransportMode = L2capTransportMode.LE_COC,
    val secure: Boolean = true,
    val serviceUuid: java.util.UUID? = null,
) {
    init {
        require(psm in MIN_PSM..MAX_PSM) {
            "L2CAP PSM must be $MIN_PSM..$MAX_PSM"
        }
    }

    companion object {
        const val MIN_PSM: Int = 1
        const val MAX_PSM: Int = 0xFFFF
    }
}

/** A connected L2CAP socket stream. */
interface L2capConnection : ByteStream {
    val address: String
    val psm: Int
    val state: StateFlow<TransportState>
}

/**
 * L2CAP Connection-Oriented Channel (CoC) / PSM backend SPI.
 *
 * Kept vendor- and protocol-neutral; only provides a [ByteStream] over an L2CAP socket.
 */
interface L2capManager {
    suspend fun connect(address: String, target: L2capTarget): L2capConnection

    suspend fun close()
}

/** Default fallback when no L2CAP backend has been wired into a session opener. */
object UnsupportedL2capManager : L2capManager {
    override suspend fun connect(address: String, target: L2capTarget): L2capConnection {
        throw L2capException("L2CAP transport is not configured")
    }

    override suspend fun close() = Unit
}

class L2capException(message: String, cause: Throwable? = null) : IllegalStateException(message, cause)
