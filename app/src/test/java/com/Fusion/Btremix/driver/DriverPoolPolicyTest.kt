package com.Fusion.Btremix.driver

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DriverPoolPolicyTest {

    @Test
    fun builtInOrShared_reusesDeterministicKeyAndLazyRecycle() {
        val d1 = DriverTrustDomain.BuiltInOrShared("spp.tlv5a")
        assertEquals("shared:spp.tlv5a", DriverPoolPolicy.poolKey(d1, nonce = "a"))
        assertEquals("shared:spp.tlv5a", DriverPoolPolicy.poolKey(d1, nonce = "b"))
        assertTrue(DriverPoolPolicy.shouldRecycleLazily(d1))
    }

    @Test
    fun isolated_usesUniqueKeyPerOpenAndImmediateUnbind() {
        val d = DriverTrustDomain.Isolated("thirdparty.buds")
        assertNotEquals(
            DriverPoolPolicy.poolKey(d, nonce = "n1"),
            DriverPoolPolicy.poolKey(d, nonce = "n2"),
        )
        assertFalse(DriverPoolPolicy.shouldRecycleLazily(d))
    }
}
