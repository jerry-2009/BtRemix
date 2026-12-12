package com.Fusion.Btremix.protocol.stream

import com.Fusion.Btremix.protocol.api.Packet
import com.Fusion.Btremix.protocol.api.ReassemblyMode
import com.Fusion.Btremix.protocol.api.ReassemblySpec

/** Result of offering one decoded inbound [Packet] to [PacketReassembler]. */
sealed interface ReassemblyOutcome {
    data class Complete(val packet: Packet) : ReassemblyOutcome
    data object Pending : ReassemblyOutcome
    data class Dropped(val reason: String) : ReassemblyOutcome
}

/**
 * Application-layer multi-frame payload reassembler (v6+).
 *
 * Groups consecutive fragments by [ReassemblySpec.groupBy] (command, sequence, channel, layoutId,
 * or header values), strips optional per-fragment headers, enforces [ReassemblySpec.maxTotalBytes]
 * and [ReassemblySpec.timeoutMs] eviction, and emits the reassembled [Packet] once complete.
 */
class PacketReassembler(
    private val spec: ReassemblySpec,
    private val clockMs: () -> Long = System::currentTimeMillis,
) {
    private class IndicatorBuffer(
        var createdAtMs: Long,
        var totalBytes: Int = 0,
        val chunks: MutableList<ByteArray> = mutableListOf(),
    )

    private class IndexedBuffer(
        var createdAtMs: Long,
        val totalCount: Int,
        var totalBytes: Int = 0,
        val parts: MutableMap<Int, ByteArray> = LinkedHashMap(),
    )

    private val indicatorBuffers = LinkedHashMap<String, IndicatorBuffer>()
    private val indexedBuffers = LinkedHashMap<String, IndexedBuffer>()

    @Synchronized
    fun offer(packet: Packet): ReassemblyOutcome {
        val now = clockMs()
        evictExpired(now)
        val key = groupKey(packet)
        return when (spec.mode) {
            ReassemblyMode.INDICATOR_BIT -> offerIndicator(key, packet, now)
            ReassemblyMode.COUNT_AND_INDEX -> offerCountAndIndex(key, packet, now)
        }
    }

    @Synchronized
    fun reset() {
        indicatorBuffers.clear()
        indexedBuffers.clear()
    }

    private fun offerIndicator(key: String, packet: Packet, now: Long): ReassemblyOutcome {
        val headerName = spec.indicatorHeader
            ?: return ReassemblyOutcome.Dropped("indicatorHeader is not configured")
        val indicator = packet.headers[headerName] ?: 0
        val hasMore = (indicator and spec.moreFragmentsMask) != 0
        val existing = indicatorBuffers[key]
        if (!hasMore && existing == null) {
            val chunk = stripPayload(packet.payload)
                ?: return ReassemblyOutcome.Dropped("Fragment shorter than stripHeaderBytes=${spec.stripHeaderBytes}")
            if (chunk.size > spec.maxTotalBytes) {
                return ReassemblyOutcome.Dropped("Reassembled payload exceeds maxTotalBytes=${spec.maxTotalBytes}")
            }
            return ReassemblyOutcome.Complete(packet.copy(payload = chunk))
        }
        val chunk = stripPayload(packet.payload) ?: run {
            indicatorBuffers.remove(key)
            return ReassemblyOutcome.Dropped("Fragment shorter than stripHeaderBytes=${spec.stripHeaderBytes}")
        }
        val buffer = existing ?: IndicatorBuffer(createdAtMs = now).also { indicatorBuffers[key] = it }
        if (buffer.totalBytes + chunk.size > spec.maxTotalBytes) {
            indicatorBuffers.remove(key)
            return ReassemblyOutcome.Dropped("Reassembled payload exceeds maxTotalBytes=${spec.maxTotalBytes}")
        }
        buffer.chunks += chunk
        buffer.totalBytes += chunk.size
        if (hasMore) {
            return ReassemblyOutcome.Pending
        }
        indicatorBuffers.remove(key)
        return ReassemblyOutcome.Complete(packet.copy(payload = join(buffer.chunks, buffer.totalBytes)))
    }

    private fun offerCountAndIndex(key: String, packet: Packet, now: Long): ReassemblyOutcome {
        val countOffset = spec.totalCountOffset
            ?: return ReassemblyOutcome.Dropped("totalCountOffset is not configured")
        val indexOffset = spec.indexOffset
            ?: return ReassemblyOutcome.Dropped("indexOffset is not configured")
        val payload = packet.payload
        if (countOffset !in payload.indices || indexOffset !in payload.indices) {
            indexedBuffers.remove(key)
            return ReassemblyOutcome.Dropped("Fragment missing count/index header bytes")
        }
        val totalCount = payload[countOffset].toInt() and 0xff
        val rawIndex = payload[indexOffset].toInt() and 0xff
        val index = rawIndex - spec.indexBase
        if (totalCount <= 0 || index !in 0 until totalCount) {
            indexedBuffers.remove(key)
            return ReassemblyOutcome.Dropped("Invalid fragment count=$totalCount index=$rawIndex (base=${spec.indexBase})")
        }
        val chunk = stripPayload(payload) ?: run {
            indexedBuffers.remove(key)
            return ReassemblyOutcome.Dropped("Fragment shorter than stripHeaderBytes=${spec.stripHeaderBytes}")
        }
        if (totalCount == 1) {
            if (chunk.size > spec.maxTotalBytes) {
                return ReassemblyOutcome.Dropped("Reassembled payload exceeds maxTotalBytes=${spec.maxTotalBytes}")
            }
            return ReassemblyOutcome.Complete(packet.copy(payload = chunk))
        }
        val existing = indexedBuffers[key]
        val buffer = if (existing != null && existing.totalCount == totalCount) {
            existing
        } else {
            IndexedBuffer(createdAtMs = now, totalCount = totalCount).also { indexedBuffers[key] = it }
        }
        val previousSize = buffer.parts[index]?.size ?: 0
        val newTotalBytes = buffer.totalBytes - previousSize + chunk.size
        if (newTotalBytes > spec.maxTotalBytes) {
            indexedBuffers.remove(key)
            return ReassemblyOutcome.Dropped("Reassembled payload exceeds maxTotalBytes=${spec.maxTotalBytes}")
        }
        buffer.parts[index] = chunk
        buffer.totalBytes = newTotalBytes
        if (buffer.parts.size < totalCount) {
            return ReassemblyOutcome.Pending
        }
        indexedBuffers.remove(key)
        val ordered = (0 until totalCount).map { idx ->
            buffer.parts[idx] ?: return ReassemblyOutcome.Dropped("Missing fragment index $idx")
        }
        return ReassemblyOutcome.Complete(packet.copy(payload = join(ordered, buffer.totalBytes)))
    }

    private fun stripPayload(payload: ByteArray): ByteArray? {
        if (spec.stripHeaderBytes == 0) return payload.clone()
        if (payload.size < spec.stripHeaderBytes) return null
        return payload.copyOfRange(spec.stripHeaderBytes, payload.size)
    }

    private fun groupKey(packet: Packet): String =
        spec.groupBy.joinToString("|") { field ->
            when {
                field == "command" -> "c:${packet.command}"
                field == "sequence" -> "s:${packet.sequence ?: -1}"
                field == "channel" -> "ch:${packet.channel}"
                field == "layoutId" -> "l:${packet.layoutId ?: ""}"
                field.startsWith("header:") -> {
                    val headerName = field.removePrefix("header:")
                    "h:$headerName=${packet.headers[headerName] ?: -1}"
                }
                else -> "h:$field=${packet.headers[field] ?: -1}"
            }
        }

    private fun evictExpired(now: Long) {
        indicatorBuffers.entries.removeIf { (_, buf) -> now - buf.createdAtMs >= spec.timeoutMs }
        indexedBuffers.entries.removeIf { (_, buf) -> now - buf.createdAtMs >= spec.timeoutMs }
    }

    private fun join(chunks: List<ByteArray>, totalBytes: Int): ByteArray {
        val out = ByteArray(totalBytes)
        var offset = 0
        chunks.forEach { part ->
            part.copyInto(out, offset)
            offset += part.size
        }
        return out
    }
}
