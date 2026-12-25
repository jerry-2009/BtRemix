package com.Fusion.Btremix.melody.popup

import android.app.KeyguardManager
import android.content.Context
import android.os.PowerManager
import com.Fusion.Btremix.fluidcloud.FluidCloudProtocol
import com.Fusion.Btremix.melody.api.MelodyMac

internal object MelodyPopupProtocol {
    const val MODULE_PACKAGE = "com.Fusion.Btremix"
    const val TARGET_PACKAGE = "com.oplus.melody"
    const val ACTION_SHOW_CONNECTED_POPUP = "$MODULE_PACKAGE.melody.SHOW_CONNECTED_POPUP"
    const val EXTRA_MAC = "device_mac_info"
    const val EXTRA_MODEL = "model"
    const val EXTRA_NAME = "device_name"
    const val EXTRA_PRODUCT_ID = "product_id"
    const val EXTRA_PRODUCT_TYPE = "product_type"
    const val EXTRA_COLOR_ID = "product_color"
    const val EXTRA_ICON = "icon"
    const val EXTRA_BATTERY = "$MODULE_PACKAGE.popup.battery"
    const val EXTRA_OVER_EAR = "over_ear"
    const val ROUTE_FROM = "onEarphoneConnected"
    const val ICON_DIR = "btremix_popup_icons"
    const val MAX_INLINE_ICON_BYTES = FluidCloudProtocol.MAX_INLINE_ICON_BYTES
    const val DUAL_EAR_GRACE_MS = FluidCloudProtocol.DUAL_EAR_GRACE_MS
    const val DISCONNECT_COOLDOWN_MS = 5_000L

    fun iconName(mac: String): String {
        require(MelodyMac.isMacAddress(mac))
        return MelodyMac.normalize(mac).replace(":", "") + ".png"
    }

    fun validBattery(levels: IntArray, overEar: Boolean): Boolean =
        FluidCloudProtocol.isValidBatteryArray(levels) &&
            (!overEar || (levels[0] > 0 && levels[1] == -1 && levels[2] == -1))

    // HeyRouter forwards string extras only. Never trust an old image file as proof of ownership.
    fun decodeBattery(value: String?, overEar: Boolean): IntArray? {
        val parts = value?.split(',', limit = 7) ?: return null
        if (parts.size != 6) return null
        return IntArray(6) { parts[it].toIntOrNull() ?: return null }.takeIf { validBattery(it, overEar) }
    }

    fun unlocked(context: Context): Boolean =
        context.getSystemService(PowerManager::class.java)?.isInteractive == true &&
            context.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == false
}
