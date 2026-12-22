package com.Fusion.Btremix.keepalive

import org.junit.Assert.*
import org.junit.Test

class ServiceForegroundPolicyTest {
    @Test fun allLaunchCombinations() {
        val values = listOf(true, false)
        for (requested in values) for (success in values) for (bound in values) {
            val result = ServiceForegroundPolicy.decide(requested, success, bound)
            assertEquals(requested && !success, result != ServiceForegroundPolicy.Decision.CONTINUE)
            assertEquals(requested && !success && bound, result == ServiceForegroundPolicy.Decision.STOP_AND_RESTART)
        }
    }
}
