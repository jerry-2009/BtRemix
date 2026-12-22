package com.Fusion.Btremix.melody.api

import org.junit.Assert.*
import org.junit.Test

class MelodyReconnectTest {
    @Test fun retriesOnlyForDeadLinksAndHonorsThrottle() {
        for (reason in listOf("binder_died", "dead_object")) {
            val times = MelodyDoorbellProtocol.reconnectDelays(reason)
            assertEquals(listOf(500L, 3500L), times)
            assertTrue(MelodyDoorbellProtocol.shouldGreet(false, times.last() - times.first()))
            assertFalse(MelodyDoorbellProtocol.shouldGreet(true, times.last()))
            assertFalse(MelodyDoorbellProtocol.shouldGreet(false, 100))
        }
        assertTrue(MelodyDoorbellProtocol.reconnectDelays("stop").isEmpty())
    }
}
