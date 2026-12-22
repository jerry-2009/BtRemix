package com.Fusion.Btremix.fluidcloud

import org.junit.Assert.*
import org.junit.Test
import com.Fusion.Btremix.fluidcloud.FluidCloudProtocol as P

class FluidCloudProtocolTest {
    @Test fun validatesSlotsAndSanitizesPaths() {
        assertFalse(P.isValidBatteryArray(intArrayOf(90)))
        assertFalse(P.isValidBatteryArray(intArrayOf(0, 101, -1, 1, 4, 4)))
        assertTrue(P.hasBothEarbuds(intArrayOf(1, 100, -1, 1, 2, 4)))
        assertEquals("btremix_aabbccddeeff_abcdef12_cap.webp",
            P.buildCapsuleWebpFileName("../AA:BB:CC:DD:EE:FF", "../ABCDEF123"))
    }
}
