package com.Fusion.Btremix.melody.api

/**
 * Shared contract for `MelodyArtworkProvider` and the `pick_equipment_image` hook (Phase D).
 *
 * Pure Kotlin so URI formatting, path-traversal guards, and PNG header checks are covered by JVM
 * unit tests without Android or Xposed dependencies.
 */
object MelodyArtworkContract {

    const val AUTHORITY: String = "com.Fusion.Btremix.melody.artwork"
    const val PATH_DEVICE: String = "device"
    const val MIME_PNG: String = "image/png"
    const val MAX_ICON_BYTES: Int = 256 * 1024

    val ALLOWED_CALLER_PACKAGES: Set<String> = setOf(
        "com.oplus.melody",
        "com.android.systemui",
        "com.heytap.mydevices",
        "com.oplus.wirelesssettings",
        "com.android.settings",
    )

    private val COMPACT_MAC = Regex("""^[0-9A-Fa-f]{12}$""")
    private val PNG_SIGNATURE = byteArrayOf(
        0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
    )

    fun compactMac(mac: String): String =
        MelodyMac.normalize(mac).replace(":", "")

    fun buildUriString(mac: String): String =
        "content://$AUTHORITY/$PATH_DEVICE/${compactMac(mac)}"

    fun parseDeviceMac(pathSegments: List<String>?): String? {
        if (pathSegments == null || pathSegments.size != 2) return null
        if (pathSegments[0] != PATH_DEVICE) return null
        val hex = pathSegments[1]
        if (!COMPACT_MAC.matches(hex)) return null
        return hex.uppercase().chunked(2).joinToString(":")
    }

    fun isValidPng(bytes: ByteArray?): Boolean {
        if (bytes == null || bytes.size < PNG_SIGNATURE.size || bytes.size > MAX_ICON_BYTES) {
            return false
        }
        for (i in PNG_SIGNATURE.indices) {
            if (bytes[i] != PNG_SIGNATURE[i]) return false
        }
        return true
    }
}
