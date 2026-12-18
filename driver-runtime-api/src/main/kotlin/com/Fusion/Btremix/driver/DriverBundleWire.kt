package com.Fusion.Btremix.driver

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream

/**
 * Fixed-layout wire encoder/decoder for [DriverLoadBundle] payloads transferred across Binder IPC.
 *
 * Layout: `[magic "BTDB" (4B)][version=1 (1B)][baseLen (4B)][base][configLen (4B)][config][hasOverlay (1B)][overlayLen (4B)][overlay]`
 */
object DriverBundleWire {
    private val MAGIC = byteArrayOf('B'.code.toByte(), 'T'.code.toByte(), 'D'.code.toByte(), 'B'.code.toByte())
    private const val VERSION: Int = 1
    const val HEADER_BYTES: Int = 18
    const val MAX_ENCODED_BYTES: Int = DriverLimits.LOAD_BUNDLE_BYTES + HEADER_BYTES

    fun isEncoded(bytes: ByteArray): Boolean =
        bytes.size >= HEADER_BYTES &&
            bytes[0] == MAGIC[0] &&
            bytes[1] == MAGIC[1] &&
            bytes[2] == MAGIC[2] &&
            bytes[3] == MAGIC[3]

    fun encode(bundle: DriverLoadBundle): ByteArray {
        require(bundle.baseSource.size <= DriverLimits.SCRIPT_BYTES) {
            "Base driver exceeds ${DriverLimits.SCRIPT_BYTES} byte limit"
        }
        require(bundle.configJson.size <= DriverLimits.CONFIG_BYTES) {
            "Driver config exceeds ${DriverLimits.CONFIG_BYTES} byte limit"
        }
        val overlay = bundle.overlaySource
        require(overlay == null || overlay.size <= DriverLimits.OVERLAY_BYTES) {
            "Overlay driver exceeds ${DriverLimits.OVERLAY_BYTES} byte limit"
        }
        val payloadBytes = bundle.baseSource.size + bundle.configJson.size + (overlay?.size ?: 0)
        require(payloadBytes <= DriverLimits.LOAD_BUNDLE_BYTES) {
            "Driver bundle payload exceeds ${DriverLimits.LOAD_BUNDLE_BYTES} byte limit"
        }

        val buffer = ByteArrayOutputStream(HEADER_BYTES + payloadBytes)
        DataOutputStream(buffer).use { out ->
            out.write(MAGIC)
            out.writeByte(VERSION)
            out.writeInt(bundle.baseSource.size)
            out.write(bundle.baseSource)
            out.writeInt(bundle.configJson.size)
            out.write(bundle.configJson)
            if (overlay != null) {
                out.writeByte(1)
                out.writeInt(overlay.size)
                out.write(overlay)
            } else {
                out.writeByte(0)
                out.writeInt(0)
            }
        }
        return buffer.toByteArray()
    }

    fun decode(bytes: ByteArray): DriverLoadBundle {
        require(bytes.size in HEADER_BYTES..MAX_ENCODED_BYTES) {
            "Invalid DriverBundleWire size: ${bytes.size}"
        }
        require(isEncoded(bytes)) { "Invalid DriverBundleWire magic header" }
        return DataInputStream(bytes.inputStream()).use { input ->
            val magic = ByteArray(4)
            input.readFully(magic)
            val version = input.readUnsignedByte()
            require(version == VERSION) { "Unsupported DriverBundleWire version: $version" }

            val baseLen = input.readInt()
            require(baseLen in 0..DriverLimits.SCRIPT_BYTES) { "Invalid base driver length: $baseLen" }
            require(input.available() >= baseLen + 4 + 1 + 4) { "Truncated DriverBundleWire base payload" }
            val baseBytes = ByteArray(baseLen)
            input.readFully(baseBytes)

            val configLen = input.readInt()
            require(configLen in 0..DriverLimits.CONFIG_BYTES) { "Invalid config length: $configLen" }
            require(input.available() >= configLen + 1 + 4) { "Truncated DriverBundleWire config payload" }
            val configBytes = ByteArray(configLen)
            input.readFully(configBytes)

            val hasOverlay = input.readUnsignedByte()
            require(hasOverlay == 0 || hasOverlay == 1) { "Invalid hasOverlay flag: $hasOverlay" }
            val overlayLen = input.readInt()
            val overlayBytes = if (hasOverlay == 1) {
                require(overlayLen in 0..DriverLimits.OVERLAY_BYTES) { "Invalid overlay length: $overlayLen" }
                require(input.available() == overlayLen) { "Invalid remaining bytes for overlay: ${input.available()}" }
                ByteArray(overlayLen).also { input.readFully(it) }
            } else {
                require(overlayLen == 0) { "Non-zero overlay length when hasOverlay == 0" }
                require(input.available() == 0) { "Unexpected trailing bytes in DriverBundleWire" }
                null
            }
            require(baseLen + configLen + (overlayBytes?.size ?: 0) <= DriverLimits.LOAD_BUNDLE_BYTES) {
                "Decoded DriverBundleWire exceeds ${DriverLimits.LOAD_BUNDLE_BYTES} byte limit"
            }

            DriverLoadBundle(
                baseSource = baseBytes,
                configJson = configBytes,
                overlaySource = overlayBytes,
            )
        }
    }
}
