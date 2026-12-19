package com.Fusion.Btremix.melody.api

import java.security.MessageDigest

/**
 * Pure policy for exporting managed device `assets/icon.png` files into the host's own
 * `FileProvider`-backed `android_asset_export/` directory so ColorOS Device Center, Control Center
 * device cards, desktop widgets, OneSpace, and capsules can read and cache them.
 *
 * Pure Kotlin (no Android or Xposed dependencies) so naming, validation, and replacement rules are
 * covered by JVM unit tests.
 */
object MelodyFileArtworkPolicy {

    const val EXPORT_SUBDIR: String = "android_asset_export"
    const val FILE_PREFIX: String = "btremix_icon_"
    const val FILE_SUFFIX: String = ".png"
    const val FILE_PROVIDER_SUFFIX: String = ".fileProvider"

    val GRANT_PACKAGES: List<String> = listOf(
        "com.heytap.mydevices",
        "com.android.launcher",
        "com.coloros.assistantscreen",
        "com.android.systemui",
        "com.heytap.headset",
    )

    private val HEX8_REGEX = Regex("""^[0-9a-f]{8}$""")

    fun sha256Hex8(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        val sb = StringBuilder(8)
        for (i in 0 until 4) {
            val v = digest[i].toInt() and 0xFF
            sb.append(HEX_CHARS[v ushr 4])
            sb.append(HEX_CHARS[v and 0x0F])
        }
        return sb.toString()
    }

    fun filePrefixForMac(mac: String): String =
        "$FILE_PREFIX${MelodyArtworkContract.compactMac(mac)}_"

    fun fileName(mac: String, sha256Hex8: String): String =
        "${filePrefixForMac(mac)}${sha256Hex8.lowercase()}$FILE_SUFFIX"

    fun isManagedExportFileName(name: String, mac: String): Boolean {
        if (!MelodyMac.isMacAddress(mac)) return false
        val prefix = filePrefixForMac(mac)
        if (!name.startsWith(prefix) || !name.endsWith(FILE_SUFFIX)) return false
        if (name.contains('/') || name.contains('\\') || name.contains("..")) return false
        val hashPart = name.substring(prefix.length, name.length - FILE_SUFFIX.length)
        return HEX8_REGEX.matches(hashPart)
    }

    fun buildFallbackFileProviderUri(hostPackage: String, fileName: String): String =
        "content://$hostPackage$FILE_PROVIDER_SUFFIX/$EXPORT_SUBDIR/$fileName"

    fun shouldReplaceIconUrl(currentUrl: String?, targetUrl: String): Boolean =
        targetUrl.isNotBlank() && currentUrl != targetUrl

    private const val HEX_CHARS = "0123456789abcdef"
}
