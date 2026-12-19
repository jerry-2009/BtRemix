package com.Fusion.Btremix.ui.shell

import android.content.Context
import android.content.Intent

/** Validated Tier-3 DeepLink target parsed cleanly inside `ui/shell` with zero `melody.*` coupling. */
data class DevicePanelDeepLinkRequest(
    val mac: String,
    val tab: String,
) {
    fun toRoute(): String = Routes.deviceSession(mac, tab)
}

object DevicePanelDeepLink {
    const val ACTION_OPEN_DEVICE_PANEL: String = "com.Fusion.Btremix.action.OPEN_DEVICE_PANEL"
    const val EXTRA_MAC: String = "extra_mac"
    const val EXTRA_TAB: String = "extra_tab"
    const val DEFAULT_TAB: String = "overview"

    val ALLOWED_TABS: Set<String> = setOf("overview", "eq", "gestures", "multipoint", "device")

    fun fromIntent(intent: Intent?): DevicePanelDeepLinkRequest? {
        if (intent == null) return null
        return parse(
            action = intent.action,
            rawMac = intent.getStringExtra(EXTRA_MAC),
            rawTab = intent.getStringExtra(EXTRA_TAB),
        )
    }

    fun parse(action: String?, rawMac: String?, rawTab: String?): DevicePanelDeepLinkRequest? {
        if (action != ACTION_OPEN_DEVICE_PANEL) return null
        val normalizedMac = normalizeMacOrNull(rawMac) ?: return null
        val tab = if (rawTab.isNullOrBlank()) {
            DEFAULT_TAB
        } else {
            val clean = rawTab.trim().lowercase()
            if (clean !in ALLOWED_TABS) return null
            clean
        }
        return DevicePanelDeepLinkRequest(mac = normalizedMac, tab = tab)
    }

    private val MAC = Regex("""[0-9A-F]{2}([:-]?)[0-9A-F]{2}(?:\1[0-9A-F]{2}){4}""")

    fun fullPageIntent(context: Context, mac: String, tab: String = DEFAULT_TAB): Intent {
        val cleanMac = normalizeMacOrNull(mac) ?: mac.trim().uppercase()
        val cleanTab = tab.trim().lowercase().takeIf { it in ALLOWED_TABS } ?: DEFAULT_TAB
        return Intent(ACTION_OPEN_DEVICE_PANEL)
            .setClassName(context.packageName, "com.Fusion.Btremix.MainActivity")
            .putExtra(EXTRA_MAC, cleanMac)
            .putExtra(EXTRA_TAB, cleanTab)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
    }

    fun normalizeMacOrNull(raw: String?): String? {
        val value = raw?.trim()?.uppercase() ?: return null
        if (!MAC.matches(value)) return null
        val hex = value.replace(":", "").replace("-", "")
        return hex.chunked(2).joinToString(":")
    }
}
