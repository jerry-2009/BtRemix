package com.Fusion.Btremix.fluidcloud

object FluidCloudProtocol {
    const val TARGET_PACKAGE = "com.heytap.mydevices"
    const val MODULE_PACKAGE = "com.Fusion.Btremix"
    const val ACTION_CAPSULE = "$MODULE_PACKAGE.fluidcloud.CAPSULE"
    const val MODE_SHOW = 1
    const val MODE_UPDATE = 2
    const val CHG_UNKNOWN = 0
    const val CHG_CHARGING = 1
    const val CHG_NOT_CHARGING = 2
    const val CHG_DISCONNECTED = 4
    const val MAX_INLINE_ICON_BYTES = 160 * 1024
    const val CAPSULE_ICON_SIZE_PX = 256
    const val DUAL_EAR_GRACE_MS = 350L
    const val SECOND_EAR_HOT_UPDATE_WINDOW_MS = 12_000L
    const val EXTRA_MAC = "mac"
    const val EXTRA_MODEL = "model"
    const val EXTRA_NAME = "name"
    const val EXTRA_BATTERY = "battery"
    const val EXTRA_OVER_EAR = "over_ear"
    const val EXTRA_MODE = "mode"
    const val EXTRA_ICON = "icon"
    const val EXTRA_URI = "uri"

    fun isValidBatteryArray(a: IntArray?) = a != null && a.size == 6 &&
        a.take(3).any { it in 1..100 } && a.take(3).all { it == -1 || it in 1..100 } &&
        a.drop(3).all { it in 0..2 || it == 4 }

    fun hasBothEarbuds(a: IntArray?) = isValidBatteryArray(a) && a!![0] > 0 && a[1] > 0

    fun buildCapsuleWebpFileName(mac: String, iconHash: String): String {
        fun safe(value: String, size: Int) = value.lowercase().filter { it in "0123456789abcdef" }
            .take(size).padEnd(size, '0')
        return "btremix_${safe(mac, 12)}_${safe(iconHash, 8)}_cap.webp"
    }
}
