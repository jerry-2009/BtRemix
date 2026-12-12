package com.Fusion.Btremix.melody.api

/** Explicit DeepLink wire contract between injected Melody `LINK` rows and BtRemix `MainActivity`. */
object MelodyDeepLinkContract {
    const val ACTION_OPEN_DEVICE_PANEL: String = "com.Fusion.Btremix.action.OPEN_DEVICE_PANEL"
    const val TARGET_PACKAGE: String = "com.Fusion.Btremix"
    const val EXTRA_MAC: String = "extra_mac"
    const val EXTRA_TAB: String = "extra_tab"

    val ALLOWED_TABS: Set<String> = setOf("overview", "eq", "gestures", "multipoint", "device")

    fun sanitizeTarget(raw: String?): String? {
        val candidate = raw?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
        return candidate.takeIf { it in ALLOWED_TABS }
    }
}
