package com.Fusion.Btremix.fluidcloud

import com.Fusion.Btremix.definition.api.LoadedDeviceDefinition
import com.Fusion.Btremix.device.runtime.*
import com.Fusion.Btremix.melody.api.MelodyBindingsPolicy
import com.Fusion.Btremix.melody.projection.MelodyCapabilityMap
import com.Fusion.Btremix.fluidcloud.FluidCloudProtocol as P

data class FluidCloudBatteryPayload(val battery: IntArray, val overEar: Boolean) {
    val hasBothEars = P.hasBothEarbuds(battery)
}

object FluidCloudBatteryExtractor {
    private val singles = listOf("battery", "batteryLevel", "battery_level", "batteryPercent", "battery_percent")
    private val types = setOf("headphones", "headset", "over_ear", "over-ear", "speaker")

    fun extract(entries: Map<String, StateEntry>, definition: LoadedDeviceDefinition? = null): FluidCloudBatteryPayload? {
        val keys = definition?.let(MelodyCapabilityMap::resolveBindings) ?: MelodyBindingsPolicy.DEFAULT
        fun level(key: String): Int? = when (val value = entries[key]?.value) {
            is StateValue.IntValue -> value.value.takeIf { it in 1..100 }
            is StateValue.LongValue -> value.value.takeIf { it in 1L..100L }?.toInt()
            else -> null
        }
        fun charge(level: Int, vararg names: String?): Int {
            if (level < 0) return P.CHG_DISCONNECTED
            return when (names.firstNotNullOfOrNull { (entries[it]?.value as? StateValue.BooleanValue)?.value }) {
                true -> P.CHG_CHARGING
                false, null -> P.CHG_NOT_CHARGING
            }
        }
        val single = singles.firstNotNullOfOrNull(::level)
        val right = level(keys.batteryRight) ?: -1
        val left = level(keys.batteryLeft) ?: single?.takeIf { right < 0 } ?: -1
        val box = keys.batteryCaseKeys.firstNotNullOfOrNull(::level) ?: -1
        val overEar = right < 0 && (single != null || definition != null &&
            (definition.manifest.deviceType?.lowercase() in types || keys.batteryRight !in definition.states))
        val leftChg = charge(left, keys.batteryLeftCharging, "battery.leftCharging", "batteryCharging", "battery.charging")
        val battery = if (overEar) {
            intArrayOf(left, -1, -1, leftChg, P.CHG_DISCONNECTED, P.CHG_DISCONNECTED)
        } else {
            intArrayOf(
                left, right, box, leftChg,
                charge(right, keys.batteryRightCharging, "battery.rightCharging"),
                charge(box, keys.batteryCaseCharging, "battery.caseCharging", "battery.boxCharging"),
            )
        }
        return if (P.isValidBatteryArray(battery)) FluidCloudBatteryPayload(battery, overEar) else null
    }
}
