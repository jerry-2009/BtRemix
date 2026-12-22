package com.Fusion.Btremix.fluidcloud

import org.junit.Assert.*
import org.junit.Test
import com.Fusion.Btremix.fluidcloud.FluidCloudProtocol as P
import com.Fusion.Btremix.device.runtime.DeviceLifecycleState.*

class FluidCloudTriggerPolicyTest {
    private var now = 0L
    private val policy = FluidCloudTriggerPolicy { now }
    private val one = FluidCloudBatteryPayload(intArrayOf(80, -1, -1, 0, 4, 4), false)
    private val both = FluidCloudBatteryPayload(intArrayOf(80, 60, -1, 0, 0, 4), false)

    @Test fun waitsUpdatesOnceAndResets() {
        assertEquals(FluidCloudDecision.None, policy.decide(Connected, both))
        assertEquals(FluidCloudDecision.None, policy.decide(Ready, null))
        assertEquals(FluidCloudDecision.Delay(350), policy.decide(Ready, one))
        now = 349
        assertEquals(FluidCloudDecision.Delay(1), policy.decide(Ready, one))
        now++
        assertTrue(policy.decide(RefreshingState, one) is FluidCloudDecision.Show)
        now += 12000
        assertTrue(policy.decide(Ready, both) is FluidCloudDecision.Update)
        assertEquals(FluidCloudDecision.None, policy.decide(Ready, both))
        policy.decide(Disconnected, null)
        assertTrue(policy.decide(Ready, one.copy(overEar = true)) is FluidCloudDecision.Show)
    }

    @Test fun earlyAndLateSecondEar() {
        policy.decide(Ready, one)
        now = 100
        assertTrue(policy.decide(Ready, both) is FluidCloudDecision.Show)
        policy.decide(Disconnected, null)
        policy.decide(Ready, one)
        now += 350
        policy.decide(Ready, one)
        now += 12001
        assertEquals(FluidCloudDecision.None, policy.decide(Ready, both))
    }
}
