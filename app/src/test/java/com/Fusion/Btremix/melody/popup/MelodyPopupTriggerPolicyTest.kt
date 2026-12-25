package com.Fusion.Btremix.melody.popup

import com.Fusion.Btremix.device.runtime.DeviceLifecycleState
import com.Fusion.Btremix.device.runtime.StateEntry
import com.Fusion.Btremix.device.runtime.StateValue
import com.Fusion.Btremix.fluidcloud.FluidCloudBatteryExtractor
import com.Fusion.Btremix.fluidcloud.FluidCloudBatteryPayload
import com.Fusion.Btremix.melody.popup.MelodyPopupDecision as Decision
import com.Fusion.Btremix.melody.popup.MelodyPopupProtocol as P
import java.time.Instant
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class MelodyPopupTriggerPolicyTest {
    private var now = 0L
    private val policy = MelodyPopupTriggerPolicy { now }
    private val both = FluidCloudBatteryPayload(intArrayOf(65, 74, 82, 1, 2, 1), false)
    private val right = FluidCloudBatteryPayload(intArrayOf(-1, 74, -1, 4, 2, 4), false)

    private fun decide(
        payload: FluidCloudBatteryPayload? = both,
        state: DeviceLifecycleState = DeviceLifecycleState.Ready,
        unlocked: Boolean = true,
    ) = policy.decide(state, payload) { unlocked }

    @Test fun onlyReadyOrRefreshingWithValidBatteryCanShow() {
        assertEquals(Decision.None, decide(state = DeviceLifecycleState.Connected))
        assertEquals(Decision.None, decide(null))
        for (level in listOf(-1, 0, 101)) {
            val empty = FluidCloudBatteryPayload(intArrayOf(level, -1, -1, 2, 4, 4), false)
            assertEquals(Decision.None, decide(empty))
        }
        assertEquals(Decision.Show(both), decide(state = DeviceLifecycleState.RefreshingState))
        assertEquals(Decision.None, decide())
        assertEquals(Decision.None, decide(right))
    }

    @Test fun dualEarGraceKeepsOriginalDeadline() {
        assertEquals(Decision.Delay(P.DUAL_EAR_GRACE_MS), decide(right))
        now += 100
        assertEquals(Decision.Delay(P.DUAL_EAR_GRACE_MS - 100), decide(right))
        now = P.DUAL_EAR_GRACE_MS
        assertEquals(Decision.Show(right), decide(right))
        assertEquals(Decision.None, decide(both))
    }

    @Test fun secondEarEndsGraceImmediately() {
        assertEquals(Decision.Delay(P.DUAL_EAR_GRACE_MS), decide(right))
        now += 25
        assertEquals(Decision.Show(both), decide())
    }

    @Test fun disconnectResetsConsumptionAndCooldownStartsOnlyOnce() {
        assertEquals(Decision.Show(both), decide())
        assertEquals(Decision.None, decide(state = DeviceLifecycleState.Disconnecting))
        now += 50
        assertEquals(Decision.None, decide(state = DeviceLifecycleState.Disconnected))
        now = P.DISCONNECT_COOLDOWN_MS - 1
        assertEquals(Decision.None, decide())
        now++
        assertEquals(Decision.Show(both), decide())
        assertEquals(Decision.None, decide())
    }

    @Test fun lockedOrScreenOffConsumesSessionEvenBeforeBatteryArrives() {
        assertEquals(Decision.SkipLocked, decide(null, unlocked = false))
        now += 60_000
        assertEquals(Decision.None, decide())
        policy.disconnect()
        now += P.DISCONNECT_COOLDOWN_MS
        assertEquals(Decision.SkipLocked, decide(unlocked = false))
        assertEquals(Decision.None, decide())
    }

    @Test fun lockDuringGraceAlsoConsumesSession() {
        assertEquals(Decision.Delay(P.DUAL_EAR_GRACE_MS), decide(right))
        now += P.DUAL_EAR_GRACE_MS
        assertEquals(Decision.SkipLocked, decide(right, unlocked = false))
        assertEquals(Decision.None, decide())
    }

    @Test fun singleBatteryUsesOnlyLeftSlotAndBypassesGrace() {
        val payload = requireNotNull(FluidCloudBatteryExtractor.extract(mapOf(
            "batteryLevel" to StateEntry(StateValue.of(66), Instant.EPOCH),
            "batteryCharging" to StateEntry(StateValue.of(true), Instant.EPOCH),
        )))
        assertArrayEquals(intArrayOf(66, -1, -1, 1, 4, 4), payload.battery)
        assertEquals(Decision.Show(payload), decide(payload))
    }
}
