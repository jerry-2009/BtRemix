package com.Fusion.Btremix.fluidcloud

import com.Fusion.Btremix.device.runtime.DeviceLifecycleState
import com.Fusion.Btremix.fluidcloud.FluidCloudProtocol as P

sealed interface FluidCloudDecision {
    data object None : FluidCloudDecision
    data class Delay(val delayMs: Long) : FluidCloudDecision
    data class Show(val payload: FluidCloudBatteryPayload) : FluidCloudDecision
    data class Update(val payload: FluidCloudBatteryPayload) : FluidCloudDecision
}

class FluidCloudTriggerPolicy(private val clock: () -> Long = { System.nanoTime() / 1_000_000 }) {
    private var deadline: Long? = null
    private var shown = false
    private var updateUntil: Long? = null

    fun decide(state: DeviceLifecycleState, payload: FluidCloudBatteryPayload?): FluidCloudDecision {
        if (state != DeviceLifecycleState.Ready && state != DeviceLifecycleState.RefreshingState) {
            deadline = null
            shown = false
            updateUntil = null
            return FluidCloudDecision.None
        }
        if (payload == null || !P.isValidBatteryArray(payload.battery)) return FluidCloudDecision.None
        val now = clock()
        if (shown) {
            if (payload.hasBothEars && updateUntil?.let { now <= it } == true) {
                updateUntil = null
                return FluidCloudDecision.Update(payload)
            }
            return FluidCloudDecision.None
        }
        if (!payload.overEar && !payload.hasBothEars && payload.battery.take(2).any { it > 0 }) {
            val end = deadline ?: (now + P.DUAL_EAR_GRACE_MS).also { deadline = it }
            if (now < end) return FluidCloudDecision.Delay(end - now)
            updateUntil = now + P.SECOND_EAR_HOT_UPDATE_WINDOW_MS
        }
        shown = true
        return FluidCloudDecision.Show(payload)
    }
}
