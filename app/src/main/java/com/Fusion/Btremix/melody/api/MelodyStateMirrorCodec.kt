package com.Fusion.Btremix.melody.api

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Support identity snapshot carried inside a `SharedMemory` state mirror. */
data class MirrorSupportInfo(
    val mac: String,
    val managed: Boolean,
    val name: String?,
    val brand: String?,
    val productId: String?,
    val productType: Int,
    val uuid: String?,
    val supportSpp: Boolean,
)

/** One managed device entry inside a [MirrorSnapshot]. */
data class MirrorDeviceEntry(
    val mac: String,
    val support: MirrorSupportInfo?,
    val projectionJson: String?,
    val lifecycle: String,
    val iconRevision: Long,
    val states: Map<String, WireValue>,
)

/** Full immutable cross-process snapshot encoded into a read-only `SharedMemory` segment. */
data class MirrorSnapshot(
    val schemaVersion: Int = MelodyStateMirrorCodec.SCHEMA_VERSION,
    val diagnosticsEnabled: Boolean,
    val generation: Long,
    val devices: List<MirrorDeviceEntry>,
)

/**
 * Pure-Kotlin Big-Endian binary codec for the `BTM2` `SharedMemory` state mirror.
 *
 * Strictly bounded on both encode and decode: every length prefix and count is validated against
 * the remaining byte count and hard caps *before* allocating arrays or collections.
 */
object MelodyStateMirrorCodec {

    private val MAGIC = byteArrayOf('B'.code.toByte(), 'T'.code.toByte(), 'M'.code.toByte(), '2'.code.toByte())

    const val SCHEMA_VERSION: Int = 1
    const val HEADER_BYTES: Int = 24
    const val FLAG_DIAGNOSTICS_ENABLED: Int = 1
    const val MAX_MIRROR_BYTES: Int = 1 * 1024 * 1024
    const val MAX_DEVICES: Int = 64
    const val MAX_STATE_ENTRIES_PER_DEVICE: Int = 128
    const val MAX_NESTING_DEPTH: Int = 8

    private const val TAG_BOOL = 1
    private const val TAG_INT32 = 2
    private const val TAG_INT64 = 3
    private const val TAG_FLOAT32 = 4
    private const val TAG_FLOAT64 = 5
    private const val TAG_TEXT = 6
    private const val TAG_BYTES = 7
    private const val TAG_ITEMS = 8
    private const val TAG_FIELDS = 9

    private const val LARGE_VALUE_TRIM_BYTES = 256

    private val LIFECYCLE_ORDER: List<String> = listOf(
        MelodyLifecycleWire.CREATED,
        MelodyLifecycleWire.DISCOVERED,
        MelodyLifecycleWire.CONNECTING,
        MelodyLifecycleWire.CONNECTED,
        MelodyLifecycleWire.INITIALIZING,
        MelodyLifecycleWire.READY,
        MelodyLifecycleWire.REFRESHING_STATE,
        MelodyLifecycleWire.DISCONNECTING,
        MelodyLifecycleWire.DISCONNECTED,
        MelodyLifecycleWire.ERROR,
    )

    private val LIFECYCLE_ORDINALS: Map<String, Int> =
        LIFECYCLE_ORDER.withIndex().associate { (index, name) -> name to index }

    /**
     * Encodes [snapshot] into a bounded Big-Endian `BTM2` buffer.
     *
     * If the full payload exceeds [MAX_MIRROR_BYTES], trims non-critical diagnostic or oversized
     * structured state entries and retries once before failing.
     */
    fun encode(snapshot: MirrorSnapshot): ByteArray {
        val normalized = snapshot.copy(
            devices = snapshot.devices.take(MAX_DEVICES).map { device ->
                device.copy(
                    mac = MelodyMac.normalize(device.mac),
                    states = capStates(device.states),
                )
            },
        )
        val first = encodeRaw(normalized)
        if (first.size <= MAX_MIRROR_BYTES) return first

        val trimmed = normalized.copy(
            devices = normalized.devices.map { device ->
                device.copy(
                    states = device.states.filterNot { (key, value) -> isTrimmableState(key, value) },
                )
            },
        )
        val second = encodeRaw(trimmed)
        require(second.size <= MAX_MIRROR_BYTES) {
            "Mirror snapshot exceeds $MAX_MIRROR_BYTES bytes even after trimming (actual=${second.size})"
        }
        return second
    }

    /** Decodes and strictly validates a `BTM2` mirror buffer. Throws [IllegalArgumentException] on any error. */
    fun decode(bytes: ByteArray): MirrorSnapshot {
        require(bytes.size >= HEADER_BYTES) { "Mirror too short: ${bytes.size} < $HEADER_BYTES" }
        require(bytes.size <= MAX_MIRROR_BYTES) { "Mirror too large: ${bytes.size} > $MAX_MIRROR_BYTES" }

        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
        for (i in MAGIC.indices) {
            require(buf.get() == MAGIC[i]) { "Invalid mirror magic" }
        }
        val schemaVersion = buf.short.toInt() and 0xFFFF
        require(schemaVersion == SCHEMA_VERSION) { "Unsupported mirror schemaVersion: $schemaVersion" }
        val flags = buf.short.toInt() and 0xFFFF
        val generation = buf.long
        val deviceCount = buf.int
        val payloadBytes = buf.int
        require(deviceCount in 0..MAX_DEVICES) { "Invalid deviceCount: $deviceCount" }
        require(payloadBytes == buf.remaining()) {
            "Mirror payloadBytes mismatch: header=$payloadBytes actual=${buf.remaining()}"
        }

        val devices = ArrayList<MirrorDeviceEntry>(deviceCount)
        repeat(deviceCount) {
            devices += readDevice(buf)
        }
        require(!buf.hasRemaining()) { "Trailing bytes in mirror: ${buf.remaining()}" }

        return MirrorSnapshot(
            schemaVersion = schemaVersion,
            diagnosticsEnabled = (flags and FLAG_DIAGNOSTICS_ENABLED) != 0,
            generation = generation,
            devices = devices,
        )
    }

    private fun capStates(states: Map<String, WireValue>): Map<String, WireValue> {
        if (states.size <= MAX_STATE_ENTRIES_PER_DEVICE) return states
        val out = LinkedHashMap<String, WireValue>(MAX_STATE_ENTRIES_PER_DEVICE)
        for ((key, value) in states) {
            if (out.size >= MAX_STATE_ENTRIES_PER_DEVICE) break
            out[key] = value
        }
        return out
    }

    private fun isTrimmableState(key: String, value: WireValue): Boolean {
        val lower = key.lowercase()
        if (lower.startsWith("diag") || lower.startsWith("debug")) return true
        return when (value) {
            is WireValue.Bytes -> value.value.size > LARGE_VALUE_TRIM_BYTES
            is WireValue.Text -> value.value.toByteArray(Charsets.UTF_8).size > LARGE_VALUE_TRIM_BYTES
            is WireValue.Items -> value.value.size > 16
            is WireValue.Fields -> value.value.size > 16
            else -> false
        }
    }

    private fun encodeRaw(snapshot: MirrorSnapshot): ByteArray {
        val payloadOut = ByteArrayOutputStream()
        DataOutputStream(payloadOut).use { out ->
            for (device in snapshot.devices) {
                writeDevice(out, device)
            }
        }
        val payload = payloadOut.toByteArray()
        val total = ByteArrayOutputStream(HEADER_BYTES + payload.size)
        DataOutputStream(total).use { header ->
            header.write(MAGIC)
            header.writeShort(snapshot.schemaVersion)
            header.writeShort(if (snapshot.diagnosticsEnabled) FLAG_DIAGNOSTICS_ENABLED else 0)
            header.writeLong(snapshot.generation)
            header.writeInt(snapshot.devices.size)
            header.writeInt(payload.size)
            header.write(payload)
        }
        return total.toByteArray()
    }

    private fun writeDevice(out: DataOutputStream, device: MirrorDeviceEntry) {
        writeShortString(out, device.mac)
        val support = device.support
        if (support != null) {
            out.writeByte(1)
            out.writeByte(if (support.managed) 1 else 0)
            writeNullableString(out, support.name)
            writeNullableString(out, support.brand)
            writeNullableString(out, support.productId)
            writeNullableString(out, support.uuid)
            out.writeInt(support.productType)
            out.writeByte(if (support.supportSpp) 1 else 0)
        } else {
            out.writeByte(0)
        }
        val projection = device.projectionJson
        if (projection != null) {
            out.writeByte(1)
            val utf8 = projection.toByteArray(Charsets.UTF_8)
            out.writeInt(utf8.size)
            out.write(utf8)
        } else {
            out.writeByte(0)
        }
        val ordinal = LIFECYCLE_ORDINALS[device.lifecycle] ?: LIFECYCLE_ORDINALS.getValue(MelodyLifecycleWire.DISCONNECTED)
        out.writeByte(ordinal)
        out.writeLong(device.iconRevision)
        out.writeShort(device.states.size)
        for ((key, value) in device.states) {
            writeShortString(out, key)
            writeWireValue(out, value, depth = 0)
        }
    }

    private fun readDevice(buf: ByteBuffer): MirrorDeviceEntry {
        val mac = MelodyMac.normalize(readShortString(buf))
        val hasSupport = readByte(buf) != 0
        val support = if (hasSupport) {
            val managed = readByte(buf) != 0
            val name = readNullableString(buf)
            val brand = readNullableString(buf)
            val productId = readNullableString(buf)
            val uuid = readNullableString(buf)
            require(buf.remaining() >= 5) { "Truncated support entry" }
            val productType = buf.int
            val supportSpp = readByte(buf) != 0
            MirrorSupportInfo(mac, managed, name, brand, productId, productType, uuid, supportSpp)
        } else {
            null
        }
        val hasProjection = readByte(buf) != 0
        val projectionJson = if (hasProjection) readSizedString(buf) else null
        val lifecycleOrdinal = readByte(buf)
        val lifecycle = LIFECYCLE_ORDER.getOrElse(lifecycleOrdinal) { MelodyLifecycleWire.DISCONNECTED }
        require(buf.remaining() >= 10) { "Truncated device footer" }
        val iconRevision = buf.long
        val stateCount = buf.short.toInt() and 0xFFFF
        require(stateCount in 0..MAX_STATE_ENTRIES_PER_DEVICE) { "Invalid stateCount: $stateCount" }
        val states = LinkedHashMap<String, WireValue>(stateCount)
        repeat(stateCount) {
            val key = readShortString(buf)
            states[key] = readWireValue(buf, depth = 0)
        }
        return MirrorDeviceEntry(
            mac = mac,
            support = support,
            projectionJson = projectionJson,
            lifecycle = lifecycle,
            iconRevision = iconRevision,
            states = states,
        )
    }

    private fun writeShortString(out: DataOutputStream, text: String) {
        val utf8 = text.toByteArray(Charsets.UTF_8)
        require(utf8.size <= 0xFFFF) { "String exceeds u16 length: ${utf8.size}" }
        out.writeShort(utf8.size)
        out.write(utf8)
    }

    private fun readShortString(buf: ByteBuffer): String {
        require(buf.remaining() >= 2) { "Truncated u16 string length" }
        val len = buf.short.toInt() and 0xFFFF
        require(len <= buf.remaining()) { "Truncated u16 string body: need=$len have=${buf.remaining()}" }
        val raw = ByteArray(len)
        buf.get(raw)
        return String(raw, Charsets.UTF_8)
    }

    private fun writeNullableString(out: DataOutputStream, text: String?) {
        if (text == null) {
            out.writeInt(-1)
            return
        }
        val utf8 = text.toByteArray(Charsets.UTF_8)
        out.writeInt(utf8.size)
        out.write(utf8)
    }

    private fun readNullableString(buf: ByteBuffer): String? {
        require(buf.remaining() >= 4) { "Truncated nullable string length" }
        val len = buf.int
        if (len == -1) return null
        require(len >= 0 && len <= buf.remaining()) { "Invalid nullable string length: $len" }
        val raw = ByteArray(len)
        buf.get(raw)
        return String(raw, Charsets.UTF_8)
    }

    private fun readSizedString(buf: ByteBuffer): String {
        require(buf.remaining() >= 4) { "Truncated string length" }
        val len = buf.int
        require(len >= 0 && len <= buf.remaining()) { "Invalid string length: $len" }
        val raw = ByteArray(len)
        buf.get(raw)
        return String(raw, Charsets.UTF_8)
    }

    private fun readByte(buf: ByteBuffer): Int {
        require(buf.remaining() >= 1) { "Truncated byte" }
        return buf.get().toInt() and 0xFF
    }

    private fun writeWireValue(out: DataOutputStream, value: WireValue, depth: Int) {
        require(depth <= MAX_NESTING_DEPTH) { "WireValue nesting exceeds $MAX_NESTING_DEPTH" }
        when (value) {
            is WireValue.Bool -> {
                out.writeByte(TAG_BOOL)
                out.writeByte(if (value.value) 1 else 0)
            }
            is WireValue.Int32 -> {
                out.writeByte(TAG_INT32)
                out.writeInt(value.value)
            }
            is WireValue.Int64 -> {
                out.writeByte(TAG_INT64)
                out.writeLong(value.value)
            }
            is WireValue.Float32 -> {
                out.writeByte(TAG_FLOAT32)
                out.writeFloat(value.value)
            }
            is WireValue.Float64 -> {
                out.writeByte(TAG_FLOAT64)
                out.writeDouble(value.value)
            }
            is WireValue.Text -> {
                out.writeByte(TAG_TEXT)
                val utf8 = value.value.toByteArray(Charsets.UTF_8)
                out.writeInt(utf8.size)
                out.write(utf8)
            }
            is WireValue.Bytes -> {
                out.writeByte(TAG_BYTES)
                out.writeInt(value.value.size)
                out.write(value.value)
            }
            is WireValue.Items -> {
                out.writeByte(TAG_ITEMS)
                out.writeInt(value.value.size)
                for (item in value.value) {
                    writeWireValue(out, item, depth + 1)
                }
            }
            is WireValue.Fields -> {
                out.writeByte(TAG_FIELDS)
                out.writeInt(value.value.size)
                for ((k, v) in value.value) {
                    writeShortString(out, k)
                    writeWireValue(out, v, depth + 1)
                }
            }
        }
    }

    private fun readWireValue(buf: ByteBuffer, depth: Int): WireValue {
        require(depth <= MAX_NESTING_DEPTH) { "WireValue nesting exceeds $MAX_NESTING_DEPTH" }
        return when (val tag = readByte(buf)) {
            TAG_BOOL -> WireValue.Bool(readByte(buf) != 0)
            TAG_INT32 -> {
                require(buf.remaining() >= 4) { "Truncated Int32" }
                WireValue.Int32(buf.int)
            }
            TAG_INT64 -> {
                require(buf.remaining() >= 8) { "Truncated Int64" }
                WireValue.Int64(buf.long)
            }
            TAG_FLOAT32 -> {
                require(buf.remaining() >= 4) { "Truncated Float32" }
                WireValue.Float32(buf.float)
            }
            TAG_FLOAT64 -> {
                require(buf.remaining() >= 8) { "Truncated Float64" }
                WireValue.Float64(buf.double)
            }
            TAG_TEXT -> WireValue.Text(readSizedString(buf))
            TAG_BYTES -> {
                require(buf.remaining() >= 4) { "Truncated Bytes length" }
                val len = buf.int
                require(len >= 0 && len <= buf.remaining()) { "Invalid Bytes length: $len" }
                val raw = ByteArray(len)
                buf.get(raw)
                WireValue.Bytes(raw)
            }
            TAG_ITEMS -> {
                require(buf.remaining() >= 4) { "Truncated Items count" }
                val count = buf.int
                require(count >= 0 && count <= buf.remaining()) { "Invalid Items count: $count" }
                val items = ArrayList<WireValue>(count)
                repeat(count) { items += readWireValue(buf, depth + 1) }
                WireValue.Items(items)
            }
            TAG_FIELDS -> {
                require(buf.remaining() >= 4) { "Truncated Fields count" }
                val count = buf.int
                require(count >= 0 && count <= buf.remaining()) { "Invalid Fields count: $count" }
                val fields = LinkedHashMap<String, WireValue>(count)
                repeat(count) {
                    val key = readShortString(buf)
                    fields[key] = readWireValue(buf, depth + 1)
                }
                WireValue.Fields(fields)
            }
            else -> throw IllegalArgumentException("Unknown WireValue tag: $tag")
        }
    }
}
