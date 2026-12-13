package com.Fusion.Btremix.melody.api

/**
 * Resolved binding table carried inside the projection envelope (v5+) so the Melody client hook
 * reads battery, ANC, and wear states using the keys/actions declared by the Definition rather than
 * hardcoded key-name assumptions.
 */
data class MelodyBindingsPolicy(
    val batteryLeft: String = DEFAULT_BATTERY_LEFT,
    val batteryRight: String = DEFAULT_BATTERY_RIGHT,
    val batteryCaseKeys: List<String> = DEFAULT_BATTERY_CASE_KEYS,
    val batteryLeftCharging: String? = null,
    val batteryRightCharging: String? = null,
    val batteryCaseCharging: String? = null,
    val ancModeState: String = DEFAULT_ANC_MODE_STATE,
    val ancModeAction: String? = null,
    val ancModeParam: String? = null,
    val ancLevelState: String = DEFAULT_ANC_LEVEL_STATE,
    val ancLevelAction: String? = null,
    val ancLevelParam: String? = null,
    val wearKeys: List<String> = DEFAULT_WEAR_KEYS,
    val nativeRoutedStates: Set<String> = emptySet(),
    val nativeRoutedActions: Set<String> = emptySet(),
    val wearLeft: String? = null,
    val wearRight: String? = null,
) {
    fun bothInEar(read: (String) -> Boolean?): Boolean? {
        wearKeys.firstNotNullOfOrNull(read)?.let { return it }
        val left = wearLeft?.let(read) ?: return null
        val right = wearRight?.let(read) ?: return null
        return left && right
    }

    companion object {
        const val DEFAULT_BATTERY_LEFT: String = "battery.left"
        const val DEFAULT_BATTERY_RIGHT: String = "battery.right"
        val DEFAULT_BATTERY_CASE_KEYS: List<String> = listOf("battery.case", "battery.box")
        const val DEFAULT_ANC_MODE_STATE: String = "ancMode"
        const val DEFAULT_ANC_LEVEL_STATE: String = "ancLevel"
        val DEFAULT_WEAR_KEYS: List<String> = listOf("bothInEar", "inEar")

        val DEFAULT: MelodyBindingsPolicy = MelodyBindingsPolicy()
    }
}
