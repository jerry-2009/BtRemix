package com.Fusion.Btremix.melody.popup

import com.Fusion.Btremix.device.runtime.DeviceLifecycleState
import com.Fusion.Btremix.fluidcloud.FluidCloudBatteryPayload
import com.Fusion.Btremix.melody.popup.MelodyPopupProtocol as P

internal sealed interface MelodyPopupDecision {
    data object None : MelodyPopupDecision
    data object SkipLocked : MelodyPopupDecision
    data class Delay(val remainingMs: Long) : MelodyPopupDecision
    data class Show(val payload: FluidCloudBatteryPayload) : MelodyPopupDecision
}

internal class MelodyPopupTriggerPolicy(
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    private var ready = false
    private var consumed = false
    private var deadline: Long? = null
    private var disconnectedAt: Long? = null

    fun disconnect() {
        if (ready) disconnectedAt = clock()
        ready = false
        consumed = false
        deadline = null
    }

    fun decide(
        state: DeviceLifecycleState,
        payload: FluidCloudBatteryPayload?,
        isScreenUnlocked: () -> Boolean,
    ): MelodyPopupDecision {
        if (state != DeviceLifecycleState.Ready && state != DeviceLifecycleState.RefreshingState) {
            disconnect()
            return MelodyPopupDecision.None
        }
        ready = true
        if (consumed) return MelodyPopupDecision.None
        // A locked connection stays silent even if the first battery or second ear arrives after unlock.
        if (!isScreenUnlocked()) {
            consumed = true
            return MelodyPopupDecision.SkipLocked
        }
        if (payload == null || !P.validBattery(payload.battery, payload.overEar)) return MelodyPopupDecision.None
        val now = clock()
        if (disconnectedAt?.let { now - it < P.DISCONNECT_COOLDOWN_MS } == true) {
            return MelodyPopupDecision.None
        }
        if (!payload.overEar && !payload.hasBothEars && (payload.battery[0] > 0 || payload.battery[1] > 0)) {
            val end = deadline ?: (now + P.DUAL_EAR_GRACE_MS).also { deadline = it }
            if (now < end) return MelodyPopupDecision.Delay(end - now)
        }
        consumed = true
        return MelodyPopupDecision.Show(payload)
    }
}
