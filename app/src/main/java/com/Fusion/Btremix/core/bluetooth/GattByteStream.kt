package com.Fusion.Btremix.core.bluetooth

import com.Fusion.Btremix.core.bluetooth.api.BleConnection
import com.Fusion.Btremix.core.transport.api.ByteStream
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Adapts GATT characteristic write/notify callbacks into a [ByteStream] for framed protocols.
 *
 * Writes are dynamically chunked to [maxPayloadBytes] (typically `min(mtu - 3, maxWriteChunkBytes)`)
 * under a write mutex so multi-chunk frames never interleave. Calling [close] only marks this
 * stream adapter closed without disconnecting the underlying BLE connection.
 */
class GattByteStream(
    private val writeChunk: suspend (ByteArray) -> Unit,
    private val incoming: () -> Flow<ByteArray>,
    private val maxPayloadBytes: () -> Int = { DEFAULT_MAX_PAYLOAD_BYTES },
) : ByteStream {
    private val writeMutex = Mutex()
    private val closed = AtomicBoolean(false)

    override fun incoming(): Flow<ByteArray> = incoming.invoke()

    override suspend fun write(bytes: ByteArray) {
        check(!closed.get()) { "GattByteStream is closed" }
        if (bytes.isEmpty()) return
        writeMutex.withLock {
            check(!closed.get()) { "GattByteStream is closed" }
            val chunkSize = maxPayloadBytes().coerceAtLeast(1)
            var offset = 0
            while (offset < bytes.size) {
                check(!closed.get()) { "GattByteStream is closed" }
                val end = minOf(offset + chunkSize, bytes.size)
                writeChunk(bytes.copyOfRange(offset, end))
                offset = end
            }
        }
    }

    override suspend fun close() {
        closed.set(true)
    }

    companion object {
        const val ATT_HEADER_BYTES: Int = 3
        const val DEFAULT_MAX_PAYLOAD_BYTES: Int = BleConnection.DEFAULT_ATT_MTU - ATT_HEADER_BYTES
    }
}
