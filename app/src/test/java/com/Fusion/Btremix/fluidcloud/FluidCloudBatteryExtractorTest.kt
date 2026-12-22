package com.Fusion.Btremix.fluidcloud

import org.junit.Assert.*
import org.junit.Test
import com.Fusion.Btremix.fluidcloud.FluidCloudProtocol as P
import com.Fusion.Btremix.device.runtime.*
import java.time.Instant

class FluidCloudBatteryExtractorTest {
    private fun entry(value: Any) = StateEntry(StateValue.of(value), Instant.EPOCH)

    @Test fun mapsBatteryAndChargeSlots() {
        val result = FluidCloudBatteryExtractor.extract(mapOf(
            "battery.left" to entry(80), "battery.right" to entry(50), "battery.box" to entry(91),
            "battery.leftCharging" to entry(true), "battery.rightCharging" to entry(false)
        ))!!
        assertArrayEquals(intArrayOf(80, 50, 91, 1, 2, 2), result.battery)
        assertFalse(result.overEar)
    }

    @Test fun singleBatteryIgnoresCaseEvenWhenCharging() {
        val result = FluidCloudBatteryExtractor.extract(mapOf(
            "battery" to entry(66), "batteryCharging" to entry(true),
            "battery.case" to entry(90), "battery.caseCharging" to entry(true),
        ))!!
        assertArrayEquals(intArrayOf(66, -1, -1, 1, 4, 4), result.battery)
    }

    @Test fun singleAndInvalid() {
        assertNull(FluidCloudBatteryExtractor.extract(mapOf("battery" to entry(0))))
        val result = FluidCloudBatteryExtractor.extract(mapOf("battery_percent" to entry(57)))!!
        assertTrue(result.overEar)
        assertArrayEquals(intArrayOf(57, -1, -1, 2, 4, 4), result.battery)
    }
}
